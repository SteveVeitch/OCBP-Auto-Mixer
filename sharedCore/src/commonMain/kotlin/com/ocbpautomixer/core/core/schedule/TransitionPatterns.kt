package com.ocbpautomixer.core.core.schedule

import com.ocbpautomixer.core.audio.EqRamp
import com.ocbpautomixer.core.audio.GainRamp

/**
 * The classic single-phase crossfade: outgoing identity->silent over the whole window while the
 * incoming ramps silence->parity over the same window (the shape every pre-mix-patterns transition
 * used; [TransitionPlanner.planTransition]'s default so existing callers/tests are byte-identical).
 * Kept intentionally OUT of the [TransitionPatternRegistry]'s rotation — it is the deterministic
 * default, not a style the auto-DJ picks.
 */
object ClassicCrossfadePattern : TransitionPattern {
    override val id = "classic-crossfade"
    override val displayName = "Classic Crossfade"

    override fun buildPhases(startBoundaryFrame: Long, windowFrames: Long): List<TransitionPhase> {
        require(windowFrames > 0L) { "ClassicCrossfadePattern requires a positive window: $windowFrames" }
        return listOf(
            TransitionPhase(
                startFrame = startBoundaryFrame,
                outgoing = GainRamp(startBoundaryFrame, startBoundaryFrame + windowFrames, GainRamp.IDENTITY_GAIN, 0f),
                incoming = GainRamp(0L, windowFrames, 0f, GainRamp.IDENTITY_GAIN),
            ),
        )
    }
}

/**
 * Mix pattern 1 — "Ramp, hold, swap" (eased crossfade): the incoming track builds to [CROSS_GAIN]
 * (80%, phase 1} while the outgoing track HOLDS at identity (phase 2's "hold"), then the incoming
 * finishes to parity while the outgoing fades to silence. Both decks' EQ is untouched (stays
 * middle). Phases split the window 50/50 so the swap point sits at the midpoint, never mid-bar.
 */
object EasedCrossfadePattern : TransitionPattern {
    override val id = "eased-crossfade"
    override val displayName = "Ramp Hold Swap"

    /** The incoming deck's pre-swap gain target (FR-3.4's "incoming low -> near parity"). */
    const val CROSS_GAIN = 0.8f

    /** The window fraction the incoming spends reaching [CROSS_GAIN]; the outgoing hold spans the same half. */
    const val HOLD_FRACTION = 0.5f

    override fun buildPhases(startBoundaryFrame: Long, windowFrames: Long): List<TransitionPhase> {
        require(windowFrames >= 2L) { "EasedCrossfadePattern requires a window of at least 2 frames: $windowFrames" }
        val split = (windowFrames / 2).coerceIn(1L, windowFrames - 1L)
        val halfEnd = startBoundaryFrame + split
        return listOf(
            TransitionPhase(
                startFrame = startBoundaryFrame,
                outgoing = GainRamp(startBoundaryFrame, halfEnd, GainRamp.IDENTITY_GAIN, GainRamp.IDENTITY_GAIN),
                incoming = GainRamp(0L, split, 0f, CROSS_GAIN),
            ),
            TransitionPhase(
                startFrame = halfEnd,
                outgoing = GainRamp(halfEnd, startBoundaryFrame + windowFrames, GainRamp.IDENTITY_GAIN, 0f),
                incoming = GainRamp(split, windowFrames, CROSS_GAIN, GainRamp.IDENTITY_GAIN),
            ),
        )
    }
}

/**
 * Mix pattern 2 — "Bass Swap": the incoming track comes in with its low-end EQ at [BASS_CUT]
 * (40%) while its gain builds to [BASS_SWAP_CROSS_GAIN] (80%, phase 1}; the second half swaps the
 * bass: the incoming bass rises to middle as its gain finishes to parity, while the outgoing bass
 * falls to [BASS_CUT] as its gain fades to silence. Deliveries follow the owner's description
 * exactly: "set low end EQ to 40% and then ramp gain to 80%", then "as gain increases from 80% to
 * 100% the low-end EQ raises to middle", and the outgoing "reduces to 40% gradually whilst gain
 * reduces to 0%".
 */
object BassSwapPattern : TransitionPattern {
    override val id = "bass-swap"
    override val displayName = "Bass Swap"

    /** The incoming deck's low-end cut at the swap start = the outgoing deck's cut at the exit. */
    const val BASS_CUT = 0.4f

    /** Phase 1's incoming gain target, matching pattern 1's swap gain (near-parity at the swap). */
    const val BASS_SWAP_CROSS_GAIN = 0.8f

    /** The window fraction the bass stays cut while the incoming builds (same split as pattern 1). */
    const val HOLD_FRACTION = 0.5f

    override fun buildPhases(startBoundaryFrame: Long, windowFrames: Long): List<TransitionPhase> {
        require(windowFrames >= 2L) { "BassSwapPattern requires a window of at least 2 frames: $windowFrames" }
        val split = (windowFrames / 2).coerceIn(1L, windowFrames - 1L)
        val halfEnd = startBoundaryFrame + split
        val windowEnd = startBoundaryFrame + windowFrames
        return listOf(
            TransitionPhase(
                startFrame = startBoundaryFrame,
                outgoing = GainRamp(startBoundaryFrame, halfEnd, GainRamp.IDENTITY_GAIN, GainRamp.IDENTITY_GAIN),
                incoming = GainRamp(0L, split, 0f, BASS_SWAP_CROSS_GAIN),
                incomingEq = DeckEqAutomation(bass = EqRamp(0L, split, BASS_CUT, BASS_CUT)),
            ),
            TransitionPhase(
                startFrame = halfEnd,
                outgoing = GainRamp(halfEnd, windowEnd, GainRamp.IDENTITY_GAIN, 0f),
                outgoingEq = DeckEqAutomation(bass = EqRamp(halfEnd, windowEnd, EqRamp.MIDDLE_VALUE, BASS_CUT)),
                incoming = GainRamp(split, windowFrames, BASS_SWAP_CROSS_GAIN, GainRamp.IDENTITY_GAIN),
                incomingEq = DeckEqAutomation(bass = EqRamp(split, windowFrames, BASS_CUT, EqRamp.MIDDLE_VALUE)),
            ),
        )
    }
}