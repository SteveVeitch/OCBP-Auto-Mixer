package com.ocbpautomixer.core.core.schedule

import com.ocbpautomixer.core.audio.GainRamp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/**
 * Story 3.10 AC-4 (Task 6.4): the render-side envelope contract — [GainRamp.gainAt] holds its OWN
 * startGain below startFrame (silent pre-roll for a phase-rolled fade-in, value-identical for
 * every existing fade-out whose startGain is identity), and [GainRamp.shiftedBy] re-anchors a ramp
 * later in its own timeline without breaking its invariants (F3's phase-rolled incoming publish).
 */
class GainRampTest {

    @Test
    fun `gainAt holds startGain below startFrame`() {
        val fadeIn = GainRamp(startFrame = 100L, endFrame = 300L, startGain = 0f, endGain = 1f)
        assertEquals(0f, fadeIn.gainAt(0L), "a phase-rolled fade-in is silent from frame 0")
        assertEquals(0f, fadeIn.gainAt(99L), "below startFrame: hold startGain")
        assertEquals(0f, fadeIn.gainAt(100L), "ramp head")

        val fadeOut = GainRamp(startFrame = 100L, endFrame = 300L, startGain = 1f, endGain = 0f)
        assertEquals(
            1f,
            fadeOut.gainAt(0L),
            "startGain = identity, so the fade-out is value-identical to the old semantics",
        )
    }

    @Test
    fun `shiftedBy moves both endpoints later and preserves the ramp`() {
        val original = GainRamp(startFrame = 100L, endFrame = 300L, startGain = 0f, endGain = 1f)
        assertSame(original, original.shiftedBy(0L), "offset 0 returns the same instance")
        assertSame(original, original.shiftedBy(-5L), "negative offsets are clamped to the same instance")

        val shifted = original.shiftedBy(9_600L)
        assertEquals(GainRamp(startFrame = 9_700L, endFrame = 9_900L, startGain = 0f, endGain = 1f), shifted)
        assertEquals(0f, shifted.gainAt(9_699L), "pre-roll region stays silent")
        assertEquals(0.5f, shifted.gainAt(9_800L))
        assertEquals(1f, shifted.gainAt(9_900L))
    }
}