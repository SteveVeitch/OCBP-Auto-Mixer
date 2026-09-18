package com.ocbpautomixer.core.persist

import com.ocbpautomixer.core.audio.DeckTransportState
import com.ocbpautomixer.core.core.Command
import com.ocbpautomixer.core.core.ControlId
import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.DeckState
import com.ocbpautomixer.core.core.EqState
import com.ocbpautomixer.core.core.MixerState
import com.ocbpautomixer.core.core.MixerStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Story 4.1 (AD-5): the session save/restore pipeline unit tests — [SessionStore] over an
 * in-memory [SessionPersistence], the epoch re-anchor math, and the restore→state hydration path
 * (`Command.SessionRestored` through `MixerStore`, the same projection the composition roots
 * drive).
 *
 * Platform file-backed implementations (`AndroidSessionPersistence` / `DesktopSessionPersistence`)
 * are exercised in `composeApp`'s `desktopTest` — the Android one needs a real `Context` (no
 * Robolectric infra exists, see `deferred-work.md`), and the desktop one is real-JVM filesystem.
 */
class SessionPersistenceTest {

    // ── Task 7: SessionStore round-trips through SessionSerializer ───────────────

    @Test
    fun `save then load round-trips a populated snapshot through the serializer`() {
        val persistence = InMemorySessionPersistence()
        val store = SessionStore(persistence)
        val snapshot = SessionSnapshot(
            mixerState = midTransitionMixerState(),
            epochProgress = EpochProgress(
                currentTrackId = 10L,
                timeInCurrentTrackMs = 8_000L,
                mixTimelinePosition = 0,
            ),
        )

        store.save(snapshot)

        val restored = store.load()
        assertEquals(snapshot, restored)
        // The written payload is the frozen-schema JSON, not an object graph.
        assertTrue(persistence.lastWritten!!.contains("\"schemaVersion\":1"))
        // Epoch re-anchor inputs survive verbatim.
        assertEquals(10L, restored!!.epochProgress.currentTrackId)
        assertEquals(8_000L, restored.epochProgress.timeInCurrentTrackMs)
    }

    // ── Task 7: cold open returns null → empty MixerState (AC: 5) ─────────────────

    @Test
    fun `cold open with no persisted session reads null`() {
        val empty = SessionStore(InMemorySessionPersistence())
        assertNull(empty.load())
    }

    @Test
    fun `unreadable schema version reads as null on load - frozen-schema gate`() {
        val persistence = InMemorySessionPersistence()
        persistence.stored = """{"schemaVersion":999,"mixerState":{},"epochProgress":{}}"""
        assertNull(SessionStore(persistence).load())
    }

    @Test
    fun `malformed persisted content reads as null - survival, not a crash`() {
        val persistence = InMemorySessionPersistence()
        persistence.stored = "{{{not json"
        assertNull(SessionStore(persistence).load())
    }

    @Test
    fun `a null load cold-starts with the default empty MixerState`() {
        // AC: 5 — no snapshot + no restore dispatch ⇒ the app shows the library-pick flow, and the
        // engine state is a fresh MixerState (decks present but stopped, no tracks, no automation).
        val empty = MixerState()
        assertEquals(DeckTransportState.STOPPED, empty.decks.getValue(DeckId.DECK_1).transportState)
        assertEquals(DeckTransportState.STOPPED, empty.decks.getValue(DeckId.DECK_2).transportState)
        assertNull(empty.decks.getValue(DeckId.DECK_1).nowPlayingTrackId)
        assertEquals(false, empty.autoDjEngaged)
    }

    // ── Task 7: restore with a valid snapshot → MixerState hydrated (AC: 1) ──────

    @Test
    fun `restoring a valid snapshot hydrates deck states, EQ, tempo and crossfader`() {
        val persistence = InMemorySessionPersistence()
        val store = SessionStore(persistence)
        val state = MixerState(
            decks = mapOf(
                DeckId.DECK_1 to DeckState(
                    id = DeckId.DECK_1,
                    transportState = DeckTransportState.PLAYING,
                    nowPlayingTrackId = 10L,
                    nowPlayingTitle = "Set Track",
                    eq = EqState(bass = 0.2f, mid = 0.6f, treble = 0.9f),
                    tempo = 1.03f,
                    automationEngaged = mapOf(ControlId.TEMPO to true),
                ),
                DeckId.DECK_2 to DeckState(id = DeckId.DECK_2),
            ),
            crossfader = 0.65f,
            autoDjEngaged = true,
        )
        store.save(SessionSnapshot(mixerState = state))

        val snapshot = store.load() ?: error("session should restore")
        val reanchored = SessionEpochMapper.applyEpochReanchor(snapshot)
        val drained = MixerStore()
        drained.dispatch(Command.SessionRestored(reanchored))

        val restoredState = drained.state.value
        // Story 2.26 (gain fader): SessionRestored normalizes restored decks — every deck's
        // automationEngaged map is rebuilt full-ControlId (a pre-GAIN session like `state` here
        // carries only `{TEMPO: true}`; getValue(ControlId.GAIN) would crash on it) and any
        // persisted envelope mirror is cleared (render envelopes are never restored — the auto-DJ
        // loop re-arms fresh). The old raw-equality assertion predates this contract.
        val expectedDeck1 = state.decks.getValue(DeckId.DECK_1).copy(
            automationEngaged = ControlId.entries.associateWith { it == ControlId.TEMPO },
        )
        val expected = state.copy(
            decks = mapOf(
                DeckId.DECK_1 to expectedDeck1,
                DeckId.DECK_2 to DeckState(id = DeckId.DECK_2),
            ),
        )
        assertEquals(expected, restoredState)
        val deck1 = restoredState.decks.getValue(DeckId.DECK_1)
        assertEquals(DeckTransportState.PLAYING, deck1.transportState)
        assertEquals(10L, deck1.nowPlayingTrackId)
        assertEquals(EqState(bass = 0.2f, mid = 0.6f, treble = 0.9f), deck1.eq)
        assertEquals(1.03f, deck1.tempo)
        assertTrue(deck1.automationEngaged.getValue(ControlId.TEMPO))
        assertEquals(0.65f, restoredState.crossfader)
        assertTrue(restoredState.autoDjEngaged)
    }

    // ── Task 7: epoch re-anchor — clock reset + position mapping (AC: 2) ─────────

    @Test
    fun `epoch re-anchor converts time-in-track to a 48 kHz frame offset`() {
        assertEquals(48_000L, SessionEpochMapper.msToFrames(1_000L))
        assertEquals(4_800_000L, SessionEpochMapper.msToFrames(100_000L))
        assertEquals(0L, SessionEpochMapper.msToFrames(0L))
        assertEquals(1_000L, SessionEpochMapper.framesToMs(SessionEpochMapper.msToFrames(1_000L)))
    }

    @Test
    fun `epoch re-anchor maps the persisted position onto the carrying deck only`() {
        val snapshot = SessionSnapshot(
            mixerState = MixerState(
                decks = mapOf(
                    // The carrying (playing) deck — its position is re-mapped.
                    DeckId.DECK_1 to DeckState(
                        id = DeckId.DECK_1,
                        transportState = DeckTransportState.PLAYING,
                        nowPlayingTrackId = 10L,
                        positionFrames = 22_000L,
                    ),
                    // A freed/stopped deck on a different track — left exactly as saved.
                    DeckId.DECK_2 to DeckState(
                        id = DeckId.DECK_2,
                        transportState = DeckTransportState.STOPPED,
                        nowPlayingTrackId = 20L,
                        positionFrames = 111_000L,
                    ),
                ),
            ),
            epochProgress = EpochProgress(currentTrackId = 10L, timeInCurrentTrackMs = 2_500L),
        )

        val reanchored = SessionEpochMapper.applyEpochReanchor(snapshot)

        assertEquals(2_500L * 48_000L / 1_000L, reanchored.decks.getValue(DeckId.DECK_1).positionFrames)
        assertEquals(111_000L, reanchored.decks.getValue(DeckId.DECK_2).positionFrames)
    }

    @Test
    fun `epoch re-anchor with no recorded current track returns the saved state verbatim`() {
        val snapshot = SessionSnapshot(
            mixerState = MixerState(),
            epochProgress = EpochProgress(currentTrackId = null, timeInCurrentTrackMs = 5_000L),
        )
        assertEquals(snapshot.mixerState, SessionEpochMapper.applyEpochReanchor(snapshot))
    }

    // ── Story 3.12 (Decision B): a persisted HELD deck collapses to PAUSED on restore ─

    @Test
    fun `Story 3_12 - a persisted HELD deck collapses to PAUSED on restore alongside the carrying deck's own re-anchor`() {
        val snapshot = SessionSnapshot(
            mixerState = MixerState(
                decks = mapOf(
                    DeckId.DECK_1 to DeckState(
                        id = DeckId.DECK_1,
                        transportState = DeckTransportState.PLAYING,
                        nowPlayingTrackId = 10L,
                        positionFrames = 400_000L,
                    ),
                    // The armed candidate: warmed and held, waiting for a boundary that died
                    // with the process. positionFrames stays 0 while held (Deck.kt's own
                    // pre-decode guard), matching a real mid-hold snapshot.
                    DeckId.DECK_2 to DeckState(
                        id = DeckId.DECK_2,
                        transportState = DeckTransportState.HELD,
                        nowPlayingTrackId = 20L,
                        positionFrames = 0L,
                    ),
                ),
            ),
            epochProgress = EpochProgress(currentTrackId = 10L, timeInCurrentTrackMs = 8_000L),
        )

        val reanchored = SessionEpochMapper.applyEpochReanchor(snapshot)

        assertEquals(
            DeckTransportState.PAUSED,
            reanchored.decks.getValue(DeckId.DECK_2).transportState,
            "the live hold coroutine waiting on the master frame clock never survives a process " +
                "restart - a persisted HELD deck must collapse to PAUSED, a real resumable state",
        )
        // Story 3.12 (Decision B, owner-approved): the warm ring is unrecoverable, but the deck's
        // own identity/position are otherwise untouched by the HELD collapse.
        assertEquals(20L, reanchored.decks.getValue(DeckId.DECK_2).nowPlayingTrackId)
        // The carrying deck's own re-anchor is unaffected by the collapse on the other deck.
        assertEquals(8_000L * 48_000L / 1_000L, reanchored.decks.getValue(DeckId.DECK_1).positionFrames)
    }

    @Test
    fun `Story 3_12 - a persisted HELD deck collapses to PAUSED even when no current track is recorded`() {
        // Decision B is unconditional (applies before/regardless of the currentTrackId branch) -
        // a HELD deck with no recorded "current" track (e.g. both decks paused/held at snapshot
        // time) must still collapse, not slip through via the no-op verbatim-return path.
        val snapshot = SessionSnapshot(
            mixerState = MixerState(
                decks = mapOf(
                    DeckId.DECK_1 to DeckState(id = DeckId.DECK_1),
                    DeckId.DECK_2 to DeckState(
                        id = DeckId.DECK_2,
                        transportState = DeckTransportState.HELD,
                        nowPlayingTrackId = 20L,
                    ),
                ),
            ),
            epochProgress = EpochProgress(currentTrackId = null, timeInCurrentTrackMs = 0L),
        )

        val reanchored = SessionEpochMapper.applyEpochReanchor(snapshot)

        assertEquals(DeckTransportState.PAUSED, reanchored.decks.getValue(DeckId.DECK_2).transportState)
        assertEquals(20L, reanchored.decks.getValue(DeckId.DECK_2).nowPlayingTrackId)
    }

    // ── Task 7: mid-transition restore — both decks + envelope (AC: 3) ────────────

    @Test
    fun `mid-transition snapshot restores both decks positions and the envelope state`() {
        val snapshot = SessionSnapshot(
            mixerState = midTransitionMixerState(),
            // Deck1 is track 10 mid-outgoing-ramp; deck2 is track 20 held-low incoming.
            epochProgress = EpochProgress(currentTrackId = 10L, timeInCurrentTrackMs = 8_000L),
        )

        val reanchored = SessionEpochMapper.applyEpochReanchor(snapshot)
        val deck1 = reanchored.decks.getValue(DeckId.DECK_1)
        val deck2 = reanchored.decks.getValue(DeckId.DECK_2)

        // The carrying deck re-anchors to the persisted time-in-track.
        assertEquals(8_000L * 48_000L / 1_000L, deck1.positionFrames)
        assertEquals(120_000L, deck2.positionFrames)
        // Envelope state (per-deck gain mid-ramp), automation flags, and the crossfader all survive.
        assertEquals(0.3f, deck1.gain)
        assertEquals(0.7f, deck2.gain)
        assertTrue(deck1.automationEngaged.getValue(ControlId.EQ_BASS))
        assertTrue(deck2.automationEngaged.getValue(ControlId.PHASE))
        assertEquals(0.5f, reanchored.crossfader)
        assertTrue(reanchored.autoDjEngaged)
    }

    // ── helpers ──────────────────────────────────────────────────────────────────

    /** A mid-transition MixerState: track 10 faded low on Deck1, track 20 held high on Deck2. */
    private fun midTransitionMixerState(): MixerState = MixerState(
        decks = mapOf(
            DeckId.DECK_1 to DeckState(
                id = DeckId.DECK_1,
                transportState = DeckTransportState.PLAYING,
                nowPlayingTrackId = 10L,
                nowPlayingTitle = "Outgoing",
                gain = 0.3f,
                positionFrames = 400_000L,
                totalFrames = 960_000L,
                automationEngaged = mapOf(ControlId.EQ_BASS to true),
            ),
            DeckId.DECK_2 to DeckState(
                id = DeckId.DECK_2,
                transportState = DeckTransportState.PLAYING,
                nowPlayingTrackId = 20L,
                nowPlayingTitle = "Incoming",
                gain = 0.7f,
                positionFrames = 120_000L,
                totalFrames = 1_200_000L,
                automationEngaged = mapOf(ControlId.PHASE to true),
            ),
        ),
        crossfader = 0.5f,
        autoDjEngaged = true,
    )
}

/** In-memory [SessionPersistence] so [SessionStore] is fully testable off-platform. */
private class InMemorySessionPersistence : SessionPersistence {
    var stored: String? = null
    var lastWritten: String? = null
        private set

    override fun save(json: String) {
        stored = json
        lastWritten = json
    }

    override fun load(): String? = stored

    override fun clear() {
        stored = null
    }
}