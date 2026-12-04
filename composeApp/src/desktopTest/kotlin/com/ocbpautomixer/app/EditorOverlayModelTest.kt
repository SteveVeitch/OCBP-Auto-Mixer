package com.ocbpautomixer.app

import com.ocbpautomixer.app.ui.editor.EditorCursor
import com.ocbpautomixer.app.ui.editor.EditorCloseOutcome
import com.ocbpautomixer.app.ui.editor.EditorCueEdit
import com.ocbpautomixer.app.ui.editor.EditorCueMarker
import com.ocbpautomixer.app.ui.editor.EditorCueSetResult
import com.ocbpautomixer.app.ui.editor.EditorEditState
import com.ocbpautomixer.app.ui.editor.EditorGridElement
import com.ocbpautomixer.app.ui.editor.EditorGridSpan
import com.ocbpautomixer.app.ui.editor.EditorPhraseBlock
import com.ocbpautomixer.app.ui.editor.EditorPresentation
import com.ocbpautomixer.app.ui.editor.EditorSaveAdoption
import com.ocbpautomixer.app.ui.editor.EditorSaveComposition
import com.ocbpautomixer.app.ui.editor.EditorSuggestion
import com.ocbpautomixer.app.ui.editor.EditorViewportMath
import com.ocbpautomixer.app.ui.editor.buildEditorSnapshot
import com.ocbpautomixer.app.ui.editor.editorAnchorSelection
import com.ocbpautomixer.app.ui.editor.editorAuditionConfirmCopy
import com.ocbpautomixer.app.ui.editor.editorAuditionPlan
import com.ocbpautomixer.app.ui.editor.editorCloseRequest
import com.ocbpautomixer.app.ui.editor.editorClosesOn
import com.ocbpautomixer.app.ui.editor.editorComposeSaveOutcome
import com.ocbpautomixer.app.ui.editor.editorCueFlagLabel
import com.ocbpautomixer.app.ui.editor.editorCueMarker
import com.ocbpautomixer.app.ui.editor.editorCueMarkerDescription
import com.ocbpautomixer.app.ui.editor.editorCueSaveAdoption
import com.ocbpautomixer.app.ui.editor.editorCueSetStatus
import com.ocbpautomixer.app.ui.editor.editorPresentation
import com.ocbpautomixer.app.ui.editor.editorPreviewBlocks
import com.ocbpautomixer.app.ui.editor.editorRecursor
import com.ocbpautomixer.app.ui.editor.editorRelativeMassPercent
import com.ocbpautomixer.app.ui.editor.editorSaveAdoption
import com.ocbpautomixer.app.ui.editor.editorSuggestionDescription
import com.ocbpautomixer.app.ui.editor.editorSuggestionLabel
import com.ocbpautomixer.app.ui.editor.editorSuggestions
import com.ocbpautomixer.app.ui.editor.editorTransientGrid
import com.ocbpautomixer.core.analysis.AnalysisResult
import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.analysis.OutroAnatomyDoc
import com.ocbpautomixer.core.analysis.OwnerCalibrationPrimitive
import com.ocbpautomixer.core.analysis.OwnerCueDoc
import com.ocbpautomixer.core.analysis.OwnerGridCalibrationDoc
import com.ocbpautomixer.core.analysis.PhraseMapDoc
import com.ocbpautomixer.core.analysis.SuggestCandidate
import com.ocbpautomixer.core.analysis.SuggestCandidatesDoc
import com.ocbpautomixer.core.audio.DeckTransportState
import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.DeckState
import com.ocbpautomixer.core.metadata.OwnerDocumentOutcome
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
        ownerDoc: List<Byte>? = null,
        suggestDoc: List<Byte>? = null,
        cueDoc: List<Byte>? = null,
    ) = AnalysisResult(
        analysisVersion = AnalysisResult.CURRENT_VERSION,
        bpm = 128f,
        musicalKey = "8A",
        beatGrid = grid,
        decodedTotalFrames = decodedTotalFrames,
        waveformOverview = waveform,
        phraseMapDoc = phraseDoc,
        outroAnatomyDoc = outroDoc,
        ownerGridCalibrationDoc = ownerDoc,
        ownerCueDoc = cueDoc,
        suggestCandidatesDoc = suggestDoc,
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

    // --- Story 8.3: snapshot extension (Effective Grid + committed ghost + owner badge) ---------

    private val ownerGrid = BeatGrid(startFrame = 90_000L, intervalFrames = 22_500L)

    @Test
    fun `an owner-calibrated row opens on the owner grid with the committed grid as the ghost`() {
        val snapshot = buildEditorSnapshot(
            7L,
            "T",
            fullAnalysis(ownerDoc = OwnerGridCalibrationDoc.encode(OwnerGridCalibrationDoc(anchorFrame = 90_000L, intervalFrames = 22_500L))),
        )!!
        assertEquals("the Effective Grid is the owner calibration (trusted, AD-29)", ownerGrid, BeatGrid(snapshot.grid.anchorFrame, snapshot.grid.intervalFrames))
        assertTrue(snapshot.ownerSet)
        assertEquals("the ghost layer carries the committed engine grid", 0L, snapshot.committedGrid?.anchorFrame)
        assertEquals(22_500L, snapshot.committedGrid?.intervalFrames)
    }

    @Test
    fun `an uncalibrated row opens byte-identically on the committed grid`() {
        val snapshot = buildEditorSnapshot(7L, "T", fullAnalysis())!!
        assertFalse(snapshot.ownerSet)
        assertEquals(0L, snapshot.grid.anchorFrame)
        assertEquals("committed == effective on uncalibrated rows", snapshot.grid, snapshot.committedGrid)
    }

    @Test
    fun `a hostile owner doc decodes fail-closed to the committed grid`() {
        val snapshot = buildEditorSnapshot(7L, "T", fullAnalysis(ownerDoc = listOf<Byte>(1, 2, 3)))!!
        assertFalse(snapshot.ownerSet)
        assertEquals(0L, snapshot.grid.anchorFrame)
        assertEquals(snapshot.grid, snapshot.committedGrid)
    }

    @Test
    fun `an owner anchor outside the verified span fails the snapshot closed`() {
        assertNull(
            buildEditorSnapshot(
                7L,
                "T",
                fullAnalysis(ownerDoc = OwnerGridCalibrationDoc.encode(OwnerGridCalibrationDoc(anchorFrame = 7_200_000L, intervalFrames = 22_500L))),
            ),
        )
    }

    // --- Story 8.3: the calibration edit state + primitive transforms ---------------------------

    private fun cleanEdit(span: EditorGridSpan = sampleHeadSpan) = EditorEditState.of(span)

    @Test
    fun `set as bar 1 moves the candidate anchor to the selected bar line`() {
        val moved = cleanEdit().setAnchorToBarLine(EditorGridElement(beatIndex = 16L, frame = 360_000L))
        assertEquals(360_000L, moved.candidateAnchorFrame)
        assertTrue(moved.dirty)
        assertEquals(listOf(OwnerCalibrationPrimitive.BAR_INDEX_NUDGE), moved.primitivesApplied)
    }

    @Test
    fun `set as bar 1 on the anchor's own bar line is a no-op`() {
        val edit = cleanEdit()
        assertEquals(edit, edit.setAnchorToBarLine(EditorGridElement(beatIndex = 0L, frame = 0L)))
        assertFalse(edit.dirty)
    }

    @Test
    fun `nudge -1 bar from the anchor is refused - the anchor never goes negative`() {
        val edit = cleanEdit()
        assertEquals(edit, edit.nudgeBars(-1L, sampleHeadSpan.totalFrames))
        // ...and the anchor stays a real lattice position, never clamped into a negative frame.
        assertEquals(0L, edit.candidateAnchorFrame)
    }

    @Test
    fun `nudge +1 bar moves the anchor one bar later`() {
        val moved = cleanEdit().nudgeBars(1L, sampleHeadSpan.totalFrames)
        assertEquals(90_000L, moved.candidateAnchorFrame)
        assertEquals(listOf(OwnerCalibrationPrimitive.BAR_INDEX_NUDGE), moved.primitivesApplied)
    }

    @Test
    fun `nudge past the verified end is refused`() {
        val edit = cleanEdit(sampleHeadSpan.copy(anchorFrame = 7_110_000L)) // bar 80 — the last bar
        assertEquals(edit, edit.nudgeBars(1L, sampleHeadSpan.totalFrames))
    }

    @Test
    fun `rotate shifts the anchor by one beat and half a beat`() {
        assertEquals(22_500L, cleanEdit().rotateHalfBeats(2, sampleHeadSpan.totalFrames).candidateAnchorFrame)
        assertEquals(11_250L, cleanEdit().rotateHalfBeats(1, sampleHeadSpan.totalFrames).candidateAnchorFrame)
        assertEquals(7_199_000L - 22_500L, cleanEdit(sampleHeadSpan.copy(anchorFrame = 7_199_000L)).rotateHalfBeats(-2, sampleHeadSpan.totalFrames).candidateAnchorFrame)
    }

    @Test
    fun `rotate floors the half-beat for an odd interval and keeps whole beats exact`() {
        val odd = EditorGridSpan(0L, 22_501L, 7_200_000L)
        assertEquals(11_250L, cleanEdit(odd).rotateHalfBeats(1, odd.totalFrames).candidateAnchorFrame)
        assertEquals(22_501L, cleanEdit(odd).rotateHalfBeats(2, odd.totalFrames).candidateAnchorFrame)
    }

    @Test
    fun `rotate is refused when the anchor would leave the audible track`() {
        val edit = cleanEdit()
        assertEquals(edit, edit.rotateHalfBeats(-1, sampleHeadSpan.totalFrames))
        val nearEnd = cleanEdit(sampleHeadSpan.copy(anchorFrame = 7_199_000L))
        assertEquals(nearEnd, nearEnd.rotateHalfBeats(1, sampleHeadSpan.totalFrames))
    }

    @Test
    fun `stretch accumulates tenths of a BPM from the baseline and re-derives the interval`() {
        val oneStep = cleanEdit().stretchInterval(1L)
        assertEquals("round(2_880_000 / 128.1) = 22_482", 22_482L, oneStep.candidateIntervalFrames)
        assertEquals(1L, oneStep.stretchDeltaTenths())
        assertEquals("+0.1 BPM", oneStep.bpmDeltaReadout())

        val twoSteps = oneStep.stretchInterval(1L)
        assertEquals(22_465L, twoSteps.candidateIntervalFrames)
        assertEquals(2L, twoSteps.stretchDeltaTenths())

        // Stepping back down re-derives symmetrically and returns to the baseline...
        val backToBaseline = twoSteps.stretchInterval(-1L).stretchInterval(-1L)
        assertEquals(22_500L, backToBaseline.candidateIntervalFrames)
        assertFalse("candidate == baseline again", backToBaseline.dirty)
        assertEquals("+0.0 BPM", backToBaseline.bpmDeltaReadout())
        // ...and one press further reaches the negative side.
        val negative = backToBaseline.stretchInterval(-1L)
        assertEquals(22_518L, negative.candidateIntervalFrames)
        assertEquals("\u22120.1 BPM", negative.bpmDeltaReadout())
    }

    @Test
    fun `stretch refuses a step outside the AD-29 two percent window of the baseline interval`() {
        val edit = cleanEdit()
        // +2.7 BPM at 128 BPM: candidate interval 22_034, delta 466 > 22_500/50 = 450 — refused.
        assertEquals(edit, edit.stretchInterval(27L))
        // +2.6 BPM sits exactly inside: candidate 22_052, delta 448 <= 450.
        val stretched = edit.stretchInterval(26L)
        assertEquals(22_052L, stretched.candidateIntervalFrames)
        assertEquals("+2.6 BPM", stretched.bpmDeltaReadout())
        assertEquals("the bound disables further presses in the same direction", stretched, stretched.stretchInterval(1L))
        // The bound is symmetric: 25 presses down from the baseline reach it, the 26th is refused.
        val down = edit.stretchInterval(-25L)
        assertEquals(22_948L, down.candidateIntervalFrames)
        assertEquals("\u22122.5 BPM", down.bpmDeltaReadout())
        assertEquals("the bound disables further presses in the same direction", down, down.stretchInterval(-1L))
    }

    @Test
    fun `combined primitives accumulate provenance in one edit (the 65 signature)`() {
        val combined = cleanEdit()
            .nudgeBars(1L, sampleHeadSpan.totalFrames)
            .rotateHalfBeats(2, sampleHeadSpan.totalFrames)
        assertEquals(112_500L, combined.candidateAnchorFrame)
        assertEquals(
            listOf(OwnerCalibrationPrimitive.BAR_INDEX_NUDGE, OwnerCalibrationPrimitive.BEAT_PHASE_ROTATE),
            combined.primitivesApplied,
        )
        assertTrue(combined.dirty)
    }

    @Test
    fun `revert restores the last saved state and clears the provenance`() {
        val edit = cleanEdit()
            .nudgeBars(1L, sampleHeadSpan.totalFrames)
            .stretchInterval(3L)
        assertTrue(edit.dirty)
        assertEquals(cleanEdit(), edit.reverted())
        assertFalse(edit.reverted().dirty)
    }

    @Test
    fun `a round trip back to the baseline is not dirty even with provenance`() {
        val edit = cleanEdit().nudgeBars(1L, sampleHeadSpan.totalFrames).nudgeBars(-1L, sampleHeadSpan.totalFrames)
        assertFalse(edit.dirty)
        assertEquals(2, edit.primitivesApplied.size)
    }

    @Test
    fun `the anchor selection is the bar line the cursor grips`() {
        assertEquals(
            EditorGridElement(beatIndex = 16L, frame = 360_000L),
            editorAnchorSelection(EditorCursor.OnGrid(EditorGridElement(beatIndex = 16L, frame = 360_000L))),
        )
        assertNull("a beat-tick cursor selects nothing", editorAnchorSelection(EditorCursor.OnGrid(EditorGridElement(beatIndex = 1L, frame = 22_500L))))
        assertNull("a pre-anchor cursor selects nothing", editorAnchorSelection(EditorCursor.BeforeGrid(48_000L)))
        assertNull("no cursor selects nothing", editorAnchorSelection(null))
    }

    // --- Story 8.3: the live preview re-base + cursor re-snap ----------------------------------

    private val phraseBlocks = listOf(
        EditorPhraseBlock(0L, 1_440_000L, "Intro", 16),
        EditorPhraseBlock(1_440_000L, 2_880_000L, "Drop", 16),
    )

    @Test
    fun `the preview re-base reproduces the stored geometry at the baseline`() {
        assertEquals(phraseBlocks, editorPreviewBlocks(phraseBlocks, sampleHeadSpan, sampleHeadSpan))
    }

    @Test
    fun `the preview re-base moves the block chain onto the candidate grid`() {
        val candidate = EditorGridSpan(90_000L, 22_500L, 7_200_000L)
        val preview = editorPreviewBlocks(phraseBlocks, candidate, sampleHeadSpan)
        assertEquals(90_000L, preview[0].startFrame)
        assertEquals(90_000L + 16L * 90_000L, preview[0].endFrame)
        assertEquals(90_000L + 16L * 90_000L, preview[1].startFrame)
        assertEquals("labels + barCounts are preserved; only the frames move", 16, preview[1].barCount)
        assertEquals("Drop", preview[1].label)
    }

    @Test
    fun `the preview re-base drops blocks the candidate grid pushes past the canvas extent`() {
        val candidate = EditorGridSpan(7_110_000L, 22_500L, 7_200_000L) // bar 80 — the last bar
        val preview = editorPreviewBlocks(phraseBlocks, candidate, sampleHeadSpan)
        // The first block's chain position is the candidate anchor itself: it survives, clamped
        // into the verified tail; the second block's start (anchor + 16 bars) sits past the end
        // and is dropped — the same visibility rule the stored decode applies.
        assertEquals(1, preview.size)
        assertEquals(7_110_000L, preview[0].startFrame)
        assertEquals(7_200_000L, preview[0].endFrame)
    }

    @Test
    fun `a gap-doc's preview reproduces its stored geometry at the baseline and moves the gap with the anchor`() {
        // Review 2026-11-11 (p): validSpans permits a LEAD-IN GAP — the first boundary sits
        // k·bar past the anchor (here 2 bars). The chain's own start offset is preserved from
        // the BASELINE geometry, so the preview never collapses the gap onto the anchor.
        val gapBlocks = listOf(
            EditorPhraseBlock(180_000L, 1_620_000L, "Up", 16),
            EditorPhraseBlock(1_620_000L, 3_060_000L, "Drop", 16),
        )
        // candidate == baseline: the stored geometry is reproduced EXACTLY (gap included) —
        // the pre-fix behavior (chain starting AT the anchor) shifted every block by -2 bars.
        assertEquals(gapBlocks, editorPreviewBlocks(gapBlocks, sampleHeadSpan, sampleHeadSpan))
        // The whole chain (gap included) moves with the anchor.
        val candidate = EditorGridSpan(90_000L, 22_500L, 7_200_000L)
        val preview = editorPreviewBlocks(gapBlocks, candidate, sampleHeadSpan)
        assertEquals(90_000L + 2L * 90_000L, preview[0].startFrame)
        assertEquals(90_000L + 18L * 90_000L, preview[0].endFrame)
        assertEquals(preview[0].endFrame, preview[1].startFrame)
        assertEquals("Up", preview[0].label)
        assertEquals("Drop", preview[1].label)
    }

    @Test
    fun `the cursor re-derives against the candidate grid`() {
        // A stretched lattice re-snaps the frame to its nearest element.
        val stretched = EditorGridSpan(0L, 22_465L, 7_200_000L)
        val resnapped = editorRecursor(EditorCursor.OnGrid(EditorGridElement(beatIndex = 4L, frame = 90_000L)), stretched)
        assertEquals(4L * 22_465L, (resnapped as EditorCursor.OnGrid).element.frame)
        // A pre-anchor cursor lands on the new lattice when the anchor moves earlier.
        val movedEarlier = EditorGridSpan(48_000L, 22_500L, 7_200_000L)
        val onGrid = editorRecursor(EditorCursor.BeforeGrid(48_000L), movedEarlier) as EditorCursor.OnGrid
        assertEquals(0L, onGrid.element.beatIndex)
        assertNull("a null cursor stays null", editorRecursor(null, sampleHeadSpan))
    }

    // --- Story 8.3: the pure App-root decisions --------------------------------------------------

    @Test
    fun `a close request prompts while dirty and closes silently when clean`() {
        assertEquals(EditorCloseOutcome.PromptUnsaved, editorCloseRequest(hasUnsavedEdits = true))
        assertEquals(EditorCloseOutcome.CloseSilently, editorCloseRequest(hasUnsavedEdits = false))
    }

    // --- Review 2026-11-11 (t): the App-root SAVE outcome decision, pure ------------------------

    /** The dirty edit state the save request was built from (candidate = baseline nudged +1 bar). */
    private val savedEdit = cleanEdit().nudgeBars(1L, sampleHeadSpan.totalFrames)

    @Test
    fun `a dead session handles nothing - no status, no baseline, no close`() {
        val adoption = editorSaveAdoption(
            edit = savedEdit,
            outcome = OwnerDocumentOutcome.Saved,
            sessionUnchanged = false,
            sameEditInstance = true,
        )
        assertEquals(EditorSaveAdoption(nextEdit = null, statusLine = null, closeEditor = false), adoption)
        // The dead-session skip is total: it applies to every outcome shape, not just Saved.
        assertEquals(
            EditorSaveAdoption(null, null, false),
            editorSaveAdoption(savedEdit, OwnerDocumentOutcome.Discarded, false, true),
        )
        assertEquals(
            EditorSaveAdoption(null, null, false),
            editorSaveAdoption(
                savedEdit,
                OwnerDocumentOutcome.Rejected(OwnerDocumentOutcome.Rejected.Reason.INTERVAL_BOUND),
                false,
                false,
            ),
        )
    }

    @Test
    fun `a Saved outcome adopts the candidate as the baseline and closes`() {
        val adoption = editorSaveAdoption(
            edit = savedEdit,
            outcome = OwnerDocumentOutcome.Saved,
            sessionUnchanged = true,
            sameEditInstance = true,
        )
        // The adopted state is the CANDIDATE as the new baseline (dirty clears; provenance clear).
        assertEquals(
            EditorEditState.of(EditorGridSpan(savedEdit.candidateAnchorFrame, savedEdit.candidateIntervalFrames, sampleHeadSpan.totalFrames)),
            adoption.nextEdit,
        )
        assertFalse(adoption.nextEdit!!.dirty)
        assertEquals("Grid calibrated — applies on the track's next load.", adoption.statusLine)
        assertTrue(adoption.closeEditor)
    }

    @Test
    fun `a Saved outcome keeps interim newer edits and asks for a second save`() {
        val adoption = editorSaveAdoption(
            edit = savedEdit,
            outcome = OwnerDocumentOutcome.Saved,
            sessionUnchanged = true,
            sameEditInstance = false,
        )
        assertNull("the newer edit state is kept — never adopted over", adoption.nextEdit)
        assertEquals("Saved — newer edits kept, save again to include them.", adoption.statusLine)
        assertFalse(adoption.closeEditor)
    }

    @Test
    fun `every Rejected reason keeps the edits with its line and never closes`() {
        val lines = mapOf(
            OwnerDocumentOutcome.Rejected.Reason.INTERVAL_BOUND to
                "That interval is outside the two percent stretch bound.",
            OwnerDocumentOutcome.Rejected.Reason.NO_EFFECTIVE_GRID to
                "This track's grid is gone — re-analyze it first.",
            OwnerDocumentOutcome.Rejected.Reason.MALFORMED_REQUEST to
                "That calibration can't be applied — adjust it and save again.",
            // Story 8.5: the reserved placeholder is gone — the grid part speaks the real cue
            // line for the cue-only reason (unreachable from a calibration save, honest if ever
            // surfaced).
            OwnerDocumentOutcome.Rejected.Reason.PRE_ANCHOR to
                "Cue sits before bar 1 — set bar 1 first.",
        )
        for ((reason, line) in lines) {
            val adoption = editorSaveAdoption(
                edit = savedEdit,
                outcome = OwnerDocumentOutcome.Rejected(reason),
                sessionUnchanged = true,
                sameEditInstance = true,
            )
            assertEquals(EditorSaveAdoption(nextEdit = null, statusLine = line, closeEditor = false), adoption)
        }
    }

    @Test
    fun `a Discarded outcome keeps the edits with its retry line and never closes`() {
        val adoption = editorSaveAdoption(
            edit = savedEdit,
            outcome = OwnerDocumentOutcome.Discarded,
            sessionUnchanged = true,
            sameEditInstance = true,
        )
        assertEquals(
            EditorSaveAdoption(nextEdit = null, statusLine = "The track changed while saving — try again.", closeEditor = false),
            adoption,
        )
    }

    @Test
    fun `a thrown grid write surfaces its per-part retry line and keeps the edits`() {
        val adoption = editorSaveAdoption(
            edit = savedEdit,
            outcome = null,
            sessionUnchanged = true,
            sameEditInstance = true,
        )
        assertEquals(
            EditorSaveAdoption(nextEdit = null, statusLine = "Couldn't save the calibration — try again.", closeEditor = false),
            adoption,
        )
    }

    @Test
    fun `a landed grid save preserves the pending cue edit - the cue write is still to come`() {
        val edit = (savedEdit.setCueAt(90_000L, savedEdit.candidateSpan(sampleHeadSpan.totalFrames)) as EditorCueSetResult.Applied).edit
        assertTrue(edit.dirty)
        assertTrue(edit.cueDirty)
        val adoption = editorSaveAdoption(
            edit = edit,
            outcome = OwnerDocumentOutcome.Saved,
            sessionUnchanged = true,
            sameEditInstance = true,
        )
        val next = adoption.nextEdit!!
        assertEquals("the candidate grid is the new baseline", edit.candidateAnchorFrame, next.baselineAnchorFrame)
        assertFalse(next.dirty)
        assertEquals("the pending cue passes through untouched", EditorCueEdit.Set(90_000L), next.pendingCue)
        assertTrue(next.cueDirty)
    }

    // --- Review 2026-11-11 (t): the audition transient grid, pure --------------------------------

    @Test
    fun `the audition transient grid exists only while edits are dirty`() {
        val dirty = cleanEdit().nudgeBars(1L, sampleHeadSpan.totalFrames)
        assertEquals(
            BeatGrid(dirty.candidateAnchorFrame, dirty.candidateIntervalFrames),
            editorTransientGrid(dirty, dirty = true),
        )
        // The DIRTY FLAG is the gate: any call that passes `false` passes no transient, so a
        // clean editor's audition load stays byte-identical through the normal Effective-Grid
        // resolution (App always passes `edit.dirty`, which is false on a clean state).
        assertNull(editorTransientGrid(dirty, dirty = false))
        assertNull(editorTransientGrid(cleanEdit(), dirty = false))
    }

    private fun playingDeck(id: DeckId, trackId: Long?) = DeckState(
        id = id,
        transportState = if (trackId == null) DeckTransportState.STOPPED else DeckTransportState.PLAYING,
        nowPlayingTrackId = trackId,
    )

    @Test
    fun `the audition prefers a free deck, then the holding deck, then Deck 1`() {
        val free1 = DeckState(id = DeckId.DECK_1)
        val free2 = DeckState(id = DeckId.DECK_2)
        val playingOther1 = playingDeck(DeckId.DECK_1, 5L)
        assertEquals(
            "a free deck (DECK_1 first) auditions directly",
            com.ocbpautomixer.app.ui.editor.EditorAuditionPlan.Direct(DeckId.DECK_1),
            editorAuditionPlan(free1, playingOther1, 7L),
        )
        assertEquals(
            "the second free deck is next",
            com.ocbpautomixer.app.ui.editor.EditorAuditionPlan.Direct(DeckId.DECK_2),
            editorAuditionPlan(playingOther1, free2, 7L),
        )
        val holdingStopped2 = DeckState(id = DeckId.DECK_2, nowPlayingTrackId = 7L)
        assertEquals(
            "no free deck - the deck holding the track, not playing",
            com.ocbpautomixer.app.ui.editor.EditorAuditionPlan.Direct(DeckId.DECK_2),
            editorAuditionPlan(playingOther1, holdingStopped2, 7L),
        )
    }

    @Test
    fun `a merely-playing audition target confirms first`() {
        val playingHolder = playingDeck(DeckId.DECK_2, 7L)
        val plan = editorAuditionPlan(playingDeck(DeckId.DECK_1, 5L), playingHolder, 7L)
        assertEquals(
            com.ocbpautomixer.app.ui.editor.EditorAuditionPlan.NeedsConfirm(DeckId.DECK_2, holdsThisTrack = true),
            plan,
        )
        // Neither free nor holding: Deck 1 (playing another track) — the replace-confirm shape.
        val bothPlaying = editorAuditionPlan(playingDeck(DeckId.DECK_1, 5L), playingDeck(DeckId.DECK_2, 9L), 7L)
        assertEquals(
            com.ocbpautomixer.app.ui.editor.EditorAuditionPlan.NeedsConfirm(DeckId.DECK_1, holdsThisTrack = false),
            bothPlaying,
        )
        assertEquals("no decks at all degrades to Deck 1 direct", com.ocbpautomixer.app.ui.editor.EditorAuditionPlan.Direct(DeckId.DECK_1), editorAuditionPlan(null, null, 7L))
    }

    @Test
    fun `the audition confirm copy is accurate about the restart`() {
        assertEquals("Deck 2 will restart at the cursor.", editorAuditionConfirmCopy(DeckId.DECK_2, holdsThisTrack = true))
        assertEquals("Auditioning replaces Deck 1's current track.", editorAuditionConfirmCopy(DeckId.DECK_1, holdsThisTrack = false))
        // Review loop 1 (G3): a chip audition never claims a cursor that was not placed.
        assertEquals(
            "Deck 2 will restart at the selected suggestion.",
            editorAuditionConfirmCopy(DeckId.DECK_2, holdsThisTrack = true, origin = "selected suggestion"),
        )
        assertEquals(
            "Auditioning replaces Deck 1's current track.",
            editorAuditionConfirmCopy(DeckId.DECK_1, holdsThisTrack = false, origin = "selected suggestion"),
        )
    }

    // --- Story 8.4: the persisted Suggest candidates (chips, labels, APPLY) ----------------------

    private fun suggestDoc(steadyStart: Long = 360_000L, vararg bars: SuggestCandidate) =
        SuggestCandidatesDoc(steadyStartFrame = steadyStart, candidates = bars.toList())

    @Test
    fun `suggestions order masses descending with the steady-start chip last`() {
        val bytes = SuggestCandidatesDoc.encode(
            suggestDoc(
                steadyStart = 360_000L,
                SuggestCandidate(barLineFrame = 90_000L, candidateIndex = 1, relativeMass = 0.4f),
                SuggestCandidate(barLineFrame = 450_000L, candidateIndex = 3, relativeMass = 0.9f),
                SuggestCandidate(barLineFrame = 180_000L, candidateIndex = 2, relativeMass = 0.25f),
            ),
        )

        assertEquals(
            listOf(
                EditorSuggestion(450_000L, isSteadyStart = false, relativeMass = 0.9f),
                EditorSuggestion(90_000L, isSteadyStart = false, relativeMass = 0.4f),
                EditorSuggestion(180_000L, isSteadyStart = false, relativeMass = 0.25f),
                EditorSuggestion(360_000L, isSteadyStart = true),
            ),
            editorSuggestions(bytes, sampleHeadSpan.totalFrames),
        )
    }

    @Test
    fun `suggestions fail closed to an empty list - absent corrupt stale and zero-span`() {
        assertTrue(editorSuggestions(null, sampleHeadSpan.totalFrames).isEmpty())
        assertTrue(editorSuggestions(listOf<Byte>(1, 2, 3), sampleHeadSpan.totalFrames).isEmpty())
        val stale = """{"steadyStartFrame":0,"candidates":[],"derivationFingerprint":"beat-grid/superseded"}"""
            .encodeToByteArray().toList()
        assertTrue(editorSuggestions(stale, sampleHeadSpan.totalFrames).isEmpty())
        assertTrue(editorSuggestions(SuggestCandidatesDoc.encode(suggestDoc(0L, SuggestCandidate(barLineFrame = 90_000L, candidateIndex = 1, relativeMass = 0.5f))), 0L).isEmpty())
    }

    @Test
    fun `a capture that gated nothing still offers its steady-start chip alone (owner resolution)`() {
        // CAPTURE-EMPTY (FR-6, owner ruling 2026-11-13): the steady-start line is part of the
        // candidate set unconditionally — the one suggestion the establishment rule never re-picks.
        val suggestions = editorSuggestions(SuggestCandidatesDoc.encode(suggestDoc(steadyStart = 360_000L)), sampleHeadSpan.totalFrames)
        assertEquals(listOf(EditorSuggestion(360_000L, isSteadyStart = true)), suggestions)
        // An out-of-span steady start on an empty document still contributes nothing.
        assertTrue(editorSuggestions(SuggestCandidatesDoc.encode(suggestDoc(steadyStart = 7_200_000L)), sampleHeadSpan.totalFrames).isEmpty())
    }

    @Test
    fun `suggestions drop candidates and steady starts outside the verified span`() {
        val bytes = SuggestCandidatesDoc.encode(
            suggestDoc(
                steadyStart = 7_200_000L, // at the verified end — no chip anchors there
                SuggestCandidate(barLineFrame = 90_000L, candidateIndex = 1, relativeMass = 0.5f),
                SuggestCandidate(barLineFrame = 9_000_000L, candidateIndex = 2, relativeMass = 0.9f),
            ),
        )

        assertEquals(
            listOf(EditorSuggestion(90_000L, isSteadyStart = false, relativeMass = 0.5f)),
            editorSuggestions(bytes, sampleHeadSpan.totalFrames),
        )
    }

    @Test
    fun `snapshot carries the decoded suggestions and an absent doc leaves them empty`() {
        val doc = suggestDoc(steadyStart = 360_000L, SuggestCandidate(barLineFrame = 90_000L, candidateIndex = 1, relativeMass = 0.4f))
        val withDoc = buildEditorSnapshot(7L, "T", fullAnalysis(suggestDoc = SuggestCandidatesDoc.encode(doc)))!!
        assertEquals(editorSuggestions(SuggestCandidatesDoc.encode(doc), 7_200_000L), withDoc.suggestions)
        assertTrue("no document — the strip disables", buildEditorSnapshot(7L, "T", fullAnalysis())!!.suggestions.isEmpty())
    }

    @Test
    fun `chip labels read BAR n dot mass on the grid and the readout's before-bar-1 vocabulary off it`() {
        assertEquals("BAR 5 \u00B7 74%", editorSuggestionLabel(EditorSuggestion(360_000L, isSteadyStart = false, relativeMass = 0.743f), sampleHeadSpan))
        assertEquals(
            "0:01.8 \u00B7 before bar 1 \u00B7 40%",
            editorSuggestionLabel(EditorSuggestion(90_000L, isSteadyStart = false, relativeMass = 0.4f), anchoredSpan),
        )
    }

    @Test
    fun `the steady-start chip carries no mass figure - time only when it sits before the anchor`() {
        assertEquals("STEADY START", editorSuggestionLabel(EditorSuggestion(360_000L, isSteadyStart = true), sampleHeadSpan))
        assertEquals("STEADY START \u00B7 0:01.8", editorSuggestionLabel(EditorSuggestion(90_000L, isSteadyStart = true), anchoredSpan))
    }

    @Test
    fun `relative mass renders as a whole percent clamped into 0-100`() {
        assertEquals(74, editorRelativeMassPercent(0.743f))
        assertEquals("review loop 2 (BH2-10): a sub-peak bar never claims the peak's 100%", 99, editorRelativeMassPercent(0.999f))
        assertEquals(100, editorRelativeMassPercent(1f))
        assertEquals(0, editorRelativeMassPercent(0f))
        assertEquals(0, editorRelativeMassPercent(null))
    }

    @Test
    fun `chip TalkBack readings carry position mass and the selected state`() {
        assertEquals(
            "Suggestion, bar 5, 74 percent mass",
            editorSuggestionDescription(EditorSuggestion(360_000L, isSteadyStart = false, relativeMass = 0.743f), sampleHeadSpan, selected = false),
        )
        assertEquals(
            "Suggestion, 0:01.8 before bar 1, 40 percent mass, selected",
            editorSuggestionDescription(EditorSuggestion(90_000L, isSteadyStart = false, relativeMass = 0.4f), anchoredSpan, selected = true),
        )
        assertEquals(
            "Suggestion, steady start",
            editorSuggestionDescription(EditorSuggestion(360_000L, isSteadyStart = true), sampleHeadSpan, selected = false),
        )
        assertEquals(
            "Suggestion, steady start at 0:01.8, before bar 1, selected",
            editorSuggestionDescription(EditorSuggestion(90_000L, isSteadyStart = true), anchoredSpan, selected = true),
        )
    }

    @Test
    fun `applySuggestedAnchor moves only the anchor as one bar-index nudge`() {
        val moved = cleanEdit().applySuggestedAnchor(180_000L, sampleHeadSpan.totalFrames)
        assertEquals(180_000L, moved.candidateAnchorFrame)
        assertEquals(listOf(OwnerCalibrationPrimitive.BAR_INDEX_NUDGE), moved.primitivesApplied)
        assertTrue(moved.dirty)
        // APPLY reuses the existing primitive — the identical edit state +2 bars produces
        // (never a new OwnerCalibrationPrimitive value an older build would fail-closed on).
        assertEquals(cleanEdit().nudgeBars(2L, sampleHeadSpan.totalFrames), moved)
    }

    @Test
    fun `applySuggestedAnchor refuses out-of-track frames and no-ops at the current anchor`() {
        val edit = cleanEdit()
        assertEquals(edit, edit.applySuggestedAnchor(-1L, sampleHeadSpan.totalFrames))
        assertEquals(edit, edit.applySuggestedAnchor(sampleHeadSpan.totalFrames, sampleHeadSpan.totalFrames))
        assertFalse(edit.dirty)
        assertEquals("the anchor's own position is no move at all", edit, edit.applySuggestedAnchor(0L, sampleHeadSpan.totalFrames))
    }

    // --- Story 8.5: the cue snapshot decode (presence-gated, fail-closed) ------------------------

    /** A saved cue document on the fixture lattice (exact frame + the bar-5 snapped reading). */
    private fun cueDocBytes(exactFrame: Long, snappedBarFrame: Long? = 360_000L, barIndex: Long? = 5L) =
        OwnerCueDoc.encode(
            OwnerCueDoc(
                exactFrame = exactFrame,
                snappedBarFrame = snappedBarFrame,
                barIndex = barIndex,
            ),
        )

    @Test
    fun `snapshot carries the saved cue's exact frame as the cue baseline`() {
        val snapshot = buildEditorSnapshot(7L, "T", fullAnalysis(cueDoc = cueDocBytes(360_000L)))!!
        assertEquals(360_000L, snapshot.cueFrame)
        assertTrue("the cue is an owner doc — the badge reads OWNER SET", snapshot.ownerSet)
        assertFalse("no calibration — the badge's grid half stays off", snapshot.ownerGridSet)
    }

    @Test
    fun `a degenerate pre-anchor cue doc still carries its exact frame`() {
        // The writer's degenerate re-snap keeps the doc with a null reading (an honest
        // "before bar 1") — the editor still knows the exact frame (and shows the bare CUE flag).
        val snapshot = buildEditorSnapshot(7L, "T", fullAnalysis(cueDoc = cueDocBytes(48_000L, snappedBarFrame = null, barIndex = null)))!!
        assertEquals(48_000L, snapshot.cueFrame)
        assertTrue(snapshot.ownerSet)
    }

    @Test
    fun `a corrupt or out-of-span cue doc decodes fail-closed to absent`() {
        assertNull("corrupt bytes", buildEditorSnapshot(7L, "T", fullAnalysis(cueDoc = listOf<Byte>(1, 2, 3)))!!.cueFrame)
        assertNull("at the verified end — out of span", buildEditorSnapshot(7L, "T", fullAnalysis(cueDoc = cueDocBytes(7_200_000L)))!!.cueFrame)
        assertNull("past the verified end", buildEditorSnapshot(7L, "T", fullAnalysis(cueDoc = cueDocBytes(9_000_000L)))!!.cueFrame)
        // Review round 3: a NEGATIVE exact frame (valid reading fields) is out-of-span "before 0"
        // — the decode's own `exactFrame >= 0` invariant rejects it first, the span gate would
        // too; either way the editor sees absent.
        assertNull(
            "negative exact frame",
            buildEditorSnapshot(7L, "T", fullAnalysis(cueDoc = cueDocBytes(-1L)))!!.cueFrame,
        )
        val negative = buildEditorSnapshot(7L, "T", fullAnalysis(cueDoc = cueDocBytes(-1L)))!!
        assertFalse("the badge halves stay off", negative.ownerSet)
        assertFalse(negative.ownerGridSet)
        // An out-of-span cue is absent to the editor in EVERY respect — a cue-only row reads ENGINE.
        val absent = buildEditorSnapshot(7L, "T", fullAnalysis(cueDoc = cueDocBytes(7_200_000L)))!!
        assertFalse(absent.ownerSet)
        assertFalse(absent.ownerGridSet)
    }

    @Test
    fun `ownerSet reads owner-docs-present across the grid and cue halves`() {
        val neither = buildEditorSnapshot(7L, "T", fullAnalysis())!!
        assertFalse(neither.ownerSet)
        assertFalse(neither.ownerGridSet)
        assertNull(neither.cueFrame)
        val cueOnly = buildEditorSnapshot(7L, "T", fullAnalysis(cueDoc = cueDocBytes(360_000L)))!!
        assertTrue(cueOnly.ownerSet)
        assertFalse(cueOnly.ownerGridSet)
        val gridOnly = buildEditorSnapshot(
            7L,
            "T",
            fullAnalysis(ownerDoc = OwnerGridCalibrationDoc.encode(OwnerGridCalibrationDoc(anchorFrame = 90_000L, intervalFrames = 22_500L))),
        )!!
        assertTrue(gridOnly.ownerSet)
        assertTrue(gridOnly.ownerGridSet)
        assertNull(gridOnly.cueFrame)
        val both = buildEditorSnapshot(
            7L,
            "T",
            fullAnalysis(
                ownerDoc = OwnerGridCalibrationDoc.encode(OwnerGridCalibrationDoc(anchorFrame = 90_000L, intervalFrames = 22_500L)),
                cueDoc = cueDocBytes(360_000L),
            ),
        )!!
        assertTrue(both.ownerSet)
        assertTrue(both.ownerGridSet)
        assertEquals(360_000L, both.cueFrame)
    }

    // --- Story 8.5: the cue edit state (SET / CLEAR / revert / grid-edit coexistence) -------------

    @Test
    fun `setCueAt creates the pending cue whose reading is the containing bar`() {
        val applied = cleanEdit().setCueAt(360_500L, sampleHeadSpan) as EditorCueSetResult.Applied
        assertEquals("360_500 sits in bar 5 (containing line 360_000)", 5L, applied.barNumber)
        assertEquals(EditorCueEdit.Set(360_500L), applied.edit.pendingCue)
        assertEquals("the EXACT frame is retained, never snapped", 360_500L, applied.edit.effectiveCueFrame)
        assertTrue(applied.edit.cueDirty)
        assertTrue(applied.edit.hasUnsavedEdits)
        assertFalse("the grid is untouched — dirty stays grid-only", applied.edit.dirty)
    }

    @Test
    fun `setCueAt refuses a frame before candidate bar 1 and creates no cue`() {
        val edit = cleanEdit(anchoredSpan)
        assertEquals(EditorCueSetResult.PreAnchor, edit.setCueAt(48_000L, anchoredSpan))
        assertNull(edit.pendingCue)
        assertFalse(edit.cueDirty)
        assertFalse(edit.hasUnsavedEdits)
    }

    @Test
    fun `a second SET CUE replaces the pending cue - one per track`() {
        val first = cleanEdit().setCueAt(90_000L, sampleHeadSpan) as EditorCueSetResult.Applied
        val second = first.edit.setCueAt(180_000L, sampleHeadSpan) as EditorCueSetResult.Applied
        assertEquals(EditorCueEdit.Set(180_000L), second.edit.pendingCue)
        assertEquals(3L, second.barNumber)
        assertTrue("the newer pending cue replaced the first (nothing accumulated)", first.edit != second.edit)
    }

    @Test
    fun `a re-set at the pending exact frame is an honest no-op`() {
        val once = (cleanEdit().setCueAt(90_000L, sampleHeadSpan) as EditorCueSetResult.Applied).edit
        val twice = (once.setCueAt(90_000L, sampleHeadSpan) as EditorCueSetResult.Applied).edit
        assertEquals("the caller claims nothing — the state did not change", once, twice)
    }

    @Test
    fun `clearedCue removes a cue and is a no-op when none exists`() {
        val withCue = EditorEditState.of(sampleHeadSpan, cueFrame = 360_000L)
        val cleared = withCue.clearedCue()!!
        assertEquals(EditorCueEdit.Cleared, cleared.pendingCue)
        assertNull(cleared.effectiveCueFrame)
        assertTrue(cleared.cueDirty)
        assertFalse("the grid is untouched", cleared.dirty)
        assertNull("already cleared — no further edit", cleared.clearedCue())
        assertNull("no cue at all — nothing to clear (the disabled button's no-op)", cleanEdit().clearedCue())
    }

    @Test
    fun `cueDirty is false when the pending set matches the saved baseline`() {
        val edit = EditorEditState.of(sampleHeadSpan, cueFrame = 90_000L)
        val reset = (edit.setCueAt(90_000L, sampleHeadSpan) as EditorCueSetResult.Applied).edit
        assertEquals(90_000L, reset.effectiveCueFrame)
        assertFalse("the effective cue equals the saved baseline — nothing unsaved", reset.cueDirty)
        assertFalse(reset.hasUnsavedEdits)
    }

    @Test
    fun `revert restores the cue baseline together with the grid`() {
        val edit = EditorEditState.of(sampleHeadSpan, cueFrame = 360_000L).nudgeBars(1L, sampleHeadSpan.totalFrames)
        val withCue = (edit.setCueAt(90_000L, edit.candidateSpan(sampleHeadSpan.totalFrames)) as EditorCueSetResult.Applied).edit
        assertTrue(withCue.hasUnsavedEdits)
        val reverted = withCue.reverted()
        assertEquals(EditorEditState.of(sampleHeadSpan, cueFrame = 360_000L), reverted)
        assertEquals("the saved cue speaks again", 360_000L, reverted.effectiveCueFrame)
        assertFalse(reverted.cueDirty)
        assertFalse(reverted.dirty)
    }

    @Test
    fun `grid edits keep the pending cue - the exact frame never moves`() {
        val withCue = (cleanEdit().setCueAt(360_500L, sampleHeadSpan) as EditorCueSetResult.Applied).edit
        val nudged = withCue.nudgeBars(1L, sampleHeadSpan.totalFrames)
        assertEquals(EditorCueEdit.Set(360_500L), nudged.pendingCue)
        assertEquals(360_500L, nudged.effectiveCueFrame)
        assertTrue(nudged.dirty)
        assertTrue(nudged.cueDirty)
    }

    @Test
    fun `a cue-only edit sends no audition transient - the grid-only rule holds`() {
        val cueOnly = (cleanEdit().setCueAt(90_000L, sampleHeadSpan) as EditorCueSetResult.Applied).edit
        assertTrue(cueOnly.cueDirty)
        assertFalse(cueOnly.dirty)
        assertNull("audition byte-identical: no transient rides a cue-only edit", editorTransientGrid(cueOnly, dirty = cueOnly.dirty))
    }

    // --- Story 8.5: the cue marker's render data (the live-lattice reading) -----------------------

    @Test
    fun `the cue marker derives the containing bar line on the live lattice`() {
        val marker = editorCueMarker(360_500L, sampleHeadSpan)
        assertEquals(360_000L, marker.frame)
        assertEquals(5L, marker.barNumber)
        assertEquals("the exact frame is carried untouched", 360_500L, marker.exactFrame)
    }

    @Test
    fun `the cue marker re-derives with the lattice while the exact frame stays`() {
        // The candidate anchor moves half a bar earlier: the same exact frame now sits in bar 4
        // (containing line 318_000) — the displayed reading follows the lattice, the frame never
        // moves (the frozen rule 8.2's reSnappedCueBytes applies to the stored doc).
        val moved = sampleHeadSpan.copy(anchorFrame = 48_000L)
        val marker = editorCueMarker(360_500L, moved)
        assertEquals(318_000L, marker.frame)
        assertEquals(4L, marker.barNumber)
        assertEquals(360_500L, marker.exactFrame)
    }

    @Test
    fun `a pre-anchor cue marker holds the exact frame with no bar reading`() {
        val marker = editorCueMarker(48_000L, anchoredSpan)
        assertEquals(48_000L, marker.frame)
        assertNull(marker.barNumber)
        assertEquals("CUE", editorCueFlagLabel(marker))
        assertEquals("cue marker before bar 1, owner set", editorCueMarkerDescription(marker))
    }

    @Test
    fun `the cue flag status and description carry the bar reading`() {
        val marker = editorCueMarker(360_500L, sampleHeadSpan)
        assertEquals("CUE \u00B7 BAR 5", editorCueFlagLabel(marker))
        assertEquals("cue marker at bar 5, owner set", editorCueMarkerDescription(marker))
        assertEquals("Cue set at bar 5.", editorCueSetStatus(5L))
    }

    // --- Story 8.5: the cue-side adoption + the two-part composition (the adoption matrix) --------

    /** A grid-dirty edit carrying a pending cue — the two-part save's captured state. */
    private val gridAndCueEdit: EditorEditState
        get() {
            val nudged = cleanEdit().nudgeBars(1L, sampleHeadSpan.totalFrames)
            return (nudged.setCueAt(90_000L, nudged.candidateSpan(sampleHeadSpan.totalFrames)) as EditorCueSetResult.Applied).edit
        }

    /** A grid-CLEAN edit carrying a pending cue — the cue-only save's captured state. */
    private val cueOnlyEdit: EditorEditState
        get() = (cleanEdit().setCueAt(90_000L, sampleHeadSpan) as EditorCueSetResult.Applied).edit

    @Test
    fun `a dead session handles nothing for the cue write`() {
        assertEquals(
            EditorSaveAdoption(null, null, false),
            editorCueSaveAdoption(cueOnlyEdit, OwnerDocumentOutcome.Saved, sessionUnchanged = false, sameEditInstance = true),
        )
    }

    @Test
    fun `a landed cue save adopts the effective cue as the saved baseline and closes`() {
        val adoption = editorCueSaveAdoption(cueOnlyEdit, OwnerDocumentOutcome.Saved, sessionUnchanged = true, sameEditInstance = true)
        val next = adoption.nextEdit!!
        assertEquals(90_000L, next.baselineCueFrame)
        assertNull(next.pendingCue)
        assertFalse(next.cueDirty)
        assertFalse("the grid part stays as it was (clean)", next.dirty)
        assertEquals("Cue saved — applies on the track's next load.", adoption.statusLine)
        assertTrue(adoption.closeEditor)
    }

    @Test
    fun `a landed cue clear adopts the absent baseline`() {
        val cleared = EditorEditState.of(sampleHeadSpan, cueFrame = 360_000L).clearedCue()!!
        val adoption = editorCueSaveAdoption(cleared, OwnerDocumentOutcome.Saved, sessionUnchanged = true, sameEditInstance = true)
        val next = adoption.nextEdit!!
        assertNull(next.baselineCueFrame)
        assertNull(next.pendingCue)
        assertFalse(next.cueDirty)
        assertTrue(adoption.closeEditor)
    }

    @Test
    fun `a landed cue save keeps newer cue edits and asks for a second save`() {
        val adoption = editorCueSaveAdoption(cueOnlyEdit, OwnerDocumentOutcome.Saved, sessionUnchanged = true, sameEditInstance = false)
        assertNull(adoption.nextEdit)
        assertEquals("Saved — newer edits kept, save again to include them.", adoption.statusLine)
        assertFalse(adoption.closeEditor)
    }

    @Test
    fun `every cue rejection and a thrown write keep the cue edit with its line`() {
        val lines = mapOf<OwnerDocumentOutcome?, String>(
            null to "Couldn't save the cue — try again.",
            OwnerDocumentOutcome.Discarded to "The track changed while saving — try again.",
            OwnerDocumentOutcome.Rejected(OwnerDocumentOutcome.Rejected.Reason.PRE_ANCHOR) to
                "Cue sits before bar 1 — set bar 1 first.",
            OwnerDocumentOutcome.Rejected(OwnerDocumentOutcome.Rejected.Reason.NO_EFFECTIVE_GRID) to
                "This track's grid is gone — re-analyze it first.",
        )
        for ((outcome, line) in lines) {
            val adoption = editorCueSaveAdoption(cueOnlyEdit, outcome, sessionUnchanged = true, sameEditInstance = true)
            assertEquals("outcome $outcome retains the cue edit", EditorSaveAdoption(nextEdit = null, statusLine = line, closeEditor = false), adoption)
        }
    }

    @Test
    fun `cue-only save lands - the cue line closes and the cue baseline adopts`() {
        val composed = editorComposeSaveOutcome(
            edit = cueOnlyEdit,
            sessionUnchanged = true,
            sameEditInstance = true,
            gridRan = false,
            gridOutcome = null,
            cueRan = true,
            cueOutcome = OwnerDocumentOutcome.Saved,
        )
        val next = composed.nextEdit!!
        assertEquals(90_000L, next.baselineCueFrame)
        assertNull(next.pendingCue)
        assertFalse(next.hasUnsavedEdits)
        assertEquals("Cue saved — applies on the track's next load.", composed.statusLine)
        assertTrue(composed.closeEditor)
        assertFalse(composed.gridLanded)
        assertTrue(composed.cueLanded)
    }

    @Test
    fun `cue-only rejection keeps the editor open with its line`() {
        val composed = editorComposeSaveOutcome(
            edit = cueOnlyEdit,
            sessionUnchanged = true,
            sameEditInstance = true,
            gridRan = false,
            gridOutcome = null,
            cueRan = true,
            cueOutcome = OwnerDocumentOutcome.Rejected(OwnerDocumentOutcome.Rejected.Reason.PRE_ANCHOR),
        )
        assertNull(composed.nextEdit)
        assertEquals("Cue sits before bar 1 — set bar 1 first.", composed.statusLine)
        assertFalse(composed.closeEditor)
        assertFalse(composed.cueLanded)
    }

    @Test
    fun `grid-only save lands - the 8-3 path through the composition`() {
        val gridEdit = cleanEdit().nudgeBars(1L, sampleHeadSpan.totalFrames)
        val composed = editorComposeSaveOutcome(
            edit = gridEdit,
            sessionUnchanged = true,
            sameEditInstance = true,
            gridRan = true,
            gridOutcome = OwnerDocumentOutcome.Saved,
            cueRan = false,
            cueOutcome = null,
        )
        val next = composed.nextEdit!!
        assertEquals(gridEdit.candidateAnchorFrame, next.baselineAnchorFrame)
        assertNull(next.baselineCueFrame)
        assertFalse(next.hasUnsavedEdits)
        assertEquals("Grid calibrated — applies on the track's next load.", composed.statusLine)
        assertTrue(composed.closeEditor)
    }

    @Test
    fun `both parts land - the combined line closes and both baselines adopt`() {
        val composed = editorComposeSaveOutcome(
            edit = gridAndCueEdit,
            sessionUnchanged = true,
            sameEditInstance = true,
            gridRan = true,
            gridOutcome = OwnerDocumentOutcome.Saved,
            cueRan = true,
            cueOutcome = OwnerDocumentOutcome.Saved,
        )
        val next = composed.nextEdit!!
        assertEquals("the candidate grid is the baseline", gridAndCueEdit.candidateAnchorFrame, next.baselineAnchorFrame)
        assertEquals("the pending cue is the saved baseline", 90_000L, next.baselineCueFrame)
        assertNull(next.pendingCue)
        assertFalse(next.hasUnsavedEdits)
        assertEquals("Grid and cue saved — applies on the track's next load.", composed.statusLine)
        assertTrue(composed.closeEditor)
        assertTrue(composed.gridLanded && composed.cueLanded)
    }

    @Test
    fun `grid lands but the cue fails - the cue line shows and the grid baseline still adopts`() {
        val composed = editorComposeSaveOutcome(
            edit = gridAndCueEdit,
            sessionUnchanged = true,
            sameEditInstance = true,
            gridRan = true,
            gridOutcome = OwnerDocumentOutcome.Saved,
            cueRan = true,
            cueOutcome = OwnerDocumentOutcome.Discarded,
        )
        val next = composed.nextEdit!!
        assertEquals("a landed grid adopts its baseline even when the cue part failed", gridAndCueEdit.candidateAnchorFrame, next.baselineAnchorFrame)
        assertEquals("the cue edit is retained", EditorCueEdit.Set(90_000L), next.pendingCue)
        assertFalse("the landed grid part's dirty cleared", next.dirty)
        assertTrue("the retained cue edit stays dirty", next.cueDirty)
        assertTrue(next.hasUnsavedEdits)
        assertEquals("The track changed while saving — try again.", composed.statusLine)
        assertFalse(composed.closeEditor)
        assertTrue(composed.gridLanded)
        assertFalse(composed.cueLanded)
    }

    @Test
    fun `grid fails but the cue lands - the grid line wins and the cue baseline still adopts`() {
        val composed = editorComposeSaveOutcome(
            edit = gridAndCueEdit,
            sessionUnchanged = true,
            sameEditInstance = true,
            gridRan = true,
            gridOutcome = OwnerDocumentOutcome.Rejected(OwnerDocumentOutcome.Rejected.Reason.INTERVAL_BOUND),
            cueRan = true,
            cueOutcome = OwnerDocumentOutcome.Saved,
        )
        val next = composed.nextEdit!!
        assertEquals("the grid edit is retained — the grid write never landed", gridAndCueEdit.candidateAnchorFrame, next.candidateAnchorFrame)
        assertEquals("the grid baseline is unchanged", 0L, next.baselineAnchorFrame)
        assertEquals("a landed cue adopts its baseline even when the grid part failed", 90_000L, next.baselineCueFrame)
        assertNull(next.pendingCue)
        assertTrue("the grid stays dirty", next.dirty)
        assertFalse(next.cueDirty)
        assertEquals("the grid part's line wins on its failure", "That interval is outside the two percent stretch bound.", composed.statusLine)
        assertFalse(composed.closeEditor)
        assertFalse(composed.gridLanded)
        assertTrue(composed.cueLanded)
    }

    @Test
    fun `a thrown grid write still lets the cue write land with the grid line winning`() {
        val composed = editorComposeSaveOutcome(
            edit = gridAndCueEdit,
            sessionUnchanged = true,
            sameEditInstance = true,
            gridRan = true,
            gridOutcome = null,
            cueRan = true,
            cueOutcome = OwnerDocumentOutcome.Saved,
        )
        assertEquals("Couldn't save the calibration — try again.", composed.statusLine)
        val next = composed.nextEdit!!
        assertEquals("the landed cue still adopts its baseline", 90_000L, next.baselineCueFrame)
        assertTrue(next.dirty)
        assertFalse(composed.closeEditor)
        assertFalse(composed.gridLanded)
        assertTrue(composed.cueLanded)
    }

    @Test
    fun `newer edits keep everything - the newer-edits line with no adoption but the badge counts`() {
        val composed = editorComposeSaveOutcome(
            edit = gridAndCueEdit,
            sessionUnchanged = true,
            sameEditInstance = false,
            gridRan = true,
            gridOutcome = OwnerDocumentOutcome.Saved,
            cueRan = false,
            cueOutcome = null,
        )
        assertNull(composed.nextEdit)
        assertEquals("Saved — newer edits kept, save again to include them.", composed.statusLine)
        assertFalse(composed.closeEditor)
        assertTrue("the landed write counts for the badge even when the adoption was suppressed", composed.gridLanded)
        assertFalse(composed.cueLanded)
    }

    @Test
    fun `a replaced instance with the grid landed and the cue failed keeps the cue line`() {
        // The pure contract: a ran-and-FAILED part has nothing landed from it, so its own line
        // wins over the newer-edits line even inside the replaced-instance branch — and no
        // landed write ever adopts over the replaced instance (nextEdit stays null either way).
        val composed = editorComposeSaveOutcome(
            edit = gridAndCueEdit,
            sessionUnchanged = true,
            sameEditInstance = false,
            gridRan = true,
            gridOutcome = OwnerDocumentOutcome.Saved,
            cueRan = true,
            cueOutcome = OwnerDocumentOutcome.Discarded,
        )
        assertNull(composed.nextEdit)
        assertEquals("The track changed while saving — try again.", composed.statusLine)
        assertFalse(composed.closeEditor)
        assertTrue(composed.gridLanded)
        assertFalse(composed.cueLanded)
    }

    @Test
    fun `a replaced instance with the grid failed and the cue landed keeps the grid line`() {
        // The mirror: the failed GRID part's line wins (the compose's line priority) while the
        // landed cue still counts for the badge — never a misleading "newer edits kept".
        val composed = editorComposeSaveOutcome(
            edit = gridAndCueEdit,
            sessionUnchanged = true,
            sameEditInstance = false,
            gridRan = true,
            gridOutcome = OwnerDocumentOutcome.Rejected(OwnerDocumentOutcome.Rejected.Reason.INTERVAL_BOUND),
            cueRan = true,
            cueOutcome = OwnerDocumentOutcome.Saved,
        )
        assertNull(composed.nextEdit)
        assertEquals("That interval is outside the two percent stretch bound.", composed.statusLine)
        assertFalse(composed.closeEditor)
        assertFalse(composed.gridLanded)
        assertTrue(composed.cueLanded)
    }

    @Test
    fun `a dead session handles nothing across both parts`() {
        assertEquals(
            EditorSaveComposition(null, null, false, gridLanded = false, cueLanded = false),
            editorComposeSaveOutcome(
                edit = gridAndCueEdit,
                sessionUnchanged = false,
                sameEditInstance = true,
                gridRan = true,
                gridOutcome = OwnerDocumentOutcome.Saved,
                cueRan = true,
                cueOutcome = OwnerDocumentOutcome.Saved,
            ),
        )
    }

    // ---- Story 8.7 (AC-2/AC-5/AC-6): the real CAP-1 fixtures through the editor transforms. ----

    @Test
    fun `Story 8_7 - the 231 which-bar signature moves bar 1 onto the committed bar plus 13 as one bar-index nudge`() {
        val span = EditorGridSpan(1_253_280L, 16_446L, 5_000_000L)
        val edit = EditorEditState.of(span)
        // 13 bars = 52 beats in from the committed anchor: 1_253_280 + 52·16_446 = 2_108_472.
        // (The story's `beatIndex = 53` was a hand-slip — 53 is a beat tick, not a bar line.)
        val moved = edit.setAnchorToBarLine(EditorGridElement(beatIndex = 52, frame = 2_108_472L))
        assertEquals(2_108_472L, moved.candidateAnchorFrame)
        assertEquals("a which-bar nudge keeps the interval", 16_446L, moved.candidateIntervalFrames)
        assertEquals(listOf(OwnerCalibrationPrimitive.BAR_INDEX_NUDGE), moved.primitivesApplied)
        assertTrue(moved.dirty)
    }

    @Test
    fun `Story 8_7 - the 126 meter-fit-phase signature lands bar 1 on the committed bar line minus one beat as a nudge plus a rotate`() {
        val span = EditorGridSpan(1_186_560L, 16_445L, 5_000_000L)
        val edit = EditorEditState.of(span)
            .setAnchorToBarLine(EditorGridElement(beatIndex = 208, frame = 2_107_480L))
            // −1 BEAT = −2 half-beats: the owner truth is 2_091_035.
            .rotateHalfBeats(-2, 5_000_000L)
        assertEquals(2_091_035L, edit.candidateAnchorFrame)
        assertEquals(
            listOf(OwnerCalibrationPrimitive.BAR_INDEX_NUDGE, OwnerCalibrationPrimitive.BEAT_PHASE_ROTATE),
            edit.primitivesApplied,
        )
        assertTrue(edit.dirty)
    }

    @Test
    fun `Story 8_7 - the 65 interval accepts stretch presses inside two percent and refuses the first press beyond it`() {
        val span = EditorGridSpan(962_400L, 16_540L, 5_000_000L)
        val baseline = EditorEditState.of(span)
        var edit = baseline
        var accepted = 0
        // Press +0.1 BPM steps until the transform stops changing (the bound's refusal is a no-op).
        while (true) {
            val next = edit.stretchInterval(1)
            if (next == edit) break
            edit = next
            accepted++
            assertTrue(
                "every accepted candidate must satisfy the AD-29 ±2% bound",
                com.ocbpautomixer.app.ui.editor.editorWithinMicroStretchBound(edit.candidateIntervalFrames, 16_540L),
            )
        }
        // 2% of 16_540 is exactly 330 frames: the last accepted interval is at most 330 away.
        assertTrue(kotlin.math.abs(edit.candidateIntervalFrames - 16_540L) <= 330L)
        // The first refused press would have been the next tenth-BPM interval — more than 330 away
        // (hand check: 35 presses accepted at 16_214; the 36th would round to 16_205, Δ335).
        assertEquals("the 65 interval admits 35 tenth-BPM presses before the bound", 35, accepted)
        assertEquals(16_214L, edit.candidateIntervalFrames)
        val nextBpm = 2_880_000.0 / 16_540.0 + (accepted + 1) / 10.0
        val nextInterval = kotlin.math.round(nextBpm.let { 2_880_000.0 / it }).toLong()
        assertTrue("the next press is genuinely outside the bound", kotlin.math.abs(nextInterval - 16_540L) > 330L)
        // REVERT restores the saved interval.
        assertEquals(16_540L, edit.reverted().candidateIntervalFrames)
    }

    @Test
    fun `Story 8_7 - the 100 steady-start suggestion applies as the bar-0 anchor and nothing else`() {
        val span = EditorGridSpan(598_080L, 16_540L, 5_000_000L)
        val edit = EditorEditState.of(span).applySuggestedAnchor(531_840L, 5_000_000L)
        assertEquals(531_840L, edit.candidateAnchorFrame)
        assertEquals(16_540L, edit.candidateIntervalFrames)
        assertEquals(listOf(OwnerCalibrationPrimitive.BAR_INDEX_NUDGE), edit.primitivesApplied)
        assertTrue(edit.dirty)
    }

    @Test
    fun `Story 8_7 - a calibration on the 126 fixture leaves the audition transient grid-only and the merely-playing confirm unchanged`() {
        val span = EditorGridSpan(1_186_560L, 16_445L, 5_000_000L)
        val clean = EditorEditState.of(span)
        assertNull("a clean editor sends no transient", editorTransientGrid(clean, clean.dirty))

        val edited = clean
            .setAnchorToBarLine(EditorGridElement(beatIndex = 208, frame = 2_107_480L))
            .rotateHalfBeats(-2, 5_000_000L)
        assertEquals(
            "the UNSAVED in-editor grid rides the load as the one-generation transient (AD-29)",
            BeatGrid(2_091_035L, 16_445L),
            editorTransientGrid(edited, edited.dirty),
        )

        // Two merely-playing decks: the audition plan still asks before restarting (UX-DR33,
        // unchanged by 8.7 — only an ARMED cycle gets the re-arm treatment).
        val plan = editorAuditionPlan(
            playingDeck(DeckId.DECK_1, trackId = 11L),
            playingDeck(DeckId.DECK_2, trackId = 12L),
            trackId = 13L,
        )
        assertTrue(plan is com.ocbpautomixer.app.ui.editor.EditorAuditionPlan.NeedsConfirm)
    }
}
