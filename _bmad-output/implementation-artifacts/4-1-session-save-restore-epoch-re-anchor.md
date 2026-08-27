---
story_id: 4.1
epic: 4
title: "Session save/restore with epoch re-anchor"
status: review
baseline_commit: "NO_VCS"
---

# Story 4.1: Session save/restore with epoch re-anchor

Status: review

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

- [x] Task 1: Define session persistence port (AC: 1, 2)
  - [x] Create `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/persist/SessionPersistence.kt`
  - [x] Define `expect` interface: `save(snapshot: SessionSnapshot)`, `load(): SessionSnapshot?`, `clear()`
  - [x] Define `expect` platform storage path: Android = `Context.filesDir/session.json`, Desktop = `~/.ocbp-automixer/session.json`

- [x] Task 2: Implement Android session persistence (AC: 1, 2)
  - [x] Create `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/AndroidSessionPersistence.kt`
  - [x] Implement `SessionPersistence` using `Context.openFileOutput` / `openFileInput`
  - [x] Use `SessionSerializer.serialize()` / `SessionSerializer.deserialize()` for JSON I/O (unknown schema version → null, cold open)
  - [x] Handle `FileNotFoundException` on first launch — return null (cold open)

- [x] Task 3: Implement Desktop session persistence (AC: 1, 2)
  - [x] Create `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/DesktopSessionPersistence.kt`
  - [x] Implement `SessionPersistence` using JVM `File` I/O
  - [x] Create parent directory on first save if it does not exist
  - [x] Use `SessionSerializer` for JSON I/O

- [x] Task 4: Wire session save into `MixerController` shutdown (AC: 1)
  - [x] Add `SessionPersistence` parameter to `MixerController`
  - [x] At process teardown: `SessionSerializer.serialize(currentState)` → `persistence.save(snapshot)`
  - [x] Capture `EpochProgress` from current `DeckState` (track ID, time-in-track, plan history index)

- [x] Task 5: Wire session restore into app startup (AC: 1, 2, 3)
  - [x] In `MainActivity.onCreate()` / `main()`: call `persistence.load()` before constructing `MixerController`
  - [x] If snapshot exists and valid: restore `MixerState` into `MixerController`, re-anchor epoch at 0, map position back
  - [x] If snapshot is null or deserialization fails: cold-start with empty `MixerState` (AC: 5)
  - [x] Validate `SchemaVersion` gate via `SessionSerializer.deserialize()` (not `deserializeOrFallback()`)

- [x] Task 6: Handle dead/revoked URI on restore (AC: 4)
  - [x] After restoring `MixerState`, verify library folder URI via `LibraryGrantVerifier`
  - [x] If URI is dead/revoked: flag for re-grant via the existing `libraryGrantBroken` config flag (NOT a `needsReGrant` field on `MixerState` — MixerState is `@Serializable` inside the frozen Story 3.7 `SessionSnapshot` v1 schema; adding a field would silently change the frozen contract)
  - [x] Surface `ReGrantBanner` ("This folder was unlinked — tap to re-grant access.") — existing in `App.kt` (composable def line 514, usage line 331)

- [x] Task 7: Write tests (AC: 1, 2, 3, 5)
  - [x] Unit test: `SessionPersistence.save()` round-trips through `SessionSerializer` (Android + Desktop implementations) — verified via `SessionStore` round-trip in `SessionPersistenceTest` + `DesktopSessionPersistenceTest`
  - [x] Unit test: cold open returns null → empty `MixerState` (AC: 5)
  - [x] Unit test: restore with valid snapshot → `MixerState` populated with deck states, EQ, tempo, crossfader
  - [x] Unit test: epoch re-anchor — position re-mapped to a 48 kHz frame offset, substituted only on the carrying deck
  - [x] Unit test: mid-transition snapshot restores both decks' positions and envelope state (AC: 3)
  - [x] Unit test: dead URI → re-grant flag set (AC: 4) — `DesktopLibraryGrantVerifierTest` (dead dir → false → `grantBroken` → banner/config flag)
  - [x] Build verification: `sharedCore:jvmTest` (356/356 pass), `composeApp:desktopTest` (pass), `composeApp:assembleDebug` (BUILD SUCCESSFUL)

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

opencode/big-pickle (bmad-dev-story)

### Debug Log References

- `%TEMP%\ocbp-assemble-1.log` — transient Gradle daemon crash (D8/OOM) during the first `assembleDebug`; NOT a code failure. Resolved on retry with `-Dorg.gradle.jvmargs=-Xmx4g` → BUILD SUCCESSFUL.
- `%TEMP%\ocbp-regress-final.log` — final regression (`:sharedCore:jvmTest :composeApp:desktopTest`), EXIT=0.

### Completion Notes List

- **AC-1 / save path:** `MixerController.saveSession()` rebuilds `SessionSnapshot` from the authoritative current `MixerState` via `SessionStore.save()`. Wired at teardown on both targets: `MainActivity.onDestroy()` (Android), desktop `DisposableEffect` on window close, and `MediaPlaybackService.onTaskRemoved()` — the swipe-away kill path where the activity's `onDestroy` is NOT guaranteed. Idempotent double-save is safe (same-file overwrite).
- **AC-2 / epoch re-anchor:** `SessionEpochMapper.applyEpochReanchor()` converts `EpochProgress.timeInCurrentTrackMs` → frames at 48 kHz (`SAMPLE_RATE_HZ = 48_000L`) and substitutes it on the **carrying deck only** (`currentTrackId`); the other deck's saved `positionFrames` is preserved verbatim. The fresh process starts at frame 0 (AD-20/AD-15).
- **AC-3 / mid-transition restore:** both decks' `positionFrames`, per-deck EQ + tempo + phase, `crossfaderPosition`, `masterVolume`, per-control `automationEngaged`, and `autoDjEngaged` all flow through `MixerState` serialization and are restored verbatim. `Command.SessionRestored` + `MixerStore` hydrate the controller. Covered by `SessionPersistenceTest` round-trip + mid-transition tests + the `SessionSerializerTest` round-trip suite (Story 3.7).
- **AC-4 / dead-URI:** satisfied by the existing Story 1.5 open-time verification (`App.kt` LaunchedEffect: `LibraryGrantVerifier.verify()` → `grantBroken` → `ReGrantBanner` with microcopy + persisted `libraryGrantBroken` in `LibraryConfig`). Deviation: no `needsReGrant` field was added to `MixerState` — `MixerState` is `@Serializable` inside the frozen `SessionSnapshot` v1 schema (Story 3.7: "this schema does not change silently"); a field addition would require a schema bump. The flag lives at the config/app layer. Verified by new `DesktopLibraryGrantVerifierTest` (dead dir → false → fails closed) + existing `LibraryConfig` serialization.
- **AC-5 / cold open:** `SessionStore.load()` → null on missing store, malformed JSON, or unknown schema version → app cold-starts with the default empty `MixerState` and shows the library pick flow (no one-tap "mix everything"). Never re-created: `SessionStore` is not a "create" on load.
- **Schema gate:** restore uses `SessionSerializer.deserialize()` (returns null on unknown/malformed) to preserve the frozen v1 contract, not `deserializeOrFallback()`.
- **Seam added for testability:** `DesktopSessionPersistence` gained an injectable `file: File` constructor param (default `~/.ocbp-automixer/session.json` unchanged) so tests write to a temp dir.
- **Assemble note:** the first `assembleDebug` failed with "Gradle build daemon disappeared" (transient D8/OOM in the dex warm-up), not a compile error; the retry succeeded. Android + desktop + shared-core all compile and the APK packages.

### File List

- NEW: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/persist/SessionPersistence.kt` — expect interface (`save/load/clear`) + storage-path docs
- NEW: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/persist/SessionStore.kt` — persistence + `SessionSerializer` composition (save/load/clear)
- NEW: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/persist/SessionEpochMapper.kt` — `applyEpochReanchor()`/`msToFrames`/`framesToMs` at 48 kHz
- NEW: `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/AndroidSessionPersistence.kt` — `Context.filesDir/session.json`
- NEW: `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/SessionHolder.kt` — composition-root bridge (attach/detach, exposes controller + sessionStore)
- NEW: `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/DesktopSessionPersistence.kt` — `~/.ocbp-automixer/session.json`, injectable `file` seam
- UPDATE: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` — `saveSession()`/`restoreSession()`
- UPDATE: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt` + `MixerReducer.kt` — `Command.SessionRestored` + reducer hydration
- UPDATE: `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt` — restore on `onCreate`, save on `onDestroy`
- UPDATE: `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MediaPlaybackService.kt` — save on `onTaskRemoved` (swipe-away kill)
- UPDATE: `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt` — restore on startup, save on window close
- NEW: `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/persist/SessionPersistenceTest.kt` — 10 tests (round-trip, cold-open null, schema-gate null, malformed null, hydrate-via-SessionRestored, epoch math, carrying-deck-only re-anchor, null-track verbatim, mid-transition restore, default empty state)
- NEW: `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/DesktopSessionPersistenceTest.kt` — 3 tests (desktop save/load/clear round-trip, cold-open null)
- NEW: `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/DesktopLibraryGrantVerifierTest.kt` — 3 tests (live dir → true, deleted dir → false, never-existing → false)
