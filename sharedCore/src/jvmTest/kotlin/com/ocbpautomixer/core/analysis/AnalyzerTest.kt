package com.ocbpautomixer.core.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Story 3.10 review patch (2026-09-10): proves the single detection LANE contract end-to-end at the
 * Analyzer seam. `detectBpmWithGridPhase` is the ONE phase-carrying entry point (AC-2 clause) and
 * [Analyzer] must route the measured [BpmGridPhase.startFrame] into `computeBeatGrid` — it is this
 * measured anchor (not sample 0) that lands in the persisted, versioned `BeatGrid`. The fake makes
 * `detectBpm` throw: any stray call would fail loudly instead of silently double-detecting.
 */
class AnalyzerTest {

    private class RecordingPort(
        private val detection: BpmGridPhase = BpmGridPhase(bpm = 128f, startFrame = 96_000L),
    ) : DetectionPort {
        var detectBpmCalls = 0
        var withGridCalls = 0
        var computeCalls = 0
        var lastMinBpm = 0.0
        var lastMaxBpm = 0.0

        override fun detectBpm(samples: FloatArray, sampleRate: Int, minBpm: Double, maxBpm: Double): Float {
            detectBpmCalls++
            error("Analyzer must never call detectBpm directly — detection is a single lane (AC-2)")
        }

        override fun detectBpmWithGridPhase(
            samples: FloatArray,
            sampleRate: Int,
            minBpm: Double,
            maxBpm: Double,
        ): BpmGridPhase {
            withGridCalls++
            lastMinBpm = minBpm
            lastMaxBpm = maxBpm
            return detection
        }

        override fun detectKey(samples: FloatArray, sampleRate: Int): String? = "8A"

        override fun computeBeatGrid(bpm: Float, sampleRate: Int, startFrame: Long): BeatGrid {
            computeCalls++
            return BeatGrid.fromBpm(bpm, sampleRate, startFrame)
        }
    }

    @Test
    fun `single lane - the measured startFrame flows into the persisted grid and detectBpm is never called`() {
        val port = RecordingPort(detection = BpmGridPhase(bpm = 128f, startFrame = 96_000L))
        val result = Analyzer(port).analyze(FloatArray(0), 48_000)

        assertEquals(128f, result.bpm)
        assertEquals("8A", result.musicalKey)
        assertEquals(AnalysisResult.CURRENT_VERSION, result.analysisVersion)
        assertEquals(96_000L, result.beatGrid?.startFrame, "the measured grid anchor must survive into the result")
        assertEquals(1, port.withGridCalls, "exactly ONE phase-carrying detection pass")
        assertEquals(0, port.detectBpmCalls, "detectBpm must never be invoked")
        assertEquals(1, port.computeCalls)
    }

    @Test
    fun `minBpm and maxBpm are forwarded into the detection lane`() {
        val port = RecordingPort()
        Analyzer(port).analyze(FloatArray(0), 48_000, minBpm = 80.0, maxBpm = 180.0)
        assertEquals(80.0, port.lastMinBpm)
        assertEquals(180.0, port.lastMaxBpm)
    }

    @Test
    fun `a failed detection yields a null bpm and grid while key detection still runs`() {
        val port = RecordingPort(detection = BpmGridPhase(bpm = 0f, startFrame = 0L))
        val result = Analyzer(port).analyze(FloatArray(0), 48_000)

        assertNull(result.bpm, "a non-positive detection means no estimate")
        assertNull(result.beatGrid, "no grid may be derived from a failed detection")
        assertEquals("8A", result.musicalKey, "key detection still runs when BPM fails")
        assertEquals(0, port.computeCalls, "computeBeatGrid must not be called for a failed detection")
    }
}