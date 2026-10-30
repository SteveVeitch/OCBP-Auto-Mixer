package com.ocbpautomixer.core.analysis

/** Pure control-lane derivation over source-frame signals; no playback or looping side effects. */
object OutroDerivation {
    const val MIN_CONFIDENCE = 0.4f
    private const val STRIPPED_RATIO = 0.35

    fun derive(
        signals: StructureSignals,
        beatGridDoc: BeatGridDoc?,
        phraseBoundaryFrames: List<Long> = emptyList(),
    ): OutroAnatomyDoc? {
        if (signals.sampleRate != 48_000) return null
        val beats = signals.beatPositions.filter { it >= 0L }.distinct().sorted()
        val envelope = signals.energyEnvelope
        val interval = beatGridDoc?.intervalFrames?.takeIf { it > 0L } ?: 24_000L
        val fallbackPoint = (beats.lastOrNull() ?: 0L).let { (it - interval).coerceAtLeast(0L) }
        fun fallback() = OutroAnatomyDoc(
            OutroAnatomyDoc.OutroClassification.UNEVEN, fallbackPoint, 0f,
        )
        if (beats.size < 4 || signals.envelopeRateHz !in 1..signals.sampleRate ||
            envelope.size < 4 || envelope.any { !it.isFinite() || it < 0f }
        ) return fallback()

        // The envelope spans the actual captured duration. Extending it from the last beat
        // would hide exactly the beatless tail this derivation needs to detect.
        fun frame(cell: Int): Long = cell.toLong() * signals.sampleRate / signals.envelopeRateHz
        val duration = frame(envelope.size)
        if (beats.last() >= duration) return fallback() // inconsistent/partial capture
        val confidentGrid = beatGridDoc?.source == BeatGridDoc.GridSource.MEASURED &&
            beatGridDoc.confidence >= MIN_CONFIDENCE && beatGridDoc.intervalFrames > 0L
        if (!confidentGrid) return fallback()
        val anchor = beatGridDoc.startFrame
        if (anchor < 0L || anchor >= duration || interval > Long.MAX_VALUE / 4L) return fallback()
        val count = (duration - anchor) / interval
        if (count !in 4L..200_000L) return fallback()

        // Spectral flux is sparse, not a level envelope. Pool one grid beat at a time,
        // retaining local peak contrast even when the detector's global threshold suppresses
        // a quiet outro. A constant envelope alone supplies no rhythmic evidence.
        val levels = ArrayList<Double>()
        val rhythmic = ArrayList<Boolean>()
        val maximum = envelope.maxOrNull()?.toDouble() ?: return fallback()
        if (maximum <= 0.0) return fallback()
        var onsetIndex = 0
        for (beat in 0 until count.toInt()) {
            val start = anchor + beat * interval
            val end = start + interval
            val first = (start * signals.envelopeRateHz / signals.sampleRate).toInt().coerceIn(0, envelope.size)
            val last = (end * signals.envelopeRateHz / signals.sampleRate).toInt().coerceIn(first, envelope.size)
            val cells = envelope.subList(first, last)
            val mean = if (cells.isEmpty()) 0.0 else cells.average()
            val peak = cells.maxOrNull()?.toDouble() ?: 0.0
            levels.add(mean)
            val localPulse = peak > maximum * 0.0001 && peak > mean * 1.5
            while (onsetIndex < beats.size && beats[onsetIndex] < start - interval / 4) onsetIndex++
            val detectedPulse = onsetIndex < beats.size && beats[onsetIndex] < end - interval / 4
            rhythmic.add(localPulse || detectedPulse)
        }
        // Only a sustained run (at least a bar) counts as continuing rhythm. An isolated
        // coda hit after a dropout must not move the exit back into the beatless tail.
        var run = 0
        var stableEnd = -1
        for (i in rhythmic.indices) {
            run = if (rhythmic[i]) run + 1 else 0
            if (run >= 4) stableEnd = i
        }
        if (stableEnd < 0) return fallback()
        val lastStableBeat = anchor + stableEnd * interval
        if (duration - lastStableBeat > interval * 4L) {
            return OutroAnatomyDoc(
                OutroAnatomyDoc.OutroClassification.MUSICAL_COLD,
                (lastStableBeat - interval).coerceAtLeast(0L), 0.65f,
            )
        }
        val bodyLevels = levels.take((levels.size * 0.7).toInt().coerceAtLeast(1)).sorted()
        val body = bodyLevels[bodyLevels.size / 2]
        if (body <= 0.0) return fallback()
        var strippedStart = levels.size
        while (strippedStart > 0 && levels[strippedStart - 1] < body * STRIPPED_RATIO && rhythmic[strippedStart - 1]) {
            strippedStart--
        }
        if (levels.size - strippedStart >= 4) {
            return OutroAnatomyDoc(
                OutroAnatomyDoc.OutroClassification.DJ_FRIENDLY, anchor + strippedStart * interval, 0.7f,
            )
        }

        // Story 6.3's documented bar-phase fallback until a phrase map is available.
        val barFrames = interval.takeIf { it <= Long.MAX_VALUE / 4L }?.times(4L) ?: return fallback()
        if (anchor < 0L || fallbackPoint < anchor) return fallback()
        val boundary = phraseBoundaryFrames.filter {
            it >= anchor && it <= fallbackPoint && (it - anchor) % barFrames == 0L
        }.maxOrNull() ?: (anchor + ((fallbackPoint - anchor) / barFrames) * barFrames)
        return OutroAnatomyDoc(OutroAnatomyDoc.OutroClassification.UNEVEN, boundary, 0.5f)
    }
}
