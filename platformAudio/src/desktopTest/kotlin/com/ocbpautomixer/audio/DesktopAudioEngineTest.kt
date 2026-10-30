package com.ocbpautomixer.audio

import com.ocbpautomixer.core.audio.BiquadCoefficients
import com.ocbpautomixer.core.audio.BiquadState
import com.ocbpautomixer.core.audio.DeckEqCoefficients
import com.ocbpautomixer.core.audio.DeckSchedule
import com.ocbpautomixer.core.audio.EqCurve
import com.ocbpautomixer.core.audio.GainRamp
import com.ocbpautomixer.core.audio.JogBend
import com.ocbpautomixer.core.audio.MixSchedule
import com.ocbpautomixer.core.audio.RenderSnapshot
import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.EqState
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Story 2.10, Task 4: unit tests for the two-deck mix path of [DesktopAudioEngine] via the
 * internal [DesktopAudioEngine.mixDeckChunk] seam (same-module test source set friend path) —
 * deterministic, no audio device required (the engine's `start()`/`renderLoop()` need a live
 * [javax.sound.sampled.SourceDataLine], which these tests deliberately never touch).
 */
class DesktopAudioEngineTest {

    /** Story 2.19: matches the engine's own private `SAMPLE_RATE` constant (48 kHz, AD-15) — used
     *  only to compute expected [com.ocbpautomixer.core.audio.BiquadCoefficients] in tests. */
    private val SAMPLE_RATE_FOR_TEST = 48_000

    private fun assertFloatEquals(expected: Float, actual: Float, tolerance: Float = 1e-4f) {
        assertTrue(abs(expected - actual) <= tolerance, "expected $expected but was $actual (tolerance $tolerance)")
    }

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

    @Test
    fun `spec track-tap-loads-stopped - a loaded source-engaged paused deck with an empty ring counts no underrun and never advances its position`() {
        // load-stopped (spec: track-tap-loads-stopped, 2026-10-15): onTrackTap sets the deck's
        // pause state BEFORE engaging the decoded source and before any frames are pushed
        // (pause-before-engage, the production ordering — review patch 2026-10-15 mirrors it here).
        // The render writer gates only on (usingDecodedTrackSource, decodedSourcePaused) and has no
        // transport knowledge, so the mandatory pause is what stops an EMPTY ring from counting an
        // underrun every chunk (the documented held-candidate bug, sprint-change-proposal-2026-09-09.md).
        val engine = DesktopAudioEngine()
        engine.setDecodedSourcePaused(DeckId.DECK_1, true)
        engine.useDecodedTrackSource(DeckId.DECK_1) // engaged, paused, ring EMPTY — no frames pushed

        repeat(20) {
            val out = FloatArray(8)
            assertEquals(false, engine.mixDeckChunk(out, 4), "a loaded-paused deck with no data must report no data")
            assertEquals(listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f), out.toList())
        }
        assertEquals(0L, engine.underrunCount(), "a paused, empty-ring deck must never count a starving underrun")
        assertEquals(0L, engine.audiblePositionFrames(DeckId.DECK_1), "a paused deck must never advance its audible position")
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

    // --- Story 3.4, Task 4: live SoundTouch wiring + per-deck gain envelope ---

    /**
     * Deterministic SoundTouch fake: emits `floor(cumulativeInput * outputRatio)` total frames
     * across calls (fractional carry accumulates), copying input samples through unchanged so
     * tests assert FRAME-COUNT behavior (advancement ratios), never content. Can be told to emit
     * nothing (FIFO-priming simulation) and records close() for lifecycle assertions.
     */
    private class FakeSoundTouchPort(var outputRatio: Double = 1.0) : SoundTouchPort {
        var appliedTempo: Float = Float.NaN
            private set
        var closed = false
            private set
        var emitEnabled = true
        var processCalls = 0
            private set
        private var carry = 0.0

        override fun setTempo(tempo: Float) {
            appliedTempo = tempo
        }

        override fun setPitch(pitch: Float) {}

        override fun process(input: FloatArray, inputFrames: Int, output: FloatArray, outputFrames: Int): Int {
            processCalls++
            if (!emitEnabled) return 0
            carry += inputFrames * outputRatio
            val emit = minOf(kotlin.math.floor(carry).toInt(), outputFrames)
            carry -= emit
            for (i in 0 until emit * 2) output[i] = input[i]
            return emit
        }

        override fun close() {
            closed = true
        }
    }

    private fun engineWithFake(
        fake: FakeSoundTouchPort,
        nanoTime: () -> Long = System::nanoTime,
    ): DesktopAudioEngine =
        DesktopAudioEngine(soundTouchFactory = { fake }, nanoTime = nanoTime)

    @Test
    fun `identity or absent tempo bypasses the stretcher entirely - advancement stays exactly 1-to-1`() {
        val fake = FakeSoundTouchPort()
        val engine = engineWithFake(fake)
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushFrames(engine, DeckId.DECK_1, 16)

        val out = FloatArray(4)
        assertTrue(engine.mixDeckChunk(out, 2))
        assertTrue(engine.mixDeckChunk(out, 2))

        assertEquals(4L, engine.audiblePositionFrames(DeckId.DECK_1), "no tempo committed: identity bypass")
        assertEquals(Float.NaN, fake.appliedTempo, "the factory-provided port must never be created or touched")

        engine.clearDecodedTrackSource(DeckId.DECK_1)
        assertEquals(Float.NaN, fake.appliedTempo, "clear must not spin up a processor retroactively")
        assertEquals(0L, engine.audiblePositionFrames(DeckId.DECK_1), "clear resets the bypassed deck like any other")
    }

    @Test
    fun `a committed non-identity tempo engages the producer - pre-stretched chunks sustain full output indefinitely`() {
        val fake = FakeSoundTouchPort(outputRatio = 0.5) // tempo 2.0 consumes input twice as fast as it produces
        val engine = engineWithFake(fake)
        engine.useDecodedTrackSource(DeckId.DECK_1)
        engine.publish(RenderSnapshot(tempos = mapOf(DeckId.DECK_1 to 2f)))
        pushFrames(engine, DeckId.DECK_1, 4800)
        engine.yieldDecodeRingForTest(DeckId.DECK_1)

        // The producer threads pre-stretch the decode-ahead into the post-stretch ring BEFORE the
        // writer drains it - step until the ring holds everything a 100x8-frame run needs.
        while (engine.postStretchRingFramesForTest(DeckId.DECK_1) < 800) {
            assertTrue(engine.stretchProducerPass(), "engaged deck with decode data must have work to do")
        }

        repeat(100) { assertTrue(engine.mixDeckChunk(FloatArray(16), 8)) }

        assertEquals(800L, engine.audiblePositionFrames(DeckId.DECK_1), "every chunk fully produced - 100 x 8 output frames")
        assertEquals(2f, fake.appliedTempo, "the committed snapshot tempo must reach setTempo (on the producer)")
        assertEquals(0L, engine.underrunCount(), "the ring kept up throughout; no starvation")
        assertTrue(
            engine.postStretchRingFramesForTest(DeckId.DECK_1) <= 4800,
            "the post-stretch ring stays bounded - the producer never over-produces past the decode-ahead",
        )
    }

    // --- Story 5.14: mid-stream tempo-change pacing re-base ---

    /** Drives [DesktopAudioEngine.stretchProducerStep] to steady state (backlog ~0) at the current
     *  fake clock, draining nothing: emissions stay under the post-stretch ring capacity for the
     *  budgets these tests use, so the space gate never interferes. */
    private fun paceToSteadyState(engine: DesktopAudioEngine, deckId: DeckId) {
        while (engine.stretchProducerStep(deckId)) {
            // consume what real time has made owed; stops when `allowed <= 0`
        }
    }

    @Test
    fun `a mid-stream tempo change while engaged re-bases pacing - a slower target does not stall the producer`() {
        // Story 5.14 regression: a committed tempo change while ALREADY engaged must not re-price
        // the whole pre-change elapsed budget at the new target. Sub-unity (slower) used to stall
        // the producer: `owed` at the new rate could never catch the already-consumed frames, so it
        // emitted silence while the frame clock kept advancing.
        val fake = FakeSoundTouchPort(outputRatio = 1.0)
        var now = 0L
        val engine = engineWithFake(fake, nanoTime = { now })
        engine.useDecodedTrackSource(DeckId.DECK_1)
        engine.yieldDecodeRingForTest(DeckId.DECK_1)
        pushFrames(engine, DeckId.DECK_1, 60_000)

        // Engage at t=0 with an exact-binary 1.5x rate (exact pacing arithmetic).
        engine.publish(RenderSnapshot(tempos = mapOf(DeckId.DECK_1 to 1.5f)))

        // 0.5s of real time elapses; pace to steady state:
        // owed = 0.5 x 48000 x 1.5 + 4800 = 40800 frames consumed.
        now = 500_000_000L
        paceToSteadyState(engine, DeckId.DECK_1)
        assertEquals(60_000 - 40_800, engine.decodeRingFramesForTest(DeckId.DECK_1), "steady at the 1.5x budget")

        // Mid-stream change to a slower target at the SAME instant - previously the clock was not
        // re-based, so the deck stalled until the stale anchor caught up.
        engine.publish(RenderSnapshot(tempos = mapOf(DeckId.DECK_1 to 0.5f)))

        // 100ms later the re-based producer must resume at the new rate (0.1 x 48000 x 0.5 = 2400).
        now += 100_000_000L
        assertTrue(engine.stretchProducerStep(DeckId.DECK_1), "the producer keeps pace after a slower mid-stream change")
        assertEquals(
            60_000 - 40_800 - 2_400,
            engine.decodeRingFramesForTest(DeckId.DECK_1),
            "consumption resumes at the new rate after a slower mid-stream change",
        )
    }

    @Test
    fun `a mid-stream tempo change while engaged re-bases pacing - a faster target does not burst the decode-ahead`() {
        // Story 5.14 regression: the mirror case. Without a re-base, a faster mid-stream change
        // re-priced the whole pre-change elapsed budget at the new target and let the producer
        // swallow a full 2400-frame chunk the instant the tempo changed, bursting the decode-ahead.
        val fake = FakeSoundTouchPort(outputRatio = 1.0)
        var now = 0L
        val engine = engineWithFake(fake, nanoTime = { now })
        engine.useDecodedTrackSource(DeckId.DECK_1)
        engine.yieldDecodeRingForTest(DeckId.DECK_1)
        pushFrames(engine, DeckId.DECK_1, 60_000)

        engine.publish(RenderSnapshot(tempos = mapOf(DeckId.DECK_1 to 1.5f)))
        now = 500_000_000L
        paceToSteadyState(engine, DeckId.DECK_1)
        assertEquals(60_000 - 40_800, engine.decodeRingFramesForTest(DeckId.DECK_1), "steady at the 1.5x budget")

        // Mid-stream change to a FASTER target at the SAME instant: no real time has passed, so
        // nothing is owed - the producer must not consume yet.
        engine.publish(RenderSnapshot(tempos = mapOf(DeckId.DECK_1 to 2.0f)))
        assertFalse(engine.stretchProducerStep(DeckId.DECK_1), "no real time elapsed after the change: nothing owed, no burst")
        assertEquals(
            60_000 - 40_800,
            engine.decodeRingFramesForTest(DeckId.DECK_1),
            "the decode-ahead is not burst on a faster mid-stream change",
        )

        // 10ms later it consumes exactly the new rate's worth (0.01 x 48000 x 2.0 = 960 frames).
        now += 10_000_000L
        assertTrue(engine.stretchProducerStep(DeckId.DECK_1))
        assertEquals(
            60_000 - 40_800 - 960,
            engine.decodeRingFramesForTest(DeckId.DECK_1),
            "resumes at the new rate with no residual burst",
        )
    }

    @Test
    fun `a committed tempo inside the identity epsilon bypasses the stretcher`() {
        val fake = FakeSoundTouchPort(outputRatio = 1.0)
        val engine = engineWithFake(fake)
        engine.useDecodedTrackSource(DeckId.DECK_1)
        engine.publish(RenderSnapshot(tempos = mapOf(DeckId.DECK_1 to 0.9995f))) // |delta| < 1e-3
        pushFrames(engine, DeckId.DECK_1, 16)

        engine.mixDeckChunk(FloatArray(4), 2)

        assertEquals(Float.NaN, fake.appliedTempo, "a ~unity tempo must not spin up a native processor")
        assertEquals(2L, engine.audiblePositionFrames(DeckId.DECK_1), "bypass keeps exact 1:1 advancement")
    }

    @Test
    fun `a producer that returns nothing yet (FIFO priming) is silence - no underrun and a frozen position`() {
        val fake = FakeSoundTouchPort(outputRatio = 1.0).apply { emitEnabled = false }
        val engine = engineWithFake(fake)
        engine.useDecodedTrackSource(DeckId.DECK_1)
        // Decode-ahead keeps supplying input while the FIFO primes; the producer consumes it but
        // emits nothing.
        pushFrames(engine, DeckId.DECK_1, 4800)
        engine.publish(RenderSnapshot(tempos = mapOf(DeckId.DECK_1 to 1.05f)))
        engine.yieldDecodeRingForTest(DeckId.DECK_1)
        assertTrue(engine.stretchProducerPass(), "the producer must consume input while priming")

        val out = FloatArray(4)
        assertTrue(engine.mixDeckChunk(out, 2))
        assertEquals(listOf(0f, 0f, 0f, 0f), out.toList(), "no stretcher output yet: genuine silence")
        assertEquals(0L, engine.underrunCount(), "input flowed to the FIFO - an empty OUTPUT is priming latency, not starvation")
        assertEquals(0L, engine.audiblePositionFrames(DeckId.DECK_1), "no output frames means no position advance")

        fake.emitEnabled = true
        assertTrue(engine.stretchProducerPass(), "the producer now emits into the post-stretch ring")
        assertTrue(engine.mixDeckChunk(out, 2))
        assertEquals(2L, engine.audiblePositionFrames(DeckId.DECK_1), "output flows once primed")
    }

    @Test
    fun `clearDecodedTrackSource closes and resets the deck's stretcher`() {
        val fake = FakeSoundTouchPort(outputRatio = 1.0)
        val engine = engineWithFake(fake)
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushFrames(engine, DeckId.DECK_1, 16)
        engine.publish(RenderSnapshot(tempos = mapOf(DeckId.DECK_1 to 1.05f)))
        engine.mixDeckChunk(FloatArray(4), 2)

        engine.clearDecodedTrackSource(DeckId.DECK_1)

        assertTrue(fake.closed, "clear must release the native-backed port")
        assertEquals(0L, engine.audiblePositionFrames(DeckId.DECK_1))
    }

    @Test
    fun `an envelope scales only its own deck before the sum`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        engine.useDecodedTrackSource(DeckId.DECK_2)
        pushStereo(engine, DeckId.DECK_1, 0.5f, 0.5f, 0.5f, 0.5f)
        pushStereo(engine, DeckId.DECK_2, 0.2f, 0.2f, 0.2f, 0.2f)
        // Ramp over positions [0..4): frame 0 -> 0.0, frame 1 -> 0.25.
        engine.publish(
            RenderSnapshot(envelopes = mapOf(DeckId.DECK_1 to GainRamp(startFrame = 0L, endFrame = 4L, startGain = 0f, endGain = 1f))),
        )

        val out = FloatArray(4)
        assertTrue(engine.mixDeckChunk(out, 2))
        assertEquals(
            listOf(0.2f, 0.2f, 0.2f + 0.5f * 0.25f, 0.2f + 0.5f * 0.25f),
            out.toList(),
            "deck 1 is attenuated by the ramp evaluated at each frame's own audible position; deck 2 is untouched",
        )
    }

    @Test
    fun `an envelope holds its endGain after the ramp end and its startGain before the start`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushStereo(engine, DeckId.DECK_1, 0.4f, 0.4f, 0.4f, 0.4f, 0.4f, 0.4f)
        // Fade OUT over [1..3): gain holds startGain at startFrame, falls linearly to endGain
        // just before endFrame, and holds endGain from endFrame onward:
        // pos<1 -> startGain (= identity for a fade-out, Story 3.10), pos1 -> 1f,
        // pos2 -> 0.5f, pos>=3 -> 0f held.
        engine.publish(
            RenderSnapshot(envelopes = mapOf(DeckId.DECK_1 to GainRamp(startFrame = 1L, endFrame = 3L, startGain = 1f, endGain = 0f))),
        )

        val out = FloatArray(6)
        assertTrue(engine.mixDeckChunk(out, 3))
        assertEquals(
            listOf(0.4f, 0.4f, 0.4f * 1f, 0.4f * 1f, 0.4f * 0.5f, 0.4f * 0.5f),
            out.toList(),
            "before start: hold startGain (= identity); ramp start: full gain; mid-ramp: linear",
        )
        assertTrue(engine.mixDeckChunk(out, 3))
        assertEquals(
            listOf(0f, 0f, 0f, 0f, 0f, 0f),
            out.toList(),
            "past the end: HOLD endGain - the outgoing deck stays silent until stopped",
        )
    }

    @Test
    fun `a phase-rolled fade-in is silent through its pre-roll - Story 3_10 AC-4`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        // Fade-IN ramp shifted to start at frame 3 (incoming deck started a preRoll of 3 frames
        // before the boundary): positions 0-2 must be SILENT (hold startGain 0), not identity.
        // Push 6 full frames (12 samples) so frames 3-5 actually have source PCM to evaluate.
        pushStereo(engine, DeckId.DECK_1, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f)
        engine.publish(
            RenderSnapshot(envelopes = mapOf(DeckId.DECK_1 to GainRamp(startFrame = 3L, endFrame = 7L, startGain = 0f, endGain = 1f))),
        )

        val out = FloatArray(6)
        assertTrue(engine.mixDeckChunk(out, 3))
        assertEquals(
            listOf(0f, 0f, 0f, 0f, 0f, 0f),
            out.toList(),
            "pre-roll positions 0..2 hold startGain 0 (the ramp's startFrame is 3)",
        )
        // Second chunk mixes the NEXT three frames (positions 3,4,5): gain 0 at the ramp head,
        // then 0.25, then 0.5 — 0.5 (stereo) * gain per frame.
        assertTrue(engine.mixDeckChunk(out, 3))
        assertEquals(
            listOf(0f, 0f, 0.5f * 0.25f, 0.5f * 0.25f, 0.5f * 0.5f, 0.5f * 0.5f),
            out.toList(),
            "positions 3..5 ramp linearly from the head toward parity across the window",
        )
    }

    @Test
    fun `an absent envelope entry leaves the deck at identity gain`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushStereo(engine, DeckId.DECK_1, 0.7f, 0.7f)
        engine.publish(
            RenderSnapshot(envelopes = mapOf(DeckId.DECK_2 to GainRamp(startFrame = 0L, endFrame = 4L, startGain = 0f, endGain = 1f))),
        )

        val out = FloatArray(2)
        assertTrue(engine.mixDeckChunk(out, 1))
        assertEquals(listOf(0.7f, 0.7f), out.toList())
    }

    @Test
    fun `envelope evaluation rides the post-stretch output timeline`() {
        val fake = FakeSoundTouchPort(outputRatio = 0.5)
        val engine = engineWithFake(fake)
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushFrames(engine, DeckId.DECK_1, 32)
        engine.publish(
            RenderSnapshot(
                tempos = mapOf(DeckId.DECK_1 to 2f),
                envelopes = mapOf(DeckId.DECK_1 to GainRamp(startFrame = 0L, endFrame = 4L, startGain = 0f, endGain = 1f)),
            ),
        )
        engine.yieldDecodeRingForTest(DeckId.DECK_1)
        // The producer consumes all 32 inputs (a first pass up to 2400) and emits 16 pre-stretched
        // frames into the ring; the writer then drains two per chunk. Outputs land at positions
        // 0..15, and each later chunk drains the next two from the ring - so the envelope keeps
        // counting OUTPUT frames across freshly-produced and ring-fed chunks alike.
        assertTrue(engine.stretchProducerPass())

        val out1 = FloatArray(4)
        assertTrue(engine.mixDeckChunk(out1, 2))
        assertEquals(
            listOf(0f, 0f, 0.25f * 0.1f, 0.25f * 0.1f),
            out1.toList(),
            "positions 0 (gain 0) and 1 (gain 1/4) in one ring-fed chunk",
        )
        val out2 = FloatArray(4)
        assertTrue(engine.mixDeckChunk(out2, 2))
        assertEquals(
            listOf(0.5f * 0.1f, 0.5f * 0.1f, 0.75f * 0.1f, 0.75f * 0.1f),
            out2.toList(),
            "ring-drained frames sit at positions 2 and 3 - the envelope counts OUTPUT frames",
        )
        val out3 = FloatArray(4)
        assertTrue(engine.mixDeckChunk(out3, 2))
        assertEquals(
            listOf(0.1f, 0.1f, 0.1f, 0.1f),
            out3.toList(),
            "positions 4+ hold the end gain: stretch consumption and envelope position advance together",
        )
    }

    // --- Story 2.18: crossfader gain (per-deck, pre-sum) + master volume (post-sum, pre-sink) ---

    @Test
    fun `a crossfader gain applies even with no active transition envelope`() {
        // The critical regression-fix proof (Story 2.18 Dev Notes): the pre-existing per-deck
        // gain loop only ran when an envelope was active. Hard left/right crossfader with NO
        // envelopes published must still silence Deck 1 and pass Deck 2 through untouched.
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        engine.useDecodedTrackSource(DeckId.DECK_2)
        pushStereo(engine, DeckId.DECK_1, 0.5f, 0.5f)
        pushStereo(engine, DeckId.DECK_2, 0.4f, 0.4f)
        engine.publish(RenderSnapshot(crossfaderGains = mapOf(DeckId.DECK_1 to 0f, DeckId.DECK_2 to 1f)))

        val out = FloatArray(2)
        assertTrue(engine.mixDeckChunk(out, 1))
        assertEquals(listOf(0.4f, 0.4f), out.toList(), "Deck 1 silenced, Deck 2 passes through at full gain")
    }

    @Test
    fun `a crossfader gain composes multiplicatively with an active transition envelope`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushStereo(engine, DeckId.DECK_1, 0.8f, 0.8f)
        // A flat 0.5 envelope at frame 0 (startGain == endGain == 0.5, t=0 -> 0.5) combined with a
        // 0.25 crossfader gain - the observed gain must be their PRODUCT (0.125), never either alone.
        engine.publish(
            RenderSnapshot(
                envelopes = mapOf(DeckId.DECK_1 to GainRamp(startFrame = 0L, endFrame = 10L, startGain = 0.5f, endGain = 0.5f)),
                crossfaderGains = mapOf(DeckId.DECK_1 to 0.25f),
            ),
        )

        val out = FloatArray(2)
        assertTrue(engine.mixDeckChunk(out, 1))
        assertEquals(
            listOf(0.8f * 0.5f * 0.25f, 0.8f * 0.5f * 0.25f),
            out.toList(),
            "combined gain is the product of the envelope gain and the crossfader gain, not either alone",
        )
    }

    @Test
    fun `an absent crossfaderGains entry defaults to identity gain`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushStereo(engine, DeckId.DECK_1, 0.6f, 0.6f)
        engine.publish(RenderSnapshot(crossfaderGains = mapOf(DeckId.DECK_2 to 0f)))

        val out = FloatArray(2)
        assertTrue(engine.mixDeckChunk(out, 1))
        assertEquals(listOf(0.6f, 0.6f), out.toList(), "Deck 1 has no crossfaderGains entry - identity gain, untouched")
    }

    @Test
    fun `applyMasterVolume scales every sample by the given gain`() {
        val engine = DesktopAudioEngine()
        val stereo = floatArrayOf(0.8f, -0.8f, 0.4f, -0.4f)

        engine.applyMasterVolume(stereo, numFrames = 2, masterVolume = 0.5f)

        assertEquals(listOf(0.4f, -0.4f, 0.2f, -0.2f), stereo.toList())
    }

    @Test
    fun `applyMasterVolume at the default unity gain leaves samples unchanged - Story 2-18 AC-6 zero regression`() {
        val engine = DesktopAudioEngine()
        val stereo = floatArrayOf(0.8f, -0.8f, 0.4f, -0.4f)
        val original = stereo.toList()

        engine.applyMasterVolume(stereo, numFrames = 2, masterVolume = RenderSnapshot().masterVolume)

        assertEquals(original, stereo.toList())
    }

    @Test
    fun `applyMasterVolume clamps an out-of-range value defensively`() {
        val engine = DesktopAudioEngine()
        val stereo = floatArrayOf(1f, 1f)

        engine.applyMasterVolume(stereo, numFrames = 1, masterVolume = 5f)

        assertEquals(listOf(1f, 1f), stereo.toList(), "masterVolume > 1 must clamp to 1 (attenuation-only, no boost)")
    }

    // --- Story 2.19: real per-deck 3-band EQ (AD-2 chain order: stretch -> EQ -> gain) ---

    @Test
    fun `flat EQ (identity coefficients) leaves output unchanged - Story 2-19 AC-3 zero regression`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushStereo(engine, DeckId.DECK_1, 0.5f, -0.5f, 0.25f, -0.25f)
        engine.publish(RenderSnapshot(eqCoefficients = mapOf(DeckId.DECK_1 to DeckEqCoefficients.IDENTITY)))

        val out = FloatArray(4)
        assertTrue(engine.mixDeckChunk(out, 2))
        assertEquals(listOf(0.5f, -0.5f, 0.25f, -0.25f), out.toList())
    }

    @Test
    fun `a deck absent from eqCoefficients defaults to flat identity EQ`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushStereo(engine, DeckId.DECK_1, 0.6f, 0.6f)
        // No eqCoefficients entry published at all - a bare RenderSnapshot().

        val out = FloatArray(2)
        assertTrue(engine.mixDeckChunk(out, 1))
        assertEquals(listOf(0.6f, 0.6f), out.toList())
    }

    @Test
    fun `EQ is applied per-deck, before the mixer sum - one deck's EQ never affects the other's signal`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        engine.useDecodedTrackSource(DeckId.DECK_2)
        pushStereo(engine, DeckId.DECK_1, 0.5f, 0.5f)
        pushStereo(engine, DeckId.DECK_2, 0.3f, 0.3f)
        val boostedBass = EqCurve.coefficientsFor(EqState(bass = 1f, mid = 0.5f, treble = 0.5f), SAMPLE_RATE_FOR_TEST)
        engine.publish(RenderSnapshot(eqCoefficients = mapOf(DeckId.DECK_1 to boostedBass)))

        val out = FloatArray(2)
        assertTrue(engine.mixDeckChunk(out, 1))

        // Review patch (Story 2.19, BH-2): measure deck 1's EQ'd contribution ALONE in an
        // isolation engine (same 0.5f input, same boosted coefficients, fresh filter memory),
        // then assert the combined mix is that contribution + deck 2's CONSTANT 0.3f,
        // component-wise. The old `out[0] != 0.5f + 0.3f` assert passed whenever deck 1 changed
        // at all, and could NOT distinguish a deck 2 leak from a deck 1 change.
        val engineDeck1Only = DesktopAudioEngine()
        engineDeck1Only.useDecodedTrackSource(DeckId.DECK_1)
        pushStereo(engineDeck1Only, DeckId.DECK_1, 0.5f, 0.5f)
        engineDeck1Only.publish(RenderSnapshot(eqCoefficients = mapOf(DeckId.DECK_1 to boostedBass)))
        val deck1Eqd = FloatArray(2)
        assertTrue(engineDeck1Only.mixDeckChunk(deck1Eqd, 1))

        assertTrue(deck1Eqd[0] != 0.5f && deck1Eqd[1] != 0.5f, "sanity: the +12dB bass shelf must actually move deck 1's 0.5f input")
        assertEquals(
            listOf(deck1Eqd[0] + 0.3f, deck1Eqd[1] + 0.3f),
            out.toList(),
            "deck 2's in-mix contribution must be BIT-EXACTLY 0.3f - any EQ leak or boost into deck 2 would break this component sum",
        )
    }

    @Test
    fun `a non-finite band coefficient fails closed to identity EQ - never poisons the filter - Story 2-19 ECH-1`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushStereo(engine, DeckId.DECK_1, 0.5f, -0.5f)
        // A rogue publish with a NaN'd bass band (the RenderSnapshot path the Android instrumented
        // test exercises, mirrored here device-free). coerceIn-style clamps are NaN-transparent and
        // the sink clamp passes NaN through, so without the applyEqBand guard this NaN b0 would
        // multiply into y1/y2 and poison the whole deck until the next track load.
        val poisonedBass = BiquadCoefficients(Float.NaN, Float.NaN, Float.NaN, Float.NaN, Float.NaN)
        engine.publish(
            RenderSnapshot(
                eqCoefficients = mapOf(
                    DeckId.DECK_1 to DeckEqCoefficients(
                        bass = poisonedBass,
                        mid = BiquadCoefficients.IDENTITY,
                        treble = BiquadCoefficients.IDENTITY,
                    ),
                ),
            ),
        )

        val out = FloatArray(2)
        assertTrue(engine.mixDeckChunk(out, 1))

        assertEquals(
            listOf(0.5f, -0.5f),
            out.toList(),
            "a non-finite band must fail closed to that band's identity - output must equal input, not NaN",
        )

        // And the filter memory must survive the poisoned chunk cleanly (identity never writes
        // NaN), so the deck stays usable on the next chunk.
        pushStereo(engine, DeckId.DECK_1, 0.5f, -0.5f)
        val out2 = FloatArray(2)
        assertTrue(engine.mixDeckChunk(out2, 1))
        assertEquals(listOf(0.5f, -0.5f), out2.toList())
    }

    @Test
    fun `EQ runs before the transition envelope and crossfader gain, not after - Story 2-19 AC-2`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushStereo(engine, DeckId.DECK_1, 0.5f, 0.5f)
        val boostedTreble = EqCurve.coefficientsFor(EqState(bass = 0.5f, mid = 0.5f, treble = 1f), SAMPLE_RATE_FOR_TEST)
        engine.publish(
            RenderSnapshot(
                eqCoefficients = mapOf(DeckId.DECK_1 to boostedTreble),
                crossfaderGains = mapOf(DeckId.DECK_1 to 0.5f),
            ),
        )

        val out = FloatArray(2)
        assertTrue(engine.mixDeckChunk(out, 1))

        // Compute the expected value the same way the engine must: EQ first (via a fresh,
        // independent BiquadState pair mirroring the engine's own per-channel processing), THEN
        // the 0.5 crossfader gain - proving the actual order, not just that EQ ran at all.
        val expectedLeft = BiquadState().process(boostedTreble.bass, 0.5f)
            .let { BiquadState().process(boostedTreble.mid, it) }
            .let { BiquadState().process(boostedTreble.treble, it) } * 0.5f
        assertFloatEquals(expectedLeft, out[0], tolerance = 1e-4f)
    }

    @Test
    fun `clearDecodedTrackSource resets a deck's EQ filter memory to zero - Story 2-19 AC-6`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        val boostedBass = EqCurve.coefficientsFor(EqState(bass = 1f, mid = 0.5f, treble = 0.5f), SAMPLE_RATE_FOR_TEST)
        engine.publish(RenderSnapshot(eqCoefficients = mapOf(DeckId.DECK_1 to boostedBass)))
        pushStereo(engine, DeckId.DECK_1, 0.8f, 0.8f, 0.8f, 0.8f, 0.8f, 0.8f)
        val warm = FloatArray(6)
        assertTrue(engine.mixDeckChunk(warm, 3), "drive some non-zero filter history into the deck first")

        engine.clearDecodedTrackSource(DeckId.DECK_1)
        engine.useDecodedTrackSource(DeckId.DECK_1)
        // Re-publish (clear does not revoke the coefficients themselves - only history resets).
        engine.publish(RenderSnapshot(eqCoefficients = mapOf(DeckId.DECK_1 to boostedBass)))
        pushStereo(engine, DeckId.DECK_1, 0.8f, 0.8f)
        val fresh = FloatArray(2)
        assertTrue(engine.mixDeckChunk(fresh, 1))

        // A never-used deck fed the exact same first sample, through the exact same coefficients,
        // must match bit-for-bit if history really reset to zero (a stale, non-reset filter would
        // instead show the SECOND-sample-onward response, not the fresh first-sample response).
        val neverUsed = DesktopAudioEngine()
        neverUsed.useDecodedTrackSource(DeckId.DECK_1)
        neverUsed.publish(RenderSnapshot(eqCoefficients = mapOf(DeckId.DECK_1 to boostedBass)))
        pushStereo(neverUsed, DeckId.DECK_1, 0.8f, 0.8f)
        val reference = FloatArray(2)
        assertTrue(neverUsed.mixDeckChunk(reference, 1))

        assertEquals(reference.toList(), fresh.toList())
    }

    // --- Story 3.4 review fixes: stretcher lifecycle + two-deck independence ---

    @Test
    fun `two decks stretch independently - one deck's tempo and post-stretch ring never leak into the other`() {
        val fake1 = FakeSoundTouchPort(outputRatio = 0.5) // deck 1: tempo 2.0 (super-unity)
        val fake2 = FakeSoundTouchPort(outputRatio = 2.0) // deck 2: tempo 0.5 (sub-unity)
        var next = 0
        val fakes = arrayOf(fake1, fake2)
        val engine = DesktopAudioEngine(soundTouchFactory = { fakes[next++] })
        engine.useDecodedTrackSource(DeckId.DECK_1)
        engine.useDecodedTrackSource(DeckId.DECK_2)
        engine.publish(
            RenderSnapshot(
                tempos = mapOf(DeckId.DECK_1 to 2f, DeckId.DECK_2 to 0.5f),
            ),
        )
        pushFrames(engine, DeckId.DECK_1, 4800)
        pushFrames(engine, DeckId.DECK_2, 4800)
        engine.yieldDecodeRingForTest(DeckId.DECK_1)
        engine.yieldDecodeRingForTest(DeckId.DECK_2)
        while (engine.postStretchRingFramesForTest(DeckId.DECK_1) < 400 || engine.postStretchRingFramesForTest(DeckId.DECK_2) < 400) {
            engine.stretchProducerPass()
        }

        repeat(50) { assertTrue(engine.mixDeckChunk(FloatArray(16), 8)) }

        assertEquals(400L, engine.audiblePositionFrames(DeckId.DECK_1), "deck 1 sustains full chunks at tempo 2.0")
        assertEquals(400L, engine.audiblePositionFrames(DeckId.DECK_2), "deck 2 sustains full chunks at tempo 0.5")
        assertEquals(2f, fake1.appliedTempo, "deck 1 received its own committed tempo")
        assertEquals(0.5f, fake2.appliedTempo, "deck 2 received its own committed tempo - no cross-deck leak")
        assertTrue(engine.postStretchRingFramesForTest(DeckId.DECK_1) <= 4800, "deck 1's post-stretch ring is bounded")
        assertTrue(engine.postStretchRingFramesForTest(DeckId.DECK_2) <= 4800, "deck 2's post-stretch ring is bounded")
    }

    @Test
    fun `crossing back to identity flushes the stranded pre-stretch ring first - FIFO continuity across the boundary`() {
        val fake = FakeSoundTouchPort(outputRatio = 1.0) // copies input through: ring content == input content
        val engine = engineWithFake(fake)
        engine.useDecodedTrackSource(DeckId.DECK_1)
        val ramp = FloatArray(4000 * 2)
        for (i in 0 until 4000) {
            val v = 0.001f * (i + 1)
            ramp[i * 2] = v
            ramp[i * 2 + 1] = v
        }
        assertEquals(4000, engine.pushDecodedFrames(DeckId.DECK_1, ramp, 4000))
        engine.publish(RenderSnapshot(tempos = mapOf(DeckId.DECK_1 to 1.05f)))
        engine.yieldDecodeRingForTest(DeckId.DECK_1)
        assertTrue(engine.stretchProducerPass())
        // One producer step consumes up to 2400 inputs and emits up to 1920 (the scratch cap).
        assertEquals(1920, engine.postStretchRingFramesForTest(DeckId.DECK_1), "producer pre-stretched its first 2400 inputs into 1920 output frames")

        fun assertChunk(chunkIndex: Int, valueStartFrame: Int) {
            val chunk = FloatArray(960)
            assertTrue(engine.mixDeckChunk(chunk, 480), "a ring-fed or decode-fed chunk must sound")
            for (j in 0 until 480) {
                val expected = 0.001f * (valueStartFrame + j + 1)
                assertFloatEquals(expected, chunk[j * 2])
                assertFloatEquals(expected, chunk[j * 2 + 1])
            }
        }

        // Chunks 1..4 drain the stranded pre-stretched ring: audio positions 0..1919, values
        // follow the ramp from input frame 0 - nothing replayed, nothing dropped.
        repeat(4) { assertChunk(it, it * 480) }
        assertEquals(1920L, engine.audiblePositionFrames(DeckId.DECK_1), "all pre-stretched output accounted for")
        assertEquals(0L, engine.underrunCount(), "the flush is lossless")

        // The committed tempo returns to identity mid-stream: the producer is disengaged and the
        // very next chunk crosses back to a direct decode-ring read.
        engine.publish(RenderSnapshot())

        // Chunk 5 crosses the ring->decode boundary. The producer's decode cursor sat at 2400, so
        // identity playback resumes at ramp frame 2400: the value immediately following the last
        // ring value (ramp[1919]) is ramp[2400], NOT ramp[1920] - i.e. a post-stretch output
        // timeline jumps ahead of the decode cursor exactly by the producer's consumption, with no
        // replay and no silent gap. FIFO continuity on the DECODE side is proven by the producer
        // cursor being preserved across the handoff.
        assertChunk(4, 2400)
        assertEquals(2400L, engine.audiblePositionFrames(DeckId.DECK_1))
        assertEquals(0L, engine.underrunCount(), "the boundary crossing must not be counted as starvation")

        // And an explicit clear wipes whatever remains - it can never leak into a future load.
        engine.clearDecodedTrackSource(DeckId.DECK_1)
        assertEquals(0, engine.postStretchRingFramesForTest(DeckId.DECK_1))
        assertTrue(fake.closed, "clear retires the port immediately while the engine is stopped")
    }

    @Test
    fun `writer chunks drain pre-stretched output without ever invoking the native processor - the underrun-fix proof`() {
        val fake = FakeSoundTouchPort(outputRatio = 1.0)
        val engine = engineWithFake(fake)
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushFrames(engine, DeckId.DECK_1, 4800)
        engine.publish(RenderSnapshot(tempos = mapOf(DeckId.DECK_1 to 1.04f)))
        engine.yieldDecodeRingForTest(DeckId.DECK_1)
        engine.stretchProducerPass() // consumes 2400 inputs, emits 2400 pre-stretched frames
        engine.stretchProducerPass() // consumes the remaining 2400
        val producerCalls = fake.processCalls
        assertTrue(producerCalls > 0, "sanity: the producer itself must have called process()")

        val out = FloatArray(16)
        repeat(200) {
            assertTrue(engine.mixDeckChunk(out, 8), "every writer chunk must drain the pre-stretched ring")
        }

        assertEquals(1600L, engine.audiblePositionFrames(DeckId.DECK_1), "200 x 8 output frames drained from the ring")
        assertEquals(
            producerCalls,
            fake.processCalls,
            "200 writer chunks must run ZERO native stretch calls - the writer only drains the ring",
        )
        assertEquals(0L, engine.underrunCount(), "a ring-fed writer never starves")
    }

    @Test
    fun `a producer can only consume the decode ring after the writer hands the cursor over`() {
        val fake = FakeSoundTouchPort(outputRatio = 1.0)
        val engine = engineWithFake(fake)
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushFrames(engine, DeckId.DECK_1, 16)
        engine.publish(RenderSnapshot(tempos = mapOf(DeckId.DECK_1 to 1.04f)))

        // The writer has never run a stretch chunk: it still owns the decode-ring read cursor, so
        // a producer pass MUST be a no-op - a premature consumer would double-read the ring.
        assertEquals(false, engine.stretchProducerPass(), "the producer must wait for the handoff")
        assertEquals(0, engine.postStretchRingFramesForTest(DeckId.DECK_1), "nothing consumed, nothing produced")
        assertEquals(0, fake.processCalls, "no native work allowed while the writer owns the decode ring")

        // The first writer stretch chunk yields the cursor (and surfaces only silence - the ring
        // is still empty), after which the producer may legally consume the decode ring.
        val out = FloatArray(4)
        assertTrue(engine.mixDeckChunk(out, 2))
        assertEquals(0L, engine.underrunCount(), "the empty ring is probing latency, not starvation")

        assertTrue(engine.stretchProducerPass(), "the producer may now consume the decode ring")
        assertTrue(engine.postStretchRingFramesForTest(DeckId.DECK_1) >= 16, "all 16 inputs flowed into the ring")
    }

    @Test
    fun `the producer is paced to real time - it never drains the decode-ahead in a burst`() {
        val fake = FakeSoundTouchPort(outputRatio = 1.0)
        val engine = engineWithFake(fake)
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushFrames(engine, DeckId.DECK_1, 48_000) // a FULL decode-ahead ring (1s)
        engine.publish(RenderSnapshot(tempos = mapOf(DeckId.DECK_1 to 1.04f)))
        engine.yieldDecodeRingForTest(DeckId.DECK_1)

        // Even with a 1s ring sitting there and no wall-clock passing, the producer must only
        // consume the one-time lookahead fill - never the whole ring. An unpaced producer would
        // drain everything here and starve the writer for the entire track.
        repeat(20) { engine.stretchProducerPass() }

        val remaining = engine.decodeRingFramesForTest(DeckId.DECK_1)
        val consumed = 48_000 - remaining
        assertTrue(
            consumed <= 4800 + 4800,
            "must consume only the lookahead (~4800) plus pacing slack, not the whole ring (actual $consumed)",
        )
        assertTrue(remaining > 40_000, "the decode-ahead survives intact")
        assertEquals(0L, engine.underrunCount(), "an intact decode-ahead can never starve the writer")
    }

    @Test
    fun `a full engine start retires every deck's stretcher before any writer thread exists`() {
        val fake1 = FakeSoundTouchPort()
        val fake2 = FakeSoundTouchPort()
        var next = 0
        val fakes = arrayOf(fake1, fake2)
        val engine = DesktopAudioEngine(soundTouchFactory = { fakes[next++] })
        engine.useDecodedTrackSource(DeckId.DECK_1)
        engine.useDecodedTrackSource(DeckId.DECK_2)
        engine.publish(RenderSnapshot(tempos = mapOf(DeckId.DECK_1 to 1.04f, DeckId.DECK_2 to 0.97f)))
        assertEquals(2, next, "publish pre-built both ports on the control thread")

        // A restarted engine must release both native-backed processors synchronously - never
        // hand stale handles to a new writer thread. On a device-less machine line-open fails;
        // the reset discipline under test runs BEFORE that point, so the assertion still holds.
        try {
            engine.start()
        } catch (_: Throwable) {
            // No audio device here: the reset discipline already executed.
        }
        assertTrue(fake1.closed && fake2.closed, "start() must retire every deck's stretcher up front")

        engine.stop() // safe even after a failed start; must not double-close or throw
    }

    // --- Story 5.13 (AD-25): the consumer-side jog rate-bend (AC-1, AC-4, AC-7) ---
    //
    // These drive the real [DesktopAudioEngine.mixDeckChunk] jog path with a committed bend on a
    // fresh deck (no tempo committed, so [routeThroughStretcher] is the identity path - no native
    // SoundTouch needed). The decisive observable is `audiblePositionFrames`: on the jog path it
    // advances by the TAPE consumed, so consuming one full window's `durationFrames` output frames
    // must advance it by exactly `durationFrames + netShiftFrames` (AC-1) - the shift is integrated
    // against the deck's output frames, so it is realized regardless of chunking.

    /** Pushes [frames] stereo frames of a ramp whose sample value equals its source frame index,
     *  so a resampled output's values identify which tape frames were read. Returns frames accepted. */
    private fun pushRamp(engine: DesktopAudioEngine, deckId: DeckId, frames: Int): Int {
        val buf = FloatArray(frames * 2)
        for (i in 0 until frames) {
            buf[i * 2] = i.toFloat()
            buf[i * 2 + 1] = i.toFloat()
        }
        return engine.pushDecodedFrames(deckId, buf, frames)
    }

    /** Consumes exactly [outputFrames] output frames of the jog path, in 480-frame chunks. */
    private fun consumeJogOutput(engine: DesktopAudioEngine, outputFrames: Long): FloatArray {
        val chunk = FloatArray(960)
        var produced = 0L
        var lastValue = 0f
        while (produced < outputFrames) {
            val k = minOf(480L, outputFrames - produced).toInt()
            assertTrue(engine.mixDeckChunk(chunk, k), "the jog path must sound while frames remain")
            lastValue = chunk[(k - 1) * 2]
            produced += k
        }
        return floatArrayOf(lastValue)
    }

    @Test
    fun `a jog rate-bend realizes exactly its requested net shift on the audible position (AC-1)`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        val duration = 20_000L
        val netShift = 2_500L
        // Enough decoded frames to feed the whole window plus the shifted consumption.
        assertEquals((duration + netShift + 64).toInt(), pushRamp(engine, DeckId.DECK_1, (duration + netShift + 64).toInt()))

        val start = engine.audiblePositionFrames(DeckId.DECK_1) // 0 on a fresh deck
        engine.publish(RenderSnapshot(jogBends = mapOf(DeckId.DECK_1 to JogBend(startFrame = start, durationFrames = duration, netShiftFrames = netShift))))

        consumeJogOutput(engine, duration)

        val advanced = engine.audiblePositionFrames(DeckId.DECK_1) - start
        assertTrue(advanced == duration + netShift || advanced == duration + netShift - 1,
            "a full window's tape consumption must equal duration+netShift ($duration+$netShift), got $advanced")
    }

    @Test
    fun `the jog rate-bend returns to unity once its window expires (AC-7)`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        val duration = 4_000L
        val netShift = 500L
        pushRamp(engine, DeckId.DECK_1, (duration + netShift + 512).toInt())

        val start = engine.audiblePositionFrames(DeckId.DECK_1)
        engine.publish(RenderSnapshot(jogBends = mapOf(DeckId.DECK_1 to JogBend(startFrame = start, durationFrames = duration, netShiftFrames = netShift))))
        consumeJogOutput(engine, duration)
        val afterWindow = engine.audiblePositionFrames(DeckId.DECK_1)

        // Past the (half-open) window the rate is exactly 1, so the next K output frames advance
        // the position by exactly K - no fractional creep can survive expiry.
        val k = 100L
        consumeJogOutput(engine, k)
        assertEquals(k, engine.audiblePositionFrames(DeckId.DECK_1) - afterWindow, "an expired bend must advance 1:1 (unity)")
    }

    @Test
    fun `a re-anchored bend restarts the rate at unity with no content gap (AC-4)`() {        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushRamp(engine, DeckId.DECK_1, 4_000)

        val bend1 = JogBend(startFrame = 0L, durationFrames = 2_000L, netShiftFrames = 200L)
        engine.publish(RenderSnapshot(jogBends = mapOf(DeckId.DECK_1 to bend1)))

        // Consume just 10 output frames: the staging tape is pre-fetched one 256-frame block ahead,
        // so ~245 frames are still unconsumed when the re-anchor lands - the largest possible tail
        // for a reset to discard.
        val chunk = FloatArray(20)
        assertTrue(engine.mixDeckChunk(chunk, 10))
        val lastBefore = chunk[9 * 2]

        // Mid-window re-anchor: a new bend (different values) anchored at the current audible position.
        val anchor = engine.audiblePositionFrames(DeckId.DECK_1)
        val bend2 = JogBend(startFrame = anchor, durationFrames = 2_000L, netShiftFrames = 200L)
        engine.publish(RenderSnapshot(jogBends = mapOf(DeckId.DECK_1 to bend2)))

        // The next output frame continues the ramp from where bend1 left off (~1 tape frame later).
        // A reset of the staging tape would instead re-prime from the decode ring's cursor, jumping
        // the content forward by up to a full block (~256 frames) - the gap this test forbids.
        val out = FloatArray(2)
        assertTrue(engine.mixDeckChunk(out, 1))
        assertTrue(out[0] - lastBefore < 10f, "re-anchor must not gap the content: last=$lastBefore next=${out[0]}")
    }

    // --- Story 5.13 review patch (F3): genuine-starvation vs priming on the jog path ---

    @Test
    fun `a short-but-nonzero jog refill block is priming, never a false underrun`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        // 250 < JOG_TAPE_BLOCK_FRAMES (256): the first refill block comes back SHORT but non-empty,
        // which the old `got < maxFrames` predicate misread as starvation even though the deck had
        // ample tape. The deck must sound the whole 50-frame chunk and count no underrun.
        assertEquals(250, pushRamp(engine, DeckId.DECK_1, 250))

        engine.publish(
            RenderSnapshot(jogBends = mapOf(DeckId.DECK_1 to JogBend(startFrame = 0L, durationFrames = 20_000L, netShiftFrames = 2_500L))),
        )

        val chunk = FloatArray(100)
        assertTrue(engine.mixDeckChunk(chunk, 50), "250 tape frames can feed a 50-frame chunk - the deck must sound")
        assertEquals(0L, engine.underrunCount(), "a short refill block is FIFO priming, never starvation")
    }

    @Test
    fun `a genuinely empty jog source is still counted exactly once`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        // Only 10 frames of tape: enough to prime, then genuinely empty - the honest starvation that
        // MUST still count (the patch only removes the false positive, never the real underrun).
        pushRamp(engine, DeckId.DECK_1, 10)

        engine.publish(
            RenderSnapshot(jogBends = mapOf(DeckId.DECK_1 to JogBend(startFrame = 0L, durationFrames = 20_000L, netShiftFrames = 2_500L))),
        )

        val chunk = FloatArray(400)
        // Request far more output than the 10 tape frames can supply -> a genuine shortfall.
        engine.mixDeckChunk(chunk, 200)
        assertEquals(1L, engine.underrunCount(), "a genuinely exhausted jog source counts one underrun")
    }
}
