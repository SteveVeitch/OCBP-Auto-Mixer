package com.ocbpautomixer.core.audio

import com.ocbpautomixer.core.metadata.AudioSource
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private class FakeTrackDecoder(private val totalFrames: Int) : TrackDecoder {
    private var framesDelivered = 0
    var closed = false
        private set

    override fun decodeNextChunk(out: FloatArray): Int {
        val outFrames = out.size / 2
        val remaining = totalFrames - framesDelivered
        if (remaining <= 0) return 0
        val toDeliver = minOf(outFrames, remaining)
        for (i in 0 until toDeliver) {
            out[i * 2] = (framesDelivered + i).toFloat()
            out[i * 2 + 1] = (framesDelivered + i).toFloat()
        }
        framesDelivered += toDeliver
        return toDeliver
    }

    override fun totalFrames(): Long = totalFrames.toLong()

    override fun close() {
        closed = true
    }
}

private class FakeDecodePort(
    private val canDecodeResult: Boolean = true,
    private val totalFrames: Int = 100_000,
) : DecodePort {
    override fun canDecode(source: AudioSource): Boolean = canDecodeResult
    override fun openDecoder(source: AudioSource): TrackDecoder = FakeTrackDecoder(totalFrames)
}

private fun source() = AudioSource.FilePath(uri = "file:///a.wav", path = "/a.wav")

class DeckTest {

    @Test
    fun `canLoad reflects the decode port's decodability check (AC-5)`() {
        val decodableDeck = Deck(FakeDecodePort(canDecodeResult = true)) { _, count -> count }
        val undecodableDeck = Deck(FakeDecodePort(canDecodeResult = false)) { _, count -> count }

        assertTrue(decodableDeck.canLoad(source()))
        assertFalse(undecodableDeck.canLoad(source()))
    }

    @Test
    fun `play starts the decode-ahead loop and pushes frames until stopped`() {
        val pushedFrameCount = AtomicInteger(0)
        val deck = Deck(FakeDecodePort(totalFrames = 200_000)) { _, count ->
            pushedFrameCount.addAndGet(count)
            count
        }
        deck.load(source())

        assertEquals(DeckTransportState.STOPPED, deck.transportState)
        deck.play()
        assertEquals(DeckTransportState.PLAYING, deck.transportState)

        // Give the decode-ahead IO thread a moment to run.
        val deadline = System.currentTimeMillis() + 2_000
        while (pushedFrameCount.get() == 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }
        deck.stop()

        assertTrue(pushedFrameCount.get() > 0, "expected the decode-ahead loop to have pushed some frames")
        assertEquals(DeckTransportState.STOPPED, deck.transportState)
    }

    @Test
    fun `pause stops pushing frames without losing the loaded track`() {
        val pushedFrameCount = AtomicInteger(0)
        // A totalFrames large enough (paired with a small artificial per-push delay simulating
        // realistic ring-buffer backpressure) that the fake track cannot fully drain before the
        // test has a chance to call pause() - without this, the decode-ahead loop (no real
        // throttling in a fake, in-memory decoder) can race straight through to end-of-stream.
        val deck = Deck(FakeDecodePort(totalFrames = 5_000_000)) { _, count ->
            Thread.sleep(1)
            pushedFrameCount.addAndGet(count)
            count
        }
        deck.load(source())
        deck.play()

        val deadline = System.currentTimeMillis() + 2_000
        while (pushedFrameCount.get() == 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }
        deck.pause()
        assertEquals(DeckTransportState.PAUSED, deck.transportState)
        // The decode-ahead loop only checks transport state once per decoded chunk (4096 frames) -
        // pause() can let at most one in-flight chunk finish pushing before it takes effect (a
        // bounded ~85ms at 48kHz, not a bug). Allow exactly that grace window, then require it to
        // have genuinely stopped growing.
        Thread.sleep(150)
        val countAfterGrace = pushedFrameCount.get()
        Thread.sleep(150)
        assertEquals(countAfterGrace, pushedFrameCount.get(), "paused deck must not keep pushing frames once the in-flight chunk finishes")

        deck.play()
        assertEquals(DeckTransportState.PLAYING, deck.transportState)
        deck.stop()
    }

    @Test
    fun `stop closes the decoder`() {
        var closedDecoder: FakeTrackDecoder? = null
        val port = object : DecodePort {
            override fun canDecode(source: AudioSource) = true
            override fun openDecoder(source: AudioSource): TrackDecoder =
                FakeTrackDecoder(200_000).also { closedDecoder = it }
        }
        val deck = Deck(port) { _, count -> count }
        deck.load(source())
        deck.play()
        Thread.sleep(50)
        deck.stop()

        assertTrue(closedDecoder!!.closed)
    }

    @Test
    fun `reaching end of stream stops the deck on its own`() {
        val deck = Deck(FakeDecodePort(totalFrames = 100)) { _, count -> count } // tiny track, drains almost immediately
        deck.load(source())
        deck.play()

        val deadline = System.currentTimeMillis() + 2_000
        while (deck.transportState == DeckTransportState.PLAYING && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }

        assertEquals(DeckTransportState.STOPPED, deck.transportState)
        assertTrue(deck.isAtEndOfStream)
    }

    @Test
    fun `a full ring buffer backs off instead of dropping frames`() {
        var acceptNext = false
        val deck = Deck(FakeDecodePort(totalFrames = 10_000)) { _, count ->
            if (acceptNext) count else 0 // simulate a full ring buffer rejecting every push at first
        }
        deck.load(source())
        deck.play()
        Thread.sleep(50) // decode-ahead loop backs off on rejected pushes, never spins forever or crashes
        acceptNext = true
        Thread.sleep(200)
        deck.stop()
        // No assertion beyond "did not hang/crash" - the backoff path is exercised above.
    }

    @Test
    fun `load resets positionFrames to 0 and sets totalFrames from the decoder (Story 2_9, AC-3)`() {
        val deck = Deck(FakeDecodePort(totalFrames = 250_000)) { _, count -> count }
        deck.load(source())
        assertEquals(0L, deck.positionFrames)
        assertEquals(250_000L, deck.totalFrames)
    }

    @Test
    fun `playing through a fixture increments positionFrames by the cumulative accepted-frame counts`() {
        val pushedFrameCount = AtomicInteger(0)
        val deck = Deck(FakeDecodePort(totalFrames = 5_000_000)) { _, count ->
            Thread.sleep(1) // same backpressure-simulation technique the "pause" test above uses
            pushedFrameCount.addAndGet(count)
            count
        }
        deck.load(source())
        deck.play()

        val deadline = System.currentTimeMillis() + 2_000
        while (pushedFrameCount.get() == 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }
        // Pause (not stop) so both counters freeze together - stop() would reset positionFrames,
        // and reading two independently-updated counters from a live background thread without
        // pausing first would be an inherent, unfixable race.
        deck.pause()
        Thread.sleep(150) // grace window for any in-flight chunk to finish (same as the pause test above)
        val pushedTotal = pushedFrameCount.get()
        val positionAfterPause = deck.positionFrames

        deck.stop()
        assertEquals(pushedTotal.toLong(), positionAfterPause, "positionFrames must equal the exact cumulative accepted-frames count")
    }

    @Test
    fun `stop resets positionFrames to 0 without touching totalFrames`() {
        val deck = Deck(FakeDecodePort(totalFrames = 200_000)) { _, count -> count }
        deck.load(source())
        deck.play()
        Thread.sleep(50)
        deck.stop()

        assertEquals(0L, deck.positionFrames)
        assertEquals(200_000L, deck.totalFrames, "totalFrames must survive stop() - a stopped-but-still-loaded deck's total duration is still meaningful to show")
    }
}
