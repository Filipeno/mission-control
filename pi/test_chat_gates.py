"""fix/chats: informational gates (nothing can answer them in the app) and laptop chats in the list."""
import time
import unittest

import desk_hub
import sessions_hub as sh
from test_sessions_peek import SID, hub, sess

INFO = "20261223-120000-abcd"
PLAIN = "20261223-120000-beef"


def snapshot(h, *gates):
    h.on_snapshot({"sessions": [sess(SID, "A")], "gates": list(gates)})


class Informational(unittest.TestCase):
    def setUp(self):
        self.sent = []
        self.h = hub()
        self.h.deliver = self.sent.append
        snapshot(self.h, {"id": INFO, "kind": "permission", "tool": "hub_admin_run", "session_id": SID, "informational": True,
                          "input": {"command": "Restart-Service x"}})

    def test_marker_reaches_the_phone(self):
        self.assertIs(self.h.list_view()["gates"][0]["informational"], True)
        self.assertIs(self.h.card_gate(INFO)["informational"], True)

    def test_no_notification_and_no_widget_buttons(self):
        self.assertEqual(self.sent, [])
        self.assertIsNone(self.h.widget_session(SID)["gate"])

    def test_cannot_be_answered(self):
        with self.assertRaises(ValueError):
            self.h.answer_gate("t", INFO, {"decision": "allow", "ts": int(time.time()), "sig": "x"})

    def test_ordinary_gate_unchanged(self):
        self.sent.clear()
        snapshot(self.h, {"id": PLAIN, "kind": "permission", "tool": "Bash", "session_id": SID, "input": {"command": "ls"}})
        self.assertNotIn("informational", self.h.list_view()["gates"][0])
        self.assertEqual(len(self.sent), 1)
        self.assertEqual(self.h.widget_session(SID)["gate"]["id"], PLAIN)


class LaptopChatRow(unittest.TestCase):
    def test_host_passes_the_whitelist(self):
        clean = desk_hub.DeskHub._clean_chat
        d = desk_hub.DeskHub.__new__(desk_hub.DeskHub)
        d._token = ""
        row = clean(d, {"id": "lap1", "engine": "claude", "host": "laptop"})
        self.assertEqual(row.get("host"), "laptop")
        self.assertNotIn("host", clean(d, {"id": "pc1", "engine": "claude"}))

    def test_recent_laptop_chat_survives_the_session_cap(self):
        h = hub()
        old = [sess(f"00000000-0000-0000-0000-{i:012d}", "old", updated=1000 + i) for i in range(60)]
        lap = sess(SID, "laptop chat", updated=time.time())     # appended last, as mc-desk does
        h.on_snapshot({"sessions": old + [lap]})
        ids = [s["id"] for s in h.list_view()["sessions"]]
        self.assertEqual(len(ids), 60)
        self.assertEqual(ids[-1], SID)


if __name__ == "__main__":
    unittest.main()
