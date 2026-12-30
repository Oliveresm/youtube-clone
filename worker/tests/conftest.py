import os
import sys
from pathlib import Path

sys.path[:0] = [str(Path(__file__).parent), str(Path(__file__).parents[1])]

# Never the credentials of a real account
os.environ.update(
    AWS_DEFAULT_REGION="us-east-1",
    AWS_ACCESS_KEY_ID="test",
    AWS_SECRET_ACCESS_KEY="test",
    AWS_EC2_METADATA_DISABLED="true",
    RAW_BUCKET="raw-bucket",
    PROCESSED_BUCKET="processed-bucket",
)

import pytest

import clips
import worker
from fake_aws import FakeAws


@pytest.fixture
def aws(monkeypatch):
    fake = FakeAws().start()
    for name in ("S3", "SQS"):
        monkeypatch.setenv(f"AWS_ENDPOINT_URL_{name}", fake.url)
    for name in ("jobs", "status"):
        monkeypatch.setenv(f"{name.upper()}_QUEUE_URL", f"{fake.url}/000000000000/{name}")
    monkeypatch.setattr(worker, "LONG_POLL_SECONDS", 1)
    yield fake
    fake.server.shutdown()
    fake.server.server_close()
    worker.clean()


@pytest.fixture(scope="session")
def media(tmp_path_factory):
    folder = tmp_path_factory.mktemp("media")
    clips.clip(folder / "normal.mp4")
    clips.clip(folder / "vertical.mp4", size="480x854")
    clips.clip(folder / "silent.mp4", audio=False)
    clips.clip(folder / "fast.mp4", seconds=2, rate=60)
    clips.clip(folder / "long.mp4", seconds=300, size="1280x720")
    clips.cut_clip(folder / "cut.mp4")
    clips.audio_with_cover(folder / "cover.mp4")
    (folder / "corrupt.mp4").write_bytes(os.urandom(100_000))
    (folder / "playlist.mp4").write_text(
        "#EXTM3U\n#EXTINF:6,\nhttp://127.0.0.1:1/x.ts\n#EXT-X-ENDLIST\n")
    return folder
