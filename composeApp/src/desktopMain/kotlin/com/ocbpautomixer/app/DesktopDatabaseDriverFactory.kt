package com.ocbpautomixer.app

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ocbpautomixer.core.metadata.DEFAULT_DATABASE_NAME
import com.ocbpautomixer.core.metadata.db.AppDatabase
import com.ocbpautomixer.core.metadata.db.DatabaseDriverFactory
import java.io.File
import java.util.Properties

/** Desktop [DatabaseDriverFactory] (AD-11): SQLDelight on a local SQLite file. */
class DesktopDatabaseDriverFactory(
    private val baseDir: File = File(System.getProperty("user.home"), ".ocbp_auto_mixer"),
) : DatabaseDriverFactory {
    override fun createDriver(): SqlDriver {
        baseDir.mkdirs()
        val dbFile = File(baseDir, DEFAULT_DATABASE_NAME)
        val driver = JdbcSqliteDriver(
            url = "jdbc:sqlite:${dbFile.absolutePath}",
            properties = Properties(),
        )
        // Schema gate must not rely on file existence: a pre-existing empty/corrupt/partial file
        // connects fine but has no tables. Detect actual schema presence instead.
        val trackTableCount: Long? = driver.executeQuery(
            identifier = null,
            sql = "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'tracks'",
            mapper = { cursor ->
                if (cursor.next().value) QueryResult.Value(cursor.getLong(0)) else QueryResult.Value(null)
            },
            parameters = 0,
            binders = null,
        ).value
        // COUNT(*) is never NULL; a null result means the probe failed → treat as no schema.
        if (trackTableCount == null || trackTableCount == 0L) {
            AppDatabase.Schema.create(driver)
        } else {
            ensureMissingColumn(driver)
            ensureAnalysisTables(driver)
        }
        return driver
    }

    /**
     * Story 1.5 (AD-11): the desktop bootstrap creates tables directly and never records
     * `PRAGMA user_version` (it stays 0), so SQLDelight's migrate path cannot fire here. This is
     * the one hand-rolled migration in the codebase: probe the `tracks` columns and ALTER when the
     * `missing` tombstone column is absent. Fresh DBs get it from `Schema.create`.
     */
    private fun ensureMissingColumn(driver: SqlDriver) {
        val hasMissing: Boolean? = driver.executeQuery(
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
        if (hasMissing == false) {
            driver.execute(
                identifier = null,
                sql = "ALTER TABLE tracks ADD COLUMN missing INTEGER NOT NULL DEFAULT 0",
                parameters = 0,
                binders = null,
            )
        }
    }

    /**
     * Story 2.2 (AD-9/AD-11, code review 2026-08-15): the same hand-rolled-migration problem as
     * [ensureMissingColumn] applies to brand-new tables, not just new columns - a pre-existing
     * desktop database (any install through Story 2.1) has `tracks`/`tags` but not the new
     * `analysis`/`phrase_points` sidecar tables, and desktop never records `PRAGMA user_version`
     * for SQLDelight's `Schema.migrate()` to fire against. Probe for the `analysis` table's
     * presence and create both new tables (identical DDL to `Analysis.sq`/`PhrasePoints.sq` /
     * `migrations/2.sqm`) when absent. `CREATE TABLE IF NOT EXISTS` makes this idempotent even if
     * called on every startup.
     */
    private fun ensureAnalysisTables(driver: SqlDriver) {
        val analysisTableCount: Long? = driver.executeQuery(
            identifier = null,
            sql = "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'analysis'",
            mapper = { cursor ->
                if (cursor.next().value) QueryResult.Value(cursor.getLong(0)) else QueryResult.Value(null)
            },
            parameters = 0,
            binders = null,
        ).value
        if (analysisTableCount == null || analysisTableCount == 0L) {
            driver.execute(
                identifier = null,
                sql = """
                    CREATE TABLE IF NOT EXISTS analysis (
                      track_id INTEGER NOT NULL PRIMARY KEY REFERENCES tracks(id),
                      bpm REAL,
                      musical_key TEXT,
                      beat_grid_start_frame INTEGER,
                      beat_grid_interval_frames INTEGER,
                      waveform_overview BLOB,
                      analysis_version INTEGER NOT NULL
                    )
                """.trimIndent(),
                parameters = 0,
                binders = null,
            )
            driver.execute(
                identifier = null,
                sql = """
                    CREATE TABLE IF NOT EXISTS phrase_points (
                      track_id INTEGER NOT NULL REFERENCES tracks(id),
                      frame_position INTEGER NOT NULL,
                      point_type TEXT NOT NULL
                    )
                """.trimIndent(),
                parameters = 0,
                binders = null,
            )
        }
    }
}
