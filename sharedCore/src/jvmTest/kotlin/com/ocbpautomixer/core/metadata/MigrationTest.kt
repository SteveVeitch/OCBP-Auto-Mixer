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

    /**
     * Story 2-16 (`migrations/3.sqm`): proves the Prep E tables (`no_repeat_pool`,
     * `pool_state`, `mix_plans`) are created by `Schema.migrate` from a v3 schema —
     * the exact "existing pre-2.14 DB" scenario that the desktop hand-rolled path handled
     * and the unified path must now cover.
     */
    @Test
    fun `v3 schema migrates to v4 adding the no_repeat_pool pool_state and mix_plans tables`() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties())
        // Build a v3 database by hand — post-Story-2.2 schema (tracks + missing + tags + analysis + phrase_points).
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
        driver.execute(
            null,
            """CREATE TABLE analysis (
                track_id INTEGER NOT NULL PRIMARY KEY REFERENCES tracks(id),
                bpm REAL, musical_key TEXT, beat_grid_start_frame INTEGER,
                beat_grid_interval_frames INTEGER, waveform_overview BLOB, analysis_version INTEGER NOT NULL
            )""",
            0,
        )
        driver.execute(
            null,
            """CREATE TABLE phrase_points (
                track_id INTEGER NOT NULL REFERENCES tracks(id),
                frame_position INTEGER NOT NULL, point_type TEXT NOT NULL
            )""",
            0,
        )
        driver.execute(null, "INSERT INTO tracks(uri, file_name, title) VALUES ('/music/a.mp3', 'a.mp3', 'A')", 0)

        AppDatabase.Schema.migrate(driver, oldVersion = 3, newVersion = 4)

        assertEquals(true, tableExists(driver, "no_repeat_pool"))
        assertEquals(true, tableExists(driver, "pool_state"))
        assertEquals(true, tableExists(driver, "mix_plans"))
        assertEquals(1L, scalarLong(driver, "SELECT COUNT(*) FROM tracks"))
    }

    /**
     * Story 2.23 code review (`migrations/4.sqm`, AC-8 decision resolution, 2026-09-02): proves the
     * v4→v5 migration adds `analysis.raw_bpm` as a nullable column with existing rows surviving
     * (defaulting to NULL, not dropped or errored on) — the exact "existing pre-2.23 DB" scenario
     * `TrackAnalysisResolver`'s new range-recorrection step depends on tolerating gracefully.
     */
    @Test
    fun `v4 schema migrates to v5 adding the raw_bpm column and preserving existing analysis rows`() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties())
        // Build a v4 database by hand — post-Story-2.16 schema, no `raw_bpm` column yet.
        driver.execute(
            null,
            "CREATE TABLE tracks (id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT, uri TEXT NOT NULL UNIQUE, file_name TEXT NOT NULL, title TEXT NOT NULL, missing INTEGER NOT NULL DEFAULT 0)",
            0,
        )
        driver.execute(
            null,
            """CREATE TABLE analysis (
                track_id INTEGER NOT NULL PRIMARY KEY REFERENCES tracks(id),
                bpm REAL, musical_key TEXT, beat_grid_start_frame INTEGER,
                beat_grid_interval_frames INTEGER, waveform_overview BLOB, analysis_version INTEGER NOT NULL
            )""",
            0,
        )
        driver.execute(null, "INSERT INTO tracks(uri, file_name, title) VALUES ('/music/a.mp3', 'a.mp3', 'A')", 0)
        driver.execute(
            null,
            "INSERT INTO analysis(track_id, bpm, musical_key, analysis_version) VALUES (1, 156.0, '8A', 1)",
            0,
        )

        AppDatabase.Schema.migrate(driver, oldVersion = 4, newVersion = 5)

        assertEquals(true, hasColumn(driver, "analysis", "raw_bpm"))
        assertEquals(156.0, scalarDouble(driver, "SELECT bpm FROM analysis WHERE track_id = 1"), "existing bpm row must survive")
        assertEquals(null, scalarNullableDouble(driver, "SELECT raw_bpm FROM analysis WHERE track_id = 1"), "raw_bpm defaults to NULL for a pre-existing row")
    }

    /**
     * Diagnosis fix 2026-09-15 (`migrations/5.sqm`): proves the v5→v6 migration adds
     * `analysis.decoded_total_frames` as a nullable column with existing rows surviving (defaulting
     * to NULL, not dropped or errored on) — the exact "existing pre-fix DB" scenario the planner's
     * verified-runway falls back to `totalFrames` for until the track next passes a detection pass.
     */
    @Test
    fun `v5 schema migrates to v6 adding the decoded_total_frames column and preserving existing analysis rows`() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties())
        // Build a v5 database by hand — post-Story-2.23 schema, no `decoded_total_frames` column yet.
        driver.execute(
            null,
            "CREATE TABLE tracks (id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT, uri TEXT NOT NULL UNIQUE, file_name TEXT NOT NULL, title TEXT NOT NULL, missing INTEGER NOT NULL DEFAULT 0)",
            0,
        )
        driver.execute(
            null,
            """CREATE TABLE analysis (
                track_id INTEGER NOT NULL PRIMARY KEY REFERENCES tracks(id),
                bpm REAL, musical_key TEXT, beat_grid_start_frame INTEGER,
                beat_grid_interval_frames INTEGER, waveform_overview BLOB, analysis_version INTEGER NOT NULL, raw_bpm REAL
            )""",
            0,
        )
        driver.execute(null, "INSERT INTO tracks(uri, file_name, title) VALUES ('/music/a.mp3', 'a.mp3', 'A')", 0)
        driver.execute(
            null,
            "INSERT INTO analysis(track_id, bpm, musical_key, analysis_version) VALUES (1, 156.0, '8A', 2)",
            0,
        )

        AppDatabase.Schema.migrate(driver, oldVersion = 5, newVersion = 6)

        assertEquals(true, hasColumn(driver, "analysis", "decoded_total_frames"))
        assertEquals(156.0, scalarDouble(driver, "SELECT bpm FROM analysis WHERE track_id = 1"), "existing bpm row must survive")
        assertEquals(
            null,
            scalarNullableLong(driver, "SELECT decoded_total_frames FROM analysis WHERE track_id = 1"),
            "decoded_total_frames defaults to NULL for a pre-existing row",
        )
    }

    /**
     * Story 6-1 (AD-26, `migrations/6.sqm`): proves the v6→v7 migration adds the four additive,
     * presence-gated structure columns to `analysis` (`beat_grid_doc`, `outro_anatomy_doc`,
     * `phrase_map_doc` BLOB; `structure_fingerprint` TEXT) as nullable, with existing rows surviving
     * — the exact "existing pre-Story-6.1 DB" scenario whose derived structure simply reads absent
     * (never analysis-pending).
     */
    @Test
    fun `v6 schema migrates to v7 adding the structure columns and preserving existing analysis rows`() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties())
        // Build a v6 database by hand — post-diagnosis-fix schema, no structure columns yet.
        driver.execute(
            null,
            "CREATE TABLE tracks (id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT, uri TEXT NOT NULL UNIQUE, file_name TEXT NOT NULL, title TEXT NOT NULL, missing INTEGER NOT NULL DEFAULT 0)",
            0,
        )
        driver.execute(
            null,
            """CREATE TABLE analysis (
                track_id INTEGER NOT NULL PRIMARY KEY REFERENCES tracks(id),
                bpm REAL, musical_key TEXT, beat_grid_start_frame INTEGER,
                beat_grid_interval_frames INTEGER, waveform_overview BLOB, analysis_version INTEGER NOT NULL,
                raw_bpm REAL, decoded_total_frames INTEGER
            )""",
            0,
        )
        driver.execute(null, "INSERT INTO tracks(uri, file_name, title) VALUES ('/music/a.mp3', 'a.mp3', 'A')", 0)
        driver.execute(
            null,
            "INSERT INTO analysis(track_id, bpm, musical_key, analysis_version) VALUES (1, 156.0, '8A', 3)",
            0,
        )

        AppDatabase.Schema.migrate(driver, oldVersion = 6, newVersion = 7)

        assertEquals(true, hasColumn(driver, "analysis", "beat_grid_doc"))
        assertEquals(true, hasColumn(driver, "analysis", "outro_anatomy_doc"))
        assertEquals(true, hasColumn(driver, "analysis", "phrase_map_doc"))
        assertEquals(true, hasColumn(driver, "analysis", "structure_fingerprint"))
        assertEquals(156.0, scalarDouble(driver, "SELECT bpm FROM analysis WHERE track_id = 1"), "existing bpm row must survive")
        assertEquals(
            null,
            scalarNullableString(driver, "SELECT structure_fingerprint FROM analysis WHERE track_id = 1"),
            "structure_fingerprint defaults to NULL for a pre-existing row",
        )
    }

    /**
     * Story 8.2 (AD-29, `migrations/7.sqm`): proves the v7→v8 migration adds the two additive,
     * presence-gated owner-authored document columns to `analysis` (`owner_grid_calibration_doc`,
     * `owner_cue_doc` BLOB) as nullable, with existing rows surviving (defaulting to NULL) — the
     * exact "existing pre-Epic-8 DB" scenario whose uncalibrated rows schedule byte-identically
     * to pre-editor behavior (OGC FR-13).
     */
    @Test
    fun `v7 schema migrates to v8 adding the owner document columns and preserving existing analysis rows`() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties())
        // Build a v7 database by hand — the post-Story-6.1 schema, structure columns present but
        // no owner columns yet (the shape every real device already has before this migration).
        driver.execute(
            null,
            "CREATE TABLE tracks (id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT, uri TEXT NOT NULL UNIQUE, file_name TEXT NOT NULL, title TEXT NOT NULL, missing INTEGER NOT NULL DEFAULT 0)",
            0,
        )
        driver.execute(
            null,
            """CREATE TABLE analysis (
                track_id INTEGER NOT NULL PRIMARY KEY REFERENCES tracks(id),
                bpm REAL, musical_key TEXT, beat_grid_start_frame INTEGER,
                beat_grid_interval_frames INTEGER, waveform_overview BLOB, analysis_version INTEGER NOT NULL,
                raw_bpm REAL, decoded_total_frames INTEGER, beat_grid_doc BLOB, outro_anatomy_doc BLOB,
                phrase_map_doc BLOB, structure_fingerprint TEXT
            )""",
            0,
        )
        driver.execute(null, "INSERT INTO tracks(uri, file_name, title) VALUES ('/music/a.mp3', 'a.mp3', 'A')", 0)
        driver.execute(
            null,
            "INSERT INTO analysis(track_id, bpm, musical_key, analysis_version) VALUES (1, 156.0, '8A', 3)",
            0,
        )

        AppDatabase.Schema.migrate(driver, oldVersion = 7, newVersion = 8)

        assertEquals(true, hasColumn(driver, "analysis", "owner_grid_calibration_doc"))
        assertEquals(true, hasColumn(driver, "analysis", "owner_cue_doc"))
        assertEquals(156.0, scalarDouble(driver, "SELECT bpm FROM analysis WHERE track_id = 1"), "existing bpm row must survive")
        assertEquals(
            null,
            scalarNullableBlob(driver, "SELECT owner_grid_calibration_doc FROM analysis WHERE track_id = 1"),
            "owner_grid_calibration_doc defaults to NULL for a pre-existing (uncalibrated) row",
        )
        assertEquals(
            null,
            scalarNullableBlob(driver, "SELECT owner_cue_doc FROM analysis WHERE track_id = 1"),
            "owner_cue_doc defaults to NULL for a pre-existing (uncalibrated) row",
        )
    }

    /**
     * Story 8.4 (OGC FR-6, `migrations/8.sqm`): proves the v8→v9 migration adds the additive,
     * presence-gated engine-derived Suggest candidate column to `analysis` (`suggest_candidates_doc`
     * BLOB) as nullable, with existing rows surviving (defaulting to NULL) — the "legacy row" case
     * whose editor strip disables with microcopy and triggers no analysis (the NO-DOC I/O row).
     */
    @Test
    fun `v8 schema migrates to v9 adding the suggest candidates column and preserving existing analysis rows`() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties())
        // Build a v8 database by hand — the post-Story-8.2 schema: owner document columns present,
        // no Suggest candidate column yet (the shape a real device has before this migration).
        driver.execute(
            null,
            "CREATE TABLE tracks (id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT, uri TEXT NOT NULL UNIQUE, file_name TEXT NOT NULL, title TEXT NOT NULL, missing INTEGER NOT NULL DEFAULT 0)",
            0,
        )
        driver.execute(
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
        driver.execute(null, "INSERT INTO tracks(uri, file_name, title) VALUES ('/music/a.mp3', 'a.mp3', 'A')", 0)
        driver.execute(
            null,
            "INSERT INTO analysis(track_id, bpm, musical_key, analysis_version) VALUES (1, 156.0, '8A', 3)",
            0,
        )

        AppDatabase.Schema.migrate(driver, oldVersion = 8, newVersion = 9)

        assertEquals(true, hasColumn(driver, "analysis", "suggest_candidates_doc"))
        assertEquals(156.0, scalarDouble(driver, "SELECT bpm FROM analysis WHERE track_id = 1"), "existing bpm row must survive")
        assertEquals(
            null,
            scalarNullableBlob(driver, "SELECT suggest_candidates_doc FROM analysis WHERE track_id = 1"),
            "suggest_candidates_doc defaults to NULL for a pre-existing (never captured) row",
        )
    }

    /**
     * Story 2-16: proves the full migration chain from v1 → current version in a single call.
     * This is the exact codepath `DesktopDatabaseDriverFactory.migrateToCurrentSchema` takes
     * for legacy databases — it detects v1, then calls `Schema.migrate(driver, 1, currentVersion)`.
     */
    @Test
    fun `v1 schema migrates all the way to current version preserving existing rows`() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties())
        // Build a v1 database — the original schema, no `missing` column.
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

        AppDatabase.Schema.migrate(driver, oldVersion = 1, newVersion = AppDatabase.Schema.version)

        // All tables from all migrations exist.
        assertEquals(true, hasMissingColumn(driver))
        assertEquals(true, tableExists(driver, "analysis"))
        assertEquals(true, tableExists(driver, "phrase_points"))
        assertEquals(true, tableExists(driver, "no_repeat_pool"))
        assertEquals(true, tableExists(driver, "pool_state"))
        assertEquals(true, tableExists(driver, "mix_plans"))
        // Story 2.23 code review: raw_bpm is also present at the current version.
        assertEquals(true, hasColumn(driver, "analysis", "raw_bpm"))
        // Diagnosis fix 2026-09-15: decoded_total_frames is present at the current version too.
        assertEquals(true, hasColumn(driver, "analysis", "decoded_total_frames"))
        // Story 6-1 (AD-26): the additive structure columns are present at the current version too.
        assertEquals(true, hasColumn(driver, "analysis", "beat_grid_doc"))
        assertEquals(true, hasColumn(driver, "analysis", "outro_anatomy_doc"))
        assertEquals(true, hasColumn(driver, "analysis", "phrase_map_doc"))
        assertEquals(true, hasColumn(driver, "analysis", "structure_fingerprint"))
        // Story 8.2 (AD-29): the owner-authored document columns are present at the current version too.
        assertEquals(true, hasColumn(driver, "analysis", "owner_grid_calibration_doc"))
        assertEquals(true, hasColumn(driver, "analysis", "owner_cue_doc"))
        // Original row survived with correct default.
        assertEquals(1L, scalarLong(driver, "SELECT COUNT(*) FROM tracks"))
        assertEquals(0L, scalarLong(driver, "SELECT missing FROM tracks WHERE uri = '/music/a.mp3'"))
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

    private fun scalarDouble(driver: JdbcSqliteDriver, sql: String): Double = driver.executeQuery(
        identifier = null,
        sql = sql,
        mapper = { cursor ->
            cursor.next()
            QueryResult.Value(cursor.getDouble(0) ?: 0.0)
        },
        parameters = 0,
        binders = null,
    ).value

    private fun scalarNullableDouble(driver: JdbcSqliteDriver, sql: String): Double? = driver.executeQuery(
        identifier = null,
        sql = sql,
        mapper = { cursor ->
            cursor.next()
            QueryResult.Value(cursor.getDouble(0))
        },
        parameters = 0,
        binders = null,
    ).value

    private fun scalarNullableLong(driver: JdbcSqliteDriver, sql: String): Long? = driver.executeQuery(
        identifier = null,
        sql = sql,
        mapper = { cursor ->
            cursor.next()
            QueryResult.Value<Long?>(cursor.getLong(0))
        },
        parameters = 0,
        binders = null,
    ).value

    private fun scalarNullableString(driver: JdbcSqliteDriver, sql: String): String? = driver.executeQuery(
        identifier = null,
        sql = sql,
        mapper = { cursor ->
            cursor.next()
            QueryResult.Value<String?>(cursor.getString(0))
        },
        parameters = 0,
        binders = null,
    ).value

    private fun scalarNullableBlob(driver: JdbcSqliteDriver, sql: String): ByteArray? = driver.executeQuery(
        identifier = null,
        sql = sql,
        mapper = { cursor ->
            cursor.next()
            QueryResult.Value<ByteArray?>(cursor.getBytes(0))
        },
        parameters = 0,
        binders = null,
    ).value
}
