# Routines — Android + Pi side (0.27.12)

Daemon contract (cross-checked against mc-desk `internal/routines` + `internal/server/routines_api.go`
2026-12-18): `GET/POST /api/routines`, `GET/PUT/DELETE /api/routines/{id}`,
`POST /api/routines/{id}/run|dry-run|enable|disable`, `GET /api/routines/{id}/runs`,
`GET /api/routines/templates`, `POST /api/routines/from-template`.
Daemon routine is NESTED: `schedule{kind,preset,time,day,expr,at}`,
`steps[{kind,cmd,prompt_template,timeout_s,expect_exit,stdout_contains,on_fail,engine,model,
folder,mode,when,always}]`, plus `notify_on_change,wake_pc,caps{max_runs_per_day,
ai_budget_per_run,ai_budget_per_week},version,next_run,last_run,last_status,pending_runs,warnings`.
Create/update/from-template/enable/disable answer `{ok,routine,warnings}`; list answers
`{ok,routines,notifications}`; templates are `{id,name,description,routine:{...}}`;
from-template takes `{template_id,routine:{name?,enabled?}}`; PUT is a FULL replace.
Daemon run: `id,routine_id,trigger,status,scheduled_for,started_at,finished_at,summary,
result_hash,changed,ai_turns,steps[{index,kind,name,status,exit_code,stdout_tail,duration_ms,
engine,prompt,ai_chat_id,detail}]`.
The phone contract stays FLAT (`schedule` = cron/display string, step `type/command/prompt`,
run `started/finished`, step `summary/error`); `pi/desk_hub.py` is the translation layer
(schedule string <-> object incl. preset/once display round-trip, step aliases -> daemon names,
partial phone update merged onto a fresh daemon read before the full-replace PUT, template
nesting flattened, `started_at->started`, `stdout_tail->summary`, `detail->error`, warnings and
notifications carried through, rendered AI prompt + idempotency keys never forwarded).
Templates: `morning-brief,disk-check,backup-verify,nightly-health,weekly-quota-disk` (disabled by default).

## Pi (`pi/desk_hub.py`, routes in `pi/mcpi.py`)

App-facing relay mirrors the daemon under `/api/desk/routines*` (same namespace as chats/queue;
the phone never holds the daemon token). Reads are app-bearer only. Every mutation carries the
usual `{…, mutation_id, ts, sig}` envelope, signed over
`desk-routine-<action>|<mutation_id>|<ts>|<content_hash>` with the 10-minute replay cache
(one cache for all routine ops). Only whitelisted, bounded fields are forwarded or returned
(steps: ≤20 dicts over a key whitelist, each needs a command or a prompt); unknown fields are
400 before any relay, daemon secrets/extra fields are dropped and the token redacted.
A daemon 404 passes through as `404 not_found` (other relays keep mapping 404 to 502).
Enable/disable must echo the requested `enabled` bool, else 502. Create/from-template forward
no invented defaults — a template's disabled default stands unless `enabled` is sent.

### Tier decision

**All routine mutations are tier 0** — create/update/delete/run/dry-run/enable/disable/
from-template (`tiers.routine_tier`). Rationale: consistent with the existing policy
(Filip 2026-12-18) — a new chat in any permission mode, arming per-chat AUTO and queueing
slash commands are already tier 0, and a routine is the same everyday class (a script/AI step
Filip wrote). Tier M is kept for the key machinery only; no everyday action requires it.
**Never tier H** — only key registration and gate-config are H. Unknown actions fail closed
at H in `routine_tier` and are refused 400 in `desk_hub` before that.

### Needs integration

`GET /api/needs` gains an additive `routine_alerts` field: `[{id,name,last_status,last_run}]`
for routines whose `last_status` is `failed|error|timeout|timed_out`
(`DeskHub.routine_alerts()`, 60 s cache, 2 s timeout, best-effort — a dead daemon yields the
last known list/`[]` and never blocks or breaks Needs). Alerts are **not** Needs items: they
do not enter the badge count or the decide path, because `needs_hub` items are decidable
approvals/questions re-read from `hub_needs`. Rendering `routine_alerts` in the Needs UI is a
follow-up; the Routines screen itself shows failed status in red.

## Android (0.27.12 / versionCode 46)

- `data/DeskApi.kt`: `DeskRoutine/DeskRoutineRun/DeskRoutineStep` models, `DeskRoutineParse`,
  `DeskRoutines` (tiers, presets, signed texts, paths, validation), `DeskClient` routine
  methods and `Desk` suspend wrappers (create/update/delete/run/dry-run/enable/disable/
  from-template/list/templates/runs), all tier 0 with `sig ""`.
- `ui/RoutinesScreen.kt`: list with enable toggle (optimistic target state + spinner),
  run now, dry-run, last/next/status, expandable run history, template instantiate, simple
  create form (name + schedule preset chips or typed cron + script command OR AI prompt,
  device timezone). Instant pending feedback on every action (spinner + pending label,
  controls disabled while in flight). CS+EN strings by device locale (rest of app is EN-only).
- Nav: More tab segment — Usage | **Routines** | Settings (`ui/Shells.kt`, `MainActivity`
  segment constants; note a saved More segment of 1 from 0.27.5 now lands on Routines, not
  Settings, once).

## Not verified

- Android compile/unit tests: no JDK/Android SDK in the VM — static check only
  (brace balance, reference/exhaustiveness review). `DeskRoutinesTest` added for the PC run.
- Live daemon/Pi/phone round-trip not run (VM only): payload shapes are cross-checked
  field-by-field against the daemon source and covered by Pi unit tests with daemon-shaped
  fixtures; the first live create/run/template on the PC+Pi is the remaining proof.
- Pi route tests under FastAPI skipped in VM (no fastapi); `DeskHub` logic unit-tested.
