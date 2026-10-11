package com.ocbpautomixer.core.persist

import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.audio.DeckTransportState
import com.ocbpautomixer.core.core.ControlId
import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.DeckState
import com.ocbpautomixer.core.core.EqBand
import com.ocbpautomixer.core.core.EqState
import com.ocbpautomixer.core.core.MixerState
import com.ocbpautomixer.core.mixplan.CandidateRecord
import com.ocbpautomixer.core.mixplan.FilterSnapshot
import com.ocbpautomixer.core.mixplan.MatchType
import com.ocbpautomixer.core.mixplan.MixPlan
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SessionSerializerTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    // ── Task 4: domain type round-trips ──────────────────────────────────────────

    @Test
    fun `DeckId enum round-trips`() {
        for (id in DeckId.entries) {
            assertEquals(id, json.decodeFromString<DeckId>(json.encodeToString(id)))
        }
    }

    @Test
    fun `DeckTransportState enum round-trips`() {
        for (state in DeckTransportState.entries) {
            assertEquals(state, json.decodeFromString<DeckTransportState>(json.encodeToString(state)))
        }
    }

    @Test
    fun `ControlId enum round-trips`() {
        for (id in ControlId.entries) {
            assertEquals(id, json.decodeFromString<ControlId>(json.encodeToString(id)))
        }
    }

    @Test
    fun `EqBand enum round-trips`() {
        for (band in EqBand.entries) {
            assertEquals(band, json.decodeFromString<EqBand>(json.encodeToString(band)))
        }
    }

    @Test
    fun `EqState round-trips`() {
        val state = EqState(bass = 0.3f, mid = 0.7f, treble = 0.9f)
        assertEquals(state, json.decodeFromString<EqState>(json.encodeToString(state)))
    }

    @Test
    fun `BeatGrid round-trips`() {
        val grid = BeatGrid(startFrame = 1000L, intervalFrames = 22500L)
        assertEquals(grid, json.decodeFromString<BeatGrid>(json.encodeToString(grid)))
    }

    @Test
    fun `DeckState round-trips with all fields populated`() {
        val state = DeckState(
            id = DeckId.DECK_2,
            transportState = DeckTransportState.PLAYING,
            nowPlayingTrackId = 42L,
            nowPlayingTitle = "Test Track",
            statusMessage = "Playing",
            eq = EqState(bass = 0.3f, mid = 0.6f, treble = 0.9f),
            volume = 0.85f,
            gain = 0.7f,
            tempo = 1.02f,
            jogPhaseOffset = 0.05f,
            automationEngaged = mapOf(
                ControlId.EQ_BASS to true,
                ControlId.TEMPO to false,
                ControlId.PHASE to true,
            ),
            positionFrames = 48_000L,
            totalFrames = 2_400_000L,
            bpm = 128f,
            beatGrid = BeatGrid(startFrame = 0L, intervalFrames = 22_500L),
        )
        assertEquals(state, json.decodeFromString<DeckState>(json.encodeToString(state)))
    }

    @Test
    fun `DeckState cue fields round-trip with the transient held flag reset (Story 5_11 P-6)`() {
        // Story 5.11 AC-5 + review patch P-6: cuePointFrames is persisted
        // (additive-defaulted, schema-compatible with the frozen Story 3.7/AD-5 contract) while
        // cueHeld is @Transient — a held cue must NEVER leak across a save/restore, so the
        // round-trip must preserve the cue point and reset the cursor to false.
        val state = DeckState(
            id = DeckId.DECK_1,
            transportState = DeckTransportState.PLAYING,
            nowPlayingTrackId = 7L,
            bpm = 128f,
            cuePointFrames = 1_440_000L,
            cueHeld = true,
        )
        val restored = json.decodeFromString<DeckState>(json.encodeToString(state))
        assertEquals(
            1_440_000L,
            restored.cuePointFrames,
            "the cue point must survive the round-trip (persisted, AC-5)",
        )
        assertEquals(
            false,
            restored.cueHeld,
            "the held flag must reset on encode (transient - never leaks across a save/restore)",
        )
    }

    @Test
    fun `MixerState default round-trips`() {
        val state = MixerState()
        assertEquals(state, json.decodeFromString<MixerState>(json.encodeToString(state)))
    }

    @Test
    fun `MixerState round-trips with both decks populated`() {
        val state = MixerState(
            decks = mapOf(
                DeckId.DECK_1 to DeckState(
                    id = DeckId.DECK_1,
                    transportState = DeckTransportState.PLAYING,
                    nowPlayingTrackId = 10L,
                    bpm = 174f,
                ),
                DeckId.DECK_2 to DeckState(
                    id = DeckId.DECK_2,
                    transportState = DeckTransportState.STOPPED,
                ),
            ),
            crossfader = 0.3f,
            masterVolume = 0.9f,
            mixWindowBars = 16,
            autoDjEngaged = true,
        )
        assertEquals(state, json.decodeFromString<MixerState>(json.encodeToString(state)))
    }

    // ── Task 5: SessionSnapshot round-trips ──────────────────────────────────────

    @Test
    fun `empty session round-trips`() {
        val snapshot = SessionSnapshot()
        val restored = SessionSerializer.deserialize(SessionSerializer.serialize(snapshot))
        assertNotNull(restored)
        assertEquals(snapshot, restored)
        assertEquals(SessionSnapshot.SCHEMA_VERSION, restored.schemaVersion)
    }

    @Test
    fun `session with active plan and history round-trips`() {
        val plan = makePlan("s1", "s1-cycle-1-42", chosenTrackId = 42L)
        val history = listOf(
            makePlan("s1", "s1-cycle-0-10", chosenTrackId = 10L),
            plan,
        )
        val snapshot = SessionSnapshot(
            mixerState = MixerState(
                decks = mapOf(
                    DeckId.DECK_1 to DeckState(
                        id = DeckId.DECK_1,
                        transportState = DeckTransportState.PLAYING,
                        nowPlayingTrackId = 42L,
                        bpm = 128f,
                    ),
                    DeckId.DECK_2 to DeckState(id = DeckId.DECK_2),
                ),
                autoDjEngaged = true,
            ),
            activePlan = plan,
            planHistory = history,
            epochProgress = EpochProgress(
                currentTrackId = 42L,
                timeInCurrentTrackMs = 15_000L,
                mixTimelinePosition = 1,
            ),
        )
        val restored = SessionSerializer.deserialize(SessionSerializer.serialize(snapshot))
        assertNotNull(restored)
        assertEquals(snapshot, restored)
        assertEquals(42L, restored.epochProgress.currentTrackId)
        assertEquals(15_000L, restored.epochProgress.timeInCurrentTrackMs)
        assertEquals(1, restored.epochProgress.mixTimelinePosition)
        assertEquals(2, restored.planHistory.size)
        assertEquals(42L, restored.planHistory[1].chosenTrackId)
    }

    @Test
    fun `mid-transition snapshot round-trips with epoch progress`() {
        val plan = makePlan("s1", "s1-cycle-1-20", chosenTrackId = 20L)
        val snapshot = SessionSnapshot(
            mixerState = MixerState(
                decks = mapOf(
                    DeckId.DECK_1 to DeckState(
                        id = DeckId.DECK_1,
                        transportState = DeckTransportState.PLAYING,
                        nowPlayingTrackId = 10L,
                        bpm = 128f,
                        gain = 0.3f,
                        positionFrames = 400_000L,
                        totalFrames = 960_000L,
                    ),
                    DeckId.DECK_2 to DeckState(
                        id = DeckId.DECK_2,
                        transportState = DeckTransportState.STOPPED,
                        nowPlayingTrackId = 20L,
                        bpm = 130f,
                        gain = 0.7f,
                        positionFrames = 0L,
                        totalFrames = 1_200_000L,
                    ),
                ),
                crossfader = 0.5f,
                autoDjEngaged = true,
            ),
            activePlan = plan,
            planHistory = listOf(plan),
            epochProgress = EpochProgress(
                currentTrackId = 10L,
                timeInCurrentTrackMs = 8_333L,
                mixTimelinePosition = 0,
            ),
        )

        val restored = SessionSerializer.deserialize(SessionSerializer.serialize(snapshot))
        assertNotNull(restored)
        assertEquals(snapshot, restored)

        // Verify mid-transition details survive
        val deck1 = restored.mixerState.decks[DeckId.DECK_1]!!
        val deck2 = restored.mixerState.decks[DeckId.DECK_2]!!
        assertEquals(DeckTransportState.PLAYING, deck1.transportState)
        assertEquals(10L, deck1.nowPlayingTrackId)
        assertEquals(0.3f, deck1.gain)
        assertEquals(DeckTransportState.STOPPED, deck2.transportState)
        assertEquals(20L, deck2.nowPlayingTrackId)
        assertEquals(0.7f, deck2.gain)
        assertTrue(restored.mixerState.autoDjEngaged)
    }

    @Test
    fun `epoch re-anchor fields survive round-trip`() {
        val snapshot = SessionSnapshot(
            epochProgress = EpochProgress(
                currentTrackId = 99L,
                timeInCurrentTrackMs = 45_000L,
                mixTimelinePosition = 7,
            ),
        )
        val restored = SessionSerializer.deserialize(SessionSerializer.serialize(snapshot))
        assertNotNull(restored)
        assertEquals(99L, restored.epochProgress.currentTrackId)
        assertEquals(45_000L, restored.epochProgress.timeInCurrentTrackMs)
        assertEquals(7, restored.epochProgress.mixTimelinePosition)
    }

    @Test
    fun `unknown schema version throws via deserialize and falls back via deserializeOrFallback`() {
        val raw = """{"schemaVersion":999,"mixerState":{},"epochProgress":{}}"""
        assertNull(SessionSerializer.deserialize(raw))
        val fallback = SessionSerializer.deserializeOrFallback(raw)
        assertEquals(SessionSnapshot.SCHEMA_VERSION, fallback.schemaVersion)
        assertEquals(MixerState(), fallback.mixerState)
    }

    @Test
    fun `malformed JSON returns null from deserialize and clean default from deserializeOrFallback`() {
        assertNull(SessionSerializer.deserialize("{{{not json"))
        val fallback = SessionSerializer.deserializeOrFallback("{{{not json")
        assertEquals(SessionSnapshot(), fallback)
    }

    @Test
    fun `empty string returns null from deserialize and clean default from deserializeOrFallback`() {
        assertNull(SessionSerializer.deserialize(""))
        assertEquals(SessionSnapshot(), SessionSerializer.deserializeOrFallback(""))
    }

    @Test
    fun `json with unknown fields is forward-compatible`() {
        val raw = """{"schemaVersion":1,"mixerState":{},"epochProgress":{},"futureField":"hello"}"""
        val restored = SessionSerializer.deserialize(raw)
        assertNotNull(restored)
        assertEquals(SessionSnapshot(), restored)
    }

    // ── helpers ─────────────────────────────────────────────────────────────────

    private fun makePlan(
        sessionId: String,
        planId: String,
        chosenTrackId: Long,
    ) = MixPlan(
        sessionId = sessionId,
        planId = planId,
        decisionFrame = 0L,
        playingTrackId = 10L,
        playingBpm = 128f,
        playingKey = "8A",
        candidatePool = listOf(
            CandidateRecord(
                trackId = chosenTrackId,
                bpm = 127f,
                key = "8A",
                harmonicScore = 0.9f,
                bpmScore = 0.8f,
                totalScore = 0.85f,
            ),
        ),
        filterApplied = FilterSnapshot(),
        noRepeatExcluded = listOf(10L),
        chosenTrackId = chosenTrackId,
        chosenBpm = 127f,
        chosenKey = "8A",
        matchType = MatchType.HARMONIC,
    )
}
