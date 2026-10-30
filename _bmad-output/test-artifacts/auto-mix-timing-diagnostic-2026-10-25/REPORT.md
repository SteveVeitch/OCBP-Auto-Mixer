# Auto-mix timing diagnostic — executed results

Baseline: `6d966ee71194e8f40cf64c57cff9ed53752ed507` plus preserved dirty Epic 6/7 work.
All times below are in-process render-space measurements; DAC/Bluetooth latency excluded.

## Repeated known-signal results

| Case | Release overshoot ms | Absolute PCM error at beat 4 ms | Drift over beats 4–68 ms | Valid |
|---|---:|---:|---:|---|
| desktop/detected-unity-1 | 244.646 | 216.405 | 0.006 | True |
| desktop/detected-unity-2 | 244.646 | 216.405 | 0.006 | True |
| desktop/detected-unity-3 | 224.646 | 196.405 | 0.006 | True |
| desktop/measured-structure-1 | 204.000 | 204.009 | 0.006 | True |
| desktop/measured-structure-2 | 214.000 | 214.009 | 0.006 | True |
| desktop/measured-structure-3 | 214.000 | 214.009 | 0.006 | True |
| desktop/seeded-stretch-1 | 216.104 | 22058.284 | unavailable | False |
| desktop/seeded-stretch-2 | 206.104 | 22068.284 | unavailable | False |
| desktop/seeded-stretch-3 | 216.104 | 22048.284 | unavailable | False |
| desktop/seeded-unity-1 | 14.000 | 14.009 | 0.006 | True |
| desktop/seeded-unity-2 | 214.000 | 214.009 | 0.006 | True |
| desktop/seeded-unity-3 | 214.000 | 214.009 | 0.006 | True |
| android/detected-unity-1 | 210.646 | 182.405 | 0.006 | False |
| android/detected-unity-2 | 210.646 | 182.405 | 0.006 | True |
| android/detected-unity-3 | 210.646 | 182.405 | 0.006 | True |
| android/measured-structure-1 | 190.000 | 190.009 | 0.006 | False |
| android/measured-structure-2 | 190.000 | 190.009 | 0.006 | True |
| android/measured-structure-3 | 194.000 | 194.009 | 0.006 | False |
| android/seeded-stretch-1 | 190.104 | 332.034 | 768.172 | False |
| android/seeded-stretch-2 | 190.104 | 332.034 | 768.172 | False |
| android/seeded-stretch-3 | 182.104 | 324.055 | 768.152 | False |
| android/seeded-unity-1 | 190.000 | 190.009 | 0.006 | True |
| android/seeded-unity-2 | 194.000 | 194.009 | 0.006 | True |
| android/seeded-unity-3 | 190.000 | 190.009 | 0.006 | True |

Beat zero is suppressed by the zero-start envelope. Scoring covers a complete 16-bar span starting at beat 4, retaining the original absolute planned origin; no offset or drift fit is subtracted. The carrier peak estimator has a disclosed 2 ms uncertainty. Synthetic PCM metric tests exercise clean, shifted, drifting, silent, ambiguous, clipped and truncated audio.

## Runtime and detector separation

- Seeded unity: render offsets closely follow unpause overshoot. This verifies coarse runtime release independently of the chosen boundary; it does not explain multi-bar musical complaints by itself.
- Detected unity uses the actual BPM/phase detector grid. Both targets detect approximately 176.38/176.37 BPM on true 176 BPM fixtures. `detectorErrors` records exact BPM/anchor/interval differences against generated truth. Small near-unity ratios are bypassed by the existing engine epsilon; do not interpret a smaller initial offset as improved accuracy.
- Measured-structure controller fixture is now executed three times on BOTH targets. Mathematically known beat/downbeat signals pass the actual BeatGridDerivation MEASURED gate; persisted MEASURED documents/grid feed the actual controller. `run.json` records gridSource=MEASURED, anchor 7123/11123 and interval 16364. This is synthetic derivation/scheduler coverage, not musical truth. Detector-derived structure outputs remain separately recorded.
- Android controller stretched PCM estimates about 768 ms drift; current controller repetitions have live underruns and remain degraded, not timing passes. Independent direct-native positive control removes controller, detector and envelope, preserves exact stereo input and uses raw per-channel RMS onsets (no FFT or predicted beat windows). See validation.json: Android remains near 170 BPM while desktop approaches 176 BPM. Zero-underrun controls support a real native-engine render-spacing problem, not a channel/metric/controller fixture artifact. No production correction applied.
- Desktop trace identifies pending clear/retire racing tempo publication: publications.csv commits tempo 1.0352942 and envelope; desktop-state.csv then shows engaged=false, target=NaN, handle=null while writer owns stretched routing. Producer resumes only after completion publishes again. This is within one fresh engine/controller instance, not reused native handle state. Fixed bounded master-clock observation now captures the silence/delayed entry as a valid negative experiment; requiring incoming progress was the harness error. All current recordings have healthy master/output integrity; absent full incoming markers are a playback-failure finding, never fabricated drift.

## Real pairs

| Target/pair | Release overshoot ms | Scheduler | Musical reference |
|---|---:|---|---|
| desktop/real-220-30 | 196.604 | See exact preserved plan in controller.txt | Unverified |
| desktop/real-76-220 | 213.354 | See exact preserved plan in controller.txt | Unverified |
| android/real-228-30 | 236.000 | See exact preserved plan in controller.txt | Unverified |
| android/real-76-228 | 250.021 | See exact preserved plan in controller.txt | Unverified |

76 = Bigwanar; desktop 220 / Android 228 = Wubber Subber; 30 = No Looking Back.
Replays seek the outgoing copy to roughly 20 bars before EOF to keep the experiment bounded. This changes test setup only. They reproduce real controller planning with preserved sidecars, not the historical live session or its tempo history.
Bigwanar and Wubber Subber file hashes match across targets. No Looking Back hashes differ (desktop `eb9c8831…`; Android `dc230ebd…`): same-input parity for that pair is INVALID.
Each real replay has independently decoded waveform RMS/onset candidates (10 ms bins, ±20 ms uncertainty) in metrics.json. These do not consume the production detector or grids. They are onset candidates only, not independently annotated beat/bar/phrase truth. No musical phrase pass is awarded. Desktop source decoding can throw ArrayIndexOutOfBoundsException near the tail; `.error.txt` identifies partial independent reference files.

## Fold7 whole-track budget

Default-paced, minimum-priority analysis of copied Bigwanar: **193.236 s** for **279.577 s** audio; result `Detected`, grid `LOW_CONFIDENCE`.
This measures one file on this Fold7, not a general upper bound. Earlier valid normal-priority/default-paced run was 194.411 s. Both exceed the 60 s per-candidate commit wait; this is not evidence that already-cached transitions waited for analysis.

## Preservation and verification

`preservation.json` checks original dirty tracked diff, original untracked contents, Android database/session/config bytes, desktop logical database/config, and six original source-file hashes. All were equal when checked.
Only `com.ocbpautomixer.audio.test` was installed, after APK application-id and instrumentation targetPackage checks. `com.ocbpautomixer.app` was neither installed nor launched by the diagnostic.
Production scheduler/detector files have no diagnostic changes. Capture is null/empty by default and bounded/preallocated when opted in. No callback file I/O, JNI readback, resizing or locks were added. Readback/file writes happen after stop.

## Commands and outcomes

- `powershell -NoProfile -ExecutionPolicy Bypass -File tools/auto-mix-diagnostics/run.ps1`: completed sequentially with desktop build/test success and verified isolated Fold7 OK (4 tests). Twelve controller repetitions per target, two real pairs per target, direct-native positive controls and default-paced budget. Later focused controls corrected positive-control setup and verified both channels independently.
- Harness integrity is distinct from PCM alignment validity: healthy bounded recording with silence/delayed entry is a production playback finding; missing output/capture overflow/stalled master remains harness failure. Live underruns mark PCM metrics degraded. No invalid/degraded result can pass timing targets.
- `uv run --no-project --with numpy python tools/auto-mix-diagnostics/test_pcm_metrics.py`: 5 tests passed, including independent stereo spacing validation.
- Gradle JDK17 `:sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest`: passed with opt-in timing experiment disabled.
- Filtered Fold7 `com.ocbpautomixer.audio.OboeAudioEngineInstrumentedTest`: `OK (10 tests)`.
- Android builds succeeded for arm64-v8a and x86_64; D8 emitted existing Kotlin metadata compatibility warnings.

## Explicit remaining gaps

- Production findings intentionally unfixed: desktop retire/publication race, Android native stretch render spacing, coarse controller release. Fixing behavior requires user approval and a separate implementation scope.
- Full incoming 16-bar drift is unavailable when desktop produces no incoming audio until outgoing completion. This is a measured playback failure with healthy experiment integrity, not an incomplete harness run.
- No human/independent annotated musical bar/phrase reference, so real-track musical accuracy remains unverified.
- Baseline contains no desktop session file (desktop persistence lives in its database); Android session bytes preserved.
- Capture lifetime relies on existing engine stop/join guarantees; no concurrent drain or callback mutation is supported.
- First consumption telemetry records first produced post-stretch frames, not producer raw-input reads or physical output latency. Live underrun counts are sampled before native stop resets them; startup underruns conservatively invalidate the entire run.
- Observation is bounded at 26 master-clock seconds after release; this covers the 16-bar scoring interval without running the finite incoming fixture past EOS. Live master stalls time out; no production exit hook added.
- No commits, review workflow or scheduler/detection behavior changes performed.

## Independent native-stretch validation

- desktop: valid=True, live underruns=0, markers/channel=76, median spacing=16368.0 frames, BPM=175.95308, 16-bar drift=-0.182 ms; stereo maximum difference=0.0.
- android: valid=True, live underruns=0, markers/channel=73, median spacing=16944.0 frames, BPM=169.97167, 16-bar drift=771.818 ms; stereo maximum difference=0.0.

Per-channel RMS estimator uncertainty is ±2 ms. Positive-control setup explicitly engages the paused source before waiting for pending clear/retire to finish and publishing tempo; it does not change the controller path being investigated. One previous control left all sources disengaged, preventing pending retire from running; that control was rejected and rerun.
