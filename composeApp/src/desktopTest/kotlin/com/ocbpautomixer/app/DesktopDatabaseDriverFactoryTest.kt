package com.ocbpautomixer.app

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ocbpautomixer.core.metadata.DEFAULT_DATABASE_NAME
import com.ocbpautomixer.core.metadata.db.AppDatabase
import java.io.File
import java.nio.file.Files
import java.util.Properties
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Story 2-16: proves [DesktopDatabaseDriverFactory] unifies onto SQLDelight's standard migration
 * path — no hand-rolled DDL. Tests cover: fresh DB (`Schema.create`), legacy v1/v2/v3/v4 databases
 * migrated to current version via `Schema.migrate`, and the `PRAGMA user_version` lifecycle.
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

    private fun getUserVersion(driver: JdbcSqliteDriver): Long = driver.executeQuery(
        identifier = null,
        sql = "PRAGMA user_version",
        mapper = { cursor ->
            cursor.next()
            QueryResult.Value(cursor.getLong(0) ?: 0L)
        },
        parameters = 0,
        binders = null,
    ).value

    private fun hasColumn(driver: JdbcSqliteDriver, table: String, column: String): Boolean = driver.executeQuery(
        identifier = null,
        sql = "PRAGMA table_info($table)",
        mapper = { cursor ->
            var found = false
            while (cursor.next().value) {
                if (cursor.getString(1) == column) found = true
            }
            QueryResult.Value(found)
        },
        parameters = 0,
        binders = null,
    ).value

    @Test
    fun `a fresh database gets all tables from Schema-create`() {
        val driver = DesktopDatabaseDriverFactory(baseDir).createDriver() as JdbcSqliteDriver

        assertTrue(tableExists(driver, "tracks"), "tracks table expected")
        assertTrue(tableExists(driver, "tags"), "tags table expected")
        assertTrue(tableExists(driver, "analysis"), "analysis table expected")
        assertTrue(tableExists(driver, "phrase_points"), "phrase_points table expected")
        assertTrue(tableExists(driver, "no_repeat_pool"), "no_repeat_pool table expected")
        assertTrue(tableExists(driver, "pool_state"), "pool_state table expected")
        assertTrue(tableExists(driver, "mix_plans"), "mix_plans table expected")
        assertEquals(AppDatabase.Schema.version, getUserVersion(driver), "user_version should be set to current after create")
        driver.close()
    }

    @Test
    fun `a legacy v1 database migrates to current and gains all tables`() {
        val dbFile = File(baseDir, DEFAULT_DATABASE_NAME)
        // Build a v1 database by hand — tracks + tags only, no `missing` column.
        val setupDriver = JdbcSqliteDriver(url = "jdbc:sqlite:${dbFile.absolutePath}", properties = Properties())
        setupDriver.execute(
            null,
            "CREATE TABLE tracks (id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT, uri TEXT NOT NULL UNIQUE, file_name TEXT NOT NULL, title TEXT NOT NULL)",
            0,
        )
        setupDriver.execute(
            null,
            "CREATE TABLE tags (track_id INTEGER NOT NULL PRIMARY KEY REFERENCES tracks(id) ON DELETE CASCADE, genre TEXT, artist TEXT, album TEXT, year TEXT)",
            0,
        )
        setupDriver.execute(null, "INSERT INTO tracks(uri, file_name, title) VALUES ('/music/a.mp3', 'a.mp3', 'A')", 0)
        setupDriver.close()

        val reopened = DesktopDatabaseDriverFactory(baseDir).createDriver() as JdbcSqliteDriver

        assertTrue(hasColumn(reopened, "tracks", "missing"), "missing column should have been added")
        assertTrue(tableExists(reopened, "analysis"), "analysis table expected")
        assertTrue(tableExists(reopened, "phrase_points"), "phrase_points table expected")
        assertTrue(tableExists(reopened, "no_repeat_pool"), "no_repeat_pool table expected")
        assertTrue(tableExists(reopened, "pool_state"), "pool_state table expected")
        assertTrue(tableExists(reopened, "mix_plans"), "mix_plans table expected")
        assertEquals(1L, reopened.executeQuery(null, "SELECT COUNT(*) FROM tracks", { c -> c.next(); QueryResult.Value(c.getLong(0)) }, 0, null).value, "existing row should survive")
        assertEquals(AppDatabase.Schema.version, getUserVersion(reopened), "user_version should be set to current after migration")
        reopened.close()
    }

    @Test
    fun `a legacy v2 database migrates to current and gains all tables`() {
        val dbFile = File(baseDir, DEFAULT_DATABASE_NAME)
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
        setupDriver.execute(null, "INSERT INTO tracks(uri, file_name, title) VALUES ('/music/a.mp3', 'a.mp3', 'A')", 0)
        setupDriver.close()

        val reopened = DesktopDatabaseDriverFactory(baseDir).createDriver() as JdbcSqliteDriver

        assertTrue(tableExists(reopened, "analysis"), "analysis table expected")
        assertTrue(tableExists(reopened, "phrase_points"), "phrase_points table expected")
        assertTrue(tableExists(reopened, "no_repeat_pool"), "no_repeat_pool table expected")
        assertTrue(tableExists(reopened, "pool_state"), "pool_state table expected")
        assertTrue(tableExists(reopened, "mix_plans"), "mix_plans table expected")
        assertEquals(AppDatabase.Schema.version, getUserVersion(reopened), "user_version should be set to current after migration")
        reopened.close()
    }

    @Test
    fun `a legacy v3 database migrates to current and gains the prep-e tables`() {
        val dbFile = File(baseDir, DEFAULT_DATABASE_NAME)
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
        setupDriver.execute(
            null,
            """CREATE TABLE analysis (
                track_id INTEGER NOT NULL PRIMARY KEY REFERENCES tracks(id),
                bpm REAL, musical_key TEXT, beat_grid_start_frame INTEGER,
                beat_grid_interval_frames INTEGER, waveform_overview BLOB, analysis_version INTEGER NOT NULL
            )""",
            0,
        )
        setupDriver.execute(
            null,
            """CREATE TABLE phrase_points (
                track_id INTEGER NOT NULL REFERENCES tracks(id),
                frame_position INTEGER NOT NULL, point_type TEXT NOT NULL
            )""",
            0,
        )
        setupDriver.execute(null, "INSERT INTO tracks(uri, file_name, title) VALUES ('/music/a.mp3', 'a.mp3', 'A')", 0)
        setupDriver.close()

        val reopened = DesktopDatabaseDriverFactory(baseDir).createDriver() as JdbcSqliteDriver

        assertTrue(tableExists(reopened, "no_repeat_pool"), "no_repeat_pool table expected")
        assertTrue(tableExists(reopened, "pool_state"), "pool_state table expected")
        assertTrue(tableExists(reopened, "mix_plans"), "mix_plans table expected")
        assertEquals(AppDatabase.Schema.version, getUserVersion(reopened), "user_version should be set to current after migration")
        reopened.close()
    }

    @Test
    fun `a legacy v4 database migrates to current and gains the raw_bpm column`() {
        val dbFile = File(baseDir, DEFAULT_DATABASE_NAME)
        val setupDriver = JdbcSqliteDriver(url = "jdbc:sqlite:${dbFile.absolutePath}", properties = Properties())
        setupDriver.execute(
            null,
            "CREATE TABLE tracks (id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT, uri TEXT NOT NULL UNIQUE, file_name TEXT NOT NULL, title TEXT NOT NULL, missing INTEGER NOT NULL DEFAULT 0)",
            0,
        )
        setupDriver.execute(
            null,
            """CREATE TABLE analysis (
                track_id INTEGER NOT NULL PRIMARY KEY REFERENCES tracks(id),
                bpm REAL, musical_key TEXT, beat_grid_start_frame INTEGER,
                beat_grid_interval_frames INTEGER, waveform_overview BLOB, analysis_version INTEGER NOT NULL
            )""",
            0,
        )
        setupDriver.execute(
            null,
            "CREATE TABLE no_repeat_pool (track_id INTEGER NOT NULL REFERENCES tracks(id), played_at_frame INTEGER NOT NULL, session_id TEXT NOT NULL, UNIQUE(track_id, session_id))",
            0,
        )
        setupDriver.execute(
            null,
            "CREATE TABLE pool_state (session_id TEXT NOT NULL UNIQUE, total_pool_size INTEGER NOT NULL DEFAULT 0, analysis_pending_count INTEGER NOT NULL DEFAULT 0, exhausted INTEGER NOT NULL DEFAULT 0, last_updated_frame INTEGER NOT NULL DEFAULT 0)",
            0,
        )
        setupDriver.execute(
            null,
            "CREATE TABLE mix_plans (plan_id TEXT NOT NULL PRIMARY KEY, session_id TEXT NOT NULL, decision_frame INTEGER NOT NULL, serialized_plan BLOB NOT NULL)",
            0,
        )
        setupDriver.execute(null, "INSERT INTO tracks(uri, file_name, title) VALUES ('/music/a.mp3', 'a.mp3', 'A')", 0)
        setupDriver.close()

        val reopened = DesktopDatabaseDriverFactory(baseDir).createDriver() as JdbcSqliteDriver

        assertTrue(hasColumn(reopened, "analysis", "raw_bpm"), "raw_bpm column expected")
        assertEquals(AppDatabase.Schema.version, getUserVersion(reopened), "user_version should be set to current after migration")
        reopened.close()
    }

    @Test
    fun `a legacy v6 database migrates to current and gains the structure columns`() {
        val dbFile = File(baseDir, DEFAULT_DATABASE_NAME)
        val setupDriver = JdbcSqliteDriver(url = "jdbc:sqlite:${dbFile.absolutePath}", properties = Properties())
        setupDriver.execute(
            null,
            "CREATE TABLE tracks (id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT, uri TEXT NOT NULL UNIQUE, file_name TEXT NOT NULL, title TEXT NOT NULL, missing INTEGER NOT NULL DEFAULT 0)",
            0,
        )
        setupDriver.execute(
            null,
            """CREATE TABLE analysis (
                track_id INTEGER NOT NULL PRIMARY KEY REFERENCES tracks(id),
                bpm REAL, musical_key TEXT, beat_grid_start_frame INTEGER,
                beat_grid_interval_frames INTEGER, waveform_overview BLOB, analysis_version INTEGER NOT NULL,
                raw_bpm REAL, decoded_total_frames INTEGER
            )""",
            0,
        )
        setupDriver.execute(
            null,
            "CREATE TABLE no_repeat_pool (track_id INTEGER NOT NULL REFERENCES tracks(id), played_at_frame INTEGER NOT NULL, session_id TEXT NOT NULL, UNIQUE(track_id, session_id))",
            0,
        )
        setupDriver.execute(null, "INSERT INTO tracks(uri, file_name, title) VALUES ('/music/a.mp3', 'a.mp3', 'A')", 0)
        setupDriver.execute(null, "INSERT INTO analysis(track_id, bpm, musical_key, analysis_version) VALUES (1, 156.0, '8A', 3)", 0)
        setupDriver.close()

        val reopened = DesktopDatabaseDriverFactory(baseDir).createDriver() as JdbcSqliteDriver

        assertTrue(hasColumn(reopened, "analysis", "beat_grid_doc"), "beat_grid_doc column expected")
        assertTrue(hasColumn(reopened, "analysis", "outro_anatomy_doc"), "outro_anatomy_doc column expected")
        assertTrue(hasColumn(reopened, "analysis", "phrase_map_doc"), "phrase_map_doc column expected")
        assertTrue(hasColumn(reopened, "analysis", "structure_fingerprint"), "structure_fingerprint column expected")
        assertEquals(1L, reopened.executeQuery(null, "SELECT COUNT(*) FROM analysis", { c -> c.next(); QueryResult.Value(c.getLong(0)) }, 0, null).value, "existing analysis row should survive")
        assertEquals(AppDatabase.Schema.version, getUserVersion(reopened), "user_version should be set to current after migration")
        reopened.close()
    }

    @Test
    fun `a legacy v8 database migrates to current and gains the suggest candidates column`() {
        val dbFile = File(baseDir, DEFAULT_DATABASE_NAME)
        val setupDriver = JdbcSqliteDriver(url = "jdbc:sqlite:${dbFile.absolutePath}", properties = Properties())
        // Story 8.4: the post-8.2 shape — owner document columns present, `suggest_candidates_doc`
        // absent (a real device's state before this migration).
        setupDriver.execute(
            null,
            "CREATE TABLE tracks (id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT, uri TEXT NOT NULL UNIQUE, file_name TEXT NOT NULL, title TEXT NOT NULL, missing INTEGER NOT NULL DEFAULT 0)",
            0,
        )
        setupDriver.execute(
            null,
            """CREATE TABLE analysis (
                track_id INTEGER NOT NULL PRIMARY KEY REFERENCES tracks(id),
                bpm REAL, musical_key TEXT, beat_grid_start_frame INTEGER,
                beat_grid_interval_frames INTEGER, waveform_overview BLOB, analysis_version INTEGER NOT NULL,
                raw_bpm REAL, decoded_total_frames INTEGER, beat_grid_doc BLOB, outro_anatomy_doc BLOB,
                phrase_map_doc BLOB, structure_fingerprint TEXT, owner_grid_calibration_doc BLOB,
                owner_cue_doc BLOB
            )""",
            0,
        )
        setupDriver.execute(
            null,
            "CREATE TABLE no_repeat_pool (track_id INTEGER NOT NULL REFERENCES tracks(id), played_at_frame INTEGER NOT NULL, session_id TEXT NOT NULL, UNIQUE(track_id, session_id))",
            0,
        )
        setupDriver.execute(null, "INSERT INTO tracks(uri, file_name, title) VALUES ('/music/a.mp3', 'a.mp3', 'A')", 0)
        setupDriver.execute(null, "INSERT INTO analysis(track_id, bpm, musical_key, analysis_version) VALUES (1, 156.0, '8A', 3)", 0)
        setupDriver.close()

        val reopened = DesktopDatabaseDriverFactory(baseDir).createDriver() as JdbcSqliteDriver

        assertTrue(hasColumn(reopened, "analysis", "suggest_candidates_doc"), "suggest_candidates_doc column expected")
        assertEquals(1L, reopened.executeQuery(null, "SELECT COUNT(*) FROM analysis", { c -> c.next(); QueryResult.Value(c.getLong(0)) }, 0, null).value, "existing analysis row should survive")
        assertEquals(AppDatabase.Schema.version, getUserVersion(reopened), "user_version should be set to current after migration")
        reopened.close()
    }

    @Test
    fun `a database at user_version 8 migrates through the standard path and gains the suggest candidates column`() {
        // Review loop 2 (BH2-6): the STANDARD post-8.2 upgrade state — the pragma correctly written
        // at 8, so the open takes `migrateToCurrentSchema`'s case-3 `Schema.migrate(8, 9)` branch
        // (the legacy probe only guards `user_version == 0`).
        val dbFile = File(baseDir, DEFAULT_DATABASE_NAME)
        val setupDriver = JdbcSqliteDriver(url = "jdbc:sqlite:${dbFile.absolutePath}", properties = Properties())
        setupDriver.execute(
            null,
            "CREATE TABLE tracks (id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT, uri TEXT NOT NULL UNIQUE, file_name TEXT NOT NULL, title TEXT NOT NULL, missing INTEGER NOT NULL DEFAULT 0)",
            0,
        )
        setupDriver.execute(
            null,
            """CREATE TABLE analysis (
                track_id INTEGER NOT NULL PRIMARY KEY REFERENCES tracks(id),
                bpm REAL, musical_key TEXT, beat_grid_start_frame INTEGER,
                beat_grid_interval_frames INTEGER, waveform_overview BLOB, analysis_version INTEGER NOT NULL,
                raw_bpm REAL, decoded_total_frames INTEGER, beat_grid_doc BLOB, outro_anatomy_doc BLOB,
                phrase_map_doc BLOB, structure_fingerprint TEXT, owner_grid_calibration_doc BLOB,
                owner_cue_doc BLOB
            )""",
            0,
        )
        setupDriver.execute(
            null,
            "CREATE TABLE no_repeat_pool (track_id INTEGER NOT NULL REFERENCES tracks(id), played_at_frame INTEGER NOT NULL, session_id TEXT NOT NULL, UNIQUE(track_id, session_id))",
            0,
        )
        setupDriver.execute(null, "INSERT INTO tracks(uri, file_name, title) VALUES ('/music/a.mp3', 'a.mp3', 'A')", 0)
        setupDriver.execute(null, "INSERT INTO analysis(track_id, bpm, musical_key, analysis_version) VALUES (1, 156.0, '8A', 3)", 0)
        setupDriver.execute(null, "PRAGMA user_version = 8", 0)
        setupDriver.close()

        val reopened = DesktopDatabaseDriverFactory(baseDir).createDriver() as JdbcSqliteDriver

        assertTrue(hasColumn(reopened, "analysis", "suggest_candidates_doc"), "the case-3 migration applies 8.sqm")
        assertEquals(1L, reopened.executeQuery(null, "SELECT COUNT(*) FROM analysis", { c -> c.next(); QueryResult.Value(c.getLong(0)) }, 0, null).value, "existing analysis row should survive")
        assertEquals(AppDatabase.Schema.version, getUserVersion(reopened), "user_version should be set to current after migration")
        reopened.close()
    }

    @Test
    fun `a partially applied v9 database (user_version 0, no suggest column) is repaired via the legacy probe`() {
        // Story 8.4: the crash-between-migrate-and-pragma case. Every other column exists, but the
        // 8.sqm ALTER has not landed and the pragma was never written — the probe must detect v8
        // (never "current") and apply 8.sqm, or the DB stays permanently missing the column.
        val dbFile = File(baseDir, DEFAULT_DATABASE_NAME)
        val setupDriver = JdbcSqliteDriver(url = "jdbc:sqlite:${dbFile.absolutePath}", properties = Properties())
        setupDriver.execute(
            null,
            "CREATE TABLE tracks (id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT, uri TEXT NOT NULL UNIQUE, file_name TEXT NOT NULL, title TEXT NOT NULL, missing INTEGER NOT NULL DEFAULT 0)",
            0,
        )
        setupDriver.execute(
            null,
            """CREATE TABLE analysis (
                track_id INTEGER NOT NULL PRIMARY KEY REFERENCES tracks(id),
                bpm REAL, musical_key TEXT, beat_grid_start_frame INTEGER,
                beat_grid_interval_frames INTEGER, waveform_overview BLOB, analysis_version INTEGER NOT NULL,
                raw_bpm REAL, decoded_total_frames INTEGER, beat_grid_doc BLOB, outro_anatomy_doc BLOB,
                phrase_map_doc BLOB, structure_fingerprint TEXT, owner_grid_calibration_doc BLOB,
                owner_cue_doc BLOB
            )""",
            0,
        )
        setupDriver.execute(
            null,
            "CREATE TABLE no_repeat_pool (track_id INTEGER NOT NULL REFERENCES tracks(id), played_at_frame INTEGER NOT NULL, session_id TEXT NOT NULL, UNIQUE(track_id, session_id))",
            0,
        )
        setupDriver.close()

        val reopened = DesktopDatabaseDriverFactory(baseDir).createDriver() as JdbcSqliteDriver

        assertTrue(hasColumn(reopened, "analysis", "suggest_candidates_doc"), "the probe must repair the missing 8.sqm column")
        assertEquals(AppDatabase.Schema.version, getUserVersion(reopened), "user_version should be set to current after the repair")
        reopened.close()
    }

    @Test
    fun `an already-current database does not re-migrate`() {
        val dbFile = File(baseDir, DEFAULT_DATABASE_NAME)
        // Create via factory (fresh → Schema.create → user_version=AppDatabase.Schema.version).
        val driver1 = DesktopDatabaseDriverFactory(baseDir).createDriver() as JdbcSqliteDriver
        driver1.close()

        // Re-open — user_version is already current, nothing should happen.
        val driver2 = DesktopDatabaseDriverFactory(baseDir).createDriver() as JdbcSqliteDriver
        assertEquals(AppDatabase.Schema.version, getUserVersion(driver2), "user_version should remain at the current version")
        assertTrue(tableExists(driver2, "tracks"), "tracks table should still exist")
        driver2.close()
    }
}
