package com.ocbpautomixer.audio.detect

import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.analysis.DetectionPort

/**
 * Concrete [DetectionPort] implementation (Story 2.2 build spike). Pure Kotlin
 * in `platformAudio`'s `commonMain` - KMP-viable by construction on both
 * Android ART and the desktop JVM since no platform API is used (see the
 * story's Dev Notes for why this replaces a native SoundTouch/key-detection
 * library integration for MVP).
 */
class KotlinDetectionPort : DetectionPort {
    override fun detectBpm(samples: FloatArray, sampleRate: Int): Float =
        BpmDetector.detectBpm(samples, sampleRate)

    override fun detectKey(samples: FloatArray, sampleRate: Int): String? =
        KeyDetector.detectKey(samples, sampleRate)

    // Story 2.11 (Prep B): delegates to BeatGrid.fromBpm — THE single AD-10 derivation, shared with
    // TrackAnalysisResolver's tag fast-path so detection- and tag-sourced grids are byte-identical
    // for the same BPM. The guard + rounding live in exactly one place now.
    override fun computeBeatGrid(bpm: Float, sampleRate: Int, startFrame: Long): BeatGrid =
        BeatGrid.fromBpm(bpm, sampleRate, startFrame)
}
