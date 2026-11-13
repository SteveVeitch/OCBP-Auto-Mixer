package com.ocbpautomixer.app

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ocbpautomixer.core.metadata.DEFAULT_DATABASE_NAME
import com.ocbpautomixer.core.metadata.db.AppDatabase
import com.ocbpautomixer.core.metadata.db.DatabaseDriverFactory
import java.io.File
import java.util.Properties

/**
 * Desktop [DatabaseDriverFactory] (AD-11): SQLDelight on a local SQLite file.
 *
 * Uses the same `Schema.migrate()` path that `AndroidSqliteDriver` takes automatically —
 * no hand-rolled DDL. On open, reads `PRAGMA user_version` to determine the current schema
 * version and applies any outstanding `.sqm` migrations. Legacy databases (pre-unification,
 * `user_version == 0` with existing tables) are detected by probing table/column presence,
 * migrated to the current version, and then `user_version` is set so future opens skip the
 * probe.
 */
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
        try {
            migrateToCurrentSchema(driver)
        } catch (e: Exception) {
            driver.close()
            throw e
        }
        return driver
    }

    private val currentVersion: Long get() = AppDatabase.Schema.version

    /**
     * Reads `PRAGMA user_version` and advances the schema to [currentVersion] using
     * SQLDelight's standard migration path. Handles three cases:
     *
     * 1. Fresh DB (no `tracks` table) → `Schema.create`.
     * 2. Legacy DB (`user_version == 0`, tables exist) → probe to detect version, migrate, set pragma.
     * 3. Normal DB (`user_version > 0`, behind current) → `Schema.migrate` directly.
     */
    internal fun migrateToCurrentSchema(driver: SqlDriver) {
        val uv = getUserVersion(driver)
        when {
            uv == 0L -> handleZeroVersion(driver)
            uv < currentVersion -> {
                AppDatabase.Schema.migrate(driver, uv, currentVersion)
                setUserVersion(driver, currentVersion)
            }
            // uv >= currentVersion → already up-to-date, nothing to do.
        }
    }

    /**
     * `user_version == 0`: either a fresh DB (no tables) or a legacy pre-unification DB
     * (tables exist but version was never set). Probe for the `tracks` table to distinguish,
     * then detect the actual schema version for legacy DBs.
     */
    private fun handleZeroVersion(driver: SqlDriver) {
        if (!tableExists(driver, "tracks")) {
            // Fresh database — create from scratch.
            AppDatabase.Schema.create(driver)
            setUserVersion(driver, currentVersion)
            return
        }
        // Legacy DB at unknown version. Detect by probing for tables/columns added by each
        // migration, then apply only the outstanding ones via Schema.migrate.
        val detected = detectLegacyVersion(driver)
        if (detected < currentVersion) {
            AppDatabase.Schema.migrate(driver, detected.toLong(), currentVersion)
        }
        setUserVersion(driver, currentVersion)
    }

    /**
     * Detects the schema version of a legacy desktop database (`user_version == 0`, tables exist)
     * by probing for artifacts introduced by each migration. Detection is cumulative — each
     * version requires the previous version's artifacts to be present. An inconsistent DB
     * (e.g. has `analysis` but not `tracks.missing`) is detected at the lower version, and
     * `Schema.migrate` will re-apply the missing DDL (or fail loudly if a prerequisite DDL
     * conflicts with existing state — which is the correct behavior for an inconsistent DB).
     *
     * - v1: base schema (tracks + tags only — no `missing` column)
     * - v2: `tracks.missing` column added (1.sqm)
     * - v3: `analysis` + `phrase_points` tables added (2.sqm)
     * - v4: `no_repeat_pool` + `pool_state` + `mix_plans` tables added (3.sqm)
     * - v5: `analysis.raw_bpm` column added (4.sqm, Story 2.23 code review)
     * - v6: `analysis.decoded_total_frames` column added (5.sqm, diagnosis fix 2026-09-15)
     * - v7: `analysis.beat_grid_doc`/`outro_anatomy_doc`/`phrase_map_doc`/`structure_fingerprint`
     *       columns added (6.sqm, Story 6-1)
     * - v8: `analysis.owner_grid_calibration_doc`/`owner_cue_doc` columns added (7.sqm, Story 8.2)
     * - v9: `analysis.suggest_candidates_doc` column added (8.sqm, Story 8.4)
     *
     * The `decoded_total_frames` probe is REQUIRED, not merely for accurate versioning: without it a
     * legacy DB that already carries the v6 column would be detected at v5 and `Schema.migrate(5, 7)`
     * would re-apply `5.sqm`'s `ALTER TABLE ... ADD COLUMN decoded_total_frames`, failing with
     * "duplicate column name" (the exact class of gap the Story 2.2 review flagged as CRITICAL).
     */
    private fun detectLegacyVersion(driver: SqlDriver): Int {
        if (!hasColumn(driver, "tracks", "missing")) return 1
        if (!tableExists(driver, "analysis")) return 2
        if (!tableExists(driver, "no_repeat_pool")) return 3
        if (!hasColumn(driver, "analysis", "raw_bpm")) return 4
        if (!hasColumn(driver, "analysis", "decoded_total_frames")) return 5
        // Story 6-1 code review: probe ALL FOUR columns 6.sqm adds, not just `beat_grid_doc`. A
        // partially-applied 6.sqm (four separate ALTERs with `user_version` set only after
        // `Schema.migrate` returns) must not be detected as current: a DB missing any of the other
        // three would then never be repaired and would fail later with "no such column".
        if (!hasColumn(driver, "analysis", "beat_grid_doc") ||
            !hasColumn(driver, "analysis", "outro_anatomy_doc") ||
            !hasColumn(driver, "analysis", "phrase_map_doc") ||
            !hasColumn(driver, "analysis", "structure_fingerprint")
        ) {
            return 6
        }
        // Story 8.4: same partial-application discipline for the 8.2 owner columns (7.sqm) and the
        // 8.4 suggest column (8.sqm) — a crash between `Schema.migrate` and the `user_version`
        // write must never leave a DB detected as current while a column is still missing.
        if (!hasColumn(driver, "analysis", "owner_grid_calibration_doc") ||
            !hasColumn(driver, "analysis", "owner_cue_doc")
        ) {
            return 7
        }
        if (!hasColumn(driver, "analysis", "suggest_candidates_doc")) return 8
        return 9
    }

    private fun getUserVersion(driver: SqlDriver): Long = driver.executeQuery(
        identifier = null,
        sql = "PRAGMA user_version",
        mapper = { cursor ->
            if (cursor.next().value) QueryResult.Value(cursor.getLong(0)) else QueryResult.Value(0L)
        },
        parameters = 0,
        binders = null,
    ).value ?: 0L

    private fun setUserVersion(driver: SqlDriver, version: Long) {
        driver.execute(
            identifier = null,
            sql = "PRAGMA user_version = $version",
            parameters = 0,
            binders = null,
        )
    }

    private fun tableExists(driver: SqlDriver, name: String): Boolean = driver.executeQuery(
        identifier = null,
        sql = "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = '$name'",
        mapper = { cursor ->
            if (cursor.next().value) QueryResult.Value((cursor.getLong(0) ?: 0L) > 0L)
            else QueryResult.Value(false)
        },
        parameters = 0,
        binders = null,
    ).value

    private fun hasColumn(driver: SqlDriver, table: String, column: String): Boolean = driver.executeQuery(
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
}
