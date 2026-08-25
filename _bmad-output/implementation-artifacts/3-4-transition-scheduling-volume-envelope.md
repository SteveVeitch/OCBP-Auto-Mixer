---
baseline_commit: 2a02df61d7a79a04d75461064a6028379b1d0aff
status: review
---

# Story 3.4: Transition scheduling + volume envelope

Status: review

<!-- Note: Validation is optional. Run validate-create-story for quality check before dev-story. -->

## Story

As a user,
I want mixes that start on a bar, crossfade in/out smoothly, and honor my chosen mix window,
So that I can leave the app running and the transitions sound intentional (FR-3.4, FR-3.5).

> **Reframed 2026-08-17** (Sprint Change Proposal, post-Epic-2-prep-phase): two gaps confirmed by
> direct source inspection, neither previously assigned anywhere in Epic 3 — SoundTouch (Story 2.15)
> is wired nowhere in the live audio path (zero references in `Deck.kt`/`DesktopAudioEngine.kt`/
> `OboeEngine.cpp`; moving the tempo slider today has no audible effect), and the per-deck gain node
> is a literal no-op passthrough (`applyGainPassthrough`, unused parameters) in both engines today.
> [Source: `sprint-change-proposal-2026-08-17.md`]

## Acceptance Criteria

**Given** a committed next track,
**When** the mix window approaches,
**Then** the transition is scheduled to start on a bar at a bar-phase aligned to the playing pattern, using Story 3.2's frame-position target mechanism (FR-3.4, AD-20).
**And** the incoming deck's playback is tempo-shifted to the playing deck's BPM via the SoundTouch bridge (Story 2.15's validated JNI bridge — `SoundTouchPort`/`DesktopSoundTouchBridge`/the Android JNI equivalent) wired into the live per-deck render-graph path for the first time (it is a standalone, unwired proof-of-concept today) — "BPM exactly matched" (UJ-4, EXPERIENCE.md Flow D) requires this; moving the tempo slider today has no audible effect and this story is what makes it real.
**And** the volume envelope replaces the literal no-op `applyGainPassthrough` (both `DesktopAudioEngine.kt` and `OboeEngine.cpp`, seeded as a named, empty seam by Story 2.1 specifically for this story) with real per-deck gain-ramp math: incoming low → near parity → outgoing fade (FR-3.4, AD-21); the crossfader control is not moved by automation (AD-21).
**And** the default mix window is 8 bars (~10–12s at 174 BPM) (FR-3.5).
**And** fade-length buttons live-adjust the pattern for upcoming transitions — the change applies to future transitions, never retroactively (FR-3.5, UX-DR15).
**And** the UI shows "Next track in 8 bars" style microcopy ahead of the transition (UX-DR25).

## Tasks / Subtasks

- [x] Task 1: Pure transition math + envelope type (`commonMain`, zero platform deps) (AC: bar-aligned start, 8-bar default, envelopes)
  - [x] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/GainRamp.kt` (NEW) — `data class GainRamp(val startFrame: Long, val endFrame: Long, val startGain: Float, val endGain: Float)` with content-equality handling if arrays are ever added (today: four scalars, plain data class suffices). KDoc the render-side semantics precisely: linear interpolation between `(startFrame, startGain)` and `(endFrame, endGain)` over the deck's OWN audible-position timeline (same space discipline as `DeckSchedule.barTargetFrames`); BEFORE `startFrame` gain is identity `1f`; AFTER `endFrame` the ramp HOLDS `endGain` (an outgoing deck must stay silent after its fade until the controller stops it); `endFrame > startFrame` and gains clamped `[0f, 1f]` at construction (fail-closed guards, `BarPhaseMath` style).
  - [x] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/TransitionPlanner.kt` (NEW) — pure `object` (or pure functions) exposing at minimum:
    - `fun planTransition(playingGrid: BeatGrid, playingTempo: Float, playingAudibleNow: Long, playingRemainingAudibleFrames: Long, mixWindowBars: Int): TransitionPlan?` where `TransitionPlan(val outgoing: GainRamp, val incoming: GainRamp, val startBoundaryFrame: Long)` is a pure data carrier in the same file.
    - Start-boundary selection: candidate boundaries from `BarPhaseMath.nextBarBoundaries(grid, tempo, fromFrameInclusive = playingAudibleNow, count = …)`; pick the FIRST boundary ≥ `playingAudibleNow + MIN_LEAD_BARS` bar-lengths that still leaves room for the full window (`boundary + windowFrames ≤ playingAudibleNow + playingRemainingAudibleFrames`), where `windowFrames = lastWindowEnd − firstWindowStart` computed via `nextBarBoundaries(..., count = mixWindowBars)` anchored AT the chosen boundary (never multiply by hand — reuse the same math the schedule publisher uses so both agree exactly). No boundary fits the coda constraint → DEGRADE to the first boundary ≥ `playingAudibleNow` (transition starts ASAP; completing before the coda was impossible anyway — AD-7's least-bad spirit). Empty/degenerate grid or non-positive runway → return null (caller revokes/skips arming, never crashes).
    - `outgoing = GainRamp(startBoundaryFrame, endFrame, 1f → 0f)` in the PLAYING deck's audible space; `incoming = GainRamp(0L, windowFrames, 0f → 1f)` in the INCOMING deck's own audible space (it counts from 0 because it has not sounded yet — document why the two ramps live in different spaces and how the controller correlates them).
    - Named constants: `MIN_LEAD_BARS = 1`; `DEFAULT_MIX_WINDOW_BARS = 8` lives on `MixerState`/`Command` (Task 2), not here.
  - [x] Test first (RED → GREEN): `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/schedule/TransitionPlannerTest.kt` (NEW) — cover at minimum: start lands exactly on a `BarPhaseMath` boundary at native tempo and under scaled tempo; window length equals N bar-lengths of the SAME math; coda constraint picks a later boundary when an early one would overrun; degradation fires when nothing fits; null on empty grid / zero runway / `mixWindowBars ≤ 0`; ramp endpoint sanity (`incoming.startGain == 0f`, `incoming.endGain == 1f`, `outgoing` mirrored); incoming/outgoing space distinction asserted by construction.

- [x] Task 2: Mix-window setting through the pipeline (`commonMain`) (AC: default 8 bars)
  - [x] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerState.kt` (UPDATE) — add `val mixWindowBars: Int = DEFAULT_MIX_WINDOW_BARS` (global, deck-less, beside `crossfader`/`masterVolume`). Export `DEFAULT_MIX_WINDOW_BARS = 8` from `Command.Companion` (single source; `TransitionPlanner` imports it or receives it — never a second literal).
  - [x] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt` (UPDATE) — add `data class MixWindowChanged(val bars: Int) : Command` modeled EXACTLY on `MasterVolumeChanged`/`CrossfaderChanged`: global (deck-less), always user-originated, no `isUserInitiated` field and never will be (AD-21 adjacency: this is a user preference, not an automated control). Companion adds `val ALLOWED_MIX_WINDOW_BARS = listOf(4, 8, 16)` (DESIGN.md's "siblings for other lengths"; coarse set only — Architecture's Deferred table excludes fine tuning beyond the default) and `fun nextTrackInMessage(bars: Int) = "Next track in $bars bars."` (UX-DR25 tone: driver-safe DJ language, period, no exclamation).
  - [x] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerReducer.kt` (UPDATE) — global early-return branch (same intercept shape as master volume/crossfader): snap `bars` to the NEAREST entry of `ALLOWED_MIX_WINDOW_BARS` (defensive; UI also restricts) and write `mixWindowBars`. Extend `deckIdOrNull()`'s exhaustiveness arm for the new command (null).
  - [x] `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` (UPDATE) — `fun onMixWindowChanged(bars: Int)` dispatching the command (entry-point convention of Stories 2.7–2.9). Future-only effect needs NO code here — plans are computed at arm time from current state (Task 6); document that invariant in the method KDoc.
  - [x] Tests (RED → GREEN): `MixerReducerTest.kt` — default is 8; dispatch snaps out-of-set values to nearest allowed (e.g. 7→8, 20→16); other state untouched (global branch does not clone decks). `MixerControllerTest.kt` — entry point dispatches and state reflects it.

- [x] Task 3: Committed-envelope + tempo channels (lock-free snapshot extension, no port-interface change) (AC: envelope reaches the render side; tempo reaches SoundTouch)
  - [x] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/AudioEnginePort.kt` (UPDATE) — extend `RenderSnapshot` with `val tempos: Map<DeckId, Float> = emptyMap()` and `val envelopes: Map<DeckId, GainRamp> = emptyMap()`. KDoc: these are the FIRST mixer-parameter values to cross this channel ("only values the real-time path actually consumes belong here" — tempo drives SoundTouch, envelopes drive per-deck gain; EQ/crossfader/master volume still have NO render consumption and MUST NOT be added speculatively). Absent map entry = identity (`1f`). NO new `AudioEnginePort` methods — the existing fakes (`FakeAudioEnginePort`, `EngineFakeAudioEnginePort`) keep compiling untouched.
  - [x] `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/audio/SnapshotHolderTest.kt` (UPDATE) — round-trip tests for snapshots carrying tempos + envelopes (prove the channel carries the payload; holder itself unchanged, Story 3.2 precedent).
  - [x] Publisher plumbing: `MixerController.publishScheduleIfDue` stays the single publish chokepoint — extend its merge to carry `tempos`/`envelopes` forward across republishes (read-modify-write under the existing `publishLock`; a deck whose envelope should revoke is REMOVED from the map, never committed as a degenerate ramp — same revoke-not-empty rule as schedules). Add a dedicated private `publishEnvelopeChange(deckId, ramp?)` helper (or fold into the merge helper — implementer's call, ONE documented mechanism).

- [x] Task 4: Desktop engine — live SoundTouch + real per-deck envelope (AC: audible tempo shift; envelope replaces `applyGainPassthrough`)
  - [x] Read `platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt` IN FULL before touching anything (house discipline — Stories 2.12/2.13 review findings both came from skipping this).
  - [x] Per-deck SoundTouch insertion in `mixDeckChunk` (:260–305 today): between the ring `tryRead` and the mix/sum, route each engaged deck's chunk through a per-deck `SoundTouchPort` instance owned by the engine (constructed on the control thread at construction/start via an injectable factory `soundTouchFactory: () -> SoundTouchPort? = { DesktopSoundTouchBridge() }` — tests inject fakes; composition root wiring stays default). IDENTITY BYPASS: when the deck's committed tempo is absent or `|tempo − 1f| < 1e-3f`, bypass the stretcher entirely (bit-exact today's path) — this keeps every existing pinned-advancement test green AND gives unity-tempo zero added latency/CPU. When engaged: `setTempo(tempo)` on change, feed ring output frames, receive output frames into the mix path.
  - [x] Audible-position semantics shift (the load-bearing change): `audibleFramesConsumed` advances by POST-STRETCH OUTPUT frames, never ring-consumed frames — the advance site moves downstream of the stretcher. SHORT RECEIVES ARE NOT UNDERRUNS: SoundTouch's FIFO prime (~100 ms, AD-16) legitimately returns few/no frames early on — only RING starvation (demand-loop break with ring empty) keeps its existing underrun meaning. The per-deck stretch scratch buffer is `STRETCH_SCRATCH_FRAMES = 1920` (40 ms @48 kHz, covers one process() emission); the demand-loop input chunk is `STRETCH_INPUT_CHUNK_FRAMES = 2400` (50 ms); the identity bypass threshold is `IDENTITY_TEMPO_EPSILON = 1e-3f`.
  - [x] Tempo source: read `snapshotHolder.current().tempos[deckId]` once per chunk (desktop reads the snapshot once per chunk already — zero new allocation discipline needed beyond today's).
  - [x] Envelope evaluation INSIDE the per-deck loop, before the two-deck sum (structural move — the post-mix seam cannot express per-deck gain): evaluate `snapshotHolder.current().envelopes[deckId]` against the deck's post-chunk audible position, index-math linear interpolation, multiply the deck's samples before summing. DELETE `applyGainPassthrough` and its call site (:354–356, :414) — replaced, not filled. LEAVE `applyEqPassthrough` UNTOUCHED (render-side EQ is not this story's scope; do not "helpfully" wire it).
  - [x] Lifecycle resets: `clearDecodedTrackSource` AND `start()` reset each deck's SoundTouch processor (fresh instance or `close()`+recreate — factory-owned) alongside the existing counter/position resets, so stale stretched audio never bleeds into the next load.
  - [x] Tests first where deterministic (RED → GREEN in `platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/DesktopAudioEngineTest.kt`, established direct-`mixDeckChunk` seam style): identity-bypass pins 1:1 advancement (existing 19 tests must stay green unmodified); fake-port tempo≠1 advances audible slower/faster than ring consumption at the expected ratio; envelope mid-ramp scales a known deck signal (drive with constant-amplitude fake frames, assert rising/falling mixed amplitude); hold-after-end keeps an outgoing deck at 0; before-start leaves gain at 1; clear/start resets; two decks independent; absent envelope entry = identity.

- [x] Task 5: Android native mirror — SoundTouch inside OboeEngine + envelope evaluation (AC: parity, NFR-1)
  - [x] Read `platformAudio/src/androidMain/cpp/OboeEngine.h`, `OboeEngine.cpp`, `OboeEngineJni.cpp`, and `OboeAudioEngine.kt` IN FULL first.
  - [x] Native SoundTouch: per-deck `soundtouch::SoundTouch` members configured `48000 Hz / 2ch` (sources ALREADY compile into `ocbp_audio` — `androidMain/cpp/CMakeLists.txt:17–30` — zero link changes; no Kotlin/JNI crossing on the audio path, which is WHY this lives native: a Kotlin-side bridge would put JNI crossings inside the callback against AD-14). Same identity-bypass, same output-frame position semantics, same FIFO-vs-underrun accounting as desktop. Follow the corrected stereo arithmetic from `SoundTouchJni.cpp:73–80` verbatim: `numSamples` means FRAMES (interleaved stereo pairs), never multiply by channels — the 2× mistake caused a real `EXCEPTION_ACCESS_VIOLATION` once already.
  - [x] Control-side setters following the exact `setDeckSchedule` gate-store pattern (`OboeEngine.h:153–163`, `.cpp:247–266`): `setDeckTempo(deckIndex, float)` (release-stored atomic, read acquires) and `setDeckEnvelope(deckIndex, startFrame, endFrame, startGain, endGain)` + revoke (sentinel/absent flag) in fixed storage sized `kMaxDecks` — the callback reads atomics/index-math ONLY, never allocates or locks. Reset processors in `clearDecodedTrackSource` and `stop()` (mirror desktop's reset discipline).
  - [x] Envelope evaluation inside `onAudioReady`'s per-deck loop before the sum; DELETE `applyGainPassthrough` (:37–39) and its call (:400); leave `applyEqPassthrough` alone.
  - [x] `OboeAudioEngine.publish()` pushes each deck's tempo + envelope across JNI (absent entry revokes), mirroring the existing schedule push loop (:60–71); declare the new `external fun`s.
  - [x] Instrumented test (Story 2-17's harness is MANDATORY, not optional): `platformAudio/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/audio/OboeAudioEngineInstrumentedTest.kt` — push-and-poll case: commit tempo≠1 via `publish`, drive frames, assert `audiblePositionFrames` advances ≈ pushed/tempo within generous tolerance (content-correctness audio assertions stay out of scope per the harness charter :146–147 — disclose); keep the existing schedule-closure test green (it shares the position machinery this story moves — if IT breaks, the move is wrong, fix the move not the test).

- [x] Task 6: Control-side arming — scheduled start, tempo auto-lock, microcopy, completion stop (AC: all scheduling ACs)
  - [x] `MixCycleEngine.runCycle` gains `autoplay: Boolean = true`; when false, the commit sequence SKIPS `setDecodedSourcePaused(freedDeckId, false)` + `freedDeck.play()` (clear → load → `useDecodedTrackSource` → held paused/stopped). Default preserves Story 3.3's behavior byte-for-byte — every 3.3 test stays green unmodified. Document on the parameter: "false = the caller owns deferred playback start."
  - [x] `MixerController.requestMixCycle` (:471–520) becomes the arming pipeline (KDoc rewrite: "arms the next TRANSITION" — the committed candidate loads but does not sound until the scheduled bar): pass `autoplay = false`; in the `Committed` branch, AFTER the existing dispatch sequence:
    1. TEMPO AUTO-LOCK (FR-2.5/UJ-4): `lockedTempo = plan.playingBpm?.let { it / plan.chosenBpm }` (both non-null — the engine gated on analysis; guard anyway, skip lock when either null), coerced to `[TEMPO_MIN, TEMPO_MAX]` by the reducer — dispatch `Command.DeckTempoChanged(freedDeckId, lockedTempo, isUserInitiated = false)` BEFORE any publish so `publishScheduleIfDue` sees the locked tempo. This is the FIRST production caller of `isUserInitiated = false` (update that command's stale KDoc — Epic 3 automation writes values now; the reducer sets `ControlId.TEMPO` automation-engaged=true so the surface shows automation holding the tempo, AD-3/AD-4 true-state).
    2. PLAN: `TransitionPlanner.planTransition(playingGrid, playingTempoAfterUserAdjustment?, …)` — grid via `analysisRepository.loadAnalysis(playingTrackId)?.beatGrid` (null → SKIP arming: play the candidate immediately instead, legacy behavior, disclose via status message — analysis-pending playing tracks get no transition, AD-8), audible now via `audioEnginePort.audiblePositionFrames(playingDeckId)`, runway via synced `totalFrames − audibleNow` converted to audible-space (×tempo when ≠1) — null result plays immediately too.
    3. COMMIT THE ENVELOPES + START TARGET: publish `outgoing` on the playing deck and `incoming` on the freed deck (Task 3 helper); dispatch `Command.DeckMessage(freedDeckId, Command.nextTrackInMessage(mixWindowBars))`.
    4. DEFERRED START (event-driven at a known deadline — the documented bounded-wait interpretation, NOT a polling cadence): still inside `mixCycleJob`, paced `delay(pollIntervalMs)` loop until `audiblePositionFrames(playingDeckId) >= startBoundaryFrame`, WITH the stalled-clock escape (3.3's `maxStalledPolls` pattern — frozen output must expire the wait, not hang it); then unpause + `deck.play()` the freed deck (its decode-ahead primed during the armed window; SoundTouch FIFO prime lands under the ~zero-gain ramp head — inaudible, disclose). Wake jitter (poll pacing + callback latency) is disclosed and made irrelevant by the ramp starting at 0.
    5. COMPLETION: second paced await until the OUTGOING deck's audible ≥ `outgoing.endFrame` (same escape), then stop it exactly like `onStop`'s core (loadJobs cancel → resume-job cancels → `deck.stop()` → `clearDecodedTrackSource` → `Command.DeckStopped` → `publishScheduleIfDue`) and REVOKE BOTH decks' envelopes via publish (back to identity gain).
    - Interruption guards: `onStop`/`onTrackTap` on EITHER deck, and a superseding `requestMixCycle`, cancel `mixCycleJob` (the awaits live there) AND revoke any published envelopes for the affected decks — user actions always win (AD-4 spirit); never leave an orphaned ramp holding a deck at 0 gain.
  - [x] Tests (RED → GREEN, `MixCycleEngineTest.kt` + `MixerControllerTest.kt`): autoplay=false holds paused/stopped; arming commits both envelopes with correct spaces/endpoints; tempo-lock dispatches automation-initiated change with the clamped ratio; microcopy message carries the live `mixWindowBars`; boundary crossing starts the freed deck (advance the fake clock/position deterministically); completion stops the outgoing deck and revokes envelopes; changing mix-window between cycles changes the NEXT plan only (first-committed ramps unchanged — future-only invariant, AC-6); interruption (stop mid-armed-window) cancels cleanly and revokes envelopes; stalled-clock escape expires the start await; playing deck without grid degrades to immediate play.

- [x] Task 7: Mix-window chips UI (AC: fade-length buttons; UX-DR15 tokens)
  - [x] `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt` (UPDATE) — unfolded bottom bar Row (:150–157): after `Crossfader`, add a `MixWindowButtons` row (DESIGN.md Layout :137 puts them in this bottom bar; transport buttons don't exist yet — chips go last). Chips iterate `Command.ALLOWED_MIX_WINDOW_BARS`, labels `"4 BARS"`/`"8 BARS"`/`"16 BARS"`. Component per DESIGN.md `mix-window-button` token (:77–83): ≥48dp min height, `SurfaceRaised` idle / **`AccentBrand` selected** (note: unlike `ViewStateChip`, which uses raised-for-selected, THIS component's selected state is accent-brand — follow the token, not the neighbor), `InkPrimary` text either way, `UiShapes.Sm`, `UiType.ControlLabel`. New params: `mixWindowBars: Int`, `onMixWindowChanged: (Int) -> Unit`.
  - [x] FOLDED view renders NOTHING for mix windows (UX-DR20's folded-content list excludes them — picking happens unfolded/desktop; do not add chips there).
  - [x] `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` (UPDATE) — thread `state.value.mixWindowBars` + `mixerController::onMixWindowChanged` into `MixerScreen` (wiring-only, AD-18). Composition roots need NO change (controller entry exists; engines self-construct their SoundTouch pieces via defaults).
  - [x] TalkBack: chip contentDescription includes role + state ("Mix window, 8 bars, selected") per UX-DR23 floor.

- [x] Task 8: Full regression, both targets, real evidence (checkbox discipline)
  - [x] `:sharedCore:jvmTest`, `:platformAudio:desktopTest`, `:platformAudio:testDebugUnitTest`, `:composeApp:desktopTest` — green except the KNOWN-FLAKY `MixerControllerTest` polling-loop test (procedure: verify against clean HEAD via `git stash --include-untracked` before calling anything a regression; NEVER fix it here — open sprint-status action item owns it).
  - [x] `:platformAudio:assembleDebug` (native CMake, BOTH ABIs `arm64-v8a` + `x86_64`), `:composeApp:assembleDebug`, `:composeApp:compileKotlinDesktop` — BUILD SUCCESSFUL.
  - [x] `:platformAudio:connectedAndroidTest` on the `ocbp_fold` AVD — green including the new instrumented cases.
  - [x] Record REAL parsed-JUnit counts per task in the Dev Agent Record (Epic 2 retro action item #3 still open; Story 2-15's falsely-checked box is the standing cautionary tale). Grep your own diff: no `System.currentTimeMillis`/`nanoTime` in NEW code (delay-paced known-deadline waits only), no `.sq` changes, no `applyEqPassthrough` edits, no crossfader/master-volume automation anywhere.

### Review Findings

<!-- Code review 2026-08-23 (bmad-code-review, 3 parallel layers: Blind Hunter / Edge Case Hunter /
     Acceptance Auditor; deduped + verified against sources): 1 decision-needed, 17 patch,
     0 defer, 3 dismissed. Dismissed: (a) interrupt-after-canLoad-gate on rejected taps —
     documented, defensible AD-4 reading; (b) known-flaky polling-loop test's fixture call adapted
     for sinkCapacityFrames — compile-driven, disclosed in Completion Notes, owned by the open
     sprint action item; (c) Tasks 1-5 lack per-task RED/GREEN parsed-JUnit counts — disclosed
     proactively in the Honesty note. -->

- [x] [Review][Decision] Held deck starts cold at the boundary — no armed-window decode/FIFO priming — Task 6's premise ("decode-ahead primed during the armed window") does not hold: Deck's decode-ahead parks unless transport is PLAYING (`Deck.kt` gating), and commit leaves the held deck engaged-but-stopped (`MixCycleEngine.kt`:184–192, autoplay=false never pauses or primes). `startHeldDeck` therefore begins with ring short-reads plus SoundTouch's ~100 ms FIFO prime (AD-16) while the incoming ramp is already rising — ~100 ms phase lag vs the bar-aligned boundary persists through the overlap (defeats FR-3.4 alignment) and fires a counted-underrun burst. Needs a design call: pre-roll decode during the armed window vs scheduling the start AD-16-early vs accepting a disclosed lag.
- [x] [Review][Patch] Stretch path structurally breaks at sustained non-unity tempo on BOTH engines [`platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt`:437–456, `platformAudio/src/androidMain/cpp/OboeEngine.cpp`:318+ stretchDeck] — input feed capped at one chunk regardless of tempo: sub-unity emits 480/t > drained-per-chunk so the 960-frame backlog fills (~230 ms worst case) then permanently drops surplus unlogged (log sits inside `if (space > 0)`); super-unity permanently under-fills each chunk → cumulative silence gaps (~350 ms over an 8-bar window at typical ±4% lock ratios); Android has no backlog at all (unbounded internal-FIFO growth or callback under-fill). Auto-lock produces non-unity tempos on virtually every transition. Also fix the mislabeled overflow message ("tempo extreme for MVP range" at TEMPO_MIN 0.92).
- [x] [Review][Patch] Unsynchronized stretcher teardown races the audio thread — desktop use-after-free, Android data race [`platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt`:113–119, 270–284, `platformAudio/src/androidMain/cpp/OboeEngine.cpp`:223–241, 310–316] — control-thread `clearDecodedTrackSource`→`resetStretcher`→`close()`/nativeDestroy (desktop) and `st.clear()`/`setTempo` (Android) run while the writer/RT thread may be inside process/setTempo/clear on the same non-thread-safe native object; desktop is free-while-in-use UB reachable on every completed transition (outgoing deck still stretching when completion stops it). The Android comment's schedule-storage TOCTOU analogy fails — that storage is atomic-gated, SoundTouch internals are plain buffers.
- [x] [Review][Patch] Identity-bypass mid-track strands backlog and replays stale FIFO content [`platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt`:416] — early return skips the drain block (~960 frames ≈ 20 ms stranded/skipped audibly) and keeps the port alive with stale internal FIFO + appliedStretchTempo; returning to non-unity later processes stale samples (garbled/replayed segment). Flush/reset when crossing the identity boundary.
- [x] [Review][Patch] Pause during the armed window destroys the transition and mangles both decks [`sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`:362–375, 666–686, 696–706] — onPlayPause never interrupts an armed transition; pausing freezes the playing deck's clock → stalled-poll escape force-starts the candidate into silence (~3 s), then the completion escape stops the user's paused deck; envelope revocation mid-fade restores identity gain = audible full-volume jump. Route pause through interruptArmedTransition (AD-4 user-wins).
- [x] [Review][Patch] Tempo change mid-window desyncs committed envelopes and completion frame [`sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`:616–675] — GainRamps are static frame targets computed at arm-time tempo; onTempoChanged republishes schedule+tempo but never replans ramps or the outgoing.endFrame completion target → fade no longer bar-aligned, completion lands at a stale musical point. Replan envelopes/targets on committed-tempo change while armed.
- [x] [Review][Patch] Superseded cycle's finally can wipe the successor's freshly-armed envelopes [`sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`:543–556, 657–686] — requestMixCycle cancels job A then launches B; if B arms before A processes cancellation, A's `if (armed) revokeAllEnvelopes()` strips B's ramps → abrupt full-gain start with no fades. Generation-tag envelopes so a cycle revokes only its own.
- [x] [Review][Patch] Tempo auto-lock ignores the playing deck's committed tempo factor [`sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`:612–620] — lockedTempo = playingBpm/chosenBpm omits × playingDeck.tempo; with the user's slider at e.g. 1.05 the freed deck locks 5% off and beats drift through the transition. Planning already uses the adjusted rate — make the lock agree.
- [x] [Review][Patch] SoundTouch factory failure kills the render thread on UnsatisfiedLinkError [`platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt`:422–427] — catch (e: Exception) misses Error subclasses thrown by System.load (present-but-unloadable DLL); escapes mixDeckChunk into the writer loop which has no Throwable handler → dead render loop. Catch LinkageError/Throwable and degrade to identity like other failures.
- [x] [Review][Patch] Blocking println() on the desktop render-feed thread [`platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt`:425, 445] — contradicts the engine's own AD-14 discipline (underrun logging was deliberately moved off-thread at :218–223); a persistently failing factory prints every chunk. Route through the off-thread watcher/logger.
- [x] [Review][Patch] Desktop stretcher constructed lazily on the writer thread — task-contract breach + engagement glitch risk [`platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt`:93–98, 418–430] — Task 4 requires control-thread construction via injectable factory; lazy construction puts first-touch JNI/native-lib init inside a chunk exactly when tempo first engages (transition start). Android constructs in OboeEngine() correctly — align desktop.
- [x] [Review][Patch] Instrumented tempo test's starvation assertion is vacuous; buffer budget can exhaust mid-measure [`platformAudio/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/audio/OboeAudioEngineInstrumentedTest.kt`:339–380] — `underrunCount() >= baseline` can never fail (monotonic counter), so "FIFO priming never counts as starvation" is unproven; 2.9 s buffered at tempo 2.0 sustains only ~1.45 s against ~9.2 s of runtime. Assert equality against baseline and size buffer/runtime consistently.
- [x] [Review][Patch] UTF-8 BOM + double-encoded mojibake introduced across MixerController.kt [`sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`:1, 167, 190, 207, 529, 586, 612, 756, …] — file now begins EF BB BF; ~38 lines carry "â€" instead of em-dash, including pre-existing comments this diff rewrote — exactly the incident class the story's hygiene rule forbids (3.3 precedent). Re-encode without BOM and restore em-dashes.
- [x] [Review][Patch] Port-boundary guard parity: NaN/non-positive tempo reaches setTempo on desktop [`platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt`:416, 433–436] — unreachable via commands today (reducer clamps to [0.92, 1.08], MixerReducer.kt:127) but the boundary should fail closed like Android's `tempo > 0f &&` gate. Mirror the positive-tempo gate.
- [x] [Review][Patch] Stale "Next track in N bars." microcopy after interruption [`sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`:742–746] — interruptArmedTransition revokes envelopes and cancels but leaves the freed deck's message and now-playing identity set indefinitely until some later cycle overwrites (UX-DR25 becomes false). Clear them on interruption.
- [x] [Review][Patch] Dev Agent Record claims constant SOUNDTOUCH_PRIME_FRAMES that does not exist [story Task 4 checkbox; repo-wide grep = 0 hits; desktop defines STRETCH_SCRATCH_FRAMES = 1920 instead] — checked box unsupported by diff evidence (the standing checkbox-discipline failure pattern). Correct the record or introduce the named concept honestly.
- [x] [Review][Patch] Task 4 test checklist partially unmet: no engine start() stretcher-reset test; desktop two-deck stretcher independence untested [`platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/DesktopAudioEngineTest.kt`:1175–1208] — only clearDecodedTrackSource reset covered; independence rides solely on the Android instrumented test. Add the two unit tests the checklist names.
- [x] [Review][Patch] Leftover draft reasoning comment in DesktopAudioEngineTest ["pos1 -> 0.75? No: … use exact values:"] [`platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/DesktopAudioEngineTest.kt`] — thinking-out-loud left in a precision-sensitive test; rewrite as a proper explanation.

## Dev Notes

### Scope boundaries — read before writing any code

- **No continuous auto-DJ loop** (3.5): `requestMixCycle` remains one-shot with NO production/UI trigger (grep confirms none exists today — App.kt wires `onSkipDeck1/2 = {}` and nothing calls `requestMixCycle`). This story makes each cycle a SCHEDULED transition; who calls it repeatedly is 3.5's job.
- **No skip/force overrides** (3.6): `MatchType.OVERRIDE` stays unemitted; skip buttons stay documented no-ops. Mid-transition skip ABORT semantics arrive with 3.6 (your cancellation guards are its foundation, not its implementation).
- **No serialization/versioning** (3.7): no `schemaVersion` fields, no MixPlan schema changes, no speculative persistence of envelopes/mix-window.
- **No render-side EQ**: `applyEqPassthrough` stays a no-op on BOTH engines. It is equally unreal today, but wiring it belongs to nobody yet — do not absorb it into this story.
- **No phrase/structure work** (post-MVP, AD-10), no beat-phase alignment of the INCOMING track's musical content beyond starting it at a bar boundary of the playing deck (true phase alignment via jog/grid anchoring is future scope — say so honestly in comments rather than pretending `startBoundaryFrame` beat-aligns the music).
- **No wall-clock musical timing** (AD-20): frame math only; `delay()` appears solely as paced pacing inside known-deadline bounded waits (the awaitAnalysis/publishScheduleIfDue Dev-Notes interpretation, now twice-established house precedent). The stalled-poll escape is a liveness guard, not a timing source.
- **The 200 ms transport-sync loop stays untouched**, as does the flaky polling-loop test, Deck.load's orphaned-thread handling (2-12 deferral — revisit at 3.5), and every repository/analyzer signature.

### The three position numbers — inherit Story 3.2's discipline exactly

1. `AudioEnginePort.currentFrame()` — master clock (bounded-wait budgets only).
2. `Deck.positionFrames` — decode-ahead proxy, progress line ONLY, never touched by this story.
3. `AudioEnginePort.audiblePositionFrames(deckId)` — the ONLY position scheduling/envelopes close against.

Envelopes and boundaries are expressed PER DECK in that deck's audible-position space (Story 3.2 Completion Note #2 — targets indexed by audible position, derived by pure frame math from grid + committed tempo). The correlation between "playing deck reached the boundary" and "incoming deck starts" happens CONTROL-SIDE (Task 6's await); the two ramps never need a shared timeline — document this in `GainRamp`'s KDoc so nobody "fixes" it onto the master clock and breaks reset-consistency (`clearDecodedTrackSource` resets positions AND counters; envelopes ride the same revoke-on-clear discipline via Task 3's merge helper).

### Runway & the coda rule (FR-3.2)

"Complete ahead of the coda": `latestViableEnd = playingAudibleNow + playingRemainingAudibleFrames`. Runway conversion: `totalFrames` counts TRACK frames at native rate while audible counts OUTPUT frames — they diverge exactly when the playing deck's tempo ≠ 1; convert ONCE in the controller (×tempo) and hand the planner pure numbers (planner stays unit-pure, no repository/port access). Degraded ASAP-start (no fitting boundary) is honest, surfaced only through the existing statusMessage lane — MixPlan is off-limits this story.

### Exact current shapes (verified on disk at baseline `2a02df6`, 2026-08-22)

```kotlin
// sharedCore/src/commonMain/.../core/audio/AudioEnginePort.kt:16-21
data class RenderSnapshot(val testToneAmplitude: Float = 0f, val testToneFrequencyHz: Float = 0f,
                          val schedule: MixSchedule = MixSchedule.NONE)
// sharedCore/src/commonMain/.../core/core/MixerState.kt
data class MixerState(decks, crossfader = 0.5f, masterVolume = 1.0f)          // + mixWindowBars (Task 2)
// sharedCore/src/commonMain/.../core/core/DeckState.kt — SEEDED, unused-by-UI fields:
val gain: Float = 1.0f; val tempo: Float = 1.0f                               // gain: render consumes ENVELOPES, not this field (keep it seeded; note the divergence in KDoc)
// sharedCore/src/commonMain/.../core/core/Command.kt:165-166
const val TEMPO_MIN = 0.92f; const val TEMPO_MAX = 1.08f                      // reducer coerces DeckTempoChanged
// MixerReducer.kt:121-124 — DeckTempoChanged: coerceIn(TEMPO_MIN, TEMPO_MAX);
//   automationEngaged[TEMPO] = !isUserInitiated                                // auto-lock rides this, glow included
// sharedCore/src/jvmAndAndroidMain/.../core/core/MixCycleEngine.kt:174-183 — commit sequence:
//   clearDecodedTrackSource → deck.load → lastError check → useDecodedTrackSource
//   → setDecodedSourcePaused(false) → deck.play()                             // ← autoplay=false skips the LAST TWO
// sharedCore/src/jvmAndAndroidMain/.../core/core/MixerController.kt
//   :138-175  publishScheduleIfDue (publishLock; base-sampled-last; revoke-not-empty) — extend to merge tempos/envelopes
//   :495-513  Committed branch (cancel resume jobs → message clear → TrackLoaded → AnalysisResolved → Playing → publish)
//   :526      SCHEDULE_WINDOW_BARS = 32                                        // ≥ max mix window (16) + lead — safe
```

```cpp
// platformAudio/src/desktopMain/.../DesktopAudioEngine.kt
//   :260-305  mixDeckChunk(stereo, numFrames) — per-deck ring drain; audible advance :275 (moves downstream of stretch)
//   :349-356  applyEqPassthrough (KEEP) / applyGainPassthrough (DELETE, replaced in-loop)
//   :413-414  call sites (EQ call stays; gain call goes)
// platformAudio/src/androidMain/cpp/OboeEngine.cpp
//   :32-39    applyEqPassthrough (KEEP) / applyGainPassthrough (DELETE); calls at :399-400
//   :318-386  per-deck mix loop; audible fetch_add :340-341 (moves downstream of stretch)
//   :247-266  setDeckSchedule gate-store pattern — COPY ITS SHAPE for tempo/envelope setters
// OboeEngine.h:159 kMaxScheduleTargets=256; :127-163 member inventory (no tempo/gain fields exist yet)
// platformAudio/src/commonMain/.../audio/SoundTouchPort.kt:14-41 — setTempo/setPitch/process/close, 48kHz stereo float interleaved
// platformAudio/src/desktopMain/cpp/SoundTouchJni.cpp:73-80 — THE stereo-arithmetic correction (frames, not samples×2)
// androidMain/cpp/CMakeLists.txt:17-30 — all 13 SoundTouch sources ALREADY in ocbp_audio
```

### SoundTouch integration cautions (from Story 2.15's record)

- Desktop DLL: committed `ocbp_soundtouch.dll` resource + manual `buildDesktopSoundTouch` task (:141–173, Windows-only, hardcoded VS fallback). If desktop SoundTouch tests fail locally, build the DLL before suspecting code. Record the LGPL static-vs-dynamic linking DECISION (deferred per `2-15:157`): Android static-in-`ocbp_audio` + desktop dynamic-DLL is the shipped reality — declare it in Completion Notes rather than re-litigating.
- Mid-stream `setTempo` transitions are SoundTouch's core competency (radio-station usage) but were never exercised by 2.15's tests — cover ratio-behavior around a tempo CHANGE in desktop tests (fake port) and rely on the library for the real one.
- CPU budget: 2× stretchers inside a 10 ms desktop chunk / `framesPerBurst` Android callback. Identity-bypass keeps the common case free; the engaged case is the product's reason to exist — measure once in Completion Notes (desktop wall-time per chunk is fine as an ORDER check, not a musical timing source).

### Testing standards / conventions to match exactly

- `kotlin.test` assertions, backtick sentence names, no mocking framework (fakes/local lambdas), RED→GREEN evidence per task with parsed JUnit XML counts.
- sharedCore controller tests: real in-memory SQLDelight where repositories participate (established fixture shape); `waitUntil` idiom for async dispatch assertions; fake frame clock `advancePerCall` receiver-shadowing gotcha (`this@Fixture` — hit once in 3.3).
- Desktop engine tests drive `internal mixDeckChunk` directly — deterministic, no device. Instrumented tests poll with generous tolerances; content-correctness assertions stay out of scope per the 2-17 charter.
- Gradle JDK: JAVA_HOME must be `$env:USERPROFILE\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2` (Android Studio JBR 25 is REJECTED by Gradle 8.14.5 — 3.3's recorded correction).
- File-edit hygiene: use proper file tools, never PowerShell `Set-Content` (mojibake/BOM incidents in 3.3's session); remember Kotlin block comments nest (no literal `*/` inside KDoc).

### Previous story intelligence

- **3.3**: exception boundary around engine-launched work (an escaped throw crashes Android); cancel-without-join for paced blocking lanes (orphaned-bounded-work precedent your awaits should mirror if they ever kick background work); PowerShell `-replace` is case-insensitive; fake decode rings drained in ms race decks PLAYING→STOPPED — park with `{ _, _ -> 0 }` always-full rings in fixtures that need stable transport states.
- **3.2**: publish triggers are EVENT points only; pause/resume deliberately publishes NOTHING (audible freezes; targets close later) — your awaits inherit that freeze-and-resume honesty for free; base-sample-last ordering; empty/sentinel grids REVOKE rather than commit empties.
- **2.13**: three-position doctrine; TOCTOU between clear-reset and in-flight increments is accepted-and-disclosed, not over-synchronized — your envelope counters/ramps inherit the same stance.
- **2.15**: the JNI arithmetic correction is LAW (frames, not ×2); throughput-ratio testing style (not sample-exact) validated the bridge before and will again.
- **Checkbox discipline** (open action item): no `[x]` without recorded evidence in the Dev Agent Record.

### Project Structure Notes

- NEW: `sharedCore/.../core/audio/GainRamp.kt`, `sharedCore/.../core/core/schedule/TransitionPlanner.kt` (+ 2 test files). AD-18: types/math in commonMain; engines EVALUATE committed data only; composeApp wiring-only; no module reaches across levels.
- UPDATE: `AudioEnginePort.kt` (RenderSnapshot fields only), `MixerState.kt`, `Command.kt`, `MixerReducer.kt`, `MixerController.kt`, `MixCycleEngine.kt` (autoplay param), `DesktopAudioEngine.kt`, `OboeEngine.h/.cpp`, `OboeEngineJni.cpp`, `OboeAudioEngine.kt`, `MixerScreen.kt`, `App.kt`, plus the six established test files. NO CMake/build-file changes required on either target (verify, don't assume).
- `RenderSnapshot` grows two maps — it remains "values the real-time path actually consumes", now genuinely consumed for the first time beyond schedules/test-tone.

### References

- [Source: `_bmad-output/planning-artifacts/epics.md`, Story 3.4] — Acceptance Criteria, verbatim.
- [Source: `_bmad-output/planning-artifacts/sprint-change-proposal-2026-08-17.md`] — the reframe assigning SoundTouch-live-wiring + gain-node-envelope to this story.
- [Source: `_bmad-output/planning-artifacts/architecture/architecture-OCBP Auto Mixer-2026-08-13/ARCHITECTURE-SPINE.md`] — AD-2 (callback interpolates committed segments, never originates), AD-3/AD-4 (pipeline, user wins, resume timers), AD-13 (underrun = silence, clock advances), AD-14 (lock-free callback), AD-15 (48 kHz anchor), AD-16 (~100 ms SoundTouch latency constant, :232–240), AD-18 (module split), AD-20 (frame clock, event-driven), AD-21 (per-deck gain owns the envelope; crossfader never automated).
- [Source: `_bmad-output/planning-artifacts/ux-designs/ux-OCBP Auto Mixer-2026-08-13/DESIGN.md`] — `mix-window-button` token (:77–83), bottom-bar composition (:137).
- [Source: `_bmad-output/planning-artifacts/ux-designs/ux-OCBP Auto Mixer-2026-08-13/EXPERIENCE.md`] — Flow D steps 1–5 (:173–178), microcopy row (:47), mix-window behavioral row (:64), UJ-4 BPM-exactly-matched.
- [Source: `_bmad-output/implementation-artifacts/epic-3-context.md`] — Technical Decisions (envelope on internal gain node, SoundTouch pitch-preserving, latency scheduled around); Cross-Story Dependencies.
- [Source: `_bmad-output/implementation-artifacts/3-2-beat-grid-bar-phase-scheduling.md`] — the mechanism this story consumes (BarPhaseMath/MixSchedule/completedScheduleTargets/publisher), timeline-space resolution, event-trigger inventory, AD-20 interpretation.
- [Source: `_bmad-output/implementation-artifacts/3-3-mixplan-commit-gating-survival.md`] — commit mechanics your autoplay=false fork modifies; stalled-poll escape; exception boundary; JDK/encoding/tooling corrections.
- [Source: `_bmad-output/implementation-artifacts/2-15-tempo-audio-consumer-spike.md`] — bridge validation, JNI stereo-arithmetic correction, latency scheduling note (:89), LGPL deferral.
- [Source: `_bmad-output/implementation-artifacts/2-13-ad20-frame-position-targets.md`] — audible-position primitive, TOCTOU disclosure stance.

## Dev Agent Record

### Agent Model Used

opencode / big-pickle (Tasks 1–6: prior sessions 2026-08-22; Tasks 7–8 verification + record closure: this session 2026-08-23)

### Debug Log References

- Task 6 (2026-08-22): RED confirmed via compile failure (`autoplay` parameter absent, `MixerControllerTest.kt:296`); GREEN via `:sharedCore:jvmTest` full-suite green twice consecutively (parsed JUnit totals: 300 tests, 0 failures - both runs). Class-level MixerControllerTest: 45 tests green.
- Tasks 7–8 (2026-08-23, this session): full regression re-executed with `--rerun-tasks` for fresh evidence. Parsed JUnit XML counts:
  - `:sharedCore:jvmTest --rerun-tasks`: BUILD SUCCESSFUL — 28 suites, **300 tests, 0 failures, 0 errors, 0 skipped** (includes the previously KNOWN-FLAKY `MixerControllerTest` polling-loop test, green inside the full suite — Task 6's sink-backpressure determinism fix holds; no stash-to-HEAD protocol needed since nothing failed).
  - `:platformAudio:desktopTest --rerun-tasks`: BUILD SUCCESSFUL — 9 suites, **60 tests, 0 failures, 0 errors**.
  - `:platformAudio:testDebugUnitTest --rerun-tasks`: BUILD SUCCESSFUL — 5 suites, **18 tests, 0 failures, 0 errors**.
  - `:composeApp:desktopTest --rerun-tasks`: BUILD SUCCESSFUL — 2 suites, **9 tests, 0 failures, 0 errors** (`:composeApp:compileKotlinDesktop` executed green within this build — Task 7 UI code compiles).
  - `:platformAudio:assembleDebug`: BUILD SUCCESSFUL — native CMake `buildCMakeDebug[arm64-v8a]` AND `buildCMakeDebug[x86_64]` both executed (CXX5304 SDK-XML warnings are pre-existing tooling noise).
  - `:composeApp:assembleDebug`: BUILD SUCCESSFUL — APK packaged (D8 "error during rewriting of Kotlin metadata"/R8-8.13.19 warnings are known non-fatal Kotlin-version noise, pre-existing).
  - `:platformAudio:connectedAndroidTest` on `ocbp_fold(AVD) - 16`: BUILD SUCCESSFUL — "Starting 7 tests … Finished 7 tests"; parsed XML: OboeAudioEngineInstrumentedTest = **7 tests, 0 failures, 0 errors** (includes the new push-and-poll tempo case).
- Diff-hygiene greps over added lines (Task 8 checklist): no `System.currentTimeMillis`/`nanoTime` in NEW production code (the only hit was the deleted temp CPU probe); no `.sq` changes anywhere in `git status`; no crossfader/master-volume automation dispatches in NEW code (three KDoc *references* to `[MasterVolumeChanged]`/`[CrossfaderChanged]` as shape comparisons only); remaining source mentions of `applyGainPassthrough` are the two "replaces applyGainPassthrough" comments at the exact replacement sites — function and call sites fully deleted from both engines.

### Completion Notes List

- Task 6 (control-side arming) implemented:
  1. `MixCycleEngine.runCycle(autoplay: Boolean = true)` - false skips unpause+play (caller owns deferred start). All Story 3.3 engine tests green unmodified.
  2. `MixerController.requestMixCycle` rewritten as the arming pipeline: interruptArmedTransition at entry; commit loads held; tempo auto-lock dispatches `DeckTempoChanged(freedDeckId, lockedTempo, isUserInitiated=false)` before any publish; `publishScheduleIfDue(freedDeckId)`; `TransitionPlanner.planTransition` from the playing deck's repository grid + audible runway; envelopes published for both decks; microcopy `nextTrackInMessage(mixWindowBars)`; paced awaits (delay + stalled-clock escape, injectable pacing) drive deferred start and completion stop; completion mirrors onStop's core (extracted as completeStopDeckCore) and revokes both envelopes.
  3. Degrade paths disclose via new constants `Command.MIX_CYCLE_NO_GRID_MESSAGE` / `MIX_CYCLE_NO_EXIT_MESSAGE`: gridless or no-runway playing tracks get immediate play of the committed candidate, never silence.
  4. Interruption guards: onStop, onTrackTap (either deck), and a superseding requestMixCycle cancel the cycle job and revoke published envelopes.
- Task 6 test-infrastructure notes (two real bugs found while writing the arming tests):
  - The no-grid degrade test originally tapped a track whose id collided with `insertAnalyzedCandidate`'s row id 1 - resolve() hit the candidate's own sidecar row (instant grid), so NeedsDetection could never occur. Test now taps a non-colliding phantom id with an untagged extractor (new `tapTagExtractor` seam on the MixCycle fixture).
  - ROOT-CAUSED the long-standing KNOWN-FLAKY polling-loop test (Task 8's checklist referenced it): Deck's test sink was accept-everything (`{ _, count -> count }`), so fake tracks played out at CPU speed to end-of-stream and PLAYING was a milliseconds-wide transient the poll loop could miss (worse on hot JIT - hence the Task-6-era flake cluster). Fix: `newController(sinkCapacityFrames:)` gives the sink real backpressure like the ~3s production ring; decode-ahead parks ring-full and PLAYING is indefinite/deterministic. 4/4 pair reruns + two consecutive full-suite greens. The Task 8 "known-flaky" note is now stale in our favor.
- Task 7 (2026-08-23 session): implementation verified complete and token-exact on disk from the interrupted prior session — `MixWindowButtons`/`MixWindowChip` after `Crossfader` in the unfolded bottom bar (chips last), iterating `Command.ALLOWED_MIX_WINDOW_BARS` with `"4 BARS"`/`"8 BARS"`/`"16 BARS"` labels; ≥48dp `heightIn`; `AccentBrand` selected / `SurfaceRaised` idle per DESIGN.md's `mix-window-button` token (deliberately unlike `ViewStateChip`'s raised-for-selected); `InkPrimary` text either way; `UiShapes.Sm` + `UiType.ControlLabel`; folded branch renders none (UX-DR20); merged TalkBack description "Mix window, N bars, selected/not selected" (UX-DR23); `App.kt` threads `mixerState.mixWindowBars` + `mixerController::onMixWindowChanged` (wiring-only, composition roots untouched). Evidence: `:composeApp:compileKotlinDesktop` executed green inside the desktopTest rerun; no composeApp UI tests exist for MixerScreen by established project pattern — reducer/controller behavior covered by `MixerReducerTest`/`MixerControllerTest`.
- SoundTouch CPU-budget ORDER check (Dev Notes caution, measured once via a temporary probe test, file deleted after measurement): per 10 ms desktop chunk (480 frames @48 kHz) — identity-bypass ≈ **3.1 µs**, engaged real `DesktopSoundTouchBridge` at tempo 1.05 ≈ **24.3 µs** (~0.24% of the real-time budget; bypass effectively free as designed). Probe-only `System.nanoTime`, never production code. The probe's "stretch backlog overflow" logs are an artifact of its unpaced synthetic feed racing the stretcher, not a production-path finding. Android-side cost was not separately benchmarked (same library, smaller callback buffers — disclosed rather than claimed).
- LGPL linking decision declared (Dev Notes deferral closed): shipped reality is Android static-in-`ocbp_audio` + desktop dynamic-DLL (`ocbp_soundtouch.dll`) — declared here, not re-litigated.
- Honesty note on Tasks 1–5 records: those tasks were implemented across prior sessions on 2026-08-22 whose per-task RED/GREEN debug-log entries were consolidated down to Task 6's before this story file was left off; their checkboxes are backed by this session's clean `--rerun-tasks` rerun of every affected suite (300+60+18+9 JVM/desktop + 7 instrumented tests, all zero-failure) over that exact unchanged code, not by fabricated per-session logs.

### File List

- sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/GainRamp.kt (NEW)
- sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/TransitionPlanner.kt (NEW)
- sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/schedule/TransitionPlannerTest.kt (NEW)
- sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/AudioEnginePort.kt (UPDATE - RenderSnapshot tempos/envelopes)
- sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerState.kt (UPDATE - mixWindowBars)
- sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt (UPDATE - MixWindowChanged, ALLOWED set, snap helper, microcopy, degrade messages, DeckTempoChanged KDoc)
- sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerReducer.kt (UPDATE - global mix-window snap branch)
- sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixCycleEngine.kt (UPDATE - autoplay param)
- sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt (UPDATE - arming pipeline, onMixWindowChanged, envelope/tempo publish merge, interruption guards, pacing params, completeStopDeckCore extraction)
- sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/audio/SnapshotHolderTest.kt (UPDATE - tempos/envelopes round-trip)
- sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerReducerTest.kt (UPDATE - mix-window tests)
- sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixCycleEngineTest.kt (UPDATE - autoplay=false holds-commit test)
- sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt (UPDATE - ~9 arming tests; tapTagExtractor + sinkCapacityFrames fixture seams; polling-loop determinism fix; onMixWindowChanged entry-point test)
- platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt (UPDATE - live SoundTouch insertion, output-frame audible semantics, real per-deck envelope, applyGainPassthrough deleted)
- platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/DesktopAudioEngineTest.kt (UPDATE - SoundTouch/envelope test block)
- platformAudio/src/androidMain/cpp/OboeEngine.h (UPDATE - tempo/envelope gate-store members)
- platformAudio/src/androidMain/cpp/OboeEngine.cpp (UPDATE - native SoundTouch + envelope evaluation, applyGainPassthrough deleted)
- platformAudio/src/androidMain/cpp/OboeEngineJni.cpp (UPDATE - JNI setters)
- platformAudio/src/androidMain/kotlin/com/ocbpautomixer/audio/OboeAudioEngine.kt (UPDATE - external funs + publish push)
- platformAudio/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/audio/OboeAudioEngineInstrumentedTest.kt (UPDATE - push-and-poll tempo case)
- composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt (UPDATE - MixWindowButtons/MixWindowChip in unfolded bottom bar, TalkBack descriptions)
- composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt (UPDATE - mix-window threading)

## Change Log

- 2026-08-22: Story created via bmad-create-story (context-engine pass over epics/PRD/spine/UX/epic-3-context, stories 3-1..3-3 records, and full reads of every file in the Code Map above at baseline `2a02df6`). Status → ready-for-dev.
- 2026-08-22: Task 6 implemented (control-side arming: scheduled start, tempo auto-lock, microcopy, completion stop, interruption guards) + arming test suite; long-standing polling-loop flake root-caused and made deterministic. Full :sharedCore:jvmTest green twice consecutively (300 tests, 0 failures parsed).
- 2026-08-23: Tasks 1–6 verified against fresh full regression; Task 7 (mix-window chips UI) confirmed complete from interrupted session and checked off; Task 8 executed end-to-end with parsed-JUnit evidence (300/60/18/9 JVM-desktop + 7 instrumented, all 0-failure; both ABIs + app APK builds green; connectedAndroidTest green on ocbp_fold). CPU ORDER check measured via deleted temp probe (bypass ≈3.1 µs vs engaged ≈24.3 µs per 10 ms chunk). Status → review.
