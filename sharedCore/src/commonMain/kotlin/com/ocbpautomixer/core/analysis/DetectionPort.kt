package com.ocbpautomixer.core.analysis

/**
 * Pure port (AD-18 dependency-inversion pattern, established Story 2.1 for
 * `AudioEnginePort`): sharedCore defines the shape, `platformAudio`'s `detect/`
 * package implements the concrete detection kernels. No platform types appear
 * in this signature.
 */
interface DetectionPort {
    /**
     * Estimated BPM, or a non-positive value if no reliable estimate could be made.
     *
     * [minBpm]/[maxBpm] bound the search band (Story 2.23) — defaulting to the original 60-200
     * DJ range so callers that don't pass a band keep today's behavior. Implementations must
     * constrain the returned BPM to `[minBpm, maxBpm]` (the lag search window itself is bounded,
     * not merely post-filtered).
     */
    fun detectBpm(samples: FloatArray, sampleRate: Int, minBpm: Double = 60.0, maxBpm: Double = 200.0): Float

    /** Camelot-notation musical key (e.g. `"8A"`), or null if no reliable estimate could be made. */
    fun detectKey(samples: FloatArray, sampleRate: Int): String?

    /** The BPM-downsampled beat grid (AD-10 degradation path) for an already-detected [bpm]. */
    fun computeBeatGrid(bpm: Float, sampleRate: Int, startFrame: Long = 0L): BeatGrid
}
