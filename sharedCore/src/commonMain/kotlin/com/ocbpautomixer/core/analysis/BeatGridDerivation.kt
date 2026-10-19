package com.ocbpautomixer.core.analysis

import kotlin.math.abs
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
 * - **Measured tempo** — the robust median of the plausible-band positive inter-beat intervals from
 *   [StructureSignals.beatPositions] becomes [BeatGridDoc.intervalFrames]. An input with fewer than
 *   [MIN_BEATS] usable beats, or with no interval in the plausible tempo band, is not derivable and
 *   returns the marked low-confidence result (`intervalFrames = 0`).
 * - **BPM agreement (code review 2026-10-19, owner decision)** — the measured interval is raw onset
 *   spacing, which can lock onto a subdivision (≈2×) or a half-time pulse (≈½×). When a reference
 *   [expectedBpm] is supplied and the implied tempo disagrees with it beyond
 *   [BPM_AGREEMENT_TOLERANCE_RATIO], the grid is flagged through the confidence path
 *   (`LOW_CONFIDENCE`), never committed as `MEASURED` — so the row keeps its MVP BPM-downsampled
 *   grid. The interval is never clamped into the BPM range. No reference BPM ⇒ the gate is inert.
 * - **True Downbeat anchor (AC-2)** — [BeatGridDoc.startFrame] is the **first beat of the steady
 *   grid**, preferring the earliest [StructureSignals.downbeatCandidates] entry that lies on that
 *   grid (the true Downbeat). A leading Off-Grid Intro (an aperiodic/ambient span or an uneven
 *   pickup) is skipped, so the anchor is never file position zero and never blindly
 *   `beatPositions.first()`. A capture with no run of [STEADY_RUN] steady intervals has no derivable
 *   grid and returns the marked low-confidence result.
 * - **Confidence** — [BeatGridDoc.confidence] is the fraction of beats at/after the anchor landing
 *   within [INTERVAL_TOLERANCE_RATIO]·interval of the fitted grid (beats before the anchor are not
 *   extrapolated backwards onto it); at/above [MIN_CONFIDENCE] the result is
 *   [BeatGridDoc.GridSource.MEASURED], otherwise [BeatGridDoc.GridSource.LOW_CONFIDENCE].
 *
 * Scope: derivation only. The measured grid is applied to the row by the resolver
 * (`TrackAnalysisResolver.detectAndPersist`); this object never touches persistence, the tag, or the
 * audio-facing snapshot.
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
     * Derives a [BeatGridDoc] from [signals], optionally checked against a reference [expectedBpm].
     * Never throws; a degenerate/undersized input — or a measured interval that disagrees with
     * [expectedBpm] — returns the marked low-confidence result (`startFrame = 0`,
     * `intervalFrames = 0`, `confidence = 0f`).
     */
    fun derive(signals: StructureSignals, expectedBpm: Float? = null): BeatGridDoc {
        val sampleRate = signals.sampleRate
        val beats = signals.beatPositions.filter { it >= 0L }.sorted()
        if (sampleRate <= 0 || beats.size < MIN_BEATS) return lowConfidence(0L, 0L)
        val interval = measureInterval(beats, sampleRate) ?: return lowConfidence(0L, 0L)
        if (!agreesWithExpectedBpm(interval, sampleRate, expectedBpm)) return lowConfidence(0L, 0L)
        val tolerance = maxOf(1L, round(interval * INTERVAL_TOLERANCE_RATIO).toLong())
        // AC-2: the anchor is the first beat of the STEADY region. A capture with no run of steady
        // intervals has no derivable grid — marked, never anchored at `beats.first()` (review 2026-10-19).
        val steadyStart = firstSteadyBeat(beats, interval, tolerance) ?: return lowConfidence(0L, 0L)
        // Downbeat preference: snap the anchor to the earliest Downbeat/anchor candidate on the
        // steady grid (the true Downbeat); keep the steady region's start when none fits.
        val startFrame = firstDownbeatOnGrid(signals.downbeatCandidates, steadyStart, interval, tolerance)
            ?: steadyStart
        val confidence = onGridFraction(beats, startFrame, interval, tolerance)
        return if (confidence >= MIN_CONFIDENCE) {
            BeatGridDoc(startFrame, interval, confidence, BeatGridDoc.GridSource.MEASURED)
        } else {
            BeatGridDoc(startFrame, interval, confidence, BeatGridDoc.GridSource.LOW_CONFIDENCE)
        }
    }

    /**
     * Whether the measured [intervalFrames]'s implied tempo agrees with [expectedBpm] within
     * [BPM_AGREEMENT_TOLERANCE_RATIO]. `true` when no usable reference is given, so the gate is
     * inert for callers that pass no BPM.
     */
    private fun agreesWithExpectedBpm(intervalFrames: Long, sampleRate: Int, expectedBpm: Float?): Boolean {
        if (expectedBpm == null || !expectedBpm.isFinite() || expectedBpm <= 0f) return true
        if (intervalFrames <= 0L) return false
        val impliedBpm = 60.0 * sampleRate / intervalFrames
        return abs(impliedBpm - expectedBpm) <= expectedBpm * BPM_AGREEMENT_TOLERANCE_RATIO
    }

    /** Robust measured interval: the median of the plausible-band positive consecutive-beat diffs. */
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
     * The first beat of the steady region: the earliest beat whose next [STEADY_RUN] intervals all
     * fit [interval] within [tolerance]. `null` when no such run exists (a wholly uneven capture).
     */
    private fun firstSteadyBeat(beats: List<Long>, interval: Long, tolerance: Long): Long? {
        if (beats.size < STEADY_RUN + 1) return null
        for (i in 0..beats.size - STEADY_RUN - 1) {
            var steady = true
            for (k in 0 until STEADY_RUN) {
                val diff = beats[i + k + 1] - beats[i + k]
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
     * caller keeps the steady region's start.
     */
    private fun firstDownbeatOnGrid(
        candidates: List<Long>,
        steadyStart: Long,
        interval: Long,
        tolerance: Long,
    ): Long? {
        if (interval <= 0L) return null
        var best: Long? = null
        for (candidate in candidates) {
            if (candidate < steadyStart) continue
            val k = round((candidate - steadyStart).toDouble() / interval).toLong()
            if (abs(candidate - (steadyStart + k * interval)) <= tolerance) {
                if (best == null || candidate < best) best = candidate
            }
        }
        return best
    }

    /**
     * The fraction of beats at/after [anchor] landing within [tolerance] of `anchor + k·interval`.
     * Beats before the anchor (the Off-Grid Intro) are NOT extrapolated backwards onto the grid
     * (code review 2026-10-19) — only beats from the steady region forward count.
     */
    private fun onGridFraction(beats: List<Long>, anchor: Long, interval: Long, tolerance: Long): Float {
        if (interval <= 0L || beats.isEmpty()) return 0f
        var onGrid = 0
        var considered = 0
        for (beat in beats) {
            if (beat < anchor) continue
            considered++
            val k = round((beat - anchor).toDouble() / interval).toLong()
            val nearest = anchor + k * interval
            if (abs(beat - nearest) <= tolerance) onGrid++
        }
        return if (considered == 0) 0f else onGrid.toFloat() / considered
    }

    private fun lowConfidence(startFrame: Long, intervalFrames: Long): BeatGridDoc =
        BeatGridDoc(startFrame, intervalFrames, confidence = 0f, source = BeatGridDoc.GridSource.LOW_CONFIDENCE)
}
