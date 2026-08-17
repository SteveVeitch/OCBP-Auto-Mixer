package com.ocbpautomixer.core.metadata

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ocbpautomixer.core.metadata.db.AppDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NoRepeatPoolRepositoryTest {

    private fun inMemoryDatabase(): AppDatabase {
        val driver: SqlDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, java.util.Properties())
        AppDatabase.Schema.create(driver)
        return AppDatabase(driver)
    }

    private fun insertTrack(database: AppDatabase, uri: String): Long {
        database.tracksQueries.insertOrIgnore(uri = uri, file_name = "$uri.mp3", title = "Title")
        return database.tracksQueries.trackIdByUri(uri).executeAsOne()
    }

    @Test
    fun `markPlayed then isExcluded returns true`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://a")
        val repo = NoRepeatPoolRepository(database)

        repo.markPlayed(trackId, 1000L, "session-1")

        assertTrue(repo.isExcluded(trackId, "session-1"))
    }

    @Test
    fun `isExcluded returns false for a track that was not played`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://b")
        val repo = NoRepeatPoolRepository(database)

        assertFalse(repo.isExcluded(trackId, "session-1"))
    }

    @Test
    fun `isExcluded returns false for a different session`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://c")
        val repo = NoRepeatPoolRepository(database)

        repo.markPlayed(trackId, 1000L, "session-1")

        assertFalse(repo.isExcluded(trackId, "session-2"))
    }

    @Test
    fun `excludedTrackIds returns tracks in played order`() {
        val database = inMemoryDatabase()
        val id1 = insertTrack(database, "content://d1")
        val id2 = insertTrack(database, "content://d2")
        val id3 = insertTrack(database, "content://d3")
        val repo = NoRepeatPoolRepository(database)

        repo.markPlayed(id1, 100L, "session-1")
        repo.markPlayed(id2, 200L, "session-1")
        repo.markPlayed(id3, 300L, "session-1")

        val excluded = repo.excludedTrackIds("session-1")
        assertEquals(listOf(id3, id2, id1), excluded)
    }

    @Test
    fun `purgeExpired removes entries older than the cutoff`() {
        val database = inMemoryDatabase()
        val id1 = insertTrack(database, "content://e1")
        val id2 = insertTrack(database, "content://e2")
        val id3 = insertTrack(database, "content://e3")
        val repo = NoRepeatPoolRepository(database)

        repo.markPlayed(id1, 100L, "session-1")
        repo.markPlayed(id2, 500L, "session-1")
        repo.markPlayed(id3, 900L, "session-1")

        // currentFrame=1000, ttlFrames=500 → cutoff=500 → only id1 (100) is purged
        repo.purgeExpired(1000L, 500L, "session-1")

        assertFalse(repo.isExcluded(id1, "session-1"))
        assertTrue(repo.isExcluded(id2, "session-1"))
        assertTrue(repo.isExcluded(id3, "session-1"))
    }

    @Test
    fun `purgeExpired does not affect other sessions`() {
        val database = inMemoryDatabase()
        val id1 = insertTrack(database, "content://f1")
        val repo = NoRepeatPoolRepository(database)

        repo.markPlayed(id1, 100L, "session-1")
        repo.markPlayed(id1, 100L, "session-2")

        repo.purgeExpired(1000L, 500L, "session-1")

        assertTrue(repo.isExcluded(id1, "session-2"))
    }

    @Test
    fun `clear removes all entries for the session`() {
        val database = inMemoryDatabase()
        val id1 = insertTrack(database, "content://g1")
        val id2 = insertTrack(database, "content://g2")
        val repo = NoRepeatPoolRepository(database)

        repo.markPlayed(id1, 100L, "session-1")
        repo.markPlayed(id2, 200L, "session-1")

        repo.clear("session-1")

        assertFalse(repo.isExcluded(id1, "session-1"))
        assertFalse(repo.isExcluded(id2, "session-1"))
        assertEquals(emptyList(), repo.excludedTrackIds("session-1"))
    }

    @Test
    fun `clear does not affect other sessions`() {
        val database = inMemoryDatabase()
        val id1 = insertTrack(database, "content://h1")
        val repo = NoRepeatPoolRepository(database)

        repo.markPlayed(id1, 100L, "session-1")
        repo.markPlayed(id1, 100L, "session-2")

        repo.clear("session-1")

        assertFalse(repo.isExcluded(id1, "session-1"))
        assertTrue(repo.isExcluded(id1, "session-2"))
    }

    @Test
    fun `duplicate markPlayed is deduplicated by UNIQUE constraint`() {
        val database = inMemoryDatabase()
        val id1 = insertTrack(database, "content://i1")
        val repo = NoRepeatPoolRepository(database)

        repo.markPlayed(id1, 100L, "session-1")
        repo.markPlayed(id1, 200L, "session-1")

        val excluded = repo.excludedTrackIds("session-1")
        assertEquals(1, excluded.size)
        assertEquals(id1, excluded[0])
    }
}
