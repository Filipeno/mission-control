"""Plan relay: the phone's Plan screen (Board tab) talks to mc-desk through mc-pi.

Same shape as needs_hub.py: mc-pi holds the mc-desk MAIN token (MCDESK_URL / MCDESK_TOKEN in
mc-pi.env, the same pair needs_hub.py and desk_hub.py use), the app never sees it, and every
error text passes through _redact(). Calls are POST {MCDESK_URL}/api/tools/<tool> with
"X-MC-Envelope: 1": plan_projects, plan_items, plan_item_create, plan_item_update,
plan_item_delete, plan_timeline.

What the app gets (all behind the app bearer token):
  GET  /api/plan/projects          {projects, mc_online, cached, age_s, error?}
  GET  /api/plan/items             {items, counts, total, mc_online, cached, age_s, error?}
                                   (?project_id= / ?status= filter; the cache stays unfiltered)
  POST /api/plan/items             create {title, status?, project_id?, chat_id?, goal?, notes?,
                                   mutation_id, ts, sig}
  POST /api/plan/items/{id}        update {status?, title?, project_id?, chat_id?, goal?, notes?,
                                   expected_version, mutation_id, ts, sig}
  POST /api/plan/items/{id}/delete {expected_version?, mutation_id, ts, sig}
  GET  /api/plan/timeline          {timeline, mc_online, cached, age_s, error?} (?limit=1..200)

A plan item is {id, title, status todo|doing|done|blocked, project_id, chat_id, goal, notes,
created_at, updated_at, version}. Only those fields ever reach the phone (daemon text is cleaned
and capped, like desk_hub). Reads serve the last good list from plan-cache.json when mc-desk is
unreachable (mc_online false, age_s says how old), with the same 10 s circuit as needs_hub.

Writes are tier 0 (tiers.plan_tier: everyday, no fingerprint; a signature, if sent, must still
be valid). Signed message, recomputed from the received body:
  plan|<action>|<id or ->|<expected_version or 0>|<mutation_id>|<ts>|<sha256 hex of the
  canonical JSON of the forwarded content (needs_hub.content_hash)>
Unknown fields, an unknown status and a malformed id/version/mutation_id are refused 400 before
anything is relayed. expected_version (CAS) and mutation_id go on to mc-desk, which dedupes the
same mutation_id itself; a result per mutation_id is also kept here 10 minutes and checked BEFORE
the signature, so an app retry after a lost response replays instead of writing twice.
"""
import hashlib
import http.client
import json
import re
import socket
import threading
import time
import urllib.error
import urllib.request

import tiers
from needs_hub import ID_RE, MUT_RE, NeedsError, _NoRedirect, content_hash

CALL_TIMEOUT = 8            # every relay call; no automatic retry (as needs_hub)
MUTATION_TTL = 600          # 10 minutes
CIRCUIT_S = 10              # after a failed call, reads serve the cache this long without calling mc-desk
CACHE_FILE = "plan-cache.json"
MAX_RESPONSE = 2_000_000
MAX_PROJECTS = 200
MAX_ITEMS = 1000
MAX_TIMELINE = 500
MAX_TITLE = 300
MAX_TEXT = 4000             # goal / notes
ITEM_FIELDS = ("id", "title", "status", "project_id", "chat_id", "goal", "notes",
               "created_at", "updated_at", "version")
PROJECT_FIELDS = ("id", "title", "name", "goal", "status", "chat_id", "created_at", "updated_at", "version")
TIMELINE_FIELDS = ("id", "at", "created_at", "kind", "type", "title", "text", "item_id",
                   "project_id", "chat_id", "status", "actor")
CREATE_FIELDS = frozenset(("title", "status", "project_id", "chat_id", "goal", "notes",
                           "mutation_id", "ts", "sig"))
UPDATE_FIELDS = frozenset(("title", "status", "project_id", "chat_id", "goal", "notes",
                           "expected_version", "mutation_id", "ts", "sig"))
DELETE_FIELDS = frozenset(("expected_version", "mutation_id", "ts", "sig"))
_ERR_RE = re.compile(r"^[a-z0-9_]{1,60}$")
_BIDI = frozenset("\u061c\u200e\u200f\u202a\u202b\u202c\u202d\u202e\u2066\u2067\u2068\u2069")


def _bad_char(c: str) -> bool:
    """Control (incl. C1), bidi-override or a lone surrogate: dropped from daemon text, refused in app text."""
    o = ord(c)
    return o < 32 or 127 <= o <= 159 or 0xD800 <= o <= 0xDFFF or c in _BIDI


class PlanHub:
    def __init__(self, cfg: dict, load_json, save_json, claude, log=None, opener=None):
        self.url = str(cfg.get("MCDESK_URL") or "").strip().rstrip("/")
        self._token = str(cfg.get("MCDESK_TOKEN") or "").strip()
        self.load, self.save = load_json, save_json
        self.claude = claude
        self.log = log or (lambda kind, text: None)
        self.opener = opener or urllib.request.build_opener(_NoRedirect)
        self.lock = threading.Lock()
        self.mlock = threading.Lock()
        self.muts = {}                       # (token hash, mutation_id) -> {"hash", "done", "result", "at"}
        c = load_json(CACHE_FILE, {})
        c = c if isinstance(c, dict) else {}
        self.cache = {k: (c.get(k) if isinstance(c.get(k), list) else [])
                      for k in ("projects", "items", "timeline")}
        at = c.get("at") if isinstance(c.get("at"), dict) else {}
        self.at = {k: at.get(k) for k in self.cache}    # when each list was last fetched (epoch seconds)
        self.online = None                   # None = not tried yet, True/False = the last call
        self.last_error = ""
        self.down_until = 0.0

    # ------------------------------------------------------------ config + transport

    @property
    def configured(self) -> bool:
        return bool(self.url.startswith(("http://", "https://")) and self._token)

    def _redact(self, s) -> str:
        s = str(s)
        return s.replace(self._token, "***") if self._token else s

    def _call(self, tool: str, args: dict, timeout: float = CALL_TIMEOUT) -> dict:
        """One mc-desk tool call. Raises NeedsError with the status the APP should see (never mc-desk's 401/403)."""
        if not self.configured:
            raise NeedsError(404, "not_configured", "plan relay is not configured")
        req = urllib.request.Request(f"{self.url}/api/tools/{tool}",
                                     data=json.dumps(args, ensure_ascii=False).encode("utf-8"), method="POST",
                                     headers={"Authorization": "Bearer " + self._token, "X-MC-Envelope": "1",
                                              "Content-Type": "application/json"})
        try:
            with self.opener.open(req, timeout=timeout) as r:
                raw = r.read(MAX_RESPONSE)
            out = json.loads(raw or b"{}")
        except urllib.error.HTTPError as e:
            try:
                body = json.loads(e.read(100_000) or b"{}")
            except (ValueError, OSError, RecursionError):
                body = {}
            raise self._map_http(e.code, body if isinstance(body, dict) else {}) from None
        except (urllib.error.URLError, OSError, socket.timeout, http.client.HTTPException) as e:
            raise NeedsError(503, "mc_offline", self._redact(getattr(e, "reason", e))[:200]) from None
        except (ValueError, RecursionError):
            raise NeedsError(502, "relay_bad_response", "mc-desk answered with something that is not JSON") from None
        if not isinstance(out, dict):
            raise NeedsError(502, "relay_bad_response", "mc-desk answered with something that is not an object")
        return out

    def _map_http(self, code: int, body: dict) -> NeedsError:
        err = str(body.get("error") or "")
        detail = self._clean(body.get("detail"), 300)
        if code in (401, 403):
            return NeedsError(502, "relay_auth", "mc-desk refused mc-pi's relay credentials")   # never 401 to the app
        if code in (400, 404, 409, 429):
            # The error code is daemon text too: a token echoed there must fall back to the generic code.
            if self._token and (self._token in err or (len(err) >= 12 and err in self._token)):
                err = ""
            if not _ERR_RE.match(err):
                err = {400: "bad_request", 404: "not_found", 409: "conflict", 429: "rate_limited"}[code]
            extra = {}
            if code == 409:                  # a CAS conflict carries the current facts for the app to resync
                if isinstance(body.get("version"), int) and not isinstance(body.get("version"), bool):
                    extra["version"] = body["version"]
                if isinstance(body.get("item"), dict):
                    extra["item"] = self._item(body["item"])
            return NeedsError(code, err, detail, **extra)
        return NeedsError(502, "relay_error", f"mc-desk answered {code}")

    # ------------------------------------------------------------ cleaning daemon rows

    def _clean(self, v, cap: int, keep_newlines: bool = False) -> str:
        # Strip, then redact, then cap (desk_hub's order: capping first could leak a token fragment).
        if not isinstance(v, str):
            return ""
        s = "".join(c for c in v if not _bad_char(c) or (keep_newlines and c in "\n\t"))
        return self._redact(s)[:cap]

    def _row(self, raw, fields, caps) -> dict:
        raw = raw if isinstance(raw, dict) else {}
        out = {}
        for k in fields:
            v = raw.get(k)
            if k == "version":
                out[k] = v if isinstance(v, int) and not isinstance(v, bool) and v >= 0 else 0
            elif v is None:
                out[k] = None
            elif isinstance(v, (int, float)) and not isinstance(v, bool):
                out[k] = v                       # a numeric timestamp stays numeric
            else:
                out[k] = self._clean(v, caps.get(k, 300), keep_newlines=k in ("notes", "text"))
        return out

    def _item(self, raw) -> dict:
        it = self._row(raw, ITEM_FIELDS, {"title": MAX_TITLE, "goal": MAX_TEXT, "notes": MAX_TEXT})
        if it["status"] not in tiers.PLAN_STATUSES:
            it["status"] = "todo"                # an unknown status is shown as todo, never invented further
        for k in ("project_id", "chat_id", "goal", "notes"):
            if it[k] is None:
                it[k] = ""
        return it

    def _project(self, raw) -> dict:
        p = self._row(raw, PROJECT_FIELDS, {"title": MAX_TITLE, "name": MAX_TITLE, "goal": MAX_TEXT})
        if not p["title"]:
            p["title"] = p["name"] or ""
        if not p["name"]:
            p["name"] = p["title"]
        return p

    def _timeline_row(self, raw) -> dict:
        return self._row(raw, TIMELINE_FIELDS, {"title": MAX_TITLE, "text": MAX_TEXT})

    @staticmethod
    def _list_from(out: dict, *keys) -> list:
        for k in keys:
            if isinstance(out.get(k), list):
                return out[k]
        return []

    # ------------------------------------------------------------ cache + circuit

    def _mark(self, online: bool, error: str = "") -> None:
        with self.lock:
            self.online = online
            self.last_error = "" if online else error
            self.down_until = 0.0 if online else time.monotonic() + CIRCUIT_S

    def _persist(self) -> None:
        with self.lock:
            snap = dict(self.cache, at=dict(self.at))
        self.save(CACHE_FILE, snap)

    def _store(self, section: str, rows: list) -> None:
        with self.lock:
            self.cache[section] = rows
            self.at[section] = time.time()
        self._persist()

    def _read(self, section: str, tool: str, args: dict, clean, keys, cap: int, cache_it: bool = True):
        """(rows, online, error): fresh rows, or the last good ones when mc-desk can't be reached.
        A filtered read (cache_it False) still falls back to the unfiltered cache, filtered by the caller."""
        if time.monotonic() < self.down_until:
            with self.lock:
                return list(self.cache[section]), False, self.last_error or "mc_offline"
        try:
            out = self._call(tool, args)
        except NeedsError as e:
            self._mark(False, e.code)
            with self.lock:
                return list(self.cache[section]), False, e.code
        rows = [clean(r) for r in self._list_from(out, *keys)[:cap] if isinstance(r, dict)]
        self._mark(True)
        if cache_it:
            self._store(section, rows)
        return rows, True, ""

    def _view(self, section: str, rows: list, online: bool, error: str) -> dict:
        with self.lock:
            at = self.at.get(section)
        out = {section: rows, "mc_online": online, "cached": not online,
               "age_s": None if at is None else max(0, int(time.time() - at))}
        if not online:
            out["error"] = error or "mc_offline"
        return out

    # ------------------------------------------------------------ reads

    def projects(self) -> dict:
        rows, online, err = self._read("projects", "plan_projects", {}, self._project,
                                       ("projects", "items"), MAX_PROJECTS)
        return self._view("projects", rows, online, err)

    def items(self, project_id: str = "", status: str = "") -> dict:
        project_id, status = str(project_id or ""), str(status or "")
        if project_id and not ID_RE.match(project_id):
            raise NeedsError(400, "bad_args", "bad project_id")
        if status and status not in tiers.PLAN_STATUSES:
            raise NeedsError(400, "bad_args", "status must be todo, doing, done or blocked")
        args = {}
        if project_id:
            args["project_id"] = project_id
        if status:
            args["status"] = status
        rows, online, err = self._read("items", "plan_items", args, self._item,
                                       ("items", "plan_items"), MAX_ITEMS, cache_it=not args)
        if args and not online:              # the cache is unfiltered: apply the filter here
            rows = [r for r in rows if (not project_id or r.get("project_id") == project_id)
                    and (not status or r.get("status") == status)]
        out = self._view("items", rows, online, err)
        out["counts"] = {s: sum(1 for r in rows if r.get("status") == s) for s in tiers.PLAN_STATUSES}
        out["total"] = len(rows)
        return out

    def timeline(self, limit: int = 0) -> dict:
        if isinstance(limit, bool) or not isinstance(limit, int) or not 0 <= limit <= 200:
            raise NeedsError(400, "bad_args", "limit must be 1-200")
        args = {"limit": limit} if limit else {}
        rows, online, err = self._read("timeline", "plan_timeline", args, self._timeline_row,
                                       ("timeline", "events", "items"), MAX_TIMELINE, cache_it=not args)
        if limit:
            rows = rows[:limit]
        return self._view("timeline", rows, online, err)

    # ------------------------------------------------------------ mutation_id results (10 minutes)

    def _once(self, token_hash: str, mid: str, phash: str, fn):
        key = (token_hash, mid)
        while True:
            with self.mlock:
                now = time.time()
                for k in [k for k, e in self.muts.items() if now - e["at"] > MUTATION_TTL and e["done"].is_set()]:
                    del self.muts[k]
                e = self.muts.get(key)
                if e is None:
                    e = {"hash": phash, "done": threading.Event(), "result": None, "at": now}
                    self.muts[key] = e
                    mine = True
                else:
                    if e["hash"] != phash:
                        raise NeedsError(409, "mutation_id_reused", "this mutation_id was used for a different request")
                    mine = False
            if mine:
                break
            e["done"].wait(CALL_TIMEOUT + 4)
            if e["result"] is not None:
                return dict(e["result"], deduped=True)
            with self.mlock:                 # the first call failed: it dropped its entry; try for ourselves
                if self.muts.get(key) is e and not e["done"].is_set():
                    raise NeedsError(503, "busy", "the same request is still running")
        try:
            result = fn()
            e["result"], e["at"] = result, time.time()
            return result
        except BaseException:
            with self.mlock:
                if self.muts.get(key) is e:
                    del self.muts[key]
            raise
        finally:
            e["done"].set()

    # ------------------------------------------------------------ write validation

    @staticmethod
    def _body(d, allowed) -> dict:
        if not isinstance(d, dict):
            raise NeedsError(400, "bad_args", "a JSON object body is required")
        unknown = sorted(set(d) - allowed)
        if unknown:
            raise NeedsError(400, "bad_args", "unknown field: " + ", ".join(unknown[:5]))
        return d

    @staticmethod
    def _mutation_id(d: dict) -> str:
        mid = str(d.get("mutation_id") or "")
        if not MUT_RE.match(mid):
            raise NeedsError(400, "bad_args", "mutation_id (8-128 letters, digits, - _) is required")
        return mid

    @staticmethod
    def _id(v, what: str = "id") -> str:
        v = str(v or "")
        if not ID_RE.match(v) or ".." in v:
            raise NeedsError(400, "bad_args", f"bad {what}")
        return v

    @staticmethod
    def _text(d: dict, key: str, cap: int, required: bool = False, newlines: bool = False):
        """A validated app string, or None when the field is absent (update: leave it alone)."""
        if key not in d or d.get(key) is None:
            if required:
                raise NeedsError(400, "bad_args", f"{key} is required")
            return None
        v = d[key]
        if not isinstance(v, str):
            raise NeedsError(400, "bad_args", f"{key} must be a string")
        v = v.strip() if key == "title" else v
        if any(_bad_char(c) and not (newlines and c in "\n\t") for c in v):
            raise NeedsError(400, "bad_args", f"{key} has control characters")
        if len(v) > cap:
            raise NeedsError(400, "bad_args", f"{key} is too long (max {cap})")
        if required and not v:
            raise NeedsError(400, "bad_args", f"{key} is required")
        return v

    def _content(self, d: dict, action: str) -> dict:
        """The validated fields forwarded to mc-desk (mutation_id added by the caller)."""
        out = {}
        title = self._text(d, "title", MAX_TITLE, required=(action == "create"))
        if title is not None:
            if action == "update" and not title:
                raise NeedsError(400, "bad_args", "title must not be empty")
            out["title"] = title
        if "status" in d and d.get("status") is not None:
            if d["status"] not in tiers.PLAN_STATUSES:
                raise NeedsError(400, "bad_args", "status must be todo, doing, done or blocked")
            out["status"] = d["status"]
        for k in ("project_id", "chat_id"):
            if k in d:
                v = d.get(k)
                out[k] = "" if v is None or v == "" else self._id(v, k)
        for k in ("goal", "notes"):
            v = self._text(d, k, MAX_TEXT, newlines=True)
            if v is not None:
                out[k] = v
        return out

    @staticmethod
    def _expected_version(d: dict, required: bool):
        ev = d.get("expected_version")
        if ev is None:
            if required:
                raise NeedsError(400, "bad_args", "expected_version (a positive integer) is required")
            return None
        if not isinstance(ev, int) or isinstance(ev, bool) or ev < 1:
            raise NeedsError(400, "bad_args", "expected_version (a positive integer) is required")
        return ev

    def _verify(self, token_hash: str, action: str, iid: str, ev, mid: str, d: dict, tier: str, content: dict) -> str:
        try:
            ts = int(d.get("ts") or 0)
        except (TypeError, ValueError):
            raise NeedsError(400, "bad_args", "bad ts") from None
        sig = d.get("sig") or ""
        if not isinstance(sig, str):
            raise NeedsError(400, "bad_args", "bad sig")
        msg = f"plan|{action}|{iid or '-'}|{ev or 0}|{mid}|{ts}|{content_hash(content)}"
        try:
            self.claude.verify(token_hash, msg, sig, ts, tier=tier)
        except PermissionError as e:
            raise NeedsError(403, "fingerprint", str(e), tier=tier) from None
        return sig

    def _relay(self, sig: str, tool: str, args: dict) -> dict:
        try:
            out = self._call(tool, args)
        except NeedsError as e:
            # 4xx is mc-desk answering "no" (a version conflict, an unknown item): it is online, so the next read is fresh.
            self._mark(e.status < 500, e.code)
            if sig and e.status not in (400, 404, 409):
                self.claude.release_sig(sig)   # nothing was written: the stored signature may be tried again
            raise
        self._mark(True)
        return out

    def _upsert(self, item: dict) -> None:
        with self.lock:
            rows = [r for r in self.cache["items"] if r.get("id") != item.get("id")]
            rows.append(item)
            self.cache["items"] = rows
            self.at["items"] = time.time()
        self._persist()

    def _forget(self, iid: str) -> None:
        with self.lock:
            self.cache["items"] = [r for r in self.cache["items"] if r.get("id") != iid]
        self._persist()

    def _item_from(self, out: dict):
        raw = out.get("item") if isinstance(out.get("item"), dict) else (out if out.get("id") else None)
        return self._item(raw) if isinstance(raw, dict) else None

    def _write(self, token_hash: str, action: str, iid: str, d: dict, allowed) -> dict:
        d = self._body(d, allowed)
        mid = self._mutation_id(d)
        content = {} if action == "delete" else self._content(d, action)
        if action == "update" and not content:
            raise NeedsError(400, "bad_args", "nothing to update: send status and/or title")
        ev = self._expected_version(d, required=(action == "update"))
        tier = tiers.plan_tier(action, content.get("status"))
        if tier == "H":                      # unreachable after validation: fail closed anyway
            raise NeedsError(400, "bad_args", "unknown plan action or status")
        signed = dict(content)
        if iid:
            signed["id"] = iid
        if ev is not None:
            signed["expected_version"] = ev
        phash = hashlib.sha256(json.dumps({"action": action, **signed}, sort_keys=True,
                                          ensure_ascii=False).encode("utf-8")).hexdigest()

        def work():
            sig = self._verify(token_hash, action, iid, ev, mid, d, tier, signed)
            tool = {"create": "plan_item_create", "update": "plan_item_update",
                    "delete": "plan_item_delete"}[action]
            out = self._relay(sig, tool, dict(signed, mutation_id=mid))
            result = {"ok": True, "action": action, "tier": tier, "mc_online": True}
            if action == "delete":
                self._forget(iid)
                result.update(id=iid, deleted=True)
            else:
                item = self._item_from(out)
                if item is None:
                    # The daemon answered without the row: refetch so the app gets the real version.
                    rows, online, _ = self._read("items", "plan_items", {}, self._item,
                                                 ("items", "plan_items"), MAX_ITEMS)
                    item = next((r for r in rows if r.get("id") == (iid or out.get("id"))), None) if online else None
                if item is not None:
                    self._upsert(item)
                    result.update(id=item["id"], item=item)
                elif iid:
                    result["id"] = iid
            self.log("plan", f"Plan {action} from the phone"
                             + (f": {str(content.get('title') or content.get('status') or iid)[:60]}" if content or iid else ""))
            return result

        return self._once(token_hash, mid, phash, work)

    # ------------------------------------------------------------ writes

    def create_item(self, token_hash: str, d: dict) -> dict:
        return self._write(token_hash, "create", "", d, CREATE_FIELDS)

    def update_item(self, token_hash: str, iid: str, d: dict) -> dict:
        return self._write(token_hash, "update", self._id(iid), d, UPDATE_FIELDS)

    def delete_item(self, token_hash: str, iid: str, d: dict) -> dict:
        return self._write(token_hash, "delete", self._id(iid), d, DELETE_FIELDS)
