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
) {
    @Serializable
    data class PhraseBoundary(
        val startFrame: Long,
        val barCount: Int,
        val label: PhraseLabel,
    )

    @Serializable
    enum class PhraseLabel { INTRO, UP, DOWN, DROP, OUTRO }

    companion object {
        const val FINGERPRINT = "phrase/four-bar-relative-novelty-v2"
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

        private fun PhraseMapDoc.hasValidInvariants(): Boolean =
            confidence.isFinite() && confidence in 0f..1f && derivationFingerprint == FINGERPRINT &&
                (boundaries.isNotEmpty() || confidence < PhraseDerivation.MIN_CONFIDENCE) &&
                boundaries.all { it.startFrame >= 0L && it.barCount in setOf(4, 8, 16, 32) } &&
                boundaries.zipWithNext().all { (a, b) -> a.startFrame < b.startFrame } &&
                (boundaries.isEmpty() || validSpans())

        private fun PhraseMapDoc.validSpans(): Boolean {
            val anchor = gridStartFrame ?: return false
            val interval = gridIntervalFrames ?: return false
            if (anchor < 0 || interval !in 1L..Long.MAX_VALUE / 128L) return false
            val bar = interval * 4L
            return boundaries.all { b ->
                b.startFrame >= anchor && (b.startFrame - anchor) % bar == 0L &&
                    b.startFrame <= Long.MAX_VALUE - b.barCount * bar
            } && boundaries.zipWithNext().all { (a, b) -> a.startFrame + a.barCount * bar == b.startFrame }
        }
    }

    /** Low-confidence markers are completed observations, never pending analysis. */
    fun isCompatibleWith(grid: BeatGrid): Boolean = boundaries.isEmpty() ||
        (grid.intervalFrames > 0 && grid.intervalFrames <= Long.MAX_VALUE / 4L &&
            gridIntervalFrames == grid.intervalFrames && gridStartFrame != null &&
            gridStartFrame >= grid.startFrame && (gridStartFrame - grid.startFrame) % (grid.intervalFrames * 4L) == 0L)
}
