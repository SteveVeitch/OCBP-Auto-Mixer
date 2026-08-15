package com.ocbpautomixer.core.audio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class AudioMixdownTest {

    @Test
    fun `averages left and right channels into mono`() {
        val stereo = floatArrayOf(1.0f, 0.5f, -1.0f, -0.5f)
        val mono = stereoToMono(stereo, frames = 2)
        assertEquals(0.75f, mono[0])
        assertEquals(-0.75f, mono[1])
    }

    @Test
    fun `zero frames yields an empty array`() {
        val mono = stereoToMono(FloatArray(0), frames = 0)
        assertEquals(0, mono.size)
    }

    @Test
    fun `review - a frames count exceeding the stereo buffer capacity fails fast rather than corrupting memory reads`() {
        val stereo = floatArrayOf(1.0f, 0.5f)
        assertFailsWith<IllegalArgumentException> { stereoToMono(stereo, frames = 5) }
    }

    @Test
    fun `review - a negative frames count fails fast`() {
        val stereo = floatArrayOf(1.0f, 0.5f)
        assertFailsWith<IllegalArgumentException> { stereoToMono(stereo, frames = -1) }
    }
}
