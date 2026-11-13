package com.ocbpautomixer.core.core.schedule

import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.analysis.OutroAnatomyDoc
import com.ocbpautomixer.core.analysis.OutroDerivation
import com.ocbpautomixer.core.analysis.OwnerCueDoc
import com.ocbpautomixer.core.analysis.PhraseMapDoc
import com.ocbpautomixer.core.mixplan.StructureScheduleDecision

/** The control-thread-only AD-28 scheduling owner. Render consumes its existing gain targets. */
object StructureAwareTransitionPlanner {
    const val MIN_ENVELOPE_BARS = 4
    const val PROMPT_ENVELOPE_FLOOR_FRAMES = 240L // 5 ms at 48 kHz, emergency click-limiting floor

    /**
     * Story 7.5 (approved 2026-10-31 rule): the one scheduler owns Audible Blend Start S, the
     * aligned steady downbeat A and the safe Blend End E over the TOTAL duration
     * D = max(selected window W, run-up R):
     *
     * ```text
     * R = incoming run-up (deck start -> first steady downbeat), audible frames at committed tempo
     * W = selected 16/32/64 bars, in the playing (outgoing) deck's audible frames
     * A = the incoming first steady downbeat, aligned to an outgoing Phrase Boundary or bar fallback
     * S = A - R                  Audible Blend Start — the frame the incoming deck goes audibly live
     * D = max(W, R)              total audible duration
     * E = S + D <= C             Blend End; C = min(trusted Mix-Out Point, truthful decoded end)
     * ```
     *
     * E >= A holds by construction (D >= R), so a full/extended fit never hands off before the
     * aligned beat; W is a default duration, NOT a floor, and no post-beat minimum is inferred.
     *
     * **Precedence total order** (sprint-change-proposal-2026-10-31 §3):
     * 0. The OWNER CUE (Story 8.6, AD-30's Preferred Transition Start) — evaluated FIRST, but
     *    it wins only by the same feasibility rules every default candidate obeys: A anchors
     *    at the cued phrase/bar with `S = A − R` by construction (exact-S honoring is never
     *    attempted), the envelope uses the full/extended duration `D = max(W, R)` and must
     *    complete at/before the hard Mix-Out ceiling. Honored → the default search is skipped;
     *    not honored → the reason is recorded (`cue-compression-only` / `cue-no-viable-envelope`)
     *    and the classes below deliver the default outcome UNCHANGED — a failing cue never
     *    distorts it, which is what keeps no-cue behavior byte-identical and keeps the cue
     *    from manufacturing runway (AD-30's Prevents list).
     * 1. Full/extended PHRASE fits, latest-first — every phrase boundary tested at the FULL
     *    D = max(W, R) envelope; the latest qualifying one wins.
     * 2. Full/extended BAR fits, latest-first (also the run-up-aware MVP path without structure
     *    docs).
     * 3. Genuine COMPRESSION, preferring usable duration over a later tiny fit — per alignment
     *    class (phrase latest-first, then bar), align as close to feasible as possible and use
     *    all remaining runway above the [MIN_ENVELOPE_BARS] floor; a compressed handoff that
     *    lands before A is recorded `missed-alignment`, not reshaped into a fake full fit.
     * 4. [PROMPT_ENVELOPE_FLOOR_FRAMES] emergency prompt exit — geometry unchanged from 7.1.
     *
     * **`incomingRunUpFrames == 0` compatibility:** with no run-up and no structure docs the
     * MVP planner ([TransitionPlanner.planTransition]) is delegated to byte-identically. A
     * zero run-up is exactly the old silent-pre-roll degenerate case (nothing to keep audible),
     * so every pinned pre-7.5 fixture holds. When structure docs exist and any phrase/boundary
     * would previously have been accepted with a *compressed* window, the full/extended
     * precedence now legitimately prefers a LONGER envelope (a full bar fit beats a compressed
     * phrase fit) — that is the owner-reported defect this story fixes; the affected legacy
     * test pins carry supersession notes.
     */
    data class StructureSignals(val phraseMap: PhraseMapDoc?, val outroAnatomy: OutroAnatomyDoc?)
    data class Decision(val plan: TransitionPlan, val record: StructureScheduleDecision)

    /**
     * The plan-only view of [decide] — same precedence and feasibility contract, with the
     * [StructureScheduleDecision] record discarded.
     *
     * @param ownerCue see [decide]'s contract: only [OwnerCueDoc.snappedBarFrame] is consumed
     *   (the stored bar index / phrase label are provenance, not the authority) and the
     *   anchoring lane is re-determined at plan time against the current Effective phrase map.
     */
    fun planTransition(
        playingGrid: BeatGrid, playingTempo: Float, playingAudibleNow: Long,
        playingRemainingAudibleFrames: Long, mixWindowBars: Int,
        pattern: TransitionPattern = ClassicCrossfadePattern, structureSignals: StructureSignals,
        incomingRunUpFrames: Long = 0L, ownerCue: OwnerCueDoc? = null,
    ): TransitionPlan? = decide(playingGrid, playingTempo, playingAudibleNow,
        playingRemainingAudibleFrames, mixWindowBars, pattern, structureSignals,
        incomingRunUpFrames, ownerCue)?.plan

    /**
     * @param ownerCue the outgoing track's decoded Owner Cue (Story 8.6, AD-30) — the decoded
     *   document itself (a `null` decode = no cue, byte-identical). Only
     *   [OwnerCueDoc.snappedBarFrame] is consumed: the doc's stored bar index / phrase label
     *   are provenance, not the authority — the anchoring lane is re-determined at plan time
     *   against the CURRENT Effective phrase map passed in [structureSignals].
     */
    fun decide(
        playingGrid: BeatGrid, playingTempo: Float, playingAudibleNow: Long,
        playingRemainingAudibleFrames: Long, mixWindowBars: Int,
        pattern: TransitionPattern = ClassicCrossfadePattern, structureSignals: StructureSignals,
        incomingRunUpFrames: Long = 0L, ownerCue: OwnerCueDoc? = null,
    ): Decision? {
        if (mixWindowBars !in 1..64 || playingAudibleNow < 0L || playingRemainingAudibleFrames <= 0L ||
            !playingTempo.isFinite() || playingTempo <= 0f) return null
        if (incomingRunUpFrames < 0L) return null
        val beat = BarPhaseMath.effectiveBeatIntervalFrames(playingGrid, playingTempo)
        if (beat <= 0L || beat > Long.MAX_VALUE / 256L) return null
        val bar = beat * BarPhaseMath.BEATS_PER_BAR
        val coda = add(playingAudibleNow, playingRemainingAudibleFrames)
        val phrase = structureSignals.phraseMap?.takeIf {
            it.confidence.isFinite() && it.confidence in 0.4f..1f && it.isCompatibleWith(playingGrid)
        }
        val outro = structureSignals.outroAnatomy?.takeIf {
            it.confidence.isFinite() && it.confidence in OutroDerivation.MIN_CONFIDENCE..1f &&
                it.derivationFingerprint == OutroAnatomyDoc.FINGERPRINT && it.mixOutPointFrame >= 0L
        }
        val exit = outro?.let { BarPhaseMath.sourceToAudibleFrame(it.mixOutPointFrame, playingTempo) }
        val ceiling = minOf(coda, exit ?: coda)
        val lead = playingAudibleNow
        val runUp = incomingRunUpFrames
        val selectedWindow = bar * mixWindowBars
        val minimumWindow = bar * minOf(MIN_ENVELOPE_BARS, mixWindowBars)
        val fullDuration = maxOf(selectedWindow, runUp)      // D for a full/extended fit
        val extension = fullDuration - runUp                 // what A must clear beyond the beat (>= 0)

        // Story 8.6 (AD-30) cue-evaluation state — computed by the cue block below, attached to
        // EVERY decision record this call builds (honored, default, and prompt alike). All
        // `null` when no cue was evaluated: cue-less rows decode byte-identically (the AD-28
        // Recorded-clause pattern; ownerGridUsed itself is stamped by the arm site, which owns
        // the Effective-Grid resolution).
        var cueHonored: Boolean? = null
        var cueNotHonoredReason: String? = null
        var cueAnchorSourceFrame: Long? = null

        fun result(
            plan: TransitionPlan,
            mode: String,
            sourceStart: Long? = null,
            actualPattern: String = pattern.id,
            alignment: Long? = null,
            outcome: String? = null,
            requested: Long? = null,
            reason: String? = null,
        ): Decision {
            val record = StructureScheduleDecision(
                plan.startBoundaryFrame, plan.phases.last().outgoing.endFrame,
                sourceStart, outro?.mixOutPointFrame, exit, phrase != null, exit != null, mode,
                playingTempo, actualPattern, pattern.id).copy(
                alignmentAudibleFrame = alignment,
                requestedDurationAudibleFrames = requested ?: fullDuration,
                selectionOutcome = outcome,
                degradeReason = reason,
                cueHonored = cueHonored,
                cueNotHonoredReason = cueNotHonoredReason,
                cueAnchorSourceFrame = cueAnchorSourceFrame,
            )
            return Decision(plan, record)
        }
        fun build(start: Long, length: Long, mode: String, source: Long? = null,
                  alignment: Long? = null, outcome: String? = null, requested: Long? = null,
                  reason: String? = null): Decision? {
            if (length <= 0L || start > Long.MAX_VALUE - length) return null
            val actual = if (mode == "prompt") ClassicCrossfadePattern else pattern
            return result(TransitionPlan(start, actual.buildPhases(start, length)), mode, source,
                actual.id, alignment, outcome, requested, reason)
        }

        // Story 8.6 (AD-30): would a genuinely COMPRESSED envelope anchored AT THE CUE fit? The
        // same clamped arithmetic Class 3 accepts a candidate by (A in [lead, ceiling], the
        // clamped start S' = max(A − R, lead), the remaining runway above the minimum-envelope
        // floor) — the honest basis for `cue-compression-only` versus `cue-no-viable-envelope`.
        // `compressed = min(D, usable) >= minimumWindow` reduces to `usable >= minimumWindow`
        // because the floor never exceeds the selected window.
        fun cueCompressedWouldFit(alignment: Long?): Boolean {
            if (alignment == null || alignment < lead || alignment > ceiling) return false
            val clampedStart = maxOf(alignment - runUp, lead)
            val usable = (ceiling - clampedStart).coerceAtLeast(0L)
            return usable >= minimumWindow
        }

        // --- Story 8.6 (AD-30): the Owner Cue as the PREFERRED Alignment Point candidate -------
        // Evaluated FIRST, before every default class. A anchors at the cued phrase/bar with
        // S = A − R by construction (exact-S honoring is never attempted — that would break the
        // lattice candidate set); the envelope uses the FULL/EXTENDED duration D = max(W, R) and
        // must complete at/before the hard Mix-Out ceiling — the ceiling stays hard and the Mix
        // Window stays a default duration, never a floor. The anchoring lane is determined
        // against the CURRENT Effective phrase map at plan time (the doc's stored label is
        // provenance, not the authority): a snapped bar line that IS a phrase boundary anchors
        // in the phrase lane, else the BAR lane (its own bar line). An honored cue skips the
        // default search entirely; a failing cue is recorded and the untouched 4-class search
        // below delivers the default outcome unchanged — an early cue moves the whole envelope
        // earlier at the same duration (never extended to the ceiling), and a cue that only
        // admits compression is NOT honored (compression-honoring deferred wholesale).
        val cueSource = ownerCue?.snappedBarFrame
        if (ownerCue != null) {
            cueAnchorSourceFrame = cueSource
            val cueAlignment = cueSource?.let {
                BarPhaseMath.sourceGridBoundaryToAudible(it, playingGrid, playingTempo)
            }
            if (cueAlignment != null) {
                val cueStartS = cueAlignment - runUp
                if (cueStartS >= lead && cueStartS <= Long.MAX_VALUE - fullDuration &&
                    add(cueStartS, fullDuration) <= ceiling
                ) {
                    val cueIsPhraseBoundary =
                        phrase?.boundaries?.any { it.startFrame == cueSource } == true
                    cueHonored = true
                    return build(
                        cueStartS, fullDuration,
                        if (cueIsPhraseBoundary) "phrase" else "bar",
                        source = if (cueIsPhraseBoundary) cueSource else null,
                        alignment = cueAlignment,
                        outcome = when {
                            cueIsPhraseBoundary && runUp > selectedWindow -> "extended-phrase"
                            cueIsPhraseBoundary -> "full-phrase"
                            runUp > selectedWindow -> "extended-bar"
                            else -> "full-bar"
                        },
                    )
                }
            }
            // NOT honored — classify honestly, then fall through: the default outcome and this
            // reason share the same decision record (the search itself is untouched).
            cueHonored = false
            cueNotHonoredReason = if (cueCompressedWouldFit(cueAlignment)) "cue-compression-only"
            else "cue-no-viable-envelope"
        }

        // Legacy byte-identical MVP delegation: zero run-up and no structure docs is exactly the
        // pre-7.5 degenerate case (nothing to keep audible), so the pinned MVP shapes hold. A
        // cue evaluated above either returned (honored) or fell through with its reason
        // recorded — the delegated plan below is then exactly the uncued search's plan, with
        // the cue provenance riding the record.
        if (phrase == null && exit == null && runUp == 0L) {
            return TransitionPlanner.planTransition(playingGrid, playingTempo, playingAudibleNow,
                playingRemainingAudibleFrames, mixWindowBars, pattern)?.let { result(it, "mvp") }
        }

        // Class 1 (AD-28 class order): full/extended PHRASE fits, latest-first — every phrase
        // boundary tested at the FULL D = max(W, R); the latest qualifying one wins.
        for (boundary in phrase?.boundaries.orEmpty().asReversed()) {
            val alignmentA = BarPhaseMath.sourceGridBoundaryToAudible(boundary.startFrame, playingGrid, playingTempo) ?: continue
            val startS = alignmentA - runUp
            if (startS < lead) continue
            val endE = add(startS, fullDuration)
            if (startS > Long.MAX_VALUE - fullDuration || endE > ceiling) continue
            return build(startS, fullDuration, "phrase", boundary.startFrame, alignmentA,
                if (runUp > selectedWindow) "extended-phrase" else "full-phrase")
        }

        // Class 2: full/extended BAR fits, latest-first. Feasibility with the run-up included:
        // E = A - R + D = A + extension <= ceiling, and S = A - R >= lead. The mvp-with-run-up
        // path has the same geometry without structure docs (mode stays "mvp" for provenance).
        val mode = if (phrase == null && exit == null) "mvp" else "bar"
        val fullBarMaxAlignment = ceiling - extension // largest A allowing the FULL envelope
        val anchor = BarPhaseMath.audibleAnchorFrames(playingGrid, playingTempo)
        if (anchor >= 0L && fullBarMaxAlignment >= anchor) {
            val alignmentA = anchor + ((fullBarMaxAlignment - anchor) / bar) * bar
            val startS = alignmentA - runUp
            if (startS >= lead) {
                return build(startS, fullDuration, mode, source = null, alignment = alignmentA,
                    outcome = if (runUp > selectedWindow) "extended-bar" else "full-bar")
            }
        }

        // Class 3: genuine compression. Prefer USABLE duration over a later tiny fit: for each
        // alignment class, clamp the start to what is reachable and use the remaining runway,
        // keeping the candidate with the largest usable envelope (ties prefer the latest
        // alignment, deterministically). A fit that hands off before A is honest
        // `missed-alignment` survival, never reshaped into a fake full fit.
        // Documented deviation from a literal reading of the approved clamp formula
        // (S' = max(A - R, lead), D' = min(D, C - S')): a candidate whose A lies BELOW `lead`
        // (the alignment point is in the past - unreachable) or ABOVE `ceiling` (the beat would
        // land after the trusted exit - musically meaningless; D' >= 0 there produces an
        // unaligned envelope) is skipped here; the bar lane below then delivers the equivalent
        // S' = lead / D' = C - lead envelope, so the audible result is identical and only the
        // recorded class label reflects what actually delivered (review 2026-11-07, defer note).
        // Phrase candidates, latest-first scan, max usable duration wins:
        var bestPhrase: Triple<Long, Long, Long>? = null // (A, S', D')
        for (boundary in phrase?.boundaries.orEmpty().asReversed()) {
            val alignmentA = BarPhaseMath.sourceGridBoundaryToAudible(boundary.startFrame, playingGrid, playingTempo) ?: continue
            if (alignmentA < lead || alignmentA > ceiling) continue
            val startS = maxOf(alignmentA - runUp, lead)
            val usable = (ceiling - startS).coerceAtLeast(0L)
            val compressed = minOf(fullDuration, usable)
            if (compressed < minimumWindow) continue
            val current = Triple(alignmentA, startS, compressed)
            if (bestPhrase == null || compressed > bestPhrase.third) bestPhrase = current
        }
        if (bestPhrase != null) {
            val (alignmentA, startS, compressed) = bestPhrase
            val missedAlignment = add(startS, compressed) < alignmentA
            return build(startS, compressed, "phrase",
                alignment = alignmentA,
                outcome = if (missedAlignment) "missed-alignment" else "compressed-phrase",
                requested = fullDuration,
                reason = "runway-clamped start: handoff lands before the aligned steady beat".takeIf { missedAlignment }
                    // A compressed fit is NOT a full fit: record why the requested D shrank (AD-35
                    // requested-vs-actual) — outcome stays compressed-phrase.
                    ?: "requested window compresses into the remaining runway: the trusted ceiling governs the envelope")
        }
        // Bar candidates: the usable duration D' = min(D, ceiling - max(A - R, lead)) is maximized
        // at the largest bar-aligned A <= lead + R (clamped start yields a constant max runway),
        // so only two candidates need arithmetic — the largest bar at/below lead + R and the
        // first bar at/after lead (no unbounded scan; AD-20 control-thread cost).
        if (anchor >= 0L) {
            val firstBarFromLead = BarPhaseMath.nextBarBoundaries(playingGrid, playingTempo, fromFrameInclusive = lead, count = 1).firstOrNull()
            val leadPlusRunUp = add(lead, runUp)
            val latestBarAtLeadPlusRunUp = if (leadPlusRunUp >= anchor) {
                val candidate = anchor + ((leadPlusRunUp - anchor) / bar) * bar
                candidate.takeIf { it in (lead + 1)..(Long.MAX_VALUE / 2L) && it <= ceiling }?.takeIf { it >= lead }
            } else null
            // Same mirror of the "clamped start" regime, ordered latest-first for the tie rule.
            val candidates = listOfNotNull(latestBarAtLeadPlusRunUp, firstBarFromLead?.takeIf { it <= ceiling })
            var bestBar: Triple<Long, Long, Long>? = null
            for (alignmentA in candidates) {
                val startS = maxOf(alignmentA - runUp, lead)
                if (startS < lead) continue
                val usable = (ceiling - startS).coerceAtLeast(0L)
                val compressed = minOf(fullDuration, usable)
                if (compressed < minimumWindow) continue
                val current = Triple(alignmentA, startS, compressed)
                if (bestBar == null || compressed > bestBar.third) bestBar = current
            }
            if (bestBar != null) {
                val (alignmentA, startS, compressed) = bestBar
                val missedAlignment = add(startS, compressed) < alignmentA
                return build(startS, compressed, mode,
                    alignment = alignmentA,
                    outcome = if (missedAlignment) "missed-alignment" else "compressed-bar",
                    requested = fullDuration,
                    reason = "runway-clamped start: handoff lands before the aligned steady beat".takeIf { missedAlignment }
                        ?: "requested window compresses into the remaining runway: the trusted ceiling governs the envelope")
            }
        }

        // A passed/too-near ceiling cannot be met retroactively. Exit promptly from NOW;
        // record the emergency exception rather than dropping the envelope or hanging (7.1).
        val available = (ceiling - playingAudibleNow).coerceAtLeast(0L)
        val length = minOf(selectedWindow, maxOf(PROMPT_ENVELOPE_FLOOR_FRAMES, available))
        return build(playingAudibleNow, length, "prompt",
            outcome = "prompt",
            reason = "no alignment admits the minimum envelope: emergency prompt exit")
    }

    private fun add(a: Long, b: Long): Long = if (a > Long.MAX_VALUE - b) Long.MAX_VALUE else a + b
}
