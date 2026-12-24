"""Dense variant of the fake mc-pi, for looking at every screen at every size.

fake-pi.py answers many routes with {} so its screens are nearly empty, and a size check on an
empty screen always passes. This one fills Overview, Needs, Chats, Systems, Agents, Offload,
Quota and Usage with long (synthetic, Czech) titles, long folders and every state.
The flows 00-60 keep using fake-pi.py; its rows are not changed here.

Run:  python tools/maestro/fake-pi-dense.py [--port 8780]   (loopback only)
Test switches (loopback GET):
  /fixture/delay?s=6         every POST waits s seconds before it answers
  /fixture/fail?code=400     every needs/approval answer is refused with that code (0 = off)
"""
import importlib.util
import json
import pathlib
import sys
import time
from datetime import datetime, timedelta, timezone
from http.server import ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

_spec = importlib.util.spec_from_file_location("fake_pi", pathlib.Path(__file__).with_name("fake-pi.py"))
base = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(base)

NOW = datetime.now(timezone.utc)
T = time.time()
SWITCH = {"delay": 0.0, "fail": 0}


def ago(minutes):
    return (NOW - timedelta(minutes=minutes)).strftime("%Y-%m-%dT%H:%M:%SZ")


def chat(i, title, engine="claude", model="claude-sonnet-5-6", state="idle", minutes=5, **kw):
    row = {"id": f"dense-{i}", "engine": engine, "model": model, "effort": "low",
           "folder": "D:\\projekty\\velmi-dlouhy-nazev-projektu\\podslozka\\zdrojove-kody",
           "title": title, "state": state, "auto": False, "last_activity": ago(minutes),
           "pinned": False, "archived": False}
    row.update(kw)
    return row


CHATS = [
    chat(1, "Převodovka a skříň: kontrola výkresů před odevzdáním do čtvrtka", state="working", minutes=0,
         pinned=True, auto=True, context_pct=91, queue_count=3),
    chat(2, "Mission Control Android", state="waiting", minutes=2, pinned=True, context_pct=67),
    chat(3, "Nejneobhospodařovávatelnější_soubor_bez_mezer_v_nazvu.kt", state="working", minutes=1,
         context_pct=48, auto=True, host="laptop"),
    chat(4, "Krátký", engine="local", model="qwen36", minutes=14),
    chat(5, "Refactor the approval queue and keep every pending tap across restarts", engine="codex",
         model="gpt-5.4-codex", state="error", minutes=44, context_pct=12),
    chat(6, "Zápisky z hodin: elektrotechnika, strojírenství, čeština", engine="gemini", model="gemini-3-pro",
         minutes=130, queue_count=1),
    chat(7, "Domácí server", minutes=1500, host="laptop"),
    chat(8, "Release notes", minutes=2900, context_pct=30),
    chat(9, "Starý hotový úkol s dlouhým názvem, který už nikdo nepotřebuje", minutes=9000, archived=True),
]

TIERS = {"allow": "0", "deny": "0", "deny_text": "0", "always": "0"}
QTIERS = {"answer": "0", "other": "0", "skip": "0"}


def approval(i, chat_row, minutes, tool="Bash", text="", **kw):
    row = {"id": f"approval:d{i}", "approval_id": f"d{i}", "kind": "approval", "version": 1, "tool": tool,
           "folder": chat_row["folder"], "chat_id": chat_row["id"], "chat_title": chat_row["title"],
           "created_at": ago(minutes), "informational": False, "source": "mc-desk", "input": text,
           "tiers": TIERS, "decidable": True, "expired": False}
    row.update(kw)
    return row


NEEDS = [
    approval(1, CHATS[1], 3, text='{"command":"git push origin android-audit","description":"Push the branch"}'),
    approval(2, CHATS[0], 48, tool="mcp__filesystem__write_file",
             text='{"path":"D:\\\\projekty\\\\velmi-dlouhy-nazev-projektu\\\\vykresy\\\\skrin-prevodovky-rev-07.dxf",'
                  '"content":"' + "x" * 260 + '"}'),
    {"id": "approval:d3", "approval_id": "d3", "kind": "question", "version": 1, "tool": "AskUserQuestion",
     "folder": CHATS[1]["folder"], "chat_id": CHATS[1]["id"], "chat_title": CHATS[1]["title"],
     "created_at": ago(12), "informational": False, "source": "mc-desk", "tiers": QTIERS,
     "decidable": True, "expired": False,
     "questions": [{"question": "Která varianta horní lišty se má použít i v telefonu?", "header": "Horní lišta",
                    "options": [{"label": "Dva úhledné řádky (doporučeno)", "description": "Název, stav a nastavení nahoře, využití a hledání pod tím."},
                                {"label": "Nechat jak je", "description": "Jen název a ozubené kolo."}],
                    "multiSelect": False}]},
    approval(4, CHATS[1], 95, tool="Edit", text='{"file_path":"NeedsScreen.kt"}', decidable=False, expired=True, tiers=None),
    {"id": "job:j1", "kind": "job_failed", "subject": "gemini", "topic": "Přepis hodiny selhal: soubor je prázdný",
     "helper": "gemini", "created_at": ago(200), "informational": True, "decidable": False, "source": "hub"},
]

HOME = {
    "pc": {"online": True, "helper": True, "since": T - 5400, "sleep_pending": False},
    "autosleep": {"enabled": True, "idle_min": 30, "blockers": ["Hraje hudba přes reproduktory v obýváku"]},
    "room": {"fresh": True, "present": True, "last_motion": T - 240},
    "lights": {"applied": "on", "want": "on"},
    "pi": {"healthy": False, "down": ["home-assistant", "vaultwarden", "portainer"], "temp_c": 51.2, "uptime_s": 864000},
    "claude": {"waiting": 2, "sessions": 5, "waiting_titles": ["Převodovka a skříň: kontrola výkresů", "Mission Control Android"]},
    "todos": {"open": 14},
    "hosts": {"laptop": {"state": "online", "status": "online", "service": True, "web": True, "wake_configured": True,
                         "power": {"known": True, "mains": True, "battery_pct": 87}, "last_seen": T - 20}},
    "recent": [{"kind": "done", "at": T - 60 * n, "title": "Dokončeno a připraveno ke kontrole, včetně všech testů a poznámek",
                "body": "Mission Control Android"} for n in (3, 40, 95, 260)],
}

CLAUDE = {
    "helper": True, "pc_online": True, "has_key": True,
    "usage": {
        "claude": {"at": T - 300, "windows": [{"name": "all", "seconds": 18000, "used_pct": 64, "resets_at": T + 7200},
                                              {"name": "all", "seconds": 604800, "used_pct": 38, "resets_at": T + 200000}]},
        "codex": {"at": T - 900, "reset_credits": 2, "windows": [{"name": "", "seconds": 604800, "used_pct": 21, "resets_at": T + 400000}]},
        "gemini": {"at": T - 60, "app_jobs_today": 11, "app_jobs_max": 25, "windows": []},
    },
    "helpers": {"gemini_app": {"daily_cap": 25, "jobs_today": 11}, "perplexity": {"daily_cap": 10, "jobs_today": 10},
                "codex": {"used_percent": 21, "resets_epoch": T + 400000}, "parked": ["gemini#2"]},
    "logs": {"ask.log": {"text": "\n".join(f"2026-12-24 1{n}:00 gemini ok" for n in range(8))}},
    "handoff": "Next step: review the branch.",
    "approvals": [
        {"id": "h1", "type": "plan", "title": "Schválit plán úprav obrazovky Needs", "session": "Mission Control Android",
         "text": "Seskupit žádosti podle chatu, nejstarší nahoře."},
        {"id": "h2", "type": "decision", "title": "Vyber barvu", "session": "AFK Lobby", "options": ["Modrá", "Zelená (doporučeno)", "Červená s dlouhým popisem navíc"], "text": ""},
    ],
    "questions": [{"id": "hq1", "helper": "Gemini", "state": "open", "question": "Mám použít i přílohy z minulého týdne?",
                   "task": "Shrň tři zápisy z hodin a porovnej je s osnovou předmětu pro druhé pololetí školního roku."}],
    "recent_approvals": [],
}

SESSIONS = {
    "fresh": True, "has_key": True, "gate_config": {"auto": "none"}, "sessions": [],
    "gates": [{"id": "g1", "kind": "permission", "tool": "Write", "session_id": "dense-2",
               "summary": "Write D:\\projekty\\mission-control\\docs\\needs-by-chat.md", "session": "Claude Desktop: dokumentace"}],
    "proposals": [],
}

OFFLOAD = {
    "profile": "essential", "offload_mode": "laptop", "decided_host": "laptop",
    "decided_reason": "essential profile: cloud chats run on the laptop while the PC is used for a game",
    "hosts": [
        {"name": "laptop", "online": True, "ram_total_mb": 16384, "ram_free_mb": 5318, "ram_known": True, "chats_total": 25,
         "chats_working": 5, "chats_known": True, "ai_mode": False, "error": ""},
        {"name": "pc", "online": True, "ram_total_mb": 32768, "ram_free_mb": 6348, "ram_known": True, "chats_total": 15,
         "chats_working": 3, "chats_known": True, "ai_mode": True, "error": ""}],
    "ram_freed_mb": 1843, "ram_freed_known": True,
    "services": [
        {"name": "mc-desk daemon", "tier": "essential", "reason": "control plane", "in_gaming": "keep", "in_essential": "keep"},
        {"name": "app bots (gemini/perplexity)", "tier": "pausable", "reason": "browser bots", "in_gaming": "pause", "in_essential": "pause"}],
    "plan_to_seamless": [{"order": 1, "action": "resume_services", "target": "pc", "detail": "resume the paused bots", "status": "planned"}],
    "running_where": {"app bots (gemini/perplexity)": "laptop"},
}

AGENTS = {
    "kill_switch": False,
    "queue": [{"id": f"q{n}", "agent": a, "title": t, "state": "queued", "reason": "waiting_for_slot", "reason_detail": d, "created_at": ago(5 * n)}
              for n, (a, t, d) in enumerate([
                  ("gemini", "Projít zápisy z hodin a vypsat nejasná místa", "Waiting for a free slot: 1 of 1 gemini jobs is running"),
                  ("codex", "Fix the flaky upload test on the laptop runner", "Daily cap reached: 100 of 100")], 1)],
    "running": [{"id": "r1", "agent": "gemini", "title": "Srovnat tři varianty pohonu a doporučit jednu", "state": "running", "started_at": ago(3)}],
    "sessions": [], "counts": {"used_today": 84, "queued": 2, "running": 1, "used_today_by_agent": {"gemini": 44, "codex": 40}},
    "caps": {"daily_cap": 100}, "generated_at": ago(0),
}


def window(name, label, pct, hours):
    return {"provider": "claude", "name": name, "label": label, "used_pct": pct, "reset_at": ago(-60 * hours), "expired": False, "stale": False,
            "source": "usage-claude.json (hub)", "forecast": {"known": True, "burn_pct_per_hour": 4.2, "eta_100_at": ago(-600),
                                                              "projected_pct_at_reset": 83.0, "confidence": "medium", "points": 6, "span_hours": 5.5}}


def agg(engine, model, tok, cost):
    return {"engine": engine, "model": model, "events": 12, "input_tokens": tok, "output_tokens": tok // 4, "cache_read": tok * 4, "cache_creation": 0,
            "total_tokens": tok * 5, "turns": 12, "tool_calls": 40, "cost_usd": cost, "cost_known": cost is not None,
            "cost_label": "estimate, list prices" if cost is not None else "unknown: model not in price table"}


QUOTA = {
    "generated_at": ago(1), "known": True, "stale": False, "ledger_known": True,
    "windows": [window("five_hour", "Claude 5-hour", 72.5, 2), window("seven_day", "Claude weekly", 41, 80)],
    "providers": [{"engine": "claude", "quota_known": True, "quota_label": "provider windows", "source": "usage-claude.json (hub)"},
                  {"engine": "codex", "quota_known": False, "quota_label": "unknown: ledger only, no provider quota source"}],
    "aggregates": {"today": [agg("claude", "claude-sonnet-5-6", 1200000, 12.5), agg("local", "qwen36", 5000, 0.0)],
                   "last_7d": [agg("claude", "claude-opus-5-6", 9200000, 112.5), agg("codex", "gpt-5.4-codex", 800000, None)], "last_30d": []},
    "bots": {"known": True, "daily_cap": 100, "usage_today_by_agent": {"claude": 12, "qwen": 40}, "queued": 2, "running": 1, "sessions": 3, "kill_switch": False},
    "alerts": [{"id": "w1", "kind": "window", "provider": "claude", "window": "five_hour", "threshold": 70, "used_pct": 72.5,
                "message": "Claude 5-hour window at 72%", "since": ago(60), "new": True}],
    "cost_source": "list prices, estimate only", "cost_as_of": "2026-12-18", "retention_days": 180,
    "history": {"generated_at": ago(1), "days": 30, "ledger_known": True, "series": [],
                "totals": [{"date": f"2026-12-{d}", "events": 5, "input_tokens": 1000 * d, "output_tokens": 500, "total_tokens": 9000 * (d % 7 + 1),
                            "turns": 5, "tool_calls": 9} for d in range(10, 25)]},
}

USAGE = {
    "exists": True, "live": True, "pc_online": True, "has_key": True,
    "limits": {"five_hour_pct": 72.0, "seven_day_pct": 41, "five_hour_resets": T + 7200, "seven_day_resets": T + 200000},
    "sessions": [{"id": "u1", "title": "Převodovka a skříň: kontrola výkresů před odevzdáním", "model": "claude-opus-5-6", "context_pct": 46.5, "turns": 88,
                  "opus": True, "flags": ["context_high", "opus"], "suggest": "handoff", "can_message": True, "opus_allowed": False},
                 {"id": "u2", "title": "", "model": "claude-sonnet-5-6", "context_pct": None, "turns": 2, "opus": False, "flags": [], "suggest": "none",
                  "can_message": False, "opus_allowed": True}],
    "settings": {"auto_handoff": True, "ctx_warn_pct": 35, "opus_block": True, "opus_allowed_sessions": [], "limit_warn_5h": 60, "limit_warn_7d": 85},
    "connectors": {"always_on": ["Gmail"], "catalog": [{"name": "Notion", "tools": 52, "group": "docs", "blurb": "pages and databases", "on": False, "heavy": True},
                                                       {"name": "Gmail", "tools": 18, "group": "mail", "blurb": "mail", "on": True, "heavy": False}]},
    "events": [{"at": T - 900, "session": "u1", "kind": "block", "text": "Opus turn blocked"}], "saved_today": {"handoffs": 2, "blocked": 3},
    "change": {"state": "none", "detail": ""},
}

SYSTEM = {
    "pi": {"healthy": False, "temp_c": 51.2, "disk_pct": 71.0, "mem_used_pct": 64, "uptime_s": 864000,
           "services": [{"name": n, "up": u} for n, u in [("mission-control", True), ("home-assistant", False), ("vaultwarden", True), ("portainer", True)]]},
    "pc": {"fresh": True, "disk_free_gb": 8.6, "uptime": 90000}, "tunnel": {"known": True, "ok": True},
    "vault": {"configured": True, "ok": True}, "problems": ["home-assistant neodpovídá už 25 minut"],
    "timeline": [{"at": T - 1500, "text": "home-assistant went down"}],
}

RULES = {"rules": [
    {"id": "r1", "source": "mc-desk", "tool": "Bash", "folder": CHATS[0]["folder"], "created_at": ago(3000), "created_by": "phone", "last_used_at": ago(50), "use_count": 128},
    {"id": "d-2", "source": "desktop", "kind": "appcard", "tool": "mcp__filesystem__write_file", "folder": "D:\\projekty\\mission-control", "created_at": ago(9000),
     "created_by": "phone", "last_used_at": None, "use_count": 0}], "mc_online": True, "cached": False}

TODOS = {"open_count": 14, "done": [], "open": [
    {"id": f"t{n}", "title": t, "kind": "phone-test", "status": "open", "steps": "1. Otevři aplikaci\n2. Klepni na Needs\n3. Zkontroluj, že je vše čitelné", "created": T - 9000 * n,
     "project": "mission-control", "photos": []} for n, t in enumerate(["Vyzkoušet nové seskupení žádostí podle chatu na telefonu", "Přihlásit se na laptopu"], 1)]}

LONG = ("Hotovo. Obrazovka **Needs** teď seskupuje žádosti podle chatu.\n\n- nejstarší skupina je nahoře\n- `NeedsLogic.groups` má testy\n\n"
        "```kotlin\nval groups = NeedsLogic.groups(snapshot.items, wantedId = MainActivity.wantNeedsId.value)\n```\n\nDalší krok: vyzkoušet to na telefonu.")
ROWS = [
    {"role": "user", "at": T - 900, "text": "Seskup žádosti podle chatu a zkontroluj to na všech velikostech."},
    {"role": "thinking", "at": T - 890, "text": "Nejdřív se podívám, jak to dělá web."},
    {"role": "tool", "at": T - 880, "text": "Read NeedsScreen.kt", "detail": "D:\\projekty\\mission-control\\android\\app\\src\\main\\java\\NeedsScreen.kt", "elapsed_ms": 420, "status": "ok"},
    {"role": "claude", "at": T - 700, "text": LONG},
    {"role": "user", "at": T - 120, "text": "Super, a teď ještě tablet."},
    {"role": "tool", "at": T - 60, "text": "Bash gradlew testDebugUnitTest", "running": True, "started_at": T - 60},
]

GET = {"/api/home": HOME, "/api/claude": CLAUDE, "/api/sessions": SESSIONS, "/api/desk/offload": OFFLOAD, "/api/desk/agents": AGENTS,
       "/api/desk/quota": QUOTA, "/api/desk/usage": QUOTA, "/api/usage": USAGE, "/api/system": SYSTEM, "/api/needs/rules": RULES, "/api/todos": TODOS}


class Dense(base.Handler):
    def _handle(self, method):
        url = urlparse(self.path)
        path, query = url.path, parse_qs(url.query)
        if path == "/fixture/delay":
            SWITCH["delay"] = float(query.get("s", ["0"])[0])
            return self._send(SWITCH)
        if path == "/fixture/fail":
            SWITCH["fail"] = int(query.get("code", ["0"])[0])
            return self._send(SWITCH)
        if method == "GET":
            if path in GET:
                return self._send(GET[path])
            if path == "/api/needs":
                live = [i for i in NEEDS if i.get("decidable")]
                return self._send({"items": NEEDS, "total": len(NEEDS), "badge_total": len(live), "needs_seq": len(NEEDS),
                                   "counts": {}, "mc_online": True, "cached": False, "truncated": False})
            if path.startswith("/api/sessions/dense-"):
                c = next((c for c in CHATS if c["id"] == path.rsplit("/", 1)[-1]), CHATS[0])
                return self._send({"session": {"id": c["id"], "title": c["title"], "engine": c["engine"], "model": c["model"], "state": c["state"],
                                               "kind": "desktop", "context_pct": c.get("context_pct"), "cwd": c["folder"]},
                                   "rows": ROWS, "gates": [], "proposals": [], "fresh": True, "gone": False})
            if path == "/api/desk/chats/dense-1/queue":
                return self._send({"id": "dense-1", "state": "working", "queue": base.QUEUE})
        if method == "POST" and path != "/api/login":
            if SWITCH["delay"]:
                time.sleep(SWITCH["delay"])
            answer = path.startswith(("/api/needs/", "/api/approvals/")) and path.endswith("/answer")
            if answer and SWITCH["fail"]:
                self.rfile.read(int(self.headers.get("Content-Length") or 0))
                return self._send({"error": "fixture_refused", "detail": "The fixture refused this answer."}, SWITCH["fail"])
            if answer and path.startswith("/api/needs/"):
                aid = path.split("/")[4]
                NEEDS[:] = [i for i in NEEDS if i.get("approval_id") != aid]
        return super()._handle(method)


if __name__ == "__main__":
    port = int(sys.argv[sys.argv.index("--port") + 1]) if "--port" in sys.argv else 8780
    base.CHATS[:] = CHATS
    print(f"dense fake mc-pi on 127.0.0.1:{port}", flush=True)
    ThreadingHTTPServer(("127.0.0.1", port), Dense).serve_forever()
