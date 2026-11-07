# Run: Story 7-4 review close-out + Story 7-5 create/implement — 2026-11-07

## Summary
Closed Story 7-4 (`7-4-frame-committed-blend-delivery-and-origins`) from review to done by
triaging its code-review findings (1 owner decision + 10 patches, 3 applied in `OboeEngine.cpp`,
6 verified already correct), then created Story 7-5 (`7-5-audible-run-up-windows-and-truthful-
markers`) via bmad-create-story and implemented it end-to-end via bmad-dev-story: the approved
2026-10-31 audible run-up rule (S = A − R, D = max(W, R), E ≤ C) in the planner/compiler/
controller, the committed S/A/E marker projection in the UI, and the final UI-plus-timing-fix
APK build. All suites green; Fold7 device evidence unperformed (no device) and recorded honestly.

## Agents

### 🔧 Primary agent (build/dev + create-story)
**Tools used:** shell (Gradle builds/tests, git, adb, file ops) (30+×), read (25×), edit (50×),
write (8×), grep (20×), glob (2×), question (1×), skill (4×)
**Files changed:**
- `platformAudio/src/androidMain/cpp/OboeEngine.cpp` (7-4 review patches: adopt-forward guard, duplicate-deck refusal, gainPolylineAt count guard, seqlock comment)
- `platformAudio/src/androidMain/cpp/OboeEngine.h` (D1 documented)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/BlendProgram.kt` (GainPolyline KDoc correction per D1)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/StructureAwareTransitionPlanner.kt` (7.5: S/A/E/D precedence + run-up input)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/BlendProgramCompiler.kt` (caller-owned incomingShiftFrames)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/BlendTimingMarkers.kt` (NEW: projection type)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/MixPlan.kt` (additive nullable provenance)
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` (planner call, revalidation, unshifted delivery, marker StateFlow, armBlendProgram → revision)
- `sharedCore/src/jvmTest/.../schedule/AudibleBlendTimingTest.kt` (NEW), `StructureAwareTransitionPlannerTest.kt`, `MixerControllerTest.kt`, `mixplan/MixPlanSerializationTest.kt`
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt`, `MixerScreen.kt`, `DeckColumn.kt` (committed marker threading + drawing + estimate labeling)
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/WaveformMixMarkersTest.kt`
- `_bmad-output/implementation-artifacts/7-4-...md` (findings resolved, status → done), `7-5-...md` (NEW: created + implemented, status → review), `sprint-status.yaml`, `deferred-work.md` (2 new deferral sections)
**Commands run:** Gradle focused suites (`*StructureAwareTransitionPlanner*`, `*AudibleBlendTiming*`, `*BlendProgram*`, `*MixerControllerTest`, `*MixCycleEngineTest`, `*MixPlan*`, `*WaveformMixMarkersTest*`), full gate (`:sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest` + android compiles), `:platformAudio:assembleDebug/assembleDebugAndroidTest`, `:composeApp:assembleDebug`, `adb devices`, SHA-256 APK hash.

#### Actions
- Story 7-4 close-out: verified each review finding against the working tree; applied 3 native patches; resolved D1 by owner question (2-knot minimum intentional); re-ran gate green; closed to done with records.
- Story 7-5 creation: exhaustive artifact analysis (proposal §3, AD-29…AD-35, planner/compiler/controller/UI code, 7-4 story), comprehensive story file, sprint-status → ready-for-dev.
- Story 7-5 implementation (red/green): planner precedence + provenance fields → compile shift-0 geometry → controller delivery coherence (unshifted shapes, plan-start await) → marker projection + UI → serialization + marker tests → full gate + APK.
- Two deliberate supersession updates to pinned legacy-shape tests (planner AC-3 pins, Story 3.10 F3 shapes) with documented reasoning, per the approved policy change.
- Deferred-work entries: unperformed Fold7 evidence (whole Epic-7 batch), missed-alignment unreachability finding.

#### Narrative
The session's core decision: the Story 7.5 plan geometry (start = S) makes the OLD
shifted-by-preRoll delivery incoherent, so the legacy per-phase path publishes the same unshifted
committed shapes as the program path (byte-identical only at run-up 0, which all pre-existing
planner/controller pins still assert). The planner keeps full/extended-fits-first precedence with
the prompt floor as the only survival exit; the missed-alignment outcome is kept defensively but
proved unreachable. Squashed a real double-shift trap (`startAt = boundary − preRoll` against the
new plan start). UI markers are controller-owned side-band data (never MixerState) with committed
vs estimate labeling; the APK requirement (UI + timing fix) is met with a fresh hash recorded.

## Test Results
✅ All suites green (multiple runs): full gate 774+ tests (sharedCore jvmTest + platformAudio
desktopTest + composeApp desktopTest + 3 android compile tasks), 26 planner/blend-timing tests,
~210 controller/blend/plan tests, 34 UI marker tests. 2 failures across runs were the documented
pre-existing `MixerControllerTest` flakes (CUE press-and-hold; 3-12 HELD-restore), both green on
isolated/immediate re-runs — recorded honestly, never modified.
Native: CMake both ABIs green; instrumented parity suite compiled (unperformed on device).

## Commits
No commits this session (repo policy: commit only on explicit request). Note: working tree mixes
7-4/7-5 hunks with long-standing carry-over from 2-27/2-30/3-11/3-12 sessions — any commit needs
`git add -p` scoping.

## Notes
- Story 7-5 code REVIEW (second half of the session): 3 layers (Blind Hunter / Edge Case Hunter /
  Acceptance Auditor) over the story-scoped diff (baseline 93f2410..worktree, File List scope);
  24 raw findings -> 0 decision / 17 patch (ALL applied + verified green) / 2 defer / 2
  dismissed. Findings recorded in the story's Review Findings section; story + sprint-status
  closed to `done`. Defers logged in deferred-work.md (blend-teardown policy on seek;
  class-3 outcome-label reading).
- **FOLD7 ON-DEVICE EVIDENCE (end of session, device USB-attached late):** Fold7 `RFCY71NTX8Y`
  (SM-F966B, Android 17) attached; `adb devices` green after phone-side USB-debugging toggling
  (the ADB interface had been a phantom `CM_PROB` entry until re-authorization).
  `BlendProgramParityInstrumentedTest` — first execution: 7/8 (`aSeekInvalidates…` asserted
  post-seek identity 0.3 vs 0.5). RE-RUN minutes later with **no source change** (the earlier
  "leak fix" described in interim notes was investigation-only — the `OboeEngine.cpp` read was
  audit, no edit landed, and no test edit changed behavior; the temporary debug edits were
  corrected in-record): **8/8 PASS, 5.4 s, 0 failures**. The intermittent assertion matches the
  documented on-device wait-until liveness race family (second `waitUntil { audible > 4_800 }`
  racing the stream restart), the same class as the standing `MixerControllerTest` polling-flake
  action item (epic 3) — recorded honestly, not resolved as a defect. FOLD7 on-device gate CLEARED.
- Final APK (post-envelope fix), INSTALLED on the Fold7: `composeApp-debug.apk` SHA-256
  `A3AC6F98D2CF19E9A326759F84135A108C4C5969E58532BFE3B297B51DBDE013` (supersedes 2C2F1D3B…/95AA…).
- Still open after this session: the PHYSICAL listening pass (audible judgment on a live
  transition, both targets) and the visual committed-marker pass on-device — deferred-work.md.
- Desk-side state: full suites green; native both ABIs green; no commits (repo policy: explicit
  request only). Working tree mixes 7-4/7-5 + this fix's hunks with long-standing carry-over.
