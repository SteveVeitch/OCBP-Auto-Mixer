package com.ocbpautomixer.core.core

import com.ocbpautomixer.core.analysis.OutroAnatomyDoc
import com.ocbpautomixer.core.analysis.PhraseMapDoc
import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.analysis.OwnerCueDoc
import com.ocbpautomixer.core.analysis.TrackAnalysisResolver
import com.ocbpautomixer.core.analysis.OwnerGridCalibrationRequest
import com.ocbpautomixer.core.analysis.effectiveGridOf
import com.ocbpautomixer.core.analysis.ownerGridOf
import com.ocbpautomixer.core.audio.AudioEnginePort
import com.ocbpautomixer.core.audio.BlendControl
import com.ocbpautomixer.core.audio.BlendOutcome
import com.ocbpautomixer.core.audio.BlendProgram
import com.ocbpautomixer.core.audio.CrossfaderCurve
import com.ocbpautomixer.core.audio.Deck
import com.ocbpautomixer.core.audio.DeckBlendProgram
import com.ocbpautomixer.core.audio.DeckProgramFeedback
import com.ocbpautomixer.core.audio.DeckSchedule
import com.ocbpautomixer.core.audio.DeckTransportState
import com.ocbpautomixer.core.audio.EqCurve
import com.ocbpautomixer.core.audio.GainRamp
import com.ocbpautomixer.core.audio.JogBend
import com.ocbpautomixer.core.audio.JogBendMath
import com.ocbpautomixer.core.audio.MixSchedule
import com.ocbpautomixer.core.audio.ProgramActivation
import com.ocbpautomixer.core.audio.RenderSnapshot
import com.ocbpautomixer.core.core.schedule.BarPhaseMath
import com.ocbpautomixer.core.core.schedule.BlendProgramCompiler
import com.ocbpautomixer.core.core.schedule.StructureAwareTransitionPlanner
import com.ocbpautomixer.core.core.schedule.DeckEqAutomation
import com.ocbpautomixer.core.core.schedule.TransitionPattern
import com.ocbpautomixer.core.core.schedule.TransitionPatternRegistry
import com.ocbpautomixer.core.core.schedule.TransitionPlan
import com.ocbpautomixer.core.core.schedule.TransitionPlanner
import com.ocbpautomixer.core.metadata.AnalysisRepository
import com.ocbpautomixer.core.metadata.AudioSource
import com.ocbpautomixer.core.metadata.LibraryConfigStore
import com.ocbpautomixer.core.metadata.LibraryFilter
import com.ocbpautomixer.core.metadata.LibraryRepository
import com.ocbpautomixer.core.metadata.OwnerDocumentOutcome
import com.ocbpautomixer.core.metadata.OwnerDocumentWriter
import com.ocbpautomixer.core.metadata.audioSourceFor
import com.ocbpautomixer.core.persist.EpochProgress
import com.ocbpautomixer.core.persist.SessionEpochMapper
import com.ocbpautomixer.core.persist.SessionSnapshot
import com.ocbpautomixer.core.persist.SessionStore
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.logging.Level
import java.util.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.coroutineScope
import kotlin.math.round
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

/** Story 7.3: required analysis queued or running on [ANALYSIS_DISPATCHER]. Library warm-up never
 * starts a new track while this is non-zero (the dispatcher itself is FIFO with no priorities). */
internal val REQUIRED_ANALYSIS_IN_FLIGHT = java.util.concurrent.atomic.AtomicInteger()

internal suspend fun <T> trackRequiredAnalysis(block: suspend () -> T): T {
    REQUIRED_ANALYSIS_IN_FLIGHT.incrementAndGet()
    try {
        return block()
    } finally {
        REQUIRED_ANALYSIS_IN_FLIGHT.decrementAndGet()
    }
}

/**
 * Instrumentation logger for the auto-DJ mix cycle (transition observation log): pattern selection
 * and the full per-phase control-surface plan (gain + EQ ramp start/end frames and values) are
 * emitted at INFO on a desktop console run; INFO is the observable level on both JVM targets.
 */
private val LOG = Logger.getLogger("OcbpMixer")

/**
 * Observation-log emission: writes the transition/mix-cycle observation to BOTH the [LOG] logger
 * and stdout ([println]). Stdout is the reliable half — the engine's own underrun counter already
 * proves Gradle's `run` task relays app stdout but NOT necessarily JUL's stderr ConsoleHandler to
 * the terminal on every target; printing both makes the instrumentation visible wherever the app
 * console lands without depending on a logging facade.
 */
private fun logObs(message: String) {
    LOG.info(message)
    println("[OCBP-MIX] $message")
}

/** handoff/sprint-change 2026-09-09 (Fix 3): per-deck natural-EOS teardown latch — carries the
 *  previous sync tick's true audible position (to detect the drained ring) and a one-shot
 *  `cleared` flag so the clear fires exactly once per natural-end episode. */
private class NaturalEndOfStreamTracker {
    var audibleAtPreviousTick: Long? = null
    var cleared = false
}

/**
 * Story 8.3 (UX-DR33/OGC FR-9): the audition entry point's outcome. [Started] means the
 * audition's fresh load was accepted and its seek+play continuation has been handed to the
 * engine path; [Refused] is a deterministic press-time guard (the same frozen block's reason the
 * disabled state names) — the caller surfaces its reason as booth-voice microcopy, nothing was
 * loaded, and the decks are untouched.
 */
sealed interface AuditionOutcome {
    /** The audition was accepted — the deck loads (stopped), seeks to the cursor, and plays. */
    data object Started : AuditionOutcome

    /** The audition cannot fire — press-time guard, nothing loaded, the caller shows the reason. */
    data class Refused(val reason: Reason) : AuditionOutcome {
        enum class Reason {
            /** The track anchors an armed/in-flight mix cycle (AD-30's 7.3 discipline). */
            ARMED_IN_FLIGHT,

            /** The running target cannot decode the source ("decodable on this target", AD-23). */
            UNDECODABLE,

            /** The load itself did not land inside the audition's bounded wait. */
            LOAD_FAILED,
        }
    }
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
    // Story 2.7: test-injection seam ONLY — do not expose as a user-facing setting (see KDoc on
    // `onEqChanged`). Default is the real AD-4/AC-3 "3 seconds" requirement.
    private val automationResumeDelayMs: Long = 3_000L,
    /**
     * Auto-DJ "grace" before a fresh set's first pick (this session's fix, user decision "only
     * after manual action"): after a HUMAN track selection ([onTrackTap]) engine-starts a
     * hands-free set (AUTO MIX engaged, nothing playing), the handler waits this long before its
     * first auto pick — leaving the user room to set the playing deck's tempo / confirm the first
     * track without the cycle committing a second track out from under them immediately. Applies
     * ONLY to that engaged engine-start path ([handleManualLoadWhileEngaged]): loop continuation
     * between auto-picks ([maybeContinueAutoDjLoop]) and the session-restore re-arm
     * ([maybeReArmRestoredSet]) keep the historical immediate cadence (FR-4.1: no dead air), and
     * skip/force-track stay instant (a manual override asking for an immediate result).
     * Deliberately wall-clock (this is a human pause, not musical scheduling — AD-20 owns musical
     * timing and never sees this value). Test-injection seam: 0 = off.
     */
    private val autoDjPickGraceMs: Long = 0L,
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
    private val sessionId: String = Uuid.random().toString(),
    /** Story 7.3: background measured-grid warm-up of the library. Off by default so tests of
     * earlier stories construct the controller unchanged; production wiring enables it. */
    private val libraryWarmUpEnabled: Boolean = false,
    /** Story 7.3: pause between warm-up tracks and while blocked (pacing, not musical timing). */
    private val warmUpPacingMs: Long = DEFAULT_WARM_UP_PACING_MS,
    /** Story 7.3 review: how long an idle (drained/blocked) warm-up waits before re-checking. */
    private val warmUpIdleRecheckMs: Long = DEFAULT_WARM_UP_IDLE_RECHECK_MS,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store = MixerStore()

    /**
     * Story 8.2 (AD-29/OGC FR-10): the owner-document orchestration behind the four owner entry
     * points below. Control-thread-only writes (the AD-9/14/26 discipline): the UI never touches
     * the repository for writes — it dispatches through these methods, which are `suspend` and
     * hop the dispatch+writer body onto `Dispatchers.Default` (two full-row loads + a guarded
     * transaction each, never on the caller's thread — unlike the fire-and-forget side-effect
     * methods) while still returning the exact write outcome.
     */
    private val ownerDocumentWriter = OwnerDocumentWriter(analysisRepository)

    /**
     * Story 3.3: this controller instance's mix-session identity — originated HERE (the one
     * production sessionId source, closing Story 3.1's "no production source exists" gap), used
     * for every `requestMixCycle` the UI triggers. Random per app launch by design: a killed/
     * restarted app starts a fresh session (Story 4.1 owns restore semantics).
     */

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
     * Wall-clock nanosecond timestamp of the last MANUAL track selection ([onTrackTap] past its
     * can-load gate) — the anchor for [autoDjPickGraceMs]'s "wait after a human pick" window.
     * Deliberately wall-clock (this is a human pause, not musical scheduling — AD-20 owns musical
     * timing and never reads this). Only [handleManualLoadWhileEngaged] consults it, and only when
     * the grace is configured.
     */
    @Volatile
    private var lastManualSelectionNanos = 0L

    /**
     * The deferred first auto pick when [autoDjPickGraceMs] gates it, or null when none is
     * pending. Cancelled by any [interruptArmedTransition] so a manual action during the grace
     * window (a second tap, a stop, a skip) supersedes the pending first pick — the user is
     * still choosing. The delayed runner clears this to null BEFORE asking for a cycle, so the
     * requestMixCycle-internal interrupt cannot cancel its own launch (self-cancellation).
     */
    @Volatile
    private var pendingGracePickJob: Job? = null

    /**
     * The deferred retry of a FAILED/REFUSED mix cycle, when one is pending (diagnosis fix
     * 2026-09-15 — post-fix live run, 3rd-cycle silent stall). A single cycle that dies in the
     * pick/commit pipeline used to dead-end the whole auto-DJ loop: the exception/refusal was
     * swallowed into a bare [Command.DeckMessage], nothing ever re-armed, and the set sat in dead
     * air while the playing deck ran to its true end. [scheduleCycleRetry] now schedules a bounded
     * re-pick (same playing/freed decks, no force-track) that replaces this job; cancelled by any
     * [interruptArmedTransition] (a user action or superseding cycle wins over a stale retry, AD-4).
     */
    @Volatile
    private var pendingMixCycleRetryJob: Job? = null

    /**
     * Consecutive failed/refused mix cycles since the last success (diagnosis fix 2026-09-15). The
     * auto-DJ loop retries a bounded number of times before giving up and disengaging with a log
     * — never silent dead air. Reset on every committed cycle and whenever auto-DJ (re-)engages.
     */
    private var mixCycleFailedAttempts = 0

    /**
     * User requirement 2026-10-11 (Story 5.10/5.11): whether the CURRENT engagement has already
     * begun a real set — any deck has gone live (PLAYING/HELD) or had a track loaded/committed
     * since auto-DJ engaged. Gates [disengageAutoDjIfBothStopped]: "engaged with both decks stopped
     * and nothing loaded yet" is AC-3's documented load-a-track-to-start state and must NOT be swept
     * off by the transport-sync loop (~200 ms after the toggle — the observed flash-then-revert);
     * only a set that actually ran and then stopped/paused/ended disengages. Reset to "not started"
     * when auto-DJ (re-)engages at its user-facing/bootstrapping entry points; a restored session
     * starts `false`, so a restored engaged flag with both decks stopped survives startup too.
     * Written/read across the transport-sync loop and UI threads — `@Volatile`.
     */
    @Volatile
    private var autoDjSetHasStarted = false

    /**
     * The committed candidate of the currently-armed mix cycle, when one is in flight — set by
     * [armCommittedTransition] at entry, cleared on interrupt/completion/degrade. [onTempoChanged]
     * uses it to re-anchor the armed transition IN PLACE under the new tempo instead of
     * discarding the chosen candidate (this session's fix; see [reAnchorOrInterruptArmedTransition]).
     * `@Volatile` — written by the arm coroutine, read from other `Dispatchers.Default` coroutines.
     */
    @Volatile
    private var lastArmedCommit: MixCycleOutcome.Committed? = null

    /**
     * Story 7.4 (AD-29): monotonic revision for the committed [BlendProgram] delivery channel. Every
     * activation carries a strictly higher revision so a render side can never mistake a superseding
     * program for the one it already holds, and so feedback is correlatable with what control
     * actually activated. Only ever incremented from the control thread.
     */
    private val blendRevision = java.util.concurrent.atomic.AtomicLong(0L)

    /**
     * Story 7.4 (AD-34): the program control last ACTIVATED for the running blend, or `null` when no
     * blend program is committed. This is the control-side mirror that lets a mid-blend user
     * takeover be represented the way AD-34 requires — a mask flip on the same revision — and lets
     * the AD-4 hand-back ramp back onto the *still-committed* curve instead of a controller
     * estimate. It is a delivery artifact, never a second mixer state (AD-3): the authoritative
     * values stay in `MixerState`, and the render side is the only place a program is evaluated.
     *
     * Written under [publishLock] by [armBlendProgram] / [republishBlendOwnership] and cleared on
     * completion/interrupt; read from `Dispatchers.Default` coroutines (hence `@Volatile`).
     */
    @Volatile
    private var activeBlendProgram: BlendProgram? = null

    /**
     * Story 3.11: tracks whether the CURRENTLY-armed transition ([lastArmedCommit], if non-null)
     * has crossed its bar boundary yet — `false` from the moment it is committed until
     * [awaitAudibleBoundary] releases the freed deck ([armCommittedTransition] sets it `true`
     * right there); reset `false` whenever nothing is armed (a fresh commit, an interrupt, or
     * natural completion). Lets [requestMixCycle] distinguish a still-silent, safely-supersedable
     * commit from a genuinely mid-fade ("windowed") one — see [requestMixCycle]'s own KDoc for the
     * three-way guard this backs. `@Volatile` for the same cross-coroutine-read reason as
     * [lastArmedCommit] above.
     */
    @Volatile
    private var armedTransitionBoundaryCrossed = false

    /**
     * Story 3.4 review fix: monotonic generation counter for armed transitions. Incremented on
     * every interrupt; armCommittedTransition captures the current generation and its finally block
     * only revokes envelopes when the generation still matches — preventing a superseded cycle's
     * finally from wiping the successor's freshly-armed envelopes.
     */
    private var armedGeneration = 0

    // review, code review 2026-09-15 (Story 2.27): reentrancy guard for onResetDecks. The chip is
    // always enabled (AC-4) and the teardown runs asynchronously; without a guard two rapid taps
    // run two concurrent Deck.stop() sequences — the second can double-close a decoder whose
    // instance is read/written outside loadLock. A second tap while a reset is in flight is
    // dropped entirely (ignored), and the flag clears in the same coroutine that dispatches the
    // reset. Written under the UI-thread entry (and read/modified from the controller scope, which
    // is confined to the same event loop), so plain (non-volatile) visibility is sufficient.
    private var resetInFlight = false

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

    // Story 5.13 (AD-25/AC-6): per-deck accumulated jog net-shift ledger, in frames — the running
    // sum of the netShiftFrames of every bend committed within one ControlId.PHASE engagement
    // window. Clamped to ±one effective beat so a tap-and-hold can never net-shift a deck more than
    // ±1 beat before the PHASE resume timer resets it (additional nudges past the cap are clamped,
    // never queued). Reset to zero on Command.PhaseAutomationResumed (the 3s resume timer), on a
    // track load, and on stop/reset. ConcurrentHashMap (not a plain map) for the same reason as
    // automationEnvelopes: it is read/written from the UI-thread nudge path AND the resume
    // coroutine, which runs on Dispatchers.Default.
    private val jogBendLedger = ConcurrentHashMap<DeckId, Long>()

    // handoff/sprint-change 2026-09-09 (Fix 3): per-deck natural end-of-stream teardown state —
    // edge-triggered latch so a drained dead deck clears its decoded source exactly once, and is
    // re-armed when a re-load brings isAtEndOfStream back false. Same ConcurrentHashMap rationale
    // as loadJobs (read/written by the transport-sync coroutine only, but consistent with the
    // file's existing deck-scoped maps).
    /**
     * Story 8.7 review round 2 (2026-12-04, F1-audibility): the deck currently hosting an AUDITION
     * PROBE whose interrupted cycle must resume when the probe ends. Set when an audition lands on
     * the non-playing/armed deck while the reference deck keeps playing: the probe is left AUDIBLE
     * on that deck (the owner is listening to the corrected groove) and NO fresh pick is armed
     * over it. The loop resumes from the still-playing reference deck when the probe ends — its
     * natural end-of-stream (transport-sync lane), the owner stopping the probe deck
     * ([onStop]), or the deck being re-loaded ([loadTrack]). Cleared by any of those, by a fresh
     * [requestMixCycle] (a new cycle supersedes), or by auto-DJ disengaging.
     */
    @Volatile
    private var auditionProbeReArmDeck: DeckId? = null

    private val naturalEosTrackers = ConcurrentHashMap<DeckId, NaturalEndOfStreamTracker>()

    val state: StateFlow<MixerState> get() = store.state

    // --- Story 7.5 (AD-35): the committed-blend timing projection (markers) ---
    //
    // One controller-owned transient projection keyed by deck/track/program revision/source
    // generation, set after a blend arm commits (from the same plan the program encodes) and
    // cleared whenever a blend is withdrawn (completion/interrupt/supersede — every
    // clearActiveBlendProgram site). Written ONLY on the control thread at arm/cleanup events —
    // never a polling lane; the UI consumes it read-only (AD-35: the UI evaluates/derives
    // nothing, it projects the committed decision).

    private val _blendTimingMarkers = MutableStateFlow<Map<DeckId, BlendTimingMarkers>>(emptyMap())

    /** The current committed blend's S/A/E per deck; an entry's absence = no valid projection. */
    val blendTimingMarkers: StateFlow<Map<DeckId, BlendTimingMarkers>>
        get() = _blendTimingMarkers.asStateFlow()

    private fun publishBlendTimingMarkers(
        revision: Long,
        plan: TransitionPlan,
        preRollFrames: Long,
        playingDeckId: DeckId,
        freedDeckId: DeckId,
        playingTrackId: Long,
        freedTrackId: Long,
        // Review patch (2026-11-07): the conversion MUST use the committed tempos the plan/program
        // were built with — reading the live store here would ratio the S/A/E source frames by a
        // tempo that may have moved between decide() and this publish (AD-30's named pattern).
        playingCommittedTempo: Float,
        incomingCommittedTempo: Float,
    ) {
        val startPlan = plan.startBoundaryFrame
        val endPlan = plan.phases.last().outgoing.endFrame
        val totalPlan = (endPlan - startPlan).coerceAtLeast(0L)
        // The single conversion lane's convention (previewMixStartFrame / AD-25): plan-space
        // audible frames -> the deck's own SOURCE frames at that deck's COMMITTED tempo.
        val sourceFrame = { audible: Long, tempo: Float ->
            round(audible * tempo.toDouble()).toLong()
        }
        val markers = buildMap<DeckId, BlendTimingMarkers> {
            // Outgoing deck: the blend window [S, E] maps into its own source frames.
            put(
                playingDeckId,
                BlendTimingMarkers(
                    deckId = playingDeckId,
                    trackId = playingTrackId,
                    programRevision = revision,
                    sourceGeneration = audioEnginePort.deckSourceGeneration(playingDeckId),
                    startSourceFrame = sourceFrame(startPlan, playingCommittedTempo),
                    // A belongs to the INCOMING grid; the outgoing strip shows S/E only.
                    alignmentSourceFrame = null,
                    endSourceFrame = sourceFrame(endPlan, playingCommittedTempo),
                ),
            )
            // Incoming deck: the blend runs over its own intro window. Only a genuinely
            // fresh deck (audible origin 0) gets a committed entry — anything else would need
            // an invented source mapping, which AD-30/AD-35 forbid (estimates stay estimates).
            if (audioEnginePort.audiblePositionFrames(freedDeckId) == 0L) {
                put(
                    freedDeckId,
                    BlendTimingMarkers(
                        deckId = freedDeckId,
                        trackId = freedTrackId,
                        programRevision = revision,
                        sourceGeneration = audioEnginePort.deckSourceGeneration(freedDeckId),
                        // S is the incoming deck's own frame 0.
                        startSourceFrame = 0L,
                        // A = the steady downbeat, at local R (= preRoll) audible frames.
                        alignmentSourceFrame = sourceFrame(preRollFrames, incomingCommittedTempo),
                        // E at local D = the total duration.
                        endSourceFrame = sourceFrame(totalPlan, incomingCommittedTempo),
                    ),
                )
            }
        }
        _blendTimingMarkers.value = markers
    }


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
                // Story 8.2 (AD-29): the published schedule rides the EFFECTIVE grid — the owner
                // calibration when the deck's track carries one (the load dispatches land that
                // grid on DeckState.beatGrid, so the live schedule, skip re-pick boundaries and
                // beat clock stay consistent with it), else the committed grid byte-identically
                // (OGC FR-13). Story 8.6 closed the last committed-grid reader: the PLANNER's
                // outgoing-track reads now resolve the Effective Grid through this same lane.
                val grid = runCatching { analysisRepository.loadAnalysis(trackId) }.getOrNull()?.let { effectiveGridOf(it) }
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
     * Story 5.13 (AD-25/AC-3/AC-7): commits/revokes one deck's committed jog rate-bend on
     * [RenderSnapshot.jogBends], under the same [publishLock]-serialized, read-modify-write,
     * whole-snapshot-swap discipline as [publishEnvelopeChange]. `null` = revoke (removed from the
     * map — absent means identity, the same revoke-not-empty rule as `schedule`/`tempos`/
     * `envelopes`/`eqCoefficients`). RENDER-ONLY: the bend is a control→render artifact; nothing is
     * recorded in [MixerState] (`jogPhaseOffset` remains the UI's own offset, AC-8).
     */
    private fun publishJogBend(deckId: DeckId, bend: JogBend?) {
        synchronized(publishLock) { publishJogBendLocked(deckId, bend) }
    }

    /**
     * [publishJogBend]'s body. The caller MUST hold [publishLock] so a ledger read-modify-write and
     * its publish are one atomic step (review patch, 5.13: `commitJogBend` runs on the command
     * thread while `revokeJogBend` also runs from the PHASE-resume coroutine — an unguarded
     * read-modify-write could lose an update and strand a phantom ledger entry).
     */
    private fun publishJogBendLocked(deckId: DeckId, bend: JogBend?) {
        val merged = lastPublishedSnapshot.jogBends.toMutableMap()
        if (bend == null) merged.remove(deckId) else merged[deckId] = bend
        val snapshot = lastPublishedSnapshot.copy(jogBends = merged)
        audioEnginePort.publish(snapshot)
        lastPublishedSnapshot = snapshot
    }

    /**
     * Story 5.13 (AD-25/AC-6/AC-7): revokes [deckId]'s committed bend AND clears its ledger — the
     * "no stale bend may resume on unpause" rule (AC-7). Called on pause/stop, on a track load, on
     * a reset, and when the PHASE resume timer fires after a bend's window has elapsed. The ledger
     * removal and the publish share one [publishLock] critical section (review patch, 5.13).
     */
    private fun revokeJogBend(deckId: DeckId) {
        synchronized(publishLock) {
            jogBendLedger.remove(deckId)
            publishJogBendLocked(deckId, null)
        }
    }

    /**
     * Story 5.13 (AD-25/AC-1/AC-3/AC-5/AC-6): derives and commits one jog nudge's rate-bend.
     *
     * Reads the audible reference from [DeckState] ONLY — the deck's committed [DeckState.tempo] and
     * its [DeckState.beatGrid]/[DeckState.bpm] (AC-5's exact "neither a beat grid nor a BPM in
     * DeckState" no-op case). [JogBendMath] derives the one-beat window
     * ([JogBendMath.beatIntervalFrames]) and the net-shift magnitude
     * ([JogBendMath.netShiftForBeat], ±1/8 beat); the sign comes from [delta] (`+` = forward/right),
     * and the UI's own magnitude is deliberately ignored (the audible magnitude is the beat-derived
     * one, not the UI's small tap delta).
     *
     * The requested shift is clamped against the per-deck ledger (±one beat, AC-6); a nudge that
     * would exceed the cap is clamped to the remaining headroom and re-anchors a fresh bend at the
     * deck's CURRENT true audible position ([AudioEnginePort.audiblePositionFrames] — never
     * `Deck.positionFrames`, never `currentFrame`, AC-3). Only a PLAYING deck is bent: a paused/held
     * deck's rate is frozen by the render path, so committing a bend for it could only leave a stale
     * bend to fire on unpause (AC-7). Every early return here leaves the control path (the
     * `DeckJogNudged` dispatch and the PHASE resume timer) untouched — those run in [onJogNudge].
     */
    private fun commitJogBend(deckId: DeckId, delta: Float) {
        val deckState = store.state.value.decks[deckId] ?: return
        if (deckState.nowPlayingTrackId == null) return
        if (deckState.transportState != DeckTransportState.PLAYING) return
        val beatInterval = JogBendMath.beatIntervalFrames(deckState.tempo, deckState.bpm, deckState.beatGrid)
        if (beatInterval <= 0L) return
        val stepFrames = JogBendMath.netShiftForBeat(deckState.tempo, deckState.bpm, deckState.beatGrid)
        if (stepFrames == 0L || delta == 0f) return
        val direction = if (delta < 0f) -1L else 1L
        val startFrame = audioEnginePort.audiblePositionFrames(deckId)
        synchronized(publishLock) {
            val current = jogBendLedger[deckId] ?: 0L
            val clamped = (current + direction * stepFrames).coerceIn(-beatInterval, beatInterval)
            val step = clamped - current
            if (step == 0L) return // already at the ±one-beat cap: clamped, never queued (AC-6)
            // Carry the prior bend's unrealized remainder into the re-anchored bend so a rapid
            // tap-and-hold does not abandon it (review patch 2026-10-17: carry, DJ-feel). The
            // published net shift is `remainder + this step`; the LEDGER advances by `step` ONLY —
            // the remainder was already debited by the prior commit, so adding it to the ledger too
            // would double-count it. The render restarts its rate profile at unity on any bundle
            // change, so folding the remainder into the new window's net shift is the only way to
            // realize it (AD-25: one committed bend per deck).
            val prior = lastPublishedSnapshot.jogBends[deckId]
            val carry = if (prior != null) JogBendMath.unrealizedRemainder(prior, startFrame) else 0L
            jogBendLedger[deckId] = clamped
            publishJogBendLocked(
                deckId,
                JogBend(startFrame = startFrame, durationFrames = beatInterval, netShiftFrames = carry + step),
            )
        }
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
            markTrackActive(trackId)
            loadJobs[deckId]?.cancel()
            loadJobs[deckId] = scope.launch {
                audioEnginePort.clearDecodedTrackSource(deckId)
                deck.load(source)
                val loadError = deck.lastError
                if (loadError != null) {
                    store.dispatch(Command.DeckMessage(deckId, loadError))
                    return@launch
                }
                // review patch (spec: track-tap-loads-stopped, 2026-10-15): set the restored deck's
                // pause state BEFORE engaging its decoded source (pause-before-engage, the same
                // ordering the tap load path uses). The audio callback runs concurrently, so
                // engaging an EMPTY ring while unpaused would count an underrun for every chunk
                // between this engage and the play/pause engine calls at the tail of this block
                // (a restored PAUSED deck in particular must never expose one engaged-and-unpaused
                // render tick). A restored PLAYING deck un-pauses again at the tail as it starts.
                audioEnginePort.setDecodedSourcePaused(deckId, savedTransport != DeckTransportState.PLAYING)
                audioEnginePort.useDecodedTrackSource(deckId)
                store.dispatch(Command.DeckTrackLoaded(deckId, track.id, track.title, track.artist))
                // load-stopped (spec: track-tap-loads-stopped, 2026-10-15): DeckTrackLoaded now
                // projects STOPPED, but this reconcile path is re-linking an ALREADY-live deck
                // (PLAYING/PAUSED) whose restored transport must land together with its identity —
                // never a transient STOPPED flash between identity (observed as soon as
                // nowPlayingTrackId lands) and the play/pause engine calls below. This is a
                // restoration, not a manual load; Decision B (Story 3.12) requires a restored
                // PAUSED deck to project PAUSED loaded-but-silent, so the transport command is
                // dispatched here, ahead of the tempo/publish/engine work.
                store.dispatch(
                    if (savedTransport == DeckTransportState.PLAYING) Command.DeckPlaying(deckId)
                    else Command.DeckPaused(deckId),
                )
                // User requirement 2026-10-11: a restored LIVE deck (PLAYING/PAUSED) re-linked
                // behind its track is evidence of a real prior set — so a later user stop/EOS on
                // the restored set disengages like any normal set end, never mistaken for the
                // pristine both-stopped wait state.
                autoDjSetHasStarted = true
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
        startLibraryWarmUp()
        scope.launch {
            runCatching { audioEnginePort.start() }.onFailure { onEngineStartFailed() }
        }
        scope.launch {
            while (isActive) {                for ((deckId, deck) in decks) {
                    // CAP-3 (spec-epic7-live-session-followups story 3): the synced total prefers
                    // the analysis lane's VERIFIED decoded length (the same truth
                    // TransitionPlanner.remainingAudibleFrames consumes) over the decoder's
                    // header/container estimate (desktop file-length/first-frame-bitrate estimate
                    // billing ID3 bytes as audio + mis-estimating VBR; Android container
                    // duration), so the mm:ss readout, the progress line, the committed
                    // [S,A,E]/[0,D] band-fraction denominators and the car projection share one
                    // truthful total. A deck that just reached natural end-of-stream has no
                    // now-playing identity left in state — its ended track was showing the
                    // verified truth, so the state's own value passes through unchanged (a header
                    // clobber would be a visible jump); a never-loaded deck falls back to Deck's
                    // own field.
                    val stateDeck = store.state.value.decks[deckId]
                    val syncedTotalFrames = when (val trackId = stateDeck?.nowPlayingTrackId) {
                        null -> stateDeck?.totalFrames ?: deck.totalFrames
                        else -> verifiedTotalFor(deckId, trackId) ?: deck.totalFrames
                    }
                    store.dispatch(
                        Command.DeckTransportSynced(
                            deckId = deckId,
                            transportState = deck.transportState,
                            lastError = deck.lastError,
                            isAtEndOfStream = deck.isAtEndOfStream,
                            positionFrames = deck.positionFrames,
                            totalFrames = syncedTotalFrames,
                        ),
                    )
                    // handoff/sprint-change 2026-09-09 (Fix 3): a deck that hits NATURAL
                    // end-of-stream is never un-engaged from the render graph (Deck.decodeAheadLoop
                    // only sets STOPPED/decoder=null) — this loop is the sole observer of
                    // isAtEndOfStream, so it owns the teardown: once the deck's ring has drained
                    // (see sweepNaturalEndOfStream), clear the decoded source.
                    sweepNaturalEndOfStream(deckId, deck)
                    // Story 8.7 review round 2 (F1-audibility): an audition probe's natural
                    // end-of-stream is the "probe ended" edge — resume the set from the
                    // still-playing reference deck once the probe's audible tail has drained.
                    maybeResumeAfterAuditionProbe(deckId, deck)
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

    // ===============================================================================
    // CAP-3 (spec-epic7-live-session-followups story 3): verified deck totals
    // ===============================================================================

    // The 200ms poll must not re-read the sidecar row every tick, so verified lengths are
    // memoized per deck. Writer coverage: the load child's `detectAndPersist`, the scan's own
    // detect, and the scan's verify escalation all call [invalidateVerifiedTotalCache] eagerly;
    // the engine's commit-gated detect lane (`MixCycleEngine.awaitAnalysis`) does not — that
    // track is adopted at its post-load lookup, and the bounded re-check below is its safety
    // net (CAP-3 review: keep this wording honest — the re-check is the catch-all, not proof of
    // full eager coverage). While a value is UNKNOWN the entry re-checks on the bounded
    // interval (e.g. a tag-fast-path row a later pass backfills first) or after a transient
    // repository failure, whose `null` cannot be distinguished from "row has no verified
    // length" until the re-check. A memoized POSITIVE value is never re-read: every other row
    // write preserves the column (`AnalysisRepository`'s merge) and the only writers that can
    // change it re-run the same deterministic decode count, so a same-track re-write that
    // differs by a single chunk is not a CAP-3-class error. An invalidation racing a
    // concurrent lookup can leave a checked-at-now entry behind; the bounded re-check
    // converges it — no sequencing guard is warranted.
    private class VerifiedTotalCacheEntry(val trackId: Long, val verifiedFrames: Long?, val checkedAtMs: Long)
    private val verifiedTotalCache = ConcurrentHashMap<DeckId, VerifiedTotalCacheEntry>()

    /**
     * The track's verified decoded length for display totals — `null` when the analysis row is
     * absent, never verified, or non-positive (the poll site then falls back to the decoder's
     * header total). Repository failures are swallowed into the same `null` fallback, never
     * surfaced to a poll tick (a dead store must not turn the readback into an error path).
     */
    private fun verifiedTotalFor(deckId: DeckId, trackId: Long): Long? {
        val now = System.currentTimeMillis()
        verifiedTotalCache[deckId]?.let { cached ->
            if (cached.trackId == trackId &&
                (cached.verifiedFrames != null || now - cached.checkedAtMs < VERIFIED_TOTAL_RECHECK_INTERVAL_MS)
            ) {
                return cached.verifiedFrames
            }
        }
        val verified = runCatching { analysisRepository.loadAnalysis(trackId)?.decodedTotalFrames }
            .getOrNull()
            ?.takeIf { it > 0L }
        verifiedTotalCache[deckId] = VerifiedTotalCacheEntry(trackId, verified, now)
        return verified
    }

    /** Drop memoized verified totals for [trackId]: its analysis row just gained a verified length. */
    private fun invalidateVerifiedTotalCache(trackId: Long) {
        // Explicit iterator sweep (CAP-3 review): `java.util.Collection#removeIf` is an interface
        // default method the toolchain may not desugar for a minSdk-23 runtime — a converging,
        // thread-safe iterator is one line and returns none of that risk. ConcurrentHashMap's
        // entry iterators support removal.
        val entries = verifiedTotalCache.entries.iterator()
        while (entries.hasNext()) {
            if (entries.next().value.trackId == trackId) entries.remove()
        }
    }

    /**
     * Ports `App.kt#onTrackTap`'s exact pre-Story-2.5 logic (Story 2.3/2.4's already-hardened
     * ANR-safety, clear-before-load, and analysis-cancellation-on-switch fixes, faithfully
     * preserved) onto the command pipeline. [artist] (Story 2.20, AC-1) is a new, trailing,
     * default-valued parameter — deliberately placed AFTER [source] (not between [title] and
     * [source]) so every existing 4-positional-arg call site in this codebase's test suite keeps
     * compiling unchanged.
     *
     * load-stopped (spec: track-tap-loads-stopped, 2026-10-15): a new-track tap only LOADS — it
     * never calls `deck.play()` and never dispatches `DeckPlaying`. The deck projects STOPPED with
     * its now-playing identity intact (title/BPM shown, Play icon). Engagement no longer happens
     * from a tap at all; ownership of the start now belongs to AUTO MIX when it is engaged and to
     * the user otherwise:
     *  - AUTO MIX disengaged — nothing auto-starts; the user starts via [onStartStop], or by
     *    re-tapping the same track ([onPlayPause] toggle, unchanged).
     *  - AUTO MIX engaged — [handleManualLoadWhileEngaged] (armed from the analysis child below,
     *    once the tapped track's analysis has landed) arms the load as the next blended track when
     *    the other deck is PLAYING, engine-starts it when nothing plays, and does nothing when the
     *    other deck is PAUSED (the user is tending the set).
     * The decoded source is engaged PAUSED (pause-before-engage, sprint-change 2026-09-09) so the
     * render writer skips the empty ring during the hold — no underrun.
     */
    fun onTrackTap(deckId: DeckId, trackId: Long, title: String, source: AudioSource, artist: String? = null) {
        val current = store.state.value.decks[deckId]
        if (current?.nowPlayingTrackId == trackId) {
            onPlayPause(deckId)
            return
        }
        // Tap semantics: load stopped — the engaged ownership decision ([handleManualLoadWhileEngaged])
        // or the user's own START owns playback (spec: track-tap-loads-stopped, 2026-10-15).
        loadTrack(deckId, trackId, title, source, artist, startWhenLoaded = false)
    }

    /**
     * load-stopped (spec: track-tap-loads-stopped, 2026-10-15): the shared manual-load core behind
     * [onTrackTap] and [onForceTrack]'s no-playing fallback. Loads [trackId], engages its decoded
     * source PAUSED (pause-before-engage, sprint-change 2026-09-09) and dispatches `DeckTrackLoaded`
     * (the reducer projects STOPPED) — a plain tap never calls `deck.play()`. When AUTO MIX is
     * engaged, the manual-load ownership decision runs in the analysis child once the tapped track's
     * analysis lands ([handleManualLoadWhileEngaged]); when it is disengaged nothing auto-starts.
     *
     * [startWhenLoaded] is the force-track no-playing fallback's "play now" (FR-3.6): the deck is
     * started ([startHeldDeck] — unpause + play + `DeckPlaying`) right after its identity lands,
     * before the analysis lane, exactly as the pre-spec manual load did. A plain tap always passes
     * false.
     */
    private fun loadTrack(
        deckId: DeckId,
        trackId: Long,
        title: String,
        source: AudioSource,
        artist: String?,
        startWhenLoaded: Boolean,
        /**
         * Review 2026-11-11 (b): the audition's OWNERSHIP suppressor. With AUTO MIX engaged,
         * `loadTrack`'s analysis child would normally run [handleManualLoadWhileEngaged], which
         * arms the loaded track as the next blended track (a MixPlan override, a no-repeat write,
         * tempo lock) — an audition must never arm itself into the set. The audition entry passes
         * `true` and the analysis child skips the ownership decision, EXCEPT for the Story 8.7
         * post-interrupt re-arm ([reArmLoopAfterLoad]), where the decision runs with the audition
         * flag ([handleManualLoadWhileEngaged]'s `reArmAsAudition`) so it can only start the set's
         * resume — never arm the probe. The audio path (load/seek/play) is unchanged. `false`
         * (every pre-existing caller) keeps the ownership decision byte-identically.
         */
        isAudition: Boolean = false,
        /**
         * Story 8.7 (the 2026-12-03 owner ruling; review rounds 2–3, 2026-12-04): the audition's
         * SET-CONTINUES override. When an audition load genuinely interrupts an armed mix cycle,
         * the cycle is cancelled by [interruptArmedTransition] (user wins, AD-4) and — with
         * [isAudition] suppressing the ownership decision — nothing would re-arm the loop, so the
         * set silently stopped (P1). The audition entry snapshots "a cycle was armed immediately
         * before this load" and passes `true`; the analysis child then runs the EXISTING
         * engaged-manual-load seam ([handleManualLoadWhileEngaged]) with the audition flag. The
         * resume depends on which deck the probe landed on:
         * - nothing else playing → [engineStartManualLoad] makes the auditioned deck the playing
         *   reference and re-arms immediately (the auditioned track carries the set);
         * - the reference deck is PLAYING → the probe is left AUDIBLE on the non-playing deck and
         *   NO fresh pick is armed over it; the set resumes from the reference deck when the probe
         *   ends (natural EOS, owner stop of that deck, or a re-load — [auditionProbeReArmDeck]).
         * A probe that never became audible (failed load, failed seek) cannot owe that resume: the
         * set is restored immediately ([resumeSetFromAuditionInterrupt]). A REPLACEMENT audition
         * on the same deck keeps the pending resume (the set still owes it once the final probe
         * ends). `false` (every pre-existing caller, and an audition with nothing armed) keeps the
         * 8.3 behavior byte-identically. **The invariant on every branch: an audition is a probe —
         * it is never armed as the next candidate, never primed HELD, and never recorded as a
         * MixPlan `chosenTrackId`.**
         */
        reArmLoopAfterLoad: Boolean = false,
        /**
         * Story 8.3 (AD-29, UX-DR33): the audition's in-editor grid riding THIS load — one
         * deck-generation-only transient. Both `DeckAnalysisResolved` dispatches below land it
         * instead of the row's Effective Grid (the row is never read for it, the sidecar is
         * never written). `null` (every pre-existing caller) keeps the 8.2 Effective-Grid
         * dispatch byte-identically.
         */
        transientGrid: BeatGrid? = null,
        /**
         * Story 8.3: the audition's seek+play continuation, invoked synchronously right after
         * the deck's fresh identity lands (before the analysis child) — a seek on the STOPPED
         * deck plus [startHeldDeck]. The callback (not an external poll) is what makes a
         * RE-audition of the deck's own track work: the identity dispatch alone is
         * indistinguishable from the previous load's state, so a poll would pass before the
         * fresh load landed and seek a stopped/absent decoder.
         */
        onIdentityLanded: (() -> Unit)? = null,
    ) {
        val deck = decks[deckId] ?: return
        if (!deck.canLoad(source)) {
            store.dispatch(Command.DeckMessage(deckId, Command.CANNOT_PLAY_MESSAGE))
            return
        }
        // Auto-DJ grace (this session's fix): a genuine manual track pick past the can-load gate
        // anchors the grace-before-first-auto-pick window — the user just told the mixer what to
        // play and may still be setting the tempo; the engaged engine-start path waits a beat
        // before its first auto pick (spec: track-tap-loads-stopped, 2026-10-15).
        lastManualSelectionNanos = System.nanoTime()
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
        // Story 5.13 (AC-7): a track load is a fresh phase engagement — revoke any bend committed
        // on the outgoing track and clear its ledger (the cancelled PHASE timer above can no
        // longer do it).
        revokeJogBend(deckId)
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
        // Story 8.7 review round 3 (F-C): a NON-audition load onto the deck hosting an audition
        // probe repurposes it — the pending "resume when the probe ends" no longer applies (the new
        // load's own ownership decision owns what happens next). A REPLACEMENT audition keeps the
        // pending resume: when the final probe ends, the set still owes a resume.
        if (!isAudition && auditionProbeReArmDeck == deckId) auditionProbeReArmDeck = null
        markTrackActive(trackId)
        loadJobs[deckId]?.cancel()
        loadJobs[deckId] = scope.launch {
            audioEnginePort.clearDecodedTrackSource(deckId)
            deck.load(source)
            val loadError = deck.lastError
            if (loadError != null) {
                store.dispatch(Command.DeckMessage(deckId, loadError))
                // Story 8.7 review round 3 (F-A): an audition load that fails during an armed
                // cycle returns here — BEFORE the analysis child, the only re-arm site — so the
                // interrupted cycle must be restored here through the existing fresh-pick seam.
                // The audition outcome stays an honest LOAD_FAILED; nothing is started on this deck.
                if (reArmLoopAfterLoad || auditionProbeReArmDeck == deckId) {
                    auditionProbeReArmDeck = null
                    resumeSetFromAuditionInterrupt(deckId)
                }
                return@launch
            }
            // review, code review 2026-09-15 (Story 2.27): cooperative checkpoint AFTER the
            // blocking deck.load() — a reset/stop/track-switch that cancelled this job while the
            // decode-ahead thread was still opening the track cannot be observed until here, and
            // without a checkpoint the tail (useDecodedTrackSource → DeckTrackLoaded →
            // deck.play) would land on a deck a reset just emptied and resurrect it as PLAYING
            // against a dead decoder. Same pattern as the mix-cycle checkpoints below.
            coroutineContext.ensureActive()
            // load-stopped (spec: track-tap-loads-stopped, 2026-10-15): a manual tap only LOADS.
            // Engage the decoded source PAUSED (pause-before-engage, sprint-change 2026-09-09) so
            // the render writer skips it and the empty ring never counts an underrun during the
            // hold — the writer gates only on (usingDecodedTrackSource, decodedSourcePaused) and
            // has no transport knowledge, so an engaged source with an empty ring and paused=false
            // would underrun every chunk. Every start path (onPlayPause, the arm release
            // [startHeldDeck], the engaged engine-start) pairs its own unpause with deck.play().
            audioEnginePort.setDecodedSourcePaused(deckId, true)
            audioEnginePort.useDecodedTrackSource(deckId)
            store.dispatch(Command.DeckTrackLoaded(deckId, trackId, title, artist))
            // Story 3.2: the new track's identity is now live - publish immediately so a
            // previously-committed schedule for this deck is revoked while analysis is still
            // pending (AD-8), or committed at once if the track is already analyzed. Published
            // before any start path can unpause the deck, so the fresh identity tempo reaches the
            // render snapshot ahead of the first decoded frames.
            publishScheduleIfDue(deckId)

            // Story 8.3: the audition's seek+play continuation — synchronous, after the fresh
            // identity landed and before the analysis child (the decoder is open: deck.load()
            // bounded its open above).
            onIdentityLanded?.invoke()

            // review patch (spec: track-tap-loads-stopped, 2026-10-15): [startWhenLoaded] is the
            // force-track no-playing fallback's "play now" (FR-3.6) — start the deck immediately
            // after its identity lands, before the analysis lane, exactly as the pre-spec manual
            // load did. A plain tap always passes false: STOPPED, with the engaged ownership
            // decision below (or the user's own START) owning playback.
            if (startWhenLoaded) {
                startHeldDeck(deckId)
            }

            // load-stopped (spec: track-tap-loads-stopped, 2026-10-15): the manual-load ownership
            // decision runs in the analysis child below ([handleManualLoadWhileEngaged] from the
            // Instant/Detected arms). Firing it here would engage/arm BEFORE the analysis lane
            // resolved the tapped track, so the arm could never see a committed grid and would
            // degrade to immediate play on every tagged load.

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
                            // Story 8.2 (AD-29): the EFFECTIVE grid lands — the owner calibration
                            // when the row carries one (trusted, no AD-8 wait), else the committed
                            // grid. Uncalibrated rows resolve the committed grid byte-identically
                            // (OGC FR-13). Story 8.3: the AUDITION's transient (when the caller
                            // passed one) overrides for this deck generation only.
                            Command.DeckAnalysisResolved(deckId, trackId, resolution.result.bpm, transientGrid ?: resolution.effectiveGrid),
                        )
                        // Story 3.2: the grid just landed - commit this deck's schedule (AD-8's
                        // "commit requires analysis" now satisfied).
                        publishScheduleIfDue(deckId)
                        // load-stopped (spec: track-tap-loads-stopped, 2026-10-15): the earliest
                        // point the manual load's ownership decision can run is once the tapped
                        // track's analysis has landed — the arm needs a committed grid. AUTO MIX
                        // engaged decides whether this is an arm-as-next blended track, an
                        // engine-start, or nothing (other deck PAUSED); disengaged means the tap
                        // never engages anything. Review 2026-11-11 (b): an AUDITION load is a
                        // probe, never a set member — the ownership decision is suppressed.
                        // Story 8.7 (the 2026-12-03 owner ruling): unless the audition interrupted
                        // an armed cycle, in which case the set must continue — and the call is
                        // flagged `reArmAsAudition` so the PLAYING branch re-arms a fresh pick
                        // instead of arming the audition itself (review round 1, F1).
                        if (!isAudition || reArmLoopAfterLoad) handleManualLoadWhileEngaged(deckId, reArmAsAudition = isAudition)
                        if (resolution.structureRefreshNeeded) refreshStructureInBackground(trackId, source)
                    }

                    is TrackAnalysisResolver.Resolution.NeedsDetection -> {
                        store.dispatch(Command.DeckMessage(deckId, Command.ANALYZING_MESSAGE))
                        // sprint-change 2026-09-08: the paced detectAndPersist decode must never
                        // compete at normal priority with the real-time writer / Deck decode-ahead
                        // threads (shared Dispatchers.IO did — starving them, AD-13 underruns, and
                        // off-beat mixes). ANALYSIS_DISPATCHER is a dedicated Thread.MIN_PRIORITY
                        // daemon; structured cancellation is preserved (child launch cancellation).
                        val detected = trackRequiredAnalysis {
                            withContext(ANALYSIS_DISPATCHER) { trackAnalysisResolver.detectAndPersist(trackId, source) }
                        }
                        if (detected is TrackAnalysisResolver.Resolution.Detected) {
                            store.dispatch(
                                // Story 8.2 (AD-29): same Effective-Grid dispatch as the Instant
                                // arm — the post-save row carries any surviving owner calibration.
                                // Story 8.3: the audition's transient overrides for this deck
                                // generation only.
                                Command.DeckAnalysisResolved(deckId, trackId, detected.result.bpm, transientGrid ?: detected.effectiveGrid),
                            )
                            // Story 3.2: same commit-on-resolution as the Instant arm above.
                            publishScheduleIfDue(deckId)
                        }
                        // CAP-3: the detect pass (success or failure) just wrote/merged the row —
                        // a verified decoded length may exist now even when bpm/grid failed, so
                        // drop the memoized total before the next poll tick.
                        invalidateVerifiedTotalCache(trackId)
                        store.dispatch(
                            Command.DeckAnalysisFinished(
                                deckId = deckId,
                                succeeded = detected !is TrackAnalysisResolver.Resolution.Failed,
                            ),
                        )
                        // load-stopped (spec: track-tap-loads-stopped, 2026-10-15): detection
                        // completed (success or failure). On success the grid is committed so an
                        // arm-as-next can plan; on failure the engine-start path still holds (AD-7
                        // survival). Either way the manual load's ownership decision is evaluated
                        // once — exactly as the Instant arm above. Review 2026-11-11 (b): an
                        // AUDITION load never runs the ownership decision (see the Instant arm).
                        // Story 8.7 (the 2026-12-03 owner ruling): except the interrupted-cycle
                        // audition, which re-arms the set — flagged `reArmAsAudition` so the
                        // PLAYING branch picks fresh and never arms the audition (review F1).
                        if (!isAudition || reArmLoopAfterLoad) handleManualLoadWhileEngaged(deckId, reArmAsAudition = isAudition)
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

    private val structureRefreshJobs = ConcurrentHashMap<Long, Job>()

    /** Story 7.3: per-track promotion jobs (warm-up/scan); cancelled when their track activates. */
    private val promotionJobs = ConcurrentHashMap<Long, Job>()

    /** Story 7.3 (AD-27 amendment): one lock orders "a deck is about to read this track's grid"
     * against "promotion publishes a new grid". Every activation path calls [markTrackActive]
     * before its first grid read; a promotion publishes only if its track's epoch is unchanged since
     * capture began and the track is neither on a deck nor armed. */
    private val activationLock = Any()
    private val activationEpochs = HashMap<Long, Long>()
    private var activationCounter = 0L

    private fun markTrackActive(trackId: Long) {
        synchronized(activationLock) { activationEpochs[trackId] = ++activationCounter }
        promotionJobs[trackId]?.cancel()
    }

    private fun isTrackActiveLocked(trackId: Long): Boolean =
        store.state.value.decks.values.any { it.nowPlayingTrackId == trackId } || lastArmedCommit?.track?.id == trackId ||
            mixCycleEngine?.inFlightCandidateTrackId == trackId

    internal fun promotionGuardFor(trackId: Long): TrackAnalysisResolver.PromotionGuard {
        val epoch = synchronized(activationLock) { activationEpochs[trackId] }
        return object : TrackAnalysisResolver.PromotionGuard {
            override fun isInactive(trackId: Long): Boolean = synchronized(activationLock) {
                !isTrackActiveLocked(trackId) && activationEpochs[trackId] == epoch
            }
            override fun publishIfInactive(trackId: Long, publish: () -> Boolean): Boolean? = synchronized(activationLock) {
                if (isTrackActiveLocked(trackId) || activationEpochs[trackId] != epoch) null else publish()
            }
        }
    }

    private var warmUpJob: Job? = null
    private val warmUpAttempts = ConcurrentHashMap<Long, Int>()
    private val warmUpWake = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    private fun isTrackActive(trackId: Long): Boolean = synchronized(activationLock) { isTrackActiveLocked(trackId) }

    /** Story 7.3: one promotion per track at a time, deduplicated with optional refresh jobs.
     * Returns null when another structure job already owns the track.
     *
     * [pacingMs] is the capture pace handed to [TrackAnalysisResolver.promoteIfEligible]; `null`
     * (the warm-up's case — it deliberately runs during a live set) means "the resolver's own
     * live-safe pace". The scan passes [SCAN_STRUCTURE_PACING_MS]. */
    private suspend fun promoteTrack(
        trackId: Long,
        source: AudioSource,
        pacingMs: Long? = null,
    ): TrackAnalysisResolver.PromotionOutcome? {
        val job = synchronized(structureRefreshJobs) {
            if (structureRefreshJobs[trackId]?.isActive == true || promotionJobs[trackId]?.isActive == true) return null
            val guard = promotionGuardFor(trackId)
            val job = scope.async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                withContext(ANALYSIS_DISPATCHER) {
                    if (pacingMs == null) {
                        trackAnalysisResolver.promoteIfEligible(trackId, source, guard)
                    } else {
                        trackAnalysisResolver.promoteIfEligible(trackId, source, guard, pacingMs)
                    }
                }
            }
            promotionJobs[trackId] = job
            job.invokeOnCompletion { promotionJobs.remove(trackId, job) }
            job.start()
            job
        }
        return try {
            job.await()
        } catch (e: CancellationException) {
            kotlin.coroutines.coroutineContext.ensureActive()
            TrackAnalysisResolver.PromotionOutcome.Discarded
        }
    }

    private sealed interface WarmUpPick {
        data class Next(val trackId: Long, val source: AudioSource) : WarmUpPick
        /** Eligible work exists but is blocked right now (active track, required work, scan). */
        data object Blocked : WarmUpPick
        data object Drained : WarmUpPick
    }

    /** Nearest-to-play first: the picker's ranking against the playing deck, then library order. */
    private fun nextWarmUpPick(): WarmUpPick {
        val library = libraryRepository ?: return WarmUpPick.Drained
        val tracks = runCatching { library.list() }.getOrDefault(emptyList())
        val playing = store.state.value.decks.values.firstOrNull {
            it.transportState == DeckTransportState.PLAYING && it.nowPlayingTrackId != null
        }
        val engine = mixCycleEngine
        val ranked = if (playing != null && engine != null) {
            runCatching {
                engine.rankForWarmUp(sessionId, lastMixCycleFilter, playing.nowPlayingTrackId!!,
                    playing.bpm, playing.bpm?.let { it * playing.tempo })
            }.getOrDefault(emptyList())
        } else emptyList()
        val rank = ranked.withIndex().associate { (i, id) -> id to i }
        var blocked = false
        for (track in tracks.sortedBy { rank[it.id] ?: Int.MAX_VALUE }) {
            if ((warmUpAttempts[track.id] ?: 0) >= WARM_UP_MAX_ATTEMPTS) continue
            val row = runCatching { analysisRepository.loadAnalysis(track.id) }.getOrNull() ?: continue
            if (!trackAnalysisResolver.isPromotionEligible(row)) continue
            if (isTrackActive(track.id) || structureRefreshJobs[track.id]?.isActive == true) {
                blocked = true
                continue
            }
            return WarmUpPick.Next(track.id, audioSourceFor(track.uri))
        }
        return if (blocked) WarmUpPick.Blocked else WarmUpPick.Drained
    }

    private fun warmUpMayStart(): Boolean =
        REQUIRED_ANALYSIS_IN_FLIGHT.get() == 0 && libraryScanJob?.isActive != true

    /** Story 7.3 (AC-6/7): background measured-grid warm-up. One track at a time on the analysis
     * lane, yielding to required analysis and library scans, paced, and convergent: completed
     * outcomes leave the eligible set and failures are capped per process. Idles until re-armed. */
    private fun startLibraryWarmUp() {
        if (!libraryWarmUpEnabled || libraryRepository == null || warmUpJob?.isActive == true) return
        warmUpJob = scope.launch {
            while (isActive) {
                try {
                    if (!warmUpMayStart()) {
                        delay(warmUpPacingMs)
                        continue
                    }
                    when (val pick = nextWarmUpPick()) {
                        // Drained/Blocked re-check on a slow bounded cadence so newly analysed,
                        // ingested or unloaded tracks are picked up without a scan (and a queue whose
                        // only eligible track is on a deck does not re-scan the library every second).
                        is WarmUpPick.Drained, is WarmUpPick.Blocked ->
                            kotlinx.coroutines.withTimeoutOrNull(warmUpIdleRecheckMs) { warmUpWake.receive() }
                        is WarmUpPick.Next -> {
                            val outcome = promoteTrack(pick.trackId, pick.source)
                            // Only genuine failures consume attempts: a dedupe skip (null) or a
                            // Discarded result (track activated / row changed) is retried later.
                            if (outcome == TrackAnalysisResolver.PromotionOutcome.Unavailable ||
                                outcome == TrackAnalysisResolver.PromotionOutcome.Failed
                            ) {
                                warmUpAttempts.merge(pick.trackId, 1, Int::plus)
                            }
                            delay(warmUpPacingMs)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logObs("WARM-UP: iteration failed — ${e::class.simpleName}: ${e.message}")
                    delay(warmUpPacingMs)
                }
            }
        }
    }

    /** Re-arm an idle warm-up (library changed, e.g. after a scan); restarts it if it ever died. */
    private fun wakeLibraryWarmUp() {
        startLibraryWarmUp()
        warmUpWake.trySend(Unit)
    }

    /** Optional enrichment is a sibling job: playback/arming never awaits the side capture. */
    private fun refreshStructureInBackground(trackId: Long, source: AudioSource) {
        synchronized(structureRefreshJobs) {
            if (structureRefreshJobs[trackId]?.isActive == true) return
            // Story 7.3 review: this track is active — an in-flight promotion for it is stale work.
            promotionJobs[trackId]?.cancel()
            val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                withContext(ANALYSIS_DISPATCHER) { trackAnalysisResolver.refreshStructureIfNeeded(trackId, source) }
            }
            structureRefreshJobs[trackId] = job
            job.invokeOnCompletion { structureRefreshJobs.remove(trackId, job) }
            job.start()
        }
    }

    // ---- Story 8.2 (AD-29/AD-30, OGC FR-3/4/5/7/10/11): the owner grid/cue editor's four
    // ---- control-thread entry points (8.3's primitives UI + SAVE/REVERT and 8.5's cue authoring
    // ---- dispatch through these; the 8-1 scaffold stays read-only).

    /**
     * Save an owner grid calibration. Dispatches [Command.OwnerGridCalibrationRequested] first
     * (the AD-3 pipeline record — the reducer is a tested no-op pass-through), then runs the
     * real guarded write on the control thread and returns its outcome. The write is per-TRACK:
     * an edit on a track that is merely loaded/playing never mutates a live deck's grid — it
     * applies at that track's next load, and never re-plans an armed/in-flight cycle.
     */
    suspend fun saveOwnerGridCalibration(trackId: Long, request: OwnerGridCalibrationRequest): OwnerDocumentOutcome =
        withContext(Dispatchers.Default) {
            store.dispatch(Command.OwnerGridCalibrationRequested(trackId, request))
            ownerDocumentWriter.saveGridCalibration(trackId, request)
        }

    /** Clear the owner grid calibration (phrase re-based back onto the committed grid in the same atomic write). */
    suspend fun clearOwnerGridCalibration(trackId: Long): OwnerDocumentOutcome =
        withContext(Dispatchers.Default) {
            store.dispatch(Command.OwnerGridCalibrationCleared(trackId))
            ownerDocumentWriter.clearGridCalibration(trackId)
        }

    /** Save the owner cue (lattice-locked to the containing bar line of the current Effective Grid). */
    suspend fun saveOwnerCue(trackId: Long, exactFrame: Long): OwnerDocumentOutcome =
        withContext(Dispatchers.Default) {
            store.dispatch(Command.OwnerCueRequested(trackId, exactFrame))
            ownerDocumentWriter.saveCue(trackId, exactFrame)
        }

    /** Clear the owner cue (absence = no preference; the scheduler's default search resumes immediately — Story 8.6). */
    suspend fun clearOwnerCue(trackId: Long): OwnerDocumentOutcome =
        withContext(Dispatchers.Default) {
            store.dispatch(Command.OwnerCueCleared(trackId))
            ownerDocumentWriter.clearCue(trackId)
        }

    /**
     * Story 8.3 (OGC FR-9/AD-30): is [trackId] the track the currently-armed mix cycle is
     * committed to, or the in-flight cycle's candidate? The editor's AUDITION is disabled on this
     * at snapshot-open (8.1's no-live-follow contract) and REFUSES at press time — a live or
     * about-to-load deck's grid and blend must never be disturbed by an audition (the 7.3
     * discard-on-active discipline). A track that is merely LOADED/PLAYING on a deck is NOT
     * covered here — that audition is allowed through the confirm path (UX-DR33).
     */
    fun isTrackAnchoringMixCycle(trackId: Long): Boolean =
        lastArmedCommit?.track?.id == trackId || mixCycleEngine?.inFlightCandidateTrackId == trackId

    /**
     * Story 8.3 (UX-DR33 `audition-control`, OGC FR-9): audition a track from the editor — the
     * NORMAL engine path, no separate preview pipeline: a fresh load (stopped, [transientGrid]
     * riding the load as the AD-29 one-generation transient), then a seek to [startFrame]
     * ([seekDeckToFrame] works STOPPED), then [startHeldDeck] — all inside the load path via
     * [loadTrack]'s `onIdentityLanded` continuation, so the seek always targets the FRESH load's
     * decoder (a re-audition of the deck's own track is a real restart, never a play/pause
     * toggle — this deliberately does NOT route through [onTrackTap]).
     *
     * Press-time guards (the disabled state's enforcement, evaluated again here):
     * - [isTrackAnchoringMixCycle] refuses a track anchoring an armed/in-flight mix cycle —
     *   nothing is loaded, no cycle is interrupted;
     * - ANY in-flight mix-cycle commit walk refuses ([MixCycleEngine.inFlightCandidateTrackId]
     *   non-null, regardless of WHICH track it is walking): the walk is loading the freed deck
     *   right now, and a concurrent audition load on that deck races it (review 2026-11-11);
     * - [Deck.canLoad] refuses a source the running target cannot decode (AD-23).
     * The armed-transition interrupt a NORMAL manual load performs stays inside [loadTrack]
     * (user wins on any OTHER track) — untouched here, and an audition never arms itself into
     * the set ([loadTrack]'s `isAudition` suppresses the engaged ownership decision).
     *
     * **Story 8.7 (the 2026-12-03 owner ruling — supersedes P1's "refuse while armed"):** on a
     * two-deck mixer an armed cycle owns BOTH decks, so during any live auto-DJ set the editor's
     * audition would always land on the outgoing deck — and refusing it there would make
     * AUDITION unavailable for the whole set (Story 3.5 re-arms after every transition). The
     * narrow refusal above is therefore kept EXACTLY as it is: an audition is allowed. What the
     * ruling requires instead is that the set RESUMES: this entry snapshots whether a cycle was
     * armed/in flight immediately before the load, and if it was, the load's analysis child runs
     * the existing engaged-manual-load seam with the audition flag. On the playing deck the
     * audition becomes the new reference and the loop re-arms immediately; on the non-playing deck
     * the probe is left AUDIBLE (the owner is listening) and the loop resumes from the still-playing
     * reference when the probe ends — natural EOS, owner stop of the probe deck, or a re-load
     * (review round 2, F1-audibility; [auditionProbeReArmDeck]). Either way an audition is never
     * armed as the next candidate. The audition's transient grid (AD-29) and the
     * confirm-on-a-merely-playing-deck behavior are unchanged.
     *
     * The [AuditionOutcome.Refused] reasons map to the editor's booth-voice microcopy; [Started]
     * means the load was accepted (the seek+play continuation lands on the engine path).
     */
    suspend fun onAuditionTrack(
        deckId: DeckId,
        trackId: Long,
        title: String,
        source: AudioSource,
        transientGrid: BeatGrid?,
        startFrame: Long,
        /** Review 2026-11-11 (i): the row's artist, forwarded to the load so the deck strip
         *  keeps the artist after an audition (the manual `onTrackTap` path's precedent). */
        artist: String? = null,
    ): AuditionOutcome {
        val deck = decks[deckId] ?: return AuditionOutcome.Refused(AuditionOutcome.Refused.Reason.LOAD_FAILED)
        if (isTrackAnchoringMixCycle(trackId) || mixCycleEngine?.inFlightCandidateTrackId != null) {
            return AuditionOutcome.Refused(AuditionOutcome.Refused.Reason.ARMED_IN_FLIGHT)
        }
        if (!deck.canLoad(source)) {
            return AuditionOutcome.Refused(AuditionOutcome.Refused.Reason.UNDECODABLE)
        }
        // Story 8.7 (the 2026-12-03 owner ruling): remember whether the audition is about to
        // interrupt a live cycle. The load inside [loadTrack] calls [interruptArmedTransition]
        // unconditionally (user wins, AD-4), which cancels the cycle and releases the HELD
        // candidate; without the re-arm flag nothing would ever re-request a cycle and the set
        // would stop in dead air. Only an armed cycle sets it: the press-time guard above already
        // refuses every in-flight commit walk ([mixCycleEngine]?.inFlightCandidateTrackId != null),
        // so that state can never reach this snapshot — a merely-playing audition (the NeedsConfirm
        // path with nothing armed) stays byte-identical.
        val reArmLoopAfterLoad = lastArmedCommit != null
        // Review 2026-11-11 (d): the audition's outcome machinery. `loadLanded` ALWAYS completes
        // (finally), carrying the honest seek/start outcome; `cancelled` is set by the deadline
        // path BEFORE it returns LOAD_FAILED, so a post-timeout landing cannot fire a ghost
        // audition (a landed-but-cancelled audition leaves the deck loaded-STOPPED — safe and
        // honest). The load identity never races a stale error here: this is a FRESH load's
        // landing (the seek reads the deck's own post-load `lastError`, not the status message).
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        val loadLanded = kotlinx.coroutines.CompletableDeferred<Boolean>()
        loadTrack(
            deckId = deckId,
            trackId = trackId,
            title = title,
            source = source,
            artist = artist,
            startWhenLoaded = false,
            isAudition = true,
            reArmLoopAfterLoad = reArmLoopAfterLoad,
            transientGrid = transientGrid,
        ) {
            var started = false
            try {
                if (!cancelled.get()) {
                    seekDeckToFrame(deckId, startFrame)
                    // Review 2026-11-11 (c): the seek can silently fail — `Deck.seekTo` catches a
                    // decoder failure, sets `lastError`, and returns normally. Dispatch the error,
                    // never start the deck; the outcome below reports the failure honestly.
                    val seekError = decks[deckId]?.lastError
                    if (seekError == null) {
                        startHeldDeck(deckId)
                        started = true
                    } else {
                        store.dispatch(Command.DeckMessage(deckId, seekError))
                    }
                }
            } finally {
                loadLanded.complete(started)
            }
        }
        val deadlineMs = System.currentTimeMillis() + AUDITION_LOAD_WAIT_MS
        while (!loadLanded.isCompleted) {
            if (System.currentTimeMillis() >= deadlineMs) {
                // Review (d): cancel BEFORE returning so a late landing cannot seek/start.
                cancelled.set(true)
                return AuditionOutcome.Refused(AuditionOutcome.Refused.Reason.LOAD_FAILED)
            }
            delay(AUDITION_LOAD_POLL_MS)
        }
        // The deferred has completed: await returns its already-set value without suspending.
        return if (loadLanded.await()) {
            AuditionOutcome.Started
        } else {
            AuditionOutcome.Refused(AuditionOutcome.Refused.Reason.LOAD_FAILED)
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
            // Story 5.13 (AC-7): a paused deck must never carry a stale jog bend that would resume
            // on unpause — revoke the committed bend and clear its ledger here.
            revokeJogBend(deckId)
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

    /**
     * Ports `App.kt#onStopDeck`'s exact pre-Story-2.5 logic. Reworked to Pause-resumable
     * semantics by Story 3.12 (AC-3, AD-17): the on-screen Stop, the media-notification Stop, and
     * the Android Auto Stop all drive this identical command path, and it now acts exactly like
     * [onPlayPause]'s own pause branch — it never tears the deck down. The decode-ahead ring,
     * `positionFrames`, resolved `bpm`/`beatGrid`, and `nowPlayingTrackId` are all retained; the
     * deck stays fully restorable. Genuine teardown (decoder close, position reset, now-playing
     * identity cleared) survives only via a fresh [onTrackTap] load or [onResetDecks].
     */
    fun onStop(deckId: DeckId) {
        val deck = decks[deckId] ?: return
        // Story 3.4 Task 6 / Story 3.12: a user stop interrupts any armed transition exactly like
        // Pause does (AD-4 user wins) — interruptArmedTransition also releases any HELD candidate
        // on either deck to a genuine STOPPED (its own KDoc), keeping 3-11's envelope-abort
        // ordering intact (AC-5: no gain-pop regression).
        interruptArmedTransition()
        // Story 8.7 review round 2 (F1-audibility): stopping the deck that hosts an AUDITION PROBE
        // ends the probe and hands the freed deck back to the set — the probe is not a set member,
        // so "stop" here is a genuine teardown (not Story 3.12's stop-as-pause), and the loop
        // resumes from the still-playing reference deck.
        if (auditionProbeReArmDeck == deckId) {
            auditionProbeReArmDeck = null
            completeStopDeckCore(deckId)
            val referenceDeckId = deckId.other()
            if (store.state.value.autoDjEngaged &&
                store.state.value.decks[referenceDeckId]?.transportState == DeckTransportState.PLAYING
            ) {
                maybeContinueAutoDjLoop(nextPlayingDeckId = referenceDeckId, nextFreedDeckId = deckId)
            }
            return
        }
        if (deck.transportState == DeckTransportState.PLAYING) {
            deck.pause()
            audioEnginePort.setDecodedSourcePaused(deckId, true)
            store.dispatch(Command.DeckPaused(deckId))
            // Story 5.13 (AC-7): stop-as-pause likewise revokes the committed jog bend + ledger.
            revokeJogBend(deckId)
        }
        // Story 3.5 (FR-4.1/AC-3): if both decks are now not-playing and auto-DJ is engaged,
        // disengage it. The dispatch above is synchronous, so the state is already updated.
        disengageAutoDjIfBothStopped()
    }

    /**
     * Story 5.11 (PRD FR-2.6, UX `start-stop-button`, AC-1): the per-deck START/STOP toggle the
     * control-mode gate shows when `autoDjEngaged == false`. One label, two jobs — a PLAYING
     * deck gets STOPped (Story 3.12 stop-as-pause: resumable, now-playing identity retained),
     * anything else gets [onPlayPause]'s start path (PAUSED -> resume, STOPPED-but-loaded ->
     * play, nothing loaded -> the AC-6 safe no-op; the UI disables the button with no track
     * loaded anyway, AC-1). Deliberately a Controller-level delegation of the two existing engine
     * paths — there is NO reducer-only toggle command for START/STOP (the story's Dev Notes
     * reject one), so every per-deck tap stays an ordinary pause/play and auto-DJ disengagement
     * runs exactly as [onStop]/[onPlayPause] already define it.
     */
    fun onStartStop(deckId: DeckId) {
        val current = store.state.value.decks[deckId] ?: return
        if (current.transportState == DeckTransportState.PLAYING) {
            onStop(deckId)
        } else {
            onPlayPause(deckId)
        }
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
        // Story 7.4 (AD-30/AD-32): stop is a decode-source discontinuity AND the end of any committed
        // blend for this deck - withdraw the program entry before the clear bumps the generation.
        audioEnginePort.cancelBlendProgram(deckId)
        audioEnginePort.clearDecodedTrackSource(deckId)
        store.dispatch(Command.DeckStopped(deckId))
        // Story 5.13 (AC-7): a torn-down deck carries no jog bend — revoke it + its ledger.
        revokeJogBend(deckId)
        // Story 3.2: publish AFTER the DeckStopped dispatch so the publisher observes the
        // cleared now-playing identity and revokes this deck's schedule (deck-scoped - the
        // other deck's committed schedule is untouched).
        publishScheduleIfDue(deckId)
        // Story 3.5 (FR-4.1/AC-3): if both decks are now not-playing and auto-DJ is engaged,
        // disengage it — the user explicitly stopped the set. Runs inside the same coroutine
        // that dispatched DeckStopped, so the state is already updated.
        disengageAutoDjIfBothStopped()
    }

    /**
     * Story 2.27: one-touch "Reset Decks" — stops BOTH decks and clears every per-deck control
     * back to its fresh default. The reducer's [Command.ResetDecks] rewrites [MixerState]; this
     * side owns the actual deck teardown and render-graph cleanup that pure state can't.
     *
     * User action wins over automation (AD-4): any in-flight mix cycle / pending grace pick is
     * interrupted and every committed envelope revoked up front, so an orphaned ramp can never
     * keep fading against a mix that a reset just wiped.
     *
     * Ordering mirrors [onStop]: cancels each deck's load job (and therefore its structured-child
     * analysis job) and every per-deck resume timer (EQ/tempo/phase/gain — a reset is a hard
     * hand-back of each control, so no stale resume may fire later and re-engage a glow or flag),
     * drops any stale true-envelope record, then the blocking [Deck.stop] +
     * `clearDecodedTrackSource` land on the controller scope (a reset empties both decks — no
     * decoded track survives), and finally ONE [Command.ResetDecks] dispatch applies the reset
     * atomically. Both decks' committed schedules are republished away afterwards (their
     * now-playing identity is null after the dispatch, so the publisher revokes them), and —
     * review patch 2026-09-15 — the recentered crossfader and both decks' flat EQ coefficients are
     * republished to the render snapshot too, so the render side never keeps mixing through stale
     * values a reset just wiped from state (AD-3).
     *
     * The reducer deterministically disengages [MixerState.autoDjEngaged] as part of the reset
     * (review decision 2026-09-15): [interruptArmedTransition] below releases any HELD deck
     * asynchronously via [completeStopDeckCore], whose tail may dispatch a trailing
     * [Command.AutoDjEngagedChanged] — every ordering must converge to the same disengaged end
     * state, so the reducer (not this side) owns the change. This side still never calls
     * [disengageAutoDjIfBothStopped] and never dispatches per-deck [Command.DeckStopped]: a reset
     * is a single atomic global transition, not two sequential stops — it is "the set was wiped",
     * not "the user stopped the set".
     */
    fun onResetDecks() {
        if (resetInFlight) return // reentrancy guard (double-tap, AC-4 always-enabled) — see the field's comment
        resetInFlight = true
        auditionProbeReArmDeck = null
        interruptArmedTransition()
        decks.keys.forEach { deckId ->
            loadJobs[deckId]?.cancel()
            cancelEqResumeJobs(deckId)
            cancelTempoResumeJobs(deckId)
            cancelPhaseResumeJobs(deckId)
            cancelGainResumeJobs(deckId)
            automationEnvelopes.remove(deckId)
            // Story 5.13 (AC-7): a reset is a hard hand-back — drop every deck's jog-bend ledger
            // under [publishLock] (review patch, 5.13: shares the ledger with the command-thread
            // commit and the PHASE-resume revoke).
            synchronized(publishLock) { jogBendLedger.remove(deckId) }
        }
        scope.launch {
            try {
                decks.keys.forEach { deckId -> decks[deckId]?.stop() }
                decks.keys.forEach { deckId -> audioEnginePort.clearDecodedTrackSource(deckId) }
                store.dispatch(Command.ResetDecks)
                publishMixerLevels()
                decks.keys.forEach { deckId -> publishEqCoefficients(deckId) }
                decks.keys.forEach { deckId -> publishJogBend(deckId, null) }
                decks.keys.forEach { deckId -> publishScheduleIfDue(deckId) }
            } finally {
                resetInFlight = false
            }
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
     * True when any deck's transport state is LIVE — PLAYING (a set is audibly underway) or HELD
     * (an armed pre-roll for an in-flight mix, freeze-hardening 2026-09-26). Used by
     * [disengageAutoDjIfBothStopped] and the engagement entry points to mark "this engagement has
     * begun a set" ([autoDjSetHasStarted]).
     */
    private fun anyDeckLiveNow(): Boolean = decks.keys.any { deckId ->
        val t = store.state.value.decks[deckId]?.transportState
        // Freeze-hardening 2026-09-26 (dead-stop after cycle 2, live run): a HELD deck is an
        // armed pre-roll for an in-flight mix — an outgoing deck reaching natural end-of-stream
        // while the incoming deck is still HELD is a NORMAL mid-transition moment, not a user
        // stop. Counting HELD as "stopped" here silently disengaged auto-DJ and killed the loop
        // (the next pick never fired, track 5 never loaded, dead air). Only a deck that is neither
        // PLAYING nor HELD is "stopped"; a HELD deck keeps the loop engaged until its cycle
        // completes the handoff.
        t == DeckTransportState.PLAYING || t == DeckTransportState.HELD
    }

    /**
     * Story 3.5 (FR-4.1/AC-3): if all decks are not-playing and auto-DJ is engaged, disengage
     * it — the user explicitly stopped/paused the set, or the set ran to its natural end. Called
     * from [completeStopDeckCore] (inside its coroutine, after the DeckStopped dispatch), from
     * [onPlayPause] (synchronous, after the play/pause dispatch), and from the transport-sync
     * loop's sweep (the only observer of a natural end-of-stream that sits on no stop command).
     * NOT called from the auto-DJ loop's own completion path — when the transition completes
     * normally, the incoming deck is still playing so the check is a no-op, and the loop continues.
     *
     * User requirement 2026-10-11 (the toggle flash): a deck live this tick marks the engagement
     * as a started set ([autoDjSetHasStarted]) and returns — the sweep must NEVER disengage while
     * anything is live. When NO deck is live, disengage ONLY if a set actually ran during this
     * engagement: "engaged with both decks stopped and nothing loaded" is AC-3's documented
     * load-a-track-to-start state and a fresh toggle (or a restored engaged session with both
     * decks stopped) must survive every sweep tick, not flash the flag off ~200 ms after engage.
     */
    private fun disengageAutoDjIfBothStopped() {
        if (!store.state.value.autoDjEngaged) return
        // review patch (spec: track-tap-loads-stopped, 2026-10-15): a manual track tap loads the
        // deck STOPPED (Command.DeckTrackLoaded now projects STOPPED) BEFORE its ownership decision
        // runs — that decision is armed from the load's analysis child, which observes the tap's
        // AUTO MIX engagement at that later moment ([handleManualLoadWhileEngaged]). During the
        // load+analysis window both decks can therefore transiently read non-live, and this ~200 ms
        // sweep (autoDjSetHasStarted was true from the deck that was live a moment ago) would
        // disengage AUTO MIX — after which the ownership decision returns at its first line and
        // the user's tap is silently dropped (a deck loaded but never started, loop dead). The
        // spec's always-rule is that a tap while engaged must never disengage: suppress the sweep
        // for the whole window. The analysis child is structured under this load job, so the job
        // stays active until analysis resolves — the guard covers exactly the load→decision span.
        if (loadJobs.values.any { it.isActive }) return
        if (anyDeckLiveNow()) {
            autoDjSetHasStarted = true
            return
        }
        if (!autoDjSetHasStarted) return
        auditionProbeReArmDeck = null
        store.dispatch(Command.AutoDjEngagedChanged(false))
    }

    /**
     * Story 8.7 review round 2 (F1-audibility), round 3 (F-D): the "probe ended" edge for an
     * audition probe whose interrupted cycle must resume. Runs on the transport-sync cadence right
     * after [sweepNaturalEndOfStream], so it fires only once the deck is genuinely at natural EOS
     * AND the audible tail has drained ([NaturalEndOfStreamTracker.cleared]). It then restores the
     * set through [resumeSetFromAuditionInterrupt] — the same [requestMixCycle] fresh-pick seam the
     * loop uses on completion — against the still-playing reference deck. Owner-stop and re-load
     * ends are handled on their own entry points ([onStop], [loadTrack]).
     */
    private fun maybeResumeAfterAuditionProbe(deckId: DeckId, deck: Deck) {
        if (auditionProbeReArmDeck != deckId) return
        if (!store.state.value.autoDjEngaged) {
            auditionProbeReArmDeck = null
            return
        }
        if (!deck.isAtEndOfStream) return
        if (naturalEosTrackers[deckId]?.cleared != true) return
        val reference = store.state.value.decks[deckId.other()]
        if (reference?.transportState != DeckTransportState.PLAYING) return
        auditionProbeReArmDeck = null
        resumeSetFromAuditionInterrupt(deckId)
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
        // Story 7_4 CAP-2: the same atomic takeover step as [onGainChanged] — per-BAND: the user's
        // fresh band value and its mask flip cannot be split by a racing per-tick readback dispatch.
        synchronized(publishLock) {
            store.dispatch(Command.DeckEqChanged(deckId, band, value, isUserInitiated = true))
            // Story 2.19: publish this deck's recomputed 3-band coefficients to the audio engine —
            // previously this only ever reached the reducer/UI, never the render side.
            publishEqCoefficients(deckId)
            // Story 7.4 (AD-34): the taken band is masked in the committed blend's ownership mask, so
            // the render side evaluates these authoritative coefficients instead of the program's curve.
            ownBlendControl(deckId, BlendControl.forBand(band))
        }
        val key = deckId to band
        eqResumeJobs[key]?.cancel()
        eqResumeJobs[key] = scope.launch {
            delay(automationResumeDelayMs)
            // review, code review 2026-09-15: cooperative checkpoint — a reset/stop that cancels
            // a timer already past its delay must not let this dispatch re-light the flag.
            coroutineContext.ensureActive()
            resumeEqAutomation(deckId, band)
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
     * Story 2.30 (request 12): manual click-to-sync. A thin dispatch — the reducer owns the
     * entire lockedTempo computation and the no-op guards (target-is-playing / missing BPM), so
     * there is no state to duplicate here (unlike [onResetDecks], there is no controller-side
     * teardown to perform: syncing a tempo touches no decoded source, no armed transition, no
     * resume timer).
     */
    fun onSyncToPlaying(deckId: DeckId) {
        store.dispatch(Command.SyncToPlaying(deckId))
    }

    /**
     * Story 3.5 (FR-4.1, AD-2/AD-4): sets or clears [MixerState.autoDjEngaged]. The UI dispatches
     * `engaged = true` when the user starts a set (the initial mix cycle), and `engaged = false`
     * when the user explicitly stops/pauses both decks. NOT toggled by individual play/pause,
     * EQ/tempo/jog, or skip/force — user input wins per control (AD-4) without cancelling the
     * loop.
     */
    fun onAutoDjEngagedChanged(engaged: Boolean) {
        if (!engaged) auditionProbeReArmDeck = null
        store.dispatch(Command.AutoDjEngagedChanged(engaged))
    }

    /**
     * Story 5.10 (FR-4.1, toolbar AUTO MIX toggle): the single public entry point for the toolbar
     * toggle, independent of track selection and transport. [onAutoDjEngagedChanged] stays a raw
     * projection setter for its existing callers (session restore, reset, exhaustion); this is the
     * user-facing toggle that also manages the in-flight mix cycle.
     *
     * **Disable path (currently engaged).** Drops the flag, and:
     *  - a transition still in its silent pre-roll (committed but NOT yet past its bar boundary —
     *    `armedTransitionBoundaryCrossed == false`) is interrupted via [interruptArmedTransition]:
     *    the HELD candidate is released, both envelopes are revoked, and the freed deck is stopped;
     *  - a transition already windowed (audibly mid-fade, `armedTransitionBoundaryCrossed == true`)
     *    is deliberately LEFT to run to completion — aborting a live blend would cut the mix
     *    (same policy as AD-17's "envelope aborts only at the next bar boundary"). The dropped flag
     *    makes [maybeContinueAutoDjLoop] and [scheduleCycleRetry] no-op when the cycle ends, so no
     *    new cycle starts afterward.
     * The currently playing deck is never touched either way (AC-2).
     *
     * **Enable path (currently disengaged).** Engages the flag and, when exactly one deck is playing
     * with the other genuinely re-armable — STOPPED or loaded-but-PAUSED (decision 2026-10-10: a
     * paused candidate is committed over), no in-flight load on it — immediately re-arms the loop
     * from the current mix position via [requestMixCycle] — NO grace delay ([autoDjPickGraceMs]
     * gates only the first human tap on an idle mixer; every other re-arm point skips it). The most
     * recently used library filter is reused ([lastMixCycleFilter]). With both decks stopped there is
     * nothing to re-arm: the flag engages and the user must load a track to start a set (AC-3). When
     * the freed deck is HELD or both decks are PLAYING, the flag engages but the wait is surfaced —
     * [MixerState.autoDjPendingFreeDeck] flips true so the toggle shows a visible waiting state
     * (decision 2026-10-10: never silent green-toggle-over-dead-air); it clears on the next
     * [requestMixCycle] or on disengage.
     */
    fun onToggleAutoDj() {
        if (store.state.value.autoDjEngaged) {
            val windowed = lastArmedCommit != null && armedTransitionBoundaryCrossed
            if (!windowed) {
                interruptArmedTransition()
            }
            // Story 8.7 review round 2: a disengage drops any pending probe-resume request.
            auditionProbeReArmDeck = null
            store.dispatch(Command.AutoDjEngagedChanged(false))
            // Decision 2026-10-10: disengaging also clears any "waiting for a free deck" pulse.
            store.dispatch(Command.AutoDjWaitingChanged(false))
            return
        }
        store.dispatch(Command.AutoDjEngagedChanged(true))
        // A fresh engagement must not inherit a stale failure streak from a pre-disengagement run
        // (same reset as handleManualLoadWhileEngaged) — the retry budget counts only within one engagement.
        mixCycleFailedAttempts = 0
        // Decision 2026-10-10: a fresh engagement must not inherit a stale "waiting for a free
        // deck" pulse either — the flagged wait belongs to THIS enable only.
        store.dispatch(Command.AutoDjWaitingChanged(false))
        // User requirement 2026-10-11: a fresh engagement starts with a clean "set has not
        // started" slate — with both decks stopped the toggle is the documented AC-3
        // load-a-track-to-start wait and must survive the transport-sync sweep (the flash fix);
        // a deck already live at engage time is a started set immediately (so a near-instant
        // stop still disengages, no 200 ms hole in the guard).
        autoDjSetHasStarted = anyDeckLiveNow()
        val playingDeckId = determinePlayingDeck()
        if (playingDeckId != null) {
            val freedDeckId = playingDeckId.other()
            val freedTransport = store.state.value.decks[freedDeckId]?.transportState
            // Decision 2026-10-10: the freed deck is re-armable while STOPPED OR PAUSED —
            // a loaded-but-PAUSED candidate is committed over, exactly as onTrackTap replaces a
            // paused deck (the engine's gate was widened to match). The in-flight-load guard mirrors
            // handleManualLoadWhileEngaged so an in-flight manual load is never stolen by the commit.
            val canReArm = (freedTransport == DeckTransportState.STOPPED ||
                freedTransport == DeckTransportState.PAUSED) &&
                loadJobs[freedDeckId]?.isActive != true
            if (canReArm) {
                requestMixCycle(
                    activeFilter = lastMixCycleFilter,
                    playingDeckId = playingDeckId,
                    freedDeckId = freedDeckId,
                )
            } else {
                // HELD (rapid off→on during armed/HELD) or both decks PLAYING: still wait — no
                // forced interrupt of an armed transition or a live second deck — but surface the
                // wait instead of silent green-toggle-over-dead-air (decision 2026-10-10: the
                // transient autoDjPendingFreeDeck projection becomes visible on the toggle). Both
                // decks STOPPED keeps the flag false — AC-3's documented "user loads a track to
                // start a set" state is not a wait.
                store.dispatch(Command.AutoDjWaitingChanged(true))
            }
        }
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
            // review patch (spec: track-tap-loads-stopped, 2026-10-15): preserve FR-3.6 "force
            // plays now". A plain tap loads stopped, so route the no-playing fallback by
            // engagement: when AUTO MIX is engaged the ownership path decides exactly as a tap
            // does (nothing playing -> the engine starts the forced track now, preserving
            // "force plays now"); when it is disengaged nothing auto-starts, so load-and-play
            // immediately.
            if (store.state.value.autoDjEngaged) {
                onTrackTap(deckId, track.id, track.title, source, track.artist)
            } else {
                loadTrack(deckId, track.id, track.title, source, track.artist, startWhenLoaded = true)
            }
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
     * Diagnosis fix 2026-09-15 (scan→verify escalation): a resolve() [TrackAnalysisResolver.Resolution.Instant]
     * row whose sidecar lacks the VERIFIED decode length (`decodedTotalFrames == null` — a library
     * analyzed before that column existed, or any cached/tag row that never ran a full-stream
     * decode) is escalated to the decode-ONLY [TrackAnalysisResolver.verifyDecodedLength] pass and
     * the measured length merged into the row. This is the one mechanism that converges a
     * pre-analyzed library onto verified runways (without it the planner keeps trusting the
     * decoder's over-reporting header length for every legacy row, the exact overrun this
     * escalation fixes); it deliberately does NOT re-detect BPM/key — resolve() already resolved
     * those — and it never touches the load path, which stays instant (NFR-3).
     *
     * Returns `false` (a pure no-op — neither callback ever fires) when: a scan is already running
     * ([libraryScanJob] still active — a scan runs to completion, it is not superseded by a second
     * call), no [libraryRepository] is wired, or any deck is currently PLAYING. The last guard
     * backs up the caller-facing "the button is disabled whilst any deck is playing" requirement
     * as a defensive check against any UI/state race — the primary enforcement is the UI disabling
     * the button itself. It also makes the scan's fast [SCAN_VERIFY_PACING_MS] decode safe: no deck
     * can be concurrently playing to starve.
     *
     * [onProgress] fires after each track is checked (whether or not it needed work) with
     * `(tracksProcessed, totalTracks)`. [onComplete] fires exactly once, at the end (or if the
     * scan is cancelled early — see below), with `(tracksAnalyzed, tracksVerified, totalTracks)`,
     * where `tracksAnalyzed` counts only tracks that genuinely needed and completed detection
     * ([TrackAnalysisResolver.Resolution.Detected]) and `tracksVerified` counts resolved tracks
     * for which this scan measured and persisted a fresh verified decode length. Both callbacks
     * fire on whatever thread this scan's own coroutine (`scope`/`Dispatchers.Default`) happens to
     * run on; a caller needing a specific thread (e.g. a UI main-thread hop) must arrange that
     * itself.
     *
     * A running scan is cooperatively cancellable (checks `isActive` between tracks) but this
     * method exposes no cancel entry point itself — cancellation today only happens if the whole
     * controller/its `scope` is torn down. A user-facing "cancel scan" affordance is a reasonable
     * follow-up, deliberately not built here (not requested).
     *
     * Scan pacing: every decode this scan drives uses the scan-only constants
     * ([SCAN_STRUCTURE_PACING_MS], [SCAN_VERIFY_PACING_MS]) instead of the live-safe 50 ms analysis
     * pace the on-load/warm-up lanes keep — sound only because no deck is playing, which the entry
     * guard establishes and [anyDeckPlaying] re-checks per track (a scan that hits a now-playing
     * deck stops instead of contending with it).
     */
    fun onScanLibrary(
        onProgress: (tracksProcessed: Int, totalTracks: Int) -> Unit,
        onComplete: (tracksAnalyzed: Int, tracksVerified: Int, totalTracks: Int) -> Unit,
    ): Boolean {
        if (libraryScanJob?.isActive == true) return false
        val libraryRepository = libraryRepository ?: return false
        if (anyDeckPlaying()) return false
        libraryScanJob = scope.launch {
            val tracks = runCatching { libraryRepository.list() }.getOrDefault(emptyList())
            val total = tracks.size
            var analyzedCount = 0
            var verifiedCount = 0
            for ((index, track) in tracks.withIndex()) {
                if (!isActive) break
                // Scan-pacing safety (see SCAN_STRUCTURE_PACING_MS): the fast scan pace is only
                // sound because no deck is playing. The entry guard checked that once; if playback
                // starts mid-scan, stop rather than decode whole tracks at 2 ms pacing underneath a
                // live deck. Progress is durable — completed rows are instant on the next scan, so
                // resuming costs only the re-walk.
                if (anyDeckPlaying()) break
                val source = audioSourceFor(track.uri)
                val resolution = runCatching { trackAnalysisResolver.resolve(track.id, source) }.getOrNull()
                when (resolution) {
                    is TrackAnalysisResolver.Resolution.NeedsDetection -> {
                        val detected = withContext(ANALYSIS_DISPATCHER) {
                            runCatching {
                                trackAnalysisResolver.detectAndPersist(track.id, source, SCAN_STRUCTURE_PACING_MS)
                            }.getOrNull()
                        }
                        // CAP-3: the scan's own detect pass wrote/merged/unwound the row — a
                        // paused deck can still carry this track (the playing guard only gates
                        // PLAYING decks), so drop the memoized total before the next tick
                        // whatever the outcome, exactly like the load child's own detect arm.
                        invalidateVerifiedTotalCache(track.id)
                        if (detected is TrackAnalysisResolver.Resolution.Detected) analyzedCount++
                    }
                    is TrackAnalysisResolver.Resolution.Instant -> {
                        // Scan→verify escalation: resolved but never fully decoded — measure the
                        // TRUE length once and merge it into the row (nothing else changes; the
                        // copy() keeps the resolved bpm/key/grid), so the planner stops trusting
                        // the header-reported length for this track.
                        if (resolution.result.decodedTotalFrames == null) {
                            val verified = withContext(ANALYSIS_DISPATCHER) {
                                runCatching { trackAnalysisResolver.verifyDecodedLength(source, SCAN_VERIFY_PACING_MS) }.getOrNull()
                            }
                            if (verified != null) {
                                runCatching { analysisRepository.saveAnalysis(track.id, resolution.result.copy(decodedTotalFrames = verified)) }
                                verifiedCount++
                                // CAP-3: the row just gained its verified length — adopt it on
                                // the next poll tick even if this track is loaded on a deck.
                                invalidateVerifiedTotalCache(track.id)
                            }
                        }
                        val promoted = if (trackAnalysisResolver.isPromotionEligible(resolution.result) && !isTrackActive(track.id)) {
                            // Story 7.3: one promotion lane — the scan upgrades inactive fallback
                            // grids through the same guarded, deduplicated path as warm-up.
                            promoteTrack(track.id, source, SCAN_STRUCTURE_PACING_MS).let {
                                it == TrackAnalysisResolver.PromotionOutcome.Promoted ||
                                    it == TrackAnalysisResolver.PromotionOutcome.LowConfidence
                            }
                        } else false
                        // No capture (or not promotable): the 7.2 optional maintenance still repairs
                        // grid provenance markers and outro/phrase documents.
                        if (!promoted && resolution.structureRefreshNeeded) {
                            withContext(ANALYSIS_DISPATCHER) {
                                trackAnalysisResolver.refreshStructureIfNeeded(
                                    track.id, source, SCAN_STRUCTURE_PACING_MS,
                                )
                            }
                        }
                    }
                    // Detected (already persisted by this scan) or Failed (this scan checked it,
                    // detection could not complete) — nothing further to escalate.
                    else -> Unit
                }
                onProgress(index + 1, total)
            }
            onComplete(analyzedCount, verifiedCount, total)
        }
        libraryScanJob?.invokeOnCompletion { wakeLibraryWarmUp() }
        return true
    }

    /** The scan's play-state predicate: [onScanLibrary] refuses to start while any deck is PLAYING
     * and stops mid-run if one starts (see [SCAN_STRUCTURE_PACING_MS]). */
    private fun anyDeckPlaying(): Boolean =
        store.state.value.decks.values.any { it.transportState == DeckTransportState.PLAYING }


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
        // This session's fix (user decision "re-anchor in place"): when a mix cycle is genuinely
        // armed and its committed candidate still sits HELD on the freed deck, re-anchor the arm
        // IN PLACE — recomputing the boundary, hold pre-roll, tempo lock, and envelopes at the
        // new tempo — instead of discarding the candidate and revoking the envelopes (which is
        // exactly the audible-gain-jump + orphaned-loop bug reported at 180 BPM). Only when there
        // is nothing to re-anchor does the historical interrupt (revoke + let a fresh cycle replan)
        // apply — the user explicitly changed tempo, so a stale plan never survives (AD-4 user-wins).
        reAnchorOrInterruptArmedTransition()
        tempoResumeJobs[deckId]?.cancel()
        tempoResumeJobs[deckId] = scope.launch {
            delay(automationResumeDelayMs)
            coroutineContext.ensureActive() // review, code review 2026-09-15: no post-reset stale dispatch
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
        // Story 5.13 (AD-25): make the nudge audible — commit a consumer-side rate-bend on the
        // render snapshot. Purely additive to the pre-5.13 control path: the DeckJogNudged dispatch
        // above and the PHASE resume timer below are unchanged (AC-2/AC-8), so an active BPM-lock /
        // tempo automation is never aborted.
        commitJogBend(deckId, delta)
        phaseResumeJobs[deckId]?.cancel()
        phaseResumeJobs[deckId] = scope.launch {
            delay(automationResumeDelayMs)
            coroutineContext.ensureActive() // review, code review 2026-09-15: no post-reset stale dispatch
            store.dispatch(Command.PhaseAutomationResumed(deckId))
            // Story 5.13 (AC-6/AC-7): the PHASE engagement window has closed — reset the ledger to
            // zero and revoke the (by-now inactive) bend entry. The bend's ~one-beat window is long
            // past by this 3s mark, so the render side is already at identity; this just reclaims
            // the map slot and re-arms the ±1-beat clamp for the next nudge burst.
            revokeJogBend(deckId)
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
        val current = store.state.value.decks[deckId] ?: return
        if (current.nowPlayingTrackId == null) return
        if (current.transportState != DeckTransportState.PLAYING && current.transportState != DeckTransportState.PAUSED) return
        seekDeckToFrame(deckId, targetFrame)
    }

    /**
     * Story 5.11: the shared seek core — the actual reposition used by [onSeekRequested] (after
     * its held-deck/now-playing guards) AND by the CUE press/release paths.
     * [Deck.seekTo] stops the decode-ahead thread, calls [AudioEnginePort.seekResetDeckPosition]
     * to flush the ring and reset the render-side audible position (WITHOUT disengaging the
     * decoded source — the deck keeps playing/paused through the reposition), repositions the
     * underlying decoder, and resumes the decode-ahead thread if the deck was playing.
     * [Command.DeckSeekRequested] is dispatched for the command-pipeline record (AD-3); the real
     * position update the UI reads arrives on the next `DeckTransportSynced` tick.
     * Republishes the deck's committed schedule so in-flight bar/phase math self-corrects against
     * the newly-reset audible position (same "fix 3" reasoning as [onSeekRequested]'s KDoc —
     * nothing is cancelled or re-picked).
     */
    private fun seekDeckToFrame(deckId: DeckId, targetFrame: Long) {
        val deck = decks[deckId] ?: return
        val current = store.state.value.decks[deckId] ?: return
        if (current.nowPlayingTrackId == null) return
        val tempo = current.tempo.takeIf { it > 0f } ?: 1f
        deck.seekTo(targetFrame) { clampedSourceFrame ->
            val audibleTargetFrame = Math.round(clampedSourceFrame / tempo.toDouble())
            audioEnginePort.seekResetDeckPosition(deckId, audibleTargetFrame)
        }
        store.dispatch(Command.DeckSeekRequested(deckId, targetFrame))
        // The audible position just jumped - re-anchor this deck's committed schedule onto the
        // new position, same as onTempoChanged's post-change republish. Deliberately does NOT
        // interrupt any armed transition (see onSeekRequested's fix-3 KDoc) - the existing
        // candidate/plan stays intact and self-corrects against the newly-reset audible position.
        publishScheduleIfDue(deckId)
        // Review patch (2026-11-07, AD-35 stale-clear): the seek bumps this deck's source
        // generation AND repositions it, so the ACTIVE blend's committed window no longer
        // describes this deck (the engine generation-fences its program entry). The committed
        // marker projection must not outlive the event - UI-side only the trackId check exists,
        // so without this the strip would keep asserting "committed mix window shown" for a
        // blend the render side has dropped. Deeper program teardown/re-arm policy on seek is
        // 7.4-owned and deliberately untouched (deferred-work entry).
        if (activeBlendProgram?.programFor(deckId) != null) {
            _blendTimingMarkers.value = emptyMap()
        }
    }

    /**
     * Story 5.11 (PRD FR-2.6, UX `cue-button`, AC-2/AC-5/AC-6): the standard CDJ press-and-hold
     * CUE. A press makes the deck audibly play FROM the cue point ([DeckState.cuePointFrames] —
     * `0` = track start for every deck this story, a user-settable cue being explicitly out of
     * scope, AC-2) and stays playing for as long as the user holds the button; it lights the
     * button's engaged visual via [Command.DeckCueHeldChanged] (the pure projection the reducer
     * handles, AD-3). A release ([onCueReleased]) returns playback to the cue point and pauses
     * (Story 3.12 stop-as-pause — the UX copy's "stops", resumable).
     *
     * Exactly like every other per-deck control, CUE is user-input-only (AD-4): it never moves
     * tempo/BPM, never mutates any [ControlId] automation flag, and — deck-scoped commands plus a
     * deck-scoped seek — never touches the OTHER deck. A no-op when nothing is loaded (the UI
     * disables the button in that case anyway, AC-1).
     */
    fun onCuePressed(deckId: DeckId) {
        val current = store.state.value.decks[deckId] ?: return
        if (current.nowPlayingTrackId == null) return
        // Ensure the deck is audibly playing BEFORE the seek so the seek's audible re-anchor is
        // meaningful and the deck actually sounds from the cue point. onPlayPause is a safe no-op
        // for a genuinely empty deck and otherwise advances PAUSED->PLAYING / STOPPED-but-loaded
        // ->PLAYING; a PLAYING deck is left alone. onPlayPause also interrupts any armed
        // transition (AD-4 user wins) — the cue took back the user's hands.
        if (current.transportState != DeckTransportState.PLAYING) {
            onPlayPause(deckId)
        }
        seekDeckToFrame(deckId, current.cuePointFrames)
        store.dispatch(Command.DeckCueHeldChanged(deckId, true))
    }

    /**
     * Story 5.11: the release half of the press-and-hold CUE ([onCuePressed]). Returns the deck
     * to the cue point and pauses it there (Story 3.12 stop-as-pause — resumable, now-playing
     * identity and position retained). A PLAYING deck is what every well-formed press-and-hold
     * produces on release, but the stop is guarded so a release after an edge-case state (e.g.
     * already paused) never un-pauses or wrongly disengages auto-DJ.
     */
    fun onCueReleased(deckId: DeckId) {
        val current = store.state.value.decks[deckId] ?: return
        if (current.nowPlayingTrackId != null) {
            // Order matters (Story 8-7/R5): pause FIRST, then seek. `Deck.seekTo` only restarts the
            // decode-ahead for a deck that was PLAYING; seeking while still playing lets the
            // just-restarted decode-ahead advance the position BEFORE the pause lands, so the deck
            // can freeze on a non-cue frame (observed 12_288 = 3 chunks under scheduler load).
            // Stop-as-pause keeps the deck loaded and position-retained (Story 3.12), and seeking a
            // PAUSED deck repositions it deterministically — the deck then rests exactly at the cue.
            if (current.transportState == DeckTransportState.PLAYING) {
                onStop(deckId)
            }
            seekDeckToFrame(deckId, current.cuePointFrames)
        }
        // Review patch 2026-10-10 (P-2): the held flag must clear even when nothing is loaded
        // anymore — a track that reached natural end-of-stream (or was stopped) mid-hold strands
        // `cueHeld = true` with nothing else clearing it. The press→hold→release contract is the
        // invariant: release ALWAYS dispatches the clear (the DeckStopped reducer branch clears
        // `cueHeld` too, belt-and-suspenders for stop-without-release).
        store.dispatch(Command.DeckCueHeldChanged(deckId, false))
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
        // Story 7_4 CAP-2: the user's fresh value and its mask flip are ONE atomic step under the
        // per-tick readback's lock — otherwise a readback dispatch racing between this dispatch
        // and [ownBlendControl] would overwrite the fresh value with an evaluated curve value and
        // re-light the flag (a stray per-band write, exactly what AD-34's per-control/per-band
        // takeover wins must never allow).
        synchronized(publishLock) {
            store.dispatch(Command.DeckGainChanged(deckId, value, isUserInitiated = true))
            publishHoldEnvelope(deckId, value)
            // Story 7.4 (AD-34): a user drag during a committed blend is represented as an ownership
            // mask flip on the SAME revision — the render side then evaluates this hold instead of the
            // program's curve, and never a product of the two.
            ownBlendControl(deckId, BlendControl.GAIN)
        }
        gainResumeJobs[deckId]?.cancel()
        gainResumeJobs[deckId] = scope.launch {
            delay(automationResumeDelayMs)
            coroutineContext.ensureActive() // review, code review 2026-09-15: no post-reset stale resume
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
        coroutineContext.ensureActive() // review, code review 2026-09-15: defense-in-depth for the post-delay entry
        // Story 7.4 (AD-34): a deck inside a committed blend program rejoins the PROGRAM's curve,
        // not the UI mirror in [automationEnvelopes] (which only ever carries the arm-time phase).
        val programmed = activeBlendProgram?.programFor(deckId)
        if (programmed != null) {
            resumeGainAutomationOntoBlendProgram(deckId, programmed)
            return
        }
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
     * Story 7.4 (AD-34): the AD-4 three-second hand-back for a deck whose gain the user took over
     * inside a committed blend.
     *
     * The endpoint is read from the **committed program's own curve** at the resume window's end
     * frame — the "original still-future endpoint" AD-34 requires — never from a re-planned phase,
     * never a wall-clock extrapolation, and never a mirrored state position. The sequence:
     * 1. publish a resume ramp (the deck's gain channel is masked, so the render side is reading
     *    exactly this envelope) from the value the user left it at to the curve's value at `end`;
     * 2. glide the state value in stepwise user-initiated dispatches (the same fader-follows-ramp
     *    discipline as the legacy hand-back, so the glow does not claim automation mid-climb);
     * 3. at `end`, land on the curve's value for the frame actually reached (no step if the tick
     *    overshot), then clear the mask — from that frame the render side evaluates the curve again
     *    with no phase snap and no premature handoff.
     *
     * A completion/interrupt that withdraws the program aborts the hand-back instead of publishing
     * over whatever replaced it (the same liveness fence the legacy path applies).
     */
    private suspend fun resumeGainAutomationOntoBlendProgram(deckId: DeckId, deckProgram: DeckBlendProgram) {
        val revision = activeBlendProgram?.revision ?: return
        if (!blendProgramActiveAt(deckId, revision)) return
        val held = store.state.value.decks[deckId]?.gain?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f
        val start = audioEnginePort.audiblePositionFrames(deckId).coerceAtLeast(0L)
        val end = start + GAIN_RESUME_RAMP_FRAMES
        val target = deckProgram.gain.gainAt(end).coerceIn(0f, 1f)
        publishEnvelopeChangeAndRecord(deckId, GainRamp(start, end, held, target), record = false) {
            blendProgramActiveAt(deckId, revision)
        }
        if (!blendProgramActiveAt(deckId, revision)) return
        glideGainValue(deckId, held, target)
        awaitAudibleBoundary(deckId, end)
        if (!blendProgramActiveAt(deckId, revision)) return
        val landing = audioEnginePort.audiblePositionFrames(deckId).coerceAtLeast(end)
        val landingGain = deckProgram.gain.gainAt(landing).coerceIn(0f, 1f)
        if (landingGain != target) {
            // Bounded one-frame correction: the tick can overshoot `end`, and the curve is moving.
            publishEnvelopeChangeAndRecord(deckId, GainRamp(landing, landing + 1L, target, landingGain), record = false) {
                blendProgramActiveAt(deckId, revision)
            }
            if (!blendProgramActiveAt(deckId, revision)) return
        }
        // Story 7_4 CAP-2 (review 2026-11-09): releasing the mask re-engages the flag while the
        // mirror is still null (the user's hold cleared it) — the engaged UI reads the MIRROR and
        // would fail closed to identity (1.00) for up to one observation tick in the middle of a
        // fade, then pop. Land the committed curve's value into the readback mirror right here, so
        // the engaged surface never shows an envelope the render is not running.
        store.dispatch(Command.DeckGainEnvelopeChanged(deckId, GainRamp(0L, 1L, landingGain, landingGain)))
        releaseBlendControl(deckId, BlendControl.GAIN)
        store.dispatch(Command.GainAutomationResumed(deckId))
    }

    /**
     * Story 7.4 (AD-34): the AD-4 hand-back for one EQ band the user took over inside a committed
     * blend. With no program (or no committed curve for the band) this is exactly the pre-7.4
     * behaviour: just re-engage the flag. Inside a blend the band's authoritative value glides onto
     * the committed curve's value at the resume window's end, and only then is the mask released —
     * so the band rejoins the remaining curve instead of snapping onto it.
     */
    private suspend fun resumeEqAutomation(deckId: DeckId, band: EqBand) {
        val program = activeBlendProgram
        val curve = program?.programFor(deckId)?.eq?.get(band)
        if (program == null || curve == null) {
            if (program != null) {
                // CAP-2 live-session fix (2026-11-09): an UNDRIVEN band inside a committed blend
                // (e.g. an eased crossfade's bass/mid/treble - the eased programs commit no EQ
                // curves) has NO committed curve to glide back onto - the user's value is simply
                // authoritative for it. The honest hand-back is to RELEASE the ownership mask and
                // NOT re-light the flag: re-engaging "band, automation engaged" with no committed
                // curve lit the automation-glow on a control nothing drives (observed live: every
                // easing-program takeover in the 40-minute session never handed back, because this
                // branch skipped the release entirely). Outside a blend the pre-CAP-2 convention
                // (the resume re-lights the flag) stays pinned by the 2-7/2-26-era tests - a
                // state-lifecycle renegotiation is its own story.
                releaseBlendControl(deckId, BlendControl.forBand(band))
                return
            }
            store.dispatch(Command.EqAutomationResumed(deckId, band))
            return
        }
        val revision = program.revision
        val from = store.state.value.decks[deckId]?.eq?.valueFor(band)?.coerceIn(0f, 1f) ?: 0.5f
        val start = audioEnginePort.audiblePositionFrames(deckId).coerceAtLeast(0L)
        val target = curve.valueAt(start + EQ_RESUME_RAMP_FRAMES).coerceIn(0f, 1f)
        val steps = EQ_GLIDE_STEPS
        for (step in 1..steps) {
            coroutineContext.ensureActive()
            if (!blendProgramActiveAt(deckId, revision)) return
            val t = step.toFloat() / steps.toFloat()
            glideEqBandValue(deckId, band, from + t * (target - from))
            if (step < steps) delay(EQ_GLIDE_STEP_DELAY_MS)
        }
        if (!blendProgramActiveAt(deckId, revision)) return
        // Land on the committed curve's value for the frame actually reached, then release the mask:
        // the render side resumes the curve at that same value (its knot is <= one knot-spacing away).
        val landing = audioEnginePort.audiblePositionFrames(deckId)
        glideEqBandValue(deckId, band, curve.valueAt(landing).coerceIn(0f, 1f))
        releaseBlendControl(deckId, BlendControl.forBand(band))
        store.dispatch(Command.EqAutomationResumed(deckId, band))
    }

    /** Dispatches one hand-back EQ step as a USER-initiated move (the glow stays off until the
     *  resume lands, mirroring [glideGainValue]) and republishes the band's coefficients. */
    private fun glideEqBandValue(deckId: DeckId, band: EqBand, value: Float) {
        store.dispatch(Command.DeckEqChanged(deckId, band, value.coerceIn(0f, 1f), isUserInitiated = true))
        publishEqCoefficients(deckId)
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
     *
     * **Story 3.11 (conditional interrupt — the auto-mix-rearm fix):** the entry-time interrupt
     * above is no longer unconditional — it is a genuine three-way guard against
     * [armedTransitionBoundaryCrossed]/[lastArmedCommit]:
     * 1. Nothing currently armed ([lastArmedCommit] `== null`) — proceed straight to picking;
     *    there is nothing to interrupt. This is the ordinary case for every caller, including the
     *    auto-DJ loop's own natural continuation ([maybeContinueAutoDjLoop], which only ever
     *    fires strictly AFTER a transition has fully completed and cleared this exact field).
     * 2. Something committed but still pre-boundary (silent, not yet windowed) — superseded via
     *    [interruptArmedTransition]; nothing audible has changed yet, so swapping the pick is
     *    always safe.
     * 3. Something committed AND already past its boundary (genuinely mid-fade, "windowed") —
     *    this function returns immediately without picking or interrupting anything. User entry
     *    points ([onSkip]/[onForceTrack]) already called [interruptArmedTransition] themselves,
     *    unconditionally, before ever reaching this function — by the time they get here,
     *    [lastArmedCommit] is already `null` and case 1 applies (AD-4 user-wins is fully
     *    preserved). Case 3 is therefore reached ONLY by a stray/racing continuation call arriving
     *    while a real fade is still genuinely live — a scenario this story's root-cause analysis
     *    found could otherwise fire a spurious [interruptArmedTransition] with no user action,
     *    bumping [armedGeneration] and revoking a still-live envelope out from under an active
     *    fade. The completion hook of that still-live fade will call [maybeContinueAutoDjLoop]
     *    itself, exactly once, when it genuinely finishes — this no-op prevents a duplicate.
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
        val engine = mixCycleEngine ?: run {
            logObs("MIX CYCLE: requestMixCycle dropped — mix cycle engine is not initialized")
            return
        }
        // Story 5.10 review (decision 2026-10-10): any cycle request IS a re-arm — clear the
        // transient "waiting for a free deck" projection before the windowed-guard below, so the
        // flag never lingers once a cycle has been started (a windowed-drop still means the loop is
        // genuinely running and will re-arm itself on completion).
        store.dispatch(Command.AutoDjWaitingChanged(false))
        // Story 8.7 review round 2: a fresh cycle supersedes any pending "resume after the
        // audition probe ends" request.
        auditionProbeReArmDeck = null
        // Story 3.11: see this function's own KDoc for the full three-way rationale.
        if (lastArmedCommit != null && armedTransitionBoundaryCrossed) {
            logObs("MIX CYCLE: requestMixCycle no-op - an armed transition is already windowed (mid-fade); its own completion will re-arm the next cycle")
            return
        }
        if (lastArmedCommit != null) {
            interruptArmedTransition()
        }
        lastMixCycleFilter = activeFilter // Story 3.5: captured for auto-DJ loop re-trigger
        val playingState = store.state.value.decks[playingDeckId]
        // This session's fix: the picker must score against the ACTUAL audible tempo — the raw
        // analyzed BPM scaled by the user's live tempo slider (e.g. 176 BPM x 1.023 slider ≈ 180
        // audible). The plan/lock formulas keep the RAW value (see [playingBpm] in runCycle/the
        // plan) — the lock at arm time already reads the live deck tempo itself — so a tempo
        // adjustment changes which candidate ranks best without changing what the lock computes.
        val playingEffectiveBpm = playingState?.bpm?.let { bpm ->
            val tempo = playingState.tempo.takeIf { it > 0f } ?: 1f
            if (bpm > 0f) bpm * tempo else bpm
        }
        val job = scope.launch {
            val outcome = try {
                engine.runCycle(
                    sessionId = sessionId,
                    activeFilter = activeFilter,
                    playingDeckId = playingDeckId,
                    freedDeckId = freedDeckId,
                    playingTrackId = playingState?.nowPlayingTrackId,
                    playingBpm = playingState?.bpm,
                    playingEffectiveBpm = playingEffectiveBpm,
                    autoplay = false,
                    onEvent = { event ->
                        when (event) {
                            is MixCycleEvent.Loading -> store.dispatch(Command.DeckMessage(event.deckId, event.message))
                        }
                    },
                    forceTrackId = forceTrackId,
                )
            } catch (e: CancellationException) {
                // Diagnosis fix 2026-09-15 (dead-stop): a cycle job cancelled AFTER launch used to
                // die fully silently — nobody downstream logs it, so a lost successor (rapid
                // superseding user actions) was indistinguishable from a healthy supersede. Log it
                // before rethrowing; a superseder is normal, but a stranded loop must leave a trace.
                logObs("MIX CYCLE: cycle cancelled after launch${e.message?.let { " — $it" }.orEmpty()}")
                throw e
            } catch (e: Exception) {
                // diagnosis fix 2026-09-15 (post-fix live run, 3rd-cycle silent stall): a cycle
                // that dies in the pick/commit pipeline used to vanish here — swallowed into a
                // bare DeckMessage with NO retry and NO log, dead-ending the loop into dead air
                // (the player ran to its true end while the freed deck idled). Log the throw and
                // run the same bounded retry the Refused outcome uses; only a streak of failures
                // disengages.
                logObs("MIX CYCLE: cycle failed in the pick/commit pipeline — ${e::class.simpleName}: ${e.message}")
                store.dispatch(Command.DeckMessage(freedDeckId, Command.MIX_CYCLE_FAILED_MESSAGE))
                scheduleCycleRetry(activeFilter, playingDeckId, freedDeckId)
                return@launch
            }
            when (outcome) {
                is MixCycleOutcome.Committed -> {
                    mixCycleFailedAttempts = 0
                    markTrackActive(outcome.track.id)
                    refreshStructureInBackground(outcome.track.id, audioSourceFor(outcome.track.uri))
                    // User requirement 2026-10-11: a committed pick is irrefutably a started set —
                    // the both-stopped-and-engaged wait state is over the moment a cycle commits.
                    autoDjSetHasStarted = true
                    armCommittedTransition(outcome, playingDeckId, freedDeckId)
                }

                is MixCycleOutcome.Exhausted -> {
                    mixCycleFailedAttempts = 0
                    store.dispatch(Command.DeckMessage(freedDeckId, Command.POOL_EXHAUSTED_MESSAGE))
                    // Story 3.5 review patch 2026-08-27: exhaustion is a terminal condition for
                    // the auto-DJ loop — nothing more can be committed, so the engaged flag must
                    // not stick on. A later "New set" (a re-tap on an idle mixer) re-engages
                    // cleanly through the bootstrap. Dispatching `false` when already `false` is a
                    // harmless no-op projection update, so no guard is needed.
                    store.dispatch(Command.AutoDjEngagedChanged(false))
                }

                is MixCycleOutcome.Refused -> {
                    // Diagnosis fix 2026-09-15: a refusal (e.g. the freed deck was not actually
                    // STOPPED yet at the instant the continuation ran) must NOT end the loop.
                    // Surface the hold message and re-pick after a bounded delay — FR-4.1's "no
                    // dead air" owns the recovery pace.
                    store.dispatch(Command.DeckMessage(freedDeckId, Command.MIX_CYCLE_REFUSED_MESSAGE))
                    scheduleCycleRetry(activeFilter, playingDeckId, freedDeckId)
                }
            }
        }
        mixCycleJob = job
        // Liveness truth (diagnosis fix 2026-09-15): on NORMAL completion/failure the job ref
        // must go away too, not just on interrupt — otherwise the interrupt log's
        // `hadArmedJob = mixCycleJob != null` reports a stale, already-finished job and every
        // post-cycle interrupt over-reports. Identity-checked so a superseding cycle's own
        // completion can never null the successor's reference.
        job.invokeOnCompletion { if (mixCycleJob === job) mixCycleJob = null }
    }

    /**
     * Diagnosis fix 2026-09-15 (post-fix live run, 3rd-cycle silent stall): bounded retry for a
     * mix cycle that refused or threw before committing. Without this, a single such cycle dead-
     * ended the auto-DJ loop forever — nothing re-armed, the playing deck ran to its true end,
     * and the set sat in dead air until user intervention. This schedules ONE more [requestMixCycle]
     * after [MIX_CYCLE_RETRY_DELAY_MS] on the same playing/freed decks (force-track is one-shot and
     * deliberately NOT reused), guarded by the live auto-DJ state so a user stop or a superseding
     * completion/interrupt along the way wins (AD-4). After [MIX_CYCLE_RETRY_MAX_ATTEMPTS]
     * consecutive failures the loop disengages with a log rather than retrying forever (the pool-
     * exhausted surface then applies semantics anyway — nothing is committing).
     */
    private fun scheduleCycleRetry(activeFilter: LibraryFilter, playingDeckId: DeckId, freedDeckId: DeckId) {
        if (!store.state.value.autoDjEngaged) return
        val attempt = mixCycleFailedAttempts + 1
        if (attempt > MIX_CYCLE_RETRY_MAX_ATTEMPTS) {
            logObs(
                "MIX CYCLE: $MIX_CYCLE_RETRY_MAX_ATTEMPTS consecutive failed mix cycles — disengaging auto-DJ (no more retries)",
            )
            store.dispatch(Command.AutoDjEngagedChanged(false))
            return
        }
        mixCycleFailedAttempts = attempt
        logObs("MIX CYCLE: mix cycle failed (attempt $attempt/$MIX_CYCLE_RETRY_MAX_ATTEMPTS) — re-picking in ${MIX_CYCLE_RETRY_DELAY_MS}ms")
        pendingMixCycleRetryJob?.cancel()
        pendingMixCycleRetryJob = scope.launch {
            delay(MIX_CYCLE_RETRY_DELAY_MS)
            // Clear BEFORE asking for a cycle: requestMixCycle calls interruptArmedTransition,
            // which would otherwise cancel this very coroutine (self-cancellation) — same pattern
            // as the grace-pick runner.
            pendingMixCycleRetryJob = null
            if (!store.state.value.autoDjEngaged) return@launch
            if (lastArmedCommit != null) return@launch
            requestMixCycle(
                activeFilter = activeFilter,
                playingDeckId = playingDeckId,
                freedDeckId = freedDeckId,
            )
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
        /** Tempo-change re-anchor (this session's fix): when `false` — the re-anchor ran while the
         *  user currently holds the freed deck's tempo slider (its automation flag already
         *  dropped) — the automatic tempo lock is NOT re-dispatched: the user's manual value stands
         *  and the plan/envelopes recompute around it (AD-4 user-wins). `true` on the first arm and
         *  on re-anchors where automation still owns the freed deck's tempo. */
        relockTempo: Boolean = true,
    ) {
        // Tempo-change re-anchor: remember the exact committed outcome so
        // [reAnchorOrInterruptArmedTransition] can re-run THIS candidate in place instead of
        // discarding it. Cleared on interrupt/completion/degrade (its null-ness tells the
        // re-anchor guard "nothing armed").
        lastArmedCommit = outcome
        markTrackActive(outcome.track.id)
        // Story 3.11: a fresh arm always starts pre-boundary (silent, still supersedable).
        armedTransitionBoundaryCrossed = false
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
                // Story 8.2 (AD-29): the arm-time dispatch resolves the EFFECTIVE grid — the
                // owner calibration when the committed track carries one (trusted, no AD-8
                // wait), else the committed grid byte-identically (OGC FR-13).
                beatGrid = analysis?.let { effectiveGridOf(it) },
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
        if (lockedTempo != null && relockTempo) {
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
        // Story 8.2 (AD-29): the pre-roll (the incoming run-up R) rides the EFFECTIVE grid — the
        // owner calibration when the incoming track carries one, else the committed grid
        // byte-identically (OGC FR-13). Story 8.6: the PLANNER's outgoing reads below ride the
        // Effective Grid too — no committed-grid reader remains.
        var preRollFrames = analysis?.let { effectiveGridOf(it) }
            ?.let { BarPhaseMath.nextBarBoundaries(it, incomingCommittedTempo, fromFrameInclusive = 0L, count = 1).firstOrNull() }
            ?: 0L

        var armed = false
        val generation = armedGeneration // story 3.4 review fix: capture before arming
        try {
            // The PLAYING deck's grid comes from the same single repository lane — never its own
            // sidecar path (AD-9/Story 2.2's contract). Story 8.6 (AD-29/AD-30): the read
            // resolves the EFFECTIVE grid — the owner calibration when the track carries one
            // (trusted, no confidence fallback), else the committed grid byte-identically
            // (OGC FR-13) — closing Story 8.2's documented interim (this was the last
            // committed-grid reader: an owner-calibrated outgoing track used to plan
            // MVP-degraded on the pre-calibration grid while its deck showed the owner grid,
            // and the owner-rebased phrase doc decoded absent).
            val playingAnalysis = runCatching { analysisRepository.loadAnalysis(outcome.plan.playingTrackId) }.getOrNull()
            // The same effectiveGridOf lane, split so the owner grid's presence is observable
            // for the plan record's owner-grid provenance below.
            val playingOwnerGrid = playingAnalysis?.let { ownerGridOf(it) }
            val playingGrid = playingOwnerGrid ?: playingAnalysis?.beatGrid
            // Story 8.6 (AD-30): the cue is a CONTROL-THREAD read at plan time, decoded from
            // the SAME row — no new fetch, no DeckState/MixerState surface, nothing crosses
            // the lock-free boundary. Decode is fail-closed: corrupt/oversized bytes decode to
            // null and the track schedules byte-identically to pre-8.6 (OGC FR-13).
            val ownerCue = playingAnalysis?.let { OwnerCueDoc.decode(it.ownerCueDoc) }
            // Owner-grid provenance for the plan record: set whenever the outgoing row carries
            // owner documents (a decoded calibration or a decoded cue), else null — rows with
            // no owner documents record nothing and stay byte-identical (the AD-28
            // Recorded-clause pattern).
            val ownerGridUsed = if (playingOwnerGrid != null || ownerCue != null) {
                playingOwnerGrid != null
            } else null
            if (playingGrid == null) {
                // Story 3.5 review patch 2026-08-27 (decision 1): the auto-DJ loop lives on
                // through a degrade — play the candidate now, swap the roles, and re-arm the next
                // cycle (see [degradeAndContinueLoop]).
                lastArmedCommit = null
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
            // Diagnosis fix 2026-09-15: never trust the decoder's header-reported totalFrames alone
            // for the transition runway — it can overestimate (the live run's mix-3 planned Wide
            // Awake's crossfade ~43 s past its genuine end). When this track's analysis row carries
            // a VERIFIED decoded length (measured by the analysis lane's own full-stream decode
            // through the same DecodePort the render path uses), that governs instead; single
            // SQLDelight statement, safe on the control thread.
            val verifiedSourceFrames = runCatching {
                analysisRepository.loadAnalysis(outcome.plan.playingTrackId)?.decodedTotalFrames
            }.getOrNull()
            val remainingAudibleFrames = if (tempo > 0f && totalFrames > 0L) {
                TransitionPlanner.remainingAudibleFrames(
                    verifiedSourceFrames = verifiedSourceFrames,
                    metadataSourceFrames = totalFrames,
                    tempo = tempo,
                    audibleNow = audibleNow,
                )
            } else {
                0L
            }
            val pattern = transitionPatternSelector()
            var structureDecision = StructureAwareTransitionPlanner.decide(
                playingGrid = playingGrid,
                playingTempo = tempo,
                playingAudibleNow = audibleNow,
                playingRemainingAudibleFrames = remainingAudibleFrames,
                mixWindowBars = store.state.value.mixWindowBars,
                pattern = pattern,
                structureSignals = StructureAwareTransitionPlanner.StructureSignals(
                    // Story 8.6: decoded against the EFFECTIVE grid — an owner-re-based phrase
                    // document is now lattice-compatible and decodes (the 8.2 interim had it
                    // decode absent against the committed grid).
                    phraseMap = PhraseMapDoc.decode(playingAnalysis?.phraseMapDoc, playingGrid),
                    outroAnatomy = OutroAnatomyDoc.decode(playingAnalysis?.outroAnatomyDoc),
                ),
                // Story 7.5: the computed preRoll IS the incoming run-up R — the distance from the
                // deck's start to its first steady downbeat in the deck's audible space at the
                // committed tempo. The planner owns S = A − R / D = max(W, R) from here on.
                incomingRunUpFrames = preRollFrames,
                // Story 8.6 (AD-30): the Preferred Transition Start — the planner evaluates the
                // cue as the preferred Alignment Point candidate before the default search.
                ownerCue = ownerCue,
            )
            var transitionPlan = structureDecision?.plan
            if (transitionPlan == null) {
                logObs("MIX CYCLE: no viable transition plan for pattern=${pattern.id} (${pattern.displayName}) — degrading to immediate play")
                lastArmedCommit = null
                degradeAndContinueLoop(playingDeckId, freedDeckId, Command.MIX_CYCLE_NO_EXIT_MESSAGE)
                return
            }
            // Mix-patterns: the committed plan's ordered phases (the classic single-phase plan is
            // a one-element list — this block then degenerates to exactly the historical flow).
            // Multi-phase control publication cannot deliver windows shorter than its polling
            // cadence. Nor can a held incoming deck make up pre-roll that is already unavailable.
            // Revalidate immediately before committing: use a single render-evaluated fade for
            // these cases and abandon phase alignment in favor of an audible emergency handoff.
            var immediateIncomingStarted = false
            val freshNow = audioEnginePort.audiblePositionFrames(playingDeckId)
            val shortWindow = transitionPlan.phases.last().outgoing.endFrame - transitionPlan.startBoundaryFrame <
                transitionPollIntervalMs * 48L * 2L
            // Story 7.5: the audible-policy plan carries S = A - R in its OWN start boundary, and
            // the deck starts / goes audibly live exactly at S — there is no separate early-start
            // pre-roll left for the plan to rescue, so the check collapses to "has the audible
            // blend start already passed" (bounded revalidation between decide() and arm; the
            // planner itself guarantees S >= audibleNow at decision time). The prompt rebuild
            // below stays as-is: classic shape, preRoll 0, survival floor.
            val startAlreadyPassed = transitionPlan.startBoundaryFrame < freshNow
            if (structureDecision.record.mode == "prompt" || shortWindow || startAlreadyPassed) {
                val start = maxOf(freshNow, transitionPlan.startBoundaryFrame)
                val end = maxOf(transitionPlan.phases.last().outgoing.endFrame,
                    start + StructureAwareTransitionPlanner.PROMPT_ENVELOPE_FLOOR_FRAMES)
                transitionPlan = TransitionPlan(start, com.ocbpautomixer.core.core.schedule.ClassicCrossfadePattern.buildPhases(start, end - start))
                preRollFrames = 0L
                val startMoved = start != structureDecision.record.startAudibleFrame
                structureDecision = structureDecision.copy(plan = transitionPlan, record = structureDecision.record.copy(
                    startAudibleFrame = start, endAudibleFrame = end,
                    mode = if (startMoved) "prompt" else structureDecision.record.mode,
                    patternId = "classic-crossfade", incomingPreRollFrames = 0L,
                    // Review patch (2026-11-07): provenance is branch-aware. (1) The requested
                    // duration stays what the PLANNER requested (never overwritten with the
                    // executed `end - start` — AD-35 wants requested-vs-actual distinguishable);
                    // the executed length is still `endAudibleFrame - startAudibleFrame`.
                    // (2) Who says "prompt" depends on WHY the rebuild fired: a genuinely passed
                    // deadline reports the prompt outcome + deadline reason; the cadence-floor /
                    // already-prompt paths keep the planner's own outcome and reason.
                    alignmentAudibleFrame = if (startMoved) null else structureDecision.record.alignmentAudibleFrame,
                    selectionOutcome = when {
                        startMoved -> "prompt"
                        else -> structureDecision.record.selectionOutcome
                    },
                    degradeReason = when {
                        startMoved -> "deadline passed before commit: emergency prompt exit"
                        shortWindow -> "window below the per-phase delivery cadence floor: boundary safety rebuild"
                        else -> structureDecision.record.degradeReason
                    }))
            }
            val phases = transitionPlan.phases
            val scheduledPlan = outcome.plan.copy(structureSchedule = structureDecision.record.copy(
                incomingPreRollFrames = preRollFrames,
                // Story 8.6 (AD-30): the owner-grid provenance rides the SAME enrich-the-commitment
                // UPDATE — true on an owner-calibrated outgoing row, false when only a cue is
                // present, null when the row carries no owner documents (byte-identical).
                ownerGridUsed = ownerGridUsed,
            ))
            mixCycleEngine?.recordScheduledPlan(scheduledPlan)
            lastArmedCommit = outcome.copy(plan = scheduledPlan)
            logArmedTransition(pattern, transitionPlan, preRollFrames, playingDeckId, freedDeckId, outcome)
            armed = true
            coroutineContext.ensureActive() // cooperative checkpoints: an interrupted arm never half-commits ramps
            // Story 2.26 review patch: each envelope commit now records its TRUE ramp into
            // [automationEnvelopes] atomically with the render publish (same critical section) —
            // a concurrent gain-resume hand-back can no longer observe a torn publish-without-record
            // and overwrite a freshly armed ramp with its own.
            val armAttemptRevision = blendRevision.get() + 1L // consumed by the arm call below (P14, review 2026-11-07)
            val programRevision = armBlendProgram(transitionPlan, preRollFrames, playingDeckId, freedDeckId)
            if (programRevision >= 0L) {
                // CAP-2 review fix (2026-11-09): cooperative checkpoint IMMEDIATELY after activation.
                // An interrupt that raced the activation would otherwise have the arm's remaining
                // non-suspending tail re-publish the arm-time envelopes AFTER the revoke's clears
                // (the observe loop would then die on its own first-tick ensureActive), resurrecting
                // mirrors that no later tick can clear. The checkpoint makes an interrupted arm skip
                // the whole mirroring/marker block — the revoke stands as the final writer, exactly
                // the L2964 discipline ("an interrupted arm never half-commits ramps").
                coroutineContext.ensureActive()
                // Story 7.4 (AD-29/AD-34): these publishes + records are the UI's true-state mirror
                // and the AD-4 hand-back endpoint only. The engine treats RenderSnapshot.envelopes as
                // inert for a program deck, so they cannot steer the blend - the committed program
                // does. No EQ snap/glide runs for a program blend: its EQ is compiled into the
                // program as coefficients (AD-31).
                // Story 7.5: the plan's shape IS the audible-policy shape (start = S, envelope
                // D = max(W, R)), already expressed in each deck's own space - the mirrors carry
                // the UNSHIFTED curves (what the program evaluates; a shift here would recreate
                // the silent run-up on the UI's gain readback only).
                publishEnvelopeChangeAndRecord(playingDeckId, phases.first().outgoing)
                publishEnvelopeChangeAndRecord(freedDeckId, phases.first().incoming)
                store.dispatch(Command.DeckGainEnvelopeChanged(playingDeckId, phases.first().outgoing))
                store.dispatch(Command.DeckGainEnvelopeChanged(freedDeckId, phases.first().incoming))
                store.dispatch(Command.GainAutomationResumed(playingDeckId))
                store.dispatch(Command.GainAutomationResumed(freedDeckId))
                // CAP-2 review fix (2026-11-09): second checkpoint — the mirror/flag/marker block
                // itself carries no suspension point, so an interrupt can land between this
                // dispatch run and the observe loop's first ensureActive and have its REVOKE
                // clears superseded by the resuming arm tail (mirror resurrect + GAIN flag relit
                // with no later tick to clear them). Checkpointing here lets an interrupt land
                // before observe cleanly: either the interrupt's clears are the last writes, or
                // the arm throws before writing anything more.
                coroutineContext.ensureActive()
                // Story 7.5 (AD-35): the committed decision is now projected for the UI markers -
                // same plan, converted once, keyed by the program revision just activated.
                publishBlendTimingMarkers(
                    revision = programRevision,
                    plan = transitionPlan,
                    preRollFrames = preRollFrames,
                    playingDeckId = playingDeckId,
                    freedDeckId = freedDeckId,
                    playingTrackId = outcome.plan.playingTrackId,
                    freedTrackId = outcome.plan.chosenTrackId,
                    playingCommittedTempo = tempo,
                    incomingCommittedTempo = incomingCommittedTempo,
                )
                val startAlreadyPassed = preRollFrames == 0L &&
                    transitionPlan.startBoundaryFrame <= audioEnginePort.audiblePositionFrames(playingDeckId)
                if (startAlreadyPassed) {
                    startHeldDeck(freedDeckId)
                    immediateIncomingStarted = true
                    armedTransitionBoundaryCrossed = true
                }
                observeBlendProgram(transitionPlan, playingDeckId, freedDeckId, preRollFrames, immediateIncomingStarted)
            } else {
                // Story 7.5 (review 2026-11-07): the per-phase delivery extracted for readable
                // indentation; it publishes the SAME committed shapes the program delivery
                // carries (see the helper's KDoc).
                deliverLegacyPerPhase(
                    transitionPlan = transitionPlan,
                    preRollFrames = preRollFrames,
                    playingDeckId = playingDeckId,
                    freedDeckId = freedDeckId,
                    armAttemptRevision = armAttemptRevision,
                    playingCommittedTempo = tempo,
                    incomingCommittedTempo = incomingCommittedTempo,
                    playingTrackId = outcome.plan.playingTrackId,
                    freedTrackId = outcome.plan.chosenTrackId,
                )
            }

            // COMPLETION: once the last phase's outgoing ramp has fully faded, stop the outgoing
            // deck exactly like a user stop, then revoke both decks' envelopes.
            coroutineContext.ensureActive()
            logObs("MIX CYCLE: transition complete at ${frameLabel(transitionPlan.phases.last().outgoing.endFrame)} — stopping deck $playingDeckId, revoking envelopes")
            loadJobs[playingDeckId]?.cancel()
            cancelEqResumeJobs(playingDeckId)
            cancelTempoResumeJobs(playingDeckId)
            cancelPhaseResumeJobs(playingDeckId)
            // Story 2.26: the outgoing deck is stopping — any gain resume timer on it is moot.
            cancelGainResumeJobs(playingDeckId)
            completeStopDeckCore(playingDeckId)
            // Story 7.4 (AD-32): the program is finished with this deck; withdraw the control-side
            // mirror. The render side keeps its own per-deck latch, so the faded deck stays faded.
            clearActiveBlendProgram()
            revokeAllEnvelopes()
            armed = false
            // Tempo-change re-anchor: the transition is over - nothing is armed anymore.
            lastArmedCommit = null
            // Story 3.11: nothing armed means nothing windowed either — the natural-continuation
            // call to maybeContinueAutoDjLoop just below must see a clean slate.
            armedTransitionBoundaryCrossed = false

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
        } catch (e: CancellationException) {
            // An interrupt/stop landed mid-completion: preserve cancellation semantics — the
            // caller supersedes, and the finally below still converges cleanup for the current arm.
            throw e
        } catch (e: Throwable) {
            // Freeze-hardening 2026-09-26 (dead-stop after cycle 2, live run): an exception in the
            // completion tail (deck stop, envelope revoke, or the continuation handoff) used to
            // propagate out into the launch body — outside any try — killing the mixCycleJob
            // coroutine SILENTLY: no log, no disengage, and maybeContinueAutoDjLoop never ran (the
            // loop sat engaged over dead air forever). Dispose deterministically so the loop can
            // never die without a trace: tear down the arm, revoke, then disengage auto-DJ.
            lastArmedCommit = null
            armedTransitionBoundaryCrossed = false
            armed = false
            for (d in listOf(playingDeckId, freedDeckId)) {
                loadJobs[d]?.cancel()
                cancelEqResumeJobs(d)
                cancelTempoResumeJobs(d)
                cancelPhaseResumeJobs(d)
                cancelGainResumeJobs(d)
            }
            runCatching { revokeAllEnvelopes() }
            clearActiveBlendProgram()
            logObs("MIX CYCLE: completion teardown failed — ${e::class.simpleName}: ${e.message} — disengaging auto-DJ (dead-stop hardened)")
            runCatching {
                store.dispatch(Command.AutoDjEngagedChanged(false))
            }
        } finally {
            // Story 3.4 review fix: only revoke if this cycle is still the current one — a
            // superseded cycle's finally must not wipe the successor's freshly-armed envelopes.
            if (armed && generation == armedGeneration) {
                lastArmedCommit = null
                armedTransitionBoundaryCrossed = false
                clearActiveBlendProgram()
                revokeAllEnvelopes()
            }
        }
    }

    /**
     * Story 7.4 (AD-34): the user has taken [control] on [deckId] mid-blend — flip that control's
     * bit in the program's ownership mask and republish the WHOLE record with the SAME revision, so
     * the render side evaluates the authoritative user value for that control only and every
     * unmasked control keeps its identity (AD-34: "a mask flip is the sole representation of an
     * override"). Never a throw into the UI path; an engine that rejects the republish is logged and
     * the blend keeps its previous mask (the takeover still reaches state through the reducer, so
     * the UI stays true — only the audio side's mask lags, which is disclosed in the log).
     */
    private fun ownBlendControl(deckId: DeckId, control: BlendControl) =
        republishBlendOwnership(deckId, control, owned = true)

    /** Story 7.4 (AD-34): the 3 s hand-back has rejoined the committed curve — drop the mask bit. */
    private fun releaseBlendControl(deckId: DeckId, control: BlendControl) =
        republishBlendOwnership(deckId, control, owned = false)

    private fun republishBlendOwnership(deckId: DeckId, control: BlendControl, owned: Boolean) {
        synchronized(publishLock) {
            val program = activeBlendProgram ?: return
            val deckProgram = program.programFor(deckId) ?: return
            if (deckProgram.isOwned(control) == owned) return
            val updatedOwned = if (owned) {
                deckProgram.ownedControls + control
            } else {
                deckProgram.ownedControls - control
            }
            val rebuiltDeck = DeckBlendProgram(
                sourceGeneration = deckProgram.sourceGeneration,
                sourceOriginFrames = deckProgram.sourceOriginFrames,
                audibleOriginFrames = deckProgram.audibleOriginFrames,
                gain = deckProgram.gain,
                eq = deckProgram.eq,
                ownedControls = updatedOwned,
            )
            // AD-34: revision identity is unchanged — a mask flip is not a new blend, and the
            // unmasked controls' committed curves are carried through untouched.
            val rebuilt = BlendProgram(
                revision = program.revision,
                gate = program.gate,
                decks = program.decks + (deckId to rebuiltDeck),
            )
            val activation = runCatching { audioEnginePort.activateBlendProgram(rebuilt) }
                .getOrElse { ProgramActivation.Rejected("mask republish threw ${it::class.simpleName}: ${it.message}") }
            when (activation) {
                is ProgramActivation.Activated -> {
                    activeBlendProgram = rebuilt
                    logObs(
                        "MIX CYCLE: blend program revision ${rebuilt.revision} ownership mask " +
                            "${if (owned) "taken" else "handed back"} for $deckId $control",
                    )
                }
                is ProgramActivation.Rejected -> logObs(
                    "MIX CYCLE: blend ownership mask for $deckId $control not delivered " +
                        "(${activation.reason}) — the blend keeps its previous mask",
                )
            }
        }
    }

    /** True while [deckId] still has a committed program at [revision] — the hand-back's liveness
     *  fence: a completion/interrupt that withdrew the program must abort the hand-back instead of
     *  publishing over whatever took its place. */
    private fun blendProgramActiveAt(deckId: DeckId, revision: Long): Boolean {
        val program = activeBlendProgram ?: return false
        return program.revision == revision && program.programFor(deckId) != null
    }

    /** Story 7.4: forgets the committed program (completion/interrupt). The render side keeps its
     *  per-deck latch, so withdrawing never un-mutes a deck that was faded (AD-32). */
    private fun clearActiveBlendProgram() {
        synchronized(publishLock) { activeBlendProgram = null }
        // Story 7.5 (AD-35): every blend withdrawal also drops the marker projection in the same
        // event - a stale committed window must not outlive its blend by even a tick.
        _blendTimingMarkers.value = emptyMap()
    }

    /**
     * Story 7.4 (AD-29/AD-30/AD-32): delivers the WHOLE blend as one committed [BlendProgram].
     *
     * Returns the activated program's revision on success — this method then owns observation
     * and cleanup. `-1L` means the engine cannot take a program (the port's default rejects, as
     * does a real engine for a stale generation or an unrepresentable shape); the caller then runs
     * the legacy per-phase publication, now delivering the SAME Story 7.5 plan geometry through
     * per-phase publishes.
     */
    /**
     * Story 7.5 (review 2026-11-07): the per-phase (program-rejected engines) delivery, extracted
     * from the arm's legacy `else` branch for readable indentation. It projects the committed
     * marker decision FIRST (before any late-start release, so the fresh-origin check sees the
     * deck still at frame 0), publishes the SAME unshifted committed shapes the program delivery
     * carries (the plan's own spans are already per-deck — see `deliverLegacyPerPhase`'s story
     * note in the story file), and then waits the boundaries out exactly as before.
     */
    private suspend fun deliverLegacyPerPhase(
        transitionPlan: TransitionPlan,
        preRollFrames: Long,
        playingDeckId: DeckId,
        freedDeckId: DeckId,
        armAttemptRevision: Long,
        playingCommittedTempo: Float,
        incomingCommittedTempo: Float,
        playingTrackId: Long,
        freedTrackId: Long,
    ) {
        val phases = transitionPlan.phases
        var immediateIncomingStarted = false
        // Story 7.5 (AD-35): project the committed decision BEFORE the possible late start
        // below — a callback that advances the freshly-started deck off frame 0 would
        // otherwise disable the fresh-origin entry for the whole blend (review 2026-11-07).
        publishBlendTimingMarkers(
            revision = armAttemptRevision,
            plan = transitionPlan,
            preRollFrames = preRollFrames,
            playingDeckId = playingDeckId,
            freedDeckId = freedDeckId,
            playingTrackId = playingTrackId,
            freedTrackId = freedTrackId,
            playingCommittedTempo = playingCommittedTempo,
            incomingCommittedTempo = incomingCommittedTempo,
        )
        if (preRollFrames == 0L && transitionPlan.startBoundaryFrame <= audioEnginePort.audiblePositionFrames(playingDeckId)) {
            // Late start: the audible blend start (the plan's own start boundary) is already
            // behind the playing deck, so the incoming deck releases NOW (Story 7.5: the
            // released curve is audibly live from its own start).
            publishEnvelopeChangeAndRecord(freedDeckId, phases.first().incoming)
            startHeldDeck(freedDeckId)
            immediateIncomingStarted = true
            armedTransitionBoundaryCrossed = true
        }
        publishEnvelopeChangeAndRecord(playingDeckId, phases.first().outgoing)
        coroutineContext.ensureActive()
        // Story 7.5: the plan's geometry already spans [S, S+D) in each deck's own space, so
        // the per-phase delivery publishes the curves UNSHIFTED — the plan start IS the
        // deck-start frame and no separate pre-roll hold exists (see startAt below). At
        // run-up 0 this is byte-identical to the pre-7.5 published ramp (GainRamp(0, window, 0, 1)).
        publishEnvelopeChangeAndRecord(freedDeckId, phases.first().incoming)
        // Story 2.26 (gain fader): mirror BOTH decks' TRUE automation envelopes into state
        // (Command.DeckGainEnvelopeChanged) — the fader's readback rides the live envelope
        // value while automation drives, and the 3 s hand-back ramps toward these recorded
        // ramps. The GAIN flag engages now so the glow lights with the fade; a later user drag
        // drops it (AD-4) and the take-over is superseding by design (resume timers were
        // cancelled above).
        store.dispatch(Command.DeckGainEnvelopeChanged(playingDeckId, phases.first().outgoing))
        store.dispatch(Command.DeckGainEnvelopeChanged(freedDeckId, phases.first().incoming))
        store.dispatch(Command.GainAutomationResumed(playingDeckId))
        store.dispatch(Command.GainAutomationResumed(freedDeckId))
        // Mix-patterns: snap each deck's EQ-automation bands to the first phase's start values
        // NOW (before the deferred start) so the curve is live the moment the incoming deck
        // sounds — e.g. pattern 2's inbound low-end cut lands at arm, not at the boundary.
        setEqAutomationNow(playingDeckId, phases.first().outgoingEq)
        setEqAutomationNow(freedDeckId, phases.first().incomingEq)
        // Story 2.24: the persistent "Next track in N bars." line is intentionally NOT
        // dispatched — the always-on scheduling message was removed per the project owner's
        // request (W6). Other transient status messages still flow via DeckMessage below.

        // DEFERRED START: hold the committed candidate silent until the playing deck's TRUE
        // render-side position crosses the plan's start boundary (Story 2.13's position - never
        // the decode-ahead proxy). Story 3.10 F3: when phase-rolling, the deck starts
        // (silent) preRoll frames EARLY so it is on-bar at the boundary; the cross-point is
        // clamped at 0 (a candidate whose grid anchor exceeds the remaining runway starts
        // immediately — rare, and strictly better than a sample-0 misalignment).
        // Story 7.5: the plan's own start boundary IS the deck-start frame (Audible Blend
        // Start S for policy plans, A for run-up-0 plans) — never subtract the pre-roll again
        // (double-shift trap: boundary - preRoll would start the deck 2R early).
        val startAt = transitionPlan.startBoundaryFrame.coerceAtLeast(0L)
        awaitAudibleBoundary(playingDeckId, startAt)
        coroutineContext.ensureActive()
        logObs("MIX CYCLE: audible blend start crossed at ${frameLabel(startAt)} — releasing deck $freedDeckId (run-up R = $preRollFrames, Audible Blend Start S = plan start, per Story 7.5)")
        // Story 3.11: from here on this arm is genuinely mid-fade ("windowed") — a stray
        // requestMixCycle call (only ever a racing loop-continuation; user paths already
        // interrupted before reaching requestMixCycle) must no-op rather than supersede it.
        armedTransitionBoundaryCrossed = true
        if (!immediateIncomingStarted) startHeldDeck(freedDeckId)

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
                logObs("MIX CYCLE: entering phase $index at ${frameLabel(phase.startFrame)} — publishing swap envelopes")
                publishEnvelopeChangeAndRecord(playingDeckId, phase.outgoing)
                // Story 7.5: unshifted — the phase's own spans already sit in the deck's space.
                publishEnvelopeChangeAndRecord(freedDeckId, phase.incoming)
                store.dispatch(Command.DeckGainEnvelopeChanged(playingDeckId, phase.outgoing))
                store.dispatch(Command.DeckGainEnvelopeChanged(freedDeckId, phase.incoming))
                coroutineContext.ensureActive()
            }
            setEqAutomationNow(playingDeckId, phase.outgoingEq)
            // Story 7.5: the phase's incoming EQ spans are already in the deck's own audible
            // space — no shift (the same transform the gain curves stopped undergoing above).
            val freedEq = phase.incomingEq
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
                        fromAudible = phase.incoming.startFrame,
                        toAudible = phase.incoming.endFrame,
                    )
                }
                awaitAudibleBoundary(playingDeckId, phase.outgoing.endFrame)
            }
        }
    }

    private suspend fun armBlendProgram(
        transitionPlan: TransitionPlan,
        preRollFrames: Long,
        playingDeckId: DeckId,
        freedDeckId: DeckId,
    ): Long {
        val origins = BlendProgramCompiler.Origins(
            sourceGeneration = audioEnginePort.deckSourceGeneration(playingDeckId),
            sourceOriginFrames = audioEnginePort.audiblePositionFrames(playingDeckId),
            audibleOriginFrames = audioEnginePort.audiblePositionFrames(playingDeckId),
        )
        val incomingOrigins = BlendProgramCompiler.Origins(
            sourceGeneration = audioEnginePort.deckSourceGeneration(freedDeckId),
            sourceOriginFrames = audioEnginePort.audiblePositionFrames(freedDeckId),
            audibleOriginFrames = audioEnginePort.audiblePositionFrames(freedDeckId),
        )
        val compiled = BlendProgramCompiler.compile(
            revision = blendRevision.incrementAndGet(),
            plan = transitionPlan,
            preRollFrames = preRollFrames,
            // Story 7.5: audible-policy plans already start at S and cover the total D = max(W, R)
            // in each deck's own space — the incoming curves compile UNSHIFTED so the intro is
            // audibly live from the release gate (S) instead of held silent through the run-up.
            incomingShiftFrames = 0L,
            playingDeckId = playingDeckId,
            incomingDeckId = freedDeckId,
            playingOrigins = origins,
            incomingOrigins = incomingOrigins,
        )
        val program = when (compiled) {
            is BlendProgramCompiler.Result.Rejected -> {
                logObs("MIX CYCLE: blend program rejected by the compiler (${compiled.reason}) — using legacy delivery")
                return -1L
            }
            is BlendProgramCompiler.Result.Compiled -> compiled.program
        }
        val activation = runCatching { audioEnginePort.activateBlendProgram(program) }
            .getOrElse { ProgramActivation.Rejected("activation threw ${it::class.simpleName}: ${it.message}") }
        if (activation is ProgramActivation.Rejected) {
            logObs("MIX CYCLE: blend program rejected by the engine (${activation.reason}) — using legacy delivery")
            return -1L
        }
        synchronized(publishLock) { activeBlendProgram = program }
        logObs("MIX CYCLE: blend program revision ${program.revision} activated — release/every phase is render-committed")
        return program.revision
    }


    /**
     * Story 7.4 (AD-33): observes a committed program until it is finished, and performs the
     * completion cleanup the controller still owns (stop the outgoing deck, hand automations back).
     *
     * Nothing here makes a musical deadline happen: the release and every phase boundary were
     * committed in the program. The loop reads feedback, re-publishes the committed curves'
     * evaluated readback per tick (`publishBlendProgramReadback` — display only; it can never
     * affect delivery), mirrors the release into state
     * (`armedTransitionBoundaryCrossed` + `DeckPlaying`, which the phone/car UI and the loop
     * continuation depend on), and breaks on a terminal outcome or on the plan's own last frame.
     */
    private suspend fun observeBlendProgram(
        transitionPlan: TransitionPlan,
        playingDeckId: DeckId,
        freedDeckId: DeckId,
        preRollFrames: Long,
        immediateIncomingStarted: Boolean,
    ) {
        val endFrame = transitionPlan.phases.last().outgoing.endFrame
        var lastPosition = -1L
        var stalledPolls = 0
        while (true) {
            coroutineContext.ensureActive()
            val incoming = audioEnginePort.readBlendFeedback(freedDeckId)
            val outgoing = audioEnginePort.readBlendFeedback(playingDeckId)
            publishBlendProgramReadback(playingDeckId, outgoing)
            publishBlendProgramReadback(freedDeckId, incoming)
            if (!armedTransitionBoundaryCrossed && incoming?.releaseFrame != null) {
                armedTransitionBoundaryCrossed = true
                logObs("MIX CYCLE: program released deck $freedDeckId at observed frame ${incoming.releaseFrame}")
                if (!immediateIncomingStarted) startHeldDeck(freedDeckId)
            }
            if (isProgramFinished(outgoing) && isProgramFinished(incoming)) return
            val position = audioEnginePort.audiblePositionFrames(playingDeckId)
            if (position >= endFrame) return
            stalledPolls = if (position == lastPosition) stalledPolls + 1 else 0
            lastPosition = position
            if (stalledPolls >= transitionMaxStalledPolls) return
            delay(transitionPollIntervalMs)
        }
    }

    /**
     * Story 7_4 CAP-2 (widened 2026-11-09; spec: spec-epic7-live-session-followups story 2) — the
     * per-tick controller readback of the committed blend program: evaluate the program's committed
     * gain polyline and every driven band curve at the deck's TRUE render-side audible position and
     * re-publish through the existing mirror paths, so the UI's gain fader and every driven EQ band
     * follow automation while the blend is live. The arm-time mirror only carries `phases.first()`
     * per deck — which animated the incoming deck's whole audible rise while the outgoing gain
     * fader froze at its phase-0 hold (1.00) and the EQ bands never published — the freeze the
     * owner recorded on the 2026-11-08 live session (+ the 2026-11-09 bass-EQ observation).
     *
     * Cadence truth-up: "per-frame" here means per observation-loop TICK (the production default
     * is 250 ms), not per audio frame — the tick is the channel's granularity, and against
     * multi-second blend envelopes the readback rides the committed curve well within a beat. The
     * span between the arm-time mirror and this loop's first tick is bounded by exactly one poll
     * interval, and the arm-time mirror already shows the same committed curve's first-phase shape
     * (display-lagged, never frozen after the first tick).
     *
     * Controller-side evaluation ONLY — no engine/native change, no state-structure change: the
     * program keeps its render-side coefficient/value delivery (AD-31), the legacy publish/record
     * channels are untouched (the [automationEnvelopes] record stays the AD-4 hand-back endpoint),
     * and the render side's own program evaluation stays authoritative. The gain mirror is a flat
     * hold ([GainRamp] with `startFrame 0 / endFrame 1`, `startGain == endGain` at the evaluated
     * value) so the UI's `positionFrames` evaluation — a different basis, the decode-ahead proxy —
     * reads exactly the value the render observed.
     *
     * The ownership mask is honored PER CONTROL and PER BAND (AD-34): a user-taken control/band is
     * skipped — the user's own value is what reads true — and per-tick publishing resumes only
     * after the AD-4 hand-back glides the taken value back onto the committed curve and releases
     * the mask. A deck whose engine feedback has withdrawn its program entry ([BlendOutcome]
     * CANCELLED — a seek's generation fence or a stop) is skipped too: the render no longer
     * executes that deck's curve, so animating it would be a lie while the other deck keeps
     * tracking. Fail-closed: no position evidence (< 0), no program/deck entry, or a non-finite
     * evaluation publishes nothing — the observer keeps running and no value is invented.
     *
     * The whole fetch/evaluate/publish runs under [publishLock] — the same lock [ownBlendControl]'s
     * mask flips and [revokeAllEnvelopes]'s teardown hold — so (a) a takeover's fresh user value
     * and its mask flip can never be split apart by a stray per-tick dispatch that would overwrite
     * the value and re-light the flag, and (b) a revoked program can never have its cleared mirror
     * resurrected by a dispatch from a tick that raced the teardown: within the lock either the
     * revoke wins entirely (the program is `null` here and nothing publishes) or this tick's
     * writes land first and the revoke's own clears land last.
     */
    private fun publishBlendProgramReadback(deckId: DeckId, feedback: DeckProgramFeedback?) {
        if (feedback?.outcome == BlendOutcome.CANCELLED) return
        synchronized(publishLock) {
            val deckProgram = activeBlendProgram?.programFor(deckId) ?: return
            val position = audioEnginePort.audiblePositionFrames(deckId)
            if (position < 0L) return
            if (!deckProgram.isOwned(BlendControl.GAIN)) {
                val gain = deckProgram.gain.gainAt(position)
                if (gain.isFinite()) {
                    store.dispatch(Command.DeckGainEnvelopeChanged(deckId, GainRamp(0L, 1L, gain, gain)))
                }
            }
            for ((band, curve) in deckProgram.eq) {
                if (deckProgram.isOwned(BlendControl.forBand(band))) continue
                val value = curve.valueAt(position)
                if (value.isFinite()) {
                    // The automation write lands the evaluated value AND re-engages the band's
                    // flag — the automation-glow and automation-engaged TalkBack state come back
                    // with the readback (UX-DR17/DR23). Binding note (same tolerance the AD-4
                    // hand-back carries): [EqBandCurve.valueAt] is linear BETWEEN provenance
                    // knots while the render executes piecewise-CONSTANT coefficients — the
                    // displayed band value may sit up to half a knot interval (~235 ms at a
                    // 64-bar window) from the audible coefficient state.
                    store.dispatch(Command.DeckEqChanged(deckId, band, value, isUserInitiated = false))
                }
            }
        }
    }

    /**
     * A deck's committed program is finished once its outcome is terminal. Absent evidence is NOT
     * completion — an engine that has not published its first feedback record yet must never make the
     * controller declare the blend done (that would stop the outgoing deck on the arm tick).
     */
    private fun isProgramFinished(feedback: DeckProgramFeedback?): Boolean =
        feedback != null &&
            (
                feedback.outcome == BlendOutcome.COMPLETED ||
                    feedback.outcome == BlendOutcome.CANCELLED ||
                    feedback.outcome == BlendOutcome.EOS
                )

    /**
     * Observation/instrumentation (transition log): emits the FULL armed-transition plan — the
     * chosen mix pattern, the planned transition start point, and for every phase the planned
     * start/end for each control surface (both decks' gain + per-band EQ ramps). Incoming ramps
     * are shown in their PUBLISHED (pre-roll-shifted) form, exactly what the render side + gain
     * fader see. Pure read/logging — no state change.
     */
    private fun logArmedTransition(
        pattern: TransitionPattern,
        transitionPlan: TransitionPlan,
        preRollFrames: Long,
        playingDeckId: DeckId,
        freedDeckId: DeckId,
        outcome: MixCycleOutcome.Committed,
    ) {
        val playing = store.state.value.decks[playingDeckId]
        val playingTitle = playing?.nowPlayingTitle ?: "deck $playingDeckId"
        val playingArtist = playing?.nowPlayingArtist
        val windowEnd = transitionPlan.phases.last().outgoing.endFrame
        val lockTempo = store.state.value.decks[freedDeckId]?.tempo ?: 1f
        val b = StringBuilder()
        b.append("MIX CYCLE: armed ").append(playingTitle)
        if (playingArtist != null) b.append(" - ").append(playingArtist)
        b.append(" (BPM ").append(outcome.plan.playingBpm?.let { formatValue(it) } ?: "?").append(", deck tempo ")
            .append(formatValue(playing?.tempo ?: 1f)).append(")")
        b.append(" -> ").append(outcome.track.title).append(" - ").append(outcome.track.artist)
        b.append(" (BPM ").append(outcome.plan.chosenBpm?.let { formatValue(it) } ?: "?").append(", locked to ")
            .append(formatValue(lockTempo)).append(")")
        b.append("\n  pattern=").append(pattern.id).append(" (").append(pattern.displayName).append(")")
        b.append("  mixWindow=").append(store.state.value.mixWindowBars).append(" bars")
        b.append("  preRoll(R)=").append(frameLabel(preRollFrames))
        b.append("\n  transition start at ").append(frameLabel(transitionPlan.startBoundaryFrame))
            .append(" on playing deck, window through ").append(frameLabel(windowEnd))
            // Story 7.5: the plan starts at the Audible Blend Start S (the incoming intro is
            // audibly live from here, no silent pre-roll hold), and the Alignment Point A - the
            // incoming track's first steady downbeat on an outgoing boundary - sits interior at
            // `transitionPlan.startBoundaryFrame + preRoll` (preRoll == R, the run-up).
            .append(" [Story 7.5: start = Audible Blend Start S; Alignment Point A at start + run-up]")
        for ((index, phase) in transitionPlan.phases.withIndex()) {
            b.append("\n  phase[").append(index).append("] start=").append(frameLabel(phase.startFrame))
            b.append("\n    playing gain: ").append(gainBrief(phase.outgoing))
            b.append("\n    incoming gain: ").append(gainBrief(phase.incoming))
            b.append("\n    playing EQ: ").append(eqBrief(phase.outgoingEq))
            b.append("\n    incoming EQ: ").append(eqBrief(phase.incomingEq))
        }
        logObs(b.toString())
    }

    /** `frames` as "N frames (Ns)" at the fixed 48 kHz output anchor (AD-15). */
    private fun frameLabel(frames: Long): String =
        "$frames (${java.lang.String.format(java.util.Locale.US, "%.1f", frames / AUDIO_SAMPLE_RATE_HZ.toDouble())}s)"

    /** Two-decimal value formatting for gain/EQ log columns. */
    private fun formatValue(v: Float): String = java.lang.String.format(java.util.Locale.US, "%.2f", v)

    /** One gain ramp's planned span: start value -> end value over its start/end frames. */
    private fun gainBrief(ramp: GainRamp): String =
        "${formatValue(ramp.startGain)} -> ${formatValue(ramp.endGain)} over ${frameLabel(ramp.startFrame)} .. ${frameLabel(ramp.endFrame)}"

    /** One deck's per-band EQ automation for a phase; "none" when the pattern leaves EQ alone. */
    private fun eqBrief(automation: DeckEqAutomation?): String {
        if (automation == null) return "none"
        val parts = mutableListOf<String>()
        automation.bass?.let { parts += "bass ${formatValue(it.startValue)} -> ${formatValue(it.endValue)} over ${frameLabel(it.startFrame)} .. ${frameLabel(it.endFrame)}" }
        automation.mid?.let { parts += "mid ${formatValue(it.startValue)} -> ${formatValue(it.endValue)} over ${frameLabel(it.startFrame)} .. ${frameLabel(it.endFrame)}" }
        automation.treble?.let { parts += "treble ${formatValue(it.startValue)} -> ${formatValue(it.endValue)} over ${frameLabel(it.startFrame)} .. ${frameLabel(it.endFrame)}" }
        return parts.joinToString("; ")
    }

    /**
     * Suspends until [deckId]'s true render-side audible position reaches [targetFrame], paced by
     * [transitionPollIntervalMs]. Liveness guard: [transitionMaxStalledPolls] consecutive polls
     * with an unchanged reading (frozen output clock) expire the wait and return anyway - the
     * caller then acts immediately, which beats hanging the transition forever. Cancellation
     * propagates through the pacing delay (structured-concurrency clean).
     *
     * Natural-end-of-stream arrival (diagnosis fix 2026-09-15): when [deckId] has genuinely run out
     * of decoded audio ([Deck.isAtEndOfStream] - decoder null + STOPPED, the same edge the
     * [sweepNaturalEndOfStream] tracker relies on) AND the audible tail has fully drained
     * (`now == lastReading`, the same freeze condition), the scheduled target frame will NEVER be
     * reached. Bail on the first such poll instead of accruing the stall budget: the transition
     * completes at the deck's true end rather than sitting silent for `transitionMaxStalledPolls`
     * polls with the ring empty. That is the diagnosed bug - on a tempo-locked deck near its real
     * end of stream the decode ring drains to 0, the audible clock freezes below the planned end
     * frame, and every chunk has underruns until the guard eventually fires long after dead air.
     * Genuine mid-track stalls (clock frozen, playback healthy) keep the historical budget;
     * [Deck.isAtEndOfStream] is false there.
     */
    private suspend fun awaitAudibleBoundary(deckId: DeckId, targetFrame: Long) {
        var lastReading = audioEnginePort.audiblePositionFrames(deckId)
        var stalledPolls = 0
        while (audioEnginePort.audiblePositionFrames(deckId) < targetFrame) {
            delay(transitionPollIntervalMs)
            val now = audioEnginePort.audiblePositionFrames(deckId)
            if (now == lastReading && decks[deckId]?.isAtEndOfStream == true) return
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
     * returning so the deck is never left mid-curve; a frozen clock at natural end-of-stream
     * (`now == lastReading && [Deck.isAtEndOfStream]`) also expires the lane immediately (same
     * 2026-09-15 rule — the target frame will never arrive, so the phase's end value lands now).
     * Runs as a child of the transition coroutine, so interruption cancels it with the cycle.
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
            if (audible == lastAudible && decks[deckId]?.isAtEndOfStream == true) break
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
     * Story 8.7 review round 3 (F-A/F-B/F-D): restore the set after an audition interrupt when the
     * probe did not become audible (load failure, failed seek) or has ended (natural EOS). The
     * pending "resume when the probe ends" cannot wait any longer — nothing will end. The
     * interrupted cycle is restored through the existing [requestMixCycle] fresh-pick seam relative
     * to the still-playing reference deck. Deliberately starts/loads nothing on [deckId] itself (an
     * audition failure stays an honest failure; an EOS probe is already stopped); only the SET's
     * next candidate is re-armed, the same call the loop uses on every completion.
     */
    private fun resumeSetFromAuditionInterrupt(deckId: DeckId) {
        if (!store.state.value.autoDjEngaged) return
        val referenceDeckId = deckId.other()
        if (store.state.value.decks[referenceDeckId]?.transportState != DeckTransportState.PLAYING) return
        val filter = runCatching { libraryConfigStore?.load()?.activeFilter }.getOrNull() ?: LibraryFilter()
        logObs(
            "MIX CYCLE: audition probe on deck $deckId did not remain pending — re-arming the set from " +
                "reference deck $referenceDeckId",
        )
        requestMixCycle(
            activeFilter = filter,
            playingDeckId = referenceDeckId,
            freedDeckId = deckId,
        )
    }

    /**
     * load-stopped (spec: track-tap-loads-stopped, 2026-10-15): owns what a MANUAL track load does
     * once its analysis has resolved, when AUTO MIX is engaged. A tap never engages AUTO MIX any
     * more — engagement is the user's toggle alone ([onToggleAutoDj], Story 5.10) — so a
     * disengaged mixer does nothing here and the load stays STOPPED until the user starts it.
     *
     * When engaged, the other deck's projected transport decides ownership:
     *  - PLAYING — the tapped deck is armed as the next blended track: [armManualSelection] records
     *    an override [MixPlan], primes the deck HELD, and blends it at the next bar boundary with
     *    the normal envelope + tempo lock (never an immediate cut). Launched in a fresh coroutine
     *    (it suspends through the arm's boundary await) and tracked as [mixCycleJob] so a later
     *    user action's [interruptArmedTransition] supersedes it; auto-DJ is re-checked inside the
     *    launch to close the race where the user toggled it off while the analysis lane ran.
     *  - PAUSED — the user is tending the set; load stopped only (no arm, no start, no loop seed).
     *  - HELD — the other deck is mid-release (the async teardown of this tap's own interrupt);
     *    wait bounded for it to settle, then re-run the classification once (review patch,
     *    2026-10-15).
     *  - anything else (nothing playing: toggle-on-then-load first track, or a tap on the
     *    currently-playing deck) — the engine starts the tapped track (unpause + play + DeckPlaying,
     *    [autoDjSetHasStarted] re-marked) and seeds the loop after [autoDjPickGraceMs] with the same
     *    live re-checks the old bootstrap used ([engineStartManualLoad]).
     *
     * Story 8.7 review round 2 (2026-12-04, F1-audibility): [reArmAsAudition] marks the call as an
     * AUDITION's post-interrupt re-arm. The audition is a probe, never a set member, so the PLAYING
     * branch must NOT [armManualSelection] it as the next blended track (that would prime it HELD
     * and record it as a MixPlan `chosenTrackId`) — and it must NOT be torn down either: it is left
     * AUDIBLE on this deck (the owner pressed AUDITION to hear it) and [auditionProbeReArmDeck]
     * records the pending resume, which fires from the still-playing reference when the probe ends.
     * Every non-audition caller keeps its byte-identical behaviour (default `false`).
     */
    private fun handleManualLoadWhileEngaged(deckId: DeckId, reArmAsAudition: Boolean = false) {
        if (!store.state.value.autoDjEngaged) return
        val otherDeckId = deckId.other()
        // review patch (spec: track-tap-loads-stopped, 2026-10-15): one ownership decision per
        // gesture — if the OTHER deck has an in-flight manual load (its own load+analysis window
        // is still running), let THAT deck's analysis child make its own decision instead of
        // stacking a second decision here (rapid double-tap on the two decks). Restores the
        // in-flight-load guard the old maybeEngageAutoDj carried; the guard is deliberately only
        // on the other deck (this deck's own load job is the one calling us, so it is active
        // by construction and must not veto itself).
        if (loadJobs[otherDeckId]?.isActive == true) return
        val otherTransport = store.state.value.decks[otherDeckId]?.transportState
        if (otherTransport == DeckTransportState.PLAYING) {
            // Supersede any arm that landed for this freed deck while the analysis lane ran (the
            // tap's own interrupt happened before the load) so the user's manual pick wins.
            interruptArmedTransition()
            // Story 8.7 review round 1 (F1), amended round 2 (F1-audibility): an AUDITION's re-arm
            // is a probe, never a set member — arming it here would prime it HELD and record it as
            // the MixPlan's chosen track. The probe is left AUDIBLE; the set resumes from the
            // reference when the probe ends.
            if (reArmAsAudition) {
                // Story 8.7 review round 3 (F-B): the pending resume is only owed when the probe
                // genuinely became audible. A failed seek (or any path that leaves the deck not
                // PLAYING) means the probe never sounded and never will end, so parking the resume
                // here would suppress the loop indefinitely. Restore the set now instead.
                if (store.state.value.decks[deckId]?.transportState != DeckTransportState.PLAYING) {
                    logObs(
                        "MIX CYCLE: audition on deck $deckId never started (not PLAYING) — " +
                            "restoring the set instead of parking a probe resume",
                    )
                    auditionProbeReArmDeck = null
                    resumeSetFromAuditionInterrupt(deckId)
                    return
                }
                // Story 8.7 review round 2 (F1-audibility): the probe is AUDIBLE — leave it playing
                // on this deck. Do NOT stop it and do NOT arm a fresh pick over it: the owner
                // pressed AUDITION to hear the corrected groove, so replacing it is the defect.
                // The interrupted cycle stays cancelled (AD-4 user wins); the set resumes from the
                // still-playing reference when the probe ends ([auditionProbeReArmDeck]).
                auditionProbeReArmDeck = deckId
                logObs(
                    "MIX CYCLE: audition probe left playing on deck $deckId — reference $otherDeckId " +
                        "keeps playing; the set resumes when the probe ends",
                )
                return
            }
            val job = scope.launch {
                if (!store.state.value.autoDjEngaged) return@launch
                armManualSelection(playingDeckId = otherDeckId, loadedDeckId = deckId)
            }
            mixCycleJob = job
            job.invokeOnCompletion { if (mixCycleJob === job) mixCycleJob = null }
            return
        }
        if (otherTransport == DeckTransportState.HELD) {
            // review patch (spec: track-tap-loads-stopped, 2026-10-15): the other deck reads HELD —
            // the async release of this tap's own `interruptArmedTransition` (Story 3.12 releases a
            // held candidate via a launched `completeStopDeckCore`, whose STOPPED projection has not
            // landed yet). Treating this stale projection as "nothing playing" would engine-start
            // the tapped deck NOW — a hard cut that lands a moment before the release would have
            // let it be armed as a proper blended next track. Wait bounded for the other deck to
            // leave HELD, then re-run the classification once (PLAYING → arm, PAUSED → leave,
            // STOPPED → engine-start); if it stays HELD past the budget, fall through to the
            // engine-start (the spec's accepted degrade — the user's selection is never dropped).
            // Tracked as [mixCycleJob] so a superseding user action's [interruptArmedTransition]
            // cancels this wait exactly like an armed transition.
            val job = scope.launch {
                var stalledPolls = 0
                var lastTransport = otherTransport
                while (isActive) {
                    if (!store.state.value.autoDjEngaged) return@launch
                    val now = store.state.value.decks[otherDeckId]?.transportState
                    if (now != DeckTransportState.HELD) {
                        // Release landed (or the state settled) — re-classify on the fresh state.
                        handleManualLoadWhileEngaged(deckId, reArmAsAudition)
                        return@launch
                    }
                    stalledPolls = if (now == lastTransport) stalledPolls + 1 else 0
                    lastTransport = now
                    if (stalledPolls >= transitionMaxStalledPolls) {
                        logObs(
                            "MIX CYCLE: manual load on deck $deckId — other deck $otherDeckId still HELD after " +
                                "$transitionMaxStalledPolls polls — engine-starting the tapped track",
                        )
                        engineStartManualLoad(deckId, otherDeckId)
                        return@launch
                    }
                    delay(transitionPollIntervalMs)
                }
            }
            mixCycleJob = job
            job.invokeOnCompletion { if (mixCycleJob === job) mixCycleJob = null }
            return
        }
        if (otherTransport == DeckTransportState.PAUSED) {
            // review patch (spec: track-tap-loads-stopped, 2026-10-15): the user is tending the set
            // (the sibling deck is PAUSED) and just tapped this deck loaded-stopped. The spec's
            // always-rule is that a tap while engaged must never disengage — but with the sibling
            // PAUSED, BOTH decks are now non-live, and the transport-sync sweep would disengage
            // (autoDjSetHasStarted was marked while the tapped deck was still PLAYING a moment ago,
            // before this load's DeckTrackLoaded projected it STOPPED). Re-anchor the engagement to
            // AC-3's documented "engaged + loaded-stopped + nothing playing stays engaged" wait so
            // the sweep leaves it alone (matrix rows 49/50) — the user resumes the set by starting a
            // deck (or unpausing the sibling), which re-marks it live on the next tick.
            autoDjSetHasStarted = false
            return
        }
        // Nothing playing — engine-start the loaded track and seed the loop after the pick grace.
        engineStartManualLoad(deckId, otherDeckId)
    }

    /**
     * load-stopped (spec: track-tap-loads-stopped, 2026-10-15): engine-starts the manually-loaded
     * deck when nothing is playing (AUTO MIX engaged) and seeds the loop — unpause + play +
     * `DeckPlaying` ([startHeldDeck]), re-mark the set as started, then request the first auto pick
     * after [autoDjPickGraceMs]. Extracted from [handleManualLoadWhileEngaged] so the HELD
     * bounded-wait overflow path shares the identical tail.
     */
    private fun engineStartManualLoad(deckId: DeckId, otherDeckId: DeckId) {
        startHeldDeck(deckId)
        autoDjSetHasStarted = true
        val activeFilter = runCatching { libraryConfigStore?.load()?.activeFilter }.getOrNull() ?: LibraryFilter()
        // This session's fix (user decision "only after manual action"): a set started by a HUMAN
        // tap waits [autoDjPickGraceMs] before its first auto pick, so the user can set the playing
        // deck's tempo / confirm the first track. The wait counts from [lastManualSelectionNanos]
        // (the tap); if the analysis lane took long enough that the grace already elapsed, the
        // first pick stays immediate. Loop continuation ([maybeContinueAutoDjLoop]) and restore
        // re-arm ([maybeReArmRestoredSet]) deliberately skip this — only a fresh human pick is
        // grace-gated (FR-4.1: no dead air between auto-picks).
        val remainingGraceMs = (autoDjPickGraceMs - (System.nanoTime() - lastManualSelectionNanos) / 1_000_000L)
            .coerceAtLeast(0L)
        if (remainingGraceMs <= 0L) {
            requestMixCycle(
                activeFilter = activeFilter,
                playingDeckId = deckId,
                freedDeckId = otherDeckId,
            )
            return
        }
        pendingGracePickJob?.cancel()
        pendingGracePickJob = scope.launch {
            delay(remainingGraceMs)
            // Clear BEFORE asking for a cycle: requestMixCycle calls interruptArmedTransition,
            // which would otherwise cancel this very coroutine (self-cancellation).
            pendingGracePickJob = null
            // Live re-checks — the user may have stopped/skipped/tapped again during the grace;
            // any of those already cancelled this job via interruptArmedTransition anyway, but a
            // manual resume/second tap that did not supersede the cycle should still let the
            // pending pick re-evaluate before firing.
            if (!store.state.value.autoDjEngaged) return@launch
            if (store.state.value.decks[deckId]?.transportState != DeckTransportState.PLAYING) return@launch
            if (store.state.value.decks[otherDeckId]?.transportState != DeckTransportState.STOPPED) return@launch
            if (loadJobs[otherDeckId]?.isActive == true) return@launch
            requestMixCycle(
                activeFilter = activeFilter,
                playingDeckId = deckId,
                freedDeckId = otherDeckId,
            )
        }
    }

    /**
     * load-stopped (spec: track-tap-loads-stopped, 2026-10-15): arms the manually-loaded deck as
     * the next blended track while [playingDeckId] keeps playing. The deck is already loaded (the
     * tap engaged its source, engine-paused) and its identity is dispatched — so this does NOT
     * reload: it primes the deck HELD (fills the decode ring during the hold), records an override
     * [MixPlan] through the engine ([MixCycleEngine.manualOverrideOutcome], the manual twin of the
     * force-track path), then hands off to [armCommittedTransition] for the boundary-aligned,
     * tempo-locked blend (AD-6/FR-3.4).
     *
     * The user's selection must never be silently dropped: if the engine is absent, the track/
     * analysis lookup fails, the tapped track has no resolved BPM to lock to, the reference deck is
     * no longer playing, or the prime/arm SETUP throws, the deck is engine-started immediately
     * instead ([engineStartOrLeaveLoadedStopped] — which refuses the hard start, leaving the track
     * loaded-stopped, when another deck is still playing). [armCommittedTransition]'s own degrade
     * paths (missing playing grid / no exit runway) already start the held deck immediately, which
     * the spec allows.
     */
    private suspend fun armManualSelection(playingDeckId: DeckId, loadedDeckId: DeckId) {
        if (!store.state.value.autoDjEngaged) return
        val engine = mixCycleEngine
        val loadedTrackId = store.state.value.decks[loadedDeckId]?.nowPlayingTrackId
        val playingState = store.state.value.decks[playingDeckId]
        val outcome = if (engine != null && loadedTrackId != null) {
            runCatching {
                engine.manualOverrideOutcome(
                    sessionId = sessionId,
                    deckId = loadedDeckId,
                    trackId = loadedTrackId,
                    playingTrackId = playingState?.nowPlayingTrackId,
                    playingBpm = playingState?.bpm,
                )
            }.getOrNull()
        } else {
            null
        }
        if (outcome == null) {
            logObs("MIX CYCLE: manual selection arm failed on deck $loadedDeckId — starting it immediately")
            engineStartOrLeaveLoadedStopped(loadedDeckId)
            return
        }
        // review patch (spec: track-tap-loads-stopped, 2026-10-15): arming a boundary-aligned blend
        // REQUIRES the tapped track's analysis — a BPM to lock the incoming deck to. A null
        // [MixPlan.chosenBpm] means the analysis row has no BPM (detection ran and found nothing, or
        // the fast-path row is BPM-less); arming here would crossfade with NO tempo lock (the
        // two tracks drift apart mid-mix). Take the degrade path instead — the same AD-7 survival
        // the engine-start path serves.
        if (outcome.plan.chosenBpm == null) {
            logObs(
                "MIX CYCLE: manual selection on deck $loadedDeckId has no resolved BPM — " +
                    "starting it immediately instead of arming an unlocked blend",
            )
            engineStartOrLeaveLoadedStopped(loadedDeckId)
            return
        }
        // review patch (spec: track-tap-loads-stopped, 2026-10-15): [playingDeckId] was classified
        // PLAYING up to ~200 ms earlier (the store transport mirror lags the live deck). Re-validate
        // immediately before arming — a boundary-aligned blend armed against a deck that is no
        // longer playing would freeze the pre-roll boundary await on a stopped clock and strand the
        // tapped deck HELD (the transition's stall escape would eventually fire, but the user's
        // selection would sit silent for the whole budget first). If the reference is gone, degrade
        // (never a silent drop).
        if (store.state.value.decks[playingDeckId]?.transportState != DeckTransportState.PLAYING) {
            logObs(
                "MIX CYCLE: manual selection arm on deck $loadedDeckId — reference deck " +
                    "$playingDeckId is no longer playing — degrading",
            )
            engineStartOrLeaveLoadedStopped(loadedDeckId)
            return
        }
        try {
            // Prime the already-loaded deck (HELD) BEFORE arming: the arm assumes the freed deck is
            // loaded + primed, and the held ring fills during the boundary await.
            decks[loadedDeckId]?.prime()
            armCommittedTransition(outcome, playingDeckId, loadedDeckId)
        } catch (e: CancellationException) {
            // A superseding interrupt (mixCycleJob.cancel via [interruptArmedTransition]) — preserve
            // cancellation semantics; the interruptor owns the deck's fate (its Story 3.12 HELD
            // release already covers this deck).
            throw e
        } catch (e: Throwable) {
            // Setup-throw guard (spec: track-tap-loads-stopped, 2026-10-15), following the
            // 2026-09-26 freeze-hardening precedent: [armCommittedTransition] catches everything
            // INSIDE its own try, so this catch only sees throws from prime() or the arm's pre-try
            // setup — the tiny unguarded window where lastArmedCommit may already be set with no
            // job left to drive the deck out of HELD (a primed deck with no wake-up mechanism is
            // exactly Story 3.12's stranded-HELD bug). Clear the arm markers and start the held
            // deck immediately — a hard start is the spec's own accepted degrade; a silent drop is
            // not. Envelope publishes all live inside the arm's internal try, so nothing to revoke.
            lastArmedCommit = null
            armedTransitionBoundaryCrossed = false
            logObs("MIX CYCLE: manual arm setup failed on deck $loadedDeckId — ${e::class.simpleName}: ${e.message} — starting it immediately")
            engineStartOrLeaveLoadedStopped(loadedDeckId)
        }
    }

    /**
     * review patch (spec: track-tap-loads-stopped, 2026-10-15): the shared degrade for every manual
     * arm fallback (engine absent, track/analysis lookup failed, no resolved BPM, reference deck no
     * longer playing, or setup threw). A hard start ([startHeldDeck]) is the spec's accepted
     * degrade — but ONLY when nothing is playing: hard-starting the tapped deck while another deck
     * is already PLAYING would leave two decks sounding with no envelope (an un-blended double-play,
     * precisely the immediate-cut the spec's blend rule exists to prevent). In that case leave the
     * tapped track loaded-stopped (identity intact, Play icon) and log; the user or the next mix
     * cycle takes it from there.
     */
    private fun engineStartOrLeaveLoadedStopped(loadedDeckId: DeckId) {
        val anyPlaying = store.state.value.decks.values.any { it.transportState == DeckTransportState.PLAYING }
        if (anyPlaying) {
            logObs(
                "MIX CYCLE: manual arm degraded on deck $loadedDeckId — another deck is still playing; " +
                    "leaving the tapped track loaded-stopped (no un-blended double-play)",
            )
            return
        }
        startHeldDeck(loadedDeckId)
    }

    /**
     * Story 3.5 (FR-4.1, AD-2) + review patch 2026-08-27 (patch 4): begins the next mix cycle on
     * the opposite deck after a transition completes — or after a degraded cycle hands off
     * ([degradeAndContinueLoop]). [nextPlayingDeckId]/[nextFreedDeckId] are the role-swapped
     * decks. Runs the re-arm in a FRESH coroutine (decoupled from the caller's mixCycleJob:
     * requestMixCycle calls interruptArmedTransition() which cancels THIS caller) AND re-checks
     * the live state inside the launch, so a user stop or a superseding transition that landed
     * between the completer and the block running cannot resurrect a ghost cycle (AD-4).
     *
     * **Story 3.11 (generation-keyed continuation — the second half of the auto-mix-rearm fix):**
     * snapshots [armedGeneration] at the moment the PRIOR transition completed (before this
     * function's own launch is even scheduled), then re-checks it inside the launched coroutine.
     * If [armedGeneration] has already moved on by the time this coroutine actually runs — a
     * racing user command (a skip, a force-track) or a second completion/degrade hook landed in
     * the gap and already claimed a fresh arm — this stale continuation drops out rather than
     * calling [requestMixCycle] and potentially cancelling that newer, just-launched successor.
     */
    private fun maybeContinueAutoDjLoop(nextPlayingDeckId: DeckId, nextFreedDeckId: DeckId) {
        if (!store.state.value.autoDjEngaged) {
            logObs("MIX CYCLE: loop continuation skipped — auto-DJ is not engaged")
            return
        }
        val filter = lastMixCycleFilter
        val generationAtCompletion = armedGeneration
        scope.launch {
            if (!store.state.value.autoDjEngaged) {
                logObs("MIX CYCLE: loop continuation dropped — auto-DJ disengaged before re-arm")
                return@launch
            }
            if (armedGeneration != generationAtCompletion) {
                logObs("MIX CYCLE: loop continuation dropped — armed generation moved on ($generationAtCompletion -> $armedGeneration), a newer arm superseded this one")
                return@launch
            }
            // Freeze-hardening 2026-09-26 (dead-stop after cycle 2, live run): the transport mirror
            // updates only on the 200 ms DeckTransportSynced poll — a one-shot instant check of
            // that mirror here raced a deck whose release had not yet projected PLAYING and
            // silently dropped the whole auto-DJ loop (dead air forever, no log, no retry). Mirror
            // the proven maybeReArmRestoredSet seam: poll the LIVE decks with the same bounded
            // stall budget the transition awaits use, and wait for the freed deck to actually be
            // STOPPED (its stop landed synchronously before this function was called, so this is
            // normally immediate).
            var stalledPolls = 0
            var lastTotal = -1L
            while (isActive) {
                if (!store.state.value.autoDjEngaged) {
                    logObs("MIX CYCLE: loop continuation dropped — auto-DJ disengaged while awaiting re-arm")
                    return@launch
                }
                if (armedGeneration != generationAtCompletion) {
                    logObs("MIX CYCLE: loop continuation dropped — armed generation moved on ($generationAtCompletion -> $armedGeneration) while awaiting re-arm")
                    return@launch
                }
                val livePlaying = decks[nextPlayingDeckId]
                val liveFreed = decks[nextFreedDeckId]
                val playingNow = livePlaying?.transportState == DeckTransportState.PLAYING
                val hasTrack = (livePlaying?.totalFrames ?: 0L) > 0L
                val freedStopped = liveFreed?.transportState == DeckTransportState.STOPPED
                if (playingNow && hasTrack && freedStopped) {
                    requestMixCycle(
                        activeFilter = filter,
                        playingDeckId = nextPlayingDeckId,
                        freedDeckId = nextFreedDeckId,
                    )
                    return@launch
                }
                val total = livePlaying?.totalFrames ?: 0L
                stalledPolls = if (total == lastTotal) stalledPolls + 1 else 0
                lastTotal = total
                if (stalledPolls >= transitionMaxStalledPolls) {
                    logObs(
                        "MIX CYCLE: loop continuation dropped after $transitionMaxStalledPolls stalled polls " +
                            "(playing=$playingNow hasTrack=$hasTrack freedStopped=$freedStopped) — manual re-arm required",
                    )
                    return@launch
                }
                delay(transitionPollIntervalMs)
            }
        }
    }

    /**
     * Story 4.1 review decision D2 + Story 3.5 review patch 2026-08-27 (patch 6): after a session
     * restore whose snapshot had auto-DJ engaged, re-arm the loop from the EPOCH-REANCHORED
     * projection. A restore must resume an existing set on its own terms (AD-5): this re-arms a
     * genuinely playing deck directly and never routes through a manual-load ownership decision
     * (a restore is not a user tap).
     *
     * User requirement 2026-10-11: with NO playing deck (e.g. both decks stopped — AC-3's
     * documented load-a-track-to-start state) the restored AUTO MIX mode stays IN PLACE from the
     * prior session instead of being normalized off: nothing re-arms (there is nothing to re-arm),
     * but the flag is exactly as the user left it and the transport-sync sweep cannot flash it off
     * either (a fresh controller starts with [autoDjSetHasStarted]=false, and [restoreSession]
     * never re-links stopped decks). A manual load then starts the set through the engaged
     * engine-start path ([handleManualLoadWhileEngaged]).
     *
     * A playing deck with no genuinely-STOPPED freed deck (Story 3.12: the other deck is, say,
     * HELD→PAUSED) still normalizes the flag off — there is nothing to re-arm onto and a stale
     * engaged flag must not chase a loop over a dead freed deck. Otherwise polls the LIVE decks
     * under the same bounded stall budget the transition awaits use ([transitionMaxStalledPolls],
     * pace [transitionPollIntervalMs]) until the restored playing deck is genuinely playing with a
     * loaded track and the freed deck is stopped — the re-link in [reconnectRestoredDecks] is
     * async — and only then re-arms the next cycle with the active library filter.
     */
    private fun maybeReArmRestoredSet(state: MixerState) {
        if (!store.state.value.autoDjEngaged) return
        val playingDeckId = state.decks.entries.firstOrNull { it.value.transportState == DeckTransportState.PLAYING }?.key
        val freedDeckId = state.decks.entries.firstOrNull { it.value.transportState == DeckTransportState.STOPPED }?.key
        if (playingDeckId == null) return
        if (freedDeckId == null) {
            // Story 3.12 (documented decision): a playing deck exists but no genuinely-STOPPED
            // freed deck to re-arm onto (e.g. the other deck restored HELD->PAUSED) — nothing to
            // hang on; normalize the flag off gracefully instead of leaving a loop over a dead
            // freed deck.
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
        val hadArmedJob = mixCycleJob != null
        logObs(
            "MIX CYCLE: interruptArmedTransition (generation ${armedGeneration + 1}) — cancelled armed job=$hadArmedJob, revoking envelopes",
        )
        mixCycleJob?.cancel()
        mixCycleJob = null
        armedGeneration++ // story 3.4 review fix: orphaned finally blocks see stale generation
        pendingGracePickJob?.cancel()
        pendingGracePickJob = null
        // Diagnosis fix 2026-09-15: a pending cycle retry must die with the interrupt too — a
        // user action or superseding cycle wins; the retry's own live-state re-check would drop
        // it anyway, but cancelling here keeps a stale retry from double-arming a successor.
        pendingMixCycleRetryJob?.cancel()
        pendingMixCycleRetryJob = null
        // Tempo-change re-anchor: whatever was armed is gone — nothing left to re-anchor.
        lastArmedCommit = null
        // Story 3.11: nothing armed means nothing windowed either.
        armedTransitionBoundaryCrossed = false
        // Story 7.4 (AD-32): a user action wins over automation - withdraw any committed blend
        // program too. The engine latches the last evaluated gain/EQ per deck (a cancelled fade
        // never un-mutes), exactly like the envelope revoke below hands the user back to identity
        // state; a newer program or a new load supersedes the latch.
        decks.keys.forEach { audioEnginePort.cancelBlendProgram(it) }
        clearActiveBlendProgram()
        revokeAllEnvelopes()
        // Story 3.12 (Decision A / Implementation rule 1, architect Winston 2026-09-14): a HELD
        // candidate has no boundary left to resume onto once its transition is interrupted — its
        // schedule died with the cycle cancelled above. Promoting HELD to a real, reported state
        // (rather than the pre-3.12 STOPPED+`primed`-flag shim) means it must be explicitly
        // released here, or the projection would report that deck as HELD forever with no
        // wake-up mechanism left to ever leave it (startHeldDeck is the only caller that ever
        // resumes a HELD deck, and its coroutine is exactly what was just cancelled above).
        // Released via the same [completeStopDeckCore] the natural end-of-transition path
        // already uses — full teardown (decoder closed, decode-ahead thread joined,
        // nowPlayingTrackId cleared) — launched on the controller scope so a synchronous caller
        // ([onPlayPause]/[onStop]/[onResetDecks]) is never blocked by [Deck.stop]'s bounded
        // thread join.
        decks.keys.forEach { heldDeckId ->
            if (decks[heldDeckId]?.transportState == DeckTransportState.HELD) {
                scope.launch { completeStopDeckCore(heldDeckId) }
            }
        }
    }

    /**
     * Tempo-change entry point (this session's fix, user decision "re-anchor in place"): replaces
     * [interruptArmedTransition] on [onTempoChanged]. When a mix cycle is genuinely armed and its
     * committed candidate still sits HELD on the freed deck (Story 3.12: a real
     * [DeckTransportState.HELD], same track — no longer the pre-3.12 STOPPED+`primed`-flag
     * shim), the in-flight arm is cancelled and re-run with the SAME outcome — recomputing the boundary, hold pre-roll,
     * tempo lock, and envelopes at the new tempo. The chosen candidate is never discarded, and the
     * envelopes are never revoked: revoking mid-window is exactly the audible-gain-jump +
     * orphaned-loop bug the user reported at 180 BPM (a revoke restores identity gain while the
     * fade was still scheduled, and nothing re-requests a cycle afterwards).
     *
     * The freed deck's tempo is re-locked only when automation still owns it ([relockTempo]); a
     * user currently holding that deck's slider keeps their manual value and the arm recomputes
     * around it. When there is nothing to re-anchor (no armed commit, or the candidate already
     * left the held state — it started, or was swapped by a newer pick), falls back to the
     * historical interrupt: stale envelopes never survive a tempo change (AD-4 user-wins).
     */
    private fun reAnchorOrInterruptArmedTransition() {
        val committed = lastArmedCommit
        if (committed == null) {
            // Grace window (this session's fix): the first pick is still pending and nothing is
            // armed — a tempo tweak must NOT cancel it, because the pending runner deliberately
            // re-checks live state (including the fresh tempo the user is setting) when it fires.
            // The manual interrupts that DO cancel a pending pick remain onTrackTap/onStop etc.
            if (pendingGracePickJob != null) return
            interruptArmedTransition()
            return
        }
        val freedDeckId = committed.deckId
        val freedState = store.state.value.decks[freedDeckId]
        // The candidate must still be HELD on the freed deck - if it already started playing
        // (boundary crossed) or was swapped for a newer pick, there is no armed transition left
        // to re-anchor and the interrupt path applies. Story 3.12: the held candidate's real,
        // reported transport state is DeckTransportState.HELD (no longer the pre-3.12
        // STOPPED+`primed`-flag shim) - checking STOPPED here would always be false post-3.12,
        // permanently defeating the in-place re-anchor and silently falling through to the
        // interrupt path on every tempo change during an armed transition.
        //
        // Reads the LIVE Deck's own transportState (never store.state.value's mirror) - Deck.prime()
        // sets it synchronously the instant MixCycleEngine.commit runs, while the MixerState
        // projection only catches up on the next 200 ms DeckTransportSynced poll tick. A tempo
        // change arriving within that window (a very real case - onTempoChanged has no reason to
        // wait on the poller) would otherwise read the deck's stale pre-commit default and always
        // fall through to interrupt, exactly the bug this comment now documents against
        // regressing.
if (decks[freedDeckId]?.transportState != DeckTransportState.HELD ||
            freedState?.nowPlayingTrackId != committed.track.id
        ) {
            // Diagnosis fix 2026-09-15 (dead-stop): the committed candidate either already left the
            // HELD state (its boundary was crossed and it is audibly mid-fade on the freed deck) or
            // was swapped for a newer pick. A plain interrupt STRANDS the loop in the windowed case:
            // the envelope revoke leaves both decks at identity gain, and nothing ever re-requests a
            // cycle — the mixer keeps sounding but the set stops advancing until the user acts (the
            // reported dead-stop). A swapped candidate was superseded by a successor that already
            // owns the freed deck, so no advance applies.
            val candidateWindowed = freedState?.nowPlayingTrackId == committed.track.id &&
                decks[freedDeckId]?.transportState != DeckTransportState.HELD
            interruptArmedTransition()
            if (candidateWindowed && store.state.value.autoDjEngaged) {
                // Advance like onSkip (AD-17: a mid-transition abort re-picks at the next bar
                // boundary; FR-4.1: no dead air): the candidate deck is now the de-facto playing
                // deck — stop the OLD fade-out deck and re-arm the next cycle onto it. The
                // role-swapped continuation re-checks live engagement, armed generation, and the
                // candidate deck still PLAYING before firing, so a racing user command still wins.
                val oldPlayingDeckId = store.state.value.decks.entries
                    .firstOrNull { it.value.transportState == DeckTransportState.PLAYING && it.key != freedDeckId }
                    ?.key
                if (oldPlayingDeckId != null) {
                    if (store.state.value.decks[oldPlayingDeckId]?.transportState != DeckTransportState.STOPPED) {
                        completeStopDeckCore(oldPlayingDeckId)
                    }
                    maybeContinueAutoDjLoop(
                        nextPlayingDeckId = freedDeckId,
                        nextFreedDeckId = oldPlayingDeckId,
                    )
                }
            }
            return
        }
        val playingDeckId = store.state.value.decks.entries
            .firstOrNull { it.value.transportState == DeckTransportState.PLAYING }?.key
        if (playingDeckId == null || playingDeckId == freedDeckId) {
            interruptArmedTransition()
            return
        }
        // In-place re-anchor: cancel the arm, bump the generation so the old coroutine's finally
        // sees the mismatch and does NOT revoke (the re-arm republishes the envelopes within
        // milliseconds, so there is no revoke-mid-window gain jump — revoking is the bug), then
        // run the arm again with the same candidate. The armed envelopes are never revoked here.
        mixCycleJob?.cancel()
        mixCycleJob = null
        armedGeneration++
        val relockTempo = freedState.automationEngaged[ControlId.TEMPO] == true
        logObs(
            "MIX CYCLE: tempo change — re-anchoring armed transition in place (candidate '" +
                "${committed.track.title}' kept, generation ${armedGeneration}, relockTempo=$relockTempo)",
        )
        mixCycleJob = scope.launch {
            armCommittedTransition(committed, playingDeckId, freedDeckId, relockTempo = relockTempo)
        }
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
        /**
         * CAP-3 (spec-epic7-live-session-followups story 3): while a deck's verified decoded
         * length is still unknown, the memoized lookup re-checks its analysis row on this interval
         * (paced like [DEFAULT_WARM_UP_IDLE_RECHECK_MS]'s philosophy — a known value never
         * re-queried; unknown ones converge on later backfills without re-reading every tick).
         */
        const val VERIFIED_TOTAL_RECHECK_INTERVAL_MS = 5_000L
        const val DEFAULT_WARM_UP_PACING_MS = 1_000L
        const val DEFAULT_WARM_UP_IDLE_RECHECK_MS = 30_000L
        /** Story 7.3 (AC-7): per-process attempts for an outcome that did not complete. */
        const val WARM_UP_MAX_ATTEMPTS = 2

        /** Story 2.19: AD-15's fixed 48 kHz output anchor — the sample rate `EqCurve.coefficientsFor`
         *  computes filter coefficients against. Both engines' own internal `SAMPLE_RATE` constants
         *  are the same fixed value; this is the control-side (Kotlin) copy used only here. */
        const val AUDIO_SAMPLE_RATE_HZ = 48_000

        /**
         * Story 8.3: the audition's bounded wait for the fresh load's identity callback. Covers
         * [Deck.load]'s own open-timeout budget with headroom; a load that has not landed inside
         * it is the [AuditionOutcome.Refused] LOAD_FAILED reason, never a hang. Review 2026-11-11
         * (e): the wait lets the deferred + this deadline decide ONLY — a real load failure waits
         * the full budget (the deck's own error message already surfaces it in the UI); the
         * former statusMessage early-exit is gone (an unrelated mix-cycle DeckMessage during the
         * window produced a spurious LOAD_FAILED). Control-side pacing for a UI action, not
         * musical timing (AD-20).
         */
        const val AUDITION_LOAD_WAIT_MS = 8_000L
        const val AUDITION_LOAD_POLL_MS = 25L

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

        /** Diagnosis fix 2026-09-15: how long a failed/refused mix cycle waits before re-picking. */
        const val MIX_CYCLE_RETRY_DELAY_MS = 2_000L

        /** Diagnosis fix 2026-09-15: consecutive failed cycles tolerated before disengaging. */
        const val MIX_CYCLE_RETRY_MAX_ATTEMPTS = 3

        /**
         * Diagnosis fix 2026-09-15 (scan→verify escalation): pacing for
         * [TrackAnalysisResolver.verifyDecodedLength] during a [onScanLibrary] scan. The scan's own
         * guard refuses to start while any deck is PLAYING, so the real-time-friendly 50 ms pacing
         * of a live detection pass is unnecessary — 2 ms (~85 ms of audio per 4,096-frame chunk
         * decodes per 2 ms) finishes a 3-minute track's length check in a handful of seconds.
         */
        const val SCAN_VERIFY_PACING_MS = 2L

        /**
         * Pacing for every structure/analysis decode a [onScanLibrary] scan drives
         * ([TrackAnalysisResolver.detectAndPersist], [TrackAnalysisResolver.promoteIfEligible],
         * [TrackAnalysisResolver.refreshStructureIfNeeded]) — same rationale and the same value as
         * [SCAN_VERIFY_PACING_MS]: the scan's guard refuses to start while any deck is PLAYING, so
         * the live-safe 50 ms pace buys nothing there, while it costs ~2.2 minutes of wall-clock
         * per track (a 225 s track is 2 638 chunks; 50 ms each) and turned a full-library
         * structure pass into a 5+ hour job. At 2 ms the pace stops being the bottleneck — what
         * remains per track is the decode itself plus the DSP — and `onScanLibrary` additionally
         * stops the scan if a deck starts playing mid-run, so this pace never competes with
         * playback. Never a default anywhere: only the scan may pass it.
         */
        const val SCAN_STRUCTURE_PACING_MS = 2L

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

        /** Story 7.4 (AD-34): the EQ band hand-back window (48 kHz frames) - the same ~1 s AD-4
         *  hand-back the gain fader uses, so every control hands back on one rhythm. */
        const val EQ_RESUME_RAMP_FRAMES = GAIN_RESUME_RAMP_FRAMES

        /** Story 7.4 (AD-34): glide steps across [EQ_RESUME_RAMP_FRAMES], matching the gain count. */
        const val EQ_GLIDE_STEPS = GAIN_GLIDE_STEPS

        /** Story 7.4 (AD-34): per-step pacing, matching the gain hand-back. */
        const val EQ_GLIDE_STEP_DELAY_MS = GAIN_GLIDE_STEP_DELAY_MS
    }
}
