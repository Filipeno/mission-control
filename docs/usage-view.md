# Usage view (Systems > Usage)

The phone side of the Claude usage guard. The guard (a separate PC job) keeps `D:\ai-hub\state\usage-guard.json`: the
5-hour and weekly limits, one row per running chat (context %, model, flags, suggestion), its settings, the connector
catalog and an event feed. This feature shows that file on the phone, lets Filip change the guard's settings, sends
"hand off / switch model / connector" requests to a chat, and pushes a notification when a NEW warning appears.

Entry point: **Systems tab > Usage** (4th segment of the Systems tab: two taps). The existing **More > Usage** is the
older plan/helper-usage screen and is unchanged. Warning notifications open this screen (`tab: 5`, see `Tabs.fromPi`).

## What the screen shows (`ui/UsageScreen.kt`)
- Two gauges (5-hour, weekly): arc, percent, "resets in 2 h 05 min". Green below (warn - 20), amber from there, red from the
  warn threshold (`limit_warn_5h` / `limit_warn_7d`, default 70 / 80). A tick marks the threshold.
- "Saved today": hand-offs and blocked Opus turns since local midnight (counted by the Pi from the guard's own `events`).
- One card per chat: title, model badge (Opus = red), context bar (green < 30, amber 30 to 40 inclusive, red > 40), turns,
  flags. Buttons: **Hand off now**, **Switch to Sonnet** (not shown for Sonnet/Haiku chats), **Allow Opus** (Opus chats;
  after it the button reads "Opus allowed - block"). Message buttons are disabled for chats the phone cannot type into.
- Guard settings: Auto-handoff, Block Opus (switches); context warning, 5-hour and weekly warning (sliders, sent when the
  finger lifts).
- Connector chips: green dot = on (always loaded), grey = off; tool count; **heavy** (amber) when more than 40 tools.
  Tap a chip -> choose the chat to turn it on (or off) in.
- Event feed (newest 15).
The screen polls `GET /api/usage` every 3 s while it is open; that also makes mc-pc report every ~4 s (30 s otherwise).

## Pi endpoints (`pi/usage_hub.py`, routes in `pi/mcpi.py`; app token unless noted)
| Route | What |
|---|---|
| `POST /api/pc/usage` (PC token) | the PC's snapshot (below). Needs no other change on the PC side of the API |
| `GET /api/usage` | `{exists, live, pc_online, has_key, age_s, limits, sessions[], settings, connectors{always_on, catalog[], heavy_tools}, events[], saved_today{handoffs, blocked}, change{state, detail}}`. `sessions[]` adds `can_message` (a running Claude Desktop session the phone may type into) and `opus_allowed`; `catalog[]` adds `on`, `heavy`. `live` = the snapshot is under 2 min old |
| `POST /api/usage/settings` | body with any of `auto_handoff` (bool), `opus_block` (bool), `ctx_warn_pct`, `limit_warn_5h`, `limit_warn_7d` (1-100). 400 on anything else. No fingerprint (like `/api/system/auto-mode`). The Pi shows the new values at once; `change.state` goes `requested` -> `done` / `failed` |
| `POST /api/usage/action` | `{session, action, connector?}` plus `ts`/`sig` for message actions. `action`: `handoff`, `switch_model`, `connector_on`, `connector_off` (typed into the chat) and `allow_opus`, `block_opus` (setting change, no signature) |

Errors: 400 bad input, 403 bad / missing signature, 409 PC helper offline, guard not reporting, or the chat is not a running
Claude Desktop session.

### Actions and messages
The Pi types these into the chosen chat through the existing session-message path (`SessionsHub._type`, the same queue
item as a message from the Claude tab); the text is built on the Pi from fixed templates, never from the request:
- `handoff`: `Mission Control: run the handoff skill now. (Sent from the Usage view on my phone.)`
- `switch_model`: `Mission Control: switch this chat to Sonnet low (model sonnet, effort low), then carry on. (...)`
- `connector_on` / `connector_off`: `Mission Control: turn on|off connector <name> for this chat. (...)`
Whitelists: the chat must be in the guard's list AND a running local Claude Desktop session (`SessionsHub.find_live`
matches the guard's id against the session id, its `local_...` id, or that id without `local_`); the connector name must
be in the guard's `catalog`. Anything else is refused before a signature is spent.

### Fingerprint
Following the existing patterns: **settings and Allow/Block Opus: no fingerprint**; **message actions: tier M** (the
5-minute window key, exactly like sending a message from the Claude tab). Signed string:
`usage|<action>|<session id>|<connector or empty>|<ts>` (`UsageLogic.signedString` in Kotlin, `UsageHub.signed_string` on the Pi).

### Notifications
The Pi looks at every snapshot (the PC sends one every 30 s even with the app closed). A notification (`kind usage-warn`,
category system, same event stream/push as the health alerts) goes out when a flag turns on that was off:
- a chat's `context_high`, `opus`, `limit_high` flag (chat title + context % in the text);
- 5-hour percent >= `limit_warn_5h`, weekly >= `limit_warn_7d` (read from the guard's settings, not hard-coded);
- a new `block` event (an Opus turn was blocked), only if it is under 10 min old.
Dedupe: only on off -> on, and at most one per (chat, flag) per 30 min (limits are keyed globally). The state is saved
in `usage-notified.json`, so a Pi restart does not repeat them. At most 5 notifications per snapshot.

## PC side (`pc/mc_usage.py`, `pc/mc-pc.ps1`)
- `python -I mc_usage.py snapshot` prints the guard file as JSON with **every time converted to unix seconds** (the Pi runs
  Python 3.10: `fromisoformat` cannot read a trailing `Z`), sizes capped, only the six known settings. A missing file gives
  `{"exists": false}`; nothing is invented. `mc-pc.ps1 -TestUsage` prints it without sending.
- mc-pc sends it to `/api/pc/usage` every 30 s, every 4 s while the Pi says `usage_watch`; after a failure it waits 5 min.
- `usage-settings` queue item -> `mc_usage.py settings-write` (patch in env `MC_ITEM`): validates, **re-reads the file right
  before writing, changes only** `auto_handoff`, `ctx_warn_pct`, `opus_block`, `opus_allowed_sessions`, `limit_warn_5h`,
  `limit_warn_7d` (inside `settings`; unknown keys inside `settings` and every other top-level key stay as the guard wrote
  them), writes a temp file next to it and `os.replace`s it (retried 6 x 150 ms on `PermissionError`). It never creates a
  missing file. Allow/Block Opus are `opus_allowed_add` / `opus_allowed_remove` patches applied to the fresh list.
- Known limit: the guard and mc-pc could write the same moment; the window is the few milliseconds between re-read and
  replace. If the guard can take a lock or re-read before writing, that closes it.

## Switches (per-chat tool servers)
Inside the same screen, between the guard settings and the connectors: which tool servers (mc-desk's `tool-catalog.json`,
switched per chat with the `hub_tools` MCP tool) are on in each running Claude chat, with the catalog blurb, the lease left
or "permanent", and an **Off** button, then the last changes from `tool-switch.log`. It only takes a tool away, so Off needs
no fingerprint (like the guard settings). Off applies from the chat's next message: mc-desk restarts the chat with `--resume`.
- mc-desk adds a `switches` object to the usage snapshot it posts to `/api/pc/usage` (`{chats: [{id, title, servers: [...]}],
  log: [...]}`, times as unix seconds). The Pi keeps it apart from the guard snapshot, so it still arrives when the guard file
  is missing. Chats with no server on are left out; `mc-desk` itself (always on) is never listed. Local-model chats are skipped.
- `GET /api/switches` (app token): `{known, live, pc_online, age_s, chats, log (newest first), change}`. It counts as the
  screen being open, so the PC reports every ~4 s. `known` false = mc-desk has not sent switches (old PC side): the app hides the section.
- `POST /api/switches/off` `{chat, server}` (app token; 409 when the PC helper is offline or the server is not on for that chat
  any more): queues inbox item `switch-off` (`id` = chat, `name` = server). mc-desk calls `UndoTool`: a default-on server gets a
  permanent off override, any other loses its override; it logs action `undo`, who `phone`, and answers `{ok, detail}` as the
  item result (`change.state` requested / done / failed). The Pi also drops the server from its copy at once.
- Leases live in mc-desk memory only. A chat restart or daemon restart reverts leased servers (logged `revert`).
- Tests: `pi/test_usage_http.py::test_switches`, mc-desk `TestSwitchStateAndUndo`, `TestSwitchOffItem`, Android `SwitchesTest`.

## Deploying (nothing was deployed from this branch)
1. PC: nothing to install except pulling the branch: `pc/mc_usage.py` is new, `pc/mc-pc.ps1` changed. Restart the mc-pc task
   (`install-mc-pc.ps1` registers it). An old Pi without the route just logs `usage: ...` once per 5 min.
2. Pi: `cd pi && ./deploy.sh` (it now also copies `usage_hub.py`). No new pip packages: Python 3.10 stdlib only; `requirements.txt`
   is unchanged (fastapi / uvicorn / pydantic wheels as before). Deploy the Pi and the PC in either order.
3. Phone: build and install the APK (`android/gradlew.bat -PcliBuild assembleDebug`; Java 17+, e.g. Android Studio's `jbr`).
   An app without this change simply does not show the screen; an old Pi makes the new app show an error card.
4. Until the guard writes `usage-guard.json` the screen shows "The usage guard has not reported yet".

## Tests
- `python -m unittest pc/test_mc_usage.py pi/test_usage_hub.py` (fixture = a realistic `usage-guard.json` built inside the tests).
- `pi/test_usage_http.py`: routes through FastAPI's TestClient (skipped when fastapi / httpx are missing, like `test_host_http.py`).
- Android: `UsageTest` (parsing, band boundaries 30 / 40, countdown, signed string), `TabsTest`.
