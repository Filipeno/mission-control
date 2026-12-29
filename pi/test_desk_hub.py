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

from fastapi.testclient import TestClient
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
QUEUE = {"id": "c-1", "state": "working", "token": TOKEN, "queue": [
    {"qid": "q-1", "text": "first\nsecond " + TOKEN, "origin": "phone",
     "created_at": "2026-12-18T18:00:00Z", "secret": "drop me"},
    {"qid": "q-2", "text": "later", "origin": "web", "created_at": "2026-12-18T18:01:00+01:00"}]}
COMMANDS = {"commands": [
    {"name": "think", "args": "off|on|auto|deep", "description": "thinking " + TOKEN,
     "engines": ["local", "bogus", "local"], "secret": "drop me"},
    {"name": "help", "args": "", "description": "list commands", "engines": ["claude", "local"]},
    {"name": "bad name!", "args": "", "description": "drop", "engines": []},
    {"name": "think", "args": "dup", "description": "drop", "engines": []},
    "junk"],
    "extra": "drop me"}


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

    def signed_org(self, chat_id="c-1", key=None, mid=None, sig=True, **fields):
        mid = mid or secrets.token_hex(8)
        ts = int(time.time())
        h = hashlib.sha256(json.dumps(dict({"chat_id": chat_id}, **fields), sort_keys=True,
                                      separators=(",", ":"), ensure_ascii=False).encode("utf-8")).hexdigest()
        return dict(fields, mutation_id=mid, ts=ts,
                    sig=(key or self.key).sign(f"desk-chat-org|{mid}|{ts}|{h}") if sig else "")

    def signed_fork(self, chat_id="c-1", at_turn=2, expect="fix the bug", prompt="try again",
                    key=None, mid=None, sig=True, omit=()):
        # expect/prompt omitted from the body still sign as "" (desk_hub normalises them).
        content = {"chat_id": chat_id, "at_turn": at_turn,
                   "expect": "" if "expect" in omit else expect,
                   "prompt": "" if "prompt" in omit else prompt}
        mid = mid or secrets.token_hex(8)
        ts = int(time.time())
        h = hashlib.sha256(json.dumps(content, sort_keys=True, separators=(",", ":"),
                                      ensure_ascii=False).encode("utf-8")).hexdigest()
        d = {"at_turn": at_turn, "mutation_id": mid, "ts": ts,
             "sig": (key or self.key).sign(f"desk-chat-fork|{mid}|{ts}|{h}") if sig else ""}
        if "expect" not in omit:
            d["expect"] = expect
        if "prompt" not in omit:
            d["prompt"] = prompt
        return d

    def signed_kill_switch(self, on=True, key=None, mid=None, sig=True):
        mid = mid or secrets.token_hex(8)
        ts = int(time.time())
        h = hashlib.sha256(json.dumps({"on": on}, sort_keys=True,
                                      separators=(",", ":"), ensure_ascii=False).encode("utf-8")).hexdigest()
        return {"on": on, "mutation_id": mid, "ts": ts,
                "sig": (key or self.key).sign(f"desk-kill-switch|{mid}|{ts}|{h}") if sig else ""}

    def signed_offload(self, profile="gaming", reason="from phone", execute=None,
                       key=None, mid=None, sig=True):
        # execute=None omits the field (dry-run default); the signed content always
        # carries the normalised execute bool, exactly as desk_hub hashes it.
        mid = mid or secrets.token_hex(8)
        ts = int(time.time())
        content = {"profile": profile, "reason": reason, "execute": bool(execute)}
        h = hashlib.sha256(json.dumps(content, sort_keys=True, separators=(",", ":"),
                                      ensure_ascii=False).encode("utf-8")).hexdigest()
        d = {"profile": profile, "reason": reason, "mutation_id": mid, "ts": ts,
             "sig": (key or self.key).sign(f"desk-offload-apply|{mid}|{ts}|{h}") if sig else ""}
        if execute is not None:
            d["execute"] = execute
        return d

    def signed_load(self, model="qwen36", key=None, mid=None):
        mid = mid or secrets.token_hex(8)
        ts = int(time.time())
        h = hashlib.sha256(json.dumps({"model": model}, sort_keys=True, separators=(",", ":"),
                                      ensure_ascii=False).encode("utf-8")).hexdigest()
        return {"model": model, "mutation_id": mid, "ts": ts,
                "sig": (key or self.key).sign(f"desk-local-load|{mid}|{ts}|{h}")}

    def signed_cancel_load(self, key=None, mid=None, sig=True):
        mid = mid or secrets.token_hex(8)
        ts = int(time.time())
        h = hashlib.sha256(json.dumps({"cancel": True}, sort_keys=True, separators=(",", ":"),
                                      ensure_ascii=False).encode("utf-8")).hexdigest()
        return {"mutation_id": mid, "ts": ts,
                "sig": (key or self.key).sign(f"desk-local-load-cancel|{mid}|{ts}|{h}") if sig else ""}

    def signed_queue_add(self, chat_id="c-1", text="next please", key=None, mid=None, sig=True):
        mid = mid or secrets.token_hex(8)
        ts = int(time.time())
        h = hashlib.sha256(json.dumps({"chat_id": chat_id, "text": text}, sort_keys=True,
                                      separators=(",", ":"), ensure_ascii=False).encode("utf-8")).hexdigest()
        return {"text": text, "mutation_id": mid, "ts": ts,
                "sig": (key or self.key).sign(f"desk-chat-queue-add|{mid}|{ts}|{h}") if sig else ""}

    def signed_queue_action(self, chat_id="c-1", qid="q-1", action="edit", key=None, mid=None, sig=True, **k):
        content = dict({"chat_id": chat_id, "qid": qid, "action": action}, **k)
        mid = mid or secrets.token_hex(8)
        ts = int(time.time())
        h = hashlib.sha256(json.dumps(content, sort_keys=True, separators=(",", ":"),
                                      ensure_ascii=False).encode("utf-8")).hexdigest()
        return dict({"action": action}, **k, mutation_id=mid, ts=ts,
                    sig=(key or self.key).sign(f"desk-chat-queue|{mid}|{ts}|{h}") if sig else "")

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
        self.assertEqual(self.verifies[0][1].get("tier"), "0")          # no fingerprint (Filip 2026-12-18)
        self.assertNotIn("fix the bug", json.dumps(self.logs))          # the first message is not logged

    def test_empty_first_message_creates_an_idle_chat(self):
        # Round 6i: the prompt is optional - "" is forwarded as-is (signed content too) and the
        # daemon preloads/lands idle. Whitespace-only stays a 400 (validation table).
        op = FakeOpener((201, dict(CHAT, state="idle", title="codex")))
        status, chat = self.hub(op).create_chat(TH, self.signed(first_message=""))
        self.assertEqual((status, chat["state"]), (201, "idle"))
        self.assertEqual(op.calls[0]["body"]["first_message"], "")
        self.assertEqual(self.verifies[0][1].get("tier"), "0")          # no fingerprint

    def test_local_empty_folder_and_unc_and_posix(self):
        for k in ({"engine": "local", "folder": "", "model": "Qwen3.6-35B-A3B:q4", "effort": ""},
                  {"folder": "\\\\pc\\share\\proj"}, {"folder": "/home/filip/proj"}):
            op = FakeOpener((201, CHAT))
            self.assertEqual(self.hub(op).create_chat(TH, self.signed(**k))[0], 201, k)

    def test_no_fingerprint_needed_but_sent_sig_must_be_valid(self):
        op = FakeOpener((201, CHAT))
        hub = self.hub(op)
        d = self.signed()
        d["sig"] = ""                                            # tier 0: no signature needed
        self.assertEqual(hub.create_chat(TH, d)[0], 201)
        d = self.signed()
        d["first_message"] = "tampered after signing"            # a sent sig must still be valid
        e = self.err(hub.create_chat, TH, d)
        self.assertEqual((e.status, e.code, e.fields.get("tier")), (403, "fingerprint", "0"))
        self.assertEqual(len(op.calls), 1)                       # tampered body never forwarded

    def test_window_key_and_unsigned_both_work(self):
        m = Key()
        ts = int(time.time())
        self.claude.register_key(TH, m.spki, "m", {"ts": ts, "sig": self.key.sign(f"keyreg|m|{m.spki}|{ts}")})
        op = FakeOpener((201, CHAT), (201, CHAT), (201, CHAT))
        hub = self.hub(op)
        self.assertEqual(hub.create_chat(TH, self.signed(key=m))[0], 201)   # window key: fine at tier 0
        self.assertEqual(hub.create_chat(TH, self.signed())[0], 201)        # every-time key: fine
        d = self.signed(); d["sig"] = ""
        self.assertEqual(hub.create_chat(TH, d)[0], 201)                    # unsigned: fine

    def test_validation_table(self):
        cases = [
            {"engine": "chatgpt"}, {"engine": ""}, {"effort": "max"}, {"effort": "LOW"},
            {"title": "x" * 121}, {"title": "a\nb"}, {"first_message": "   "}, {"first_message": "\n\t"},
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
        self.assertEqual(self.verifies[0][1].get("tier"), "0")          # arming at creation: no fingerprint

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


    def test_create_ask(self):
        op = FakeOpener((201, dict(CHAT, ask=True)))
        chat = self.hub(op).create_chat(TH, self.signed(ask=True, engine="claude"))[1]
        self.assertIs(chat["ask"], True)
        self.assertEqual(len(op.calls), 1)

    def test_create_ask_unsigned_like_a_plain_start(self):
        op = FakeOpener((201, dict(CHAT, ask=True)))
        d = dict(self.signed(ask=True, engine="claude"), sig="")
        self.assertIs(self.hub(op).create_chat(TH, d)[1]["ask"], True)

    def test_create_ask_cannot_be_dropped_or_changed(self):
        op = FakeOpener()
        d = self.signed(ask=True, engine="claude")
        dropped = {k: v for k, v in d.items() if k != "ask"}
        for bad in (dropped, dict(d, ask=False)):
            self.assertEqual(self.err(self.hub(op).create_chat, TH, bad).status, 403, bad)
        for bad in (self.signed(ask=True, auto=True, engine="claude"), self.signed(ask=True, engine="codex")):
            self.assertEqual(self.err(self.hub(op).create_chat, TH, bad).status, 400, bad)
        self.assertEqual(op.calls, [])

    def test_create_ask_fails_closed_on_old_daemon(self):
        for reply in ((403, {"error": "forbidden_ask"}),
                      (400, {"error": "bad_args", "detail": 'unknown field "ask"'}),
                      (201, CHAT)):
            e = self.err(self.hub(FakeOpener(reply)).create_chat, TH, self.signed(ask=True, engine="claude"))
            self.assertEqual(e.status, 409, reply)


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

    def test_list_queue_count_passthrough(self):
        # Round 6i: a real count within the per-chat cap passes; junk/absent stay absent.
        raw = {"chats": [dict(CHAT, id="c-1", queue_count=3), dict(CHAT, id="c-2", queue_count=0),
                         dict(CHAT, id="c-3", queue_count="3"), dict(CHAT, id="c-4", queue_count=True),
                         dict(CHAT, id="c-5", queue_count=21), dict(CHAT, id="c-6")]}
        out = self.hub(FakeOpener((200, raw))).chats()["chats"]
        self.assertEqual((out[0]["queue_count"], out[1]["queue_count"]), (3, 0))
        for chat in out[2:]:
            self.assertNotIn("queue_count", chat, chat["id"])

    def test_list_malformed_shapes(self):
        for raw in ({}, {"chats": {"x": 1}}, {"chats": None}):
            self.assertEqual(self.hub(FakeOpener((200, raw))).chats(), {"chats": []})

    def test_list_pinned_archived_strict_bools(self):
        # Like auto: only a real bool is true; absent (old daemon) or junk reads as False.
        raw = {"chats": [dict(CHAT, id="c-1", pinned=True, archived=False, title="Override"),
                         dict(CHAT, id="c-2", pinned="true", archived=1),
                         dict(CHAT, id="c-3")]}
        out = self.hub(FakeOpener((200, raw))).chats()["chats"]
        self.assertEqual([(c["pinned"], c["archived"]) for c in out],
                         [(True, False), (False, False), (False, False)])
        self.assertEqual(out[0]["title"], "Override")             # title carries the override


class Auto(Base):
    def test_turn_on_is_tier_0_and_forwards_only_auto_and_mutation(self):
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
        self.assertEqual(kwargs.get("tier"), "0")
        self.assertNotIn(TOKEN, json.dumps(result))

    def test_turn_on_needs_no_fingerprint_but_sent_sig_must_be_valid(self):
        op = FakeOpener((200, {"id": "c-1", "auto": True}))
        hub = self.hub(op)
        status, result = hub.set_chat_auto(TH, "c-1", self.signed_auto(auto=True, sig=False))
        self.assertEqual((status, result), (200, {"id": "c-1", "auto": True}))   # arming: tier 0
        d = self.signed_auto(chat_id="c-2", auto=True)                  # signed for another chat
        e = self.err(hub.set_chat_auto, TH, "c-1", d)
        self.assertEqual((e.status, e.code, e.fields.get("tier")), (403, "fingerprint", "0"))
        d = self.signed_auto(auto=False)                                # signed OFF, flipped to ON
        d["auto"] = True
        self.assertEqual(self.err(hub.set_chat_auto, TH, "c-1", d).code, "fingerprint")
        self.assertEqual(len(op.calls), 1)                              # tampered bodies never forwarded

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


AGENTS = {"queue": [
              {"id": "msg_2", "agent": "muse@cloud", "type": "job.run", "chat": "c-1", "state": "queued",
               "position": 1, "ahead": 0, "position_at_accept": 2, "enqueued_at": "2026-12-20T05:00:00Z",
               "waited_ms": 42000, "reason": "per_agent_cap",
               "reason_detail": "per-agent cap 1/1 — muse@cloud already running " + TOKEN,
               "blocked_by": "muse@cloud", "secret": "drop me", "body": {"text": "drop me too"}},
              {"id": "", "agent": "drop"}, "junk",
              {"id": "msg_3", "agent": "gemini", "type": "chat.send", "chat": "", "state": "queued",
               "position": "2", "ahead": True, "waited_ms": -5, "enqueued_at": "yesterday",
               "reason": "kill_switch", "reason_detail": "kill switch is on", "blocked_by": "kill_switch"}],
          "running": [
              {"id": "msg_1", "agent": "muse@cloud", "type": "job.run", "chat": "c-1", "state": "running",
               "position": 0, "ahead": 0, "position_at_accept": 1, "enqueued_at": "2026-12-20T04:59:00Z",
               "started_at": "2026-12-20T05:00:00Z", "waited_ms": 60000, "running_ms": 30000,
               "reason": "drop me", "secret": "drop me"}],
          "sessions": [
              {"agent": "muse@cloud", "chat": "c-1", "state": "idle",
               "started_at": "2026-12-20T04:00:00Z", "last_activity": "2026-12-20T05:01:00Z",
               "turns": 7, "secret": "drop me"},
              {"agent": "", "chat": "", "state": "drop"}, "junk"],
          "counts": {"queued": 2, "running": 1, "sessions": 1,
                     "queued_by_agent": {"muse@cloud": 1, "gemini": 1, "bad": "x", "": 3},
                     "running_by_agent": {"muse@cloud": 1}, "extra": "drop me"},
          "caps": {"max_concurrent": 3, "per_agent": 1, "queue_cap": 100, "daily_cap": 500,
                   "usage_today_by_agent": {"muse@cloud": 12}, "extra": "drop me"},
          "kill_switch": False, "state_corrupt": False, "generated_at": "2026-12-20T05:01:30Z",
          "token": TOKEN, "extra": "drop me"}


class Org(Base):
    def test_pin_and_rename_tier_0_forwards_only_present_fields(self):
        op = FakeOpener((200, {"id": "c-1", "pinned": True, "archived": False,
                               "title": "Night run", "token": TOKEN}))
        d = self.signed_org(pinned=True, title="  Night run  ")   # daemon trims the title
        status, result = self.hub(op).set_chat_org(TH, "c-1", d)
        self.assertEqual((status, result),
                         (200, {"id": "c-1", "pinned": True, "archived": False, "title": "Night run"}))
        call = op.calls[0]
        self.assertEqual((call["method"], call["url"]),
                         ("POST", "http://127.0.0.1:17871/api/chats/c-1/org"))
        self.assertEqual(call["body"], {"pinned": True, "title": "  Night run  ",
                                        "mutation_id": d["mutation_id"]})   # no archived invented
        args, kwargs = self.verifies[0]
        h = hashlib.sha256(b'{"chat_id":"c-1","pinned":true,"title":"  Night run  "}').hexdigest()
        self.assertEqual(args[1], f"desk-chat-org|{d['mutation_id']}|{d['ts']}|{h}")
        self.assertEqual(kwargs.get("tier"), "0")
        self.assertNotIn(TOKEN, json.dumps(result))

    def test_archive_and_clear_title_need_no_fingerprint(self):
        op = FakeOpener((200, {"id": "c-1", "pinned": False, "archived": True, "title": ""}))
        status, result = self.hub(op).set_chat_org(
            TH, "c-1", self.signed_org(archived=True, title="", sig=False))
        self.assertEqual((status, result),
                         (200, {"id": "c-1", "pinned": False, "archived": True, "title": ""}))
        self.assertEqual(self.verifies[0][1].get("tier"), "0")
        # A signature sent anyway must still be valid (tier 0 rule): a bogus one is refused.
        d = dict(self.signed_org(pinned=True, sig=False), sig="AAAA")
        self.assertEqual(self.err(self.hub(FakeOpener()).set_chat_org, TH, "c-1", d).status, 403)

    def test_validation_table_and_unknown_field(self):
        for chat_id, d in (("bad id!", self.signed_org(pinned=True)),
                           ("..", self.signed_org(pinned=True)),
                           ("c-1", dict(self.signed_org(pinned=True), extra=True)),
                           ("c-1", self.signed_org(pinned="true")),
                           ("c-1", self.signed_org(archived=1)),
                           ("c-1", self.signed_org(title=42)),
                           ("c-1", self.signed_org(title="x" * 121)),
                           ("c-1", self.signed_org(title="a\nb")),
                           ("c-1", self.signed_org()),                    # no org field at all
                           ("c-1", dict(self.signed_org(pinned=True), mutation_id="short")),
                           ("c-1", "not-a-dict")):
            op = FakeOpener((200, {"id": "c-1", "pinned": True, "archived": False, "title": ""}))
            e = self.err(self.hub(op).set_chat_org, TH, chat_id, d)
            self.assertEqual((e.status, e.code), (400, "bad_args"), (chat_id, d))
            self.assertEqual(op.calls, [], (chat_id, d))

    def test_replay_dedupe_and_mutation_reuse(self):
        op = FakeOpener((200, {"id": "c-1", "pinned": True, "archived": False, "title": ""}))
        hub = self.hub(op)
        d = self.signed_org(pinned=True)
        self.assertEqual(hub.set_chat_org(TH, "c-1", d)[1]["pinned"], True)
        again = hub.set_chat_org(TH, "c-1", d)                    # lost response: same body replays
        self.assertEqual((again[0], again[1].get("deduped")), (200, True))
        self.assertEqual(len(op.calls), 1)
        other = self.signed_org(pinned=False, mid=d["mutation_id"], sig=False)
        e = self.err(hub.set_chat_org, TH, "c-1", other)
        self.assertEqual((e.status, e.code), (409, "mutation_id_reused"))
        self.assertEqual(len(op.calls), 1)

    def test_daemon_echo_validated_and_signature_released(self):
        for echo in ({"id": "c-2", "pinned": True, "archived": False, "title": ""},
                     {"id": "c-1", "pinned": False, "archived": False, "title": ""},
                     {"id": "c-1", "pinned": "true", "archived": False, "title": ""},
                     {"id": "c-1", "pinned": True, "archived": False},          # no title string
                     {"id": "c-1", "pinned": True, "archived": False, "title": "other"},
                     {}):
            op = FakeOpener((200, echo),
                            (200, {"id": "c-1", "pinned": True, "archived": False, "title": "Fix it"}))
            hub = self.hub(op)
            d = self.signed_org(pinned=True, title="Fix it")
            self.assertEqual(self.err(hub.set_chat_org, TH, "c-1", d).status, 502, echo)
            self.assertEqual(hub.set_chat_org(TH, "c-1", d)[1]["pinned"], True, echo)  # retry, same sig


class Fork(Base):
    def test_fork_tier_0_forwards_exactly_at_turn_expect_prompt(self):
        op = FakeOpener((201, {"id": "c-2", "fork_of": "c-1", "at_turn": 2, "token": TOKEN}))
        d = self.signed_fork()
        status, result = self.hub(op).fork_chat(TH, "c-1", d)
        self.assertEqual((status, result), (201, {"id": "c-2", "fork_of": "c-1", "at_turn": 2}))
        call = op.calls[0]
        self.assertEqual((call["method"], call["url"]),
                         ("POST", "http://127.0.0.1:17871/api/chats/c-1/fork"))
        self.assertEqual(call["body"], {"at_turn": 2, "expect": "fix the bug",
                                        "prompt": "try again"})   # no mutation_id forwarded
        args, kwargs = self.verifies[0]
        h = hashlib.sha256(b'{"at_turn":2,"chat_id":"c-1","expect":"fix the bug",'
                           b'"prompt":"try again"}').hexdigest()
        self.assertEqual(args[1], f"desk-chat-fork|{d['mutation_id']}|{d['ts']}|{h}")
        self.assertEqual(kwargs.get("tier"), "0")
        self.assertNotIn(TOKEN, json.dumps(result))

    def test_omitted_expect_prompt_sign_as_empty_and_need_no_fingerprint(self):
        op = FakeOpener((201, {"id": "c-9", "fork_of": "c-1", "at_turn": 1}))
        d = self.signed_fork(at_turn=1, omit=("expect", "prompt"), sig=False)
        status, result = self.hub(op).fork_chat(TH, "c-1", d)
        self.assertEqual((status, result), (201, {"id": "c-9", "fork_of": "c-1", "at_turn": 1}))
        self.assertEqual(op.calls[0]["body"], {"at_turn": 1, "expect": "", "prompt": ""})
        self.assertEqual(self.verifies[0][1].get("tier"), "0")
        # A signature sent anyway must still be valid (tier 0 rule): a bogus one is refused.
        d = dict(self.signed_fork(sig=False), sig="AAAA")
        self.assertEqual(self.err(self.hub(FakeOpener()).fork_chat, TH, "c-1", d).status, 403)

    def test_validation_table_and_unknown_field(self):
        for chat_id, d in (("bad id!", self.signed_fork()),
                           ("..", self.signed_fork()),
                           ("c-1", dict(self.signed_fork(), read_only=True)),
                           ("c-1", dict(self.signed_fork(), cwd="D:\\x")),
                           ("c-1", self.signed_fork(at_turn=0)),
                           ("c-1", self.signed_fork(at_turn=100001)),
                           ("c-1", self.signed_fork(at_turn=True)),
                           ("c-1", self.signed_fork(at_turn="2")),
                           ("c-1", self.signed_fork(expect=42)),
                           ("c-1", self.signed_fork(expect="x" * 4097)),
                           ("c-1", self.signed_fork(prompt="x" * (64 * 1024 + 1))),
                           ("c-1", self.signed_fork(prompt="a\x01b")),
                           ("c-1", dict(self.signed_fork(), mutation_id="short")),
                           ("c-1", "not-a-dict")):
            op = FakeOpener((201, {"id": "c-2", "fork_of": "c-1", "at_turn": 2}))
            e = self.err(self.hub(op).fork_chat, TH, chat_id, d)
            self.assertEqual((e.status, e.code), (400, "bad_args"), (chat_id, str(d)[:80]))
            self.assertEqual(op.calls, [], (chat_id, str(d)[:80]))

    def test_replay_dedupe_and_mutation_reuse(self):
        op = FakeOpener((201, {"id": "c-2", "fork_of": "c-1", "at_turn": 2}))
        hub = self.hub(op)
        d = self.signed_fork()
        self.assertEqual(hub.fork_chat(TH, "c-1", d)[1]["id"], "c-2")
        again = hub.fork_chat(TH, "c-1", d)                    # lost response: same branch, no 2nd fork
        self.assertEqual((again[0], again[1].get("deduped"), again[1]["id"]), (201, True, "c-2"))
        self.assertEqual(len(op.calls), 1)
        other = self.signed_fork(at_turn=3, mid=d["mutation_id"], sig=False)
        e = self.err(hub.fork_chat, TH, "c-1", other)
        self.assertEqual((e.status, e.code), (409, "mutation_id_reused"))
        self.assertEqual(len(op.calls), 1)

    def test_daemon_echo_validated_and_signature_released(self):
        for echo in ({"id": "c-1", "fork_of": "c-1", "at_turn": 2},     # source id: not a fork
                     {"id": "c-2", "fork_of": "c-9", "at_turn": 2},
                     {"id": "c-2", "fork_of": "c-1", "at_turn": 3},
                     {"id": "c-2", "fork_of": "c-1"},                   # no at_turn echo
                     {"fork_of": "c-1", "at_turn": 2},                  # no new id
                     {}):
            op = FakeOpener((201, echo), (201, {"id": "c-2", "fork_of": "c-1", "at_turn": 2}))
            hub = self.hub(op)
            d = self.signed_fork()
            self.assertEqual(self.err(hub.fork_chat, TH, "c-1", d).status, 502, echo)
            self.assertEqual(hub.fork_chat(TH, "c-1", d)[1]["id"], "c-2", echo)  # retry, same sig

    def test_daemon_404_passes_through_as_not_found(self):
        op = FakeOpener((404, {"ok": False, "error": "not_found", "detail": "no such chat"}))
        e = self.err(self.hub(op).fork_chat, TH, "c-1", self.signed_fork())
        self.assertEqual((e.status, e.code), (404, "not_found"))


class Agents(Base):
    def test_snapshot_sanitised_reason_kept_junk_dropped(self):
        op = FakeOpener((200, AGENTS))
        out = self.hub(op).agents()
        self.assertEqual(op.calls[0]["url"], "http://127.0.0.1:17871/api/bots/queue")
        self.assertEqual([q["id"] for q in out["queue"]], ["msg_2", "msg_3"])
        q = out["queue"][0]
        self.assertEqual((q["agent"], q["position"], q["ahead"], q["waited_ms"]),
                         ("muse@cloud", 1, 0, 42000))
        self.assertEqual(q["reason"], "per_agent_cap")
        self.assertIn("per-agent cap 1/1", q["reason_detail"])
        self.assertEqual(q["blocked_by"], "muse@cloud")
        self.assertNotIn("secret", q)
        self.assertNotIn("body", q)
        bad = out["queue"][1]                                     # malformed ints/stamp read as 0/""
        self.assertEqual((bad["position"], bad["ahead"], bad["waited_ms"], bad["enqueued_at"]),
                         (0, 0, 0, ""))
        self.assertEqual(bad["reason"], "kill_switch")
        run = out["running"][0]
        self.assertEqual((run["started_at"], run["running_ms"]), ("2026-12-20T05:00:00Z", 30000))
        self.assertNotIn("reason", run)
        self.assertNotIn("secret", run)
        self.assertEqual(out["sessions"], [{"agent": "muse@cloud", "chat": "c-1", "state": "idle",
                                            "started_at": "2026-12-20T04:00:00Z",
                                            "last_activity": "2026-12-20T05:01:00Z", "turns": 7}])
        self.assertEqual(out["counts"], {"queued": 2, "running": 1, "sessions": 1,
                                         "queued_by_agent": {"muse@cloud": 1, "gemini": 1},
                                         "running_by_agent": {"muse@cloud": 1}})
        self.assertEqual(out["caps"], {"max_concurrent": 3, "per_agent": 1, "queue_cap": 100,
                                       "daily_cap": 500, "usage_today_by_agent": {"muse@cloud": 12}})
        self.assertIs(out["kill_switch"], False)
        self.assertIs(out["state_corrupt"], False)
        self.assertEqual(out["generated_at"], "2026-12-20T05:01:30Z")
        self.assertNotIn(TOKEN, json.dumps(out))
        self.assertNotIn("extra", out)

    def test_structurally_wrong_answer_is_502(self):
        for raw in ({}, dict(AGENTS, queue={}), dict(AGENTS, running=None),
                    dict(AGENTS, sessions="x"), dict(AGENTS, counts=[]), dict(AGENTS, caps=None),
                    dict(AGENTS, kill_switch="false"), dict(AGENTS, kill_switch=0)):
            e = self.err(self.hub(FakeOpener((200, raw))).agents)
            self.assertEqual((e.status, e.code), (502, "relay_bad_response"), raw)


class KillSwitch(Base):
    def test_on_is_tier_h_and_forwards_only_on_and_mutation(self):
        op = FakeOpener((200, {"kill_switch": True, "token": TOKEN}))
        d = self.signed_kill_switch(on=True)                      # every-time key: the fingerprint
        status, result = self.hub(op).set_kill_switch(TH, d)
        self.assertEqual((status, result), (200, {"kill_switch": True}))
        call = op.calls[0]
        self.assertEqual((call["method"], call["url"]),
                         ("POST", "http://127.0.0.1:17871/api/bots/kill-switch"))
        self.assertEqual(call["body"], {"on": True, "mutation_id": d["mutation_id"]})
        args, kwargs = self.verifies[0]
        h = hashlib.sha256(b'{"on":true}').hexdigest()
        self.assertEqual(args[1], f"desk-kill-switch|{d['mutation_id']}|{d['ts']}|{h}")
        self.assertEqual(kwargs.get("tier"), "H")                 # fingerprint, on and off
        self.assertNotIn(TOKEN, json.dumps(result))

    def test_unsigned_and_window_key_refused_at_tier_h(self):
        op = FakeOpener((200, {"kill_switch": True}))
        hub = self.hub(op)
        e = self.err(hub.set_kill_switch, TH, self.signed_kill_switch(on=True, sig=False))
        self.assertEqual((e.status, e.code, e.fields.get("tier")), (403, "fingerprint", "H"))
        m = Key()                                                 # the 5-minute window key is not enough
        ts = int(time.time())
        self.claude.register_key(TH, m.spki, "m", {"ts": ts, "sig": self.key.sign(f"keyreg|m|{m.spki}|{ts}")})
        e = self.err(hub.set_kill_switch, TH, self.signed_kill_switch(on=False, key=m))
        self.assertEqual((e.status, e.code, e.fields.get("tier")), (403, "fingerprint", "H"))
        self.assertEqual(op.calls, [])                            # refused at the Pi, daemon never called
        self.assertTrue(all(k.get("tier") == "H" for _, k in self.verifies))

    def test_validation_table_and_unknown_field(self):
        for d in (dict(self.signed_kill_switch(), extra=True),
                  self.signed_kill_switch(on="true"), self.signed_kill_switch(on=1),
                  {k: v for k, v in self.signed_kill_switch().items() if k != "on"},
                  dict(self.signed_kill_switch(), mutation_id="short"), "not-a-dict"):
            op = FakeOpener((200, {"kill_switch": True}))
            e = self.err(self.hub(op).set_kill_switch, TH, d)
            self.assertEqual((e.status, e.code), (400, "bad_args"), d)
            self.assertEqual(op.calls, [], d)

    def test_replay_dedupe_echo_validated_and_signature_released(self):
        op = FakeOpener((200, {"kill_switch": False}),            # wrong echo: 502, sig released
                        (200, {"kill_switch": True}))
        hub = self.hub(op)
        d = self.signed_kill_switch(on=True)
        self.assertEqual(self.err(hub.set_kill_switch, TH, d).status, 502)
        self.assertEqual(hub.set_kill_switch(TH, d)[1], {"kill_switch": True})   # retry, same sig
        again = hub.set_kill_switch(TH, d)                        # lost response: same body replays
        self.assertEqual((again[0], again[1].get("deduped")), (200, True))
        self.assertEqual(len(op.calls), 2)
        other = self.signed_kill_switch(on=False, mid=d["mutation_id"])
        e = self.err(hub.set_kill_switch, TH, other)
        self.assertEqual((e.status, e.code), (409, "mutation_id_reused"))



OFFLOAD = {"profile": "essential", "offload_mode": "laptop", "decided_host": "laptop",
           "decided_reason": "essential profile: cloud chats on laptop " + TOKEN,
           "hosts": [
               {"name": "pc", "online": True, "ram_total_mb": 32768, "ram_free_mb": 6348,
                "ram_known": True, "chats_total": 15, "chats_working": 3, "chats_known": True,
                "ai_mode": True, "error": "", "mac": "drop me", "token": TOKEN},
               {"name": "laptop", "online": True, "ram_free_mb": 9318, "ram_known": True,
                "chats_total": 25, "chats_working": 5, "chats_known": True, "url": "drop me"},
               {"name": "", "online": True}, "junk",
               {"name": "bad", "online": "yes", "ram_free_mb": -1, "chats_total": "3"}],
           "ram_freed_mb": 1843, "ram_freed_known": True,
           "services": [
               {"name": "mc-desk daemon", "tier": "essential", "reason": "control plane",
                "in_gaming": "keep", "in_essential": "keep", "secret": "drop me"},
               {"name": "app bots (gemini/perplexity)", "tier": "pausable", "reason": "browser bots",
                "in_gaming": "pause", "in_essential": "pause"}, "junk"],
           "plan_to_seamless": [
               {"order": 1, "action": "resume_services", "target": "pc",
                "detail": "resume paused catalog services", "status": "planned"}],
           "running_where": {"app bots (gemini/perplexity)": "laptop", "bad": TOKEN},
           "token": TOKEN, "extra": "drop me"}


def execution(profile="gaming", execute=False, **k):
    ex = {"profile": profile, "from_profile": "seamless",
          "phase": "done" if execute else "dry_run", "dry_run": not execute,
          "executed": execute, "reason": "from phone",
          "moved_chats": [{"id": "c-1", "new_id": "c-9", "agent": "claude", "secret": "drop"}] if execute else [],
          "queued_local_chats": ["c-2"] if execute else [],
          "paused_services": ["app bots (gemini/perplexity)"] if execute else [],
          "skipped": ["working claude chat busy finishes on PC, then moves"],
          "notes": ["routine extras: none defined — nothing to pause"],
          "top_ram": [{"name": "Android Studio (java)", "ram_mb": 1073, "count": 1, "secret": "drop"}],
          "est_ram_freed_mb": 1115, "hibernated_chats": ["x-1"],
          "stopped_local_model": "qwen36" if execute else "",
          "ram_free_before_mb": 6348, "ram_free_after_mb": 8192 if execute else 6348,
          "ram_known": True, "ram_freed_mb": 1844 if execute else 0,
          "steps": [{"action": "move_cloud_chats", "status": "done" if execute else "dry_run",
                     "detail": "moved 1 claude chats to laptop " + TOKEN}],
          "error": "", "token": TOKEN}
    ex.update(k)
    return {"execution": ex}


class Offload(Base):
    def test_visibility_sanitised_junk_dropped(self):
        op = FakeOpener((200, OFFLOAD))
        out = self.hub(op).offload()
        call = op.calls[0]
        self.assertEqual((call["method"], call["url"], call["body"]),
                         ("POST", "http://127.0.0.1:17871/api/tools/hub_offload_visibility", {}))
        self.assertEqual((out["profile"], out["offload_mode"], out["decided_host"]),
                         ("essential", "laptop", "laptop"))
        self.assertEqual([h["name"] for h in out["hosts"]], ["pc", "laptop", "bad"])
        pc = out["hosts"][0]
        self.assertEqual((pc["online"], pc["ram_total_mb"], pc["ram_free_mb"], pc["chats_working"],
                          pc["chats_total"], pc["ai_mode"]), (True, 32768, 6348, 3, 15, True))
        self.assertNotIn("mac", pc)
        bad = out["hosts"][2]                                     # malformed reads as offline/0
        self.assertEqual((bad["online"], bad["ram_free_mb"], bad["chats_total"]), (False, 0, 0))
        self.assertEqual((out["ram_freed_mb"], out["ram_freed_known"]), (1843, True))
        self.assertEqual([s["name"] for s in out["services"]],
                         ["mc-desk daemon", "app bots (gemini/perplexity)"])
        self.assertEqual(out["plan_to_seamless"][0]["action"], "resume_services")
        self.assertEqual(out["running_where"]["app bots (gemini/perplexity)"], "laptop")
        self.assertNotIn(TOKEN, json.dumps(out))

    def test_visibility_structural_junk_is_502(self):
        for raw in (dict(OFFLOAD, profile="turbo"), dict(OFFLOAD, hosts={}),
                    dict(OFFLOAD, services="x"), {}, {"profile": "seamless"}):
            e = self.err(self.hub(FakeOpener((200, raw))).offload)
            self.assertEqual((e.status, e.code), (502, "relay_bad_response"), raw)

    def test_dry_run_is_default_and_tier_0(self):
        op = FakeOpener((200, execution()))
        d = self.signed_offload()                                 # no execute field at all
        status, result = self.hub(op).apply_offload(TH, d)
        self.assertEqual(status, 200)
        ex = result["execution"]
        self.assertEqual((ex["profile"], ex["phase"], ex["dry_run"], ex["executed"]),
                         ("gaming", "dry_run", True, False))
        self.assertEqual(ex["steps"][0]["status"], "dry_run")
        self.assertEqual(ex["notes"], ["routine extras: none defined — nothing to pause"])
        self.assertEqual(ex["top_ram"], [{"name": "Android Studio (java)", "ram_mb": 1073, "count": 1}])
        self.assertEqual((ex["est_ram_freed_mb"], ex["hibernated_chats"]), (1115, ["x-1"]))
        call = op.calls[0]
        self.assertEqual(call["url"], "http://127.0.0.1:17871/api/tools/hub_offload_mode_apply")
        self.assertEqual(call["body"], {"profile": "gaming", "reason": "from phone",
                                        "execute": False, "mutation_id": d["mutation_id"]})
        args, kwargs = self.verifies[0]
        h = hashlib.sha256(b'{"execute":false,"profile":"gaming","reason":"from phone"}').hexdigest()
        self.assertEqual(args[1], f"desk-offload-apply|{d['mutation_id']}|{d['ts']}|{h}")
        self.assertEqual(kwargs.get("tier"), "0")                 # everyday: no fingerprint
        self.assertNotIn(TOKEN, json.dumps(result))

    def test_execute_explicit_forwards_and_reports_ram_freed(self):
        op = FakeOpener((200, execution(execute=True)))
        d = self.signed_offload(execute=True, sig=False)          # tier 0: sig "" is fine
        status, result = self.hub(op).apply_offload(TH, d)
        ex = result["execution"]
        self.assertEqual((status, ex["phase"], ex["dry_run"], ex["executed"], ex["ram_freed_mb"],
                          ex["stopped_local_model"]), (200, "done", False, True, 1844, "qwen36"))
        self.assertEqual(ex["moved_chats"], [{"id": "c-1", "new_id": "c-9", "agent": "claude"}])
        self.assertIs(op.calls[0]["body"]["execute"], True)
        self.assertEqual(op.calls[0]["timeout"], 120)             # handoff/stop can take a while
        self.assertNotIn(TOKEN, json.dumps(result))

    def test_failed_execution_is_200_with_phase_and_error(self):
        raw = execution(execute=True, phase="failed_rolled_back",
                        error="move_cloud_chats: laptop offline")
        raw["error"] = "move_cloud_chats: laptop offline " + TOKEN
        status, result = self.hub(FakeOpener((200, raw))).apply_offload(
            TH, self.signed_offload(execute=True, sig=False))
        self.assertEqual((status, result["execution"]["phase"]), (200, "failed_rolled_back"))
        self.assertIn("laptop offline", result["error"])
        self.assertNotIn(TOKEN, json.dumps(result))

    def test_validation_table_never_calls_daemon(self):
        for d in (dict(self.signed_offload(sig=False), extra=True),
                  self.signed_offload(profile="turbo", sig=False),
                  self.signed_offload(execute="true", sig=False),
                  self.signed_offload(execute=1, sig=False),
                  self.signed_offload(reason="x" * 201, sig=False),
                  self.signed_offload(reason="a\nb", sig=False),
                  {k: v for k, v in self.signed_offload(sig=False).items() if k != "profile"},
                  dict(self.signed_offload(sig=False), mutation_id="short"),
                  "not-a-dict"):
            op = FakeOpener((200, execution()))
            e = self.err(self.hub(op).apply_offload, TH, d)
            self.assertEqual((e.status, e.code), (400, "bad_args"), d)
            self.assertEqual(op.calls, [], d)

    def test_echo_validated_signature_released_and_replay(self):
        for raw in (execution(profile="essential"),               # wrong profile echo
                    execution(execute=True),                      # dry_run echo flipped
                    execution(phase="exploded"), {}):
            op = FakeOpener((200, raw), (200, execution()))
            hub = self.hub(op)
            d = self.signed_offload()
            self.assertEqual(self.err(hub.apply_offload, TH, d).status, 502, raw)
            self.assertEqual(hub.apply_offload(TH, d)[1]["execution"]["phase"], "dry_run", raw)
        op = FakeOpener((200, execution(execute=True)))
        hub = self.hub(op)
        d = self.signed_offload(execute=True, sig=False)
        hub.apply_offload(TH, d)
        again = hub.apply_offload(TH, d)                          # lost response: replays, no re-execute
        self.assertEqual((again[0], again[1].get("deduped")), (200, True))
        self.assertEqual(len(op.calls), 1)
        other = self.signed_offload(profile="essential", execute=True, mid=d["mutation_id"], sig=False)
        e = self.err(hub.apply_offload, TH, other)
        self.assertEqual((e.status, e.code), (409, "mutation_id_reused"))
        self.assertEqual(len(op.calls), 1)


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
        self.assertEqual(kwargs.get("tier"), "0")
        self.assertNotIn(TOKEN, json.dumps(result))
        self.assertNotIn(TOKEN, json.dumps(self.logs))

    def test_no_fingerprint_needed_but_sent_sig_must_be_valid(self):
        op = FakeOpener((200, LOCAL_ENGINES), (202, LOAD_OK))
        hub = self.hub(op)
        d = self.signed_load()
        d["sig"] = ""                                            # tier 0: no signature needed
        self.assertEqual(hub.load_local(TH, d)[0], 202)
        d = self.signed_load()
        d["model"] = "qwen"                                             # tampered after signing
        e = self.err(hub.load_local, TH, d)
        self.assertEqual((e.status, e.code, e.fields.get("tier")), (403, "fingerprint", "0"))
        self.assertEqual(len(op.calls), 2)                       # tampered body never forwarded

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
        # a web-cancelled load polls as cancelled, never a 502 (daemon state since 4b828c9)
        out = self.hub(FakeOpener((200, {"state": "cancelled", "model": "qwen36", "loaded_id": "qwen"}))).load_status()
        self.assertEqual(out, {"state": "cancelled", "model": "qwen36", "loaded_id": "qwen"})

    def test_cancel_load_forwards_delete_and_dedupes(self):
        op = FakeOpener((200, {"ok": True, "state": "cancelled", "model": "qwen36",
                               "loaded_id": "qwen", "token": TOKEN}))
        hub = self.hub(op)
        d = self.signed_cancel_load()
        status, result = hub.cancel_load(TH, d)
        self.assertEqual((status, result), (200, {"state": "cancelled", "model": "qwen36", "loaded_id": "qwen"}))
        self.assertEqual([(c["method"], c["url"]) for c in op.calls],
                         [("DELETE", "http://127.0.0.1:17871/api/local/load")])
        args, kwargs = self.verifies[0]
        h = hashlib.sha256(b'{"cancel":true}').hexdigest()
        self.assertEqual(args[1], f"desk-local-load-cancel|{d['mutation_id']}|{d['ts']}|{h}")
        self.assertEqual(kwargs.get("tier"), "0")
        again = hub.cancel_load(TH, d)                                   # lost response: same body replays
        self.assertEqual((again[0], again[1].get("deduped")), (200, True))
        self.assertEqual(len(op.calls), 1)
        self.assertNotIn(TOKEN, json.dumps(result))

    def test_cancel_load_idle_noop_and_bad_shape(self):
        op = FakeOpener((200, {"state": "idle", "model": "", "loaded_id": ""}))
        self.assertEqual(self.hub(op).cancel_load(TH, self.signed_cancel_load(sig=False))[1]["state"], "idle")
        for d in (dict(self.signed_cancel_load(), model="qwen36"), dict(self.signed_cancel_load(), mutation_id="short"),
                  dict(self.signed_cancel_load(), ts="now"), "not-a-dict"):
            op = FakeOpener((200, LOAD_OK))
            e = self.err(self.hub(op).cancel_load, TH, d)
            self.assertEqual((e.status, e.code), (400, "bad_args"), d)
            self.assertEqual(op.calls, [], d)

    def test_cancel_mutation_id_never_replays_across_load(self):
        op = FakeOpener((200, LOCAL_ENGINES), (202, LOAD_OK))
        hub = self.hub(op)
        d = self.signed_load()
        self.assertEqual(hub.load_local(TH, d)[0], 202)
        e = self.err(hub.cancel_load, TH, self.signed_cancel_load(mid=d["mutation_id"]))
        self.assertEqual((e.status, e.code), (409, "mutation_id_reused"))
        self.assertEqual(len(op.calls), 2)                               # cancel never forwarded

    def test_cancel_offline_releases_signature_for_retry(self):
        op = FakeOpener((0, urllib.error.URLError("refused")),
                        (200, {"state": "cancelled", "model": "qwen36", "loaded_id": ""}))
        hub = self.hub(op)
        d = self.signed_cancel_load()
        self.assertEqual(self.err(hub.cancel_load, TH, d).status, 503)
        self.assertEqual(hub.cancel_load(TH, d)[1]["state"], "cancelled")


class QueueCommands(Base):
    def test_commands_sanitised_and_engine_validated(self):
        op = FakeOpener((200, COMMANDS))
        out = self.hub(op).commands("local")
        self.assertEqual(out, {"commands": [
            {"name": "think", "args": "off|on|auto|deep", "description": "thinking ***", "engines": ["local"]},
            {"name": "help", "args": "", "description": "list commands", "engines": ["claude", "local"]}]})
        call = op.calls[0]
        self.assertEqual((call["method"], call["url"]),
                         ("GET", "http://127.0.0.1:17871/api/commands?engine=local"))
        self.assertEqual(call["headers"]["authorization"], "Bearer " + TOKEN)
        self.assertNotIn(TOKEN, json.dumps(out))
        op = FakeOpener((200, {"commands": []}))
        self.assertEqual(self.hub(op).commands(), {"commands": []})     # engine optional
        self.assertEqual(op.calls[0]["url"], "http://127.0.0.1:17871/api/commands")
        for bad in ("chatgpt", "local?x=1", 5, ["local"]):
            op = FakeOpener((200, COMMANDS))
            e = self.err(self.hub(op).commands, bad)
            self.assertEqual((e.status, e.code), (400, "bad_args"), bad)
            self.assertEqual(op.calls, [], bad)

    def test_commands_malformed_daemon_shapes_do_not_crash_or_leak(self):
        for raw in ({}, {"commands": {"x": 1}}, {"commands": None}):
            self.assertEqual(self.hub(FakeOpener((200, raw))).commands("claude"), {"commands": []})
        raw = {"commands": [{"name": "model", "args": 5, "description": ["x"], "engines": "local"},
                            {"name": "x" * 41}, {"name": 5}]}
        out = self.hub(FakeOpener((200, raw))).commands()
        self.assertEqual(out, {"commands": [{"name": "model", "args": "", "description": "", "engines": []}]})

    def test_queue_list_sanitised(self):
        op = FakeOpener((200, QUEUE))
        out = self.hub(op).queue_list("c-1")
        self.assertEqual(out, {"id": "c-1", "state": "working", "queue": [
            {"qid": "q-1", "text": "first\nsecond ***", "origin": "phone",
             "created_at": "2026-12-18T18:00:00Z"},
            {"qid": "q-2", "text": "later", "origin": "web", "created_at": "2026-12-18T18:01:00+01:00"}]})
        call = op.calls[0]
        self.assertEqual((call["method"], call["url"]),
                         ("GET", "http://127.0.0.1:17871/api/chats/c-1/queue"))
        self.assertEqual(call["headers"]["authorization"], "Bearer " + TOKEN)
        self.assertNotIn(TOKEN, json.dumps(out))

    def test_queue_list_malformed_rows_dropped_bad_answer_502(self):
        raw = {"id": "c-1", "state": "idle", "queue": [
            {"qid": "q-1", "text": "ok", "origin": "hub", "created_at": "2026-12-18T18:00:00Z"},
            {"qid": "q-1", "text": "duplicate", "origin": "phone", "created_at": "2026-12-18T18:00:00Z"},
            {"qid": "bad id!", "text": "drop"}, {"qid": "..", "text": "drop"},
            {"qid": "q-3", "text": 5}, "junk",
            {"qid": "q-4", "text": "a\x01b\u202ec", "origin": "evil " + TOKEN, "created_at": "yesterday"}]}
        out = self.hub(FakeOpener((200, raw))).queue_list("c-1")
        self.assertEqual([q["qid"] for q in out["queue"]], ["q-1", "q-4"])
        self.assertEqual(out["queue"][1], {"qid": "q-4", "text": "abc", "origin": "", "created_at": ""})
        self.assertNotIn(TOKEN, json.dumps(out))
        for bad in ({"id": "c-2", "queue": []}, {"id": "c-1", "queue": {"x": 1}}, {"queue": []}, {}):
            e = self.err(self.hub(FakeOpener((200, bad))).queue_list, "c-1")
            self.assertEqual((e.status, e.code), (502, "relay_bad_response"), bad)
        for chat_id in ("bad id!", "..", "a/../b", ""):
            op = FakeOpener((200, QUEUE))
            self.assertEqual(self.err(self.hub(op).queue_list, chat_id).status, 400, chat_id)
            self.assertEqual(op.calls, [], chat_id)

    def test_queue_add_queued_forwards_only_text_tier_0(self):
        op = FakeOpener((200, dict(QUEUE, queued=True, qid="q-2")))
        d = self.signed_queue_add()
        status, result = self.hub(op).queue_add(TH, "c-1", d)
        self.assertEqual((status, result["queued"], result["qid"]), (200, True, "q-2"))
        self.assertEqual([q["qid"] for q in result["queue"]], ["q-1", "q-2"])
        call = op.calls[0]
        self.assertEqual((call["method"], call["url"]),
                         ("POST", "http://127.0.0.1:17871/api/chats/c-1/queue"))
        self.assertEqual(call["body"], {"text": "next please"})         # exactly {text}, no mutation_id
        args, kwargs = self.verifies[0]
        h = hashlib.sha256(b'{"chat_id":"c-1","text":"next please"}').hexdigest()
        self.assertEqual(args[1], f"desk-chat-queue-add|{d['mutation_id']}|{d['ts']}|{h}")
        self.assertEqual(kwargs.get("tier"), "0")                       # no fingerprint
        self.assertNotIn("next please", json.dumps(self.logs))          # the text is not logged
        self.assertNotIn(TOKEN, json.dumps(result))

    def test_queue_add_sent_immediately_and_max_text(self):
        op = FakeOpener((200, {"id": "c-1", "state": "working", "queued": False, "queue": []}))
        status, result = self.hub(op).queue_add(TH, "c-1", self.signed_queue_add(text="/stop"))
        self.assertEqual((status, result["queued"], result["queue"]), (200, False, []))
        self.assertNotIn("qid", result)
        op = FakeOpener((200, {"id": "c-1", "state": "working", "queued": True, "qid": "q-9", "queue": []}))
        self.assertEqual(self.hub(op).queue_add(TH, "c-1",
                                                self.signed_queue_add(text="x" * (64 * 1024)))[0], 200)

    def test_queue_add_no_fingerprint_and_validation_table(self):
        op = FakeOpener((200, dict(QUEUE, queued=True, qid="q-2")))
        hub = self.hub(op)
        status, _ = hub.queue_add(TH, "c-1", self.signed_queue_add(sig=False))
        self.assertEqual(status, 200)                            # tier 0: no signature needed
        d = self.signed_queue_add()
        d["text"] = "tampered after signing"                     # a sent sig must still be valid
        e = self.err(hub.queue_add, TH, "c-1", d)
        self.assertEqual((e.status, e.code, e.fields.get("tier")), (403, "fingerprint", "0"))
        d = self.signed_queue_add(chat_id="c-2")                        # signed for another chat
        self.assertEqual(self.err(hub.queue_add, TH, "c-1", d).code, "fingerprint")
        self.assertEqual(len(op.calls), 1)                       # tampered bodies never forwarded
        cases = [("c-1", dict(self.signed_queue_add(), extra=True)),
                 ("c-1", self.signed_queue_add(text="")), ("c-1", self.signed_queue_add(text="   ")),
                 ("c-1", self.signed_queue_add(text="x" * (64 * 1024 + 1))),
                 ("c-1", self.signed_queue_add(text="a\x00b")),
                 ("c-1", dict(self.signed_queue_add(), text=None)),
                 ("c-1", dict(self.signed_queue_add(), mutation_id="short")),
                 ("c-1", dict(self.signed_queue_add(), ts="now")),
                 ("bad id!", self.signed_queue_add()), ("..", self.signed_queue_add()),
                 ("c-1", "not-a-dict")]
        for chat_id, d in cases:
            op = FakeOpener((200, dict(QUEUE, queued=True, qid="q-2")))
            e = self.err(self.hub(op).queue_add, TH, chat_id, d)
            self.assertEqual((e.status, e.code), (400, "bad_args"), (chat_id, str(d)[:80]))
            self.assertEqual(op.calls, [], (chat_id, str(d)[:80]))

    def test_queue_add_replay_dedupe_and_mutation_reuse(self):
        op = FakeOpener((200, dict(QUEUE, queued=True, qid="q-2")))
        hub = self.hub(op)
        d = self.signed_queue_add()
        self.assertEqual(hub.queue_add(TH, "c-1", d)[1]["qid"], "q-2")
        again = hub.queue_add(TH, "c-1", d)                             # lost response: same body replays
        self.assertEqual((again[0], again[1].get("deduped")), (200, True))
        self.assertEqual(len(op.calls), 1)                              # not queued twice, sig not rechecked
        other = self.signed_queue_add(text="different", mid=d["mutation_id"])
        e = self.err(hub.queue_add, TH, "c-1", other)
        self.assertEqual((e.status, e.code), (409, "mutation_id_reused"))
        # the same mutation_id cannot cross over to an action either (one shared cache)
        act = self.signed_queue_action(action="remove", mid=d["mutation_id"], sig=False)
        self.assertEqual(self.err(hub.queue_action, TH, "c-1", "q-1", act).status, 409)
        self.assertEqual(len(op.calls), 1)

    def test_queue_add_malformed_daemon_answer_502_and_signature_released(self):
        for echo in ({"id": "c-2", "queued": True, "qid": "q-2", "queue": []},
                     {"id": "c-1", "queued": "yes", "qid": "q-2", "queue": []},
                     {"id": "c-1", "queued": True, "queue": []},        # queued without a qid
                     {"id": "c-1", "queued": True, "qid": "bad id!", "queue": []},
                     {"id": "c-1", "queued": True, "qid": "q-2", "queue": "nope"}, {}):
            op = FakeOpener((200, echo), (200, dict(QUEUE, queued=True, qid="q-2")))
            hub = self.hub(op)
            d = self.signed_queue_add()
            self.assertEqual(self.err(hub.queue_add, TH, "c-1", d).status, 502, echo)
            self.assertEqual(hub.queue_add(TH, "c-1", d)[1]["qid"], "q-2", echo)   # retry, same sig
        op = FakeOpener((409, {"error": "queue_full", "detail": "nope " + TOKEN}))
        hub = self.hub(op)
        d = self.signed_queue_add()
        e = self.err(hub.queue_add, TH, "c-1", d)
        self.assertEqual((e.status, e.code), (409, "queue_full"))
        self.assertNotIn(TOKEN, e.detail)
        self.assertEqual(self.err(hub.queue_add, TH, "c-1", d).status, 403)   # daemon decided: re-sign

    def test_queue_action_edit_and_send_now_tier_0(self):
        # edit reply, then send_now reply (no queue read-back any more: slash text is everyday).
        op = FakeOpener((200, QUEUE),
                        (200, {"id": "c-1", "state": "working", "queue": []}))
        hub = self.hub(op)
        d = self.signed_queue_action(action="edit", text="edited\ntext")
        status, result = hub.queue_action(TH, "c-1", "q-1", d)
        self.assertEqual((status, [q["qid"] for q in result["queue"]]), (200, ["q-1", "q-2"]))
        call = op.calls[0]
        self.assertEqual((call["method"], call["url"]),
                         ("POST", "http://127.0.0.1:17871/api/chats/c-1/queue/q-1"))
        self.assertEqual(call["body"], {"action": "edit", "text": "edited\ntext"})
        args, kwargs = self.verifies[0]
        h = hashlib.sha256(json.dumps({"action": "edit", "chat_id": "c-1", "qid": "q-1",
                                       "text": "edited\ntext"}, sort_keys=True,
                                      separators=(",", ":")).encode()).hexdigest()
        self.assertEqual(args[1], f"desk-chat-queue|{d['mutation_id']}|{d['ts']}|{h}")
        self.assertEqual(kwargs.get("tier"), "0")
        self.assertNotIn("edited", json.dumps(self.logs))
        # send_now needs no fingerprint and forwards directly (no read-back).
        status, result = hub.queue_action(TH, "c-1", "q-1",
                                          self.signed_queue_action(action="send_now", sig=False))
        self.assertEqual((status, result["queue"]), (200, []))
        self.assertEqual((op.calls[1]["method"], op.calls[1]["body"]),
                         ("POST", {"action": "send_now"}))

    def test_queue_action_move_and_remove_need_no_fingerprint(self):
        op = FakeOpener((200, QUEUE), (200, QUEUE))
        hub = self.hub(op)
        status, _ = hub.queue_action(TH, "c-1", "q-2",
                                     self.signed_queue_action(qid="q-2", action="move", to=0, sig=False))
        self.assertEqual(status, 200)
        self.assertEqual(op.calls[0]["url"], "http://127.0.0.1:17871/api/chats/c-1/queue/q-2")
        self.assertEqual(op.calls[0]["body"], {"action": "move", "to": 0})
        self.assertEqual(self.verifies[0][1].get("tier"), "0")
        status, _ = hub.queue_action(TH, "c-1", "q-1",
                                     self.signed_queue_action(action="remove", sig=False))
        self.assertEqual(status, 200)
        self.assertEqual(op.calls[1]["body"], {"action": "remove"})
        # A signature sent anyway must still be valid (tier 0 rule): a bogus one is refused.
        d = dict(self.signed_queue_action(action="remove", sig=False), sig="AAAA")
        self.assertEqual(self.err(self.hub(FakeOpener()).queue_action, TH, "c-1", "q-1", d).status, 403)

    def test_queue_remove_after_the_message_went_is_refused(self):
        # mc-desk pops a queued message before it hands it over, so a late Remove finds nothing and says so.
        gone = 'queued message "q-1" not found (already sent or removed)'
        op = FakeOpener((400, {"error": "tool_error", "detail": gone}))
        e = self.err(self.hub(op).queue_action, TH, "c-1", "q-1",
                     self.signed_queue_action(action="remove", sig=False))
        self.assertEqual((e.status, e.code, e.detail), (400, "tool_error", gone))
        self.assertEqual([(c["url"].rsplit("/api/", 1)[1], c["body"]) for c in op.calls],
                         [("chats/c-1/queue/q-1", {"action": "remove"})])     # one call, nothing that stops the turn

    def test_queue_action_validation_table(self):
        cases = [("c-1", "q-1", self.signed_queue_action(action="delete")),
                 ("c-1", "q-1", dict(self.signed_queue_action(), extra=True)),
                 ("c-1", "q-1", self.signed_queue_action(action="edit")),            # edit without text
                 ("c-1", "q-1", self.signed_queue_action(action="edit", text="")),
                 ("c-1", "q-1", self.signed_queue_action(action="edit", text="x" * (64 * 1024 + 1))),
                 ("c-1", "q-1", self.signed_queue_action(action="edit", text="ok", to=0)),
                 ("c-1", "q-1", self.signed_queue_action(action="move")),            # move without to
                 ("c-1", "q-1", self.signed_queue_action(action="move", to=-1)),
                 ("c-1", "q-1", self.signed_queue_action(action="move", to=20)),
                 ("c-1", "q-1", self.signed_queue_action(action="move", to=True)),
                 ("c-1", "q-1", self.signed_queue_action(action="move", to="0")),
                 ("c-1", "q-1", self.signed_queue_action(action="move", to=0, text="no")),
                 ("c-1", "q-1", self.signed_queue_action(action="remove", text="no")),
                 ("c-1", "q-1", self.signed_queue_action(action="send_now", to=0)),
                 ("c-1", "q-1", dict(self.signed_queue_action(), mutation_id="short")),
                 ("c-1", "bad id!", self.signed_queue_action()),
                 ("c-1", "..", self.signed_queue_action()),
                 ("bad id!", "q-1", self.signed_queue_action()),
                 ("c-1", "q-1", "not-a-dict")]
        for chat_id, qid, d in cases:
            op = FakeOpener((200, QUEUE))
            e = self.err(self.hub(op).queue_action, TH, chat_id, qid, d)
            self.assertEqual((e.status, e.code), (400, "bad_args"), (chat_id, qid, str(d)[:80]))
            self.assertEqual(op.calls, [], (chat_id, qid, str(d)[:80]))
        # signed for another qid / tampered action: fingerprint, daemon not called
        op = FakeOpener((200, QUEUE))
        hub = self.hub(op)
        d = self.signed_queue_action(qid="q-2", action="send_now")
        self.assertEqual(self.err(hub.queue_action, TH, "c-1", "q-1", d).code, "fingerprint")
        d = self.signed_queue_action(action="edit", text="ok")
        d["text"] = "tampered"
        self.assertEqual(self.err(hub.queue_action, TH, "c-1", "q-1", d).code, "fingerprint")
        self.assertEqual(op.calls, [])

    def test_queue_action_replay_and_malformed_daemon_answer(self):
        op = FakeOpener((200, QUEUE))
        hub = self.hub(op)
        d = self.signed_queue_action(action="edit", text="edited")
        self.assertEqual(hub.queue_action(TH, "c-1", "q-1", d)[0], 200)
        again = hub.queue_action(TH, "c-1", "q-1", d)                  # lost response: replays
        self.assertEqual((again[0], again[1].get("deduped")), (200, True))
        self.assertEqual(len(op.calls), 1)
        for echo in ({"id": "c-2", "queue": []}, {"id": "c-1", "queue": None}, {}):
            op = FakeOpener((200, echo), (200, QUEUE))
            hub = self.hub(op)
            d = self.signed_queue_action(action="edit", text="edited")
            self.assertEqual(self.err(hub.queue_action, TH, "c-1", "q-1", d).status, 502, echo)
            self.assertEqual(hub.queue_action(TH, "c-1", "q-1", d)[0], 200, echo)   # retry, same sig


    def test_queue_slash_commands_allowed_add_edit_send_now(self):
        # Filip 2026-12-18: slash commands in message text are everyday - /auto on, /model and
        # /clear queue, edit and send_now like any text (the 6i tier_h_command refusal is gone).
        for text in ("/auto on", "/AUTO YES", "  /auto true do it", "/model qwen36", "/clear",
                     "/auto off", "/stop", "/think deep", "please /auto on"):
            op = FakeOpener((200, dict(QUEUE, queued=True, qid="q-2")))
            status, _ = self.hub(op).queue_add(TH, "c-1", self.signed_queue_add(text=text, sig=False))
            self.assertEqual(status, 200, text)
            self.assertEqual(op.calls[0]["body"], {"text": text}, text)
            op = FakeOpener((200, QUEUE))
            status, _ = self.hub(op).queue_action(
                TH, "c-1", "q-1", self.signed_queue_action(action="edit", text=text, sig=False))
            self.assertEqual(status, 200, text)
        # send_now of a web-queued /auto on forwards directly, no read-back.
        op = FakeOpener((200, {"id": "c-1", "state": "working", "queue": []}))
        status, _ = self.hub(op).queue_action(
            TH, "c-1", "q-1", self.signed_queue_action(action="send_now", sig=False))
        self.assertEqual(status, 200)
        self.assertEqual([c["method"] for c in op.calls], ["POST"])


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
    def test_everyday_is_0(self):
        self.assertEqual(tiers.new_chat_tier(), "0")
        self.assertEqual(tiers.local_load_tier(), "0")

    def test_important_is_h(self):
        self.assertEqual(tiers.gate_config_tier(), "H")
        self.assertEqual(tiers.key_registration_tier(), "H")

    def test_chat_queue_tiers(self):
        for action in ("add", "edit", "send_now", "move", "remove"):
            self.assertEqual(tiers.chat_queue_tier(action), "0", action)
        for bad in ("delete", "", None, 1):
            self.assertEqual(tiers.chat_queue_tier(bad), "H", bad)         # malformed never slips in lower

    def test_chat_auto_arm_and_disarm_are_0(self):
        self.assertEqual(tiers.chat_auto_tier(True), "0")                # arming: no fingerprint
        self.assertEqual(tiers.chat_auto_tier(False), "0")               # disarming never waits
        for bad in ("true", 1, None, 0):
            self.assertEqual(tiers.chat_auto_tier(bad), "H", bad)        # malformed never slips in at tier 0

    def test_chat_org_is_0_and_kill_switch_is_h(self):
        self.assertEqual(tiers.chat_org_tier(), "0")                     # pin/archive/rename: everyday
        self.assertEqual(tiers.kill_switch_tier(True), "H")              # pauses every bot: fingerprint
        self.assertEqual(tiers.kill_switch_tier(False), "H")             # resuming them too
        for bad in ("true", 1, None, 0):
            self.assertEqual(tiers.kill_switch_tier(bad), "H", bad)      # malformed stays H fail-closed

    def test_offload_profile_is_0_unlike_kill_switch(self):
        for profile in ("seamless", "essential", "gaming"):
            self.assertEqual(tiers.offload_tier(profile, False), "0", profile)   # dry-run preview
            self.assertEqual(tiers.offload_tier(profile, True), "0", profile)    # execute: everyday,
            # reversible + app confirm; the kill switch (every bot at once) stays H above
        for profile, execute in (("turbo", True), ("gaming", "true"), ("gaming", 1), (None, False)):
            self.assertEqual(tiers.offload_tier(profile, execute), "H", (profile, execute))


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
            (200, {"id": "c-1", "auto": True}),
            (200, {"id": "c-1", "auto": False}))
        self.assertEqual(self.c.get("/api/desk/chats").status_code, 401)
        self.assertEqual(self.c.post("/api/desk/chats/c-1/auto", json={}).status_code, 401)
        r = self.c.get("/api/desk/chats", headers=self.h)
        self.assertEqual((r.status_code, r.json()["chats"][0]["auto"]), (200, True))
        # A wrong signature is refused at the Pi; the daemon toggle is not called for it.
        calls = len(self.state.desk.opener.calls)
        r = self.c.post("/api/desk/chats/c-1/auto", headers=self.h, json=dict(self.signed_auto(auto=True), auto=False))
        self.assertEqual((r.status_code, r.json()["error"], r.json()["tier"]), (403, "fingerprint", "0"))
        self.assertEqual(len(self.state.desk.opener.calls), calls)
        # ON needs no fingerprint (Filip 2026-12-18), with one it works too.
        r = self.c.post("/api/desk/chats/c-1/auto", headers=self.h, json=self.signed_auto(auto=True, sig=False))
        self.assertEqual((r.status_code, r.json()), (200, {"id": "c-1", "auto": True}))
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

    def test_org_and_agents_routes_auth_and_not_configured(self):
        self.state.desk.opener = FakeOpener(
            (200, {"id": "c-1", "pinned": True, "archived": False, "title": ""}),
            (200, AGENTS), (200, {"kill_switch": True}))
        self.assertEqual(self.c.post("/api/desk/chats/c-1/org", json={}).status_code, 401)
        self.assertEqual(self.c.get("/api/desk/agents").status_code, 401)
        self.assertEqual(self.c.post("/api/desk/agents/kill-switch", json={}).status_code, 401)
        r = self.c.post("/api/desk/chats/c-1/org", headers=self.h,
                        json=self.signed_org(pinned=True, sig=False))    # tier 0: no fingerprint
        self.assertEqual((r.status_code, r.json()["pinned"]), (200, True))
        r = self.c.get("/api/desk/agents", headers=self.h)
        self.assertEqual((r.status_code, r.json()["queue"][0]["reason"]), (200, "per_agent_cap"))
        # The kill switch without a fingerprint is refused at the Pi; the daemon is not called.
        r = self.c.post("/api/desk/agents/kill-switch", headers=self.h,
                        json=self.signed_kill_switch(on=True, sig=False))
        self.assertEqual((r.status_code, r.json()["error"], r.json()["tier"]), (403, "fingerprint", "H"))
        r = self.c.post("/api/desk/agents/kill-switch", headers=self.h, json=self.signed_kill_switch(on=True))
        self.assertEqual((r.status_code, r.json()), (200, {"kill_switch": True}))
        self.assertNotIn(TOKEN, r.text)
        off = mcpi.AppState(dict(mcpi.DEFAULTS, PC_TOKEN="pc-test"))
        t2 = off.add_token("x")
        h2 = {"Authorization": "Bearer " + t2}
        client = TestClient(mcpi.make_app(off))
        for r in (client.post("/api/desk/chats/c-1/org", headers=h2, json={}),
                  client.get("/api/desk/agents", headers=h2),
                  client.post("/api/desk/agents/kill-switch", headers=h2, json={})):
            self.assertEqual((r.status_code, r.json()["error"]), (404, "not_configured"))

    def test_offload_routes_auth_and_not_configured(self):
        self.state.desk.opener = FakeOpener((200, OFFLOAD), (200, execution()))
        self.assertEqual(self.c.get("/api/desk/offload").status_code, 401)
        self.assertEqual(self.c.post("/api/desk/offload/apply", json={}).status_code, 401)
        r = self.c.get("/api/desk/offload", headers=self.h)
        self.assertEqual((r.status_code, r.json()["profile"], r.json()["hosts"][0]["name"]),
                         (200, "essential", "pc"))
        # Dry-run apply needs no fingerprint (tier 0); the app confirms after the preview.
        r = self.c.post("/api/desk/offload/apply", headers=self.h,
                        json=self.signed_offload(sig=False))
        self.assertEqual((r.status_code, r.json()["execution"]["phase"]), (200, "dry_run"))
        self.assertNotIn(TOKEN, r.text)
        off = mcpi.AppState(dict(mcpi.DEFAULTS, PC_TOKEN="pc-test"))
        t2 = off.add_token("x")
        h2 = {"Authorization": "Bearer " + t2}
        client = TestClient(mcpi.make_app(off))
        for r in (client.get("/api/desk/offload", headers=h2),
                  client.post("/api/desk/offload/apply", headers=h2, json={})):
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

    def test_commands_and_queue_routes_auth_and_not_configured(self):
        self.state.desk.opener = FakeOpener(
            (200, COMMANDS), (200, QUEUE),
            (200, dict(QUEUE, queued=True, qid="q-2")), (200, dict(QUEUE, queued=True, qid="q-3")), (200, QUEUE))
        self.assertEqual(self.c.get("/api/desk/commands").status_code, 401)
        self.assertEqual(self.c.get("/api/desk/chats/c-1/queue").status_code, 401)
        self.assertEqual(self.c.post("/api/desk/chats/c-1/queue", json={}).status_code, 401)
        self.assertEqual(self.c.post("/api/desk/chats/c-1/queue/q-1", json={}).status_code, 401)
        r = self.c.get("/api/desk/commands?engine=local", headers=self.h)
        self.assertEqual((r.status_code, r.json()["commands"][0]["name"]), (200, "think"))
        r = self.c.get("/api/desk/chats/c-1/queue", headers=self.h)
        self.assertEqual((r.status_code, r.json()["queue"][0]["qid"]), (200, "q-1"))
        # An add with a wrong signature is refused at the Pi; the daemon queue is not called for it.
        calls = len(self.state.desk.opener.calls)
        r = self.c.post("/api/desk/chats/c-1/queue", headers=self.h,
                        json=dict(self.signed_queue_add(), text="something else"))
        self.assertEqual((r.status_code, r.json()["error"], r.json()["tier"]), (403, "fingerprint", "0"))
        self.assertEqual(len(self.state.desk.opener.calls), calls)
        # An add needs no fingerprint (Filip 2026-12-18), with one it works too.
        r = self.c.post("/api/desk/chats/c-1/queue", headers=self.h, json=self.signed_queue_add(sig=False))
        self.assertEqual((r.status_code, r.json()["queued"], r.json()["qid"]), (200, True, "q-2"))
        r = self.c.post("/api/desk/chats/c-1/queue", headers=self.h, json=self.signed_queue_add())
        self.assertEqual((r.status_code, r.json()["queued"], r.json()["qid"]), (200, True, "q-3"))
        # Remove needs no fingerprint.
        r = self.c.post("/api/desk/chats/c-1/queue/q-1", headers=self.h,
                        json=self.signed_queue_action(action="remove", sig=False))
        self.assertEqual((r.status_code, r.json()["id"]), (200, "c-1"))
        self.assertNotIn(TOKEN, r.text)
        off = mcpi.AppState(dict(mcpi.DEFAULTS, PC_TOKEN="pc-test"))
        t2 = off.add_token("x")
        h2 = {"Authorization": "Bearer " + t2}
        client = TestClient(mcpi.make_app(off))
        for r in (client.get("/api/desk/commands", headers=h2),
                  client.get("/api/desk/chats/c-1/queue", headers=h2),
                  client.post("/api/desk/chats/c-1/queue", headers=h2, json={}),
                  client.post("/api/desk/chats/c-1/queue/q-1", headers=h2, json={})):
            self.assertEqual((r.status_code, r.json()["error"]), (404, "not_configured"))

class Graphify(Base):
    STATUS = {"docs": 4241, "nodes": 11872, "edges": 73194, "terms": 63198, "token": TOKEN,
              "projects": [{"name": "mc-desk", "on": True, "docs": 1095, "secret": "drop"},
                           {"name": "mission-control", "on": True, "docs": 3145},
                           {"name": "", "on": True, "docs": 1}, "junk"]}
    GRAPH = {"center": "file:mc-desk:app.js", "truncated": True, "total_nodes": 812,
             "total_edges": 2400, "took_ms": 18, "token": TOKEN,
             "nodes": [{"id": "file:mc-desk:app.js", "kind": "file", "label": "app.js",
                        "project": "mc-desk", "path": "internal/web/static/app.js", "degree": 148,
                        "secret": "drop"},
                       {"id": "symbol:mc-desk:renderNeeds", "kind": "symbol", "label": "renderNeeds",
                        "project": "mc-desk", "path": "renderNeeds", "degree": 41},
                       {"id": "file:mc-desk:app.js", "kind": "file", "label": "dup", "degree": 1},
                       "junk"],
             "edges": [{"from": "file:mc-desk:app.js", "to": "symbol:mc-desk:renderNeeds",
                        "type": "defines"},
                       {"from": "file:mc-desk:app.js", "to": "file:mc-desk:gone.js", "type": "refs"},
                       {"from": "file:mc-desk:app.js", "to": "symbol:mc-desk:renderNeeds",
                        "type": "bogus"}],
             "hits": [{"project": "mc-desk", "path": "internal/web/static/app.js", "kind": "file",
                       "title": "app.js", "snippet": "needs " + TOKEN, "score": 9.5,
                       "symbols": ["renderNeeds", 42], "secret": "drop"}]}

    def test_status_sanitised(self):
        op = FakeOpener((200, self.STATUS))
        out = self.hub(op).graphify_status()
        self.assertEqual((out["docs"], out["nodes"], out["edges"]), (4241, 11872, 73194))
        self.assertEqual([p["name"] for p in out["projects"]], ["mc-desk", "mission-control"])
        self.assertNotIn(TOKEN, json.dumps(out))
        self.assertEqual(op.calls[0]["url"], "http://127.0.0.1:17871/api/graphify/status")

    def test_graph_caps_forwarded_and_sanitised(self):
        op = FakeOpener((200, self.GRAPH))
        out = self.hub(op).graphify_graph(
            {"project": "mc-desk", "q": "approval", "depth": 99,
             "limit_nodes": 99999, "limit_edges": 99999})
        # Caps clamped before forwarding; exactly the validated fields go to the daemon.
        self.assertEqual(op.calls[0]["body"],
                         {"project": "mc-desk", "q": "approval", "node": "", "depth": 3,
                          "limit_nodes": 300, "limit_edges": 800})
        self.assertEqual(op.calls[0]["url"], "http://127.0.0.1:17871/api/graphify/graph")
        self.assertEqual([n["label"] for n in out["nodes"]], ["app.js", "renderNeeds"])
        self.assertEqual(out["edges"], [{"from": "file:mc-desk:app.js",
                                         "to": "symbol:mc-desk:renderNeeds", "type": "defines"}])
        self.assertEqual(out["hits"][0]["symbols"], ["renderNeeds"])
        self.assertTrue(out["truncated"])
        self.assertNotIn(TOKEN, json.dumps(out))

    def test_graph_bad_body_refused_before_relay(self):
        hub = self.hub(FakeOpener())
        for bad in ({"bogus": 1}, {"depth": "2"}, {"q": "x" * 301}, {"limit_nodes": True}, []):
            self.assertEqual(self.err(hub.graphify_graph, bad).status, 400)



if __name__ == "__main__":
    unittest.main()


class Checkpoints(Base):
    CK = {"id": "c-1", "undo_checkpoint_id": "a" * 40, "checkpoints": [
        {"id": "a" * 40, "label": "turn", "kind": "turn-end",
         "created_at": "2026-12-18T19:00:00Z", "files_changed": 3, "summary": "s", "secret": "drop"},
        {"id": "bad id!", "label": "drop"}]}

    def test_list_sanitised(self):
        hub = self.hub(FakeOpener((200, self.CK)))
        out = hub.checkpoint_list("c-1")
        self.assertEqual(len(out["checkpoints"]), 1)
        self.assertEqual(out["undo_checkpoint_id"], "a" * 40)
        self.assertNotIn("secret", out["checkpoints"][0])

    def test_preview_and_bad_mode(self):
        hub = self.hub(FakeOpener((200, {"id": "c-1", "files": [{"path": "a.txt", "action": "M"}]})))
        out = hub.checkpoint_preview("c-1", "a" * 40, "files")
        self.assertEqual(out["files_changed"], 1)
        with self.assertRaises(NeedsError):
            hub.checkpoint_preview("c-1", "a" * 40, "everything")
        with self.assertRaises(NeedsError):
            hub.checkpoint_preview("c-1", "../etc", "files")

    def test_restore_tier0_forwards_confirm(self):
        opener = FakeOpener((200, {"id": "c-1", "restored": True}))
        hub = self.hub(opener)
        body = {"mode": "both", "mutation_id": secrets.token_hex(8), "ts": int(time.time()), "sig": ""}
        status, out = hub.checkpoint_restore(TH, "c-1", "a" * 40, body)
        self.assertEqual((status, out["restored"]), (200, True))
        self.assertEqual(opener.calls[0]["body"], {"mode": "both", "confirm": True})
        self.assertEqual(tiers.chat_checkpoint_tier("both"), "0")
        self.assertEqual(tiers.chat_checkpoint_tier("bogus"), "H")
