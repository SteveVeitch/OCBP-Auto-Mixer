# Story 7.2 — graceful degradation verification

Baseline: `b1a714df05ed84f35da5db799e78fa465870a5a4`.
All Gradle commands used the provisioned Temurin JDK 17 at
`%USERPROFILE%/.gradle/jdks/eclipse_adoptium-17-amd64-windows.2`.

## Executed focused evidence

| Check | Result |
|---|---|
| Cached-resolution regression, before fix | 3 tests, 2 expected failures on mandatory structure-only re-detection |
| Cached-resolution regression, after fix | New cases and complete existing resolver class passed |
| Optional-maintenance regressions, before fix | 7 tests, 4 expected failures: marker reachability, EMPTY convergence, failed capture and stale publication |
| Optional-maintenance regressions, after fix | New resolver cases, repository tests and existing worker-yield/grid-compatibility/phrase cases passed |
| Controller advisory wiring, before fix | Continuity passed; manual-load and scan grid-only repair cases failed |
| Controller advisory wiring, after fix | All 3 shared controller cases passed |
| Complete shared policy suite, desktop JVM | 9 tests passed |
| Same shared policy suite, Fold7 ART | 9 tests passed, 0 failures/errors/skips; 1.422 s test duration |
| Android compilation | sharedCore, platformAudio and composeApp passed |
| First fresh full desktop regression | Core: 692 tests, one existing CUE assertion failure; other desktop suites passed |
| Isolated CUE regression | Passed without code/test changes |
| Fresh full-gate retry | Pending completion |

ART device: `RFCY71NTX8Y`, SM-F966B, Android 17. Instrumented XML timestamp:
`2026-10-27T01:47:45`. The platformAudio test APK used an in-memory Android SQLite driver.

The first full run failed `MixerControllerTest`'s CUE press-and-hold assertion at line 1390:
`expected:<0> but was:<12288>`. It reads the decode-ahead position after resuming playback, so the
decode thread can already have supplied three chunks. The exact test/value race is documented in
Story 6.2's Debug Log. This test and the CUE/seek functions are unchanged; its isolated rerun passed.
No clean-baseline rerun was performed for this recurrence. The initial result is retained here
alongside the full-gate retry, rather than omitted from the verification history.

## Acceptance evidence map

### AC1 — fallback and uninterrupted control flow

- Cached rows with absent, corrupt or weak enhanced documents resolve Instant and preserve required
  fields without inline decode, required DSP or tag I/O. Both decodable and unavailable sources are
  covered, including repeated resolution.
- The real controller starts from a legacy cache row, commits/arms the expected candidate, publishes
  the exact MVP envelopes and persists matching `mode = "mvp"` provenance while optional capture is
  held incomplete. Fake audible positions then release the incoming deck, complete the outgoing
  fade and arm the next natural cycle while that same capture remains pending.
- Manual loading and Scan Library both reach grid-only provenance repair when phrase/outro markers
  are already complete.

### AC2/AC3 — picker pool, ranking and commitment

The same real-SQL fixture runs with seven optional states: absent, valid, weak, corrupt, stale,
phrase-only and outro-only. It contains strict harmonic ties, an expired no-repeat entry, widened
harmonic, BPM-only and least-bad candidates, two genuinely incomplete candidates, and current-track,
filter, no-repeat and target-decode exclusions.

Each run compares the entire ranked pool (IDs, stages, match types, scores, pending count and
exclusions), effective-BPM ranking, strict-pick plan and committed/persisted pool observations.
Only the strict pick's random plan identifier is normalized. A better unstructured candidate beats
structured alternatives; absent/weak-structure winners commit without a Loading event. The expected
eight-candidate order, stages and two pending entries are asserted independently of the comparison.

### AC2/AC4 — required analysis remains required

- Confident structure does not rescue missing waveform or stale detector version. A real pending
  detection is held behind a gate: Loading occurs and no deck commits until it is released; the
  resulting plan records the newly detected 126.5 BPM / 9A values.
- A cached definitive BPM-less result remains uncommittable.
- The default frame deadline is exercised below and at **2,880,000 frames**, with detection still
  outstanding. The separate frozen-clock case terminates through the liveness escape while the
  master remains zero and the detection gate is still closed.

### AC1/AC4 — exact fallback timing matrix

The shared suite checks 16/32/64 bars, classic/eased/bass-swap patterns, nonzero grid anchors and
1.0/1.05 constant tempo. Absent, weak, corrupt, stale and incompatible documents pass through the
production codecs and produce exactly the existing MVP plan. Phrase-only and outro-only positive
controls still use their trusted signal; the outro ceiling is enforced. A hand-calculated classic
case also pins start/end to **7,200,000 / 8,640,000 frames**.

There are 90 fallback comparisons, 36 partial-signal positive controls and one golden-frame case
per runtime. This exercises the existing planners; no alternative planner arithmetic was added.

### AC5 — runtime parity and tag preservation

- Desktop and Android wrappers execute the same policy-case implementation against their real
  SQLite drivers and the shared resolver/controller/picker/cycle/planner classes.
- Optional success, EMPTY, unsupported/failed capture and retained-grid scenarios preserve BPM,
  key, raw BPM, waveform, verified length and playback grid; recording tag ports observe no optional
  tag read/write/clear or required BPM/key detector calls.
- Deterministic interleavings place newer same-version measured analysis or range/grid correction
  before an older optional capture publishes. Its expected-row transaction rejects stale output.

## Commands and logs

Focused stages are recorded under `%LOCALAPPDATA%/Temp/opencode/`:

- `story-7-2-task1-red.log`, `story-7-2-task1-green.log`
- `story-7-2-task2-red.log`, `story-7-2-task2-green.log`
- `story-7-2-task3-red.log`, `story-7-2-task3-green.log`
- `story-7-2-policy-desktop.log`, `story-7-2-policy-android.log`
- `story-7-2-full-regression.log`
- `story-7-2-cue-isolation.log`, `story-7-2-full-regression-retry.log`

The final gate executes `:sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest`
with `--rerun-tasks --no-build-cache`. Android used
`:platformAudio:connectedDebugAndroidTest` filtered to
`com.ocbpautomixer.audio.StructureDegradationParityInstrumentedTest`, alongside all three Android
module compile checks. The long audible timing diagnostic is opt-out for these runs.

## Scope and evidence limits

These are real shared-policy and persistence checks with fake audio/decode ports. They establish
that optional structure does not add a wait, reject an eligible track, alter music-based selection
or strand the tested controller lifecycle. They do not measure physical DAC/Bluetooth timing,
musical analysis accuracy, or the separately deferred native audio/tempo-history behavior.

Legacy marker repair preserves the current grid. Automatic adoption of a different measured grid
at a future inactive-track boundary is recorded separately in `deferred-work.md`; this story does
not promise that reload/scan performs such promotion. Required analysis still owns measured-grid
adoption and its established BPM/key tag policy.
