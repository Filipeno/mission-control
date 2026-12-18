# mc-pc to mc-desk cutover plan (gap-report build-order step 1)

Written 2026-12-16, read-only research. Sources: `mc-desk/docs/PLAN.md` (Stages 2c, 3), `mc-desk/internal/mcpi/README.md`, `mc-desk/contract/mc-pi-api.md`, `mc-desk/WORKLOG.md`, `D:\ai-hub\HANDOFF.md:136`, `mission-control/pc/mc-pc.ps1`, live machine state. "Not found" means not found by grep/read.

## 0. Key finding: the gap report is stale on Stage 3
`desktop-replacement-gap.md` section 2 says "Stage 3 not done, mc-pc still runs". That is wrong.
- 2026-12-09 15:31 the cutover happened (HANDOFF.md:136): `mcpi.mode=live` (edab862), mc-pc task disabled and stopped.
- Checked today: `%LOCALAPPDATA%\mc-desk\config.json` has `"mcpi":{"mode":"live"}`; scheduled task "Mission Control PC helper" = Disabled, "mc-desk" = Running; `mc-desk mcpi status` prints mode live, 19 inbox kinds handled, 0 unsupported; `mc-pc.log` last entry 2026-12-09 13:40; mc-desk.log 2026-12-16 17:29 shows `mcpi live: plan sent to phone`. `go test ./internal/mcpi ./internal/web` pass.
- So step 1 is not "do the cutover" but "close the loose ends, prove parity, retire mc-pc". Fix the gap report line.

## 1. Current state
**Stage 2c (web page) - mostly done, follow-ups open.** Done: static UI (`internal/web/static/{app.js,index.html,app.css,sw.js}`), login + CSRF (`internal/auth`), LAN/WG bind, SSE (no poll storm, UI-bugs FIXED 2026-12-09), always-allow + needs/question card (03518bc live 2026-12-15), notes/services/localai/admin pages, Pi door :17870. Still open from `docs/audit-2c.md` (2026-12-08, may be partly fixed since; re-audit first): board timeline + cost per chat missing; live effort picker (no tool changes effort live); robots panel shows jobs only; PWA icons; "auto-switch" checkbox does nothing; 6-tab merge from decision of 2026-12-15 pending tests.

**Stage 3 (replace mc-pc) - 3a shadow and 3b live are merged and running.** Files: `internal/mcpi/{client,reporter,shadow,diff,live*.go}`, `scripts/mcpi-cutover.ps1` / `mcpi-rollback.ps1`, contract `contract/mc-pi-api.md` (31 calls) + `contract/samples`. Missing against the PLAN "Verify" line: (a) no record of a clean 24 h shadow diff (the capture patch `patches/mc-pc-capture.patch` was "not applied", HANDOFF 2026-12-09 02:45); (b) no recorded phone checklist (`todo.ps1`) after the cutover; (c) rollback never drilled ("rollback tested once" is an acceptance criterion, PLAN.md:201); (d) `pc/` not yet marked deprecated; (e) the gaps in section 2.

## 2. mc-pc responsibilities vs mc-desk (live mode)
| mc-pc duty (`mc-pc.ps1`) | mc-desk | Where |
|---|---|---|
| Poll `/api/pc/command` 4 s / 1 s, ack, once-per-id | done | `live.go`, `live_done.go` |
| Report every 15 s: logs, handoff, approvals, parked | done | `live_report.go sendReport` |
| Report stats: RAM, GPU | done | `extraStats` |
| Report stats: `cpu_load`; CPU temp | gap: cpu_load missing, temp via LHM json | `live_report.go:464-511`, README "Gaps" |
| Usage: Claude + Gemini | done | `refreshUsage`, `mc_usage.py` |
| Usage: Codex + Antigravity | **gap**: sent with error "not read by mc-desk yet", phone numbers frozen | `live_report.go:321-323` (mc-pc: `Get-CodexUsage`, `Get-AgyUsage`, `mc-pc.ps1:72-168`) |
| Health (Claude app watchdog, helpers) | done (claudeHealth, helperHealth) | `live_report.go:330,524` |
| Inbox: answer, gate, gate-config, idea, localai-report | done | `live_items.go` |
| appcard, helper-answer, rc-queue, auto-mode, skola-new | done (same py helper) | `live_items.go` |
| pc-mode job, claude-restart, bitwarden-open | done | `hPcMode`, `ps/*.ps1` |
| message (typing into a chat) | done for daemon chats; Desktop chats via `mc-type.ps1` (fragile) | `hMessage` |
| laptop-open / mode / clip | handled via `hLaptop` (README still says "not supported" in one table; verify on phone) | `live_items.go:121` |
| Sessions snapshot + plans/proposals | done via `mc_sessions.py` (needs python) | `buildSnapshot` |
| Docs, plans, Skola publish, todos, crashes, mailboxes | done | `live_sync.go` |
| Folders for the "new session" sheet | done | `sendFolders` |
| Digest, Local AI card, loop views, local chat | done (python helpers; caps loop+chat) | `sendDigest`, `sendLocalAI`, `invokeLoop` |
| Screenshots + app-card shots | done | `sendScreenshot`, `sendCardShots` |
| Approval pictures (shrunk) | done | `uploadPictures`, `live_image.go` |
| `report.laptop` | gap: not in PC live report (laptop host has its own path) | README "Gaps" |
| Direct Pi contract tests vs captured bodies | partial: samples only, no continuous capture | `contract_test.go`, `contract/samples` |

## 3. Remaining work (each at most ~1 day, one at a time, one branch each)
| # | Task | Files in scope | Verification | Rollback |
|---|---|---|---|---|
| T1 | Correct docs: gap report Stage 3 row, README mode table, PLAN status line, mark `mission-control/pc/README` deprecated (no code moved) | `docs/desktop-replacement-gap.md`, `mc-desk/internal/mcpi/README.md`, `docs/PLAN.md` | read-diff only | git revert |
| T2 | Codex + Antigravity usage in Go (read the same logins in memory, send numbers only, never store) or call a small helper; add `cpu_load` | `internal/mcpi/live_report.go`, new `usage_codex.go`, tests with recorded fixtures | `go test ./internal/mcpi`; phone Usage view shows fresh Codex/agy numbers; `mcpi status` no error entries | revert commit + restart task; Pi keeps old numbers |
| T3 | Parity audit: field-by-field diff of `report`, `sessions`, `localai`, `docs/*` bodies live vs `contract/samples` + the last real mc-pc bodies (use `mc-desk mcpi diff`), fix any real diff | `internal/mcpi/diff*.go`, `contract/samples`, tests | `mc-desk mcpi diff` exit 0 on every sample; contract tests green | revert |
| T4 | Phone acceptance checklist (answers, gate, Needs card, new session, send message, docs/todo sync, Local AI, loop view, laptop actions, screenshot, usage) as `todo.ps1` checklist; Filip runs it; results into WORKLOG | `mission-control/docs/cutover-checklist.md` (new) | checklist all pass on a real phone, 0 failed results in `mcpi-done.json` | n/a |
| T5 | Rollback drill with `scripts/mcpi-rollback.ps1 -DryRun`, then real (see section 4) | scripts only, no edits | Phone heartbeat resumes from mc-pc within 30 s, then back to live | script is the rollback; re-run `mcpi-cutover.ps1` |
| T6 | Stage 2c close-out: re-audit `audit-2c.md`; build board timeline + cost tool, live effort, honest robots label, remove dead checkbox, PWA icons | `internal/web/static/*`, `internal/chats/tools.go`, `internal/web/web_test.go` | `go build ./... && go vet ./... && go test ./...`; screenshot at 390 px and desktop; RAM under 20 MB idle | revert branch; old exe `bin\mc-desk.exe.bak-<date>` |
| T7 | Merge pending branches in order (phone-switches then guard then tui-fix), one at a time with tests, then live swap (copy exe, `Stop/Start-ScheduledTask mc-desk`) | git only | full test suite, `mc-desk doctor`, health 200 | copy `.bak` exe back |
| T8 | Retire mc-pc: delete mc-pc.json copy only after drill and 14 days; remove task; archive `pc/` helpers that live mode still calls (`mc_*.py`, `mc-type.ps1`, `mc-shot.py`) into mc-desk or keep them in place (they are shared) | `mission-control/pc/`, `mc-desk` helper path config | live mode still finds every helper (`mcpi status` lists them) | git revert + re-enable task |

Order: T1, T2, T3, T4 (Filip), T7, T6, T5, T8. Important: `pc/*.py` and `mc-type.ps1` are NOT dead code; live mode calls them, so T8 removes only `mc-pc.ps1` and the task.

## 4. Shadow design now that live is already on
The two never run together (named mutex `Global\mission-control-mc-pc`, taken by live) and the PLAN rule stands: shadow must never call `GET /api/pc/command` (drains queues, sets heartbeat). So:
1. **Offline parity, no Pi writes:** set `MC_DESK_MCPI_MODE=shadow` only in a throwaway process (`mc-desk mcpi shadow`), never the daemon; it writes `mcpi-shadow/*.json` from a read-only mirror and diffs them against what live sent. Make live log each outgoing body to `mcpi-sent/` (add a 7-day ring, secrets stripped) so there is something to compare.
2. **Historical baseline:** apply `patches/mc-pc-capture.patch` in a scratch copy of `mc-pc.ps1` (never the repo's live file), run it ONLY during the rollback drill (T5) with `MC_PC_CAPTURE_DIR`, then `mc-desk mcpi diff` each file. Timestamp keys ignored, `--ignore` for others.
3. **Gate to retire:** 7 days of live with zero `result ok=false` and zero 409 "Update mc-pc" caps errors in `mc-desk.log`, T3 diff clean, T4 checklist passed.
Never in both: report with `approvals: []` withdraws all approvals on the Pi; guard exists (`approvals` unreadable means no report).

## 5. Risks and manual steps for Filip
- Fingerprint / phone approvals: Filip only. Stand-in cannot approve. Every approval path in the checklist needs his finger.
- Live switch and rollback (`mcpi-cutover.ps1`, `mcpi-rollback.ps1`): Filip runs or explicitly OKs; Disable-ScheduledTask may need admin (script exits code 2 with a message).
- Exe swap restarts mc-desk and stops its chats (they resume later): do it when no important chat is mid-turn.
- Codex/agy login tokens: Go must read them in memory only; review diff for any logging or storage (secrets rule).
- mc-desk becomes single point of failure for the phone; the laptop lease (PC reclaim under 1 s, laptop takeover about 60 s) is the failover, and `peer-mcpi.json` must be provisioned.
- Desktop-chat typing stays fragile (`mc-type.ps1`, unlocked PC only); not fixed by this plan.
- Admin helper still not installed (decision 46): leave as is, separate gate.
- Python/helper path drift: live mode silently loses `caps` loop+chat if python or `mc_loop.py` is not found.

## 6. How long to keep mc-pc as rollback
Keep `pc/mc-pc.ps1`, `mc-pc.json` and the disabled task for **14 days after T4 passes** (about 2026-12-30 if T1-T4 land by 2026-12-23), minimum one drilled rollback, and at least one full school-week usage by the phone. After that: delete the task and the PowerShell main loop; keep the repo history (tag `mc-pc-last`) and the `mcpi-rollback.ps1` doc noting how to restore from the tag. Do not remove the shared helpers (`mc_*.py`, `mc-type.ps1`, `mc-shot.py`).
