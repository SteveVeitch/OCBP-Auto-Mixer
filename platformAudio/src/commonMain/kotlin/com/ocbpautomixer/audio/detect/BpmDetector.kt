package com.ocbpautomixer.audio.detect

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Autocorrelation-of-spectral-flux BPM estimator (pure Kotlin - Story 2.2's
 * build-spike resolution, see the story's Dev Notes for why this replaces a
 * literal SoundTouch integration for detection). Same class of algorithm
 * (period/tempo estimation from an audio signal) and output contract (BPM as
 * a [Float]) AD-16 calls for, on a different implementation substrate.
 *
 * The onset envelope uses **spectral flux** (broadband energy changes between
 * consecutive FFT frames) rather than half-wave rectified RMS differences.
 * Spectral flux is more robust for complex real music where sub-beat percussion,
 * bass lines, and filter sweeps can create spurious periodicities in the
 * RMS-based onset envelope that confuse the autocorrelation — the classic
 * symptom being a fast-tempo track (e.g. 174 BPM D&B) detected at a completely
 * wrong tempo (e.g. 128 BPM) because the RMS onset envelope has a stronger
 * periodicity from non-beat spectral events.
 *
 * After autocorrelation, an octave-correction step checks whether 2× the detected
 * BPM (half the lag) has a *significant* autocorrelation score (≥
 * [OCTAVE_PREFER_THRESHOLD] × the best-lag score), catching the common half-tempo
 * error where the autocorrelation locks onto the half-beat periodicity instead of
 * the full beat. The threshold is deliberately not "strictly greater": due to
 * integer-lag quantization a fast beat whose true period is a non-integer number of
 * frames (e.g. 174 BPM → 34.5 frames) aligns perfectly only at the *double* lag
 * (69), so the half-tempo lag's raw score routinely *exceeds* the true lag's —
 * requiring the half-lag to merely be a strong secondary peak (≥ 0.5×), not to win,
 * to prefer the faster tempo. Calibrated against real audio (the 2026-09
 * BPM-misdetection fix): a synthetic 174 BPM click cluster scores 0.50×, and a real
 * 174 BPM D&B track's body 0.66–0.80×, while a genuinely sparse slow track's
 * half-lag score is far below 0.5× (its onsets do not align at half their period),
 * so the threshold fast-tempo-prefers without over-doubling real half-tempos.
 *
 * The DJ-relevant tempo range is now caller-supplied via [minBpm]/[maxBpm] (Story 2.23), each
 * defaulting to the original 60-200 BPM bounds so callers that don't pass a band keep today's
 * exact behavior.
 */
object BpmDetector {
    private const val MIN_BPM = 60.0
    private const val MAX_BPM = 200.0
    private const val FRAME_SECONDS = 0.01 // 10 ms analysis frames
    private const val FFT_SIZE = 512 // nearest power of 2 ≥ 480 (10ms at 48 kHz)

    /**
     * A half-lag (2×-tempo) autocorrelation score at least this fraction of the best-lag
     * score counts as "significant periodicity" and wins the octave disambiguation toward
     * the faster tempo (see class KDoc for the real-audio calibration behind 0.5).
     */
    private const val OCTAVE_PREFER_THRESHOLD = 0.5

    fun detectBpm(samples: FloatArray, sampleRate: Int, minBpm: Double = MIN_BPM, maxBpm: Double = MAX_BPM): Float {
        if (samples.isEmpty() || sampleRate <= 0) return 0f

        val frameSize = (sampleRate * FRAME_SECONDS).toInt().coerceAtLeast(1)
        val frameCount = samples.size / frameSize
        if (frameCount < 2) return 0f

        // Spectral flux onset detection: more robust than RMS energy for complex music
        // because it emphasizes broadband energy changes (note onsets) while being
        // robust to gradual energy changes (filter sweeps, bass line variations) that
        // can create spurious periodicities in the RMS-based onset envelope.
        val onset = computeSpectralFlux(samples, frameSize, frameCount)

        // A genuinely silent/flat input (e.g. a track's lead-in) has zero onset strength
        // everywhere - every lag would tie at score 0.0 and the loop below would arbitrarily
        // "detect" whichever lag happens to be tried first. Report no detection instead
        // (review, code review 2026-08-15).
        if (onset.all { it == 0.0 }) return 0f

        val framesPerSecond = 1.0 / FRAME_SECONDS
        val minLagFrames = (framesPerSecond * 60.0 / maxBpm).toInt().coerceAtLeast(1)
        val maxLagFrames = (framesPerSecond * 60.0 / minBpm).toInt().coerceAtMost(frameCount - 1)
        if (maxLagFrames <= minLagFrames) return 0f

        var bestLag = minLagFrames
        var bestScore = Double.NEGATIVE_INFINITY
        for (lag in minLagFrames..maxLagFrames) {
            var score = 0.0
            val termCount = frameCount - lag
            for (f in 0 until termCount) {
                score += onset[f] * onset[f + lag]
            }
            // Normalize by the number of overlapping terms (review, code review 2026-08-15):
            // shorter lags always sum strictly more terms than longer lags, which otherwise
            // structurally biases the score toward short lags/higher BPMs (a tempo-doubling
            // risk) independent of the signal's actual periodicity strength.
            val normalizedScore = if (termCount > 0) score / termCount else 0.0
            if (normalizedScore > bestScore) {
                bestScore = normalizedScore
                bestLag = lag
            }
        }

        val periodSeconds = bestLag * FRAME_SECONDS
        if (periodSeconds <= 0.0) return 0f
        // Code review 2026-09-02 (Edge Case Hunter + Acceptance Auditor): `minLagFrames`/
        // `maxLagFrames` bound the *search window*, but integer-lag quantization means the BPM
        // implied by a boundary lag can land a hair outside [minBpm, maxBpm] (e.g. for the app's own
        // default 80-180 band, minLagFrames = floor(6000/180) = 33, whose implied BPM is 6000/33 =
        // 181.818 - just over the 180 ceiling). Without this clamp, AC-3's "mathematically guaranteed
        // to fall within [minBpm, maxBpm]" was not actually true, and a downstream caller applying a
        // half/double correction loop to that raw 181.8 would incorrectly halve a legitimate
        // near-ceiling tempo to ~90.9. Clamping here - once, at the source - makes the guarantee
        // genuinely hold for every caller, not just tolerated downstream.
        var bpm = (60.0 / periodSeconds).toFloat().coerceIn(minBpm.toFloat(), maxBpm.toFloat())

        // Octave correction: check whether 2× the detected BPM (half the lag) has a
        // *significant* autocorrelation score (>= OCTAVE_PREFER_THRESHOLD of the best),
        // catching the common half-tempo error where the autocorrelation locks onto the
        // half-beat periodicity instead of the full beat. E.g. a 174 BPM track where the
        // detector initially finds 87 BPM — the lag-34 (174 BPM) score is typically 50-80%
        // of the lag-69 (87 BPM) score (integer-lag quantization makes the double-lag
        // alignment perfect while the true lag misaligns by half a frame), so we correct
        // upward. Only checked when the half-lag is within the search window so we never
        // fabricate a score from an unexamined lag.
        val halfLag = bestLag / 2
        if (halfLag >= minLagFrames) {
            var halfScore = 0.0
            val halfTermCount = frameCount - halfLag
            for (f in 0 until halfTermCount) {
                halfScore += onset[f] * onset[f + halfLag]
            }
            val normalizedHalfScore = if (halfTermCount > 0) halfScore / halfTermCount else 0.0
            if (normalizedHalfScore >= OCTAVE_PREFER_THRESHOLD * bestScore) {
                val halfPeriodSeconds = halfLag * FRAME_SECONDS
                if (halfPeriodSeconds > 0.0) {
                    bpm = (60.0 / halfPeriodSeconds).toFloat().coerceIn(minBpm.toFloat(), maxBpm.toFloat())
                }
            }
        }

        return bpm
    }

    /**
     * Spectral flux onset detection: for each frame, compute the FFT magnitude spectrum
     * and sum the positive differences from the previous frame. This emphasises broadband
     * energy increases (note onsets — kick, snare, percussion) while being robust to
     * gradual energy changes (filter sweeps, volume rides) and narrowband variations
     * (single-instrument pitch changes) that can create spurious periodicities in a
     * simple RMS-energy onset envelope.
     *
     * Frames are [FFT_SIZE]-sample windows (zero-padded from [frameSize]) with a Hann
     * taper, processed through the existing [Fft] helper.
     */
    private fun computeSpectralFlux(samples: FloatArray, frameSize: Int, frameCount: Int): DoubleArray {
        val onset = DoubleArray(frameCount)
        val real = DoubleArray(FFT_SIZE)
        val imag = DoubleArray(FFT_SIZE)

        // Hann window for spectral analysis — reduces spectral leakage.
        val hannWindow = DoubleArray(FFT_SIZE) { n ->
            0.5 * (1.0 - cos(2.0 * PI * n / FFT_SIZE))
        }

        var prevMagnitudes = DoubleArray(FFT_SIZE / 2 + 1)

        for (f in 0 until frameCount) {
            // Fill FFT buffer with windowed frame (zero-padded to FFT_SIZE).
            val start = f * frameSize
            for (i in 0 until FFT_SIZE) {
                val sampleIdx = start + i
                real[i] = if (i < frameSize && sampleIdx < samples.size) {
                    samples[sampleIdx].toDouble() * hannWindow[i]
                } else {
                    0.0
                }
                imag[i] = 0.0
            }

            Fft.transform(real, imag)
            val magnitudes = Fft.magnitudes(real, imag)

            // Spectral flux: sum of positive magnitude differences from previous frame.
            if (f > 0) {
                var flux = 0.0
                for (k in magnitudes.indices) {
                    val diff = magnitudes[k] - prevMagnitudes[k]
                    if (diff > 0.0) flux += diff
                }
                onset[f] = flux
            }

            prevMagnitudes = magnitudes
        }

        return onset
    }
}
