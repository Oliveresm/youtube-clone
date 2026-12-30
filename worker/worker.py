"""Converts uploaded videos to HLS (docs/worker-contract.md sections 3 to 6).

It takes jobs from the jobs queue, one at a time, and exits when the queue is empty. The main thread only
watches: it answers to SIGTERM and to the time limits while another thread does the work.
"""

import json
import math
import os
import re
import shutil
import signal
import subprocess
import sys
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager
from dataclasses import dataclass
from decimal import Decimal
from pathlib import Path

import boto3
from botocore.config import Config
from botocore.exceptions import BotoCoreError, ClientError

LONG_POLL_SECONDS = 20
VISIBILITY_SECONDS = 5 * 60
RENEW_SECONDS = 60
# Without a renewal for this long, the job is given up before SQS delivers it to another worker
RENEW_LIMIT_SECONDS = 4 * 60
NEW_JOBS_SECONDS = 2 * 60 * 60
LIFETIME_SECONDS = 5 * 60 * 60

PROBE_TIMEOUT_SECONDS = 60
DURATION_TOLERANCE_SECONDS = 1
# A huge resolution must not use up the 8 GB of the task
FFMPEG_MEMORY_BYTES = 6 * 1024**3
# A damaged file can make FFmpeg write an error for each frame, and logs are billed by size
LOGGED_ERROR_BYTES = 4000

EXIT_OK = 0
EXIT_FAILED = 1
EXIT_LIFETIME = 124
EXIT_SIGTERM = 143

WORK = Path("/work/job")
SOURCE = WORK / "source.mp4"
OUTPUT = WORK / "output"
QUALITIES = ("360p", "720p")

TRANSFER_THREADS = 8
PART_BYTES = 16 * 1024**2
PART_ATTEMPTS = 5
CONTENT_TYPES = {
    ".m3u8": "application/vnd.apple.mpegurl",
    ".ts": "video/mp2t",
    ".jpg": "image/jpeg",
}

VIDEO_ID = re.compile(r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
# The identifier that S3 gives to the content of a file
ETAG = re.compile(r"[0-9a-f]{32}(?:-[0-9]+)?")
SEGMENT = re.compile(r"#EXTINF:([0-9]+(?:\.[0-9]+)?)")

started = time.monotonic()


def log(event: str, **fields) -> None:
    # JSON escapes line breaks, so the text of a file cannot imitate another log line
    print(json.dumps({"event": event, "at": round(time.monotonic() - started, 1), **fields}), flush=True)


class Rejected(Exception):
    """The video is the problem: another attempt would end the same way."""

    def __init__(self, reason: str, detail: str):
        super().__init__(detail)
        self.reason = reason


class Stopped(Exception):
    """The worker is shutting down, so the result of the job no longer counts."""


@dataclass(frozen=True)
class Settings:
    raw_bucket: str
    processed_bucket: str
    jobs_queue_url: str
    status_queue_url: str


def load_settings() -> Settings:
    names = ("RAW_BUCKET", "PROCESSED_BUCKET", "JOBS_QUEUE_URL", "STATUS_QUEUE_URL")
    missing = [name for name in (*names, "AWS_DEFAULT_REGION") if not os.environ.get(name)]
    if missing:
        raise RuntimeError("Missing environment variables: " + ", ".join(missing))
    return Settings(*(os.environ[name] for name in names))


@dataclass(frozen=True)
class Job:
    video_id: str
    max_seconds: int
    etag: str  # without quotes


def parse_job(body: str) -> Job:
    message = json.loads(body)
    video_id, max_seconds, etag = message["videoId"], message["maxDurationSeconds"], message["etag"]
    if not isinstance(video_id, str) or VIDEO_ID.fullmatch(video_id) is None:
        raise ValueError("videoId is not a UUID")
    if type(max_seconds) is not int or max_seconds < 1:
        raise ValueError("maxDurationSeconds is not a positive integer")
    # S3 writes it between quotes in its answers, and without them in its events
    etag = etag.strip('"') if isinstance(etag, str) else ""
    if ETAG.fullmatch(etag) is None:
        raise ValueError("etag is not valid")
    return Job(video_id, max_seconds, etag)


# ---------------------------------------------------------------------------
# FFmpeg
# ---------------------------------------------------------------------------
class Processes:
    """Runs FFmpeg and ffprobe, one at a time, and can kill them from another thread."""

    def __init__(self):
        self.lock = threading.Lock()
        self.stopping = False
        self.current = None

    def run(self, command: list[str], timeout: float, stdout=subprocess.DEVNULL) -> None:
        """Raises RuntimeError if the command fails or takes too long."""
        with self.lock:
            if self.stopping:
                raise Stopped
            # Without the variables of the worker, which lead to its AWS credentials
            process = self.current = subprocess.Popen(
                ["prlimit", f"--as={FFMPEG_MEMORY_BYTES}", *command],
                stdin=subprocess.DEVNULL, stdout=stdout, stderr=subprocess.PIPE,
                env={"PATH": os.environ["PATH"]}, cwd=WORK,
            )
        timed_out = threading.Event()

        def expire():
            timed_out.set()
            process.kill()

        timer = threading.Timer(max(timeout, 0), expire)
        timer.daemon = True
        timer.start()
        try:
            errors = b""
            while chunk := process.stderr.read1(65536):
                errors += chunk[: LOGGED_ERROR_BYTES - len(errors)]
            code = process.wait()
        finally:
            timer.cancel()
            process.kill()
            process.wait()
            process.stderr.close()
        if errors:
            log("tool_errors", tool=command[0], text=errors.decode(errors="replace"))
        if timed_out.is_set():
            raise RuntimeError(f"{command[0]} exceeded its time limit")
        if code != 0:
            raise RuntimeError(f"{command[0]} ended with code {code}")

    def stop(self) -> None:
        """Kills at once: the output is discarded, so FFmpeg needs no time to close it."""
        with self.lock:
            self.stopping = True
            if self.current is not None:
                self.current.kill()


# Only MP4 and only from the local disk: a playlist disguised as a video could request other addresses
INPUT = ["-protocol_whitelist", "file", "-f", "mov"]


def validate(processes: Processes, max_seconds: int) -> bool:
    """Checks the file and returns whether it has audio."""
    report = WORK / "probe.json"
    try:
        with report.open("wb") as stdout:
            processes.run(
                ["ffprobe", "-v", "error", *INPUT, "-show_entries",
                 "format=duration:stream=codec_type:stream_disposition=attached_pic",
                 "-of", "json", str(SOURCE)],
                PROBE_TIMEOUT_SECONDS, stdout,
            )
    except RuntimeError as e:
        raise Rejected("INVALID_VIDEO", str(e)) from e

    probe = json.loads(report.read_bytes())
    streams = probe.get("streams", [])
    # The cover of an audio file is not a video
    if not any(s.get("codec_type") == "video" and not s["disposition"]["attached_pic"] for s in streams):
        raise Rejected("INVALID_VIDEO", "The file has no video")
    try:
        declared = float(probe["format"]["duration"])
    except (KeyError, ValueError):
        declared = 0
    if not math.isfinite(declared) or declared <= 0:
        raise Rejected("INVALID_VIDEO", "The file has no valid duration")
    if declared > max_seconds + DURATION_TOLERANCE_SECONDS:
        raise Rejected("TOO_LONG", f"The file declares {declared:.1f} s and the maximum is {max_seconds} s")
    return any(s.get("codec_type") == "audio" for s in streams)


def convert_command(max_seconds: int, has_audio: bool) -> list[str]:
    """Reference command of docs/worker-contract.md section 5."""
    fit = "force_original_aspect_ratio=decrease:force_divisible_by=2,format=yuv420p"
    filters = (
        "[0:V:0]fps='min(30,source_fps)',split=2[a][b];"
        f"[a]scale=640:360:{fit}[v360];"
        f"[b]scale=1280:720:{fit}[v720]"
    )
    audio = ["-map", "0:a:0"] if has_audio else []
    streams = "v:0,a:0,name:360p v:1,a:1,name:720p" if has_audio else "v:0,name:360p v:1,name:720p"
    return [
        "ffmpeg", "-nostdin", "-v", "error", "-y", *INPUT, "-i", str(SOURCE), "-t", str(max_seconds),
        "-filter_complex", filters,
        "-map", "[v360]", *audio, "-map", "[v720]", *audio,
        "-c:v", "libx264", "-preset", "veryfast", "-crf", "23",
        "-maxrate:v:0", "800k", "-bufsize:v:0", "1600k",
        "-maxrate:v:1", "2800k", "-bufsize:v:1", "5600k",
        "-force_key_frames", "expr:gte(t,n_forced*6)",
        "-c:a", "aac", "-b:a", "128k", "-ac", "2",
        "-f", "hls", "-hls_time", "6", "-hls_playlist_type", "vod",
        "-hls_segment_filename", f"{OUTPUT}/%v/seg_%05d.ts",
        "-master_pl_name", "master.m3u8",
        "-var_stream_map", streams, f"{OUTPUT}/%v/index.m3u8",
    ]


def thumbnail_command(at_seconds: Decimal) -> list[str]:
    return [
        "ffmpeg", "-nostdin", "-v", "error", "-y", *INPUT, "-ss", f"{at_seconds:.3f}", "-i", str(SOURCE),
        "-map", "0:V:0", "-frames:v", "1",
        "-vf", "scale=640:360:force_original_aspect_ratio=decrease:force_divisible_by=2",
        str(OUTPUT / "thumbnail.jpg"),
    ]


def playlist_seconds(playlist: str) -> Decimal:
    """The real length of the video. Decimal, because a float sum of exactly 20 s could round up to 21."""
    durations = [Decimal(text) for text in SEGMENT.findall(playlist)]
    if not durations:
        raise ValueError("The playlist has no segments")
    return sum(durations)


def reported_seconds(seconds: Decimal, max_seconds: int) -> int:
    return min(max(math.ceil(seconds), 1), max_seconds)


def convert(processes: Processes, max_seconds: int, has_audio: bool) -> Decimal:
    """Creates every output file and returns the real length. Everything shares one time limit."""
    deadline = time.monotonic() + 2 * max_seconds
    try:
        OUTPUT.mkdir()
        processes.run(convert_command(max_seconds, has_audio), deadline - time.monotonic())
        seconds = playlist_seconds((OUTPUT / "360p/index.m3u8").read_text())
        # Of the real length: a cut file has no image at 10% of the length it declares
        processes.run(thumbnail_command(seconds / 10), deadline - time.monotonic())
        check_output()
    except (RuntimeError, ValueError, FileNotFoundError) as e:
        raise Rejected("TRANSCODE_FAILED", str(e)) from e
    return seconds


def check_output() -> None:
    expected = [OUTPUT / "master.m3u8", OUTPUT / "thumbnail.jpg"]
    for quality in QUALITIES:
        expected += [OUTPUT / quality / "index.m3u8", OUTPUT / quality / "seg_00000.ts"]
    missing = [path.relative_to(OUTPUT).as_posix() for path in expected if not path.is_file() or not path.stat().st_size]
    if missing:
        raise RuntimeError("FFmpeg did not create " + ", ".join(missing))


# ---------------------------------------------------------------------------
# Worker
# ---------------------------------------------------------------------------
class Worker:
    def __init__(self, settings: Settings):
        self.settings = settings
        self.processes = Processes()
        self.exit_code = EXIT_FAILED

        # Protects the job message: renewing it, finishing it and giving it back never overlap
        self.message_lock = threading.Lock()
        self.stopping = False
        self.receipt = None
        self.renewed_at = 0.0

        self.s3 = boto3.client("s3", config=Config(
            connect_timeout=5, read_timeout=60, max_pool_connections=TRANSFER_THREADS + 2,
            retries={"mode": "standard", "total_max_attempts": 5}))
        # Short waits: everything must fit in the 120 s that Spot gives
        self.sqs = boto3.client("sqs", config=Config(
            connect_timeout=3, read_timeout=5, retries={"mode": "standard", "total_max_attempts": 2}))
        self.sqs_poll = boto3.client("sqs", config=Config(
            connect_timeout=5, read_timeout=LONG_POLL_SECONDS + 10,
            retries={"mode": "standard", "total_max_attempts": 5}))

    # -- Jobs ---------------------------------------------------------------
    def work(self) -> None:
        """Any error ends the worker and leaves the message in the queue, so SQS retries it."""
        try:
            while time.monotonic() - started < NEW_JOBS_SECONDS:
                body = self.receive()
                if body is None:
                    log("queue_empty")
                    break
                self.process(parse_job(body))
            self.exit_code = EXIT_OK
        except Stopped:
            pass
        except Exception as e:
            if not self.stopping:
                log("failed", error=f"{type(e).__name__}: {e}")

    def receive(self) -> str | None:
        messages = self.sqs_poll.receive_message(
            QueueUrl=self.settings.jobs_queue_url, MaxNumberOfMessages=1, WaitTimeSeconds=LONG_POLL_SECONDS,
            VisibilityTimeout=VISIBILITY_SECONDS, MessageSystemAttributeNames=["ApproximateReceiveCount"],
        ).get("Messages", [])
        if not messages:
            return None
        message = messages[0]
        with self.message_lock:
            self.renewed_at = time.monotonic()
            self.receipt = message["ReceiptHandle"]
        log("job_received", body=message["Body"][:200],
            attempt=message.get("Attributes", {}).get("ApproximateReceiveCount"))
        return message["Body"]

    def process(self, job: Job) -> None:
        with self.heartbeat():
            try:
                clean()
                WORK.mkdir(parents=True)
                seconds = self.converted_seconds(job)
                if seconds is None:
                    seconds = self.transcode(job)
                result = {"type": "TRANSCODE_COMPLETE", "videoId": job.video_id,
                          "durationSeconds": reported_seconds(seconds, job.max_seconds)}
            except Rejected as e:
                log("rejected", videoId=job.video_id, reason=e.reason, detail=str(e))
                result = {"type": "TRANSCODE_ERROR", "videoId": job.video_id, "reason": e.reason}
            self.finish(result)
        clean()

    def converted_seconds(self, job: Job) -> Decimal | None:
        """The length of the video if an earlier attempt finished, which master.m3u8 proves."""
        bucket, prefix = self.settings.processed_bucket, f"videos/{job.video_id}"
        try:
            self.s3.head_object(Bucket=bucket, Key=f"{prefix}/master.m3u8")
        except ClientError as e:
            if e.response["ResponseMetadata"]["HTTPStatusCode"] == 404:
                return None
            raise
        log("already_converted", videoId=job.video_id)
        playlist = self.s3.get_object(Bucket=bucket, Key=f"{prefix}/360p/index.m3u8")["Body"].read()
        return playlist_seconds(playlist.decode())

    def transcode(self, job: Job) -> Decimal:
        with step("download"):
            self.download(job)
        has_audio = validate(self.processes, job.max_seconds)
        with step("convert"):
            seconds = convert(self.processes, job.max_seconds, has_audio)
        with step("upload"):
            self.upload(job)
        return seconds

    def download(self, job: Job) -> None:
        """Downloads exactly the file that was accepted. Its owner can replace it while the permission is valid,
        and then two workers with the same video would mix two files.

        Every request carries the identifier, so a replacement in the middle is also noticed. download_file of
        boto3 cannot do it: it only compares the parts with what it finds when it starts.
        """
        source = {"Bucket": self.settings.raw_bucket, "Key": f"raw/{job.video_id}.mp4", "IfMatch": f'"{job.etag}"'}

        def get(first: int) -> None:
            last = min(first + PART_BYTES, size) - 1
            for attempt in range(1, PART_ATTEMPTS + 1):
                try:
                    body = self.s3.get_object(**source, Range=f"bytes={first}-{last}")["Body"]
                    with SOURCE.open("r+b") as file:
                        file.seek(first)
                        for chunk in body.iter_chunks(1024**2):
                            file.write(chunk)
                    return
                except BotoCoreError:
                    # The connection was cut. The answers of S3 are ClientError
                    if attempt == PART_ATTEMPTS:
                        raise

        pool = ThreadPoolExecutor(TRANSFER_THREADS)
        try:
            size = self.s3.head_object(**source)["ContentLength"]
            with SOURCE.open("wb") as file:
                file.truncate(size)
            list(pool.map(get, range(0, size, PART_BYTES)))
        except ClientError as e:
            if e.response["ResponseMetadata"]["HTTPStatusCode"] == 412:
                raise Rejected("INVALID_VIDEO", "The file was replaced after it was accepted") from e
            raise
        finally:
            pool.shutdown(cancel_futures=True)

    def upload(self, job: Job) -> None:
        """master.m3u8 goes last: its presence means that everything else is there."""
        master = OUTPUT / "master.m3u8"
        segments = sorted(OUTPUT.glob("*/seg_*.ts"))
        others = [OUTPUT / quality / "index.m3u8" for quality in QUALITIES] + [OUTPUT / "thumbnail.jpg"]

        def put(path: Path) -> None:
            with path.open("rb") as body:
                self.s3.put_object(
                    Bucket=self.settings.processed_bucket,
                    Key=f"videos/{job.video_id}/{path.relative_to(OUTPUT).as_posix()}",
                    Body=body, ContentType=CONTENT_TYPES[path.suffix], CacheControl="public, max-age=3600",
                )

        with ThreadPoolExecutor(TRANSFER_THREADS) as pool:
            for group in (segments, others, [master]):
                list(pool.map(put, group))

    # -- Job message --------------------------------------------------------
    @contextmanager
    def heartbeat(self):
        done = threading.Event()

        def renew():
            while not done.wait(RENEW_SECONDS):
                with self.message_lock:
                    if self.stopping or self.receipt is None:
                        return
                    begin = time.monotonic()
                    try:
                        self.change_visibility(VISIBILITY_SECONDS)
                        self.renewed_at = begin
                    except Exception as e:
                        # The main thread gives the job up if this goes on for too long
                        log("renewal_failed", error=f"{type(e).__name__}: {e}")

        thread = threading.Thread(target=renew, daemon=True)
        thread.start()
        try:
            yield
        finally:
            done.set()

    def change_visibility(self, seconds: int) -> None:
        self.sqs.change_message_visibility(
            QueueUrl=self.settings.jobs_queue_url, ReceiptHandle=self.receipt, VisibilityTimeout=seconds)

    def finish(self, result: dict) -> None:
        """Reports the result and only then deletes the job. Never after the worker began to stop: a conversion
        that was interrupted looks like one that failed."""
        with self.message_lock:
            if self.stopping:
                raise Stopped
            self.sqs.send_message(QueueUrl=self.settings.status_queue_url, MessageBody=json.dumps(result))
            self.sqs.delete_message(QueueUrl=self.settings.jobs_queue_url, ReceiptHandle=self.receipt)
            self.receipt = None
        log("job_finished", **result)

    def job_is_lost(self) -> bool:
        return self.receipt is not None and time.monotonic() - self.renewed_at > RENEW_LIMIT_SECONDS

    # -- Shutdown -----------------------------------------------------------
    def stop(self, give_back: bool) -> None:
        self.stopping = True
        self.processes.stop()
        if not give_back:
            return
        # Waits for a renewal or a result that is being sent
        if not self.message_lock.acquire(timeout=45):
            log("message_not_given_back", error="Its lock is busy")
            return
        try:
            if self.receipt is not None:
                self.change_visibility(0)
                log("message_given_back")
        except Exception as e:
            # SQS delivers it again anyway, within 5 min
            log("message_not_given_back", error=f"{type(e).__name__}: {e}")
        finally:
            self.message_lock.release()


@contextmanager
def step(name: str):
    log(f"{name}_started")
    begin = time.monotonic()
    yield
    log(f"{name}_finished", seconds=round(time.monotonic() - begin, 1))


def clean() -> None:
    if WORK.exists():
        shutil.rmtree(WORK)


def main() -> None:
    sigterm = threading.Event()
    signal.signal(signal.SIGTERM, lambda *_: sigterm.set())
    try:
        worker = Worker(load_settings())
    except Exception as e:
        log("failed", error=f"{type(e).__name__}: {e}")
        sys.exit(EXIT_FAILED)

    thread = threading.Thread(target=worker.work, daemon=True)
    thread.start()
    # os._exit ends the process even if the other thread is blocked
    while thread.is_alive():
        if sigterm.is_set():
            log("sigterm_received")
            worker.stop(give_back=True)
            os._exit(EXIT_SIGTERM)
        if time.monotonic() - started > LIFETIME_SECONDS:
            log("lifetime_exceeded")
            worker.stop(give_back=False)
            os._exit(EXIT_LIFETIME)
        if worker.job_is_lost():
            log("job_lost")
            worker.stop(give_back=False)
            os._exit(EXIT_FAILED)
        thread.join(0.2)
    log("exit", code=worker.exit_code)
    sys.exit(worker.exit_code)


if __name__ == "__main__":
    main()
