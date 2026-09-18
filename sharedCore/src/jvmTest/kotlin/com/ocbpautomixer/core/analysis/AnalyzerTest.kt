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
        // Story 5-3: the recording port also produces a fixed overview so its calls are countable.
        var waveformCalls = 0
            private set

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

        override fun computeWaveformOverview(samples: FloatArray, sampleRate: Int): FloatArray {
            waveformCalls++
            return floatArrayOf(0.25f, 0.5f, 1f, 0.5f)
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

    @Test
    fun `Story 5_3 - the overview comes from the SAME single lane and is surfaced as a structural list`() {
        val port = RecordingPort()
        val result = Analyzer(port).analyze(FloatArray(0), 48_000)

        assertEquals(1, port.waveformCalls, "exactly one waveform call per analyze - still a single lane, no second decode")
        assertEquals(listOf(0.25f, 0.5f, 1f, 0.5f), result.waveformOverview, "the port's array is forwarded as a List for structural equality")
    }

    @Test
    fun `Story 5_3 - a port without the waveform method yields a null overview (default) - same contract everywhere`() {
        // A contract-style port that predates the waveform method: it never overrides it, so the
        // interface default (null) applies and Analyzer reports "no overview" — never a decode.
        val port = object : DetectionPort {
            override fun detectBpm(samples: FloatArray, sampleRate: Int, minBpm: Double, maxBpm: Double): Float = 128f
            override fun detectKey(samples: FloatArray, sampleRate: Int): String? = "8A"
            override fun computeBeatGrid(bpm: Float, sampleRate: Int, startFrame: Long): BeatGrid =
                BeatGrid.fromBpm(bpm, sampleRate, startFrame)
        }
        assertNull(Analyzer(port).analyze(FloatArray(0), 48_000).waveformOverview, "null overview from a non-waveform port — never a decode")
    }
}