package com.ocbpautomixer.core.core

import com.ocbpautomixer.core.analysis.AnalysisResult
import com.ocbpautomixer.core.analysis.TrackAnalysisResolver
import com.ocbpautomixer.core.audio.AudioEnginePort
import com.ocbpautomixer.core.audio.Deck
import com.ocbpautomixer.core.audio.DeckTransportState
import com.ocbpautomixer.core.metadata.AnalysisRepository
import com.ocbpautomixer.core.metadata.AudioSource
import com.ocbpautomixer.core.metadata.LibraryFilter
import com.ocbpautomixer.core.metadata.LibraryRepository
import com.ocbpautomixer.core.metadata.LibraryTrack
import com.ocbpautomixer.core.metadata.NoRepeatPoolRepository
import com.ocbpautomixer.core.metadata.PoolStateRepository
import com.ocbpautomixer.core.metadata.audioSourceFor
import com.ocbpautomixer.core.mixplan.FilterSnapshot
import com.ocbpautomixer.core.mixplan.HarmonicBpmPicker
import com.ocbpautomixer.core.mixplan.MatchType
import com.ocbpautomixer.core.mixplan.MixPlan
import com.ocbpautomixer.core.mixplan.MixPlanRepository
import com.ocbpautomixer.core.mixplan.RankedPool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Progress events surfaced while a mix cycle runs (Story 3.3). */
sealed interface MixCycleEvent {
    /**
     * The engine is waiting (bounded) for the next candidate's analysis to land before it can
     * commit — the caller surfaces [message] on [deckId]'s existing `statusMessage` channel
     * (UX-DR25 tone; production passes [Command.ANALYZING_MESSAGE]).
     */
    data class Loading(val deckId: DeckId, val message: String) : MixCycleEvent
}

/** How a mix cycle ended (Story 3.3). Recorded outcomes live inside [Committed.plan] / pool state. */
sealed interface MixCycleOutcome {
    /** A candidate was loaded and is playing on the freed deck; its decision record is [plan]. */
    data class Committed(val deckId: DeckId, val track: LibraryTrack, val plan: MixPlan) : MixCycleOutcome

    /**
     * Every ranked candidate was excluded, failed to load, or stayed analysis-pending past the
     * bounded wait — nothing was committed. The exhausted plan (sentinel choice `-1L`) is
     * recorded and `PoolStateRepository` carries the flag.
     */
    data object Exhausted : MixCycleOutcome

    /**
     * The freed deck was not stopped, so the cycle refused up front: no state change, no plan,
     * no pool-state write ("nothing recorded as a commit").
     */
    data object Refused : MixCycleOutcome
}

/**
 * Story 3.3's pick → gate → commit → fall-through engine (AD-6/AD-7/AD-8): turns one
 * [HarmonicBpmPicker.rankCandidates] walk into at most one real commit on a freed deck.
 *
 * One call = one mix cycle. The continuous loop that calls this repeatedly is Story 3.5's job;
 * transition scheduling/envelope is 3.4's; skip/force overrides are 3.6's (`MatchType.OVERRIDE`
 * stays unemitted here).
 *
 * Commit semantics (the story's definition): "commit" means driving the same load mechanics
 * `MixerController.onTrackTap` uses — clear → bounded `Deck.load` → use → unpause → play — so a
 * committed candidate behaves identically to a user-loaded one. Since Story 3.4 Task 6 the final
 * unpause → play pair is conditional ([runCycle]'s `autoplay = false` arms the candidate instead,
 * leaving deferred playback start to the controller's boundary-aligned scheduler). A load timeout/failure
 * (`Deck.lastError` set) is candidate failure, never a hang: the engine falls through to the
 * next ranked candidate per AD-7's stepwise softening and records the failure as
 * `CandidateRecord.attemptFailed` in the cycle's plan (AD-6 replayability).
 *
 * Analysis gating (AD-8): an unanalyzed candidate is never committed. Before giving up on one,
 * the engine waits a bounded time for detection to land — detection is kicked through the single
 * existing resolver lane ([TrackAnalysisResolver.resolve]/[TrackAnalysisResolver.detectAndPersist]
 * over `audioSourceFor(track.uri)`), never a private decode/sidecar path (Story 2.2's contract).
 * The wait bound is measured against the MASTER FRAME CLOCK ([AudioEnginePort.currentFrame]),
 * not wall-clock (AD-20) — the playing deck keeps the clock advancing during a real mix, and
 * tests drive the fake clock deterministically.
 *
 * Exhaustion (AD-7 end state): when nothing commits, an exhausted plan is recorded with the
 * `-1L` sentinel `chosenTrackId` and `exhausted = true`; `MatchType.LEAST_BAD` documents that
 * softening ran to the floor (the sentinel makes "no commit" unambiguous regardless of
 * matchType). `PoolStateRepository.markExhausted` flags the session — safe because the cycle
 * upserts the row at decision time before any exhaustion path can run (the `.sq` UPDATE alone
 * would be a silent no-op on a missing row).
 *
 * Placement: `jvmAndAndroidMain`, beside [MixerController] (AD-18) — it needs [Deck] (JVM
 * threads) and coroutines, exactly like the controller itself. Like the picker, it records plans
 * only through repositories and never touches UI state directly; the caller translates
 * [MixCycleEvent]s/[MixCycleOutcome]s into commands.
 */
class MixCycleEngine(
    private val picker: HarmonicBpmPicker,
    private val decks: Map<DeckId, Deck>,
    private val audioEnginePort: AudioEnginePort,
    private val analysisRepository: AnalysisRepository,
    private val poolStateRepository: PoolStateRepository,
    private val noRepeatPoolRepository: NoRepeatPoolRepository,
    private val mixPlanRepository: MixPlanRepository,
    private val trackAnalysisResolver: TrackAnalysisResolver,
    /** Story 3.6: force-track override (FR-3.6, AD-6) — looks up a track by primary key when
     *  the caller bypasses the picker. */
    private val libraryRepository: LibraryRepository,
    /**
     * Bounded-wait budget for one candidate's analysis to land, in MASTER-CLOCK frames
     * (48 kHz anchor: 2_880_000 frames = 60 s). Injectable for tests.
     */
    private val analysisCommitWaitFrames: Long = DEFAULT_ANALYSIS_COMMIT_WAIT_FRAMES,
    /** Poll pacing while waiting on detection (a pacing delay, not musical timing — AD-20 governs musical timing only). */
    private val pollIntervalMs: Long = 250L,
    /**
     * Liveness guard for the bounded wait (code review 2026-08-21): consecutive polls with an
     * unchanged master-frame count before the wait expires anyway. At the default 250 ms pacing
     * this is ~3 s of frozen output clock. Injectable for tests (a large value disables it).
     */
    private val maxStalledPolls: Int = DEFAULT_MAX_STALLED_POLLS,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * Runs one full mix cycle. See the class KDoc for semantics.
     *
     * @param playingTrackId the currently-playing track (identity exclusion already applied by
     *   the picker; passed for plan recording), or null when nothing plays yet.
     * @param playingBpm the reference BPM from `DeckState.bpm` (never re-derived here), or null
     *   when unresolved — the picker then ranks everything last-resort in library order.
     * @param autoplay Story 3.4 Task 6: when `true` (the historical default) the commit sequence
     *   ends with unpause → play, exactly as Stories 3.3 did. When `false` the sequence STOPS
     *   after clear → load → use — the candidate sits loaded-but-stopped ("armed") and the
     *   CALLER owns deferred playback start (`MixerController`'s boundary-aligned start).
     *   Everything else about the commit is unchanged: plan recorded, no-repeat marked, outcome
     *   is [MixCycleOutcome.Committed].
     */
    suspend fun runCycle(
        sessionId: String,
        activeFilter: LibraryFilter,
        playingDeckId: DeckId,
        freedDeckId: DeckId,
        playingTrackId: Long?,
        playingBpm: Float?,
        autoplay: Boolean = true,
        onEvent: (MixCycleEvent) -> Unit,
        /** Story 3.6 (FR-3.6, AD-6): when set, bypasses the picker entirely and commits this
         *  track onto [freedDeckId] with [MatchType.OVERRIDE]. The normal commit mechanics
         *  (clear → load → use → plan → no-repeat) are unchanged. */
        forceTrackId: Long? = null,
        /** Actual-audible reference BPM (this session's fix): the raw [playingBpm] scaled by the
         *  playing deck's live tempo slider (e.g. 176 BPM x 1.023 ≈ 180 audible). Passed straight
         *  through to [HarmonicBpmPicker.rankCandidates] so scoring compares candidates against
         *  what is REALLY playing; null keeps the raw-value behavior. Never touches the recorded
         *  [MixPlan.playingBpm], which stays the raw analyzed value. */
        playingEffectiveBpm: Float? = null,
    ): MixCycleOutcome = try {
        runCycleBody(sessionId, activeFilter, playingDeckId, freedDeckId, playingTrackId, playingBpm, autoplay,
            onEvent, forceTrackId, playingEffectiveBpm)
    } finally {
        inFlightCandidateTrackId = null
    }

    /** Story 7.3 (AD-27 amendment): the candidate this engine's commit walk is evaluating/loading
     * right now — treated as active by measured-grid promotion until the controller marks it. */
    @Volatile
    var inFlightCandidateTrackId: Long? = null
        private set

    private suspend fun runCycleBody(
        sessionId: String,
        activeFilter: LibraryFilter,
        playingDeckId: DeckId,
        freedDeckId: DeckId,
        playingTrackId: Long?,
        playingBpm: Float?,
        autoplay: Boolean,
        onEvent: (MixCycleEvent) -> Unit,
        forceTrackId: Long?,
        playingEffectiveBpm: Float?,
    ): MixCycleOutcome {
        val freedDeck = decks[freedDeckId] ?: return MixCycleOutcome.Refused
        // Story 5.10 review (decision 2026-10-10): the freed deck is re-armable while STOPPED OR
        // PAUSED — a loaded-but-PAUSED candidate (Story 3.12 stop-as-pause) is committed OVER,
        // replacing the paused track exactly as `MixerController.onTrackTap` replaces a paused
        // deck. HELD and PLAYING remain refused (no forced interrupt of an armed transition or a
        // live second deck — those wait, surfaced by the controller's `autoDjPendingFreeDeck`
        // projection). The commit's clear → load → use mechanics below are identical for both
        // states (loading over a paused deck is the normal onTrackTap path).
        if (freedDeck.transportState != DeckTransportState.STOPPED &&
            freedDeck.transportState != DeckTransportState.PAUSED
        ) {
            return MixCycleOutcome.Refused
        }

        // Story 3.6 (FR-3.6, AD-6): force-track override — bypass the picker entirely and commit
        // the specified track with MatchType.OVERRIDE. The normal commit mechanics (clear → load →
        // use → plan → no-repeat) are unchanged.
        if (forceTrackId != null) {
            inFlightCandidateTrackId = forceTrackId
            val decisionFrame = audioEnginePort.currentFrame()
            val forcedTrack = libraryRepository.getById(forceTrackId)
                ?: return MixCycleOutcome.Refused
            val source = audioSourceFor(forcedTrack.uri)
            audioEnginePort.clearDecodedTrackSource(freedDeckId)
            freedDeck.load(source)
            if (freedDeck.lastError != null) return MixCycleOutcome.Refused
            if (autoplay) {
                audioEnginePort.useDecodedTrackSource(freedDeckId)
                audioEnginePort.setDecodedSourcePaused(freedDeckId, false)
                freedDeck.play()
            } else {
                // handoff/teardown-fix 2026-09-09: a deferred-start (held) candidate is loaded and
                // engaged in the render graph but NOT yet playing — it sits STOPPED until the armed
                // transition's startHeldDeck unpauses it at the bar boundary. Engine-pause it now
                // so the writer skips it (no underrun on the empty ring during the hold), and
                // deck.prime() it so the decode-ahead thread fills the ring while held — startHeldDeck's
                // play() then flips PLAYING onto a full ring (zero underrun burst at the boundary).
                // Engagement ordering (sprint-change 2026-09-09): PAUSE before ENGAGE — the writer
                // must never see an engaged-but-empty just-cleared ring in the window between
                // useDecodedTrackSource and the pause landing (the [d1Ur/d2Ur] attribution surfaced
                // that exact per-commit 2-underrun burst at startup).
                audioEnginePort.setDecodedSourcePaused(freedDeckId, true)
                audioEnginePort.useDecodedTrackSource(freedDeckId)
                freedDeck.prime()
            }
            val commitFrame = audioEnginePort.currentFrame()
            noRepeatPoolRepository.markPlayed(trackId = forceTrackId, frame = commitFrame, sessionId = sessionId)
            if (playingTrackId != null && playingTrackId > 0L) {
                noRepeatPoolRepository.markPlayed(trackId = playingTrackId, frame = commitFrame, sessionId = sessionId)
            }
            val analysis = runCatching { analysisRepository.loadAnalysis(forceTrackId) }.getOrNull()
            val plan = MixPlan(
                sessionId = sessionId,
                planId = "$sessionId-cycle-$decisionFrame-$forceTrackId",
                decisionFrame = decisionFrame,
                playingTrackId = playingTrackId ?: NO_PLAYING_TRACK_SENTINEL,
                playingBpm = playingBpm,
                playingKey = null,
                candidatePool = emptyList(),
                filterApplied = FilterSnapshot(),
                noRepeatExcluded = emptyList(),
                chosenTrackId = forceTrackId,
                chosenBpm = analysis?.bpm,
                chosenKey = analysis?.musicalKey,
                matchType = MatchType.OVERRIDE,
            )
            mixPlanRepository.recordPlan(plan)
            poolStateRepository.upsert(
                sessionId = sessionId,
                totalPoolSize = 1L,
                analysisPendingCount = 0L,
                exhausted = false,
                lastUpdatedFrame = commitFrame,
            )
            return MixCycleOutcome.Committed(freedDeckId, forcedTrack, plan)
        }

        val decisionFrame = audioEnginePort.currentFrame()
        val ranked = picker.rankCandidates(
            sessionId = sessionId,
            decisionFrame = decisionFrame,
            activeFilter = activeFilter,
            playingTrackId = playingTrackId ?: -1L,
            playingBpm = playingBpm,
            playingEffectiveBpm = playingEffectiveBpm,
        )
        // Decision-time snapshot first: guarantees the pool_state row exists so the exhaustion
        // path's markExhausted UPDATE can never be a silent no-op on a missing row.
        poolStateRepository.upsert(
            sessionId = sessionId,
            totalPoolSize = ranked.totalPoolSize.toLong(),
            analysisPendingCount = ranked.analysisPendingCount.toLong(),
            exhausted = false,
            lastUpdatedFrame = decisionFrame,
        )

        val failedTrackIds = mutableSetOf<Long>()
        for (candidate in ranked.ordered) {
            inFlightCandidateTrackId = candidate.track.id
            val source = audioSourceFor(candidate.track.uri)
            var bpm = candidate.bpm
            var landedKey: String? = null
            if (!candidate.isAnalysisComplete) {
                // AD-8 / Story 5-6: "analysis-pending" is not only `bpm == null` — a tag-sourced
                // candidate arrives with a non-null but LOSSY integer-rounded BPM and never decoded
                // (its sidecar row has waveformOverview == null, Story 5-3's completeness record).
                // Never commit that tag value as if it were detector-grade: surface loading, kick
                // detection through the single resolver lane (which already escalates waveform-less
                // CURRENT_VERSION rows to NeedsDetection), and wait bounded — exactly the never-
                // analyzed path, no second detection lane.
                onEvent(MixCycleEvent.Loading(freedDeckId, Command.ANALYZING_MESSAGE))
                val landed = awaitAnalysis(trackId = candidate.track.id, source = source)
                if (landed == null || landed.bpm == null) continue
                bpm = landed.bpm
                // The plan must record what detection actually found — the ranked candidate's key
                // predates the landing and is null for every pending candidate (code review).
                landedKey = landed.musicalKey
            }

            audioEnginePort.clearDecodedTrackSource(freedDeckId)
            freedDeck.load(source)
            val loadError = freedDeck.lastError
            if (loadError != null) {
                failedTrackIds.add(candidate.track.id)
                continue
            }
            if (autoplay) {
                audioEnginePort.useDecodedTrackSource(freedDeckId)
                audioEnginePort.setDecodedSourcePaused(freedDeckId, false)
                freedDeck.play()
            } else {
                // handoff/teardown-fix 2026-09-09: same as the force-track block — engine-pause the
                // held candidate (writer skips the empty ring, no underrun while held) and prime it
                // so the decode ring fills during the hold; startHeldDeck's play() lands on a full
                // ring instead of a dry one. Pause-before-engage (sprint-change 2026-09-09) as in
                // the force-track block: no window where the writer sees an engaged empty ring.
                audioEnginePort.setDecodedSourcePaused(freedDeckId, true)
                audioEnginePort.useDecodedTrackSource(freedDeckId)
                freedDeck.prime()
            }

            val commitFrame = audioEnginePort.currentFrame()
            noRepeatPoolRepository.markPlayed(trackId = candidate.track.id, frame = commitFrame, sessionId = sessionId)
            // AD-7/AD-6: the outgoing (playing) track has finished its turn — mark it as played
            // so the auto-DJ loop's next cycle (whose freed deck is the old playing deck) won't
            // re-pick it when roles swap. Without this, the old playing track is excluded only by
            // the picker's playingTrackId parameter (one cycle behind) and resurfaces as a valid
            // candidate in the next cycle.
            if (playingTrackId != null && playingTrackId > 0L) {
                noRepeatPoolRepository.markPlayed(trackId = playingTrackId, frame = commitFrame, sessionId = sessionId)
            }
            val plan = buildPlan(
                sessionId = sessionId,
                activeFilter = activeFilter,
                ranked = ranked,
                chosen = candidate.track,
                chosenBpm = bpm,
                // Code review 2026-09-27 (D2): once awaitAnalysis re-detected this candidate, the
                // plan records ONLY what detection landed — never the pre-detection key
                // candidate.key carried (for a pending candidate that key is the lossy tag value
                // Story 5-6 refuses to trust). Directly-ranked (detector-complete) candidates keep
                // their own key; those never touch landedKey.
                chosenKey = if (candidate.isAnalysisComplete) candidate.key else landedKey,
                matchType = candidate.matchType,
                failedTrackIds = failedTrackIds,
                decisionFrame = decisionFrame,
                playingTrackId = playingTrackId,
                playingBpm = playingBpm,
                exhausted = false,
            )
            poolStateRepository.upsert(
                sessionId = sessionId,
                totalPoolSize = ranked.totalPoolSize.toLong(),
                analysisPendingCount = ranked.analysisPendingCount.toLong(),
                exhausted = false,
                lastUpdatedFrame = commitFrame,
            )
            return MixCycleOutcome.Committed(freedDeckId, candidate.track, plan)
        }

        // Nothing committed: AD-7's floor. Record the exhausted plan + flag, surface the state.
        val plan = buildPlan(
            sessionId = sessionId,
            activeFilter = activeFilter,
            ranked = ranked,
            chosen = null,
            chosenBpm = null,
            chosenKey = null,
            matchType = MatchType.LEAST_BAD,
            failedTrackIds = failedTrackIds,
            decisionFrame = decisionFrame,
            playingTrackId = playingTrackId,
            playingBpm = playingBpm,
            exhausted = true,
        )
        poolStateRepository.markExhausted(sessionId)
        return MixCycleOutcome.Exhausted
    }

    /**
     * load-stopped (spec: track-tap-loads-stopped, 2026-10-15): the MANUAL-selection twin of the
     * force-track override block. The deck is already loaded and engine-paused by
     * `MixerController.onTrackTap` (and primed by the controller next), so this does NOT clear,
     * load, or prime anything — it only records the decision: an override [MixPlan]
     * ([MatchType.OVERRIDE], same construction/recording as the in-[runCycle] force-track path),
     * the chosen + playing tracks marked played in the no-repeat pool with the same guards, and a
     * pool-state upsert.
     *
     * Returns [MixCycleOutcome.Committed] for the caller to arm via
     * `MixerController.armCommittedTransition`, or null when the track cannot be resolved (the
     * caller then falls back to starting the loaded track immediately so the user's selection is
     * never silently dropped).
     *
     * @param deckId the already-loaded deck the manual pick landed on (the outcome's deckId / the
     *   arm's freed deck).
     */
    internal fun manualOverrideOutcome(
        sessionId: String,
        deckId: DeckId,
        trackId: Long,
        playingTrackId: Long?,
        playingBpm: Float?,
    ): MixCycleOutcome.Committed? {
        val track = runCatching { libraryRepository.getById(trackId) }.getOrNull() ?: return null
        val decisionFrame = audioEnginePort.currentFrame()
        val commitFrame = audioEnginePort.currentFrame()
        noRepeatPoolRepository.markPlayed(trackId = trackId, frame = commitFrame, sessionId = sessionId)
        // AD-7/AD-6: the outgoing (playing) track has had its turn — mark it so the swap cycle
        // won't re-pick it (same as the picker/force-track paths).
        if (playingTrackId != null && playingTrackId > 0L) {
            noRepeatPoolRepository.markPlayed(trackId = playingTrackId, frame = commitFrame, sessionId = sessionId)
        }
        val analysis = runCatching { analysisRepository.loadAnalysis(trackId) }.getOrNull()
        val plan = MixPlan(
            sessionId = sessionId,
            planId = "$sessionId-cycle-$decisionFrame-$trackId",
            decisionFrame = decisionFrame,
            playingTrackId = playingTrackId ?: NO_PLAYING_TRACK_SENTINEL,
            playingBpm = playingBpm,
            playingKey = null,
            candidatePool = emptyList(),
            filterApplied = FilterSnapshot(),
            noRepeatExcluded = emptyList(),
            chosenTrackId = trackId,
            chosenBpm = analysis?.bpm,
            chosenKey = analysis?.musicalKey,
            matchType = MatchType.OVERRIDE,
        )
        mixPlanRepository.recordPlan(plan)
        // review patch (spec: track-tap-loads-stopped, 2026-10-15): NO pool-state upsert here. A
        // mid-set manual override carries no candidate-pool knowledge — the earlier draft wrote
        // `totalPoolSize = 1L`, which corrupts the persisted pool projection (it would report a
        // one-track pool) for a decision that never assembled a pool at all. The row already exists
        // from the preceding auto cycle and is only meaningfully updated by a real pick
        // ([runCycle]); markPlayed + the recorded override MixPlan are this path's only writes.
        return MixCycleOutcome.Committed(deckId, track, plan)
    }

    /**
     * Waits up to [analysisCommitWaitFrames] of MASTER-CLOCK time for [trackId]'s analysis to
     * land, kicking detection through the single resolver lane. Returns the landed result, or
     * null when the bound elapsed without a definitive answer. A CURRENT_VERSION sidecar row
     * with a null BPM is definitive ("detection ran, found nothing") and returns immediately —
     * an unanalyzable track must not stall every future cycle for the full bound. Story 5-6: a
     * CURRENT_VERSION row written only by a tag/sidecar fast-path (lossy integer-rounded bpm, null
     * waveform) is NOT definitive — the poll keeps waiting until the re-detection this function
     * launched lands a row only a genuine detection pass writes (waveform-bearing, or a null bpm);
     * the resolver already escalates such rows to NeedsDetection on the fast path.
     *
     * The frame-clock deadline only advances while the audio output runs; if the clock freezes
     * mid-wait (output stopped/lost after the cycle began), the deadline would never trip and
     * the cycle would hang forever. The stalled-poll escape closes that: after
     * [maxStalledPolls] consecutive polls with an unchanged frame count, the wait expires as if
     * the bound had elapsed (code review 2026-08-21 — pure frame-clock discipline, no wall-clock
     * scheduling: the stall counter is a liveness guard, not a timing source).
     */
    /** Controller enriches the same picker plan after schedule-time conversion (AD-6/28). */
    fun recordScheduledPlan(plan: MixPlan) { mixPlanRepository.updateScheduledPlan(plan) }

    /** Story 7.3: nearest-to-play order for library warm-up — the picker's side-effect-free ranking
     * (records no MixPlan), so warm-up never forks a second ranking implementation. */
    fun rankForWarmUp(
        sessionId: String,
        activeFilter: LibraryFilter,
        playingTrackId: Long,
        playingBpm: Float?,
        playingEffectiveBpm: Float?,
    ): List<Long> = picker.rankCandidates(
        sessionId, audioEnginePort.currentFrame(), activeFilter, playingTrackId, playingBpm, playingEffectiveBpm,
    ).ordered.map { it.track.id }

    private suspend fun awaitAnalysis(trackId: Long, source: AudioSource): AnalysisResult? {
        // Fast path first: sidecar hit or plausible tag hit — resolve() never decodes.
        val fast = withContext(Dispatchers.IO) {
            runCatching { trackAnalysisResolver.resolve(trackId, source) }.getOrNull()
        }
        // Story 5-6 / code review 2026-09-27: a tag fast-path Instant is CURRENT_VERSION with a
        // plausible integer-rounded bpm but waveformOverview == null (no decode ever ran) — the SAME
        // lossy shape the poll gate below refuses. Only the resolver's genuinely definitive shapes
        // exit here: "detection ran, found nothing" (bpm == null) or a waveform-bearing row. Anything
        // else falls through to the re-detection this function itself kicks (the resolver already
        // escalates waveform-less rows to NeedsDetection, so an Instant here is a fresh tag hit).
        if (fast is TrackAnalysisResolver.Resolution.Instant &&
            (fast.result.bpm == null || fast.result.waveformOverview != null)
        ) {
            return fast.result
        }

        val detectionJob = scope.launch {
            // handoff/sprint-change 2026-09-09: the paced detectAndPersist decode must run on the
            // shared module-level ANALYSIS_DISPATCHER lane (dedicated Thread.MIN_PRIORITY), never
            // Dispatchers.IO — engine-kicked detection must not compete at parity with the
            // real-time writer like the onTrackTap path did before sprint-change 2026-09-08.
            trackRequiredAnalysis {
                withContext(ANALYSIS_DISPATCHER) {
                    runCatching { trackAnalysisResolver.detectAndPersist(trackId, source) }
                }
            }
        }
        try {
            val startFrame = audioEnginePort.currentFrame()
            var lastFrame = startFrame
            var stalledPolls = 0
            while (audioEnginePort.currentFrame() - startFrame < analysisCommitWaitFrames) {
                delay(pollIntervalMs)
                val cached = runCatching { analysisRepository.loadAnalysis(trackId) }.getOrNull()
                if (cached != null && cached.analysisVersion == AnalysisResult.CURRENT_VERSION) {
                    // Story 5-6 / code review 2026-09-27: CURRENT_VERSION alone is NOT final for the
                    // auto-DJ commit. A row a detection pass actually wrote is definitive in TWO
                    // distinguishable shapes:
                    //   - bpm == null                -> "detection ran, found nothing" (unanalyzable;
                    //                                 a CURRENT waveform-bearing row with null BPM hits
                    //                                 this, preserving the old found-nothing early-out);
                    //   - waveformOverview != null   -> detector-complete per Story 5-3's gate (the
                    //                                 real KotlinDetectionPort always produces one,
                    //                                 even empty).
                    // The 2026-09-15 decodedTotalFrames diagnostic marker was a provisional THIRD
                    // shape; code review removed it because MixerController's scan lane writes
                    // decodedTotalFrames onto waveform-less tag rows, which made a lossy tag row
                    // "definitive" after a single scan — exactly the collision Story 5-6 exists to
                    // prevent. Handler waveform-bearing writes are the only trusted proof a
                    // detection ran.
                    // A tag-sourced row (CURRENT + integer-rounded lossy bpm + null overview) is NONE
                    // of these — WITH or without a scan-written decodedTotalFrames marker, the marker
                    // is now meaningless here. So the poll keeps waiting for the re-detection this
                    // function itself kicked — never returning the lossy value to be committed as
                    // detector-grade.
                    if (cached.bpm == null || cached.waveformOverview != null) {
                        return cached
                    }
                }
                // Code review 2026-09-27: once the detection job is COMPLETED and the poll still sees
                // no definitive row, no further write will ever land — stop waiting and treat the
                // candidate as never-landed (the same null the deadline/stall escapes return).
                if (detectionJob.isCompleted) return null
                val now = audioEnginePort.currentFrame()
                stalledPolls = if (now == lastFrame) stalledPolls + 1 else 0
                lastFrame = now
                if (stalledPolls >= maxStalledPolls) return null
            }
            return null
        } finally {
            // Cancel WITHOUT joining: detectAndPersist blocks inside a paced native/JVM decode
            // loop that cooperative cancellation cannot interrupt, and joining would stall the
            // cycle for the full sampling window. The lane self-terminates (bounded 10s window),
            // a late sidecar write is harmless (the next cycle's fast path trusts it), and the
            // same "orphaned bounded work" precedent is Deck's own stuck-open handling.
            detectionJob.cancel()
        }
    }

    private fun buildPlan(
        sessionId: String,
        activeFilter: LibraryFilter,
        ranked: RankedPool,
        chosen: LibraryTrack?,
        chosenBpm: Float?,
        chosenKey: String?,
        matchType: MatchType,
        failedTrackIds: Set<Long>,
        decisionFrame: Long,
        playingTrackId: Long?,
        playingBpm: Float?,
        exhausted: Boolean,
    ): MixPlan {
        val plan = MixPlan(
            sessionId = sessionId,
            // planId is the MixPlans PRIMARY KEY: session-scoped so a fresh session's cycles can
            // never collide with a prior session's rows on the same device (code review 2026-08-21).
            planId = "$sessionId-cycle-$decisionFrame-${chosen?.id ?: EXHAUSTED_CHOICE_SENTINEL}",
            decisionFrame = decisionFrame,
            playingTrackId = playingTrackId ?: NO_PLAYING_TRACK_SENTINEL,
            playingBpm = playingBpm,
            playingKey = ranked.playingKey,
            candidatePool = ranked.candidateRecords.map { record ->
                if (record.trackId in failedTrackIds) record.copy(attemptFailed = true) else record
            },
            filterApplied = FilterSnapshot(
                genre = activeFilter.genre,
                artist = activeFilter.artist,
                album = activeFilter.album,
                year = activeFilter.year,
            ),
            noRepeatExcluded = ranked.excludedIds,
            chosenTrackId = chosen?.id ?: EXHAUSTED_CHOICE_SENTINEL,
            chosenBpm = chosenBpm,
            chosenKey = chosenKey,
            matchType = matchType,
            exhausted = exhausted,
        )
        mixPlanRepository.recordPlan(plan)
        return plan
    }

    companion object {
        /** 60 seconds at the fixed 48 kHz output anchor (AD-15) — the default bounded-wait budget,
         *  sized for one full 60 s-window analysis pass at 50 ms chunk pacing (~35-40 s wall-clock,
         *  sprint-change 2026-09-08) plus margin (handoff/sprint-change 2026-09-09: the old 10 s
         *  bound could never span a full pass, so the first cycle churned candidate-to-candidate and
         *  exhausted before any analysis landed). */
        const val DEFAULT_ANALYSIS_COMMIT_WAIT_FRAMES = 60L * 48_000

        /**
         * Default stalled-poll budget for [awaitAnalysis]'s liveness guard: 12 consecutive polls
         * with an unchanged master frame count (~3 s at the default pacing) expire the wait.
         */
        const val DEFAULT_MAX_STALLED_POLLS = 12

        /** `MixPlan.chosenTrackId` sentinel meaning "this cycle committed nothing" (exhaustion). */
        const val EXHAUSTED_CHOICE_SENTINEL = -1L

        /** `MixPlan.playingTrackId` sentinel for a cycle that ran with nothing playing. */
        const val NO_PLAYING_TRACK_SENTINEL = -1L
    }
}
