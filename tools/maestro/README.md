# Maestro flows + fake mc-pi fixture (queue 6j)

Since 28 Dec the bar is Home / Chats / Projects / More and requests are answered on Home (`mc-tab-home`;
flow 77 and the `home-none` / `home-two` / `home-five` scenarios cover it). Before that, with "Chats first": old Home and Devices steps are
`mc-tab-chats` and `mc-tab-more` + `mc-gear-hardware`, row menus are a long press on `mc-chats-row-<id>`,
and "New session" is `mc-new-chat` + `mc-new-chat-more`. Older notes below use the old names.

Automation tags shipped in the app: root `testTagsAsResourceId` +
`mc-tab-<title>` / `mc-palette-fab` (v0.27.33), per-window
`mc-sheet-*` / `mc-dialog-*` via `Modifier.mcTag` (v0.27.34, 27 sites),
and `mc-login-url` / `mc-login-url-clear` / `mc-login-password` /
`mc-login-submit` (v0.27.35), and the D40 field/button tags
(`mc-palette-input/clear/close`, `mc-chats-search(-clear)`, composer,
approval, docs/todo/extras/settings/agents fields; v0.27.38-v0.27.41,
84 mcTag ids in source).

Proven on the PC AVD (Medium_Phone_API_37.0) 2026-12-20 with Maestro
2.14.0 (`C:\Users\filip\maestro\maestro\bin\maestro.bat`, JDK 17):
all three flows rc 0 — login against the fixture (incl. battery-exemption
Allow), all six tabs, palette sheet tag + back out.
Re-run 2026-12-21 on the v0.27.41 debug APK: flows 00-03 all rc 0,
incl. new 03-field-tags (palette input/clear/close + chats
search/clear tapped by D40 id alone). The run also caught
a real crash: HomeScreen strict `getJSONObject("pc")` on a partial
`/api/home` reply; sections are now `optJSONObject` and the fixture
serves the home shape.

## Run (one AVD)

1. Start the fixture on the PC: `python tools\maestro\fake-pi.py`
   (loopback 8780; emulator sees it as `http://10.0.2.2:8780`).
   It accepts any non-empty password and logs every other `/api/*`
   call, which is the list of response shapes still to flesh out.
   Never expose it beyond loopback.
2. Boot one AVD with the current APK installed. Maestro needs
   Java 17+ (`JAVA_HOME` to a JDK 17) and `MAESTRO_CLI_NO_ANALYTICS=1`
   keeps it quiet.
3. `maestro test tools/maestro/flows/00-login.yaml` then
   `01-tabs.yaml`, `02-palette-sheet.yaml`, `03-field-tags.yaml`,
   `04-clickable-tags.yaml`, `05-settings-tags.yaml`,
   `06-chats-archived.yaml`, `07-gear-pages.yaml`,
   `08-projects-pages.yaml`,
   `09-home-chats-devices.yaml`,
   `10-needs-fixture.yaml`,
   `11-chats-search.yaml`,
   `12-palette-fixture.yaml`,
   `13-session-fixture.yaml`, `14-slash-fixture.yaml`,
   `15-queue-fixture.yaml`, `16-checkpoints-fixture.yaml`,
   `17-checkpoint-modes-fixture.yaml`, `18-artifacts-fixture.yaml`
   (state carries over).

## One pass of everything

`POST /fixture/reset` before each flow puts the fake back (some flows change its rows).
Scenarios (`flows/scenario.js`): `pair`, `dead`, `hub`, `gates`, `down` for flows 68-76; flow 65 turns its
long name on by itself (`flows/long.js`). Answer buttons wait out a move, so flows run `wait.js` before tapping one.

## Flows

- `00-login.yaml` — clear state, clear the prefilled Pi address with
  the field's clear button, point it at the fixture, log in, allow
  battery exemption, land on Home. (Maestro `eraseText`
  is a no-op in this Compose field and `inputText` prepends.)
- `01-tabs.yaml` — Home, Chats, Projects, Devices, the gear, the six + New entries and
  the search button.
- `02-palette-sheet.yaml` — open palette, assert `mc-sheet-palette`,
  hide keyboard, back out. This is the sheet-window tag proof.
- `03-field-tags.yaml` — D40 ids: palette input + clear + close,
  chats search + clear, back to Home.
- `04-clickable-tags.yaml` — Devices > PC mode and services, scroll to `mc-system-shot`,
  back arrow to Devices.
- `05-settings-tags.yaml` — gear > Notifications and app (`mc-gear-settings`);
  `mc-settings-muted` + scroll to `mc-settings-update-check`.
- `06-chats-archived.yaml` — Chats tab: fixture `/api/desk/chats`
  pinned/recent rows visible, archived row hidden until
  `mc-chats-archived-toggle` expands it (scrolls to the row, it
  renders below the fold), toggle again collapses. Proven
  2026-12-21, flows 00-06 rc 0.
- `07-gear-pages.yaml` — every gear row and the three Limits pages open and go back.
- `08-projects-pages.yaml` — Ideas, one project ("Do it" asks first, cancelled),
  Documents, Plans, School.
- `09-home-chats-devices.yaml` — Home to-do and activity, "Starts later" and the queue,
  the Sleep confirmation and the device lab. Fixture rows are in `PLACES` in `fake-pi.py`.
- `10-needs-fixture.yaml` — Needs tab against fixture `/api/needs`
  synthetic approval + question rows (health caps `needs`): Approvals
  group card, `mc-needs-add-reason` expands `mc-needs-reason`,
  Questions group with option labels and `mc-needs-other`. Rendering
  only, Allow/Deny/Send never tapped. Card titles carry a relative-age
  suffix, so title selectors are regexes. Proven 2026-12-21,
  flows 00-10 rc 0 (cold boot `-no-snapshot`; snapshot load hung
  emulator-5554 offline for 60 boot checks that day).
- `11-chats-search.yaml` — Chats search filter against fixture rows:
  typing "pinned" keeps the pinned row and hides the recent row,
  Clear restores it (scrolls to it). Keyboard must be hidden before
  asserting filtered rows, and `hideKeyboard` must not run when the
  keyboard is already hidden — it acts as Back and exits the app
  (both caught 2026-12-21). Proven 2026-12-21, flows 00-11 rc 0.
- `12-palette-fixture.yaml` — palette search against fixture
  `/api/palette?q=` (chat + engine rows, q substring-filtered
  server-side; client `PaletteFuzzy.rank` never drops server items,
  so the filter proof is the server reply): typing "chat" keeps the
  chat row and hides the engine row, Clear restores both. Rows never
  tapped (no run/nav). Proven 2026-12-21, flows 00-12 rc 0.
- `13-session-fixture.yaml` — session open against fixture
  `/api/sessions/{id}` (session kind desktop, user + claude rows) and
  `/api/desk/chats/{id}/queue` (empty): tapping the pinned chat row
  renders both rows, Retry/Fork chips and `mc-composer`; back returns
  to the chats list. Rendering only, Retry/Fork/Send never tapped.
  Proven 2026-12-21, flows 00-13 rc 0.
- `14-slash-fixture.yaml` — composer slash menu against fixture
  `/api/desk/commands?engine=` (think + help, engine-filtered):
  typing "/th" in the pinned chat filters to the think row only
  (`mc-session-slash-think`), tapping it inserts "/think " and
  closes the menu; erasing and typing "/" shows both commands,
  then the draft is erased. Send never tapped.
  Proven 2026-12-21, flows 00-14 rc 0.
- `15-queue-fixture.yaml` — queue panel against fixture
  `/api/desk/chats/fixture-recent/queue` (2 rows, phone + web
  origins; pinned chat queue stays empty so flows 13/14 are
  unchanged): opening the recent chat renders "Queued · 2" with
  both numbered rows, the header toggle collapses to the header
  only and expands back. Edit/Remove/Send now never tapped.
  Proven 2026-12-21, flows 00-15 rc 0.
- `16-checkpoints-fixture.yaml` — checkpoint sheet against fixture
  `/api/desk/chats/fixture-pinned/checkpoints` (2 rows, undo id =
  newest; other chats empty) and `.../checkpoints/{cid}/preview`:
  actions menu shows the count, sheet lists undo row + both rows,
  picking the newest loads the preview (file row, Deny/Allow
  restore), Deny clears to pick-a-checkpoint. Restore never tapped.
  Proven 2026-12-21, flows 00-16 rc 0.
- `17-checkpoint-modes-fixture.yaml` — checkpoint
  restore-mode switch against the mode-shaped fixture preview
  (`preview?mode=files|conversation|both`): Both shows file row +
  messages-removed, Files drops the messages line, Conversation
  drops the file row with no "No file changes" note, Both restores
  both; each tap refetches. Deny clears, Restore never tapped.
  Proven 2026-12-21, flows 00-17 rc 0.
- `18-artifacts-fixture.yaml` — artifacts list +
  preview against fixture `/api/artifacts` (pinned chat: md report
  v2 with 2 versions + text notes; other chats empty): report opens
  on the v2 markdown heading/body, the v1 chip refetches metadata +
  download bytes and renders v1, v2 restores it, notes render as
  mono text. Share/Download/Open asserted, never tapped.
  Proven 2026-12-21, flows 00-18 rc 0.
- `19-artifacts-empty-fixture.yaml` — artifacts empty state
  against fixture `/api/artifacts` (recent chat returns `[]`):
  "No artifacts in this chat yet." with the chat title, no artifact
  rows, refresh refetches (second fixture GET) and stays empty,
  back returns to the session composer.
  Proven 2026-12-21, flows 00+19 rc 0.
- `20-undo-preselect-fixture.yaml` — undo preselect against
  fixture checkpoints + preview: session actions shows
  Checkpoints count / Undo last turn / Artifacts, Undo opens the
  sheet with the undo target (`undo_checkpoint_id`) already picked
  and its preview loaded with no row tap, Deny clears to
  pick-a-checkpoint. Restore never tapped.
  Proven 2026-12-21, flows 00+20 rc 0.
- `21-checkpoints-empty-fixture.yaml` — checkpoints empty state
  against fixture checkpoints route (recent chat returns `[]`):
  session actions shows Checkpoints count 0, sheet shows
  "No checkpoints yet." with no rows and no restore action,
  back returns to the session composer.
  Proven 2026-12-21, flows 00+21 rc 0.
- `22-retry-composer-fixture.yaml` — Retry chip against fixture
  session rows: tapping `mc-session-retry-1` loads the user
  message into the composer (never auto-sends), proven by the
  "Message..." placeholder disappearing and returning after the
  draft is erased. Fork/Send never tapped.
  Proven 2026-12-21, flows 00+22 rc 0.
- `23-queue-edit-cancel-fixture.yaml` — Queue Edit dialog
  against fixture queue rows: tapping the first row's Edit
  (`mc-session-queue-action-edit-queued-message`, index 0)
  opens `mc-dialog-edit-queued` prefilled with Save/Cancel;
  Cancel dismisses it and both rows stay unchanged.
  Save/Remove/Send now never tapped.
  Proven 2026-12-21, flows 00+23 rc 0.
- `24-queue-edit-save-fixture.yaml` — Queue Edit Save against
  fixture queue rows: Edit first row, replace text, Save; panel
  shows the edited text from the fixture-confirmed queue
  (stateful POST `/queue/{qid}` action=edit in fake-pi, which
  also serves remove/move/send_now), second row unchanged.
  Remove/Send now never tapped; run last (fixture queue mutates).
  Proven 2026-12-21, flows 00+24 rc 0.
- `25-queue-remove-fixture.yaml` — Queue Remove against fixture
  queue rows: Remove first row
  (`mc-session-queue-action-remove-queued-message`, index 0);
  panel drops to Queued 1 with the second row remaining, removed
  text gone, from the fixture-confirmed queue (stateful POST
  `/queue/{qid}` action=remove). Edit/Send now never tapped;
  run last (fixture queue mutates).
  Proven 2026-12-21, flows 00+25 rc 0.
- `26-queue-send-now-fixture.yaml` — Queue Send now against
  fixture queue rows: Send now first row
  (`mc-session-queue-action-send-queued-message-now`, index 0);
  panel drops to Queued 1 with the second row remaining, sent
  text gone, from the fixture-confirmed queue (stateful POST
  `/queue/{qid}` action=send_now; fake-pi only, no real
  backend). Edit/Remove/Move never tapped; run last (fixture
  queue mutates).
  Proven 2026-12-21, flows 00+26 rc 0.
- `27-queue-move-fixture.yaml` — Queue Move against fixture
  queue rows: Move down first row
  (`mc-session-queue-action-move-down`, index 0), both rows
  stay Queued 2; then Remove the new first row, which is the
  old second row, leaving the old first row — proving the
  reorder reached the UI (fixture-confirmed queue, stateful
  POST `/queue/{qid}` action=move to=1 then action=remove;
  fake-pi only, no real backend). Edit/Send now never
  tapped; run last (fixture queue mutates).
  Proven 2026-12-21, flows 00+27 rc 0.
- `28-composer-send-fixture.yaml` — Composer Send against
  fixture session: type in `mc-composer`, tap
  `mc-session-send` (tier 0 plain POST
  `/api/sessions/fixture-pinned/message`, fake-pi default
  `{}`); composer clears on the tap and the sending pill
  shows the text. Fake-pi only, no real backend.
  Retry/Fork/Stop never tapped.
  Proven 2026-12-21, flows 00+28 rc 0.
- `29-needs-deny-reason-fixture.yaml` — Needs Deny with
  reason against fixture approval: expand
  `mc-needs-add-reason`, type in `mc-needs-reason`, tap
  Deny (tier 0 POST
  `/api/needs/approvals/fixture-a1/answer`
  decision=deny + reason text, fake-pi default `{}`);
  card flips to decided state. Fake-pi only, no real
  backend. Allow/Always never tapped.
  Proven 2026-12-21, flows 00+29 rc 0.
- `30-needs-question-send-fixture.yaml` — Needs question
  Send against fixture question: pick Fixture option A,
  tap Send (tier 0 POST
  `/api/needs/questions/fixture-q1/answer`
  answers={Fixture question?: Fixture option A},
  fake-pi default `{}`); card flips to decided state.
  Fake-pi only, no real backend. Skip never tapped.
  Proven 2026-12-21, flows 00+30 rc 0.
- `31-needs-allow-once-fixture.yaml` — Needs Allow-once
  against fixture approval: tap Allow once (tier 0 POST
  `/api/needs/approvals/fixture-a1/answer`
  decision=allow, fake-pi default `{}`); card shows
  decided Allowed state. Fake-pi only, no real backend.
  Deny/Always never tapped.
  Proven 2026-12-21, flows 00+31 rc 0.
- `32-needs-always-folder-fixture.yaml` — Needs
  Always-for-this-folder against fixture approval
  (Bash, folder set, tiers.always=0): tap Always
  (tier 0 POST `/api/needs/approvals/fixture-a1/answer`
  decision=allow always=true, fake-pi default `{}`);
  card shows decided Allowed state. Fake-pi only,
  no real backend or rule. Allow/Deny never tapped.
  Proven 2026-12-21, flows 00+32 rc 0.
- `33-needs-question-skip-fixture.yaml` — Needs
  question Skip against fixture question: tap Skip
  (tier 0 POST `/api/needs/questions/fixture-q1/answer`
  skip=true, fake-pi default `{}`); card shows decided
  Skipped state. Fake-pi only, no real backend.
  Send/options never tapped.
  Proven 2026-12-21, flows 00+33 rc 0.
- `34-needs-question-other-fixture.yaml` — Needs
  question Other-text against fixture question: type in
  Other field, tap Send (tier 0 POST
  `/api/needs/questions/fixture-q1/answer`
  other={Fixture question?: Fixture other text},
  fake-pi default `{}`); card shows decided Answered
  state. Fake-pi only, no real backend.
  Options/Skip never tapped.
  Proven 2026-12-21, flows 00+34 rc 0.
- `35-chats-rename-cancel-fixture.yaml` — Chats row
  menu Rename dialog cancel against fixture chats: open
  pinned row menu, tap Rename, dialog + input show, tap
  Cancel (`mc-chats-rename-cancel`); dialog closes, title
  unchanged, no org POST sent. Fake-pi only, no real
  backend. Proven 2026-12-21, flows 00+35 rc 0.
- `36-chats-rename-confirm-fixture.yaml` — Chats row
  menu Rename confirm against fixture chats: replace the
  pinned title with "Fixture renamed chat", tap Rename
  confirm (`mc-chats-rename-confirm`); new title shows, old
  gone, fixture logs POST /api/desk/chats/fixture-pinned/org
  with the exact title (fake-pi org is stateful and echoes
  {id,pinned,archived,title}). Fake-pi only, no real
  backend. Proven 2026-12-21, flows 00+36 rc 0.
- `37-chats-pin-unpin-fixture.yaml` — Chats row menu
  Pin/Unpin round trip against fixture chats: pin the
  recent chat (menu then offers Unpin), unpin it (menu
  offers Pin again); fixture logs POST org pinned
  true then false. Recent row starts below the fold,
  so the flow scrolls to its row menu first.
- `38-chats-archive-unarchive-fixture.yaml` — Chats row menu
  Archive/Unarchive round trip against fixture chats:
  archive the recent chat, expand the collapsed Archived
  section, unarchive it from there (menu offers Archive
  again); fixture logs POST org archived true then false.
- `39-session-actions-artifacts-fixture.yaml` — Session
  actions menu (mc-session-actions) against fixture chats:
  menu offers Checkpoints count, Undo last turn, Artifacts;
  the Artifacts menu entry opens the pinned chat artifacts
  list, back returns to the composer. Rendering only.
- `40-fork-chip-fixture.yaml` — Fork chip against fixture
  chats: tapping Fork POSTs the fork route, fake-pi branches a
  stateful Fixture fork chat row, the app lands in the branch
  and back shows the fork in the chats list.
- `41-artifacts-refresh-fixture.yaml` — Artifacts refresh
  tap against fixture /api/artifacts: opening the list fetches
  once, tapping mc-artifacts-refresh refetches (fixture logs
  two GETs) and the same rows stay; back returns to composer.
- `42-session-back-fixture.yaml` — Session header back
  tap against fixture session: idle composer shows mc-session-mic
  and no mc-session-stop (working-only); tapping mc-session-back
  returns to the chats list.
- `43-new-chat-cancel-fixture.yaml` — New-chat sheet
  open/cancel against fixture: mc-claude-new-chat opens
  mc-sheet-new-chat (mc-claude-new-session asserted, never
  tapped); mc-new-chat-cancel closes back to the chats list.
  Start never tapped.
- `44-new-session-cancel-fixture.yaml` — New-session sheet
  open/cancel against fixture: mc-claude-new-session opens
  mc-sheet-new-session; Cancel is at the bottom of the
  scrollable sheet (no sticky footer), scroll to it;
  mc-new-session-cancel closes back to the chats list. Start never tapped.
- `45-new-session-fields-fixture.yaml` — New-session sheet
  fields against fixture: fake-pi GET /api/folders serves
  fixture-project/fixture-other (+ fixture-school); tap
  mc-new-session-folder-fixture-other, pick Model Haiku
  (mc-new-session-choice-model-haiku), type into
  mc-new-session-prompt, Cancel. Start never tapped.
- `46-new-session-area-fixture.yaml` — New-session Area
  switch against fixture: project chips shown, tap Area skola
  (mc-new-session-choice-area-skola), tap fixture-school folder
  chip, project chips gone, switch back to projects, Cancel.
  Start never tapped.
- `47-new-session-effort-perm-fixture.yaml` — New-session
  Effort + Permission mode picks against fixture: tap Effort
  High (mc-new-session-choice-effort-high), tap Accept edits
  (mc-new-session-choice-permission-mode-acceptedits), Cancel.
  Bypass and Start never tapped.
- `48-new-session-model-repick-fixture.yaml` — New-session
  Model re-pick against fixture: tap Sonnet
  (mc-new-session-choice-model-sonnet), re-pick Opus
  (mc-new-session-choice-model-opus), Cancel.
  Start never tapped.
- `49-new-session-effort-repick-fixture.yaml` — New-session
  Effort re-pick against fixture: tap Medium
  (mc-new-session-choice-effort-medium), re-pick Low
  (mc-new-session-choice-effort-low), Cancel.
  Start never tapped.
- `50-new-session-permission-repick-fixture.yaml` — New-session
  Permission mode re-pick against fixture: tap Auto
  (mc-new-session-choice-permission-mode-auto), re-pick Default
  (mc-new-session-choice-permission-mode-default), Cancel.
  Bypass/Start never tapped.
- `51-graphify-explore-fixture.yaml` — Graphify Explore against
  fixture: fake-pi has no /api/desk/graphify/* route, status shows
  relay_bad_response (502); type query, tap Explore
  (mc-graphify-explore), honest "mc-pi sent no Graphify graph"
  error, no crash. Fake-pi only.
- `52-session-auto-toggle-fixture.yaml` — session AUTO pill
  against fixture: stateful fake-pi POST /api/desk/chats/{id}/auto
  echoes {id,auto}; tap mc-chats-auto-toggle-fixture-pinned arms
  AUTO (tier 0, toast confirms), tap again disarms. Fake-pi only.
  00-login gained extended waits after slow-AVD login flakes.
- `53-palette-args-back-fixture.yaml` — palette args step
  against fixture: run_command row (args_required=true) opens
  mc-palette-args card, Back returns to rows; Run never tapped,
  only POST /api/login in fake log. Fake-pi only.
- `54-palette-pick-back-fixture.yaml` — palette pick-chat step
  against fixture: run_command row with no chat_id (filtered by
  query 'pick command') opens pick-a-chat step, Back returns to
  rows; no chat tapped, only POST /api/login in fake log.
  Fake-pi only.
- `55-palette-auto-cancel-fixture.yaml` — palette AUTO-on confirm
  card against fixture (409 auto_pending_confirm): Cancel dismisses
  it with the untouched notice, nothing is confirmed. Fake-pi only.
- `56-palette-auto-confirm-fixture.yaml` — palette AUTO-on
  confirm card against fixture (409 auto_pending_confirm): tapping
  mc-palette-auto-confirm re-POSTs with confirm_pending=true,
  fake-pi answers ok and the palette closes. Fake-pi only.
- `57-agents-kill-cancel-fixture.yaml` — Agents kill-switch
  cancel against fixture: fake-pi GET /api/desk/agents serves
  kill_switch=false (3 / 100 today), tapping the switch opens
  the tier-H confirm dialog, Cancel dismisses it, switch stays
  off. Confirm/fingerprint never tapped. Fake-pi only.
- `58-agents-refresh-fixture.yaml` — Agents manual refresh
  against fixture: fake-pi GET /api/desk/agents serves
  kill_switch=false (3 / 100 today), tapping Refresh twice
  re-fetches the overview, screen stays on Agents, nothing
  flipped. Fake-pi only.
- `59-docs-tabs-fixture.yaml` — Docs inner tabs
  against fixture: fake-pi GET /api/docs serves one doc and
  empty checklists/plans/skola, the other tabs show their
  honest empty states. An open doc and an open to-do have one
  back arrow (the top one) that goes to the list. Nothing
  posted. Fake-pi only.
- `61-new-session-start-once-fixture.yaml` — Start double-tapped
  against a slow fake; the fake log must show one
  `POST /api/sessions/new`. Fake-pi only.
- `62-docs-rotation-fixture.yaml` — a document edit and a comment
  being typed survive rotation; nothing saved. Fake-pi only.
- `63-chat-link-from-home-fixture.yaml` — a chat link arriving on
  Home opens that chat. Fake-pi only.
- `64-inbox-draft-fixture.yaml` — the inbox note typed from Home is
  there from Chats; nothing sent. Fake-pi only.
- `65-long-names-fixture.yaml` — start the fake with
  `FAKE_PI_LONG=1`; a very long to-do name is cut. Fake-pi only.
- `66-my-phone-fixture.yaml` — the Devices "My phone" row goes Connected,
  Unknown (PC not answering), Not connected and back, on one screen
  (switches the fake with `phone-state.js`). Fake-pi only.
