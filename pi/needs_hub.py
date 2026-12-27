"""Needs relay: the phone's Needs tab talks to mc-desk (the PC's chat daemon) through mc-pi.

mc-pi holds the mc-desk MAIN token (Filip's decision 2026-12-15) in mc-pi.env only (MCDESK_URL, MCDESK_TOKEN). It is
used for one thing, POST {MCDESK_URL}/api/tools/<tool> with "X-MC-Envelope: 1" (hub_needs, hub_approve, hub_answer,
hub_approve_rules_list / _remove) and GET /api/events (SSE). It is never logged, echoed, returned, stored anywhere else
or sent to the phone: every error text passes through _redact().

What the app gets (all behind the app bearer token):
  GET  /api/needs                          items (each with decidable / expires_at / expired) + badge_total
                                         (the badge count; falls back to total on an old daemon) + seq +
                                         mc_online + age_s (last good list is kept on disk)
  POST /api/needs/approvals/{id}/answer    {decision allow|deny, always?, text?, expected_version, mutation_id, ts, sig}
  POST /api/needs/questions/{id}/answer    {answers, other, skip, expected_version, mutation_id, ts, sig}
  GET  /api/needs/rules                    mc-desk rules + desktop rules ("source": "mc-desk" | "desktop")
  POST /api/needs/rules/{rid}/remove       {mutation_id, ts, sig}
  POST /api/needs/dismiss                  {id, key} (a row with dismissible / dismiss_key; no signature)
Signed message (tiers.needs_tier is "0" for every answer since Filip 2026-12-17: no fingerprint, ts/sig optional; a signature, if sent, must still be valid):
  needs|<id>|<action>|<always 0/1>|<expected_version>|<mutation_id>|<ts>|<sha256 hex of the canonical JSON of the content>
  content: {"text": ..} approve/deny, {"answers": .., "other": .., "skip": bool} question, {} remove; canonical JSON =
  sorted keys, separators (",", ":"), UTF-8, no ASCII escaping (content_hash). Recomputed from the received body.
  action: allow | deny | answer | skip | remove.  The item is always re-read from a fresh hub_needs: the tool, folder and
  version the app sends are never trusted.
A result per mutation_id is kept 10 minutes and checked BEFORE the signature (a retry with a used signature replays).

Desktop rules ("Always" for Claude Desktop app gates): tool + folder, until revoked, kept on the Pi (desktop-rules.json).
"""
import hashlib
import http.client
import json
import ntpath
import posixpath
import re
import secrets
import socket
import threading
import time
import urllib.error
import urllib.request

import tiers

CALL_TIMEOUT = 8            # every relay call; no automatic retry
SSE_READ_TIMEOUT = 60       # mc-desk pings every 25 s; silence this long = dead connection
MUTATION_TTL = 600          # 10 minutes
CIRCUIT_S = 10              # after a failed read, GET /api/needs serves the cache this long without calling mc-desk
CACHE_FILE = "needs-cache.json"
RULES_FILE = "desktop-rules.json"
ID_RE = re.compile(r"^[A-Za-z0-9_.-]{1,80}$")
MUT_RE = re.compile(r"^[A-Za-z0-9_-]{8,128}$")
DESKTOP_PREFIX = "d-"
KIND_APPROVAL, KIND_QUESTION = "approval", "question"
RULE_KINDS = ("permission", "appcard")   # what a desktop rule covers: a session tool gate or a Desktop app card, never both


class NeedsError(Exception):
    """An error for the app: HTTP status + {"error": code, "detail": text, ...extra fields}."""

    def __init__(self, status: int, code: str, detail: str = "", **fields):
        super().__init__(f"{status} {code} {detail}")
        self.status, self.code, self.detail, self.fields = status, code, detail, fields

    def body(self) -> dict:
        return dict(self.fields, error=self.code, detail=self.detail)


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    """A redirect would carry the Authorization header to another host: treat it as an error instead."""

    def redirect_request(self, *a, **k):
        return None


def content_hash(content: dict) -> str:
    """sha256 hex of the canonical JSON (sorted keys, (",", ":") separators, UTF-8, no ASCII escaping)."""
    return hashlib.sha256(json.dumps(content, sort_keys=True, separators=(",", ":"), ensure_ascii=False).encode("utf-8")).hexdigest()


def first_question(qs) -> str:
    """The text of the first question. The list is what a model wrote: one odd shape must not cost the whole snapshot."""
    q = qs[0] if isinstance(qs, list) and qs else None
    return str((q.get("question") if isinstance(q, dict) else q) or "")


# ---------------------------------------------------------------- folders + desktop rules

def norm_folder(folder: str):
    """(display, match key) of an absolute folder, or ("", "") for empty / relative. Windows paths (drive letter,
    UNC, backslashes) are compared case-insensitively, POSIX paths exactly. No prefix matching anywhere."""
    f = str(folder or "").strip()
    if not f:
        return "", ""
    if re.match(r"^(?:[A-Za-z]:|\\\\|//)", f) or "\\" in f:
        n = ntpath.normpath(f.replace("/", "\\"))
        if not re.match(r"^(?:[A-Za-z]:\\|\\\\)", n if n.endswith("\\") else n + "\\"):
            return "", ""
        return n, n.lower()
    if not f.startswith("/"):
        return "", ""
    n = posixpath.normpath(f)
    return n, n


class DesktopRules:
    """Always-allow rules for Claude Desktop app gates (permission requests + app cards): tool + folder."""

    def __init__(self, load_json, save_json):
        self.save = save_json
        self.lock = threading.Lock()
        raw = load_json(RULES_FILE, [])
        self.rules = [r for r in raw if isinstance(r, dict) and r.get("id") and r.get("tool") and r.get("key")
                      and r.get("kind") in RULE_KINDS] \
            if isinstance(raw, list) else []

    def _public(self, r: dict) -> dict:
        return {"id": r["id"], "source": "desktop", "kind": r["kind"], "tool": r["tool"], "folder": r["folder"],
                "created_at": r.get("created_at"), "created_by": r.get("created_by", "phone"),
                "last_used_at": r.get("last_used_at"), "use_count": r.get("use_count", 0)}

    def list(self) -> list:
        with self.lock:
            return [self._public(r) for r in self.rules]

    def match(self, tool: str, folder: str, kind: str = "permission"):
        _, key = norm_folder(folder)
        if not key or not tool or tiers.always_refused(tool) or kind not in RULE_KINDS:
            return None
        with self.lock:
            for r in self.rules:
                if r["tool"] == tool and r["key"] == key and r["kind"] == kind:
                    return self._public(r)
        return None

    def add(self, tool: str, folder: str, by: str = "phone", kind: str = "permission") -> dict:
        if kind not in RULE_KINDS:
            raise ValueError("bad rule kind")
        if not tool or tiers.always_refused(tool):
            raise ValueError(f"always-allow is not available for {tool or 'this request'}: it needs an answer every time")
        disp, key = norm_folder(folder)
        if not key:
            raise ValueError("always-allow needs the request's project folder, which is unknown")
        with self.lock:
            for r in self.rules:
                if r["tool"] == tool and r["key"] == key and r["kind"] == kind:
                    return self._public(r)
            r = {"id": DESKTOP_PREFIX + secrets.token_hex(4), "tool": str(tool)[:80], "folder": disp, "key": key, "kind": kind,
                 "created_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), "created_by": by,
                 "last_used_at": None, "use_count": 0}
            self.rules.append(r)
            self.save(RULES_FILE, self.rules)
            return self._public(r)

    def remove(self, rid: str) -> bool:
        with self.lock:
            keep = [r for r in self.rules if r["id"] != rid]
            if len(keep) == len(self.rules):
                return False
            self.rules = keep
            self.save(RULES_FILE, self.rules)
            return True

    def touch(self, rid: str) -> None:
        with self.lock:
            for r in self.rules:
                if r["id"] == rid:
                    r["use_count"] = int(r.get("use_count") or 0) + 1
                    r["last_used_at"] = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())
            self.save(RULES_FILE, self.rules)


# ---------------------------------------------------------------- the relay

class NeedsHub:
    def __init__(self, cfg: dict, load_json, save_json, deliver, claude, desktop_rules, on_seq=None, log=None):
        self.url = str(cfg.get("MCDESK_URL") or "").strip().rstrip("/")
        self._token = str(cfg.get("MCDESK_TOKEN") or "").strip()
        self.load, self.save = load_json, save_json
        self.deliver, self.claude, self.desktop = deliver, claude, desktop_rules
        self.on_seq = on_seq or (lambda n: None)
        self.log = log or (lambda kind, text: None)
        self.opener = urllib.request.build_opener(_NoRedirect)
        self.lock = threading.Lock()
        self.fetch_lock = threading.Lock()
        self.mlock = threading.Lock()
        self.muts = {}                       # (token hash, mutation_id) -> {"hash", "done", "result", "at"}
        self.stop_ev = threading.Event()
        self._thread = None
        c = load_json(CACHE_FILE, {})
        c = c if isinstance(c, dict) else {}
        self.had_cache = bool(c)
        self.items = c.get("items") if isinstance(c.get("items"), list) else []
        self.meta = {k: c.get(k) for k in ("seq", "epoch", "counts", "total", "badge_total", "truncated", "sources")}
        self.rules_cache = c.get("rules") if isinstance(c.get("rules"), list) else []
        self.at = c.get("at")                # when the list was last fetched from mc-desk (epoch seconds)
        self.rules_at = c.get("rules_at")
        self.pi_seq = int(c.get("pi_seq") or 0)
        self.seen = set(c.get("seen") or [])  # pending approval ids already notified
        self.pending = {self._aid(i) for i in self.items if self._decidable(i)}
        self.online = None                   # None = not tried yet, True/False = the last call
        self.last_error = ""
        self.down_until = 0.0
        self.mc_epoch = c.get("epoch_sse")
        self.last_id = None
        self._sse_open = False               # the current / last push connection got at least one line
        self._saved_sig, self._saved_at = None, 0.0
        self._sig = self._signature(self.items)
        self.on_seq(self.pi_seq)

    # ------------------------------------------------------------ config + transport

    @property
    def configured(self) -> bool:
        return bool(self.url.startswith(("http://", "https://")) and self._token)

    def _redact(self, s) -> str:
        s = str(s)
        return s.replace(self._token, "***") if self._token else s

    def _headers(self, extra=None) -> dict:
        h = {"Authorization": "Bearer " + self._token, "X-MC-Envelope": "1"}
        h.update(extra or {})
        return h

    def _call(self, tool: str, args: dict, timeout: float = CALL_TIMEOUT) -> dict:
        """One mc-desk tool call. Raises NeedsError with the status the APP should see (never mc-desk's 401/403)."""
        if not self.configured:
            raise NeedsError(404, "not_configured", "needs relay is not configured")
        req = urllib.request.Request(f"{self.url}/api/tools/{tool}", data=json.dumps(args).encode(), method="POST",
                                     headers=self._headers({"Content-Type": "application/json"}))
        try:
            with self.opener.open(req, timeout=timeout) as r:
                raw = r.read(4_000_000)
            out = json.loads(raw or b"{}")
        except urllib.error.HTTPError as e:
            try:
                body = json.loads(e.read(100_000) or b"{}")
            except (ValueError, OSError):
                body = {}
            raise self._map_http(e.code, body if isinstance(body, dict) else {}) from None
        except (urllib.error.URLError, OSError, socket.timeout, http.client.HTTPException) as e:
            raise NeedsError(503, "mc_offline", self._redact(getattr(e, "reason", e))[:200]) from None
        except ValueError:
            raise NeedsError(502, "relay_bad_response", "mc-desk answered with something that is not JSON") from None
        return out if isinstance(out, dict) else {"result": out}

    def _map_http(self, code: int, body: dict) -> NeedsError:
        err, detail = str(body.get("error") or ""), self._redact(body.get("detail") or "")[:300]
        if code in (401, 403):
            return NeedsError(502, "relay_auth", "mc-desk refused mc-pi's relay credentials")   # never 401 to the app
        if code == 409:
            extra = {("desk_status" if k == "status" else k): body[k] for k in ("status", "version", "already_decided") if k in body}
            return NeedsError(409, err or "already_decided", detail, **extra)
        if code == 404 and err == "rule_not_found":
            return NeedsError(404, "rule_not_found", detail)
        if code == 400:
            if err == "tool_error" and "no pending approval" in detail:
                return NeedsError(409, "already_decided", "this request is no longer open", gone=True)
            return NeedsError(400, err or "bad_request", detail)
        return NeedsError(502, "relay_error", f"mc-desk answered {code}")

    # ------------------------------------------------------------ the list

    @staticmethod
    def _aid(item: dict) -> str:
        return str(item.get("approval_id") or "")

    @staticmethod
    def _decidable(item: dict) -> bool:
        # Round 6m: the daemon says per item whether it can still be decided (decidable / expired);
        # an old daemon sends neither and the legacy shape decides. Expired is never decidable.
        if item.get("expired") is True or item.get("decidable") is False:
            return False
        return item.get("kind") in (KIND_APPROVAL, KIND_QUESTION) and not item.get("informational") \
            and bool(item.get("approval_id"))

    @staticmethod
    def _signature(items) -> str:
        return hashlib.sha1(json.dumps(sorted((str(i.get("id")), str(i.get("version")), str(i.get("kind")),
                                               str(i.get("state"))) for i in items if isinstance(i, dict))).encode()).hexdigest()

    def refetch(self) -> bool:
        """hub_needs now. Updates the cache, the Pi's needs_seq and the phone events. False when mc-desk can't be reached."""
        with self.fetch_lock:
            try:
                out = self._call("hub_needs", {})
            except NeedsError as e:
                self._mark(False, e.code)
                return False
            items = [i for i in out.get("items") or [] if isinstance(i, dict)]
            self._apply(items, out)
            return True

    def _mark(self, online: bool, error: str = "") -> None:
        bump = False
        with self.lock:
            bump = self.online is not None and self.online != online
            self.online = online
            self.last_error = "" if online else error
            self.down_until = 0.0 if online else time.monotonic() + CIRCUIT_S
        if bump:
            self._bump()

    def _bump(self) -> None:
        with self.lock:
            self.pi_seq += 1
            n = self.pi_seq
        self.on_seq(n)

    def _apply(self, items: list, out: dict) -> None:
        events, changed = [], False
        with self.lock:
            sig = self._signature(items)
            changed = sig != self._sig or self.online is False     # back online is a change too
            self._sig = sig
            cur = {self._aid(i): i for i in items if self._decidable(i)}
            if self.had_cache or self.at is not None:
                for aid in sorted(set(cur) - self.seen):
                    events.append(self._approval_event(cur[aid]))
                for aid in sorted(self.pending - set(cur)):
                    events.append({"at": time.time(), "kind": "cancel", "group": f"needs:{aid}"})
            self.seen = set(cur)             # bounded: only what is pending now
            self.pending = set(cur)
            self.had_cache = True
            self.items = items
            self.meta = {k: out.get(k) for k in ("counts", "total", "badge_total", "truncated", "sources")}
            self.meta["seq"] = out.get("seq")
            self.meta["epoch"] = self.mc_epoch
            self.at = time.time()
            self.online = True
            self.last_error = ""
            self.down_until = 0.0
        if changed:
            self._bump()
        self._persist(force=changed)
        for ev in events:
            self.deliver(ev)

    def _approval_event(self, item: dict) -> dict:
        aid = self._aid(item)
        who = str(item.get("chat_title") or "Claude")[:60]
        if item.get("kind") == KIND_QUESTION:
            title, body = f"{who} asks", (first_question(item.get("questions")) or "a question")[:200]
        else:
            title = "Claude needs your approval"
            body = f"{who}: {item.get('tool', '')}"[:200]
        return {"at": time.time(), "kind": "approval", "cat": "claude", "title": title, "body": body,
                "group": f"needs:{aid}", "quiet": False, "actions": [], "tab": 1, "needs": True, "needs_id": aid}

    def _persist(self, force: bool = False) -> None:
        now = time.time()
        if not force and now - self._saved_at < 120:
            return
        with self.lock:
            snap = {"items": self.items, "at": self.at, "pi_seq": self.pi_seq, "seen": sorted(self.seen),
                    "rules": self.rules_cache, "rules_at": self.rules_at, "epoch_sse": self.mc_epoch,
                    **{k: v for k, v in self.meta.items()}}
        self.save(CACHE_FILE, snap)
        self._saved_at = now

    def view(self) -> dict:
        """GET /api/needs: fresh when mc-desk answers, else the last good list (mc_online false, age_s says how old)."""
        if time.monotonic() >= self.down_until:
            self.refetch()
        with self.lock:
            items, meta, at = list(self.items), dict(self.meta), self.at
            online, err = bool(self.online), self.last_error
            seq = self.pi_seq
        total = meta.get("total") or len(items)
        badge_total = meta.get("badge_total")
        if not isinstance(badge_total, int) or isinstance(badge_total, bool) or badge_total < 0:
            badge_total = total        # an old daemon sends no badge_total: the badge falls back to total
        out = {"items": [self._enrich(i) for i in items], "seq": meta.get("seq"), "epoch": meta.get("epoch"),
               "needs_seq": seq, "mc_online": online, "age_s": None if at is None else max(0, int(time.time() - at)),
               "cached": not online, "counts": meta.get("counts") or {}, "total": total,
               "badge_total": badge_total,
               "truncated": bool(meta.get("truncated")), "sources": meta.get("sources") or {}}
        if not online:
            out["error"] = err or "mc_offline"
        return out

    def _enrich(self, item: dict) -> dict:
        it = dict(item)
        # Round 6m fields pass through, normalised so an old daemon's rows carry them too:
        # decidable (can the phone still answer it), expires_at (daemon stamp or None), expired.
        it["decidable"] = self._decidable(item)
        it["expires_at"] = item.get("expires_at") if isinstance(item.get("expires_at"), (str, int, float)) \
            and not isinstance(item.get("expires_at"), bool) else None
        it["expired"] = item.get("expired") is True
        if it["decidable"]:
            if item.get("kind") == KIND_QUESTION:
                it["tiers"] = {"answer": "0", "other": "0", "skip": "0"}
            else:
                can = (not tiers.always_refused(item.get("tool"))) and bool(str(item.get("folder") or "").strip())
                it["tiers"] = {"allow": tiers.needs_tier(item, "allow"), "deny": "0", "deny_text": "0",
                               "always": "0" if can else None}
        return it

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

    @staticmethod
    def _mutation_id(d: dict) -> str:
        mid = str(d.get("mutation_id") or "")
        if not MUT_RE.match(mid):
            raise NeedsError(400, "bad_args", "mutation_id (8-128 letters, digits, - _) is required")
        return mid

    @staticmethod
    def _rid(rid: str) -> str:
        rid = str(rid or "")
        if rid.startswith("approval:"):
            rid = rid[len("approval:"):]
        if not ID_RE.match(rid):
            raise NeedsError(400, "bad_args", "bad id")
        return rid

    def _verify(self, token_hash: str, msg: str, d: dict, tier: str, content: dict) -> str:
        """Checks the phone's signature for [tier]; returns the signature (to release if the relay fails)."""
        try:
            ts = int(d.get("ts") or 0)
        except (TypeError, ValueError):
            raise NeedsError(400, "bad_args", "bad ts") from None
        sig = str(d.get("sig") or "")
        try:
            self.claude.verify(token_hash, f"{msg}|{ts}|{content_hash(content)}", sig, ts, tier=tier)
        except PermissionError as e:
            raise NeedsError(403, "fingerprint", str(e), tier=tier) from None
        return sig

    def _msg(self, rid, action, always, ev, mid) -> str:
        return f"needs|{rid}|{action}|{int(bool(always))}|{ev}|{mid}"

    def _relay_mutation(self, sig: str, tool: str, args: dict) -> dict:
        try:
            return self._call(tool, args)
        except NeedsError as e:
            if sig and e.status not in (400, 409):
                self.claude.release_sig(sig)   # nothing was decided: the stored signature may be tried again
            raise

    def _fresh_item(self, aid: str) -> dict:
        with self.fetch_lock:                # as refetch: an older list must not be applied after a newer one
            out = self._call("hub_needs", {})
            items = [i for i in out.get("items") or [] if isinstance(i, dict)]
            self._apply(items, out)
        for i in items:
            if self._aid(i) == aid and i.get("kind") in (KIND_APPROVAL, KIND_QUESTION):
                return i
        raise NeedsError(409, "already_decided", "this request is no longer open", gone=True)

    # ------------------------------------------------------------ answers

    def decide(self, token_hash: str, kind: str, aid: str, d: dict) -> dict:
        """POST /api/needs/{approvals|questions}/{id}/answer."""
        d = d if isinstance(d, dict) else {}
        aid = self._rid(aid)
        mid = self._mutation_id(d)
        same = {k: d.get(k) for k in ("decision", "always", "text", "answers", "other", "skip", "expected_version")}
        same.update(kind=kind, id=aid)
        phash = hashlib.sha256(json.dumps(same, sort_keys=True).encode()).hexdigest()
        return self._once(token_hash, mid, phash, lambda: self._decide(token_hash, kind, aid, d, mid))

    def _decide(self, token_hash: str, kind: str, aid: str, d: dict, mid: str) -> dict:
        ev = d.get("expected_version")
        if not isinstance(ev, int) or isinstance(ev, bool) or ev < 1:
            raise NeedsError(400, "bad_args", "expected_version (a positive integer) is required")
        if kind == KIND_APPROVAL:
            decision = str(d.get("decision") or "")
            if decision not in ("allow", "deny"):
                raise NeedsError(400, "bad_args", 'decision must be "allow" or "deny"')
            always, text = d.get("always") is True, str(d.get("text") or "")[:1000]
            if d.get("always") not in (None, True, False):
                raise NeedsError(400, "bad_args", "always must be a boolean")
            if always and decision != "allow":
                raise NeedsError(400, "bad_args", 'always needs decision "allow"')
        else:
            decision = "skip" if d.get("skip") is True else "answer"
            always, text = False, ""
        item = self._fresh_item(aid)
        if item.get("informational"):
            raise NeedsError(400, "informational", "this request is answered on the PC / phone gate, not here")
        if item.get("kind") != kind:
            raise NeedsError(400, "wrong_kind", "this is a " + str(item.get("kind")) + ": use its own answer route")
        if not self._decidable(item):        # expired / no longer decidable (round 6m): never relay the answer
            raise NeedsError(409, "already_decided", "this request has expired" if item.get("expired") else
                             "this request can no longer be answered", gone=True, expired=item.get("expired") is True)
        if always:
            if tiers.always_refused(item.get("tool")):
                raise NeedsError(400, "always_not_allowed",
                                 f"always-allow is not available for {item.get('tool')}: it needs an answer every time")
            if not str(item.get("folder") or "").strip():
                raise NeedsError(400, "always_needs_folder", "always-allow needs the project folder, which is unknown")
        args = {"id": item["approval_id"], "expected_version": ev, "mutation_id": mid}
        if kind == KIND_APPROVAL:
            tier = tiers.needs_tier(item, decision, always, text)
            args["decision"] = decision
            if always:
                args["always"] = True
            if text:
                args["reason"] = text
            tool = "hub_approve"
        else:
            answers, other = d.get("answers") or {}, d.get("other") or {}
            if not isinstance(answers, dict) or not isinstance(other, dict) or \
                    not all(isinstance(v, str) for v in other.values()) or \
                    not all(isinstance(v, str) or (isinstance(v, list) and all(isinstance(x, str) for x in v))
                            for v in answers.values()):
                raise NeedsError(400, "bad_args", "answers / other have the wrong shape")
            if decision == "skip":
                args["skip"] = True
            else:
                if not answers and not other:
                    raise NeedsError(400, "bad_answer", "no answers")
                args["answers"], args["other"] = answers, other
            tier = tiers.needs_tier(item, decision, False, "", answers if decision == "answer" else None,
                                    other if decision == "answer" else None)
            tool = "hub_answer"
        if kind == KIND_APPROVAL:
            content = {"text": str(d.get("text") or "")}
        else:
            content = {"answers": d.get("answers") or {}, "other": d.get("other") or {}, "skip": d.get("skip") is True}
        sig = self._verify(token_hash, self._msg(aid, decision, always, ev, mid), d, tier, content)
        out = self._relay_mutation(sig, tool, args)
        result = {"ok": True, "id": aid, "action": decision, "version": out.get("version"), "tier": tier}
        if always:
            result["always"] = True
            for k in ("rule_id", "rule_created", "rule_error", "tool", "folder"):
                if k in out:
                    result[k] = out[k]
        self.log("approval", f"Needs {decision}{' (always)' if always else ''} from the phone: {str(item.get('tool') or kind)[:40]}")
        self._after_change()
        return result

    def dismiss(self, d: dict) -> dict:
        """POST /api/needs/dismiss: hide one failed-job / notes card. mc-desk stores it and refuses every other kind.
        Safe to repeat. The list is re-read before answering, so the app's next read no longer has the card."""
        d = d if isinstance(d, dict) else {}
        nid, key = str(d.get("id") or ""), str(d.get("key") or "")
        if not (0 < len(nid) <= 200) or not (0 < len(key) <= 80):
            raise NeedsError(400, "bad_args", "id and key are required")
        self._call("hub_needs_dismiss", {"id": nid, "key": key})
        self.refetch()
        self.log("approval", "Card dismissed from the phone")
        return {"ok": True, "id": nid}

    def _after_change(self) -> None:
        threading.Thread(target=self.refetch, daemon=True).start()

    # ------------------------------------------------------------ rules

    def rules(self) -> dict:
        mc_rules, online = self.rules_cache, True
        if time.monotonic() >= self.down_until or not self.rules_cache:
            try:
                out = self._call("hub_approve_rules_list", {})
                mc_rules = [dict(r, source="mc-desk") for r in out.get("rules") or [] if isinstance(r, dict)]
                with self.lock:
                    self.rules_cache, self.rules_at = mc_rules, time.time()
                self._mark(True)
                self._persist(force=True)
            except NeedsError as e:
                online = False
                self._mark(False, e.code)
        else:
            online = False
        rules = list(mc_rules) + self.desktop.list()
        return {"rules": rules, "mc_online": online, "cached": not online,
                "age_s": None if self.rules_at is None else max(0, int(time.time() - self.rules_at))}

    def remove_rule(self, token_hash: str, rid: str, d: dict) -> dict:
        d = d if isinstance(d, dict) else {}
        rid = self._rid(rid)
        mid = self._mutation_id(d)
        phash = hashlib.sha256(json.dumps({"id": rid, "kind": "rule"}, sort_keys=True).encode()).hexdigest()

        def work():
            sig = self._verify(token_hash, self._msg(rid, "remove", False, 0, mid), d, tiers.needs_tier({}, "remove"), {})
            if rid.startswith(DESKTOP_PREFIX):
                gone = not self.desktop.remove(rid)
                self.log("approval", "Desktop always-allow rule removed from the phone")
                return {"ok": True, "removed": True, "id": rid, "source": "desktop", "already_gone": gone}
            try:
                self._relay_mutation(sig, "hub_approve_rules_remove", {"id": rid, "mutation_id": mid})
                gone = False
            except NeedsError as e:
                if e.code != "rule_not_found":
                    raise
                gone = True
            self.log("approval", "Always-allow rule removed from the phone")
            with self.lock:
                self.rules_cache = [r for r in self.rules_cache if r.get("id") != rid]
            return {"ok": True, "removed": True, "id": rid, "source": "mc-desk", "already_gone": gone}

        return self._once(token_hash, mid, phash, work)

    # ------------------------------------------------------------ SSE (push)

    def start(self) -> None:
        if self.configured and self._thread is None:
            self._thread = threading.Thread(target=self._run, daemon=True, name="needs-sse")
            self._thread.start()

    def stop(self) -> None:
        self.stop_ev.set()

    def _run(self) -> None:
        delay = 1.0
        while not self.stop_ev.is_set():
            try:
                self.sse_once()
                delay = 1.0
            except NeedsError as e:
                self._mark(False, e.code)
                delay = 1.0 if self._sse_open else min(delay * 2, 30.0)   # a connection that worked and broke: try soon
            except Exception as e:   # noqa: BLE001 - keep the loop alive
                self._mark(False, "mc_offline")
                print(f"needs sse: {self._redact(e)[:160]}", flush=True)
                delay = 1.0 if self._sse_open else min(delay * 2, 30.0)
            self.stop_ev.wait(delay)

    def sse_once(self) -> None:
        """One connection: handles frames until it closes. Raises when it can't connect or the stream dies."""
        self._sse_open = False
        hdrs = self._headers({"Accept": "text/event-stream"})
        hdrs.pop("X-MC-Envelope", None)
        if self.last_id is not None:
            hdrs["Last-Event-ID"] = str(self.last_id)
        req = urllib.request.Request(self.url + "/api/events", headers=hdrs)
        try:
            resp = self.opener.open(req, timeout=SSE_READ_TIMEOUT)
        except urllib.error.HTTPError as e:
            raise self._map_http(e.code, {}) from None
        except (urllib.error.URLError, OSError, socket.timeout, http.client.HTTPException) as e:
            raise NeedsError(503, "mc_offline", self._redact(getattr(e, "reason", e))[:200]) from None
        with resp:
            event, data, fid = "message", [], None
            try:
                for raw in resp:
                    self._sse_open = True
                    line = raw.decode("utf-8", "replace").rstrip("\r\n")
                    if line == "":
                        if data:
                            self._frame(event, "\n".join(data), fid)
                        event, data = "message", []
                        if self.stop_ev.is_set():
                            return
                    elif line.startswith(":"):
                        continue
                    elif line.startswith("event:"):
                        event = line[6:].strip()
                    elif line.startswith("data:"):
                        data.append(line[5:].lstrip())
                    elif line.startswith("id:"):
                        fid = line[3:].strip()
            except (OSError, socket.timeout, http.client.HTTPException) as e:
                raise NeedsError(503, "mc_offline", self._redact(e)[:200]) from None

    def _frame(self, event: str, data: str, fid) -> None:
        try:
            body = json.loads(data)
        except ValueError:
            body = {}
        body = body if isinstance(body, dict) else {}
        if fid is not None and fid.isdigit():
            self.last_id = int(fid)
        if event == "ready":
            epoch, mseq = body.get("epoch"), body.get("needs_seq")
            with self.lock:
                stale = self.at is None or epoch != self.mc_epoch or mseq != self.meta.get("seq")
                self.mc_epoch = epoch
            self._mark(True)
            if stale:
                self.refetch()
        elif event == "resync_required":
            with self.lock:
                self.mc_epoch = body.get("epoch", self.mc_epoch)
            self.refetch()
        elif event == "needs_changed":
            self.refetch()
