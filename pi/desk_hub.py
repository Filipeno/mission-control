"""Desk relay: starting mc-desk chats from the phone through mc-pi (the "New chat" sheet).

mc-pi holds mc-desk's MAIN token (MCDESK_URL / MCDESK_TOKEN in mc-pi.env, the same pair needs_hub.py uses).
The Android app never sees it: it talks to mc-pi with its own app bearer token, and mc-pi forwards exactly
these calls to the daemon, with only the validated fields and no app headers:

  GET  /api/desk/engines          -> daemon GET  /api/engines          (read; app bearer only, like GET /api/needs)
  GET  /api/desk/chats            -> daemon GET  /api/chats            (read; chat summaries, sanitised, incl. auto)
  POST /api/desk/chats            -> daemon POST /api/chats            (tier 0: no fingerprint)
  POST /api/desk/chats/{id}/auto  -> daemon POST /api/chats/{id}/auto  (tier 0: arm and disarm)
  POST /api/desk/local/load       -> daemon POST /api/local/load       (tier 0: no fingerprint)
  GET  /api/desk/local/load       -> daemon GET  /api/local/load       (read; app bearer only)
  GET  /api/desk/commands         -> daemon GET  /api/commands         (read; slash-command registry, sanitised)
  GET  /api/desk/usage            -> daemon GET  /api/usage + /api/usage/history?days=30 folded in (read; quota, sanitised)
  GET  /api/desk/chats/{id}/queue -> daemon GET  /api/chats/{id}/queue (read; queued messages, sanitised)
  POST /api/desk/chats/{id}/queue -> daemon POST /api/chats/{id}/queue (send-or-queue; tier 0, like a message)
  POST /api/desk/chats/{id}/queue/{qid}
                                  -> daemon POST .../queue/{qid}       (all tier 0)

POST body: {engine, model, folder, title, first_message, effort, auto, mutation_id, ts, sig}; unknown fields
are refused. `auto` (per-chat AUTO mode: the chat auto-allows its tool approvals and answers its own
questions, so it can run overnight) is a bool; an old app that sends no `auto` still works - the signed
content then is the old six fields and nothing about auto is forwarded. Signed message (tiers.new_chat_tier() == "0": no fingerprint, Filip 2026-12-18; sig may be ""):

  desk-chat|<mutation_id>|<ts>|<sha256 hex of the canonical JSON of
                                 {engine, model, folder, title, first_message, effort, auto}>

canonical JSON = needs_hub.content_hash (sorted keys, (",", ":") separators, UTF-8, no ASCII escaping).
claude_hub.verify() makes each signature single-use, so a replayed body is refused; a successful result is
also kept per mutation_id for 10 minutes (checked before the signature, like needs_hub._once) so an app retry
after a lost response replays the result instead of starting a second chat. The mutation_id is forwarded too:
the daemon dedupes the same id + payload itself and 409s a different payload.

Toggling a live chat's AUTO mode is its own signed mutation, {auto, mutation_id, ts, sig} over
"desk-chat-auto|<mutation_id>|<ts>|<content_hash({chat_id, auto})>" (tiers.chat_auto_tier: arm and
disarm are both "0", Filip 2026-12-18; sig may be "").
The same 10-minute mutation replay cache as chats applies (separate cache). Forwarded to the daemon:
exactly {auto, mutation_id}; the daemon's answer must echo the same chat id and the requested auto bool,
anything else is a 502 relay_bad_response, never passed through for the app to guess at.

The local engine lists every registry model (note / tok_s / ctx / spec / tuned / bench passed through
sanitised, loaded_id on the engine). Loading a not-loaded local model from the sheet is its own signed call,
{model, mutation_id, ts, sig} over "desk-local-load|<mutation_id>|<ts>|<content_hash({model})>"
(tiers.local_load_tier() == "0": no fingerprint, Filip 2026-12-18, like a PC mode change).
Before forwarding, the Pi fetches the daemon's engines and validates the model against the local engine ids
it received; it then forwards exactly {model}. The load is async on the daemon (202 loading|loaded); the app
polls GET /api/desk/local/load. The same 10-minute mutation replay cache as chats applies (separate cache).

Queued messages and the slash-command registry ride the same relay. The two reads are app-bearer only,
sanitised like engines/chats (queue items keep only qid/text/origin/created_at, text capped and redacted
with newlines kept; commands keep only name/args/description/engines). Queue mutations are signed like the
AUTO toggle, {text|action,text?,to?, mutation_id, ts, sig} over
"desk-chat-queue-add|<mutation_id>|<ts>|<content_hash({chat_id, text})>" for an add and
"desk-chat-queue|<mutation_id>|<ts>|<content_hash({chat_id, qid, action, text?, to?})>" for an action
(tiers.chat_queue_tier: every queue op is "0", Filip 2026-12-18). Exactly {text} / {action, text?, to?} is forwarded (no mutation_id: the daemon's
queue bodies have no such field); the 10-minute mutation replay cache is Pi-side only (one cache for both
queue mutations). The daemon must echo the same chat id and a well-shaped queue (and, for an add, a boolean
queued plus a qid when queued) - anything else is a 502 relay_bad_response and the signature is released.
A chat may also be created with an empty first_message (the sheet's prompt is optional; the daemon
preloads and lands idle) - "" is the only relaxation, whitespace-only is still refused.
Slash commands in message text (/auto on, /model <id>, /clear) execute daemon-side with the Pi's
main token: everyday since Filip 2026-12-18 removed the fingerprint for them (the 6i tier_h_command
refusal is gone).

Claude sessions already have their list / send (GET /api/sessions, POST /api/sessions/{sid}/message via the
PC helper); this relay adds engine discovery, chat creation, the mc-desk chat list (summaries only, so the
phone can show each chat's AUTO state) and the AUTO toggle against mc-desk. Contract: docs/desk-chats.md.
The daemon token is never logged, echoed or returned: every error text passes through _redact().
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
import urllib.parse
import urllib.request

import tiers
from needs_hub import MUT_RE, NeedsError, _NoRedirect, content_hash

ENGINES_TIMEOUT = 8         # a read, like needs_hub.CALL_TIMEOUT
CREATE_TIMEOUT = 15         # starting a chat can queue behind the daemon; no automatic retry either way
MUTATION_TTL = 600          # 10 minutes, as in needs_hub
MAX_RESPONSE = 1_000_000
ENGINES = ("claude", "local", "codex", "gemini")
EFFORTS = ("", "low", "medium", "high", "xhigh")
CONTENT_FIELDS = ("engine", "model", "folder", "title", "first_message", "effort")
# `auto` is optional in the body (old app): when present it joins the signed content and is forwarded.
BODY_FIELDS = frozenset(CONTENT_FIELDS + ("auto", "mutation_id", "ts", "sig"))
LOAD_FIELDS = frozenset(("model", "mutation_id", "ts", "sig"))
AUTO_FIELDS = frozenset(("auto", "mutation_id", "ts", "sig"))
QUEUE_ADD_FIELDS = frozenset(("text", "mutation_id", "ts", "sig"))
QUEUE_ACTION_FIELDS = frozenset(("action", "text", "to", "mutation_id", "ts", "sig"))
QUEUE_ACTIONS = ("edit", "remove", "move", "send_now")
CKPT_RESTORE_FIELDS = frozenset(("mode", "mutation_id", "ts", "sig"))
CKPT_MODES = ("files", "conversation", "both")
MAX_CHECKPOINTS = 100
_CKPT_ID_RE = re.compile(r"^[0-9a-f]{7,64}$")
MAX_QUEUE = 20                      # queued messages per chat (the daemon's cap); `to` is 0-based into it
QUEUE_ORIGINS = ("web", "phone", "hub", "")
MAX_COMMANDS = 64                   # slash commands per registry answer; the daemon's order is kept
MAX_CHATS = 100                     # chat summaries per list answer; the daemon's order is kept
# A chat id the phone may toggle: the needs_hub id shape. ".." is refused separately (path games).
CHAT_ID_RE = re.compile(r"^[A-Za-z0-9_.-]{1,80}$")
_STAMP_RE = re.compile(r"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d+)?(Z|[+-]\d{2}:\d{2})$")
LOAD_STATES = ("idle", "loading", "loaded", "failed")   # daemon load status; a POST answers loading|loaded
MAX_TITLE = 120
MAX_FIRST_MESSAGE = 64 * 1024       # bytes of UTF-8, as the daemon counts it
MAX_MODEL = 128
MAX_FOLDER = 1024
_ID_RE = re.compile(r"^[A-Za-z0-9_-]{1,40}$")
_ERR_RE = re.compile(r"^[a-z0-9_]{1,60}$")
# Absolute folder shapes the Pi accepts; the daemon is the authority on allowed roots + junction resolution.
_FOLDER_RE = re.compile(r"^(?:[A-Za-z]:[\\/]|\\\\[^\\/]+[\\/][^\\/]+|//[^/]+/[^/]+|/)")


_BIDI = frozenset("\u061c\u200e\u200f\u202a\u202b\u202c\u202d\u202e\u2066\u2067\u2068\u2069")


def _bad_char(c: str) -> bool:
    """Control (incl. C1), bidi-override (path/title spoofing) or a lone surrogate (JSON can carry one;
    it would crash every UTF-8 encode downstream instead of being a clean 400)."""
    o = ord(c)
    return o < 32 or 127 <= o <= 159 or 0xD800 <= o <= 0xDFFF or c in _BIDI


def _control(s: str, allowed: str = "") -> bool:
    return any(_bad_char(c) and c not in allowed for c in s)


def _strip(v) -> str:
    """A daemon string with control/bidi characters dropped; anything that is not a string becomes ""."""
    if not isinstance(v, str):
        return ""
    return "".join(c for c in v if not _bad_char(c))


class DeskHub:
    def __init__(self, cfg: dict, claude, log=None, opener=None):
        self.url = str(cfg.get("MCDESK_URL") or "").strip().rstrip("/")
        self._token = str(cfg.get("MCDESK_TOKEN") or "").strip()
        self.claude = claude
        self.log = log or (lambda kind, text: None)
        self.opener = opener or urllib.request.build_opener(_NoRedirect)
        self._create_lock = threading.Lock()   # creates are serial: one user, and it closes the dedupe race
        self._muts = {}                        # (token hash, mutation_id) -> {"hash", "result", "at"}
        self._load_lock = threading.Lock()     # loads likewise, in their own cache (a chat id never replays a load)
        self._load_muts = {}
        self._auto_lock = threading.Lock()     # AUTO toggles likewise, in their own cache
        self._auto_muts = {}
        self._queue_lock = threading.Lock()    # queue add/action likewise, sharing one cache (a mutation_id
        self._queue_muts = {}                  # used for an add can never replay as an action, or vice versa)

    @property
    def configured(self) -> bool:
        return bool(self.url.startswith(("http://", "https://")) and self._token)

    def _redact(self, s) -> str:
        s = str(s)
        return s.replace(self._token, "***") if self._token else s

    # ------------------------------------------------------------ transport

    def _call(self, method: str, path: str, body, timeout: float):
        """One daemon call -> (status, dict). Raises NeedsError with the status the APP should see
        (never the daemon's 401/403). 400/409/429 pass through with the daemon's error envelope
        (429 is the load rate limit; for chats it likewise reaches the app as 429, not a 502)."""
        if not self.configured:
            raise NeedsError(404, "not_configured", "desk relay is not configured")
        headers = {"Authorization": "Bearer " + self._token, "Accept": "application/json"}
        data = None
        if body is not None:
            data = json.dumps(body, ensure_ascii=False).encode("utf-8")
            headers["Content-Type"] = "application/json"
        req = urllib.request.Request(self.url + path, data=data, method=method, headers=headers)
        try:
            with self.opener.open(req, timeout=timeout) as r:
                status, raw = r.status, r.read(MAX_RESPONSE)
        except urllib.error.HTTPError as e:
            try:
                out = json.loads(e.read(100_000) or b"{}")
            except (ValueError, OSError, RecursionError):
                out = {}
            raise self._map_http(e.code, out if isinstance(out, dict) else {}) from None
        except (urllib.error.URLError, OSError, socket.timeout, http.client.HTTPException) as e:
            raise NeedsError(503, "mc_offline", self._redact(getattr(e, "reason", e))[:200]) from None
        if not 200 <= status < 300:
            raise self._map_http(status, {})
        try:
            out = json.loads(raw or b"{}")
        except (ValueError, RecursionError):   # deeply nested daemon JSON must not crash the route
            raise NeedsError(502, "relay_bad_response", "mc-desk answered with something that is not JSON") from None
        if not isinstance(out, dict):
            raise NeedsError(502, "relay_bad_response", "mc-desk answered with something that is not an object")
        return status, out

    def _map_http(self, code: int, body: dict) -> NeedsError:
        err = str(body.get("error") or "")
        detail = self._clean(body.get("detail"), 300)
        if code in (401, 403):
            return NeedsError(502, "relay_auth", "mc-desk refused mc-pi's relay credentials")   # never 401 to the app
        if code in (400, 409, 429):
            # The error code is daemon text too: a token echoed there (or a long fragment of it, when the
            # token itself is longer than a code may be) must fall back to the generic code, never pass.
            if self._token and (self._token in err or (len(err) >= 12 and err in self._token)):
                err = ""
            if not _ERR_RE.match(err):
                err = {400: "bad_request", 409: "conflict", 429: "rate_limited"}[code]
            return NeedsError(code, err, detail)
        return NeedsError(502, "relay_error", f"mc-desk answered {code}")

    # ------------------------------------------------------------ GET /api/desk/engines

    def _clean(self, v, cap: int) -> str:
        # Strip, then redact, then cap: stripping first or "tok\x01en" reassembles past the redaction,
        # and capping before redacting would leak the token fragment that straddles the cap boundary.
        return self._redact(_strip(v))[:cap]

    def _clean_text(self, v, cap: int) -> str:
        """_clean for message text: tabs/newlines survive (a queued message is multiline), every other
        control/bidi character is dropped, then redacted, then capped - same order as _clean."""
        if not isinstance(v, str):
            return ""
        kept = "".join(c for c in v if c in "\t\n\r" or not _bad_char(c))
        return self._redact(kept)[:cap]

    def _clean_bench(self, v):
        """A model's bench object, or None: tests (<=20, name+result required) / speed_notes / good_for,
        strings capped and redacted, unknown fields dropped. Anything malformed is dropped, never an error."""
        if not isinstance(v, dict):
            return None
        bench = {}
        raw_tests = v.get("tests") if isinstance(v.get("tests"), list) else []
        tests = []
        for t in raw_tests[:20]:
            if not isinstance(t, dict):
                continue
            name, result = self._clean(t.get("name"), 120), self._clean(t.get("result"), 200)
            if not name or not result:
                continue
            test = {"name": name, "result": result}
            for k, cap in (("note", 500), ("date", 32)):
                if self._clean(t.get(k), cap):
                    test[k] = self._clean(t.get(k), cap)
            tests.append(test)
        if tests:
            bench["tests"] = tests
        for k, cap in (("speed_notes", 500), ("good_for", 200)):
            if self._clean(v.get(k), cap):
                bench[k] = self._clean(v.get(k), cap)
        return bench or None

    def _clean_model(self, m):
        """One daemon model, or None. Optional registry fields (note/tok_s/ctx/spec/tuned/bench) are passed
        through only when well-typed; a malformed one is dropped, not coerced (bool is not a number)."""
        if not isinstance(m, dict) or not self._clean(m.get("id"), MAX_MODEL):
            return None
        model = {"id": self._clean(m.get("id"), MAX_MODEL), "label": self._clean(m.get("label"), 80),
                 "loaded": m.get("loaded") is True}
        if self._clean(m.get("note"), 200):
            model["note"] = self._clean(m.get("note"), 200)
        tok_s = m.get("tok_s")
        if isinstance(tok_s, list) and tok_s:
            speeds = tok_s[:8]              # capped; entries past the cap are ignored, not validated
            if all(isinstance(x, (int, float)) and not isinstance(x, bool) and 0 < x < 10000
                   for x in speeds):        # the range check also refuses NaN/inf and huge ints
                model["tok_s"] = list(speeds)
        ctx = m.get("ctx")
        if isinstance(ctx, int) and not isinstance(ctx, bool) and 0 <= ctx <= 10_000_000:
            model["ctx"] = ctx
        for k in ("spec", "tuned"):
            if isinstance(m.get(k), bool):
                model[k] = m[k]
        bench = self._clean_bench(m.get("bench"))
        if bench:
            model["bench"] = bench
        return model

    def engines(self) -> dict:
        _, out = self._call("GET", "/api/engines", None, ENGINES_TIMEOUT)
        engines = []
        raw = out.get("engines") if isinstance(out.get("engines"), list) else []
        for e in raw[:16]:
            if not isinstance(e, dict) or not isinstance(e.get("id"), str) or not _ID_RE.match(e["id"]):
                continue
            raw_models = e.get("models") if isinstance(e.get("models"), list) else []
            models = [x for x in (self._clean_model(m) for m in raw_models[:64]) if x]
            raw_efforts = e.get("efforts") if isinstance(e.get("efforts"), list) else []
            efforts = [x for x in dict.fromkeys(x for x in raw_efforts if isinstance(x, str)) if x in EFFORTS and x]
            engines.append({"id": e["id"], "label": self._clean(e.get("label"), 80) or e["id"],
                            "good_for": self._clean(e.get("good_for"), 200), "available": e.get("available") is True,
                            "reason": self._clean(e.get("reason"), 300), "models": models, "efforts": efforts,
                            "default_model": self._clean(e.get("default_model"), MAX_MODEL),
                            "loaded_id": self._clean(e.get("loaded_id"), MAX_MODEL)})
        raw_roots = out.get("folder_roots") if isinstance(out.get("folder_roots"), list) else []
        roots = [r for r in (self._clean(x, MAX_FOLDER) for x in raw_roots[:16]) if r]
        return {"engines": engines, "folder_roots": roots}

    # ------------------------------------------------------------ chats (list, create, AUTO toggle)

    @staticmethod
    def _model_ok(model: str) -> bool:
        """A model id/name shape: never a flag or shell fragment. "" passes (a chat's default model);
        the load endpoint additionally requires non-empty."""
        return len(model) <= MAX_MODEL and not model.startswith("-") and not _control(model) \
            and not any(ch.isspace() or ch in "`$;|&<>'\"\\()" for ch in model)

    # ------------------------------------------------------------ GET /api/desk/chats

    def _clean_chat(self, raw):
        """One daemon chat summary, or None: only the known fields, strings cleaned/capped, `auto` only
        ever a real bool (anything else reads as off, never coerced from "true"/1). A row whose id the
        phone could not toggle back is dropped."""
        if not isinstance(raw, dict):
            return None
        cid = self._clean(raw.get("id"), 128)
        if not CHAT_ID_RE.match(cid) or ".." in cid:
            return None
        chat = {"id": cid, "engine": self._clean(raw.get("engine"), 40),
                "model": self._clean(raw.get("model"), MAX_MODEL), "effort": self._clean(raw.get("effort"), 16),
                "folder": self._clean(raw.get("folder"), MAX_FOLDER), "title": self._clean(raw.get("title"), 200),
                "state": self._clean(raw.get("state"), 40), "auto": raw.get("auto") is True}
        # last_activity (RFC3339 UTC) drives the phone's most-recent-first
        # order; only a well-shaped stamp passes, anything else is absent
        # (the row keeps its daemon position either way: chats() never
        # reorders).
        stamp = raw.get("last_activity")
        if isinstance(stamp, str) and _STAMP_RE.match(stamp):
            chat["last_activity"] = stamp
        # Round 6h header fields: context % (a real number 0-100, bool is not one) and agent
        # (agent, else engine). Absent on an old daemon: the keys stay absent, never invented.
        pct = raw.get("context_pct")
        if isinstance(pct, (int, float)) and not isinstance(pct, bool) and 0 <= pct <= 100:
            chat["context_pct"] = int(round(pct))
        agent = self._clean(raw.get("agent"), 60) or self._clean(raw.get("engine"), 60)
        if agent:
            chat["agent"] = agent
        # Round 6i: queued-message count (a real int within the daemon's per-chat cap, bool is not one).
        # Absent on an old daemon: the key stays absent, never invented.
        qcount = raw.get("queue_count")
        if isinstance(qcount, int) and not isinstance(qcount, bool) and 0 <= qcount <= MAX_QUEUE:
            chat["queue_count"] = qcount
        return chat

    def chats(self) -> dict:
        """GET /api/desk/chats -> {"chats": [sanitized summaries incl. auto]} (read, app bearer only)."""
        _, out = self._call("GET", "/api/chats", None, ENGINES_TIMEOUT)
        raw = out.get("chats") if isinstance(out.get("chats"), list) else []
        seen, chats = set(), []
        for item in raw[:MAX_CHATS]:
            chat = self._clean_chat(item)
            if chat and chat["id"] not in seen:
                seen.add(chat["id"])
                chats.append(chat)
        return {"chats": chats}

    # ------------------------------------------------------------ POST /api/desk/chats

    @staticmethod
    def _validate(d) -> dict:
        """The content fields, exactly as signed and forwarded; anything else is a 400 before any relay.
        The six string fields are required; `auto`, when present, must be a bool and joins the content
        (an old app without it signs/forwards the old six fields, so it keeps working)."""
        if not isinstance(d, dict):
            raise NeedsError(400, "bad_args", "a JSON object body is required")
        unknown = sorted(set(d) - BODY_FIELDS)
        if unknown:
            raise NeedsError(400, "bad_args", "unknown field(s): " + ", ".join(unknown)[:120])
        c = {}
        for k in CONTENT_FIELDS:
            if not isinstance(d.get(k), str):
                raise NeedsError(400, "bad_args", f"{k} (a string) is required")
            c[k] = d[k]
        if "auto" in d:
            if not isinstance(d["auto"], bool):
                raise NeedsError(400, "bad_args", "auto (a boolean) is required")
            c["auto"] = d["auto"]
        if c["engine"] not in ENGINES:
            raise NeedsError(400, "bad_args", "engine must be one of " + ", ".join(ENGINES))
        if c["effort"] not in EFFORTS:
            raise NeedsError(400, "bad_args", "effort must be one of " + ", ".join(e for e in EFFORTS if e) + " or empty")
        if len(c["title"]) > MAX_TITLE or _control(c["title"]):
            raise NeedsError(400, "bad_args", f"title must be at most {MAX_TITLE} characters, no control characters")
        # "" is allowed (round 6i: the prompt is optional, the daemon preloads and lands idle); a
        # whitespace-only message is still refused - empty means empty, not blank.
        if _control(c["first_message"], allowed="\t\n\r") \
                or (c["first_message"] and not c["first_message"].strip()) \
                or len(c["first_message"].encode("utf-8")) > MAX_FIRST_MESSAGE:
            raise NeedsError(400, "bad_args", "first_message must be empty or up to 64 KiB of UTF-8 text")
        if not DeskHub._model_ok(c["model"]):
            raise NeedsError(400, "bad_args", f"model must be at most {MAX_MODEL} characters, no spaces")
        folder = c["folder"]
        if len(folder) > MAX_FOLDER or _control(folder) or folder != folder.strip():
            raise NeedsError(400, "bad_args", "bad folder")
        if not folder:
            if c["engine"] != "local":
                raise NeedsError(400, "bad_args", "folder is required (only the local engine has a fixed folder)")
        elif folder.startswith(("\\\\?", "\\\\.", "//?/", "//./")) or not _FOLDER_RE.match(folder):
            # device paths (\\?\, \\.\pipe\...) bypass normal root checks on Windows: refuse at the Pi
            raise NeedsError(400, "bad_args", "folder must be an absolute Windows (drive or UNC) or POSIX path")
        return c

    def create_chat(self, token_hash: str, d) -> tuple:
        """POST /api/desk/chats -> (status, sanitized chat). Tier 0, validated fields only."""
        content = self._validate(d)
        mid = str(d.get("mutation_id") or "")
        if not MUT_RE.match(mid):
            raise NeedsError(400, "bad_args", "mutation_id (8-128 letters, digits, - _) is required")
        phash = hashlib.sha256(json.dumps(content, sort_keys=True, ensure_ascii=False).encode("utf-8")).hexdigest()
        with self._create_lock:
            now = time.time()
            self._muts = {k: e for k, e in self._muts.items() if now - e["at"] <= MUTATION_TTL}
            prev = self._muts.get((token_hash, mid))
            if prev is not None:
                if prev["hash"] != phash:
                    raise NeedsError(409, "mutation_id_reused", "this mutation_id was used for a different request")
                status, result = prev["result"]
                return status, dict(result, deduped=True)
            ts = d.get("ts")
            if not isinstance(ts, int) or isinstance(ts, bool) or not 0 <= ts <= 253402300799:   # huge ints crash verify's float math
                raise NeedsError(400, "bad_args", "bad ts")
            sig = self._sig(d)
            tier = tiers.new_chat_tier()
            try:
                self.claude.verify(token_hash, f"desk-chat|{mid}|{ts}|{content_hash(content)}", sig, ts, tier=tier)
            except PermissionError as e:
                raise NeedsError(403, "fingerprint", str(e), tier=tier) from None
            try:
                status, out = self._call("POST", "/api/chats", dict(content, mutation_id=mid), CREATE_TIMEOUT)
            except NeedsError as e:
                if sig and e.status not in (400, 409):
                    self.claude.release_sig(sig)   # nothing was started: the stored signature may be tried again
                raise
            chat = {"id": self._clean(out.get("id"), 128), "engine": self._clean(out.get("engine"), 40),
                    "model": self._clean(out.get("model"), MAX_MODEL), "effort": self._clean(out.get("effort"), 16),
                    "folder": self._clean(out.get("folder"), MAX_FOLDER), "title": self._clean(out.get("title"), 200),
                    "state": self._clean(out.get("state"), 40),
                    # The daemon's echo wins; no echo (older daemon) falls back to what was asked for.
                    "auto": out["auto"] if isinstance(out.get("auto"), bool) else content.get("auto", False)}
            if "auto" in out and not isinstance(out["auto"], bool):
                if sig:
                    self.claude.release_sig(sig)
                raise NeedsError(502, "relay_bad_response", "mc-desk returned a non-boolean auto")
            if not chat["id"]:
                if sig:
                    self.claude.release_sig(sig)   # same as any other relay failure: the signed body may retry
                raise NeedsError(502, "relay_bad_response", "mc-desk did not return a chat id")
            self._muts[(token_hash, mid)] = {"hash": phash, "result": (status, chat), "at": time.time()}
            self.log("claude", f"New {content['engine']} chat started from the phone"
                               + (" (AUTO on)" if chat["auto"] else ""))
            return status, chat

    # ------------------------------------------------------------ POST /api/desk/chats/{id}/auto

    def set_chat_auto(self, token_hash: str, chat_id: str, d) -> tuple:
        """POST /api/desk/chats/{id}/auto -> (status, {"id", "auto"}). Arm and disarm are tier 0
        (tiers.chat_auto_tier); exactly {auto, mutation_id} is forwarded. The daemon must echo the same
        chat id and the requested auto bool (flat, or nested under "chat" as a summary) - anything else
        is a 502, and the signature is released so the same signed body may retry (the toggle is
        idempotent and the mutation_id dedupes)."""
        if not isinstance(chat_id, str) or not CHAT_ID_RE.match(chat_id) or ".." in chat_id:
            raise NeedsError(400, "bad_args", "bad chat id")
        if not isinstance(d, dict):
            raise NeedsError(400, "bad_args", "a JSON object body is required")
        unknown = sorted(set(d) - AUTO_FIELDS)
        if unknown:
            raise NeedsError(400, "bad_args", "unknown field(s): " + ", ".join(unknown)[:120])
        auto = d.get("auto")
        if not isinstance(auto, bool):
            raise NeedsError(400, "bad_args", "auto (a boolean) is required")
        mid = str(d.get("mutation_id") or "")
        if not MUT_RE.match(mid):
            raise NeedsError(400, "bad_args", "mutation_id (8-128 letters, digits, - _) is required")
        content = {"chat_id": chat_id, "auto": auto}
        phash = content_hash(content)
        with self._auto_lock:
            now = time.time()
            self._auto_muts = {k: e for k, e in self._auto_muts.items() if now - e["at"] <= MUTATION_TTL}
            prev = self._auto_muts.get((token_hash, mid))
            if prev is not None:
                if prev["hash"] != phash:
                    raise NeedsError(409, "mutation_id_reused", "this mutation_id was used for a different request")
                status, result = prev["result"]
                return status, dict(result, deduped=True)
            ts = d.get("ts")
            if not isinstance(ts, int) or isinstance(ts, bool) or not 0 <= ts <= 253402300799:
                raise NeedsError(400, "bad_args", "bad ts")
            sig = self._sig(d)
            tier = tiers.chat_auto_tier(auto)
            try:
                self.claude.verify(token_hash, f"desk-chat-auto|{mid}|{ts}|{phash}", sig, ts, tier=tier)
            except PermissionError as e:
                raise NeedsError(403, "fingerprint", str(e), tier=tier) from None
            try:
                status, out = self._call("POST", f"/api/chats/{urllib.parse.quote(chat_id, safe='')}/auto",
                                         {"auto": auto, "mutation_id": mid}, CREATE_TIMEOUT)
                echoed = out.get("chat") if isinstance(out.get("chat"), dict) else out
                if self._clean(echoed.get("id"), 128) != chat_id or echoed.get("auto") is not auto:
                    raise NeedsError(502, "relay_bad_response",
                                     "mc-desk did not confirm the requested AUTO state for this chat")
            except NeedsError as e:
                if sig and e.status not in (400, 409):
                    self.claude.release_sig(sig)   # nothing was decided: the signed body may be tried again
                raise
            result = {"id": chat_id, "auto": auto}
            self._auto_muts[(token_hash, mid)] = {"hash": phash, "result": (status, result), "at": time.time()}
            self.log("claude", f"AUTO {'on' if auto else 'off'} for a chat from the phone")
            return status, result

    # ------------------------------------------------------------ local model load

    def _clean_load(self, out: dict, states) -> dict:
        """A daemon load status, sanitised to {state, model, loaded_id, error?}; an unrecognised state is
        a relay failure (502), never passed through for the app to guess at."""
        state = out.get("state") if isinstance(out.get("state"), str) else ""
        if state not in states:
            raise NeedsError(502, "relay_bad_response", "mc-desk returned an unknown load state")
        result = {"state": state, "model": self._clean(out.get("model"), MAX_MODEL),
                  "loaded_id": self._clean(out.get("loaded_id"), MAX_MODEL)}
        if self._clean(out.get("error"), 300):
            result["error"] = self._clean(out.get("error"), 300)
        return result

    def load_local(self, token_hash: str, d) -> tuple:
        """POST /api/desk/local/load -> (status, sanitized load status). Tier 0, exactly {model} forwarded.

        The model is validated twice: its shape here, then against the local engine ids of a fresh daemon
        GET /api/engines (unknown -> 400 bad_args, the load endpoint is not called). Signature release,
        mirroring create_chat: released when nothing was decided (daemon unreachable / relay failure, or the
        Pi-side unknown-model refusal, so the same signed body may retry), NOT released on a daemon
        400/409/429 answer - the daemon decided, and a retry (e.g. after the rate limit) re-signs."""
        if not isinstance(d, dict):
            raise NeedsError(400, "bad_args", "a JSON object body is required")
        unknown = sorted(set(d) - LOAD_FIELDS)
        if unknown:
            raise NeedsError(400, "bad_args", "unknown field(s): " + ", ".join(unknown)[:120])
        model = d.get("model")
        if not isinstance(model, str) or not model or not self._model_ok(model):
            raise NeedsError(400, "bad_args", f"model (1-{MAX_MODEL} characters, no spaces) is required")
        mid = str(d.get("mutation_id") or "")
        if not MUT_RE.match(mid):
            raise NeedsError(400, "bad_args", "mutation_id (8-128 letters, digits, - _) is required")
        phash = content_hash({"model": model})
        with self._load_lock:
            now = time.time()
            self._load_muts = {k: e for k, e in self._load_muts.items() if now - e["at"] <= MUTATION_TTL}
            prev = self._load_muts.get((token_hash, mid))
            if prev is not None:
                if prev["hash"] != phash:
                    raise NeedsError(409, "mutation_id_reused", "this mutation_id was used for a different request")
                status, result = prev["result"]
                return status, dict(result, deduped=True)
            ts = d.get("ts")
            if not isinstance(ts, int) or isinstance(ts, bool) or not 0 <= ts <= 253402300799:
                raise NeedsError(400, "bad_args", "bad ts")
            sig = self._sig(d)
            tier = tiers.local_load_tier()
            try:
                self.claude.verify(token_hash, f"desk-local-load|{mid}|{ts}|{phash}", sig, ts, tier=tier)
            except PermissionError as e:
                raise NeedsError(403, "fingerprint", str(e), tier=tier) from None
            forwarded = False
            try:
                known = [m["id"] for e in self.engines()["engines"] if e["id"] == "local" for m in e["models"]]
                if model not in known:
                    raise NeedsError(400, "bad_args", "unknown local model")
                forwarded = True
                status, out = self._call("POST", "/api/local/load", {"model": model}, CREATE_TIMEOUT)
                result = self._clean_load(out, ("loading", "loaded"))
                if result["model"] and result["model"] != model:
                    raise NeedsError(502, "relay_bad_response", "mc-desk answered for a different model")
            except NeedsError as e:
                # Release unless the forwarded load itself got a daemon 400/409/429 answer. Failures before
                # forwarding (engines fetch, unknown model) and relay failures decided nothing on the PC;
                # a malformed success also releases, as retrying the same model load is idempotent.
                if sig and not (forwarded and e.status in (400, 409, 429)):
                    self.claude.release_sig(sig)
                raise
            result["model"] = model
            self._load_muts[(token_hash, mid)] = {"hash": phash, "result": (status, result), "at": time.time()}
            self.log("claude", f"Local model {model} load requested from the phone")
            return status, result

    def load_status(self) -> dict:
        """GET /api/desk/local/load -> sanitized {state, model, loaded_id, error?} (read, app bearer only)."""
        _, out = self._call("GET", "/api/local/load", None, ENGINES_TIMEOUT)
        return self._clean_load(out, LOAD_STATES)

    # ------------------------------------------------------------ GET /api/desk/usage (quota dashboard)

    @staticmethod
    def _num(v, lo, hi):
        """A real finite number in [lo, hi] (bool is not one), else None - unknown stays unknown."""
        if isinstance(v, bool) or not isinstance(v, (int, float)) or not math.isfinite(v) or not lo <= v <= hi:
            return None
        return v

    @classmethod
    def _count(cls, v):
        """A non-negative count (integral float ok), else None."""
        n = cls._num(v, 0, 10 ** 15)
        return int(n) if n is not None and float(n).is_integer() else None

    @staticmethod
    def _bool_or_none(v):
        return v if isinstance(v, bool) else None

    def _stamp_or_epoch(self, v):
        """A timestamp the app can read: a well-shaped ISO stamp or epoch seconds/millis, else None."""
        if isinstance(v, str) and _STAMP_RE.match(v):
            return v
        return self._num(v, 1, 253402300799000)

    def _clean_usage_row(self, raw):
        """One aggregates/series row (engine+model sums + cost); None if not an object.
        cost_known is only true with a real cost_usd: unknown cost never becomes $0."""
        if not isinstance(raw, dict):
            return None
        cost = self._num(raw.get("cost_usd"), 0, 10 ** 9)
        return {"engine": self._clean(raw.get("engine"), 60),
                "model": self._clean(raw.get("model"), MAX_MODEL),
                "events": self._count(raw.get("events")),
                "input_tokens": self._count(raw.get("input_tokens")),
                "output_tokens": self._count(raw.get("output_tokens")),
                "cache_read": self._count(raw.get("cache_read")),
                "cache_creation": self._count(raw.get("cache_creation")),
                "total_tokens": self._count(raw.get("total_tokens")),
                "turns": self._count(raw.get("turns")), "tool_calls": self._count(raw.get("tool_calls")),
                "cost_usd": cost, "cost_known": raw.get("cost_known") is True and cost is not None,
                "cost_label": self._clean(raw.get("cost_label"), 300)}

    def _clean_usage_history(self, out):
        """Daemon GET /api/usage/history?days=30, whitelisted; None when it carries no
        totals/series list (old daemon), so the folded key stays absent."""
        if not isinstance(out.get("totals"), list) and not isinstance(out.get("series"), list):
            return None
        result = {}
        if "generated_at" in out:
            result["generated_at"] = self._stamp_or_epoch(out.get("generated_at"))
        if "days" in out:
            result["days"] = self._count(out.get("days"))
        if "ledger_known" in out:
            result["ledger_known"] = self._bool_or_none(out.get("ledger_known"))
        if "ledger_label" in out:
            result["ledger_label"] = self._clean(out.get("ledger_label"), 300)
        if isinstance(out.get("totals"), list):
            totals = []
            for t in out["totals"][:90]:
                if not isinstance(t, dict) or not self._clean(t.get("date"), 32):
                    continue
                totals.append({"date": self._clean(t.get("date"), 32),
                               "events": self._count(t.get("events")),
                               "input_tokens": self._count(t.get("input_tokens")),
                               "output_tokens": self._count(t.get("output_tokens")),
                               "total_tokens": self._count(t.get("total_tokens")),
                               "turns": self._count(t.get("turns")),
                               "tool_calls": self._count(t.get("tool_calls"))})
            result["totals"] = totals
        if isinstance(out.get("series"), list):
            series = []
            for r in out["series"][:512]:
                row = self._clean_usage_row(r)
                if row is None or not self._clean(r.get("date"), 32):
                    continue
                series.append(dict({"date": self._clean(r.get("date"), 32)}, **row))
            result["series"] = series
        return result

    def usage(self) -> dict:
        """GET /api/desk/usage -> daemon GET /api/usage, whitelisted to the daemon's quota
        contract (internal/usage Dashboard), with GET /api/usage/history?days=30 folded in
        under "history" so the phone makes one call. A read, gated by the app bearer, like the
        engines/chats/commands reads: no fingerprint tier exists for reads in this relay (text entering
        a chat is tier 0 since Filip 2026-12-18, and a dashboard poll must not prompt). The Pi's own GET /api/usage is the
        older usage guard, hence the /desk/ prefix. Sections the daemon did not send stay absent, so the
        app can say "not reported yet" instead of inventing zeros; inside a section, malformed rows are
        dropped and malformed numbers become null (unknown), strings are cleaned/capped/redacted.
        A history failure (old daemon without the route) only drops the folded history, never
        the dashboard itself."""
        _, out = self._call("GET", "/api/usage", None, ENGINES_TIMEOUT)
        result = {}
        if "generated_at" in out:
            result["generated_at"] = self._stamp_or_epoch(out.get("generated_at"))
        for k in ("known", "stale", "disabled", "ledger_known"):
            if k in out:
                result[k] = self._bool_or_none(out.get(k))
        if "ledger_label" in out:
            result["ledger_label"] = self._clean(out.get("ledger_label"), 300)
        if isinstance(out.get("windows"), list):
            windows = []
            for w in out["windows"][:32]:
                if not isinstance(w, dict):
                    continue
                f = w.get("forecast")
                forecast = None
                if isinstance(f, dict):
                    forecast = {"known": self._bool_or_none(f.get("known")),
                                "reason": self._clean(f.get("reason"), 300),
                                "burn_pct_per_hour": self._num(f.get("burn_pct_per_hour"), 0, 10000),
                                "eta_100_at": self._stamp_or_epoch(f.get("eta_100_at")),
                                "projected_pct_at_reset": self._num(f.get("projected_pct_at_reset"), 0, 1000),
                                "confidence": self._clean(f.get("confidence"), 40),
                                "points": self._count(f.get("points")),
                                "span_hours": self._num(f.get("span_hours"), 0, 100000)}
                windows.append({"provider": self._clean(w.get("provider"), 60),
                                "name": self._clean(w.get("name"), 60),
                                "label": self._clean(w.get("label"), 120),
                                "used_pct": self._num(w.get("used_pct"), 0, 1000),
                                "reset_at": self._stamp_or_epoch(w.get("reset_at")),
                                "expired": w.get("expired") is True,
                                "stale": w.get("stale") is True,
                                "source": self._clean(w.get("source"), 200),
                                "forecast": forecast})
            result["windows"] = windows
        if isinstance(out.get("providers"), list):
            result["providers"] = [
                {"engine": self._clean(p.get("engine"), 60),
                 "quota_known": self._bool_or_none(p.get("quota_known")),
                 "quota_label": self._clean(p.get("quota_label"), 300),
                 "source": self._clean(p.get("source"), 200)}
                for p in out["providers"][:64] if isinstance(p, dict)]
        if isinstance(out.get("aggregates"), dict):
            aggregates = {}
            for period in ("today", "last_7d", "last_30d"):
                rows = out["aggregates"].get(period)
                if isinstance(rows, list):
                    aggregates[period] = [r for r in
                                          (self._clean_usage_row(x) for x in rows[:64]) if r is not None]
            result["aggregates"] = aggregates
        if isinstance(out.get("bots"), dict):
            b = out["bots"]
            by_agent = {}
            raw_use = b.get("usage_today_by_agent")
            if isinstance(raw_use, dict):
                items = list(raw_use.items())[:32]
            elif isinstance(raw_use, list):
                items = [(x.get("agent") or x.get("name"), x) for x in raw_use[:32] if isinstance(x, dict)]
            else:
                items = []
            for name, v in items:
                agent = self._clean(name, 60)
                if not agent:
                    continue
                if isinstance(v, dict):
                    v = next((v.get(k) for k in ("used", "count", "usage", "today") if k in v), None)
                by_agent[agent] = self._count(v)
            bots = {"known": self._bool_or_none(b.get("known")),
                    "label": self._clean(b.get("label"), 300),
                    "daily_cap": self._count(b.get("daily_cap")),   # 0 = unlimited, kept as 0
                    "usage_today_by_agent": by_agent,
                    "queued": self._count(b.get("queued")), "running": self._count(b.get("running")),
                    "sessions": self._count(b.get("sessions")),
                    "kill_switch": self._bool_or_none(b.get("kill_switch"))}
            if "generated_at" in b:
                bots["generated_at"] = self._stamp_or_epoch(b.get("generated_at"))
            result["bots"] = bots
        if isinstance(out.get("alerts"), list):
            result["alerts"] = [{"id": self._clean(a.get("id"), 120),
                                 "kind": self._clean(a.get("kind"), 60),
                                 "provider": self._clean(a.get("provider"), 60),
                                 "window": self._clean(a.get("window"), 60),
                                 "agent": self._clean(a.get("agent"), 60),
                                 "threshold": self._num(a.get("threshold"), 0, 1000),
                                 "used_pct": self._num(a.get("used_pct"), 0, 1000),
                                 "message": self._clean(a.get("message"), 500),
                                 "since": self._stamp_or_epoch(a.get("since")),
                                 "new": a.get("new") is True}
                                for a in out["alerts"][:32] if isinstance(a, dict)]
        if "cost_source" in out:
            result["cost_source"] = self._clean(out.get("cost_source"), 500)
        if "cost_as_of" in out:
            result["cost_as_of"] = self._clean(out.get("cost_as_of"), 40)
        if "retention_days" in out:
            result["retention_days"] = self._count(out.get("retention_days"))
        try:
            _, hist = self._call("GET", "/api/usage/history?days=30", None, ENGINES_TIMEOUT)
        except NeedsError as e:
            self.log("claude", f"Usage history relay failed ({e.code}); dashboard served without it")
        else:
            cleaned = self._clean_usage_history(hist)
            if cleaned is not None:
                result["history"] = cleaned
        return result

    # ------------------------------------------------------------ slash commands + queued messages

    def commands(self, engine: str = "") -> dict:
        """GET /api/desk/commands?engine= -> {"commands": [sanitized registry]} (read, app bearer only).
        `engine` is optional; when given it must be a known engine id, anything else is a 400 before any
        relay. Rows keep only name/args/description/engines, capped and redacted; a row whose name is not
        a command shape is dropped, as are unknown engines inside a row (engines()/chats() read pattern)."""
        if engine is None:
            engine = ""
        if not isinstance(engine, str) or (engine and engine not in ENGINES):
            raise NeedsError(400, "bad_args", "engine must be one of " + ", ".join(ENGINES) + " or empty")
        path = "/api/commands" + ("?engine=" + urllib.parse.quote(engine, safe="") if engine else "")
        _, out = self._call("GET", path, None, ENGINES_TIMEOUT)
        raw = out.get("commands") if isinstance(out.get("commands"), list) else []
        seen, commands = set(), []
        for item in raw[:MAX_COMMANDS]:
            if not isinstance(item, dict):
                continue
            name = item.get("name")
            if not isinstance(name, str) or not _ID_RE.match(name) or name in seen:
                continue
            seen.add(name)
            raw_engines = item.get("engines") if isinstance(item.get("engines"), list) else []
            engines = [e for e in dict.fromkeys(x for x in raw_engines if isinstance(x, str)) if e in ENGINES]
            commands.append({"name": name, "args": self._clean(item.get("args"), 120),
                             "description": self._clean(item.get("description"), 300), "engines": engines})
        return {"commands": commands}

    @staticmethod
    def _check_chat_id(chat_id) -> None:
        if not isinstance(chat_id, str) or not CHAT_ID_RE.match(chat_id) or ".." in chat_id:
            raise NeedsError(400, "bad_args", "bad chat id")

    @staticmethod
    def _check_qid(qid) -> None:
        # A queue id the phone may act on: the same id shape as a chat id (the daemon mints uuids, which
        # fit it); ".." is refused separately (path games).
        if not isinstance(qid, str) or not CHAT_ID_RE.match(qid) or ".." in qid:
            raise NeedsError(400, "bad_args", "bad queue id")

    @staticmethod
    def _check_queue_text(text) -> None:
        if not isinstance(text, str) or not text.strip() or _control(text, allowed="\t\n\r") \
                or len(text.encode("utf-8")) > MAX_FIRST_MESSAGE:
            raise NeedsError(400, "bad_args", "text must be 1 byte to 64 KiB of UTF-8 text")

    @staticmethod
    def _sig(d) -> str:
        """The body's sig: "" when absent/empty (tier 0 needs none). A sig that IS sent must be a
        plausible P-256 DER signature (~96 b64 chars) or it is refused - never silently dropped,
        so a malformed signature cannot slip through as "no signature"."""
        sig = d.get("sig")
        if sig is None or sig == "":
            return ""
        if not isinstance(sig, str) or len(sig) > 512:
            raise NeedsError(403, "fingerprint", "bad signature", tier="0")
        return sig

    def _clean_queue(self, out: dict, chat_id: str) -> dict:
        """A daemon queue answer, whitelisted to {"id", "state", "queue": [{qid, text, origin,
        created_at}]}. The id must echo the chat asked about and `queue` must be a list - anything else
        is a 502, never passed through for the app to guess at (the set_chat_auto echo pattern). Inside
        the list, a malformed row (no usable qid, non-string text, a duplicate qid) is dropped like a
        malformed chat summary; text keeps its newlines, capped at the 64 KiB message cap and redacted;
        origin is whitelisted and created_at only passes well-shaped."""
        if self._clean(out.get("id"), 128) != chat_id or not isinstance(out.get("queue"), list):
            raise NeedsError(502, "relay_bad_response", "mc-desk did not return this chat's queue")
        seen, queue = set(), []
        for item in out["queue"][:MAX_QUEUE]:
            if not isinstance(item, dict) or not isinstance(item.get("text"), str):
                continue
            qid = self._clean(item.get("qid"), 128)
            if not CHAT_ID_RE.match(qid) or ".." in qid or qid in seen:
                continue
            seen.add(qid)
            origin = item.get("origin") if isinstance(item.get("origin"), str) else ""
            stamp = item.get("created_at")
            queue.append({"qid": qid, "text": self._clean_text(item["text"], MAX_FIRST_MESSAGE),
                          "origin": origin if origin in QUEUE_ORIGINS else "",
                          "created_at": stamp if isinstance(stamp, str) and _STAMP_RE.match(stamp) else ""})
        return {"id": chat_id, "state": self._clean(out.get("state"), 40), "queue": queue}

    def queue_list(self, chat_id: str) -> dict:
        """GET /api/desk/chats/{id}/queue -> sanitized {"id", "state", "queue"} (read, app bearer only)."""
        self._check_chat_id(chat_id)
        _, out = self._call("GET", f"/api/chats/{urllib.parse.quote(chat_id, safe='')}/queue",
                            None, ENGINES_TIMEOUT)
        return self._clean_queue(out, chat_id)

    def _queue_mutation(self, token_hash: str, d, content: dict, signed_prefix: str, tier: str,
                        forward) -> tuple:
        """The shared signed-mutation shell for queue add/action, mirroring set_chat_auto: mutation_id
        shape, the 10-minute (token hash, mutation_id) replay cache, ts/sig shape, verify at `tier`, then
        forward() -> (status, result). A NeedsError from forward() releases the signature unless the
        daemon decided (400/409), so the same signed body may retry; the result is cached for replay."""
        mid = str(d.get("mutation_id") or "")
        if not MUT_RE.match(mid):
            raise NeedsError(400, "bad_args", "mutation_id (8-128 letters, digits, - _) is required")
        phash = content_hash(content)
        with self._queue_lock:
            now = time.time()
            self._queue_muts = {k: e for k, e in self._queue_muts.items() if now - e["at"] <= MUTATION_TTL}
            prev = self._queue_muts.get((token_hash, mid))
            if prev is not None:
                if prev["hash"] != phash:
                    raise NeedsError(409, "mutation_id_reused", "this mutation_id was used for a different request")
                status, result = prev["result"]
                return status, dict(result, deduped=True)
            ts = d.get("ts")
            if not isinstance(ts, int) or isinstance(ts, bool) or not 0 <= ts <= 253402300799:
                raise NeedsError(400, "bad_args", "bad ts")
            sig = self._sig(d)
            try:
                self.claude.verify(token_hash, f"{signed_prefix}|{mid}|{ts}|{phash}", sig, ts, tier=tier)
            except PermissionError as e:
                raise NeedsError(403, "fingerprint", str(e), tier=tier) from None
            try:
                status, result = forward()
            except NeedsError as e:
                if sig and e.status not in (400, 409):
                    self.claude.release_sig(sig)   # nothing was decided: the signed body may be tried again
                raise
            self._queue_muts[(token_hash, mid)] = {"hash": phash, "result": (status, result), "at": time.time()}
            return status, result

    def queue_add(self, token_hash: str, chat_id: str, d) -> tuple:
        """POST /api/desk/chats/{id}/queue -> (status, {"id", "state", "queued", "qid"?, "queue"}).
        Send-or-queue, tier 0 (tiers.chat_queue_tier); exactly {text} is forwarded. The daemon must echo
        this chat's queue plus a boolean `queued` (and a usable qid when it queued) - anything else is a
        502 and the signature is released."""
        self._check_chat_id(chat_id)
        if not isinstance(d, dict):
            raise NeedsError(400, "bad_args", "a JSON object body is required")
        unknown = sorted(set(d) - QUEUE_ADD_FIELDS)
        if unknown:
            raise NeedsError(400, "bad_args", "unknown field(s): " + ", ".join(unknown)[:120])
        text = d.get("text")
        self._check_queue_text(text)

        def forward():
            status, out = self._call("POST", f"/api/chats/{urllib.parse.quote(chat_id, safe='')}/queue",
                                     {"text": text}, CREATE_TIMEOUT)
            result = self._clean_queue(out, chat_id)
            if not isinstance(out.get("queued"), bool):
                raise NeedsError(502, "relay_bad_response", "mc-desk did not say whether the message queued")
            result["queued"] = out["queued"]
            qid = self._clean(out.get("qid"), 128)
            if out["queued"] and (not CHAT_ID_RE.match(qid) or ".." in qid):
                raise NeedsError(502, "relay_bad_response", "mc-desk queued the message without a queue id")
            if CHAT_ID_RE.match(qid) and ".." not in qid:
                result["qid"] = qid
            self.log("claude", "Message queued for a chat from the phone" if out["queued"]
                               else "Message sent to a chat from the phone")
            return status, result

        return self._queue_mutation(token_hash, d, {"chat_id": chat_id, "text": text},
                                    "desk-chat-queue-add", tiers.chat_queue_tier("add"), forward)

    def queue_action(self, token_hash: str, chat_id: str, qid: str, d) -> tuple:
        """POST /api/desk/chats/{id}/queue/{qid} -> (status, {"id", "state", "queue"}). edit requires
        `text`, move requires `to` (0-based, within the per-chat cap), remove/send_now take neither;
        exactly {action, text?, to?} is forwarded. Tier per tiers.chat_queue_tier."""
        self._check_chat_id(chat_id)
        self._check_qid(qid)
        if not isinstance(d, dict):
            raise NeedsError(400, "bad_args", "a JSON object body is required")
        unknown = sorted(set(d) - QUEUE_ACTION_FIELDS)
        if unknown:
            raise NeedsError(400, "bad_args", "unknown field(s): " + ", ".join(unknown)[:120])
        action = d.get("action")
        if action not in QUEUE_ACTIONS:
            raise NeedsError(400, "bad_args", "action must be one of " + ", ".join(QUEUE_ACTIONS))
        content = {"chat_id": chat_id, "qid": qid, "action": action}
        body = {"action": action}
        if action == "edit":
            if "to" in d:
                raise NeedsError(400, "bad_args", "to is only for move")
            self._check_queue_text(d.get("text"))
            content["text"] = body["text"] = d["text"]
        elif action == "move":
            if "text" in d:
                raise NeedsError(400, "bad_args", "text is only for edit")
            to = d.get("to")
            if not isinstance(to, int) or isinstance(to, bool) or not 0 <= to < MAX_QUEUE:
                raise NeedsError(400, "bad_args", f"to must be an integer 0-{MAX_QUEUE - 1}")
            content["to"] = body["to"] = to
        elif "text" in d or "to" in d:
            raise NeedsError(400, "bad_args", f"{action} takes no text/to")

        def forward():
            status, out = self._call(
                "POST", f"/api/chats/{urllib.parse.quote(chat_id, safe='')}/queue/"
                        f"{urllib.parse.quote(qid, safe='')}", body, CREATE_TIMEOUT)
            result = self._clean_queue(out, chat_id)
            self.log("claude", f"Queued message {action} from the phone")
            return status, result

        return self._queue_mutation(token_hash, d, content, "desk-chat-queue",
                                    tiers.chat_queue_tier(action), forward)

    # ------------------------------------------------------------ checkpoints (undo/rewind)

    @staticmethod
    def _check_ckpt_id(cid) -> None:
        if not isinstance(cid, str) or not _CKPT_ID_RE.match(cid):
            raise NeedsError(400, "bad_args", "bad checkpoint id")

    def _clean_checkpoints(self, out: dict, chat_id: str) -> dict:
        if self._clean(out.get("id"), 128) != chat_id or not isinstance(out.get("checkpoints"), list):
            raise NeedsError(502, "relay_bad_response", "mc-desk did not return this chat's checkpoints")
        seen, rows = set(), []
        for item in out["checkpoints"][:MAX_CHECKPOINTS]:
            if not isinstance(item, dict):
                continue
            cid = self._clean(item.get("id"), 64)
            if not _CKPT_ID_RE.match(cid) or cid in seen:
                continue
            seen.add(cid)
            stamp = item.get("created_at")
            rows.append({"id": cid, "label": self._clean(item.get("label"), 120),
                         "kind": self._clean(item.get("kind"), 40),
                         "created_at": stamp if isinstance(stamp, str) and _STAMP_RE.match(stamp) else "",
                         "files_changed": item.get("files_changed") if isinstance(item.get("files_changed"), int) else 0,
                         "summary": self._clean(item.get("summary"), 300)})
        result = {"id": chat_id, "checkpoints": rows}
        undo = self._clean(out.get("undo_checkpoint_id"), 64)
        if _CKPT_ID_RE.match(undo):
            result["undo_checkpoint_id"] = undo
        return result

    def checkpoint_list(self, chat_id: str) -> dict:
        self._check_chat_id(chat_id)
        _, out = self._call("GET", f"/api/chats/{urllib.parse.quote(chat_id, safe='')}/checkpoints",
                            None, ENGINES_TIMEOUT)
        return self._clean_checkpoints(out, chat_id)

    def checkpoint_preview(self, chat_id: str, cid: str, mode: str = "both") -> dict:
        self._check_chat_id(chat_id)
        self._check_ckpt_id(cid)
        if mode not in CKPT_MODES:
            raise NeedsError(400, "bad_args", "mode must be files, conversation or both")
        _, out = self._call("GET", f"/api/chats/{urllib.parse.quote(chat_id, safe='')}/checkpoints/"
                            f"{cid}/preview?mode={mode}", None, ENGINES_TIMEOUT)
        if self._clean(out.get("id"), 128) != chat_id or not isinstance(out.get("files"), list):
            raise NeedsError(502, "relay_bad_response", "mc-desk did not return a checkpoint preview")
        files = []
        for item in out["files"][:200]:
            if isinstance(item, dict) and isinstance(item.get("path"), str):
                files.append({"path": self._clean(item["path"], 512),
                              "action": self._clean(item.get("action"), 8)})
        return {"id": chat_id, "checkpoint_id": cid, "mode": mode, "files": files,
                "files_changed": len(files), "summary": self._clean(out.get("summary"), 2000)}

    def checkpoint_restore(self, token_hash: str, chat_id: str, cid: str, d) -> tuple:
        """POST restore: tier 0, signed envelope like queue; forwards
        {mode, confirm:true} (the app already previewed+confirmed)."""
        self._check_chat_id(chat_id)
        self._check_ckpt_id(cid)
        if not isinstance(d, dict):
            raise NeedsError(400, "bad_args", "a JSON object body is required")
        unknown = sorted(set(d) - CKPT_RESTORE_FIELDS)
        if unknown:
            raise NeedsError(400, "bad_args", "unknown field(s): " + ", ".join(unknown)[:120])
        mode = d.get("mode")
        if mode not in CKPT_MODES:
            raise NeedsError(400, "bad_args", "mode must be files, conversation or both")

        def forward():
            status, out = self._call(
                "POST", f"/api/chats/{urllib.parse.quote(chat_id, safe='')}/checkpoints/{cid}/restore",
                {"mode": mode, "confirm": True}, CREATE_TIMEOUT)
            if self._clean(out.get("id"), 128) != chat_id or out.get("restored") is not True:
                raise NeedsError(502, "relay_bad_response", "mc-desk did not confirm the restore")
            result = {"id": chat_id, "checkpoint_id": cid, "mode": mode, "restored": True}
            if isinstance(out.get("checkpoints"), list):
                result["checkpoints"] = self._clean_checkpoints(out, chat_id)["checkpoints"]
            self.log("claude", "Checkpoint restored from the phone")
            return status, result

        return self._queue_mutation(
            token_hash, d, {"chat_id": chat_id, "checkpoint_id": cid, "mode": mode},
            "desk-chat-checkpoint-restore", tiers.chat_checkpoint_tier(mode), forward)
