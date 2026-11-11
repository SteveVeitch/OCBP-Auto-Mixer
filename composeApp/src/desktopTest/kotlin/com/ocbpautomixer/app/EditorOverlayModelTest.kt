package com.ocbpautomixer.app

import com.ocbpautomixer.app.ui.editor.EditorCursor
import com.ocbpautomixer.app.ui.editor.EditorGridElement
import com.ocbpautomixer.app.ui.editor.EditorGridSpan
import com.ocbpautomixer.app.ui.editor.EditorPresentation
import com.ocbpautomixer.app.ui.editor.EditorViewportMath
import com.ocbpautomixer.app.ui.editor.buildEditorSnapshot
import com.ocbpautomixer.app.ui.editor.editorClosesOn
import com.ocbpautomixer.app.ui.editor.editorPresentation
import com.ocbpautomixer.core.analysis.AnalysisResult
import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.analysis.OutroAnatomyDoc
import com.ocbpautomixer.core.analysis.PhraseMapDoc
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Story 8.1 (Task: pure model tests): unit coverage for [EditorViewportMath] — snap/zoom/
 * readout/clamps — and for [buildEditorSnapshot]'s presence-gated, fail-closed decode. Pure
 * JVM tests, no Compose harness (the `com.ocbpautomixer.app.ui.editor` model is deliberately
 * Compose-free).
 *
 * The pinned grid mirrors WaveformMixMarkersTest's fixture conventions: 128 BPM on the 48 kHz
 * anchor => intervalFrames = 22_500 and 4-beat bars of 90_000 frames; 7_200_000 frames = 80 bars.
 */
class EditorOverlayModelTest {

    private val sampleHeadSpan = EditorGridSpan(
        anchorFrame = 0L,
        intervalFrames = 22_500L,
        totalFrames = 7_200_000L,
    )
    private val anchoredSpan = sampleHeadSpan.copy(anchorFrame = 96_000L)
    private val degenerateSpan = EditorGridSpan(anchorFrame = 0L, intervalFrames = 0L, totalFrames = 7_200_000L)

    // --- snapToGridElement -------------------------------------------------------------------

    @Test
    fun `snap rounds to the nearest beat of the anchor's lattice`() {
        val element = EditorViewportMath.snapToGridElement(frame = 33_749L, span = sampleHeadSpan)!!
        assertEquals(1L, element.beatIndex)
        assertEquals(22_500L, element.frame)
        assertFalse("an off-bar beat is a tick, not a bar line", element.isBarLine)
    }

    @Test
    fun `snap onto a bar line keeps the bar-line identity and bar number`() {
        // 360_500 rounds to beat 16 = bar 5's first beat (bars are 90_000 frames).
        val element = EditorViewportMath.snapToGridElement(frame = 360_500L, span = sampleHeadSpan)!!
        assertEquals(16L, element.beatIndex)
        assertEquals(360_000L, element.frame)
        assertTrue(element.isBarLine)
        assertEquals(5L, element.barNumber)
    }

    @Test
    fun `snap before the anchor clamps to the anchor - no fabricated position`() {
        val element = EditorViewportMath.snapToGridElement(frame = 0L, span = anchoredSpan)!!
        assertEquals(0L, element.beatIndex)
        assertEquals(96_000L, element.frame)
        assertTrue(element.isBarLine)
        assertEquals(1L, element.barNumber)
    }

    @Test
    fun `snap past the last audible tick clamps to it`() {
        // lastBeatIndex = (7_200_000 - 96_000 - 1) / 22_500 = 315 -> last tick at 7_183_500,
        // strictly before the verified end.
        val element = EditorViewportMath.snapToGridElement(frame = 7_200_000L, span = anchoredSpan)!!
        assertEquals(315L, element.beatIndex)
        assertEquals(7_183_500L, element.frame)
        assertTrue("the last tick sits strictly before the track end", element.frame < anchoredSpan.totalFrames)
    }

    @Test
    fun `snap fails closed with no usable grid`() {
        assertNull(EditorViewportMath.snapToGridElement(0L, degenerateSpan))
        assertNull(EditorViewportMath.snapToGridElement(0L, sampleHeadSpan.copy(totalFrames = 0L)))
        assertNull(EditorViewportMath.snapToGridElement(0L, sampleHeadSpan.copy(anchorFrame = -1L)))
        // An anchor at or past the end carries no audible lattice at all.
        assertNull(EditorViewportMath.snapToGridElement(0L, sampleHeadSpan.copy(anchorFrame = 7_200_000L)))
    }

    // --- readout + bar numbering -------------------------------------------------------------

    @Test
    fun `bar numbers count from the anchor`() {
        assertEquals(1L, EditorViewportMath.snapToGridElement(0L, sampleHeadSpan)!!.barNumber)
        // 78_000 rounds to beat 3 (mid-bar of bar 1), not across the bar-2 line at 90_000.
        assertEquals(1L, EditorViewportMath.snapToGridElement(78_000L, sampleHeadSpan)!!.barNumber)
        assertEquals(2L, EditorViewportMath.snapToGridElement(90_000L, sampleHeadSpan)!!.barNumber)
        assertEquals(80L, EditorViewportMath.snapToGridElement(7_192_500L, sampleHeadSpan)!!.barNumber)
    }

    @Test
    fun `readout is BAR n dot m-ss-t`() {
        val element = EditorViewportMath.snapToGridElement(1_507_500L, sampleHeadSpan)!!
        assertEquals("BAR 17 \u00B7 0:31.4", EditorViewportMath.readout(element))
    }

    @Test
    fun `formatTime renders m-ss-t at the 48 kHz anchor`() {
        assertEquals("0:00.0", EditorViewportMath.formatTime(0L))
        assertEquals("0:00.9", EditorViewportMath.formatTime(43_200L))
        assertEquals("0:36.0", EditorViewportMath.formatTime(1_728_000L))
        assertEquals("1:01.0", EditorViewportMath.formatTime(61L * 48_000L))
        assertEquals("0:00.0", EditorViewportMath.formatTime(-5L))
    }

    @Test
    fun `barNumberAt names the marker's bar or declines outside the span`() {
        assertEquals(73L, EditorViewportMath.barNumberAt(6_480_000L, sampleHeadSpan))
        assertNull("before the anchor", EditorViewportMath.barNumberAt(0L, anchoredSpan))
        assertNull("at or past the end", EditorViewportMath.barNumberAt(7_200_000L, sampleHeadSpan))
        assertNull(EditorViewportMath.barNumberAt(0L, degenerateSpan))
    }

    // --- initialPan ------------------------------------------------------------------------------

    @Test
    fun `initial pan centers the anchor when there is room`() {
        // A late anchor (bar 41) maps to content x = (3_600_000/90_000)*24 = 960px; centering it
        // in an 804px viewport puts it 558px into the pan range (max 1116).
        val lateAnchor = sampleHeadSpan.copy(anchorFrame = 3_600_000L)
        assertEquals(558f, EditorViewportMath.initialPan(lateAnchor, 24f, 804f))
    }

    @Test
    fun `initial pan clamps when the anchor cannot be centered`() {
        // A sample-head anchor maps to content x 0 — centering would go negative, so pan 0.
        assertEquals(0f, EditorViewportMath.initialPan(sampleHeadSpan, 24f, 804f))
        // An anchor whose centered pan would exceed the content: the clamp wins.
        val nearEnd = sampleHeadSpan.copy(anchorFrame = 7_110_000L)
        val contentWidth = EditorViewportMath.contentWidthPx(sampleHeadSpan, 24f) // 1920
        val wanted = EditorViewportMath.frameToPx(7_110_000L, sampleHeadSpan, 24f) - 402f
        assertEquals(EditorViewportMath.clampPan(wanted, contentWidth, 804f), EditorViewportMath.initialPan(nearEnd, 24f, 804f))
    }

    @Test
    fun `initial pan fails closed to zero for degenerate inputs`() {
        assertEquals(0f, EditorViewportMath.initialPan(degenerateSpan, 24f, 804f))
        assertEquals(0f, EditorViewportMath.initialPan(sampleHeadSpan, 24f, 0f))
        assertEquals(0f, EditorViewportMath.initialPan(sampleHeadSpan, 0f, 804f))
    }

    // --- presentation decisions ------------------------------------------------------------------

    @Test
    fun `editorClosesOn is true only for the folded view`() {
        assertTrue(editorClosesOn(MixerViewState.FOLDED))
        assertFalse(editorClosesOn(MixerViewState.UNFOLDED))
    }

    @Test
    fun `editorPresentation maps no request to Closed and a request without a snapshot to Loading`() {
        assertEquals(EditorPresentation.Closed, editorPresentation(null, null))
        assertEquals(EditorPresentation.Closed, editorPresentation(null, buildEditorSnapshot(7L, "T", fullAnalysis())))
        // The blocker/auto-close outcome: an open request whose snapshot has not landed (or
        // cannot render) renders the transparent blocker and the fetch effect closes it.
        assertEquals(EditorPresentation.Loading, editorPresentation(7L, null))
    }

    @Test
    fun `editorPresentation maps a ready snapshot to Open carrying it`() {
        val snapshot = buildEditorSnapshot(7L, "T", fullAnalysis())!!
        assertEquals(EditorPresentation.Open(snapshot), editorPresentation(7L, snapshot))
    }

    // --- zoom + pan clamps -------------------------------------------------------------------

    @Test
    fun `zoom clamps to the defined px-per-bar bounds`() {
        assertEquals(EditorViewportMath.MIN_PX_PER_BAR, EditorViewportMath.clampPxPerBar(1f))
        assertEquals(EditorViewportMath.MAX_PX_PER_BAR, EditorViewportMath.clampPxPerBar(10_000f))
        assertEquals(36f, EditorViewportMath.zoomedPxPerBar(24f, 1.5f))
        assertEquals(EditorViewportMath.MIN_PX_PER_BAR, EditorViewportMath.zoomedPxPerBar(8f, 0.25f))
        assertEquals(EditorViewportMath.MAX_PX_PER_BAR, EditorViewportMath.zoomedPxPerBar(300f, 2f))
        // A non-finite/degenerate factor leaves the clamped current zoom in place.
        assertEquals(24f, EditorViewportMath.zoomedPxPerBar(24f, Float.NaN))
    }

    @Test
    fun `pan clamps so the viewport never leaves the content`() {
        assertEquals(200f, EditorViewportMath.clampPan(300f, contentWidthPx = 300f, viewportWidthPx = 100f))
        assertEquals(0f, EditorViewportMath.clampPan(-5f, contentWidthPx = 300f, viewportWidthPx = 100f))
        // Content narrower than the viewport: no pan at all, never an inverted range.
        assertEquals(0f, EditorViewportMath.clampPan(50f, contentWidthPx = 50f, viewportWidthPx = 100f))
        assertEquals(0f, EditorViewportMath.clampPan(Float.NaN, 300f, 100f))
    }

    @Test
    fun `zoom keeps the focused content point visually fixed`() {
        val tenBars = EditorGridSpan(0L, 22_500L, 900_000L) // content: 240px @24/bar, 480px @48/bar
        assertEquals(240f, EditorViewportMath.contentWidthPx(tenBars, 24f))
        // Focus x=50 at pan 0 holds content x 50; doubling the zoom doubles content coordinates,
        // so the same point sits at content x 100 and the pan must become 50.
        assertEquals(50f, EditorViewportMath.panAfterZoom(0f, 24f, 48f, 100f, 50f, tenBars))
        // Mid-content: pan 100, focus 30 -> (100 + 30) * 2 - 30 = 230, within the new range.
        assertEquals(230f, EditorViewportMath.panAfterZoom(100f, 24f, 48f, 100f, 30f, tenBars))
    }

    @Test
    fun `zoom clamps the pan when the focused point cannot stay`() {
        // 3 bars: content 144px at 48px/bar under a 100px viewport -> max pan 44 wins over the
        // zoom-about-point's 90.
        val threeBars = EditorGridSpan(0L, 22_500L, 270_000L)
        assertEquals(44f, EditorViewportMath.panAfterZoom(0f, 24f, 48f, 100f, 90f, threeBars))
    }

    // --- fraction mapping round trip ----------------------------------------------------------

    @Test
    fun `frame to px and px to frame round-trip`() {
        val frame = 3_565_050L
        val px = EditorViewportMath.frameToPx(frame, sampleHeadSpan, EditorViewportMath.DEFAULT_PX_PER_BAR)
        assertEquals(frame, EditorViewportMath.pxToFrame(px, sampleHeadSpan, EditorViewportMath.DEFAULT_PX_PER_BAR))
    }

    @Test
    fun `fraction maps over the frame span and clamps`() {
        assertEquals(0f, EditorViewportMath.frameToFraction(0L, sampleHeadSpan))
        assertEquals(1f, EditorViewportMath.frameToFraction(7_200_000L, sampleHeadSpan))
        assertEquals(0.5f, EditorViewportMath.frameToFraction(3_600_000L, sampleHeadSpan), 0.0001f)
        assertEquals(0f, EditorViewportMath.frameToFraction(-10L, sampleHeadSpan))
        assertEquals(0f, EditorViewportMath.frameToFraction(10L, sampleHeadSpan.copy(totalFrames = 0L)))
    }

    @Test
    fun `content width is zero for a degenerate span`() {
        assertEquals(0f, EditorViewportMath.contentWidthPx(degenerateSpan, 24f))
        assertEquals(0f, EditorViewportMath.contentWidthPx(sampleHeadSpan, 0f))
        assertEquals(80f * 24f, EditorViewportMath.contentWidthPx(sampleHeadSpan, 24f))
    }

    // --- buildEditorSnapshot: presence-gated, fail-closed --------------------------------------

    private fun fullAnalysis(
        waveform: List<Float>? = listOf(0.5f, 1f, 0.25f),
        grid: BeatGrid? = BeatGrid(0L, 22_500L),
        decodedTotalFrames: Long? = 7_200_000L,
        phraseDoc: List<Byte>? = null,
        outroDoc: List<Byte>? = null,
    ) = AnalysisResult(
        analysisVersion = AnalysisResult.CURRENT_VERSION,
        bpm = 128f,
        musicalKey = "8A",
        beatGrid = grid,
        decodedTotalFrames = decodedTotalFrames,
        waveformOverview = waveform,
        phraseMapDoc = phraseDoc,
        outroAnatomyDoc = outroDoc,
    )

    private val phraseDoc = PhraseMapDoc.encode(
        PhraseMapDoc(
            boundaries = listOf(
                PhraseMapDoc.PhraseBoundary(startFrame = 0L, barCount = 16, label = PhraseMapDoc.PhraseLabel.INTRO),
                PhraseMapDoc.PhraseBoundary(startFrame = 1_440_000L, barCount = 16, label = PhraseMapDoc.PhraseLabel.DROP),
            ),
            confidence = 0.9f,
            gridStartFrame = 0L,
            gridIntervalFrames = 22_500L,
        ),
    )

    @Test
    fun `snapshot carries waveform, grid, phrase blocks and the mix-out point`() {
        val snapshot = buildEditorSnapshot(
            trackId = 7L,
            title = "Neon Meridian",
            analysis = fullAnalysis(
                phraseDoc = phraseDoc,
                outroDoc = OutroAnatomyDoc.encode(
                    OutroAnatomyDoc(
                        classification = OutroAnatomyDoc.OutroClassification.DJ_FRIENDLY,
                        mixOutPointFrame = 6_480_000L,
                        confidence = 0.9f,
                    ),
                ),
            ),
        )!!
        assertEquals(7L, snapshot.trackId)
        assertEquals("Neon Meridian", snapshot.title)
        assertEquals(3, snapshot.waveform.size)
        assertEquals(0L, snapshot.grid.anchorFrame)
        assertEquals(22_500L, snapshot.grid.intervalFrames)
        assertEquals(7_200_000L, snapshot.grid.totalFrames)
        assertEquals(2, snapshot.phraseBlocks.size)
        assertEquals("Intro", snapshot.phraseBlocks.first().label)
        assertEquals(1_440_000L, snapshot.phraseBlocks.first().endFrame)
        assertEquals(6_480_000L, snapshot.mixOutPointFrame)
    }

    @Test
    fun `absent optional docs decode as absent layers, never placeholders`() {
        val snapshot = buildEditorSnapshot(7L, "T", fullAnalysis())!!
        assertTrue("no phrase doc -> no blocks", snapshot.phraseBlocks.isEmpty())
        assertNull("no outro doc -> no mix-out line", snapshot.mixOutPointFrame)
    }

    @Test
    fun `corrupt derived docs fail closed to absent layers`() {
        val snapshot = buildEditorSnapshot(
            7L,
            "T",
            fullAnalysis(phraseDoc = listOf<Byte>(1, 2, 3), outroDoc = listOf<Byte>(9)),
        )!!
        assertTrue(snapshot.phraseBlocks.isEmpty())
        assertNull(snapshot.mixOutPointFrame)
    }

    @Test
    fun `a mix-out at or past the verified span is not drawn`() {
        val snapshot = buildEditorSnapshot(
            7L,
            "T",
            fullAnalysis(
                outroDoc = OutroAnatomyDoc.encode(
                    OutroAnatomyDoc(OutroAnatomyDoc.OutroClassification.DJ_FRIENDLY, mixOutPointFrame = 9_000_000L, confidence = 0.9f),
                ),
            ),
        )!!
        assertNull(snapshot.mixOutPointFrame)
        // Review gate (aligned with barNumberAt): a Mix-Out exactly AT the end is excluded too —
        // barNumberAt declines it, so accepting it would draw a marker the semantics never name.
        val atEnd = buildEditorSnapshot(
            7L,
            "T",
            fullAnalysis(
                outroDoc = OutroAnatomyDoc.encode(
                    OutroAnatomyDoc(OutroAnatomyDoc.OutroClassification.DJ_FRIENDLY, mixOutPointFrame = 7_200_000L, confidence = 0.9f),
                ),
            ),
        )!!
        assertNull(atEnd.mixOutPointFrame)
    }

    @Test
    fun `snapshot fails closed when a required presence piece is missing`() {
        assertNull("no waveform", buildEditorSnapshot(7L, "T", fullAnalysis(waveform = null)))
        // Review gate (aligned with the presence query): an EMPTY waveform is the detector's
        // degenerate-input marker, not a drawable body — the editor does not open on it.
        assertNull("empty waveform", buildEditorSnapshot(7L, "T", fullAnalysis(waveform = emptyList())))
        assertNull("no committed grid", buildEditorSnapshot(7L, "T", fullAnalysis(grid = null)))
        assertNull("no verified length", buildEditorSnapshot(7L, "T", fullAnalysis(decodedTotalFrames = null)))
        assertNull("degenerate length", buildEditorSnapshot(7L, "T", fullAnalysis(decodedTotalFrames = 0L)))
        assertNull("degenerate grid interval", buildEditorSnapshot(7L, "T", fullAnalysis(grid = BeatGrid(0L, 0L))))
        assertNull("anchor at the end", buildEditorSnapshot(7L, "T", fullAnalysis(grid = BeatGrid(7_200_000L, 22_500L))))
    }

    @Test
    fun `a phrase map incompatible with the committed grid is not drawn`() {
        // The doc's grid geometry disagrees with the committed grid the engine schedules on.
        val incompatible = PhraseMapDoc.encode(
            PhraseMapDoc(
                boundaries = listOf(PhraseMapDoc.PhraseBoundary(0L, 4, PhraseMapDoc.PhraseLabel.INTRO)),
                confidence = 0.9f,
                gridStartFrame = 0L,
                gridIntervalFrames = 30_000L, // != committed 22_500
            ),
        )
        val snapshot = buildEditorSnapshot(7L, "T", fullAnalysis(phraseDoc = incompatible))!!
        assertTrue(snapshot.phraseBlocks.isEmpty())
    }

    // --- view-state close decision (I/O matrix: fold closes the overlay) -----------------------

    @Test
    fun `the editor closes on a transition into the folded view state only`() {
        assertTrue("folded hosts no editor — the overlay closes", editorClosesOn(MixerViewState.FOLDED))
        assertFalse("unfolded keeps it open", editorClosesOn(MixerViewState.UNFOLDED))
    }

    // --- cursorAtTap (owner amendment: pre-anchor raw cursor) ----------------------------------

    @Test
    fun `tap before the anchor holds the exact frame - before bar 1`() {
        val cursor = EditorViewportMath.cursorAtTap(48_000L, anchoredSpan)!!
        assertTrue("pre-anchor tap is raw", cursor is EditorCursor.BeforeGrid)
        assertEquals(48_000L, cursor.frame)
        assertEquals("0:01.0 \u00B7 before bar 1", EditorViewportMath.readout(cursor))
    }

    @Test
    fun `pre-anchor taps clamp into the span - never negative`() {
        val cursor = EditorViewportMath.cursorAtTap(-5L, anchoredSpan) as EditorCursor.BeforeGrid
        assertEquals(0L, cursor.frame)
    }

    @Test
    fun `tap exactly at the anchor snaps to bar 1`() {
        val cursor = EditorViewportMath.cursorAtTap(96_000L, anchoredSpan)!! as EditorCursor.OnGrid
        assertEquals(1L, cursor.element.barNumber)
        assertTrue(cursor.element.isBarLine)
    }

    @Test
    fun `tap right of the anchor snaps to the nearest element`() {
        val cursor = EditorViewportMath.cursorAtTap(96_000L + 11_000L, anchoredSpan)!! as EditorCursor.OnGrid
        assertEquals(EditorGridElement(beatIndex = 0L, frame = 96_000L), cursor.element)
    }

    @Test
    fun `cursorAtTap fails closed with no usable grid`() {
        assertNull(EditorViewportMath.cursorAtTap(0L, degenerateSpan))
        assertNull(EditorViewportMath.cursorAtTap(0L, sampleHeadSpan.copy(anchorFrame = 7_200_000L)))
    }
}
