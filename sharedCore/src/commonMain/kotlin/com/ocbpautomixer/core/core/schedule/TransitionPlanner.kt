package com.ocbpautomixer.core.core.schedule

import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.audio.GainRamp

/**
 * One phase of a [TransitionPlan]: the gain movements for BOTH decks over this portion of the
 * mix window, plus each deck's optional EQ-automation overlay (mix-patterns).
 *
 * @param startFrame audible-space frame (playing deck) at which this phase begins —
 *   always exactly the outgoing ramp's own start. Story 7.5: with run-up-aware plans this is a
 *   window-interior boundary between phases, not necessarily a bar or phrase line.
 * @param outgoing ramp in the PLAYING deck's audible-position space: identity at [startFrame] ->
 *   its own end value at its [GainRamp.endFrame]. Holds [GainRamp.startGain] below [startFrame]
 *   (a "hold" phase starting the window relies on exactly that, e.g. pattern 1's flat first half),
 *   so publishing the next phase's ramps early is always safe.
 * @param incoming ramp in the INCOMING deck's OWN audible-position space, counted from frame 0.
 *   Story 7.5: published (and program-compiled) UNSHIFTED — Story 3.10's pre-roll shift is gone;
 *   the plan's start boundary IS the deck-start frame, so the incoming ramp's deck-local frames
 *   map 1:1 onto what the engine evaluates. Holds [GainRamp.startGain] below its own start, so
 *   consecutive phases are value-continuous at the boundary by construction (phase N's end value
 *   == phase N+1's start value).
 * @param outgoingEq optional EQ-automation curve for the playing deck over this phase (playing
 *   deck's audible space); null = leave the deck's EQ alone.
 * @param incomingEq optional EQ-automation curve for the incoming deck over this phase (INCOMING
 *   deck's frame space, frame 0 == the moment it starts sounding — published unshifted, like the
 *   gain ramps, since Story 7.5); null = leave the deck's EQ alone.
 */
data class TransitionPhase(
    val startFrame: Long,
    val outgoing: GainRamp,
    val incoming: GainRamp,
    val outgoingEq: DeckEqAutomation? = null,
    val incomingEq: DeckEqAutomation? = null,
) {
    init {
        require(outgoing.startFrame == startFrame) {
            "TransitionPhase.outgoing must begin at the phase boundary: outgoing.startFrame=$outgoing.startFrame, startFrame=$startFrame"
        }
        require(incoming.startFrame >= 0L && incoming.endFrame > incoming.startFrame) {
            "TransitionPhase.incoming must be a valid ramp in its deck's space: $incoming"
        }
    }
}

/**
 * One committed transition's pure plan (Story 3.4, Task 1 + mix-patterns): where the mix starts on
 * the PLAYING deck and how both decks move across the window, as one or more ordered
 * [TransitionPhase]s.
 *
 * The first phase's `outgoing`/`incoming` ramps remain accessible as the derived [outgoing]/
 * [incoming] properties — the classic single-phase plan and every pre-mix-patterns caller see
 * exactly the shapes they always did.
 *
 * @param startBoundaryFrame the playing-deck audible frame at which the transition begins — the
 *   frame the incoming deck is started. Story 7.5: for run-up-aware plans this is the Audible
 *   Blend Start S = A − R, generally NOT a bar/phrase boundary; the-bar-alignment now measures the
 *   window-interior Alignment Point A at `startBoundaryFrame + run-up`.
 * @param phases the ordered phases covering the whole window back-to-back. Phase N's end frame
 *   (its outgoing ramp's [GainRamp.endFrame]) is phase N+1's [TransitionPhase.startFrame], so the
 *   controller can step through them with no gaps or overlaps.
 */
data class TransitionPlan(
    val startBoundaryFrame: Long,
    val phases: List<TransitionPhase>,
) {
    init {
        require(phases.isNotEmpty()) { "TransitionPlan requires at least one phase" }
        require(phases.first().startFrame == startBoundaryFrame) {
            "TransitionPlan's first phase must begin at the transition boundary"
        }
    }

    /** The first phase's outgoing ramp — the classic single-phase plan's field, kept for compat. */
    val outgoing: GainRamp get() = phases.first().outgoing

    /** The first phase's incoming ramp — the classic single-phase plan's field, kept for compat. */
    val incoming: GainRamp get() = phases.first().incoming
}

/**
 * Story 3.4, Task 1 — pure transition planning over a [BeatGrid] + committed tempo. Zero platform
 * dependencies (`commonMain`-pure, AD-18), zero state, no clock/IO — plain arithmetic only, in the
 * exact style of [BarPhaseMath].
 *
 * **Single-lane discipline:** ALL bar-boundary derivation goes through [BarPhaseMath] — this
 * planner never multiplies intervals by hand; window lengths are measured as
 * `boundaries.last() - boundaries.first()` over `mixWindowBars + 1` consecutive boundaries
 * anchored AT the chosen start, so the window can never disagree with the schedule publisher's
 * math (the same rounding lane, AD-20 frames-on-the-master-clock).
 *
 * **Start-boundary selection (FR-3.4, redesigned Story 3.8):** prefer the LATEST boundary at
 * least [MIN_LEAD_BARS] effective bars ahead of `playingAudibleNow` whose full window still
 * completes before the track runs out ("complete ahead of the coda", FR-3.2) — maximizing how
 * much of the CURRENTLY PLAYING track plays before mixing out. (Story 3.4's original design
 * preferred the EARLIEST such boundary; Story 3.8 found this cut every track to ~10-20s, because
 * the auto-DJ loop re-triggers a pick the instant a deck goes solo, so "earliest viable" always
 * landed near the track's own beginning — see `3-8-transition-pacing-and-track-runtime.md`'s
 * root-cause analysis.) Because the window length is fixed, if the LATEST candidate within the
 * generated range overruns the coda, walking backward toward earlier candidates is exactly how the
 * search finds the true latest-fitting one. Degrades to the FIRST boundary at or after
 * `playingAudibleNow` when NO candidate satisfies both lead and coda constraints (AD-7's
 * least-bad spirit: an ASAP start beats no transition; unchanged from Story 3.4). Fail-closed
 * nulls: non-positive mix window/runway, degenerate grid or tempo.
 */
object TransitionPlanner {

    /** How many effective bars ahead of "now" a transition must be armed before it may start —
     *  a LOWER BOUND during the latest-viable search (Story 3.8), not directly "the" chosen offset. */
    const val MIN_LEAD_BARS = 1

    /**
     * Story 3.8 (AC-4): safety cap on how many bar-boundary candidates a single [planTransition]
     * call will ever generate/scan. Generous headroom for any realistic track: even a slow 60 BPM
     * 4/4 track (4s/bar) covers ~133 minutes at this cap; realistic tracks are 2-10 minutes (tens
     * to a few hundred bars). Prevents an unbounded allocation if a mis-analyzed grid/tempo ever
     * produced a degenerate tiny bar length.
     */
    private const val MAX_CANDIDATE_BARS = 2000

    fun planTransition(
        playingGrid: BeatGrid,
        playingTempo: Float,
        playingAudibleNow: Long,
        playingRemainingAudibleFrames: Long,
        mixWindowBars: Int,
        pattern: TransitionPattern = ClassicCrossfadePattern,
    ): TransitionPlan? {
        if (mixWindowBars <= 0 || playingRemainingAudibleFrames <= 0L) return null

        // Degenerate grid/tempo fails closed exactly like nextBarBoundaries does.
        val beatInterval = BarPhaseMath.effectiveBeatIntervalFrames(playingGrid, playingTempo)
        if (beatInterval <= 0L || beatInterval > Long.MAX_VALUE / BarPhaseMath.BEATS_PER_BAR) return null
        val barFrames = beatInterval * BarPhaseMath.BEATS_PER_BAR

        val codaLimit = saturatingAdd(playingAudibleNow, playingRemainingAudibleFrames)
        // Story 3.8: generate enough candidates to reach the coda (not just MIN_LEAD_BARS +
        // mixWindowBars + 1 as before) so the LATEST viable boundary can actually be found, capped
        // defensively at MAX_CANDIDATE_BARS.
        // Long arithmetic throughout: remainingBars can legally reach Int.MAX_VALUE-scale, where
        // `+ mixWindowBars` in Int would wrap negative and coerceIn collapse the range to 2 - the
        // exact opposite of this cap's fail-closed intent (review patch, Story 3.8).
        val remainingBars = (playingRemainingAudibleFrames / barFrames).coerceAtMost(Int.MAX_VALUE.toLong())
        val candidateCount = (remainingBars + mixWindowBars + 4L).coerceIn(MIN_LEAD_BARS + 1L, MAX_CANDIDATE_BARS.toLong()).toInt()

        val candidates = BarPhaseMath.nextBarBoundaries(
            playingGrid, playingTempo, fromFrameInclusive = playingAudibleNow,
            count = candidateCount,
        )
        if (candidates.size < MIN_LEAD_BARS + 1) return null

        // Story 3.8: scan from the LATEST candidate backward for the first (= latest) one whose
        // full window still completes before the coda, without violating the lead constraint
        // (index < MIN_LEAD_BARS can never satisfy it - same proof-of-index the original
        // earliest-viable logic relied on: boundaries are one effective bar apart with
        // candidates[0] the first at/after `now`, so index MIN_LEAD_BARS is exactly the first
        // lead-qualifying one).
        for (i in candidates.indices.reversed()) {
            if (i < MIN_LEAD_BARS) break
            val start = candidates[i]
            val window = windowSpanAt(playingGrid, playingTempo, mixWindowBars, start) ?: continue
            if (saturatingAdd(start, window) <= codaLimit) {
                return buildPlan(start, window, pattern)
            }
        }

        // Degrade: earliest possible start, even if it breaks lead/coda constraints (AD-7,
        // unchanged from Story 3.4).
        val degradedStart = candidates.first()
        val degradedWindow = windowSpanAt(playingGrid, playingTempo, mixWindowBars, degradedStart) ?: return null
        return buildPlan(degradedStart, degradedWindow, pattern)
    }

    /**
     * The full-window span measured through [BarPhaseMath] itself: `mixWindowBars + 1` consecutive
     * boundaries anchored AT [boundary], last minus first (= exactly `mixWindowBars` effective
     * bars, whatever rounding did to each individual beat interval).
     */
    private fun windowSpanAt(grid: BeatGrid, tempo: Float, mixWindowBars: Int, boundary: Long): Long? =
        BarPhaseMath.nextBarBoundaries(grid, tempo, fromFrameInclusive = boundary, count = mixWindowBars + 1)
            .takeIf { it.size == mixWindowBars + 1 }
            ?.let { it.last() - it.first() }

    private fun buildPlan(startBoundaryFrame: Long, windowFrames: Long, pattern: TransitionPattern): TransitionPlan =
        TransitionPlan(
            startBoundaryFrame = startBoundaryFrame,
            phases = pattern.buildPhases(startBoundaryFrame, windowFrames),
        )

    /** Long addition that saturates at [Long.MAX_VALUE] instead of wrapping negative on overflow. */
    private fun saturatingAdd(a: Long, b: Long): Long {
        val result = a + b
        return if (b > 0 && result < a) Long.MAX_VALUE else result
    }

    /**
     * Diagnosis fix 2026-09-15: the truthful post-stretch runway for [planTransition] — the
     * source-space total it derives from prefers the analysis lane's VERIFIED decoded length
     * ([AnalysisResult.decodedTotalFrames], measured by a real full-stream decode through the same
     * DecodePort the render path uses) over the decoder's header-reported [metadataSourceFrames],
     * which can overestimate (a mis-estimating VBR/Xing duration planned the live run's mix-3
     * crossfade ~43 s past the track's real end). Returns non-negative POST-STRETCH audible frames
     * (`totalSourceFrames / tempo - audibleNow`), matching the space [planTransition] searches in;
     * fail-closed to `0` for degenerate tempo/audibleNow or when neither total is positive (the
     * caller then degrades its transition exactly as the pre-fix zero-runway case did).
     */
    fun remainingAudibleFrames(
        verifiedSourceFrames: Long?,
        metadataSourceFrames: Long,
        tempo: Float,
        audibleNow: Long,
    ): Long {
        if (tempo <= 0f || audibleNow < 0L) return 0L
        val sourceFrames = verifiedSourceFrames?.takeIf { it > 0L }
            ?: metadataSourceFrames.takeIf { it > 0L }
            ?: return 0L
        val remaining = (sourceFrames / tempo.toDouble()).toLong() - audibleNow
        return remaining.coerceAtLeast(0L)
    }

    /**
     * Progress-bar mix-start preview (UX-DR12 extension): the frame — in the SAME SOURCE/decode-
     * ahead frame space as `DeckState.positionFrames`/`DeckState.totalFrames` — at which the
     * auto-mix engine would begin transitioning out of this track, given its beat grid, committed
     * tempo, total duration, and the currently-selected [mixWindowBars].
     *
     * Computed as if "now" were track start (`playingAudibleNow = 0`) against the track's FULL
     * audible-space duration. This intentionally matches the real engine's own call site
     * (`MixerController.armCommittedTransition`): a track's transition is planned exactly ONCE,
     * at the moment the PREVIOUS transition just completed and this track has only just started
     * playing (`audiblePositionFrames` is near-zero then) — so this preview is not an
     * approximation, it is the same deterministic search [planTransition] performs in practice,
     * run early so the UI can show it before the engine ever commits to it.
     *
     * [totalSourceFrames]/the return value are in pre-stretch SOURCE-frame space (identical to
     * [com.ocbpautomixer.core.audio.Deck.positionFrames]/`totalFrames`); [planTransition] itself
     * only ever works in POST-STRETCH "audible" space (`BarPhaseMath`'s own coordinate, see
     * `MixerController.onSeekRequested`'s KDoc for the exact split) — this function owns BOTH
     * `frame / tempo` conversions at its boundary so callers never have to.
     *
     * Returns `null` when [totalSourceFrames] is non-positive, [tempo] is degenerate, or
     * [planTransition] itself returns `null` (a fail-closed grid/window) — the caller should
     * treat a `null` result as "no preview available," never a zero-length/zero-position track.
     */
    fun previewMixStartFrame(grid: BeatGrid, tempo: Float, totalSourceFrames: Long, mixWindowBars: Int): Long? {
        if (totalSourceFrames <= 0L || !(tempo > 0f)) return null
        val totalAudibleFrames = kotlin.math.round(totalSourceFrames / tempo.toDouble()).toLong()
        val plan = planTransition(
            playingGrid = grid,
            playingTempo = tempo,
            playingAudibleNow = 0L,
            playingRemainingAudibleFrames = totalAudibleFrames,
            mixWindowBars = mixWindowBars,
        ) ?: return null
        return kotlin.math.round(plan.startBoundaryFrame * tempo.toDouble()).toLong()
    }
}
