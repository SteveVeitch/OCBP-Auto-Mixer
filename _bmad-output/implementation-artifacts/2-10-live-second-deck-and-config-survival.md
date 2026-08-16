---
baseline_commit: 153f98c
---

# Story 2.10: Live second deck + fold/rotate config survival (Prep A)

Status: done

<!-- Note: Validation is optional. Run validate-create-story for quality check before dev-story. -->

## Story

As a user,
I want two fully live, simultaneously-playing decks that survive a fold or rotate,
so that I can hear a real two-deck mix on the Fold7 or my PC without the app restarting (FR-2.1, NFR-2, AD-19).

## Acceptance Criteria

1. **AC-1 (two live decks, FR-2.1)** — Given the app on either target, When Deck 2 is used, Then both `DeckId.DECK_1` and `DeckId.DECK_2` have live `Deck` instances wired behind `MixerController` (each composition root constructs a second `Deck`), Deck 2's column renders `isLive = true` with real load/play/pause/stop/EQ/tempo/speed-bump/jog callbacks routing to `MixerController` for `DECK_2`, and the Library load flow targets whichever deck asked for it.
2. **AC-2 (independent per-deck audio sources, AD-13)** — Given both decks loaded, When one deck loads, pauses, or stops, Then the other deck's audio is completely unaffected — each deck has its own decode ring buffer and its own source-selected/paused flags; loading or stopping Deck 2 never clears or pauses Deck 1's source and vice versa.
3. **AC-3 (simultaneous two-deck playback, AD-2/AD-14/AD-20)** — Given both decks playing, When the render callback runs, Then it pulls frames from BOTH per-deck ring buffers and sums them into the single 48 kHz stereo output (clamped to [-1, 1]); the callback never blocks, allocates, or calls platform APIs; a per-deck partial read silence-fills that deck and increments the shared underrun counter while the master clock keeps advancing (AD-13 underrun policy); the test-tone source remains the fallback when no deck has an active source (soak harnesses keep working).
4. **AC-4 (deck-scoped engine port, AD-18/AD-3)** — Given the decoded-source port surface, When any deck operation calls it, Then `AudioEnginePort`'s `pushDecodedFrames`/`useDecodedTrackSource`/`clearDecodedTrackSource`/`setDecodedSourcePaused` are scoped by `DeckId`; `start`/`stop`/`publish`/`currentFrame`/`underrunCount` stay global (the shared master clock is not per-deck, AD-20); `MixerController` routes every engine call with the target `deckId`.
5. **AC-5 (fold/rotate config survival, AD-19/NFR-2)** — Given a playing session on the Fold7, When the device folds/unfolds or rotates, Then the mix continues without restarting — the main activity does not recreate on the configuration changes that alter the view state (`android:configChanges` on `.MainActivity`), so the `remember`ed `Deck`/`MixerController`/audio engine survive; desktop is unaffected by construction (no activity lifecycle).

## Tasks / Subtasks

- [x] Task 1: `sharedCore` — deck-scope the `AudioEnginePort` decoded-source surface (AC: 2, 3, 4)
  - [x] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/AudioEnginePort.kt` (UPDATE) — add `deckId: DeckId` to exactly four methods: `pushDecodedFrames`, `useDecodedTrackSource`, `clearDecodedTrackSource`, `setDecodedSourcePaused` (all four are confirmed single-global-source today, no `DeckId` anywhere on the port — the explore analysis for this story found the four signatures at `AudioEnginePort.kt:62-76`). `start`/`stop`/`publish`/`currentFrame`/`underrunCount` stay global — `currentFrame()` is AD-20's master clock, deliberately shared by both decks (its own KDoc says "monotonic frame counter advanced ONLY by the real-time audio callback"; do not per-deck it). Update the class KDoc to describe the per-deck source model and the still-global clock. `DeckId` (package `core.core`) is a pure value type in the same module — importing it here is a same-module `core.audio` → `core.core` reference, not an AD-18 module crossing.
  - [x] Do **not** touch `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/DecodePort.kt` — `DecodePort`/`TrackDecoder` are already deck-agnostic by design (each `Deck` owns its own decoder session); verified in the analysis. No change there.
  - [x] Do **not** add a `deckId` to `Deck.kt` or its `pushFrames: (FloatArray, Int) -> Int` lambda (`Deck.kt:26`, called at `Deck.kt:172`) — `Deck` stays deck-agnostic; the composition roots bind the deckId when they construct the per-deck `Deck` (Task 5). This is the seam the analysis identified; do not widen `Deck`'s surface.
  - [x] Update every `AudioEnginePort` test fake that implements these four methods (search `jvmTest`/`desktopTest`/`commonTest` for implementations) to the new signatures — do not miss `MixerControllerTest`'s fake and any `DeckTest` fake.
  - [x] Unit tests — `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` (UPDATE): the recorded-engine-call fake now asserts the deckId each call carries (see Task 2's tests — place the recording-fake assertions with the controller tests that drive them).

- [x] Task 2: `sharedCore` — `MixerController` deck-scoped engine routing (AC: 2, 4)
  - [x] `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` (UPDATE) — pass `deckId` into all four engine calls that are global today: `audioEnginePort.clearDecodedTrackSource()` at `:137` and `:200` → `clearDecodedTrackSource(deckId)`; `audioEnginePort.useDecodedTrackSource()` at `:144` → `useDecodedTrackSource(deckId)`; `audioEnginePort.setDecodedSourcePaused(false)` at `:145`/`:182` and `setDecodedSourcePaused(true)` at `:179` → `setDecodedSourcePaused(deckId, ...)`. Update the class KDoc: remove the "Only DECK_1 has a live Deck wired today" limitation (`:37-39`) — this story makes both slots live.
  - [x] Unit tests — `MixerControllerTest.kt` (UPDATE): `onTrackTap(DECK_2, ...)` routes `clearDecodedTrackSource(DECK_2)` → `useDecodedTrackSource(DECK_2)` → `setDecodedSourcePaused(DECK_2, false)` (assert the recorded calls carry DECK_2); `onStop(DECK_1)` clears only DECK_1's source and never touches a DECK_2 call; `onPlayPause(DECK_2)` pauses only DECK_2.

- [x] Task 3: `platformAudio` Android — native per-deck engine + JNI deckId (AC: 2, 3)
  - [x] `platformAudio/src/androidMain/cpp/OboeEngine.h` (UPDATE) — replace the single `DecodeRingBuffer mDecodeRingBuffer` (`OboeEngine.h:115`) with TWO ring members (or a fixed `std::array<DecodeRingBuffer, 2>`), each initialized with `kDecodeRingCapacityFrames`/`kChannels` exactly like the current one (ctor at `OboeEngine.cpp:113`); replace `mUsingDecodedTrackSource` (`:112`) and `mDecodedSourcePaused` (`:113`) with per-deck equivalents (two named atomics or an array). Keep `mRingBufferStub`/test-tone as the no-deck-active fallback (the native source's own comment at `OboeEngineJni.cpp:7-9` documents why). **RT-thread discipline (AD-14):** no allocation in `onAudioReady` — the existing stack scratch (`OboeEngine.cpp:239`, `kMaxFramesPerCallback * kChannels`) plus one more per-deck scratch of the same size is sufficient for a two-deck sum; do not heap-allocate.
  - [x] `platformAudio/src/androidMain/cpp/OboeEngine.cpp` (UPDATE) — `onAudioReady` (`:230-293`): replace the single-source if/else (`:242-278`) with a loop over the two decks — per deck: paused → contribute silence without draining; else `tryRead` into that deck's scratch and SUM into the shared `stereo` buffer; partial read → silence-fill that deck's portion and increment the shared underrun counter (`mStubUnderrunCount` — the port exposes one global `underrunCount()`, keep that contract, no per-deck getter this story); clamp the summed result to [-1, 1] before `writeToSink` (the native path currently does NOT coerce, unlike desktop — add the clamp here). Test tone becomes the fallback only when no deck has `usingDecodedTrackSource`. Per-deck `clearDecodedTrackSource`/`stop` semantics: only discard that deck's ring and only clear that deck's flags (`:193-197`, `:165-176`) — the current single-global clear is exactly what breaks simultaneous playback.
  - [x] `platformAudio/src/androidMain/cpp/OboeEngineJni.cpp` (UPDATE) — add `jint deckId` (clamped 0..1) to the four decoded-source functions: `nativePushDecodedFrames`, `nativeUseDecodedTrackSource`, `nativeClearDecodedTrackSource`, `nativeSetDecodedSourcePaused` (`OboeEngineJni.cpp:59-87`). The process-wide function-local static singleton (`engineInstance()`, `:7-13`) stays — the per-deck rings/flags live INSIDE the single native engine and the index routes to the right member; **no handle redesign required** (this is the finding from the engine analysis: the singleton is fine once its state is per-deck). The `jobject` receiver stays unused. `jint deckId` param placement: after the receiver, before the data args (mirror the existing push signature `nativePushDecodedFrames(JNIEnv*, jobject, jfloatArray, jint)` → `(JNIEnv*, jobject, jint deckId, jfloatArray frames, jint count)`).
  - [x] `platformAudio/src/androidMain/kotlin/com/ocbpautomixer/audio/OboeAudioEngine.kt` (UPDATE) — the four `external` declarations (`:104-107`) gain `deckId: Int`; add a private `DeckId → Int` mapping (`DECK_1 → 0`, `DECK_2 → 1`); the four public methods take `DeckId` and pass the mapped int through. Keep `System.loadLibrary("ocbp_audio")` as-is.
  - [x] **Android-native regression constraint:** there is zero automated coverage on the Oboe/JNI path (documented, accepted since Epic 1's action item 2) — every change here must be verified on-device in Task 8, and the existing `AudioEngineSoakActivity` must still work (test-tone fallback preserved). Note in code comments that a soak run concurrent with the main app still shares the process-wide native engine (pre-existing, out of scope).

- [x] Task 4: `platformAudio` desktop — per-deck engine (AC: 2, 3)
  - [x] `platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt` (UPDATE) — replace the single `decodeRingBuffer` (`:71`) and the two `@Volatile` flags (`:72-73`) with per-deck state (two `DecodeRingBuffer` members or a `Map<DeckId, DecodeRingBuffer>`, plus per-deck active/paused flags). `DecodeRingBuffer` (`platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DecodeRingBuffer.kt:16-65`) is the existing SPSC primitive — instantiate one per deck with the same `DECODE_RING_CAPACITY_FRAMES` (`:318`).
  - [x] `renderLoop` (`:230-307`): replace the single-source either/or (`:250-285`) with a loop over decks — per deck: paused → silence without draining; else `tryRead` into a per-deck scratch and SUM into the shared `stereo`; partial read → silence-fill + shared underrun counter; test tone as fallback when no deck is active. The existing sink clamp (`:292`) already guards the summed output against clipping — keep it. **Desktop is the unit-testable twin of the native path — this is where the mixing behavior gets proven** (Task 8).
  - [x] Deck-scope the four port methods (`:150-164`) by `DeckId`.
  - [x] Unit tests — `platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/DesktopAudioEngineTest.kt` (CREATE — the file the story's "UPDATE" text assumed did not exist; created from scratch with the two-deck behavior contract): two-deck simultaneous mix — push known frames to both decks, run the render loop, assert both decks' signal is present in the output (summed); pause Deck 1 → its contribution becomes silence while Deck 2 keeps playing; `clearDecodedTrackSource(DECK_2)` drains only Deck 2. 7 tests total, all green (including the pre-existing single-deck behavior preserved via a no-deck fallback test).

- [x] Task 5: composition roots — second live `Deck` (AC: 1)
  - [x] `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt` (UPDATE) — mirror the existing Deck 1 wiring (`:62`): `val deck2 = remember { Deck(decodePort) { frames, count -> audioEngine.pushDecodedFrames(DeckId.DECK_2, frames, count) } }`; change `MixerController(decks = mapOf(DeckId.DECK_1 to deck, DeckId.DECK_2 to deck2), ...)` (`:63-69`). The `pushFrames` lambda binds the deckId — the mechanism that makes Deck 1's frames and Deck 2's frames land in different native rings.
  - [x] `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt` (UPDATE) — identical change to the desktop root (`:69`, `:70-76`).
  - [x] `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/AudioEngineSoakActivity.kt` — no change (test-tone fallback preserved); do not "fix" the process-wide native singleton collision here — documented, out of scope.

- [x] Task 6: `composeApp` — Deck 2 live UI + library load targeting (AC: 1)
  - [x] `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt` (UPDATE) — Deck 2's `DeckColumn` (`:119-132`) flips `isLive = true` and gets REAL callbacks: `onLoadDeck2`, `onPlayPauseDeck2`, `onStopDeck2`, `onEqChangedDeck2`, `onTempoChangedDeck2`, `onSpeedBumpDeck2`, `onJogNudgeDeck2`, `onSkipDeck2 = {}` (mirror Deck 1's documented skip no-op exactly — Story 3.6 owns real skip). Update the file KDoc at `:64` (remove the "Deck 2 always isLive = false" claim).
  - [x] `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` (UPDATE) — update the `isLive` KDoc (`:75-77`): remove the "calling the controller with DECK_2 would throw" claim (confirmed real at `DeckColumn.kt:78` by the analysis; this story removes the throw by wiring a real DECK_2 `Deck`).
  - [x] `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` (UPDATE) — the Library load flow must target the deck that requested it: add `var loadTargetDeck by remember { mutableStateOf(DeckId.DECK_1) }`; `onLoadDeck1 = { loadTargetDeck = DECK_1; screen = LIBRARY }`, `onLoadDeck2 = { loadTargetDeck = DECK_2; screen = LIBRARY }`; `onTrackTap` (`:141-159`) dispatches to `loadTargetDeck` instead of the hardcoded `DeckId.DECK_1` (`:153`) — including the `isNewLoad` check against that deck's `nowPlayingTrackId` and the `screen = MIXER` return; `LibraryScreen`'s `nowPlayingTrackId` highlight (`:460`) uses `loadTargetDeck`'s deck state; wire all the new Deck-2 callbacks into the `MixerScreen` call site (`:341-368`) mirroring each Deck-1 callback's `DeckId.DECK_1` → `DeckId.DECK_2` form. **Deck routing decision (confirmed with user 2026-08-16):** the shared `onPlayPause`/`onStopDeck` helpers were REMOVED and each column's transport wired as an explicit per-deck lambda (`onPlayPauseDeck1/2 → onPlayPause(DECK_1/2)`, `onStopDeck1/2 → onStop(DECK_1/2)`) — routing them through `loadTargetDeck` as the story's literal text suggested would have made Deck 1's Play/Stop toggle Deck 2 after a Deck-2 load (a real UX bug contradicting AC-1's "routing to MixerController for DECK_2").
  - [x] **Accessibility precedent (carried from Story 2.7/2.8/2.9's reviews, apply proactively):** every real Deck-2 control inherits the already-built `role = Role.Button` + live state-`contentDescription` treatment in `DeckColumn.kt` for free once `isLive = true` — verify by inspection that no `isLive = false`-only branch hides or alters any of it (the no-op callbacks are the only thing that changes). Verified by grep: no `isLive = false` remains anywhere in `composeApp`.

- [x] Task 7: Android config-survival (AC: 5)
  - [x] `composeApp/src/androidMain/AndroidManifest.xml` (UPDATE) — add `android:configChanges` to the `.MainActivity` (`:7-14`) covering the view-state-altering changes: `orientation|screenSize|smallestScreenSize|screenLayout|keyboardHidden|uiMode|density`. This is the fix for gap 7 (the retro's finding: no `configChanges`, so folding/rotating destroys the `remember`ed `Deck`/`MixerController`/`OboeAudioEngine` via activity recreation). With recreation suppressed, the `remember`ed objects and the in-flight mix survive; Compose still observes the configuration change and recomposes the view state.
  - [x] Desktop: no change (no activity lifecycle) — note this explicitly in the Change Log so parity reviewers know it is intentionally N/A, not forgotten.
  - [x] Do **not** handle the process-kill path here — that is Story 4.1/4.2 (session persistence + foreground service). This story only covers same-process config changes.

- [x] Task 8: Tests + verification (AC: all)
  - [x] Full regression suite green: `sharedCore:jvmTest`, `platformAudio:desktopTest`, `platformAudio:testDebugUnitTest`, `platformAudio:assembleDebug`, `composeApp:assembleDebug`, `composeApp:compileKotlinDesktop`, `composeApp:desktopTest` — `BUILD SUCCESSFUL`, zero failures. Verified 2026-08-16: all 29 test XMLs show 0 failures/0 errors; `MixerControllerTest` 24 tests (21 prior + 3 new deck-routing), `DesktopAudioEngineTest` 7 (new file).
  - [x] Desktop manual (user-confirmed 2026-08-16): loaded a track on Deck 1, then a different track on Deck 2 via Deck 2's Load — both played simultaneously and audibly distinct; paused Deck 2 → Deck 1 unaffected; stopped Deck 2 → Deck 1 kept playing (tests 1-3 all "worked as expected").
  - [x] `ocbp_fold` on-device pass (cold boot `-no-snapshot-load`, same `adb shell input`/`uiautomator dump` technique as Story 2.6-2.9; fold hazard handled via keyguard-unlock recovery): loaded `long-fixture.wav` + `Test Tone.wav` on the two decks — both engaged and playing simultaneously; stopped Deck 2 mid-mix → Deck 1 uninterrupted (isolation confirmed); **folded and unfolded mid-mix → playback continued without an app restart** (AC-5 — same PID 3262 throughout, no activity recreate, Deck 1 advanced 0:35→2:33 across the fold); Deck 2 controls routed correctly per `uiautomator dump` (real callbacks, no-op only for Skip); zero `Exception`/`FATAL`/`ANR` in logcat across the session. Note: the folded 1080x2364 view rendered both deck columns (emulator fold hit keyguard instead of a clean folded config) — that is Story 2.6 territory, not this story's AC-5; not treated as a regression.

**Build order:** Task 1 (port) → Task 2 (controller routing, needs 1) → Tasks 3 and 4 (engines, each needs 1; independent of each other — can run in parallel) → Task 5 (roots, needs 2) → Task 6 (UI, needs 2 + 5) → Task 7 (manifest, independent — any time) → Task 8 (everything).

## Dev Notes

- **This is Prep A of the pre-Epic-3 readiness phase** (Epic 2 retrospective 2026-08-16, significant-discovery retro). It closes readiness gaps 1 (no live second deck) and 7 (`configChanges`/fold-survival) — the two gaps that block EVERY deck-related Epic 3 story (FR-4.1's "alternating decks" needs two live decks; AD-19's folded/unfolded first-class states need the engine to survive a fold). The other prep stories are 2-11 (Prep B, BPM in state), 2-12 (Prep C, playability gate), 2-13 (Prep D, AD-20 frame targets), 2-14 (Prep E, no-repeat/pool), 2-15 (Prep F, tempo audio consumer spike), 2-16 (Prep G, schema-migration unification). Do not reach into any of those — this story is strictly the two-deck coexistence + config survival.
- **The gap is confirmed, not assumed** (engine analysis for this story, all files read in full):
  - `MixerController`'s own KDoc: "Only `DeckId.DECK_1` has a live `Deck` instance wired in via `decks` today" (`MixerController.kt:37-39`); both roots wire exactly one `Deck` (`MainActivity.kt:62-69`, `main.kt:69-76`); `DeckColumn.kt:78` documents that calling the controller with `DECK_2` would throw; `MixerScreen.kt:119-132` renders Deck 2 with `isLive = false` and no-ops.
  - The decoded-source port surface is entirely global — no `DeckId` on any of the four methods (`AudioEnginePort.kt:62-76`), and `MixerController` calls them globally (`:137`, `:144-145`, `:179`, `:182`, `:200`) — so today loading/stopping Deck 2 would `clearDecodedTrackSource()` the shared ring and flip the one global flag, cutting Deck 1's audio.
  - Both engines hold ONE source: Android `OboeEngine.h:112-115` (one `mDecodeRingBuffer`, one `mUsingDecodedTrackSource`, one `mDecodedSourcePaused`) with `onAudioReady` (`OboeEngine.cpp:230-293`) doing strict either/or selection with **no summation anywhere**; desktop mirrors it (`DesktopAudioEngine.kt:71-73`, renderLoop `:250-285`). The native engine is a process-wide function-local static (`OboeEngineJni.cpp:7-13`) that ignores the `jobject` — the per-deck state lives INSIDE it, so the fix is per-deck members + a `jint deckId` on the JNI, **not** a handle redesign.
- **Chosen shape (from the analysis):** per-deck ring + per-deck active/paused flags in each engine; four port methods gain `deckId`; `MixerController` passes the `deckId` through; `Deck` and `DecodePort`/`TrackDecoder` stay untouched (already deck-agnostic — each `Deck` owns its own decoder session and IO thread, `Deck.kt:29, 100`); the roots bind the deckId into each `Deck`'s `pushFrames` lambda. The single output stream stays: the callback pulls both rings and **sums** into one 48 kHz stereo buffer — this IS the pull-based render graph's first real two-input node (AD-2/AD-21's mixing happens in the render graph, per-deck gain/EQ come later, see out-of-scope).
- **RT-thread discipline (AD-14) is non-negotiable in the native path:** no allocation, no platform calls, no locking in `onAudioReady`. The existing stack scratch (`OboeEngine.cpp:19, 239`) plus one more per-deck scratch of the same size covers a two-deck sum; the `DecodeRingBuffer` SPSC ring (native `OboeEngine.h:32-48` / Kotlin `DecodeRingBuffer.kt:16-65`) is already the correct lock-free primitive — reuse, don't replace. Desktop's `renderLoop` is the JVM twin where the mixing is unit-testable.
- **Underrun policy (AD-13) preserved:** a per-deck partial read silence-fills that deck's contribution and increments the ONE shared underrun counter the port already exposes (`underrunCount()`) — no new getter, no change to the clock (it keeps advancing; no replan, no hold). The test-tone source remains the no-deck-active fallback so `AudioEngineSoakActivity` and the Story 2.1 soak criteria keep working.
- **Out of scope (each is another story's job — do not build here):** wiring per-deck EQ/gain/crossfader into the render graph (Story 3.4's envelope work; `applyEqPassthrough`/`applyGainPassthrough` stay no-ops); the tempo audio consumer / SoundTouch (Prep F / Story 3.4); BPM into `MixerState` (Prep B); the playability fail-fast gate (Prep C — this story does not change `Deck.canLoad`); AD-20 frame-position scheduling (Prep D); no-repeat/pool schema + commit gating (Prep E); schema-migration unification (Prep G); Android Auto / session persistence (Epic 4). The mix this story delivers is a plain sum with no per-deck attenuation.
- **Previous-story intelligence (carries forward):** Story 2.9 finished Epic 2 with the drag-gesture (`rememberUpdatedState` + relative-delta) and accessibility (`role = Role.Button` + live `contentDescription`) patterns now standard — every Deck-2 control inherits them once `isLive = true`, so verify by inspection rather than re-adding; Story 2.1 established the "no allocation on the callback" native discipline and the soak harness this story must keep green; Story 2.5's `MixerController` already parameterizes every handler by `deckId` (good — the controller layer was built two-deck-ready; only the four engine calls and the roots/UI were single-deck).
- **Parity (NFR-1):** both roots get the identical second-`Deck` change (Android + desktop); the config-survival fix is Android-only and intentionally N/A on desktop — the parity reviewer's job is to confirm desktop never needed it, not to "fix" it.
- No new Gradle dependency. No SQL schema change. Baseline `153f98c`.

### Project Structure Notes

- Follows the Structural Seed (AD-18) and this project's flat `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/` + per-platform `platformAudio` conventions. New/changed files:
  - `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/AudioEnginePort.kt` (UPDATE — deck-scoped decoded-source methods)
  - `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` (UPDATE — deck-scoped engine routing; KDoc)
  - `platformAudio/src/androidMain/cpp/OboeEngine.h` + `OboeEngine.cpp` (UPDATE — two rings, per-deck flags, summing `onAudioReady`)
  - `platformAudio/src/androidMain/cpp/OboeEngineJni.cpp` (UPDATE — `jint deckId` on four functions)
  - `platformAudio/src/androidMain/kotlin/com/ocbpautomixer/audio/OboeAudioEngine.kt` (UPDATE — deck-scoped externals + mapping)
  - `platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt` (UPDATE — per-deck rings/flags, summing renderLoop)
  - `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt` (UPDATE — second live `Deck`)
  - `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt` (UPDATE — second live `Deck`)
  - `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt` (UPDATE — Deck 2 `isLive = true`, real callbacks)
  - `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` (UPDATE — KDoc only, `isLive` no longer throws)
  - `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` (UPDATE — `loadTargetDeck`, Deck-2 wiring)
  - `composeApp/src/androidMain/AndroidManifest.xml` (UPDATE — `android:configChanges`)
  - Tests: `sharedCore/src/jvmTest/.../MixerControllerTest.kt`, `platformAudio/src/desktopTest/.../DesktopAudioEngineTest.kt` (UPDATE); any other `AudioEnginePort` fakes found (UPDATE)
- No `composeApp`/`sharedCore`/`platformAudio` module crossing is introduced (AD-18): `AudioEnginePort`'s `DeckId` import is same-module; the native JNI stays inside `platformAudio`.

### References

- [Source: `_bmad-output/implementation-artifacts/epic-2-retro-2026-08-16.md` — the 7-gap table (gap 1: no live second deck; gap 7: `configChanges`/fold-survival), Prep A–G mapping, action items]
- [Source: `_bmad-output/planning-artifacts/epics.md` — Story 2.6 ACs (two equal deck columns; folded/unfolded first-class on both targets), Epic 2 overview (FR-2.1, NFR-2), AD-19]
- [Source: ARCHITECTURE-SPINE.md — AD-2 (pull-based render graph; callback reads committed state, never originates targets), AD-13 (per-deck decode ring buffers ahead of the callback; underrun = silence + clock advances; decode-ahead feeds the analysis lane), AD-14 (single lock-free audio thread — never blocks/allocates/calls platform APIs; control flows via lock-free ring/atomic snapshot), AD-18 (module split — no module reaches across its level), AD-20 (master frame clock is global, advanced only by the callback; `currentFrame()` must stay global), AD-21 (per-deck gain node between EQ and mixer carries transition envelopes — not this story)]
- [Source: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/AudioEnginePort.kt` — the four global decoded-source methods this story deck-scopes (`:62-76`); `currentFrame()`'s master-clock KDoc]
- [Source: `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` — the global engine calls at `:137`, `:144-145`, `:179`, `:182`, `:200`; the "only DECK_1 live" KDoc at `:37-39`; the already-deck-parameterized handlers this story relies on]
- [Source: `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/audio/Deck.kt` — `pushFrames` lambda at `:26`/`:172` (stays deck-agnostic); per-deck decoder session + IO thread at `:29`, `:100`]
- [Source: `platformAudio/src/androidMain/cpp/OboeEngine.h`/`OboeEngine.cpp` — single `mDecodeRingBuffer` (`:115`), single flags (`:112-113`), `onAudioReady` single-source selection (`:230-293`), per-deck-clear semantics to fix at `:193-197`/`:165-176`]
- [Source: `platformAudio/src/androidMain/cpp/OboeEngineJni.cpp` — function-local static `engineInstance()` (`:7-13`), the four decoded-source JNI functions to gain `jint deckId` (`:59-87`)]
- [Source: `platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt` — single ring `:71`, flags `:72-73`, renderLoop single-source selection `:250-285`, sink clamp `:292`; `DecodeRingBuffer.kt` SPSC primitive `:16-65`]
- [Source: `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt` (`:62-69`), `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt` (`:69-76`) — the single-Deck wiring this story duplicates for DECK_2]
- [Source: `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt` (`:64`, `:119-132` — Deck 2 `isLive = false` + no-ops), `DeckColumn.kt` (`:75-78` — the "would throw" KDoc), `App.kt` (`:141-167`, `:341-368`, `:460` — hardcoded DECK_1 load/transport/highlight wiring)]
- [Source: `composeApp/src/androidMain/AndroidManifest.xml` (`:7-14` — `.MainActivity` with no `android:configChanges`)]

## Dev Agent Record

### Agent Model Used

opencode big-pickle (2026-08-16 session). All tasks implemented directly in-session under the
`bmad-dev-story` workflow; no named-role subagents used.

### Debug Log References

- 2026-08-16 build gates: `:sharedCore:jvmTest` BUILD SUCCESSFUL (11s); full regression run
  (`:platformAudio:desktopTest :platformAudio:testDebugUnitTest :platformAudio:assembleDebug
  :composeApp:assembleDebug :composeApp:compileKotlinDesktop :composeApp:desktopTest`) BUILD
  SUCCESSFUL (9s, 118 tasks). All 29 test XMLs: 0 failures / 0 errors (see below).
- Test counts verified from Gradle test-results XMLs: `MixerControllerTest` 24 (was 21; +3
  deck-routing tests), `DesktopAudioEngineTest` 7 (new file), plus the pre-existing desktop/JVM
  suites unchanged and green.
- Android native path: zero automated coverage (accepted, Epic 1 action item 2) — native
  verification is the Task 8 on-device pass (pending).

### Completion Notes List

- Task 1-7 + Task 8's automated-regression sub-item are complete and build-verified. Task 8's
  two manual sub-items (desktop audible two-deck check; `ocbp_fold` on-device pass) are COMPLETE —
  desktop confirmed by the user (tests 1-3), on-device machine-verified (simultaneous two-deck
  playback, Deck 2 stop isolation, fold+unfold mid-mix survival at same PID, zero crashes).
- **Latent desktop bug fixed during the manual check:** `Dispatchers.Main` was missing on the
  desktop target (App.kt:254 `startIngest` → "Module with the Main dispatcher is missing" at
  desktop startup). Fix: `kotlinx-coroutines-swing` (1.9.0, lockstep with
  `kotlinx-coroutines-core`) added to `desktopMain` + catalog alias in
  `gradle/libs.versions.toml`. This bug was a startup-path hole not covered by any automated
  test; the desktop manual check is what exercised it.
- On-device native underruns were investigated and characterized as an emulator audio-HAL
  artifact: zero underruns during single-deck playback, underruns began exactly when both
  5-minute files played concurrently, and persisted even in all-decks-stopped silence mode —
  app code cannot produce underruns while emitting pure silence. HAL write jitter ±22.5 ms;
  app CPU 3%. AD-13 policy held: logged, silence emitted, clock kept advancing. Not a regression.
- Deck routing decision (user-confirmed 2026-08-16): removed the shared `onPlayPause`/`onStopDeck`
  helpers instead of routing them through `loadTargetDeck` as the story's Task 6 literal text
  suggested — routing them through `loadTargetDeck` would have made Deck 1's Play/Stop toggle
  Deck 2 after a Deck-2 load, contradicting AC-1. Each column's transport is an explicit per-deck
  lambda. `loadTargetDeck` governs only the Library load flow + now-playing highlight.
- Correction vs story text: Task 4's "UPDATE `DesktopAudioEngineTest.kt`" assumed a file that did
  not exist (desktopTest previously had only `DesktopDecodePortTest`/`DecodeRingBufferTest`). The
  file was CREATED with the two-deck behavior contract (7 tests, all green). Also two compile
  fixes during the desktop build: `import java.util.EnumMap` was missing, and the top-level
  `DeckSource` needed `DECODE_RING_CAPACITY_FRAMES` hoisted from the companion to file scope.
- Native `RingBufferStub::tryRead` signature extended to write interleaved output directly
  (`channels` param) so the two-deck sum needs only one 32KB `scratch` alongside the 32KB `stereo`
  — callback stack budget stays ~64KB, no heap allocation (AD-14).
- `AudioEngineSoakActivity` verified against the final port surface (uses only unchanged
  `start`/`stop`/`publish`/`currentFrame`/`underrunCount`) — no change required; test-tone
  fallback preserved in both engines.
- Folded-view UX note (KDoc updated): the folded view remains a single Deck 1 column — now a
  deliberate UX-DR20 decision (one deck, no library browser), not a wiring limit, since both
  decks are live.

### File List

- UPDATED `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/AudioEnginePort.kt` —
  deck-scoped decoded-source methods + KDoc.
- UPDATED `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` —
  deck-scoped engine calls + both-live KDoc.
- UPDATED `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` —
  recording fake + `TwoDeckFixture` + 3 deck-routing tests.
- UPDATED `platformAudio/src/androidMain/cpp/OboeEngine.h` + `OboeEngine.cpp` + `OboeEngineJni.cpp`
  — per-deck rings/flags, summing `onAudioReady`, `jint deckId` on four JNI functions, clamped
  deck index.
- UPDATED `platformAudio/src/androidMain/kotlin/com/ocbpautomixer/audio/OboeAudioEngine.kt` —
  deck-scoped externals + `DeckId → Int` mapping.
- UPDATED `platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt` —
  per-deck `DeckSource` map, `mixDeckChunk`, summing renderLoop, deck-scoped port methods.
- CREATED `platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/DesktopAudioEngineTest.kt` —
  7 two-deck behavior tests.
- UPDATED `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt` +
  `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt` — second live `Deck`, deckId-bound
  `pushFrames` lambdas, `decks` map with both entries.
- UPDATED `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/DesktopDecodeSoakMain.kt` —
  DECK_1-decked push/clear/use/pause calls.
- UPDATED `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt` — Deck 2
  `isLive = true` + real callbacks; KDoc + folded-view comment updated.
- UPDATED `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` — `isLive` KDoc
  (no more "would throw").
- UPDATED `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` — `loadTargetDeck`,
  per-deck transport lambdas, Library highlight follows target deck.
- UPDATED `composeApp/src/androidMain/AndroidManifest.xml` — `android:configChanges` on
  `.MainActivity`.
- UPDATED `gradle/libs.versions.toml` + `composeApp/build.gradle.kts` — `kotlinx-coroutines-swing`
  (1.9.0) added to `desktopMain` (fixes the missing desktop Main dispatcher exposed by the
  Task 8 desktop manual check).
- NO CHANGE (verified): `DecodePort.kt`, `Deck.kt`, `AudioEngineSoakActivity.kt`,
  `DecodeRingBuffer.kt` (desktop SPSC primitive), `RingBufferStub.kt` (Kotlin desktop, still mono
  `tryRead` — unchanged).

## Change Log


- 2026-08-16 - Story 2.10 (Prep A) implementation: Tasks 1-7 + automated regression green. Deck-
  scoped `AudioEnginePort`'s four decoded-source methods and routed every `MixerController` engine
  call by `deckId` (KDoc's "only DECK_1 live" limitation removed); both engines rebuilt around
  per-deck decode rings + per-deck active/paused flags with a summing `onAudioReady`/`renderLoop`
  that clamps [-1, 1] and keeps the test-tone fallback when no deck is engaged (AD-13 underrun
  policy preserved: partial read → silence-fill + shared counter, clock keeps advancing);
  `DesktopAudioEngineTest.kt` CREATED (story assumed it existed) with 7 two-deck tests; both
  composition roots wire a second live `Deck` with deckId-bound `pushFrames` lambdas; Deck 2's
  column renders `isLive = true` with real load/play/pause/stop/EQ/tempo/speed-bump/jog callbacks
  (Skip stays a documented no-op, Story 3.6); `App.kt` gained `loadTargetDeck` so the Library flow
  targets the requesting deck and the now-playing highlight follows it; the shared
  `onPlayPause`/`onStopDeck` helpers were REMOVED in favor of explicit per-deck transport lambdas
  (user-confirmed decision — the story's literal "route helpers to loadTargetDeck" text would have
  produced a real UX bug); `.MainActivity` gained `android:configChanges` covering the
  view-state-altering changes so a fold/rotate survives without activity recreation — desktop is
  intentionally N/A (no activity lifecycle). Out of scope by design (Prep B-G): render-graph
  EQ/gain/crossfader consumers, tempo consumer, BPM-in-state, playability gate, AD-20 frame
  targets, no-repeat/pool, schema-migration unification, process-kill session persistence (Epic 4).
- 2026-08-16 - Task 8 manual verification complete: desktop audible two-deck check PASSED
  (user-confirmed tests 1-3: both decks play simultaneously and audibly distinct; pause/stop
  Deck 2 leaves Deck 1 unaffected); `ocbp_fold` on-device pass PASSED (two decks playing
  simultaneously, Deck 2 stop isolation, fold+unfold mid-mix survived without activity recreation
  at same PID, zero crashes/exceptions in logcat). **Latent bug found + fixed during the desktop
  manual check:** the desktop target had no Main dispatcher — `App.kt:254`'s `withContext
  (Dispatchers.Main)` in `startIngest` crashed the desktop app at startup ("Module with the Main
  dispatcher is missing"; Android gets the Main dispatcher via activity, Compose Desktop does not
  pull `kotlinx-coroutines-swing` transitively). Fixed by adding `kotlinx-coroutines-swing`
  (pinned to the existing `kotlinxCoroutines = 1.9.0` lockstep) to `desktopMain` in
  `composeApp/build.gradle.kts` + a new catalog alias in `gradle/libs.versions.toml`;
  `:composeApp:compileKotlinDesktop` BUILD SUCCESSFUL and the desktop app relaunched cleanly.
  This was an unreachable-in-tests startup path, now exercised by the manual desktop check.
  Native underrun trace noted on-device (emulator virtual-audio HAL jitter ±22.5 ms) — logged per
  AD-13 with the clock advancing and silence emitted; app CPU 3%, no crashes; emulator audio
  artifact, not a code regression (underruns persisted even in all-decks-stopped silence mode,
  which app code cannot produce).
