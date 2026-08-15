package com.ocbpautomixer.core.analysis

/**
 * Pure port (AD-18 dependency-inversion pattern, established Story 2.1 for
 * `AudioEnginePort`): sharedCore defines the shape, `platformAudio`'s `detect/`
 * package implements the concrete detection kernels. No platform types appear
 * in this signature.
 */
interface DetectionPort {
    /** Estimated BPM, or a non-positive value if no reliable estimate could be made. */
    fun detectBpm(samples: FloatArray, sampleRate: Int): Float

    /** Camelot-notation musical key (e.g. `"8A"`), or null if no reliable estimate could be made. */
    fun detectKey(samples: FloatArray, sampleRate: Int): String?

    /** The BPM-downsampled beat grid (AD-10 degradation path) for an already-detected [bpm]. */
    fun computeBeatGrid(bpm: Float, sampleRate: Int, startFrame: Long = 0L): BeatGrid
}
