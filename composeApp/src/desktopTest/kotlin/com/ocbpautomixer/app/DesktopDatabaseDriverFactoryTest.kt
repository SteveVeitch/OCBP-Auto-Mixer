package com.ocbpautomixer.app

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ocbpautomixer.core.metadata.DEFAULT_DATABASE_NAME
import java.io.File
import java.nio.file.Files
import java.util.Properties
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Story 2.2 (code review, 2026-08-15): proves [DesktopDatabaseDriverFactory] creates the new
 * `analysis`/`phrase_points` sidecar tables for an existing pre-Story-2.2 desktop database (the
 * exact "existing DB" scenario Story 2.2's own Task 3 called for and had not actually been tested
 * before this review round) — desktop never records `PRAGMA user_version`, so this hand-rolled
 * probe-and-create path is the only thing that can add these tables to an already-installed DB.
 */
class DesktopDatabaseDriverFactoryTest {

    private lateinit var baseDir: File

    @BeforeTest
    fun setUp() {
        baseDir = Files.createTempDirectory("ocbp-db-migration-test").toFile()
    }

    @AfterTest
    fun tearDown() {
        baseDir.deleteRecursively()
    }

    private fun tableExists(driver: JdbcSqliteDriver, name: String): Boolean = driver.executeQuery(
        identifier = null,
        sql = "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = '$name'",
        mapper = { cursor ->
            cursor.next()
            QueryResult.Value((cursor.getLong(0) ?: 0L) > 0L)
        },
        parameters = 0,
        binders = null,
    ).value

    @Test
    fun `an existing pre-Story-2-2 database gains the analysis and phrase_points tables on open`() {
        val dbFile = File(baseDir, DEFAULT_DATABASE_NAME)
        // Build a pre-Story-2.2 database by hand: tracks (with the Story 1.5 `missing` column) + tags only.
        val setupDriver = JdbcSqliteDriver(url = "jdbc:sqlite:${dbFile.absolutePath}", properties = Properties())
        setupDriver.execute(
            null,
            "CREATE TABLE tracks (id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT, uri TEXT NOT NULL UNIQUE, file_name TEXT NOT NULL, title TEXT NOT NULL, missing INTEGER NOT NULL DEFAULT 0)",
            0,
        )
        setupDriver.execute(
            null,
            "CREATE TABLE tags (track_id INTEGER NOT NULL PRIMARY KEY REFERENCES tracks(id) ON DELETE CASCADE, genre TEXT, artist TEXT, album TEXT, year TEXT)",
            0,
        )
        setupDriver.close()

        // Re-open through the real factory, exactly as the app does on startup.
        val reopened = DesktopDatabaseDriverFactory(baseDir).createDriver() as JdbcSqliteDriver

        assertTrue(tableExists(reopened, "analysis"), "expected the analysis table to have been created")
        assertTrue(tableExists(reopened, "phrase_points"), "expected the phrase_points table to have been created")
        reopened.close()
    }

    @Test
    fun `a fresh database gets the analysis and phrase_points tables from Schema-create`() {
        val driver = DesktopDatabaseDriverFactory(baseDir).createDriver() as JdbcSqliteDriver

        assertTrue(tableExists(driver, "analysis"))
        assertTrue(tableExists(driver, "phrase_points"))
        driver.close()
    }
}
