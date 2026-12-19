"""Routines relay (desk_hub.py routines + tiers.routine_tier): fake mc-desk opener, real signatures.
Nothing here touches a real mc-desk, the Pi or the phone."""
import json
import secrets
import sys
import time
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import tiers
from needs_hub import NeedsError, content_hash
from test_desk_hub import TOKEN, TH, Base, FakeOpener

ROUTINE = {"id": "r-1", "name": "Disk check",
           "schedule": {"kind": "cron", "expr": "0 7 * * *"}, "timezone": "Europe/Prague",
           "steps": [{"kind": "script", "cmd": "df -h", "timeout_s": 60, "secret": "drop me"},
                     {"kind": "ai", "engine": "qwen", "mode": "auto", "when": "on_fail",
                      "prompt_template": "explain {result}"}],
           "enabled": True, "overlap": "skip", "missed": "run_once", "notify": "push",
           "notify_on_change": True, "wake_pc": True,
           "caps": {"max_runs_per_day": 2, "ai_budget_per_week": 7},
           "version": 3, "pending_runs": 0, "warnings": ["step 0 cmd looks like a secret"],
           "last_run": "2026-12-18T06:00:00Z", "next_run": "2026-12-19T06:00:00Z",
           "last_status": "ok", "token": TOKEN, "extra": "drop me"}
FAILED = dict(ROUTINE, id="r-2", name="Backup " + TOKEN, last_status="failed")
RUN = {"id": "run-1", "routine_id": "r-1", "routine_name": "Disk check", "trigger": "manual",
       "started_at": "2026-12-18T06:00:00Z", "finished_at": "2026-12-18T06:00:05Z",
       "status": "failed", "summary": "fine " + TOKEN, "ai_turns": 1, "changed": True,
       "idempotency_key": "run-1",
       "steps": [{"index": 0, "kind": "script", "name": "disk", "status": "failed",
                  "exit_code": 1, "stdout_tail": "12 GB free", "detail": "exit 1",
                  "prompt": "never to phone", "secret": "drop"}],
       "token": TOKEN}
TEMPLATE = {"id": "morning-brief", "name": "Morning brief", "description": "Brief " + TOKEN,
            "routine": {"name": "Morning brief",
                        "schedule": {"kind": "preset", "preset": "weekdays", "time": "06:30"},
                        "timezone": "Europe/Prague", "enabled": False, "notify": "digest",
                        "steps": [{"kind": "script", "cmd": "Get-Date", "timeout_s": 60},
                                  {"kind": "ai", "engine": "qwen", "when": "on_change",
                                   "prompt_template": "summarize {result}"}]}}


def body(content, action, signed_content=None, key=None, mid=None, sig=True, base=None):
    """A routine mutation body; the signature covers signed_content (default: content)."""
    mid = mid or secrets.token_hex(8)
    ts = int(time.time())
    h = content_hash(signed_content if signed_content is not None else content)
    return dict(content, mutation_id=mid, ts=ts,
                sig=key.sign(f"desk-routine-{action}|{mid}|{ts}|{h}") if sig and key else "")


CREATE = {"name": "Disk check", "schedule": "0 7 * * *", "timezone": "Europe/Prague",
          "steps": [{"type": "script", "command": "df -h"}], "enabled": True}


class RoutineTiers(unittest.TestCase):
    def test_every_routine_action_is_tier_0_never_h(self):
        for a in ("create", "update", "delete", "run", "dry-run", "enable", "disable", "from-template"):
            self.assertEqual(tiers.routine_tier(a), "0", a)

    def test_unknown_action_fails_closed_h(self):
        for a in ("", "wipe", None, 0, "RUN"):
            self.assertEqual(tiers.routine_tier(a), "H", repr(a))


class RoutineReads(Base):
    def test_list_sanitized(self):
        op = FakeOpener((200, {"routines": [ROUTINE, dict(ROUTINE), {"id": "bad id!"}, "junk"]}))
        out = self.hub(op).routines()
        self.assertEqual([r["id"] for r in out["routines"]], ["r-1"])   # dup + bad id dropped
        r = out["routines"][0]
        self.assertEqual(r["schedule"], "0 7 * * *")          # daemon object -> display string
        self.assertEqual(r["steps"][0], {"type": "script", "kind": "script",
                                         "command": "df -h", "cmd": "df -h", "timeout_s": 60})
        self.assertEqual(r["steps"][1]["prompt"], "explain {result}")
        self.assertEqual(r["steps"][1]["prompt_template"], "explain {result}")
        self.assertEqual((r["enabled"], r["last_status"], r["notify"]), (True, "ok", "push"))
        self.assertEqual(r["caps"], {"max_runs_per_day": 2, "ai_budget_per_week": 7})
        self.assertEqual(r["warnings"], ["step 0 cmd looks like a secret"])
        self.assertEqual(out["notifications"], [])
        self.assertNotIn(TOKEN, json.dumps(out))
        self.assertNotIn("extra", r)
        self.assertEqual((op.calls[0]["method"], op.calls[0]["url"]),
                         ("GET", "http://127.0.0.1:17871/api/routines"))

    def test_list_without_routines_is_502(self):
        e = self.err(self.hub(FakeOpener((200, {"nope": []}))).routines)
        self.assertEqual((e.status, e.code), (502, "relay_bad_response"))

    def test_get_one_and_wrong_echo_502(self):
        out = self.hub(FakeOpener((200, {"routine": ROUTINE}))).routine("r-1")
        self.assertEqual(out["id"], "r-1")
        e = self.err(self.hub(FakeOpener((200, dict(ROUTINE, id="r-9")))).routine, "r-1")
        self.assertEqual(e.status, 502)

    def test_runs_sanitized(self):
        op = FakeOpener((200, {"runs": [RUN]}))
        out = self.hub(op).routine_runs("r-1")
        self.assertEqual(out["id"], "r-1")
        run = out["runs"][0]
        self.assertEqual((run["started"], run["finished"]),
                         ("2026-12-18T06:00:00Z", "2026-12-18T06:00:05Z"))
        self.assertEqual(run["steps"], [{"name": "disk", "status": "failed",
                                         "summary": "12 GB free", "error": "exit 1"}])
        self.assertNotIn("never to phone", json.dumps(out))
        self.assertNotIn("idempotency_key", json.dumps(out))
        self.assertNotIn(TOKEN, json.dumps(out))
        self.assertTrue(op.calls[0]["url"].endswith("/api/routines/r-1/runs"))

    def test_templates_disabled_default_kept(self):
        out = self.hub(FakeOpener((200, {"templates": [TEMPLATE]}))).routine_templates()
        t = out["templates"][0]
        self.assertEqual(t["id"], "morning-brief")
        self.assertIs(t["enabled"], False)
        self.assertEqual(t["schedule"], "weekdays 06:30")     # nested preset -> display
        self.assertEqual([x["type"] for x in t["steps"]], ["script", "ai"])
        self.assertEqual(t["steps"][1]["prompt"], "summarize {result}")
        self.assertNotIn(TOKEN, json.dumps(out))

    def test_daemon_404_passes_through(self):
        e = self.err(self.hub(FakeOpener((404, {"error": "not_found", "detail": "no routine"}))).routine, "r-1")
        self.assertEqual((e.status, e.code), (404, "not_found"))

    def test_bad_id_refused_before_relay(self):
        op = FakeOpener()
        e = self.err(self.hub(op).routine_runs, "../etc")
        self.assertEqual(e.status, 400)
        self.assertEqual(op.calls, [])


class RoutineMutations(Base):
    def test_create_no_fingerprint_forwards_only_content(self):
        op = FakeOpener((201, {"ok": True, "routine": ROUTINE,
                               "warnings": ["step 0 cmd looks like a secret"]}))
        status, r = self.hub(op).routine_create(TH, body(CREATE, "create"))
        self.assertEqual((status, r["id"]), (201, "r-1"))
        self.assertEqual(r["warnings"], ["step 0 cmd looks like a secret"])
        # Phone content translated to the daemon shape; no mutation_id/ts/sig forwarded.
        self.assertEqual(op.calls[0]["body"],
                         {"name": "Disk check", "schedule": {"kind": "cron", "expr": "0 7 * * *"},
                          "timezone": "Europe/Prague", "enabled": True,
                          "steps": [{"kind": "script", "cmd": "df -h"}]})
        self.assertEqual(op.calls[0]["method"], "POST")
        self.assertTrue(self.verifies and self.verifies[-1][1].get("tier") == "0")

    def test_create_signed_also_works_and_replays(self):
        op = FakeOpener((201, {"ok": True, "routine": ROUTINE, "warnings": []}))
        hub = self.hub(op)
        b = body(CREATE, "create", key=self.key, mid="mut-create-1")
        hub.routine_create(TH, b)
        status, r = hub.routine_create(TH, b)                  # same signed body: replay, no 2nd call
        self.assertTrue(r["deduped"])
        self.assertEqual(len(op.calls), 1)

    def test_mutation_id_reused_for_other_op_409(self):
        op = FakeOpener((201, {"ok": True, "routine": ROUTINE, "warnings": []}))
        hub = self.hub(op)
        hub.routine_create(TH, body(CREATE, "create", mid="mut-shared-1"))
        e = self.err(hub.routine_delete, TH, "r-1", body({}, "delete", {"routine_id": "r-1"}, mid="mut-shared-1"))
        self.assertEqual((e.status, e.code), (409, "mutation_id_reused"))

    def test_create_validation(self):
        hub = self.hub(FakeOpener())
        for bad in (dict(CREATE, extra=1), {k: v for k, v in CREATE.items() if k != "steps"},
                    dict(CREATE, steps=[]), dict(CREATE, steps=[{"type": "script"}]),
                    dict(CREATE, steps=[{"command": "x", "evil": 1}]),
                    dict(CREATE, enabled="yes"), dict(CREATE, name="  ")):
            e = self.err(hub.routine_create, TH, body(bad, "create"))
            self.assertEqual(e.status, 400, bad)

    def test_update_partial_and_echo_checked(self):
        op = FakeOpener((200, {"ok": True, "routine": ROUTINE}),
                        (200, {"ok": True, "routine": dict(ROUTINE, name="Renamed"), "warnings": []}))
        status, r = self.hub(op).routine_update(TH, "r-1", body({"name": "Renamed"}, "update"))
        self.assertEqual(r["name"], "Renamed")
        self.assertEqual(op.calls[0]["method"], "GET")         # daemon PUT is a full replace
        put = op.calls[1]
        self.assertEqual(put["method"], "PUT")
        self.assertEqual(put["body"]["name"], "Renamed")
        self.assertEqual(put["body"]["schedule"], {"kind": "cron", "expr": "0 7 * * *"})
        self.assertEqual(put["body"]["caps"], {"max_runs_per_day": 2, "ai_budget_per_week": 7})
        self.assertEqual(len(put["body"]["steps"]), 2)         # steps survive a rename
        self.assertNotIn("warnings", put["body"])
        e = self.err(self.hub(FakeOpener()).routine_update, TH, "r-1", body({}, "update"))
        self.assertEqual(e.status, 400)                        # nothing to update

    def test_delete(self):
        op = FakeOpener((200, {"ok": True}))
        status, r = self.hub(op).routine_delete(TH, "r-1", body({}, "delete", {"routine_id": "r-1"}))
        self.assertEqual(r, {"id": "r-1", "deleted": True})
        self.assertEqual(op.calls[0]["method"], "DELETE")
        self.assertIsNone(op.calls[0]["body"])

    def test_run_returns_run_and_dry_run_started(self):
        op = FakeOpener((202, {"ok": True, "run": RUN}), (200, {"ok": True, "run": RUN}))
        hub = self.hub(op)
        _, r = hub.routine_action(TH, "r-1", "run", body({}, "run", {"routine_id": "r-1", "action": "run"}))
        self.assertEqual(r["run"]["status"], "failed")
        self.assertNotIn(TOKEN, json.dumps(r))
        _, r = hub.routine_action(TH, "r-1", "dry-run",
                                  body({}, "dry-run", {"routine_id": "r-1", "action": "dry-run"}))
        self.assertEqual(r["run"]["started"], "2026-12-18T06:00:00Z")
        self.assertTrue(op.calls[1]["url"].endswith("/api/routines/r-1/dry-run"))

    def test_enable_disable_echo_must_match(self):
        op = FakeOpener((200, {"ok": True, "routine": dict(ROUTINE, enabled=False), "warnings": []}))
        _, r = self.hub(op).routine_action(TH, "r-1", "disable",
                                           body({}, "disable", {"routine_id": "r-1", "action": "disable"}))
        self.assertIs(r["enabled"], False)
        e = self.err(self.hub(FakeOpener(
            (200, {"ok": True, "routine": ROUTINE, "warnings": []}))).routine_action,
                     TH, "r-1", "disable", body({}, "disable", {"routine_id": "r-1", "action": "disable"}))
        self.assertEqual(e.status, 502)                        # daemon says still enabled: not confirmed

    def test_unknown_action_400(self):
        e = self.err(self.hub(FakeOpener()).routine_action, TH, "r-1", "wipe", body({}, "wipe"))
        self.assertEqual(e.status, 400)

    def test_from_template_defaults_not_invented(self):
        op = FakeOpener((201, {"ok": True, "routine": dict(ROUTINE, id="r-3", enabled=False),
                               "warnings": []}))
        _, r = self.hub(op).routine_from_template(TH, body({"template": "morning-brief"}, "from-template"))
        self.assertIs(r["enabled"], False)
        self.assertEqual(op.calls[0]["body"],
                         {"template_id": "morning-brief", "routine": {}})  # no enabled invented
        self.assertTrue(op.calls[0]["url"].endswith("/api/routines/from-template"))

    def test_from_template_unknown_404(self):
        e = self.err(self.hub(FakeOpener((404, {"error": "not_found"}))).routine_from_template,
                     TH, body({"template": "nope"}, "from-template"))
        self.assertEqual(e.status, 404)


class RoutineAlerts(Base):
    def test_failed_only_and_cached(self):
        op = FakeOpener((200, {"routines": [ROUTINE, FAILED]}))
        hub = self.hub(op)
        alerts = hub.routine_alerts()
        self.assertEqual([a["id"] for a in alerts], ["r-2"])
        self.assertNotIn(TOKEN, json.dumps(alerts))
        self.assertEqual(hub.routine_alerts(), alerts)         # cached: no second daemon call
        self.assertEqual(len(op.calls), 1)

    def test_dead_daemon_yields_empty_never_raises(self):
        import urllib.error
        hub = self.hub(FakeOpener((503, {"error": "x"})))
        self.assertEqual(hub.routine_alerts(), [])
        hub2 = self.hub(FakeOpener(), MCDESK_URL="", MCDESK_TOKEN="")
        self.assertEqual(hub2.routine_alerts(), [])




class ScheduleTranslation(unittest.TestCase):
    def test_display_forms_round_trip(self):
        from desk_hub import DeskHub
        for text, daemon in [
                ("0 7 * * *", {"kind": "cron", "expr": "0 7 * * *"}),
                ("weekdays 06:30", {"kind": "preset", "preset": "weekdays", "time": "06:30"}),
                ("weekly mon 08:00", {"kind": "preset", "preset": "weekly", "day": "mon", "time": "08:00"}),
                ("hourly", {"kind": "preset", "preset": "hourly"}),
                ("once 2027-01-05T06:30", {"kind": "once", "at": "2027-01-05T06:30"})]:
            self.assertEqual(DeskHub._daemon_schedule(text), daemon, text)
            self.assertEqual(DeskHub._phone_schedule(daemon),
                             text if not text.startswith("0 ") else "0 7 * * *", text)

    def test_bad_schedule_refused(self):
        from desk_hub import DeskHub
        for bad in ("", "every day", "daily", "0 7 * *", "weekly 08:00"):
            with self.assertRaises(NeedsError):
                DeskHub._daemon_schedule(bad)


if __name__ == "__main__":
    unittest.main()
