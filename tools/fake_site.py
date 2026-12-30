"""A stand-in for RAFF's site during emulator tests: the message endpoints the app uses, in memory.

RealSiteTest runs the same calls against the real server code. mesh-sync answers 404, as the live site does today.
"""
import json
import re
import threading
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

PEOPLE = {1: ("mona@example.com", "سارة محمود"), 2: ("nour@example.com", "عمر حسن"), 3: ("omar@example.com", "ليلى فؤاد")}
PASSWORD = "mesh-test-password"  # the same test accounts as RealSiteTest, so it can run against this too


class Site(ThreadingHTTPServer):
    daemon_threads = True

    def __init__(self, port):
        super().__init__(("0.0.0.0", port), Handler)
        self.lock = threading.RLock()
        self.messages, self.read = [], {}  # read: (reader, other) -> message id
        threading.Thread(target=self.serve_forever, daemon=True).start()

    def post(self, sender, to, body):
        with self.lock:
            m = {"id": len(self.messages) + 1, "from": sender, "to": to, "body": body,
                 "created": datetime.now(timezone.utc).replace(tzinfo=None).isoformat()}
            self.messages.append(m)
            self.read[sender, to] = m["id"]
            return m

    def between(self, a, b):
        return [m for m in self.messages if {m["from"], m["to"]} == {a, b}]


def out(m, me):
    return {"id": m["id"], "mine": m["from"] == me, "body": m["body"], "created": m["created"], "deleted": False, "kind": "text"}


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def answer(self, body, code=200, cookie=None):
        data = json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        if cookie:
            self.send_header("Set-Cookie", cookie + "; Path=/; HttpOnly")
        self.end_headers()
        self.wfile.write(data)

    def thread(self, me, peer):
        all_ = self.server.between(me, peer)
        last = all_[-1] if all_ else None
        # One conversation per pair; its number says who is in it.
        return {"id": min(me, peer) * 10 + max(me, peer), "peer": {"id": peer, "name": PEOPLE[peer][1], "online": False},
                "last": {"id": last["id"]} if last else None, "last_read_id": self.server.read.get((me, peer), 0),
                "peer_last_read_id": self.server.read.get((peer, me), 0)}

    def handle_any(self):
        url = urlparse(self.path)
        size = int(self.headers.get("Content-Length") or 0)
        body = json.loads(self.rfile.read(size) or b"{}")
        cookies = dict(re.findall(r"(\w+)=([^;]+)", self.headers.get("Cookie") or ""))
        if url.path == "/api/csrf":
            return self.answer({"token": "t"}, cookie="csrftoken=t")
        if self.command == "POST" and url.path != "/api/login" and self.headers.get("x-csrftoken") != "t":
            return self.answer({"detail": "csrf"}, 403)
        if url.path == "/api/login":
            for number, (email, name) in PEOPLE.items():
                if body.get("email") == email and body.get("password") == PASSWORD:
                    return self.answer({"id": number, "display_name": name}, cookie=f"raff_session={number}")
            return self.answer({"detail": "بيانات الدخول غير صحيحة"}, 401)
        me = next((n for n in PEOPLE if str(n) == cookies.get("raff_session")), None)
        if me is None:
            return self.answer({"detail": "auth"}, 401)
        with self.server.lock:
            if url.path == "/api/messages/threads" and self.command == "GET":
                return self.answer({"threads": [self.thread(me, p) for p in PEOPLE if p != me and self.server.between(me, p)]})
            if url.path == "/api/messages/threads":
                peer = body.get("account_id")
                return self.answer({"thread": self.thread(me, peer)}) if peer in PEOPLE and peer != me else self.answer({}, 404)
            query = {k: int(v[0]) for k, v in parse_qs(url.query).items()}
            found = re.fullmatch(r"/api/messages/(?:thread/(\d+)/(messages|read)|(sync))", url.path)
            if not found:
                return self.answer({"detail": "Not Found"}, 404)
            pair = divmod(int(found[1] or query["thread_id"]), 10)
            peer = pair[0] if pair[1] == me else pair[1]
            rows = self.server.between(me, peer)
            if found[3]:
                return self.answer({"messages": [out(m, me) for m in rows if m["id"] > query["after_id"]][:100]})
            if found[2] == "read":
                self.server.read[me, peer] = max(self.server.read.get((me, peer), 0), body["message_id"])
                return self.answer({"ok": True})
            if self.command == "GET":
                return self.answer({"messages": [out(m, me) for m in rows[-query.get("limit", 60):]]})
            return self.answer({"message": out(self.server.post(me, peer, body["body"].strip()), me)}, 201)

    do_GET = do_POST = handle_any


if __name__ == "__main__":
    import sys
    Site(int(sys.argv[1]))
    threading.Event().wait()
