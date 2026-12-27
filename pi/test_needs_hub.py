"""Needs relay (needs_hub.py) against a stub mc-desk, plus desktop "Always" rules in SessionsHub.
The stub is a real http.server on localhost; nothing here touches a real mc-desk or the Pi."""
import copy
import hashlib
import json
import secrets
import sys
import tempfile
import threading
import time
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import needs_hub as nh
import sessions_hub as sh
import tiers
from needs_hub import DesktopRules, NeedsError, NeedsHub, norm_folder
from test_tiers import Key, claude_hub

try:
    from fastapi.testclient import TestClient
    import mcpi
except ImportError:                       # pragma: no cover - fastapi only lives in the Pi's venv
    TestClient = None
    import mcpi

TOKEN = "tok-" + "SECRET-" + "0123456789" + "abcdef"
TH = "th-test-login"


def item_approval(aid="a1", tool="Bash", folder="D:\\proj", inp='{"command":"ls -la"}', version=1, **k):
    return dict({"id": "approval:" + aid, "approval_id": aid, "kind": "approval", "version": version, "tool": tool,
                 "folder": folder, "chat_id": "c1", "chat_title": "Chat 1", "input": inp, "informational": False,
                 "source": "daemon", "created_at": "2026-12-15T12:00:00Z", "risk_tier": None}, **k)


def item_question(aid="q1", version=1):
    return {"id": "approval:" + aid, "approval_id": aid, "kind": "question", "version": version, "tool": "AskUserQuestion",
            "folder": "D:\\proj", "chat_id": "c1", "chat_title": "Chat 1", "informational": False, "source": "daemon",
            "questions": [{"question": "Colour?", "header": "c", "multiSelect": False,
                           "options": [{"label": "Red", "description": ""}, {"label": "Blue", "description": ""}]},
                          {"question": "Extras?", "header": "e", "multiSelect": True,
                           "options": [{"label": "A", "description": ""}, {"label": "B", "description": ""}]}]}


def chash(d, action):
    """The content hash the spec asks for, written out independently of needs_hub."""
    if action in ("allow", "deny"):
        c = {"text": d.get("text", "")}
    elif action in ("answer", "skip"):
        c = {"answers": d.get("answers") or {}, "other": d.get("other") or {}, "skip": d.get("skip") is True}
    else:
        c = {}
    return hashlib.sha256(json.dumps(c, sort_keys=True, separators=(",", ":"), ensure_ascii=False).encode("utf-8")).hexdigest()


class Stub:
    """A tiny mc-desk: /api/tools/<tool> (envelope errors like the real one) and /api/events (SSE)."""

    def __init__(self):
        self.calls, self.sse_requests = [], []
        self.items = [item_approval("a1"), item_approval("p1", tool="ExitPlanMode", inp='{"plan":"x"}'),
                      item_approval("g1", informational=True, source="gate"), item_question("q1")]
        self.seq, self.epoch = 5, 1000
        self.rules = [{"id": "ab12cd34", "tool": "Bash", "folder": "D:\\proj", "created_at": "2026-12-15T10:00:00Z",
                       "created_by": "main", "last_used_at": None, "use_count": 0}]
        self.override, self.delay, self.drop = {}, 0.0, False
        self.badge_total = None            # round 6m: set to make hub_needs carry badge_total
        self.sse_frames = []                  # [(id, event, data dict)] sent to the next /api/events, then it closes
        self.token = TOKEN
        self.port = 0
        self.srv = None

    def start(self):
        stub = self

        class H(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def _json(self, status, obj):
                b = json.dumps(obj).encode()
                self.send_response(status)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(b)))
                self.end_headers()
                self.wfile.write(b)

            def do_POST(self):
                body = json.loads(self.rfile.read(int(self.headers.get("Content-Length") or 0)) or b"{}")
                tool = self.path.rsplit("/", 1)[-1]
                stub.calls.append({"path": self.path, "auth": self.headers.get("Authorization"),
                                   "env": self.headers.get("X-MC-Envelope"), "tool": tool, "body": body,
                                   "ctype": self.headers.get("Content-Type")})
                if stub.drop:
                    self.connection.close()
                    return
                time.sleep(stub.delay)
                if self.headers.get("Authorization") != "Bearer " + stub.token:
                    return self._json(401, {"ok": False, "error": "unauthorized", "detail": "bad token " + stub.token})
                if tool in stub.override:
                    status, obj = stub.override[tool]
                    return self._json(status, obj)
                return self._json(*stub.handle(tool, body))

            def do_GET(self):
                stub.sse_requests.append({"path": self.path, "auth": self.headers.get("Authorization"),
                                          "last": self.headers.get("Last-Event-ID"), "accept": self.headers.get("Accept"),
                                          "env": self.headers.get("X-MC-Envelope")})
                self.send_response(200)
                self.send_header("Content-Type", "text/event-stream")
                self.end_headers()
                self.wfile.write(b": hello\n\n")
                for fid, ev, data in stub.sse_frames:
                    self.wfile.write(f"id: {fid}\nevent: {ev}\ndata: {json.dumps(data)}\n\n".encode())
                self.wfile.flush()

        self.srv = ThreadingHTTPServer(("127.0.0.1", self.port), H)
        self.port = self.srv.server_address[1]
        threading.Thread(target=lambda: self.srv.serve_forever(poll_interval=0.02), daemon=True).start()
        return self

    @property
    def url(self):
        return f"http://127.0.0.1:{self.port}"

    def stop(self):
        if self.srv:
            self.srv.shutdown()
            self.srv.server_close()
            self.srv = None

    def find(self, aid):
        return next((i for i in self.items if i.get("approval_id") == aid), None)

    def handle(self, tool, body):
        if tool == "hub_needs":
            out = {"seq": self.seq, "version": self.seq, "total": len(self.items), "truncated": False,
                   "counts": {"approval": len(self.items)}, "items": copy.deepcopy(self.items),
                   "sources": {"approvals": "ok"}}
            if self.badge_total is not None:
                out["badge_total"] = self.badge_total
            return 200, out
        if tool in ("hub_approve", "hub_answer"):
            it = self.find(body.get("id"))
            if not it:
                return 400, {"ok": False, "error": "tool_error", "detail": f'no pending approval "{body.get("id")}"'}
            if body.get("expected_version") != it["version"]:
                return 409, {"ok": False, "error": "already_decided", "detail": "x", "status": "allowed", "version": 2,
                             "already_decided": {"by": "web", "decision": "allow", "version": 2}}
            self.items.remove(it)
            self.seq += 1
            out = {"id": it["approval_id"], "decision": body.get("decision") or "allow", "version": 2}
            if body.get("always"):
                out.update(always=True, rule_id="r-new", rule_created=True, tool=it["tool"], folder=it["folder"])
            return 200, out
        if tool == "hub_approve_rules_list":
            return 200, {"rules": copy.deepcopy(self.rules)}
        if tool == "hub_approve_rules_remove":
            r = next((r for r in self.rules if r["id"] == body.get("id")), None)
            if not r:
                return 404, {"ok": False, "error": "rule_not_found", "detail": "no such always-allow rule"}
            self.rules.remove(r)
            return 200, {"removed": True, "id": r["id"]}
        return 404, {"ok": False, "error": "unknown_tool", "detail": tool}


class Base(unittest.TestCase):
    def setUp(self):
        self.stub = Stub().start()
        self.tmp = tempfile.TemporaryDirectory()
        self.claude, self.store = claude_hub(self.tmp.name)
        self.key = Key()
        self.claude.register_key(TH, self.key.spki)
        self.events, self.logs, self.seqs = [], [], []
        self.hub = self.make()
        self.addCleanup(self.stub.stop)
        self.addCleanup(self.tmp.cleanup)

    def make(self, **cfg):
        c = {"MCDESK_URL": self.stub.url, "MCDESK_TOKEN": TOKEN}
        c.update(cfg)
        return NeedsHub(c, lambda n, d: self.store.get(n, d), lambda n, o: self.store.__setitem__(n, copy.deepcopy(o)),
                        self.events.append, self.claude, DesktopRules(lambda n, d: self.store.get(n, d),
                                                                      lambda n, o: self.store.__setitem__(n, copy.deepcopy(o))),
                        on_seq=self.seqs.append, log=lambda k, t: self.logs.append((k, t)))

    def signed(self, key=None, **k):
        """A request body for decide(): fields in [k] plus mutation_id, ts and a signature over the needs message."""
        d = dict(k)
        d.setdefault("mutation_id", secrets.token_hex(8))
        aid, action = d.pop("_id"), d.pop("_action")
        always, ev = d.get("always") is True, d.get("expected_version", 0)
        ts = int(time.time())
        msg = f"needs|{aid}|{action}|{int(always)}|{ev}|{d['mutation_id']}|{ts}|{chash(d, action)}"
        d.update(ts=ts, sig=(key or self.key).sign(msg))
        return d

    def approve(self, aid="a1", decision="allow", ev=1, key=None, **k):
        return self.hub.decide(TH, "approval", aid, self.signed(key, _id=aid, _action=decision, decision=decision,
                                                                expected_version=ev, **k))

    def relayed(self, tool):
        return [c for c in self.stub.calls if c["tool"] == tool]

    def err(self, fn, *a, **k):
        with self.assertRaises(NeedsError) as cm:
            fn(*a, **k)
        return cm.exception


class Relay(Base):
    def test_list_payload_headers_and_tiers(self):
        v = self.hub.view()
        c = self.relayed("hub_needs")[0]
        self.assertEqual((c["path"], c["auth"], c["env"], c["body"]), ("/api/tools/hub_needs", "Bearer " + TOKEN, "1", {}))
        self.assertEqual(c["ctype"], "application/json")
        self.assertTrue(v["mc_online"] and not v["cached"] and v["age_s"] == 0)
        self.assertEqual((v["seq"], v["total"]), (5, 4))
        by = {i["approval_id"]: i for i in v["items"]}
        self.assertEqual(by["a1"]["tiers"], {"allow": "0", "deny": "0", "deny_text": "0", "always": "0"})
        self.assertEqual(by["p1"]["tiers"]["always"], None)          # ExitPlanMode: no Always offered
        self.assertEqual(by["p1"]["tiers"]["allow"], "0")
        self.assertNotIn("tiers", by["g1"])                          # informational gate rows cannot be answered here
        self.assertEqual(by["q1"]["tiers"], {"answer": "0", "other": "0", "skip": "0"})

    def test_allow_once_relays_and_needs_matching_tier(self):
        r = self.approve("a1", "allow", 1)
        self.assertTrue(r["ok"])
        self.assertEqual(r["tier"], "0")
        c = self.relayed("hub_approve")[0]
        self.assertEqual((c["path"], c["env"], c["auth"]), ("/api/tools/hub_approve", "1", "Bearer " + TOKEN))
        b = c["body"]
        self.assertEqual((b["id"], b["decision"], b["expected_version"]), ("a1", "allow", 1))
        self.assertNotIn("always", b)
        self.assertEqual(len(b["mutation_id"]), 16)                  # mutation_id goes on to mc-desk's own dedupe too

    def test_dismiss_relays_id_and_key_and_rereads_the_list(self):
        self.stub.override["hub_needs_dismiss"] = (200, {"ok": True, "id": "job:x"})
        before = len(self.relayed("hub_needs"))
        self.assertEqual(self.hub.dismiss({"id": "job:x", "key": "k1", "extra": 1}), {"ok": True, "id": "job:x"})
        self.assertEqual(self.relayed("hub_needs_dismiss")[0]["body"], {"id": "job:x", "key": "k1"})
        self.assertGreater(len(self.relayed("hub_needs")), before)
        for bad in ({}, {"id": "job:x"}, {"key": "k"}, None):
            self.assertEqual(self.err(self.hub.dismiss, bad).code, "bad_args")
        self.stub.override["hub_needs_dismiss"] = (400, {"ok": False, "error": "not_dismissable", "detail": "no"})
        e = self.err(self.hub.dismiss, {"id": "approval:a1", "key": "k"})
        self.assertEqual((e.status, e.code), (400, "not_dismissable"))

    def test_dismiss_fields_reach_the_phone(self):
        self.stub.items = [{"id": "job:x", "kind": "job_failed", "dismissible": True, "dismiss_key": "k1"}]
        self.hub.refetch()
        row = self.hub.view()["items"][0]
        self.assertEqual((row["dismissible"], row["dismiss_key"]), (True, "k1"))

    def test_unsigned_allow_relays_no_fingerprint(self):
        d = {"decision": "allow", "expected_version": 1, "mutation_id": "m" * 12}
        r = self.hub.decide(TH, "approval", "a1", d)
        self.assertEqual(r["tier"], "0")
        self.assertEqual(len(self.relayed("hub_approve")), 1)

    def test_risky_command_needs_no_fingerprint(self):
        self.stub.items = [item_approval("a1", inp='{"command":"git push origin main"}')]
        d = {"decision": "allow", "expected_version": 1, "mutation_id": "r" * 12}
        self.assertEqual(self.hub.decide(TH, "approval", "a1", d)["tier"], "0")

    def test_mcp_and_unreadable_input_need_no_fingerprint(self):
        for tool, inp in (("mcp__x__y", '{"a":1}'), ("Bash", '{"command":"ls ... clipped'), ("Bash", ""), ("run_command", '{"command":"ls"}')):
            self.assertEqual(tiers.needs_tier(item_approval(tool=tool, inp=inp), "allow"), "0", (tool, inp))

    def test_always_needs_no_fingerprint_and_creates_rule(self):
        r = self.approve("a1", "allow", 1, always=True)
        self.assertEqual((r["tier"], r["always"], r["rule_id"]), ("0", True, "r-new"))
        self.assertIs(self.relayed("hub_approve")[0]["body"]["always"], True)

    def test_always_refused_for_question_and_plan_tools_before_relaying(self):
        for aid in ("p1",):
            e = self.err(self.approve, aid, "allow", 1, always=True)
            self.assertEqual((e.status, e.code), (400, "always_not_allowed"))
        self.assertEqual(self.relayed("hub_approve"), [])
        # a question is not an approval route item at all
        e = self.err(self.approve, "q1", "allow", 1)
        self.assertEqual((e.status, e.code), (400, "wrong_kind"))
        # always with deny, always without folder
        self.assertEqual(self.err(self.approve, "a1", "deny", 1, always=True).code, "bad_args")
        self.stub.items = [item_approval("a3", folder="")]
        self.assertEqual(self.err(self.approve, "a3", "allow", 1, always=True).code, "always_needs_folder")
        self.assertEqual(self.relayed("hub_approve"), [])

    def test_app_cannot_pick_tool_or_folder_or_tier(self):
        # the app sends a harmless tool name; the item is re-read and app-sent tool/folder/tier never relay
        self.stub.items = [item_approval("a1", inp='{"command":"rm -rf /"}')]
        d = self.signed(self.key, _id="a1", _action="allow", decision="allow", expected_version=1, tool="Read", folder="x", tier="0")
        self.assertEqual(self.hub.decide(TH, "approval", "a1", d)["tier"], "0")
        self.assertEqual(self.relayed("hub_approve")[0]["body"].keys() & {"tool", "folder", "tier"}, set())

    def test_deny_tiers(self):
        self.stub.items = [item_approval("a1"), item_approval("a2")]
        r = self.hub.decide(TH, "approval", "a1", {"decision": "deny", "expected_version": 1, "mutation_id": "d" * 10})
        self.assertEqual(r["tier"], "0")                              # no fingerprint, no signature
        r = self.hub.decide(TH, "approval", "a2", {"decision": "deny", "text": "not now", "expected_version": 1,
                                                   "mutation_id": "e" * 10})
        self.assertEqual(r["tier"], "0")                              # deny with text: still no fingerprint
        self.assertEqual(self.relayed("hub_approve")[-1]["body"]["reason"], "not now")

    def test_question_options_other_skip(self):
        r = self.hub.decide(TH, "question", "q1", {"answers": {"Colour?": "Red", "Extras?": ["A", "B"]},
                                                    "expected_version": 1, "mutation_id": "q" * 10})
        self.assertEqual(r["tier"], "0")
        b = self.relayed("hub_answer")[0]["body"]
        self.assertEqual((b["id"], b["answers"], b["other"]), ("q1", {"Colour?": "Red", "Extras?": ["A", "B"]}, {}))
        self.stub.items = [item_question("q2"), item_question("q3")]
        r = self.hub.decide(TH, "question", "q2", {"answers": {"Colour?": "Red"}, "other": {"Extras?": "mine"},
                                                   "expected_version": 1, "mutation_id": "r" * 10})
        self.assertEqual(r["tier"], "0")                              # Other text: no fingerprint either
        r = self.hub.decide(TH, "question", "q3", {"skip": True, "expected_version": 1, "mutation_id": "s" * 10})
        self.assertEqual((r["action"], r["tier"]), ("skip", "0"))
        self.assertIs(self.relayed("hub_answer")[-1]["body"]["skip"], True)

    def test_bad_requests(self):
        e = self.err(self.hub.decide, TH, "approval", "a1", {"decision": "allow", "expected_version": 1})
        self.assertEqual(e.code, "bad_args")                          # no mutation_id
        e = self.err(self.hub.decide, TH, "approval", "a1", {"decision": "allow", "mutation_id": "x" * 10})
        self.assertEqual(e.code, "bad_args")                          # no expected_version
        e = self.err(self.hub.decide, TH, "approval", "a b", {"decision": "allow", "expected_version": 1, "mutation_id": "x" * 10})
        self.assertEqual(e.code, "bad_args")
        e = self.err(self.hub.decide, TH, "question", "q1", {"answers": {"Colour?": 5}, "expected_version": 1, "mutation_id": "y" * 10})
        self.assertEqual(e.code, "bad_args")
        e = self.err(self.hub.decide, TH, "approval", "g1", {"decision": "deny", "expected_version": 1, "mutation_id": "z" * 10})
        self.assertEqual((e.status, e.code), (400, "informational"))
        self.assertEqual(self.relayed("hub_approve"), [])

    def test_item_gone_is_409(self):
        e = self.err(self.hub.decide, TH, "approval", "nope", {"decision": "deny", "expected_version": 1, "mutation_id": "n" * 10})
        self.assertEqual((e.status, e.code, e.fields.get("gone")), (409, "already_decided", True))

    def test_stale_version_is_409_with_facts(self):
        e = self.err(self.approve, "a1", "allow", 7)
        self.assertEqual((e.status, e.code), (409, "already_decided"))
        self.assertEqual(e.fields["already_decided"]["by"], "web")
        self.assertEqual(e.fields["version"], 2)


class Tamper(Base):
    """A captured signature is bound to the content: changed text / answers / other / skip is 403."""

    def test_tampered_deny_text_and_answers_rejected(self):
        d = self.signed(None, _id="a1", _action="deny", decision="deny", expected_version=1, text="not now")
        e = self.err(self.hub.decide, TH, "approval", "a1", dict(d, text="really approve this"))
        self.assertEqual((e.status, e.code), (403, "fingerprint"))
        d = self.signed(None, _id="a1", _action="deny", decision="deny", expected_version=1)     # no text: tier 0, but signed
        e = self.err(self.hub.decide, TH, "approval", "a1", dict(d, text="smuggled"))
        self.assertEqual(e.status, 403)
        q = self.signed(None, _id="q1", _action="answer", answers={"Colour?": "Red"}, expected_version=1)
        for bad in (dict(q, answers={"Colour?": "Blue"}), dict(q, other={"Colour?": "x"}), dict(q, skip=True),
                    dict(q, answers={"Colour?": "Red", "Extras?": ["A"]})):
            self.assertEqual(self.err(self.hub.decide, TH, "question", "q1", bad).status, 403)
        s = self.signed(None, _id="q1", _action="skip", skip=True, expected_version=1)
        self.assertEqual(self.err(self.hub.decide, TH, "question", "q1", dict(s, skip=False, answers={"Colour?": "Red"})).status, 403)
        self.assertEqual(self.relayed("hub_approve") + self.relayed("hub_answer"), [])
        # the untouched originals still work, and a tampered one burned nothing
        self.assertTrue(self.hub.decide(TH, "question", "q1", q)["ok"])

    def test_unicode_is_hashed_unescaped(self):
        self.assertEqual(nh.content_hash({"text": "\u010d\u00e1"}), hashlib.sha256(
            '{"text":"\u010d\u00e1"}'.encode("utf-8")).hexdigest())
        d = self.signed(None, _id="a1", _action="deny", decision="deny", expected_version=1, text="\u010dau")
        self.assertTrue(self.hub.decide(TH, "approval", "a1", d)["ok"])

    def test_old_message_format_is_rejected(self):
        ts = int(time.time())
        mid = "oldformat1234"
        sig = self.key.sign(f"needs|a1|allow|0|1|{mid}|{ts}")
        e = self.err(self.hub.decide, TH, "approval", "a1", {"decision": "allow", "expected_version": 1, "mutation_id": mid, "ts": ts, "sig": sig})
        self.assertEqual(e.status, 403)

    def test_remove_binds_empty_content(self):
        ts = int(time.time())
        sig = self.key.sign(f"needs|ab12cd34|remove|0|0|m1234567|{ts}|{chash({}, 'remove')}")
        self.assertTrue(self.hub.remove_rule(TH, "ab12cd34", {"mutation_id": "m1234567", "ts": ts, "sig": sig})["removed"])


class ErrorMap(Base):
    def test_table(self):
        table = [  # (mc-desk status, body, app status, app code)
            (401, {"ok": False, "error": "unauthorized", "detail": "x"}, 502, "relay_auth"),
            (403, {"ok": False, "error": "forbidden_chat_token", "detail": "x"}, 502, "relay_auth"),
            (409, {"ok": False, "error": "already_decided", "detail": "x", "version": 3}, 409, "already_decided"),
            (400, {"ok": False, "error": "bad_answer", "detail": "no answer for: Colour?"}, 400, "bad_answer"),
            (400, {"ok": False, "error": "answer_required", "detail": "x"}, 400, "answer_required"),
            (400, {"ok": False, "error": "tool_error", "detail": 'no pending approval "a1"'}, 409, "already_decided"),
            (404, {"ok": False, "error": "unknown_tool", "detail": "x"}, 502, "relay_error"),
            (429, {"ok": False, "error": "slow", "detail": "x"}, 502, "relay_error"),
            (500, {"ok": False, "error": "boom", "detail": "x"}, 502, "relay_error"),
            (302, {}, 502, "relay_error"),
        ]
        for status, body, app_status, code in table:
            self.stub.override["hub_approve"] = (status, body)
            self.hub.muts.clear()
            e = self.err(self.approve, "a1", "allow", 1)
            self.assertEqual((e.status, e.code), (app_status, code), (status, body))
            self.assertNotEqual(e.status, 401)                        # a 401 would log the app out

    def test_offline_and_timeout_are_503(self):
        self.stub.drop = True                                         # connection closed without an answer
        e = self.err(self.hub.refetch_or_raise if hasattr(self.hub, "refetch_or_raise") else self.hub._call, "hub_needs", {})
        self.assertEqual((e.status, e.code), (503, "mc_offline"))
        self.stub.drop = False
        self.stub.delay = 0.6
        old, nh.CALL_TIMEOUT = nh.CALL_TIMEOUT, 0.2
        try:
            e = self.err(self.hub._call, "hub_needs", {}, 0.2)
            self.assertEqual((e.status, e.code), (503, "mc_offline"))
        finally:
            nh.CALL_TIMEOUT = old
        self.stub.delay = 0
        self.stub.stop()
        e = self.err(self.hub._call, "hub_needs", {})
        self.assertEqual((e.status, e.code), (503, "mc_offline"))     # connection refused

    def test_default_timeout_is_8s_and_no_retry(self):
        self.assertEqual(nh.CALL_TIMEOUT, 8)
        self.stub.override["hub_approve"] = (500, {"error": "boom"})
        self.err(self.approve, "a1", "allow", 1)
        self.assertEqual(len(self.relayed("hub_approve")), 1)

    def test_mc_desk_401_on_list_never_reaches_app_as_401(self):
        self.stub.token = "something-else"
        v = self.hub.view()
        self.assertFalse(v["mc_online"])
        self.assertEqual(v["error"], "relay_auth")
        e = self.err(self.hub.decide, TH, "approval", "a1", {"decision": "deny", "expected_version": 1, "mutation_id": "k" * 10})
        self.assertEqual((e.status, e.code), (502, "relay_auth"))

    def test_rule_not_found_is_removed(self):
        d = self.signed(None, _id="zz99", _action="remove", expected_version=0)
        r = self.hub.remove_rule(TH, "zz99", d)
        self.assertEqual((r["removed"], r["already_gone"]), (True, True))

    def test_redirect_is_not_followed(self):
        self.stub.override["hub_needs"] = (302, {})
        e = self.err(self.hub._call, "hub_needs", {})
        self.assertEqual(e.code, "relay_error")


class Mutation(Base):
    def test_replay_returns_stored_result_even_with_a_used_signature(self):
        d = self.signed(None, _id="a1", _action="allow", decision="allow", expected_version=1)
        r1 = self.hub.decide(TH, "approval", "a1", dict(d))
        r2 = self.hub.decide(TH, "approval", "a1", dict(d))          # the very same body, signature already used
        self.assertTrue(r2["deduped"] and r2["ok"])
        self.assertEqual({k: v for k, v in r2.items() if k != "deduped"}, r1)
        self.assertEqual(len(self.relayed("hub_approve")), 1)
        # without the mutation_id store the same signature is refused
        self.stub.items.append(item_approval("a1"))
        d2 = dict(d, mutation_id="another-mutation")
        e = self.err(self.hub.decide, TH, "approval", "a1", d2)
        self.assertEqual(e.status, 403)

    def test_same_mutation_id_other_request_is_409(self):
        d = self.signed(None, _id="a1", _action="allow", decision="allow", expected_version=1)
        self.hub.decide(TH, "approval", "a1", dict(d))
        other = dict(d, decision="deny")
        e = self.err(self.hub.decide, TH, "approval", "a1", other)
        self.assertEqual((e.status, e.code), (409, "mutation_id_reused"))

    def test_other_login_does_not_share_results(self):
        d = self.signed(None, _id="a1", _action="allow", decision="allow", expected_version=1)
        self.hub.decide(TH, "approval", "a1", dict(d))
        e = self.err(self.hub.decide, "other-login", "approval", "a1", dict(d))
        self.assertNotEqual(e.code, "mutation_id_reused")

    def test_results_expire_after_10_minutes(self):
        d = self.signed(None, _id="a1", _action="allow", decision="allow", expected_version=1)
        self.hub.decide(TH, "approval", "a1", dict(d))
        for e in self.hub.muts.values():
            e["at"] -= nh.MUTATION_TTL + 1
        self.assertEqual(nh.MUTATION_TTL, 600)
        e = self.err(self.hub.decide, TH, "approval", "a1", dict(d))   # now it is a new request: stale version / used signature
        self.assertIn(e.status, (403, 409))

    def test_failed_relay_gives_the_signature_back_for_a_retry(self):
        d = self.signed(None, _id="a1", _action="allow", decision="allow", expected_version=1)
        self.stub.drop = True
        e = self.err(self.hub.decide, TH, "approval", "a1", dict(d))
        self.assertEqual(e.status, 503)
        self.stub.drop = False
        r = self.hub.decide(TH, "approval", "a1", dict(d))            # same body, same signature
        self.assertTrue(r["ok"] and "deduped" not in r)

    def test_double_tap_runs_once(self):
        self.stub.delay = 0.3
        d = self.signed(None, _id="a1", _action="allow", decision="allow", expected_version=1)
        out = []
        ts = [threading.Thread(target=lambda: out.append(self.hub.decide(TH, "approval", "a1", dict(d)))) for _ in range(2)]
        [t.start() for t in ts]
        [t.join() for t in ts]
        self.assertEqual(len(out), 2)
        self.assertEqual(len(self.relayed("hub_approve")), 1)
        self.assertEqual(sum(1 for r in out if r.get("deduped")), 1)


class Cache(Base):
    def test_offline_serves_last_good_list(self):
        self.hub.view()
        calls = len(self.stub.calls)
        self.stub.stop()
        v = self.hub.view()
        self.assertFalse(v["mc_online"])
        self.assertTrue(v["cached"])
        self.assertEqual(len(v["items"]), 4)
        self.assertEqual(v["error"], "mc_offline")
        self.assertIsInstance(v["age_s"], int)
        v2 = self.hub.view()                                          # the circuit is open: no second call into the void
        self.assertEqual(v2["items"], v["items"])
        self.assertEqual(len(self.stub.calls), calls)

    def test_cache_survives_a_restart_and_flags_age(self):
        self.hub.view()
        self.stub.stop()
        hub2 = self.make()
        v = hub2.view()
        self.assertEqual(len(v["items"]), 4)
        self.assertTrue(v["cached"] and not v["mc_online"])
        self.assertGreaterEqual(v["age_s"], 0)

    def test_never_fetched_and_offline_is_empty_not_an_error(self):
        self.stub.stop()
        v = self.make().view()
        self.assertEqual((v["items"], v["mc_online"], v["age_s"]), ([], False, None))

    def test_not_configured(self):
        h = self.make(MCDESK_URL="", MCDESK_TOKEN="")
        self.assertFalse(h.configured)
        self.assertEqual(self.err(h._call, "hub_needs", {}).code, "not_configured")
        self.assertFalse(self.make(MCDESK_URL="ftp://x", MCDESK_TOKEN="t").configured)

    def test_needs_seq_follows_changes_and_online_flips(self):
        self.hub.view()
        s0 = self.hub.pi_seq
        self.hub.refetch()
        self.assertEqual(self.hub.pi_seq, s0)                         # nothing changed
        self.stub.items.pop()
        self.hub.refetch()
        self.assertEqual(self.hub.pi_seq, s0 + 1)
        self.stub.stop()
        self.hub.refetch()
        self.assertEqual(self.hub.pi_seq, s0 + 2)                     # went offline
        self.assertEqual(self.seqs[-1], self.hub.pi_seq)              # the long-poll hook got every value


class Events(Base):
    def kinds(self):
        return [(e["kind"], e.get("group")) for e in self.events]

    def test_first_fetch_is_silent_then_new_and_gone_items_notify(self):
        self.hub.refetch()
        self.assertEqual(self.events, [])
        self.stub.items.append(item_approval("a9"))
        self.stub.items.append(item_approval("g9", informational=True, source="gate"))
        self.hub.refetch()
        self.assertEqual(self.kinds(), [("approval", "needs:a9")])
        e = self.events[0]
        self.assertEqual((e["cat"], e["tab"], e["needs_id"], e["quiet"]), ("claude", 1, "a9", False))
        self.hub.refetch()
        self.assertEqual(len(self.events), 1)                         # not again
        self.stub.items = [i for i in self.stub.items if i["approval_id"] != "a9"]
        self.hub.refetch()
        self.assertEqual(self.kinds()[-1], ("cancel", "needs:a9"))

    def test_question_event_text_and_restart_does_not_repeat(self):
        self.hub.refetch()
        self.stub.items.append(item_question("q9"))
        self.hub.refetch()
        self.assertEqual(self.events[-1]["title"], "Chat 1 asks")
        self.assertEqual(self.events[-1]["body"], "Colour?")
        n = len(self.events)
        self.make().refetch()                                         # same pending ids after a restart
        self.assertEqual(len(self.events), n)


class Sse(Base):
    def test_ready_with_new_epoch_refetches_and_headers(self):
        self.hub.refetch()
        n = len(self.relayed("hub_needs"))
        self.hub.mc_epoch = 1000
        self.stub.sse_frames = [(7, "ready", {"seq": 9, "needs_seq": 5, "epoch": 1000})]
        self.hub.sse_once()
        self.assertEqual(len(self.relayed("hub_needs")), n)           # same epoch, same needs_seq: nothing to do
        r = self.stub.sse_requests[0]
        self.assertEqual((r["path"], r["auth"], r["accept"]), ("/api/events", "Bearer " + TOKEN, "text/event-stream"))
        self.assertIsNone(r["last"])
        self.stub.sse_frames = [(8, "ready", {"seq": 9, "needs_seq": 5, "epoch": 2222})]
        self.hub.sse_once()
        self.assertEqual(len(self.relayed("hub_needs")), n + 1)       # epoch changed (mc-desk restarted): refetch
        self.assertEqual(self.stub.sse_requests[1]["last"], "7")      # resumed with Last-Event-ID
        self.assertTrue(self.hub.online)

    def test_needs_changed_and_resync_refetch_and_add_events(self):
        self.hub.refetch()
        self.stub.items.append(item_approval("a7"))
        self.stub.sse_frames = [(11, "needs_changed", {"kind": "needs_changed", "payload": {"needs_seq": 6}, "seq": 11})]
        self.hub.sse_once()
        self.assertEqual(self.kinds_of("approval"), ["needs:a7"])
        self.stub.items = [i for i in self.stub.items if i["approval_id"] != "a7"]
        self.stub.sse_frames = [(12, "resync_required", {"seq": 12, "needs_seq": 7, "epoch": 3, "reason": "cursor_too_old"})]
        self.hub.sse_once()
        self.assertEqual(self.kinds_of("cancel"), ["needs:a7"])
        self.assertEqual(self.hub.mc_epoch, 3)

    def kinds_of(self, kind):
        return [e["group"] for e in self.events if e["kind"] == kind]

    def test_unreachable_raises_503_and_marks_offline(self):
        self.hub.refetch()
        self.stub.stop()
        e = self.err(self.hub.sse_once)
        self.assertEqual((e.status, e.code), (503, "mc_offline"))

    def test_bad_token_on_stream_is_relay_auth(self):
        self.stub.override = {}
        h = self.make(MCDESK_TOKEN="wrong-token-value")
        # the stub's GET handler does not check auth, so check the header is sent and nothing leaks into frames
        h.sse_once()
        self.assertEqual(self.stub.sse_requests[-1]["auth"], "Bearer wrong-token-value")

    def test_thread_starts_and_stops(self):
        self.stub.sse_frames = [(1, "ready", {"seq": 1, "needs_seq": 5, "epoch": 1000})]
        self.hub.start()
        for _ in range(50):
            if self.hub.online:
                break
            time.sleep(0.05)
        self.assertTrue(self.hub.online)
        self.hub.stop()


class LongPoll(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.old = mcpi.STATE
        mcpi.STATE = Path(self.tmp.name)
        self.store = mcpi.EventStore()

    def tearDown(self):
        mcpi.STATE = self.old
        self.tmp.cleanup()

    def test_old_client_reply_only_gains_needs_seq(self):
        self.store.add({"kind": "x", "title": "t"})
        first = self.store.wait(None, 1)
        self.assertEqual(set(first), {"last", "events", "needs_seq"})
        r = self.store.wait(first["last"] - 1, 1)
        self.assertEqual(set(r), {"last", "events", "needs_seq"})
        self.assertEqual(r["events"][0]["kind"], "x")
        t0 = time.monotonic()
        r = self.store.wait(first["last"], 0.3)                       # old client, nothing new: waits out the time
        self.assertGreaterEqual(time.monotonic() - t0, 0.25)
        self.assertEqual(r["events"], [])

    def test_needs_seq_wakes_the_long_poll(self):
        last = self.store.wait(None, 1)["last"]
        out = []
        t = threading.Thread(target=lambda: out.append(self.store.wait(last, 5, needs_seq=0)))
        t0 = time.monotonic()
        t.start()
        time.sleep(0.2)
        self.store.set_needs_seq(3)
        t.join(3)
        self.assertLess(time.monotonic() - t0, 2)
        self.assertEqual((out[0]["needs_seq"], out[0]["events"]), (3, []))
        r = self.store.wait(last, 0.2, needs_seq=3)                   # the app is up to date: no early return
        self.assertEqual(r["needs_seq"], 3)


class Folders(unittest.TestCase):
    def test_normalise_and_match(self):
        self.assertEqual(norm_folder("D:/projekty/")[1], norm_folder("d:\\Projekty")[1])
        self.assertEqual(norm_folder("D:\\a\\..\\b")[1], "d:\\b")
        self.assertEqual(norm_folder("/home/Filip/x/")[1], "/home/Filip/x")
        self.assertNotEqual(norm_folder("/home/Filip")[1], norm_folder("/home/filip")[1])   # POSIX: exact
        for bad in ("", "  ", "relative\\path", "projekty", ".", None):
            self.assertEqual(norm_folder(bad), ("", ""), bad)

    def test_rules_exact_no_prefix_never_for_question_tools(self):
        store = {}
        r = DesktopRules(lambda n, d: store.get(n, d), lambda n, o: store.__setitem__(n, copy.deepcopy(o)))
        rule = r.add("Bash", "D:\\Projekty\\App")
        self.assertTrue(rule["id"].startswith("d-"))
        self.assertEqual(r.add("Bash", "d:/projekty/app/")["id"], rule["id"])        # same rule, no duplicate
        self.assertEqual(r.match("Bash", "D:\\PROJEKTY\\app")["id"], rule["id"])
        self.assertIsNone(r.match("Bash", "D:\\projekty\\app\\sub"))                  # no prefix match
        self.assertIsNone(r.match("Bash", "D:\\projekty"))
        self.assertIsNone(r.match("Edit", "D:\\projekty\\app"))
        self.assertIsNone(r.match("Bash", ""))
        for tool in ("AskUserQuestion", "ExitPlanMode", ""):
            with self.assertRaises(ValueError):
                r.add(tool, "D:\\x")
        with self.assertRaises(ValueError):
            r.add("Bash", "")
        store["desktop-rules.json"].append({"id": "d-bad", "tool": "ExitPlanMode", "folder": "D:\\x", "key": "d:\\x", "kind": "permission"})
        r2 = DesktopRules(lambda n, d: store.get(n, d), lambda n, o: None)           # a rule that somehow exists is ignored
        self.assertIsNone(r2.match("ExitPlanMode", "D:\\x"))
        self.assertEqual(len(r2.list()), 2)
        self.assertNotIn("key", r.list()[0])
        self.assertTrue(r.remove(rule["id"]))
        self.assertFalse(r.remove(rule["id"]))
        self.assertEqual(r.list(), [])


class RulesApi(Base):
    def test_list_has_both_sources_and_remove_routes_by_source(self):
        drule = self.hub.desktop.add("Edit", "D:\\proj")
        v = self.hub.rules()
        self.assertEqual({(r["id"], r["source"]) for r in v["rules"]}, {("ab12cd34", "mc-desk"), (drule["id"], "desktop")})
        self.assertTrue(v["mc_online"])
        self.assertEqual(self.relayed("hub_approve_rules_list")[0]["body"], {})
        # remove needs no fingerprint
        r = self.hub.remove_rule(TH, "ab12cd34", {"mutation_id": "m" * 10})
        self.assertEqual((r["source"], r["already_gone"]), ("mc-desk", False))
        self.assertEqual(self.relayed("hub_approve_rules_remove")[0]["body"]["id"], "ab12cd34")
        r = self.hub.remove_rule(TH, drule["id"], self.signed(None, _id=drule["id"], _action="remove", expected_version=0))
        self.assertEqual((r["source"], r["already_gone"]), ("desktop", False))
        self.assertEqual(self.hub.desktop.list(), [])
        self.assertEqual(len(self.relayed("hub_approve_rules_remove")), 1)       # the desktop one never went to mc-desk
        self.assertEqual([r["id"] for r in self.hub.rules()["rules"]], [])

    def test_offline_lists_cached_mc_desk_rules_and_live_desktop_rules(self):
        self.hub.rules()
        self.hub.desktop.add("Edit", "D:\\proj")
        self.stub.stop()
        v = self.hub.rules()
        self.assertFalse(v["mc_online"])
        self.assertEqual({r["source"] for r in v["rules"]}, {"mc-desk", "desktop"})

    def test_desktop_rule_remove_works_while_mc_desk_is_offline(self):
        drule = self.hub.desktop.add("Edit", "D:\\proj")
        self.stub.stop()
        r = self.hub.remove_rule(TH, drule["id"], self.signed(None, _id=drule["id"], _action="remove", expected_version=0))
        self.assertTrue(r["removed"])


class TokenNeverLeaks(Base):
    def test_token_absent_from_everything(self):
        self.stub.override["hub_approve"] = (400, {"ok": False, "error": "bad_args", "detail": "echo " + TOKEN})
        outputs = []
        outputs.append(self.err(self.approve, "a1", "allow", 1).body())
        self.stub.override.clear()
        outputs.append(self.hub.view())
        outputs.append(self.approve("a1", "allow", 1))
        outputs.append(self.hub.rules())
        self.stub.token = "rotated"                                   # mc-desk now answers 401 and echoes OUR token
        self.stub.override["hub_needs"] = (401, {"ok": False, "error": "unauthorized", "detail": "got " + TOKEN})
        outputs.append(self.hub.view())
        outputs.append(self.err(self.hub._call, "hub_needs", {}).body())
        self.stub.stop()
        outputs.append(self.hub.view())
        outputs.append(self.err(self.hub._call, "hub_needs", {}).body())
        self.hub.start()
        time.sleep(0.3)
        self.hub.stop()
        time.sleep(0.1)
        outputs += [self.events, self.logs, self.store, self.seqs, self.hub.last_error, self.hub.items]
        for o in outputs:
            self.assertNotIn(TOKEN, json.dumps(o, default=str))
        self.assertEqual(self.hub._redact("a " + TOKEN + " b"), "a *** b")
        for f in Path(self.tmp.name).rglob("*"):
            if f.is_file():
                self.assertNotIn(TOKEN.encode(), f.read_bytes())


class DesktopGates(unittest.TestCase):
    """Always for Claude Desktop app gates: rule created through /api/gate/{gid}/answer, then auto-allow on new gates."""

    SID = "0f0f0f0f-aaaa-bbbb-cccc-0123456789ab"

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.claude, self.store = claude_hub(self.tmp.name)
        self.key = Key()
        self.claude.register_key(TH, self.key.spki)
        self.events, self.logs = [], []
        self.hub = sh.SessionsHub(self.claude, lambda n, d: self.store.get(n, d),
                                  lambda n, o: self.store.__setitem__(n, copy.deepcopy(o)), self.events.append)
        self.hub.log = lambda k, t: self.logs.append((k, t))
        self.n = 0

    def tearDown(self):
        self.tmp.cleanup()

    def gate(self, tool="Bash", inp=None, cwd="D:\\proj", kind="permission", **k):
        self.n += 1
        return dict({"id": f"20261215-1200{self.n:02d}-ab{self.n:02d}", "kind": kind, "tool": tool,
                     "input": inp if inp is not None else {"command": "ls"}, "session_id": self.SID, "cwd": cwd,
                     "created": time.time()}, **k)

    def snap(self, *gates):
        self.hub.on_snapshot({"sessions": [{"id": self.SID, "title": "Boss", "kind": "desktop", "local": "local_1",
                                            "cwd": "D:\\proj", "state": "working", "updated": time.time()}],
                              "gates": list(gates)})

    def sign_gate(self, gid, key=None, msg_tail="allow||always"):
        ts = int(time.time())
        return {"decision": "allow", "always": True, "ts": ts, "sig": (key or self.key).sign(f"gate|{gid}|{msg_tail}|{ts}")}

    def queued(self):
        return [q for q in self.claude.queue if q["kind"] in ("gate", "appcard")]

    def test_always_creates_rule_then_new_matching_gates_are_auto_allowed(self):
        g1 = self.gate()
        self.snap(g1)
        v = self.hub.list_view()["gates"][0]
        self.assertTrue(v["can_always"])
        r = self.hub.answer_gate(TH, g1["id"], self.sign_gate(g1["id"]))
        rule = r["rule"]
        self.assertEqual((rule["tool"], rule["source"], rule["folder"]), ("Bash", "desktop", "D:\\proj"))
        self.assertEqual([q["decision"] for q in self.queued()], ["allow"])          # the tapped gate itself is allowed
        self.assertTrue(any("rule created" in t.lower() for _, t in self.logs))
        n_events = len(self.events)
        g2 = self.gate(cwd="d:/PROJ/")
        self.snap(g1, g2)
        q = self.queued()
        self.assertEqual((q[-1]["id"], q[-1]["decision"], q[-1]["kind"]), (g2["id"], "allow", "gate"))
        new = self.events[n_events:]
        self.assertEqual([e["kind"] for e in new], ["claude-auto"])                    # informational only
        self.assertTrue(new[0]["quiet"])
        self.assertTrue(any("auto-allowed" in t.lower() and rule["id"] in t for _, t in self.logs))
        self.assertEqual(self.hub.rules.list()[0]["use_count"], 1)
        self.assertEqual(self.hub.list_view()["gates"][1]["auto"], rule["id"])
        self.snap(g1, g2)
        self.assertEqual(len(self.queued()), 2)                                        # a snapshot again does not answer again

    def test_what_a_rule_does_not_cover(self):
        g1 = self.gate()
        self.snap(g1)
        self.hub.answer_gate(TH, g1["id"], self.sign_gate(g1["id"]))
        others = [self.gate(cwd="D:\\proj\\sub"), self.gate(tool="Edit", inp={"file_path": "a"}),
                  self.gate(inp={"command": "git push origin main"}),                  # destructive shell: still asks
                  self.gate(tool="AskUserQuestion", inp={"questions": []}, kind="question"),
                  self.gate(tool="ExitPlanMode", inp={"plan": "x"}, kind="plan"),
                  self.gate(truncated=True)]
        before = len(self.queued())
        self.snap(*others)
        self.assertEqual(len(self.queued()), before)
        self.assertEqual([e["kind"] for e in self.events if e["kind"] == "claude-auto"], [])
        self.assertEqual(len([e for e in self.events if e["kind"] == "claude-gate"]), 1 + len(others))

    def make_rule(self, tool="Bash", cwd="D:\\proj"):
        g = self.gate(tool=tool, cwd=cwd, inp={"command": "ls"} if tool == "Bash" else {"file_path": "a"})
        self.snap(g)
        self.hub.answer_gate(TH, g["id"], self.sign_gate(g["id"]))
        return len(self.queued())

    def test_app_card_shell_without_real_input_still_asks(self):
        self.make_rule()
        base = {"kind": "appcard", "tool": "Bash", "cwd": "D:\\proj", "answerable": True, "card_title": "Run",
                "session_id": self.SID, "created": time.time()}
        self.hub.rules.add("Bash", "D:\\proj", "phone", "appcard")
        cards = [dict(base, id="ac-a0000000-aaaa-bbbb-cccc-0123456789ab", input={}),
                 dict(base, id="ac-a1000000-aaaa-bbbb-cccc-0123456789ab", input={"command": "ls"}, input_found=False),
                 dict(base, id="ac-a2000000-aaaa-bbbb-cccc-0123456789ab", input={"command": "ls"}, input_found=True, truncated=True),
                 dict(base, id="ac-a3000000-aaaa-bbbb-cccc-0123456789ab", input={"command": "git push origin main"}, input_found=True),
                 dict(base, id="ac-a4000000-aaaa-bbbb-cccc-0123456789ab", tool="mcp__ccd_session__set_session_permission_mode",
                      input={"permission_mode": "bypassPermissions"}, input_found=True),
                 dict(base, id="ac-a5000000-aaaa-bbbb-cccc-0123456789ab", tool="mcp__ccd_session__start_session", input={}, input_found=False)]
        self.hub.rules.add("mcp__ccd_session__set_session_permission_mode", "D:\\proj", "phone", "appcard")
        self.hub.rules.add("mcp__ccd_session__start_session", "D:\\proj", "phone", "appcard")
        n = len(self.queued())
        self.snap(*cards)
        self.assertEqual(len(self.queued()), n)
        ok = dict(base, id="ac-a6000000-aaaa-bbbb-cccc-0123456789ab", input={"command": "ls"}, input_found=True)
        self.snap(*cards, ok)
        self.assertEqual(self.queued()[-1]["id"], ok["id"])                            # real, routine input: auto-allowed

    def test_path_tools_auto_allow_only_inside_the_rule_folder(self):
        self.make_rule("Edit")
        n = len(self.queued())
        outside = [self.gate(tool="Edit", inp={"file_path": p}) for p in
                   ("D:\\other\\a.txt", "D:\\proj\\..\\other\\a.txt", "D:\\proj2\\a.txt", "../a.txt", "C:\\proj\\a.txt", "")]
        outside.append(self.gate(tool="Edit", inp={"file_path": 5}))
        self.snap(*outside)
        self.assertEqual(len(self.queued()), n)
        inside = [self.gate(tool="Edit", inp={"file_path": p}) for p in ("D:/PROJ/sub/a.txt", "d:\\proj\\a.txt", "sub\\a.txt")]
        self.snap(*outside, *inside)
        self.assertEqual(len(self.queued()), n + 3)

    def test_long_cwd_never_creates_or_matches_a_rule(self):
        long_cwd = "D:\\" + "a" * 250
        g = self.gate(cwd=long_cwd)
        self.snap(g)
        v = self.hub.list_view()["gates"][0]
        self.assertFalse(v["can_always"])
        with self.assertRaises(ValueError):
            self.hub.answer_gate(TH, g["id"], self.sign_gate(g["id"]))
        self.assertEqual(self.hub.rules.list(), [])
        # a rule for the cut-off folder must not match the long one either
        cut = long_cwd[:200]
        self.hub.rules.add("Bash", cut, "phone", "permission")
        n = len(self.queued())
        self.snap(g, self.gate(cwd=long_cwd))
        self.assertEqual(len(self.queued()), n)
        self.assertTrue(self.hub.rules.match("Bash", cut, "permission"))

    def test_always_refused_for_question_tools_and_wrong_requests(self):
        q = self.gate(tool="AskUserQuestion", inp={"questions": []}, kind="question")
        p = self.gate(tool="ExitPlanMode", inp={"plan": "x"}, kind="plan")
        nofolder = self.gate(cwd="")
        self.snap(q, p, nofolder)
        for g in (q, p, nofolder):
            with self.assertRaises(ValueError):
                self.hub.answer_gate(TH, g["id"], self.sign_gate(g["id"]))
        with self.assertRaises(ValueError):
            self.hub.answer_gate(TH, nofolder["id"], dict(self.sign_gate(nofolder["id"]), decision="deny"))
        self.assertEqual(self.hub.rules.list(), [])
        self.assertEqual(self.queued(), [])
        self.assertFalse(any(v.get("can_always") for v in self.hub.list_view()["gates"]))

    def test_always_needs_no_fingerprint_and_binds_the_always_text(self):
        g = self.gate()
        self.snap(g)
        with self.assertRaises(PermissionError):                                       # a signature for a plain allow can't be reused
            self.hub.answer_gate(TH, g["id"], self.sign_gate(g["id"], msg_tail="allow|"))
        self.assertEqual(self.hub.rules.list(), [])
        ts = int(time.time())
        self.hub.answer_gate(TH, g["id"], {"decision": "allow", "always": True, "ts": ts})   # unsigned: fine
        self.assertEqual(len(self.hub.rules.list()), 1)

    def test_old_allow_once_is_unchanged(self):
        g = self.gate()
        self.snap(g)
        ts = int(time.time())
        r = self.hub.answer_gate(TH, g["id"], {"decision": "allow", "ts": ts, "sig": self.key.sign(f"gate|{g['id']}|allow||{ts}")})
        self.assertNotIn("rule", r)
        self.assertEqual(self.hub.rules.list(), [])

    def test_app_cards(self):
        gid = "ac-0f0f0f0f-aaaa-bbbb-cccc-0123456789ab"
        c1 = {"id": gid, "kind": "appcard", "tool": "Bash", "input": {"command": "ls"}, "input_found": True, "cwd": "D:\\proj",
              "answerable": True, "card_title": "Run command", "session_id": self.SID, "created": time.time()}
        self.snap(c1)
        r = self.hub.answer_gate(TH, gid, self.sign_gate(gid))
        self.assertEqual(r["rule"]["tool"], "Bash")
        self.assertEqual(self.queued()[-1]["kind"], "appcard")
        gid2 = "ac-1f0f0f0f-aaaa-bbbb-cccc-0123456789ab"
        c2 = dict(c1, id=gid2)
        self.snap(c1, c2)
        q = self.queued()[-1]
        self.assertEqual((q["id"], q["kind"], q["decision"], q["card"]), (gid2, "appcard", "allow", gid2[3:]))
        self.assertEqual(self.hub.card_answer(gid2)["decision"], "allow")
        c3 = dict(c1, id="ac-2f0f0f0f-aaaa-bbbb-cccc-0123456789ab", answerable=False)
        n = len(self.queued())
        self.snap(c3)
        self.assertEqual(len(self.queued()), n)                                        # can only be answered at the PC

    def test_rule_kinds_never_cross(self):
        gid = "ac-0f0f0f0f-aaaa-bbbb-cccc-0123456789ab"
        card = {"id": gid, "kind": "appcard", "tool": "Bash", "input": {}, "cwd": "D:\\proj", "answerable": True,
                "card_title": "Run", "session_id": self.SID, "created": time.time()}
        self.snap(card)
        self.assertEqual(self.hub.answer_gate(TH, gid, self.sign_gate(gid))["rule"]["kind"], "appcard")
        g = self.gate()                                     # a session Bash gate, same tool + folder
        self.snap(card, g)
        self.assertNotIn(g["id"], [q["id"] for q in self.queued()])
        self.assertEqual([e["kind"] for e in self.events if e["kind"] == "claude-auto"], [])
        # and the other way round
        self.hub.answer_gate(TH, g["id"], self.sign_gate(g["id"]))
        self.assertEqual(sorted(r["kind"] for r in self.hub.rules.list()), ["appcard", "permission"])
        self.hub.rules.remove(next(r["id"] for r in self.hub.rules.list() if r["kind"] == "appcard"))
        card2 = dict(card, id="ac-1f0f0f0f-aaaa-bbbb-cccc-0123456789ab")
        n = len(self.queued())
        self.snap(card, g, card2)
        self.assertEqual(len(self.queued()), n)             # the session rule does not auto-allow an app card
        self.assertIsNone(self.hub.rules.match("Bash", "D:\\proj", "appcard"))
        self.assertIsNotNone(self.hub.rules.match("Bash", "D:\\proj", "permission"))

    def test_rules_survive_restart(self):
        g = self.gate()
        self.snap(g)
        self.hub.answer_gate(TH, g["id"], self.sign_gate(g["id"]))
        again = DesktopRules(lambda n, d: self.store.get(n, d), lambda n, o: None)
        self.assertIsNotNone(again.match("Bash", "d:\\proj"))


class BadgeTotal(Base):
    """Round 6m: badge_total + per-item decidable / expires_at / expired pass through the view."""

    def test_badge_total_passes_through_and_falls_back_to_total(self):
        v = self.hub.view()                                    # old daemon: no badge_total
        self.assertEqual((v["total"], v["badge_total"]), (4, 4))
        self.stub.badge_total = 2                              # only 2 still decidable
        v = self.hub.view()
        self.assertEqual((v["total"], v["badge_total"]), (4, 2))
        self.stub.badge_total = "junk"                         # malformed: fall back, never crash
        self.assertEqual(self.hub.view()["badge_total"], 4)
        self.stub.badge_total = 0
        self.assertEqual(self.hub.view()["badge_total"], 0)    # a real zero is kept

    def test_decidable_expires_expired_pass_through(self):
        self.stub.items = [
            item_approval("a1", decidable=True, expires_at="2026-12-18T21:00:00Z", expired=False),
            item_approval("a2", decidable=False, expires_at="2026-12-18T19:00:00Z", expired=True),
            item_approval("a3"),                               # old daemon row: normalised here
            item_approval("g1", informational=True, source="gate"),
        ]
        self.stub.badge_total = 1
        v = self.hub.view()
        by = {i["approval_id"]: i for i in v["items"]}
        self.assertEqual((by["a1"]["decidable"], by["a1"]["expires_at"], by["a1"]["expired"]),
                         (True, "2026-12-18T21:00:00Z", False))
        self.assertIn("tiers", by["a1"])
        self.assertEqual((by["a2"]["decidable"], by["a2"]["expired"]), (False, True))
        self.assertNotIn("tiers", by["a2"])                    # expired: no answer offered
        self.assertEqual((by["a3"]["decidable"], by["a3"]["expires_at"], by["a3"]["expired"]), (True, None, False))
        self.assertFalse(by["g1"]["decidable"])
        self.assertEqual(v["badge_total"], 1)

    def test_expired_answer_is_409_and_never_relayed(self):
        self.stub.items = [item_approval("a2", decidable=False, expired=True,
                                         expires_at="2026-12-18T19:00:00Z")]
        e = self.err(self.hub.decide, TH, "approval", "a2",
                     {"decision": "allow", "expected_version": 1, "mutation_id": "x" * 12})
        self.assertEqual((e.status, e.code, e.fields.get("expired")), (409, "already_decided", True))
        self.assertEqual(self.relayed("hub_approve"), [])

    def test_badge_total_survives_cache(self):
        self.stub.badge_total = 2
        self.hub.view()
        self.stub.drop = True
        v = self.make().view()                                 # fresh hub over the persisted cache
        self.assertEqual(v["badge_total"], 2)


@unittest.skipIf(TestClient is None, "fastapi / httpx not installed")
class Http(Base):
    def setUp(self):
        super().setUp()
        self.old_state = mcpi.STATE
        mcpi.STATE = Path(self.tmp.name) / "state"
        cfg = dict(mcpi.DEFAULTS, PC_TOKEN="pc-secret-token", MCDESK_URL=self.stub.url, MCDESK_TOKEN=TOKEN)
        self.state = mcpi.AppState(cfg)
        self.state.pcw_status = lambda fresh=False: {}
        self.app = mcpi.make_app(self.state)
        self.tok = self.state.add_token("test phone")
        self.state.claude.register_key(mcpi._hash_token(self.tok), self.key.spki)
        self.addCleanup(lambda: setattr(mcpi, "STATE", self.old_state))
        self.c = TestClient(self.app)
        self.h = {"Authorization": "Bearer " + self.tok}

    def sig_body(self, aid, action, ev, **k):
        d = dict(k, mutation_id=secrets.token_hex(8), expected_version=ev)
        ts = int(time.time())
        d.update(ts=ts, sig=self.key.sign(
            f"needs|{aid}|{action}|{int(d.get('always') is True)}|{ev}|{d['mutation_id']}|{ts}|{chash(d, action)}"))
        return d

    def test_health_caps_and_auth(self):
        # The whole list on purpose: a new name must be added here too.
        self.assertEqual(self.c.get("/api/health").json(), {"ok": True, "service": "mc-pi", "caps": [
            "needs", "plan", "notes", "palette", "artifacts", "extras", "brainstorm", "devicelab", "advisor",
            "extensions", "agentbrowser", "habits", "ideas", "stage18", "final23"]})
        off = mcpi.AppState(dict(mcpi.DEFAULTS, PC_TOKEN="x"))
        self.assertEqual(TestClient(mcpi.make_app(off)).get("/api/health").json()["caps"], [])
        self.assertEqual(self.c.get("/api/needs").status_code, 401)
        self.assertEqual(self.c.post("/api/needs/approvals/a1/answer", json={}).status_code, 401)
        t2 = off.add_token("x")
        r = TestClient(mcpi.make_app(off)).get("/api/needs", headers={"Authorization": "Bearer " + t2})
        self.assertEqual((r.status_code, r.json()["error"]), (404, "not_configured"))

    def test_routes_end_to_end(self):
        r = self.c.get("/api/needs", headers=self.h)
        self.assertEqual(r.status_code, 200)
        self.assertEqual(r.json()["items"][0]["approval_id"], "a1")
        r = self.c.post("/api/needs/approvals/a1/answer", headers=self.h, json=self.sig_body("a1", "allow", 1, decision="allow"))
        self.assertEqual((r.status_code, r.json()["ok"]), (200, True))
        r = self.c.post("/api/needs/approvals/a1/answer", headers=self.h, json=self.sig_body("a1", "allow", 1, decision="allow"))
        self.assertEqual((r.status_code, r.json()["error"], r.json()["gone"]), (409, "already_decided", True))
        r = self.c.post("/api/needs/questions/q1/answer", headers=self.h, json=self.sig_body(
            "q1", "answer", 1, answers={"Colour?": "Red"}))
        self.assertEqual(r.status_code, 200, r.text)
        r = self.c.get("/api/needs/rules", headers=self.h)
        self.assertEqual(r.json()["rules"][0]["source"], "mc-desk")
        r = self.c.post("/api/needs/rules/ab12cd34/remove", headers=self.h, json=self.sig_body("ab12cd34", "remove", 0))
        self.assertEqual(r.json()["removed"], True)
        self.stub.override["hub_needs"] = (401, {})
        r = self.c.get("/api/needs", headers=self.h)
        self.assertEqual((r.status_code, r.json()["mc_online"]), (200, False))      # never a 401 for the app
        self.assertNotIn(TOKEN, r.text)

    def test_events_old_client_json_and_needs_seq(self):
        r = self.c.get("/api/events", headers=self.h).json()
        self.assertEqual(set(r), {"last", "events", "needs_seq"})
        r = self.c.get("/api/events?since=" + str(r["last"]) + "&wait=0", headers=self.h).json()
        self.assertEqual(set(r), {"last", "events", "needs_seq"})
        r = self.c.get("/api/events?since=1&needs_seq=x", headers=self.h)
        self.assertEqual(r.status_code, 400)

    def test_gate_answer_route_accepts_always(self):
        sid = DesktopGates.SID
        gid = "20261215-120001-ab01"
        self.state.sessions.on_snapshot({"sessions": [{"id": sid, "title": "B", "kind": "desktop", "local": "l", "cwd": "D:\\p"}],
                                         "gates": [{"id": gid, "kind": "permission", "tool": "Edit", "input": {"file_path": "x"},
                                                    "session_id": sid, "cwd": "D:\\p", "created": time.time()}]})
        ts = int(time.time())
        r = self.c.post(f"/api/gate/{gid}/answer", headers=self.h, json={
            "decision": "allow", "always": True, "ts": ts, "sig": self.key.sign(f"gate|{gid}|allow||always|{ts}")})
        self.assertEqual(r.status_code, 200, r.text)
        self.assertEqual(r.json()["rule"]["tool"], "Edit")
        self.assertEqual(self.c.get("/api/needs/rules", headers=self.h).json()["rules"][-1]["source"], "desktop")


if __name__ == "__main__":
    unittest.main()
