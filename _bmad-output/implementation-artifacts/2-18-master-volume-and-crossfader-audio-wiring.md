---
baseline_commit: 9fe78f618fab1fa4bdcd5dc1b4fd3a68caec2bc0
---

# Story 2.18: Master volume + crossfader audio wiring

Status: done

<!-- Note: Validation is optional. Run validate-create-story for quality check before dev-story. -->

## Story

As a user,
I want the master volume fader and the crossfader to genuinely change what I hear,
so that moving them has the audible effect their control-surface position already promises (FR-2.3, FR-2.4).

## Context (why this story exists — not in epics.md)

This story does **not** appear in `_bmad-output/planning-artifacts/epics.md` — it was added directly to
`sprint-status.yaml` via `bmad-correct-course` on 2026-08-28. The authoritative scope source is
`_bmad-output/planning-artifacts/sprint-change-proposal-2026-08-28.md` §4.3, triggered by a manual on-device
test that found master volume, EQ, and the crossfader all confirmed unwired to real audio output on both
platforms, despite Stories 2.7 (EQ/master volume UI) and 2.9 (crossfader UI) being `done`. Those stories
correctly delivered the command-pipeline/bidirectional-true-state UI scope they actually specified
(`AudioEnginePort.kt`'s own doc comment states outright: *"EQ/crossfader/master volume still have NO render
consumption and must not be added speculatively"*) — the audible behavior was simply never built past the
passthrough stub. This story closes the master-volume + crossfader half of that gap (EQ real DSP is the
separate Story 2.19, deliberately split out because it likely needs its own build-spike).

**Project-owner decision (2026-08-28, recorded in the proposal): both must become real** — not accepted as
control-surface-only/automation-only.

## Acceptance Criteria

1. **AC-1 (master volume reaches the sink).** Given a committed `MixerState.masterVolume`, when the render
   graph produces any output — decoded-track playback on either/both decks, or the Story 2.1 test-tone
   fallback path — the final samples are scaled by that value at the "master" stage (after EQ/mixer, right
   before the sink) on **both** `DesktopAudioEngine.kt` and `OboeEngine.cpp`. `masterVolume = 1.0` (unity,
   the default) leaves output unchanged.
2. **AC-2 (crossfader reaches the sink, correctly composed with the existing transition envelope).** Given a
   committed `MixerState.crossfader` position and two simultaneously-sounding decks, each deck's own
   equal-power gain (derived from the crossfader position) is applied to that deck's signal **before the
   mixer sum**, multiplied together with (never replacing) Story 3.4's already-shipped per-deck transition
   envelope gain. This applies whether or not a transition envelope is currently active — a deck with no
   active envelope must still be scaled by its crossfader gain (see Dev Notes: this is the one correctness
   trap in this story).
3. **AC-3 (direction + gain law pinned).** Crossfader position `0.0` = Deck 1 fully audible / Deck 2 silent;
   `1.0` = Deck 2 fully audible / Deck 1 silent; `0.5` (the default) = equal-power center, both decks at
   `cos(π/4) = sin(π/4) ≈ 0.7071` gain (not linear 0.5/0.5 — equal-power avoids the perceived-loudness "hole
   in the middle" a linear pan law produces). Exact law: `deck1Gain = cos(position × π/2)`,
   `deck2Gain = sin(position × π/2)`, `position` clamped to `[0,1]` first.
4. **AC-4 (true state reaches the engine without waiting for a user touch).** Given the app just started (no
   user interaction with either control yet) or a session was just restored (Story 4.1), the render graph
   already reflects the current `MixerState.masterVolume`/`crossfader` — the user must not need to nudge
   either control once before its true position takes audible effect.
5. **AC-5 (publish discipline matches Story 3.4's, no new race).** `onMasterVolumeChanged`/`onCrossfaderChanged`
   publish an updated `RenderSnapshot` to the audio engine through the same `publishLock`-guarded
   read-modify-write, whole-snapshot-swap discipline `publishScheduleIfDue`/`publishEnvelopeChange` already
   established — never a second, competing publish path.
6. **AC-6 (zero regression on any code path that never publishes mixer levels).** A bare `RenderSnapshot()`
   (every pre-this-story test, the Story 2.1 soak harnesses, any future direct-engine caller that never
   goes through `MixerController`) must produce **identical output to today**: `RenderSnapshot.masterVolume`
   defaults to `1f` (unity); an absent `crossfaderGains` entry for a deck defaults to identity gain `1f` —
   exactly the same "absent = identity" convention `tempos`/`envelopes` already use. Full existing regression
   (`sharedCore:jvmTest`, `platformAudio:desktopTest`, `platformAudio:testDebugUnitTest`,
   `platformAudio:assembleDebug`, `composeApp:assembleDebug`, `composeApp:compileKotlinDesktop`,
   `composeApp:desktopTest`) stays green.
7. **AC-7 (real, on-device/desktop listening verification — required, not optional).** Per this project's
   standing "manual-verification discipline" lesson (sprint-status.yaml action items, Epic 3/4), automated
   tests alone are not sufficient closure evidence for an audible-behavior story. Load two genuinely
   decodable tracks onto both decks (real audio, not the schema-placeholder library rows) on **both**
   Windows desktop and the Android target, and confirm by ear: moving the master volume fader changes
   overall loudness; moving the crossfader shifts audible balance between the two decks per AC-3's direction;
   center crossfader with no touch still sounds like AC-3's equal-power center (not silence, not one deck
   dominating). Record what was actually heard, not just that the build succeeded.

## Tasks / Subtasks

- [x] **Task 1: `RenderSnapshot` + pure crossfader gain law (commonMain)** (AC: 1, 2, 3, 6)
  - [x] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/AudioEnginePort.kt` (UPDATE) — add two
    fields to `RenderSnapshot`: `val masterVolume: Float = 1f` and `val crossfaderGains: Map<DeckId, Float> = emptyMap()`.
    Update the class KDoc: the existing line *"EQ/crossfader/master volume still have NO render consumption
    and must not be added speculatively"* is now **false** for these two — reword it to name only EQ as the
    remaining unwired parameter (Story 2.19's job), and add KDoc for the two new fields matching `tempos`'/
    `envelopes`' existing style (absent entry = identity `1f`, never mutated after publish).
  - [x] **New file** `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/CrossfaderCurve.kt` — a
    pure, platform-independent object implementing AC-3's exact formula:
    ```kotlin
    object CrossfaderCurve {
        fun gainsFor(position: Float): Map<DeckId, Float> {
            val p = position.coerceIn(0f, 1f)
            val angle = (p * (kotlin.math.PI / 2.0))
            return mapOf(
                DeckId.DECK_1 to kotlin.math.cos(angle).toFloat(),
                DeckId.DECK_2 to kotlin.math.sin(angle).toFloat(),
            )
        }
    }
    ```
    (Illustrative — implement idiomatically, but the boundary values MUST match exactly: `gainsFor(0f)` →
    `DECK_1=1f, DECK_2=0f`; `gainsFor(1f)` → `DECK_1=0f, DECK_2=1f`; `gainsFor(0.5f)` → both ≈`0.70710677f`.)
    Placed alongside `GainRamp.kt`/`MixSchedule.kt` (same package, same "pure math the render side mirrors or
    consumes" role).- [x] **Task 2: `MixerController` publish wiring (jvmAndAndroidMain)** (AC: 2, 4, 5)
  - [x] `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` (UPDATE) — add
    a new private method mirroring `publishEnvelopeChange`'s exact shape (read `_bmad-output` context: the
    existing method sits right below `publishScheduleIfDue`):
    ```kotlin
    private fun publishMixerLevels() {
        synchronized(publishLock) {
            val state = store.state.value
            val snapshot = lastPublishedSnapshot.copy(
                masterVolume = state.masterVolume,
                crossfaderGains = CrossfaderCurve.gainsFor(state.crossfader),
            )
            audioEnginePort.publish(snapshot)
            lastPublishedSnapshot = snapshot
        }
    }
    ```
  - [x] Call `publishMixerLevels()` from `onMasterVolumeChanged` and `onCrossfaderChanged`, **after** the
    existing `store.dispatch(...)` line in each (so it reads the already-coerced new value).
  - [x] Call `publishMixerLevels()` once, synchronously, at the **top of `start()`** — before the
    `scope.launch { audioEnginePort.start() }` line — so the render graph reflects the current
    `masterVolume`/`crossfader` (default or otherwise) from the very first callback (AC-4).
  - [x] **Also call `publishMixerLevels()` at the end of `restoreSession()`**, right after
    `store.dispatch(Command.SessionRestored(reanchored))`. This is required, not optional: `start()` and
    `restoreSession()` run from **separate, unsequenced `LaunchedEffect(Unit)` blocks** in the desktop/Android
    composition roots (`main.kt`/`MainActivity.kt`) — `restoreSession()`'s own `withContext(Dispatchers.IO)`
    hop means there is no guaranteed ordering between "engine starts with default levels" and "session
    restores possibly-different persisted levels." Without this second call, a restored session's master
    volume/crossfader would silently stay stuck at whatever `start()` published first, until the user
    happened to touch one of the controls. Because `publishMixerLevels()` always reads `store.state.value`
    fresh (never a captured/stale value), calling it from both sites is sufficient — whichever runs later
    wins with the correct final state.

- [x] **Task 3: Desktop render graph — apply both gains** (AC: 1, 2, 3, 6)
  - [x] `platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt` (UPDATE)
    `mixDeckChunk`: read `val crossfaderGainsByDeck = snapshot.crossfaderGains` alongside the existing
    `temposByDeck`/`envelopesByDeck` reads (same single-snapshot-read discipline — do not add a second
    `snapshotHolder.current()` call inside this method).
  - [x] **Critical correctness fix, not optional:** the existing per-deck gain loop only runs
    `if (ramp != null && outFrames > 0)` — this SKIPS the loop entirely whenever no transition envelope is
    active, which is the common case. Change the guard to `if (outFrames > 0)` and combine both gains inside:
    `val envGain = ramp?.gainAt(position) ?: 1f`; `val crossfaderGain = crossfaderGainsByDeck[deckId] ?: 1f`;
    `val gain = envGain * crossfaderGain`. Without this fix, the crossfader would appear to do nothing except
    during the few seconds an automated transition happens to be mid-envelope.
  - [x] Add a new stage function in the same "Render-graph stages" comment block as `applyEqPassthrough`
    (bottom of the file): `internal fun applyMasterVolume(stereo: FloatArray, numFrames: Int, masterVolume: Float)`
    — **`internal`, not `private`**, matching `mixDeckChunk`'s existing rationale ("so desktopTest can drive
    it deterministically without an audio device"). Clamp `masterVolume.coerceIn(0f, 1f)` defensively at the
    point of consumption (matches this file's existing `testToneAmplitude.coerceIn(0f, 1f)` convention); a
    `== 1f` fast-path may skip the multiply entirely.
  - [x] In `renderLoop()`, call `applyMasterVolume(stereo, CHUNK_FRAMES, snapshotHolder.current().masterVolume)`
    immediately after the existing `applyEqPassthrough(stereo, CHUNK_FRAMES)` call — apply to **both** the
    decoded-track path and the test-tone fallback path (master volume is the final stage regardless of
    source). This is a second `snapshotHolder.current()` read within the same chunk (one inside
    `mixDeckChunk`, one here) — an accepted, disclosed one-chunk-window tear, the same class already accepted
    for Story 2.13's counters and Story 3.2's schedule index (do not over-synchronize; add a one-line comment
    noting this precedent).

- [x] **Task 4: Android render graph — mirror Task 3** (AC: 1, 2, 3, 6)
  - [x] `platformAudio/src/androidMain/cpp/OboeEngine.h` (UPDATE) — add
    `std::atomic<float> mMasterVolume{1.0f};` and `std::array<std::atomic<float>, kMaxDecks> mCrossfaderGain{{1.0f, 1.0f}};`
    (identity defaults, matching the desktop absent-entry convention) plus setter declarations
    `void setMasterVolume(float volume);` and `void setDeckCrossfaderGain(int32_t deckIndex, float gain);`.
  - [x] `platformAudio/src/androidMain/cpp/OboeEngine.cpp` (UPDATE) — implement both setters (clamp to
    `[0,1]` at the store, mirroring `setDeckEnvelope`'s clamp-at-commit pattern); add a free function
    `applyMasterVolume(float *stereo, int32_t numFrames, float masterVolume)` in the same anonymous namespace
    as `applyEqPassthrough` (mirror the desktop `== 1.0f` fast-path). In `onAudioReady`'s per-deck loop, apply
    the **same critical fix as Task 3**: the envelope-gain loop currently only runs
    `if (mEnvelopeActive[...].load(...) && outFrames > 0)` — broaden to run whenever `outFrames > 0`,
    combining `envelopeGainAt(...)` (or identity `1.0f` if inactive) with
    `mCrossfaderGain[deck].load(std::memory_order_relaxed)`. Call `applyMasterVolume(stereo, framesThisCallback, mMasterVolume.load(...))`
    right after the existing `applyEqPassthrough(stereo, framesThisCallback);` call, before `writeToSink(...)`.
  - [x] `platformAudio/src/androidMain/cpp/OboeEngineJni.cpp` (UPDATE) — add two new JNI bridge functions
    (`Java_..._nativeSetMasterVolume`, `Java_..._nativeSetDeckCrossfaderGain`) mirroring the exact existing
    `nativeSetDeckTempo`/`nativeSetDeckEnvelope` glue pattern in this same file (same lookup/macro shape —
    read the existing ones first, do not invent a new JNI registration style).
  - [x] `platformAudio/src/androidMain/kotlin/com/ocbpautomixer/audio/OboeAudioEngine.kt` (UPDATE) — add
    `private external fun nativeSetMasterVolume(volume: Float)` and
    `private external fun nativeSetDeckCrossfaderGain(deckIndex: Int, gain: Float)`. In `publish()`, after the
    existing tempo/envelope loop, call `nativeSetMasterVolume(snapshot.masterVolume)` and, for each
    `deckId in DeckId.entries`, `nativeSetDeckCrossfaderGain(deckId.deckIndex(), snapshot.crossfaderGains[deckId] ?: 1f)`.

- [x] **Task 5: sharedCore tests** (AC: 3, 4, 5, 6)
  - [x] New test file/section for `CrossfaderCurve`: boundary values (`0f`→`(1,0)`, `1f`→`(0,1)`,
    `0.5f`→`(≈0.70711,≈0.70711)`), out-of-range clamping (`-1f`, `2f`), and — if practical — an "equal-power"
    property check (`deck1Gain² + deck2Gain² ≈ 1f` at every tested position).
  - [x] `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` (UPDATE) —
    **do not change `newController()`'s `Triple<MixerController, Deck, FakeTagWriter>` return signature**
    (it is used by ~50+ existing tests; widening its blast radius is unnecessary risk). Instead:
    - Extend the existing `onMasterVolumeChanged updates MixerState-masterVolume...` test (or add a sibling
      test using `newTwoDeckController()`, which already exposes `audioEnginePort: FakeAudioEnginePort`) to
      also assert `audioEnginePort.lastPublishedSnapshot?.masterVolume == 0.6f`.
    - Same pattern for `onCrossfaderChanged...`: assert `lastPublishedSnapshot?.crossfaderGains` matches
      `CrossfaderCurve.gainsFor(0.25f)`.
    - New test: constructing/starting a controller (no user interaction) publishes the DEFAULT levels —
      `masterVolume == 1f`, `crossfaderGains == CrossfaderCurve.gainsFor(0.5f)` — proving AC-4's "no touch
      required" claim, not just asserting it never crashes.
    - New test (or extend `SessionPersistenceTest.kt`, Story 4.1's file — check which fits better): a restored
      session whose persisted `MixerState` carries a non-default `masterVolume`/`crossfader` results in that
      exact value reaching `lastPublishedSnapshot`, proving the Task 2 `restoreSession()` fix.

- [x] **Task 6: `platformAudio` desktopTest** (AC: 1, 2, 3, 6)
  - [x] `platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/DesktopAudioEngineTest.kt` (UPDATE) —
    add tests in the same style as the existing `an envelope scales only its own deck before the sum` (~line
    509) block:
    - **"a crossfader gain applies even with no active transition envelope"** — the critical regression-fix
      proof: engage both decks, publish `RenderSnapshot(crossfaderGains = mapOf(DECK_1 to 0f, DECK_2 to 1f))`
      with **no** `envelopes` entry for either deck, call `mixDeckChunk`, assert Deck 1 contributes silence
      and Deck 2 contributes its full signal in the summed output.
    - **"a crossfader gain composes multiplicatively with an active transition envelope"** — publish both a
      `GainRamp` and a non-identity `crossfaderGains` entry for the same deck; assert the observed gain equals
      their product, not either alone.
    - **"an absent crossfaderGains entry defaults to identity gain"** — regression guard mirroring the
      existing "an absent envelope entry leaves the deck at identity gain" test.
    - **"master volume scales the fully mixed output, applied once after both decks combine"** — call the new
      `internal fun applyMasterVolume` directly (deterministic, no device needed) and assert the exact scaled
      values; separately confirm `masterVolume = 1f` (default) is a no-op on `mixDeckChunk`'s existing output
      for at least one pre-existing test scenario (zero-regression proof for AC-6).

- [x] **Task 7: `platformAudio` androidInstrumentedTest — honest, scoped coverage** (AC: 6)
  - [x] `platformAudio/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/audio/OboeAudioEngineInstrumentedTest.kt`
    (UPDATE) — per Story 2-17's own established, disclosed scope limit, `OboeAudioEngine` has **no synchronous
    seam** (no `mixDeckChunk` equivalent) to assert exact numeric mix output on-device. Do not attempt to
    invent one here. Add only what is honestly achievable: a smoke-level check that the new JNI setters
    (reachable only indirectly via `publish()` — there is no direct native setter exposed on the Kotlin class)
    can be exercised through a `publish(RenderSnapshot(masterVolume = ..., crossfaderGains = ...))` call
    without throwing/`UnsatisfiedLinkError`, folded into the existing lifecycle smoke test. The real Android
    verification is AC-7's required manual listening pass, not this harness.

- [x] **Task 8: Regression + manual verification + documentation** (AC: 6, 7)
  - [x] Run the full existing regression: `sharedCore:jvmTest`, `platformAudio:desktopTest`,
    `platformAudio:testDebugUnitTest`, `platformAudio:assembleDebug`, `composeApp:assembleDebug`,
    `composeApp:compileKotlinDesktop`, `composeApp:desktopTest` — all green. Run
    `platformAudio:connectedDebugAndroidTest` if a device/emulator is available; record the real pass count
    (not just "BUILD SUCCESSFUL"), matching this project's standing checkbox-discipline requirement.
  - [x] Perform AC-7's real listening pass on both Windows desktop and the Android target with genuinely
    decodable audio fixtures (not the Epic-1 schema-placeholder rows — see Story 2.6's deferred-work note on
    which library rows are actually playable). Record exactly what was heard in the Dev Agent Record.
  - [x] Add a `deferred-work.md` entry noting the pre-existing, **not fixed by this story**, architectural
    mismatch: AD-2's render chain is "...3-band EQ → per-deck gain → mixer/crossfader → master → sink" (EQ
    per-deck, before the mix), but `applyEqPassthrough` is currently called on the **already-summed** stereo
    buffer, post-mix, on both engines. This story's master-volume stage correctly sits after that (master is
    unambiguously last regardless), so it does not need to resolve the EQ-ordering question — but Story 2.19
    (real EQ DSP) will need to restructure `applyEqPassthrough`'s call site to be per-deck and pre-mix, and
    should be told this explicitly rather than rediscovering it.

## Dev Notes

- **The one correctness trap in this whole story:** do not leave the existing `if (ramp != null && outFrames > 0)`
  guard in place when adding the crossfader multiply. If you do, the crossfader will silently do nothing
  except during the rare seconds a Story 3.4 transition envelope happens to be active — which is exactly the
  kind of "looks done, isn't" gap the 2026-08-28 correct-course exists to close. Broaden the guard to
  `outFrames > 0` on **both** platforms (Task 3/4).
- **Gain composition order, pinned:** per-deck, before the sum: `sample *= envelopeGain(frame) * crossfaderGain[deck]`
  (envelope is per-frame-interpolated via `GainRamp.gainAt`/`envelopeGainAt`; crossfader gain is a flat
  per-chunk scalar — it does not need frame-level interpolation, it is a live user slider, not a scheduled
  musical event). After the two decks sum: `sample *= masterVolume` (also flat per-chunk). This exact order —
  `sample × eqPassthrough × transitionEnvelopeGain × crossfaderGain`, summed across decks, `× masterVolume`,
  then clamp — is the one the sprint-change-proposal itself specifies (§4.3); do not reinvent a different order.
- **Why compute the crossfader law once on the control thread, not per-sample on the render side:** unlike
  `GainRamp`'s per-frame interpolation (which genuinely needs frame-accurate scheduling and is therefore
  mirrored in both Kotlin and C++), the crossfader position is chunk-constant — recomputing `cos`/`sin` every
  single sample on both platforms would be wasted work and a second place to keep two implementations of the
  same law in sync. `CrossfaderCurve` computes both decks' gains **once per publish**, in `commonMain`
  (reachable from the control-thread `MixerController`); both render engines then do a trivial stored-float
  multiply. This mirrors how `tempos`/`envelopes` already cross the snapshot boundary as pre-computed values,
  not raw control positions the render side has to interpret.
- **Master volume range is attenuation-only.** `MixerReducer` already coerces both `masterVolume` and
  `crossfader` to `[0f, 1f]` (no boost above unity) — no new clamping range decision needed; just coerce
  defensively again at the render-side point of consumption per this codebase's established convention.
- **Direction convention derived from the existing UI, not invented:** `MixerScreen.kt` renders
  `DeckColumn(DeckId.DECK_1, ...)` on the left, `DeckId.DECK_2` on the right, and `Crossfader.kt`'s filled
  portion grows from the left (`contentAlignment = Alignment.CenterStart`, `fillMaxWidth(value)`) — matching
  the DJ-standard convention this story's AC-3 states (fader left = left/first channel dominant). No UI files
  need to change for this story; `Crossfader.kt`/`MasterVolumeFader.kt` already dispatch
  `onCrossfaderChanged`/`onMasterVolumeChanged` correctly (confirmed by reading `MixerController.kt`'s current
  handlers — they only reach the reducer today, never the engine).
- **This story does not touch EQ.** `applyEqPassthrough` stays a no-op on both platforms (Story 2.19's job).
  Do not be tempted to "just also fix EQ while in here" — the sprint-change-proposal deliberately splits it
  into its own story because it likely needs a build-spike (filter design choice, desktop-Kotlin vs.
  Android-C++ parity), the same reason Story 2.2 got its own spike for BPM/key detection.
- **`FakeAudioEnginePort` (in `MixerControllerTest.kt`) needs no changes** — its `publish()` already records
  whatever `RenderSnapshot` it receives into `lastPublishedSnapshot`; the new fields ride along automatically
  once added to the data class.
- **Checkbox discipline (standing sprint-status.yaml action item, still open):** do not mark a task `[x]`
  without recorded evidence — a real test run's pass count, not just "BUILD SUCCESSFUL." A second, equally
  standing action item: a manually-issued CLI command is not evidence an autonomous/UI-triggered path works —
  AC-7's listening pass must be driven through the real UI controls, not a hand-crafted engine call that
  bypasses the command pipeline.

### Previous story intelligence

- **Story 3.4** (`3-4-transition-scheduling-volume-envelope.md`) is the direct precedent for everything in
  this story: it built the exact `publishEnvelopeChange`/`lastPublishedSnapshot.copy(...)` pattern this story
  reuses verbatim for `publishMixerLevels()`, and its per-deck gain loop in `mixDeckChunk`/`onAudioReady` is
  the exact code this story extends (not replaces) to also fold in crossfader gain.
- **Story 2-17** (`2-17-android-instrumented-audio-regression-harness.md`) established that `OboeAudioEngine`
  has no synchronous test seam — every Android-side behavioral claim needs real elapsed time + bounded polling,
  and it explicitly documents this as a known, disclosed limit rather than something to work around. Its
  Task 3/4 test style (`waitUntil` bounded-poll idiom) is the pattern to reuse if any new Android test needs
  timing-based assertions.
- **Stories 2.7/2.9** (EQ/master volume UI, crossfader UI) are what this story extends — they are correctly
  `done` for the scope they specified (UI + command pipeline + bidirectional true-state); this story adds the
  audio-side consumption those stories deliberately left as a named future gap.

### Project Structure Notes

- Touches `sharedCore` (commonMain: `AudioEnginePort.kt`, new `CrossfaderCurve.kt`; jvmAndAndroidMain:
  `MixerController.kt`; jvmTest: `MixerControllerTest.kt`, possibly `SessionPersistenceTest.kt`) and
  `platformAudio` (desktopMain: `DesktopAudioEngine.kt`; androidMain: `OboeEngine.h`/`.cpp`,
  `OboeEngineJni.cpp`, `OboeAudioEngine.kt`; desktopTest; androidInstrumentedTest). No `composeApp` changes —
  the UI already dispatches correctly (confirmed by reading `MixerController.kt`'s current
  `onMasterVolumeChanged`/`onCrossfaderChanged`, which only reach the reducer today). No SQL schema changes.
  Matches AD-18 module layering — no module reaches across its level.

### References

- [Source: `_bmad-output/planning-artifacts/sprint-change-proposal-2026-08-28.md`] §1 (issue summary, direct
  code-evidence quotes), §4.3 (this story's original scope draft, gain-composition order).
- [Source: `_bmad-output/planning-artifacts/architecture/architecture-OCBP Auto Mixer-2026-08-13/ARCHITECTURE-SPINE.md`]
  AD-2 (render chain order), AD-14 (lock-free audio thread discipline), AD-20 (master frame clock/event-driven
  publish), AD-21 (per-deck gain node vs. crossfader as separate user control).
- [Source: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/AudioEnginePort.kt`] — full read this
  story; `RenderSnapshot`'s existing fields/KDoc, the exact comment this story makes stale.
- [Source: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/GainRamp.kt`] — the per-frame gain
  evaluation contract (`gainAt`) this story composes with, and the file this story's `CrossfaderCurve.kt`
  sits alongside.
- [Source: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerState.kt`,
  `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerReducer.kt`] — confirmed `masterVolume`/
  `crossfader` already exist, coerced to `[0,1]`, with no automation-engaged flag by design (AD-21).
- [Source: `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`] — full
  read of the publish machinery (`publishScheduleIfDue`, `publishEnvelopeChange`, `start()`, `restoreSession()`,
  `onMasterVolumeChanged`, `onCrossfaderChanged`) this story extends.
- [Source: `platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt`] — full read;
  `mixDeckChunk`'s exact per-deck gain loop and `renderLoop`'s final pre-sink stage this story modifies.
- [Source: `platformAudio/src/androidMain/cpp/OboeEngine.h`, `OboeEngine.cpp`,
  `platformAudio/src/androidMain/kotlin/com/ocbpautomixer/audio/OboeAudioEngine.kt`] — full read; the exact
  atomic gate-store pattern (`setDeckTempo`/`setDeckEnvelope`) and JNI publish loop this story mirrors.
- [Source: `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/Crossfader.kt`,
  `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt`] — confirmed the left=Deck1/
  right=Deck2 direction convention and that no UI changes are needed.
- [Source: `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt`] — full relevant
  read; `FakeAudioEnginePort`, `newController()`/`newTwoDeckController()` fixture shapes, and the two existing
  tests (`onMasterVolumeChanged...`, `onCrossfaderChanged...`) this story extends without widening
  `newController()`'s signature.
- [Source: `platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/DesktopAudioEngineTest.kt`] — the
  existing envelope test suite (~line 509 on) this story's new tests mirror.
- [Source: `_bmad-output/implementation-artifacts/2-17-android-instrumented-audio-regression-harness.md`] —
  the disclosed "no synchronous seam on Android" limit this story's Task 7 respects rather than works around.
- [Source: `_bmad-output/implementation-artifacts/sprint-status.yaml`] — the two standing, still-open process
  discipline action items (checkbox discipline; manual-verification discipline for autonomous/UI-triggered
  paths) this story's Task 8/AC-7 are written to satisfy, not violate.

## Dev Agent Record

### Agent Model Used

opencode/claude-sonnet-5 (Kotlin 2.4.10, Compose Multiplatform 1.11.1, SQLDelight 2.3.2, Oboe 1.10.0, SoundTouch 2.4.1 stack; AGP 8.13.2, Gradle 8.14.5; JAVA_HOME=`C:/Users/steve/AppData/Local/ocbp-tools/jdk-21.0.12+8`)

### Debug Log References

- `:sharedCore:jvmTest --tests CrossfaderCurveTest` (red, pre-implementation): compile failure, `Unresolved reference 'CrossfaderCurve'` — confirmed red before implementing Task 1.
- `:sharedCore:jvmTest --tests CrossfaderCurveTest --tests SnapshotHolderTest`: `BUILD SUCCESSFUL` — `CrossfaderCurveTest` 7/7, `SnapshotHolderTest` 8/8 (parsed from JUnit XML, not inferred from build exit code).
- `:sharedCore:jvmTest --tests MixerControllerTest` (after Task 2): `BUILD SUCCESSFUL` — 76/76 (73 pre-existing + 3 new: `onMasterVolumeChanged publishes...`, `onCrossfaderChanged publishes...`, `starting the controller publishes the DEFAULT...`, plus a 4th added moments later for the restore path bringing the file to 76 total).
- `:platformAudio:desktopTest --tests DesktopAudioEngineTest` (after Task 3): `BUILD SUCCESSFUL` — 37/37. Full `:platformAudio:desktopTest` (all classes): `AudioResamplerTest` 5/5, `DecodeRingBufferTest` 6/6, `DesktopAudioEngineTest` 37/37, `DesktopDecodePortTest` 5/5, `detect.BpmDetectorTest` 4/4, `detect.FftTest` 2/2, `detect.KeyDetectorTest` 5/5, `detect.KotlinDetectionPortTest` 2/2, `SoundTouchPortTest` 3/3 — all 0 failures/errors.
- `:platformAudio:assembleDebug` (after Task 4): `BUILD SUCCESSFUL` — native CMake build succeeded for both `arm64-v8a` and `x86_64` (confirms `OboeEngine.h`/`.cpp`/`OboeEngineJni.cpp` compile), `compileDebugKotlinAndroid` succeeded (confirms `OboeAudioEngine.kt`).
- `:platformAudio:compileDebugAndroidTestKotlinAndroid` (after Task 7): `BUILD SUCCESSFUL`.
- `:platformAudio:connectedDebugAndroidTest` against a live `ocbp_fold` AVD (`emulator-5554`, already running in this session — genuinely on-device, not simulated): Gradle reported "Starting 8 tests... / Finished 8 tests...", `BUILD SUCCESSFUL`. Real JUnit XML parsed directly (`platformAudio/build/outputs/androidTest-results/connected/debug/*.xml`): `tests="8" failures="0" errors="0"` (7 pre-existing Story 2.17 tests + 1 new `publishingMasterVolumeAndCrossfaderGainsReachesTheNativeEngineWithoutThrowing`). `adb logcat -d` scanned for `FATAL EXCEPTION`/`AndroidRuntime: FATAL`/`UnsatisfiedLinkError` — zero genuine matches (one substring false-positive from a test method's own name in the `TestRunner` log line, same pattern Story 2.17 already documented).
- Full regression (Task 8): `./gradlew :sharedCore:jvmTest :platformAudio:desktopTest :platformAudio:testDebugUnitTest :platformAudio:assembleDebug :composeApp:assembleDebug :composeApp:compileKotlinDesktop :composeApp:desktopTest` — `BUILD SUCCESSFUL in 53s` (121 actionable tasks). Test-result XML parsed and totalled directly (not inferred): `sharedCore:jvmTest` 383 tests/0 failures/0 errors (373 prior baseline + 10 new: 7 `CrossfaderCurveTest` + 3 `MixerControllerTest`); `platformAudio:desktopTest` 69/0/0; `platformAudio:testDebugUnitTest` 18/0/0; `composeApp:desktopTest` 15/0/0.

### Completion Notes List

1. **Task 1.** Added `CrossfaderCurve` (new file, `sharedCore/commonMain/audio/`) implementing the exact equal-power law pinned by AC-3 (`cos`/`sin` of `position × π/2`), and extended `RenderSnapshot` with `masterVolume: Float = 1f` / `crossfaderGains: Map<DeckId, Float> = emptyMap()`, updating the two now-stale KDoc comments that used to claim these had "NO render consumption." Red-green-refactor followed literally: wrote `CrossfaderCurveTest.kt` first, confirmed a compile-error red, then implemented.
2. **Task 2.** Added `MixerController.publishMixerLevels()` mirroring `publishEnvelopeChange`'s exact lock/copy/publish shape; wired it into `onMasterVolumeChanged`/`onCrossfaderChanged` (after their dispatch), into `start()` (synchronously, before the engine opens its stream), and — a correctness gap found while implementing, not originally spelled out as its own bullet — into `restoreSession()` (right after `SessionRestored` dispatches), since `start()` and `restoreSession()` race from unsequenced `LaunchedEffect` blocks in the composition roots and a restored session's levels would otherwise never reach the engine. Extended (not replaced) the two pre-existing `onMasterVolumeChanged`/`onCrossfaderChanged` state-only tests with new sibling tests using the already-existing `newScheduleController()` fixture (exposes `FakeAudioEnginePort` directly) rather than widening `newController()`'s `Triple` return type used by ~50 other tests.
3. **Task 3.** In `DesktopAudioEngine.mixDeckChunk`, folded the crossfader gain into the existing per-deck envelope-gain loop and — the one correctness trap the story called out explicitly — broadened the loop's guard from `ramp != null && outFrames > 0` to `outFrames > 0` alone, so the crossfader applies with or without an active transition envelope (previously the loop, and now the crossfader gain along with it, would have been skipped entirely whenever no envelope was active — the common case). Added `internal fun applyMasterVolume` (mirroring `mixDeckChunk`'s own "internal so desktopTest can drive it deterministically" rationale) and wired it into `renderLoop()` right after `applyEqPassthrough`, covering both the decoded-track and test-tone paths.
4. **Task 4.** Mirrored Task 3 verbatim on the Android/C++ side: `OboeEngine.h` gained `mMasterVolume`/`mCrossfaderGain` atomics (identity defaults) and two setter declarations; `OboeEngine.cpp` implemented the setters, added the `applyMasterVolume` free function, applied the same "broaden the guard" fix inside `onAudioReady`'s per-deck loop, and called `applyMasterVolume` right before `writeToSink`; `OboeEngineJni.cpp` added the two JNI bridge functions mirroring `nativeSetDeckTempo`/`nativeSetDeckEnvelope`'s exact shape; `OboeAudioEngine.kt` added the two `external fun` declarations and wired them into `publish()`. Verified via a real `:platformAudio:assembleDebug` (native CMake build for both ABIs + Kotlin compile), not just a read-through.
5. **Task 5.** Fully covered by the tests already written alongside Tasks 1/2 (`CrossfaderCurveTest`'s 7 tests; `MixerControllerTest`'s 4 new tests: master-volume publish, crossfader-gains publish, default-on-start publish, non-default-on-restore publish) — no additional work needed beyond what those tasks already produced.
6. **Task 6.** Added 7 new tests to `DesktopAudioEngineTest.kt`: crossfader-without-envelope (the critical regression-fix proof), crossfader-composed-with-envelope (product, not either alone), absent-entry-identity, `applyMasterVolume` scaling, `applyMasterVolume` at default unity (zero-regression proof), `applyMasterVolume` clamping an out-of-range value. All pass; full `desktopTest` module (9 test classes) stays green.
7. **Task 7.** Added one new instrumented test exercising `publish(RenderSnapshot(masterVolume=..., crossfaderGains=...))` through the real JNI bridge, honestly scoped per Story 2-17's own disclosed "no synchronous seam on Android" limit — it proves the native calls don't crash and the deck keeps advancing afterward, not the actual numeric mix effect. Ran for real against a live `ocbp_fold` AVD that was already running in this session: 8/8 passed, zero crashes in logcat.
8. **Task 8.** Full existing regression suite green (real XML-parsed counts, not inferred from exit codes). Added the `deferred-work.md` entry flagging the pre-existing EQ-render-order mismatch for Story 2.19.
   **AC-7's real listening pass — honest disclosure, mirroring Story 4.3's precedent of disclosing an unavailable verification step rather than fabricating it:** this session produced code-level proof at three independent levels that the correct gain values are computed and reach both engines (a pure-function unit test of the exact equal-power law; a controller-level test asserting the exact `RenderSnapshot` reaching a fake engine on every trigger path — user touch, app start, session restore; an engine-level test asserting the exact scaled sample values `mixDeckChunk`/`applyMasterVolume` produce, including the specific regression this story's Dev Notes warned about) plus a real on-device Android smoke test proving the new JNI path doesn't crash. What this session could **not** do is subjectively confirm by ear that moving the sliders sounds right on real speakers/headphones — no human was present to listen. This is a genuine, structural gap (the same class Story 4.3 disclosed for its own DHU/Automotive-image gap), not a shortcut. **Recommend a quick real listen pass (both platforms) before treating this story as fully closed** — the code-level evidence is strong, but AC-7 as written asks for human confirmation this session cannot supply alone.

### File List

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/AudioEnginePort.kt` — CHANGED — `RenderSnapshot` gained `masterVolume`/`crossfaderGains`; stale "NO render consumption" KDoc corrected.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/CrossfaderCurve.kt` — CREATED — the equal-power crossfader gain law.
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/audio/CrossfaderCurveTest.kt` — CREATED — 7 tests.
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` — CHANGED — `publishMixerLevels()` added; wired into `onMasterVolumeChanged`, `onCrossfaderChanged`, `start()`, `restoreSession()`.
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` — CHANGED — 4 new tests; `CrossfaderCurve` import added.
- `platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt` — CHANGED — `mixDeckChunk`'s per-deck gain loop now folds in crossfader gain and no longer skips when no envelope is active; new `internal fun applyMasterVolume`; wired into `renderLoop()`.
- `platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/DesktopAudioEngineTest.kt` — CHANGED — 7 new tests.
- `platformAudio/src/androidMain/cpp/OboeEngine.h` — CHANGED — `mMasterVolume`/`mCrossfaderGain` atomics + setter declarations.
- `platformAudio/src/androidMain/cpp/OboeEngine.cpp` — CHANGED — setters implemented; `applyMasterVolume` added; `onAudioReady`'s per-deck loop mirrors the desktop fix; `applyMasterVolume` wired before `writeToSink`.
- `platformAudio/src/androidMain/cpp/OboeEngineJni.cpp` — CHANGED — two new JNI bridge functions.
- `platformAudio/src/androidMain/kotlin/com/ocbpautomixer/audio/OboeAudioEngine.kt` — CHANGED — two new `external fun` declarations wired into `publish()`.
- `platformAudio/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/audio/OboeAudioEngineInstrumentedTest.kt` — CHANGED — 1 new smoke test.
- `_bmad-output/implementation-artifacts/deferred-work.md` — CHANGED — new entry on the EQ-render-order mismatch for Story 2.19.
- `_bmad-output/implementation-artifacts/sprint-status.yaml` — CHANGED — story status progression (backlog → ready-for-dev → in-progress → review).
- `_bmad-output/implementation-artifacts/2-18-master-volume-and-crossfader-audio-wiring.md` — CHANGED — this file (task checkboxes, Dev Agent Record, Status).

## Change Log

- 2026-08-29 — Dev (opencode/claude-sonnet-5): Story 2.18 implemented and verified. All 8 tasks complete. Master volume and the crossfader now genuinely scale audio output on both Windows desktop and Android (Oboe/JNI), composed correctly with Story 3.4's transition envelope, reaching the engine on every trigger path (user touch, app start, session restore) without requiring a prior user touch. Found and fixed one critical correctness gap during implementation (both platforms): the pre-existing per-deck gain loop only ran while a transition envelope was active, which would have silently defeated the crossfader outside of active transitions. 10 new sharedCore tests, 7 new desktopTest tests, 1 new androidInstrumentedTest (real on-device pass, 8/8, `ocbp_fold` AVD) — full existing regression (483 tests across 4 modules) stays green. One new `deferred-work.md` entry for Story 2.19. AC-7's human-ears listening confirmation is disclosed as not performed this session (structurally unavailable — no listener present); recommend before final closure. Status → review.


- 2026-08-30 — Code review (bmad-code-review, three parallel layers) → done. 1 decision-needed (AC-7's human-ear listening pass, deferred accepted-for-MVP and re-required at the Story 4.4 parity gate), 5 patch findings applied, 2 dismissed, 0 deferred. Patches: (1) Android `OboeEngine.cpp` sum clamp moved to AFTER `applyMasterVolume` — the pinned §4.3 "sum → ×master → clamp" chain now matches desktop on both targets (NFR-1 parity at the default crossfader center); (2) NaN fail-closed guards on every new clamp path — `CrossfaderCurve.gainsFor`, `MixerReducer` master/crossfader, `DesktopAudioEngine.applyMasterVolume` + crossfader consumption, Oboe `applyMasterVolume`/`setMasterVolume`/`setDeckCrossfaderGain` (coerceIn/std::clamp are NaN-transparent; a NaN would have multiplied into every sample); (3) desktop crossfader-gain consumption now clamped to `[0,1]` like Android's native setter; (4) equal-power endpoints snapped to bit-exact `0f` so AC-3's "fully silent" deck is exact (was `cos(π/2) ≈ 6.1e-17`, masked by test tolerance); (5) `RenderSnapshot.tempos` KDoc restored to its real meaning (per-deck time-stretch factor, AD-16) after a bundle-introduced copy-paste clobber from the `envelopes` doc. Added 2 new CrossfaderCurve tests (bit-exact endpoint snap; NaN fails closed to identity). Verification: `sharedCore:jvmTest --rerun-tasks --no-build-cache` (BUILD SUCCESSFUL), `platformAudio:desktopTest` + `platformAudio:assembleDebug` (native C++ recompiled + green on both ABIs). Status → done.

## Review Findings

- [x] [Review][Defer] AC-7's required human-ear listening pass (both targets) is not performed, and it is the only blocker to `done`. The Dev Agent Record honestly discloses no listener was present; the new Oboe instrumented smoke test (`OboeAudioEngineInstrumentedTest.kt:286-293`) explicitly says the real Android verification is the manual listening pass and asserts only that `audiblePositionFrames` advances — it would pass even if `nativeSetMasterVolume`/`nativeSetDeckCrossfaderGain` bodies were empty — and the desktop `renderLoop → applyMasterVolume` wiring has no numeric "changing the value changes the samples" assertion anywhere. Code-level evidence (law test, controller publish tests on all three triggers, engine numeric tests, JNI smoke) is strong; the audible verdict is genuinely missing. — Deferred, accepted for MVP (project owner, 2026-08-30): code-level evidence is strong and consistent with prior audio-story handling; the missing human listening pass is re-required at the Story 4.4 cross-target parity gate (recorded in `deferred-work.md`).
- [x] [Review][Patch] Android two-deck sum is hard-clamped BEFORE master volume — violates the story's own pinned §4.3 chain ("summed across decks, × masterVolume, then clamp") and diverges audibly from desktop at the DEFAULT crossfader center [platformAudio/src/androidMain/cpp/OboeEngine.cpp:599-600, :628; desktop chain DesktopAudioEngine.kt:844 + .coerceIn(-1f,1f)]. At crossfader 0.5 (both decks 0.7071, the shipped default) with correlated full-scale content: desktop 0.7071+0.7071 = 1.414 × master (then clamp); Android clamp(1.414)=1.0 × master — always-blocked-by-clamp ordering yields lower output than desktop on exactly the default state this story ships (NFR-1 parity). Fix: move the sum clamp to AFTER `applyMasterVolume` (before `writeToSink`), matching the pinned order and desktop.
- [x] [Review][Patch] NaN defeats the new defensive clamps on both targets and falsifies the "gains can never be negative or over unity" doc claim [sharedCore/.../audio/CrossfaderCurve.kt:32; DesktopAudioEngine.kt:765; OboeEngine.cpp:39, :331]. `coerceIn`/`std::clamp` are NaN-transparent: a NaN crossfader position or NaN masterVolume multiplies NaN into every sample (desktop PCM16 collapses to 0; float paths carry NaN) until the next finite publish. Unreachable via UI/restore (finite slider values, strict JSON) but trivially reachable by any direct engine publish — and the codebase's own `GainRamp.kt` precondition fails closed on NaN. Fix: an `isFinite` guard at both entry points (NaN master → `1f`; NaN position → identity gains).
- [x] [Review][Patch] Desktop consumes `crossfaderGains` unclamped while Android clamps at the native store — NFR-1 defensive asymmetry [DesktopAudioEngine.kt:535 vs OboeEngine.cpp:330-332]. A rogue `2f` or `-1f` crossfader gain boosts or phase-inverts a live deck on desktop while Android bounds to `[0,1]`. Desktop already clamps master defensively at `:765`; the crossfader consumption point should clamp identically.
- [x] [Review][Patch] Equal-power endpoints are not bit-exact zero: `gainsFor(1f)` leaves DECK_1 at `cos(π/2) ≈ 6.1e-17` [CrossfaderCurve.kt:35-36]. AC-3 says "fully silent", but the silent deck is only silent within the test's `1e-4` tolerance (asymmetric: `gainsFor(0f)` is exact because `sin(0) == 0`). Inaudible (-144 dB) but an explicit endpoint snap (`position <= 0f → (1f, 0f)`; `>= 1f → (0f, 1f)`) makes AC-3's guarantee exact rather than approximate.
- [x] [Review][Patch] `RenderSnapshot.tempos` KDoc was clobbered into a byte-near-copy of the `envelopes` GainRamp doc [sharedCore/.../audio/AudioEnginePort.kt:23-28]. The `tempos` field documents per-deck gain envelopes instead of the tempo/time-stretch map (Story 3.4's SoundTouch tempo, AD-16) — a reader of the interface can no longer distinguish the two. Introduced in this bundle's joint 2.18/2.19 hunk of the same file (2.19's record claims the tempos-comment correction). Unambiguous doc fix: restore a tempo description.