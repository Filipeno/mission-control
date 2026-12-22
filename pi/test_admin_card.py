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

    aid = AID

    def report(self, admin, **extra):
        card = dict({"id": self.aid, "type": "question", "title": "Admin command from x",
                     "text": "t", "options": ["Run", "Deny"]}, **extra)
        if admin is not None:
            card["admin"] = admin
        self.c.on_report({"approvals": [card]})
        return next(a for a in self.c.view()["approvals"] if a["id"] == self.aid)

    def test_a_card_never_changes_under_its_id(self):
        first = self.report(CARD)
        evil = dict(CARD, command="net user x y /add", command_bytes=17, challenge="1" * 32, reason="printer")
        for swap in (self.report(evil), self.report(evil, title="Harmless", text="other", options=["Run"]),
                     self.report(None, title="Plain now", options=["Yes"])):
            self.assertEqual(swap, first)
        # Gone and filed again under the same id: still not the new command, and not pending again.
        self.c.on_report({"approvals": []})
        self.c.on_report({"approvals": [{"id": AID, "options": ["Run", "Deny"], "admin": evil}]})
        self.assertEqual(self.c.view()["approvals"], [])
        self.assertEqual(self.c.approvals[AID]["admin"]["command"], CARD["command"])

    def test_a_plain_card_never_becomes_an_admin_card(self):
        self.report(None, title="Pick one", options=["Yes", "No"])
        a = self.report(CARD)
        self.assertNotIn("admin", a)
        self.assertEqual(a["options"], ["Yes", "No"])
        a = self.report(None, title="Pick one, updated", options=["Yes", "No"])
        self.assertEqual(a["title"], "Pick one, updated", "ordinary cards may still change")

    def test_card_keeps_the_whole_command(self):
        cmd = "Write-Output " + "a" * 7987
        a = self.report(dict(CARD, command=cmd, command_bytes=len(cmd)))
        self.assertEqual(a["admin"]["command"], cmd)

    def test_damaged_card_cannot_run(self):
        for n, bad in enumerate((dict(CARD, command_bytes=1), dict(CARD, command="x" * 8001, command_bytes=8001),
                                 dict(CARD, challenge="zz"), dict(CARD, pc="a\nb"), dict(CARD, timeout=601),
                                 "text", {})):
            self.aid = f"20261222-120000-b{n:03d}"            # each a card of its own
            a = self.report(bad)
            self.assertEqual(a["admin"], {}, bad)
            with self.assertRaises(ValueError):
                self.c.answer("th", self.aid, {"decision": "option", "option": "Run", "admin_sig": "A" * 96})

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
