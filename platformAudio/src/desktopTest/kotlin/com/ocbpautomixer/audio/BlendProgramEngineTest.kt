package com.ocbpautomixer.audio

import com.ocbpautomixer.core.audio.BlendControl
import com.ocbpautomixer.core.audio.BlendOutcome
import com.ocbpautomixer.core.audio.BlendProgram
import com.ocbpautomixer.core.audio.DeckBlendProgram
import com.ocbpautomixer.core.audio.EqBandCurve
import com.ocbpautomixer.core.audio.BiquadCoefficients
import com.ocbpautomixer.core.audio.BiquadState
import com.ocbpautomixer.core.audio.EqCurve
import com.ocbpautomixer.core.audio.EqRamp
import com.ocbpautomixer.core.core.EqState
import com.ocbpautomixer.core.audio.GainPolyline
import com.ocbpautomixer.core.audio.GainRamp
import com.ocbpautomixer.core.audio.ProgramActivation
import com.ocbpautomixer.core.audio.ReleaseGate
import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.EqBand
import com.ocbpautomixer.core.core.schedule.BlendProgramCompiler
import com.ocbpautomixer.core.core.schedule.TransitionPlan
import com.ocbpautomixer.core.core.schedule.TransitionPhase
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Story 7.4, Task 4 (AD-29/AD-30/AD-32/AD-33): the desktop writer thread as the executor of a
 * committed [BlendProgram].
 *
 * These tests drive the same internal [DesktopAudioEngine.mixDeckChunk] seam the rest of
 * `DesktopAudioEngineTest` uses, so no audio device is needed. What they pin is precisely what the
 * story is about: **the render side executes committed targets at their own audio frames**, with no
 * controller participating, and *nothing* an observer could call a decision happens here.
 */
class BlendProgramEngineTest {

    private fun assertFloatEquals(expected: Float, actual: Float, tolerance: Float = 1e-4f) {
        assertTrue(abs(expected - actual) <= tolerance, "expected $expected but was $actual (tolerance $tolerance)")
    }

    private fun pushStereo(engine: DesktopAudioEngine, deckId: DeckId, vararg frameValues: Float) {
        val accepted = engine.pushDecodedFrames(deckId, floatArrayOf(*frameValues), frameValues.size / 2)
        assertEquals(frameValues.size / 2, accepted, "all pushed frames must be accepted into the fresh ring")
    }

    private fun pushConstant(engine: DesktopAudioEngine, deckId: DeckId, frames: Int, value: Float) {
        val data = FloatArray(frames * 2) { value }
        assertEquals(frames, engine.pushDecodedFrames(deckId, data, frames), "all pushed frames must fit the ring")
    }

    /** One deck's entry with genuine origins at the deck's CURRENT generation. */
    private fun deckEntry(
        engine: DesktopAudioEngine,
        deckId: DeckId,
        gain: GainPolyline,
        eq: Map<EqBand, EqBandCurve> = emptyMap(),
        owned: Set<BlendControl> = emptySet(),
    ): DeckBlendProgram = DeckBlendProgram(
        sourceGeneration = engine.deckSourceGeneration(deckId),
        sourceOriginFrames = 0L,
        audibleOriginFrames = engine.audiblePositionFrames(deckId),
        gain = gain,
        eq = eq,
        ownedControls = owned,
    )

    private fun program(
        revision: Long,
        decks: Map<DeckId, DeckBlendProgram>,
        gate: ReleaseGate? = null,
    ): BlendProgram = BlendProgram(revision = revision, gate = gate, decks = decks)

    // --- AC-1: committed frames are executed by the render side, not by a controller tick ---

    @Test
    fun `a committed gain program executes at its own frames with no controller participation`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushConstant(engine, DeckId.DECK_1, 16, 0.5f)
        // Linear 1.0 -> 0.0 across [0, 8): frame f evaluates to 1 - f/8.
        val gain = GainPolyline.of(longArrayOf(0L, 8L), floatArrayOf(1f, 0f))
        assertEquals(
            ProgramActivation.Activated(1L),
            engine.activateBlendProgram(program(1L, mapOf(DeckId.DECK_1 to deckEntry(engine, DeckId.DECK_1, gain)))),
            "activation must be accepted for a genuine origin",
        )

        val out = FloatArray(2 * 4)
        assertTrue(engine.mixDeckChunk(out, 4), "a deck with committed audio must sound")
        // No controller call of any kind happens between these two chunks: the second half of the
        // ramp is executed purely by the render thread reading the committed program.
        for (frame in 0 until 4) {
            assertFloatEquals(0.5f * (1f - frame / 8f), out[frame * 2])
        }
        assertTrue(engine.mixDeckChunk(out, 4))
        for (frame in 4 until 8) {
            assertFloatEquals(0.5f * (1f - frame / 8f), out[(frame - 4) * 2])
        }
    }

    @Test
    fun `a multi-phase program is continuous across its phase boundary`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushConstant(engine, DeckId.DECK_1, 32, 1f)
        // Two phases: fade in 0 -> 1 over [0, 4), then hold parity to [4, 8). The phase boundary
        // frame must be 1.0 from BOTH sides - a boundary snap is exactly the "abrupt mix" defect.
        val gain = GainPolyline.of(
            longArrayOf(0L, 4L, 8L),
            floatArrayOf(0f, 1f, 1f),
        )
        engine.activateBlendProgram(program(1L, mapOf(DeckId.DECK_1 to deckEntry(engine, DeckId.DECK_1, gain))))

        val out = FloatArray(2 * 8)
        assertTrue(engine.mixDeckChunk(out, 8))
        val perFrame = (0 until 8).map { out[it * 2] }
        assertFloatEquals(0f, perFrame[0]) // hold before the ramp head
        assertFloatEquals(0.25f, perFrame[1])
        assertFloatEquals(0.5f, perFrame[2])
        assertFloatEquals(0.75f, perFrame[3])
        assertFloatEquals(1f, perFrame[4], 1e-5f) // phase boundary: continuous, not a snap
        assertFloatEquals(1f, perFrame[7], 1e-5f) // holds endGain after the last knot
    }

    // --- AC-1/AC-3: a release that falls inside a callback buffer lands at that exact frame ---

    @Test
    fun `a release gate inside a callback buffer releases the deck at the exact frame`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        engine.useDecodedTrackSource(DeckId.DECK_2)
        // Deck 1 is the still-advancing gate owner, silenced by its own program so the assertion can
        // only see deck 2's released block. Deck 2 has four frames of distinct PCM ready.
        pushConstant(engine, DeckId.DECK_1, 8, 1f)
        pushStereo(
            engine,
            DeckId.DECK_2,
            0.1f, 0.1f, 0.2f, 0.2f, 0.3f, 0.3f, 0.4f, 0.4f,
        )
        val decks = mapOf(
            DeckId.DECK_1 to deckEntry(engine, DeckId.DECK_1, GainPolyline.constant(0L, 0f)),
            // A long flat program: the release is the only event under test, so the deck must not
            // also reach its program end inside the same buffer.
            DeckId.DECK_2 to deckEntry(
                engine,
                DeckId.DECK_2,
                GainPolyline.of(longArrayOf(0L, 4_000L), floatArrayOf(1f, 1f)),
            ),
        )
        assertEquals(
            ProgramActivation.Activated(1L),
            engine.activateBlendProgram(program(1L, decks, gate = ReleaseGate(DeckId.DECK_1, 2L))),
        )

        val out = FloatArray(2 * 4)
        assertTrue(engine.mixDeckChunk(out, 4))
        // Gate at deck 1's audible frame 2 means deck 2's first frame is buffer frame 2, not 0.
        assertEquals(listOf(0f, 0f, 0f, 0f), out.toList().subList(0, 4).map { it }, "pre-release frames stay silent")
        assertFloatEquals(0.1f, out[4])
        assertFloatEquals(0.2f, out[6])

        val feedback = assertNotNull(engine.readBlendFeedback(DeckId.DECK_2), "the released deck must report evidence")
        assertEquals(2L, feedback.releaseFrame, "the OBSERVED release frame is the committed one")
        assertEquals(BlendOutcome.REACHED, feedback.outcome)
        assertEquals(1L, feedback.revision)
        // Release at frame 2 of a 4-frame buffer means exactly two frames were consumed.
        assertEquals(2L, engine.audiblePositionFrames(DeckId.DECK_2))
    }

    @Test
    fun `a gate already behind the gate owner's position is reported LATE and released immediately`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        engine.useDecodedTrackSource(DeckId.DECK_2)
        pushConstant(engine, DeckId.DECK_1, 32, 1f)
        // Advance deck 1 past the gate BEFORE any program exists, so the committed frame can never
        // be observed at its exact frame. Deck 2 is engaged with no audio: no invented output.
        val pre = FloatArray(2 * 16)
        assertTrue(engine.mixDeckChunk(pre, 16))
        assertEquals(16L, engine.audiblePositionFrames(DeckId.DECK_1))

        val decks = mapOf(
            DeckId.DECK_1 to deckEntry(engine, DeckId.DECK_1, GainPolyline.constant(0L, 0f)),
            DeckId.DECK_2 to deckEntry(engine, DeckId.DECK_2, GainPolyline.constant(0L, 1f)),
        )
        engine.activateBlendProgram(program(3L, decks, gate = ReleaseGate(DeckId.DECK_1, 8L)))

        val out = FloatArray(2 * 4)
        engine.mixDeckChunk(out, 4)
        val feedback = assertNotNull(engine.readBlendFeedback(DeckId.DECK_2))
        assertEquals(BlendOutcome.LATE, feedback.outcome, "a passed gate is reported as LATE, never relabelled as REACHED")
        assertEquals(3L, feedback.revision)
    }

    // --- AC-3: distinct, latched outcomes ---

    @Test
    fun `a completed program latches COMPLETED and a later starvation cannot overwrite it`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushConstant(engine, DeckId.DECK_1, 2, 0.5f)
        val gain = GainPolyline.of(longArrayOf(0L, 2L), floatArrayOf(1f, 1f))
        engine.activateBlendProgram(program(1L, mapOf(DeckId.DECK_1 to deckEntry(engine, DeckId.DECK_1, gain))))

        val out = FloatArray(2 * 4)
        assertTrue(engine.mixDeckChunk(out, 4))
        assertEquals(BlendOutcome.COMPLETED, assertNotNull(engine.readBlendFeedback(DeckId.DECK_1)).outcome)

        // The ring is empty now: the next chunk starves (STALLED, lower precedence), and a terminal
        // outcome must survive it rather than being re-reported as a fresh stall.
        engine.mixDeckChunk(out, 4)
        assertEquals(BlendOutcome.COMPLETED, assertNotNull(engine.readBlendFeedback(DeckId.DECK_1)).outcome)
    }

    // --- AC-4/AD-32: cancellation latches; it never un-mutes a faded deck ---

    @Test
    fun `cancelling a program keeps the last evaluated gain instead of reverting to identity`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushConstant(engine, DeckId.DECK_1, 64, 0.5f)
        val gain = GainPolyline.of(longArrayOf(0L, 1_000L), floatArrayOf(1f, 0f))
        engine.activateBlendProgram(program(1L, mapOf(DeckId.DECK_1 to deckEntry(engine, DeckId.DECK_1, gain))))

        val out = FloatArray(2 * 8)
        assertTrue(engine.mixDeckChunk(out, 8))
        // 8 frames in, the clamp of the ramp's own end value has not applied: the last evaluated
        // gain is gainAt(7) = 1 - 7/1000.
        val lastGain = 1f - 7f / 1_000f

        engine.cancelBlendProgram(DeckId.DECK_1)
        assertTrue(engine.mixDeckChunk(out, 8))
        for (frame in 0 until 8) {
            assertFloatEquals(0.5f * lastGain, out[frame * 2], 1e-5f)
        }
        val feedback = assertNotNull(engine.readBlendFeedback(DeckId.DECK_1))
        assertEquals(BlendOutcome.CANCELLED, feedback.outcome)
    }

    @Test
    fun `a user-owned gain masks the program curve and uses the authoritative snapshot value`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushConstant(engine, DeckId.DECK_1, 8, 1f)
        val gain = GainPolyline.of(longArrayOf(0L, 8L), floatArrayOf(0f, 0f))
        engine.activateBlendProgram(
            program(
                1L,
                mapOf(
                    DeckId.DECK_1 to deckEntry(engine, DeckId.DECK_1, gain, owned = setOf(BlendControl.GAIN)),
                ),
            ),
        )
        // The user's authoritative value arrives through the ordinary snapshot channel.
        engine.publish(
            com.ocbpautomixer.core.audio.RenderSnapshot(
                envelopes = mapOf(
                    DeckId.DECK_1 to com.ocbpautomixer.core.audio.GainRamp(0L, 1L, 0.6f, 0.6f),
                ),
            ),
        )

        val out = FloatArray(2 * 4)
        assertTrue(engine.mixDeckChunk(out, 4))
        assertFloatEquals(0.6f, out[0])
        assertFloatEquals(0.6f, out[6])
    }

    // --- AD-30: a source discontinuity invalidates the program instead of applying it ---

    @Test
    fun `a load or seek bumps the continuity generation and invalidates the active program`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushConstant(engine, DeckId.DECK_1, 16, 0.5f)
        val generation = engine.deckSourceGeneration(DeckId.DECK_1)
        val gain = GainPolyline.of(longArrayOf(0L, 16L), floatArrayOf(0f, 0f))
        engine.activateBlendProgram(program(1L, mapOf(DeckId.DECK_1 to deckEntry(engine, DeckId.DECK_1, gain))))

        // A seek is a genuine discontinuity: the generation must advance, and the program must be
        // reported as cancelled rather than silently applied to repositioned audio.
        engine.seekResetDeckPosition(DeckId.DECK_1, 4L)
        assertTrue(
            engine.deckSourceGeneration(DeckId.DECK_1) > generation,
            "a seek must advance the deck's continuity generation",
        )

        pushConstant(engine, DeckId.DECK_1, 8, 0.5f)
        val out = FloatArray(2 * 4)
        assertTrue(engine.mixDeckChunk(out, 4))
        assertFloatEquals(0.5f, out[0], 1e-5f) // identity: the new stream is not stuck at gain 0
        assertEquals(BlendOutcome.CANCELLED, assertNotNull(engine.readBlendFeedback(DeckId.DECK_1)).outcome)
    }

    @Test
    fun `a program compiled against a stale generation is rejected rather than accepted`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        val staleGeneration = engine.deckSourceGeneration(DeckId.DECK_1)
        engine.clearDecodedTrackSource(DeckId.DECK_1)
        engine.useDecodedTrackSource(DeckId.DECK_1)

        val entry = DeckBlendProgram(
            sourceGeneration = staleGeneration,
            sourceOriginFrames = 0L,
            audibleOriginFrames = 0L,
            gain = GainPolyline.constant(0L, 1f),
        )
        val activation = engine.activateBlendProgram(program(1L, mapOf(DeckId.DECK_1 to entry)))
        assertTrue(activation is ProgramActivation.Rejected, "a stale generation must be rejected, got $activation")
        assertNull(engine.readBlendFeedback(DeckId.DECK_1), "a rejected program produces no evidence")
    }

    // --- AD-14: the writer path must not allocate ---

    /**
     * AD-14's actual requirement is that **this story's delivery channel adds nothing** to the render
     * path: the chunk writer must stay allocation-free with a committed program exactly as it is
     * without one. Measuring the difference (rather than an absolute zero) keeps the assertion about
     * 7.4 and is immune to whatever the pre-existing paths already allocate.
     */
    @Test
    fun `a committed program adds no allocation to the writer chunk path`() {
        val bean = java.lang.management.ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
            ?: return
        if (!bean.isThreadAllocatedMemorySupported) return
        if (!bean.isThreadAllocatedMemoryEnabled) bean.isThreadAllocatedMemoryEnabled = true

        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushConstant(engine, DeckId.DECK_1, 140_000, 0.5f)
        val gain = GainPolyline.of(longArrayOf(0L, 48_000L), floatArrayOf(1f, 0f))

        var baselinePerChunk = -1L
        var programPerChunk = -1L
        val writer = Thread {
            val out = FloatArray(2 * 8)
            fun measure(): Long {
                repeat(2_000) { engine.mixDeckChunk(out, 8) } // warm the JIT on this thread
                val before = bean.getThreadAllocatedBytes(Thread.currentThread().id)
                repeat(2_000) { engine.mixDeckChunk(out, 8) }
                val after = bean.getThreadAllocatedBytes(Thread.currentThread().id)
                return (after - before) / 2_000L
            }
            baselinePerChunk = measure()
            engine.activateBlendProgram(program(1L, mapOf(DeckId.DECK_1 to deckEntry(engine, DeckId.DECK_1, gain))))
            programPerChunk = measure()
        }
        writer.start()
        writer.join()

        assertTrue(
            programPerChunk - baselinePerChunk <= 8L,
            "the program path added ${programPerChunk - baselinePerChunk} bytes per chunk " +
                "(baseline $baselinePerChunk, program $programPerChunk)",
        )
    }

    /**
     * Story 7.5 (P12, review 2026-11-07): real desktop PCM evidence for the audible-intro
     * geometry. A run-up-aware plan (S = A − R, D = max(W, R)) is compiled through
     * [BlendProgramCompiler] exactly as the controller arms it (`preRollFrames = R`,
     * `incomingShiftFrames = 0`), and the rendered PCM must RISE through the run-up region
     * (below the Alignment Point A) — the pre-7.5 shifted shape held exactly 0.0 gain there.
     * The per-frame PCM is additionally pinned to the compiled curve itself, so the strip's
     * committed geometry and the audible output are provably the same decision.
     */
    @Test
    fun `a 7_5-compiled plan renders audibly-rising PCM through the run-up region`() {
        // Geometry (48 kHz scale-free): run-up R = 4, window W = D = 16, alignment A = S + R with
        // S = plan start 2. The gate sits at S (the controller's own arithmetic, shift 0).
        val alignmentR = 4L
        val totalD = 16L
        val engine = DesktopAudioEngine()
        // Engage the decoded sources FIRST: a use call bumps the continuity generation, and the
        // origins must be captured against the generation the activation will be validated by.
        engine.useDecodedTrackSource(DeckId.DECK_1)
        engine.useDecodedTrackSource(DeckId.DECK_2)
        val plan = TransitionPlan(
            startBoundaryFrame = 2L,
            phases = listOf(
                TransitionPhase(
                    startFrame = 2L,
                    outgoing = GainRamp(2L, 2L + totalD, 1f, 0f),
                    incoming = GainRamp(0L, totalD, 0f, 1f),
                ),
            ),
        )
        val compiled = assertNotNull(
            BlendProgramCompiler.compile(
                revision = 7L,
                plan = plan,
                preRollFrames = alignmentR, // R: present in the arm, NOT used as a curve shift
                incomingShiftFrames = 0L, // Story 7.5: the audible-intro policy
                playingDeckId = DeckId.DECK_1,
                incomingDeckId = DeckId.DECK_2,
                playingOrigins = BlendProgramCompiler.Origins(
                    sourceGeneration = engine.deckSourceGeneration(DeckId.DECK_1),
                    sourceOriginFrames = 0L,
                    audibleOriginFrames = engine.audiblePositionFrames(DeckId.DECK_1),
                ),
                incomingOrigins = BlendProgramCompiler.Origins(
                    sourceGeneration = engine.deckSourceGeneration(DeckId.DECK_2),
                    sourceOriginFrames = 0L,
                    audibleOriginFrames = engine.audiblePositionFrames(DeckId.DECK_2),
                ),
            ) as? BlendProgramCompiler.Result.Compiled,
            "the 7_5 plan must compile",
        )
        val gate = assertNotNull(compiled.program.gate, "the release is committed at S")
        assertEquals(2L, gate.frameInclusive, "the gate sits at the Audible Blend Start S")

        // Deck 1 (the still-advancing gate owner) carries SILENCE so the measured mix contains
        // only the incoming deck's released PCM: its own program curve is then irrelevant to the
        // assertion. Deck 2 holds 24 frames of 0.5f PCM.
        pushConstant(engine, DeckId.DECK_1, 8, 0f)
        pushConstant(engine, DeckId.DECK_2, 24, 0.5f)
        assertEquals(
            ProgramActivation.Activated(7L),
            engine.activateBlendProgram(compiled.program),
        )

        // Chunk 1 (deck-1 frames 0..3): the gate releases deck 2 at deck-1 frame 2, so deck-2
        // locals 0..1 render in this chunk.
        val out = FloatArray(2 * 4)
        assertTrue(engine.mixDeckChunk(out, 4), "the gated render must sound at the release")
        val released = assertNotNull(engine.readBlendFeedback(DeckId.DECK_2))
        assertEquals(2L, released.releaseFrame, "the observed release is the committed S")
        // Run-up region must be AUDIBLY RISING: local 1 = 1/D of the source while still BELOW the
        // alignment A = R = 4 — the pre-7.5 shift held exactly 0.0 gain through [0, A).
        assertFloatEquals(0f, out[0])
        assertFloatEquals(0f, out[2])
        assertFloatEquals(0.5f * (1f / totalD), out[6])
        // Chunk 2 renders locals 2..5 — the mid-run-up rise, straight THROUGH the alignment
        // (local 4 = plan-space A = 6, no snap), still far from parity (no fake full-window).
        assertTrue(engine.mixDeckChunk(out, 4))
        assertFloatEquals(0.5f * (2f / totalD), out[0])
        assertFloatEquals(0.5f * (3f / totalD), out[2])
        assertFloatEquals(0.5f * (4f / totalD), out[4])
        assertFloatEquals(0.5f * (5f / totalD), out[6])
    }

    /**
     * Production fix 2026-11-07 (Fold7/Windows live set): an [EqBandCurve] whose LAST knot
     * lands mid-chunk used to overrun the chunk buffer by exactly the processed offset
     * (`segment = outFrames` treated the offset as zero) and killed the desktop writer thread
     * — the ArrayIndexOutOfBoundsException (index 960 of 960) captured live in the first real
     * 7.5 bass-swap blend. The red phase is that live crash; this test pins the corrected
     * rest-of-chunk semantics and, per AD-31, the rendered PCM still matches the shared-core
     * [BiquadState] golden evaluator knot for knot.
     */
    @Test
    fun `an eq curve whose last knot lands mid-chunk renders the rest of the chunk without overrunning it`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushConstant(engine, DeckId.DECK_1, 1_200, 0.5f)
        // Three knots at 200-frame spacing: chunk 1 spans frames 0..480, crossing into the LAST
        // (identity) knot at frame 400 — mid-chunk, the exact crash geometry.
        val cut = EqCurve.coefficientsFor(EqState(bass = 0f), 48_000).bass
        val identity = BiquadCoefficients.IDENTITY
        val curve = EqBandCurve(
            band = EqBand.BASS,
            knotStartFrame = 0L,
            knotIntervalFrames = 200L,
            knots = listOf(cut, cut, identity),
        )
        val gain = GainPolyline.of(longArrayOf(0L, 2_000_000L), floatArrayOf(1f, 1f))
        assertEquals(
            ProgramActivation.Activated(1L),
            engine.activateBlendProgram(program(1L, mapOf(DeckId.DECK_1 to deckEntry(engine, DeckId.DECK_1, gain, eq = mapOf(EqBand.BASS to curve))))),
            "activation must be accepted for a genuine origin",
        )

        val out = FloatArray(2 * 480)
        assertTrue(engine.mixDeckChunk(out, 480), "chunk 1 renders")
        // Knot-faithful golden: frames 0..199 and 200..399 through the cut cascade, then the
        // last knot (identity) holds from 400 — the crash site — through the chunk end.
        val low = BiquadState()
        val flat = BiquadState()
        for (n in 0 until 480) {
            val expected = if (n < 400) low.process(cut, 0.5f) else flat.process(identity, 0.5f)
            assertFloatEquals(expected, out[n * 2])
        }
        assertTrue(engine.mixDeckChunk(out, 480), "chunk 2 renders with no residual damage")
    }

    /**
     * Production repro #3 (2026-11-07, Windows live): a held FREED deck is DELIBERATELY PAUSED by
     * control under a program (Story 7.4's "the gate is what releases it"), and the live writer
     * previously SKIPPED the release mark for exactly those decks (`markGateRelease`'s
     * `decodedSourcePaused` guard) — the gated deck never released and stayed held forever
     * (two live repros: freedFb releaseFrame=null through the whole window). This pins the
     * corrected contract: a paused, program-gated, not-yet-released deck MUST be marked at the
     * gate and its feedback must report the release.
     */
    @Test
    fun `a paused HELD freed deck is still released at the gate - live repro 3`() {
        val engine = DesktopAudioEngine()
        engine.useDecodedTrackSource(DeckId.DECK_1)
        engine.useDecodedTrackSource(DeckId.DECK_2)
        pushConstant(engine, DeckId.DECK_1, 2_000, 0.5f)
        pushConstant(engine, DeckId.DECK_2, 2_000, 0.5f)
        // The HELD deck: paused exactly like control's held-candidate state (5.15/3.10's
        // setDecodedSourcePaused(true) until release).
        engine.setDecodedSourcePaused(DeckId.DECK_2, true)
        val gain = GainPolyline.of(longArrayOf(0L, 2_000_000L), floatArrayOf(1f, 1f))
        assertEquals(
            ProgramActivation.Activated(1L),
            engine.activateBlendProgram(program(1L, mapOf(
                DeckId.DECK_1 to deckEntry(engine, DeckId.DECK_1, gain),
                DeckId.DECK_2 to deckEntry(engine, DeckId.DECK_2, gain),
            ), gate = ReleaseGate(DeckId.DECK_1, 1_000L))),
            "activation must be accepted for a genuine origin",
        )

        val out = FloatArray(2 * 480)
        // Chunk 1 crosses the gate at frame 1000 (chunk start 0 -> 480: the gate is INSIDE chunk 3
        // at 960..1440). Render forward until the release has had a chunk to land.
        repeat(3) { engine.mixDeckChunk(out, 480) }

        val feedback = assertNotNull(engine.readBlendFeedback(DeckId.DECK_2), "the held deck must report evidence")
        assertEquals(1_000L, feedback.releaseFrame, "the paused held deck must be RELEASED at the gate")
        assertTrue(
            feedback.outcome == BlendOutcome.REACHED,
            "the release must be reported REACHED, got ${feedback.outcome}",
        )
    }
}
