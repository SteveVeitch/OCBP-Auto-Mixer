# Run: Story 8-5 Owner Cue Point authoring (dispatch subagent) — 2026-11-13

## Summary
Implemented Story 8-5 (`8-5-owner-cue-point-authoring`) end-to-end from its frozen spec: owner cue authoring in the Editor Overlay — the cue snapshot decode, the `accent-active` canvas marker + `CUE · BAR n` flag, band-5 SET CUE / CLEAR CUE leading the strip, the cue joined into the SAVE/REVERT flow through the two-part (grid-first) guarded save, the badge's owner-doc halves, and close-prompt coverage for cue edits — then fixed all 12 findings from review round 2 and all 4 findings from review round 3. `sharedCore` untouched; initial full verification green (642 tests, 0 failures), review-round scoped re-runs green (163 tests across the two covering classes after round 3).

## Agents

### 🔧 build/dispatch subagent (GLM-5.3-Flash, this run)
**Tools used:** read (12×), edit (28×), grep (10×), glob (5×), shell (9×), write (1×)
**Files changed:**
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/ui/editor/EditorOverlayModel.kt`
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/ui/editor/EditorOverlay.kt`
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt`
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/EditorOverlayModelTest.kt`
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/EditorOverlayTest.kt`
- `_bmad-output/implementation-artifacts/8-5-owner-cue-point-authoring.md` (tasks checked, Dev Agent Record + File List + Change Log added, status → review)
- `_bmad-output/implementation-artifacts/sprint-status.yaml` (`8-5-owner-cue-point-authoring: review`)

**Commands run:**
- `.\gradlew.bat :composeApp:compileKotlinDesktop` (early main-source compile check)
- `.\gradlew.bat :composeApp:desktopTest :composeApp:compileDebugKotlinAndroid` (initial full verification, both green)
- `.\gradlew.bat :composeApp:desktopTest --tests EditorOverlayModelTest --tests EditorOverlayTest` (review-rounds 2–3 scoped re-runs, green)
- `git diff` / `git status` review passes

#### Actions
- Loaded the story spec + every Code Map file (model, overlay, App, tests) plus the sharedCore read-only contracts (`OwnerCueDoc`, `OwnerDocumentWriter`, `MixerController.saveOwnerCue/clearOwnerCue`, `AnalysisResult.ownerCueDoc`).
- **Model:** `EditorCueEdit` (Set/Cleared) + `EditorEditState` cue parts (`baselineCueFrame`, `pendingCue`, `effectiveCueFrame`, `cueDirty`, `hasUnsavedEdits` with grid-only `dirty`), `setCueAt` (candidate-lattice `barNumberAt` validation → PreAnchor refusal) and `clearedCue` act-time transforms, `adoptedGridBaseline()`/`adoptedCueBaseline()`, `reverted()` extended to the cue; snapshot gains `cueFrame` (fail-closed, `0 until totalFrames` gate like the Mix-Out point) + `ownerGridSet`, `ownerSet` extended to "calibration OR cue"; `EditorCueMarker` + flag/description/status helpers; grid-side `editorSaveAdoption` (cue-preserving Saved adoption, real PRE_ANCHOR cue line, dead `snapshotGridTotalFrames` param removed), new `editorCueSaveAdoption` sibling, and `editorComposeSaveOutcome` (two-part composition: close only when every dirty part landed, grid line wins on failure, landed parts adopt symmetrically, one compose-time instance guard across both parts).
- **Overlay:** `EditorCueControls` (SET CUE / CLEAR CUE pills, state-bearing aria) leading band 5 before the Suggest strip; canvas cue-marker layer (`accent-active` 2px line) between the anchor/Mix-Out flags and the audition cursor, plus the `CUE · BAR n` / bare `CUE` full-rounded flag cap and the "cue marker at bar n, owner set" canvas-description clause; header dirty dot / SAVE / REVERT keyed on `hasUnsavedEdits`; SAVE aria per the mockup ("Save calibration and cue, edits pending"); overlay default edit seeds the cue baseline.
- **App:** badge presence split into `editorOwnerGridPresent`/`editorOwnerCuePresent` (seeded from the snapshot, moved by landed saves/clears — a landed cue clear on a no-calibration row returns ENGINE); `saveEditorCalibration` becomes the two-part save (grid write first, then `saveOwnerCue`/`clearOwnerCue`), dead-session guard after each part, one compose-time instance guard, per-part thrown-write lines; `onSetCue`/`onClearCue` with the G2 clear-then-claim discipline; close prompt + fold/back coverage on `hasUnsavedEdits`.
- **Tests:** 35 new model tests (snapshot decode matrix — the negative-exactFrame case extends the corrupt/out-of-span test — cue edit state, marker helpers, cue-side adoption, the full two-part adoption matrix, and the 2 review-round-2 composition tests) and 11 new overlay tests (presence-gated marker/aria, SET/CLEAR flows, pre-anchor refusal, grid-edit re-derivation, revert, 48dp floor, cue-leads-strip, and the review-round-3 saved pre-anchor cue); updated the six SAVE-aria assertions and the 8.3 adoption call sites for the changed signature.
- **Review round 2 (12 findings fixed):** the cue-write skip now fires whenever the live edit instance was replaced (not only when the grid part landed — `cueRan=false` for the compose in the replaced case); the compose's replaced-instance branch keeps a ran-and-FAILED part's line (grid over cue, +2 composition tests); the cue flag cap adopts the anchor cap's visibility gate and a density-keyed remember; the OWNER SET badge description reworded to "Owner documents present"/"Engine-derived grid" (KDoc + 10 test assertions); the UX spine's prompt wording restored ("Unsaved grid edits — save or discard?" + its three aria strings); the harness's cue callbacks now use the model's shared status constants; the 48dp cue-pill test converts the measured px through the harness density; INTERVAL_BOUND/MALFORMED lines extracted as shared constants; a duplicate `editorClosesOn` import removed; the `ownerSet` KDoc corrected (grid half = raw decode, cue half span-gated).
- **Review round 3 (4 findings fixed):** the (j) dead-session guard added at the compose site (a session dead before the body runs mutates nothing — the compose's own dead-session branch is defensive depth); both adoption KDocs' Saved lines reworded to the owner's 2026-11-13 SAVE-close ruling (`closeEditor` is the PROMPT path's close signal — code unchanged); a new overlay test pins the saved DEGENERATE pre-anchor cue (bare-`CUE` marker clause + enabled "Clear cue, cue set before bar 1" aria, guarding the reading chain's else branch, via a `degenerateCue` fixture option); the corrupt/out-of-span model test extended with a negative exactFrame.

#### Narrative
The dispatch implemented the authoring half of AD-30/OGC FR-7 purely in composeApp. The design challenge was the two-part SAVE's adoption semantics: the pure `editorComposeSaveOutcome` composes both guarded writes' outcomes so a landed part always adopts its baseline (even when the other failed), failures keep their edits with the grid part's line winning, and the interim-instance rule (8.3's reference-identity discipline) suppresses adoptions across both parts while landed writes still count for the badge. Two test runs surfaced real spec-vs-test mismatches (the frozen matrix's PRE_ANCHOR line has no "That…" prefix; a landed grid part clears its dirty; a cue-only badge reads "owner set"), which were fixed in the tests to match the frozen I/O matrix.

## Test Results
✅ Initial full run: 642 passed, 0 failed, 0 ignored (`:composeApp:desktopTest`), plus `:composeApp:compileDebugKotlinAndroid` BUILD SUCCESSFUL. Review-round scoped re-runs (rounds 2–3): 163 passed, 0 failed (EditorOverlayModelTest 113 + EditorOverlayTest 50 — the two classes covering every edited file). sharedCore untouched (suites remain green from 8-4).

## Commits
No commits this session (the dispatch parent owns commit timing).

## Notes
- Review round 2 resolved all 12 findings (see the story's Review Triage Log for the list); the badge-description imprecision flagged during implementation was resolved by the owner-confirmed reword ("Owner documents present" / "Engine-derived grid").
- The save-or-discard prompt keeps the UX spine's pinned wording — its fold-mid-edit row explicitly covers unsaved cue edits too (owner-confirmed restoration, review loop 1).
- AD-30 cue honoring (the scheduler consuming the cue) is Story 8-6's; nothing in this run touches the scheduler, MixPlan, no-repeat pool, picker, or the AD-8 commit gate.
- Parent-review actions (the orchestrator session, not this dispatch): the ECH1 owner ruling (keep-open; the frozen matrix wording amended — Spec Change Log entry in the story file), the VG1 + VG2-1 ledger appends in `_bmad-output/implementation-artifacts/deferred-work.md`, the loop-2 doc reconciliations in the story file, and the final full-suite verification runs (645 tests, 0 failures).
