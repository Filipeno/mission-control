"""Desk relay: starting mc-desk chats from the phone through mc-pi (the "New chat" sheet).

mc-pi holds mc-desk's MAIN token (MCDESK_URL / MCDESK_TOKEN in mc-pi.env, the same pair needs_hub.py uses).
The Android app never sees it: it talks to mc-pi with its own app bearer token, and mc-pi forwards exactly
these calls to the daemon, with only the validated fields and no app headers:

  GET  /api/desk/engines          -> daemon GET  /api/engines          (read; app bearer only, like GET /api/needs)
  GET  /api/desk/chats            -> daemon GET  /api/chats            (read; chat summaries, sanitised, incl. auto/pinned/archived)
  POST /api/desk/chats            -> daemon POST /api/chats            (tier 0: no fingerprint)
  POST /api/desk/chats/{id}/auto  -> daemon POST /api/chats/{id}/auto  (tier 0: arm and disarm)
  POST /api/desk/chats/{id}/org   -> daemon POST /api/chats/{id}/org   (tier 0: pin/archive/rename)
  GET  /api/desk/work             -> daemon POST /api/tools/hub_dispatch_list (read; the work queue)
  POST /api/desk/work/switch      -> daemon POST /api/tools/hub_dispatch_control (tier 0: pause/resume)
  POST /api/desk/work/add         -> daemon POST /api/tools/hub_dispatch_add    (tier 0: one item)
  POST /api/desk/chats/{id}/fork  -> daemon POST /api/chats/{id}/fork  (tier 0: fork at a message)
  GET  /api/desk/agents           -> daemon GET  /api/bots/queue       (read; bots queue/running/sessions, sanitised)
  POST /api/desk/agents/kill-switch
                                  -> daemon POST /api/bots/kill-switch (tier H: fingerprint, on and off)
  GET  /api/desk/offload          -> daemon POST /api/tools/hub_offload_visibility {} (read; hosts card, sanitised)
  POST /api/desk/offload/apply    -> daemon POST /api/tools/hub_offload_mode_apply (tier 0; dry-run unless execute)
  POST /api/desk/local/load       -> daemon POST /api/local/load       (tier 0: no fingerprint)
  GET  /api/desk/local/load       -> daemon GET  /api/local/load       (read; app bearer only)
  GET  /api/desk/commands         -> daemon GET  /api/commands         (read; slash-command registry, sanitised)
  GET  /api/desk/graphify/status  -> daemon GET  /api/graphify/status  (read; counts + projects, sanitised)
  POST /api/desk/graphify/graph   -> daemon POST /api/graphify/graph   (read; capped subgraph, sanitised)
  GET  /api/desk/usage            -> daemon GET  /api/usage + /api/usage/history?days=30 folded in (read; quota, sanitised)
  GET  /api/desk/chats/{id}/queue -> daemon GET  /api/chats/{id}/queue (read; queued messages, sanitised)
  POST /api/desk/chats/{id}/queue -> daemon POST /api/chats/{id}/queue (send-or-queue; tier 0, like a message)
  POST /api/desk/chats/{id}/queue/{qid}
                                  -> daemon POST .../queue/{qid}       (all tier 0)
  GET  /api/desk/routines         -> daemon GET    /api/routines           (read)
  POST /api/desk/routines         -> daemon POST   /api/routines           (tier 0)
  GET  /api/desk/routines/{id}    -> daemon GET    /api/routines/{id}      (read)
  PUT  /api/desk/routines/{id}    -> daemon PUT    /api/routines/{id}      (tier 0)
  DELETE /api/desk/routines/{id}  -> daemon DELETE /api/routines/{id}      (tier 0)
  POST /api/desk/routines/{id}/run|dry-run|enable|disable
                                  -> daemon POST   same suffix             (tier 0)
  GET  /api/desk/routines/{id}/runs -> daemon GET  /api/routines/{id}/runs (read)
  GET  /api/desk/routines/templates -> daemon GET  /api/routines/templates (read)
  POST /api/desk/routines/from-template -> daemon POST /api/routines/from-template (tier 0)

Routines (scheduled script/AI steps on the daemon): every mutation is tier 0, create/update/delete
included (tiers.routine_tier - same everyday class as a new AUTO chat; never H, only key/gate-config
is H), signed like the queue ops over "desk-routine-<action>|<mutation_id>|<ts>|<content_hash>"
with the same 10-minute replay cache (its own). Only whitelisted, bounded fields are forwarded or
returned; a daemon 404 (no such routine/template) passes through as 404 not_found. Routine failures
also surface additively in GET /api/needs as "routine_alerts" (routine_alerts(), 60 s cache,
best-effort: a dead daemon yields [] and never blocks or breaks Needs; alerts are NOT Needs items,
so they never enter the badge count or the decide path).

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

Pin/archive/rename is the same shape again, {pinned?, archived?, title?, mutation_id, ts, sig} over
"desk-chat-org|<mutation_id>|<ts>|<content_hash({chat_id, ...only the fields present})>"
(tiers.chat_org_tier() == "0"; sig may be ""). At least one of pinned/archived/title must be present
(title "" clears the override; the daemon trims it and caps the trimmed title at 120). Exactly the
present fields plus mutation_id are forwarded; the daemon must echo the same chat id, real bools and a
title string, with every requested field in force - anything else is a 502. Chat summaries carry
pinned/archived the same way they carry auto: only a real bool is true, so an old daemon that sends
neither reads as unpinned/unarchived, never an invented state.

Fork-at-message is the phone parity for the web Fork button, {at_turn, expect?, prompt?,
mutation_id, ts, sig} over "desk-chat-fork|<mutation_id>|<ts>|<content_hash({chat_id, at_turn,
expect, prompt})>" with expect/prompt normalised to "" when absent, so the signed content is
always the same four fields (tiers.chat_fork_tier() == "0"; sig may be ""). at_turn is an integer
1..100000 (the user turn the fork branches before; 1 = a fresh chat), expect is the text the
caller saw (<= 4 KiB, a mismatch refuses daemon-side), prompt is the fork's first message
(<= 64 KiB). Exactly {at_turn, expect, prompt} is forwarded - no mutation_id, the daemon's fork
body has no such field and a fork is not idempotent there; the 10-minute mutation replay cache
is Pi-side only (its own cache), so an app retry after a lost response replays the same branch
id instead of forking twice. The daemon must answer a NEW chat id (never the source id) with
fork_of echoing the source and at_turn echoing the request - anything else is a 502 and the
signature is released. A daemon 404 (unknown chat, or an old daemon without the fork route)
passes through as 404 not_found.

The Agents page rides the bots queue: GET /api/desk/agents is a read (app bearer only) of the daemon's
GET /api/bots/queue, whitelisted to queue/running/session rows (bounded strings/ints, stamps only
well-shaped), counts, caps, kill_switch and generated_at; a structurally wrong answer (a list/counts/
caps of the wrong shape, a non-bool kill_switch) is a 502, malformed rows inside a list are dropped.
Flipping the kill switch is a signed mutation, {on, mutation_id, ts, sig} over
"desk-kill-switch|<mutation_id>|<ts>|<content_hash({on})>" at tier "H" (tiers.kill_switch_tier: a
fingerprint every time, on and off - it pauses or resumes every bot). Exactly {on, mutation_id} is
forwarded and the daemon must echo kill_switch as the requested bool, anything else is a 502.

The Offload hosts card (variant A) rides the daemon's offload tools. GET /api/desk/offload is a
read (app bearer) of hub_offload_visibility, whitelisted to profile/offload_mode/decided host+reason,
per-host online/RAM/chats/AI-mode/error, RAM freed since profile entry, the essential/pausable
service catalog and the plan back to seamless; an unknown profile or a non-list hosts is a 502,
malformed rows inside a list are dropped. Applying a profile is a signed mutation,
{profile, reason, execute, mutation_id, ts, sig} over
"desk-offload-apply|<mutation_id>|<ts>|<content_hash({profile, reason, execute})>" at tier "0"
(tiers.offload_tier: a profile change is everyday like a PC mode change - reversible, daemon
rolls back on failure - with the app's dry-run preview + confirm as the gate; the kill switch
stays tier H because it pauses/resumes every bot at once). execute defaults to false: a dry-run
changes nothing and only reports candidates/steps; execute:true is explicit and forwarded exactly
{profile, reason, execute, mutation_id}. The daemon's execution must echo the requested profile
and dry_run flag, anything else is a 502 and the signature is released. An execution that failed
and rolled back still answers 200 with execution.phase/error - the app shows it, never a fake ok.

The local engine lists every registry model (note / tok_s / ctx / spec / tuned / bench passed through
sanitised, loaded_id on the engine). Loading a not-loaded local model from the sheet is its own signed call,
{model, mutation_id, ts, sig} over "desk-local-load|<mutation_id>|<ts>|<content_hash({model})>"
(tiers.local_load_tier() == "0": no fingerprint, Filip 2026-12-18, like a PC mode change).
Before forwarding, the Pi fetches the daemon's engines and validates the model against the local engine ids
it received; it then forwards exactly {model}. The load is async on the daemon (202 loading|loaded); the app
polls GET /api/desk/local/load. Cancelling is DELETE /api/desk/local/load, {mutation_id, ts, sig} over
"desk-local-load-cancel|<mutation_id>|<ts>|<content_hash({cancel: true})>" (same tier 0), forwarded as
DELETE /api/local/load; idle is a no-op answer, never an error. The same 10-minute mutation replay cache
as chats applies (separate cache, shared by load and cancel so a mutation_id never replays across both).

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
OFFLOAD_EXECUTE_TIMEOUT = 120   # execute moves chats (git handoff) / stops the local model; dry-run stays CREATE_TIMEOUT
MUTATION_TTL = 600          # 10 minutes, as in needs_hub
MAX_RESPONSE = 1_000_000
ENGINES = ("claude", "local", "codex", "gemini")
EFFORTS = ("", "low", "medium", "high", "xhigh")
CONTENT_FIELDS = ("engine", "model", "folder", "title", "first_message", "effort")
# `auto` is optional in the body (old app): when present it joins the signed content and is forwarded.
BODY_FIELDS = frozenset(CONTENT_FIELDS + ("auto", "ask", "mutation_id", "ts", "sig"))
LOAD_FIELDS = frozenset(("model", "mutation_id", "ts", "sig"))
CANCEL_LOAD_FIELDS = frozenset(("mutation_id", "ts", "sig"))
AUTO_FIELDS = frozenset(("auto", "mutation_id", "ts", "sig"))
ORG_FIELDS = frozenset(("pinned", "archived", "title", "mutation_id", "ts", "sig"))
FORK_FIELDS = frozenset(("at_turn", "expect", "prompt", "mutation_id", "ts", "sig"))
KILL_SWITCH_FIELDS = frozenset(("on", "mutation_id", "ts", "sig"))
OFFLOAD_FIELDS = frozenset(("profile", "reason", "execute", "mutation_id", "ts", "sig"))
OFFLOAD_PROFILES = ("seamless", "essential", "gaming")
OFFLOAD_MODES = ("auto", "pc", "laptop")
OFFLOAD_PHASES = ("dry_run", "running", "done", "partial", "failed_rolled_back", "rollback_incomplete")
MAX_OFFLOAD_HOSTS = 8
MAX_OFFLOAD_SERVICES = 32
MAX_OFFLOAD_STEPS = 16
MAX_OFFLOAD_REASON = 200
MAX_AGENT_ITEMS = 500               # queue/running/session rows per agents answer; daemon order kept
MAX_AGENT_COUNTS = 64               # per-agent count/usage entries kept
QUEUE_ADD_FIELDS = frozenset(("text", "mutation_id", "ts", "sig"))
QUEUE_ACTION_FIELDS = frozenset(("action", "text", "to", "mutation_id", "ts", "sig"))
QUEUE_ACTIONS = ("edit", "remove", "move", "send_now")
CKPT_RESTORE_FIELDS = frozenset(("mode", "mutation_id", "ts", "sig"))
CKPT_MODES = ("files", "conversation", "both")
MAX_CHECKPOINTS = 100
_CKPT_ID_RE = re.compile(r"^[0-9a-f]{7,64}$")
# Routines: the only routine fields the phone may send or see. The phone contract is FLAT
# (schedule = cron/display string, step type/command/prompt); the daemon contract is NESTED
# (schedule {kind,preset,time,day,expr,at}, step kind/cmd/prompt_template/timeout_s/...,
# templates {id,name,description,routine:{...}}, from-template {template_id,routine:{...}},
# run started_at/finished_at + step stdout_tail/detail, create/update {routine,warnings}).
# This relay is the translation layer between the two (_daemon_routine/_clean_routine/
# _clean_run); signing hashes the PHONE content, exactly what the app signed.
ROUTINE_CONTENT_FIELDS = ("name", "schedule", "timezone", "steps", "enabled", "overlap", "missed",
                          "notify", "notify_on_change", "wake_pc", "caps")
ROUTINE_BODY_FIELDS = frozenset(ROUTINE_CONTENT_FIELDS + ("mutation_id", "ts", "sig"))
ROUTINE_FROM_TEMPLATE_FIELDS = frozenset(("template", "name", "enabled", "mutation_id", "ts", "sig"))
ROUTINE_ACTIONS = ("run", "dry-run", "enable", "disable")
# Phone step keys: aliases (type/command/script/prompt/text/timeout) plus the daemon's own
# names, so a step read back from the phone can be sent again unchanged.
STEP_FIELDS = frozenset(("type", "kind", "name", "command", "cmd", "script", "prompt", "prompt_template",
                         "text", "engine", "model", "folder", "cwd", "effort", "timeout", "timeout_s",
                         "expect_exit", "stdout_contains", "on_fail", "mode", "when", "always",
                         "continue_on_error", "args"))
DAEMON_STEP_FIELDS = ("kind", "name", "cmd", "timeout_s", "expect_exit", "stdout_contains",
                      "on_fail", "engine", "model", "prompt_template", "folder", "mode", "when", "always")
CAP_FIELDS = ("max_runs_per_day", "ai_budget_per_run", "ai_budget_per_week")
MAX_ROUTINES = 100
MAX_RUNS = 50
MAX_TEMPLATES = 32
MAX_STEPS = 20
MAX_ROUTINE_NAME = 120
MAX_SCHEDULE = 120
ROUTINE_ALERTS_TTL = 60         # routine_alerts() cache for the Needs payload
# Daemon last_status values worth surfacing (parked/interrupted need Filip, ok/skipped do not).
ROUTINE_FAILED = ("failed", "error", "timeout", "timed_out", "parked", "interrupted")
MAX_QUEUE = 20                      # queued messages per chat (the daemon's cap); `to` is 0-based into it
QUEUE_ORIGINS = ("web", "phone", "hub", "")
MAX_COMMANDS = 64                   # slash commands per registry answer; the daemon's order is kept
MAX_CHATS = 100                     # chat summaries per list answer; the daemon's order is kept
# A chat id the phone may toggle: the needs_hub id shape. ".." is refused separately (path games).
CHAT_ID_RE = re.compile(r"^[A-Za-z0-9_.-]{1,80}$")
_STAMP_RE = re.compile(r"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d+)?(Z|[+-]\d{2}:\d{2})$")
LOAD_STATES = ("idle", "loading", "loaded", "failed", "cancelled")   # daemon load status; POST answers loading|loaded, cancel answers cancelled|idle|loaded
MAX_TITLE = 120
MAX_FORK_EXPECT = 4 * 1024   # bytes of UTF-8, as the daemon counts it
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
        self._org_lock = threading.Lock()      # pin/archive/rename likewise, in their own cache
        self._org_muts = {}
        self._fork_lock = threading.Lock()     # fork-at-message likewise, in its own cache
        self._fork_muts = {}
        self._kill_lock = threading.Lock()     # bots kill switch likewise, in its own cache
        self._kill_muts = {}
        self._offload_lock = threading.Lock()  # offload apply likewise, in its own cache
        self._offload_muts = {}
        self._queue_lock = threading.Lock()    # queue add/action likewise, sharing one cache (a mutation_id
        self._queue_muts = {}                  # used for an add can never replay as an action, or vice versa)
        self._work_lock = threading.Lock()     # work queue switch/add likewise, in their own cache
        self._work_muts = {}
        self._routine_lock = threading.Lock()  # routine mutations likewise, in their own cache
        self._routine_muts = {}
        self._alerts_at = 0.0                  # routine_alerts() cache (Needs payload, best-effort)
        self._alerts = []

    @property
    def configured(self) -> bool:
        return bool(self.url.startswith(("http://", "https://")) and self._token)

    def _redact(self, s) -> str:
        s = str(s)
        return s.replace(self._token, "***") if self._token else s

    # ------------------------------------------------------------ transport

    def _call(self, method: str, path: str, body, timeout: float, pass_404: bool = False):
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
            raise self._map_http(e.code, out if isinstance(out, dict) else {}, pass_404) from None
        except (urllib.error.URLError, OSError, socket.timeout, http.client.HTTPException) as e:
            raise NeedsError(503, "mc_offline", self._redact(getattr(e, "reason", e))[:200]) from None
        if not 200 <= status < 300:
            raise self._map_http(status, {}, pass_404)
        try:
            out = json.loads(raw or b"{}")
        except (ValueError, RecursionError):   # deeply nested daemon JSON must not crash the route
            raise NeedsError(502, "relay_bad_response", "mc-desk answered with something that is not JSON") from None
        if not isinstance(out, dict):
            raise NeedsError(502, "relay_bad_response", "mc-desk answered with something that is not an object")
        return status, out

    def _map_http(self, code: int, body: dict, pass_404: bool = False) -> NeedsError:
        err = str(body.get("error") or "")
        detail = self._clean(body.get("detail"), 300)
        if code in (401, 403):
            return NeedsError(502, "relay_auth", "mc-desk refused mc-pi's relay credentials")   # never 401 to the app
        if code in (400, 409, 429) or (pass_404 and code == 404):
            # The error code is daemon text too: a token echoed there (or a long fragment of it, when the
            # token itself is longer than a code may be) must fall back to the generic code, never pass.
            if self._token and (self._token in err or (len(err) >= 12 and err in self._token)):
                err = ""
            if not _ERR_RE.match(err):
                err = {400: "bad_request", 404: "not_found", 409: "conflict", 429: "rate_limited"}[code]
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
        """One daemon chat summary, or None: only the known fields, strings cleaned/capped, `auto`,
        `pinned` and `archived` only ever real bools (anything else reads as off/unpinned/unarchived,
        never coerced from "true"/1; absent on an old daemon likewise reads as False, the `auto`
        pattern). `title` already carries any rename override. A row whose id the phone could not
        toggle back is dropped."""
        if not isinstance(raw, dict):
            return None
        cid = self._clean(raw.get("id"), 128)
        if not CHAT_ID_RE.match(cid) or ".." in cid:
            return None
        chat = {"id": cid, "engine": self._clean(raw.get("engine"), 40),
                "model": self._clean(raw.get("model"), MAX_MODEL), "effort": self._clean(raw.get("effort"), 16),
                "folder": self._clean(raw.get("folder"), MAX_FOLDER), "title": self._clean(raw.get("title"), 200),
                "state": self._clean(raw.get("state"), 40), "auto": raw.get("auto") is True,
                "pinned": raw.get("pinned") is True, "archived": raw.get("archived") is True}
        # A chat running on a peer (the laptop); absent for the PC's own chats.
        host = self._clean(raw.get("host"), 40)
        if host:
            chat["host"] = host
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
        # "Ask me before changes": like auto, only present when the app sends it.
        if "ask" in d:
            if not isinstance(d["ask"], bool):
                raise NeedsError(400, "bad_args", "ask must be a boolean")
            c["ask"] = d["ask"]
        if c.get("ask") and (c.get("auto") or c["engine"] != "claude"):
            raise NeedsError(400, "bad_args", "Not started: \"Ask me before changes\" is for Claude chats without AUTO")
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
            # Asking must be signed: an unsigned start could lose `ask` on the way.
            ask = content.get("ask") is True
            tier = "M" if ask else tiers.new_chat_tier()
            try:
                self.claude.verify(token_hash, f"desk-chat|{mid}|{ts}|{content_hash(content)}", sig, ts, tier=tier)
            except PermissionError as e:
                raise NeedsError(403, "fingerprint", str(e), tier=tier) from None
            try:
                status, out = self._call("POST", "/api/chats", dict(content, mutation_id=mid), CREATE_TIMEOUT)
            except NeedsError as e:
                if sig and e.status not in (400, 409):
                    self.claude.release_sig(sig)   # nothing was started: the stored signature may be tried again
                # An mc-desk from before this refuses the phone (403) or does not know the field (400).
                if ask and (e.code == "relay_auth" or (e.status == 400 and 'field "ask"' in str(e))):
                    raise NeedsError(409, "ask_unsupported", "Not started: this PC's mc-desk cannot start a chat "
                                     "with \"Ask me before changes\" from the phone. Update it first.") from None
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
            if ask:
                if out.get("ask") is not True:
                    raise NeedsError(409, "ask_unconfirmed", "mc-desk did not confirm \"Ask me before changes\". "
                                     "A chat may have started without it: stop it in Chats.")
                chat["ask"] = True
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

    def _signed_mutation(self, lock, cache: dict, token_hash: str, d, content: dict,
                         signed_prefix: str, tier: str, forward) -> tuple:
        """The signed-mutation shell for org/kill-switch, mirroring set_chat_auto/_queue_mutation:
        mutation_id shape, the 10-minute (token hash, mutation_id) replay cache (checked before the
        signature), ts/sig shape, verify at `tier`, then forward(mutation_id) -> (status, result).
        A NeedsError from forward() releases the signature unless the daemon decided (400/409), so
        the same signed body may retry; the result is cached for replay."""
        mid = str(d.get("mutation_id") or "")
        if not MUT_RE.match(mid):
            raise NeedsError(400, "bad_args", "mutation_id (8-128 letters, digits, - _) is required")
        phash = content_hash(content)
        with lock:
            now = time.time()
            for k in [k for k, e in cache.items() if now - e["at"] > MUTATION_TTL]:
                del cache[k]
            prev = cache.get((token_hash, mid))
            if prev is not None:
                if prev["hash"] != phash:
                    raise NeedsError(409, "mutation_id_reused", "this mutation_id was used for a different request")
                status, result = prev["result"]
                return status, dict(result, deduped=True)
            ts = d.get("ts")
            if not isinstance(ts, int) or isinstance(ts, bool) or not 0 <= ts <= 253402300799:
                raise NeedsError(400, "bad_args", "bad ts")
            sig = self._sig(d, tier)
            try:
                self.claude.verify(token_hash, f"{signed_prefix}|{mid}|{ts}|{phash}", sig, ts, tier=tier)
            except PermissionError as e:
                raise NeedsError(403, "fingerprint", str(e), tier=tier) from None
            try:
                status, result = forward(mid)
            except NeedsError as e:
                if sig and e.status not in (400, 409):
                    self.claude.release_sig(sig)   # nothing was decided: the signed body may be tried again
                raise
            cache[(token_hash, mid)] = {"hash": phash, "result": (status, result), "at": time.time()}
            return status, result

    # ------------------------------------------------------------ /api/desk/work (mc-desk's work queue)

    def work(self) -> dict:
        """GET /api/desk/work -> sanitized hub_dispatch_list (read, app bearer): the switch, the
        accounts and the items. An mc-desk without the queue is {"available": false}."""
        try:
            _, out = self._call("POST", "/api/tools/hub_dispatch_list", {}, ENGINES_TIMEOUT, pass_404=True)
        except NeedsError as e:
            if e.status == 404 and e.code != "not_configured":
                return {"available": False, "paused": True, "accounts": [], "items": []}
            raise
        return self._clean_work(out)

    def _clean_work(self, out: dict) -> dict:
        control, accounts, items = out.get("control"), out.get("accounts"), out.get("items")
        if not isinstance(control, dict) or not isinstance(control.get("paused"), bool) \
                or not isinstance(items, list):
            raise NeedsError(502, "relay_bad_response", "mc-desk did not return the work queue")
        acc = []
        for a in (accounts if isinstance(accounts, list) else [])[:8]:
            if not isinstance(a, dict) or not self._clean(a.get("id"), 40):
                continue
            row = {"id": self._clean(a.get("id"), 40), "own": self._bounded_count(a.get("own"), 1000),
                   "cap": self._bounded_count(a.get("cap"), 1000)}
            usage = a.get("usage") if isinstance(a.get("usage"), dict) else {}
            five = usage.get("five_hour") if isinstance(usage.get("five_hour"), dict) else {}
            used = five.get("used_pct")
            if isinstance(used, (int, float)) and not isinstance(used, bool) and 0 <= used <= 1000:
                row["five_hour_pct"] = int(round(used))
            acc.append(row)
        rows = []
        for i in items:
            if not isinstance(i, dict) or not self._clean(i.get("id"), 64):
                continue
            claims = i.get("claims") if isinstance(i.get("claims"), list) else []
            rows.append({"id": self._clean(i.get("id"), 64),
                         "title": self._clean(i.get("title"), 200),
                         "goal": self._clean(i.get("goal"), 500),
                         "folder": self._clean(i.get("folder"), 300),
                         "claims": [self._clean(c, 300) for c in claims[:10] if isinstance(c, str)],
                         "state": self._clean(i.get("state"), 20),
                         "reason": self._clean(i.get("reason"), 500),
                         "account": self._clean(i.get("on_account") or i.get("account"), 40),
                         "chat_id": self._clean(i.get("chat_id"), 64)})
        # Finished items go last, so the cap never hides open work.
        rows.sort(key=lambda r: r["state"] in ("done", "cancelled"))
        return {"available": True, "paused": control["paused"], "accounts": acc, "items": rows[:60]}

    def set_work_switch(self, token_hash: str, d) -> tuple:
        """POST /api/desk/work/switch {on} -> the queue as work() shows it. on = the queue starts
        chats by itself. Tier 0, like starting a chat."""
        if not isinstance(d, dict) or set(d) - {"on", "mutation_id", "ts", "sig"} \
                or not isinstance(d.get("on"), bool):
            raise NeedsError(400, "bad_args", "on (a boolean) is required")
        on = d["on"]

        def forward(mid):
            _, out = self._call("POST", "/api/tools/hub_dispatch_control",
                                {"action": "resume" if on else "pause"}, CREATE_TIMEOUT, pass_404=True)
            result = self._clean_work(out)
            if result["paused"] == on:
                raise NeedsError(502, "relay_bad_response", "mc-desk did not switch the queue")
            self.log("desk", "work queue " + ("on" if on else "paused"))
            return 200, result

        return self._signed_mutation(self._work_lock, self._work_muts, token_hash, d, {"on": on},
                                     "desk-work-switch", tiers.new_chat_tier(), forward)

    def add_work(self, token_hash: str, d) -> tuple:
        """POST /api/desk/work/add {title, goal, folder, account?} -> {"ids"}. Tier 0, like
        starting a chat; mc-desk checks the folder."""
        limits = {"title": 200, "goal": 2000, "folder": MAX_FOLDER, "account": 40}
        if not isinstance(d, dict) or set(d) - set(limits) - {"mutation_id", "ts", "sig"}:
            raise NeedsError(400, "bad_args", "title, goal and folder are required")
        item = {}
        for k, cap in limits.items():
            v = d.get(k, "")
            if not isinstance(v, str) or len(v) > cap or _control(v, allowed="\n\r\t" if k == "goal" else ""):
                raise NeedsError(400, "bad_args", f"{k}: text of at most {cap} characters")
            if v.strip():
                item[k] = v
            elif k != "account":
                raise NeedsError(400, "bad_args", f"{k} is required")

        def forward(mid):
            _, out = self._call("POST", "/api/tools/hub_dispatch_add", {"items": [item]},
                                CREATE_TIMEOUT, pass_404=True)
            ids = out.get("ids")
            if not isinstance(ids, list) or not ids:
                raise NeedsError(502, "relay_bad_response", "mc-desk did not confirm the new item")
            self.log("desk", "work item added")
            return 200, {"ids": [self._clean(x, 64) for x in ids[:5]]}

        return self._signed_mutation(self._work_lock, self._work_muts, token_hash, d, item,
                                     "desk-work-add", tiers.new_chat_tier(), forward)

    # ------------------------------------------------------------ POST /api/desk/chats/{id}/org

    def set_chat_org(self, token_hash: str, chat_id: str, d) -> tuple:
        """POST /api/desk/chats/{id}/org -> (status, {"id", "pinned", "archived", "title"}).
        Pin/archive/rename, tier 0 (tiers.chat_org_tier); only the fields present are signed and
        forwarded (plus mutation_id), title "" clears the override. The daemon must echo the same
        chat id, real bools and a title string, with every requested field in force (the title
        trimmed, as the daemon stores it) - anything else is a 502 and the signature is released."""
        self._check_chat_id(chat_id)
        if not isinstance(d, dict):
            raise NeedsError(400, "bad_args", "a JSON object body is required")
        unknown = sorted(set(d) - ORG_FIELDS)
        if unknown:
            raise NeedsError(400, "bad_args", "unknown field(s): " + ", ".join(unknown)[:120])
        fields = {}
        for k in ("pinned", "archived"):
            if k in d:
                if not isinstance(d[k], bool):
                    raise NeedsError(400, "bad_args", f"{k} (a boolean) is required")
                fields[k] = d[k]
        if "title" in d:
            title = d["title"]
            if not isinstance(title, str) or _control(title) or len(title.strip()) > MAX_TITLE:
                raise NeedsError(400, "bad_args",
                                 f"title must be at most {MAX_TITLE} characters, no control characters")
            fields["title"] = title
        if not fields:
            raise NeedsError(400, "bad_args", "give at least one of pinned, archived, title")

        def forward(mid):
            status, out = self._call("POST", f"/api/chats/{urllib.parse.quote(chat_id, safe='')}/org",
                                     dict(fields, mutation_id=mid), CREATE_TIMEOUT)
            echoed = out.get("chat") if isinstance(out.get("chat"), dict) else out
            if self._clean(echoed.get("id"), 128) != chat_id \
                    or not isinstance(echoed.get("pinned"), bool) \
                    or not isinstance(echoed.get("archived"), bool) \
                    or not isinstance(echoed.get("title"), str) \
                    or any(k in fields and echoed[k] is not fields[k] for k in ("pinned", "archived")) \
                    or ("title" in fields and self._clean(echoed["title"], 200) != fields["title"].strip()):
                raise NeedsError(502, "relay_bad_response",
                                 "mc-desk did not confirm the requested pin/archive/title for this chat")
            result = {"id": chat_id, "pinned": echoed["pinned"], "archived": echoed["archived"],
                      "title": self._clean(echoed["title"], 200)}
            self.log("claude", "Chat pin/archive/title updated from the phone")
            return status, result

        return self._signed_mutation(self._org_lock, self._org_muts, token_hash, d,
                                     dict({"chat_id": chat_id}, **fields),
                                     "desk-chat-org", tiers.chat_org_tier(), forward)

    # ------------------------------------------------------------ POST /api/desk/chats/{id}/fork

    def fork_chat(self, token_hash: str, chat_id: str, d) -> tuple:
        """POST /api/desk/chats/{id}/fork -> (status, {"id", "fork_of", "at_turn"}).
        Fork-at-message, tier 0 (tiers.chat_fork_tier); expect/prompt default to "" and are
        always part of the signed content. Exactly {at_turn, expect, prompt} is forwarded (no
        mutation_id: the daemon fork body has none, the replay cache here is what makes an app
        retry safe). The daemon must answer a new chat id with fork_of/at_turn echoing the
        request - anything else is a 502 and the signature is released."""
        self._check_chat_id(chat_id)
        if not isinstance(d, dict):
            raise NeedsError(400, "bad_args", "a JSON object body is required")
        unknown = sorted(set(d) - FORK_FIELDS)
        if unknown:
            raise NeedsError(400, "bad_args", "unknown field(s): " + ", ".join(unknown)[:120])
        at_turn = d.get("at_turn")
        if not isinstance(at_turn, int) or isinstance(at_turn, bool) or not 1 <= at_turn <= 100000:
            raise NeedsError(400, "bad_args", "at_turn (an integer 1..100000) is required")
        expect = d.get("expect", "")
        if not isinstance(expect, str) or _control(expect, allowed="\t\n\r") \
                or len(expect.encode("utf-8")) > MAX_FORK_EXPECT:
            raise NeedsError(400, "bad_args",
                             f"expect must be at most {MAX_FORK_EXPECT} bytes of UTF-8 text")
        prompt = d.get("prompt", "")
        if not isinstance(prompt, str) or _control(prompt, allowed="\t\n\r") \
                or len(prompt.encode("utf-8")) > MAX_FIRST_MESSAGE:
            raise NeedsError(400, "bad_args",
                             f"prompt must be at most {MAX_FIRST_MESSAGE} bytes of UTF-8 text")

        def forward(mid):
            status, out = self._call("POST", f"/api/chats/{urllib.parse.quote(chat_id, safe='')}/fork",
                                     {"at_turn": at_turn, "expect": expect, "prompt": prompt},
                                     CREATE_TIMEOUT, pass_404=True)
            new_id = self._clean(out.get("id"), 128)
            if not new_id or new_id == chat_id or self._clean(out.get("fork_of"), 128) != chat_id \
                    or out.get("at_turn") != at_turn or isinstance(out.get("at_turn"), bool):
                raise NeedsError(502, "relay_bad_response",
                                 "mc-desk did not confirm the fork of this chat")
            result = {"id": new_id, "fork_of": chat_id, "at_turn": at_turn}
            self.log("claude", "Chat forked from the phone")
            return status, result

        return self._signed_mutation(self._fork_lock, self._fork_muts, token_hash, d,
                                     {"chat_id": chat_id, "at_turn": at_turn,
                                      "expect": expect, "prompt": prompt},
                                     "desk-chat-fork", tiers.chat_fork_tier(), forward)

    # ------------------------------------------------------------ GET /api/desk/agents + kill switch

    @classmethod
    def _bounded_count(cls, v, hi: int) -> int:
        """A non-negative count within [0, hi] (bool is not one), else 0 - malformed reads as none."""
        n = cls._count(v)
        return n if n is not None and n <= hi else 0

    def _agent_counts(self, raw) -> dict:
        """A per-agent count/usage map, whitelisted: cleaned agent keys, real counts, capped size."""
        out = {}
        if isinstance(raw, dict):
            for k, v in raw.items():
                agent, n = self._clean(k, 80), self._count(v)
                if agent and n is not None and agent not in out and len(out) < MAX_AGENT_COUNTS:
                    out[agent] = n
        return out

    def _clean_agent_item(self, raw, queued: bool):
        """One bots queue/running row, or None: only the daemon's known fields, strings cleaned/
        capped, ints bounded, stamps only well-shaped. A queued row carries reason/reason_detail/
        blocked_by; a running row carries started_at/running_ms instead."""
        if not isinstance(raw, dict):
            return None
        iid = self._clean(raw.get("id"), 128)
        if not iid:
            return None
        item = {"id": iid, "agent": self._clean(raw.get("agent"), 80),
                "type": self._clean(raw.get("type"), 40), "chat": self._clean(raw.get("chat"), 128),
                "state": self._clean(raw.get("state"), 40),
                "position": self._bounded_count(raw.get("position"), 1_000_000),
                "ahead": self._bounded_count(raw.get("ahead"), 1_000_000),
                "position_at_accept": self._bounded_count(raw.get("position_at_accept"), 1_000_000),
                "enqueued_at": raw["enqueued_at"] if isinstance(raw.get("enqueued_at"), str)
                and _STAMP_RE.match(raw["enqueued_at"]) else "",
                "waited_ms": self._bounded_count(raw.get("waited_ms"), 10 ** 15)}
        if queued:
            item["reason"] = self._clean(raw.get("reason"), 60)
            item["reason_detail"] = self._clean(raw.get("reason_detail"), 300)
            item["blocked_by"] = self._clean(raw.get("blocked_by"), 128)
        else:
            item["started_at"] = raw["started_at"] if isinstance(raw.get("started_at"), str) \
                and _STAMP_RE.match(raw["started_at"]) else ""
            item["running_ms"] = self._bounded_count(raw.get("running_ms"), 10 ** 15)
        return item

    def _clean_agent_session(self, raw):
        """One bots session row, or None: agent/chat/state, well-shaped stamps, bounded turns."""
        if not isinstance(raw, dict):
            return None
        agent, chat = self._clean(raw.get("agent"), 80), self._clean(raw.get("chat"), 128)
        if not agent and not chat:
            return None
        return {"agent": agent, "chat": chat, "state": self._clean(raw.get("state"), 40),
                "started_at": raw["started_at"] if isinstance(raw.get("started_at"), str)
                and _STAMP_RE.match(raw["started_at"]) else "",
                "last_activity": raw["last_activity"] if isinstance(raw.get("last_activity"), str)
                and _STAMP_RE.match(raw["last_activity"]) else "",
                "turns": self._bounded_count(raw.get("turns"), 1_000_000)}

    def agents(self) -> dict:
        """GET /api/desk/agents -> sanitized bots queue snapshot (read, app bearer only): queue/
        running/sessions rows whitelisted, counts, caps, kill_switch, state_corrupt, generated_at.
        A structurally wrong answer is a 502, never passed through for the app to guess at (the
        _clean_queue pattern); malformed rows inside a list are dropped like chat summaries."""
        _, out = self._call("GET", "/api/bots/queue", None, ENGINES_TIMEOUT)
        if not all(isinstance(out.get(k), list) for k in ("queue", "running", "sessions")) \
                or not isinstance(out.get("counts"), dict) or not isinstance(out.get("caps"), dict) \
                or not isinstance(out.get("kill_switch"), bool):
            raise NeedsError(502, "relay_bad_response", "mc-desk did not return the bots queue")
        counts, caps = out["counts"], out["caps"]
        stamp = out.get("generated_at")
        return {"queue": [x for x in (self._clean_agent_item(r, True)
                                      for r in out["queue"][:MAX_AGENT_ITEMS]) if x],
                "running": [x for x in (self._clean_agent_item(r, False)
                                        for r in out["running"][:MAX_AGENT_ITEMS]) if x],
                "sessions": [x for x in (self._clean_agent_session(r)
                                         for r in out["sessions"][:MAX_AGENT_ITEMS]) if x],
                "counts": {"queued": self._bounded_count(counts.get("queued"), 1_000_000),
                           "running": self._bounded_count(counts.get("running"), 1_000_000),
                           "sessions": self._bounded_count(counts.get("sessions"), 1_000_000),
                           "queued_by_agent": self._agent_counts(counts.get("queued_by_agent")),
                           "running_by_agent": self._agent_counts(counts.get("running_by_agent"))},
                "caps": {"max_concurrent": self._bounded_count(caps.get("max_concurrent"), 1_000_000),
                         "per_agent": self._bounded_count(caps.get("per_agent"), 1_000_000),
                         "queue_cap": self._bounded_count(caps.get("queue_cap"), 1_000_000),
                         "daily_cap": self._bounded_count(caps.get("daily_cap"), 1_000_000),
                         "usage_today_by_agent": self._agent_counts(caps.get("usage_today_by_agent"))},
                "kill_switch": out["kill_switch"], "state_corrupt": out.get("state_corrupt") is True,
                "generated_at": stamp if isinstance(stamp, str) and _STAMP_RE.match(stamp) else ""}

    def set_kill_switch(self, token_hash: str, d) -> tuple:
        """POST /api/desk/agents/kill-switch -> (status, {"kill_switch"}). Tier H (a fingerprint
        every time, on and off: tiers.kill_switch_tier); exactly {on, mutation_id} is forwarded.
        The daemon must echo kill_switch as the requested bool - anything else is a 502 and the
        signature is released so the same signed body may retry."""
        if not isinstance(d, dict):
            raise NeedsError(400, "bad_args", "a JSON object body is required")
        unknown = sorted(set(d) - KILL_SWITCH_FIELDS)
        if unknown:
            raise NeedsError(400, "bad_args", "unknown field(s): " + ", ".join(unknown)[:120])
        on = d.get("on")
        if not isinstance(on, bool):
            raise NeedsError(400, "bad_args", "on (a boolean) is required")

        def forward(mid):
            status, out = self._call("POST", "/api/bots/kill-switch",
                                     {"on": on, "mutation_id": mid}, CREATE_TIMEOUT)
            if out.get("kill_switch") is not on:
                raise NeedsError(502, "relay_bad_response",
                                 "mc-desk did not confirm the requested kill-switch state")
            self.log("claude", f"Bots kill switch {'on' if on else 'off'} from the phone")
            return status, {"kill_switch": on}

        return self._signed_mutation(self._kill_lock, self._kill_muts, token_hash, d, {"on": on},
                                     "desk-kill-switch", tiers.kill_switch_tier(on), forward)

    # ------------------------------------------------------------ GET /api/desk/offload + apply

    def _signed_count(self, v, hi: int) -> int:
        """A signed count within [-hi, hi] (RAM freed can be negative), else 0 - never invented."""
        n = self._num(v, -hi, hi)
        return int(n) if n is not None and float(n).is_integer() else 0

    def _clean_offload_host(self, raw):
        """One visibility host row, or None: name/online/RAM/chats/AI-mode/error only, bounded."""
        if not isinstance(raw, dict):
            return None
        name = self._clean(raw.get("name"), 40)
        if not name:
            return None
        return {"name": name, "online": raw.get("online") is True,
                "ram_total_mb": self._bounded_count(raw.get("ram_total_mb"), 10_000_000),
                "ram_free_mb": self._bounded_count(raw.get("ram_free_mb"), 10_000_000),
                "ram_known": raw.get("ram_known") is True,
                "chats_total": self._bounded_count(raw.get("chats_total"), 100_000),
                "chats_working": self._bounded_count(raw.get("chats_working"), 100_000),
                "chats_known": raw.get("chats_known") is True,
                "ai_mode": raw.get("ai_mode") is True,
                "error": self._clean(raw.get("error"), 300)}

    def _clean_offload_service(self, raw):
        """One essential/pausable catalog row, or None."""
        if not isinstance(raw, dict) or not self._clean(raw.get("name"), 80):
            return None
        return {"name": self._clean(raw.get("name"), 80),
                "tier": self._clean(raw.get("tier"), 20),
                "reason": self._clean(raw.get("reason"), 200),
                "in_gaming": self._clean(raw.get("in_gaming"), 20),
                "in_essential": self._clean(raw.get("in_essential"), 20)}

    def _clean_offload_step(self, raw):
        """One plan/execution step row, or None. Plan steps carry order/target, execution
        steps carry status; both shapes keep only their known fields."""
        if not isinstance(raw, dict) or not self._clean(raw.get("action"), 60):
            return None
        return {"order": self._bounded_count(raw.get("order"), 1000),
                "action": self._clean(raw.get("action"), 60),
                "target": self._clean(raw.get("target"), 40),
                "detail": self._clean(raw.get("detail"), 500),
                "status": self._clean(raw.get("status"), 40)}

    def offload(self) -> dict:
        """GET /api/desk/offload -> sanitized hub_offload_visibility (read, app bearer): profile,
        offload mode, decided host+reason, per-host RAM/chats, RAM freed, service catalog, plan
        back to seamless. An unknown profile or non-list hosts/services is a 502, never passed
        through for the app to guess at; malformed rows inside a list are dropped."""
        _, out = self._call("POST", "/api/tools/hub_offload_visibility", {}, ENGINES_TIMEOUT)
        if out.get("profile") not in OFFLOAD_PROFILES \
                or not isinstance(out.get("hosts"), list) \
                or not isinstance(out.get("services"), list):
            raise NeedsError(502, "relay_bad_response", "mc-desk did not return offload visibility")
        mode = out.get("offload_mode")
        plan = out.get("plan_to_seamless")
        return {"profile": out["profile"],
                "profile_label": self._clean(out.get("profile_label"), 80),
                "offload_mode": mode if mode in OFFLOAD_MODES else "",
                "decided_host": self._clean(out.get("decided_host"), 40),
                "decided_reason": self._clean(out.get("decided_reason"), 300),
                "hosts": [x for x in (self._clean_offload_host(h)
                                      for h in out["hosts"][:MAX_OFFLOAD_HOSTS]) if x],
                "ram_freed_mb": self._signed_count(out.get("ram_freed_mb"), 10_000_000),
                "ram_freed_known": out.get("ram_freed_known") is True,
                "services": [x for x in (self._clean_offload_service(s)
                                         for s in out["services"][:MAX_OFFLOAD_SERVICES]) if x],
                "running_where": {self._clean(k, 80): self._clean(v, 60)
                                  for k, v in list(out["running_where"].items())[:16]
                                  if self._clean(k, 80) and self._clean(v, 60)}
                                 if isinstance(out.get("running_where"), dict) else {},
                "plan_to_seamless": [x for x in (self._clean_offload_step(s) for s in
                                                 (plan[:MAX_OFFLOAD_STEPS] if isinstance(plan, list) else [])) if x]}

    def _clean_execution(self, raw, profile: str, execute: bool) -> dict:
        """The daemon's execution, sanitised; it must echo the requested profile and dry_run
        flag or the whole answer is a 502 (never a shown state mc-desk did not confirm)."""
        if not isinstance(raw, dict) or raw.get("profile") != profile \
                or raw.get("dry_run") is not (not execute) \
                or raw.get("phase") not in OFFLOAD_PHASES:
            raise NeedsError(502, "relay_bad_response",
                             "mc-desk did not confirm the requested offload profile")
        moved = []
        for m in (raw.get("moved_chats") if isinstance(raw.get("moved_chats"), list) else [])[:100]:
            if isinstance(m, dict) and self._clean(m.get("id"), 128):
                moved.append({"id": self._clean(m.get("id"), 128),
                              "new_id": self._clean(m.get("new_id"), 128),
                              "agent": self._clean(m.get("agent"), 40)})
        steps = raw.get("steps")
        return {"profile": profile,
                "from_profile": raw["from_profile"] if raw.get("from_profile") in OFFLOAD_PROFILES else "",
                "phase": raw["phase"], "dry_run": not execute,
                "executed": raw.get("executed") is True,
                "reason": self._clean(raw.get("reason"), MAX_OFFLOAD_REASON),
                "moved_chats": moved,
                "queued_local_chats": [x for x in (self._clean(c, 128) for c in
                                       (raw.get("queued_local_chats")
                                        if isinstance(raw.get("queued_local_chats"), list) else [])[:100]) if x],
                "paused_services": [x for x in (self._clean(s, 80) for s in
                                    (raw.get("paused_services")
                                     if isinstance(raw.get("paused_services"), list) else [])[:MAX_OFFLOAD_SERVICES]) if x],
                "skipped": [x for x in (self._clean(s, 300) for s in
                            (raw.get("skipped") if isinstance(raw.get("skipped"), list) else [])[:MAX_OFFLOAD_SERVICES]) if x],
                "notes": [x for x in (self._clean(s, 300) for s in
                          (raw.get("notes") if isinstance(raw.get("notes"), list) else [])[:MAX_OFFLOAD_SERVICES]) if x],
                "top_ram": [{"name": self._clean(c.get("name"), 80),
                             "ram_mb": self._bounded_count(c.get("ram_mb"), 10_000_000),
                             "count": self._bounded_count(c.get("count"), 1000)}
                            for c in (raw.get("top_ram") if isinstance(raw.get("top_ram"), list) else [])[:8]
                            if isinstance(c, dict) and self._clean(c.get("name"), 80)],
                "est_ram_freed_mb": self._bounded_count(raw.get("est_ram_freed_mb"), 10_000_000),
                "hibernated_chats": [x for x in (self._clean(c, 128) for c in
                                     (raw.get("hibernated_chats")
                                      if isinstance(raw.get("hibernated_chats"), list) else [])[:100]) if x],
                "stopped_local_model": self._clean(raw.get("stopped_local_model"), MAX_MODEL),
                "ram_free_before_mb": self._bounded_count(raw.get("ram_free_before_mb"), 10_000_000),
                "ram_free_after_mb": self._bounded_count(raw.get("ram_free_after_mb"), 10_000_000),
                "ram_known": raw.get("ram_known") is True,
                "ram_freed_mb": self._signed_count(raw.get("ram_freed_mb"), 10_000_000),
                "steps": [x for x in (self._clean_offload_step(s) for s in
                                      (steps[:MAX_OFFLOAD_STEPS] if isinstance(steps, list) else [])) if x],
                "error": self._clean(raw.get("error"), 500)}

    def apply_offload(self, token_hash: str, d) -> tuple:
        """POST /api/desk/offload/apply -> (status, {"execution", "error"?}). Tier 0
        (tiers.offload_tier); dry-run by default - execute must be explicit true, anything
        non-boolean is refused. Exactly {profile, reason, execute, mutation_id} is forwarded.
        A failed-and-rolled-back execution is still a 200 carrying phase/error for the app."""
        if not isinstance(d, dict):
            raise NeedsError(400, "bad_args", "a JSON object body is required")
        unknown = sorted(set(d) - OFFLOAD_FIELDS)
        if unknown:
            raise NeedsError(400, "bad_args", "unknown field(s): " + ", ".join(unknown)[:120])
        profile = d.get("profile")
        if profile not in OFFLOAD_PROFILES:
            raise NeedsError(400, "bad_args", "profile must be seamless, essential or gaming")
        execute = d.get("execute", False)
        if not isinstance(execute, bool):
            raise NeedsError(400, "bad_args", "execute (a boolean) is required")
        reason = d.get("reason", "")
        if not isinstance(reason, str) or _control(reason) or len(reason) > MAX_OFFLOAD_REASON:
            raise NeedsError(400, "bad_args",
                             f"reason must be at most {MAX_OFFLOAD_REASON} characters, no control characters")

        def forward(mid):
            status, out = self._call(
                "POST", "/api/tools/hub_offload_mode_apply",
                {"profile": profile, "reason": reason, "execute": execute, "mutation_id": mid},
                OFFLOAD_EXECUTE_TIMEOUT if execute else CREATE_TIMEOUT)
            result = {"execution": self._clean_execution(out.get("execution"), profile, execute)}
            if self._clean(out.get("error"), 500):
                result["error"] = self._clean(out.get("error"), 500)
            self.log("claude", f"Offload profile {profile} "
                               f"{'executed' if execute else 'dry-run'} from the phone "
                               f"({result['execution']['phase']})")
            return status, result

        return self._signed_mutation(self._offload_lock, self._offload_muts, token_hash, d,
                                     {"profile": profile, "reason": reason, "execute": execute},
                                     "desk-offload-apply", tiers.offload_tier(profile, execute), forward)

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

    def cancel_load(self, token_hash: str, d) -> tuple:
        """DELETE /api/desk/local/load -> (status, sanitized load status). Tier 0, like the load itself.

        Signed {mutation_id, ts, sig} over "desk-local-load-cancel|<mid>|<ts>|<content_hash({cancel: true})>".
        Shares the load mutation cache/lock: a replayed cancel dedupes, and a mutation_id spent on a load
        can never replay as a cancel (409). Signature released when nothing was decided (daemon unreachable
        or malformed answer: cancelling again is idempotent), kept on a daemon 400/409/429 answer."""
        if not isinstance(d, dict):
            raise NeedsError(400, "bad_args", "a JSON object body is required")
        unknown = sorted(set(d) - CANCEL_LOAD_FIELDS)
        if unknown:
            raise NeedsError(400, "bad_args", "unknown field(s): " + ", ".join(unknown)[:120])
        mid = str(d.get("mutation_id") or "")
        if not MUT_RE.match(mid):
            raise NeedsError(400, "bad_args", "mutation_id (8-128 letters, digits, - _) is required")
        phash = content_hash({"cancel": True})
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
                self.claude.verify(token_hash, f"desk-local-load-cancel|{mid}|{ts}|{phash}", sig, ts, tier=tier)
            except PermissionError as e:
                raise NeedsError(403, "fingerprint", str(e), tier=tier) from None
            try:
                status, out = self._call("DELETE", "/api/local/load", None, CREATE_TIMEOUT)
                result = self._clean_load(out, LOAD_STATES)
            except NeedsError as e:
                if sig and e.status not in (400, 409, 429):
                    self.claude.release_sig(sig)
                raise
            self._load_muts[(token_hash, mid)] = {"hash": phash, "result": (status, result), "at": time.time()}
            self.log("claude", "Local model load cancel requested from the phone")
            return status, result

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

    # ------------------------------------------------------------ graphify (visual explorer)

    def _gcount(self, v, cap=10_000_000):
        return v if isinstance(v, int) and not isinstance(v, bool) and 0 <= v <= cap else 0

    def graphify_status(self) -> dict:
        """GET /api/desk/graphify/status -> sanitized daemon Graphify status (read, app bearer)."""
        _, out = self._call("GET", "/api/graphify/status", None, ENGINES_TIMEOUT, pass_404=True)
        projects = []
        raw = out.get("projects") if isinstance(out.get("projects"), list) else []
        for item in raw[:32]:
            if not isinstance(item, dict):
                continue
            name = self._clean(item.get("name"), 80)
            if not name:
                continue
            projects.append({"name": name, "on": item.get("on") is True,
                             "docs": self._gcount(item.get("docs"))})
        return {"docs": self._gcount(out.get("docs")), "nodes": self._gcount(out.get("nodes")),
                "edges": self._gcount(out.get("edges")), "terms": self._gcount(out.get("terms")),
                "projects": projects}

    def graphify_graph(self, d) -> dict:
        """POST /api/desk/graphify/graph -> capped sanitized subgraph (read, app bearer).

        Exactly {project,q,node,depth,limit_nodes,limit_edges} is forwarded, each validated
        and clamped here first (depth 1-3, nodes <=300, edges <=800), so the phone can never
        ask the daemon for an unbounded graph. The answer is whitelisted field by field.
        """
        if not isinstance(d, dict) or set(d) - {"project", "q", "node", "depth", "limit_nodes", "limit_edges"}:
            raise NeedsError(400, "bad_args", "graphify graph body has unknown fields")
        body = {}
        for k, cap in (("project", 80), ("q", 300), ("node", 300)):
            v = d.get(k, "")
            if not isinstance(v, str) or len(v) > cap or _control(v):
                raise NeedsError(400, "bad_args", f"{k} must be a short string")
            body[k] = v.strip()
        for k, lo, hi, default in (("depth", 1, 3, 2), ("limit_nodes", 10, 300, 160),
                                   ("limit_edges", 10, 800, 400)):
            v = d.get(k, default)
            if not isinstance(v, int) or isinstance(v, bool):
                raise NeedsError(400, "bad_args", f"{k} must be an integer")
            body[k] = max(lo, min(hi, v))
        _, out = self._call("POST", "/api/graphify/graph", body, ENGINES_TIMEOUT, pass_404=True)
        nodes, seen = [], set()
        raw = out.get("nodes") if isinstance(out.get("nodes"), list) else []
        for item in raw[:300]:
            if not isinstance(item, dict):
                continue
            nid = self._clean(item.get("id"), 400)
            if not nid or nid in seen:
                continue
            seen.add(nid)
            nodes.append({"id": nid, "kind": self._clean(item.get("kind"), 40),
                          "label": self._clean(item.get("label"), 160) or nid,
                          "project": self._clean(item.get("project"), 80),
                          "path": self._clean(item.get("path"), 400),
                          "degree": self._gcount(item.get("degree"), 100_000)})
        edges = []
        raw = out.get("edges") if isinstance(out.get("edges"), list) else []
        for item in raw[:800]:
            if not isinstance(item, dict):
                continue
            frm, to = self._clean(item.get("from"), 400), self._clean(item.get("to"), 400)
            typ = item.get("type")
            if frm in seen and to in seen and typ in ("contains", "defines", "imports", "refs", "mentions"):
                edges.append({"from": frm, "to": to, "type": typ})
        hits = []
        raw = out.get("hits") if isinstance(out.get("hits"), list) else []
        for item in raw[:12]:
            if not isinstance(item, dict):
                continue
            score = item.get("score")
            hits.append({"project": self._clean(item.get("project"), 80),
                         "path": self._clean(item.get("path"), 400),
                         "kind": self._clean(item.get("kind"), 40),
                         "title": self._clean(item.get("title"), 200),
                         "snippet": self._clean(item.get("snippet"), 400),
                         "score": score if isinstance(score, (int, float)) and not isinstance(score, bool)
                         and math.isfinite(score) else 0,
                         "symbols": [self._clean(x, 120) for x in (item.get("symbols") or [])[:8]
                                     if isinstance(x, str) and self._clean(x, 120)]})
        took = out.get("took_ms")
        return {"center": self._clean(out.get("center"), 400), "nodes": nodes, "edges": edges,
                "hits": hits, "truncated": out.get("truncated") is True,
                "total_nodes": self._gcount(out.get("total_nodes")),
                "total_edges": self._gcount(out.get("total_edges")),
                "took_ms": took if isinstance(took, (int, float)) and not isinstance(took, bool)
                and math.isfinite(took) and 0 <= took <= 600_000 else 0}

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
    def _sig(d, tier: str = "0") -> str:
        """The body's sig: "" when absent/empty (tier 0 needs none; at tier H verify() then refuses).
        A sig that IS sent must be a plausible P-256 DER signature (~96 b64 chars) or it is refused -
        never silently dropped, so a malformed signature cannot slip through as "no signature". The
        refusal carries the route's tier so the app prompts at the right strength."""
        sig = d.get("sig")
        if sig is None or sig == "":
            return ""
        if not isinstance(sig, str) or len(sig) > 512:
            raise NeedsError(403, "fingerprint", "bad signature", tier=tier)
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
    # ------------------------------------------------------------ routines (scheduled script/AI steps)

    @staticmethod
    def _check_routine_id(rid) -> None:
        if not isinstance(rid, str) or not CHAT_ID_RE.match(rid) or ".." in rid:
            raise NeedsError(400, "bad_args", "bad routine id")

    @staticmethod
    def _check_step(step) -> dict:
        """One routine step as forwarded: whitelisted keys, bounded scalar/list-of-string values.
        A step must say what it does: a command/cmd/script or a prompt/text (the daemon decides
        the rest); anything else is a 400 before any relay, never silently trimmed into a no-op."""
        if not isinstance(step, dict) or not step:
            raise NeedsError(400, "bad_args", "each step must be an object")
        unknown = sorted(set(step) - STEP_FIELDS)
        if unknown:
            raise NeedsError(400, "bad_args", "unknown step field(s): " + ", ".join(unknown)[:120])
        out = {}
        for k, v in step.items():
            if isinstance(v, bool):
                out[k] = v
            elif isinstance(v, (int, float)) and not isinstance(v, bool):
                if v != v or v in (float("inf"), float("-inf")) or abs(v) > 1_000_000:
                    raise NeedsError(400, "bad_args", f"step {k} is out of range")
                out[k] = v
            elif isinstance(v, str):
                if _control(v, allowed="\t\n\r") or len(v.encode("utf-8")) > MAX_FIRST_MESSAGE:
                    raise NeedsError(400, "bad_args", f"step {k} must be text up to 64 KiB, no control characters")
                out[k] = v
            elif isinstance(v, list) and k == "args" and len(v) <= 32 \
                    and all(isinstance(x, str) and not _control(x) and len(x) <= 1024 for x in v):
                out[k] = list(v)
            else:
                raise NeedsError(400, "bad_args", f"step {k} has a bad type")
        if not any(str(out.get(k) or "").strip()
                   for k in ("command", "cmd", "script", "prompt", "prompt_template", "text")):
            raise NeedsError(400, "bad_args", "each step needs a command or a prompt")
        return out

    @classmethod
    def _validate_routine(cls, d, partial: bool) -> dict:
        """The routine content fields, exactly as signed and forwarded. Create (partial=False)
        requires name+schedule+steps; update (partial=True) requires at least one field. Optional
        fields are validated only when present and forwarded only then (no invented defaults)."""
        if not isinstance(d, dict):
            raise NeedsError(400, "bad_args", "a JSON object body is required")
        unknown = sorted(set(d) - ROUTINE_BODY_FIELDS)
        if unknown:
            raise NeedsError(400, "bad_args", "unknown field(s): " + ", ".join(unknown)[:120])
        c = {}
        for k, cap in (("name", MAX_ROUTINE_NAME), ("schedule", MAX_SCHEDULE), ("timezone", 64),
                       ("overlap", 32), ("missed", 32)):
            if k in d:
                v = d[k]
                if not isinstance(v, str) or not v.strip() or len(v) > cap or _control(v):
                    raise NeedsError(400, "bad_args", f"{k} must be 1-{cap} characters, no control characters")
                c[k] = v.strip() if k == "name" else v
        if "enabled" in d:
            if not isinstance(d["enabled"], bool):
                raise NeedsError(400, "bad_args", "enabled (a boolean) is required")
            c["enabled"] = d["enabled"]
        for k in ("notify_on_change", "wake_pc"):
            if k in d:
                if not isinstance(d[k], bool):
                    raise NeedsError(400, "bad_args", f"{k} (a boolean) is required")
                c[k] = d[k]
        if "caps" in d:
            caps = d["caps"]
            if not isinstance(caps, dict) or not caps or set(caps) - set(CAP_FIELDS) or any(
                    not isinstance(v, int) or isinstance(v, bool) or not 0 <= v <= 100000
                    for v in caps.values()):
                raise NeedsError(400, "bad_args",
                                 "caps must be an object over " + "/".join(CAP_FIELDS) + " (ints >= 0)")
            c["caps"] = dict(caps)
        if "notify" in d:
            v = d["notify"]
            if not isinstance(v, (bool, str)) or (isinstance(v, str) and (len(v) > 32 or _control(v))):
                raise NeedsError(400, "bad_args", "notify must be a boolean or a short string")
            c["notify"] = v
        if "steps" in d:
            steps = d["steps"]
            if not isinstance(steps, list) or not 1 <= len(steps) <= MAX_STEPS:
                raise NeedsError(400, "bad_args", f"steps must be a list of 1-{MAX_STEPS} steps")
            c["steps"] = [cls._check_step(s) for s in steps]
        if partial:
            if not c:
                raise NeedsError(400, "bad_args", "nothing to update")
        else:
            for k in ("name", "schedule", "steps"):
                if k not in c:
                    raise NeedsError(400, "bad_args", f"{k} is required")
        return c


    # -- phone <-> daemon translation (see ROUTINE_CONTENT_FIELDS note) --

    @staticmethod
    def _daemon_schedule(v) -> dict:
        """Phone schedule string -> daemon schedule object. Bare 5-field cron, the display
        forms _clean_routine emits (preset/once/cron-prefixed, so a read-back round-trips),
        or an already-nested daemon object (whitelisted keys only)."""
        if isinstance(v, dict):
            out = {k: v[k] for k in ("kind", "preset", "time", "day", "expr", "at")
                   if isinstance(v.get(k), str) and v[k]}
            if not out.get("kind"):
                raise NeedsError(400, "bad_args", "schedule object needs kind")
            return out
        text = str(v or "").strip()
        parts = text.split()
        if text.startswith("cron ") and len(parts) == 6:
            return {"kind": "cron", "expr": " ".join(parts[1:])}
        if len(parts) == 5:
            return {"kind": "cron", "expr": text}
        if text == "hourly":
            return {"kind": "preset", "preset": "hourly"}
        if len(parts) == 2 and parts[0] in ("daily", "weekdays", "weekends"):
            return {"kind": "preset", "preset": parts[0], "time": parts[1]}
        if len(parts) == 3 and parts[0] == "weekly":
            return {"kind": "preset", "preset": "weekly", "day": parts[1], "time": parts[2]}
        if len(parts) == 2 and parts[0] == "once":
            return {"kind": "once", "at": parts[1]}
        raise NeedsError(400, "bad_args",
                         "schedule must be a 5-field cron or daily/weekdays/weekends HH:MM, "
                         "weekly <day> HH:MM, hourly, or once <time>")

    @staticmethod
    def _phone_schedule(v) -> str:
        """Daemon schedule object -> the one display string the phone shows/edits."""
        if isinstance(v, str):
            return v
        if not isinstance(v, dict):
            return ""
        kind = v.get("kind")
        if kind == "cron":
            return str(v.get("expr") or "")
        if kind == "once":
            return ("once " + str(v.get("at") or "")).strip()
        if kind == "preset":
            preset = str(v.get("preset") or "")
            if preset == "hourly":
                return "hourly"
            if preset == "weekly":
                return f"weekly {v.get('day') or ''} {v.get('time') or ''}".strip()
            return f"{preset} {v.get('time') or ''}".strip()
        return ""

    @staticmethod
    def _daemon_step(step: dict) -> dict:
        """Phone step (aliases allowed) -> daemon step (kind/cmd/prompt_template/... only;
        the daemon decoder refuses unknown fields, so aliases never reach it)."""
        kind = str(step.get("kind") or step.get("type") or "").strip().lower()
        cmd = step.get("cmd") or step.get("command") or step.get("script") or ""
        prompt = step.get("prompt_template") or step.get("prompt") or step.get("text") or ""
        if not kind:
            kind = "script" if str(cmd).strip() else "ai"
        out = {"kind": kind}
        for k in ("name", "engine", "model", "folder", "stdout_contains", "on_fail", "mode", "when"):
            if isinstance(step.get(k), str) and step[k]:
                out[k] = step[k]
        if str(cmd).strip():
            out["cmd"] = cmd
        if str(prompt).strip():
            out["prompt_template"] = prompt
        timeout = step.get("timeout_s", step.get("timeout"))
        if isinstance(timeout, (int, float)) and not isinstance(timeout, bool):
            out["timeout_s"] = int(timeout)
        if isinstance(step.get("expect_exit"), int) and not isinstance(step.get("expect_exit"), bool):
            out["expect_exit"] = step["expect_exit"]
        if step.get("always") is True:
            out["always"] = True
        return out

    @classmethod
    def _daemon_routine(cls, content: dict) -> dict:
        """Validated phone content -> daemon routine body (create, or merged update)."""
        out = {}
        for k in ("name", "timezone", "enabled", "overlap", "notify_on_change", "wake_pc", "caps"):
            if k in content:
                out[k] = content[k]
        if "schedule" in content:
            out["schedule"] = cls._daemon_schedule(content["schedule"])
        if "steps" in content:
            out["steps"] = [cls._daemon_step(s) for s in content["steps"]]
        if "missed" in content:
            out["missed"] = "run_once" if content["missed"] == "run" else content["missed"]
        if "notify" in content:
            n = content["notify"]
            out["notify"] = ("push" if n else "silent") if isinstance(n, bool) else n
        return out

    @classmethod
    def _daemon_full(cls, raw) -> dict:
        """A daemon routine as read back, whitelisted to the fields a PUT replace must carry
        (so a partial phone update cannot silently drop caps/wake_pc/notify_on_change)."""
        if not isinstance(raw, dict):
            raise NeedsError(502, "relay_bad_response", "mc-desk did not return this routine")
        out = {}
        for k in ("name", "timezone", "enabled", "overlap", "missed", "notify",
                  "notify_on_change", "wake_pc"):
            if k in raw:
                out[k] = raw[k]
        if isinstance(raw.get("schedule"), dict):
            out["schedule"] = cls._daemon_schedule(raw["schedule"])
        if isinstance(raw.get("caps"), dict):
            out["caps"] = {k: raw["caps"][k] for k in CAP_FIELDS
                           if isinstance(raw["caps"].get(k), int)}
        steps = raw.get("steps") if isinstance(raw.get("steps"), list) else []
        out["steps"] = [{k: s[k] for k in DAEMON_STEP_FIELDS if k in s}
                        for s in steps[:MAX_STEPS] if isinstance(s, dict)]
        return out

    def _clean_step(self, raw):
        """One daemon step -> phone step: type/command/prompt aliases the app reads, plus the
        daemon names (kind/cmd/prompt_template/timeout_s/...) so it can be sent back as-is.
        Strings cleaned/redacted/capped; unknown keys dropped."""
        if not isinstance(raw, dict):
            return None
        out = {}
        kind = self._clean(raw.get("kind") or raw.get("type"), 40)
        if kind:
            out["type"] = kind
            out["kind"] = kind
        cmd = raw.get("cmd") or raw.get("command") or raw.get("script")
        if isinstance(cmd, str) and cmd:
            out["command"] = self._clean_text(cmd, MAX_FIRST_MESSAGE)
            out["cmd"] = out["command"]
        prompt = raw.get("prompt_template") or raw.get("prompt") or raw.get("text")
        if isinstance(prompt, str) and prompt:
            out["prompt"] = self._clean_text(prompt, MAX_FIRST_MESSAGE)
            out["prompt_template"] = out["prompt"]
        for k in ("name", "engine", "model", "folder", "stdout_contains", "on_fail", "mode", "when"):
            if self._clean(raw.get(k), 200):
                out[k] = self._clean(raw.get(k), 200)
        for k in ("timeout_s", "expect_exit"):
            v = raw.get(k)
            if isinstance(v, int) and not isinstance(v, bool) and abs(v) <= 1_000_000:
                out[k] = v
        if raw.get("always") is True:
            out["always"] = True
        return out or None

    def _clean_warnings(self, raw) -> list:
        if not isinstance(raw, list):
            return []
        return [w for w in (self._clean(x, 300) for x in raw[:5]) if w]

    def _clean_routine(self, raw):
        """One daemon routine/template -> phone routine, or None. Templates arrive nested
        ({id,name,description,routine:{...}}): the nested routine is cleaned and the
        template id/name/description win. Schedule object -> display string; warnings,
        caps, notify_on_change, wake_pc, version, pending_runs ride along bounded.
        A row whose id the phone could not act on is dropped; `enabled` is a real bool."""
        if not isinstance(raw, dict):
            return None
        nested = raw.get("routine") if isinstance(raw.get("routine"), dict) else None
        src = nested if nested is not None else raw
        rid = self._clean(raw.get("id") or src.get("id"), 128)
        if not CHAT_ID_RE.match(rid) or ".." in rid:
            return None
        r = {"id": rid,
             "name": self._clean(raw.get("name") or src.get("name"), MAX_ROUTINE_NAME),
             "schedule": self._clean(self._phone_schedule(src.get("schedule")), MAX_SCHEDULE),
             "timezone": self._clean(src.get("timezone"), 64),
             "enabled": src.get("enabled") is True,
             "overlap": self._clean(src.get("overlap"), 32),
             "missed": self._clean(src.get("missed"), 32),
             "last_status": self._clean(src.get("last_status"), 40)}
        notify = src.get("notify")
        r["notify"] = notify if isinstance(notify, bool) else self._clean(notify, 32)
        for k in ("last_run", "next_run"):
            stamp = src.get(k)
            r[k] = stamp if isinstance(stamp, str) and _STAMP_RE.match(stamp) else ""
        if self._clean(raw.get("description") or src.get("description"), 300):
            r["description"] = self._clean(raw.get("description") or src.get("description"), 300)
        raw_steps = src.get("steps") if isinstance(src.get("steps"), list) else []
        r["steps"] = [x for x in (self._clean_step(x) for x in raw_steps[:MAX_STEPS]) if x]
        warnings = self._clean_warnings(src.get("warnings"))
        if warnings:
            r["warnings"] = warnings
        if isinstance(src.get("caps"), dict):
            caps = {k: src["caps"][k] for k in CAP_FIELDS
                    if isinstance(src["caps"].get(k), int)
                    and not isinstance(src["caps"].get(k), bool)}
            if caps:
                r["caps"] = caps
        for k in ("notify_on_change", "wake_pc"):
            if isinstance(src.get(k), bool):
                r[k] = src[k]
        for k in ("version", "pending_runs"):
            if isinstance(src.get(k), int) and not isinstance(src.get(k), bool):
                r[k] = src[k]
        return r

    def _clean_run(self, raw):
        """One daemon run -> phone run: started_at/finished_at -> started/finished, step
        stdout_tail -> summary, detail -> error (failed/parked/interrupted only). The
        rendered AI prompt and idempotency keys never reach the phone."""
        if not isinstance(raw, dict):
            return None
        run = {"id": self._clean(raw.get("id"), 128),
               "routine_id": self._clean(raw.get("routine_id"), 128),
               "status": self._clean(raw.get("status"), 40),
               "summary": self._clean_text(raw.get("summary"), 4000)}
        for phone, daemon in (("started", "started_at"), ("finished", "finished_at")):
            stamp = raw.get(daemon) or raw.get(phone)
            run[phone] = stamp if isinstance(stamp, str) and _STAMP_RE.match(stamp) else ""
        if self._clean(raw.get("trigger"), 40):
            run["trigger"] = self._clean(raw.get("trigger"), 40)
        if isinstance(raw.get("ai_turns"), int) and not isinstance(raw.get("ai_turns"), bool):
            run["ai_turns"] = raw["ai_turns"]
        if isinstance(raw.get("changed"), bool):
            run["changed"] = raw["changed"]
        raw_steps = raw.get("steps") if isinstance(raw.get("steps"), list) else []
        steps = []
        for st in raw_steps[:MAX_STEPS]:
            if not isinstance(st, dict):
                continue
            status = self._clean(st.get("status"), 40)
            step = {"name": self._clean(st.get("name") or st.get("kind"), MAX_ROUTINE_NAME),
                    "status": status,
                    "summary": self._clean_text(
                        st.get("stdout_tail") or st.get("summary") or st.get("output"), 4000)}
            detail = st.get("detail") or st.get("error")
            if detail and status in ("failed", "parked", "interrupted", "error"):
                step["error"] = self._clean_text(detail, 1000)
            steps.append(step)
        run["steps"] = steps
        return run

    @staticmethod
    def _unwrap_list(out: dict, *keys):
        for k in keys:
            if isinstance(out.get(k), list):
                return out[k]
        return None

    def routines(self) -> dict:
        """GET /api/desk/routines -> {"routines": [sanitized]} (read, app bearer only)."""
        _, out = self._call("GET", "/api/routines", None, ENGINES_TIMEOUT, pass_404=True)
        raw = self._unwrap_list(out, "routines", "items")
        if raw is None:
            raise NeedsError(502, "relay_bad_response", "mc-desk did not return a routine list")
        seen, routines = set(), []
        for item in raw[:MAX_ROUTINES]:
            r = self._clean_routine(item)
            if r and r["id"] not in seen:
                seen.add(r["id"])
                routines.append(r)
        notes = []
        raw_notes = out.get("notifications") if isinstance(out.get("notifications"), list) else []
        for n in raw_notes[:20]:
            if not isinstance(n, dict):
                continue
            stamp = n.get("created_at")
            notes.append({"id": n.get("id") if isinstance(n.get("id"), int) else 0,
                          "routine_id": self._clean(n.get("routine_id"), 128),
                          "run_id": self._clean(n.get("run_id"), 128),
                          "kind": self._clean(n.get("kind"), 40),
                          "title": self._clean(n.get("title"), 200),
                          "body": self._clean_text(n.get("body"), 1000),
                          "created_at": stamp if isinstance(stamp, str)
                          and _STAMP_RE.match(stamp) else "",
                          "read": n.get("read") is True})
        return {"routines": routines, "notifications": notes}

    def routine(self, rid: str) -> dict:
        """GET /api/desk/routines/{id} -> one sanitized routine (read, app bearer only)."""
        self._check_routine_id(rid)
        _, out = self._call("GET", f"/api/routines/{urllib.parse.quote(rid, safe='')}",
                            None, ENGINES_TIMEOUT, pass_404=True)
        r = self._clean_routine(out.get("routine") if isinstance(out.get("routine"), dict) else out)
        if not r or r["id"] != rid:
            raise NeedsError(502, "relay_bad_response", "mc-desk did not return this routine")
        return r

    def routine_runs(self, rid: str) -> dict:
        """GET /api/desk/routines/{id}/runs -> {"id", "runs": [sanitized, daemon order]} (read)."""
        self._check_routine_id(rid)
        _, out = self._call("GET", f"/api/routines/{urllib.parse.quote(rid, safe='')}/runs",
                            None, ENGINES_TIMEOUT, pass_404=True)
        raw = self._unwrap_list(out, "runs", "items")
        if raw is None:
            raise NeedsError(502, "relay_bad_response", "mc-desk did not return a run list")
        return {"id": rid, "runs": [r for r in (self._clean_run(x) for x in raw[:MAX_RUNS]) if r]}

    def routine_templates(self) -> dict:
        """GET /api/desk/routines/templates -> {"templates": [sanitized]} (read, app bearer only).
        Templates ship disabled on the daemon; the sanitized `enabled` says so, never invented."""
        _, out = self._call("GET", "/api/routines/templates", None, ENGINES_TIMEOUT, pass_404=True)
        raw = self._unwrap_list(out, "templates", "items")
        if raw is None:
            raise NeedsError(502, "relay_bad_response", "mc-desk did not return a template list")
        seen, templates = set(), []
        for item in raw[:MAX_TEMPLATES]:
            t = self._clean_routine(item)
            if t and t["id"] not in seen:
                seen.add(t["id"])
                templates.append(t)
        return {"templates": templates}

    def routine_alerts(self) -> list:
        """Failed routines for the Needs payload (additive "routine_alerts", never Needs items):
        [{id, name, last_status, last_run}] for last_status in ROUTINE_FAILED. Cached 60 s and
        best-effort: not configured / daemon down / bad answer all yield the last known list
        (initially []), so Needs is never blocked or broken by routines. Short 2 s timeout."""
        now = time.monotonic()
        if now - self._alerts_at < ROUTINE_ALERTS_TTL:
            return list(self._alerts)
        self._alerts_at = now          # stamp first: a dead daemon is retried at most once a minute
        if not self.configured:
            self._alerts = []
            return []
        try:
            _, out = self._call("GET", "/api/routines", None, 2, pass_404=True)
            raw = self._unwrap_list(out, "routines", "items") or []
            alerts = []
            for item in raw[:MAX_ROUTINES]:
                r = self._clean_routine(item)
                if r and r["last_status"].lower() in ROUTINE_FAILED:
                    alerts.append({"id": r["id"], "name": r["name"],
                                   "last_status": r["last_status"], "last_run": r["last_run"]})
            self._alerts = alerts
        except Exception:
            pass                        # keep the last known list; Needs must not fail over routines
        return list(self._alerts)

    def _routine_mutation(self, token_hash: str, d, action: str, content: dict, forward) -> tuple:
        """The signed-mutation shell for routines, mirroring _queue_mutation: mutation_id shape,
        the 10-minute (token hash, mutation_id) replay cache (one cache for every routine op, so
        an id used to create can never replay as a delete), ts/sig shape, verify at
        tiers.routine_tier(action) (all "0"), then forward() -> (status, result). A NeedsError
        from forward() releases the signature unless the daemon decided (400/404/409)."""
        if not isinstance(d, dict):
            raise NeedsError(400, "bad_args", "a JSON object body is required")
        mid = str(d.get("mutation_id") or "")
        if not MUT_RE.match(mid):
            raise NeedsError(400, "bad_args", "mutation_id (8-128 letters, digits, - _) is required")
        phash = content_hash(content)
        with self._routine_lock:
            now = time.time()
            self._routine_muts = {k: e for k, e in self._routine_muts.items() if now - e["at"] <= MUTATION_TTL}
            prev = self._routine_muts.get((token_hash, mid))
            if prev is not None:
                if prev["hash"] != phash:
                    raise NeedsError(409, "mutation_id_reused", "this mutation_id was used for a different request")
                status, result = prev["result"]
                return status, dict(result, deduped=True)
            ts = d.get("ts")
            if not isinstance(ts, int) or isinstance(ts, bool) or not 0 <= ts <= 253402300799:
                raise NeedsError(400, "bad_args", "bad ts")
            sig = self._sig(d)
            tier = tiers.routine_tier(action)
            try:
                self.claude.verify(token_hash, f"desk-routine-{action}|{mid}|{ts}|{phash}", sig, ts, tier=tier)
            except PermissionError as e:
                raise NeedsError(403, "fingerprint", str(e), tier=tier) from None
            try:
                status, result = forward()
            except NeedsError as e:
                if sig and e.status not in (400, 404, 409):
                    self.claude.release_sig(sig)   # nothing was decided: the signed body may be tried again
                raise
            self._routine_muts[(token_hash, mid)] = {"hash": phash, "result": (status, result), "at": time.time()}
            return status, result

    def _routine_answer(self, out: dict, rid: str = "") -> dict:
        """A daemon routine answer (flat or nested under "routine"), sanitized. When [rid] is
        given the echo must name it - anything else is a 502, never passed through to guess at."""
        r = self._clean_routine(out.get("routine") if isinstance(out.get("routine"), dict) else out)
        if not r or (rid and r["id"] != rid):
            raise NeedsError(502, "relay_bad_response", "mc-desk did not return the routine")
        warnings = self._clean_warnings(out.get("warnings"))
        if warnings:
            r["warnings"] = warnings
        return r

    def routine_create(self, token_hash: str, d) -> tuple:
        """POST /api/desk/routines -> (status, sanitized routine). Tier 0; the validated phone
        content is translated to the daemon shape and forwarded (no mutation_id: the daemon's
        routine bodies have no such field, dedupe is Pi-side via the replay cache). Secret-scan
        warnings from the daemon ride back on the routine, never dropped."""
        content = self._validate_routine(d, partial=False)

        def forward():
            status, out = self._call("POST", "/api/routines", self._daemon_routine(content),
                                     CREATE_TIMEOUT, pass_404=True)
            r = self._routine_answer(out)
            self.log("claude", f"Routine '{r['name']}' created from the phone")
            return status, r

        return self._routine_mutation(token_hash, d, "create", content, forward)

    def routine_update(self, token_hash: str, rid: str, d) -> tuple:
        """PUT /api/desk/routines/{id} -> (status, sanitized routine). Tier 0, partial phone
        fields. The daemon PUT is a full replace, so the current routine is read first and
        the partial fields merged onto it (caps/wake_pc/steps survive a rename)."""
        self._check_routine_id(rid)
        content = self._validate_routine(d, partial=True)

        def forward():
            _, cur = self._call("GET", f"/api/routines/{urllib.parse.quote(rid, safe='')}",
                                None, ENGINES_TIMEOUT, pass_404=True)
            raw = cur.get("routine") if isinstance(cur.get("routine"), dict) else cur
            merged = dict(self._daemon_full(raw), **self._daemon_routine(content))
            status, out = self._call("PUT", f"/api/routines/{urllib.parse.quote(rid, safe='')}",
                                     merged, CREATE_TIMEOUT, pass_404=True)
            r = self._routine_answer(out, rid)
            self.log("claude", f"Routine '{r['name']}' updated from the phone")
            return status, r

        return self._routine_mutation(token_hash, d, "update", dict(content, routine_id=rid), forward)

    def routine_delete(self, token_hash: str, rid: str, d) -> tuple:
        """DELETE /api/desk/routines/{id} -> (status, {"id", "deleted": True}). Tier 0. The daemon
        may answer {ok}/{deleted} or the routine itself; only an explicit refusal shape is a 502."""
        self._check_routine_id(rid)
        if not isinstance(d, dict):
            raise NeedsError(400, "bad_args", "a JSON object body is required")
        unknown = sorted(set(d) - frozenset(("mutation_id", "ts", "sig")))
        if unknown:
            raise NeedsError(400, "bad_args", "unknown field(s): " + ", ".join(unknown)[:120])

        def forward():
            status, out = self._call("DELETE", f"/api/routines/{urllib.parse.quote(rid, safe='')}",
                                     None, CREATE_TIMEOUT, pass_404=True)
            if out.get("deleted") is False or out.get("ok") is False:
                raise NeedsError(502, "relay_bad_response", "mc-desk did not confirm the delete")
            self.log("claude", "Routine deleted from the phone")
            return status, {"id": rid, "deleted": True}

        return self._routine_mutation(token_hash, d, "delete", {"routine_id": rid}, forward)

    def routine_action(self, token_hash: str, rid: str, action: str, d) -> tuple:
        """POST /api/desk/routines/{id}/run|dry-run|enable|disable -> (status, result). Tier 0.
        run/dry-run answer the sanitized run when the daemon returns one (flat or under "run"),
        else {"id", "started": True}; enable/disable must echo the routine with the requested
        enabled bool (the set_chat_auto echo pattern), anything else is a 502."""
        self._check_routine_id(rid)
        if action not in ROUTINE_ACTIONS:
            raise NeedsError(400, "bad_args", "action must be one of " + ", ".join(ROUTINE_ACTIONS))
        if not isinstance(d, dict):
            raise NeedsError(400, "bad_args", "a JSON object body is required")
        unknown = sorted(set(d) - frozenset(("mutation_id", "ts", "sig")))
        if unknown:
            raise NeedsError(400, "bad_args", "unknown field(s): " + ", ".join(unknown)[:120])

        def forward():
            status, out = self._call("POST", f"/api/routines/{urllib.parse.quote(rid, safe='')}/{action}",
                                     {}, CREATE_TIMEOUT, pass_404=True)
            if action in ("enable", "disable"):
                r = self._routine_answer(out, rid)
                if r["enabled"] is not (action == "enable"):
                    raise NeedsError(502, "relay_bad_response",
                                     "mc-desk did not confirm the requested enabled state")
                self.log("claude", f"Routine '{r['name']}' {'enabled' if r['enabled'] else 'disabled'} from the phone")
                return status, r
            raw_run = out.get("run") if isinstance(out.get("run"), dict) else out
            run = self._clean_run(raw_run) if isinstance(raw_run, dict) and (
                raw_run.get("status") or raw_run.get("started") or raw_run.get("summary")) else None
            self.log("claude", f"Routine {action} requested from the phone")
            if run:
                run["routine_id"] = run["routine_id"] or rid
                return status, {"id": rid, "run": run}
            return status, {"id": rid, "started": True}

        return self._routine_mutation(token_hash, d, action, {"routine_id": rid, "action": action}, forward)

    def routine_from_template(self, token_hash: str, d) -> tuple:
        """POST /api/desk/routines/from-template {template, name?, enabled?} -> (status, routine).
        Tier 0. The template id is shape-checked here; the daemon is the authority on which
        templates exist (its 404 passes through). Templates default disabled daemon-side: an
        absent `enabled` forwards nothing, so that default stands."""
        if not isinstance(d, dict):
            raise NeedsError(400, "bad_args", "a JSON object body is required")
        unknown = sorted(set(d) - ROUTINE_FROM_TEMPLATE_FIELDS)
        if unknown:
            raise NeedsError(400, "bad_args", "unknown field(s): " + ", ".join(unknown)[:120])
        template = d.get("template")
        if not isinstance(template, str) or not CHAT_ID_RE.match(template) or ".." in template:
            raise NeedsError(400, "bad_args", "template (a template id) is required")
        content = {"template": template}
        if "name" in d:
            name = d["name"]
            if not isinstance(name, str) or not name.strip() or len(name) > MAX_ROUTINE_NAME or _control(name):
                raise NeedsError(400, "bad_args", f"name must be 1-{MAX_ROUTINE_NAME} characters")
            content["name"] = name.strip()
        if "enabled" in d:
            if not isinstance(d["enabled"], bool):
                raise NeedsError(400, "bad_args", "enabled (a boolean) is required")
            content["enabled"] = d["enabled"]

        def forward():
            # Daemon shape: {template_id, routine:{name?,enabled?}} overrides.
            overrides = {k: content[k] for k in ("name", "enabled") if k in content}
            status, out = self._call("POST", "/api/routines/from-template",
                                     {"template_id": template, "routine": overrides},
                                     CREATE_TIMEOUT, pass_404=True)
            r = self._routine_answer(out)
            self.log("claude", f"Routine '{r['name']}' created from template {template} from the phone")
            return status, r

        return self._routine_mutation(token_hash, d, "from-template", content, forward)
