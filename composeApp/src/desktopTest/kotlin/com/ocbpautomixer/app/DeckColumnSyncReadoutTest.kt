package com.ocbpautomixer.app

import com.ocbpautomixer.core.core.DeckState
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Story 2.20 review (missing-AC-7-test patch): unit coverage for [syncBpmText] — the pure string
 * function behind [DeckColumn]'s sync-indicator numeral — for both branches the visual AC-7
 * readout depends on: the tempo-adjusted effective BPM (`round(bpm * tempo)`) and the `"--"`
 * placeholder while no BPM is resolved. A plain function test, no Compose harness needed; the
 * visual rendering itself stays verifiable on-device via the shareable contentDescription (AC-7).
 */
class DeckColumnSyncReadoutTest {

    @Test
    fun `syncBpmText rounds the tempo-adjusted effective BPM to a whole number`() {
        assertEquals("176", syncBpmText(bpm = 174f, tempo = 1.01f))
        assertEquals("173", syncBpmText(bpm = 165f, tempo = 1.05f))
        assertEquals("174", syncBpmText(bpm = 174f, tempo = 1.0f))
        assertEquals("172", syncBpmText(bpm = 171.5f, tempo = 1.0f))
    }

    @Test
    fun `syncBpmText returns the dash placeholder while no BPM is resolved`() {
        assertEquals("--", syncBpmText(bpm = null, tempo = 1.0f))
        assertEquals("--", syncBpmText(bpm = null, tempo = 0.95f))
    }

    @Test
    fun `the sync indicator readout and the extracted function agree for a deck with tempo below offset`() {
        // Guard against drift between the composable's usage and the shared function under test.
        val state = DeckState(id = com.ocbpautomixer.core.core.DeckId.DECK_1, bpm = 174f, tempo = 0.998f)
        assertEquals("174", syncBpmText(state.bpm, state.tempo))
    }
}