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
LOCAL_ENGINES = {"engines": [
    {"id": "local", "label": "Local (on this PC)", "good_for": "", "available": True, "reason": "",
     "loaded_id": "qwen", "default_model": "qwen", "efforts": [],
     "models": [
         {"id": "qwen", "label": "Qwen3-Coder-30B (normal, baseline)", "loaded": True,
          "note": "baseline", "tok_s": [32, 26, 20], "ctx": 24576, "spec": True, "tuned": True},
         {"id": "qwen36", "label": "Qwen3.6-35B abliterated", "loaded": False,
          "note": "best coder/agent", "tok_s": [32, 40, 36], "ctx": 32768, "spec": False, "tuned": True,
          "bench": {"tests": [{"name": "agent task", "result": "pass", "note": "n", "date": "2026-12-17"}],
                    "speed_notes": "steady", "good_for": "coding"}}]}],
    "folder_roots": []}
LOAD_OK = {"ok": True, "state": "loading", "model": "qwen36", "loaded_id": "qwen", "token": TOKEN}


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

    def signed_auto(self, chat_id="c-1", auto=True, key=None, mid=None, sig=True):
        mid = mid or secrets.token_hex(8)
        ts = int(time.time())
        h = hashlib.sha256(json.dumps({"chat_id": chat_id, "auto": auto}, sort_keys=True,
                                      separators=(",", ":"), ensure_ascii=False).encode("utf-8")).hexdigest()
        return {"auto": auto, "mutation_id": mid, "ts": ts,
                "sig": (key or self.key).sign(f"desk-chat-auto|{mid}|{ts}|{h}") if sig else ""}

    def signed_load(self, model="qwen36", key=None, mid=None):
        mid = mid or secrets.token_hex(8)
        ts = int(time.time())
        h = hashlib.sha256(json.dumps({"model": model}, sort_keys=True, separators=(",", ":"),
                                      ensure_ascii=False).encode("utf-8")).hexdigest()
        return {"model": model, "mutation_id": mid, "ts": ts,
                "sig": (key or self.key).sign(f"desk-local-load|{mid}|{ts}|{h}")}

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
                                  "efforts": ["low", "high"], "default_model": "opus", "loaded_id": ""})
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

    def test_local_model_fields_pass_through_sanitised(self):
        bench = {"tests": [{"name": f"t{i}", "result": "pass " + TOKEN, "note": "n" * 900,
                            "date": "2026-12-17", "secret": "drop"} for i in range(25)]
                 + [{"name": "", "result": "x"}, {"result": "x"}, "junk"],
                 "speed_notes": "steady " + TOKEN, "good_for": "coding", "path": "D:\\drop"}
        raw = {"engines": [{"id": "local", "label": "Local", "available": True, "loaded_id": "qwen36",
                            "models": [
                                {"id": "qwen36", "label": "Qwen3.6-35B abliterated", "loaded": True,
                                 "note": "best coder/agent " + TOKEN, "tok_s": [32, 40.5, 36], "ctx": 32768,
                                 "spec": False, "tuned": True, "ncmoe": 36, "path": "D:\\drop", "bench": bench},
                                {"id": "bad", "label": "Bad", "note": 42, "tok_s": [32, "fast", True],
                                 "ctx": "16384", "spec": "yes", "tuned": 1, "bench": "nope"},
                                {"id": "cap", "label": "Cap", "tok_s": list(range(1, 11)), "ctx": True},
                                {"id": "nan", "label": "NaN", "tok_s": [float("nan")]},
                                {"id": "huge", "label": "Huge", "tok_s": [10 ** 400], "ctx": 10 ** 400},
                                {"id": "zero", "label": "Zero", "tok_s": [0], "ctx": -1},
                                {"id": "over", "label": "Over", "tok_s": [10000], "ctx": 10_000_001}]}],
               "folder_roots": []}
        out = self.hub(FakeOpener((200, raw))).engines()
        engine = out["engines"][0]
        self.assertEqual(engine["loaded_id"], "qwen36")
        m = engine["models"][0]
        self.assertEqual((m["note"], m["tok_s"], m["ctx"], m["spec"], m["tuned"]),
                         ("best coder/agent ***", [32, 40.5, 36], 32768, False, True))
        self.assertNotIn("ncmoe", m)
        self.assertNotIn("path", m)
        self.assertEqual(len(m["bench"]["tests"]), 20)                 # capped, junk rows dropped
        self.assertEqual(m["bench"]["tests"][0]["result"], "pass ***")
        self.assertEqual(len(m["bench"]["tests"][0]["note"]), 500)
        self.assertNotIn("secret", m["bench"]["tests"][0])
        self.assertEqual((m["bench"]["speed_notes"], m["bench"]["good_for"]), ("steady ***", "coding"))
        self.assertNotIn("path", m["bench"])
        bad = engine["models"][1]
        self.assertEqual(bad, {"id": "bad", "label": "Bad", "loaded": False})   # every bad field dropped
        self.assertEqual(engine["models"][2]["tok_s"], list(range(1, 9)))       # capped at 8
        self.assertNotIn("ctx", engine["models"][2])                            # bool is not a number
        for model in engine["models"][3:]:
            self.assertNotIn("tok_s", model, model["id"])
            self.assertNotIn("ctx", model, model["id"])
        self.assertNotIn(TOKEN, json.dumps(out))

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
        self.assertEqual(chat, dict({k: CHAT[k] for k in ("id", "engine", "model", "effort", "folder", "title", "state")},
                                    auto=False))   # no auto asked, none echoed: off
        call = op.calls[0]
        self.assertEqual((call["method"], call["url"]), ("POST", "http://127.0.0.1:17871/api/chats"))
        self.assertEqual(set(call["body"]), {"engine", "model", "folder", "title", "first_message", "effort",
                                             "mutation_id"})   # old body without auto forwards no auto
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

    def test_create_with_auto_true_forwards_and_echoes(self):
        op = FakeOpener((201, dict(CHAT, auto=True)))
        status, chat = self.hub(op).create_chat(TH, self.signed(auto=True))
        self.assertEqual((status, chat["auto"]), (201, True))
        self.assertEqual(op.calls[0]["body"]["auto"], True)             # signed content, forwarded as-is
        self.assertEqual(self.verifies[0][1].get("tier"), "H")          # arming rides the creation fingerprint

    def test_create_auto_tampered_or_wrong_type_refused(self):
        op = FakeOpener((201, CHAT))
        d = self.signed(auto=False)
        d["auto"] = True                                                # flipped after signing
        self.assertEqual(self.err(self.hub(op).create_chat, TH, d).code, "fingerprint")
        for bad in ("true", 1, None):
            d = dict(self.signed(), auto=bad)
            self.assertEqual(self.err(self.hub(op).create_chat, TH, d).status, 400, bad)
        self.assertEqual(op.calls, [])

    def test_create_auto_echo_validated(self):
        # A non-boolean echo is a relay failure and releases the signature; no echo falls back to asked.
        op = FakeOpener((201, dict(CHAT, auto="yes")), (201, dict(CHAT, auto=True)))
        hub = self.hub(op)
        d = self.signed(auto=True)
        self.assertEqual(self.err(hub.create_chat, TH, d).status, 502)
        self.assertEqual(hub.create_chat(TH, d)[1]["auto"], True)       # same signed body retries
        op = FakeOpener((201, CHAT))
        self.assertEqual(self.hub(op).create_chat(TH, self.signed(auto=True))[1]["auto"], True)


class Chats(Base):
    def test_list_sanitised_incl_auto(self):
        raw = {"chats": [dict(CHAT, auto=True),
                         {"id": "c-2", "engine": "local", "title": "Night " + TOKEN, "state": "idle",
                          "auto": "true", "first_message": "drop me"},
                         {"id": "bad id!", "auto": True}, {"id": "..", "auto": True},
                         {"id": "c-1", "title": "duplicate"}, "junk"],
               "extra": "drop me"}
        op = FakeOpener((200, raw))
        out = self.hub(op).chats()
        self.assertEqual([c["id"] for c in out["chats"]], ["c-1", "c-2"])
        self.assertIs(out["chats"][0]["auto"], True)
        self.assertIs(out["chats"][1]["auto"], False)                   # "true" is not a bool: reads off
        self.assertEqual(out["chats"][1]["title"], "Night ***")
        self.assertNotIn("first_message", out["chats"][1])
        self.assertNotIn(TOKEN, json.dumps(out))
        call = op.calls[0]
        self.assertEqual((call["method"], call["url"]), ("GET", "http://127.0.0.1:17871/api/chats"))
        self.assertEqual(call["headers"]["authorization"], "Bearer " + TOKEN)

    def test_list_keeps_daemon_order_and_last_activity(self):
        # Most recently used first is the daemon's order; the relay must
        # not reorder, and last_activity passes only when well-shaped.
        raw = {"chats": [dict(CHAT, id="c-new", last_activity="2026-12-18T11:00:00Z"),
                         dict(CHAT, id="c-old", last_activity="2026-12-17T09:00:00Z"),
                         dict(CHAT, id="c-bad", last_activity="yesterday " + TOKEN),
                         dict(CHAT, id="c-none")]}
        out = self.hub(FakeOpener((200, raw))).chats()
        self.assertEqual([c["id"] for c in out["chats"]], ["c-new", "c-old", "c-bad", "c-none"])
        self.assertEqual(out["chats"][0]["last_activity"], "2026-12-18T11:00:00Z")
        self.assertEqual(out["chats"][1]["last_activity"], "2026-12-17T09:00:00Z")
        self.assertNotIn("last_activity", out["chats"][2])
        self.assertNotIn("last_activity", out["chats"][3])
        self.assertNotIn(TOKEN, json.dumps(out))

    def test_list_context_pct_and_agent_passthrough(self):
        # Round 6h header fields: a real percent and agent (else engine) pass; junk/absent stay absent.
        raw = {"chats": [dict(CHAT, id="c-1", context_pct=13, agent="local"),
                         dict(CHAT, id="c-2", context_pct="13", engine="codex"),
                         dict(CHAT, id="c-3", context_pct=True),
                         dict(CHAT, id="c-4", engine="")]}
        out = self.hub(FakeOpener((200, raw))).chats()["chats"]
        self.assertEqual((out[0]["context_pct"], out[0]["agent"]), (13, "local"))
        self.assertNotIn("context_pct", out[1])
        self.assertEqual(out[1]["agent"], "codex")
        self.assertNotIn("context_pct", out[2])          # bool is not a percent
        self.assertNotIn("agent", out[3])

    def test_list_malformed_shapes(self):
        for raw in ({}, {"chats": {"x": 1}}, {"chats": None}):
            self.assertEqual(self.hub(FakeOpener((200, raw))).chats(), {"chats": []})


class Auto(Base):
    def test_turn_on_is_h_and_forwards_only_auto_and_mutation(self):
        op = FakeOpener((200, {"id": "c-1", "auto": True, "token": TOKEN}))
        d = self.signed_auto(auto=True)
        status, result = self.hub(op).set_chat_auto(TH, "c-1", d)
        self.assertEqual((status, result), (200, {"id": "c-1", "auto": True}))
        call = op.calls[0]
        self.assertEqual((call["method"], call["url"]),
                         ("POST", "http://127.0.0.1:17871/api/chats/c-1/auto"))
        self.assertEqual(call["body"], {"auto": True, "mutation_id": d["mutation_id"]})
        self.assertEqual(call["headers"]["authorization"], "Bearer " + TOKEN)
        args, kwargs = self.verifies[0]
        h = hashlib.sha256(b'{"auto":true,"chat_id":"c-1"}').hexdigest()
        self.assertEqual(args[1], f"desk-chat-auto|{d['mutation_id']}|{d['ts']}|{h}")
        self.assertEqual(kwargs.get("tier"), "H")
        self.assertNotIn(TOKEN, json.dumps(result))

    def test_turn_on_without_fingerprint_daemon_not_called(self):
        op = FakeOpener((200, {"id": "c-1", "auto": True}))
        hub = self.hub(op)
        e = self.err(hub.set_chat_auto, TH, "c-1", self.signed_auto(auto=True, sig=False))
        self.assertEqual((e.status, e.code, e.fields.get("tier")), (403, "fingerprint", "H"))
        d = self.signed_auto(chat_id="c-2", auto=True)                  # signed for another chat
        self.assertEqual(self.err(hub.set_chat_auto, TH, "c-1", d).code, "fingerprint")
        d = self.signed_auto(auto=False)                                # signed OFF, flipped to ON
        d["auto"] = True
        self.assertEqual(self.err(hub.set_chat_auto, TH, "c-1", d).code, "fingerprint")
        self.assertEqual(op.calls, [])

    def test_turn_off_needs_no_fingerprint(self):
        op = FakeOpener((200, {"chat": {"id": "c-1", "auto": False, "state": "running"}}))
        status, result = self.hub(op).set_chat_auto(TH, "c-1", self.signed_auto(auto=False, sig=False))
        self.assertEqual((status, result), (200, {"id": "c-1", "auto": False}))
        self.assertEqual(self.verifies[0][1].get("tier"), "0")
        # A signature sent anyway must still be valid (tier 0 rule): a bogus one is refused.
        d = dict(self.signed_auto(auto=False, sig=False), sig="AAAA")
        self.assertEqual(self.err(self.hub(FakeOpener()).set_chat_auto, TH, "c-1", d).status, 403)

    def test_validation_table(self):
        for chat_id, d in (("bad id!", self.signed_auto()), ("..", self.signed_auto()),
                           ("a/../b", self.signed_auto()), ("", self.signed_auto()),
                           ("c-1", dict(self.signed_auto(), extra=True)),
                           ("c-1", dict(self.signed_auto(), auto="true")),
                           ("c-1", dict(self.signed_auto(), auto=1)),
                           ("c-1", {k: v for k, v in self.signed_auto().items() if k != "auto"}),
                           ("c-1", dict(self.signed_auto(), mutation_id="short")),
                           ("c-1", dict(self.signed_auto(), ts="now")),
                           ("c-1", dict(self.signed_auto(), ts=True)),
                           ("c-1", "not-a-dict")):
            op = FakeOpener((200, {"id": "c-1", "auto": True}))
            e = self.err(self.hub(op).set_chat_auto, TH, chat_id, d)
            self.assertEqual((e.status, e.code), (400, "bad_args"), (chat_id, d))
            self.assertEqual(op.calls, [], (chat_id, d))

    def test_replay_dedupe_and_mutation_reuse(self):
        op = FakeOpener((200, {"id": "c-1", "auto": True}))
        hub = self.hub(op)
        d = self.signed_auto(auto=True)
        self.assertEqual(hub.set_chat_auto(TH, "c-1", d)[1]["auto"], True)
        again = hub.set_chat_auto(TH, "c-1", d)                         # lost response: same body replays
        self.assertEqual((again[0], again[1].get("deduped")), (200, True))
        self.assertEqual(len(op.calls), 1)                              # no second toggle, sig not rechecked
        other = self.signed_auto(auto=False, mid=d["mutation_id"], sig=False)
        e = self.err(hub.set_chat_auto, TH, "c-1", other)
        self.assertEqual((e.status, e.code), (409, "mutation_id_reused"))
        self.assertEqual(len(op.calls), 1)

    def test_daemon_echo_validated_and_signature_released(self):
        for echo in ({"id": "c-2", "auto": True}, {"id": "c-1", "auto": False},
                     {"id": "c-1", "auto": "true"}, {"auto": True}, {}):
            op = FakeOpener((200, echo), (200, {"id": "c-1", "auto": True}))
            hub = self.hub(op)
            d = self.signed_auto(auto=True)
            self.assertEqual(self.err(hub.set_chat_auto, TH, "c-1", d).status, 502, echo)
            self.assertEqual(hub.set_chat_auto(TH, "c-1", d)[1]["auto"], True, echo)   # retry, same sig

    def test_daemon_refusal_and_offline(self):
        op = FakeOpener((409, {"error": "chat_gone", "detail": "nope " + TOKEN}))
        hub = self.hub(op)
        d = self.signed_auto(auto=True)
        e = self.err(hub.set_chat_auto, TH, "c-1", d)
        self.assertEqual((e.status, e.code), (409, "chat_gone"))
        self.assertNotIn(TOKEN, e.detail)
        self.assertEqual(self.err(hub.set_chat_auto, TH, "c-1", d).status, 403)   # daemon decided: re-sign
        op = FakeOpener((0, urllib.error.URLError("refused")), (200, {"id": "c-1", "auto": True}))
        hub = self.hub(op)
        d = self.signed_auto(auto=True)
        self.assertEqual(self.err(hub.set_chat_auto, TH, "c-1", d).status, 503)
        self.assertEqual(hub.set_chat_auto(TH, "c-1", d)[0], 200)       # offline released the signature


class Load(Base):
    def test_success_validates_against_engines_and_forwards_only_model(self):
        op = FakeOpener((200, LOCAL_ENGINES), (202, LOAD_OK))
        d = self.signed_load()
        status, result = self.hub(op).load_local(TH, d)
        self.assertEqual((status, result), (202, {"state": "loading", "model": "qwen36", "loaded_id": "qwen"}))
        self.assertEqual([(c["method"], c["url"]) for c in op.calls],
                         [("GET", "http://127.0.0.1:17871/api/engines"),
                          ("POST", "http://127.0.0.1:17871/api/local/load")])
        self.assertEqual(op.calls[1]["body"], {"model": "qwen36"})      # exactly {model}, nothing else
        self.assertEqual(op.calls[1]["headers"]["authorization"], "Bearer " + TOKEN)
        args, kwargs = self.verifies[0]
        h = hashlib.sha256(b'{"model":"qwen36"}').hexdigest()
        self.assertEqual(args[1], f"desk-local-load|{d['mutation_id']}|{d['ts']}|{h}")   # signed text, exact
        self.assertEqual(kwargs.get("tier"), "H")
        self.assertNotIn(TOKEN, json.dumps(result))
        self.assertNotIn(TOKEN, json.dumps(self.logs))

    def test_denied_without_fingerprint_daemon_not_called(self):
        op = FakeOpener((200, LOCAL_ENGINES), (202, LOAD_OK))
        hub = self.hub(op)
        d = self.signed_load()
        d["sig"] = ""
        e = self.err(hub.load_local, TH, d)
        self.assertEqual((e.status, e.code, e.fields.get("tier")), (403, "fingerprint", "H"))
        d = self.signed_load()
        d["model"] = "qwen"                                             # tampered after signing
        self.assertEqual(self.err(hub.load_local, TH, d).code, "fingerprint")
        self.assertEqual(op.calls, [])

    def test_bad_shape_and_unknown_field_daemon_not_called(self):
        for d in (self.signed_load(model=""), self.signed_load(model="has space"),
                  self.signed_load(model="-flag"), self.signed_load(model="a;rm -rf"),
                  self.signed_load(model="x" * 129), dict(self.signed_load(), model=None),
                  dict(self.signed_load(), extra=True), dict(self.signed_load(), mutation_id="short"),
                  dict(self.signed_load(), ts="now"), dict(self.signed_load(), ts=True), "not-a-dict"):
            op = FakeOpener((200, LOCAL_ENGINES), (202, LOAD_OK))
            e = self.err(self.hub(op).load_local, TH, d)
            self.assertEqual((e.status, e.code), (400, "bad_args"), d)
            self.assertEqual(op.calls, [], d)

    def test_unknown_model_400_load_not_called_and_signature_released(self):
        op = FakeOpener((200, LOCAL_ENGINES), (200, LOCAL_ENGINES))
        hub = self.hub(op)
        d = self.signed_load(model="not-a-model")
        e = self.err(hub.load_local, TH, d)
        self.assertEqual((e.status, e.code), (400, "bad_args"))
        self.assertEqual([c["method"] for c in op.calls], ["GET"])      # engines read, load never called
        # nothing was decided on the PC: the same signed body may retry (and still gets the 400, not a 403)
        self.assertEqual(self.err(hub.load_local, TH, d).status, 400)

    def test_model_from_another_engine_or_wrong_case_is_unknown(self):
        # Only the LOCAL engine's ids count, matched exactly: a Claude model id and a case variant
        # of a real local id are both unknown, and the load endpoint is never called.
        engines = {"engines": [
            {"id": "claude", "label": "Claude", "available": True,
             "models": [{"id": "opus", "label": "Opus", "loaded": True}]},
            LOCAL_ENGINES["engines"][0]], "folder_roots": []}
        for model in ("opus", "QWEN36"):
            op = FakeOpener((200, engines))
            e = self.err(self.hub(op).load_local, TH, self.signed_load(model=model))
            self.assertEqual((e.status, e.code), (400, "bad_args"), model)
            self.assertEqual([c["method"] for c in op.calls], ["GET"], model)

    def test_engines_fetch_failure_propagates_load_not_called(self):
        op = FakeOpener((0, urllib.error.URLError("connection refused")))
        e = self.err(self.hub(op).load_local, TH, self.signed_load())
        self.assertEqual((e.status, e.code), (503, "mc_offline"))
        self.assertEqual(len(op.calls), 1)

    def test_replay_dedupe_and_mutation_reuse(self):
        op = FakeOpener((200, LOCAL_ENGINES), (202, LOAD_OK))
        hub = self.hub(op)
        d = self.signed_load()
        self.assertEqual(hub.load_local(TH, d)[1]["state"], "loading")
        again = hub.load_local(TH, d)                                   # lost response: same body replays
        self.assertEqual((again[0], again[1].get("deduped")), (202, True))
        self.assertEqual(len(op.calls), 2)                              # no second load, signature not rechecked
        other = self.signed_load(model="qwen", mid=d["mutation_id"])
        e = self.err(hub.load_local, TH, other)
        self.assertEqual((e.status, e.code), (409, "mutation_id_reused"))
        self.assertEqual(len(op.calls), 2)

    def test_daemon_409_and_429_pass_through_redacted_signature_kept(self):
        for code, err in ((409, "load_in_progress"), (429, "rate_limited"), (400, "unknown_model")):
            op = FakeOpener((200, LOCAL_ENGINES),
                            (code, {"ok": False, "error": err, "detail": "nope " + TOKEN}))
            hub = self.hub(op)
            d = self.signed_load()
            e = self.err(hub.load_local, TH, d)
            self.assertEqual((e.status, e.code), (code, err))
            self.assertNotIn(TOKEN, e.detail)
            # the daemon decided: the signature stays spent, a retry must re-sign
            self.assertEqual(self.err(hub.load_local, TH, d).status, 403)

    def test_offline_releases_signature_for_retry(self):
        op = FakeOpener((200, LOCAL_ENGINES), (0, urllib.error.URLError("refused")),
                        (200, LOCAL_ENGINES), (202, LOAD_OK))
        hub = self.hub(op)
        d = self.signed_load()
        self.assertEqual(self.err(hub.load_local, TH, d).status, 503)
        self.assertEqual(hub.load_local(TH, d)[0], 202)                 # same signature still usable

    def test_status_poll_sanitised(self):
        op = FakeOpener((200, {"ok": True, "state": "failed", "model": "qwen36", "loaded_id": "qwen",
                               "error": "boom " + TOKEN, "token": TOKEN}))
        out = self.hub(op).load_status()
        self.assertEqual(out, {"state": "failed", "model": "qwen36", "loaded_id": "qwen", "error": "boom ***"})
        self.assertEqual((op.calls[0]["method"], op.calls[0]["url"]),
                         ("GET", "http://127.0.0.1:17871/api/local/load"))
        out = self.hub(FakeOpener((200, {"state": "idle", "model": "", "loaded_id": ""}))).load_status()
        self.assertEqual(out, {"state": "idle", "model": "", "loaded_id": ""})
        e = self.err(self.hub(FakeOpener((200, {"state": "exploded"}))).load_status)
        self.assertEqual((e.status, e.code), (502, "relay_bad_response"))
        self.assertNotIn(TOKEN, json.dumps(out))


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

    def test_token_fragment_cannot_leak_through_a_cap_boundary(self):
        # Capping before redacting would keep the token fragment that straddles the cap (note 200,
        # bench note 500, load error / daemon detail 300); redaction must run on the full string first.
        raw = {"engines": [{"id": "local", "label": "Local", "available": True, "models": [
            {"id": "qwen36", "label": "Q", "note": "x" * 195 + TOKEN,
             "bench": {"tests": [{"name": "t", "result": "r", "note": "y" * 495 + TOKEN}]}}]}],
               "folder_roots": []}
        out = self.hub(FakeOpener((200, raw))).engines()
        self.assertNotIn(TOKEN[:5], json.dumps(out))
        op = FakeOpener((200, {"state": "failed", "model": "qwen36", "loaded_id": "",
                               "error": "z" * 295 + TOKEN}))
        self.assertNotIn(TOKEN[:5], self.hub(op).load_status()["error"])
        op = FakeOpener((429, {"error": "rate_limited", "detail": "z" * 295 + TOKEN}))
        e = self.err(self.hub(op).engines)
        self.assertEqual((e.status, e.code), (429, "rate_limited"))
        self.assertNotIn(TOKEN[:5], e.detail)

    def test_daemon_error_code_cannot_echo_the_token(self):
        # A token that happens to match the error-code shape must not pass through as the code,
        # and neither may a long fragment of a longer token; the generic code is used instead.
        hex_token = "abcdef0123456789abcdef0123456789"
        for err in (hex_token, hex_token[:20]):
            op = FakeOpener((429, {"error": err, "detail": "slow down"}))
            e = self.err(self.hub(op, MCDESK_TOKEN=hex_token).engines)
            self.assertEqual((e.status, e.code), (429, "rate_limited"))
            self.assertNotIn(hex_token[:12], json.dumps(e.body()))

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

    def test_local_load_is_h(self):
        self.assertEqual(tiers.local_load_tier(), "H")

    def test_chat_auto_on_is_h_off_is_0(self):
        self.assertEqual(tiers.chat_auto_tier(True), "H")               # one fingerprint arms the chat
        self.assertEqual(tiers.chat_auto_tier(False), "0")              # disarming never waits
        for bad in ("true", 1, None, 0):
            self.assertEqual(tiers.chat_auto_tier(bad), "H", bad)       # malformed never slips in at tier 0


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

    def test_chat_list_and_auto_routes_auth_and_not_configured(self):
        self.state.desk.opener = FakeOpener(
            (200, {"chats": [dict(CHAT, auto=True)]}),
            (200, {"id": "c-1", "auto": True}),
            (200, {"id": "c-1", "auto": False}))
        self.assertEqual(self.c.get("/api/desk/chats").status_code, 401)
        self.assertEqual(self.c.post("/api/desk/chats/c-1/auto", json={}).status_code, 401)
        r = self.c.get("/api/desk/chats", headers=self.h)
        self.assertEqual((r.status_code, r.json()["chats"][0]["auto"]), (200, True))
        # ON without a fingerprint is refused at the Pi; the daemon toggle is not called for it.
        r = self.c.post("/api/desk/chats/c-1/auto", headers=self.h, json=self.signed_auto(auto=True, sig=False))
        self.assertEqual((r.status_code, r.json()["error"], r.json()["tier"]), (403, "fingerprint", "H"))
        r = self.c.post("/api/desk/chats/c-1/auto", headers=self.h, json=self.signed_auto(auto=True))
        self.assertEqual((r.status_code, r.json()), (200, {"id": "c-1", "auto": True}))
        # OFF needs no fingerprint.
        r = self.c.post("/api/desk/chats/c-1/auto", headers=self.h, json=self.signed_auto(auto=False, sig=False))
        self.assertEqual((r.status_code, r.json()), (200, {"id": "c-1", "auto": False}))
        self.assertNotIn(TOKEN, r.text)
        off = mcpi.AppState(dict(mcpi.DEFAULTS, PC_TOKEN="pc-test"))
        t2 = off.add_token("x")
        h2 = {"Authorization": "Bearer " + t2}
        client = TestClient(mcpi.make_app(off))
        for r in (client.get("/api/desk/chats", headers=h2),
                  client.post("/api/desk/chats/c-1/auto", headers=h2, json={})):
            self.assertEqual((r.status_code, r.json()["error"]), (404, "not_configured"))

    def test_local_load_routes_auth_and_not_configured(self):
        self.state.desk.opener = FakeOpener(
            (200, LOCAL_ENGINES), (202, LOAD_OK),
            (200, {"state": "loading", "model": "qwen36", "loaded_id": "qwen"}))
        self.assertEqual(self.c.post("/api/desk/local/load", json={}).status_code, 401)
        self.assertEqual(self.c.get("/api/desk/local/load").status_code, 401)
        r = self.c.post("/api/desk/local/load", headers=self.h, json=self.signed_load())
        self.assertEqual((r.status_code, r.json()["state"], r.json()["model"]), (202, "loading", "qwen36"))
        r = self.c.get("/api/desk/local/load", headers=self.h)
        self.assertEqual((r.status_code, r.json()["state"]), (200, "loading"))
        self.assertNotIn(TOKEN, r.text)
        off = mcpi.AppState(dict(mcpi.DEFAULTS, PC_TOKEN="pc-test"))
        t2 = off.add_token("x")
        h2 = {"Authorization": "Bearer " + t2}
        client = TestClient(mcpi.make_app(off))
        for r in (client.post("/api/desk/local/load", headers=h2, json={}),
                  client.get("/api/desk/local/load", headers=h2)):
            self.assertEqual((r.status_code, r.json()["error"]), (404, "not_configured"))


if __name__ == "__main__":
    unittest.main()
