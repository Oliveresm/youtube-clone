FROM python:3.13-slim-trixie

RUN apt-get update \
 && apt-get install -y --no-install-recommends ffmpeg \
 && rm -rf /var/lib/apt/lists/* \
 && pip install --no-cache-dir boto3==1.45.9 \
 && useradd --system --uid 10001 worker \
 && install -d -o worker /work

COPY transcode.py /app/transcode.py

USER worker

# Exec form: Python is the main process, so it receives SIGTERM.
ENTRYPOINT ["python", "-u", "/app/transcode.py"]
