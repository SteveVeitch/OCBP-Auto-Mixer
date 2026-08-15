package com.ocbpautomixer.audio.detect

import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class KeyDetectorTest {
    @Test
    fun `detects C major from a synthetic C major triad`() {
        assertDetectsKey(
            sampleRate = 44_100,
            toneAmplitudes = listOf(261.6256 to 0.3, 329.6276 to 0.08, 391.9954 to 0.12), // C4, E4, G4
            expectedKey = "8B",
        )
    }

    @Test
    fun `detects C major at the 48 kHz output anchor (AD-15)`() {
        assertDetectsKey(
            sampleRate = 48_000,
            toneAmplitudes = listOf(261.6256 to 0.3, 329.6276 to 0.08, 391.9954 to 0.12), // C4, E4, G4
            expectedKey = "8B",
        )
    }

    @Test
    fun `detects A minor from a synthetic A minor triad`() {
        assertDetectsKey(
            sampleRate = 44_100,
            toneAmplitudes = listOf(440.0 to 0.3, 523.2511 to 0.08, 659.2551 to 0.12), // A4, C5, E5
            expectedKey = "8A",
        )
    }

    private fun assertDetectsKey(sampleRate: Int, toneAmplitudes: List<Pair<Double, Double>>, expectedKey: String) {
        val durationSeconds = 1.0
        val totalSamples = (sampleRate * durationSeconds).toInt()
        val samples = FloatArray(totalSamples)

        // A clear, realistic tonal signal: the tonic dominant with the third/fifth present but
        // quieter, mimicking how a real tonic is emphasized (bassline, repetition) rather than an
        // artificial equal-energy triad, which under-determines the correlation (the Krumhansl
        // profile assumes the tonic dominates, not a flat triad).
        for ((freq, amplitude) in toneAmplitudes) {
            for (i in 0 until totalSamples) {
                samples[i] = samples[i] + (amplitude * sin(2.0 * PI * freq * i / sampleRate)).toFloat()
            }
        }

        val detected = KeyDetector.detectKey(samples, sampleRate)

        assertEquals(expectedKey, detected)
    }

    @Test
    fun `empty input returns null`() {
        assertNull(KeyDetector.detectKey(FloatArray(0), 44_100))
    }

    @Test
    fun `silent input returns null`() {
        assertNull(KeyDetector.detectKey(FloatArray(4_096), 44_100))
    }
}
