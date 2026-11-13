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
    /**
     * Story 7.5 (AD-28 as amended / AD-35): the Alignment Point A — the incoming track's first
     * steady downbeat, aligned to an outgoing Phrase Boundary or the bar fallback — in the PLAN
     * (playing-deck audible) space. Also the policy marker: null = a LEGACY row whose
     * [startAudibleFrame] is the transition start (= the old alignment point) and the incoming
     * deck was held SILENT through its pre-roll; non-null = the post-7.5 policy where
     * [startAudibleFrame] is the Audible Blend Start S = A − run-up, the incoming curve is
     * audibly active from S, and the total envelope covers D = max(selected window, run-up).
     * Any reader must branch on this field, never on epoch guessing.
     */
    val alignmentAudibleFrame: Long? = null,
    /**
     * Story 7.5: the REQUESTED total audible duration at scheduling time — max(selected window,
     * incoming run-up) per the approved rule — before any compression. Every row the 7.5+
     * engine persists carries it (`null` only on rows the pre-7.5 engine wrote, including rows
     * whose serialization predates this field); the actually executed duration remains
     * `endAudibleFrame − startAudibleFrame`.
     */
    val requestedDurationAudibleFrames: Long? = null,
    /**
     * Story 7.5: which precedence class the 2026-10-31 rule selected — `full-phrase`,
     * `extended-phrase`, `full-bar`, `extended-bar`, `compressed-bar`, `compressed-phrase`,
     * `missed-alignment` (a compressed handoff that lands before A), or `prompt` (the
     * emergency survival floor). `null` on legacy rows. Vocabulary is additive; readers treat
     * unknown strings honestly ("other recorded outcome") rather than guessing.
     */
    val selectionOutcome: String? = null,
    /**
     * Story 7.5: the honest degradation reason when the requested full/extended window could
     * not be honored (ceiling unreachable, alignment unanchored, runway exhausted at the
     * minimum-envelope floor, ...). Short, log-safe; `null` when the full fit succeeded or on
     * legacy rows.
     */
    val degradeReason: String? = null,
    /**
     * Story 8.6 (AD-30, the AD-28 Recorded-clause pattern — additive, trailing, nullable with
     * legacy-safe defaults, no migration): the Owner Cue (Preferred Transition Start)
     * evaluation. `true` = the outgoing track's cue anchored this plan's Alignment Point
     * (S = A − R by construction, the default search skipped); `false` = a cue was evaluated
     * but NOT honored (see [cueNotHonoredReason]) and the untouched default search delivered
     * the outcome recorded here; `null` = no cue was evaluated (legacy rows and cue-less
     * tracks schedule byte-identically to pre-8.6). Arm-time interaction: a cue-honored plan
     * later rebuilt by the prompt safety valve keeps `cueHonored = true` beside the rebuilt
     * outcome — the planner's cue decision vs the executed shape, the rebuild's existing
     * provenance pattern (the same treatment `phraseStartSourceFrame` gets when the geometry
     * moves).
     */
    val cueHonored: Boolean? = null,
    /**
     * Story 8.6 (AD-30): why a present cue was not honored — KEYED TO THE FAILURE MODE (the
     * owner's recorded ruling): `cue-compression-only` whenever a compressed envelope at the
     * cue would fit, whatever failed the full/extended class (a full envelope past the
     * Mix-Out ceiling, an unreachable `S = A − R < lead`, ...); compression-honoring is
     * deferred wholesale, the full/extended class always wins. `cue-no-viable-envelope` when
     * NOTHING at the cue fits — no full/extended AND no compressed envelope can anchor there
     * (a past-ceiling cue with no compressed fit, an S-unreachable cue whose clamped
     * compressed envelope also stays below the minimum-envelope floor, an
     * off-lattice/degenerate null reading, or a past-EOF position). `null` when the cue was
     * honored or when no cue was evaluated. Closed vocabulary — readers treat unknown strings
     * honestly ("other recorded reason") rather than guessing.
     */
    val cueNotHonoredReason: String? = null,
    /**
     * Story 8.6 (AD-30): the cue's snapped bar line in SOURCE-file frames at the 48 kHz anchor
     * — the honored anchor, or the failed candidate's position when not honored. Set whenever
     * a cue with a NON-NULL snapped reading was evaluated (honored or not); `null` when no cue
     * was evaluated, and for a degenerate null-reading cue (recorded not-honored with a null
     * anchor — the honest "before bar 1" document has no snapped bar line). The doc's stored
     * [com.ocbpautomixer.core.analysis.OwnerCueDoc.exactFrame] is never moved by any of this.
     */
    val cueAnchorSourceFrame: Long? = null,
    /**
     * Story 8.6 (AD-29 closure): the outgoing track's grid provenance for this plan — `true`
     * when the plan was scheduled on the Effective (owner-calibrated) grid, `false` when the
     * outgoing read used the committed grid despite owner documents being present (a
     * cued-but-uncalibrated track — including a row whose calibration doc is present but
     * FAILS to decode: corrupt bytes read as no calibration, `ownerGridOf` null → the
     * committed grid is used while the surviving cue records `false`; a fail-closed row with
     * no other owner document reads as no owner documents at all and stays `null`), `null`
     * when the outgoing row carries no owner documents (byte-identical legacy rows). The
     * Effective Grid resolution itself is
     * [com.ocbpautomixer.core.analysis.effectiveGridOf]'s single lane; this flag only records
     * which grid a plan's lattice came from.
     */
    val ownerGridUsed: Boolean? = null,
)
