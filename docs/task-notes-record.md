# Task (agy): record button + share target for class recordings

Repo: this folder (Mission Control Android app, branch notes-record). Read README.md, PLAN.md and android/ first. Follow the app's existing style.

## Goal
Filip records a class on his phone, and the recording reaches the mc-desk daemon on his PC. The PC then transcribes it and writes notes (the server side is being built separately).

## What to build
1. **Record button.** A "Record class" screen or card in the app:
   - Start, pause and stop, with elapsed time shown.
   - Records AAC/m4a mono, 32-64 kbps, and keeps recording with the screen off: a foreground service with a notification.
   - On stop, saves to app storage with a recorded_at start time (ISO, local time zone) and queues the file for upload.
2. **Share target.** The app accepts audio/* and video/* from Android's share sheet: the phone's recorder app, files and so on. The file is copied in and queued the same way, with recorded_at taken from the file's last-modified time when known.
3. **Upload queue.**
   - POST multipart to `<mc-desk base URL>/api/notes/upload`. Fields: `file`, `recorded_at`, an optional `subject`. Auth: the same device/bearer token the app already uses for its PC calls. Look for how the app reaches the PC today; never hard-code tokens.
   - Retries with backoff (WorkManager or whatever the app uses), working over home Wi-Fi or WireGuard.
   - Shows each item's state: queued / uploading / sent / failed + retry. Deletes the local copy only after a 2xx response.
4. **Settings field:** the mc-desk notes base URL, default http://<mc-desk host>:17871.

## Rules
- No secrets in code, logs or commits. No release or publish, no version bump: Claude checks the work and Filip decides on releases.
- Stay in android/ (plus docs/ if needed). Don't touch pc/ or pi/.
- Build: run the existing Gradle build (find the command in README or tools/). It must compile; add unit tests for the upload queue logic where the app has a test setup.

## Return
A short report in docs/task-notes-record-report.md: the files changed, the build result (paste its last lines), and what you could NOT test (a real phone, the server endpoint not existing yet).
