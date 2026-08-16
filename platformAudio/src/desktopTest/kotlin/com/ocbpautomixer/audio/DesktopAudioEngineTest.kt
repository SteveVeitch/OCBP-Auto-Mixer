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
}
