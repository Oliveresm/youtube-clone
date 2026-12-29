"""Spike 6: convert one video, measure it and exit. It is not the final worker.

With the variable BUCKET it reads s3://BUCKET/input/<file> and writes to
s3://BUCKET/output/<name>/. Without it, it uses the local folders /media and
/results/<name>, and never calls AWS.
"""
import argparse
import json
import os
import re
import resource
import shutil
import signal
import subprocess
import sys
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

WORK = Path("/work")
SOURCE = WORK / "source.mp4"
OUTPUT = WORK / "output"

FFMPEG_TIMEOUT = 45 * 60
TASK_TIMEOUT = 55 * 60
FFMPEG_STOP_SECONDS = 10

EXIT_FAILED = 1
EXIT_TASK_TIMEOUT = 124
EXIT_SIGTERM = 143

CONTENT_TYPES = {
    ".m3u8": "application/vnd.apple.mpegurl",
    ".ts": "video/mp2t",
    ".jpg": "image/jpeg",
}

started = time.monotonic()
sigterm_at = None

# Shared by the main thread, which stops the work, and the thread that does it.
lock = threading.Lock()
stopping = False
current_process = None


def log(event, **fields):
    line = {"event": event, "at": round(time.monotonic() - started, 2), **fields}
    print(json.dumps(line), flush=True)


def on_sigterm(_signal, _frame):
    global sigterm_at
    if sigterm_at is None:
        sigterm_at = time.monotonic()


def start_process(command, **options):
    global current_process
    with lock:
        if stopping:
            raise RuntimeError("The task is stopping")
        current_process = subprocess.Popen(command, **options)
        return current_process


def stop_process():
    """Stop FFmpeg and keep any other from starting. True if it had to be killed."""
    global stopping
    with lock:
        stopping = True
        process = current_process
    if process is None or process.poll() is not None:
        return False
    process.terminate()
    try:
        process.wait(FFMPEG_STOP_SECONDS)
        return False
    except subprocess.TimeoutExpired:
        process.kill()
        return True


# ---------------------------------------------------------------------------
# Input and output
# ---------------------------------------------------------------------------
class LocalStore:
    def __init__(self, name):
        self.target = Path("/results") / name

    def download(self, file):
        shutil.copyfile(Path("/media") / file, SOURCE)

    def upload(self, path, key):
        destination = self.target / key
        destination.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(path, destination)


class S3Store:
    def __init__(self, bucket, name):
        import boto3

        self.s3 = boto3.client("s3")
        self.bucket = bucket
        self.prefix = f"output/{name}"

    def download(self, file):
        self.s3.download_file(self.bucket, f"input/{file}", str(SOURCE))

    def upload(self, path, key):
        self.s3.upload_file(
            str(path),
            self.bucket,
            f"{self.prefix}/{key}",
            ExtraArgs={
                "ContentType": CONTENT_TYPES[path.suffix],
                "CacheControl": "public, max-age=3600",
            },
        )


def upload_all(store):
    """Upload every file in parallel and master.m3u8 last, as in the contract."""
    master = OUTPUT / "master.m3u8"
    files = [p for p in OUTPUT.rglob("*") if p.is_file() and p != master]

    def upload(path):
        if stopping:
            raise RuntimeError("The task is stopping")
        store.upload(path, path.relative_to(OUTPUT).as_posix())

    with ThreadPoolExecutor(max_workers=8) as pool:
        list(pool.map(upload, files))
    upload(master)
    return len(files) + 1


# ---------------------------------------------------------------------------
# FFmpeg
# ---------------------------------------------------------------------------
def ffprobe(path, *options):
    result = subprocess.run(
        ["ffprobe", "-v", "error", *options, "-show_entries",
         "format=duration,bit_rate:stream=codec_type,codec_name,width,height,avg_frame_rate",
         "-of", "json", str(path)],
        capture_output=True, text=True, check=True, timeout=60,
    )
    return json.loads(result.stdout)


def validate(max_seconds):
    probe = ffprobe(SOURCE, "-protocol_whitelist", "file", "-f", "mov")
    video = next((s for s in probe["streams"] if s["codec_type"] == "video"), None)
    if video is None:
        raise ValueError("The file has no video")
    duration = float(probe["format"]["duration"])
    if duration > max_seconds + 1:
        raise ValueError(f"The video lasts {duration:.1f} s and the maximum is {max_seconds} s")
    has_audio = any(s["codec_type"] == "audio" for s in probe["streams"])
    log("source", bytes=SOURCE.stat().st_size, duration=duration, audio=has_audio,
        codec=video["codec_name"], width=video["width"], height=video["height"],
        fps=video["avg_frame_rate"], bitRate=probe["format"].get("bit_rate"))
    return duration, has_audio


def convert_command(preset, max_seconds, has_audio):
    """Reference command of docs/worker-contract.md section 5."""
    fit = "force_original_aspect_ratio=decrease:force_divisible_by=2,format=yuv420p"
    filters = (
        "[0:v:0]fps='min(30,source_fps)',split=2[a][b];"
        f"[a]scale=640:360:{fit}[v360];"
        f"[b]scale=1280:720:{fit}[v720]"
    )
    audio = ["-map", "0:a:0"] if has_audio else []
    streams = "v:0,a:0,name:360p v:1,a:1,name:720p" if has_audio else "v:0,name:360p v:1,name:720p"
    return [
        "ffmpeg", "-nostdin", "-v", "error", "-y",
        "-nostats", "-progress", "pipe:1", "-stats_period", "30",
        "-protocol_whitelist", "file", "-f", "mov", "-i", str(SOURCE), "-t", str(max_seconds),
        "-filter_complex", filters,
        "-map", "[v360]", *audio, "-map", "[v720]", *audio,
        "-c:v", "libx264", "-preset", preset, "-crf", "23",
        "-maxrate:v:0", "800k", "-bufsize:v:0", "1600k",
        "-maxrate:v:1", "2800k", "-bufsize:v:1", "5600k",
        "-force_key_frames", "expr:gte(t,n_forced*6)",
        "-c:a", "aac", "-b:a", "128k", "-ac", "2",
        "-f", "hls", "-hls_time", "6", "-hls_playlist_type", "vod",
        "-hls_segment_filename", f"{OUTPUT}/%v/seg_%05d.ts",
        "-master_pl_name", "master.m3u8",
        "-var_stream_map", streams, f"{OUTPUT}/%v/index.m3u8",
    ]


def convert(command):
    process = start_process(command, stdout=subprocess.PIPE, text=True)
    timer = threading.Timer(FFMPEG_TIMEOUT, process.kill)
    timer.daemon = True
    timer.start()
    progress = {}
    # FFmpeg writes a block of key=value lines every 30 s.
    for line in process.stdout:
        key, _, value = line.strip().partition("=")
        progress[key] = value
        if key == "progress":
            log("progress", time=progress.get("out_time"), speed=progress.get("speed"))
    code = process.wait()
    timer.cancel()
    if code != 0:
        raise RuntimeError(f"FFmpeg ended with code {code}")


def make_thumbnail(duration):
    fit = "scale=640:360:force_original_aspect_ratio=decrease:force_divisible_by=2"
    process = start_process([
        "ffmpeg", "-nostdin", "-v", "error", "-y",
        "-protocol_whitelist", "file", "-f", "mov", "-ss", str(duration * 0.1), "-i", str(SOURCE),
        "-frames:v", "1", "-vf", fit, str(OUTPUT / "thumbnail.jpg"),
    ])
    if process.wait(60) != 0:
        raise RuntimeError("FFmpeg could not create the thumbnail")


# ---------------------------------------------------------------------------
# Measurements
# ---------------------------------------------------------------------------
def folder_bytes(path):
    return sum(p.stat().st_size for p in path.rglob("*") if p.is_file())


def describe_output():
    for quality in ("360p", "720p"):
        folder = OUTPUT / quality
        durations = [float(d) for d in re.findall(r"#EXTINF:([\d.]+)", (folder / "index.m3u8").read_text())]
        probe = ffprobe(folder / "seg_00000.ts")
        log("output", quality=quality, bytes=folder_bytes(folder), segments=len(durations),
            duration=round(sum(durations), 2), longestSegment=max(durations),
            streams=probe["streams"])


def cpu_model():
    match = re.search(r"model name\s*:\s*(.+)", Path("/proc/cpuinfo").read_text())
    return match.group(1) if match else "unknown"


def ffmpeg_version():
    result = subprocess.run(["ffmpeg", "-version"], capture_output=True, text=True, check=True)
    return result.stdout.split()[2]


# ---------------------------------------------------------------------------
# Work
# ---------------------------------------------------------------------------
def work(options, result):
    try:
        seconds = {}

        def step(name, action, *args):
            log(f"{name}_started")
            begin = time.monotonic()
            value = action(*args)
            seconds[name] = round(time.monotonic() - begin, 2)
            log(f"{name}_finished", seconds=seconds[name])
            return value

        log("environment", ffmpeg=ffmpeg_version(), cpu=cpu_model(),
            cpus=len(os.sched_getaffinity(0)), preset=options.preset)
        bucket = os.environ.get("BUCKET")
        store = S3Store(bucket, options.name) if bucket else LocalStore(options.name)

        OUTPUT.mkdir(parents=True)
        step("download", store.download, options.input)
        duration, has_audio = validate(options.max_seconds)
        step("convert", convert, convert_command(options.preset, options.max_seconds, has_audio))
        step("thumbnail", make_thumbnail, duration)
        describe_output()
        files = step("upload", upload_all, store)

        # ru_maxrss is in KiB. Nothing is deleted before this point, so the disk is
        # at its peak.
        log("result", seconds=seconds, files=files, outputBytes=folder_bytes(OUTPUT),
            workBytes=folder_bytes(WORK), diskUsedBytes=shutil.disk_usage(WORK).used,
            ffmpegPeakMiB=resource.getrusage(resource.RUSAGE_CHILDREN).ru_maxrss // 1024,
            pythonPeakMiB=resource.getrusage(resource.RUSAGE_SELF).ru_maxrss // 1024)
        result["ok"] = True
    except Exception as error:
        if not stopping:
            log("failed", error=f"{type(error).__name__}: {error}")


def parse_options():
    parser = argparse.ArgumentParser()
    parser.add_argument("--input", required=True, help="File name, such as clip.mp4")
    parser.add_argument("--name", required=True, help="Name of the test and of its output folder")
    parser.add_argument("--preset", default="veryfast")
    parser.add_argument("--max-seconds", type=int, default=900)
    options = parser.parse_args()
    if not re.fullmatch(r"[a-z0-9-]+", options.name):
        parser.error("--name accepts only a-z, 0-9 and -")
    return options


def main():
    signal.signal(signal.SIGTERM, on_sigterm)
    options = parse_options()
    result = {"ok": False}
    worker = threading.Thread(target=work, args=(options, result), daemon=True)
    worker.start()

    # The main thread only waits, so it can answer to SIGTERM at any step.
    while worker.is_alive():
        if sigterm_at is not None:
            log("sigterm_received")
            killed = stop_process()
            log("stopped", secondsAfterSigterm=round(time.monotonic() - sigterm_at, 2),
                ffmpegKilled=killed)
            # Does not wait for uploads in progress.
            os._exit(EXIT_SIGTERM)
        if time.monotonic() - started > TASK_TIMEOUT:
            log("task_timeout")
            stop_process()
            os._exit(EXIT_TASK_TIMEOUT)
        time.sleep(0.2)

    sys.exit(0 if result["ok"] else EXIT_FAILED)


if __name__ == "__main__":
    main()
