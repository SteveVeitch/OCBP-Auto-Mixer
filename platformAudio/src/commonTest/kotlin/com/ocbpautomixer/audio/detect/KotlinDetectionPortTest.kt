package com.ocbpautomixer.audio.detect

import com.ocbpautomixer.core.analysis.BeatGrid
import kotlin.test.Test
import kotlin.test.assertEquals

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
}
