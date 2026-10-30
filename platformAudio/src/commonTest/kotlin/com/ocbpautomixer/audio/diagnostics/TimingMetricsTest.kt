package com.ocbpautomixer.audio.diagnostics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TimingMetricsTest {
    private val reference = LongArray(65) { (it * 48_000L * 60 + 88) / 176 + 7_123 }
    @Test fun absoluteShiftIsNotFittedAway() {
        val score = TimingMetrics.score(reference, reference.map { it + 1_440 }.toLongArray())
        assertEquals(30.0, score.firstErrorMs)
        assertEquals(0.0, score.driftMs)
        assertFalse(score.meetsTarget)
    }
    @Test fun accumulatedDriftFailsEvenWithCorrectFirstBeat() {
        val score = TimingMetrics.score(reference, reference.mapIndexed { i, f -> f + i * 12 }.toLongArray())
        assertEquals(16.0, score.driftMs)
        assertFalse(score.meetsTarget)
    }
    @Test fun cleanSignalPasses() { assertTrue(TimingMetrics.score(reference, reference).meetsTarget) }
    @Test fun invalidSignalsNeverPass() {
        for (score in listOf(TimingMetrics.score(reference, longArrayOf()),
            TimingMetrics.score(reference, reference, ambiguous = true),
            TimingMetrics.score(reference, reference, clipped = true),
            TimingMetrics.score(reference, reference, truncated = true))) {
            assertFalse(score.valid)
            assertFalse(score.meetsTarget)
        }
    }
    @Test fun boundedStorageRetainsFirstConsumptionAndReportsOverflow() {
        val capture = BoundedPcmCapture(2)
        capture.consumed(1, 100, 0, 0)
        capture.consumed(1, 200, 0, 2)
        capture.consumed(1, 300, 2, 2)
        capture.append(floatArrayOf(.1f, .2f, 2f, -2f, .3f, .4f), 3, 200, true)
        assertEquals(200, capture.firstConsumptionMaster[1])
        assertEquals(1, capture.overflowFrames)
        assertEquals(1f, capture.samples[2])
        assertEquals(-1f, capture.samples[3])
    }
}
