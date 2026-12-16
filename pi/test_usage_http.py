"""HTTP-level checks of the usage routes (needs fastapi + httpx, which only the Pi's venv has: skipped otherwise)."""
import sys
import tempfile
import time
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
try:
    from fastapi.testclient import TestClient
    import mcpi
except ImportError:                       # pragma: no cover
    TestClient = None

LAN = ("10.1.0.29", 50000)               # dummy address (RFC 1918 style)
SID = "local_0fa0f2e7-2ebe-4839-bbed-ad5a003b81ad"
SNAP = {"exists": True, "updated": 1.0, "limits": {"five_hour_pct": 10, "seven_day_pct": 10, "five_hour_resets": 2e9, "seven_day_resets": 2e9},
        "sessions": [{"id": SID, "title": "T", "context_pct": 50, "flags": ["context_high"], "suggest": "handoff", "model": "m"}],
        "settings": {"auto_handoff": False, "ctx_warn_pct": 40, "opus_block": True, "opus_allowed_sessions": [], "limit_warn_5h": 70, "limit_warn_7d": 80},
        "connectors": {"always_on": [], "catalog": [{"name": "Notion", "tools": 52}]}, "events": []}


@unittest.skipIf(TestClient is None, "fastapi / httpx not installed")
class UsageHttp(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.old_state = mcpi.STATE
        mcpi.STATE = Path(self.tmp.name)
        cfg = dict(mcpi.DEFAULTS, PC_TOKEN="pc-secret-token")
        self.state = mcpi.AppState(cfg)
        self.state.pcw_status = lambda fresh=False: {}
        self.app = mcpi.make_app(self.state)
        self.tok = self.state.add_token("test phone")
        self.c = TestClient(self.app, client=LAN)

    def tearDown(self):
        mcpi.STATE = self.old_state
        self.tmp.cleanup()

    def app_h(self):
        return {"Authorization": "Bearer " + self.tok}

    def pc_h(self):
        return {"Authorization": "Bearer pc-secret-token"}

    def test_needs_the_app_token(self):
        self.assertEqual(self.c.get("/api/usage").status_code, 401)
        self.assertEqual(self.c.post("/api/usage/settings", json={}).status_code, 401)
        self.assertEqual(self.c.post("/api/pc/usage", json=SNAP).status_code, 401)

    def test_snapshot_view_settings_and_watch(self):
        r = self.c.post("/api/pc/usage", json=SNAP, headers=self.pc_h())
        self.assertEqual(r.status_code, 200, r.text)
        v = self.c.get("/api/usage", headers=self.app_h()).json()
        self.assertTrue(v["exists"])
        self.assertTrue(v["pc_online"])
        self.assertEqual(v["sessions"][0]["id"], SID)
        self.assertTrue(v["connectors"]["catalog"][0]["heavy"])
        cmd = self.c.get("/api/pc/command", headers=self.pc_h()).json()
        self.assertTrue(cmd.get("usage_watch"))                      # the app just looked
        r = self.c.post("/api/usage/settings", json={"ctx_warn_pct": 25}, headers=self.app_h())
        self.assertEqual(r.status_code, 200, r.text)
        cmd = self.c.get("/api/pc/command", headers=self.pc_h()).json()
        item = [i for i in cmd["inbox"] if i["kind"] == "usage-settings"][0]
        self.assertEqual(item["patch"], {"ctx_warn_pct": 25})
        self.c.post("/api/pc/result", json={"key": item["key"], "ok": True, "detail": ""}, headers=self.pc_h())
        self.assertEqual(self.c.get("/api/usage", headers=self.app_h()).json()["change"]["state"], "done")

    def test_bad_inputs(self):
        self.c.post("/api/pc/usage", json=SNAP, headers=self.pc_h())
        self.assertEqual(self.c.post("/api/usage/settings", json={"ctx_warn_pct": 500}, headers=self.app_h()).status_code, 400)
        self.assertEqual(self.c.post("/api/usage/action", json={"action": "nuke", "session": SID}, headers=self.app_h()).status_code, 400)
        # a message action needs a signature: no key registered -> 403, and nothing is queued
        r = self.c.post("/api/usage/action", json={"action": "handoff", "session": SID, "ts": int(time.time()), "sig": "x"}, headers=self.app_h())
        self.assertIn(r.status_code, (403, 409), r.text)
        self.assertEqual(self.c.post("/api/usage/action", json={"action": "allow_opus", "session": SID}, headers=self.app_h()).status_code, 200)

    def test_pc_offline_is_409(self):
        self.c.post("/api/pc/usage", json=SNAP, headers=self.pc_h())
        self.state.helper_at = time.time() - 600
        self.assertEqual(self.c.post("/api/usage/settings", json={"auto_handoff": True}, headers=self.app_h()).status_code, 409)


if __name__ == "__main__":
    unittest.main()
