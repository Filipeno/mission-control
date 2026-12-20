import sys
import time
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import sessions_hub as sh

AC = "ac-0b1c2d3e-0000-4000-8000-0123456789ab"
HK = "20261118-120000-ab12"
SID = "11111111-1111-4111-8111-111111111111"
SID2 = "22222222-2222-4222-8222-222222222222"
JPEG = bytes((255, 216)) + b"x" * 100


class Claude:
    def __init__(self): self.items, self.verified = [], 0
    def enqueue(self, x): self.items.append(x)
    def verify(self, *a, tier="H"):
        if tier == "0" and not a[2]: return
        self.verified += 1
        if not a[2]: raise PermissionError("bad signature")


def hub():
    store = {}
    return sh.SessionsHub(Claude(), lambda n, d: store.get(n, d), lambda n, o: store.__setitem__(n, o), lambda ev: None)


def sess(i, title, state="working", updated=None, last="did a thing"):
    return {"id": i, "title": title, "state": state, "updated": updated or time.time(), "last": last, "cwd": "d:/x"}


class Peek(unittest.TestCase):
    def test_shot_for_hook_and_app_cards(self):
        h = hub()
        h.on_snapshot({"sessions": [sess(SID, "A")], "gates": [{"id": HK, "kind": "permission", "tool": "Bash", "input": {"command": "ls"}, "session_id": SID},
                                                              {"id": AC, "kind": "appcard", "tool": "x", "session_id": SID}]})
        h.save_card_shot(HK, JPEG)
        h.save_card_shot(AC, b"", locked=True)
        gates = {g["id"]: g for g in h.list_view()["gates"]}
        self.assertTrue(gates[HK]["has_shot"] and not gates[HK]["shot_locked"])
        self.assertFalse(gates[AC]["has_shot"])
        self.assertTrue(gates[AC]["shot_locked"])
        self.assertEqual(h.card_shot(HK), JPEG)
        self.assertIsNone(h.card_shot(AC))          # a locked PC has no picture to serve

    def test_bad_shots_refused(self):
        h = hub()
        for bad in (b"not a jpeg", bytes((255, 216)) + b"x" * sh.SHOT_BYTES):
            with self.assertRaises(ValueError):
                h.save_card_shot(HK, bad)
        with self.assertRaises(ValueError):
            h.save_card_shot("../etc", JPEG)

    def test_shot_dropped_when_card_gone(self):
        h = hub()
        h.on_snapshot({"sessions": [sess(SID, "A")], "gates": [{"id": HK, "kind": "permission", "tool": "Bash", "input": {}, "session_id": SID}]})
        h.save_card_shot(HK, JPEG)
        h.on_snapshot({"sessions": [sess(SID, "A")], "gates": []})
        self.assertIsNotNone(h.card_shot(HK))        # inside the grace window: the snapshot may just be behind
        h.card_shots[HK] = (JPEG, time.time() - sh.SHOT_GRACE - 1)
        h.on_snapshot({"sessions": [sess(SID, "A")], "gates": []})
        self.assertIsNone(h.card_shot(HK))           # answered / expired: the picture is gone

    def test_widget_session_choice(self):
        h = hub()
        now = time.time()
        h.on_snapshot({"sessions": [sess(SID, "Old", updated=now - 500), sess(SID2, "New", updated=now)],
                       "gates": [{"id": HK, "kind": "permission", "tool": "Bash", "input": {"command": "rm x"}, "session_id": SID}]})
        w = h.widget_session("")                      # nothing pinned: the one that asks wins over the newest
        self.assertEqual((w["id"], w["state"], w["pinned"], w["gate"]["id"]), (SID, "waiting", False, HK))
        w = h.widget_session(SID2)                    # pinned wins
        self.assertEqual((w["id"], w["state"], w["pinned"], w["gate"]), (SID2, "working", True, None))
        w = h.widget_session("33333333-3333-4333-8333-333333333333")   # pin gone: falls back
        self.assertEqual((w["id"], w["pinned"]), (SID, False))

    def test_question_has_no_one_tap_allow(self):
        h = hub()
        h.on_snapshot({"sessions": [sess(SID, "A")], "gates": [{"id": HK, "kind": "question", "tool": "AskUserQuestion",
                       "input": {"questions": [{"question": "Which?"}]}, "session_id": SID}]})
        w = h.widget_session("")
        self.assertEqual(w["state"], "waiting")
        self.assertIsNone(w["gate"])
        self.assertEqual(w["asks"]["kind"], "question")

    def test_unsigned_deny_any_gate(self):
        h = hub()
        Q = "20261118-120001-ff00"
        h.on_snapshot({"sessions": [sess(SID, "A")], "gates": [
            {"id": HK, "kind": "permission", "tool": "Bash", "input": {}, "session_id": SID},
            {"id": Q, "kind": "question", "tool": "AskUserQuestion", "input": {"questions": [{"question": "?"}]}, "session_id": SID}]})
        self.assertTrue(h.answer_gate("t", HK, {"decision": "deny"})["ok"])         # one tap, no signature
        self.assertEqual(h.claude.verified, 0)
        self.assertTrue(h.answer_gate("t", HK, {"decision": "allow"})["ok"])            # no fingerprint for approvals (2026-12-17)
        self.assertTrue(h.answer_gate("t", HK, {"decision": "deny", "payload": "because"})["ok"])
        n = h.claude.verified
        self.assertTrue(h.answer_gate("t", Q, {"decision": "deny"})["ok"])          # any Deny is one tap
        self.assertEqual(h.claude.verified, n)

    def test_no_sessions_or_stale(self):
        h = hub()
        self.assertIsNone(h.widget_session(""))
        h.on_snapshot({"sessions": [sess(SID, "A")], "gates": []})
        h.snap["at"] = time.time() - sh.FRESH - 5
        self.assertIsNone(h.widget_session(""))


class WatchRowPassthrough(unittest.TestCase):
    """Round 6h: thinking/tool row fields and session model/context_pct/agent survive the Pi
    whitelist; junk is dropped, old rows keep exactly the old shape."""

    def test_thinking_and_tool_rows(self):
        think = sh._clean_row({"role": "thinking", "text": "r" * 3000, "at": 10, "elapsed_ms": 4200})
        self.assertEqual((think["role"], len(think["text"]), think["elapsed_ms"]), ("thinking", 3000, 4200))
        tool = sh._clean_row({"role": "tool", "tool": "run_command", "text": "run_command: ls", "at": 11,
                              "detail": "ls " + "x" * 3000, "result": "y" * 3000, "started_at": 11.5,
                              "elapsed_ms": 41000, "running": False, "status": "exit 0", "exit": 0})
        self.assertEqual(len(tool["detail"]), 2000)
        self.assertEqual(len(tool["result"]), 2000)
        self.assertEqual((tool["started_at"], tool["elapsed_ms"], tool["running"], tool["status"], tool["exit"]),
                         (11.5, 41000, False, "exit 0", 0))
        running = sh._clean_row({"role": "tool", "text": "run_command", "at": 12, "running": True, "started_at": 12})
        self.assertIs(running["running"], True)
        perm = sh._clean_row({"role": "permission", "tool": "run_command", "text": "Permission",
                              "detail": '{"command":"ls"}', "status": "allowed", "at": 13})
        self.assertEqual((perm["role"], perm["tool"], perm["status"]), ("permission", "run_command", "allowed"))

    def test_long_claude_and_user_rows_not_truncated(self):
        # Filip 2026-12-20: long reply cut off in the app, rest never loaded.
        long = "word " * 2000 + "END"
        for role in ("claude", "user"):
            row = sh._clean_row({"role": role, "text": long, "at": 9})
            self.assertEqual(row["text"], long)

    def test_old_row_shape_and_junk_dropped(self):
        old = sh._clean_row({"role": "claude", "text": "hi", "at": 5})
        self.assertEqual(old, {"role": "claude", "text": "hi", "at": 5})
        junk = sh._clean_row({"role": "bogus", "text": "kept as a note", "at": "soon", "elapsed_ms": -1,
                              "started_at": float("nan"), "running": "yes", "exit": True,
                              "context_pct": 140, "gen_tok_s": float("inf"), "secret": "drop me"})
        self.assertEqual(junk, {"role": "note", "text": "kept as a note", "at": 0.0})
        footer = sh._clean_row({"role": "claude", "text": "done", "at": 6, "context_pct": 13,
                                "gen_tok_s": 31.5, "elapsed_ms": 9000})
        self.assertEqual((footer["context_pct"], footer["gen_tok_s"], footer["elapsed_ms"]), (13, 31.5, 9000))

    def test_session_overlay_fields(self):
        s = sh._clean_session({"id": SID, "title": "Load fix", "state": "working", "updated": 7,
                               "model": "qwen36", "context_pct": 13, "agent": "local"})
        self.assertEqual((s["model"], s["context_pct"], s["agent"], s["engine"]), ("qwen36", 13, "local", "local"))
        s2 = sh._clean_session({"id": SID, "title": "A", "engine": "codex", "context_pct": "13"})
        self.assertEqual((s2["agent"], s2["engine"]), ("codex", "codex"))
        self.assertNotIn("context_pct", s2)          # a string is not a percent
        s3 = sh._clean_session({"id": SID, "title": "A"})   # old daemon: no invented keys
        for k in ("model", "context_pct", "agent", "engine"):
            self.assertNotIn(k, s3)

    def test_watch_rows_capped_at_120_through_snapshot(self):
        h = hub()
        rows = [{"role": "thinking", "text": f"step {i}", "at": i} for i in range(150)]
        h.on_snapshot({"sessions": [sess(SID, "A")], "watch": {"id": SID, "rows": rows}})
        got = h.session_view(SID)["rows"]
        self.assertEqual(len(got), 120)
        self.assertEqual(got[-1]["text"], "step 149")   # the last row is never dropped by the cap


if __name__ == "__main__":
    unittest.main()
