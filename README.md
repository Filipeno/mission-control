# Mission Control

A native Android control panel (Kotlin + Jetpack Compose) for a home setup: wake and sleep a PC, watch and steer
Claude Code sessions, answer their questions and permission requests with a fingerprint, docs and checklists,
and a system overview. A second host, the laptop, has its own tile (wake, open an app on the PC, mode,
clipboard, notifications): see `docs/laptop-host.md`.

| Folder | What it is |
|---|---|
| `android/` | The phone app (Gradle project, minSdk 26) |
| `pi/` | `mc-pi`, a small FastAPI service for a Raspberry Pi (`deploy.sh` installs it) |
| `pc/` | `mc-pc`, the Windows helper (PowerShell + Python) that reads Claude sessions and talks to the Pi |
| `docs/` | Plans, research and mockups per stage |
| `tools/release.ps1` | Builds a public APK and publishes a GitHub release |

## Setup (short)
1. Pi: copy `pi/mc-pi.env.example` to `mc-pi.env`, then run `pi/deploy.sh`.
2. PC: copy `pc/mc-pc.json.example` to `pc/mc-pc.json`, fill it in, run `pc/install-mc-pc.ps1`.
3. Phone: build with `android/gradlew assembleDebug`, or install a release APK and enter the Pi address at login.
   Machine-specific addresses go in `android/mc.local.properties` (git-ignored).

No addresses, tokens or keys are stored in this repository.

## Fingerprint tiers
Filip 2026-12-18: no fingerprint for everyday actions, only for really important stuff. `mc-pi` decides
(`pi/tiers.py`); the app bearer token still gates every route, and a signature, if sent, must still be valid:
- **0, no fingerprint:** everything everyday — approval answers, messages, new sessions (any permission
  mode) and mc-desk chats, queued messages and slash commands, AUTO arm/disarm, local model load / pc-mode,
  proposal/doc/skola starts, usage actions, laptop host actions.
- **H, every time:** only key/device registration (replacing or vouching a signing key) and changing
  auto-approve (gate-config). Unknown or malformed actions stay H fail-closed.
- **M, 5-minute window:** no everyday action requires it any more; the window key machinery stays for the
  H routes above. The destructive-command classifier (`risk_tier`) is not a fingerprint tier: it only stops
  an always-allow rule auto-allowing a destructive command.

The window key is only accepted after the every-time key vouched for it. A login's first key is taken as is; a different
key later (new fingerprints enrolled) needs a new login, so a stolen token cannot plant its own key.

## Approval key (signed writes)
The phone holds a second key that signs without a prompt and cannot leave it (`mc_tap_key`). The app signs every write
with it, and on the one Run tap also the exact admin command shown on the card. So the login token or password alone
changes nothing once the Pi enforces, and only that phone can approve an elevated command on the PC.

- Allow a new phone on the Pi: `.venv/bin/python mcpi.py tap-key-allow <fingerprint>` (the app shows it in Settings).
- `tap-status`, `tap-key-list`, `tap-key-remove <fingerprint>`, `tap-enforce on|off` (same command). `off` lets unsigned
  writes pass again; a key file that cannot be read refuses everything.
- The PC's admin helper pins the same key when it is installed (mc-desk, `scripts/install-admin-helper.ps1`).
- A lost phone: `token-revoke`, `tap-key-remove`, then reinstall the admin helper with the new phone's key.

## Open Bitwarden on PC
System screen, "Open Bitwarden on PC": the PC helper starts Bitwarden desktop, or brings its window to the front, and the
phone gets a notification: choose "Log in with device" there, then approve in the Bitwarden app on the phone.
Mission Control never calls Bitwarden or Vaultwarden APIs and never touches vault data or secrets; it only opens the app.
For "Log in with device" to appear, set the desktop app's vault timeout action to "Log out" (a locked vault asks for the
master password instead). Always compare the fingerprint phrase on the PC with the one in the phone's approval request.
Check without opening anything: `pc\mc-pc.ps1 -TestBitwarden`.

## Updates
The app checks the latest GitHub release (`mission-control.json` + `mission-control.apk`), shows the installed version in
Settings, and installs a newer one after Android's own confirmation. To publish: bump `versionCode` and `versionName`
in `android/app/build.gradle.kts`, then run `tools/release.ps1 -Notes "what changed"`.

Release APKs are signed with a debug key, so only updates built on the same machine install over each other.

## UI check before every release
Phones differ: Filip's runs a larger display size and font than the default emulator. Before releasing any UI change, check the
screens on the emulator (`adb shell wm density 480` = 360 dp wide on the 1080 px AVD, `wm density 440` = 393 dp,
`adb shell settings put system font_scale 1.3`), light and dark, with the fake mc-pi (canned data, no real data). The worst case is
**360 dp + font scale 1.3**. Nothing may overflow, clip or break a word letter by letter.
Rules in code: a row of buttons or chips is a `FlowRow` (or weighted with `maxLines`), never a bare `Row`; button text is
`maxLines = 1` (or 2 for two-word labels) with a minimum height, never a fixed height; fixed-size bars (bottom tabs, segment
bars, the header overline) use `CapFontScale`. Reset the emulator afterwards: `wm density reset`, `settings put system font_scale 1.0`.
