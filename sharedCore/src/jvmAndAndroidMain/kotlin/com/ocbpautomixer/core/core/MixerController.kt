package com.ocbpautomixer.core.core

import com.ocbpautomixer.core.analysis.TrackAnalysisResolver
import com.ocbpautomixer.core.audio.AudioEnginePort
import com.ocbpautomixer.core.audio.CrossfaderCurve
import com.ocbpautomixer.core.audio.Deck
import com.ocbpautomixer.core.audio.DeckSchedule
import com.ocbpautomixer.core.audio.DeckTransportState
import com.ocbpautomixer.core.audio.EqCurve
import com.ocbpautomixer.core.audio.GainRamp
import com.ocbpautomixer.core.audio.MixSchedule
import com.ocbpautomixer.core.audio.RenderSnapshot
import com.ocbpautomixer.core.core.schedule.BarPhaseMath
import com.ocbpautomixer.core.core.schedule.DeckEqAutomation
import com.ocbpautomixer.core.core.schedule.TransitionPattern
import com.ocbpautomixer.core.core.schedule.TransitionPatternRegistry
import com.ocbpautomixer.core.core.schedule.TransitionPlanner
import com.ocbpautomixer.core.metadata.AnalysisRepository
import com.ocbpautomixer.core.metadata.AudioSource
import com.ocbpautomixer.core.metadata.LibraryConfigStore
import com.ocbpautomixer.core.metadata.LibraryFilter
import com.ocbpautomixer.core.metadata.LibraryRepository
import com.ocbpautomixer.core.metadata.audioSourceFor
import com.ocbpautomixer.core.persist.EpochProgress
import com.ocbpautomixer.core.persist.SessionEpochMapper
import com.ocbpautomixer.core.persist.SessionSnapshot
import com.ocbpautomixer.core.persist.SessionStore
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.coroutineScope
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * Analysis-lane worker (handoff/sprint-change 2026-09-08; hoisted to module-level scope by
 * sprint-change 2026-09-09 so [MixCycleEngine.awaitAnalysis]'s engine-kicked detection shares
 * the same lane instead of a private one): the paced `detectAndPersist` decode at
 * `TrackAnalysisResolver.CHUNK_PACING_MS` finished in ~21 s wall-clock at
 * normal thread priority, but ran on a shared `Dispatchers.IO` pool thread that competed
 * at parity with the real-time audio writer / `Deck` decode-ahead threads — starving them
 * (sustained +25-28/poll `underrun count is now …` during load phases) and, because AD-13
 * drops audio while the master clock advances, drifting the playing deck's audible beats
 * ahead of the clock the incoming deck aligns to → off-beat mixes.
 *
 * Fixed here by dispatching analysis on a DEDICATED single-thread executor pinned to
 * `Thread.MIN_PRIORITY` (JVM 1; ART maps this through its own scheduler on Android). It is
 * genuinely background — analysis never competes at parity with the writer. Shared across
 * all controller instances (lazy, single module-level daemon thread) rather than
 * per-controller so the ~180-controller test suite doesn't leak a thread per instance;
 * daemon threads never block JVM exit either way. An `ExecutorCoroutineDispatcher` still
 * supports structured cancellation, so the child `launch` at the `detectAndPersist` call
 * site keeps cancelling in-flight analysis on track-switch/stop exactly as before.
 *
 * Permanently retained once created (deliberately) — this daemon lives for the process, so
 * there is no executor to shut down and no ownership to thread through the controller
 * lifecycle or the test harness.
 */
internal val ANALYSIS_DISPATCHER: kotlinx.coroutines.CoroutineDispatcher by lazy {
    Executors.newSingleThreadExecutor { r ->
        Thread(r, "ocbp-analysis").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }.asCoroutineDispatcher()
}

/** handoff/sprint-change 2026-09-09 (Fix 3): per-deck natural-EOS teardown latch — carries the
 *  previous sync tick's true audible position (to detect the drained ring) and a one-shot
 *  `cleared` flag so the clear fires exactly once per natural-end episode. */
private class NaturalEndOfStreamTracker {
    var audibleAtPreviousTick: Long? = null
    var cleared = false
}

/**
 * Orchestrates the real side effects (`Deck`/`AudioEnginePort`/`TrackAnalysisResolver`) behind
 * the command pipeline (Story 2.5, AD-3). This is the ONLY class that touches `Deck`,
 * `TrackAnalysisResolver`, and `AudioEnginePort` together — [MixerState]/[Command]/[MixerReducer]/
 * [MixerStore] (all `commonMain`) have zero dependency on any of them (AD-18 layering).
 *
 * Placed in `jvmAndAndroidMain` (not `commonMain`) because it depends on [Deck] and
 * [TrackAnalysisResolver], both already placed there (Story 2.3/2.4's own precedent, needed for
 * `java.lang.Thread`/jaudiotagger respectively), plus `kotlinx-coroutines-core`'s
 * `CoroutineScope`/`Dispatchers`/`Job` (JVM-family-safe, no platform-specific extension needed).
 *
 * **No `Dispatchers.Main` hop anywhere in this class** — `MixerStore`'s `MutableStateFlow`-based
 * dispatch is thread-safe from any thread by construction, and Compose's `collectAsState()`
 * (wired in `App.kt`) safely bridges flow emissions into recomposition regardless of the emitting
 * thread. This is a genuine simplification over the pre-Story-2.5 `App.kt`, which needed
 * `withContext(Dispatchers.Main) { ... }` purely because it mutated Compose `mutableStateOf` vars
 * directly.
 *
 * Story 2.10: both [DeckId.DECK_1] and [DeckId.DECK_2] have live [Deck] instances wired in via
 * [decks] (composed by `MainActivity.kt`/`main.kt`) — each deck's transport commands are scoped
 * by [deckId] all the way down to the deck-scoped [AudioEnginePort] calls, so two decks can be
 * playing simultaneously and pause/stop one without touching the other.
 */
@OptIn(ExperimentalUuidApi::class)
class MixerController(
    private val decks: Map<DeckId, Deck>,
    private val audioEnginePort: AudioEnginePort,
    private val trackAnalysisResolver: TrackAnalysisResolver,
    // Story 3.2 Task 4: the schedule publisher reads resolved analyses (beat grids) through the
    // single shared repository lane - never its own sidecar/DB access path (AD-9's "only the
    // control thread touches the sidecar", and Story 2.2's contract that Epic 3 consumes the
    // Analyzer/repository interface rather than opening its own lane).
    private val analysisRepository: AnalysisRepository,
    /** Story 3.6 (FR-3.6): force-track override — resolves a track by primary key when the
     *  caller bypasses the picker. Nullable so tests of earlier stories compile unchanged. */
    private val libraryRepository: LibraryRepository? = null,
    /**
     * Story 3.5 Task 6 (FR-4.1): read-only source for the user's currently active library
     * filter — consulted ONLY when a track loads onto an otherwise fully-idle mixer (starting a
     * new hands-free set) so the very first auto-DJ mix cycle honors the same Genre/Artist/
     * Album/Year scope the user was browsing under (FR-1.2/1.3), not an unfiltered library. That
     * first call's filter becomes `lastMixCycleFilter` for the rest of the session (every later
     * cycle/skip/force-track reuses it) — get it right once here. Nullable so tests of earlier
     * stories compile unchanged; a null store (or no persisted filter) degrades to the empty
     * include-all filter, never a crash.
     */
    private val libraryConfigStore: LibraryConfigStore? = null,
    /**
     * Story 3.5 Task 6, review patch 2026-08-27: gates the "first track onto an otherwise-idle
     * mixer engages auto-DJ and bootstraps the first mix cycle" behavior. A test-injection seam
     * with an EXPLICIT production opt-in: tests that need precise manual control over exactly
     * when the first `requestMixCycle` fires (arming/skip/force-track/loop-continuation tests
     * predating this story, which drive `onTrackTap` then `requestMixCycle` as two separate,
     * deliberately sequenced steps) leave the `false` default so their own explicit call is the
     * only one that runs; the composition roots pass `true` explicitly. Default flipped from
     * `true` (review): a footgun default would silently bootstrap a mix the moment any future
     * constructor site (a test, a restored-session carrier, an embedder) constructs a controller
     * without thinking about engagement.
     */
    private val autoDjBootstrapEnabled: Boolean = false,
    // Story 2.7: test-injection seam ONLY — do not expose as a user-facing setting (see KDoc on
    // `onEqChanged`). Default is the real AD-4/AC-3 "3 seconds" requirement.
    private val automationResumeDelayMs: Long = 3_000L,
    // Story 3.3: the one-shot mix-cycle engine (pick → gate → commit → fall-through). Nullable
    // only in the sense that tests of earlier stories construct the controller without one —
    // production wiring (Task 5) always supplies it; a null engine makes requestMixCycle a no-op.
    private val mixCycleEngine: MixCycleEngine? = null,
    /**
     * Story 3.4 Task 6: pacing for the armed-transition awaits (deferred start / completion
     * stop) — a control-side poll PACE over the true render-side audible position, not musical
     * timing (AD-20 governs musical scheduling; this exists only so the await doesn't spin).
     * Injectable for tests.
     */
    private val transitionPollIntervalMs: Long = DEFAULT_TRANSITION_POLL_INTERVAL_MS,
    /**
     * Liveness guard for those awaits, same pattern as [MixCycleEngine]'s bounded wait:
     * consecutive polls with an UNCHANGED audible reading before the wait is abandoned anyway.
     * Expiry degrades to acting immediately (start/stop now) — never a hang.
     */
    private val transitionMaxStalledPolls: Int = DEFAULT_TRANSITION_MAX_STALLED_POLLS,
    /**
     * Mix-patterns: the product seam for choosing WHICH [TransitionPattern] a committed transition
     * plays. Defaults to a uniform random pick from [TransitionPatternRegistry] — the "random
     * selection of how the mix occurs" behavior — and is injectable so tests can pin a fixed
     * pattern (exact envelope assertions stay deterministic). Adding a pattern to the registry is
     * all it takes for the rotation to include it.
     */
    private val transitionPatternSelector: () -> TransitionPattern = TransitionPatternRegistry::random,
    /**
     * Story 4.1 (FR-4.2, AD-5): the session store backing [saveSession]/[restoreSession].
     * Nullable so tests of earlier stories construct the controller unchanged; production wiring
     * supplies it. When null, [saveSession] is a no-op (nothing to persist to) and
     * [restoreSession] is a no-op (nothing was loaded through a store).
     */
    private val sessionStore: SessionStore? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store = MixerStore()

    /**
     * Story 3.3: this controller instance's mix-session identity — originated HERE (the one
     * production sessionId source, closing Story 3.1's "no production source exists" gap), used
     * for every `requestMixCycle` the UI triggers. Random per app launch by design: a killed/
     * restarted app starts a fresh session (Story 4.1 owns restore semantics).
     */
    private val sessionId: String = Uuid.random().toString()

    /**
     * Story 4.1 review P2: idempotency guard for [restoreSession] — restore runs exactly once per
     * controller lifetime, whatever the caller's lifecycle. The composition root re-fires its
     * cold-open restore on Activity recreation (rotation/fold) after calling saveSession() in
     * onDestroy, which would otherwise re-restore mid-lifecycle over the live decks; the first
     * restore through this guard sticks and every later call is a no-op.
     */
    private var restoredOnce = false

    /**
     * Story 4.1 review decision D2: last periodic-save wall-clock timestamp (debounce anchoring
     * only — AD-20's master frame clock owns musical timing). Write-guarded by the transport-sync
     * loop, which runs on a single `Dispatchers.Default` coroutine, so no lock is needed.
     */
    private var savedAtMs = 0L

    /** Story 3.3: the in-flight mix cycle, if any — a new request supersedes (cancels) it. */
    private var mixCycleJob: Job? = null

    /**
     * Library BPM/Camelot-key scan: the in-flight full-library scan, if any. Unlike
     * [mixCycleJob], a new [onScanLibrary] call does NOT supersede an in-flight one — it is
     * refused (returns `false`) instead, since a scan runs to completion over potentially the
     * whole library and re-starting it mid-way would just repeat already-done work.
     */
    private var libraryScanJob: Job? = null

    /**
     * Story 3.5: the active library filter captured at mix-cycle request time — used by the
     * auto-DJ loop to re-trigger the next cycle on transition completion without requiring the
     * caller to re-provide it.
     *
     * review, code review 2026-08-27: `@Volatile` — written by [requestMixCycle] and read by the
     * loop's re-arm hooks from other `Dispatchers.Default` coroutines ([maybeContinueAutoDjLoop],
     * [degradeAndContinueLoop], [maybeReArmRestoredSet]); a torn read could re-trigger a cycle
     * with a half-constructed filter object.
     */
    @Volatile
    private var lastMixCycleFilter: LibraryFilter = LibraryFilter()

    /**
     * Story 3.4 review fix: monotonic generation counter for armed transitions. Incremented on
     * every interrupt; armCommittedTransition captures the current generation and its finally block
     * only revokes envelopes when the generation still matches — preventing a superseded cycle's
     * finally from wiping the successor's freshly-armed envelopes.
     */
    private var armedGeneration = 0

    // review, code review 2026-08-15: ConcurrentHashMap (not a plain mutableMapOf) — read/written
    // from launched coroutines running on Dispatchers.Default's multi-threaded pool; a plain
    // HashMap is not safe under concurrent read-modify-write from separate threads.
    private val loadJobs = ConcurrentHashMap<DeckId, Job>()

    // Story 2.7 (AD-4/AC-3): one pending resume-timer job per (deck, band) - cancel-then-relaunch
    // on every user touch, same pattern as loadJobs above.
    private val eqResumeJobs = ConcurrentHashMap<Pair<DeckId, EqBand>, Job>()

    // Story 2.8 (AD-4/AC-2/AC-3): one pending resume-timer job per deck for tempo/phase - unlike
    // eqResumeJobs, there is only one tempo control and one phase control per deck, so a plain
    // DeckId key suffices (no Pair needed).
    private val tempoResumeJobs = ConcurrentHashMap<DeckId, Job>()
    private val phaseResumeJobs = ConcurrentHashMap<DeckId, Job>()

    // Story 2.26 (gain fader, sprint-change-proposal-2026-09-10-gain-fader.md): one pending
    // resume-timer job per deck for gain — same plain-DeckId-key pattern as tempo/phase.
    private val gainResumeJobs = ConcurrentHashMap<DeckId, Job>()

    /**
     * Story 2.26: each deck's TRUE automation envelope — the one the ARM path commits to the
     * render graphs AND records here; the REVOKE path clears it. The published render envelope
     * may temporarily be the USER's static hold instead (see [onGainChanged]); this map is the
     * arbiter the resume hand-back ramps TOWARD (`resumeGainAutomation`). Written ONLY by the
     * arm/revoke/interrupt/degrade paths, never by the user hold. Same ConcurrentHashMap
     * rationale as the job maps (controlled from the same `Dispatchers.Default` coroutines).
     */
    private val automationEnvelopes = ConcurrentHashMap<DeckId, GainRamp>()

    // handoff/sprint-change 2026-09-09 (Fix 3): per-deck natural end-of-stream teardown state —
    // edge-triggered latch so a drained dead deck clears its decoded source exactly once, and is
    // re-armed when a re-load brings isAtEndOfStream back false. Same ConcurrentHashMap rationale
    // as loadJobs (read/written by the transport-sync coroutine only, but consistent with the
    // file's existing deck-scoped maps).
    private val naturalEosTrackers = ConcurrentHashMap<DeckId, NaturalEndOfStreamTracker>()

    val state: StateFlow<MixerState> get() = store.state

    // --- Story 3.2 Task 4: the committed-schedule publisher (AD-20) ---
    //
    // The controller is the sole production publisher of [RenderSnapshot]s (the only other
    // publish() callers are Story 2.1's soak harnesses), so it safely owns the last-published
    // snapshot here and merges each deck's schedule into it. Publishing is event-driven - called
    // exactly when a schedule-relevant input changes (track resolved, tempo changed, deck
    // stopped) - never on a polling cadence (AD-20).

    private val publishLock = Any()
    private var lastPublishedSnapshot = RenderSnapshot()

    /**
     * Recomputes [deckId]'s committed schedule segment and publishes the merged snapshot.
     *
     * A deck with no now-playing track, or whose track has no analysis yet (no beat grid -
     * AD-8: analysis-pending is never scheduled on), gets its schedule REVOKED (absent from
     * the snapshot). Otherwise the deck's bar boundaries over the next [SCHEDULE_WINDOW_BARS]
     * bars are committed, anchored past the deck's TRUE render-side audible position
     * ([AudioEnginePort.audiblePositionFrames] - never `Deck.positionFrames`, the decode-ahead
     * proxy that only serves the progress line), with [DeckSchedule.baseCompletedTargets]
     * sampled from the engine so re-publishes stay index-consistent with what the real-time
     * side has already closed.
     *
     * Runs on the control thread under [publishLock]; the repository read is a fast local SQL
     * lookup. The lock serializes publishes only - the audio side reads the published snapshot
     * through the port's own lock-free boundary (AD-14).
     *
     * **Pause/resume deliberately does NOTHING here** (no trigger, no republish): the audible
     * position freezes while a deck is paused (Story 2.13's proven pause-freeze semantics), so
     * committed targets simply close later in real time and re-close nothing on resume. Do not
     * "fix" this by republishing on play/pause - it is by design.
     *
     * Window exhaustion is handled lazily: every invocation recomputes the full window from the
     * live audible position, so any subsequent event (tempo tweak, next analysis, and - from
     * Story 3.5 onward - each auto-DJ cycle) extends the window naturally. There is deliberately
     * NO periodic re-publish job to keep the window topped up: that would be exactly the polling
     * cadence AD-20 forbids (see Dev Notes' accepted MVP interpretation).
     */
    private fun publishScheduleIfDue(deckId: DeckId) {
        synchronized(publishLock) {
            val deckState = store.state.value.decks[deckId]
            val trackId = deckState?.nowPlayingTrackId
            var deckSchedule: DeckSchedule? = null
            if (trackId != null) {
                val grid = runCatching { analysisRepository.loadAnalysis(trackId) }.getOrNull()?.beatGrid
                if (grid != null) {
                    // Boundaries first, base LAST: sampling the completion counter as late as
                    // possible (immediately before the publish) minimizes the window in which a
                    // render-side closure of an old-window target could land between the sample
                    // and the atomic publish. The residual microsecond race is the same shape
                    // Story 2.13 accepted for its counters — accepted and disclosed, not
                    // over-synchronized.
                    val barTargetFrames = BarPhaseMath.nextBarBoundaries(
                        grid = grid,
                        tempo = deckState.tempo,
                        fromFrameInclusive = audioEnginePort.audiblePositionFrames(deckId),
                        count = SCHEDULE_WINDOW_BARS,
                    ).toLongArray()
                    // An empty boundary array (e.g. a persisted sentinel grid, or a fail-closed
                    // tempo) must REVOKE the deck's schedule, not commit a present-but-empty
                    // entry a presence-based consumer would misread as "committed" (AD-8).
                    if (barTargetFrames.isNotEmpty()) {
                        deckSchedule = DeckSchedule(
                            baseCompletedTargets = audioEnginePort.completedScheduleTargets(deckId),
                            barTargetFrames = barTargetFrames,
                        )
                    }
                }
            }
            val merged = lastPublishedSnapshot.schedule.decks.toMutableMap()
            if (deckSchedule == null) merged.remove(deckId) else merged[deckId] = deckSchedule
            // Story 3.4, Task 3: the same republish carries this deck's committed tempo into
            // RenderSnapshot.tempos (the render side feeds SoundTouch from it, AD-16). A deck with
            // no loaded track revokes its entry (absent = identity 1f) — same revoke-not-empty
            // rule as schedules. Envelopes ride along untouched via copy(): envelope changes go
            // through [publishEnvelopeChange], keeping ONE documented publish mechanism.
            val mergedTempos = lastPublishedSnapshot.tempos.toMutableMap()
            if (trackId != null) mergedTempos[deckId] = deckState!!.tempo else mergedTempos.remove(deckId)
            val snapshot = lastPublishedSnapshot.copy(
                schedule = MixSchedule(merged),
                tempos = mergedTempos,
            )
            audioEnginePort.publish(snapshot)
            lastPublishedSnapshot = snapshot
        }
    }

    /**
     * Story 3.4, Task 3: commits/revokes one deck's transition envelope ([GainRamp]) under the
     * same [publishLock]-serialized, read-modify-write, whole-snapshot-swap discipline as
     * [publishScheduleIfDue]. `null` ramp = revoke (removed from the map — absent means identity
     * gain, never a committed degenerate ramp). RENDER-ONLY: the true-envelope record
     * ([automationEnvelopes]) is untouched — [resumeGainAutomation] publishes resume ramps here
     * (render-only, the record must keep the TRUE schedule ramp), while [armCommittedTransition]
     * commits BOTH through [publishEnvelopeChangeAndRecord] so the record can never drift from
     * what the render runs.
     */
    private fun publishEnvelopeChange(deckId: DeckId, ramp: GainRamp?) {
        synchronized(publishLock) {
            publishEnvelopeChangeLocked(deckId, ramp)
        }
    }

    /** Must be called while holding [publishLock]. */
    private fun publishEnvelopeChangeLocked(deckId: DeckId, ramp: GainRamp?) {
        val merged = lastPublishedSnapshot.envelopes.toMutableMap()
        if (ramp == null) merged.remove(deckId) else merged[deckId] = ramp
        val snapshot = lastPublishedSnapshot.copy(envelopes = merged)
        audioEnginePort.publish(snapshot)
        lastPublishedSnapshot = snapshot
    }

    /**
     * Story 2.26 review patch (resume-vs-arm clobber): commits a render envelope AND the
     * true-envelope record in ONE critical section. `record = false` publishes render-only (the
     * resume hand-back's resume ramp — the record must keep the TRUE schedule ramp);
     * [onlyIfCurrent], when set, is evaluated INSIDE the lock and aborts the commit when the
     * true-envelope record no longer matches — so a stale gain-resume publish can never land over
     * a concurrently armed ramp or a revoke (the old publish-then-record split let a torn
     * intermediate state decide a "loser" that then overwrote the winner's envelope with its own).
     */
    private fun publishEnvelopeChangeAndRecord(
        deckId: DeckId,
        ramp: GainRamp?,
        record: Boolean = true,
        onlyIfCurrent: (() -> Boolean)? = null,
    ) {
        synchronized(publishLock) {
            if (onlyIfCurrent?.invoke() == false) return
            publishEnvelopeChangeLocked(deckId, ramp)
            if (record) {
                if (ramp == null) automationEnvelopes.remove(deckId) else automationEnvelopes[deckId] = ramp
            }
        }
    }

    /**
     * Story 2.18 (AD-2's "master"/"mixer" render-graph stages, AD-21): commits the current
     * `MixerState.masterVolume`/`crossfader` to the render engine under the same
     * [publishLock]-serialized, read-modify-write, whole-snapshot-swap discipline as
     * [publishScheduleIfDue]/[publishEnvelopeChange]. Always reads live `store.state.value` (never
     * a captured value), so calling this from multiple sites (a control change, [start], a
     * restored session) is safe — whichever call lands last simply republishes the
     * then-current state.
     */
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

    /**
     * Story 2.19 (AD-2's "3-band EQ" render-graph stage): recomputes [deckId]'s biquad
     * coefficients from its current `EqState` and publishes them under the same
     * [publishLock]-serialized, read-modify-write discipline as [publishEnvelopeChange]/
     * [publishMixerLevels] — per-deck, not global, since EQ (unlike master volume/crossfader) is
     * scoped to one deck at a time. A deck with no [DeckState] entry is skipped (defensive —
     * should not happen in production, both decks always exist in [MixerState]).
     */
    private fun publishEqCoefficients(deckId: DeckId) {
        synchronized(publishLock) {
            val eq = store.state.value.decks[deckId]?.eq ?: return@synchronized
            val merged = lastPublishedSnapshot.eqCoefficients.toMutableMap()
            merged[deckId] = EqCurve.coefficientsFor(eq, AUDIO_SAMPLE_RATE_HZ)
            val snapshot = lastPublishedSnapshot.copy(eqCoefficients = merged)
            audioEnginePort.publish(snapshot)
            lastPublishedSnapshot = snapshot
        }
    }

    /**
     * Story 4.1 (FR-4.2, AD-5): serializes the current engine state + epoch re-anchor progress
     * into a [SessionSnapshot] and persists via [sessionStore]. Called on process teardown
     * (Android `onTaskRemoved`/activity finish, desktop window close) so a killed/restarted app
     * resumes at the same musical point.
     *
     * Epoch progress is captured as time-in-current-track (never an absolute frame count), and
     * `mixTimelinePosition` is 0 — plan history is per-launch-session (`sessionId` is random per
     * launch), so no prior timeline carries over; the successful resume path is deck-position
     * re-anchor via [SessionEpochMapper]. Plan-history restore is a future enhancement beyond
     * this story's acceptance scope (the ACs require deck states, envelope, and automation flags,
     * all of which [MixerState] already carries).
     */
    fun saveSession() {
        val sessionStore = sessionStore ?: return
        val state = this.store.state.value
        buildSnapshot(state)?.let { sessionStore.save(it) }
    }

    /**
     * Story 4.1 review decision D2: debounced periodic save driven by the transport-sync loop so
     * a session survives not just graceful teardown but an LMK kill/force-stop where no teardown
     * callback fires (AD-5). Runs on the same `Dispatchers.Default` loop as the transport sync —
     * never the main thread — and rides [SessionStore.save]'s no-throw guarantee (review P1), so
     * a disk hiccup costs one missed snapshot and nothing else. The epoch contract is unchanged:
     * each write re-captures time-in-current-track from the live deck positions.
     *
     * @param now wall-clock `System.currentTimeMillis()` — debounce anchoring only, never used
     * for musical timing (AD-20 the master frame clock owns that).
     */
    private fun periodicSaveIfDue(now: Long) {
        if (sessionStore == null) return
        if (now - savedAtMs < PERIODIC_SAVE_INTERVAL_MS) return
        val anyPlaying = store.state.value.decks.values.any { it.transportState == DeckTransportState.PLAYING }
        if (!anyPlaying) return
        savedAtMs = now
        saveSession()
    }

    /** Returns the snapshot to persist, or `null` when there is no deck to anchor epoch progress
     *  on (review P3 — schema-valid but structurally corrupt JSON must not crash the save with
     *  `.first()` on an empty decks map). */
    private fun buildSnapshot(state: MixerState): SessionSnapshot? {
        // Pick the playing deck, else the first non-stopped deck, else Deck 1 as fallback.
        val target = state.decks.entries
            .firstOrNull { it.value.transportState == DeckTransportState.PLAYING }
            ?: state.decks.entries.firstOrNull { it.value.transportState != DeckTransportState.STOPPED }
            ?: state.decks.entries.firstOrNull()
            ?: return null
        val epochProgress = EpochProgress(
            currentTrackId = target.value.nowPlayingTrackId,
            timeInCurrentTrackMs = SessionEpochMapper.framesToMs(target.value.positionFrames),
            mixTimelinePosition = 0,
        )
        return SessionSnapshot(
            mixerState = state,
            epochProgress = epochProgress,
        )
    }

    /**
     * Story 4.1 (FR-4.2, AD-5): hydrates the engine from a restored [snapshot], re-anchoring the
     * deck positions via [SessionEpochMapper] (clock already reset at frame 0 by process start,
     * AD-20). Runs once per controller lifetime (review P2 — see [restoredOnce]); later calls are
     * no-ops so Activity recreation cannot re-restore mid-lifecycle. Restoring is a
     * projection-safe operation: the restored [MixerState] flows through the one command pipeline
     * ([Command.SessionRestored]) exactly like every other state change (AD-3).
     *
     * **Review decision D1 (engine reconnect):** beyond the state projection, every deck whose
     * restored state says a track is loaded and live is re-loaded onto the real [Deck] and
     * resumed — without this, no audio resumes and the 200 ms transport-sync poller clobbers the
     * restored "playing at position" state from the fresh STOPPED decks within a render frame.
     * Position is from the track head: decode-seek infrastructure does not exist in the render
     * graph (a deferred item; the poller re-syncs the projection to the real deck's head position
     * on the first tick either way). PAUSED decks restore loaded-but-silent; STOPPED decks are
     * left clean (their restored state has no track loaded under normal reducer semantics).
     */
    fun restoreSession(snapshot: SessionSnapshot) {
        if (restoredOnce) return
        restoredOnce = true
        val reanchored = SessionEpochMapper.applyEpochReanchor(snapshot)
        store.dispatch(Command.SessionRestored(reanchored))
        // Story 2.18 (AC-4): a restored session's masterVolume/crossfader must also reach the
        // engine — start() and restoreSession() run from separate, unsequenced LaunchedEffect
        // blocks in the composition roots (this restore path itself hops through
        // Dispatchers.IO), so there is no guaranteed ordering between "engine starts with default
        // levels" and "session restores possibly-different persisted levels." Always reading
        // live store.state.value (never a captured value) makes calling this from both sites
        // safe regardless of which runs last.
        publishMixerLevels()
        // Story 2.19: same rationale, per-deck — a restored session's non-flat EQ must also reach
        // the engine (flat EQ's coefficients already equal the render side's identity default, so
        // this is only observable when a restored deck's EQ is NOT flat, but the fix is the same
        // shape regardless).
        for (deckId in DeckId.entries) {
            publishEqCoefficients(deckId)
        }
        reconnectRestoredDecks(reanchored)
        // Story 3.5 review patch 2026-08-27 (patch 6): a restored session with auto-DJ engaged
        // must resume the auto-DJ loop itself (AD-5) — see [maybeReArmRestoredSet].
        maybeReArmRestoredSet(reanchored)
    }

    /**
     * Review decision D1: reloads the restored deck states onto the real [Deck]s so the set
     * actually resumes. Skips gracefully when no library repository was wired (tests of earlier
     * stories construct the controller without one) or the track is gone/unloadable — a failed
     * reconnect degrades to the restored projection + the deck's own error message, never a hang.
     */
    private fun reconnectRestoredDecks(state: MixerState) {
        val libraryRepository = libraryRepository ?: return
        for ((deckId, deckState) in state.decks) {
            val trackId = deckState.nowPlayingTrackId ?: continue
            val savedTransport = deckState.transportState
            // Review decision D2 / patch 4.4-2026-09-01: the restored deck state carries the
            // persisted FR-2.5 lock (or last user tempo) and its automation-engaged flag (AD-5).
            // Task 7.1 now resets tempo to identity on DeckTrackLoaded, so this path must
            // re-apply the saved ratio IMMEDIATELY afterwards — otherwise a session killed
            // mid-set with an active lock resumes the deck at natural speed and computes the
            // next freed-deck lock against the wrong reference. Mirror the auto-commit's
            // reset-then-lock pattern (armCommittedTransition); isUserInitiated carries the
            // saved engaged-state so a user-held tempo does not turn into a fake automation hold.
            val savedTempo = deckState.tempo
            val savedTempoLocked = deckState.automationEngaged.getOrDefault(ControlId.TEMPO, false)
            // A STOPPED deck restores clean with no media behind it; only live decks (PLAYING or
            // PAUSED) need a real decoder re-linked behind the restored state.
            if (savedTransport != DeckTransportState.PLAYING && savedTransport != DeckTransportState.PAUSED) continue
            val deck = decks[deckId] ?: continue
            val track = runCatching { libraryRepository.getById(trackId) }.getOrNull() ?: continue
            val source = audioSourceFor(track.uri)
            if (!deck.canLoad(source)) {
                store.dispatch(Command.DeckMessage(deckId, Command.CANNOT_PLAY_MESSAGE))
                continue
            }
            loadJobs[deckId]?.cancel()
            loadJobs[deckId] = scope.launch {
                audioEnginePort.clearDecodedTrackSource(deckId)
                deck.load(source)
                val loadError = deck.lastError
                if (loadError != null) {
                    store.dispatch(Command.DeckMessage(deckId, loadError))
                    return@launch
                }
                audioEnginePort.useDecodedTrackSource(deckId)
                store.dispatch(Command.DeckTrackLoaded(deckId, track.id, track.title, track.artist))
                // Re-apply the persisted ratio (values are already TEMPO_MIN/MAX-coerced on
                // save; re-coercion is a no-op). DeckTempoChanged with a lock-engaged deck
                // restores both the value and the automation flag the load just cleared.
                store.dispatch(
                    Command.DeckTempoChanged(
                        deckId = deckId,
                        value = savedTempo,
                        isUserInitiated = !savedTempoLocked,
                    ),
                )
                // Same commit-on-resolution as onTrackTap + Task 7.1 reorder (patch 4.4-2026-09-01):
                // publish the re-applied tempo BEFORE starting playback so a restored playing deck
                // never renders a stretch at identity; analysis-pending tracks revoke their
                // schedule, analyzed ones commit at once (AD-8).
                publishScheduleIfDue(deckId)
                if (savedTransport == DeckTransportState.PLAYING) {
                    audioEnginePort.setDecodedSourcePaused(deckId, false)
                    deck.play()
                    store.dispatch(Command.DeckPlaying(deckId))
                } else {
                    audioEnginePort.setDecodedSourcePaused(deckId, true)
                    // Deck has no load-without-play: start then immediately pause so the
                    // decode-ahead loop stays idle and the projection matches the paused state.
                    deck.play()
                    deck.pause()
                    store.dispatch(Command.DeckPaused(deckId))
                }
            }
        }
    }

    /**
     * Starts the audio engine and the transport-sync polling loop. Call once, from the
     * composition root (`App.kt`'s `LaunchedEffect(Unit) { mixerController.start(...) }`).
     *
     * @param onEngineStartFailed review, code review 2026-08-15: the pre-Story-2.5 `App.kt`
     * surfaced an audio-engine start failure via its own app-level `message` state
     * (`message = "Could not start the audio engine."`) — that feedback was silently dropped when
     * this method replaced the old `LaunchedEffect`. A start failure has no dedicated
     * [MixerState] field (it is not deck-scoped, matching the story's Dev Notes), so the
     * composition root supplies this callback to restore the lost user-visible feedback without
     * expanding [MixerState]'s scope.
     */
    fun start(onEngineStartFailed: () -> Unit = {}) {
        // Story 2.18 (AC-4): publish the current masterVolume/crossfader BEFORE the engine opens
        // its stream, synchronously, so the very first render callback already reflects true
        // state (default or otherwise) — the user must never need to touch either control once
        // before it takes audible effect.
        publishMixerLevels()
        scope.launch {
            runCatching { audioEnginePort.start() }.onFailure { onEngineStartFailed() }
        }
        scope.launch {
            while (isActive) {
                for ((deckId, deck) in decks) {
                    store.dispatch(
                        Command.DeckTransportSynced(
                            deckId = deckId,
                            transportState = deck.transportState,
                            lastError = deck.lastError,
                            isAtEndOfStream = deck.isAtEndOfStream,
                            positionFrames = deck.positionFrames,
                            totalFrames = deck.totalFrames,
                        ),
                    )
                    // handoff/sprint-change 2026-09-09 (Fix 3): a deck that hits NATURAL
                    // end-of-stream is never un-engaged from the render graph (Deck.decodeAheadLoop
                    // only sets STOPPED/decoder=null) — this loop is the sole observer of
                    // isAtEndOfStream, so it owns the teardown: once the deck's ring has drained
                    // (see sweepNaturalEndOfStream), clear the decoded source.
                    sweepNaturalEndOfStream(deckId, deck)
                }
                delay(TRANSPORT_SYNC_INTERVAL_MS)
                // Story 4.1 review decision D2: debounced periodic save while a deck plays — the
                // loop's own Default dispatcher (never the main thread) and the same cadence tick.
                periodicSaveIfDue(System.currentTimeMillis())
                // Story 3.5 review patch 2026-08-27: a deck's OWN natural end-of-stream fires no
                // command (the decode-ahead just IDLEs — only this loop observes it). When that,
                // or any other teardown that never sits on the completeStopDeckCore/onPlayPause
                // paths, leaves BOTH decks not-playing while auto-DJ is engaged, nothing else
                // disengages the flag; sweep it here on the same cadence as the periodic save.
                disengageAutoDjIfBothStopped()
            }
        }
    }

    /**
     * Ports `App.kt#onTrackTap`'s exact pre-Story-2.5 logic (Story 2.3/2.4's already-hardened
     * ANR-safety, clear-before-load, and analysis-cancellation-on-switch fixes, faithfully
     * preserved) onto the command pipeline. [artist] (Story 2.20, AC-1) is a new, trailing,
     * default-valued parameter — deliberately placed AFTER [source] (not between [title] and
     * [source]) so every existing 4-positional-arg call site in this codebase's test suite keeps
     * compiling unchanged.
     */
    fun onTrackTap(deckId: DeckId, trackId: Long, title: String, source: AudioSource, artist: String? = null) {
        val deck = decks[deckId] ?: return
        val current = store.state.value.decks[deckId]
        if (current?.nowPlayingTrackId == trackId) {
            onPlayPause(deckId)
            return
        }
        if (!deck.canLoad(source)) {
            store.dispatch(Command.DeckMessage(deckId, Command.CANNOT_PLAY_MESSAGE))
            return
        }
        // Story 3.5 Task 6 (FR-4.1): snapshot BEFORE any dispatch below whether the mixer was
        // otherwise fully idle — every deck not-playing and auto-DJ not already engaged. Taken up
        // front (not after the load completes) so nothing this function itself dispatches can
        // taint the "was this the set's first track?" read. A tap that fails to load (canLoad
        // gate above, or a load error below) never reaches the engage-and-kick-off block.
        // review, code review 2026-08-27: gate on `== STOPPED`, not `!= PLAYING` — a PAUSED deck
        // means a set the user is tending, not an idle mixer; bootstrapping a second set onto a
        // paused one would fight the user's paused state.
        val wasIdleMixer = !store.state.value.autoDjEngaged &&
            decks.keys.all { id -> store.state.value.decks[id]?.transportState == DeckTransportState.STOPPED }
        store.dispatch(Command.DeckMessage(deckId, ""))
        // review, code review 2026-08-16: also cancel any pending EQ resume timers for this deck
        // before loading a new track - otherwise a timer started by a touch on the PREVIOUS
        // track can fire ~3s later and light the automation glow onto the NEW track's EqFader,
        // for a touch the user made on a different track entirely (a real, if narrow, edge case
        // found in code review).
        cancelEqResumeJobs(deckId)
        // Story 2.8: same fix, proactively applied to tempo/phase (do not wait for a review to
        // find the identical bug class again for these two controls).
        cancelTempoResumeJobs(deckId)
        cancelPhaseResumeJobs(deckId)
        // Story 2.26: same stale-glow-after-track-change fix for the gain fader's resume timer.
        cancelGainResumeJobs(deckId)
        // review, code review 2026-08-15: cancel any still-in-flight load for this deck before
        // starting a new one — the pre-Story-2.5 code never tracked/cancelled this outer
        // coroutine (only the analysis job), so two rapid taps could let two concurrent
        // deck.load()/deck.play() calls interleave on the same Deck instance.
        // Story 3.4 Task 6: loading a track also interrupts any armed transition (user wins,
        // AD-4) — placed AFTER the can-load gate above, so a rejected tap leaves an armed window
        // untouched.
        interruptArmedTransition()
        loadJobs[deckId]?.cancel()
        loadJobs[deckId] = scope.launch {
            audioEnginePort.clearDecodedTrackSource(deckId)
            deck.load(source)
            val loadError = deck.lastError
            if (loadError != null) {
                store.dispatch(Command.DeckMessage(deckId, loadError))
                return@launch
            }
            audioEnginePort.useDecodedTrackSource(deckId)
            store.dispatch(Command.DeckTrackLoaded(deckId, trackId, title, artist))
            store.dispatch(Command.DeckPlaying(deckId))
            // Story 3.2: the new track's identity is now live - publish immediately so a
            // previously-committed schedule for this deck is revoked while analysis is still
            // pending (AD-8), or committed at once if the track is already analyzed.
            // Review patch 4.4-2026-09-01: publish BEFORE deck.play() so the freshly-published
            // identity tempo (Task 7.1) reaches the render snapshot ahead of the first decoded
            // frames — playing first could stretch one callback-buffer at the stale ratio.
            publishScheduleIfDue(deckId)
            audioEnginePort.setDecodedSourcePaused(deckId, false)
            deck.play()

            // review, code review 2026-08-27 (patch): the bootstrap engage + first mix cycle moved OUT of
            // this post-load block and INTO the analysis child below ([maybeEngageAutoDj] from the
            // Instant/Detected arms). Firing it here would call requestMixCycle BEFORE the
            // analysis lane resolved the tapped track, so the first cycle's arm could never see a
            // committed grid and would degrade to immediate play on every tagged load. The
            // [wasIdleMixer] snapshot is still taken up front (above) and passed down — the child
            // re-evaluates it against live state, so a near-simultaneous second tap can't
            // double-fire and an analysis that fails still keeps the set alive (AD-7 survival).

            // review, code review 2026-08-15: launched as a structured CHILD of this load
            // coroutine (via the block's own CoroutineScope receiver, not a sibling
            // `scope.launch`) — cancelling `loadJobs[deckId]` above (on the next track switch or
            // an explicit stop) now also cancels any still-running analysis for the previous
            // track automatically, with no separate analysis-job map needed.
            launch {
                val resolution = trackAnalysisResolver.resolve(trackId, source)
                // Story 2.11 (Prep B): exhaustive `when` over all four Resolution variants — the
                // `Instant` result (sidecar or tag hit) is no longer silently discarded; it now
                // lands the resolved BPM/grid on the deck via DeckAnalysisResolved. The reducer's
                // trackId guard is the belt-and-suspenders stale-dispatch defense on top of this
                // child's structured cancellation.
                when (resolution) {
                    is TrackAnalysisResolver.Resolution.Instant -> {
                        store.dispatch(
                            Command.DeckAnalysisResolved(deckId, trackId, resolution.result.bpm, resolution.result.beatGrid),
                        )
                        // Story 3.2: the grid just landed - commit this deck's schedule (AD-8's
                        // "commit requires analysis" now satisfied).
                        publishScheduleIfDue(deckId)
                        // Story 3.5 Task 6 + review patch 2026-08-27: the grid resolved via the
                        // sidecar/tag fast path - the earliest point the FIRST mix cycle can
                        // actually be planned, so engage auto-DJ and seed the loop here.
                        maybeEngageAutoDj(deckId, wasIdleMixer)
                    }

                    is TrackAnalysisResolver.Resolution.NeedsDetection -> {
                        store.dispatch(Command.DeckMessage(deckId, Command.ANALYZING_MESSAGE))
                        // sprint-change 2026-09-08: the paced detectAndPersist decode must never
                        // compete at normal priority with the real-time writer / Deck decode-ahead
                        // threads (shared Dispatchers.IO did — starving them, AD-13 underruns, and
                        // off-beat mixes). ANALYSIS_DISPATCHER is a dedicated Thread.MIN_PRIORITY
                        // daemon; structured cancellation is preserved (child launch cancellation).
                        val detected = withContext(ANALYSIS_DISPATCHER) {
                            trackAnalysisResolver.detectAndPersist(trackId, source)
                        }
                        if (detected is TrackAnalysisResolver.Resolution.Detected) {
                            store.dispatch(
                                Command.DeckAnalysisResolved(deckId, trackId, detected.result.bpm, detected.result.beatGrid),
                            )
                            // Story 3.2: same commit-on-resolution as the Instant arm above.
                            publishScheduleIfDue(deckId)
                        }
                        store.dispatch(
                            Command.DeckAnalysisFinished(
                                deckId = deckId,
                                succeeded = detected !is TrackAnalysisResolver.Resolution.Failed,
                            ),
                        )
                        // Story 3.5 Task 6 + review patch 2026-08-27: detection completed (success
                        // or failure). On success the grid is committed so the first cycle can
                        // plan; on failure it degrades into the survival path (AD-7) — either way
                        // the set the user just started is under way, so engage and seed the loop.
                        maybeEngageAutoDj(deckId, wasIdleMixer)
                    }

                    // Unreachable from resolve() — it only ever returns Instant or NeedsDetection;
                    // Detected/Failed are the detectAndPersist lane's results. Arms kept for
                    // exhaustive-`when` completeness.
                    is TrackAnalysisResolver.Resolution.Detected,
                    is TrackAnalysisResolver.Resolution.Failed,
                    -> Unit
                }
            }
        }
    }

    /** Ports `App.kt#onPlayPause`'s exact pre-Story-2.5 logic. */
    fun onPlayPause(deckId: DeckId) {
        val deck = decks[deckId] ?: return
        // Story 3.4 review fix: a user pause/resume interrupts any armed transition (AD-4 user
        // wins). Without this, pausing freezes the playing deck's clock → stalled-poll escape
        // force-starts the candidate into silence, then the completion escape stops the user's
        // paused deck, and envelope revocation mid-fade restores identity gain = audible jump.
        interruptArmedTransition()
        val playing = store.state.value.decks[deckId]?.transportState == DeckTransportState.PLAYING
        if (playing) {
            deck.pause()
            audioEnginePort.setDecodedSourcePaused(deckId, true)
            store.dispatch(Command.DeckPaused(deckId))
        } else {
            audioEnginePort.setDecodedSourcePaused(deckId, false)
            deck.play()
            // Story 2.20 (AC-6): deck.play() is a safe no-op when nothing is loaded (decoder ==
            // null) — only project PLAYING onto MixerState when it actually happened, so the new,
            // unconditionally-visible shared transport row can never show a deck as "playing"
            // while nothing plays. Every current onPlayPause-exercising test calls onTrackTap
            // (loading a real track) first, so deck.play() always succeeds there — zero behavior
            // change on any tested path; this guard only changes the previously-unreachable
            // "nothing loaded" case.
            if (deck.transportState == DeckTransportState.PLAYING) {
                store.dispatch(Command.DeckPlaying(deckId))
            }
        }
        // Story 3.5 (FR-4.1/AC-3): if both decks are now not-playing and auto-DJ is engaged,
        // disengage it. The dispatch above is synchronous, so the state is already updated.
        disengageAutoDjIfBothStopped()
    }

    /** Ports `App.kt#onStopDeck`'s exact pre-Story-2.5 logic. */
    fun onStop(deckId: DeckId) {
        val deck = decks[deckId] ?: return
        // Story 3.4 Task 6: a user stop interrupts any armed transition — user action wins over
        // automation (AD-4), and both decks' committed envelopes are revoked so neither deck can
        // keep fading against a mix that no longer exists.
        interruptArmedTransition()
        // Cancelling the load job also cancels its structured-child analysis job, if any (see
        // onTrackTap's KDoc).
        loadJobs[deckId]?.cancel()
        // review, code review 2026-08-16: same stale-glow-after-track-change guard as onTrackTap.
        cancelEqResumeJobs(deckId)
        cancelTempoResumeJobs(deckId)
        cancelPhaseResumeJobs(deckId)
        // Story 2.26: same stale-glow guard for the gain fader's resume timer.
        cancelGainResumeJobs(deckId)
        scope.launch { completeStopDeckCore(deckId) }
    }

    /**
     * The shared stop core (Story 3.4 Task 6): used by [onStop]'s launch AND by an armed
     * transition's completion step, so the engine's end-of-envelope stop is byte-identical to a
     * user stop. Runs the real [Deck.stop], clears the decoded source, dispatches
     * [Command.DeckStopped], and republishes so this deck's schedule is revoked.
     */
    private fun completeStopDeckCore(deckId: DeckId) {
        val deck = decks[deckId] ?: return
        deck.stop()
        audioEnginePort.clearDecodedTrackSource(deckId)
        store.dispatch(Command.DeckStopped(deckId))
        // Story 3.2: publish AFTER the DeckStopped dispatch so the publisher observes the
        // cleared now-playing identity and revokes this deck's schedule (deck-scoped - the
        // other deck's committed schedule is untouched).
        publishScheduleIfDue(deckId)
        // Story 3.5 (FR-4.1/AC-3): if both decks are now not-playing and auto-DJ is engaged,
        // disengage it — the user explicitly stopped the set. Runs inside the same coroutine
        // that dispatched DeckStopped, so the state is already updated.
        disengageAutoDjIfBothStopped()
    }

    /** Cancels every pending EQ automation-resume timer for [deckId] (Story 2.7 code review). */
    private fun cancelEqResumeJobs(deckId: DeckId) {
        eqResumeJobs.keys.filter { it.first == deckId }.forEach { key -> eqResumeJobs.remove(key)?.cancel() }
    }

    /** Cancels the pending tempo automation-resume timer for [deckId], if any (Story 2.8). */
    private fun cancelTempoResumeJobs(deckId: DeckId) {
        tempoResumeJobs.remove(deckId)?.cancel()
    }

    /** Cancels the pending phase (jog) automation-resume timer for [deckId], if any (Story 2.8). */
    private fun cancelPhaseResumeJobs(deckId: DeckId) {
        phaseResumeJobs.remove(deckId)?.cancel()
    }

    /**
     * Story 3.5 (FR-4.1/AC-3): if all decks are not-playing and auto-DJ is engaged, disengage
     * it — the user explicitly stopped/paused the set. Called from [completeStopDeckCore] (inside
     * its coroutine, after the DeckStopped dispatch) and from [onPlayPause] (synchronous, after
     * the play/pause dispatch). NOT called from the auto-DJ loop's own completion path — when
     * the transition completes normally, the incoming deck is still playing so the check is a
     * no-op, and the loop continues.
     */
    private fun disengageAutoDjIfBothStopped() {
        if (!store.state.value.autoDjEngaged) return
        val allStopped = decks.keys.all { deckId ->
            store.state.value.decks[deckId]?.transportState != DeckTransportState.PLAYING
        }
        if (allStopped) {
            store.dispatch(Command.AutoDjEngagedChanged(false))
        }
    }

    /**
     * handoff/sprint-change 2026-09-09 (Fix 3): per-deck natural end-of-stream teardown, driven
     * from the transport-sync loop — the only observer of [Deck.isAtEndOfStream]. A deck that
     * reaches natural EOS is left `decoder == null` / STOPPED by `Deck.decodeAheadLoop`
     * (Deck.kt ~:272-278), but its decoded source stays engaged in the render graph and the
     * empty ring underruns every 10 ms chunk forever (the observed post-EOS storm). The decode-ahead
     * ring can still hold ~2-3 s of audible tail at the EOS edge, so the clear is deferred until
     * the TRUE render-side position ([AudioEnginePort.audiblePositionFrames]) is unchanged across
     * two consecutive sync ticks — the tail has drained, so clearing cannot truncate it.
     *
     * Edge-triggered per deck: the latch clears exactly once per natural-end episode and re-arms
     * when [Deck.isAtEndOfStream] falls back false on a re-load. Never a blanket clear on STOPPED
     * — an armed held deck is STOPPED with an intentional decoded source (isAtEndOfStream is
     * false there because the decoder is present).
     */
    private fun sweepNaturalEndOfStream(deckId: DeckId, deck: Deck) {
        val tracker = naturalEosTrackers.computeIfAbsent(deckId) { NaturalEndOfStreamTracker() }
        if (!deck.isAtEndOfStream) {
            tracker.audibleAtPreviousTick = null
            tracker.cleared = false
            return
        }
        if (tracker.cleared) return
        val audible = audioEnginePort.audiblePositionFrames(deckId)
        val previous = tracker.audibleAtPreviousTick
        if (previous != null && audible == previous) {
            audioEnginePort.clearDecodedTrackSource(deckId)
            tracker.cleared = true
        } else {
            tracker.audibleAtPreviousTick = audible
        }
    }

    /**
     * Real EQ-drag entry point (Story 2.7, AD-3/AD-4/AC-1/AC-2/AC-3). Dispatches a user-initiated
     * [Command.DeckEqChanged] immediately (true-state, AC-1), then (re)starts that exact
     * `(deckId, band)`'s resume timer — cancelling any pending timer for the same key first (a
     * second touch on the same band before the delay elapses restarts the "3s of no adjustment"
     * window, matching AC-3's literal wording, not "3s since the first touch"). After
     * [automationResumeDelayMs] elapses with no further call on that band, dispatches
     * [Command.EqAutomationResumed] — the fully real, demoable-with-real-user-interaction-only
     * half of AD-4's "user wins, then automation re-engages" contract (see this story's Dev Notes
     * scope guard for what is deliberately NOT real yet: an automation engine writing a new value
     * on resume, which requires Epic 3's MixPlan).
     */
    fun onEqChanged(deckId: DeckId, band: EqBand, value: Float) {
        store.dispatch(Command.DeckEqChanged(deckId, band, value, isUserInitiated = true))
        // Story 2.19: publish this deck's recomputed 3-band coefficients to the audio engine —
        // previously this only ever reached the reducer/UI, never the render side.
        publishEqCoefficients(deckId)
        val key = deckId to band
        eqResumeJobs[key]?.cancel()
        eqResumeJobs[key] = scope.launch {
            delay(automationResumeDelayMs)
            store.dispatch(Command.EqAutomationResumed(deckId, band))
        }
    }

    /**
     * Real master-volume entry point (Story 2.7, AD-21/AC-4). No timer, no automation-engaged
     * bookkeeping — master volume is user-only, full stop; there is nothing to abort or resume.
     * Story 2.18: also publishes the new value to the audio engine (the "master" render-graph
     * stage) — previously this only ever reached the reducer/UI, never the render side.
     */
    fun onMasterVolumeChanged(value: Float) {
        store.dispatch(Command.MasterVolumeChanged(value))
        publishMixerLevels()
    }

    /**
     * Real crossfader entry point (Story 2.9, AD-21/AC-1/AC-2). Identical shape to
     * [onMasterVolumeChanged] — no timer, no automation-engaged bookkeeping. The crossfader is
     * user-only, full stop; there is nothing to abort or resume. Story 2.18: also publishes the
     * computed per-deck equal-power gain ([CrossfaderCurve]) to the audio engine — previously
     * this only ever reached the reducer/UI, never the render side.
     */
    fun onCrossfaderChanged(value: Float) {
        store.dispatch(Command.CrossfaderChanged(value))
        publishMixerLevels()
    }

    /**
     * Real mix-window entry point (Story 3.4, FR-3.5). Identical shape to [onCrossfaderChanged] —
     * no timer, no automation-engaged bookkeeping (the mix window is a user preference, never an
     * automated control). **Future-only invariant:** transition envelopes are computed at arm time
     * from whatever `MixerState.mixWindowBars` holds then, so a change here can only affect
     * transitions armed AFTER it lands — never one already in flight.
     */
    fun onMixWindowChanged(bars: Int) {
        store.dispatch(Command.MixWindowChanged(bars))
    }

    /**
     * Story 2.20 review (deck-switch affordance): aim the shared Play/Pause/Stop transport at
     * [deckId] — dispatched when the user taps that deck's header/now-playing card in the
     * unfolded view. Pure state projection through the store; overrides the automatic
     * [MixerState.resolveSharedTransportDeck] resolution until the deck is stopped/emptied or the
     * user selects the other deck. No audio engine interaction — the target affects only which
     * deck the transport command acts on next time the user touches Play/Stop.
     */
    fun onSelectTransportDeck(deckId: DeckId) {
        store.dispatch(Command.SelectTransportDeck(deckId))
    }

    /**
     * Story 3.5 (FR-4.1, AD-2/AD-4): sets or clears [MixerState.autoDjEngaged]. The UI dispatches
     * `engaged = true` when the user starts a set (the initial mix cycle), and `engaged = false`
     * when the user explicitly stops/pauses both decks. NOT toggled by individual play/pause,
     * EQ/tempo/jog, or skip/force — user input wins per control (AD-4) without cancelling the
     * loop.
     */
    fun onAutoDjEngagedChanged(engaged: Boolean) {
        store.dispatch(Command.AutoDjEngagedChanged(engaged))
    }

    /**
     * Story 3.6 (FR-3.6, AD-17): skip the engine's current pick and re-pick at the next bar
     * boundary. Interrupts any armed transition (aborting the envelope), stops the freed deck
     * (clearing the discarded candidate), and triggers a new mix cycle on the freed deck. The
     * playing deck continues uninterrupted. When auto-DJ is engaged, the loop continues after
     * the new cycle completes. When nothing is armed, skips to the next candidate on the freed
     * deck.
     */
    fun onSkip() {
        interruptArmedTransition()
        val playingDeckId = determinePlayingDeck() ?: return
        val freedDeckId = playingDeckId.other()
        // Stop the freed deck to clear any discarded candidate from an interrupted transition.
        val freedDeckState = store.state.value.decks[freedDeckId]
        if (freedDeckState?.nowPlayingTrackId != null || freedDeckState?.transportState != DeckTransportState.STOPPED) {
            completeStopDeckCore(freedDeckId)
        }
        val playingState = store.state.value.decks[playingDeckId]
        if (playingState != null && playingState.transportState == DeckTransportState.PLAYING) {
            requestMixCycle(
                activeFilter = lastMixCycleFilter,
                playingDeckId = playingDeckId,
                freedDeckId = freedDeckId,
            )
        }
    }

    /**
     * Story 3.6 (FR-3.6, AD-6): force a specific track onto [deckId] regardless of the picker's
     * score. Interrupts any armed transition, stops the target deck, and triggers a mix cycle with
     * [forceTrackId] — the engine bypasses the picker, loads the specified track, and records a
     * MixPlan with [MatchType.OVERRIDE].
     */
    fun onForceTrack(deckId: DeckId, forceTrackId: Long) {
        interruptArmedTransition()
        completeStopDeckCore(deckId)
        val playingDeckId = deckId.other()
        val playingState = store.state.value.decks[playingDeckId]
        if (playingState != null && playingState.transportState == DeckTransportState.PLAYING) {
            requestMixCycle(
                activeFilter = lastMixCycleFilter,
                playingDeckId = playingDeckId,
                freedDeckId = deckId,
                forceTrackId = forceTrackId,
            )
        } else {
            // No playing deck - the forced track plays immediately without a mix cycle.
            val libraryRepository = libraryRepository ?: return
            val track = libraryRepository.getById(forceTrackId) ?: return
            val source = audioSourceFor(track.uri)
            onTrackTap(deckId, track.id, track.title, source, track.artist)
        }
    }

    /**
     * Library BPM/Camelot-key scan: iterates the FULL library (`libraryRepository.list()` — no
     * filter; a maintenance action against every indexed track, not the user's current browse
     * filter or a mix-cycle candidate pool) and, for each track, runs
     * [TrackAnalysisResolver.resolve] first (cheap — sidecar or tag hit resolves instantly with
     * no decode at all) and only escalates to the expensive [TrackAnalysisResolver.detectAndPersist]
     * pass when it reports [TrackAnalysisResolver.Resolution.NeedsDetection] — the exact same
     * two-step contract [onTrackTap]'s own analysis-on-load path already uses. The expensive call
     * is dispatched via the SAME shared [ANALYSIS_DISPATCHER] lane on-load analysis uses
     * (`MIN_PRIORITY`, single-threaded, paced) — this is the one lane this app already trusts to
     * coexist safely with a playing deck; no second competing lane is created.
     *
     * Returns `false` (a pure no-op — neither callback ever fires) when: a scan is already running
     * ([libraryScanJob] still active — a scan runs to completion, it is not superseded by a second
     * call), no [libraryRepository] is wired, or any deck is currently PLAYING. The last guard
     * backs up the caller-facing "the button is disabled whilst any deck is playing" requirement
     * as a defensive check against any UI/state race — the primary enforcement is the UI disabling
     * the button itself.
     *
     * [onProgress] fires after each track is checked (whether or not it needed detection) with
     * `(tracksProcessed, totalTracks)`. [onComplete] fires exactly once, at the end (or if the
     * scan is cancelled early — see below), with `(tracksAnalyzed, totalTracks)`, where
     * `tracksAnalyzed` counts only tracks that genuinely needed and completed detection
     * ([TrackAnalysisResolver.Resolution.Detected]) — an already-resolved or failed track does not
     * count. Both callbacks fire on whatever thread this scan's own coroutine
     * (`scope`/`Dispatchers.Default`) happens to run on; a caller needing a specific thread (e.g.
     * a UI main-thread hop) must arrange that itself.
     *
     * A running scan is cooperatively cancellable (checks `isActive` between tracks) but this
     * method exposes no cancel entry point itself — cancellation today only happens if the whole
     * controller/its `scope` is torn down. A user-facing "cancel scan" affordance is a reasonable
     * follow-up, deliberately not built here (not requested).
     */
    fun onScanLibrary(onProgress: (tracksProcessed: Int, totalTracks: Int) -> Unit, onComplete: (tracksAnalyzed: Int, totalTracks: Int) -> Unit): Boolean {
        if (libraryScanJob?.isActive == true) return false
        val libraryRepository = libraryRepository ?: return false
        if (store.state.value.decks.values.any { it.transportState == DeckTransportState.PLAYING }) return false
        libraryScanJob = scope.launch {
            val tracks = runCatching { libraryRepository.list() }.getOrDefault(emptyList())
            val total = tracks.size
            var analyzedCount = 0
            for ((index, track) in tracks.withIndex()) {
                if (!isActive) break
                val source = audioSourceFor(track.uri)
                val resolution = runCatching { trackAnalysisResolver.resolve(track.id, source) }.getOrNull()
                if (resolution is TrackAnalysisResolver.Resolution.NeedsDetection) {
                    val detected = withContext(ANALYSIS_DISPATCHER) {
                        runCatching { trackAnalysisResolver.detectAndPersist(track.id, source) }.getOrNull()
                    }
                    if (detected is TrackAnalysisResolver.Resolution.Detected) analyzedCount++
                }
                onProgress(index + 1, total)
            }
            onComplete(analyzedCount, total)
        }
        return true
    }


    /**
     * Real tempo-slider entry point (Story 2.8, AD-4/AC-1/AC-2/AC-3). Identical shape to
     * [onEqChanged] but against `ControlId.TEMPO` directly (one tempo control per deck, no
     * `EqBand`-style indirection needed). [onSpeedBump] routes through this exact method too —
     * the mechanism that structurally guarantees AC-2's "slider always reflects the bumped value."
     */
    fun onTempoChanged(deckId: DeckId, value: Float) {
        store.dispatch(Command.DeckTempoChanged(deckId, value, isUserInitiated = true))
        // Story 3.2: the effective bar length just changed - re-anchor this deck's committed
        // boundaries onto the new tempo (upcoming targets move; already-closed slots stay
        // counted via baseCompletedTargets).
        publishScheduleIfDue(deckId)
        // Story 3.4 review fix: a tempo change mid-window desyncs committed envelopes and the
        // completion frame (GainRamps are static frame targets computed at arm-time tempo).
        // Interrupt any armed transition so envelopes are revoked and a fresh mix cycle can
        // replan with the updated tempo — the user explicitly changed tempo, so the old plan
        // no longer applies (AD-4 user-wins spirit).
        interruptArmedTransition()
        tempoResumeJobs[deckId]?.cancel()
        tempoResumeJobs[deckId] = scope.launch {
            delay(automationResumeDelayMs)
            store.dispatch(Command.TempoAutomationResumed(deckId))
        }
    }

    /**
     * Real speed-bump entry point (Story 2.8, AC-2). Reads the deck's current tempo and applies
     * [delta] through [onTempoChanged] — the same entry point the slider drag uses — so the
     * slider and the speed-bump buttons can never disagree by construction, not by convention.
     * The out-of-range coercion happens once, in [MixerReducer] — this method does not clamp.
     */
    fun onSpeedBump(deckId: DeckId, delta: Float) {
        val current = store.state.value.decks[deckId]?.tempo ?: return
        onTempoChanged(deckId, current + delta)
    }

    /**
     * Real jog entry point (Story 2.8, AD-4/AC-3). Dispatches [Command.DeckJogNudged]
     * unconditionally (a jog is always user-input, see the command's own KDoc), then
     * (re)starts `ControlId.PHASE`'s own separate resume timer. **Never dispatches anything
     * tempo-related** — the concrete mechanism proving AC-3's "jog never aborts BPM-lock/tempo
     * automation": this method's own resume cycle only ever touches `ControlId.PHASE`.
     */
    fun onJogNudge(deckId: DeckId, delta: Float) {
        store.dispatch(Command.DeckJogNudged(deckId, delta))
        phaseResumeJobs[deckId]?.cancel()
        phaseResumeJobs[deckId] = scope.launch {
            delay(automationResumeDelayMs)
            store.dispatch(Command.PhaseAutomationResumed(deckId))
        }
    }

    /**
     * Story 5.1 (progress-bar seek): real seek entry point — the progress-line tap/drag gesture
     * dispatches here. A no-op if nothing is loaded on this deck, or if the deck is not
     * genuinely audible (PLAYING or user-PAUSED) — see the "held-deck guard" note below.
     *
     * [Deck.seekTo] stops the decode-ahead thread, calls [AudioEnginePort.seekResetDeckPosition]
     * to flush the ring and reset the render-side audible position (WITHOUT disengaging the
     * decoded source — the deck keeps playing/paused through the reposition), repositions the
     * underlying decoder, and resumes the decode-ahead thread if the deck was playing.
     * [Command.DeckSeekRequested] is dispatched for the command-pipeline record (AD-3); the real
     * position update the UI reads arrives on the next `DeckTransportSynced` tick, same as every
     * other `Deck.positionFrames` change.
     *
     * **Post-ship review fix 1 (audible/beat-grid coordinate mismatch):** [Deck.positionFrames]/
     * [targetFrame] live in SOURCE-decode (pre-stretch) frame space, but
     * [AudioEnginePort.audiblePositionFrames] — the coordinate every [BarPhaseMath] bar-boundary
     * lookup uses — is POST-STRETCH "audible" space (`armCommittedTransition`'s own
     * `totalFrames / tempo` conversion documents this exact split). Resetting the audible counter
     * to a bare `0` regardless of where in the track the target actually sits (the original
     * implementation) left it permanently out of sync with the track's own [BeatGrid.startFrame]
     * anchor — any bar/phase math evaluated after a seek would be looking up the grid at the
     * wrong location. The reset value is now the seek target itself, converted through the exact
     * same `frame / tempo` division [armCommittedTransition] already uses.
     *
     * **Post-ship review fix 2 (auto-DJ loop silently dying on seek) — SUPERSEDED, see fix 3:**
     * an earlier revision of this method called [interruptArmedTransition] then, if auto-DJ was
     * engaged, discarded the freed deck's candidate and called [requestMixCycle] to re-pick from
     * scratch — a fix for [interruptArmedTransition] cancelling [mixCycleJob] (which wraps the
     * auto-DJ loop's ENTIRE armed-transition lifecycle, per [armCommittedTransition]'s own KDoc).
     * That "recovery" traded one bug for another: it unconditionally threw away an already-picked,
     * already-loaded/primed candidate on EVERY seek (even a fully armed one seconds from starting)
     * and forced a brand-new pick+load+analysis-wait from zero — which is what made the next
     * track never seem ready ("the next track doesn't load ready for mix" — a real, reported
     * regression from that fix).
     *
     * **Post-ship review fix 3 (this revision):** does not call [interruptArmedTransition] at
     * all. [armCommittedTransition]'s [awaitAudibleBoundary] polls
     * [AudioEnginePort.audiblePositionFrames] on a live loop with no monotonic-forward assumption
     * — once [AudioEnginePort.seekResetDeckPosition] correctly re-anchors that counter to the
     * seek target (fix 1, above), any in-flight pick/arm/await for a transition on THIS deck
     * naturally adapts to the corrected position on its very next poll tick: a forward seek past
     * a boundary makes the await return immediately (the mix happens right away, arguably the
     * correct outcome); a backward seek simply extends the real-time wait. Nothing needs
     * cancelling or re-picking — the existing candidate stays intact and ready.
     *
     * **Held-deck guard:** only a deck reporting PLAYING or PAUSED is seeked. A STOPPED-but-
     * loaded deck is either genuinely idle or (Story 2.9) a primed/held auto-DJ candidate
     * silently pre-decoding for the next transition — its progress line shows 0:00 throughout the
     * hold, so there is nothing meaningful to seek to, and [Deck.seekTo] unconditionally stops
     * the decode-ahead thread, only restarting it when the deck WAS playing (a primed hold's own
     * STOPPED transport state never satisfies that) — seeking a held deck would silently and
     * permanently kill its pre-decode fill.
     */
    fun onSeekRequested(deckId: DeckId, targetFrame: Long) {
        val deck = decks[deckId] ?: return
        val current = store.state.value.decks[deckId] ?: return
        if (current.nowPlayingTrackId == null) return
        if (current.transportState != DeckTransportState.PLAYING && current.transportState != DeckTransportState.PAUSED) return
        val tempo = current.tempo.takeIf { it > 0f } ?: 1f
        deck.seekTo(targetFrame) { clampedSourceFrame ->
            val audibleTargetFrame = Math.round(clampedSourceFrame / tempo.toDouble())
            audioEnginePort.seekResetDeckPosition(deckId, audibleTargetFrame)
        }
        store.dispatch(Command.DeckSeekRequested(deckId, targetFrame))
        // The audible position just jumped - re-anchor this deck's committed schedule onto the
        // new position, same as onTempoChanged's post-change republish. Deliberately does NOT
        // interrupt any armed transition (see fix 3 above) - the existing candidate/plan stays
        // intact and self-corrects against the newly-reset audible position.
        publishScheduleIfDue(deckId)
    }

    /**
     * Story 2.26 (gain fader, sprint-change-proposal-2026-09-10-gain-fader.md): the real per-deck
     * gain entry point — ARRIVES at the deck's audible level exactly now.
     *
     * Defined so (AD-4's "user wins" contract applied to the gain node the render graphs already
     * evaluate):
     * 1. the reducer records the held value + drops `ControlId.GAIN`'s automation flag
     *    ([Command.DeckGainChanged], `isUserInitiated = true`);
     * 2. the DECK sounds at exactly the dragged value BY PUBLISHING A STATIC HOLD `GainRamp` as
     *    the render envelope — the envelope map IS the per-deck gain path, so a hold is just a
     *    flat ramp from the deck's current audible frame, no render-graph change needed (AD-2/
     *    AD-13: the callback only ever evaluates a committed envelope, so it keeps working);
     * 3. the deck's gain resume timer restarts (same cancel-restart shape as [onEqChanged]) and,
     *    after [automationResumeDelayMs] of no adjustment, [resumeGainAutomation] ramps the deck
     *    back onto its live envelope at the hold-release value — never an instant jump (AD-4).
     *
     * The static hold is deliberately NOT dispatched into [automationEnvelopes] (that map holds
     * the TRUE schedule ramps only), and NOT mirrored via [Command.DeckGainEnvelopeChanged] — the
     * UI distinguishes "automation envelope active" from "user holding" through the command
     * pipeline alone, so the surface stays a pure projection of [MixerState] (AD-3).
     */
    fun onGainChanged(deckId: DeckId, value: Float) {
        store.dispatch(Command.DeckGainChanged(deckId, value, isUserInitiated = true))
        publishHoldEnvelope(deckId, value)
        gainResumeJobs[deckId]?.cancel()
        gainResumeJobs[deckId] = scope.launch {
            delay(automationResumeDelayMs)
            resumeGainAutomation(deckId)
        }
    }

    /** Story 2.26: publishes a static hold ramp at [value] from the deck's current audible frame.
     *  Review patch: fail-closed on NaN — a non-finite drag value must never reach `GainRamp`'s
     *  require (it would throw on the control thread); the same NaN → 1f policy the reducer's
     *  `MasterVolumeChanged`/`DeckGainChanged` branches already enforce. */
    private fun publishHoldEnvelope(deckId: DeckId, value: Float) {
        val start = audioEnginePort.audiblePositionFrames(deckId)
        if (start < 0L) return // never hold on a nonsense frame (defensive; the port returns >= 0)
        val safe = value.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f
        publishEnvelopeChange(
            deckId,
            GainRamp(start, start + GAIN_HOLD_RAMP_FRAMES, safe, safe),
        )
    }

    /**
     * Story 2.26: the 3 s hand-back — ramps the deck from its held value back ONTO its live
     * automation envelope (AD-4's "ramps from the current setting, never an instant jump", with
     * the arrival-time invariant that matters here: the ramp's END frame value is the envelope's
     * value at that same frame, so when the ramp ends the deck is exactly where the mix schedule
     * says it should be, and the true envelope tail takes over seamlessly).
     *
     * Glides [DeckState.gain] in stepwise `isUserInitiated = true` dispatches (NOT automation
     * writes) so the fader visibly follows the ramp without ever lighting the automation glow
     * mid-hand-back — the UI must not claim "gain, automation engaged" while the deck is still
     * climbing back. Only when the ramp lands is [Command.GainAutomationResumed] +
     * [Command.DeckGainEnvelopeChanged] re-engage the glow and the envelope readback.
     *
     * With NO envelope active the deck is simply at identity — the hand-back returns to 1f and
     * the flag stays clear (nothing is automated on this deck); the render envelope is still
     * replaced with a to-identity ramp so the old user hold cannot keep pinning the deck's gain.
     *
     * The render envelope, once the glide lands, is handed BACK to the true automation ramp the
     * moment the deck's audible position crosses the resume window's end frame (both ramps agree
     * there by construction) — otherwise a stale resume-ramp `endGain` would hold the deck at the
     * ramp-end value instead of following the ongoing fade. The whole method runs as the
     * [gainResumeJobs] entry for its deck, so a re-touch/load/stop during the glide or the swap
     * wait cancels it (the swap re-checks [automationEnvelopes] before publishing anyway).
     */
    private suspend fun resumeGainAutomation(deckId: DeckId) {
        val automationRamp = automationEnvelopes[deckId]
        val held = store.state.value.decks[deckId]?.gain?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f
        val start = audioEnginePort.audiblePositionFrames(deckId).coerceAtLeast(0L)
        val end = start + GAIN_RESUME_RAMP_FRAMES
        if (automationRamp == null) {
            // No live transition on this deck: the hand-back returns to IDENTITY and the flag
            // stays clear (nothing is automated). The render envelope MUST follow — the static
            // user hold replaced the (absent) automation ramp, so leave a to-identity ramp in
            // its place, or the render would keep pinning the deck to the held value for the
            // hold ramp's full ~1h window. The whole to-identity burst is guarded on the true
            // record staying empty: a concurrently armed transition publishes+records ITS ramp
            // under the same lock, so this hand-back sees it and aborts instead of pinning the
            // deck to identity over a fresh fade.
            val target = GainRamp.IDENTITY_GAIN
            publishEnvelopeChangeAndRecord(deckId, GainRamp(start, end, held, target), record = false) {
                automationEnvelopes[deckId] == null
            }
            if (automationEnvelopes[deckId] != null) return
            glideGainValue(deckId, held, target)
            if (automationEnvelopes[deckId] != null) return
            store.dispatch(Command.DeckGainEnvelopeChanged(deckId, null))
            return
        }
        val target = automationRamp.gainAt(end).coerceIn(0f, 1f)
        publishEnvelopeChangeAndRecord(deckId, GainRamp(start, end, held, target), record = false) {
            automationEnvelopes[deckId] == automationRamp
        }
        if (automationEnvelopes[deckId] != automationRamp) return
        // The glide paces across the ~1 s resume window in [GAIN_GLIDE_STEPS] `isUserInitiated`
        // dispatches so the fader visibly follows the ramp — never an instant 1-frame snap.
        glideGainValue(deckId, held, target)
        // The render can only hold ONE ramp per deck, so the resume ramp is the render envelope
        // until the deck's audible position crosses `end` (gainAt(end) == target by construction).
        // Only once it HAS crossed do we swap the TRUE automation ramp back in and re-engage the
        // glow + envelope mirror — before that the fader keeps drawing the glide (AD-3: the
        // surface shows what the deck actually sounds, not an envelope the render is not yet
        // running). Bounded by the same stalled-poll budget as the transition awaits: if the clock
        // froze and `end` was never reached, we act now (never hang) but SKIP the swap —
        // re-publishing mid-window would snap to a different line than the render is holding
        // (AD-4); a frozen clock is already a degraded-output condition and the next
        // arm/hold/revoke cleans up. Every step re-checks the true record: a re-touch, arm, or
        // revoke cancels this whole job (or clears/overwrites the map), so the swap never
        // resurrects a stale envelope over a user's new hold.
        awaitAudibleBoundary(deckId, end)
        if (automationEnvelopes[deckId] != automationRamp) return
        if (audioEnginePort.audiblePositionFrames(deckId) < end) return
        publishEnvelopeChangeAndRecord(deckId, automationRamp)
        store.dispatch(Command.GainAutomationResumed(deckId))
        store.dispatch(Command.DeckGainEnvelopeChanged(deckId, automationRamp))
    }

    /** Story 2.26: stepwise identity-flag glide of [Command.DeckGainChanged] over the resume window,
     *  paced across ~1 s (review patch: a real-time pacing so the fader visibly follows). */
    private suspend fun glideGainValue(deckId: DeckId, from: Float, to: Float) {
        val steps = GAIN_GLIDE_STEPS
        val stepDelayMs = GAIN_GLIDE_STEP_DELAY_MS
        for (step in 1..steps) {
            // A re-touch during the hand-back cancels this resume job (onGainChanged cancels
            // before restarting its timer) — the glide must abort at the next step, never keep
            // overwriting the user's new hold.
            coroutineContext.ensureActive()
            val t = step.toFloat() / steps.toFloat()
            store.dispatch(Command.DeckGainChanged(deckId, from + t * (to - from), isUserInitiated = true))
            if (step < steps) delay(stepDelayMs)
        }
    }

    /** Story 2.26: cancels the pending gain automation-resume timer for [deckId], if any. */
    private fun cancelGainResumeJobs(deckId: DeckId) {
        gainResumeJobs.remove(deckId)?.cancel()
    }

    /**
     * Story 3.3 one-shot entry, extended by Story 3.4 Task 6 into the ARMING pipeline: asks
     * [MixCycleEngine] to pick, gate, and commit (held stopped — `autoplay = false`) the next
     * track onto [freedDeckId], then either ARMS a transition on the commit or DEGRADES to the
     * legacy immediate play. All state changes flow through the one command pipeline (AD-3; the
     * UI stays a pure projection).
     *
     * The commit's dispatch sequence still mirrors [onTrackTap] (message clear →
     * `DeckTrackLoaded` → `DeckAnalysisResolved` → BPM/grid landing on `DeckState`), plus:
     * FR-2.5's tempo auto-lock (`playing/chosen`, reducer-coerced) dispatched with
     * `isUserInitiated = false` BEFORE any publish so [publishScheduleIfDue] sees the locked
     * tempo. On a plannable playing deck ([TransitionPlanner] over the repository grid, the TRUE
     * render-side audible position, and the synced runway), both envelopes commit
     * ([publishEnvelopeChange]), "Next track in N bars." microcopy lands (UX-DR25), and the held
     * deck starts only when the playing deck crosses the planned bar boundary — completion stops
     * the outgoing deck exactly like [onStop] and revokes both envelopes. Planning is impossible
     * without a grid or runway: the candidate plays immediately instead, disclosed through the
     * status-message lane ([Command.MIX_CYCLE_NO_GRID_MESSAGE]/[Command.MIX_CYCLE_NO_EXIT_MESSAGE])
     * — never silently.
     *
     * The freed deck's pending automation-resume timers are cancelled ONLY on commit (the same
     * stale-glow fix `onTrackTap` applies). Refusal/exhaustion leave the deck untouched. Any
     * still-armed transition is superseded at entry via [interruptArmedTransition]; stop/tap on
     * either deck interrupts too (user wins, AD-4). Refusal/exhaustion/failure surface through
     * the existing `statusMessage` channel in UX-DR25 tone; an unexpected engine failure
     * dispatches [Command.MIX_CYCLE_FAILED_MESSAGE] instead of escaping the scope. No-op when no
     * engine was wired.
     */
    fun requestMixCycle(
        activeFilter: LibraryFilter,
        playingDeckId: DeckId,
        freedDeckId: DeckId,
        /** Story 3.6 (FR-3.6): one-shot force-track override — bypasses the picker and commits
         *  the specified track with MatchType.OVERRIDE. Cleared after each call (auto-DJ loop
         *  re-triggers without it). */
        forceTrackId: Long? = null,
    ) {
        val engine = mixCycleEngine ?: return
        interruptArmedTransition()
        lastMixCycleFilter = activeFilter // Story 3.5: captured for auto-DJ loop re-trigger
        val playingState = store.state.value.decks[playingDeckId]
        mixCycleJob = scope.launch {
            val outcome = try {
                engine.runCycle(
                    sessionId = sessionId,
                    activeFilter = activeFilter,
                    playingDeckId = playingDeckId,
                    freedDeckId = freedDeckId,
                    playingTrackId = playingState?.nowPlayingTrackId,
                    playingBpm = playingState?.bpm,
                    autoplay = false,
                    onEvent = { event ->
                        when (event) {
                            is MixCycleEvent.Loading -> store.dispatch(Command.DeckMessage(event.deckId, event.message))
                        }
                    },
                    forceTrackId = forceTrackId,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                store.dispatch(Command.DeckMessage(freedDeckId, Command.MIX_CYCLE_FAILED_MESSAGE))
                null
            } ?: return@launch
            when (outcome) {
                is MixCycleOutcome.Committed -> armCommittedTransition(outcome, playingDeckId, freedDeckId)

                is MixCycleOutcome.Exhausted -> {
                    store.dispatch(Command.DeckMessage(freedDeckId, Command.POOL_EXHAUSTED_MESSAGE))
                    // Story 3.5 review patch 2026-08-27: exhaustion is a terminal condition for
                    // the auto-DJ loop — nothing more can be committed, so the engaged flag must
                    // not stick on. A later "New set" (a re-tap on an idle mixer) re-engages
                    // cleanly through the bootstrap. Dispatching `false` when already `false` is a
                    // harmless no-op projection update, so no guard is needed.
                    store.dispatch(Command.AutoDjEngagedChanged(false))
                }

                is MixCycleOutcome.Refused -> store.dispatch(Command.DeckMessage(freedDeckId, Command.MIX_CYCLE_REFUSED_MESSAGE))
            }
        }
    }

    /**
     * Story 3.4 Task 6: turns a committed pick into an armed transition — tempo auto-lock,
     * envelope commit, microcopy, deferred boundary-aligned start, completion stop — or degrades
     * to immediate play when planning fails, disclosed either way. Runs inside [mixCycleJob]:
     * user interruption ([interruptArmedTransition]) cancels this body mid-await, and the
     * `finally` revokes any envelopes the interruption caught in flight (the interruptor's own
     * revoke + this converge clean even when cancellation lands between the two publishes).
     */
    private suspend fun armCommittedTransition(
        outcome: MixCycleOutcome.Committed,
        playingDeckId: DeckId,
        freedDeckId: DeckId,
    ) {
        cancelEqResumeJobs(freedDeckId)
        cancelTempoResumeJobs(freedDeckId)
        cancelPhaseResumeJobs(freedDeckId)
        // Story 2.26: a newly armed transition SUPERSEDES any still-held gain override on EITHER
        // deck — the user is free to re-grab after the envelope lands (the 3 s hand-back window
        // bounds any audible jump the take-over causes; documented in the sprint proposal).
        cancelGainResumeJobs(playingDeckId)
        cancelGainResumeJobs(freedDeckId)
        store.dispatch(Command.DeckMessage(freedDeckId, ""))
        store.dispatch(Command.DeckTrackLoaded(freedDeckId, outcome.track.id, outcome.track.title, outcome.track.artist))
        val analysis = runCatching { analysisRepository.loadAnalysis(outcome.track.id) }.getOrNull()
        store.dispatch(
            Command.DeckAnalysisResolved(
                deckId = freedDeckId,
                trackId = outcome.track.id,
                bpm = analysis?.bpm,
                beatGrid = analysis?.beatGrid,
            ),
        )
        // FR-2.5 tempo auto-lock — the first real automation write: ratio playing/chosen flows
        // through DeckTempoChanged(isUserInitiated = false); the reducer coerces it into TEMPO
        // bounds and engages the flag. NO resume timer: AD-4's hand-back belongs to controls a
        // USER touched. Dispatched before any publish so publishScheduleIfDue sees locked tempo.
        // Story 3.4 review fix: multiply by the playing deck's own tempo so the lock accounts
        // for any user slider adjustment — without this, the freed deck locks 5% off when the
        // user has the playing deck's slider at e.g. 1.05.
        val playingDeckTempo = store.state.value.decks[playingDeckId]?.tempo ?: 1f
        val lockedTempo = outcome.plan.playingBpm?.takeIf { it > 0f && outcome.plan.chosenBpm != null && outcome.plan.chosenBpm > 0f }
            ?.let { playingBpm -> playingBpm * playingDeckTempo / outcome.plan.chosenBpm!! }
        if (lockedTempo != null) {
            store.dispatch(Command.DeckTempoChanged(freedDeckId, lockedTempo, isUserInitiated = false))
        }
        publishScheduleIfDue(freedDeckId)

        // Story 3.10 F3 (phase-roll): the committed candidate's measured grid anchor — read via the
        // single BarPhaseMath lane as the first bar boundary at/after incoming frame 0 — is how far
        // into the track the music actually grooves, TEMPO-SCALED into this deck's audible space
        // (round(startFrame / incomingCommittedTempo); = startFrame at identity, code review
        // 2026-09-10 decision D2 so the anchor rides the same tempo division as the spacing).
        // To be bar-ALIGNED exactly at the mix boundary, the deck must start that many frames
        // EARLY (the render graph has no seek, AD-5 spirit); it is silent the whole pre-roll under
        // the shifted fade-in (GainRamp holds startGain 0 below its startFrame). Degenerate/absent
        // grids and fail-closed cases give preRoll = 0 -> legacy byte-identical.
        val incomingCommittedTempo = store.state.value.decks[freedDeckId]?.tempo?.takeIf { it > 0f } ?: 1f
        val preRollFrames = analysis?.beatGrid
            ?.let { BarPhaseMath.nextBarBoundaries(it, incomingCommittedTempo, fromFrameInclusive = 0L, count = 1).firstOrNull() }
            ?: 0L

        var armed = false
        val generation = armedGeneration // story 3.4 review fix: capture before arming
        try {
            // The PLAYING deck's grid comes from the same single repository lane the schedule
            // publisher uses - never its own sidecar path (AD-9/Story 2.2's contract).
            val playingGrid = runCatching { analysisRepository.loadAnalysis(outcome.plan.playingTrackId) }.getOrNull()?.beatGrid
            if (playingGrid == null) {
                // Story 3.5 review patch 2026-08-27 (decision 1): the auto-DJ loop lives on
                // through a degrade — play the candidate now, swap the roles, and re-arm the next
                // cycle (see [degradeAndContinueLoop]). 
                degradeAndContinueLoop(playingDeckId, freedDeckId, Command.MIX_CYCLE_NO_GRID_MESSAGE)
                return
            }
            val audibleNow = audioEnginePort.audiblePositionFrames(playingDeckId)
            val livePlaying = decks[playingDeckId]
            val syncedPlaying = store.state.value.decks[playingDeckId]
            // totalFrames counts SOURCE frames while audiblePositionFrames counts POST-STRETCH
            // OUTPUT frames (Story 2.13). At committed tempo t, consuming S source frames yields
            // S/t output frames, so remaining OUTPUT frames = totalFrames/t - audibleNow (equal
            // to totalFrames - audibleNow at identity). Fail-closed zero when no track has
            // actually landed - the planner then declines and we degrade below.
            // Story 3.5 review patch 2026-08-27 (verification fix): read the LIVE deck's duration,
            // not the transport-sync mirror in MixerState. The loop mirrors totalFrames into state
            // on a 200 ms cadence, so the very first cycle on a fresh tap (the bootstrap engage
            // firing from the analysis child moments after DeckPlaying) could read the still-zero
            // state value and degrade its first commitment as a no-runway NO_EXIT even though a
            // grid and a full track are right there. The live Deck knows its duration the instant
            // [Deck.load] lands, which is exactly the runway the planner must see (AD-2/AD-20).
            val totalFrames = livePlaying?.totalFrames?.takeIf { it > 0L } ?: 0L
            val tempo = syncedPlaying?.tempo ?: 1f
            val remainingAudibleFrames = if (tempo > 0f && totalFrames > 0L) {
                (totalFrames / tempo).toLong() - audibleNow
            } else {
                0L
            }
            val transitionPlan = TransitionPlanner.planTransition(
                playingGrid = playingGrid,
                playingTempo = tempo,
                playingAudibleNow = audibleNow,
                playingRemainingAudibleFrames = remainingAudibleFrames,
                mixWindowBars = store.state.value.mixWindowBars,
                pattern = transitionPatternSelector(),
            )
            if (transitionPlan == null) {
                degradeAndContinueLoop(playingDeckId, freedDeckId, Command.MIX_CYCLE_NO_EXIT_MESSAGE)
                return
            }
            // Mix-patterns: the committed plan's ordered phases (the classic single-phase plan is
            // a one-element list — this block then degenerates to exactly the historical flow).
            val phases = transitionPlan.phases
            armed = true
            coroutineContext.ensureActive() // cooperative checkpoints: an interrupted arm never half-commits ramps
            // Story 2.26 review patch: each envelope commit now records its TRUE ramp into
            // [automationEnvelopes] atomically with the render publish (same critical section) —
            // a concurrent gain-resume hand-back can no longer observe a torn publish-without-record
            // and overwrite a freshly armed ramp with its own.
            publishEnvelopeChangeAndRecord(playingDeckId, phases.first().outgoing)
            coroutineContext.ensureActive()
            // Story 3.10 F3: shift the incoming fade-in by the pre-roll so it spans
            // [preRoll, preRoll + window) in the incoming deck's OWN audible space (the deck is
            // started preRoll frames before the boundary). At preRoll == 0 shiftedBy returns the
            // legacy ramp byte-identical (GainRamp(0, window, 0, 1)).
            publishEnvelopeChangeAndRecord(freedDeckId, phases.first().incoming.shiftedBy(preRollFrames))
            // Story 2.26 (gain fader): mirror BOTH decks' TRUE automation envelopes into state
            // (Command.DeckGainEnvelopeChanged) — the fader's readback rides the live envelope
            // value while automation drives, and the 3 s hand-back ramps toward these recorded
            // ramps. The GAIN flag engages now so the glow lights with the fade; a later user drag
            // drops it (AD-4) and the take-over is superseding by design (resume timers were
            // cancelled above).
            store.dispatch(Command.DeckGainEnvelopeChanged(playingDeckId, phases.first().outgoing))
            store.dispatch(Command.DeckGainEnvelopeChanged(freedDeckId, phases.first().incoming.shiftedBy(preRollFrames)))
            store.dispatch(Command.GainAutomationResumed(playingDeckId))
            store.dispatch(Command.GainAutomationResumed(freedDeckId))
            // Mix-patterns: snap each deck's EQ-automation bands to the first phase's start values
            // NOW (before the deferred start) so the curve is live the moment the incoming deck
            // sounds — e.g. pattern 2's inbound low-end cut lands at arm, not at the boundary.
            setEqAutomationNow(playingDeckId, phases.first().outgoingEq)
            setEqAutomationNow(freedDeckId, phases.first().incomingEq?.shiftedBy(preRollFrames))
            // Story 2.24: the persistent "Next track in N bars." line is intentionally NOT
            // dispatched — the always-on scheduling message was removed per the project owner's
            // request (W6). Other transient status messages still flow via DeckMessage below.

            // DEFERRED START: hold the committed candidate silent until the playing deck's TRUE
            // render-side position crosses the planned bar boundary (Story 2.13's position -
            // never the decode-ahead proxy). Story 3.10 F3: when phase-rolling, the deck starts
            // (silent) preRoll frames EARLY so it is on-bar at the boundary; the cross-point is
            // clamped at 0 (a candidate whose grid anchor exceeds the remaining runway starts
            // immediately — rare, and strictly better than today's sample-0 misalignment).
            val startAt = if (preRollFrames > 0L) (transitionPlan.startBoundaryFrame - preRollFrames).coerceAtLeast(0L) else transitionPlan.startBoundaryFrame
            awaitAudibleBoundary(playingDeckId, startAt)
            coroutineContext.ensureActive()
            startHeldDeck(freedDeckId)

            // MIX-PATTERN PHASE LOOP: phase 1's envelopes are already armed above; each later
            // phase's ramps are published as the loop reaches it. Ramps HOLD their start value
            // below their start frame, so publishing slightly early or late stays value-continuous
            // at the musical boundary (phase N+1's start value == phase N's end value by plan
            // construction). Each phase glides its EQ automation in PARALLEL with the boundary
            // await (the paced lane runs as a child of this coroutine, so interruption cancels it
            // with the cycle). The final iteration's await is the completion point: the LAST
            // phase's outgoing ramp has fully faded. For the classic single-phase plan this loop
            // is a no-op re-arm of identical ramps followed by the same completion await as ever.
            for ((index, phase) in phases.withIndex()) {
                coroutineContext.ensureActive()
                if (index > 0) {
                    publishEnvelopeChangeAndRecord(playingDeckId, phase.outgoing)
                    publishEnvelopeChangeAndRecord(freedDeckId, phase.incoming.shiftedBy(preRollFrames))
                    store.dispatch(Command.DeckGainEnvelopeChanged(playingDeckId, phase.outgoing))
                    store.dispatch(Command.DeckGainEnvelopeChanged(freedDeckId, phase.incoming.shiftedBy(preRollFrames)))
                    coroutineContext.ensureActive()
                }
                setEqAutomationNow(playingDeckId, phase.outgoingEq)
                // Phase-rolled transitions shift the incoming deck's automation by the pre-roll so
                // the curves align with the deck's own audible space (it started pre-roll frames
                // before the boundary) — the same transform the gain ramps undergo above.
                val freedEq = phase.incomingEq?.shiftedBy(preRollFrames)
                setEqAutomationNow(freedDeckId, freedEq)
                coroutineScope {
                    launch {
                        glideEqAutomation(
                            deckId = playingDeckId,
                            automation = phase.outgoingEq,
                            fromAudible = phase.startFrame,
                            toAudible = phase.outgoing.endFrame,
                        )
                    }
                    launch {
                        glideEqAutomation(
                            deckId = freedDeckId,
                            automation = freedEq,
                            fromAudible = phase.incoming.startFrame + preRollFrames,
                            toAudible = phase.incoming.endFrame + preRollFrames,
                        )
                    }
                    awaitAudibleBoundary(playingDeckId, phase.outgoing.endFrame)
                }
            }

            // COMPLETION: once the last phase's outgoing ramp has fully faded, stop the outgoing
            // deck exactly like a user stop, then revoke both decks' envelopes.
            coroutineContext.ensureActive()
            loadJobs[playingDeckId]?.cancel()
            cancelEqResumeJobs(playingDeckId)
            cancelTempoResumeJobs(playingDeckId)
            cancelPhaseResumeJobs(playingDeckId)
            // Story 2.26: the outgoing deck is stopping — any gain resume timer on it is moot.
            cancelGainResumeJobs(playingDeckId)
            completeStopDeckCore(playingDeckId)
            revokeAllEnvelopes()
            armed = false

            // Story 3.5 (FR-4.1, AD-2) + review patch 2026-08-27: auto-DJ loop — when engaged, immediately
            // begin the next mix cycle on the opposite deck. The outgoing deck (now stopped)
            // becomes the freed deck; the incoming deck (now playing) becomes the playing deck.
            // User input wins per control (AD-4) but does not cancel the loop — this hook fires
            // only after the transition fully completes and all envelopes are revoked.
            // [maybeContinueAutoDjLoop] runs the re-arm in a fresh coroutine (decoupled from the
            // current mixCycleJob: requestMixCycle calls interruptArmedTransition() which cancels
            // THIS coroutine) and re-checks the live state inside it, so a user stop that landed
            // between completion and the re-arm's launch cannot resurrect a ghost cycle (review
            // patch 4).
            maybeContinueAutoDjLoop(freedDeckId, playingDeckId)
        } finally {
            // Story 3.4 review fix: only revoke if this cycle is still the current one — a
            // superseded cycle's finally must not wipe the successor's freshly-armed envelopes.
            if (armed && generation == armedGeneration) revokeAllEnvelopes()
        }
    }

    /**
     * Suspends until [deckId]'s true render-side audible position reaches [targetFrame], paced by
     * [transitionPollIntervalMs]. Liveness guard: [transitionMaxStalledPolls] consecutive polls
     * with an unchanged reading (frozen output clock) expire the wait and return anyway - the
     * caller then acts immediately, which beats hanging the transition forever. Cancellation
     * propagates through the pacing delay (structured-concurrency clean).
     */
    private suspend fun awaitAudibleBoundary(deckId: DeckId, targetFrame: Long) {
        var lastReading = audioEnginePort.audiblePositionFrames(deckId)
        var stalledPolls = 0
        while (audioEnginePort.audiblePositionFrames(deckId) < targetFrame) {
            delay(transitionPollIntervalMs)
            val now = audioEnginePort.audiblePositionFrames(deckId)
            stalledPolls = if (now == lastReading) stalledPolls + 1 else 0
            lastReading = now
            if (stalledPolls >= transitionMaxStalledPolls) return
        }
    }

    /** Unpauses and plays the held deck, dispatching `DeckPlaying` like a manual load does. */
    private fun startHeldDeck(deckId: DeckId) {
        audioEnginePort.setDecodedSourcePaused(deckId, false)
        decks[deckId]?.play()
        store.dispatch(Command.DeckPlaying(deckId))
    }

    /**
     * Mix-patterns: snaps [deckId]'s EQ-automation bands to [automation]'s value at the deck's
     * CURRENT audible position — the "set low end EQ to 40%" impulse at a phase start. Bands a
     * pattern doesn't touch are left alone; a null [automation] is a no-op. Always writes through
     * the command pipeline with `isUserInitiated = false` (AD-3 true-state: whoever moves the EQ,
     * the surface shows the result).
     */
    private fun setEqAutomationNow(deckId: DeckId, automation: DeckEqAutomation?) {
        if (automation == null) return
        val audible = audioEnginePort.audiblePositionFrames(deckId)
        for (band in EqBand.entries) {
            val ramp = automation.rampFor(band) ?: continue
            setAutomatedEqBand(deckId, band, ramp.valueAt(audible))
        }
    }

    /**
     * Mix-patterns: one paced EQ-automation lane for a phase — polls [deckId]'s audible position
     * at [transitionPollIntervalMs], dispatching [automation]'s current value through the command
     * pipeline until the deck crosses [toAudible]. AD-4 honored: a user touch aborts that band
     * (`automationEngaged` drops to false) and this lane skips it; the resume timer may re-engage
     * it later exactly like any other automation hand-back. Same liveness guard as
     * [awaitAudibleBoundary] — frozen clock expires the lane, writing the phase's end value before
     * returning so the deck is never left mid-curve. Runs as a child of the transition coroutine,
     * so interruption cancels it with the cycle.
     */
    private suspend fun glideEqAutomation(
        deckId: DeckId,
        automation: DeckEqAutomation?,
        fromAudible: Long,
        toAudible: Long,
    ) {
        if (automation == null || toAudible <= fromAudible) return
        var lastAudible = audioEnginePort.audiblePositionFrames(deckId)
        var stalledPolls = 0
        while (lastAudible < toAudible) {
            delay(transitionPollIntervalMs)
            val audible = audioEnginePort.audiblePositionFrames(deckId)
            stalledPolls = if (audible == lastAudible) stalledPolls + 1 else 0
            lastAudible = audible
            if (stalledPolls >= transitionMaxStalledPolls) break
            for (band in EqBand.entries) {
                val ramp = automation.rampFor(band) ?: continue
                if (bandAutomationEngaged(deckId, band)) {
                    setAutomatedEqBand(deckId, band, ramp.valueAt(audible.coerceIn(fromAudible, toAudible)))
                }
            }
        }
        // Expired-lane guarantee: the phase's end value lands even when the clock stalled.
        for (band in EqBand.entries) {
            val ramp = automation.rampFor(band) ?: continue
            if (bandAutomationEngaged(deckId, band)) {
                setAutomatedEqBand(deckId, band, ramp.valueAt(toAudible))
            }
        }
    }

    private fun bandAutomationEngaged(deckId: DeckId, band: EqBand): Boolean =
        store.state.value.decks[deckId]?.automationEngaged?.get(band.controlId) == true

    private fun setAutomatedEqBand(deckId: DeckId, band: EqBand, value: Float) {
        store.dispatch(Command.DeckEqChanged(deckId, band, value.coerceIn(0f, 1f), isUserInitiated = false))
        publishEqCoefficients(deckId)
    }

    /**
     * Task 6's degradation path: the candidate plays NOW (legacy Story 3.3 behavior) because no
     * transition could be armed, with [message] disclosing why - never a silent downgrade.
     */
    private fun degradeToImmediatePlay(deckId: DeckId, message: String) {
        startHeldDeck(deckId)
        store.dispatch(Command.DeckMessage(deckId, message))
    }

    /**
     * Story 3.5 review patch 2026-08-27 (decision 1): the auto-DJ loop's survival path when a
     * transition cannot be armed (no playing grid, or no exit boundary left). The current
     * cycle's candidate STILL plays immediately (legacy Story 3.3 degrade behavior, disclosed via
     * [message] — AD-7: never a silent downgrade), then the deck roles swap — the candidate
     * becomes the new playing deck, the outgoing deck becomes freed — and the loop re-arms the
     * NEXT cycle on the opposite deck exactly like a completed transition does (FR-4.1: no dead
     * air, no stuck set). The playing-deck stop runs AFTER the candidate starts, so
     * [completeStopDeckCore]'s both-stopped check never disengages the loop mid-degrade.
     */
    private fun degradeAndContinueLoop(playingDeckId: DeckId, freedDeckId: DeckId, message: String) {
        startHeldDeck(freedDeckId)
        store.dispatch(Command.DeckMessage(freedDeckId, message))
        // when the auto-DJ loop is NOT actually running (a one-shot skip/force cycle on a deck
        // the user is tending manually), the degrade must keep the user's playing deck up -
        // stopping it would kill the very set being played. Only a running loop claims the role
        // swap + next-cycle re-arm (FR-4.1).
        if (!store.state.value.autoDjEngaged) return
        loadJobs[playingDeckId]?.cancel()
        cancelEqResumeJobs(playingDeckId)
        cancelTempoResumeJobs(playingDeckId)
        cancelPhaseResumeJobs(playingDeckId)
        // Story 2.26: same stalled-timer guard on the degrade path.
        cancelGainResumeJobs(playingDeckId)
        completeStopDeckCore(playingDeckId)
        revokeAllEnvelopes()
        maybeContinueAutoDjLoop(freedDeckId, playingDeckId)
    }

    /**
     * Story 3.5 Task 6 + review patch 2026-08-27 (decision 1): engages auto-DJ and bootstraps the
     * first mix cycle once a track's analysis has actually resolved. [wasIdleMixer] is the
     * pre-tap snapshot from [onTrackTap]; the live re-checks guard the race where a
     * near-simultaneous second tap put another deck into an in-flight load, or the user engaged
     * auto-DJ themselves mid-load — the snapshot alone could double-fire.
     */
    private fun maybeEngageAutoDj(deckId: DeckId, wasIdleMixer: Boolean) {
        if (!autoDjBootstrapEnabled || !wasIdleMixer) return
        if (store.state.value.autoDjEngaged) return
        val otherDeckId = deckId.other()
        if (store.state.value.decks[otherDeckId]?.transportState != DeckTransportState.STOPPED) return
        if (loadJobs[otherDeckId]?.isActive == true) return
        store.dispatch(Command.AutoDjEngagedChanged(true))
        val activeFilter = runCatching { libraryConfigStore?.load()?.activeFilter }.getOrNull() ?: LibraryFilter()
        requestMixCycle(
            activeFilter = activeFilter,
            playingDeckId = deckId,
            freedDeckId = otherDeckId,
        )
    }

    /**
     * Story 3.5 (FR-4.1, AD-2) + review patch 2026-08-27 (patch 4): begins the next mix cycle on
     * the opposite deck after a transition completes — or after a degraded cycle hands off
     * ([degradeAndContinueLoop]). [nextPlayingDeckId]/[nextFreedDeckId] are the role-swapped
     * decks. Runs the re-arm in a FRESH coroutine (decoupled from the caller's mixCycleJob:
     * requestMixCycle calls interruptArmedTransition() which cancels THIS caller) AND re-checks
     * the live state inside the launch, so a user stop or a superseding transition that landed
     * between the completer and the block running cannot resurrect a ghost cycle (AD-4).
     */
    private fun maybeContinueAutoDjLoop(nextPlayingDeckId: DeckId, nextFreedDeckId: DeckId) {
        if (!store.state.value.autoDjEngaged) return
        val filter = lastMixCycleFilter
        scope.launch {
            if (!store.state.value.autoDjEngaged) return@launch
            if (store.state.value.decks[nextPlayingDeckId]?.transportState != DeckTransportState.PLAYING) return@launch
            requestMixCycle(
                activeFilter = filter,
                playingDeckId = nextPlayingDeckId,
                freedDeckId = nextFreedDeckId,
            )
        }
    }

    /**
     * Story 4.1 review decision D2 + Story 3.5 review patch 2026-08-27 (patch 6): after a session
     * restore whose snapshot had auto-DJ engaged, re-arm the loop from the EPOCH-REANCHORED
     * projection — [maybeEngageAutoDj]'s bootstrap seam is deliberately not used, because a
     * restore must resume an existing set on its own terms (AD-5), and that seam's `wasIdleMixer`
     * snapshot would miscount the restored set as an idle-mixer first tap. Normalizes the flag
     * off deterministically when the restored snapshot has no single playing+freed pair (e.g.
     * both decks stopped — a stale engaged flag must not chase a loop over nothing). Otherwise
     * polls the LIVE decks under the same bounded stall budget the transition awaits use ([
     * transitionMaxStalledPolls], pace [transitionPollIntervalMs]) until the restored playing deck
     * is genuinely playing with a loaded track and the freed deck is stopped — the re-link in
     * [reconnectRestoredDecks] is async — and only then re-arms the next cycle with the active
     * library filter.
     */
    private fun maybeReArmRestoredSet(state: MixerState) {
        if (!store.state.value.autoDjEngaged) return
        val playingDeckId = state.decks.entries.firstOrNull { it.value.transportState == DeckTransportState.PLAYING }?.key
        val freedDeckId = state.decks.entries.firstOrNull { it.value.transportState == DeckTransportState.STOPPED }?.key
        if (playingDeckId == null || freedDeckId == null) {
            store.dispatch(Command.AutoDjEngagedChanged(false))
            return
        }
        val filter = runCatching { libraryConfigStore?.load()?.activeFilter }.getOrNull() ?: LibraryFilter()
        scope.launch {
            var stalledPolls = 0
            var lastTotal = -1L
            while (isActive) {
                if (!store.state.value.autoDjEngaged) return@launch
                val livePlaying = decks[playingDeckId]
                val liveFreed = decks[freedDeckId]
                val playingNow = livePlaying?.transportState == DeckTransportState.PLAYING
                val hasTrack = (livePlaying?.totalFrames ?: 0L) > 0L
                val freedStopped = liveFreed?.transportState == DeckTransportState.STOPPED
                if (playingNow && hasTrack && freedStopped) {
                    requestMixCycle(
                        activeFilter = filter,
                        playingDeckId = playingDeckId,
                        freedDeckId = freedDeckId,
                    )
                    return@launch
                }
                val total = livePlaying?.totalFrames ?: 0L
                stalledPolls = if (total == lastTotal) stalledPolls + 1 else 0
                lastTotal = total
                if (stalledPolls >= transitionMaxStalledPolls) return@launch
                delay(transitionPollIntervalMs)
            }
        }
    }

    /** Revokes EVERY deck's committed envelope under the publish lock (interruption/completion cleanup). */
    private fun revokeAllEnvelopes() {
        synchronized(publishLock) {
            val revoked = lastPublishedSnapshot.envelopes.keys.toList()
            if (revoked.isEmpty()) return
            val snapshot = lastPublishedSnapshot.copy(envelopes = emptyMap())
            audioEnginePort.publish(snapshot)
            lastPublishedSnapshot = snapshot
            // Story 2.26 (gain fader): the envelopes are gone, so the true-envelope record, the
            // state mirror, and the GAIN automation flag all hand back together. Dispatch the
            // holds-side.flag clear + mirror clear for exactly the affected decks - identity gain
            // (1f) and no glow (AD-21: nothing is automated once the envelope is revoked). This
            // also matches the documented completion edge: a user who was actively holding a deck
            // when a transition completed has its hold replaced by the revoke (audible snap back
            // to identity, bounded by the 3 s hand-back window).
            for (deckId in revoked) {
                // Story 2.26 review patch: the deck is handing back — a pending gain resume timer
                // on it must not fire later and publish over a subsequent hold or armed ramp (the
                // earlier cancel list covered only the cycle's in-flight decks; a stale timer here
                // can outlive the transition).
                cancelGainResumeJobs(deckId)
                automationEnvelopes.remove(deckId)
                store.dispatch(Command.DeckGainChanged(deckId, 1f, isUserInitiated = true))
                store.dispatch(Command.DeckGainEnvelopeChanged(deckId, null))
            }
        }
    }

    /**
     * Story 3.4 Task 6: cancels any in-flight mix cycle and revokes every deck's committed
     * envelope. Called from every user entry point that invalidates an armed transition
     * ([onStop], [onTrackTap], a superseding [requestMixCycle]): user action wins over
     * automation (AD-4), and an orphaned ramp must never keep holding a deck silent. Idempotent;
     * safe when nothing is armed. The cancelled cycle's own `finally`-block revoke makes cleanup
     * converge even when cancellation lands between the two envelope publishes.
     */
    private fun interruptArmedTransition() {
        mixCycleJob?.cancel()
        mixCycleJob = null
        armedGeneration++ // story 3.4 review fix: orphaned finally blocks see stale generation
        revokeAllEnvelopes()
    }

    /**
     * Story 3.6: determines which deck is currently playing — used by [onSkip] to identify the
     * playing deck so the freed deck can be re-picked. Returns the first PLAYING deck, or null
     * when both are stopped (nothing to skip from).
     */
    private fun determinePlayingDeck(): DeckId? {
        for ((deckId, state) in store.state.value.decks) {
            if (state.transportState == DeckTransportState.PLAYING) return deckId
        }
        return null
    }

    private companion object {
        const val TRANSPORT_SYNC_INTERVAL_MS = 200L

        /** Story 2.19: AD-15's fixed 48 kHz output anchor — the sample rate `EqCurve.coefficientsFor`
         *  computes filter coefficients against. Both engines' own internal `SAMPLE_RATE` constants
         *  are the same fixed value; this is the control-side (Kotlin) copy used only here. */
        const val AUDIO_SAMPLE_RATE_HZ = 48_000

        /** Story 4.1 review decision D2: debounce for the periodic session save (AD-5). */
        const val PERIODIC_SAVE_INTERVAL_MS = 5_000L

        /** Story 3.2: how many bars of boundaries each publish commits ahead of the deck. */
        const val SCHEDULE_WINDOW_BARS = 32

        /**
         * Story 3.4 Task 6: default pacing for the armed-transition awaits (deferred start /
         * completion stop) — a poll pace, not musical timing.
         */
        const val DEFAULT_TRANSITION_POLL_INTERVAL_MS = 250L

        /**
         * Story 3.4 Task 6: default stalled-poll budget for those awaits — 12 consecutive
         * unchanged audible readings (~3 s at the default pacing) expire the wait and act
         * immediately instead of hanging the transition.
         */
        const val DEFAULT_TRANSITION_MAX_STALLED_POLLS = 12

        /**
         * Story 2.26: how far a static user HOLD ramp extends (48 kHz frames). ~1 hour of output
         * frames at the 48 kHz anchor — effectively "forever" for a drag; the 3 s resume timer
         * always replaces the hold long before this expires (a constant re-touch restarts the
         * timer each drag). Chosen so a stale hold can never silently pin a deck to a dead value.
         */
        const val GAIN_HOLD_RAMP_FRAMES = 48_000L * 3_600L

        /** Story 2.26: the resume hand-back ramp window (48 kHz frames) — ~1 s. */
        const val GAIN_RESUME_RAMP_FRAMES = 48_000L

        /** Story 2.26: the fader-value glide steps across [GAIN_RESUME_RAMP_FRAMES]. */
        const val GAIN_GLIDE_STEPS = 6

        /** Story 2.26 review patch: per-glide-step pacing so the fader visibly follows the ~1 s
         *  resume ramp instead of snapping the value in a single frame. */
        const val GAIN_GLIDE_STEP_DELAY_MS = GAIN_RESUME_RAMP_FRAMES / AUDIO_SAMPLE_RATE_HZ * 1000L / GAIN_GLIDE_STEPS
    }
}
