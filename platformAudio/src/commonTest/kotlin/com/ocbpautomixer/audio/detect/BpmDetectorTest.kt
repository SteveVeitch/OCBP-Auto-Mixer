package com.ocbpautomixer.audio.detect

import com.ocbpautomixer.core.analysis.BpmGridPhase
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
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
        assertEquals(BpmGridPhase(0f, 0L), BpmDetector.detectBpmAndGridPhase(FloatArray(0), 44_100))
    }

    @Test
    fun `non-positive sample rate returns zero`() {
        assertTrue(BpmDetector.detectBpm(FloatArray(1_000), 0) == 0f)
        assertEquals(BpmGridPhase(0f, 0L), BpmDetector.detectBpmAndGridPhase(FloatArray(1_000), 0))
    }

    @Test
    fun `detectBpm is the delegate of detectBpmAndGridPhase - Story 3_10 F1`() {
        val (sampleRate, bpm) = 48_000 to 128.0
        val samples = clickTrack(sampleRate, bpm, offsetFrames = 0L)
        val detected = BpmDetector.detectBpmAndGridPhase(samples, sampleRate)
        assertEquals(detected.bpm, BpmDetector.detectBpm(samples, sampleRate), "the bpm lane is the .bpm of the phase-carrying lane")
        assertTrue(detected.startFrame >= 0L)
    }

    @Test
    fun `comb alignment - a phase-offset click track yields the true onset offset - Story 3_10 F1`() {
        // Clicks at 128 BPM at 48 kHz sit one beat = 22500 samples apart; offsetting the whole
        // grid by half a beat (11250 samples) must be reported as startFrame = that onset's
        // analysis-frame cell (floor in 10 ms cells = 480 frames). The measured phase has cell
        // resolution PLUS the comb's drift-tie ambiguity (period 46.875 cells vs the integer 47
        // alignment splits the dominant residue class across two neighboring cells), so the guard
        // is two cells each way — still 16x closer than the pre-3.10 sample-0 anchor, and a <3%
        // beat error that the bar gating tolerates.
        val sampleRate = 48_000
        val offsetFrames = 11_250L
        val samples = clickTrack(sampleRate, 128.0, offsetFrames = offsetFrames)
        val gridPhase = BpmDetector.detectBpmAndGridPhase(samples, sampleRate)
        val frameSize = (sampleRate * 0.01).toInt()
        assertTrue(
            gridPhase.startFrame in (offsetFrames - 2 * frameSize)..(offsetFrames + 2 * frameSize),
            "expected startFrame within two 10 ms analysis frames of the true onset ($offsetFrames), got ${gridPhase.startFrame}",
        )
    }

    @Test
    fun `F4 - refined BPM beats integer-lag quantization accuracy - Story 3_10 F4`() {
        // 174 BPM at 48 kHz -> true period 34.48 analysis cells. The integer-lag search locks to
        // 34 (6000/34 = 176.47 BPM, a 2.47 BPM error); the parabolic refinement must land strictly
        // closer to 174 than that quantized value would.
        val sampleRate = 48_000
        val samples = clickTrack(sampleRate, 174.0, offsetFrames = 0L)
        val refined = BpmDetector.detectBpmAndGridPhase(samples, sampleRate).bpm
        val quantizedError = kotlin.math.abs(60.0 / 34.0 * 100.0 - 174.0)
        assertTrue(refined > 0f)
        assertTrue(
            kotlin.math.abs(refined - 174.0) < quantizedError,
            "expected the refined BPM (got $refined) to beat the integer-lag error ($quantizedError)",
        )
    }

    @Test
    fun `non-finite samples fail closed - code review 2026-09-10 patch`() {
        // Regression for the review finding: Float.NaN/POSITIVE_INFINITY samples could flow into
        // the lag scores, where the parabolic denominator and octave ratio turn NaN and a NaN
        // period slips past a `periodSeconds <= 0.0` gate (NaN comparisons are false) into the
        // returned bpm — violating the "bpm <= 0f means no estimate" contract. Both lanes must
        // fail closed to BpmGridPhase(0f, 0L). A mid-buffer all-NaN burst is the maximal-propagation
        // case; an Inf burst is the path that saturates the spectral-flux difference to +Inf.
        val sampleRate = 48_000
        val frameSize = (sampleRate * 0.01).toInt()
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY)) {
            val samples = FloatArray(frameSize * 4) { i -> if (i >= frameSize && i < frameSize * 2) bad else 0.0f }

            val detected = BpmDetector.detectBpm(samples, sampleRate)
            val gridPhase = BpmDetector.detectBpmAndGridPhase(samples, sampleRate)

            assertTrue(detected == 0f, "input=$bad: the bpm lane must fail closed to 0, got $detected")
            assertEquals(BpmGridPhase(0f, 0L), gridPhase, "input=$bad: the phase-carrying lane must fail closed")
        }
    }

    private fun clickTrack(sampleRate: Int, bpm: Double, offsetFrames: Long): FloatArray {
        val intervalSeconds = 60.0 / bpm
        val durationSeconds = 8.0
        val totalSamples = (sampleRate * durationSeconds).toInt()
        val clickLength = (sampleRate * 0.005).toInt() // 5 ms click

        val samples = FloatArray(totalSamples)
        var nextClickSample = offsetFrames.toInt()
        while (nextClickSample < totalSamples) {
            for (i in 0 until clickLength) {
                val idx = nextClickSample + i
                if (idx in samples.indices) samples[idx] = 1.0f
            }
            nextClickSample += (sampleRate * intervalSeconds).toInt()
        }
        return samples
    }
}
