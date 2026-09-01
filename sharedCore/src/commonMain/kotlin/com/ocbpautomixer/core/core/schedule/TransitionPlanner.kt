package com.ocbpautomixer.core.core.schedule

import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.audio.GainRamp

/**
 * One committed transition's pure plan (Story 3.4, Task 1): where the fade starts on the PLAYING
 * deck and how both decks' gains move.
 *
 * @param outgoing ramp in the PLAYING deck's audible-position space: identity at
 *   [TransitionPlan.startBoundaryFrame] -> silent at its end (the controller stops that deck at
 *   the boundary after the ramp completes).
 * @param incoming ramp in the INCOMING deck's OWN audible-position space, counted from frame 0
 *   (it has not sounded yet — its position starts moving only when the controller starts it at
 *   [startBoundaryFrame]): silence -> parity over the same window length. The two ramps live in
 *   different spaces BY DESIGN (see [GainRamp]'s KDoc); correlating them is control-side work,
 *   never a shared timeline.
 * @param startBoundaryFrame bar boundary (playing deck's audible space) at which the transition
 *   begins — also the frame the incoming deck is started.
 */
data class TransitionPlan(
    val outgoing: GainRamp,
    val incoming: GainRamp,
    val startBoundaryFrame: Long,
)

/**
 * Story 3.4, Task 1 — pure transition planning over a [BeatGrid] + committed tempo. Zero platform
 * dependencies (`commonMain`-pure, AD-18), zero state, no clock/IO — plain arithmetic only, in the
 * exact style of [BarPhaseMath].
 *
 * **Single-lane discipline:** ALL bar-boundary derivation goes through [BarPhaseMath] — this
 * planner never multiplies intervals by hand; window lengths are measured as
 * `boundaries.last() - boundaries.first()` over `mixWindowBars + 1` consecutive boundaries
 * anchored AT the chosen start, so the window can never disagree with the schedule publisher's
 * math (the same rounding lane, AD-20 frames-on-the-master-clock).
 *
 * **Start-boundary selection (FR-3.4, redesigned Story 3.8):** prefer the LATEST boundary at
 * least [MIN_LEAD_BARS] effective bars ahead of `playingAudibleNow` whose full window still
 * completes before the track runs out ("complete ahead of the coda", FR-3.2) — maximizing how
 * much of the CURRENTLY PLAYING track plays before mixing out. (Story 3.4's original design
 * preferred the EARLIEST such boundary; Story 3.8 found this cut every track to ~10-20s, because
 * the auto-DJ loop re-triggers a pick the instant a deck goes solo, so "earliest viable" always
 * landed near the track's own beginning — see `3-8-transition-pacing-and-track-runtime.md`'s
 * root-cause analysis.) Because the window length is fixed, if the LATEST candidate within the
 * generated range overruns the coda, walking backward toward earlier candidates is exactly how the
 * search finds the true latest-fitting one. Degrades to the FIRST boundary at or after
 * `playingAudibleNow` when NO candidate satisfies both lead and coda constraints (AD-7's
 * least-bad spirit: an ASAP start beats no transition; unchanged from Story 3.4). Fail-closed
 * nulls: non-positive mix window/runway, degenerate grid or tempo.
 */
object TransitionPlanner {

    /** How many effective bars ahead of "now" a transition must be armed before it may start —
     *  a LOWER BOUND during the latest-viable search (Story 3.8), not directly "the" chosen offset. */
    const val MIN_LEAD_BARS = 1

    /**
     * Story 3.8 (AC-4): safety cap on how many bar-boundary candidates a single [planTransition]
     * call will ever generate/scan. Generous headroom for any realistic track: even a slow 60 BPM
     * 4/4 track (4s/bar) covers ~133 minutes at this cap; realistic tracks are 2-10 minutes (tens
     * to a few hundred bars). Prevents an unbounded allocation if a mis-analyzed grid/tempo ever
     * produced a degenerate tiny bar length.
     */
    private const val MAX_CANDIDATE_BARS = 2000

    fun planTransition(
        playingGrid: BeatGrid,
        playingTempo: Float,
        playingAudibleNow: Long,
        playingRemainingAudibleFrames: Long,
        mixWindowBars: Int,
    ): TransitionPlan? {
        if (mixWindowBars <= 0 || playingRemainingAudibleFrames <= 0L) return null

        // Degenerate grid/tempo fails closed exactly like nextBarBoundaries does.
        val beatInterval = BarPhaseMath.effectiveBeatIntervalFrames(playingGrid, playingTempo)
        if (beatInterval <= 0L || beatInterval > Long.MAX_VALUE / BarPhaseMath.BEATS_PER_BAR) return null
        val barFrames = beatInterval * BarPhaseMath.BEATS_PER_BAR

        val codaLimit = saturatingAdd(playingAudibleNow, playingRemainingAudibleFrames)
        // Story 3.8: generate enough candidates to reach the coda (not just MIN_LEAD_BARS +
        // mixWindowBars + 1 as before) so the LATEST viable boundary can actually be found, capped
        // defensively at MAX_CANDIDATE_BARS.
        // Long arithmetic throughout: remainingBars can legally reach Int.MAX_VALUE-scale, where
        // `+ mixWindowBars` in Int would wrap negative and coerceIn collapse the range to 2 - the
        // exact opposite of this cap's fail-closed intent (review patch, Story 3.8).
        val remainingBars = (playingRemainingAudibleFrames / barFrames).coerceAtMost(Int.MAX_VALUE.toLong())
        val candidateCount = (remainingBars + mixWindowBars + 4L).coerceIn(MIN_LEAD_BARS + 1L, MAX_CANDIDATE_BARS.toLong()).toInt()

        val candidates = BarPhaseMath.nextBarBoundaries(
            playingGrid, playingTempo, fromFrameInclusive = playingAudibleNow,
            count = candidateCount,
        )
        if (candidates.size < MIN_LEAD_BARS + 1) return null

        // Story 3.8: scan from the LATEST candidate backward for the first (= latest) one whose
        // full window still completes before the coda, without violating the lead constraint
        // (index < MIN_LEAD_BARS can never satisfy it - same proof-of-index the original
        // earliest-viable logic relied on: boundaries are one effective bar apart with
        // candidates[0] the first at/after `now`, so index MIN_LEAD_BARS is exactly the first
        // lead-qualifying one).
        for (i in candidates.indices.reversed()) {
            if (i < MIN_LEAD_BARS) break
            val start = candidates[i]
            val window = windowSpanAt(playingGrid, playingTempo, mixWindowBars, start) ?: continue
            if (saturatingAdd(start, window) <= codaLimit) {
                return buildPlan(start, window)
            }
        }

        // Degrade: earliest possible start, even if it breaks lead/coda constraints (AD-7,
        // unchanged from Story 3.4).
        val degradedStart = candidates.first()
        val degradedWindow = windowSpanAt(playingGrid, playingTempo, mixWindowBars, degradedStart) ?: return null
        return buildPlan(degradedStart, degradedWindow)
    }

    /**
     * The full-window span measured through [BarPhaseMath] itself: `mixWindowBars + 1` consecutive
     * boundaries anchored AT [boundary], last minus first (= exactly `mixWindowBars` effective
     * bars, whatever rounding did to each individual beat interval).
     */
    private fun windowSpanAt(grid: BeatGrid, tempo: Float, mixWindowBars: Int, boundary: Long): Long? =
        BarPhaseMath.nextBarBoundaries(grid, tempo, fromFrameInclusive = boundary, count = mixWindowBars + 1)
            .takeIf { it.size == mixWindowBars + 1 }
            ?.let { it.last() - it.first() }

    private fun buildPlan(startBoundaryFrame: Long, windowFrames: Long): TransitionPlan = TransitionPlan(
        outgoing = GainRamp(
            startFrame = startBoundaryFrame,
            endFrame = saturatingAdd(startBoundaryFrame, windowFrames),
            startGain = GainRamp.IDENTITY_GAIN,
            endGain = 0f,
        ),
        incoming = GainRamp(
            startFrame = 0L,
            endFrame = windowFrames,
            startGain = 0f,
            endGain = GainRamp.IDENTITY_GAIN,
        ),
        startBoundaryFrame = startBoundaryFrame,
    )

    /** Long addition that saturates at [Long.MAX_VALUE] instead of wrapping negative on overflow. */
    private fun saturatingAdd(a: Long, b: Long): Long {
        val result = a + b
        return if (b > 0 && result < a) Long.MAX_VALUE else result
    }
}
