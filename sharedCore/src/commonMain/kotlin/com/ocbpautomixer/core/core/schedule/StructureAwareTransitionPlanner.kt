package com.ocbpautomixer.core.core.schedule

import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.analysis.OutroAnatomyDoc
import com.ocbpautomixer.core.analysis.OutroDerivation
import com.ocbpautomixer.core.analysis.PhraseMapDoc
import com.ocbpautomixer.core.mixplan.StructureScheduleDecision

/** The control-thread-only AD-28 scheduling owner. Render consumes its existing gain targets. */
object StructureAwareTransitionPlanner {
    const val MIN_ENVELOPE_BARS = 4
    const val PROMPT_ENVELOPE_FLOOR_FRAMES = 240L // 5 ms at 48 kHz, emergency click-limiting floor

    data class StructureSignals(val phraseMap: PhraseMapDoc?, val outroAnatomy: OutroAnatomyDoc?)
    data class Decision(val plan: TransitionPlan, val record: StructureScheduleDecision)

    fun planTransition(
        playingGrid: BeatGrid, playingTempo: Float, playingAudibleNow: Long,
        playingRemainingAudibleFrames: Long, mixWindowBars: Int,
        pattern: TransitionPattern = ClassicCrossfadePattern, structureSignals: StructureSignals,
    ): TransitionPlan? = decide(playingGrid, playingTempo, playingAudibleNow,
        playingRemainingAudibleFrames, mixWindowBars, pattern, structureSignals)?.plan

    fun decide(
        playingGrid: BeatGrid, playingTempo: Float, playingAudibleNow: Long,
        playingRemainingAudibleFrames: Long, mixWindowBars: Int,
        pattern: TransitionPattern = ClassicCrossfadePattern, structureSignals: StructureSignals,
    ): Decision? {
        if (mixWindowBars !in 1..64 || playingAudibleNow < 0L || playingRemainingAudibleFrames <= 0L ||
            !playingTempo.isFinite() || playingTempo <= 0f) return null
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
        fun result(plan: TransitionPlan, mode: String, sourceStart: Long? = null, actualPattern: String = pattern.id): Decision = Decision(plan,
            StructureScheduleDecision(plan.startBoundaryFrame, plan.phases.last().outgoing.endFrame,
                sourceStart, outro?.mixOutPointFrame, exit, phrase != null, exit != null, mode, playingTempo,
                actualPattern, pattern.id))
        if (phrase == null && exit == null) {
            return TransitionPlanner.planTransition(playingGrid, playingTempo, playingAudibleNow,
                playingRemainingAudibleFrames, mixWindowBars, pattern)?.let { result(it, "mvp") }
        }
        val defaultWindow = bar * mixWindowBars
        val minimumWindow = bar * minOf(MIN_ENVELOPE_BARS, mixWindowBars)
        val lead = playingAudibleNow
        fun build(start: Long, length: Long, mode: String, source: Long? = null): Decision? {
            if (length <= 0L || start > Long.MAX_VALUE - length) return null
            val actual = if (mode == "prompt") ClassicCrossfadePattern else pattern
            return result(TransitionPlan(start, actual.buildPhases(start, length)), mode, source, actual.id)
        }
        // Latest viable phrase wins; its window may compress, but never crosses the ceiling.
        for (boundary in phrase?.boundaries.orEmpty().asReversed()) {
            val start = BarPhaseMath.sourceGridBoundaryToAudible(boundary.startFrame, playingGrid, playingTempo) ?: continue
            if (start < lead || start >= ceiling) continue
            val available = ceiling - start
            if (available >= minimumWindow) return build(start, minOf(defaultWindow, available), "phrase", boundary.startFrame)
        }
        // Prefer the full selected duration on the latest bar. If impossible, find the latest
        // start admitting the minimum viable envelope, then use all available default runway.
        for (required in listOf(defaultWindow, minimumWindow).distinct()) {
            if (ceiling < required) continue
            val latest = ceiling - required
            val anchor = BarPhaseMath.audibleAnchorFrames(playingGrid, playingTempo)
            if (anchor < 0L || latest < anchor) continue
            val start = anchor + ((latest - anchor) / bar) * bar
            if (start >= lead) return build(start, minOf(defaultWindow, ceiling - start), "bar")
        }
        // A passed/too-near ceiling cannot be met retroactively. Exit promptly from NOW;
        // record the emergency exception rather than dropping the envelope or hanging.
        val available = (ceiling - playingAudibleNow).coerceAtLeast(0L)
        val length = minOf(defaultWindow, maxOf(PROMPT_ENVELOPE_FLOOR_FRAMES, available))
        return build(playingAudibleNow, length, "prompt")
    }

    private fun add(a: Long, b: Long): Long = if (a > Long.MAX_VALUE - b) Long.MAX_VALUE else a + b
}
