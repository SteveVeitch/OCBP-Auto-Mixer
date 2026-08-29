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
}
