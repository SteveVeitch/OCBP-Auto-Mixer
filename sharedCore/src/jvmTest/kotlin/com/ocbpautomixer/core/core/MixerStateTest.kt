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
        assertEquals(null, deck.nowPlayingArtist)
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
        assertEquals(null, state.lastActiveDeckId)
    }

    // Story 2.20 (AC-5/AC-7): resolveSharedTransportDeck()'s four distinct branches, at the
    // MixerState level - a pure function, independently unit-testable with no MixerController.

    @Test
    fun `resolveSharedTransportDeck targets the one deck that is PLAYING`() {
        val state = MixerState(
            decks = mapOf(
                DeckId.DECK_1 to DeckState(id = DeckId.DECK_1, transportState = DeckTransportState.PLAYING),
                DeckId.DECK_2 to DeckState(id = DeckId.DECK_2, transportState = DeckTransportState.STOPPED),
            ),
            lastActiveDeckId = DeckId.DECK_2, // deliberately stale - PLAYING must win over this
        )
        assertEquals(DeckId.DECK_1, state.resolveSharedTransportDeck())
    }

    @Test
    fun `resolveSharedTransportDeck targets the one loaded-but-not-playing deck when neither deck is PLAYING`() {
        val state = MixerState(
            decks = mapOf(
                DeckId.DECK_1 to DeckState(id = DeckId.DECK_1, transportState = DeckTransportState.PAUSED, nowPlayingTrackId = 1L),
                DeckId.DECK_2 to DeckState(id = DeckId.DECK_2, transportState = DeckTransportState.STOPPED, nowPlayingTrackId = null),
            ),
            lastActiveDeckId = DeckId.DECK_2, // deliberately stale - the loaded deck must win over this
        )
        assertEquals(DeckId.DECK_1, state.resolveSharedTransportDeck())
    }

    @Test
    fun `Story 3_12 - resolveSharedTransportDeck treats a HELD deck exactly like any other non-PLAYING loaded deck`() {
        // Story 3.12 (Implementation rule 2, architect Winston 2026-09-14): no logic change here -
        // HELD is non-PLAYING and the armed candidate still carries nowPlayingTrackId (set by
        // Command.DeckTrackLoaded at commit time), so it falls into the existing loaded-deck
        // bucket unchanged. This test only proves that already-true claim.
        val state = MixerState(
            decks = mapOf(
                DeckId.DECK_1 to DeckState(id = DeckId.DECK_1, transportState = DeckTransportState.PLAYING, nowPlayingTrackId = 1L),
                DeckId.DECK_2 to DeckState(id = DeckId.DECK_2, transportState = DeckTransportState.HELD, nowPlayingTrackId = 2L),
            ),
        )
        // Deck 1 is unambiguously PLAYING - it wins regardless of Deck 2's HELD candidate.
        assertEquals(DeckId.DECK_1, state.resolveSharedTransportDeck())
    }

    @Test
    fun `resolveSharedTransportDeck falls back to lastActiveDeckId when both decks are loaded, neither loaded, or both PLAYING`() {
        // Both loaded (neither uniquely identifiable).
        val bothLoaded = MixerState(
            decks = mapOf(
                DeckId.DECK_1 to DeckState(id = DeckId.DECK_1, transportState = DeckTransportState.STOPPED, nowPlayingTrackId = 1L),
                DeckId.DECK_2 to DeckState(id = DeckId.DECK_2, transportState = DeckTransportState.STOPPED, nowPlayingTrackId = 2L),
            ),
            lastActiveDeckId = DeckId.DECK_2,
        )
        assertEquals(DeckId.DECK_2, bothLoaded.resolveSharedTransportDeck())

        // Neither loaded.
        val neitherLoaded = MixerState(lastActiveDeckId = DeckId.DECK_1)
        assertEquals(DeckId.DECK_1, neitherLoaded.resolveSharedTransportDeck())

        // Both simultaneously PLAYING (a genuinely unusual but not impossible transient state).
        val bothPlaying = MixerState(
            decks = mapOf(
                DeckId.DECK_1 to DeckState(id = DeckId.DECK_1, transportState = DeckTransportState.PLAYING),
                DeckId.DECK_2 to DeckState(id = DeckId.DECK_2, transportState = DeckTransportState.PLAYING),
            ),
            lastActiveDeckId = DeckId.DECK_2,
        )
        assertEquals(DeckId.DECK_2, bothPlaying.resolveSharedTransportDeck())
    }

    @Test
    fun `resolveSharedTransportDeck returns null in the true cold-boot case`() {
        // Neither deck has ever had a track loaded AND lastActiveDeckId has never been set -
        // AC-6's genuine no-op case, never a crash or an arbitrary/undefined dispatch.
        val state = MixerState()
        assertEquals(null, state.resolveSharedTransportDeck())
    }

    // Story 2.20 review (deck-switch affordance): transportTargetDeckId is a user-explicit
    // override resolved AHEAD of the automatic branches.

    @Test
    fun `resolveSharedTransportDeck lets an unambiguously PLAYING deck win over a transportTargetDeckId pointing elsewhere`() {
        // Story 2.20 second-pass review (decision fix): the exact scenario the decision found -
        // an earlier deck-switch tap targeted DECK_2, which is now merely loaded-but-PAUSED, while
        // DECK_1 independently started PLAYING (e.g. the auto-DJ's continuous loop advanced to
        // it). The shared transport must follow the audibly-playing deck, never the stale target.
        val state = MixerState(
            decks = mapOf(
                DeckId.DECK_1 to DeckState(id = DeckId.DECK_1, transportState = DeckTransportState.PLAYING),
                DeckId.DECK_2 to DeckState(id = DeckId.DECK_2, transportState = DeckTransportState.PAUSED, nowPlayingTrackId = 2L),
            ),
            transportTargetDeckId = DeckId.DECK_2,
        )
        assertEquals(DeckId.DECK_1, state.resolveSharedTransportDeck())
    }

    @Test
    fun `resolveSharedTransportDeck honors transportTargetDeckId to disambiguate two loaded-but-idle decks`() {
        // The deck-switch affordance's actual designed purpose (Story 2.20 review): when NEITHER
        // deck is PLAYING (the ambiguous case), an explicit target still lets the user pick which
        // loaded-but-idle deck the shared transport acts on, overriding a stale lastActiveDeckId.
        val state = MixerState(
            decks = mapOf(
                DeckId.DECK_1 to DeckState(id = DeckId.DECK_1, transportState = DeckTransportState.STOPPED, nowPlayingTrackId = 1L),
                DeckId.DECK_2 to DeckState(id = DeckId.DECK_2, transportState = DeckTransportState.STOPPED, nowPlayingTrackId = 2L),
            ),
            transportTargetDeckId = DeckId.DECK_2,
            lastActiveDeckId = DeckId.DECK_1, // deliberately the OTHER deck - the target must win
        )
        assertEquals(DeckId.DECK_2, state.resolveSharedTransportDeck())
    }

    @Test
    fun `resolveSharedTransportDeck ignores a stale transportTargetDeckId whose deck is no longer loaded`() {
        // Targets are cleared by the reducer on stop/EOS, but defense-in-depth: a stale override
        // must fall through to normal resolution, never resolve to a trackless deck.
        val state = MixerState(
            decks = mapOf(
                DeckId.DECK_1 to DeckState(id = DeckId.DECK_1, transportState = DeckTransportState.PLAYING),
                DeckId.DECK_2 to DeckState(id = DeckId.DECK_2, transportState = DeckTransportState.STOPPED),
            ),
            transportTargetDeckId = DeckId.DECK_2, // DECK_2 never loaded - stale
            lastActiveDeckId = DeckId.DECK_2, // deliberately stale too - PLAYING must win over it
        )
        assertEquals(DeckId.DECK_1, state.resolveSharedTransportDeck())
    }
}
