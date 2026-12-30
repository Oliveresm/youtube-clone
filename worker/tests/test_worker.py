"""They convert real videos with the FFmpeg of the image. S3 and SQS are fake_aws.py: nothing calls AWS."""

import hashlib
import json
import os
import signal
import subprocess
import sys
import time
from decimal import Decimal
from pathlib import Path

import pytest
from botocore.response import StreamingBody

import worker

VIDEO = "7d0f6a52-6f0c-4c57-9d39-2f1f0c1f7a11"
OTHER_VIDEO = "0b8a6f0e-1111-4222-8333-944445555666"
RAW = f"raw-bucket/raw/{VIDEO}.mp4"
OUT = f"processed-bucket/videos/{VIDEO}"


def add_job(aws, media, name, max_seconds=900, video=VIDEO):
    content = (media / name).read_bytes()
    aws.files[f"raw-bucket/raw/{video}.mp4"] = (content, {})
    aws.send("jobs", job(content, max_seconds, video))


def job(content=b"", max_seconds=900, video=VIDEO):
    """As the dispatcher sends it, with the etag of the event: without quotes."""
    return {"videoId": video, "maxDurationSeconds": max_seconds, "etag": hashlib.md5(content).hexdigest()}


def replace_file(aws, media, name):
    aws.files[RAW] = ((media / name).read_bytes(), {})


def run():
    instance = worker.Worker(worker.load_settings())
    instance.work()
    return instance.exit_code


def complete(seconds, video=VIDEO):
    return {"type": "TRANSCODE_COMPLETE", "videoId": video, "durationSeconds": seconds}


def error(reason):
    return {"type": "TRANSCODE_ERROR", "videoId": VIDEO, "reason": reason}


def probe(aws, key, tmp_path):
    path = tmp_path / Path(key).name
    path.write_bytes(aws.files[f"{OUT}/{key}"][0])
    result = subprocess.run(
        ["ffprobe", "-v", "error", "-show_entries", "stream=codec_name,width,height,avg_frame_rate", "-of", "json",
         str(path)], capture_output=True, check=True)
    return {s["codec_name"]: s for s in json.loads(result.stdout)["streams"]}


def assert_left_in_queue(aws):
    assert aws.messages("status") == []
    assert len(aws.queues["jobs"]) == 1
    assert "DeleteMessage" not in aws.names()


# ---------------------------------------------------------------------------
# Files
# ---------------------------------------------------------------------------
def test_normal(aws, media, tmp_path):
    add_job(aws, media, "normal.mp4")

    assert run() == 0

    assert aws.messages("status") == [complete(8)]
    assert aws.queues["jobs"] == []
    assert not worker.WORK.exists()
    low, high = probe(aws, "360p/seg_00000.ts", tmp_path), probe(aws, "720p/seg_00000.ts", tmp_path)
    assert (low["h264"]["width"], low["h264"]["height"]) == (480, 360)
    assert (high["h264"]["width"], high["h264"]["height"]) == (960, 720)
    assert "aac" in low and "aac" in high
    assert (probe(aws, "thumbnail.jpg", tmp_path)["mjpeg"]["height"]) == 360
    assert b"360p/index.m3u8" in aws.files[f"{OUT}/master.m3u8"][0]
    for key, kind in {"master.m3u8": "application/vnd.apple.mpegurl", "720p/index.m3u8": "application/vnd.apple.mpegurl",
                      "360p/seg_00001.ts": "video/mp2t", "thumbnail.jpg": "image/jpeg"}.items():
        assert aws.files[f"{OUT}/{key}"][1] == {"Content-Type": kind, "Cache-Control": "public, max-age=3600"}


def test_upload_order_and_report(aws, media):
    add_job(aws, media, "normal.mp4")
    run()

    keys = [key.removeprefix(OUT + "/") for key in aws.keys_uploaded()]
    assert len(keys) == 8
    assert all(key.endswith(".ts") for key in keys[:4])
    assert set(keys[4:7]) == {"360p/index.m3u8", "720p/index.m3u8", "thumbnail.jpg"}
    assert keys[7] == "master.m3u8"
    names = aws.names()
    last_upload = len(names) - 1 - names[::-1].index("PutObject")
    assert last_upload < names.index("SendMessage") < names.index("DeleteMessage")


def test_vertical(aws, media, tmp_path):
    add_job(aws, media, "vertical.mp4")
    assert run() == 0
    assert aws.messages("status") == [complete(8)]
    video = probe(aws, "720p/seg_00000.ts", tmp_path)["h264"]
    assert video["height"] == 720 and video["width"] < video["height"]


def test_silent(aws, media, tmp_path):
    add_job(aws, media, "silent.mp4")
    assert run() == 0
    assert aws.messages("status") == [complete(8)]
    assert list(probe(aws, "360p/seg_00000.ts", tmp_path)) == ["h264"]


def test_at_most_30_fps(aws, media, tmp_path):
    add_job(aws, media, "fast.mp4")
    assert run() == 0
    assert probe(aws, "720p/seg_00000.ts", tmp_path)["h264"]["avg_frame_rate"] == "30/1"


def test_cut_file_is_published_with_its_real_length(aws, media):
    add_job(aws, media, "cut.mp4")
    assert run() == 0

    [message] = aws.messages("status")
    assert message["type"] == "TRANSCODE_COMPLETE"
    real = worker.playlist_seconds(aws.files[f"{OUT}/360p/index.m3u8"][0].decode())
    assert 1 <= real < 6  # 10% of the 60 s it declares would be after the end
    assert message["durationSeconds"] == worker.reported_seconds(real, 900)
    assert aws.files[f"{OUT}/thumbnail.jpg"][0]


@pytest.mark.parametrize("name, max_seconds, reason", [
    ("normal.mp4", 6, "TOO_LONG"),
    ("cut.mp4", 30, "TOO_LONG"),  # by the length it declares
    ("corrupt.mp4", 900, "INVALID_VIDEO"),
    ("playlist.mp4", 900, "INVALID_VIDEO"),
    ("cover.mp4", 900, "INVALID_VIDEO"),
])
def test_rejected_before_converting(aws, media, monkeypatch, name, max_seconds, reason):
    monkeypatch.setattr(worker, "convert", lambda *_: pytest.fail("It must not convert"))
    add_job(aws, media, name, max_seconds)

    assert run() == 0

    assert aws.messages("status") == [error(reason)]
    assert aws.queues["jobs"] == []
    assert aws.keys_uploaded() == []


def test_one_second_of_tolerance(aws, media):
    add_job(aws, media, "normal.mp4", max_seconds=7)
    assert run() == 0
    assert aws.messages("status") == [complete(7)]


def test_length_is_rounded_up_without_float_errors():
    playlist = "#EXTINF:0.1,\n" * 200
    assert worker.playlist_seconds(playlist) == Decimal(20)
    assert worker.reported_seconds(Decimal(20), 900) == 20
    assert worker.reported_seconds(Decimal("20.001"), 900) == 21
    assert worker.reported_seconds(Decimal("0"), 900) == 1
    assert worker.reported_seconds(Decimal("900.4"), 900) == 900


# ---------------------------------------------------------------------------
# Failures of the conversion: reported, never repeated
# ---------------------------------------------------------------------------
def assert_transcode_failed(aws):
    assert aws.messages("status") == [error("TRANSCODE_FAILED")]
    assert aws.queues["jobs"] == []
    assert aws.keys_uploaded() == []


def test_timeout(aws, media, monkeypatch):
    # 2 s for a conversion of 300 s. The declared length is not the point here
    monkeypatch.setattr(worker, "validate", lambda *_: True)
    monkeypatch.setattr(worker, "convert_command",
                        lambda _seconds, audio, real=worker.convert_command: real(900, audio))
    add_job(aws, media, "long.mp4", max_seconds=1)
    begin = time.monotonic()
    assert run() == 0
    assert time.monotonic() - begin < 10
    assert_transcode_failed(aws)


def test_ffmpeg_out_of_memory(aws, media, monkeypatch):
    monkeypatch.setattr(worker, "validate", lambda *_: True)
    monkeypatch.setattr(worker, "FFMPEG_MEMORY_BYTES", 300_000_000)
    add_job(aws, media, "normal.mp4")
    assert run() == 0
    assert_transcode_failed(aws)


def test_incomplete_output(aws, media, monkeypatch):
    monkeypatch.setattr(worker, "thumbnail_command", lambda _: ["true"])
    add_job(aws, media, "normal.mp4")
    assert run() == 0
    assert_transcode_failed(aws)


def test_ffprobe_timeout(aws, media, monkeypatch):
    monkeypatch.setattr(worker, "PROBE_TIMEOUT_SECONDS", 0)
    add_job(aws, media, "normal.mp4")
    assert run() == 0
    assert aws.messages("status") == [error("INVALID_VIDEO")]


def test_tools_get_no_credentials_and_few_lines_are_logged(capfd, monkeypatch):
    worker.WORK.mkdir(parents=True)
    try:
        with (worker.WORK / "out").open("wb") as stdout:
            worker.Processes().run(["env"], 5, stdout)
        assert (worker.WORK / "out").read_text() == f"PATH={os.environ['PATH']}\n"
        worker.Processes().run([sys.executable, "-c", "import sys; sys.stderr.write('x\\n' * 1_000_000)"], 10)
        assert len(capfd.readouterr().out) < 10_000
    finally:
        worker.clean()


# ---------------------------------------------------------------------------
# Failures around the conversion: nothing is reported, SQS retries
# ---------------------------------------------------------------------------
@pytest.mark.parametrize("operation", ["HeadObject", "GetObject", "PutObject", "SendMessage"])
def test_aws_error_leaves_the_job(aws, media, operation):
    aws.fail.add(operation)
    add_job(aws, media, "normal.mp4")
    assert run() == 1
    assert_left_in_queue(aws)


def test_failed_upload_never_leaves_a_master(aws, media):
    aws.fail.add("PutObject")
    add_job(aws, media, "normal.mp4")
    run()
    assert not any(key.endswith("master.m3u8") for key in aws.keys_uploaded())


def test_missing_file_leaves_the_job(aws):
    aws.send("jobs", job())
    assert run() == 1
    assert_left_in_queue(aws)


def test_queue_error(aws):
    aws.fail.add("ReceiveMessage")
    assert run() == 1


@pytest.mark.parametrize("body", [
    "not json", "[]", "{}",
    json.dumps(job() | {"videoId": "../../x"}),
    json.dumps(job() | {"maxDurationSeconds": 0}),
    json.dumps(job() | {"maxDurationSeconds": True}),
    json.dumps(job() | {"maxDurationSeconds": "900"}),
    json.dumps({"videoId": VIDEO, "maxDurationSeconds": 900}),  # without etag
    json.dumps(job() | {"etag": None}),
    json.dumps(job() | {"etag": ""}),
    json.dumps(job() | {"etag": '""'}),
    json.dumps(job() | {"etag": "*"}),
])
def test_malformed_job_is_left_for_the_dlq(aws, body):
    aws.send("jobs", body)
    assert run() == 1
    assert "DeleteMessage" not in aws.names()
    assert not {"HeadObject", "GetObject"} & set(aws.names())


# ---------------------------------------------------------------------------
# Retries, several jobs and time limits
# ---------------------------------------------------------------------------
def test_already_converted_gives_the_same_message(aws, media):
    add_job(aws, media, "cut.mp4")
    run()
    [first] = aws.messages("status")
    aws.calls.clear()
    del aws.files[RAW]
    aws.send("jobs", job())

    assert run() == 0

    assert aws.messages("status") == [first, first]
    assert aws.keys_uploaded() == []


def test_empty_queue(aws):
    assert run() == 0
    assert aws.names() == ["ReceiveMessage"]


def test_continues_after_a_rejected_video(aws, media):
    add_job(aws, media, "corrupt.mp4")
    add_job(aws, media, "silent.mp4", video=OTHER_VIDEO)
    assert run() == 0
    assert aws.messages("status") == [error("INVALID_VIDEO"), complete(8, OTHER_VIDEO)]


def test_takes_no_new_jobs_after_the_limit(aws, media, monkeypatch):
    monkeypatch.setattr(worker, "NEW_JOBS_SECONDS", 0)
    add_job(aws, media, "normal.mp4")
    assert run() == 0
    assert aws.names() == []


def test_renews_the_message(aws, media, monkeypatch):
    monkeypatch.setattr(worker, "RENEW_SECONDS", 0.1)
    add_job(aws, media, "normal.mp4")
    assert run() == 0
    renewals = [d["VisibilityTimeout"] for name, d in aws.calls if name == "ChangeMessageVisibility"]
    assert renewals and set(renewals) == {300}
    assert aws.names()[-1] == "ReceiveMessage"  # none after the job was deleted


def test_no_result_after_stopping(aws, media, monkeypatch):
    """FFmpeg killed by the shutdown looks like a failed conversion, but it is not."""
    instance = worker.Worker(worker.load_settings())
    real = worker.convert

    def interrupted(*arguments):
        instance.stop(give_back=True)
        return real(*arguments)

    monkeypatch.setattr(worker, "convert", interrupted)
    add_job(aws, media, "normal.mp4")
    instance.work()
    assert instance.exit_code != 0
    assert_left_in_queue(aws)


# ---------------------------------------------------------------------------
# The exact file that was accepted
# ---------------------------------------------------------------------------
@pytest.mark.parametrize("quote", ["", '"'])
@pytest.mark.parametrize("part_bytes", [100_000, 1024**3])
def test_downloads_the_accepted_file(aws, media, monkeypatch, quote, part_bytes):
    monkeypatch.setattr(worker, "PART_BYTES", part_bytes)
    content = (media / "normal.mp4").read_bytes()
    assert len(content) > 300_000
    downloaded = []
    monkeypatch.setattr(worker, "validate", lambda *_: downloaded.append(worker.SOURCE.read_bytes()) or True)
    replace_file(aws, media, "normal.mp4")
    message = job(content)
    aws.send("jobs", message | {"etag": f"{quote}{message['etag']}{quote}"})

    assert run() == 0

    assert downloaded == [content]
    assert aws.names().count("GetObject") == -(-len(content) // part_bytes)
    assert aws.messages("status") == [complete(8)]


def test_file_replaced_before_the_download(aws, media):
    add_job(aws, media, "normal.mp4")
    replace_file(aws, media, "silent.mp4")

    assert run() == 0

    assert aws.messages("status") == [error("INVALID_VIDEO")]
    assert aws.queues["jobs"] == []
    assert "GetObject" not in aws.names()
    assert aws.keys_uploaded() == []


def test_file_replaced_in_the_middle_of_the_download(aws, media, monkeypatch):
    monkeypatch.setattr(worker, "PART_BYTES", 100_000)
    monkeypatch.setattr(worker, "TRANSFER_THREADS", 1)
    monkeypatch.setattr(worker, "validate", lambda *_: pytest.fail("It must not use a mixed file"))

    def replace(operation, _):
        if operation == "GetObject" and aws.names().count("GetObject") == 2:
            replace_file(aws, media, "silent.mp4")

    aws.before = replace
    add_job(aws, media, "normal.mp4")

    assert run() == 0

    # Two good parts, the one that noticed it and perhaps another that had already started
    assert aws.names().count("GetObject") in (3, 4)
    assert aws.messages("status") == [error("INVALID_VIDEO")]
    assert aws.queues["jobs"] == []
    assert aws.keys_uploaded() == []


def test_same_file_uploaded_again(aws, media):
    add_job(aws, media, "normal.mp4")
    replace_file(aws, media, "normal.mp4")
    assert run() == 0
    assert aws.messages("status") == [complete(8)]


def test_empty_file(aws):
    aws.files[RAW] = (b"", {})
    aws.send("jobs", job(b""))
    assert run() == 0
    assert aws.messages("status") == [error("INVALID_VIDEO")]


def test_cut_connection_is_tried_again(aws, media, monkeypatch):
    real, cuts = StreamingBody.iter_chunks, []

    def cut_once(self, size):
        if not cuts:
            cuts.append(1)
            yield b"x"
            raise worker.BotoCoreError
        yield from real(self, size)

    monkeypatch.setattr(StreamingBody, "iter_chunks", cut_once)
    add_job(aws, media, "normal.mp4")
    assert run() == 0
    assert cuts and aws.messages("status") == [complete(8)]


def test_second_worker_cannot_change_a_published_video(aws, media, monkeypatch):
    """A repeated event gives the video two jobs, and its owner replaces the file between both downloads."""
    add_job(aws, media, "normal.mp4")
    assert run() == 0
    published = {key: value for key, value in aws.files.items() if key.startswith(OUT)}

    aws.send("jobs", job((media / "normal.mp4").read_bytes()))
    replace_file(aws, media, "silent.mp4")
    # It looked for master.m3u8 before the first worker finished
    monkeypatch.setattr(worker.Worker, "converted_seconds", lambda *_: None)
    assert run() == 0

    assert {key: value for key, value in aws.files.items() if key.startswith(OUT)} == published
    assert aws.messages("status") == [complete(8), error("INVALID_VIDEO")]


# ---------------------------------------------------------------------------
# The whole process, with its exit code
# ---------------------------------------------------------------------------
def start(**limits):
    changes = "".join(f"worker.{name} = {value}; " for name, value in limits.items())
    return subprocess.Popen([sys.executable, "-u", "-c", f"import worker; {changes}worker.main()"],
                            cwd=Path(worker.__file__).parent, stdout=subprocess.PIPE, text=True)


def wait_for(process, event):
    for line in process.stdout:
        if json.loads(line)["event"] == event:
            return
    pytest.fail(f"The worker ended without {event}")


def ffmpeg_running():
    for path in Path("/proc").glob("[0-9]*/cmdline"):
        try:
            if path.read_bytes().startswith((b"ffmpeg", b"prlimit")):
                return True
        except OSError:
            pass
    return False


def test_sigterm_in_the_middle_of_a_conversion(aws, media):
    add_job(aws, media, "long.mp4")
    process = start()
    wait_for(process, "convert_started")
    time.sleep(1)
    assert ffmpeg_running()

    begin = time.monotonic()
    process.send_signal(signal.SIGTERM)
    assert process.wait(20) == 143

    assert time.monotonic() - begin < 5
    assert not ffmpeg_running()
    assert_left_in_queue(aws)
    assert aws.queues["jobs"][0]["visible_at"] <= time.time()
    assert aws.keys_uploaded() == []


def test_two_workers_with_the_same_video(aws, media):
    """A repeated event: both convert at the same time and write the same files."""
    add_job(aws, media, "normal.mp4")
    aws.send("jobs", job((media / "normal.mp4").read_bytes()))
    folders = [Path("/work/first"), Path("/work/second")]
    processes = [
        start(WORK=f"worker.Path('{f}')", SOURCE="worker.WORK / 'source.mp4'", OUTPUT="worker.WORK / 'output'",
              LONG_POLL_SECONDS=1) for f in folders]
    assert [p.wait(60) for p in processes] == [0, 0]

    assert aws.messages("status") == [complete(8), complete(8)]
    assert aws.queues["jobs"] == []
    assert aws.keys_uploaded().count(f"{OUT}/master.m3u8") == 2  # neither found it converted
    assert len(aws.uploaded) == 8
    assert all(len(contents) == 1 for contents in aws.uploaded.values())


def test_sigterm_while_waiting_for_jobs(aws):
    process = start()
    while "ReceiveMessage" not in aws.names():
        time.sleep(0.05)
    process.send_signal(signal.SIGTERM)
    assert process.wait(10) == 143


def test_lifetime(aws, media):
    add_job(aws, media, "long.mp4")
    assert start(LIFETIME_SECONDS=4).wait(20) == 124
    assert not ffmpeg_running()
    assert_left_in_queue(aws)


def test_gives_the_job_up_if_it_cannot_renew_it(aws, media):
    aws.fail.add("ChangeMessageVisibility")
    add_job(aws, media, "long.mp4")
    assert start(RENEW_SECONDS=0.5, RENEW_LIMIT_SECONDS=3).wait(20) == 1
    assert not ffmpeg_running()
    assert_left_in_queue(aws)


def test_missing_variable(monkeypatch, aws):
    monkeypatch.delenv("RAW_BUCKET")
    process = start()
    output, _ = process.communicate(timeout=20)
    assert process.returncode == 1
    assert "RAW_BUCKET" in output
