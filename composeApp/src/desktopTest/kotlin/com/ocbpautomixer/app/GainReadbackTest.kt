package com.ocbpautomixer.app

import com.ocbpautomixer.core.audio.GainRamp
import com.ocbpautomixer.core.core.ControlId
import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.DeckState
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Story 2.26 (gain fader): unit coverage for [gainReadback] — the pure value behind [DeckColumn]'s
 * gain fader display — for both branches the UX-DR17/AD-3 true-state rule depends on: while gain
 * automation is engaged the fader reads the LIVE envelope mirror (`gainEnvelope.gainAt(positionFrames)`),
 * otherwise the held/resumed [DeckState.gain]. A plain function test, no Compose harness needed; the
 * visual rendering itself stays verifiable on-device via the shareable contentDescription (role + state).
 */
class GainReadbackTest {

    @Test
    fun `gainReadback shows the raw held gain while automation is NOT engaged`() {
        val state = DeckState(
            id = DeckId.DECK_1,
            gain = 0.3f,
            gainEnvelope = GainRamp(startFrame = 0L, endFrame = 1_000L, startGain = 0f, endGain = 1f),
            automationEngaged = ControlId.entries.associateWith { false },
        )
        assertEquals(0.3f, gainReadback(state), "a user hold is absolute deck volume - the envelope mirror must be ignored")
    }

    @Test
    fun `gainReadback coerces an out-of-range held gain (defensive - the reducer already clamps)`() {
        assertEquals(1f, gainReadback(DeckState(id = DeckId.DECK_1, gain = 2f)))
        assertEquals(0f, gainReadback(DeckState(id = DeckId.DECK_1, gain = -0.5f)))
    }

    @Test
    fun `gainReadback resolves the live envelope value at the deck's position while automation is engaged`() {
        // Envelope: startGain 0.4 at frame 0, endGain 1f at frame 1_000 -> at frame 500 the value
        // is exactly 0.7. The overridden held gain (0.2) must NOT show - automation drives.
        val state = DeckState(
            id = DeckId.DECK_1,
            gain = 0.2f,
            gainEnvelope = GainRamp(startFrame = 0L, endFrame = 1_000L, startGain = 0.4f, endGain = 1f),
            positionFrames = 500L,
            automationEngaged = mapOf(ControlId.GAIN to true),
        )
        assertEquals(0.7, gainReadback(state).toDouble(), 1e-4, "at 50%% of a 0.4->1.0 ramp the value is exactly mid-branch")
    }

    @Test
    fun `gainReadback holds the envelope start value before its start frame (pre-roll semantics)`() {
        val state = DeckState(
            id = DeckId.DECK_1,
            gainEnvelope = GainRamp(startFrame = 2_000L, endFrame = 3_000L, startGain = 0f, endGain = 1f),
            positionFrames = 1_000L,
            automationEngaged = mapOf(ControlId.GAIN to true),
        )
        assertEquals(0f, gainReadback(state), "frames before the fade start hold the envelope's start gain (Story 3.10 phase-roll)")
    }

    @Test
    fun `gainReadback falls back to identity when engaged but no envelope is mirrored yet`() {
        // A legitimately transient state (arm publishes the render envelope before the state mirror
        // lands): the fader must fail closed to unity - never 0, never a stale held value.
        val state = DeckState(
            id = DeckId.DECK_1,
            gain = 0.9f,
            gainEnvelope = null,
            positionFrames = 42_000L,
            automationEngaged = mapOf(ControlId.GAIN to true),
        )
        assertEquals(1f, gainReadback(state))
    }
}