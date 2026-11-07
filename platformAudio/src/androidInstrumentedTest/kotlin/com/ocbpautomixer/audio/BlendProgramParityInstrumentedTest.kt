package com.ocbpautomixer.audio

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ocbpautomixer.core.audio.BiquadState
import com.ocbpautomixer.core.audio.BlendControl
import com.ocbpautomixer.core.audio.BlendOutcome
import com.ocbpautomixer.core.audio.BlendProgram
import com.ocbpautomixer.core.audio.DeckBlendProgram
import com.ocbpautomixer.core.audio.DeckProgramFeedback
import com.ocbpautomixer.core.audio.EqBandCurve
import com.ocbpautomixer.core.audio.EqCurve
import com.ocbpautomixer.core.audio.GainPolyline
import com.ocbpautomixer.core.audio.GainRamp
import com.ocbpautomixer.core.audio.ProgramActivation
import com.ocbpautomixer.core.audio.ReleaseGate
import com.ocbpautomixer.core.audio.RenderSnapshot
import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.EqBand
import com.ocbpautomixer.core.core.EqState
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Story 7.4, Task 5 (AD-29/AD-30/AD-31/AD-32/AD-33/AD-34): the Oboe/JNI native engine as the
 * executor of a committed [BlendProgram], pinned to the SAME shared-core golden evaluators the
 * desktop writer path uses ([GainPolyline.gainAt], [EqBandCurve.coefficientsAt] +
 * [BiquadState.process]).
 *
 * Why this file exists: `OboeAudioEngine` has no synchronous mix seam (see
 * `OboeAudioEngineInstrumentedTest`'s class KDoc), so the only way to prove the native path makes
 * the same decisions as `DesktopAudioEngine` is to render real audio through the real callback and
 * measure the captured PCM. Each test uses the existing diagnostic capture
 * ([OboeAudioEngine.configureDiagnosticCapture]/[OboeAudioEngine.readDiagnosticPcm]) with a
 * constant/synthetic decoded source at identity master/crossfader/tempo and an identity EQ
 * everywhere the test does not deliberately drive a band, so a captured sample is exactly
 * `source * committedGain` (or the committed EQ cascade's output). Launching the program BEFORE
 * `start()` is what makes the frame coordinates deterministic: the deck's audible position begins
 * at 0 on the capture's first callback.
 *
 * Scope boundaries, stated so this file cannot be read as more than it is:
 * - Content correctness of the decode/stretch stage is not under test (Story 2.17's disclosed
 *   limitation); the sources here are synthetic constants/sine pushed into the decode ring.
 * - `DeckProgramFeedback.sourcePositionFrames` is expected to be ABSENT on Android: AD-30 forbids
 *   reconstructing it from the audible position, and this engine keeps no source-rate integral.
 *   That absence is asserted, not papered over.
 * - At authoring time no Android device was attached to this machine, so this file was compiled but
 *   NOT executed. Story 7.4 records the instrumented/Fold7 evidence as **unperformed** — never as
 *   a pass. Run it with:
 *   `.\gradlew.bat :platformAudio:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=com.ocbpautomixer.audio.BlendProgramParityInstrumentedTest'`
 */
@RunWith(AndroidJUnit4::class)
class BlendProgramParityInstrumentedTest {

    private lateinit var engine: OboeAudioEngine

    @Before
    fun setUp() {
        engine = OboeAudioEngine()
    }

    @After
    fun tearDown() {
        // Same guard and ordering rationale as OboeAudioEngineInstrumentedTest: the native engine is
        // a process-wide singleton, so every test must leave both decks clear and the stream closed.
        if (!::engine.isInitialized) return
        engine.clearDecodedTrackSource(DeckId.DECK_1)
        engine.clearDecodedTrackSource(DeckId.DECK_2)
        engine.stop()
        // Diagnostic memory is not part of the stream lifecycle; release it explicitly.
        engine.configureDiagnosticCapture(0)
    }

    // --- AC-1/AD-30: one activation call, one feedback record, genuine origins echoed back ---------

    @Test
    fun wholeProgramActivationEchoesRevisionGenerationAndPairedOrigins() {
        pushConstant(DeckId.DECK_1, FRAMES_2_5S, 0.5f)
        // A load/engage is the generation event (AD-30); read it AFTER engaging, exactly as control
        // does, so the committed program describes the stream that will actually render.
        engine.useDecodedTrackSource(DeckId.DECK_1)
        val entry = deckEntry(
            deck = DeckId.DECK_1,
            gain = GainPolyline.of(longArrayOf(0L, 2_000_000L), floatArrayOf(1f, 1f)),
            sourceOriginFrames = 4_096L,
            audibleOriginFrames = 0L,
        )
        assertActivated(REVISION, BlendProgram(REVISION, decks = mapOf(DeckId.DECK_1 to entry)))
        startEngine()

        waitUntil(timeoutMs = 8_000L) {
            (engine.readBlendFeedback(DeckId.DECK_1)?.audiblePositionFrames ?: 0L) > 0L
        }
        val feedback = requireFeedback(DeckId.DECK_1, "an activated program must publish evidence")
        assertEquals("feedback must correlate with the activated revision", REVISION, feedback.revision)
        assertEquals("the committed generation is the deck's own", entry.sourceGeneration, feedback.sourceGeneration)
        assertEquals("the genuine source origin is echoed, never re-derived", 4_096L, feedback.sourceOriginFrames)
        assertEquals("the genuine audible origin is echoed", 0L, feedback.audibleOriginFrames)
        assertEquals("no gate here: nothing has been released", null, feedback.releaseFrame)
        assertEquals("nothing has completed yet", null, feedback.completedAtFrame)
        assertTrue("the program is armed but has not completed: ${feedback.outcome}", feedback.outcome == BlendOutcome.NOT_READY)
        // AD-30: this engine serves no genuine source position; absence is the honest answer.
        assertNull("Android must report an ABSENT source position, never a scaled guess", feedback.sourcePositionFrames)
        assertNear(1f, feedback.rateEpoch, 1e-6f, "rate epoch is the committed identity tempo")
    }

    // --- AC-1/AC-2: the release lands on its exact committed frame, mid-buffer --------------------

    @Test
    fun aCommittedReleaseGateReleasesTheGatedDeckAtTheExactFrame() {
        val gateFrame = 12_000L
        val ownerLevel = 0.5f
        val gatedLevel = 0.25f
        pushConstant(DeckId.DECK_1, FRAMES_2_5S, ownerLevel)
        pushConstant(DeckId.DECK_2, FRAMES_2_5S, gatedLevel)
        engine.useDecodedTrackSource(DeckId.DECK_1)
        engine.useDecodedTrackSource(DeckId.DECK_2)
        val decks = mapOf(
            // The gate owner advances (which is what releases the other deck) but is silenced by
            // its own committed curve, so any non-zero captured sample can only be the gated deck.
            DeckId.DECK_1 to deckEntry(DeckId.DECK_1, GainPolyline.constant(0L, 0f)),
            DeckId.DECK_2 to deckEntry(DeckId.DECK_2, GainPolyline.of(longArrayOf(0L, 2_000_000L), floatArrayOf(1f, 1f))),
        )
        engine.configureDiagnosticCapture(48_000 * 4)
        assertActivated(REVISION, BlendProgram(REVISION, ReleaseGate(DeckId.DECK_1, gateFrame), decks))
        startEngine()
        val starvationBaseline = engine.stubUnderrunCount()

        waitUntil(timeoutMs = 8_000L) { engine.audiblePositionFrames(DeckId.DECK_1) > gateFrame + 8_000L }

        val gated = requireFeedback(DeckId.DECK_2, "the gated deck must report evidence")
        assertEquals("the OBSERVED release frame is the committed one", gateFrame, gated.releaseFrame)
        assertEquals("a gate observed at its own frame is REACHED", BlendOutcome.REACHED, gated.outcome)
        assertEquals(REVISION, gated.revision)
        assertEquals("no engine-side starvation may muddy the frame mapping", starvationBaseline, engine.stubUnderrunCount())

        engine.stop()
        val capture = capture()
        assertEquals("the capture must not have overflowed", 0L, capture.telemetry[1])
        val zero = capture.baseIndexForAudibleZero(DeckId.DECK_1)
        assertEquals("premise: the gate owner starts from a genuine zero origin", 0L, capture.telemetry[4])

        // Everything strictly before the committed frame is silent (nothing is moved earlier by a
        // mid-buffer release)...
        for (frame in 0L until gateFrame) {
            assertNear(0f, capture.pcm[(zero + frame.toInt()) * CHANNELS], SILENCE_TOLERANCE, "pre-release frame $frame")
        }
        // ...and the very next audible frame is the gated deck's audio, at its own level.
        assertNear(gatedLevel, capture.pcm[(zero + gateFrame.toInt()) * CHANNELS], LEVEL_TOLERANCE, "release frame $gateFrame")
        assertNear(gatedLevel, capture.pcm[(zero + gateFrame.toInt() + 64) * CHANNELS], LEVEL_TOLERANCE, "post-release frame")
    }

    // --- AC-1/AD-31: the native gain evaluator IS the shared-core golden evaluator -----------------

    @Test
    fun evaluatedGainPcmMatchesTheSharedKotlinGoldenVector() {
        val source = 0.5f
        pushConstant(DeckId.DECK_1, FRAMES_2_5S, source)
        engine.useDecodedTrackSource(DeckId.DECK_1)
        // Interpolate up, then down: both the interpolating and the holding semantics are exercised.
        val gain = GainPolyline.of(
            longArrayOf(0L, 9_600L, 19_200L, 24_000L),
            floatArrayOf(0f, 1f, 0.25f, 0.25f),
        )
        engine.configureDiagnosticCapture(48_000 * 2)
        assertActivated(REVISION, BlendProgram(REVISION, decks = mapOf(DeckId.DECK_1 to deckEntry(DeckId.DECK_1, gain))))
        startEngine()
        val starvationBaseline = engine.stubUnderrunCount()

        waitUntil(timeoutMs = 8_000L) { engine.audiblePositionFrames(DeckId.DECK_1) > 26_000L }
        assertEquals("no engine-side starvation may shift the audible frame mapping", starvationBaseline, engine.stubUnderrunCount())
        engine.stop()

        val capture = capture()
        val zero = capture.baseIndexForAudibleZero(DeckId.DECK_1)
        // Includes both sides of each knot, so a one-frame interpolation error cannot hide.
        for (frame in listOf(0L, 1L, 2L, 97L, 4_800L, 9_599L, 9_600L, 9_601L, 14_400L, 19_200L, 24_000L, 26_000L)) {
            val expected = source * gain.gainAt(frame)
            val actual = capture.pcm[(zero + frame.toInt()) * CHANNELS]
            assertNear(expected, actual, 1e-4f, "audible frame $frame must equal the shared-core polyline")
        }
    }

    // --- AC-1/AD-31: the native EQ lookup/filter IS the shared-core golden evaluator ---------------

    @Test
    fun eqCurvePcmMatchesTheSharedKotlinBiquadGoldenVector() {
        val frames = 24_000
        val input = FloatArray(frames * CHANNELS) { index ->
            val n = index / CHANNELS
            (0.3 * sin(2.0 * PI * n * 220.0 / 48_000.0)).toFloat()
        }
        pushFrames(DeckId.DECK_1, input, frames)
        engine.useDecodedTrackSource(DeckId.DECK_1)
        // A single constant knot: the native side must index the table and run the SAME
        // Direct-Form-I cascade sharedCore's BiquadState implements.
        val coefficients = EqCurve.coefficientsFor(EqState(bass = 0.85f), 48_000).bass
        val curve = EqBandCurve(
            band = EqBand.BASS,
            knotStartFrame = 0L,
            knotIntervalFrames = EqBandCurve.DEFAULT_KNOT_INTERVAL_FRAMES,
            knots = listOf(coefficients),
        )
        val gain = GainPolyline.of(longArrayOf(0L, 2_000_000L), floatArrayOf(1f, 1f))
        engine.configureDiagnosticCapture(48_000 * 2)
        assertActivated(
            REVISION,
            BlendProgram(
                REVISION,
                decks = mapOf(
                    DeckId.DECK_1 to deckEntry(DeckId.DECK_1, gain, eq = mapOf(EqBand.BASS to curve)),
                ),
            ),
        )
        startEngine()

        waitUntil(timeoutMs = 8_000L) { engine.audiblePositionFrames(DeckId.DECK_1) > 14_000L }
        engine.stop()

        val captured = capture()
        assertEquals("the capture must not have overflowed", 0L, captured.telemetry[1])
        val zero = captured.baseIndexForAudibleZero(DeckId.DECK_1)
        // Mid/treble are absent from the program, so they use the identity legacy cascade: the
        // expected output is exactly ONE bass biquad over the source samples.
        val filter = BiquadState()
        var worst = 0f
        var worstAt = 0
        for (n in 0 until 12_000) {
            val expected = filter.process(coefficients, input[n * CHANNELS])
            val actual = captured.pcm[(zero + n) * CHANNELS]
            val deviation = abs(expected - actual)
            if (deviation > worst) {
                worst = deviation
                worstAt = n
            }
        }
        assertTrue(
            "native EQ cascade must match sharedCore's BiquadState (worst deviation $worst at frame $worstAt)",
            worst < 1e-3f,
        )
    }

    // --- AC-3/AD-32: cancellation latches; it never un-mutes a faded deck --------------------------

    @Test
    fun cancellingAProgramLatchesTheLastEvaluatedGainAndNeverUnMutes() {
        val source = 0.5f
        pushConstant(DeckId.DECK_1, FRAMES_2_5S, source)
        engine.useDecodedTrackSource(DeckId.DECK_1)
        // Reaches its floor at 4 800 frames and holds it, so the latch value at any cancel after
        // that point is exactly 0.1 - no reliance on when the cancellation observably lands.
        val gain = GainPolyline.of(longArrayOf(0L, 4_800L, 19_200L), floatArrayOf(1f, 0.1f, 0.1f))
        engine.configureDiagnosticCapture(48_000 * 2)
        assertActivated(REVISION, BlendProgram(REVISION, decks = mapOf(DeckId.DECK_1 to deckEntry(DeckId.DECK_1, gain))))
        startEngine()

        waitUntil(timeoutMs = 8_000L) { engine.audiblePositionFrames(DeckId.DECK_1) > 9_600L }
        engine.cancelBlendProgram(DeckId.DECK_1) // single-deck program ⇒ the whole record is withdrawn
        waitUntil(timeoutMs = 4_000L) {
            engine.readBlendFeedback(DeckId.DECK_1)?.outcome == BlendOutcome.CANCELLED
        }
        engine.stop()

        val capture = capture()
        val zero = capture.baseIndexForAudibleZero(DeckId.DECK_1)
        for (frame in 8_000L until 10_000L) {
            assertNear(
                source * 0.1f,
                capture.pcm[(zero + frame.toInt()) * CHANNELS],
                2e-3f,
                "cancelled frame $frame must hold the last evaluated gain, never return to identity",
            )
        }
    }

    // --- AC-2/AD-30: a source discontinuity invalidates the program -------------------------------

    @Test
    fun aSeekInvalidatesTheCommittedProgramAndRestoresIdentityGain() {
        val source = 0.5f
        pushConstant(DeckId.DECK_1, FRAMES_2_5S, source)
        engine.useDecodedTrackSource(DeckId.DECK_1)
        val gain = GainPolyline.of(longArrayOf(0L, 2_000_000L), floatArrayOf(0f, 0f))
        engine.configureDiagnosticCapture(48_000 * 2)
        assertActivated(REVISION, BlendProgram(REVISION, decks = mapOf(DeckId.DECK_1 to deckEntry(DeckId.DECK_1, gain))))
        startEngine()

        waitUntil(timeoutMs = 8_000L) { engine.audiblePositionFrames(DeckId.DECK_1) > 4_800L }
        engine.seekResetDeckPosition(DeckId.DECK_1, 0L)
        pushConstant(DeckId.DECK_1, FRAMES_2S, source)
        waitUntil(timeoutMs = 4_000L) {
            engine.readBlendFeedback(DeckId.DECK_1)?.outcome == BlendOutcome.CANCELLED
        }
        waitUntil(timeoutMs = 4_000L) { engine.audiblePositionFrames(DeckId.DECK_1) > 4_800L }
        engine.stop()

        val capture = capture()
        val zero = capture.baseIndexForAudibleZero(DeckId.DECK_1)
        // Before the seek the committed program held the deck silent (proving it WAS executing)...
        for (frame in 0L until 2_000L) {
            assertNear(0f, capture.pcm[(zero + frame.toInt()) * CHANNELS], SILENCE_TOLERANCE, "pre-seek frame $frame")
        }
        // ...and after it the new stream is audible at identity: a repositioned source is never
        // stuck at the faded gain of the audio it replaced.
        val lastFrame = capture.pcm.size / CHANNELS
        for (frame in (lastFrame - 2_000) until lastFrame) {
            assertNear(source, capture.pcm[frame * CHANNELS], 1e-3f, "post-seek frame $frame")
        }
    }

    // --- AC-5: an unusable program is reported, never silently dropped ----------------------------

    @Test
    fun aProgramCompiledAgainstAStaleGenerationIsRejectedAndLeavesTheDeckAudible() {
        val source = 0.5f
        engine.useDecodedTrackSource(DeckId.DECK_1)
        val stale = DeckBlendProgram(
            sourceGeneration = engine.deckSourceGeneration(DeckId.DECK_1),
            sourceOriginFrames = 0L,
            audibleOriginFrames = 0L,
            gain = GainPolyline.constant(0L, 0f),
        )
        // A reload/re-engage is the AD-30 discontinuity: the program above no longer describes this
        // stream, so activation must fail closed rather than applying stale curves.
        engine.clearDecodedTrackSource(DeckId.DECK_1)
        engine.useDecodedTrackSource(DeckId.DECK_1)
        pushConstant(DeckId.DECK_1, FRAMES_2_5S, source)
        engine.configureDiagnosticCapture(48_000 * 2)

        val activation = engine.activateBlendProgram(BlendProgram(REVISION, decks = mapOf(DeckId.DECK_1 to stale)))
        assertTrue("a stale generation must be rejected, got $activation", activation is ProgramActivation.Rejected)

        startEngine()
        waitUntil(timeoutMs = 8_000L) { engine.audiblePositionFrames(DeckId.DECK_1) > 4_800L }
        assertNull("a rejected program must produce no evidence", engine.readBlendFeedback(DeckId.DECK_1))
        engine.stop()

        val capture = capture()
        val zero = capture.baseIndexForAudibleZero(DeckId.DECK_1)
        for (frame in 0L until 4_000L) {
            assertNear(source, capture.pcm[(zero + frame.toInt()) * CHANNELS], 1e-3f, "identity frame $frame")
        }
    }

    // --- AC-4/AD-34: a user-owned control masks the committed curve -------------------------------

    @Test
    fun aUserOwnedGainMasksTheProgramCurveOnTheNativePath() {
        val source = 0.5f
        val userGain = 0.6f
        pushConstant(DeckId.DECK_1, FRAMES_2_5S, source)
        engine.useDecodedTrackSource(DeckId.DECK_1)
        engine.configureDiagnosticCapture(48_000 * 2)
        assertActivated(
            REVISION,
            BlendProgram(
                REVISION,
                decks = mapOf(
                    DeckId.DECK_1 to deckEntry(
                        DeckId.DECK_1,
                        GainPolyline.constant(0L, 0f),
                        owned = setOf(BlendControl.GAIN),
                    ),
                ),
            ),
        )
        // The user's authoritative value arrives through the ordinary snapshot channel; the program
        // curve (0.0) must be inert, never multiplied with it.
        engine.publish(RenderSnapshot(envelopes = mapOf(DeckId.DECK_1 to GainRamp(0L, 1L, userGain, userGain))))
        startEngine()

        waitUntil(timeoutMs = 8_000L) { engine.audiblePositionFrames(DeckId.DECK_1) > 4_800L }
        engine.stop()

        val capture = capture()
        val zero = capture.baseIndexForAudibleZero(DeckId.DECK_1)
        for (frame in 0L until 4_000L) {
            assertNear(
                source * userGain,
                capture.pcm[(zero + frame.toInt()) * CHANNELS],
                1e-3f,
                "masked frame $frame must use the user value only",
            )
        }
    }

    // --- helpers ----------------------------------------------------------------------------------

    /** One deck's entry with the deck's CURRENT generation and caller-supplied genuine origins. */
    private fun deckEntry(
        deck: DeckId,
        gain: GainPolyline,
        eq: Map<EqBand, EqBandCurve> = emptyMap(),
        owned: Set<BlendControl> = emptySet(),
        sourceOriginFrames: Long = 0L,
        audibleOriginFrames: Long = 0L,
    ): DeckBlendProgram = DeckBlendProgram(
        sourceGeneration = engine.deckSourceGeneration(deck),
        sourceOriginFrames = sourceOriginFrames,
        audibleOriginFrames = audibleOriginFrames,
        gain = gain,
        eq = eq,
        ownedControls = owned,
    )

    private fun assertActivated(revision: Long, program: BlendProgram) {
        assertEquals(
            "activation must be accepted for a genuine, in-capacity program",
            ProgramActivation.Activated(revision),
            engine.activateBlendProgram(program),
        )
    }

    /**
     * Reads one deck's blend evidence, failing with [message] when the engine published none.
     * (`org.junit.Assert.assertNotNull` returns `Unit`, so it cannot be used as an expression.)
     */
    private fun requireFeedback(deck: DeckId, message: String): DeckProgramFeedback {
        val evidence = engine.readBlendFeedback(deck)
        assertNotNull(message, evidence)
        return requireNotNull(evidence) { message }
    }

    private fun startEngine() {
        engine.start()
        assertEquals("native openStream/requestStart must report the Oboe OK result", 0, engine.lastOpenResultCode)
        assertEquals("AD-15: the sink must be anchored at 48 kHz", 48_000, engine.sampleRate())
    }

    /** Immutable view of one stopped diagnostic capture. */
    private class Capture(val pcm: FloatArray, val telemetry: LongArray) {
        /**
         * Capture frame index of THIS deck's audible frame 0.
         *
         * `telemetry` is `[captureStartMasterFrame, overflow, firstMasterDeck1, firstMasterDeck2,
         * firstPositionDeck1, firstPositionDeck2]`; a deck's audible position `p` therefore maps to
         * `(firstMaster - captureStart) + (p - firstPosition)`. Frame coordinates are exact because
         * the capture is written from the same callback buffer the render side produced.
         */
        fun baseIndexForAudibleZero(deck: DeckId): Int {
            val slot = if (deck == DeckId.DECK_1) 0 else 1
            val firstMaster = telemetry[2 + slot]
            val firstPosition = telemetry[4 + slot]
            check(firstMaster >= 0L && firstPosition >= 0L) {
                "$deck never sounded in this capture (telemetry=${telemetry.toList()}) - the test cannot " +
                    "map audible frames to captured PCM"
            }
            val index = firstMaster - telemetry[0] - firstPosition
            check(index >= 0L) { "implausible capture mapping for $deck: index=$index (telemetry=${telemetry.toList()})" }
            return index.toInt()
        }
    }

    /** Reads the diagnostic PCM/telemetry. Requires a stopped engine (the native capture is read-only
     *  while stopped by contract). */
    private fun capture(): Capture {
        val pcm = engine.readDiagnosticPcm()
        val telemetry = engine.readDiagnosticTelemetry()
        check(pcm.isNotEmpty()) { "diagnostic capture is empty - configureDiagnosticCapture must precede start()" }
        check(telemetry.size >= 6) { "unexpected diagnostic telemetry shape: ${telemetry.toList()}" }
        return Capture(pcm, telemetry)
    }

    private fun assertNear(expected: Float, actual: Float, tolerance: Float, what: String) {
        assertTrue("$what: expected $expected but was $actual (tolerance $tolerance)", abs(expected - actual) <= tolerance)
    }

    private fun pushConstant(deck: DeckId, frames: Int, value: Float) {
        pushFrames(deck, FloatArray(frames * CHANNELS) { value }, frames)
    }

    /**
     * Pushes [frames] interleaved stereo frames into [deck]'s decode ring, mirroring `Deck.kt`'s own
     * decode-ahead push loop (push a chunk; back off briefly when the ring reports full).
     */
    private fun pushFrames(deck: DeckId, data: FloatArray, frames: Int) {
        var offsetFrames = 0
        var backoffAttempts = 0
        while (offsetFrames < frames && backoffAttempts < MAX_BACKOFF_ATTEMPTS) {
            val framesThisCall = minOf(CHUNK_FRAMES, frames - offsetFrames)
            val slice = data.copyOfRange(offsetFrames * CHANNELS, (offsetFrames + framesThisCall) * CHANNELS)
            val accepted = engine.pushDecodedFrames(deck, slice, framesThisCall)
            if (accepted > 0) {
                offsetFrames += accepted
                backoffAttempts = 0
            } else {
                backoffAttempts++
                Thread.sleep(BACKOFF_MS)
            }
        }
        check(offsetFrames == frames) {
            "pushFrames($deck) only pushed $offsetFrames/$frames frames before giving up - ring stayed full"
        }
    }

    /** Bounded poll (real device audio timing is not deterministic to the millisecond). */
    private fun waitUntil(timeoutMs: Long = 5_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20L)
        }
        assertTrue("condition not met within ${timeoutMs}ms", condition())
    }

    private companion object {
        const val CHANNELS = 2
        const val CHUNK_FRAMES = 4_096
        const val BACKOFF_MS = 5L
        const val MAX_BACKOFF_ATTEMPTS = 2_000
        const val REVISION = 1L
        const val FRAMES_2S = 96_000
        const val FRAMES_2_5S = 120_000
        /** Silence threshold for an intentionally muted deck (float capture noise floor). */
        const val SILENCE_TOLERANCE = 1e-4f
        /** A deliberate constant level assertion. */
        const val LEVEL_TOLERANCE = 1e-3f
    }
}
