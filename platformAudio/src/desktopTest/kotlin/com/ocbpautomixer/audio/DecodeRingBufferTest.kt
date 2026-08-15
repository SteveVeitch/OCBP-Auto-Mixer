package com.ocbpautomixer.audio

import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DecodeRingBufferTest {

    @Test
    fun `write then read round-trips the exact frames`() {
        val ring = DecodeRingBuffer(capacityFrames = 16)
        val written = floatArrayOf(1f, 2f, 3f, 4f) // 2 stereo frames
        assertEquals(2, ring.tryWrite(written, 2))

        val out = FloatArray(4)
        assertEquals(2, ring.tryRead(out, 2))
        assertEquals(listOf(1f, 2f, 3f, 4f), out.toList())
    }

    @Test
    fun `a read requesting more than available returns only what is queued - never blocks`() {
        val ring = DecodeRingBuffer(capacityFrames = 16)
        ring.tryWrite(floatArrayOf(1f, 1f), 1)

        val out = FloatArray(20)
        val framesRead = ring.tryRead(out, 10)

        assertEquals(1, framesRead, "a partial/empty ring must return fewer frames than requested, never block or throw")
    }

    @Test
    fun `reading an empty ring returns zero`() {
        val ring = DecodeRingBuffer(capacityFrames = 16)
        val out = FloatArray(4)
        assertEquals(0, ring.tryRead(out, 2))
    }

    @Test
    fun `write never overflows capacity - excess is rejected, not overwritten`() {
        val ring = DecodeRingBuffer(capacityFrames = 4)
        val frames = FloatArray(20) { it.toFloat() } // 10 stereo frames, capacity is only 4-1=3 writable
        val accepted = ring.tryWrite(frames, 10)

        assertTrue(accepted < 10, "capacity-4 ring must reject frames beyond its capacity, never silently overwrite")
        assertTrue(accepted in 1..3)
    }

    @Test
    fun `clear discards queued frames`() {
        val ring = DecodeRingBuffer(capacityFrames = 16)
        ring.tryWrite(floatArrayOf(1f, 1f, 2f, 2f), 2)
        ring.clear()

        val out = FloatArray(4)
        assertEquals(0, ring.tryRead(out, 2))
    }

    @Test
    fun `concurrent single-writer single-reader never loses or corrupts frames`() {
        val ring = DecodeRingBuffer(capacityFrames = 256)
        val totalFrames = 50_000
        val readerFailures = AtomicInteger(0)
        val startLatch = CountDownLatch(1)
        val doneLatch = CountDownLatch(2)

        val writer = Thread {
            startLatch.await()
            var written = 0
            val chunk = FloatArray(2) // 1 frame per write, to maximize interleaving during the stress test
            while (written < totalFrames) {
                chunk[0] = written.toFloat()
                chunk[1] = written.toFloat()
                if (ring.tryWrite(chunk, 1) == 1) written++
            }
            doneLatch.countDown()
        }
        val reader = Thread {
            startLatch.await()
            var readCount = 0
            var expected = 0f
            val out = FloatArray(2)
            while (readCount < totalFrames) {
                if (ring.tryRead(out, 1) == 1) {
                    if (out[0] != expected || out[1] != expected) {
                        readerFailures.incrementAndGet()
                    }
                    expected += 1f
                    readCount++
                }
            }
            doneLatch.countDown()
        }
        writer.start()
        reader.start()
        startLatch.countDown()
        doneLatch.await()

        assertEquals(0, readerFailures.get(), "reader observed out-of-order/corrupted frames under concurrent access")
    }
}
