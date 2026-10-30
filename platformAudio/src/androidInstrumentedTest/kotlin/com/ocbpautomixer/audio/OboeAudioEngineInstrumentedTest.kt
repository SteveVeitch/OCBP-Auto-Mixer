package com.ocbpautomixer.audio

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ocbpautomixer.core.audio.DeckSchedule
import com.ocbpautomixer.core.audio.EqCurve
import com.ocbpautomixer.core.audio.JogBend
import com.ocbpautomixer.core.audio.MixSchedule
import com.ocbpautomixer.core.audio.RenderSnapshot
import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.EqState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Story 2.17 (Prep H): instrumented regression harness for the Oboe/JNI native audio path.
 *
 * SCOPE BOUNDARY: this file covers ONLY the native `OboeAudioEngine`/`ocbp_audio` path - the one
 * piece of this codebase that Robolectric categorically cannot exercise (it shadows the Android
 * framework on the JVM but never loads a real native library). Robolectric-based coverage of the
 * Android-Kotlin-only classes that touch zero native code (`AndroidLibraryPicker`,
 * `AndroidTagExtractor`/`AndroidTagWriter`, `AndroidDecodePort`, `AndroidLibraryGrantVerifier`) is
 * a separate, larger, un-started future investment - do not expand this file to cover them.
 *
 * `OboeAudioEngine` has no synchronous test seam equivalent to desktop's `internal fun
 * mixDeckChunk` (`DesktopAudioEngineTest.kt`) - all mixing happens inside the native
 * `onAudioReady` callback, invisible to Kotlin. Every test here therefore drives behavior through
 * the public [AudioEnginePort][com.ocbpautomixer.core.audio.AudioEnginePort] surface and polls
 * over real elapsed time with generous, documented timeouts rather than asserting on a single
 * synchronous call.
 *
 * The underlying native engine (`OboeEngineJni.cpp`'s `engineInstance()`) is a process-wide
 * singleton (Story 2.10 Dev Notes) - every test in this class runs sequentially in the same test
 * APK process, so [tearDown] unconditionally resets both decks and stops the engine after every
 * test. This is required for test isolation, not optional cleanup.
 */
@RunWith(AndroidJUnit4::class)
class OboeAudioEngineInstrumentedTest {

    private lateinit var engine: OboeAudioEngine

    @Before
    fun setUp() {
        engine = OboeAudioEngine()
    }

    @After
    fun tearDown() {
        // Guard required: if setUp() itself failed before `engine` was assigned (e.g. a
        // hypothetical native-library-load failure), touching `engine` here would throw
        // UninitializedPropertyAccessException and mask the real failure behind a confusing
        // secondary one (code review, Story 2.17).
        if (!::engine.isInitialized) return
        engine.clearDecodedTrackSource(DeckId.DECK_1)
        engine.clearDecodedTrackSource(DeckId.DECK_2)
        // IMPORTANT: engine.stop()'s re-entrancy guard (`running`) is scoped to THIS Kotlin
        // wrapper instance, not the native process-wide singleton (OboeEngineJni.cpp's
        // engineInstance()) - it only reaches the native reset (nativeStop(), which clears every
        // deck's ring/position and the underrun counter) if THIS instance's start() was called
        // first. Every @Test in this class must call engine.start(), or this teardown silently
        // no-ops and leaks native state into the next test (code review, Story 2.17).
        engine.stop()
    }

    @Test
    fun startAndStopCompletesWithoutThrowingOrUnsatisfiedLinkError() {
        // Constructing `engine` in setUp() already ran `OboeAudioEngine`'s companion
        // `System.loadLibrary("ocbp_audio")` - if that failed, every test in this class would
        // already have failed with an UnsatisfiedLinkError before reaching this assertion.
        engine.start()
        assertEquals("native openStream/requestStart should report the Oboe OK result", 0, engine.lastOpenResultCode)
        engine.stop()
    }

    @Test
    fun pushingFramesToBothDecksAdvancesIndependentlyWithNoCrossDeckLeakage() {
        engine.start()
        assertEquals(0L, engine.audiblePositionFrames(DeckId.DECK_1))
        assertEquals(0L, engine.audiblePositionFrames(DeckId.DECK_2))

        // Different amounts on purpose so the two decks are distinguishable, and both comfortably
        // outlast the poll window below without starving (ring capacity is 3s per deck).
        pushSilenceSeconds(DeckId.DECK_1, seconds = 2.5)
        pushSilenceSeconds(DeckId.DECK_2, seconds = 2.0)
        engine.useDecodedTrackSource(DeckId.DECK_1)
        engine.useDecodedTrackSource(DeckId.DECK_2)

        waitUntil(timeoutMs = 3_000L) {
            engine.audiblePositionFrames(DeckId.DECK_1) > 0L && engine.audiblePositionFrames(DeckId.DECK_2) > 0L
        }

        val deck1Position = engine.audiblePositionFrames(DeckId.DECK_1)
        val deck2Position = engine.audiblePositionFrames(DeckId.DECK_2)
        assertTrue("Deck 1 should have advanced", deck1Position > 0L)
        assertTrue("Deck 2 should have advanced", deck2Position > 0L)

        // No cross-deck leakage: clearing Deck 2 must never affect Deck 1's independently-tracked
        // position (mirrors DesktopAudioEngineTest's "two decks... track independently"). A
        // one-off non-decrease check would still pass if a leakage bug froze/paused Deck 1, so
        // this instead requires Deck 1 to keep genuinely advancing past its pre-clear position -
        // proving it is still live and unaffected, not just "not yet visibly broken" (code
        // review, Story 2.17).
        engine.clearDecodedTrackSource(DeckId.DECK_2)
        assertEquals(0L, engine.audiblePositionFrames(DeckId.DECK_2))
        waitUntil(timeoutMs = 3_000L) {
            engine.audiblePositionFrames(DeckId.DECK_1) > deck1Position
        }
    }

    @Test
    fun pausingADeckFreezesAudiblePositionFramesAndResumingContinuesAdvancing() {
        engine.start()
        pushSilenceSeconds(DeckId.DECK_1, seconds = 2.5)
        engine.useDecodedTrackSource(DeckId.DECK_1)
        waitUntil { engine.audiblePositionFrames(DeckId.DECK_1) > 0L }

        engine.setDecodedSourcePaused(DeckId.DECK_1, true)
        val frozenAt = engine.audiblePositionFrames(DeckId.DECK_1)
        Thread.sleep(400L)
        assertEquals(
            "a paused deck's audiblePositionFrames must not advance",
            frozenAt,
            engine.audiblePositionFrames(DeckId.DECK_1),
        )

        engine.setDecodedSourcePaused(DeckId.DECK_1, false)
        waitUntil(timeoutMs = 3_000L) { engine.audiblePositionFrames(DeckId.DECK_1) > frozenAt }
    }

    @Test
    fun clearDecodedTrackSourceResetsAudiblePositionFramesToZero() {
        engine.start()
        pushSilenceSeconds(DeckId.DECK_1, seconds = 1.0)
        engine.useDecodedTrackSource(DeckId.DECK_1)
        waitUntil { engine.audiblePositionFrames(DeckId.DECK_1) > 0L }

        engine.clearDecodedTrackSource(DeckId.DECK_1)
        assertEquals(0L, engine.audiblePositionFrames(DeckId.DECK_1))
    }

    /**
     * Story 3.2 (Task 5): the desktop schedule-evaluation contract, mirrored on the real
     * Oboe/JNI path - a committed schedule closes its slots exactly when the driven deck's true
     * audible position crosses each target frame, and the untouched deck's counter never moves.
     * Targets at 48_000/96_000 frames = 1s/2s of real playback; deck 1 is fed 2.5s so both
     * crossings happen underrun-free within the bounded wait. Content-correctness audio
     * assertions remain out of scope per Story 2-17's disclosed limitation.
     */
    @Test
    fun aCommittedScheduleClosesTargetsOnTheDrivenDeckAndNeverOnTheUntouchedDeck() {
        engine.start()
        pushSilenceSeconds(DeckId.DECK_1, seconds = 2.5)
        pushSilenceSeconds(DeckId.DECK_2, seconds = 2.0)
        engine.useDecodedTrackSource(DeckId.DECK_1)
        engine.useDecodedTrackSource(DeckId.DECK_2)

        engine.publish(
            RenderSnapshot(
                schedule = MixSchedule(
                    mapOf(
                        // Deck 2 is deliberately ABSENT from the schedule: its counter must stay
                        // at zero forever, even while its own audible position advances.
                        DeckId.DECK_1 to DeckSchedule(baseCompletedTargets = 0, barTargetFrames = longArrayOf(48_000L, 96_000L)),
                    ),
                ),
            ),
        )

        waitUntil(timeoutMs = 8_000L) { engine.completedScheduleTargets(DeckId.DECK_1) == 2 }
        assertTrue(
            "premise: the untouched deck's audible position really advanced",
            engine.audiblePositionFrames(DeckId.DECK_2) > 0L,
        )
        assertEquals(
            "deck 2 has no committed schedule - its counter must never close a slot",
            0,
            engine.completedScheduleTargets(DeckId.DECK_2),
        )
    }

    /**
     * Story 3.4 (Task 5) / Story 5.15: the desktop live-SoundTouch contract, mirrored on the real
     * Oboe/JNI path - committing a non-identity tempo via `publish` engages the native stretcher,
     * and that deck's `audiblePositionFrames` advances by POST-STRETCH OUTPUT frames, i.e. at the
     * SAME real-time pace as an untouched identity deck measured over the same window. Tempo only
     * changes how much SOURCE material that output consumes.
     *
     * Rewritten for Story 5.15: this test previously asserted that the stretched deck advances
     * "markedly slower, roughly half at tempo 2.0". That is exactly the bug 5.15 fixed - the old
     * native path fed the stretcher at most one callback of input and silence-filled the shortfall,
     * so stretched playback ran at the SOURCE tempo and only half the buffer was real audio (the
     * Fold7 measured 169.97 BPM under a 176 BPM lock). Half-rate advance is now a FAILURE, not the
     * contract. Both decks are measured together so device jitter cancels; the band is deliberately
     * loose (content correctness stays out of scope per the Story 2-17 harness charter).
     *
     * Review patch (2026-10-27) - what this test can and cannot prove. Pacing alone was satisfiable
     * by a stretcher that did nothing at all: `audiblePositionFrames` advances ~1 output frame per
     * frame at EVERY tempo. Two assertions were therefore added: (1) the stretch ledger's
     * `(fed - lookahead) / produced` ratio, which reads the tempo the deck is actually CONSUMING
     * source at (1.5, then 0.75 and back after mid-stream changes), and (2) a mid-stream tempo change must
     * not silence the deck - before the ledger re-anchored, tempo-down made `owed` permanently
     * negative (permanent silence, no underrun counted) and tempo-up ballooned the FIFO. A pure
     * passthrough stretcher would still pass both; that is a content bug, which this harness has
     * never claimed to cover.
     */
    @Test
    fun aCommittedNonIdentityTempoAdvancesThatDeckAtRealTimePaceLikeTheIdentityDeck() {
        engine.start()
        // Review patch: engine-side starvation only. `underrunCount()` folds in AAudio xRuns, so an OS
        // descheduling this run would fail the test the same way the stretcher bug would.
        val stubBaseline = engine.stubUnderrunCount()

        // Keep BOTH rings topped up throughout warm-up and measurement. The ring holds only 3s
        // of source; a one-off 2.9s push cannot cover a delayed warm-up plus the tempo-change phases.
        val silence = FloatArray(CHUNK_FRAMES * CHANNELS)
        fun topUpRings() {
            for (deck in DeckId.entries) {
                var accepted = 0
                // Bounded even if a broken consumer keeps draining while this producer runs.
                while (accepted < SAMPLE_RATE * 3) {
                    val pushed = engine.pushDecodedFrames(deck, silence, CHUNK_FRAMES)
                    if (pushed <= 0) break
                    accepted += pushed
                }
            }
        }
        fun feedFor(durationMs: Long) {
            val deadline = System.nanoTime() + durationMs * 1_000_000L
            while (System.nanoTime() < deadline) {
                topUpRings()
                Thread.sleep(20L)
            }
        }

        pushSilenceSeconds(DeckId.DECK_1, seconds = 2.9)
        pushSilenceSeconds(DeckId.DECK_2, seconds = 2.9)
        engine.publish(
            RenderSnapshot(tempos = mapOf(DeckId.DECK_2 to 1.5f)),
        )
        engine.useDecodedTrackSource(DeckId.DECK_1)
        engine.useDecodedTrackSource(DeckId.DECK_2)

        // Warm-up: both decks genuinely flowing (deck 2 past its priming-delayed first outputs).
        waitUntil(timeoutMs = 8_000L) {
            topUpRings()
            engine.audiblePositionFrames(DeckId.DECK_1) > 12_000L &&
                engine.audiblePositionFrames(DeckId.DECK_2) > 12_000L
        }
        assertEquals("both rings stayed supplied through warm-up", stubBaseline, engine.stubUnderrunCount())

        // --- Review patch: prove the committed tempo actually paces INPUT consumption ------------
        val ledger = engine.stretchLedger(DeckId.DECK_2)
        assertEquals("ledger shape is [fed, produced, lookahead]", 3, ledger.size)
        val producedSoFar = ledger[1]
        assertTrue(
            "the stretcher must actually produce output, not just advance a counter " +
                "(produced=$producedSoFar)",
            producedSoFar > 10_000L,
        )
        val consumptionRatio = (ledger[0] - ledger[2]).toDouble() / producedSoFar.toDouble()
        assertTrue(
            "at tempo 1.5 the deck must drain its SOURCE ~1.5x faster than it emits " +
                "(fed=${ledger[0]}, produced=$producedSoFar, lookahead=${ledger[2]}, " +
                "ratio=$consumptionRatio) - the old test could not tell a working stretcher from a " +
                "bypassed one",
            consumptionRatio in 1.40..1.60,
        )

        val identityBefore = engine.audiblePositionFrames(DeckId.DECK_1)
        val stretchedBefore = engine.audiblePositionFrames(DeckId.DECK_2)
        feedFor(1_200L)
        val identityAdvance = engine.audiblePositionFrames(DeckId.DECK_1) - identityBefore
        val stretchedAdvance = engine.audiblePositionFrames(DeckId.DECK_2) - stretchedBefore

        assertTrue("premise: the identity deck really advanced during the window ($identityAdvance)", identityAdvance > 20_000L)
        assertTrue(
            "a stretched deck must advance at REAL-TIME pace, not at the source tempo " +
                "(identity=$identityAdvance, stretched=$stretchedAdvance) - half-rate advance is the " +
                "Story 5.15 bug, not the contract",
            stretchedAdvance > (identityAdvance * 0.90).toLong(),
        )
        assertTrue(
            "and it must not advance FASTER than real time either " +
                "(identity=$identityAdvance, stretched=$stretchedAdvance)",
            stretchedAdvance < (identityAdvance * 1.10).toLong(),
        )

        // --- Review patch: a mid-stream tempo change must keep the deck advancing ----------------
        // 1.5 -> 0.75 is the tempo-DOWN case: without a ledger re-anchor, `owed` goes permanently
        // negative, the deck emits nothing and no underrun is counted. Keep feeding both rings so
        // a dry ring cannot masquerade as the bug.
        topUpRings()
        engine.publish(RenderSnapshot(tempos = mapOf(DeckId.DECK_2 to 0.75f)))
        val afterChangeBefore = engine.audiblePositionFrames(DeckId.DECK_2)
        feedFor(700L)
        val afterChangeAdvance = engine.audiblePositionFrames(DeckId.DECK_2) - afterChangeBefore
        val reanchored = engine.stretchLedger(DeckId.DECK_2)
        assertTrue(
            "a mid-stream tempo change must not silence the deck " +
                "(advanced=$afterChangeAdvance frames in 700ms, ~33600 expected, ~0 is the ledger " +
                "re-pricing bug; ledger=${reanchored.contentToString()})",
            afterChangeAdvance > 20_000L,
        )
        val newConsumptionRatio = (reanchored[0] - reanchored[2]).toDouble() / reanchored[1].toDouble()
        assertTrue(
            "the ledger must re-anchor into the NEW tempo " +
                "(ratio=$newConsumptionRatio, expected ~0.75; 1.5 means history was re-priced)",
            newConsumptionRatio in 0.70..0.80,
        )
        // Upward changes must not turn historical output into a large new input debt either.
        engine.publish(RenderSnapshot(tempos = mapOf(DeckId.DECK_2 to 1.5f)))
        val upBefore = engine.audiblePositionFrames(DeckId.DECK_2)
        val fedBefore = reanchored[0]
        feedFor(700L)
        val upAdvance = engine.audiblePositionFrames(DeckId.DECK_2) - upBefore
        val upLedger = engine.stretchLedger(DeckId.DECK_2)
        assertTrue("tempo-up must keep producing audio ($upAdvance frames)", upAdvance > 20_000L)
        val upConsumptionRatio = (upLedger[0] - fedBefore).toDouble() / upAdvance
        assertTrue(
            "tempo-up must feed only new output's input, not repay history (ratio=$upConsumptionRatio)",
            upConsumptionRatio in 1.35..1.65,
        )
        assertTrue(
            "FIFO priming and stretching must never count as engine-side starvation",
            engine.stubUnderrunCount() == stubBaseline,
        )
    }

    /**
     * Best-effort (Task 5): real device/emulator timing cannot deterministically force a partial
     * ring read the way the desktop unit tests can. The hard, always-meaningful assertion is that
     * [OboeAudioEngine.underrunCount] never goes negative or decreases; whether a genuine underrun
     * was actually observed within the bounded wait is logged, not hard-asserted, per this story's
     * documented scope (Dev Notes: "do not silently mark a flaky hard assertion done").
     */
    @Test
    fun anInsufficientBufferIsSanelyReflectedByUnderrunCount() {
        engine.start()
        // `before` is only a genuine clean baseline because the native OboeEngine::stop() resets
        // mStubUnderrunCount to 0 on every teardown (OboeEngine.cpp) - this test relies on that
        // cross-file reset happening every time, not on anything asserted in this file (code
        // review, Story 2.17).
        val before = engine.underrunCount()

        // Deliberately far less than a real-time deck needs to avoid draining dry.
        pushSilenceSeconds(DeckId.DECK_1, seconds = 0.15)
        engine.useDecodedTrackSource(DeckId.DECK_1)

        val underrunObserved = try {
            waitUntil(timeoutMs = 3_000L) { engine.underrunCount() > before }
            true
        } catch (e: AssertionError) {
            // Narrow on purpose: only waitUntil's own "condition not met within ...ms" timeout
            // means "underrun genuinely not observed in time" - anything else thrown in this
            // scope is a real failure and must not be silently downgraded to a soft-pass (code
            // review, Story 2.17).
            if (e.message?.contains("condition not met within") == true) {
                false
            } else {
                throw e
            }
        }

        val after = engine.underrunCount()
        assertTrue("underrunCount() must never go negative or decrease", after >= before)
        if (!underrunObserved) {
            println(
                "OboeAudioEngineInstrumentedTest: underrun not observed within the bounded wait " +
                    "(before=$before, after=$after) - accepted per Story 2.17 Task 5's documented " +
                    "best-effort scope; real device/emulator audio timing is not deterministic.",
            )
        }
    }

    /**
     * Story 2.18: `OboeAudioEngine` exposes no direct getter for the native `mMasterVolume`/
     * `mCrossfaderGain` atomics (matching tempo/envelope's own setter-only surface) - there is no
     * synchronous seam to assert the actual numeric mix effect on Android (same disclosed limit
     * Story 2-17 established for this whole file). This proves only that the new JNI bridge
     * (`nativeSetMasterVolume`/`nativeSetDeckCrossfaderGain`, reachable through `publish`) runs
     * without an `UnsatisfiedLinkError` or native crash, and that the engine keeps advancing
     * normally afterward. The real Android verification is Story 2.18's required manual listening
     * pass, not this smoke check.
     */
    @Test
    fun publishingMasterVolumeAndCrossfaderGainsReachesTheNativeEngineWithoutThrowing() {
        engine.start()
        pushSilenceSeconds(DeckId.DECK_1, seconds = 1.0)
        engine.useDecodedTrackSource(DeckId.DECK_1)
        waitUntil { engine.audiblePositionFrames(DeckId.DECK_1) > 0L }

        engine.publish(
            RenderSnapshot(
                masterVolume = 0.4f,
                crossfaderGains = mapOf(DeckId.DECK_1 to 0.3f, DeckId.DECK_2 to 0.9f),
            ),
        )

        // The deck must keep advancing normally after the publish - proof the new native calls
        // did not corrupt engine state or crash the real-time callback.
        val positionAfterPublish = engine.audiblePositionFrames(DeckId.DECK_1)
        waitUntil(timeoutMs = 3_000L) { engine.audiblePositionFrames(DeckId.DECK_1) > positionAfterPublish }
    }

    /**
     * Story 2.19: same disclosed scope limit as the Story 2.18 smoke test above -
     * `OboeAudioEngine` exposes no getter for the native EQ coefficient/filter-state atomics, and
     * there is no synchronous seam to assert the actual filtered-audio numeric effect on Android.
     * This proves only that a genuinely non-identity 15-float coefficient set reaches the native
     * engine (via `nativeSetDeckEqCoefficients`) without throwing/`UnsatisfiedLinkError`, and that
     * the engine keeps advancing normally afterward. The real Android verification is Story
     * 2.19's required manual listening pass, not this harness.
     */
    @Test
    fun publishingEqCoefficientsReachesTheNativeEngineWithoutThrowing() {
        engine.start()
        pushSilenceSeconds(DeckId.DECK_1, seconds = 1.0)
        engine.useDecodedTrackSource(DeckId.DECK_1)
        waitUntil { engine.audiblePositionFrames(DeckId.DECK_1) > 0L }

        engine.publish(
            RenderSnapshot(
                eqCoefficients = mapOf(
                    DeckId.DECK_1 to EqCurve.coefficientsFor(EqState(bass = 1f, mid = 0.2f, treble = 0.8f), 48_000),
                ),
            ),
        )

        val positionAfterPublish = engine.audiblePositionFrames(DeckId.DECK_1)
        waitUntil(timeoutMs = 3_000L) { engine.audiblePositionFrames(DeckId.DECK_1) > positionAfterPublish }
    }

    /**
     * Story 5.13 (AD-25) / code review patch F8: the consumer-side jog rate-bend on the REAL
     * Oboe/JNI path. `OboeAudioEngine` has no synchronous mix seam (see the class KDoc), so
     * content-correct audio math stays out of scope here, as everywhere in this file. What this
     * DOES guard is exactly the class of bug the code review found in the native jog path
     * (F1: the drain tail double-applied its output offset and wrote past the output buffer;
     * F2: a drain that dropped staged tape when a callback was smaller than the carry): engaging a
     * bend, feeding the deck, then REVOKING it drives `applyJogResample` ->
     * `drainAndDisengageJog` -> the plain path end-to-end inside the real-time callback. A
     * double-offset / clipped-drain write would corrupt or crash the native mixer; instead the deck
     * must keep advancing smoothly with no counted underrun.
     */
    @Test
    fun publishingAndRevokingAJogBendDrivesTheNativeJogPathWithoutStallingOrUnderrunning() {
        engine.start()
        val underrunBaseline = engine.underrunCount()

        // A well-fed deck: 2.9s of decode-ahead (under the 3s ring), enough to outlast the whole
        // engage -> play -> revoke window with no honest starvation.
        pushSilenceSeconds(DeckId.DECK_1, seconds = 2.9)
        engine.useDecodedTrackSource(DeckId.DECK_1)
        waitUntil(timeoutMs = 5_000L) { engine.audiblePositionFrames(DeckId.DECK_1) > 0L }

        // Engage a beat-scale bend: the deck advances through applyJogResample for its window.
        val start = engine.audiblePositionFrames(DeckId.DECK_1)
        engine.publish(
            RenderSnapshot(
                jogBends = mapOf(
                    DeckId.DECK_1 to JogBend(startFrame = start, durationFrames = 24_000L, netShiftFrames = 3_000L),
                ),
            ),
        )
        waitUntil(timeoutMs = 5_000L) { engine.audiblePositionFrames(DeckId.DECK_1) > start + 4_000L }

        // Revoke (a fresh snapshot with NO bend): the deck drains the staged tape this callback and
        // hands back to the plain path. This is where F1/F2 lived.
        engine.publish(RenderSnapshot(jogBends = emptyMap()))
        val afterRevoke = engine.audiblePositionFrames(DeckId.DECK_1)
        waitUntil(timeoutMs = 5_000L) { engine.audiblePositionFrames(DeckId.DECK_1) > afterRevoke }

        assertTrue(
            "the jog engage/drain path must not starve a well-fed deck",
            engine.underrunCount() == underrunBaseline,
        )
    }

    /**
     * Pushes [seconds] worth of silence to [deckId], mirroring `Deck.kt`'s own decode-ahead push
     * loop shape (`decodeAheadLoop`: push a chunk, back off briefly if the ring signals full via
     * a non-positive accepted count, otherwise advance by the accepted frame count).
     */
    private fun pushSilenceSeconds(deckId: DeckId, seconds: Double) {
        val totalFrames = (SAMPLE_RATE * seconds).toInt()
        val chunk = FloatArray(CHUNK_FRAMES * CHANNELS)
        var offset = 0
        var backoffAttempts = 0
        while (offset < totalFrames && backoffAttempts < MAX_BACKOFF_ATTEMPTS) {
            val remaining = totalFrames - offset
            val framesThisCall = minOf(CHUNK_FRAMES, remaining)
            val slice = if (framesThisCall == CHUNK_FRAMES) chunk else chunk.copyOf(framesThisCall * CHANNELS)
            val accepted = engine.pushDecodedFrames(deckId, slice, framesThisCall)
            if (accepted > 0) {
                offset += accepted
                backoffAttempts = 0
            } else {
                backoffAttempts++
                Thread.sleep(BACKOFF_MS)
            }
        }
        // Every call site today pushes well under the ring's 3s capacity, so this never fires in
        // practice - but if the ring ever stayed full for all MAX_BACKOFF_ATTEMPTS, silently
        // returning fewer frames than requested would leave a test running against less buffered
        // audio than it assumed, with no signal. Fail loudly instead (code review, Story 2.17).
        check(offset >= totalFrames) {
            "pushSilenceSeconds($deckId, seconds=$seconds) only pushed $offset/$totalFrames frames " +
                "before giving up after $MAX_BACKOFF_ATTEMPTS backoff attempts - ring stayed full"
        }
    }

    /**
     * Mirrors `MixerControllerTest`'s `waitUntil` idiom (sharedCore/jvmTest convention) in shape -
     * bounded poll, not exact defaults: this file's 5000ms/20ms default is deliberately more
     * generous than that desktop test's 3000ms/10ms, since real device/emulator audio timing is
     * not deterministic to the millisecond (see class KDoc). (code review, Story 2.17)
     */
    private fun waitUntil(timeoutMs: Long = 5_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20L)
        }
        assertTrue("condition not met within ${timeoutMs}ms", condition())
    }

    private companion object {
        const val SAMPLE_RATE = 48_000
        const val CHANNELS = 2
        const val CHUNK_FRAMES = 4_096
        const val BACKOFF_MS = 5L
        const val MAX_BACKOFF_ATTEMPTS = 2_000
    }
}
