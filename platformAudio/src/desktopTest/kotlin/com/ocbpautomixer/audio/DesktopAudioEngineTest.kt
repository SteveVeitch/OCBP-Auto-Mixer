package com.ocbpautomixer.audio

import com.ocbpautomixer.core.audio.DeckSchedule
import com.ocbpautomixer.core.audio.MixSchedule
import com.ocbpautomixer.core.audio.RenderSnapshot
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

    // --- Story 3.2 (AD-20/AD-14): render-side committed-schedule evaluation ---

    /** Pushes [frameCount] frames of quiet non-zero audio so reads are genuine (never the empty-ring case). */
    private fun pushFrames(engine: DesktopAudioEngine, deckId: DeckId, frameCount: Int) {
        val samples = FloatArray(frameCount * 2) { 0.1f }
        val accepted = engine.pushDecodedFrames(deckId, samples, frameCount)
        assertEquals(frameCount, accepted, "all pushed frames must be accepted into the fresh ring")
    }

    @Test
    fun `committed targets close exactly when the deck's audible position crosses each target frame including mid-chunk`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        engine.publish(
            RenderSnapshot(schedule = MixSchedule(mapOf(DeckId.DECK_1 to DeckSchedule(baseCompletedTargets = 0, barTargetFrames = longArrayOf(3L, 7L, 12L))))),
        )
        pushFrames(engine, DeckId.DECK_1, 24)

        val out = FloatArray(4) // 2 frames per mix cycle
        assertTrue(engine.mixDeckChunk(out, 2)) // audible 2 - not yet at 3
        assertEquals(0, engine.completedScheduleTargets(DeckId.DECK_1))
        assertTrue(engine.mixDeckChunk(out, 2)) // audible 4 - crossed 3 (which sat inside chunk [2..4])
        assertEquals(1, engine.completedScheduleTargets(DeckId.DECK_1))
        assertTrue(engine.mixDeckChunk(out, 2)) // audible 6
        assertEquals(1, engine.completedScheduleTargets(DeckId.DECK_1))
        assertTrue(engine.mixDeckChunk(out, 2)) // audible 8 - crossed 7 MID-CHUNK (inside [6..8])
        assertEquals(2, engine.completedScheduleTargets(DeckId.DECK_1))
        assertTrue(engine.mixDeckChunk(out, 2)) // audible 10
        assertEquals(2, engine.completedScheduleTargets(DeckId.DECK_1))
        assertTrue(engine.mixDeckChunk(out, 2)) // audible 12 - crossed 12 exactly on the boundary
        assertEquals(3, engine.completedScheduleTargets(DeckId.DECK_1))
        assertTrue(engine.mixDeckChunk(out, 2)) // audible 14 - past every target
        assertEquals(3, engine.completedScheduleTargets(DeckId.DECK_1), "no over-count past the last target")
    }

    @Test
    fun `two targets inside one chunk close together in a single mix cycle`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        engine.publish(
            RenderSnapshot(schedule = MixSchedule(mapOf(DeckId.DECK_1 to DeckSchedule(baseCompletedTargets = 0, barTargetFrames = longArrayOf(5L, 6L))))),
        )
        pushFrames(engine, DeckId.DECK_1, 16)

        val out = FloatArray(8) // 4 frames per mix cycle
        assertTrue(engine.mixDeckChunk(out, 4)) // audible 4 - both targets still ahead
        assertEquals(0, engine.completedScheduleTargets(DeckId.DECK_1))
        assertTrue(engine.mixDeckChunk(out, 4)) // audible 8 - both 5 and 6 closed in this one cycle
        assertEquals(2, engine.completedScheduleTargets(DeckId.DECK_1))
    }

    @Test
    fun `a paused deck closes no slots and resumes closing from where it froze`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        engine.publish(
            RenderSnapshot(schedule = MixSchedule(mapOf(DeckId.DECK_1 to DeckSchedule(baseCompletedTargets = 0, barTargetFrames = longArrayOf(3L, 7L))))),
        )
        pushFrames(engine, DeckId.DECK_1, 16)

        engine.setDecodedSourcePaused(DeckId.DECK_1, true)
        val out = FloatArray(8)
        assertEquals(false, engine.mixDeckChunk(out, 4), "paused deck contributes nothing")
        assertEquals(false, engine.mixDeckChunk(out, 4))
        assertEquals(0, engine.completedScheduleTargets(DeckId.DECK_1), "a paused deck's slots cannot close - its position is frozen")

        engine.setDecodedSourcePaused(DeckId.DECK_1, false)
        assertTrue(engine.mixDeckChunk(out, 4)) // audible 4
        assertEquals(1, engine.completedScheduleTargets(DeckId.DECK_1))
        assertTrue(engine.mixDeckChunk(out, 4)) // audible 8
        assertEquals(2, engine.completedScheduleTargets(DeckId.DECK_1))
    }

    @Test
    fun `clearDecodedTrackSource resets completedScheduleTargets to zero`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        engine.publish(
            RenderSnapshot(schedule = MixSchedule(mapOf(DeckId.DECK_1 to DeckSchedule(baseCompletedTargets = 0, barTargetFrames = longArrayOf(3L))))),
        )
        pushFrames(engine, DeckId.DECK_1, 8)

        val out = FloatArray(8)
        assertTrue(engine.mixDeckChunk(out, 4))
        assertEquals(1, engine.completedScheduleTargets(DeckId.DECK_1))

        engine.clearDecodedTrackSource(DeckId.DECK_1)
        assertEquals(0, engine.completedScheduleTargets(DeckId.DECK_1), "a cleared deck must never carry over a stale completion count")
    }

    @Test
    fun `two decks' schedule counters advance independently with no cross-deck leakage`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        engine.useDecodedTrackSource(DeckId.DECK_2)
        engine.publish(
            RenderSnapshot(
                schedule = MixSchedule(
                    mapOf(
                        DeckId.DECK_1 to DeckSchedule(baseCompletedTargets = 0, barTargetFrames = longArrayOf(3L, 7L)),
                        DeckId.DECK_2 to DeckSchedule(baseCompletedTargets = 0, barTargetFrames = longArrayOf(100L)),
                    ),
                ),
            ),
        )
        pushFrames(engine, DeckId.DECK_1, 16)
        // Deck 2 is engaged but deliberately starved of data: it IS evaluated every cycle (it is
        // neither cleared nor paused) yet its audible position never advances toward its target.

        val out = FloatArray(8)
        assertTrue(engine.mixDeckChunk(out, 4)) // deck 1 -> 4, deck 2 starves at 0
        assertTrue(engine.mixDeckChunk(out, 4)) // deck 1 -> 8
        assertEquals(2, engine.completedScheduleTargets(DeckId.DECK_1))
        assertEquals(0, engine.completedScheduleTargets(DeckId.DECK_2), "deck 2's untouched schedule must never close from deck 1's activity")
    }

    @Test
    fun `a republish with a higher baseCompletedTargets keeps indices consistent - no double-count and no skip`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        engine.publish(
            RenderSnapshot(schedule = MixSchedule(mapOf(DeckId.DECK_1 to DeckSchedule(baseCompletedTargets = 0, barTargetFrames = longArrayOf(3L, 7L))))),
        )
        pushFrames(engine, DeckId.DECK_1, 32)

        val out = FloatArray(8)
        assertTrue(engine.mixDeckChunk(out, 4)) // audible 4 - closed 3
        assertEquals(1, engine.completedScheduleTargets(DeckId.DECK_1))

        // Republish: fresh window starting AFTER what already closed. Target 7 appears again (it
        // is still upcoming musically) but base=1 records that one slot was already counted.
        engine.publish(
            RenderSnapshot(schedule = MixSchedule(mapOf(DeckId.DECK_1 to DeckSchedule(baseCompletedTargets = 1, barTargetFrames = longArrayOf(7L, 15L))))),
        )

        assertTrue(engine.mixDeckChunk(out, 4)) // audible 8 - crosses 7 exactly once more
        assertEquals(2, engine.completedScheduleTargets(DeckId.DECK_1), "the re-committed 7 must close once, not twice")
        assertTrue(engine.mixDeckChunk(out, 4)) // audible 12
        assertEquals(2, engine.completedScheduleTargets(DeckId.DECK_1))
        assertTrue(engine.mixDeckChunk(out, 4)) // audible 16 - crosses 15
        assertEquals(3, engine.completedScheduleTargets(DeckId.DECK_1), "no skip: the new window's later target still closes")
    }
}
