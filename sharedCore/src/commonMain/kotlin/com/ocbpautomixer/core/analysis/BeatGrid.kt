package com.ocbpautomixer.core.analysis

/**
 * A beat grid derived from the BPM-downsampled grid (AD-10 degradation path):
 * regular beat positions starting at [startFrame], spaced [intervalFrames] apart.
 */
data class BeatGrid(
    val startFrame: Long,
    val intervalFrames: Long,
)
