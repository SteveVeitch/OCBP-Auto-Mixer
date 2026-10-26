package com.ocbpautomixer.core.mixplan

import kotlinx.serialization.Serializable

/**
 * The outcome type of a single mix-cycle decision (AD-6).
 *
 * - [HARMONIC]: best candidate matched on both BPM range and Camelot key.
 * - [BPM_ONLY]: best candidate matched on BPM range but not harmonically.
 * - [LEAST_BAD]: no candidate matched either criterion; picked the least-bad
 *   option from the softened pool (AD-7).
 * - [OVERRIDE]: user forced a specific track regardless of the picker's score.
 */
@Serializable
enum class MatchType {
    HARMONIC,
    BPM_ONLY,
    LEAST_BAD,
    OVERRIDE,
}

/**
 * A snapshot of the filter active at decision time — enough for a human (or
 * debugger) to understand what pool the picker was searching against.
 */
@Serializable
data class FilterSnapshot(
    val genre: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val year: String? = null,
) {
    val isActive: Boolean get() = genre != null || artist != null || album != null || year != null
}

/**
 * A single scored candidate as recorded at decision time (AD-6).
 */
@Serializable
data class CandidateRecord(
    val trackId: Long,
    val bpm: Float?,
    val key: String?,
    val harmonicScore: Float,
    val bpmScore: Float,
    val totalScore: Float,
    /**
     * Story 3.3: the engine attempted `Deck.load()` on this candidate and the load failed or
     * timed out (`Deck.lastError` set) — attempted-but-failed, recorded for AD-6 replayability.
     * The engine then fell through to the next ranked candidate (AD-7). Defaults false so plans
     * recorded before this story decode unchanged.
     */
    val attemptFailed: Boolean = false,
)

/**
 * MixPlan — the first-class decision record for each mix cycle (AD-6/AD-12).
 *
 * "Each mix cycle records its decision inputs: candidate pool → filter
 * no-repeat/pool → score harmonic+BPM → choose best → commit." This is
 * inspectable, serializable, replayable, persisted.
 *
 * This story provides the data class and persistence skeleton only. The picker
 * (Story 3.1) and commit-gating logic (Story 3.3) own the live logic that
 * produces `MixPlan` instances.
 *
 * Stored as a `kotlinx.serialization` BLOB in the `mix_plans` table —
 * schema-agnostic, future-proof, no column-per-field churn (AC-4).
 */
@Serializable
data class MixPlan(
    val sessionId: String,
    val planId: String,
    val decisionFrame: Long,
    val playingTrackId: Long,
    val playingBpm: Float?,
    val playingKey: String?,
    val candidatePool: List<CandidateRecord> = emptyList(),
    val filterApplied: FilterSnapshot = FilterSnapshot(),
    val noRepeatExcluded: List<Long> = emptyList(),
    val chosenTrackId: Long,
    val chosenBpm: Float?,
    val chosenKey: String?,
    val matchType: MatchType,
    /**
     * Story 3.1 (reclassified Story 5-6): true when the WINNING candidate was not detector-complete
     * at scoring time — a bpm-less (never-analyzed) row OR a tag-sourced row (non-null lossy bpm,
     * `waveformOverview == null`). Both kinds must be re-detected through the single resolver lane
     * before the engine commits them; a commit gate reads this flag to decide whether the bounded
     * re-detect wait is required. Defaults false so legacy plans decode unchanged.
     */
    val analysisPending: Boolean = false,
    /**
     * Story 3.3: true when the cycle's AD-7 softening exhausted every candidate (all excluded,
     * failed to load, or analysis-pending past the bounded wait) and nothing was committed —
     * [chosenTrackId] then carries the `-1L` "no commit" sentinel. The same exhaustion is flagged
     * in `PoolStateRepository`. Defaults false so legacy plans decode unchanged.
     */
    val exhausted: Boolean = false,
    /** Additive AD-28 record; absent on pre-structure plans and preserved by session serialization. */
    val structureSchedule: StructureScheduleDecision? = null,
)

@Serializable
data class StructureScheduleDecision(
    val startAudibleFrame: Long,
    val endAudibleFrame: Long,
    val phraseStartSourceFrame: Long?,
    val mixOutSourceFrame: Long?,
    val mixOutAudibleFrame: Long?,
    val usedPhraseMap: Boolean,
    val usedOutro: Boolean,
    val mode: String,
    val committedTempo: Float,
    val patternId: String = "classic-crossfade",
    val requestedPatternId: String = patternId,
    val incomingPreRollFrames: Long = 0L,
)
