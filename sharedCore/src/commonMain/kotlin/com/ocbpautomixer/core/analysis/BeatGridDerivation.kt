package com.ocbpautomixer.core.analysis

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * Story 6.2 (AD-27/AD-18) — THE single, pure-core Beat Grid derivation: the one place a
 * [BeatGridDoc] is derived from captured raw structure signals ([StructureSignals]). Mirrors the
 * single-lane discipline [BeatGrid.fromBpm] established for the BPM-downsampled grid (Story 2.4's
 * AC-5, extended to the derived grid).
 *
 * Pure `commonMain`: plain arithmetic only — no clock, no I/O, no platform types, no mutable state
 * (AD-18). Deterministic: identical [StructureSignals] ⇒ byte-identical [BeatGridDoc] (no RNG, no
 * wall-clock, no accumulation-order dependence). Never throws — a degenerate/short/NaN-bearing input
 * yields a marked [BeatGridDoc.GridSource.LOW_CONFIDENCE] result, never an exception (the fail-closed
 * discipline of Stories 1.5/2.1–2.3/5-3/6-1).
 *
 * Contract of [derive]:
 * - **Measured tempo (Story 6.5)** — the *coarse* estimate is the robust median of the
 *   plausible-band positive inter-beat intervals from [StructureSignals.beatPositions]; the
 *   *measured* interval is a **comb-supported search** over candidate intervals around it, refined by
 *   an **iterative least-squares fit with outlier rejection** over the whole onset list.
 *
 *   Why the fit replaced the median (regression, fixed 2026-10-30): `StructureDetector` emits onsets
 *   on the 10 ms analysis frame (`index * frameSize`), so every consecutive-beat gap is a multiple of
 *   480 frames at the 48 kHz anchor. A median of those quantised gaps collapses to a cell multiple —
 *   nearly the whole real library derived 16 320 frames (176.47 BPM) while the true periods were
 *   ~16 440–16 560. That ~1.3 % error drifts a full beat every ~83 beats, which drove confidence to
 *   a uniform 0.5, marked every grid low-confidence and starved the structure-aware scheduler. The
 *   *slope* of hundreds of beats averages the quantisation away, so the fit recovers sub-frame tempo
 *   from the same raw onsets.
 *
 *   The port's raw onsets are deliberately **not** re-interpolated or de-quantised here: the port is
 *   the raw-signal source of truth (AD-27) and the fix must not change that contract — only what the
 *   derivation infers from it.
 *
 * - **BPM agreement (code review 2026-10-19, owner decision)** — raw onset spacing can lock onto a
 *   subdivision (≈2×) or a half-time pulse (≈½×). When a reference [expectedBpm] is supplied and the
 *   implied tempo disagrees with it beyond [BPM_AGREEMENT_TOLERANCE_RATIO], the grid is flagged
 *   through the confidence path (`LOW_CONFIDENCE`, `intervalFrames = 0`), never committed as
 *   `MEASURED` — so the row keeps its MVP BPM-downsampled grid. The interval is never clamped into
 *   the BPM range. No reference BPM ⇒ the gate is inert.
 * - **Adoption guard (Story 6.5, AC-5)** — a fitted grid is adopted as the row's committed
 *   [BeatGrid] only when its implied tempo also agrees with [expectedBpm] within
 *   [ADOPTION_BPM_TOLERANCE_RATIO]. Outside that tighter band the doc still records the fitted
 *   start/interval/confidence but as `LOW_CONFIDENCE`, so the caller keeps the committed grid. The
 *   guard exists because the BPM lane is reliable on tightly-produced material and a 2 %+ tempo
 *   disagreement means one of the two lanes is wrong, not that the grid is a refinement.
 * - **True Downbeat anchor (AC-2)** — [BeatGridDoc.startFrame] is the **first beat of the steady
 *   grid**, preferring the earliest [StructureSignals.downbeatCandidates] entry that lies on that
 *   grid (the true Downbeat). A leading Off-Grid Intro (an aperiodic/ambient span or an uneven
 *   pickup) is skipped, so the anchor is never file position zero and never blindly
 *   `beatPositions.first()`. A capture with no run of [STEADY_RUN] steady intervals has no derivable
 *   grid and returns the marked low-confidence result.
 * - **Established groove (CAP-1, 2026-11-08)** — bar 1 is the bar the groove actually establishes,
 *   not the first merely-steady (quiet pad) bar: [grooveEstablishedAnchor] scans the first
 *   [GROOVE_SCAN_BARS] candidate bars of the steady region on the fitted grid (bar 0 is today's
 *   selection by definition) and anchors at the earliest bar whose [StructureSignals.energyEnvelope]
 *   level materially differs ([GROOVE_CHANGE_FRACTION], EITHER direction, noise-floored by
 *   [GROOVE_NOISE_FRACTION]) from the mass entering it while carrying real mass ([GROOVE_MASS_FRACTION]
 *   of the scanned bars' loudest within-bar mass — the within-side peak, so a loud entering
 *   pad/transient bar cannot defeat the gate) — the bar where the groove's own level is set. No
 *   qualifying bar (a flat/degenerate envelope, an intro whose pad sits at the groove's own level)
 *   keeps today's selection exactly, so uniform-click-train inputs derive byte-identical anchors as
 *   before, and the scan is bounded so a later arrangement event cannot push the anchor deep into
 *   the track. The groove-wins precedence: a qualifying groove bar outranks the Downbeat-candidate
 *   snap; the candidate snap only applies when no bar qualifies.
 * - **Confidence** — [BeatGridDoc.confidence] is the fraction of beats at/after the anchor landing
 *   within [INTERVAL_TOLERANCE_RATIO]·interval of the final stored grid (beats before the anchor are not
 *   extrapolated backwards onto it); at/above [MIN_CONFIDENCE] the result is
 *   [BeatGridDoc.GridSource.MEASURED] only when the adoption/precision gates also pass, otherwise
 *   [BeatGridDoc.GridSource.LOW_CONFIDENCE]. Quantised evidence must bound its interval uncertainty
 *   plus persistence rounding by [MAX_INTERVAL_ERROR_FRAMES]; insufficient evidence is a completed
 *   fallback, never an analysis wait (review D2).
 *
 * Scope: derivation only. The measured grid is applied to the row by the resolver
 * (`TrackAnalysisResolver.detectAndPersist`); this object never touches persistence, the tag, or the
 * audio-facing snapshot.
 *
 * Load-bearing decode asymmetry (CAP-1 audit, 2026-11-09): the opt-in whole-library audit probe
 * (`RealLibraryDownbeatAuditProbeTest`) decodes the old side's stored docs fingerprint-INSENSITIVELY
 * (raw JSON, `RealAnalysisInput.readAudit`) so a superseded fingerprint's MEASURED coordinates remain
 * readable as audit provenance, while row eligibility intentionally keys off [BeatGridDoc.decode]
 * returning `null` for superseded fingerprints (`isPromotionEligible` treats a null doc as
 * "stale ⇒ re-derive"). The two consumers must never be "unified": hardening the probe's decode
 * would erase its old anchors, and softening the eligibility path would strand the stale rows the
 * fingerprint bump queues for re-derivation.
 */
object BeatGridDerivation {

    /** Fewer usable beat positions than this is not a derivable grid — a marked fallback. */
    const val MIN_BEATS = 4

    /** Consecutive in-tolerance intervals required to declare the start of the steady region (AC-2). */
    const val STEADY_RUN = 2

    /** An interval counts as "on the fitted grid" within this fraction of the measured interval. */
    const val INTERVAL_TOLERANCE_RATIO = 0.25

    /** At/above this on-grid fraction the grid is [BeatGridDoc.GridSource.MEASURED]; below it, marked low-confidence. */
    const val MIN_CONFIDENCE = 0.6f

    /** The plausible tempo band the measured interval must fall in (mirrors the BPM lane's own gate). */
    const val MIN_PLAUSIBLE_BPM = 20.0
    const val MAX_PLAUSIBLE_BPM = 400.0

    /**
     * Code review 2026-10-19 (owner decision): the measured interval's implied tempo must sit within
     * this fraction of a supplied reference BPM, else the grid is flagged low-confidence (never
     * committed as measured). Catches the octave/subdivision lock (≈2×/½×) that raw onset spacing
     * invites — critical for tightly-produced genres (Drum & Bass ≈174) where the detected BPM is
     * reliable and a disagreeing grid is an error, not a refinement.
     */
    const val BPM_AGREEMENT_TOLERANCE_RATIO = 0.05

    /**
     * Story 6.5 (AC-5): the *adoption* band. Tighter than the octave gate above — a fitted grid is
     * only committed over the BPM-derived grid when its implied tempo is this close to the reference.
     * Rejected fits are still recorded (start/interval/confidence) but as `LOW_CONFIDENCE`.
     */
    const val ADOPTION_BPM_TOLERANCE_RATIO = 0.02

    /** Review D2: maximum quantisation + persistence-rounding uncertainty for measured adoption. */
    const val MAX_INTERVAL_ERROR_FRAMES = 4.0

    /** Story 6.5 (AC-2): how far around the coarse estimate the comb search sweeps, as a fraction. */
    const val INTERVAL_SEARCH_RATIO = 0.05

    /** Story 6.5 (AC-2): the half-width (in beats) of the phase-support window scored per candidate. */
    const val PHASE_SUPPORT_HALF_WIDTH = 0.2

    /**
     * CAP-1 (2026-11-08; rule amended to "material level difference, either direction" on
     * 2026-11-09): the bounded groove-establishment scan window, in candidate bars counted from
     * the steady start. Bar 0 is the steady-start bar; candidate bar k spans
     * `[steadyStart + k·4·interval, steadyStart + (k+1)·4·interval)` for `1 ≤ k ≤ GROOVE_SCAN_BARS`. The
     * establishment has to sit near the start to be the groove's establishment rather than a
     * later arrangement event (a mid-track breakdown/drop entering the window would otherwise
     * move the anchor by many bars), and the cap prevents pathological late anchors on all-pad
     * tracks: nothing qualifies past the window, so today's selection stands.
     */
    const val GROOVE_SCAN_BARS = 8

    /**
     * CAP-1: a candidate bar is the established groove only if the envelope mass WITHIN it
     * reaches this fraction of the scan window's loudest within-bar — the groove must carry real
     * energy, so a near-silent bar can never anchor bar 1. The peak is taken over the scanned
     * bars' WITHIN-side masses (candidate bars 1..8, i.e. bar 0 dropped): a loud entering
     * pad/transient bar must not defeat the gate — under an entering-inclusive peak, an intro
     * whose pad bar is louder than the groove plateau gates every quieter groove bar out of the
     * scan and silently re-introduces the pad anchor (review 2026-11-09, B13).
     */
    const val GROOVE_MASS_FRACTION = 0.35f

    /**
     * CAP-1: the establishment margin — the mass within the candidate bar must differ from the
     * mass entering it by at least this relative fraction. EITHER DIRECTION establishes: a quiet
     * pad bar before the groove enters (a rise), or a loud intro/transient bar whose level the
     * groove's own plateau settles below (the involved live-session tracks' shape — their
     * qualifying change is a drop). Evidence on those tracks: bar 0→1 differs by 18 %
     * (id 977) and 14 % (id 100). */
    const val GROOVE_CHANGE_FRACTION = 0.075f

    /**
     * CAP-1: the noise floor, as a fraction of the scan window's loudest within-bar mass — a
     * flat click train's entering/within masses differ by float-level deltas only and must
     * never qualify.
     */
    const val GROOVE_NOISE_FRACTION = 0.02f

    /** Phase histogram resolution for the comb search (100 bins = 0.01 beat). */
    private const val PHASE_BINS = 100

    /** Maximum least-squares refinement passes. */
    private const val FIT_ITERATIONS = 6

    /** Refinement converged once the interval moves less than this many frames. */
    private const val FIT_CONVERGENCE_FRAMES = 0.01

    /** Story 6.5: the fitted grid — sub-frame interval plus the anchor it was fitted against. */
    private data class GridFit(
        val intervalFrames: Double,
        val anchor: Double,
        val quantisationSensitivity: Double,
    )

    /**
     * Derives a [BeatGridDoc] from [signals], optionally checked against a reference [expectedBpm].
     * Never throws; a degenerate/undersized input — or a measured interval that disagrees with
     * [expectedBpm] beyond [BPM_AGREEMENT_TOLERANCE_RATIO] — returns the marked low-confidence result
     * (`startFrame = 0`, `intervalFrames = 0`, `confidence = 0f`). A fitted grid that only fails the
     * tighter [ADOPTION_BPM_TOLERANCE_RATIO] keeps its fitted values, marked `LOW_CONFIDENCE`.
     *
     * CAP-1 (2026-11-10, opt-in diagnostics): [onScanTrace], when non-null, receives a
     * [GrooveScanTrace] recording every scanned candidate bar's masses/gates and the scan's
     * resolution — the anchor-landing evidence the audit probe prints. Evidence only: the trace is
     * computed from the values the scan already computes (no second derivation exists), an unset
     * trace changes nothing, and the trace is never consumed for the anchor decision.
     */
    fun derive(
        signals: StructureSignals,
        expectedBpm: Float? = null,
        onScanTrace: ((GrooveScanTrace) -> Unit)? = null,
    ): BeatGridDoc {
        val sampleRate = signals.sampleRate
        val beats = signals.beatPositions.filter { it >= 0L }.sorted()
        if (sampleRate <= 0 || beats.size < MIN_BEATS) return lowConfidence(0L, 0L)
        val coarse = measureInterval(beats, sampleRate) ?: return lowConfidence(0L, 0L)
        // Hard octave/subdivision gate: on the coarse estimate (the pre-6.5 behaviour) and again on
        // the fitted interval below, so neither lane can smuggle a 2x/half-time lock through.
        if (!agreesWithExpectedBpm(coarse.toDouble(), sampleRate, expectedBpm)) return lowConfidence(0L, 0L)
        val fit = fitGrid(beats, coarse, sampleRate, expectedBpm) ?: return lowConfidence(0L, 0L)
        val interval = fit.intervalFrames
        if (!agreesWithExpectedBpm(interval, sampleRate, expectedBpm)) return lowConfidence(0L, 0L)
        val intervalFrames = round(interval).toLong()
        // The fitted slope may move beyond the plausible band even though its coarse gaps were
        // inside it. Validate both the fit and the period the scheduler will actually receive.
        if (!isPlausibleInterval(interval, sampleRate) ||
            !isPlausibleInterval(intervalFrames.toDouble(), sampleRate)
        ) return lowConfidence(0L, 0L)
        val tolerance = max(1.0, interval * INTERVAL_TOLERANCE_RATIO)
        // AC-2: the anchor is the first beat of the STEADY region. A capture with no run of steady
        // intervals has no derivable grid — marked, never anchored at `beats.first()` (review 2026-10-19).
        val steadyStart = firstSteadyBeat(beats, fit, tolerance) ?: return lowConfidence(0L, 0L)
        // CAP-1 (2026-11-08): bar 1 is the bar the groove actually establishes — the earliest
        // steady-region bar whose envelope level materially differs (up or down) from what
        // entered it (see grooveEstablishedAnchor). No qualifying bar keeps today's selection
        // exactly: the Downbeat-candidate snap, else the steady region's start — uniform-input
        // anchors are unchanged.
        val scan = grooveEstablishedAnchorDetailed(signals, beats, steadyStart, fit, tolerance)
        onScanTrace?.invoke(scan.trace)
        val startFrame = scan.anchor
            ?: firstDownbeatOnGrid(signals.downbeatCandidates, steadyStart, fit, tolerance)
            ?: steadyStart
        // Confidence describes the STORED grid, not a fractional slope that disappears at the
        // serialization boundary. Half-frame rounding can drift off grid on a long recording.
        val confidence = onGridFraction(beats, startFrame, intervalFrames.toDouble(),
            max(1.0, intervalFrames * INTERVAL_TOLERANCE_RATIO))
        // AC-5: measured, but only adopted when it also agrees with the reference inside 2 %.
        val adopted = confidence >= MIN_CONFIDENCE &&
            hasSufficientPrecision(signals, beats, fit, intervalFrames) &&
            agreesWithAdoptionBpm(intervalFrames, sampleRate, expectedBpm)
        return BeatGridDoc(
            startFrame = startFrame,
            intervalFrames = intervalFrames,
            confidence = confidence,
            source = if (adopted) BeatGridDoc.GridSource.MEASURED else BeatGridDoc.GridSource.LOW_CONFIDENCE,
        )
    }

    /**
     * Whether the measured [intervalFrames]'s implied tempo agrees with [expectedBpm] within
     * [BPM_AGREEMENT_TOLERANCE_RATIO]. `true` when no usable reference is given, so the gate is
     * inert for callers that pass no BPM.
     */
    private fun agreesWithExpectedBpm(intervalFrames: Double, sampleRate: Int, expectedBpm: Float?): Boolean {
        if (expectedBpm == null || !expectedBpm.isFinite() || expectedBpm <= 0f) return true
        if (!intervalFrames.isFinite() || intervalFrames <= 0.0) return false
        val impliedBpm = 60.0 * sampleRate / intervalFrames
        return abs(impliedBpm - expectedBpm) <= expectedBpm * BPM_AGREEMENT_TOLERANCE_RATIO
    }

    /**
     * Story 6.5 (AC-5): whether the fitted grid's implied tempo agrees with [expectedBpm] within
     * [ADOPTION_BPM_TOLERANCE_RATIO]. `true` when no usable reference is given (guard inert).
     */
    private fun agreesWithAdoptionBpm(intervalFrames: Long, sampleRate: Int, expectedBpm: Float?): Boolean {
        if (expectedBpm == null || !expectedBpm.isFinite() || expectedBpm <= 0f) return true
        if (intervalFrames <= 0L) return false
        val impliedBpm = 60.0 * sampleRate / intervalFrames
        return abs(impliedBpm - expectedBpm) <= expectedBpm * ADOPTION_BPM_TOLERANCE_RATIO
    }

    private fun isPlausibleInterval(interval: Double, sampleRate: Int): Boolean =
        interval.isFinite() && interval > 0.0 &&
            interval >= 60.0 * sampleRate / MAX_PLAUSIBLE_BPM &&
            interval <= 60.0 * sampleRate / MIN_PLAUSIBLE_BPM

    /**
     * Review D2: phase support alone cannot establish sub-cell tempo precision from four beats.
     * When all observations lie on the port's integral envelope-cell lattice, quantisation error
     * occupies one cell. For an OLS slope its worst-case contribution is
     * `cell * sum(abs(k - mean(k))) / (2 * sum((k - mean(k))^2))`; the free intercept absorbs the
     * cell's centre. Add the final Long-period rounding error before claiming +/-4 frames.
     *
     * This is a separate adoption gate, not a tuned confidence threshold or an analysis wait.
     * Non-cell-quantised raw positions retain the existing sample-precision contract. A completed
     * but insufficient fit still records its period/phase support as LOW_CONFIDENCE.
     */
    private fun hasSufficientPrecision(
        signals: StructureSignals,
        beats: List<Long>,
        fit: GridFit,
        storedInterval: Long,
    ): Boolean {
        val rate = signals.envelopeRateHz
        if (rate <= 0 || signals.sampleRate % rate != 0) return true
        val cell = (signals.sampleRate / rate).toLong()
        if (cell <= 0L || beats.any { it % cell != 0L }) return true
        val uncertainty = cell * fit.quantisationSensitivity + abs(storedInterval - fit.intervalFrames)
        return uncertainty.isFinite() && uncertainty <= MAX_INTERVAL_ERROR_FRAMES
    }

    /** Coarse measured interval: the median of the plausible-band positive consecutive-beat diffs. */
    private fun measureInterval(beats: List<Long>, sampleRate: Int): Long? {
        val minInterval = (60.0 / MAX_PLAUSIBLE_BPM * sampleRate).toLong().coerceAtLeast(1L)
        val maxInterval = (60.0 / MIN_PLAUSIBLE_BPM * sampleRate).toLong()
        val diffs = ArrayList<Long>(beats.size)
        for (i in 1 until beats.size) {
            val diff = beats[i] - beats[i - 1]
            if (diff in minInterval..maxInterval) diffs.add(diff)
        }
        if (diffs.isEmpty()) return null
        diffs.sort()
        val interval = diffs[diffs.size / 2]
        return if (interval > 0L) interval else null
    }

    /**
     * Story 6.5 (AC-2) — the robust sub-frame interval fit.
     *
     * 1. **Comb search**: sweep candidate periods `coarse × (1 ± INTERVAL_SEARCH_RATIO)` one frame at
     *    a time. Each candidate is scored by the strongest phase support: a [PHASE_BINS]-bin
     *    histogram of `(beat - firstBeat) mod T / T`, sliding a ±[PHASE_SUPPORT_HALF_WIDTH] window
     *    and taking the densest window's share of the beats. A period that matches the true tempo
     *    stacks every beat into one window; a period that is a few hundred frames off smears them
     *    uniformly, so the comb picks the true period even when the coarse median is a cell multiple.
     *    Ties break deterministically: higher support, then smaller `|T - coarse|`, then (with a
     *    reference BPM) smaller `|T - bpmInterval|`.
     * 2. **Phase refinement**: the winning window's beats are averaged (circularly, via the shortest
     *    signed offset) into an anchor estimate far tighter than the window centre.
     * 3. **Least squares**: assign `k_i = round((b_i - anchor) / T)`, drop beats whose residual
     *    exceeds [INTERVAL_TOLERANCE_RATIO]·T, fit `b = anchor + k·T` by ordinary least squares, and
     *    repeat until the interval stops moving (≤ [FIT_ITERATIONS] passes).
     *
     * Returns `null` for any degenerate case (no positive period, zero k-spread, fewer than
     * [MIN_BEATS] inliers, non-finite values) so [derive] fails closed to the marked result.
     */
    private fun fitGrid(
        beats: List<Long>,
        coarseInterval: Long,
        sampleRate: Int,
        expectedBpm: Float?,
    ): GridFit? {
        if (coarseInterval <= 0L || beats.size < MIN_BEATS) return null
        val first = beats.first().toDouble()
        val offsets = DoubleArray(beats.size) { beats[it] - first }
        val lowCandidate = max(1L, floor(coarseInterval * (1.0 - INTERVAL_SEARCH_RATIO)).toLong())
        val highCandidate = ceil(coarseInterval * (1.0 + INTERVAL_SEARCH_RATIO)).toLong()
        if (highCandidate < lowCandidate) return null
        val bpmInterval = referenceIntervalFrames(sampleRate, expectedBpm)

        val bins = IntArray(PHASE_BINS)
        val halfWidthBins = (PHASE_SUPPORT_HALF_WIDTH * PHASE_BINS).toInt()
        var bestPeriod = 0.0
        var bestPhase = 0.0
        var bestSupport = -1.0
        var candidate = lowCandidate
        while (candidate <= highCandidate) {
            val period = candidate.toDouble()
            val inversePeriod = 1.0 / period
            bins.fill(0)
            for (offset in offsets) {
                val phase = normalisedPhase(offset, inversePeriod)
                // Finite non-negative turns minus their integral part is already in [0, 1).
                // Avoid a non-inlined stdlib clamp on every onset in ART's inner loop.
                bins[(phase * PHASE_BINS).toInt()]++
            }
            var windowSum = 0
            for (offset in -halfWidthBins..halfWidthBins) {
                windowSum += bins[if (offset < 0) offset + PHASE_BINS else offset]
            }
            var maxSum = windowSum
            var maxCentre = 0
            for (centre in 1 until PHASE_BINS) {
                // These ranges cross at most one histogram edge; no integer remainder is needed.
                val added = centre + halfWidthBins
                val removed = centre - halfWidthBins - 1
                windowSum += bins[if (added >= PHASE_BINS) added - PHASE_BINS else added] -
                    bins[if (removed < 0) removed + PHASE_BINS else removed]
                if (windowSum > maxSum) {
                    maxSum = windowSum
                    maxCentre = centre
                }
            }
            val support = maxSum.toDouble() / beats.size
            val centrePhase = (maxCentre + 0.5) / PHASE_BINS
            if (isBetterCandidate(support, period, bestSupport, bestPeriod, coarseInterval.toDouble(), bpmInterval)) {
                bestSupport = support
                bestPeriod = period
                bestPhase = centrePhase
            }
            candidate++
        }
        if (bestPeriod <= 0.0) return null

        // Phase refinement: average the beats inside the winning window around the window centre.
        var phaseSum = 0.0
        var phaseCount = 0
        val inverseBestPeriod = 1.0 / bestPeriod
        for (offsetFrames in offsets) {
            val raw = normalisedPhase(offsetFrames, inverseBestPeriod)
            val offset = signedPhaseOffset(raw, bestPhase)
            if (abs(offset) <= PHASE_SUPPORT_HALF_WIDTH) {
                phaseSum += bestPhase + offset
                phaseCount++
            }
        }
        val anchorPhase = if (phaseCount > 0) phaseSum / phaseCount else bestPhase
        return refineFit(beats, bestPeriod, first + anchorPhase * bestPeriod)
    }

    /**
     * Deterministic comb-search tie-break: higher support wins; then the period closest to the coarse
     * median; then (only when a reference BPM exists) the period closest to the BPM-derived interval.
     */
    private fun isBetterCandidate(
        support: Double,
        period: Double,
        bestSupport: Double,
        bestPeriod: Double,
        coarseInterval: Double,
        bpmInterval: Double?,
    ): Boolean {
        if (support > bestSupport + SUPPORT_EPSILON) return true
        if (support < bestSupport - SUPPORT_EPSILON) return false
        val coarseDistance = abs(period - coarseInterval)
        val bestCoarseDistance = abs(bestPeriod - coarseInterval)
        if (coarseDistance < bestCoarseDistance - SUPPORT_EPSILON) return true
        if (coarseDistance > bestCoarseDistance + SUPPORT_EPSILON) return false
        if (bpmInterval == null) return false
        return abs(period - bpmInterval) < abs(bestPeriod - bpmInterval) - SUPPORT_EPSILON
    }

    /**
     * Story 6.5 (AC-2) — iterative least squares over `(k_i, b_i)` with outlier rejection. Returns
     * `null` on any degenerate fit so the caller fails closed.
     */
    private fun refineFit(beats: List<Long>, initialInterval: Double, initialAnchor: Double): GridFit? {
        var interval = initialInterval
        var anchor = initialAnchor
        var quantisationSensitivity = Double.POSITIVE_INFINITY
        var iteration = 0
        while (iteration < FIT_ITERATIONS) {
            if (!interval.isFinite() || interval <= 0.0 || !anchor.isFinite()) return null
            val tolerance = max(1.0, interval * INTERVAL_TOLERANCE_RATIO)
            val keptK = ArrayList<Double>(beats.size)
            val keptBeat = ArrayList<Double>(beats.size)
            for (beat in beats) {
                val k = round((beat - anchor) / interval)
                if (abs(beat - (anchor + k * interval)) > tolerance) continue
                keptK.add(k)
                keptBeat.add(beat.toDouble())
            }
            if (keptK.size < MIN_BEATS) return null
            val count = keptK.size
            var kMean = 0.0
            var beatMean = 0.0
            for (i in 0 until count) {
                kMean += keptK[i]
                beatMean += keptBeat[i]
            }
            kMean /= count
            beatMean /= count
            var sxx = 0.0
            var sxy = 0.0
            var absoluteKSpread = 0.0
            for (i in 0 until count) {
                val dk = keptK[i] - kMean
                sxx += dk * dk
                sxy += dk * (keptBeat[i] - beatMean)
                absoluteKSpread += abs(dk)
            }
            if (sxx <= 0.0) return null
            val slope = sxy / sxx
            if (!slope.isFinite() || slope <= 0.0) return null
            val intercept = beatMean - slope * kMean
            if (!intercept.isFinite()) return null
            val moved = abs(slope - interval)
            interval = slope
            anchor = intercept
            quantisationSensitivity = absoluteKSpread / (2.0 * sxx)
            iteration++
            if (moved < FIT_CONVERGENCE_FRAMES) break
        }
        return GridFit(interval, anchor, quantisationSensitivity)
    }

    /** The reference BPM as a frame interval, or `null` when no usable reference was supplied. */
    private fun referenceIntervalFrames(sampleRate: Int, expectedBpm: Float?): Double? {
        if (expectedBpm == null || !expectedBpm.isFinite() || expectedBpm <= 0f) return null
        return 60.0 * sampleRate / expectedBpm
    }

    /** Non-negative onset offset, multiplied by a candidate's precomputed reciprocal period. */
    @Suppress("NOTHING_TO_INLINE") // ART must not pay a call per onset in the comb's hot loop.
    private inline fun normalisedPhase(offset: Double, inversePeriod: Double): Double {
        // Neither fmod nor Math.floor is cheap on ART. Offsets are non-negative (sorted beats
        // minus their first observation), so truncating turns is its floor. Keep the reciprocal
        // outside the per-beat loop as well: one divide per candidate rather than per onset.
        val turns = offset * inversePeriod
        return turns - turns.toLong()
    }

    /** The shortest signed offset between two phases, in `-0.5..0.5`. */
    private fun signedPhaseOffset(phase: Double, centre: Double): Double {
        var offset = phase - centre
        if (offset > 0.5) offset -= 1.0
        if (offset < -0.5) offset += 1.0
        return offset
    }

    /**
     * The first beat of the steady region: the earliest beat on [fit]'s phase whose next
     * [STEADY_RUN] intervals all fit its interval within [tolerance]. The returned anchor is still
     * an observed onset, never the least-squares intercept. Requiring fitted-phase support stops a
     * short regular pickup from re-anchoring a whole-track fit onto an unrelated phase (AC-3).
     * `null` when no such run exists (a wholly uneven capture).
     */
    private fun firstSteadyBeat(beats: List<Long>, fit: GridFit, tolerance: Double): Long? {
        if (beats.size < STEADY_RUN + 1) return null
        val interval = fit.intervalFrames
        for (i in 0..beats.size - STEADY_RUN - 1) {
            if (!isOnFit(beats[i], fit, tolerance)) continue
            var steady = true
            for (k in 0 until STEADY_RUN) {
                val diff = (beats[i + k + 1] - beats[i + k]).toDouble()
                if (abs(diff - interval) > tolerance) {
                    steady = false
                    break
                }
            }
            if (steady) return beats[i]
        }
        return null
    }

    /**
     * The earliest Downbeat/anchor candidate at/after [steadyStart] that lies on the steady grid
     * (`steadyStart + k·interval`, k ≥ 0) within [tolerance] — the true Downbeat. `null` when no
     * candidate lands on the grid (empty candidate list, or candidates only in the intro), so the
     * caller keeps the steady region's start. Candidates must also agree with the whole-track fit,
     * so two individually tolerated offsets cannot compound into a half-beat phase shift.
     */
    private fun firstDownbeatOnGrid(
        candidates: List<Long>,
        steadyStart: Long,
        fit: GridFit,
        tolerance: Double,
    ): Long? {
        val interval = fit.intervalFrames
        if (interval <= 0.0) return null
        var best: Long? = null
        for (candidate in candidates) {
            if (candidate < steadyStart || !isOnFit(candidate, fit, tolerance)) continue
            val k = round((candidate - steadyStart) / interval)
            if (abs(candidate - (steadyStart + k * interval)) <= tolerance) {
                if (best == null || candidate < best) best = candidate
            }
        }
        return best
    }

    private fun isOnFit(beat: Long, fit: GridFit, tolerance: Double): Boolean {
        val k = round((beat - fit.anchor) / fit.intervalFrames)
        return abs(beat - (fit.anchor + k * fit.intervalFrames)) <= tolerance
    }

    /** CAP-1: one scanned bar's representative envelope mass entering it vs within it (`null`
     * when the window reads no envelope cells at all). */
    private data class BarMass(val entering: Double?, val within: Double?)

    /**
     * CAP-1 (2026-11-08; rule amended to level change 2026-11-09) — the groove-establishment
     * anchor: the earliest steady-region candidate bar, `bar k` for `1 ≤ k ≤ GROOVE_SCAN_BARS`
     * (bar k spans `[steadyStart + k·4·interval, steadyStart + (k+1)·4·interval)`; `bars[k - 1]`
     * holds its masses in the scan below), whose [StructureSignals.energyEnvelope] level materially
     * differs ([GROOVE_CHANGE_FRACTION], EITHER direction, noise-floored by
     * [GROOVE_NOISE_FRACTION]) from the mass entering it (bar k−1) while carrying real mass
     * ([GROOVE_MASS_FRACTION] of the scanned bars' loudest within-bar mass) — the bar where the
     * groove's own level is set, superseding the first merely-steady bar's transient (a
     * pad-intro pad never anchors bar 1). Bar 0 is today's selection by definition: the scan
     * asks where the groove moves from it, never whether it is itself the establishment.
     *
     * Deterministic and bounded: a fixed bar window over the quantised cell lattice, means over
     * clamped cell ranges, a relative change margin above a noise floor, and the mass gate's
     * peak taken over the scanned bars' within-side masses only — a flat/degenerate envelope can
     * never qualify and the scan can never reach a late arrangement event. The qualifying bar k
     * then snaps the anchor to an observed fitted beat within [tolerance] of bar k's own downbeat
     * line (`steadyStart + k·4·interval`) — never the intercept, never a whole beat off the
     * committed grid — and the anchor is never earlier than [steadyStart], hence never file
     * position zero beyond today's own rule. `null` (today's outcome: the Downbeat-candidate
     * snap, else the steady region's start) whenever nothing qualifies or the envelope is
     * unusable — uniform-energy inputs derive byte-identical anchors as before. Never throws;
     * positions stay source-file frames at the anchor rate (AD-28).
     *
     * 2026-11-10: returns a [GrooveScan] — the anchor the public contract expects, PLUS the
     * per-candidate-bar evidence trace (audit diagnostics, [GrooveScanTrace]) the anchor-landing
     * investigation prints. The trace changes no arithmetic: every value below is one the scan
     * already computed, and the gate order is untouched, so the anchors are byte-identical with
     * the pre-trace behavior.
     */
    private fun grooveEstablishedAnchorDetailed(
        signals: StructureSignals,
        beats: List<Long>,
        steadyStart: Long,
        fit: GridFit,
        tolerance: Double,
    ): GrooveScan {
        val envelope = signals.energyEnvelope
        if (signals.envelopeRateHz <= 0 || signals.sampleRate <= 0 || envelope.isEmpty()) {
            return GrooveScan(null, GrooveScanTrace.earlyExit(
                steadyStart, round(fit.intervalFrames).toLong(), fit.anchor, "unusable-envelope"))
        }
        // Fail closed on a poisoned envelope: the real producer emits non-negative finite
        // spectral-flux cells (StructureDetector.processFrame); a NaN/negative cell is outside
        // the port contract (synthetic corruption in tests at most) and would silently mis-read
        // every mean below.
        for (value in envelope) {
            if (!value.isFinite() || value < 0f) {
                return GrooveScan(null, GrooveScanTrace.earlyExit(
                    steadyStart, round(fit.intervalFrames).toLong(), fit.anchor, "poisoned-envelope"))
            }
        }
        val perFrame = signals.envelopeRateHz.toDouble() / signals.sampleRate
        val barFrames = 4.0 * fit.intervalFrames
        if (!perFrame.isFinite() || perFrame <= 0.0 || !barFrames.isFinite() || barFrames <= 0.0) {
            return GrooveScan(null, GrooveScanTrace.earlyExit(
                steadyStart, round(fit.intervalFrames).toLong(), fit.anchor, "degenerate-parameters"))
        }
        // Candidate bar k's mass windows are read on the quantised onset lattice — the detector's
        // own cell grid: bar k's cells are `[cell(line_k), cell(line_{k+1}))` where `cell(line)`
        // floors the fitted bar line onto a cell. Tiling at the lines' own cells — not at raw
        // frame edges — is load-bearing on sparse hit-cell envelopes: a DRIFTING window edge
        // double-counts (or drops) the boundary onset's shared cell between adjacent bars, so the
        // committed grid's constant bar-line phase drift reads as a fake ±25 % level change there
        // (found by the CAP-1 below-margin fixtures, 2026-11-09). Cell-aligned windows reduce
        // that drift to an equal ±1-cell count per bar — far below [GROOVE_NOISE_FRACTION] — so a
        // plateau's inter-bar change stays noise-floored and only genuine level moves qualify.
        // bars[k - 1] masses candidate bar k (1-based above): entering window = bar k-1's cells,
        // within window = bar k's cells. The scan stops at the usable envelope's end; later bars
        // can only go further past it.
        fun cellOf(line: Double): Int = floor(line * perFrame).toInt()
        val bars = ArrayList<BarMass>(GROOVE_SCAN_BARS)
        for (bar in 1..GROOVE_SCAN_BARS) {
            val barLine = steadyStart.toDouble() + bar * barFrames
            val lineCell = cellOf(barLine)
            val previousCell = cellOf(barLine - barFrames)
            val within = meanEnvelopeMass(signals, lineCell, cellOf(barLine + barFrames))
            bars.add(BarMass(meanEnvelopeMass(signals, previousCell, lineCell), within))
            if (within == null) break
        }
        // The mass gate's peak is the scanned bars' within-side masses only (bar 0 dropped):
        // under an entering-inclusive peak a loud intro pad/transient bar would gate every
        // quieter groove bar out of the window and silently re-introduce the pad anchor
        // (review 2026-11-09, B13 — "drop only the pre-steady segment" of the old basis).
        var peak = 0.0
        for (mass in bars) {
            mass.within?.let { if (it > peak) peak = it }
        }
        if (peak <= 0.0) {
            return GrooveScan(
                null,
                GrooveScanTrace(
                    steadyStartFrame = steadyStart,
                    fittedIntervalFrames = round(fit.intervalFrames).toLong(),
                    fittedAnchorFrame = fit.anchor,
                    toleranceFrames = tolerance,
                    scanPeakMass = 0.0,
                    noiseFloorMass = 0.0,
                    bars = emptyList(),
                    resolvedAnchor = null,
                    resolvedBy = "no-mass",
                ),
            )
        }
        val noiseFloor = peak * GROOVE_NOISE_FRACTION
        val diags = ArrayList<GrooveCandidateBarDiag>(bars.size)
        // index is 0-based here by construction: candidate BAR k = index + 1, so bar k's downbeat
        // line is `steadyStart + (index + 1) * barFrames` — never re-derive k from a rebound
        // loop variable (the 0-based/1-bound trap the first cut died on).
        // 2026-11-10: each gate records its evidence row inline — NOTHING is recomputed for the
        // trace and the comparison order is the rule's own, so the trace cannot drift from it.
        // COLLECT-THEN-SELECT: the whole bounded window is recorded before the anchor is picked,
        // so the audit trace can show whether a bar AFTER the earliest qualifier carried the
        // groove's own entrance (the owner's per-track undershoot evidence) while the SELECTED
        // anchor stays exactly "earliest qualifying bar with a successful snap" — the same bar the
        // first-hit loop would have returned.
        var selectedAnchor: Long? = null
        var resolvedAnchorIndex = -1
        for (index in bars.indices) {
            val within = bars[index].within ?: break // past the usable envelope; nothing qualifies from here
            val barIndex = index + 1
            val barLineDiag = steadyStart.toDouble() + barIndex * barFrames
            if (within < peak * GROOVE_MASS_FRACTION) {
                diags.add(GrooveCandidateBarDiag(barIndex, barLineDiag, bars[index].entering, within,
                    false, null, false, null))
                continue
            }
            val entering = bars[index].entering
            if (entering == null) {
                diags.add(GrooveCandidateBarDiag(barIndex, barLineDiag, null, within,
                    true, null, false, null))
                continue
            }
            val change = abs(within - entering)
            if (change < entering * GROOVE_CHANGE_FRACTION || change < noiseFloor) {
                diags.add(GrooveCandidateBarDiag(barIndex, barLineDiag, entering, within,
                    true, change, false, null))
                continue
            }
            // Snap to the observed fitted beat at the qualifying bar's own downbeat line (the
            // groove's strong beat, within [tolerance] of the line so the anchor never drifts a
            // whole beat off the committed grid); no observed beat there keeps scanning for
            // determinism.
            val anchor = fittedBeatNear(beats, fit, steadyStart.toDouble() + (index + 1) * barFrames, tolerance)
            val accepted = anchor != null && anchor >= steadyStart
            diags.add(GrooveCandidateBarDiag(barIndex, barLineDiag, entering, within,
                true, change, true, anchor?.takeIf { accepted }))
            if (accepted && selectedAnchor == null) {
                selectedAnchor = anchor
                resolvedAnchorIndex = barIndex
            }
        }
        return GrooveScan(selectedAnchor, GrooveScanTrace(
            steadyStartFrame = steadyStart,
            fittedIntervalFrames = round(fit.intervalFrames).toLong(),
            fittedAnchorFrame = fit.anchor,
            toleranceFrames = tolerance,
            scanPeakMass = peak,
            noiseFloorMass = noiseFloor,
            bars = diags,
            resolvedAnchor = selectedAnchor,
            resolvedBy = if (selectedAnchor != null) "groove-bar" else "no-qualifying-bar",
            resolvedCandidateBar = if (resolvedAnchorIndex > 0) resolvedAnchorIndex else null,
        ))
    }

    /**
     * Mean envelope mass over the half-open CELL range `[fromCell, toCell)` — clamped to the
     * usable envelope; `null` when the range is empty or reads nothing at all (e.g. wholly past
     * the envelope's end). Mean over the CLAMPED range (the covered span), matching the
     * truncation semantics: a bar extending past the captured envelope keeps its local level
     * rather than reading weaker just because the capture ended mid-bar. Cell conversion happens
     * once, locally, on this raw-signal read.
     */
    private fun meanEnvelopeMass(signals: StructureSignals, fromCell: Int, toCell: Int): Double? {
        val envelope = signals.energyEnvelope
        val count = envelope.size
        if (count <= 0 || fromCell < 0 || fromCell >= count) return null
        val end = min(toCell, count)
        if (end <= fromCell) return null
        var sum = 0.0
        for (cell in fromCell until end) sum += envelope[cell]
        return sum / (end - fromCell)
    }

    /** The first observed fitted beat within [tolerance] of [barLine] — the groove's strong beat
     * as the committed fit's lattice places it — or `null` when no observed onset sits there (the
     * anchor never drifts a whole beat off the committed grid). */
    private fun fittedBeatNear(beats: List<Long>, fit: GridFit, barLine: Double, tolerance: Double): Long? {
        var index = 0
        while (index < beats.size && beats[index] < barLine - tolerance) index++
        while (index < beats.size) {
            val beat = beats[index]
            if (beat > barLine + tolerance) return null
            if (isOnFit(beat, fit, tolerance)) return beat
            index++
        }
        return null
    }

    /**
     * The fraction of beats at/after [anchor] landing within [tolerance] of `anchor + k·interval`.
     * Beats before the anchor (the Off-Grid Intro) are NOT extrapolated backwards onto the grid
     * (code review 2026-10-19) — only beats from the steady region forward count.
     */
    private fun onGridFraction(beats: List<Long>, anchor: Long, interval: Double, tolerance: Double): Float {
        if (interval <= 0.0 || beats.isEmpty()) return 0f
        var onGrid = 0
        var considered = 0
        for (beat in beats) {
            if (beat < anchor) continue
            considered++
            val k = round((beat - anchor) / interval)
            if (abs(beat - (anchor + k * interval)) <= tolerance) onGrid++
        }
        return if (considered == 0) 0f else onGrid.toFloat() / considered
    }

    private fun lowConfidence(startFrame: Long, intervalFrames: Long): BeatGridDoc =
        BeatGridDoc(startFrame, intervalFrames, confidence = 0f, source = BeatGridDoc.GridSource.LOW_CONFIDENCE)

    /** Deterministic comparison slack for the support/distance tie-breaks (never a tuned threshold). */
    private const val SUPPORT_EPSILON = 1e-9
}

/** The groove scan's internal outcome + its evidence trace in one value (see [GrooveScanTrace]). */
private data class GrooveScan(val anchor: Long?, val trace: GrooveScanTrace)

/**
 * CAP-1 (2026-11-10, audit-only diagnostics): one scanned candidate bar's evidence row for the
 * groove-establishment anchor — the masses and gate outcomes [BeatGridDerivation] computed for it,
 * recorded inline (nothing re-derived for the trace). Never written to any store; opt-in
 * consumers (the CAP-1 audit probe) print it. Field meanings mirror the rule's own constants and
 * gate order — read together with `BeatGridDerivation`'s KDoc.
 */
data class GrooveCandidateBarDiag(
    /** The rule's candidate bar number k (1-based, `1 ≤ k ≤ GROOVE_SCAN_BARS`) — the same k the
     * KDoc's `steadyStart + k·4·interval` line uses. */
    val candidateIndex: Int,
    /** The candidate bar's downbeat line (`steadyStart + k·4·interval`), source-file frames. */
    val barLineFrame: Double,
    /** Mean envelope mass entering the bar (bar k−1's cells); `null` when unscannable (envelope end). */
    val enteringMass: Double?,
    /** Mean envelope mass within the bar (bar k's cells); non-`null` ⇒ scanned. */
    val withinMass: Double?,
    /** The within-mass gate: `within >= peak · GROOVE_MASS_FRACTION`. */
    val massQualified: Boolean,
    /** `|within − entering|` when both masses existed; `null` when the entering bar was unscannable. */
    val change: Double?,
    /** The level-change gate (both margins: entering-relative + noise floor). */
    val changeQualified: Boolean,
    /** The qualifying bar's snapped beat (`fittedBeatNear` at the bar line), when reached. */
    val snappedBeat: Long?,
)

/**
 * CAP-1 (2026-11-10, audit-only diagnostics): the full groove-established-anchor scan's evidence —
 * every candidate bar's masses/gates ([bars]), the scan's parameters, its peak/noise-floor basis
 * and its resolution. Produced only for the anchor-landing investigation via
 * [BeatGridDerivation.derive]'s opt-in [onScanTrace] callback; the derivation never reads it.
 * No store is aware of this type — evidence lands in the audit artifacts, not the sidecar.
 */
data class GrooveScanTrace(
    /** Where the steady region starts (the bar-0 basis), source-file frames. */
    val steadyStartFrame: Long,
    /** The fitted interval rounded to the stored grid's Long period. */
    val fittedIntervalFrames: Long,
    /** The fit's own (fractional) anchor the lattice was fitted against. */
    val fittedAnchorFrame: Double,
    /** The on-tolerance the scan snaps/verifies with (`INTERVAL_TOLERANCE_RATIO`·interval). */
    val toleranceFrames: Double,
    /** The mass gate's peak — scanned bars' within-side masses only (B13 basis). */
    val scanPeakMass: Double,
    /** The noise floor (`peak · GROOVE_NOISE_FRACTION`) the change margin must clear. */
    val noiseFloorMass: Double,
    /** One row per SCANNED candidate bar (in scan order; a short list = envelope ended). */
    val bars: List<GrooveCandidateBarDiag>,
    /** Non-`null` only when a qualifying bar snapped to [resolvedAnchor] (the rule's anchor). */
    val resolvedAnchor: Long?,
    /** The rule's candidate bar number k that anchored ([candidateIndex] convention), or `null`. */
    val resolvedCandidateBar: Int? = null,
    /** `groove-bar` when resolved by the scan; `no-qualifying-bar`/`unusable-envelope`/`poisoned-envelope`/`degenerate-parameters`/`no-mass` explain a `null` [resolvedAnchor] (the caller then applies the downbeat-snap/steady-start fallback). */
    val resolvedBy: String,
) {
    internal companion object {
        /** Early-exit traces carry no bar rows — the scan never ran. */
        fun earlyExit(
            steadyStart: Long,
            fittedIntervalFrames: Long,
            fittedAnchorFrame: Double,
            reason: String,
        ): GrooveScanTrace = GrooveScanTrace(
            steadyStartFrame = steadyStart,
            fittedIntervalFrames = fittedIntervalFrames,
            fittedAnchorFrame = fittedAnchorFrame,
            toleranceFrames = 0.0,
            scanPeakMass = 0.0,
            noiseFloorMass = 0.0,
            bars = emptyList(),
            resolvedAnchor = null,
            resolvedCandidateBar = null,
            resolvedBy = reason,
        )
    }
}
