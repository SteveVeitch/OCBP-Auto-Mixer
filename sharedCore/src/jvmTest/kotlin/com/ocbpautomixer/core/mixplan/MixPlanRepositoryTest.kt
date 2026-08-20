package com.ocbpautomixer.core.mixplan

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ocbpautomixer.core.metadata.db.AppDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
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
}
