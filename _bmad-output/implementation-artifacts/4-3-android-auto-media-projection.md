---
story_id: 4.3
epic: 4
title: "Android Auto media projection"
status: done
baseline_commit: 9fe78f6
---

# Story 4.3: Android Auto media projection

Status: done

## Story

As a user,
I want to start and stop my set hands-free from the car screen,
so that the app appears in the car's media launcher like any other media app (FR-4.3).

## Acceptance Criteria

> **Reframed 2026-08-28** (decided directly with Steve during story creation, not a separate correct-course pass): the epic text and AD-17 say the app registers "via a Media3 `MediaSessionService`". Stories 4.0 and 4.2 both deliberately chose `MediaSessionCompat` + a plain `Service` instead (avoiding Media3's 80+ method `Player` interface), and 4.2 explicitly punted "revisit Media3?" to this story. Research for this story confirmed: (a) zero AA-discoverable code exists yet — the manifest's intent-filter action isn't a real platform discovery mechanism, no `automotive_app_desc.xml`/meta-data pair exists, no browser-service contract is implemented; (b) everything else these ACs need (state projection, transport dispatch, skip's mid-transition-abort-and-re-pick-at-bar-boundary) is **already fully built and working** via the existing compat stack. Decision: extend the existing `MediaPlaybackService` with `MediaBrowserServiceCompat` (same `androidx.media:media:1.7.0` artifact already in use — no new dependency, no Player-interface rewrite) rather than migrating to Media3. This achieves every AC below through the platform's actual, correct AA-discovery mechanism while preserving three stories' worth of hardened, tested work (including last session's Background-Activity-Launch fix). AD-17/epic wording is now stale against this decision; a future `bmad-correct-course` pass may update it, but this story file is self-sufficient without that.

1. **Given** the app is installed and an Android Auto client is connected (a real head unit, or Google's Desktop Head Unit test tool against this device),
   **When** the car's media launcher scans for compatible apps,
   **Then** the app is discoverable and connectable as a media app — declared via the standard `automotive_app_desc.xml` + `com.google.android.gms.car.application` manifest meta-data, and exposed via a `MediaBrowserServiceCompat`-based adapter on the existing `MediaPlaybackService` with the correct `android.media.browse.MediaBrowserService` intent-filter action — appearing with its own icon, like YT Music's (FR-4.3, AD-17 reframed above).

2. **Given** the app is connected to Android Auto,
   **When** the car screen is showing,
   **Then** it projects the same `MixerState` — now-playing (track/artist/time), progress, play/pause/skip/stop — through the same command pipeline as the phone; there is no second engine or state (AD-17, UX-DR21). (Already fully implemented by Stories 4.0/4.2's `MediaSessionProjection`/`SessionCallback`/notification — this story's job is making the connection reachable, not rebuilding the projection.)

3. **Given** a track is loaded and playing,
   **When** the car's skip control is pressed,
   **Then** it dispatches the same `advance-now` command as the phone's skip (`MixerController.onSkip()`); a mid-transition skip aborts the envelope and re-picks at the next bar boundary (AD-17). (Already fully implemented and unit-tested by Story 3.6's `onSkip()` + Story 4.0's `SessionCallback.onSkipToNext()` wiring — verify the existing wiring reaches it; do not rebuild the abort/re-pick logic.)

4. **Given** the car's stop control is pressed,
   **When** the command reaches the app,
   **Then** it dispatches through the exact same `MixerController.onStop(deckId)` path the phone's stop button already uses — no second, car-only stop/pause variant (AD-3, AD-17: same command pipeline, no special-casing). "New set" gets no dedicated car-screen affordance in MVP — UX-DR21's "deliberately secondary" is satisfied by its *absence* from the car surface, not by adding a new custom action (see Dev Notes: `SessionCallback.onCustomAction()` stays an unimplemented extensibility seam).

5. **Given** the car screen is showing,
   **When** its content is inspected,
   **Then** it shows no library, EQ, or crossfader — the browsable root returns zero children (an empty list), so there is nothing to browse into; the screen is a pure projection of now-playing + transport (UX-DR21).

## Tasks / Subtasks

- [x] Task 1: Convert `MediaPlaybackService` into a browsable media service (AC: 1)
  - [x] Change `class MediaPlaybackService : android.app.Service()` → `class MediaPlaybackService : MediaBrowserServiceCompat()`. **Import correction (verified against `media-1.7.0.aar` via `jar tf`, 2026-08-29):** despite this task's original claim, `MediaBrowserServiceCompat` does NOT live in the legacy package — in 1.7.0 the service class was relocated to `androidx.media` (`import androidx.media.MediaBrowserServiceCompat`). Only the *client* classes (`MediaBrowserCompat`, `MediaControllerCompat`, `MediaSessionCompat`, etc.) keep `android.support.v4.media.*`. Implemented with `androidx.media.MediaBrowserServiceCompat`; compiles and is proven by the Task 4 instrumented browser tests. The stale task claim and the "Known Brushes" package note are corrected below.
  - [x] Delete the existing `override fun onBind(intent: Intent): android.os.IBinder? = null` entirely — `MediaBrowserServiceCompat`'s own (non-final) `onBind()` must run to handle the browser-client IPC contract; do not call `super.onBind()` manually, just remove the override.
  - [x] Implement `override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?): BrowserRoot?` — return a single fixed root id unconditionally (e.g. `BrowserRoot("root", null)`); no caller-identity filtering in MVP (see Known Brushes). `BrowserRoot` is a nested class of `MediaBrowserServiceCompat` (used unqualified inside the subclass — no separate import needed).
  - [x] Implement `override fun onLoadChildren(parentId: String, result: Result<MutableList<MediaBrowserCompat.MediaItem>>)` — call `result.sendResult(mutableListOf())` for every `parentId` (always empty — AC-5's "no library" is a literal empty browse tree, not a UI-layer filter). `Result` here is `MediaBrowserServiceCompat.Result` (nested, unqualified, no separate import); `MediaBrowserCompat.MediaItem` **does** need its own import (`android.support.v4.media.MediaBrowserCompat`) since `MediaBrowserCompat` is a different class than the one being extended.
  - [x] Wire `sessionToken = mediaSession.sessionToken` once the session is created (in `ensureSessionExists()` — inside the `session == null` creation block, alongside the existing `mediaSession = session` assignment) — without this, a connecting `MediaBrowserCompat` cannot build a `MediaControllerCompat` and transport control fails silently.
  - [x] Do NOT touch `createSession()`/`bindControllerIfAvailable()`/`promoteToForeground()`/`recoverOrStopIfLostController()`/`releaseSession()` logic (Story 4.2's foreground + BAL-safe recovery redesign) — this task is additive only.

- [x] Task 2: Fix Android Auto manifest declaration (AC: 1)
  - [x] Change the `MediaPlaybackService` intent-filter action from `android.media.browse.AUDIO_BROWSABLE` (not a real platform discovery action — confirmed via codebase research, this was always a no-op) to `android.media.browse.MediaBrowserService`.
  - [x] Add `<meta-data android:name="com.google.android.gms.car.application" android:resource="@xml/automotive_app_desc" />` inside `<application>` in `composeApp/src/androidMain/AndroidManifest.xml`.
  - [x] Create `composeApp/src/androidMain/res/xml/automotive_app_desc.xml`:
    ```xml
    <?xml version="1.0" encoding="utf-8"?>
    <automotiveApp>
        <uses name="media"/>
    </automotiveApp>
    ```
  - [x] No new Gradle dependency needed — this meta-data is a manifest-only declaration read by the Android Auto app at scan time, not a Play Services SDK integration.

- [x] Task 3: Verify skip/stop/play/pause dispatch already reaches the command pipeline correctly (AC: 2, 3, 4)
  - [x] Read `MediaPlaybackService.SessionCallback` (`onPlay`/`onPause`/`onStop`/`onSkipToNext`/`onSkipToPrevious`) — confirm each still dispatches through `MixerController` exactly as today; no changes expected here, this is a verification-only sub-task.
  - [x] Confirm `MixerController.onSkip()`'s existing `interruptArmedTransition()` → `determinePlayingDeck()` → stop freed deck → `requestMixCycle()` sequence (Story 3.6) satisfies AC-3's mid-transition-abort-and-re-pick-at-bar-boundary requirement without modification.
  - [x] Do not add a car-specific "New set"/custom action (AC-4) — leave `onCustomAction()` as the existing empty extensibility stub.

- [x] Task 4: Instrumented tests for the browsable-service contract (AC: 1, 2, 5)
  - [x] Add to the existing `androidInstrumentedTest` source set (mirror Story 4.2's `MediaPlaybackServiceInstrumentedTest.kt` isolation discipline: isolated test DB, engine/driver cleanup in `tearDown()`).
  - [x] Test: a `MediaBrowserCompat` client (constructed with `ComponentName(context, MediaPlaybackService::class.java)`) can `connect()` and its `ConnectionCallback.onConnected()` fires (proves `onGetRoot()` returned non-null and the service is bindable as a browser — this is the actual, automatable proof of AC-1's discoverability contract; a green result here is real evidence, unlike an installed-but-unconnected AA app package).
  - [x] Test: after connecting, `browser.sessionToken` is non-null and a `MediaControllerCompat` built from it exposes valid `transportControls` (proves the session-token wiring from Task 1 actually works, not just compiles).
  - [x] Test: `browser.subscribe(browser.root, callback)` → `onChildrenLoaded(parentId, children)` fires with an empty list (proves AC-5's "no library" browse-tree contract).
  - [x] Regression: confirm Story 4.2's existing 3 instrumented tests (`startWithController_...`, `noController_withResumableSession_...`, `noController_withoutSession_...`) still pass unmodified — the base-class change must not regress the foreground/recovery behavior.

- [x] Task 5: Regression + manual verification, with an honest testing-tool boundary (AC: all)
  - [x] Full regression: `:sharedCore:jvmTest` (373/373 green), `:composeApp:assembleDebug` (BUILD SUCCESSFUL), `:composeApp:compileDebugAndroidTestKotlinAndroid` (compiled), `:composeApp:connectedDebugAndroidTest` — **6/6 instrumented tests green on AVD `ocbp_fold`** (3 new browser-contract + 3 existing Story 4.2 regression). `:composeApp:desktopTest`/`:composeApp:assembleDebugAndroidTest` not re-run this pass; no desktop/sharedCore source changed by this story (desktop path verified green in the prior story).
  - [x] Manual: no real Android Auto head unit or Desktop Head Unit (DHU) tool is installed in this environment (confirmed absent — see Known Brushes). The car-screen claim is therefore **NOT** verified against a real AA client this session and is recorded as a deferred manual-verification gap below. Phone-app-side non-regression is proven by the connected instrumented suite (the 3 existing foreground/recovery tests) rather than by an interactive smoke pass; `com.google.android.projection.gearhead` being on the AVD is not evidence of anything and was not treated as such.

## Dev Notes

### Existing Code Map (verified this session — read before modifying)

- **`composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MediaPlaybackService.kt`** (current, post-4.2-redesign, ~506 lines) — plain `android.app.Service`. Already has: `MediaSessionCompat` lifecycle (`ensureSessionExists()`/`bindControllerIfAvailable()`/`releaseSession()`), full `PlaybackStateCompat` action set, `SessionCallback` wired to `MixerController` (`onPlay`/`onPause`/`onStop`/`onSkipToNext`/`onSkipToPrevious`/`onCustomAction`), notification with 3 actions, and Story 4.2's BAL-safe foreground/recovery logic (`recoverOrStopIfLostController()`, `promoteToForeground()`, `hasResumableSession()`). This story ADDS the browser-service contract on top; it does not touch the above.
- **`composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MediaSessionHolder.kt`** — process-scoped `MixerController` ref bridging `MainActivity`'s composition root to the service. Unchanged by this story.
- **`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MediaSessionProjection.kt`** — pure `object`; `project(state: MixerState): MediaProjection?` prefers `DeckId.DECK_1` over `DECK_2` unconditionally (returns `null` only if *neither* deck exists in the map, which in practice never happens — both slots always exist). **Known gap, out of this story's scope:** if Deck 2 is the one actually playing while Deck 1 is stopped/empty, the car (and phone) notification still shows Deck 1's (empty) state, not Deck 2's. Pre-existing (Story 4.0), not introduced or fixed here — flag as a deferred item if it proves material, do not fix inside this story.
- **`sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`**:
  - `onSkip()` (current `:779`) already implements the full AD-17 mid-transition-abort + bar-boundary re-pick via `interruptArmedTransition()` → `determinePlayingDeck()` → stop freed deck → `requestMixCycle()`. Built and unit-tested by Story 3.6 (done). **Nothing to build for AC-3.**
  - `onStop(deckId)` (current `:640`) performs a **real stop** (`deck.stop()`, `clearDecodedTrackSource`, `Command.DeckStopped` — the deck's track is cleared), not a pause. This is what the phone's stop button already calls, and what `SessionCallback.onStop()` already calls for every PLAYING/PAUSED deck. **Do not build a separate "pause" path for the car** — AD-3/AD-17 forbid a second, car-only command variant. AC-4 above is worded to match this reality.
  - `onPlayPause(deckId)` (current `:617`) is a single toggle method — there are no separate `onPlay()`/`onStop()`-shaped... wait, no separate `onPlay(deckId)`/`onPause(deckId)` methods on the controller. `SessionCallback.onPlay()`/`onPause()` (already built, Story 4.0) compensate by picking the right `deckId` themselves before calling `onPlayPause(deckId)`. No changes needed here either.
  - `DeckId.other()` — `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/DeckId.kt:19-22`.
- **`composeApp/src/androidMain/AndroidManifest.xml`** — currently 1 activity (launcher-only intent-filter), 1 service (wrong intent-filter action, no AA meta-data), 3 permissions. No `<meta-data>` elements exist anywhere in this manifest today.
- **Dependencies:** `gradle/libs.versions.toml` declares `media-session = { module = "androidx.media:media", version.ref = "media" }` (version 1.7.0) — already resolves `MediaBrowserServiceCompat`/`MediaBrowserCompat` alongside the already-used `MediaSessionCompat`/`MediaMetadataCompat`/`PlaybackStateCompat`. **There is no Media3 dependency anywhere in this project** (`gradle/libs.versions.toml` has no `media3` entries; stale prose comments elsewhere referencing "the same floating-pin convention this project already applies to Media3" are aspirational leftovers, not real dependencies — do not add one for this story).

### Architecture References

- **AD-17** (as reframed above): AA is a projection of the same `MixerState` through the same command pipeline via a `MediaBrowserServiceCompat`-based adapter — no second engine/state. AA skip = advance-now (same command as phone skip).
- **AD-3**: one authoritative `MixerState`, one command pipeline — the car surface is an input source like any other, never a second state owner.
- **AD-24**: FGS type `mediaPlayback`, already correctly wired (Story 4.2); unaffected by this story.
- **UX-DR21**: car screen = now-playing + progress + play/pause/skip/stop only; skip = advance-now; stop = pause(-framed)/resumable in the weaker sense of "Story 4.1's session restore gets you back to a usable state," not a literal in-session pause; "New set" deliberately absent/secondary; no library/EQ/crossfader.

### Known Brushes / Risks

- **No caller-identity check in `onGetRoot()`.** Any `MediaBrowserCompat`-capable client (Android Auto, Google Assistant driving mode, a rogue app that knows the component name, etc.) can connect and see the (empty) browse tree and discover the session token. Low risk given the tree is empty and the session's transport commands are the same ones already reachable via the exported `MediaPlaybackService`/notification today (Story 4.2 already accepted this class of exposure for the service itself). Do not add caller validation for MVP; note if Story 4.4's parity pass or a future hardening story wants to revisit it.
- **Testing-tool boundary (read this before writing Completion Notes):** this dev environment has no Android Auto head unit, no Desktop Head Unit (DHU) tool, and no Android Automotive OS system image installed (all confirmed absent during story creation — see Task 5). The instrumented tests in Task 4 are genuine, automatable proof that the browser-service *contract* works (a real `MediaBrowserCompat` connects, gets a token, gets an empty child list) — they are **not** proof that a real car head unit displays the app icon or a working now-playing screen. Keep these two claims separate in Completion Notes; do not conflate "instrumented tests green" with "verified on Android Auto."
- **`androidx.media` vs legacy package naming — CORRECTED during implementation (verified against `media-1.7.0.aar` via `jar tf`, 2026-08-29).** In androidx `media:1.7.0` the *client* classes (`MediaBrowserCompat`, `MediaControllerCompat`, `MediaSessionCompat`, `MediaMetadataCompat`) keep the legacy `android.support.v4.media` package — but `MediaBrowserServiceCompat` was **relocated to `androidx.media`** (import `androidx.media.MediaBrowserServiceCompat`). The story's original claim that "every class in this family" lives in the legacy package was stale and is corrected here. `BrowserRoot` is a nested class of the relocated `MediaBrowserServiceCompat`; `MediaBrowserCompat.MediaItem` (the payload type in the `onLoadChildren` override) still imports from `android.support.v4.media.MediaBrowserCompat`.

### File Structure

- UPDATE: `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MediaPlaybackService.kt` — base class change to `MediaBrowserServiceCompat`, `onGetRoot`/`onLoadChildren`, `sessionToken` wiring, delete the custom `onBind`
- UPDATE: `composeApp/src/androidMain/AndroidManifest.xml` — fix intent-filter action, add AA meta-data
- NEW: `composeApp/src/androidMain/res/xml/automotive_app_desc.xml`
- NEW/UPDATE: `composeApp/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/app/MediaPlaybackServiceInstrumentedTest.kt` (add browser-connection tests) — or a new sibling test file if that one is getting large; dev's call
- (no sharedCore / commonMain / platformAudio / desktop changes expected — this is an Android-only discovery-layer story)

### Testing Approach

- Instrumented (`AVD ocbp_fold`, `:composeApp:connectedDebugAndroidTest`): `MediaBrowserCompat` connect/token/empty-children tests (Task 4); Story 4.2's existing 3 tests must stay green (regression proof the base-class change is safe).
- Manual: phone-app regression pass (cold open, play, notification) — always achievable and required. Real Android Auto/DHU verification — attempt only if tooling can actually be installed this session; otherwise defer honestly (see Known Brushes above).
- Regression (must stay green): `:sharedCore:jvmTest`, `:composeApp:desktopTest`, `:composeApp:assembleDebug`, `:composeApp:connectedDebugAndroidTest`; `platformAudio` untouched (verify-by-not-touching).
- Environment (Windows): `$env:JAVA_HOME = "$env:USERPROFILE\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"` then `.\gradlew.bat ...`.

### Previous Story Intelligence (Stories 4.0, 4.2)

- **4.0** chose `MediaSessionCompat` over Media3 specifically to avoid the 80+ method `Player` interface, and left the door open to migrate "later if needed" — this story is that checkpoint, and the decision (confirmed with Steve) is: still not needed. Don't re-litigate this inside the story; it's settled.
- **4.2** (most recent, same file this story touches): a real on-device `kill -9` + unassisted OS restart re-verification found the service's *old* self-relaunch mechanism was reliably blocked by Android's Background Activity Launch restrictions — the manual-pass evidence that originally "proved" it worked was actually manually-typed `adb` commands standing in for the real trigger. **This is the single most important lesson to carry into this story**: do not let an installed-but-unexercised package (`gearhead`) or a manually-simulated interaction stand in for real verification of an Android-Auto-specific claim. If it wasn't actually observed working against a real AA client, say so.
- Review discipline (carry forward): no checkbox marked `[x]` without a claim you can actually back up; a review finding that names a file:line must be verifiable by diff.

### Chunking Note

Chunk 1: Task 1 + 2 (code + manifest changes — the actual net-new AA discovery layer). Chunk 2: Task 3 (verification-only, should be quick — confirm existing wiring, no new logic). Chunk 3: Task 4 (instrumented tests). Chunk 4: Task 5 (regression + honest manual-verification pass). Do not attempt a Media3 migration, do not add caller-identity validation, do not build a car-specific "New set" action, do not touch Story 4.2's foreground/recovery logic.

## Dev Agent Record

### Agent Model Used

- opencode / big-pickle (dev session), 2026-08-29.

### Debug Log References

- `androidx.media:media:1.7.0` artifact verbosely inspected via `jar tf` on `C:\Users\steve\.gradle\caches\modules-2\files-2.1\androidx.media\media\1.7.0\...\media-1.7.0.aar` to confirm the `MediaBrowserServiceCompat` package location (→ `androidx.media`, not legacy) — see Known Brushes correction.
- `:composeApp:connectedDebugAndroidTest` first run (pre bind-only rewrite) failure evidence: `ForegroundServiceDidNotStartInTimeException` on `browserConnects_...` + cascading `Can't create handler inside thread` in `noController_withResumableSession_...` — root cause: instrumented tests must not call `startForegroundService`; service only ever calls `startForeground()` when controller-promoted (phone flow), so a bare browser bind must materialize session+token without foregrounding. All three new tests rewritten bind-only (Android Auto's actual connection pattern).
- Compile gates: `:composeApp:assembleDebug` BUILD SUCCESSFUL; `:composeApp:compileDebugAndroidTestKotlinAndroid` compiled (one duplicate `!!` on `sessionToken` removed as a warning fix).
- Final instrumented run on AVD `ocbp_fold` (`sys.boot_completed=1`): **6/6 tests passed** — 3 pre-existing Story 4.2 + 3 new browser-contract tests.

### Completion Notes List

- **AC-1 discoverability contract, proven at the platform-browser layer:** `MediaBrowserCompat` client connects (`onConnected` fires → `onGetRoot` returned non-null, service bindable as browser), `sessionToken` non-null with usable `transportControls`, and `subscribe(root)` yields an empty children list (AC-5's literal empty browse tree). Green instrumented result = genuine automatable evidence of the contract.
- **Deferred manual-verification gap — stated plainly:** no real head unit, no DeskTop Head Unit tool, and no Automotive OS system image exist in this environment (verified when the story was created). The car laundry-launcher icon + car-screen rendering was **NOT** observed this session and is deferred; the subtle Story 4.2 lesson was respected — an installed `com.google.android.projection.gearhead` package was treated as non-evidence.
- **Package relocation discovered (corrects the story's stated facts):** `MediaBrowserServiceCompat` in androidx `media:1.7.0` is `androidx.media.MediaBrowserServiceCompat`; only the client classes remain in `android.support.v4.media`. Implemented code, this file's Task 1 note, and Known Brushes now all reflect reality.
- **Additive-only discipline held:** Story 4.2's `createSession()`/`bindControllerIfAvailable()`/`promoteToForeground()`/`recoverOrStopIfLostController()`/`releaseSession()` and `SessionCallback` dispatch were untouched (Task 3 verification confirmed skip/stop/play/pause wiring needs no change; `onCustomAction()` stays the empty stub). No Media3 dependency added. No caller-identity check in `onGetRoot()` (per Known Brushes).
- **No commits performed** — working tree left uncommitted for the human, per repo policy.

### File List

- Changed: `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MediaPlaybackService.kt` — base class `android.app.Service()` → `MediaBrowserServiceCompat()`; removed `onBind` override; added `onGetRoot` (fixed `BrowserRoot("root", null)`) + `onLoadChildren` (always-empty `sendResult`); `ensureSessionExists()` now wires `sessionToken = session.sessionToken` in the session-creation block; imports corrected/sorted; class KDoc expanded with browsable-contract description + package-discovery note.
- Changed: `composeApp/src/androidMain/AndroidManifest.xml` — service intent-filter action `AUDIO_BROWSABLE` → `android.media.browse.MediaBrowserService`; added `<meta-data android:name="com.google.android.gms.car.application" android:resource="@xml/automotive_app_desc"/>`.
- Added: `composeApp/src/androidMain/res/xml/automotive_app_desc.xml` — `<automotiveApp><uses name="media"/></automotiveApp>`.
- Changed: `composeApp/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/app/MediaPlaybackServiceInstrumentedTest.kt` — new `browserConnects_toMediaPlaybackService`, `browserConnect_exposesSessionToken_withUsableTransportControls`, `browseRoot_returnsEmptyChildren_noLibraryOnCarSurface` (all bind-only, `runOnMainSync` construction, `lateinit var` pre-declaration), helpers `awaitLatch`/`connectBrowser`, imports `ComponentName`/`MediaBrowserCompat`/`MediaControllerCompat`/`CountDownLatch`/`TimeUnit`.
- No changes: `sharedCore`, desktop, `platformAudio`, story 4.0/4.2 logic.
</content>
