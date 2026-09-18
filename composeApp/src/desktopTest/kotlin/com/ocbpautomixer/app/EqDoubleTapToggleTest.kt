package com.ocbpautomixer.app

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Story 2.28 (request 5, AC-3): unit coverage for the pure [eqDoubleTapToggle] rule behind
 * [DeckColumn]'s `EqFader` double-tap-to-toggle gesture — extracted so it is testable from
 * `composeApp`'s desktop test source set without a Compose harness (the gesture-level behavior
 * itself is covered separately in `FaderTapToSetTest.kt`).
 */
class EqDoubleTapToggleTest {

    @Test
    fun `flat toggles to full cut`() {
        assertEquals(0.0f, eqDoubleTapToggle(0.5f))
    }

    @Test
    fun `full cut toggles to flat`() {
        assertEquals(0.5f, eqDoubleTapToggle(0.0f))
    }

    @Test
    fun `any other value snaps to full cut`() {
        assertEquals(0.0f, eqDoubleTapToggle(1.0f))
        assertEquals(0.0f, eqDoubleTapToggle(0.8f))
        assertEquals(0.0f, eqDoubleTapToggle(0.25f))
        assertEquals(0.0f, eqDoubleTapToggle(0.75f))
    }
}
