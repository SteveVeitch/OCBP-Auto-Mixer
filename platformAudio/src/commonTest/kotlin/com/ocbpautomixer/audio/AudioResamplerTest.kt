package com.ocbpautomixer.audio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AudioResamplerTest {

    @Test
    fun `monoToStereo duplicates each sample into both channels`() {
        val mono = floatArrayOf(0.1f, 0.2f, 0.3f)
        val stereo = AudioResampler.monoToStereo(mono, 3)

        assertEquals(listOf(0.1f, 0.1f, 0.2f, 0.2f, 0.3f, 0.3f), stereo.toList())
    }

    @Test
    fun `resampleStereo is a no-op when rates already match`() {
        val input = floatArrayOf(1f, 2f, 3f, 4f)
        val output = AudioResampler.resampleStereo(input, inputFrames = 2, inputSampleRate = 48_000, outputSampleRate = 48_000)

        assertEquals(input.toList(), output.toList())
    }

    @Test
    fun `resampleStereo upsamples to roughly the expected frame count`() {
        val inputFrames = 1_000
        val input = FloatArray(inputFrames * 2) { 0.5f }

        val output = AudioResampler.resampleStereo(input, inputFrames, inputSampleRate = 44_100, outputSampleRate = 48_000)

        val expectedFrames = (inputFrames * 48_000.0 / 44_100.0).toInt()
        val actualFrames = output.size / 2
        assertTrue(kotlin.math.abs(actualFrames - expectedFrames) <= 1)
    }

    @Test
    fun `resampleStereo downsamples to roughly the expected frame count`() {
        val inputFrames = 1_000
        val input = FloatArray(inputFrames * 2) { 0.5f }

        val output = AudioResampler.resampleStereo(input, inputFrames, inputSampleRate = 48_000, outputSampleRate = 44_100)

        val expectedFrames = (inputFrames * 44_100.0 / 48_000.0).toInt()
        val actualFrames = output.size / 2
        assertTrue(kotlin.math.abs(actualFrames - expectedFrames) <= 1)
    }

    @Test
    fun `resampleStereo of a constant signal stays constant (no clicks introduced)`() {
        val inputFrames = 500
        val input = FloatArray(inputFrames * 2) { 0.25f }

        val output = AudioResampler.resampleStereo(input, inputFrames, inputSampleRate = 44_100, outputSampleRate = 48_000)

        assertTrue(output.all { kotlin.math.abs(it - 0.25f) < 0.0001f })
    }
}
