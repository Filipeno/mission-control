"""Signed writes (tapkeys.py, audit S2b / S8)."""
import base64
import hashlib
import io
import json
import secrets
import sys
import tempfile
import time
import unittest
from contextlib import redirect_stdout
from pathlib import Path

import mcpi
import p256
import tapkeys
from test_tiers import Key

try:
    from fastapi.testclient import TestClient
    from starlette.websockets import WebSocketDisconnect
except ImportError:                                          # pragma: no cover
    TestClient = None

VECTOR = json.loads((Path(__file__).parent / "testdata" / "sign-vector.json").read_text(encoding="utf-8"))
LAN = ("10.1.0.29", 50000)


def fp_of(key: Key) -> str:
    return tapkeys.parse_key(key.spki)[1]


def signed(key: Key, method: str, target: str, body: bytes = b"", ts: int = None, nonce: str = None) -> dict:
    ts, nonce = int(time.time()) if ts is None else ts, nonce or secrets.token_urlsafe(16)
    msg = tapkeys.request_message(method, target, hashlib.sha256(body).hexdigest(), ts, nonce)
    return {"X-MC-Key": fp_of(key), "X-MC-Ts": str(ts), "X-MC-Nonce": nonce, "X-MC-Sig": key.sign(msg.decode())}


class Vector(unittest.TestCase):
    """The same key, messages and signatures the app and the PC helper are tested with."""

    def test_request_and_browser_messages(self):
        der, fp = tapkeys.parse_key(VECTOR["public_key"])
        self.assertEqual(fp, VECTOR["fingerprint"])
        r = VECTOR["request"]
        msg = tapkeys.request_message(r["method"], r["path"], hashlib.sha256(r["body"].encode()).hexdigest(),
                                      r["ts"], r["nonce"])
        self.assertEqual(msg.decode(), r["message"])
        point = p256.public_point(der)
        self.assertTrue(p256.verify(point, msg, base64.b64decode(r["signature"])))
        b = VECTOR["browser"]
        self.assertEqual(b["message"], f"browser-approve|{b['site']}|{b['ts']}")
        self.assertTrue(p256.verify(point, b["message"].encode(), base64.b64decode(b["signature"])))


@unittest.skipIf(TestClient is None, "fastapi / httpx not installed")
class Http(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.old_state = mcpi.STATE
        mcpi.STATE = Path(self.tmp.name)
        self.state = mcpi.AppState(dict(mcpi.DEFAULTS, PC_TOKEN="pc-secret-token"))
        self.state.pcw_status = lambda fresh=False: {}
        self.app = mcpi.make_app(self.state)
        self.tok = self.state.add_token("test phone")
        self.c = TestClient(self.app, client=LAN)
        self.key, self.other = Key(), Key()

    def tearDown(self):
        mcpi.STATE = self.old_state
        self.tmp.cleanup()

    def app_h(self, extra=None):
        return dict({"Authorization": "Bearer " + self.tok}, **(extra or {}))

    def enforce(self):
        self.state.tap.propose(self.key.spki, "phone", "x")
        self.state.tap.allow(fp_of(self.key))
        self.state.tap.set_enforce(True)

    def post(self, path, body=b"{}", headers=None, method="POST"):
        return self.c.request(method, path, content=body,
                              headers=self.app_h(dict({"Content-Type": "application/json"}, **(headers or {}))))

    def test_every_write_route_refuses_an_unsigned_app_token(self):
        self.enforce()
        seen = 0
        for route in self.app.routes:
            for method in sorted(set(getattr(route, "methods", None) or ()) - set(tapkeys.SAFE_METHODS)):
                path = route.path
                for name in route.param_convertors:
                    path = path.replace("{%s}" % name, "x1")
                if (method, path) in tapkeys.EXEMPT:
                    continue
                r = self.post(path, method=method)
                self.assertEqual(r.status_code, 403, f"{method} {path}: {r.status_code} {r.text}")
                self.assertIn("approval key", r.json()["error"], f"{method} {path}")
                seen += 1
        self.assertGreater(seen, 60)
        self.assertEqual(sorted(p for _, p in tapkeys.EXEMPT),
                         ["/api/login", "/api/logout", "/api/push/register", "/api/push/unregister", "/api/tap-keys"])

    def test_signed_write_passes_and_changes_are_refused(self):
        self.enforce()
        body = json.dumps({"muted": True}).encode()
        ok = lambda: signed(self.key, "POST", "/api/settings", body)
        h = ok()
        r = self.post("/api/settings", body, h)
        self.assertEqual(r.status_code, 200, r.text)
        self.assertTrue(self.state.settings["muted"])
        self.assertEqual(self.post("/api/settings", body, h).status_code, 403, "replay")
        for name, headers, sent, path in (
                ("changed body", ok(), json.dumps({"muted": False}).encode(), "/api/settings"),
                ("other path", ok(), body, "/api/lights"),
                ("added query", ok(), body, "/api/settings?x=1"),
                ("wrong key", signed(self.other, "POST", "/api/settings", body), body, "/api/settings"),
                ("claimed key", dict(signed(self.other, "POST", "/api/settings", body), **{"X-MC-Key": fp_of(self.key)}),
                 body, "/api/settings"),
                ("other method", signed(self.key, "PUT", "/api/settings", body), body, "/api/settings"),
                ("old", signed(self.key, "POST", "/api/settings", body, ts=int(time.time()) - 330), body, "/api/settings"),
                ("future", signed(self.key, "POST", "/api/settings", body, ts=int(time.time()) + 330), body, "/api/settings"),
                ("short nonce", signed(self.key, "POST", "/api/settings", body, nonce="abc"), body, "/api/settings")):
            self.assertEqual(self.post(path, sent, headers).status_code, 403, name)
        self.assertTrue(self.state.settings["muted"])
        # A replay is refused after a restart too.
        again = tapkeys.TapKeys(mcpi.STATE)
        hh = {k.lower(): v for k, v in h.items()}
        with self.assertRaises(tapkeys.BadSignature):
            again.check(again.load(), "POST", "/api/settings", hashlib.sha256(body).hexdigest(), hh)

    def test_query_string_is_signed(self):
        self.enforce()
        h = signed(self.key, "DELETE", "/api/desk/local/load?model=a%20b")
        r = self.c.delete("/api/desk/local/load?model=a%20b", headers=self.app_h(h))
        self.assertNotEqual(r.status_code, 403, r.text)
        h = signed(self.key, "DELETE", "/api/desk/local/load?model=a")
        self.assertEqual(self.c.delete("/api/desk/local/load?model=b", headers=self.app_h(h)).status_code, 403)

    def test_accept_mode(self):
        body = json.dumps({"muted": True}).encode()
        self.assertEqual(self.post("/api/settings", body).status_code, 200, "old app keeps working")
        self.state.tap.enrol(self.key.spki, "phone")
        self.assertEqual(self.post("/api/settings", body).status_code, 200)
        self.assertIsNone(self.state.tap.last_ok())
        self.assertEqual(self.post("/api/settings", body, signed(self.key, "POST", "/api/settings", body)).status_code, 200)
        self.assertIsNotNone(self.state.tap.last_ok())
        bad = signed(self.key, "POST", "/api/settings", b"other")
        self.assertEqual(self.post("/api/settings", body, bad).status_code, 403, "a wrong signature never passes")

    def test_app_token_cannot_allow_its_own_key(self):
        self.enforce()
        body = json.dumps({"public_key": self.other.spki, "name": "thief"}).encode()
        r = self.post("/api/tap-keys", body)
        self.assertEqual(r.json()["status"], "pending", r.text)
        # Signed by its own, not yet allowed key: still only pending.
        r = self.post("/api/tap-keys", body, signed(self.other, "POST", "/api/tap-keys", body))
        self.assertEqual(r.json()["status"], "pending", r.text)
        settings = json.dumps({"muted": True}).encode()
        r = self.post("/api/settings", settings, signed(self.other, "POST", "/api/settings", settings))
        self.assertEqual(r.status_code, 403)
        st = self.c.get(f"/api/tap-keys?fp={fp_of(self.other)}", headers=self.app_h()).json()
        self.assertEqual((st["mode"], st["status"], st["keys"]), ("enforce", "pending", 1))
        # An allowed key may add the next one.
        r = self.post("/api/tap-keys", body, signed(self.key, "POST", "/api/tap-keys", body))
        self.assertEqual(r.json()["status"], "enrolled", r.text)

    def test_enrolment_needs_a_login(self):
        self.assertEqual(self.c.post("/api/tap-keys", json={"public_key": self.key.spki}).status_code, 401)
        self.assertEqual(self.c.get("/api/tap-keys").status_code, 401)
        self.assertEqual(self.post("/api/tap-keys", b'{"public_key":"AAAA"}').status_code, 400)

    def test_damaged_allowlist_fails_closed(self):
        self.enforce()
        for bad in ("{", '{"mode":"off","keys":{}}', '{"mode":"accept","keys":{"AAAA":{"spki":"x"}}}', "[]"):
            (mcpi.STATE / "tap-keys.json").write_text(bad, encoding="utf-8")
            body = b'{"muted":true}'
            self.assertEqual(self.post("/api/settings", body).status_code, 403, bad)
            r = self.post("/api/settings", body, signed(self.key, "POST", "/api/settings", body))
            self.assertEqual(r.status_code, 403, bad)

    def test_recovering_a_damaged_allowlist_keeps_enforcement(self):
        self.enforce()
        keys, path = self.state.tap, mcpi.STATE / "tap-keys.json"
        path.write_text("{", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "tap-enforce on"):
            keys.remove(fp_of(self.key))
        path.unlink()                                               # what the message says to do
        body = b'{"muted":true}'
        self.assertEqual(self.post("/api/settings", body).status_code, 403, "unsigned passed after recovery")
        keys.propose(self.key.spki, "phone", "x")
        keys.allow(fp_of(self.key))
        self.assertEqual(keys.load()["mode"], "enforce")
        self.assertEqual(self.post("/api/settings", body).status_code, 403)
        keys.set_enforce(False)                                     # only this turns it off
        self.assertEqual(keys.load()["mode"], "accept")
        self.assertEqual(self.post("/api/settings", body).status_code, 200)

    def test_damaged_nonce_file_refuses_signed_writes(self):
        self.enforce()
        (mcpi.STATE / "tap-nonces.json").write_text("{", encoding="utf-8")
        body = b'{"muted":true}'
        r = self.post("/api/settings", body, signed(self.key, "POST", "/api/settings", body))
        self.assertEqual(r.status_code, 403, r.text)

    def test_pc_token_routes_are_not_affected(self):
        self.enforce()
        r = self.c.post("/api/pc/ack", json={"keys": []}, headers={"Authorization": "Bearer pc-secret-token"})
        self.assertEqual(r.status_code, 200, r.text)
        # and the PC token is no way around the app's routes
        r = self.c.post("/api/settings", json={"muted": True}, headers={"Authorization": "Bearer pc-secret-token"})
        self.assertEqual(r.status_code, 401)

    def test_no_websocket_door(self):
        with self.assertRaises(WebSocketDisconnect) as e:
            with self.c.websocket_connect("/api/anything"):
                pass
        self.assertEqual(e.exception.code, 1008)

    def test_large_body_arrives_whole_and_is_capped(self):
        got = []

        async def echo(scope, receive, send):
            data = b""
            while True:
                m = await receive()
                data += m.get("body", b"")
                if not m.get("more_body"):
                    break
            got.append(hashlib.sha256(data).hexdigest())
            await send({"type": "http.response.start", "status": 200, "headers": []})
            await send({"type": "http.response.body", "body": b"ok"})

        self.enforce()
        c = TestClient(tapkeys.SignedWrites(echo, self.state.tap, self.state.token_ok))
        big = secrets.token_bytes(3 * 1024 * 1024)
        r = c.post("/api/launch/upload", content=big, headers=self.app_h(signed(self.key, "POST", "/api/launch/upload", big)))
        self.assertEqual(r.status_code, 200, r.text)
        self.assertEqual(got, [hashlib.sha256(big).hexdigest()])
        old = tapkeys.MAX_BODY
        tapkeys.MAX_BODY = 1000
        try:
            r = c.post("/api/x", content=big, headers=self.app_h())
            self.assertEqual(r.status_code, 413)
        finally:
            tapkeys.MAX_BODY = old

    def test_cli(self):
        def run(*args):
            out = io.StringIO()
            with redirect_stdout(out):
                mcpi.tap_cli(args[0], list(args[1:]))
            return out.getvalue()

        with self.assertRaises(SystemExit):
            run("tap-enforce", "on")                          # no key yet: would lock the app out
        self.state.tap.propose(self.key.spki, "phone", "x")
        fp = fp_of(self.key)
        self.assertIn("waiting " + fp, run("tap-key-list"))
        with self.assertRaises(SystemExit):
            run("tap-key-allow", "AAAA-AAAA-AAAA-AAAA-AAAA")
        run("tap-key-allow", fp.lower())
        self.assertEqual(run("tap-key-export", fp).strip(), self.key.spki)
        run("tap-enforce", "on")
        self.assertIn("mode: enforce", run("tap-status"))
        self.assertIn("removed", run("tap-key-remove", fp))
        self.assertEqual(self.post("/api/settings", b'{"muted":true}').status_code, 403, "no keys left: nothing passes")


if __name__ == "__main__":
    sys.exit(unittest.main())
