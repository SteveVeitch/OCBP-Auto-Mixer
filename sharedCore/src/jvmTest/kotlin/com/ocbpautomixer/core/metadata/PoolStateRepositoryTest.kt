package com.ocbpautomixer.core.metadata

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ocbpautomixer.core.metadata.db.AppDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PoolStateRepositoryTest {

    private fun inMemoryDatabase(): AppDatabase {
        val driver: SqlDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, java.util.Properties())
        AppDatabase.Schema.create(driver)
        return AppDatabase(driver)
    }

    @Test
    fun `upsert then get round-trips the pool state`() {
        val database = inMemoryDatabase()
        val repo = PoolStateRepository(database)

        repo.upsert("session-1", 50L, 3L, false, 1000L)

        val state = repo.get("session-1")
        assertEquals("session-1", state?.sessionId)
        assertEquals(50L, state?.totalPoolSize)
        assertEquals(3L, state?.analysisPendingCount)
        assertFalse(state!!.exhausted)
        assertEquals(1000L, state.lastUpdatedFrame)
    }

    @Test
    fun `get returns null when no state exists for session`() {
        val database = inMemoryDatabase()
        val repo = PoolStateRepository(database)

        assertNull(repo.get("nonexistent"))
    }

    @Test
    fun `upsert is idempotent - a re-save replaces the previous state`() {
        val database = inMemoryDatabase()
        val repo = PoolStateRepository(database)

        repo.upsert("session-1", 50L, 3L, false, 1000L)
        repo.upsert("session-1", 60L, 0L, true, 2000L)

        val state = repo.get("session-1")
        assertEquals(60L, state?.totalPoolSize)
        assertEquals(0L, state?.analysisPendingCount)
        assertTrue(state!!.exhausted)
        assertEquals(2000L, state.lastUpdatedFrame)
    }

    @Test
    fun `markExhausted sets the exhausted flag`() {
        val database = inMemoryDatabase()
        val repo = PoolStateRepository(database)

        repo.upsert("session-1", 10L, 0L, false, 500L)
        repo.markExhausted("session-1")

        val state = repo.get("session-1")
        assertTrue(state!!.exhausted)
    }

    @Test
    fun `reset removes the session state`() {
        val database = inMemoryDatabase()
        val repo = PoolStateRepository(database)

        repo.upsert("session-1", 10L, 0L, false, 500L)
        repo.reset("session-1")

        assertNull(repo.get("session-1"))
    }

    @Test
    fun `reset does not affect other sessions`() {
        val database = inMemoryDatabase()
        val repo = PoolStateRepository(database)

        repo.upsert("session-1", 10L, 0L, false, 500L)
        repo.upsert("session-2", 20L, 0L, false, 600L)
        repo.reset("session-1")

        assertNull(repo.get("session-1"))
        assertEquals(20L, repo.get("session-2")?.totalPoolSize)
    }
}
