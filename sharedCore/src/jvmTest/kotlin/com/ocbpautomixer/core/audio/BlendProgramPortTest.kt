package com.ocbpautomixer.core.audio

import com.ocbpautomixer.core.core.DeckId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Story 7.4 Task 2 (AC-5): the port extension must be additive. An engine that knows nothing
 * about blend programs keeps compiling and keeps behaving exactly as it did before this story —
 * activation is reported as a rejection (never an exception on the audio path) and there is no
 * feedback to read.
 */
class BlendProgramPortTest {

    /** A deliberately minimal port: it implements ONLY the pre-7.4 surface. */
    private class LegacyOnlyEnginePort : AudioEnginePort {
        val published = mutableListOf<RenderSnapshot>()
        var cancelled = mutableListOf<DeckId>()

        override fun start() = Unit
        override fun stop() = Unit
        override fun publish(snapshot: RenderSnapshot) {
            published += snapshot
        }

        override fun currentFrame(): Long = 0L
        override fun underrunCount(): Long = 0L
        override fun audiblePositionFrames(deckId: DeckId): Long = 0L
        override fun completedScheduleTargets(deckId: DeckId): Int = 0
        override fun pushDecodedFrames(deckId: DeckId, frames: FloatArray, count: Int): Int = count
        override fun useDecodedTrackSource(deckId: DeckId) = Unit
        override fun clearDecodedTrackSource(deckId: DeckId) = Unit
        override fun setDecodedSourcePaused(deckId: DeckId, paused: Boolean) = Unit
        override fun seekResetDeckPosition(deckId: DeckId, audibleTargetFrame: Long) = Unit
    }

    private fun program(): BlendProgram = BlendProgram(
        revision = 1L,
        decks = mapOf(
            DeckId.DECK_1 to DeckBlendProgram(
                sourceGeneration = 0L,
                sourceOriginFrames = 0L,
                audibleOriginFrames = 0L,
                gain = GainPolyline.of(longArrayOf(0L, 480L), floatArrayOf(1f, 0f)),
            ),
        ),
    )

    @Test
    fun `default activation rejects with a reason instead of throwing`() {
        val result = LegacyOnlyEnginePort().activateBlendProgram(program())
        assertTrue(result is ProgramActivation.Rejected, "expected a rejection, got $result")
        assertTrue(result.reason.isNotBlank())
    }

    @Test
    fun `default feedback is absent and default cancel is a no-op`() {
        val port = LegacyOnlyEnginePort()
        assertNull(port.readBlendFeedback(DeckId.DECK_1))
        port.cancelBlendProgram(DeckId.DECK_1)
        port.cancelBlendProgram(DeckId.DECK_2)
        assertEquals(emptyList(), port.published)
    }

    @Test
    fun `a bare RenderSnapshot still means identity everywhere - the pre-7-4 path is untouched`() {
        val snapshot = RenderSnapshot()
        assertTrue(snapshot.envelopes.isEmpty())
        assertTrue(snapshot.eqCoefficients.isEmpty())
        assertTrue(snapshot.tempos.isEmpty())
        assertTrue(snapshot.crossfaderGains.isEmpty())
        assertTrue(snapshot.jogBends.isEmpty())
        assertEquals(1f, snapshot.masterVolume)
        assertEquals(GainRamp.IDENTITY_GAIN, 1f)
    }
}
