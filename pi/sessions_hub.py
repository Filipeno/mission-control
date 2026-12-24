"""Live Claude sessions on the Pi (Claude tab v2): list, activity of the open session, phone-gate requests,
"start a new session" proposals, and Filip's signed answers and messages for the PC helper.

mc-pc posts a snapshot every ~5 s (POST /api/pc/sessions). Activity rows of the session open on the phone
are kept in memory only (never written to disk). Everything Filip sends is signed with the phone's
fingerprint-locked key (same key and check as approvals) and queued for mc-pc in ClaudeHub's PC inbox.
Signed strings:
  gate answer    "gate|<gid>|<decision>|<payload>|<ts>"      decision: allow | deny | answer
  message        "msg|<sessionId>|<text>|<ts>"
  start proposal "start|<key>|<ts>"
  gate settings  "gate-config|<auto>|<enabled 0/1>|<ts>"
  doc start      "docstart|<doc slug>|<ts>"   (types a request into the boss session, which starts a session for a doc)
App cards (stage 11a-1): the Claude desktop app's own approval cards come in the snapshot as gates of kind "appcard"
(id "ac-<request id>"). Allow needs the signature like every gate; Deny is accepted unsigned (one tap), only as deny.
"Always" (a rule for tool + folder, signed as "gate|<gid>|allow||always") is allowed here since 2026-12-15: needs_hub.DesktopRules. mc-pc clicks the card and reports clicked / refused / "waiting for unlock" (held up to 8 h).
Tiers (tiers.py): everyday actions need no fingerprint (Filip 2026-12-18) - approvals, messages and
session starts are all "0". Only the auto-approve change (gate-config) stays H.
"""
import json
import ntpath
import posixpath
import re
import secrets
import threading
import time

import tiers
from needs_hub import DesktopRules, first_question

SID_RE = re.compile(r"^[0-9a-f-]{36}$")
GID_RE = re.compile(r"^(?:[0-9]{8}-[0-9]{6}-[0-9a-f]{4}|ac-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})$")
CARD_PREFIX = "ac-"
SHOT_MAX = 12           # card screenshots kept in memory (never written to disk)
SHOT_GRACE = 60         # a screenshot may arrive a moment before the snapshot that lists its card
KEY_RE = re.compile(r"^(task_[0-9a-f]{6,}|offer-[A-Za-z0-9_-]{4,20})$")
WATCH_TTL = 30          # mc-pc sends activity of the open session while the phone asked within this time
SHOT_BYTES = 300 * 1024   # a card screenshot is a small JPEG
FRESH = 30              # a snapshot older than this = PC helper not reporting
AUTO = ("none", "readonly")
# The boss session: the main Claude Desktop session of Filip's AI team. A side session (one a boss started for a
# single job) runs in a project folder, so only a session whose folder is exactly one of these counts.
BOSS_DIRS = ("d:\\projekty", "d:\\ai-hub")


class SessionsHub:
    def __init__(self, claude, load_json, save_json, deliver):
        self.claude = claude                        # ClaudeHub: signature keys + PC inbox queue
        self.load, self.save, self.deliver = load_json, save_json, deliver
        self.lock = threading.Lock()
        self.snap = {"sessions": [], "gates": [], "proposals": [], "at": 0}
        self.rows = {}                              # sessionId -> {"rows": [...], "at": t}
        self.watch_id, self.watch_at = "", 0.0
        self.results = {}                           # queue key -> {"ok", "detail", "at", "sid", "text", "kind"}
        self.seen = dict.fromkeys(self.load("sessions-seen.json", []))     # gate ids / proposal keys already notified, oldest first
        self.hidden = dict.fromkeys(self.load("proposals-hidden.json", []))
        self.config = self.load("gate-config.json", {"auto": "readonly", "enabled": True})
        self.card_answers = {}                      # app card gate id -> queue key of Filip's answer (its result = card status)
        self.card_shots = {}                        # gate id -> (jpeg bytes or b"" when the PC was locked, at); any gate kind (11e)
        self.rules = DesktopRules(load_json, save_json)   # "Always" rules for these gates: tool + folder, until revoked
        self.auto_gates = {}                        # gate id -> rule id it was auto-allowed by (kept for the view)
        self.log = lambda kind, text: None          # set by AppState to the System log

    # ------------------------------------------------------------ from mc-pc

    def on_snapshot(self, d: dict) -> None:
        sessions = [_clean_session(s) for s in _latest(d.get("sessions") or [], 60)]
        gates = [_clean_gate(g) for g in (d.get("gates") or [])[:20] if isinstance(g, dict) and GID_RE.match(str(g.get("id", "")))]
        ids = [g["id"] for g in gates]
        gates = [g for g in gates if ids.count(g["id"]) == 1]      # a duplicated id is never shown or answered
        props = [_clean_prop(p) for p in (d.get("proposals") or [])[:30] if isinstance(p, dict) and KEY_RE.match(str(p.get("key", "")))]
        titles = {s["id"]: s["title"] for s in sessions}
        notify, auto, queue = [], [], []
        with self.lock:
            for g in gates:
                g["tier"] = tiers.allow_tier(g)
                g["session"] = titles.get(g.get("session_id")) or g.get("card_title") or "Claude"
                if g["id"] not in self.seen:
                    self.seen[g["id"]] = None
                    if g.get("informational"):
                        continue                  # its signed card sends the notification
                    rule = self._auto_rule(g)
                    if rule:
                        self.auto_gates[g["id"]] = rule["id"]
                        auto.append((g, rule))
                        queue.append(self._auto_item(g))
                    else:
                        notify.append(("gate", g))
                if g["id"] in self.auto_gates:
                    g["auto"] = self.auto_gates[g["id"]]
            self.auto_gates = {k: v for k, v in self.auto_gates.items() if k in {x["id"] for x in gates}}
            for p in props:
                if p["key"] not in self.seen and p["key"] not in self.hidden:
                    self.seen[p["key"]] = None
                    notify.append(("proposal", p))
            self.snap = {"sessions": sessions, "gates": gates, "proposals": props, "at": time.time()}
            live = {g["id"] for g in gates}          # a screenshot lives only as long as its card (answered / expired = gone)
            for k in [k for k, v in self.card_shots.items() if k not in live and time.time() - v[1] > SHOT_GRACE]:
                del self.card_shots[k]
            w = d.get("watch")
            if isinstance(w, dict) and SID_RE.match(str(w.get("id", ""))):
                self.rows[w["id"]] = {"rows": [_clean_row(r) for r in (w.get("rows") or [])[-120:] if isinstance(r, dict)],
                                      "at": time.time(), "gone": bool(w.get("gone"))}
            for k in [k for k, v in self.rows.items() if time.time() - v["at"] > 600]:
                del self.rows[k]                    # nothing about a chat stays on the Pi for long
            if notify:
                for k in [*ids, *(p["key"] for p in props)]:     # what is still open is never the one that is forgotten
                    if k in self.seen:
                        del self.seen[k]
                        self.seen[k] = None
                self.seen = dict.fromkeys(list(self.seen)[-500:])
                self.save("sessions-seen.json", list(self.seen))
        for item in queue:
            self.claude.enqueue(item)
        for g, rule in auto:
            self.rules.touch(rule["id"])
            self.log("approval", f"Auto-allowed by always-rule {rule['id']}: {g['tool']} in {rule['folder']}")
            self.deliver({"at": time.time(), "kind": "claude-auto", "cat": "claude", "title": f"{g['session']}: auto-allowed",
                          "body": g["summary"][:200], "group": f"auto:{g['id']}", "quiet": True, "actions": [],
                          "sid": g.get("session_id", ""), "gate": g["id"], "rule": rule["id"]})
        for kind, x in notify:
            if kind == "gate":
                if x["kind"] == "question":
                    title, body = f"{x['session']} asks", (first_question(x["input"].get("questions")) or "a question")[:200]
                elif x["kind"] == "plan":
                    title, body = f"{x['session']}: plan ready", "Tap to read the plan, comment and approve or reject it."
                elif x["kind"] == "appcard":
                    title, body = f"{x['session']}: app card waiting", x["summary"][:200]
                else:
                    title, body = f"{x['session']} needs permission", x["summary"][:200]
            else:
                title, body = f"{x['session']} proposes a session", x["title"]
            ev = {"at": time.time(), "kind": "claude-" + kind, "cat": "claude", "title": title, "body": body,
                  "group": f"{kind}:{x.get('id') or x.get('key')}", "quiet": False, "actions": [],
                  "sid": x.get("session_id", "")}
            if kind == "gate":
                ev.update(gate=x["id"], gkind=x["kind"], summary=x["summary"][:200], tier=x["tier"])
                if x["kind"] == "plan" and x.get("doc"):
                    ev.update(doc=x["doc"], tab=2, sid="")          # the tap opens the plan in the Docs tab
            self.deliver(ev)

    def on_result(self, d: dict) -> None:
        key = str(d.get("key", ""))[:40]
        with self.lock:
            r = self.results.get(key)
            if r is None:
                return
            ok = d.get("ok")
            r.update(ok=ok if isinstance(ok, bool) else None, detail=str(d.get("detail", ""))[:200], at=time.time())

    def pc_watch(self) -> str:
        with self.lock:
            return self.watch_id if time.time() - self.watch_at < WATCH_TTL else ""

    # ------------------------------------------------------------ for the app

    def list_view(self) -> dict:
        with self.lock:
            s = self.snap
            return {"sessions": s["sessions"], "gates": [self._card_extras(_gate_brief(g)) for g in s["gates"]],
                    "proposals": [p for p in s["proposals"] if p["key"] not in self.hidden],
                    "at": s["at"], "fresh": time.time() - s["at"] < FRESH, "gate_config": dict(self.config)}

    def session_view(self, sid: str) -> dict:
        if sid.startswith(CARD_PREFIX) and GID_RE.match(sid):      # an app card whose session is not in the live list
            g = self.card_gate(sid)
            return {"session": None, "rows": [], "rows_at": None, "gone": False, "gates": [g] if g else [], "proposals": [],
                    "outbox": [], "fresh": time.time() - self.snap["at"] < FRESH}
        if not SID_RE.match(sid):
            raise ValueError("bad session id")
        with self.lock:
            self.watch_id, self.watch_at = sid, time.time()
            s = next((x for x in self.snap["sessions"] if x["id"] == sid), None)
            rows = self.rows.get(sid) or {}
            outbox = sorted(({"key": k, **{f: v[f] for f in ("ok", "detail", "at", "text", "kind")}}
                             for k, v in self.results.items() if v.get("sid") == sid), key=lambda r: -r["at"])[:5]
            return {"session": s, "rows": rows.get("rows", []), "rows_at": rows.get("at"), "gone": rows.get("gone", False),
                    "gates": [self._card_extras(dict(g)) for g in self.snap["gates"] if g.get("session_id") == sid],
                    "proposals": [p for p in self.snap["proposals"] if p["session_id"] == sid and p["key"] not in self.hidden],
                    "outbox": outbox, "fresh": time.time() - self.snap["at"] < FRESH}

    def answer_gate(self, token_hash: str, gid: str, d: dict) -> dict:
        decision = str(d.get("decision", ""))
        payload = str(d.get("payload") or "")[:8000]
        if decision not in ("allow", "deny", "answer") or not GID_RE.match(gid):
            raise ValueError("bad answer")
        if gid.startswith(CARD_PREFIX):
            return self._answer_card(token_hash, gid, decision, payload, d)
        always = d.get("always") is True
        with self.lock:
            peek = next((x for x in self.snap["gates"] if x["id"] == gid), None)
        if not peek:
            raise LookupError("this request is no longer open (answered at the PC?)")
        if peek.get("informational"):
            raise ValueError("answer this on its card in Needs")
        if always:
            self._check_always(peek, decision, payload)
            # Always (a rule for this tool + folder) is bound into the signed text; no fingerprint (tiers.py).
            self._verify(token_hash, f"gate|{gid}|allow|{payload}|always", d, "0")
        else:
            # No approval answer needs a fingerprint (tiers.py, Filip 2026-12-17).
            self._verify(token_hash, f"gate|{gid}|{decision}|{payload}", d, tiers.answer_tier(peek, decision, payload))
        with self.lock:
            g = next((x for x in self.snap["gates"] if x["id"] == gid), None)
            if not g:
                raise LookupError("this request is no longer open (answered at the PC?)")
            item = {"key": secrets.token_hex(8), "kind": "gate", "id": gid, "decision": decision, "at": time.time()}
            if decision == "answer":
                if g["kind"] != "question":
                    raise ValueError("not a question")
                try:
                    answers = json.loads(payload)
                except ValueError:
                    raise ValueError("bad answers")
                if not isinstance(answers, dict) or not answers:
                    raise ValueError("bad answers")
                item["answers"] = {str(k)[:500]: str(v)[:2000] for k, v in list(answers.items())[:8]}
            else:
                item["text"] = payload[:6000]              # a rejected plan carries Filip's line comments
            self.results[item["key"]] = {"ok": None, "detail": "sent to the PC", "at": time.time(),
                                         "sid": g.get("session_id"), "text": decision, "kind": "gate"}
            self._trim_results()
        self.claude.enqueue(item)
        out = {"ok": True, "key": item["key"]}
        if always:
            out["rule"] = self._make_rule(peek)
        return out

    def _answer_card(self, token_hash: str, gid: str, decision: str, payload: str, d: dict) -> dict:
        """An app card: Allow and Deny are one tap, no fingerprint (a signature, if sent, must still be valid)."""
        if decision not in ("allow", "deny") or payload:
            raise ValueError("an app card takes only Allow or Deny")
        always = d.get("always") is True
        peek = None
        if always:
            with self.lock:
                peek = next((x for x in self.snap["gates"] if x["id"] == gid), None)
            if not peek:
                raise LookupError("this card is no longer open (answered at the PC?)")
            self._check_always(peek, decision, payload)
            self._verify(token_hash, f"gate|{gid}|allow||always", d, "0")
        else:
            self._verify(token_hash, f"gate|{gid}|{decision}|", d, "0")
        with self.lock:
            g = next((x for x in self.snap["gates"] if x["id"] == gid), None)
            if not g or g.get("kind") != "appcard":
                raise LookupError("this card is no longer open (answered at the PC?)")
            if not g.get("answerable"):
                raise ValueError("this kind of app card can only be answered at the PC")
            prev = self.results.get(self.card_answers.get(gid, ""))
            if prev and prev.get("ok") is not False:
                raise LookupError("this card was already answered from the phone")
            item = {"key": secrets.token_hex(8), "kind": "appcard", "id": gid, "card": g["card"], "decision": decision,
                    "title": g.get("card_title", ""), "tool": g["tool"], "at": time.time()}
            self.results[item["key"]] = {"ok": None, "detail": "sent to the PC", "at": time.time(),
                                         "sid": g.get("session_id"), "text": decision, "kind": "appcard", "gid": gid}
            self.card_answers[gid] = item["key"]
            self._trim_results()
        self.claude.enqueue(item)
        out = {"ok": True, "key": item["key"]}
        if always:
            out["rule"] = self._make_rule(peek)
        return out

    def card_answer(self, gid: str):
        """Status of Filip's answer to an app card: {decision, ok, detail, at} or None. Call with the lock held."""
        r = self.results.get(self.card_answers.get(gid, ""))
        return {"decision": r["text"], "ok": r["ok"], "detail": r["detail"], "at": r["at"]} if r else None

    def save_card_shot(self, gid: str, data: bytes, locked: bool = False) -> None:
        """A PC screenshot for a card (any gate kind). locked=True: the PC was locked, no picture was taken."""
        if not GID_RE.match(gid):
            raise ValueError("bad card id")
        if locked:
            data = b""
        elif data[:2] != bytes((255, 216)) or len(data) > SHOT_BYTES:
            raise ValueError("not a JPEG (or too big)")
        with self.lock:
            self.card_shots[gid] = (data, time.time())
            for k in sorted(self.card_shots, key=lambda k: self.card_shots[k][1])[:-SHOT_MAX]:
                del self.card_shots[k]

    def card_shot(self, gid: str):
        with self.lock:
            x = self.card_shots.get(gid)
            return x[0] if x and x[0] else None

    def widget_session(self, pin: str = "") :
        """The session the home-screen widget shows: the pinned one, else one that asks, else the latest. None when none."""
        with self.lock:
            sess, gates = self.snap["sessions"], self.snap["gates"]
            if not sess or time.time() - self.snap["at"] > FRESH:
                return None
            asking = {g["session_id"] for g in gates}
            pick = next((s for s in sess if pin and s["id"] == pin), None)
            pinned = pick is not None
            if pick is None:
                pick = next((s for s in sorted(sess, key=lambda s: -s["updated"]) if s["id"] in asking), None)                     or max(sess, key=lambda s: s["updated"])
            g = next((g for g in gates if g.get("session_id") == pick["id"] and g["kind"] in ("permission", "appcard")
                      and not g.get("informational")), None)
            q = next((g for g in gates if g.get("session_id") == pick["id"]), None)
            state = "waiting" if q else pick["state"]
            return {"id": pick["id"], "title": pick["title"], "last": pick["last"], "state": state, "pinned": pinned,
                    "updated": pick["updated"],
                    "gate": {"id": g["id"], "kind": g["kind"], "summary": g["summary"][:120], "tier": g.get("tier", "0")} if g else None,
                    "asks": ({"kind": q["kind"], "summary": q["summary"][:120]} if q and not g else None)}

    def send_message(self, token_hash: str, sid: str, d: dict) -> dict:
        text = str(d.get("text") or "").strip()[:4000]
        if not SID_RE.match(sid) or not text:
            raise ValueError("empty message")
        self._verify(token_hash, f"msg|{sid}|{text}", d, tiers.message_tier())
        return self._type(sid, text, "message")

    def find_live(self, uid: str):
        """The running Claude Desktop session (local, typeable) that a PC-side id names: its session id, its "local_..." id
        or that id without the prefix (the usage guard may use any of them). None when it is not running / not typeable."""
        uid = str(uid or "")
        if not uid:
            return None
        with self.lock:
            fresh = time.time() - self.snap["at"] < FRESH
            for s in self.snap["sessions"] if fresh else []:
                if s["kind"] == "desktop" and s["local"] and uid in (s["id"], s["local"], s["local"].removeprefix("local_")):
                    return dict(s)
        return None

    def type_text(self, sid: str, text: str, kind: str = "message") -> dict:
        """Types [text] into a running session. The caller has already checked the phone's signature."""
        return self._type(sid, text[:4000], kind)

    def start_proposal(self, token_hash: str, key: str, d: dict) -> dict:
        if not KEY_RE.match(key) or key.startswith("offer-"):
            raise ValueError("this card can only be answered in Claude Desktop or the Claude app")
        self._verify(token_hash, f"start|{key}", d, tiers.message_tier())
        with self.lock:
            p = next((x for x in self.snap["proposals"] if x["key"] == key), None)
        if not p:
            raise LookupError("this proposal is gone (started or withdrawn)")
        text = f'Start the proposed session "{p["title"]}" (proposal {key}). (Sent from Mission Control on my phone.)'
        r = self._type(p["session_id"], text, "start")
        with self.lock:
            self.hidden[key] = None
            self.save("proposals-hidden.json", list(self.hidden)[-300:])
        return r

    def hide_proposal(self, key: str) -> None:
        with self.lock:
            self.hidden[key] = None
            self.save("proposals-hidden.json", list(self.hidden)[-300:])

    def set_config(self, token_hash: str, d: dict) -> dict:
        auto, enabled = str(d.get("auto", "")), bool(d.get("enabled", True))
        if auto not in AUTO:
            raise ValueError("bad auto setting")
        self._verify(token_hash, f"gate-config|{auto}|{int(enabled)}", d, tiers.gate_config_tier())
        with self.lock:
            self.config = {"auto": auto, "enabled": enabled}
            self.save("gate-config.json", self.config)
        self.claude.enqueue({"key": secrets.token_hex(8), "kind": "gate-config", "auto": auto, "enabled": enabled, "at": time.time()})
        return dict(self.config)

    def sessions_snapshot(self) -> tuple:
        """(live sessions, snapshot is fresh)"""
        with self.lock:
            return list(self.snap["sessions"]), time.time() - self.snap["at"] < FRESH

    def gate_for_doc(self, doc: str):
        """The open plan request that belongs to this plan Doc, if any."""
        with self.lock:
            g = next((x for x in self.snap["gates"] if x.get("kind") == "plan" and x.get("doc") == doc), None)
            return {"id": g["id"], "session_id": g.get("session_id", ""), "session": g.get("session", ""), "created": g.get("created", 0),
                    "kind": "plan", "tier": g.get("tier", "0")} if g else None

    def gate_docs(self) -> set:
        with self.lock:
            return {g["doc"] for g in self.snap["gates"] if g.get("kind") == "plan" and g.get("doc")}

    def boss_session(self):
        """The most recently active main Desktop session in D:\\projekty or D:\\ai-hub (see BOSS_DIRS), or None."""
        with self.lock:
            if time.time() - self.snap["at"] >= FRESH:
                return None
            c = [x for x in self.snap["sessions"] if x["kind"] == "desktop" and x["local"] and x["cwd"].lower().rstrip("\\/") in BOSS_DIRS]
            return max(c, key=lambda x: x["updated"], default=None)

    def start_from_doc(self, token_hash: str, slug: str, text: str, d: dict) -> dict:
        """Types a request into the boss session: it starts a session for this doc (Filip's answer 6)."""
        self._verify(token_hash, f"docstart|{slug}", d, tiers.message_tier())
        b = self.boss_session()
        if not b:
            raise LookupError("No main Claude Desktop session is open in D:\\projekty or D:\\ai-hub (or the PC is not reporting). Open one and try again.")
        r = self._type(b["id"], text, "start")
        r["boss"] = b["title"]
        return r

    def type_to_boss(self, text: str, kind: str = "start", token_hash: str = "", msg: str = "", d: dict = None,
                     tier: str = "H") -> dict:
        """Stage 11c: types [text] into the boss session. With [msg] the phone's signature over it is checked first."""
        if msg:
            self._verify(token_hash, msg, d or {}, tier)
        b = self.boss_session()
        if not b:
            raise LookupError("No main Claude Desktop session is open in D:\\projekty or D:\\ai-hub (or the PC is not reporting). Open one and try again.")
        r = self._type(b["id"], text, kind)
        r["boss"] = b["title"]
        return r

    # ------------------------------------------------------------ helpers

    def _type(self, sid: str, text: str, kind: str) -> dict:
        with self.lock:
            s = next((x for x in self.snap["sessions"] if x["id"] == sid), None)
            if not s:
                raise LookupError("session not running")
            if s["kind"] != "desktop" or not s["local"]:
                raise ValueError("only Claude Desktop sessions can get messages from the phone; use the Claude app")
            item = {"key": secrets.token_hex(8), "kind": "message", "local": s["local"], "title": s["title"],
                    "sid": sid, "text": text, "at": time.time()}
            self.results[item["key"]] = {"ok": None, "detail": "sent to the PC", "at": time.time(), "sid": sid,
                                         "text": text[:300], "kind": kind}
            self._trim_results()
        self.claude.enqueue(item)
        return {"ok": True, "key": item["key"]}

    def card_gate(self, gid: str):
        """One gate with its full input (an app card whose PC session is not in the live list has no session view)."""
        with self.lock:
            g = next((x for x in self.snap["gates"] if x["id"] == gid), None)
            return self._card_extras(dict(g)) if g else None

    def _check_always(self, g: dict, decision: str, payload: str) -> None:
        """Always is a plain Allow of a permission request or an app card, with a known folder, never AskUserQuestion / ExitPlanMode."""
        if decision != "allow" or payload:
            raise ValueError("always needs a plain Allow")
        if not self._can_always(g):
            raise ValueError(f"always-allow is not available for this request ({g.get('tool') or 'unknown tool'}): "
                             "it needs an answer every time, or its project folder is unknown")

    @staticmethod
    def _can_always(g: dict) -> bool:
        return g.get("kind") in ("permission", "appcard") and bool(g.get("tool")) and not tiers.always_refused(g.get("tool")) \
            and not g.get("truncated") and bool(g.get("cwd")) and not g.get("cwd_truncated") \
            and (g.get("kind") != "appcard" or bool(g.get("answerable")))

    def _make_rule(self, g: dict) -> dict:
        r = self.rules.add(g["tool"], g.get("cwd", ""), "phone", g["kind"])
        self.log("approval", f"Always-allow rule created from the phone: {g['tool']} in {r['folder']}")
        return r

    def _auto_rule(self, g: dict):
        """The desktop rule that auto-allows this new gate, or None (then the gate asks). A rule is tool + the session's own
        folder: it covers routine use of the tool there, not everything.
        - A shell command (SHELL_TOOLS) or a session start / mode change (MODE_TOOLS) is auto-allowed only when its real
          input is known (an app card needs input_found), not truncated, and its per-input tier is not H. A shell rule
          covers the session's cwd only, never a path the command mentions.
        - A tool that takes a file path (file_path / path / notebook_path) is auto-allowed only when the normalised
          target is inside the rule folder (no '..' escape)."""
        if not self._can_always(g):
            return None
        tool, inp = g["tool"], (g.get("input") if isinstance(g.get("input"), dict) else {})
        is_card = g["kind"] == "appcard"
        if tool in tiers.SHELL_TOOLS or tool in tiers.MODE_TOOLS:
            if is_card and (not g.get("input_found") or not inp):
                return None
            probe = dict(g, kind="permission", input=inp)           # judge the input's risk, not the fingerprint tier (0)
            if tool in tiers.SHELL_TOOLS and not str(inp.get("command") or "").strip():
                return None
            if tiers.risk_tier(probe) == "H":
                return None
        elif is_card and tool in PATH_TOOLS and not g.get("input_found"):
            return None
        if not _paths_inside(inp, g.get("cwd", "")):
            return None
        return self.rules.match(tool, g.get("cwd", ""), g["kind"])   # same kind only: appcard vs session tool gate

    def _auto_item(self, g: dict) -> dict:
        """The queue item for mc-pc that answers [g] with Allow (like answer_gate / _answer_card, without a signature)."""
        if g["kind"] == "appcard":
            item = {"key": secrets.token_hex(8), "kind": "appcard", "id": g["id"], "card": g["card"], "decision": "allow",
                    "title": g.get("card_title", ""), "tool": g["tool"], "at": time.time()}
            self.card_answers[g["id"]] = item["key"]
        else:
            item = {"key": secrets.token_hex(8), "kind": "gate", "id": g["id"], "decision": "allow", "at": time.time(), "text": ""}
        self.results[item["key"]] = {"ok": None, "detail": "auto-allowed by an always-rule", "at": time.time(),
                                     "sid": g.get("session_id"), "text": "allow", "kind": item["kind"], "gid": g["id"]}
        self._trim_results()
        return item

    def _card_extras(self, g: dict) -> dict:
        g["can_always"] = self._can_always(g)
        if g.get("kind") == "appcard":
            g["answer"] = self.card_answer(g["id"])
        sh = self.card_shots.get(g["id"])
        g["has_shot"] = bool(sh and sh[0])
        g["shot_locked"] = bool(sh and not sh[0])
        return g

    def _verify(self, token_hash: str, msg: str, d: dict, tier: str = "H") -> None:
        self.claude.verify(token_hash, f"{msg}|{int(d.get('ts') or 0)}", str(d.get("sig", "")), int(d.get("ts") or 0), tier=tier)

    def _trim_results(self) -> None:
        for k in sorted(self.results, key=lambda k: self.results[k]["at"])[:-50]:
            del self.results[k]


PATH_KEYS = ("file_path", "path", "notebook_path")
PATH_TOOLS = {"Edit", "Write", "MultiEdit", "Read", "NotebookEdit"}


def _paths_inside(inp: dict, cwd: str) -> bool:
    """True when every path the input names (file_path / path / notebook_path) normalises to a place inside [cwd].
    Windows paths compare case-insensitively; a relative path is taken relative to [cwd]; any '..' that escapes fails."""
    win = bool(re.match(r"^(?:[A-Za-z]:|\\\\|//)", cwd)) or "\\" in cwd
    mod = ntpath if win else posixpath
    sep = "\\" if win else "/"
    def norm(x):
        x = x.replace("/", "\\") if win else x
        n = mod.normpath(x)
        return n.lower() if win else n
    base = norm(cwd)
    for k in PATH_KEYS:
        if k not in inp:
            continue
        v = inp[k]
        if not isinstance(v, str) or not v.strip():
            return False
        t = norm(v if mod.isabs(v.replace("/", "\\") if win else v) else mod.join(cwd.replace("/", "\\") if win else cwd, v))
        if t != base and not t.startswith(base.rstrip(sep) + sep):
            return False
    return True


def _s(v, n):
    return str(v or "")[:n]


def _num(v, lo, hi):
    """A finite JSON number in [lo, hi], else None. bool is not a number; NaN/inf fail the range."""
    return float(v) if isinstance(v, (int, float)) and not isinstance(v, bool) and lo <= v <= hi else None


def _clean_session(s: dict) -> dict:
    p = s.get("pending") if isinstance(s.get("pending"), dict) else None
    out = {"id": _s(s.get("id"), 40), "local": _s(s.get("local"), 60), "title": _s(s.get("title"), 100),
            "cwd": _s(s.get("cwd"), 200), "state": _s(s.get("state"), 10), "waiting_for": _s(s.get("waiting_for"), 40),
            "kind": _s(s.get("kind"), 10), "rc": bool(s.get("rc")), "rc_id": _s(s.get("rc_id"), 80),
            "updated": float(s.get("updated") or 0) if _num(s.get("updated"), 0, 253402300799) is not None else 0.0,
            "last": _s(s.get("last"), 200), "last_role": _s(s.get("last_role"), 10),
            "pending": p if p and len(json.dumps(p)) <= 6000 else ({"type": p.get("type")} if p else None)}
    # Round 6h session overlay (mc-desk chats): model / context % / agent for the phone header.
    # Absent on old daemons and on Claude Desktop sessions: the keys are then absent, never invented.
    if _s(s.get("model"), 128):
        out["model"] = _s(s.get("model"), 128)
    agent = _s(s.get("agent"), 60) or _s(s.get("engine"), 60)
    if agent:
        out["agent"] = agent
        out["engine"] = _s(s.get("engine"), 60) or agent
    pct = _num(s.get("context_pct"), 0, 100)
    if pct is not None:
        out["context_pct"] = int(round(pct))
    return out


def _latest(raw: list, cap: int) -> list:
    """The `cap` most recently used sessions, in the order sent: mc-desk appends its own and the laptop's chats
    last, so cutting from the end would drop them."""
    rows = [s for s in raw if isinstance(s, dict)]
    if len(rows) <= cap:
        return rows
    keep = sorted(range(len(rows)), key=lambda i: _num(rows[i].get("updated"), 0, 253402300799) or 0, reverse=True)[:cap]
    return [rows[i] for i in sorted(keep)]


def _clean_gate(g: dict) -> dict:
    inp = g.get("input") if isinstance(g.get("input"), dict) else {}
    raw = json.dumps(inp, ensure_ascii=False)
    return {"id": g["id"], "kind": _s(g.get("kind"), 12), "tool": _s(g.get("tool"), 80), "input": inp if len(raw) <= 40000 else {},
            "truncated": bool(g.get("truncated")) or len(raw) > 40000, "session_id": _s(g.get("session_id"), 40),
            "cwd": _s(g.get("cwd"), 200), "cwd_truncated": len(str(g.get("cwd") or "")) > 200,
            "agent": _s(g.get("agent"), 60), "created": float(g.get("created") or 0),
            "doc": _s(g.get("doc"), 70), "summary": _summary(_s(g.get("tool"), 80), inp), **_card_fields(g),
            # A notice only (mc-desk's elevated-command row): the signed card in Needs answers it.
            **({"informational": True} if g.get("informational") is True else {})}


def _card_fields(g: dict) -> dict:
    """Extra fields of an app card gate. The kind is "appcard" exactly when the id says so (a hook request can't pose as one)."""
    if not str(g["id"]).startswith(CARD_PREFIX):
        return {"kind": _s(g.get("kind"), 12) if g.get("kind") != "appcard" else "permission"}
    card = str(g["id"])[len(CARD_PREFIX):]
    return {"kind": "appcard", "card": card, "card_title": _s(g.get("card_title"), 100), "local": _s(g.get("local"), 60),
            "answerable": bool(g.get("answerable")), "input_found": bool(g.get("input_found"))}


def _gate_brief(g: dict) -> dict:
    return {k: g[k] for k in ("id", "kind", "tool", "session_id", "session", "summary", "created", "doc", "card_title", "answerable", "tier",
                                         "cwd", "truncated", "cwd_truncated", "auto",
                                         "informational") if k in g}


def _summary(tool: str, inp: dict) -> str:
    if tool in ("Bash", "PowerShell"):
        return _s(inp.get("description") or inp.get("command"), 300)
    if inp.get("file_path"):
        return re.split(r"[\\/]", str(inp.get("file_path")))[-1][:200]
    if tool == "AskUserQuestion":
        return first_question(inp.get("questions"))[:300]
    if tool == "mcp__ccd_session__start_session" and (inp.get("title") or inp.get("prompt")):
        return "Start session: " + _s(inp.get("title") or inp.get("prompt"), 280)
    if tool == "ExitPlanMode":
        return "Plan: " + _s(inp.get("plan"), 280)
    return re.sub(r"^mcp__.+?__", "", tool)


def _clean_prop(p: dict) -> dict:
    return {"key": _s(p.get("key"), 40), "session_id": _s(p.get("session_id"), 40), "session": _s(p.get("session"), 100),
            "title": _s(p.get("title"), 120), "prompt": _s(p.get("prompt"), 6000), "folder": _s(p.get("folder"), 200),
            "model": _s(p.get("model"), 40), "context": _s(p.get("context"), 10), "offer": bool(p.get("offer")),
            "at": float(p.get("at") or 0)}


ROW_ROLES = ("user", "claude", "tool", "thinking", "note", "permission")


def _clean_row(r: dict) -> dict:
    """One watch row, whitelisted (round 6h): roles user/claude/tool/thinking/note (anything else
    reads as a note, its text kept); tool rows carry detail (command/input, cap 2000), result
    (output tail, cap 2000), started_at (unix s), elapsed_ms, running and status/exit; thinking
    text caps at 2000, other text at 4000. Turn-footer numbers (context_pct / gen_tok_s) pass
    when a row carries them. Every new field is optional: an old daemon/Pi row cleans to exactly
    the old shape, and a wrong-typed value is dropped, never coerced."""
    role = _s(r.get("role"), 12)
    if role not in ROW_ROLES:
        role = "note"
    at = _num(r.get("at"), 0, 253402300799)
    out = {"role": role, "text": _s(r.get("text"), 20000 if role == "thinking" else 60000 if role in ("claude", "user") else 4000),
           "at": at if at is not None else 0.0}
    if r.get("result"):
        out["result"] = _s(r.get("result"), 2000)
    if r.get("detail"):
        out["detail"] = _s(r.get("detail"), 2000)
    if r.get("tool"):
        out["tool"] = _s(r.get("tool"), 80)
    if r.get("error"):
        out["error"] = True
    started = _num(r.get("started_at"), 0, 253402300799)
    if started:
        out["started_at"] = started
    elapsed = _num(r.get("elapsed_ms"), 0, 7 * 24 * 3600 * 1000)
    if elapsed is not None:
        out["elapsed_ms"] = int(elapsed)
    if isinstance(r.get("running"), bool):
        out["running"] = r["running"]
    if _s(r.get("status"), 40):
        out["status"] = _s(r.get("status"), 40)
    exit_code = r.get("exit")
    if isinstance(exit_code, int) and not isinstance(exit_code, bool) and -100000 <= exit_code <= 100000:
        out["exit"] = exit_code
    pct = _num(r.get("context_pct"), 0, 100)
    if pct is not None:
        out["context_pct"] = int(round(pct))
    tok_s = _num(r.get("gen_tok_s"), 0, 100000)
    if tok_s:
        out["gen_tok_s"] = tok_s
    return out
