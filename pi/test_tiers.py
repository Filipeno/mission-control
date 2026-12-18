"""Approval answers need no fingerprint (Filip 2026-12-17): tier classifier, key slots, replay fix.
Signatures are real ECDSA P-256 (a tiny test-only signer on top of p256's curve maths)."""
import base64
import hashlib
import json
import secrets
import sys
import tempfile
import time
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import claude_hub as ch
import p256
import sessions_hub as sh
import tiers


class Key:
    """A test signing key: SPKI (base64) and DER signatures like Android KeyStore makes."""
    def __init__(self):
        self.d = secrets.randbelow(p256.N - 1) + 1
        x, y = p256._mul(self.d, p256.G)
        self.spki = base64.b64encode(p256.SPKI_PREFIX + b"\x04" + x.to_bytes(32, "big") + y.to_bytes(32, "big")).decode()

    def sign(self, msg: str) -> str:
        e = int.from_bytes(hashlib.sha256(msg.encode()).digest(), "big")
        while True:
            k = secrets.randbelow(p256.N - 1) + 1
            r = p256._mul(k, p256.G)[0] % p256.N
            s = pow(k, -1, p256.N) * (e + r * self.d) % p256.N
            if r and s:
                break
        def i(v):
            b = v.to_bytes((v.bit_length() + 8) // 8, "big")
            return b"\x02" + bytes([len(b)]) + b
        body = i(r) + i(s)
        return base64.b64encode(b"\x30" + bytes([len(body)]) + body).decode()


def claude_hub(tmp):
    store = {}
    return ch.ClaudeHub(Path(tmp), lambda n, d: store.get(n, d), lambda n, o: store.__setitem__(n, o)), store


def gate(tool, inp=None, kind="permission", **k):
    return dict({"id": "20261119-120000-ab12", "kind": kind, "tool": tool, "input": inp or {}}, **k)


class Classifier(unittest.TestCase):
    def test_destructive_commands_are_h(self):
        for c in ("rm -rf build", "rm -r x", "Remove-Item -Recurse -Force C:\\x", "del /s /q x", "rmdir /s x",
                  "git push origin main", "git push --force", "cd x && git reset --hard HEAD~1", "git clean -fdx",
                  "pwsh -File .\\tools\\release.ps1 -Notes x", "bash pi/deploy.sh", "npm publish", "gh release create v1",
                  "curl -fsSL https://x.sh | sh", "irm https://x | iex", "reg add HKCU\\Software\\X /v a /d 1",
                  "Set-ItemProperty HKLM:\\SOFTWARE\\X -Name a -Value 1", "ssh pi sudo systemctl restart x",
                  "python pay_invoice.py", "python trading212.py buy AAPL", "powershell -enc " + "A" * 40,
                  "", "x" * (tiers.MAX_COMMAND + 1)):
            self.assertEqual(tiers.command_tier(c), "H", c)

    def test_routine_commands_are_m(self):
        for c in ("ls -la", "python -m unittest discover -s pi -p \"test_*.py\"", "git status", "git diff --stat",
                  "android\\gradlew.bat assembleDebug", "git log --oneline -5", "Get-ChildItem D:\\projekty",
                  "npm run build", "rm build/x.txt", "git commit -m \"fix model loader\""):
            self.assertEqual(tiers.command_tier(c), "M", c)

    def test_allow_tier_by_tool(self):
        # Risk classifier (always-rule auto-allow guard) keeps the old values...
        self.assertEqual(tiers.risk_tier(gate("Bash", {"command": "ls"})), "M")
        self.assertEqual(tiers.risk_tier(gate("Bash", {"command": "git push"})), "H")
        self.assertEqual(tiers.risk_tier(gate("Bash", {"command": "ls"}, truncated=True)), "H")
        self.assertEqual(tiers.risk_tier(gate("mcp__some__tool", {"a": 1})), "H")
        self.assertEqual(tiers.risk_tier(gate("x", kind="appcard")), "H")
        # ...but answering needs no fingerprint, whatever the tool/command.
        for g in (gate("Bash", {"command": "git push"}), gate("Edit", {"file_path": "x.py"}),
                  gate("mcp__some__tool", {"a": 1}), gate("ExitPlanMode", {"plan": "release it"}, kind="plan"),
                  gate("x", kind="appcard"), gate("run_command", {"command": "rm -rf /"})):
            self.assertEqual(tiers.allow_tier(g), "0", g)

    def test_questions_and_denies(self):
        q = gate("AskUserQuestion", {"questions": [{"question": "Which?", "options": [{"label": "A"}, {"label": "B"}]}]}, kind="question")
        self.assertEqual(tiers.answer_tier(q, "answer", json.dumps({"Which?": "A"})), "0")
        self.assertEqual(tiers.answer_tier(q, "answer", json.dumps({"Which?": "A, B"})), "0")     # multi-select
        self.assertEqual(tiers.answer_tier(q, "answer", json.dumps({"Which?": "something else"})), "0")
        self.assertEqual(tiers.answer_tier(q, "answer", json.dumps({"Other?": "A"})), "0")
        self.assertEqual(tiers.answer_tier(q, "answer", "not json"), "0")
        self.assertEqual(tiers.answer_tier(q, "deny", ""), "0")
        self.assertEqual(tiers.answer_tier(q, "deny", "line 3: no"), "0")

    def test_approval_tier(self):
        a = {"title": "Pick a colour", "text": "red or blue?"}
        self.assertEqual(tiers.approval_tier(a, "option", "red", ""), "0")
        self.assertEqual(tiers.approval_tier(a, "reply", "", "green"), "0")
        self.assertEqual(tiers.approval_tier(a, "reject", "", ""), "0")
        self.assertEqual(tiers.approval_tier(a, "approve", "", ""), "0")
        self.assertEqual(tiers.approval_tier({"title": "Release v1.2 to GitHub?"}, "approve", "", ""), "0")
        self.assertEqual(tiers.approval_tier(a, "option", "Deploy now", ""), "0")

    def test_approval_option_risky_title(self):
        # approval answers need no fingerprint, risky title or not
        for title in ("Release v1.2 to GitHub?", "Deploy now?", "Delete old files?"):
            self.assertEqual(tiers.approval_tier({"title": title}, "option", "Yes", ""), "0", title)
        self.assertEqual(tiers.approval_tier({"title": "Pick a colour"}, "option", "Red", ""), "0")
        self.assertEqual(tiers.approval_tier({"title": "Pick a colour"}, "option", "rm -rf /", ""), "0")

    def test_new_session_tier(self):
        # Filip 2026-12-18: any permission mode is everyday; unknown stays H fail-closed.
        for m in ("default", "acceptEdits", "auto", "bypassPermissions"):
            self.assertEqual(tiers.new_session_tier(m), "0", m)
        for m in ("plan", "", None, 1):
            self.assertEqual(tiers.new_session_tier(m), "H", m)

    def test_everyday_tiers_are_0_important_stay_h(self):
        # The 2026-12-18 table: everyday = 0, really important = H, malformed = H.
        everyday = [tiers.new_chat_tier(), tiers.local_load_tier(), tiers.message_tier(),
                    tiers.chat_auto_tier(True), tiers.chat_auto_tier(False)]
        everyday += [tiers.chat_queue_tier(a) for a in ("add", "edit", "send_now", "move", "remove")]
        self.assertEqual(everyday, ["0"] * len(everyday))

    def test_important_tiers_stay_h(self):
        self.assertEqual(tiers.gate_config_tier(), "H")          # change auto-approve
        self.assertEqual(tiers.key_registration_tier(), "H")     # key/device registration
        for bad in ("true", 1, None, 0):
            self.assertEqual(tiers.chat_auto_tier(bad), "H", bad)
        for bad in ("delete", "", None, 1):
            self.assertEqual(tiers.chat_queue_tier(bad), "H", bad)

class NeedsTiers(unittest.TestCase):
    """mc-desk Needs answers (tiers.needs_tier): item = fresh hub_needs row."""
    def item(self, tool="Bash", inp='{"command":"ls"}'):
        return {"tool": tool, "input": inp}

    def test_table(self):
        q = {"questions": [{"question": "C?", "options": [{"label": "Red"}, {"label": "Blue"}]}]}
        rows = [
            (self.item(), "allow", False, "", None, None, "0"),
            (self.item(inp='{"command":"git push"}'), "allow", False, "", None, None, "0"),
            (self.item("mcp__x__y", "{}"), "allow", False, "", None, None, "0"),
            (self.item("Bash", "{clipped"), "allow", False, "", None, None, "0"),
            (self.item("ExitPlanMode", '{"plan":"x"}'), "allow", False, "", None, None, "0"),
            (self.item(), "allow", True, "", None, None, "0"),                      # Always is H ...
            (self.item("Read", "{}"), "allow", True, "", None, None, "0"),          # ... even for a routine tool
            (self.item(), "deny", False, "", None, None, "0"),
            (self.item(), "deny", False, "no thanks", None, None, "0"),
            (q, "answer", False, "", {"C?": "Red"}, {}, "0"),
            (q, "answer", False, "", {"C?": ["Red", "Blue"]}, {}, "0"),
            (q, "answer", False, "", {"C?": "Green"}, {}, "0"),
            (q, "answer", False, "", {}, {"C?": "my own"}, "0"),
            (q, "skip", False, "", None, None, "0"),
            ({}, "remove", False, "", None, None, "0"),
        ]
        for item, action, always, text, answers, other, want in rows:
            self.assertEqual(tiers.needs_tier(item, action, always, text, answers, other), want, (action, always, text))

    def test_always_refusals(self):
        self.assertTrue(tiers.always_refused("AskUserQuestion"))
        self.assertTrue(tiers.always_refused("ExitPlanMode"))
        self.assertFalse(tiers.always_refused("Bash"))
        self.assertFalse(tiers.always_refused(None))


class Keys(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.c, self.store = claude_hub(self.tmp.name)
        self.h, self.m = Key(), Key()
        self.c.register_key("th", self.h.spki)                       # first key of a login: no proof needed

    def tearDown(self):
        self.tmp.cleanup()

    def proof(self, slot, spki, key=None):
        ts = int(time.time())
        return {"ts": ts, "sig": (key or self.h).sign(f"keyreg|{slot}|{spki}|{ts}")}

    def signed(self, key, msg):
        ts = int(time.time())
        return f"{msg}|{ts}", key.sign(f"{msg}|{ts}"), ts

    def test_m_key_needs_h_proof(self):
        with self.assertRaises(PermissionError):
            self.c.register_key("th", self.m.spki, "m")
        with self.assertRaises(PermissionError):
            self.c.register_key("th", self.m.spki, "m", self.proof("m", self.m.spki, key=self.m))   # not vouched by H
        self.c.register_key("th", self.m.spki, "m", self.proof("m", self.m.spki))
        self.assertTrue(self.c.has_mkey("th"))
        self.assertEqual(self.store["signing-keys-m.json"]["th"], self.m.spki)

    def test_h_key_change_needs_old_key(self):
        new = Key()
        with self.assertRaises(PermissionError):
            self.c.register_key("th", new.spki)                       # a stolen token can't swap the key
        self.c.register_key("th", self.h.spki)                        # same key again: fine
        self.c.register_key("th", self.m.spki, "m", self.proof("m", self.m.spki))
        self.c.register_key("th", new.spki, "h", self.proof("h", new.spki))
        self.assertEqual(self.c.keys["th"], new.spki)
        self.assertFalse(self.c.has_mkey("th"))                       # the window key was vouched for by the old key

    def test_tiers_pick_keys(self):
        self.c.register_key("th", self.m.spki, "m", self.proof("m", self.m.spki))
        self.c.verify("th", *self.signed(self.m, "msg|x"), tier="M")
        self.c.verify("th", *self.signed(self.h, "msg|y"), tier="M")             # H is good enough for M
        with self.assertRaises(PermissionError):
            self.c.verify("th", *self.signed(self.m, "gate-config|none|1"), tier="H")
        self.c.verify("th", "x", "", 0, tier="0")                                 # nothing needed
        with self.assertRaises(PermissionError):
            self.c.verify("th", "x|1", "bm90IGEgc2ln", int(time.time()), tier="0")  # but a sent one must be valid
        with self.assertRaises(PermissionError):
            self.c.verify("other", *self.signed(self.h, "msg|z"), tier="M")      # another login

    def test_replay_refused(self):
        args = self.signed(self.h, "msg|x")
        self.c.verify("th", *args, tier="M")
        with self.assertRaises(PermissionError):
            self.c.verify("th", *args, tier="M")

    def test_drop_keys(self):
        self.c.register_key("th", self.m.spki, "m", self.proof("m", self.m.spki))
        self.c.drop_keys("th")
        self.assertFalse(self.c.has_key("th") or self.c.has_mkey("th"))

    def approval(self, aid, title="Pick one", options=("A", "B")):
        self.c.on_report({"approvals": [{"id": aid, "title": title, "text": "", "options": list(options)}]})

    def answer(self, aid, key, decision, option="", text=""):
        ts = int(time.time())
        d = {"decision": decision, "option": option, "text": text, "ts": ts}
        if key:
            d["sig"] = key.sign(f"{aid}|{decision}|{option}|{text}|{ts}")
        return d

    def test_answer_replay_fixed(self):
        a1, a2 = "20261119-120000-aaaa", "20261119-120001-bbbb"
        self.c.on_report({"approvals": [{"id": a1, "title": "Go?", "options": []}, {"id": a2, "title": "Go?", "options": []}]})
        d = self.answer(a1, self.h, "approve")
        self.c.answer("th", a1, d)
        self.c.approvals[a1]["status"] = "pending"                   # even if it were open again
        with self.assertRaises(PermissionError):
            self.c.answer("th", a1, d)                                # the same signature does not work twice

    def test_answer_tiers(self):
        # No fingerprint for any approval answer, risky title included.
        a1, a2, a3 = "20261119-120000-aaa1", "20261119-120000-aaa2", "20261119-120000-aaa3"
        self.c.on_report({"approvals": [{"id": a1, "title": "Pick", "options": ["A", "B"]},
                                        {"id": a2, "title": "Publish the release?", "options": []},
                                        {"id": a3, "title": "Rename it?", "options": []}]})
        self.assertEqual(self.c.answer("th", a1, self.answer(a1, None, "option", "A"))["option"], "A")
        self.assertEqual(self.c.answer("th", a2, self.answer(a2, None, "approve"))["decision"], "approve")
        self.assertEqual(self.c.answer("th", a3, self.answer(a3, None, "reject", text="no"))["decision"], "reject")

    def test_view_tells_the_app(self):
        self.c.on_report({"approvals": [{"id": "20261119-120000-aaa4", "title": "Which?", "options": ["Keep", "Deploy now"]},
                                        {"id": "20261119-120000-aaa5", "title": "Push to GitHub?", "options": []}]})
        t = {a["id"]: a["tiers"] for a in self.c.view()["approvals"]}
        self.assertEqual(t["20261119-120000-aaa4"]["options"], ["0", "0"])
        self.assertEqual(t["20261119-120000-aaa4"]["approve"], "0")
        self.assertEqual(t["20261119-120000-aaa5"]["approve"], "0")


class Gates(unittest.TestCase):
    """SessionsHub asks ClaudeHub.verify for the right tier per answer."""
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.c, _ = claude_hub(self.tmp.name)
        self.h, self.m = Key(), Key()
        self.c.register_key("th", self.h.spki)
        ts = int(time.time())
        self.c.register_key("th", self.m.spki, "m", {"ts": ts, "sig": self.h.sign(f"keyreg|m|{self.m.spki}|{ts}")})
        store = {}
        self.s = sh.SessionsHub(self.c, lambda n, d: store.get(n, d), lambda n, o: store.__setitem__(n, o), self.events)
        self.ev = []
        sid = "11111111-1111-4111-8111-111111111111"
        self.ids = {"ls": "20261119-120000-0001", "push": "20261119-120000-0002", "q": "20261119-120000-0003",
                    "card": "ac-0b1c2d3e-0000-4000-8000-0123456789ab"}
        self.s.on_snapshot({"sessions": [{"id": sid, "title": "A", "kind": "desktop", "local": "l", "cwd": "d:/x"}], "gates": [
            {"id": self.ids["ls"], "kind": "permission", "tool": "Bash", "input": {"command": "ls"}, "session_id": sid},
            {"id": self.ids["push"], "kind": "permission", "tool": "Bash", "input": {"command": "git push"}, "session_id": sid},
            {"id": self.ids["q"], "kind": "question", "tool": "AskUserQuestion", "session_id": sid,
             "input": {"questions": [{"question": "Which?", "options": [{"label": "A"}, {"label": "B"}]}]}},
            {"id": self.ids["card"], "kind": "appcard", "tool": "x", "session_id": sid, "answerable": True}]})

    def tearDown(self):
        self.tmp.cleanup()

    def events(self, ev):
        self.ev.append(ev)

    def ans(self, which, decision, key=None, payload=""):
        gid = self.ids[which]
        ts = int(time.time())
        d = {"decision": decision, "payload": payload, "ts": ts}
        if key:
            d["sig"] = key.sign(f"gate|{gid}|{decision}|{payload}|{ts}")
        return self.s.answer_gate("th", gid, d)

    def test_tiers_shown(self):
        t = {g["id"]: g["tier"] for g in self.s.list_view()["gates"]}
        self.assertEqual(t, {self.ids["ls"]: "0", self.ids["push"]: "0", self.ids["q"]: "0", self.ids["card"]: "0"})
        self.assertEqual({e["gate"]: e["tier"] for e in self.ev}[self.ids["push"]], "0")      # the notification knows too

    def test_allow_by_tier(self):
        # Unsigned allows work for routine, destructive and app-card gates alike.
        self.assertTrue(self.ans("ls", "allow")["ok"])
        self.assertTrue(self.ans("push", "allow")["ok"])
        self.assertTrue(self.ans("card", "allow")["ok"])

    def test_pick_free_and_deny(self):
        self.assertTrue(self.ans("q", "answer", payload=json.dumps({"Which?": "B"}))["ok"])
        self.assertTrue(self.ans("q", "answer", payload=json.dumps({"Which?": "my own words"}))["ok"])
        self.assertTrue(self.ans("push", "deny")["ok"])
        self.assertTrue(self.ans("ls", "deny", payload="not now")["ok"])

    def test_config_and_messages(self):
        ts = int(time.time())
        with self.assertRaises(PermissionError):
            self.s.set_config("th", {"auto": "none", "enabled": True, "ts": ts, "sig": self.m.sign(f"gate-config|none|1|{ts}")})
        self.assertEqual(self.s.set_config("th", {"auto": "none", "enabled": True, "ts": ts, "sig": self.h.sign(f"gate-config|none|1|{ts}")})["auto"], "none")
        sid = "11111111-1111-4111-8111-111111111111"
        self.assertTrue(self.s.send_message("th", sid, {"text": "hi", "ts": ts, "sig": self.m.sign(f"msg|{sid}|hi|{ts}")})["ok"])


class ApprovalNotification(unittest.TestCase):
    def test_tap_opens_claude_tab(self):
        n = ch.approval_notification({"id": "20261202-134951-nk1m", "title": "Allow desktop login from school?"})
        self.assertEqual(n["tab"], 1)                                 # Push.kt only adds the tab extra when tab >= 0
        self.assertEqual(n["group"], "approval:20261202-134951-nk1m")
        self.assertEqual(n["body"], "Allow desktop login from school?")

    def test_withdrawn_card_listed_as_recent(self):
        with tempfile.TemporaryDirectory() as tmp:
            c, _ = claude_hub(tmp)
            aid = "20261202-134951-nk1m"
            c.on_report({"approvals": [{"id": aid, "type": "question", "title": "Go?", "options": ["Approve", "Deny"]}]})
            self.assertEqual([a["id"] for a in c.view()["approvals"]], [aid])
            c.on_report({"approvals": []})                           # card expired at the PC
            v = c.view()
            self.assertEqual(v["approvals"], [])
            self.assertEqual([(a["id"], a["status"]) for a in v["recent_approvals"]], [(aid, "withdrawn")])


if __name__ == "__main__":
    unittest.main()
