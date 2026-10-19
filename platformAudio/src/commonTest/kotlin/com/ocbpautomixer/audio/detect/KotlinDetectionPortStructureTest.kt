package com.ocbpautomixer.audio.detect

import com.ocbpautomixer.core.analysis.StructureSignals
import kotlin.test.Test
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Story 6-1 code review: exercises the REAL production wiring (`KotlinDetectionPort` →
 * [StructureDetector]) end to end. Every other structure test injects a fake port, so a regression
 * that made the shipped port's [com.ocbpautomixer.core.analysis.DetectionPort.openStructureCapture]
 * return `null` (silently disabling the entire structure lane) would pass the whole suite green.
 * This is the one test that fails if the concrete kernel is ever unplugged.
 */
class KotlinDetectionPortStructureTest {

    @Test
    fun `the shipped port exposes a structure capture that captures real audio`() {
        val sampleRate = 48_000
        val capture = KotlinDetectionPort().openStructureCapture(sampleRate)
        assertNotNull(capture, "the shipped KotlinDetectionPort must expose a structure capture (Story 6-1)")

        val total = sampleRate * 5
        val samples = FloatArray(total)
        for (beat in 1..9) {
            val start = beat * (sampleRate / 2) + 100
            for (i in 0 until 300) {
                val idx = start + i
                if (idx < total) samples[idx] = 1f
            }
        }

        var offset = 0
        while (offset < samples.size) {
            val n = minOf(4096, samples.size - offset)
            capture.accept(samples.copyOfRange(offset, offset + n), n)
            offset += n
        }

        val signals = capture.finish()
        assertNotEquals(StructureSignals.EMPTY, signals, "a real capture over audio must not be EMPTY")
        assertTrue(signals.sampleRate == sampleRate, "the capture must report the 48 kHz anchor")
        assertTrue(signals.beatPositions.isNotEmpty(), "the concrete kernel must find onsets in a click train")
    }
}
