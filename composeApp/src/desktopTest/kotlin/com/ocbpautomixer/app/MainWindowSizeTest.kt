package com.ocbpautomixer.app

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Story 2.22 second-pass review (patch): unit coverage for [windowSizeFor] — the pure
 * `MixerViewState -> DpSize` mapping behind `main.kt`'s desktop window resize — for both branches,
 * including the Folded case's portrait->landscape dimension swap. A plain function test, no
 * Compose harness needed; `WindowState`'s actual rendered OS effect remains verifiable only at
 * runtime (see the Dev Agent Record's `GetWindowRect` proof), matching the same "pure function,
 * plain test" pattern already established for `DeckColumn.kt`'s `syncBpmText`.
 */
class MainWindowSizeTest {

    @Test
    fun `windowSizeFor returns the ocbp_fold AVD's unfolded inner-screen proportions`() {
        assertEquals(DpSize(852.dp, 883.dp), windowSizeFor(MixerViewState.UNFOLDED))
    }

    @Test
    fun `windowSizeFor returns the ocbp_fold AVD's folded cover-screen proportions, landscape-swapped`() {
        // Cover screen is measured portrait (443x970dp); FR-2.1 uses folded in landscape, so the
        // target here is the swapped 970x443dp, not the raw portrait measurement.
        assertEquals(DpSize(970.dp, 443.dp), windowSizeFor(MixerViewState.FOLDED))
    }
}
