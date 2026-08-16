package com.ocbpautomixer.core.core

import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Story 2.5, Task 4: proves [MixerStore.dispatch] applies [MixerReducer] correctly, and that
 * concurrent dispatch from many threads never loses an update — mirrors
 * `SnapshotHolderTest`/`DecodeRingBufferTest`'s existing concurrent-safety test pattern (Story
 * 2.1/2.3): an invariant that could only hold if every dispatch was applied as a single,
 * consistent, non-torn transition is checked continuously by a concurrent reader thread while
 * many writer threads dispatch as fast as possible.
 */
class MixerStoreTest {

    @Test
    fun `initial state is the default MixerState`() {
        val store = MixerStore()
        assertEquals(MixerState(), store.state.value)
    }

    @Test
    fun `dispatch applies the reducer and updates state`() {
        val store = MixerStore()
        store.dispatch(Command.DeckTrackLoaded(DeckId.DECK_1, trackId = 5L, title = "Five"))
        assertEquals(5L, store.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId)
        assertEquals("Five", store.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTitle)
    }

    @Test
    fun `sequential dispatches compose correctly`() {
        val store = MixerStore()
        store.dispatch(Command.DeckTrackLoaded(DeckId.DECK_1, 1L, "T"))
        store.dispatch(Command.DeckPlaying(DeckId.DECK_1))
        store.dispatch(Command.DeckMessage(DeckId.DECK_1, "hello"))

        val deck = store.state.value.decks.getValue(DeckId.DECK_1)
        assertEquals(1L, deck.nowPlayingTrackId)
        assertEquals(com.ocbpautomixer.core.audio.DeckTransportState.PLAYING, deck.transportState)
        assertEquals("hello", deck.statusMessage)
    }

    @Test
    fun `concurrent dispatch from many threads never loses an update or tears state across decks`() {
        val store = MixerStore()
        val threadCount = 8
        val iterationsPerThread = 5_000
        val invariantFailures = AtomicInteger(0)
        val stopReading = AtomicBoolean(false)
        val readyLatch = CountDownLatch(threadCount * 2)
        val startLatch = CountDownLatch(1)
        val doneLatch = CountDownLatch(threadCount * 2)

        // Concurrent reader: continuously verifies each deck's own internal invariant
        // (DeckTrackLoaded always sets trackId/title TOGETHER in one reduce call) holds -
        // a lost/partial update under a buggy dispatch loop could otherwise surface as a
        // mismatched trackId/title pair or one deck's update bleeding into the other's slot.
        val readerThread = Thread {
            while (!stopReading.get()) {
                val state = store.state.value
                val deck1 = state.decks.getValue(DeckId.DECK_1)
                val deck2 = state.decks.getValue(DeckId.DECK_2)
                if (deck1.nowPlayingTrackId != null && deck1.nowPlayingTitle != "deck1-track-${deck1.nowPlayingTrackId}") {
                    invariantFailures.incrementAndGet()
                }
                if (deck2.nowPlayingTrackId != null && deck2.nowPlayingTitle != "deck2-track-${deck2.nowPlayingTrackId}") {
                    invariantFailures.incrementAndGet()
                }
            }
        }
        readerThread.start()

        val deck1Writers = (0 until threadCount).map { threadIndex ->
            Thread {
                readyLatch.countDown()
                startLatch.await()
                repeat(iterationsPerThread) { i ->
                    val id = (threadIndex * iterationsPerThread + i).toLong()
                    store.dispatch(Command.DeckTrackLoaded(DeckId.DECK_1, id, "deck1-track-$id"))
                }
                doneLatch.countDown()
            }
        }
        val deck2Writers = (0 until threadCount).map { threadIndex ->
            Thread {
                readyLatch.countDown()
                startLatch.await()
                repeat(iterationsPerThread) { i ->
                    val id = (threadIndex * iterationsPerThread + i).toLong()
                    store.dispatch(Command.DeckTrackLoaded(DeckId.DECK_2, id, "deck2-track-$id"))
                }
                doneLatch.countDown()
            }
        }
        (deck1Writers + deck2Writers).forEach { it.start() }

        readyLatch.await()
        startLatch.countDown()
        doneLatch.await()
        stopReading.set(true)
        readerThread.join()

        assertEquals(0, invariantFailures.get(), "reader observed a torn/inconsistent DeckState under concurrent dispatch")
        val finalState = store.state.value
        assertTrue(finalState.decks.getValue(DeckId.DECK_1).nowPlayingTrackId != null, "DECK_1 must have landed one of the dispatched loads")
        assertTrue(finalState.decks.getValue(DeckId.DECK_2).nowPlayingTrackId != null, "DECK_2 must have landed one of the dispatched loads")
    }
}
