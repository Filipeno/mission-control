#!/usr/bin/env python3
"""Fake mc-pi fixture for Maestro/UIAutomator runs (queue 6j).

Stdlib only, zero AI. Serves just enough of the mc-pi surface for the
Android app to log in and render its shells against synthetic data:
  POST /api/login    -> {"token": "fixture-token"} (any non-empty password)
  GET  /api/health   -> {"ok": true, "fixture": true}
  GET/POST /api/settings -> {"settings": {...}} (stateful merge)
  GET  /api/todos, /api/usage, /api/desk/work, /api/advisor,
       /api/ideas, /api/brainstorm, /api/devicelab -> invented rows (PLACES)
  GET  /api/docs     -> {checklists/docs/plans/skola: []} empty states
  GET  /api/home     -> pc/autosleep/claude/room/lights/pi sections
  GET  /api/folders  -> {projects:[fixture-project, fixture-other],
                         skola:[fixture-school], fresh, has_key}
  GET  /api/desk/chats -> {chats:[pinned, recent, archived]} synthetic rows
  GET  /api/desk/agents -> {kill_switch:false, queue:[1 row], counts, caps}
  GET  /api/needs    -> {items:[approval, question]} synthetic rows (health caps needs)
  GET  /api/palette?q= -> {items:[chat, engine]} synthetic rows, q substring-filtered
  GET  /api/sessions/{id} -> {session, rows:[user, claude], gates, proposals}
  GET  /api/desk/chats/{id}/queue -> {id, state, queue: [2 rows for fixture-recent, else []]}
  POST /api/desk/chats/{id}/queue/{qid} {action: edit|remove|move|send_now} -> confirmed queue (stateful)
  GET  /api/desk/commands?engine= -> {commands:[think, help]} engine-filtered
  GET  /api/desk/chats/{id}/checkpoints -> {id, checkpoints:[2 rows for fixture-pinned, else []], undo_checkpoint_id}
  GET  /api/desk/chats/{id}/checkpoints/{cid}/preview?mode= -> mode-shaped: files=1 file/0 msgs, conversation=0 files/2 msgs, both=both
  GET  /api/artifacts?chat_id= -> {chat_id, artifacts:[md report v2 + text notes for fixture-pinned, else []]}
  GET  /api/artifacts/{id}?chat_id=&version= -> {artifact: metadata for that version}
  GET  /api/artifacts/{id}/download?chat_id=&version= -> raw version-shaped bytes
  POST /api/desk/chats/{id}/fork {at_turn,expect,prompt} -> {id,fork_of,at_turn} (stateful branch row)
  anything else      -> {} with the request logged to stdout, so a flow
                        run shows exactly which endpoints still need shapes.

Never point this at a real network: it accepts any password by design.
Bind stays loopback; the Android emulator reaches the host via 10.0.2.2.

Usage: python fake-pi.py [port]   (default 8780)
"""
import copy
import json
import sys
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse


SETTINGS = {
    "muted": False, "quiet_on": False, "quiet_from": "22:00", "quiet_to": "07:00",
    "kinds": {"claude": True, "sleep": True, "room": True, "system": True, "host": True},
    "digest_on": False, "digest_time": "21:00",
    "wake_on_approve": False, "ideas_audio": False,
}

def _ago(minutes):
    """Chat times are relative: an idle chat older than a day is listed on the Older page."""
    return time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime(time.time() - minutes * 60))

CHATS = [
    {"id": "fixture-pinned", "engine": "claude", "model": "fixture", "effort": "",
     "folder": "D:\\fixture", "title": "Fixture pinned chat", "state": "idle",
     "auto": False, "last_activity": _ago(10),
     "pinned": True, "archived": False},
    {"id": "fixture-recent", "engine": "codex", "model": "fixture", "effort": "",
     "folder": "D:\\fixture", "title": "Fixture recent chat", "state": "idle",
     "auto": False, "last_activity": _ago(60),
     "pinned": False, "archived": False},
    {"id": "fixture-archived", "engine": "claude", "model": "fixture", "effort": "",
     "folder": "D:\\fixture", "title": "Fixture archived chat", "state": "idle",
     "auto": False, "last_activity": _ago(2000),
     "pinned": False, "archived": True},
    # Has a task waiting in the queue (fixture-w2): it moves to "Starts later" and stays a chat.
    {"id": "fixture-later", "engine": "claude", "model": "fixture", "effort": "",
     "folder": "D:\\fixture", "title": "Fixture queued chat", "state": "idle", "context_pct": 12,
     "auto": False, "last_activity": _ago(90),
     "pinned": False, "archived": False},
]

NEEDS = [
    {"id": "approval:fixture-a1", "approval_id": "fixture-a1", "kind": "approval",
     "version": 1, "tool": "Bash", "folder": "D:\\fixture", "chat_id": "fixture-chat-1",
     "chat_title": "Fixture approval chat", "created_at": "2026-12-21T09:00:00Z",
     "informational": False, "source": "mc-desk", "input": "echo fixture-approval",
     "tiers": {"allow": "0", "deny": "0", "deny_text": "0", "always": "0"}},
    {"id": "approval:fixture-q1", "approval_id": "fixture-q1", "kind": "question",
     "version": 1, "tool": "AskUserQuestion", "folder": "D:\\fixture", "chat_id": "fixture-chat-2",
     "chat_title": "Fixture question chat", "created_at": "2026-12-21T09:05:00Z",
     "informational": False, "source": "mc-desk",
     "questions": [{"question": "Fixture question?", "header": "Fixture",
                    "options": [{"label": "Fixture option A", "description": "first"},
                                {"label": "Fixture option B", "description": "second"}],
                    "multiSelect": False}],
     "tiers": {"answer": "0", "other": "0", "skip": "0"}},
]


PALETTE = [
    {"id": "palette:fixture-chat", "kind": "chat", "title": "Fixture palette chat",
     "subtitle": "claude fixture", "tier": "0",
     "action": {"type": "open_chat", "target_id": "fixture-palette",
                "params": {"chat_id": "fixture-palette"}}},
    {"id": "palette:fixture-command", "kind": "command",
     "title": "Fixture palette command",
     "subtitle": "run_command fixture", "tier": "0",
     "action": {"type": "run_command", "target_id": "fixture-pinned",
                "params": {"chat_id": "fixture-pinned",
                           "args_required": "true",
                           "args_hint": "Fixture arguments"}}},
    {"id": "palette:fixture-pick-command", "kind": "command",
     "title": "Fixture palette pick command",
     "subtitle": "run_command pick-chat fixture", "tier": "0",
     "action": {"type": "run_command", "target_id": "fixture-pick",
                "params": {"args_required": "true",
                           "args_hint": "Fixture arguments"}}},
    {"id": "palette:fixture-auto-toggle", "kind": "action",
     "title": "Fixture palette auto toggle",
     "subtitle": "toggle_auto pending-confirm fixture", "tier": "0",
     "action": {"type": "toggle_auto", "target_id": "fixture-pinned",
                "params": {"auto": True, "pending_count": 2}}},
    {"id": "palette:fixture-engine", "kind": "engine", "title": "Fixture palette engine",
     "subtitle": "codex fixture", "tier": "0",
     "action": {"type": "new_chat", "target_id": "codex",
                "params": {"engine": "codex", "model": "fixture"}}},
]


COMMANDS = [
    {"name": "think", "args": "<level>", "description": "Fixture think command",
     "engines": ["claude", "codex"]},
    {"name": "help", "args": "", "description": "Fixture help command",
     "engines": ["claude", "codex", "gemini", "local"]},
]


QUEUE = [
    {"qid": "fixture-queue-1", "text": "Fixture queued first",
     "origin": "phone", "created_at": "2026-12-21T09:10:00Z"},
    {"qid": "fixture-queue-2", "text": "Fixture queued second",
     "origin": "web", "created_at": "2026-12-21T09:11:00Z"},
]


CHECKPOINTS = [
    {"id": "fixture-cp-2", "label": "Fixture checkpoint newest",
     "created_at": "2026-12-21T09:20:00Z", "turn": 3, "message_count": 6,
     "files_changed": 1, "insertions": 4, "deletions": 1,
     "summary": "Fixture newest summary"},
    {"id": "fixture-cp-1", "label": "Fixture checkpoint older",
     "created_at": "2026-12-21T09:15:00Z", "turn": 2, "message_count": 4,
     "files_changed": 1, "insertions": 2, "deletions": 0,
     "summary": "Fixture older summary"},
]


ARTIFACT_BODIES = {
    ("fixture-artifact-report", 1):
        "# Fixture artifact heading one\n\nFixture artifact body version one.\n",
    ("fixture-artifact-report", 2):
        "# Fixture artifact heading two\n\nFixture artifact body version two.\n",
    ("fixture-artifact-notes", 1): "Fixture artifact notes body.\n",
}


def artifact_meta(aid, version=None):
    specs = {
        "fixture-artifact-report": ("Fixture artifact report", "md",
                                    "text/markdown", "fixture-report.md", [1, 2]),
        "fixture-artifact-notes": ("Fixture artifact notes", "text",
                                   "text/plain", "fixture-notes.txt", [1]),
    }
    if aid not in specs:
        return None
    title, kind, mime, filename, versions = specs[aid]
    if version is None:
        version = versions[-1]
    if version not in versions:
        return None
    def size(v):
        return len(ARTIFACT_BODIES[(aid, v)].encode())
    return {"id": aid, "chat_id": "fixture-pinned", "title": title,
            "kind": kind, "mime": mime, "filename": filename,
            "size": size(version), "version": version,
            "versions": [{"version": v, "size": size(v),
                          "created_at": "2026-12-21T09:3%d:00Z" % v,
                          "sha256": ""} for v in versions],
            "network_allowed": False,
            "created_at": "2026-12-21T09:31:00Z",
            "updated_at": "2026-12-21T09:32:00Z"}


SESSION_ROWS = [
    {"role": "user", "at": 1766307600.0, "text": "Fixture user message"},
    {"role": "claude", "at": 1766307660.0, "text": "Fixture assistant reply"},
]


# Invented answers for the Home, Projects, Devices and gear places (GET only).
PLACES = {
    "/api/todos": {"open_count": 2, "done": [], "open": [
        {"id": "fixture-t1", "title": "Plug in the fixture cable", "kind": "hardware",
         "status": "open", "steps": "1. Plug it in", "created": 1766307600, "photos": []},
        {"id": "fixture-t2", "title": "Sign in to the fixture site", "kind": "sign-in",
         "status": "open", "steps": "1. Sign in", "created": 1766304000, "photos": []}]},
    "/api/usage": {"exists": True, "live": True, "pc_online": True,
                   "limits": {"five_hour_pct": 64, "seven_day_pct": 38,
                              "five_hour_resets": time.time() + 7200, "seven_day_resets": time.time() + 200000},
                   "settings": {"opus_block": False, "auto_handoff": True}},
    "/api/desk/work": {"available": True, "paused": False, "accounts": [], "items": [
        {"id": "fixture-w1", "title": "Fixture nightly check", "state": "queued",
         "reason": "Waits for the limit reset", "chat_id": "", "folder": "D:\\fixture"},
        {"id": "fixture-w2", "title": "Fixture follow-up task", "state": "queued",
         "reason": "Waits for its turn", "chat_id": "fixture-later", "folder": "D:\\fixture"}]},
    "/api/desk/engines": {"engines": [{"id": "claude", "label": "Claude", "available": True,
        "models": [{"id": "sonnet", "label": "Sonnet"}], "default_model": "sonnet", "efforts": ["low", "medium"]},
        {"id": "codex", "label": "Codex", "available": True, "models": [], "efforts": []}],
        "folder_roots": ["D:\\fixture"]},
    "/api/extensions": {"ok": True, "promotions": [], "extensions": [{"project": "sample-app", "name": "roblox",
        "tools": [{"name": "roblox.test_publish", "command": "python tools/publish.py --test"}],
        "panels": [{"title": "Test game", "lines": ["publishes to: the private test game only, never the live one"]}],
        "last": [{"tool": "roblox.test_publish", "exit_code": 0, "at": "2026-12-29T10:00:00Z",
                  "output": "Hub: published version 7 to the TEST experience"}]}]},
    "/api/advisor": {"projects": [{"name": "fixture"}, {"name": "sample-app"},
                                  {"name": "sample-game"}, {"name": "sample-site"}],
                     "suggestions": [{"id": "fixture-s1", "project": "sample-app", "kind": "skill",
                                      "title": "Add a build helper",
                                      "reason": "The same steps were typed six times.",
                                      "expected_saving": "about 10 minutes a week",
                                      "status": "open", "can_apply": True}]},
    "/api/ideas": {"ideas": [{"id": "fixture-i1", "kind": "link", "state": "new",
                              "title": "Fixture idea: a shorter list", "url": "https://example.com/a"}],
                   "stats": {"total": 1}},
    "/api/brainstorm": {"sessions": [{"id": "fixture-b1", "title": "Fixture talk",
                                      "stage": "drafting", "entries": 2}]},
}

# /api/devicelab as mc-pi sends it. POST /fixture/phone/<state> switches what the "My phone" row sees.
EMULATOR = {"serial": "emulator-5554", "state": "device", "transport": "emulator", "model": "Test phone"}
MY_PHONE = {"serial": "fixture-phone", "state": "device", "transport": "usb", "model": "Fixture phone"}
PHONE_STATES = {
    "connected": (200, {"killed": False, "devices_known": True, "devices": [MY_PHONE, EMULATOR]}),
    "none": (200, {"killed": False, "devices_known": True, "devices": [EMULATOR]}),
    "unknown": (200, {"killed": False, "devices_known": False, "devices": []}),
    "down": (503, {"error": "mc_offline", "detail": "Fixture: the PC does not answer"}),
}
PHONE = ["connected"]


DOC = {"text": "Fixture first line.\nFixture second line.", "saves": 0}


# ---- scenarios: what the everyday rows look like when they happen. POST /fixture/scenario/<name> picks one,
# POST /fixture/reset puts every mutable thing back (run it before each flow). All of it is invented.
SCENARIO = [""]
# The PC as /api/home reports it: [on now, what it turns into, when]. Wake and Sleep take a few seconds, like the real one.
PC = [True, True, 0.0]
EVENTS = []
BLIND = [False]       # /api/home answers 502: the Pi cannot see the PC


def pc_online():
    if PC[2] and time.time() >= PC[2]:
        PC[0], PC[2] = PC[1], 0.0
    return PC[0]


# "home-none", "home-two", "home-five": the Home tab with that much waiting, working chats and Today lines.
def home_chats():
    def chat(cid, title, state, minutes):
        return dict(START["chats"][1], id=cid, title=title, state=state, last_activity=_ago(minutes), engine="claude")
    working = 2 if SCENARIO[0] != "home-five" else 4
    return [chat("fixture-w%d" % n, "Fixture working chat %d" % n, "working", n) for n in range(1, working + 1)] + \
        [chat("fixture-planchat", "Fixture plan chat", "idle", 4000)]


def home_needs():
    ids = {"home-question": ["a1", "a2"], "home-two": ["a1"], "home-five": ["a1", "a2", "a3"]}.get(SCENARIO[0], [])
    rows = [_need("fixture-" + i, "fixture-chat-" + i, "Fixture chat " + i, 9 - n,
                  input="git push origin fixture-%s && ./fixture-deploy.sh --all --verbose --restart-the-fixture-controller" % i)
            for n, i in enumerate(ids)]
    if SCENARIO[0] == "home-question":
        rows.append({"id": "approval:fixture-q3", "approval_id": "fixture-q3", "kind": "question", "version": 1,
                     "chat_id": "fixture-chat-q3", "chat_title": "Fixture question chat", "created_at": _ago(2),
                     "informational": False, "source": "mc-desk", "tiers": {"answer": "0", "other": "0", "skip": "0"},
                     "questions": [{"question": "Which fixture layout should the settings screen use?", "header": "Layout", "multiSelect": False,
                                    "options": [{"label": "One long list", "description": "Everything on one page"},
                                                {"label": "Grouped cards", "description": "Sections with headers"},
                                                {"label": "Tabs", "description": "One tab per area"}]}]})
    if SCENARIO[0] != "home-none":
        rows.append({"id": "job:fixture-job", "approval_id": "fixture-job", "kind": "job_failed", "subject": "Fixture nightly build",
                     "detail": "Fixture: the build did not finish", "chat_id": "", "chat_title": "", "created_at": _ago(30),
                     "informational": True, "source": "mc-desk"})
    return [r for r in rows if r["approval_id"] not in GONE]


HOME_VIEWS = {
    "/api/desk/work": {"available": True, "paused": False, "items": [],
                       "accounts": [{"id": "main", "own": 0, "cap": 2, "five_hour_pct": 64},
                                    {"id": "claude2", "own": 0, "cap": 2, "five_hour_pct": 12}]},
    "/api/todos": {"open_count": 3, "done": [], "open": [
        {"id": "fixture-t1", "title": "Plug in the fixture cable", "kind": "hardware", "status": "open", "steps": "1. Plug it in",
         "created": 1766307600, "photos": []}]},
    "/api/system": {"problems": ["Vaultwarden backup"]},
}
GONE = set()          # ids answered, dismissed or started in the current scenario
ANSWERS = []          # "<id>=<what>" in the order they arrived; GET /fixture/answers
LONG = [False]
START = {k: copy.deepcopy(v) for k, v in (("chats", CHATS), ("queue", QUEUE), ("settings", SETTINGS), ("doc", DOC))}


def reset(name=""):
    CHATS[:] = copy.deepcopy(START["chats"])
    QUEUE[:] = copy.deepcopy(START["queue"])
    SETTINGS.clear()
    SETTINGS.update(copy.deepcopy(START["settings"]))
    DOC.update(START["doc"])
    PHONE[0] = "connected"
    LONG[0] = False
    GONE.clear()
    del ANSWERS[:]
    SCENARIO[0] = name
    PC[:] = [True, True, 0.0]
    BLIND[0] = False
    if name.startswith("home-"):
        CHATS[:] = home_chats()
    if name == "dead":
        for cid, title in (("fixture-expired", "Fixture expired chat"), ("fixture-stopped", "Fixture stopped chat")):
            CHATS.append(dict(START["chats"][1], id=cid, title=title, last_activity=_ago(20)))


def _need(nid, chat, title, minutes, **more):
    return dict({"id": "approval:" + nid, "approval_id": nid, "kind": "approval", "version": 1, "tool": "Bash",
                 "folder": "D:\\fixture", "chat_id": chat, "chat_title": title, "created_at": _ago(minutes),
                 "informational": False, "source": "mc-desk", "input": "echo " + nid,
                 "tiers": {"allow": "0", "deny": "0", "deny_text": "0", "always": "0"}}, **more)


def scenario_needs():
    if SCENARIO[0].startswith("home-"):
        return home_needs()
    if SCENARIO[0] == "pair":
        rows = [_need("fixture-a1", "fixture-chat-1", "Fixture first chat", 9,
                      input="git push origin fixture-branch && ./fixture-deploy.sh --all --verbose --restart-the-fixture-controller"),
                # the same length, so its Allow lands exactly where the first one was
                _need("fixture-a2", "fixture-chat-2", "Fixture second chat", 5,
                      input="git push origin fixture-second && ./fixture-deploy.sh --all --verbose --restart-the-fixture-controller")]
    elif SCENARIO[0] == "dead":
        rows = [_need("fixture-x1", "fixture-expired", "Fixture expired chat", 30, expired=True),
                {"id": "blocked:fixture-s1", "approval_id": "fixture-s1", "kind": "chat_blocked", "state": "exited",
                 "chat_id": "fixture-stopped", "chat_title": "Fixture stopped chat", "created_at": _ago(25),
                 "informational": True, "source": "mc-desk", "note": "Fixture: the process is gone"}]
    else:
        rows = []
    return [r for r in rows if r["approval_id"] not in GONE]


def scenario_claude():
    out = {"approvals": [], "questions": [], "recent_approvals": [], "helper": True, "pc_online": True}
    if SCENARIO[0] == "dead":
        out["recent_approvals"] = [{"id": "fixture-old", "title": "Fixture withdrawn plan", "type": "plan",
                                    "status": "withdrawn", "closed_at": time.time() - 60}]
    if SCENARIO[0] in ("home-two", "home-five"):
        out["approvals"] = [{"id": "fixture-plan", "title": "Fixture plan: import the old rows", "type": "plan", "session": "Fixture plan chat",
                             "text": "Read the fixture file first, then merge by date.", "options": [], "pictures": 0}]
        if SCENARIO[0] == "home-five":
            out["questions"] = [{"id": "fixture-h1", "helper": "Codex", "question": "Fixture helper question?",
                                 "task": "Fixture task", "state": "open"}]
        out["approvals"] = [a for a in out["approvals"] if a["id"] not in GONE]
        out["questions"] = [q for q in out["questions"] if q["id"] not in GONE]
    if SCENARIO[0] == "hub":
        command = "Write-Output 'fixture admin command'"
        out["approvals"] = [
            {"id": "fixture-admin", "title": "Fixture admin step", "type": "admin", "session": "Fixture admin chat",
             "text": "", "options": ["Run", "Deny"], "pictures": 0,
             "admin": {"pc": "FIXTURE-PC", "challenge": "fixture-challenge", "expiry": int(time.time()) + 900,
                       "timeout": 60, "command": command, "command_bytes": len(command.encode()),
                       "reason": "Fixture reason"}},
            {"id": "fixture-plan", "title": "Fixture plan: move the fixture schedule into the settings screen, keep the old "
             "schedules working and tell the user about it once", "type": "plan", "session": "Fixture plan chat",
             "text": "Fixture plan step one. " * 20, "options": [], "pictures": 0},
        ]
        out["questions"] = [{"id": "fixture-h1", "helper": "Codex", "question": "Fixture helper question?",
                             "task": "Fixture task", "state": "open"}]
        out["approvals"] = [a for a in out["approvals"] if a["id"] not in GONE]
        out["questions"] = [q for q in out["questions"] if q["id"] not in GONE]
    return out


def scenario_live():
    live = {"gates": [], "proposals": [], "fresh": True, "has_key": False}
    if SCENARIO[0] == "gates":
        if "fixture-g1" not in GONE:
            live["gates"] = [{"id": "fixture-g1", "session_id": "fixture-pinned", "session": "Fixture app chat",
                              "summary": "echo fixture-gate", "kind": "permission", "tool": "Bash",
                              "input": {"command": "echo fixture-gate"}, "cwd": "D:\\fixture"}]
        if "fixture-p1" not in GONE:
            live["proposals"] = [{"key": "fixture-p1", "session_id": "fixture-later", "session": "Fixture queued chat",
                                  "title": "Fixture proposed session", "prompt": "Fixture proposal prompt",
                                  "folder": "D:\\fixture", "model": "fixture"}]
    return live


def scenario(handler, method, path, raw):
    """True when the running scenario answered the request."""
    name = SCENARIO[0]
    parts = path.split("/")
    if path.startswith("/fixture/scenario/") and method == "POST":
        reset(parts[3])
    elif path == "/fixture/reset" and method == "POST":
        reset()
    elif path == "/fixture/long" and method == "POST":
        LONG[0] = True
    elif path == "/fixture/answers":
        return handler._send({"answers": ",".join(ANSWERS)}) or True
    elif not name:
        return False
    elif name == "down" and method == "GET" and path in ("/api/claude", "/api/needs", "/api/desk/chats", "/api/sessions"):
        return handler._send({"error": "mc_offline", "detail": "Fixture: the PC does not answer"}, 503) or True
    elif path == "/api/needs" and method == "GET" and (name in ("pair", "dead", "hub", "gates") or name.startswith("home-")):
        rows = scenario_needs()
        return handler._send({"items": rows, "total": len(rows), "badge_total": sum(1 for r in rows if not r.get("informational") and not r.get("expired")) if name.startswith("home-") else len(rows), "needs_seq": 1,
                              "mc_online": pc_online(), "cached": not pc_online(), "truncated": False}) or True
    elif name.startswith("home-") and method == "GET" and not pc_online() and path in ("/api/desk/chats", "/api/desk/work"):
        return handler._send({"error": "mc_offline", "detail": "Fixture: the PC does not answer"}, 503) or True
    elif name.startswith("home-") and method == "GET" and path in HOME_VIEWS:
        return handler._send(HOME_VIEWS[path]) or True
    elif path == "/api/claude" and method == "GET":
        return handler._send(dict(scenario_claude(), pc_online=pc_online())) or True
    elif path == "/api/sessions" and method == "GET":
        return handler._send(scenario_live()) or True
    elif name == "gates" and path == "/api/sessions/fixture-pinned" and method == "GET":
        live = scenario_live()
        return handler._send({"session": {"id": "fixture-pinned", "title": "Fixture app chat", "engine": "claude",
                                          "state": "idle", "kind": "desktop"}, "rows": SESSION_ROWS,
                              "gates": live["gates"], "proposals": [], "fresh": True, "gone": False}) or True
    elif name == "gates" and path == "/api/sessions/fixture-later" and method == "GET":
        live = scenario_live()
        return handler._send({"session": {"id": "fixture-later", "title": "Fixture queued chat", "engine": "claude",
                                          "state": "idle", "kind": "desktop"}, "rows": SESSION_ROWS,
                              "gates": [], "proposals": live["proposals"], "fresh": True, "gone": False}) or True
    elif method == "POST":
        body = json.loads(raw or b"{}")
        if len(parts) == 6 and parts[2] == "needs" and parts[5] == "answer":
            rid, what = parts[4], body.get("decision", "answer")
        elif path == "/api/needs/dismiss":
            rid, what = str(body.get("id", "")).split(":")[-1], "dismiss"
        elif len(parts) == 5 and parts[2] == "approvals":
            rid = parts[3]
            what = body.get("option") or body.get("decision", "")
            if what == "Run" and not body.get("admin_sig"):
                return handler._send({"error": "admin_sig missing"}, 400) or True
        elif len(parts) == 6 and parts[2:4] == ["claude", "questions"]:
            rid, what = parts[4], "answer"
        elif len(parts) == 5 and parts[2] == "gate":
            rid, what = parts[3], body.get("decision", "")
        elif len(parts) == 5 and parts[2] == "proposals":
            rid, what = parts[3], parts[4]
        elif len(parts) == 6 and parts[5] == "queue":
            ANSWERS.append(parts[4] + "=message")
            return handler._send({"id": parts[4], "state": "idle", "queued": False, "queue": []}) or True
        else:
            return False
        ANSWERS.append(rid + "=" + what)
        GONE.add(rid)
    else:
        return False
    return handler._send({"ok": True}) or True


class Handler(BaseHTTPRequestHandler):
    def _send(self, obj, code=200):
        body = json.dumps(obj).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _send_bytes(self, body, mime):
        self.send_response(200)
        self.send_header("Content-Type", mime)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _handle(self, method):
        length = int(self.headers.get("Content-Length") or 0)
        raw = self.rfile.read(length) if length else b""
        print(f"{method} {self.path} {raw[:120]!r}", flush=True)
        if self.path in ("/api/pc/wake", "/api/pc/sleep") and method == "POST":
            ANSWERS.append("pc=" + self.path.rsplit("/", 1)[1])
            PC[0], PC[1], PC[2] = pc_online(), self.path.endswith("wake"), time.time() + 4
            return self._send({"ok": True})
        if self.path == "/fixture/pc/asleep" and method == "POST":
            PC[:] = [False, False, 0.0]
            return self._send({"ok": True})
        if self.path == "/fixture/pc/blind" and method == "POST":
            BLIND[0] = True
            return self._send({"ok": True})
        if self.path == "/fixture/event" and method == "POST":
            EVENTS.append(dict(json.loads(raw), at=time.time()))
            return self._send({"ok": True, "n": len(EVENTS)})
        if scenario(self, method, urlparse(self.path).path, raw):
            return
        if LONG[0] and self.path == "/api/todos":
            todos = copy.deepcopy(PLACES["/api/todos"])
            todos["open"][0]["title"] += " very long name" * 60
            return self._send(todos)
        if self.path == "/api/login" and method == "POST":
            try:
                pw = json.loads(raw or b"{}").get("password", "")
            except ValueError:
                pw = ""
            if not pw:
                return self._send({"error": "password required"}, 400)
            return self._send({"token": "fixture-token"})
        if self.path == "/api/health":
            return self._send({"ok": True, "fixture": True, "caps": ["needs"]})
        if self.path == "/api/settings":
            if method == "POST":
                try:
                    change = json.loads(raw or b"{}")
                except ValueError:
                    change = {}
                for k, v in change.items():
                    if k == "kinds" and isinstance(v, dict):
                        SETTINGS["kinds"].update(v)
                    else:
                        SETTINGS[k] = v
            return self._send({"settings": SETTINGS})
        if urlparse(self.path).path == "/api/events" and method == "GET":
            wait = float((parse_qs(urlparse(self.path).query).get("wait") or ["0"])[0])
            since = int((parse_qs(urlparse(self.path).query).get("since") or ["-1"])[0])
            end = time.time() + min(wait, 20)  # a long poll, like mc-pi; without an answer the app would look elsewhere
            while time.time() < end and len(EVENTS) <= max(since, 0):
                time.sleep(0.5)
            new = EVENTS[since:] if 0 <= since < len(EVENTS) else []
            return self._send({"events": new, "last": len(EVENTS), "needs_seq": 1})
        if self.path == "/api/needs" and method == "GET":
            return self._send({"items": NEEDS, "total": len(NEEDS),
                               "counts": {"approval": 1, "question": 1},
                               "badge_total": len(NEEDS), "needs_seq": 1,
                               "mc_online": True, "cached": False, "truncated": False})
        if urlparse(self.path).path == "/api/palette" and method == "GET":
            q = (parse_qs(urlparse(self.path).query).get("q") or [""])[0].lower()
            items = [i for i in PALETTE
                     if not q or q in i["title"].lower() or q in i["subtitle"].lower()]
            return self._send({"items": items, "query": q})
        if self.path == "/api/palette/run" and method == "POST":
            # AUTO-on with pending approvals: 409 until confirm_pending,
            # like mc-pi/daemon; the cancel flow never confirms.
            try:
                body = json.loads(raw or b"{}")
            except ValueError:
                body = {}
            params = body.get("params") or {}
            if body.get("action") == "toggle_auto" and not params.get("confirm_pending"):
                return self._send(
                    {"error": "auto_pending_confirm",
                     "detail": "Fixture: 2 pending approvals/questions would be answered."},
                    409)
            return self._send({"ok": True, "action": body.get("action", ""),
                               "target_id": body.get("target_id", ""),
                               "detail": "Fixture palette run ok"})
        if self.path == "/api/desk/agents" and method == "GET":
            # Agents overview: kill switch off, one queued fixture
            # row; the kill-cancel flow never confirms a flip.
            return self._send({
                "kill_switch": False,
                "queue": [{"id": "fixture-q1", "agent": "fixture-agent",
                           "title": "Fixture queued job", "state": "queued",
                           "reason": "waiting_for_slot",
                           "reason_detail": "Fixture: waiting for a slot",
                           "created_at": "2026-12-21T09:00:00Z"}],
                "running": [], "sessions": [],
                "counts": {"used_today": 3, "queued": 1, "running": 0},
                "caps": {"daily_cap": 100},
                "generated_at": "2026-12-21T09:05:00Z",
            })
        if self.path == "/api/desk/chats" and method == "GET":
            return self._send({"chats": CHATS})
        path = urlparse(self.path).path
        if path.startswith("/api/sessions/") and method == "GET":
            sid = path.rsplit("/", 1)[-1]
            chat = next((c for c in CHATS if c["id"] == sid), CHATS[0])
            return self._send({
                "session": {"id": chat["id"], "title": chat["title"],
                            "engine": chat["engine"], "model": chat["model"],
                            "state": "idle", "kind": "desktop"},
                "rows": SESSION_ROWS, "gates": [], "proposals": [],
                "fresh": True, "gone": False})
        if path == "/api/desk/commands" and method == "GET":
            engine = (parse_qs(urlparse(self.path).query).get("engine") or [""])[0]
            cmds = [c for c in COMMANDS if not engine or engine in c["engines"]]
            return self._send({"commands": cmds})
        if path.startswith("/api/desk/chats/") and path.endswith("/queue") and method == "GET":
            cid = path.split("/")[4]
            rows = QUEUE if cid == "fixture-recent" else []
            return self._send({"id": cid, "state": "idle", "queue": rows})
        parts = path.split("/")
        if (len(parts) == 7 and parts[1:4] == ["api", "desk", "chats"]
                and parts[5] == "queue" and method == "POST"):
            # Stateful queue action (edit/remove/move/send_now): the
            # confirmed queue replaces the app's optimistic row.
            cid, qid = parts[4], parts[6]
            try:
                body = json.loads(raw or b"{}")
            except ValueError:
                body = {}
            rows = QUEUE if cid == "fixture-recent" else []
            row = next((r for r in rows if r["qid"] == qid), None)
            if row is None:
                return self._send({"error": "unknown qid"}, 404)
            action = body.get("action", "")
            if action == "edit":
                row["text"] = str(body.get("text", "")).strip() or row["text"]
            elif action in ("remove", "send_now"):
                rows.remove(row)
            elif action == "move":
                rows.remove(row)
                rows.insert(max(0, min(int(body.get("to", 0)), len(rows))), row)
            else:
                return self._send({"error": "unknown action"}, 400)
            return self._send({"id": cid, "state": "idle", "queue": rows})
        if (len(parts) == 6 and parts[1:4] == ["api", "desk", "chats"]
                and parts[5] == "auto" and method == "POST"):
            # Stateful AUTO toggle: mutate the fixture row and echo
            # {id,auto} like mc-pi (app re-checks id + state).
            cid = parts[4]
            try:
                body = json.loads(raw or b"{}")
            except ValueError:
                body = {}
            chat = next((c for c in CHATS if c["id"] == cid), None)
            if chat is None:
                return self._send({"error": "unknown chat"}, 404)
            if isinstance(body.get("auto"), bool):
                chat["auto"] = body["auto"]
            return self._send({"id": cid, "auto": chat["auto"]})
        if (len(parts) == 6 and parts[1:4] == ["api", "desk", "chats"]
                and parts[5] == "org" and method == "POST"):
            # Stateful org (pin/archive/rename): mutate the fixture
            # row and echo {id,pinned,archived,title} like mc-pi.
            cid = parts[4]
            try:
                body = json.loads(raw or b"{}")
            except ValueError:
                body = {}
            chat = next((c for c in CHATS if c["id"] == cid), None)
            if chat is None:
                return self._send({"error": "unknown chat"}, 404)
            if isinstance(body.get("pinned"), bool):
                chat["pinned"] = body["pinned"]
            if isinstance(body.get("archived"), bool):
                chat["archived"] = body["archived"]
            if isinstance(body.get("title"), str) and body["title"].strip():
                chat["title"] = body["title"].strip()
            return self._send({"id": cid, "pinned": chat["pinned"],
                               "archived": chat["archived"],
                               "title": chat["title"]})
        if (len(parts) == 6 and parts[1:4] == ["api", "desk", "chats"]
                and parts[5] == "checkpoints" and method == "GET"):
            cid = parts[4]
            rows = CHECKPOINTS if cid == "fixture-pinned" else []
            return self._send({"id": cid, "checkpoints": rows,
                               "undo_checkpoint_id": rows[0]["id"] if rows else ""})
        if (len(parts) == 8 and parts[1:4] == ["api", "desk", "chats"]
                and parts[5] == "checkpoints" and parts[7] == "preview"
                and method == "GET"):
            mode = (parse_qs(urlparse(self.path).query).get("mode") or ["both"])[0]
            if mode not in ("files", "conversation", "both"):
                mode = "both"
            show_files = mode in ("files", "both")
            return self._send({
                "id": parts[4], "checkpoint_id": parts[6], "mode": mode,
                "files": ([{"path": "fixture-checkpoint-file.txt",
                            "action": "restore", "insertions": 4, "deletions": 1}]
                          if show_files else []),
                "files_changed": 1 if show_files else 0,
                "insertions": 4 if show_files else 0,
                "deletions": 1 if show_files else 0,
                "messages_removed": 0 if mode == "files" else 2,
                "summary": "Fixture preview summary"})
        if (len(parts) == 6 and parts[1:4] == ["api", "desk", "chats"]
                and parts[5] == "fork" and method == "POST"):
            # Stateful fork: branch a new fixture chat row and echo
            # {id,fork_of,at_turn} like mc-pi; repeat forks reuse it.
            cid = parts[4]
            try:
                body = json.loads(raw or b"{}")
            except ValueError:
                body = {}
            src = next((c for c in CHATS if c["id"] == cid), None)
            if src is None:
                return self._send({"error": "unknown chat"}, 404)
            if not any(c["id"] == "fixture-fork" for c in CHATS):
                branch = dict(src)
                branch.update({"id": "fixture-fork",
                               "title": "Fixture fork chat",
                               "pinned": False, "archived": False,
                               "last_activity": _ago(5)})
                CHATS.insert(1, branch)
            return self._send({"id": "fixture-fork", "fork_of": cid,
                               "at_turn": int(body.get("at_turn") or 1)})
        if path == "/api/artifacts" and method == "GET":
            cid = (parse_qs(urlparse(self.path).query).get("chat_id") or [""])[0]
            rows = ([artifact_meta("fixture-artifact-report"),
                     artifact_meta("fixture-artifact-notes")]
                    if cid == "fixture-pinned" else [])
            return self._send({"chat_id": cid, "artifacts": rows})
        if (len(parts) in (4, 5) and parts[1:3] == ["api", "artifacts"]
                and method == "GET"):
            query = parse_qs(urlparse(self.path).query)
            cid = (query.get("chat_id") or [""])[0]
            try:
                version = int((query.get("version") or [""])[0])
            except ValueError:
                version = None
            meta = artifact_meta(parts[3], version) if cid == "fixture-pinned" else None
            if meta is None:
                return self._send({"error": "not found"}, 404)
            if len(parts) == 5:
                if parts[4] != "download":
                    return self._send({"error": "not found"}, 404)
                body = ARTIFACT_BODIES[(parts[3], meta["version"])].encode()
                return self._send_bytes(body, meta["mime"])
            return self._send({"artifact": meta})
        if self.path == "/api/docs" and method == "GET":
            # Docs tabs: one made-up doc, the other tabs show their empty states.
            return self._send({"checklists": [], "docs": [
                {"slug": "fixture-doc", "title": "Fixture notes", "updated": 1766307600, "by": "Claude",
                 "open_comments": 0, "unsent": 0, "owner": None}], "plans": [], "skola": []})
        if self.path == "/api/docs/fixture-doc" and method == "GET":
            return self._send({"kind": "doc", "title": "Fixture notes", "updated": 1766307600,
                               "text": DOC["text"], "comments": [],
                               "owner": None, "source_name": "notes.md", "unsent": 0})
        if self.path == "/api/docs/fixture-doc/text" and method == "POST":
            # Every first save fails with 500, the next one is kept (flow 67).
            DOC["saves"] += 1
            if DOC["saves"] % 2:
                return self._send({"error": "fixture save failure"}, 500)
            DOC["text"] = json.loads(raw)["text"]
            return self._send({"ok": True})
        if self.path == "/api/todos/fixture-t1" and method == "GET":
            return self._send(dict(PLACES["/api/todos"]["open"][0], note="", checklist=""))
        if self.path == "/api/sessions/new" and method == "POST":
            mid = json.loads(raw or b"{}").get("mutation_id", "")
            print(f"session start mutation_id={mid!r}", flush=True)
            if not mid:
                return self._send({"error": "mutation_id missing"}, 400)
            time.sleep(3)          # slow enough for a second tap; count these lines in the log
            return self._send({"ok": True, "boss": "Fixture boss", "folder": "D:\\fixture"})
        if self.path == "/api/folders":
            return self._send({
                "projects": ["fixture-project", "fixture-other"],
                "skola": ["fixture-school"],
                "fresh": True, "has_key": False, "has_mkey": False,
            })
        if self.path.startswith("/fixture/phone/") and method == "POST":
            state = self.path.rsplit("/", 1)[1]
            if state not in PHONE_STATES:
                return self._send({"error": "unknown state"}, 400)
            PHONE[0] = state
            return self._send({"ok": True})
        if self.path == "/api/devicelab" and method == "GET":
            code, body = PHONE_STATES[PHONE[0]]
            return self._send(body, code)
        if self.path == "/api/home" and BLIND[0]:
            return self._send({"error": "pc_unreachable"}, 502)
        if self.path == "/api/home":
            # The PC sheet's laptop and Pi tiles; only the home-* scenarios have them.
            extra = {"pi": {"healthy": True, "temp_c": 47, "uptime_s": 380000},
                     "hosts": {"laptop": {"state": "online", "pc_helper": True, "pc_laptop_support": True, "tiers": {}, "pending": {},
                                          "power": {"battery_pct": 82, "on_ac": True}}}} if SCENARIO[0].startswith("home-") else {"pi": {}}
            return self._send(dict(extra, **{
                "pc": {"online": pc_online(), "helper": True},
                "autosleep": {"enabled": False, "idle_min": 30},
                "claude": {}, "room": {}, "lights": {"applied": "off", "want": "off"},
                "recent": [],
            }))
        if method == "GET" and path in PLACES:
            return self._send(PLACES[path])
        return self._send({})

    def do_GET(self):
        self._handle("GET")

    def do_POST(self):
        self._handle("POST")

    def do_PUT(self):
        self._handle("PUT")

    def do_DELETE(self):
        self._handle("DELETE")

    def log_message(self, *args):  # keep stdout to our request lines
        pass


if __name__ == "__main__":
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 8780
    print(f"fake-pi fixture on 127.0.0.1:{port} (emulator: http://10.0.2.2:{port})", flush=True)
    ThreadingHTTPServer(("127.0.0.1", port), Handler).serve_forever()
