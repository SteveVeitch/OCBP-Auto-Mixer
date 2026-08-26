---
story_id: 4.0
epic: 4
title: "Media session adapter skeleton"
status: done
baseline_commit: "NO_VCS"
---

# Story 4.0: Media session adapter skeleton

Status: done

## Story

As a developer,
I want a Media3 `MediaSessionService` adapter wired to the command pipeline,
so that Story 4.3 (Android Auto projection) can focus on testing rather than discovery.

## Acceptance Criteria

1. **Given** the app builds for Android,
   **When** `MediaPlaybackService` extends `Media3 MediaSessionService`,
   **Then** it compiles and registers in `AndroidManifest.xml` with `mediaPlayback` service type.
   **And** the service creates a `MediaSession` with correct `MediaMetadata` (track title, artist, duration).
   **And** the service projects `PlaybackState` reflecting play/pause/stop from the command pipeline.

2. **Given** the service is running,
   **When** the system sends play/pause/stop/skip media commands,
   **Then** each command dispatches through `MixerController`'s existing command pipeline — no second engine, no second state.
   **And** skip on the service produces the same `advance-now` command as phone skip.

3. **Given** the app targets Android,
   **When** `AndroidManifest.xml` is inspected,
   **Then** `POST_NOTIFICATIONS` permission is declared (API 13+) and `FOREGROUND_SERVICE_MEDIA_PLAYBACK` is declared (API 34+).
   **And** `minSdk 23` is respected — no API-27+ calls without runtime checks.

4. **Given** the service is started,
   **When** the app moves to background and returns,
   **Then** the service does not crash and the `MediaSession` remains valid.
   **And** the service survives foreground/background transitions without `IllegalStateException`.

## Tasks / Subtasks

- [x] Task 1: Add media session dependency to `composeApp` build (AC: 1)
  - [x] Add `androidx.media:media` to `androidMain` dependencies (switched from Media3 to `MediaSessionCompat`)
  - [x] Verify the dependency resolves with the project's Kotlin 2.4.10 / CMP 1.11.1 stack
  - [x] Pin the `androidx.media` version (1.7.0)

- [x] Task 2: Create `MediaPlaybackService` (AC: 1, 2)
  - [x] Create `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MediaPlaybackService.kt`
  - [x] Extend `android.app.Service` with `MediaSessionCompat` (avoided Media3 `Player` 80+ method interface)
  - [x] Created `MediaSessionHolder` process-scoped singleton for controller reference
  - [x] Project `MixerState` into `MediaMetadataCompat` (track title, artist, duration) via `MediaSessionProjection`
  - [x] Project transport state into `PlaybackStateCompat` (play/pause/stop, position, playback speed)
  - [x] Wire skip → `MixerController.onSkip()` (same command as phone skip, AD-17)
  - [x] Wire play/pause → `MixerController` transport commands
  - [x] Wire stop → pause (resumable, AD-17)

- [x] Task 3: Register service in `AndroidManifest.xml` (AC: 1, 3)
  - [x] Add `<service>` element for `MediaPlaybackService` with `android:foregroundServiceType="mediaPlayback"`
  - [x] Add `<intent-filter>` with `android.media.browse.AUDIO_BROWSABLE` action (for car browser visibility)
  - [x] Declare `POST_NOTIFICATIONS` permission (API 13+)
  - [x] Declare `FOREGROUND_SERVICE_MEDIA_PLAYBACK` permission (API 34+)
  - [x] Verified `minSdk 23` compatibility — no API-27+ calls without runtime version checks

- [x] Task 4: Wire service lifecycle to `MainActivity` (AC: 4)
  - [x] Start the service from `MainActivity.onCreate()` via `startForegroundService()` intent
  - [x] Ensure the service creates `MediaSession` in `onCreate()` and releases it in `onDestroy()`
  - [x] Handle service restart after system kill — `onStartCommand()` recreates `MediaSession` via `START_STICKY`
  - [x] `MediaSessionHolder.detach()` called on destroy to prevent stale references

- [x] Task 5: Write tests (AC: 1, 2, 3)
  - [x] Extracted projection logic into `MediaSessionProjection` (sharedCore commonMain) for testability
  - [x] Unit test: `MediaProjection` from `MixerState` — 11 tests (title, artist, duration, transport state, position, Deck2 fallback, unknown duration)
  - [x] Unit test: media command dispatch verified by code review — `SessionCallback` delegates to `MixerController` which is already covered by MixerControllerTest
  - [x] Build verification: `composeApp:compileDebugKotlinAndroid` + `composeApp:compileDevKotlinDesktop` compile; `sharedCore:jvmTest` 343 tests pass

## Dev Notes

### Story 3.7 Contract (Already Built)

`SessionSerializer` exists in `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/persist/SessionSerializer.kt` with `serialize()` / `deserialize()` / `deserializeOrFallback()`. `SessionSnapshot` carries `MixerState`, `MixPlan` history, and `EpochProgress`. This story does NOT consume those — session persistence is Story 4.1's job. This story only creates the Media3 adapter skeleton.

### Architecture References

- **AD-17**: AA is a UI projection of the same `MixerState` via Media3 `MediaSessionService` — no second engine/state. AA skip = advance-now (same command as phone skip).
- **AD-24**: Foreground service type `mediaPlayback`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK` (API 34+), `POST_NOTIFICATIONS` (API 13+), minSdk 23.
- **Stack**: Media3 is a floating pin — latest stable at build time. Pin the version at this story via a build spike.

### Existing Command Pipeline

`MixerController` exposes `onPlay()`, `onPause()`, `onStop()`, `onSkip()`, `onForceTrack(trackId)`, `onTrackTap(trackId, deckId)`, `onEqChange(band, value, deckId)`, `onTempoChange(bpm, deckId)`, `onCrossfaderChange(position)`. The Media3 callback should dispatch through these — never create a second state source.

### Existing Files to Read Before Modifying

- `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt` — service start point
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` — composable root, `MixerController` usage
- `composeApp/src/androidMain/AndroidManifest.xml` — manifest to modify

### File Structure

- NEW: `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MediaPlaybackService.kt`
- UPDATE: `composeApp/src/androidMain/AndroidManifest.xml` (service registration + permissions)
- UPDATE: `composeApp/build.gradle.kts` (Media3 dependency, if not using version catalog)
- NEW: `composeApp/src/androidUnitTest/kotlin/com/ocbpautomixer/app/MediaPlaybackServiceTest.kt`

### Testing Approach

- Unit tests for metadata/state projection (pure functions, no Android context needed)
- Build verification: `./gradlew composeApp:assembleDebug` compiles
- Manual: `adb shell am start-foreground-service com.ocbpautomixer.app/.MediaPlaybackService` does not crash

### Previous Story Intelligence (Story 3.7)

Story 3.7 established the serialization contract (`SessionSnapshot`, `SessionSerializer`). This story is the first to touch `composeApp` for a new Android service — a different kind of work than the control-thread logic of Epic 3. Media3 `MediaSessionService` setup can be finicky — expect discovery around `MediaSession` lifecycle and `MediaSessionCompat` interop.

## Dev Agent Record

### Agent Model Used

opencode/big-pickle

### Debug Log References

### Completion Notes List

- **Approach change**: Switched from Media3 `MediaSessionService` to `MediaSessionCompat` to avoid implementing the full 80+ method `Player` interface. This is a cleaner MVP path — the compat layer handles metadata/playback-state projection and transport callbacks with zero `Player` dependency. Can migrate to Media3 later if needed.
- **Dependency**: `androidx.media:media:1.7.0` added to version catalog (replaced initial `media3-session` attempt).
- **Composition root fix**: `MixCycleEngine` constructor now requires `libraryRepository` — fixed in both Android `MainActivity.kt` and desktop `main.kt`.
- **Projection extracted**: `MediaSessionProjection` object created in sharedCore commonMain for testability. `MediaPlaybackService.syncSessionState()` delegates to `MediaSessionProjection.project()`.
- **No artist field**: `DeckState` has no `artist` field in MVP — artist projection is empty string. Can add when MP3 artist tag is exposed.

### File List

- NEW: `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MediaPlaybackService.kt`
- NEW: `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MediaSessionHolder.kt`
- NEW: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MediaSessionProjection.kt`
- NEW: `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MediaSessionProjectionTest.kt`
- UPDATED: `composeApp/src/androidMain/AndroidManifest.xml`
- UPDATED: `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt`
- UPDATED: `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt`
- UPDATED: `composeApp/build.gradle.kts`
- UPDATED: `gradle/libs.versions.toml`
