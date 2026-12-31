"""Creates the sample video that the local site plays for every id, with the conversion of the real worker."""

import shutil
from pathlib import Path

import clips
import worker

TARGET = Path("/sample")
MAX_SECONDS = 900

worker.clean()
worker.WORK.mkdir(parents=True)
clips.clip(worker.SOURCE, seconds=30, size="1280x720")
processes = worker.Processes()
worker.convert(processes, MAX_SECONDS, worker.validate(processes, MAX_SECONDS))

# The folder itself is mounted, so only its content can be replaced
for old in TARGET.iterdir():
    shutil.rmtree(old) if old.is_dir() else old.unlink()
shutil.copytree(worker.OUTPUT, TARGET, dirs_exist_ok=True)
print("Sample video created in frontend/sample-video")
