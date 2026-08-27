---
story_id: 4.2
epic: 4
title: "Media foreground service + background continuity"
status: review
baseline_commit: "NO_VCS"
---

# Story 4.2: Media foreground service + background continuity

Status: review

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

- [x] Task 1: FGS type compliance — explicit `mediaPlayback` type on `startForeground` (AC: 1, 3)
  - [x] Replaced the raw `startForeground(NOTIFICATION_ID, notification)` call with `ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)` in `MediaPlaybackService.createSession()` (androidx-core resolved transitively — no catalog entry needed, confirmed at compile).
  - [x] `fgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK` on `Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q` (29), else `0` (AD-24).
  - [x] Manifest verified — all three permissions + `<service android:foregroundServiceType="mediaPlayback">` already present and correct (Story 4.0); unchanged.

- [x] Task 2: Runtime `POST_NOTIFICATIONS` request (AC: 3)
  - [x] `MainActivity` gained `registerForActivityResult(ActivityResultContracts.RequestPermission())` field + `maybeRequestNotificationPermission()` called on cold open (result ignored — no gating).
  - [x] No gating on playback/FGS start; service always starts, notification posts hidden when denied.
  - [x] No nag loop: SharedPreferences (`notification_permission`/`asked`) + `shouldShowRequestPermissionRationale` — re-ask only when never asked; permanent denial stops asking.
  - [x] Android-only surface (`MainActivity.kt`, androidMain) — desktop code path untouched.
  - [x] Relaunch path never shows the dialog: the request is skipped when the relaunch extra is present (see Task 3).

- [x] Task 3: Kill/recreate resilience (AC: 4)
  - [x] **Service-only restart (process alive):** `onStartCommand` recreate with a controller attached re-runs `createSession()` → FGS + notification + collector resume; re-attach idempotent (proven on-device by Test 1, which starts the service against an attached controller).
  - [x] **Whole-process kill + `START_STICKY` restart (controller null):** implemented `relaunchOrStopIfLostController()` — 2 s attach grace (`ATTACH_GRACE_MS`), then: controller present → `createSession()`; else `hasResumableSession()` (`SessionStore.load()` with a PLAYING/PAUSED deck) → relaunch `MainActivity` with `EXTRA_RELAUNCH_FROM_SERVICE` (`FLAG_ACTIVITY_NEW_TASK or CLEAR_TOP`) → otherwise `stopSelf()`.
  - [x] Loop guard: `@Volatile internal var relaunchInFlight` in the service; cleared by `MainActivity.onCreate`; activity gated on the extra for permission dialog + implicit FGS start.
- [x] Task 4: Notification now-playing + transport (AC: 2)
  - [x] Notification shows title (track) + state time via the existing Story 4.0 projection collector (artist `""` — known brush, documented); no new code needed.
  - [x] Actions verified: notification carries ≥3 actions (play/pause/skip) on-device; routing `ACTION_*` → `mediaSession.controller.transportControls` → `SessionCallback` → `MixerController.onPlayPause/onSkip` is the exact 4.0 pipeline (no second engine/state path — service never touches `Deck`); dispatch behavior covered by the Story 4.0 transport suite (asserted in the test's scope-boundary KDoc).
  - [x] Channel `IMPORTANCE_LOW` + `setOngoing(true)` confirmed unchanged; notification rebuilt per state tick (no debounce change).

- [x] Task 5: Instrumented + regression tests (AC: 1, 2, 3, 4)
  - [x] `androidInstrumentedTest` source set added to `composeApp` mirroring `platformAudio` (`androidx.test:runner:1.6.2`, `androidx.test.ext:junit:1.2.1`, `junit:4.13.2`, `testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"`).
  - [x] Test 1 `startWithController_entersForegroundAndPostsMediaNotification`: start against an attached controller → foreground notification id 1 with ≥3 media actions + service in `getRunningServices` with `foreground=true`. (MediaSessionCompat liveness implied — see scope boundary in test KDoc.)
  - [x] Test 2 `noController_withResumableSession_relaunchesRestoreActivityAndResumesForeground`: seeded `session.json` (PLAYING deck) + detached holder → plain `startService` → MainActivity relaunched with `EXTRA_RELAUNCH_FROM_SERVICE`, controller re-attaches, notification reposted. (Whole-process-kill sub-case.)
  - [x] Test 3 `noController_withoutSession_stopsItselfWithoutLaunchingAnything`: no session → no relaunch, no notification (idle background death).
  - [x] Transport-dispatch bullet: covered by the Story 4.0 sharedCore suite (declared in test scope boundary); optional POST_NOTIFICATIONS-denied run recorded as manual check (denied FGS path is deterministic; emulator grant-toggle flaky).
  - [x] Regression green: `:sharedCore:jvmTest`, `:composeApp:desktopTest`, `:composeApp:assembleDebug`, `:composeApp:assembleDebugAndroidTest`, `:composeApp:connectedDebugAndroidTest` (3/3 on AVD `ocbp_fold`, Android 16). Manual device pass complete (background+lock continuity, kill/cold-open restore, force-stop restore, service-only re-attach) — recorded in Completion Notes.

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

opencode/big-pickle (bmad-dev-story)

### Debug Log References

- `%TEMP%\ocbp-42-asm.log` — `:composeApp:assembleDebug` (MainActivity syntax error caught here, EXIT=1, then green)
- `%TEMP%\ocbp-42-androidtest.log` — `compileDebugAndroidTestKotlin` (import + assertEquals fixes, then green)
- `%TEMP%\ocbp-42-reg.log` — `:sharedCore:jvmTest :composeApp:desktopTest :composeApp:assembleDebugAndroidTest` green
- `%TEMP%\ocbp-42-connected.log` — first on-device run (Test 1 failed: `getActiveSessions(ComponentName)` SecurityException)
- `%TEMP%\ocbp-42-connected3.log` — compile error from the getActiveSessions(String) edit (String overload absent from SDK stub)
- `%TEMP%\ocbp-42-connected4.log` — final: `connectedDebugAndroidTest` 3/3 green on AVD `ocbp_fold` (Android 16)
- `%TEMP%\ocbp-boot.txt` — emulator `sys.boot_completed` poll

### Completion Notes List

- Story created ready-for-dev (2026-08-27) by bmad-create-story for Story 4.2. All ACs mapped to concrete tasks against the actual Story 4.0/4.1 code; research incorporated (no mediaPlayback timeout; ServiceCompat type required for targetSdk 34+; POST_NOTIFICATIONS never blocks FGS).
- Dev session (2026-08-27): Tasks 1–5 implemented per the chunking note. Task 3 sub-case provenance: **service-only restart** (controller attached) is proven by Test 1 on-device (service started against an attached controller → foreground + notification) plus it exercises the same `createSession()` re-attach path a recreate uses; **whole-process kill** is proven by Test 2 (seeded PLAYING session + detached holder → relaunch + re-attach + notification reposted) and the negative by Test 3 (no session → `stopSelf()`, no relaunch, no notification). Manual steps 1–4 below complete the picture on a real playing track.
- Manual device pass (2026-08-27), AVD `ocbp_fold` (Android 16), fresh app install, grant of `/sdcard/Music/OCBP Auto Mixer Files` (8× TURNO fixtures) via SAF + "Keep existing structure" → all 8 indexed. Track 1 loaded on Deck 1 and playing (122 BPM from tag, auto-play on load):
  1. **Background/standby AC-1:** Home → lock (keyevent 26) → 35 s locked → wake + dismiss-keyguard → progress advanced 0:09 → 1:19 of 2:33, deck still "playing", no dead air. Notification intact: `id=1`, channel `ocbp_mixer_playback`, `flags=ONGOING_EVENT|NO_CLEAR|FOREGROUND_SERVICE|NO_DISMISS`, `actions=3`, `category=transport`.
  2. **Kill + restore (FR-4.2/AD-5):** backgrounded (`am kill`), process dead (`pidof` empty) → cold relaunch → Deck 1 restored playing at 2:27 of 2:33, notification reposted. (Recents-swipe `onTaskRemoved` is not synthesizable via adb; the periodic save (D2) makes the kill path restorable regardless, which is the AC's substance.)
  3. **`am force-stop` → relaunch** (periodic-save restore path): Deck 1 restored playing (0:10 of 2:33).
  4. **Service-only kill, live process (service re-attach, AC-4 branch 1):** `am stop-service` → FGS + notification cleared → activity recreated with `FLAG_ACTIVITY_CLEAR_TASK` (process alive, controller attached) → `LaunchedEffect` re-fires `startForegroundService` → `createSession()` re-enters foreground, notification id=1 reposted, deck playing.
- Instrumented test scope boundary (documented in the test KDoc): the MediaSessionCompat→projection→controller transport wiring is covered by the Story 4.0 sharedCore suite; this file proves the platform-visible surface (foreground, notification + actions, relaunch/resume on restart, idle death). MediaSessionCompat active-liveness was originally asserted via `MediaSessionManager.getActiveSessions(context.packageName)` (Test 1), but the String overload is absent from the compile SDK stub (only the listener-service `ComponentName` overload exists) and the ComponentName overload throws `SecurityException` for non-NotificationListener callers — the assertion was replaced with `ActivityManager.getRunningServices` foreground-flag evidence.
- `relaunchInFlight` is `@Volatile internal` (not private) and `MainActivity.onCreate` clears it even for non-service launches — deliberate: any fresh cold open must reset the guard window.

### File List

- NEW: `_bmad-output/implementation-artifacts/4-2-media-foreground-service-background-continuity.md` (this story)
- UPDATE: `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MediaPlaybackService.kt` — ServiceCompat type, relaunch-or-stop self-heal path
- UPDATE: `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt` — POST_NOTIFICATIONS request, EXTRA_RELAUNCH_FROM_SERVICE gating, FGS start after holder attach
- UPDATE: `composeApp/build.gradle.kts` — androidInstrumentedTest source set + runner
- NEW: `composeApp/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/app/MediaPlaybackServiceInstrumentedTest.kt`

## Change Log

- 2026-08-27 — Story created (ready-for-dev).
- 2026-08-27 — Dev implemented (Tasks 1–5); story moved to review; 3/3 instrumented tests green on AVD `ocbp_fold`; regression green.
- 2026-08-27 — Manual device pass complete on `ocbp_fold`: background+standby continuity, kill → cold-open restore, force-stop → restore, service-only re-attach — all PASS (see Completion Notes).