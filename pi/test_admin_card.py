"""S9: the Pi carries the admin card whole and the phone's signature back to the PC (which verifies it)."""
import json
import sys
import tempfile
import unittest
from pathlib import Path

from test_tiers import claude_hub

VECTOR = json.loads((Path(__file__).parent / "testdata" / "sign-vector.json").read_text(encoding="utf-8"))
CARD = {"pc": "TEST-PC", "challenge": "0" * 32, "expiry": 1900000000, "timeout": 120,
        "command": "Restart-Service spooler", "command_bytes": 23, "reason": "printer"}
AID = "20261222-120000-ab12"


class AdminCard(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.c, self.store = claude_hub(self.tmp.name)

    def tearDown(self):
        self.tmp.cleanup()

    def report(self, admin, **extra):
        self.c.on_report({"approvals": [dict({"id": AID, "type": "question", "title": "Admin command from x",
                                              "text": "t", "options": ["Run", "Deny"]}, admin=admin, **extra)]})
        return self.c.view()["approvals"][0]

    def test_card_keeps_the_whole_command(self):
        cmd = "Write-Output " + "a" * 7987
        a = self.report(dict(CARD, command=cmd, command_bytes=len(cmd)))
        self.assertEqual(a["admin"]["command"], cmd)

    def test_damaged_card_cannot_run(self):
        for bad in (dict(CARD, command_bytes=1), dict(CARD, command="x" * 8001, command_bytes=8001),
                    dict(CARD, challenge="zz"), dict(CARD, pc="a\nb"), dict(CARD, timeout=601), "text", {}):
            a = self.report(bad)
            self.assertEqual(a["admin"], {}, bad)
            with self.assertRaises(ValueError):
                self.c.answer("th", AID, {"decision": "option", "option": "Run", "admin_sig": "A" * 96})

    def test_run_needs_the_phone_signature_and_carries_it(self):
        self.report(CARD)
        for d in ({"decision": "option", "option": "Run"}, {"decision": "approve"},
                  {"decision": "option", "option": "Run", "admin_sig": "no"}):
            with self.assertRaisesRegex(ValueError, "approval key"):
                self.c.answer("th", AID, d)
        self.assertEqual(self.c.pc_inbox(), [])
        sig = VECTOR["admin"]["signature"]
        self.c.answer("th", AID, {"decision": "option", "option": "Run", "admin_sig": sig})
        self.assertEqual(self.c.pc_inbox()[0]["admin_sig"], sig)

    def test_deny_needs_no_signature(self):
        self.report(CARD)
        self.c.answer("th", AID, {"decision": "option", "option": "Deny"})
        self.assertNotIn("admin_sig", self.c.pc_inbox()[0])


if __name__ == "__main__":
    sys.exit(unittest.main())
