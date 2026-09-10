package com.ocbpautomixer.core.core.schedule

import com.ocbpautomixer.core.analysis.BeatGrid
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Story 3.2, Task 1: pure musical-position math over [BeatGrid] + committed tempo — zero platform
 * deps, single derivation lane anchored to the grid's own [BeatGrid.startFrame].
 */
class BarPhaseMathTest {

    // 174 BPM at 48 kHz would be ~16_552; these tests use small round intervals so every expected
    // value is hand-computable. intervalFrames is derived at the track's NATIVE BPM (Story 2.11);
    // tempo scales it.

    @Test
    fun `effectiveBeatIntervalFrames at native tempo returns the grid interval unchanged`() {
        val grid = BeatGrid(startFrame = 1000L, intervalFrames = 1000L)
        assertEquals(1000L, BarPhaseMath.effectiveBeatIntervalFrames(grid, tempo = 1f))
    }

    @Test
    fun `effectiveBeatIntervalFrames scales by committed tempo with exact rounded values`() {
        val grid = BeatGrid(startFrame = 0L, intervalFrames = 1000L)
        // 1000 / 1.04 = 961.538... -> rounds to 962 (same rounding lane as BeatGrid.fromBpm).
        assertEquals(962L, BarPhaseMath.effectiveBeatIntervalFrames(grid, tempo = 1.04f))
        // 1000 / 2 = 500 exactly.
        assertEquals(500L, BarPhaseMath.effectiveBeatIntervalFrames(grid, tempo = 2f))
        // 1000 / 0.5 = 2000 exactly.
        assertEquals(2000L, BarPhaseMath.effectiveBeatIntervalFrames(grid, tempo = 0.5f))
    }

    @Test
    fun `nextBarBoundaries at native tempo align to startFrame plus k times 4 beats`() {
        val grid = BeatGrid(startFrame = 1000L, intervalFrames = 1000L)
        val boundaries = BarPhaseMath.nextBarBoundaries(grid, tempo = 1f, fromFrameInclusive = 1000L, count = 3)
        // Bar = 4 beats of 1000 frames each: startFrame + k*4000.
        assertEquals(listOf(1000L, 5000L, 9000L), boundaries)
    }

    @Test
    fun `nextBarBoundaries scale with committed tempo using exact rounded values`() {
        val grid = BeatGrid(startFrame = 0L, intervalFrames = 1000L)
        // effective beat interval at tempo 1.04f is 962 -> bar = 3848.
        val boundaries = BarPhaseMath.nextBarBoundaries(grid, tempo = 1.04f, fromFrameInclusive = 0L, count = 3)
        assertEquals(listOf(0L, 3848L, 7696L), boundaries)
    }

    @Test
    fun `a fromFrameInclusive mid-bar lands the first boundary at the NEXT bar edge not the current one`() {
        val grid = BeatGrid(startFrame = 0L, intervalFrames = 1000L)
        // 5000 sits mid-bar inside [4000, 8000) - the first boundary must be 8000, never 4000.
        val boundaries = BarPhaseMath.nextBarBoundaries(grid, tempo = 1f, fromFrameInclusive = 5000L, count = 2)
        assertEquals(listOf(8000L, 12000L), boundaries)
    }

    @Test
    fun `a fromFrameInclusive exactly on a boundary includes that boundary`() {
        val grid = BeatGrid(startFrame = 0L, intervalFrames = 1000L)
        val boundaries = BarPhaseMath.nextBarBoundaries(grid, tempo = 1f, fromFrameInclusive = 4000L, count = 2)
        assertEquals(listOf(4000L, 8000L), boundaries)
    }

    @Test
    fun `boundaries are strictly increasing and never before fromFrameInclusive`() {
        val grid = BeatGrid(startFrame = 1234L, intervalFrames = 777L)
        val boundaries = BarPhaseMath.nextBarBoundaries(grid, tempo = 1.03f, fromFrameInclusive = 50_000L, count = 32)
        assertEquals(32, boundaries.size)
        assertTrue(boundaries.zipWithNext().all { (a, b) -> b > a }, "must be strictly increasing")
        assertTrue(boundaries.all { it >= 50_000L }, "every boundary must be at or after fromFrameInclusive")
    }

    @Test
    fun `a fromFrameInclusive before the anchor still yields boundaries starting at the anchor`() {
        val grid = BeatGrid(startFrame = 1000L, intervalFrames = 1000L)
        val boundaries = BarPhaseMath.nextBarBoundaries(grid, tempo = 1f, fromFrameInclusive = 100L, count = 2)
        assertEquals(listOf(1000L, 5000L), boundaries)
    }

    @Test
    fun `the empty-grid sentinel yields an empty list and null phase everywhere`() {
        val grid = BeatGrid(startFrame = 0L, intervalFrames = 0L) // what BeatGrid.fromBpm's guard produces
        assertEquals(emptyList(), BarPhaseMath.nextBarBoundaries(grid, tempo = 1f, fromFrameInclusive = 0L, count = 8))
        assertEquals(0L, BarPhaseMath.effectiveBeatIntervalFrames(grid, tempo = 1f))
        assertNull(BarPhaseMath.barPhase(grid, tempo = 1f, frame = 0L))
        assertNull(BarPhaseMath.barPhase(grid, tempo = 1f, frame = 999_999L))
    }

    @Test
    fun `a non-positive count yields an empty list`() {
        val grid = BeatGrid(startFrame = 0L, intervalFrames = 1000L)
        assertEquals(emptyList(), BarPhaseMath.nextBarBoundaries(grid, tempo = 1f, fromFrameInclusive = 0L, count = 0))
        assertEquals(emptyList(), BarPhaseMath.nextBarBoundaries(grid, tempo = 1f, fromFrameInclusive = 0L, count = -3))
    }

    @Test
    fun `tempo zero negative or NaN fails closed`() {
        val grid = BeatGrid(startFrame = 0L, intervalFrames = 1000L)
        for (tempo in listOf(0f, -1f, Float.NaN)) {
            assertEquals(0L, BarPhaseMath.effectiveBeatIntervalFrames(grid, tempo), "tempo=$tempo")
            assertEquals(
                emptyList(),
                BarPhaseMath.nextBarBoundaries(grid, tempo = tempo, fromFrameInclusive = 0L, count = 4),
                "tempo=$tempo",
            )
            assertNull(BarPhaseMath.barPhase(grid, tempo = tempo, frame = 500L), "tempo=$tempo")
        }
    }

    @Test
    fun `barPhase wraps correctly across consecutive bars and returns null before the anchor`() {
        val grid = BeatGrid(startFrame = 1000L, intervalFrames = 1000L) // bar = 4000 frames
        assertEquals(0f, BarPhaseMath.barPhase(grid, tempo = 1f, frame = 1000L), "anchor starts a bar at phase 0")
        assertEquals(0.5f, BarPhaseMath.barPhase(grid, tempo = 1f, frame = 3000L), "halfway through the first bar")
        assertEquals(0f, BarPhaseMath.barPhase(grid, tempo = 1f, frame = 5000L), "second bar wraps back to phase 0")
        assertEquals(0.25f, BarPhaseMath.barPhase(grid, tempo = 1f, frame = 6000L))
        assertNull(BarPhaseMath.barPhase(grid, tempo = 1f, frame = 999L), "before the anchor there is no phase")
    }

    @Test
    fun `barPhase accounts for the committed tempo scaling`() {
        val grid = BeatGrid(startFrame = 0L, intervalFrames = 1000L)
        // At tempo 1.04f the effective bar is 4 * 962 = 3848 frames; frame 1924 is exactly halfway.
        assertEquals(0.5f, BarPhaseMath.barPhase(grid, tempo = 1.04f, frame = 1924L))
    }

    @Test
    fun `nextBarBoundaries scale the grid anchor into audible space at non-unit tempo - code review D2`() {
        // 96_000 / 2 = 48_000 audible anchor; 20_000 / 2 = 10_000 beat interval (bar 40_000).
        val grid = BeatGrid(startFrame = 96_000L, intervalFrames = 20_000L)
        val boundaries = BarPhaseMath.nextBarBoundaries(grid, tempo = 2f, fromFrameInclusive = 0L, count = 3)
        assertEquals(listOf(48_000L, 88_000L, 128_000L), boundaries)
    }

    @Test
    fun `barPhase uses the tempo-scaled anchor as the bar start - code review D2`() {
        val grid = BeatGrid(startFrame = 96_000L, intervalFrames = 20_000L)
        assertEquals(0f, BarPhaseMath.barPhase(grid, tempo = 2f, frame = 48_000L), "scaled anchor starts a bar at phase 0")
        assertEquals(0.25f, BarPhaseMath.barPhase(grid, tempo = 2f, frame = 58_000L), "quarter bar after the scaled anchor")
        assertNull(BarPhaseMath.barPhase(grid, tempo = 2f, frame = 47_999L), "before the scaled anchor there is no phase")
    }

    @Test
    fun `nextBarBoundaries keep the anchor unscaled and exact at identity tempo and startFrame zero - code review D2`() {
        // Identity: round(96_000 / 1) is exactly 96_000 — no drift for the unit-tempo default.
        val grid = BeatGrid(startFrame = 96_000L, intervalFrames = 20_000L)
        assertEquals(
            listOf(96_000L, 176_000L, 256_000L),
            BarPhaseMath.nextBarBoundaries(grid, tempo = 1f, fromFrameInclusive = 96_000L, count = 3),
        )
        // A sample-head grid (startFrame 0) has nothing to scale — stays 0 at any tempo.
        val zeroAnchor = BeatGrid(startFrame = 0L, intervalFrames = 20_000L)
        assertEquals(
            listOf(0L, 40_000L, 80_000L),
            BarPhaseMath.nextBarBoundaries(zeroAnchor, tempo = 2f, fromFrameInclusive = 0L, count = 3),
        )
    }

    @Test
    fun `a degenerate tiny positive tempo fails closed instead of overflowing the bar multiplication`() {
        val grid = BeatGrid(startFrame = 0L, intervalFrames = 1000L)
        // 1000 / 1e-30f saturates the division toward Long.MAX_VALUE; barFrames = interval * 4
        // would wrap negative and produce decreasing "boundaries" / an out-of-contract phase.
        // Both consumers must fail closed (empty list / null) rather than emit garbage.
        assertTrue(BarPhaseMath.nextBarBoundaries(grid, tempo = 1e-30f, fromFrameInclusive = 0L, count = 4).isEmpty())
        assertNull(BarPhaseMath.barPhase(grid, tempo = 1e-30f, frame = 500L))
    }
}
