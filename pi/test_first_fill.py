"""S4: the first autofill per site needs the phone's fingerprint key, checked on the Pi."""
import json
import sys
import time
import unittest

from needs_hub import NeedsError
from test_extras_hub import hub
from test_tiers import Key


class FirstFill(unittest.TestCase):
    """S4: the flag the daemon sees is set by the Pi only after the fingerprint key signed this site."""

    def setUp(self):
        self.h, self.opener = hub({"/api/agentbrowser/approve": {"ok": True, "status": "ok"}})
        self.key = Key()
        self.h.claude.register_key("phone", self.key.spki)

    def body(self, site="example.com", signed_site=None, key=None, ts=None):
        ts = int(time.time()) if ts is None else ts
        return {"site": site, "ts": ts, "sig": (key or self.key).sign(f"browser-approve|{signed_site or site}|{ts}")}

    def refused(self, d, token="phone"):
        with self.assertRaises(NeedsError) as e:
            self.h.agentbrowser_approve(d, token)
        self.assertIn(e.exception.status, (400, 403))

    def test_only_a_fresh_signature_of_this_site_passes(self):
        self.refused({"site": "example.com"})
        self.refused({"site": "example.com", "fingerprint_verified": True})
        self.refused(self.body(key=Key()))
        self.refused(self.body(signed_site="other.com"))
        self.refused(self.body(ts=int(time.time()) - 400))
        self.refused(self.body(), token="another-login")
        self.refused(self.body(site="example.com\n"))     # properly signed, but not a host name
        good = self.body()
        self.assertTrue(self.h.agentbrowser_approve(good, "phone")["ok"])
        self.refused(good)                                    # one use
        self.assertEqual(self.opener.calls, [("POST", "/api/agentbrowser/approve",
                                              {"site": "example.com", "fingerprint_verified": True})])


if __name__ == "__main__":
    sys.exit(unittest.main())
