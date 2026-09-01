package com.ocbpautomixer.core.audio

import com.ocbpautomixer.core.core.EqState

/** Story 2.19: one deck's three computed band coefficients, ready to publish through
 *  [RenderSnapshot.eqCoefficients]. */
data class DeckEqCoefficients(
    val bass: BiquadCoefficients,
    val mid: BiquadCoefficients,
    val treble: BiquadCoefficients,
) {
    companion object {
        /** Flat EQ - the canonical pass-through constant, every band at [BiquadCoefficients.IDENTITY].
         *  This is the render side's default for a deck absent from [RenderSnapshot.eqCoefficients],
         *  matching the same "absent = identity" convention as [RenderSnapshot.tempos]/
         *  [RenderSnapshot.envelopes]/[RenderSnapshot.crossfaderGains]. A COMPUTED 0 dB flat EQ
         *  ([EqCurve.coefficientsFor] at `0.5f`) stores a DIFFERENT pole/zero-cancel form of the
         *  same pass-through — equal as a transfer function, never equal by `==` (review patch,
         *  Story 2.19, BH-5). */
        val IDENTITY = DeckEqCoefficients(BiquadCoefficients.IDENTITY, BiquadCoefficients.IDENTITY, BiquadCoefficients.IDENTITY)
    }
}

/**
 * Story 2.19: maps a deck's user-facing [EqState] (`0f..1f` per band, `0.5f` = flat) onto real
 * [BiquadCoefficients] via the pinned filter design (`2-19-real-eq-dsp.md`'s "build spike" - a
 * cascaded low-shelf/peaking/high-shelf chain, RBJ Cookbook formulas). The exact corner/center
 * frequencies, Q/shelf-slope, and dB range below are a considered starting point, not a
 * mathematical necessity - a future listening pass may retune them without touching [Biquad]'s
 * formulas themselves.
 */
object EqCurve {
    private const val BASS_FREQ_HZ = 200f
    private const val MID_FREQ_HZ = 1000f
    private const val TREBLE_FREQ_HZ = 5000f
    private const val MID_Q = 0.7f
    private const val SHELF_SLOPE = 1f
    private const val MAX_BOOST_DB = 12f
    private const val MAX_CUT_DB = 26f

    /** `value` in `0f..1f`, `0.5f` = flat (`0dB`). `>= 0.5f` maps linearly to `[0, +12dB]`;
     *  `< 0.5f` maps linearly to `[-26dB, 0]` - an intentionally asymmetric, "isolator-style" deep
     *  cut range (common in DnB/EDM mixing) paired with a more modest boost range. */
    fun gainDbFor(value: Float): Float {
        val v = value.coerceIn(0f, 1f)
        return if (v >= 0.5f) (v - 0.5f) * 2f * MAX_BOOST_DB else (v - 0.5f) * 2f * MAX_CUT_DB
    }

    fun coefficientsFor(eq: EqState, sampleRateHz: Int): DeckEqCoefficients = DeckEqCoefficients(
        bass = Biquad.lowShelf(sampleRateHz, BASS_FREQ_HZ, gainDbFor(eq.bass), SHELF_SLOPE),
        mid = Biquad.peaking(sampleRateHz, MID_FREQ_HZ, gainDbFor(eq.mid), MID_Q),
        treble = Biquad.highShelf(sampleRateHz, TREBLE_FREQ_HZ, gainDbFor(eq.treble), SHELF_SLOPE),
    )
}
