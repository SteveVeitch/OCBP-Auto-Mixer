# Run: Story 2.19 "Real 3-band EQ DSP" — 2026-08-29

## Summary
Full create-story + dev-story cycle for backlog Story 2-19 (the second of the user-directed 2-18→2-19→3-8 sequence). Implemented a real cascaded low-shelf/peaking/high-shelf biquad EQ (RBJ Audio EQ Cookbook formulas) that genuinely filters audio per-deck on both Windows desktop and Android (Oboe/JNI), at the correct AD-2 chain position — resolving the exact post-mix EQ-ordering bug Story 2.18 discovered and logged. Caught and fixed a genuine conceptual bug in the story's own first test draft (a wrong identity invariant) before it reached production code. Closed to `review` with the same honest AC-7 listening-pass disclosure Story 2.18 established.

## Agents

### 🔧 primary (build)
**Tools used:** Bash (~25×), Read (~15×), Edit (~35×), Write (2×), Grep (~8×)
**Files changed:**
`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/AudioEnginePort.kt`,
`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/Biquad.kt` (new),
`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/EqCurve.kt` (new),
`sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/audio/BiquadTest.kt` (new),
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
`_bmad-output/implementation-artifacts/2-19-real-eq-dsp.md` (new)
**Commands run:** `./gradlew :sharedCore:jvmTest` (×4), `./gradlew :platformAudio:desktopTest` (×3), `./gradlew :platformAudio:assembleDebug` (×2), `./gradlew :platformAudio:compileDebugAndroidTestKotlinAndroid`, `./gradlew :platformAudio:connectedDebugAndroidTest`, full 7-target regression run, `adb devices`, `adb logcat -d`

#### Actions
- Ran `bmad-create-story` for 2-19: pinned a concrete filter design up front (the "build spike" the sprint-change-proposal called for) — cascaded low-shelf/peaking/high-shelf biquads, exact RBJ Cookbook formulas, pinned corner/center frequencies (200/1000/5000 Hz) and dB range (+12/-26dB), and the architectural decision that coefficient math (sqrt/cos/sin) lives only in Kotlin while C++ only ever evaluates the plain difference equation — before any implementation began, to prevent the dev pass from re-deriving or mis-porting DSP formulas mid-story.
- Ran `bmad-dev-story` for 2-19, strict red-green-refactor per task:
  - Task 1: wrote `BiquadTest.kt` first (confirmed compile-red), implemented `Biquad.kt`/`EqCurve.kt`. First green-check run failed 4 tests — traced to a genuine error in the TEST's own premise (asserted `b1==0,b2==0` for the 0dB identity case; the correct invariant is `b1==a1,b2==a2`, a numerator-equals-denominator identity via pole/zero cancellation). Fixed the test, re-ran: one more failure (an exact-equality assertion on real recursive Float arithmetic, which drifts by a few ULPs even at a true identity) — relaxed to a small tolerance. Final: 10/10 green, including genuine sinusoidal frequency-response measurements proving the filters actually boost/cut at their pinned frequencies.
  - Task 2: `MixerController.publishEqCoefficients()` mirrored Story 2.18's `publishEnvelopeChange` shape exactly; wired into `onEqChanged` and, per-deck, into `restoreSession()` (the same unsequenced-race fix 2.18 needed). Deliberately skipped an initial `start()` publish since flat EQ already equals the render side's identity default — explicitly reasoned through rather than copying 2.18's shape blindly.
  - Task 3: `DesktopAudioEngine.mixDeckChunk` gained per-deck cascaded EQ between the stretch and gain stages; deleted the old post-mix `applyEqPassthrough` entirely (resolving Story 2.18's own deferred-work entry).
  - Task 4: mirrored Task 3 in C++ (`OboeEngine.h`/`.cpp`/`OboeEngineJni.cpp`/`OboeAudioEngine.kt`) — a plain `BiquadState` struct for filter memory, 15 atomic floats per deck for coefficients, `applyBiquad` mirroring the Kotlin difference equation verbatim (no trig at all on the C++ side). Verified via a real `assembleDebug` (native CMake, both ABIs).
  - Task 5 (done alongside Task 3): 5 new `DesktopAudioEngineTest` cases, including one that independently recomputes the expected EQ→gain-ordered output to prove the actual chain order — all passed first run.
  - Task 6: one honestly-scoped Android instrumented smoke test, ran for real against the live `ocbp_fold` AVD (9/9 passed, zero crashes).
  - Task 7: full regression (502 tests across 4 modules, all green); marked Story 2.18's EQ-ordering deferred-work entry resolved; disclosed AC-7's listening-pass limitation honestly.

#### Narrative
This story's defining moment was the DSP correctness-checking itself catching a real bug — not in the production code, but in the test the agent wrote to verify it, before that bug could ever reach a false sense of confidence. The "exact identity at 0dB" algebraic invariant did exactly what it was designed for. The frequency-response tests (feeding real sine waves through the filters and measuring steady-state gain in dB) gave much stronger confidence than a purely algebraic check could have — this is now the most rigorously-tested DSP code in the project. The architectural decision to keep all trigonometric coefficient math in Kotlin and ship only plain floats to C++ meaningfully reduced porting risk for the Android side, which compiled and passed its real on-device smoke test without any native-side debugging needed.

## Test Results
- ✅ `sharedCore:jvmTest` — 395/395 (393 prior baseline + 2 new; BiquadTest's 10 counted separately below)
- ✅ `sharedCore:jvmTest` `BiquadTest` — 10/10, incl. 4 genuine frequency-response gain measurements
- ✅ `platformAudio:desktopTest` — 74/74 (9 classes, incl. 42/42 `DesktopAudioEngineTest` with 5 new)
- ✅ `platformAudio:testDebugUnitTest` — 18/18
- ✅ `composeApp:desktopTest` — 15/15
- ✅ `platformAudio:connectedDebugAndroidTest` (real `ocbp_fold` AVD) — 9/9, zero crashes in logcat
- ✅ `platformAudio:assembleDebug`, `composeApp:assembleDebug`, `composeApp:compileKotlinDesktop` — all `BUILD SUCCESSFUL`

## Commits
No commits this session (repo convention: no commits without explicit user request).

## Notes
- **Open item, disclosed in the story's Dev Agent Record (same as Story 2.18):** AC-7 requires a genuine human-ears listening pass confirming the EQ sounds musically correct on both platforms. This session's code-level evidence is unusually strong (exact algebra + real frequency-response measurement + cross-checked chain-ordering + reset-on-clear, plus a real on-device smoke test), but no human was present to listen. Recommend a quick real listen pass (bass/mid/treble each to both extremes) on both platforms before treating Story 2.18 or 2.19 as fully closed.
- Story 2.18's `deferred-work.md` entry (EQ post-mix ordering bug) is now marked resolved with a pointer to this story.
- Next in the user-directed sequence: create + implement Story 3-8 (transition pacing and track runtime).
