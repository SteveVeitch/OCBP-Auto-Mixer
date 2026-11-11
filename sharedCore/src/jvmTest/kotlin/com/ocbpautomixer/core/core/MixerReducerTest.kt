package com.ocbpautomixer.core.core

import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.analysis.OwnerCalibrationPrimitive
import com.ocbpautomixer.core.analysis.OwnerGridCalibrationRequest
import com.ocbpautomixer.core.audio.DeckTransportState
import com.ocbpautomixer.core.audio.GainRamp
import com.ocbpautomixer.core.mixplan.HarmonicBpmPicker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Story 2.5, Task 3: exhaustive per-`Command` coverage plus the three precedence-nuance cases
 * that must faithfully replicate `App.kt`'s pre-Story-2.5 poller/onTrackTap/onPlayPause/onStopDeck
 * behavior exactly (these have already been the site of a real bug once each in this project's
 * history — Story 2.3's pause-drain bug, Story 2.4's analysis-cancellation bug — so precedence is
 * tested explicitly here, not just "does it compile").
 */
class MixerReducerTest {

    /** kotlin.test's assertEquals has no Float-delta overload (that's JUnit-specific) - a small tolerance helper for phase-wraparound arithmetic. */
    private fun assertFloatEquals(expected: Float, actual: Float, tolerance: Float = 0.0001f) {
        assertTrue(kotlin.math.abs(expected - actual) < tolerance, "expected $expected but was $actual")
    }

    @Test
    fun `DeckTrackLoaded sets now-playing identity and clears the status message`() {
        val state = MixerState()
        val next = MixerReducer.reduce(state, Command.DeckTrackLoaded(DeckId.DECK_1, trackId = 42L, title = "Track A"))
        val deck = next.decks.getValue(DeckId.DECK_1)
        assertEquals(42L, deck.nowPlayingTrackId)
        assertEquals("Track A", deck.nowPlayingTitle)
        assertEquals("", deck.statusMessage)
    }

    @Test
    fun `DeckTrackLoaded projects STOPPED, overriding a prior PLAYING deck (load-stopped spec 2026-10-15)`() {
        // load-stopped (spec: track-tap-loads-stopped, 2026-10-15): a load is a hard STOPPED
        // projection so a replaced deck never lies PLAYING for up to the 200 ms transport-mirror
        // tick. Identity (trackId/title) is retained alongside the STOPPED state.
        var state = MixerReducer.reduce(MixerState(), Command.DeckTrackLoaded(DeckId.DECK_1, 1L, "First"))
        state = MixerReducer.reduce(state, Command.DeckPlaying(DeckId.DECK_1))
        assertEquals(DeckTransportState.PLAYING, state.decks.getValue(DeckId.DECK_1).transportState)

        val reloaded = MixerReducer.reduce(state, Command.DeckTrackLoaded(DeckId.DECK_1, 2L, "Second"))
        val deck = reloaded.decks.getValue(DeckId.DECK_1)
        assertEquals(DeckTransportState.STOPPED, deck.transportState, "a fresh load must project STOPPED, never a stale PLAYING")
        assertEquals(2L, deck.nowPlayingTrackId)
        assertEquals("Second", deck.nowPlayingTitle)
    }

    @Test
    fun `DeckPlaying and DeckPaused only touch transportState`() {
        val loaded = MixerReducer.reduce(MixerState(), Command.DeckTrackLoaded(DeckId.DECK_1, 1L, "T"))
        val playing = MixerReducer.reduce(loaded, Command.DeckPlaying(DeckId.DECK_1))
        assertEquals(DeckTransportState.PLAYING, playing.decks.getValue(DeckId.DECK_1).transportState)
        assertEquals(1L, playing.decks.getValue(DeckId.DECK_1).nowPlayingTrackId)

        val paused = MixerReducer.reduce(playing, Command.DeckPaused(DeckId.DECK_1))
        assertEquals(DeckTransportState.PAUSED, paused.decks.getValue(DeckId.DECK_1).transportState)
        assertEquals(1L, paused.decks.getValue(DeckId.DECK_1).nowPlayingTrackId)
    }

    @Test
    fun `DeckStopped clears transport state, now-playing identity, and status message`() {
        var state = MixerReducer.reduce(MixerState(), Command.DeckTrackLoaded(DeckId.DECK_1, 1L, "T"))
        state = MixerReducer.reduce(state, Command.DeckPlaying(DeckId.DECK_1))
        state = MixerReducer.reduce(state, Command.DeckMessage(DeckId.DECK_1, "some message"))

        val stopped = MixerReducer.reduce(state, Command.DeckStopped(DeckId.DECK_1))
        val deck = stopped.decks.getValue(DeckId.DECK_1)
        assertEquals(DeckTransportState.STOPPED, deck.transportState)
        assertEquals(null, deck.nowPlayingTrackId)
        assertEquals(null, deck.nowPlayingTitle)
        assertEquals("", deck.statusMessage)
    }

    @Test
    fun `DeckMessage unconditionally overwrites the status message`() {
        val state = MixerReducer.reduce(MixerState(), Command.DeckMessage(DeckId.DECK_1, "This file can't be played on this device."))
        assertEquals("This file can't be played on this device.", state.decks.getValue(DeckId.DECK_1).statusMessage)

        val cleared = MixerReducer.reduce(state, Command.DeckMessage(DeckId.DECK_1, ""))
        assertEquals("", cleared.decks.getValue(DeckId.DECK_1).statusMessage)
    }

    @Test
    fun `DeckTransportSynced with a null lastError never clobbers an existing status message`() {
        val messaged = MixerReducer.reduce(MixerState(), Command.DeckMessage(DeckId.DECK_1, Command.ANALYZING_MESSAGE))

        val synced = MixerReducer.reduce(
            messaged,
            Command.DeckTransportSynced(DeckId.DECK_1, DeckTransportState.PLAYING, lastError = null, isAtEndOfStream = false),
        )

        assertEquals(DeckTransportState.PLAYING, synced.decks.getValue(DeckId.DECK_1).transportState)
        assertEquals(Command.ANALYZING_MESSAGE, synced.decks.getValue(DeckId.DECK_1).statusMessage, "a null lastError must never clobber the existing message")
    }

    @Test
    fun `Story 3_12 - DeckTransportSynced mirrors HELD exactly like any other transport state`() {
        // Story 3.12 (Decision A / Implementation rule 3): HELD flows through the same generic
        // mirror-trust projection as PLAYING/PAUSED/STOPPED (deck.copy(transportState = ...)) -
        // no special-cased reducer branch exists or is needed for it.
        val synced = MixerReducer.reduce(
            MixerState(),
            Command.DeckTransportSynced(DeckId.DECK_1, DeckTransportState.HELD, lastError = null, isAtEndOfStream = false),
        )
        assertEquals(DeckTransportState.HELD, synced.decks.getValue(DeckId.DECK_1).transportState)
    }

    @Test
    fun `Story 3_12 - DeckPlaying exits a HELD deck to PLAYING`() {
        // Story 3.12 (Implementation rule 3): the "Command.DeckPlaying-style exit" -
        // startHeldDeck's own explicit dispatch the moment a HELD deck's boundary arrives.
        val held = MixerReducer.reduce(
            MixerState(),
            Command.DeckTransportSynced(DeckId.DECK_1, DeckTransportState.HELD, lastError = null, isAtEndOfStream = false),
        )
        val playing = MixerReducer.reduce(held, Command.DeckPlaying(DeckId.DECK_1))
        assertEquals(DeckTransportState.PLAYING, playing.decks.getValue(DeckId.DECK_1).transportState)
    }

    @Test
    fun `DeckTransportSynced with a non-null lastError overwrites the status message`() {
        val state = MixerState()
        val synced = MixerReducer.reduce(
            state,
            Command.DeckTransportSynced(DeckId.DECK_1, DeckTransportState.STOPPED, lastError = "Playback stopped - this file could not be decoded.", isAtEndOfStream = false),
        )
        assertEquals("Playback stopped - this file could not be decoded.", synced.decks.getValue(DeckId.DECK_1).statusMessage)
    }

    @Test
    fun `DeckTransportSynced with isAtEndOfStream clears now-playing identity only when a track was loaded`() {
        var state = MixerReducer.reduce(MixerState(), Command.DeckTrackLoaded(DeckId.DECK_1, 7L, "Track"))
        state = MixerReducer.reduce(state, Command.DeckPlaying(DeckId.DECK_1))

        val synced = MixerReducer.reduce(
            state,
            Command.DeckTransportSynced(DeckId.DECK_1, DeckTransportState.STOPPED, lastError = null, isAtEndOfStream = true),
        )
        val deck = synced.decks.getValue(DeckId.DECK_1)
        assertEquals(null, deck.nowPlayingTrackId)
        assertEquals(null, deck.nowPlayingTitle)
    }

    @Test
    fun `DeckTransportSynced with isAtEndOfStream but no loaded track is a no-op on now-playing fields`() {
        val state = MixerState()
        val synced = MixerReducer.reduce(
            state,
            Command.DeckTransportSynced(DeckId.DECK_1, DeckTransportState.STOPPED, lastError = null, isAtEndOfStream = true),
        )
        val deck = synced.decks.getValue(DeckId.DECK_1)
        assertEquals(null, deck.nowPlayingTrackId)
        assertEquals(null, deck.nowPlayingTitle)
    }

    @Test
    fun `DeckAnalysisFinished succeeded clears the analyzing message`() {
        val messaged = MixerReducer.reduce(MixerState(), Command.DeckMessage(DeckId.DECK_1, Command.ANALYZING_MESSAGE))
        val finished = MixerReducer.reduce(messaged, Command.DeckAnalysisFinished(DeckId.DECK_1, succeeded = true))
        assertEquals("", finished.decks.getValue(DeckId.DECK_1).statusMessage)
    }

    @Test
    fun `DeckAnalysisFinished failed sets the failure message`() {
        val messaged = MixerReducer.reduce(MixerState(), Command.DeckMessage(DeckId.DECK_1, Command.ANALYZING_MESSAGE))
        val finished = MixerReducer.reduce(messaged, Command.DeckAnalysisFinished(DeckId.DECK_1, succeeded = false))
        assertEquals(Command.ANALYSIS_FAILED_MESSAGE, finished.decks.getValue(DeckId.DECK_1).statusMessage)
    }

    @Test
    fun `DeckAnalysisFinished is a no-op when the status message already changed since analysis started`() {
        var state = MixerReducer.reduce(MixerState(), Command.DeckMessage(DeckId.DECK_1, Command.ANALYZING_MESSAGE))
        // Something else (e.g. a real playback error via DeckTransportSynced) changed the message meanwhile.
        state = MixerReducer.reduce(
            state,
            Command.DeckTransportSynced(DeckId.DECK_1, DeckTransportState.STOPPED, lastError = "Playback stopped.", isAtEndOfStream = false),
        )

        val finished = MixerReducer.reduce(state, Command.DeckAnalysisFinished(DeckId.DECK_1, succeeded = true))
        assertEquals("Playback stopped.", finished.decks.getValue(DeckId.DECK_1).statusMessage, "must not clobber an unrelated message change")
    }

    @Test
    fun `DeckAnalysisResolved writes bpm and beatGrid onto the deck when the track still matches`() {
        val loaded = MixerReducer.reduce(MixerState(), Command.DeckTrackLoaded(DeckId.DECK_1, trackId = 42L, title = "T"))
        val grid = BeatGrid(startFrame = 0L, intervalFrames = 22_500L)
        val resolved = MixerReducer.reduce(loaded, Command.DeckAnalysisResolved(DeckId.DECK_1, trackId = 42L, bpm = 128f, beatGrid = grid))
        val deck = resolved.decks.getValue(DeckId.DECK_1)
        assertEquals(128f, deck.bpm)
        assertEquals(grid, deck.beatGrid)
    }

    @Test
    fun `DeckAnalysisResolved with a null bpm and grid honestly clears the deck's resolved analysis`() {
        val loaded = MixerReducer.reduce(MixerState(), Command.DeckTrackLoaded(DeckId.DECK_1, trackId = 42L, title = "T"))
        val withBpm = MixerReducer.reduce(loaded, Command.DeckAnalysisResolved(DeckId.DECK_1, 42L, 128f, BeatGrid(0L, 22_500L)))
        assertEquals(128f, withBpm.decks.getValue(DeckId.DECK_1).bpm)

        val cleared = MixerReducer.reduce(withBpm, Command.DeckAnalysisResolved(DeckId.DECK_1, 42L, null, null))
        assertEquals(null, cleared.decks.getValue(DeckId.DECK_1).bpm)
        assertEquals(null, cleared.decks.getValue(DeckId.DECK_1).beatGrid)
    }

    @Test
    fun `DeckAnalysisResolved for a track that is no longer loaded is a no-op (stale guard)`() {
        val loaded = MixerReducer.reduce(MixerState(), Command.DeckTrackLoaded(DeckId.DECK_1, trackId = 42L, title = "T"))
        val stale = MixerReducer.reduce(loaded, Command.DeckAnalysisResolved(DeckId.DECK_1, trackId = 999L, bpm = 128f, beatGrid = BeatGrid(0L, 22_500L)))
        val deck = stale.decks.getValue(DeckId.DECK_1)
        assertEquals(null, deck.bpm, "a stale result for a different track must never write a BPM")
        assertEquals(null, deck.beatGrid)
        assertEquals(42L, deck.nowPlayingTrackId, "the loaded track must be untouched")
    }

    @Test
    fun `DeckTrackLoaded resets a previously resolved bpm and beatGrid to null`() {
        var state = MixerReducer.reduce(MixerState(), Command.DeckTrackLoaded(DeckId.DECK_1, 42L, "T"))
        state = MixerReducer.reduce(state, Command.DeckAnalysisResolved(DeckId.DECK_1, 42L, 128f, BeatGrid(0L, 22_500L)))
        assertEquals(128f, state.decks.getValue(DeckId.DECK_1).bpm)

        state = MixerReducer.reduce(state, Command.DeckTrackLoaded(DeckId.DECK_1, 43L, "T2"))
        val deck = state.decks.getValue(DeckId.DECK_1)
        assertEquals(null, deck.bpm, "a fresh track starts analysis-less")
        assertEquals(null, deck.beatGrid)
    }

    @Test
    fun `DeckTrackLoaded resets a stale non-identity tempo to identity`() {
        // Parity gate 4.4 (T3.5 finding / task-7 fix): a manual track load must not carry a
        // stale FR-2.5 auto-lock ratio forward, or the newly-loaded track plays time-stretched.
        var state = MixerReducer.reduce(
            MixerState(),
            Command.DeckTempoChanged(DeckId.DECK_1, 0.94f, isUserInitiated = false),
        )
        assertEquals(0.94f, state.decks.getValue(DeckId.DECK_1).tempo, "precondition: tempo is non-identity")
        assertEquals(true, state.decks.getValue(DeckId.DECK_1).automationEngaged.getValue(ControlId.TEMPO), "precondition: the auto-lock engaged the TEMPO flag")

        state = MixerReducer.reduce(state, Command.DeckTrackLoaded(DeckId.DECK_1, 43L, "T2"))
        val loaded = state.decks.getValue(DeckId.DECK_1)
        assertEquals(1.0f, loaded.tempo, "a freshly-loaded track starts at identity tempo")
        // Review patch 4.4-2026-09-01: the identity reset is a hard hand-back — the stale
        // automation-engaged claim must die with the stale ratio (AD-3 true-state). The auto-DJ
        // commit path re-engages it via DeckTempoChanged afterwards.
        assertEquals(false, loaded.automationEngaged.getValue(ControlId.TEMPO), "load clears the TEMPO automation-engaged flag alongside the identity reset")
    }

    @Test
    fun `DeckStopped clears bpm and beatGrid`() {
        var state = MixerReducer.reduce(MixerState(), Command.DeckTrackLoaded(DeckId.DECK_1, 42L, "T"))
        state = MixerReducer.reduce(state, Command.DeckAnalysisResolved(DeckId.DECK_1, 42L, 128f, BeatGrid(0L, 22_500L)))
        val stopped = MixerReducer.reduce(state, Command.DeckStopped(DeckId.DECK_1))
        val deck = stopped.decks.getValue(DeckId.DECK_1)
        assertEquals(null, deck.bpm)
        assertEquals(null, deck.beatGrid)
    }

    @Test
    fun `DeckTransportSynced at end-of-stream clears bpm and beatGrid alongside the now-playing identity`() {
        var state = MixerReducer.reduce(MixerState(), Command.DeckTrackLoaded(DeckId.DECK_1, 42L, "T"))
        state = MixerReducer.reduce(state, Command.DeckAnalysisResolved(DeckId.DECK_1, 42L, 128f, BeatGrid(0L, 22_500L)))
        val synced = MixerReducer.reduce(
            state,
            Command.DeckTransportSynced(DeckId.DECK_1, DeckTransportState.STOPPED, lastError = null, isAtEndOfStream = true),
        )
        val deck = synced.decks.getValue(DeckId.DECK_1)
        assertEquals(null, deck.nowPlayingTrackId)
        assertEquals(null, deck.bpm, "end-of-stream must clear the resolved BPM")
        assertEquals(null, deck.beatGrid)
    }

    @Test
    fun `DeckTrackLoaded's artist argument populates nowPlayingArtist, cleared by DeckStopped and end-of-stream`() {
        // Story 2.20 (AC-1): nowPlayingArtist follows the exact same three-writer lifecycle as
        // nowPlayingTitle (write on load, clear on stop, clear on end-of-stream).
        val loaded = MixerReducer.reduce(MixerState(), Command.DeckTrackLoaded(DeckId.DECK_1, 1L, "Track A", artist = "Artist A"))
        assertEquals("Artist A", loaded.decks.getValue(DeckId.DECK_1).nowPlayingArtist)

        val stopped = MixerReducer.reduce(loaded, Command.DeckStopped(DeckId.DECK_1))
        assertEquals(null, stopped.decks.getValue(DeckId.DECK_1).nowPlayingArtist, "DeckStopped must clear nowPlayingArtist")

        val playingAgain = MixerReducer.reduce(loaded, Command.DeckPlaying(DeckId.DECK_1))
        val eos = MixerReducer.reduce(
            playingAgain,
            Command.DeckTransportSynced(DeckId.DECK_1, DeckTransportState.STOPPED, lastError = null, isAtEndOfStream = true),
        )
        assertEquals(null, eos.decks.getValue(DeckId.DECK_1).nowPlayingArtist, "end-of-stream must clear nowPlayingArtist")
    }

    @Test
    fun `DeckTrackLoaded with no artist argument leaves nowPlayingArtist null`() {
        val loaded = MixerReducer.reduce(MixerState(), Command.DeckTrackLoaded(DeckId.DECK_1, 1L, "Track A"))
        assertEquals(null, loaded.decks.getValue(DeckId.DECK_1).nowPlayingArtist)
    }

    @Test
    fun `DeckPlaying and DeckTrackLoaded set lastActiveDeckId to that command's own deckId`() {
        // Story 2.20 (AC-5): the two commands the shared-transport fallback resolution depends on.
        val loaded = MixerReducer.reduce(MixerState(), Command.DeckTrackLoaded(DeckId.DECK_2, 1L, "T"))
        assertEquals(DeckId.DECK_2, loaded.lastActiveDeckId, "DeckTrackLoaded sets lastActiveDeckId")

        val playing = MixerReducer.reduce(loaded, Command.DeckPlaying(DeckId.DECK_1))
        assertEquals(DeckId.DECK_1, playing.lastActiveDeckId, "DeckPlaying overwrites lastActiveDeckId to its own deckId")
    }

    @Test
    fun `a deck command other than DeckPlaying or DeckTrackLoaded leaves lastActiveDeckId untouched`() {
        val loaded = MixerReducer.reduce(MixerState(), Command.DeckTrackLoaded(DeckId.DECK_1, 1L, "T"))
        assertEquals(DeckId.DECK_1, loaded.lastActiveDeckId, "precondition")

        val eqChanged = MixerReducer.reduce(loaded, Command.DeckEqChanged(DeckId.DECK_2, EqBand.BASS, 0.9f, isUserInitiated = true))
        assertEquals(DeckId.DECK_1, eqChanged.lastActiveDeckId, "an unrelated deck command must not touch lastActiveDeckId")
    }

    @Test
    fun `DeckSeekRequested is a pure pass-through with no state change (Story 5_1)`() {
        val loaded = MixerReducer.reduce(MixerState(), Command.DeckTrackLoaded(DeckId.DECK_1, 1L, "T"))
        val seeked = MixerReducer.reduce(loaded, Command.DeckSeekRequested(DeckId.DECK_1, 12_345L))

        assertEquals(loaded, seeked, "seek is a pure action - the real position update arrives via the next DeckTransportSynced tick, not this command")
    }

    // ---- Story 8.2: the owner grid/cue editor's four write commands are pure pass-through
    // ---- records (the DeckSeekRequested precedent) — the real guarded write runs in
    // ---- MixerController's owner entry points; the reducer never touches any state.

    @Test
    fun `the four owner-document commands are pure pass-throughs with no state change (Story 8_2)`() {
        val loaded = MixerReducer.reduce(
            MixerState(),
            Command.DeckTrackLoaded(DeckId.DECK_1, 1L, "T"),
        )

        val calibrationRequested = MixerReducer.reduce(
            loaded,
            Command.OwnerGridCalibrationRequested(
                1L,
                OwnerGridCalibrationRequest(
                    anchorFrame = 4_500L,
                    intervalFrames = 22_500L,
                    primitivesApplied = listOf(OwnerCalibrationPrimitive.BAR_INDEX_NUDGE),
                ),
            ),
        )
        assertEquals(loaded, calibrationRequested, "the calibration request is a pipeline record; the real write is the controller's")

        val calibrationCleared = MixerReducer.reduce(loaded, Command.OwnerGridCalibrationCleared(1L))
        assertEquals(loaded, calibrationCleared)

        val cueRequested = MixerReducer.reduce(loaded, Command.OwnerCueRequested(1L, 100_000L))
        assertEquals(loaded, cueRequested)

        val cueCleared = MixerReducer.reduce(loaded, Command.OwnerCueCleared(1L))
        assertEquals(loaded, cueCleared)
    }

    @Test
    fun `SelectTransportDeck sets transportTargetDeckId without touching any deck`() {
        val state = MixerState()
        val selected = MixerReducer.reduce(state, Command.SelectTransportDeck(DeckId.DECK_2))
        assertEquals(DeckId.DECK_2, selected.transportTargetDeckId)
        assertEquals(DeckState(id = DeckId.DECK_1), selected.decks.getValue(DeckId.DECK_1), "SelectTransportDeck is state-level only")
        assertEquals(DeckState(id = DeckId.DECK_2), selected.decks.getValue(DeckId.DECK_2), "SelectTransportDeck is state-level only")
    }

    @Test
    fun `SelectTransportDeck retargets an existing override`() {
        val selected = MixerReducer.reduce(MixerState(), Command.SelectTransportDeck(DeckId.DECK_2))
        val retargeted = MixerReducer.reduce(selected, Command.SelectTransportDeck(DeckId.DECK_1))
        assertEquals(DeckId.DECK_1, retargeted.transportTargetDeckId, "the second selection overwrites the first")
    }

    @Test
    fun `DeckStopped clears a transportTargetDeckId pointing at that deck`() {
        val state = MixerReducer.reduce(MixerState(), Command.SelectTransportDeck(DeckId.DECK_1))
        val stopped = MixerReducer.reduce(state, Command.DeckStopped(DeckId.DECK_1))
        assertEquals(null, stopped.transportTargetDeckId, "a stopped deck must not keep a stale override")

        val otherStopped = MixerReducer.reduce(state, Command.DeckStopped(DeckId.DECK_2))
        assertEquals(DeckId.DECK_1, otherStopped.transportTargetDeckId, "stopping the OTHER deck must not clear the target")
    }

    @Test
    fun `DeckTransportSynced at end-of-stream clears a transportTargetDeckId pointing at that deck`() {
        val state = MixerReducer.reduce(MixerState(), Command.SelectTransportDeck(DeckId.DECK_1))
        val eos = MixerReducer.reduce(
            state,
            Command.DeckTransportSynced(DeckId.DECK_1, DeckTransportState.STOPPED, lastError = null, isAtEndOfStream = true),
        )
        assertEquals(null, eos.transportTargetDeckId, "natural end-of-stream must clear the override like DeckStopped")

        val midPlay = MixerReducer.reduce(
            state,
            Command.DeckTransportSynced(DeckId.DECK_1, DeckTransportState.PLAYING, lastError = null, isAtEndOfStream = false),
        )
        assertEquals(DeckId.DECK_1, midPlay.transportTargetDeckId, "a non-EOS sync must leave the override in place")
    }

    @Test
    fun `commands for one deck never affect the other deck`() {
        val state = MixerReducer.reduce(MixerState(), Command.DeckTrackLoaded(DeckId.DECK_1, 1L, "Deck 1 track"))
        assertEquals(DeckState(id = DeckId.DECK_2), state.decks.getValue(DeckId.DECK_2))
    }

    @Test
    fun `user-initiated DeckEqChanged updates the correct band and clears only that band's automation flag`() {
        val state = MixerReducer.reduce(MixerState(), Command.DeckEqChanged(DeckId.DECK_1, EqBand.BASS, 0.75f, isUserInitiated = true))
        val deck = state.decks.getValue(DeckId.DECK_1)
        assertEquals(0.75f, deck.eq.bass)
        assertEquals(0.5f, deck.eq.mid, "other bands must be untouched")
        assertEquals(0.5f, deck.eq.treble, "other bands must be untouched")
        assertEquals(false, deck.automationEngaged.getValue(ControlId.EQ_BASS))
        assertEquals(false, deck.automationEngaged.getValue(ControlId.EQ_MID), "other controls' flags must be untouched")
        assertEquals(false, deck.automationEngaged.getValue(ControlId.EQ_TREBLE), "other controls' flags must be untouched")
    }

    @Test
    fun `automation-initiated DeckEqChanged updates the value and sets the automation flag (AC-2 pipeline-level proof - no production caller dispatches isUserInitiated=false this story)`() {
        val state = MixerReducer.reduce(MixerState(), Command.DeckEqChanged(DeckId.DECK_1, EqBand.TREBLE, 0.2f, isUserInitiated = false))
        val deck = state.decks.getValue(DeckId.DECK_1)
        assertEquals(0.2f, deck.eq.treble)
        assertEquals(true, deck.automationEngaged.getValue(ControlId.EQ_TREBLE))
    }

    @Test
    fun `DeckEqChanged coerces out-of-range values into 0f-1f`() {
        val state = MixerReducer.reduce(MixerState(), Command.DeckEqChanged(DeckId.DECK_1, EqBand.MID, 1.5f, isUserInitiated = true))
        assertEquals(1f, state.decks.getValue(DeckId.DECK_1).eq.mid)

        val negative = MixerReducer.reduce(MixerState(), Command.DeckEqChanged(DeckId.DECK_1, EqBand.MID, -0.5f, isUserInitiated = true))
        assertEquals(0f, negative.decks.getValue(DeckId.DECK_1).eq.mid)
    }

    @Test
    fun `EqAutomationResumed sets the automation flag true without touching the eq value`() {
        val userMoved = MixerReducer.reduce(MixerState(), Command.DeckEqChanged(DeckId.DECK_1, EqBand.BASS, 0.9f, isUserInitiated = true))
        assertEquals(false, userMoved.decks.getValue(DeckId.DECK_1).automationEngaged.getValue(ControlId.EQ_BASS))

        val resumed = MixerReducer.reduce(userMoved, Command.EqAutomationResumed(DeckId.DECK_1, EqBand.BASS))
        val deck = resumed.decks.getValue(DeckId.DECK_1)
        assertEquals(true, deck.automationEngaged.getValue(ControlId.EQ_BASS))
        assertEquals(0.9f, deck.eq.bass, "resume must never change the value - there is no automation target to ramp toward yet")
    }

    @Test
    fun `MasterVolumeChanged updates masterVolume, coerces out-of-range input, and never touches any deck's eq or automationEngaged`() {
        val state = MixerReducer.reduce(MixerState(), Command.MasterVolumeChanged(0.3f))
        assertEquals(0.3f, state.masterVolume)
        assertEquals(DeckState(id = DeckId.DECK_1), state.decks.getValue(DeckId.DECK_1))
        assertEquals(DeckState(id = DeckId.DECK_2), state.decks.getValue(DeckId.DECK_2))

        val coercedHigh = MixerReducer.reduce(MixerState(), Command.MasterVolumeChanged(2f))
        assertEquals(1f, coercedHigh.masterVolume)
        val coercedLow = MixerReducer.reduce(MixerState(), Command.MasterVolumeChanged(-1f))
        assertEquals(0f, coercedLow.masterVolume)
    }

    @Test
    fun `user-initiated DeckTempoChanged updates tempo (coerced to TEMPO_MIN-TEMPO_MAX) and clears the TEMPO flag`() {
        val state = MixerReducer.reduce(MixerState(), Command.DeckTempoChanged(DeckId.DECK_1, 1.04f, isUserInitiated = true))
        val deck = state.decks.getValue(DeckId.DECK_1)
        assertEquals(1.04f, deck.tempo)
        assertEquals(false, deck.automationEngaged.getValue(ControlId.TEMPO))

        val tooHigh = MixerReducer.reduce(MixerState(), Command.DeckTempoChanged(DeckId.DECK_1, 5f, isUserInitiated = true))
        assertEquals(Command.TEMPO_MAX, tooHigh.decks.getValue(DeckId.DECK_1).tempo)
        val tooLow = MixerReducer.reduce(MixerState(), Command.DeckTempoChanged(DeckId.DECK_1, 0.1f, isUserInitiated = true))
        assertEquals(Command.TEMPO_MIN, tooLow.decks.getValue(DeckId.DECK_1).tempo)
    }

    @Test
    fun `the reducer range covers every picker-admitted lock ratio unclipped - Story 5_5`() {
        // Story 5.5 regression (D1, code review 2026-09-27): the picker admits any candidate within
        // ±10% of the playing BPM (BPM_TOLERANCE_FRACTION), and the auto-lock lands at
        // playingBpm/chosenBpm. So the extreme ADMITTED locks are the RECIPROCALS of the band edges:
        // chosen = playing * 1.10 -> lock = 1/1.10 ~ 0.9091 (slowest); chosen = playing * 0.90 ->
        // lock = 1/0.90 ~ 1.1112 (fastest). The reducer's TEMPO_MIN/TEMPO_MAX are exactly those two
        // reciprocals, so both extremes pass through unclipped — the naive 0.90/1.10 window would
        // cut the fastest admitted lock to 1.10 (~1% off-beat) and the AC's "any lock inside the
        // strict band rides unclipped" would be violated on the fast side.
        val slowestAdmitted = 1f / (1f + HarmonicBpmPicker.BPM_TOLERANCE_FRACTION)
        val fastestAdmitted = 1f / (1f - HarmonicBpmPicker.BPM_TOLERANCE_FRACTION)
        val slow = MixerReducer.reduce(MixerState(), Command.DeckTempoChanged(DeckId.DECK_1, slowestAdmitted, isUserInitiated = false))
        assertEquals(slowestAdmitted, slow.decks.getValue(DeckId.DECK_1).tempo)
        val fast = MixerReducer.reduce(MixerState(), Command.DeckTempoChanged(DeckId.DECK_1, fastestAdmitted, isUserInitiated = false))
        assertEquals(fastestAdmitted, fast.decks.getValue(DeckId.DECK_1).tempo)

        // Just outside the strict band the clamp cuts to the reciprocal bounds themselves.
        val slowClipped = MixerReducer.reduce(MixerState(), Command.DeckTempoChanged(DeckId.DECK_1, 1.20f, isUserInitiated = false))
        assertEquals(Command.TEMPO_MAX, slowClipped.decks.getValue(DeckId.DECK_1).tempo)
        val fastClipped = MixerReducer.reduce(MixerState(), Command.DeckTempoChanged(DeckId.DECK_1, 0.80f, isUserInitiated = false))
        assertEquals(Command.TEMPO_MIN, fastClipped.decks.getValue(DeckId.DECK_1).tempo)
    }

    @Test
    fun `automation-initiated DeckTempoChanged updates the value and sets the flag (AC-2 pipeline-level proof - no production caller dispatches isUserInitiated=false this story)`() {
        val state = MixerReducer.reduce(MixerState(), Command.DeckTempoChanged(DeckId.DECK_1, 0.95f, isUserInitiated = false))
        val deck = state.decks.getValue(DeckId.DECK_1)
        assertEquals(0.95f, deck.tempo)
        assertEquals(true, deck.automationEngaged.getValue(ControlId.TEMPO))
    }

    @Test
    fun `TempoAutomationResumed sets the flag true without touching tempo`() {
        val userMoved = MixerReducer.reduce(MixerState(), Command.DeckTempoChanged(DeckId.DECK_1, 1.06f, isUserInitiated = true))
        val resumed = MixerReducer.reduce(userMoved, Command.TempoAutomationResumed(DeckId.DECK_1))
        val deck = resumed.decks.getValue(DeckId.DECK_1)
        assertEquals(true, deck.automationEngaged.getValue(ControlId.TEMPO))
        assertEquals(1.06f, deck.tempo, "resume must never change the value")
    }

    @Test
    fun `DeckJogNudged updates jogPhaseOffset with wraparound and always clears the PHASE flag`() {
        val state = MixerReducer.reduce(MixerState(), Command.DeckJogNudged(DeckId.DECK_1, 0.1f))
        var deck = state.decks.getValue(DeckId.DECK_1)
        assertFloatEquals(0.1f, deck.jogPhaseOffset)
        assertEquals(false, deck.automationEngaged.getValue(ControlId.PHASE))

        // Wraps past 1.0 back toward 0.
        var wrapped = MixerReducer.reduce(MixerState(decks = mapOf(
            DeckId.DECK_1 to DeckState(id = DeckId.DECK_1, jogPhaseOffset = 0.95f),
            DeckId.DECK_2 to DeckState(id = DeckId.DECK_2),
        )), Command.DeckJogNudged(DeckId.DECK_1, 0.1f))
        deck = wrapped.decks.getValue(DeckId.DECK_1)
        assertFloatEquals(0.05f, deck.jogPhaseOffset)

        // A negative delta wraps toward 1.0, never negative.
        wrapped = MixerReducer.reduce(MixerState(decks = mapOf(
            DeckId.DECK_1 to DeckState(id = DeckId.DECK_1, jogPhaseOffset = 0.05f),
            DeckId.DECK_2 to DeckState(id = DeckId.DECK_2),
        )), Command.DeckJogNudged(DeckId.DECK_1, -0.1f))
        deck = wrapped.decks.getValue(DeckId.DECK_1)
        assertFloatEquals(0.95f, deck.jogPhaseOffset)
        assertTrue(deck.jogPhaseOffset >= 0f, "phase must never go negative")
    }

    @Test
    fun `PhaseAutomationResumed sets the flag true without touching jogPhaseOffset`() {
        val nudged = MixerReducer.reduce(MixerState(), Command.DeckJogNudged(DeckId.DECK_1, 0.2f))
        val resumed = MixerReducer.reduce(nudged, Command.PhaseAutomationResumed(DeckId.DECK_1))
        val deck = resumed.decks.getValue(DeckId.DECK_1)
        assertEquals(true, deck.automationEngaged.getValue(ControlId.PHASE))
        assertFloatEquals(0.2f, deck.jogPhaseOffset)
    }

    @Test
    fun `DeckTempoChanged and DeckJogNudged never affect each other's control flag or the EQ-master-volume fields`() {
        val tempoChanged = MixerReducer.reduce(MixerState(), Command.DeckTempoChanged(DeckId.DECK_1, 1.03f, isUserInitiated = true))
        assertEquals(false, tempoChanged.decks.getValue(DeckId.DECK_1).automationEngaged.getValue(ControlId.PHASE), "tempo change must not touch PHASE's flag (stays at its untouched default)")

        val jogNudged = MixerReducer.reduce(MixerState(), Command.DeckJogNudged(DeckId.DECK_1, 0.1f))
        val deck = jogNudged.decks.getValue(DeckId.DECK_1)
        assertEquals(false, deck.automationEngaged.getValue(ControlId.TEMPO), "jog nudge must not touch TEMPO's flag (stays at its untouched default)")
        assertEquals(1.0f, deck.tempo, "jog nudge must not touch the tempo value")
        assertEquals(EqState(), deck.eq, "jog/tempo commands must not touch EQ")
    }

    @Test
    fun `CrossfaderChanged updates MixerState-crossfader, coerces out-of-range input, and never touches any deck`() {
        val state = MixerReducer.reduce(MixerState(), Command.CrossfaderChanged(0.7f))
        assertEquals(0.7f, state.crossfader)
        assertEquals(DeckState(id = DeckId.DECK_1), state.decks.getValue(DeckId.DECK_1))
        assertEquals(DeckState(id = DeckId.DECK_2), state.decks.getValue(DeckId.DECK_2))

        val coercedHigh = MixerReducer.reduce(MixerState(), Command.CrossfaderChanged(2f))
        assertEquals(1f, coercedHigh.crossfader)
        val coercedLow = MixerReducer.reduce(MixerState(), Command.CrossfaderChanged(-1f))
        assertEquals(0f, coercedLow.crossfader)
    }

    @Test
    fun `the default mix window is 16 bars and MixWindowChanged snaps to the nearest allowed value touching no deck`() {
        assertEquals(16, MixerState().mixWindowBars, "FR-3.5: the default mix window is 16 bars")

        val state = MixerReducer.reduce(MixerState(), Command.MixWindowChanged(32))
        assertEquals(32, state.mixWindowBars)
        assertEquals(DeckState(id = DeckId.DECK_1), state.decks.getValue(DeckId.DECK_1), "global command must not touch decks")
        assertEquals(DeckState(id = DeckId.DECK_2), state.decks.getValue(DeckId.DECK_2))

        // Out-of-set values snap to the NEAREST allowed entry (defensive; the UI also restricts).
        assertEquals(16, MixerReducer.reduce(MixerState(), Command.MixWindowChanged(16)).mixWindowBars)
        assertEquals(64, MixerReducer.reduce(MixerState(), Command.MixWindowChanged(64)).mixWindowBars, "exact match at the new ceiling")
        assertEquals(32, MixerReducer.reduce(MixerState(), Command.MixWindowChanged(25)).mixWindowBars, "25 is nearer 32 than 16")
        assertEquals(64, MixerReducer.reduce(MixerState(), Command.MixWindowChanged(80)).mixWindowBars, "80 is nearer 64 than 32")
        // Code review 2026-09-03: the rewritten test lost the original's snap-DOWN coverage (it only
        // had 2 snap-UP examples) - restore it with a between-value nearer the LOWER tier.
        assertEquals(16, MixerReducer.reduce(MixerState(), Command.MixWindowChanged(20)).mixWindowBars, "20 is nearer 16 than 32 - a genuine snap-down")
    }

    @Test
    fun `SessionRestored snaps an out-of-list mixWindowBars to the nearest currently-allowed value (code review 2026-09-03)`() {
        // Simulates a session persisted under a prior ALLOWED_MIX_WINDOW_BARS list (e.g. Story 3.9's
        // old [4, 8, 16]) - 8 is no longer in the current [16, 32, 64] list. A bare wholesale replace
        // would leave no MixWindowChip showing as selected (AD-3 bidirectional true-state violation).
        val restored = MixerState(mixWindowBars = 8)

        val state = MixerReducer.reduce(MixerState(), Command.SessionRestored(restored))

        assertEquals(16, state.mixWindowBars, "8 is nearer 16 than 32 or 64 - must snap, never restore an unrepresentable value")
    }

    @Test
    fun `DeckTransportSynced always writes positionFrames and totalFrames unconditionally`() {
        val synced = MixerReducer.reduce(
            MixerState(),
            Command.DeckTransportSynced(
                DeckId.DECK_1,
                DeckTransportState.PLAYING,
                lastError = null,
                isAtEndOfStream = false,
                positionFrames = 48_000L,
                totalFrames = 480_000L,
            ),
        )
        val deck = synced.decks.getValue(DeckId.DECK_1)
        assertEquals(48_000L, deck.positionFrames)
        assertEquals(480_000L, deck.totalFrames)
    }

    @Test
    fun `DeckTransportSynced position-total fields are isolated from the other fields it already covers`() {
        // A synced update with a fresh position/total must not disturb an existing, unrelated
        // status message (mirrors the existing lastError-isolation test's spirit).
        val messaged = MixerReducer.reduce(MixerState(), Command.DeckMessage(DeckId.DECK_1, Command.ANALYZING_MESSAGE))
        val synced = MixerReducer.reduce(
            messaged,
            Command.DeckTransportSynced(
                DeckId.DECK_1,
                DeckTransportState.PLAYING,
                lastError = null,
                isAtEndOfStream = false,
                positionFrames = 1_000L,
                totalFrames = 2_000L,
            ),
        )
        val deck = synced.decks.getValue(DeckId.DECK_1)
        assertEquals(Command.ANALYZING_MESSAGE, deck.statusMessage, "position/total sync must not clobber an unrelated status message")
        assertEquals(1_000L, deck.positionFrames)
        assertEquals(2_000L, deck.totalFrames)
    }

    @Test
    fun `user-initiated DeckGainChanged writes gain coerced to 0f-1f and clears only the GAIN flag`() {
        val state = MixerReducer.reduce(MixerState(), Command.DeckGainChanged(DeckId.DECK_1, 0.25f, isUserInitiated = true))
        val deck = state.decks.getValue(DeckId.DECK_1)
        assertEquals(0.25f, deck.gain)
        assertEquals(false, deck.automationEngaged.getValue(ControlId.GAIN), "a user move must clear the GAIN automation-engaged flag")

        // A user hold REPLACES the envelope mirror (the fader draws the held absolute value; a stale
        // automation ramp must not linger in state) — but only for user-initiated moves.
        val withMirror = MixerReducer.reduce(
            MixerReducer.reduce(MixerState(), Command.GainAutomationResumed(DeckId.DECK_1)),
            Command.DeckGainEnvelopeChanged(DeckId.DECK_1, GainRamp(0L, 1_000L, 0.5f, 1f)),
        )
        val held = MixerReducer.reduce(withMirror, Command.DeckGainChanged(DeckId.DECK_1, 0.25f, isUserInitiated = true))
        assertEquals(null, held.decks.getValue(DeckId.DECK_1).gainEnvelope, "a user hold must clear the envelope mirror")

        val tooHigh = MixerReducer.reduce(MixerState(), Command.DeckGainChanged(DeckId.DECK_1, 2f, isUserInitiated = true))
        assertEquals(1f, tooHigh.decks.getValue(DeckId.DECK_1).gain)
        val tooLow = MixerReducer.reduce(MixerState(), Command.DeckGainChanged(DeckId.DECK_1, -0.5f, isUserInitiated = true))
        assertEquals(0f, tooLow.decks.getValue(DeckId.DECK_1).gain)

        val other = state.decks.getValue(DeckId.DECK_2)
        assertEquals(DeckState(id = DeckId.DECK_2), other, "commands for one deck never affect the other deck")
    }

    @Test
    fun `DeckGainChanged fails closed to identity on NaN input`() {
        val state = MixerReducer.reduce(MixerState(), Command.DeckGainChanged(DeckId.DECK_1, Float.NaN, isUserInitiated = true))
        val deck = state.decks.getValue(DeckId.DECK_1)
        assertEquals(1f, deck.gain, "NaN must never reach MixerState.gain - the render graph would multiply by it")
    }

    @Test
    fun `automation-flag DeckGainChanged engages the GAIN flag (pipeline-level proof - production uses the glide with isUserInitiated true)`() {
        // The resume glide deliberately dispatches isUserInitiated = true so the flag stays low and the
        // fader draws its gliding `gain` without the automation glow mid-hand-back; this branch covers
        // what a real automation write would do (AD-3-consistent, symmetrical with EQ/TEMPO).
        val state = MixerReducer.reduce(MixerState(), Command.DeckGainChanged(DeckId.DECK_1, 0.6f, isUserInitiated = false))
        val deck = state.decks.getValue(DeckId.DECK_1)
        assertEquals(0.6f, deck.gain)
        assertEquals(true, deck.automationEngaged.getValue(ControlId.GAIN))
    }

    @Test
    fun `GainAutomationResumed sets the GAIN flag true without touching gain`() {
        val userMoved = MixerReducer.reduce(MixerState(), Command.DeckGainChanged(DeckId.DECK_1, 0.2f, isUserInitiated = true))
        assertEquals(false, userMoved.decks.getValue(DeckId.DECK_1).automationEngaged.getValue(ControlId.GAIN))

        val resumed = MixerReducer.reduce(userMoved, Command.GainAutomationResumed(DeckId.DECK_1))
        val deck = resumed.decks.getValue(DeckId.DECK_1)
        assertEquals(true, deck.automationEngaged.getValue(ControlId.GAIN), "resume means automation drives the gain again - the glow returns")
        assertEquals(0.2f, deck.gain, "resume is a mirror/flag command for the UI - it never writes a value")
    }

    @Test
    fun `DeckGainEnvelopeChanged mirrors the ramp without touching gain or the flag`() {
        val ramp = GainRamp(startFrame = 48_000L, endFrame = 96_000L, startGain = 0f, endGain = 1f)
        val armed = MixerReducer.reduce(MixerState(), Command.GainAutomationResumed(DeckId.DECK_1))
        val mirrored = MixerReducer.reduce(armed, Command.DeckGainEnvelopeChanged(DeckId.DECK_1, ramp))
        val deck = mirrored.decks.getValue(DeckId.DECK_1)
        assertEquals(ramp, deck.gainEnvelope)
        assertEquals(1f, deck.gain, "the envelope mirror must never write the deck's gain value")
        assertEquals(true, deck.automationEngaged.getValue(ControlId.GAIN), "a mirror must never touch the flag")

        val cleared = MixerReducer.reduce(mirrored, Command.DeckGainEnvelopeChanged(DeckId.DECK_1, null))
        assertEquals(null, cleared.decks.getValue(DeckId.DECK_1).gainEnvelope, "null clears the mirror (revokeAllEnvelopes hand-back)")
    }

    @Test
    fun `DeckTrackLoaded resets a residual gain to identity, clears the envelope mirror and the GAIN flag`() {
        var state = MixerReducer.reduce(MixerState(), Command.DeckGainChanged(DeckId.DECK_1, 0.3f, isUserInitiated = true))
        state = MixerReducer.reduce(state, Command.DeckGainEnvelopeChanged(DeckId.DECK_1, GainRamp(0L, 1L, 0.3f, 1f)))
        val loaded = MixerReducer.reduce(state, Command.DeckTrackLoaded(DeckId.DECK_1, 43L, "T2"))
        val deck = loaded.decks.getValue(DeckId.DECK_1)
        assertEquals(1f, deck.gain, "a freshly-loaded track must start at unity gain (parity with DeckStopped/EOS)")
        assertEquals(null, deck.gainEnvelope, "a load must not carry a stale transition envelope mirror forward")
        assertEquals(false, deck.automationEngaged.getValue(ControlId.GAIN))
    }

    @Test
    fun `DeckStopped resets gain, the envelope mirror and the GAIN flag`() {
        var state = MixerReducer.reduce(MixerState(), Command.DeckGainChanged(DeckId.DECK_1, 0.4f, isUserInitiated = true))
        state = MixerReducer.reduce(state, Command.GainAutomationResumed(DeckId.DECK_1))
        state = MixerReducer.reduce(state, Command.DeckGainEnvelopeChanged(DeckId.DECK_1, GainRamp(0L, 1L, 0.4f, 1f)))
        val stopped = MixerReducer.reduce(state, Command.DeckStopped(DeckId.DECK_1))
        val deck = stopped.decks.getValue(DeckId.DECK_1)
        assertEquals(1f, deck.gain)
        assertEquals(null, deck.gainEnvelope)
        assertEquals(false, deck.automationEngaged.getValue(ControlId.GAIN))
    }

    @Test
    fun `DeckTransportSynced at end-of-stream resets gain, the envelope mirror and the GAIN flag`() {
        var state = MixerReducer.reduce(MixerState(), Command.DeckGainChanged(DeckId.DECK_1, 0.5f, isUserInitiated = true))
        state = MixerReducer.reduce(state, Command.GainAutomationResumed(DeckId.DECK_1))
        // EOS reset only runs with a loaded track (the `nowPlayingTrackId != null` gate) - mirror
        // the load first, exactly like the pre-existing EOS identity tests do.
        state = MixerReducer.reduce(state, Command.DeckTrackLoaded(DeckId.DECK_1, 7L, "Track"))
        state = MixerReducer.reduce(state, Command.DeckGainEnvelopeChanged(DeckId.DECK_1, GainRamp(0L, 1_000L, 0.5f, 1f)))
        val eos = MixerReducer.reduce(
            state,
            Command.DeckTransportSynced(DeckId.DECK_1, DeckTransportState.STOPPED, lastError = null, isAtEndOfStream = true),
        )
        val deck = eos.decks.getValue(DeckId.DECK_1)
        assertEquals(1f, deck.gain, "end-of-stream must hand the deck back to unity gain like DeckStopped")
        assertEquals(null, deck.gainEnvelope)
        assertEquals(false, deck.automationEngaged.getValue(ControlId.GAIN))
    }

    @Test
    fun `SessionRestored defaults a missing GAIN automation flag and clears a stale gainEnvelope mirror`() {
        val restored = MixerState(
            decks = mapOf(
                DeckId.DECK_1 to DeckState(
                    id = DeckId.DECK_1,
                    gain = 1f,
                    gainEnvelope = GainRamp(startFrame = 0L, endFrame = 1_000L, startGain = 0.2f, endGain = 1f),
                ),
                DeckId.DECK_2 to DeckState(id = DeckId.DECK_2),
            ),
        )
        val state = MixerReducer.reduce(MixerState(), Command.SessionRestored(restored))
        val deck1 = state.decks.getValue(DeckId.DECK_1)
        assertEquals(false, deck1.automationEngaged.getValue(ControlId.GAIN), "session restore must never claim automation is engaged - the loop re-arms fresh")
        assertEquals(null, deck1.gainEnvelope, "render envelopes are never restored - the render graph re-publishes live ramps only")

        val deck2 = state.decks.getValue(DeckId.DECK_2)
        assertEquals(DeckState(id = DeckId.DECK_2), deck2, "an untouched deck must survive restore normalization intact")
    }

    @Test
    fun `ResetDecks resets both decks and the crossfader, disengages auto-DJ, and never touches masterVolume or mixWindowBars`() {
        val state = MixerState(
            masterVolume = 0.4f,
            crossfader = 0.8f,
            mixWindowBars = 32,
            autoDjEngaged = true,
            // A stale transport override must be cleared — both decks are stopped, nothing left to target.
            transportTargetDeckId = DeckId.DECK_2,
            lastActiveDeckId = DeckId.DECK_1,
            decks = mapOf(
                DeckId.DECK_1 to DeckState(
                    id = DeckId.DECK_1,
                    transportState = DeckTransportState.PLAYING,
                    nowPlayingTrackId = 1L,
                    nowPlayingTitle = "A",
                    nowPlayingArtist = "Artist A",
                    statusMessage = "some message",
                    eq = EqState(bass = 0.9f),
                    gain = 0.3f,
                    gainEnvelope = GainRamp(startFrame = 0L, endFrame = 1_000L, startGain = 0.3f, endGain = 1f),
                    tempo = 0.94f,
                    jogPhaseOffset = 0.2f,
                    automationEngaged = ControlId.entries.associateWith { true },
                    positionFrames = 48_000L,
                    totalFrames = 480_000L,
                    bpm = 128f,
                    beatGrid = BeatGrid(startFrame = 0L, intervalFrames = 22_500L),
                ),
                DeckId.DECK_2 to DeckState(
                    id = DeckId.DECK_2,
                    transportState = DeckTransportState.PAUSED,
                    nowPlayingTrackId = 2L,
                    nowPlayingTitle = "B",
                    statusMessage = Command.ANALYZING_MESSAGE,
                    eq = EqState(treble = 0.2f),
                    gain = 0.6f,
                    tempo = 1.06f,
                    jogPhaseOffset = 0.5f,
                    positionFrames = 1_000L,
                    totalFrames = 200_000L,
                ),
            ),
        )

        val reset = MixerReducer.reduce(state, Command.ResetDecks)

        val deck1 = reset.decks.getValue(DeckId.DECK_1)
        assertEquals(DeckTransportState.STOPPED, deck1.transportState)
        assertEquals(null, deck1.nowPlayingTrackId)
        assertEquals(null, deck1.nowPlayingTitle)
        assertEquals(null, deck1.nowPlayingArtist)
        assertEquals("", deck1.statusMessage)
        assertEquals(EqState(), deck1.eq, "a reset must return EQ to flat")
        assertEquals(1f, deck1.gain)
        assertEquals(null, deck1.gainEnvelope, "a reset must clear the envelope mirror")
        assertEquals(1f, deck1.tempo, "a reset must return tempo to identity")
        assertEquals(0f, deck1.jogPhaseOffset)
        assertTrue(deck1.automationEngaged.values.all { !it }, "a reset is a hard hand-back of every control")
        assertEquals(0L, deck1.positionFrames)
        assertEquals(-1L, deck1.totalFrames, "a reset returns totalFrames to a fresh deck's -1 (no stale duration survives - review decision 2026-09-15)")
        assertEquals(null, deck1.bpm)
        assertEquals(null, deck1.beatGrid)

        val deck2 = reset.decks.getValue(DeckId.DECK_2)
        assertEquals(DeckTransportState.STOPPED, deck2.transportState)
        assertEquals(null, deck2.nowPlayingTrackId)
        assertEquals(null, deck2.nowPlayingTitle)
        assertEquals("", deck2.statusMessage)
        assertEquals(EqState(), deck2.eq, "a reset must return EQ to flat on both decks")
        assertEquals(1f, deck2.gain)
        assertEquals(null, deck2.gainEnvelope)
        assertEquals(1f, deck2.tempo)
        assertEquals(0f, deck2.jogPhaseOffset)
        assertTrue(deck2.automationEngaged.values.all { !it })
        assertEquals(0L, deck2.positionFrames)
        assertEquals(-1L, deck2.totalFrames)
        assertEquals(null, deck2.bpm)
        assertEquals(null, deck2.beatGrid)

        assertEquals(0.5f, reset.crossfader, "a reset returns the crossfader to center")
        assertEquals(null, reset.transportTargetDeckId, "no deck is targeted after both decks stop")
        // Deliberately untouched (Story 2.27, AD-21) except the review-decided disengage: master
        // volume is user-only, the BARS preference survives; auto-DJ is deterministically
        // disengaged by the reset (2026-09-15 user decision — the reducer owns it so every
        // interrupt/arm-release ordering converges on the same end state).
        assertEquals(0.4f, reset.masterVolume, "master volume is user-only - a reset must never touch it")
        assertEquals(32, reset.mixWindowBars, "the user's BARS preference survives a reset")
        assertEquals(false, reset.autoDjEngaged, "a reset deterministically disengages the auto-DJ (review decision 2026-09-15)")
        assertEquals(DeckId.DECK_1, reset.lastActiveDeckId, "lastActiveDeckId carries forward untouched like every non-transport command")
    }

    @Test
    fun `ResetDecks is idempotent on an already-fresh state`() {
        val state = MixerState(masterVolume = 0.7f, mixWindowBars = 64)
        val once = MixerReducer.reduce(state, Command.ResetDecks)
        val twice = MixerReducer.reduce(once, Command.ResetDecks)

        assertEquals(once, twice, "resetting an already-reset state must be a no-op on every field")
        assertEquals(state.decks.getValue(DeckId.DECK_1).copy(transportState = DeckTransportState.STOPPED), once.decks.getValue(DeckId.DECK_1))
        assertEquals(0.7f, twice.masterVolume, "master volume must survive even repeated resets")
        assertEquals(64, twice.mixWindowBars)
        assertEquals(0.5f, twice.crossfader)
    }

    @Test
    fun `SyncToPlaying locks the freed deck's tempo onto the playing deck's effective BPM`() {
        val state = MixerState(
            decks = mapOf(
                // DECK_1 is playing at bpm=174, tempo=1.0 -> effective 174.0 BPM (the reference).
                DeckId.DECK_1 to DeckState(id = DeckId.DECK_1, transportState = DeckTransportState.PLAYING, bpm = 174f, tempo = 1.0f),
                // DECK_2 is the freed/next deck at a nearby raw bpm (within DJ-standard tolerance,
                // so the locked ratio stays inside [Command.TEMPO_MIN, Command.TEMPO_MAX]) - it
                // must lock onto the playing deck's effective BPM: lockedTempo = 174 / 165 ≈ 1.0545.
                DeckId.DECK_2 to DeckState(id = DeckId.DECK_2, transportState = DeckTransportState.PAUSED, bpm = 165f, tempo = 1.0f),
            ),
        )

        val result = MixerReducer.reduce(state, Command.SyncToPlaying(DeckId.DECK_2))

        val deck2 = result.decks.getValue(DeckId.DECK_2)
        assertEquals(174f * 1.0f / 165f, deck2.tempo, 0.0001f, "the freed deck's tempo must lock onto the playing deck's effective BPM ratio")
        assertEquals(true, deck2.automationEngaged.getValue(ControlId.TEMPO), "a sync is an auto-lock (isUserInitiated = false), same as armCommittedTransition's own lock")
        // Untouched: this is exactly Command.DeckTempoChanged(DECK_2, lockedTempo, isUserInitiated = false)'s
        // effect - the playing deck (DECK_1) itself is never touched by a sync.
        val deck1 = result.decks.getValue(DeckId.DECK_1)
        assertEquals(1.0f, deck1.tempo)
        assertEquals(false, deck1.automationEngaged.getValue(ControlId.TEMPO))
    }

    @Test
    fun `SyncToPlaying accounts for the playing deck's own tempo, not just its raw bpm`() {
        // DECK_1 playing at raw bpm=165, but already tempo-adjusted to 1.05 -> effective 173.25.
        val state = MixerState(
            decks = mapOf(
                DeckId.DECK_1 to DeckState(id = DeckId.DECK_1, transportState = DeckTransportState.PLAYING, bpm = 165f, tempo = 1.05f),
                DeckId.DECK_2 to DeckState(id = DeckId.DECK_2, transportState = DeckTransportState.STOPPED, bpm = 174f, tempo = 1.0f),
            ),
        )

        val result = MixerReducer.reduce(state, Command.SyncToPlaying(DeckId.DECK_2))

        val expectedLockedTempo = 165f * 1.05f / 174f
        assertEquals(expectedLockedTempo, result.decks.getValue(DeckId.DECK_2).tempo, 0.0001f)
    }

    @Test
    fun `SyncToPlaying is a no-op when the target deck is the one actually playing`() {
        val state = MixerState(
            decks = mapOf(
                DeckId.DECK_1 to DeckState(id = DeckId.DECK_1, transportState = DeckTransportState.PLAYING, bpm = 174f, tempo = 1.0f),
                DeckId.DECK_2 to DeckState(id = DeckId.DECK_2, transportState = DeckTransportState.PAUSED, bpm = 140f, tempo = 1.0f),
            ),
        )

        // Tapping DECK_1's own SYNC label while DECK_1 is the playing deck must do nothing
        // (AC-3: the playing deck is the reference, it never syncs to itself).
        val result = MixerReducer.reduce(state, Command.SyncToPlaying(DeckId.DECK_1))

        assertEquals(state, result, "a sync targeting the currently-playing deck must be a complete no-op")
    }

    @Test
    fun `SyncToPlaying is a no-op when either deck has no resolved BPM`() {
        val bothPresentButTargetMissing = MixerState(
            decks = mapOf(
                DeckId.DECK_1 to DeckState(id = DeckId.DECK_1, transportState = DeckTransportState.PLAYING, bpm = 174f, tempo = 1.0f),
                DeckId.DECK_2 to DeckState(id = DeckId.DECK_2, transportState = DeckTransportState.PAUSED, bpm = null, tempo = 1.0f),
            ),
        )
        assertEquals(
            bothPresentButTargetMissing,
            MixerReducer.reduce(bothPresentButTargetMissing, Command.SyncToPlaying(DeckId.DECK_2)),
            "no-op when the target/freed deck has no resolved BPM yet (analysis pending)",
        )

        val playingMissing = MixerState(
            decks = mapOf(
                DeckId.DECK_1 to DeckState(id = DeckId.DECK_1, transportState = DeckTransportState.PLAYING, bpm = null, tempo = 1.0f),
                DeckId.DECK_2 to DeckState(id = DeckId.DECK_2, transportState = DeckTransportState.PAUSED, bpm = 140f, tempo = 1.0f),
            ),
        )
        assertEquals(
            playingMissing,
            MixerReducer.reduce(playingMissing, Command.SyncToPlaying(DeckId.DECK_2)),
            "no-op when the playing/reference deck has no resolved BPM",
        )
    }
}

