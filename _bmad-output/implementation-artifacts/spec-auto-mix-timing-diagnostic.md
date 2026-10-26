---
title: 'Objective cross-target auto-mix timing diagnostic'
type: 'chore'
created: '2026-10-25'
status: 'in-review'
baseline_commit: '6d966ee71194e8f40cf64c57cff9ed53752ed507'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/routines/logs/fold7-auto-quality-investigation-2026-10-25.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** Both clients exhibit late entries/poor alignment. Logs print planned positions; almost all structure grids are low-confidence. Root cause is unmeasured.

**Approach:** Separate analysis, boundary-selection and playback errors using repeatable fixtures, real-engine PCM capture and fixed real-track cases; preserve existing Epic 6/7 changes.

## Boundaries & Constraints

**Always:** Use JDK 17, module layering and frame-clock scheduling. Add identifiable diagnostic files/opt-in seams. Capture uses bounded preallocated callback storage, drained/written off-thread. Isolate test databases, use no-op tag writers/read-only inputs. Preserve client data and input hashes. Verify Android's separate test-package target before installation. Wall-clock is measurement only.

**Ask First:** Replacing the installed client, changing production scheduling/detection behavior, or using an external service to process recordings.

**Never:** Clear caches, alter tags/confidence gates, apply fixed beat corrections or equate synthetic accuracy with musical phrasing. Capture excludes DAC/Bluetooth latency.

## I/O & Edge-Case Matrix

| Scenario | Input/state | Expected output | Error handling |
|---|---|---|---|
| Timing baseline | Known beats, seeded grids, unity/native-stretched tempo | Target/release/render offsets and PCM alignment | Retain failing measurements |
| Detector comparison | Identical fixture, detected grids | Analysis error separated from playback error | Low confidence reported, not hidden |
| Invalid run | Capture overflow, underrun, timeout, missing marker | Explicit invalid/degraded status with reason | Never report alignment success |
| Real music | Fixed pair, file hashes, independent reference | Plan and timing comparison; reference provenance | Ambiguous musical boundary remains unverified |

</frozen-after-approval>

## Code Map

- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`: 250 ms release polling.
- `platformAudio/src/`: concrete engines, detectors and isolated instrumentation. Source-set-relative paths below resolve here unless project-prefixed.

## Tasks & Acceptance

**Execution:**
- [x] `tools/auto-mix-diagnostics/preserve_baseline.py`: read-only SQLite backups, session/config copies, source hashes, initial dirty diff/untracked inventory and build/device identity; evidence outside client data.
- [x] `commonMain/kotlin/com/ocbpautomixer/audio/diagnostics/TimingFixtures.kt`, `commonMain/kotlin/com/ocbpautomixer/audio/diagnostics/TimingMetrics.kt`: deterministic 48 kHz distinguishable beat/downbeat bursts, reference manifests and offset/drift scoring.
- [x] `commonTest/kotlin/com/ocbpautomixer/audio/diagnostics/TimingMetricsTest.kt`: shifted/drifting, ambiguous, silent, clipped/truncated captures.
- [x] `desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt`, `androidMain/kotlin/com/ocbpautomixer/audio/OboeAudioEngine.kt`, `androidMain/cpp/OboeEngine.{h,cpp}`, `androidMain/cpp/OboeEngineJni.cpp`: default-disabled PCM/first-consumption telemetry; explicit overflow, off-callback draining.
- [x] `desktopTest/kotlin/com/ocbpautomixer/audio/AutoMixTimingDiagnosticTest.kt`, `androidInstrumentedTest/kotlin/com/ocbpautomixer/audio/AutoMixTimingDiagnosticTest.kt`, `platformAudio/build.gradle.kts`: isolated real-controller/engine tests and recording port decorator. Release target is plan start minus pre-roll; bracket outgoing position around unpause. Record EOS/stall escapes; guarantee teardown.
- [x] `tools/auto-mix-diagnostics/run.ps1`: automate sequential Windows/device runs and artifact retrieval. Three repetitions at 176 BPM: seeded unity, seeded incoming 170 locked to 176, detector-derived unity; nonzero pickup/bar accents. Separately measure default-paced whole-track Fold7 capture.
- [x] `tools/auto-mix-diagnostics/README.md`, `tools/auto-mix-diagnostics/run.ps1`: execute both real-track pairs using preserved analysis and temporary copies. Independent waveform/onset references carry uncertainty; hash mismatches invalidate same-input parity claims.
- [x] `_bmad-output/test-artifacts/auto-mix-timing-diagnostic-2026-10-25/`: baseline manifest, JSON metrics, WAV captures and cross-target report with scheduler signal use, confidence/rejection reasons and unresolved reference uncertainty.

**Acceptance Criteria:**
- Given known fixtures, when the harness runs unattended, then each repetition records target, unpause-position bracket, first consumed incoming frame, final-PCM beat offset/drift and underrun/overflow counts.
- Given seeded truth, when scored, then evaluate <=20 ms absolute beat error and <=10 ms drift across 16 bars; retain failures without fitting away initial error. These investigation targets do not revise product requirements.
- Given detector-derived and seeded runs, when compared, then the report distinguishes detector error from playback error; independent musical reference absence cannot yield a real-track phrase pass.
- Given user clients at rest, when diagnostics finish, then no user library/session/config/tag data was intentionally changed and production behavior remains unchanged; native capture is disabled by default.

## Spec Change Log

## Design Notes

Silent pre-roll can conceal first consumption, requiring PCM plus telemetry. Reference beats use absolute rational time, not accumulated rounding. Three repetitions reveal variability, not a statistical guarantee. Do not stage/commit existing work.

## Verification

Use provisioned JDK 17. Run metric tests, standalone desktop diagnostic, filtered Fold7 instrumentation and affected regressions. Runner documents commands and separates harness failures from timing failures. Compare final diffs against captured initial state.

### Executed evidence (2026-10-25)

- Initial dirty patch/content inventory in `../test-artifacts/auto-mix-timing-diagnostic-2026-10-25/baseline/`; successful six-source acquisition in sibling `baseline-complete/`. `preservation.json` verifies original tracked diff/untracked contents and original client data/source hashes unchanged.
- Five common metric/storage tests and four actual-PCM Python metric tests pass. Full desktop/core/UI regressions pass with long diagnostics opted out. Fold7 native regression class: 10 tests pass.
- Full sequential runner completed successfully after bounded negative-experiment correction: twelve controller repetitions per target (including three measured-structure fixtures), both real pairs per target, direct native-stretch controls and low-priority default-paced Fold7 whole-track measurement. Fold7 diagnostic: four test methods pass. Desktop delayed consumption is captured with healthy output/master-clock integrity and classified as playback failure, not a harness timeout. Exact first consumption is recorded; missing full-span incoming PCM cannot yield fabricated drift or a pass.
- Known-signal target failures are findings; exact release/PCM/drift results in `../test-artifacts/auto-mix-timing-diagnostic-2026-10-25/REPORT.md` and `runs/metrics.json`. Measured-structure cases derive actual MEASURED documents from mathematically known beat/downbeat signals and feed those grids into the actual controller on both targets. Synthetic truth is not musical truth.
- Real music uses independently decoded waveform/onset evidence with explicit uncertainty and no phrase pass. No Looking Back source hashes differ across targets, invalidating same-input parity for that pair.
- Desktop publication/state traces isolate pending clear/retire resetting the producer after tempo publication; bounded master-clock captures demonstrate delayed entry without changing production. Independent zero-underrun, per-channel RMS positive controls validate Android native render-spacing failure (169.97 BPM for requested 176 from 170); desktop control reaches 175.95 BPM. Identical stereo channels and no detector/controller/envelope involvement rule out the earlier metric/setup alternatives. Five Python metric tests pass.
- All eight execution tasks now have evidence. AC timing thresholds are evaluated, not required to pass; degraded/absent PCM is explicitly retained as a finding per the approved matrix. Real musical reference uncertainty remains explicit as allowed. Frozen intent untouched; no review phase, commits, installed-client replacement or production behavior fix. Status remains in-progress pending parent-directed review, not blocked implementation.
