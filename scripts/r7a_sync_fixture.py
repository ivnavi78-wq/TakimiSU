"""Disposable SyncYomi fixture for isolated emulator profiles. Loopback, RAM only."""
import sys
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

LOCK = threading.Lock()
WAITING = threading.Event()
SNAPSHOT = None
VERSION = 0
MARKER = "synthetic-sync-credential"
LOG_MARKER = "fixture-log-private-82fc9"


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *args):
        pass

    def reply(self, status, body=b"", etag=None):
        self.send_response(status)
        # One connection per exchange. OkHttp must not reuse the event socket for a GET.
        self.send_header("Connection", "close")
        if status != 204:
            self.send_header("Content-Length", str(len(body)))
        if etag:
            self.send_header("ETag", etag)
        self.end_headers()
        if body:
            self.wfile.write(body)

    def authorized(self):
        return self.headers.get("X-API-Token") == MARKER

    def revision(self):
        # Paired clients include older builds which only accept quoted ETags.
        if self.path.startswith("/shared/"):
            return f'"{VERSION}"'
        if VERSION % 2:
            return f"uuid=00000000-0000-4000-8000-{VERSION:012d}"
        return f"seq={VERSION}"

    def do_POST(self):
        global SNAPSHOT
        if self.path == "/api/sync/v2/merge":
            if (not self.authorized() or self.headers.get("X-Device-ID") != "takimisu-v1-bootstrap"
                    or self.headers.get("Content-Length") != "0" or self.headers.get("X-Sync-Full") is not None):
                return self.reply(400)
            with LOCK:
                if SNAPSHOT is None:
                    SNAPSHOT = b""
                return self.reply(200, etag=self.revision())
        size = int(self.headers.get("Content-Length", -1))
        if not 0 < size <= 4096 or len(self.rfile.read(size)) != size:
            return self.reply(400)
        self.reply(204 if self.authorized() and self.path.endswith("/api/sync/event") else 403)

    def do_GET(self):
        if self.path == "/privacy/start?query=" + LOG_MARKER:
            if self.headers.get("Authorization") != "Bearer " + LOG_MARKER:
                return self.reply(403)
            self.send_response(302)
            self.send_header("Location", "/privacy/finish?redirect=" + LOG_MARKER)
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        if self.path == "/privacy/finish?redirect=" + LOG_MARKER:
            return self.reply(200, LOG_MARKER.encode())
        if self.path == "/waiting":
            return self.reply(200, b"yes" if WAITING.is_set() else b"no")
        if not self.authorized() or not self.path.endswith("/api/sync/content"):
            return self.reply(403)
        if self.path.startswith("/hold/"):
            self.close_connection = True
            WAITING.set()
            self.connection.settimeout(20)
            try:
                self.connection.recv(1)
            except OSError:
                pass
            return
        with LOCK:
            if SNAPSHOT is None:
                if self.path == "/api/sync/content":
                    self.send_response(404)
                    self.send_header("Deprecation", "true")
                    self.send_header("Content-Length", "0")
                    self.end_headers()
                    return
                return self.reply(404)
            self.reply(200, SNAPSHOT, self.revision())

    def do_PUT(self):
        global SNAPSHOT, VERSION
        if not self.authorized() or not self.path.endswith("/api/sync/content"):
            return self.reply(403)
        size = int(self.headers.get("Content-Length", -1))
        if not 0 < size < 1024 * 1024:
            return self.reply(400)
        data = self.rfile.read(size)
        if len(data) != size or MARKER.encode() in data or b"/excluded-entry" in data:
            return self.reply(422)
        with LOCK:
            if SNAPSHOT is None:
                if self.headers.get("If-None-Match") != "*":
                    return self.reply(428)
            elif self.headers.get("If-Match") != self.revision():
                return self.reply(412)
            if self.path.startswith("/conflict/"):
                return self.reply(412)
            SNAPSHOT = data
            VERSION += 1
            if self.path.startswith("/lost/"):
                self.close_connection = True
                return
            self.reply(204)


def check_logs(method, lines):
    # Scan only synthetic emulator fixtures. Do not publish the log or a matched value.
    markers = (MARKER, LOG_MARKER, "api-fixture", "dav-fixture", "access-one", "refresh-one", "access-two",
               "refresh-two", "new-access", "new-refresh", "invalid-fixture", "legacy-marker", "fixture-private",
               "fixture-access", "fixture-refresh", "fixture-next", "fixture-other")
    controls = {"r2-timber-control", "r2-xlog-control", "r2-logcat-control"} if method == "protectNetworkMessages" else set()
    started = False
    count = 0
    leaked = False
    for line in lines:
        if f"r7a-start-{method}" in line:
            started = True
        if started:
            count += 1
            controls = {control for control in controls if control not in line}
            if any(value in line for value in markers):
                leaked = True
    if count < 2 or controls:
        raise SystemExit(f"{method}: incomplete log window")
    if leaked:
        raise SystemExit(f"{method}: test credential in Android logs")
    print(f"{method} PASS rows={count} markers={len(markers)}")


if __name__ == "__main__":
    if len(sys.argv) == 3 and sys.argv[1] == "--check-logs":
        check_logs(sys.argv[2], sys.stdin)
        sys.exit(0)
    ThreadingHTTPServer(("127.0.0.1", 18673), Handler).serve_forever()
