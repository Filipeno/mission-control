# Desktop replacement gap: MC + mc-desk vs Claude Desktop (Code tab)

Research only, 2026-12-16. Read: `mission-control/README.md`, `LOCAL-AGENT.md`, `docs/claude-tab-plan.md`, `docs/usage-view.md`, `docs/phone-test-auto-mode.md`, WORKLOG Index; `mc-desk/README.md`, `CLAUDE.md`, `docs/PLAN.md`, `docs/decisions.md`, `contract/mc-pi-api.md`, `WORKLOG.md`, `docs/stage2b-report.md`; folder listings of `mission-control/{android,pi,pc}` and `mc-desk/internal/*`. Code-level checks were grep-only, so "missing" means "not found by grep", not proven absent.

Status key: **done** = works and was verified; **partial** = some of it exists; **missing** = nothing found. Effort: S/M/L. Priority for phone-first: P1 (needed for daily use), P2 (useful), P3 (later).

## 1. What MC already does (where)

| Area | What exists | Where |
|---|---|---|
| Phone app, 11 screens | Home, Claude, Systems, Docs, Needs, Todo, Usage, Rules, Record class, Settings, Login | `mission-control/android/app/src/main/java/cz/filip/missioncontrol/ui/*.kt` |
| Pi API | One FastAPI service, one hub module per feature (claude, sessions, needs, docs, todo, usage, system, health, host, launch, localai, loop, ai) | `mission-control/pi/mcpi.py`, `pi/*_hub.py`, `pi/tiers.py`, `pi/p256.py` |
| PC helper | `mc-pc.ps1` main loop (4 s); python helpers for sessions, usage, local AI, loop, laptop, launch, health, digest, peek, screenshot | `mission-control/pc/*.py`, `pc/mc-pc.ps1` |
| Live Claude sessions list, activity, typing | Reads `~/.claude/sessions` + transcripts; types into Desktop via UI automation (fragile) | `pc/mc_sessions.py`, `pc/mc-type.ps1`, `docs/claude-tab-plan.md` |
| Answer questions / allow permissions | PermissionRequest hook `D:\ai-hub\bin\phone-gate.py` (allow/deny, AskUserQuestion answers) | `docs/claude-tab-plan.md`, `pc/mc_appgate.py`, `pc/mc_appcard.py` |
| Start-session card | Proposal card; "start" on phone (start-on-proposal not tested per WORKLOG 2026-11-10) | `pc/mc_appcard.py`, `pi/claude_hub.py` |
| Fingerprint tiers | 0 / M (5-min window) / H (every time), signed by Android KeyStore; destructive Bash flagged H | `README.md` "Fingerprint tiers", `pi/tiers.py` |
| Approvals | Fingerprint-signed approvals via `ai-hub/bin/approval.ps1` | `pi/needs_hub.py`, `pc/mc_appgate.py` |
| Plan approval card | ExitPlanMode goes through phone-gate as `kind: "plan"`; **never tested end to end** | `docs/claude-tab-plan.md` (research notes) |
| Docs & checklists | Docs on Pi, screenshot upload, edit (edit untested) | `pi/docs_hub.py`, `android/.../DocsScreen.kt`, `docs/stage5-plan.md` |
| To-do tab | Phone to-dos, `todo.ps1` add, `mc-wait.ps1` wakes sessions from answers | `pi/todo_hub.py`, `TodoScreen.kt`, `docs/stage11d-plan.md` |
| Usage / limits | 5 h + weekly gauges, per-chat context %, hand-off / switch-model / allow-Opus buttons, guard settings, connector chips | `docs/usage-view.md`, `pi/usage_hub.py`, `UsageScreen.kt`, `pc/mc_usage.py` |
| Local models | Local AI card and PC mode switch (ai / gaming / normal), model chips incl. qwen, auto-mode | `docs/local-ai-card.md`, `pc/mc_localai.py`, `pi/localai_hub.py`, `docs/phone-test-auto-mode.md` |
| Loop | Loop view of the loop runner | `docs/loop-view.md`, `pi/loop_hub.py`, `pc/mc_loop.py` |
| Laptop host | Wake, open app, mode, clipboard, notifications | `docs/laptop-host.md`, `pc/mc_laptop.py` |
| System | PC stats/temp, screenshot, Sleep/Wake, Open Bitwarden (opens app only) | `pi/system_hub.py`, `pc/mc-shot.py`, `README.md` |
| Notifications | Own long-poll service `/api/events` | `docs/` stage 3 notes, WORKLOG 2026-11-09 |
| Class notes | Record class screen (Stage 14 of mc-desk, see below) | `android/.../RecordClassScreen.kt` |
| Self-update | App updates from GitHub Releases | `tools/release.ps1`, WORKLOG 2026-11-12 |

## 2. What mc-desk already does (Go daemon, `D:\projekty\mc-desk`)

| Area | Status | Evidence |
|---|---|---|
| Daemon core, session board, SQLite state, MCP tools (`hub.*`, `chat.*`) | done | `README.md`, `internal/state`, `internal/registry`, `internal/discovery`, `internal/server` |
| Stage 0 spike: stream-json, permission-prompt tool, interrupt, resume/fork, Codex app-server, Gemini ACP, Go MCP server | done (spike) | `spike/RESULTS.md`, `spike/claude-stream.md`, `spike/codex-appserver.md`, `spike/gemini-acp.md` |
| Claude chat engine (stream-json), approvals, interrupt | partial (2a merged) | `internal/chats/claude.go`, `approvals.go`, `docs/PLAN.md` Stage 2 |
| Chat-to-chat message bus, usage guard, context watch + takeover, startup brief | done (2b merged 150f22d) | `internal/messages/`, `internal/usageguard/`, `docs/stage2b-report.md` |
| Web page (static UI, login, admin) | partial (2c; style chosen per gate) | `internal/web/static/app.js`, `index.html`, `internal/auth`, `internal/admin` |
| Terminal UI (Bubble Tea: board, chat, model/effort/role choices) | partial | `internal/tui/model.go` |
| Peer link laptop, hand-off, lease | partial (Stage 4) | `internal/peer/` |
| Live swap of daemon exe | done 2026-12-15 | `mc-desk/WORKLOG.md` |
| Codex / Gemini adapters | partial or not verified (Stage 5 went to Muse) | `internal/chats/agent.go`, `WORKLOG.md` 2026-12-10 |
| Mission Control cutover from mc-pc (Stage 3) | **done 2026-12-09** (mc-desk `mcpi.mode=live`, mc-pc task disabled); loose ends and retirement: `docs/cutover-plan.md` | `docs/PLAN.md` Stage 3, `pc/mc-pc.ps1` |
| Scheduler for always-on scripts (Stage 6), project advisor (11), TikTok (12), self-improve (13), class notes (14) | planned only | `docs/PLAN.md` |

## 3. Gap table: Claude Desktop Code tab features

| # | Feature | Status in MC/mc-desk | Where | Effort | Priority |
|---|---|---|---|---|---|
| 1 | Chat list with live status, activity feed | done (MC) / partial (mc-desk web) | `pc/mc_sessions.py`, `SessionScreen.kt` | S | P1 |
| 2 | Start a new chat from phone (any folder, model, effort) | partial: start card, mode-restricted; mc-desk web create chat | `pi/claude_hub.py`, `internal/chats` | M | P1 |
| 3 | Send messages into a chat (as your own words) | partial: Desktop typing via UI automation (fragile, PC unlocked only); mc-desk direct stream-json | `pc/mc-type.ps1`, `internal/chats/claude.go` | M | P1 |
| 4 | Answer questions and permissions | done (phone-gate, fingerprint tiers) | `pc/mc_appgate.py`, `pi/tiers.py` | S | P1 |
| 5 | Plan mode: view plan, approve/reject with line comments | partial: plan card exists, untested end to end | `docs/claude-tab-plan.md` | S | P1 |
| 6 | Permission modes (default / acceptEdits / plan / bypass) per chat | partial: only default mode; "other mode" needs H fingerprint | `README.md` Fingerprint tiers | S | P2 |
| 7 | Sub-sessions (start, track, limit, merge) | partial: daemon sub-chat roles in web/TUI; MC shows sessions only | `internal/tui/model.go` (roles), `messages/` | M | P2 |
| 8 | Git worktrees and branches per chat | missing (no worktree code found) | none | M | P2 |
| 9 | Diff / PR view and merge | missing (only API diff helpers in mc-desk `internal/mcpi/diff.go`) | `internal/mcpi/diff.go` | M | P2 |
| 10 | File pane / preview | missing | none | M | P3 |
| 11 | Terminal pane per chat | partial: TUI, not per chat | `internal/tui` | S | P3 |
| 12 | Browser / preview pane | partial: browser test lab stub | `internal/chats/browser.mjs` | M | P3 |
| 13 | Artifacts: publish, view, versions, share | missing (Claude artifacts used by hub, not in MC) | none | M | P2 |
| 14 | Claude Design (canvas, handoff) | missing in MC (reachable via ai-hub `delegate` skill only) | `ai-hub` delegate skill | M | P3 |
| 15 | Projects: shared docs and instructions across chats | partial: project-scoped notes and project list in mc-desk; no shared instruction set in app | `internal/notes`, `internal/hub` | M | P2 |
| 16 | Connectors / MCP servers on/off per chat | partial: connector chips in Usage (on/off, tool count) | `docs/usage-view.md`, `pi/usage_hub.py` | S | P2 |
| 17 | Plugins and skills management (list, enable) | missing | none | M | P3 |
| 18 | Scheduled tasks (cron, once, fire now) | missing in app; planned mc-desk Stage 6 scheduler | `docs/PLAN.md` Stage 6 | M | P2 |
| 19 | Remote control (phone drives the PC session) | done via MC (replaces Claude RC by design) | `docs/PLAN.md` non-goals | S | P1 |
| 20 | Computer use | missing | none | L | P3 |
| 21 | Usage / limits view | done | `docs/usage-view.md` | S | P1 |
| 22 | Memory (project memory, cross-chat facts) | partial: MEMORY.md and hub bridge, not in app | `D:\projekty\MEMORY.md` | S | P2 |
| 23 | Settings, hooks, output style, fast mode | partial: MC Rules and Settings screens; hooks managed by hand | `RulesScreen.kt`, `SettingsScreen.kt` | M | P2 |
| 24 | Multi-model in one place (Claude, Codex, Gemini, Qwen/local) | partial: Claude done in mc-desk; Codex/Gemini Stage 5 pending; local model chips in MC | `pc/mc_localai.py`, `PLAN.md` Stage 5 | L | P1 |
| 25 | Quick capture and notifications | done (notifications), partial (capture) | `docs/` stage 3, `PLAN.md` Stage 10 | S | P2 |
| 26 | Approval on phone with fingerprint | done | `pi/tiers.py`, `pi/p256.py` | S | P1 |
| 27 | Worktree-safe writers (one writer per folder) | partial: planned in mc-desk Stage 2 | `docs/PLAN.md` | M | P1 |
| 28 | Stuck / crash watchdog, reset-aware queue | planned Stage 6 / 10 | `docs/PLAN.md` | M | P2 |

## 4. Suggested build order (max 8)

1. Finish mc-desk Stage 2c and 3: web page + daemon as the single backend, mc-pc cutover behind shadow mode. Unblocks everything else.
2. Verify plan mode end to end (ExitPlanMode card, line comments) on the daemon chat engine.
3. Chat start and send from phone through the daemon (not UI typing): remove the mc-type dependency.
4. Worktree per chat with one-writer lock; diff view for the worktree branch.
5. Permission modes per chat and sub-session board (start, track, cap).
6. Projects (shared instructions, memory) and connector/skill toggles in one screen.
7. Artifacts and Claude Design viewer (read-only first).
8. Codex and Gemini adapters (Stage 5), then scheduler (Stage 6).

## 5. Open questions for Filip

1. Does the phone need a real terminal pane and file pane, or is "view diff and comments" enough?
2. Should Claude Design and artifacts be viewed in MC only, or created from MC too?
3. Permission modes: may the phone switch a chat to bypass mode with the fingerprint (H tier), or never?
4. Worktrees: one per chat always, or only when two chats share a folder?
5. Cutover: keep mc-pc as rollback for how long after Stage 3 before deleting it?
