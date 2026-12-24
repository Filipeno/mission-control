# Command palette + artifacts (FEATURE-SPECS #3/#4)

Android + Pi side of the palette/artifacts round. Version **0.27.7 / 47**:
0.27.6/46 was already taken by three parallel rounds (round-design-s0,
round-usage, round6m-needs-plan), so this round bumped to the next patch;
the integrator may renumber when rounds merge.

Fingerprint policy (Filip 2026-12-18): every palette/artifacts action here is
tier 0 (no fingerprint). Tier H stays only key/device registration and
gate-config; the palette shows such rows locked and mc-pi refuses to run
them (`403 tier_h_refused`) even if the daemon offers them.

## Routes (app -> mc-pi -> mc-desk, same paths daemon-side)

| Route | What |
|---|---|
| `GET /api/palette?q=&limit=` | Fuzzy search; daemon ranks, app re-ranks client-side per keystroke |
| `POST /api/palette/run` | Run one everyday action (tier 0, signed envelope, mutation replay cache) |
| `GET /api/artifacts?chat_id=` | Artifact metadata list for one chat |
| `GET /api/artifacts/{id}?version=&chat_id=` | One artifact's metadata, per-chat scoped (owning chat_id required) |
| `GET /api/artifacts/{id}/download?version=&chat_id=` | Raw bytes, per-chat scoped, 25 MiB cap Pi- and app-side |

Health caps gain `"palette"` and `"artifacts"` when the relay is configured.

## Palette items

```json
{"items": [{"id": "chat:c-1", "kind": "chat", "title": "Fix it",
            "subtitle": "codex · running", "score": 90, "tier": "0",
            "action": {"type": "open_chat", "target_id": "c-1",
                       "params": {"chat_id": "c-1"}}}],
 "query": "fix"}
```

- `kind`: `chat | engine | command | needs | plan | graphify | artifact | action`
  (`action` = the locked tier-H rows).
- Navigation actions (app-side, Pi refuses to run them): `open_chat`,
  `new_chat` (params `engine`, `model`), `open_needs` (`needs_id`),
  `open_plan` (`needs_id`, `chat_id`), `open_artifacts` (`chat_id`,
  `artifact_id`), `open_graphify` (`path`; no app Graphify surface yet,
  the sheet shows the hit). Needs/plan rows carry the real id in
  `params.needs_id` with an empty `target_id` (daemon needs ids contain
  `:`). Item ids are Pi-whitelist-safe (slashes sanitised to `-`).
- Runnable actions (tier 0): `toggle_auto` (target = chat id,
  `params.auto` = target state, required), `load_model` (target = model id),
  `run_command` (target = command name, `params.chat_id` required,
  `params.args` optional; items may carry `args_required: "true"` and
  `args_hint` so the sheet asks first, and may omit `chat_id` so the sheet
  asks which chat), `queue_message` (target = chat id, `params.text`).
- Tier-H actions (`register_key`, `gate_config`, aliases, and slash commands
  named `gate-config`/`register-key`/…) are refused Pi-side before relay.
- AUTO on allows pending approvals at once (questions keep waiting for Filip): toggle rows carry
  `params.pending_count` (>0, or -1 = unknown) and say "answers N pending"
  in the title; an unconfirmed AUTO-on run (`toggle_auto`, `run_command`
  `/auto on`, queued `"/auto on"`) is refused `409 auto_pending_confirm`
  with the count, and only `params.confirm_pending: true` — sent after the
  sheet shows the count and Filip confirms — runs it.
- `q` ≤ 200 chars, `limit` 1–50 (default 30). Empty `q` = recents/everything
  the daemon wants first; the app floats its own recent picks on top.

Run body: `{action, target_id, params, mutation_id, ts, sig}` signed over
`palette-run|<mutation_id>|<ts>|<content_hash({action,target_id,params})>`
(sig may be `""`, tier 0). Pi forwards exactly
`{action, target_id, params, mutation_id}`; the daemon must answer
`{ok: true, action, target_id, detail?}` echoing the ask, else 502.

## Artifacts

```json
{"chat_id": "c-1", "artifacts": [
  {"id": "a-1", "chat_id": "c-1", "title": "Report", "kind": "html",
   "mime": "text/html", "filename": "report.html", "size": 1234,
   "version": 2, "network_allowed": false,
   "versions": [{"version": 1, "size": 10, "created_at": "…Z", "sha256": "…"},
                {"version": 2, "size": 1234, "created_at": "…Z", "sha256": "…"}],
   "created_at": "…Z", "updated_at": "…Z"}]}
```

- `kind`: `md | html | code | image | diff | table | pdf | text | other`.
- Caps: 25 MiB per artifact (spec), 512 MiB per project, plus global
  2 GiB / 2000 artifacts daemon-side (project is a free-form label;
  inventing project names mints no new space), list 100, versions 50. Over-cap metadata
  is a 413 before any byte moves; an over-cap body is refused mid-relay.
- Download answers carry the metadata mime + sanitised filename,
  `Content-Disposition: attachment`, `nosniff`, `Content-Security-Policy:
  sandbox`, `Cache-Control: no-store`. No public links are minted.
- HTML preview (app): sandboxed WebView, opaque origin (null base URL, never
  same-origin), scripts allowed, file/content access and storage off,
  navigation out blocked, **no network by default** (requests intercepted +
  injected CSP `default-src 'none'`). Only artifacts the daemon marks
  `network_allowed: true` get a per-preview network switch (default off).
- md/diff/code/text/table/image preview natively; pdf/other download/share.
  Share/open go through the FileProvider; Download writes MediaStore Downloads.

## Daemon side (mc-desk, built + integrated)

Canonical daemon shapes stay `{ok,query,actions:[flat],sources}` for
`GET /api/palette?q=&limit=&chat_id=` (limit 1–200) and
`POST /api/palette/run {id,args}` -> `{ok,action:{...},result}`.
Integration adds, from the same registry: an `items` projection in the
shape above, and acceptance of the client run shape
{action,target_id,params,mutation_id}` -> `{ok,action,target_id,detail,
result}`. A direct phone key may use ONLY the client shape (canonical
`{id,args}` is main/session only, `403 phone_client_shape_only`, so the
phone key cannot create chats or queue arbitrary slash text), must send
`mutation_id`, and the daemon dedupes it (replay `deduped:true`, reuse
with a different payload 409, errors uncached). Client targets resolve
through the daemon registry. Phone artifact reads are per-chat: list
requires `chat_id`, sub-reads require a matching `chat_id` (else 404).
Registry rows include per-chat `toggle_auto` (params.auto = target state)
and `queue_message`, and `load_model` for local-engine models. The
unscoped "Open artifacts" door is not projected (phone artifacts are
per-chat). Tier-H statics project as kind `action` with types
`register_key` / `gate_config` / `auto_approve_config`, tier `H`.

Artifacts: daemon View carries canonical `bytes` (all versions),
`latest_version`, `versions[].n/bytes` beside the aliases above —
`size` = named/latest version bytes, `version`, `filename`,
`network_allowed: false` (always; no network toggle this round),
`versions[].version/size`, bare `mime` (no charset). List echoes
`chat_id`; `GET /api/artifacts/{id}?version=` returns that version's
metadata (content inline <=1 MiB, dropped by the Pi sanitiser).
Web uses `?tag=plan` for plan outputs and
`/versions/{n}` + `/preview|download?version={n}`.
