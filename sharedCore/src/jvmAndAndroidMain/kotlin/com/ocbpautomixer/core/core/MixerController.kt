package com.ocbpautomixer.core.core

import com.ocbpautomixer.core.analysis.TrackAnalysisResolver
import com.ocbpautomixer.core.audio.AudioEnginePort
import com.ocbpautomixer.core.audio.Deck
import com.ocbpautomixer.core.audio.DeckSchedule
import com.ocbpautomixer.core.audio.DeckTransportState
import com.ocbpautomixer.core.audio.MixSchedule
import com.ocbpautomixer.core.audio.RenderSnapshot
import com.ocbpautomixer.core.core.schedule.BarPhaseMath
import com.ocbpautomixer.core.metadata.AnalysisRepository
import com.ocbpautomixer.core.metadata.AudioSource
import com.ocbpautomixer.core.metadata.LibraryFilter
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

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
    // Story 2.7: test-injection seam ONLY — do not expose as a user-facing setting (see KDoc on
    // `onEqChanged`). Default is the real AD-4/AC-3 "3 seconds" requirement.
    private val automationResumeDelayMs: Long = 3_000L,
    // Story 3.3: the one-shot mix-cycle engine (pick → gate → commit → fall-through). Nullable
    // only in the sense that tests of earlier stories construct the controller without one —
    // production wiring (Task 5) always supplies it; a null engine makes requestMixCycle a no-op.
    private val mixCycleEngine: MixCycleEngine? = null,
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

    /** Story 3.3: the in-flight mix cycle, if any — a new request supersedes (cancels) it. */
    private var mixCycleJob: Job? = null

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
            val snapshot = lastPublishedSnapshot.copy(schedule = MixSchedule(merged))
            audioEnginePort.publish(snapshot)
            lastPublishedSnapshot = snapshot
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
                }
                delay(TRANSPORT_SYNC_INTERVAL_MS)
            }
        }
    }

    /**
     * Ports `App.kt#onTrackTap`'s exact pre-Story-2.5 logic (Story 2.3/2.4's already-hardened
     * ANR-safety, clear-before-load, and analysis-cancellation-on-switch fixes, faithfully
     * preserved) onto the command pipeline.
     */
    fun onTrackTap(deckId: DeckId, trackId: Long, title: String, source: AudioSource) {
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
        // review, code review 2026-08-15: cancel any still-in-flight load for this deck before
        // starting a new one — the pre-Story-2.5 code never tracked/cancelled this outer
        // coroutine (only the analysis job), so two rapid taps could let two concurrent
        // deck.load()/deck.play() calls interleave on the same Deck instance.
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
            audioEnginePort.setDecodedSourcePaused(deckId, false)
            deck.play()
            store.dispatch(Command.DeckTrackLoaded(deckId, trackId, title))
            store.dispatch(Command.DeckPlaying(deckId))
            // Story 3.2: the new track's identity is now live - publish immediately so a
            // previously-committed schedule for this deck is revoked while analysis is still
            // pending (AD-8), or committed at once if the track is already analyzed.
            publishScheduleIfDue(deckId)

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
                    }

                    is TrackAnalysisResolver.Resolution.NeedsDetection -> {
                        store.dispatch(Command.DeckMessage(deckId, Command.ANALYZING_MESSAGE))
                        val detected = withContext(Dispatchers.IO) {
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
        val playing = store.state.value.decks[deckId]?.transportState == DeckTransportState.PLAYING
        if (playing) {
            deck.pause()
            audioEnginePort.setDecodedSourcePaused(deckId, true)
            store.dispatch(Command.DeckPaused(deckId))
        } else {
            audioEnginePort.setDecodedSourcePaused(deckId, false)
            deck.play()
            store.dispatch(Command.DeckPlaying(deckId))
        }
    }

    /** Ports `App.kt#onStopDeck`'s exact pre-Story-2.5 logic. */
    fun onStop(deckId: DeckId) {
        val deck = decks[deckId] ?: return
        // Cancelling the load job also cancels its structured-child analysis job, if any (see
        // onTrackTap's KDoc).
        loadJobs[deckId]?.cancel()
        // review, code review 2026-08-16: same stale-glow-after-track-change guard as onTrackTap.
        cancelEqResumeJobs(deckId)
        cancelTempoResumeJobs(deckId)
        cancelPhaseResumeJobs(deckId)
        scope.launch {
            deck.stop()
            audioEnginePort.clearDecodedTrackSource(deckId)
            store.dispatch(Command.DeckStopped(deckId))
            // Story 3.2: publish AFTER the DeckStopped dispatch so the publisher observes the
            // cleared now-playing identity and revokes this deck's schedule (deck-scoped - the
            // other deck's committed schedule is untouched).
            publishScheduleIfDue(deckId)
        }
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
     */
    fun onMasterVolumeChanged(value: Float) {
        store.dispatch(Command.MasterVolumeChanged(value))
    }

    /**
     * Real crossfader entry point (Story 2.9, AD-21/AC-1/AC-2). Identical shape to
     * [onMasterVolumeChanged] — no timer, no automation-engaged bookkeeping. The crossfader is
     * user-only, full stop; there is nothing to abort or resume.
     */
    fun onCrossfaderChanged(value: Float) {
        store.dispatch(Command.CrossfaderChanged(value))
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
     * Story 3.3: one-shot mix-cycle entry — asks [MixCycleEngine] to pick, gate, and commit the
     * next track onto [freedDeckId], translating engine events/outcomes into commands so ALL
     * state changes flow through the one pipeline (AD-3; the UI stays a pure projection).
     *
     * The success path mirrors [onTrackTap]'s dispatch sequence exactly (message clear →
     * `DeckTrackLoaded` → `DeckAnalysisResolved` → `DeckPlaying` → `publishScheduleIfDue`), so a
     * committed candidate is indistinguishable in [MixerState] from a user-loaded one — including
     * the resolved BPM/grid landing on `DeckState` (the engine gated on analysis, but only
     * `DeckAnalysisResolved` puts it on the deck for the sync indicator and future tempo lock).
     *
     * The freed deck's pending automation-resume timers are cancelled ONLY on commit (the same
     * stale-glow fix `onTrackTap` applies — a timer from the PREVIOUS track must never fire onto
     * the committed one). Refusal/exhaustion leave the deck untouched, so their in-flight timers
     * keep running and AD-4's 3 s hand-back still lands. Any still-in-flight cycle is superseded
     * at entry regardless of outcome. Refusal/exhaustion/failure surface through the existing
     * `statusMessage` channel in UX-DR25 tone; an unexpected engine failure dispatches
     * [Command.MIX_CYCLE_FAILED_MESSAGE] instead of escaping the scope (an uncaught exception
     * here would take down the app on Android). No-op when no engine was wired.
     */
    fun requestMixCycle(activeFilter: LibraryFilter, playingDeckId: DeckId, freedDeckId: DeckId) {
        val engine = mixCycleEngine ?: return
        mixCycleJob?.cancel()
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
                ) { event ->
                    when (event) {
                        is MixCycleEvent.Loading -> store.dispatch(Command.DeckMessage(event.deckId, event.message))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                store.dispatch(Command.DeckMessage(freedDeckId, Command.MIX_CYCLE_FAILED_MESSAGE))
                null
            } ?: return@launch
            when (outcome) {
                is MixCycleOutcome.Committed -> {
                    cancelEqResumeJobs(freedDeckId)
                    cancelTempoResumeJobs(freedDeckId)
                    cancelPhaseResumeJobs(freedDeckId)
                    store.dispatch(Command.DeckMessage(freedDeckId, ""))
                    store.dispatch(Command.DeckTrackLoaded(freedDeckId, outcome.track.id, outcome.track.title))
                    val analysis = runCatching { analysisRepository.loadAnalysis(outcome.track.id) }.getOrNull()
                    store.dispatch(
                        Command.DeckAnalysisResolved(
                            deckId = freedDeckId,
                            trackId = outcome.track.id,
                            bpm = analysis?.bpm,
                            beatGrid = analysis?.beatGrid,
                        ),
                    )
                    store.dispatch(Command.DeckPlaying(freedDeckId))
                    publishScheduleIfDue(freedDeckId)
                }

                is MixCycleOutcome.Exhausted -> store.dispatch(Command.DeckMessage(freedDeckId, Command.POOL_EXHAUSTED_MESSAGE))

                is MixCycleOutcome.Refused -> store.dispatch(Command.DeckMessage(freedDeckId, Command.MIX_CYCLE_REFUSED_MESSAGE))
            }
        }
    }

    private companion object {
        const val TRANSPORT_SYNC_INTERVAL_MS = 200L

        /** Story 3.2: how many bars of boundaries each publish commits ahead of the deck. */
        const val SCHEDULE_WINDOW_BARS = 32
    }
}
