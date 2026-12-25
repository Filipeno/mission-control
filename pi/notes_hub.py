"""Notes relay: the phone's school-notes screens talk to mc-desk through mc-pi.

Same shape as plan_hub.py / needs_hub.py: mc-pi holds the mc-desk MAIN token (MCDESK_URL /
MCDESK_TOKEN in mc-pi.env, the same pair needs_hub.py and plan_hub.py use), the app never sees
it, and every error text passes through _redact(). Calls are POST {MCDESK_URL}/api/tools/<tool>
with "X-MC-Envelope: 1": notes.launcher, notes.search, notes.flashcards, notes.homework.

What the app gets (all behind the app bearer token):
  GET  /api/notes/school                 -> notes.launcher {}
  GET  /api/notes/search?q=              -> notes.search {"q": q}
  GET  /api/notes/flashcards?subject=    -> notes.flashcards {"subject": subject} ({} when absent)
  GET  /api/notes/homework               -> notes.homework {}
  POST /api/notes/homework               -> notes.homework {"action": "add", <content>}
  POST /api/notes/homework/{id}/done     -> notes.homework {"action": "done", "id": id}
  POST /api/notes/homework/done          same, with the id in the body ({"id": ..} or {"homework_id": ..})

The daemon's payload is passed through (its shape is mc-desk's to define) after a recursive
clean: strings lose control/bidi characters, are redacted and capped, nesting/list/dict sizes
are capped, and only JSON scalars survive. Reads add {mc_online, cached, age_s, error?} and
serve the last good answer for the same read from notes-cache.json when mc-desk is unreachable,
with the same 10 s circuit as plan_hub.

Writes are tier 0 (tiers.notes_tier: everyday, no fingerprint; a signature, if sent, must still
be valid). Signed message, recomputed from the received body:
  notes|homework-<create|done>|<id or ->|<mutation_id>|<ts>|<sha256 hex of the canonical JSON
  of the forwarded content (needs_hub.content_hash)>
Unknown fields and a malformed id/mutation_id are refused 400 before anything is relayed. A
result per mutation_id is kept 10 minutes and checked BEFORE the signature, so an app retry
after a lost response replays instead of writing twice (dedupe is Pi-side only, so
mc-desk can dedupe on its side as well).
"""
import hashlib
import http.client
import json
import math
import re
import socket
import threading
import time
import urllib.error
import urllib.request

import tiers
from needs_hub import ID_RE, MUT_RE, NeedsError, _NoRedirect, content_hash

CALL_TIMEOUT = 8            # every relay call; no automatic retry (as plan_hub)
MUTATION_TTL = 600          # 10 minutes
CIRCUIT_S = 10              # after a failed call, reads serve the cache this long without calling mc-desk
CACHE_FILE = "notes-cache.json"
MAX_RESPONSE = 2_000_000
MAX_CACHE_ENTRIES = 50      # distinct reads kept (school / homework / per-q / per-subject)
MAX_QUERY = 500
MAX_SUBJECT = 200
MAX_TITLE = 500
MAX_TEXT = 4000             # notes / description
MAX_DEPTH = 8
MAX_LIST = 1000
MAX_KEYS = 200
MAX_STR = 20_000            # one daemon string (a note body / flashcard back) after cleaning
CREATE_FIELDS = frozenset(("title", "text", "subject", "due", "due_at", "deadline",
                           "notes", "description", "mutation_id", "ts", "sig"))
DONE_FIELDS = frozenset(("id", "homework_id", "done", "mutation_id", "ts", "sig"))
_ERR_RE = re.compile(r"^[a-z0-9_]{1,60}$")
_BIDI = frozenset("\u061c\u200e\u200f\u202a\u202b\u202c\u202d\u202e\u2066\u2067\u2068\u2069")


def _bad_char(c: str) -> bool:
    """Control (incl. C1), bidi-override or a lone surrogate: dropped from daemon text, refused in app text."""
    o = ord(c)
    return o < 32 or 127 <= o <= 159 or 0xD800 <= o <= 0xDFFF or c in _BIDI


class NotesHub:
    def __init__(self, cfg: dict, load_json, save_json, claude, log=None, opener=None):
        self.url = str(cfg.get("MCDESK_URL") or "").strip().rstrip("/")
        self._token = str(cfg.get("MCDESK_TOKEN") or "").strip()
        self.load, self.save = load_json, save_json
        self.claude = claude
        self.log = log or (lambda kind, text: None)
        self.opener = opener or urllib.request.build_opener(_NoRedirect)
        self.lock = threading.RLock()   # _read holds it while _view re-reads the cache stamp
        self.mlock = threading.Lock()
        self.muts = {}                       # (token hash, mutation_id) -> {"hash", "done", "result", "at"}
        c = load_json(CACHE_FILE, {})
        c = c if isinstance(c, dict) else {}
        # read key -> {"at": epoch seconds, "payload": cleaned daemon answer}
        self.cache = {k: v for k, v in c.items()
                      if isinstance(k, str) and isinstance(v, dict) and isinstance(v.get("payload"), dict)}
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
            raise NeedsError(404, "not_configured", "notes relay is not configured")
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
        detail = self._clean_str(body.get("detail"), 300)
        if code in (401, 403):
            return NeedsError(502, "relay_auth", "mc-desk refused mc-pi's relay credentials")   # never 401 to the app
        if code in (400, 404, 409, 429):
            # The error code is daemon text too: a token echoed there must fall back to the generic code.
            if self._token and (self._token in err or (len(err) >= 12 and err in self._token)):
                err = ""
            if not _ERR_RE.match(err):
                err = {400: "bad_request", 404: "not_found", 409: "conflict", 429: "rate_limited"}[code]
            return NeedsError(code, err, detail)
        return NeedsError(502, "relay_error", f"mc-desk answered {code}")

    # ------------------------------------------------------------ cleaning daemon payloads

    def _clean_str(self, v, cap: int = MAX_STR) -> str:
        # Strip, then redact, then cap (plan_hub's order: capping first could leak a token fragment).
        if not isinstance(v, str):
            return ""
        s = "".join(c for c in v if not _bad_char(c) or c in "\n\t")
        return self._redact(s)[:cap]

    def _clean(self, v, depth: int = 0):
        """A daemon value made safe for the phone: JSON scalars only, text cleaned/redacted/capped,
        containers capped. Anything else (or nesting past MAX_DEPTH) becomes None."""
        if v is None or isinstance(v, bool):
            return v
        if isinstance(v, (int, float)):
            return v if not isinstance(v, float) or math.isfinite(v) else None
        if isinstance(v, str):
            return self._clean_str(v)
        if depth >= MAX_DEPTH:
            return None
        if isinstance(v, list):
            return [self._clean(x, depth + 1) for x in v[:MAX_LIST]]
        if isinstance(v, dict):
            out = {}
            for k, x in list(v.items())[:MAX_KEYS]:
                if isinstance(k, str):
                    out[self._clean_str(k, 200)] = self._clean(x, depth + 1)
            return out
        return None

    def _payload(self, out: dict) -> dict:
        cleaned = self._clean(out)
        return cleaned if isinstance(cleaned, dict) else {}

    # ------------------------------------------------------------ cache + circuit

    def _mark(self, online: bool, error: str = "") -> None:
        with self.lock:
            self.online = online
            self.last_error = "" if online else error
            self.down_until = 0.0 if online else time.monotonic() + CIRCUIT_S

    def _persist(self) -> None:
        with self.lock:
            snap = dict(self.cache)
        self.save(CACHE_FILE, snap)

    def _store(self, key: str, payload: dict) -> None:
        with self.lock:
            self.cache[key] = {"at": time.time(), "payload": payload}
            while len(self.cache) > MAX_CACHE_ENTRIES:      # drop the oldest reads first
                oldest = min(self.cache, key=lambda k: self.cache[k].get("at") or 0)
                del self.cache[oldest]
        self._persist()

    def _view(self, key: str, payload: dict, online: bool, error: str) -> dict:
        with self.lock:
            at = (self.cache.get(key) or {}).get("at")
        out = dict(payload)
        out.update(mc_online=online, cached=not online,
                   age_s=None if not isinstance(at, (int, float)) else max(0, int(time.time() - at)))
        if not online:
            out["error"] = error or "mc_offline"
        return out

    def _read(self, key: str, tool: str, args: dict) -> dict:
        """Fresh daemon payload, or the last good one for this read when mc-desk can't be reached."""
        if time.monotonic() < self.down_until:
            with self.lock:
                entry = self.cache.get(key) or {}
                return self._view(key, dict(entry.get("payload") or {}), False, self.last_error or "mc_offline")
        try:
            out = self._call(tool, args)
        except NeedsError as e:
            self._mark(False, e.code)
            with self.lock:
                entry = self.cache.get(key) or {}
                return self._view(key, dict(entry.get("payload") or {}), False, e.code)
        payload = self._payload(out)
        self._mark(True)
        self._store(key, payload)
        return self._view(key, payload, True, "")

    # ------------------------------------------------------------ reads

    @staticmethod
    def _arg(v, what: str, cap: int, required: bool = False) -> str:
        v = str(v or "").strip()
        if required and not v:
            raise NeedsError(400, "bad_args", f"{what} is required")
        if len(v) > cap:
            raise NeedsError(400, "bad_args", f"{what} is too long (max {cap})")
        if any(_bad_char(c) for c in v):
            raise NeedsError(400, "bad_args", f"{what} has control characters")
        return v

    def school(self) -> dict:
        return self._read("school", "notes.launcher", {})

    def search(self, q: str = "") -> dict:
        q = self._arg(q, "q", MAX_QUERY, required=True)
        return self._read("search:" + q, "notes.search", {"q": q})

    def flashcards(self, subject: str = "") -> dict:
        subject = self._arg(subject, "subject", MAX_SUBJECT)
        args = {"subject": subject} if subject else {}
        return self._read("flashcards:" + subject, "notes.flashcards", args)

    def homework(self) -> dict:
        return self._read("homework", "notes.homework", {})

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
    def _text(d: dict, key: str, cap: int, newlines: bool = False):
        """A validated app string, or None when the field is absent/None."""
        if key not in d or d.get(key) is None:
            return None
        v = d[key]
        if not isinstance(v, str):
            raise NeedsError(400, "bad_args", f"{key} must be a string")
        v = v.strip() if key in ("title", "subject") else v
        if any(_bad_char(c) and not (newlines and c in "\n\t") for c in v):
            raise NeedsError(400, "bad_args", f"{key} has control characters")
        if len(v) > cap:
            raise NeedsError(400, "bad_args", f"{key} is too long (max {cap})")
        return v

    def _create_content(self, d: dict) -> dict:
        """The validated fields forwarded to mc-desk, exactly as the app named them."""
        out = {}
        for k, cap, nl in (("title", MAX_TITLE, False), ("text", MAX_TEXT, True),
                           ("subject", MAX_SUBJECT, False), ("due", 100, False),
                           ("due_at", 100, False), ("deadline", 100, False),
                           ("notes", MAX_TEXT, True), ("description", MAX_TEXT, True)):
            v = self._text(d, k, cap, newlines=nl)
            if v is not None:
                out[k] = v
        if not (out.get("title") or out.get("text")):
            raise NeedsError(400, "bad_args", "title (or text) is required")
        # mc-desk notes.homework schema: {action,subject,title,due,id} only.
        fwd = {"title": out.get("title") or out.get("text")}
        for k in ("subject", "due"):
            if k in out:
                fwd[k] = out[k]
        return fwd

    def _verify(self, token_hash: str, action: str, iid: str, mid: str, d: dict, tier: str, content: dict) -> str:
        try:
            ts = int(d.get("ts") or 0)
        except (TypeError, ValueError):
            raise NeedsError(400, "bad_args", "bad ts") from None
        sig = d.get("sig") or ""
        if not isinstance(sig, str):
            raise NeedsError(400, "bad_args", "bad sig")
        msg = f"notes|homework-{action}|{iid or '-'}|{mid}|{ts}|{content_hash(content)}"
        try:
            self.claude.verify(token_hash, msg, sig, ts, tier=tier)
        except PermissionError as e:
            raise NeedsError(403, "fingerprint", str(e), tier=tier) from None
        return sig

    def _write(self, token_hash: str, action: str, iid: str, d: dict, allowed) -> dict:
        d = self._body(d, allowed)
        mid = self._mutation_id(d)
        if action == "create":
            content = self._create_content(d)
        else:
            if "done" in d and d.get("done") is not True:
                raise NeedsError(400, "bad_args", "done must be true")
            content = {"id": iid}
        tier = tiers.notes_tier("homework-" + action)
        if tier == "H":                      # unreachable after validation: fail closed anyway
            raise NeedsError(400, "bad_args", "unknown notes action")
        phash = hashlib.sha256(json.dumps({"action": action, **content}, sort_keys=True,
                                          ensure_ascii=False).encode("utf-8")).hexdigest()

        def work():
            sig = self._verify(token_hash, action, iid, mid, d, tier, content)
            try:
                out = self._call("notes.homework", dict(content, action="add" if action == "create" else action))
            except NeedsError as e:
                self._mark(e.status < 500, e.code)   # 4xx is mc-desk answering "no": it is online
                if sig and e.status not in (400, 404, 409):
                    self.claude.release_sig(sig)   # nothing was written: the stored signature may be tried again
                raise
            self._mark(True)
            with self.lock:                  # the cached homework list is stale now; refetch on next read
                self.cache.pop("homework", None)
            self._persist()
            result = {"ok": True, "action": action, "tier": tier, "mc_online": True}
            result.update(self._payload(out))
            result.update(ok=True, action=action, tier=tier, mc_online=True)   # ours win over daemon echoes
            if iid:
                result["id"] = iid
            self.log("notes", f"Homework {action} from the phone")
            return result

        return self._once(token_hash, mid, phash, work)

    # ------------------------------------------------------------ writes

    def create_homework(self, token_hash: str, d: dict) -> dict:
        return self._write(token_hash, "create", "", d, CREATE_FIELDS)

    def done_homework(self, token_hash: str, iid: str, d: dict) -> dict:
        """POST /api/notes/homework/{id}/done, or /api/notes/homework/done with iid="" and the id in the body."""
        if not iid:
            d = d if isinstance(d, dict) else {}
            iid = d.get("id") or d.get("homework_id") or ""
        return self._write(token_hash, "done", self._id(iid), d, DONE_FIELDS)
