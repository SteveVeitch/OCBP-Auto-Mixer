package com.ocbpautomixer.core.analysis

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * Story 8.2 (AD-29/AD-30) — the **owner-authored** per-track cue document: the owner's
 * Preferred Transition Start. ADDITIVE, presence-gated on the versioned `analysis` row's
 * `owner_cue_doc` BLOB ([AnalysisResult.ownerCueDoc]); [AnalysisResult.CURRENT_VERSION] is NOT
 * bumped. One cue per track; clearing removes the document entirely.
 *
 * Per AD-30 the cue affects **timing and exit only** — the picker, the no-repeat pool and the
 * AD-8 commit gate are untouched — and it is a control-thread read, never an audio-facing
 * [com.ocbpautomixer.core.core.DeckState] value.
 *
 * Two positions live here, deliberately:
 * - [exactFrame] — the owner's EXACT raw pick, in source-file frames at the 48 kHz anchor. This
 *   value NEVER silently moves (it is the owner's ear); every grid change re-snap recomputes the
 *   READING around it.
 * - [snappedBarFrame]/[barIndex]/[phraseLabel] — the reading the scheduling machinery uses: the
 *   cue snapped to the containing bar line of the Effective Grid at last save/re-snap time.
 *   These are recomputed whenever the grid changes.
 *
 * The **degenerate re-snap** (a calibration moves the anchor PAST the cue's exact frame) keeps
 * the document with a `null` snapped reading — an honest "before bar 1". It is never silently
 * removed and never honored without a valid reading (8.5 owns the UI side; Story 8.6's planner
 * records a null reading as a not-honored `cue-no-viable-envelope` cue).
 *
 * @property marker the Owner-Authored Marker — presence-checked like every owner/derived doc.
 * @property exactFrame the owner's exact raw position. `>= 0`; never moved by a re-snap.
 * @property snappedBarFrame the containing bar line of the Effective Grid at snap time, or
 *   `null` when the exact frame sits before the grid's anchor (the degenerate case above).
 * @property barIndex 1-based bar number of [snappedBarFrame] on the Effective Grid (bar 1 = the
 *   anchor), or `null` exactly when [snappedBarFrame] is `null`.
 * @property phraseLabel the label of the phrase block containing the snapped bar (from the
 *   row's phrase document at snap time), or `null` when there is no phrase map / the snapped bar
 *   sits past the map — the phrase reading is nullable independently of the bar reading.
 */
@Serializable
data class OwnerCueDoc(
    val marker: String = MARKER,
    val exactFrame: Long,
    val snappedBarFrame: Long? = null,
    val barIndex: Long? = null,
    val phraseLabel: PhraseMapDoc.PhraseLabel? = null,
) {
    companion object {
        /**
         * Story 8.2 (AD-29): the Owner-Authored Marker — keys the Never-Overwritten Rule in
         * every engine write path (same constant family as [OwnerGridCalibrationDoc.MARKER]).
         */
        const val MARKER = "owner-authored-v1"

        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        fun encode(doc: OwnerCueDoc): List<Byte> =
            json.encodeToString(serializer(), doc).encodeToByteArray().toList()

        /**
         * Inverse of [encode]. Fail-closed: `null`/truncated/hostile bytes decode to `null`
         * (never a throw) — a corrupt cue column reads as "no cue" (OGC FR-13's uncalibrated
         * behavior), never a crash on read.
         */
        fun decode(bytes: List<Byte>?): OwnerCueDoc? {
            if (bytes == null) return null
            return runCatching {
                val text = ByteArray(bytes.size) { bytes[it] }.decodeToString()
                if ("marker" !in json.parseToJsonElement(text).jsonObject) return null
                json.decodeFromString(serializer(), text)
            }.getOrNull()?.takeIf { it.hasValidInvariants() }
        }

        private fun OwnerCueDoc.hasValidInvariants(): Boolean =
            marker == MARKER &&
                exactFrame >= 0L &&
                ((snappedBarFrame == null) == (barIndex == null)) &&
                (snappedBarFrame == null || (snappedBarFrame >= 0L && barIndex!! >= 1L)) &&
                (phraseLabel == null || snappedBarFrame != null)

        /**
         * Story 8.2 (AD-30): pure cue snapping against [grid] — the containing bar line of
         * [exactFrame] on the grid's bar lattice (bar-lane class: a non-boundary cue anchors at
         * its own bar line, never at the next phrase boundary), the 1-based bar index, and the
         * phrase-block reading from [phraseMap] (nullable when the map is absent or the snapped
         * bar sits past it). An [exactFrame] BEFORE the grid's anchor produces the honest
         * null-reading document — the exact frame is preserved verbatim, never removed.
         */
        fun snapped(exactFrame: Long, grid: BeatGrid, phraseMap: PhraseMapDoc?): OwnerCueDoc {
            if (exactFrame < grid.startFrame || grid.intervalFrames !in 1L..Long.MAX_VALUE / 128L) {
                return OwnerCueDoc(exactFrame = exactFrame, snappedBarFrame = null, barIndex = null, phraseLabel = null)
            }
            val bar = grid.intervalFrames * 4L
            val barsIn = (exactFrame - grid.startFrame) / bar
            val snapped = grid.startFrame + barsIn * bar
            val barIndex = barsIn + 1L
            return OwnerCueDoc(
                exactFrame = exactFrame,
                snappedBarFrame = snapped,
                barIndex = barIndex,
                phraseLabel = phraseReadingOf(phraseMap, barIndex),
            )
        }

        /**
         * The phrase-block label containing 1-based [barIndex] — `null` when there is no map or
         * the bar sits past the map's blocks. Pure block-chain walk (barCounts only — the
         * absolute frames of the map are irrelevant to the reading).
         */
        fun phraseReadingOf(phraseMap: PhraseMapDoc?, barIndex: Long): PhraseMapDoc.PhraseLabel? {
            phraseMap ?: return null
            var blockStart = 1L
            for (boundary in phraseMap.boundaries) {
                val blockEnd = blockStart + boundary.barCount
                if (barIndex in blockStart until blockEnd) return boundary.label
                blockStart = blockEnd
            }
            return null
        }
    }
}
