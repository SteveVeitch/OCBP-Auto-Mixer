package com.ocbpautomixer.core.core.schedule

import com.ocbpautomixer.core.audio.EqRamp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Mix-patterns: [EqRamp]'s evaluation + safety contract — the EQ twin of [GainRamp], so it must
 * hold the same "below start hold, linear between, after end hold" semantics and the same
 * fail-closed guards (its values are fed into the command pipeline and, eventually, a render
 * snapshot, so an invalid ramp must never reach a writer).
 */
class EqRampTest {

    @Test
    fun `valueAt holds the start value below the ramp start and interpolates linearly across it`() {
        val ramp = EqRamp(startFrame = 100L, endFrame = 300L, startValue = 0.4f, endValue = 0.5f)
        assertEquals(0.4f, ramp.valueAt(99L), "before the ramp: hold startValue")
        assertEquals(0.4f, ramp.valueAt(100L), "ramp head")
        assertEquals(0.45f, ramp.valueAt(200L), 0.0001f, "midpoint")
        assertEquals(0.5f, ramp.valueAt(300L), "ramp tail")
        assertEquals(0.5f, ramp.valueAt(999L), "after the end: HOLD endValue")
    }

    @Test
    fun `valueAt supports a negative move (cut across the ramp)`() {
        val ramp = EqRamp(startFrame = 100L, endFrame = 300L, startValue = 0.5f, endValue = 0.4f)
        assertEquals(0.5f, ramp.valueAt(99L))
        assertEquals(0.45f, ramp.valueAt(200L), 0.0001f, "midpoint of 0.5 -> 0.4")
        assertEquals(0.4f, ramp.valueAt(300L))
    }

    @Test
    fun `shiftedBy shifts both edges by the offset and stays invariance-preserving`() {
        val ramp = EqRamp(startFrame = 100L, endFrame = 300L, startValue = 0.4f, endValue = 0.5f)
        val shifted = ramp.shiftedBy(720_000L)
        assertEquals(EqRamp(720_100L, 720_300L, 0.4f, 0.5f), shifted, "endFrame > startFrame must still hold after a shift")
        assertEquals(0.45f, shifted.valueAt(720_200L), 0.0001f, "the curve is translated, not rescaled")
        assertEquals(ramp, ramp.shiftedBy(0L), "offset zero returns this (mirrors GainRamp.shiftedBy)")
        assertEquals(ramp, ramp.shiftedBy(-1L), "a negative offset returns this")
    }

    @Test
    fun `construction guards fail closed`() {
        assertFailsWith<IllegalArgumentException> { EqRamp(100L, 100L, 0.4f, 0.5f) }
        assertFailsWith<IllegalArgumentException> { EqRamp(200L, 100L, 0.4f, 0.5f) }
        assertFailsWith<IllegalArgumentException> { EqRamp(100L, 300L, Float.NaN, 0.5f) }
        assertFailsWith<IllegalArgumentException> { EqRamp(100L, 300L, 0.4f, 1.5f) }
        assertFailsWith<IllegalArgumentException> { EqRamp(100L, 300L, -0.1f, 0.5f) }
    }
}