"""Puts jobs in the local services of compose.yaml and checks what the worker left there."""

import hashlib
import json
import os
import sys
import tempfile
from pathlib import Path

import boto3
from botocore.config import Config

import clips

VIDEOS = {
    "normal": "00000000-0000-4000-8000-000000000001",
    "vertical": "00000000-0000-4000-8000-000000000002",
    "silent": "00000000-0000-4000-8000-000000000003",
    "cut": "00000000-0000-4000-8000-000000000004",
    "corrupt": "00000000-0000-4000-8000-000000000005",
    "too_long": "00000000-0000-4000-8000-000000000006",
    "replaced": "00000000-0000-4000-8000-000000000008",
}
LONG = "00000000-0000-4000-8000-000000000007"

config = Config(retries={"mode": "standard", "total_max_attempts": 8})
s3 = boto3.client("s3", config=config)
sqs = boto3.client("sqs", config=config)
jobs, status = os.environ["JOBS_QUEUE_URL"], os.environ["STATUS_QUEUE_URL"]


def add(path, video_id, max_seconds=900):
    content = path.read_bytes()
    s3.put_object(Bucket=os.environ["RAW_BUCKET"], Key=f"raw/{video_id}.mp4", Body=content)
    # The same message as the dispatcher
    job = {"videoId": video_id, "maxDurationSeconds": max_seconds, "etag": hashlib.md5(content).hexdigest()}
    sqs.send_message(QueueUrl=jobs, MessageBody=json.dumps(job))


def load():
    folder = Path(tempfile.mkdtemp())
    add(clips.clip(folder / "normal.mp4"), VIDEOS["normal"])
    add(clips.clip(folder / "vertical.mp4", size="480x854"), VIDEOS["vertical"])
    add(clips.clip(folder / "silent.mp4", audio=False), VIDEOS["silent"])
    add(clips.cut_clip(folder / "cut.mp4"), VIDEOS["cut"])
    corrupt = folder / "corrupt.mp4"
    corrupt.write_bytes(os.urandom(100_000))
    add(corrupt, VIDEOS["corrupt"])
    add(folder / "normal.mp4", VIDEOS["too_long"], max_seconds=5)
    add(folder / "normal.mp4", VIDEOS["replaced"])
    other = (folder / "silent.mp4").read_bytes()
    s3.put_object(Bucket=os.environ["RAW_BUCKET"], Key=f"raw/{VIDEOS['replaced']}.mp4", Body=other)


def load_long():
    add(clips.clip(Path(tempfile.mkdtemp()) / "long.mp4", seconds=300, size="1920x1080"), LONG)


def results():
    found = {}
    while messages := sqs.receive_message(QueueUrl=status, MaxNumberOfMessages=10, WaitTimeSeconds=1).get("Messages"):
        for message in messages:
            body = json.loads(message["Body"])
            assert body["videoId"] not in found, "Repeated result"
            found[body.pop("videoId")] = body
            sqs.delete_message(QueueUrl=status, ReceiptHandle=message["ReceiptHandle"])
    return found


def waiting_jobs():
    names = ["ApproximateNumberOfMessages", "ApproximateNumberOfMessagesNotVisible"]
    attributes = sqs.get_queue_attributes(QueueUrl=jobs, AttributeNames=names)["Attributes"]
    return [int(attributes[name]) for name in names]


def is_published(video_id):
    try:
        s3.head_object(Bucket=os.environ["PROCESSED_BUCKET"], Key=f"videos/{video_id}/master.m3u8")
        return True
    except s3.exceptions.ClientError:
        return False


def verify():
    found = results()
    cut = found[VIDEOS["cut"]]
    assert cut["type"] == "TRANSCODE_COMPLETE" and cut["durationSeconds"] < 10, cut
    complete = {"type": "TRANSCODE_COMPLETE", "durationSeconds": 8}
    assert found == {
        VIDEOS["normal"]: complete, VIDEOS["vertical"]: complete, VIDEOS["silent"]: complete, VIDEOS["cut"]: cut,
        VIDEOS["corrupt"]: {"type": "TRANSCODE_ERROR", "reason": "INVALID_VIDEO"},
        VIDEOS["too_long"]: {"type": "TRANSCODE_ERROR", "reason": "TOO_LONG"},
        VIDEOS["replaced"]: {"type": "TRANSCODE_ERROR", "reason": "INVALID_VIDEO"},
    }, found
    published = {name for name, video_id in VIDEOS.items() if is_published(video_id)}
    assert published == {"normal", "vertical", "silent", "cut"}, published
    assert waiting_jobs() == [0, 0]


def interrupted():
    assert results() == {}
    assert not is_published(LONG)
    # Visible at once, without waiting for the 5 minutes
    assert waiting_jobs() == [1, 0], waiting_jobs()


def verify_long():
    assert results() == {LONG: {"type": "TRANSCODE_COMPLETE", "durationSeconds": 300}}
    assert is_published(LONG)
    assert waiting_jobs() == [0, 0]


actions = {"load": load, "verify": verify, "load-long": load_long, "interrupted": interrupted,
           "verify-long": verify_long}
actions[sys.argv[1]]()
print(f"{sys.argv[1]}: OK")
