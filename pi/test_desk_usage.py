"""Desk usage relay (desk_hub.DeskHub.usage): daemon GET /api/usage whitelisted for the phone's
quota dashboard, with GET /api/usage/history?days=30 folded in under "history". The fixture is
the daemon's real shape (mc-desk internal/usage Dashboard/History). Fake daemon opener only;
nothing touches a real mc-desk, the Pi or the phone."""
import json
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from test_desk_hub import TOKEN, Base, FakeOpener

try:
    from fastapi.testclient import TestClient
    import mcpi
except ImportError:                       # pragma: no cover - fastapi only lives in the Pi's venv
    TestClient = None
    import mcpi

ROW = {"engine": "claude", "model": "claude-opus-4-8", "events": 12, "input_tokens": 120000,
       "output_tokens": 30000, "cache_read": 500000, "cache_creation": 20000, "total_tokens": 670000,
       "turns": 12, "tool_calls": 40, "cost_usd": None, "cost_known": False,
       "cost_label": "unknown — model not in price table", "prompt": "drop me"}
USAGE = {
    "generated_at": "2026-12-18T19:00:00Z", "known": True, "stale": False, "ledger_known": True,
    "token": TOKEN, "extra": "drop me",
    "windows": [
        {"provider": "claude", "name": "five_hour", "label": "Claude 5-hour", "used_pct": 72.5,
         "reset_at": "2026-12-18T21:30:00Z", "expired": False, "stale": False,
         "source": "usage-claude.json (hub)", "secret": "drop me",
         "forecast": {"known": True, "burn_pct_per_hour": 4.2, "eta_100_at": "2026-12-19T01:00:00Z",
                      "projected_pct_at_reset": 83.0, "confidence": "medium", "points": 6,
                      "span_hours": 5.5, "raw": "drop"}},
        {"provider": "claude", "name": "seven_day", "label": "Claude weekly", "used_pct": 41,
         "reset_at": "tomorrow", "expired": "yes", "stale": "yes", "source": "usage-claude.json (hub)",
         "forecast": {"known": False, "reason": "need at least 2 window snapshots",
                      "confidence": "unknown", "points": 1}},
        "junk"],
    "providers": [
        {"engine": "claude", "quota_known": True, "quota_label": "provider windows",
         "source": "usage-claude.json (hub)"},
        {"engine": "codex", "quota_known": False,
         "quota_label": "unknown — ledger only, no provider quota source"},
        {"engine": "gemini", "quota_known": "no", "quota_label": "unknown — ledger only"}],
    "aggregates": {
        "today": [ROW, {"engine": "local", "model": "qwen36", "events": 3, "input_tokens": 5000,
                        "output_tokens": 9000, "cache_read": 0, "cache_creation": 0,
                        "total_tokens": 14000, "turns": 3, "tool_calls": 1, "cost_usd": 0.0,
                        "cost_known": True, "cost_label": "local — no per-token cost"}],
        "last_7d": [dict(ROW, input_tokens=900000.0, output_tokens=-5, turns=True, cost_usd=12.5,
                         cost_known=True)],
        "last_30d": "junk", "last_year": [ROW]},
    "bots": {"known": True, "daily_cap": 100, "usage_today_by_agent": {"claude": 12, "qwen": 40, "bad": "x"},
             "queued": 2, "running": 1, "sessions": 3, "kill_switch": False,
             "generated_at": "2026-12-18T19:00:00Z", "secret": "drop me"},
    "alerts": [{"id": "window:claude:five_hour", "kind": "window", "provider": "claude",
                "window": "five_hour", "threshold": 70, "used_pct": 72.5,
                "message": "Claude 5-hour window at 72% " + TOKEN,
                "since": "2026-12-18T18:00:00Z", "new": True},
               {"id": "bots_daily_cap:qwen", "kind": "bots_daily_cap", "agent": "qwen",
                "threshold": 85, "used_pct": 90.0, "message": "bots daily cap for qwen at 90/100",
                "since": "2026-12-18T18:30:00Z", "new": False}],
    "cost_source": "Anthropic API list prices (USD/MTok), estimate only",
    "cost_as_of": "2026-12-18", "retention_days": 180,
}
HISTORY = {
    "generated_at": "2026-12-18T19:00:00Z", "days": 30, "ledger_known": True, "extra": "drop me",
    "totals": [{"date": "2026-12-17", "events": 5, "input_tokens": 1000, "output_tokens": 500,
                "total_tokens": 2000, "turns": 5, "tool_calls": 9},
               {"date": "", "events": 1},
               {"date": "2026-12-18", "events": 0, "input_tokens": 0, "output_tokens": 0,
                "total_tokens": 0, "turns": 0, "tool_calls": 0}],
    "series": [dict(ROW, date="2026-12-17"), {"date": "2026-12-18"}, "junk"],
}


class Usage(Base):
    def test_sanitised_whitelist_and_unknowns_stay_unknown(self):
        op = FakeOpener((200, USAGE), (200, HISTORY))
        out = self.hub(op).usage()
        self.assertEqual([(c["method"], c["url"]) for c in op.calls],
                         [("GET", "http://127.0.0.1:17871/api/usage"),
                          ("GET", "http://127.0.0.1:17871/api/usage/history?days=30")])
        self.assertEqual(op.calls[0]["headers"]["authorization"], "Bearer " + TOKEN)
        self.assertNotIn(TOKEN, json.dumps(out))
        self.assertNotIn("drop me", json.dumps(out))
        self.assertEqual((out["generated_at"], out["known"], out["stale"], out["ledger_known"]),
                         ("2026-12-18T19:00:00Z", True, False, True))
        self.assertNotIn("disabled", out)                      # omitempty on the daemon: absent stays absent
        self.assertEqual(len(out["windows"]), 2)               # junk row dropped
        w = out["windows"][0]
        self.assertEqual((w["provider"], w["name"], w["label"], w["used_pct"], w["expired"], w["stale"]),
                         ("claude", "five_hour", "Claude 5-hour", 72.5, False, False))
        self.assertEqual(w["forecast"], {"known": True, "reason": "", "burn_pct_per_hour": 4.2,
                                         "eta_100_at": "2026-12-19T01:00:00Z",
                                         "projected_pct_at_reset": 83.0, "confidence": "medium",
                                         "points": 6, "span_hours": 5.5})
        w2 = out["windows"][1]
        self.assertIsNone(w2["reset_at"])                      # unparseable stamp dropped to null
        self.assertFalse(w2["expired"])                        # only a real True is expired/stale
        self.assertFalse(w2["stale"])
        self.assertFalse(w2["forecast"]["known"])              # unknown forecast stays labelled unknown
        self.assertEqual(w2["forecast"]["reason"], "need at least 2 window snapshots")
        self.assertIsNone(w2["forecast"]["burn_pct_per_hour"])  # omitted by the daemon, never invented
        self.assertEqual([p["engine"] for p in out["providers"]], ["claude", "codex", "gemini"])
        self.assertFalse(out["providers"][1]["quota_known"])
        self.assertIsNone(out["providers"][2]["quota_known"])  # malformed bool is unknown, not False
        today = out["aggregates"]["today"]
        self.assertEqual(today[0]["total_tokens"], 670000)
        self.assertEqual(today[0]["cache_read"], 500000)
        self.assertIsNone(today[0]["cost_usd"])                # unknown cost, never $0
        self.assertFalse(today[0]["cost_known"])
        self.assertEqual(today[1]["cost_usd"], 0.0)            # local: known-free may say 0
        self.assertTrue(today[1]["cost_known"])
        d7 = out["aggregates"]["last_7d"][0]
        self.assertEqual(d7["input_tokens"], 900000)           # integral float counts
        self.assertIsNone(d7["output_tokens"])                 # negative is malformed, not a count
        self.assertIsNone(d7["turns"])                         # bool is not a count
        self.assertTrue(d7["cost_known"])
        self.assertNotIn("last_30d", out["aggregates"])        # malformed period omitted, not invented
        self.assertNotIn("last_year", out["aggregates"])       # only the three contract periods
        self.assertEqual(out["bots"]["daily_cap"], 100)
        self.assertEqual(out["bots"]["usage_today_by_agent"], {"claude": 12, "qwen": 40, "bad": None})
        self.assertEqual((out["bots"]["queued"], out["bots"]["running"], out["bots"]["sessions"],
                          out["bots"]["kill_switch"], out["bots"]["known"]), (2, 1, 3, False, True))
        a = out["alerts"][0]
        self.assertEqual((a["id"], a["kind"], a["window"], a["threshold"], a["new"]),
                         ("window:claude:five_hour", "window", "five_hour", 70, True))
        self.assertEqual(a["message"], "Claude 5-hour window at 72% ***")
        self.assertEqual(out["alerts"][1]["agent"], "qwen")
        self.assertEqual((out["cost_as_of"], out["retention_days"]), ("2026-12-18", 180))
        h = out["history"]                                    # folded in: one phone call
        self.assertEqual((h["days"], h["ledger_known"]), (30, True))
        self.assertEqual([t["date"] for t in h["totals"]], ["2026-12-17", "2026-12-18"])
        self.assertEqual(h["totals"][0]["total_tokens"], 2000)
        self.assertEqual(h["totals"][1]["input_tokens"], 0)    # zero-filled day is a real 0
        self.assertEqual([r["date"] for r in h["series"]], ["2026-12-17", "2026-12-18"])
        self.assertEqual(h["series"][0]["engine"], "claude")

    def test_absent_sections_stay_absent_old_daemon(self):
        # An old daemon / partial answer: no invented sections, so the app says "not reported yet".
        # (The history call then answers {} too, which folds to nothing.)
        self.assertEqual(self.hub(FakeOpener((200, {}), (200, {}))).usage(), {})
        out = self.hub(FakeOpener((200, {"windows": [], "bots": "junk", "aggregates": []}),
                                  (200, {"totals": "junk"}))).usage()
        self.assertEqual(out, {"windows": []})

    def test_history_failure_drops_only_history(self):
        # Old daemon without /api/usage/history (404) or a history 500: dashboard still served.
        for status in (404, 500):
            op = FakeOpener((200, {"windows": []}), (status, {"error": "not_found"}))
            self.assertEqual(self.hub(op).usage(), {"windows": []})
        self.assertTrue(any("history" in t for _, t in self.logs))

    def test_disabled_and_ledger_labels_pass_through(self):
        raw = {"known": False, "stale": False, "disabled": True, "ledger_known": False,
               "ledger_label": "usage dashboard disabled (MC_DESK_USAGE_DISABLE=1)",
               "windows": [], "providers": None, "aggregates": {"today": [], "last_7d": [], "last_30d": []},
               "bots": {"known": False, "label": "bots mailbox not wired", "daily_cap": 0,
                        "usage_today_by_agent": {}, "queued": 0, "running": 0, "sessions": 0,
                        "kill_switch": False},
               "alerts": [], "cost_source": "x", "cost_as_of": "2026-12-18", "retention_days": 180}
        out = self.hub(FakeOpener((200, raw), (200, {"days": 30, "ledger_known": False,
                                                     "ledger_label": "ledger unavailable",
                                                     "totals": [], "series": []}))).usage()
        self.assertTrue(out["disabled"])
        self.assertFalse(out["ledger_known"])
        self.assertNotIn("providers", out)                     # daemon sends null when disabled
        self.assertEqual(out["bots"]["daily_cap"], 0)          # 0 = unlimited, not unknown
        self.assertEqual(out["bots"]["label"], "bots mailbox not wired")
        self.assertEqual(out["history"]["ledger_label"], "ledger unavailable")

    def test_agent_use_list_shape_normalised(self):
        raw = {"bots": {"known": True, "daily_cap": 50, "usage_today_by_agent": [
            {"agent": "gemini", "used": 3}, {"name": "codex", "count": 9}, {"agent": ""}, "junk"]}}
        out = self.hub(FakeOpener((200, raw), (200, {}))).usage()
        self.assertEqual(out["bots"]["usage_today_by_agent"], {"gemini": 3, "codex": 9})
        self.assertIsNone(out["bots"]["queued"])               # missing counts are unknown

    def test_daemon_404_maps_like_other_reads(self):
        e = self.err(self.hub(FakeOpener((404, {"error": "not_found"}))).usage)
        self.assertEqual(e.status, 502)                        # never a bare daemon status to the app


@unittest.skipIf(TestClient is None, "fastapi / httpx not installed")
class UsageHttp(Base):
    def setUp(self):
        super().setUp()
        self.old_state = mcpi.STATE
        mcpi.STATE = Path(self.tmp.name) / "state"
        cfg = dict(mcpi.DEFAULTS, PC_TOKEN="pc-test", MCDESK_URL="http://127.0.0.1:17871",
                   MCDESK_TOKEN=TOKEN)
        self.state = mcpi.AppState(cfg)
        self.c = TestClient(mcpi.make_app(self.state))
        self.tok = self.state.add_token("test phone")
        self.addCleanup(lambda: setattr(mcpi, "STATE", self.old_state))
        self.h = {"Authorization": "Bearer " + self.tok}

    def test_usage_route_auth_and_not_configured(self):
        self.state.desk.opener = FakeOpener((200, USAGE), (200, HISTORY))
        self.assertEqual(self.c.get("/api/desk/usage").status_code, 401)
        r = self.c.get("/api/desk/usage", headers=self.h)
        self.assertEqual(r.status_code, 200)
        self.assertEqual(r.json()["windows"][0]["provider"], "claude")
        self.assertEqual(r.json()["history"]["totals"][0]["date"], "2026-12-17")
        self.assertNotIn(TOKEN, r.text)
        off = mcpi.AppState(dict(mcpi.DEFAULTS, PC_TOKEN="pc-test"))
        t2 = off.add_token("x")
        r = TestClient(mcpi.make_app(off)).get("/api/desk/usage",
                                               headers={"Authorization": "Bearer " + t2})
        self.assertEqual((r.status_code, r.json()["error"]), (404, "not_configured"))


if __name__ == "__main__":
    unittest.main()
