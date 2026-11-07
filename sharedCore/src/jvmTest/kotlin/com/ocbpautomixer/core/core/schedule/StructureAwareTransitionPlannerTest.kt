package com.ocbpautomixer.core.core.schedule

import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.analysis.OutroAnatomyDoc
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
}
