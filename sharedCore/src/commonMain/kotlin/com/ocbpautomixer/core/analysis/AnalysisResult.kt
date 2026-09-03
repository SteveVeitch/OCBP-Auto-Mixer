package com.ocbpautomixer.core.analysis

/**
 * Versioned output schema for the analysis lane (AD-9). Bump [CURRENT_VERSION]
 * whenever the detection algorithm or this shape changes, so a later story's
 * "commit requires analysis" gate (AD-8) can tell a stale analysis from a
 * current one.
 */
data class AnalysisResult(
    val analysisVersion: Int,
    val bpm: Float?,
    val musicalKey: String?,
    val beatGrid: BeatGrid?,
    /**
     * The BPM as read from the tag or as raw detector output, BEFORE any analysis-range correction
     * (Story 2.23 code review, AC-8 decision resolution) — persisted so a later analysis-range
     * change can recompute the corrected [bpm] from this ground truth on the next `resolve()` call,
     * instead of a correction being permanently frozen at whichever range was selected the first
     * time this track was ever analyzed. Trailing and defaulted so every pre-existing 4-arg/4-named-
     * arg construction site across the codebase keeps compiling unchanged. Null for rows that predate
     * this field, or when there was no plausible raw value to record.
     */
    val rawBpm: Float? = null,
) {
    companion object {
        const val CURRENT_VERSION = 1
    }
}
