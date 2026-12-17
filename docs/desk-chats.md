# Desk chats: starting mc-desk chats from the phone

The phone's "New chat" sheet starts a chat on mc-desk (the PC daemon) without the app ever holding a daemon
token. mc-pi relays exactly two calls, using the same `MCDESK_URL` / `MCDESK_TOKEN` pair as the Needs relay
(`pi/needs_hub.py`); the token stays in `mc-pi.env` and is never logged, echoed or sent to the phone.
Implementation: `pi/desk_hub.py` (+ routes in `pi/mcpi.py`). Chat list / send are not duplicated here: Claude
sessions already have `GET /api/sessions` and `POST /api/sessions/{sid}/message` (via the PC helper).

Deploy order: **Pi before app** (an older Pi answers 404 on these routes; the app must treat that as
"update the Pi"). mc-desk must serve `GET /api/engines` / `POST /api/chats` before either is useful.

## Routes (mc-pi, app bearer token required on both)

### `GET /api/desk/engines` → daemon `GET /api/engines`

Read-only, no signature (like `GET /api/needs`). Returns only known fields, types coerced and capped,
unknown daemon fields dropped:

```json
{"engines": [{"id": "claude", "label": "Claude", "good_for": "…", "available": true, "reason": "",
              "models": [{"id": "opus", "label": "Opus", "loaded": true}],
              "efforts": ["low", "medium", "high", "xhigh"], "default_model": "opus"}],
 "folder_roots": ["D:\\projekty"]}
```

`reason` is `""` when the daemon sends none; `loaded` is `false` unless the daemon says `true`;
`efforts` keeps only `low|medium|high|xhigh`.

### `POST /api/desk/chats` → daemon `POST /api/chats`

Body (unknown fields refused with 400):

```json
{"engine": "codex", "model": "gpt-x", "folder": "D:\\projekty\\x", "title": "Fix it",
 "first_message": "fix the bug", "effort": "high", "mutation_id": "…", "ts": 0, "sig": "…"}
```

All six content fields are strings; `model`, `folder`, `title` and `effort` may be `""`.
Success: the daemon's status (201, or 200 on a deduped replay) with a sanitized
`{id, engine, model, effort, folder, title, state}` — nothing else the daemon sent reaches the app.
A replayed successful `mutation_id` (same payload, within 10 minutes) returns the stored result with
`"deduped": true` added, without calling the daemon again.

## Fingerprint: tier H, every time

Starting a chat creates a writer in a chosen folder with an arbitrary first message — the same class as a
new session in a non-default permission mode, so the 5-minute window key is never enough
(`tiers.new_chat_tier() == "H"`). The app signs (ECDSA P-256, as everywhere else):

```
desk-chat|<mutation_id>|<ts>|<sha256 hex of the canonical JSON of
                               {engine, model, folder, title, first_message, effort}>
```

Canonical JSON: sorted keys, separators `(",", ":")`, UTF-8, no ASCII escaping
(`needs_hub.content_hash`). `ts` is epoch seconds; the signature must be fresh (300 s) and is single-use,
so a replayed body is refused. Failure: `403 {"error": "fingerprint", "detail": "…", "tier": "H"}` and the
daemon is not called.

## Validation on the Pi, before forwarding

- `engine` ∈ `claude|local|codex|gemini`; `effort` ∈ `""|low|medium|high|xhigh`.
- `title` ≤ 120 characters, no control characters.
- `first_message` non-blank, ≤ 64 KiB of UTF-8, no control characters except tab/newline/CR.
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

Forwarded to the daemon: exactly `{engine, model, folder, title, first_message, effort, mutation_id}`
with `Authorization: Bearer <MCDESK_TOKEN>` and `Content-Type: application/json`. No app headers are
forwarded, redirects are not followed (a redirect would carry the token to another host), timeout 15 s
(8 s for the engine list), no automatic retry.

## Errors (all `{"error": code, "detail": text}`, token always redacted, detail capped)

| Status | Code | Meaning |
|---|---|---|
| 400 | `bad_args` | Pi-side validation above (daemon not called) |
| 400 / 409 | daemon's code | daemon refused (e.g. folder outside roots, engine unavailable); envelope passed through |
| 401 | — | no/invalid app bearer token |
| 403 | `fingerprint` (+`"tier": "H"`) | missing/stale/replayed/window-key signature; daemon not called |
| 404 | `not_configured` | `MCDESK_URL`/`MCDESK_TOKEN` unset on the Pi (same as Needs) |
| 409 | `mutation_id_reused` | same `mutation_id`, different payload |
| 502 | `relay_auth` | daemon refused mc-pi's token (its 401/403 never reach the app) |
| 502 | `relay_error` / `relay_bad_response` | daemon answered something unexpected (incl. a redirect, non-JSON, no chat id) |
| 503 | `mc_offline` | daemon unreachable; the signature is released, so the same signed body may be retried |
