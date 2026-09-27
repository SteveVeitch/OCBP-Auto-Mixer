package com.ocbpautomixer.core.mixplan

import com.ocbpautomixer.core.metadata.AnalysisRepository
import com.ocbpautomixer.core.metadata.AudioSource
import com.ocbpautomixer.core.metadata.LibraryFilter
import com.ocbpautomixer.core.metadata.LibraryRepository
import com.ocbpautomixer.core.metadata.LibraryTrack
import com.ocbpautomixer.core.metadata.NoRepeatPoolRepository
import com.ocbpautomixer.core.metadata.audioSourceFor
import kotlin.math.abs
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * One candidate's position in [HarmonicBpmPicker.rankCandidates]' ordered output (Story 3.3's
 * AD-7 softening ladder). [stage] documents which rung admitted it (0 = strict ±10% + Camelot,
 * 1 = widened ±20% + Camelot, 2 = strict ±10% any key, 3 = least-bad by BPM distance among
 * analyzed candidates, 4 = last resort: analysis-pending OR under-analysis tag-sourced rows);
 * [matchType] is the classification a
 * committed plan would record for it ([MatchType.HARMONIC] for stages 0-1, [MatchType.BPM_ONLY]
 * for stages 2 and 4, [MatchType.LEAST_BAD] for stage 3).
 */
data class RankedCandidate(
    val track: LibraryTrack,
    val bpm: Float?,
    val key: String?,
    val stage: Int,
    val matchType: MatchType,
    val bpmScore: Float,
    val harmonicScore: Float,
    /**
     * Story 5-6: whether the row is DETECTOR-complete ([AnalysisResult.isAnalysisComplete]). A tag-
     * sourced candidate carries a non-null [bpm] but never decoded — it must still be re-detected
     * before commit, so the engine's commit gate reads this exactly like a null bpm ("analysis-
     * pending"), never committing the lossy tag value as if it were detector-grade.
     */
    val isAnalysisComplete: Boolean,
)

/**
 * The full ranked output of one mix-cycle ranking pass (Story 3.3): the ORDERED candidate walk
 * list (best→worst across all ladder stages), the scored [CandidateRecord] trail for the cycle's
 * `MixPlan` (identical shape to what [HarmonicBpmPicker.pickNext] records), and the pool-state
 * snapshot numbers the engine persists via `PoolStateRepository`. Ranking alone records nothing —
 * the engine owns plan recording after commit resolves.
 */
data class RankedPool(
    val ordered: List<RankedCandidate>,
    val candidateRecords: List<CandidateRecord>,
    val excludedIds: List<Long>,
    val playingKey: String?,
    val totalPoolSize: Int,
    val analysisPendingCount: Int,
)

/**
 * Harmonic + BPM next-track picker (Story 3.1, FR-3.3).
 *
 * A standalone, `commonMain`-pure, fully unit-testable class (AD-18) — it is **not** wired into
 * `MixerController`/`MainActivity.kt`/`main.kt` by this story. Wiring it into a continuous,
 * driving loop is Story 3.5's job; calling it at actual commit time (with `Deck.load()`) is
 * Story 3.3's job. See this story's Dev Notes for the full scope-boundary rationale.
 *
 * Takes `canDecode` as an injected function (production wiring passes a platform `DecodePort`'s
 * `::canDecode`) rather than depending on `DecodePort` directly or on the (`jvmAndAndroidMain`,
 * stateful) `Deck` class — `Deck.canLoad(source) = decodePort.canDecode(source)` is a pure
 * delegation, so calling the decode port directly is behaviorally identical and keeps this class
 * entirely `commonMain`.
 *
 * `sessionId` is accepted as a parameter, never originated here — no production `sessionId` source
 * exists anywhere in this codebase yet (verified this story); wiring one up is a future story's job.
 */
class HarmonicBpmPicker(
    private val libraryRepository: LibraryRepository,
    private val analysisRepository: AnalysisRepository,
    private val noRepeatPoolRepository: NoRepeatPoolRepository,
    private val mixPlanRepository: MixPlanRepository,
    private val canDecode: (AudioSource) -> Boolean,
) {

    /**
     * Picks the best next track for [sessionId], or `null` if no eligible candidate exists (the
     * candidate pool was empty after exclusions, or every remaining candidate's known BPM sat
     * outside tolerance and none were analysis-pending). `null` means this story found no pick —
     * Story 3.3's AD-7 stepwise softening takes over from there; this method never invents a
     * fallback pick and never returns the currently-playing track.
     *
     * @param playingBpm The currently-playing deck's reference BPM. **Callers must source this
     *   from `DeckState.bpm` and never independently re-derive/re-detect it** (AC constraint,
     *   Story 2.11) — this function only ever compares against whatever value it's given, it does
     *   not itself read `DeckState`/`MixerState` (this class stays decoupled from that concept
     *   entirely; see Dev Notes on the `commonMain`-pure design). `null` means the reference BPM
     *   itself is unresolved, which makes every candidate unscoreable for this cycle (tier 3),
     *   never promoted to a `HARMONIC`/tier-1 pick just because the *candidate's* own analysis
     *   happens to be complete.
     */
    fun pickNext(
        sessionId: String,
        decisionFrame: Long,
        activeFilter: LibraryFilter,
        playingTrackId: Long,
        playingBpm: Float?,
    ): MixPlan? {
        // AC: "excludes tracks in NoRepeatPoolRepository.excludedTrackIds(sessionId) after first
        // calling purgeExpired" — the repository itself is unbounded; this call bounds it.
        noRepeatPoolRepository.purgeExpired(
            currentFrame = decisionFrame,
            ttlFrames = NO_REPEAT_TTL_FRAMES,
            sessionId = sessionId,
        )
        val excludedIds = noRepeatPoolRepository.excludedTrackIds(sessionId)
        val excludedSet = excludedIds.toSet()

        val playingKey = analysisRepository.loadAnalysis(playingTrackId)?.musicalKey

        val pool = libraryRepository.list(activeFilter).filter { track ->
            track.id != playingTrackId &&
                track.id !in excludedSet &&
                canDecode(audioSourceFor(track.uri))
        }

        var best: ScoredCandidate? = null
        val candidateRecords = mutableListOf<CandidateRecord>()

        for (track in pool) {
            val analysis = analysisRepository.loadAnalysis(track.id)
            val scored = score(track, analysis?.bpm, analysis?.musicalKey, playingBpm, playingKey, analysis?.isAnalysisComplete == true)
            candidateRecords += scored.toCandidateRecord()

            if (scored.tier == null) continue // known bpm, outside tolerance - not eligible this cycle
            if (best == null || scored.isBetterThan(best)) {
                best = scored
            }
        }

        val winner = best ?: return null

        val plan = MixPlan(
            sessionId = sessionId,
            planId = newPlanId(),
            decisionFrame = decisionFrame,
            playingTrackId = playingTrackId,
            playingBpm = playingBpm,
            playingKey = playingKey,
            candidatePool = candidateRecords,
            filterApplied = FilterSnapshot(
                genre = activeFilter.genre,
                artist = activeFilter.artist,
                album = activeFilter.album,
                year = activeFilter.year,
            ),
            noRepeatExcluded = excludedIds,
            chosenTrackId = winner.track.id,
            chosenBpm = winner.bpm,
            chosenKey = winner.key,
            // NOTE (code review, Story 3.1): MatchType has no dedicated "reference BPM unknown"
            // value, so a tier-2 winner (a real, tolerance-verified non-harmonic BPM match) and a
            // tier-3 winner picked only because playingBpm was null (no comparison was even
            // possible) both persist as BPM_ONLY here - they are NOT distinguishable from
            // matchType alone. A future reader who needs to tell them apart must additionally look
            // up the winner's own CandidateRecord in candidatePool (by chosenTrackId): bpmScore >
            // 0f means a real tolerance comparison happened (tier 2); bpmScore == 0f combined with
            // analysisPending == false means the reference BPM was unknown (tier 3, this specific
            // sub-case only - see analysisPending's own doc below for the other tier-3 trigger).
            matchType = if (winner.tier == 1) MatchType.HARMONIC else MatchType.BPM_ONLY,
            // Reflects the WINNING candidate's own analysis state, never the reference's - a
            // tier-3 winner picked only because playingBpm was null still has analysisPending =
            // false when its own bpm/key are fully resolved (see Dev Notes). Story 5-6: a tag-
            // sourced winner (non-null BPM, no waveform) is also incomplete -> analysisPending =
            // true, so a downstream commit gate must re-detect before treating its bpm as real.
            analysisPending = !winner.analysisComplete,
        )
        mixPlanRepository.recordPlan(plan)
        return plan
    }

    /**
     * Ranks the whole eligible pool into ONE ordered walk list implementing Story 3.3's AD-7
     * stepwise-softening ladder (survival: widen BPM tolerance before relaxing key requirements,
     * then fall back to least-bad). The engine walks [RankedPool.ordered] best→worst and commits
     * at the first candidate that survives analysis gating and a successful `Deck.load` — stage
     * order IS the fall-through order.
     *
     * Ladder stages (each candidate appears exactly once, at its first admitting rung):
     * 0. Strict ±[BPM_TOLERANCE_FRACTION] + Camelot-compatible → HARMONIC (the Story 3.1 tier-1 set).
     * 1. Widened ±[WIDENED_BPM_TOLERANCE_FRACTION] + Camelot-compatible → HARMONIC (BPM widened first, key still required).
     * 2. Strict ±[BPM_TOLERANCE_FRACTION], any key → BPM_ONLY (key requirement relaxed second).
     * 3. Every remaining ANALYZED candidate by ascending |bpm − reference| → LEAST_BAD (AD-7's least-bad floor; analyzed-only per spec — analysis-pending candidates are never committed as least-bad).
     * 4. Last-resort tail (analysis-pending `bpm == null` AND Story 5-6 under-analysis tag-sourced rows, in library order) → BPM_ONLY — the engine's re-detect-before-commit territory, never committed unanalyzed.
     *
     * With a null/non-positive reference BPM no comparison is possible for anyone: stages 0-3 are
     * empty and every candidate lands in the stage-4 tail in library order — the same degenerate
     * outcome [pickNext]'s tier-3 path produces, kept consistent deliberately.
     *
     * Exclusions are identical to [pickNext]: the playing track, the session's no-repeat pool
     * (`purgeExpired` runs here too), and undecodable-on-this-target tracks never enter the list.
     * Within a stage, ordering is that stage's score descending with [LibraryRepository.list]'s
     * stable order as the deterministic tie-break; Kotlin's sorts are stable, so equal scores
     * resolve identically on every run.
     *
     * Records NOTHING: unlike [pickNext], no plan is persisted here — the engine records the
     * cycle's plan after commit resolves (with attempted-but-failed markers and the exhausted
     * flag this method cannot know yet).
     */
    fun rankCandidates(
        sessionId: String,
        decisionFrame: Long,
        activeFilter: LibraryFilter,
        playingTrackId: Long,
        playingBpm: Float?,
        /** Actual-audible reference BPM (this session's fix): the user's live playing-deck tempo
         *  slider has scaled the raw analyzed BPM (e.g. 176 BPM x 1.023 slider ≈ 180 audible) —
         *  pass that effective value so scoring compares candidates against what is REALLY
         *  playing the moment the pick runs. When null/non-positive, falls back to [playingBpm]
         *  (the raw analyzed value), so every existing call site stays identical. The recorded
         *  plan still carries the raw [playingBpm] (the controller's lock formula reads the live
         *  tempo itself); only the RANKING reference is effective. */
        playingEffectiveBpm: Float? = null,
    ): RankedPool {
        noRepeatPoolRepository.purgeExpired(
            currentFrame = decisionFrame,
            ttlFrames = NO_REPEAT_TTL_FRAMES,
            sessionId = sessionId,
        )
        val excludedIds = noRepeatPoolRepository.excludedTrackIds(sessionId)
        val excludedSet = excludedIds.toSet()
        val playingKey = analysisRepository.loadAnalysis(playingTrackId)?.musicalKey
        val referenceBpm = playingEffectiveBpm?.takeIf { it > 0f } ?: playingBpm

        val pool = libraryRepository.list(activeFilter).filter { track ->
            track.id != playingTrackId &&
                track.id !in excludedSet &&
                canDecode(audioSourceFor(track.uri))
        }

        // ONE loadAnalysis call per candidate (code review 2026-08-21): records, ladder inputs,
        // and admitted keys all read from this map — never a second/third repository hit.
        val analysesById = pool.associate { it.id to analysisRepository.loadAnalysis(it.id) }

        // Same per-candidate scoring inputs pickNext records in its trail, computed once here.
        val candidateRecords = pool.map { track ->
            val analysis = analysesById[track.id]
            score(track, analysis?.bpm, analysis?.musicalKey, referenceBpm, playingKey, analysis?.isAnalysisComplete == true).toCandidateRecord()
        }

        data class LadderInput(val track: LibraryTrack, val bpm: Float?, val key: String?, val harmonic: Boolean, val analysisComplete: Boolean)

        val inputs = pool.map { track ->
            val analysis = analysesById[track.id]
            LadderInput(
                track,
                analysis?.bpm,
                analysis?.musicalKey,
                CamelotWheel.isCompatible(analysis?.musicalKey, playingKey),
                analysis?.isAnalysisComplete == true,
            )
        }

        val rankedById = LinkedHashMap<Long, RankedCandidate>()

        fun admit(stage: Int, matchType: MatchType, admitted: List<LadderInput>, bpmScoreOf: (LadderInput) -> Float) {
            for (candidate in admitted) {
                if (rankedById.containsKey(candidate.track.id)) continue
                rankedById[candidate.track.id] = RankedCandidate(
                    track = candidate.track,
                    bpm = candidate.bpm,
                    key = candidate.key,
                    stage = stage,
                    matchType = matchType,
                    bpmScore = bpmScoreOf(candidate),
                    harmonicScore = if (candidate.harmonic) 1f else 0f,
                    isAnalysisComplete = candidate.analysisComplete,
                )
            }
        }

        if (referenceBpm != null && referenceBpm > 0f) {
            fun inTolerance(bpm: Float, fraction: Float): Float? =
                bpmToleranceScore(bpm, referenceBpm, fraction)

            val stage0 = inputs.mapNotNull { input ->
                val bpm = input.bpm ?: return@mapNotNull null
                // Story 5-6: a tag-sourced candidate (non-null BPM, no waveform) is NEVER treated as
                // a best/harmonic match — the tag value is lossy and undecoded (AD-8, picker parity
                // with the resolver's waveform gate). It lands only in the stage-4 last-resort tail.
                if (!input.analysisComplete) return@mapNotNull null
                if (!input.harmonic) return@mapNotNull null
                val s = inTolerance(bpm, BPM_TOLERANCE_FRACTION) ?: return@mapNotNull null
                input to s
            }.sortedByDescending { it.second }.map { it.first }
            admit(0, MatchType.HARMONIC, stage0) { c -> inTolerance(c.bpm!!, BPM_TOLERANCE_FRACTION)!! }

            val stage1 = inputs.mapNotNull { input ->
                val bpm = input.bpm ?: return@mapNotNull null
                if (!input.analysisComplete) return@mapNotNull null
                if (!input.harmonic) return@mapNotNull null
                val s = inTolerance(bpm, WIDENED_BPM_TOLERANCE_FRACTION) ?: return@mapNotNull null
                input to s
            }.sortedByDescending { it.second }.map { it.first }
            admit(1, MatchType.HARMONIC, stage1) { c -> inTolerance(c.bpm!!, WIDENED_BPM_TOLERANCE_FRACTION)!! }

            val stage2 = inputs.mapNotNull { input ->
                val bpm = input.bpm ?: return@mapNotNull null
                if (!input.analysisComplete) return@mapNotNull null
                val s = inTolerance(bpm, BPM_TOLERANCE_FRACTION) ?: return@mapNotNull null
                input to s
            }.sortedByDescending { it.second }.map { it.first }
            admit(2, MatchType.BPM_ONLY, stage2) { c -> inTolerance(c.bpm!!, BPM_TOLERANCE_FRACTION)!! }

            val stage3 = inputs.mapNotNull { input ->
                val bpm = input.bpm ?: return@mapNotNull null
                if (!input.analysisComplete) return@mapNotNull null
                input to abs(bpm - referenceBpm)
            }.sortedBy { it.second }.map { it.first }
            admit(3, MatchType.LEAST_BAD, stage3) { 0f }
        }

        // Stage 4 tail: whatever the ladder did not admit - analysis-pending AND tag-sourced (Story 5-6)
        // candidates when a usable reference BPM exists, or EVERY candidate when it does not
        // (library order preserved). The engine re-detects the tag-sourced candidates before commit.
        admit(4, MatchType.BPM_ONLY, inputs) { 0f }

        return RankedPool(
            ordered = rankedById.values.toList(),
            candidateRecords = candidateRecords,
            excludedIds = excludedIds,
            playingKey = playingKey,
            totalPoolSize = pool.size,
            analysisPendingCount = inputs.count { !it.analysisComplete },
        )
    }

    /**
     * Classifies and scores a single candidate. Tier 1 = harmonic-best (in tolerance + compatible
     * key). Tier 2 = in-range-non-harmonic (in tolerance, key absent or incompatible — this is
     * also where an AD-10-degraded "BPM known, key unresolved" candidate lands). Tier 3 =
     * unscoreable/last-resort — the candidate's own bpm is null (analysis-pending), the candidate
     * is tag-sourced under-analysis (Story 5-6: non-null BPM but no decoder waveform — the lossy
     * tag value must never win a harmonic/tier match), or [referenceBpm] itself is null (tolerance
     * can't be evaluated for anyone this cycle). `tier == null` means the candidate has a known bpm
     * that is outside tolerance — not an eligible pick this cycle (Story 3.3's AD-7 softening
     * territory), but still recorded in the plan's candidate pool for inspectability (AD-6).
     */
    private fun score(
        track: LibraryTrack,
        candidateBpm: Float?,
        candidateKey: String?,
        referenceBpm: Float?,
        referenceKey: String?,
        analysisComplete: Boolean,
    ): ScoredCandidate {
        val harmonic = CamelotWheel.isCompatible(candidateKey, referenceKey)

        if (candidateBpm == null || referenceBpm == null || !analysisComplete) {
            return ScoredCandidate(track, candidateBpm, candidateKey, tier = 3, bpmScore = 0f, harmonicScore = if (harmonic) 1f else 0f, analysisComplete = analysisComplete)
        }

        val bpmScore = bpmToleranceScore(candidateBpm, referenceBpm, BPM_TOLERANCE_FRACTION)
        if (bpmScore == null) {
            // Known bpm, outside tolerance: not eligible as a winner this cycle, but the
            // harmonic/bpm scores are still recorded (informational, AD-6 replayability).
            return ScoredCandidate(track, candidateBpm, candidateKey, tier = null, bpmScore = 0f, harmonicScore = if (harmonic) 1f else 0f, analysisComplete = analysisComplete)
        }

        return if (harmonic) {
            ScoredCandidate(track, candidateBpm, candidateKey, tier = 1, bpmScore = bpmScore, harmonicScore = 1f, analysisComplete = analysisComplete)
        } else {
            ScoredCandidate(track, candidateBpm, candidateKey, tier = 2, bpmScore = bpmScore, harmonicScore = 0f, analysisComplete = analysisComplete)
        }
    }

    @OptIn(ExperimentalUuidApi::class)
    private fun newPlanId(): String = Uuid.random().toString()

    private data class ScoredCandidate(
        val track: LibraryTrack,
        val bpm: Float?,
        val key: String?,
        val tier: Int?,
        val bpmScore: Float,
        val harmonicScore: Float,
        /** Story 5-6: detector-completeness at scoring time (redundant with [tier] only while [tier] stays the classification single-source; kept explicit for [pickNext]'s analysisPending record). */
        val analysisComplete: Boolean,
    ) {
        /** Strictly better only — an exact tie keeps the earlier (already-chosen) candidate, giving [LibraryRepository.list]'s own stable order as the deterministic tie-break (see Dev Notes). */
        fun isBetterThan(current: ScoredCandidate): Boolean {
            val currentTier = current.tier ?: return true // unreachable (current always has a tier), defensive
            val thisTier = tier ?: return false
            if (thisTier != currentTier) return thisTier < currentTier
            return bpmScore > current.bpmScore
        }

        fun toCandidateRecord() = CandidateRecord(
            trackId = track.id,
            bpm = bpm,
            key = key,
            harmonicScore = harmonicScore,
            bpmScore = bpmScore,
            totalScore = (harmonicScore + bpmScore) / 2f,
        )
    }

    companion object {
        /**
         * Fixed at 10% — the upper/more permissive end of the PRD's "≈±8–10%" range, chosen to
         * maximize how often a harmonic-tier candidate is available before Story 3.3's AD-7
         * softening would ever need to widen further. See Dev Notes for full rationale.
         */
        const val BPM_TOLERANCE_FRACTION = 0.10f

        /**
         * Story 3.3's AD-7 stepwise-softening rung: the widened BPM tolerance (ladder stage 1)
         * applied BEFORE any key requirement is relaxed — BPM widens first, key compatibility
         * stays mandatory until stage 2. Doubles the strict tolerance; no spec pins a number, so
         * this is a tunable default documented here.
         */
        const val WIDENED_BPM_TOLERANCE_FRACTION = 0.20f

        /**
         * 45 minutes of frames at the fixed 48 kHz output anchor (AD-15) — no PRD/architecture doc
         * gives a number; this is tied to the PRD's own 45-minute hands-free session success
         * criterion. Tunable default, not a hard requirement. See Dev Notes.
         */
        const val NO_REPEAT_TTL_FRAMES = 45L * 60 * 48_000

        /**
         * Returns a `0f..1f` closeness score (`1f` = exact match, `0f` = at the tolerance
         * boundary), or `null` if [candidateBpm] sits outside `+/-[toleranceFraction]` of
         * [referenceBpm] (or [referenceBpm] is non-positive).
         */
        internal fun bpmToleranceScore(candidateBpm: Float, referenceBpm: Float, toleranceFraction: Float): Float? {
            if (referenceBpm <= 0f) return null
            val toleranceWindow = referenceBpm * toleranceFraction
            val diff = abs(candidateBpm - referenceBpm)
            if (diff > toleranceWindow) return null
            return 1f - (diff / toleranceWindow)
        }
    }
}
