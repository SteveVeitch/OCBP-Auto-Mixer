---
baseline_commit: 515d482835bbb2533a529be1e3d4f5d2ae371a19
---
# Story 6.5: Beat Grid interval precision — robust sub-frame tempo fit

Status: done

## Story

As a user,
I want each track's measured beat grid to carry its *true* tempo and phase,
so that phrase-aligned, true-downbeat mixes actually engage on my library instead of falling back to the MVP heuristic (ENH FR-1, ENH FR-2, ENH FR-4, ENH FR-5; UJ-1, UJ-3).

## Acceptance Criteria

1. **Given** a captured `StructureSignals` whose true beat period is **not** a multiple of the 10 ms
   analysis frame (e.g. 16 540 frames ≈ 174.12 BPM) and whose `beatPositions` are quantised to
   10 ms cells (as `StructureDetector` emits them), with sufficient beat-span evidence to bound
   quantisation plus stored-period rounding error within ±4 frames,
   **When** `BeatGridDerivation.derive` runs,
   **Then** `intervalFrames` is within **±4 frames** of the true period and the doc is
   `GridSource.MEASURED` with `confidence >= MIN_CONFIDENCE` — instead of today's 16 320
   (176.47 BPM) `LOW_CONFIDENCE` result (ENH FR-1).
   **And** insufficient quantised precision evidence completes as `LOW_CONFIDENCE`, retaining the
   committed grid with no additional wait (owner review decision D2).
2. **And** the measured interval comes from a **comb-supported search** over candidate intervals
   around the robust coarse estimate, followed by an **iterative least-squares refinement with
   outlier rejection** over the whole onset list — pure `commonMain`, deterministic (no RNG, no
   clock, no accumulation-order dependence), never throws, and bounded work (full ±5 % search in
   one-frame steps; approximately 1 700 candidates at the DnB period, with count scaling with the
   coarse interval — not a universal ceiling; single-digit milliseconds for a 6-minute track).
   This preserves the prescribed search per owner review decision D1.
3. **And** Story 6.2's anchor contract is unchanged: `startFrame` is still the first beat of the
   **steady grid**, preferring the earliest `downbeatCandidates` entry that lies on the fitted
   grid; an Off-Grid Intro still resolves to the first steady beat, never to file position zero —
   and with the fitted interval the steady region is no longer truncated after ~47 beats
   (ENH FR-2).
4. **And** `confidence` keeps its meaning (the fraction of post-anchor beats within
   `INTERVAL_TOLERANCE_RATIO` of the fitted grid) and `MIN_CONFIDENCE` stays **0.6** — it is not
   tuned to force adoption. A grid that is genuinely off the beat still falls back to the MVP
   grid with no stall (ENH FR-7).
5. **And** a `MEASURED` grid is adopted as the row's committed `BeatGrid` only when its implied
   tempo agrees with the supplied reference BPM within a new, tighter
   `ADOPTION_BPM_TOLERANCE_RATIO = 0.02`; outside it the doc records the fitted
   start/interval/confidence as `LOW_CONFIDENCE` and the committed grid is **kept** (the
   regression that shipped: 16 320 = 176.47 BPM vs the detector's 174.61 is a 1.07 % disagreement
   — inside the existing 5 % octave gate, outside 2 %).
6. **And** `BeatGridDoc` carries a persisted **derivation fingerprint**
   (`"beat-grid/robust-interval-fit-v2"`), presence-checked exactly like
   `PhraseMapDoc`/`OutroAnatomyDoc`, so a doc encoded before this change decodes as **stale
   (absent)**: `isMeasuredGrid` stops trusting it, `Instant.gridRefreshNeeded` is true, and
   Story 7.3's `isPromotionEligible` queues the row for re-derivation. `AnalysisResult.CURRENT_VERSION`
   and `StructureSignals.FINGERPRINT` are **not** bumped (the raw-signal contract is unchanged,
   AD-26), and no MP3 tag is read or written by this story (ENH NFR-D/E).
7. **And** convergence holds end-to-end: re-deriving a previously `MEASURED`-but-stale row through
   Story 7.3's `promoteMeasuredStructureIfUnchanged` replaces committed grid + doc + phrase map +
   outro in one atomic guarded write; a low-confidence re-derivation records `LOW_CONFIDENCE`,
   keeps the committed grid and produces no boundaries on an untrusted grid; a completed outcome
   leaves the warm-up eligible set (no re-analysis loop).
8. **And** real-library evidence is recorded: an opt-in desktop probe over the repository's real
   MP3 fixtures (`30.mp3`, `76.mp3`, `220.mp3` under
   `_bmad-output/test-artifacts/auto-mix-timing-diagnostic-2026-10-25/baseline-complete/inputs/desktop/`)
   derives `MEASURED` grids whose interval matches the row's precise BPM-derived grid interval
   within 2 %, with confidence ≥ 0.6 and no interval equal to the 16 320 quantisation artefact;
   the same probe (or the same code path) re-derives the four tracks measured on 2026-10-30
   (MONSTA, PAY ATTENTION, BOMBOCLAT DUB, Obsolete VIP) when their files are present. Before/after
   row counts are recorded in the verification artifact.
9. **And** behaviour is identical on Android ART and the desktop JVM, every existing
   derivation/resolver/planner/policy suite stays green, and there is no change to
   `StructureDetector`, `KotlinDetectionPort`, the tag lane, the SQLDelight schema, the audio path,
   or the scheduler (AD-13/14/18/20/28, ENH NFR-A/B).

### Acceptance interpretation

- **"Stale (absent) doc"** = `BeatGridDoc.decode` returns `null` for a row whose stored doc lacks
  the new `derivationFingerprint` field or carries a different value. It is treated exactly like a
  corrupt/missing doc today: the committed `beatGrid` column is untouched by decoding, the marker
  repair in `refreshStructureIfNeeded` rewrites it as `BPM_FALLBACK`, and Story 7.3 promotion
  replaces it. No schema change, no migration, no version bump (AD-26).
- **"Adoption guard"** applies where a `MEASURED` doc becomes the committed grid —
  `TrackAnalysisResolver.detectAndPersist` (L459-463) and `promoteIfEligible` (L601-611). Both
  already branch on `source == MEASURED`; the guard is implemented inside `derive` (the doc is
  returned as `LOW_CONFIDENCE`), so both call sites keep one rule and neither gains a second
  precision lane.
- **"No worse than today"** while a stale row is queued: the deck keeps whatever grid the row
  already commits. For the two rows that shipped a bad `MEASURED` grid the deck keeps that grid
  until warm-up promotes it — which is today's behaviour, not a regression — and promotion is
  nearest-to-play-first on the warm-up queue.
- **Reference BPM** is the value the caller already passes: `detectedResult.bpm` in
  `detectAndPersist`, `cached.bpm` in `promoteIfEligible`/`refreshStructureIfNeeded`. The guard is
  inert when no reference is supplied (existing behaviour preserved).
- **Precision adoption (owner D2)** is separate from phase confidence and `MIN_BEATS = 4`.
  For onsets on the known integral capture-cell lattice, the fit's quantisation uncertainty plus
  final Long-period rounding error must be ≤4 frames. Insufficient evidence is a completed weak
  result, not analysis-pending; sample-precision non-cell raw observations keep their existing
  contract. Short synthetic fixtures that require measured adoption must supply enough evidence.
- **Fit-cost measurement** uses the same warmed median (25 warm-ups, 31 measurements) on JVM and
  ART; first observed call cost is reported separately, including runtime first-use overhead.
  No first-call initialization cost is hidden or claimed to meet the warmed benchmark.

## Tasks / Subtasks

- [x] **Task 1: Robust sub-frame interval fit** (AC: 1, 2, 3, 4)
  - [x] In `BeatGridDerivation`, keep `measureInterval` as the **coarse** estimate (median of the
        plausible-band positive consecutive diffs) and add the fit:
        `fitGrid(beats, coarse, sampleRate, expectedBpm): GridFit?` returning
        `intervalFrames: Double` + `anchor: Double`.
  - [x] Comb search: candidate intervals
        `coarse × (1 ± INTERVAL_SEARCH_RATIO)` (`INTERVAL_SEARCH_RATIO = 0.05`, step 1 frame —
        ≈1 650 candidates for a 16 500-frame period). Score each candidate by the best phase
        support: a 100-bin histogram of `((beat - beats.first()) mod T) / T`, sliding a
        `±PHASE_SUPPORT_HALF_WIDTH` (`0.2` beat) window and taking the max bin sum / beat count.
        Tie-break deterministically: higher support, then smaller `|T - coarse|`, then (when a
        reference BPM is given) smaller `|T - bpmInterval|`.
  - [x] Least-squares refinement: from the best-supported phase, assign
        `k_i = round((b_i - anchor) / T)`, drop beats whose residual exceeds
        `INTERVAL_TOLERANCE_RATIO · T`, fit `b = anchor + k·T` by ordinary least squares, repeat
        (`FIT_ITERATIONS = 6`, stop when `|ΔT| < 0.01` frames). Guard degenerate cases
        (`Σ(k-k̄)² == 0`, fewer than `MIN_BEATS` inliers, non-finite values) → `null` →
        the existing marked low-confidence result.
  - [x] Move `firstSteadyBeat` / `firstDownbeatOnGrid` / `onGridFraction` to the `Double` interval
        internally; round once at the doc boundary (`startFrame`, `intervalFrames` remain `Long`).
        Keep every existing constant's meaning; `MIN_CONFIDENCE` stays `0.6`.
  - [x] Document in the KDoc *why* the fit replaces the median (10 ms onset quantisation makes
        per-interval medians quantised; the slope of hundreds of beats averages the quantisation
        away) and why the port's raw onsets are **not** re-interpolated in derivation (the port is
        the raw-signal source of truth, AD-27; the regression does it without changing the
        contract).

- [x] **Task 2: Adoption guard against the precise BPM grid** (AC: 5)
  - [x] Add `ADOPTION_BPM_TOLERANCE_RATIO = 0.02` and apply it **after** the fit: when a reference
        BPM is supplied and `|impliedBpm(fitted) - reference| > reference · 0.02`, return the
        marked result `BeatGridDoc(fittedStart, fittedInterval, confidence, LOW_CONFIDENCE)` —
        never `MEASURED`, never zeroed values.
  - [x] Keep `BPM_AGREEMENT_TOLERANCE_RATIO = 0.05` as the hard octave/subdivision gate (it stays
        on the coarse estimate too), and keep the no-reference behaviour inert.
  - [x] Assert the two call sites (`detectAndPersist`, `promoteIfEligible`) need **no** change:
        both already branch on `source == MEASURED`; add a resolver test proving a
        guard-rejected derivation keeps the committed grid and writes `LOW_CONFIDENCE`.

- [x] **Task 3: Derivation fingerprint on the grid doc** (AC: 6, 7)
  - [x] Add `derivationFingerprint: String = FINGERPRINT` to `BeatGridDoc` with
        `const val FINGERPRINT = "beat-grid/robust-interval-fit-v2"`; mirror `PhraseMapDoc`:
        `Json { ignoreUnknownKeys = true; encodeDefaults = true }`, a
        `"derivationFingerprint" in jsonObject` presence check in `decode`, and
        `derivationFingerprint == FINGERPRINT` in `hasValidInvariants`. A legacy doc (field absent)
        decodes to `null`.
  - [x] Do **not** touch `AnalysisResult.CURRENT_VERSION`, `StructureSignals.FINGERPRINT`,
        `PhraseMapDoc.FINGERPRINT` or `OutroAnatomyDoc.FINGERPRINT`: the raw signals and the
        phrase/outro algorithms are unchanged; their stored docs are invalidated against the
        promoted grid by the existing `isCompatibleWith` / `decode(..., grid)` compatibility check
        and rewritten by the same promotion write.
  - [x] Confirm the invalidation chain with tests: stale doc → `decode == null` →
        `Resolution.Instant.gridRefreshNeeded` true → `isPromotionEligible` true for a
        `MEASURED` legacy row (today `MEASURED` short-circuits to `false`) → promotion rewrites
        committed grid + doc + phrase + outro; `refreshStructureIfNeeded` repairs the marker to
        `BPM_FALLBACK` without moving the committed grid.

- [x] **Task 4: Tests — synthetic red/green + invariants** (AC: 1-6, 9)
  - [x] Red first: a `quantisedSteady(trueIntervalFrames, count, cellFrames = 480)` helper that
        emits onsets at `floor(i · trueInterval / cell) · cell` (the exact artefact observed on
        the real library). With `trueInterval = 16 540`, `count = 300`: today the median is 16 320
        and the doc is `LOW_CONFIDENCE`; after the fix it must be `MEASURED` with
        `|interval - 16 540| <= 4` and `confidence >= 0.6`. Add a second case at 16 444 (PAY
        ATTENTION) and one with extra off-beat onsets (~15 % half-beat spacings) to prove
        robustness to the observed onset mix.
  - [x] Preserve every existing `BeatGridDerivationTest` case (steady 128 BPM exactness, Off-Grid
        Intro anchor at 50 000, uneven capture stays `LOW_CONFIDENCE`, octave-off reference
        flagged, Downbeat-candidate anchor, determinism, degenerate/undersized fail-closed, codec
        round-trip). Adjust only where the fitted interval legitimately changes the assertion
        (e.g. a quantised fixture), never by loosening a threshold.
  - [x] New invariants: a long quantised train keeps a steady region spanning the whole track
        (no ~47-beat truncation); the adoption guard rejects a fitted grid > 2 % from the
        reference and accepts one within it; `BeatGridDoc.decode` returns `null` for a
        hand-built legacy JSON payload without the fingerprint and round-trips a new doc.
  - [x] Resolver tests: guard-rejected derivation keeps the committed grid; stale `MEASURED` row
        is promotion-eligible and promotion publishes grid + docs together (extend
        `StructureDegradationResolverTest` / `TrackAnalysisResolverTest`).

- [x] **Task 5: Real-library evidence probe** (AC: 8)
  - [x] Add an opt-in desktop probe (e.g.
        `platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/RealLibraryBeatGridProbeTest.kt`,
        gated by `System.getenv("OCBP_GRID_PROBE") == "1"`, skipped otherwise) that runs the real
        capture (`DesktopDecodePort` + `KotlinDetectionPort.openStructureCapture`) over
        `30.mp3`, `76.mp3`, `220.mp3` from
        `../_bmad-output/test-artifacts/auto-mix-timing-diagnostic-2026-10-25/baseline-complete/inputs/desktop/`,
        derives the grid and prints/asserts: source `MEASURED`, `confidence >= 0.6`,
        `|interval - bpmInterval| / bpmInterval <= 0.02`, `interval != 16 320`. Skip cleanly when
        the files are absent (they are git-ignored fixtures).
  - [x] Record the probe output plus the before/after library counts in
        `_bmad-output/test-artifacts/story-6-5-verification-2026-10-30.md`; include the 2026-10-30
        probe reference figures (MONSTA 16 540 @ 0.89 support, PAY ATTENTION 16 444 @ 0.95,
        BOMBOCLAT DUB 16 536 @ 0.80, Obsolete VIP 16 352 @ 0.63).

- [x] **Task 6: Gate, parity, and follow-ups** (AC: 7, 9)
  - [x] Desktop gate (JDK 17): `:sharedCore:jvmTest`, `:platformAudio:desktopTest`,
        `:composeApp:desktopTest`, plus `:sharedCore:compileDebugKotlinAndroid`,
        `:platformAudio:compileDebugKotlinAndroid`, `:composeApp:compileDebugKotlinAndroid`.
  - [x] Fold7 parity: run the shared structure policy suites
        (`StructurePromotionParityInstrumentedTest`, `StructureDegradationParityInstrumentedTest`)
        and record the device serial.
  - [x] Record anything the fix does **not** rescue (e.g. tracks whose coarse median locks to a
        half/double pulse and therefore never enters the search window) in
        `_bmad-output/implementation-artifacts/deferred-work.md` — do not widen the search to
        sub-multiples in this story.

### Review Findings

- [x] [Review][Patch] **D1 — Record the approved tempo-dependent candidate budget.**
  The required ±5 % one-frame search takes 2,401 candidates at 120 BPM and 14,401 at 20 BPM,
  exceeding the AC's approximately 1,700 ceiling. Choose a tempo-specific example or a universal
  cap requiring a changed search. **Owner decision: keep the full ±5 % / one-frame search;
  approximately 1,700 is the DnB example, not a universal ceiling.** The separate measured Android
  timing failure is still P5. Apply the corresponding contract/verification clarification.
- [x] [Review][Patch] **D2 — Fail closed when quantised evidence cannot support the precision promise.**
  Four onsets from a true 16,540-frame train produce a confident measured interval of 16,464
  (76-frame error). Choose insufficient-evidence fallback versus explicitly limiting ±4-frame
  precision to the long/full-track cases. **Owner decision: insufficient quantised evidence must
  become LOW_CONFIDENCE, with no wait and the existing committed grid retained.** Keep the strict
  precision goal and update affected short-fixture expectations; do not lower MIN_CONFIDENCE.
- [x] [Review][Patch] **P1 — Clear trusted dependent structure after rejected stale-grid re-derivation.**
  [sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/BeatGridDoc.kt:109;
  sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt:612-623]
  HIGH — reproduced a completed LOW_CONFIDENCE legacy row whose old 0.8-confidence phrase map
  and 0.9-confidence outro still schedule with `usedPhraseMap=true`, `usedOutro=true` (AC-7).
- [x] [Review][Patch] **P2 — Preserve committed measured-grid range protection through staleness and marker repair.**
  [sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/BeatGridDoc.kt:109;
  sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt:228-245,525-535]
  MEDIUM — a range change rescales legacy `BeatGrid(45120,22560)` to `(90000,45000)` before
  guarded promotion. This also happens after cheap marker repair erases measured provenance.
- [x] [Review][Patch] **P3 — Recheck the plausible tempo band after interval fitting.**
  [sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/BeatGridDerivation.kt:134-150]
  MEDIUM — a quantised 144,200-frame train against 20 BPM is adopted as MEASURED at 19.972 BPM,
  outside the preserved 20–400 band. Validate the fitted/stored period, not only the coarse gaps.
- [x] [Review][Patch] **P4 — Calculate persisted confidence against the persisted rounded interval.**
  [sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/BeatGridDerivation.kt:145-155]
  MEDIUM — a 20,000-beat 16,540.5-frame train stores interval 16,541 with confidence 1.0, while
  the stored grid actually supports only 0.38965 of onsets. Re-evaluate confidence/adoption on
  the grid the scheduler receives (long-track reproduction; approximately 115 minutes).
- [x] [Review][Patch] **P5 — Meet and measure the six-minute fit budget on ART.**
  [sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/BeatGridDerivation.kt:225-242,359-364;
  platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/RealLibraryBeatGridProbeTest.kt:128-145]
  MEDIUM — measured on Fold7 RFCY71NTX8Y: DnB fit 180.08 ms first call, 89.12 ms warmed median;
  120/80/20 BPM warmed medians are 89.01/90.15/102.15 ms. These miss AC-2's single-digit-ms
  budget. Optimize the ART hot path and add reproducible on-device timing evidence.
- [x] [Review][Patch] **P6 — Model arbitrary source-file phase correctly in quantised fixtures.**
  [sharedCore/src/commonTest/kotlin/com/ocbpautomixer/core/analysis/BeatGridDerivationTest.kt:39-45;
  platformAudio/src/diagnosticTest/kotlin/com/ocbpautomixer/audio/diagnostics/BeatGridIntervalFitParityCases.kt:28-30]
  LOW — quantise `start + i*T`, not `start + quantise(i*T)`; add a non-cell-aligned start such
  as 50,000 (observed first onset 49,920). The production fit handles this diagnostic correctly.
- [x] [Review][Patch] **P7 — Make the investigated-track probe reject degenerate/wrong fits.**
  [platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/RealLibraryBeatGridProbeTest.kt:117-123]
  MEDIUM — `interval != 16320` alone accepts interval 0/confidence 0. Assert meaningful positive
  reference-matching intervals and the expected measured/confident results where established.
- [x] [Review][Patch] **P8 — Gate the repository and investigated fixture cohorts independently.**
  [platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/RealLibraryBeatGridProbeTest.kt:68-69,112-124]
  LOW — one missing numbered fixture currently skips all four investigated tracks even when their
  files exist. Separate cohort gating/tests so the AC-8 optional-file condition is honoured.
- [x] [Review][Defer] **W1 — Tempo locking still uses BPM metadata rather than adopted measured periods.**
  [sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt:2555-2559]
  HIGH — deferred, pre-existing. Equal BPM labels with measured periods 16,540 and 16,444 receive
  ratio 1.0 and diverge approximately 1.49 beats over 64 bars. No scheduler/audio/tempo behaviour
  change is authorized by this derivation-only story; record a separate consumer follow-up.

## Dev Notes

### Why this story exists

The 2026-10-30 live Windows run (1 h 39 m, 52 auto-mix transitions) produced **zero**
structure-aware transitions: every one of the 100 stored MixPlans with a structure record is
`mode: "mvp"`, `usedPhraseMap: false`, `usedOutro: false`. Investigating why led to the analysis
lane, not the scheduler.

### Root cause (measured 2026-10-30, real library)

`StructureDetector` emits onsets at `index * frameSize` — 10 ms cells at the 48 kHz anchor
(`StructureDetector.kt:147`). `BeatGridDerivation.measureInterval` takes the **median of those
quantised gaps** (`BeatGridDerivation.kt:111-124`), so nearly every track derives 16 320 frames
(176.47 BPM), which is a 10 ms-cell multiple and generally *not* the true period.

- Library DB (`~/.ocbp_auto_mixer/ocbp_auto_mixer.db`): 264 analysed tracks, **3 MEASURED**, 261
  LOW_CONFIDENCE (**191 at exactly 0.5**). 174 rows derive 16 320, 55 derive 16 800, 28 derive 0.
  The committed BPM-derived grid column is precise (163 distinct intervals), the structure doc's
  grid is quantised.
- Real periods are ~16 440–16 560, so a 16 320 grid drifts a full beat every ~83 beats → uniform
  residuals → confidence lands at exactly 0.5 → LOW_CONFIDENCE → the engine degrades to MVP and
  never sees a phrase map (261 empty phrase maps, 0.0-confidence outros).
- Fine interval scan (20 %-of-beat support) on the four probed tracks: MONSTA **16 540 (0.892,
  tag 174.6)**, PAY ATTENTION **16 444 (0.948, tag 175.7)**, BOMBOCLAT DUB **16 536 (0.804, tag
  173.9)**, Obsolete VIP **16 352 (0.628, tag 176.2)**. Phase scanning alone moved 0.48 → 0.54, so
  phase is not the cause — the **interval** is.
- Consequence today: for the 3 MEASURED rows the app schedules on a ~1.3 % wrong interval, worse
  than the BPM fallback it replaced (BOMBOCLAT DUB: 16 320 vs ~16 540 ≈ one beat of drift per
  26 s).

### Safety analysis (verified 2026-10-30 against code)

- `BeatGridDerivation.derive` is the single derivation entry point used by `detectAndPersist`
  (L443), `refreshOutroIfNeeded` (L509), `refreshStructureIfNeeded` (L542) and
  `promoteIfEligible` (L596) — one change covers every lane.
- Adoption of a measured grid happens in exactly two places (`detectAndPersist` L459-463,
  `promoteIfEligible` L601-611); both already gate on `source == MEASURED && intervalFrames > 0`.
- `BeatGridDoc.decode` is consumed by `isMeasuredGrid` (L164), `Instant.gridRefreshNeeded` (L92),
  `refreshStructureIfNeeded` marker repair (L525) and `isPromotionEligible` (L574) — returning
  `null` for a legacy doc makes the row behave exactly like a missing doc (marker repair +
  promotion), which is the existing, tested path.
- `refreshStructureIfNeeded` does **not** move the committed grid (Story 7.2/7.3 rule); a stale
  doc costs one cheap marker-repair write on load, not a capture, because the phrase/outro docs
  still decode and remain compatible with the committed grid.
- Phrase/outro docs are grid-coupled: `PhraseMapDoc.isCompatibleWith(grid)` compares
  `gridStartFrame`/`gridIntervalFrames` with the committed grid, so a promoted grid automatically
  invalidates a map built on the old grid; the promotion write replaces both in the same
  transaction.
- `AnalysisDispatcher`/warm-up are untouched: this story changes derivation only, so the capture
  cost and pacing model are unchanged.

### Current code to reuse (do not reinvent)

| Need | Existing code |
|---|---|
| Single derivation entry point | `BeatGridDerivation.derive` (`sharedCore/.../analysis/BeatGridDerivation.kt:77`) |
| Coarse estimate + plausible band | `measureInterval` L111-124, `MIN/MAX_PLAUSIBLE_BPM` L59-60 |
| Octave/subdivision gate | `agreesWithExpectedBpm` L104-109, `BPM_AGREEMENT_TOLERANCE_RATIO` L69 |
| Steady-region + anchor + confidence | `firstSteadyBeat` L130-144, `firstDownbeatOnGrid` L152-168, `onGridFraction` L175-187 |
| Doc codec + invariants | `BeatGridDoc.encode/decode/hasValidInvariants` (`BeatGridDoc.kt:73-99`) |
| Fingerprint pattern to mirror | `PhraseMapDoc` (`FINGERPRINT` L30, presence check L40, `encodeDefaults = true` L31) |
| Adoption call sites | `TrackAnalysisResolver.kt:443-464`, `:596-632` |
| Promotion write | `AnalysisRepository.promoteMeasuredStructureIfUnchanged` |
| Real-file decode + capture | `DesktopDecodePort`, `KotlinDetectionPort`, `AutoMixTimingDiagnosticTest` (opt-in env-gated pattern) |

### Must be preserved

- `derive`'s contract: pure `commonMain`, deterministic, never throws, degenerate input → marked
  low-confidence (never an exception), no I/O, no mutable state (AD-18/AD-27).
- Anchor semantics of Story 6.2 AC-2 (first beat of the steady grid; Downbeat candidate preferred;
  never file position zero) and the "beats before the anchor are not extrapolated backwards" rule.
- `MIN_CONFIDENCE = 0.6`, `INTERVAL_TOLERANCE_RATIO = 0.25`, `STEADY_RUN = 2`,
  `BPM_AGREEMENT_TOLERANCE_RATIO = 0.05` — no threshold tuning to force adoption.
- Story 7.2 degradation behaviour, Story 7.3 promotion/activation guard and warm-up ordering,
  Story 7.1 scheduler and precedence order, picker scoring, no-repeat pool, AD-8 commit gate.
- No tag read/write, no `CURRENT_VERSION` bump, no schema/migration, no detector change, nothing
  structure-related in the audio-facing snapshot (AD-14).

### Architecture constraints

- AD-26: derived outputs are additive, presence-gated sidecar fields; a derivation change is
  carried by the derivation fingerprint, **not** by `CURRENT_VERSION` (reserved for raw-signal
  semantics).
- AD-27: derivation is pure core logic over raw port signals; low confidence is a marked
  fallback, never analysis-pending; the detector pin and licence axis are unchanged.
- AD-28: positions stay in source-file frames at the 48 kHz anchor; conversion happens once at
  schedule time (this story only changes stored source-frame values).
- ENH NFR-A/C/D/E: never block the UI/load/mix; bounded per-track cost; additive data only; tags
  unchanged.

### Known risks

- **Half/double pulse lock**: if the coarse median lands on a subdivision, the ±5 % search window
  cannot recover the true beat (the octave gate rejects the implied tempo instead). Out of scope —
  record what remains after the fix rather than widening the search.
- **Weak-but-correct grids**: a genuinely noisy track may still sit below 0.6 with the correct
  interval; it keeps the precise BPM grid (no regression) and stays a completed low-confidence
  outcome.
- **Promotion latency**: the two rows that shipped a bad `MEASURED` grid keep it until warm-up
  reaches them (nearest-to-play-first). That is today's behaviour, not a regression — say so in
  the verification artifact rather than claiming an instant library-wide fix.
- **Fingerprint breadth**: invalidating every legacy grid doc queues the whole library for
  re-derivation. That is intended (Story 7.3 built exactly this queue) but it is hours of
  low-priority work; do not "fix" it by leaving `MEASURED` rows un-invalidated.

### Commands

```powershell
$env:JAVA_HOME = "$env:USERPROFILE\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"
.\gradlew.bat :sharedCore:jvmTest --tests '*BeatGridDerivationTest' --tests '*StructureDegradationResolverTest' --tests '*TrackAnalysisResolverTest' --console=plain
.\gradlew.bat :platformAudio:desktopTest --tests '*StructurePromotionParityTest' --tests '*StructureDegradationParityTest' --console=plain
$env:OCBP_GRID_PROBE = "1"; .\gradlew.bat :platformAudio:desktopTest --tests '*RealLibraryBeatGridProbeTest' --console=plain
.\gradlew.bat :sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest :sharedCore:compileDebugKotlinAndroid :platformAudio:compileDebugKotlinAndroid :composeApp:compileDebugKotlinAndroid --console=plain
.\gradlew.bat :platformAudio:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=com.ocbpautomixer.audio.StructurePromotionParityInstrumentedTest,com.ocbpautomixer.audio.StructureDegradationParityInstrumentedTest' --console=plain
```

Fold7 serial last verified `RFCY71NTX8Y` (SM-F966B, Android 17). Known pre-existing flakes — record
honestly, do not fix here: `MixerControllerTest` CUE press-and-hold (L1390) and the Story 7.1
prompt-bass-swap race (L2522, `NoSuchElementException: Key DECK_1`).

### Project Structure Notes

- Derivation + doc: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/`
  (`BeatGridDerivation.kt`, `BeatGridDoc.kt`). Tests:
  `sharedCore/src/commonTest/.../analysis/BeatGridDerivationTest.kt`, plus resolver tests in
  `sharedCore/src/jvmTest/.../analysis/`.
- Real-file probe: `platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/` (opt-in,
  `DesktopDecodePort` + `KotlinDetectionPort`).
- No composeApp, no `platformAudio` commonMain, no schema, no new dependency. Pins unchanged:
  Kotlin 2.4.10, SQLDelight 2.3.2, serialization 1.11.0, coroutines 1.9.0.

### Previous story intelligence (6.2 → 6.4, 7.2, 7.3)

- Story 6.2's own code review added the BPM agreement gate precisely because "raw onset spacing
  can lock onto a subdivision" — this story completes that thought: the spacing must be *fitted*,
  not medianed.
- Story 7.2: cached MVP rows must stay usable; an optional refresh must never move the live grid.
- Story 7.3: completed outcomes are `MEASURED` or `LOW_CONFIDENCE` **with** the capture
  fingerprint; anything else is re-queued. Bump the *doc* fingerprint, not the capture
  fingerprint, or the whole queue semantics shift.
- Use bounded-accuracy assertions (never float-exact) and a red test that fails on the current
  implementation before changing it.
- Avoid PowerShell `Get-Content`/`Set-Content` rewrites of UTF-8 artifacts (corrupts dashes/arrows).

### References

- `_bmad-output/planning-artifacts/epics.md` — Epic 6 (ENH FR-1/2/4, AD-26/27), Story 6.2, 7.3.
- `_bmad-output/planning-artifacts/architecture/architecture-OCBP Auto Mixer-2026-08-13/ARCHITECTURE-SPINE.md`
  — AD-26, AD-27 (incl. 2026-10-28 amendment), AD-28, AD-14/18/20.
- `_bmad-output/implementation-artifacts/6-2-beat-grid-derivation-beatgridding.md` — the original
  contract this story corrects.
- `_bmad-output/implementation-artifacts/7-3-measured-grid-promotion-library-warm-up.md` — the
  queue that re-derives the library.
- `C:\Users\steve\AppData\Local\Temp\opencode\grid-probe-2026-10-30.txt` — the measured probe
  (residual histograms, phase scans, fine interval scans) behind every figure above.
- `C:\Users\steve\AppData\Local\Temp\opencode\windows-client.log` — the 2026-10-30 live run.

## Dev Agent Record

### Agent Model Used

GPT-6.1 Sol (`github-copilot/gpt-6.1-sol`), resumed from the implementation checkpoint.

### Debug Log References

- `_bmad-output/test-artifacts/story-6-5-verification-2026-10-30.md` — paired real-fixture counts,
  fitted intervals, confidence, measured fit cost, negative controls and JVM/ART evidence.
- `C:\Users\steve\AppData\Local\Temp\opencode\grid-probe-2026-10-30.txt` — original raw-signal
  residual/phase/fine-period investigation.
- `C:\Users\steve\AppData\Local\Temp\opencode\story-6-5-median-negative-control.log` — six
  regression failures with the fit temporarily bypassed; fit restored immediately afterwards.
- `C:\Users\steve\AppData\Local\Temp\opencode\story-6-5-focused-and-probe.log` — focused
  derivation/resolver/parity suites and opt-in real-file probe, green.
- `C:\Users\steve\AppData\Local\Temp\opencode\story-6-5-final-gate.log` — final full desktop,
  Android compilation and Fold7 policy run (results recorded in the verification artifact).
- `C:\Users\steve\AppData\Local\Temp\opencode\story-6-5-definition-of-done.log` — PASS:
  26 completed checkboxes, 14 story-owned files, matching review statuses, correct baseline and
  complete passing desktop/ART XML reports. Scoped `git diff --check` also passed.
- `C:\Users\steve\AppData\Local\Temp\opencode\story-6-5-review-2026-10-30\final-patched-gate.log`
  and `final-committed-art-cost.txt` — post-review full gate and committed Fold7 cost assertions.

### Implementation Plan

1. Retain the positive plausible-gap median as the coarse estimate. Search ±5 % in one-frame
   steps with a 100-bin circular phase histogram; refine the best supported lattice by at most
   six outlier-rejected least-squares passes. Keep sub-frame arithmetic until the doc boundary.
2. Keep the 5 % hard BPM agreement gate, then apply the specified 2 % adoption rule. Both existing
   resolver adoption sites already branch on `MEASURED`, so no resolver production change is needed.
3. Persist and presence-check the grid derivation fingerprint. Legacy or superseded docs become
   stale without changing the raw-signal version, capture fingerprint, schema or tags.
4. Prove synthetic precision, deterministic fallback, stale marker repair, guarded promotion and
   convergence. Add shared test cases called by the existing desktop/Fold7 promotion wrappers.
5. Promote preserved real-fixture rows only in an in-memory sidecar; separately re-run the four
   investigation files. Measure the fit independently of decode/capture and retain the existing
   background queue, audio path and scheduler unchanged.

### Completion Notes List

- Comb search + least squares recover 16 540/16 444-frame quantised synthetic periods within
  ±4 frames, including sparse half-beat ghost onsets. Existing confidence and octave thresholds
  are unchanged. The 131-vs-128 BPM assertion intentionally becomes rejected under the new 2 %
  adoption guard; 129-vs-128 is the accepted near-reference case, not a loosened threshold.
- A final red-first pickup regression exposed an anchor bug: two locally regular intro gaps
  could steal the phase of the whole-track fit. The observed steady anchor and preferred Downbeat
  now also have to agree with the fitted phase. The stored anchor remains an observed onset;
  the original 50 000-frame Off-Grid Intro and earliest-Downbeat tests remain green.
- The initially measured six-minute fit cost was 65.9524 ms median. Fractional turns replace
  floating-point remainder and primitive offsets are precomputed; the same search/refinement
  then measures 3.6509 ms median, 4.199 ms p95 (1,044 quantised beats, 31 measured runs after
  25 warm-ups). The approximate 1,700-candidate count refers to the specified DnB-period search;
  the ±5 % rule naturally produces a wider candidate count at slower tempos.
- All three preserved fixture rows promote from `LOW_CONFIDENCE` to `MEASURED` with real capture:
  16 446 frames, confidence 0.988/0.958/0.877, compatible non-empty phrase maps. The live 264-row
  library was inspected read-only, not rewritten; its eventual post-warm-up counts are not claimed.
- MONSTA/PAY ATTENTION/BOMBOCLAT DUB re-derive at 16 540/16 445/16 539 with confidence
  0.93/0.97/0.78. Obsolete VIP fits 16 349 but remains a completed `LOW_CONFIDENCE` outcome at
  0.40. A weak promotion keeps the existing committed grid, including a bad legacy measured grid;
  this retention limit and half/double pulse locks are explicitly recorded in `deferred-work.md`.
- AC-5's explanatory parenthetical is arithmetically wrong: 1.07 % is **inside** 2 %. The code
  implements the stated `0.02` guard; the fit itself removes the 16 320 artefact. The immutable
  acceptance text was not edited to hide the discrepancy.
- The first red attempt in the earlier implementation stopped at compilation on the not-yet-added
  fingerprint API. A later behavioural negative control bypassed the fit and failed 6 of 15
  derivation cases; restoring it passes all 15. The pickup and timing regressions were separately
  observed failing before their fixes. No failed/pending gate is treated as a completed task.
- The earlier nine-story batch-review edits are carry-over work, preserved without applying their
  proposed code fixes. No commit or push is part of this story implementation.
- Final combined gate `BUILD SUCCESSFUL in 4m 3s`: sharedCore 711/711, platformAudio 147 passed
  + 2 opt-in skipped (149 total), composeApp 97/97; all three Android Kotlin compiles green.
  Fold7 `RFCY71NTX8Y` (SM-F966B, Android 17), `2026-10-30T19:40:16`: 17 passed + 1 opt-in
  skipped (18 total), including the new quantised-fit and stale-promotion cases. D8 emitted
  non-blocking Kotlin-metadata rewrite warnings; packaging and ART tests nevertheless passed.
- Definition-of-done cross-check: all 26 task/subtask boxes complete; story-owned File List and
  implementation notes populated, protected production lanes unchanged, and regression evidence
  recorded. Status moves to `review` in both story and sprint tracking; formal review remains next.
- **Post-review close:** owner decisions D1/D2 and all eight patch findings applied and verified.
  Retained measured-coordinate provenance is separate from derivation trust; stale dependent
  timing is weakened, short quantised evidence completes LOW_CONFIDENCE, and persisted confidence
  describes the rounded grid. Plausibility and probe/gating regressions are covered on JVM/ART.
- Post-review full gate: **720 sharedCore + 149 platformAudio + 97 Compose = 966 desktop passes**,
  zero failures; 3 opt-in desktop skips (152 platform tests total). All Android module compiles
  passed. Fold7 `RFCY71NTX8Y`, `2026-10-30T20:40:07`: **19 passed + 1 unrelated promotion-cost
  skip**, zero failures (20 total), with committed grid-fit cost enabled. `BUILD SUCCESSFUL in 4m 35s`.
- Committed Fold7 warmed medians are **5.660313 / 4.2725 / 4.553594 / 8.24099 ms** across
  DnB/120/80/20-BPM periods; all four meet the unchanged <10-ms warmed target. First-use cost is
  reported separately, not passed off as a single-digit cold-start guarantee.
- Focused/real-file gate: 115 passes. Independent-cohort control: 2 passes + 1 numbered-cohort
  skip, with all present investigation files still exercised. No live library or MP3 tags were
  rewritten. W1 remains a pre-existing, out-of-scope deferral; no in-scope review items remain.
- Final definition-of-done validator: **PASS**, all 37 task/review checkboxes checked, all 10
  approved patches verified, 19 story-owned paths complete, matching `done` statuses and correct
  full-suite XML counts. Production changes are limited to derivation/doc/migration resolver;
  protected lanes and scoped whitespace checks passed. Git line-ending warnings are non-blocking.
- After closure, the owner requested the Windows client for manual testing. Launched the current
  source via `run-windows-client.bat` with the provisioned JDK 17; native window `OCBP Auto Mixer`
  confirmed open (Java PID 23032, 2026-10-30 20:47:58). Client left running; manual listening is
  not claimed as automated verification. No library rescan is required: structure-cache refresh
  is automatic on the enabled background warm-up lane, excluding active/armed tracks.

### File List

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/BeatGridDerivation.kt`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/BeatGridDoc.kt`
- `sharedCore/src/commonTest/kotlin/com/ocbpautomixer/core/analysis/BeatGridDerivationTest.kt`
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolverTest.kt`
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/StructureDegradationResolverTest.kt`
- `platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/RealLibraryBeatGridProbeTest.kt` (new)
- `platformAudio/src/diagnosticTest/kotlin/com/ocbpautomixer/audio/diagnostics/BeatGridIntervalFitParityCases.kt` (new)
- `platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/StructurePromotionParityTest.kt`
- `platformAudio/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/audio/StructurePromotionParityInstrumentedTest.kt`
- `_bmad-output/test-artifacts/story-6-5-verification-2026-10-30.md` (new)
- `_bmad-output/implementation-artifacts/deferred-work.md` (6.5 section only; preceding edits are carry-over)
- `_bmad-output/implementation-artifacts/sprint-status.yaml` (6.5 tracking and update date)
- `_bmad-output/implementation-artifacts/6-5-beat-grid-interval-fit-precision.md` (new story and implementation record)
- `_bmad-output/routines/logs/story-6-5-2026-10-30.md` (new run log)
- `_bmad-output/test-artifacts/story-6-5-review-2026-10-30.md` (new review/diagnostic evidence)
- `_bmad-output/routines/logs/story-6-5-code-review-2026-10-30.md` (new review run log)
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt` (review migration/provenance fixes; BPM/key/tag policy unchanged)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/LibraryWarmUpControllerTest.kt` (sufficient-evidence synthetic capture)
- `platformAudio/src/diagnosticTest/kotlin/com/ocbpautomixer/audio/diagnostics/StructurePromotionPolicyCases.kt` (longer quantised policy fixture and scaled harness allowance)

## Change Log

- 2026-10-30: Created from the 2026-10-30 root-cause investigation of the never-engaged structure
  lane; status → ready-for-dev.
- 2026-10-30: Implemented robust comb/least-squares interval fitting, fitted-phase anchor checks,
  the 2 % adoption guard and persisted derivation invalidation. Added synthetic/resolver/JVM-ART
  parity regressions and opt-in real-fixture/cost evidence; full desktop, Android compile and
  Fold7 policy gates passed. Status → review.
- 2026-10-30: Three independent code-review layers completed. Deduplicated to 2 decisions,
  8 patch items and 1 pre-existing deferral; 2 findings dismissed. External JVM/ART diagnostics
  reproduced migration/numerical defects and the on-device fit-budget miss. Findings recorded;
  no application source patches applied, pending human decisions and action selection.
- 2026-10-30: Owner resolved D1 to retain the full ±5 % one-frame search with tempo-dependent
  candidate counts, and D2 to use a completed LOW_CONFIDENCE fallback for insufficient quantised
  precision evidence. Both are now patch items (10 total); awaiting patch-handling selection.
- 2026-10-30: Owner authorized all 10 patches. Contract clarified for D1/D2; regression tests and
  migration, stored-confidence, plausibility, precision and ART hot-path fixes implemented.
  Independent cohort/reference assertions added to the opt-in probe. Final verification pending;
  no review checkbox is marked resolved until its gate passes.
- 2026-10-30: Closed code review after all 10 approved patches passed focused, real-file,
  absent-cohort, full desktop, Android compile and Fold7 parity/cost gates. One pre-existing
  tempo-lock follow-up remains deferred; 2 findings dismissed. Status → done. No commit/push.
- 2026-10-30: Started the updated Windows client at the owner's request, confirmed its window,
  and left it running for manual testing. Explained automatic structure-cache refresh; no rescan.

## Review Findings

Code review 2026-10-30 (`review_mode: full`, baseline `515d482`): **approved after patches**.
All three layers completed; 18 raw findings → 13 unique → 2 decisions / 8 patches / 1 defer /
2 dismissed. All 10 authorized patch items are checked under Tasks / Subtasks → Review Findings.

Evidence and proposed resolutions:
`_bmad-output/test-artifacts/story-6-5-review-2026-10-30.md`.
Nine external JVM forensic cases passed their observed-state assertions (they demonstrate the
pre-patch defects; they are not passing feature regressions). One external Fold7 instrumented case
measured four tempo bands. The prior 955-pass desktop / 17-pass ART feature gate remains historical
evidence, not proof that the newly identified branches were correct. The owner then authorized
all patches, and the post-patch gates above verified their desired behaviour. No commits were made.

**Owner decisions recorded:** D1 = retain the full ±5 % one-frame search; clarify the approximately
1,700 count as DnB-specific, without waiving P5's ART cost requirement. D2 = insufficient quantised
precision evidence produces a completed LOW_CONFIDENCE fallback, never an additional wait.
Decisions resolved: 2. Patches applied and verified: 10. Open in-scope patch items: 0. Deferred: 1
pre-existing consumer issue. Dismissed: 2. Story and sprint tracking close to `done`.
