"""The work queue relay: /api/desk/work (desk_hub.py)."""
import json
import time
import secrets
import unittest

from test_desk_hub import TH, TOKEN, Base, FakeOpener

QUEUE = {"control": {"paused": False}, "coordinator": {}, "settings": {}, "log": [],
         "accounts": [{"id": "main", "own": 1, "foreign": 0, "cap": 3,
                       "usage": {"five_hour": {"used_pct": 63.6, "resets_at": 1}}}, {"id": ""}],
         "items": [{"id": "q-1", "title": "old", "state": "done"},
                   {"id": "q-2", "title": "t " + TOKEN, "goal": "g", "folder": "D:\\x", "state": "running",
                    "account": "", "on_account": "second", "chat_id": "c-9"}]}


def mut(**k):
    return dict(k, mutation_id=secrets.token_hex(8), ts=int(time.time()))


class Work(Base):
    def test_list_is_sanitized_and_open_work_comes_first(self):
        out = self.hub(FakeOpener((200, QUEUE))).work()
        self.assertEqual((out["available"], out["paused"]), (True, False))
        self.assertEqual(out["accounts"], [{"id": "main", "own": 1, "cap": 3, "five_hour_pct": 64}])
        self.assertEqual([i["id"] for i in out["items"]], ["q-2", "q-1"])
        self.assertEqual(out["items"][0]["account"], "second")
        self.assertNotIn(TOKEN, json.dumps(out))

    def test_old_daemon_has_no_queue(self):
        self.assertEqual(self.hub(FakeOpener((404, {}))).work()["available"], False)

    def test_switch_checks_the_daemon_obeyed(self):
        op = FakeOpener((200, dict(QUEUE, control={"paused": True})))
        status, out = self.hub(op).set_work_switch(TH, mut(on=False))
        self.assertEqual((status, out["paused"], op.calls[0]["body"]), (200, True, {"action": "pause"}))
        self.assertEqual(self.verifies[0][1].get("tier"), "0")
        e = self.err(self.hub(FakeOpener((200, QUEUE))).set_work_switch, TH, mut(on=False))
        self.assertEqual(e.status, 502)
        for bad in (mut(on="yes"), mut(), mut(on=True, extra=1)):
            op = FakeOpener()
            self.assertEqual(self.err(self.hub(op).set_work_switch, TH, bad).status, 400)
            self.assertEqual(op.calls, [])

    def test_add_forwards_one_item_once(self):
        op = FakeOpener((200, {"ids": ["q-3"]}))
        hub = self.hub(op)
        d = mut(title="Fix", goal="tests pass", folder="D:\\projekty\\x")
        self.assertEqual(hub.add_work(TH, d), (200, {"ids": ["q-3"]}))
        self.assertEqual(op.calls[0]["body"], {"items": [{"title": "Fix", "goal": "tests pass",
                                                         "folder": "D:\\projekty\\x"}]})
        self.assertTrue(hub.add_work(TH, d)[1]["deduped"])
        self.assertEqual(len(op.calls), 1)
        for bad in (mut(title="a", goal="b"), mut(title="a\nb", goal="b", folder="D:\\x"),
                    mut(title="a", goal="b", folder="D:\\x", read_only=True)):
            self.assertEqual(self.err(self.hub(FakeOpener()).add_work, TH, bad).status, 400)


if __name__ == "__main__":
    unittest.main()
