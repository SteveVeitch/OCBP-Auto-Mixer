package com.ocbpautomixer.audio.detect

import com.ocbpautomixer.core.analysis.StructureCapture
import com.ocbpautomixer.core.analysis.StructureSignals
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Story 6-1 (AD-10/AD-27) — the pinned structure-detector build spike: a **pure-Kotlin
 * extension of the existing spectral-flux machinery** (the same call the Story 2.2 spike made
 * when SoundTouch had no prebuilt cross-platform artifact).
 *
 * Why this approach (recorded per the story's build-spike requirement):
 * - **KMP-viable on both targets** — pure Kotlin in `commonMain` over [Fft], exactly like
 *   [BpmDetector]/[WaveformOverview]/[KeyDetector], so it compiles and runs on Android ART and
 *   the desktop JVM by construction (no JNI, no platform API — AD-18).
 * - **License axis (AD-27)** — no new dependency at all. The candidates the spike rejected are
 *   all distribution-incompatible with this app: `aubio` (GPL-3.0), `Essentia` (AGPL-3.0) and
 *   `TarsosDSP` (GPL-3.0) would all force copyleft on the shipped app; SoundTouch's LGPL is the
 *   established acceptable baseline, and this detector needs no third-party code whatsoever.
 * - **Raw signals only** — it emits beat positions, Downbeat/anchor candidates, and a coarse
 *   energy/novelty envelope ([StructureSignals]); it never pre-bakes phrase/outro labels, which
 *   would violate AD-27's two-schema split.
 *
 * The novelty envelope is [BpmDetector]'s per-frame broadband spectral flux (positive magnitude
 * change between consecutive FFT frames) — the exact "novelty/energy envelope" AD-26 names as a
 * raw signal. Unlike the BPM pass, which computes the flux once over a 60 s window and discards
 * it, this accumulator **retains the flux for the whole stream** (the deferred-work resolve),
 * then peak-picks onsets from it. Frame geometry matches [BpmDetector] (10 ms frames, 512-point
 * FFT) so the two lanes share one analysis-frame convention.
 *
 * Fail-closed: an empty/short/all-non-finite stream yields [StructureSignals.EMPTY] from
 * [StructureCapture.finish], never a throw. Deterministic: identical input bytes produce
 * identical signals (no RNG, no wall-clock, no accumulation-order dependence beyond chunk
 * boundaries — chunks split a frame only at a fixed 10 ms boundary, and the retained envelope is
 * a pure function of the concatenated samples).
 */
object StructureDetector {

    private const val FRAME_SECONDS = 0.01 // 10 ms analysis frames — matches BpmDetector.
    private const val MIN_PEAK_SEPARATION_SECONDS = 0.2

    /**
     * A cell counts as an onset (beat position) when its novelty is at/above
     * `mean + BEAT_PEAK_STD_FACTOR · stddev`; a stronger `+ STRONG_PEAK_STD_FACTOR · stddev`
     * threshold selects the Downbeat/anchor candidates (a coarse subset Story 6.2 refines).
     */
    private const val BEAT_PEAK_STD_FACTOR = 1.0
    private const val STRONG_PEAK_STD_FACTOR = 2.0

    /** Opens a whole-track streaming capture for [sampleRate] (the 48 kHz anchor). */
    fun open(sampleRate: Int): StructureCapture = Capture(sampleRate)

    private class Capture(private val sampleRate: Int) : StructureCapture {
        private val frameSize: Int =
            if (sampleRate > 0) (sampleRate * FRAME_SECONDS).toInt().coerceAtLeast(1) else 1
        private val fftSize: Int = nextPowerOfTwo(frameSize).coerceAtLeast(2)
        private val hann: DoubleArray = DoubleArray(fftSize) { n -> 0.5 * (1.0 - cos(2.0 * PI * n / fftSize)) }

        private val real = DoubleArray(fftSize)
        private val imag = DoubleArray(fftSize)
        private val pending = FloatArray(frameSize)
        private var pendingCount = 0
        private var prevMagnitudes: DoubleArray? = null

        // Growable primitive novelty envelope — index == analysis-frame index. Bounded: 100 cells/s
        // of audio (~36k floats / 6 min), never the decoded PCM.
        private var envelope = FloatArray(256)
        private var envelopeCount = 0

        private var finished = false
        private var result: StructureSignals? = null

        override fun accept(chunk: FloatArray, frames: Int) {
            if (finished) return
            val n = frames.coerceIn(0, chunk.size)
            for (i in 0 until n) {
                val sample = chunk[i]
                pending[pendingCount] = if (sample.isFinite()) sample else 0f
                pendingCount++
                if (pendingCount == frameSize) {
                    processFrame()
                    pendingCount = 0
                }
            }
        }

        override fun finish(): StructureSignals {
            result?.let { return it }
            finished = true
            val built = buildSignals()
            result = built
            return built
        }

        private fun buildSignals(): StructureSignals {
            if (sampleRate <= 0 || envelopeCount == 0) return StructureSignals.EMPTY
            val env = envelope.copyOf(envelopeCount)

            var mean = 0.0
            for (value in env) mean += value
            mean /= env.size
            var variance = 0.0
            for (value in env) {
                val d = value - mean
                variance += d * d
            }
            variance /= env.size
            val std = sqrt(variance)
            val beatThreshold = mean + BEAT_PEAK_STD_FACTOR * std
            val strongThreshold = mean + STRONG_PEAK_STD_FACTOR * std

            val envelopeRateHz = if (frameSize > 0) sampleRate / frameSize else 0
            val minSeparation = if (envelopeRateHz > 0) {
                (MIN_PEAK_SEPARATION_SECONDS * envelopeRateHz).toInt().coerceAtLeast(1)
            } else {
                1
            }

            // Candidate onsets: a cell above the statistics threshold that is a local maximum.
            // A zero-novelty cell is never an onset (keeps a silent/flat stream at no beats, and
            // keeps the statistics threshold from admitting a spurious last-cell peak).
            val candidates = ArrayList<Int>()
            for (i in env.indices) {
                val value = env[i]
                if (value <= 0f || value < beatThreshold) continue
                val isLocalMax = (i == 0 || value >= env[i - 1]) &&
                    (i == env.size - 1 || value > env[i + 1])
                if (isLocalMax) candidates.add(i)
            }
            // Non-maximum suppression keeps the STRONGEST peak in every separation window, not
            // merely the first one seen: iterating strongest-first (ties by earlier index, so the
            // result stays deterministic) and dropping every candidate within `minSeparation` of an
            // already-kept peak means a genuine onset is never suppressed in favour of a weaker
            // neighbouring spurious peak. Kept peaks are then emitted in ascending time order.
            val ranked = candidates.sortedWith(compareByDescending<Int> { env[it] }.thenBy { it })
            val kept = ArrayList<Int>()
            for (candidate in ranked) {
                if (kept.none { abs(it - candidate) < minSeparation }) kept.add(candidate)
            }
            kept.sort()
            val beats = ArrayList<Long>(kept.size)
            val downbeats = ArrayList<Long>()
            for (index in kept) {
                beats.add(index.toLong() * frameSize)
                if (env[index] >= strongThreshold) downbeats.add(index.toLong() * frameSize)
            }

            return StructureSignals(
                sampleRate = sampleRate,
                envelopeRateHz = envelopeRateHz,
                energyEnvelope = env.toList(),
                beatPositions = beats,
                downbeatCandidates = downbeats,
            )
        }

        private fun processFrame() {
            for (k in 0 until fftSize) {
                real[k] = if (k < frameSize) pending[k].toDouble() * hann[k] else 0.0
                imag[k] = 0.0
            }
            Fft.transform(real, imag)
            val magnitudes = Fft.magnitudes(real, imag)
            val prev = prevMagnitudes
            if (prev == null) {
                addEnvelope(0f)
            } else {
                var flux = 0.0
                for (k in magnitudes.indices) {
                    val diff = magnitudes[k] - prev[k]
                    if (diff > 0.0) flux += diff
                }
                addEnvelope(flux.toFloat())
            }
            prevMagnitudes = magnitudes
        }

        private fun addEnvelope(value: Float) {
            if (envelopeCount == envelope.size) envelope = envelope.copyOf(envelope.size * 2)
            envelope[envelopeCount++] = value
        }
    }

    private fun nextPowerOfTwo(value: Int): Int {
        var power = 1
        while (power < value) power = power shl 1
        return power
    }
}
