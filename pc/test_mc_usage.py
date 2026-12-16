import json
import os
import sys
import tempfile
import time
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import mc_usage as m

# A realistic usage-guard.json (the guard itself is built elsewhere; this fixture is used only by tests).
SID1 = "0fa0f2e7-2ebe-4839-bbed-ad5a003b81ad"
SID2 = "11f37974-5e53-4108-84b9-f7b22640274a"
FIXTURE = {
    "updated": "2026-12-16T09:30:00Z",
    "limits": {"five_hour_pct": 72, "seven_day_pct": 41, "five_hour_resets": 1797500000, "seven_day_resets": "2026-12-20T05:00:00+00:00"},
    "sessions": [
        {"id": SID1, "title": "Slime Keepers week 7", "cwd": "D:\\projekty\\roblox-game", "model": "claude-opus-4-7", "context_pct": 46.5,
         "turns": 88, "opus": True, "flags": ["context_high", "opus"], "suggest": "handoff", "updated": "2026-12-16T09:29:30Z"},
        {"id": SID2, "title": "Mission Control", "cwd": "D:\\projekty\\mission-control", "model": "claude-sonnet-5-5", "context_pct": 12,
         "turns": 9, "opus": False, "flags": [], "suggest": "none", "updated": "2026-12-16T09:29:00.123456789Z"},
    ],
    "settings": {"auto_handoff": False, "ctx_warn_pct": 40, "opus_block": True, "opus_allowed_sessions": [],
                 "limit_warn_5h": 70, "limit_warn_7d": 80, "future_key": {"keep": "me"}},
    "connectors": {"always_on": ["Gmail"], "catalog": [
        {"name": "Notion", "id": "notion", "tools": 52, "group": "docs", "blurb": "Notion pages", "default_on": False},
        {"name": "Gmail", "id": "gmail", "tools": 18, "group": "mail", "blurb": "Mail", "default_on": True}]},
    "events": [{"at": "2026-12-16T08:00:00Z", "session": SID1, "kind": "warn", "text": "context 41%"},
               {"at": "2026-12-16T08:30:00Z", "session": SID2, "kind": "handoff", "text": "handoff done"}],
    "unknown_top_level": [1, 2, 3],
}


def write_fixture(d, data=None):
    p = Path(d) / "usage-guard.json"
    p.write_text(json.dumps(FIXTURE if data is None else data, indent=2), encoding="utf-8")
    return p


class TimeTests(unittest.TestCase):
    def test_iso_z_offset_and_fraction(self):
        self.assertEqual(m.to_epoch("2026-12-16T09:30:00Z"), 1797413400.0)
        self.assertEqual(m.to_epoch("2026-12-16T10:30:00+01:00"), 1797413400.0)
        self.assertAlmostEqual(m.to_epoch("2026-12-16T09:30:00.123456789Z"), 1797413400.123456, places=3)

    def test_numbers(self):
        self.assertEqual(m.to_epoch(1797413400), 1797413400.0)
        self.assertEqual(m.to_epoch(1797413400000), 1797413400.0)       # milliseconds
        self.assertEqual(m.to_epoch("1797413400"), 1797413400.0)

    def test_bad(self):
        for v in (None, "", "nope", True, 0, -5, float("nan"), [], {}):
            self.assertIsNone(m.to_epoch(v), v)


class SnapshotTests(unittest.TestCase):
    def test_missing_file(self):
        with tempfile.TemporaryDirectory() as d:
            s = m.snapshot(Path(d) / "usage-guard.json", now=5)
        self.assertEqual(s, {"exists": False, "at": 5})

    def test_unreadable_file(self):
        with tempfile.TemporaryDirectory() as d:
            p = Path(d) / "usage-guard.json"
            p.write_text("{not json", encoding="utf-8")
            s = m.snapshot(p, now=5)
        self.assertFalse(s["exists"])
        self.assertIn("not readable", s["detail"])

    def test_snapshot_converts_times(self):
        with tempfile.TemporaryDirectory() as d:
            s = m.snapshot(write_fixture(d), now=100)
        self.assertTrue(s["exists"])
        self.assertEqual(s["updated"], 1797413400.0)
        self.assertEqual(s["limits"]["five_hour_pct"], 72.0)
        self.assertEqual(s["limits"]["seven_day_resets"], m.to_epoch("2026-12-20T05:00:00+00:00"))
        self.assertEqual(s["sessions"][0]["id"], SID1)
        self.assertTrue(s["sessions"][0]["opus"])
        self.assertEqual(s["sessions"][0]["flags"], ["context_high", "opus"])
        self.assertEqual(s["events"][0]["at"], m.to_epoch("2026-12-16T08:00:00Z"))
        self.assertEqual(s["connectors"]["catalog"][0]["tools"], 52)
        self.assertNotIn("future_key", s["settings"])                  # only the six known settings travel
        json.dumps(s)

    def test_junk_is_dropped(self):
        bad = {"limits": "x", "sessions": ["a", {"id": 5}, {"id": "ok-session-1", "context_pct": "high", "flags": "x"}],
               "settings": {"ctx_warn_pct": 500, "auto_handoff": "yes"}, "connectors": [], "events": [{"at": "bad"}, 3]}
        s = m.clean_snapshot(bad, mtime=7, now=1)
        self.assertEqual([x["id"] for x in s["sessions"]], ["ok-session-1"])
        self.assertIsNone(s["sessions"][0]["context_pct"])
        self.assertEqual(s["settings"], {})
        self.assertEqual(s["events"], [])
        self.assertEqual(s["updated"], 7)                              # no usable "updated": the file time
        self.assertIsNone(m.clean_snapshot([1], 1, 1))


class SettingsWriteTests(unittest.TestCase):
    def setUp(self):
        self.td = tempfile.TemporaryDirectory()
        self.p = write_fixture(self.td.name)

    def tearDown(self):
        self.td.cleanup()

    def read(self):
        return json.loads(self.p.read_text(encoding="utf-8"))

    def test_only_settings_change(self):
        before = self.read()
        out = m.apply_settings({"auto_handoff": True, "ctx_warn_pct": 35, "limit_warn_5h": 60}, self.p)
        after = self.read()
        self.assertEqual(out["auto_handoff"], True)
        self.assertEqual(after["settings"]["ctx_warn_pct"], 35)
        self.assertEqual(after["settings"]["limit_warn_5h"], 60)
        self.assertEqual(after["settings"]["future_key"], {"keep": "me"})        # unknown settings key kept
        self.assertEqual(after["settings"]["opus_block"], True)                  # untouched setting kept
        for k in before:
            if k != "settings":
                self.assertEqual(after[k], before[k], k)                           # every other key identical

    def test_no_temp_files_left(self):
        m.apply_settings({"opus_block": False}, self.p)
        self.assertEqual(sorted(x.name for x in Path(self.td.name).iterdir()), ["usage-guard.json"])

    def test_opus_allowed_add_remove(self):
        m.apply_settings({"opus_allowed_add": [SID1]}, self.p)
        self.assertEqual(self.read()["settings"]["opus_allowed_sessions"], [SID1])
        m.apply_settings({"opus_allowed_add": [SID1, SID2]}, self.p)
        self.assertEqual(self.read()["settings"]["opus_allowed_sessions"], [SID1, SID2])      # no duplicate
        m.apply_settings({"opus_allowed_remove": [SID1]}, self.p)
        self.assertEqual(self.read()["settings"]["opus_allowed_sessions"], [SID2])
        m.apply_settings({"opus_allowed_sessions": []}, self.p)
        self.assertEqual(self.read()["settings"]["opus_allowed_sessions"], [])

    def test_rejects_bad_patches_and_leaves_file(self):
        before = self.p.read_text(encoding="utf-8")
        for bad in ({}, {"ctx_warn_pct": 0}, {"ctx_warn_pct": 101}, {"ctx_warn_pct": "40"}, {"auto_handoff": 1}, {"limits": {}},
                    {"sessions": []}, {"opus_allowed_sessions": ["../x"]}, {"opus_allowed_add": "abc"}, {"opus_block": True, "events": []}, [1]):
            with self.assertRaises(ValueError, msg=str(bad)):
                m.apply_settings(bad, self.p)
        self.assertEqual(self.p.read_text(encoding="utf-8"), before)

    def test_missing_file_is_an_error_not_created(self):
        p = Path(self.td.name) / "other.json"
        with self.assertRaises(ValueError):
            m.apply_settings({"opus_block": True}, p)
        self.assertFalse(p.exists())

    def test_settings_object_missing_is_created_inside_existing_file(self):
        d = {k: v for k, v in FIXTURE.items() if k != "settings"}
        write_fixture(self.td.name, d)
        m.apply_settings({"auto_handoff": True}, self.p)
        self.assertEqual(self.read()["settings"], {"auto_handoff": True})
        self.assertEqual(self.read()["limits"], FIXTURE["limits"])

    def test_cli_settings_write(self):
        os.environ["MC_USAGE_FILE"] = str(self.p)
        os.environ["MC_ITEM"] = json.dumps({"ctx_warn_pct": 25})
        try:
            import io, contextlib
            buf = io.StringIO()
            with contextlib.redirect_stdout(buf):
                m.main(["x", "settings-write"])
            r = json.loads(buf.getvalue())
            self.assertTrue(r["ok"])
            self.assertEqual(self.read()["settings"]["ctx_warn_pct"], 25)
            os.environ["MC_ITEM"] = "{bad"
            buf = io.StringIO()
            with contextlib.redirect_stdout(buf):
                m.main(["x", "settings-write"])
            self.assertFalse(json.loads(buf.getvalue())["ok"])
        finally:
            os.environ.pop("MC_USAGE_FILE", None)
            os.environ.pop("MC_ITEM", None)


if __name__ == "__main__":
    unittest.main()
