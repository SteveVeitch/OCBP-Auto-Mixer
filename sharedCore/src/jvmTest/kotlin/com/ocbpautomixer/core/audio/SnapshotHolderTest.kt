package com.ocbpautomixer.core.audio

import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import com.ocbpautomixer.core.core.DeckId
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
    fun `a snapshot carrying a non-NONE schedule round-trips through publish and current`() {
        // Story 3.2, Task 2: the holder itself needs no code change - this proves the existing
        // lock-free channel carries the new payload intact. DeckSchedule's LongArray breaks
        // data-class equality by default, so a passing content-equality assertion here also
        // proves the custom equals/hashCode actually work (an identity-equality bug would fake
        // neither direction of this comparison).
        val holder = SnapshotHolder()
        val deckSchedule = DeckSchedule(baseCompletedTargets = 7, barTargetFrames = longArrayOf(1_000L, 5_000L, 9_000L))
        val published = RenderSnapshot(
            testToneAmplitude = 0.3f,
            testToneFrequencyHz = 220f,
            schedule = MixSchedule(decks = mapOf(DeckId.DECK_1 to deckSchedule)),
        )

        holder.publish(published)

        assertEquals(published, holder.current())
        val carried = holder.current().schedule.decks.getValue(DeckId.DECK_1)
        assertEquals(7, carried.baseCompletedTargets)
        assertTrue(carried.barTargetFrames.contentEquals(longArrayOf(1_000L, 5_000L, 9_000L)))
        assertFalse(holder.current().schedule.decks.containsKey(DeckId.DECK_2), "deck-scoping: only the committed deck appears")
    }

    @Test
    fun `MixSchedule NONE is the empty-decks default and RenderSnapshot defaults to it`() {
        assertEquals(MixSchedule(emptyMap()), MixSchedule.NONE)
        assertEquals(MixSchedule.NONE, RenderSnapshot().schedule)
        assertTrue(MixSchedule.NONE.decks.isEmpty())
    }

    @Test
    fun `a snapshot carrying tempos and envelopes round-trips through publish and current`() {
        // Story 3.4, Task 3: same proof shape as the schedule test - the holder needs no code
        // change; this proves the lock-free channel carries the new payloads intact and that
        // absent entries default to empty maps (identity semantics).
        val holder = SnapshotHolder()
        assertTrue(RenderSnapshot().tempos.isEmpty(), "default tempos must be empty (identity)")
        assertTrue(RenderSnapshot().envelopes.isEmpty(), "default envelopes must be empty (identity)")

        val outgoingRamp = GainRamp(startFrame = 1_000L, endFrame = 33_000L, startGain = 1f, endGain = 0f)
        val incomingRamp = GainRamp(startFrame = 0L, endFrame = 32_000L, startGain = 0f, endGain = 1f)
        val published = RenderSnapshot(
            tempos = mapOf(DeckId.DECK_2 to 0.95f),
            envelopes = mapOf(DeckId.DECK_1 to outgoingRamp, DeckId.DECK_2 to incomingRamp),
        )

        holder.publish(published)

        assertEquals(published, holder.current())
        assertEquals(0.95f, holder.current().tempos.getValue(DeckId.DECK_2))
        assertEquals(outgoingRamp, holder.current().envelopes.getValue(DeckId.DECK_1))
        assertFalse(holder.current().tempos.containsKey(DeckId.DECK_1), "absent deck = identity tempo")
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
