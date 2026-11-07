package com.ocbpautomixer.core.core.schedule

import com.ocbpautomixer.core.audio.BlendControl
import com.ocbpautomixer.core.audio.DeckBlendProgram
import com.ocbpautomixer.core.audio.DeckEqCoefficients
import com.ocbpautomixer.core.audio.EqBandCurve
import com.ocbpautomixer.core.audio.EqCurve
import com.ocbpautomixer.core.audio.GainRamp
import com.ocbpautomixer.core.audio.ReleaseGate
import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.EqBand
import com.ocbpautomixer.core.core.EqState
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Story 7.4 Task 3 (AD-29/AD-31/AD-32/AD-34): the plan → program compiler.
 *
 * The load-bearing property is that compilation is a pure *re-expression* of the already-planned
 * movement: every frame of every deck's gain must evaluate to the same value the per-phase publish
 * path would have produced. Story 7.4 is delivery-only, so any drift here is a bug.
 */
class BlendProgramCompilerTest {

    private val origins = BlendProgramCompiler.Origins(
        sourceGeneration = 2L,
        sourceOriginFrames = 96_000L,
        audibleOriginFrames = 48_000L,
    )

    private fun assertFloatEquals(expected: Float, actual: Float, tolerance: Float = 1e-5f) {
        assertTrue(abs(expected - actual) <= tolerance, "expected $expected but was $actual")
    }

    private fun compiled(
        plan: TransitionPlan,
        preRoll: Long = 0L,
        owned: Map<DeckId, Set<BlendControl>> = emptyMap(),
    ): com.ocbpautomixer.core.audio.BlendProgram {
        val result = BlendProgramCompiler.compile(
            revision = 1L,
            plan = plan,
            preRollFrames = preRoll,
            playingDeckId = DeckId.DECK_1,
            incomingDeckId = DeckId.DECK_2,
            playingOrigins = origins,
            incomingOrigins = origins,
            ownedControls = owned,
        )
        assertTrue(result is BlendProgramCompiler.Result.Compiled, "expected a compiled program: $result")
        return result.program
    }

    @Test
    fun `classic single-phase plan compiles to a curve identical to the per-publish ramps`() {
        val start = 3_510_000L
        val window = 1_440_000L
        val plan = TransitionPlan(start, ClassicCrossfadePattern.buildPhases(start, window))
        val program = compiled(plan)

        val playing = assertNotNull(program.programFor(DeckId.DECK_1))
        val incoming = assertNotNull(program.programFor(DeckId.DECK_2))

        val expectedOutgoing = plan.phases.first().outgoing
        val expectedIncoming = plan.phases.first().incoming

        for (frame in longArrayOf(start - 10L, start, start + 1, start + window / 2, start + window, start + window + 1)) {
            assertFloatEquals(expectedOutgoing.gainAt(frame), playing.gain.gainAt(frame))
            // the incoming ramp lives in the incoming deck's OWN space: frame 0 == the moment it
            // starts sounding, so the outgoing frame number is translated rather than compared raw
            val incomingFrame = frame - start
            assertFloatEquals(expectedIncoming.gainAt(incomingFrame), incoming.gain.gainAt(incomingFrame))
        }
        assertFloatEquals(1f, playing.gain.gainAt(start))
        assertFloatEquals(0f, playing.gain.gainAt(start + window))
        assertFloatEquals(0f, incoming.gain.gainAt(0L))
        assertFloatEquals(1f, incoming.gain.gainAt(window))
    }

    @Test
    fun `pre-roll shifts the incoming curve exactly once`() {
        val start = 3_510_000L
        val window = 1_440_000L
        val preRoll = 7_200L
        val plan = TransitionPlan(start, ClassicCrossfadePattern.buildPhases(start, window))
        val program = compiled(plan, preRoll = preRoll)

        val incoming = assertNotNull(program.programFor(DeckId.DECK_2))
        val ramps = plan.phases.first().incoming.shiftedBy(preRoll)

        for (frame in 0L..(window + preRoll + 4L)) {
            assertFloatEquals(ramps.gainAt(frame), incoming.gain.gainAt(frame))
        }
        // the pre-roll region is genuinely silent in the incoming deck's own space
        assertFloatEquals(0f, incoming.gain.gainAt(0L))
        assertFloatEquals(0f, incoming.gain.gainAt(preRoll))
        assertFloatEquals(1f, incoming.gain.gainAt(preRoll + window))
    }

    @Test
    fun `multi-phase plan compiles with no gap, no overlap and the exact per-phase values`() {
        val start = 4_230_000L
        val window = 1_440_000L
        val plan = TransitionPlan(start, EasedCrossfadePattern.buildPhases(start, window))
        assertEquals(2, plan.phases.size)
        val program = compiled(plan)

        val playing = assertNotNull(program.programFor(DeckId.DECK_1))
        val incoming = assertNotNull(program.programFor(DeckId.DECK_2))

        // one knot per phase boundary plus the two ends
        assertEquals(3, playing.gain.knotCount)
        assertEquals(3, incoming.gain.knotCount)
        assertEquals(start, playing.gain.startFrame)
        assertEquals(start + window, playing.gain.endFrame)
        assertEquals(0L, incoming.gain.startFrame)
        assertEquals(window, incoming.gain.endFrame)

        fun phaseAt(frame: Long): TransitionPhase =
            plan.phases.lastOrNull { frame >= it.startFrame } ?: plan.phases.first()

        var frame = start - 50L
        while (frame <= start + window + 50L) {
            assertFloatEquals(phaseAt(frame).outgoing.gainAt(frame), playing.gain.gainAt(frame))
            assertFloatEquals(phaseAt(frame).incoming.gainAt(frame - start), incoming.gain.gainAt(frame - start))
            frame += 997L // prime step: sweeps arbitrary offsets through both phases
        }
    }

    @Test
    fun `release gate is committed at the boundary frame and a pre-roll moves it earlier`() {
        val start = 1_000_000L
        val window = 480_000L
        val plan = TransitionPlan(start, ClassicCrossfadePattern.buildPhases(start, window))

        assertEquals(
            ReleaseGate(DeckId.DECK_1, start),
            compiled(plan).gate,
            "without a pre-roll the release is still a committed frame at the planned boundary",
        )

        val gated = compiled(plan, preRoll = 12_000L)
        assertEquals(ReleaseGate(DeckId.DECK_1, start - 12_000L), gated.gate)
    }

    @Test
    fun `bass-swap pattern compiles precomputed curves for exactly the bands it drives`() {
        val start = 2_000_000L
        val window = 960_000L
        val plan = TransitionPlan(start, BassSwapPattern.buildPhases(start, window))
        val program = compiled(plan)

        val playing = assertNotNull(program.programFor(DeckId.DECK_1))
        val incoming = assertNotNull(program.programFor(DeckId.DECK_2))

        assertEquals(setOf(EqBand.BASS), playing.eq.keys)
        assertEquals(setOf(EqBand.BASS), incoming.eq.keys)

        val bassCurve = incoming.eq.getValue(EqBand.BASS)
        // The incoming bass automation spans the whole window (960 000 frames), which at the default
        // 480-frame spacing would need 2001 knots — beyond the bounded capacity. The spacing must be
        // widened to fit instead of the curve being truncated.
        assertEquals(0L, bassCurve.knotStartFrame)
        assertTrue(bassCurve.knotIntervalFrames > EqBandCurve.DEFAULT_KNOT_INTERVAL_FRAMES)
        assertTrue(bassCurve.knotCount in 2..DeckBlendProgram.MAX_EQ_KNOTS)
        assertTrue(bassCurve.knotFrameAt(bassCurve.knotCount - 1) >= window)

        // Every knot is a genuine EqCurve design of the automation's value at that knot's own frame,
        // quantized to the resolved interval (piecewise-constant by design). The two phases' ramps
        // form one continuous band curve, so each knot resolves against the ramp in force there.
        val ramps = plan.phases.mapNotNull { it.incomingEq?.rampFor(EqBand.BASS) }
        assertEquals(2, ramps.size)
        for (index in 0 until bassCurve.knotCount) {
            val frame = bassCurve.knotFrameAt(index)
            val ramp = ramps.lastOrNull { frame >= it.startFrame } ?: ramps.first()
            val expected = EqCurve.coefficientsFor(EqState(bass = ramp.valueAt(frame)), 48_000).bass
            assertEquals(expected, bassCurve.knotAt(index))
        }

        // A mid-curve lookup is the knot at or before it, never a freshly computed coefficient set.
        // (The incoming curve lives in the incoming deck's own space, so its frame 0 is its start.)
        val midFrame = window / 3
        val index = ((midFrame - bassCurve.knotStartFrame) / bassCurve.knotIntervalFrames).toInt()
        assertEquals(bassCurve.knotAt(index), bassCurve.coefficientsAt(midFrame))
        assertTrue(bassCurve.coefficientsAt(midFrame) != DeckEqCoefficients.IDENTITY.bass)
    }

    @Test
    fun `owning a control is carried through without touching the other curves`() {
        val start = 5_000_000L
        val window = 240_000L
        val plan = TransitionPlan(start, EasedCrossfadePattern.buildPhases(start, window))

        val plain = compiled(plan)
        val owned = compiled(plan, owned = mapOf(DeckId.DECK_2 to setOf(BlendControl.GAIN)))

        assertTrue(owned.programFor(DeckId.DECK_2)!!.isOwned(BlendControl.GAIN))
        assertTrue(!plain.programFor(DeckId.DECK_2)!!.isOwned(BlendControl.GAIN))
        // the mask never rewrites the committed curve itself (AD-34: mask is the sole override)
        assertEquals(
            plain.programFor(DeckId.DECK_2)!!.gain,
            owned.programFor(DeckId.DECK_2)!!.gain,
        )
        assertEquals(
            plain.programFor(DeckId.DECK_1)!!.gain,
            owned.programFor(DeckId.DECK_1)!!.gain,
        )
    }

    @Test
    fun `the longest supported window compiles within the bounded knot capacity`() {
        // 64 bars at 174 BPM is the longest selectable window: ~88.3 s -> ~4.24 M frames at 48 kHz.
        // Both decks' EQ curves must fit the bounded table by widening spacing, never by truncation.
        val start = 500_000L
        val window = 4_237_241L
        val plan = TransitionPlan(start, BassSwapPattern.buildPhases(start, window))
        val program = compiled(plan, preRoll = 7_200L)

        for (deckId in listOf(DeckId.DECK_1, DeckId.DECK_2)) {
            val deck = assertNotNull(program.programFor(deckId))
            assertEquals(setOf(EqBand.BASS), deck.eq.keys)
            val curve = deck.eq.getValue(EqBand.BASS)
            assertTrue(
                curve.knotCount in 2..DeckBlendProgram.MAX_EQ_KNOTS,
                "deck $deckId curve has ${curve.knotCount} knots",
            )
            // Still finer than the ~250 ms control-poll cadence the pre-7.4 EQ lane ran at.
            assertTrue(
                curve.knotIntervalFrames * 1000L / 48_000L <= 250L,
                "deck $deckId knot spacing ${curve.knotIntervalFrames} frames is coarser than the legacy cadence",
            )
        }

        // Gain curves are unaffected by the EQ spacing decision and stay exact.
        val playing = assertNotNull(program.programFor(DeckId.DECK_1))
        assertFloatEquals(1f, playing.gain.gainAt(start))
        assertFloatEquals(0f, playing.gain.gainAt(start + window))
    }

    @Test
    fun `compilation is deterministic`() {
        val start = 10_000L
        val plan = TransitionPlan(start, BassSwapPattern.buildPhases(start, 96_000L))
        val a = compiled(plan, preRoll = 4_800L)
        val b = compiled(plan, preRoll = 4_800L)
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
    }

    @Test
    fun `a plan the contract cannot represent is rejected with a reason, never thrown`() {
        val gapIncoming = TransitionPlan(
            startBoundaryFrame = 1_000L,
            phases = listOf(
                TransitionPhase(
                    startFrame = 1_000L,
                    outgoing = GainRamp(1_000L, 2_000L, 1f, 0.5f),
                    incoming = GainRamp(0L, 500L, 0f, 0.5f),
                ),
                TransitionPhase(
                    startFrame = 2_000L,
                    outgoing = GainRamp(2_000L, 3_000L, 0.5f, 0f),
                    incoming = GainRamp(1_500L, 2_000L, 0.5f, 1f), // 1_000-frame gap: not representable
                ),
            ),
        )
        val rejected = BlendProgramCompiler.compile(
            revision = 1L,
            plan = gapIncoming,
            preRollFrames = 0L,
            playingDeckId = DeckId.DECK_1,
            incomingDeckId = DeckId.DECK_2,
            playingOrigins = origins,
            incomingOrigins = origins,
        )
        assertTrue(rejected is BlendProgramCompiler.Result.Rejected, "expected rejection, got $rejected")
        assertTrue(rejected.reason.contains("incoming-deck gain"))
    }

    @Test
    fun `review 2026-11-07 - a shift that would swallow the plan start is rejected (gate-less program)`() {
        // The shift is both the incoming curve offset and half the gate arithmetic: a shift
        // >= the plan start makes the gate frame negative and would silently compile a program
        // with NO release - the held deck would never be released. The gate-less shape must be a
        // rejection, never a compiled record.
        val plan = TransitionPlan(1_000L, ClassicCrossfadePattern.buildPhases(1_000L, 10_000L))
        val rejected = BlendProgramCompiler.compile(
            revision = 1L,
            plan = plan,
            preRollFrames = 0L,
            incomingShiftFrames = 2_000L, // > plan start 1_000: gate would be -1_000
            playingDeckId = DeckId.DECK_1,
            incomingDeckId = DeckId.DECK_2,
            playingOrigins = origins,
            incomingOrigins = origins,
        )
        assertTrue(rejected is BlendProgramCompiler.Result.Rejected, "expected rejection, got $rejected")
        assertTrue(rejected.reason.contains("release gate would be swallowed"))
        // Exactly EQUAL is safe (gate at the first frame): stays compiled with gate = 0.
        val boundary = BlendProgramCompiler.compile(
            revision = 1L, plan = plan, preRollFrames = 0L, incomingShiftFrames = 1_000L,
            playingDeckId = DeckId.DECK_1, incomingDeckId = DeckId.DECK_2,
            playingOrigins = origins, incomingOrigins = origins,
        )
        assertTrue(boundary is BlendProgramCompiler.Result.Compiled)
        val gate = assertNotNull((boundary as BlendProgramCompiler.Result.Compiled).program.gate)
        assertEquals(0L, gate.frameInclusive)
    }

    @Test
    fun `negative pre-roll and a shared deck are rejected`() {
        val plan = TransitionPlan(1_000L, ClassicCrossfadePattern.buildPhases(1_000L, 10_000L))
        val negative = BlendProgramCompiler.compile(
            revision = 1L, plan = plan, preRollFrames = -1L,
            playingDeckId = DeckId.DECK_1, incomingDeckId = DeckId.DECK_2,
            playingOrigins = origins, incomingOrigins = origins,
        )
        assertTrue(negative is BlendProgramCompiler.Result.Rejected)

        val sameDeck = runCatching {
            BlendProgramCompiler.compile(
                revision = 1L, plan = plan, preRollFrames = 0L,
                playingDeckId = DeckId.DECK_1, incomingDeckId = DeckId.DECK_1,
                playingOrigins = origins, incomingOrigins = origins,
            )
        }
        // programmer error (not audio-path input): a hard failure is correct here
        assertTrue(sameDeck.isFailure)
    }
}
