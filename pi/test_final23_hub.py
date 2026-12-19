"""Final23 relay vs fake mc-desk opener. Synthetic only."""
import unittest
from pathlib import Path

from test_extras_hub import TOKEN, hub
from needs_hub import NeedsError
from palette_artifacts_hub import NAV_ACTIONS

FINAL23 = {"ok": True,
    "parity_gaps": [{"engine": "gemini", "feature": "usage", "state": "unknown",
                     "note": "no feed", "secret": TOKEN}],
    "watchdog": [{"service_id": "daemon-watchdog", "state": "never",
                  "action": "check", "last_at": ""}],
    "proposals": [{"id": "prop-1", "project": "mc-desk", "kind": "fix",
                   "title": "fix x", "detail": TOKEN, "state": "proposed",
                   "canary": "pending"}],
    "backups": [{"id": "backup-1", "created_at": "2026-12-19T00:00:00Z",
                 "archive": "D:/secret/backup-1.zip", "files": [{"path": "a"}],
                 "total_bytes": 10, "verified": True, "restore_test": "pass"}],
    "stuck": [{"kind": "job", "ref": "job-1", "action": "interrupt",
               "reason": TOKEN}]}


class Final23HubTest(unittest.TestCase):
    def test_caps_and_nav(self):
        src = (Path(__file__).resolve().parent / "mcpi.py").read_text(encoding="utf-8")
        self.assertIn('"ideas", "stage18", "final23"', src)
        for route in ('"/api/final23"', '"/api/final23/probe"',
                      '"/api/final23/proposal/add"', '"/api/final23/backup/verify"'):
            self.assertIn(route, src)
        self.assertIn("open_final23", NAV_ACTIONS)
        # decide/create/restore are main-token only, never relayed
        for route in ('"/api/final23/proposal/decide"', '"/api/final23/backup/create"',
                      '"/api/final23/backup/restore-test"'):
            self.assertNotIn(route, src)

    def test_final23_sanitised_and_actions(self):
        h, _ = hub({"/api/final23": FINAL23,
                    "/api/final23/probe": {"ok": True, "probe": {
                        "gemini_route": "gemini-acp", "route_note": "present",
                        "verified_live": True}},
                    "/api/final23/proposal/add": {"ok": True, "proposal": {
                        "id": "prop-2", "state": "proposed"}},
                    "/api/final23/backup/verify": {"ok": True, "backup": {
                        "id": "backup-1", "verified": True}}})
        out = h.final23()
        self.assertEqual(out["parity_gaps"][0]["state"], "unknown")
        self.assertNotIn("detail", out["proposals"][0])
        self.assertNotIn("archive", out["backups"][0])
        self.assertNotIn(TOKEN, str(out))
        probe = h.final23_probe({})
        self.assertEqual(probe["gemini_route"], "gemini-acp")
        self.assertFalse(probe["verified_live"])  # probe != live, even if desk lied
        self.assertTrue(h.final23_proposal_add(
            {"project": "mc-desk", "kind": "fix", "title": "x"})["ok"])
        self.assertTrue(h.final23_backup_verify({"id": "backup-1"})["verified"])
        with self.assertRaises(NeedsError):
            h.final23_backup_verify({"id": "bad id!"})
        with self.assertRaises(NeedsError):
            h.final23_proposal_add({"project": "x", "kind": "fix",
                                    "title": "y", "password": TOKEN})


if __name__ == "__main__":
    unittest.main()
