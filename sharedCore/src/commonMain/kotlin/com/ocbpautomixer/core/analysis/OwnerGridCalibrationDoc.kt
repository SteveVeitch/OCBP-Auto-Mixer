package com.ocbpautomixer.core.analysis

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * Story 8.2 (AD-29): the grid-calibration primitive an owner applied — which of the editor's
 * three primitives produced the saved calibration. Recorded verbatim in
 * [OwnerGridCalibrationDoc.primitivesApplied] as provenance; each value is one full primitive
 * application (8.3's primitives UI owns the interaction; this type only records what happened).
 */
@Serializable
enum class OwnerCalibrationPrimitive {
    /** Bar-Index Nudge — select a bar line, set it as bar 1 (whole-bar anchor move). */
    BAR_INDEX_NUDGE,

    /** Beat-Phase Rotate — shift the anchor by ±1 beat or ±½ beat within the bar. */
    BEAT_PHASE_ROTATE,

    /** Interval Micro-Stretch — adjust the bar interval within the AD-29 ±2% bound. */
    INTERVAL_MICRO_STRETCH,
}

/**
 * Story 8.2 (AD-29) — the **owner-authored** grid calibration document: the owner's ear is the
 * direct ground truth for this track's Effective Grid. A third document layer alongside AD-26's
 * two schemas (port raw signals, core-derived docs): an ADDITIVE, presence-gated record
 * on the versioned `analysis` row's `owner_grid_calibration_doc` BLOB
 * ([AnalysisResult.ownerGridCalibrationDoc]). [AnalysisResult.CURRENT_VERSION] is NOT bumped —
 * additive owner documents, never a detector raw-signal-semantics change.
 *
 * Presence keys the **Never-Overwritten Rule** (AD-29): re-derivation, warm-up promotion and
 * re-analysis never overwrite or clear this document — they merge-preserve the column
 * ([com.ocbpautomixer.core.metadata.AnalysisRepository.saveAnalysis]) and never set it in their
 * own guarded structure writes. The calibrated grid is TRUSTED: no confidence fallback, no AD-8
 * wait (the owner is the confidence).
 *
 * The values are in **source-file frames at the 48 kHz anchor** (the same coordinate space as
 * [BeatGrid] and every derived doc) — never pre-scaled by tempo.
 *
 * @property marker the Owner-Authored Marker — presence-checked exactly like the derived docs'
 *   fingerprints; a doc without it decodes fail-closed to absent (stale/hostile → the committed
 *   grid schedules, pre-editor behavior).
 * @property anchorFrame the owner-confirmed bar-1 downbeat in source-file frames. `>= 0`.
 * @property intervalFrames the owner-confirmed beat spacing in source-file frames. `> 0`, and
 *   bounded so the bar/beat lattice math it feeds can never overflow (mirrors
 *   [PhraseMapDoc]'s own interval guard).
 * @property primitivesApplied provenance — which calibration primitives produced this doc.
 * @property priorGridFingerprint provenance — the committed grid document's derivation
 *   fingerprint at edit time (best-effort; `null` when the committed doc was unreadable).
 * @property timestampMs wall-clock provenance stamp (never musical timing — AD-20 owns that).
 */
@Serializable
data class OwnerGridCalibrationDoc(
    val marker: String = MARKER,
    val anchorFrame: Long,
    val intervalFrames: Long,
    val primitivesApplied: List<OwnerCalibrationPrimitive> = emptyList(),
    val priorGridFingerprint: String? = null,
    val timestampMs: Long = 0L,
) {
    companion object {
        /**
         * Story 8.2 (AD-29): the Owner-Authored Marker — keys the Never-Overwritten Rule in
         * every engine write path. Style matches the derived docs' fingerprint constants.
         */
        const val MARKER = "owner-authored-v1"

        /**
         * Bounded via [ignoreUnknownKeys] so a doc written by a superset build still decodes; a
         * truly forward-incompatible change (a removed/renamed field) fails closed to `null`
         * (a hostile or truncated BLOB is "absent" and the committed grid schedules — the
         * [com.ocbpautomixer.core.metadata.AnalysisRepository] `decodeDoc` contract).
         * [encodeDefaults] is required so [marker] is always written — the presence check in
         * [decode] depends on it (mirrors [BeatGridDoc]/[PhraseMapDoc]).
         */
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        /**
         * Encodes to the `owner_grid_calibration_doc` BLOB shape (a `List<Byte>` — the
         * structural-equality precedent). Pure and deterministic: identical docs encode
         * byte-identically (kotlinx.serialization field order is stable), the AD-12 path.
         */
        fun encode(doc: OwnerGridCalibrationDoc): List<Byte> =
            json.encodeToString(serializer(), doc).encodeToByteArray().toList()

        /**
         * Inverse of [encode]. Fail-closed: `null`/truncated/hostile bytes decode to `null`
         * (never a throw), so a corrupt column reads as "uncalibrated" and the committed grid
         * schedules — byte-identical to pre-editor behavior (OGC FR-13).
         */
        fun decode(bytes: List<Byte>?): OwnerGridCalibrationDoc? {
            if (bytes == null) return null
            return runCatching {
                val text = ByteArray(bytes.size) { bytes[it] }.decodeToString()
                if ("marker" !in json.parseToJsonElement(text).jsonObject) return null
                json.decodeFromString(serializer(), text)
            }.getOrNull()?.takeIf { it.hasValidInvariants() }
        }

        private fun OwnerGridCalibrationDoc.hasValidInvariants(): Boolean =
            marker == MARKER &&
                anchorFrame >= 0L &&
                intervalFrames in 1L..Long.MAX_VALUE / 128L &&
                timestampMs >= 0L
    }
}

/**
 * Story 8.2 — the owner's calibration REQUEST carrier (8.3's primitives UI builds one; the
 * controller entry point takes it; [com.ocbpautomixer.core.metadata.OwnerDocumentWriter]
 * validates it against the row's current Effective Grid). Anchor + interval in the same
 * source-file frames space as the stored doc. Not persisted itself — the SAVED doc (with its
 * provenance stamps) is what persists.
 */
data class OwnerGridCalibrationRequest(
    val anchorFrame: Long,
    val intervalFrames: Long,
    val primitivesApplied: List<OwnerCalibrationPrimitive> = emptyList(),
)

/**
 * Story 8.2 (AD-29) — the **Effective Grid** resolution helper: the owner calibration when one
 * is present and valid (TRUSTED — no confidence fallback, no AD-8 wait), else the committed
 * grid. This is the single resolution every load-time dispatch (manual load ×2, arm-time
 * dispatch + arm-time pre-roll) reads through; a row without owner documents resolves to
 * `analysis.beatGrid` — byte-identical to pre-editor behavior (OGC FR-13).
 */
fun effectiveGridOf(analysis: AnalysisResult): BeatGrid? =
    ownerGridOf(analysis) ?: analysis.beatGrid

/**
 * Story 8.2 (AD-29) — the OWNER grid alone (never the committed grid): `null` for any row
 * without a valid owner calibration document. The engine write paths consult this to decide
 * whether a dependent-document write must be re-based onto the Effective Grid.
 */
fun ownerGridOf(analysis: AnalysisResult): BeatGrid? =
    OwnerGridCalibrationDoc.decode(analysis.ownerGridCalibrationDoc)?.let { doc ->
        BeatGrid(startFrame = doc.anchorFrame, intervalFrames = doc.intervalFrames)
    }
