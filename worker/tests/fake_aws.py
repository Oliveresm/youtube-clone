"""A small S3 and SQS in memory, with only the operations of the worker. boto3 talks to it over HTTP, so the
tests use the real clients and never call AWS. Run as a program, it is the S3 of compose.yaml."""

import hashlib
import json
import re
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


def etag(content):
    return f'"{hashlib.md5(content).hexdigest()}"'


class FakeAws:
    def __init__(self, port=0, host="127.0.0.1"):
        self.lock = threading.Lock()
        self.files = {}  # "bucket/key" -> (content, headers)
        self.queues = {"jobs": [], "status": []}
        self.calls = []  # (operation, detail), in order
        self.uploaded = {}  # "bucket/key" -> the different contents it has had
        self.fail = set()  # operations that answer 500
        self.before = lambda operation, detail: None  # lets a test act in the middle
        self.server = ThreadingHTTPServer((host, port), self.handler())
        self.server.daemon_threads = True
        self.url = f"http://127.0.0.1:{self.server.server_address[1]}"

    def start(self):
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        return self

    def names(self):
        return [name for name, _ in self.calls]

    def keys_uploaded(self):
        return [detail for name, detail in self.calls if name == "PutObject"]

    # -- SQS ------------------------------------------------------------
    def send(self, queue, body):
        text = body if isinstance(body, str) else json.dumps(body)
        with self.lock:
            self.queues[queue].append({"body": text, "receipt": None, "visible_at": 0, "count": 0})

    def messages(self, queue):
        with self.lock:
            return [json.loads(m["body"]) for m in self.queues[queue]]

    def sqs(self, operation, request):
        queue = request["QueueUrl"].rsplit("/", 1)[1]
        if operation == "SendMessage":
            self.send(queue, request["MessageBody"])
            return {"MessageId": str(uuid.uuid4())}
        if operation == "ReceiveMessage":
            limit = time.time() + request["WaitTimeSeconds"]
            while True:
                with self.lock:
                    for m in self.queues[queue]:
                        if m["visible_at"] <= time.time():
                            m.update(receipt=str(uuid.uuid4()), count=m["count"] + 1,
                                     visible_at=time.time() + request["VisibilityTimeout"])
                            return {"Messages": [{
                                "MessageId": "1", "ReceiptHandle": m["receipt"], "Body": m["body"],
                                "Attributes": {"ApproximateReceiveCount": str(m["count"])}}]}
                if time.time() >= limit:
                    return {}
                time.sleep(0.05)
        with self.lock:
            message = next(m for m in self.queues[queue] if m["receipt"] == request["ReceiptHandle"])
            if operation == "DeleteMessage":
                self.queues[queue].remove(message)
            elif operation == "ChangeMessageVisibility":
                message["visible_at"] = time.time() + request["VisibilityTimeout"]
            else:
                raise NotImplementedError(operation)
        return {}

    # -- HTTP -----------------------------------------------------------
    def handler(fake):
        class Handler(BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"

            def log_message(self, *_):
                pass

            def answer(self, status, content=b"", headers=None, length=None):
                self.send_response(status)
                for name, value in (headers or {}).items():
                    self.send_header(name, value)
                self.send_header("Content-Length", str(len(content) if length is None else length))
                self.end_headers()
                if self.command != "HEAD":
                    self.wfile.write(content)

            def record(self, operation, detail):
                """True if the operation must fail."""
                fake.before(operation, detail)
                fake.calls.append((operation, detail))
                if operation in fake.fail:
                    self.answer(500)
                    return True

            def body(self):
                return self.rfile.read(int(self.headers.get("Content-Length", 0)))

            def do_POST(self):
                operation = self.headers["X-Amz-Target"].split(".")[1]
                request = json.loads(self.body())
                if not self.record(operation, request):
                    self.answer(200, json.dumps(fake.sqs(operation, request)).encode(),
                                {"Content-Type": "application/x-amz-json-1.0"})

            def do_PUT(self):
                content, path = self.body(), self.path.partition("?")[0][1:]
                if not self.record("PutObject", path):
                    headers = {n: self.headers[n] for n in ("Content-Type", "Cache-Control") if self.headers[n]}
                    fake.files[path] = (content, headers)
                    fake.uploaded.setdefault(path, set()).add(content)
                    self.answer(200, headers={"ETag": etag(content)})

            def do_HEAD(self):
                self.read("HeadObject")

            def do_GET(self):
                self.read("GetObject")

            def read(self, operation):
                path = self.path.partition("?")[0][1:]
                if self.record(operation, path):
                    return
                if path not in fake.files:
                    self.answer(404)
                    return
                content, headers = fake.files[path]
                expected = self.headers.get("If-Match")
                if expected and expected != etag(content):
                    self.answer(412)
                    return
                headers = {**headers, "ETag": etag(content), "Last-Modified": "Wed, 30 Dec 2026 00:00:00 GMT"}
                wanted = re.fullmatch(r"bytes=(\d+)-(\d*)", self.headers.get("Range", ""))
                if wanted:
                    first, last = int(wanted[1]), min(int(wanted[2] or len(content)), len(content) - 1)
                    headers["Content-Range"] = f"bytes {first}-{last}/{len(content)}"
                    self.answer(206, content[first:last + 1], headers)
                else:
                    self.answer(200, content, headers, len(content))

        return Handler


if __name__ == "__main__":
    fake = FakeAws(port=9000)
    print("Fake S3 ready", flush=True)
    fake.server.serve_forever()
