package com.ocbpautomixer.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import com.ocbpautomixer.core.metadata.AnalysisRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Story 2.23 code review (2026-09-02, AC-2 coverage gap): Compose UI tests for the
 * `AnalysisRangeChip` row, matching `FaderTapToSetTest.kt`'s established "tap a control, verify
 * resulting state" pattern - the only coverage this row had before this review was prose in the
 * story's own acceptance criteria. `performClick()` (rather than `FaderTapToSetTest`'s positional
 * `performTouchInput`) is the right tool here since a chip is a plain click target with no
 * tap-position semantics to verify, unlike a fader/slider.
 */
class SettingsScreenTest {

    @get:Rule
    val rule = createComposeRule()

    private fun setSettingsScreen(
        saving: Boolean = false,
        analysisRange: AnalysisRange = AnalysisRange.RANGE_80_180,
        onAnalysisRangeSelected: (AnalysisRange) -> Unit = {},
    ) {
        rule.setContent {
            SettingsScreen(
                libraryLocation = "/music",
                managedFolderName = "OCBP Auto Mixer Files",
                saving = saving,
                errorMessage = "",
                onSave = {},
                onBack = {},
                analysisRange = analysisRange,
                onAnalysisRangeSelected = onAnalysisRangeSelected,
            )
        }
    }

    @Test
    fun `exactly one chip is selected at a time, matching the current analysisRange`() {
        setSettingsScreen(analysisRange = AnalysisRange.RANGE_80_180)

        rule.onNodeWithContentDescription("BPM analysis range, 80-180, selected").assertIsDisplayed()
        rule.onNodeWithContentDescription("BPM analysis range, 0-100, not selected").assertIsDisplayed()
        rule.onNodeWithContentDescription("BPM analysis range, 100-200, not selected").assertIsDisplayed()
    }

    @Test
    fun `tapping an unselected chip immediately invokes the callback with that range`() {
        val selected = mutableListOf<AnalysisRange>()
        setSettingsScreen(analysisRange = AnalysisRange.RANGE_0_100, onAnalysisRangeSelected = { selected += it })

        rule.onNodeWithContentDescription("BPM analysis range, 80-180, not selected").performClick()
        rule.waitForIdle()

        assertEquals(listOf(AnalysisRange.RANGE_80_180), selected)
    }

    @Test
    fun `tapping the already-selected chip still invokes the callback with the same range`() {
        val selected = mutableListOf<AnalysisRange>()
        setSettingsScreen(analysisRange = AnalysisRange.RANGE_100_200, onAnalysisRangeSelected = { selected += it })

        rule.onNodeWithContentDescription("BPM analysis range, 100-200, selected").performClick()
        rule.waitForIdle()

        assertEquals(listOf(AnalysisRange.RANGE_100_200), selected)
    }

    @Test
    fun `code review 2026-09-02 - the chip row is disabled while saving, a tap never invokes the callback`() {
        val selected = mutableListOf<AnalysisRange>()
        setSettingsScreen(saving = true, analysisRange = AnalysisRange.RANGE_0_100, onAnalysisRangeSelected = { selected += it })

        rule.onNodeWithContentDescription("BPM analysis range, 80-180, not selected").performClick()
        rule.waitForIdle()

        assertTrue("a chip tap while saving must never invoke the callback", selected.isEmpty())
    }
}
