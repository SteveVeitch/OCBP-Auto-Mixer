package com.ocbpautomixer.core.audio

import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SnapshotHolderTest {

    @Test
    fun `initial snapshot is the default value when none provided`() {
        val holder = SnapshotHolder()
        assertEquals(RenderSnapshot(), holder.current())
    }

    @Test
    fun `initial snapshot honors the constructor argument`() {
        val seed = RenderSnapshot(testToneAmplitude = 0.2f, testToneFrequencyHz = 440f)
        val holder = SnapshotHolder(seed)
        assertEquals(seed, holder.current())
    }

    @Test
    fun `publish then current round-trips the exact value`() {
        val holder = SnapshotHolder()
        val published = RenderSnapshot(testToneAmplitude = 0.5f, testToneFrequencyHz = 261.63f)

        holder.publish(published)

        assertEquals(published, holder.current())
    }

    @Test
    fun `later publish overwrites an earlier one`() {
        val holder = SnapshotHolder()

        holder.publish(RenderSnapshot(testToneAmplitude = 0.1f, testToneFrequencyHz = 100f))
        holder.publish(RenderSnapshot(testToneAmplitude = 0.9f, testToneFrequencyHz = 900f))

        assertEquals(RenderSnapshot(testToneAmplitude = 0.9f, testToneFrequencyHz = 900f), holder.current())
    }

    @Test
    fun `concurrent publish never yields a torn or null read`() {
        val holder = SnapshotHolder()
        val threadCount = 8
        val iterationsPerThread = 5_000
        val readerFailures = AtomicInteger(0)
        val stopReading = AtomicBoolean(false)
        val readyLatch = CountDownLatch(threadCount)
        val startLatch = CountDownLatch(1)
        val doneLatch = CountDownLatch(threadCount)

        // Reader thread: continuously reads and verifies the value is always one of
        // the well-formed, fully-constructed RenderSnapshot instances a writer
        // published - AtomicReference guarantees no torn read is even possible, but
        // this proves the API contract end-to-end under real concurrent access.
        val readerThread = Thread {
            while (!stopReading.get()) {
                val snapshot = holder.current()
                // A torn/partial construction would surface as amplitude/frequency
                // not matching any published pair; validate the invariant that
                // amplitude always equals frequency / 1000 (the writers' invariant
                // below), which would only hold if the read is a single consistent
                // instance, never a partially-applied mutation.
                if (snapshot.testToneAmplitude != snapshot.testToneFrequencyHz / 1000f) {
                    readerFailures.incrementAndGet()
                }
            }
        }
        readerThread.start()

        val writers = (0 until threadCount).map { threadIndex ->
            Thread {
                readyLatch.countDown()
                startLatch.await()
                repeat(iterationsPerThread) { i ->
                    val freq = (threadIndex * iterationsPerThread + i).toFloat()
                    holder.publish(RenderSnapshot(testToneAmplitude = freq / 1000f, testToneFrequencyHz = freq))
                }
                doneLatch.countDown()
            }
        }
        writers.forEach { it.start() }

        readyLatch.await()
        startLatch.countDown()
        doneLatch.await()
        stopReading.set(true)
        readerThread.join()

        assertEquals(0, readerFailures.get(), "reader observed a torn/inconsistent snapshot under concurrent publish")
        assertFalse(holder.current().testToneFrequencyHz.isNaN())
        assertTrue(holder.current().testToneFrequencyHz >= 0f)
    }
}
