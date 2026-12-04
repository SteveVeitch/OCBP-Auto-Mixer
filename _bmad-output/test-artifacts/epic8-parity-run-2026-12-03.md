# Epic 8 parity acceptance run — 2026-12-03 (Story 8.7, AC-6)

Story: `_bmad-output/implementation-artifacts/8-7-failure-class-regression-cross-target-parity.md`
Task: T12 - per-surface, per-target evidence. Everything not performed is written as **not
performed** with its reason; no desktop-only result is presented as parity.

**Owner disposition (2026-12-04):** the story was reviewed (independent test gate + QA acceptance
audit, five fix rounds) and **accepted at `review`** with the Fold7/ART rows and the
owner-visual/audible rows left exactly as recorded below - **not performed**. The story is not
moved to `done`: `epics.md` AC-6 requires the parity run to execute on Windows 11 **and** the
Fold7, and only the Windows half executed.

## Environment

| Item | Value |
|---|---|
| Host | Windows 11 (the desktop = primary automated test surface) |
| JDK | `%USERPROFILE%\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2` (Temurin 17.0.20) |
| Git baseline | `7357ede9f8565400bda8028fbd632520d54af483` (unchanged; nothing committed) |
| Fold7 / Auto head unit | **not attached** — `adb devices` listed no devices (daemon started, empty list) |

## Commands and results

```powershell
$env:JAVA_HOME = "$env:USERPROFILE\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"
.\gradlew.bat :sharedCore:jvmTest
.\gradlew.bat :platformAudio:desktopTest
.\gradlew.bat :composeApp:desktopTest
.\gradlew.bat :composeApp:compileDebugKotlinAndroid
.\gradlew.bat :platformAudio:compileDebugAndroidTestKotlin
```

| Gate | Result |
|---|---|
| `:sharedCore:jvmTest` (`--rerun-tasks`) | **930 tests, 0 failures** |
| `:platformAudio:desktopTest` (`--rerun-tasks`) | **173 tests, 0 failures** |
| `:composeApp:desktopTest` (`--rerun-tasks`) | **660 tests, 0 failures** |
| `:composeApp:compileDebugKotlinAndroid` | green |
| `:platformAudio:compileDebugAndroidTestKotlin` | green |
| `:composeApp:compileDebugAndroidTestKotlin` | green (the Android Compose UI-test artifacts resolved — `org.jetbrains.compose.ui:ui-test-junit4:1.11.1` + `androidx.compose.ui:ui-test-manifest:1.11.2`) |
| `:platformAudio:connectedDebugAndroidTest` | **not performed — no device** |
| `:composeApp:connectedDebugAndroidTest` | **not performed — no device** |

The full run was a single Gradle invocation of the gates above; the counts are summed from
`sharedCore/build/test-results/jvmTest`, `platformAudio/build/test-results/desktopTest` and
`composeApp/build/test-results/desktopTest` (0 failures in every suite).

**Review round 1 (2026-12-04) re-run note.** One aggregate run of the six gates reported
`Story 3_12 - restoring a session with a HELD candidate…` failing `PAUSED` vs `STOPPED` in
`MixerControllerTest` — the documented class-wide aggregate-pressure flake (deferred-work, epic-3
entry, closed 2026-11-09). It passed in class isolation and the full `:sharedCore:jvmTest
--rerun-tasks` aggregate re-run was green at 925. No production change was made for it.

**Review rounds 2–4 (2026-12-04).** Round 2 made the non-playing-deck probe audible and moved the
resume to probe end. Round 3 fixed the three state-machine edges that silently stopped the set
(failed load, failed seek, replacement probe) and covered the natural-EOS resume. Round 4 resolved
the `Story 5_11 - a repeated CUE tap…` position race seen in a round-3 aggregate run: it was the
release half of the same structural ordering flaw (`onCueReleased` seeked then paused), so
`onCueReleased` now pauses then seeks; the release assertion is kept and a new deterministic test
fails at 335_872 frames against the old order. The `:sharedCore:jvmTest` count above is the
round-4 fresh run (**930 / 0**). Residuals are recorded in `deferred-work.md`'s "Deferred from:
Story 8-7 …" section, including that the Fold7 instrumented runs have never executed (no device).

## AC-6 surfaces × target

Evidence classes: `automated` (Windows JVM), `device-automated` (Fold7 ART),
`owner-visual` (a person must look), `not performed` (with reason).

| Surface | Windows 11 (unfolded, automated) | Fold7 (unfolded) | Owner-visual |
|---|---|---|---|
| Entries (deck + library) | automated — `EditorOverlayParitySmoke.entries…` + existing `EditorOverlayTest` entry suite | **not performed — no device** (the shared smoke is compiled into `androidInstrumentedTest`; T11 compile gate green) | the entry icons read sensibly at Fold7 scale — not performed (no device) |
| Canvas | automated — `EditorOverlayParitySmoke.canvas…`, `EditorOverlayTest` layer/ghost suite | **not performed — no device** | the canvas reads sensibly on the real CAP-1 tracks — not performed (no owner listening/visual pass this session) |
| Primitives (SET AS BAR 1, ±BAR, ±BEAT, stretch) | automated — `EditorOverlayParitySmoke.primitives…` (bar line and beat tick) + `EditorOverlayModelTest` E1–E3 | **not performed — no device** | the Interval −/+ buttons disable at the bound on the real device — not performed |
| Suggest | automated — `EditorOverlayParitySmoke.suggest…` (chip select + APPLY moves the anchor, interval unchanged) + `EditorOverlayModelTest` suggest suite | **not performed — no device** | — |
| Cue (SET/CLEAR) | automated — `EditorOverlayParitySmoke.cue…` + `EditorOverlayModelTest` cue suite | **not performed — no device** | — |
| Audition | automated — `EditorOverlayParitySmoke.audition…` (the AUDITION row's disabled/cursor states) + `MixerControllerTest` M5 (playing-deck audition becomes the new reference), F1 (non-playing-deck probe stays audible; set resumes on owner stop), F-D (natural-EOS resume) and F-A/F-B/F-C (failed load, failed seek, replacement probe) / 8_3 refusal suite | **not performed — no device** | the audible probe and the confirm dialog on a merely-playing deck — **not performed** (listening pass not run); the automated tests prove state/plan evidence only |
| Save / revert | automated — `EditorOverlayParitySmoke.save-revert…` + `EditorOverlayModelTest` save composition suite | **not performed — no device** | — |
| Fold mid-edit | automated — `EditorOverlayParitySmoke.fold-mid-edit…` (the pure `editorCloseRequest` decision: prompt iff unsaved edits) + `EditorOverlayTest` folded-view gating (no editor entry). **The App-root fold/close prompt wiring itself is not covered — deferred-work App-root entries; not performed.** | **not performed — no device** | the fold-mid-edit prompt + Android system-back dismissal, and the full-bleed unfolded sheet vs the windowed desktop sheet — not performed (no device) |
| AC-1 control byte-identity | automated — `OwnerFailureClassRegressionTest` 1–2, `MixPlanSerializationTest` golden, `StructureAwareTransitionPlannerTest` delegation, `MixerControllerTest` M1, parity case C1 | **not performed — no device** (C1 is in the compiled ART twin) | — |
| AC-2 which-bar / meter-phase | automated — `OwnerFailureClassRegressionTest` 3–5 + 7, `MixerControllerTest` M2/M3, `EditorOverlayModelTest` E1/E2/E4, C2/C3 | **not performed — no device** | the calibrated grid lands on the owner's chosen bar on the real tracks — not performed |
| AC-3 provenance | automated — `OwnerFailureClassRegressionTest` 6, `MixerControllerTest` M2/M6, C6 | **not performed — no device** | — |
| AC-4 live set | automated at controller level — `MixerControllerTest` M4 (owner edit during an armed cycle; completion proven by a NEW MixPlan row and a distinct next-cycle envelope), M5 (audition on the playing deck → loop re-arms), F1 (probe stays audible; owner-stop resume), F-A (failed load restores the set), F-B (failed seek never suppresses the loop), F-C (replacement probe keeps the pending resume), F-D (natural-EOS resume) | **not performed — no device** | a set keeps playing while the owner edits, saves and auditions; no audible stall/underrun/dead air — **not performed** (no listening pass this session) |
| AC-5 ±2% bound | automated — `OwnerDocumentWriterTest` 65-interval bound, `MixerControllerTest` M7, `EditorOverlayModelTest` E3, C4 | **not performed — no device** | the buttons disable at the bound — not performed |
| OGC FR-13 picker/pool invariance | automated — C5 (`rankedPoolAndCommitAreOwnerInvariant`) | **not performed — no device** | — |
| Standing audio suites | automated — `:platformAudio:desktopTest` (173) | **not performed — no device** (`:platformAudio:connectedDebugAndroidTest`) | listening pass — not performed |

## Not performed — reasons

1. Every Fold7 row: **no device attached** (`adb devices` returned an empty list after the local
   adb daemon started). The instrumented halves are written, compiled and green at compile time
   (`:platformAudio:compileDebugAndroidTestKotlin`, `:composeApp:compileDebugAndroidTestKotlin`);
   `connectedDebugAndroidTest` was not run.
2. All owner-visual rows: **no owner listening/visual pass** was run in this session. The audible
   "no stall, underrun or dead air" claim for AC-4 therefore rests on the controller-level evidence
   (no `MIX_CYCLE_*` degrade message, the loop re-arms, the cycle completes) plus the owner's
   standing listening passes — never on an automated audio-timing assertion.
3. Manual checks from the story's Verification section (editor on a which-bar track from both
   entries, live edit/audition, Interval bound buttons, fold-mid-edit prompt) were **not performed**
   on either target in this session.

## Notes

- The desktop smoke `EditorOverlayParitySmoke` (9 surfaces) and its desktop runner are part of the
  660 desktop tests. The same smoke class is compiled into `androidInstrumentedTest` via
  `src/parityTest/kotlin` and will run there unchanged when a Fold7 is attached.
- No parity fix was made as a platform branch: the one production change (Story 8.7's audition
  re-arm) lives in `sharedCore` (AD-3/AD-18).
- Fixture-provenance note: `METER_65`'s owner truth in the sharedCore fixture is the
  class-signature value 1_078_180 (bar+2 line − 1 beat). The evidence sheet's own 65 candidate is
  1_077_600 (22.45 s), 580 frames earlier; the fixture keeps the class-signature value deliberately
  (it exercises "bar line − 1 beat") and its header comment says so — it is not claimed as a
  measured anchor.
- Review round 2 (2026-12-04) audition-probe note: the non-playing-deck probe is left audible and
  the set resumes when it ends. The **owner-stop** end is covered by the automated F1 test; the
  **natural-EOS** resume is wired through the transport-sync lane but is **not** exercised by an
  automated controller fixture (no fixture drives a real deck to `isAtEndOfStream` here). Pausing
  the probe does not end it, and a second audition replacing the probe while no cycle is armed is
  outside the ruling's re-arm scope.
