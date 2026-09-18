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
    /**
     * Diagnosis fix 2026-09-15: the track's VERIFIED decoded length in 48 kHz output frames, counted
     * by the analysis lane's own full-stream decode (the same [DecodePort] the render path uses —
     * the ground truth the auto-mix planner needs, because the decoder's header-reported
     * `totalFrames` can overestimate, e.g. a mis-estimating VBR/Xing duration). Null = never
     * verified; the planner then falls back to the decoder-reported total (status quo behavior for
     * legacy rows and tag/sidecar fast-path saves, which never decode). Trailing + defaulted so
     * every pre-existing construction site compiles unchanged.
     */
    val decodedTotalFrames: Long? = null,
) {
    companion object {
        // Bumped 1 -> 2 by the Story 3.10 code review (2026-09-10, decision D1): Story 3.10 F1/F4
        // changed the detection algorithm AND its output semantics (fractional-lag BPM + a measured
        // on-beat grid anchor), so pre-bump rows are stale and must re-analyze lazily — the
        // TrackAnalysisResolver CURRENT_VERSION gate serves cached rows only at the current version.
        const val CURRENT_VERSION = 2
    }
}
