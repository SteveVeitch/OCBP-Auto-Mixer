package com.ocbpautomixer.core.analysis

import kotlinx.serialization.Serializable

/**
 * A beat grid derived from the BPM-downsampled grid (AD-10 degradation path):
 * regular beat positions starting at [startFrame], spaced [intervalFrames] apart.
 */
@Serializable
data class BeatGrid(
    val startFrame: Long,
    val intervalFrames: Long,
) {
    companion object {
        /**
         * THE single AD-10 BPM-downsampled-grid derivation (Story 2.11 / Prep B), shared verbatim by
         * both grid producers so they can never drift apart (Story 2.4's AC-5 single-lane discipline,
         * extended to the grid):
         *
         * - `KotlinDetectionPort.computeBeatGrid` delegates here (the detection lane), and
         * - `TrackAnalysisResolver` calls it directly at its 48 kHz `OUTPUT_SAMPLE_RATE` anchor
         *   (the tag fast-path — no audio decode needed, AD-10's degradation path defines the grid as
         *   a pure function of BPM + sample rate).
         *
         * Both produce byte-identical grids for the same BPM. A non-positive or non-finite [bpm]
         * (negative, zero, NaN, ±Infinity) or a non-positive [sampleRate] yields an empty grid
         * (`intervalFrames = 0`) with [startFrame] preserved — the same fail-closed guard
         * `KotlinDetectionPort.computeBeatGrid` used to carry, tightened so NaN (which `<= 0f`
         * never catches) cannot slip past the guard and coerce to the same empty-grid sentinel.
         *
         * [intervalFrames] is ROUNDED, not truncated (review, code review 2026-08-15): truncation
         * biases every beat interval slightly short in the same direction, compounding into
         * measurable grid drift over a multi-minute track.
         */
        fun fromBpm(bpm: Float, sampleRate: Int, startFrame: Long = 0L): BeatGrid {
            if (!(bpm > 0f) || sampleRate <= 0) return BeatGrid(startFrame = startFrame, intervalFrames = 0L)
            val intervalFrames = kotlin.math.round((60.0 / bpm) * sampleRate).toLong()
            return BeatGrid(startFrame = startFrame, intervalFrames = intervalFrames)
        }
    }
}
