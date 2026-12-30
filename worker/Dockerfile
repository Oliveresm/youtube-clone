FROM python:3.13-slim-trixie AS base
RUN apt-get update \
    && apt-get install -y --no-install-recommends ffmpeg \
    && rm -rf /var/lib/apt/lists/* \
    && useradd --system --uid 10001 --user-group --no-create-home --shell /usr/sbin/nologin worker \
    && install -d -o worker -g worker /work
WORKDIR /app
COPY requirements.txt ./
RUN pip install --no-cache-dir -r requirements.txt
# Owned by root: the worker cannot change its own code
COPY worker.py ./

FROM base AS test
COPY requirements-dev.txt ./
RUN pip install --no-cache-dir -r requirements-dev.txt
COPY tests tests
USER 10001:10001
ENV PYTHONDONTWRITEBYTECODE=1
CMD ["python", "-m", "pytest", "-q", "-p", "no:cacheprovider"]

FROM base AS final
USER 10001:10001
# Exec form: Python is PID 1 and receives SIGTERM
ENTRYPOINT ["python", "-u", "/app/worker.py"]
