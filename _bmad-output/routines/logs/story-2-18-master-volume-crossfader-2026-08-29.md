# Run: Story 2.18 "Master volume + crossfader audio wiring" — 2026-08-29

## Summary
Full create-story + dev-story cycle for backlog Story 2-18 (added via `bmad-correct-course` 2026-08-28, not present in `epics.md`). Wired `MixerState.masterVolume`/`crossfader` to genuinely scale audio output on both `DesktopAudioEngine.kt` and `OboeEngine.cpp` (Android/JNI), composed correctly with Story 3.4's transition envelope, reaching the render graph on every trigger path (user touch, app start, session restore). Found and fixed a critical latent gap during implementation: the pre-existing per-deck gain loop only ran while a transition envelope was active, which would have silently defeated the crossfader the rest of the time. Story closed to `review` status with an honest, disclosed gap on AC-7 (human-ears listening confirmation not performed — no listener present this session).

## Agents

### 🔧 primary (build)
**Tools used:** Bash (~30×), Read (~25×), Edit (~30×), Write (3×), Grep (~10×), Glob (0×), Task (0×), Question (1×), TodoWrite (3×)
**Files changed:**
`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/AudioEnginePort.kt`,
`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/CrossfaderCurve.kt` (new),
`sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/audio/CrossfaderCurveTest.kt` (new),
`sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`,
`sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt`,
`platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt`,
`platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/DesktopAudioEngineTest.kt`,
`platformAudio/src/androidMain/cpp/OboeEngine.h`,
`platformAudio/src/androidMain/cpp/OboeEngine.cpp`,
`platformAudio/src/androidMain/cpp/OboeEngineJni.cpp`,
`platformAudio/src/androidMain/kotlin/com/ocbpautomixer/audio/OboeAudioEngine.kt`,
`platformAudio/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/audio/OboeAudioEngineInstrumentedTest.kt`,
`_bmad-output/implementation-artifacts/deferred-work.md`,
`_bmad-output/implementation-artifacts/sprint-status.yaml`,
`_bmad-output/implementation-artifacts/2-18-master-volume-and-crossfader-audio-wiring.md` (new)
**Commands run:** `./gradlew :sharedCore:jvmTest` (×3), `./gradlew :platformAudio:desktopTest` (×2), `./gradlew :platformAudio:assembleDebug` (×2), `./gradlew :platformAudio:compileDebugAndroidTestKotlinAndroid`, `./gradlew :platformAudio:connectedDebugAndroidTest`, full 7-target regression run, `adb devices`, `adb logcat -d`, `git rev-parse HEAD`

#### Actions
- Investigated current sprint state (no prior context): read `sprint-status.yaml`, stale `.bmad-loop` runs, recent run logs, `git log`/`git status`, and `sprint-change-proposal-2026-08-28.md` to understand why 4 backlog stories (2-18, 2-19, 3-8, 4-4) existed outside `epics.md`.
- Asked the user which backlog story to prioritize (question tool) — user chose the sequence 2-18 → 2-19 → 3-8.
- Ran `bmad-create-story` for 2-18: read `ARCHITECTURE-SPINE.md` in full, `AudioEnginePort.kt`, `GainRamp.kt`, `MixerState.kt`/`MixerReducer.kt`, `MixerController.kt`'s publish machinery, `DesktopAudioEngine.kt`/`OboeEngine.h`/`.cpp`/`OboeEngineJni.cpp`/`OboeAudioEngine.kt` in full, `Crossfader.kt`/`MixerScreen.kt` (confirmed no UI changes needed), `MixerControllerTest.kt`'s fixtures (`FakeAudioEnginePort`, `newController`/`newTwoDeckController`/`newScheduleController`), and `DesktopAudioEngineTest.kt`'s envelope-test style — then wrote a fully-pinned story spec (exact gain-composition formula, exact file/line-anchored task list, the crossfader direction convention derived from the existing UI, the "absent = identity" defaulting rule) since `epics.md` had zero prior context for this story.
- Ran `bmad-dev-story` for 2-18, following strict red-green-refactor per task:
  - Task 1: wrote `CrossfaderCurveTest.kt` (confirmed compile-red), then `CrossfaderCurve.kt`; extended `RenderSnapshot` and corrected its now-stale KDoc.
  - Task 2: added `MixerController.publishMixerLevels()`; wired into `onMasterVolumeChanged`/`onCrossfaderChanged`/`start()`; during implementation identified and fixed an additional gap not spelled out as its own bullet — `restoreSession()` also needed the same publish, since it races `start()` from unsequenced `LaunchedEffect` blocks.
  - Task 3: extended `DesktopAudioEngine.mixDeckChunk`'s per-deck gain loop to fold in crossfader gain, fixing the critical "only runs when an envelope is active" guard bug; added `applyMasterVolume`.
  - Task 4: mirrored Task 3 across `OboeEngine.h`/`.cpp`/`OboeEngineJni.cpp`/`OboeAudioEngine.kt`; verified via a real `assembleDebug` (native CMake build, both ABIs).
  - Tasks 5-6: sharedCore + desktopTest coverage (10 + 7 new tests respectively, all green).
  - Task 7: one honestly-scoped Android instrumented smoke test; ran for real against a live `ocbp_fold` AVD already running in this session (8/8 passed, zero crashes in logcat).
  - Task 8: full regression (483 tests across 4 modules, all green, counts parsed from JUnit XML not inferred); added a `deferred-work.md` entry flagging a pre-existing EQ-render-order/AD-2 mismatch for Story 2.19; disclosed AC-7's listening-pass limitation honestly in the Dev Agent Record rather than fabricating it.
- Updated `sprint-status.yaml` status progression (backlog → ready-for-dev → in-progress → review) at each workflow step.

#### Narrative
This was a from-scratch story (no `epics.md` entry) requiring full architecture/codebase archaeology before a spec could be written at all — the payoff was that the resulting story left zero open design questions for the dev pass (exact gain law, exact composition order, exact publish-site list all pinned up front). The dev pass then found one genuine, non-obvious correctness bug the story had already flagged as its single biggest risk (the envelope-only gain-loop guard) and one additional one it hadn't explicitly named (the `restoreSession()` race) — both fixed before any test ran green. All automated verification (unit, controller-level, engine-level, and a real on-device Android run) passed cleanly; the one thing this session could not supply was a human listening to the result, which is disclosed plainly rather than assumed.

## Test Results
- ✅ `sharedCore:jvmTest` — 383/383 (373 prior baseline + 10 new)
- ✅ `platformAudio:desktopTest` — 69/69 (9 test classes, incl. 37/37 `DesktopAudioEngineTest` with 7 new)
- ✅ `platformAudio:testDebugUnitTest` — 18/18
- ✅ `composeApp:desktopTest` — 15/15
- ✅ `platformAudio:connectedDebugAndroidTest` (real `ocbp_fold` AVD) — 8/8, zero crashes in logcat
- ✅ `platformAudio:assembleDebug`, `composeApp:assembleDebug`, `composeApp:compileKotlinDesktop` — all `BUILD SUCCESSFUL`

## Commits
No commits this session (repo convention: no commits without explicit user request).

## Notes
- **Open item, disclosed in the story's Dev Agent Record:** AC-7 requires a genuine human-ears listening pass on both platforms confirming the master volume/crossfader are audibly correct. This session produced strong code-level evidence (exact gain math + composition order + publish-reaches-engine at 3 levels, plus a real on-device Android smoke test) but no human was present to listen. Recommend a quick real listen pass before treating this story as fully closed — mirrors Story 4.3's precedent of disclosing an unavailable verification step rather than fabricating it.
- New `deferred-work.md` entry for Story 2.19: `applyEqPassthrough` is called post-mix on both engines, contradicting AD-2's per-deck-pre-mix EQ ordering — 2.19 will need to restructure the call site, not just fill in DSP.
- Story 2-18 closed to `review`; next in the user-directed sequence: create + implement Story 2-19 (real EQ DSP), then Story 3-8 (transition pacing).
