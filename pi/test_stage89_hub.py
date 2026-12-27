"""Stage8/9 relay vs fake mc-desk opener (reuses extras test harness)."""
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from test_extras_hub import hub
from needs_hub import NeedsError


class Stage89HubTest(unittest.TestCase):
    def test_brainstorm_sanitised(self):
        h, _ = hub({"/api/brainstorm": {"sessions": [
            {"id": "bs-1", "title": "idea", "stage": "drafting",
             "participants": [{"name": "claude"}], "entries": [{}, {}], "plan": ""},
            {"id": "bad id!", "stage": "drafting"}]}})
        out = h.brainstorm()
        self.assertEqual(len(out["sessions"]), 1)
        self.assertEqual(out["sessions"][0]["entries"], 2)

    def test_devicelab_and_guards(self):
        h, _ = hub({"/api/devicelab": {"killed": True, "emulator_avd": "Medium_Phone_API_37.0",
                                       "companion": "unavailable: companion_not_built",
                                       "inventory": {"devices": [
                                           {"serial": "USB123", "state": "device",
                                            "transport": "usb", "model": "Phone"}]}}})
        out = h.devicelab()
        self.assertTrue(out["killed"])
        self.assertEqual(out["devices"][0]["serial"], "USB123")
        self.assertTrue(out["devices_known"])
        with self.assertRaises(NeedsError):
            h.devicelab_act({"verb": "install", "apk": "/x.apk"})
        with self.assertRaises(NeedsError):
            h.brainstorm_create({"idea": "x", "argv": ["rm"]})
        with self.assertRaises(NeedsError):
            h.brainstorm_advance({"id": "bs-1", "to": "intake"})

    def test_devicelab_says_when_the_list_is_unknown(self):
        for reply, known in (({"inventory": {"devices": []}}, True),
                             ({"inventory": {"devices": [], "adb_error": "adb not found"}}, False),
                             ({"inventory": {}}, False),
                             ({}, False)):
            h, _ = hub({"/api/devicelab": reply})
            self.assertIs(h.devicelab()["devices_known"], known, reply)


if __name__ == "__main__":
    unittest.main()
