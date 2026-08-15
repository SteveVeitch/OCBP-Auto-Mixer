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

    override fun computeBeatGrid(bpm: Float, sampleRate: Int, startFrame: Long): BeatGrid {
        if (bpm <= 0f || sampleRate <= 0) return BeatGrid(startFrame = startFrame, intervalFrames = 0L)
        // Round rather than truncate (review, code review 2026-08-15): truncation biases every
        // beat interval slightly short in the same direction, compounding into measurable grid
        // drift over a multi-minute track.
        val intervalFrames = kotlin.math.round((60.0 / bpm) * sampleRate).toLong()
        return BeatGrid(startFrame = startFrame, intervalFrames = intervalFrames)
    }
}
