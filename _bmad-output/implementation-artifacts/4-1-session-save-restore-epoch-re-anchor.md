---
story_id: 4.1
epic: 4
title: "Session save/restore with epoch re-anchor"
status: ready-for-dev
baseline_commit: "NO_VCS"
---

# Story 4.1: Session save/restore with epoch re-anchor

Status: ready-for-dev

## Story

As a user,
I want my mix session to come back exactly where it left off,
so that killing the app never loses my set (FR-4.2).

## Acceptance Criteria

1. **Given** an active session (decks playing, queue, filters, automation state),
   **When** the app is killed and reopened,
   **Then** the session is restored from the persisted `SessionSnapshot` (Story 3.7 contract) and auto-continues (AD-5, UX-DR24).

2. **Given** a persisted session with `EpochProgress.timeInCurrentTrackMs` and `EpochProgress.mixTimelinePosition`,
   **When** the session is restored,
   **Then** the master frame clock resets to frame 0 and the position maps back onto the fresh timeline — time-in-track is converted to a frame offset at 48 kHz (AD-5, AD-15).

3. **Given** a mid-transition snapshot,
   **When** the session is restored,
   **Then** it resumes at the same musical point of the transition — both decks' positions, the crossfader envelope, and the automation-engaged flags are restored (AD-5, Story 3.7 contract).

4. **Given** a restored session whose library folder URI is dead or revoked,
   **When** the session loads,
   **Then** the dead/revoked URI is flagged for re-grant with clear microcopy ("This folder was unlinked — tap to re-grant access.") and is never silently dropped (AD-22).

5. **Given** a cold open with no prior session,
   **When** the app starts,
   **Then** it shows the library pick flow — no one-tap "mix everything" (UX-DR24).

## Tasks / Subtasks

- [ ] Task 1: Define session persistence port (AC: 1, 2)
  - [ ] Create `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/persist/SessionPersistence.kt`
  - [ ] Define `expect` interface: `save(snapshot: SessionSnapshot)`, `load(): SessionSnapshot?`, `clear()`
  - [ ] Define `expect` platform storage path: Android = `Context.filesDir/session.json`, Desktop = `~/.ocbp-automixer/session.json`

- [ ] Task 2: Implement Android session persistence (AC: 1, 2)
  - [ ] Create `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/AndroidSessionPersistence.kt`
  - [ ] Implement `SessionPersistence` using `Context.openFileOutput` / `openFileInput`
  - [ ] Use `SessionSerializer.serialize()` / `SessionSerializer.deserializeOrFallback()` for JSON I/O
  - [ ] Handle `FileNotFoundException` on first launch — return null (cold open)

- [ ] Task 3: Implement Desktop session persistence (AC: 1, 2)
  - [ ] Create `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/DesktopSessionPersistence.kt`
  - [ ] Implement `SessionPersistence` using JVM `File` I/O
  - [ ] Create parent directory on first save if it does not exist
  - [ ] Use `SessionSerializer` for JSON I/O

- [ ] Task 4: Wire session save into `MixerController` shutdown (AC: 1)
  - [ ] Add `SessionPersistence` parameter to `MixerController`
  - [ ] On `onStop()` or process teardown: call `SessionSerializer.serialize(currentState)` → `persistence.save(snapshot)`
  - [ ] Capture `EpochProgress` from current `DeckState` (track ID, time-in-track, plan history index)

- [ ] Task 5: Wire session restore into app startup (AC: 1, 2, 3)
  - [ ] In `MainActivity.onCreate()` / `main()`: call `persistence.load()` before constructing `MixerController`
  - [ ] If snapshot exists and valid: restore `MixerState` into `MixerController`, re-anchor frame clock at 0, map position back
  - [ ] If snapshot is null or deserialization fails: cold-start with empty `MixerState` (AC: 5)
  - [ ] Validate `SchemaVersion` gate via `SessionSerializer.deserialize()` (not `deserializeOrFallback()`)

- [ ] Task 6: Handle dead/revoked URI on restore (AC: 4)
  - [ ] After restoring `MixerState`, verify library folder URI via `LibraryGrantVerifier`
  - [ ] If URI is dead/revoked: set a `needsReGrant` flag in the restored state
  - [ ] Surface `ReGrantBanner` ("This folder was unlinked — tap to re-grant access.") — already exists in `App.kt` (line 514)

- [ ] Task 7: Write tests (AC: 1, 2, 3, 5)
  - [ ] Unit test: `SessionPersistence.save()` round-trips through `SessionSerializer` (Android + Desktop implementations)
  - [ ] Unit test: cold open returns null → empty `MixerState` (AC: 5)
  - [ ] Unit test: restore with valid snapshot → `MixerState` populated with deck states, EQ, tempo, crossfader
  - [ ] Unit test: epoch re-anchor — frame clock starts at 0, position maps back correctly
  - [ ] Unit test: mid-transition snapshot restores both decks' positions and envelope state (AC: 3)
  - [ ] Unit test: dead URI → `needsReGrant` flag set (AC: 4)
  - [ ] Build verification: `sharedCore:jvmTest` and `composeApp:assembleDebug` both pass

## Dev Notes

### Story 3.7 Contract (Already Built)

- `SessionSnapshot` in `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/persist/SessionSnapshot.kt` — the envelope carrying `MixerState`, `MixPlan` history, `EpochProgress`
- `SessionSerializer` in `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/persist/SessionSerializer.kt` — `serialize()`, `deserialize()`, `deserializeOrFallback()`
- `EpochProgress` fields: `currentTrackId: Long?`, `timeInCurrentTrackMs: Long`, `mixTimelinePosition: Int`
- Schema version frozen at 1 — unknown versions throw `IllegalArgumentException`

### Architecture References

- **AD-5**: Session persistence unit = `MixerState` + MixPlan timeline + frame-accurate progress + per-control automation-engaged flags. Epoch re-anchor: progress stored as time-in-current-track + mix-timeline position, never absolute frame count.
- **AD-20**: Master frame clock resets on every process start — persisted progress is re-mapped onto fresh timeline.
- **AD-15**: 48 kHz output anchor — convert `timeInCurrentTrackMs` to frames via `ms * 48`.
- **AD-22**: Dead/revoked URI flagged for re-grant, never silently dropped.

### Existing Files to Read Before Modifying

- `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt` — startup/shutdown wiring
- `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt` — desktop startup wiring
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` — controller to wire save/restore
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` — `ReGrantBanner` composable (line 514), dead-URI handling
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/persist/SessionSnapshot.kt` — contract
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/persist/SessionSerializer.kt` — serialization

### File Structure

- NEW: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/persist/SessionPersistence.kt` (expect interface)
- NEW: `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/AndroidSessionPersistence.kt` (actual)
- NEW: `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/DesktopSessionPersistence.kt` (actual)
- UPDATE: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` (save/restore wiring)
- UPDATE: `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt` (restore on startup)
- UPDATE: `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt` (restore on startup)
- NEW: `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/persist/SessionPersistenceTest.kt`

### Testing Approach

- JVM unit tests for serialization round-trips and epoch re-anchor math
- Build verification: `sharedCore:jvmTest` passes, `composeApp:assembleDebug` compiles
- Manual: kill app mid-mix → reopen → session restored to same track at same position

### Chunking Note (Retro Insight)

This story is estimated at ~60–70% context. Keep scope tight:
- Wire `SessionSerializer` into startup/shutdown
- Implement `SessionPersistence` port (expect/actual)
- Handle epoch re-anchor (clock reset + position mapping)
- Handle dead-URI detection (reuse existing `ReGrantBanner`)
- Do NOT build new UI — the banner and library pick flow already exist

## Dev Agent Record

### Agent Model Used

{{agent_model_name_version}}

### Debug Log References

### Completion Notes List

### File List
