# Run: Story 8-3 — Calibration primitives UI + audition — 2026-11-11

## Summary
Implemented Story 8-3 (`8-3-calibration-primitives-ui-audition`, baseline `7a808e9`) end to end as a
dispatched dev subagent: the three select-then-act calibration primitives with the AD-29 ±2% bound,
the OWNER SET badge + live dirty dot, the candidate-grid canvas with the committed ghost layer, the
audition (deck policy + confirm + press-time refusals + the AD-29 one-generation transient riding
the normal load path), SAVE/REVERT through 8-2's guarded write, and the save-or-discard prompt wired
to fold/CLOSE/system back. Story closed to `review` with nine documented deliberate decisions; all
frozen-boundary work stayed inside the spec (sharedCore touched only in `MixerController.kt`).

## Agents

### 🔧 Dev subagent (story 8-3 implementation, dispatch mode)
**Tools used:** read, edit, write, shell (gradle builds/tests), grep, glob, skill (write-run-logs)
**Files changed:**
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/ui/editor/EditorOverlayModel.kt`
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/ui/editor/EditorOverlay.kt`
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt`
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/EditorOverlayModelTest.kt`
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/EditorOverlayTest.kt`
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt`
- `_bmad-output/implementation-artifacts/8-3-calibration-primitives-ui-audition.md` (allowed sections only: tasks, Dev Agent Record, File List, Change Log, status → review)
- `_bmad-output/implementation-artifacts/sprint-status.yaml` (8-3 → review + history comment)

**Commands run:** `.\gradlew.bat :composeApp:compileKotlinDesktop`, `:composeApp:desktopTest`,
`:sharedCore:jvmTest`, `:composeApp:compileDebugKotlinAndroid` (all with
`JAVA_HOME` = provisioned JDK 17).

#### Actions
- Loaded the spec + 8-1/8-2 story records; investigated every Code Map anchor (EditorOverlayModel,
  EditorOverlay, App.kt, MixerController, OwnerGridCalibrationDoc/OwnerDocumentWriter, both test
  files, the mockup HTML, DESIGN.md/EXPERIENCE.md bands + Voice & Tone table).
- Model (red-green): owner-doc decode → Effective span + `committedGrid` + `ownerSet`;
  `EditorPhraseBlock.barCount`; pure `EditorEditState` + set-anchor / ±1 BAR / ±1·±½ BEAT /
  micro-stretch (±0.1 BPM accumulating, exact-Long ±2% bound duplicated from OwnerDocumentWriter)
  + revert + chain re-base preview + cursor re-classification; pure `editorCloseRequest` /
  `editorAuditionPlan` / `editorAuditionConfirmCopy` for the App root.
- Overlay: OWNER SET/ENGINE badge + dirty dot; canvas draws candidate span + previewed blocks +
  committed dashed ghost; DESIGN.md bands 4 + 6 (three labeled sub-clusters + audition/save/revert
  row with status micro line); shared `EditorPillButton` (rememberUpdatedState + enabled-keyed
  pointerInput); disabled editor entry brightened per the owner decision (extracted pure
  `editorEntryColors`).
- App root: hoisted edit state (reset per snapshot), save closure (outcome microcopy + baseline
  adoption + badge OR), audition closure (deck policy at press + confirm + press-time refusals,
  source via `LibraryRepository.getById`), primitive callbacks (SET AS BAR 1 status line), and the
  save-or-discard prompt wired to fold/CLOSE/back through the pure decision.
- sharedCore (MixerController only): `AuditionOutcome`; `loadTrack` + `transientGrid` (both
  `DeckAnalysisResolved` dispatches use `transientGrid ?: resolution.effectiveGrid`) +
  `onIdentityLanded` (the audition's seek+play continuation runs inside the load path after the
  fresh identity lands — closes the re-audition race an external poll cannot); `isTrackAnchoringMixCycle`;
  `suspend fun onAuditionTrack` (armed/in-flight + canLoad refusals; bounded wait with fresh-failure
  detection via the deck's status message).
- Tests: 21 new model tests, 14 new compose tests + editable harness, 6 new Story 8_3 controller
  tests; two mid-implementation fixes caught by tests (preview-re-base tail-clamp expectation; the
  arm-path holds the candidate STOPPED, not HELD — the mix-cycle commit primes nothing).

#### Narrative
The story wires 8-2's storage/controller entry points into the owner-facing editor surface. The key
design risks were the audition's restart semantics (solved with the in-load identity callback
instead of the Code Map's external poll — a poll cannot distinguish a fresh load from the deck
already holding the track, which is exactly the confirm path's "restart at the cursor" case), the
±2% stretch preview (solved by duplicating the storage validator's exact-Long math and refusing at
the boundary so the UI can never produce a request storage would reject), and the fold-mid-edit
prompt (one pure decision reused by all three close affordances). The audition test initially
wedged the shared analysis lane (~60s fake detection on an unanalyzed row) and broke four
lane-dependent tests behind it — fixed by seeding an analyzed row (the Instant cache lane).

## Test Results
- `:composeApp:desktopTest` — ✅ green, full fresh `--rerun-tasks` run (EditorOverlayModelTest 64,
  EditorOverlayTest 32, full composeApp suite green).
- `:sharedCore:jvmTest` — ✅ green, full suite (863 tests incl. the 6 new Story 8_3 tests) on the
  final run; two earlier full runs each had exactly ONE failing timing-sensitive sweep/restore test
  (a DIFFERENT test each run: Story 5_11 CUE; "stopping both decks disengages auto-DJ"; Story 3_12
  HELD-candidate restore) — each passed in isolation and in the class-level suite; the 8-2 record
  documents the same pre-existing flake class (runs executed alongside the owner's live desktop client).
- `:composeApp:compileDebugKotlinAndroid` — ✅ green.

## Commits
No commits this session (per instruction — the parent session owns version control; all changes are
uncommitted working-tree state on baseline `7a808e9`).

## Notes
- Nine deliberate decisions recorded in the story's Dev Agent Record; the ones a reviewer should
  weigh: (1) the audition's in-load identity callback vs the Code Map's external poll; (2) one
  unified status slot instead of separately-named saveStatus/auditionStatus (the mockup has one
  micro line and SET AS BAR 1's status is neither); (3) the save-or-discard prompt's third
  KEEP EDITING action (a two-option modal where one choice destroys the work leaves no way out);
  (4) the prompt shell uses the EditorInputBlocker idiom, no scrim (the token system defines none).
- A seek failure inside the audition (decoder reposition throw — Deck.seekTo's defensive path)
  returns Started with the deck stopped + its own error message; judged honest degradation, not a
  new outcome shape.
- AUTO MIX interplay inherited deliberately: with auto-DJ engaged, the audition's analysis child
  runs the standard manual-load ownership decision (the same state a fast user tap+play reaches) —
  no suppression flag was added, per "the normal engine path, no separate preview pipeline".
- Deferred to later stories: band 5 (cue + Suggest) renders nothing (8-4/8-5 own it); the deck's
  committed schedule still rides the row's grid on an audition with a transient (8-2's documented
  interim scope, closed in 8.6).
- Manual checks from the story's Verification section (Fold7/Windows device pass) remain for the
  owner: entries, primitives re-rendering, audition on free/playing decks, SAVE next-load line,
  fold mid-edit prompt.
