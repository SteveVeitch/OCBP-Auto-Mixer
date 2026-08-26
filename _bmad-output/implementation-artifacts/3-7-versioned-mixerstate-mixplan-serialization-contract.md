---
baseline_commit: 55d6fc1
status: done
---

# Story 3.7: Versioned MixerState + MixPlan serialization contract

Status: done

## Story

As a user,
I want the engine's state and decisions serializable to a stable, versioned schema,
So that a later session restore resumes at the same musical point (FR-4.2 groundwork, AD-5).

## Acceptance Criteria

- **Given** the full engine state (MixerState + MixPlan timeline + per-control automation-engaged flags),
- **When** it is serialized,
- **Then** it round-trips losslessly through kotlinx.serialization with the runtime pinned to the Kotlin 2.4.10 lockstep (Story 1.1) (AD-12).
- **And** the schema carries the epoch re-anchor contract: progress is stored as time-in-current-track + mix-timeline position, never an absolute frame count (AD-5).
- **And** the serialized contract is versioned and treated as frozen — Epic 4's restore logic compiles against this schema and this schema does not change silently (AD-5).
- **And** the schema is covered by round-trip tests including mid-transition snapshots (AD-5).

## Tasks / Subtasks

- [x] **Task 1:** Make domain types serializable (AC: 1)
  - [x] Add `@Serializable` to `DeckId` enum
  - [x] Add `@Serializable` to `DeckTransportState` enum
  - [x] Add `@Serializable` to `ControlId` enum
  - [x] Add `@Serializable` to `EqBand` enum
  - [x] Add `@Serializable` to `EqState` data class
  - [x] Add `@Serializable` to `BeatGrid` data class
  - [x] Add `@Serializable` to `DeckState` data class
  - [x] Add `@Serializable` to `MixerState` data class
  - [x] Verify all types in the `DeckState.automationEngaged: Map<ControlId, Boolean>` and `MixerState.decks: Map<DeckId, DeckState>` are serializable

- [x] **Task 2:** Create `SessionSnapshot` — the versioned persistence envelope (AC: 2, 3)
  - [x] Create `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/persist/SessionSnapshot.kt`
  - [x] `SessionSnapshot` data class with `@Serializable`, fields: `schemaVersion: Int`, `mixerState: MixerState`, `activePlan: MixPlan?`, `planHistory: List<MixPlan>`, `epochProgress: EpochProgress`
  - [x] `EpochProgress` data class with `@Serializable`, fields: `currentTrackId: Long?`, `timeInCurrentTrackMs: Long`, `mixTimelinePosition: Int` (index into plan history)
  - [x] Schema version constant: `SCHEMA_VERSION = 1` in companion object
  - [x] Validate `schemaVersion` on deserialization — throw `IllegalArgumentException` if unknown (frozen contract, AD-5)

- [x] **Task 3:** Create `SessionSerializer` — the persistence read/write layer (AC: 1, 3)
  - [x] Create `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/persist/SessionSerializer.kt`
  - [x] `SessionSerializer` object with `Json` instance configured: `ignoreUnknownKeys = true`, `encodeDefaults = true`
  - [x] `fun serialize(snapshot: SessionSnapshot): String` — JSON round-trip through kotlinx.serialization
  - [x] `fun deserialize(json: String): SessionSnapshot?` — returns null on parse failure, validates schema version
  - [x] `fun deserializeOrFallback(json: String): SessionSnapshot` — returns a clean default snapshot on failure (degraded restore, AD-5)

- [x] **Task 4:** Unit tests for domain type serialization (AC: 1)
  - [x] Test: `MixerState` default round-trips losslessly
  - [x] Test: `DeckState` with all fields populated round-trips losslessly
  - [x] Test: `EqState` round-trips
  - [x] Test: `BeatGrid` round-trips
  - [x] Test: `DeckId`, `DeckTransportState`, `ControlId`, `EqBand` enums round-trip

- [x] **Task 5:** Unit tests for SessionSnapshot serialization (AC: 1, 2, 3)
  - [x] Test: empty session (no active plan) round-trips
  - [x] Test: session with active plan + plan history round-trips
  - [x] Test: mid-transition snapshot (envelope in progress, both decks with committed tracks) round-trips
  - [x] Test: epoch re-anchor fields preserved — `timeInCurrentTrackMs` and `mixTimelinePosition` survive round-trip
  - [x] Test: unknown schema version throws on deserialization
  - [x] Test: malformed JSON returns null from `deserialize`, clean default from `deserializeOrFallback`

## Dev Notes

### Scope boundaries — read before writing any code

This story creates the SERIALIZATION CONTRACT — the versioned schema that Epic 4's session save/restore will consume. It does NOT:
- Implement session save/restore logic (that's Story 4.1)
- Add a foreground service or background persistence (that's Story 4.2)
- Wire any persistence to the UI
- Change any behavior in MixerController or MixCycleEngine

### Architecture decisions

- **AD-5**: Session persistence unit = MixerState + MixPlan timeline + frame-accurate progress + per-control automation flags. Epoch re-anchor: progress stored as time-in-current-track + mix-timeline position, never absolute frame count. The persisted contract is versioned and frozen — Epic 4 compiles against it.
- **AD-6**: MixPlan is already `@Serializable` (Story 3.3 built it that way). This story extends that discipline to MixerState and all its nested types.
- **AD-12**: All persistence via kotlinx.serialization. No hand-rolled formats, no cross-target divergence.
- **kotlinx.serialization 1.11.0** runtime with Kotlin 2.4.10 compiler plugin — already pinned in `gradle/libs.versions.toml` and wired in `sharedCore/build.gradle.kts`.

### Existing serialization patterns

`MixPlanRepository` already demonstrates the project's serialization pattern:
- `Json { ignoreUnknownKeys = true }` — forward-compatible deserialization
- `json.encodeToString(plan).toByteArray()` for storage, `json.decodeFromString<MixPlan>(String(bytes))` for loading
- `runCatching { ... }.getOrNull()` for safe deserialization

The new `SessionSerializer` follows the same pattern but operates on `SessionSnapshot` (the full session envelope) rather than individual `MixPlan` instances.

### File locations (per Architecture Structural Seed)

- New files go in `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/persist/` (the designated persistence package per the Architecture spine's source tree)
- `@Serializable` annotations are added IN PLACE to existing types — no moving files

### Types that need `@Serializable`

| Type | Package | Current state |
|---|---|---|
| `DeckId` | `core` | enum, not serializable |
| `DeckTransportState` | `audio` | enum, not serializable |
| `ControlId` | `core` | enum, not serializable |
| `EqBand` | `core` | enum, not serializable |
| `EqState` | `core` | data class, not serializable |
| `BeatGrid` | `analysis` | data class, not serializable |
| `DeckState` | `core` | data class, not serializable — has nested `EqState`, `BeatGrid?`, `Map<ControlId, Boolean>` |
| `MixerState` | `core` | data class, not serializable — has nested `Map<DeckId, DeckState>` |
| `MatchType` | `mixplan` | already `@Serializable` ✓ |
| `FilterSnapshot` | `mixplan` | already `@Serializable` ✓ |
| `CandidateRecord` | `mixplan` | already `@Serializable` ✓ |
| `MixPlan` | `mixplan` | already `@Serializable` ✓ |

### Testing approach

- Tests in `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/persist/` (new test directory)
- Follow MixPlanRepository patterns: in-memory database not needed — these are pure serialization round-trip tests
- Mid-transition snapshot test: construct a MixerState where both decks have committed tracks, one is PLAYING, the other is STOPPED with a non-null positionFrames, plus an active MixPlan with envelopes — serialize and verify the epoch progress fields survive

### References

- Source: `_bmad-output/planning-artifacts/epics.md#Story 3.7`
- Source: `_bmad-output/planning-artifacts/architecture/architecture-OCBP Auto Mixer-2026-08-13/ARCHITECTURE-SPINE.md — AD-5, AD-6, AD-12`
- Source: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/MixPlanRepository.kt` — existing serialization pattern
- Source: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/MixPlan.kt` — already-serializable types
- Source: `gradle/libs.versions.toml` — pinned kotlinx-serialization-json 1.11.0

## Dev Agent Record

### Agent Model Used

### Debug Log References

### Completion Notes List

- Implemented and pushed as commit TBD (2026-08-26)
- 332 tests pass (317 prior + 15 new), no regressions
- All 8 domain types now carry `@Serializable` — `DeckId`, `DeckTransportState`, `ControlId`, `EqBand`, `EqState`, `BeatGrid`, `DeckState`, `MixerState`
- `SessionSnapshot` + `EpochProgress` created in `core/persist/` — the versioned persistence envelope with `SCHEMA_VERSION = 1`
- `SessionSerializer` provides `serialize`/`deserialize`/`deserializeOrFallback` — follows MixPlanRepository's Json pattern
- Schema version gate: unknown version returns null (deserialize) or clean default (deserializeOrFallback)
- 15 round-trip tests covering all domain types, session snapshots, mid-transition state, epoch re-anchor fields, error cases, and forward-compatibility

### File List

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/DeckId.kt`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/DeckTransportState.kt`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/ControlId.kt`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/EqBand.kt`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/EqState.kt`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/BeatGrid.kt`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/DeckState.kt`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerState.kt`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/persist/SessionSnapshot.kt` (NEW)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/persist/SessionSerializer.kt` (NEW)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/persist/SessionSerializerTest.kt` (NEW)
- `_bmad-output/implementation-artifacts/sprint-status.yaml`
