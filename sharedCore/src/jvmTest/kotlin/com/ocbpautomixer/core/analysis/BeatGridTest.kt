package com.ocbpautomixer.core.analysis

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Story 2.11 (Prep B), Task 1: pins [BeatGrid.fromBpm] — THE single AD-10 BPM-downsampled-grid
 * derivation, shared verbatim by the detection lane (`KotlinDetectionPort.computeBeatGrid`
 * delegates here) and the tag fast-path (`TrackAnalysisResolver`) so both produce byte-identical
 * grids for the same BPM (Story 2.4's AC-5 single-lane discipline, extended to the grid).
 *
 * The rounding-not-truncation case is pinned explicitly: truncation biased every beat interval
 * slightly short in the same direction (the 2026-08-15 code-review fix), compounding into
 * measurable grid drift over a multi-minute track.
 */
class BeatGridTest {

    @Test
    fun `fromBpm at 128 bpm on the 48 kHz anchor yields a 22500-frame interval`() {
        assertEquals(BeatGrid(startFrame = 0L, intervalFrames = 22_500L), BeatGrid.fromBpm(bpm = 128f, sampleRate = 48_000))
    }

    @Test
    fun `fromBpm rounds rather than truncates the interval`() {
        // 60 / 137 * 48000 = 21021.89... — truncation would give 21_021, the pinned behavior is
        // the rounded 21_022 (review, code review 2026-08-15).
        assertEquals(BeatGrid(startFrame = 0L, intervalFrames = 21_022L), BeatGrid.fromBpm(bpm = 137f, sampleRate = 48_000))
    }

    @Test
    fun `fromBpm passes startFrame through on the happy path`() {
        assertEquals(
            BeatGrid(startFrame = 480_000L, intervalFrames = 22_500L),
            BeatGrid.fromBpm(bpm = 128f, sampleRate = 48_000, startFrame = 480_000L),
        )
    }

    @Test
    fun `fromBpm with a non-positive bpm yields an empty grid with the start frame preserved`() {
        assertEquals(BeatGrid(startFrame = 0L, intervalFrames = 0L), BeatGrid.fromBpm(bpm = 0f, sampleRate = 48_000))
        assertEquals(BeatGrid(startFrame = 0L, intervalFrames = 0L), BeatGrid.fromBpm(bpm = -128f, sampleRate = 48_000))
        assertEquals(
            BeatGrid(startFrame = 96_000L, intervalFrames = 0L),
            BeatGrid.fromBpm(bpm = -1f, sampleRate = 48_000, startFrame = 96_000L),
        )
    }

    @Test
    fun `fromBpm with a non-positive sample rate yields an empty grid with the start frame preserved`() {
        assertEquals(BeatGrid(startFrame = 0L, intervalFrames = 0L), BeatGrid.fromBpm(bpm = 128f, sampleRate = 0))
        assertEquals(BeatGrid(startFrame = 0L, intervalFrames = 0L), BeatGrid.fromBpm(bpm = 128f, sampleRate = -48_000))
        assertEquals(
            BeatGrid(startFrame = 192_000L, intervalFrames = 0L),
            BeatGrid.fromBpm(bpm = 128f, sampleRate = 0, startFrame = 192_000L),
        )
    }

    @Test
    fun `fromBpm with a NaN or infinite bpm yields an empty grid - NaN cannot slip past the guard`() {
        // `bpm <= 0f` is false for NaN, which would otherwise coerce `round((60.0 / NaN) * sr)`
        // to a misleading 0-interval sentinel — the guard must reject non-finite values too
        // (code review 2026-08-16).
        assertEquals(BeatGrid(startFrame = 0L, intervalFrames = 0L), BeatGrid.fromBpm(bpm = Float.NaN, sampleRate = 48_000))
        assertEquals(BeatGrid(startFrame = 0L, intervalFrames = 0L), BeatGrid.fromBpm(bpm = Float.POSITIVE_INFINITY, sampleRate = 48_000))
        assertEquals(BeatGrid(startFrame = 0L, intervalFrames = 0L), BeatGrid.fromBpm(bpm = Float.NEGATIVE_INFINITY, sampleRate = 48_000))
        assertEquals(
            BeatGrid(startFrame = 96_000L, intervalFrames = 0L),
            BeatGrid.fromBpm(bpm = Float.NaN, sampleRate = 48_000, startFrame = 96_000L),
        )
    }
}
