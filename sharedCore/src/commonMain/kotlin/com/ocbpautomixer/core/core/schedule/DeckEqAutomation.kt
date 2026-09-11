package com.ocbpautomixer.core.core.schedule

import com.ocbpautomixer.core.audio.EqRamp
import com.ocbpautomixer.core.core.EqBand
import kotlinx.serialization.Serializable

/**
 * A mix pattern's EQ-automation overlay for ONE deck during a transition (mix-pattern EQ lanes).
 * Holds an optional per-band [EqRamp]; bands with no ramp are left alone (stay at whatever the
 * deck currently has). The ramps live in the owning deck's OWN audible-position timeline — the
 * same space discipline as [com.ocbpautomixer.core.audio.GainRamp] — and their values are
 * [com.ocbpautomixer.core.core.EqState] band values (`0.5f` = middle, see [EqRamp.MIDDLE_VALUE]).
 *
 * A non-null automation must contain at least one band ramp — an empty `DeckEqAutomation()` is
 * rejected at construction so `null` remains the unambiguous "no EQ automation in this phase"
 * signal.
 */
@Serializable
data class DeckEqAutomation(
    val bass: EqRamp? = null,
    val mid: EqRamp? = null,
    val treble: EqRamp? = null,
) {
    init {
        require(bass != null || mid != null || treble != null) {
            "DeckEqAutomation requires at least one band ramp (null signals 'no EQ automation')"
        }
    }

    /** The ramp driving [band], or null when this automation leaves that band alone. */
    fun rampFor(band: EqBand): EqRamp? = when (band) {
        EqBand.BASS -> bass
        EqBand.MID -> mid
        EqBand.TREBLE -> treble
    }

    /**
     * A copy of this automation shifted [offsetFrames] LATER in the owning deck's audible space —
     * the EQ twin of `GainRamp.shiftedBy`, applied by the controller to the INCOMING deck's
     * automation for a phase-rolled transition (the deck starts pre-roll frames before the
     * boundary, so its curves must span `[preRoll, preRoll + window)` to match the gain ramps and
     * the glide bounds exactly). Returns `this` for offset <= 0, like [EqRamp.shiftedBy].
     */
    fun shiftedBy(offsetFrames: Long): DeckEqAutomation = DeckEqAutomation(
        bass = bass?.shiftedBy(offsetFrames),
        mid = mid?.shiftedBy(offsetFrames),
        treble = treble?.shiftedBy(offsetFrames),
    )
}