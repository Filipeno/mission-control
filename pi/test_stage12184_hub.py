"""Stage12/18 relay vs fake mc-desk opener. Synthetic only."""
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from test_extras_hub import TOKEN, hub
from needs_hub import NeedsError
from palette_artifacts_hub import NAV_ACTIONS

IDEAS = {"ok": True, "ideas": [
    {"id": "idea1", "kind": "tiktok", "state": "needs_tool",
     "url": "https://www.tiktok.com/@x/video/1", "title": "synthetic",
     "tool_status": "needs_tool", "tool_reason": "whisper missing",
     "transcript": TOKEN, "canonical": "secret"},
    {"id": "bad id!", "title": "drop"}],
    "stats": {"total": 2, "needs_tool": 1, "tokens_used": 99}}

STAGE18 = {"ok": True,
    "ledger_summary": [{"provider": "claude", "entries": 2, "total_tokens": 15,
                        "cost_known_total": None, "cost_complete": False, "secret": TOKEN}],
    "inbox": [{"id": "job1", "title": "done", "result": "ok", "acked": False}],
    "doctor": {"ok": True, "runtime_ram_mb": 42, "state_dir": "D:/secret",
               "checks": [{"name": "bind", "status": "ok", "detail": "127.0.0.1"}]},
    "needs_count": 3}


class Stage12184HubTest(unittest.TestCase):
    def test_caps_and_nav(self):
        src = (Path(__file__).resolve().parent / "mcpi.py").read_text(encoding="utf-8")
        self.assertIn('"agentbrowser", "habits", "ideas", "stage18"', src)
        for route in ('"/api/ideas"', '"/api/ideas/keep"', '"/api/stage18"',
                      '"/api/stage18/inbox/ack"'):
            self.assertIn(route, src)
        for action in ("open_ideas", "open_stage18"):
            self.assertIn(action, NAV_ACTIONS)

    def test_ideas_sanitised_and_actions(self):
        h, _ = hub({"/api/ideas": IDEAS,
                    "/api/ideas/keep": {"ok": True, "idea": IDEAS["ideas"][0]},
                    "/api/ideas/add": {"ok": True, "created": True, "idea": IDEAS["ideas"][0]}})
        out = h.ideas()
        self.assertEqual([i["id"] for i in out["ideas"]], ["idea1"])
        self.assertNotIn("transcript", out["ideas"][0])
        self.assertEqual(out["stats"]["tokens_used"], 0)
        self.assertNotIn(TOKEN, str(out))
        self.assertTrue(h.ideas_keep({"id": "idea1"})["ok"])
        with self.assertRaises(NeedsError):
            h.ideas_keep({"id": "bad id!"})
        with self.assertRaises(NeedsError):
            h.ideas_add({"url": "https://x.example", "password": TOKEN})

    def test_stage18_sanitised(self):
        h, _ = hub({"/api/stage18": STAGE18,
                    "/api/stage18/test-ping": {"ok": True, "ping": {
                        "task": "code", "provider": "claude", "status": "unconfigured"}}})
        out = h.stage18()
        self.assertEqual(out["needs_count"], 3)
        self.assertIsNone(out["ledger_summary"][0]["cost_known_total"])
        self.assertNotIn("state_dir", out["doctor"])
        self.assertNotIn(TOKEN, str(out))
        self.assertEqual(h.stage18_test_ping({"task": "code"})["ping"]["status"],
                         "unconfigured")


if __name__ == "__main__":
    unittest.main()
