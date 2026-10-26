package com.ocbpautomixer.core.analysis

/** Pure, deterministic source-frame arrangement heuristic over measured grid and raw novelty. */
object PhraseDerivation {
    const val MIN_CONFIDENCE = 0.4f
    val VALID_BAR_COUNTS = setOf(4, 8, 16, 32)

    fun derive(signals: StructureSignals, beatGridDoc: BeatGridDoc?): PhraseMapDoc? {
        if (signals.sampleRate != 48_000) return null
        fun fallback() = PhraseMapDoc(emptyList(), 0f)
        val grid = beatGridDoc ?: return fallback()
        if (grid.source != BeatGridDoc.GridSource.MEASURED || grid.confidence < BeatGridDerivation.MIN_CONFIDENCE ||
            !grid.confidence.isFinite() || grid.startFrame < 0L || grid.intervalFrames !in 1L..Long.MAX_VALUE / 16L
        ) return fallback()
        val envelope = signals.energyEnvelope
        if (signals.envelopeRateHz !in 1..signals.sampleRate || envelope.isEmpty() ||
            envelope.any { !it.isFinite() || it < 0f } || signals.beatPositions.size < 4
        ) return fallback()
        val duration = envelope.size.toLong() * signals.sampleRate / signals.envelopeRateHz
        if (grid.startFrame >= duration) return fallback()
        val blockFrames = grid.intervalFrames * 16L // four bars, four beats per bar
        val blockCount = (duration - grid.startFrame) / blockFrames
        // Require at least an intro and an outro; bound work even for hostile tiny grids.
        if (blockCount !in 2L..4096L) return fallback()
        val levels = (0 until blockCount.toInt()).map { block ->
            val start = grid.startFrame + block * blockFrames
            val end = start + blockFrames
            val first = (start * signals.envelopeRateHz / signals.sampleRate).toInt().coerceIn(0, envelope.size)
            val last = (end * signals.envelopeRateHz / signals.sampleRate).toInt().coerceIn(first, envelope.size)
            if (first == last) 0.0 else envelope.subList(first, last).average()
        }
        val peak = levels.maxOrNull() ?: return fallback()
        if (peak <= 0.0) return fallback()
        val labels = levels.indices.map { i ->
            when {
                i == 0 -> PhraseMapDoc.PhraseLabel.INTRO
                i == levels.lastIndex -> PhraseMapDoc.PhraseLabel.OUTRO
                levels[i] / peak >= 0.65 && levels[i] > levels[i - 1] * 1.5 -> PhraseMapDoc.PhraseLabel.DROP
                levels[i] < levels[i - 1] * 0.8 -> PhraseMapDoc.PhraseLabel.DOWN
                else -> PhraseMapDoc.PhraseLabel.UP
            }
        }
        val boundaries = mutableListOf<PhraseMapDoc.PhraseBoundary>()
        var index = 0
        while (index < labels.size) {
            var end = index + 1
            while (end < labels.size && labels[end] == labels[index]) end++
            var remaining = end - index
            while (remaining > 0) {
                val blocks = listOf(8, 4, 2, 1).first { it <= remaining }
                boundaries.add(PhraseMapDoc.PhraseBoundary(
                    grid.startFrame + index * blockFrames, blocks * 4, labels[index],
                ))
                index += blocks
                remaining -= blocks
            }
        }
        // Confidence is evidence-based: a flat profile supplies no arrangement changes and
        // produces an explicit low-confidence map instead of pretending structure was measured.
        val spread = (peak - (levels.minOrNull() ?: peak)) / peak
        val confidence = if (spread >= 0.15) grid.confidence.coerceAtMost(0.8f) else 0.2f
        return PhraseMapDoc(boundaries, confidence, gridStartFrame = grid.startFrame, gridIntervalFrames = grid.intervalFrames)
    }
}
