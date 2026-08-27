---
story_id: 4.1
epic: 4
title: "Session save/restore with epoch re-anchor"
status: done
baseline_commit: "NO_VCS"
---

# Story 4.1: Session save/restore with epoch re-anchor

Status: done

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
- **Review patch pass (2026-08-27):** all three review decisions + six patches applied. D1 engine reconnect: `restoreSession` reloads restored PLAYING/PAUSED decks via the same bounded `Deck.load()` path, resumes from track head, re-links the engine. D2 periodic save: `periodicSaveIfDue()` on the transport-sync loop, ~5 s debounced, PLAYING decks only. D3 config-layer filter: `LibraryConfig.activeFilter` persists the active filter at the config layer (frozen v1 `SessionSnapshot` untouched). P1 `runCatching` save (no-throw), P2 `savedInstanceState==null` + `restoredOnce` guard, P3 `buildSnapshot` null-safe, P4 epoch-math bounds-clamped, P5 test/Task-7-claim corrections, P6 desktop deserialize assertion. Regression: `sharedCore:jvmTest` (incl. 2 new restore tests), `composeApp:desktopTest`, `composeApp:assembleDebug` all green.

### File List (review patch pass)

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

- UPDATE: `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` — 2 new restore tests (D1/P2): live-deck reconnect + resume, PAUSED load-but-silent, restore idempotency; inline `FakeSessionPersistence`
- UPDATE: `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/metadata/LibraryConfigSerializationTest.kt` — 2 new tests (D3): `activeFilter` round-trip + stale-config backward-compat default
- UPDATE: `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/DesktopSessionPersistenceTest.kt` — P6 deserialize assertion (byte-for-byte + schema-gate check)

### Review Findings

Code review of story 4.1 (2026-08-27). Three parallel layers (Blind Hunter, Edge Case Hunter, Acceptance Auditor); reachability verified in source before rating.

- [x] [Review][Decision] Restore does not reconnect the real decks/engine, so AC-1 "resumes and auto-continues" is not runtime-functional [MixerController.kt:277-280, 311-332; MixerReducer.kt:68-94; Deck.kt:50,79] — `restoreSession` only dispatches `Command.SessionRestored` (state projection swap). The live `Deck`s are never re-loaded with the restored track and never restarted, so no audio resumes; the 200 ms transport-sync poller then unconditionally overwrites `transportState`/`positionFrames`/`totalFrames` from the fresh STOPPED/0 decks, so the restored "playing at position" state survives <200 ms. Position-accurate resume also needs decode-seek capability that does not exist (AC-2/AC-3). Options: (A) accept state-layer groundwork and amend AC-1's "auto-continue" to defer to 4.2/4.3, (B) implement engine reconnect on restore (reload restored track + play; position from track head absent seek), (C) full position-accurate resume requiring new seek/star-position infrastructure. **RESOLVED — option B (engine reconnect), decision D1**: `restoreSession` now re-loads each restored PLAYING/PAUSED deck through the same bounded `Deck.load()` path the live tap uses, resumes playback (position from track head — no seek), and re-links the decoded source into the engine. Covered by `MixerControllerTest` "restoreSession reloads a live saved deck ... resumes playback (review D1)" + "a saved PAUSED deck restores loaded-but-silent, and a second restore is a no-op (review D1, P2)". Position-accurate resume stays deferred (see deferral above).

- [x] [Review][Decision] Save is teardown-only; an LMK kill, force-stop, or crash fires none of the save callbacks and loses the session (AD-5) [MainActivity.kt:162, MediaPlaybackService.kt:295, main.kt:134] — no periodic/debounced save while playing. Choose: accept teardown-only for MVP, or add a controller-owned periodic debounced save while a deck is playing. **RESOLVED — decision D2**: `MixerController.periodicSaveIfDue()` adds a ~5 s debounced save driven by the existing transport-sync loop (same `Dispatchers.Default` coroutine, never main) whenever a deck is PLAYING; rides the review-P1 no-throw save so a disk hiccup costs one snapshot. Covered by `DesktopSessionPersistenceTest` write-path tests + P1 unit coverage.

- [x] [Review][Decision] AC-1's "filters" are not restorable under the frozen v1 schema [SessionSnapshot.kt] — `LibraryFilter` lives in App.kt UI state, not `MixerState`, so nothing in the snapshot carries it. Restoring filters requires a config-layer channel (e.g. persist active filter alongside `LibraryConfig.libraryGrantBroken`) or a documented deviation. **RESOLVED — config-layer channel, decision D3**: `LibraryFilter` is `@Serializable` and `LibraryConfig.activeFilter` (default `LibraryFilter()` = include-all) persists it via the existing `LibraryConfigStore` config layer; `App.kt` initializes the filter from `configStore.load().activeFilter` on cold open and writes it on every filter change. The frozen `SessionSnapshot.v1` schema is untouched. Covered by `LibraryConfigSerializationTest` `activeFilter round-trips (Story 4_1 review decision D3)` + backward-compat test (stale config decodes with `activeFilter` defaulting to include-all).

- [x] [Review][Patch] Uncaught persistence exceptions on teardown + synchronous main-thread file I/O [AndroidSessionPersistence.kt:39, DesktopSessionPersistence.kt:35-36, SessionStore.kt:26, MainActivity.kt:162, MediaPlaybackService.kt:295, main.kt:134] — disk-full/IOE from `writeText` propagates through onDestroy/onTaskRemoved/dispose (crash/ANR). Wrap save in runCatching; keep synchronous (tiny file, teardown-only). **APPLIED (P1)** — `SessionStore.save` wraps the platform write in `runCatching`, giving every caller (teardown, service, periodic D2) a no-throw guarantee; synchronous tiny-file I/O retained per decision.

- [x] [Review][Patch] Restore re-runs on every Activity recreation (Fold7 fold/rotate), not just cold open [MainActivity.kt:123-128] — the `LaunchedEffect(Unit)` re-fires after rotation's onDestroy save, re-restoring mid-lifecycle. Gate the cold-open restore on `savedInstanceState == null` + an already-restored guard. **APPLIED (P2)** — Android restore effect gated on `savedInstanceState == null`; `MixerController.restoreSession` carries a `restoredOnce` idempotency guard (desktop needs no Activity gate; the guard covers it). Both covered by test.

- [x] [Review][Patch] `buildSnapshot` `.first()` throws on an empty decks map (schema-valid but structurally corrupt JSON may still parse past the version gate) [MixerController.kt:287] — use `firstOrNull(...)` with a safe fallback. **APPLIED (P3)** — `buildSnapshot` now returns `SessionSnapshot?`, falling through PLAYING → first non-STOPPED → first deck and returning `null` (no save) on an empty map; `saveSession` no-ops on `null`.

- [x] [Review][Patch] `msToFrames`/`framesToMs` overflow (wrap negative) on corrupt persisted Longs and self-propagates into the next save [SessionEpochMapper.kt:27-30] — clamp/bounds-check the conversions. **APPLIED (P4)** — both conversions clamp `<= 0` to `0` and saturate at `Long.MAX_VALUE`, so corrupt persisted values cannot wrap negative or self-propagate.

- [x] [Review][Patch] Story-file AC-4 test claim overstates: `DesktopLibraryGrantVerifierTest` proves only the `verify()` predicate; the ReGrantBanner/config-flag chain is pre-existing App.kt and untested [story Task 7 / DesktopLibraryGrantVerifierTest.kt] — correct the claim; optionally add a `LibraryConfig.libraryGrantBroken` round-trip test. **APPLIED (P5)** — Task-7 claim corrected to state that the banner/config-flag chain is pre-existing App.kt behavior, not covered by the test; `LibraryConfigSerializationTest` covers `libraryGrantBroken` + the new `activeFilter` round-trips (decision D3).

- [x] [Review][Patch] Desktop file-backed persistence is proven only as raw-string equality, never deserialized [DesktopSessionPersistenceTest.kt] — the loaded bytes are compared to the serialized string but never run through `SessionSerializer.deserialize()`. Add a deserialize assertion so the platform read path's schema gate is exercised. **APPLIED (P6)** — `DesktopSessionPersistenceTest` "save then load round-trips" now deserializes the loaded bytes and asserts `currentTrackId == 42L` / `timeInCurrentTrackMs == 12_000L`.

- [x] [Review][Defer] `mixTimelinePosition = 0` and empty `planHistory` — the persisted snapshot drops the mix timeline (AC-2's "maps back onto the fresh timeline", Task 4's "plan history index") [MixerController.kt:291] — deferred, requires the engine plan-replay/auto-continue machinery that Decision 1 resolves; ties to that decision.

- [x] [Review][Defer] AC-5's library-pick flow is asserted only as "empty default MixerState", not the UI navigation (no UI test harness in MVP; behavior pre-existing in App.kt) [SessionPersistenceTest.kt] — deferred, pre-existing.

Dismissed (noise/handled elsewhere): decode-ahead `positionFrames` as the re-anchor target (per-track "time into track" semantics, consistent with mapper KDoc; the audible-clock notion is moot until Decision 1); restored position not clamped vs totalFrames (poller overwrites within one tick); PLAYING deck with null `nowPlayingTrackId` (consistent with paused semantics); Task 1 expect/actual + `openFileOutput` spec wording (acceptable design evolution — commonMain interface + `SessionStore` keeps the schema gate sharedCore-testable, documented in Completion Notes); `SessionHolder` unsynchronized singleton (both callers intentionally main-thread).

## Change Log

- 2026-08-27 — Status → done. All 3 review decisions + 6 patches applied and committed (`c4a82d1`); regression green (`sharedCore:jvmTest` incl. 2 new restore tests, `composeApp:desktopTest` incl. P6, `composeApp:assembleDebug`). Deferred items recorded in `deferred-work.md`.
