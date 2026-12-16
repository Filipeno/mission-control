import copy
import sys
import unittest
from datetime import datetime
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import usage_hub as uh

SID1 = "local_0fa0f2e7-2ebe-4839-bbed-ad5a003b81ad"
SID2 = "local_11f37974-5e53-4108-84b9-f7b22640274a"
NOON = datetime(2026, 12, 16, 12, 0, 0).timestamp()


def snap(**over):
    """A snapshot as mc_usage.py sends it (times in unix seconds). A realistic fixture, used only by tests."""
    d = {"exists": True, "updated": NOON - 30,
         "limits": {"five_hour_pct": 40, "seven_day_pct": 30, "five_hour_resets": NOON + 7200, "seven_day_resets": NOON + 5 * 86400},
         "sessions": [
             {"id": SID1, "title": "Slime Keepers", "cwd": "D:\\projekty\\roblox-game", "model": "claude-opus-4-7", "context_pct": 46.0, "turns": 80,
              "opus": True, "flags": [], "suggest": "none", "updated": NOON - 10},
             {"id": SID2, "title": "Mission Control", "cwd": "D:\\projekty\\mission-control", "model": "claude-sonnet-5-5", "context_pct": 12,
              "turns": 4, "opus": False, "flags": [], "suggest": "none", "updated": NOON - 10}],
         "settings": {"auto_handoff": False, "ctx_warn_pct": 40, "opus_block": True, "opus_allowed_sessions": [],
                      "limit_warn_5h": 70, "limit_warn_7d": 80},
         "connectors": {"always_on": ["Gmail"], "catalog": [
             {"name": "Notion", "id": "notion", "tools": 52, "group": "docs", "blurb": "pages", "default_on": False},
             {"name": "Gmail", "id": "gmail", "tools": 18, "group": "mail", "blurb": "mail", "default_on": True}]},
         "events": []}
    d.update(over)
    return d


class Claude:
    def __init__(self):
        self.items, self.verified, self.fail = [], [], None

    def enqueue(self, x):
        self.items.append(x)

    def verify(self, token_hash, msg, sig, ts, tier="H"):
        if self.fail:
            raise PermissionError(self.fail)
        self.verified.append((token_hash, msg, sig, ts, tier))


class Sessions:
    def __init__(self):
        self.typed, self.live = [], {SID1: {"id": "real-1", "local": SID1}, SID2: {"id": "real-2", "local": SID2}}

    def find_live(self, uid):
        return self.live.get(uid)

    def type_text(self, sid, text, kind="message"):
        self.typed.append((sid, text, kind))
        return {"ok": True, "key": "k1"}


class Clock:
    t = NOON

    def __call__(self):
        return self.t


class Hub(unittest.TestCase):
    def setUp(self):
        self.store, self.pushed, self.logs = {}, [], []
        self.c, self.s, self.clock = Claude(), Sessions(), Clock()
        self.clock.t = NOON
        self.make()

    def make(self):
        self.h = uh.UsageHub(lambda n, default=None: copy.deepcopy(self.store.get(n, default)),
                             lambda n, v: self.store.__setitem__(n, copy.deepcopy(v)),
                             self.pushed.append, self.c, self.s, lambda k, t: self.logs.append((k, t)), self.clock)

    def feed(self, **over):
        self.h.on_snapshot(snap(**over))

    def flagged(self, ctx=True, opus=False, limit_high=False):
        s = snap()
        fl = (["context_high"] if ctx else []) + (["opus"] if opus else []) + (["limit_high"] if limit_high else [])
        s["sessions"][0]["flags"] = fl
        return s["sessions"]


class CleanTests(unittest.TestCase):
    def test_missing_guard(self):
        self.assertEqual(uh.clean_snapshot({"exists": False, "at": 1}), {"exists": False, "detail": ""})
        self.assertIsNone(uh.clean_snapshot([1]))

    def test_unsafe_ids_and_connectors_dropped(self):
        s = snap()
        s["sessions"].append({"id": "../../etc", "title": "x"})
        s["connectors"]["catalog"].append({"name": "bad\nname", "tools": 1})
        out = uh.clean_snapshot(s)
        self.assertEqual([x["id"] for x in out["sessions"]], [SID1, SID2])
        self.assertEqual([c["name"] for c in out["connectors"]["catalog"]], ["Notion", "Gmail"])

    def test_settings_defaults_and_bounds(self):
        self.assertEqual(uh.clean_settings({"ctx_warn_pct": 500})["ctx_warn_pct"], 40)
        self.assertEqual(uh.clean_settings({"ctx_warn_pct": 35.4})["ctx_warn_pct"], 35)
        self.assertEqual(uh.clean_settings(None)["limit_warn_7d"], 80)

    def test_patch_validation(self):
        self.assertEqual(uh.clean_patch({"auto_handoff": True, "ctx_warn_pct": 30}), {"auto_handoff": True, "ctx_warn_pct": 30})
        for bad in ({}, [], {"ctx_warn_pct": 0}, {"ctx_warn_pct": "x"}, {"auto_handoff": "yes"}, {"opus_allowed_sessions": []}, {"limits": 1}):
            with self.assertRaises(ValueError, msg=str(bad)):
                uh.clean_patch(bad)

    def test_saved_today(self):
        ev = [{"at": NOON - 100, "kind": "handoff"}, {"at": NOON - 200, "kind": "block"}, {"at": NOON - 300, "kind": "block"},
              {"at": NOON - 3 * 86400, "kind": "handoff"}, {"at": NOON - 50, "kind": "warn"}]
        self.assertEqual(uh.saved_today(ev, NOON), {"handoffs": 1, "blocked": 2})


class ViewTests(Hub):
    def test_no_snapshot(self):
        v = self.h.view()
        self.assertFalse(v["exists"])
        self.assertEqual(v["saved_today"], {"handoffs": 0, "blocked": 0})

    def test_view_marks_heavy_on_and_can_message(self):
        self.s.live.pop(SID2)
        self.feed()
        v = self.h.view()
        cat = {c["name"]: c for c in v["connectors"]["catalog"]}
        self.assertTrue(cat["Notion"]["heavy"])
        self.assertFalse(cat["Notion"]["on"])
        self.assertTrue(cat["Gmail"]["on"])
        self.assertFalse(cat["Gmail"]["heavy"])
        by = {x["id"]: x for x in v["sessions"]}
        self.assertTrue(by[SID1]["can_message"])
        self.assertFalse(by[SID2]["can_message"])
        self.assertTrue(v["live"])
        self.clock.t += 500
        self.assertFalse(self.h.view()["live"])

    def test_events_newest_first_and_tally(self):
        ev = [{"at": NOON - 300, "session": SID1, "kind": "block", "text": "a"}, {"at": NOON - 100, "session": SID2, "kind": "handoff", "text": "b"}]
        self.feed(events=ev)
        v = self.h.view()
        self.assertEqual([e["text"] for e in v["events"]], ["b", "a"])
        self.assertEqual(v["saved_today"], {"handoffs": 1, "blocked": 1})

    def test_watching(self):
        self.assertFalse(self.h.watching())
        self.h.view()
        self.assertTrue(self.h.watching())
        self.clock.t += 21
        self.assertFalse(self.h.watching())


class NotifyTests(Hub):
    def test_new_flag_notifies_once(self):
        self.feed()
        self.assertEqual(self.pushed, [])
        s = self.flagged()
        self.feed(sessions=s)
        self.assertEqual(len(self.pushed), 1)
        n = self.pushed[0]
        self.assertEqual((n["kind"], n["cat"], n["tab"]), ("usage-warn", "system", 5))
        self.assertIn("Slime Keepers", n["body"])
        self.assertIn("46%", n["body"])
        self.feed(sessions=s)
        self.clock.t += 60
        self.feed(sessions=s)
        self.assertEqual(len(self.pushed), 1)                        # still on: no second one

    def test_reappearing_within_30_min_is_silent_then_notifies(self):
        s = self.flagged()
        self.feed(sessions=s)
        self.clock.t += 120
        self.feed()                                                  # flag cleared (handed off)
        self.clock.t += 120
        self.feed(sessions=s)                                        # back after 4 min
        self.assertEqual(len(self.pushed), 1)
        self.feed()
        self.clock.t += 31 * 60
        self.feed(sessions=s)                                        # back after > 30 min
        self.assertEqual(len(self.pushed), 2)

    def test_each_flag_and_chat_has_its_own_slot(self):
        s = self.flagged(ctx=True, opus=True)
        s[1]["flags"] = ["context_high"]
        self.feed(sessions=s)
        self.assertEqual(len(self.pushed), 3)

    def test_limits_use_settings_thresholds(self):
        lim = {"five_hour_pct": 69, "seven_day_pct": 79, "five_hour_resets": NOON + 1, "seven_day_resets": NOON + 2}
        self.feed(limits=lim)
        self.assertEqual(self.pushed, [])
        self.feed(limits=dict(lim, five_hour_pct=70))
        self.assertEqual([n["title"] for n in self.pushed], ["Claude limit"])
        self.assertIn("5-hour limit at 70%", self.pushed[0]["body"])
        self.feed(limits=dict(lim, five_hour_pct=70, seven_day_pct=85))
        self.assertEqual(len(self.pushed), 2)
        st = snap()["settings"]
        self.feed(limits=dict(lim, five_hour_pct=50), settings=dict(st, limit_warn_5h=50))      # threshold now equals 5h: still on
        self.assertEqual(len(self.pushed), 2)                       # 5h stays on: nothing new
        self.assertIn("Weekly", self.pushed[1]["body"])

    def test_blocked_opus_event_notifies_once_and_is_not_replayed(self):
        ev = [{"at": NOON - 20, "session": SID1, "kind": "block", "text": "Opus turn blocked"}]
        self.feed(events=ev)
        self.assertEqual([n["title"] for n in self.pushed], ["Opus turn blocked"])
        self.feed(events=ev)
        self.assertEqual(len(self.pushed), 1)
        old = [{"at": NOON - 3 * 3600, "session": SID2, "kind": "block", "text": "old"}]
        self.feed(events=old)
        self.assertEqual(len(self.pushed), 1)                       # too old to be news

    def test_restart_does_not_respam(self):
        s = self.flagged()
        self.feed(sessions=s)
        self.assertEqual(len(self.pushed), 1)
        self.make()                                                  # Pi restarts: state comes from disk
        self.clock.t += 600
        self.feed(sessions=s)
        self.assertEqual(len(self.pushed), 1)

    def test_missing_guard_does_not_clear_flags(self):
        s = self.flagged()
        self.feed(sessions=s)
        self.h.on_snapshot({"exists": False})
        self.feed(sessions=s)
        self.assertEqual(len(self.pushed), 1)


class SettingsTests(Hub):
    def test_queue_and_optimistic_view(self):
        self.feed()
        self.h.request_settings({"ctx_warn_pct": 30, "auto_handoff": True})
        it = self.c.items[0]
        self.assertEqual((it["kind"], it["patch"]), ("usage-settings", {"ctx_warn_pct": 30, "auto_handoff": True}))
        self.assertTrue(it["key"].startswith("usage-set-"))
        v = self.h.view()
        self.assertEqual(v["settings"]["ctx_warn_pct"], 30)
        self.assertEqual(v["change"]["state"], "requested")
        self.h.on_result({"key": it["key"], "ok": True, "detail": ""})
        self.assertEqual(self.h.view()["change"]["state"], "done")

    def test_failed_and_timeout(self):
        self.feed()
        self.h.request_settings({"opus_block": False})
        self.h.on_result({"key": self.c.items[0]["key"], "ok": False, "detail": "file locked"})
        self.assertEqual(self.h.view()["change"]["state"], "failed")
        self.h.request_settings({"opus_block": True})
        self.clock.t += 130
        self.assertEqual(self.h.view()["change"]["state"], "failed")

    def test_rejects_bad_and_unreported(self):
        with self.assertRaises(LookupError):
            self.h.request_settings({"auto_handoff": True})            # no snapshot yet
        self.feed()
        with self.assertRaises(ValueError):
            self.h.request_settings({"opus_allowed_sessions": [SID1]})  # only via the allow action
        self.assertEqual(self.c.items, [])


class ActionTests(Hub):
    def act(self, **d):
        return self.h.request_action("th", dict({"ts": 1700000000, "sig": "SIG"}, **d))

    def test_handoff_types_message_after_signature(self):
        self.feed()
        r = self.act(action="handoff", session=SID1)
        self.assertTrue(r["ok"])
        self.assertEqual(self.c.verified, [("th", f"usage|handoff|{SID1}||1700000000", "SIG", 1700000000, "M")])
        sid, text, kind = self.s.typed[0]
        self.assertEqual(sid, "real-1")
        self.assertTrue(text.startswith("Mission Control: run the handoff skill now"))

    def test_switch_and_connectors(self):
        self.feed()
        self.act(action="switch_model", session=SID1)
        self.assertIn("Mission Control: switch this chat to Sonnet low", self.s.typed[-1][1])
        self.act(action="connector_on", session=SID2, connector="Notion")
        self.assertEqual(self.s.typed[-1][1].split(" (Sent")[0], "Mission Control: turn on connector Notion for this chat.")
        self.assertEqual(self.c.verified[-1][1], f"usage|connector_on|{SID2}|Notion|1700000000")
        self.act(action="connector_off", session=SID2, connector="Gmail")
        self.assertIn("turn off connector Gmail", self.s.typed[-1][1])

    def test_whitelist(self):
        self.feed()
        for d in (dict(action="rm", session=SID1), dict(action="handoff", session="local_ffffffff-0000"),
                  dict(action="connector_on", session=SID1, connector="Notion; rm -rf"), dict(action="connector_on", session=SID1),
                  dict(action="handoff", session=SID1, connector="Notion")):
            with self.assertRaises((ValueError, LookupError), msg=str(d)):
                self.act(**d)
        self.assertEqual(self.s.typed, [])
        self.assertEqual(self.c.verified, [])

    def test_bad_signature_types_nothing(self):
        self.feed()
        self.c.fail = "bad signature"
        with self.assertRaises(PermissionError):
            self.act(action="handoff", session=SID1)
        self.assertEqual(self.s.typed, [])

    def test_session_not_typeable(self):
        self.feed()
        self.s.live.pop(SID1)
        with self.assertRaises(LookupError):
            self.act(action="handoff", session=SID1)
        self.assertEqual(self.c.verified, [])                          # nothing was spent

    def test_allow_and_block_opus_use_settings_route_without_signature(self):
        self.feed()
        self.act(action="allow_opus", session=SID1)
        self.assertEqual(self.c.items[-1]["patch"], {"opus_allowed_add": [SID1]})
        self.assertEqual(self.h.view()["sessions"][0]["opus_allowed"], True)
        self.act(action="block_opus", session=SID1)
        self.assertEqual(self.c.items[-1]["patch"], {"opus_allowed_remove": [SID1]})
        self.assertFalse(self.h.view()["sessions"][0]["opus_allowed"])
        self.assertEqual(self.c.verified, [])
        self.assertEqual(self.s.typed, [])

    def test_no_guard_yet(self):
        with self.assertRaises(LookupError):
            self.act(action="handoff", session=SID1)


if __name__ == "__main__":
    unittest.main()
