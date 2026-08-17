package com.ocbpautomixer.audio

import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Proof-of-concept test for SoundTouch 2.4.1 time-stretch via [DesktopSoundTouchBridge].
 * Verifies that the native library loads, processes audio, and produces measurably
 * different output at different tempo ratios (AC-5).
 */
class SoundTouchPortTest {

    /** Generate a 1 kHz sine wave at 48 kHz stereo, [durationFrames] stereo frames. */
    private fun generateSine(durationFrames: Int): FloatArray {
        val samples = FloatArray(durationFrames * 2) // stereo: L R L R ...
        for (i in 0 until durationFrames) {
            val value = (sin(2.0 * Math.PI * 1000.0 * i / 48000.0) * 0.5).toFloat()
            samples[i * 2] = value     // L
            samples[i * 2 + 1] = value // R
        }
        return samples
    }

    /** Count non-silent stereo frames in a buffer (any sample > threshold). */
    private fun countNonSilentFrames(buffer: FloatArray, count: Int, threshold: Float = 0.001f): Int {
        var n = 0
        var i = 0
        val limit = count * 2
        while (i < limit && i + 1 < buffer.size) {
            if (kotlin.math.abs(buffer[i]) > threshold || kotlin.math.abs(buffer[i + 1]) > threshold) {
                n++
            }
            i += 2
        }
        return n
    }

    @Test
    fun `process at tempo 1_0 produces non-silent output`() {
        val bridge = DesktopSoundTouchBridge()
        try {
            bridge.setTempo(1.0f)
            val inputFrames = 19200 // 400 ms — enough for SoundTouch to fill its window
            val input = generateSine(inputFrames)
            val outputBuf = FloatArray(inputFrames * 2)

            val received = bridge.process(input, inputFrames, outputBuf, outputBuf.size / 2)

            assertTrue(received > 0, "Expected non-zero output frames at tempo=1.0, got $received")
            assertTrue(countNonSilentFrames(outputBuf, received) > 0, "Expected non-silent output at tempo=1.0")
        } finally {
            bridge.close()
        }
    }

    @Test
    fun `process at tempo 0_95 produces more output frames than tempo 1_0`() {
        val inputFrames = 19200 // 400 ms at 48 kHz
        val input = generateSine(inputFrames)

        // Process at tempo=1.0 (identity) — fresh bridge to avoid FIFO residue.
        val bridge1 = DesktopSoundTouchBridge()
        val total1: Int
        try {
            bridge1.setTempo(1.0f)
            val out1 = FloatArray(inputFrames * 2)
            total1 = bridge1.process(input, inputFrames, out1, out1.size / 2)
        } finally {
            bridge1.close()
        }

        // Process at tempo=0.95 (5% slower = more output frames) — fresh bridge.
        val bridge2 = DesktopSoundTouchBridge()
        val total2: Int
        try {
            bridge2.setTempo(0.95f)
            val out2 = FloatArray((inputFrames * 2.2).toInt())
            total2 = bridge2.process(input, inputFrames, out2, out2.size / 2)
        } finally {
            bridge2.close()
        }

        assertTrue(total2 > total1,
            "Expected more output frames at tempo=0.95 ($total2) than at tempo=1.0 ($total1)")
    }

    @Test
    fun `close is idempotent`() {
        val bridge = DesktopSoundTouchBridge()
        bridge.close()
        bridge.close() // should not throw
    }
}
