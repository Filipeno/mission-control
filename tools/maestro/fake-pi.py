#!/usr/bin/env python3
"""Fake mc-pi fixture for Maestro/UIAutomator runs (queue 6j).

Stdlib only, zero AI. Serves just enough of the mc-pi surface for the
Android app to log in and render its shells against synthetic data:
  POST /api/login    -> {"token": "fixture-token"} (any non-empty password)
  GET  /api/health   -> {"ok": true, "fixture": true}
  GET/POST /api/settings -> {"settings": {...}} (stateful merge)
  GET  /api/home     -> pc/autosleep/claude/room/lights/pi sections
  GET  /api/desk/chats -> {chats:[pinned, recent, archived]} synthetic rows
  anything else      -> {} with the request logged to stdout, so a flow
                        run shows exactly which endpoints still need shapes.

Never point this at a real network: it accepts any password by design.
Bind stays loopback; the Android emulator reaches the host via 10.0.2.2.

Usage: python fake-pi.py [port]   (default 8780)
"""
import json
import sys
from http.server import BaseHTTPRequestHandler, HTTPServer


SETTINGS = {
    "muted": False, "quiet_on": False, "quiet_from": "22:00", "quiet_to": "07:00",
    "kinds": {"claude": True, "sleep": True, "room": True, "system": True, "host": True},
    "digest_on": False, "digest_time": "21:00",
    "wake_on_approve": False, "ideas_audio": False,
}

CHATS = [
    {"id": "fixture-pinned", "engine": "claude", "model": "fixture", "effort": "",
     "folder": "D:\\fixture", "title": "Fixture pinned chat", "state": "idle",
     "auto": False, "last_activity": "2026-12-21T09:00:00Z",
     "pinned": True, "archived": False},
    {"id": "fixture-recent", "engine": "codex", "model": "fixture", "effort": "",
     "folder": "D:\\fixture", "title": "Fixture recent chat", "state": "idle",
     "auto": False, "last_activity": "2026-12-21T08:00:00Z",
     "pinned": False, "archived": False},
    {"id": "fixture-archived", "engine": "claude", "model": "fixture", "effort": "",
     "folder": "D:\\fixture", "title": "Fixture archived chat", "state": "idle",
     "auto": False, "last_activity": "2026-12-20T08:00:00Z",
     "pinned": False, "archived": True},
]


class Handler(BaseHTTPRequestHandler):
    def _send(self, obj, code=200):
        body = json.dumps(obj).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _handle(self, method):
        length = int(self.headers.get("Content-Length") or 0)
        raw = self.rfile.read(length) if length else b""
        print(f"{method} {self.path} {raw[:120]!r}", flush=True)
        if self.path == "/api/login" and method == "POST":
            try:
                pw = json.loads(raw or b"{}").get("password", "")
            except ValueError:
                pw = ""
            if not pw:
                return self._send({"error": "password required"}, 400)
            return self._send({"token": "fixture-token"})
        if self.path == "/api/health":
            return self._send({"ok": True, "fixture": True})
        if self.path == "/api/settings":
            if method == "POST":
                try:
                    change = json.loads(raw or b"{}")
                except ValueError:
                    change = {}
                for k, v in change.items():
                    if k == "kinds" and isinstance(v, dict):
                        SETTINGS["kinds"].update(v)
                    else:
                        SETTINGS[k] = v
            return self._send({"settings": SETTINGS})
        if self.path == "/api/desk/chats" and method == "GET":
            return self._send({"chats": CHATS})
        if self.path == "/api/home":
            return self._send({
                "pc": {"online": False, "helper": False},
                "autosleep": {"enabled": False, "idle_min": 30},
                "claude": {}, "room": {}, "lights": {}, "pi": {},
                "recent": [],
            })
        return self._send({})

    def do_GET(self):
        self._handle("GET")

    def do_POST(self):
        self._handle("POST")

    def do_PUT(self):
        self._handle("PUT")

    def do_DELETE(self):
        self._handle("DELETE")

    def log_message(self, *args):  # keep stdout to our request lines
        pass


if __name__ == "__main__":
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 8780
    print(f"fake-pi fixture on 127.0.0.1:{port} (emulator: http://10.0.2.2:{port})", flush=True)
    HTTPServer(("127.0.0.1", port), Handler).serve_forever()
