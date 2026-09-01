package com.ocbpautomixer.core.audio

import com.ocbpautomixer.core.core.DeckId
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Story 2.18 (AC-3): the equal-power crossfader gain law. Pure, deterministic, platform-
 * independent - both render engines consume its precomputed output rather than deriving the
 * law themselves (see [CrossfaderCurve]'s own KDoc for why).
 */
class CrossfaderCurveTest {

    private fun assertFloatEquals(expected: Float, actual: Float, tolerance: Float = 1e-4f) {
        assertTrue(
            abs(expected - actual) <= tolerance,
            "expected $expected but was $actual (tolerance $tolerance)",
        )
    }

    @Test
    fun `position 0 is fully Deck 1, silent Deck 2`() {
        val gains = CrossfaderCurve.gainsFor(0f)

        assertFloatEquals(1f, gains.getValue(DeckId.DECK_1))
        assertFloatEquals(0f, gains.getValue(DeckId.DECK_2))
    }

    @Test
    fun `position 1 is fully Deck 2, silent Deck 1`() {
        val gains = CrossfaderCurve.gainsFor(1f)

        assertFloatEquals(0f, gains.getValue(DeckId.DECK_1))
        assertFloatEquals(1f, gains.getValue(DeckId.DECK_2))
    }

    @Test
    fun `position 0-5 (the MixerState default) is the equal-power center, both decks at cos-sin of pi over 4`() {
        val gains = CrossfaderCurve.gainsFor(0.5f)

        // cos(pi/4) == sin(pi/4) == sqrt(2)/2 ~= 0.70710677f - NOT linear 0.5/0.5 (AC-3: equal-power
        // avoids the perceived-loudness "hole in the middle" a linear pan law produces).
        assertFloatEquals(0.70710677f, gains.getValue(DeckId.DECK_1))
        assertFloatEquals(0.70710677f, gains.getValue(DeckId.DECK_2))
    }

    @Test
    fun `every tested position is equal-power - deck1Gain squared plus deck2Gain squared is approximately 1`() {
        listOf(0f, 0.1f, 0.25f, 0.5f, 0.75f, 0.9f, 1f).forEach { position ->
            val gains = CrossfaderCurve.gainsFor(position)
            val d1 = gains.getValue(DeckId.DECK_1)
            val d2 = gains.getValue(DeckId.DECK_2)
            assertFloatEquals(1f, d1 * d1 + d2 * d2, tolerance = 1e-3f)
        }
    }

    @Test
    fun `out-of-range positions clamp to the valid 0 to 1 range before evaluation`() {
        val belowRange = CrossfaderCurve.gainsFor(-1f)
        val aboveRange = CrossfaderCurve.gainsFor(2f)

        assertEquals(CrossfaderCurve.gainsFor(0f), belowRange)
        assertEquals(CrossfaderCurve.gainsFor(1f), aboveRange)
    }

    @Test
    fun `gains are monotonic across the position range - deck1 decreases, deck2 increases`() {
        val positions = listOf(0f, 0.2f, 0.4f, 0.6f, 0.8f, 1f)
        val deck1Gains = positions.map { CrossfaderCurve.gainsFor(it).getValue(DeckId.DECK_1) }
        val deck2Gains = positions.map { CrossfaderCurve.gainsFor(it).getValue(DeckId.DECK_2) }

        for (i in 1 until deck1Gains.size) {
            assertTrue(deck1Gains[i] <= deck1Gains[i - 1] + 1e-6f, "Deck 1 gain must be non-increasing as position rises")
            assertTrue(deck2Gains[i] >= deck2Gains[i - 1] - 1e-6f, "Deck 2 gain must be non-decreasing as position rises")
        }
    }

    @Test
    fun `always returns an entry for both decks`() {
        val gains = CrossfaderCurve.gainsFor(0.37f)

        assertEquals(setOf(DeckId.DECK_1, DeckId.DECK_2), gains.keys)
    }

    @Test
    fun `endpoint positions produce a BIT-EXACT silent deck - AC-3 snap, not cos-of-pi-over-2 residue`() {
        // Review patch (Story 2.18): before the snap, gainsFor(1f) left DECK_1 at cos(PI/2)
        // ~= 6.1e-17 and only the test's 1e-4 tolerance hid it. AC-3 says "fully silent", so the
        // silent deck must now be bit-exact 0f.
        assertEquals(0f, CrossfaderCurve.gainsFor(1f).getValue(DeckId.DECK_1))
        assertEquals(0f, CrossfaderCurve.gainsFor(0f).getValue(DeckId.DECK_2))
        assertEquals(1f, CrossfaderCurve.gainsFor(1f).getValue(DeckId.DECK_2))
        assertEquals(1f, CrossfaderCurve.gainsFor(0f).getValue(DeckId.DECK_1))
    }

    @Test
    fun `a NaN position fails closed to identity gains for both decks`() {
        // Review patch (Story 2.18): coerceIn is NaN-transparent, so an undefined position must be
        // rejected before clamping - a NaN gain would otherwise multiply NaN into every sample on
        // both render engines until the next finite publish. Identity (1f/1f) is the conservative
        // "no crossfader effect" read, same as an absent RenderSnapshot.crossfaderGains entry.
        val gains = CrossfaderCurve.gainsFor(Float.NaN)

        assertEquals(1f, gains.getValue(DeckId.DECK_1))
        assertEquals(1f, gains.getValue(DeckId.DECK_2))
    }
}
