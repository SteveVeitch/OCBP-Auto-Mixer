package com.ocbpautomixer.core.analysis

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * Story 6.4 (AD-26/AD-27) — derived Phrase map with labelled arrangement sections.
 * Additive sidecar document, produced by pure core logic.
 */
@Serializable
data class PhraseMapDoc(
    val boundaries: List<PhraseBoundary>,
    val confidence: Float,
    val derivationFingerprint: String = FINGERPRINT,
    val gridStartFrame: Long? = null,
    val gridIntervalFrames: Long? = null,
    /**
     * Story 8.2 (AD-29): present ONLY on a phrase document whose geometry was re-based by an
     * owner calibration action (the owner grid/cue editor) — on an owner-calibrated row an
     * owner-re-based document is protected by the Never-Overwritten Rule (an engine write may
     * replace it only with a re-base consistent with the Effective Grid, never with raw
     * committed-grid data or a blank).
     * `null` = engine-derived geometry (absence leaves every pre-8.2 path untouched).
     */
    val ownerRebasedMarker: String? = null,
) {
    @Serializable
    data class PhraseBoundary(
        val startFrame: Long,
        val barCount: Int,
        val label: PhraseLabel,
    )

    @Serializable
    enum class PhraseLabel { INTRO, UP, DOWN, DROP, OUTRO }

    /**
     * Story 8.2 (AD-29/OGC FR-3): pure geometric re-base of this map onto [grid]. The block
     * chain (each boundary's `barCount`, and the label order) is PRESERVED verbatim — only the
     * absolute frames move, to `grid.startFrame + Σ(previous barCounts) · 4 · bar` — and the
     * embedded grid fields are updated so the re-based document decodes against [grid]
     * ([isCompatibleWith]). No raw signals, no analysis pass, no confidence change.
     *
     * Fail-closed:
     * - an invariant-invalid (non-lattice/hostile) document returns `null`;
     * - a [grid] that cannot host a safe lattice (non-positive interval, or an interval whose
     *   bar math could overflow) returns `null`;
     * - an EMPTY (low-confidence marker) document is a **passthrough** — there is no geometry
     *   to move, and stamping an owner marker on a confidence-zero map would wrongly freeze it
     *   against engine re-derivation, so `this` is returned unchanged.
     *
     * @param ownerRebased `true` (an owner calibration action) stamps [ownerRebasedMarker];
     *   `false` (an ENGINE write re-basing fresh derived data onto a row's Effective Grid per
     *   the AD-29 Never-Overwritten Rule) leaves the marker unset — the marker records
     *   owner-action provenance only.
     */
    fun rebasedTo(grid: BeatGrid, ownerRebased: Boolean = true): PhraseMapDoc? {
        if (!hasValidInvariants()) return null
        if (boundaries.isEmpty()) return this
        if (grid.startFrame < 0L || grid.intervalFrames !in 1L..Long.MAX_VALUE / 128L) return null
        val bar = grid.intervalFrames * 4L
        var blockBars = 0L
        val rebased = ArrayList<PhraseBoundary>(boundaries.size)
        for (boundary in boundaries) {
            if (blockBars > 0L && Long.MAX_VALUE / blockBars < bar) return null
            val blockFrames = blockBars * bar
            if (grid.startFrame > Long.MAX_VALUE - blockFrames) return null
            val startFrame = grid.startFrame + blockFrames
            // The produced boundary must satisfy the document's own span invariant
            // (validSpans: start + barCount·bar ≤ Long.MAX_VALUE) — a re-base whose output
            // would not decode against the new grid fails closed instead of emitting it.
            val span = boundary.barCount.toLong() * bar
            if (startFrame > Long.MAX_VALUE - span) return null
            rebased.add(boundary.copy(startFrame = startFrame))
            blockBars += boundary.barCount
        }
        return copy(
            boundaries = rebased,
            gridStartFrame = grid.startFrame,
            gridIntervalFrames = grid.intervalFrames,
            ownerRebasedMarker = if (ownerRebased) OWNER_REBASED_MARKER else ownerRebasedMarker,
        )
    }

    /** Low-confidence markers are completed observations, never pending analysis. */
    fun isCompatibleWith(grid: BeatGrid): Boolean = boundaries.isEmpty() ||
        (grid.intervalFrames > 0 && grid.intervalFrames <= Long.MAX_VALUE / 4L &&
            gridIntervalFrames == grid.intervalFrames && gridStartFrame != null &&
            gridStartFrame >= grid.startFrame && (gridStartFrame - grid.startFrame) % (grid.intervalFrames * 4L) == 0L)

    private fun hasValidInvariants(): Boolean =
        confidence.isFinite() && confidence in 0f..1f && derivationFingerprint == FINGERPRINT &&
            (boundaries.isNotEmpty() || confidence < PhraseDerivation.MIN_CONFIDENCE) &&
            boundaries.all { it.startFrame >= 0L && it.barCount in setOf(4, 8, 16, 32) } &&
            boundaries.zipWithNext().all { (a, b) -> a.startFrame < b.startFrame } &&
            (boundaries.isEmpty() || validSpans())

    private fun validSpans(): Boolean {
        val anchor = gridStartFrame ?: return false
        val interval = gridIntervalFrames ?: return false
        if (anchor < 0 || interval !in 1L..Long.MAX_VALUE / 128L) return false
        val bar = interval * 4L
        return boundaries.all { b ->
            b.startFrame >= anchor && (b.startFrame - anchor) % bar == 0L &&
                b.startFrame <= Long.MAX_VALUE - b.barCount * bar
        } && boundaries.zipWithNext().all { (a, b) -> a.startFrame + a.barCount * bar == b.startFrame }
    }

    companion object {
        const val FINGERPRINT = "phrase/four-bar-relative-novelty-v2"

        /** Story 8.2 (AD-29): the marker written by every owner-action phrase re-base. */
        const val OWNER_REBASED_MARKER = "owner-rebased-v1"

        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        fun encode(doc: PhraseMapDoc): List<Byte> =
            json.encodeToString(serializer(), doc).encodeToByteArray().toList()

        fun decode(bytes: List<Byte>?, grid: BeatGrid? = null): PhraseMapDoc? {
            if (bytes == null) return null
            return runCatching {
                val text = ByteArray(bytes.size) { bytes[it] }.decodeToString()
                if ("derivationFingerprint" !in json.parseToJsonElement(text).jsonObject) return null
                json.decodeFromString(serializer(), text)
            }.getOrNull()?.takeIf { it.hasValidInvariants() && (grid == null || it.isCompatibleWith(grid)) }
        }
    }
}
