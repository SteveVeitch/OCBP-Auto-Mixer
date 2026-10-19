package com.ocbpautomixer.audio.detect

import com.ocbpautomixer.core.analysis.StructureSignals
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Story 6-1: weeds the [StructureDetector] build-spike DSP. The load-bearing guarantees are the
 * same as [WaveformOverviewTest]'s — determinism (identical bytes → identical signals) and a
 * fail-closed degenerate path that never throws — plus the raw-signal contract: the accumulator
 * retains a whole-track novelty envelope and peak-picks onset (beat) positions from it at the
 * 10 ms analysis-frame grid shared with [BpmDetector].
 */
class StructureDetectorTest {

    private val sampleRate = 48_000

    /** 10 ms frame at 48 kHz → 480-sample analysis frames → 100 envelope cells per second. */
    private val frameSize = 480

    @Test
    fun `a capture with no audio finishes to EMPTY - fail-closed, never throws`() {
        val signals = StructureDetector.open(sampleRate).finish()
        assertEquals(StructureSignals.EMPTY, signals)
    }

    @Test
    fun `a stream shorter than one analysis frame finishes to EMPTY - still non-null`() {
        val capture = StructureDetector.open(sampleRate)
        val short = FloatArray(frameSize - 1) { 0.5f }
        capture.accept(short, short.size)
        assertEquals(StructureSignals.EMPTY, capture.finish())
    }

    @Test
    fun `non-finite input is ignored - every envelope cell finite, never a throw`() {
        val capture = StructureDetector.open(sampleRate)
        val chunk = FloatArray(frameSize * 4)
        chunk[10] = Float.NaN
        chunk[500] = Float.POSITIVE_INFINITY
        chunk[1000] = Float.NEGATIVE_INFINITY
        chunk[1500] = 0.75f
        capture.accept(chunk, chunk.size)

        val signals = capture.finish()
        assertTrue(signals.energyEnvelope.all { it.isFinite() }, "non-finite samples must never poison the envelope")
    }

    @Test
    fun `a click track yields a non-empty envelope and beat positions on the frame grid`() {
        // 5 s of audio with a short burst every 0.5 s (an unambiguous onset train), offset a little
        // into each frame so the Hann window does not zero it.
        val total = sampleRate * 5
        val samples = FloatArray(total)
        for (beat in 1..9) {
            val start = beat * (sampleRate / 2) + 100
            for (i in 0 until 300) {
                val idx = start + i
                if (idx < total) samples[idx] = 1f
            }
        }

        val signals = feed(samples, chunkSize = 4096)

        assertEquals(total / frameSize, signals.energyEnvelope.size, "one envelope cell per 10 ms frame")
        assertEquals(100, signals.envelopeRateHz, "the 48 kHz anchor yields 100 envelope cells per second")
        assertTrue(signals.beatPositions.isNotEmpty(), "a click train must produce onset positions")
        assertTrue(
            signals.beatPositions.all { it % frameSize.toLong() == 0L },
            "every beat position must land on the analysis-frame grid",
        )
        assertTrue(signals.downbeatCandidates.size <= signals.beatPositions.size, "downbeat candidates are a subset of beats")
        // Accuracy, not just by-construction truths: every injected click must be recovered, and no
        // extra onset may be invented. Positions are quantised to the 10 ms frame containing the
        // click, so two frames (960 samples) is a safe tolerance for the Hann-window smear.
        val clicks = (1..9).map { (it * (sampleRate / 2) + 100).toLong() }
        clicks.forEach { click ->
            assertTrue(
                signals.beatPositions.any { abs(it - click) <= 2L * frameSize },
                "a detected beat must land within two frames of each click at $click (beats=${signals.beatPositions})",
            )
        }
        assertEquals(9, signals.beatPositions.size, "exactly one onset per click - none missed, none invented: ${signals.beatPositions}")
    }

    @Test
    fun `an off-grid intro does not anchor an onset at the file start`() {
        // AC-1 (ENH FR-2 groundwork, Story 6-1): the detector must latch onto the steady rhythm, not
        // treat an opening that is not on the beat grid as bar one. The first 2 s here are a
        // no-onset opening; the steady click train only starts after it, deliberately off any 0.5 s
        // file-relative grid (offset 0.13 s), so a "bar 1 == file position zero" assumption would be
        // visibly wrong.
        val total = sampleRate * 5
        val samples = FloatArray(total)
        val introEnd = sampleRate * 2
        val offset = (sampleRate * 0.13).toInt()
        val clicks = ArrayList<Long>()
        var click = introEnd + offset
        while (click < total) {
            for (i in 0 until 300) {
                val idx = click + i
                if (idx < total) samples[idx] = 1f
            }
            clicks.add(click.toLong())
            click += sampleRate / 2
        }

        val signals = feed(samples, chunkSize = 4096)

        assertTrue(signals.beatPositions.isNotEmpty(), "the steady train must be found")
        assertTrue(
            signals.beatPositions.none { it < (introEnd - frameSize).toLong() },
            "the off-grid intro must not produce an onset: ${signals.beatPositions}",
        )
        clicks.forEach { c ->
            assertTrue(
                signals.beatPositions.any { abs(it - c) <= 2L * frameSize },
                "a beat must land within two frames of the off-grid click at $c (beats=${signals.beatPositions})",
            )
        }
    }

    @Test
    fun `output is deterministic for identical input - the signal is a pure function of the samples`() {
        val samples = FloatArray(sampleRate * 3) { i -> ((i % 1000) - 500) / 500f }
        val first = feed(samples, chunkSize = 1000)
        val second = feed(samples, chunkSize = 7777)
        assertEquals(first, second, "chunk boundaries must not change the derived signals")
    }

    @Test
    fun `finish is memoized and accept after finish is a no-op`() {
        val capture = StructureDetector.open(sampleRate)
        val samples = FloatArray(frameSize * 10) { if (it % 100 == 0) 1f else 0f }
        capture.accept(samples, samples.size)

        val first = capture.finish()
        capture.accept(FloatArray(frameSize * 10) { 1f }, frameSize * 10) // must be ignored
        val second = capture.finish()

        assertSame(first, second, "finish must return the same cached result and accept must be inert afterwards")
    }

    private fun feed(samples: FloatArray, chunkSize: Int): StructureSignals {
        val capture = StructureDetector.open(sampleRate)
        var offset = 0
        while (offset < samples.size) {
            val n = minOf(chunkSize, samples.size - offset)
            val chunk = samples.copyOfRange(offset, offset + n)
            capture.accept(chunk, n)
            offset += n
        }
        return capture.finish()
    }
}
