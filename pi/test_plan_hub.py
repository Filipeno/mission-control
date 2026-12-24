"""Plan relay (plan_hub.py) against a stub mc-desk: plan_projects / plan_items / plan_item_create /
plan_item_update / plan_item_delete / plan_timeline, CAS + mutation_id dedupe, cache + circuit.
The stub is a real http.server on localhost; nothing here touches a real mc-desk or the Pi."""
import copy
import hashlib
import json
import secrets
import sys
import tempfile
import threading
import time
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import plan_hub as ph
import tiers
from needs_hub import NeedsError
from plan_hub import PlanHub
from test_tiers import Key, claude_hub

try:
    from fastapi.testclient import TestClient
    import mcpi
except ImportError:                       # pragma: no cover - fastapi only lives in the Pi's venv
    TestClient = None
    import mcpi

TOKEN = "plan-test-token-0123456789"
TH = "th-test-login"


def plan_item(iid="i1", title="Ship it", status="todo", version=1, **k):
    return dict({"id": iid, "title": title, "status": status, "project_id": "p1", "chat_id": "c1",
                 "goal": "g", "notes": "n", "created_at": "2026-12-18T10:00:00Z",
                 "updated_at": "2026-12-18T10:00:00Z", "version": version}, **k)


class Stub:
    """A tiny mc-desk plan store: CAS on expected_version, dedupe on mutation_id."""

    def __init__(self):
        self.calls = []
        self.projects = [{"id": "p1", "title": "Mission Control", "goal": "ship", "secret": TOKEN},
                         {"id": "p2", "name": "School"}]
        self.items = [plan_item("i1"), plan_item("i2", "Second", "doing", 3)]
        self.timeline = [{"id": "t1", "at": "2026-12-18T10:00:00Z", "kind": "created",
                          "title": "Ship it", "item_id": "i1", "project_id": "p1", "junk": TOKEN}]
        self.muts = {}                    # mutation_id -> (payload hash, response)
        self.override, self.drop = {}, False
        self.token = TOKEN
        self.srv = None

    def start(self):
        stub = self

        class H(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def _json(self, status, obj):
                b = json.dumps(obj).encode()
                self.send_response(status)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(b)))
                self.end_headers()
                self.wfile.write(b)

            def do_POST(self):
                body = json.loads(self.rfile.read(int(self.headers.get("Content-Length") or 0)) or b"{}")
                tool = self.path.rsplit("/", 1)[-1]
                stub.calls.append({"path": self.path, "auth": self.headers.get("Authorization"),
                                   "env": self.headers.get("X-MC-Envelope"), "tool": tool, "body": body})
                if stub.drop:
                    self.connection.close()
                    return
                if self.headers.get("Authorization") != "Bearer " + stub.token:
                    return self._json(401, {"ok": False, "error": "unauthorized", "detail": "bad token " + stub.token})
                if tool in stub.override:
                    status, obj = stub.override[tool]
                    return self._json(status, obj)
                return self._json(*stub.handle(tool, body))

        self.srv = ThreadingHTTPServer(("127.0.0.1", 0), H)
        threading.Thread(target=lambda: self.srv.serve_forever(poll_interval=0.02), daemon=True).start()
        return self

    @property
    def url(self):
        return f"http://127.0.0.1:{self.srv.server_address[1]}"

    def stop(self):
        if self.srv:
            self.srv.shutdown()
            self.srv.server_close()
            self.srv = None

    def handle(self, tool, body):
        if tool == "plan_projects":
            return 200, {"projects": copy.deepcopy(self.projects)}
        if tool == "plan_items":
            rows = [i for i in self.items
                    if (not body.get("project_id") or i["project_id"] == body["project_id"])
                    and (not body.get("status") or i["status"] == body["status"])]
            return 200, {"items": copy.deepcopy(rows)}
        if tool == "plan_timeline":
            return 200, {"timeline": copy.deepcopy(self.timeline)}
        if tool in ("plan_item_create", "plan_item_update", "plan_item_delete"):
            mid = body.get("mutation_id")
            phash = hashlib.sha256(json.dumps(body, sort_keys=True).encode()).hexdigest()
            if mid in self.muts:
                old_hash, resp = self.muts[mid]
                if old_hash != phash:
                    return 409, {"ok": False, "error": "mutation_id_reused", "detail": "different payload"}
                return resp
            resp = self._write(tool, body)
            if resp[0] == 200:
                self.muts[mid] = (phash, resp)
            return resp
        return 404, {"ok": False, "error": "unknown_tool", "detail": tool}

    def _write(self, tool, body):
        if tool == "plan_item_create":
            it = plan_item("i" + secrets.token_hex(3), body.get("title", ""), body.get("status", "todo"), 1,
                           project_id=body.get("project_id", ""), chat_id=body.get("chat_id", ""),
                           goal=body.get("goal", ""), notes=body.get("notes", ""))
            self.items.append(it)
            return 200, {"ok": True, "item": copy.deepcopy(it)}
        it = next((i for i in self.items if i["id"] == body.get("id")), None)
        if it is None:
            return 404, {"ok": False, "error": "item_not_found", "detail": "no such plan item"}
        if body.get("expected_version") is not None and body["expected_version"] != it["version"]:
            return 409, {"ok": False, "error": "version_conflict", "detail": "changed elsewhere",
                         "version": it["version"], "item": copy.deepcopy(it)}
        if tool == "plan_item_delete":
            self.items.remove(it)
            return 200, {"ok": True, "deleted": True, "id": it["id"]}
        for k in ("title", "status", "project_id", "chat_id", "goal", "notes"):
            if k in body:
                it[k] = body[k]
        it["version"] += 1
        return 200, {"ok": True, "item": copy.deepcopy(it)}


class Base(unittest.TestCase):
    def setUp(self):
        self.stub = Stub().start()
        self.tmp = tempfile.TemporaryDirectory()
        self.claude, self.store = claude_hub(self.tmp.name)
        self.key = Key()
        self.claude.register_key(TH, self.key.spki)
        self.logs = []
        self.hub = self.make()
        self.addCleanup(self.stub.stop)
        self.addCleanup(self.tmp.cleanup)

    def make(self, **cfg):
        c = {"MCDESK_URL": self.stub.url, "MCDESK_TOKEN": TOKEN}
        c.update(cfg)
        return PlanHub(c, lambda n, d: self.store.get(n, d),
                       lambda n, o: self.store.__setitem__(n, copy.deepcopy(o)),
                       self.claude, log=lambda k, t: self.logs.append((k, t)))

    def relayed(self, tool):
        return [c for c in self.stub.calls if c["tool"] == tool]

    def err(self, fn, *a, **k):
        with self.assertRaises(NeedsError) as cm:
            fn(*a, **k)
        return cm.exception

    @staticmethod
    def mid():
        return secrets.token_hex(8)


class Reads(Base):
    def test_projects_items_timeline_shape_and_headers(self):
        p = self.hub.projects()
        c = self.relayed("plan_projects")[0]
        self.assertEqual((c["path"], c["auth"], c["env"], c["body"]),
                         ("/api/tools/plan_projects", "Bearer " + TOKEN, "1", {}))
        self.assertTrue(p["mc_online"] and not p["cached"] and p["age_s"] == 0)
        self.assertEqual([r["title"] for r in p["projects"]], ["Mission Control", "School"])   # name -> title
        self.assertNotIn("secret", p["projects"][0])          # only known fields reach the phone
        v = self.hub.items()
        self.assertEqual((v["total"], v["counts"]), (2, {"todo": 1, "doing": 1, "done": 0, "blocked": 0}))
        self.assertEqual(v["items"][0]["chat_id"], "c1")
        t = self.hub.timeline()
        self.assertEqual(t["timeline"][0]["kind"], "created")
        self.assertNotIn("junk", t["timeline"][0])
        self.assertNotIn(TOKEN, json.dumps([p, v, t]))

    def test_item_filters_forward_and_validate(self):
        v = self.hub.items(status="doing")
        self.assertEqual([i["id"] for i in v["items"]], ["i2"])
        self.assertEqual(self.relayed("plan_items")[-1]["body"], {"status": "doing"})
        self.assertEqual(self.err(self.hub.items, status="nope").code, "bad_args")
        self.assertEqual(self.err(self.hub.items, project_id="a b").code, "bad_args")
        self.assertEqual(self.err(self.hub.timeline, 201).code, "bad_args")
        self.assertEqual(self.hub.timeline(1)["timeline"][0]["id"], "t1")
        self.assertEqual(self.relayed("plan_timeline")[-1]["body"], {"limit": 1})

    def test_cache_and_circuit_when_offline(self):
        self.hub.items()
        self.hub.projects()
        self.stub.drop = True
        v = self.hub.items()                                   # one failed call, then the cache
        self.assertFalse(v["mc_online"])
        self.assertTrue(v["cached"] and v["error"] == "mc_offline" and v["age_s"] is not None)
        self.assertEqual([i["id"] for i in v["items"]], ["i1", "i2"])
        n = len(self.stub.calls)
        p = self.hub.projects()                                # circuit open: no second call into the void
        self.assertEqual(len(self.stub.calls), n)
        self.assertFalse(p["mc_online"])
        self.assertEqual([r["id"] for r in p["projects"]], ["p1", "p2"])
        # a filtered read offline filters the unfiltered cache here
        self.assertEqual([i["id"] for i in self.hub.items(status="doing")["items"]], ["i2"])
        # the cache survives a restart (a fresh hub over the same store)
        again = self.make()
        self.assertEqual([i["id"] for i in again.items()["items"]], ["i1", "i2"])

    def test_relay_auth_is_cached_error_never_401(self):
        self.hub.items()
        self.stub.token = "something-else"
        v = self.hub.items()
        self.assertEqual((v["mc_online"], v["error"]), (False, "relay_auth"))
        self.assertEqual(len(v["items"]), 2)
        e = self.err(self.hub.create_item, TH, {"title": "x", "mutation_id": self.mid()})
        self.assertEqual((e.status, e.code), (502, "relay_auth"))

    def test_not_configured(self):
        hub = self.make(MCDESK_URL="", MCDESK_TOKEN="")
        self.assertFalse(hub.configured)
        v = hub.items()
        self.assertEqual((v["mc_online"], v["error"], v["items"]), (False, "not_configured", []))
        e = self.err(hub.create_item, TH, {"title": "x", "mutation_id": self.mid()})
        self.assertEqual((e.status, e.code), (404, "not_configured"))


class Writes(Base):
    def test_create_update_delete_tier0_unsigned(self):
        r = self.hub.create_item(TH, {"title": "  New thing ", "project_id": "p1", "mutation_id": self.mid()})
        self.assertEqual((r["ok"], r["tier"], r["item"]["title"], r["item"]["status"]), (True, "0", "New thing", "todo"))
        c = self.relayed("plan_item_create")[0]
        self.assertEqual((c["env"], c["body"]["title"], c["body"]["project_id"]), ("1", "New thing", "p1"))
        self.assertIn("mutation_id", c["body"])                # mc-desk dedupes it too
        iid = r["item"]["id"]
        r = self.hub.update_item(TH, iid, {"status": "doing", "expected_version": 1, "mutation_id": self.mid()})
        self.assertEqual((r["item"]["status"], r["item"]["version"]), ("doing", 2))
        b = self.relayed("plan_item_update")[0]["body"]
        self.assertEqual((b["id"], b["status"], b["expected_version"]), (iid, "doing", 1))
        r = self.hub.delete_item(TH, iid, {"expected_version": 2, "mutation_id": self.mid()})
        self.assertEqual((r["deleted"], r["id"]), (True, iid))
        self.assertNotIn(iid, [i["id"] for i in self.hub.items()["items"]])

    def test_mutation_replay_and_reuse(self):
        d = {"title": "Once", "mutation_id": "m" * 12}
        r1 = self.hub.create_item(TH, dict(d))
        r2 = self.hub.create_item(TH, dict(d))                 # a retry replays, no second item
        self.assertTrue(r2["deduped"])
        self.assertEqual(r1["item"]["id"], r2["item"]["id"])
        self.assertEqual(len(self.relayed("plan_item_create")), 1)
        e = self.err(self.hub.create_item, TH, {"title": "Different", "mutation_id": "m" * 12})
        self.assertEqual((e.status, e.code), (409, "mutation_id_reused"))

    def test_cas_conflict_carries_current_item(self):
        e = self.err(self.hub.update_item, TH, "i2",
                     {"status": "done", "expected_version": 1, "mutation_id": self.mid()})
        self.assertEqual((e.status, e.code), (409, "version_conflict"))
        self.assertEqual((e.fields["version"], e.fields["item"]["status"]), (3, "doing"))
        e = self.err(self.hub.update_item, TH, "nope",
                     {"status": "done", "expected_version": 1, "mutation_id": self.mid()})
        self.assertEqual((e.status, e.code), (404, "item_not_found"))

    def test_bad_writes_refused_before_relay(self):
        bad = [
            (self.hub.create_item, (TH, {"mutation_id": self.mid()})),                       # no title
            (self.hub.create_item, (TH, {"title": "x", "status": "later", "mutation_id": self.mid()})),
            (self.hub.create_item, (TH, {"title": "x", "bogus": 1, "mutation_id": self.mid()})),
            (self.hub.create_item, (TH, {"title": "x"})),                                    # no mutation_id
            (self.hub.create_item, (TH, {"title": "x" * 301, "mutation_id": self.mid()})),
            (self.hub.update_item, (TH, "i1", {"status": "doing", "mutation_id": self.mid()})),   # no CAS
            (self.hub.update_item, (TH, "i1", {"expected_version": 1, "mutation_id": self.mid()})),  # nothing
            (self.hub.update_item, (TH, "a b", {"status": "doing", "expected_version": 1, "mutation_id": self.mid()})),
            (self.hub.update_item, (TH, "i1", {"status": "doing", "expected_version": True, "mutation_id": self.mid()})),
            (self.hub.delete_item, (TH, "i1", {"expected_version": 0, "mutation_id": self.mid()})),
        ]
        for fn, args in bad:
            self.assertEqual(self.err(fn, *args).status, 400, args)
        self.assertEqual(self.stub.calls, [])

    def test_signed_write_verified_and_tamper_refused(self):
        mid, ts = self.mid(), int(time.time())
        content = {"id": "i1", "status": "doing", "expected_version": 1}
        h = hashlib.sha256(json.dumps(content, sort_keys=True, separators=(",", ":"),
                                      ensure_ascii=False).encode()).hexdigest()
        sig = self.key.sign(f"plan|update|i1|1|{mid}|{ts}|{h}")
        d = {"status": "doing", "expected_version": 1, "mutation_id": mid, "ts": ts, "sig": sig}
        e = self.err(self.hub.update_item, TH, "i1", dict(d, status="done"))   # tampered content
        self.assertEqual((e.status, e.code), (403, "fingerprint"))
        self.assertEqual(self.relayed("plan_item_update"), [])
        r = self.hub.update_item(TH, "i1", d)                                   # the original still works
        self.assertEqual(r["item"]["status"], "doing")

    def test_offline_write_is_503_and_opens_circuit(self):
        self.hub.items()
        self.stub.drop = True
        e = self.err(self.hub.update_item, TH, "i1",
                     {"status": "doing", "expected_version": 1, "mutation_id": self.mid()})
        self.assertEqual((e.status, e.code), (503, "mc_offline"))
        n = len(self.stub.calls)
        self.assertFalse(self.hub.items()["mc_online"])        # served from cache, no new call
        self.assertEqual(len(self.stub.calls), n)

    def test_daemon_error_mapping(self):
        for status, body, app_status, code in [
                (401, {"error": "unauthorized", "detail": "x " + TOKEN}, 502, "relay_auth"),
                (400, {"error": "bad_title", "detail": "no"}, 400, "bad_title"),
                (429, {"error": "slow", "detail": ""}, 429, "slow"),
                (500, {"error": "boom", "detail": TOKEN}, 502, "relay_error")]:
            self.stub.override["plan_item_create"] = (status, body)
            e = self.err(self.hub.create_item, TH, {"title": "x", "mutation_id": self.mid()})
            self.assertEqual((e.status, e.code), (app_status, code), (status, body))
            self.assertNotIn(TOKEN, e.detail)
        del self.stub.override["plan_item_create"]


class TierPolicy(unittest.TestCase):
    def test_plan_tier(self):
        for a in ("projects", "items", "timeline", "create", "update", "delete"):
            self.assertEqual(tiers.plan_tier(a), "0", a)
        for s in tiers.PLAN_STATUSES:
            self.assertEqual(tiers.plan_tier("update", s), "0", s)
        for a, s in (("bogus", None), ("", None), (None, None), ("update", "later"), ("create", 5)):
            self.assertEqual(tiers.plan_tier(a, s), "H", (a, s))


@unittest.skipIf(TestClient is None, "fastapi / httpx not installed")
class Http(Base):
    def setUp(self):
        super().setUp()
        self.old_state = mcpi.STATE
        mcpi.STATE = Path(self.tmp.name) / "state"
        cfg = dict(mcpi.DEFAULTS, PC_TOKEN="pc-test", MCDESK_URL=self.stub.url, MCDESK_TOKEN=TOKEN)
        self.state = mcpi.AppState(cfg)
        self.state.pcw_status = lambda fresh=False: {}
        self.tok = self.state.add_token("test phone")
        self.c = TestClient(mcpi.make_app(self.state))
        self.h = {"Authorization": "Bearer " + self.tok}
        self.addCleanup(lambda: setattr(mcpi, "STATE", self.old_state))

    def test_routes_end_to_end(self):
        self.assertIn("plan", self.c.get("/api/health").json()["caps"])     # the whole list: test_needs_hub.py
        self.assertEqual(self.c.get("/api/plan/items").status_code, 401)
        r = self.c.get("/api/plan/projects", headers=self.h)
        self.assertEqual([p["id"] for p in r.json()["projects"]], ["p1", "p2"])
        r = self.c.get("/api/plan/items?status=doing", headers=self.h)
        self.assertEqual([i["id"] for i in r.json()["items"]], ["i2"])
        r = self.c.post("/api/plan/items", headers=self.h,
                        json={"title": "From phone", "project_id": "p1", "mutation_id": self.mid()})
        self.assertEqual((r.status_code, r.json()["item"]["title"]), (200, "From phone"))
        iid = r.json()["item"]["id"]
        r = self.c.post(f"/api/plan/items/{iid}", headers=self.h,
                        json={"status": "doing", "expected_version": 1, "mutation_id": self.mid()})
        self.assertEqual(r.json()["item"]["status"], "doing")
        r = self.c.post(f"/api/plan/items/{iid}/delete", headers=self.h,
                        json={"expected_version": 2, "mutation_id": self.mid()})
        self.assertEqual(r.json()["deleted"], True)
        r = self.c.get("/api/plan/timeline", headers=self.h)
        self.assertEqual(r.json()["timeline"][0]["id"], "t1")
        self.assertNotIn(TOKEN, r.text)

    def test_not_configured_is_404(self):
        off = mcpi.AppState(dict(mcpi.DEFAULTS, PC_TOKEN="pc-test"))
        tok = off.add_token("x")
        r = TestClient(mcpi.make_app(off)).get("/api/plan/items", headers={"Authorization": "Bearer " + tok})
        self.assertEqual((r.status_code, r.json()["error"]), (404, "not_configured"))


if __name__ == "__main__":
    unittest.main()
