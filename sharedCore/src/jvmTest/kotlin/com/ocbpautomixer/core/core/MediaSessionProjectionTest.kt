package com.ocbpautomixer.core.core

import com.ocbpautomixer.core.audio.DeckTransportState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MediaSessionProjectionTest {

    // --- project() ---

    @Test
    fun project_returnsNull_whenBothDecksMissing() {
        val state = MixerState(decks = emptyMap())
        assertNull(MediaSessionProjection.project(state))
    }

    @Test
    fun project_usesDeck1_whenBothDecksPresent() {
        val state = MixerState(
            decks = mapOf(
                DeckId.DECK_1 to deck(title = "Deck1", transport = DeckTransportState.PLAYING),
                DeckId.DECK_2 to deck(title = "Deck2", transport = DeckTransportState.STOPPED),
            ),
        )
        val projection = MediaSessionProjection.project(state)!!
        assertEquals("Deck1", projection.title)
        assertEquals(MediaSessionProjection.TransportState.PLAYING, projection.transportState)
    }

    @Test
    fun project_fallsBackToDeck2_whenDeck1Missing() {
        val state = MixerState(
            decks = mapOf(
                DeckId.DECK_2 to deck(title = "Deck2Only", transport = DeckTransportState.PAUSED),
            ),
        )
        val projection = MediaSessionProjection.project(state)!!
        assertEquals("Deck2Only", projection.title)
        assertEquals(MediaSessionProjection.TransportState.PAUSED, projection.transportState)
    }

    @Test
    fun project_showsDefaultTitle_whenNoTrackLoaded() {
        val state = MixerState(
            decks = mapOf(DeckId.DECK_1 to deck(title = null)),
        )
        val projection = MediaSessionProjection.project(state)!!
        assertEquals("No track loaded", projection.title)
    }

    @Test
    fun project_convertsTotalFramesToDurationMs() {
        // 48 000 frames = 1 second = 1000 ms
        val state = MixerState(
            decks = mapOf(DeckId.DECK_1 to deck(totalFrames = 48_000)),
        )
        val projection = MediaSessionProjection.project(state)!!
        assertEquals(1000L, projection.durationMs)
    }

    @Test
    fun project_convertsPositionFramesToPositionMs() {
        // 24_000 frames at 48 kHz = 500 ms
        val state = MixerState(
            decks = mapOf(DeckId.DECK_1 to deck(
                positionFrames = 24_000,
                totalFrames = 96_000,
            )),
        )
        val projection = MediaSessionProjection.project(state)!!
        assertEquals(500L, projection.positionMs)
        assertEquals(2000L, projection.durationMs)
    }

    @Test
    fun project_durationIsZero_whenTotalFramesNegative() {
        // totalFrames = -1 means unknown (DeckState default)
        val state = MixerState(
            decks = mapOf(DeckId.DECK_1 to deck(totalFrames = -1)),
        )
        val projection = MediaSessionProjection.project(state)!!
        assertEquals(0L, projection.durationMs)
    }

    @Test
    fun project_positionIsZero_whenTotalFramesNegative() {
        val state = MixerState(
            decks = mapOf(DeckId.DECK_1 to deck(
                positionFrames = 10_000,
                totalFrames = -1,
            )),
        )
        val projection = MediaSessionProjection.project(state)!!
        assertEquals(0L, projection.positionMs)
    }

    @Test
    fun project_transportState_mapsPlaying() {
        val state = stateWithTransport(DeckTransportState.PLAYING)
        assertEquals(MediaSessionProjection.TransportState.PLAYING, MediaSessionProjection.project(state)!!.transportState)
    }

    @Test
    fun project_transportState_mapsPaused() {
        val state = stateWithTransport(DeckTransportState.PAUSED)
        assertEquals(MediaSessionProjection.TransportState.PAUSED, MediaSessionProjection.project(state)!!.transportState)
    }

    @Test
    fun project_transportState_mapsStopped() {
        val state = stateWithTransport(DeckTransportState.STOPPED)
        assertEquals(MediaSessionProjection.TransportState.STOPPED, MediaSessionProjection.project(state)!!.transportState)
    }

    @Test
    fun `Story 3_12 - project transportState maps HELD to PAUSED (Decision C)`() {
        // HELD is automation-only "warmed and about to play" with no user-facing meaning of its
        // own - the media notification/AA surface must report it exactly like PAUSED, never a
        // new label, and "Stopped" is reserved for a genuine STOPPED only.
        val state = stateWithTransport(DeckTransportState.HELD)
        assertEquals(MediaSessionProjection.TransportState.PAUSED, MediaSessionProjection.project(state)!!.transportState)
    }

    @Test
    fun project_artistIsEmpty() {
        val state = MixerState(
            decks = mapOf(DeckId.DECK_1 to deck(title = "Test")),
        )
        val projection = MediaSessionProjection.project(state)!!
        assertEquals("", projection.artist)
    }

    // --- helpers ---

    private fun stateWithTransport(transport: DeckTransportState) = MixerState(
        decks = mapOf(DeckId.DECK_1 to deck(transport = transport)),
    )

    private fun deck(
        title: String? = null,
        transport: DeckTransportState = DeckTransportState.STOPPED,
        positionFrames: Long = 0,
        totalFrames: Long = 48_000,
    ) = DeckState(
        id = DeckId.DECK_1,
        nowPlayingTitle = title,
        transportState = transport,
        positionFrames = positionFrames,
        totalFrames = totalFrames,
    )
}
