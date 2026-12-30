"""Accepts uploaded videos and starts the worker that converts them (docs/worker-contract.md section 2).

It has two triggers: the S3 event of a new file, and a schedule that retries what could not be started.
It normally keeps a single worker. Two runs at the same time can start one each, which is safe: every job is tied
to the exact file that was accepted, and a worker without jobs exits.
"""

import json
import logging
import os
import re
import time
from dataclasses import dataclass
from urllib.parse import unquote_plus

import boto3
from botocore.config import Config
from botocore.exceptions import BotoCoreError, ClientError, ParamValidationError

log = logging.getLogger("dispatcher")
log.setLevel(logging.INFO)

# Short waits: the function has 60 s, and Lambda or the schedule try again later.
_AWS = Config(connect_timeout=3, read_timeout=5, retries={"mode": "standard", "total_max_attempts": 2})
s3 = boto3.client("s3", config=_AWS)
sqs = boto3.client("sqs", config=_AWS)
ecs = boto3.client("ecs", config=_AWS)

RAW_KEY = re.compile(r"raw/([0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})\.mp4")
SECONDS = re.compile(r"[0-9]{1,12}")

# How long to wait for ECS to show a task that was just started.
VISIBLE_TIMEOUT_SECONDS = 30
VISIBLE_POLL_SECONDS = 2


@dataclass(frozen=True)
class Settings:
    cluster: str
    task_family: str
    subnet_ids: list[str]
    security_group_id: str
    jobs_queue_url: str
    status_queue_url: str


def load_settings() -> Settings:
    names = (
        "ECS_CLUSTER",
        "WORKER_TASK_FAMILY",
        "WORKER_SUBNET_IDS",
        "WORKER_SECURITY_GROUP_ID",
        "JOBS_QUEUE_URL",
        "STATUS_QUEUE_URL",
    )
    missing = [name for name in names if not os.environ.get(name)]
    if missing:
        raise RuntimeError("Missing environment variables: " + ", ".join(missing))
    cluster, family, subnets, security_group, jobs, status = (os.environ[name] for name in names)
    return Settings(cluster, family, subnets.split(","), security_group, jobs, status)


def handler(event, context):
    # First of all, so that a missing value never leaves an upload half accepted
    settings = load_settings()
    event = event or {}

    if event.get("Event") == "s3:TestEvent":
        log.info("Test event of S3 ignored")
    elif event.get("source") == "aws.events":
        if has_visible_jobs(settings):
            start_worker_if_needed(settings)
    elif event.get("Records"):
        for record in event["Records"]:
            if accept_upload(settings, record["s3"]):
                # The number of visible messages can take a minute to count the new job, so it is not checked
                start_worker_if_needed(settings)
    else:
        raise ValueError("Unknown event")


# ---------------------------------------------------------------------------
# Uploads
# ---------------------------------------------------------------------------
def accept_upload(settings: Settings, record: dict) -> bool:
    """Queues the video, only once per video. Returns False if the file must be ignored."""
    bucket = record["bucket"]["name"]
    key = unquote_plus(record["object"]["key"])
    sequencer = record["object"]["sequencer"]
    # Of the event and not of head_object, which could already see another file. S3 sends it without quotes
    etag = record["object"]["eTag"].strip('"')

    match = RAW_KEY.fullmatch(key)
    if match is None:
        log.warning("Ignored %r: not the key of an upload", key)
        return False
    video_id = match.group(1)

    metadata = s3.head_object(Bucket=bucket, Key=key)["Metadata"]
    deadline = seconds(metadata.get("upload-deadline"))
    max_duration = seconds(metadata.get("max-duration-seconds"))
    if deadline is None or max_duration is None:
        log.warning("Ignored video %s: its signed metadata is missing or not valid", video_id)
        return False
    if time.time() > deadline:
        log.warning("Ignored video %s: uploaded after its deadline", video_id)
        return False

    if not claim(bucket, video_id, sequencer):
        log.warning("Ignored video %s: it was already uploaded before", video_id)
        return False

    # In this order, no video is converted without the backend having counted it
    send(settings.status_queue_url, {"type": "PROCESSING_STARTED", "videoId": video_id})
    send(settings.jobs_queue_url, {"videoId": video_id, "maxDurationSeconds": max_duration, "etag": etag})
    log.info("Video %s queued", video_id)
    return True


def seconds(text: str | None) -> int | None:
    """A positive number of seconds, or None."""
    if text is None or SECONDS.fullmatch(text) is None:
        return None
    return int(text) or None


def claim(bucket: str, video_id: str, sequencer: str) -> bool:
    """True if this event owns the video: it is the first one, or a retry of the first one."""
    key = f"claims/{video_id}"
    try:
        s3.put_object(Bucket=bucket, Key=key, Body=sequencer.encode(), IfNoneMatch="*")
        return True
    except ClientError as e:
        # Any other error, such as a 409 for two writes at once, is left to the retries of Lambda
        if e.response["ResponseMetadata"]["HTTPStatusCode"] != 412:
            raise
    owner = s3.get_object(Bucket=bucket, Key=key)["Body"].read().decode()
    return owner == sequencer


def send(queue_url: str, message: dict) -> None:
    sqs.send_message(QueueUrl=queue_url, MessageBody=json.dumps(message))


# ---------------------------------------------------------------------------
# Worker
# ---------------------------------------------------------------------------
def has_visible_jobs(settings: Settings) -> bool:
    name = "ApproximateNumberOfMessages"
    answer = sqs.get_queue_attributes(QueueUrl=settings.jobs_queue_url, AttributeNames=[name])
    return int(answer["Attributes"][name]) > 0


def start_worker_if_needed(settings: Settings) -> None:
    """Never fails because of ECS: the job stays in the queue and the next scheduled run tries again.

    An error here would make Lambda repeat the S3 event and queue the same job again. The alarm on the age of
    the jobs queue is what warns the admin.
    """
    try:
        if worker_exists(settings):
            log.info("A worker is already running")
            return
        run_worker(settings)
    except ParamValidationError:
        # A bug in this file, not an answer of AWS
        raise
    except (ClientError, BotoCoreError) as e:
        log.error("Could not start the worker, the job stays in the queue: %s", e)


def worker_exists(settings: Settings) -> bool:
    # RUNNING is the desired status, so it includes the tasks that are still starting
    answer = ecs.list_tasks(cluster=settings.cluster, family=settings.task_family, desiredStatus="RUNNING")
    return bool(answer["taskArns"])


def run_worker(settings: Settings) -> None:
    answer = ecs.run_task(
        cluster=settings.cluster,
        taskDefinition=settings.task_family,
        count=1,
        capacityProviderStrategy=[{"capacityProvider": "FARGATE_SPOT", "weight": 1}],
        networkConfiguration={
            "awsvpcConfiguration": {
                "subnets": settings.subnet_ids,
                "securityGroups": [settings.security_group_id],
                # There is no NAT Gateway
                "assignPublicIp": "ENABLED",
            }
        },
    )
    if not answer.get("tasks"):
        log.error("Could not start the worker, the job stays in the queue: %s", answer.get("failures"))
        return
    log.info("Worker started: %s", answer["tasks"][0]["taskArn"])

    # ECS can take a moment to list a new task. Until it does, a later run could start another one
    limit = time.monotonic() + VISIBLE_TIMEOUT_SECONDS
    while not worker_exists(settings):
        if time.monotonic() >= limit:
            log.warning("ECS does not list the new worker yet")
            return
        time.sleep(VISIBLE_POLL_SECONDS)
