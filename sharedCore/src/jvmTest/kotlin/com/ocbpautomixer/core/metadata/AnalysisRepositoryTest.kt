package com.ocbpautomixer.core.metadata

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ocbpautomixer.core.analysis.AnalysisResult
import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.metadata.db.AppDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AnalysisRepositoryTest {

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
    fun `save then load round-trips the exact analysis result`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://a")
        val repository = AnalysisRepository(database)
        val result = AnalysisResult(
            analysisVersion = AnalysisResult.CURRENT_VERSION,
            bpm = 128.5f,
            musicalKey = "8A",
            beatGrid = BeatGrid(startFrame = 0L, intervalFrames = 22_500L),
        )

        repository.saveAnalysis(trackId, result)
        val loaded = repository.loadAnalysis(trackId)

        assertEquals(result, loaded)
    }

    @Test
    fun `loadAnalysis returns null when no analysis exists for the track`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://b")
        val repository = AnalysisRepository(database)

        assertNull(repository.loadAnalysis(trackId))
    }

    @Test
    fun `save is idempotent - a re-save replaces the previous result`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://c")
        val repository = AnalysisRepository(database)

        repository.saveAnalysis(trackId, AnalysisResult(1, 120f, "5A", BeatGrid(0, 100)))
        repository.saveAnalysis(trackId, AnalysisResult(1, 128f, "8B", BeatGrid(0, 90)))

        val loaded = repository.loadAnalysis(trackId)
        assertEquals(128f, loaded?.bpm)
        assertEquals("8B", loaded?.musicalKey)
    }

    @Test
    fun `a result with a null bpm and key round-trips a null beat grid`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://d")
        val repository = AnalysisRepository(database)
        val result = AnalysisResult(analysisVersion = 1, bpm = null, musicalKey = null, beatGrid = null)

        repository.saveAnalysis(trackId, result)

        assertEquals(result, repository.loadAnalysis(trackId))
    }

    @Test
    fun `rawBpm round-trips through save and load (Story 2_23 code review, AC-8)`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://e")
        val repository = AnalysisRepository(database)
        val result = AnalysisResult(
            analysisVersion = AnalysisResult.CURRENT_VERSION,
            bpm = 156f,
            musicalKey = "8A",
            beatGrid = BeatGrid(startFrame = 0L, intervalFrames = 18_462L),
            rawBpm = 39f,
        )

        repository.saveAnalysis(trackId, result)

        assertEquals(result, repository.loadAnalysis(trackId))
        assertEquals(39f, repository.loadAnalysis(trackId)?.rawBpm)
    }

    @Test
    fun `a result with no rawBpm supplied round-trips a null rawBpm`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://f")
        val repository = AnalysisRepository(database)
        val result = AnalysisResult(analysisVersion = AnalysisResult.CURRENT_VERSION, bpm = 128f, musicalKey = "8A", beatGrid = null)

        repository.saveAnalysis(trackId, result)

        assertEquals(null, repository.loadAnalysis(trackId)?.rawBpm)
    }
}
