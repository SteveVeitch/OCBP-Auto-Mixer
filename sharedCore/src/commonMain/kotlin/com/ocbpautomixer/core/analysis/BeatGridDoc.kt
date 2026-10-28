package com.ocbpautomixer.core.analysis

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Story 6.2 (AD-26/AD-27) — the **derived** Beat Grid document: the second of AD-26's two schemas
 * (the port produces raw signals — [StructureSignals]; sharedCore derives documents — this type).
 *
 * The doc is an ADDITIVE, presence-gated record stored on the versioned `analysis` row's
 * `beat_grid_doc` BLOB ([AnalysisResult.beatGridDoc]); [AnalysisResult.CURRENT_VERSION] is NOT bumped
 * for a derivation change (a derivation is covered by [StructureSignals.FINGERPRINT] presence — AD-26).
 * It is a **core-derived output** (AD-27): produced by pure `commonMain` logic only
 * ([BeatGridDerivation]), never by a platform kernel.
 *
 * The values are in **source-file frames at the 48 kHz anchor** (AD-28's coordinate space — the same
 * space [StructureSignals.beatPositions] and [BeatGrid.intervalFrames] already use). They are never
 * pre-scaled by tempo at derivation time (AD-28: positions convert once, at schedule time).
 *
 * The doc's [startFrame]/[intervalFrames] mirror the [BeatGrid] that actually reaches the scheduler
 * when [source] is [GridSource.MEASURED]; the doc additionally records the derivation [confidence]
 * and provenance ([source]) that the plain [BeatGrid] cannot carry. The scheduler still schedules on
 * [AnalysisResult.beatGrid] — this doc is the record.
 *
 * @property startFrame the true Downbeat anchor — the first beat of the steady grid, NOT file
 *   position zero (AC-2). Source-file frames at the 48 kHz anchor.
 * @property intervalFrames the measured beat spacing in frames. `0` means "not derivable" (a
 *   marked low-confidence result — see [source]).
 * @property confidence a bounded `0f..1f` derivation confidence (the fraction of detected beats
 *   that land on the fitted grid within the derivation tolerance). Never treated as
 *   analysis-pending (AD-27): a low value marks the fallback, it does not arm AD-8's bounded wait.
 * @property source provenance — [GridSource.MEASURED], [GridSource.BPM_FALLBACK] or
 *   [GridSource.LOW_CONFIDENCE]. Drives whether the row's committed [BeatGrid] is the measured grid
 *   or the MVP BPM-downsampled fallback.
 */
@Serializable
data class BeatGridDoc(
    val startFrame: Long,
    val intervalFrames: Long,
    val confidence: Float,
    val source: GridSource,
) {
    /**
     * Story 6.2 (AD-27) — how the Beat Grid stored alongside this doc was sourced:
     *
     * - [MEASURED] — derived from captured raw structure signals, confident enough to schedule on;
     *   the row's `beatGrid` is the measured `startFrame`/`intervalFrames`.
     * - [BPM_FALLBACK] — the tag fast-path or retained legacy MVP grid (Story 7.2). The explicit
     *   fallback marker is written without decoding or adopting a new structure-measured grid;
     *   legacy anchors are preserved rather than reset to file zero.
     * - [LOW_CONFIDENCE] — derivation was weak/degenerate, or legacy provenance repair found no
     *   usable grid. The existing MVP grid is retained; the capture fingerprint separately records
     *   whether non-empty signals were captured. This marker is NOT analysis-pending (AD-27).
     */
    @Serializable
    enum class GridSource { MEASURED, BPM_FALLBACK, LOW_CONFIDENCE }

    companion object {
        /**
         * Bounded via [ignoreUnknownKeys] so a doc written by a superset build still decodes; a
         * truly forward-incompatible change (a removed/renamed field) fails closed to `null` (the
         * [com.ocbpautomixer.core.metadata.AnalysisRepository] `decodeDoc` contract — a hostile or
         * truncated BLOB is "absent" and the derivation lane re-derives it).
         */
        private val json = Json { ignoreUnknownKeys = true }

        /**
         * Encodes to the `beat_grid_doc` BLOB shape (a `List<Byte>` — [AnalysisResult.beatGridDoc]'s
         * storage shape, mirroring [AnalysisResult.waveformOverview]'s structural-equality rationale).
         * Pure and deterministic: identical docs encode byte-identically (kotlinx.serialization
         * field order is stable), the AD-12 persistence path.
         */
        fun encode(doc: BeatGridDoc): List<Byte> =
            json.encodeToString(serializer(), doc).encodeToByteArray().toList()

        /**
         * Inverse of [encode]. Fail-closed: `null`/truncated/hostile bytes decode to `null` (never a
         * throw), so a corrupt column is treated as "no doc" and optional maintenance repairs its
         * provenance. Unlike missing MVP waveform data, it does not require BPM/key re-detection.
         */
        fun decode(bytes: List<Byte>?): BeatGridDoc? {
            if (bytes == null) return null
            return runCatching {
                json.decodeFromString(serializer(), ByteArray(bytes.size) { bytes[it] }.decodeToString())
            }.getOrNull()?.takeIf { it.hasValidInvariants() }
        }

        /**
         * Enforces this type's documented invariants on a decoded doc (code review 2026-10-19): a
         * parseable-but-invalid doc is treated as absent (fail-closed), so
         * [com.ocbpautomixer.core.analysis.TrackAnalysisResolver]'s `isMeasuredGrid` never trusts one.
         * `confidence` must be finite and in `0f..1f`, frames non-negative, and a
         * [GridSource.MEASURED] grid must carry a real (positive) interval.
         */
        private fun BeatGridDoc.hasValidInvariants(): Boolean =
            confidence.isFinite() && confidence in 0f..1f &&
                startFrame >= 0L &&
                intervalFrames >= 0L &&
                (source != GridSource.MEASURED || intervalFrames > 0L)
    }
}
