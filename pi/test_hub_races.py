"""Bugs found in the review of 24 Dec 2026: answers that arrive out of order, a refusal taken for an offline PC, two saves
of one file at once, docs whose names start the same, and a revoked login that came back. No real mc-desk, no Pi."""
import json
import sys
import tempfile
import threading
import time
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
import mcpi
import needs_hub as nh
import test_needs_hub as tn
import test_notes_hub as tno
import test_plan_hub as tp
from claude_hub import ClaudeHub
from docs_hub import DocsHub
from needs_hub import NeedsError
from sessions_hub import SessionsHub
from todo_hub import TodoHub

TH = "th-test-login"


class PlanRefusal(tp.Base):
    def test_a_refused_write_is_not_an_offline_pc(self):
        self.hub.items()
        e = self.err(self.hub.update_item, TH, "i2", {"status": "done", "expected_version": 1, "mutation_id": self.mid()})
        self.assertEqual(e.code, "version_conflict")
        n = len(self.relayed("plan_items"))
        v = self.hub.items()                        # the app re-reads the list to learn the new version
        self.assertTrue(v["mc_online"], v.get("error"))
        self.assertEqual(len(self.relayed("plan_items")), n + 1)


class NotesRefusal(tno.Base):
    def test_a_refused_write_is_not_an_offline_pc(self):
        with mock.patch.object(self.hub, "_call", side_effect=NeedsError(404, "not_found", "gone")):
            with self.assertRaises(NeedsError):
                self.hub.done_homework(TH, "h1", {"mutation_id": "m" * 12})
        self.assertTrue(self.hub.online)
        self.assertEqual(self.hub.down_until, 0.0)


class NeedsOrder(tn.Base):
    def test_an_older_list_never_replaces_a_newer_one(self):
        """The list read for an answer and the list read after a push can overlap; the older one used to win, which
        brought an answered request back and notified the phone about it a second time."""
        self.hub.refetch()
        old = {"items": [tn.item_approval("a1")], "seq": 5}
        new = {"items": [], "seq": 6}
        first_in, second_done, n = threading.Event(), threading.Event(), []

        def call(tool, args, timeout=0):
            n.append(tool)
            if len(n) == 1:
                first_in.set()
                second_done.wait(0.5)              # the slow answer: made before a1 was decided, arrives after
                return old
            return new

        self.hub._call = call
        t = threading.Thread(target=lambda: self.hub._fresh_item("a1"))
        t.start()
        first_in.wait(2)
        t2 = threading.Thread(target=lambda: (self.hub.refetch(), second_done.set()))
        t2.start()
        t.join(3)
        t2.join(3)
        self.assertEqual(self.hub.items, [])
        self.assertEqual(self.hub.meta["seq"], 6)

    def test_push_reconnects_fast_after_a_connection_that_worked(self):
        class Resp:
            def __enter__(self):
                return self

            def __exit__(self, *a):
                return False

            def __iter__(self):
                yield b": hello\n"
                raise OSError("connection reset")

        waits = []
        self.hub.opener = mock.Mock(open=mock.Mock(side_effect=lambda *a, **k: Resp()))

        def wait(s):
            waits.append(s)
            if len(waits) == 6:
                self.hub.stop_ev.set()
        with mock.patch.object(self.hub.stop_ev, "wait", wait):
            self.hub._run()
        self.assertEqual(waits, [1.0] * 6)          # was 2, 4, 8, 16, 30, 30: it never went back down

    def test_push_still_backs_off_while_the_pc_is_away(self):
        waits = []
        self.hub.opener = mock.Mock(open=mock.Mock(side_effect=OSError("no route")))

        def wait(s):
            waits.append(s)
            if len(waits) == 6:
                self.hub.stop_ev.set()
        with mock.patch.object(self.hub.stop_ev, "wait", wait):
            self.hub._run()
        self.assertEqual(waits, [2.0, 4.0, 8.0, 16.0, 30.0, 30.0])


class StateBase(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        p = mock.patch.object(mcpi, "STATE", Path(self.tmp.name))
        p.start()
        self.addCleanup(p.stop)


class SaveJson(StateBase):
    def test_two_saves_of_one_file_at_once(self):
        errs, big = [], ["x" * 2000] * 50

        def work(n):
            for i in range(40):
                try:
                    mcpi.save_json("needs-cache.json", {"n": n, "i": i, "big": big})
                except Exception as e:   # noqa: BLE001
                    errs.append(repr(e))
        ts = [threading.Thread(target=work, args=(n,)) for n in range(6)]
        [t.start() for t in ts]
        [t.join() for t in ts]
        self.assertEqual(errs[:3], [])
        self.assertEqual(json.loads((mcpi.STATE / "needs-cache.json").read_text(encoding="utf-8"))["i"], 39)


class Tokens(StateBase):
    def state(self):
        s = mcpi.AppState.__new__(mcpi.AppState)
        s.lock, s.tokens = threading.Lock(), mcpi.load_json("tokens.json", {})
        return s

    def test_a_revoked_login_does_not_come_back(self):
        s = self.state()
        a, b = s.add_token("old phone"), s.add_token("phone")
        for r in s.tokens.values():
            r["used"] = time.time() - 7200          # both are due for their hourly "used" stamp
        toks = mcpi.load_json("tokens.json", {})
        mcpi.save_json("tokens.json", {h: r for h, r in toks.items() if r["name"] != "old phone"})   # token-revoke
        self.assertTrue(s.token_ok(b))
        self.assertEqual([r["name"] for r in mcpi.load_json("tokens.json", {}).values()], ["phone"])
        self.assertFalse(s.token_ok(a))


class DocNames(StateBase):
    JPG = b"\xff\xd8picture"

    def test_docs_whose_names_start_the_same_keep_their_own_screenshots(self):
        d = DocsHub(mcpi.STATE)
        d.upload("checklist", "phone", "- [ ] one")
        d.upload("checklist", "phone-2", "- [ ] one")
        a, b = d.add_shot("phone", 0, self.JPG), d.add_shot("phone-2", 0, self.JPG)
        self.assertEqual({c["slug"]: c["shots"] for c in d.changes()}, {"phone": [a], "phone-2": [b]})
        self.assertIsNone(d.shot_path("phone", b))
        self.assertTrue(d.shot_path("phone-2", b).is_file())
        d.delete("phone")
        self.assertIsNone(d.shot_path("phone", a))
        self.assertTrue(d.shot_path("phone-2", b), "deleting one doc removed another doc's screenshot")

    def test_resolve_in_an_unknown_doc_writes_nothing(self):
        d = DocsHub(mcpi.STATE)
        with self.assertRaises(LookupError):
            d.resolve("nope", "c1")
        self.assertEqual(list((mcpi.STATE / "docs").glob("nope*")), [])


class Sessions(unittest.TestCase):
    def setUp(self):
        self.saved, self.out = {}, []
        self.hub = SessionsHub(mock.Mock(), lambda n, d: self.saved.get(n, d), self.saved.__setitem__, self.out.append)

    @staticmethod
    def prop(i):
        return {"key": f"task_{i:06x}", "title": f"P{i}", "session_id": "s", "session": "S"}

    def test_an_open_proposal_is_announced_once_however_many_came_after_it(self):
        old = self.prop(0)
        for i in range(1, 700):
            self.hub.on_snapshot({"proposals": [old, self.prop(i)]})
        self.assertEqual(sum(e["group"] == "proposal:task_000000" for e in self.out), 1)
        self.assertLessEqual(len(self.hub.seen), 501)
        again = SessionsHub(mock.Mock(), lambda n, d: self.saved.get(n, d), self.saved.__setitem__, self.out.append)
        again.on_snapshot({"proposals": [old, self.prop(699)]})             # the same after a restart of the Pi
        self.assertEqual(sum(e["group"] == "proposal:task_000000" for e in self.out), 1)

    def test_the_newest_hidden_proposals_stay_hidden_after_a_restart(self):
        for i in range(400, 0, -1):                                         # newest = alphabetically first
            self.hub.hide_proposal(self.prop(i)["key"])
        again = SessionsHub(mock.Mock(), lambda n, d: self.saved.get(n, d), self.saved.__setitem__, self.out.append)
        again.on_snapshot({"proposals": [self.prop(1)]})
        self.assertEqual(again.list_view()["proposals"], [])

    def test_a_question_in_a_strange_shape_does_not_hide_every_session(self):
        for bad in ("[{}]", ["Colour?"], {"question": "x"}, [None]):
            self.hub.on_snapshot({"gates": [{"id": "20261224-120000-abcd", "kind": "question", "tool": "AskUserQuestion",
                                             "input": {"questions": bad}}]})
            self.assertEqual(len(self.hub.list_view()["gates"]), 1)


class NeedsShape(tn.Base):
    def test_a_question_in_a_strange_shape_does_not_break_the_list(self):
        self.hub.refetch()
        self.stub.items.append(dict(tn.item_question("q9"), questions=["Colour?"]))
        self.assertTrue(self.hub.refetch())
        self.assertIn("q9", [i["approval_id"] for i in self.hub.items])


class Approvals(StateBase):
    A = {"id": "20261224-120000-abcd", "type": "question", "title": "T", "options": ["Yes"], "created": 1.0}

    def test_an_approval_missing_from_one_report_comes_back(self):
        """The PC skips a request file it cannot read at that moment. The card was then gone for good, while the
        session on the PC kept waiting for the answer."""
        h = ClaudeHub(mcpi.STATE, mcpi.load_json, mcpi.save_json)
        self.assertEqual(len(h.on_report({"approvals": [self.A]})), 1)
        h.on_report({"approvals": []})
        self.assertEqual(h.view()["approvals"], [])
        self.assertEqual(h.on_report({"approvals": [self.A]}), [], "no second notification")
        self.assertEqual([a["id"] for a in h.view()["approvals"]], [self.A["id"]])
        h.answer(TH, self.A["id"], {"decision": "option", "option": "Yes"})
        h.on_report({"approvals": [self.A]})                                # answered on the phone, the PC has not taken it yet
        self.assertEqual(h.view()["approvals"], [])


class Todos(StateBase):
    T = {"id": "20261224-120000-abcd", "title": "Test the app"}

    def test_a_result_changed_while_the_pc_takes_it_is_still_delivered(self):
        h = TodoHub(mcpi.STATE)
        h.upload(self.T)
        h.result(self.T["id"], "done")
        taken = [c["id"] for c in h.changes()]
        h.reopen(self.T["id"])                                              # a mistaken tap, before the PC said it has it
        h.ack(taken)
        h.result(self.T["id"], "cant")
        self.assertEqual([c["status"] for c in h.changes()], ["cant"])


if __name__ == "__main__":
    unittest.main()
