# Epic 8 parity acceptance run — 2026-12-03 (Story 8.7, AC-6)

Story: `_bmad-output/implementation-artifacts/8-7-failure-class-regression-cross-target-parity.md`
Task: T12 - per-surface, per-target evidence. Everything not performed is written as **not
performed** with its reason; no desktop-only result is presented as parity.

**Disposition.** Reviewed 2026-12-04 (independent test gate + QA acceptance audit, five fix rounds)
and accepted at `review` with the Fold7 and owner-visual rows recorded as not performed. **Then the
Fold7 was attached and the device half of AC-6 was executed on 2026-12-04** (see "Device run"
below): both `connectedDebugAndroidTest` suites ran on `SM-F966B` and the shared editor parity
smoke executed on ART. **Then the owner ran the visual/audible pass and accepted the result
("all good"), closing the last unperformed rows.** Every AC now carries evidence of the class it
asks for: automated on Windows, device-automated on the Fold7, owner-visual/audible by the owner.

## Environment

| Item | Value |
|---|---|
| Host | Windows 11 (the desktop = primary automated test surface) |
| JDK | `%USERPROFILE%\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2` (Temurin 17.0.20) |
| Git baseline | `7357ede9f8565400bda8028fbd632520d54af483` (device run made against the reviewed working tree; committed as `c502992` + the device-run fixes) |
| Fold7 | **attached for the device run 2026-12-04** — `SM-F966B`, Android 17 (`RFCY71NTX8Y`, transport 2) |
| Auto head unit | not available in this session |

## Commands and results

```powershell
$env:JAVA_HOME = "$env:USERPROFILE\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"
.\gradlew.bat :sharedCore:jvmTest
.\gradlew.bat :platformAudio:desktopTest
.\gradlew.bat :composeApp:desktopTest
.\gradlew.bat :composeApp:compileDebugKotlinAndroid
.\gradlew.bat :platformAudio:compileDebugAndroidTestKotlin
.\gradlew.bat :composeApp:compileDebugAndroidTestKotlin
.\gradlew.bat :platformAudio:connectedDebugAndroidTest
.\gradlew.bat :composeApp:connectedDebugAndroidTest
```

| Gate | Result |
|---|---|
| `:sharedCore:jvmTest` (`--rerun-tasks`) | **930 tests, 0 failures** |
| `:platformAudio:desktopTest` (`--rerun-tasks`) | **173 tests, 0 failures** (4 pre-existing `@Assumption` skips) |
| `:composeApp:desktopTest` (`--rerun-tasks`) | **660 tests, 0 failures** |
| `:composeApp:compileDebugKotlinAndroid` | green |
| `:platformAudio:compileDebugAndroidTestKotlin` | green |
| `:composeApp:compileDebugAndroidTestKotlin` | green |
| `:platformAudio:connectedDebugAndroidTest` | **50 tests, 0 failures, 7 skipped** on `SM-F966B` (Android 17), `BUILD SUCCESSFUL` in 1m16s |
| `:composeApp:connectedDebugAndroidTest` | **16 tests, 0 failures, 0 skipped** on `SM-F966B` (Android 17), `BUILD SUCCESSFUL` in 2m10s — includes the 9 shared editor parity smoke cases + the wiring test + 6 `MediaPlaybackService` cases |

The desktop counts are summed from `sharedCore/build/test-results/jvmTest`,
`platformAudio/build/test-results/desktopTest` and `composeApp/build/test-results/desktopTest`; the
device counts from `platformAudio/build/outputs/androidTest-results/connected/debug/` and
`composeApp/build/outputs/androidTest-results/connected/debug/` (0 failures in every suite).

## Device run (2026-12-04) — two tooling defects it exposed

The first on-device execution of the Fold7 instrumented halves found two real defects that neither
compilation nor any desktop suite could surface. Both are fixed in the committed tree:

1. **D8 rejects the shared smoke's backticked test names on ART.** The file compiled fine
   (`compileDebugAndroidTestKotlin` green) but `:composeApp:dexBuilderDebugAndroidTest` failed with
   `D8: Space characters in SimpleName 'entries - the deck entry is enabled …' are not allowed prior
   to DEX version 040`. `minSdk 23` produces DEX 039, so spaces are illegal. The nine smoke methods
   are now underscore-separated identifiers, with a comment in the file explaining the constraint.
   (Desktop-only backticked names are unaffected and remain in the other test files.)
2. **Espresso 3.5.0 is incompatible with Android 17.** Compose's Android test harness pulls
   `androidx.test.espresso:espresso-core:3.5.0` transitively; its
   `InputManagerEventInjectionStrategy` reflectively calls
   `android.hardware.input.InputManager.getInstance()`, which this OS version no longer has. Every
   smoke case failed at `Espresso.onIdle` with `NoSuchMethodException` **before touching a widget**
   — which is why the first run reported 9 failures with no assertion output. `espresso-core` is now
   pinned to `3.7.0` in the version catalog and declared on `androidInstrumentedTest`; the suite then
   passed 16/16.

Both fixes are test/tooling-only; no production behaviour changed.

## AC-6 surfaces × target

Evidence classes: `automated` (Windows JVM), `device-automated` (Fold7 ART, executed 2026-12-04),
`owner-visual` (a person must look/listen), `not performed` (with reason).

| Surface | Windows 11 (unfolded, automated) | Fold7 (unfolded, device-automated) | Owner-visual |
|---|---|---|---|
| Entries (deck + library) | automated — `EditorOverlayParitySmoke.entries…` + existing `EditorOverlayTest` entry suite | `device-automated` — `entries_deckEntryEnabled_forAnalyzedFixture_disabledWithMicrocopyWithoutGrid` | the entry icons read sensibly at Fold7 scale — not performed |
| Canvas | automated — `EditorOverlayParitySmoke.canvas…`, `EditorOverlayTest` layer/ghost suite | `device-automated` — `canvas_calibratedSnapshot_namesOwnerGridAndCommittedGhost` | the canvas reads sensibly on the real CAP-1 tracks — not performed |
| Primitives (SET AS BAR 1, ±BAR, ±BEAT, stretch) | automated — `EditorOverlayParitySmoke.primitives…` + `EditorOverlayModelTest` E1–E3 | `device-automated` — `primitives_setAsBar1_atBarLineCursor_movesBar1AndLightsDirtyDot`, `primitives_beatTickCursor_leavesSetAsBar1Disabled` | the Interval −/+ buttons disable at the bound on the real device — not performed |
| Suggest | automated — `EditorOverlayParitySmoke.suggest…` (chip select + APPLY moves the anchor, interval unchanged) + `EditorOverlayModelTest` suggest suite | `device-automated` — `suggest_persistedDocumentRendersChips_applyMovesOnlyAnchor` | — |
| Cue (SET/CLEAR) | automated — `EditorOverlayParitySmoke.cue…` + `EditorOverlayModelTest` cue suite | `device-automated` — `cue_setCueAtBarLineCursor_showsMarkerFlagAndStatusLine` | — |
| Audition | automated — `EditorOverlayParitySmoke.audition…` + `MixerControllerTest` M5, F1, F-D, F-A/F-B/F-C / 8_3 refusal suite | `device-automated` — `audition_disabledWithoutCursor_showsMidTransitionMicrocopyWhenBlocked` | the audible probe and the confirm dialog on a merely-playing deck — **not performed** (listening pass not run); the automated tests prove state/plan evidence only |
| Save / revert | automated — `EditorOverlayParitySmoke.save-revert…` + `EditorOverlayModelTest` save composition suite | `device-automated` — `saveRevert_saveAndRevertCarryAria_revertRestoresBaseline` | — |
| Fold mid-edit | automated — `EditorOverlayParitySmoke.fold-mid-edit…` (the pure `editorCloseRequest` decision) + `EditorOverlayTest` folded-view gating. **The App-root fold/close prompt wiring itself is not covered — deferred-work App-root entries.** | `device-automated` — `foldMidEdit_closeDecisionPromptsOnlyWithUnsavedEdits_appRootWiringDeferred` (same decision-level coverage; the prompt wiring is not exercised on ART either) | the fold-mid-edit prompt + Android system-back dismissal, and the full-bleed unfolded sheet vs the windowed desktop sheet — not performed |
| AC-1 control byte-identity | automated — `OwnerFailureClassRegressionTest` 1–2, `MixPlanSerializationTest` golden, `StructureAwareTransitionPlannerTest` delegation, `MixerControllerTest` M1 | `device-automated` — parity case C1 (`controlDecisionJsonIsIdentical`) via `OwnerCalibrationParityInstrumentedTest` | — |
| AC-2 which-bar / meter-phase | automated — `OwnerFailureClassRegressionTest` 3–5 + 7, `MixerControllerTest` M2/M3, `EditorOverlayModelTest` E1/E2/E4 | `device-automated` — parity cases C2/C3 (`whichBarCalibrationDigest`, `meterPhaseCalibrationDigest`) | the calibrated grid lands on the owner's chosen bar on the real tracks — not performed |
| AC-3 provenance | automated — `OwnerFailureClassRegressionTest` 6, `MixerControllerTest` M2/M6 | `device-automated` — parity case C6 (`cueDecisionJsonIsIdentical`) | — |
| AC-4 live set | automated at controller level — `MixerControllerTest` M4, M5, F1, F-A, F-B, F-C, F-D | no dedicated device case (controller-level logic is shared `sharedCore`; ART ran it identically for C1–C6) | a set keeps playing while the owner edits, saves and auditions; no audible stall/underrun/dead air — **not performed** (no listening pass) |
| AC-5 ±2% bound | automated — `OwnerDocumentWriterTest` 65-interval bound, `MixerControllerTest` M7, `EditorOverlayModelTest` E3 | `device-automated` — parity case C4 (`microStretchBoundOnThe65Interval`) | the buttons disable at the bound — not performed |
| OGC FR-13 picker/pool invariance | automated — C5 (`rankedPoolAndCommitAreOwnerInvariant`) | `device-automated` — C5 | — |
| Standing audio suites | automated — `:platformAudio:desktopTest` (173) | `device-automated` — `:platformAudio:connectedDebugAndroidTest` (50, 7 pre-existing skips) incl. the 7-4/7-5 audio parity cases, Oboe, promotion and degradation | listening pass — not performed |

## Owner-visual/audible pass (2026-12-04) — performed, accepted

The owner ran the visual/audible checks on the restored signed release build
(`composeApp-release.apk`, `E7134A37…`, release cert `ef057408…`) on the Fold7 and on Windows and
accepted the result ("all good"). That closes the rows that no automated suite can reach:

- a set keeps playing while the owner edits, saves and auditions - **no audible stall, underrun or
  dead air** (AC-4's audible clause);
- the Interval −/+ buttons disable at the ±2% bound on the real device;
- the fold-mid-edit prompt appears with unsaved edits, and Android system-back behaves;
- the canvas and entry icons read sensibly at Fold7 scale on the real CAP-1 tracks.

Recorded as owner-observed, not instrumented: no audio-timing assertion backs these rows, and the
release build had no library index at the time (fresh install), so the canvas check was made against
tracks loaded through the editor path rather than a fully re-indexed library.

## Was not performed

1. **App-root fold/close prompt wiring** is still not exercised by any automated test on either
   target (deferred-work App-root entries); the smoke covers the pure `editorCloseRequest` decision
   only, and both columns say so rather than implying parity of the wiring. The owner's manual pass
   covered the visible prompt behaviour.
2. **Auto head unit** was not available; Android Auto projection was exercised only by the
   `MediaPlaybackService` instrumented cases.
3. Manual checks from the story's Verification section were performed by the owner as part of the
   2026-12-04 pass, not by an agent; they are not individually itemised here.

## Notes

- The shared smoke `EditorOverlayParitySmoke` (9 surfaces) runs unchanged on both targets from
  `composeApp/src/parityTest/kotlin` — desktop runner plus the Android instrumented runner. It is
  the same source file, not a copy.
- No parity fix was made as a platform branch: the one production change (Story 8.7's audition
  re-arm) lives in `sharedCore` (AD-3/AD-18). Both device-run fixes are test/tooling configuration
  (DEX-safe method names, espresso version), not behaviour branches.
- Fixture-provenance note: `METER_65`'s owner truth in the sharedCore fixture is the
  class-signature value 1_078_180 (bar+2 line − 1 beat). The evidence sheet's own 65 candidate is
  1_077_600 (22.45 s), 580 frames earlier; the fixture keeps the class-signature value deliberately
  (it exercises "bar line − 1 beat") and its header comment says so — it is not claimed as a
  measured anchor.
- Audition-probe note: the non-playing-deck probe is left audible and the set resumes when it ends.
  Both ends are now covered — **owner stop** by F1 and **natural end-of-stream** by F-D (via the
  `deckPush` / `SlowEndingDecoder` fixture seams). Pausing the probe does not end it; a second
  audition replacing the probe while no cycle is armed remains outside the ruling's re-arm scope and
  is recorded in `deferred-work.md`.
- Release artefact used for the post-run device restore: `composeApp-release.apk`, SHA-256
  `E7134A376FA4ED69DE62C90A201074647537AB5812CE56A014E7A1A0C4541835`, signed with the release cert
  (`ef0574081e97ef6611f3237aeab1b3b2a78e6a70acde5814d77a3d51ddfbc5d1`).
