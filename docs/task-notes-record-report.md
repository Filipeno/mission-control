# Task Report: Record Class + Share Target + Upload Queue

## Summary
Implemented the "Record class" foreground recording service and UI, `audio/*` and `video/*` share-sheet target, persistent WorkManager-backed multipart upload queue to `<mc-desk base URL>/api/notes/upload`, and the `mc-desk` notes base URL setting (default `http://<mc-desk host>:17871`).

## Files Changed

### Added
- `android/app/src/main/java/cz/filip/missioncontrol/notes/NotesQueue.kt` — `NotesQueueStore` (JSON-backed persistent queue, local ISO-8601 `recorded_at` helpers, deletes local file only on `markSent`), and `NotesQueue` Compose-observable wrapper.
- `android/app/src/main/java/cz/filip/missioncontrol/notes/NotesUploader.kt` — streaming `multipart/form-data` POST to `<mc-desk base URL>/api/notes/upload` with `recorded_at`, optional `subject`, `file`, and `Authorization: Bearer <token>` from `Store.token`.
- `android/app/src/main/java/cz/filip/missioncontrol/notes/NotesUploadWorker.kt` — WorkManager `CoroutineWorker` with exponential backoff (`NetworkType.CONNECTED`, 15 s initial backoff, up to 5 automatic attempts before marking `FAILED` for manual retry).
- `android/app/src/main/java/cz/filip/missioncontrol/notes/RecordService.kt` — foreground service (`foregroundServiceType="microphone"`) recording AAC/m4a mono at 48 kbps (`44.1 kHz`) with start/pause/resume/stop, elapsed timer, and persistent notification controls so recording continues with the screen off.
- `android/app/src/main/java/cz/filip/missioncontrol/ui/RecordClassScreen.kt` — `RecordClassCard` (always visible on Home, even when the Pi is unreachable) and `RecordClassScreen` with recorder controls, optional subject field, and upload queue list (`queued` / `uploading` / `sent` / `failed` + retry/remove).
- `android/app/src/test/java/cz/filip/missioncontrol/notes/NotesQueueTest.kt` — 6 JVM unit tests covering queue persistence, 2xx file deletion, transient retry backoff and max-attempt failure, permanent 4xx handling, stale `UPLOADING` recovery, multipart upload fields/auth header against a local `HttpServer`, and ISO-8601 local offset formatting.

### Modified
- `android/gradle/libs.versions.toml` & `android/app/build.gradle.kts` — added `androidx.work:work-runtime-ktx`, `junit:junit`, and `org.json:json` (test).
- `android/app/src/main/AndroidManifest.xml` — added `FOREGROUND_SERVICE_MICROPHONE`, registered `.notes.RecordService`, and added `audio/*` + `video/*` `SEND` / `SEND_MULTIPLE` intent filters to `ShareActivity`.
- `android/app/src/main/java/cz/filip/missioncontrol/data/Store.kt` — added `DEFAULT_NOTES_URL` (`http://<mc-desk host>:17871`), `notesBaseUrl`, and `setNotesBaseUrl`.
- `android/app/src/main/java/cz/filip/missioncontrol/ui/SettingsScreen.kt` — added "Class notes (mc-desk)" card with URL field, Save, and Reset.
- `android/app/src/main/java/cz/filip/missioncontrol/ui/HomeScreen.kt` & `android/app/src/main/java/cz/filip/missioncontrol/MainActivity.kt` — wired `RecordClassCard` and `RecordClassScreen`.
- `android/app/src/main/java/cz/filip/missioncontrol/ShareActivity.kt` — added `MediaShareScreen` for `audio/*` and `video/*` shares, reading `recorded_at` from file/document/media last-modified metadata when available, copying to app storage, and queueing for upload.

## Build & Test Result
Command run (with `ANDROID_HOME=$env:LOCALAPPDATA\Android\Sdk`):
```
.\gradlew.bat testDebugUnitTest assembleDebug --no-daemon
```
All 6 unit tests in `NotesQueueTest` passed (`tests="6" skipped="0" failures="0" errors="0"`).

Last lines of Gradle output:
```
> Task :app:testDebugUnitTest
> Task :app:mergeProjectDexDebug
> Task :app:packageDebug
> Task :app:createDebugApkListingFileRedirect
> Task :app:assembleDebug

[Incubating] Problems report is available at: file:///D:/projekty/mission-control-rec/android/build/reports/problems/problems-report.html

BUILD SUCCESSFUL in 33s
45 actionable tasks: 14 executed, 31 up-to-date
```

## What Could Not Be Tested
- **Real Android device / emulator:** `RecordService` (`MediaRecorder` AAC/m4a mono capture, screen-off foreground service, notification actions, runtime `RECORD_AUDIO` permission flow) and `ShareActivity` receiving real `audio/*` / `video/*` intents from another app were not tested on a physical phone or emulator.
- **Live `mc-desk` server endpoint:** `<mc-desk base URL>/api/notes/upload` does not exist yet in this environment; end-to-end upload over home Wi-Fi / WireGuard against the actual daemon was not tested (the multipart request format was verified only against an in-process `HttpServer` in `NotesQueueTest`).
