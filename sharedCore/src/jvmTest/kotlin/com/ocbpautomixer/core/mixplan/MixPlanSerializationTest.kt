package com.ocbpautomixer.core.mixplan

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MixPlanSerializationTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `round-trips a HARMONIC plan with full candidate pool`() {
        val plan = MixPlan(
            sessionId = "session-1",
            planId = "plan-uuid-001",
            decisionFrame = 48000L,
            playingTrackId = 10L,
            playingBpm = 128.0f,
            playingKey = "8A",
            candidatePool = listOf(
                CandidateRecord(20L, 127.5f, "8A", harmonicScore = 1.0f, bpmScore = 0.98f, totalScore = 0.99f),
                CandidateRecord(30L, 130.0f, "9A", harmonicScore = 0.8f, bpmScore = 0.9f, totalScore = 0.85f),
            ),
            filterApplied = FilterSnapshot(genre = "Techno"),
            noRepeatExcluded = listOf(5L, 15L),
            chosenTrackId = 20L,
            chosenBpm = 127.5f,
            chosenKey = "8A",
            matchType = MatchType.HARMONIC,
            analysisPending = false,
            structureSchedule = StructureScheduleDecision(48_000L, 96_000L, 48_000L, 100_000L,
                100_000L, true, true, "phrase", 1f, "bass-swap", "bass-swap", 9600L),
        )

        val serialized = json.encodeToString(plan)
        val deserialized = json.decodeFromString<MixPlan>(serialized)

        assertEquals(plan, deserialized)
        assertEquals(2, deserialized.candidatePool.size)
        assertEquals(MatchType.HARMONIC, deserialized.matchType)
        assertEquals("Techno", deserialized.filterApplied.genre)
    }

    @Test
    fun `round-trips a BPM_ONLY plan`() {
        val plan = MixPlan(
            sessionId = "session-1",
            planId = "plan-uuid-002",
            decisionFrame = 96000L,
            playingTrackId = 10L,
            playingBpm = 128.0f,
            playingKey = "8A",
            candidatePool = listOf(CandidateRecord(40L, 129.0f, "5A", 0.2f, 0.95f, 0.6f)),
            filterApplied = FilterSnapshot(),
            noRepeatExcluded = emptyList(),
            chosenTrackId = 40L,
            chosenBpm = 129.0f,
            chosenKey = "5A",
            matchType = MatchType.BPM_ONLY,
        )

        val serialized = json.encodeToString(plan)
        val deserialized = json.decodeFromString<MixPlan>(serialized)

        assertEquals(plan, deserialized)
        assertEquals(MatchType.BPM_ONLY, deserialized.matchType)
    }

    @Test
    fun `round-trips a LEAST_BAD plan with empty candidate pool`() {
        val plan = MixPlan(
            sessionId = "session-1",
            planId = "plan-uuid-003",
            decisionFrame = 144000L,
            playingTrackId = 10L,
            playingBpm = 128.0f,
            playingKey = "8A",
            candidatePool = emptyList(),
            filterApplied = FilterSnapshot(),
            noRepeatExcluded = listOf(1L, 2L, 3L, 4L, 5L),
            chosenTrackId = 6L,
            chosenBpm = 100.0f,
            chosenKey = "1A",
            matchType = MatchType.LEAST_BAD,
        )

        val serialized = json.encodeToString(plan)
        val deserialized = json.decodeFromString<MixPlan>(serialized)

        assertEquals(plan, deserialized)
        assertTrue(deserialized.candidatePool.isEmpty())
        assertEquals(MatchType.LEAST_BAD, deserialized.matchType)
    }

    @Test
    fun `round-trips an OVERRIDE plan with analysisPending true`() {
        val plan = MixPlan(
            sessionId = "session-1",
            planId = "plan-uuid-004",
            decisionFrame = 192000L,
            playingTrackId = 10L,
            playingBpm = 128.0f,
            playingKey = "8A",
            candidatePool = emptyList(),
            filterApplied = FilterSnapshot(album = "Best Of"),
            noRepeatExcluded = emptyList(),
            chosenTrackId = 50L,
            chosenBpm = 140.0f,
            chosenKey = null,
            matchType = MatchType.OVERRIDE,
            analysisPending = true,
        )

        val serialized = json.encodeToString(plan)
        val deserialized = json.decodeFromString<MixPlan>(serialized)

        assertEquals(plan, deserialized)
        assertEquals(MatchType.OVERRIDE, deserialized.matchType)
        assertTrue(deserialized.analysisPending)
        assertEquals("Best Of", deserialized.filterApplied.album)
    }

    @Test
    fun `FilterSnapshot isActive returns true when any field is non-null`() {
        assertTrue(FilterSnapshot(genre = "DnB").isActive)
        assertTrue(FilterSnapshot(artist = "Artist").isActive)
        assertTrue(FilterSnapshot(album = "Album").isActive)
        assertTrue(FilterSnapshot(year = "2024").isActive)
    }

    @Test
    fun `FilterSnapshot isActive returns false when all fields are null`() {
        assertEquals(false, FilterSnapshot().isActive)
    }
}
