"""Stage16/17 relay vs fake mc-desk opener (reuses extras harness).

Synthetic data only: TOKEN is the harness fake, planted secret
fields must be dropped by the relay whitelist.
"""
import sys
import time
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from test_extras_hub import TOKEN, hub
from needs_hub import NeedsError
from test_tiers import Key
from palette_artifacts_hub import NAV_ACTIONS


BROWSER = {
    "ok": True,
    "browser": {
        "running": True, "chrome_found": True, "vault_ready": False,
        "takeover": False, "profile_dir": "D:/state/agent-browser/profile",
        "tabs": [{"id": "tab1", "title": "Dummy login " + TOKEN,
                  "url": "https://example.com/login", "filled": True,
                  "password": TOKEN, "webSocketDebuggerUrl": "ws://127.0.0.1/x"},
                 {"id": "bad id!", "title": "drop"}],
        "trusted_sites": ["example.com", "bad site!"],
        "pending_fingerprint": ["bank.example"],
        "fill_log": [{"site": "example.com", "result": "logged_in",
                      "at": "2026-12-19T12:00:00Z", "password": TOKEN}],
        "note": "agent never sees passwords",
    },
}

HABITS = {
    "ok": True,
    "candidates": [
        {"id": "abc123", "kind": "command", "become": "script",
         "steps": ["go test ./...", "go vet ./..."], "count": 3,
         "status": "candidate", "uses": 0, "tokens_saved": 0,
         "draft": "secret draft " + TOKEN, "built_path": "D:/x"},
        {"id": "bad id!", "steps": ["drop"]}],
    "report": {"built": 1, "tokens_saved": 900, "tool_calls_saved": 3,
               "report": "Automated: 1 built " + TOKEN},
}


class Stage1617HubTest(unittest.TestCase):
    def test_caps_and_nav(self):
        src = (Path(__file__).resolve().parent / "mcpi.py").read_text(encoding="utf-8")
        self.assertIn('"advisor", "extensions", "agentbrowser", "habits", "ideas", "stage18"', src)
        for route in ('"/api/agentbrowser"', '"/api/agentbrowser/login"',
                      '"/api/agentbrowser/approve"', '"/api/habits"',
                      '"/api/habits/build"'):
            self.assertIn(route, src)
        for action in ("open_agentbrowser", "open_habits"):
            self.assertIn(action, NAV_ACTIONS)

    def test_browser_sanitised_no_secrets(self):
        h, _ = hub({"/api/agentbrowser": BROWSER})
        out = h.agentbrowser()
        self.assertTrue(out["running"])
        self.assertEqual([t["id"] for t in out["tabs"]], ["tab1"])
        self.assertNotIn("password", out["tabs"][0])
        self.assertNotIn("webSocketDebuggerUrl", out["tabs"][0])
        self.assertNotIn(TOKEN, str(out))
        self.assertEqual(out["trusted_sites"], ["example.com"])
        self.assertEqual(out["pending_fingerprint"], ["bank.example"])
        self.assertNotIn("profile_dir", out)

    def test_login_approve_revoke(self):
        h, opener = hub({
            "/api/agentbrowser/login": {"ok": True, "status": "needs_fingerprint",
                                       "site": "example.com", "password": TOKEN},
            "/api/agentbrowser/approve": {"ok": True, "browser": BROWSER["browser"]},
            "/api/agentbrowser/revoke": {"ok": True, "browser": BROWSER["browser"]}})
        out = h.agentbrowser_login({"site": "example.com"})
        self.assertEqual(out["status"], "needs_fingerprint")
        self.assertNotIn(TOKEN, str(out))
        with self.assertRaises(NeedsError):
            h.agentbrowser_approve({"site": "example.com"})
        key = Key()
        h.claude.register_key("phone", key.spki)
        ts = int(time.time())
        out = h.agentbrowser_approve(
            {"site": "example.com", "ts": ts, "sig": key.sign(f"browser-approve|example.com|{ts}")}, "phone")
        self.assertTrue(out["ok"])
        self.assertTrue(h.agentbrowser_revoke({"site": "example.com"})["ok"])
        with self.assertRaises(NeedsError):
            h.agentbrowser_login({"site": "bad site!", "password": TOKEN})

    def test_habits_sanitised_and_actions(self):
        h, _ = hub({"/api/habits": HABITS,
                    "/api/habits/build": {"ok": True, "candidate": HABITS["candidates"][0]},
                    "/api/habits/use": {"ok": True, "candidate": HABITS["candidates"][0]}})
        out = h.habits()
        self.assertEqual(len(out["candidates"]), 1)
        self.assertNotIn("draft", out["candidates"][0])
        self.assertNotIn("built_path", out["candidates"][0])
        self.assertNotIn(TOKEN, str(out))
        self.assertEqual(out["report"]["tokens_saved"], 900)
        self.assertEqual(h.habits_build({"id": "abc123"})["candidate"]["id"], "abc123")
        with self.assertRaises(NeedsError):
            h.habits_build({"id": "bad id!"})


if __name__ == "__main__":
    unittest.main()
