package com.ocbpautomixer.audio.detect

import com.ocbpautomixer.core.analysis.BeatGrid
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Story 2.11 (Prep B), Task 1 delegation seam: pins that `KotlinDetectionPort.computeBeatGrid`
 * delegates to `BeatGrid.fromBpm` — THE single AD-10 BPM-downsampled-grid derivation shared with
 * the tag fast-path (Story 2.4's AC-5 single-lane discipline, extended to the grid). Without this
 * test the seam could drift back to an independent formula — exactly the divergence the story
 * exists to prevent — and every `BeatGridTest` case would still pass (code review 2026-08-16).
 */
class KotlinDetectionPortTest {

    private val port = KotlinDetectionPort()

    @Test
    fun `computeBeatGrid delegates to BeatGrid fromBpm on the happy path`() {
        assertEquals(BeatGrid.fromBpm(bpm = 128f, sampleRate = 48_000), port.computeBeatGrid(128f, 48_000, 0L))
        assertEquals(
            BeatGrid.fromBpm(bpm = 137f, sampleRate = 48_000, startFrame = 12_345L),
            port.computeBeatGrid(137f, 48_000, 12_345L),
        )
    }

    @Test
    fun `computeBeatGrid inherits the fail-closed guard via the delegation`() {
        assertEquals(BeatGrid.fromBpm(bpm = 0f, sampleRate = 48_000), port.computeBeatGrid(0f, 48_000, 0L))
        assertEquals(BeatGrid.fromBpm(bpm = Float.NaN, sampleRate = 48_000), port.computeBeatGrid(Float.NaN, 48_000, 0L))
    }

    @Test
    fun `computeWaveformOverview delegates to the single shared WaveformOverview DSP - Story 5_3`() {
        val samples = FloatArray(48_000) { (it % 100) / 100f }
        assertContentEquals(
            WaveformOverview.compute(samples, 48_000),
            port.computeWaveformOverview(samples, 48_000),
            "the concrete port must forward to THE shared kernel — one overview derivation on both targets",
        )
    }

    @Test
    fun `computeWaveformOverview fails closed on a degenerate buffer - empty result, never a crash - Story 5_3`() {
        assertContentEquals(
            FloatArray(0),
            port.computeWaveformOverview(FloatArray(0), 48_000),
            "an empty buffer must yield an EMPTY (non-null) overview so the backfill gate converges",
        )
    }

    @Test
    fun `detectBpmWithGridPhase measures the on-beat phase - Story 3_10 F1`() {
        // A phase-offset click track must yield a non-zero startFrame via the phase-carrying port
        // lane, and the port's BPM must match the plain lane's BPM (single detection behind both).
        // Guard = two analysis frames: cell quantization plus the split-residue drift-tie of the
        // comb (period 46.875 cells vs the integer 47 alignment) — see BpmDetectorTest for the
        // same analysis.
        val sampleRate = 48_000
        val offsetFrames = 11_250L
        val samples = clickTrack(sampleRate, 128.0, offsetFrames)
        val withPhase = port.detectBpmWithGridPhase(samples, sampleRate)
        assertEquals(port.detectBpm(samples, sampleRate), withPhase.bpm, "both port lanes report the same BPM")
        assertTrue(withPhase.startFrame > 0L, "a phase-offset track must carry a measured grid phase, got ${withPhase.startFrame}")
        val frameSize = (sampleRate * 0.01).toInt()
        assertTrue(
            withPhase.startFrame in (offsetFrames - 2 * frameSize)..(offsetFrames + 2 * frameSize),
            "expected startFrame within two 10 ms analysis frames of the true onset ($offsetFrames), got ${withPhase.startFrame}",
        )
    }

    private fun clickTrack(sampleRate: Int, bpm: Double, offsetFrames: Long): FloatArray {
        val intervalSeconds = 60.0 / bpm
        val durationSeconds = 8.0
        val totalSamples = (sampleRate * durationSeconds).toInt()
        val clickLength = (sampleRate * 0.005).toInt() // 5 ms click

        val samples = FloatArray(totalSamples)
        var nextClickSample = offsetFrames.toInt()
        while (nextClickSample < totalSamples) {
            for (i in 0 until clickLength) {
                val idx = nextClickSample + i
                if (idx in samples.indices) samples[idx] = 1.0f
            }
            nextClickSample += (sampleRate * intervalSeconds).toInt()
        }
        return samples
    }
}
