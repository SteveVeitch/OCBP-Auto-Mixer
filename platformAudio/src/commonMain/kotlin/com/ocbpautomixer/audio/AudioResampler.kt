package com.ocbpautomixer.audio

/**
 * Pure-numeric audio conversion helpers shared by both platform decode ports (Story 2.3, AD-15).
 * Lives in `platformAudio/commonMain` since neither operation needs a platform API.
 */
object AudioResampler {
    /** Duplicates a mono float buffer into interleaved stereo. */
    fun monoToStereo(mono: FloatArray, frames: Int): FloatArray {
        val out = FloatArray(frames * 2)
        for (i in 0 until frames) {
            out[i * 2] = mono[i]
            out[i * 2 + 1] = mono[i]
        }
        return out
    }

    /**
     * Linear-interpolation resample of interleaved stereo audio from [inputSampleRate] to
     * [outputSampleRate] (AD-15's 48 kHz anchor). Adequate for MVP - not broadcast-quality, but a
     * simple, dependency-free, real-time-safe-adjacent (control/IO-thread only, never called from
     * the audio callback) resampler.
     */
    fun resampleStereo(input: FloatArray, inputFrames: Int, inputSampleRate: Int, outputSampleRate: Int): FloatArray {
        // Review, code review 2026-08-15: a malformed/hostile decoded-audio header could report a
        // non-positive sample rate - guard before it turns `ratio` into Infinity/NaN and produces
        // a negative-size array allocation below.
        if (inputSampleRate <= 0 || outputSampleRate <= 0 || inputFrames <= 0) {
            return FloatArray(0)
        }
        if (inputSampleRate == outputSampleRate) {
            return input.copyOf(inputFrames * 2)
        }
        val ratio = outputSampleRate.toDouble() / inputSampleRate.toDouble()
        val outputFrames = (inputFrames * ratio).toInt().coerceAtLeast(1)
        val output = FloatArray(outputFrames * 2)
        for (i in 0 until outputFrames) {
            val srcPos = i / ratio
            val srcIndex = srcPos.toInt().coerceIn(0, inputFrames - 1)
            val nextIndex = (srcIndex + 1).coerceAtMost(inputFrames - 1)
            val frac = (srcPos - srcIndex).toFloat()
            output[i * 2] = input[srcIndex * 2] * (1 - frac) + input[nextIndex * 2] * frac
            output[i * 2 + 1] = input[srcIndex * 2 + 1] * (1 - frac) + input[nextIndex * 2 + 1] * frac
        }
        return output
    }
}
