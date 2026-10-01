package com.ocbpautomixer.audio.detect

import com.ocbpautomixer.core.analysis.BpmGridPhase
import kotlin.math.PI
import kotlin.math.abs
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
 * The octave step above resolves the 2:1 error only. Story 5-8 added a gated 3:2
 * (dotted-quarter) step for the 3:2 error the octave step structurally cannot see, where a
 * dotted-quarter pulse wins the autocorrelation and the tempo is reported at 2/3 of truth
 * (a 174 BPM D&B track read as ~115 BPM). It fires only when the 2× octave candidate is out
 * of the search band — the discriminator that measurement showed actually separates the two
 * cases; see the comment at the correction site for the 239-track calibration.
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

    /**
     * A 3:2 (dotted-quarter) autocorrelation score at least this fraction of the best-lag score
     * counts as "significant periodicity" and wins the dotted-quarter disambiguation toward the
     * faster tempo — but only in the narrow case the gate below admits (see the 3:2 KDoc on
     * [detectBpmAndGridPhase] for the real-audio calibration behind 0.5).
     */
    private const val THREE_TWO_PREFER_THRESHOLD = 0.5

    fun detectBpm(samples: FloatArray, sampleRate: Int, minBpm: Double = MIN_BPM, maxBpm: Double = MAX_BPM): Float =
        detectBpmAndGridPhase(samples, sampleRate, minBpm, maxBpm).bpm

    /**
     * F4 + F1 (Story 3.10): as [detectBpm], but also returns the measured phase of the winning
     * periodicity — the on-beat grid anchor — as [BpmGridPhase.startFrame] in [sampleRate]'s frame
     * space (the same space the grid's interval lives in). Returns `BpmGridPhase(0f, 0L)` in every
     * fail-closed case where [detectBpm] returns 0f.
     *
     * F4: the winning lag is refined parabolically between its neighbors so the reported BPM is a
     * fractional-period exact value, never an integer-10 ms quantization of it (fixes the drift
     * C2: the old integer lag made 174 BPM read as 176.5 and skewed boundary spacing).
     *
     * F1: the comb-aligned phase is the argmax over `p in [0, winnerLag)` of the total onset
     * strength of the cells `f ≡ p (mod winnerLag)` — the analysis-frame offset that best
     * explains the periodic onsets. `startFrame = phase * frameSize` (one 10 ms cell).
     */
    fun detectBpmAndGridPhase(samples: FloatArray, sampleRate: Int, minBpm: Double = MIN_BPM, maxBpm: Double = MAX_BPM): BpmGridPhase {
        if (samples.isEmpty() || sampleRate <= 0) return BpmGridPhase(0f, 0L)

        val frameSize = (sampleRate * FRAME_SECONDS).toInt().coerceAtLeast(1)
        val frameCount = samples.size / frameSize
        if (frameCount < 2) return BpmGridPhase(0f, 0L)

        // Spectral flux onset detection: more robust than RMS energy for complex music
        // because it emphasizes broadband energy changes (note onsets) while being
        // robust to gradual energy changes (filter sweeps, bass line variations) that
        // can create spurious periodicities in the RMS-based onset envelope.
        val onset = computeSpectralFlux(samples, frameSize, frameCount)

        // Code review 2026-09-10 (patch): a non-finite onset (e.g. Float.POSITIVE_INFINITY input
        // saturates the flux difference) would otherwise flow into the lag scores, where the F4
        // parabolic denominator and the octave ratio turn NaN and a NaN period slips past the
        // `periodSeconds <= 0.0` gate (NaN comparisons are false) into the returned bpm — violating
        // the KDoc "bpm <= 0f means no estimate" contract. Fail closed BEFORE the arithmetic.
        if (onset.any { !it.isFinite() }) return BpmGridPhase(0f, 0L)

        // A genuinely silent/flat input (e.g. a track's lead-in) has zero onset strength
        // everywhere - every lag would tie at score 0.0 and the loop below would arbitrarily
        // "detect" whichever lag happens to be tried first. Report no detection instead
        // (review, code review 2026-08-15).
        if (onset.all { it == 0.0 }) return BpmGridPhase(0f, 0L)

        val framesPerSecond = 1.0 / FRAME_SECONDS
        val minLagFrames = (framesPerSecond * 60.0 / maxBpm).toInt().coerceAtLeast(1)
        val maxLagFrames = (framesPerSecond * 60.0 / minBpm).toInt().coerceAtMost(frameCount - 1)
        if (maxLagFrames <= minLagFrames) return BpmGridPhase(0f, 0L)

        // Keep EVERY normalized lag score (index = lag): the F4 refinement needs its neighbors and
        // the octave step reuses the half-lag score — ONE search pass, no second ad-hoc loop.
        val scores = DoubleArray(maxLagFrames + 1)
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
            scores[lag] = normalizedScore
            if (normalizedScore > bestScore) {
                bestScore = normalizedScore
                bestLag = lag
            }
        }

        // Octave correction: check whether 2× the detected BPM (half the lag) has a
        // *significant* autocorrelation score (>= OCTAVE_PREFER_THRESHOLD of the best),
        // catching the common half-tempo error where the autocorrelation locks onto the
        // half-beat periodicity instead of the full beat. E.g. a 174 BPM track where the
        // detector initially finds 87 BPM — the lag-34 (174 BPM) score is typically 50-80%
        // of the lag-69 (87 BPM) score (integer-lag quantization makes the double-lag
        // alignment perfect while the true lag misaligns by half a frame), so we correct
        // upward. Only checked when the half-lag is within the search window so we never
        // fabricate a score from an unexamined lag. Decision logic UNCHANGED (Story 3.10
        // keeps it on the raw integer scores); it now reads the half-lag score from the
        // search array instead of recomputing it (the main loop normalized this exact lag).
        var winner = bestLag
        val halfLag = bestLag / 2
        val octaveInBand = halfLag >= minLagFrames
        if (octaveInBand && scores[halfLag] >= OCTAVE_PREFER_THRESHOLD * bestScore) winner = halfLag

        // 3:2 (dotted-quarter) correction (Story 5-8). The octave step above resolves the 2:1
        // error (detected half the true beat) but has NO answer for the 3:2 error, where a
        // dotted-quarter pulse in the track wins the autocorrelation and the detector reports
        // 2/3 of the true tempo. Symptom: a 174 BPM D&B track detected at ~115 BPM.
        //
        // GATED ON THE 2x OCTAVE BEING OUT OF BAND, and that gate is the whole design. Measured
        // over this user's whole 239-track library (Story 5-8 calibration, 60 s windows, production
        // decode + downmix, the configured 100-200 band): a 3:2 score ratio ALONE cannot
        // discriminate. The true 3:2 collapses scored 0.68-1.00 while correctly-detected 174 BPM
        // tracks scored 0.66-0.98 — near-total overlap, no usable threshold. The overlap is
        // structural: a 174 BPM track's autocorrelation often peaks at its 87 BPM half-time, whose
        // own 3:2 neighbour (130 BPM) is likewise a strong peak, so "3:2 score is high" is true of
        // the CORRECT answer too. What separates them is whether the 2x octave escape hatch exists:
        //
        //  - true 3:2 collapse (115 -> 173): 2x = 230 BPM is above maxBpm, octave OUT of band
        //  - correct 174 (raw peak 87, corrected up by the octave step): octave IN band
        //  - correct 174 (raw peak already 174): 3:2 = 261 is above maxBpm, 3:2 OUT of band
        //
        // So the rule fires only when the detector has no octave escape AND a strong, strictly
        // in-band 3:2 candidate. On the calibration set that promoted 63 of 239 tracks — every one
        // of the 63 the library had stored below 130 BPM, i.e. exactly the population the bug
        // created — and left all 176 correctly-detected tracks untouched. 0.5 sits below the
        // weakest true collapse measured (0.677) and matches the existing octave constant; the
        // gate, not the threshold, is what does the work.
        if (!octaveInBand) {
            val dottedLag = bestLag * 2 / 3
            // STRICTLY above minLagFrames, not merely inside the range. A candidate sitting exactly
            // ON the band floor is not a peak we have measured - it is the edge of the search, and
            // the F4 parabolic refinement below cannot validate it because its slower neighbour is
            // outside the score array. On the 100-200 calibration that distinction was decisive:
            // all three promotions landing on lag 30 (exactly the floor, i.e. pinned to the 200 BPM
            // ceiling with no corroborating neighbour) were spurious, while every promotion landing
            // at lag 31+ agreed with the stored tempo. Requiring a measurable interior peak keeps
            // the 63 genuine corrections and discards the 3 edge artifacts.
            if (dottedLag > minLagFrames &&
                dottedLag <= maxLagFrames &&
                scores[dottedLag] >= THREE_TWO_PREFER_THRESHOLD * bestScore
            ) {
                winner = dottedLag
            }
        }

        // F4: parabolic refinement around the WINNER (the tempo actually reported, after the
        // octave decision). Both neighbors must exist and the denominator must be non-degenerate;
        // the correction is clamped to ±0.5 of the peak so it can never leave the winning region.
        val delta = when {
            winner <= minLagFrames || winner >= maxLagFrames -> 0.0
            else -> {
                val denom = scores[winner - 1] - 2.0 * scores[winner] + scores[winner + 1]
                if (abs(denom) < 1e-12) 0.0
                else (0.5 * (scores[winner - 1] - scores[winner + 1]) / denom).coerceIn(-0.5, 0.5)
            }
        }
        val refinedLag = winner + delta
        val periodSeconds = refinedLag * FRAME_SECONDS
        // NaN-tightened fail-closed gate: `periodSeconds <= 0.0` alone lets a NaN slip (NaN < any
        // comparison), and the F4 clamp below is NaN-transparent — so `bpm` must never be NaN.
        if (!(periodSeconds > 0.0)) return BpmGridPhase(0f, 0L)
        // Code review 2026-09-02 (Edge Case Hunter + Acceptance Auditor): `minLagFrames`/
        // `maxLagFrames` bound the *search window*, but integer-lag quantization means the BPM
        // implied by a boundary lag can land a hair outside [minBpm, maxBpm] (e.g. for the app's own
        // default 80-180 band, minLagFrames = floor(6000/180) = 33, whose implied BPM is 6000/33 =
        // 181.818 - just over the 180 ceiling). Without this clamp, AC-3's "mathematically guaranteed
        // to fall within [minBpm, maxBpm]" was not actually true, and a downstream caller applying a
        // half/double correction loop to that raw 181.8 would incorrectly halve a legitimate
        // near-ceiling tempo to ~90.9. Clamping here - once, at the source - makes the guarantee
        // genuinely hold for every caller. Story 3.10: the clamp applies AFTER the F4 refinement.
        val bpm = (60.0 / periodSeconds).toFloat().coerceIn(minBpm.toFloat(), maxBpm.toFloat())

        // F1: comb-align the phase at the WINNER's period (the tempo actually reported, after the
        // octave decision) — never the pre-decision bestLag alone. p in [0, winner), summing the
        // onset cells that sit on each phase class. Every cell belongs to exactly one phase class,
        // and onset has at least one non-zero cell (guaranteed above), so the argmax is
        // well-defined. This is THE measured grid anchor the downstream beat grid persists.
        var bestPhase = 0
        var bestPhaseSum = Double.NEGATIVE_INFINITY
        for (p in 0 until winner) {
            var sum = 0.0
            var f = p
            while (f < frameCount) {
                sum += onset[f]
                f += winner
            }
            if (sum > bestPhaseSum) {
                bestPhaseSum = sum
                bestPhase = p
            }
        }
        val startFrame = bestPhase.toLong() * frameSize
        return BpmGridPhase(bpm = bpm, startFrame = startFrame)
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
