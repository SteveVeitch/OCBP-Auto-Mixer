package com.ocbpautomixer.core.core.schedule

import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.audio.GainRamp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Story 3.4, Task 1: pure transition math — bar-aligned start selection over a [BeatGrid] +
 * committed tempo (single-lane via [BarPhaseMath]), plus the two-space envelope pair.
 *
 * Hand-computable fixture (matching `BarPhaseMathTest`): interval 1000 @ tempo 1 -> bar = 4000.
 */
class TransitionPlannerTest {

    @Test
    fun `planTransition prefers the LATEST viable boundary, not the earliest, when ample runway remains`() {
        val grid = BeatGrid(startFrame = 0L, intervalFrames = 1000L)
        // Story 3.8: with a modest but real amount of extra runway beyond the bare minimum
        // lead+window (9 bars), the LATEST viable boundary sits several bars later than the
        // earliest one - proving the fix actually changed the selection, not just re-derived the
        // same answer. now=5000 (mid-bar [4000,8000)); codaLimit = 5000+53000 = 58000. Candidates
        // from 5000: 8000,12000,16000,20000,24000,28000,... Latest start with
        // start+32000<=58000 is 24000 (24000+32000=56000<=58000; 28000+32000=60000>58000 fails).
        val plan = TransitionPlanner.planTransition(
            playingGrid = grid,
            playingTempo = 1f,
            playingAudibleNow = 5000L,
            playingRemainingAudibleFrames = 53_000L,
            mixWindowBars = 8,
        )
        assertEquals(24000L, plan?.startBoundaryFrame)
        assertEquals(GainRamp(startFrame = 24000L, endFrame = 56000L, startGain = 1f, endGain = 0f), plan?.outgoing)
        assertEquals(GainRamp(startFrame = 0L, endFrame = 32000L, startGain = 0f, endGain = 1f), plan?.incoming)
    }

    @Test
    fun `when even the lead-honoring boundary would overrun the coda the plan degrades to the earliest possible boundary`() {
        val grid = BeatGrid(startFrame = 0L, intervalFrames = 1000L)
        // Limit = 5000 + 37000 = 42000. Lead boundary 12000 + 32000 window = 44000 > limit;
        // every later boundary ends even further out (fixed window length), so ALL fail and the
        // planner degrades to the FIRST boundary >= audibleNow: 8000 (overrun disclosed upstream).
        val plan = TransitionPlanner.planTransition(
            playingGrid = grid,
            playingTempo = 1f,
            playingAudibleNow = 5000L,
            playingRemainingAudibleFrames = 37_000L,
            mixWindowBars = 8,
        )
        assertEquals(8000L, plan?.startBoundaryFrame)
        assertEquals(GainRamp(startFrame = 8000L, endFrame = 40000L, startGain = 1f, endGain = 0f), plan?.outgoing)
    }

    @Test
    fun `a boundary exactly on audibleNow counts as reachable for the degraded start`() {
        val grid = BeatGrid(startFrame = 0L, intervalFrames = 1000L)
        // now=8000 sits ON a bar edge; remaining=1 makes every fit impossible (limit 8001).
        // Degraded start = the boundary we're standing on: 8000 itself.
        val plan = TransitionPlanner.planTransition(
            playingGrid = grid,
            playingTempo = 1f,
            playingAudibleNow = 8000L,
            playingRemainingAudibleFrames = 1L,
            mixWindowBars = 8,
        )
        assertEquals(8000L, plan?.startBoundaryFrame)
        assertEquals(GainRamp(startFrame = 8000L, endFrame = 40000L, startGain = 1f, endGain = 0f), plan?.outgoing)
    }

    @Test
    fun `the committed tempo scales both the start boundary and the window`() {
        val grid = BeatGrid(startFrame = 0L, intervalFrames = 1000L)
        // Effective beat interval at 1.04f = round(1000/1.04) = 962 -> bar = 3848.
        // now=0 is exactly on the anchor boundary, so b0=0, b1=3848 -> lead start = 3848.
        // Story 3.8: runway is EXACTLY lead(1)+window(8)=9 bars (9*3848=34632) - the minimum
        // possible, leaving only ONE viable boundary. This isolates "tempo scaling still works"
        // from "latest-boundary selection" (already covered by the test above) on purpose.
        val plan = TransitionPlanner.planTransition(
            playingGrid = grid,
            playingTempo = 1.04f,
            playingAudibleNow = 0L,
            playingRemainingAudibleFrames = 34_632L,
            mixWindowBars = 8,
        )
        assertEquals(3848L, plan?.startBoundaryFrame)
        assertEquals(GainRamp(startFrame = 3848L, endFrame = 34632L, startGain = 1f, endGain = 0f), plan?.outgoing)
        assertEquals(30784L, plan?.incoming?.endFrame)
    }

    @Test
    fun `the two ramps live in different deck spaces by construction`() {
        val grid = BeatGrid(startFrame = 0L, intervalFrames = 1000L)
        val plan = TransitionPlanner.planTransition(
            playingGrid = grid,
            playingTempo = 1f,
            playingAudibleNow = 5000L,
            playingRemainingAudibleFrames = 53_000L,
            mixWindowBars = 8,
        )!!
        // Outgoing: PLAYING deck's audible space, anchored at the shared start boundary.
        assertEquals(24000L, plan.outgoing.startFrame)
        assertEquals(plan.startBoundaryFrame, plan.outgoing.startFrame)
        // Incoming: ITS OWN audible space, counted from 0 (it has not sounded yet).
        assertEquals(0L, plan.incoming.startFrame)
        assertEquals(plan.outgoing.endFrame - plan.outgoing.startFrame, plan.incoming.endFrame)
        // Envelope shape: incoming low -> near parity; outgoing mirrored fade.
        assertEquals(0f, plan.incoming.startGain)
        assertEquals(1f, plan.incoming.endGain)
        assertEquals(1f, plan.outgoing.startGain)
        assertEquals(0f, plan.outgoing.endGain)
    }

    @Test
    fun `a realistic multi-minute remaining runway pushes the transition close to the track's own end, not near its start - Story 3-8`() {
        // A plausible real track: 128 BPM at 48kHz -> beat interval 22500 frames -> bar 90000
        // frames (~1.875s/bar). now=500_000 (a few bars into the track); remaining=11_000_000
        // (~229s left, i.e. nearly the whole track) - the exact scenario Story 3.8 fixes: with
        // ample runway remaining, the OLD (earliest-viable) behavior would have picked a boundary
        // only ~1 bar past `now`; the NEW (latest-viable) behavior must instead land close to the
        // END of that runway.
        val grid = BeatGrid(startFrame = 0L, intervalFrames = 22_500L)
        val playingAudibleNow = 500_000L
        val remaining = 11_000_000L
        val mixWindowBars = 8

        val plan = TransitionPlanner.planTransition(
            playingGrid = grid,
            playingTempo = 1f,
            playingAudibleNow = playingAudibleNow,
            playingRemainingAudibleFrames = remaining,
            mixWindowBars = mixWindowBars,
        )

        requireNotNull(plan)
        // Tightened on review (Story 3.8): the fix must push the boundary past the MIDPOINT of the
        // remaining runway ("closer to the runway's end than its start", per this story's Task 2
        // pin) - a boundary merely 3x the lead+window minimum would sit at ~2_930_000 of a runway
        // ending at 11_500_000 and must fail. (The true latest boundary here is 10_710_000.)
        val midpoint = playingAudibleNow + remaining / 2
        assertTrue(
            plan.startBoundaryFrame > midpoint,
            "expected the transition past the runway's midpoint ($midpoint), was ${plan.startBoundaryFrame} - " +
                "the fix must push the transition toward the runway's END, not its start",
        )
        // Sanity: still genuinely completes at or before the coda, never overrunning it.
        assertTrue(plan.outgoing.endFrame <= playingAudibleNow + remaining)
    }

    @Test
    fun `an extremely long remaining runway is bounded by MAX_CANDIDATE_BARS without crashing or hanging - Story 3-8 AC-4`() {
        val grid = BeatGrid(startFrame = 0L, intervalFrames = 1000L)
        // Far beyond any realistic track length - a defensive/pathological-input check only.
        // bar=4000 (interval 1000, tempo 1); remaining 50e9 -> remainingBars = 12_500_000, far
        // past MAX_CANDIDATE_BARS, so the cap MUST engage: candidateCount clamps to 2000 and the
        // latest selectable boundary is candidates[1999] = 7_996_000 (NOT ~50e9). This exact
        // assertion proves the cap genuinely bounds the scan rather than merely not crashing.
        val plan = TransitionPlanner.planTransition(
            playingGrid = grid,
            playingTempo = 1f,
            playingAudibleNow = 0L,
            playingRemainingAudibleFrames = 50_000_000_000L,
            mixWindowBars = 8,
        )
        assertEquals(
            7_996_000L,
            plan?.startBoundaryFrame,
            "the latest boundary reachable under the MAX_CANDIDATE_BARS cap must be candidates[1999]",
        )
    }

    @Test
    fun `fail-closed inputs yield null`() {
        val grid = BeatGrid(startFrame = 0L, intervalFrames = 1000L)
        assertNull(
            TransitionPlanner.planTransition(
                BeatGrid(startFrame = 0L, intervalFrames = 0L), 1f, 5000L, 10_000_000L, 8,
            ),
            "empty grid",
        )
        assertNull(
            TransitionPlanner.planTransition(grid, 1f, 5000L, 0L, 8),
            "zero runway",
        )
        assertNull(
            TransitionPlanner.planTransition(grid, 1f, 5000L, -1L, 8),
            "negative runway",
        )
        assertNull(
            TransitionPlanner.planTransition(grid, 1f, 5000L, 10_000_000L, 0),
            "zero mix window",
        )
        assertNull(
            TransitionPlanner.planTransition(grid, 1f, 5000L, 10_000_000L, -3),
            "negative mix window",
        )
        assertNull(
            TransitionPlanner.planTransition(grid, Float.NaN, 5000L, 10_000_000L, 8),
            "NaN tempo",
        )
        assertNull(
            TransitionPlanner.planTransition(grid, 0f, 5000L, 10_000_000L, 8),
            "zero tempo",
        )
    }

    @Test
    fun `gainAt interpolates linearly holds after the end and holds startGain before the start`() {
        // Story 3.10 AC-4: below startFrame a ramp now holds ITS OWN startGain — a fade-out
        // (startGain = 1) is value-identical to the old identity behavior, while a phase-rolled
        // fade-in (startGain = 0, startFrame = preRoll > 0) is silent through its pre-roll.
        val fadeIn = GainRamp(startFrame = 100L, endFrame = 300L, startGain = 0f, endGain = 1f)
        assertEquals(0f, fadeIn.gainAt(99L), "before the ramp: hold startGain (silent pre-roll for a fade-in)")
        assertEquals(0f, fadeIn.gainAt(100L), "ramp head")
        assertEquals(0.5f, fadeIn.gainAt(200L), "midpoint")
        assertEquals(1f, fadeIn.gainAt(300L), "ramp tail")
        assertEquals(1f, fadeIn.gainAt(999L), "after the end: HOLD endGain")

        val fadeOut = GainRamp(startFrame = 100L, endFrame = 300L, startGain = 1f, endGain = 0f)
        assertEquals(1f, fadeOut.gainAt(99L), "fade-out: startGain is identity, unchanged")
        assertEquals(0.25f, fadeOut.gainAt(250L))
        assertEquals(0f, fadeOut.gainAt(300L))
        assertEquals(0f, fadeOut.gainAt(999L), "an outgoing deck stays silent until stopped")
    }

    @Test
    fun `GainRamp construction guards fail closed`() {
        assertFailsWith<IllegalArgumentException> { GainRamp(100L, 100L, 0f, 1f) }
        assertFailsWith<IllegalArgumentException> { GainRamp(200L, 100L, 0f, 1f) }
        assertFailsWith<IllegalArgumentException> { GainRamp(100L, 300L, Float.NaN, 1f) }
        assertFailsWith<IllegalArgumentException> { GainRamp(100L, 300L, 0f, 1.5f) }
        assertFailsWith<IllegalArgumentException> { GainRamp(100L, 300L, -0.1f, 1f) }
    }

    @Test
    fun `previewMixStartFrame at identity tempo matches planTransition's own now-0 latest-viable search`() {
        val grid = BeatGrid(startFrame = 0L, intervalFrames = 1000L)
        // Same fixture shape as the class's first test (codaLimit 58000, mixWindowBars 8, window
        // 32000) but with "now" pinned to 0 (matching this function's own documented contract:
        // armCommittedTransition always plans a fresh track's transition from near-zero audible
        // position) - hand-computed: candidates from 0 are 0,4000,8000,...; the LATEST one whose
        // start+32000 <= 58000 is 24000 (24000+32000=56000<=58000; 28000+32000=60000>58000 fails).
        val mixStart = TransitionPlanner.previewMixStartFrame(
            grid = grid,
            tempo = 1f,
            totalSourceFrames = 58_000L,
            mixWindowBars = 8,
        )
        assertEquals(24_000L, mixStart)
    }

    @Test
    fun `previewMixStartFrame converts between source and audible frame space through the committed tempo`() {
        val grid = BeatGrid(startFrame = 0L, intervalFrames = 1000L)
        // Double tempo halves BOTH the audible-space duration AND the grid's own effective beat
        // spacing (BarPhaseMath.effectiveBeatIntervalFrames divides by tempo too): 116_000 source
        // frames / 2.0 = 58_000 audible frames; effective interval 1000/2.0=500, bar=2000.
        // Candidates from 0: 0,2000,4000,...; window = 8*2000=16000; latest start with
        // start+16000<=58000 is 42000 (42000+16000=58000<=58000; 44000+16000=60000>58000 fails).
        // Converted back to SOURCE space (* tempo): 42000*2.0=84000.
        val mixStart = TransitionPlanner.previewMixStartFrame(
            grid = grid,
            tempo = 2f,
            totalSourceFrames = 116_000L,
            mixWindowBars = 8,
        )
        assertEquals(84_000L, mixStart)
    }

    @Test
    fun `previewMixStartFrame returns null for non-positive totalSourceFrames or degenerate tempo`() {
        val grid = BeatGrid(startFrame = 0L, intervalFrames = 1000L)
        assertNull(TransitionPlanner.previewMixStartFrame(grid, 1f, 0L, 8), "zero total frames")
        assertNull(TransitionPlanner.previewMixStartFrame(grid, 1f, -1L, 8), "negative total frames")
        assertNull(TransitionPlanner.previewMixStartFrame(grid, 0f, 58_000L, 8), "zero tempo")
        assertNull(TransitionPlanner.previewMixStartFrame(grid, Float.NaN, 58_000L, 8), "NaN tempo")
    }

    @Test
    fun `previewMixStartFrame returns null when planTransition itself fails closed (no window fits)`() {
        val grid = BeatGrid(startFrame = 0L, intervalFrames = 1000L)
        // mixWindowBars <= 0 is planTransition's own fail-closed guard (line 74) - propagated
        // through unchanged.
        assertNull(TransitionPlanner.previewMixStartFrame(grid, 1f, 58_000L, 0))
    }

    // --- Mix-patterns: the pattern parameter flows through planning and stay backward-compatible ---

    @Test
    fun `the default pattern keeps the plan a single classic phase while the downgraded accessors stay valid - mix-patterns`() {
        val grid = BeatGrid(startFrame = 0L, intervalFrames = 1000L)
        val plan = TransitionPlanner.planTransition(
            playingGrid = grid,
            playingTempo = 1f,
            playingAudibleNow = 5000L,
            playingRemainingAudibleFrames = 53_000L,
            mixWindowBars = 8,
        )!!
        assertEquals(1, plan.phases.size, "the default pattern must remain the historical single phase")
        assertEquals(GainRamp(24000L, 56000L, 1f, 0f), plan.outgoing, "derived accessor == first/only phase")
        assertEquals(GainRamp(0L, 32000L, 0f, 1f), plan.incoming)
        assertEquals(plan.phases.first().outgoing, plan.outgoing)
        assertEquals(plan.phases.first().incoming, plan.incoming)
    }

    @Test
    fun `an injected eased pattern produces the two handed phases whose outgoing ramps tile the same window - mix-patterns`() {
        val grid = BeatGrid(startFrame = 0L, intervalFrames = 1000L)
        val plan = TransitionPlanner.planTransition(
            playingGrid = grid,
            playingTempo = 1f,
            playingAudibleNow = 5000L,
            playingRemainingAudibleFrames = 53_000L,
            mixWindowBars = 8,
            pattern = EasedCrossfadePattern,
        )!!
        assertEquals(24000L, plan.startBoundaryFrame, "the pattern must not change the boundary search")
        assertEquals(2, plan.phases.size)
        val (phase0, phase1) = plan.phases
        assertEquals(24000L, phase0.outgoing.startFrame)
        assertEquals(GainRamp(24000L, 40000L, 1f, 1f), phase0.outgoing)
        assertEquals(GainRamp(0L, 16000L, 0f, EasedCrossfadePattern.CROSS_GAIN), phase0.incoming)
        assertEquals(40000L, phase1.startFrame, "phase 1 begins at phase 0's outgoing end - no gap/overlap")
        assertEquals(GainRamp(40000L, 56000L, 1f, 0f), phase1.outgoing)
        assertEquals(GainRamp(16000L, 32000L, EasedCrossfadePattern.CROSS_GAIN, 1f), phase1.incoming)
        assertEquals(56000L, plan.phases.last().outgoing.endFrame)
        assertEquals(0f, plan.phases.last().outgoing.endGain)
    }

    // --- Diagnosis fix 2026-09-15: remainingAudibleFrames (verified-length runway) ---

    @Test
    fun `remainingAudibleFrames prefers the verified decoded length over an inflated header total`() {
        // The live run's failing shape: the decoder's header-reported totalFrames overestimates
        // (a mis-estimating VBR/Xing duration) while the analysis lane later verified the genuine
        // length. The verified value must govern — the mix must end inside the verified runway.
        val remaining = TransitionPlanner.remainingAudibleFrames(
            verifiedSourceFrames = 9_000_000L, // verified ≈ 187.5 s @ 48 kHz
            metadataSourceFrames = 12_000_000L, // inflating header ≈ 250 s
            tempo = 1f,
            audibleNow = 250_000L,
        )
        assertEquals((9_000_000L - 250_000L), remaining)
    }

    @Test
    fun `remainingAudibleFrames falls back to the metadata total when nothing is verified`() {
        // Legacy rows (pre-fix DBs) and tag/sidecar fast-path saves carry no verified length — the
        // planner must behave exactly as before (header total), never plan zero or fail closed.
        val remaining = TransitionPlanner.remainingAudibleFrames(
            verifiedSourceFrames = null,
            metadataSourceFrames = 5_000_000L,
            tempo = 1.25f,
            audibleNow = 1_000_000L,
        )
        assertEquals((5_000_000L / 1.25).toLong() - 1_000_000L, remaining)
        assertEquals(3_000_000L, remaining)
    }

    @Test
    fun `remainingAudibleFrames post-stretches the verified total by the committed tempo`() {
        // A candidate sitting on a BPM-locked deck runs at the committed tempo > 1; the audible
        // runway is the source total divided by that stretch (integer-division semantics, exact
        // values chosen so the quotient is integral and tempo is exactly representable in Float)
        // — the mix window must never be sized against the longer source-space duration.
        assertEquals(
            4_000_000L,
            TransitionPlanner.remainingAudibleFrames(
                verifiedSourceFrames = 8_000_000L,
                metadataSourceFrames = 8_000_000L,
                tempo = 2f,
                audibleNow = 0L,
            ),
        )
    }

    @Test
    fun `remainingAudibleFrames never returns a negative runway - already past the end clamps to zero`() {
        assertEquals(
            0L,
            TransitionPlanner.remainingAudibleFrames(
                verifiedSourceFrames = 1_000_000L,
                metadataSourceFrames = 1_000_000L,
                tempo = 1f,
                audibleNow = 1_500_000L,
            ),
        )
    }

    @Test
    fun `remainingAudibleFrames fails closed to zero on degenerate inputs`() {
        assertEquals(0L, TransitionPlanner.remainingAudibleFrames(null, 0L, 1f, 0L), "no source total at all")
        assertEquals(
            5_000_000L, TransitionPlanner.remainingAudibleFrames(0L, 5_000_000L, 1f, 0L),
            "an explicitly zero verified total is ignored in favor of the metadata total, never fail-closed",
        )
        assertEquals(0L, TransitionPlanner.remainingAudibleFrames(null, 5_000_000L, 0f, 0L), "tempo <= 0")
        assertEquals(0L, TransitionPlanner.remainingAudibleFrames(null, 5_000_000L, 1f, -1L), "negative audibleNow")
    }
}
