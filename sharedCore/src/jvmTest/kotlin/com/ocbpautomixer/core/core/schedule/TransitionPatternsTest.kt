package com.ocbpautomixer.core.core.schedule

import com.ocbpautomixer.core.audio.EqRamp
import com.ocbpautomixer.core.audio.GainRamp
import com.ocbpautomixer.core.core.EqBand
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/**
 * Mix-patterns: the concrete pattern implementations' phase geometry — the exact hand-computed
 * shapes the controller's arm + phase loop step through, plus the plan-level invariants
 * (back-to-back tiling, final outgoing end-gain silence, the two-space discipline).
 */
class TransitionPatternsTest {

    private val start = 3_510_000L
    private val window = 1_440_000L
    private val split = 720_000L
    private val halfEnd = start + split
    private val windowEnd = start + window

    @Test
    fun `eased crossfade builds two phases that tile the window back to back`() {
        val phases = EasedCrossfadePattern.buildPhases(start, window)

        assertEquals(2, phases.size)
        // phase 0: incoming low -> near parity; the outgoing track HOLDS at identity (the "hold").
        assertEquals(start, phases[0].startFrame)
        assertEquals(GainRamp(start, halfEnd, 1f, 1f), phases[0].outgoing)
        assertEquals(GainRamp(0L, split, 0f, EasedCrossfadePattern.CROSS_GAIN), phases[0].incoming)
        assertNull(phases[0].outgoingEq, "the eased crossfade leaves both decks' EQ alone")
        assertNull(phases[0].incomingEq)
        // phase 1: swap - outgoing identity -> silence while the incoming finishes to parity.
        assertEquals(halfEnd, phases[1].startFrame, "phase 1 begins exactly where phase 0 ends")
        assertEquals(halfEnd, phases[0].outgoing.endFrame, "phases tile with no gap/overlap by construction")
        assertEquals(GainRamp(halfEnd, windowEnd, 1f, 0f), phases[1].outgoing)
        assertEquals(GainRamp(split, window, EasedCrossfadePattern.CROSS_GAIN, 1f), phases[1].incoming)
        assertNull(phases[1].outgoingEq)
        assertNull(phases[1].incomingEq)
        assertEquals(0f, phases.last().outgoing.endGain, "the LAST phase's outgoing end is silence")
        assertEquals(1f, phases.last().incoming.endGain, "the incoming lands at parity")
    }

    @Test
    fun `eased crossfade rejects windows below two frames`() {
        assertFailsWith<IllegalArgumentException> { EasedCrossfadePattern.buildPhases(start, 1L) }
        assertFailsWith<IllegalArgumentException> { EasedCrossfadePattern.buildPhases(start, 0L) }
        assertFailsWith<IllegalArgumentException> { EasedCrossfadePattern.buildPhases(start, -5L) }
    }

    @Test
    fun `bass swap builds the same gain geometry with the low-end EQ lanes overlaid`() {
        val phases = BassSwapPattern.buildPhases(start, window)

        assertEquals(2, phases.size)
        assertEquals(GainRamp(start, halfEnd, 1f, 1f), phases[0].outgoing)
        assertEquals(GainRamp(0L, split, 0f, BassSwapPattern.BASS_SWAP_CROSS_GAIN), phases[0].incoming)
        assertNull(phases[0].outgoingEq)
        // Phase 0 holds the incoming's low end at the 40% cut ("set low end EQ to 40%").
        assertEquals(
            DeckEqAutomation(bass = EqRamp(0L, split, BassSwapPattern.BASS_CUT, BassSwapPattern.BASS_CUT)),
            phases[0].incomingEq,
        )

        assertEquals(GainRamp(halfEnd, windowEnd, 1f, 0f), phases[1].outgoing)
        assertEquals(GainRamp(split, window, BassSwapPattern.BASS_SWAP_CROSS_GAIN, 1f), phases[1].incoming)
        // Phase 1: incoming low end rises to middle; outgoing low end falls to the cut as it fades.
        assertEquals(
            DeckEqAutomation(bass = EqRamp(halfEnd, windowEnd, EqRamp.MIDDLE_VALUE, BassSwapPattern.BASS_CUT)),
            phases[1].outgoingEq,
        )
        assertEquals(
            DeckEqAutomation(bass = EqRamp(split, window, BassSwapPattern.BASS_CUT, EqRamp.MIDDLE_VALUE)),
            phases[1].incomingEq,
        )
        assertEquals(
            phases[1].incomingEq!!.rampFor(EqBand.BASS)!!.startValue,
            phases[0].incomingEq!!.rampFor(EqBand.BASS)!!.endValue,
            "the incoming bass is value-continuous across the boundary (0.4 -> 0.4)",
        )
        assertEquals(1f, phases[0].outgoing.startGain, "the outgoing holds identity across phase 0")
        assertEquals(0f, phases.last().outgoing.endGain, "silence at the last phase's end")
    }

    @Test
    fun `bass swap rejects windows below two frames`() {
        assertFailsWith<IllegalArgumentException> { BassSwapPattern.buildPhases(start, 0L) }
        assertFailsWith<IllegalArgumentException> { BassSwapPattern.buildPhases(start, -1L) }
    }

    @Test
    fun `the classic pattern stays a single phase with the historical ramp pair - backward compat`() {
        val phases = ClassicCrossfadePattern.buildPhases(start, window)
        assertEquals(1, phases.size)
        assertEquals(GainRamp(start, windowEnd, 1f, 0f), phases[0].outgoing)
        assertEquals(GainRamp(0L, window, 0f, 1f), phases[0].incoming)
        assertNull(phases[0].outgoingEq)
        assertNull(phases[0].incomingEq)
        assertEquals(window, phases[0].incoming.endFrame)
        assertFailsWith<IllegalArgumentException> { ClassicCrossfadePattern.buildPhases(start, 0L) }
    }

    @Test
    fun `DeckEqAutomation rejects being empty and maps bands to their ramps`() {
        assertFailsWith<IllegalArgumentException> { DeckEqAutomation() }
        val bassOnly = DeckEqAutomation(bass = EqRamp(0L, 10L, 0.4f, 0.4f))
        assertEquals(bassOnly.bass, bassOnly.rampFor(EqBand.BASS))
        assertNull(bassOnly.rampFor(EqBand.MID))
        assertNull(bassOnly.rampFor(EqBand.TREBLE))
        val trebleOnly = DeckEqAutomation(treble = EqRamp(0L, 10L, 0.5f, 0.55f))
        assertNull(trebleOnly.rampFor(EqBand.BASS))
        assertEquals(trebleOnly.treble, trebleOnly.rampFor(EqBand.TREBLE))
    }

    @Test
    fun `DeckEqAutomation shiftedBy translates every band by the pre-roll and returns this at zero`() {
        val automation = DeckEqAutomation(
            bass = EqRamp(0L, 720_000L, 0.4f, 0.4f),
            treble = EqRamp(720_000L, 1_440_000L, 0.5f, 0.55f),
        )
        val shifted = automation.shiftedBy(45_000L)
        assertEquals(EqRamp(45_000L, 765_000L, 0.4f, 0.4f), shifted.rampFor(EqBand.BASS))
        assertEquals(EqRamp(765_000L, 1_485_000L, 0.5f, 0.55f), shifted.rampFor(EqBand.TREBLE))
        assertNull(shifted.rampFor(EqBand.MID))
        assertEquals(automation, automation.shiftedBy(0L), "offset zero returns this (mirrors EqRamp.shiftedBy)")
        assertEquals(automation, automation.shiftedBy(-1L), "a negative offset returns this")
    }
}