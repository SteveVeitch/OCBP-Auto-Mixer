# Run: Review fixes — Story 8.3 audition guard + Editor Overlay/App hardening — 2026-11-11

## Summary
Subagent run fixing 20 review findings (a)–(t) across `MixerController.kt`, `App.kt`,
`EditorOverlayModel.kt`, `EditorOverlay.kt`, `OwnerDocumentWriter.kt`, `LibraryRepository.kt` +
`Tracks.sq`, and the three covering test suites. All targeted tests pass.

## Agents

### 🔧 Subagent (fix-review-findings)
**Tools used:** read, edit, write, grep, glob, shell (gradle test runs), skill
**Files changed:**
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/metadata/OwnerDocumentWriter.kt`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/LibraryRepository.kt`
- `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Tracks.sq`
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt`
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/ui/editor/EditorOverlayModel.kt`
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/ui/editor/EditorOverlay.kt`
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt`
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/EditorOverlayModelTest.kt`
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/EditorOverlayTest.kt`

**Commands run:** `:sharedCore:jvmTest --tests "...MixerControllerTest.Story 8_3*"`,
`:sharedCore:jvmTest --tests OwnerDocumentWriterTest/OwnerDocumentsTest/LibraryRepositoryTest`,
`:composeApp:desktopTest --tests EditorOverlayModelTest --tests EditorOverlayTest` (JAVA_HOME =
provisioned JDK 17; targeted `--tests` only, no full suites, no desktop app launch)

#### Actions
- (a)(f) Audition refuses while ANY mix-cycle commit walk is in flight
  (`mixCycleEngine?.inFlightCandidateTrackId != null`), plus a new held-open commit-walk
  controller test (blocked `openDecoder`) pinning the second disjunct (`isTrackAnchoringMixCycle`)
  and the strengthened any-walk guard for a non-candidate track.
- (b) `loadTrack` gained `isAudition` (audition entry passes true); both analysis-child arms skip
  `handleManualLoadWhileEngaged` — an audition can never arm itself into the set.
- (c)(d)(e) Audition outcome machinery: `CompletableDeferred<Boolean>` completed in `finally`,
  `AtomicBoolean cancelled` set before the deadline path returns (no ghost audition), seek-failure
  detection via `deck.lastError` (dispatch + no `startHeldDeck`), and the statusMessage
  early-exit dropped from the bounded wait.
- (g)(h)(i)(j)(k)(l) App.kt: CancellationException rethrow; tombstoned-row refusal copy
  ("This track's file is no longer in your folder."); artist threaded into the audition load;
  save-in-flight session-token + edit-instance adoption guards with the interim-edit status line;
  stale status clears on primitive/revert/audition actions; one-editor-modal discipline (prompt
  ↔ audition-confirm clearing, back-seam prompt dismissal, `paneTitle` dialog semantics on
  `EditorPromptCard`).
- (m)(n)(o)(p) EditorOverlayModel: KDoc grammar fix; interval readout derives from
  `UiType.Display` (tnum, UX-DR30); the ±2% validator is now a PUBLIC top-level
  `withinMicroStretchBound` in `core.metadata` (writer + editor preview share one function);
  preview re-base preserves the phrase chain's lead-in offset from the BASELINE geometry
  (gap-doc regression test added).
- (q)(r)(s) EditorOverlay: honest mix-out description when the candidate anchor passes its frame
  ("before bar 1 on the candidate grid"); ghost description names the COMMITTED lattice's bar-1
  time (+ owner-fixture compose test that fails if the ghost drew the candidate span); dead
  `tappedFrame` helper deleted; weak post-SET-AS-BAR-1 asserts replaced by the selected
  indicator's own semantics assert.
- (t) Pure `editorSaveAdoption` + `editorTransientGrid` extracted (the `editorCloseRequest`
  precedent) and unit-tested; `saveEditorCalibration`/`startAudition` now dispatch + apply.
- (h) schema: `LibraryTrack.missing` (default false) + `selectById` now selects `tracks.missing`.

#### Narrative
Implemented the smallest-surface fixes for each review finding, keeping the audition's audio
path unchanged while making its ownership/guard/outcome behavior honest and race-safe, and
extracting the App-root editor decisions into pure, unit-tested functions. Fixed two compile
issues found by the first composeApp run (`paneTitle` property-vs-function + parameter shadowing)
and corrected one over-asserted test case to match the specified transient-only-when-dirty rule.

## Test Results
✅ 7/7 `MixerControllerTest` Story 8_3 audition tests (incl. the new held-open commit-walk test)
✅ 14/14 `OwnerDocumentWriterTest`, 17/17 `OwnerDocumentsTest`, 28/28 `LibraryRepositoryTest`
✅ 67/67 `EditorOverlayModelTest` (incl. gap-doc, save-adoption set, transient-grid)
✅ 33/33 `EditorOverlayTest` (incl. new owner-fixture ghost-identity test)

## Commits
No commits this session (left for the owner's full verification + commit flow).

## Notes
- The load-failure audition path now waits the full 8 s budget by design (review item (e)) —
  the "never lands" test got slower, still passing.
- Android target compile of the commonMain changes not re-run (desktop compiles the same
  sources; owner runs full verification).
