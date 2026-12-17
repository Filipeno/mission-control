"""Desk relay (desk_hub.py): engine list + New chat against a fake mc-desk opener, real ECDSA signatures.
Nothing here touches a real mc-desk, the Pi or the phone."""
import hashlib
import io
import json
import secrets
import sys
import tempfile
import time
import unittest
import urllib.error
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import tiers
from desk_hub import DeskHub
from needs_hub import NeedsError
from test_tiers import Key, claude_hub

try:
    from fastapi.testclient import TestClient
    import mcpi
except ImportError:                       # pragma: no cover - fastapi only lives in the Pi's venv
    TestClient = None
    import mcpi

TOKEN = "desk-test-token-0123456789"
TH = "th-test-login"
ENGINES = {"engines": [
    {"id": "claude", "label": "Claude", "good_for": "judgement", "available": True,
     "models": [{"id": "opus", "label": "Opus", "loaded": True, "secret": "drop me"}],
     "efforts": ["low", "high", "bogus", "low"], "default_model": "opus", "token": TOKEN},
    {"id": "gemini", "label": "Gemini", "good_for": "", "available": False, "reason": "quota",
     "models": [], "efforts": [], "default_model": ""},
    {"id": "bad id!", "label": "drop"},
    "not-a-dict"],
    "folder_roots": ["D:\\projekty", 42, "D:\\Škola"], "extra": "drop me"}
CHAT = {"id": "c-1", "engine": "codex", "model": "gpt-x", "effort": "high", "folder": "D:\\projekty\\x",
        "title": "Fix it", "state": "running", "token": TOKEN, "first_message": "drop me"}


class Resp:
    def __init__(self, status, raw):
        self.status, self.raw = status, raw

    def read(self, n=-1):
        return self.raw[:n]

    def __enter__(self):
        return self

    def __exit__(self, *a):
        return False


class FakeOpener:
    """Records every request; replies from a queue of (status, obj|bytes) or raises queued exceptions."""

    def __init__(self, *replies):
        self.replies, self.calls = list(replies), []

    def open(self, req, timeout=None):
        body = json.loads(req.data) if req.data else None
        self.calls.append({"url": req.full_url, "method": req.get_method(), "body": body, "timeout": timeout,
                           "headers": {k.lower(): v for k, v in req.header_items()}})
        status, out = self.replies.pop(0) if self.replies else (200, {})
        if isinstance(out, Exception):
            raise out
        raw = out if isinstance(out, bytes) else json.dumps(out).encode()
        if status >= 300:                       # _NoRedirect turns a daemon redirect into an HTTPError too
            raise urllib.error.HTTPError(req.full_url, status, "err", {}, io.BytesIO(raw))
        return Resp(status, raw)


def content(**k):
    return dict({"engine": "codex", "model": "gpt-x", "folder": "D:\\projekty\\x", "title": "Fix it",
                 "first_message": "fix the bug", "effort": "high"}, **k)


class Base(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.claude, self.store = claude_hub(self.tmp.name)
        self.key = Key()
        self.claude.register_key(TH, self.key.spki)
        self.logs, self.verifies = [], []
        real_verify = self.claude.verify
        self.claude.verify = lambda *a, **k: (self.verifies.append((a, k)), real_verify(*a, **k))[1]
        self.addCleanup(self.tmp.cleanup)

    def hub(self, opener, **cfg):
        c = {"MCDESK_URL": "http://127.0.0.1:17871", "MCDESK_TOKEN": TOKEN}
        c.update(cfg)
        return DeskHub(c, self.claude, log=lambda k, t: self.logs.append((k, t)), opener=opener)

    def signed(self, key=None, mid=None, **k):
        c = content(**k)
        mid = mid or secrets.token_hex(8)
        ts = int(time.time())
        h = hashlib.sha256(json.dumps(c, sort_keys=True, separators=(",", ":"),
                                      ensure_ascii=False).encode("utf-8")).hexdigest()
        return dict(c, mutation_id=mid, ts=ts, sig=(key or self.key).sign(f"desk-chat|{mid}|{ts}|{h}"))

    def err(self, fn, *a, **k):
        with self.assertRaises(NeedsError) as cm:
            fn(*a, **k)
        return cm.exception


class Engines(Base):
    def test_sanitized_and_unknown_fields_dropped(self):
        op = FakeOpener((200, ENGINES))
        out = self.hub(op).engines()
        self.assertEqual([e["id"] for e in out["engines"]], ["claude", "gemini"])
        claude = out["engines"][0]
        self.assertEqual(claude, {"id": "claude", "label": "Claude", "good_for": "judgement", "available": True,
                                  "reason": "", "models": [{"id": "opus", "label": "Opus", "loaded": True}],
                                  "efforts": ["low", "high"], "default_model": "opus"})
        self.assertEqual((out["engines"][1]["available"], out["engines"][1]["reason"]), (False, "quota"))
        self.assertEqual(out["folder_roots"], ["D:\\projekty", "D:\\Škola"])
        self.assertNotIn(TOKEN, json.dumps(out))
        call = op.calls[0]
        self.assertEqual((call["method"], call["url"]), ("GET", "http://127.0.0.1:17871/api/engines"))
        self.assertEqual(call["headers"]["authorization"], "Bearer " + TOKEN)
        self.assertNotIn("x-mc-envelope", call["headers"])

    def test_malformed_daemon_shapes_do_not_crash_or_leak(self):
        bad = {"engines": [{"id": 5}, {"id": "local", "label": TOKEN, "models": {"x": 1},
                            "efforts": [[], None, "low"], "available": "yes"}],
               "folder_roots": {"x": 1}}
        out = self.hub(FakeOpener((200, bad))).engines()
        self.assertEqual([e["id"] for e in out["engines"]], ["local"])
        self.assertEqual((out["engines"][0]["models"], out["engines"][0]["efforts"]), ([], ["low"]))
        self.assertIs(out["engines"][0]["available"], False)
        self.assertEqual(out["folder_roots"], [])
        self.assertNotIn(TOKEN, json.dumps(out))
        out = self.hub(FakeOpener((200, {"engines": {"x": 1}}))).engines()
        self.assertEqual(out, {"engines": [], "folder_roots": []})

    def test_not_configured(self):
        for cfg in ({"MCDESK_URL": ""}, {"MCDESK_TOKEN": ""}, {"MCDESK_URL": "ftp://x"}):
            e = self.err(self.hub(FakeOpener(), **cfg).engines)
            self.assertEqual((e.status, e.code), (404, "not_configured"))

    def test_daemon_auth_is_502_never_401_and_token_redacted(self):
        op = FakeOpener((401, {"ok": False, "error": "unauthorized", "detail": "bad token " + TOKEN}))
        e = self.err(self.hub(op).engines)
        self.assertEqual((e.status, e.code), (502, "relay_auth"))
        self.assertNotIn(TOKEN, json.dumps(e.body()))

    def test_unreachable_and_non_json(self):
        op = FakeOpener((0, urllib.error.URLError("connection refused")))
        e = self.err(self.hub(op).engines)
        self.assertEqual((e.status, e.code), (503, "mc_offline"))
        e = self.err(self.hub(FakeOpener((200, b"<html>nope"))).engines)
        self.assertEqual((e.status, e.code), (502, "relay_bad_response"))
        e = self.err(self.hub(FakeOpener((302, {}))).engines)          # a redirect is an error, never followed
        self.assertEqual((e.status, e.code), (502, "relay_error"))


class Create(Base):
    def test_success_forwards_only_validated_fields(self):
        op = FakeOpener((201, CHAT))
        status, chat = self.hub(op).create_chat(TH, self.signed())
        self.assertEqual(status, 201)
        self.assertEqual(chat, {k: CHAT[k] for k in ("id", "engine", "model", "effort", "folder", "title", "state")})
        call = op.calls[0]
        self.assertEqual((call["method"], call["url"]), ("POST", "http://127.0.0.1:17871/api/chats"))
        self.assertEqual(set(call["body"]), {"engine", "model", "folder", "title", "first_message", "effort",
                                             "mutation_id"})
        self.assertEqual(call["body"]["first_message"], "fix the bug")
        self.assertEqual(call["headers"]["authorization"], "Bearer " + TOKEN)
        self.assertEqual(call["headers"]["content-type"], "application/json")
        self.assertFalse({"x-mc-envelope", "sig", "ts"} & set(call["headers"]))
        self.assertEqual(self.verifies[0][1].get("tier"), "H")          # every-time fingerprint, never the window
        self.assertNotIn("fix the bug", json.dumps(self.logs))          # the first message is not logged

    def test_local_empty_folder_and_unc_and_posix(self):
        for k in ({"engine": "local", "folder": "", "model": "Qwen3.6-35B-A3B:q4", "effort": ""},
                  {"folder": "\\\\pc\\share\\proj"}, {"folder": "/home/filip/proj"}):
            op = FakeOpener((201, CHAT))
            self.assertEqual(self.hub(op).create_chat(TH, self.signed(**k))[0], 201, k)

    def test_denied_without_fingerprint_daemon_not_called(self):
        op = FakeOpener((201, CHAT))
        hub = self.hub(op)
        d = self.signed()
        d["sig"] = ""
        e = self.err(hub.create_chat, TH, d)
        self.assertEqual((e.status, e.code, e.fields.get("tier")), (403, "fingerprint", "H"))
        d = self.signed()
        d["first_message"] = "tampered after signing"
        self.assertEqual(self.err(hub.create_chat, TH, d).code, "fingerprint")
        self.assertEqual(op.calls, [])

    def test_window_key_is_not_enough(self):
        m = Key()
        ts = int(time.time())
        self.claude.register_key(TH, m.spki, "m", {"ts": ts, "sig": self.key.sign(f"keyreg|m|{m.spki}|{ts}")})
        op = FakeOpener((201, CHAT))
        e = self.err(self.hub(op).create_chat, TH, self.signed(key=m))
        self.assertEqual((e.status, e.code), (403, "fingerprint"))
        self.assertEqual(op.calls, [])
        self.assertEqual(self.hub(op).create_chat(TH, self.signed())[0], 201)   # the every-time key works

    def test_validation_table(self):
        cases = [
            {"engine": "chatgpt"}, {"engine": ""}, {"effort": "max"}, {"effort": "LOW"},
            {"title": "x" * 121}, {"title": "a\nb"}, {"first_message": ""}, {"first_message": "   "},
            {"first_message": "x" * (64 * 1024 + 1)}, {"first_message": "a\x00b"},
            {"model": "has space"}, {"model": "x" * 129}, {"folder": "relative\\path"}, {"folder": "D:proj"},
            {"folder": ""},                                            # empty folder only for local
            {"folder": " D:\\projekty\\x"}, {"folder": "D:\\projekty\\\x01"},
            {"model": None}, {"title": 5},
        ]
        for k in cases:
            op = FakeOpener((201, CHAT))
            e = self.err(self.hub(op).create_chat, TH, self.signed(**k))
            self.assertEqual((e.status, e.code), (400, "bad_args"), k)
            self.assertEqual(op.calls, [], k)
        # unknown field, missing field, bad mutation_id / ts
        d = self.signed()
        d["isolate"] = True
        self.assertEqual(self.err(self.hub(FakeOpener()).create_chat, TH, d).code, "bad_args")
        d = self.signed()
        del d["model"]
        self.assertEqual(self.err(self.hub(FakeOpener()).create_chat, TH, d).code, "bad_args")
        for bad in ({"mutation_id": "short"}, {"mutation_id": "has space in it"}, {"ts": "now"}, {"ts": True}):
            d = dict(self.signed(), **bad)
            self.assertEqual(self.err(self.hub(FakeOpener()).create_chat, TH, d).status, 400, bad)

    def test_daemon_400_409_passthrough_redacted(self):
        for code, err in ((409, "engine_unavailable"), (400, "folder_outside_roots")):
            op = FakeOpener((code, {"ok": False, "error": err, "detail": "nope " + TOKEN}))
            e = self.err(self.hub(op).create_chat, TH, self.signed())
            self.assertEqual((e.status, e.code), (code, err))
            self.assertNotIn(TOKEN, e.detail)
        op = FakeOpener((403, {"ok": False, "error": "chat_token_forbidden", "detail": TOKEN}))
        e = self.err(self.hub(op).create_chat, TH, self.signed())
        self.assertEqual((e.status, e.code), (502, "relay_auth"))

    def test_replay_and_mutation_dedupe(self):
        op = FakeOpener((201, CHAT))
        hub = self.hub(op)
        d = self.signed()
        self.assertEqual(hub.create_chat(TH, d)[1]["id"], "c-1")
        again = hub.create_chat(TH, d)                                  # lost response: same body replays
        self.assertEqual((again[0], again[1].get("deduped")), (201, True))
        self.assertEqual(len(op.calls), 1)                              # no second chat, signature not rechecked
        other = self.signed(mid=d["mutation_id"], title="Different")
        e = self.err(hub.create_chat, TH, other)
        self.assertEqual((e.status, e.code), (409, "mutation_id_reused"))
        self.assertEqual(len(op.calls), 1)

    def test_offline_releases_signature_for_retry(self):
        op = FakeOpener((0, urllib.error.URLError("refused")), (201, CHAT))
        hub = self.hub(op)
        d = self.signed()
        self.assertEqual(self.err(hub.create_chat, TH, d).status, 503)
        self.assertEqual(hub.create_chat(TH, d)[0], 201)                # same signature still usable



class Adversarial(Base):
    """Reviewer probes: malformed unicode / huge ints / token reassembly / device paths must be clean errors."""

    def test_surrogates_and_bidi_are_400_not_crashes(self):
        for k in ({"title": "a\ud800b"}, {"first_message": "a\ud800b"}, {"model": "a\ud800"},
                  {"folder": "D:\\a\ud800"}, {"title": "a\u202eb"}, {"folder": "D:\\a\u202e"},
                  {"first_message": "a\u0085b"}):
            op = FakeOpener((201, CHAT))
            e = self.err(self.hub(op).create_chat, TH, dict(self.signed(), **k))
            self.assertEqual((e.status, e.code), (400, "bad_args"), k)
            self.assertEqual(op.calls, [], k)

    def test_huge_ts_and_sig_are_clean_errors(self):
        d = dict(self.signed(), ts=10 ** 400)
        self.assertEqual(self.err(self.hub(FakeOpener()).create_chat, TH, d).status, 400)
        d = dict(self.signed(), sig="A" * 100000)
        self.assertEqual(self.err(self.hub(FakeOpener()).create_chat, TH, d).status, 403)

    def test_token_cannot_reassemble_through_stripped_controls(self):
        sneaky = TOKEN[:5] + "\x01" + TOKEN[5:]
        bad = {"engines": [{"id": "local", "label": sneaky, "reason": sneaky, "models": [{"id": sneaky}]}],
               "folder_roots": [sneaky]}
        out = self.hub(FakeOpener((200, bad))).engines()
        self.assertNotIn(TOKEN, json.dumps(out))
        op = FakeOpener((400, {"error": "bad_folder", "detail": sneaky}))
        e = self.err(self.hub(op).create_chat, TH, self.signed())
        self.assertNotIn(TOKEN, e.detail)
        op = FakeOpener((400, {"error": "bad_folder", "detail": ["not", "a", "string"]}))
        self.assertEqual(self.err(self.hub(op).create_chat, TH, self.signed()).detail, "")

    def test_device_paths_and_model_injection_refused(self):
        for k in ({"folder": "\\\\?\\C:\\Windows"}, {"folder": "\\\\.\\pipe\\x"},
                  {"folder": "//?/C:/Windows"}, {"model": "--dangerously-skip-permissions"},
                  {"model": "a;rm -rf"}, {"model": "$(x)"}, {"model": "a\\b"}):
            op = FakeOpener((201, CHAT))
            e = self.err(self.hub(op).create_chat, TH, self.signed(**k))
            self.assertEqual((e.status, e.code), (400, "bad_args"), k)
            self.assertEqual(op.calls, [], k)

    def test_deeply_nested_daemon_json_is_502_not_crash(self):
        raw = b"[" * 100000 + b"]" * 100000
        e = self.err(self.hub(FakeOpener((200, raw))).engines)
        self.assertEqual((e.status, e.code), (502, "relay_bad_response"))

    def test_missing_chat_id_releases_signature(self):
        op = FakeOpener((201, {"state": "running"}), (201, CHAT))
        hub = self.hub(op)
        d = self.signed()
        self.assertEqual(self.err(hub.create_chat, TH, d).status, 502)
        self.assertEqual(hub.create_chat(TH, d)[0], 201)   # same signed body may retry (mutation_id dedupes)


class Tiers(unittest.TestCase):
    def test_new_chat_is_h(self):
        self.assertEqual(tiers.new_chat_tier(), "H")


@unittest.skipIf(TestClient is None, "fastapi / httpx not installed")
class Http(Base):
    def setUp(self):
        super().setUp()
        self.old_state = mcpi.STATE
        mcpi.STATE = Path(self.tmp.name) / "state"
        cfg = dict(mcpi.DEFAULTS, PC_TOKEN="pc-test", MCDESK_URL="http://127.0.0.1:17871", MCDESK_TOKEN=TOKEN)
        self.state = mcpi.AppState(cfg)
        self.state.desk.opener = FakeOpener((200, ENGINES), (201, CHAT))
        self.c = TestClient(mcpi.make_app(self.state))
        self.tok = self.state.add_token("test phone")
        self.state.claude.register_key(mcpi._hash_token(self.tok), self.key.spki)
        self.addCleanup(lambda: setattr(mcpi, "STATE", self.old_state))
        self.h = {"Authorization": "Bearer " + self.tok}

    def test_routes_auth_and_not_configured(self):
        self.assertEqual(self.c.get("/api/desk/engines").status_code, 401)
        self.assertEqual(self.c.post("/api/desk/chats", json={}).status_code, 401)
        r = self.c.get("/api/desk/engines", headers=self.h)
        self.assertEqual((r.status_code, r.json()["engines"][0]["id"]), (200, "claude"))
        r = self.c.post("/api/desk/chats", headers=self.h, json=self.signed())
        self.assertEqual((r.status_code, r.json()["id"]), (201, "c-1"))
        self.assertNotIn(TOKEN, r.text)
        off = mcpi.AppState(dict(mcpi.DEFAULTS, PC_TOKEN="pc-test"))
        t2 = off.add_token("x")
        r = TestClient(mcpi.make_app(off)).get("/api/desk/engines", headers={"Authorization": "Bearer " + t2})
        self.assertEqual((r.status_code, r.json()["error"]), (404, "not_configured"))


if __name__ == "__main__":
    unittest.main()
