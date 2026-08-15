package com.ocbpautomixer.audio.detect

import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FftTest {
    @Test
    fun `pure sine wave produces a magnitude peak at its bin`() {
        val n = 64
        val k = 5 // exactly 5 cycles over n samples
        val real = DoubleArray(n) { i -> sin(2.0 * PI * k * i / n) }
        val imag = DoubleArray(n)

        Fft.transform(real, imag)
        val magnitudes = Fft.magnitudes(real, imag)

        var peakBin = 0
        var peakValue = 0.0
        for (bin in 0 until n / 2) {
            if (magnitudes[bin] > peakValue) {
                peakValue = magnitudes[bin]
                peakBin = bin
            }
        }
        assertEquals(k, peakBin)
    }

    @Test
    fun `non-power-of-two input is rejected`() {
        var threw = false
        try {
            Fft.transform(DoubleArray(3), DoubleArray(3))
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }
}
