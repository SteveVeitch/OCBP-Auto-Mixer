package com.ocbpautomixer.core.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Story 2.19: one biquad filter's normalized coefficients (Direct-Form-I, `a0` already divided
 * out — a0 is implicitly `1`). [Biquad]'s factory functions compute these from a gain/frequency/Q
 * (or shelf-slope) triple; [BiquadState] evaluates the difference equation per sample against a
 * fixed set of these.
 *
 * Never mutated after construction — a fresh set is computed and published whenever the
 * underlying `EqState` changes (see [EqCurve]/`MixerController.publishEqCoefficients`), the same
 * "control computes, render reads a precomputed value" discipline [GainRamp]/[CrossfaderCurve]
 * already established.
 */
data class BiquadCoefficients(
    val b0: Float,
    val b1: Float,
    val b2: Float,
    val a1: Float,
    val a2: Float,
) {
    companion object {
        /** The exact transfer function `y[n] = x[n]` — a real, provable pass-through, not an
         *  approximation. Every one of [Biquad]'s factories returns exactly this at `gainDb = 0f`
         *  (see [BiquadTest][com.ocbpautomixer.core.audio.BiquadTest]'s identity-invariant tests). */
        val IDENTITY = BiquadCoefficients(b0 = 1f, b1 = 0f, b2 = 0f, a1 = 0f, a2 = 0f)
    }
}

/**
 * Story 2.19: per-channel Direct-Form-I filter memory (`x[n-1]`, `x[n-2]`, `y[n-1]`, `y[n-2]`).
 * Mutable, render-thread-only (mirrors `DesktopAudioEngine`'s existing `stretchBacklog`-style
 * per-deck scratch-state ownership — NEVER touched by the control thread, matching AD-14). One
 * instance per (deck, band, channel) — 3 bands × 2 channels × however many decks the engine owns.
 *
 * [reset] zeroes all history (Story 2.19 AC-6: called on `clearDecodedTrackSource` so a filter's
 * memory never bleeds from one loaded track into the next).
 */
class BiquadState {
    private var x1 = 0f
    private var x2 = 0f
    private var y1 = 0f
    private var y2 = 0f

    /** Direct-Form-I: `y[n] = b0*x[n] + b1*x[n-1] + b2*x[n-2] - a1*y[n-1] - a2*y[n-2]`. The
     *  Android/C++ mirror (`OboeEngine.cpp`'s `applyBiquad`) implements this exact same equation -
     *  keep both in sync if this ever changes. */
    fun process(c: BiquadCoefficients, input: Float): Float {
        val output = c.b0 * input + c.b1 * x1 + c.b2 * x2 - c.a1 * y1 - c.a2 * y2
        x2 = x1
        x1 = input
        y2 = y1
        y1 = output
        return output
    }

    fun reset() {
        x1 = 0f
        x2 = 0f
        y1 = 0f
        y2 = 0f
    }
}

/**
 * Story 2.19: the RBJ (Robert Bristow-Johnson) Audio EQ Cookbook biquad coefficient formulas -
 * the canonical, widely-reproduced reference for exactly this filter family. `A = 10^(dBgain/40)`
 * is the standard peaking/shelving gain term; `w0 = 2*pi*f0/fs`. All three factories normalize by
 * `a0` before returning (so [BiquadCoefficients] never needs to carry `a0` - it is implicitly
 * `1`). At `gainDb = 0f` (`A = 1`), all three collapse to an EXACT pass-through — the canonical
 * constant [BiquadCoefficients.IDENTITY] or the pole/zero-cancel form (`b0 = 1, b1 == a1, b2 == a2`,
 * the values the formulas actually store). Equal as a transfer function, NOT as stored values —
 * never compare the two forms with `==` (review patch, Story 2.19, BH-5).
 * [BiquadTest][com.ocbpautomixer.core.audio.BiquadTest] checks the invariant directly.
 *
 * Coefficient computation happens ONCE per publish, on the control thread (never per-sample,
 * never in the render-side C++). Only the resulting 5 floats per band cross to the audio thread -
 * the Android/C++ side never needs `sqrt`/`cos`/`sin` for EQ at all, only [BiquadState]'s simple
 * difference equation mirrored in C++.
 */
object Biquad {
    fun peaking(sampleRateHz: Int, freqHz: Float, gainDb: Float, q: Float): BiquadCoefficients {
        val a = gainToA(gainDb)
        val w0 = angularFrequency(freqHz, sampleRateHz)
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 / (2.0 * q)

        val b0 = 1.0 + alpha * a
        val b1 = -2.0 * cosW0
        val b2 = 1.0 - alpha * a
        val a0 = 1.0 + alpha / a
        val a1 = -2.0 * cosW0
        val a2 = 1.0 - alpha / a
        return normalize(b0, b1, b2, a0, a1, a2)
    }

    fun lowShelf(sampleRateHz: Int, freqHz: Float, gainDb: Float, shelfSlope: Float): BiquadCoefficients {
        val a = gainToA(gainDb)
        val w0 = angularFrequency(freqHz, sampleRateHz)
        val cosW0 = cos(w0)
        val alpha = shelfAlpha(a, w0, shelfSlope)
        val sqrtATimes2Alpha = 2.0 * sqrt(a) * alpha

        val b0 = a * ((a + 1.0) - (a - 1.0) * cosW0 + sqrtATimes2Alpha)
        val b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0)
        val b2 = a * ((a + 1.0) - (a - 1.0) * cosW0 - sqrtATimes2Alpha)
        val a0 = (a + 1.0) + (a - 1.0) * cosW0 + sqrtATimes2Alpha
        val a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosW0)
        val a2 = (a + 1.0) + (a - 1.0) * cosW0 - sqrtATimes2Alpha
        return normalize(b0, b1, b2, a0, a1, a2)
    }

    fun highShelf(sampleRateHz: Int, freqHz: Float, gainDb: Float, shelfSlope: Float): BiquadCoefficients {
        val a = gainToA(gainDb)
        val w0 = angularFrequency(freqHz, sampleRateHz)
        val cosW0 = cos(w0)
        val alpha = shelfAlpha(a, w0, shelfSlope)
        val sqrtATimes2Alpha = 2.0 * sqrt(a) * alpha

        val b0 = a * ((a + 1.0) + (a - 1.0) * cosW0 + sqrtATimes2Alpha)
        val b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0)
        val b2 = a * ((a + 1.0) + (a - 1.0) * cosW0 - sqrtATimes2Alpha)
        val a0 = (a + 1.0) - (a - 1.0) * cosW0 + sqrtATimes2Alpha
        val a1 = 2.0 * ((a - 1.0) - (a + 1.0) * cosW0)
        val a2 = (a + 1.0) - (a - 1.0) * cosW0 - sqrtATimes2Alpha
        return normalize(b0, b1, b2, a0, a1, a2)
    }

    private fun gainToA(gainDb: Float): Double = 10.0.pow(gainDb / 40.0)

    private fun angularFrequency(freqHz: Float, sampleRateHz: Int): Double =
        2.0 * PI * freqHz / sampleRateHz

    private fun shelfAlpha(a: Double, w0: Double, shelfSlope: Float): Double =
        (sin(w0) / 2.0) * sqrt((a + 1.0 / a) * (1.0 / shelfSlope - 1.0) + 2.0)

    /** Divides every coefficient by [a0] (a0 becomes implicitly 1) and rounds to [Float] at the
     *  boundary - the one place double-precision intermediate math meets this codebase's
     *  Float-based audio pipeline. */
    private fun normalize(b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double): BiquadCoefficients =
        BiquadCoefficients(
            b0 = (b0 / a0).toFloat(),
            b1 = (b1 / a0).toFloat(),
            b2 = (b2 / a0).toFloat(),
            a1 = (a1 / a0).toFloat(),
            a2 = (a2 / a0).toFloat(),
        )
}
