package com.ocbpautomixer.core.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import com.ocbpautomixer.core.audio.DeckTransportState

/**
 * Story 2.5, Task 2: default-value assertions for [EqState]/[DeckState]/[MixerState] — proves the
 * seeded shape (both decks present, idle, every [ControlId] defaulted to `false`) before any
 * [Command]/[MixerReducer] logic is layered on top.
 */
class MixerStateTest {

    @Test
    fun `EqState defaults to flat center on every band`() {
        val eq = EqState()
        assertEquals(0.5f, eq.bass)
        assertEquals(0.5f, eq.mid)
        assertEquals(0.5f, eq.treble)
    }

    @Test
    fun `DeckState defaults to an idle, unloaded deck with every control automation disengaged`() {
        val deck = DeckState(id = DeckId.DECK_1)
        assertEquals(DeckId.DECK_1, deck.id)
        assertEquals(DeckTransportState.STOPPED, deck.transportState)
        assertEquals(null, deck.nowPlayingTrackId)
        assertEquals(null, deck.nowPlayingTitle)
        assertEquals("", deck.statusMessage)
        assertEquals(EqState(), deck.eq)
        assertEquals(1.0f, deck.volume)
        assertEquals(1.0f, deck.gain)
        assertEquals(1.0f, deck.tempo)
        assertEquals(0f, deck.jogPhaseOffset)
        assertEquals(ControlId.entries.size, deck.automationEngaged.size)
        assertTrue(ControlId.entries.all { deck.automationEngaged[it] == false })
    }

    @Test
    fun `MixerState seeds both DECK_1 and DECK_2 at their idle defaults`() {
        val state = MixerState()
        assertEquals(setOf(DeckId.DECK_1, DeckId.DECK_2), state.decks.keys)
        assertEquals(DeckState(id = DeckId.DECK_1), state.decks.getValue(DeckId.DECK_1))
        assertEquals(DeckState(id = DeckId.DECK_2), state.decks.getValue(DeckId.DECK_2))
        assertEquals(0.5f, state.crossfader)
        assertEquals(1.0f, state.masterVolume)
    }
}
