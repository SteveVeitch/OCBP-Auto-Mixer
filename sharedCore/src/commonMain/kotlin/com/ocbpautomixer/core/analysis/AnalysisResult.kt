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
) {
    companion object {
        const val CURRENT_VERSION = 1
    }
}
