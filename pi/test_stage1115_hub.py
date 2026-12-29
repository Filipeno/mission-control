"""Stage11/15 relay vs fake mc-desk opener (reuses extras test harness)."""
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from test_extras_hub import TOKEN, hub
from needs_hub import NeedsError
from palette_artifacts_hub import NAV_ACTIONS


ADVISOR = {
    "ok": True,
    "projects": [{"name": "mc-desk", "path": "D:/projekty/mc-desk", "has_extension": True,
                  "secret": "drop"},
                 {"name": "../evil", "path": "/x", "has_extension": False}],
    "suggestions": [
        {"id": "sug-1", "project": "mc-desk", "kind": "script", "title": "Cache quota",
         "reason": "saves calls " + TOKEN, "expected_saving": "~10 calls/day",
         "status": "proposed", "source": "scan", "argv": ["rm"]},
        {"id": "bad id!", "title": "drop"}],
    "whatsnew": {"due": True, "last_scan": "2026-12-19T08:00:00Z",
                 "items": [{"title": "New model", "token": TOKEN}, "plain item", 42]},
    "applied": [{"id": "sug-0", "title": "Old win", "status": "applied"}],
}

EXTENSIONS = {
    "ok": True,
    "extensions": [
        {"project": "mc-desk", "name": "quota-ext", "version": "1.2",
         "tools": [{"name": "quota.check", "description": "Check " + TOKEN},
                   {"name": "bad tool!", "description": "drop"}],
         "panels": [{"title": "Quota", "api_key": TOKEN}],
         "connectors": ["gmail"], "checks": [{"name": "lint", "pass": True}],
         "error": ""},
        {"name": "bad name!", "tools": []}],
    "promotions": [{"title": "Promote quota-ext", "secret": "drop"}],
}


class Stage1115HubTest(unittest.TestCase):
    def test_caps_and_nav(self):
        # mcpi.py needs fastapi (absent in the VM), so caps are checked
        # at source level; the route bodies themselves are hub-tested.
        src = (Path(__file__).resolve().parent / "mcpi.py").read_text(encoding="utf-8")
        self.assertIn('"brainstorm", "devicelab", "advisor", "extensions"', src)
        for route in ('"/api/advisor"', '"/api/advisor/scan"', '"/api/advisor/apply"',
                      '"/api/advisor/undo"', '"/api/extensions"', '"/api/extensions/run"'):
            self.assertIn(route, src)
        for action in ("open_advisor", "open_extensions"):
            self.assertIn(action, NAV_ACTIONS)

    def test_advisor_sanitised(self):
        h, _ = hub({"/api/advisor": ADVISOR})
        out = h.advisor()
        self.assertTrue(out["ok"])
        self.assertEqual([p["name"] for p in out["projects"]], ["mc-desk"])
        self.assertNotIn("secret", out["projects"][0])
        self.assertEqual(len(out["suggestions"]), 1)
        sugg = out["suggestions"][0]
        self.assertNotIn(TOKEN, sugg["reason"])
        self.assertNotIn("argv", sugg)
        self.assertEqual(sugg["expected_saving"], "~10 calls/day")
        self.assertIs(sugg["can_apply"], False)          # no apply files: the phone offers no "Do it"
        files = {"id": "sug-2", "title": "t", "status": "open", "apply": {"files": [{"path": "a", "content": "b"}]}}
        h, _ = hub({"/api/advisor": {"suggestions": [files]}})
        self.assertIs(h.advisor()["suggestions"][0]["can_apply"], True)
        self.assertNotIn("apply", h.advisor()["suggestions"][0])
        self.assertTrue(out["whatsnew"]["due"])
        self.assertEqual(len(out["whatsnew"]["items"]), 2)
        self.assertNotIn("token", out["whatsnew"]["items"][0])
        self.assertEqual(out["applied"][0]["id"], "sug-0")

    def test_advisor_actions_relay_shape(self):
        h, opener = hub({
            "/api/advisor/scan": ADVISOR,
            "/api/advisor/apply": {"ok": True, "status": "applied",
                                   "suggestion": {"id": "sug-1", "title": "Cache quota",
                                                  "status": "applied"}},
            "/api/advisor/undo": {"ok": True, "status": "proposed"},
            "/api/advisor/dismiss": {"ok": True, "status": "dismissed"}})
        out = h.advisor_scan({"project": "mc-desk"})
        self.assertEqual(out["project"], "mc-desk")
        self.assertEqual(len(out["suggestions"]), 1)
        self.assertEqual(h.advisor_apply({"id": "sug-1"})["status"], "applied")
        self.assertEqual(h.advisor_undo({"id": "sug-1"})["status"], "proposed")
        self.assertEqual(h.advisor_dismiss({"id": "sug-1"})["status"], "dismissed")
        self.assertEqual(opener.calls[0], ("POST", "/api/advisor/scan", {"project": "mc-desk"}))
        self.assertEqual(opener.calls[1], ("POST", "/api/advisor/apply", {"id": "sug-1"}))

    def test_extensions_sanitised_and_run(self):
        h, opener = hub({
            "/api/extensions?project=mc-desk": EXTENSIONS,
            "/api/extensions/run": {"ok": True, "output": "done " + TOKEN, "exit_code": 0}})
        out = h.extensions("mc-desk")
        self.assertEqual(len(out["extensions"]), 1)
        ext = out["extensions"][0]
        self.assertEqual([t["name"] for t in ext["tools"]], ["quota.check"])
        self.assertNotIn(TOKEN, ext["tools"][0]["description"])
        self.assertNotIn("api_key", ext["panels"][0])
        self.assertEqual(ext["connectors"], ["gmail"])
        self.assertNotIn("secret", out["promotions"][0])
        run = h.extensions_run({"project": "mc-desk", "tool": "quota.check",
                                "args": ["--fast", 3, True]})
        self.assertTrue(run["ok"])
        self.assertNotIn(TOKEN, run["output"])
        self.assertEqual(run["exit_code"], 0)
        self.assertEqual(opener.calls[-1],
                         ("POST", "/api/extensions/run",
                          {"project": "mc-desk", "tool": "quota.check",
                           "args": ["--fast", 3, True]}))

    def test_extensions_from_the_daemon_shape(self):
        h, _ = hub({"/api/extensions?project=roblox-game": {"ok": True, "extension": None, "extensions": [
            {"project": "roblox-game", "loaded": True,
             "manifest": {"name": "roblox", "tools": [{"name": "roblox.test_publish", "argv": ["python", "publish.py", "--test"]}],
                          "panels": [{"id": "p", "title": "Test game", "data": {"publishes to": "test only"}, "html": "<b>x</b>"}]},
             "last": [{"tool": "roblox.test_publish", "exit_code": 0, "at": "2026-12-29T10:00:00Z", "output": "ok " + TOKEN}]}]}})
        ext = h.extensions("roblox-game")["extensions"][0]
        self.assertEqual(ext["tools"][0]["command"], "python publish.py --test")
        self.assertEqual(ext["panels"][0]["title"], "Test game")
        self.assertEqual(ext["panels"][0]["lines"], ["publishes to: test only"])
        self.assertNotIn("html", ext["panels"][0])
        self.assertEqual(ext["last"][0]["exit_code"], 0)
        self.assertNotIn(TOKEN, ext["last"][0]["output"])

    def test_bad_args_refused_before_relay(self):
        h, opener = hub({})
        bad = [
            lambda: h.advisor_scan({"project": "../etc"}),
            lambda: h.advisor_scan({"project": "a/b"}),
            lambda: h.advisor_scan({"project": "mc-desk", "argv": ["rm"]}),
            lambda: h.advisor_scan({}),
            lambda: h.advisor_apply({"id": "bad id!"}),
            lambda: h.advisor_undo({"id": "sug-1", "force": True}),
            lambda: h.advisor_dismiss({"id": ".."}),
            lambda: h.extensions("../etc"),
            lambda: h.extensions_run({"project": "mc-desk", "tool": "bad tool!"}),
            lambda: h.extensions_run({"project": "mc-desk", "tool": "t", "args": [{"x": 1}]}),
            lambda: h.extensions_run({"project": "mc-desk", "tool": "t",
                                      "args": ["x"] * 21}),
            lambda: h.extensions_run({"project": "mc-desk", "tool": "t",
                                      "args": ["x" * 501]}),
            lambda: h.extensions_run({"project": "mc-desk", "tool": "t", "shell": "rm"}),
        ]
        for call in bad:
            with self.assertRaises(NeedsError):
                call()
        self.assertEqual(opener.calls, [])


if __name__ == "__main__":
    unittest.main()
