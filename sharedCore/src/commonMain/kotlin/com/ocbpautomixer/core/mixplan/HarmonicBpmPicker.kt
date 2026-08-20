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
            val scored = score(track, analysis?.bpm, analysis?.musicalKey, playingBpm, playingKey)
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
            // false when its own bpm/key are fully resolved (see Dev Notes).
            analysisPending = winner.bpm == null,
        )
        mixPlanRepository.recordPlan(plan)
        return plan
    }

    /**
     * Classifies and scores a single candidate. Tier 1 = harmonic-best (in tolerance + compatible
     * key). Tier 2 = in-range-non-harmonic (in tolerance, key absent or incompatible — this is
     * also where an AD-10-degraded "BPM known, key unresolved" candidate lands). Tier 3 =
     * unscoreable/last-resort — either the candidate's own bpm is null (analysis-pending) or
     * [referenceBpm] itself is null (tolerance can't be evaluated for anyone this cycle). `tier ==
     * null` means the candidate has a known bpm that is outside tolerance — not an eligible pick
     * this cycle (Story 3.3's AD-7 softening territory), but still recorded in the plan's
     * candidate pool for inspectability (AD-6).
     */
    private fun score(
        track: LibraryTrack,
        candidateBpm: Float?,
        candidateKey: String?,
        referenceBpm: Float?,
        referenceKey: String?,
    ): ScoredCandidate {
        val harmonic = CamelotWheel.isCompatible(candidateKey, referenceKey)

        if (candidateBpm == null || referenceBpm == null) {
            return ScoredCandidate(track, candidateBpm, candidateKey, tier = 3, bpmScore = 0f, harmonicScore = if (harmonic) 1f else 0f)
        }

        val bpmScore = bpmToleranceScore(candidateBpm, referenceBpm, BPM_TOLERANCE_FRACTION)
        if (bpmScore == null) {
            // Known bpm, outside tolerance: not eligible as a winner this cycle, but the
            // harmonic/bpm scores are still recorded (informational, AD-6 replayability).
            return ScoredCandidate(track, candidateBpm, candidateKey, tier = null, bpmScore = 0f, harmonicScore = if (harmonic) 1f else 0f)
        }

        return if (harmonic) {
            ScoredCandidate(track, candidateBpm, candidateKey, tier = 1, bpmScore = bpmScore, harmonicScore = 1f)
        } else {
            ScoredCandidate(track, candidateBpm, candidateKey, tier = 2, bpmScore = bpmScore, harmonicScore = 0f)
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
