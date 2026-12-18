"""Usage view (Pi side): the PC usage guard's snapshot, settings changes, chat actions and "new flag" notifications.

mc-pc posts a snapshot of ``D:\\ai-hub\\state\\usage-guard.json`` to /api/pc/usage every ~30 s (every ~5 s while the app
shows the screen, see ``watching()``). The Pi keeps the last one, shapes it for the app (``view``) and watches it for NEW
flags. The phone can:

* change settings (auto-handoff, context warn %, block Opus, limit warn %): no fingerprint, like the Local AI auto-mode;
  queued for mc-pc, which rewrites only those keys of the guard file (pc/mc_usage.py);
* "allow Opus" / "block Opus" for one chat: the same settings route (the allowed-sessions list);
* hand off / switch to Sonnet / turn a connector on or off: a "Mission Control: ..." message typed into the chosen Claude
  Desktop session (the same path as a message from the Claude tab), no fingerprint, like every message (Filip 2026-12-18)
  (signed string "usage|<action>|<session id>|<connector>").
Times arrive as unix seconds (mc_usage.py converts ISO text on the PC: this Pi runs Python 3.10).
"""
import re
import secrets
import threading
import time
from datetime import datetime

ACTIONS = ("handoff", "switch_model", "allow_opus", "block_opus", "connector_on", "connector_off")
MESSAGE_ACTIONS = ("handoff", "switch_model", "connector_on", "connector_off")
SETTING_KEYS = ("auto_handoff", "ctx_warn_pct", "opus_block", "limit_warn_5h", "limit_warn_7d")
SID_OK = re.compile(r"^[A-Za-z0-9_-]{8,64}$")
SNAP_FRESH = 120            # a snapshot older than this = "PC not reporting"
WATCH_TTL = 20              # the app counts as watching this long after its last GET
NOTIFY_GAP = 30 * 60        # at most one notification per (chat, flag) in this time
HEAVY_TOOLS = 40            # a connector with more tools than this is marked heavy
EVENT_FRESH = 600           # an event older than this is never notified (a restart must not replay history)
SETTINGS_TTL = 120          # a settings change the PC never answers is shown as failed after this
DEFAULTS = {"auto_handoff": False, "ctx_warn_pct": 40, "opus_block": False, "opus_allowed_sessions": [],
            "limit_warn_5h": 70, "limit_warn_7d": 80}
FLAG_TEXT = {"context_high": "context is high", "opus": "is running on Opus", "limit_high": "is near a usage limit"}


def _num(v):
    return float(v) if isinstance(v, (int, float)) and not isinstance(v, bool) and v == v else None


def _text(v, n):
    return "" if v is None else str(v)[:n]


def _pct(v, lo=1):
    n = _num(v)
    return int(round(n)) if n is not None and lo <= n <= 100 else None


def clean_settings(s):
    out = dict(DEFAULTS)
    out["opus_allowed_sessions"] = []
    if not isinstance(s, dict):
        return out
    for k in ("auto_handoff", "opus_block"):
        if isinstance(s.get(k), bool):
            out[k] = s[k]
    for k in ("ctx_warn_pct", "limit_warn_5h", "limit_warn_7d"):
        if _pct(s.get(k)) is not None:
            out[k] = _pct(s.get(k))
    if isinstance(s.get("opus_allowed_sessions"), list):
        out["opus_allowed_sessions"] = [str(x)[:80] for x in s["opus_allowed_sessions"] if isinstance(x, str)][:100]
    return out


def clean_snapshot(d):
    """Shape the PC's snapshot; None when it is not an object. ``exists`` false = the guard file is not there."""
    if not isinstance(d, dict):
        return None
    if d.get("exists") is not True:
        return {"exists": False, "detail": _text(d.get("detail"), 120)}
    lim = d.get("limits") if isinstance(d.get("limits"), dict) else {}
    sessions = []
    for s in (d.get("sessions") if isinstance(d.get("sessions"), list) else [])[:60]:
        if isinstance(s, dict) and isinstance(s.get("id"), str) and SID_OK.match(s["id"]):
            sessions.append({
                "id": s["id"], "title": _text(s.get("title"), 120), "cwd": _text(s.get("cwd"), 200), "model": _text(s.get("model"), 60),
                "context_pct": _num(s.get("context_pct")), "turns": int(_num(s.get("turns")) or 0), "opus": s.get("opus") is True,
                "flags": [str(f)[:20] for f in (s.get("flags") if isinstance(s.get("flags"), list) else [])[:6]],
                "suggest": s.get("suggest") if s.get("suggest") in ("handoff", "switch_model") else "none",
                "updated": _num(s.get("updated")),
            })
    conn = d.get("connectors") if isinstance(d.get("connectors"), dict) else {}
    catalog = []
    for c in (conn.get("catalog") if isinstance(conn.get("catalog"), list) else [])[:80]:
        if isinstance(c, dict) and isinstance(c.get("name"), str) and 0 < len(c["name"]) <= 60 and "\n" not in c["name"]:
            catalog.append({"name": c["name"], "id": _text(c.get("id"), 80), "tools": int(_num(c.get("tools")) or 0),
                            "group": _text(c.get("group"), 30), "blurb": _text(c.get("blurb"), 160), "default_on": c.get("default_on") is True})
    events = []
    for e in (d.get("events") if isinstance(d.get("events"), list) else [])[-60:]:
        if isinstance(e, dict) and _num(e.get("at")):
            events.append({"at": float(e["at"]), "session": _text(e.get("session"), 80),
                           "kind": e.get("kind") if e.get("kind") in ("warn", "block", "handoff", "connector") else "warn",
                           "text": _text(e.get("text"), 200)})
    return {
        "exists": True, "updated": _num(d.get("updated")),
        "limits": {"five_hour_pct": _num(lim.get("five_hour_pct")), "seven_day_pct": _num(lim.get("seven_day_pct")),
                   "five_hour_resets": _num(lim.get("five_hour_resets")), "seven_day_resets": _num(lim.get("seven_day_resets"))},
        "sessions": sessions, "settings": clean_settings(d.get("settings")),
        "connectors": {"always_on": [x[:60] for x in (conn.get("always_on") if isinstance(conn.get("always_on"), list) else [])[:80]
                                     if isinstance(x, str)], "catalog": catalog},
        "events": events,
    }


ID_OK = re.compile(r"^[A-Za-z0-9_.:-]{1,80}$")
SWITCH_LOG_MAX = 30


def clean_switches(d):
    """mc-desk's per-chat tool switches -> {"chats": [...], "log": [...]}; None when it is not an object.

    chats: [{id, title, servers: [{name, blurb, tools, default_on, permanent, lease_ends (unix s or None)}]}]
    log:   newest last, [{at, who, chat, server, action, lease_min, permanent}]
    """
    if not isinstance(d, dict):
        return None
    chats = []
    for c in (d.get("chats") if isinstance(d.get("chats"), list) else [])[:60]:
        if not (isinstance(c, dict) and isinstance(c.get("id"), str) and ID_OK.match(c["id"])):
            continue
        servers = []
        for x in (c.get("servers") if isinstance(c.get("servers"), list) else [])[:40]:
            if isinstance(x, dict) and isinstance(x.get("name"), str) and ID_OK.match(x["name"]):
                servers.append({"name": x["name"], "blurb": _text(x.get("blurb"), 160), "tools": int(_num(x.get("tools")) or 0),
                                "default_on": x.get("default_on") is True, "permanent": x.get("permanent") is not False,
                                "lease_ends": _num(x.get("lease_ends"))})
        chats.append({"id": c["id"], "title": _text(c.get("title"), 120), "servers": servers})
    log = []
    for e in (d.get("log") if isinstance(d.get("log"), list) else [])[-SWITCH_LOG_MAX:]:
        if isinstance(e, dict) and _num(e.get("at")):
            log.append({"at": float(e["at"]), "who": _text(e.get("who"), 40), "chat": _text(e.get("chat"), 80),
                        "server": _text(e.get("server"), 60), "action": _text(e.get("action"), 12),
                        "lease_min": int(_num(e.get("lease_min")) or 0), "permanent": e.get("permanent") is True})
    return {"chats": chats, "log": log}


def clean_patch(d):
    """Settings change from the app -> the patch for mc-pc (ValueError when bad). Only the known settings."""
    if not isinstance(d, dict):
        raise ValueError("bad settings")
    out = {}
    for k, v in d.items():
        if k in ("auto_handoff", "opus_block"):
            if not isinstance(v, bool):
                raise ValueError(f"{k} must be true or false")
            out[k] = v
        elif k in ("ctx_warn_pct", "limit_warn_5h", "limit_warn_7d"):
            if _pct(v) is None:
                raise ValueError(f"{k} must be 1-100")
            out[k] = _pct(v)
        else:
            raise ValueError(f"unknown setting: {str(k)[:30]}")
    if not out:
        raise ValueError("nothing to change")
    return out


def day_start(now):
    t = datetime.fromtimestamp(now)
    return t.replace(hour=0, minute=0, second=0, microsecond=0).timestamp()


def saved_today(events, now):
    """Count of hand-offs and blocked Opus turns since local midnight, from the guard's own event feed."""
    t0 = day_start(now)
    mine = [e for e in events if e["at"] >= t0]
    return {"handoffs": sum(1 for e in mine if e["kind"] == "handoff"), "blocked": sum(1 for e in mine if e["kind"] == "block")}


class UsageHub:
    def __init__(self, load_json, save_json, deliver, claude, sessions, log=None, clock=time.time):
        self.load, self.save, self.deliver, self.claude, self.sessions = load_json, save_json, deliver, claude, sessions
        self.log = log or (lambda kind, text: None)
        self.clock = clock
        self.lock = threading.Lock()
        self.snap, self.snap_at = None, 0.0
        self.switches, self.switches_at = None, 0.0                                  # mc-desk's per-chat tool switches
        self.switch_change = {"state": "none", "at": None, "detail": "", "key": None}
        self.watch_at = 0.0
        self.change = {"state": "none", "at": None, "detail": "", "key": None}      # the last settings change
        st = load_json("usage-notified.json", {})
        self.last = {str(k): float(v) for k, v in (st.get("last") or {}).items() if isinstance(v, (int, float))}
        self.active = set(str(x) for x in (st.get("active") or []))
        self.seen = [str(x) for x in (st.get("seen") or [])][-200:]                  # event keys already looked at

    # ------------------------------------------------------------ from the PC
    def on_snapshot(self, d):
        sw = clean_switches(d.get("switches")) if isinstance(d, dict) else None
        if sw is not None:
            with self.lock:
                self.switches, self.switches_at = sw, self.clock()
        s = clean_snapshot(d)
        if s is None:
            return
        with self.lock:
            self.snap, self.snap_at = s, self.clock()
        if s["exists"]:
            self._notify(s)

    def on_result(self, d):
        key = str((d or {}).get("key") or "")
        if key.startswith("switch-off-"):
            with self.lock:
                if self.switch_change["key"] == key:
                    self.switch_change.update(state="done" if d.get("ok") is True else "failed",
                                              detail=str(d.get("detail") or "")[:200], at=self.clock())
            return
        if not key.startswith("usage-set-"):
            return
        ok = d.get("ok") is True
        with self.lock:
            if self.change["key"] == key:
                self.change.update(state="done" if ok else "failed", detail=str(d.get("detail") or "")[:200], at=self.clock())

    def watching(self):
        with self.lock:
            return self.clock() - self.watch_at < WATCH_TTL

    # ------------------------------------------------------------ notifications
    def _flags(self, s, now):
        """{key: (title, body, chat id)} of every flag that is on now. Keys: "<chat id>|<flag>" or "_|limit_5h"."""
        out = {}
        st, lim = s["settings"], s["limits"]
        for x in s["sessions"]:
            title = x["title"] or "Claude chat"
            for f in x["flags"]:
                if f in FLAG_TEXT:
                    body = f"{title} {FLAG_TEXT[f]}" + (f" ({x['context_pct']:.0f}%)" if f == "context_high" and x["context_pct"] is not None else "")
                    out[f"{x['id']}|{f}"] = ("Claude usage", body + (": hand it off" if x["suggest"] == "handoff" else ""), x["id"])
        for k, name, thr in (("five_hour_pct", "limit_5h", st["limit_warn_5h"]), ("seven_day_pct", "limit_7d", st["limit_warn_7d"])):
            p = lim.get(k)
            if p is not None and p >= thr:
                out[f"_|{name}"] = ("Claude limit", f"{'5-hour' if name == 'limit_5h' else 'Weekly'} limit at {p:.0f}%", "")
        for e in s["events"]:
            ek = f"{e['at']:.0f}|{e['session']}|{e['kind']}"
            if e["kind"] == "block" and ek not in self.seen and now - e["at"] <= EVENT_FRESH:
                title = next((x["title"] for x in s["sessions"] if x["id"] == e["session"]), "") or "a chat"
                out[f"{e['session']}|block"] = ("Opus turn blocked", f"{title}: {e['text']}"[:200], e["session"])
        return out

    def _notify(self, s):
        now = self.clock()
        with self.lock:
            flags = self._flags(s, now)
            fresh = []
            for key, (title, body, sid) in flags.items():
                if key not in self.active and now - self.last.get(key, 0) >= NOTIFY_GAP:
                    fresh.append((key, title, body))
                    self.last[key] = now
            self.active = set(flags)
            for e in s["events"]:
                ek = f"{e['at']:.0f}|{e['session']}|{e['kind']}"
                if ek not in self.seen:
                    self.seen.append(ek)
            self.seen = self.seen[-200:]
            self.last = {k: t for k, t in self.last.items() if now - t < 86400}
            self.save("usage-notified.json", {"last": self.last, "active": sorted(self.active), "seen": self.seen})
        for key, title, body in fresh[:5]:
            self.deliver({"at": now, "kind": "usage-warn", "cat": "system", "title": title, "body": body,
                          "group": "usage:" + key, "quiet": False, "actions": [], "tab": 5})
            self.log("usage", f"{title}: {body}")

    # ------------------------------------------------------------ for the app
    def view(self):
        with self.lock:
            self.watch_at = self.clock()
            now = self.clock()
            s = self.snap
            ch = dict(self.change)
            if ch["state"] == "requested" and now - float(ch["at"] or 0) > SETTINGS_TTL:
                ch.update(state="failed", detail="PC did not answer in time")
        live = s is not None and now - self.snap_at < SNAP_FRESH
        if s is None or not s["exists"]:
            return {"exists": False, "live": live, "detail": (s or {}).get("detail", ""), "age_s": now - self.snap_at if s else None,
                    "change": ch, "limits": None, "sessions": [], "settings": clean_settings(None), "connectors": {"always_on": [], "catalog": []},
                    "events": [], "saved_today": {"handoffs": 0, "blocked": 0}}
        live_ids = {x["id"] for x in s["sessions"] if self.sessions.find_live(x["id"])}
        on = set(s["connectors"]["always_on"])
        catalog = [dict(c, on=c["name"] in on, heavy=c["tools"] > HEAVY_TOOLS) for c in s["connectors"]["catalog"]]
        allowed = set(s["settings"]["opus_allowed_sessions"])
        sess = [dict(x, can_message=x["id"] in live_ids, opus_allowed=x["id"] in allowed) for x in s["sessions"]]
        return {"exists": True, "live": live, "age_s": now - self.snap_at, "updated": s["updated"], "change": ch,
                "limits": s["limits"], "sessions": sess, "settings": s["settings"],
                "connectors": {"always_on": s["connectors"]["always_on"], "catalog": catalog, "heavy_tools": HEAVY_TOOLS},
                "events": list(reversed(s["events"]))[:40], "saved_today": saved_today(s["events"], now)}

    def switches_view(self):
        """For GET /api/switches. Counts as the app watching, so the PC reports fast while the screen is open."""
        with self.lock:
            self.watch_at = self.clock()
            now = self.clock()
            sw, ch = self.switches, dict(self.switch_change)
            age = now - self.switches_at if sw is not None else None
        if ch["state"] == "requested" and now - float(ch["at"] or 0) > SETTINGS_TTL:
            ch.update(state="failed", detail="PC did not answer in time")
        sw = sw or {"chats": [], "log": []}
        return {"known": age is not None, "live": age is not None and age < SNAP_FRESH, "age_s": age, "change": ch,
                "chats": sw["chats"], "log": list(reversed(sw["log"]))}

    def request_switch_off(self, d):
        """Phone Off button: queue a force-off of one tool server for one chat for mc-desk (no fingerprint: it only
        takes a tool away, like the settings changes). The server must be on for that chat in the last report."""
        if not isinstance(d, dict):
            raise ValueError("bad request")
        chat, server = str(d.get("chat") or ""), str(d.get("server") or "")
        if not ID_OK.match(chat) or not ID_OK.match(server):
            raise ValueError("bad chat or server")
        with self.lock:
            sw = self.switches
            c = next((x for x in (sw or {"chats": []})["chats"] if x["id"] == chat), None)
            if c is None:
                raise LookupError("This chat has no tool switches on any more")
            if not any(x["name"] == server for x in c["servers"]):
                raise LookupError("This tool server is not on for that chat any more")
            c["servers"] = [x for x in c["servers"] if x["name"] != server]       # shown as off at once
            sw["chats"] = [x for x in sw["chats"] if x["servers"]]
            key = "switch-off-" + secrets.token_hex(4)
            self.switch_change = {"state": "requested", "at": self.clock(), "detail": "", "key": key}
        self.claude.enqueue({"key": key, "kind": "switch-off", "id": chat, "name": server, "at": self.clock()})
        self.log("usage", f"tool {server} switched off for a chat from the phone")
        return {"ok": True, "key": key}

    def request_settings(self, d):
        """Queue a settings change for mc-pc; the app's view shows it at once (the PC's next snapshot confirms)."""
        patch = clean_patch(d)
        self._queue(patch)
        return {"ok": True}

    def _queue(self, patch):
        key = "usage-set-" + secrets.token_hex(4)
        with self.lock:
            if self.snap is None or not self.snap.get("exists"):
                raise LookupError("The usage guard has not reported yet (is the PC on?)")
            now = self.clock()
            for k, v in patch.items():
                if k in SETTING_KEYS:
                    self.snap["settings"][k] = v
                elif k == "opus_allowed_add":
                    self.snap["settings"]["opus_allowed_sessions"] = sorted(set(self.snap["settings"]["opus_allowed_sessions"]) | set(v))
                elif k == "opus_allowed_remove":
                    self.snap["settings"]["opus_allowed_sessions"] = [x for x in self.snap["settings"]["opus_allowed_sessions"] if x not in v]
            self.change = {"state": "requested", "at": now, "detail": "", "key": key}
        self.claude.enqueue({"key": key, "kind": "usage-settings", "patch": patch, "at": self.clock()})

    def action_message(self, action, session, connector=""):
        """The text typed into the chat for a message action. Raises ValueError for anything not on the lists."""
        if action not in MESSAGE_ACTIONS:
            raise ValueError("bad action")
        if action == "handoff":
            return "Mission Control: run the handoff skill now. (Sent from the Usage view on my phone.)"
        if action == "switch_model":
            return "Mission Control: switch this chat to Sonnet low (model sonnet, effort low), then carry on. (Sent from the Usage view on my phone.)"
        return f"Mission Control: turn {'on' if action == 'connector_on' else 'off'} connector {connector} for this chat. (Sent from the Usage view on my phone.)"

    def signed_string(self, action, session, connector=""):
        return f"usage|{action}|{session}|{connector}"

    def request_action(self, token_hash, d):
        if not isinstance(d, dict):
            raise ValueError("bad request")
        action, sid, conn = str(d.get("action") or ""), str(d.get("session") or ""), str(d.get("connector") or "")
        if action not in ACTIONS:
            raise ValueError("bad action")
        with self.lock:
            s = self.snap
        if s is None or not s.get("exists"):
            raise LookupError("The usage guard has not reported yet (is the PC on?)")
        if not any(x["id"] == sid for x in s["sessions"]):
            raise LookupError("This chat is not in the guard's list any more")
        if action in ("connector_on", "connector_off"):
            if not any(c["name"] == conn for c in s["connectors"]["catalog"]):
                raise ValueError("unknown connector")
        elif conn:
            raise ValueError("this action takes no connector")
        if action in ("allow_opus", "block_opus"):
            self._queue({"opus_allowed_add" if action == "allow_opus" else "opus_allowed_remove": [sid]})
            self.log("usage", f"Opus {'allowed' if action == 'allow_opus' else 'blocked'} for a chat from the phone")
            return {"ok": True, "action": action}
        text = self.action_message(action, sid, conn)
        live = self.sessions.find_live(sid)
        if not live:
            raise LookupError("This chat is not a running Claude Desktop session on the PC (so the phone cannot type into it)")
        self.claude.verify(token_hash, f"{self.signed_string(action, sid, conn)}|{int(d.get('ts') or 0)}", str(d.get("sig", "")),
                           int(d.get("ts") or 0), tier="0")   # everyday: no fingerprint (Filip 2026-12-18)
        r = self.sessions.type_text(live["id"], text, "usage")
        self.log("usage", f"{action}{' ' + conn if conn else ''} sent to a chat from the phone")
        return {"ok": True, "action": action, "key": r.get("key")}
