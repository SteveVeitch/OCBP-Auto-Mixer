package com.ocbpautomixer.audio

import com.ocbpautomixer.core.core.DeckId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Story 2.10, Task 4: unit tests for the two-deck mix path of [DesktopAudioEngine] via the
 * internal [DesktopAudioEngine.mixDeckChunk] seam (same-module test source set friend path) —
 * deterministic, no audio device required (the engine's `start()`/`renderLoop()` need a live
 * [javax.sound.sampled.SourceDataLine], which these tests deliberately never touch).
 */
class DesktopAudioEngineTest {

    private fun pushStereo(engine: DesktopAudioEngine, deckId: DeckId, vararg frameValues: Float) {
        val accepted = engine.pushDecodedFrames(deckId, floatArrayOf(*frameValues), frameValues.size / 2)
        assertEquals(frameValues.size / 2, accepted, "all pushed frames must be accepted into the fresh ring")
    }

    @Test
    fun `no deck engaged - nothing sounds and no underrun is counted`() {
        val engine = DesktopAudioEngine()

        val out = FloatArray(4)
        assertEquals(false, engine.mixDeckChunk(out, 2), "with no deck engaged the mix must report no data")
        assertEquals(0L, engine.underrunCount())
    }

    @Test
    fun `single engaged deck - mix returns its exact frames`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushStereo(engine, DeckId.DECK_1, 1f, -1f, 0.5f, -0.5f)

        val out = FloatArray(4)
        assertTrue(engine.mixDeckChunk(out, 2), "an engaged deck with data must sound")
        assertEquals(listOf(1f, -1f, 0.5f, -0.5f), out.toList())
        assertEquals(0L, engine.underrunCount())
    }

    @Test
    fun `two engaged decks - mix is the sum of both decks' frames, clamped to the valid range`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        engine.useDecodedTrackSource(DeckId.DECK_2)
        pushStereo(engine, DeckId.DECK_1, 0.6f, -0.6f)
        pushStereo(engine, DeckId.DECK_2, 0.6f, 0.6f)

        val out = FloatArray(2)
        assertTrue(engine.mixDeckChunk(out, 1))
        assertEquals(
            listOf(1f, 0f),
            out.toList(),
            "0.6+0.6 must clamp to 1.0; -0.6+0.6 sums to 0.0 (two decks can sum past +/-1.0)",
        )
        assertEquals(0L, engine.underrunCount())
    }

    @Test
    fun `pausing one deck silences only that deck and never drains its ring - resume is lossless`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        engine.useDecodedTrackSource(DeckId.DECK_2)
        pushStereo(engine, DeckId.DECK_1, 0.2f, 0.2f, 0.3f, 0.3f)
        pushStereo(engine, DeckId.DECK_2, 0.5f, 0.5f, 0.5f, 0.5f)

        engine.setDecodedSourcePaused(DeckId.DECK_2, true)
        val out = FloatArray(4)
        assertTrue(engine.mixDeckChunk(out, 2))
        assertEquals(listOf(0.2f, 0.2f, 0.3f, 0.3f), out.toList(), "only the unpaused deck should sound")
        assertEquals(0L, engine.underrunCount(), "a paused deck is deliberate silence, never starvation")

        // Deck 1's frames were consumed by the first mix; deck 2's ring still holds its original
        // two frames, exactly where it left off.
        engine.setDecodedSourcePaused(DeckId.DECK_2, false)
        val out2 = FloatArray(4)
        assertTrue(engine.mixDeckChunk(out2, 2))
        assertEquals(
            listOf(0.5f, 0.5f, 0.5f, 0.5f),
            out2.toList(),
            "resume must continue exactly where playback left off - the paused deck's ring was never drained",
        )
        assertEquals(1L, engine.underrunCount(), "deck 1 read empty during the resumed mix - counted, while deck 2 still sounds")
    }

    @Test
    fun `clearing one deck discards only its ring and re-engaging starts silent`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        engine.useDecodedTrackSource(DeckId.DECK_2)
        pushStereo(engine, DeckId.DECK_1, 0.2f, 0.2f, 0.3f, 0.3f)
        pushStereo(engine, DeckId.DECK_2, 0.5f, 0.5f, 0.5f, 0.5f)

        engine.clearDecodedTrackSource(DeckId.DECK_2)
        val out = FloatArray(4)
        assertTrue(engine.mixDeckChunk(out, 2))
        assertEquals(listOf(0.2f, 0.2f, 0.3f, 0.3f), out.toList(), "the cleared deck must contribute nothing")

        engine.useDecodedTrackSource(DeckId.DECK_2)
        val out2 = FloatArray(4)
        assertTrue(engine.mixDeckChunk(out2, 2))
        assertEquals(
            listOf(0f, 0f, 0f, 0f),
            out2.toList(),
            "a re-engaged cleared deck must never resurrect its old frames",
        )
    }

    @Test
    fun `partial read is silence-filled and counted as one underrun while the clock keeps advancing`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushStereo(engine, DeckId.DECK_1, 0.5f, 0.5f)

        val out = FloatArray(4)
        assertTrue(engine.mixDeckChunk(out, 2))
        assertEquals(
            listOf(0.5f, 0.5f, 0f, 0f),
            out.toList(),
            "the remainder past the partial read must be silence-filled, never held or re-planned (AD-13)",
        )
        assertEquals(1L, engine.underrunCount())
    }

    @Test
    fun `all decks paused - deliberate silence, reported as no data and never counted as an underrun`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushStereo(engine, DeckId.DECK_1, 0.5f, 0.5f)
        engine.setDecodedSourcePaused(DeckId.DECK_1, true)

        val out = FloatArray(4)
        assertEquals(false, engine.mixDeckChunk(out, 2), "all-paused must report no data")
        assertEquals(listOf(0f, 0f, 0f, 0f), out.toList())
        assertEquals(0L, engine.underrunCount(), "all-paused is deliberate silence, never starvation")
    }

    // --- Story 2.13 (Prep D, AD-20): true render-side audible position ---

    @Test
    fun `audiblePositionFrames defaults to 0 for a deck that was never engaged or loaded`() {
        val engine = DesktopAudioEngine()
        assertEquals(0L, engine.audiblePositionFrames(DeckId.DECK_1))
        assertEquals(0L, engine.audiblePositionFrames(DeckId.DECK_2))
    }

    @Test
    fun `audiblePositionFrames advances by exactly the frames read on a full read`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushStereo(engine, DeckId.DECK_1, 0.1f, 0.1f, 0.2f, 0.2f, 0.3f, 0.3f)

        assertEquals(0L, engine.audiblePositionFrames(DeckId.DECK_1), "nothing consumed yet")

        val out = FloatArray(4)
        assertTrue(engine.mixDeckChunk(out, 2))
        assertEquals(2L, engine.audiblePositionFrames(DeckId.DECK_1), "a full 2-frame read must advance by exactly 2")

        val out2 = FloatArray(2)
        assertTrue(engine.mixDeckChunk(out2, 1))
        assertEquals(3L, engine.audiblePositionFrames(DeckId.DECK_1), "cumulative across multiple mix cycles")
    }

    @Test
    fun `a partial read (underrun) advances audiblePositionFrames by only the frames genuinely read`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushStereo(engine, DeckId.DECK_1, 0.5f, 0.5f) // only 1 frame available

        val out = FloatArray(4) // requests 2 frames - the ring only has 1
        assertTrue(engine.mixDeckChunk(out, 2))
        assertEquals(1L, engine.underrunCount())
        assertEquals(
            1L,
            engine.audiblePositionFrames(DeckId.DECK_1),
            "underrun-honest: the missing frame's silence must never count as consumed audio",
        )
    }

    @Test
    fun `a paused deck's audiblePositionFrames does not advance, and resumes advancing from the same value`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushStereo(engine, DeckId.DECK_1, 0.1f, 0.1f, 0.2f, 0.2f, 0.3f, 0.3f, 0.4f, 0.4f)

        val out = FloatArray(4)
        assertTrue(engine.mixDeckChunk(out, 2))
        assertEquals(2L, engine.audiblePositionFrames(DeckId.DECK_1))

        engine.setDecodedSourcePaused(DeckId.DECK_1, true)
        val pausedOut = FloatArray(4)
        assertEquals(false, engine.mixDeckChunk(pausedOut, 2), "a paused deck contributes nothing")
        assertEquals(2L, engine.audiblePositionFrames(DeckId.DECK_1), "paused must freeze the position, not advance it")

        engine.setDecodedSourcePaused(DeckId.DECK_1, false)
        val resumedOut = FloatArray(4)
        assertTrue(engine.mixDeckChunk(resumedOut, 2))
        assertEquals(4L, engine.audiblePositionFrames(DeckId.DECK_1), "resume continues advancing from the same value")
    }

    @Test
    fun `clearDecodedTrackSource resets audiblePositionFrames to 0`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushStereo(engine, DeckId.DECK_1, 0.1f, 0.1f, 0.2f, 0.2f)

        val out = FloatArray(4)
        assertTrue(engine.mixDeckChunk(out, 2))
        assertEquals(2L, engine.audiblePositionFrames(DeckId.DECK_1))

        engine.clearDecodedTrackSource(DeckId.DECK_1)
        assertEquals(0L, engine.audiblePositionFrames(DeckId.DECK_1), "a cleared deck must never carry over a stale position")
    }

    @Test
    fun `two decks mixing simultaneously track their own audiblePositionFrames independently`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        engine.useDecodedTrackSource(DeckId.DECK_2)
        pushStereo(engine, DeckId.DECK_1, 0.1f, 0.1f, 0.2f, 0.2f)
        pushStereo(engine, DeckId.DECK_2, 0.5f, 0.5f) // deck 2 only has 1 frame - will underrun on the 2-frame mix

        val out = FloatArray(4)
        assertTrue(engine.mixDeckChunk(out, 2))

        assertEquals(2L, engine.audiblePositionFrames(DeckId.DECK_1), "deck 1 had a full 2-frame read")
        assertEquals(1L, engine.audiblePositionFrames(DeckId.DECK_2), "deck 2's partial read must not be inflated by deck 1's activity")
    }
}
