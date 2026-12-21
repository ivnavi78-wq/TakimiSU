"""Ephemeral coordination for two Android test clients. Binds to host loopback only."""
import json
import re
import threading
from http.server import ThreadingHTTPServer

import r7a_sync_fixture as fixture


class PairServer(ThreadingHTTPServer):
    def __init__(self, port=18673):
        super().__init__(("127.0.0.1", port), PairHandler)
        self.condition = threading.Condition()
        self.arrivals = {}
        self.writes = []
        self.matrix = {}
        self.downloads = set()
        self.failed = False

    def meet(self, stage, peer):
        with self.condition:
            arrivals = self.arrivals.setdefault(stage, set())
            if peer in arrivals:
                self.failed = True
            arrivals.add(peer)
            self.condition.notify_all()
            if not self.condition.wait_for(lambda: len(arrivals) == 2 or self.failed, timeout=90):
                self.failed = True
                self.condition.notify_all()
            if not stage.startswith("matrix") or stage == "matrix-63":
                print(f"rendezvous {stage} {peer}", flush=True)
            return not self.failed

    def verify(self):
        # A creates, then A and B each win one race. Count all subsequent writes to catch hidden retries.
        expected = [
            ("a", "*", 204),
            ("a", '"1"', 204), ("b", '"1"', 412), ("b", '"2"', 204),
            ("a", '"3"', 204), ("a", '"4"', 204), ("b", '"5"', 204),
            ("b", '"6"', 204), ("a", '"6"', 412), ("a", '"7"', 204), ("b", '"8"', 204),
        ]
        expected += [("ab"[i % 2], f'"{9 + i}"', 204) for i in range(6)]
        expected += [("a", '"15"', 204), ("b", '"16"', 204), ("a", '"17"', 204)]
        slots = {(role, i) for role in "ab" for i in range(64)}
        passed = (
            not self.failed and self.arrivals.get("finished") == {"a", "b"} and
            self.writes == expected and set(self.matrix) == slots and self.downloads == slots
        )
        return passed, json.dumps({
            "passed": passed, "writes": self.writes, "published": len(self.matrix),
            "downloaded": len(self.downloads), "version": fixture.VERSION,
        }).encode()


class PairHandler(fixture.Handler):
    def reply(self, status, body=b"", etag=None):
        if self.command == "PUT" and self.path.startswith("/shared/"):
            peer = self.path.split("/")[2]
            validator = self.headers.get("If-Match") or self.headers.get("If-None-Match")
            self.server.writes.append((peer, validator, status))
            print(f"shared PUT {peer} HTTP {status}", flush=True)
        super().reply(status, body, etag)

    def matrix_slot(self):
        match = re.fullmatch(r"/matrix/([ab])/(\d{1,2})/api/sync/content", self.path)
        if match and int(match[2]) < 64:
            return match[1], int(match[2])
        return None

    def do_GET(self):
        if self.path == "/verify":
            passed, body = self.server.verify()
            return self.reply(200 if passed else 409, body)
        gate = re.fullmatch(r"/barrier/([a-z0-9-]+)/([ab])", self.path)
        if gate:
            return self.reply(204 if self.server.meet(*gate.groups()) else 409)
        if self.path.startswith("/matrix/"):
            slot = self.matrix_slot()
            if slot is None or not self.authorized():
                return self.reply(403)
            with self.server.condition:
                data = self.server.matrix.get(slot)
                if data is None:
                    return self.reply(404)
                self.server.downloads.add(slot)
            return self.reply(200, data, '"1"')
        super().do_GET()

    def do_PUT(self):
        if not self.path.startswith("/matrix/"):
            return super().do_PUT()
        slot = self.matrix_slot()
        if slot is None or not self.authorized():
            return self.reply(403)
        size = int(self.headers.get("Content-Length", -1))
        if not 0 < size < 65536 or self.headers.get("If-None-Match") != "*":
            return self.reply(400)
        body = self.rfile.read(size)
        if len(body) != size or fixture.MARKER.encode() in body:
            return self.reply(422)
        with self.server.condition:
            if slot in self.server.matrix:
                self.server.failed = True
                return self.reply(412)
            self.server.matrix[slot] = body
        self.reply(204)


if __name__ == "__main__":
    with PairServer() as server:
        server.serve_forever()
