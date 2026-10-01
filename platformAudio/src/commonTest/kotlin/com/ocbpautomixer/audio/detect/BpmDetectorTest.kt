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

    // ---- Story 5-8: gated 3:2 (dotted-quarter) disambiguation ----
    //
    // Real-audio symptom: a 174 BPM D&B track whose dotted-quarter pulse wins the
    // autocorrelation is reported at ~2/3 of truth (~116 BPM). A pure click train cannot
    // reproduce this - the failure needs the 3:2 accent structure of a D&B break - so these
    // use a two-layer fixture (strong accent layer + weaker regular beat layer) and run over
    // the shipped default 60-200 band.

    @Test
    fun `Story 5_8 - a 3_2 dotted-quarter collapse is corrected up to the true tempo`() {
        // Accent layer at 2/3 of 174 (116 BPM) wins the autocorrelation, so the raw argmax lands on
        // the 116 BPM lag; the 2x octave (232 BPM) is out of the 60-200 band, which is exactly the
        // condition that opens the 3:2 gate. Measured on this fixture: argmax lag 52 (115.4 BPM),
        // 3:2 (lag 34) score 0.555 of best. Expected: ~174.
        val samples = twoLayerBreak(accentBpm = 116.0, beatBpm = 174.0, accentGain = 1.0f, beatGain = 0.7f)
        val detected = BpmDetector.detectBpm(samples, 48_000)
        assertTrue(abs(detected - 174.0) <= 3.0, "expected the 3:2 collapse to correct to ~174 BPM, got $detected")
    }

    @Test
    fun `Story 5_8 - a 3_2 candidate landing exactly on the band floor is not trusted`() {
        // The interior-peak requirement is load-bearing, not cosmetic. A candidate sitting exactly ON
        // the search band's floor lag is the edge of the measurement, not a peak we have observed:
        // its slower neighbour lies outside the score array, so the F4 parabolic refinement cannot
        // corroborate it and it reports the band ceiling verbatim.
        //
        // On the 100-200 calibration this was the difference between 63 genuine corrections and 66:
        // the only three promotions that landed on the floor lag all reported exactly 200.00 BPM -
        // Foreign Beggars & Noisia "Contact (Annix Remix)", K Motionz & Arka "No Comprende", and
        // W&W & Vini Vici "Chakra (Extended Mix)" - and none matched the tempo already stored for
        // the track, while every promotion landing at an interior lag did. This fixture reproduces
        // that shape: a 133 BPM argmax whose 3:2 candidate (lag 30) is precisely the floor.
        //
        // With maxBpm = 200 at 100 fps the floor lag is 30.0, so an argmax of 45-46 puts its 3:2
        // candidate exactly on it. Assert the un-promoted tempo survives; without the strict
        // `> minLagFrames` guard this signal would be reported at the 200 BPM ceiling.
        val samples = twoLayerBreak(
            accentBpm = 133.0, beatBpm = 174.0, accentGain = 1.0f, beatGain = 0.35f, beatSeconds = 0.006f,
        )
        val detected = BpmDetector.detectBpm(samples, 48_000, minBpm = 100.0, maxBpm = 200.0)
        assertTrue(
            abs(detected - 200.0) > 1.0,
            "a 3:2 candidate on the band floor must not be trusted; got the ceiling $detected BPM",
        )
    }

    @Test
    fun `Story 5_8 - a genuine 116 BPM track is NOT promoted to 174`() {
        // Mirror guard for the test above: same 116 BPM tempo, but with NO 174 BPM content at all,
        // so the 3:2 candidate is genuine noise and must not clear the threshold. Without this the
        // fix would read every real 110-120 BPM track as its own 1.5x multiple - and the 3:2 gate
        // is open for this tempo band by construction (its 2x octave is out of the search band).
        assertDetectsBpm(sampleRate = 48_000, bpm = 116.0)
    }

    @Test
    fun `Story 5_8 - a 174 BPM track with an 87 BPM half-time pulse is corrected by the octave, not 3_2`() {
        // The gate's whole reason for existing: here the 87 BPM half-time layer wins the argmax
        // (lag 69) and its own 3:2 neighbour (lag 46 = 130 BPM) is ALSO a strong peak. A 3:2 ratio
        // alone cannot tell this apart from a real collapse - measured overlap on the real library
        // was 0.66-1.00 for correct tracks vs 0.68-1.00 for collapses. But the 2x octave IS in band
        // here, so the gate stays closed and the existing octave correction alone lands on ~174.
        val samples = twoLayerBreak(
            accentBpm = 87.0, beatBpm = 174.0, accentGain = 1.0f, beatGain = 0.7f, beatSeconds = 0.006f,
        )
        val detected = BpmDetector.detectBpm(samples, 48_000)
        assertTrue(abs(detected - 174.0) <= 3.0, "expected the octave correction alone to reach ~174 BPM, got $detected")
    }

    @Test
    fun `Story 5_8 - the 3_2 gate is closed when the 2x octave is in band (mutation guard)`() {
        // The gate's mutation guard, on a fixture built so the 3:2 branch would otherwise fire.
        // Measured on this signal: argmax lag 69 (87 BPM), 3:2 candidate lag 46 (130.4 BPM) scoring
        // 0.690 of best - comfortably over the 0.5 threshold - and the 2x octave lag 34 (174 BPM)
        // in band at 0.569, so the octave correction is the one that applies. Reported: ~175.5.
        // Drop or invert the `!octaveInBand` gate and this same signal reports ~130.3 instead,
        // which is the regression this test exists to catch.
        val samples = twoLayerBreak(
            accentBpm = 87.0, beatBpm = 174.0, accentGain = 1.0f, beatGain = 0.7f, beatSeconds = 0.006f,
            extraBpm = 130.0, extraGain = 0.9f,
        )
        val detected = BpmDetector.detectBpm(samples, 48_000)
        assertTrue(abs(detected - 130.4) > 6.0, "the 3:2 gate must stay closed here, but 130 BPM was reported: $detected")
    }

    /**
     * Two-layer D&B-style fixture: an [accentBpm] accent layer (the pulse the autocorrelation tends
     * to lock onto - a dotted-quarter or half-time feel) plus a weaker, slightly irregular [beatBpm]
     * beat layer (the true tempo). Both layers are short noise bursts, not bare impulses, so the
     * spectral-flux onset envelope has broadband content to work with. An optional third
     * [extraBpm] layer at [extraGain] adds a competing pulse.
     *
     * Two details are load-bearing rather than cosmetic, and both were established by sweeping the
     * parameters against the detector's own lag scores:
     *
     *  - The beat layer carries +/-128-sample (~2.7 ms) timing jitter. With a perfectly periodic beat
     *    layer its autocorrelation is a comb whose peaks at the fundamental and at 2x the
     *    fundamental are necessarily equal, so an 87 BPM half-time can never sit below a strong
     *    174 BPM peak - and the dotted-quarter collapse fixture becomes arithmetically impossible
     *    to build. Real drums are never that regular.
     *  - Burst length is per-call ([beatSeconds]) because the two fixtures need opposite values: the
     *    collapse fixture wants a beat layer too weak to take the argmax on its own, while the
     *    octave fixture needs the beat layer's half-lag peak to clear OCTAVE_PREFER_THRESHOLD.
     *    Those are different decisions and a single fixed value cannot satisfy both.
     */
    private fun twoLayerBreak(
        accentBpm: Double,
        beatBpm: Double,
        accentGain: Float,
        beatGain: Float,
        beatSeconds: Float = 0.004f,
        extraBpm: Double = 0.0,
        extraGain: Float = 0.0f,
    ): FloatArray {
        val sampleRate = 48_000
        val totalSamples = (sampleRate * 8.0).toInt()
        val samples = FloatArray(totalSamples)
        // Deterministic LCG - no cross-platform Random(seed) guarantee in commonTest.
        var seed = 0x2545F491_4F6CDD1DL
        fun nextNoise(): Float {
            seed = seed * 6364136223846793005L + 1442695040888963407L
            return ((seed ushr 40).toInt() and 0xFFFF) / 32768f - 1f
        }
        fun nextJitter(): Int {
            seed = seed * 6364136223846793005L + 1442695040888963407L
            return ((seed ushr 48).toInt() and 0xFF) - 128
        }
        fun place(startSample: Int, lengthSamples: Int, gain: Float) {
            for (i in 0 until lengthSamples) {
                val idx = startSample + i
                if (idx in samples.indices) {
                    val env = 1.0f - i.toFloat() / lengthSamples
                    samples[idx] += gain * env * (0.7f + 0.3f * nextNoise())
                }
            }
        }
        fun layer(bpm: Double, gain: Float, seconds: Float, jitter: Boolean) {
            val step = (sampleRate * 60.0 / bpm).toInt()
            var at = 0
            while (at < totalSamples) {
                place(at, (sampleRate * seconds).toInt(), gain)
                at += step + if (jitter) nextJitter() else 0
            }
        }
        layer(accentBpm, accentGain, 0.006f, jitter = false)
        layer(beatBpm, beatGain, beatSeconds, jitter = true)
        if (extraGain > 0f) layer(extraBpm, extraGain, 0.006f, jitter = true)
        return samples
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
