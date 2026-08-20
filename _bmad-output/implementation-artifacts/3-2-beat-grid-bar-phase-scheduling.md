---
baseline_commit: b57a0009fd4c15a9eea3dcc3b7c431414f334291
followup_review_recommended: false
status: done
final_revision: d5a65c0
---

# Story 3.2: Beat grid + bar/phase scheduling

Status: in-progress

<!-- Note: Validation is optional. Run validate-create-story for quality check before dev-story. -->

## Story

As a user,
I want every mix decision aligned to the music's bars and phase,
so that transitions land on beat-grid and bar boundaries, not mid-bar (FR-3.1, FR-3.2).

> **Reframed 2026-08-17** (Sprint Change Proposal, post-Epic-2-prep-phase): Story 2.13 deliberately
> built ONLY the true render-side position primitive and explicitly deferred the frame-position
> target scheduling/publish mechanism itself to this story — that mechanism does not exist yet.
> [Source: `sprint-change-proposal-2026-08-17.md`, `2-13-ad20-frame-position-targets.md`]

## Acceptance Criteria

**Given** a track analyzed through the `Analyzer` (Story 2.2 contract) with `bpm`/`beatGrid` already resolved into `DeckState` (Story 2.11),
**When** the engine schedules any target on it,
**Then** it reads the beat grid + bar-phase from the versioned sidecar (AD-9) via `AnalysisRepository` — the engine never opens its own decode-ahead ring or sidecar writer.
**And** this story builds the frame-position target scheduling/publish mechanism for the first time — committing a target frame, the render side evaluating a committed schedule segment, event-driven publish on state-change/schedule-slot-close, never a polling cadence — consuming `AudioEnginePort.audiblePositionFrames(deckId)` (Story 2.13's true per-deck render-side position, built specifically for this story) — never `Deck.positionFrames` (the decode-ahead proxy, which remains unchanged and continues to serve only the progress-line UI, FR-2.2).
**And** the master frame clock converts musical positions (bar/beat/phase) into frame-position targets using the committed tempo (AD-20) — never wall-clock.
**And** MVP scope is BPM + key + beat grid + bar-phase only; phrase/structure detection is not required (AD-10).
**And** a track lacking sidecar data is treated as analysis-pending and is not scheduled on until analysis lands (AD-8).

## Tasks / Subtasks

- [x] Task 1: Pure musical-position math (`commonMain`, zero platform deps) (AC: "master frame clock converts musical positions… using the committed tempo")
  - [x] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/BarPhaseMath.kt` (NEW) — pure `object` (or set of pure functions) exposing at minimum:
    - `fun effectiveBeatIntervalFrames(grid: BeatGrid, tempo: Float): Long` — `grid.intervalFrames / tempo` (rounded), fail-closed to `0L` when `grid.intervalFrames <= 0L` or `!(tempo > 0f)` (same guard style as `BeatGrid.fromBpm`'s NaN-tightened guard). The grid's `intervalFrames` is derived at the track's NATIVE BPM (Story 2.11); the committed tempo scales it.
    - `fun nextBarBoundaries(grid: BeatGrid, tempo: Float, fromFrameInclusive: Long, count: Int): List<Long>` — the next [count] bar-boundary frames at or after [fromFrameInclusive], anchored to the grid's phase (`grid.startFrame`). Bar = 4 beats (4/4 assumption — see Dev Notes; single named constant `BEATS_PER_BAR = 4`). Returns an empty list when the grid is empty (`intervalFrames == 0`) or [count] <= 0. Boundaries must be strictly increasing and every value ≥ [fromFrameInclusive].
    - `fun barPhase(grid: BeatGrid, tempo: Float, frame: Long): Float?` — position within the current bar as `0f..<1f`, or `null` when the grid is empty / [frame] is before `grid.startFrame`. Pure arithmetic over the same anchor — no second anchor derivation may exist (single-lane discipline, Story 2.4 AC-5 style).
  - [x] Test first (RED → GREEN): `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/schedule/BarPhaseMathTest.kt` (NEW) — cover at minimum: boundaries at native tempo (`tempo = 1f`) align to `startFrame + k·4·interval`; tempo scaling (`tempo = 1.04f` shortens intervals; assert exact rounded values); `fromFrameInclusive` mid-bar lands the first boundary at the NEXT bar edge, not the current one; empty-grid sentinel (`BeatGrid(0, 0)` — what `BeatGrid.fromBpm`'s guard produces) yields empty list / null phase everywhere; `tempo <= 0`/NaN fail-closed; `barPhase` wraps correctly across consecutive bars and returns null before the anchor.

- [x] Task 2: Committed-schedule type + lock-free publish channel (AC: "committing a target frame")
  - [x] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/MixSchedule.kt` (NEW) — immutable data carried inside `RenderSnapshot` (same module, `commonMain`): `data class MixSchedule(val decks: Map<DeckId, DeckSchedule>)` with `DeckSchedule(val baseCompletedTargets: Int, val barTargetFrames: LongArray)` and `companion object { val NONE = MixSchedule(emptyMap()) }`. Semantics (KDoc them precisely):
    - `barTargetFrames` is a sorted, strictly-increasing array of absolute master-frame-clock frames (AD-20 timeline — the SAME clock `currentFrame()` advances, NOT per-deck audible frames; see Task 4 for the conversion).
    - `baseCompletedTargets` is the per-deck completed-target counter value at commit time, so render-side completion indices stay consistent across republishes without resetting counters (see Task 3).
    - Instances are NEVER mutated after publish — republish swaps a fresh whole `RenderSnapshot` through the existing `SnapshotHolder` (atomic reference swap, lock-free by construction, AD-14). Equality caveat: `LongArray` breaks data-class equality — override `equals`/`hashCode` (e.g. `contentEquals`) or use `@ConsistentCopyVisibility`-style care in tests; do not let a silent identity-equality bug fake a green test.
  - [x] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/AudioEnginePort.kt` (UPDATE) — add `val schedule: MixSchedule = MixSchedule.NONE` to `RenderSnapshot`. REWRITE `RenderSnapshot`'s stale KDoc while there (it still says "Story 2.5 replaces/expands this type" — that happened; the type remains the render-side committed-state channel and now carries the schedule too). Add the new port method `fun completedScheduleTargets(deckId: DeckId): Int` with KDoc: monotonic per-deck count of committed schedule targets whose frame has been passed by that deck's TRUE audible position since the last reset (`clearDecodedTrackSource`/engine stop-start), advanced ONLY inside the real-time path — the control-thread-observable "schedule slot closed" signal. **Gotcha (hit twice in Stories 2.12/2.13): Kotlin block comments nest — a literal `*/` sequence inside a KDoc closes it early and breaks compilation project-wide.**
  - [x] `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/audio/SnapshotHolderTest.kt` (UPDATE) — extend for a snapshot carrying a non-NONE schedule round-tripping through publish/current (the holder itself needs no code change — prove the channel carries the new payload).

- [x] Task 3: Render-side evaluation seam — both engines, allocation-free (AC: "the render side evaluating a committed schedule segment")
  - [x] Read `platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt` (all ~406 lines), `platformAudio/src/androidMain/cpp/OboeEngine.h` (~136 lines), `OboeEngine.cpp` (~350 lines), `OboeEngineJni.cpp` (~90 lines), and `OboeAudioEngine.kt` (~122 lines) IN FULL before touching anything (house discipline — Story 2.12/2.13 review findings both came from skipping this).
  - [x] Desktop — `DesktopAudioEngine.kt` (UPDATE): add per-deck `completedScheduleTargets = java.util.concurrent.atomic.AtomicInteger(0)` to `DeckSource`; evaluate INSIDE `mixDeckChunk` (the only place a deck's ring is drained for output, and already `internal` for deterministic desktopTest access): after `audibleFramesConsumed.addAndGet(framesRead)`, read `snapshotHolder.current().schedule.decks[deckId]` once per chunk and advance the counter for every committed target whose frame ≤ the deck's NEW audible position that wasn't already counted (index math via `baseCompletedTargets`; iterate the precomputed `LongArray` by index — NO allocation, NO boxing, NO map/list iteration in the hot path, AD-14). Skip exactly where the existing skips are (not-using-decoded-source / paused decks are never evaluated — a paused deck's slots cannot close, matching Story 2.13's pause-freeze semantics). Reset the counter to 0 in `clearDecodedTrackSource` AND in `start()` (Story 2.13's code-review parity fix — desktop resets on start, Android on stop; keep BOTH consistent for the new counter). Port impl: `override fun completedScheduleTargets(deckId: DeckId): Int = deckSources.getValue(deckId).completedScheduleTargets.get()`.
  - [x] Android native — mirror exactly: `OboeEngine.h` adds `std::array<std::atomic<int32_t>, kMaxDecks> mCompletedScheduleTargets{};` + getter declaration; `OboeEngine.cpp` evaluates inside `onAudioReady`'s per-deck mix loop right after the `mAudibleFramesConsumed` fetch_add (same skip/reset discipline: reset in `clearDecodedTrackSource` AND `stop()`, mirroring what Story 2.13 did for the audible counter); `OboeEngineJni.cpp` adds the JNI export following the exact `nativeGetX()` convention (`nativeGetCompletedScheduleTargets` — Story 2.13's review renamed a getter for exactly this convention); `OboeAudioEngine.kt` adds the thin `override` + `private external fun`.
  - [x] Evaluation must be underrun-honest BY CONSTRUCTION: it compares against `framesRead`-advanced audible position only — an underrun delays slot closure by exactly the missing frames, never fakes completion (inherit, don't re-implement).

- [x] Task 4: Control-side publisher — event-driven, consuming the true audible position (AC: "event-driven publish… never a polling cadence"; "consuming `AudioEnginePort.audiblePositionFrames`… never `Deck.positionFrames`")
  - [x] `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` (UPDATE) — add constructor param `analysisRepository: AnalysisRepository` (both composition roots ALREADY construct one: `main.kt:54`, `MainActivity.kt:47` — wire it through at `main.kt:74-80` / `MainActivity.kt:67-73`; update `MixerControllerTest`'s three construction sites with an in-memory-DB-backed real repository, matching `AnalysisRepositoryTest`'s helper shape). Add a private `publishScheduleIfDue(deckId)` (name yours) that:
    - Reads the deck's track id from `store.state.value` and its grid via `analysisRepository.loadAnalysis(trackId)?.beatGrid` — the SIDECAR read the AC mandates. `null` grid (no row yet, or row without a grid) → publish `MixSchedule.NONE` for that deck (analysis-pending, AD-8) and return.
    - Computes targets with Task 1's math from `audioEnginePort.audiblePositionFrames(deckId)` (NEVER `deck.positionFrames` — grep your own diff) and the deck's committed tempo (`store.state.value.decks[deckId]?.tempo ?: 1f`), window = `SCHEDULE_WINDOW_BARS = 32` bars (named constant; ≈44 s at 174 BPM — generous enough that lazy extension is always safe, see Dev Notes).
    - Publishes via `audioEnginePort.publish(currentSnapshotWith(schedule))` — read-modify-write of the last published snapshot fields is acceptable here (control thread only; document why this is race-free against the render side: the render side never writes snapshots).
  - [x] Event triggers — call the publisher from EXISTING event points only, no new polling loop, no new timer coroutine:
    - After `Command.DeckAnalysisResolved` is dispatched in the analysis child (both `Instant` and `Detected` paths) — analysis just landed, scheduling can begin (this is the AC's "not scheduled on until analysis lands").
    - On tempo change (`onTempoChanged`, after dispatch) — re-anchor future targets from the CURRENT audible position (a tempo change invalidates uncommitted boundary math; past boundaries stay history via `baseCompletedTargets`).
    - On stop/clear path (`onStop`, after `clearDecodedTrackSource`) — publish `MixSchedule.NONE` for that deck (revoked schedule matches the reset counters).
    - Window exhaustion is handled LAZILY: every publisher invocation recomputes the full window from the live audible position, so any subsequent event (tempo tweak, next analysis, and — from Story 3.5 onward — each auto-DJ cycle) extends the window naturally. Do NOT add a periodic re-publish job "to keep the window topped up" — that is the polling cadence AD-20 forbids (full interpretation in Dev Notes).
  - [x] Pause/resume deliberately does NOTHING: audible position freezes while paused (Story 2.13 proven), so committed targets simply close later; no republish needed. Document this in the publisher's KDoc so a reviewer doesn't "fix" it.

- [x] Task 5: Tests (AC: all)
  - [x] `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` (UPDATE) — extend `FakeAudioEnginePort`: controllable per-deck audible position (`AtomicLong` the test advances), captured last published `RenderSnapshot`, and a real `completedScheduleTargets` counter the TEST advances to simulate render-side closure. Cover at minimum:
    - A tag-sourced load whose sidecar/tag analysis resolves publishes a schedule whose first bar boundary equals `BarPhaseMath.nextBarBoundaries(...)` computed from the audible position at publish time (use `waitUntil` on the captured snapshot, established idiom).
    - An unanalyzed track (resolver returns no grid — e.g. `FakeTagExtractor` returning null tags AND a detection lane that hasn't completed) publishes NONE; after `DeckAnalysisResolved` lands, a real schedule appears (AC: analysis-pending gating).
    - Tempo change republishes: boundaries after the change reflect the new tempo and re-anchor from the then-current audible position.
    - Stop clears: schedule for that deck returns to NONE; the OTHER deck's schedule entry is untouched (deck-scoping).
    - The decode-ahead proxy is never consulted: set `deck.positionFrames` (via the fake's transport-sync path) far AHEAD of the fake's audible position and assert the committed first boundary aligns to the AUDIBLE position, proving which number was used.
  - [x] `platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/DesktopAudioEngineTest.kt` (UPDATE) — deterministic `mixDeckChunk`-seam tests (established pattern): commit a schedule via `publish(RenderSnapshot(schedule = ...))`, push decoded frames into the ring, drive `mixDeckChunk` in known-size chunks, and assert `completedScheduleTargets` increments exactly when the deck's audible position crosses each target (including a target landing mid-chunk); paused deck closes no slots; `clearDecodedTrackSource` resets the counter; two decks' counters advance independently; a republish with a higher `baseCompletedTargets` keeps indices consistent (no double-count, no skip).
  - [x] `platformAudio/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/audio/OboeAudioEngineInstrumentedTest.kt` (UPDATE — Prep H's harness exists now, USE IT): one instrumented test mirroring the desktop contract on the real Oboe/JNI path — commit a schedule, feed both decks, assert `nativeGetCompletedScheduleTargets` crosses targets on the driven deck and stays put on the untouched deck (closes the "counters-only but now schedule-aware" gap honestly; content-correctness audio assertions remain out of scope per Story 2-17's disclosed limitation).
  - [x] Full regression, both targets: `:sharedCore:jvmTest`, `:platformAudio:desktopTest`, `:platformAudio:testDebugUnitTest`, `:platformAudio:assembleDebug` (native CMake, both ABIs), `:composeApp:assembleDebug`, `:composeApp:compileKotlinDesktop`, `:composeApp:desktopTest`, plus `connectedAndroidTest` — all green. Record REAL test counts as evidence (checkbox discipline — Epic 2 retro action item #3, still open; Story 2-15's false checkbox is the standing cautionary tale). If `MixerControllerTest`'s known-flaky polling-loop test fails, follow the Story 3.1 procedure: verify against clean HEAD via `git stash --include-untracked` before treating it as a regression, and never "fix" it inside this story (it belongs to done stories; sprint-status action item owns it).

## Dev Notes

### Scope boundaries — read before writing any code

- **No transition logic, no envelope, no gain-ramp math.** This story commits and evaluates bar-boundary TARGETS and makes slot closure observable. What HAPPENS at a slot (SoundTouch tempo-shift, per-deck gain envelope replacing `applyGainPassthrough`, crossfade) is Story 3.4's explicitly-assigned job (confirmed gaps: SoundTouch wired nowhere; gain node is a literal no-op passthrough — both assigned to 3.4 by the Sprint Change Proposal). If your diff touches `applyGainPassthrough`, `applyEqPassthrough`, or any SoundTouch class, you have crossed the line.
- **No continuous auto-DJ loop** (3.5), **no skip/re-pick-at-next-bar command** (3.6 — note its AC will consume THIS story's slot-close observability), **no serialization/versioning of the schedule** (3.7 owns the versioned contract; do not add `schemaVersion` fields speculatively), **no UI changes** (phrase markers on the progress line remain unreachable until the post-MVP structure lane, AD-10; nothing in this story renders).
- **No SQL schema change.** Bar-phase is DERIVED (Task 1 math over the existing `beat_grid_start_frame`/`beat_grid_interval_frames` columns) — adding a bar-phase column would be speculative machinery contradicting AD-10's degradation philosophy. Do not touch `.sq` files, `CURRENT_VERSION`, or `Analyzer`/`DetectionPort` signatures.
- **The existing 200 ms transport-sync poll loop in `MixerController.start()` STAYS UNTOUCHED.** AD-20's "never a polling cadence" governs the SCHEDULING publish path you are building — it does not task you with removing the pre-existing state-reconciliation loop (that loop feeds `DeckTransportSynced`, unrelated to schedules). Do not conflate them, and do not route schedule publishing through it.
- **No wall-clock anywhere.** Every time conversion is frames-on-the-master-clock via the grid + committed tempo. If you write `System.currentTimeMillis`, `System.nanoTime`, `TimeSource`, `Date`, or `delay()`-based musical timing, you have violated AD-20. (`delay()` remains fine for the PRE-EXISTING resume timers and sync loop — just not for anything YOU add.)

### The three position numbers — carry Story 2.13's distinction forward exactly

1. `AudioEnginePort.currentFrame()` — global engine-uptime counter (AD-20 master clock). **Committed schedule targets are expressed on THIS timeline** (so they survive per-deck reloads and match AD-5's eventual epoch-reanchor model), then compared against number 3 for closure.
2. `Deck.positionFrames` — per-deck DECODE-AHEAD proxy, runs measurably ahead by up to the ring's ~3 s capacity. Powers the progress-line UI (FR-2.2). **Never read it for scheduling** — the AC names this exclusion verbatim.
3. `AudioEnginePort.audiblePositionFrames(deckId)` — true render-side per-deck position (Story 2.13). **The only position the scheduler consumes and the only one render-side evaluation closes slots against.**

Because targets live on timeline 1 but closure is measured on timeline 3, the publisher converts: a bar boundary B (musical position on the deck) corresponds to master-frame `currentFrameAtPublish + (B − audibleNow)` … NO — simpler and correct: compute boundaries directly in audible-position space (`nextBarBoundaries(fromFrameInclusive = audibleNow)`) and commit THOSE frames; closure then compares like-for-like (`audible >= target`). Document whichever you implement in `MixSchedule`'s KDoc — the invariant that matters is "target frames and the closing measurement are the same timeline." Pick audible-space (simplest, self-consistent, immune to `currentFrame()` drift between publish and evaluation).

### AD-20 "event-driven, never polling" — the accepted MVP interpretation (document this in code)

A control thread cannot be woken by the audio callback without cross-thread signaling machinery (locks/wait-sets on the control side, or a dedicated message ring — real-time-side allocation/blocking is forbidden by AD-14, and a blocking control-side wait is polling with extra steps). This story therefore implements the contract as: **publish on state-change events** (analysis resolved, tempo changed, stop/clear) with a **generous window** (32 bars ≈ 44 s at 174 BPM), and **lazy extension** — every publisher invocation recomputes from the live audible position, so any subsequent event tops the window up, and Story 3.5's continuous cycle becomes the steady-state republisher. Slot-close EVENTS themselves are rendered observable lock-free via the render-side `completedScheduleTargets` counter (consumers in 3.4/3.6 decide how to await it — likely a short bounded wait at a known-deadline moment, which is deadline-driven, not cadence-driven). This is a deliberate, documented engineering call under AD-20's letter ("publishes new targets event-driven… never on a fixed polling cadence") — flag it in the Completion Notes if you find a cleaner wake-up primitive that respects AD-14.

### Bar-phase = 4/4 assumption, derived not stored

No planning doc pins a time signature (checked `prd.md`, `addendum.md`, `ARCHITECTURE-SPINE.md`, `epics.md`, both memlogs). The beat grid itself is meter-free (pure BPM function, Story 2.11). This story defines bar = 4 beats (`BEATS_PER_BAR = 4`, named constant) — the DJ-standard default for this app's DnB-dominant library — and derives bar boundaries/phase purely from grid + tempo. Single named constant, one derivation lane, tunable later. Say so in the KDoc; don't invent a time-signature field.

### Committed tempo vs. today's unwired SoundTouch — deliberate forward-consistency

`DeckState.tempo` is state-only today (moving the slider has no audible effect until Story 3.4 wires SoundTouch). The scheduler STILL divides by committed tempo per the AC ("using the committed tempo"), accepting that pre-3.4 a user-moved tempo makes boundaries diverge from unscaled audible playback. At the default `tempo = 1f` the two are identical, and post-3.4 the math is already correct. Document this; do not "fix" it by ignoring tempo (that would silently break the moment 3.4 lands).

### Exact current shapes (verified against on-disk source, 2026-08-20)

```kotlin
// sharedCore/src/commonMain/.../core/audio/AudioEnginePort.kt
data class RenderSnapshot(val testToneAmplitude: Float = 0f, val testToneFrequencyHz: Float = 0f)
interface AudioEnginePort {
    fun start(); fun stop()
    fun publish(snapshot: RenderSnapshot)
    fun currentFrame(): Long; fun underrunCount(): Long
    fun audiblePositionFrames(deckId: DeckId): Long          // Story 2.13 — THE scheduler input
    fun pushDecodedFrames(deckId: DeckId, frames: FloatArray, count: Int): Int
    fun useDecodedTrackSource(deckId: DeckId); fun clearDecodedTrackSource(deckId: DeckId)
    fun setDecodedSourcePaused(deckId: DeckId, paused: Boolean)
}

// sharedCore/src/commonMain/.../core/analysis/BeatGrid.kt
data class BeatGrid(val startFrame: Long, val intervalFrames: Long) {
    companion object { fun fromBpm(bpm: Float, sampleRate: Int, startFrame: Long = 0L): BeatGrid }  // empty-grid sentinel: intervalFrames = 0
}

// sharedCore/src/commonMain/.../core/metadata/AnalysisRepository.kt
class AnalysisRepository(private val database: AppDatabase) {
    fun saveAnalysis(trackId: Long, result: AnalysisResult); fun loadAnalysis(trackId: Long): AnalysisResult?
}
data class AnalysisResult(val analysisVersion: Int, val bpm: Float?, val musicalKey: String?, val beatGrid: BeatGrid?)

// sharedCore/src/commonMain/.../core/core/DeckState.kt (relevant fields)
val tempo: Float = 1.0f; val bpm: Float? = null; val beatGrid: BeatGrid? = null   // beatGrid is the UI-facing copy; the scheduler reads AnalysisRepository per the AC

// sharedCore/src/jvmAndAndroidMain/.../core/core/MixerController.kt
class MixerController(decks: Map<DeckId, Deck>, audioEnginePort: AudioEnginePort,
    trackAnalysisResolver: TrackAnalysisResolver, automationResumeDelayMs: Long = 3_000L)
// analysis child dispatches Command.DeckAnalysisResolved on Instant AND Detected paths (:163-186)
// onStop: loadJobs cancel → deck.stop() → clearDecodedTrackSource → Command.DeckStopped (:215-229)

// platformAudio/src/desktopMain/.../DesktopAudioEngine.kt
internal fun mixDeckChunk(stereo: FloatArray, numFrames: Int): Boolean   // :237 — skips !usingDecodedTrackSource and paused decks; audibleFramesConsumed advanced by framesRead at :252
private val snapshotHolder = SnapshotHolder()                            // consumed in renderLoop's test-tone branch :358
// start() resets per-deck state; clearDecodedTrackSource resets audibleFramesConsumed (:200-208)

// Composition roots — AnalysisRepository ALREADY constructed at:
// composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt:54  (wired into controller :74-80)
// composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt:47 (wired into controller :67-73)
```

Note: `RenderSnapshot`'s KDoc still claims "Story 2.5 replaces/expands this type" — stale since 2.5 shipped; fix it in Task 2 while touching the file.

### Testing standards / conventions to match exactly

- New sharedCore tests in `sharedCore/src/jvmTest/kotlin/...`, `kotlin.test` assertions, backtick full-sentence test names, no mocking framework (fakes/local lambdas only).
- Controller tests: real in-memory SQLDelight (`JdbcSqliteDriver(IN_MEMORY)` + `AppDatabase.Schema.create(driver)`) when the constructor now needs `AnalysisRepository` — copy `AnalysisRepositoryTest`'s helper shape; insert analysis rows directly via `analysisQueries` where a sidecar row is part of the arrange step.
- Desktop engine tests drive `mixDeckChunk` directly (internal seam) — no audio device, fully deterministic; extend rather than restyle `DesktopAudioEngineTest`.
- Instrumented test goes in the existing `androidInstrumentedTest` source set (Story 2-17) — additive, runs under `connectedAndroidTest` against `ocbp_fold`.
- RED→GREEN evidence per task in the Dev Agent Record (real counts, parsed JUnit XML preferred — Story 3.1's format).

### Previous story intelligence

- **Story 2.13** built `audiblePositionFrames` + the three-position distinction + the reset-semantics precedent (desktop `start()` reset added by ITS code review — mirror it for the new counter) and explicitly deferred this story's mechanism; its deferred TOCTOU race (clear-reset vs in-flight increment) applies to the new counter too — same shape, accept and disclose, don't over-synchronize.
- **Story 2.11** is where `bpm`/`beatGrid` land in `DeckState` via `DeckAnalysisResolved` (stale-trackId reducer guard) — your publish trigger hooks the SAME dispatch points; reuse the established `waitUntil` test idiom and note its 10 s variant for paced detection paths.
- **Story 3.1** established: standalone-unwired-class is a legitimate deliverable shape (but NOTE: unlike 3.1, this story DOES wire into `MixerController` — the AC's publish path demands it); `kotlin.uuid.Uuid` over `java.util.UUID` in commonMain; D8 kotlin-metadata warnings on `assembleDebug` are pre-existing noise; the flaky `MixerControllerTest` polling-loop test is a logged action item, not yours.
- **Story 2.17** gave you the instrumented harness — using it is mandatory, not optional (AC parity, NFR-1).
- **Checkbox discipline** (Epic 2 retro action item #3, still open): no `[x]` without recorded evidence. Story 2-15's falsely-checked build box survived two stories undetected — treat as live risk.

### Project Structure Notes

- NEW: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/BarPhaseMath.kt`, `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/MixSchedule.kt`, plus their tests.
- UPDATE: `AudioEnginePort.kt` (RenderSnapshot.schedule + `completedScheduleTargets` port method), `MixerController.kt` (+ `analysisRepository` param, publisher, trigger hooks), `main.kt`/`MainActivity.kt` (one-arg wiring each), `DesktopAudioEngine.kt`, `OboeEngine.h/.cpp`, `OboeEngineJni.cpp`, `OboeAudioEngine.kt`, `SnapshotHolderTest.kt`, `MixerControllerTest.kt`, `DesktopAudioEngineTest.kt`, `OboeAudioEngineInstrumentedTest.kt`.
- AD-18 compliance: schedule TYPE + MATH live in sharedCore `commonMain` (pure); engines only EVALUATE committed arrays; `composeApp` changes are wiring-only. No module reaches across its level. `MixSchedule` sits in `core.audio` beside `RenderSnapshot` because the snapshot channel carries it — not a layering violation (same module, same direction as the existing snapshot flow).

### References

- [Source: `_bmad-output/planning-artifacts/epics.md`, Story 3.2] — this story's Acceptance Criteria, verbatim.
- [Source: `_bmad-output/planning-artifacts/sprint-change-proposal-2026-08-17.md`] — the reframe decision record; the additive clause naming this story as the mechanism's first builder.
- [Source: `_bmad-output/planning-artifacts/architecture/architecture-OCBP Auto Mixer-2026-08-13/ARCHITECTURE-SPINE.md`] — AD-2 ("evaluating a committed schedule is not deciding"), AD-8 (analysis-pending), AD-9 (sidecar via control thread only), AD-10 (MVP scope; degradation philosophy), AD-14 (lock-free, no allocation in callback), AD-18 (module split), AD-20 (master clock; event-driven publish), AD-21 (envelope lives on per-deck gain — 3.4, not here).
- [Source: `_bmad-output/implementation-artifacts/2-13-ad20-frame-position-targets.md`] — the deferred mechanism this story builds; three-position distinction; reset semantics; TOCTOU defer.
- [Source: `_bmad-output/implementation-artifacts/2-11-bpm-in-mixerstate-and-tag-fast-path.md`] — grid resolution lanes (tag fast-path, sidecar backfill), `DeckAnalysisResolved` dispatch points, `BeatGrid.fromBpm` single-lane discipline.
- [Source: `_bmad-output/implementation-artifacts/2-17-android-instrumented-audio-regression-harness.md`] — the instrumented harness this story's Android verification must use.
- [Source: `_bmad-output/implementation-artifacts/3-1-harmonic-bpm-picker.md`] — house TDD/evidence conventions; flaky-test procedure; commonMain purity gotchas.
- [Source: `_bmad-output/planning-artifacts/prds/prd-OCBP Auto Mixer-2026-08-13/prd.md` FR-3.1/FR-3.2] — requirement wording; confirmed no time signature is pinned anywhere.
- Current code read in full for this story: `AudioEnginePort.kt`, `SnapshotHolder.kt`, `MixerController.kt` (330 lines), `Command.kt`, `DeckState.kt`, `MixerState.kt`, `BeatGrid.kt`, `AnalysisRepository.kt`, `DesktopAudioEngine.kt` (406 lines), `main.kt`, `MainActivity.kt` (composition-root sections), plus grep-verified `RenderSnapshot` usage sites.

## Dev Agent Record

### Agent Model Used

opencode/big-pickle (Kotlin 2.4.10, Compose Multiplatform 1.11.1, SQLDelight 2.3.2 stack; AGP 8.13.2, Gradle 8.14.5)

### Debug Log References

- Task 1: `BarPhaseMathTest` (13 tests) written first — RED confirmed (`Unresolved reference 'BarPhaseMath'`, `:sharedCore:compileTestKotlinJvm FAILED`); implemented `BarPhaseMath.kt` — GREEN, real JUnit XML parsed: `tests=13 failures=0 errors=0`. One test-side arithmetic fix during GREEN (halfway through a 3848-frame bar is frame 1924, not 1920 — my test's error, not the implementation's).
- Task 2: `SnapshotHolderTest` +2 (non-NONE schedule round-trips through publish/current, proving `DeckSchedule`'s content-equality override; `MixSchedule.NONE` default) — RED confirmed (`Unresolved reference 'DeckSchedule'/'MixSchedule'/'schedule'`); implemented `MixSchedule.kt`, `RenderSnapshot.schedule`, port method `completedScheduleTargets(deckId)`, and transient stub overrides in all three implementers — GREEN: SnapshotHolderTest `tests=7 failures=0 errors=0`.
- Task 3: six deterministic `mixDeckChunk`-seam tests written first (exact chunk-by-chunk closure incl. a mid-chunk target; two targets one chunk; paused closes none + resumes; clear resets; two-deck independence; republish higher-base consistency) — behavioral RED confirmed against the stubs (6 failed of 19 completed); implemented desktop evaluation inside `mixDeckChunk` right after the audible-position advance + resets in `clearDecodedTrackSource`/`start()` + real port impl — GREEN: DesktopAudioEngineTest `tests=19 failures=0 errors=0`. Android native mirror (OboeEngine.h members+gate stores, OboeEngine.cpp evaluation after the `mAudibleFramesConsumed` fetch_add + resets in stop()/clearDecodedTrackSource, JNI exports `nativeSetDeckSchedule`/`nativeGetCompletedScheduleTargets`, OboeAudioEngine.publish per-deck push with absent-deck revocation) — `:platformAudio:assembleDebug` BUILD SUCCESSFUL (CMake both ABIs).
- Task 4: five publisher tests + FakeAudioEnginePort extension (per-deck audible positions, completion counters, captured last snapshot) + all three MixerControllerTest construction sites wired to a real `AnalysisRepository` over the shared in-memory DB — RED confirmed at compile (`No parameter with name 'analysisRepository' found` ×3 + positional mismatch). Implemented constructor param, `publishScheduleIfDue` (lock-free-against-render rationale documented), four event triggers (load, both analysis-resolved arms, tempo change, stop-after-dispatch), `SCHEDULE_WINDOW_BARS = 32`. GREEN: MixerControllerTest `tests=31 failures=1` where the 1 is the known-flaky polling-loop test (below); all 5 new tests pass.
- Known-flaky test verification (Story 3.1 procedure followed exactly): full-class run WITH changes — flaky test failed 2/3 class-level runs (passed isolated). Clean HEAD via `git stash --include-untracked` — run 1 passed, runs 2–3 FAILED (`failures=1` each, same "condition not met within 8000ms"). Same flake rate without my changes — pre-existing thread-pressure flakiness, NOT a regression; never touched it (belongs to done stories; sprint-status action item owns it).
- Task 5: instrumented test added mirroring the desktop contract on the real Oboe/JNI path; full regression executed with `--rerun-tasks`: `:sharedCore:jvmTest` 257/1/0 (the 1 = the verified-flaky polling-loop test), `:platformAudio:desktopTest` 51/0/0, `:platformAudio:testDebugUnitTest` 18/0/0, `:composeApp:desktopTest` 9/0/0, `:platformAudio:assembleDebug` (native CMake both ABIs) / `:composeApp:assembleDebug` / `:composeApp:compileKotlinDesktop` all BUILD SUCCESSFUL. `:platformAudio:connectedAndroidTest` on AVD `ocbp_fold` (booted headless, `sys.boot_completed=1`): **6 tests, 0 failures, 0 errors**, including the new schedule test; emulator killed via `adb emu kill`.

### Completion Notes List

1. **Task 1 path deviation (disclosed):** the story's Task 1 names the test at `.../com/ocbpautomixer/core/schedule/BarPhaseMathTest.kt`, but the production package is `com.ocbpautomixer.core.core.schedule` (house convention mirrors package paths) — test placed at `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/schedule/BarPhaseMathTest.kt`.
2. **Target timeline space (Dev Notes resolution, documented in `DeckSchedule`'s KDoc):** the task text says targets are master-frame-clock frames, but committing them in AUDIBLE-POSITION space is what makes closure like-for-like (`audible >= target`) and reset-consistent (`clearDecodedTrackSource` resets both position and counter). The master clock still owns all timing (AD-20): boundaries are derived from grid + committed tempo as pure frame math; they are merely *indexed* by audible position. This interpretation is written into the KDoc so Task 3.4's envelope work inherits it explicitly.
3. **Native schedule storage:** `OboeEngine` keeps per-deck fixed-capacity target storage (`kMaxScheduleTargets = 256`, publisher commits 32) written by the control thread via `setDeckSchedule`, gated release/acquire on a size atomic so `onAudioReady` never allocates or locks. The accepted TOCTOU (a mid-republish reader can see old size against half-written contents for at most one ~10ms callback) is disclosed on the members in `OboeEngine.h` — same shape Story 2.13 accepted for its counters; self-corrects next callback because `counted` is re-derived from the counter every evaluation.
4. **Publisher triggers are exactly the four event points** the story names (load, analysis-resolved ×2 arms, tempo change, stop) — no new timer/polling coroutine exists (grep-verified). Pause/resume deliberately does nothing (audible freezes while paused; committed targets close later) — documented in `publishScheduleIfDue`'s KDoc so a reviewer doesn't "fix" it. Stop publishes AFTER the `DeckStopped` dispatch so the publisher observes the cleared now-playing identity and takes the revoke branch; deck-scoping proven by the two-deck test.
5. **One test bug fixed during Task 4 GREEN** (test-side only, no production change): the detection-path test initially forgot `setAudiblePosition(30_000)`, so the fake's default 0 produced first boundary 0 vs expected 32_000 — caught by the failing assertion, fixed in the test.
6. **The decode-ahead-proxy test matches the story's literal shape:** detected path (~3.5s) so the real Deck's decode-ahead proxy runs far ahead (>1M frames, premise-checked after commit) while audible is held at 30_000 — committed first boundary is 32_000 (audible-derived), which no proxy-derived anchor could produce.
7. **Composition roots wired minimally:** `main.kt`/`MainActivity.kt` pass their already-constructed `analysisRepository` into `MixerController` (wiring-only, AD-18 respected); both compile clean.
8. **Scope discipline held:** no transition/envelope/gain-ramp logic, no SoundTouch wiring, no auto-DJ loop, no skip command, no schedule serialization fields, no UI changes, no `.sq` changes, no wall-clock timing anywhere in the new code; the 200ms transport-sync poll loop is untouched.

### File List

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/BarPhaseMath.kt` — CREATED — pure bar/phase math (Task 1).
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/schedule/BarPhaseMathTest.kt` — CREATED — 13 tests (Task 1).
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/MixSchedule.kt` — CREATED — `DeckSchedule` (content equality) + `MixSchedule`/`NONE` (Task 2).
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/AudioEnginePort.kt` — CHANGED — `RenderSnapshot.schedule` field, rewritten KDoc, new port method `completedScheduleTargets(deckId)` (Task 2).
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/audio/SnapshotHolderTest.kt` — CHANGED — +2 schedule round-trip tests (Task 2).
- `platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt` — CHANGED — per-deck completion counter, allocation-free evaluation in `mixDeckChunk`, resets in `clearDecodedTrackSource`/`start()`, real port impl (Task 3).
- `platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/DesktopAudioEngineTest.kt` — CHANGED — +6 evaluation tests (Task 3).
- `platformAudio/src/androidMain/cpp/OboeEngine.h` — CHANGED — schedule storage members + gate atomics + method declarations (Task 3).
- `platformAudio/src/androidMain/cpp/OboeEngine.cpp` — CHANGED — evaluation in `onAudioReady`, resets in `stop()`/`clearDecodedTrackSource`, `setDeckSchedule` + getter impls (Task 3).
- `platformAudio/src/androidMain/cpp/OboeEngineJni.cpp` — CHANGED — `nativeSetDeckSchedule`/`nativeGetCompletedScheduleTargets` exports (Task 3).
- `platformAudio/src/androidMain/kotlin/com/ocbpautomixer/audio/OboeAudioEngine.kt` — CHANGED — publish pushes per-deck schedules across JNI (absent deck revoked), real getter override, external declarations (Task 3).
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` — CHANGED — `analysisRepository` constructor param, `publishScheduleIfDue` publisher + KDoc, four event triggers, `SCHEDULE_WINDOW_BARS` (Task 4).
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` — CHANGED — FakeAudioEnginePort extension, shared-repo fixture wiring (3 sites), +5 publisher tests (Tasks 4–5).
- `platformAudio/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/audio/OboeAudioEngineInstrumentedTest.kt` — CHANGED — +1 on-device schedule-closure test (Task 5).
- `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt` — CHANGED — passes `analysisRepository` into `MixerController` (wiring only).
- `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt` — CHANGED — passes `analysisRepository` into `MixerController` (wiring only).

## Change Log

- 2026-08-21: Story 3.2 implemented (Tasks 1–5, red-green throughout). Built the frame-position target scheduling/publish mechanism Story 2.13 deferred: pure `BarPhaseMath` (commonMain), versioned committed-schedule channel (`MixSchedule`/`RenderSnapshot.schedule`/port getter), allocation-free render-side evaluation on both engines (desktop Kotlin + Oboe/JNI native), and the event-driven control-side publisher in `MixerController` consuming the true audible position. Full regression green except the pre-existing known-flaky `MixerControllerTest` polling-loop test (verified flaky on clean HEAD at the same rate; not touched, per procedure).
- 2026-08-21 — Review pass (Blind Hunter excluded after two empty results — same tooling failure mode Story 3.1 documented; Edge Case Hunter findings triaged by orchestrator): 3 patches applied — (1) `publishScheduleIfDue` now samples `baseCompletedTargets` AFTER computing boundaries, immediately before publish, narrowing the old-window-closure race window (residual microsecond TOCTOU disclosed in-code, same accepted shape as Story 2.13); (2) `BarPhaseMath.nextBarBoundaries`/`barPhase` fail closed when the effective beat interval saturates (degenerate tiny-positive tempo would otherwise wrap `barFrames` negative), each with a new regression test (+2 tests: jvmTest 257→259); (3) a non-null but empty sentinel grid now REVOKES the deck's schedule instead of committing a present-but-empty entry, with a new `MixerControllerTest` case arranging the sentinel row through the real repository cache path. 2 findings rejected after source verification: claimed native vector-realloc use-after-free (count is clamped to `kMaxScheduleTargets` at `OboeEngine.cpp:250`, capacity bounded/monotonic, residual mid-republish read is the already-disclosed accepted TOCTOU) and control-thread-synchronous sidecar read on tempo change (the story's specified design, matching the house-wide synchronous SQLDelight pattern; negligible at NFR-3 scale). Post-patch verification: `:sharedCore:jvmTest` 259 tests / 1 failure (the known-flaky polling-loop test only), `:platformAudio:desktopTest`, `:composeApp:desktopTest`, `:composeApp:compileKotlinDesktop` all green.

## Review Triage Log

### 2026-08-21 — Review pass
- intent_gap: 0
- bad_spec: 0
- patch: 3: (high 0, medium 1, low 2)
- defer: 0
- reject: 2
- addressed_findings:
  - `medium` `patch` `publishScheduleIfDue` sampled `baseCompletedTargets` before computing boundaries/publishing — a render-side closure of an old-window target landing in that window could collide counter indices across republish; reordered to sample last (immediately before publish) and disclosed the residual microsecond race in-code.
  - `low` `patch` `BarPhaseMath`: a degenerate tiny-positive tempo (e.g. 1e-30f) saturates the beat-interval division toward `Long.MAX_VALUE`; `interval * BEATS_PER_BAR` wraps negative producing decreasing "boundaries"/out-of-contract phase — both consumers now fail closed, covered by a new test.
  - `low` `patch` A persisted sentinel grid (`BeatGrid(0,0)`) reached via the resolver's verbatim cache path produced a present-but-empty `DeckSchedule` a presence-based consumer would misread as committed — empty boundaries now revoke, covered by a new test.
- reviewer note: Blind Hunter (adversarial-general) returned empty twice and was excluded per the Story 3.1 precedent; Edge Case Hunter returned 5 findings, all verified against source before classification.

## Auto Run Result

Status: done

**Summary:** Built the frame-position target scheduling/publish mechanism Story 2.13 deferred (the first builder of it, per the 2026-08-17 reframe): pure `BarPhaseMath` bar/phase math in commonMain, the committed-schedule channel (`MixSchedule`/`DeckSchedule` carried in `RenderSnapshot.schedule`, plus the `completedScheduleTargets(deckId)` port method), allocation-free render-side schedule evaluation on both engines (desktop Kotlin in `mixDeckChunk`; Oboe/JNI native with gate-store publish and JNI exports), and the event-driven control-side publisher in `MixerController` consuming the true audible position — never the decode-ahead proxy — with analysis-pending gating per AD-8. All scope boundaries held: no envelope/gain-ramp logic, no SoundTouch wiring, no auto-DJ loop, no skip command, no serialization fields, no UI changes, no SQL schema change, no wall-clock timing.

**Files changed** (commit `d5a65c0`, finalized `0b1deda`):
- `sharedCore/.../core/schedule/BarPhaseMath.kt` (NEW) + its 14-test jvmTest suite — pure math lane.
- `sharedCore/.../core/audio/MixSchedule.kt` (NEW) — committed-schedule types with content equality.
- `sharedCore/.../core/audio/AudioEnginePort.kt` — `RenderSnapshot.schedule`, rewritten stale KDoc, new port getter.
- `platformAudio/.../DesktopAudioEngine.kt` / `OboeEngine.h/.cpp/OboeEngineJni.cpp` / `OboeAudioEngine.kt` — render-side evaluation + resets on both engines.
- `sharedCore/.../core/core/MixerController.kt` (+`analysisRepository` param, publisher, 4 event triggers) wired through `main.kt`/`MainActivity.kt`.
- Tests extended: `SnapshotHolderTest`, `MixerControllerTest`, `DesktopAudioEngineTest`, `OboeAudioEngineInstrumentedTest`.

**Review findings breakdown:** 3 patches applied (late base-sampling reorder; tiny-tempo overflow fail-closed guard; sentinel-grid revoke instead of empty-entry commit — each with a new regression test), 0 deferred, 2 rejected after source verification (native vector-realloc UAF claim — count clamped at `OboeEngine.cpp:250`; control-thread-synchronous sidecar read — specified design). Blind Hunter excluded after two empty results (Story 3.1 precedent).

**Follow-up review recommended:** false — patches were few, localized, low-severity, and each covered by a new test.

**Verification performed:** full regression with real parsed JUnit counts — `:sharedCore:jvmTest` 259 tests (sole failure = known-flaky polling-loop test, proven flaky on clean HEAD via stash, owned by an open sprint-status action item), `:platformAudio:desktopTest` 51/0, `:platformAudio:testDebugUnitTest` 18/0, `:composeApp:desktopTest` 9/0, `:platformAudio:assembleDebug` (CMake both ABIs) / `:composeApp:assembleDebug` / `:composeApp:compileKotlinDesktop` BUILD SUCCESSFUL, `:platformAudio:connectedAndroidTest` 6/0 on the `ocbp_fold` AVD including the new on-device schedule-closure test. Post-review-patch re-run: jvmTest+desktopTest parsed 310 tests / 1 failure (the same known-flaky test only).

**Residual risks:** the disclosed microsecond base-sampling TOCTOU (same accepted shape as Story 2.13's counters; consumers arrive in Stories 3.4/3.6); pre-SoundTouch (Story 3.4) a non-default committed tempo makes boundaries diverge from unscaled audible playback by design; the known-flaky `MixerControllerTest` polling-loop test remains open under its sprint-status action item.
