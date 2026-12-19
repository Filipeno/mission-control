"""Stage10 extras relay (palette_artifacts_hub) vs a fake mc-desk opener."""
import io
import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from needs_hub import NeedsError
from palette_artifacts_hub import PaletteArtifactsHub
from test_tiers import claude_hub

TOKEN = "desk-main-token-synthetic"


class Resp:
    def __init__(self, raw):
        self.status, self.raw, self.pos = 200, raw, 0

    def read(self, n=-1):
        if n is None or n < 0:
            n = len(self.raw) - self.pos
        out = self.raw[self.pos:self.pos + n]
        self.pos += len(out)
        return out

    def __enter__(self):
        return self

    def __exit__(self, *a):
        return False


class Opener:
    def __init__(self, payloads):
        self.payloads, self.calls = payloads, []

    def open(self, req, timeout=None):
        path = req.full_url.split("17871", 1)[-1]
        self.calls.append((req.get_method(), path,
                           json.loads(req.data) if req.data else None))
        return Resp(json.dumps(self.payloads[path]).encode())


def hub(payloads):
    opener = Opener(payloads)
    return PaletteArtifactsHub(
        {"MCDESK_URL": "http://127.0.0.1:17871", "MCDESK_TOKEN": TOKEN},
        claude_hub(tempfile.mkdtemp())[0], opener=opener), opener


class ExtrasHubTest(unittest.TestCase):
    def test_extras_sanitised(self):
        h, _ = hub({"/api/extras": {
            "captures": [{"id": "cap-1", "ts": "2026-12-19T08:00:00Z", "source": "share",
                          "text": "idea " + TOKEN, "status": "inbox", "secret": "drop"},
                         {"id": "bad id!", "status": "inbox", "text": "drop"}],
            "events": [{"id": "ev-1", "kind": "helper", "title": "synthetic", "side_effect": True},
                       {"id": "ev-2", "kind": "bogus", "title": "drop"}],
            "verifies": [{"ts": "t", "pass": True, "exit_code": 0, "argv": ["go", "test"]}],
            "known_cost_usd": 0.42, "unknown_cost_rows": 1}})
        out = h.extras()
        self.assertEqual(len(out["captures"]), 1)
        self.assertNotIn(TOKEN, out["captures"][0]["text"])
        self.assertNotIn("secret", out["captures"][0])
        self.assertEqual(len(out["events"]), 1)
        self.assertEqual(out["known_cost_usd"], 0.42)

    def test_capture_and_route_validation(self):
        h, opener = hub({
            "/api/extras/capture": {"capture": {"id": "cap-1", "status": "inbox",
                                                "text": "idea", "source": "share"},
                                    "deduped": False},
            "/api/extras/route": {"capture": {"id": "cap-1", "status": "brainstorm",
                                              "text": "idea", "source": "share"},
                                  "brainstorm_prompt": "Brainstorm idea"}})
        self.assertTrue(h.extras_capture({"text": "idea", "source": "share"})["ok"])
        self.assertIn("Brainstorm", h.extras_route({"id": "cap-1", "to": "brainstorm"})["brainstorm_prompt"])
        with self.assertRaises(NeedsError):
            h.extras_capture({"text": "x", "argv": ["rm"]})
        with self.assertRaises(NeedsError):
            h.extras_route({"id": "cap-1", "to": "verify"})
        with self.assertRaises(NeedsError):
            h.extras_digest("noon")

    def test_palette_nav_includes_extras(self):
        from palette_artifacts_hub import NAV_ACTIONS
        for a in ("open_capture", "open_extras", "open_timeline", "open_digest", "open_verify"):
            self.assertIn(a, NAV_ACTIONS)


if __name__ == "__main__":
    unittest.main()
