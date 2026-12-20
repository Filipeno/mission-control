"""Palette + artifacts relay (palette_artifacts_hub.py) against a fake mc-desk opener.
Nothing here touches a real mc-desk, the Pi or the phone."""
import io
import json
import sys
import tempfile
import time
import unittest
import urllib.error
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import tiers
from needs_hub import NeedsError, content_hash
from palette_artifacts_hub import MAX_DOWNLOAD, PaletteArtifactsHub
from test_tiers import Key, claude_hub

TOKEN = "daemon-main-token-for-tests"
TH = "th-test-login"
ITEMS = {"items": [
    {"id": "chat:c-1", "kind": "chat", "title": "Fix palette " + TOKEN, "subtitle": "codex · running",
     "score": 90, "action": {"type": "open_chat", "target_id": "c-1",
                             "params": {"chat_id": "c-1", "secret": "drop me"}}, "extra": "drop"},
    {"id": "cmd:think", "kind": "command", "title": "/think", "subtitle": "thinking depth",
     "action": {"type": "run_command", "target_id": "think", "params": {"args": "deep"}}},
    {"id": "cmd:gate", "kind": "command", "title": "/gate-config", "tier": "H",
     "action": {"type": "gate_config", "target_id": "gate-config", "params": {}}},
    {"id": "bad id!", "kind": "chat", "title": "drop", "action": {"type": "open_chat", "target_id": "c-2"}},
    {"id": "x-1", "kind": "bogus", "title": "drop", "action": {"type": "open_chat", "target_id": "c-2"}},
    {"id": "chat:c-1", "kind": "chat", "title": "dup", "action": {"type": "open_chat", "target_id": "c-1"}},
    "junk"]}
ART = {"id": "a-1", "chat_id": "c-1", "title": "Report " + TOKEN, "kind": "html",
       "mime": "text/html", "filename": "../evil/report.html", "size": 11, "version": 2,
       "network_allowed": False, "secret": "drop me",
       "versions": [{"version": 2, "size": 11, "created_at": "2026-12-18T20:00:00Z",
                     "sha256": "a" * 64},
                    {"version": 1, "size": 5, "created_at": "not-a-stamp", "sha256": "nope"}],
       "created_at": "2026-12-18T19:00:00Z", "updated_at": "2026-12-18T20:00:00Z"}


class Resp:
    def __init__(self, status, raw):
        self.status, self.raw, self.pos = status, raw, 0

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


class FakeOpener:
    def __init__(self, *replies):
        self.replies, self.calls = list(replies), []

    def open(self, req, timeout=None):
        body = json.loads(req.data) if req.data else None
        self.calls.append({"url": req.full_url, "method": req.get_method(), "body": body,
                           "headers": {k.lower(): v for k, v in req.header_items()}})
        status, out = self.replies.pop(0) if self.replies else (200, {})
        if isinstance(out, Exception):
            raise out
        raw = out if isinstance(out, bytes) else json.dumps(out).encode()
        if status >= 300:
            raise urllib.error.HTTPError(req.full_url, status, "err", {}, io.BytesIO(raw))
        return Resp(status, raw)


class Base(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.claude, self.store = claude_hub(self.tmp.name)
        self.key = Key()
        self.claude.register_key(TH, self.key.spki)
        self.logs = []
        self.addCleanup(self.tmp.cleanup)

    def hub(self, opener, **cfg):
        c = {"MCDESK_URL": "http://127.0.0.1:17871", "MCDESK_TOKEN": TOKEN}
        c.update(cfg)
        return PaletteArtifactsHub(c, self.claude,
                                   log=lambda k, t: self.logs.append((k, t)), opener=opener)

    def run_body(self, action="toggle_auto", target="c-1", params=None, mid="mut-0001", sig=""):
        content = {"action": action, "target_id": target,
                   "params": {"auto": True} if params is None else params}
        ts = int(time.time())
        body = dict(content, mutation_id=mid, ts=ts, sig=sig)
        if sig == "SIGN":
            body["sig"] = self.key.sign(f"palette-run|{mid}|{ts}|{content_hash(content)}")
        return body


class PaletteSearch(Base):
    def test_items_sanitised_and_token_never_leaks(self):
        opener = FakeOpener((200, ITEMS))
        out = self.hub(opener).palette("fix", 30)
        self.assertEqual([i["id"] for i in out["items"]], ["chat:c-1", "cmd:think", "cmd:gate"])
        self.assertNotIn(TOKEN, json.dumps(out))
        self.assertNotIn("secret", json.dumps(out))
        self.assertEqual(out["items"][0]["action"]["params"], {"chat_id": "c-1"})
        self.assertEqual(out["items"][2]["tier"], "H")          # shown locked, never runnable
        self.assertIn("/api/palette?q=fix&limit=30", opener.calls[0]["url"])
        self.assertEqual(opener.calls[0]["headers"]["authorization"], "Bearer " + TOKEN)

    def test_graphify_project_kind_params_survive_sanitising(self):
        # The phone Graphify screen needs project/kind/path off the palette row;
        # unknown and non-string params still drop.
        items = {"items": [{"id": "graphify:mc-desk-internal-hub.go", "kind": "graphify",
                            "title": "internal/hub/hub.go", "subtitle": "mc-desk · file",
                            "action": {"type": "open_graphify", "target_id": "",
                                       "params": {"path": "internal/hub/hub.go",
                                                  "project": "mc-desk", "kind": "file",
                                                  "secret": "drop me", "depth": 3}}}]}
        out = self.hub(FakeOpener((200, items))).palette("hub", 30)
        self.assertEqual(out["items"][0]["action"]["params"],
                         {"path": "internal/hub/hub.go", "project": "mc-desk", "kind": "file"})

    def test_bad_query_and_limit_refused_before_relay(self):
        opener = FakeOpener()
        for q, limit in (("x" * 201, 30), ("a\x01b", 30), ("ok", 0), ("ok", 51), ("ok", "many")):
            with self.assertRaises(NeedsError) as cm:
                self.hub(opener).palette(q, limit)
            self.assertEqual(cm.exception.status, 400)
        self.assertEqual(opener.calls, [])

    def test_missing_items_is_relay_failure(self):
        with self.assertRaises(NeedsError) as cm:
            self.hub(FakeOpener((200, {"nope": []}))).palette("", 30)
        self.assertEqual((cm.exception.status, cm.exception.code), (502, "relay_bad_response"))


class PaletteRun(Base):
    def test_toggle_auto_tier0_no_signature_and_replay(self):
        opener = FakeOpener((200, {"ok": True, "action": "toggle_auto", "target_id": "c-1",
                                   "detail": "AUTO on", "token": TOKEN}))
        hub = self.hub(opener)
        status, result = hub.palette_run(TH, self.run_body())
        self.assertEqual((status, result["ok"], result["detail"]), (200, True, "AUTO on"))
        self.assertNotIn(TOKEN, json.dumps(result))
        self.assertEqual(opener.calls[0]["body"],
                         {"action": "toggle_auto", "target_id": "c-1",
                          "params": {"auto": True}, "mutation_id": "mut-0001"})
        status, again = hub.palette_run(TH, self.run_body())    # same mutation: replay, no 2nd relay
        self.assertTrue(again["deduped"])
        self.assertEqual(len(opener.calls), 1)

    def test_signed_run_command_forwards_exactly(self):
        opener = FakeOpener((200, {"ok": True, "action": "run_command", "target_id": "think"}))
        body = self.run_body("run_command", "think", {"chat_id": "c-1", "args": "deep"},
                             mid="mut-0002", sig="SIGN")
        status, _ = self.hub(opener).palette_run(TH, body)
        self.assertEqual(status, 200)
        self.assertEqual(opener.calls[0]["body"]["params"], {"chat_id": "c-1", "args": "deep"})

    def test_bad_signature_refused(self):
        opener = FakeOpener()
        body = self.run_body(sig="AAAA")                        # sent but invalid: never dropped
        with self.assertRaises(NeedsError) as cm:
            self.hub(opener).palette_run(TH, body)
        self.assertEqual(cm.exception.status, 403)
        self.assertEqual(opener.calls, [])

    def test_tier_h_actions_refused_pi_side(self):
        opener = FakeOpener()
        hub = self.hub(opener)
        for action, target, params in (
                ("gate_config", "gate-config", {}), ("register_key", "key", {}),
                ("set_gate_config", "x", {}), ("auto_approve_config", "x", {}),
                ("run_command", "gate-config", {"chat_id": "c-1"}),
                ("run_command", "register_key", {"chat_id": "c-1"})):
            with self.assertRaises(NeedsError) as cm:
                hub.palette_run(TH, self.run_body(action, target, params, mid="mut-h001"))
            self.assertEqual((cm.exception.status, cm.exception.code), (403, "tier_h_refused"), action)
            self.assertEqual(cm.exception.fields.get("tier"), "H")
        self.assertEqual(opener.calls, [])                      # nothing reached the daemon

    def test_navigation_and_unknown_not_runnable(self):
        hub = self.hub(FakeOpener())
        for action, code in (("open_chat", "not_runnable"), ("open_needs", "not_runnable"),
                             ("explode", "bad_args")):
            with self.assertRaises(NeedsError) as cm:
                hub.palette_run(TH, self.run_body(action, "c-1", {}, mid="mut-n001"))
            self.assertEqual((cm.exception.status, cm.exception.code), (400, code))

    def test_param_shapes_validated(self):
        hub = self.hub(FakeOpener())
        bad = [("toggle_auto", "c-1", {"auto": "true"}), ("toggle_auto", "../c", {"auto": True}),
               ("load_model", "-flag", {}), ("load_model", "qwen", {"extra": 1}),
               ("run_command", "think", {}), ("queue_message", "c-1", {"text": "  "}),
               ("queue_message", "c-1", {"text": "x" * (64 * 1024 + 1)})]
        for action, target, params in bad:
            with self.assertRaises(NeedsError) as cm:
                hub.palette_run(TH, self.run_body(action, target, params, mid="mut-b001"))
            self.assertEqual(cm.exception.status, 400, (action, params.keys()))

    def test_daemon_must_echo_the_action(self):
        opener = FakeOpener((200, {"ok": True, "action": "load_model", "target_id": "other"}))
        with self.assertRaises(NeedsError) as cm:
            self.hub(opener).palette_run(TH, self.run_body())
        self.assertEqual(cm.exception.code, "relay_bad_response")

    def test_auto_pending_confirm_409_passes_through_and_confirm_forwards(self):
        # Daemon refuses unconfirmed AUTO on with the pending count;
        # the relay passes 409 + code + detail through untouched.
        opener = FakeOpener((409, {"error": "auto_pending_confirm",
                                   "detail": "AUTO on would answer 2 pending approval(s)"}))
        hub = self.hub(opener)
        with self.assertRaises(NeedsError) as cm:
            hub.palette_run(TH, self.run_body(mid="mut-auto1"))
        self.assertEqual((cm.exception.status, cm.exception.code),
                         (409, "auto_pending_confirm"))
        self.assertIn("answer 2 pending", cm.exception.detail)
        # Confirmed retry (new mutation) forwards confirm_pending.
        opener2 = FakeOpener((200, {"ok": True, "action": "toggle_auto", "target_id": "c-1"}))
        body = self.run_body(params={"auto": True, "confirm_pending": True}, mid="mut-auto2")
        status, _ = self.hub(opener2).palette_run(TH, body)
        self.assertEqual(status, 200)
        self.assertEqual(opener2.calls[0]["body"]["params"],
                         {"auto": True, "confirm_pending": True})
        # Non-boolean confirm is refused before relay, on every action.
        for action, target, params in (
                ("toggle_auto", "c-1", {"auto": True, "confirm_pending": "yes"}),
                ("run_command", "auto", {"chat_id": "c-1", "args": "on", "confirm_pending": 1}),
                ("queue_message", "c-1", {"text": "/auto on", "confirm_pending": "yes"}),
                ("load_model", "qwen", {"confirm_pending": True})):
            with self.assertRaises(NeedsError) as cm:
                hub.palette_run(TH, self.run_body(action, target, params, mid="mut-auto3"))
            self.assertEqual(cm.exception.status, 400, action)

    def test_tiers(self):
        for action in ("toggle_auto", "load_model", "run_command", "queue_message"):
            self.assertEqual(tiers.palette_action_tier(action), "0")
        self.assertEqual(tiers.palette_action_tier("run_command", "gate-config"), "H")
        self.assertEqual(tiers.palette_action_tier("gate_config"), "H")
        self.assertEqual(tiers.palette_action_tier("whatever"), "H")
        self.assertEqual(tiers.artifact_tier(), "0")


class Artifacts(Base):
    def test_list_sanitised(self):
        other = dict(ART, id="a-2", chat_id="c-9")
        opener = FakeOpener((200, {"artifacts": [ART, other, "junk"]}))
        out = self.hub(opener).artifacts("c-1")
        self.assertEqual([a["id"] for a in out["artifacts"]], ["a-1"])   # other chat dropped
        art = out["artifacts"][0]
        self.assertNotIn(TOKEN, json.dumps(out))
        self.assertEqual(art["filename"], "_evil_report.html")           # no path survives
        self.assertEqual([v["version"] for v in art["versions"]], [1, 2])
        self.assertNotIn("sha256", art["versions"][0])
        self.assertIn("/api/artifacts?chat_id=c-1", opener.calls[0]["url"])

    def test_get_version_must_echo(self):
        opener = FakeOpener((200, {"artifact": ART}))
        out = self.hub(opener).artifact("a-1", "2", "c-1")
        self.assertEqual(out["artifact"]["version"], 2)
        opener = FakeOpener((200, {"artifact": ART}))
        with self.assertRaises(NeedsError) as cm:
            self.hub(opener).artifact("a-1", "1", "c-1")               # daemon sent v2 for a v1 ask
        self.assertEqual(cm.exception.code, "relay_bad_response")

    def test_get_other_chats_artifact_refused(self):
        # Daemon (main-token relay) sent c-1's row; asking as c-9 must
        # refuse it here, so an id alone never reads across chats.
        opener = FakeOpener((200, {"artifact": ART}))
        with self.assertRaises(NeedsError) as cm:
            self.hub(opener).artifact("a-1", "2", "c-9")
        self.assertEqual(cm.exception.code, "relay_bad_response")
        self.assertIn("chat_id=c-9", opener.calls[0]["url"])

    def test_bad_ids_and_versions_refused_before_relay(self):
        opener = FakeOpener()
        hub = self.hub(opener)
        for fn in (lambda: hub.artifacts("../c"), lambda: hub.artifact("a/b", None, "c-1"),
                   lambda: hub.artifact("a-1", "0", "c-1"), lambda: hub.artifact("a-1", "x", "c-1"),
                   lambda: hub.artifact("a-1", "1"), lambda: hub.artifact("a-1", "1", "../c")):
            with self.assertRaises(NeedsError) as cm:
                fn()
            self.assertEqual(cm.exception.status, 400)
        self.assertEqual(opener.calls, [])

    def test_download_relays_bytes_with_metadata_mime_and_filename(self):
        opener = FakeOpener((200, {"artifact": ART}), (200, b"<html>hi</html>"))
        data, mime, filename = self.hub(opener).artifact_download("a-1", "2", "c-1")
        self.assertEqual((data, mime), (b"<html>hi</html>", "text/html"))
        self.assertNotIn("/", filename)
        self.assertIn("/api/artifacts/a-1/download?chat_id=c-1&version=2", opener.calls[1]["url"])

    def test_download_over_cap_metadata_refused_before_bytes(self):
        big = dict(ART, size=MAX_DOWNLOAD + 1)
        opener = FakeOpener((200, {"artifact": big}))
        with self.assertRaises(NeedsError) as cm:
            self.hub(opener).artifact_download("a-1", None, "c-1")
        self.assertEqual((cm.exception.status, cm.exception.code), (413, "too_large"))
        self.assertEqual(len(opener.calls), 1)                  # metadata only, no byte relay

    def test_download_over_cap_body_refused_despite_metadata(self):
        opener = FakeOpener((200, {"artifact": ART}), (200, b"x" * (MAX_DOWNLOAD + 1)))
        with self.assertRaises(NeedsError) as cm:
            self.hub(opener).artifact_download("a-1", None, "c-1")
        self.assertEqual(cm.exception.status, 413)

    def test_daemon_auth_failure_never_401_to_app(self):
        opener = FakeOpener((401, {"error": "unauthorized", "detail": TOKEN}))
        with self.assertRaises(NeedsError) as cm:
            self.hub(opener).artifacts("c-1")
        self.assertEqual(cm.exception.status, 502)
        self.assertNotIn(TOKEN, cm.exception.detail)


class DaemonProjection(Base):
    """Rows exactly as mc-desk's items projection emits them (integration)."""

    def test_daemon_items_survive_sanitiser(self):
        items = {"ok": True, "query": "", "actions": [], "items": [
            {"id": "action:toggle-auto:c-1", "kind": "chat", "title": "Turn AUTO on",
             "subtitle": "claude", "score": 10, "tier": "0",
             "action": {"type": "toggle_auto", "target_id": "c-1",
                        "params": {"chat_id": "c-1", "auto": True, "pending_count": 2}}},
            {"id": "needs:approval:a1", "kind": "needs", "title": "Approve Bash",
             "score": 5, "tier": "0",
             "action": {"type": "open_needs", "target_id": "",
                        "params": {"needs_id": "approval:a1", "chat_id": "c-1"}}},
            {"id": "graphify:mc-desk-internal-palette.go", "kind": "graphify",
             "title": "palette.go", "score": 5, "tier": "0",
             "action": {"type": "open_graphify", "target_id": "",
                        "params": {"path": "internal/palette.go"}}},
            {"id": "action:gate-config", "kind": "action", "title": "Gate config",
             "score": 0, "tier": "H",
             "action": {"type": "gate_config", "target_id": "", "params": {}}},
        ]}
        out = self.hub(FakeOpener((200, items))).palette("", 30)
        self.assertEqual([i["id"] for i in out["items"]],
                         ["action:toggle-auto:c-1", "needs:approval:a1",
                          "graphify:mc-desk-internal-palette.go", "action:gate-config"])
        self.assertEqual(out["items"][0]["action"]["params"]["auto"], True)
        self.assertEqual(out["items"][0]["action"]["params"]["pending_count"], 2)
        self.assertEqual(out["items"][3]["tier"], "H")

    def test_daemon_artifact_aliases_survive_sanitiser(self):
        art = {"id": "art_0123456789abcdef", "chat_id": "c-1", "project": "mc-desk",
               "kind": "md", "title": "Report", "mime": "text/markdown",
               "bytes": 20, "size": 15, "version": 2, "latest_version": 2,
               "filename": "Report.md", "network_allowed": False,
               "versions": [{"n": 1, "version": 1, "bytes": 5, "size": 5,
                             "sha256": "a" * 64, "created_at": "2026-12-18T19:00:00Z"},
                            {"n": 2, "version": 2, "bytes": 15, "size": 15,
                             "sha256": "b" * 64, "created_at": "2026-12-18T20:00:00Z"}],
               "created_at": "2026-12-18T19:00:00Z", "updated_at": "2026-12-18T20:00:00Z",
               "content": "# Two"}
        out = self.hub(FakeOpener((200, {"ok": True, "chat_id": "c-1",
                                         "artifacts": [art]}))).artifacts("c-1")
        row = out["artifacts"][0]
        self.assertEqual((row["mime"], row["filename"], row["size"], row["version"]),
                         ("text/markdown", "Report.md", 15, 2))
        self.assertNotIn("content", row)
        self.assertEqual([v["version"] for v in row["versions"]], [1, 2])


if __name__ == "__main__":
    unittest.main()
