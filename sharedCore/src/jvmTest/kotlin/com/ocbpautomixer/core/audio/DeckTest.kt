package com.ocbpautomixer.core.audio

import com.ocbpautomixer.core.metadata.AudioSource
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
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

    /** Story 5.1: a real (not no-op) fake — repositions [framesDelivered] so seek tests can
     *  assert the next [decodeNextChunk] actually resumes from the sought position. */
    override fun seekTo(outputFrame: Long) {
        framesDelivered = outputFrame.toInt().coerceIn(0, totalFrames)
    }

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

/**
 * Story 2.12 (Prep C): a [DecodePort] whose [openDecoder] blocks on [releaseLatch] until the test
 * releases it — simulates a stuck `MediaCodec.configure()`/`.start()` (or an unbounded JLayer
 * resync) deterministically, without a real multi-second sleep.
 */
private class HangingDecodePort(
    private val releaseLatch: CountDownLatch,
    private val totalFrames: Int = 1_000,
) : DecodePort {
    override fun canDecode(source: AudioSource): Boolean = true
    override fun openDecoder(source: AudioSource): TrackDecoder {
        releaseLatch.await()
        return FakeTrackDecoder(totalFrames)
    }
}

/**
 * Story 2.12 (Prep C): dispatches by [AudioSource] identity — [hangingSource] blocks on
 * [releaseLatch] exactly like [HangingDecodePort]; any other source opens immediately with
 * [fastTotalFrames]. Lets a single [Deck] instance be driven through "load a hanging source, then
 * immediately load a different, fast one" without needing to swap the deck's [DecodePort].
 */
private class SwitchableDecodePort(
    private val hangingSource: AudioSource,
    private val releaseLatch: CountDownLatch,
    private val fastTotalFrames: Int = 250_000,
) : DecodePort {
    override fun canDecode(source: AudioSource): Boolean = true
    override fun openDecoder(source: AudioSource): TrackDecoder {
        if (source == hangingSource) {
            releaseLatch.await()
            return FakeTrackDecoder(1_000)
        }
        return FakeTrackDecoder(fastTotalFrames)
    }
}

class DeckTest {

    @Test
    fun `canLoad reflects the decode port's decodability check (AC-5)`() {
        val decodableDeck = Deck(FakeDecodePort(canDecodeResult = true)) { _, count -> count }
        val undecodableDeck = Deck(FakeDecodePort(canDecodeResult = false)) { _, count -> count }

        assertTrue(decodableDeck.canLoad(source()))
        assertFalse(undecodableDeck.canLoad(source()))
    }

    @Test
    fun `decode-ahead runs at MIN_PRIORITY so it never time-slices the real-time writer (sprint-change 2026-09-09)`() {
        val deck = Deck(FakeDecodePort(totalFrames = 200_000)) { _, count -> count }
        deck.load(source())
        deck.play()
        val ioThread = deck.ioThread
        deck.stop()

        assertNotNull(ioThread, "play() must have created the decode-ahead thread")
        assertEquals(
            Thread.MIN_PRIORITY,
            ioThread.priority,
            "decode-ahead must never compete at normal priority with the real-time writer",
        )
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
    fun `a primed deck fills the decode ring while HELD and play reuses the running thread (Story 3_12 HELD state)`() {
        val pushedFrameCount = AtomicInteger(0)
        // Thread.sleep(1) per push = backpressure, so the fake (no real ring) can't race the
        // whole file to EOS before the test calls play() (same technique as the pause test above).
        val deck = Deck(FakeDecodePort(totalFrames = 5_000_000)) { _, count ->
            Thread.sleep(1)
            pushedFrameCount.addAndGet(count)
            count
        }
        deck.load(source())
        deck.prime()
        val expectedThread = deck.ioThread
        // Story 3.12 (Decision A): the held deck moves to HELD (deferred start) - a real, reported
        // state, not the pre-3.12 STOPPED+primed-flag shim - but its decode-ahead thread must be
        // running and filling the ring (pre-decode ahead of the mix), not idling.
        assertEquals(DeckTransportState.HELD, deck.transportState, "a primed deck must report HELD")
        assertNotNull(expectedThread, "prime() must start the decode-ahead thread")
        val deadline = System.currentTimeMillis() + 2_000
        while (pushedFrameCount.get() == 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }
        assertTrue(pushedFrameCount.get() > 0, "a primed deck must push decoded frames into the ring while held")
        // sprint-change 2026-09-09 (deck-hold pre-decode): the prefill must NOT advance the
        // projectable position - the incoming deck reads 0:00 while held so the mix never
        // appears out of phase by the ~2-3s prefill when it actually starts.
        assertEquals(0L, deck.positionFrames, "a primed deck must keep its position at 0:00 while held")

        // play() on a HELD deck must not start a second thread — it reuses the running one.
        deck.play()
        assertEquals(DeckTransportState.PLAYING, deck.transportState)
        assertFalse(deck.ioThread !== expectedThread, "play() on a HELD deck must reuse the running decode-ahead thread")
        deck.stop()
    }

    @Test
    fun `stop clears the HELD state so a held deck stops filling the ring`() {
        val pushedFrameCount = AtomicInteger(0)
        val deck = Deck(FakeDecodePort(totalFrames = 5_000_000)) { _, count ->
            Thread.sleep(1)
            pushedFrameCount.addAndGet(count)
            count
        }
        deck.load(source())
        deck.prime()
        val deadline = System.currentTimeMillis() + 500
        while (pushedFrameCount.get() == 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }
        assertTrue(pushedFrameCount.get() > 0)
        deck.stop()
        assertEquals(DeckTransportState.STOPPED, deck.transportState)
        val afterStop = pushedFrameCount.get()
        Thread.sleep(150)
        assertEquals(afterStop, pushedFrameCount.get(), "a stopped (un-primed) deck must not keep filling the ring")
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

    @Test
    fun `load never blocks longer than loadTimeoutMs even when openDecoder hangs (Story 2_12, AC-1)`() {
        // Held open past the timeout on purpose - never released until after this test's own
        // assertions, so load() has no way to succeed within loadTimeoutMs.
        val releaseLatch = CountDownLatch(1)
        val deck = Deck(HangingDecodePort(releaseLatch, totalFrames = 42_000), loadTimeoutMs = 50L) { _, count -> count }

        val start = System.currentTimeMillis()
        deck.load(source())
        val elapsed = System.currentTimeMillis() - start

        // Review, code review 2026-08-16: a lower bound too, not just an upper one - ties the
        // observed wait to the injected loadTimeoutMs itself (a small margin under 50ms for timer
        // granularity), so a bug substituting some other hardcoded bound in the loose old
        // (elapsed < 1_000) range would now fail this test.
        assertTrue(elapsed in 40L..750L, "load() must return close to loadTimeoutMs (50ms), took ${elapsed}ms")
        assertEquals("This file can't be played on this device.", deck.lastError)
        assertEquals(-1L, deck.totalFrames)
        // The deck must not be usable while the open is still hung - no decoder was assigned.
        deck.play()
        assertEquals(DeckTransportState.STOPPED, deck.transportState, "play() must be a no-op with no decoder assigned")

        // Review, code review 2026-08-16: release and actually assert the late-arrival outcome
        // instead of only describing it in a comment. Nothing has superseded this generation (no
        // further load()/stop() happened), so per the class KDoc's "only stale if superseded"
        // contract, the late success IS adopted - and it must also clear the timeout's lastError
        // (the "late success clears a stale error" fix, same review).
        releaseLatch.countDown()
        val deadline = System.currentTimeMillis() + 2_000
        while (deck.totalFrames == -1L && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }
        assertEquals(42_000L, deck.totalFrames, "the late, unsuperseded success must still be adopted")
        assertNull(deck.lastError, "a late success must clear the earlier timeout's error message")
    }

    @Test
    fun `an explicit stop() after a timeout also supersedes the late-arriving attempt (Story 2_12, AC-3)`() {
        val releaseLatch = CountDownLatch(1)
        val deck = Deck(HangingDecodePort(releaseLatch, totalFrames = 99_000), loadTimeoutMs = 50L) { _, count -> count }

        deck.load(source())
        assertEquals("This file can't be played on this device.", deck.lastError)

        // A bare stop() - no follow-up load() - must also supersede the still-in-flight attempt.
        deck.stop()

        releaseLatch.countDown()
        Thread.sleep(150) // generous grace window for the background thread to run its (discarded) completion

        assertEquals(-1L, deck.totalFrames, "a stopped deck must never be resurrected by a late-arriving open")
        deck.play()
        assertEquals(DeckTransportState.STOPPED, deck.transportState, "no decoder may have been adopted after an explicit stop()")
    }

    @Test
    fun `a timed-out load's late-arriving success never clobbers a subsequent different load (Story 2_12, AC-3)`() {
        val releaseLatch = CountDownLatch(1)
        val slowSource = AudioSource.FilePath(uri = "file:///slow.wav", path = "/slow.wav")
        val fastSource = AudioSource.FilePath(uri = "file:///fast.wav", path = "/fast.wav")
        val port = SwitchableDecodePort(hangingSource = slowSource, releaseLatch = releaseLatch, fastTotalFrames = 250_000)
        val deck = Deck(port, loadTimeoutMs = 50L) { _, count -> count }

        deck.load(slowSource)
        assertEquals("This file can't be played on this device.", deck.lastError)
        assertEquals(-1L, deck.totalFrames)

        // Supersedes the still-in-flight slow attempt - load()'s own stop() bumps the generation
        // before this second attempt even starts.
        deck.load(fastSource)
        assertEquals(250_000L, deck.totalFrames, "the second, fast load must land normally")
        assertNull(deck.lastError, "the fast load must clear the previous error")

        // Let the stale slow attempt finish in the background - it must NOT clobber the fast
        // load's state, since its generation no longer matches.
        releaseLatch.countDown()
        Thread.sleep(150) // generous grace window for the background thread to run its (discarded) completion

        assertEquals(250_000L, deck.totalFrames, "a late-arriving stale open must never overwrite a subsequent load's totalFrames")
        deck.play()
        assertEquals(DeckTransportState.PLAYING, deck.transportState, "the fast load's decoder must still be the one in effect")
        deck.stop()
    }

    @Test
    fun `seekTo repositions the decoder and resumes playback when the deck was playing (Story 5_1)`() {
        val pushedFrameCount = AtomicInteger(0)
        // Thread.sleep(1) per push = backpressure, so the fake can't race to EOS between play()
        // and seekTo() below (same technique as the primed-deck test above).
        val deck = Deck(FakeDecodePort(totalFrames = 500_000)) { _, count ->
            Thread.sleep(1)
            pushedFrameCount.addAndGet(count)
            count
        }
        deck.load(source())
        deck.play()
        var seekResetCalled = false

        deck.seekTo(100_000L) { seekResetCalled = true }

        assertTrue(seekResetCalled, "seekTo must call the seekReset callback to flush the ring/audible position")
        assertEquals(100_000L, deck.positionFrames, "positionFrames must reflect the sought target immediately")
        assertEquals(DeckTransportState.PLAYING, deck.transportState, "a playing deck must still be playing after seek")

        // The decode-ahead thread must have resumed and be pushing frames again (from the new
        // decoder position, per FakeTrackDecoder.seekTo's `framesDelivered` reposition).
        val before = pushedFrameCount.get()
        val deadline = System.currentTimeMillis() + 2_000
        while (pushedFrameCount.get() == before && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }
        assertTrue(pushedFrameCount.get() > before, "decode-ahead must resume pushing frames after a seek on a playing deck")
        deck.stop()
    }

    @Test
    fun `seekTo stays paused when the deck was paused (Story 5_1)`() {
        // Thread.sleep(1) per push = backpressure, so the fake (no real ring/EOS-avoidance) can't
        // race through the whole 500_000-frame file before pause() lands (same technique as the
        // primed-deck test above).
        val deck = Deck(FakeDecodePort(totalFrames = 500_000)) { _, count ->
            Thread.sleep(1)
            count
        }
        deck.load(source())
        deck.play()
        Thread.sleep(20)
        deck.pause()
        assertEquals(DeckTransportState.PAUSED, deck.transportState)

        deck.seekTo(50_000L) {}

        assertEquals(50_000L, deck.positionFrames)
        assertEquals(DeckTransportState.PAUSED, deck.transportState, "a paused deck must remain paused after seek")
        deck.stop()
    }

    @Test
    fun `seekTo is a no-op when nothing is loaded (Story 5_1)`() {
        val deck = Deck(FakeDecodePort(totalFrames = 500_000)) { _, count -> count }
        var seekResetCalled = false

        deck.seekTo(1_000L) { seekResetCalled = true }

        assertFalse(seekResetCalled, "seekTo must not touch the render side when no decoder is loaded")
        assertEquals(0L, deck.positionFrames)
    }

    @Test
    fun `seekTo clamps the target to totalFrames minus one (Story 5_1)`() {
        val deck = Deck(FakeDecodePort(totalFrames = 1_000)) { _, count -> count }
        deck.load(source())

        deck.seekTo(50_000L) {}

        assertEquals(999L, deck.positionFrames, "an out-of-bounds target must clamp to the last valid frame")
        deck.stop()
    }
}
