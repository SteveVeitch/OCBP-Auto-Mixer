package com.ocbpautomixer.core.audio

import com.ocbpautomixer.core.analysis.BeatGrid
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Story 5.13 (AD-25): the pure jog rate-bend law. The law is the ONLY place the bend math exists
 * (single-lane discipline, same as [Biquad]/[BarPhaseMath]); the desktop engine calls it directly
 * and the Android C++ callback mirrors it. These tests pin the algebraic contract the engines rely
 * on: unity at the window's ends, a signed half-sine bump, an integral equal to the requested net
 * shift, and fail-closed identity everywhere else.
 *
 * Note on "the frame var": [JogBendMath.rateAt] is parameterized by a frame index; the ENGINES key
 * it on the deck's OUTPUT frames elapsed since onset (the memlog's "integrated against the deck's
 * audible output frames"), so over `durationFrames` output frames the integral of `(rate - 1)` is
 * exactly `netShiftFrames` - that identity is what these tests prove directly on the law.
 */
class JogBendMathTest {

    private fun assertClose(expected: Double, actual: Double, tolerance: Double = 1e-9) {
        assertTrue(abs(expected - actual) <= tolerance, "expected $expected but was $actual (tol $tolerance)")
    }

    // --- AC-1: unity at the window's ends, signed bump inside ---

    @Test
    fun `rate is exactly unity at the window start and at the (half-open) window end`() {
        val bend = JogBend(startFrame = 1_000L, durationFrames = 20_000L, netShiftFrames = 2_500L)

        assertEquals(1f, JogBendMath.rateAt(bend, 1_000L), "rate at s=0 must be exactly 1 (sin(0)=0)")
        assertEquals(1f, JogBendMath.rateAt(bend, 21_000L), "the end frame is outside the half-open window -> unity")
    }

    @Test
    fun `a forward bend bends the rate above unity in the window's first half`() {
        val bend = JogBend(startFrame = 0L, durationFrames = 20_000L, netShiftFrames = 2_500L)

        val peak = JogBendMath.rateAt(bend, 10_000L) // s = 0.5 -> sin(pi/2) = 1
        assertTrue(peak > 1f, "a positive net shift must raise the rate above 1 (got $peak)")
        // A = netShift*pi/(2*duration) = 2500*pi/40000 = 0.19635 -> rate(peak) = 1.19635
        assertClose(1.0 + 2_500.0 * Math.PI / (2.0 * 20_000.0), peak.toDouble(), 1e-5)
    }

    @Test
    fun `a backward bend bends the rate below unity in the window's first half`() {
        val bend = JogBend(startFrame = 0L, durationFrames = 20_000L, netShiftFrames = -2_500L)
        val peak = JogBendMath.rateAt(bend, 10_000L)
        assertTrue(peak < 1f, "a negative net shift must lower the rate below 1 (got $peak)")
    }

    // --- AC-1: the integral of (rate - 1) over the window equals the net shift ---

    @Test
    fun `the integral of (rate - 1) over the window equals the requested net shift`() {
        val duration = 20_000L
        val netShift = 2_500L
        val bend = JogBend(startFrame = 0L, durationFrames = duration, netShiftFrames = netShift)

        var sum = 0.0
        var f = 0L
        while (f < duration) {
            sum += (JogBendMath.rateAt(bend, bend.startFrame + f) - 1.0)
            f++
        }
        // Left-endpoint Riemann sum of a smooth half-sine: within a hair of the exact 2500.0.
        assertClose(netShift.toDouble(), sum, tolerance = 1.0)
    }

    @Test
    fun `a re-anchor never introduces a position step - the profile starts at unity`() {
        // The controller anchors a fresh bend at the deck's current audible position; because
        // sin(0) = 0 the rate at the new start is 1, so the tape read continues uninterrupted.
        val first = JogBend(startFrame = 4_000L, durationFrames = 10_000L, netShiftFrames = 1_250L)
        val reanchored = JogBend(startFrame = 9_000L, durationFrames = 10_000L, netShiftFrames = 1_250L)
        assertEquals(1f, JogBendMath.rateAt(first, first.startFrame))
        assertEquals(1f, JogBendMath.rateAt(reanchored, reanchored.startFrame))
    }

    // --- AC-7: expiry - a bend past its window evaluates as identity ---

    @Test
    fun `a bend at or past its window end evaluates as identity`() {
        val bend = JogBend(startFrame = 5_000L, durationFrames = 4_000L, netShiftFrames = 500L)
        assertTrue(JogBendMath.isActive(bend, 8_999L))
        assertEquals(false, JogBendMath.isActive(bend, 9_000L), "the window is half-open [start, start+duration)")
        assertEquals(1f, JogBendMath.rateAt(bend, 9_000L))
        assertEquals(1f, JogBendMath.rateAt(bend, 999_999L))
    }

    @Test
    fun `a frame before the window evaluates as identity`() {
        val bend = JogBend(startFrame = 5_000L, durationFrames = 4_000L, netShiftFrames = 500L)
        assertEquals(false, JogBendMath.isActive(bend, 4_999L))
        assertEquals(1f, JogBendMath.rateAt(bend, 4_999L))
    }

    // --- AC-5: fail-closed - no reference / degenerate input never bends or throws ---

    @Test
    fun `a zero net shift is identity everywhere`() {
        val bend = JogBend(startFrame = 0L, durationFrames = 10_000L, netShiftFrames = 0L)
        assertEquals(1f, JogBendMath.rateAt(bend, 5_000L))
    }

    @Test
    fun `a non-positive duration is rejected at construction (fail-closed)`() {
        assertFailsWith<IllegalArgumentException> {
            JogBend(startFrame = 0L, durationFrames = 0L, netShiftFrames = 100L)
        }
        assertFailsWith<IllegalArgumentException> {
            JogBend(startFrame = 0L, durationFrames = -1L, netShiftFrames = 100L)
        }
    }

    // --- beat-interval / magnitude derivation (AC-5 degradation path) ---

    @Test
    fun `beat interval uses the grid scaled by tempo when a grid is present`() {
        val grid = BeatGrid(startFrame = 0L, intervalFrames = 22_500L)
        assertEquals(22_500L, JogBendMath.beatIntervalFrames(tempo = 1f, bpm = 128f, grid = grid))
        // tempo 1.25 -> round(22500 / 1.25) = 18000
        assertEquals(18_000L, JogBendMath.beatIntervalFrames(tempo = 1.25f, bpm = 128f, grid = grid))
    }

    @Test
    fun `beat interval falls back to the BeatGrid-fromBpm lane scaled by tempo when only a BPM is present`() {
        val nominal = BeatGrid.fromBpm(128f, 48_000).intervalFrames
        // tempo 1: the nominal one-beat interval (the pre-patch behaviour, unchanged).
        assertEquals(nominal, JogBendMath.beatIntervalFrames(tempo = 1f, bpm = 128f, grid = null))
        // tempo != 1: the BPM fallback now rides the SAME 1/tempo audible-space division as the grid
        // lane (review patch, 5.13) - an unscaled fallback was a (t-1)/t-mis-scaled window/shift.
        assertEquals(nominal * 4L / 5L, JogBendMath.beatIntervalFrames(tempo = 1.25f, bpm = 128f, grid = null))
    }

    @Test
    fun `beat interval is zero when neither a grid nor a BPM is usable`() {
        assertEquals(0L, JogBendMath.beatIntervalFrames(tempo = 1f, bpm = null, grid = null))
        // A degenerate grid (interval 0) with no BPM is likewise unusable.
        assertEquals(0L, JogBendMath.beatIntervalFrames(tempo = 1f, bpm = null, grid = BeatGrid(startFrame = 0L, intervalFrames = 0L)))
    }

    @Test
    fun `net shift is one eighth of the beat interval`() {
        val grid = BeatGrid(startFrame = 0L, intervalFrames = 22_500L)
        assertEquals(22_500L / 8L, JogBendMath.netShiftForBeat(tempo = 1f, bpm = 128f, grid = grid))
    }

    @Test
    fun `net shift is zero when there is no reference at all`() {
        assertEquals(0L, JogBendMath.netShiftForBeat(tempo = 1f, bpm = null, grid = null))
    }

    // --- re-anchor carry: the unrealized remainder of a bend's net shift (review patch, 5.13) ---

    @Test
    fun `the unrealized remainder is the full net shift at or before the window start and zero at or past the end`() {
        val bend = JogBend(startFrame = 1_000L, durationFrames = 20_000L, netShiftFrames = 2_500L)
        assertEquals(2_500L, JogBendMath.unrealizedRemainder(bend, 1_000L), "s=0: nothing realized yet -> full carry")
        assertEquals(2_500L, JogBendMath.unrealizedRemainder(bend, 0L), "before the window: full carry")
        assertEquals(0L, JogBendMath.unrealizedRemainder(bend, 21_000L), "s=1: fully realized -> no carry")
        assertEquals(0L, JogBendMath.unrealizedRemainder(bend, 999_999L), "past the window: no carry")
    }

    @Test
    fun `the unrealized remainder is half the net shift at the window's midpoint`() {
        val bend = JogBend(startFrame = 0L, durationFrames = 20_000L, netShiftFrames = 2_500L)
        // realized = netShift*(1 - cos(pi*s))/2; at s=0.5 cos(pi/2)=0 -> realized = netShift/2, so
        // the unrealized remainder = netShift/2.
        assertEquals(1_250L, JogBendMath.unrealizedRemainder(bend, 10_000L))
    }

    @Test
    fun `the unrealized remainder carries a negative shift on its own side of zero (sign-preserving clamp)`() {
        val bend = JogBend(startFrame = 0L, durationFrames = 20_000L, netShiftFrames = -2_500L)
        assertEquals(-2_500L, JogBendMath.unrealizedRemainder(bend, 0L))
        assertEquals(-1_250L, JogBendMath.unrealizedRemainder(bend, 10_000L))
        assertEquals(0L, JogBendMath.unrealizedRemainder(bend, 20_000L))
    }

    @Test
    fun `the unrealized remainder is zero for a degenerate window or a zero shift`() {
        // JogBend forbids a non-positive duration (see the construction test above), so only the
        // zero-shift degenerate case is constructible here; the duration guard is defensive.
        assertEquals(0L, JogBendMath.unrealizedRemainder(JogBend(0L, 10_000L, 0L), 5_000L))
    }
}
