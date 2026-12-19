# Stage10 extras contract (mc-pi relay)

Daemon: `internal/extras` + `/api/extras*` (mc-desk). Pi relays
sanitised, whitelisted fields only; app never sees the daemon token.

- `GET /api/extras` -> {captures, events, verifies, known_cost_usd,
  unknown_cost_rows} (tier 0, app bearer)
- `POST /api/extras/capture` {text, source} -> {ok, capture, deduped}
  (share sheet + phone capture; deduped while open)
- `POST /api/extras/route` {id, to:brainstorm|done|skipped|inbox}
  -> {ok, capture, brainstorm_prompt} (firewall-guarded daemon-side;
  a capture carrying a secret shape is refused, status unchanged)
- `GET /api/extras/digest?kind=morning|evening` -> {digest:{kind,text,inbox,last_verify}}
- No verify-run route from the phone: gate results are read-only in
  the app; running a check is main/session on the daemon.
- Palette: `open_capture|open_extras|open_timeline|open_digest|
  open_verify` are navigation rows from the one daemon registry
  (web Ctrl+K, TUI Ctrl+K, phone sheet); tier-H unchanged.
- Cost: known sums only; unknown-cost rows counted, never invented.
- Caps: `extras` in `/api/health` when the palette relay is configured.
