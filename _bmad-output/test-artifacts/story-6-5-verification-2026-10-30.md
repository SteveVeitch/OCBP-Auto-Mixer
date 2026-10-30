# Story 6.5 verification — 2026-10-30

Beat Grid interval precision (robust sub-frame tempo fit). Baseline `515d482` (HEAD at story start).

The measurements below are the **implementation-close snapshot before code review**. The review
found additional migration/numerical and ART cost gaps; authorized fixes and follow-up evidence are
tracked in `story-6-5-review-2026-10-30.md`. Do not treat the initial gate as post-review verification.

## What the fix does

`StructureDetector` emits onsets on the 10 ms analysis frame (`index * frameSize`), so every
consecutive-beat gap in `StructureSignals.beatPositions` is a multiple of 480 frames at the 48 kHz
anchor. `BeatGridDerivation.measureInterval` medians those quantised gaps, which collapsed to a cell
multiple — 16 320 frames (176.47 BPM) for nearly the whole library — while the true periods are
~16 440–16 560. The ~1.3 % error drifts a full beat every ~83 beats, which produced uniform residuals
and a confidence plateau at ≈0.5, marked 261 of 264 grids `LOW_CONFIDENCE`, and starved the structure-aware
scheduler.

Story 6.5 keeps the median as the **coarse** estimate and adds:

1. a comb search over `coarse × (1 ± 5 %)` (1-frame step, 100-bin phase histogram, ±0.2-beat support
   window, deterministic tie-break),
2. iterative ordinary least squares over `(k_i, b_i)` with `INTERVAL_TOLERANCE_RATIO` outlier
   rejection (≤6 passes, 0.01-frame convergence),
3. a tighter **adoption guard** (`ADOPTION_BPM_TOLERANCE_RATIO = 0.02`) so a fitted grid only replaces
   the precise BPM-derived grid when the two lanes agree within 2 %,
4. a **derivation fingerprint** on `BeatGridDoc` (`"beat-grid/robust-interval-fit-v2"`) so every
   pre-fix doc decodes as stale and is re-derived through the existing Story 7.3 warm-up.

The first steady beat and preferred Downbeat must also belong to the fitted phase. Their stored
anchor remains an observed onset (not the least-squares intercept). A regression test demonstrated
that otherwise a short locally regular pickup could steal the anchor, undo the whole-track fit's
phase support and incorrectly suppress confidence. The existing tolerances and anchor preference are
unchanged.

No change to `StructureDetector`, `KotlinDetectionPort`, the tag lane, the schema, the audio path or
the scheduler.

## Before — live library snapshot (2026-10-30, pre-fix code)

`~/.ocbp_auto_mixer/ocbp_auto_mixer.db`, 264 analysed rows:

| Measure | Value |
|---|---|
| `beat_grid_doc.source` | 261 `LOW_CONFIDENCE`, 3 `MEASURED` |
| doc `confidence` in 0.45..0.55 | 192 rows (the plateau) |
| doc `intervalFrames` | 174 × 16 320, 55 × 16 800, 28 × 0, 3 × 15 840, 2 × 18 240, 1 × 15 360, 1 × 17 280 |
| doc interval vs committed BPM grid interval | 260 of 264 **disagree** (only 4 agree) |
| distinct committed (BPM-derived) intervals | 163 |
| docs carrying `derivationFingerprint` | 0 |
| rows with a non-empty phrase map | 3 |
| rows with non-zero outro confidence | 3 |

The committed BPM-derived grid column was always precise (163 distinct intervals); the derived grid
was the quantised one. The 2026-10-30 live Windows run (1 h 39 m, 52 auto-mix transitions) recorded
100 MixPlans, every one `mode: "mvp"`, `usedPhraseMap: false`, `usedOutro: false` — the direct
consequence.

## After — opt-in real-library probe

`platformAudio/src/desktopTest/.../RealLibraryBeatGridProbeTest.kt`, run through the **real lane**:
`DesktopDecodePort` → the real `StructureDetector` whole-track capture via
`KotlinDetectionPort.openStructureCapture` → `BeatGridDerivation`. The repository fixtures seed an
**in-memory copy** from their preserved analysis exports and exercise
`TrackAnalysisResolver.promoteIfEligible`; the four investigation tracks exercise
`detectAndPersist`. Requested chunk pacing is zero; optional promotion still uses its existing
cooperative pacing. Tag adapters do not open or modify files; the live library is not written.

```powershell
$env:JAVA_HOME = "$env:USERPROFILE\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"
$env:OCBP_GRID_PROBE = "1"
.\gradlew.bat :platformAudio:desktopTest --tests '*RealLibraryBeatGridProbeTest' --console=plain -i
```

### Repository fixtures (asserted, AC-8)

| file | detected BPM | BPM grid interval | fitted interval | delta | confidence | source | phrase map | outro |
|---|---|---|---|---|---|---|---|---|
| `30.mp3` | 176.02 | 16 362 | **16 446** | 0.51 % | 0.988 | `MEASURED` | 0.80, 12 boundaries | present |
| `76.mp3` | 176.07 | 16 357 | **16 446** | 0.54 % | 0.958 | `MEASURED` | 0.80, 16 boundaries | present |
| `220.mp3` | 175.99 | 16 364 | **16 446** | 0.50 % | 0.877 | `MEASURED` | 0.80, 20 boundaries | present |

All three: `MEASURED`, confidence ≥ 0.6, within 2 % of the BPM grid, never 16 320, and the committed
`beatGrid` column equals the fitted interval (the doc became the row's grid).

Paired before/after counts for this **same three-row fixture cohort** (preserved exports under
`platformAudio/build/diagnostic-real/desktop/`, promoted in memory):

| Measure | Before | After |
|---|---|---|
| `MEASURED` / `LOW_CONFIDENCE` | 0 / 3 | **3 / 0** |
| doc interval = 16 320 | 3 | **0** |
| current derivation fingerprint | 0 | **3** |
| non-empty phrase maps | 0 | **3** |

The preserved grid confidences are 0.46782178 (`30`), 0.47652173 (`76`) and 0.51370853 (`220`);
each had an empty phrase map and a 0.0-confidence outro. These are sample counts, not a claim that
the 264-row live library has already converged.

### The four tracks measured on 2026-10-30 (AC-8's second clause, files present)

| track | detected BPM | BPM grid | fitted interval | 2026-10-30 fine-scan figure | confidence | source |
|---|---|---|---|---|---|---|
| MONSTA | 174.61 | 16 494 | **16 540** | 16 540 (support 0.89) | 0.93 | `MEASURED` |
| PAY ATTENTION | 175.69 | 16 392 | **16 445** | 16 444 (support 0.95) | 0.97 | `MEASURED` |
| BOMBOCLAT DUB | 173.91 | 16 560 | **16 539** | 16 536 (support 0.80) | 0.78 | `MEASURED` |
| Obsolete VIP | 176.15 | 16 349 | **16 349** | 16 352 (support 0.63) | 0.40 | `LOW_CONFIDENCE` |

The fitted intervals agree with the earlier fine-interval scan within **3 frames on all four**.
Three also clear `MIN_CONFIDENCE = 0.6`. BOMBOCLAT DUB initially scored only 0.24 because the local
pickup had stolen the fitted phase; the anchor regression fix raises it to 0.7765958 without any
threshold change.

Obsolete VIP still scores 0.40 under the preserved observed-onset/Downbeat-anchor confidence policy
and remains `LOW_CONFIDENCE`. This fresh detection retains its BPM-derived grid. **Promotion of an
existing row instead keeps whatever grid that row already commits**, including a legacy measured
grid; a completed low-confidence outcome does not guarantee that an old bad grid was repaired.
Further investigation of that track's onset/anchor confidence is deferred, not diagnosed as a
detector-only problem.

`MIN_CONFIDENCE` was **not** tuned to force adoption.

## After — what the live library will do

Every one of the 264 stored docs predates the derivation fingerprint, so all of them now decode as
**stale** (`BeatGridDoc.decode` → `null`):

- `isMeasuredGrid` stops trusting them, `Resolution.Instant.gridRefreshNeeded` is true, and Story 7.3's
  `isPromotionEligible` queues the row (including the 3 rows that were `MEASURED`).
- On load, `refreshStructureIfNeeded` performs the cheap marker repair (committed grid untouched);
  the actual re-derivation happens on the low-priority warm-up queue, nearest-to-play-first, at
  ≈118 s per 180 s track on the Fold7 — i.e. hours of background work, by design.
- Until a row is re-derived it keeps whatever grid it already committed. A confident promotion
  replaces it; a low-confidence completion keeps it even if it was a bad legacy `MEASURED` grid.
  The story explicitly preserves that no-live-grid-change/keep-committed rule.

The live library's post-warm-up counts are therefore not claimed here; the probe is the evidence that
the re-derivation improves the measured sample on real audio.

## Fit cost and negative controls

- Six-minute synthetic 174.12 BPM track: **1,044 quantised beats**, **1,633 candidate intervals**
  around the coarse 16 320, 25 warm-ups + 31 measurements. Desktop JDK 17: median **3.6509 ms**,
  p95 **4.199 ms**, maximum **4.243 ms** (`2026-10-30T19:33:08.319Z`). The opt-in test asserts a
  warmed median below 10 ms; timing is not asserted in the default gate.
- An initial measurement was **65.9524 ms** median. Replacing per-beat floating-point remainder
  with fractional turns (`turns - floor(turns)`) and precomputing primitive offsets removed that
  hot-path cost. Candidate search, scoring, tie-breaks and precision assertions are unchanged.
- Temporarily bypassing the fit with the coarse median made **6 of 15** derivation tests fail;
  restoring it returns all 15 to green. The locally regular pickup test separately failed before
  the fitted-phase anchor check and passed after it.
- The search width is the specified ±5 % of the coarse interval: approximately 1,700 candidates at
  the story's DnB tempo, not a universal fixed cap at every tempo in the 20–400 BPM plausible band.
- AC-5's explanatory example has an arithmetic typo: **1.07 % is inside 2 %, not outside**. The
  implementation uses the specified 0.02 adoption guard; the fit, not that guard, removes the
  16 320 artefact. The existing 131-vs-128 BPM test intentionally changes from measured to rejected
  under the tighter guard; 129-vs-128 remains accepted.

## Gates

Desktop (JDK 17, Temurin 17.0.20), all green:

| Suite | Result |
|---|---|
| `:sharedCore:jvmTest` | **711 passed**, 0 failed, 0 skipped (was 700; +11 Story 6.5 cases) |
| `:platformAudio:desktopTest` | **147 passed**, 0 failed, **2 skipped** (149 total; the two opt-in probe/cost cases passed separately with `OCBP_GRID_PROBE=1`) |
| `:composeApp:desktopTest` | **97** / 0 failed |
| `:sharedCore:` / `:platformAudio:` / `:composeApp:compileDebugKotlinAndroid` | green |

Focused suites: `BeatGridDerivationTest` 15/15, `TrackAnalysisResolverTest` 54/54,
`StructureDegradationResolverTest` 14/14; desktop promotion parity 8/8. Final full gate is
**955 desktop passes + 2 skipped**, zero failures, `BUILD SUCCESSFUL in 4m 3s`.

Fold7 (`RFCY71NTX8Y`, SM-F966B, Android 17) — shared structure policy suites:

| Suite | Result |
|---|---|
| `StructurePromotionParityInstrumentedTest` | **8 passed**, 0 failed, 1 opt-in cost case skipped (9 total) |
| `StructureDegradationParityInstrumentedTest` | **9 passed**, 0 failed |

Final combined run: **18 tests, 17 passed, 0 failures, 1 skipped**, `2026-10-30T19:40:16`, explicitly
targeted with `ANDROID_SERIAL=RFCY71NTX8Y`. The new shared cases execute the quantised interval and
pickup phase checks plus stale-marker repair, measured promotion, 2 % rejection and no-retry
convergence on both JVM and ART. Existing pool/picker/commit/fallback cases remain green.

Earlier in the checkpointed run, the first device invocation aborted in ddmlib (`AdbHelper.setDevice`
/ "Test run failed to complete. No test results"). Its retry passed the original 16 policy cases;
the final 18-case run above includes the added 6.5 parity coverage.

The final Android packaging emitted D8 Kotlin-metadata rewriting warnings with the unchanged
toolchain. They are non-blocking in this run: the APK packaged and all selected ART tests completed.
No Kotlin/AGP/R8/JDK pins were changed to suppress them.

Definition-of-done validation passed: all **26** task/subtask checkboxes complete, **14** story-owned
files listed (the earlier nine-story batch-review carry-over explicitly excluded), baseline retained,
story and sprint status both `review`, exact full-suite counts checked against JUnit XML, and
production changes confined to the derivation/doc. Scoped `git diff --check` passed; only Git's
line-ending normalization warnings were printed. No separately configured Kotlin lint gate was found.

## What this does not rescue

- **Half/double pulse lock**: if the coarse median lands on a subdivision, the ±5 % search window
  cannot recover the true beat and the octave gate rejects the implied tempo (marked low-confidence).
  Out of scope by the story; recorded in `deferred-work.md`.
- **Weak-but-correct interval** (Obsolete VIP above): the fitted interval agrees with the fine scan,
  but confidence stays below 0.6. A low-confidence promotion keeps the existing committed grid and
  is a completed outcome, including when that committed grid is a bad legacy measured grid.
- **Promotion latency**: the library converges at warm-up pace, not instantly.

## Post-review verification and closure

The owner resolved D1 to retain the full ±5 % search and D2 to fail closed on insufficient
quantised precision. All 10 review patches were applied, including durable measured-coordinate
provenance, invalidation of rejected legacy dependent timing, fitted/stored plausibility,
rounded-grid confidence, ART hot-path optimization and independent/reference-checked probes.

Final full gate (JDK 17): **720 sharedCore + 149 platformAudio + 97 Compose = 966 desktop passes**,
0 failures, 3 opt-in desktop skips. All three Android Kotlin compiles passed. Fold7 `RFCY71NTX8Y`:
**19 passed, 0 failures, 1 unrelated promotion-cost skip** (20 total), including committed fit-cost
assertions; timestamp `2026-10-30T20:40:07`. `BUILD SUCCESSFUL in 4m 35s`.

Committed Fold7 four-period warmed medians: **5.660313 / 4.2725 / 4.553594 / 8.24099 ms**, all <10 ms.
Desktop medians: **2.2377 / 2.2411 / 2.4051 / 4.3153 ms**. First-use measurements remain separately
reported, not claimed to meet the warmed benchmark. Focused/real-file tests: 115 passes; missing
numbered-cohort control: 2 passes + 1 skip, with investigation tracks still exercised.

The three numbered fixtures still promote in memory to measured 16,446-frame grids. Final
investigated confidences are MONSTA 0.93125, PAY ATTENTION 0.97, BOMBOCLAT DUB 0.8014184 and
Obsolete VIP 0.42028984 (still LOW_CONFIDENCE). No live library or MP3 tags were rewritten.

Story/sprint status: `done`. The pre-existing measured-rate/BPM-lock consumer issue W1 remains
deferred, not silently fixed. Full review evidence and limitations are in
`story-6-5-review-2026-10-30.md`. No commit or push was made.
