package com.ocbpautomixer.core.audio

import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.EqBand
import com.ocbpautomixer.core.core.EqState
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Story 7.4 Task 1 (AD-29/AD-30/AD-31/AD-32/AD-33): the shared bounded blend-program contract.
 *
 * These are pure `commonMain`-behaviour tests — no engine, no controller. They pin the invariants
 * both render sinks must obey identically (AD-31: "sinks add no normalisation"), and the evaluation
 * semantics that must stay value-identical to [GainRamp]/[EqRamp] so Story 7.4 is delivery-only.
 */
class BlendProgramTest {

    private fun assertFloatEquals(expected: Float, actual: Float, tolerance: Float = 1e-6f) {
        assertTrue(
            abs(expected - actual) <= tolerance,
            "expected $expected but was $actual (tolerance $tolerance)",
        )
    }

    private fun audibleDeck(
        generation: Long = 0L,
        sourceOrigin: Long = 0L,
        audibleOrigin: Long = 0L,
        gain: GainPolyline = GainPolyline.of(longArrayOf(0L, 100L), floatArrayOf(0f, 1f)),
        eq: Map<EqBand, EqBandCurve> = emptyMap(),
        owned: Set<BlendControl> = emptySet(),
    ) = DeckBlendProgram(
        sourceGeneration = generation,
        sourceOriginFrames = sourceOrigin,
        audibleOriginFrames = audibleOrigin,
        gain = gain,
        eq = eq,
        ownedControls = owned,
    )

    // ---------------------------------------------------------------- GainPolyline semantics

    @Test
    fun `gain polyline holds before, interpolates inside, holds after - exactly GainRamp`() {
        val ramp = GainRamp(startFrame = 100L, endFrame = 200L, startGain = 0.2f, endGain = 0.9f)
        val polyline = GainPolyline.of(longArrayOf(100L, 200L), floatArrayOf(0.2f, 0.9f))

        for (frame in 0L..300L) {
            assertFloatEquals(ramp.gainAt(frame), polyline.gainAt(frame), tolerance = 1e-6f)
        }
        // spot-check the three regimes explicitly so a future refactor cannot pass by accident
        assertFloatEquals(0.2f, polyline.gainAt(0L))
        assertFloatEquals(0.2f, polyline.gainAt(100L))
        assertFloatEquals(0.55f, polyline.gainAt(150L))
        assertFloatEquals(0.9f, polyline.gainAt(200L))
        assertFloatEquals(0.9f, polyline.gainAt(10_000L))
    }

    @Test
    fun `gain polyline ofRamps joins contiguous value-continuous ramps into one curve`() {
        val rampA = GainRamp(0L, 100L, 1f, 0.5f)
        val rampB = GainRamp(100L, 300L, 0.5f, 0f)
        val polyline = GainPolyline.ofRamps(listOf(rampA, rampB))

        assertEquals(3, polyline.knotCount)
        assertEquals(0L, polyline.startFrame)
        assertEquals(300L, polyline.endFrame)
        assertEquals(1f, polyline.startGain)
        assertEquals(0f, polyline.endGain)

        for (frame in 0L..400L) {
            val expected = if (frame < 100L) rampA.gainAt(frame) else rampB.gainAt(frame)
            assertFloatEquals(expected, polyline.gainAt(frame), tolerance = 1e-6f)
        }
        // the join itself must be exactly the shared value, not a smoothed approximation
        assertFloatEquals(0.5f, polyline.gainAt(100L))
    }

    @Test
    fun `gain polyline rejects a gap between ramps`() {
        assertFailsWith<IllegalArgumentException> {
            GainPolyline.ofRamps(listOf(GainRamp(0L, 100L, 1f, 0.5f), GainRamp(150L, 300L, 0.5f, 0f)))
        }
    }

    @Test
    fun `gain polyline rejects a value discontinuity between ramps`() {
        assertFailsWith<IllegalArgumentException> {
            GainPolyline.ofRamps(listOf(GainRamp(0L, 100L, 1f, 0.5f), GainRamp(100L, 300L, 0.8f, 0f)))
        }
    }

    @Test
    fun `gain polyline is fail-closed on frames, gains and capacity`() {
        assertFailsWith<IllegalArgumentException>("size mismatch") {
            GainPolyline.of(longArrayOf(0L, 10L), floatArrayOf(1f))
        }
        assertFailsWith<IllegalArgumentException>("too few knots") {
            GainPolyline.of(longArrayOf(0L), floatArrayOf(1f))
        }
        assertFailsWith<IllegalArgumentException>("non-increasing frames") {
            GainPolyline.of(longArrayOf(10L, 10L), floatArrayOf(1f, 0f))
        }
        assertFailsWith<IllegalArgumentException>("negative frame") {
            GainPolyline.of(longArrayOf(-1L, 10L), floatArrayOf(1f, 0f))
        }
        assertFailsWith<IllegalArgumentException>("gain above 1") {
            GainPolyline.of(longArrayOf(0L, 10L), floatArrayOf(1.5f, 0f))
        }
        assertFailsWith<IllegalArgumentException>("NaN gain") {
            GainPolyline.of(longArrayOf(0L, 10L), floatArrayOf(Float.NaN, 0f))
        }

        val tooMany = (0..GainPolyline.MAX_GAIN_KNOTS).map { it.toLong() }.toLongArray()
        assertFailsWith<IllegalArgumentException>("capacity") {
            GainPolyline.of(tooMany, FloatArray(tooMany.size) { 0.5f })
        }
    }

    @Test
    fun `gain polyline copies its inputs so a caller cannot mutate an activated program`() {
        val frames = longArrayOf(0L, 100L)
        val gains = floatArrayOf(0f, 1f)
        val polyline = GainPolyline.of(frames, gains)

        frames[1] = 999L
        gains[1] = 0f

        assertEquals(100L, polyline.endFrame)
        assertFloatEquals(1f, polyline.gainAt(100L))
    }

    // ---------------------------------------------------------------- EqBandCurve

    @Test
    fun `eq band curve samples the ramp and looks coefficients up piecewise-constant`() {
        val ramp = EqRamp(startFrame = 0L, endFrame = 4_800L, startValue = 0.5f, endValue = 1f)
        val curve = EqBandCurve.sample(EqBand.BASS, listOf(ramp), sampleRateHz = 48_000)

        assertEquals(EqBand.BASS, curve.band)
        assertEquals(0L, curve.knotStartFrame)
        assertEquals(EqBandCurve.DEFAULT_KNOT_INTERVAL_FRAMES, curve.knotIntervalFrames)
        assertTrue(curve.knotCount >= 2)

        // knot 0 is the ramp's start value; the last sampled knot is the value at that frame
        val expectedStart = EqCurve.coefficientsFor(EqState(bass = 0.5f), 48_000).bass
        assertEquals(expectedStart, curve.knotAt(0))

        // piecewise-CONSTANT: frame 1_200 lies in knot bucket 2 (frames 960..1_439), so it evaluates
        // the value sampled at the bucket's own knot frame (960) — not the value at 1_200 itself.
        assertEquals(2L, 1_200L / EqBandCurve.DEFAULT_KNOT_INTERVAL_FRAMES)
        val expectedBucketTwo = EqCurve.coefficientsFor(
            EqState(bass = ramp.valueAt(curve.knotFrameAt(2))),
            48_000,
        ).bass
        assertEquals(expectedBucketTwo, curve.coefficientsAt(1_200L))

        // piecewise-constant: every frame inside one knot bucket yields the same coefficients
        assertEquals(curve.knotAt(2), curve.coefficientsAt(curve.knotFrameAt(2)))
        assertEquals(curve.knotAt(2), curve.coefficientsAt(curve.knotFrameAt(3) - 1L))
    }

    @Test
    fun `eq band curve holds the first and last knot outside the span`() {
        val ramp = EqRamp(1_000L, 2_000L, 0.2f, 0.8f)
        val curve = EqBandCurve.sample(EqBand.TREBLE, listOf(ramp), sampleRateHz = 48_000)

        assertEquals(curve.knotAt(0), curve.coefficientsAt(0L))
        assertEquals(curve.knotAt(0), curve.coefficientsAt(999L))
        assertEquals(curve.knotAt(curve.knotCount - 1), curve.coefficientsAt(10_000_000L))
    }

    @Test
    fun `eq band curve is fail-closed on interval, empty knots and capacity`() {
        assertFailsWith<IllegalArgumentException>("non-positive interval") {
            EqBandCurve(EqBand.BASS, 0L, 0L, listOf(BiquadCoefficients.IDENTITY))
        }
        assertFailsWith<IllegalArgumentException>("empty knots") {
            EqBandCurve(EqBand.BASS, 0L, 480L, emptyList())
        }
        assertFailsWith<IllegalArgumentException>("negative start") {
            EqBandCurve(EqBand.BASS, -1L, 480L, listOf(BiquadCoefficients.IDENTITY))
        }
        assertFailsWith<IllegalArgumentException>("too many knots") {
            EqBandCurve(
                EqBand.BASS,
                0L,
                480L,
                List(DeckBlendProgram.MAX_EQ_KNOTS + 1) { BiquadCoefficients.IDENTITY },
            )
        }
        assertFailsWith<IllegalArgumentException>("non-finite coefficient") {
            EqBandCurve(
                EqBand.BASS,
                0L,
                480L,
                listOf(BiquadCoefficients(Float.NaN, 0f, 0f, 0f, 0f)),
            )
        }
    }

    @Test
    fun `eq band curve sampling is deterministic - same input, same coefficients`() {
        val ramp = EqRamp(0L, 9_600L, 0.1f, 0.95f)
        val a = EqBandCurve.sample(EqBand.MID, listOf(ramp), 48_000)
        val b = EqBandCurve.sample(EqBand.MID, listOf(ramp), 48_000)
        assertEquals(a, b)
    }

    // ---------------------------------------------------------------- BlendProgram / DeckBlendProgram

    @Test
    fun `blend program requires a positive revision and at least one deck`() {
        assertFailsWith<IllegalArgumentException>("revision 0") {
            BlendProgram(revision = 0L, decks = mapOf(DeckId.DECK_1 to audibleDeck()))
        }
        assertFailsWith<IllegalArgumentException>("no decks") {
            BlendProgram(revision = 1L)
        }
    }

    @Test
    fun `release gate must reference a deck that has a program in the same revision`() {
        assertFailsWith<IllegalArgumentException> {
            BlendProgram(
                revision = 1L,
                gate = ReleaseGate(DeckId.DECK_2, 0L),
                decks = mapOf(DeckId.DECK_1 to audibleDeck()),
            )
        }
        assertFailsWith<IllegalArgumentException>("negative gate frame") {
            BlendProgram(
                revision = 1L,
                gate = ReleaseGate(DeckId.DECK_1, -1L),
                decks = mapOf(DeckId.DECK_1 to audibleDeck()),
            )
        }
        val valid = BlendProgram(
            revision = 1L,
            gate = ReleaseGate(DeckId.DECK_1, 42L),
            decks = mapOf(DeckId.DECK_1 to audibleDeck()),
        )
        assertEquals(42L, valid.gate?.frameInclusive)
        assertNotNull(valid.programFor(DeckId.DECK_1))
        assertNull(valid.programFor(DeckId.DECK_2))
    }

    @Test
    fun `deck program rejects negative origins and mismatched eq keys`() {
        assertFailsWith<IllegalArgumentException>("negative generation") { audibleDeck(generation = -1L) }
        assertFailsWith<IllegalArgumentException>("negative source origin") { audibleDeck(sourceOrigin = -1L) }
        assertFailsWith<IllegalArgumentException>("negative audible origin") { audibleDeck(audibleOrigin = -1L) }

        val curve = EqBandCurve.sample(
            EqBand.BASS,
            listOf(EqRamp(0L, 480L, 0.5f, 1f)),
            48_000,
        )
        assertFailsWith<IllegalArgumentException>("key/band mismatch") {
            audibleDeck(eq = mapOf(EqBand.MID to curve))
        }
    }

    @Test
    fun `ownership mask is the only override representation`() {
        val deck = audibleDeck(owned = setOf(BlendControl.GAIN, BlendControl.EQ_BASS))
        assertTrue(deck.isOwned(BlendControl.GAIN))
        assertTrue(deck.isOwned(BlendControl.EQ_BASS))
        assertTrue(!deck.isOwned(BlendControl.EQ_MID))
        assertEquals(BlendControl.EQ_TREBLE, BlendControl.forBand(EqBand.TREBLE))

        // a mask flip produces a different deck program but keeps the same gain curve identity
        val flipped = deck.copyMask(owned = setOf(BlendControl.EQ_MID))
        assertEquals(deck.gain, flipped.gain)
        assertTrue(!flipped.isOwned(BlendControl.GAIN))
        assertTrue(flipped.isOwned(BlendControl.EQ_MID))
    }

    // ---------------------------------------------------------------- BlendOutcome

    @Test
    fun `blend outcome precedence is fixed and strongest wins`() {
        assertEquals(BlendOutcome.STALLED, BlendOutcome.strongest(listOf(BlendOutcome.NOT_READY, BlendOutcome.STALLED)))
        assertEquals(BlendOutcome.LATE, BlendOutcome.strongest(listOf(BlendOutcome.STALLED, BlendOutcome.LATE)))
        assertEquals(BlendOutcome.REACHED, BlendOutcome.strongest(listOf(BlendOutcome.LATE, BlendOutcome.REACHED)))
        assertEquals(BlendOutcome.EOS, BlendOutcome.strongest(listOf(BlendOutcome.REACHED, BlendOutcome.EOS)))
        assertEquals(BlendOutcome.CANCELLED, BlendOutcome.strongest(listOf(BlendOutcome.EOS, BlendOutcome.CANCELLED)))
        assertEquals(
            BlendOutcome.COMPLETED,
            BlendOutcome.strongest(listOf(BlendOutcome.NOT_READY, BlendOutcome.REACHED, BlendOutcome.COMPLETED)),
        )
        assertEquals(BlendOutcome.NOT_READY, BlendOutcome.strongest(emptyList()))

        assertTrue(BlendOutcome.isTerminal(BlendOutcome.CANCELLED))
        assertTrue(BlendOutcome.isTerminal(BlendOutcome.COMPLETED))
        assertTrue(!BlendOutcome.isTerminal(BlendOutcome.REACHED))
        assertTrue(!BlendOutcome.isTerminal(BlendOutcome.EOS))
    }

    // ---------------------------------------------------------------- golden vector

    @Test
    fun `golden vector - the shared program evaluates identically everywhere`() {
        // A two-phase incoming fade (pre-roll hold, then a fade) plus a single-phase outgoing fade.
        // This is the vector Task 4 (desktop) and Task 5 (native) must reproduce byte-for-byte.
        val incoming = GainPolyline.ofRamps(
            listOf(
                GainRamp(1_000L, 2_000L, 0f, 0f), // held silent through the pre-roll
                GainRamp(2_000L, 6_000L, 0f, 1f), // audible blend
            ),
        )
        val outgoing = GainPolyline.ofRamps(listOf(GainRamp(1_000L, 6_000L, 1f, 0f)))
        val program = BlendProgram(
            revision = 7L,
            gate = ReleaseGate(DeckId.DECK_1, 1_000L),
            decks = mapOf(
                DeckId.DECK_1 to audibleDeck(
                    generation = 3L,
                    sourceOrigin = 4_800L,
                    audibleOrigin = 240L,
                    gain = outgoing,
                ),
                DeckId.DECK_2 to audibleDeck(
                    generation = 9L,
                    sourceOrigin = 96_000L,
                    audibleOrigin = 0L,
                    gain = incoming,
                ),
            ),
        )

        val deck2 = program.programFor(DeckId.DECK_2)!!
        assertEquals(
            listOf<Pair<Long, Float>>(
                0L to 0f,
                1_000L to 0f,
                2_000L to 0f,
                3_000L to 0.25f,
                4_000L to 0.5f,
                6_000L to 1f,
                9_999L to 1f,
            ),
            listOf(0L, 1_000L, 2_000L, 3_000L, 4_000L, 6_000L, 9_999L).map { it to deck2.gain.gainAt(it) },
        )

        val deck1 = program.programFor(DeckId.DECK_1)!!
        assertEquals(
            listOf(1f, 0.8f, 0.6f, 0.4f, 0.2f, 0f),
            listOf(1_000L, 2_000L, 3_000L, 4_000L, 5_000L, 6_000L).map { deck1.gain.gainAt(it) },
        )

        // Whole-program equality is revision + gate + decks, so a re-compiled identical program
        // must compare equal (that is what makes "no spurious republish" testable).
        val recompiled = BlendProgram(
            revision = 7L,
            gate = ReleaseGate(DeckId.DECK_1, 1_000L),
            decks = program.decks,
        )
        assertEquals(program, recompiled)
        assertEquals(program.hashCode(), recompiled.hashCode())

        val nextRevision = BlendProgram(revision = 8L, gate = program.gate, decks = program.decks)
        assertTrue(program != nextRevision, "a revision bump must never compare equal")
    }
}

/** Test-only helper: the same deck program with a different ownership mask (AD-34 mask flip). */
private fun DeckBlendProgram.copyMask(owned: Set<BlendControl>): DeckBlendProgram = DeckBlendProgram(
    sourceGeneration = sourceGeneration,
    sourceOriginFrames = sourceOriginFrames,
    audibleOriginFrames = audibleOriginFrames,
    gain = gain,
    eq = eq,
    ownedControls = owned,
)
