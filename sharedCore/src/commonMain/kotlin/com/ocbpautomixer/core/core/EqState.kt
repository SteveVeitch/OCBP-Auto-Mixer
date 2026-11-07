package com.ocbpautomixer.core.core

import kotlinx.serialization.Serializable

/**
 * Per-deck 3-band EQ state (Story 2.5 seed for Story 2.7's real EQ; AD-3's MixerState shape
 * requirement). `0.5f` is the flat/center placeholder convention — Story 2.7 may refine the exact
 * scale/curve, but the shape (three independent bands) is fixed here so later stories don't need
 * to reshape [DeckState].
 */
@Serializable
data class EqState(
    val bass: Float = 0.5f,
    val mid: Float = 0.5f,
    val treble: Float = 0.5f,
) {
    /** Returns a copy with [band]'s value replaced by [value] — keeps the "which band" branching in one place (Story 2.7). */
    fun with(band: EqBand, value: Float): EqState = when (band) {
        EqBand.BASS -> copy(bass = value)
        EqBand.MID -> copy(mid = value)
        EqBand.TREBLE -> copy(treble = value)
    }

    /** Story 7.4 (AD-34): [band]'s current value — the same branching as [with], read-side. */
    fun valueFor(band: EqBand): Float = when (band) {
        EqBand.BASS -> bass
        EqBand.MID -> mid
        EqBand.TREBLE -> treble
    }
}
