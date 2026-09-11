package com.ocbpautomixer.core.audio

import kotlinx.serialization.Serializable

/**
 * A single-band EQ automation ramp for one deck (mix-pattern EQ lanes): a linear move of one
 * [com.ocbpautomixer.core.core.EqState] band value expressed in THAT DECK'S OWN audible-position
 * timeline — the same space discipline as [GainRamp]/[AudioEnginePort.audiblePositionFrames].
 * `0.5f` is the flat/middle convention ([com.ocbpautomixer.core.core.EqState]); a value below
 * `0.5f` is a cut above *0.5f* is a boost.
 *
 * **Evaluation semantics** ([valueAt] is the canonical formula, mirroring [GainRamp.gainAt]):
 * - `frame < startFrame`: HOLD [startValue].
 * - `startFrame <= frame < endFrame`: linear interpolation from [startValue] to [endValue].
 * - `frame >= endFrame`: HOLD [endValue].
 *
 * **Fail-closed construction guards (mirror [GainRamp])**: [endFrame] must be strictly greater
 * than [startFrame], and both values must be finite within `[0f, 1f]` (NaN fails the range check
 * too) — an invalid ramp can never reach an automation writer silently.
 *
 * Unlike [GainRamp] this is NOT yet a render-snapshot primitive: mix-pattern EQ automation is
 * driven by the controller through the command pipeline ([Command.DeckEqChanged] with
 * `isUserInitiated = false`, so AD-4's true-state / automation-glow contract holds). The ramp is
 * the *curve*; the controller paces it. If render-side per-frame EQ automation lands later, this
 * type is already in the correct frame space to ride it.
 */
@Serializable
data class EqRamp(
    val startFrame: Long,
    val endFrame: Long,
    val startValue: Float,
    val endValue: Float,
) {
    init {
        require(endFrame > startFrame) {
            "EqRamp requires endFrame ($endFrame) > startFrame ($startFrame)"
        }
        require(startValue in 0f..1f) { "EqRamp startValue must be in [0f, 1f]: $startValue" }
        require(endValue in 0f..1f) { "EqRamp endValue must be in [0f, 1f]: $endValue" }
    }

    /** The canonical per-frame evaluation — see the class KDoc for the exact semantics. */
    fun valueAt(frame: Long): Float = when {
        frame < startFrame -> startValue
        frame >= endFrame -> endValue
        else -> {
            val t = (frame - startFrame).toDouble() / (endFrame - startFrame).toDouble()
            (startValue + t * (endValue - startValue)).toFloat()
        }
    }

    /**
     * A copy of this ramp shifted [offsetFrames] LATER in its own timeline (>= 0) — the EQ twin of
     * [GainRamp.shiftedBy], used for the same phase-rolled incoming deck whose EQ curve must span
     * `[offsetFrames, offsetFrames + window)` in incoming-deck frame space. Returns `this` for
     * offset <= 0; invariance-preserving (`endFrame > startFrame` still holds).
     */
    fun shiftedBy(offsetFrames: Long): EqRamp =
        if (offsetFrames <= 0L) this else EqRamp(startFrame + offsetFrames, endFrame + offsetFrames, startValue, endValue)

    companion object {
        /** The middle/flat value every EQ automation lane targets on mix-pattern completion. */
        const val MIDDLE_VALUE = 0.5f
    }
}