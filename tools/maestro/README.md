# Maestro flows + fake mc-pi fixture (queue 6j)

Automation tags shipped in the app: root `testTagsAsResourceId` +
`mc-tab-<title>` / `mc-palette-fab` (v0.27.33) and per-window
`mc-sheet-*` / `mc-dialog-*` via `Modifier.mcTag` (v0.27.34, 27 sites).
These flows are the first consumers; they have NOT yet been run on an
AVD (Maestro not installed on the PC as of 2026-12-20) — treat a green
run as still owed, not proven.

## Run (one AVD)

1. Start the fixture on the PC: `python tools\maestro\fake-pi.py`
   (loopback 8780; emulator sees it as `http://10.0.2.2:8780`).
   It accepts any non-empty password and logs every other `/api/*`
   call, which is the list of response shapes still to flesh out.
   Never expose it beyond loopback.
2. Install Maestro (https://maestro.mobile.dev) and boot one AVD with
   the current APK installed.
3. `maestro test tools/maestro/flows/00-login.yaml` then
   `01-tabs.yaml`, `02-palette-sheet.yaml` (state carries over).

## Flows

- `00-login.yaml` — clear state, point Pi address at the fixture, log
  in, land on Overview tab tag.
- `01-tabs.yaml` — tap all six `mc-tab-*` tags, palette FAB visible.
- `02-palette-sheet.yaml` — open palette, assert `mc-sheet-palette`,
  back out. This is the sheet-window tag proof.
