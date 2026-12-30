"""No test calls AWS: Stubber answers every request and checks it against the real definition of each API."""

import dataclasses
import io
import json
import logging
import os
from types import SimpleNamespace

# Before the import, which creates the clients
os.environ.update(
    AWS_DEFAULT_REGION="us-east-1",
    AWS_ACCESS_KEY_ID="test",
    AWS_SECRET_ACCESS_KEY="test",
    AWS_EC2_METADATA_DISABLED="true",
)
os.environ.pop("AWS_PROFILE", None)

import boto3
import pytest
from botocore.awsrequest import AWSResponse
from botocore.response import StreamingBody
from botocore.stub import Stubber

import dispatcher

VIDEO = "7d0f6a52-6f0c-4c57-9d39-2f1f0c1f7a11"
OTHER_VIDEO = "0b8a6f0e-1111-4222-8333-944445555666"
BUCKET = "raw-bucket"
NOW = 1_800_000_000
JOBS = "https://sqs.us-east-1.amazonaws.com/000000000000/jobs"
ETAG = "0123456789abcdef0123456789abcdef"
STATUS = "https://sqs.us-east-1.amazonaws.com/000000000000/status"
TASK = "arn:aws:ecs:us-east-1:000000000000:task/cluster/1"
SCHEDULE = {"source": "aws.events", "detail-type": "Scheduled Event"}
VALID = {"upload-deadline": str(NOW + 60), "max-duration-seconds": "900"}

SETTINGS = {
    "ECS_CLUSTER": "cluster",
    "WORKER_TASK_FAMILY": "worker",
    "WORKER_SUBNET_IDS": "subnet-a,subnet-b",
    "WORKER_SECURITY_GROUP_ID": "sg-1",
    "JOBS_QUEUE_URL": JOBS,
    "STATUS_QUEUE_URL": STATUS,
}


class Clock:
    """Replaces the time module of the dispatcher, so that no test waits."""

    def __init__(self):
        self.elapsed = 0

    def time(self):
        return NOW + self.elapsed

    def monotonic(self):
        return self.elapsed

    def sleep(self, seconds):
        self.elapsed += seconds


class Aws:
    """The expected calls to each service, in order."""

    def __init__(self):
        self.s3 = Stubber(dispatcher.s3)
        self.sqs = Stubber(dispatcher.sqs)
        self.ecs = Stubber(dispatcher.ecs)
        self.all = (self.s3, self.sqs, self.ecs)

    def head(self, metadata, video=VIDEO):
        self.s3.add_response("head_object", {"Metadata": metadata}, {"Bucket": BUCKET, "Key": f"raw/{video}.mp4"})

    def _claim_params(self, sequencer, video):
        return {"Bucket": BUCKET, "Key": f"claims/{video}", "Body": sequencer.encode(), "IfNoneMatch": "*"}

    def claim(self, sequencer="A1", video=VIDEO):
        self.s3.add_response("put_object", {}, self._claim_params(sequencer, video))

    def claim_fails(self, status, code, sequencer="A1"):
        self.s3.add_client_error(
            "put_object", code, http_status_code=status, expected_params=self._claim_params(sequencer, VIDEO)
        )

    def existing_claim(self, sequencer):
        body = StreamingBody(io.BytesIO(sequencer.encode()), len(sequencer))
        self.s3.add_response("get_object", {"Body": body}, {"Bucket": BUCKET, "Key": f"claims/{VIDEO}"})

    def started(self, video=VIDEO):
        self._message(STATUS, {"type": "PROCESSING_STARTED", "videoId": video})

    def job(self, video=VIDEO, max_duration=900):
        self._message(JOBS, {"videoId": video, "maxDurationSeconds": max_duration, "etag": ETAG})

    def _message(self, queue, body):
        self.sqs.add_response("send_message", {}, {"QueueUrl": queue, "MessageBody": json.dumps(body)})

    def visible(self, count):
        self.sqs.add_response(
            "get_queue_attributes",
            {"Attributes": {"ApproximateNumberOfMessages": str(count)}},
            {"QueueUrl": JOBS, "AttributeNames": ["ApproximateNumberOfMessages"]},
        )

    def tasks(self, *arns):
        self.ecs.add_response(
            "list_tasks",
            {"taskArns": list(arns)},
            {"cluster": "cluster", "family": "worker", "desiredStatus": "RUNNING"},
        )

    def run(self, response=None):
        self.ecs.add_response("run_task", response or {"tasks": [{"taskArn": TASK}], "failures": []}, RUN_TASK)

    def accepted(self, video=VIDEO, sequencer="A1"):
        self.head(VALID, video)
        self.claim(sequencer, video)
        self.started(video)
        self.job(video)

    def done(self):
        for stub in self.all:
            stub.assert_no_pending_responses()


RUN_TASK = {
    "cluster": "cluster",
    "taskDefinition": "worker",
    "count": 1,
    "capacityProviderStrategy": [{"capacityProvider": "FARGATE_SPOT", "weight": 1}],
    "networkConfiguration": {
        "awsvpcConfiguration": {
            "subnets": ["subnet-a", "subnet-b"],
            "securityGroups": ["sg-1"],
            "assignPublicIp": "ENABLED",
        }
    },
}


@pytest.fixture(autouse=True)
def clock(monkeypatch):
    for name, value in SETTINGS.items():
        monkeypatch.setenv(name, value)
    clock = Clock()
    monkeypatch.setattr(dispatcher, "time", clock)
    return clock


@pytest.fixture
def aws():
    aws = Aws()
    for stub in aws.all:
        stub.activate()
    yield aws
    for stub in aws.all:
        stub.deactivate()


def upload(key=f"raw/{VIDEO}.mp4", sequencer="A1", etag=ETAG):
    file = {"key": key, "sequencer": sequencer, "eTag": etag}
    return {"Records": [{"s3": {"bucket": {"name": BUCKET}, "object": file}}]}


def errors(caplog):
    return [r.getMessage() for r in caplog.records if r.levelno >= logging.ERROR]


# --- Valid uploads ---------------------------------------------------------


def test_valid_upload_is_queued_and_starts_a_worker(aws, caplog):
    aws.accepted()
    aws.tasks()
    aws.run()
    aws.tasks(TASK)
    dispatcher.handler(upload(), None)
    aws.done()
    assert errors(caplog) == []


def test_job_carries_the_signed_duration(aws):
    aws.head(VALID | {"max-duration-seconds": "3600"})
    aws.claim()
    aws.started()
    aws.job(max_duration=3600)
    aws.tasks(TASK)
    dispatcher.handler(upload(), None)
    aws.done()


def test_running_worker_is_not_duplicated(aws, caplog):
    aws.accepted()
    aws.tasks(TASK)
    dispatcher.handler(upload(), None)
    aws.done()
    assert errors(caplog) == []


def test_two_uploads_start_one_worker(aws, caplog):
    aws.accepted()
    aws.tasks()
    aws.run()
    aws.tasks(TASK)
    aws.accepted(OTHER_VIDEO, "B2")
    aws.tasks(TASK)
    dispatcher.handler(upload(), None)
    dispatcher.handler(upload(f"raw/{OTHER_VIDEO}.mp4", "B2"), None)
    aws.done()
    assert errors(caplog) == []


def test_two_uploads_at_once_can_start_one_worker_each(aws, caplog):
    """Accepted: neither run sees the task of the other. Each one starts one at most."""
    aws.accepted()
    aws.tasks()
    aws.run()
    aws.tasks(TASK)
    aws.accepted(OTHER_VIDEO, "B2")
    aws.tasks()
    aws.run()
    aws.tasks(TASK, TASK + "2")
    dispatcher.handler(upload(), None)
    dispatcher.handler(upload(f"raw/{OTHER_VIDEO}.mp4", "B2"), None)
    aws.done()
    assert errors(caplog) == []


def test_etag_with_quotes_is_sent_without_them(aws):
    aws.accepted()
    aws.tasks(TASK)
    dispatcher.handler(upload(etag=f'"{ETAG}"'), None)
    aws.done()


def test_event_without_etag_fails_before_accepting_the_video(aws):
    event = upload()
    del event["Records"][0]["s3"]["object"]["eTag"]
    with pytest.raises(KeyError, match="eTag"):
        dispatcher.handler(event, None)
    aws.done()


def test_waits_until_ecs_lists_the_new_task(aws, clock):
    aws.accepted()
    aws.tasks()
    aws.run()
    aws.tasks()
    aws.tasks()
    aws.tasks(TASK)
    dispatcher.handler(upload(), None)
    aws.done()
    assert clock.elapsed == 4


def test_stops_waiting_for_a_task_that_ecs_does_not_list(aws, clock, caplog):
    aws.visible(1)
    aws.tasks()
    aws.run()
    for _ in range(16):
        aws.tasks()
    dispatcher.handler(SCHEDULE, None)
    aws.done()
    assert clock.elapsed == 30
    assert "does not list the new worker" in caplog.text


# --- Files that are ignored ------------------------------------------------


@pytest.mark.parametrize(
    "metadata",
    [
        {},
        {"max-duration-seconds": "900"},
        {"upload-deadline": str(NOW + 60)},
        VALID | {"upload-deadline": str(NOW - 1)},
        VALID | {"upload-deadline": "tomorrow"},
        VALID | {"upload-deadline": ""},
        VALID | {"upload-deadline": "-5"},
        VALID | {"max-duration-seconds": "0"},
        VALID | {"max-duration-seconds": "9.5"},
    ],
)
def test_file_without_a_valid_permission_is_ignored(aws, metadata):
    aws.head(metadata)
    dispatcher.handler(upload(), None)
    aws.done()


@pytest.mark.parametrize(
    "key",
    [
        "raw/video.mp4",
        f"raw/{VIDEO}.mov",
        f"raw/{VIDEO}.mp4.mp4",
        f"raw/x/{VIDEO}.mp4",
        f"raw/{VIDEO.upper()}.mp4",
        f"claims/{VIDEO}",
        f"raw/{VIDEO}.mp4%0A",
    ],
)
def test_other_keys_are_ignored_without_calling_aws(aws, key):
    dispatcher.handler(upload(key), None)
    aws.done()


# --- Repeated events -------------------------------------------------------


def test_retry_of_the_same_event_continues(aws):
    aws.head(VALID)
    aws.claim_fails(412, "PreconditionFailed")
    aws.existing_claim("A1")
    aws.started()
    aws.job()
    aws.tasks(TASK)
    dispatcher.handler(upload(), None)
    aws.done()


def test_second_upload_of_the_same_video_is_ignored(aws):
    aws.head(VALID)
    aws.claim_fails(412, "PreconditionFailed", "B2")
    aws.existing_claim("A1")
    dispatcher.handler(upload(sequencer="B2"), None)
    aws.done()


def test_two_claims_at_once_are_left_to_the_retry_of_lambda(aws):
    aws.head(VALID)
    aws.claim_fails(409, "ConditionalRequestConflict")
    with pytest.raises(dispatcher.ClientError):
        dispatcher.handler(upload(), None)
    aws.done()


# --- The worker cannot be started ------------------------------------------

NO_SPOT = "Capacity is unavailable at this time"


def run_fails_with(code, message):
    return lambda aws: (aws.tasks(), aws.ecs.add_client_error("run_task", code, message))


def run_returns_failures(aws):
    aws.tasks()
    aws.run({"tasks": [], "failures": [{"reason": NO_SPOT}]})


def list_fails(aws):
    aws.ecs.add_client_error("list_tasks", "ServerException", "ECS is down")


LAUNCH_FAILURES = [
    pytest.param(run_fails_with("ClientException", NO_SPOT), NO_SPOT, id="no-spot-exception"),
    pytest.param(run_returns_failures, NO_SPOT, id="no-spot-failures"),
    pytest.param(run_fails_with("AccessDeniedException", "not allowed"), "not allowed", id="permission"),
    pytest.param(list_fails, "ECS is down", id="list-tasks"),
]


@pytest.mark.parametrize("fail, cause", LAUNCH_FAILURES)
def test_launch_failure_after_an_upload_ends_well(aws, caplog, fail, cause):
    aws.accepted()
    fail(aws)
    dispatcher.handler(upload(), None)
    aws.done()
    assert len(errors(caplog)) == 1
    assert cause in errors(caplog)[0]


@pytest.mark.parametrize("fail, cause", LAUNCH_FAILURES)
def test_launch_failure_in_the_schedule_ends_well_and_is_retried(aws, caplog, fail, cause):
    aws.visible(1)
    fail(aws)
    dispatcher.handler(SCHEDULE, None)
    assert len(errors(caplog)) == 1
    assert cause in errors(caplog)[0]

    aws.visible(1)
    aws.tasks()
    aws.run()
    aws.tasks(TASK)
    dispatcher.handler(SCHEDULE, None)
    aws.done()
    assert len(errors(caplog)) == 1


def test_bug_while_starting_the_worker_is_not_hidden(aws, monkeypatch):
    aws.visible(1)
    aws.tasks()
    aws.ecs.add_response("run_task", {})
    # A number where the API expects text
    settings = dataclasses.replace(dispatcher.load_settings(), security_group_id=5)
    monkeypatch.setattr(dispatcher, "load_settings", lambda: settings)
    with pytest.raises(dispatcher.ParamValidationError):
        dispatcher.handler(SCHEDULE, None)


def test_retries_of_boto3_cannot_start_a_second_task():
    """boto3 adds a token to each call and repeats it in its own retries, so ECS starts only one task."""
    sent = []

    def answer(request, **kwargs):
        sent.append(json.loads(request.body)["clientToken"])
        return AWSResponse(request.url, 500 if len(sent) == 1 else 200, {}, SimpleNamespace(stream=lambda: [b"{}"]))

    ecs = boto3.client("ecs", config=dispatcher._AWS)
    ecs.meta.events.register("before-send.ecs.RunTask", answer)
    ecs.run_task(taskDefinition="worker")
    assert len(sent) == 2
    assert sent[0] == sent[1]


# --- Schedule --------------------------------------------------------------


def test_schedule_does_nothing_with_an_empty_queue(aws):
    aws.visible(0)
    dispatcher.handler(SCHEDULE, None)
    aws.done()


def test_schedule_starts_a_worker_for_pending_jobs(aws, caplog):
    aws.visible(2)
    aws.tasks()
    aws.run()
    aws.tasks(TASK)
    dispatcher.handler(SCHEDULE, None)
    aws.done()
    assert errors(caplog) == []


def test_schedule_does_not_duplicate_a_running_worker(aws):
    aws.visible(1)
    aws.tasks(TASK)
    dispatcher.handler(SCHEDULE, None)
    aws.done()


# --- Failures that reach OnFailure -----------------------------------------


def head_fails(aws):
    aws.s3.add_client_error("head_object", "InternalError", http_status_code=500)


def status_fails(aws):
    aws.head(VALID)
    aws.claim()
    aws.sqs.add_client_error("send_message", "ServiceUnavailable")


def jobs_fails(aws):
    aws.head(VALID)
    aws.claim()
    aws.started()
    aws.sqs.add_client_error("send_message", "ServiceUnavailable")


@pytest.mark.parametrize("fail", [head_fails, status_fails, jobs_fails])
def test_s3_and_sqs_failures_end_with_an_error(aws, fail):
    fail(aws)
    with pytest.raises(dispatcher.ClientError):
        dispatcher.handler(upload(), None)
    aws.done()


def test_schedule_ends_with_an_error_if_the_queue_does_not_answer(aws):
    aws.sqs.add_client_error("get_queue_attributes", "ServiceUnavailable")
    with pytest.raises(dispatcher.ClientError):
        dispatcher.handler(SCHEDULE, None)
    aws.done()


@pytest.mark.parametrize("name", SETTINGS)
def test_missing_setting_fails_before_calling_aws(aws, monkeypatch, name):
    monkeypatch.delenv(name)
    with pytest.raises(RuntimeError, match=name):
        dispatcher.handler(upload(), None)
    aws.done()


@pytest.mark.parametrize("event", [None, {}, {"source": "other"}])
def test_unknown_event_fails(aws, event):
    with pytest.raises(ValueError, match="Unknown event"):
        dispatcher.handler(event, None)


def test_s3_test_event_is_ignored(aws):
    dispatcher.handler({"Service": "Amazon S3", "Event": "s3:TestEvent", "Bucket": BUCKET}, None)
    aws.done()
