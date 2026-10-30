# Story 5.15 — review-patch verification

Date: 2026-10-27. Scope: the review-fix successor of `b91e78d`, on
`feature/advanced-mixology`. Device: Fold7 `RFCY71NTX8Y` (SM-F966B).
Gradle used `%USERPROFILE%/.gradle/jdks/eclipse_adoptium-17-amd64-windows.2` as `JAVA_HOME`.

## Regression results

| Suite | Tests | Failures | Evidence |
|---|---:|---:|---|
| `:sharedCore:jvmTest` | 685 | 0 | Gradle JUnit XML, 43 suites |
| `:platformAudio:desktopTest` | 130 | 0 | Gradle JUnit XML, 14 suites |
| `:composeApp:desktopTest` | 97 | 0 | Gradle JUnit XML, 15 suites |
| `OboeAudioEngineInstrumentedTest` | 10 | 0 | Fold7 connected-test XML, final run |
| `nativeStretchPositiveControl` | 1 | 0 | Isolated instrumentation, 27.054 s |

The three desktop suites were executed with `--rerun-tasks --no-build-cache` (912 tests total).
The Android build compiled both arm64-v8a and x86_64. The final connected run finished successfully
in 21 s, including the 1.5 → 0.75 → 1.5 regression with continuously supplied decode rings.

### Red-phase discovery and correction

The first combined verification completed the desktop suites but failed the new native tempo
regression: **2160 output frames in 700 ms** after the tempo-down. Nine other native tests passed.
This was a real implementation failure, not an exhausted test ring or an OS xRun assertion.

Re-anchoring against the nominal 4800-frame reserve alone did not account for pending output made
at the previous tempo. SoundTouch also changes its processing batch size with tempo: at 0.75 its
time-stretcher alone requires 4848 input frames. Feed credit could run out before a batch was ready.
The correction prices actual buffered input plus queued output at the new tempo and uses the larger
of 4800 and SoundTouch's reported initial input requirement as the reserve. The test thresholds were
retained; the final full native class passed 10/10.

Local command logs are under `%LOCALAPPDATA%/Temp/opencode/`:

- `story-5-15-review-verification.log` — fresh desktop suites and the initial native failure.
- `story-5-15-review-native-reanchor.log` — final full native class, 10/10.
- `story-5-15-review-control.txt` — independent positive control, `OK (1 test)`.

## Fresh independent audio control

Run ID: `story-5-15-review-20261027-a1`.
Entry point: `AutoMixTimingDiagnosticTest#nativeStretchPositiveControl`, with
`ocbpTimingDiagnostic=1`. This uses the existing 170 BPM fixture and requests a 176 BPM lock for
26 master-clock seconds. Only the test APK (`com.ocbpautomixer.audio.test`) was installed; it was
removed after readback to restore its prior absence.

| Measurement | Result |
|---|---:|
| Independent measured BPM, both channels | **175.953079** |
| Onset markers per channel | 76 |
| Median onset spacing | 16368 frames |
| 16-bar drift | −0.181818 ms |
| Stereo maximum difference | 0 |
| Engine underruns | **0** |
| Stream xRuns | **0** |
| Callback count, including startup | 13111 |
| Sink-buffer budget | 16.0 ms |
| Callbacks over that budget | **0** |
| Maximum callback wall duration | 13.952135 ms |
| Mean callback wall duration | 0.303562 ms |
| Spike count / populated rows | 0 / 0 |

The existing independent per-channel RMS scorer (`tools/auto-mix-diagnostics/collect.py`) validated
finite, unclipped PCM, matching capture length and zero overflow. Its onset uncertainty is ±2 ms.
Explicit checks also required valid diagnostics, 16 ms budget, zero xRuns/starvation/over-budget
callbacks, BPM within 0.2 of 176, and spike-row count equal to `min(spikeCount, 16)`.

### Evidence files

- `stretch-control/identity.json` — run/case identity.
- `stretch-control/control.json` — input, tempo and live counters sampled before stop.
- `stretch-control/capture.json` — capture length/overflow and first-consumption metadata.
- `stretch-control/spikes.json` — populated spike rows only.
- `stretch-control/validation.json` — independent PCM measurements and integrity result.
- `stretch-control/final-pcm-f32be.raw` — local, gitignored capture; excluded from the commit.

## Interpretation limits

The original owner verdict, **"clean all the way this time"**, remains the human listening evidence;
this continuation adds automated evidence. The delayed first beep does not independently prove
the prime mute's effect or a fixed muted-head duration; AC-5 now states that limitation. The
13.952135 ms wall-duration maximum is the fresh measurement and must not be substituted into the
older pre-buffer configuration. Before/after over-budget counts use 4 ms and 16 ms thresholds,
respectively, so they demonstrate the buffer accommodation rather than faster DSP.

All 18 approved review patches are resolved. The six previously agreed 5.15-W1–W6 deferrals remain
in the story and deferred-work ledger.
