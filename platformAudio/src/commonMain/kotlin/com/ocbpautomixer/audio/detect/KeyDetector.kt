package com.ocbpautomixer.audio.detect

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * FFT-based chromagram + Krumhansl-Schmuckler key-finding (pure Kotlin - Story
 * 2.2's build-spike resolution, see the story's Dev Notes). Returns the
 * detected key in Camelot notation (e.g. `"8A"` = A minor, `"8B"` = C major)
 * so Story 3.1's harmonic picker can compare keys via simple string/number
 * arithmetic without re-deriving Camelot from a raw pitch-class name.
 */
object KeyDetector {
    // Krumhansl-Kessler key profiles: relative weight per pitch class, starting at the tonic.
    private val MAJOR_PROFILE = doubleArrayOf(6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88)
    private val MINOR_PROFILE = doubleArrayOf(6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17)

    private val PITCH_NAMES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

    private val CAMELOT_MAJOR = mapOf(
        "C" to "8B", "G" to "9B", "D" to "10B", "A" to "11B", "E" to "12B", "B" to "1B",
        "F#" to "2B", "C#" to "3B", "G#" to "4B", "D#" to "5B", "A#" to "6B", "F" to "7B",
    )
    private val CAMELOT_MINOR = mapOf(
        "A" to "8A", "E" to "9A", "B" to "10A", "F#" to "11A", "C#" to "12A", "G#" to "1A",
        "D#" to "2A", "A#" to "3A", "F" to "4A", "C" to "5A", "G" to "6A", "D" to "7A",
    )

    private const val MIN_FREQ_HZ = 20.0
    private const val MAX_FREQ_HZ = 5_000.0
    private const val MAX_FFT_SIZE = 65_536

    fun detectKey(samples: FloatArray, sampleRate: Int): String? {
        if (samples.isEmpty() || sampleRate <= 0) return null
        val chroma = chromaVector(samples, sampleRate) ?: return null
        if (chroma.all { it == 0.0 }) return null

        var bestKey: String? = null
        var bestScore = Double.NEGATIVE_INFINITY
        for (root in 0 until 12) {
            val majorScore = correlate(chroma, rotate(MAJOR_PROFILE, root))
            if (majorScore > bestScore) {
                bestScore = majorScore
                bestKey = CAMELOT_MAJOR[PITCH_NAMES[root]]
            }
            val minorScore = correlate(chroma, rotate(MINOR_PROFILE, root))
            if (minorScore > bestScore) {
                bestScore = minorScore
                bestKey = CAMELOT_MINOR[PITCH_NAMES[root]]
            }
        }
        return bestKey
    }

    private fun chromaVector(samples: FloatArray, sampleRate: Int): DoubleArray? {
        val fftSize = nextPowerOfTwo(samples.size.coerceAtMost(MAX_FFT_SIZE)).coerceAtMost(MAX_FFT_SIZE)
        if (fftSize < 64) return null

        val real = DoubleArray(fftSize)
        val imag = DoubleArray(fftSize)
        for (i in 0 until fftSize) {
            val sample = if (i < samples.size) samples[i].toDouble() else 0.0
            // Hann window to reduce spectral leakage.
            val w = 0.5 - 0.5 * cos(2.0 * PI * i / (fftSize - 1))
            real[i] = sample * w
        }
        Fft.transform(real, imag)
        val magnitudes = Fft.magnitudes(real, imag)

        val chroma = DoubleArray(12)
        for (bin in 1 until fftSize / 2) {
            val freq = bin * sampleRate.toDouble() / fftSize
            if (freq < MIN_FREQ_HZ || freq > MAX_FREQ_HZ) continue
            val midi = 69.0 + 12.0 * (ln(freq / 440.0) / ln(2.0))
            // Round rather than truncate (review, code review 2026-08-15): truncation toward
            // zero assigns any bin whose fractional MIDI value is >= 0.5 to the semitone below
            // the nearest one, systematically skewing roughly half of all bins.
            val pitchClass = (((midi.roundToInt() % 12) + 12) % 12)
            chroma[pitchClass] += magnitudes[bin]
        }
        return chroma
    }

    private fun rotate(profile: DoubleArray, root: Int): DoubleArray =
        DoubleArray(12) { i -> profile[(i - root + 12) % 12] }

    private fun correlate(a: DoubleArray, b: DoubleArray): Double {
        val meanA = a.average()
        val meanB = b.average()
        var num = 0.0
        var denA = 0.0
        var denB = 0.0
        for (i in a.indices) {
            val da = a[i] - meanA
            val db = b[i] - meanB
            num += da * db
            denA += da * da
            denB += db * db
        }
        val den = kotlin.math.sqrt(denA * denB)
        return if (den == 0.0) 0.0 else num / den
    }

    private fun nextPowerOfTwo(n: Int): Int {
        var p = 1
        while (p < n) p = p shl 1
        return p
    }
}
