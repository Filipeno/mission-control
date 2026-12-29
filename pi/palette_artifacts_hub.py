"""Palette + artifacts relay: command palette search/run and per-chat artifacts through mc-pi.

Same trust shape as desk_hub.py: mc-pi holds mc-desk's MAIN token, the app never sees it, and only
validated fields are forwarded. Contract for the daemon side: docs/palette-artifacts.md.

  GET  /api/palette?q=&limit=            -> daemon GET  /api/palette?q=&limit=   (read; app bearer)
  POST /api/palette/run                  -> daemon POST /api/palette/run         (tier 0, signed envelope)
  GET  /api/artifacts?chat_id=           -> daemon GET  /api/artifacts?chat_id=  (read; app bearer)
  GET  /api/artifacts/{id}?version=      -> daemon GET  /api/artifacts/{id}      (read; metadata only)
  GET  /api/artifacts/{id}/download?version=
                                         -> daemon GET  .../download           (read; bytes, capped)

Palette items are sanitised to {id, kind, title, subtitle, score?, tier, action:{type, target_id,
params}} with kind/action/param whitelists; a daemon row outside them is dropped, never passed
through for the app to guess at. Kinds: chat, engine, command, needs, plan, graphify, artifact.

Running an action is tier 0 for the everyday set only (tiers.palette_action_tier): toggle_auto,
load_model, run_command (a slash command in a chat, args included), queue_message. Navigation
actions (open_chat, new_chat, open_needs, open_plan, open_artifacts) are the app's own job and are
refused here as not_runnable. Tier-H actions - key/device registration and gate-config, by action
name or by slash-command name - are refused Pi-side with 403 tier_h_refused before any relay, even
if a daemon (or a crafted app body) offers them: the palette can never become a fingerprint bypass.
Unknown actions fail closed (400). AUTO on (toggle_auto, run_command /auto on, a queued
"/auto on") answers every pending approval for the chat: the daemon refuses it with 409
auto_pending_confirm (count in the detail) unless params.confirm_pending is true, which the
app sends only after showing that count and getting an explicit confirm; the 409 passes
through this relay untouched. Toggle rows carry params.pending_count when > 0 (or -1 when
the daemon could not count). Body {action, target_id, params, mutation_id, ts, sig}, signed
over "palette-run|<mutation_id>|<ts>|<content_hash({action, target_id, params})>"; sig may be ""
(tier 0), a sent signature must be valid, and the 10-minute mutation replay cache matches desk_hub.

Artifacts are versioned daemon objects (md/html/code/image/diff/table/pdf/text/other), read
per-chat only: list, get and download all require the owning chat_id and a row belonging to
another chat is dropped/refused, never relayed. List/get are
metadata only; the bytes ride the download route. The Pi checks the metadata first (size over the
25 MiB spec cap is a 413 before a byte moves), then relays at most cap+1 bytes and refuses anything
over the cap, with a whitelisted content type and a sanitised filename. The app previews HTML in a
sandboxed WebView (no same-origin, no network by default); nothing here mints a public link.
"""
import http.client
import json
import re
import socket
import threading
import time
import urllib.error
import urllib.parse
import urllib.request

import tiers
from desk_hub import CHAT_ID_RE, DeskHub, _ID_RE, _STAMP_RE, _control
from needs_hub import MUT_RE, NeedsError, content_hash

READ_TIMEOUT = 8
RUN_TIMEOUT = 15
MUTATION_TTL = 600
MAX_QUERY = 200
MAX_ITEMS = 50
MAX_ARTIFACTS = 100
MAX_VERSIONS = 50
MAX_DOWNLOAD = 25 * 1024 * 1024      # spec cap per artifact (FEATURE-SPECS #4)
MAX_ARGS = 2000
MAX_TEXT = 64 * 1024                 # queue_message text, as the daemon counts message bytes

KINDS = ("chat", "engine", "command", "needs", "plan", "graphify", "artifact", "action")
NAV_ACTIONS = ("open_chat", "new_chat", "open_needs", "open_plan", "open_artifacts", "open_graphify",
               "open_capture", "open_extras", "open_timeline", "open_digest", "open_verify",
               "open_brainstorm", "open_devicelab", "open_advisor", "open_extensions",
               "open_agentbrowser", "open_habits", "open_ideas", "open_stage18", "open_final23")
RUN_ACTIONS = ("toggle_auto", "load_model", "run_command", "queue_message")
H_ACTIONS = ("register_key", "key_registration", "gate_config", "set_gate_config",
             "auto_approve_config", "gate-config", "register-key")
ACTION_TYPES = NAV_ACTIONS + RUN_ACTIONS + H_ACTIONS
PARAM_KEYS = ("chat_id", "engine", "model", "command", "args", "text", "auto",
              "needs_id", "artifact_id", "path", "args_required", "args_hint",
              "pending_count", "confirm_pending", "project", "kind")
ARTIFACT_KINDS = ("md", "html", "code", "image", "diff", "table", "pdf", "text", "other")
_MIME_RE = re.compile(r"^[a-z0-9][a-z0-9!#$&^_.+-]*/[a-z0-9][a-z0-9!#$&^_.+-]*$")
_SHA_RE = re.compile(r"^[0-9a-f]{64}$")
_FILENAME_BAD = re.compile(r"[^A-Za-z0-9._ -]+")


_ITEM_ID_RE = re.compile(r"^[A-Za-z0-9_.:-]{1,128}$")   # palette rows are namespaced: "chat:c-1"


def _id_ok(v) -> bool:
    return isinstance(v, str) and bool(CHAT_ID_RE.match(v)) and ".." not in v


class PaletteArtifactsHub(DeskHub):
    """DeskHub transport/sanitising, plus the palette and artifacts routes."""

    def __init__(self, cfg: dict, claude, log=None, opener=None):
        super().__init__(cfg, claude, log=log, opener=opener)
        self._run_lock = threading.Lock()
        self._run_muts = {}

    # ------------------------------------------------------------ palette search

    def _clean_params(self, raw) -> dict:
        """Whitelisted scalar params only: known keys, bounded strings, a real bool for auto."""
        if not isinstance(raw, dict):
            return {}
        params = {}
        for k in PARAM_KEYS:
            if k not in raw:
                continue
            v = raw[k]
            if k in ("auto", "confirm_pending"):
                if isinstance(v, bool):
                    params[k] = v
            elif k == "pending_count":
                if isinstance(v, int) and not isinstance(v, bool) and -1 <= v <= 100000:
                    params[k] = v
            elif isinstance(v, str):
                cap = MAX_TEXT if k == "text" else MAX_ARGS if k == "args" else 1024
                cleaned = self._clean_text(v, cap) if k in ("text", "args") else self._clean(v, cap)
                if cleaned:
                    params[k] = cleaned
        return params

    def _clean_item(self, raw):
        if not isinstance(raw, dict):
            return None
        item_id, kind = self._clean(raw.get("id"), 128), raw.get("kind")
        title = self._clean(raw.get("title"), 200)
        action = raw.get("action") if isinstance(raw.get("action"), dict) else {}
        atype = action.get("type")
        if not _ITEM_ID_RE.match(item_id) or ".." in item_id or kind not in KINDS or not title or atype not in ACTION_TYPES:
            return None
        target = self._clean(action.get("target_id"), 128)
        if target and not _id_ok(target):
            return None
        item = {"id": item_id, "kind": kind, "title": title,
                "subtitle": self._clean(raw.get("subtitle"), 300),
                # A daemon "H" is shown locked in the app; anything else reads as everyday.
                # The Pi's own run refusal never trusts this field either way.
                "tier": "H" if raw.get("tier") == "H" or atype in H_ACTIONS else "0",
                "action": {"type": atype, "target_id": target,
                           "params": self._clean_params(action.get("params"))}}
        score = raw.get("score")
        if isinstance(score, (int, float)) and not isinstance(score, bool) and 0 <= score <= 1_000_000:
            item["score"] = score
        return item

    def palette(self, q: str = "", limit=None) -> dict:
        """GET /api/palette?q=&limit= -> {"items": [...], "query": q} (read, app bearer only).
        The daemon does the fuzzy search; the app re-ranks client-side as the user types."""
        if q is None:
            q = ""
        if not isinstance(q, str) or len(q) > MAX_QUERY or _control(q):
            raise NeedsError(400, "bad_args", f"q must be at most {MAX_QUERY} characters, no control characters")
        if limit in (None, ""):
            limit = 30
        try:
            limit = int(limit)
        except (TypeError, ValueError):
            raise NeedsError(400, "bad_args", "limit must be an integer") from None
        if isinstance(limit, bool) or not 1 <= limit <= MAX_ITEMS:
            raise NeedsError(400, "bad_args", f"limit must be 1-{MAX_ITEMS}")
        path = "/api/palette?" + urllib.parse.urlencode({"q": q, "limit": limit})
        _, out = self._call("GET", path, None, READ_TIMEOUT)
        raw = out.get("items") if isinstance(out.get("items"), list) else None
        if raw is None:
            raise NeedsError(502, "relay_bad_response", "mc-desk sent no palette items")
        seen, items = set(), []
        for entry in raw[:MAX_ITEMS]:
            item = self._clean_item(entry)
            if item and item["id"] not in seen:
                seen.add(item["id"])
                items.append(item)
        return {"items": items, "query": q}

    # ------------------------------------------------------------ palette run (tier 0)

    @staticmethod
    def _validate_run(d) -> dict:
        """The run content exactly as signed and forwarded; anything else is refused before relay.
        Tier-H is refused here, Pi-side, whatever the daemon offered (403 tier_h_refused)."""
        if not isinstance(d, dict):
            raise NeedsError(400, "bad_args", "a JSON object body is required")
        unknown = sorted(set(d) - {"action", "target_id", "params", "mutation_id", "ts", "sig"})
        if unknown:
            raise NeedsError(400, "bad_args", "unknown field(s): " + ", ".join(unknown)[:120])
        action, target, params = d.get("action"), d.get("target_id"), d.get("params")
        if not isinstance(action, str) or not action:
            raise NeedsError(400, "bad_args", "action (a string) is required")
        if action in H_ACTIONS:
            raise NeedsError(403, "tier_h_refused",
                             "key registration and gate-config need a fingerprint; the palette cannot run them",
                             tier="H")
        if action in NAV_ACTIONS:
            raise NeedsError(400, "not_runnable", f"{action} is navigation; the app does it itself")
        if action not in RUN_ACTIONS:
            raise NeedsError(400, "bad_args", "action must be one of " + ", ".join(RUN_ACTIONS))
        if not isinstance(params, dict):
            raise NeedsError(400, "bad_args", "params (an object) is required")
        if not isinstance(target, str) or not target:
            raise NeedsError(400, "bad_args", "target_id (a string) is required")

        def only(*keys):
            extra = sorted(set(params) - set(keys))
            if extra:
                raise NeedsError(400, "bad_args", f"{action} takes no param(s): " + ", ".join(extra)[:120])

        if action == "toggle_auto":
            only("auto", "confirm_pending")
            if "confirm_pending" in params and not isinstance(params["confirm_pending"], bool):
                raise NeedsError(400, "bad_args", "params.confirm_pending must be a boolean")
            if not _id_ok(target):
                raise NeedsError(400, "bad_args", "bad chat id")
            if not isinstance(params.get("auto"), bool):
                raise NeedsError(400, "bad_args", "params.auto (a boolean) is required")
        elif action == "load_model":
            only()
            if not DeskHub._model_ok(target):
                raise NeedsError(400, "bad_args", "bad model id")
        elif action == "run_command":
            only("chat_id", "args", "confirm_pending")
            if "confirm_pending" in params and not isinstance(params["confirm_pending"], bool):
                raise NeedsError(400, "bad_args", "params.confirm_pending must be a boolean")
            if not _ID_RE.match(target):
                raise NeedsError(400, "bad_args", "bad command name")
            if tiers.palette_action_tier(action, target) == "H":
                raise NeedsError(403, "tier_h_refused",
                                 f"/{target} changes gate/key settings; the palette cannot run it", tier="H")
            if not _id_ok(params.get("chat_id")):
                raise NeedsError(400, "bad_args", "params.chat_id (a chat id) is required")
            args = params.get("args", "")
            if not isinstance(args, str) or len(args) > MAX_ARGS or _control(args, allowed="\t"):
                raise NeedsError(400, "bad_args", f"params.args must be at most {MAX_ARGS} characters")
            confirm = params.get("confirm_pending")
            params = {"chat_id": params["chat_id"]}
            if args:
                params["args"] = args
            if confirm is not None:
                params["confirm_pending"] = confirm
        elif action == "queue_message":
            only("text", "confirm_pending")
            if "confirm_pending" in params and not isinstance(params["confirm_pending"], bool):
                raise NeedsError(400, "bad_args", "params.confirm_pending must be a boolean")
            if not _id_ok(target):
                raise NeedsError(400, "bad_args", "bad chat id")
            text = params.get("text")
            if not isinstance(text, str) or not text.strip() or _control(text, allowed="\t\n\r") \
                    or len(text.encode("utf-8")) > MAX_TEXT:
                raise NeedsError(400, "bad_args", "params.text must be 1 byte to 64 KiB of UTF-8 text")
        return {"action": action, "target_id": target, "params": params}

    def palette_run(self, token_hash: str, d) -> tuple:
        """POST /api/palette/run -> (status, {"ok", "action", "target_id", "detail"?}). Tier 0."""
        content = self._validate_run(d)
        mid = str(d.get("mutation_id") or "")
        if not MUT_RE.match(mid):
            raise NeedsError(400, "bad_args", "mutation_id (8-128 letters, digits, - _) is required")
        phash = content_hash(content)
        with self._run_lock:
            now = time.time()
            self._run_muts = {k: e for k, e in self._run_muts.items() if now - e["at"] <= MUTATION_TTL}
            prev = self._run_muts.get((token_hash, mid))
            if prev is not None:
                if prev["hash"] != phash:
                    raise NeedsError(409, "mutation_id_reused", "this mutation_id was used for a different request")
                status, result = prev["result"]
                return status, dict(result, deduped=True)
            ts = d.get("ts")
            if not isinstance(ts, int) or isinstance(ts, bool) or not 0 <= ts <= 253402300799:
                raise NeedsError(400, "bad_args", "bad ts")
            sig = self._sig(d)
            tier = tiers.palette_action_tier(content["action"], content["target_id"])
            try:
                self.claude.verify(token_hash, f"palette-run|{mid}|{ts}|{phash}", sig, ts, tier=tier)
            except PermissionError as e:
                raise NeedsError(403, "fingerprint", str(e), tier=tier) from None
            try:
                status, out = self._call("POST", "/api/palette/run",
                                         dict(content, mutation_id=mid), RUN_TIMEOUT)
                if out.get("ok") is not True or self._clean(out.get("action"), 60) != content["action"] \
                        or self._clean(out.get("target_id"), 128) != content["target_id"]:
                    raise NeedsError(502, "relay_bad_response",
                                     "mc-desk did not confirm the palette action it was asked to run")
            except NeedsError as e:
                if sig and e.status not in (400, 409):
                    self.claude.release_sig(sig)   # nothing was decided: the signed body may retry
                raise
            result = {"ok": True, "action": content["action"], "target_id": content["target_id"]}
            if self._clean(out.get("detail"), 300):
                result["detail"] = self._clean(out.get("detail"), 300)
            self._run_muts[(token_hash, mid)] = {"hash": phash, "result": (status, result), "at": time.time()}
            self.log("claude", f"Palette action {content['action']} from the phone")
            return status, result

    # ------------------------------------------------------------ Stage10 extras
    # Capture/timeline/digest relay (tier 0). Verify RUN is refused
    # here: running a command is main/session only on the daemon, and
    # the phone surface shows gate results, never starts them.
    def _clean_capture(self, raw):
        if not isinstance(raw, dict):
            return None
        cid, status = self._clean(raw.get("id"), 128), raw.get("status")
        if not _ITEM_ID_RE.match(cid) or status not in ("inbox", "brainstorm", "done", "skipped"):
            return None
        return {"id": cid, "ts": self._clean(raw.get("ts"), 40),
                "source": self._clean(raw.get("source"), 20),
                "text": self._clean_text(raw.get("text"), 8000), "status": status}

    def _clean_event(self, raw):
        if not isinstance(raw, dict):
            return None
        kind = raw.get("kind")
        if kind not in ("capture", "verify", "chat", "helper", "digest", "firewall", "task"):
            return None
        ev = {"id": self._clean(raw.get("id"), 128), "ts": self._clean(raw.get("ts"), 40),
              "kind": kind, "title": self._clean(raw.get("title"), 300),
              "side_effect": raw.get("side_effect") is True}
        cost = raw.get("cost_usd")
        if isinstance(cost, (int, float)) and not isinstance(cost, bool) and 0 <= cost <= 100000:
            ev["cost_usd"] = cost
        return ev

    def extras(self) -> dict:
        _, out = self._call("GET", "/api/extras", None, READ_TIMEOUT)
        caps = [c for c in (self._clean_capture(x) for x in (out.get("captures") or [])[:100]) if c]
        events = [e for e in (self._clean_event(x) for x in (out.get("events") or [])[-100:]) if e]
        verifies = []
        for v in (out.get("verifies") or [])[-20:]:
            if isinstance(v, dict):
                verifies.append({"ts": self._clean(v.get("ts"), 40), "pass": v.get("pass") is True,
                                 "exit_code": v.get("exit_code") if isinstance(v.get("exit_code"), int) else None,
                                 "argv": [self._clean(a, 200) for a in (v.get("argv") or [])[:12] if isinstance(a, str)]})
        known = out.get("known_cost_usd")
        return {"captures": caps, "events": events, "verifies": verifies,
                "known_cost_usd": known if isinstance(known, (int, float)) and not isinstance(known, bool) else 0,
                "unknown_cost_rows": out.get("unknown_cost_rows") if isinstance(out.get("unknown_cost_rows"), int) else 0}

    def extras_capture(self, d) -> dict:
        if not isinstance(d, dict) or sorted(set(d) - {"text", "source", "project"}):
            raise NeedsError(400, "bad_args", "capture takes text/source/project only")
        text = d.get("text")
        if not isinstance(text, str) or not text.strip() or len(text.encode("utf-8")) > 8000 or _control(text, allowed="\t\n\r"):
            raise NeedsError(400, "bad_args", "text must be 1..8000 bytes")
        source = d.get("source") if d.get("source") in ("share", "phone", "hotkey", "web", "tui") else "phone"
        _, out = self._call("POST", "/api/extras/capture",
                            {"text": text, "source": source}, RUN_TIMEOUT)
        cap = self._clean_capture(out.get("capture"))
        if not cap:
            raise NeedsError(502, "relay_bad_response", "mc-desk did not confirm the capture")
        return {"ok": True, "capture": cap, "deduped": out.get("deduped") is True}

    def extras_route(self, d) -> dict:
        if not isinstance(d, dict) or sorted(set(d) - {"id", "to"}):
            raise NeedsError(400, "bad_args", "route takes id/to only")
        if not _ITEM_ID_RE.match(str(d.get("id") or "")) or d.get("to") not in ("brainstorm", "done", "skipped", "inbox"):
            raise NeedsError(400, "bad_args", "bad capture id or route")
        _, out = self._call("POST", "/api/extras/route",
                            {"id": d["id"], "to": d["to"]}, RUN_TIMEOUT)
        cap = self._clean_capture(out.get("capture"))
        if not cap:
            raise NeedsError(502, "relay_bad_response", "mc-desk did not confirm the route")
        return {"ok": True, "capture": cap,
                "brainstorm_prompt": self._clean_text(out.get("brainstorm_prompt"), 9000)}

    def extras_digest(self, kind) -> dict:
        if kind not in ("morning", "evening", "", None):
            raise NeedsError(400, "bad_args", "kind must be morning or evening")
        path = "/api/extras/digest" + (("?kind=" + kind) if kind else "")
        _, out = self._call("GET", path, None, READ_TIMEOUT)
        dig = out.get("digest") if isinstance(out.get("digest"), dict) else {}
        return {"digest": {"kind": self._clean(dig.get("kind"), 20),
                           "text": self._clean_text(dig.get("text"), 4000),
                           "inbox": dig.get("inbox") if isinstance(dig.get("inbox"), int) else 0,
                           "last_verify": self._clean(dig.get("last_verify"), 20)}}


    # ------------------------------------------------------------ Stage8/9
    # Brainstorm + device lab relay (tier 0). Kill release and
    # gateway acquire are refused daemon-side for the phone key;
    # the relay never widens that.
    def _clean_session(self, raw):
        if not isinstance(raw, dict):
            return None
        sid, stage = self._clean(raw.get("id"), 128), raw.get("stage")
        if not _ITEM_ID_RE.match(sid) or stage not in ("intake", "drafting", "critique", "merge", "sent", "done"):
            return None
        parts = [self._clean(x.get("name"), 40) for x in (raw.get("participants") or [])[:8]
                 if isinstance(x, dict)]
        return {"id": sid, "title": self._clean(raw.get("title"), 200), "stage": stage,
                "participants": [x for x in parts if x],
                "entries": len(raw.get("entries") or []),
                "plan": self._clean_text(raw.get("plan"), 4000)}

    def brainstorm(self) -> dict:
        _, out = self._call("GET", "/api/brainstorm", None, READ_TIMEOUT)
        sessions = [s for s in (self._clean_session(x) for x in (out.get("sessions") or [])[:50]) if s]
        return {"sessions": sessions}

    def brainstorm_create(self, d) -> dict:
        if not isinstance(d, dict) or sorted(set(d) - {"idea", "title", "project", "capture_id"}):
            raise NeedsError(400, "bad_args", "brainstorm create takes idea/title/project/capture_id only")
        idea = d.get("idea")
        if not isinstance(idea, str) or not idea.strip() or len(idea.encode("utf-8")) > 8000:
            raise NeedsError(400, "bad_args", "idea must be 1..8000 bytes")
        _, out = self._call("POST", "/api/brainstorm/create", {"idea": idea}, RUN_TIMEOUT)
        sess = self._clean_session(out.get("session"))
        if not sess:
            raise NeedsError(502, "relay_bad_response", "mc-desk did not confirm the session")
        return {"ok": True, "session": sess}

    def brainstorm_advance(self, d) -> dict:
        if not isinstance(d, dict) or sorted(set(d) - {"id", "to"}):
            raise NeedsError(400, "bad_args", "advance takes id/to only")
        if not _ITEM_ID_RE.match(str(d.get("id") or "")) or d.get("to") not in (
                "drafting", "critique", "merge", "sent", "done"):
            raise NeedsError(400, "bad_args", "bad session id or stage")
        _, out = self._call("POST", "/api/brainstorm/advance",
                            {"id": d["id"], "to": d["to"]}, RUN_TIMEOUT)
        sess = self._clean_session(out.get("session"))
        if not sess:
            raise NeedsError(502, "relay_bad_response", "mc-desk did not confirm the advance")
        return {"ok": True, "session": sess}

    def devicelab(self) -> dict:
        _, out = self._call("GET", "/api/devicelab", None, READ_TIMEOUT)
        inv = out.get("inventory") if isinstance(out.get("inventory"), dict) else {}
        # False = adb failed or the PC sent no list, so an empty list does not mean "nothing is plugged in".
        known = isinstance(inv.get("devices"), list) and not inv.get("adb_error")
        devs = []
        for x in (inv.get("devices") or [])[:20]:
            if isinstance(x, dict) and _ITEM_ID_RE.match(str(x.get("serial") or "")):
                devs.append({"serial": x["serial"], "state": self._clean(x.get("state"), 20),
                             "transport": self._clean(x.get("transport"), 20),
                             "model": self._clean(x.get("model"), 60)})
        return {"killed": out.get("killed") is True, "devices": devs, "devices_known": known,
                "emulator_avd": self._clean(out.get("emulator_avd"), 80),
                "companion": self._clean(out.get("companion"), 80)}

    def devicelab_kill(self, d) -> dict:
        if not isinstance(d, dict) or sorted(set(d) - {"on"}) or not isinstance(d.get("on"), bool):
            raise NeedsError(400, "bad_args", "kill takes on:bool only")
        _, out = self._call("POST", "/api/devicelab/kill", {"on": d["on"]}, RUN_TIMEOUT)
        return {"ok": True, "killed": out.get("killed") is True}

    def devicelab_emulator(self, d) -> dict:
        if not isinstance(d, dict) or d.get("action") not in ("start", "stop"):
            raise NeedsError(400, "bad_args", "emulator action must be start or stop")
        _, out = self._call("POST", "/api/devicelab/emulator",
                            {"action": d["action"]}, RUN_TIMEOUT)
        return {"ok": True, "avd": self._clean(out.get("avd"), 80),
                "reused": self._clean(out.get("reused"), 80)}

    def devicelab_act(self, d) -> dict:
        verbs = ("screenshot", "tap", "swipe", "key", "launch", "hierarchy", "logcat")
        if not isinstance(d, dict) or d.get("verb") not in verbs:
            raise NeedsError(400, "bad_args", "verb not allowed from phone relay")
        body = {"verb": d["verb"]}
        for k in ("x", "y", "x2", "y2", "lines"):
            if isinstance(d.get(k), int) and not isinstance(d.get(k), bool):
                body[k] = d[k]
        for k in ("serial", "key", "package"):
            if isinstance(d.get(k), str) and len(d[k]) <= 128:
                body[k] = d[k]
        _, out = self._call("POST", "/api/devicelab/act", body, RUN_TIMEOUT)
        return {"ok": True, "verb": d["verb"],
                "path": self._clean(out.get("path"), 300),
                "bytes": out.get("bytes") if isinstance(out.get("bytes"), int) else None}

    # ------------------------------------------------------------ Stage11/15
    # Advisor (Stage11) + extensions (Stage15) relay (tier 0, app
    # bearer). Only validated fields are forwarded and only capped,
    # redacted fields come back; unknown daemon fields are dropped,
    # never passed through. Project is a name, never a path: path
    # separators / traversal are refused before any relay.
    _PROJECT_RE = re.compile(r"^[^\x00-\x1f/\\]{1,128}$")
    _TOOL_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9_.:-]{0,127}$")
    _ROW_KEY_RE = re.compile(r"^[a-z_][a-z0-9_]{0,40}$")
    _SECRET_KEYS = ("token", "secret", "password", "passwd", "auth", "api_key", "private")

    @classmethod
    def _project_ok(cls, v) -> bool:
        return isinstance(v, str) and v == v.strip() and bool(v) \
            and bool(cls._PROJECT_RE.match(v)) and ".." not in v

    def _clean_scalar(self, v, cap=500):
        if isinstance(v, bool) or v is None:
            return v
        if isinstance(v, (int, float)) and not isinstance(v, bool):
            return v if -1_000_000_000 <= v <= 1_000_000_000 else None
        if isinstance(v, str):
            return self._clean_text(v, cap)
        return None

    def _clean_row(self, raw):
        """A capped generic row (panels/connectors/checks/promotions/
        whatsnew items/applied): a string, or a dict of scalar fields
        under safe keys. Secret-looking keys are dropped outright."""
        if isinstance(raw, str):
            text = self._clean(raw, 300)
            return text or None
        if not isinstance(raw, dict):
            return None
        row = {}
        for k in list(raw)[:16]:
            if not isinstance(k, str) or not self._ROW_KEY_RE.match(k) \
                    or any(s in k for s in self._SECRET_KEYS):
                continue
            v = raw[k]
            if isinstance(v, list):
                vals = [self._clean_scalar(x, 200) for x in v[:20]]
                row[k] = [x for x in vals if x is not None]
            else:
                cleaned = self._clean_scalar(v, 500)
                if cleaned is not None and cleaned != "":
                    row[k] = cleaned
        return row or None

    def _clean_rows(self, raw, cap=50):
        if not isinstance(raw, list):
            return []
        return [r for r in (self._clean_row(x) for x in raw[:cap]) if r is not None]

    def _clean_project(self, raw):
        if not isinstance(raw, dict):
            return None
        name = self._clean(raw.get("name"), 128)
        if not name or not self._project_ok(name):
            return None
        return {"name": name, "path": self._clean(raw.get("path"), 512),
                "has_extension": raw.get("has_extension") is True}

    def _clean_suggestion(self, raw):
        if not isinstance(raw, dict):
            return None
        sid = self._clean(raw.get("id"), 128)
        title = self._clean(raw.get("title"), 300)
        kind = self._clean(raw.get("kind"), 60)
        if not _ITEM_ID_RE.match(sid) or ".." in sid or not (title or kind):
            return None
        saving = self._clean_scalar(raw.get("expected_saving"), 200)
        files = raw.get("apply").get("files") if isinstance(raw.get("apply"), dict) else None
        return {"id": sid, "project": self._clean(raw.get("project"), 128),
                "kind": kind, "title": title,
                "reason": self._clean_text(raw.get("reason"), 2000),
                "expected_saving": saving if saving is not None else "",
                "status": self._clean(raw.get("status"), 40) or "proposed",
                "source": self._clean(raw.get("source"), 60),
                "can_apply": isinstance(files, list) and bool(files)}

    def _clean_advisor(self, out) -> dict:
        whats = out.get("whatsnew") if isinstance(out.get("whatsnew"), dict) else {}
        due = whats.get("due")
        applied = []
        for x in (out.get("applied") or [])[:100] if isinstance(out.get("applied"), list) else []:
            row = self._clean_suggestion(x) or self._clean_row(x)
            if row is not None:
                applied.append(row)
        return {"ok": True,
                "projects": [p for p in (self._clean_project(x)
                             for x in (out.get("projects") or [])[:100]
                             if isinstance(out.get("projects"), list)) if p],
                "suggestions": [s for s in (self._clean_suggestion(x)
                                for x in (out.get("suggestions") or [])[:100]
                                if isinstance(out.get("suggestions"), list)) if s],
                "whatsnew": {"due": due if isinstance(due, bool) else self._clean(due, 40),
                             "last_scan": self._clean(whats.get("last_scan"), 40),
                             "items": self._clean_rows(whats.get("items"))},
                "applied": applied}

    def advisor(self) -> dict:
        _, out = self._call("GET", "/api/advisor", None, READ_TIMEOUT)
        return self._clean_advisor(out)

    def advisor_scan(self, d) -> dict:
        if not isinstance(d, dict) or sorted(set(d) - {"project"}) \
                or not self._project_ok(d.get("project")):
            raise NeedsError(400, "bad_args", "scan takes project (a project name) only")
        _, out = self._call("POST", "/api/advisor/scan",
                            {"project": d["project"]}, RUN_TIMEOUT)
        result = self._clean_advisor(out)
        result["project"] = d["project"]
        return result

    def _advisor_id_action(self, d, verb: str) -> dict:
        if not isinstance(d, dict) or sorted(set(d) - {"id"}) \
                or not _ITEM_ID_RE.match(str(d.get("id") or "")) or ".." in str(d.get("id")):
            raise NeedsError(400, "bad_args", f"{verb} takes id only")
        _, out = self._call("POST", f"/api/advisor/{verb}", {"id": d["id"]}, RUN_TIMEOUT)
        result = {"ok": True, "id": d["id"],
                  "status": self._clean(out.get("status"), 40)}
        sugg = self._clean_suggestion(out.get("suggestion"))
        if sugg is not None:
            result["suggestion"] = sugg
            result["status"] = result["status"] or sugg["status"]
        if self._clean(out.get("detail"), 300):
            result["detail"] = self._clean(out.get("detail"), 300)
        return result

    def advisor_apply(self, d) -> dict:
        return self._advisor_id_action(d, "apply")

    def advisor_undo(self, d) -> dict:
        return self._advisor_id_action(d, "undo")

    def advisor_dismiss(self, d) -> dict:
        return self._advisor_id_action(d, "dismiss")

    def _clean_extension(self, raw):
        if not isinstance(raw, dict):
            return None
        if isinstance(raw.get("manifest"), dict):  # the daemon nests the manifest
            raw = {**raw, **raw["manifest"]}
        name = self._clean(raw.get("name"), 128)
        if not name or not self._TOOL_RE.match(name):
            return None
        tools = []
        for t in (raw.get("tools") or [])[:100] if isinstance(raw.get("tools"), list) else []:
            if not isinstance(t, dict):
                continue
            tname = self._clean(t.get("name"), 128)
            if self._TOOL_RE.match(tname):
                argv = t.get("argv") if isinstance(t.get("argv"), list) else []
                tools.append({"name": tname,
                              "description": self._clean_text(t.get("description"), 500),
                              "command": self._clean(" ".join(a for a in argv[:32] if isinstance(a, str)), 500)})
        return {"project": self._clean(raw.get("project"), 128), "name": name,
                "version": self._clean(raw.get("version"), 40), "tools": tools,
                "panels": self._clean_panels(raw.get("panels")),
                "last": self._clean_runs(raw.get("last")),
                "connectors": self._clean_rows(raw.get("connectors"), 50),
                "checks": self._clean_rows(raw.get("checks"), 50),
                "error": self._clean_text(raw.get("error"), 500)}

    def _clean_panels(self, raw):
        """Title and the data as "key: value" lines. A panel's HTML stays on the PC."""
        out = []
        for p in raw[:50] if isinstance(raw, list) else []:
            row = self._clean_row(p)
            if isinstance(row, dict):
                row.pop("html", None)
            if row is None:
                continue
            data = p.get("data") if isinstance(p, dict) else None
            if isinstance(data, dict):
                lines = [self._clean(f"{k}: {v}", 200) for k, v in list(data.items())[:12]
                         if not isinstance(v, (dict, list))
                         and not any(x in str(k).lower() for x in self._SECRET_KEYS)]
                if lines:
                    row["lines"] = [x for x in lines if x]
            out.append(row)
        return out

    def _clean_runs(self, raw):
        out = []
        for r in raw[:50] if isinstance(raw, list) else []:
            if not isinstance(r, dict) or not self._TOOL_RE.match(self._clean(r.get("tool"), 128)):
                continue
            code = r.get("exit_code")
            out.append({"tool": self._clean(r.get("tool"), 128),
                        "exit_code": code if isinstance(code, int) else -1,
                        "timed_out": r.get("timed_out") is True,
                        "at": self._clean(r.get("at"), 40),
                        "output": self._clean_text(str(r.get("output") or "")[-2000:], 2000)})
        return out

    def extensions(self, project: str = "") -> dict:
        if project in (None, ""):
            path = "/api/extensions"
        elif self._project_ok(project):
            path = "/api/extensions?" + urllib.parse.urlencode({"project": project})
        else:
            raise NeedsError(400, "bad_args", "bad project name")
        _, out = self._call("GET", path, None, READ_TIMEOUT)
        return {"ok": True,
                "extensions": [e for e in (self._clean_extension(x)
                               for x in (out.get("extensions") or [])[:100]
                               if isinstance(out.get("extensions"), list)) if e],
                "promotions": self._clean_rows(out.get("promotions"), 50)}

    def extensions_run(self, d) -> dict:
        if not isinstance(d, dict) or sorted(set(d) - {"project", "tool", "args"}) \
                or not self._project_ok(d.get("project")) \
                or not isinstance(d.get("tool"), str) \
                or not self._TOOL_RE.match(d["tool"]):
            raise NeedsError(400, "bad_args", "run takes project/tool/args only")
        args = d.get("args", [])
        if not isinstance(args, list) or len(args) > 20:
            raise NeedsError(400, "bad_args", "args must be a list of at most 20 scalars")
        clean_args = []
        for a in args:
            if isinstance(a, str):
                if len(a.encode("utf-8")) > 500 or _control(a, allowed="\t"):
                    raise NeedsError(400, "bad_args", "each arg must be at most 500 bytes")
                clean_args.append(a)
            elif isinstance(a, bool) or isinstance(a, int) \
                    or (isinstance(a, float) and -1_000_000_000 <= a <= 1_000_000_000):
                clean_args.append(a)
            else:
                raise NeedsError(400, "bad_args", "args must be scalars")
        _, out = self._call("POST", "/api/extensions/run",
                            {"project": d["project"], "tool": d["tool"],
                             "args": clean_args}, RUN_TIMEOUT)
        result = {"ok": out.get("ok") is not False, "project": d["project"],
                  "tool": d["tool"],
                  "output": self._clean_text(out.get("output") or out.get("result"), 8000)}
        if isinstance(out.get("exit_code"), int) and not isinstance(out.get("exit_code"), bool):
            result["exit_code"] = out["exit_code"]
        if self._clean(out.get("detail"), 300):
            result["detail"] = self._clean(out.get("detail"), 300)
        return result

    # ------------------------------------------------------------ Stage16/17
    # Agent browser (Stage16) + habit miner (Stage17) relay. The
    # daemon never returns password values; this relay additionally
    # whitelists fields and drops secret-looking keys, so a daemon
    # bug cannot push a credential to the phone. First-fill approve
    # forwards fingerprint_verified only as a bool the app set
    # after its biometric prompt (daemon enforces phone+fingerprint
    # on its own phone route; via Pi the app bearer is Filip's).
    _SITE_RE = re.compile(r"^[a-z0-9.-]+(:[0-9]+)?$")

    @classmethod
    def _site_ok(cls, v) -> bool:
        return isinstance(v, str) and bool(cls._SITE_RE.fullmatch(v.lower())) and ".." not in v

    def _clean_browser(self, out) -> dict:
        b = out.get("browser") if isinstance(out.get("browser"), dict) else out
        tabs = []
        for x in (b.get("tabs") or [])[:50] if isinstance(b.get("tabs"), list) else []:
            if isinstance(x, dict) and _ITEM_ID_RE.match(str(x.get("id") or "")):
                tabs.append({"id": self._clean(x.get("id"), 128),
                             "title": self._clean_text(x.get("title"), 300),
                             "url": self._clean(x.get("url"), 512),
                             "filled": x.get("filled") is True})
        def sites(key):
            raw = b.get(key)
            return [s for s in (self._clean(x, 128) for x in raw[:100])
                    if self._site_ok(s)] if isinstance(raw, list) else []
        log = []
        for x in (b.get("fill_log") or [])[-50:] if isinstance(b.get("fill_log"), list) else []:
            if isinstance(x, dict):
                log.append({"site": self._clean(x.get("site"), 128),
                            "result": self._clean(x.get("result"), 40),
                            "at": self._clean(x.get("at"), 40)})
        return {"ok": True, "running": b.get("running") is True,
                "chrome_found": b.get("chrome_found") is True,
                "vault_ready": b.get("vault_ready") is True,
                "takeover": b.get("takeover") is True, "tabs": tabs,
                "trusted_sites": sites("trusted_sites"),
                "pending_fingerprint": sites("pending_fingerprint"),
                "fill_log": log, "note": self._clean_text(b.get("note"), 500)}

    def agentbrowser(self) -> dict:
        _, out = self._call("GET", "/api/agentbrowser", None, READ_TIMEOUT)
        return self._clean_browser(out)

    def _browser_site_action(self, d, verb, extra=()) -> dict:
        allowed = {"site", "tab_id"} | set(extra)
        if not isinstance(d, dict) or sorted(set(d) - allowed) \
                or not self._site_ok(d.get("site")):
            raise NeedsError(400, "bad_args", f"{verb} takes site (host) only")
        body = {"site": d["site"].lower()}
        if isinstance(d.get("tab_id"), str) and _ITEM_ID_RE.match(d["tab_id"]):
            body["tab_id"] = d["tab_id"]
        for k in extra:
            if isinstance(d.get(k), bool):
                body[k] = d[k]
        _, out = self._call("POST", f"/api/agentbrowser/{verb}", body, RUN_TIMEOUT)
        result = {"ok": True, "site": body["site"],
                  "status": self._clean(out.get("status"), 40)}
        if isinstance(out.get("browser"), dict):
            result["browser"] = self._clean_browser(out)
        return result

    def agentbrowser_login(self, d) -> dict:
        return self._browser_site_action(d, "login")

    def agentbrowser_approve(self, d, token_hash: str = "") -> dict:
        """First fill per site (S4): the phone's every-time fingerprint key signs "browser-approve|site|ts". The
        daemon's fingerprint_verified flag is set here after checking that, never taken from the app."""
        d = d if isinstance(d, dict) else {}
        site, sig = d.get("site"), str(d.get("sig") or "")
        if not self._site_ok(site):
            raise NeedsError(400, "bad_args", "approve takes site (host) only")
        try:
            ts = int(d.get("ts") or 0)
            if not sig:
                raise PermissionError("first fill per site needs a phone fingerprint (update Mission Control)")
            self.claude.verify(token_hash, f"browser-approve|{site}|{ts}", sig, ts, tier="H")
        except (PermissionError, ValueError, TypeError) as e:
            raise NeedsError(403, "fingerprint_required", str(e)) from None
        fwd = {k: d[k] for k in ("site", "tab_id") if k in d}
        fwd["fingerprint_verified"] = True
        try:
            return self._browser_site_action(fwd, "approve", ("fingerprint_verified",))
        except NeedsError as e:
            if e.status >= 500:
                self.claude.release_sig(sig)   # nothing was approved: the same signature may be tried again
            raise

    def agentbrowser_revoke(self, d) -> dict:
        return self._browser_site_action(d, "revoke")

    def agentbrowser_takeover(self, d) -> dict:
        if not isinstance(d, dict) or sorted(set(d) - {"on"}) \
                or not isinstance(d.get("on"), bool):
            raise NeedsError(400, "bad_args", "takeover takes on:bool only")
        _, out = self._call("POST", "/api/agentbrowser/takeover",
                            {"on": d["on"]}, RUN_TIMEOUT)
        return self._clean_browser(out)

    def agentbrowser_start(self, d) -> dict:
        url = d.get("url") if isinstance(d, dict) else None
        if url not in (None, "") and not (isinstance(url, str)
                and (url.startswith("http://") or url.startswith("https://"))
                and len(url) <= 2048):
            raise NeedsError(400, "bad_args", "start url must be http(s)")
        _, out = self._call("POST", "/api/agentbrowser/start",
                            {"url": url or ""}, RUN_TIMEOUT)
        return self._clean_browser(out)

    def _clean_candidate(self, raw):
        if not isinstance(raw, dict):
            return None
        cid = self._clean(raw.get("id"), 128)
        if not _ITEM_ID_RE.match(cid) or ".." in cid:
            return None
        steps = [self._clean_text(x, 300) for x in (raw.get("steps") or [])[:12]
                 if isinstance(raw.get("steps"), list)]
        def num(k):
            v = raw.get(k)
            return v if isinstance(v, int) and not isinstance(v, bool) else 0
        return {"id": cid, "kind": self._clean(raw.get("kind"), 40),
                "become": self._clean(raw.get("become"), 40),
                "steps": [s for s in steps if s], "count": num("count"),
                "status": self._clean(raw.get("status"), 40) or "candidate",
                "uses": num("uses"), "tokens_saved": num("tokens_saved"),
                "tool_calls_saved": num("tool_calls_saved"),
                "est_weekly_tokens_saved": num("est_weekly_tokens_saved")}

    def _clean_habits(self, out) -> dict:
        rep = out.get("report") if isinstance(out.get("report"), dict) else {}
        return {"ok": True,
                "candidates": [c for c in (self._clean_candidate(x)
                               for x in (out.get("candidates") or [])[:100]
                               if isinstance(out.get("candidates"), list)) if c],
                "report": {"built": rep.get("built") if isinstance(rep.get("built"), int) else 0,
                           "tokens_saved": rep.get("tokens_saved") if isinstance(rep.get("tokens_saved"), int) else 0,
                           "tool_calls_saved": rep.get("tool_calls_saved") if isinstance(rep.get("tool_calls_saved"), int) else 0,
                           "text": self._clean_text(rep.get("report"), 8000)}}

    def habits(self) -> dict:
        _, out = self._call("GET", "/api/habits", None, READ_TIMEOUT)
        return self._clean_habits(out)

    def _habit_id_action(self, d, verb) -> dict:
        if not isinstance(d, dict) or sorted(set(d) - {"id"}) \
                or not _ITEM_ID_RE.match(str(d.get("id") or "")) or ".." in str(d.get("id")):
            raise NeedsError(400, "bad_args", f"{verb} takes id only")
        _, out = self._call("POST", f"/api/habits/{verb}", {"id": d["id"]}, RUN_TIMEOUT)
        cand = self._clean_candidate(out.get("candidate"))
        return {"ok": True, "candidate": cand}

    def habits_build(self, d) -> dict:
        return self._habit_id_action(d, "build")

    def habits_dismiss(self, d) -> dict:
        return self._habit_id_action(d, "dismiss")

    def habits_use(self, d) -> dict:
        return self._habit_id_action(d, "use")


    # Stage12 ideas + Stage18 hardening relay (sanitised whitelist;
    # git commit/push and routing edits are NOT relayed to phone).
    def _clean_idea(self, raw):
        if not isinstance(raw, dict):
            return None
        iid = self._clean(raw.get("id"), 128)
        if not _ITEM_ID_RE.match(iid) or ".." in iid:
            return None
        return {"id": iid, "kind": self._clean(raw.get("kind"), 40),
                "state": self._clean(raw.get("state"), 40),
                "url": self._clean_text(raw.get("url"), 2048),
                "title": self._clean_text(raw.get("title"), 300),
                "description": self._clean_text(raw.get("description"), 1000),
                "text": self._clean_text(raw.get("text"), 1000),
                "tool_status": self._clean(raw.get("tool_status"), 40),
                "tool_reason": self._clean_text(raw.get("tool_reason"), 300),
                "route_kind": self._clean(raw.get("route_kind"), 40),
                "route_target": self._clean_text(raw.get("route_target"), 300)}

    def _clean_ideas(self, out) -> dict:
        stats = out.get("stats") if isinstance(out.get("stats"), dict) else {}
        return {"ok": True,
                "ideas": [c for c in (self._clean_idea(x)
                          for x in (out.get("ideas") or [])[:100]
                          if isinstance(out.get("ideas"), list)) if c],
                "stats": {"total": stats.get("total") if isinstance(stats.get("total"), int) else 0,
                          "needs_tool": stats.get("needs_tool") if isinstance(stats.get("needs_tool"), int) else 0,
                          "tokens_used": 0}}

    def ideas(self) -> dict:
        _, out = self._call("GET", "/api/ideas", None, READ_TIMEOUT)
        return self._clean_ideas(out)

    def ideas_add(self, d) -> dict:
        if not isinstance(d, dict) or sorted(set(d) - {"url", "text", "source"}):
            raise NeedsError(400, "bad_args", "ideas add takes url/text/source only")
        body = {k: d[k][:4096] for k in ("url", "text", "source")
                if isinstance(d.get(k), str) and d[k]}
        if not body.get("url") and not body.get("text"):
            raise NeedsError(400, "bad_args", "ideas add needs url or text")
        _, out = self._call("POST", "/api/ideas/add", body, RUN_TIMEOUT)
        return {"ok": True, "idea": self._clean_idea(out.get("idea")),
                "created": out.get("created") is True}

    def _idea_id_action(self, d, verb, extra=None) -> dict:
        allowed = {"id"} | set(extra or {})
        if not isinstance(d, dict) or sorted(set(d) - allowed) \
                or not _ITEM_ID_RE.match(str(d.get("id") or "")) or ".." in str(d.get("id")):
            raise NeedsError(400, "bad_args", f"{verb} takes id only")
        body = {"id": d["id"]}
        for k, v in (extra or {}).items():
            if isinstance(d.get(k), str) and d[k] and len(d[k]) <= 300:
                body[k] = d[k]
        _, out = self._call("POST", f"/api/ideas/{verb}", body, RUN_TIMEOUT)
        return {"ok": True, "idea": self._clean_idea(out.get("idea"))}

    def ideas_keep(self, d) -> dict:
        return self._idea_id_action(d, "keep")

    def ideas_skip(self, d) -> dict:
        return self._idea_id_action(d, "skip")

    def ideas_needs_filip(self, d) -> dict:
        return self._idea_id_action(d, "needs-filip")

    def ideas_process(self, d) -> dict:
        return self._idea_id_action(d, "process")

    def ideas_route(self, d) -> dict:
        return self._idea_id_action(d, "route", {"target_kind": 1, "target": 1})

    def stage18(self) -> dict:
        _, out = self._call("GET", "/api/stage18", None, READ_TIMEOUT)
        doc = out.get("doctor") if isinstance(out.get("doctor"), dict) else {}
        checks = []
        for c in (doc.get("checks") or [])[:30] if isinstance(doc.get("checks"), list) else []:
            if isinstance(c, dict):
                checks.append({"name": self._clean(c.get("name"), 60),
                               "status": self._clean(c.get("status"), 20),
                               "detail": self._clean_text(c.get("detail"), 300)})
        ledger = []
        for e in (out.get("ledger_summary") or [])[:30] if isinstance(out.get("ledger_summary"), list) else []:
            if isinstance(e, dict):
                ledger.append({"provider": self._clean(e.get("provider"), 60),
                               "entries": e.get("entries") if isinstance(e.get("entries"), int) else 0,
                               "total_tokens": e.get("total_tokens") if isinstance(e.get("total_tokens"), int) else 0,
                               "cost_known_total": e.get("cost_known_total") if isinstance(e.get("cost_known_total"), (int, float)) else None,
                               "cost_complete": e.get("cost_complete") is True})
        inbox = []
        for j in (out.get("inbox") or [])[:50] if isinstance(out.get("inbox"), list) else []:
            if isinstance(j, dict) and _ITEM_ID_RE.match(str(j.get("id") or "")):
                inbox.append({"id": j["id"], "title": self._clean_text(j.get("title"), 300),
                              "result": self._clean_text(j.get("result"), 1000),
                              "acked": j.get("acked") is True})
        subs_in = out.get("subagents") if isinstance(out.get("subagents"), dict) else {}
        counts_in = subs_in.get("counts") if isinstance(subs_in.get("counts"), dict) else {}
        counts = {k: counts_in.get(k) if isinstance(counts_in.get(k), int) else 0
                  for k in ("total", "running", "done", "failed", "stopped", "stale_running")}
        budget = [50]
        def clean_node(n, depth):
            if not isinstance(n, dict) or budget[0] <= 0 or depth > 8:
                return None
            budget[0] -= 1
            kids = []
            for c in (n.get("children") or []) if isinstance(n.get("children"), list) else []:
                k = clean_node(c, depth + 1)
                if k:
                    kids.append(k)
            return {"label": self._clean_text(n.get("label"), 200),
                    "kind": self._clean(n.get("kind"), 30),
                    "status": self._clean(n.get("status"), 20),
                    "note": self._clean_text(n.get("note"), 200),
                    "orphan": n.get("orphan") is True, "children": kids}
        tree = []
        for n in (subs_in.get("tree") or []) if isinstance(subs_in.get("tree"), list) else []:
            c = clean_node(n, 0)
            if c:
                tree.append(c)
        mem_in = out.get("memory") if isinstance(out.get("memory"), dict) else {}
        stats_in = mem_in.get("stats") if isinstance(mem_in.get("stats"), dict) else {}
        entries = []
        for e in (mem_in.get("entries") or [])[:50] if isinstance(mem_in.get("entries"), list) else []:
            if isinstance(e, dict):
                entries.append({"title": self._clean_text(e.get("title"), 200),
                                "scope": self._clean(e.get("scope"), 20),
                                "project": self._clean_text(e.get("project"), 100),
                                "body": self._clean_text(e.get("body"), 500),
                                "pinned": e.get("pinned") is True})
        memory = {"stats": {"total": stats_in.get("total") if isinstance(stats_in.get("total"), int) else len(entries),
                            "pinned": stats_in.get("pinned") if isinstance(stats_in.get("pinned"), int) else 0},
                  "entries": entries}
        return {"ok": True, "ledger_summary": ledger, "inbox": inbox,
                "subagents": {"counts": counts, "tree": tree}, "memory": memory,
                "doctor": {"ok": doc.get("ok") is True, "checks": checks,
                           "runtime_ram_mb": doc.get("runtime_ram_mb") if isinstance(doc.get("runtime_ram_mb"), int) else 0},
                "needs_count": out.get("needs_count") if isinstance(out.get("needs_count"), int) else 0}

    def _stage18_id_action(self, d, verb) -> dict:
        if not isinstance(d, dict) or sorted(set(d) - {"id", "note"}) \
                or not _ITEM_ID_RE.match(str(d.get("id") or "")) or ".." in str(d.get("id")):
            raise NeedsError(400, "bad_args", f"{verb} takes id only")
        body = {"id": d["id"]}
        if isinstance(d.get("note"), str):
            body["note"] = d["note"][:1000]
        _, out = self._call("POST", f"/api/stage18/inbox/{verb}", body, RUN_TIMEOUT)
        return {"ok": True}

    def stage18_inbox_ack(self, d) -> dict:
        return self._stage18_id_action(d, "ack")

    def stage18_inbox_reask(self, d) -> dict:
        return self._stage18_id_action(d, "reask")

    def stage18_test_ping(self, d) -> dict:
        task = d.get("task") if isinstance(d, dict) else None
        if not isinstance(task, str) or not task or len(task) > 120:
            raise NeedsError(400, "bad_args", "test-ping takes task only")
        _, out = self._call("POST", "/api/stage18/test-ping", {"task": task}, RUN_TIMEOUT)
        ping = out.get("ping") if isinstance(out.get("ping"), dict) else {}
        return {"ok": True, "ping": {"task": self._clean(ping.get("task"), 120),
                "provider": self._clean(ping.get("provider"), 60),
                "status": self._clean(ping.get("status"), 40) or "unconfigured"}}


    # ------------------------------------------------------------ final23
    # Stage5 parity + Stage6 watchdog + Stage13 proposals +
    # backups. Sanitised relay: no archive paths, no proposal
    # detail, no decide/create/restore (main-token only).

    def final23(self) -> dict:
        _, out = self._call("GET", "/api/final23", None, READ_TIMEOUT)
        gaps = []
        for g in (out.get("parity_gaps") or [])[:80] if isinstance(out.get("parity_gaps"), list) else []:
            if isinstance(g, dict):
                gaps.append({"engine": self._clean(g.get("engine"), 20),
                             "feature": self._clean(g.get("feature"), 40),
                             "state": self._clean(g.get("state"), 20),
                             "note": self._clean_text(g.get("note"), 200)})
        watchdog = []
        for w in (out.get("watchdog") or [])[:30] if isinstance(out.get("watchdog"), list) else []:
            if isinstance(w, dict):
                watchdog.append({"service_id": self._clean(w.get("service_id"), 60),
                                 "state": self._clean(w.get("state"), 20),
                                 "action": self._clean(w.get("action"), 40),
                                 "last_at": self._clean(w.get("last_at"), 40)})
        proposals = []
        for pr in (out.get("proposals") or [])[:50] if isinstance(out.get("proposals"), list) else []:
            if isinstance(pr, dict) and _ITEM_ID_RE.match(str(pr.get("id") or "")):
                proposals.append({"id": pr["id"], "project": self._clean_text(pr.get("project"), 120),
                                  "kind": self._clean(pr.get("kind"), 40),
                                  "title": self._clean_text(pr.get("title"), 200),
                                  "state": self._clean(pr.get("state"), 30),
                                  "canary": self._clean(pr.get("canary"), 20)})
        backups = []
        for b in (out.get("backups") or [])[:30] if isinstance(out.get("backups"), list) else []:
            if isinstance(b, dict) and _ITEM_ID_RE.match(str(b.get("id") or "")):
                backups.append({"id": b["id"], "created_at": self._clean(b.get("created_at"), 40),
                                "files": len(b.get("files") or []) if isinstance(b.get("files"), list) else 0,
                                "total_bytes": b.get("total_bytes") if isinstance(b.get("total_bytes"), int) else 0,
                                "verified": b.get("verified") is True,
                                "restore_test": self._clean(b.get("restore_test"), 60)})
        stuck = []
        for s in (out.get("stuck") or [])[:50] if isinstance(out.get("stuck"), list) else []:
            if isinstance(s, dict):
                stuck.append({"kind": self._clean(s.get("kind"), 20),
                              "ref": self._clean_text(s.get("ref"), 200),
                              "action": self._clean(s.get("action"), 30)})
        return {"ok": True, "parity_gaps": gaps, "watchdog": watchdog,
                "proposals": proposals, "backups": backups, "stuck": stuck}

    def final23_probe(self, d) -> dict:
        if not isinstance(d, dict) or sorted(set(d) - set()):
            raise NeedsError(400, "bad_args", "probe takes no args")
        _, out = self._call("POST", "/api/final23/probe", {}, RUN_TIMEOUT)
        probe = out.get("probe") if isinstance(out.get("probe"), dict) else {}
        return {"ok": True, "gemini_route": self._clean(probe.get("gemini_route"), 30) or "unavailable",
                "route_note": self._clean_text(probe.get("route_note"), 300),
                "verified_live": False}

    def final23_proposal_add(self, d) -> dict:
        if not isinstance(d, dict) or sorted(set(d) - {"project", "kind", "title", "detail"}):
            raise NeedsError(400, "bad_args", "proposal add takes project/kind/title/detail only")
        body = {k: d[k][:2000] for k in ("project", "kind", "title", "detail")
                if isinstance(d.get(k), str) and d[k]}
        if not body.get("project") or not body.get("kind") or not body.get("title"):
            raise NeedsError(400, "bad_args", "proposal needs project/kind/title")
        _, out = self._call("POST", "/api/final23/proposal/add", body, RUN_TIMEOUT)
        pr = out.get("proposal") if isinstance(out.get("proposal"), dict) else {}
        return {"ok": True, "id": self._clean(pr.get("id"), 60),
                "state": self._clean(pr.get("state"), 30)}

    def final23_backup_verify(self, d) -> dict:
        if not isinstance(d, dict) or sorted(set(d) - {"id"}) \
                or not _ITEM_ID_RE.match(str(d.get("id") or "")) or ".." in str(d.get("id")):
            raise NeedsError(400, "bad_args", "backup verify takes id only")
        _, out = self._call("POST", "/api/final23/backup/verify", {"id": d["id"]}, RUN_TIMEOUT)
        b = out.get("backup") if isinstance(out.get("backup"), dict) else {}
        return {"ok": True, "id": d["id"], "verified": b.get("verified") is True}

    # ------------------------------------------------------------ artifacts

    @staticmethod
    def _version(v):
        """A ?version= value: None (latest) or an int 1..100000; anything else is a 400."""
        if v in (None, ""):
            return None
        try:
            n = int(v)
        except (TypeError, ValueError):
            raise NeedsError(400, "bad_args", "version must be an integer") from None
        if isinstance(v, bool) or not 1 <= n <= 100_000:
            raise NeedsError(400, "bad_args", "version must be 1-100000")
        return n

    def _clean_artifact(self, raw, chat_id: str = ""):
        """One artifact's metadata, or None: whitelisted fields, capped, redacted. A row whose id
        the phone could not fetch back, or that belongs to another chat than asked, is dropped."""
        if not isinstance(raw, dict):
            return None
        aid, owner = self._clean(raw.get("id"), 128), self._clean(raw.get("chat_id"), 128)
        if not _id_ok(aid) or not _id_ok(owner) or (chat_id and owner != chat_id):
            return None
        kind = raw.get("kind") if raw.get("kind") in ARTIFACT_KINDS else "other"
        mime = self._clean(raw.get("mime"), 100).lower()
        if not _MIME_RE.match(mime):
            mime = "application/octet-stream"
        versions = []
        raw_versions = raw.get("versions") if isinstance(raw.get("versions"), list) else []
        for v in raw_versions[:MAX_VERSIONS]:
            if not isinstance(v, dict):
                continue
            num, size = v.get("version"), v.get("size")
            if not isinstance(num, int) or isinstance(num, bool) or not 1 <= num <= 100_000:
                continue
            entry = {"version": num,
                     "size": size if isinstance(size, int) and not isinstance(size, bool)
                     and 0 <= size <= 2**31 else 0}
            stamp = v.get("created_at")
            if isinstance(stamp, str) and _STAMP_RE.match(stamp):
                entry["created_at"] = stamp
            sha = v.get("sha256")
            if isinstance(sha, str) and _SHA_RE.match(sha):
                entry["sha256"] = sha
            versions.append(entry)
        versions.sort(key=lambda e: e["version"])
        version = raw.get("version")
        if not isinstance(version, int) or isinstance(version, bool) or not 1 <= version <= 100_000:
            version = versions[-1]["version"] if versions else 1
        size = raw.get("size")
        art = {"id": aid, "chat_id": owner, "title": self._clean(raw.get("title"), 200) or aid,
               "kind": kind, "mime": mime, "filename": self._filename(raw.get("filename"), aid, kind),
               "size": size if isinstance(size, int) and not isinstance(size, bool)
               and 0 <= size <= 2**31 else 0,
               "version": version, "versions": versions,
               "network_allowed": raw.get("network_allowed") is True}
        for k in ("created_at", "updated_at"):
            stamp = raw.get(k)
            if isinstance(stamp, str) and _STAMP_RE.match(stamp):
                art[k] = stamp
        return art

    def _filename(self, raw, aid: str, kind: str) -> str:
        """A download filename the phone can save/share: no path, no controls, bounded, and the
        daemon token can never ride in it (clean/redact first, then the character whitelist)."""
        name = _FILENAME_BAD.sub("_", self._clean(raw, 120)).strip(" .")
        if not name or name in (".", ".."):
            ext = {"md": ".md", "html": ".html", "diff": ".diff", "pdf": ".pdf",
                   "image": ".png", "table": ".csv"}.get(kind, ".txt")
            name = f"artifact-{aid}{ext}"
        return name[:120]

    def artifacts(self, chat_id: str) -> dict:
        """GET /api/artifacts?chat_id= -> {"chat_id", "artifacts": [metadata]} (read, app bearer)."""
        if not _id_ok(chat_id):
            raise NeedsError(400, "bad_args", "bad chat id")
        path = "/api/artifacts?" + urllib.parse.urlencode({"chat_id": chat_id})
        _, out = self._call("GET", path, None, READ_TIMEOUT)
        raw = out.get("artifacts") if isinstance(out.get("artifacts"), list) else None
        if raw is None:
            raise NeedsError(502, "relay_bad_response", "mc-desk sent no artifact list")
        seen, arts = set(), []
        for entry in raw[:MAX_ARTIFACTS]:
            art = self._clean_artifact(entry, chat_id)
            if art and art["id"] not in seen:
                seen.add(art["id"])
                arts.append(art)
        return {"chat_id": chat_id, "artifacts": arts}

    def artifact(self, artifact_id: str, version=None, chat_id: str = "") -> dict:
        """GET /api/artifacts/{id}?version=&chat_id= -> {"artifact": metadata} (read, app
        bearer). Per-chat scope: chat_id is required and a row owned by another chat is
        refused, so an artifact id alone never reads across chats."""
        if not _id_ok(artifact_id):
            raise NeedsError(400, "bad_args", "bad artifact id")
        if not _id_ok(chat_id):
            raise NeedsError(400, "bad_args", "bad chat id")
        version = self._version(version)
        query = {"chat_id": chat_id}
        if version is not None:
            query["version"] = version
        path = f"/api/artifacts/{urllib.parse.quote(artifact_id, safe='')}?" + \
            urllib.parse.urlencode(query)
        _, out = self._call("GET", path, None, READ_TIMEOUT)
        raw = out.get("artifact") if isinstance(out.get("artifact"), dict) else out
        art = self._clean_artifact(raw, chat_id)
        if art is None or art["id"] != artifact_id:
            raise NeedsError(502, "relay_bad_response", "mc-desk did not return the artifact asked for")
        if version is not None and art["version"] != version:
            raise NeedsError(502, "relay_bad_response", "mc-desk returned a different artifact version")
        return {"artifact": art}

    def artifact_download(self, artifact_id: str, version=None, chat_id: str = "") -> tuple:
        """GET /api/artifacts/{id}/download?version= -> (bytes, mime, filename), capped at 25 MiB.
        Metadata first: an over-cap artifact is a 413 before any byte is relayed; the byte relay
        itself reads at most cap+1 and refuses over-cap bodies whatever the metadata claimed."""
        meta = self.artifact(artifact_id, version, chat_id)["artifact"]
        if meta["size"] > MAX_DOWNLOAD:
            raise NeedsError(413, "too_large", "artifact is over the 25 MiB download cap")
        if not self.configured:
            raise NeedsError(404, "not_configured", "desk relay is not configured")
        version = self._version(version)
        query = {"chat_id": chat_id}
        if version is not None:
            query["version"] = version
        path = f"/api/artifacts/{urllib.parse.quote(artifact_id, safe='')}/download?" + \
            urllib.parse.urlencode(query)
        req = urllib.request.Request(self.url + path, method="GET",
                                     headers={"Authorization": "Bearer " + self._token,
                                              "Accept": "*/*"})
        try:
            with self.opener.open(req, timeout=RUN_TIMEOUT) as r:
                status = r.status
                chunks, total = [], 0
                while total <= MAX_DOWNLOAD:
                    chunk = r.read(min(256 * 1024, MAX_DOWNLOAD + 1 - total))
                    if not chunk:
                        break
                    chunks.append(chunk)
                    total += len(chunk)
                data = b"".join(chunks)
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
        if len(data) > MAX_DOWNLOAD:
            raise NeedsError(413, "too_large", "artifact is over the 25 MiB download cap")
        self.log("claude", f"Artifact {artifact_id} v{meta['version']} downloaded to the phone "
                           f"({len(data)} bytes)")
        return data, meta["mime"], meta["filename"]
