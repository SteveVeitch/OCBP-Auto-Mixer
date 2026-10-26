package com.ocbpautomixer.core.mixplan

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ocbpautomixer.core.metadata.db.AppDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Story 3.1 (Task 7): `MixPlanRepository` had zero dedicated tests before this story — only
 * `MixPlanSerializationTest.kt` existed, and it tests `MixPlan`'s serialization in isolation,
 * never `MixPlanRepository` itself. Closes that gap.
 */
class MixPlanRepositoryTest {

    private fun inMemoryDatabase(): AppDatabase {
        val driver: SqlDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, java.util.Properties())
        AppDatabase.Schema.create(driver)
        return AppDatabase(driver)
    }

    private fun plan(sessionId: String, planId: String, decisionFrame: Long, chosenTrackId: Long = 1L) = MixPlan(
        sessionId = sessionId,
        planId = planId,
        decisionFrame = decisionFrame,
        playingTrackId = 10L,
        playingBpm = 128f,
        playingKey = "8A",
        chosenTrackId = chosenTrackId,
        chosenBpm = 127f,
        chosenKey = "8A",
        matchType = MatchType.HARMONIC,
    )

    @Test
    fun `schedule enrichment updates one existing plan and preserves decision order`() {
        val repository = MixPlanRepository(inMemoryDatabase())
        val original = plan("session", "plan", 100L)
        repository.recordPlan(original)
        val decision = StructureScheduleDecision(1000L, 2000L, 1000L, 2000L, 2000L,
            true, true, "phrase", 1f)
        repository.updateScheduledPlan(original.copy(structureSchedule = decision))
        assertEquals(decision, repository.getLatestPlan("session")?.structureSchedule)
        assertEquals(1, repository.getPlanHistory("session", 10).size)
        repository.updateScheduledPlan(original.copy(structureSchedule = decision.copy(mode = "bar", patternId = "bass-swap")))
        assertEquals("bar", repository.getLatestPlan("session")?.structureSchedule?.mode)
        assertEquals("bass-swap", repository.getLatestPlan("session")?.structureSchedule?.patternId)
        assertEquals(100L, repository.getLatestPlan("session")?.decisionFrame)
    }

    @Test
    fun `recordPlan then getLatestPlan round-trips a plan`() {
        val repository = MixPlanRepository(inMemoryDatabase())
        val recorded = plan("session-1", "plan-1", decisionFrame = 100L)

        repository.recordPlan(recorded)

        assertEquals(recorded, repository.getLatestPlan("session-1"))
    }

    @Test
    fun `getLatestPlan returns the most recent by decisionFrame when multiple plans exist`() {
        val repository = MixPlanRepository(inMemoryDatabase())
        repository.recordPlan(plan("session-1", "plan-1", decisionFrame = 100L))
        repository.recordPlan(plan("session-1", "plan-2", decisionFrame = 300L))
        repository.recordPlan(plan("session-1", "plan-3", decisionFrame = 200L))

        assertEquals("plan-2", repository.getLatestPlan("session-1")?.planId)
    }

    @Test
    fun `getLatestPlan returns null for an unknown session`() {
        val repository = MixPlanRepository(inMemoryDatabase())
        repository.recordPlan(plan("session-1", "plan-1", decisionFrame = 100L))

        assertNull(repository.getLatestPlan("session-2"))
    }

    @Test
    fun `getPlanHistory returns empty for an unknown session`() {
        val repository = MixPlanRepository(inMemoryDatabase())
        repository.recordPlan(plan("session-1", "plan-1", decisionFrame = 100L))

        assertTrue(repository.getPlanHistory("session-2", limit = 10).isEmpty())
    }

    @Test
    fun `getPlanHistory honors the limit parameter, newest first`() {
        val repository = MixPlanRepository(inMemoryDatabase())
        repository.recordPlan(plan("session-1", "plan-1", decisionFrame = 100L))
        repository.recordPlan(plan("session-1", "plan-2", decisionFrame = 200L))
        repository.recordPlan(plan("session-1", "plan-3", decisionFrame = 300L))

        val history = repository.getPlanHistory("session-1", limit = 2)

        assertEquals(listOf("plan-3", "plan-2"), history.map { it.planId })
    }

    @Test
    fun `plans from a different session are isolated`() {
        val repository = MixPlanRepository(inMemoryDatabase())
        repository.recordPlan(plan("session-1", "plan-1", decisionFrame = 100L))
        repository.recordPlan(plan("session-2", "plan-2", decisionFrame = 100L))

        assertEquals("plan-1", repository.getLatestPlan("session-1")?.planId)
        assertEquals("plan-2", repository.getLatestPlan("session-2")?.planId)
        assertEquals(1, repository.getPlanHistory("session-1", limit = 10).size)
    }

    // ---- Story 3.3 (Task 2): additive attemptFailed/exhausted fields ----

    @Test
    fun `attemptFailed and exhausted round-trip through the JSON blob`() {
        val repository = MixPlanRepository(inMemoryDatabase())
        val recorded = plan("session-1", "plan-1", decisionFrame = 100L).copy(
            exhausted = true,
            candidatePool = listOf(
                CandidateRecord(
                    trackId = 1L,
                    bpm = 128f,
                    key = "8A",
                    harmonicScore = 1f,
                    bpmScore = 1f,
                    totalScore = 2f,
                ),
                CandidateRecord(
                    trackId = 2L,
                    bpm = 130f,
                    key = "3B",
                    harmonicScore = 0f,
                    bpmScore = 0.5f,
                    totalScore = 0.5f,
                    attemptFailed = true,
                ),
            ),
        )

        repository.recordPlan(recorded)

        assertEquals(recorded, repository.getLatestPlan("session-1"))
    }

    @Test
    fun `legacy plans recorded before Story 3-3 decode with false defaults for the new fields`() {
        val driver: SqlDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, java.util.Properties())
        AppDatabase.Schema.create(driver)
        val database = AppDatabase(driver)
        // A plan blob exactly as Story 3.1 wrote it — no attemptFailed/exhausted keys anywhere.
        val legacyJson = """
            {"sessionId":"session-1","planId":"plan-old","decisionFrame":100,"playingTrackId":10,
             "playingBpm":128.0,"playingKey":"8A",
             "candidatePool":[{"trackId":1,"bpm":127.0,"key":"8A","harmonicScore":1.0,"bpmScore":1.0,"totalScore":2.0}],
             "filterApplied":{},"noRepeatExcluded":[],
             "chosenTrackId":1,"chosenBpm":127.0,"chosenKey":"8A","matchType":"HARMONIC"}
        """.trimIndent()
        database.mixPlansQueries.recordPlan(
            plan_id = "plan-old",
            session_id = "session-1",
            decision_frame = 100L,
            serialized_plan = legacyJson.encodeToByteArray(),
        )
        val repository = MixPlanRepository(database)

        val restored = repository.getLatestPlan("session-1")

        checkNotNull(restored)
        assertFalse(restored.exhausted, "legacy plans must decode as not-exhausted")
        assertFalse(
            restored.candidatePool.single().attemptFailed,
            "legacy candidate records must decode as not-attempt-failed",
        )
    }
}
