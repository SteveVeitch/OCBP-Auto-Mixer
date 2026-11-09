package com.ocbpautomixer.core.analysis

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * Story 6.2 (AD-26/AD-27) — the **derived** Beat Grid document: the second of AD-26's two schemas
 * (the port produces raw signals — [StructureSignals]; sharedCore derives documents — this type).
 *
 * The doc is an ADDITIVE, presence-gated record stored on the versioned `analysis` row's
 * `beat_grid_doc` BLOB ([AnalysisResult.beatGridDoc]); [AnalysisResult.CURRENT_VERSION] is NOT bumped
 * for a derivation change (a derivation is covered by [derivationFingerprint] — AD-26). It is a
 * **core-derived output** (AD-27): produced by pure `commonMain` logic only ([BeatGridDerivation]),
 * never by a platform kernel.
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
 * @property derivationFingerprint Story 6.5 (AD-26) — the derivation-algorithm marker
 *   ([FINGERPRINT]), presence-checked exactly like [PhraseMapDoc.derivationFingerprint]. A doc
 *   encoded before the robust interval fit has no such field and decodes as **absent** (stale), so
 *   `isMeasuredGrid` stops trusting it, `Instant.gridRefreshNeeded` is true and Story 7.3's
 *   `isPromotionEligible` queues the row for re-derivation. This is how a *derivation* change is
 *   versioned without touching [AnalysisResult.CURRENT_VERSION] (reserved for raw-signal semantics)
 *   or [StructureSignals.FINGERPRINT] (which records "captured", not "how derived").
 */
@Serializable
data class BeatGridDoc(
    val startFrame: Long,
    val intervalFrames: Long,
    val confidence: Float,
    val source: GridSource,
    val derivationFingerprint: String = FINGERPRINT,
    /** A retained, previously measured commit is not automatically a trusted current derivation.
     * Its coordinates survive marker repair/weak capture so a BPM-range change cannot rescale it.
     * Kept only on fallback/weak docs; a successful promotion replaces it with a fresh MEASURED doc. */
    val retainedMeasuredGrid: BeatGrid? = null,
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
         * Story 6.5 (AD-26) — the derivation-algorithm marker. Bumped when the *derivation* changes
         * (never when the raw signals change — that is [StructureSignals.FINGERPRINT]). The current
         * value identifies the CAP-1 (2026-11-08, level-change amendment 2026-11-09)
         * groove-establishment anchor ("bar 1 is the bar the groove actually establishes — the
         * earliest steady-region bar whose envelope level materially DIFFERS, either direction, from
         * what entered it — not the first merely-steady pad bar") layered on the robust comb-search
         * + least-squares interval fit (the superseded `beat-grid/robust-interval-fit-v2` derivation
         * that replaced the median of 10 ms-quantised onset gaps). A doc under a superseded
         * fingerprint decodes stale ([decode] returns `null`), so every previously measured grid —
         * the whole live library — re-derives through the existing Story 7.3 warm-up queue at
         * lowest priority.
         */
        const val FINGERPRINT = "beat-grid/established-groove-v1"

        /**
         * Bounded via [ignoreUnknownKeys] so a doc written by a superset build still decodes; a
         * truly forward-incompatible change (a removed/renamed field) fails closed to `null` (the
         * [com.ocbpautomixer.core.metadata.AnalysisRepository] `decodeDoc` contract — a hostile or
         * truncated BLOB is "absent" and the derivation lane re-derives it).
         *
         * [encodeDefaults] is required so [derivationFingerprint] is always written — the presence
         * check in [decode] depends on it (mirrors [PhraseMapDoc]).
         */
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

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
         *
         * Story 6.5: a doc without [derivationFingerprint] (every doc encoded before the robust
         * interval fit) also decodes to `null` — stale, not absent — so the row is re-derived through
         * the existing marker-repair + Story 7.3 promotion path. No schema change, no migration.
         */
        fun decode(bytes: List<Byte>?): BeatGridDoc? = decodeDocument(bytes, requireCurrent = true)

        /**
         * Coordinate provenance ONLY, never derivation trust. A valid legacy/superseded measured
         * document can protect the committed source-frame grid from BPM-range rescaling while
         * [decode] still returns null and promotion remains necessary. The caller must compare
         * these coordinates with its row's committed grid before relying on them.
         */
        fun committedMeasuredGrid(bytes: List<Byte>?): BeatGrid? =
            decodeDocument(bytes, requireCurrent = false)?.let { doc ->
                if (doc.source == GridSource.MEASURED) BeatGrid(doc.startFrame, doc.intervalFrames)
                else doc.retainedMeasuredGrid
            }

        private fun decodeDocument(bytes: List<Byte>?, requireCurrent: Boolean): BeatGridDoc? {
            if (bytes == null) return null
            return runCatching {
                val text = ByteArray(bytes.size) { bytes[it] }.decodeToString()
                if (requireCurrent && "derivationFingerprint" !in json.parseToJsonElement(text).jsonObject) return null
                json.decodeFromString(serializer(), text)
            }.getOrNull()?.takeIf { it.hasValidInvariants(requireCurrent) }
        }

        /**
         * Enforces this type's documented invariants on a decoded doc (code review 2026-10-19): a
         * parseable-but-invalid doc is treated as absent (fail-closed), so
         * [com.ocbpautomixer.core.analysis.TrackAnalysisResolver]'s `isMeasuredGrid` never trusts one.
         * `confidence` must be finite and in `0f..1f`, frames non-negative, and a
         * [GridSource.MEASURED] grid must carry a real (positive) interval. Story 6.5: the doc must
         * also carry the current [FINGERPRINT] (a superseded derivation is stale, not usable).
         */
        private fun BeatGridDoc.hasValidInvariants(requireCurrent: Boolean): Boolean =
            confidence.isFinite() && confidence in 0f..1f &&
                startFrame >= 0L &&
                intervalFrames >= 0L &&
                (!requireCurrent || derivationFingerprint == FINGERPRINT) &&
                (retainedMeasuredGrid == null || (source != GridSource.MEASURED &&
                    retainedMeasuredGrid.startFrame >= 0L && retainedMeasuredGrid.intervalFrames > 0L)) &&
                (source != GridSource.MEASURED || intervalFrames > 0L)
    }
}
