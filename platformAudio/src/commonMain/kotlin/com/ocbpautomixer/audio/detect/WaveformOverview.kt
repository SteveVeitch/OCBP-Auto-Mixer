package com.ocbpautomixer.audio.detect

/**
 * Story 5-3 (AD-9's waveform-overview sidecar item): compact fixed-bin amplitude-peaks overview
 * used to draw the track-shape renderer (Story 5-4). A pure function of the decoded mono samples
 * the detection lane ALREADY holds — never a separate decode pass (AD-9 "no second decode").
 *
 * Contract (matches [com.ocbpautomixer.core.analysis.DetectionPort.computeWaveformOverview]):
 * - Deterministic: the identical input buffer produces the identical output every time, so a
 *   persisted overview and a freshly recomputed one are interchangeable.
 * - Bounds-checked, never throws: empty or undersized input (fewer samples than there are bins)
 *   yields an EMPTY overview — still a non-null result, which is exactly what lets
 *   [com.ocbpautomixer.core.analysis.TrackAnalysisResolver]'s lazy-backfill gate converge: a
 *   decoded-but-unanalyzable track writes an empty overview once and goes Instant forever
 *   (no re-detection cascade).
 * - Non-finite input samples are ignored (never a NaN/Infinity peak).
 *
 * Output: [BIN_COUNT] bins, each the peak |sample| of one equal-width slice of the buffer,
 * normalized to the loudest bin in [0, 1]. A silent-but-nonempty buffer normalizes to all zeros
 * rather than dividing by zero.
 */
object WaveformOverview {

    /** Total bins in the fixed-width overview; each bin summarizes one equal-width slice. */
    const val BIN_COUNT = 256

    fun compute(samples: FloatArray, sampleRate: Int): FloatArray {
        if (samples.size < BIN_COUNT) return FloatArray(0)
        val bins = FloatArray(BIN_COUNT)
        var peak = 0f
        for (bin in 0 until BIN_COUNT) {
            // Story 5-3 code review: slice math in Long — `bin * samples.size` overflows Int for
            // buffers at/over ~8.42M samples at bin 255, which would produce a negative slice and an
            // ArrayIndexOutOfBoundsException in a DSP contractually "bounds-checked, never throws".
            // Unreachable from the shipped lane (the 60 s sample window caps at 2.88M samples), but
            // this is a public pure function. The result is <= samples.size, so the Int cast is safe.
            val start = (bin.toLong() * samples.size / BIN_COUNT).toInt()
            val end = ((bin + 1).toLong() * samples.size / BIN_COUNT).toInt()
            var binPeak = 0f
            for (i in start until end) {
                val magnitude = kotlin.math.abs(samples[i])
                if (magnitude.isFinite() && magnitude > binPeak) binPeak = magnitude
            }
            bins[bin] = binPeak
            if (binPeak > peak) peak = binPeak
        }
        if (peak <= 0f) return FloatArray(BIN_COUNT)
        for (i in 0 until BIN_COUNT) bins[i] /= peak
        return bins
    }
}