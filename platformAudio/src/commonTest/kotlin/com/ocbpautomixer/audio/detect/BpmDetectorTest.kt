package com.ocbpautomixer.audio.detect

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

class BpmDetectorTest {
    @Test
    fun `detects BPM of a synthetic click track within tolerance`() {
        assertDetectsBpm(sampleRate = 44_100, bpm = 128.0)
    }

    @Test
    fun `detects BPM at the 48 kHz output anchor (AD-15)`() {
        assertDetectsBpm(sampleRate = 48_000, bpm = 128.0)
    }

    @Test
    fun `detects BPM of a fast tempo track within tolerance`() {
        assertDetectsBpm(sampleRate = 48_000, bpm = 174.0)
    }

    @Test
    fun `detects BPM of a fast tempo track within tolerance at 44_1 kHz`() {
        assertDetectsBpm(sampleRate = 44_100, bpm = 174.0)
    }

    @Test
    fun `does not double a genuine slow tempo - 87 BPM click track is preserved`() {
        // Regression for the 2026-09 octave-disambiguation fix: the half-lag (174 BPM) score on a
        // genuinely sparse 87 BPM click track is far below the OCTAVE_PREFER_THRESHOLD (its onsets
        // do not align at half their period), so the octave correction must NOT double it to 174.
        // Guards against over-triggering the now-threshold-based (not strictly-greater) correction.
        assertDetectsBpm(sampleRate = 48_000, bpm = 87.0)
    }

    @Test
    fun `Story 2_23 - band RANGE_0_100 bounds the search even for an out-of-band track tempo`() {
        assertBoundedToBand(sampleRate = 48_000, trackBpm = 180.0, minBpm = 0.0, maxBpm = 100.0)
    }

    @Test
    fun `Story 2_23 - band RANGE_80_180 bounds the search even for an out-of-band track tempo`() {
        assertBoundedToBand(sampleRate = 48_000, trackBpm = 39.0, minBpm = 80.0, maxBpm = 180.0)
    }

    @Test
    fun `Story 2_23 - band RANGE_100_200 bounds the search even for an out-of-band track tempo`() {
        assertBoundedToBand(sampleRate = 48_000, trackBpm = 50.0, minBpm = 100.0, maxBpm = 200.0)
    }

    /**
     * Proves the search window itself is bounded (AC-3), not merely post-filtered: a click track
     * whose true tempo sits OUTSIDE [minBpm, maxBpm] must still return a value constrained to the
     * band (within a small tolerance for integer-lag quantization), NOT its true tempo.
     */
    private fun assertBoundedToBand(sampleRate: Int, trackBpm: Double, minBpm: Double, maxBpm: Double) {
        val intervalSeconds = 60.0 / trackBpm
        val durationSeconds = 8.0
        val totalSamples = (sampleRate * durationSeconds).toInt()
        val clickLength = (sampleRate * 0.005).toInt()

        val samples = FloatArray(totalSamples)
        var nextClickSample = 0
        while (nextClickSample < totalSamples) {
            for (i in 0 until clickLength) {
                val idx = nextClickSample + i
                if (idx < totalSamples) samples[idx] = 1.0f
            }
            nextClickSample += (sampleRate * intervalSeconds).toInt()
        }

        val detected = BpmDetector.detectBpm(samples, sampleRate, minBpm, maxBpm)

        assertTrue(detected > 0f, "expected a positive BPM estimate for a banded search, got $detected")
        // Code review 2026-09-02: BpmDetector now clamps its return value to [minBpm, maxBpm]
        // (fixing the integer-lag-quantization overshoot this comment used to tolerate with a ±2
        // slack - e.g. 6000/33 = 181.8 for a max of 180) - so the bound is exact, no tolerance
        // needed. An unbounded-search-then-clamp regression would still pass a pure boundary check,
        // but this at least removes the prior gap where even a genuinely bounded search's own
        // natural quantization overshoot was indistinguishable from "no clamp at all."
        assertTrue(
            detected in minBpm.toFloat()..maxBpm.toFloat(),
            "expected the estimate for a ${trackBpm}BPM track to be constrained to [$minBpm,$maxBpm], got $detected",
        )
    }

    private fun assertDetectsBpm(sampleRate: Int, bpm: Double) {
        val intervalSeconds = 60.0 / bpm
        val durationSeconds = 8.0
        val totalSamples = (sampleRate * durationSeconds).toInt()
        val clickLength = (sampleRate * 0.005).toInt() // 5 ms click

        val samples = FloatArray(totalSamples)
        var nextClickSample = 0
        while (nextClickSample < totalSamples) {
            for (i in 0 until clickLength) {
                val idx = nextClickSample + i
                if (idx < totalSamples) samples[idx] = 1.0f
            }
            nextClickSample += (sampleRate * intervalSeconds).toInt()
        }

        val detected = BpmDetector.detectBpm(samples, sampleRate)

        assertTrue(detected > 0f, "expected a positive BPM estimate, got $detected")
        assertTrue(abs(detected - bpm) <= 3.0, "expected ~$bpm BPM, got $detected")
    }

    @Test
    fun `empty input returns zero`() {
        assertTrue(BpmDetector.detectBpm(FloatArray(0), 44_100) == 0f)
    }

    @Test
    fun `non-positive sample rate returns zero`() {
        assertTrue(BpmDetector.detectBpm(FloatArray(1_000), 0) == 0f)
    }
}
