# Run: Auto-mix timing diagnostic continuation — 2026-10-26

## Summary
Resolved experiment invalidity versus production failure classification, added and executed measured-structure-grid controller fixtures on both targets, and independently validated native-stretch pulse spacing per stereo channel. All eight diagnostic execution tasks now have evidence; timing failures remain recorded production findings. No review, commits or production scheduling/detection edits.

## Agents

### 🔧 Primary agent (implementation and execution)
**Tools used:** Read, Grep, ApplyPatch, Bash.
**Files changed:** `ControllerDiagnostic.kt`; new `StretchControl.kt`; desktop/Android `AutoMixTimingDiagnosticTest.kt`; `tools/auto-mix-diagnostics/collect.py`, `test_pcm_metrics.py`, `run.ps1`, `summarize.py`, `README.md`; spec task/evidence sections; diagnostic report/metrics/captures; this log.
**Commands run:** JDK17 filtered desktop diagnostics; `run.ps1` full and device-only; verified isolated APK install; filtered direct-native positive-control instrumentation; Python PCM tests; JDK17 `:sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest`; `collect.py`; `verify_preservation.py`; `summarize.py`.

#### Actions
- Inspected report and actual desktop producer/retire gates. Added off-render-thread state/publication/clear traces; observed committed stretch snapshot followed by engaged=false, target=NaN, handle=null until completion re-publish.
- Replaced the harness's wait-for-incoming-progress with a fixed master-clock observation window. Missing incoming PCM is now a valid negative playback experiment when master/output/capture integrity holds; no numerical drift is asserted without markers.
- Reduced observation to 26 seconds after release, preserving a full 16-bar span without deliberately exhausting finite source input and creating tail underruns.
- Added three MEASURED-grid fixtures per target using actual BeatGridDerivation over mathematical beat/downbeat signals; actual persisted MEASURED documents drive actual controller scheduling.
- Added direct-native positive control with exact source frames/backpressure, no controller/detector/envelope, independent raw per-channel RMS onset scoring. Rejected an initial control that did not engage a source before waiting for pending retire; corrected setup and reran.
- Full sequential runner completed: desktop success; Fold7 four methods passed, covering 12 synthetic controller repetitions, both real pairs, native control and default-paced budget. Focused final controls reran after setup correction.
- Updated report and README; all tasks checked with bounded valid experiment evidence, preserving distinction between harness integrity, degraded PCM and timing failure. Real musical boundaries remain unverified by design.
- Rechecked original dirty tracked diff, original untracked work, client data/config/session and source audio hashes: all preservation checks true.

#### Narrative
Desktop delayed entry is reproducibly observable inside healthy bounded recordings: pending retire can erase producer state after tempo publication; fresh per-case engine instances rule out native handle reuse. Android's independent zero-underrun control measured near-native 170 BPM output despite requested 176 BPM lock, while desktop control measured near 176; identical stereo channels and independent RMS scoring rule out FFT/channel/controller artifacts. These findings require separately approved production fixes, not changes inside this diagnostic.

## Test Results
- Full runner: desktop build/tests successful; Fold7 `OK (4 tests)`.
- Corrected positive controls: desktop success; Fold7 `OK (1 test)`, final capture zero underruns.
- Independent PCM/scoring tests: five pass, including generated 170/176 stereo estimator controls.
- Ordinary regressions: sharedCore 685, platformAudio 130, composeApp 97; zero failures (long diagnostic tests opt out).
- Final valid positive-control spacing: desktop 175.95308 BPM, -0.182 ms drift over 16 bars; Android 169.97167 BPM, +771.818 ms drift. Both stereo channels equal, zero live underruns.
- Measured-grid controller recordings: desktop 204–214 ms release/PCM lateness; valid Fold7 repetition 190 ms; drift approximately 0.006 ms. Android underrun-affected repetitions remain degraded.
- Original file/data/hash preservation checks all true.

## Commits
No commits this session.

## Notes
- Canonical report and artifact root remain `_bmad-output/test-artifacts/auto-mix-timing-diagnostic-2026-10-25/`.
- All eight execution tasks complete. Spec remains in-progress solely because parent explicitly retains review control; no review executed.
- Full incoming drift cannot be scored for desktop delayed-consumption cases; this is a production playback failure, not an incomplete recording. Exact first-consumption telemetry and healthy bounded final PCM are retained.
- Real music phrase truth remains unverified; No Looking Back cross-target hash mismatch still invalidates same-input parity. Both pairs were replayed with preserved sidecars/copies.
- Production retire/publication race and Android native stretch spacing remain intentionally unfixed pending authorization.
