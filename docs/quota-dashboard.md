# Quota dashboard (Systems > Quota), app 0.27.6/46

Android + Pi half of FEATURE-SPECS §2 (usage/quota dashboard), aligned to the daemon contract as
built in mc-desk `3d1b619` (`internal/usage` Dashboard/History, `internal/server/usage_api.go`).
0.27.5/45 was the fingerprint round (everyday tier 0, key+gate-config stay H), hence 0.27.6/46 here.
Note: design-S0/6m also claim 0.27.6 - whichever lands second rebases and bumps.

## Route

- Phone: `GET /api/desk/usage` on mc-pi (app bearer, read-only) — one call.
- mc-pi (`pi/desk_hub.py: DeskHub.usage`, route in `pi/mcpi.py`) relays to daemon `GET /api/usage`
  with the main token, whitelists the answer to the contract below, and folds daemon
  `GET /api/usage/history?days=30` in under `history` server-side. A history failure (old daemon
  without the route) drops only the folded history, never the dashboard. The `/desk/` prefix exists
  because the Pi's own `GET /api/usage` is the older usage guard (Systems > Usage), a different shape.
- Tier: like every other desk read (engines/chats/commands/queue list), this is app-bearer only.
  No fingerprint tier exists for reads in this relay; text entering a chat is tier 0 since
  Filip 2026-12-18, and a dashboard poll/pull-refresh must not prompt for a fingerprint. If Filip
  wants cost data behind a fingerprint anyway, that is a deliberate change to make on top, not the existing pattern.
- Sections the daemon does not send stay absent through the relay, so the app shows "not reported
  yet" instead of invented zeros. Malformed rows are dropped, malformed numbers/bools become `null`
  (unknown), strings are cleaned/capped/redacted, lists are capped (windows/alerts 32,
  providers/aggregate rows 64 per period, history totals 90, series 512, agents 32).
  Only the `today|last_7d|last_30d` aggregate periods pass.

## Contract (daemon `GET /api/usage` + folded history)

```json
{"generated_at": "ISO-8601", "known": true, "stale": false, "disabled": true?,
 "ledger_known": true, "ledger_label": "…"?,
 "windows": [{"provider": "claude", "name": "five_hour", "label": "Claude 5-hour",
              "used_pct": 72.5, "reset_at": "…", "expired": false, "stale": false,
              "source": "usage-claude.json (hub)",
              "forecast": {"known": true, "reason": "…"? , "burn_pct_per_hour": 4.2?,
                           "eta_100_at": "…"? , "projected_pct_at_reset": 83.0?,
                           "confidence": "medium", "points": 6, "span_hours": 5.5?}}],
 "providers": [{"engine": "claude", "quota_known": true, "quota_label": "provider windows",
                "source": "…"?},
               {"engine": "codex", "quota_known": false,
                "quota_label": "unknown — ledger only, no provider quota source"}],
 "aggregates": {"today": [row], "last_7d": [row], "last_30d": [row]},
 "bots": {"known": true, "label": "…"? , "daily_cap": 100, "usage_today_by_agent": {"qwen": 40},
          "queued": 2, "running": 1, "sessions": 3, "kill_switch": false, "generated_at": "…"?},
 "alerts": [{"id": "window:claude:five_hour", "kind": "window", "provider": "claude",
             "window": "five_hour", "agent": "qwen"?, "threshold": 70, "used_pct": 72.5,
             "message": "…", "since": "…", "new": true}],
 "cost_source": "…", "cost_as_of": "2026-12-18", "retention_days": 180,
 "history": {"generated_at": "…", "days": 30, "ledger_known": true, "ledger_label": "…"?,
             "totals": [{"date": "2026-12-17", "events": 5, "input_tokens": 0, "output_tokens": 0,
                         "total_tokens": 0, "turns": 0, "tool_calls": 0}],
             "series": [{"date": "2026-12-17", …row}]}}
row = {"engine": "claude", "model": "…", "events": 0, "input_tokens": 0, "output_tokens": 0,
       "cache_read": 0, "cache_creation": 0, "total_tokens": 0, "turns": 0, "tool_calls": 0,
       "cost_usd": null, "cost_known": false, "cost_label": "…"}
```

Notes that matter: `daily_cap: 0` means unlimited (not unknown); `cost_usd: null` +
`cost_known: false` is unknown cost (never $0.00; local is the known-0 exception); a forecast with
`known: false` carries a `reason` and omits burn/eta/projected; `providers: null` and empty
aggregates come with `disabled: true`; history `totals` are zero-filled days, but with
`ledger_known: false` those zeros are not known data. Alert thresholds are 70/85/95 %.

The app parses defensively (`data/Quota.kt`): unknown provider/window/kind/confidence labels pass
through raw, null/missing numbers render as "unknown", timestamps may be ISO-8601 or epoch
seconds/millis, `usage_today_by_agent` may be a map or a list, aggregates are grouped per
engine+model across the three periods (a missing period row = no usage reported that period), and
history falls back to aggregating `series` if `totals` is absent. Daemon truth labels
(`quota_label`, `cost_label`, `ledger_label`, forecast `reason`, alert `message`) are English and
shown raw.

## Screen

`ui/QuotaScreen.kt`, hooked as Systems segment 4 (`Tabs.SYS_QUOTA`; the Always-allow segment label
shortened to "Rules" so five segments fit 360 dp — its header still says Always-allow). Header chip
for disabled / quota-unknown / stale / up-to-date plus the ledger label when the ledger is unknown;
alerts first (threshold rank, NEW chip), window bars with threshold ticks, daemon label, expired/
stale chips, reset countdown, forecast (labelled an estimate, with confidence and points/span basis,
or the daemon's reason when unknown), providers with quota-known/unknown chips, engine/model rows
with Today/7d/30d picker (total/in/out, cache read/write, turns/tools, cost + cost label) and the
cost-source line, daily stacked token chart (Canvas, last 14 days of the folded 30, unknown-ledger
days as baseline ticks), bots caps (unlimited labelled) with per-agent bars and queued/running/
sessions chips plus kill-switch chip. Pull-to-refresh plus a refresh button with instant pending
state; 30 s poll while visible. EN/CS strings by device language (`QuotaStrings` in
`data/Quota.kt`; the app has no string-resource i18n yet).

## Proof / unverified

- Pi: `pi/test_desk_usage.py` (real-shape whitelist, history folding + history-failure drop,
  unknown-stays-unknown, absent sections, disabled/ledger labels, agent list shape, daemon-error
  mapping) + full Pi suite green in the VM. The HTTP route test is skipped without fastapi in the
  VM and must run on the Pi/PC.
- Android: `QuotaTest.kt` covers parsing/formatting against the daemon shape, but there is no JDK
  in the VM, so nothing was compiled and no unit test was executed here. Compile, run
  `testDebugUnitTest`, and eyeball the screen at 360 dp / large font / CS on the PC/phone before
  calling it done.
- Live shape is proven only once the daemon half (mc-desk `3d1b619`) is deployed on the PC and the
  Pi relay + app are updated; until then the screen shows "not reported yet" sections.
