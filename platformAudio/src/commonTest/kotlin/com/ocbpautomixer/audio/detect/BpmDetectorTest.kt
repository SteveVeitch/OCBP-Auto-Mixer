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
