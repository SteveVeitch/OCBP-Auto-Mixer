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
 * **Start-boundary selection (FR-3.4):** prefer the first boundary at least [MIN_LEAD_BARS]
 * effective bars ahead of `playingAudibleNow` whose full window still completes before the track
 * runs out ("complete ahead of the coda", FR-3.2). Because the window length is fixed, if the
 * first lead-honoring boundary overruns then EVERY later one does too — so failure degrades to the
 * FIRST boundary at or after `playingAudibleNow` regardless of lead/coda (AD-7's least-bad spirit:
 * an ASAP start beats no transition, and the overrun is disclosed upstream via the status-message
 * lane). Fail-closed nulls: non-positive mix window/runway, degenerate grid or tempo.
 */
object TransitionPlanner {

    /** How many effective bars ahead of "now" a transition must be armed before it may start. */
    const val MIN_LEAD_BARS = 1

    fun planTransition(
        playingGrid: BeatGrid,
        playingTempo: Float,
        playingAudibleNow: Long,
        playingRemainingAudibleFrames: Long,
        mixWindowBars: Int,
    ): TransitionPlan? {
        if (mixWindowBars <= 0 || playingRemainingAudibleFrames <= 0L) return null

        // Degenerate grid/tempo fails closed exactly like nextBarBoundaries does.
        val candidates = BarPhaseMath.nextBarBoundaries(
            playingGrid, playingTempo, fromFrameInclusive = playingAudibleNow,
            count = MIN_LEAD_BARS + mixWindowBars + 1,
        )
        if (candidates.size < MIN_LEAD_BARS + 1) return null
        val codaLimit = saturatingAdd(playingAudibleNow, playingRemainingAudibleFrames)

        // First lead-honoring boundary. Proof of index: boundaries are spaced one effective bar
        // apart with b0 >= audibleNow and b0 - audibleNow < bar (b0 is the FIRST boundary at or
        // after now), so for i >= MIN_LEAD_BARS, b_i - now >= MIN_LEAD_BARS bars, while
        // b_{i-1} - now < MIN_LEAD_BARS bars — index MIN_LEAD_BARS is exactly the first qualifier.
        val preferredStart = candidates[MIN_LEAD_BARS]
        val preferredWindow = windowSpanAt(playingGrid, playingTempo, mixWindowBars, preferredStart)
        if (preferredWindow != null && saturatingAdd(preferredStart, preferredWindow) <= codaLimit) {
            return buildPlan(preferredStart, preferredWindow)
        }

        // Degrade: earliest possible start, even if it breaks lead/coda constraints.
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
