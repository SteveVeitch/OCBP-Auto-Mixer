package com.ocbpautomixer.core.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Story 8.2: the two owner-authored documents (AD-29), the Effective Grid resolution helper, and
 * the pure geometric primitives behind the owner writes — the cue snap (bar-lane class) and the
 * phrase-map re-base (labels/barCounts/block chain preserved, embedded grid updated).
 */
class OwnerDocumentsTest {

    // ---- OwnerGridCalibrationDoc: encode/decode round-trip + fail-closed invariants ----

    @Test
    fun `calibration doc round-trips losslessly with provenance and marker`() {
        val doc = OwnerGridCalibrationDoc(
            anchorFrame = 123_456L,
            intervalFrames = 22_500L,
            primitivesApplied = listOf(
                OwnerCalibrationPrimitive.BAR_INDEX_NUDGE,
                OwnerCalibrationPrimitive.BEAT_PHASE_ROTATE,
            ),
            priorGridFingerprint = "beat-grid/established-groove-v1",
            timestampMs = 1_762_000_000_000L,
        )

        val decoded = OwnerGridCalibrationDoc.decode(OwnerGridCalibrationDoc.encode(doc))

        assertEquals(doc, decoded, "encode must write the marker (encodeDefaults) and decode must read it back")
        assertEquals(OwnerGridCalibrationDoc.MARKER, decoded?.marker)
    }

    @Test
    fun `calibration doc decodes fail-closed on absent null hostile or invariant-violating bytes`() {
        assertNull(OwnerGridCalibrationDoc.decode(null), "absent column = uncalibrated")
        assertNull(OwnerGridCalibrationDoc.decode(listOf<Byte>(0, 1, 2)), "hostile bytes never throw")

        // A doc without the marker field is stale/hostile — the committed grid schedules.
        val stripped = """
            {"anchorFrame":100,"intervalFrames":22500}
        """.trimIndent().encodeToByteArray().toList()
        assertNull(OwnerGridCalibrationDoc.decode(stripped), "a marker-less doc decodes absent")

        assertNull(
            OwnerGridCalibrationDoc.decode(
                OwnerGridCalibrationDoc.encode(
                    OwnerGridCalibrationDoc(anchorFrame = -1L, intervalFrames = 22_500L),
                ),
            ),
            "a negative anchor is not a lattice",
        )
        assertNull(
            OwnerGridCalibrationDoc.decode(
                OwnerGridCalibrationDoc.encode(OwnerGridCalibrationDoc(anchorFrame = 0L, intervalFrames = 0L)),
            ),
            "a zero interval is not a grid",
        )
        assertNull(
            OwnerGridCalibrationDoc.decode(
                OwnerGridCalibrationDoc.encode(OwnerGridCalibrationDoc(anchorFrame = 0L, intervalFrames = Long.MAX_VALUE)),
            ),
            "an unbounded interval could overflow the bar math it feeds",
        )
    }

    // ---- OwnerCueDoc: encode/decode round-trip + fail-closed invariants ----

    @Test
    fun `cue doc round-trips losslessly with exact frame and snapped reading`() {
        val doc = OwnerCueDoc(exactFrame = 9_876_543L, snappedBarFrame = 9_720_000L, barIndex = 13L, phraseLabel = PhraseMapDoc.PhraseLabel.UP)

        val decoded = OwnerCueDoc.decode(OwnerCueDoc.encode(doc))

        assertEquals(doc, decoded)
        assertEquals(OwnerCueDoc.MARKER, decoded?.marker)
    }

    @Test
    fun `cue doc decodes fail-closed on hostile or invariant-violating bytes`() {
        assertNull(OwnerCueDoc.decode(null))
        assertNull(OwnerCueDoc.decode(listOf<Byte>(9, 9)), "hostile bytes never throw")

        val stripped = """{"exactFrame":100}""".encodeToByteArray().toList()
        assertNull(OwnerCueDoc.decode(stripped), "a marker-less doc decodes absent")

        assertNull(
            OwnerCueDoc.decode(OwnerCueDoc.encode(OwnerCueDoc(exactFrame = -1L))),
            "a negative exact frame is not an owner pick",
        )
        assertNull(
            OwnerCueDoc.decode(OwnerCueDoc.encode(OwnerCueDoc(exactFrame = 100L, snappedBarFrame = 90L))),
            "a snapped bar line without its bar index is a broken reading pair",
        )
        assertNull(
            OwnerCueDoc.decode(OwnerCueDoc.encode(OwnerCueDoc(exactFrame = 100L, phraseLabel = PhraseMapDoc.PhraseLabel.OUTRO))),
            "a phrase reading requires a snapped bar line",
        )
    }

    // ---- OwnerCueDoc.snapped: the bar-lane cue snap (AD-30) ----

    private val grid = BeatGrid(startFrame = 4_800L, intervalFrames = 12_000L)

    @Test
    fun `cue snaps to the CONTAINING bar line of the effective grid with a 1-based bar index`() {
        // bar = 4 * 12_000 = 48_000; bar 1 = 4_800, bar 2 = 52_800, bar 3 = 100_800.
        // A frame inside bar 2 snaps DOWN to bar 2's line (bar-lane class, never the next boundary).
        val cue = OwnerCueDoc.snapped(exactFrame = 60_000L, grid = grid, phraseMap = null)

        assertEquals(60_000L, cue.exactFrame, "the exact owner frame is preserved verbatim")
        assertEquals(52_800L, cue.snappedBarFrame, "the cue anchors at its own containing bar line")
        assertEquals(2L, cue.barIndex)
        assertNull(cue.phraseLabel, "no phrase map = nullable phrase reading")
    }

    @Test
    fun `cue snap on the anchor line is bar 1`() {
        val cue = OwnerCueDoc.snapped(exactFrame = 4_800L, grid = grid, phraseMap = null)
        assertEquals(4_800L, cue.snappedBarFrame)
        assertEquals(1L, cue.barIndex)
    }

    @Test
    fun `cue snap reads the phrase block containing the snapped bar`() {
        // Two blocks: bar 1-2 INTRO, bar 3-6 UP.
        val phraseMap = PhraseMapDoc(
            boundaries = listOf(
                PhraseMapDoc.PhraseBoundary(startFrame = 4_800L, barCount = 2, label = PhraseMapDoc.PhraseLabel.INTRO),
                PhraseMapDoc.PhraseBoundary(startFrame = 100_800L, barCount = 4, label = PhraseMapDoc.PhraseLabel.UP),
            ),
            confidence = 0.9f,
            gridStartFrame = 4_800L,
            gridIntervalFrames = 12_000L,
        )
        assertEquals(PhraseMapDoc.PhraseLabel.INTRO, OwnerCueDoc.snapped(60_000L, grid, phraseMap).phraseLabel, "bar 2 is inside the first block")
        assertEquals(PhraseMapDoc.PhraseLabel.UP, OwnerCueDoc.snapped(120_000L, grid, phraseMap).phraseLabel, "bar 4 is inside the second block")
        assertNull(OwnerCueDoc.snapped(400_000L, grid, phraseMap).phraseLabel, "a bar past the map's blocks has no reading")
    }

    @Test
    fun `cue snap before the grid anchor keeps the exact frame with a null reading`() {
        val cue = OwnerCueDoc.snapped(exactFrame = 100L, grid = grid, phraseMap = null)

        assertEquals(100L, cue.exactFrame, "the exact frame never silently moves")
        assertNull(cue.snappedBarFrame, "an honest null reading (before bar 1)")
        assertNull(cue.barIndex)
        assertNotNull(OwnerCueDoc.decode(OwnerCueDoc.encode(cue)), "the degenerate doc is still storable")
    }

    // ---- effectiveGridOf / ownerGridOf: the Effective Grid resolution (AD-29) ----

    private fun result(ownerDoc: List<Byte>? = null, committed: BeatGrid? = BeatGrid(1_000L, 500L)) =
        AnalysisResult(
            analysisVersion = AnalysisResult.CURRENT_VERSION,
            bpm = 128f,
            musicalKey = "8A",
            beatGrid = committed,
            ownerGridCalibrationDoc = ownerDoc,
        )

    @Test
    fun `effective grid resolves the OWNER grid when the calibration doc is present and valid`() {
        val owner = OwnerGridCalibrationDoc.encode(
            OwnerGridCalibrationDoc(anchorFrame = 90_000L, intervalFrames = 22_500L),
        )
        val resolved = effectiveGridOf(result(ownerDoc = owner))

        assertEquals(BeatGrid(90_000L, 22_500L), resolved, "the owner grid is trusted — no confidence fallback")
        assertEquals(BeatGrid(90_000L, 22_500L), ownerGridOf(result(ownerDoc = owner)))
    }

    @Test
    fun `effective grid falls back to the committed grid without a valid calibration`() {
        assertEquals(BeatGrid(1_000L, 500L), effectiveGridOf(result(ownerDoc = null)), "uncalibrated = committed")
        assertEquals(
            BeatGrid(1_000L, 500L),
            effectiveGridOf(result(ownerDoc = listOf<Byte>(1, 2, 3))),
            "a hostile owner BLOB fails closed to absent — the committed grid schedules",
        )
        assertNull(ownerGridOf(result(ownerDoc = null)))
        assertNull(ownerGridOf(result(ownerDoc = listOf<Byte>(1, 2, 3))))

        // A gridless row with no owner doc resolves to null (pre-editor behavior).
        assertNull(effectiveGridOf(result(ownerDoc = null, committed = null)))
    }

    // ---- PhraseMapDoc.rebasedTo: the pure geometric re-base (AD-29/OGC FR-3) ----

    private fun latticeDocOn(grid: BeatGrid): PhraseMapDoc {
        val bar = grid.intervalFrames * 4L
        return PhraseMapDoc(
            boundaries = listOf(
                PhraseMapDoc.PhraseBoundary(startFrame = grid.startFrame, barCount = 4, label = PhraseMapDoc.PhraseLabel.INTRO),
                PhraseMapDoc.PhraseBoundary(startFrame = grid.startFrame + 4 * bar, barCount = 8, label = PhraseMapDoc.PhraseLabel.UP),
                PhraseMapDoc.PhraseBoundary(startFrame = grid.startFrame + 12 * bar, barCount = 16, label = PhraseMapDoc.PhraseLabel.OUTRO),
            ),
            confidence = 0.9f,
            gridStartFrame = grid.startFrame,
            gridIntervalFrames = grid.intervalFrames,
        )
    }

    @Test
    fun `rebase moves boundaries onto the new lattice preserving the block chain and labels`() {
        val committedGrid = BeatGrid(48_000L, 12_000L)
        val ownerGrid = BeatGrid(2_200L, 12_500L)
        val doc = latticeDocOn(committedGrid)

        val rebased = doc.rebasedTo(ownerGrid)!!

        assertEquals(
            listOf(4, 8, 16),
            rebased.boundaries.map { it.barCount },
            "the block chain (barCounts) is preserved verbatim",
        )
        assertEquals(
            listOf(PhraseMapDoc.PhraseLabel.INTRO, PhraseMapDoc.PhraseLabel.UP, PhraseMapDoc.PhraseLabel.OUTRO),
            rebased.boundaries.map { it.label },
            "labels are preserved verbatim",
        )
        val bar = ownerGrid.intervalFrames * 4L
        assertEquals(ownerGrid.startFrame, rebased.boundaries[0].startFrame, "boundary 0 = the owner anchor (bar 1)")
        assertEquals(ownerGrid.startFrame + 4 * bar, rebased.boundaries[1].startFrame, "boundary 1 = anchor + 4 bars")
        assertEquals(ownerGrid.startFrame + 12 * bar, rebased.boundaries[2].startFrame, "boundary 2 = anchor + 12 bars")
        assertEquals(ownerGrid.startFrame, rebased.gridStartFrame, "the embedded grid fields move to the new grid")
        assertEquals(ownerGrid.intervalFrames, rebased.gridIntervalFrames)
        assertEquals(PhraseMapDoc.OWNER_REBASED_MARKER, rebased.ownerRebasedMarker, "an owner-action re-base stamps the marker")
        assertEquals(doc.confidence, rebased.confidence, "no confidence change — no analysis pass")
        assertEquals(doc.derivationFingerprint, rebased.derivationFingerprint)
        // The re-based doc decodes validly against the new grid (the resolution invariant).
        assertEquals(rebased, PhraseMapDoc.decode(PhraseMapDoc.encode(rebased), ownerGrid))
    }

    @Test
    fun `rebase is idempotent against the same grid`() {
        val grid = BeatGrid(48_000L, 12_000L)
        val doc = latticeDocOn(grid)
        val once = doc.rebasedTo(grid)!!
        assertEquals(once, once.rebasedTo(grid)!!, "re-basing onto the same grid is a fixed point")
    }

    @Test
    fun `rebase of an empty or absent-grid doc is a passthrough and never stamps the marker`() {
        val emptyMarker = PhraseMapDoc(emptyList(), 0f)
        assertEquals(emptyMarker, emptyMarker.rebasedTo(BeatGrid(0L, 500L)), "an empty (low-confidence) map has no geometry to move")
        assertNull(emptyMarker.rebasedTo(BeatGrid(0L, 500L))?.ownerRebasedMarker, "a passthrough never freezes a confidence-zero map as owner-re-based")
    }

    @Test
    fun `rebase fails closed on a non-lattice doc or an unsafe grid`() {
        // A doc whose boundaries are not a barCount-lattice chain (hand-built, not decoded).
        val nonLattice = PhraseMapDoc(
            boundaries = listOf(PhraseMapDoc.PhraseBoundary(startFrame = 5L, barCount = 3, label = PhraseMapDoc.PhraseLabel.INTRO)),
            confidence = 0.9f,
            gridStartFrame = 0L,
            gridIntervalFrames = 12_000L,
        )
        assertNull(nonLattice.rebasedTo(BeatGrid(0L, 12_000L)), "barCount 3 is not a lattice block size — fail closed")

        assertNull(latticeDocOn(BeatGrid(0L, 12_000L)).rebasedTo(BeatGrid(0L, 0L)), "a zero interval cannot host a bar lattice")
        assertNull(latticeDocOn(BeatGrid(0L, 12_000L)).rebasedTo(BeatGrid(-1L, 12_000L)), "a negative anchor is not a lattice")
    }

    @Test
    fun `engine re-base (ownerRebased false) preserves geometry without stamping the marker`() {
        val doc = latticeDocOn(BeatGrid(48_000L, 12_000L))
        val engine = doc.rebasedTo(BeatGrid(2_200L, 12_500L), ownerRebased = false)!!
        val owner = doc.rebasedTo(BeatGrid(2_200L, 12_500L))!!

        assertNull(engine.ownerRebasedMarker, "an engine re-base records no owner-action provenance")
        assertEquals(
            engine.copy(ownerRebasedMarker = PhraseMapDoc.OWNER_REBASED_MARKER),
            owner,
            "owner and engine re-bases differ ONLY in the marker",
        )
    }

    @Test
    fun `rebase overflow guards fail closed instead of wrapping`() {
        // A doc valid on a small-interval grid (bar 4000, chain of 64 bars) cannot be laid out on
        // a MAX/128-interval grid: 32 blocks × bar = Long.MAX past a non-zero anchor overflows.
        val doc = PhraseMapDoc(
            boundaries = listOf(
                PhraseMapDoc.PhraseBoundary(startFrame = 0L, barCount = 32, label = PhraseMapDoc.PhraseLabel.INTRO),
                PhraseMapDoc.PhraseBoundary(startFrame = 128_000L, barCount = 32, label = PhraseMapDoc.PhraseLabel.UP),
            ),
            confidence = 0.9f,
            gridStartFrame = 0L,
            gridIntervalFrames = 1_000L,
        )
        assertEquals(doc, PhraseMapDoc.decode(PhraseMapDoc.encode(doc), BeatGrid(0L, 1_000L)), "precondition: the fixture is a valid lattice doc")
        assertNull(doc.rebasedTo(BeatGrid(1L, Long.MAX_VALUE / 128L)), "the overflow guard bails instead of wrapping")
    }

    @Test
    fun `the additive marker field round-trips without changing the uncalibrated decode shape`() {
        val doc = latticeDocOn(BeatGrid(0L, 12_000L))
        val encoded = PhraseMapDoc.encode(doc)
        assertTrue(
            ByteArray(encoded.size) { encoded[it] }.decodeToString().contains("ownerRebasedMarker"),
            "encodeDefaults writes the null marker field so the decode presence checks stay stable",
        )
        assertNull(PhraseMapDoc.decode(encoded)?.ownerRebasedMarker, "uncalibrated docs decode with no marker")
    }
}
