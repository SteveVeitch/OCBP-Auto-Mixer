package com.ocbpautomixer.core.audio

/**
 * One deck's committed gain envelope segment (Story 3.4, Task 1): a linear gain ramp the render
 * side evaluates per frame, expressed in THAT DECK'S OWN audible-position timeline — the same
 * space discipline as [DeckSchedule.barTargetFrames]/[AudioEnginePort.audiblePositionFrames]
 * (Story 3.2's resolution #2). The control side correlates two decks' ramps; the ramps themselves
 * never need a shared timeline.
 *
 * **Render-side evaluation semantics** ([gainAt] is the canonical formula; the desktop engine
 * calls it directly and the Android native engine mirrors it in C++):
 * - `frame < startFrame`: identity ([IDENTITY_GAIN]) — before its fade begins an engaged deck is
 *   untouched (the incoming deck has not sounded yet anyway).
 * - `startFrame <= frame < endFrame`: linear interpolation from [startGain] to [endGain].
 * - `frame >= endFrame`: HOLD [endGain] — an outgoing deck must stay silent after its fade until
 *   the controller stops and revokes the ramp; holding (not reverting) is what makes that true.
 *
 * **Fail-closed construction guards:** [endFrame] must be strictly greater than [startFrame], and
 * both gains must be finite within `[0f, 1f]` (NaN fails the range check too) — an invalid ramp
 * can never reach the render path silently.
 *
 * Instances are never mutated after publish (Story 3.2's MixSchedule rule applies verbatim:
 * republishes swap whole snapshots through the lock-free atomic, AD-14).
 */
data class GainRamp(
    val startFrame: Long,
    val endFrame: Long,
    val startGain: Float,
    val endGain: Float,
) {
    init {
        require(endFrame > startFrame) {
            "GainRamp requires endFrame ($endFrame) > startFrame ($startFrame)"
        }
        require(startGain in 0f..1f) { "GainRamp startGain must be in [0f, 1f]: $startGain" }
        require(endGain in 0f..1f) { "GainRamp endGain must be in [0f, 1f]: $endGain" }
    }

    /** The canonical per-frame evaluation — see the class KDoc for the exact semantics. */
    fun gainAt(frame: Long): Float = when {
        frame < startFrame -> IDENTITY_GAIN
        frame >= endFrame -> endGain
        else -> {
            val t = (frame - startFrame).toDouble() / (endFrame - startFrame).toDouble()
            (startGain + t * (endGain - startGain)).toFloat()
        }
    }

    companion object {
        /** Gain applied outside/before a ramp — "this deck's level is not being automated right now". */
        const val IDENTITY_GAIN = 1f
    }
}
