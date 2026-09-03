package com.ocbpautomixer.audio.detect

import kotlin.math.sqrt

/**
 * Autocorrelation-of-onset-envelope BPM estimator (pure Kotlin - Story 2.2's
 * build-spike resolution, see the story's Dev Notes for why this replaces a
 * literal SoundTouch integration for detection). Same class of algorithm
 * (period/tempo estimation from an audio signal) and output contract (BPM as
 * a [Float]) AD-16 calls for, on a different implementation substrate.
 *
 * The DJ-relevant tempo range is now caller-supplied via [minBpm]/[maxBpm] (Story 2.23), each
 * defaulting to the original 60-200 BPM bounds so callers that don't pass a band keep today's
 * exact behavior.
 */
object BpmDetector {
    private const val MIN_BPM = 60.0
    private const val MAX_BPM = 200.0
    private const val FRAME_SECONDS = 0.01 // 10 ms analysis frames

    fun detectBpm(samples: FloatArray, sampleRate: Int, minBpm: Double = MIN_BPM, maxBpm: Double = MAX_BPM): Float {
        if (samples.isEmpty() || sampleRate <= 0) return 0f

        val frameSize = (sampleRate * FRAME_SECONDS).toInt().coerceAtLeast(1)
        val frameCount = samples.size / frameSize
        if (frameCount < 2) return 0f

        // Frame-wise RMS energy envelope.
        val envelope = DoubleArray(frameCount)
        for (f in 0 until frameCount) {
            var sum = 0.0
            val start = f * frameSize
            for (i in start until start + frameSize) {
                val v = samples[i].toDouble()
                sum += v * v
            }
            envelope[f] = sqrt(sum / frameSize)
        }

        // Onset strength: half-wave rectified first difference of the envelope.
        val onset = DoubleArray(frameCount)
        for (f in 1 until frameCount) {
            onset[f] = (envelope[f] - envelope[f - 1]).coerceAtLeast(0.0)
        }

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
        return (60.0 / periodSeconds).toFloat().coerceIn(minBpm.toFloat(), maxBpm.toFloat())
    }
}
