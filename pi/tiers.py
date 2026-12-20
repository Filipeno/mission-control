"""How strongly an answer from the phone must be confirmed.

Filip's decision 2026-12-18 (round 6j): remove the fingerprint, leave it
for really important stuff only. Tier "0" (no fingerprint) for ALL
everyday phone actions: approval answers (already "0" since 2026-12-17),
a new mc-desk chat, a new session in any permission mode, loading a local
model / pc-mode, arming AND disarming per-chat AUTO, messages typed into a
session, queued messages (add/edit/send_now/move/remove, slash commands in
the text included - /auto on, /model, /clear are everyday now), starting a
proposal/doc/skola session, usage-guard actions, laptop host actions
(wake/open/mode/clip), and applying an offload profile (seamless/essential/
gaming, dry-run preview + confirm in the app). The app bearer token still gates every route, and a
signature, if sent, must still be valid.

Tier "H" (a fingerprint every time) is kept ONLY for the really important:
key/device registration (claude_hub.register_key replacing/vouching a key),
gate-config (sessions_hub.set_config: changing what auto-approves) and the
bots kill switch (desk_hub.set_kill_switch: pausing/resuming every bot).
Unknown or malformed actions stay "H" fail-closed.

Tiers:
  "0"  no fingerprint (a signature, if sent, must still be valid)
  "M"  the 5-minute window key (or the every-time key): kept for the key
       machinery and risk_tier; no everyday action requires it any more
  "H"  the every-time key: a fingerprint for this one answer

The destructive-pattern classifier below is retained as risk_tier so an
always-allow rule still never auto-allows a destructive command; it is not
a fingerprint tier.
"""
import json
import re

TIERS = ("0", "M", "H")
RANK = {"0": 0, "M": 1, "H": 2}

# Tools whose allow is routine (M). Anything else (MCP tools, unknown tools) is H unless listed below.
ROUTINE_TOOLS = {"Read", "Write", "Edit", "MultiEdit", "NotebookEdit", "Glob", "Grep", "LS", "WebFetch", "WebSearch",
                 "TodoWrite", "Task", "Agent", "Skill", "BashOutput", "KillShell", "KillBash", "ExitPlanMode",
                 "AskUserQuestion", "mcp__ccd_session__set_session_model", "mcp__ccd_session__set_session_effort"}
SHELL_TOOLS = {"Bash", "PowerShell"}
# Session tools that carry a permission mode: M only for the default mode.
MODE_TOOLS = {"mcp__ccd_session__start_session", "mcp__ccd_session__set_session_permission_mode"}
MAX_COMMAND = 1500       # a longer command is not read with confidence: H

_I = re.IGNORECASE
DESTRUCTIVE = [(name, re.compile(rx, _I)) for name, rx in (
    # deleting things recursively / forcefully
    ("rm -r", r"\brm\s+(?:-\S*\s+)*-[a-z]*[rf]|\brm\s+(?:.*\s)?--(?:recursive|force)\b"),
    ("rmdir", r"\b(?:rmdir|rd)\b\s"),
    ("del /s", r"\b(?:del|erase)\b\s.*?/[sq]\b"),
    ("Remove-Item", r"\b(?:Remove-Item|ri|rm|del|erase|rd|rmdir)\b[^|;\n]*-(?:Recurse|r\b|Force)"),
    ("Remove-Item", r"\bRemove-Item\b"),
    ("find -delete", r"\bfind\b.*\s-delete\b|\bxargs\s+rm\b"),
    ("shred / wipe", r"\b(?:shred|wipe|mkfs\S*|diskpart|format(?:\.com)?\s+[a-z]:|Format-Volume|Clear-Disk|dd\s+if=)"),
    ("git destructive", r"\bgit\b.*\b(?:push\b|clean\s+-\S*f|reset\s+--hard\b|branch\s+-D\b|filter-branch\b|filter-repo\b|update-ref\s+-d\b)"),
    ("force", r"--force\b|--force-with-lease\b|\s\+\w+:\w+"),
    # shipping things
    ("deploy / publish / release", r"\b(?:deploy|publish|release|upload)\w*"),
    ("gh", r"\bgh\s+(?:release|repo\s+(?:create|delete|edit|rename)|pr\s+merge|secret|variable|workflow\s+run|api\b)"),
    ("package push", r"\b(?:npm|pnpm|yarn)\s+publish\b|\btwine\s+upload\b|\bdocker\s+push\b|\bcargo\s+publish\b|\bwrangler\b"),
    # running code fetched from the net / hidden code
    ("curl | sh", r"\b(?:curl|wget|iwr|irm|Invoke-WebRequest|Invoke-RestMethod)\b.*\|\s*(?:sudo\s+)?(?:sh|bash|zsh|iex|Invoke-Expression|pwsh|powershell|python\d?|node)\b"),
    ("eval", r"\b(?:iex|Invoke-Expression|eval)\b|-e(?:nc|ncodedcommand)?\s+[A-Za-z0-9+/=]{20,}|FromBase64String|base64\s+(?:-d|--decode)"),
    # system / registry / remote machines
    ("registry", r"\breg(?:\.exe)?\s+(?:add|delete|import|load|restore|copy)\b|\bregedit\b|HK(?:LM|CU|CR|U|CC)[:\\]|(?:Set|New|Remove|Rename)-ItemProperty\b|HKEY_"),
    ("system", r"\b(?:shutdown|Stop-Computer|Restart-Computer|schtasks|bcdedit|Set-ExecutionPolicy|netsh|Set-MpPreference|sc(?:\.exe)?\s+(?:stop|delete|config|create)|Stop-Service|Set-Service|New-Service|sudo|systemctl|chmod\s+-R|chown\s+-R|takeown|icacls)\b"),
    ("remote", r"\b(?:ssh|scp|rsync|sftp)\b"),
    # money
    ("money", r"(?<![a-z])(?:pay(?:ments?|pal)?|purchase|buy|stripe|trading[\s_-]?212|t212|invoices?|iban|bank(?:ing)?|withdraw\w*|transfer\s+\d|crypto|wallet|order\s+(?:create|place))(?![a-z])"),
)]


# Plain-language approvals (ai-hub questions) say "push it?" or "delete the old files?" rather than a command.
WORDS = re.compile(r"\b(?:push(?:es|ed|ing)?|force[ds]?|delete[sd]?|deleting|remove[sd]?|removing|wipe[sd]?|drop|erase|"
                   r"overwrite|reset|uninstall|format)\b", _I)


def destructive(text: str) -> str:
    """The name of the first destructive pattern found in [text], or ""."""
    for name, rx in DESTRUCTIVE:
        if rx.search(text or ""):
            return name
    return ""


def command_tier(command: str) -> str:
    """A shell command: H if it matches a destructive pattern or can't be read with confidence, else M."""
    c = str(command or "").strip()
    if not c or len(c) > MAX_COMMAND:
        return "H"
    return "H" if destructive(c) else "M"


def risk_tier(gate: dict) -> str:
    """How risky allowing this gate looks (the pre-2026-12-17 allow tier). NOT a fingerprint tier any
    more: sessions_hub._auto_rule uses it so an always-allow rule never silently auto-allows a
    destructive shell command or a non-default permission mode."""
    kind, tool = gate.get("kind"), str(gate.get("tool") or "")
    inp = gate.get("input") if isinstance(gate.get("input"), dict) else {}
    if kind == "appcard":
        return "H"
    if kind == "plan" or tool == "ExitPlanMode":
        return "M"
    if gate.get("truncated"):
        return "H"
    if tool in SHELL_TOOLS:
        return command_tier(inp.get("command"))
    if tool in MODE_TOOLS:
        mode = str(inp.get("permission_mode") or inp.get("mode") or "default")
        return "M" if mode == "default" and not destructive(json.dumps(inp, ensure_ascii=False)) else "H"
    if tool in ROUTINE_TOOLS:
        return "M"
    return "H"                                  # an MCP or unknown tool: unsure


def allow_tier(gate: dict) -> str:
    """Allowing a phone-gate (permission, plan or app card): no fingerprint (Filip 2026-12-17)."""
    return "0"

def answer_tier(gate: dict, decision: str, payload: str) -> str:
    """One answer to a phone-gate (allow | deny | answer): no fingerprint. Unknown decisions stay H."""
    return "0" if decision in ("allow", "deny", "answer") else "H"

def question_tier(gate: dict, payload: str) -> str:
    """Answering a question, option pick or free text: no fingerprint."""
    return "0"

def approval_tier(approval: dict, decision: str, option: str, text: str) -> str:
    """One answer to an ai-hub approval (approve | reject | option | reply): no fingerprint."""
    return "0" if decision in ("approve", "reject", "option", "reply") else "H"

def _risky(text: str) -> bool:
    return bool(destructive(text) or WORDS.search(text or ""))


# ---- mc-desk Needs (needs_hub.py): approvals + AskUserQuestion cards answered from the phone ----
# "Always allow" (a rule: tool + folder, until revoked) is never offered for these tools.
NEVER_ALWAYS = ("AskUserQuestion", "ExitPlanMode")


def always_refused(tool) -> bool:
    return str(tool or "") in NEVER_ALWAYS


def _item_gate(item: dict) -> dict:
    """An mc-desk approval item as a gate dict for allow_tier. Its "input" is clipped JSON text: unreadable = truncated = H."""
    raw, inp, trunc = item.get("input"), {}, False
    if isinstance(raw, dict):
        inp = raw
    elif isinstance(raw, str) and raw.strip():
        try:
            v = json.loads(raw)
            inp = v if isinstance(v, dict) else {}
            trunc = not isinstance(v, dict)
        except ValueError:
            trunc = True
    return {"kind": "permission", "tool": str(item.get("tool") or ""), "input": inp, "truncated": trunc}


def needs_tier(item: dict, action: str, always: bool = False, text: str = "", answers=None, other=None) -> str:
    """One mc-desk Needs answer (allow | deny | skip | answer | remove, incl. always): no fingerprint.
    [item] is still the item re-read from a fresh hub_needs (never app-sent data); it just no longer
    changes the tier. Unknown actions stay H."""
    return "0" if action in ("allow", "deny", "skip", "answer", "remove") else "H"

SESSION_PERMISSIONS = ("default", "acceptEdits", "auto", "bypassPermissions")


def new_session_tier(permission: str) -> str:
    """A new session from the phone, any permission mode: no fingerprint (Filip 2026-12-18).
    An unknown mode stays H fail-closed (launch_hub refuses it before this anyway)."""
    return "0" if permission in SESSION_PERMISSIONS else "H"


def new_chat_tier() -> str:
    """Starting an mc-desk chat from the phone (desk_hub.py): no fingerprint (Filip 2026-12-18)."""
    return "0"


def local_load_tier() -> str:
    """Loading a different local model on the PC from the phone (desk_hub.py): no fingerprint
    (Filip 2026-12-18), like a PC mode change (POST /api/system/pc-mode), which never had one."""
    return "0"


def chat_auto_tier(auto) -> str:
    """Toggling one mc-desk chat's AUTO mode from the phone (desk_hub.py): arming and disarming are
    both "0" (Filip 2026-12-18). A non-boolean stays H fail-closed; desk_hub refuses it before this."""
    return "0" if isinstance(auto, bool) else "H"


def chat_queue_tier(action) -> str:
    """A queued-message op from the phone (desk_hub.py): add/edit/send_now/move/remove are all "0"
    (Filip 2026-12-18), slash commands in the text included. Anything unknown is H fail-closed;
    desk_hub refuses unknown actions before this anyway."""
    return "0" if action in ("add", "edit", "send_now", "move", "remove") else "H"


def chat_fork_tier() -> str:
    """Forking one mc-desk chat at a message from the phone (desk_hub.py): no fingerprint
    (everyday, Filip 2026-12-18) - it starts a new chat like POST /api/desk/chats and never
    touches the original. desk_hub refuses a malformed body (bad at_turn/expect/prompt) with
    400 before this is ever asked to verify."""
    return "0"


def chat_org_tier() -> str:
    """Pinning/archiving/renaming one mc-desk chat from the phone (desk_hub.py): no fingerprint
    (everyday, Filip 2026-12-18). desk_hub refuses a malformed body (non-bool pinned/archived,
    a bad title, no field at all) with 400 before this is ever asked to verify."""
    return "0"


def kill_switch_tier(on) -> str:
    """Flipping the bots kill switch from the phone (desk_hub.py): really important - it pauses
    or resumes every bot - so a fingerprint every time, on AND off. A non-boolean stays "H"
    fail-closed; desk_hub refuses it with 400 before this anyway."""
    return "H" if isinstance(on, bool) else "H"


OFFLOAD_PROFILES = ("seamless", "essential", "gaming")


def offload_tier(profile, execute) -> str:
    """Applying an offload profile from the phone (desk_hub.apply_offload): tier "0", no
    fingerprint, dry-run and execute alike. A profile change is everyday - the same class as a
    PC mode change, loading a local model and laptop host mode (Filip 2026-12-18) - and it is
    reversible (seamless restores, the daemon rolls back on failure) with a mandatory dry-run
    preview + confirm in the app as the gate. That is unlike the bots kill switch above, which
    pauses/resumes every bot at once and stays "H". An unknown profile or a non-boolean execute
    stays "H" fail-closed; desk_hub refuses both with 400 before this anyway."""
    return "0" if profile in OFFLOAD_PROFILES and isinstance(execute, bool) else "H"


def chat_checkpoint_tier(mode) -> str:
    """Checkpoint restore from the phone: files/conversation/both are "0"
    (everyday, Filip 2026-12-18; in-app preview+confirm is the gate).
    Anything unknown is H fail-closed."""
    return "0" if mode in ("files", "conversation", "both") else "H"
ROUTINE_ACTIONS = ("create", "update", "delete", "run", "dry-run", "enable", "disable", "from-template")


def routine_tier(action) -> str:
    """One routine mutation from the phone (desk_hub.py routines): create/update/delete/run/
    dry-run/enable/disable/from-template are all "0" (no fingerprint), like starting a chat in any
    permission mode, arming per-chat AUTO and queueing slash commands - a routine is the same
    everyday class (a script/AI step Filip wrote, run on a schedule), and tier "M" is kept for the
    key machinery only, no everyday action requires it. NEVER "H": only key registration and
    gate-config are really important (Filip 2026-12-18). Unknown actions stay "H" fail-closed;
    desk_hub refuses them before this anyway. Reads (list/runs/templates) are app-bearer only."""
    return "0" if action in ROUTINE_ACTIONS else "H"


def message_tier() -> str:
    """A message typed into a session from the phone: no fingerprint (Filip 2026-12-18)."""
    return "0"


def gate_config_tier() -> str:
    """Changing what the phone gate auto-approves (sessions_hub.set_config): really important,
    a fingerprint every time (Filip 2026-12-18)."""
    return "H"


def key_registration_tier() -> str:
    """Registering/replacing/vouching a signing key (claude_hub.register_key): really important,
    a fingerprint every time (Filip 2026-12-18)."""
    return "H"


# ---- command palette + artifacts (palette_artifacts_hub.py) ----
# Everyday palette runs are "0"; key registration and gate-config stay "H" however they are
# spelled - as a palette action or as a slash command - and the Pi refuses them outright
# (403 tier_h_refused) instead of asking for a fingerprint inside the palette. Unknown = "H".
PALETTE_RUN_ACTIONS = ("toggle_auto", "load_model", "run_command", "queue_message")
PALETTE_H_ACTIONS = ("register_key", "key_registration", "gate_config", "set_gate_config",
                     "auto_approve_config", "gate-config", "register-key")
PALETTE_H_COMMANDS = ("gate-config", "gate_config", "register-key", "register_key",
                      "key-registration", "auto-approve-config", "auto_approve_config")


def palette_action_tier(action, command: str = "") -> str:
    """One palette run (palette_artifacts_hub.py): toggle_auto / load_model / run_command /
    queue_message are "0" (Filip 2026-12-18). A run_command naming a gate/key command is "H",
    as is any H action or anything unknown (fail-closed; the hub refuses H before relay)."""
    if action in PALETTE_H_ACTIONS:
        return "H"
    if action == "run_command" and str(command or "").strip().lower().lstrip("/") in PALETTE_H_COMMANDS:
        return "H"
    return "0" if action in PALETTE_RUN_ACTIONS else "H"


def artifact_tier() -> str:
    """Listing/previewing/downloading a chat artifact from the phone: a read, no fingerprint."""
    return "0"


# ---- mc-desk Plan (plan_hub.py): projects / items / timeline from the phone ----
PLAN_ACTIONS = ("projects", "items", "timeline", "create", "update", "delete")
PLAN_STATUSES = ("todo", "doing", "done", "blocked")


def plan_tier(action, status=None) -> str:
    """One Plan read or write from the phone: no fingerprint (everyday, Filip 2026-12-18).
    An unknown action, or a create/update carrying a status outside PLAN_STATUSES, stays H
    fail-closed; plan_hub refuses both with 400 before this is ever asked to verify."""
    if action not in PLAN_ACTIONS:
        return "H"
    if status is not None and status not in PLAN_STATUSES:
        return "H"
    return "0"


# ---- mc-desk Notes (notes_hub.py): school launcher / search / flashcards / homework ----
NOTES_ACTIONS = ("school", "search", "flashcards", "homework", "homework-create", "homework-done")


def notes_tier(action) -> str:
    """One Notes read or homework write from the phone: no fingerprint (everyday, Filip
    2026-12-18). An unknown action stays H fail-closed; notes_hub refuses it with 400
    before this is ever asked to verify."""
    return "0" if action in NOTES_ACTIONS else "H"
