package com.ocbpautomixer.audio.detect

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Minimal in-place radix-2 Cooley-Tukey FFT (pure Kotlin, no external dependency -
 * Story 2.2's build-spike resolution: no prebuilt cross-platform native DSP
 * library exists for this project's stack, see the story's Dev Notes).
 * `real`/`imag` must have the same power-of-two length.
 */
object Fft {
    fun transform(real: DoubleArray, imag: DoubleArray) {
        val n = real.size
        require(n == imag.size) { "real/imag length mismatch" }
        require(n > 0 && (n and (n - 1)) == 0) { "length must be a power of two, was $n" }

        // Bit-reversal permutation.
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j or bit
            if (i < j) {
                val tmpRe = real[i]; real[i] = real[j]; real[j] = tmpRe
                val tmpIm = imag[i]; imag[i] = imag[j]; imag[j] = tmpIm
            }
        }

        var len = 2
        while (len <= n) {
            val angle = -2.0 * PI / len
            val wRe = cos(angle)
            val wIm = sin(angle)
            var i = 0
            while (i < n) {
                var curRe = 1.0
                var curIm = 0.0
                val half = len / 2
                for (k in 0 until half) {
                    val uRe = real[i + k]
                    val uIm = imag[i + k]
                    val tRe = real[i + k + half] * curRe - imag[i + k + half] * curIm
                    val tIm = real[i + k + half] * curIm + imag[i + k + half] * curRe
                    real[i + k] = uRe + tRe
                    imag[i + k] = uIm + tIm
                    real[i + k + half] = uRe - tRe
                    imag[i + k + half] = uIm - tIm
                    val nextRe = curRe * wRe - curIm * wIm
                    val nextIm = curRe * wIm + curIm * wRe
                    curRe = nextRe
                    curIm = nextIm
                }
                i += len
            }
            len = len shl 1
        }
    }

    fun magnitudes(real: DoubleArray, imag: DoubleArray): DoubleArray {
        require(real.size == imag.size) { "real/imag length mismatch" }
        return DoubleArray(real.size) { i -> sqrt(real[i] * real[i] + imag[i] * imag[i]) }
    }
}
