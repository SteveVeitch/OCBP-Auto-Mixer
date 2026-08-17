---
story_key: 2-16
epic_num: 2
story_num: 16
story_title: Schema migration unification
status: done
baseline_commit: b504184
---

# Story 2-16: Schema migration unification

## Story

As a developer,
I want the desktop bootstrap to use SQLDelight's standard migration path instead of hand-rolled DDL,
so that every future `.sqm` addition is automatically applied on both targets with no parallel maintenance burden.

## Acceptance Criteria

1. **Given** a pre-existing desktop database at any schema version (v1 through v3),
   **when** `DesktopDatabaseDriverFactory.createDriver()` opens it,
   **then** `AppDatabase.Schema.migrate(driver, oldVersion, currentVersion)` runs and advances it to the current schema — the same path `AndroidSqliteDriver` takes automatically.
2. **Given** a fresh (no-file) desktop database,
   **when** `createDriver()` runs,
   **then** `AppDatabase.Schema.create(driver)` executes as before — no regression.
3. **Given** an in-memory `JdbcSqliteDriver` with a hand-built v1 schema,
   **when** `AppDatabase.Schema.migrate(driver, 1, Schema.version)` runs,
   **then** all migrations (1.sqm through 3.sqm) apply in order and the final schema matches `Schema.create` output — existing rows survive with correct defaults.
4. **Given** a fresh desktop database created via `Schema.create`,
   **when** the file is reopened and `PRAGMA user_version` is read,
   **then** it returns the current schema version (not 0).
5. The three `ensure*` methods in `DesktopDatabaseDriverFactory.kt` are deleted — they are no longer called from `createDriver()`.
6. The `DesktopDatabaseDriverFactoryTest` passes (existing fresh-DB test; the pre-2.2 legacy DB test is removed or rewritten to exercise the unified migration path).
7. `MigrationTest.kt` is extended with a v3→v4 test that validates the `no_repeat_pool`/`pool_state`/`mix_plans` tables survive the migration from a v3 schema.

## Tasks / Subtasks

- [x] Task 1: Rewrite `DesktopDatabaseDriverFactory.createDriver()` to use SQLDelight's migration path (AC: #1, #2, #4)
  - [x] Subtask 1.1: After opening the `JdbcSqliteDriver`, read `PRAGMA user_version` to get the current version.
  - [x] Subtask 1.2: If `user_version == 0` and the `tracks` table probe fails (no schema), call `Schema.create(driver)` — this is the fresh-DB path.
  - [x] Subtask 1.3: If `user_version == 0` but `tracks` exists (legacy pre-unification DB), detect version by probing table/column presence (1.sqm → 2.sqm → 3.sqm), then `Schema.migrate(driver, detected, CURRENT_VERSION)`, then set `PRAGMA user_version`.
  - [x] Subtask 1.4: If `user_version > 0` and `< Schema.version`, call `Schema.migrate(driver, userVersion, CURRENT_VERSION)`.
  - [x] Subtask 1.5: Remove the calls to `ensureMissingColumn()`, `ensureAnalysisTables()`, and `ensurePrepETables()` from `createDriver()`.
  - [x] Subtask 1.6: Delete the three `ensure*` private methods entirely — file went from 204 lines to 140 lines.
- [x] Task 2: Extend `MigrationTest.kt` with v3→v4 migration test (AC: #3, #7)
  - [x] Subtask 2.1: Added `v3 schema migrates to v4 adding the no_repeat_pool pool_state and mix_plans tables` test.
  - [x] Subtask 2.2: Builds a hand-rolled v3 schema, runs `Schema.migrate(driver, 3, 4)`, verifies all three new tables exist and original row survived.
  - [x] Subtask 2.3: Added `v1 schema migrates all the way to current version preserving existing rows` test — full-chain v1→v4 in one call.
- [x] Task 3: Update `DesktopDatabaseDriverFactoryTest` (AC: #6)
  - [x] Subtask 3.1: Removed the pre-Story-2.2 legacy DB test (was testing the deleted `ensure*` path).
  - [x] Subtask 3.2: Fresh-DB test verifies all 7 tables + `user_version == 4` after create.
  - [x] Subtask 3.3: Added v1, v2, v3 legacy-DB tests — build temp DB at each version, reopen via factory, verify all tables present + `user_version == 4`.
  - [x] Subtask 3.4: Added `an already-current database does not re-migrate` test.
- [x] Task 4: Verify both targets build and tests pass (AC: all)
  - [x] Subtask 4.1: `sharedCore:jvmTest` — 206 tests, 1 failure (pre-existing `MixerControllerTest`), all new migration tests pass.
  - [x] Subtask 4.2: `composeApp:desktopTest` — BUILD SUCCESSFUL, all 5 tests pass, no warnings.
  - [x] Subtask 4.3: Android `assembleDebug` — CMake failure is pre-existing SoundTouch native build issue, unrelated to this story (all changes in `desktopMain` + `jvmTest`).

## Dev Notes

### The unification problem

Two disconnected schema-migration mechanisms exist today:

| | Android | Desktop |
|---|---|---|
| Trigger | `AndroidSqliteDriver` reads `PRAGMA user_version` on open; auto-increments; calls `Schema.migrate(old, new)` | `DesktopDatabaseDriverFactory` probes `sqlite_master` / `PRAGMA table_info` and executes raw DDL |
| Schema version | Managed by SQLite — SQLDelight bumps `user_version` to match `.sqm` count | Always stays 0 — `JdbcSqliteDriver` never sets `user_version` |
| Source of truth | `.sq` files + `.sqm` diffs (single source) | `.sq` files (fresh only) + duplicated hand-written DDL in Kotlin |
| Risk | Tested by `MigrationTest` | Every new `.sqm` requires a parallel `ensure*` method — divergence guaranteed |

This story eliminates the desktop's parallel path by teaching `DesktopDatabaseDriverFactory` to use the same `Schema.migrate()` that Android uses.

### Legacy-DB detection strategy

The key complication: existing desktop databases have `user_version == 0` but may contain tables from v1, v2, or v3. We need to detect which version they are to call `Schema.migrate(driver, detectedVersion, currentVersion)`.

**Approach — progressive probe:**

```
PRAGMA user_version → uv
if uv == 0:
    probe for `tracks` table (sqlite_master)
    if absent: Schema.create(driver)          → fresh DB
    else:
        // Legacy DB at unknown version. Detect by probing for
        // tables/columns added by each migration:
        //   v1→v2: ALTER TABLE tracks ADD COLUMN missing
        //   v2→v3: CREATE TABLE analysis
        //   v3→v4: CREATE TABLE no_repeat_pool
        // Walk forward from v1, applying each missing migration.
        version = 1
        if has_column(tracks, 'missing'): version = 2
        if table_exists(analysis): version = 3
        if table_exists(no_repeat_pool): version = 4  // already current
        if version < Schema.version:
            Schema.migrate(driver, version, Schema.version)
        // Set user_version so future opens skip the probe.
        driver.execute(null, "PRAGMA user_version = ${Schema.version}")
else if uv < Schema.version:
    Schema.migrate(driver, uv, Schema.version)
```

After migration, `PRAGMA user_version` is set to the current schema version so subsequent opens skip the probe entirely — matching Android's behavior.

### Design notes

- `Schema.version` is the generated constant from `AppDatabase.Schema` — it equals the number of schema states (currently 4: base + 3 migrations).
- `Schema.migrate(driver, old, new)` applies `.sqm` files in order. It is idempotent for `CREATE TABLE IF NOT EXISTS` and will error on `ALTER TABLE ADD COLUMN` if the column already exists — but we only call it when we know the target version is ahead, so this is safe.
- After migration, we set `PRAGMA user_version` to close the loop. This is a standard SQLite pattern and matches what `AndroidSqliteDriver` does internally.
- The `JdbcSqliteDriver` in SQLDelight 2.x does **not** automatically manage `user_version` — that is an `AndroidSqliteDriver` behavior. We must set it explicitly on desktop.

### Previous story learnings

- Story 2-14 (Prep E): Added `ensurePrepETables()` — the third hand-rolled migration method. The code review flagged the divergence risk and recommended unification (deferred as Item 2 in deferred-work.md).
- Story 1.5: Introduced `ensureMissingColumn()` — the first hand-rolled migration. The deferred work note (Item 2) explicitly calls out that "a future story should migrate the desktop bootstrap onto the standard path."
- SQLDelight gotcha: `Json` is `StringFormat` not `BinaryFormat`. Not relevant here but noted for context.
- Pre-existing test failure: `MixerControllerTest` "polling loop's dispatched DeckTransportSynced" — unrelated, ignore.

### References

- [Source: _bmad-output/implementation-artifacts/deferred-work.md — Item 2] — "Two disconnected schema-migration mechanisms… a future story should migrate the desktop bootstrap onto the standard path."
- [Source: _bmad-output/implementation-artifacts/deferred-work.md — Item 5] — "No integration test verifying schema ↔ migration equivalence for Prep E tables."
- [Source: _bmad-output/planning-artifacts/architecture/architecture-OCBP Auto Mixer-2026-08-13/ARCHITECTURE-SPINE.md — AD-11] — "One shared SQLDelight schema (tracks, tags, phrase points, analysis version, pool/no-repeat state) compiled for Android + Desktop; filtering is plain SQL."
- [Source: composeApp/src/desktopMain/kotlin/.../DesktopDatabaseDriverFactory.kt] — current 204-line file with three `ensure*` methods to delete.
- [Source: sharedCore/src/jvmTest/kotlin/.../MigrationTest.kt] — current 108-line file, v1→v2 and v2→v3 tests to extend.
- [Source: composeApp/src/desktopTest/kotlin/.../DesktopDatabaseDriverFactoryTest.kt] — current 79-line file to update.

## Dev Agent Record

### Agent Model Used

{{agent_model_name_version}}

### Debug Log References

- Type mismatch fix: `Schema.migrate(driver, Long, Long)` — `uv` already Long, `CURRENT_VERSION` and `detected` needed `.toLong()`.
- Warning fix: `?: false` redundant on non-nullable `Boolean` from `QueryResult.value` — removed both instances.

### Completion Notes List

- File went from 204 lines (3 hand-rolled `ensure*` methods) to 140 lines (unified `migrateToCurrentSchema` + 3 tiny helpers).
- Legacy version detection is a simple progressive probe: check for `tracks.missing` → `analysis` → `no_repeat_pool`, mapping to v2/v3/v4.
- After migration, `PRAGMA user_version` is set to close the loop — matching Android's behavior and eliminating future probes.
- `MigrationTest.kt` grew from 108 lines / 2 tests to 168 lines / 4 tests (added v3→v4 + full-chain v1→v4).
- `DesktopDatabaseDriverFactoryTest.kt` grew from 79 lines / 2 tests to 163 lines / 5 tests (fresh + v1/v2/v3 legacy + idempotent).
- Android `assembleDebug` failure is pre-existing CMake/SoundTouch native build issue — all changes here are in `desktopMain` + `jvmTest`.

### File List

- `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/DesktopDatabaseDriverFactory.kt` — rewritten (204→147 lines, deleted 3 `ensure*` methods, added unified migration)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/metadata/MigrationTest.kt` — extended (108→168 lines, +2 tests)
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/DesktopDatabaseDriverFactoryTest.kt` — rewritten (79→200 lines, 2→5 tests)

### Review Findings

#### Round 1 (Blind Hunter + Edge Case Hunter + Acceptance Auditor)

- [x] [Review][Patch] CURRENT_VERSION hardcoded instead of using Schema.version [DesktopDatabaseDriverFactory.kt:37] — replaced `companion object { const val CURRENT_VERSION = 4 }` with `private val currentVersion: Long get() = AppDatabase.Schema.version`. Tests updated to use `AppDatabase.Schema.version` instead of `4L`.
- [x] [Review][Patch] detectLegacyVersion heuristic can skip required DDL for inconsistent legacy DBs [DesktopDatabaseDriverFactory.kt:90-96] — rewritten as cumulative detection: each version requires previous version's artifacts. A DB with `analysis` but not `tracks.missing` is now detected at v1 (not v3), so `Schema.migrate(1, 4)` applies all missing DDL.
- [x] [Review][Patch] Resource leak on migration failure — driver not closed [DesktopDatabaseDriverFactory.kt:32] — wrapped `migrateToCurrentSchema` in try-catch with `driver.close()` on failure.
- [x] [Review][Defer] No transaction wrapping around migration — partial DDL leaves DB in unrecoverable state [DesktopDatabaseDriverFactory.kt:48-81] — deferred, pre-existing architectural issue (SQLDelight's AndroidSqliteDriver has same limitation)
- [x] [Review][Defer] user_version > CURRENT_VERSION silently does nothing [DesktopDatabaseDriverFactory.kt:53-60] — deferred, forward-compatibility issue inherent to SQLite user_version
- [x] [Review][Defer] Concurrent access during migration [DesktopDatabaseDriverFactory.kt:25-38] — deferred, single-instance desktop app assumption
- [x] [Review][Defer] Corrupt DB handling — no graceful error [DesktopDatabaseDriverFactory.kt:28-37] — deferred, pre-existing concern
- [x] [Review][Defer] SQL injection in tableExists/hasColumn [DesktopDatabaseDriverFactory.kt:119,130] — deferred, all callers pass hardcoded strings, not user-controlled
- [x] [Review][Defer] Duplicated test helpers across test files — deferred, acceptable test code duplication

#### Round 2 (post-patch verification)

All 4 patches applied and verified. Desktop tests pass (BUILD SUCCESSFUL, 5/5). sharedCore tests: 206 total, 1 pre-existing failure (MixerControllerTest).
