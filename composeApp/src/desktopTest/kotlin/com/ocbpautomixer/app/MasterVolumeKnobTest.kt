package com.ocbpautomixer.app

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Story 2.29 (AC-2/AC-5): unit coverage for [MasterVolumeKnob]'s pure helper functions —
 * [volumeReadoutText], [knobGlowAlpha], and [knobAngleDegrees] — extracted so this control's
 * geometry/readout math is testable from `composeApp`'s desktop test source set without a
 * Compose harness (the gesture-level behavior is covered separately, on-device visual pass
 * deferred per this story's own Coverage boundary note).
 */
class MasterVolumeKnobTest {

    @Test
    fun `volumeReadoutText renders one decimal across the 0 to 10 range`() {
        assertEquals("0.0", volumeReadoutText(0.0f))
        assertEquals("5.0", volumeReadoutText(0.5f))
        assertEquals("10.0", volumeReadoutText(1.0f))
        assertEquals("2.5", volumeReadoutText(0.25f))
        assertEquals("7.5", volumeReadoutText(0.75f))
    }

    @Test
    fun `volumeReadoutText coerces out-of-range input`() {
        assertEquals("0.0", volumeReadoutText(-0.5f))
        assertEquals("10.0", volumeReadoutText(1.5f))
    }

    @Test
    fun `knobGlowAlpha is dim at 0 and full brightness at 1, linear between`() {
        assertEquals(0.3f, knobGlowAlpha(0.0f), 0.0001f)
        assertEquals(1.0f, knobGlowAlpha(1.0f), 0.0001f)
        assertEquals(0.65f, knobGlowAlpha(0.5f), 0.0001f)
    }

    @Test
    fun `knobGlowAlpha coerces out-of-range input`() {
        assertEquals(0.3f, knobGlowAlpha(-1f), 0.0001f)
        assertEquals(1.0f, knobGlowAlpha(2f), 0.0001f)
    }

    @Test
    fun `knobAngleDegrees maps the literal endpoints to 6 o'clock and 3 o'clock`() {
        // 6 o'clock = 90 degrees in this file's own drawArc-style convention (0 deg = 3 o'clock,
        // positive = clockwise) - see knobAngleDegrees' own KDoc for the full derivation and the
        // disclosed "12 o'clock is not the exact numeric midpoint" design note.
        assertEquals(90f, knobAngleDegrees(0.0f), 0.0001f)
        // 3 o'clock reached via the long way around (a continuous 270 degree clockwise sweep) -
        // 360 degrees is the same drawn position as 0 degrees (3 o'clock).
        assertEquals(360f, knobAngleDegrees(1.0f), 0.0001f)
    }

    @Test
    fun `knobAngleDegrees is a single continuous 270 degree sweep`() {
        assertEquals(270f, knobAngleDegrees(1.0f) - knobAngleDegrees(0.0f), 0.0001f)
    }

    @Test
    fun `knobAngleDegrees passes through 12 o'clock (270 deg) partway through the sweep`() {
        // 12 o'clock = 270 degrees in this convention. Solve 90 + value*270 = 270 -> value = 2/3.
        val value = 2f / 3f
        assertEquals(270f, knobAngleDegrees(value), 0.01f)
    }
}
