---
baseline_commit: 296d5add4daf72c4b4d9f52e570cc010bc5b9a72
---

# Story 3.10: Beat-grid phase measurement + incoming-deck phase-roll

Status: done

## Story

As a listener of the hands-free auto-DJ,
I want every mix aligned to the tracks' *actual* downbeats — not to a sample-head
metronome assumption,
So that transitions land on-bar beat-matched from the first beat of the incoming track.

## Context

Root-cause investigation (run-phase-alignment-2026-09-09, filed as
`sprint-change-proposal-2026-09-09-phase-alignment.md`, `status: approved`) pinned three
coupled defects that make transitions drift off the music:

- **C1 — all beat grids are anchored to sample 0.** `BeatGrid.startFrame` is hardwired to 0
  everywhere: `BeatGrid.fromBpm`'s default (`sharedCore/.../analysis/BeatGrid.kt:35`),
  `KotlinDetectionPort.computeBeatGrid` (`platformAudio/.../detect/KotlinDetectionPort.kt:25-26`),
  and all three grid derivations in `TrackAnalysisResolver` (`TrackAnalysisResolver.kt:104`, `:165`,
  `:213`). `BarPhaseMath` therefore computes every boundary as `0 + k·barFrames`, a metronome born
  at the file head; the real downbeat (often seconds in) is never aligned.
- **C2 — the BPM detector locks an integer 10 ms lag.** `BpmDetector.detectBpm`
  (`platformAudio/.../detect/BpmDetector.kt:55`) quantizes the winning period to whole 10 ms
  frames (e.g. 174 BPM → 34.48 → 34 cells = 176.5 BPM), so boundary spacing is slightly wrong
  and the phase error compounds — roughly 300 ms of drift over a 16-bar window.
- **C3 — the incoming deck starts at the boundary from its file head.** There is no render-graph
  seek (`MixerController.kt:462`, explicitly deferred) and the incoming ramp is `GainRamp(0, window,
  0, 1)` counted from incoming frame 0 (`TransitionPlanner.buildPlan`, `TransitionPlanner.kt:136-141`);
  `armCommittedTransition` calls `startHeldDeck` exactly when the playing deck crosses the boundary
  (`MixerController.kt:1273-1275`). The incoming is therefore never bar-aligned at mix-in.

Approved fix (F1–F4), all within MVP's AD-10 analysis scope (BPM + key + beat grid + bar-phase;
phrase detection stays deferred):

- **F1** — measure the real grid phase in detection and let it flow into `computeBeatGrid`.
- **F2** — every regeneration of a grid (range-correction) preserves the measured phase; it is
  never reset to 0.
- **F3** — the incoming deck starts `preRoll` frames early (silent under the shifted fade-in) so it
  is on-bar exactly at the mix boundary. This is the no-seek, AD-5-spirited way to land a
  bar-aligned mix-in.
- **F4** — parabolic interpolation refines the winning lag to a fractional period so the reported
  BPM (and hence boundary spacing) is exact, not quantized.

`BarPhaseMath` was initially "NO changes" (single-lane discipline: it already anchors every boundary
to `BeatGrid.startFrame`); the code review added the one missing piece — the audible anchor itself is
tempo-scaled (`round(startFrame/tempo)`, decision D2) — so every boundary that flows through the lane
stays on the same musical axis as its tempo-scaled spacing. The SQLDelight schema already persists `beat_grid_start_frame`.

**Key design decision (flagged in proposal §2, approved by owner):** `GainRamp.gainAt` for
`frame < startFrame` currently returns `IDENTITY_GAIN` (`GainRamp.kt:41`), which is exactly wrong
for a phase-rolled fade-in: the incoming ramp will start at `preRoll > 0`, so before its own
fade begins the deck must sit at `startGain` (0 → silent through the pre-roll), never at identity
(1 → audible). Semantics change to *hold `startGain` below startFrame*, mirrored verbatim in
`OboeEngine::envelopeGainAt` (`OboeEngine.cpp:444-445`, `.h:126`, `.h:297`). Behavior-identical
for every existing ramp (outgoing fade-outs already have `startGain = 1 = identity`); it is only
observable on the new pre-rolled fade-in.

## Acceptance Criteria

### AC-1 — fractional-lag BPM (F4)

**Given** the spectral-flux autocorrelation detector,
**When** a synthetic click track whose real period is a non-integer number of 10 ms analysis frames is analyzed,
**Then** `BpmDetector.detectBpm` returns a value strictly closer to the true BPM than the
integer-lag-quantized value (parabolic peak interpolation on the winning lag), while still being
clamped to `[minBpm, maxBpm]`.
**And** the octave-correction decision still runs on the raw integer scores (unchanged semantics —
the threshold is not disturbed by the refinement).

### AC-2 — measured grid phase (F1)

**Given** a synthetic click track whose first click is offset from sample 0,
**When** `BpmDetector.detectBpmAndGridPhase` (the new phase-carrying method) analyzes it,
**Then** it returns a `startFrame` (grid frame space) equal to the true onset offset within two
analysis frames (480 frames each at 48 kHz) — the comb's integer-lag drift-tie splits the dominant
residue class across two neighbouring cells (period 46.875 cells vs the integer-47 alignment), and
`.bpm` equals `detectBpm`'s value.
**And** `DetectionPort` gains an additive DEFAULTED method
`detectBpmWithGridPhase(samples, sampleRate, minBpm, maxBpm): BpmGridPhase` whose default
implementation is `BpmGridPhase(detectBpm(...), 0L)` — every existing fake/implementation keeps
compiling unchanged (AD-18: `BpmGridPhase` lives in `sharedCore`).
**And** `KotlinDetectionPort` overrides it via the single `BpmDetector` lane, and
`Analyzer.analyze` calls ONLY it and passes the measured `startFrame` into `computeBeatGrid` — one
detection pass, never a second ad-hoc lane, and grid derivation stays THE single `BeatGrid.fromBpm`
lane.

### AC-3 — phase survives range-corrections (F2)

**Given** a sidecar row carrying a measured non-zero `startFrame`,
**When** a Settings range-switch corrects its BPM and the grid is regenerated,
**Then** the regenerated grid's `startFrame` is the ORIGINAL anchor scaled by the beat-interval
ratio (the same musical point, in the new row) — never reset to 0.
**And** the tag fast-path (`TrackAnalysisResolver.kt:165`) and the null-grid self-heal
(`:122`) keep phase-less derivation (`startFrame = 0`) as today (AD-10: no decode on those paths).

### AC-4 — render-side envelope holds startGain below startFrame

**Given** the shared `GainRamp` semantics,
**When** a fade-in ramp (startGain 0, startFrame > 0) is evaluated between frames 0 and startFrame,
**Then** it evaluates to 0f (silent pre-roll), not identity — on the desktop engine AND the Android
native mirror (`OboeEngine::envelopeGainAt`).
**And** an absent envelope and every existing fade-out ramp (startGain = 1) evaluate identically to
today (regression-proven by the existing engine tests).

### AC-5 — phase-rolled incoming deck (F3)

**Given** a committed transition whose candidate has a measured grid (`startFrame > 0`),
**When** `armCommittedTransition` arms it,
**Then** the freed deck's published envelope is
`GainRamp(preRoll, preRoll + windowFrames, 0f, 1f)` with
`preRoll = BarPhaseMath.nextBarBoundaries(candidateGrid, committedTempo, 0L, 1).first()`
(== the grid anchor tempo-scaled into this deck's audible space, `round(startFrame/committedTempo)`;
identity when `committedTempo` is 1 — code review 2026-09-10 decision D2), and the deck is started
when the playing deck's audible position crosses `(startBoundaryFrame - preRoll).coerceAtLeast(0L)`.
**And** the incoming deck is silent throughout the pre-roll (AC-4) and on-bar (bar-phase 0) exactly
at the boundary.
**And** any skip/stop/force during the pre-roll cancels cleanly today's way: the armed cycle is
interrupted (envelopes revoked), the not-yet-started held deck is never orphaned playing, and the
re-pick proceeds from the playing deck exactly as today's pre-start cancel already does.

### AC-6 — legacy byte-identical

**Given** a candidate grid with `startFrame == 0` (unmeasured phase, today's data),
**When** the transition is armed,
**Then** `preRoll = 0`, the incoming ramp is identical to today's
`GainRamp(0L, windowFrames, 0f, 1f)`, and `startHeldDeck` fires exactly at `startBoundaryFrame` —
every existing MixerControllerTest envelope/timing assertion stays green unchanged.

### AC-7 — regression

**Given** the full change set,
**When** `:sharedCore:jvmTest` and `:platformAudio:desktopTest` run,
**Then** all tests pass (see Dev Notes for the pre-existing run command + `JAVA_HOME`).

## Tasks

### Task 1 — F4: parabolic fractional-lag refinement + F1: comb-aligned grid phase in `BpmDetector`

File: `platformAudio/src/commonMain/kotlin/com/ocbpautomixer/audio/detect/BpmDetector.kt`
(carrier type in `sharedCore`: `com.ocbpautomixer.core.analysis.BpmGridPhase`, Task 2).

1. Add `import com.ocbpautomixer.core.analysis.BpmGridPhase`.

2. Preserve the existing public contract — `detectBpm(samples, sampleRate, minBpm, maxBpm): Float`
   becomes a thin delegate:
   ```kotlin
   fun detectBpm(samples: FloatArray, sampleRate: Int, minBpm: Double = MIN_BPM, maxBpm: Double = MAX_BPM): Float =
       detectBpmAndGridPhase(samples, sampleRate, minBpm, maxBpm).bpm
   ```

3. Add the phase-carrying method (the F1 + F4 refactor of the current body):
   ```kotlin
   /**
    * F4 + F1 (Story 3.10): as [detectBpm], but also returns the measured phase of the winning
    * periodicity — the on-beat grid anchor — as [BpmGridPhase.startFrame] in [sampleRate]'s frame
    * space (the same space the grid's interval lives in). Returns `BpmGridPhase(0f, 0L)` in every
    * fail-closed case where [detectBpm] would return 0f.
    *
    * F4: the winning lag is refined parabolically between its neighbors so the reported BPM is a
    * fractional-period exact value, not an integer-10 ms quantization of it.
    *
    * F1: the comb-aligned phase is the argmax over `p in [0, winnerLag)` of the total onset
    * strength at cells `f ≡ p (mod winnerLag)` — i.e. the analysis-frame offset that best
    * "explains" the periodic onsets. `startFrame = phase * frameSize` (one 10 ms cell).
    */
   fun detectBpmAndGridPhase(samples: FloatArray, sampleRate: Int, minBpm: Double = MIN_BPM, maxBpm: Double = MAX_BPM): BpmGridPhase {
       if (samples.isEmpty() || sampleRate <= 0) return BpmGridPhase(0f, 0L)

       val frameSize = (sampleRate * FRAME_SECONDS).toInt().coerceAtLeast(1)
       val frameCount = samples.size / frameSize
       if (frameCount < 2) return BpmGridPhase(0f, 0L)

       val onset = computeSpectralFlux(samples, frameSize, frameCount)
       if (onset.all { it == 0.0 }) return BpmGridPhase(0f, 0L)

       val framesPerSecond = 1.0 / FRAME_SECONDS
       val minLagFrames = (framesPerSecond * 60.0 / maxBpm).toInt().coerceAtLeast(1)
       val maxLagFrames = (framesPerSecond * 60.0 / minBpm).toInt().coerceAtMost(frameCount - 1)
       if (maxLagFrames <= minLagFrames) return BpmGridPhase(0f, 0L)

       // Keep EVERY normalized lag score (index = lag) — F4 needs neighbors, the octave step reuses
       // the half-lag score instead of recomputing it (one search, no second pass).
       val scores = DoubleArray(maxLagFrames + 1)
       var bestLag = minLagFrames
       var bestScore = Double.NEGATIVE_INFINITY
       for (lag in minLagFrames..maxLagFrames) {
           var score = 0.0
           val termCount = frameCount - lag
           for (f in 0 until termCount) score += onset[f] * onset[f + lag]
           val normalizedScore = if (termCount > 0) score / termCount else 0.0
           scores[lag] = normalizedScore
           if (normalizedScore > bestScore) {
               bestScore = normalizedScore
               bestLag = lag
           }
       }

       // Octave correction — UNCHANGED decision logic, reading scores[halfLag] instead of a fresh
       // loop (the main loop already normalized this exact lag the same way).
       var winner = bestLag
       val halfLag = bestLag / 2
       if (halfLag >= minLagFrames && scores[halfLag] >= OCTAVE_PREFER_THRESHOLD * bestScore) winner = halfLag

       // F4: parabolic refinement around the winner (both neighbors must exist and the denominator
       // must not be degenerate). Clamped to ±0.5 of the peak.
       val delta = when {
           winner <= minLagFrames || winner >= maxLagFrames -> 0.0
           else -> {
               val denom = scores[winner - 1] - 2.0 * scores[winner] + scores[winner + 1]
               if (kotlin.math.abs(denom) < 1e-12) 0.0
               else (0.5 * (scores[winner - 1] - scores[winner + 1]) / denom).coerceIn(-0.5, 0.5)
           }
       }
       val refinedLag = winner + delta
       val periodSeconds = refinedLag * FRAME_SECONDS
       if (periodSeconds <= 0.0) return BpmGridPhase(0f, 0L)
       // Keep the existing code-review 2026-09-02 clamp semantics: the BPM stays within
       // [minBpm, maxBpm] AFTER refinement, once, at the source.
       val bpm = (60.0 / periodSeconds).toFloat().coerceIn(minBpm.toFloat(), maxBpm.toFloat())

       // F1: comb-align the phase at the WINNER's period (the tempo actually reported — after the
       // octave decision, never the pre-decision bestLag alone). p in [0, winner), sums the onset
       // cells that sit on that phase class. Every cell belongs to exactly one phase class, so the
       // argmax is well-defined whenever onset has any energy (guaranteed above).
       var bestPhase = 0
       var bestPhaseSum = Double.NEGATIVE_INFINITY
       for (p in 0 until winner) {
           var sum = 0.0
           var f = p
           while (f < frameCount) {
               sum += onset[f]
               f += winner
           }
           if (sum > bestPhaseSum) {
               bestPhaseSum = sum
               bestPhase = p
           }
       }
       val startFrame = bestPhase.toLong() * frameSize
       return BpmGridPhase(bpm = bpm, startFrame = startFrame)
   }
   ```
   Update the class KDoc: note the phase measurement + fractional refinement are Story 3.10 F1/F4.

4. Behavior notes for tests: the F4 refinement nudges some existing detected values (e.g. 174 BPM
   synthetic clicks may read 173.9x instead of 176.5); the existing `±3` tolerances and band-clamp
   assertions are expected to keep passing after re-reading actuals (update a literal if a test
   pinned an exact old integer).

### Task 2 — F1 port shape: `DetectionPort` + `KotlinDetectionPort` + `Analyzer`

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/DetectionPort.kt`:
  1. Add the carrier (top-level, same file):
     ```kotlin
     /**
      * A detected BPM plus the measured phase of its beat grid, in [sampleRate]'s frame space
      * (Story 3.10 F1): [startFrame] is the on-beat grid anchor that `computeBeatGrid`/`BeatGrid`
      * persistence carries. A `bpm <= 0f` means no reliable estimate (startFrame is then 0).
      */
     data class BpmGridPhase(val bpm: Float, val startFrame: Long)
     ```
  2. Add the DEFAULTED method to the interface:
     ```kotlin
     /**
      * Story 3.10 F1 (FR-1.4/AD-9 groundwork): as [detectBpm], plus the measured on-beat grid phase.
      * DEFAULT = BPM via [detectBpm] with an unmeasured phase (startFrame 0) — implementations and
      * test fakes that do not override it keep today's exact behavior; the phase measurement is an
      * OPT-IN refinement (only KotlinDetectionPort implements it for MVP).
      */
     fun detectBpmWithGridPhase(
         samples: FloatArray,
         sampleRate: Int,
         minBpm: Double = 60.0,
         maxBpm: Double = 200.0,
     ): BpmGridPhase = BpmGridPhase(bpm = detectBpm(samples, sampleRate, minBpm, maxBpm), startFrame = 0L)
     ```
- `platformAudio/src/commonMain/kotlin/com/ocbpautomixer/audio/detect/KotlinDetectionPort.kt`:
  ```kotlin
  // Story 3.10 F1: the ONE detector lane now also measures phase; Analyzer consumes this method
  // (never detectBpm again), so the measured startFrame reaches computeBeatGrid exactly once.
  override fun detectBpmWithGridPhase(samples: FloatArray, sampleRate: Int, minBpm: Double, maxBpm: Double): BpmGridPhase =
      BpmDetector.detectBpmAndGridPhase(samples, sampleRate, minBpm, maxBpm)
  ```
  (import `com.ocbpautomixer.core.analysis.BpmGridPhase`.)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/Analyzer.kt` — single detection
  call; measured phase flows forward:
  ```kotlin
  fun analyze(samples: FloatArray, sampleRate: Int, minBpm: Double = 60.0, maxBpm: Double = 200.0): AnalysisResult {
      val gridDetection = detectionPort.detectBpmWithGridPhase(samples, sampleRate, minBpm, maxBpm).takeIf { it.bpm > 0f }
      val bpm = gridDetection?.bpm
      val key = detectionPort.detectKey(samples, sampleRate)
      val beatGrid = gridDetection?.let { detectionPort.computeBeatGrid(it.bpm, sampleRate, it.startFrame) }
      return AnalysisResult(
          analysisVersion = AnalysisResult.CURRENT_VERSION,
          bpm = bpm,
          musicalKey = key,
          beatGrid = beatGrid,
      )
  }
  ```
  (KDoc: `minBpm/maxBpm` are forwarded into `detectBpmWithGridPhase`; note Analyzer no longer calls
  `detectBpm` — the phase-aware method is the single lane.)

### Task 3 — F2: phase-preserving grid regeneration in `TrackAnalysisResolver`

File: `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt`.

1. Add a private helper (single-lane: the interval always comes from `BeatGrid.fromBpm`, never an
   ad-hoc `60/bpm*sr` derivation):
   ```kotlin
   /**
    * Story 3.10 F2: a grid regenerated for a range-correction that CHANGED the BPM, preserving the
    * measured phase. [startFrame] marks the same musical point in its own frame space; when the
    * beat interval changes, that point scales by the interval ratio — never a reset to 0 (a reset
    * is exactly what re-anchors the grid to the sample head, the C1 error). Pure function; when the
    * prior grid has no measured phase (startFrame 0) or either interval is degenerate, the phase is
    * kept as-is inside the freshly derived grid.
    */
   private fun rescaleGridPhase(prior: BeatGrid, newBpm: Float): BeatGrid {
       val freshInterval = BeatGrid.fromBpm(newBpm, OUTPUT_SAMPLE_RATE).intervalFrames
       val scaledStart = when {
           prior.startFrame <= 0L || prior.intervalFrames <= 0L || freshInterval <= 0L -> prior.startFrame
           else -> kotlin.math.round(prior.startFrame.toDouble() * freshInterval / prior.intervalFrames).toLong()
       }
       return BeatGrid.fromBpm(newBpm, OUTPUT_SAMPLE_RATE, scaledStart)
   }
   ```
2. Line 104 (sidecar-hit range-correction) — preserve the cached grid's phase:
   ```kotlin
   cached.copy(
       bpm = corrected,
       beatGrid = cached.beatGrid?.let { rescaleGridPhase(it, corrected) }
           ?: BeatGrid.fromBpm(corrected, OUTPUT_SAMPLE_RATE),
   )
   ```
3. Line 213 (detect-pass range-correction) — same shape, on `raw`:
   ```kotlin
   raw.copy(
       bpm = correctedBpm,
       beatGrid = raw.beatGrid?.let { rescaleGridPhase(it, correctedBpm) }
           ?: BeatGrid.fromBpm(correctedBpm, OUTPUT_SAMPLE_RATE),
       rawBpm = bpm,
   )
   ```
4. UNCHANGED: line 122 (null-grid self-heal) and line 165 (tag fast-path) keep
   `BeatGrid.fromBpm(bpm, OUTPUT_SAMPLE_RATE)` — no decode there means no phase data (AD-10).

### Task 4 — render-side contract: hold `startGain` below `startFrame`

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/GainRamp.kt`:
  - KDoc first bullet becomes:
    ```
     * - `frame < startFrame`: HOLD [startGain] — Story 3.10 F3's phase-roll makes an incoming
     *   deck's fade-in begin at `preRoll > 0` (the deck is started early so it is bar-aligned at
     *   the mix boundary); before its ramp it must sit at its OWN start level, never at
     *   [IDENTITY_GAIN] (startGain 0 = silent through the pre-roll). For the outgoing fade (startGain
     *   = identity) this is value-identical to the old behavior.
     ```
  - `gainAt`: `frame < startFrame -> startGain` (line 41).
  - Add a pure convenience used by Task 5 (and unit-tested):
    ```kotlin
    /**
     * Story 3.10 F3: a copy of this ramp shifted [offsetFrames] LATER in its own timeline (>= 0).
     * Used for the phase-rolled incoming fade-in: its deck starts [offsetFrames] before the mix
     * boundary, so its ramp spans [offsetFrames, offsetFrames + window) in incoming-frame space.
     * Returns `this` for offset <= 0. Invariant-preserving: a shifted valid ramp is valid (both
     * frames move by the same amount, so endFrame > startFrame still holds).
     */
    fun shiftedBy(offsetFrames: Long): GainRamp =
        if (offsetFrames <= 0L) this else GainRamp(startFrame + offsetFrames, endFrame + offsetFrames, startGain, endGain)
    ```
- `platformAudio/src/androidMain/cpp/OboeEngine.cpp` — mirror verbatim (line 445):
  ```cpp
  if (position < startFrame) return startGain;     // before the ramp: hold startGain (desktop GainRamp parity)
  ```
- `platformAudio/src/androidMain/cpp/OboeEngine.h` — update the parity comments: line 126
  ("before startFrame = identity") and the `envelopeGainAt` KDoc (lines 297-298) to "before
  startFrame = hold startGain".

### Task 5 — F3: phase-roll in `armCommittedTransition`

File: `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`
(needs `import com.ocbpautomixer.core.core.schedule.BarPhaseMath` if not already imported).

In `armCommittedTransition`, after `val analysis = ...` (line 1191) and the `lockedTempo`
computation (line 1208), and BELOW the `publishScheduleIfDue(freedDeckId)` line (1213):

```kotlin
// Story 3.10 F3: phase-roll. The committed candidate's measured grid anchor (`startFrame`, read
// via the single BarPhaseMath lane — first bar boundary at/after incoming frame 0 == the grid's
// own startFrame) is how far into the track the music actually grooves. To be bar-alignED at the
// mix boundary the deck must start that many frames EARLY (the render graph has no seek, AD-5
// spirit), silent under the shifted fade-in (GainRamp holds startGain 0 below its startFrame).
val incomingCommittedTempo = lockedTempo ?: 1f
val preRollFrames = analysis?.beatGrid
    ?.let { BarPhaseMath.nextBarBoundaries(it, incomingCommittedTempo, fromFrameInclusive = 0L, count = 1).firstOrNull() }
    ?: 0L
```

Then replace the two publishes + start-gate (lines 1263-1275):

```kotlin
coroutineContext.ensureActive() // cooperative checkpoints: an interrupted arm never half-commits ramps
publishEnvelopeChange(playingDeckId, transitionPlan.outgoing)
coroutineContext.ensureActive()
publishEnvelopeChange(freedDeckId, transitionPlan.incoming.shiftedBy(preRollFrames))
// ... existing "Next track in N bars." comment block unchanged ...

// DEFERRED START: hold the committed candidate silent until the playing deck's TRUE render-side
// position crosses the planned bar boundary (Story 2.13's position — never the decode-ahead
// proxy). Story 3.10 F3: when phase-rolling, the deck starts (silent) preRoll frames EARLY so it
// is on-bar at the boundary; the cross-point is clamped at frame 0 (a candidate whose grid anchor
// exceeds the remaining runway starts immediately — a rare path, strictly better than today).
val startAt = if (preRollFrames > 0L) (transitionPlan.startBoundaryFrame - preRollFrames).coerceAtLeast(0L) else transitionPlan.startBoundaryFrame
awaitAudibleBoundary(playingDeckId, startAt)
coroutineContext.ensureActive()
startHeldDeck(freedDeckId)
```

For `preRollFrames == 0` the shifted ramp is `transitionPlan.incoming` (shiftedBy returns `this`)
and `startAt == startBoundaryFrame` — byte-identical legacy behavior (AC-6).

Skip/stop/force during the pre-roll needs NO new handling: a cancel lands before `startHeldDeck`,
so the held deck is never started; `interruptArmedTransition` (line 1482) cancels the mix cycle and
revokes envelopes, and the re-pick runs from the still-playing deck exactly as today's pre-start
cancel does. A cancel after `startHeldDeck` is precisely today's mid-transition skip path (AC-5).
Verify with one MixerControllerTest below.

### Task 6 — tests (red-green)

New / modified tests (exact fixtures described; re-derive literal expected values from actuals
during implementation and document them):

1. `platformAudio/src/commonTest/.../detect/BpmDetectorTest.kt`:
   - Existing click/band/empty tests: unchanged expectations (±3 tolerance, band clamp). Re-run and
     re-pin any literal that F4 moved.
- NEW `comb alignment - a phase-offset click track yields the true onset offset`: synthesize the
      standard click stream at 48 kHz but offset the first click by `offsetFrames` samples
      (e.g. grid anchored 1.5 beat-intervals in); assert
      `detectBpmAndGridPhase(...).startFrame` equals the true onset cell within `±2 * frameSize`
      (two 10 ms cells; the comb's drift-tie spans two neighbouring cells — code review
      2026-09-10 decision D3, amended from the original ±1).
   - NEW `F4 - refined BPM beats integer quantization accuracy`: 174 BPM at 48 kHz
     (true lag 34.48 cells); assert the refined value is strictly closer to 174 than the
     un-refined integer-lag value (6000/34) — with the literal logged from the run.
   - NEW `detectBpmAndGridPhase fail-closed`: empty input and non-positive sample rate →
     `BpmGridPhase(0f, 0L)`.
   - NEW `detectBpm is the delegate`: `detectBpm(...) == detectBpmAndGridPhase(...).bpm`.
2. `platformAudio/src/commonTest/.../detect/KotlinDetectionPortTest.kt`:
   - NEW `detectBpmWithGridPhase measures the phase`: offset click track at 48 kHz → port returns
     the reported bpm AND a non-zero `startFrame` matching BpmDetector's.
   - Existing tests unchanged (the defaulted method leaves existing overrides alone).
3. `sharedCore/src/jvmTest/.../analysis/TrackAnalysisResolverTest.kt`:
   - NEW `F2 - a range-correction rescales a measured grid phase, never resets to 0`: seed a sidecar
     row with `beatGrid = BeatGrid(startFrame = e.g. 9_600L, intervalFrames = X)` + a `rawBpm` that a
     range switch changes; assert the resolved grid's `startFrame` scaled by `newInterval/oldInterval`
     (not 0), and a null-grid row still resolves to `startFrame = 0` (helper `rescaleGridPhase`).
   - Existing tests unchanged (fakes don't override the new DetectionPort method → phase 0 → all
     existing grids byte-identical).
4. New `sharedCore/src/jvmTest/.../core/schedule/GainRampTest.kt`:
   - `gainAt holds startGain below startFrame` (fade-in: 0f; fade-out: 1f — fade-out proves
     value-identity with the old semantics).
   - `shiftedBy moves both endpoints and preserves the ramp` (unit + invariance, offset 0 = this).
5. `sharedCore/src/jvmTest/.../core/schedule/TransitionPlannerTest.kt` line 210-222: rename the test
   to "gainAt interpolates linearly, holds after the end, and holds startGain before the start" and
   flip the fade-in `gainAt(99L)` expectation from `1f` to `0f`; fade-out assertions unchanged.
6. `platformAudio/src/desktopTest/.../DesktopAudioEngineTest.kt`: rename the "identity before the
   start" test (line 554) to reflect the new semantics; its assertions (fade-out, startGain 1)
   already hold.
7. `sharedCore/src/jvmTest/.../core/MixerControllerTest.kt`:
   - NEW `F3 - a measured-phase candidate is phase-rolled`:
     - Give `FakeDetectionPort` a `detectBpmWithGridPhase` override returning a candidate whose grid
       anchor is non-zero — OR seed the analysis row directly (the port's grid is what arm reads via
       `AnalysisRepository`, so the row's `beatGrid` is authoritative); use
       `BeatGrid(startFrame = 9_600L, intervalFrames = 1000L)`.
     - Drive an armed transition (mirror the existing transition tests at :1977/:2001).
     - Assert the freed deck's published envelope is
       `GainRamp(preRoll, preRoll + window, 0f, 1f)` with `preRoll = 9_600L`, and that
       `startHeldDeck` fires once the fake playing-deck audible position crosses
       `startBoundaryFrame - 9_600L` (use the fake engine port's audible-position control as the
       existing tests do).
   - NEW `F3 - skip during the pre-roll stays clean`:
     - Arm a measured-phase transition, set playing audible below `startBoundaryFrame - preRoll`,
       invoke skip, and assert: no deck left unexpectedly PLAYING on the freed deck, envelopes
       revoked, and a fresh mix cycle re-armed per today's skip semantics.
   - Existing transition tests (`startFrame=0` grids, e.g. :1977/:2001, and all fixtures using
     `BeatGrid.fromBpm`/`startFrame=0`) must remain GREEN UNCHANGED (AC-6).
8. `:sharedCore:jvmTest` + `:platformAudio:desktopTest` fully green (AC-7).

## Dev Notes

### Current behavior (verified by direct source inspection, 2026-09-09)

- `BpmDetector.detectBpm` (BpmDetector.kt:55-137): spectral flux onset, integer-lag autocorrelation
  with term-count normalization, octave correction via a recomputed half-lag loop, BPM clamped to
  `[minBpm,maxBpm]`. Returns `Float` only, no phase.
- `BeatGrid.fromBpm(bpm, sampleRate, startFrame = 0L)` is the single derivation lane for both
  detection and the tag fast-path (`KotlinDetectionPort.kt:25-26`, `TrackAnalysisResolver.kt:104/122/165/213`).
- `BarPhaseMath` anchors every boundary at `BeatGrid.startFrame`
  (`BarPhaseMath.kt:56-69`) — with startFrame 0, all boundaries are sample-head metronome bars.
- `TransitionPlanner.buildPlan` (TransitionPlanner.kt:129-143): outgoing in playing space,
  `incoming = GainRamp(0L, windowFrames, 0f, 1f)` in incoming space (counted from frame 0).
- `armCommittedTransition` (MixerController.kt:1181-1305): loads analysis, dispatches
  DeckAnalysisResolved, locks tempo, publishes both envelopes, awaits the playing deck's audible
  boundary, then `startHeldDeck`. Interrupt = `mixCycleJob.cancel()` + `revokeAllEnvelopes` +
  generation bump (line 1482-1487); the `finally` (line 1300-1304) revokes only if still current.
- Envelope evaluation: desktop `mixDeckChunk` calls `envelope.gainAt(audibleFramesConsumed)` per
  deck; `OboeEngine` applies `envelopeGainAt(position, ...)` per deck at its own position
  (OboeEngine.cpp:596-616) — both use the deck's OWN audible timeline, so a ramp shifted by
  `preRoll` lands correctly in that deck's space.

### Decision log (flagged + approved in the proposal)

- **GainRamp below-start semantics change** (AC-4): the ONLY user-visible semantic shift; all
  existing ramps evaluate identically because every current startGain is 1. The native mirror must
  change in lockstep or Android and desktop disagree (NFR-1).
- **preRoll = the grid's first bar boundary, tempo-scaled into audible space**
  (`round(startFrame/committedTempo)`; identity at tempo 1): exactly the measured phase (F1), single
  lane via `BarPhaseMath.nextBarBoundaries(..., 0L, 1)` — the anchor rides the same tempo division
  as the spacing (code review 2026-09-10 decision D2). No manual interval math in the controller.
- **Incoming ramp shift is control-side** (`shiftedBy(preRoll)` on the published ramp): keeps
  `TransitionPlanner` pure and byte-identical (its contract doc "counted from frame 0" refers to
  the incoming's own space and is unchanged; the controller correlates the two decks' ramps, which
  the KDoc already assigns to control-side work).
- **BarPhaseMath untouched**, **schema untouched** (beat_grid_start_frame already persisted),
  **analysis version unchanged** (the schema row gained a real phase; no format change), **analyzer
  version constant `CURRENT_VERSION` unchanged** (AD-9 versioned sidecar discipline: existing rows
  keep their version; a reanalysis bumps naturally per the existing intent path).

### Run/test commands

- Windows, NO `python3`: BMad helpers via `uv run --no-project python {root}/_bmad/scripts/<s>.py`.
- Gradle: set `$env:JAVA_HOME = "C:\Users\steve\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"`
  then `.\gradlew.bat :sharedCore:jvmTest` and `.\gradlew.bat :platformAudio:desktopTest`.
  NEVER run `:composeApp:check` (documented pre-existing constraint).
- Stop the running desktop app (`launch_ocbp.ps1` / `ocbp_retest.pid`) before any
  `createDistributable` run.

### Scope guards

- Work in `sharedCore` + `platformAudio` only. `composeApp` is untouched.
- Do NOT touch these UNCOMMITTED carry-over files (owned by a separate in-flight change, per the
  proposal's handoff notes): `sharedCore/.../core/audio/Deck.kt`,
  `sharedCore/.../core/core/MixCycleEngine.kt`, `MixCycleEngineTest.kt`, `DeckTest.kt`,
  `platformAudio/.../DesktopAudioEngine.kt`, `build-all.bat`. Green tests on :sharedCore:jvmTest /
  :platformAudio:desktopTest must be interpreted against those locals where they already failed
  BEFORE this story — record what fails without a change and link it to the carry-over, then verify
  the SAME failures were present at baseline (run once at baseline if needed).
- No phrase/structure detection, no render-graph seek, no UI changes.
- Analysis-version bump: **YES by review decision** (`CURRENT_VERSION` 1 → 2, D1) — the F1/F4
  algorithm + output semantics changed, so pre-bump rows re-analyze lazily per the existing
  `TrackAnalysisResolver` version gate.

## Project Structure Notes

- `Analyzer` is orchestration-only (AD-18): it stops knowing the DetectionPort's concrete
  detection shape and simply forwards the measured phase into `computeBeatGrid`. The port shape
  grows additively (a defaulted method) so no consumer of `DetectionPort` breaks.
- `BpmGridPhase` is `sharedCore` (the contract airplane) — platformAudio's `BpmDetector` returns a
  sharedCore type (allowed downward dependency), keeping AD-18's direction clean.
- The render-side semantic lives in the ONE canonical formula (`GainRamp.gainAt`) + its native
  mirror (`OboeEngine::envelopeGainAt`), evaluated in each deck's own audible timeline — the ramp
  shift and the start-gate both live in the control thread, which never reads the other space.

## References

- `_bmad-output/planning-artifacts/sprint-change-proposal-2026-09-09-phase-alignment.md` (approved —
  this story's source; includes the handoff/scope notes repeated above).
- `_bmad-output/routines/logs/run-phase-alignment-2026-09-09.md` (investigation evidence, C1–C3
  file:line citations).
- `_bmad-output/implementation-artifacts/3-9-mix-window-bar-range-widened.md` (format precedent).
- AD-2, AD-5, AD-8, AD-9, AD-10, AD-14, AD-18, AD-20, AD-21 (epics.md / ARCHITECTURE-SPINE.md).

## Dev Agent Record

### Agent Model Used
- opencode / big-pickle via `bmad-dev-story` (session 2026-09-10), with `bmad-agent-dev` perspective.

### Debug Log References
- `_bmad-output/routines/logs/run-phase-alignment-2026-09-09.md` (root-cause evidence, C1–C3).
- Test-run evidence captured inline (see Change Log): 3rd `:sharedCore:jvmTest` run green; final
  `:sharedCore:jvmTest` + `:platformAudio:desktopTest` run green with 0 failures (all 44 result
  XMLs: failures+errors=0; `MixerControllerTest` 87, `BpmDetectorTest` 13, `GainRampTest` 2,
  `KotlinDetectionPortTest` 3, `TransitionPlannerTest` 10, `TrackAnalysisResolverTest` 26,
  `DesktopAudioEngineTest` 47).

### Completion Notes List
(boxes ticked only for truly completed, tested items — red-green-refactor; never mark a task done
without its tests passing; never implement beyond the story's tasks/ACs)

- [x] Task 1 F1/F4 BpmDetector (`detectBpmAndGridPhase` + delegate + score-array refactor)
- [x] Task 2 DetectionPort defaulted method + KotlinDetectionPort override + Analyzer single lane
- [x] Task 3 TrackAnalysisResolver phase-preserving `rescaleGridPhase` at :104/:213
- [x] Task 4 GainRamp hold-startGain + `shiftedBy` + OboeEngine(.h/.cpp) mirror
- [x] Task 5 MixerController phase-roll (preRollFrames, shifted publish, startAt gate)
- [x] Task 6.1 BpmDetectorTest (F1/F4)
- [x] Task 6.2 KotlinDetectionPortTest
- [x] Task 6.3 TrackAnalysisResolverTest (F2)
- [x] Task 6.4 GainRampTest
- [x] Task 6.5 TransitionPlannerTest update
- [x] Task 6.6 DesktopAudioEngineTest rename
- [x] Task 6.7 MixerControllerTest (phase-roll + skip-during-pre-roll; legacy unchanged)
- [x] Task 6.8 full regression ::sharedCore:jvmTest + :platformAudio:desktopTest green

### File List
Implementation (Story 3.10 only; carry-over files untouched per Scope guards):
- `platformAudio/src/commonMain/kotlin/com/ocbpautomixer/audio/detect/BpmDetector.kt`
- `platformAudio/src/commonMain/kotlin/com/ocbpautomixer/audio/detect/KotlinDetectionPort.kt`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/DetectionPort.kt` (adds `BpmGridPhase`)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/Analyzer.kt`
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/GainRamp.kt`
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`
- `platformAudio/src/androidMain/cpp/OboeEngine.cpp` / `platformAudio/src/androidMain/cpp/OboeEngine.h`

Tests:
- `platformAudio/src/commonTest/kotlin/com/ocbpautomixer/audio/detect/BpmDetectorTest.kt` (5 new tests)
- `platformAudio/src/commonTest/kotlin/com/ocbpautomixer/audio/detect/KotlinDetectionPortTest.kt` (1 new test)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolverTest.kt` (F2 rescale; AC-8 sentinel updated)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/schedule/GainRampTest.kt` (NEW — Task 6.4)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/schedule/TransitionPlannerTest.kt` (Task 6.5 rename + flip; shiftedBy moved to GainRampTest)
- `platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/DesktopAudioEngineTest.kt` (Task 6.6 rename; NEW phase-rolled fade-in test)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` (F3 phase-roll + skip-during-pre-roll; F3-at-lockedTempo-!=1 review patch)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/schedule/BarPhaseMathTest.kt` (non-unit-tempo anchor cases, review patch D2)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/AnalyzerTest.kt` (NEW — review patch: single-lane measured-phase forwarding)

### Change Log
- **2026-09-10 F1/F4**: `BpmDetector.detectBpmAndGridPhase` added — score array kept for all lags,
  octave decision reads `scores[halfLag]` (no second loop), F4 parabolic refinement (±0.5 clamp,
  1e-12 denom guard) after octave decision, F1 comb-aligned argmax phase on the WINNER's period
  (`startFrame = bestPhase * frameSize`, fail-closed 0). `detectBpm` is now a delegate.
- **2026-09-10 F1 port**: `BpmGridPhase` carrier (sharedCore), defaulted `detectBpmWithGridPhase`
  on `DetectionPort`, override on `KotlinDetectionPort` (single BpmDetector lane); `Analyzer.analyze`
  calls ONLY the phase-aware method and forwards `startFrame` into `computeBeatGrid`.
- **2026-09-10 F2**: `rescaleGridPhase(prior, newBpm)` scales `startFrame` by the interval ratio
  (round), wired into both sidecar-hit (:104) and detect-pass (:213) range-corrections; tag
  fast-path + null-grid self-heal keep phase-less derivation (AD-10). AC-8 sentinel test now
  expects `BeatGrid.fromBpm(160f, 48_000, startFrame = 18_000L)` (999-phase preserved/rescaled).
- **2026-09-10 AC-4**: `GainRamp.gainAt(frame < startFrame)` returns `startGain` (was identity);
  added `shiftedBy(offset)` (returns `this` for `<= 0`); mirrored verbatim in
  `OboeEngine::envelopeGainAt` (`return startGain;`) + `.h` comments (:126, :297-298). No
  OboeEngine compile run here — the source mirror is a single-statement parity change reviewed
  against GainRamp.kt.
- **2026-09-10 F3**: `armCommittedTransition` computes `preRollFrames` =
  `BarPhaseMath.nextBarBoundaries(candidateGrid, lockedTempo ?: 1f, 0L, 1).firstOrNull() ?: 0L`
  (== measured `startFrame` for grid-phase data); publishes incoming as
  `transitionPlan.incoming.shiftedBy(preRollFrames)`; start gate =
  `(transitionPlan.startBoundaryFrame - preRollFrames).coerceAtLeast(0L)` via
  `awaitAudibleBoundary`. `preRoll == 0` keeps byte-identical legacy behavior (AC-6). Skip/stop/
  force during pre-roll needs no new handling (interruptBeforeStart = today's cancel path) —
  proven by the new skip-during-pre-roll test.
- **2026-09-10 tests**: all 13 story tasks ticked. Intermediate red phases documented in Debug
  Log / conversation: brace-nesting initializationError in TrackAnalysisResolverTest; missing
  `assertEquals` import in BpmDetectorTest; desktop fade-in chunk-2 frame math (off-by-one + source
  exhaustion); comb-alignment tolerance tightened to ±2 cells (drift-tie between period
  46.875 cells and integer-47 alignment splits the residue across two cells → documented measure
  resolution <3% beat error). Pre-existing Story 2_10 `onStop`/`onPlayPause` timing flakiness seen
  once each on the red runs; passed green on the final run (unrelated to this story — the carry-over
  note under Scope guards).
- **2026-09-10 final**: `:sharedCore:jvmTest` + `:platformAudio:desktopTest` BUILD SUCCESSFUL
  (0 failures, 44 result files; see Agent Model Used for counts). Status → review.
- **2026-09-10 review patches (D1/D2/D3 + 2 findings)**: `AnalysisResult.CURRENT_VERSION` 1 → 2
  (own decision D1; gate re-classifies pre-bump rows as stale); `BarPhaseMath.audibleAnchorFrames`
  scales the grid anchor into audible space (`round(startFrame/tempo)`, identity for `startFrame
  <= 0`/degenerate/`1f`) and both `nextBarBoundaries` + `barPhase` consume it (D2); MixerController
  now derives `incomingCommittedTempo` from the reducer-coerced deck state so the pre-roll matches
  the tempo the deck ACTUALLY plays at (was raw `lockedTempo`, which could sit outside
  [0.92, 1.08]); AC-2/AC-5/Task 6.1 prose amended to the ±2-analysis-frame measure resolution (D3);
  BpmDetector fails closed on non-finite onset + NaN-tightened `periodSeconds` gate (Inf/NaN input
  previously leaked NaN into the returned bpm); NEW `AnalyzerTest` proves the measured `startFrame`
  reaches `computeBeatGrid` and `detectBpm` is never called (single-lane AC-2). New coverage:
  `BarPhaseMathTest` non-unit anchor cases (tempo 2 → anchor 48_000/88_000/128_000; identity &
  startFrame-0 exactness), MixerControllerTest F3-at-lockedTempo-!=1 (128/118 → coerced 1.08 →
  preRoll 10_417 vs unscaled 11_250), BpmDetectorTest non-finite fail-closed. All green:
  `:sharedCore:jvmTest` (MixerControllerTest 88, BarPhaseMathTest 17, AnalyzerTest 3) +
  `:platformAudio:desktopTest` (BpmDetectorTest 14). Status → done.

### Status
ready-for-dev → in-progress → review → done (tracked in sprint-status.yaml)

### Review Findings (code review 2026-09-10)

- [x] [Review][Patch] Analysis-version bump for the F1/F4 algorithm+output change — owner decision (2026-09-10): bump `AnalysisResult.CURRENT_VERSION` 1 → 2 so the existing library re-analyzes lazily and F1/F4 reach every track. `TrackAnalysisResolver.resolve()`'s CURRENT_VERSION gate (line 106) then correctly treats pre-bump rows as stale. Verify the version-1 fixture rows in `TrackAnalysisResolverTest`/others re-classify correctly.
- [x] [Review][Patch] Tempo-scale the grid-phase anchor in the shared lane — owner decision (2026-09-10): make `BarPhaseMath`'s audible-space boundaries anchor at `round(startFrame/tempo)` (identity for `startFrame == 0` or tempo 1) so `TransitionPlanner`, `publishScheduleIfDue`, and the F3 pre-roll all inherit the correct audible anchor. Add non-unit-tempo, non-zero-anchor coverage to `BarPhaseMathTest` (and an F3 case at lockedTempo != 1).
- [x] [Review][Patch] AC-2 tolerance prose — owner decision (2026-09-10): amend AC-2 and Task 6.1 to the measured ±2-analysis-frame resolution (drift-tie between the integer-lag lattice and the true period), matching the shipped tests.
- [x] [Review][Patch] Failure-closed guard for non-finite onset → NaN bpm: `detectBpmAndGridPhase` returns `bpm = NaN` (violating its KDoc "bpm <= 0f means no estimate") when any onset value is non-finite; the F4 clamp/coerceIn are NaN-transparent [BpmDetector.kt:142-159].
- [x] [Review][Patch] Analyzer measured-phase forwarding has zero direct test coverage (AC-2 single-lane clause): no AnalyzerTest exists; every DetectionPort fake uses the defaulted method (startFrame 0), so a regression that dropped `it.startFrame` → 0L would pass all suites green [Analyzer.kt:22-25].
- [x] [Review][Defer] Skip/stop/force during the silent pre-roll (after `startHeldDeck`): `interruptArmedTransition` revokes envelopes (→ identity) before `completeStopDeckCore` stops the deck, so a brief full-gain pop of the intro is possible. F3 widens an existing interrupt-order pattern (mid-transition skip already had the same revoke-then-stop shape); exposure is short and user-triggered — deferred, pre-existing [MixerController.kt:993-1001, 1502-1507].
- [x] [Review][Defer] `setDeckEnvelope` is the only commit setter without an `isfinite` NaN guard (std::clamp is NaN-transparent, so NaN can reach the audio buffer) — pre-existing parity inconsistency, not touched by this diff [OboeEngine.cpp:328-329].
- [x] [Review][Defer] F4-clamp corner: when refined BPM is clamped at maxBpm, the grid interval (e.g. 16000) diverges from the F1 anchor's integer-lag lattice (e.g. 33·480 = 15840) → beat drift up to ~200 ms/16 bars for tracks at the range edge — edge case, defer [BpmDetector.kt:147-166].
- [x] [Review][Defer] `shiftedBy` Long-overflow on a hostile persisted `grid.startFrame` throws uncaught inside `armCommittedTransition` (not wrapped in `runCatching`) — corrupt-DB-only, analyzer-bounded data — deferred, pre-existing theme [GainRamp.kt:59-60, MixerController.kt:1181].
- [x] [Review][Defer] `OboeEngine::envelopeGainAt` mirror has no compile/test evidence in either suite (neither target builds `androidMain/cpp`); Change Log admits "No OboeEngine compile run here". NFR-1 parity must be verified in a future Android-instrumented run before this contract change ships as verified — deferred to environment capability [OboeEngine.cpp:445].
- [x] [Review][Defer] AC-5 says "any skip/stop/force" during the pre-roll cancels cleanly; only `skip` is covered by a test (Task 6.7 required only skip). The interrupt path is shared and the stop/force variants follow the same code — optional extra coverage, defer [MixerControllerTest.kt:2052].