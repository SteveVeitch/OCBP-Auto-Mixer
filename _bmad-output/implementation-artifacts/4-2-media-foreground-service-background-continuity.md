---
story_id: 4.2
epic: 4
title: "Media foreground service + background continuity"
status: ready-for-dev
baseline_commit: "NO_VCS"
---

# Story 4.2: Media foreground service + background continuity

Status: ready-for-dev

## Story

As a user,
I want the mix to keep running when I leave the app or the screen locks,
So that the set continues in the background and from standby (NFR-4, FR-4.2).

## Acceptance Criteria

1. **Given** a session playing,
   **When** the app moves to background or the device enters standby,
   **Then** the set continues under a media foreground service of type `mediaPlayback` (AD-24), with no dead air.

2. **Given** a session playing in background,
   **When** the media notification is visible,
   **Then** it shows now-playing (title/artist/time) with play/pause/skip transport that drives the same command pipeline (AD-3, AD-17).

3. **Given** the app targets Android,
   **When** it runs on Android 13+,
   **Then** it requests the `POST_NOTIFICATIONS` runtime permission;
   **And** Android 14+ declares `FOREGROUND_SERVICE_MEDIA_PLAYBACK` and passes the explicit type on `startForeground`;
   **And** `minSdk 23` is respected — no API-27+ (or higher) call without a runtime version check (AD-24).

4. **Given** the foreground service is killed and recreated by the system,
   **When** the process is alive,
   **Then** the service re-attaches to the existing controller and resumes projecting the same session;
   **And** when the whole process was killed, the mix session persists (Story 4.1 save) and restores on the next cold open / service-recreate path — never silently dropped (FR-4.2, AD-5).

## Tasks / Subtasks

- [ ] Task 1: FGS type compliance — explicit `mediaPlayback` type on `startForeground` (AC: 1, 3)
  - [ ] Replace the raw `startForeground(NOTIFICATION_ID, notification)` call in `MediaPlaybackService.createSession()` with `ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)` (androidx-core `ServiceCompat`, available transitively via `activity-compose`; add an explicit `androidx.core:core-ktx` catalog entry only if the compile classpath does not resolve it).
  - [ ] `type` = `ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK` on `Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q` (29), else `0` (AD-24 — targetSdk 34+ is required to pass the declared type; below Q the single-arg form is correct).
  - [ ] Verify the pre-existing manifest wiring still holds (`FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `POST_NOTIFICATIONS` permissions; `<service android:foregroundServiceType="mediaPlayback">`). Do not change the manifest unless a declared item is genuinely wrong.

- [ ] Task 2: Runtime `POST_NOTIFICATIONS` request (AC: 3)
  - [ ] In `MainActivity.onCreate()` (activity context, not the service), on `Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU` (33) and when not already granted, request `Manifest.permission.POST_NOTIFICATIONS` via the Activity Result API (single-shot `registerForActivityResult(RequestPermission())`).
  - [ ] Playback / FGS start must NOT be gated on the grant — a denial just hides the notification (FGS still runs and is visible in the task manager). Request before or after service start; do not block the service start path.
  - [ ] No nag loop: request only until granted or permanently denied (`shouldShowRequestPermissionRationale` returning false after a prior denial); a re-request on every cold open when never asked is acceptable.
  - [ ] The permission flow must not appear on desktop — guard everything to the Android path.

- [ ] Task 3: Kill/recreate resilience (AC: 4)
  - [ ] **Service-only restart (process alive):** verify `onStartCommand` recreate re-attaches to `MediaSessionHolder.controller` (controller is process-scoped and still held) and re-runs `createSession()` → FGS + notification + state collector resume. Fix any path where `MediaSessionHolder.detach()` in `releaseSession()` would strand a live controller that the (still-composed) activity re-attaches — ensure re-attach is idempotent and safe.
  - [ ] **Whole-process kill + `START_STICKY` restart (controller null):** in `onStartCommand`, when `MediaSessionHolder.controller == null`:
    - If a persisted session exists (`SessionStore.load()` — Story 4.1), launch `MainActivity` with a dedicated extra (e.g. `MainActivity.EXTRA_RELAUNCH_FROM_SERVICE`) so the composition root rebuilds the controller and the cold-open restore path re-anchors from `session.json` (powered by Story 4.1 D2's periodic save, so ≤~5 s staleness); the relaunched activity attaches the controller to the holder and the service's session projection resumes. The `savedInstanceState == null` + `restoredOnce` gates (Story 4.1 P2) make this restore idempotent.
    - If NO persisted session exists, `stopSelf()` — do not relaunch the UI (nothing to resume; background idle death).
    - Loop guard: never relaunch the activity from a service restart when the relaunch is already in flight (e.g. once per restore window; a boolean or pref cleared when the activity attaches).
  - [ ] Decide and record in Completion Notes which sub-case (service-only vs process-kill) is proven by which test/manual step.

- [ ] Task 4: Notification now-playing + transport (AC: 2)
  - [ ] Verify the notification shows tracked title/artist and current time (MediaStyle compact + expanded), reflects the live projection position/time (state collector already updates `session.setMetadata`/`setPlaybackState` and calls `updateNotification`).
  - [ ] Verify play/pause/skip notification actions route `ACTION_PLAY`/`ACTION_PAUSE`/`ACTION_NEXT` → `mediaSession.controller.transportControls` → `SessionCallback` → `MixerController.onPlayPause/onSkip` — the exact same command pipeline as the phone UI (AD-3); assert no second engine/state path exists (`MediaPlaybackService` must never touch `Deck`/`MixerState` mutation).
  - [ ] Keep the channel `IMPORTANCE_LOW` and `setOngoing(true)`; confirm the FGS notification is not dismissible and updates on state change. Fix any debounce/lag where the notification's play/pause icon disagrees with `PlaybackStateCompat` state.

- [ ] Task 5: Instrumented + regression tests (AC: 1, 2, 3, 4)
  - [ ] Add `androidInstrumentedTest` source set to `composeApp` mirroring `platformAudio`'s pattern (`androidx.test:runner:1.6.2`, `androidx.test.ext:junit:1.2.1`, `junit:4.13.2`, `defaultConfig.testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"`).
  - [ ] Test: starting `MediaPlaybackService` from a test context puts it in foreground with a posted notification (assert `NotificationManager.activeNotifications` contains `NOTIFICATION_ID` / the service's `isForeground` path) and creates an active `MediaSessionCompat`.
  - [ ] Test: transport commands (play/pause/skip via the session callbacks or action pending intents) land in `MixerController` state — assert the projected `MixerState` transition (build a real controller with the instrumented composition-root deps, attach via `MediaSessionHolder`, dispatch, assert `controller.state.value` changes).
  - [ ] Test: service restart with a live controller re-attaches (stop → restart service, controller unchanged → session rebuilt, notification reposted).
  - [ ] Optionally run one test with `POST_NOTIFICATIONS` denied on 33+ (grant/deny toggle) asserting playback still proceeds — if unreliable on the emulator, record it as a manual check instead of a flaky test.
  - [ ] Run the full regression suite (see Testing Approach). Manual: background/standby smoke on the emulator — start playback, Home, lock screen, verify audio path keeps advancing; `adb shell am force-stop` then relaunch — verify restore.

## Dev Notes

### Story 4.0 / 4.1 Provenance (Already Built — do not rebuild)

- **`MediaPlaybackService`** (`composeApp/src/androidMain/.../MediaPlaybackService.kt`) already: extends `android.app.Service` (NOT Media3 — deliberate, documented deviation: avoids the 80+ method Media3 `Player` interface; `MediaSessionCompat` projects metadata/state), creates `MediaSessionCompat`, posts a MediaStyle notification (channel `IMPORTANCE_LOW`, `setOngoing(true)`), runs a state collector over `MixerController.state` → `MediaSessionProjection.project()` → `setMetadata`/`setPlaybackState` + `updateNotification`, routes `ACTION_PLAY/PAUSE/NEXT/PREV` via `PendingIntent` → `onStartCommand` → `controller.transportControls` → `SessionCallback` → `controller.onPlayPause/onSkip/onStop`, returns `START_STICKY`, saves the session in `onTaskRemoved` (Story 4.1).
- **`MediaSessionHolder`** — process-scoped `MixerController` ref, attached from `MainActivity` composition (`MediaSessionHolder.attach(...)`), read by the service. This is the resurrection seam for Task 3.
- **`AndroidManifest.xml`** (androidMain) already declares all three permissions + `<service android:foregroundServiceType="mediaPlayback">` with `android.media.browse.AUDIO_BROWSABLE` (Story 4.0). EXCEPTION bait: the manifest is correct; the missing piece is passing the type in `startForeground` (Task 1) — the manifest-only declaration no longer satisfies targetSdk 34+.
- **Story 4.1** delivered `MixerController.saveSession()` / `restoreSession()` (epoch re-anchor), `SessionStore` (Android = `Context.filesDir/session.json`), `AndroidSessionPersistence`, the D2 periodic save (≤~5 s while playing), and the `savedInstanceState == null` / `restoredOnce` restore gates. Task 3's process-kill path rests entirely on these.

### Architecture References

- **AD-17**: AA/media projection is a pure projection of the same `MixerState` through the same command pipeline — no second engine/state. The media notification is the same projection UI; every action must reach `MixerController` (this story) and every behavior must be shared with the phone path.
- **AD-24**: FGS type `mediaPlayback`; `FOREGROUND_SERVICE_MEDIA_PLAYBACK` (API 34+); `POST_NOTIFICATIONS` (API 33+); `minSdk 23`. Explicit type in `startForeground` is required for targetSdk 34+.
- **AD-3**: User input + automation both flow through the command pipeline; this service is an input source, not a state owner.
- **AD-5** (via Story 4.1): session = `MixerState` + epoch progress; kill/restore must resume at the same musical point.

### Research Findings (2026-08, targetSdk 36)

- **No `mediaPlayback` FGS runtime timeout.** Android 15/16 time-based FGS limits apply ONLY to `dataSync` + `mediaProcessing` (6 h/24 h) and `shortService` (~3 min). A continuously playing `mediaPlayback` FGS is NOT bounded by time — the auto-DJ can run indefinitely in background without a timeout crash. Do NOT add `onTimeout` handling (it does not exist for this type on any API ≤ 36).
- **`ServiceCompat.startForeground(service, id, notification, foregroundServiceType)`** (androidx-core ≥1.12) is the required pattern for targetSdk 34+: passing the type (a bitwise union of the manifest-declared types) is mandatory; passing `0` on 34+ throws `InvalidForegroundServiceTypeException`. Gate: type param `0` on API < Q.
- **`POST_NOTIFICATIONS`** is a runtime permission on 33+. Denied → notification hidden but the FGS + audio still run; granting later shows it. The app may start the FGS without the grant (the system simply does not show the notification); do not couple the two.
- **Media3 `MediaSessionService`** auto-leaves foreground after ~10 min paused — NOT applicable to this compat-based service; this story deliberately does not migrate to Media3 (Story 4.0 decision; revisit only if Story 4.3's Android-Auto experimentation requires it).
- **`BOOT_COMPLETED` receivers cannot launch `mediaPlayback` FGS on 35+** — not used; no boot-broadcast scope here.
- **`ForegroundServiceDidNotStartInTimeException`**: after `startForegroundService`, the service must call `startForeground`(Compat) — this service does so immediately in `createSession()`; do not move it behind a coroutine delay.

### Known Brushes / Risks

- `MediaSessionHolder.detach()` runs in `MediaPlaybackService.onDestroy()` AND `MainActivity.onDestroy()` — on a Task-3 service-only restart the controller may be momentarily null even though the activity is still alive and composed. Ensure the attach is re-issued by any live composition (it is — `remember { MediaSessionHolder.attach(...) }` re-runs on recreation) and that the service handles the brief-null window without crashing.
- The state collector re-subscribes on every `createSession()`; cancel the old job first (already does via `stateCollectorJob?.cancel()` on the successor) — keep that behavior.
- `session.setPlaybackState`/`setMetadata` are called on every state emission; `updateNotification` rebuilds the notification on each tick. This is existing behavior — keep, but be alert if the notification churns (rate-limit only if soak shows jank).
- Time in the notification: `MediaSessionProjection.durationMs/positionMs` come from `DeckState`; the projection has no `artist` field (Story 4.0 note) — notification artist is `""` for now; acceptable MVP, do not invent an artist source.

### Existing Files to Read Before Modifying

- `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MediaPlaybackService.kt` — the service to patch (Tasks 1, 3, 4)
- `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MediaSessionHolder.kt` — controller seam (Task 3)
- `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt` — permission request (Task 2) + service-start + restore gate (Task 3 relaunch)
- `composeApp/src/androidMain/AndroidManifest.xml` — verify-only (Task 1)
- `composeApp/build.gradle.kts` + `gradle/libs.versions.toml` — androidInstrumentedTest wiring (Task 5; mirror `platformAudio/build.gradle.kts` lines 23–75)
- `sharedCore/src/commonMain/.../core/MediaSessionProjection.kt` — projection consumed by the notification
- `sharedCore/src/jvmAndAndroidMain/.../core/MixerController.kt` — `saveSession()`/`restoreSession()`/periodic save (Task 3 relies on these; do NOT re-implement)

### File Structure

- UPDATE: `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MediaPlaybackService.kt` — ServiceCompat type, createSession null-wait, relaunch-on-null-controller path
- UPDATE: `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt` — POST_NOTIFICATIONS request, `EXTRA_RELAUNCH_FROM_SERVICE` handling
- UPDATE: `composeApp/src/androidMain/AndroidManifest.xml` — verify only (permissions/service type already present)
- UPDATE: `composeApp/build.gradle.kts` + `gradle/libs.versions.toml` — androidInstrumentedTest deps + runner
- NEW: `composeApp/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/app/MediaPlaybackServiceInstrumentedTest.kt`
- (no sharedCore / commonMain / platformAudio / desktop changes expected)

### Testing Approach

- Instrumented (`AVD ocbp_fold`, `:composeApp:connectedDebugAndroidTest`): FGS-with-notification, transport→controller dispatch, service-recreate re-attach; POST_NOTIFICATIONS-denied path manual-or-tested per above.
- Unit: nothing new expected in sharedCore (projection/transport logic already tested); if a small pure helper (e.g. "should request notification permission") is extracted, unit-test it in `jvmTest`/`androidUnitTest` rather than only instrumented.
- Manual script (record in Completion Notes):
  1. Play a track → Home → lock screen → wait 30 s → verify audio path advances (state collector positionMs increases, no dead air log) → unlock → notification intact.
  2. Play → swipe away from Recents (onTaskRemoved save) → relaunch → session restores (Story 4.1 evidence).
  3. Play → `adb shell am force-stop` → relaunch → restore from periodic save.
  4. Service-only kill with live process: `adb shell am stop-service` then start the activity again → session re-attaches.
- Regression (must stay green): `:sharedCore:jvmTest`, `:composeApp:desktopTest`, `:composeApp:assembleDebug`, `:composeApp:connectedDebugAndroidTest`, and the `platformAudio` suite is untouched (verify-by-not-touching).
- Environment (Windows): `$env:JAVA_HOME = "$env:USERPROFILE\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"` then `.\gradlew.bat ...`; if the Gradle daemon OOMs on `assembleDebug`, pass `-Dorg.gradle.jvmargs=-Xmx4g` as the FINAL argument — PowerShell must NOT precede it (it becomes a task token, error "Task not found"). Redirect Gradle output with `Out-File` when reading logs (piping to `Select-String` triggers a PowerShell `ChildProcess.kill` error).

### Previous Story Intelligence (Stories 4.0, 4.1)

- **4.0** discovered Android-Auto-style projection is deceptively heavy — the compat-layer route (`MediaSessionCompat` + `MediaSessionProjection` extracted to sharedCore for testability) was chosen over Media3 precisely to keep the 80+ method MediaAPI out of MVP. Do not "fix" this back into Media3 here.
- **4.1** established: session save/restore lives in `MixerController`; a no-throw `SessionStore.save`; the source of truth for "did a session exist" is `sessionStore.load() != null`; restore is idempotent (`restoredOnce`) and gated to cold open (`savedInstanceState == null`). Reuse all of it — never reach around it for Task 3.
- Review discipline from 4.1 (carry forward): no new public API without a test behind it; a review finding that names a file:line must be verifiable by diff; never mark a checkbox with a claim you did not run.

### Chunking Note

Story is Android-only but touches the process-lifetime seam (service ↔ activity ↔ controller). Keep the work in three chunks: (1) FGS type + permission (Tasks 1–2, small, mechanical), (2) notification verification + transport (Task 4, verify-heavy, low code), (3) resilience (Task 3, the decision-bearing chunk) → then instrumented tests + regression (Task 5). Do NOT redesign the command pipeline, the service's compat architecture, or the session contract.

## Dev Agent Record

### Agent Model Used

opencode/big-pickle (bmad-create-story)

### Debug Log References

(none yet — implementation session)

### Completion Notes List

- Story created ready-for-dev (2026-08-27) by bmad-create-story for Story 4.2. All ACs mapped to concrete tasks against the actual Story 4.0/4.1 code; research incorporated (no mediaPlayback timeout; ServiceCompat type required for targetSdk 34+; POST_NOTIFICATIONS never blocks FGS).

### File List

- NEW: `_bmad-output/implementation-artifacts/4-2-media-foreground-service-background-continuity.md` (this story)

## Change Log

- 2026-08-27 — Story created (ready-for-dev).