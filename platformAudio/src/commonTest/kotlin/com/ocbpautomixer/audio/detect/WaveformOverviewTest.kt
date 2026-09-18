package com.ocbpautomixer.audio.detect

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Story 5-3: weeds the [WaveformOverview] DSP. Determinism and the fixed-bin boundaries are the
 * load-bearing guarantees — the same decoded buffer must always produce the identical overview
 * (a persisted overview and a freshly recomputed one are interchangeable), and every bin must
 * own exactly one equal-width slice so hot spots stay put.
 */
class WaveformOverviewTest {

    @Test
    fun `empty input yields an empty overview - fail-closed, never throws`() {
        assertContentEquals(FloatArray(0), WaveformOverview.compute(FloatArray(0), 48_000))
    }

    @Test
    fun `undersized input (fewer samples than bins) yields an empty overview - still non-null`() {
        val undersized = FloatArray(WaveformOverview.BIN_COUNT - 1) { 0.5f }
        assertContentEquals(FloatArray(0), WaveformOverview.compute(undersized, 48_000))
    }

    @Test
    fun `a single loud sample lands in exactly its bin - the bin boundaries are explicit`() {
        // 512 samples / 256 bins = 2 samples per bin; sample 300 -> bin floor(300*256/512) = 150.
        val samples = FloatArray(512)
        samples[300] = 1f
        val overview = WaveformOverview.compute(samples, 48_000)
        assertEquals(WaveformOverview.BIN_COUNT, overview.size)
        assertEquals(1f, overview[150], "the spike's bin must own the full normalized peak")
        assertEquals(0f, overview[149], "the bin before the spike must stay silent")
        assertEquals(0f, overview[151], "the bin after the spike must stay silent")
    }

    @Test
    fun `constant-amplitude audio normalizes every bin to the global peak`() {
        val samples = FloatArray(48_000) { 0.25f } // one second of flat tone
        val overview = WaveformOverview.compute(samples, 48_000)
        assertEquals(WaveformOverview.BIN_COUNT, overview.size)
        assertTrue(overview.all { it == 1f }, "flat audio must normalize every bin to the loudest-bin peak")
    }

    @Test
    fun `output is deterministic for identical input`() {
        val samples = FloatArray(48_000) { i -> (i % 997) / 997f }
        val first = WaveformOverview.compute(samples, 48_000)
        val second = WaveformOverview.compute(samples, 48_000)
        assertContentEquals(first, second)
    }

    @Test
    fun `non-finite input is ignored - never a NaN or Infinity peak, never a crash`() {
        val samples = FloatArray(1024)
        samples[10] = Float.NaN
        samples[20] = Float.POSITIVE_INFINITY
        samples[30] = 1f
        val overview = WaveformOverview.compute(samples, 48_000)
        assertTrue(overview.all { it.isFinite() }, "non-finite samples must be skipped, never normalized")
        assertEquals(1f, overview.maxOrNull(), "the finite spike must still drive the normalization peak")
    }

    @Test
    fun `oversized buffers do not overflow the bin-slice math - no crash (Story 5_3 code review)`() {
        // Bin slicing at bin=255 overflows Int once samples.size >= 8_421_505 (`255 * size` > Int.MAX),
        // which yields a negative slice and would throw ArrayIndexOutOfBounds. Long slice math must
        // survive it: still exactly BIN_COUNT finite, normalized bins, never a throw.
        val samples = FloatArray(8_421_505) { 1f }
        val overview = WaveformOverview.compute(samples, 48_000)
        assertEquals(WaveformOverview.BIN_COUNT, overview.size)
        assertTrue(overview.all { it == 1f }, "a flat oversized buffer must normalize every bin to the global peak")
    }
}