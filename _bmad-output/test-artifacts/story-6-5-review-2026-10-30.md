# Story 6.5 code review — 2026-10-30

## Scope and outcome

- Baseline: `515d482835bbb2533a529be1e3d4f5d2ae371a19`; full/spec-aware review.
- Scope: 14 story-owned files, including untracked additions; preceding nine-story batch-review
  edits and earlier deferred-ledger hunks excluded. UTF-8 scoped diff: 2,131 lines.
- All three fresh layers completed: Blind Hunter, Edge Case Hunter, Acceptance Auditor.
- 18 raw findings → 13 unique → **2 decisions, 8 patches, 1 defer, 2 dismissed**.
- Initial outcome: **changes requested**. The owner resolved both decisions and authorized every
  patch. Final outcome: **approved after all 10 patches and verification**, story `done`; no commit/push.

**Owner resolutions (2026-10-30):** D1 keeps the prescribed ±5 % one-frame search and treats the
approximately 1,700 count as the DnB example; P5 remains an ART budget fix. D2 requires insufficient
quantised evidence to complete LOW_CONFIDENCE, retaining the committed grid without a wait and
without lowering MIN_CONFIDENCE. Both decisions are resolved into patch work: **10 open patches,
1 pre-existing deferral, 2 dismissed**. The owner then chose **Apply every patch**; implementation
details and completed verification are recorded below. No in-scope patch items remain open.

The original completed feature gate (955 desktop passes + 2 skips; Fold7 17 passes + 1 skip)
does not cover all migration/numerical branches identified by this review.

## Decisions

### D1 — Candidate ceiling contradicts the prescribed search (MEDIUM; blind + auditor)

AC-2 says approximately 1,700 or fewer candidates; Task 1 prescribes a full ±5 % range with
one-frame steps. `BeatGridDerivation.kt:226-237,262` implements the latter:

| Coarse tempo/period at 48 kHz | Candidate count |
|---|---|
| DnB / 16,320 frames | 1,633 |
| 120 BPM / 24,000 frames | 2,401 |
| 80 BPM / 36,000 frames | 3,601 |
| 20 BPM / 144,000 frames | 14,401 |

Choose whether approximately 1,700 is a DnB example or a universal cap requiring a revised search.
Recommendation: keep the explicitly prescribed full ±5 % / one-frame search and clarify the
tempo-dependent count. This does **not** waive the separate ART timing miss (P5).

### D2 — Precision promise has no sufficient-evidence boundary (MEDIUM; blind)

AC-1's ±4-frame promise and the preserved `MIN_BEATS = 4` need an explicit interpretation.
The prescribed long synthetic fixture passes; the four-beat version does not:

```text
true interval: 16,540 frames
quantised onsets: [0, 16320, 32640, 49440]
derived: interval=16464, confidence=1.0, source=MEASURED
absolute interval error: 76 frames
```

The OLS fit cannot infer long-span precision from only four 10 ms-quantised observations.
Options: treat insufficient quantised evidence as a completed low-confidence fallback, or
explicitly scope ±4 accuracy to sufficiently long/full-track cases and preserve the existing
short-capture acceptance. The former can require updating short synthetic fixtures; neither
choice should add a loading/wait state.

## Patch findings

### P1 — Rejected stale grids keep trusted phrase/outro documents (HIGH; all three layers)

- Changed entry: `BeatGridDoc.kt:109,126` invalidates legacy measured docs.
- Reachable path: `TrackAnalysisResolver.kt:612-623` retains compatible old maps and any valid
  outro; `MixerController.kt:2636-2639` supplies them to the planner without a grid-marker gate.
- New tests seed empty/missing maps and miss this branch. Before 6.5, these legacy `MEASURED`
  rows were not promotion-eligible; new invalidation exposes the interaction.
- AC-7 requires no trusted boundaries on an untrusted grid after a weak re-derivation.

Runtime reproduction seeds old interval 16,320, BPM 180, phrase confidence 0.8, outro confidence 0.9,
then captures 300 quantised 16,540-frame beats:

```text
promotion outcome=LowConfidence
saved grid marker=LOW_CONFIDENCE
saved phrase confidence=0.8; saved outro confidence=0.9
schedule mode=phrase; usedPhraseMap=true; usedOutro=true
promotionEligible=false
```

Invalidate dependent trust when a stale measured grid fails re-validation; keeping the committed
grid must not preserve the rejected derivation's scheduling authority.

### P2 — Staleness/marker repair loses measured-grid range protection (MEDIUM; all three layers)

`BeatGridDoc.kt:109` now makes `isMeasuredGrid` false, so `TrackAnalysisResolver.kt:228-245`
rescales a legacy measured grid on a range change. Cheap repair at `:525-535` also replaces its
provenance with `BPM_FALLBACK`, so merely recognizing legacy JSON during immediate resolution
would not protect a later range change.

Runtime reproduction:

```text
cached/raw BPM=128; old measured grid=(45120,22560)
select RANGE_0_100; resolve => BPM=64, grid=(90000,45000)
same outcome after cheap marker repair
control: current-fingerprint MEASURED doc retains (45120,22560)
```

Separate the quality/staleness decision from durable committed-grid provenance so ordinary
resolution cannot replace measured spacing/anchor before guarded promotion (AC-6 interpretation).

### P3 — Fitted interval can leave the plausible band (MEDIUM; edge)

`BeatGridDerivation.kt:134-150` rechecks reference agreement but not the 20–400 BPM plausible
band after fitting. Coarse-gap filtering alone is no longer sufficient.

```text
300 onsets = 480 * floor(i * 144200 / 480), reference BPM=20
result: interval=144200, confidence=1.0, source=MEASURED
implied BPM=19.972260748959776
```

Check fitted/stored interval plausibility before measured adoption.

### P4 — Confidence describes an unpersisted fractional interval (MEDIUM; edge)

`BeatGridDerivation.kt:145-155` computes confidence on the Double period, then stores a rounded
Long period. A long constant fractional train can accumulate enough rounding drift to invalidate
the grid that the scheduler actually reads.

```text
20,000 quantised beats, true period=16540.5, duration=6891.53 seconds
stored interval=16541; stored confidence=1.0; source=MEASURED
actual support on the stored grid=0.38965
```

Recompute confidence/adoption against the final stored interval. This is a long-track case
(approximately 115 minutes), not a demonstrated issue on the three short real fixtures.

### P5 — ART fit misses the single-digit-ms budget (MEDIUM; blind gap confirmed by coordinator)

Hot path: `BeatGridDerivation.kt:225-242,359-364`. The desktop-only timer is
`RealLibraryBeatGridProbeTest.kt:128-145`; the committed ART wrappers do not time the fit.

Measured on **Fold7 RFCY71NTX8Y, SM-F966B, Android 17**, external debug instrumented test:

| Synthetic six-minute period | Beats | First observed call (ms) | Warm median (ms) | p95 (ms) |
|---|---|---|---|---|
| 16,540 | 1,044 | 180.081145 | 89.123437 | 89.501562 |
| 24,001 | 719 | 90.079739 | 89.009688 | 90.527188 |
| 35,999 | 480 | 90.195208 | 90.149218 | 90.761198 |
| 143,999 | 120 | 102.012291 | 102.146250 | 104.198177 |

Each band uses 25 warm-ups then 31 measurements. Only the first row's first call is process-cold;
later bands follow earlier invocations. These results disprove an unqualified cross-target
single-digit-ms claim, not audio continuity: derivation remains on the analysis lane. Optimize
the ART path and retain reproducible on-device cost verification (AC-2 / ENH NFR-C).

### P6 — Quantised fixtures offset after, rather than before, quantisation (LOW; blind)

`BeatGridDerivationTest.kt:39-45` and `BeatGridIntervalFitParityCases.kt:28-30` calculate
`start + floor(i*T/480)*480`. The port emits `floor((start+i*T)/480)*480`.

A source start of 50,000 must emit 49,920, not 50,000. All committed quantised starts are
cell-aligned, so this discrepancy is hidden. Correct the helper and pin a non-cell-aligned start.
The coordinator's correctly quantised diagnostic passes: interval 16,540, observed anchor 49,920,
confidence 1.0. This is a test-model defect, not a reproduced production failure.

### P7 — Four investigated-track assertions accept degenerate fits (MEDIUM; blind)

At `RealLibraryBeatGridProbeTest.kt:117-123`, a valid current document with interval 0/confidence 0
passes `interval != 16320`. Assert positive reference-matching intervals and the three established
measured/confident outcomes. Do not force Obsolete VIP above the pinned confidence threshold.

### P8 — Missing numbered fixtures suppress independently present tracks (LOW; blind)

The assumption at `RealLibraryBeatGridProbeTest.kt:68-69` skips the whole test, before the optional
investigated-track loop at `:112-124`. Separate cohort gating/tests to honour AC-8's “when their
files are present” condition independently.

## Deferred, pre-existing

### W1 — Measured periods and tempo-lock BPM can disagree (HIGH; blind)

`MixerController.kt:2555-2559` locks using BPM metadata, not measured spacing. Two tracks labelled
174.6 BPM with measured periods 16,540 and 16,444 therefore get tempo ratio 1.0 and accumulate
approximately `256 * (16540 / 16444 - 1) = 1.49` beats of relative drift over 64 outgoing bars.
Measured grids and this consumer existed before 6.5. Record a separate lock/sync integration
follow-up; do not silently change scheduler/audio/tempo semantics in this derivation-only story.

## Dismissal summary

Two findings dismissed: the already acknowledged arithmetic error in AC-5's example does not
override its explicit 0.02 formula, and the deliberately adversarial ghost-onset superset test is
not itself a production defect. A suppression-shaped control (257 retained onsets, every spacing
at least 9,600 frames) fits 16,540 with confidence 0.8326848; the actual NMS-shaped case is handled.

## Diagnostic method and evidence

No application source or committed tests were changed to reproduce findings. An external Gradle
init script adds temporary JVM/Android diagnostic sources under the approved OpenCode temp path.
All compilation used the provisioned Temurin **JDK 17**. The nine JVM cases assert observed
pre-fix results, not desired correctness; **9 passed** means the observations were reproduced.
The ART timing case asserts measured-grid validity and logs cost; **1 passed** does not mean the
timing budget passed.

External evidence root:
`C:/Users/steve/AppData/Local/Temp/opencode/story-6-5-review-2026-10-30/`

- `scoped.diff` — UTF-8 review input; prior unrelated ledger hunks excluded.
- `probes.init.gradle`, `jvm/Story65ReviewProbeTest.kt`, `android/Story65FitCostReviewInstrumentedTest.kt`.
- `jvm-results/TEST-com.ocbpautomixer.core.analysis.Story65ReviewProbeTest.xml` — 9 observations,
  timestamp `2026-10-30T20:00:18.910Z`.
- `art-instrumentation.txt`, `art-fit-cost.txt` — 1 timing case, device tag `Story65FitReview`,
  device-log times 19:59:33–19:59:49 on 2026-10-30.
- `probe-build.log` — successful JDK-17 build. D8 metadata warnings persist unchanged.

The first direct test-APK install was rejected for its existing targetSdk 23. The development-only
test package was then installed with ADB's `--bypass-low-target-sdk-block`; no SDK pin, global
device policy or app data was changed. No live library DB or MP3 tags were modified.

## Authorized patch implementation (verified)

The following changes implement the ten approved items. All corresponding post-patch gates passed;
the story's ten patch checkboxes are complete. Findings/locations above describe the original review input.

- **D1:** the contract now explicitly retains the full ±5 % / one-frame search and identifies
  approximately 1,700 as the DnB-period count, not a universal ceiling.
- **D2:** for observations on the known integral capture-cell lattice, measured adoption requires
  an OLS quantisation-error bound plus final Long-period rounding error of at most 4 frames:
  `cell * sum(abs(k - mean(k))) / (2 * sum((k - mean(k))^2)) + abs(round(T) - T)`.
  This is separate from unchanged phase confidence/MIN_BEATS and creates no wait. Four-beat fits
  still record their interval but complete LOW_CONFIDENCE. Synthetic measured fixtures were
  lengthened rather than lowering the precision/confidence threshold.
- **P1/P2:** `BeatGridDoc.retainedMeasuredGrid` records coordinate provenance separately from
  current derivation trust. Legacy geometry can protect the matching committed row across range
  corrections and cheap marker repair without making the stale derivation current. Old trusted
  phrase/outro documents become explicit weak markers on stale measured repair/rejection.
- **P3/P4:** both fitted/stored intervals are checked against the plausible band; confidence and
  adoption use the final stored Long period, including the long fractional-period case.
- **P5:** the comb uses a per-candidate reciprocal and non-negative fractional turns, with
  compile-time inlining; proven histogram bounds avoid per-onset clamp calls and repeated modulo
  wrapping. A committed shared four-tempo cost observer and opt-in ART assertion were added.
- **P6:** absolute source positions are quantised before testing; a 50,000-frame source start
  now has the expected observed anchor 49,920 in unit and shared parity coverage.
- **P7/P8:** investigated fits now assert positive reference-matching intervals and the three
  established measured/confident outcomes. They have their own test/gating, independent of the
  numbered fixtures; an optional fixtures-directory override permits an absent-cohort control
  without renaming or modifying music files.

Eight newly added desired-behaviour regressions were observed failing before the source fixes.
After the first source pass those regressions passed; two old 80-beat measured fixtures then failed
the approved precision rule and were expanded. One paced policy-harness deadline subsequently
expired because its fixture duration had tripled. Only that harness allowance scaled 20 → 60 s;
production deadlines, the two-attempt cap and the precision/confidence limits were not relaxed.

### Preliminary post-optimization ART measurements

External retiming on the same Fold7 `RFCY71NTX8Y`, before the final committed-suite gate:

| Period | First observed call (ms) | Warm median (ms) | p95 (ms) |
|---|---|---|---|
| 16,540 | 106.927552 | **5.725833** | 6.463593 |
| 24,001 | 4.776250 | **4.265417** | 4.313125 |
| 35,999 | 4.530937 | **4.534531** | 4.558594 |
| 143,999 | 8.197500 | **8.201145** | 8.217657 |

The same 25-warm-up/31-sample method is used on both targets. The first process invocation still
took approximately 107 ms; its initialization/JIT breakdown was not profiled, and it is not claimed
to be a single-digit cold-start call. Derivation/first-use work remains off the UI/render path.
The 20-BPM six-minute fixture is correctly LOW_CONFIDENCE under D2 because its 120 quantised
beats cannot bound ±4-frame precision; timing still measures the complete derivation.

Evidence: `art-fit-cost-patched-2.txt`, `patched-art-instrumentation-2.txt`, `patch-red.log`,
`core-patch-pass-1.log`, `core-and-policy-pass-2.log` under the external evidence root above.
Final full regression and committed ART cost results are recorded below, alongside the focused
and real-file checks. The preliminary external timings are retained as an optimization trail.

### Completed post-patch focused and real-file checks

JDK-17 focused run, `BUILD SUCCESSFUL in 3m 41s`:

| Suite | Passed / failed / skipped |
|---|---|
| BeatGridDerivationTest | 21 / 0 / 0 |
| StructureDegradationResolverTest | 17 / 0 / 0 |
| TrackAnalysisResolverTest | 54 / 0 / 0 |
| LibraryWarmUpControllerTest | 1 / 0 / 0 |
| StructurePromotionParityTest (JVM) | 9 / 0 / 0 |
| StructureDegradationParityTest (JVM) | 9 / 0 / 0 |
| RealLibraryBeatGridProbeTest (opt-in) | 4 / 0 / 0 |

**115 focused passes**, including all new desired-behaviour regressions and explicit probe
assertion negative cases. Preserved XML is under `patched-focused-results/` in the external
evidence root; `patched-focused-and-real.log` records the successful build.

The three preserved numbered fixtures still promote in memory: **3 MEASURED / 0 LOW_CONFIDENCE**,
all interval 16,446, with compatible phrase maps. Post-rounding confidences are
0.98762375 / 0.9582609 / 0.8787879; the live library remains untouched.

| Investigated file | Post-patch interval | Confidence | Outcome |
|---|---|---|---|
| MONSTA | 16,540 | 0.93125 | MEASURED |
| PAY ATTENTION | 16,445 | 0.97 | MEASURED |
| BOMBOCLAT DUB | 16,539 | 0.8014184 | MEASURED |
| Obsolete VIP | 16,349 | 0.42028984 | LOW_CONFIDENCE |

All four now assert positive reference-matching intervals (±4); the three established measured
results also assert source/confidence. Obsolete VIP is not artificially forced over 0.6.

Shared four-period desktop fit medians: **2.2377 / 2.2411 / 2.4051 / 4.3153 ms**, each below 10 ms.
These are warmed values; first observed costs are retained in the XML.

**Absent-cohort control (P8):** set `OCBP_GRID_PROBE_FIXTURES_DIR` to an absent directory, keeping
all four investigation MP3s present. The numbered-fixture case skipped, the investigation case
still ran and passed, and assertion negative cases passed: **2 passed / 0 failed / 1 skipped**.
No music files were renamed/deleted. Evidence: `absent-cohort-control.log` and
`absent-cohort-control.xml`; this controlled run completed successfully in 5 s.

### Reproduction commands for committed review coverage

```powershell
$env:JAVA_HOME = "$env:USERPROFILE\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"
$env:ANDROID_SERIAL = "RFCY71NTX8Y"
.\gradlew.bat :platformAudio:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=com.ocbpautomixer.audio.StructurePromotionParityInstrumentedTest,com.ocbpautomixer.audio.StructureDegradationParityInstrumentedTest' '-Pandroid.testInstrumentationRunnerArguments.ocbpGridFitCost=1' --console=plain

$env:OCBP_GRID_PROBE = "1"
$env:OCBP_GRID_PROBE_FIXTURES_DIR = $null
.\gradlew.bat :platformAudio:desktopTest --tests '*RealLibraryBeatGridProbeTest' --console=plain

# Independent-cohort negative control: no numbered MP3 files at this location.
$env:OCBP_GRID_PROBE_FIXTURES_DIR = "$env:LOCALAPPDATA\Temp\opencode\story-6-5-review-2026-10-30\no-numbered-fixtures"
.\gradlew.bat :platformAudio:desktopTest --tests '*RealLibraryBeatGridProbeTest.*AC-8*' --tests '*RealLibraryBeatGridProbeTest.*P7*' --console=plain
$env:OCBP_GRID_PROBE_FIXTURES_DIR = $null
$env:OCBP_GRID_PROBE = $null
```

## Final post-patch gate and disposition

`BUILD SUCCESSFUL in 4m 35s`, with the provisioned JDK 17; XML totals verified:

| Gate | Passed | Failed/errors | Skipped | Total |
|---|---:|---:|---:|---:|
| `:sharedCore:jvmTest` (full) | 720 | 0 | 0 | 720 |
| `:platformAudio:desktopTest` (full) | 149 | 0 | 3 opt-in probes | 152 |
| `:composeApp:desktopTest` (full) | 97 | 0 | 0 | 97 |
| Fold7 structure promotion/degradation suites | 19 | 0 | 1 unrelated promotion-cost case | 20 |

**966 desktop passes + 3 skips; 19 ART passes + 1 skip.** All three Android Kotlin compiles also
passed. The ART run explicitly used `ANDROID_SERIAL=RFCY71NTX8Y` and
`ocbpGridFitCost=1`; timestamp `2026-10-30T20:40:07`. The new committed numerical/migration/parity
and timing cases passed. Existing picker/pool/commit/fallback policy cases remained green.

Committed four-tempo ART cost test (25 warm-ups, 31 samples), from tag `OcbpGridFitCost`:

| Period | First observed call (ms) | Warm median (ms) | p95 (ms) |
|---|---|---|---|
| 16,540 | 13.120989 | **5.660313** | 9.369375 |
| 24,001 | 4.654375 | **4.272500** | 4.298906 |
| 35,999 | 4.545000 | **4.553594** | 4.885000 |
| 143,999 | 8.311146 | **8.240990** | 8.319063 |

Every warmed median is below the unchanged 10-ms target. This does not claim a cold-process
deadline: the earlier standalone first invocation measured approximately 107 ms. All such work
remains on the analysis lane, not the audio callback/UI. D8 metadata warnings remain non-blocking;
no toolchain pin was changed to suppress them.

**Disposition:** D1/D2 resolved, all 10 patches applied/verified, 0 open in-scope items, W1 retained
as a pre-existing deferral, 2 dismissed. Story and sprint status: `done`. The untouched W1 consumer
issue means this review does not promise that BPM-label tempo locking already uses measured rates.

Final evidence: `final-patched-gate.log`, `final-committed-art-cost.txt`, the full module XML reports
and the preserved focused/control XML under the external evidence root. Protected version/schema,
detector, tag, audio, scheduler and UI lanes were checked unchanged against baseline. No live
library or MP3 files were modified, and no commit or push was made.

Final definition-of-done validator: **PASS** — 37 checked task/review items, 10 approved patches
checked, 19 story-owned files, matching `done` statuses, baseline retained, exact full-suite counts
and production scope verified. Scoped `git diff --check` passed (line-ending warnings only).
Evidence: `final-definition-of-done.log` under the external evidence root.

## Post-closure manual-test launch

At the owner's request, launched `run-windows-client.bat` from the updated source with
`JAVA_HOME` pointing at the provisioned JDK 17. Native window **OCBP Auto Mixer** was confirmed
open, Java PID **23032**, start time **2026-10-30 20:47:58**. The client was left running for
the owner's testing; no human listening/long-live-set result is claimed by this review.

Startup log: `C:/Users/steve/AppData/Local/Temp/opencode/windows-client-post-6-5.log`.
No rescan is required for these changes: the desktop root enables background library warm-up,
and stale grid/phrase/outro cache documents refresh automatically when tracks are inactive.
Loaded/armed tracks are not rewritten underneath playback. Library ingest and BPM/key tag policy
are unchanged. Normal app persistence/cache updates after this authorized launch are distinct
from the read-only/in-memory verification work described above.
