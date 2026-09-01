package com.ocbpautomixer.core.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Story 2.19: the RBJ Audio EQ Cookbook biquad coefficient formulas + the Direct-Form-I state
 * machine that evaluates them. See [Biquad]'s own KDoc for the exact formulas and rationale.
 */
class BiquadTest {

    private val sampleRate = 48_000

    // --- AC-3: the exact-identity-at-0dB algebraic invariant - the cheapest, strongest proof
    // available that the formulas were ported correctly (a transposed sign or swapped b/a term
    // would break this exactly, not approximately).
    //
    // The correct invariant is `b0 == 1f && b1 == a1 && b2 == a2` (numerator polynomial EQUALS
    // denominator polynomial - H(z) = 1 for all z, a "redundant pole/zero cancellation" identity)
    // - NOT `b1 == 0f && b2 == 0f` (a much more restrictive, generally-false special case). Do
    // not "simplify" this assertion back to the wrong, stricter form - see BiquadState.process's
    // own KDoc-adjacent proof-by-induction for why b1==a1/b2==a2 is exactly as valid a pass-through
    // as the canonical (1,0,0,0,0) form, just expressed with nonzero pole/zero cancellation.
    //
    // WHY EQ == is safe here (review patch, Story 2.19, BH-6): b1/b2 and a1/a2 are each computed
    // by DIVIDING THE SAME DOUBLE expression by the same a0 then rounding to Float, so the two
    // sides round identically and the exact-equality assert is deterministic on the pinned
    // JVM/ART. If a future retune (Q/shelfSlope) breaks this, the test fails loudly BY DESIGN -
    // do not loosen it to a tolerance, fix the formula identity instead. ---

    @Test
    fun `low shelf at 0dB gain is an EXACT identity transfer function - b0 is 1, b1 equals a1, b2 equals a2`() {
        val c = Biquad.lowShelf(sampleRate, freqHz = 200f, gainDb = 0f, shelfSlope = 1f)
        assertEquals(1f, c.b0)
        assertEquals(c.a1, c.b1, "numerator/denominator z^-1 coefficients must be exactly equal, not merely both zero")
        assertEquals(c.a2, c.b2, "numerator/denominator z^-2 coefficients must be exactly equal, not merely both zero")
    }

    @Test
    fun `peaking at 0dB gain is an EXACT identity transfer function - b0 is 1, b1 equals a1, b2 equals a2`() {
        val c = Biquad.peaking(sampleRate, freqHz = 1000f, gainDb = 0f, q = 0.7f)
        assertEquals(1f, c.b0)
        assertEquals(c.a1, c.b1)
        assertEquals(c.a2, c.b2)
    }

    @Test
    fun `high shelf at 0dB gain is an EXACT identity transfer function - b0 is 1, b1 equals a1, b2 equals a2`() {
        val c = Biquad.highShelf(sampleRate, freqHz = 5000f, gainDb = 0f, shelfSlope = 1f)
        assertEquals(1f, c.b0)
        assertEquals(c.a1, c.b1)
        assertEquals(c.a2, c.b2)
    }

    @Test
    fun `a computed 0dB-gain filter is a genuine time-domain pass-through, proven by running it, not just inspecting coefficients`() {
        // BiquadState.process's own proof-by-induction: given zero initial history, b0=1 with
        // b1==a1 and b2==a2 produces y[n]==x[n] for every n IN EXACT REAL ARITHMETIC. Actual
        // Float recursion can drift by a few ULPs per step (b1*x[n-1] and a1*y[n-1] are each
        // separately rounded before subtracting, even though b1==a1 exactly) - a small tolerance
        // here is the expected, harmless cost of real floating-point recursion, not a bug; the
        // exact, tolerance-free proof lives in the coefficient-level tests above.
        listOf(
            Biquad.lowShelf(sampleRate, 200f, 0f, 1f),
            Biquad.peaking(sampleRate, 1000f, 0f, 0.7f),
            Biquad.highShelf(sampleRate, 5000f, 0f, 1f),
        ).forEach { coefficients ->
            val state = BiquadState()
            val input = floatArrayOf(0.9f, -0.4f, 0.1f, 0.0f, -0.9f, 0.5f, 0.3f, -0.2f)
            input.forEach { x ->
                val output = state.process(coefficients, x)
                assertTrue(abs(output - x) < 1e-4f, "0dB-gain filter must pass $x through essentially unchanged, got $output")
            }
        }
    }

    // --- BiquadState.process: the canonical IDENTITY constant must be a real, bit-exact
    // pass-through too (the simpler (1,0,0,0,0) representation, used as RenderSnapshot's
    // absent-entry default - distinct from the computed-0dB-gain coefficients above, which are
    // ALSO identity but via nonzero pole/zero cancellation rather than all-zero coefficients). ---

    // --- BiquadState.process: identity coefficients must be a real, bit-exact pass-through ---

    @Test
    fun `BiquadState process at identity coefficients returns the input unchanged`() {
        val state = BiquadState()
        listOf(0.5f, -0.3f, 1f, -1f, 0f, 0.123456f).forEach { input ->
            assertEquals(input, state.process(BiquadCoefficients.IDENTITY, input))
        }
    }

    @Test
    fun `BiquadState reset zeroes all history`() {
        val state = BiquadState()
        val boosted = Biquad.peaking(sampleRate, 1000f, gainDb = 12f, q = 0.7f)
        repeat(10) { state.process(boosted, sin(it.toDouble()).toFloat()) }

        state.reset()

        // After reset, identity coefficients must once again produce a bit-exact pass-through -
        // proof no stale history survived (a non-reset state would still show ringing/lag).
        assertEquals(0.42f, state.process(BiquadCoefficients.IDENTITY, 0.42f))
    }

    // --- AC-4: frequency-response gain measurement via sinusoidal steady-state analysis ---

    /** Runs [frequencyHz] through a FRESH filter for [seconds], discards the first
     *  [settleSamples] to let the IIR transient settle, and returns the observed gain in dB
     *  (20*log10(outputPeak/inputPeak)) over the remainder. */
    private fun measureGainDb(
        coefficients: BiquadCoefficients,
        frequencyHz: Double,
        seconds: Double = 0.05,
        settleSamples: Int = 200,
    ): Double {
        val state = BiquadState()
        val totalSamples = (sampleRate * seconds).toInt()
        val phaseIncrement = 2.0 * PI * frequencyHz / sampleRate
        var inputPeak = 0.0
        var outputPeak = 0.0
        for (i in 0 until totalSamples) {
            val input = sin(phaseIncrement * i).toFloat()
            val output = state.process(coefficients, input)
            if (i >= settleSamples) {
                if (abs(input.toDouble()) > inputPeak) inputPeak = abs(input.toDouble())
                if (abs(output.toDouble()) > outputPeak) outputPeak = abs(output.toDouble())
            }
        }
        return 20.0 * log10(outputPeak / inputPeak)
    }

    @Test
    fun `bass low shelf boosts well below its corner frequency and leaves treble untouched`() {
        val boost = Biquad.lowShelf(sampleRate, freqHz = 200f, gainDb = 12f, shelfSlope = 1f)
        val onBand = measureGainDb(boost, frequencyHz = 60.0)
        val offBand = measureGainDb(boost, frequencyHz = 5000.0)

        // Review patch (Story 2.19, AG-2): tighten from ">6dB" toward the +12dB nominal - the
        // story claims audible boost "within a few dB" of nominal, so pin both sides (+-3dB).
        assertTrue(onBand in 9.0..15.0, "60Hz through a +12dB bass shelf should sit near +12dB, was ${onBand}dB")
        assertTrue(abs(offBand) < 2.0, "5000Hz through a bass shelf should be near 0dB, was ${offBand}dB")
    }

    @Test
    fun `bass low shelf cuts well below its corner frequency`() {
        val cut = Biquad.lowShelf(sampleRate, freqHz = 200f, gainDb = -26f, shelfSlope = 1f)
        val onBand = measureGainDb(cut, frequencyHz = 60.0)

        // AG-2: -26dB nominal, assert +-3dB.
        assertTrue(onBand in -29.0..-23.0, "60Hz through a -26dB bass shelf should sit near -26dB, was ${onBand}dB")
    }

    @Test
    fun `mid peaking boosts at its center frequency and leaves distant frequencies untouched`() {
        val boost = Biquad.peaking(sampleRate, freqHz = 1000f, gainDb = 12f, q = 0.7f)
        val onBand = measureGainDb(boost, frequencyHz = 1000.0)
        val offBand = measureGainDb(boost, frequencyHz = 60.0)

        // AG-2: +12dB nominal, assert +-3dB.
        assertTrue(onBand in 9.0..15.0, "1000Hz through a +12dB mid peak should sit near +12dB, was ${onBand}dB")
        assertTrue(abs(offBand) < 2.0, "60Hz through a mid peak should be near 0dB, was ${offBand}dB")
    }

    @Test
    fun `treble high shelf boosts well above its corner frequency and leaves bass untouched`() {
        val boost = Biquad.highShelf(sampleRate, freqHz = 5000f, gainDb = 12f, shelfSlope = 1f)
        val onBand = measureGainDb(boost, frequencyHz = 10_000.0)
        val offBand = measureGainDb(boost, frequencyHz = 200.0)

        // AG-2: +12dB nominal, assert +-3dB.
        assertTrue(onBand in 9.0..15.0, "10000Hz through a +12dB treble shelf should sit near +12dB, was ${onBand}dB")
        assertTrue(abs(offBand) < 2.0, "200Hz through a treble shelf should be near 0dB, was ${offBand}dB")
    }

    // --- Review patch (Story 2.19, AG-1): the cut direction must be proven on all three bands,
    // not just bass - mirror the bass-cut shape for mid and treble. ---

    @Test
    fun `mid peaking cuts at its center frequency`() {
        val cut = Biquad.peaking(sampleRate, freqHz = 1000f, gainDb = -26f, q = 0.7f)
        val onBand = measureGainDb(cut, frequencyHz = 1000.0)

        assertTrue(onBand in -29.0..-23.0, "1000Hz through a -26dB mid peak should sit near -26dB, was ${onBand}dB")
    }

    @Test
    fun `treble high shelf cuts well above its corner frequency`() {
        val cut = Biquad.highShelf(sampleRate, freqHz = 5000f, gainDb = -26f, shelfSlope = 1f)
        val onBand = measureGainDb(cut, frequencyHz = 10_000.0)

        assertTrue(onBand in -29.0..-23.0, "10000Hz through a -26dB treble shelf should sit near -26dB, was ${onBand}dB")
    }
}
