package com.ocbpautomixer.core.analysis

import kotlin.math.abs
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

    /**
     * Story 6.5 — a steady train whose true period is NOT a multiple of the 10 ms analysis cell,
     * quantised exactly the way `StructureDetector` emits onsets (`index * frameSize`, i.e.
     * `floor(frame / cell) * cell`). This is the artefact the real library shows: the per-interval
     * median collapses to 16 320 (a cell multiple) while the true period is ~16 540.
     */
    private fun quantisedSteady(
        trueIntervalFrames: Long,
        count: Int,
        startFrame: Long = 0L,
        cellFrames: Long = 480L,
    ): StructureSignals {
        val beats = (0 until count).map { (startFrame + it.toLong() * trueIntervalFrames) / cellFrames * cellFrames }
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
        // Story 6.5: the adoption guard tightened the acceptance band from 5 % to 2 %, so a
        // reference 2.34 % away (131 vs 128) is now recorded as a measured-but-unadopted grid
        // instead of being committed. The octave gate above is unchanged.
        assertEquals(BeatGridDoc.GridSource.MEASURED, BeatGridDerivation.derive(measured, expectedBpm = 129f).source)
        val nearMiss = BeatGridDerivation.derive(measured, expectedBpm = 131f)
        assertEquals(BeatGridDoc.GridSource.LOW_CONFIDENCE, nearMiss.source)
        assertEquals(22_500L, nearMiss.intervalFrames, "the fitted interval is still recorded")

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

        // Review P5 removed a per-onset clamp using the non-negative phase invariant. Extreme
        // Long frame positions must still remain finite/in-bounds, not overflow a histogram bin.
        val extreme = BeatGridDerivation.derive(steady(128.0, 8).copy(
            beatPositions = listOf(0L, 22_500L, 45_000L, Long.MAX_VALUE - 22_500L, Long.MAX_VALUE),
        ))
        assertTrue(extreme.confidence.isFinite() && extreme.confidence in 0f..1f)
    }

    @Test
    fun `codec - a doc round-trips and hostile bytes fail closed to null`() {
        val doc = BeatGridDoc(12_345L, 22_500L, 0.9f, BeatGridDoc.GridSource.MEASURED)
        val bytes = BeatGridDoc.encode(doc)
        assertEquals(doc, BeatGridDoc.decode(bytes))

        assertNull(BeatGridDoc.decode(null))
        assertNull(BeatGridDoc.decode(listOf<Byte>(1, 2, 3, 4, 5)), "hostile bytes must fail closed")
    }

    // ---------------------------------------------------------------------------------------
    // Story 6.5 — robust sub-frame interval fit
    // ---------------------------------------------------------------------------------------

    @Test
    fun `Story 6_5 AC-1 - a cell-quantised steady train fits the true interval, not the 10 ms cell`() {
        // 16 540 frames ≈ 174.12 BPM — the MONSTA probe figure. Per-interval diffs are 16 320 or
        // 16 800 (a 10 ms cell apart), so the old median locks to 16 320 (176.47 BPM).
        val doc = BeatGridDerivation.derive(quantisedSteady(trueIntervalFrames = 16_540L, count = 300))

        assertEquals(BeatGridDoc.GridSource.MEASURED, doc.source, "the fitted grid must be adopted: $doc")
        assertTrue(
            abs(doc.intervalFrames - 16_540L) <= 4L,
            "fitted interval ${doc.intervalFrames} must be within 4 frames of the true 16 540",
        )
        assertTrue(doc.confidence >= BeatGridDerivation.MIN_CONFIDENCE, "confidence ${doc.confidence}")
        assertNotEquals(16_320L, doc.intervalFrames, "the quantisation artefact must not survive")
        assertEquals(0L, doc.startFrame, "a train starting at frame 0 anchors at frame 0")
    }

    @Test
    fun `Story 6_5 AC-1 - the PAY ATTENTION period 16 444 is fitted, not 16 320`() {
        val doc = BeatGridDerivation.derive(quantisedSteady(trueIntervalFrames = 16_444L, count = 300))

        assertEquals(BeatGridDoc.GridSource.MEASURED, doc.source, "the fitted grid must be adopted: $doc")
        assertTrue(
            abs(doc.intervalFrames - 16_444L) <= 4L,
            "fitted interval ${doc.intervalFrames} must be within 4 frames of the true 16 444",
        )
    }

    @Test
    fun `Story 6_5 AC-2 - a long quantised train keeps a steady region spanning the whole track`() {
        // Before the fix the 16 320 grid drifted a full beat every ~83 beats, so only ~47 beats
        // were ever "steady" and confidence plateaued at 0.5. A 300-beat train must now be whole.
        val doc = BeatGridDerivation.derive(quantisedSteady(trueIntervalFrames = 16_540L, count = 300))

        assertEquals(BeatGridDoc.GridSource.MEASURED, doc.source)
        assertTrue(doc.confidence >= 0.95f, "the whole train must be on grid: ${doc.confidence}")
        assertEquals(0L, doc.startFrame, "the steady region starts at the first beat, not beat ~47")
    }

    @Test
    fun `Story 6_5 AC-2 - off-beat onsets do not drag the fit off the beat`() {
        // ~15 % of the onsets are half-beat ghosts (the observed real-library onset mix). The fit
        // must reject them as outliers and keep the beat period.
        val trueInterval = 16_540L
        val base = quantisedSteady(trueIntervalFrames = trueInterval, count = 300)
        val withGhosts = ArrayList<Long>(base.beatPositions.size)
        base.beatPositions.forEachIndexed { index, beat ->
            withGhosts.add(beat)
            if (index % 7 == 3) withGhosts.add(beat + trueInterval / 2)
        }
        val signals = base.copy(beatPositions = withGhosts)

        val doc = BeatGridDerivation.derive(signals)

        assertEquals(BeatGridDoc.GridSource.MEASURED, doc.source, "the ghost onsets must be rejected: $doc")
        assertTrue(
            abs(doc.intervalFrames - trueInterval) <= 4L,
            "fitted interval ${doc.intervalFrames} must stay on the beat, not the half-beat",
        )
    }

    @Test
    fun `Story 6_5 AC-3 - a locally regular pickup cannot re-anchor the fitted steady grid`() {
        // A short, locally regular pickup is half a beat away from the long steady section.
        // Checking only two neighbouring gaps would call frame zero "steady", then discard the
        // fitted phase and mark almost the entire correctly fitted track as off-grid.
        val start = 206_400L
        val steady = quantisedSteady(trueIntervalFrames = 16_540L, count = 300, startFrame = start)
        val signals = steady.copy(
            beatPositions = listOf(0L, 16_320L, 32_640L) + steady.beatPositions,
            downbeatCandidates = listOf(0L, start),
        )

        val doc = BeatGridDerivation.derive(signals)

        assertEquals(start, doc.startFrame, "bar 1 must belong to the fitted steady grid, not the pickup")
        assertEquals(BeatGridDoc.GridSource.MEASURED, doc.source)
        assertTrue(abs(doc.intervalFrames - 16_540L) <= 4L)
        assertTrue(doc.confidence >= 0.95f, "the long steady region must retain its fitted phase: $doc")
    }

    @Test
    fun `Story 6_5 AC-5 - adoption requires agreement within 2 percent of the reference BPM`() {
        val signals = quantisedSteady(trueIntervalFrames = 16_540L, count = 300)
        val impliedBpm = 60.0 * sampleRate / 16_540.0 // ≈174.12

        // Within 2 % of the reference (174.6 is 0.28 % away) → adopted as MEASURED.
        val adopted = BeatGridDerivation.derive(signals, expectedBpm = impliedBpm.toFloat())
        assertEquals(BeatGridDoc.GridSource.MEASURED, adopted.source)

        // A reference 3.4 % away passes the 5 % octave gate but fails the 2 % adoption guard: the
        // fitted values are still recorded, never zeroed, and the committed grid is left alone.
        val rejected = BeatGridDerivation.derive(signals, expectedBpm = 180f)
        assertEquals(BeatGridDoc.GridSource.LOW_CONFIDENCE, rejected.source)
        assertTrue(abs(rejected.intervalFrames - 16_540L) <= 4L, "the fitted interval is still recorded: $rejected")
        assertTrue(rejected.confidence >= BeatGridDerivation.MIN_CONFIDENCE, "confidence is still measured: $rejected")

        // No reference BPM ⇒ the guard is inert (existing callers unchanged).
        assertEquals(BeatGridDoc.GridSource.MEASURED, BeatGridDerivation.derive(signals).source)
    }

    @Test
    fun `Story 6_5 AC-6 - a doc without the derivation fingerprint decodes as stale`() {
        val legacyJson = """{"startFrame":563520,"intervalFrames":16320,"confidence":0.48125,"source":"LOW_CONFIDENCE"}"""
        assertNull(
            BeatGridDoc.decode(legacyJson.encodeToByteArray().toList()),
            "a pre-6.5 doc must decode as absent so the warm-up re-derives it",
        )

        val current = BeatGridDoc(0L, 16_540L, 0.9f, BeatGridDoc.GridSource.MEASURED)
        assertEquals(BeatGridDoc.FINGERPRINT, current.derivationFingerprint)
        assertEquals(current, BeatGridDoc.decode(BeatGridDoc.encode(current)))
        assertNull(
            BeatGridDoc.decode(BeatGridDoc.encode(current.copy(derivationFingerprint = "beat-grid/superseded"))),
            "a present but superseded derivation fingerprint is stale too",
        )
    }

    @Test
    fun `Story 6_5 review D2 - four quantised beats cannot claim four-frame precision`() {
        val doc = BeatGridDerivation.derive(quantisedSteady(16_540L, 4), expectedBpm = 174.6f)
        assertEquals(BeatGridDoc.GridSource.LOW_CONFIDENCE, doc.source)
        assertTrue(doc.intervalFrames > 0L, "record the fit even when evidence is insufficient")
        assertTrue(doc.confidence >= BeatGridDerivation.MIN_CONFIDENCE, "phase support is not the precision guard")
    }

    @Test
    fun `Story 6_5 review D2 - quantisation precision also budgets the final rounding error`() {
        val signals = quantisedSteady(16_540L, 200).copy(
            beatPositions = List(200) { it.toLong() * 33_081L / 960L * 480L },
        )
        val doc = BeatGridDerivation.derive(signals, expectedBpm = (2_880_000.0 / 16_540.5).toFloat())
        assertEquals(BeatGridDoc.GridSource.LOW_CONFIDENCE, doc.source)
        assertTrue(doc.intervalFrames > 0L)
    }

    @Test
    fun `Story 6_5 review P3 - fitting cannot escape the plausible tempo band`() {
        val doc = BeatGridDerivation.derive(quantisedSteady(144_200L, 300), expectedBpm = 20f)
        assertEquals(BeatGridDoc.GridSource.LOW_CONFIDENCE, doc.source, "19_972 BPM must not become measured")
    }

    @Test
    fun `Story 6_5 review P4 - confidence describes the rounded stored grid even on a long track`() {
        val signals = quantisedSteady(16_540L, 20_000).copy(
            beatPositions = List(20_000) { it.toLong() * 33_081L / 960L * 480L },
        )
        val doc = BeatGridDerivation.derive(signals, expectedBpm = (2_880_000.0 / 16_540.5).toFloat())
        val period = doc.intervalFrames.toDouble()
        val considered = signals.beatPositions.filter { it >= doc.startFrame }
        val support = considered.count {
            val k = round((it - doc.startFrame) / period)
            abs(it - (doc.startFrame + k * period)) <= period * BeatGridDerivation.INTERVAL_TOLERANCE_RATIO
        }.toFloat() / considered.size
        assertEquals(support, doc.confidence, "never persist confidence for an unpersisted fractional period")
        assertEquals(BeatGridDoc.GridSource.LOW_CONFIDENCE, doc.source)
    }

    @Test
    fun `Story 6_5 review P6 - quantised fixtures include a non-cell-aligned source start`() {
        val signals = quantisedSteady(16_540L, 300, startFrame = 50_000L)
        assertEquals(49_920L, signals.beatPositions.first(), "quantise the absolute source frame")
        val doc = BeatGridDerivation.derive(signals, expectedBpm = 174.6f)
        assertEquals(49_920L, doc.startFrame)
        assertEquals(BeatGridDoc.GridSource.MEASURED, doc.source)
        assertTrue(abs(doc.intervalFrames - 16_540L) <= 4L)
    }

    // ---------------------------------------------------------------------------------------
    // CAP-1 (spec-epic7-live-session-followups, 2026-11-08; rule amended to level-change
    // 2026-11-09) — the groove-establishment anchor: bar 1 is the bar the groove actually
    // establishes — an energyEnvelope level that materially differs (up or down) from the mass
    // entering it — not the first merely-steady (quiet pad) bar.
    // ---------------------------------------------------------------------------------------

    /**
     * CAP-1 — a quantised pad-then-groove train: [padBars] steady bars at [padAmplitude] precede
     * the groove at [grooveAmplitude]. Every onset still beats at the true interval, so the
     * interval fit is untouched — only the anchor is in question. The default shape is the
     * pad-intro case (quiet pad, then the groove's brighter plateau); the margin/loud-pad
     * fixtures pass [padAmplitude]/[grooveAmplitude] pairs to pin the qualifying margins either
     * side of [BeatGridDerivation.GROOVE_CHANGE_FRACTION].
     */
    private fun padIntro(
        padBars: Int = 2,
        grooveBars: Int = 75,
        trueIntervalFrames: Long = 16_540L,
        startFrame: Long = 206_400L,
        cellFrames: Long = 480L,
        padAmplitude: Float = 0.1f,
        grooveAmplitude: Float = 1f,
    ): StructureSignals {
        val totalBeats = (padBars + grooveBars) * 4
        val beats = (0 until totalBeats).map {
            (startFrame + it.toLong() * trueIntervalFrames) / cellFrames * cellFrames
        }
        val spanCells = ((startFrame + totalBeats.toLong() * trueIntervalFrames) / cellFrames + 1L).toInt()
        val envelope = FloatArray(spanCells)
        beats.forEachIndexed { index, frame ->
            val bar = index / 4
            envelope[(frame / cellFrames).toInt()] = if (bar < padBars) padAmplitude else grooveAmplitude
        }
        return StructureSignals(
            sampleRate = sampleRate,
            envelopeRateHz = 100,
            energyEnvelope = envelope.toList(),
            beatPositions = beats,
            downbeatCandidates = emptyList(),
        )
    }

    @Test
    fun `CAP-1 - bar one is the bar the groove establishes, not the quiet steady pad bar`() {
        val interval = 16_540L
        val padBars = 2
        val startFrame = 206_400L
        val signals = padIntro(padBars = padBars, trueIntervalFrames = interval, startFrame = startFrame)
        val grooveStart = signals.beatPositions[padBars * 4]
        val expectedGrooveBarFrame = startFrame + padBars * (interval * 4)

        val doc = BeatGridDerivation.derive(signals, expectedBpm = 174.6f)

        assertEquals(BeatGridDoc.GridSource.MEASURED, doc.source, "the interval fit must still be adopted: $doc")
        assertTrue(abs(doc.intervalFrames - interval) <= 4L, "the interval is unchanged: ${doc.intervalFrames}")
        assertEquals(grooveStart, doc.startFrame, "bar 1 is the groove bar, not the pad bar: $doc")
        assertTrue(
            abs(doc.startFrame - expectedGrooveBarFrame) <= interval,
            "the anchor sits within one beat of the groove bar's strong beat: ${doc.startFrame} vs $expectedGrooveBarFrame",
        )
    }

    @Test
    fun `CAP-1 - uniform energy derives the same anchor as before (flat trains never qualify)`() {
        val signals = padIntro(padBars = 2)
        val flat = signals.copy(energyEnvelope = List(signals.energyEnvelope.size) { 1f })

        val doc = BeatGridDerivation.derive(flat, expectedBpm = 174.6f)

        assertEquals(BeatGridDoc.GridSource.MEASURED, doc.source)
        assertEquals(signals.beatPositions.first(), doc.startFrame, "no qualifying level change keeps today's selection")
        assertTrue(abs(doc.intervalFrames - 16_540L) <= 4L)
        assertTrue(doc.confidence >= BeatGridDerivation.MIN_CONFIDENCE)
    }

    @Test
    fun `CAP-1 - a degenerate envelope cannot move the anchor`() {
        val signals = padIntro(padBars = 2)
        for (broken in listOf(
            signals.copy(energyEnvelope = emptyList()),
            signals.copy(envelopeRateHz = 0),
            signals.copy(envelopeRateHz = -1),
            signals.copy(energyEnvelope = List(signals.energyEnvelope.size) { it.toFloat() }.map { if (it > 5f) Float.NaN else it }),
            signals.copy(energyEnvelope = List(signals.energyEnvelope.size) { -1f }),
        )) {
            val doc = BeatGridDerivation.derive(broken, expectedBpm = 174.6f)
            assertEquals(signals.beatPositions.first(), doc.startFrame, "no envelope data keeps today's selection: $doc")
            assertTrue(doc.confidence.isFinite() && doc.confidence in 0f..1f)
        }
    }

    @Test
    fun `CAP-1 precedence - a detector downbeat candidate at the pad bar cannot beat a qualifying groove bar`() {
        val interval = 16_540L
        val padBars = 2
        val startFrame = 206_400L
        val padIntroSignals = padIntro(padBars = padBars, trueIntervalFrames = interval, startFrame = startFrame)
        // The pre-rule selection chain would snap to this candidate (the pad bar's beat); the
        // groove-establishment rule must outrank it, never the other way round.
        val signals = padIntroSignals.copy(downbeatCandidates = listOf(padIntroSignals.beatPositions.first()))
        val grooveStart = signals.beatPositions[padBars * 4]

        val doc = BeatGridDerivation.derive(signals, expectedBpm = 174.6f)

        assertEquals(grooveStart, doc.startFrame, "the qualifying groove bar outranks the pad-bar candidate: $doc")
    }

    @Test
    fun `CAP-1 precedence - a detector candidate agreeing at the groove bar yields the same anchor`() {
        val interval = 16_540L
        val padBars = 2
        val startFrame = 206_400L
        val signals = padIntro(padBars = padBars, trueIntervalFrames = interval, startFrame = startFrame)
        val grooveStart = signals.beatPositions[padBars * 4]
        val agreeing = signals.copy(downbeatCandidates = listOf(grooveStart))

        val baseline = BeatGridDerivation.derive(signals, expectedBpm = 174.6f)
        val doc = BeatGridDerivation.derive(agreeing, expectedBpm = 174.6f)

        assertEquals(grooveStart, baseline.startFrame, "the governing comparison anchor: $baseline")
        assertEquals(baseline.startFrame, doc.startFrame, "an agreeing candidate changes nothing: $doc")
    }

    @Test
    fun `CAP-1 real margin - a 15-18 percent level change with mass above the floor anchors the groove bar`() {
        // The involved tracks qualify at -18.2% (id 977) / -14.2% (id 100) relative to what
        // entered bar 1 — 1.9-2.4x the shipped threshold. Both directions are pinned here so
        // threshold/scan-window retuning cannot silently re-introduce CAP-1 with suites green.
        val interval = 16_540L
        val padBars = 2
        val startFrame = 206_400L
        // Down-direction (the involved tracks' shape): pad 1.0 -> groove 0.85 (-15%) / 0.82 (-18%).
        for (grooveFraction in listOf(0.85f, 0.82f)) {
            val signals = padIntro(
                padBars = padBars, trueIntervalFrames = interval, startFrame = startFrame,
                padAmplitude = 1f, grooveAmplitude = grooveFraction,
            )
            val doc = BeatGridDerivation.derive(signals, expectedBpm = 174.6f)
            assertEquals(BeatGridDoc.GridSource.MEASURED, doc.source, "the fit must still be adopted: $doc")
            assertEquals(signals.beatPositions[padBars * 4], doc.startFrame,
                "the ${(1f - grooveFraction) * 100f}% down-change anchors the groove bar: $doc")
        }
        // Up-direction control at the same ~15% margin: pad 0.1 -> groove 0.115.
        val up = padIntro(
            padBars = padBars, trueIntervalFrames = interval, startFrame = startFrame,
            padAmplitude = 0.1f, grooveAmplitude = 0.115f,
        )
        val docUp = BeatGridDerivation.derive(up, expectedBpm = 174.6f)
        assertEquals(up.beatPositions[padBars * 4], docUp.startFrame,
            "the 15% up-change anchors the groove bar too: $docUp")
    }

    @Test
    fun `CAP-1 real margin - a just-below-the-floor level change keeps today's selection`() {
        // ~6% change, either direction: under the shipped 7.5% margin this never qualifies — and
        // if the margin were retuned down to ~5%, this fixture turns red, so the margin is pinned
        // from both sides without any hard-coded threshold readback.
        val interval = 16_540L
        val padBars = 2
        val startFrame = 206_400L
        val down = padIntro(
            padBars = padBars, trueIntervalFrames = interval, startFrame = startFrame,
            padAmplitude = 1f, grooveAmplitude = 0.94f,
        )
        val up = padIntro(
            padBars = padBars, trueIntervalFrames = interval, startFrame = startFrame,
            padAmplitude = 0.1f, grooveAmplitude = 0.106f,
        )
        assertEquals(down.beatPositions.first(), BeatGridDerivation.derive(down, 174.6f).startFrame,
            "a sub-margin down-change keeps today's selection")
        assertEquals(up.beatPositions.first(), BeatGridDerivation.derive(up, 174.6f).startFrame,
            "a sub-margin up-change keeps today's selection")
    }

    @Test
    fun `CAP-1 loud pad - a material level under an entering bar louder than the groove plateau anchors the groove`() {
        // Review 2026-11-09 (B13): the mass gate's peak must come from the scanned bars'
        // within-side masses, not from the entering windows — a loud entering bar that dominates
        // an entering-side peak would gate every quieter groove bar out of the scan and silently
        // re-introduce the pad anchor.
        val interval = 16_540L
        val startFrame = 206_400L
        val padBars = 1
        val signals = padIntro(padBars = padBars, trueIntervalFrames = interval, startFrame = startFrame,
            padAmplitude = 8f, grooveAmplitude = 1f)
        val grooveStart = signals.beatPositions[padBars * 4]
        val expectedGrooveBarFrame = startFrame + padBars * (interval * 4)

        val doc = BeatGridDerivation.derive(signals, expectedBpm = 174.6f)

        assertEquals(BeatGridDoc.GridSource.MEASURED, doc.source, "the fit must still be adopted: $doc")
        assertEquals(grooveStart, doc.startFrame, "the groove bar must not be mass-gated by the loud entering bar: $doc")
        assertTrue(
            abs(doc.startFrame - expectedGrooveBarFrame) <= interval,
            "the anchor sits within one beat of the groove bar's strong beat: $doc",
        )
    }

    @Test
    fun `CAP-1 loud pad - an entering bar louder than a similar plateau cannot move the anchor`() {
        // The loud-pad AC row: pad 1.0 entering the plateau at 0.94 (~6% below the margin). The
        // mass gate must be able to PASS here (a loud entering bar cannot defeat the scan), and
        // the honest answer is then "no qualifying level change" — today's selection stands.
        val signals = padIntro(padBars = 2, padAmplitude = 1f, grooveAmplitude = 0.94f)
        val padAnchor = signals.beatPositions.first()

        val doc = BeatGridDerivation.derive(signals, expectedBpm = 174.6f)

        assertEquals(BeatGridDoc.GridSource.MEASURED, doc.source, "the fit must still be adopted: $doc")
        assertEquals(padAnchor, doc.startFrame, "a loud pad at the plateau's own level never anchors later: $doc")
    }

    @Test
    fun `CAP-1 - uniform energy over a late steady start derives the pre-rule chain's anchor`() {
        // The second uniform-energy input class: irregular leading beats (a sub-plausible-band
        // aperiodic pickup) under a uniform envelope over the whole capture, no candidates. The
        // groove rule must be invisible here — the anchor is the pre-rule chain's steadyStart
        // (the steady region's first beat), never beatPositions.first().
        val interval = round(60.0 / 128.0 * sampleRate).toLong() // 22_500
        val intro = listOf(0L, 5_000L, 9_000L, 13_000L)
        val steadyRegion = (0 until 12).map { 50_000L + it * interval }
        val signals = StructureSignals(
            sampleRate = sampleRate,
            envelopeRateHz = 100,
            // 600 cells cover all scanned bars uniformly, so the groove scan genuinely compares
            // (and must find no qualifying level change in a flat envelope).
            energyEnvelope = List(600) { 1f },
            beatPositions = intro + steadyRegion,
            downbeatCandidates = emptyList(),
        )

        val doc = BeatGridDerivation.derive(signals)

        assertEquals(BeatGridDoc.GridSource.MEASURED, doc.source, "the fit must still be adopted: $doc")
        assertEquals(50_000L, doc.startFrame,
            "uniform inputs anchor as the pre-rule chain does — the steady start, not the first beat: $doc")
        assertTrue(doc.confidence >= BeatGridDerivation.MIN_CONFIDENCE)
    }

    @Test
    fun `CAP-1 - a doc under the superseded interval-fit fingerprint decodes as stale`() {
        val superseded = """{"startFrame":572640,"intervalFrames":16540,"confidence":0.717,"source":"MEASURED",
            "derivationFingerprint":"beat-grid/robust-interval-fit-v2"}""".encodeToByteArray().toList()
        assertNull(
            BeatGridDoc.decode(superseded),
            "the superseded derivation fingerprint is stale (never usable) so the warm-up re-derives it",
        )
        assertEquals(BeatGrid(572_640L, 16_540L), BeatGridDoc.committedMeasuredGrid(superseded),
            "coordinate provenance survives so the committed grid is protected while stale")
    }

    @Test
    fun `Story 6_5 review P2 - measured commit provenance round-trips without granting stale quality`() {
        val grid = BeatGrid(45_120L, 22_560L)
        val legacy = """{"startFrame":45120,"intervalFrames":22560,"confidence":0.9,"source":"MEASURED"}"""
            .encodeToByteArray().toList()
        assertNull(BeatGridDoc.decode(legacy))
        assertEquals(grid, BeatGridDoc.committedMeasuredGrid(legacy))
        val repaired = BeatGridDoc(grid.startFrame, grid.intervalFrames, 0f, BeatGridDoc.GridSource.BPM_FALLBACK,
            retainedMeasuredGrid = grid)
        val decoded = BeatGridDoc.decode(BeatGridDoc.encode(repaired))
        assertEquals(repaired, decoded)
        assertEquals(BeatGridDoc.GridSource.BPM_FALLBACK, decoded?.source)
        assertEquals(grid, BeatGridDoc.committedMeasuredGrid(BeatGridDoc.encode(repaired)))
        val hostile = BeatGridDoc.encode(repaired.copy(retainedMeasuredGrid = BeatGrid(0L, 0L)))
        assertNull(BeatGridDoc.decode(hostile))
        assertNull(BeatGridDoc.committedMeasuredGrid(hostile))
    }
}
