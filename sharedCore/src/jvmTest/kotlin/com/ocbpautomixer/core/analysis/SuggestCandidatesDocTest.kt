package com.ocbpautomixer.core.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Story 8.4 (OGC FR-6, AD-29): the persisted Suggest candidate document — the already-computed
 * groove-scan evidence (mass-gated candidate bars + the steady-start bar-0 line) written as an
 * additive, fingerprint-stamped sidecar document, read back fail-closed by the editor.
 *
 * Three contracts are pinned here: the pure capture-time factory (only `massQualified` bars, the
 * relative mass scaled by the scan's own peak — a trace that gated nothing yields a real
 * fingerprint-present EMPTY document), the codec round-trip, and the fail-closed decode that turns
 * a stale/corrupt/out-of-bounds column into "no suggestions" rather than a crash or a bogus chip.
 */
class SuggestCandidatesDocTest {

    // ---- fromScanTrace: the pure capture-time factory (CAPTURE / CAPTURE-EMPTY rows) ----

    private fun bar(
        index: Int,
        line: Double,
        within: Double?,
        qualified: Boolean = true,
    ) = GrooveCandidateBarDiag(
        candidateIndex = index,
        barLineFrame = line,
        enteringMass = 0.2,
        withinMass = within,
        massQualified = qualified,
        change = 0.1,
        changeQualified = qualified,
        snappedBeat = null,
    )

    private fun trace(
        steadyStart: Long = 90_000L,
        peak: Double = 1.0,
        bars: List<GrooveCandidateBarDiag> = emptyList(),
    ) = GrooveScanTrace(
        steadyStartFrame = steadyStart,
        fittedIntervalFrames = 22_500L,
        fittedAnchorFrame = 90_000.0,
        toleranceFrames = 22.5,
        scanPeakMass = peak,
        noiseFloorMass = peak * BeatGridDerivation.GROOVE_NOISE_FRACTION,
        bars = bars,
        resolvedAnchor = null,
        resolvedBy = "no-qualifying-bar",
    )

    @Test
    fun `capture keeps only mass-qualified bars, scaled by the scan peak and in scan order`() {
        val doc = SuggestCandidatesDoc.fromScanTrace(
            trace(
                bars = listOf(
                    bar(index = 2, line = 90_000.0 + 2 * 4 * 22_500.0, within = 0.5),
                    // Un-gated by mass → never a suggestion (the scan already decided it).
                    bar(index = 1, line = 90_000.0 + 4 * 22_500.0, within = 0.9, qualified = false),
                    bar(index = 3, line = 90_000.0 + 3 * 4 * 22_500.0, within = 0.25),
                    // A scanned bar whose within-side mass is missing is not evidence.
                    bar(index = 4, line = 90_000.0 + 4 * 4 * 22_500.0, within = null),
                ),
                peak = 0.5,
            ),
        )

        assertEquals(90_000L, doc.steadyStartFrame, "the trace's own steady start is the bar-0 basis")
        assertEquals(listOf(2, 3), doc.candidates.map { it.candidateIndex }, "only gated bars, in scan order")
        assertEquals(listOf(90_000L + 180_000L, 90_000L + 270_000L), doc.candidates.map { it.barLineFrame })
        assertEquals(listOf(1f, 0.5f), doc.candidates.map { it.relativeMass }, "relative mass = within / scan peak")
        assertEquals(BeatGridDoc.FINGERPRINT, doc.derivationFingerprint)
    }

    @Test
    fun `capture clamps relative mass into 0 to 1 and drops non-finite evidence`() {
        val doc = SuggestCandidatesDoc.fromScanTrace(
            trace(
                bars = listOf(
                    // A within-mass ABOVE the peak is impossible for the scan but must never
                    // produce a >100 % chip.
                    bar(index = 1, line = 90_000.0, within = 4.0),
                    bar(index = 2, line = Double.NaN, within = 0.5),
                    bar(index = 3, line = -1.0, within = 0.5),
                    bar(index = 4, line = 180_000.0, within = Double.POSITIVE_INFINITY),
                ),
                peak = 1.0,
            ),
        )

        assertEquals(listOf(1), doc.candidates.map { it.candidateIndex })
        assertEquals(1f, doc.candidates.single().relativeMass, "the relative mass never exceeds 100 %")
        assertTrue(doc.candidates.all { it.barLineFrame >= 0L })
    }

    @Test
    fun `capture with no usable peak still writes a real EMPTY document (the scan ran, nothing qualified)`() {
        // A trace that ran but gated nothing out (no peak basis): empty list, same fingerprint —
        // the owner's CAPTURE-EMPTY ruling renders its steady-start chip alone at the editor layer.
        val noPeak = SuggestCandidatesDoc.fromScanTrace(
            trace(peak = 0.0, bars = listOf(bar(index = 1, line = 90_000.0, within = 0.5))),
        )
        assertTrue(noPeak.candidates.isEmpty(), "no peak basis = no relative mass = no scan candidate")
        assertEquals(BeatGridDoc.FINGERPRINT, noPeak.derivationFingerprint)
    }

    @Test
    fun `capture clamps a negative trace steady start and stays bounded by the scan window`() {
        val negative = SuggestCandidatesDoc.fromScanTrace(
            trace(steadyStart = -5L, bars = emptyList()),
        )
        assertEquals(0L, negative.steadyStartFrame, "a negative steady start is not a position - clamped to the file's floor")

        val many = (1..BeatGridDerivation.GROOVE_SCAN_BARS + 4).map {
            bar(index = it, line = it * 90_000.0, within = 0.5)
        }
        val bounded = SuggestCandidatesDoc.fromScanTrace(trace(bars = many))
        assertEquals(
            BeatGridDerivation.GROOVE_SCAN_BARS,
            bounded.candidates.size,
            "a hostile trace can never balloon the stored document",
        )
    }

    // ---- codec: round-trip, determinism, fail-closed decode ----

    private val doc = SuggestCandidatesDoc(
        steadyStartFrame = 90_000L,
        candidates = listOf(
            SuggestCandidate(barLineFrame = 270_000L, candidateIndex = 2, relativeMass = 0.75f),
            SuggestCandidate(barLineFrame = 450_000L, candidateIndex = 4, relativeMass = 0.5f),
        ),
    )

    @Test
    fun `document round-trips losslessly and encodes byte-identically`() {
        val encoded = SuggestCandidatesDoc.encode(doc)

        assertEquals(doc, SuggestCandidatesDoc.decode(encoded))
        assertEquals(encoded, SuggestCandidatesDoc.encode(doc), "the codec is pure and deterministic (AD-12)")
        assertTrue(
            ByteArray(encoded.size) { encoded[it] }.decodeToString().contains("derivationFingerprint"),
            "encodeDefaults always writes the fingerprint the presence check depends on",
        )
    }

    @Test
    fun `decode is fail-closed on absent hostile and fingerprint-less bytes`() {
        assertNull(SuggestCandidatesDoc.decode(null), "absent column = no suggestions")
        assertNull(SuggestCandidatesDoc.decode(listOf<Byte>()), "empty bytes are not a document")
        assertNull(SuggestCandidatesDoc.decode(listOf<Byte>(1, 2, 3)), "hostile bytes never throw")

        val stripped = """{"steadyStartFrame":0,"candidates":[]}""".encodeToByteArray().toList()
        assertNull(SuggestCandidatesDoc.decode(stripped), "a fingerprint-less document decodes absent")
    }

    @Test
    fun `a superseded derivation fingerprint decodes absent - stale, never a chip`() {
        val stale = """
            {"steadyStartFrame":0,"candidates":[{"barLineFrame":90000,"candidateIndex":1,"relativeMass":0.5}],"derivationFingerprint":"beat-grid/superseded"}
        """.trimIndent().encodeToByteArray().toList()

        assertNull(SuggestCandidatesDoc.decode(stale))
    }

    @Test
    fun `parseable but out-of-bounds documents decode absent`() {
        fun encoded(
            steadyStart: Long = 0L,
            candidates: List<SuggestCandidate> = emptyList(),
        ) = SuggestCandidatesDoc.encode(SuggestCandidatesDoc(steadyStartFrame = steadyStart, candidates = candidates))

        assertNull(
            SuggestCandidatesDoc.decode(encoded(steadyStart = -1L)),
            "a negative steady start is not a position",
        )
        assertNull(
            SuggestCandidatesDoc.decode(
                encoded(candidates = listOf(SuggestCandidate(barLineFrame = -1L, candidateIndex = 1, relativeMass = 0.5f))),
            ),
            "a negative bar line is not a lattice position",
        )
        assertNull(
            SuggestCandidatesDoc.decode(
                encoded(candidates = listOf(SuggestCandidate(barLineFrame = 0L, candidateIndex = 0, relativeMass = 0.5f))),
            ),
            "the scan's candidate index is 1-based",
        )
        assertNull(
            SuggestCandidatesDoc.decode(
                encoded(
                    candidates = listOf(
                        SuggestCandidate(barLineFrame = 0L, candidateIndex = BeatGridDerivation.GROOVE_SCAN_BARS + 1, relativeMass = 0.5f),
                    ),
                ),
            ),
            "no candidate exists past the scan window",
        )
        assertNull(
            SuggestCandidatesDoc.decode(
                encoded(candidates = listOf(SuggestCandidate(barLineFrame = 0L, candidateIndex = 1, relativeMass = 1.5f))),
            ),
            "relative mass is a fraction of the peak",
        )
        assertNull(
            SuggestCandidatesDoc.decode(
                """{"steadyStartFrame":0,"candidates":[{"barLineFrame":0,"candidateIndex":1,"relativeMass":NaN}],
                    "derivationFingerprint":"beat-grid/established-groove-v1"}""".encodeToByteArray().toList(),
            ),
            "a non-finite mass can never drive a chip label",
        )
        assertNull(
            SuggestCandidatesDoc.decode(
                encoded(
                    candidates = (1..BeatGridDerivation.GROOVE_SCAN_BARS + 1).map {
                        SuggestCandidate(barLineFrame = it.toLong(), candidateIndex = 1, relativeMass = 0.5f)
                    },
                ),
            ),
            "the document is bounded to the scan window",
        )
    }

    @Test
    fun `a document with an empty candidate list is a real, decodable outcome`() {
        // CAPTURE-EMPTY is distinguishable from an absent column at the storage layer — the
        // owner's ruling renders the empty document's steady-start chip alone at the editor layer.
        val empty = SuggestCandidatesDoc(steadyStartFrame = 12_000L)
        assertEquals(empty, SuggestCandidatesDoc.decode(SuggestCandidatesDoc.encode(empty)))
    }
}
