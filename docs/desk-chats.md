# Desk chats: starting mc-desk chats from the phone

The phone's "New chat" sheet starts a chat on mc-desk (the PC daemon) without the app ever holding a daemon
token. mc-pi relays exactly six calls, using the same `MCDESK_URL` / `MCDESK_TOKEN` pair as the Needs relay
(`pi/needs_hub.py`); the token stays in `mc-pi.env` and is never logged, echoed or sent to the phone.
Implementation: `pi/desk_hub.py` (+ routes in `pi/mcpi.py`). The Chats tab also lists the mc-desk chats
(summaries only) with each chat's AUTO state and toggle. Claude sessions keep their own list / send
(`GET /api/sessions`, `POST /api/sessions/{sid}/message` via the PC helper).

**AUTO mode** is per chat: with AUTO on, the daemon auto-allows the chat's tool approvals and the chat
decides its own questions instead of asking, so it can run overnight without babysitting. It can be armed
at creation (the sheet's AUTO toggle, `auto: true`) or toggled on a live chat from the Chats list.

Deploy order: **Pi before app** (an older Pi answers 404 on these routes; the app must treat that as
"update the Pi"). mc-desk must serve `GET /api/engines` / `GET|POST /api/chats` /
`POST /api/chats/{id}/auto` / `POST|GET /api/local/load` before these routes are useful.

## Routes (mc-pi, app bearer token required on all)

### `GET /api/desk/engines` → daemon `GET /api/engines`

Read-only, no signature (like `GET /api/needs`). Returns only known fields, types coerced and capped,
unknown daemon fields dropped:

```json
{"engines": [{"id": "claude", "label": "Claude", "good_for": "…", "available": true, "reason": "",
              "models": [{"id": "opus", "label": "Opus", "loaded": true}],
              "efforts": ["low", "medium", "high", "xhigh"], "default_model": "opus", "loaded_id": ""},
             {"id": "local", "label": "Local (on this PC)", "good_for": "", "available": true, "reason": "",
              "models": [{"id": "qwen36", "label": "Qwen3.6-35B abliterated", "loaded": false,
                          "note": "best coder/agent", "tok_s": [32, 40, 36], "ctx": 32768,
                          "spec": false, "tuned": true,
                          "bench": {"tests": [{"name": "…", "result": "…", "note": "…", "date": "2026-12-17"}],
                                    "speed_notes": "…", "good_for": "…"}}],
              "efforts": [], "default_model": "qwen", "loaded_id": "qwen"}],
 "folder_roots": ["D:\\projekty"]}
```

`reason` is `""` when the daemon sends none; `loaded` is `false` unless the daemon says `true`;
`efforts` keeps only `low|medium|high|xhigh`. `loaded_id` is on every engine (`""` when none is loaded).
The local engine lists every registry model, not only the loaded one. A model's optional registry fields
are passed through only when well-typed, otherwise dropped (never coerced, never an error): `note`
(≤ 200 chars), `tok_s` (≤ 8 finite numbers, each `0 < x < 10000`, short/mid/long context; a bool is not a
number, and one bad entry drops the whole field), `ctx` (int `0..10_000_000`), `spec` / `tuned` (only real
booleans, `false` included), `bench` (`tests` ≤ 20 rows of `{name, result, note?, date?}` with name and
result required, plus `speed_notes` / `good_for`; strings capped). All strings are control/bidi-stripped
and the daemon token is redacted; unknown daemon fields (e.g. `ncmoe`, paths) are dropped.

### `POST /api/desk/chats` → daemon `POST /api/chats`

Body (unknown fields refused with 400):

```json
{"engine": "codex", "model": "gpt-x", "folder": "D:\\projekty\\x", "title": "Fix it",
 "first_message": "fix the bug", "effort": "high", "auto": true, "mutation_id": "…", "ts": 0, "sig": "…"}
```

The six string content fields are required (`model`, `folder`, `title` and `effort` may be `""`); `auto`
is a bool arming AUTO mode from the first message. An old app that sends no `auto` still works: the signed
content is then the old six fields and no `auto` is forwarded.
Success: the daemon's status (201, or 200 on a deduped replay) with a sanitized
`{id, engine, model, effort, folder, title, state, auto}` — nothing else the daemon sent reaches the app.
The daemon's `auto` echo wins (a non-boolean echo is `502 relay_bad_response`); with no echo, the asked-for
value is reported.
A replayed successful `mutation_id` (same payload, within 10 minutes) returns the stored result with
`"deduped": true` added, without calling the daemon again.

### `GET /api/desk/chats` → daemon `GET /api/chats`

Read-only, no signature. Returns `{"chats": [{id, engine, model, effort, folder, title, state, auto, last_activity?}, …]}`
(≤ 100 rows, most recently used first — daemon order by `last_activity` desc, RFC3339 UTC, kept
through the relay; duplicate ids dropped, rows whose id the phone could not toggle back dropped).
Only known fields reach the app, strings cleaned/capped and the token redacted; `auto` is `true` only
when the daemon sent a real boolean.

### `POST /api/desk/chats/{id}/auto` → daemon `POST /api/chats/{id}/auto`

Toggles one live chat's AUTO mode. Body (unknown fields refused with 400):

```json
{"auto": true, "mutation_id": "…", "ts": 0, "sig": "…"}
```

Turning AUTO **on** is tier H (one fingerprint arms the chat); turning it **off** is tier 0 — no
fingerprint, `sig` is `""`, disarming never waits on a prompt (`tiers.chat_auto_tier`). Forwarded to the
daemon: exactly `{auto, mutation_id}`. Success is the daemon's status with `{id, auto}`; the daemon must
echo the same chat id and the requested `auto` bool (flat, or nested under `chat` as a summary) —
anything else is `502 relay_bad_response` and the signature is released, so the same signed body may
retry (the toggle is idempotent, the `mutation_id` dedupes). The same 10-minute mutation replay cache
as chats applies (its own cache).

### `POST /api/desk/local/load` → daemon `POST /api/local/load`

Loads a local model on the PC (the sheet's explicit "Load <model>" step; Start stays disabled until the
selected model is loaded). Body (unknown fields refused with 400):

```json
{"model": "qwen36", "mutation_id": "…", "ts": 0, "sig": "…"}
```

Tier H (see below). Before forwarding, the Pi fetches the daemon's `GET /api/engines` and validates
`model` against the **local** engine ids it received; an unknown id is `400 bad_args` and the daemon load
endpoint is not called. Forwarded to the daemon: exactly `{"model": "qwen36"}`. Success is the daemon's
202 with a sanitized `{state, model, loaded_id, error?}` where `state` is `loading` or `loaded` (the load
is async and takes tens of seconds; `loaded_id` is the model loaded right now, which may still be the
previous one). The same 10-minute mutation replay cache as chats applies (its own cache): a replayed
successful `mutation_id` returns the stored result with `"deduped": true` — that state may be stale, so
the app still polls the status route. Daemon `400` / `409` (e.g. `load_in_progress`,
`registry_unavailable`) / `429` (`rate_limited`) pass through with the daemon's envelope, redacted.

### `GET /api/desk/local/load` → daemon `GET /api/local/load`

Read-only, no signature. Returns the sanitized `{state, model, loaded_id, error?}` with `state` one of
`idle|loading|loaded|failed` (anything else from the daemon is `502 relay_bad_response`); `error` is
present only when the daemon sent one, capped and redacted. The app polls this (~2 s) while loading and
shows the failure reason on `failed`.

## Fingerprint: tier H, every time

Starting a chat creates a writer in a chosen folder with an arbitrary first message — the same class as a
new session in a non-default permission mode, so the 5-minute window key is never enough
(`tiers.new_chat_tier() == "H"`). The app signs (ECDSA P-256, as everywhere else):

```
desk-chat|<mutation_id>|<ts>|<sha256 hex of the canonical JSON of
                               {engine, model, folder, title, first_message, effort, auto}>
```

Arming AUTO at creation rides on that same fingerprint. Toggling AUTO on a live chat signs
`desk-chat-auto|<mutation_id>|<ts>|<sha256 hex of the canonical JSON of {chat_id, auto}>` at tier H;
turning it off is tier 0 (no signature).

Canonical JSON: sorted keys, separators `(",", ":")`, UTF-8, no ASCII escaping
(`needs_hub.content_hash`). `ts` is epoch seconds; the signature must be fresh (300 s) and is single-use,
so a replayed body is refused. Failure: `403 {"error": "fingerprint", "detail": "…", "tier": "H"}` and the
daemon is not called.

Loading a local model is also tier H, every time (`tiers.local_load_tier() == "H"`). A PC mode change
(`POST /api/system/pc-mode`, which can also switch the model) has no fingerprint tier today — app bearer
only — so there is no existing tier to reuse; a load through this relay restarts the local AI server and
evicts the loaded model, so the 5-minute window key is never enough. The app signs:

```
desk-local-load|<mutation_id>|<ts>|<sha256 hex of the canonical JSON of {model}>
```

Same freshness / single-use / 403 rules; on failure the daemon is not called at all (not even the engines
read).

## Validation on the Pi, before forwarding

- `engine` ∈ `claude|local|codex|gemini`; `effort` ∈ `""|low|medium|high|xhigh`.
- `title` ≤ 120 characters, no control characters.
- `first_message` may be `""` (empty ready chat, round 6i) or non-blank, ≤ 64 KiB of UTF-8, no control characters except tab/newline/CR.
- `model` ≤ 128 characters, no spaces, control characters or shell metacharacters, never starting with `-`
  (local names like `Qwen3.6-35B-A3B:q4` are fine).
- `folder`: `""` only for `local` (its folder is fixed by the daemon); otherwise an absolute Windows
  drive (`D:\…`), UNC (`\\pc\share\…`) or POSIX (`/…`) path (device paths `\\?\…` / `\\.\…` refused),
  ≤ 1024 characters, no control or bidi-override characters,
  no leading/trailing space. The Pi checks the shape only — the daemon enforces allowed roots and
  junction resolution, and validates engine/model/effort/title/first_message again.
- `mutation_id`: 8–128 of `[A-Za-z0-9_-]`, required. It is forwarded: the daemon dedupes the same
  id + payload and 409s a different payload; the Pi does the same for its 10-minute result cache
  (`409 mutation_id_reused`). On a retry after a lost response, reuse the `mutation_id` and re-sign.

For a local load, the same checks apply to its smaller body: `model` is required and non-empty with the
same shape rule as above, then must be one of the local engine ids from a fresh daemon `GET /api/engines`
(unknown → `400 bad_args`, load endpoint not called); `mutation_id` / `ts` / `sig` as above, with the
load's own 10-minute replay cache. The signature is released (the same signed body may retry) when nothing
was decided on the PC — daemon unreachable, a relay failure, or the Pi-side unknown-model refusal — but
**not** on a daemon `400`/`409`/`429` answer to the forwarded load: the daemon decided, so a retry (e.g.
after the rate limit) re-signs.

Forwarded to the daemon: exactly `{engine, model, folder, title, first_message, effort, auto, mutation_id}`
for a chat (`auto` omitted only for an old app that sent none), exactly `{auto, mutation_id}` for an AUTO
toggle, exactly `{model}` for a load, with `Authorization: Bearer <MCDESK_TOKEN>` and
`Content-Type: application/json`. No app headers are forwarded, redirects are not followed (a redirect
would carry the token to another host), timeout 15 s (8 s for the engine list and the load status), no
automatic retry.

## Errors (all `{"error": code, "detail": text}`, token always redacted, detail capped)

| Status | Code | Meaning |
|---|---|---|
| 400 | `bad_args` | Pi-side validation above (daemon not called; for a load, an unknown local model id — engines were read, the load endpoint was not called) |
| 400 / 409 / 429 | daemon's code | daemon refused (e.g. folder outside roots, engine unavailable, `load_in_progress`, load `rate_limited`); envelope passed through, redacted |
| 401 | — | no/invalid app bearer token |
| 403 | `fingerprint` (+`"tier": "H"`) | missing/stale/replayed/window-key signature; daemon not called |
| 404 | `not_configured` | `MCDESK_URL`/`MCDESK_TOKEN` unset on the Pi (same as Needs) |
| 409 | `mutation_id_reused` | same `mutation_id`, different payload |
| 502 | `relay_auth` | daemon refused mc-pi's token (its 401/403 never reach the app) |
| 502 | `relay_error` / `relay_bad_response` | daemon answered something unexpected (incl. a redirect, non-JSON, no chat id, a non-boolean or mismatched AUTO echo, an unknown load state) |
| 503 | `mc_offline` | daemon unreachable; the signature is released, so the same signed body may be retried |

## Round 6i: empty chat, queued messages, slash commands

- `first_message` may be `""`: the chat is created and preloaded (local: model load; CLI: spawn),
  landing `idle` = ready, title from project/model until the first user message. Whitespace-only
  is still refused by the Pi relay.
- Slash commands are a daemon registry: `GET /api/commands?engine=` (Pi: `GET /api/desk/commands`)
  returns `{commands:[{name,args,description,engines}]}`. Commands run daemon-side in Send
  (`/think`, `/tools` local; `/auto`, `/rename`, `/clear`, `/stop`, `/model`, `/help` everywhere;
  `/compact` Claude passthrough; unknown `/x` passes to the CLI, local gets a system row).
  Command-only input leaves a `system` event row, no user bubble, no AI turn.
- Queued messages: sending from web/phone while a turn runs queues daemon-side (persisted in
  `chat_queue`, cap 20, auto-send in order on turn end). Daemon routes:
  `GET /api/chats/{id}/queue`, `POST /api/chats/{id}/queue {text}` (send-or-queue),
  `POST /api/chats/{id}/queue/{qid} {action:edit|remove|move|send_now,text?,to?}`.
  Pi relay mirrors them under `/api/desk/chats/{id}/queue[/{qid}]` with signed mutations
  (add/edit/send_now tier M, move/remove tier 0). Hub callers keep old busy semantics unless
  `hub_chat_send queue:true`; `hub_chat_queue` / `hub_commands` are the tool forms.
