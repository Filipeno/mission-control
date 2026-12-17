"""Desk relay: starting mc-desk chats from the phone through mc-pi (the "New chat" sheet).

mc-pi holds mc-desk's MAIN token (MCDESK_URL / MCDESK_TOKEN in mc-pi.env, the same pair needs_hub.py uses).
The Android app never sees it: it talks to mc-pi with its own app bearer token, and mc-pi forwards exactly
two calls to the daemon, with only the validated fields and no app headers:

  GET  /api/desk/engines   -> daemon GET  /api/engines   (read; app bearer only, like GET /api/needs)
  POST /api/desk/chats     -> daemon POST /api/chats     (tier H: a fingerprint every time)

POST body: {engine, model, folder, title, first_message, effort, mutation_id, ts, sig}; unknown fields are
refused. Signed message (tiers.new_chat_tier() == "H": a writer chat with an arbitrary first message, like a
new session in a non-default permission mode):

  desk-chat|<mutation_id>|<ts>|<sha256 hex of the canonical JSON of
                                 {engine, model, folder, title, first_message, effort}>

canonical JSON = needs_hub.content_hash (sorted keys, (",", ":") separators, UTF-8, no ASCII escaping).
claude_hub.verify() makes each signature single-use, so a replayed body is refused; a successful result is
also kept per mutation_id for 10 minutes (checked before the signature, like needs_hub._once) so an app retry
after a lost response replays the result instead of starting a second chat. The mutation_id is forwarded too:
the daemon dedupes the same id + payload itself and 409s a different payload.

Chat list / send already exist for Claude sessions (GET /api/sessions, POST /api/sessions/{sid}/message via
the PC helper); this relay only adds engine discovery + chat creation against mc-desk. Contract: docs/desk-chats.md.
The daemon token is never logged, echoed or returned: every error text passes through _redact().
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
from needs_hub import MUT_RE, NeedsError, _NoRedirect, content_hash

ENGINES_TIMEOUT = 8         # a read, like needs_hub.CALL_TIMEOUT
CREATE_TIMEOUT = 15         # starting a chat can queue behind the daemon; no automatic retry either way
MUTATION_TTL = 600          # 10 minutes, as in needs_hub
MAX_RESPONSE = 1_000_000
ENGINES = ("claude", "local", "codex", "gemini")
EFFORTS = ("", "low", "medium", "high", "xhigh")
CONTENT_FIELDS = ("engine", "model", "folder", "title", "first_message", "effort")
BODY_FIELDS = frozenset(CONTENT_FIELDS + ("mutation_id", "ts", "sig"))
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


def _text(v, cap: int) -> str:
    """A daemon string, capped, control characters dropped; anything that is not a string becomes ""."""
    if not isinstance(v, str):
        return ""
    return "".join(c for c in v if not _bad_char(c))[:cap]


class DeskHub:
    def __init__(self, cfg: dict, claude, log=None, opener=None):
        self.url = str(cfg.get("MCDESK_URL") or "").strip().rstrip("/")
        self._token = str(cfg.get("MCDESK_TOKEN") or "").strip()
        self.claude = claude
        self.log = log or (lambda kind, text: None)
        self.opener = opener or urllib.request.build_opener(_NoRedirect)
        self._create_lock = threading.Lock()   # creates are serial: one user, and it closes the dedupe race
        self._muts = {}                        # (token hash, mutation_id) -> {"hash", "result", "at"}

    @property
    def configured(self) -> bool:
        return bool(self.url.startswith(("http://", "https://")) and self._token)

    def _redact(self, s) -> str:
        s = str(s)
        return s.replace(self._token, "***") if self._token else s

    # ------------------------------------------------------------ transport

    def _call(self, method: str, path: str, body, timeout: float):
        """One daemon call -> (status, dict). Raises NeedsError with the status the APP should see
        (never the daemon's 401/403). 400/409 pass through with the daemon's error envelope."""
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
        detail = self._redact(_text(body.get("detail"), 300))   # redact AFTER stripping: "tok\x01en" must not reassemble
        if code in (401, 403):
            return NeedsError(502, "relay_auth", "mc-desk refused mc-pi's relay credentials")   # never 401 to the app
        if code in (400, 409):
            if not _ERR_RE.match(err):
                err = "bad_request" if code == 400 else "conflict"
            return NeedsError(code, err, detail)
        return NeedsError(502, "relay_error", f"mc-desk answered {code}")

    # ------------------------------------------------------------ GET /api/desk/engines

    def _clean(self, v, cap: int) -> str:
        return self._redact(_text(v, cap))   # redact after stripping controls, or they can hide the token

    def engines(self) -> dict:
        _, out = self._call("GET", "/api/engines", None, ENGINES_TIMEOUT)
        engines = []
        raw = out.get("engines") if isinstance(out.get("engines"), list) else []
        for e in raw[:16]:
            if not isinstance(e, dict) or not isinstance(e.get("id"), str) or not _ID_RE.match(e["id"]):
                continue
            raw_models = e.get("models") if isinstance(e.get("models"), list) else []
            models = [{"id": self._clean(m.get("id"), MAX_MODEL), "label": self._clean(m.get("label"), 80),
                       "loaded": m.get("loaded") is True}
                      for m in raw_models[:64] if isinstance(m, dict) and self._clean(m.get("id"), MAX_MODEL)]
            raw_efforts = e.get("efforts") if isinstance(e.get("efforts"), list) else []
            efforts = [x for x in dict.fromkeys(x for x in raw_efforts if isinstance(x, str)) if x in EFFORTS and x]
            engines.append({"id": e["id"], "label": self._clean(e.get("label"), 80) or e["id"],
                            "good_for": self._clean(e.get("good_for"), 200), "available": e.get("available") is True,
                            "reason": self._clean(e.get("reason"), 300), "models": models, "efforts": efforts,
                            "default_model": self._clean(e.get("default_model"), MAX_MODEL)})
        raw_roots = out.get("folder_roots") if isinstance(out.get("folder_roots"), list) else []
        roots = [r for r in (self._clean(x, MAX_FOLDER) for x in raw_roots[:16]) if r]
        return {"engines": engines, "folder_roots": roots}

    # ------------------------------------------------------------ POST /api/desk/chats

    @staticmethod
    def _validate(d) -> dict:
        """The six content fields, exactly as signed and forwarded; anything else is a 400 before any relay."""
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
        if c["engine"] not in ENGINES:
            raise NeedsError(400, "bad_args", "engine must be one of " + ", ".join(ENGINES))
        if c["effort"] not in EFFORTS:
            raise NeedsError(400, "bad_args", "effort must be one of " + ", ".join(e for e in EFFORTS if e) + " or empty")
        if len(c["title"]) > MAX_TITLE or _control(c["title"]):
            raise NeedsError(400, "bad_args", f"title must be at most {MAX_TITLE} characters, no control characters")
        if _control(c["first_message"], allowed="\t\n\r") or not c["first_message"].strip() \
                or len(c["first_message"].encode("utf-8")) > MAX_FIRST_MESSAGE:
            raise NeedsError(400, "bad_args", "first_message must be 1 byte to 64 KiB of UTF-8 text")
        if len(c["model"]) > MAX_MODEL or c["model"].startswith("-") or _control(c["model"]) \
                or any(ch.isspace() or ch in "`$;|&<>'\"\\()" for ch in c["model"]):   # never a flag or shell fragment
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
        """POST /api/desk/chats -> (status, sanitized chat). Tier H, validated fields only."""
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
            sig = d.get("sig") if isinstance(d.get("sig"), str) and len(d["sig"]) <= 512 else ""   # a P-256 DER sig is ~96 b64 chars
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
                    "state": self._clean(out.get("state"), 40)}
            if not chat["id"]:
                if sig:
                    self.claude.release_sig(sig)   # same as any other relay failure: the signed body may retry
                raise NeedsError(502, "relay_bad_response", "mc-desk did not return a chat id")
            self._muts[(token_hash, mid)] = {"hash": phash, "result": (status, chat), "at": time.time()}
            self.log("claude", f"New {content['engine']} chat started from the phone")
            return status, chat
