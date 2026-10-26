# Auto-mix timing diagnostic

Diagnostic-only opt-in experiment. Use PowerShell from the repository root. The runner sets the provisioned **JDK 17**. It never installs `com.ocbpautomixer.app`.

## Preserve first

```powershell
uv run --no-project python tools/auto-mix-diagnostics/preserve_baseline.py --out "_bmad-output/test-artifacts/auto-mix-timing-diagnostic-2026-10-25/baseline"
```

Output directory must not already exist. SQLite desktop opens `mode=ro`, then backs up to evidence. Android reads original private bytes with `run-as`, preserving journal companions. Source files are copied and SHA-256 hashed. Original dirty diff and untracked content are saved before changes. On this execution `baseline/` is the initial dirty baseline, and `baseline-complete/` supplements it with successful desktop audio-path handling. Do not delete the original evidence when retrying acquisition.

## Execute

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File tools/auto-mix-diagnostics/run.ps1
```

Sequence: export preserved sidecars → desktop metric/real-controller tests → build isolated Android library test APK → verify APK application-id AND instrumentation targetPackage → install only `com.ocbpautomixer.audio.test` → copy and hash-verify Android inputs → filtered instrumentation → retrieve private evidence → WAV and JSON metrics. `-DeviceOnly` skips desktop experiments. Desktop tests require `OCBP_TIMING_DIAGNOSTIC=1`; ordinary regression suites do not start the long audible experiment. Sound output is real, so mute external speakers if necessary.

The library test APK defaults to target SDK 23; the runner uses Android's `--bypass-low-target-sdk-block` **only after package isolation is verified**. No client package replacement is performed. `device_inputs.py` uses diagnostic-named `/data/local/tmp` staging and copies to the test package, then independently reads back every file and verifies SHA-256 before running. Test databases are in-memory; tag writers are no-op.

Do not run source MP3 or private database inputs through an external service. Evidence stays local. Baseline copies, raw PCM and WAV files can be large.

## Scoring and verification

```powershell
uv run --no-project --with numpy python tools/auto-mix-diagnostics/test_pcm_metrics.py
uv run --no-project --with numpy python tools/auto-mix-diagnostics/collect.py --out "_bmad-output/test-artifacts/auto-mix-timing-diagnostic-2026-10-25/runs"
uv run --no-project python tools/auto-mix-diagnostics/verify_preservation.py
uv run --no-project python tools/auto-mix-diagnostics/summarize.py
```

Known signals: 48 kHz stereo, nonzero pickups 7123/11123 frames, 1500/3000 Hz distinguishable 10 ms bursts, four-beat bar accents, absolute rational beat times. Three repeats each: 176/176 seeded, 176/170 seeded with real native SoundTouch lock, 176/176 with actual detector BPM/phase grids, and actual MEASURED structure-derived grids. Actual shared `MixerController`, `MixCycleEngine`, picker, resolver and `Deck` instances drive concrete desktop writer / Android Oboe callback. The synthetic DecodePort supplies exact truth; real-pair cases use actual MP3 decoders and preserved sidecars.

`run.json` records plan start, pre-roll, release bracket and analysis. `capture.json` records capture/master origin, first post-stretch consumption master/tape positions, frames and overflow. `controller.txt` retains full plan including scheduler signal use. The unpause decorator reads outgoing/master counters immediately before/after delegating unpause. Release target = plan start − incoming pre-roll. Counter bracket resolution is one render chunk/callback, not a physical speaker timestamp.

Capture storage is allocated before start, bounded to at most ten minutes, disabled by default. The callback only copies into preallocated arrays and records primitive counters. Read/drain/write is **after stop/join**, never concurrently with the callback. Engine lifecycle methods must not be invoked concurrently by separate control threads. Capture excludes source-line prefill, device/DAC/Bluetooth latency and Android output format conversion beyond the stereo render buffer.

Metrics isolate the known incoming carrier, identify burst peaks and subtract the known 240-source-frame burst peak position (tempo-scaled). Beats 4–68 give an entire 16-bar span while avoiding the physically silent zero-gain first beat. Marker search follows consumption/previous-marker provenance; **expected times remain absolute** and no initial-error or drift fit is subtracted. Missing markers, clipping, ambiguous peaks, search-boundary hits, underruns, overflow or harness timeout invalidate success. Tests exercise actual PCM scorer errors, not merely its arithmetic.

Timing targets are <=20 ms absolute error and <=10 ms drift. Target failure is a **diagnostic finding**, not an ordinary harness crash. A stalled master or missing final-output recording is a harness failure; missing incoming audio inside a healthy bounded recording is a playback failure. The runner still collects evidence. Read `metrics.json` for timing pass/fail; an `OK` instrumentation result means completed experiments, not acceptable mixing.

## Real-music limits

Pairs: Bigwanar → Wubber Subber, Wubber Subber → No Looking Back. Outgoing copies are sought to roughly 20 bars before EOF, allowing actual controller planning without replaying several minutes first. This does not reconstruct the historical user's tempo/jog history. `source-*-f32be.raw` independently decodes each copy; RMS-rise onset candidates do **not** use the production detector, grid or sidecar, and carry ±20 ms bin uncertainty. Onsets are not verified beats/downbeats/phrases. A partial desktop decoder tail has an `.error.txt` companion. No musical pass is possible without independent annotation.

The preserved No Looking Back files have different SHA-256 hashes across clients. Same-input parity claims for that pair are invalid. Identical other file hashes still do not imply identical preserved analysis, decoder delay or source revision of the installed client.

## Continued execution and integrity classification

The completed suite now includes **three measured-structure-grid controller repetitions per target** (12 controller repetitions total per target). Actual `BeatGridDerivation` receives mathematically known beat/downbeat signals, must return MEASURED, and its persisted document/grid drives the actual controller. `run.json` records gridSource. This proves the diagnostic path, not musical truth.

Experiments observe **26 master-clock seconds after incoming release** rather than waiting for incoming progress. A stalled master, overflow, missing final-output recording or non-finite PCM is a harness integrity failure. A healthy final-output recording with delayed/absent incoming audio is a valid negative playback experiment, classified separately (`harnessIntegrity`, `classification`). It cannot pass alignment or manufacture drift from missing markers. Extending observation to 36 seconds ran the finite input past EOS and was rejected as a harness setup error.

Desktop `publications.csv`, `events.csv` and test-thread `desktop-state.csv` distinguish pending clear/retire racing tempo publication from native handle reuse. Sampling/reflection and all I/O are off the render thread. Pending retire can erase stretch engagement/handle after the snapshot commits; a later publication after outgoing completion re-enables production. This behavior is recorded, not corrected.

`StretchControl.kt` runs an additional direct-native positive control without controller, detector, EQ envelope or mix. It feeds exact frames under ring backpressure and publishes 170→176 tempo after engaging a paused source and allowing pending retire to finish. `stretch-control/validation.json` scores each stereo channel independently with **raw 1 ms RMS onset bins**, without FFT separation or predicted windows. Both channel results agree exactly. Zero-underrun controls distinguish Android's near-native 170 BPM render spacing from desktop's near-176 result. The Python test suite includes generated 170/176 stereo controls to validate this independent estimator.

The runner's Android suite now expects `OK (4 tests)`. Timing/production failures are artifacts, not process failure; genuine harness failure still returns nonzero. `OCBP_TIMING_CASES` optionally restricts desktop variants for focused investigation. Ordinary regression runs do not set `OCBP_TIMING_DIAGNOSTIC`.

## Artifacts and status

Canonical evidence: `_bmad-output/test-artifacts/auto-mix-timing-diagnostic-2026-10-25/REPORT.md`, `runs/metrics.json`, per-case WAV/raw PCM/plan/telemetry, `runs/android/budget/budget.json`, `preservation.json` and test-result snapshots.

Existing Epic 6/7 work is independently preserved. Diagnostic additions are under this directory, `platformAudio/.../diagnostics`, named timing tests and five opt-in engine/JNI seam files plus `platformAudio/build.gradle.kts`. No scheduler/detector implementation was edited. No commit or quick-dev review performed. Read the report's explicit gaps before interpreting invalid stretch results or real-track musical quality.
