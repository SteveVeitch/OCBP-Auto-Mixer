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
 * Story 7.1 (Task 3) + Story 7.2 (AC-1/AC-3): structure-aware scheduling precedence over the
 * plain [TransitionPlanner] lane. Hand-computable fixture: interval 1000 @ tempo 1 -> bar = 4000.
 */
class StructureAwareTransitionPlannerTest {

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

    private fun plan(
        now: Long = 5_000L,
        remaining: Long = 200_000L,
        mixWindowBars: Int = 8,
        phrase: PhraseMapDoc? = null,
        outroAnatomy: OutroAnatomyDoc? = null,
    ) = StructureAwareTransitionPlanner.planTransition(
        playingGrid = grid,
        playingTempo = 1f,
        playingAudibleNow = now,
        playingRemainingAudibleFrames = remaining,
        mixWindowBars = mixWindowBars,
        structureSignals = StructureAwareTransitionPlanner.StructureSignals(phrase, outroAnatomy),
    )

    /** Story 8.6 helper: a cue doc snapped at [snappedBarFrame] on the 0-anchored 4_000 bar lattice. */
    private fun cue(snappedBarFrame: Long) = OwnerCueDoc(
        exactFrame = snappedBarFrame,
        snappedBarFrame = snappedBarFrame,
        barIndex = snappedBarFrame / 4_000L + 1L,
    )

    private fun decide(
        now: Long = 5_000L,
        remaining: Long = 200_000L,
        mixWindowBars: Int = 8,
        phrase: PhraseMapDoc? = null,
        outroAnatomy: OutroAnatomyDoc? = null,
        runUp: Long = 0L,
        ownerCue: OwnerCueDoc? = null,
    ): StructureAwareTransitionPlanner.Decision = StructureAwareTransitionPlanner.decide(
        playingGrid = grid,
        playingTempo = 1f,
        playingAudibleNow = now,
        playingRemainingAudibleFrames = remaining,
        mixWindowBars = mixWindowBars,
        structureSignals = StructureAwareTransitionPlanner.StructureSignals(phrase, outroAnatomy),
        incomingRunUpFrames = runUp,
        ownerCue = ownerCue,
    )!!

    @Test
    fun `review P3 - still reachable phrase boundary does not require a full bar lead`() {
        val result = plan(now = 15_000L, phrase = phraseMap(16_000L), outroAnatomy = outro(40_000L))!!
        assertEquals(16_000L, result.startBoundaryFrame)
        assertEquals(40_000L, result.phases.last().outgoing.endFrame)
    }

    @Test
    fun `review P4 - late phrase uses the same noninteger tempo rounding as committed bars`() {
        val native = BeatGrid(0L, 24_000L)
        val phrase = PhraseMapDoc(listOf(PhraseMapDoc.PhraseBoundary(38_400_000L, 4, PhraseMapDoc.PhraseLabel.OUTRO)),
            0.8f, gridStartFrame = 0L, gridIntervalFrames = 24_000L)
        val result = StructureAwareTransitionPlanner.decide(native, 1.05f, 1_000L, 50_000_000L, 16,
            structureSignals = StructureAwareTransitionPlanner.StructureSignals(phrase, outro(45_000_000L)))!!
        assertEquals(400L * 4L * BarPhaseMath.effectiveBeatIntervalFrames(native, 1.05f), result.plan.startBoundaryFrame)
    }

    @Test
    fun `prompt fallback supports every shipped pattern at the emergency floor`() {
        for (pattern in listOf(ClassicCrossfadePattern, EasedCrossfadePattern, BassSwapPattern)) {
            val decision = StructureAwareTransitionPlanner.decide(grid, 1f, 5000L, 200_000L, 16, pattern,
                StructureAwareTransitionPlanner.StructureSignals(null, outro(4000L)))!!
            assertEquals("prompt", decision.record.mode)
            assertEquals(5000L, decision.plan.startBoundaryFrame)
            assertEquals(5240L, decision.plan.phases.last().outgoing.endFrame)
            assertEquals(0f, decision.plan.phases.last().outgoing.endGain)
            assertEquals(1, decision.plan.phases.size, "prompt delivery must not depend on a second control-thread publish")
            assertEquals("classic-crossfade", decision.record.patternId)
            assertEquals(pattern.id, decision.record.requestedPatternId)
        }
    }

    @Test
    fun `nonfinite tempo and overflowing target conversion fail closed`() {
        assertNull(BarPhaseMath.sourceToAudibleFrame(Long.MAX_VALUE, 0.1f))
        assertNull(BarPhaseMath.sourceToAudibleFrame(100L, Float.NaN))
        assertNull(StructureAwareTransitionPlanner.planTransition(grid, Float.POSITIVE_INFINITY,
            0L, 1000L, 16, structureSignals = StructureAwareTransitionPlanner.StructureSignals(null, null)))
    }

    @Test
    fun `source positions convert once at nonidentity tempo and record original source inputs`() {
        val phrase = PhraseMapDoc(listOf(PhraseMapDoc.PhraseBoundary(32_000L, 4, PhraseMapDoc.PhraseLabel.OUTRO)),
            0.8f, gridStartFrame = 0L, gridIntervalFrames = 1000L)
        val decision = StructureAwareTransitionPlanner.decide(grid, 2f, 1000L, 100_000L, 8,
            structureSignals = StructureAwareTransitionPlanner.StructureSignals(phrase, outro(80_000L)))!!
        assertEquals(16_000L, decision.plan.startBoundaryFrame)
        assertEquals(32_000L, decision.record.phraseStartSourceFrame)
        assertEquals(40_000L, decision.record.mixOutAudibleFrame)
        assertEquals(80_000L, decision.record.mixOutSourceFrame)
        assertEquals("phrase", decision.record.mode)
        assertTrue(decision.plan.phases.last().outgoing.endFrame <= 40_000L)
    }

    @Test
    fun `outro-only fallback keeps the full late envelope without double-counting absolute end`() {
        val result = plan(outroAnatomy = outro(200_000L))!!
        assertEquals(168_000L, result.startBoundaryFrame)
        assertEquals(200_000L, result.phases.last().outgoing.endFrame)
    }

    @Test
    fun `70 - review-patch - compression prefers usable duration over a later tiny fit (superseded 7_5)`() {
        // SUPERSEDED by Story 7.5's approved precedence (sprint-change-proposal-2026-10-31 §3):
        // the old policy accepted the LATEST bar admitting the 4-bar minimum (start 20_000,
        // length 16_000); the new policy genuinely compresses only when no full class fits and
        // then prefers USABLE duration over a later tiny fit — the earliest bar (8_000) with
        // the maximum remaining runway (28_000) wins, recorded as compressed-bar.
        val decision = StructureAwareTransitionPlanner.decide(
            playingGrid = grid, playingTempo = 1f, playingAudibleNow = 5_000L,
            playingRemainingAudibleFrames = 200_000L, mixWindowBars = 8,
            structureSignals = StructureAwareTransitionPlanner.StructureSignals(null, outro(36_000L)),
        )!!
        assertEquals(8_000L, decision.plan.startBoundaryFrame)
        assertEquals(36_000L, decision.plan.phases.last().outgoing.endFrame)
        assertEquals("compressed-bar", decision.record.selectionOutcome)
        assertEquals(8_000L, decision.record.alignmentAudibleFrame)
    }

    @Test
    fun `passed and imminent ceilings produce a prompt short envelope`() {
        for (ceiling in listOf(4_000L, 5_500L)) {
            val result = plan(outroAnatomy = outro(ceiling))!!
            assertEquals(5_000L, result.startBoundaryFrame)
            assertTrue(result.phases.last().outgoing.endFrame > 5_000L)
            assertTrue(result.phases.last().outgoing.endFrame <= 29_000L)
        }
    }

    @Test
    fun `Story 6_3 - low confidence outro does not constrain MVP timing`() {
        assertEquals(plan(), plan(outroAnatomy = outro(1L).copy(confidence = 0f)))
    }

    @Test
    fun `AC-1 - the start snaps to the latest viable phrase boundary`() {
        val result = plan(phrase = phraseMap(16_000L, 32_000L))

        assertEquals(32_000L, result?.startBoundaryFrame)
        assertEquals(32_000L + 32_000L, result?.phases?.last()?.outgoing?.endFrame)
    }

    @Test
    fun `AC-3 - the mix-out point is a hard ceiling that compresses the window`() {
        // SUPERSEDED by Story 7.5: the old policy kept the LATEST phrase boundary compressed to
        // the runway (start 32_000, 20_000 envelope - the owner-reported "latest short" shape).
        // The approved full-fits-first precedence now takes the EARLIER phrase whose FULL
        // 32_000 window still clears the 52_000 ceiling: A = 16_000, S = 16_000, E = 48_000.
        val result = plan(phrase = phraseMap(16_000L, 32_000L), outroAnatomy = outro(52_000L))!!

        assertTrue(result != null)
        assertEquals(16_000L, result!!.startBoundaryFrame)
        assertTrue(result.phases.last().outgoing.endFrame <= 52_000L)
    }

    @Test
    fun `AC-3 - with no viable phrase boundary it degrades to a shortened bar-phase envelope above the floor`() {
        // SUPERSEDED by Story 7.5 compression semantics: no full class fits the 30_000 ceiling,
        // so the bar compression class aligns to the first bar after `now` (8_000) and uses the
        // maximum remaining runway (22_000) - still above the 16_000 (4 bars) floor and ending
        // exactly at the ceiling, honestly recorded as compressed-bar instead of the old
        // "latest 4-bar minimum" shape.
        val result = plan(phrase = phraseMap(16_000L, 32_000L), outroAnatomy = outro(30_000L))

        assertTrue(result != null)
        assertEquals(8_000L, result!!.startBoundaryFrame)
        val end = result.phases.last().outgoing.endFrame
        assertTrue(end <= 30_000L)
        assertTrue(end - result.startBoundaryFrame >= 4L * 4_000L)
    }

    @Test
    fun `AC-4 - absent structure signals degrade to the MVP planner result exactly`() {
        val structured = plan()
        val mvp = TransitionPlanner.planTransition(
            playingGrid = grid,
            playingTempo = 1f,
            playingAudibleNow = 5_000L,
            playingRemainingAudibleFrames = 200_000L,
            mixWindowBars = 8,
        )

        assertEquals(mvp, structured)
    }

    @Test
    fun `AC-4 - low-confidence structure signals are not trusted and degrade to the MVP planner`() {
        val structured = plan(phrase = phraseMap(16_000L, 32_000L, confidence = 0.1f), outroAnatomy = outro(44_000L).copy(confidence = 0.1f))
        val mvp = TransitionPlanner.planTransition(
            playingGrid = grid,
            playingTempo = 1f,
            playingAudibleNow = 5_000L,
            playingRemainingAudibleFrames = 200_000L,
            mixWindowBars = 8,
        )

        assertEquals(mvp, structured)
    }

    @Test
    fun `AC-6 - degenerate inputs fail closed without throwing`() {
        assertNull(
            StructureAwareTransitionPlanner.planTransition(
                playingGrid = grid,
                playingTempo = 0f,
                playingAudibleNow = 0L,
                playingRemainingAudibleFrames = 10_000L,
                mixWindowBars = 8,
                structureSignals = StructureAwareTransitionPlanner.StructureSignals(null, null),
            ),
        )
        assertNull(plan(remaining = 0L))
    }

    // --- Story 8.6 (AD-30): the Owner Cue as the PREFERRED Alignment Point candidate -----------

    @Test
    fun `Story 8_6 - a cued phrase boundary is the preferred Alignment Point and skips the default search`() {
        // Two boundaries full-fit (ceiling = coda 205_000); the default search is latest-first
        // (32_000 — the AC-1 pin), but the cue anchors A at the EARLIER 16_000 boundary: the
        // default search is skipped, the envelope keeps the FULL window D = max(32_000, 0) and
        // the outcome rides the closed vocabulary with cueHonored = true.
        // Provenance, not authority (the Code Map contract): the doc's stored barIndex (99 —
        // the true 1-based reading is 5) and phrase label (OUTRO — the block containing bar 5
        // of this map is UP) are deliberately WRONG; only snappedBarFrame is consumed, so the
        // phrase lane (16_000 IS a boundary of the current Effective phrase map) still anchors.
        val decision = decide(
            phrase = phraseMap(16_000L, 32_000L),
            ownerCue = OwnerCueDoc(
                exactFrame = 16_000L,
                snappedBarFrame = 16_000L,
                barIndex = 99L,
                phraseLabel = PhraseMapDoc.PhraseLabel.OUTRO,
            ),
        )
        assertEquals(16_000L, decision.plan.startBoundaryFrame)
        assertEquals(48_000L, decision.plan.phases.last().outgoing.endFrame)
        assertEquals(16_000L, decision.record.alignmentAudibleFrame)
        assertEquals(32_000L, decision.record.requestedDurationAudibleFrames)
        assertEquals("full-phrase", decision.record.selectionOutcome)
        assertEquals("phrase", decision.record.mode)
        assertEquals(16_000L, decision.record.phraseStartSourceFrame)
        assertEquals(true, decision.record.usedPhraseMap, "the phrase lane and the usedPhraseMap flag agree")
        assertNull(decision.record.degradeReason)
        assertEquals(true, decision.record.cueHonored)
        assertNull(decision.record.cueNotHonoredReason)
        assertEquals(16_000L, decision.record.cueAnchorSourceFrame)
    }

    @Test
    fun `Story 8_6 - a cued plain bar line anchors the bar lane`() {
        // No phrase map: the cue at the 20_000 bar line (bar 6) cannot be a phrase boundary, so
        // it anchors in the bar lane at its OWN bar line (A = 20_000, S = 20_000 at zero
        // run-up, E = 52_000 <= coda 205_000).
        val decision = decide(ownerCue = cue(20_000L))
        assertEquals(20_000L, decision.plan.startBoundaryFrame)
        assertEquals(52_000L, decision.plan.phases.last().outgoing.endFrame)
        assertEquals(20_000L, decision.record.alignmentAudibleFrame)
        assertEquals("full-bar", decision.record.selectionOutcome)
        assertEquals("bar", decision.record.mode)
        assertNull(decision.record.phraseStartSourceFrame)
        assertEquals(true, decision.record.cueHonored)
        assertNull(decision.record.cueNotHonoredReason, "an honored cue carries no not-honored reason")
        assertEquals(20_000L, decision.record.cueAnchorSourceFrame)
    }

    @Test
    fun `Story 8_6 - an early cue moves the whole envelope earlier at the same duration, never extended to the ceiling`() {
        val cued = decide(phrase = phraseMap(16_000L, 32_000L), ownerCue = cue(16_000L))
        val uncued = decide(phrase = phraseMap(16_000L, 32_000L))
        val cuedLength = cued.plan.phases.last().outgoing.endFrame - cued.plan.startBoundaryFrame
        val uncuedLength = uncued.plan.phases.last().outgoing.endFrame - uncued.plan.startBoundaryFrame
        assertEquals(uncuedLength, cuedLength, "the early cue keeps the same total duration D")
        assertTrue(cued.plan.startBoundaryFrame < uncued.plan.startBoundaryFrame, "the whole envelope moves earlier")
        assertTrue(cued.plan.phases.last().outgoing.endFrame < uncued.plan.phases.last().outgoing.endFrame,
            "the handoff completes earlier")
        assertTrue(cued.plan.phases.last().outgoing.endFrame < 205_000L,
            "the envelope is never extended toward the (far) ceiling to fill the cue's head start")
    }

    @Test
    fun `Story 8_6 - a cue admitting only genuine compression is not honored and the default outcome is recorded unchanged`() {
        // Ceiling 52_000 (trusted mix-out). The cue at the 32_000 bar line: its FULL envelope
        // ends at 64_000 > ceiling -> the full class fails; a compressed envelope at the cue
        // WOULD fit (S' = max(32_000, 5_000) = 32_000, usable 20_000 >= the 16_000 floor) ->
        // cue-compression-only (compression-honoring deferred wholesale). The untouched default
        // search still delivers its own latest full fit: A = 16_000, S = 16_000, E = 48_000.
        val decision = decide(phrase = phraseMap(16_000L), outroAnatomy = outro(52_000L), ownerCue = cue(32_000L))
        assertEquals(16_000L, decision.plan.startBoundaryFrame)
        assertEquals(48_000L, decision.plan.phases.last().outgoing.endFrame)
        assertEquals("full-phrase", decision.record.selectionOutcome)
        assertEquals("phrase", decision.record.mode)
        assertEquals(false, decision.record.cueHonored)
        assertEquals("cue-compression-only", decision.record.cueNotHonoredReason)
        assertEquals(32_000L, decision.record.cueAnchorSourceFrame)
    }

    @Test
    fun `Story 8_6 - a cue past the Mix-Out ceiling anchors no viable envelope and records the default outcome`() {
        // Cue at the 56_000 bar line, past the 52_000 trusted ceiling: no full envelope fits
        // and no compressed one can anchor there (A > ceiling) -> cue-no-viable-envelope; the
        // default search proceeds unchanged.
        val decision = decide(phrase = phraseMap(16_000L), outroAnatomy = outro(52_000L), ownerCue = cue(56_000L))
        assertEquals(16_000L, decision.plan.startBoundaryFrame)
        assertEquals("full-phrase", decision.record.selectionOutcome)
        assertEquals(false, decision.record.cueHonored)
        assertEquals("cue-no-viable-envelope", decision.record.cueNotHonoredReason)
        assertEquals(56_000L, decision.record.cueAnchorSourceFrame)
    }

    @Test
    fun `Story 8_6 - a cue whose runway sits below the minimum-envelope floor is not honored and the prompt default survives`() {
        // Ceiling 20_000 (trusted mix-out), cue at the 16_000 bar line, run-up 40_000:
        // S = 16_000 - 40_000 < lead -> the full class fails; the clamped compressed envelope
        // at the cue has usable = 20_000 - 5_000 = 15_000 < the 16_000 (4-bar) floor ->
        // cue-no-viable-envelope. The untouched default search finds nothing above the floor
        // either and delivers the emergency prompt exit, recorded WITH the cue reason.
        val decision = decide(outroAnatomy = outro(20_000L), runUp = 40_000L, ownerCue = cue(16_000L))
        assertEquals("prompt", decision.record.mode)
        assertEquals("prompt", decision.record.selectionOutcome)
        assertEquals(5_000L, decision.plan.startBoundaryFrame)
        assertEquals(20_000L, decision.plan.phases.last().outgoing.endFrame)
        assertEquals(false, decision.record.cueHonored)
        assertEquals("cue-no-viable-envelope", decision.record.cueNotHonoredReason)
        assertEquals(16_000L, decision.record.cueAnchorSourceFrame)
    }

    @Test
    fun `Story 8_6 - a degenerate cue reading (before bar 1) is evaluated and honestly not honored`() {
        // snappedBarFrame null: the honest "before bar 1" re-snap — the cue cannot anchor, so
        // it is recorded not-honored while the default (byte-identical MVP delegation) plan
        // still delivers.
        val degenerate = OwnerCueDoc(exactFrame = 3_000L)
        val decision = decide(ownerCue = degenerate)
        assertEquals(
            TransitionPlanner.planTransition(grid, 1f, 5_000L, 200_000L, 8)!!,
            decision.plan,
            "the default plan is byte-identical to the uncued search",
        )
        assertEquals(false, decision.record.cueHonored)
        assertEquals("cue-no-viable-envelope", decision.record.cueNotHonoredReason)
        assertNull(decision.record.cueAnchorSourceFrame)
        assertNull(decision.record.alignmentAudibleFrame)
        assertEquals("mvp", decision.record.mode)
    }

    @Test
    fun `Story 8_6 - a cue behind the playhead anchors no viable envelope and the default outcome is delivered`() {
        // The most common stale-cue case in a live set: the cue's bar line (16_000) is BEHIND
        // the playhead (lead 20_000), so the alignment itself is unreachable — S = A - R =
        // 16_000 < lead fails the full/extended class and the compressed classification also
        // refuses (A < lead) -> cue-no-viable-envelope. The untouched default search (the
        // byte-identical MVP delegation here) delivers its own outcome unchanged.
        val decision = decide(now = 20_000L, ownerCue = cue(16_000L))
        assertEquals(
            TransitionPlanner.planTransition(grid, 1f, 20_000L, 200_000L, 8)!!,
            decision.plan,
            "the default plan is byte-identical to the uncued search",
        )
        assertEquals("mvp", decision.record.mode)
        assertEquals(false, decision.record.cueHonored)
        assertEquals("cue-no-viable-envelope", decision.record.cueNotHonoredReason)
        assertEquals(16_000L, decision.record.cueAnchorSourceFrame)
    }

    @Test
    fun `Story 8_6 - a cue whose stored snap is off the current Effective lattice fails closed to no-viable`() {
        // e.g. the calibration doc was cleared/corrupted without the re-snap landing: the
        // stored bar line 90_001 is off the 1_000 beat lattice and converts to no anchor.
        val decision = decide(ownerCue = cue(90_001L))
        assertEquals(
            TransitionPlanner.planTransition(grid, 1f, 5_000L, 200_000L, 8)!!,
            decision.plan,
        )
        assertEquals(false, decision.record.cueHonored)
        assertEquals("cue-no-viable-envelope", decision.record.cueNotHonoredReason)
        assertEquals(90_001L, decision.record.cueAnchorSourceFrame)
    }

    @Test
    fun `Story 8_6 - a cued extended fit with a long run-up keeps D = max(W, R) at the cue`() {
        // A = 20_000, R = 24_000 > W = 32_000? No: 24_000 < 32_000 -> D = 32_000... use R = 40_000:
        // S = 20_000 - 40_000 < lead -> the cue at 20_000 cannot anchor. Cue at 80_000 instead:
        // S = 40_000 >= lead, D = max(32_000, 40_000) = 40_000, E = 80_000 <= coda 205_000 ->
        // honored extended-bar (the class outcome the default extended classes record).
        val decision = decide(runUp = 40_000L, ownerCue = cue(80_000L))
        assertEquals(40_000L, decision.plan.startBoundaryFrame)
        assertEquals(80_000L, decision.plan.phases.last().outgoing.endFrame)
        assertEquals(80_000L, decision.record.alignmentAudibleFrame)
        assertEquals(40_000L, decision.record.requestedDurationAudibleFrames)
        assertEquals("extended-bar", decision.record.selectionOutcome)
        assertEquals(true, decision.record.cueHonored)
        assertNull(decision.record.cueNotHonoredReason, "an honored cue carries no not-honored reason")
        assertEquals(80_000L, decision.record.cueAnchorSourceFrame)
    }

    @Test
    fun `Story 8_6 - no-cue decisions record no cue fields on the structured and MVP lanes alike`() {
        val structured = decide(phrase = phraseMap(32_000L))
        assertNull(structured.record.cueHonored)
        assertNull(structured.record.cueNotHonoredReason)
        assertNull(structured.record.cueAnchorSourceFrame)
        val mvp = decide()
        assertNull(mvp.record.cueHonored)
        assertNull(mvp.record.cueNotHonoredReason)
        assertNull(mvp.record.cueAnchorSourceFrame)
        // The plan itself is unchanged (the AC-4 pin keeps holding — asserted there too).
    }

    @Test
    fun `Story 8_6 - an S-unreachable cue with a surviving compressed fit records cue-compression-only`() {
        // Owner ruling (the spec's frozen Decisions bullet): the reason is keyed to the failure
        // MODE. Ceiling 52_000 (trusted mix-out), cue at the 16_000 bar line, run-up 40_000:
        // the full/extended class fails on REACHABILITY (S = 16_000 - 40_000 = -24_000 < lead
        // 5_000) while the clamped compressed envelope at the cue fits (S' = lead 5_000, usable
        // 47_000 >= the 16_000 floor) -> cue-compression-only, NOT cue-no-viable-envelope. The
        // untouched default search delivers its own outcome unchanged: the extended bar fit
        // A = 52_000, S = 12_000, E = 52_000.
        val decision = decide(outroAnatomy = outro(52_000L), runUp = 40_000L, ownerCue = cue(16_000L))
        assertEquals(12_000L, decision.plan.startBoundaryFrame)
        assertEquals(52_000L, decision.plan.phases.last().outgoing.endFrame)
        assertEquals(52_000L, decision.record.alignmentAudibleFrame)
        assertEquals(40_000L, decision.record.requestedDurationAudibleFrames)
        assertEquals("extended-bar", decision.record.selectionOutcome)
        assertEquals("bar", decision.record.mode)
        assertEquals(false, decision.record.cueHonored)
        assertEquals("cue-compression-only", decision.record.cueNotHonoredReason)
        assertEquals(16_000L, decision.record.cueAnchorSourceFrame)
    }

    @Test
    fun `Story 8_6 - a cue on a phrase boundary with a long run-up honors the extended-phrase class`() {
        // run-up 40_000 > the selected window 32_000 -> D = max(W, R) = 40_000 (the extended
        // class). The cue sits ON the 200_000 phrase boundary: A = 200_000, S = A - R = 160_000
        // >= lead 5_000, E = S + D = 200_000 = A exactly (the aligned-beat handoff), recorded
        // extended-phrase with cueHonored = true and the cue anchor as the phrase source.
        val decision = decide(phrase = phraseMap(200_000L), runUp = 40_000L, ownerCue = cue(200_000L))
        assertEquals(160_000L, decision.plan.startBoundaryFrame)
        assertEquals(200_000L, decision.plan.phases.last().outgoing.endFrame)
        assertEquals(200_000L, decision.record.alignmentAudibleFrame)
        assertEquals(40_000L, decision.record.requestedDurationAudibleFrames)
        assertEquals("extended-phrase", decision.record.selectionOutcome)
        assertEquals("phrase", decision.record.mode)
        assertEquals(200_000L, decision.record.phraseStartSourceFrame)
        assertEquals(true, decision.record.usedPhraseMap, "the phrase lane and the usedPhraseMap flag agree")
        assertNull(decision.record.degradeReason)
        assertEquals(true, decision.record.cueHonored)
        assertNull(decision.record.cueNotHonoredReason)
        assertEquals(200_000L, decision.record.cueAnchorSourceFrame)
    }

    @Test
    fun `Story 8_6 - the same cue honors at the small window and fails honestly at a larger window`() {
        // D = max(W, R) grows with the selected window: the SAME cue at the 32_000 bar line
        // (trusted ceiling 150_000, run-up 0) honors at the 8-bar window (E = 64_000 <= 150_000)
        // but at the 64-bar window the full/extended class no longer fits (E = 288_000 >
        // ceiling) while a compressed envelope at the cue would fit (S' = 32_000, usable
        // 118_000 >= the floor) -> the classification flips to cue-compression-only and the
        // default search delivers its own compressed-bar outcome (S' = 8_000, end at the
        // ceiling).
        val smallWindow = decide(ownerCue = cue(32_000L), mixWindowBars = 8, outroAnatomy = outro(150_000L))
        assertEquals(32_000L, smallWindow.plan.startBoundaryFrame)
        assertEquals(64_000L, smallWindow.plan.phases.last().outgoing.endFrame)
        assertEquals("full-bar", smallWindow.record.selectionOutcome)
        assertEquals(true, smallWindow.record.cueHonored)
        val largeWindow = decide(ownerCue = cue(32_000L), mixWindowBars = 64, outroAnatomy = outro(150_000L))
        assertEquals(8_000L, largeWindow.plan.startBoundaryFrame)
        assertEquals(150_000L, largeWindow.plan.phases.last().outgoing.endFrame)
        assertEquals("compressed-bar", largeWindow.record.selectionOutcome)
        assertEquals(false, largeWindow.record.cueHonored)
        assertEquals("cue-compression-only", largeWindow.record.cueNotHonoredReason)
        assertEquals(32_000L, largeWindow.record.cueAnchorSourceFrame)
    }

    @Test
    fun `Story 8_7 - the 166 control fixture delegates to the legacy MVP planner byte-identically with no owner documents`() {
        // The real CAP-1 control values: anchor 1_032_480, interval 16_352. With no structure
        // signals and zero run-up, `decide()` must delegate to the legacy MVP planner unchanged —
        // this is the control's derivation-side byte-identity twin (AC-1).
        val controlGrid = BeatGrid(startFrame = 1_032_480L, intervalFrames = 16_352L)
        val now = 2_000_000L
        val remaining = 3_000_000L
        val expected = TransitionPlanner.planTransition(
            controlGrid, 1f, now, remaining, 16, ClassicCrossfadePattern,
        )!!
        val decision = StructureAwareTransitionPlanner.decide(
            playingGrid = controlGrid,
            playingTempo = 1f,
            playingAudibleNow = now,
            playingRemainingAudibleFrames = remaining,
            mixWindowBars = 16,
            pattern = ClassicCrossfadePattern,
            structureSignals = StructureAwareTransitionPlanner.StructureSignals(null, null),
            incomingRunUpFrames = 0L,
        )!!
        assertEquals(expected, decision.plan)
        assertEquals("mvp", decision.record.mode)
        assertNull(decision.record.cueHonored)
        assertNull(decision.record.cueNotHonoredReason)
        assertNull(decision.record.cueAnchorSourceFrame)
        assertNull(decision.record.ownerGridUsed)
    }
}
