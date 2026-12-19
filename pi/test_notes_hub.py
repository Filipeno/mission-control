"""Notes relay (notes_hub.py) against a fake opener: notes.launcher / notes.search /
notes.flashcards / notes.homework, tier-0 homework writes + mutation_id dedupe, cache + circuit.
Fully offline: the opener is a queue of canned answers, nothing touches a real mc-desk or the Pi."""
import copy
import io
import json
import sys
import unittest
import urllib.error
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import tiers
from needs_hub import NeedsError
from notes_hub import NotesHub

TOKEN = "test-mcdesk-token-0123456789"
TH = "th-test-login"
MID = "mut-00000001"


class FakeResp:
    def __init__(self, obj):
        self._b = json.dumps(obj).encode()

    def read(self, n=-1):
        return self._b if n is None or n < 0 else self._b[:n]

    def __enter__(self):
        return self

    def __exit__(self, *a):
        return False


class FakeOpener:
    """Queue of answers: a dict = 200 JSON, (code, dict) = HTTPError, an exception = raised.
    Every request is recorded as {url, auth, env, body}."""

    def __init__(self):
        self.queue = []
        self.calls = []

    def open(self, req, timeout=None):
        self.calls.append({"url": req.full_url, "auth": req.get_header("Authorization"),
                           "env": req.get_header("X-mc-envelope"),
                           "body": json.loads(req.data.decode()) if req.data else {}})
        if not self.queue:
            raise AssertionError("unexpected relay call to " + req.full_url)
        ans = self.queue.pop(0)
        if isinstance(ans, BaseException):
            raise ans
        if isinstance(ans, tuple):
            code, obj = ans
            raise urllib.error.HTTPError(req.full_url, code, "err", {}, io.BytesIO(json.dumps(obj).encode()))
        return FakeResp(ans)


class FakeClaude:
    """Tier-0 verify: no sig needed, a sent sig must be the expected one (records every call)."""

    def __init__(self):
        self.verified = []
        self.released = []

    def verify(self, token_hash, msg, sig, ts, tier="H"):
        self.verified.append({"th": token_hash, "msg": msg, "sig": sig, "ts": ts, "tier": tier})
        if sig and sig != "good-sig":
            raise PermissionError("bad signature")

    def release_sig(self, sig):
        self.released.append(sig)


class Base(unittest.TestCase):
    def setUp(self):
        self.store = {}
        self.opener = FakeOpener()
        self.claude = FakeClaude()
        self.logs = []
        self.hub = self.make()

    def make(self, **cfg):
        c = {"MCDESK_URL": "http://desk.test:17871/", "MCDESK_TOKEN": TOKEN}
        c.update(cfg)
        return NotesHub(c, lambda n, d: self.store.get(n, d),
                        lambda n, o: self.store.__setitem__(n, copy.deepcopy(o)),
                        self.claude, log=lambda k, t: self.logs.append((k, t)), opener=self.opener)

    def err(self, fn, *a, **k):
        with self.assertRaises(NeedsError) as cm:
            fn(*a, **k)
        return cm.exception


class Reads(Base):
    def test_all_four_reads_relay_with_headers_and_args(self):
        self.opener.queue = [{"subjects": [{"name": "MAT"}]},
                             {"hits": [{"title": "Integrály"}]},
                             {"cards": [{"front": "f", "back": "b"}]},
                             {"homework": [{"id": "h1", "title": "Úkol"}]}]
        school = self.hub.school()
        search = self.hub.search("integrál")
        cards = self.hub.flashcards("MAT")
        hw = self.hub.homework()
        self.assertEqual([(c["url"], c["body"]) for c in self.opener.calls], [
            ("http://desk.test:17871/api/tools/notes.launcher", {}),
            ("http://desk.test:17871/api/tools/notes.search", {"q": "integrál"}),
            ("http://desk.test:17871/api/tools/notes.flashcards", {"subject": "MAT"}),
            ("http://desk.test:17871/api/tools/notes.homework", {}),
        ])
        for c in self.opener.calls:
            self.assertEqual((c["auth"], c["env"]), ("Bearer " + TOKEN, "1"))
        for out in (school, search, cards, hw):
            self.assertTrue(out["mc_online"] and not out["cached"] and out["age_s"] == 0)
        self.assertEqual(search["hits"][0]["title"], "Integrály")
        self.assertEqual(hw["homework"][0]["id"], "h1")

    def test_flashcards_without_subject_sends_no_arg(self):
        self.opener.queue = [{"cards": []}]
        self.hub.flashcards()
        self.assertEqual(self.opener.calls[0]["body"], {})

    def test_search_validation(self):
        self.assertEqual(self.err(self.hub.search, "").code, "bad_args")
        self.assertEqual(self.err(self.hub.search, "  ").code, "bad_args")
        self.assertEqual(self.err(self.hub.search, "x" * 501).code, "bad_args")
        self.assertEqual(self.err(self.hub.flashcards, "a\x07b").code, "bad_args")
        self.assertEqual(self.opener.calls, [])          # refused before anything is relayed

    def test_daemon_payload_is_cleaned_and_redacted(self):
        self.opener.queue = [{"subjects": [{"name": "MAT " + TOKEN, "junk": "a\x00b\u202ec"}],
                              "deep": {"x": [TOKEN]}}]
        out = self.hub.school()
        self.assertNotIn(TOKEN, json.dumps(out))
        self.assertEqual(out["subjects"][0]["name"], "MAT ***")
        self.assertEqual(out["subjects"][0]["junk"], "abc")

    def test_cache_and_circuit_when_offline(self):
        self.opener.queue = [{"subjects": [{"name": "MAT"}]}, {"homework": [{"id": "h1"}]}]
        self.hub.school()
        self.hub.homework()
        self.opener.queue = [urllib.error.URLError("refused " + TOKEN)]
        out = self.hub.school()                          # one failed call, then the cache
        self.assertFalse(out["mc_online"])
        self.assertTrue(out["cached"] and out["error"] == "mc_offline" and out["age_s"] is not None)
        self.assertEqual(out["subjects"][0]["name"], "MAT")
        self.assertNotIn(TOKEN, json.dumps(out))
        n = len(self.opener.calls)
        hw = self.hub.homework()                         # circuit open: no second call into the void
        self.assertEqual(len(self.opener.calls), n)
        self.assertFalse(hw["mc_online"])
        self.assertEqual(hw["homework"][0]["id"], "h1")
        # the cache survives a restart (a fresh hub over the same store), still offline
        hub2 = self.make()
        self.opener.queue = [urllib.error.URLError("refused")]
        self.assertEqual(hub2.school()["subjects"][0]["name"], "MAT")

    def test_relay_auth_is_never_401_and_never_leaks(self):
        self.opener.queue = [(401, {"error": "unauthorized", "detail": "bad " + TOKEN})]
        out = self.hub.school()                          # a read degrades to the (empty) cache
        self.assertEqual((out["mc_online"], out["error"]), (False, "relay_auth"))
        self.assertNotIn(TOKEN, json.dumps(out))

    def test_not_configured(self):
        hub = self.make(MCDESK_URL="", MCDESK_TOKEN="")
        self.assertFalse(hub.configured)
        e = self.err(hub.create_homework, TH, {"title": "x", "mutation_id": MID})
        self.assertEqual((e.status, e.code), (404, "not_configured"))
        self.assertEqual(self.opener.calls, [])


class Writes(Base):
    def test_create_homework_tier0_and_dedupe(self):
        self.opener.queue = [{"ok": True, "homework": {"id": "h9", "title": "Úkol"}}]
        body = {"title": "Úkol", "subject": "MAT", "due": "2026-12-22", "mutation_id": MID}
        out = self.hub.create_homework(TH, body)
        self.assertEqual((out["ok"], out["action"], out["tier"]), (True, "create", "0"))
        self.assertEqual(out["homework"]["id"], "h9")
        c = self.opener.calls[0]
        self.assertTrue(c["url"].endswith("/api/tools/notes.homework"))
        self.assertEqual(c["body"], {"title": "Úkol", "subject": "MAT", "due": "2026-12-22",
                                     "action": "add"})
        self.assertEqual(self.claude.verified[0]["tier"], "0")
        self.assertTrue(self.claude.verified[0]["msg"].startswith(f"notes|homework-create|-|{MID}|0|"))
        again = self.hub.create_homework(TH, dict(body))     # retry replays, no second relay
        self.assertTrue(again["deduped"])
        self.assertEqual(len(self.opener.calls), 1)
        e = self.err(self.hub.create_homework, TH, {"title": "Jiný", "mutation_id": MID})
        self.assertEqual((e.status, e.code), (409, "mutation_id_reused"))

    def test_done_homework_by_path_and_by_body(self):
        self.opener.queue = [{"ok": True}, {"ok": True}]
        out = self.hub.done_homework(TH, "h1", {"mutation_id": MID})
        self.assertEqual((out["ok"], out["action"], out["id"], out["tier"]), (True, "done", "h1", "0"))
        self.assertEqual(self.opener.calls[0]["body"],
                         {"id": "h1", "action": "done"})
        self.assertTrue(self.claude.verified[0]["msg"].startswith(f"notes|homework-done|h1|{MID}|0|"))
        out2 = self.hub.done_homework(TH, "", {"homework_id": "h2", "mutation_id": "mut-00000002"})
        self.assertEqual(out2["id"], "h2")
        self.assertEqual(self.opener.calls[1]["body"]["id"], "h2")

    def test_write_validation_refuses_before_relay(self):
        cases = [
            (lambda: self.hub.create_homework(TH, {"title": "x"}), "mutation_id"),
            (lambda: self.hub.create_homework(TH, {"mutation_id": MID}), "title"),
            (lambda: self.hub.create_homework(TH, {"title": "x", "bogus": 1, "mutation_id": MID}), "unknown"),
            (lambda: self.hub.create_homework(TH, {"title": "x" * 501, "mutation_id": MID}), "too long"),
            (lambda: self.hub.done_homework(TH, "a b", {"mutation_id": MID}), "bad id"),
            (lambda: self.hub.done_homework(TH, "", {"mutation_id": MID}), "bad id"),
            (lambda: self.hub.done_homework(TH, "h1", {"done": False, "mutation_id": MID}), "done"),
        ]
        for fn, frag in cases:
            e = self.err(fn)
            self.assertEqual(e.status, 400, frag)
            self.assertIn(frag, e.detail)
        self.assertEqual(self.opener.calls, [])

    def test_bad_signature_is_403_and_offline_releases_sig(self):
        e = self.err(self.hub.create_homework, TH,
                     {"title": "x", "mutation_id": MID, "ts": 1, "sig": "bad-sig"})
        self.assertEqual((e.status, e.code, e.fields.get("tier")), (403, "fingerprint", "0"))
        self.opener.queue = [urllib.error.URLError("refused")]
        e = self.err(self.hub.create_homework, TH,
                     {"title": "x", "mutation_id": "mut-00000003", "ts": 1, "sig": "good-sig"})
        self.assertEqual((e.status, e.code), (503, "mc_offline"))
        self.assertEqual(self.claude.released, ["good-sig"])   # nothing written: sig may retry

    def test_write_invalidates_homework_cache(self):
        self.opener.queue = [{"homework": [{"id": "h1"}]}, {"ok": True}]
        self.hub.homework()
        self.hub.done_homework(TH, "h1", {"mutation_id": MID})
        self.assertNotIn("homework", self.store["notes-cache.json"])

    def test_tiers(self):
        for a in ("school", "search", "flashcards", "homework", "homework-create", "homework-done"):
            self.assertEqual(tiers.notes_tier(a), "0", a)
        for a in ("bogus", "", None, "homework-delete"):
            self.assertEqual(tiers.notes_tier(a), "H", a)


if __name__ == "__main__":
    unittest.main()
