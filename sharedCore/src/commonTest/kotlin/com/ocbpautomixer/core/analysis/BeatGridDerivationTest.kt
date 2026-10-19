package com.ocbpautomixer.core.analysis

import kotlin.math.round
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Story 6.2 (Task 4): pure-core [BeatGridDerivation] contract — deterministic, fail-closed, and
 * correct on synthetic signals. Pure `commonMain` logic, so it runs identically on both targets.
 * Bounded-accuracy assertions (never float-exact), matching the Story 5-3/6-1 DSP standard.
 */
class BeatGridDerivationTest {

    private val sampleRate = 48_000

    /** A steady click train at [bpm] starting at [startFrame], [count] beats, [sampleRate] anchor. */
    private fun steady(bpm: Double, count: Int, startFrame: Long = 0L): StructureSignals {
        val interval = round(60.0 / bpm * sampleRate).toLong()
        val beats = (0 until count).map { startFrame + it * interval }
        return StructureSignals(
            sampleRate = sampleRate,
            envelopeRateHz = 100,
            energyEnvelope = List(count) { 1f },
            beatPositions = beats,
            downbeatCandidates = emptyList(),
        )
    }

    @Test
    fun `AC-1 - a steady tempo yields the measured interval and a MEASURED grid`() {
        val expectedInterval = round(60.0 / 128.0 * sampleRate).toLong() // 22_500
        val doc = BeatGridDerivation.derive(steady(bpm = 128.0, count = 16))

        assertEquals(expectedInterval, doc.intervalFrames)
        assertEquals(0L, doc.startFrame)
        assertEquals(BeatGridDoc.GridSource.MEASURED, doc.source)
        assertTrue(doc.confidence >= BeatGridDerivation.MIN_CONFIDENCE, "a perfectly regular train is maximally confident: ${doc.confidence}")
    }

    @Test
    fun `AC-2 - an off-grid intro resolves the anchor to the first steady beat, not frame zero`() {
        // A leading aperiodic pickup: sub-plausible-band spacings that the interval filter drops,
        // then a genuine gap into the steady region at 50_000.
        val intro = listOf(0L, 5_000L, 9_000L, 13_000L)
        val interval = round(60.0 / 128.0 * sampleRate).toLong()
        val steadyRegion = (0 until 8).map { 50_000L + it * interval }
        val signals = StructureSignals(
            sampleRate = sampleRate,
            envelopeRateHz = 100,
            energyEnvelope = List(intro.size + steadyRegion.size) { 1f },
            beatPositions = intro + steadyRegion,
            downbeatCandidates = emptyList(),
        )

        val doc = BeatGridDerivation.derive(signals)

        assertEquals(BeatGridDoc.GridSource.MEASURED, doc.source)
        assertEquals(50_000L, doc.startFrame, "the anchor must be the first beat of the steady region")
        assertNotEquals(0L, doc.startFrame, "the anchor must not be file position zero")
        assertNotEquals(signals.beatPositions.first(), doc.startFrame, "the anchor must not be the raw first beat")
    }

    @Test
    fun `AC-3 - an uneven sparse capture is marked LOW_CONFIDENCE rather than trusted`() {
        // Alternating 10k/35k spacings: a median of 10k but no run of matching intervals, so far
        // fewer than MIN_CONFIDENCE of the beats land on any single fitted grid.
        val beats = listOf(0L, 10_000L, 45_000L, 55_000L, 90_000L, 100_000L, 135_000L, 145_000L)
        val signals = StructureSignals(
            sampleRate = sampleRate,
            envelopeRateHz = 100,
            energyEnvelope = List(beats.size) { 1f },
            beatPositions = beats,
            downbeatCandidates = emptyList(),
        )

        val doc = BeatGridDerivation.derive(signals)

        assertEquals(BeatGridDoc.GridSource.LOW_CONFIDENCE, doc.source)
        assertTrue(doc.confidence < BeatGridDerivation.MIN_CONFIDENCE, "confidence below the pinned threshold: ${doc.confidence}")
    }

    @Test
    fun `code review 2026-10-19 - a measured interval that disagrees with the reference BPM is flagged, never MEASURED`() {
        val measured = steady(bpm = 128.0, count = 16) // implied ≈128 BPM

        // An octave-off reference: the disagreement is flagged through the confidence path.
        val octaveOff = BeatGridDerivation.derive(measured, expectedBpm = 64f)
        assertEquals(BeatGridDoc.GridSource.LOW_CONFIDENCE, octaveOff.source)
        assertEquals(0L, octaveOff.intervalFrames)

        // An exact and a within-tolerance reference keep the grid MEASURED.
        assertEquals(BeatGridDoc.GridSource.MEASURED, BeatGridDerivation.derive(measured, expectedBpm = 128f).source)
        assertEquals(BeatGridDoc.GridSource.MEASURED, BeatGridDerivation.derive(measured, expectedBpm = 131f).source)

        // No reference BPM => the gate is inert (legacy callers unchanged).
        assertEquals(BeatGridDoc.GridSource.MEASURED, BeatGridDerivation.derive(measured).source)
    }

    @Test
    fun `code review 2026-10-19 - a Downbeat candidate on the steady grid becomes the anchor`() {
        val interval = round(60.0 / 128.0 * sampleRate).toLong() // 22_500
        val beats = (0 until 8).map { it * interval }
        // Candidates on every other beat (a half-time-feel kit), none in the intro.
        val signals = StructureSignals(
            sampleRate = sampleRate,
            envelopeRateHz = 100,
            energyEnvelope = List(beats.size) { 1f },
            beatPositions = beats,
            downbeatCandidates = listOf(interval, 3 * interval, 5 * interval),
        )

        val doc = BeatGridDerivation.derive(signals)

        assertEquals(BeatGridDoc.GridSource.MEASURED, doc.source)
        assertEquals(interval, doc.startFrame, "the anchor snaps to the first on-grid Downbeat candidate")
    }

    @Test
    fun `AC-1 - derivation is deterministic - identical input yields byte-identical docs`() {
        val signals = steady(bpm = 174.0, count = 12, startFrame = 3_000L)
        val first = BeatGridDoc.encode(BeatGridDerivation.derive(signals))
        val second = BeatGridDoc.encode(BeatGridDerivation.derive(signals))
        assertEquals(first, second)
    }

    @Test
    fun `fail-closed - degenerate and undersized inputs are marked, never thrown`() {
        val empty = BeatGridDerivation.derive(StructureSignals.EMPTY)
        assertEquals(BeatGridDoc.GridSource.LOW_CONFIDENCE, empty.source)
        assertEquals(0L, empty.intervalFrames)

        val tooFew = BeatGridDerivation.derive(steady(bpm = 128.0, count = BeatGridDerivation.MIN_BEATS - 1))
        assertEquals(BeatGridDoc.GridSource.LOW_CONFIDENCE, tooFew.source)

        // A non-positive anchor rate is not derivable — marked, never thrown.
        val noRate = BeatGridDerivation.derive(steady(bpm = 128.0, count = 8).copy(sampleRate = 0))
        assertEquals(BeatGridDoc.GridSource.LOW_CONFIDENCE, noRate.source)

        // Duplicate beats (zero-valued spacing) leave no plausible interval — marked, not trusted.
        val duplicates = BeatGridDerivation.derive(
            StructureSignals(
                sampleRate = sampleRate,
                envelopeRateHz = 100,
                energyEnvelope = List(5) { 1f },
                beatPositions = listOf(0L, 0L, 0L, 0L, 0L),
                downbeatCandidates = emptyList(),
            ),
        )
        assertEquals(BeatGridDoc.GridSource.LOW_CONFIDENCE, duplicates.source)
        assertEquals(0L, duplicates.intervalFrames)
    }

    @Test
    fun `codec - a doc round-trips and hostile bytes fail closed to null`() {
        val doc = BeatGridDoc(12_345L, 22_500L, 0.9f, BeatGridDoc.GridSource.MEASURED)
        val bytes = BeatGridDoc.encode(doc)
        assertEquals(doc, BeatGridDoc.decode(bytes))

        assertNull(BeatGridDoc.decode(null))
        assertNull(BeatGridDoc.decode(listOf<Byte>(1, 2, 3, 4, 5)), "hostile bytes must fail closed")
    }
}
