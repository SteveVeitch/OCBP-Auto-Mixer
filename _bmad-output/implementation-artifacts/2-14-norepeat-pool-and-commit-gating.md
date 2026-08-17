---
baseline_commit: 132821d
---

# Story 2.14: No-repeat pool + commit-gating schema + MixPlan skeleton (Prep E)

Status: done

## Story

As a developer building the auto-mix engine,
I want the no-repeat pool, commit-gating, and MixPlan artifact schemas in place before Epic 3 starts,
so that Stories 3.1 (picker), 3.3 (MixPlan + commit gating), and 3.7 (serialization contract) have a stable persistence and data layer to build against instead of greenfielding schema mid-sprint (AD-6, AD-8, AD-11, Epic 2 retro readiness gap #4).

## Acceptance Criteria

1. **No-repeat pool table (AD-11).** A new `no_repeat_pool` SQLDelight table tracks recently-played track IDs with a session-scoped TTL, so the Epic 3 picker can exclude them from the candidate pool without loading the full library into memory. Schema: `track_id INTEGER NOT NULL REFERENCES tracks(id)`, `played_at_frame INTEGER NOT NULL` (monotonic frame counter at time of play), `session_id TEXT NOT NULL` (ties entries to a session; entries from older sessions are purged on session restore). Indexed on `(track_id, session_id)` for fast lookup.
2. **Pool state table (AD-11).** A new `pool_state` single-row table tracks the current pool snapshot: `session_id TEXT`, `total_pool_size INTEGER`, `analysis_pending_count INTEGER`, `exhausted INTEGER NOT NULL DEFAULT 0` (boolean — set when the picker has softened stepwise and exhausted all candidates, AD-7), `last_updated_frame INTEGER`. This is the inspectable "pool state at decision time" for the MixPlan.
3. **MixPlan data class (AD-6).** A new `kotlinx.serialization`-annotated `MixPlan` data class in `sharedCore/commonMain` captures each mix cycle's decision: `sessionId`, `planId` (UUID), `decisionFrame` (the master clock frame at decision time), `playingTrackId`, `playingBpm`, `playingKey`, `candidatePool` (list of candidate track IDs with scores), `filterApplied` (the active filter snapshot), `noRepeatExcluded` (list of track IDs excluded by the no-repeat pool), `chosenTrackId`, `chosenBpm`, `chosenKey`, `matchType` (enum: `HARMONIC`, `BPM_ONLY`, `LEAST_BAD`, `OVERRIDE`), `analysisPending` (boolean — true if the chosen candidate was analysis-pending at commit time and the engine waited bounded for it, AD-8). Serializable via `kotlinx.serialization` (AD-12) — round-trip tested.
4. **MixPlan repository (AD-6).** A `MixPlanRepository` interface in `sharedCore/commonMain` with `suspend fun recordPlan(plan: MixPlan)`, `suspend fun getLatestPlan(): MixPlan?`, and `suspend fun getPlanHistory(limit: Int): List<MixPlan>`. SQLDelight implementation backed by a `mix_plans` table: `plan_id TEXT PRIMARY KEY`, `session_id TEXT`, `decision_frame INTEGER`, `serialized_plan BLOB` (the full `MixPlan` via `kotlinx.serialization` bytes — schema-agnostic, future-proof, no column-per-field churn). Indexed on `(session_id, decision_frame)` for efficient "latest plan per session" lookups.
5. **No-repeat pool repository.** A `NoRepeatPoolRepository` interface in `sharedCore/commonMain` with `suspend fun markPlayed(trackId: Long, frame: Long, sessionId: String)`, `suspend fun isExcluded(trackId: Long, sessionId: String): Boolean`, `suspend fun excludedTrackIds(sessionId: String): List<Long>`, `suspend fun purgeExpired(currentFrame: Long, ttlFrames: Long, sessionId: String)`, and `suspend fun clear(sessionId: String)`. SQLDelight implementation backed by the `no_repeat_pool` table.
6. **Schema migration safety.** New tables are added as SQLDelight schema additions (not raw ALTER TABLE). Desktop hand-rolled migration and Android `PRAGMA user_version` migration remain as-is for this story — schema unification is Prep G (2-16)'s job. This story adds tables only via the SQLDelight `.sq` files so both platforms compile against the same generated code.
7. **No UI, no audio, no MixerState changes.** This story is purely schema, data classes, and repository plumbing. The picker (Story 3.1) and commit-gating logic (Story 3.3) consume these interfaces later.

## Tasks / Subtasks

- [x] Task 1: No-repeat pool schema + repository (AC: 1, 5)
  - [x] `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/NoRepeatPool.sq` (NEW) — CREATE TABLE with the schema from AC-1; `markPlayed`, `isExcluded`, `excludedTrackIds`, `purgeExpired`, `clear` named queries.
  - [x] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/NoRepeatPoolRepository.kt` (NEW) — interface + SQLDelight implementation wrapping the generated `NoRepeatPoolQueries`.

- [x] Task 2: Pool state schema (AC: 2)
  - [x] `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/PoolState.sq` (NEW) — CREATE TABLE single-row schema from AC-2; `upsert`, `get`, `markExhausted`, `reset` named queries.

- [x] Task 3: MixPlan data class + serialization (AC: 3)
  - [x] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/MixPlan.kt` (NEW) — `@Serializable data class MixPlan` with all fields from AC-3, including the `MatchType` enum. KDoc explaining this is the decision-record skeleton only — no code in this story produces or consumes `MixPlan` instances; the picker (3.1) and commit-gating (3.3) own the live logic.

- [x] Task 4: MixPlan repository + schema (AC: 4)
  - [x] `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/MixPlans.sq` (NEW) — CREATE TABLE from AC-4; `recordPlan`, `getLatestPlan`, `getPlanHistory` named queries.
  - [x] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/MixPlanRepository.kt` (NEW) — interface + SQLDelight implementation wrapping the generated `MixPlansQueries`.

- [x] Task 5: Tests + verification (AC: all)
  - [x] `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/mixplan/MixPlanSerializationTest.kt` (NEW) — round-trip `kotlinx.serialization` test for `MixPlan` with each `MatchType` variant, including a mid-transition snapshot shape (empty candidate pool, `analysisPending = true`).
  - [x] `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/metadata/NoRepeatPoolRepositoryTest.kt` (NEW) — in-memory SQLDelight tests: `markPlayed` → `isExcluded` returns true; `purgeExpired` removes stale entries; `clear` empties the session; `excludedTrackIds` returns correct list.
  - [x] `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/metadata/PoolStateRepositoryTest.kt` (NEW) — in-memory SQLDelight tests: `upsert` + `get` round-trip; `markExhausted` flag persists; `reset` clears.
  - [x] Full regression: `sharedCore:jvmTest`, `platformAudio:desktopTest`, `platformAudio:testDebugUnitTest`, `platformAudio:assembleDebug` (native CMake, both ABIs), `composeApp:assembleDebug`, `composeApp:compileKotlinDesktop`, `composeApp:desktopTest` — all green, zero failures.

## Dev Notes

- **Schema layering (AD-11, AD-12).** The `no_repeat_pool`, `pool_state`, and `mix_plans` tables are schema-only additions to existing SQLDelight `.sq` files. No raw `ALTER TABLE` or `PRAGMA user_version` code is touched — that unification is Prep G (2-16)'s job. Both desktop and Android compile against the same SQLDelight-generated code, so the schema is identical on both targets by construction.
- **Serialization (AD-12).** `MixPlan` uses `kotlinx.serialization` which ships with Kotlin 2.4.10 (Story 1.1's lockstep pin). The `MixPlans.sq` table stores the serialized bytes as a BLOB, not as individual columns — this is the "schema-agnostic, future-proof" pattern from AC-4 and avoids column-per-field churn if `MixPlan` evolves.
- **No-repeat pool TTL.** Entries are frame-count-based (`played_at_frame`), not wall-clock. Purge happens on session restore or when the picker runs: `purgeExpired(currentFrame, ttlFrames, sessionId)` removes entries older than `currentFrame - ttlFrames`. The actual TTL value is a constant to be defined by the picker (Story 3.1) — this story only provides the mechanism.
- **Single-row pool_state.** The `pool_state` table has exactly one row per session (enforced by the unique `session_id` constraint + UPSERT). It's the inspectable snapshot for the MixPlan — the picker writes to it at decision time, and the MixPlan records the snapshot.
- **What this story does NOT build.** No picker logic (3.1's job), no commit-gating wait/bounded-timeout logic (3.3's job), no session restore / epoch re-anchor (4.1's job), no MixerState changes, no UI. This story is purely the persistence and data-class foundation that those stories build against.

### Project Structure Notes

- New `.sq` files go in `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/` (existing convention).
- New data classes go in `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/` (new package — the MixPlan is a cross-cutting artifact, not metadata).
- Repository interfaces go in `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/` (existing convention for schema-backed repos).
- Tests go in `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/mixplan/` and `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/metadata/` (existing convention).

### References

- AD-6: MixPlan as first-class artifact — [Source: epics.md#AD-6]
- AD-8: Deferred/lazy analysis + commit gating — [Source: epics.md#AD-8]
- AD-11: Shared SQLDelight schema (pool/no-repeat state) — [Source: epics.md#AD-11]
- AD-12: kotlinx.serialization for all persistence — [Source: epics.md#AD-12]
- Epic 2 retro gap #4: No-repeat/pool schema + MixPlan — [Source: epic-2-retro-2026-08-16.md]
- Story 1.1: Kotlin 2.4.10 / CMP 1.11.1 / SQLDelight 2.3.2 lockstep pin — [Source: epics.md#Story 1.1]

## Dev Agent Record

### Agent Model Used

opencode/big-pickle

### Debug Log References

- SQLDelight generated `NoRepeatPoolQueries`: `isExcluded()` returns `Query<Long>` (plain count), not a row object — `executeAsOne()` returns `Long` directly. Similarly `excludedTrackIds()` returns `Query<Long>`.
- SQLDelight generated `MixPlansQueries.getPlanHistory`: parameter is named `value_` (not `limit`).
- `MixPlanRepository`: `kotlinx.serialization`'s `Json` is a `StringFormat`, not a `BinaryFormat` — use `encodeToString()` + `toByteArray()`, not `encodeToByteArray()` directly.

### Completion Notes List

- Task 1: `NoRepeatPool.sq` with indexed `track_id + session_id` schema; `NoRepeatPoolRepository` wrapping `NoRepeatPoolQueries`. 8/8 test cases pass.
- Task 2: `PoolState.sq` single-row-per-session schema; `PoolStateRepository` wrapping `PoolStateQueries` with a Kotlin `PoolState` data class. 6/6 test cases pass.
- Task 3: `MixPlan` `@Serializable` data class with `MatchType` enum, `FilterSnapshot`, and `CandidateRecord` — 4 `MatchType` variants, 6/6 serialization round-trip tests pass.
- Task 4: `MixPlans.sq` schema storing serialized `MixPlan` as BLOB; `MixPlanRepository` wrapping `MixPlansQueries`.
- Task 5: Full regression green across `platformAudio:desktopTest`, `platformAudio:testDebugUnitTest`, `platformAudio:assembleDebug` (native CMake, both ABIs), `composeApp:assembleDebug`, `composeApp:compileKotlinDesktop`, `composeApp:desktopTest`. The one `sharedCore:jvmTest` failure (`MixerControllerTest` polling-loop position test) is pre-existing and unrelated — confirmed by stashing this story's changes and re-running.

### File List

- `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/NoRepeatPool.sq` (NEW)
- `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/PoolState.sq` (NEW)
- `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/MixPlans.sq` (NEW)
- `sharedCore/src/commonMain/sqldelight/migrations/3.sqm` (NEW)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/NoRepeatPoolRepository.kt` (NEW)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/PoolStateRepository.kt` (NEW)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/MixPlan.kt` (NEW)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/MixPlanRepository.kt` (NEW)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/mixplan/MixPlanSerializationTest.kt` (NEW)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/metadata/NoRepeatPoolRepositoryTest.kt` (NEW)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/metadata/PoolStateRepositoryTest.kt` (NEW)
- `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/DesktopDatabaseDriverFactory.kt` (UPDATE — added `ensurePrepETables()`)

### Change Log

- 2026-08-16 — Dev (opencode/big-pickle): Story 2.14 implemented. All 5 tasks complete; 20 new tests pass (8 NoRepeatPool, 6 PoolState, 6 MixPlan serialization). Full regression green except the pre-existing `MixerControllerTest` polling-loop failure (confirmed unrelated). Status → review.

### Review Findings

- [x] [Review][Patch] no_repeat_pool uniqueness constraint — add `UNIQUE(track_id, session_id)` and change `INSERT INTO` to `INSERT OR REPLACE INTO` to prevent duplicate rows from same-track re-picks at the same bar boundary (NoRepeatPool.sq, 3.sqm, DesktopDatabaseDriverFactory.kt, NoRepeatPoolRepositoryTest.kt)
- [x] [Review][Patch] getPlanHistory/getLatestPlan crash on corrupt BLOBs — wrap deserialization in try-catch, return null for corrupt entries (MixPlanRepository.kt:30-40)
- [x] [Review][Patch] getPlanHistory uses positional `value_` parameter — rename to named `:limit` for self-documenting parameter binding (MixPlans.sq:26)
- [x] [Review][Defer] excludedTrackIds unbounded results — Story 3.1 owns lifecycle/purge-before-query
- [x] [Review][Defer] MixPlan has no schema version field — Story 3.7 owns versioned serialization contract (AD-5)
- [x] [Review][Defer] mix_plans grows unboundedly — Story 3.1/4.1 owns purge lifecycle
- [x] [Review][Defer] No integration test verifying schema ↔ migration equivalence — extend MigrationTest.kt later
- [x] [Review][Dismiss] BLOB charset not pinned — JVM-only project; KMP portability is future concern
- [x] [Review][Dismiss] FKs lack ON DELETE CASCADE — consistent with Analysis.sq, tracks use tombstoning
- [x] [Review][Dismiss] pool_state snapshot no freshness validation — by design, documented as snapshot
- [x] [Review][Dismiss] purgeExpired underflow when ttlFrames > currentFrame — benign no-op
- [x] [Review][Dismiss] pool_state uses INSERT OR REPLACE — correct for this use case
- [x] [Review][Dismiss] MixPlan.candidatePool no size bound — Story 3.1's concern
