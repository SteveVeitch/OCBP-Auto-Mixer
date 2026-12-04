package com.ocbpautomixer.core.mixplan

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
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

    /**
     * Story 7.5 (Task 3): the additive Audible-Blend-Start provenance round-trips losslessly on a
     * post-7.5 plan row — A, requested duration, the precedence-class outcome and the honest
     * degrade reason all survive, and a non-null `alignmentAudibleFrame` marks the row as the new
     * policy (S/E meanings for start/end).
     */
    @Test
    fun `round-trips the Story 7_5 audible blend start provenance`() {
        val plan = MixPlan(
            sessionId = "session-7-5",
            planId = "plan-uuid-705",
            decisionFrame = 240000L,
            playingTrackId = 10L,
            playingBpm = 128.0f,
            playingKey = "8A",
            candidatePool = emptyList(),
            chosenTrackId = 30L,
            chosenBpm = 127.0f,
            chosenKey = "8A",
            matchType = MatchType.HARMONIC,
            structureSchedule = StructureScheduleDecision(
                startAudibleFrame = 3_498_838L,
                endAudibleFrame = 4_938_838L,
                phraseStartSourceFrame = 3_510_000L,
                mixOutSourceFrame = 14_400_000L,
                mixOutAudibleFrame = 14_400_000L,
                usedPhraseMap = false,
                usedOutro = true,
                mode = "bar",
                committedTempo = 1f,
                patternId = "classic-crossfade",
                requestedPatternId = "classic-crossfade",
                incomingPreRollFrames = 11_162L,
                alignmentAudibleFrame = 3_510_000L,
                requestedDurationAudibleFrames = 1_440_000L,
                selectionOutcome = "extended-bar",
                degradeReason = null,
            ),
        )

        val serialized = json.encodeToString(plan)
        val deserialized = json.decodeFromString<MixPlan>(serialized)
        assertEquals(plan, deserialized)
        val record = deserialized.structureSchedule!!
        assertEquals(3_510_000L, record.alignmentAudibleFrame)
        assertEquals(1_440_000L, record.requestedDurationAudibleFrames)
        assertEquals("extended-bar", record.selectionOutcome)
    }

    /**
     * Story 7.5 (Task 3, AD-35): a LEGACY row serialized before the additive fields existed
     * decodes with nulls — startAudibleFrame/endAudibleFrame keep their pre-7.5 meaning (the
     * transition start / envelope end), never silently reinterpreted as S/E.
     */
    @Test
    fun `legacy rows without the new fields decode with null provenance and old meanings`() {
        val legacyJson = """
            {
              "sessionId": "legacy-session",
              "planId": "plan-legacy",
              "decisionFrame": 48000,
              "playingTrackId": 10,
              "playingBpm": 128.0,
              "playingKey": "8A",
              "chosenTrackId": 20,
              "chosenBpm": 127.0,
              "chosenKey": "8A",
              "matchType": "HARMONIC",
              "structureSchedule": {
                "startAudibleFrame": 3510000,
                "endAudibleFrame": 4950000,
                "phraseStartSourceFrame": null,
                "mixOutSourceFrame": null,
                "mixOutAudibleFrame": null,
                "usedPhraseMap": false,
                "usedOutro": false,
                "mode": "mvp",
                "committedTempo": 1.0
              }
            }
        """.trimIndent()

        val deserialized = json.decodeFromString<MixPlan>(legacyJson)
        val record = deserialized.structureSchedule!!
        assertEquals(3_510_000L, record.startAudibleFrame)
        assertEquals(4_950_000L, record.endAudibleFrame)
        assertNull(record.alignmentAudibleFrame, "absent field = legacy row: startAudibleFrame keeps its old meaning")
        assertNull(record.requestedDurationAudibleFrames)
        assertNull(record.selectionOutcome)
        assertNull(record.degradeReason)
        assertEquals(0L, record.incomingPreRollFrames)
    }

    /**
     * Story 8.6 (AD-30): the additive cue/owner-grid provenance round-trips losslessly at
     * non-default values, and a LEGACY row serialized before the four fields existed decodes
     * with all of them null (the AD-28 Recorded-clause legacy-safe defaults; no migration).
     */
    @Test
    fun `round-trips the Story 8_6 cue and owner-grid provenance and legacy rows decode all four null`() {
        val plan = MixPlan(
            sessionId = "session-8-6",
            planId = "plan-uuid-806",
            decisionFrame = 288000L,
            playingTrackId = 10L,
            playingBpm = 128.0f,
            playingKey = "8A",
            candidatePool = emptyList(),
            chosenTrackId = 30L,
            chosenBpm = 127.0f,
            chosenKey = "8A",
            matchType = MatchType.HARMONIC,
            structureSchedule = StructureScheduleDecision(
                startAudibleFrame = 3_498_838L,
                endAudibleFrame = 4_938_838L,
                phraseStartSourceFrame = 3_510_000L,
                mixOutSourceFrame = 14_400_000L,
                mixOutAudibleFrame = 14_400_000L,
                usedPhraseMap = true,
                usedOutro = true,
                mode = "bar",
                committedTempo = 1f,
                patternId = "classic-crossfade",
                requestedPatternId = "classic-crossfade",
                incomingPreRollFrames = 11_162L,
                alignmentAudibleFrame = 3_510_000L,
                requestedDurationAudibleFrames = 1_440_000L,
                selectionOutcome = "full-bar",
                degradeReason = null,
                cueHonored = false,
                cueNotHonoredReason = "cue-compression-only",
                cueAnchorSourceFrame = 3_240_000L,
                ownerGridUsed = false,
            ),
        )

        val serialized = json.encodeToString(plan)
        val deserialized = json.decodeFromString<MixPlan>(serialized)
        assertEquals(plan, deserialized)
        val record = deserialized.structureSchedule!!
        assertEquals(false, record.cueHonored)
        assertEquals("cue-compression-only", record.cueNotHonoredReason)
        assertEquals(3_240_000L, record.cueAnchorSourceFrame)
        assertEquals(false, record.ownerGridUsed)

        // The LEGACY shape (the file's raw-JSON pattern): the same record WITHOUT the four new
        // keys decodes with all of them null — no migration, the meanings of every pre-8.6
        // field untouched.
        val legacyJson = """
            {
              "sessionId": "legacy-session",
              "planId": "plan-legacy-8-6",
              "decisionFrame": 48000,
              "playingTrackId": 10,
              "playingBpm": 128.0,
              "playingKey": "8A",
              "chosenTrackId": 20,
              "chosenBpm": 127.0,
              "chosenKey": "8A",
              "matchType": "HARMONIC",
              "structureSchedule": {
                "startAudibleFrame": 3510000,
                "endAudibleFrame": 4950000,
                "phraseStartSourceFrame": null,
                "mixOutSourceFrame": null,
                "mixOutAudibleFrame": null,
                "usedPhraseMap": false,
                "usedOutro": false,
                "mode": "mvp",
                "committedTempo": 1.0
              }
            }
        """.trimIndent()
        val legacy = json.decodeFromString<MixPlan>(legacyJson)
        val legacyRecord = legacy.structureSchedule!!
        assertNull(legacyRecord.cueHonored)
        assertNull(legacyRecord.cueNotHonoredReason)
        assertNull(legacyRecord.cueAnchorSourceFrame)
        assertNull(legacyRecord.ownerGridUsed)
    }

    @Test
    fun `Story 8_7 - a control-track decision encodes to the pre-owner JSON shape with no owner or cue keys`() {
        val record = control166Record()
        val serialized = json.encodeToString(record)
        // The four Story 8.6 additive fields default to null, and the repository's Json omits
        // defaults — so a control row's persisted JSON contains none of them (byte-identical to a
        // pre-8.6 row).
        listOf("cueHonored", "cueNotHonoredReason", "cueAnchorSourceFrame", "ownerGridUsed").forEach { key ->
            assertTrue(!serialized.contains(key), "the control decision must not encode `$key`: $serialized")
        }
        assertEquals(CONTROL_166_GOLDEN_JSON, serialized)
        assertEquals(record, json.decodeFromString<StructureScheduleDecision>(serialized))
    }

    /**
     * Story 8.7: the 166 control's persisted decision record (real CAP-1 anchor/interval, the
     * synthesized phrase map, a playhead at 2_000_000 with 3_000_000 remaining). The planner is a
     * pure function — no database is needed to produce exactly what the controller persists.
     */
    private fun control166Record(): StructureScheduleDecision {
        val grid = com.ocbpautomixer.core.analysis.BeatGrid(1_032_480L, 16_352L)
        val bar = grid.intervalFrames * 4L
        var offsetBars = 0L
        val blocks = listOf(
            4 to com.ocbpautomixer.core.analysis.PhraseMapDoc.PhraseLabel.INTRO,
            8 to com.ocbpautomixer.core.analysis.PhraseMapDoc.PhraseLabel.UP,
            16 to com.ocbpautomixer.core.analysis.PhraseMapDoc.PhraseLabel.DROP,
            16 to com.ocbpautomixer.core.analysis.PhraseMapDoc.PhraseLabel.DOWN,
            8 to com.ocbpautomixer.core.analysis.PhraseMapDoc.PhraseLabel.OUTRO,
        )
        val boundaries = blocks.map { (barCount, label) ->
            val boundary = com.ocbpautomixer.core.analysis.PhraseMapDoc.PhraseBoundary(
                grid.startFrame + offsetBars * bar, barCount, label,
            )
            offsetBars += barCount
            boundary
        }
        val phrase = com.ocbpautomixer.core.analysis.PhraseMapDoc(
            boundaries = boundaries,
            confidence = 0.9f,
            gridStartFrame = grid.startFrame,
            gridIntervalFrames = grid.intervalFrames,
        )
        return com.ocbpautomixer.core.core.schedule.StructureAwareTransitionPlanner.decide(
            playingGrid = grid,
            playingTempo = 1f,
            playingAudibleNow = 2_000_000L,
            playingRemainingAudibleFrames = 3_000_000L,
            mixWindowBars = 16,
            pattern = com.ocbpautomixer.core.core.schedule.ClassicCrossfadePattern,
            structureSignals = com.ocbpautomixer.core.core.schedule.StructureAwareTransitionPlanner.StructureSignals(
                phraseMap = phrase,
                outroAnatomy = null,
            ),
        )!!.record
    }

    private companion object {
        const val CONTROL_166_GOLDEN_JSON =
            """{"startAudibleFrame":3910432,"endAudibleFrame":4956960,"phraseStartSourceFrame":3910432,"mixOutSourceFrame":null,"mixOutAudibleFrame":null,"usedPhraseMap":true,"usedOutro":false,"mode":"phrase","committedTempo":1.0,"alignmentAudibleFrame":3910432,"requestedDurationAudibleFrames":1046528,"selectionOutcome":"full-phrase"}"""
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
