package com.ocbpautomixer.core.metadata

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ocbpautomixer.core.metadata.db.AppDatabase
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Proves the hand-authored v1→v2 migration (`migrations/1.sqm`, Story 1.5, AD-11): a v1 database
 * (pre-Story-1.5 schema, no `missing` column) built by hand upgrades cleanly through
 * `AppDatabase.Schema.migrate` and existing rows survive with the new column defaulting to 0
 * (not missing). This is what protects the on-device Android DBs from Stories 1.1–1.4, which
 * `AndroidSqliteDriver` migrates automatically via `PRAGMA user_version` on next open.
 */
class MigrationTest {

    @Test
    fun `v1 schema migrates to v2 adding the missing column and preserving existing rows`() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties())
        // Build a v1 database by hand — the pre-Story-1.5 schema, no `missing` column.
        driver.execute(
            null,
            "CREATE TABLE tracks (id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT, uri TEXT NOT NULL UNIQUE, file_name TEXT NOT NULL, title TEXT NOT NULL)",
            0,
        )
        driver.execute(
            null,
            "CREATE TABLE tags (track_id INTEGER NOT NULL PRIMARY KEY REFERENCES tracks(id) ON DELETE CASCADE, genre TEXT, artist TEXT, album TEXT, year TEXT)",
            0,
        )
        driver.execute(null, "INSERT INTO tracks(uri, file_name, title) VALUES ('/music/a.mp3', 'a.mp3', 'A')", 0)

        AppDatabase.Schema.migrate(driver, oldVersion = 1, newVersion = 2)

        assertEquals(true, hasMissingColumn(driver))
        assertEquals(1L, scalarLong(driver, "SELECT COUNT(*) FROM tracks"))
        assertEquals(0L, scalarLong(driver, "SELECT missing FROM tracks WHERE uri = '/music/a.mp3'"))
    }

    /**
     * Story 2.2 (`migrations/2.sqm`, code review 2026-08-15): proves the Android migration path
     * (`AndroidSqliteDriver`'s automatic `PRAGMA user_version` upgrade → `Schema.migrate`) creates
     * the new `analysis`/`phrase_points` sidecar tables for a device already at v2 (post-Story-1.5,
     * pre-Story-2.2) — the exact "existing pre-Story-2.2 DB" scenario Story 2.2's own Task 3 called
     * for and had not actually tested before this review round.
     */
    @Test
    fun `v2 schema migrates to v3 adding the analysis and phrase_points tables`() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties())
        // Build a v2 database by hand — Story 1.5's schema (tracks with `missing`, tags), the
        // shape every real device already has before this migration runs.
        driver.execute(
            null,
            "CREATE TABLE tracks (id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT, uri TEXT NOT NULL UNIQUE, file_name TEXT NOT NULL, title TEXT NOT NULL, missing INTEGER NOT NULL DEFAULT 0)",
            0,
        )
        driver.execute(
            null,
            "CREATE TABLE tags (track_id INTEGER NOT NULL PRIMARY KEY REFERENCES tracks(id) ON DELETE CASCADE, genre TEXT, artist TEXT, album TEXT, year TEXT)",
            0,
        )
        driver.execute(null, "INSERT INTO tracks(uri, file_name, title) VALUES ('/music/a.mp3', 'a.mp3', 'A')", 0)

        AppDatabase.Schema.migrate(driver, oldVersion = 2, newVersion = 3)

        assertEquals(true, tableExists(driver, "analysis"))
        assertEquals(true, tableExists(driver, "phrase_points"))
        assertEquals(1L, scalarLong(driver, "SELECT COUNT(*) FROM tracks"))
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

    private fun hasMissingColumn(driver: JdbcSqliteDriver): Boolean = driver.executeQuery(
        identifier = null,
        sql = "PRAGMA table_info(tracks)",
        mapper = { cursor ->
            var found = false
            while (cursor.next().value) {
                if (cursor.getString(1) == "missing") found = true
            }
            QueryResult.Value(found)
        },
        parameters = 0,
        binders = null,
    ).value

    private fun scalarLong(driver: JdbcSqliteDriver, sql: String): Long = driver.executeQuery(
        identifier = null,
        sql = sql,
        mapper = { cursor ->
            cursor.next()
            QueryResult.Value(cursor.getLong(0) ?: 0L)
        },
        parameters = 0,
        binders = null,
    ).value
}
