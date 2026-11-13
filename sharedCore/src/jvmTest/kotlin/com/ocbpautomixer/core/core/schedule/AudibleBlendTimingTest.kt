package com.ocbpautomixer.core.core.schedule

import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.analysis.OutroAnatomyDoc
import com.ocbpautomixer.core.analysis.OwnerCueDoc
import com.ocbpautomixer.core.analysis.PhraseMapDoc
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Story 7.5 (Task 1): the approved 2026-10-31 audible run-up rule, pinned as hand-computable
 * cases. Fixture: interval 1000 @ tempo 1 -> beat 1000, bar = 4000, 16 bars = 64 000,
 * 8 bars = 32 000. S = A - R; D = max(W, R); E = S + D <= C (trusted Mix-Out / decoded end).
 * E >= A holds by construction on every full/extended fit.
 */
class AudibleBlendTimingTest {

    private val grid = BeatGrid(startFrame = 0L, intervalFrames = 1000L)

    private fun phraseMap(vararg starts: Long, confidence: Float = 0.8f): PhraseMapDoc {
        val doc = PhraseMapDoc(
            boundaries = starts.mapIndexed { index, start ->
                PhraseMapDoc.PhraseBoundary(
                    startFrame = start,
                    barCount = if (index < starts.lastIndex) ((starts[index + 1] - start) / 4000L).toInt() else 4,
                    label = PhraseMapDoc.PhraseLabel.entries[index.coerceAtMost(PhraseMapDoc.PhraseLabel.entries.size - 1)],
                )
            },
            confidence = confidence,
            gridStartFrame = 0L,
            gridIntervalFrames = 1000L,
        )
        return PhraseMapDoc.decode(PhraseMapDoc.encode(doc), grid)!!
    }

    private fun outro(mixOut: Long) = OutroAnatomyDoc(
        classification = OutroAnatomyDoc.OutroClassification.DJ_FRIENDLY,
        mixOutPointFrame = mixOut,
        confidence = 0.7f,
    )

    private fun decide(
        now: Long = 5_000L,
        remaining: Long = 200_000L,
        mixWindowBars: Int = 8,
        phrase: PhraseMapDoc? = null,
        outroAnatomy: OutroAnatomyDoc? = null,
        runUp: Long = 0L,
        ownerCue: OwnerCueDoc? = null,
    ) = StructureAwareTransitionPlanner.decide(
        playingGrid = grid,
        playingTempo = 1f,
        playingAudibleNow = now,
        playingRemainingAudibleFrames = remaining,
        mixWindowBars = mixWindowBars,
        structureSignals = StructureAwareTransitionPlanner.StructureSignals(phrase, outroAnatomy),
        incomingRunUpFrames = runUp,
        ownerCue = ownerCue,
    )!!

    /** Story 8.6 helper: a cue doc snapped at [snappedBarFrame] on the 0-anchored 4_000 bar lattice. */
    private fun cue(snappedBarFrame: Long) = OwnerCueDoc(
        exactFrame = snappedBarFrame,
        snappedBarFrame = snappedBarFrame,
        barIndex = snappedBarFrame / 4_000L + 1L,
    )

    // --- AC-1: distinct S/A/E with the total D = max(W, R) -------------------------------------

    @Test
    fun `AC-1 - short run-up starts the blend audibly early and the envelope covers the total duration`() {
        // phrase A = 32_000; R = 8_000 -> S = 24_000, D = max(32_000, 8_000) = 32_000, E = 56_000.
        val decision = decide(phrase = phraseMap(32_000L), runUp = 8_000L)
        assertEquals(24_000L, decision.plan.startBoundaryFrame)
        assertEquals(56_000L, decision.plan.phases.last().outgoing.endFrame)
        assertEquals(32_000L, decision.record.alignmentAudibleFrame)
        assertEquals(32_000L, decision.record.requestedDurationAudibleFrames)
        assertEquals("full-phrase", decision.record.selectionOutcome)
        assertNull(decision.record.degradeReason)
        // The handoff never lands before the aligned beat on a full fit.
        assertTrue(decision.plan.phases.last().outgoing.endFrame >= decision.record.alignmentAudibleFrame!!)
    }

    @Test
    fun `AC-1 - long run-up extends the envelope to end exactly at the aligned steady beat`() {
        // A = 200_000; R = 40_000 > W = 32_000 -> D = 40_000, S = 160_000, E = 200_000 = A.
        val decision = decide(
            phrase = phraseMap(200_000L),
            outroAnatomy = outro(240_000L),
            runUp = 40_000L,
        )
        assertEquals(160_000L, decision.plan.startBoundaryFrame)
        assertEquals(200_000L, decision.plan.phases.last().outgoing.endFrame)
        assertEquals(200_000L, decision.record.alignmentAudibleFrame)
        assertEquals(40_000L, decision.record.requestedDurationAudibleFrames)
        assertEquals("extended-phrase", decision.record.selectionOutcome)
        assertNull(decision.record.degradeReason)
    }

    @Test
    fun `AC-1 - no run-up keeps the full selected window from the alignment itself`() {
        val decision = decide(phrase = phraseMap(32_000L), runUp = 0L)
        assertEquals(32_000L, decision.plan.startBoundaryFrame)
        assertEquals(64_000L, decision.plan.phases.last().outgoing.endFrame)
        assertEquals(32_000L, decision.record.alignmentAudibleFrame)
        assertEquals("full-phrase", decision.record.selectionOutcome)
    }

    // --- AC-2: full/extended classes win before compression ------------------------------------

    @Test
    fun `AC-2 - a later phrase that cannot fit the full envelope is skipped for an earlier full fit`() {
        // ceiling 50_000: A=44_000 full (E=56_000) fails; A=28_000 full (E=40_000) wins.
        val decision = decide(
            phrase = phraseMap(28_000L, 44_000L),
            outroAnatomy = outro(50_000L),
            runUp = 20_000L,
        )
        assertEquals(8_000L, decision.plan.startBoundaryFrame)
        assertEquals(40_000L, decision.plan.phases.last().outgoing.endFrame)
        assertEquals(28_000L, decision.record.alignmentAudibleFrame)
        assertEquals("full-phrase", decision.record.selectionOutcome)
    }

    @Test
    fun `AC-2 - a full bar fit wins when every phrase full fails the ceiling`() {
        // Both phrase fulls fail the 46_000 ceiling with R = 24_000 (A=28_000: S below lead;
        // A=44_000: E=52_000 > ceiling), but the bar lane aligns the FULL window: A = 36_000,
        // S = 12_000, E = 44_000 <= ceiling. Full classes precede any compression (AD-28 order).
        val decision = decide(
            phrase = phraseMap(28_000L, 44_000L),
            outroAnatomy = outro(46_000L),
            runUp = 24_000L,
        )
        assertEquals("full-bar", decision.record.selectionOutcome)
        assertEquals(36_000L, decision.record.alignmentAudibleFrame)
        assertEquals(12_000L, decision.plan.startBoundaryFrame)
        assertEquals(44_000L, decision.plan.phases.last().outgoing.endFrame)
        assertEquals(32_000L, decision.record.requestedDurationAudibleFrames)
        assertNull(decision.record.degradeReason)
    }

    // --- AC-3: honest degradation --------------------------------------------------------------

    @Test
    fun `AC-3 - a missed alignment is impossible in the clamped compression and prompt survives instead`() {
        // ceiling below both phrase fulls AND below what a bar-aligned compressed handoff can
        // give: prompt emergency returns, honestly recorded.
        val decision = decide(
            phrase = phraseMap(44_000L),
            outroAnatomy = outro(4_000L),
            runUp = 24_000L,
        )
        assertEquals(5_000L, decision.plan.startBoundaryFrame)
        assertEquals(5_240L, decision.plan.phases.last().outgoing.endFrame)
        assertNull(decision.record.alignmentAudibleFrame)
        assertEquals("prompt", decision.record.selectionOutcome)
        assertEquals(StructureAwareTransitionPlanner.PROMPT_ENVELOPE_FLOOR_FRAMES,
            decision.plan.phases.last().outgoing.endFrame - decision.plan.startBoundaryFrame)
    }

    @Test
    fun `AC-3 - bar compression with the run-up clamped to now keeps the maximum usable envelope`() {
        // No phrase fits (A=44_000 is past the 38_000 ceiling), and the bar full also fails
        // (A=28_000 would need S=4_000 < lead). Bar compression clamps S' = lead (5_000) and
        // uses the full remaining runway above the minimum floor, at the latest bar alignment
        // <= lead + run-up.
        val decision = decide(
            phrase = phraseMap(44_000L),
            outroAnatomy = outro(38_000L),
            runUp = 24_000L,
        )
        assertEquals(5_000L, decision.plan.startBoundaryFrame)
        assertEquals(37_000L, decision.plan.phases.last().outgoing.endFrame)
        assertEquals(28_000L, decision.record.alignmentAudibleFrame)
        assertEquals("compressed-bar", decision.record.selectionOutcome)
        assertEquals(32_000L, decision.record.requestedDurationAudibleFrames)
        assertEquals(
            "requested window compresses into the remaining runway: the trusted ceiling governs the envelope",
            decision.record.degradeReason,
            "a compressed fit is not a full fit - AD-35 requested-vs-actual needs the reason",
        )
    }

    // --- run-up-aware MVP lane (no structure docs) ---------------------------------------------

    // --- P10 (review 2026-11-07): the 16/32/64 window claims at the policy level ---------------

    @Test
    fun `AC-2 - a 32-bar full-phrase fit wins with the run-up included`() {
        // mixWindowBars = 32 -> W = bar(4_000) * 32 = 128_000; runUp = 50_000 (D = 128_000,
        // extension 78_000). Trusted mix-out ceiling 650_000 -> full-fit alignment space ends at
        // 572_000. Phrase map (8-bar phrases 400_000/432_000/464_000): the latest boundary
        // 464_000 full-fits: S = 464_000 - 50_000 = 414_000, E = 542_000 <= 650_000. The earlier
        // boundaries are never reached (latest-first wins).
        val decision = decide(
            now = 10_000L,
            remaining = 1_000_000L,
            mixWindowBars = 32,
            phrase = phraseMap(400_000L, 432_000L, 464_000L),
            outroAnatomy = outro(650_000L),
            runUp = 50_000L,
        )
        assertEquals(414_000L, decision.plan.startBoundaryFrame)
        assertEquals(542_000L, decision.plan.phases.last().outgoing.endFrame)
        assertEquals(464_000L, decision.record.alignmentAudibleFrame)
        assertEquals("full-phrase", decision.record.selectionOutcome)
        assertEquals(128_000L, decision.record.requestedDurationAudibleFrames)
        assertNull(decision.record.degradeReason)
    }

    @Test
    fun `AC-1 - a 64-bar window with a long run-up extends to hand off exactly at the steady beat`() {
        // mixWindowBars = 64 -> W = 256_000 < R = 300_000, so D = R (extended). A = 1_000_000,
        // S = 700_000, E = 1_000_000 = A exactly (the trusted-beat handoff with no post-beat
        // minimum), recorded extended-phrase with requested == D.
        val decision = decide(
            now = 10_000L,
            remaining = 2_000_000L,
            mixWindowBars = 64,
            phrase = phraseMap(1_000_000L),
            runUp = 300_000L,
        )
        assertEquals(700_000L, decision.plan.startBoundaryFrame)
        assertEquals(1_000_000L, decision.plan.phases.last().outgoing.endFrame)
        assertEquals(1_000_000L, decision.record.alignmentAudibleFrame)
        assertEquals("extended-phrase", decision.record.selectionOutcome)
        assertEquals(300_000L, decision.record.requestedDurationAudibleFrames)
        assertNull(decision.record.degradeReason)
    }

    @Test
    fun `MVP lane without structure docs still plans run-up-aware full mixes`() {
        // R = 12_000, W = 64_000 (16 bars), ceiling/coda = 205_000: extension = 52_000,
        // Amax = 153_000 -> latest bar alignment A = 152_000, S = 140_000, E = 204_000 <= coda.
        // Full bar fit, mode "mvp".
        val decision = decide(remaining = 200_000L, mixWindowBars = 16, runUp = 12_000L)
        assertEquals("mvp", decision.record.mode)
        assertEquals(140_000L, decision.plan.startBoundaryFrame)
        assertEquals(204_000L, decision.plan.phases.last().outgoing.endFrame)
        assertEquals(152_000L, decision.record.alignmentAudibleFrame)
        assertEquals("full-bar", decision.record.selectionOutcome)
        assertEquals(64_000L, decision.record.requestedDurationAudibleFrames)
    }

    @Test
    fun `MVP lane with zero run-up delegates to the byte-identical legacy planner`() {
        val structured = decide(runUp = 0L).plan
        val legacy = TransitionPlanner.planTransition(
            playingGrid = grid,
            playingTempo = 1f,
            playingAudibleNow = 5_000L,
            playingRemainingAudibleFrames = 200_000L,
            mixWindowBars = 8,
        )!!
        assertEquals(legacy, structured)
        assertNull(decide(runUp = 0L).record.alignmentAudibleFrame)
    }

    // --- fail-closed ---------------------------------------------------------------------------

    @Test
    fun `negative run-up fails closed`() {
        assertNull(
            StructureAwareTransitionPlanner.decide(
                playingGrid = grid, playingTempo = 1f, playingAudibleNow = 5_000L,
                playingRemainingAudibleFrames = 200_000L, mixWindowBars = 8,
                structureSignals = StructureAwareTransitionPlanner.StructureSignals(null, null),
                incomingRunUpFrames = -1L,
            ),
        )
    }

    @Test
    fun `requested duration is never below the executed envelope`() {
        for (runUp in listOf(0L, 4_000L, 12_000L, 40_000L)) {
            val decision = decide(phrase = phraseMap(32_000L), runUp = runUp)
            assertTrue(
                decision.record.requestedDurationAudibleFrames!! >=
                    decision.plan.phases.last().outgoing.endFrame - decision.plan.startBoundaryFrame,
                "runUp=$runUp: requested ${decision.record.requestedDurationAudibleFrames}",
            )
        }
    }

    // --- Story 8.6: the cue candidate inside the hand-computed S/A/E fixtures -------------------

    @Test
    fun `Story 8_6 - a cued bar line inside the AC-1 geometry honors the cue with the same S-A-E arithmetic`() {
        // The AC-1 fixture (A = 32_000, R = 8_000 -> S = 24_000, D = 32_000, E = 56_000) with
        // the cue moved to the EARLIER 24_000 bar line (not a phrase boundary -> bar lane):
        // A = 24_000, S = 24_000 - 8_000 = 16_000, D = max(32_000, 8_000) = 32_000, E = 48_000.
        val decision = decide(phrase = phraseMap(32_000L), runUp = 8_000L, ownerCue = cue(24_000L))
        assertEquals(16_000L, decision.plan.startBoundaryFrame)
        assertEquals(48_000L, decision.plan.phases.last().outgoing.endFrame)
        assertEquals(24_000L, decision.record.alignmentAudibleFrame)
        assertEquals("full-bar", decision.record.selectionOutcome)
        assertEquals("bar", decision.record.mode)
        assertTrue(decision.record.cueHonored == true)
        assertNull(decision.record.cueNotHonoredReason)
        assertEquals(24_000L, decision.record.cueAnchorSourceFrame)
        // The handoff never lands before the aligned beat on a full fit.
        assertTrue(decision.plan.phases.last().outgoing.endFrame >= decision.record.alignmentAudibleFrame!!)
    }

    @Test
    fun `Story 8_6 - a cue confirming the default pick honors the cue at the same committed S-A-E`() {
        // The cue sits ON the boundary the default search would pick (32_000): the honored plan
        // is the same committed shape the AC-1 fixture pins, now recorded as cue-anchored.
        val decision = decide(phrase = phraseMap(32_000L), runUp = 8_000L, ownerCue = cue(32_000L))
        assertEquals(24_000L, decision.plan.startBoundaryFrame)
        assertEquals(56_000L, decision.plan.phases.last().outgoing.endFrame)
        assertEquals(32_000L, decision.record.alignmentAudibleFrame)
        assertEquals("full-phrase", decision.record.selectionOutcome)
        assertTrue(decision.record.cueHonored == true)
        assertEquals(32_000L, decision.record.cueAnchorSourceFrame)
    }
}
