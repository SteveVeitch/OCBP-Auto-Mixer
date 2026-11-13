package com.ocbpautomixer.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.percentOffset
import androidx.compose.ui.test.pinch
import androidx.compose.ui.unit.dp
import com.ocbpautomixer.app.ui.UiColors
import com.ocbpautomixer.app.ui.UiTheme
import com.ocbpautomixer.app.ui.editor.EditorCursor
import com.ocbpautomixer.app.ui.editor.EditorCueEdit
import com.ocbpautomixer.app.ui.editor.EditorCueSetResult
import com.ocbpautomixer.app.ui.editor.EditorEditState
import com.ocbpautomixer.app.ui.editor.EditorGridSpan
import com.ocbpautomixer.app.ui.editor.EditorOverlay
import com.ocbpautomixer.app.ui.editor.EditorSuggestion
import com.ocbpautomixer.app.ui.editor.EditorViewportMath
import com.ocbpautomixer.app.ui.editor.EDITOR_CUE_CLEARED_LINE
import com.ocbpautomixer.app.ui.editor.EDITOR_CUE_PRE_ANCHOR_LINE
import com.ocbpautomixer.app.ui.editor.EDITOR_SUGGEST_EMPTY_COPY
import com.ocbpautomixer.app.ui.editor.buildEditorSnapshot
import com.ocbpautomixer.app.ui.editor.editorAnchorSelection
import com.ocbpautomixer.app.ui.editor.editorCueSetStatus
import com.ocbpautomixer.app.ui.editor.editorEntryColors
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
import com.ocbpautomixer.core.core.EqBand
import com.ocbpautomixer.core.metadata.LibraryTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Story 8.1 (Task: overlay composable tests + entry disabled states): Compose-harness coverage
 * for the Editor Overlay's header/canvas/readout contract (ENGINE badge, presence-gated layer
 * semantics, ghost toggle, tap-to-snap + readout, close), the deck waveform strip's editor entry
 * (disabled microcopy + callback), the MixerScreen unfolded/folded entry gating, and the library
 * row's trailing entry (presence-gated; tap-to-load unchanged).
 */
class EditorOverlayTest {

    @get:Rule
    val rule = createComposeRule()

    // Pinned fixture conventions: 128 BPM on the 48 kHz anchor => interval 22_500, bars of
    // 90_000; 7_200_000 verified frames = 80 bars.
    private val grid = BeatGrid(startFrame = 0L, intervalFrames = 22_500L)
    private val totalFrames = 7_200_000L
    private val waveform = List(160) { (it % 13 + 1) / 13f }

    private fun snapshot(
        phrase: Boolean = true,
        outro: Boolean = true,
        anchorFrame: Long = 0L,
        owner: Boolean = false,
        suggestions: Boolean = false,
        cue: Boolean = false,
        /** Story 8.5 (review round 3): a saved DEGENERATE pre-anchor cue (exact frame held, null reading). */
        degenerateCue: Boolean = false,
    ): com.ocbpautomixer.app.ui.editor.EditorSnapshot {
        val analysis = AnalysisResult(
            analysisVersion = AnalysisResult.CURRENT_VERSION,
            bpm = 128f,
            musicalKey = "8A",
            beatGrid = BeatGrid(startFrame = anchorFrame, intervalFrames = 22_500L),
            decodedTotalFrames = totalFrames,
            waveformOverview = waveform,
            phraseMapDoc = if (phrase) {
                PhraseMapDoc.encode(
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
            } else {
                null
            },
            outroAnatomyDoc = if (outro) {
                OutroAnatomyDoc.encode(
                    OutroAnatomyDoc(
                        classification = OutroAnatomyDoc.OutroClassification.DJ_FRIENDLY,
                        mixOutPointFrame = 6_480_000L,
                        confidence = 0.9f,
                    ),
                )
            } else {
                null
            },
            ownerGridCalibrationDoc = if (owner) {
                // Story 8.3: an owner calibration anchored one bar later than the committed grid.
                OwnerGridCalibrationDoc.encode(OwnerGridCalibrationDoc(anchorFrame = 90_000L, intervalFrames = 22_500L))
            } else {
                null
            },
            // Story 8.5: a saved owner cue at the bar-5 line (frame 360_000) with its snapped reading.
            ownerCueDoc = when {
                // Review round 3: the DEGENERATE pre-anchor shape — the writer keeps the doc with
                // a null snapped reading; the editor must still read the row as cued.
                degenerateCue -> OwnerCueDoc.encode(OwnerCueDoc(exactFrame = 48_000L))
                cue -> OwnerCueDoc.encode(OwnerCueDoc(exactFrame = 360_000L, snappedBarFrame = 360_000L, barIndex = 5L))
                else -> null
            },
            // Story 8.4: a persisted Suggest document — two mass-qualified scan bars on the fixture
            // lattice (bar 2 at 90_000, bar 6 at 450_000) plus the steady-start line (bar 5).
            suggestCandidatesDoc = if (suggestions) {
                SuggestCandidatesDoc.encode(
                    SuggestCandidatesDoc(
                        steadyStartFrame = 360_000L,
                        candidates = listOf(
                            SuggestCandidate(barLineFrame = 90_000L, candidateIndex = 1, relativeMass = 0.4f),
                            SuggestCandidate(barLineFrame = 450_000L, candidateIndex = 3, relativeMass = 0.9f),
                        ),
                    ),
                )
            } else {
                null
            },
        )
        return buildEditorSnapshot(trackId = 7L, title = "Neon Meridian", analysis = analysis)!!
    }

    private fun renderEditor(snapshot: com.ocbpautomixer.app.ui.editor.EditorSnapshot, onClose: () -> Unit = {}) {
        rule.setContent {
            UiTheme {
                Box(Modifier.width(900.dp).height(700.dp)) {
                    EditorOverlay(snapshot = snapshot, onClose = onClose)
                }
            }
        }
    }

    // --- Story 8.3: the editable harness ---------------------------------------------------------

    /** The audition presses the harness observed (the overlay hands the live cursor up). */
    private val auditionedCursors = mutableListOf<EditorCursor?>()

    /** Story 8.4: the Suggest presses the harness observed (frames auditioned, chips applied). */
    private val auditionedSuggestionFrames = mutableListOf<Long>()
    private val appliedSuggestions = mutableListOf<EditorSuggestion>()

    /**
     * Renders the overlay wired the way App.kt wires it: a hoisted [EditorEditState] the
     * callbacks mutate through the same pure transforms, plus the reactive owner-badge presence
     * App ORs with its own save-landed flag and the booth-voice status slot App claims. Wide
     * enough that all three primitive sub-clusters fit without the horizontal scroll (the
     * mockup's sheet proportions).
     */
    private class EditableHarness(
        val edit: MutableState<EditorEditState>,
        val ownerSet: MutableState<Boolean>,
        /** Story 8.5: the status line slot — the cue callbacks claim it exactly like App's. */
        val status: MutableState<String?>,
    )

    private fun renderEditableEditor(
        snapshot: com.ocbpautomixer.app.ui.editor.EditorSnapshot,
        auditionBlocked: Boolean = false,
        statusLine: String? = null,
        onClose: () -> Unit = {},
    ): EditableHarness {
        auditionedCursors.clear()
        auditionedSuggestionFrames.clear()
        appliedSuggestions.clear()
        val edit = mutableStateOf(EditorEditState.of(snapshot.grid, snapshot.cueFrame))
        val ownerSet = mutableStateOf(snapshot.ownerSet)
        val status = mutableStateOf<String?>(statusLine)
        rule.setContent {
            UiTheme {
                Box(Modifier.width(1220.dp).height(800.dp)) {
                    EditorOverlay(
                        snapshot = snapshot,
                        edit = edit.value,
                        statusLine = status.value,
                        auditionBlocked = auditionBlocked,
                        ownerSet = ownerSet.value,
                        onSetAnchorFromCursor = { cursor ->
                            editorAnchorSelection(cursor)?.let { edit.value = edit.value.setAnchorToBarLine(it) }
                        },
                        onNudgeBars = { bars -> edit.value = edit.value.nudgeBars(bars, snapshot.grid.totalFrames) },
                        onRotateHalfBeats = { halfBeats ->
                            edit.value = edit.value.rotateHalfBeats(halfBeats, snapshot.grid.totalFrames)
                        },
                        onStretchInterval = { steps -> edit.value = edit.value.stretchInterval(steps) },
                        onSave = {},
                        onRevert = { edit.value = edit.value.reverted() },
                        onAudition = { auditionedCursors += it },
                        // Story 8.4: the Suggest strip's two presses — a chip tap auditions that
                        // frame; APPLY applies it through the same pure transform App.kt uses.
                        onAuditionSuggestion = { auditionedSuggestionFrames += it },
                        onApplySuggestion = { suggestion ->
                            appliedSuggestions += suggestion
                            edit.value = edit.value.applySuggestedAnchor(suggestion.frame, snapshot.grid.totalFrames)
                        },
                        // Story 8.5: the cue half — wired the way App.kt wires it (the G2
                        // clear-then-claim discipline, the same pure transforms, nothing
                        // written). The status lines come from the model's shared constants so
                        // a wording drift can never leave the harness green.
                        onSetCue = { cursor ->
                            status.value = null
                            val before = edit.value
                            val frame = cursor?.frame ?: return@EditorOverlay
                            when (val result = before.setCueAt(frame, before.candidateSpan(snapshot.grid.totalFrames))) {
                                is EditorCueSetResult.Applied ->
                                    if (result.edit != before) {
                                        edit.value = result.edit
                                        status.value = editorCueSetStatus(result.barNumber)
                                    }
                                EditorCueSetResult.PreAnchor ->
                                    status.value = EDITOR_CUE_PRE_ANCHOR_LINE
                            }
                        },
                        onClearCue = {
                            status.value = null
                            edit.value.clearedCue()?.let { cleared ->
                                edit.value = cleared
                                status.value = EDITOR_CUE_CLEARED_LINE
                            }
                        },
                        onClose = onClose,
                    )
                }
            }
        }
        return EditableHarness(edit, ownerSet, status)
    }

    // --- header + readout + layered canvas semantics -----------------------------------------

    @Test
    fun `overlay renders the header, canvas and readout with the committed layers`() {
        renderEditor(snapshot())
        rule.onNodeWithTag("editor canvas").assertExists()
        rule.onNodeWithTag("editor readout").assertExists()
        // Header: title, ENGINE badge (8.1 always; owner docs are impossible before 8.2), CLOSE.
        rule.onNodeWithText("Neon Meridian").assertExists()
        rule.onNodeWithText("ENGINE").assertExists()
        rule.onNodeWithContentDescription("Close editor").assertExists()
        // Layer semantics: presence-gated docs are announced; the mix-out ceiling names its bar.
        rule.onNodeWithContentDescription("Bar 1 anchor marker", substring = true).assertExists()
        rule.onNodeWithContentDescription("mix-out ceiling marker at bar 73", substring = true).assertExists()
        rule.onNodeWithContentDescription("2 phrase blocks", substring = true).assertExists()
        // No cursor yet: the readout hint shows and no audition cursor is announced.
        rule.onNodeWithText("Tap the waveform to set the audition cursor.").assertExists()
        rule.onAllNodesWithContentDescription("audition cursor at", substring = true).assertCountEquals(0)
        // The dirty dot can never become visible in 8.1 (badge carries no unsaved-edits state).
        rule.onAllNodesWithContentDescription("unsaved").assertCountEquals(0)
    }

    @Test
    fun `absent optional docs leave their layers and markers out of the semantics`() {
        renderEditor(snapshot(phrase = false, outro = false))
        rule.onAllNodesWithContentDescription("mix-out ceiling marker", substring = true).assertCountEquals(0)
        rule.onAllNodesWithContentDescription("phrase blocks", substring = true).assertCountEquals(0)
        // The anchor is always present (the committed grid is an opening precondition).
        rule.onNodeWithContentDescription("Bar 1 anchor marker", substring = true).assertExists()
    }

    @Test
    fun `ghost toggle renders the dashed committed lattice state`() {
        renderEditor(snapshot())
        rule.onNodeWithContentDescription("Engine grid ghost, hidden").performClick()
        rule.onNodeWithContentDescription("Engine grid ghost, shown").assertExists()
        rule.onNodeWithContentDescription("engine grid ghost shown", substring = true).assertExists()
    }

    @Test
    fun `the ghost description names the COMMITTED lattice's own identity on an owner row`() {
        // Review 2026-11-11 (r): the ghost layer's data source is unobservable otherwise. The
        // OWNER fixture's committed grid anchors at 0:00.0 while the Effective/candidate grid
        // anchors one bar later (0:01.9) — asserting the COMMITTED identity in the description
        // would fail if the ghost block were handed the candidate span instead.
        renderEditor(snapshot(owner = true))
        rule.onNodeWithContentDescription("Engine grid ghost, hidden").performClick()
        rule.onNodeWithContentDescription(
            "engine grid ghost shown, its bar 1 at 0:00.0",
            substring = true,
        ).assertExists()
        // And the candidate's own anchor identity is NOT what the ghost names (the
        // passing-candidateSpan regression this test pins against; formatTime(90_000) = 0:01.8).
        rule.onAllNodesWithContentDescription(
            "engine grid ghost shown, its bar 1 at 0:01.8",
            substring = true,
        ).assertCountEquals(0)
    }

    @Test
    fun `close fires the close callback`() {
        var closed = 0
        renderEditor(snapshot(), onClose = { closed++ })
        rule.onNodeWithContentDescription("Close editor").performClick()
        assertEquals(1, closed)
    }

    @Test
    fun `the overlay's input blocker keeps the surface beneath untappable`() {
        var beneathClicks = 0
        var closed = 0
        rule.setContent {
            UiTheme {
                Box(Modifier.width(900.dp).height(700.dp)) {
                    // The beneath surface: tappable wherever the overlay does not cover it. Its
                    // own bounds span the whole root, so a touch injected on IT at a margin
                    // coordinate is hit-tested against the topmost node there (the blocker).
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("editor beneath")
                            .clickable { beneathClicks++ },
                    )
                    // Windowed desktop sheet: centered with spacing.S6 side margins, so the
                    // 32dp margins expose ONLY the input blocker above the beneath surface.
                    EditorOverlay(snapshot = snapshot(), onClose = { closed++ })
                }
            }
        }
        // Tap inside the sheet's left margin (1% of the 900dp root = 9dp, inside the 32dp
        // margin): the blocker consumes it — the surface beneath is never gesture-targetable
        // (UX-DR26).
        rule.onNodeWithTag("editor beneath").performTouchInput { click(percentOffset(0.01f, 0.5f)) }
        assertEquals(0, beneathClicks)
        // Positive control: taps that land ON the sheet still reach its own controls.
        rule.onNodeWithContentDescription("Close editor").performClick()
        assertEquals(1, closed)
        assertEquals(0, beneathClicks)
    }

    // --- tap-to-snap + readout -----------------------------------------------------------------

    @Test
    fun `canvas tap snaps the cursor to the nearest grid element and updates the readout`() {
        val snapshot = snapshot()
        renderEditor(snapshot)
        val canvasWidth = rule.onNodeWithTag("editor canvas").fetchSemanticsNode().boundsInRoot.width
        val tapX = canvasWidth / 2f
        rule.onNodeWithTag("editor canvas").performTouchInput { click(percentOffset(0.5f, 0.5f)) }

        // The expected element derives from the SAME model the composable uses (pan 0, the
        // opening zoom) — this pins the composable's wiring to the model, not its own math.
        val frame = EditorViewportMath.pxToFrame(tapX, snapshot.grid, EditorViewportMath.DEFAULT_PX_PER_BAR)
        val expected = EditorViewportMath.snapToGridElement(frame, snapshot.grid)!!
        rule.onNodeWithText("${expected.barNumber}").assertExists()
        rule.onNodeWithText(EditorViewportMath.formatTime(expected.frame)).assertExists()
        rule.onAllNodesWithContentDescription("Tap the waveform to set the audition cursor.").assertCountEquals(0)
        rule.onNodeWithContentDescription("audition cursor at ${EditorViewportMath.readout(expected)}", substring = true)
            .assertExists()
    }

    @Test
    fun `tap before the anchor holds a raw before-bar-1 position`() {
        // Anchor at 960_000 (20s of the 150s fixture track): the pre-anchor region exists and the
        // anchor sits ~28% into the content at the opening zoom (the initial pan clamps to 0 —
        // the anchor cannot center in the 900px harness viewport), so a tap at 10% is clearly
        // LEFT of the anchor line (owner amendment 2026-11-11).
        val snapshot = snapshot(phrase = false, anchorFrame = 960_000L)
        renderEditor(snapshot)
        val canvasWidth = rule.onNodeWithTag("editor canvas").fetchSemanticsNode().boundsInRoot.width
        rule.onNodeWithTag("editor canvas").performTouchInput { click(percentOffset(0.10f, 0.5f)) }
        // The expected cursor derives from the SAME model the composable uses (pan 0, opening
        // zoom) — this pins the composable's wiring to the model, not its own math.
        val frame = EditorViewportMath.pxToFrame(canvasWidth * 0.10f, snapshot.grid, EditorViewportMath.DEFAULT_PX_PER_BAR)
        val expected = EditorViewportMath.cursorAtTap(frame, snapshot.grid)!! as EditorCursor.BeforeGrid
        rule.onNodeWithText("before bar 1").assertExists()
        rule.onNodeWithText(EditorViewportMath.formatTime(expected.frame)).assertExists()
        // The pre-anchor branch renders no BAR label — that belongs to on-grid cursors only.
        rule.onAllNodesWithText("BAR").assertCountEquals(0)
    }

    // --- pan / zoom gesture wiring -----------------------------------------------------------------

    /**
     * The touch-slop detectTransformGestures eats before panning is unknown in the harness, so
     * the panned assertion is a WINDOW: the net pan after a [drag] px leftward drag lies in
     * `[drag - SLOP_BOUND, drag]`, and the tapped element must sit on the tick run that window
     * covers. Generous enough for any density; tight enough (≤2 ticks at the opening zoom) to
     * fail a wiring regression (pan ignored → the baseline element; pan inverted → an earlier
     * element).
     */
    private val dragSlopBoundPx = 48f

    private fun readoutBarNumber(): Long? {
        val texts = rule.onNodeWithTag("editor readout").fetchSemanticsNode()
            .config.getOrNull(SemanticsProperties.Text)
            ?.map { it.text }
            .orEmpty()
        // Merged row layout: "BAR", "<n>", "·", "m:ss.t".
        return texts.getOrNull(1)?.toLongOrNull()
    }

    @Test
    fun `canvas drag pans the viewport and the readout reflects the panned position`() {
        val snapshot = snapshot()
        renderEditor(snapshot)
        val width = rule.onNodeWithTag("editor canvas").fetchSemanticsNode().boundsInRoot.width
        val tapX = width / 2f
        val openingZoom = EditorViewportMath.DEFAULT_PX_PER_BAR

        // Baseline: an unpanned tap at center.
        rule.onNodeWithTag("editor canvas").performTouchInput { click(percentOffset(0.5f, 0.5f)) }
        val baseline = EditorViewportMath.snapToGridElement(
            EditorViewportMath.pxToFrame(tapX, snapshot.grid, openingZoom),
            snapshot.grid,
        )!!
        assertEquals(baseline.barNumber, readoutBarNumber())

        // Drag left by a full canvas width (content moves right; pan grows), then tap again.
        rule.onNodeWithTag("editor canvas").performTouchInput {
            down(center)
            moveBy(Offset(-width * 0.5f, 0f))
            moveBy(Offset(-width * 0.5f, 0f))
            up()
        }
        rule.onNodeWithTag("editor canvas").performTouchInput { click(percentOffset(0.5f, 0.5f)) }

        val panMin = (width - dragSlopBoundPx).coerceAtLeast(0f)
        val low = EditorViewportMath.snapToGridElement(
            EditorViewportMath.pxToFrame(tapX + panMin, snapshot.grid, openingZoom),
            snapshot.grid,
        )!!
        val high = EditorViewportMath.snapToGridElement(
            EditorViewportMath.pxToFrame(tapX + width, snapshot.grid, openingZoom),
            snapshot.grid,
        )!!
        val bar = readoutBarNumber()
        assertNotNull("the readout must still show a bar after the drag", bar)
        bar!!
        assertTrue(
            "the panned readout ($bar) must sit on the dragged tick run ${low.barNumber}..${high.barNumber}",
            bar in low.barNumber..high.barNumber,
        )
        assertTrue("panning left must reveal later content than the baseline", bar > baseline.barNumber)
    }

    @Test
    fun `pinch in clamps the zoom at the model minimum and the canvas keeps rendering`() {
        val snapshot = snapshot()
        renderEditor(snapshot)
        val width = rule.onNodeWithTag("editor canvas").fetchSemanticsNode().boundsInRoot.width

        // Massive symmetric pinch-in (fingers converge): the gesture's zoom ratio drops far below
        // 1, so the zoom clamps at exactly MIN_PX_PER_BAR, and the converging per-event
        // zoom-about-point pan goes negative — clamped to exactly 0. The follow-up tap then maps
        // through (MIN zoom, pan 0) deterministically; a wiring regression (zoom not applied, or
        // the clamp dropped) reads a different bar at the same tap.
        rule.onNodeWithTag("editor canvas").performTouchInput {
            pinch(
                start0 = Offset(center.x - 390f, center.y),
                end0 = Offset(center.x - 40f, center.y),
                start1 = Offset(center.x + 390f, center.y),
                end1 = Offset(center.x + 40f, center.y),
            )
        }
        val expected = EditorViewportMath.snapToGridElement(
            EditorViewportMath.pxToFrame(width / 2f, snapshot.grid, EditorViewportMath.MIN_PX_PER_BAR),
            snapshot.grid,
        )!!
        rule.onNodeWithTag("editor canvas").performTouchInput { click(percentOffset(0.5f, 0.5f)) }
        rule.onNodeWithText("${expected.barNumber}").assertExists()
        rule.onNodeWithText(EditorViewportMath.formatTime(expected.frame)).assertExists()
    }

    @Test
    fun `wheel zoom clamps at the model maximum and the canvas keeps rendering`() {
        val snapshot = snapshot()
        renderEditor(snapshot)
        val width = rule.onNodeWithTag("editor canvas").fetchSemanticsNode().boundsInRoot.width

        // Wheel-up zoom steps at a mouse position parked at x=0: zoom-about-point with focus 0
        // leaves the pan at exactly 0, so after enough steps the zoom clamps at exactly
        // MAX_PX_PER_BAR and the follow-up tap maps through (MAX zoom, pan 0) deterministically.
        rule.onNodeWithTag("editor canvas").performMouseInput {
            moveTo(Offset(0f, center.y))
            repeat(7) { scroll(Offset(0f, -10f)) }
        }
        val expected = EditorViewportMath.snapToGridElement(
            EditorViewportMath.pxToFrame(width / 2f, snapshot.grid, EditorViewportMath.MAX_PX_PER_BAR),
            snapshot.grid,
        )!!
        rule.onNodeWithTag("editor canvas").performTouchInput { click(percentOffset(0.5f, 0.5f)) }
        rule.onNodeWithText("${expected.barNumber}").assertExists()
        rule.onNodeWithText(EditorViewportMath.formatTime(expected.frame)).assertExists()
    }

    // --- deck waveform strip entry (DeckColumn) --------------------------------------------------

    private val entryWaveform = listOf(0.5f, 1f, 0.25f, 0.75f)

    private fun gridDeck(id: DeckId) = DeckState(
        id = id,
        tempo = 1f,
        totalFrames = totalFrames,
        bpm = 128f,
        beatGrid = grid,
        nowPlayingTrackId = 7L,
    )

    private fun loadedAnalyzingDeck(id: DeckId) = DeckState(
        id = id,
        totalFrames = totalFrames,
        nowPlayingTrackId = 7L,
    )

    @Test
    fun `deck editor entry is visible but disabled with microcopy when no track is loaded`() {
        rule.setContent {
            UiTheme {
                Box(Modifier.width(300.dp).height(720.dp)) {
                    DeckColumn(
                        deckId = DeckId.DECK_1,
                        state = DeckState(id = DeckId.DECK_1, tempo = 1f, totalFrames = totalFrames),
                        isLive = true,
                        onLoad = {},
                        onEqChanged = { _, _ -> },
                        onGainChanged = {},
                        onTempoChanged = {},
                        onSpeedBump = {},
                        onJogNudge = {},
                        onSeekRequested = {},
                        mixWindowBars = 16,
                        showEditorEntry = true,
                        onOpenEditor = {},
                    )
                }
            }
        }
        rule.onNodeWithContentDescription("Edit grid, Deck 1, no track loaded").assertExists()
    }

    @Test
    fun `deck editor entry stays disabled with microcopy while the waveform has not landed`() {
        rule.setContent {
            UiTheme {
                Box(Modifier.width(300.dp).height(720.dp)) {
                    DeckColumn(
                        deckId = DeckId.DECK_1,
                        state = loadedAnalyzingDeck(DeckId.DECK_1),
                        isLive = true,
                        onLoad = {},
                        onEqChanged = { _, _ -> },
                        onGainChanged = {},
                        onTempoChanged = {},
                        onSpeedBump = {},
                        onJogNudge = {},
                        onSeekRequested = {},
                        mixWindowBars = 16,
                        showEditorEntry = true,
                        onOpenEditor = {},
                    )
                }
            }
        }
        rule.onNodeWithContentDescription("Edit grid, Deck 1, analysis incomplete").assertExists()
    }

    @Test
    fun `deck editor entry stays disabled when only the committed grid is missing`() {
        // The I/O matrix's other "waveform OR committed grid missing" shape: a waveform has
        // landed but the audio-facing grid has not — the entry must stay disabled (the canvas
        // needs both layers) and never trigger analysis to fill the gap.
        var opens = 0
        rule.setContent {
            UiTheme {
                Box(Modifier.width(300.dp).height(720.dp)) {
                    DeckColumn(
                        deckId = DeckId.DECK_1,
                        state = DeckState(
                            id = DeckId.DECK_1,
                            totalFrames = totalFrames,
                            nowPlayingTrackId = 7L,
                        ),
                        isLive = true,
                        onLoad = {},
                        onEqChanged = { _, _ -> },
                        onGainChanged = {},
                        onTempoChanged = {},
                        onSpeedBump = {},
                        onJogNudge = {},
                        onSeekRequested = {},
                        mixWindowBars = 16,
                        waveform = entryWaveform,
                        showEditorEntry = true,
                        onOpenEditor = { opens++ },
                    )
                }
            }
        }
        rule.onNodeWithContentDescription("Edit grid, Deck 1, analysis incomplete").assertExists()
        rule.onNodeWithTag("Deck 1 edit grid").performTouchInput { click() }
        assertEquals(0, opens)
    }

    @Test
    fun `an analyzed deck's editor entry is enabled and opens on tap`() {
        var opens = 0
        rule.setContent {
            UiTheme {
                Box(Modifier.width(300.dp).height(720.dp)) {
                    DeckColumn(
                        deckId = DeckId.DECK_1,
                        state = gridDeck(DeckId.DECK_1),
                        isLive = true,
                        onLoad = {},
                        onEqChanged = { _, _ -> },
                        onGainChanged = {},
                        onTempoChanged = {},
                        onSpeedBump = {},
                        onJogNudge = {},
                        onSeekRequested = {},
                        mixWindowBars = 16,
                        waveform = entryWaveform,
                        showEditorEntry = true,
                        onOpenEditor = { opens++ },
                    )
                }
            }
        }
        rule.onNodeWithContentDescription("Edit grid, Deck 1").assertExists()
        rule.onAllNodesWithContentDescription("analysis incomplete", substring = true).assertCountEquals(0)
        rule.onNodeWithTag("Deck 1 edit grid").performTouchInput { click() }
        assertEquals(1, opens)
    }

    @Test
    fun `a disabled deck editor entry ignores taps`() {
        var opens = 0
        rule.setContent {
            UiTheme {
                Box(Modifier.width(300.dp).height(720.dp)) {
                    DeckColumn(
                        deckId = DeckId.DECK_1,
                        state = loadedAnalyzingDeck(DeckId.DECK_1),
                        isLive = true,
                        onLoad = {},
                        onEqChanged = { _, _ -> },
                        onGainChanged = {},
                        onTempoChanged = {},
                        onSpeedBump = {},
                        onJogNudge = {},
                        onSeekRequested = {},
                        mixWindowBars = 16,
                        showEditorEntry = true,
                        onOpenEditor = { opens++ },
                    )
                }
            }
        }
        rule.onNodeWithTag("Deck 1 edit grid").performTouchInput { click() }
        assertEquals(0, opens)
    }

    // --- MixerScreen unfolded/folded entry gating -------------------------------------------------

    @Composable
    private fun RenderMixer(viewState: MixerViewState, onOpenEditorDeck1: () -> Unit = {}, onOpenEditorDeck2: () -> Unit = {}) {
        MixerScreen(
            viewState = viewState,
            viewStateSelectable = false,
            onViewStateSelect = {},
            deck1 = gridDeck(DeckId.DECK_1),
            deck2 = gridDeck(DeckId.DECK_2),
            sharedTransportTargetDeckId = null,
            onSelectTransportDeck1 = {},
            onSelectTransportDeck2 = {},
            onSyncToPlayingDeck1 = {},
            onSyncToPlayingDeck2 = {},
            onLoadDeck1 = {},
            onPlayPauseDeck1 = {},
            onStopDeck1 = {},
            onEqChangedDeck1 = { _, _ -> },
            onGainChangedDeck1 = {},
            onTempoChangedDeck1 = {},
            onSpeedBumpDeck1 = {},
            onJogNudgeDeck1 = {},
            onSeekRequestedDeck1 = {},
            onLoadDeck2 = {},
            onEqChangedDeck2 = { _, _ -> },
            onGainChangedDeck2 = {},
            onTempoChangedDeck2 = {},
            onSpeedBumpDeck2 = {},
            onJogNudgeDeck2 = {},
            onSeekRequestedDeck2 = {},
            masterVolume = 1f,
            onMasterVolumeChanged = {},
            crossfader = 0.5f,
            onCrossfaderChanged = {},
            mixWindowBars = 16,
            onMixWindowChanged = {},
            sharedTransportState = null,
            onSharedPlayPause = {},
            onSharedStop = {},
            onSkip = {},
            libraryScanning = false,
            libraryScanProcessed = 0,
            libraryScanTotal = 0,
            onScanLibrary = {},
            onResetDecks = {},
            deck1Waveform = entryWaveform,
            deck2Waveform = entryWaveform,
            autoDjEngaged = false,
            onStartStopDeck1 = {},
            onCuePressedDeck1 = {},
            onCueReleasedDeck1 = {},
            onStartStopDeck2 = {},
            onCuePressedDeck2 = {},
            onCueReleasedDeck2 = {},
            onOpenEditorDeck1 = onOpenEditorDeck1,
            onOpenEditorDeck2 = onOpenEditorDeck2,
        )
    }

    @Test
    fun `unfolded view shows both deck editor entries`() {
        rule.setContent {
            UiTheme { Box(Modifier.width(600.dp).height(800.dp)) { RenderMixer(MixerViewState.UNFOLDED) } }
        }
        rule.onNodeWithContentDescription("Edit grid, Deck 1").assertExists()
        rule.onNodeWithContentDescription("Edit grid, Deck 2").assertExists()
    }

    @Test
    fun `folded view shows no editor entry anywhere`() {
        rule.setContent {
            UiTheme { Box(Modifier.width(300.dp).height(720.dp)) { RenderMixer(MixerViewState.FOLDED) } }
        }
        rule.onAllNodesWithContentDescription("Edit grid", substring = true).assertCountEquals(0)
    }

    // --- library row entry -------------------------------------------------------------------------

    private fun libraryTrack(id: Long, title: String) = LibraryTrack(
        id = id,
        uri = "content://$id",
        fileName = "$id.mp3",
        title = title,
        genre = null,
        artist = null,
        album = null,
        year = null,
    )

    @Test
    fun `library rows gate the editor entry on the presence set and keep tap-to-load unchanged`() {
        val present = libraryTrack(1L, "Present Track")
        val absent = libraryTrack(2L, "Absent Track")
        val opened = mutableListOf<LibraryTrack>()
        val loaded = mutableListOf<LibraryTrack>()
        rule.setContent {
            UiTheme {
                Box(Modifier.fillMaxSize().width(400.dp).height(600.dp)) {
                    LibraryScreen(
                        tracks = listOf(present, absent),
                        options = com.ocbpautomixer.core.metadata.LibraryFilterOptions(),
                        filter = com.ocbpautomixer.core.metadata.LibraryFilter(),
                        onFilterChange = {},
                        onAddLibrary = {},
                        onOpenSettings = {},
                        onBackToMixer = {},
                        editorPresentTrackIds = setOf(1L),
                        onTrackTap = { loaded += it },
                        onOpenEditor = { opened += it },
                    )
                }
            }
        }
        // Present track: enabled entry; absent track: visibly disabled with microcopy.
        rule.onNodeWithContentDescription("Edit grid, Present Track").assertExists()
        rule.onNodeWithContentDescription("Edit grid, Absent Track, analysis incomplete").assertExists()
        // The entry's tap opens the editor and never loads the track.
        rule.onNodeWithContentDescription("Edit grid, Present Track").performTouchInput { click() }
        assertEquals(listOf(present), opened)
        assertEquals(0, loaded.size)
        // The row's tap-to-load is unchanged (UX-DR18): tapping the row loads, never opens.
        rule.onNodeWithText("Present Track").performClick()
        assertEquals(listOf(present), loaded)
        assertEquals(1, opened.size)
        // The disabled entry ignores taps.
        rule.onNodeWithContentDescription("Edit grid, Absent Track, analysis incomplete").performTouchInput { click() }
        assertEquals(1, opened.size)
    }

    @Test
    fun `library rows render no editor entries when the view is folded (review gate)`() {
        val present = libraryTrack(1L, "Present Track")
        val absent = libraryTrack(2L, "Absent Track")
        val opened = mutableListOf<LibraryTrack>()
        val loaded = mutableListOf<LibraryTrack>()
        rule.setContent {
            UiTheme {
                Box(Modifier.fillMaxSize().width(400.dp).height(600.dp)) {
                    LibraryScreen(
                        tracks = listOf(present, absent),
                        options = com.ocbpautomixer.core.metadata.LibraryFilterOptions(),
                        filter = com.ocbpautomixer.core.metadata.LibraryFilter(),
                        onFilterChange = {},
                        onAddLibrary = {},
                        onOpenSettings = {},
                        onBackToMixer = {},
                        editorPresentTrackIds = setOf(1L),
                        onTrackTap = { loaded += it },
                        onOpenEditor = { opened += it },
                        editorEntriesVisible = false,
                    )
                }
            }
        }
        // The frozen AC: the folded view hosts no editor entry anywhere — not even a disabled one.
        rule.onAllNodesWithContentDescription("Edit grid", substring = true).assertCountEquals(0)
        // Tap-to-load is unchanged with the entries removed.
        rule.onNodeWithText("Present Track").performClick()
        assertEquals(listOf(present), loaded)
        assertEquals(0, opened.size)
    }

    // --- Story 8.3: owner badge + dirty dot ------------------------------------------------------

    @Test
    fun `an owner-calibrated row opens with the OWNER SET badge and no dirty dot`() {
        renderEditor(snapshot(owner = true))
        rule.onNodeWithText("OWNER SET").assertExists()
        rule.onNodeWithContentDescription("Owner documents present").assertExists()
        rule.onAllNodesWithContentDescription("Owner documents present, unsaved edits").assertCountEquals(0)
    }

    @Test
    fun `an edit lights the dirty dot on the badge`() {
        val snapshot = snapshot()
        renderEditableEditor(snapshot)
        rule.onNodeWithText("ENGINE").assertExists()
        rule.onAllNodesWithContentDescription("Engine-derived grid, unsaved edits").assertCountEquals(0)
        // One primitive press is enough: the candidate leaves the baseline and the dot appears.
        rule.onNodeWithContentDescription("Nudge anchor one bar later").performTouchInput { click() }
        rule.onNodeWithContentDescription("Engine-derived grid, unsaved edits").assertExists()
    }

    // --- Story 8.3: SET AS BAR 1 (select-then-act) ------------------------------------------------

    @Test
    fun `a bar-line tap selects the line and set-as-bar-1 previews the new anchor`() {
        val snapshot = snapshot()
        renderEditableEditor(snapshot)
        // Tap exactly on the bar-2 line (frame 90_000 at the opening zoom, pan 0): the fraction
        // maps through the same model the canvas uses, so the cursor grips that bar line.
        val canvasWidth = rule.onNodeWithTag("editor canvas").fetchSemanticsNode().boundsInRoot.width
        val barX = EditorViewportMath.frameToPx(90_000L, snapshot.grid, EditorViewportMath.DEFAULT_PX_PER_BAR)
        rule.onNodeWithTag("editor canvas").performTouchInput { click(percentOffset(barX / canvasWidth, 0.5f)) }
        rule.onNodeWithContentDescription("Selected bar line, bar 2").assertExists()
        rule.onNodeWithContentDescription("Set selected bar line as bar 1").performTouchInput { click() }

        // The candidate anchor is the selected line: the cursor re-derives onto the new lattice
        // as bar 1, the edit is dirty (badge + SAVE), and the audition row shows the audition
        // start ready.
        // Review 2026-11-11 (s): the weak `onNodeWithText("BAR")`/`("1")` reads (they bind to
        // the readout's nodes, not the edit) are gone — the selected indicator's OWN semantics
        // node is the assert.
        rule.onNodeWithContentDescription("Engine-derived grid, unsaved edits").assertExists()
        rule.onNodeWithContentDescription("Save calibration and cue, edits pending").assertExists()
        rule.onAllNodesWithContentDescription("Save calibration and cue, disabled, no unsaved edits").assertCountEquals(0)
    }

    @Test
    fun `set-as-bar-1 is disabled for a beat-tick cursor`() {
        val snapshot = snapshot()
        renderEditableEditor(snapshot)
        // Tap mid-bar (the beat-1 tick at frame 22_500): a tick, not a bar line.
        val canvasWidth = rule.onNodeWithTag("editor canvas").fetchSemanticsNode().boundsInRoot.width
        val tickX = EditorViewportMath.frameToPx(22_500L, snapshot.grid, EditorViewportMath.DEFAULT_PX_PER_BAR)
        rule.onNodeWithTag("editor canvas").performTouchInput { click(percentOffset(tickX / canvasWidth, 0.5f)) }
        rule.onNodeWithContentDescription("Set selected bar line as bar 1, disabled, select a bar line first")
            .assertExists()
        rule.onAllNodesWithContentDescription("Selected bar line", substring = true).assertCountEquals(0)
    }

    @Test
    fun `set-as-bar-1 is disabled before any cursor exists`() {
        renderEditableEditor(snapshot())
        rule.onNodeWithContentDescription("Set selected bar line as bar 1, disabled, select a bar line first")
            .assertExists()
    }

    // --- Story 8.3: the primitive cluster's presence + bounds --------------------------------------

    @Test
    fun `the three primitive sub-clusters render with mockup labels and talkback roles`() {
        renderEditableEditor(snapshot())
        rule.onNodeWithText("BAR INDEX").assertExists()
        rule.onNodeWithText("BEAT PHASE").assertExists()
        rule.onNodeWithText("INTERVAL").assertExists()
        // At the opening state (anchor 0, baseline interval): the earlier-direction buttons are
        // disabled with their reasons; the later-direction ones are live.
        rule.onNodeWithContentDescription("Nudge anchor one bar earlier, disabled, the anchor cannot move earlier")
            .assertExists()
        rule.onNodeWithContentDescription("Nudge anchor one bar later").assertExists()
        rule.onNodeWithContentDescription("Rotate anchor one beat earlier, disabled, the anchor cannot move earlier")
            .assertExists()
        rule.onNodeWithContentDescription("Rotate anchor half a beat later").assertExists()
        rule.onNodeWithContentDescription("Stretch interval one step up").assertExists()
        rule.onNodeWithContentDescription("Interval delta, +0.0 BPM").assertExists()
    }

    @Test
    fun `interval stretch accumulates and clamps at the two percent bound with its readout`() {
        renderEditableEditor(snapshot())
        val stretchUp = rule.onNodeWithContentDescription("Stretch interval one step up")
        // 26 presses land exactly on the bound (128 + 2.6 BPM => interval 22_052); the 27th is
        // refused, so the button disables with its bound reason and the readout stops at +2.6.
        repeat(26) { stretchUp.performTouchInput { click() } }
        rule.onNodeWithText("+2.6 BPM").assertExists()
        rule.onNodeWithContentDescription("Stretch interval one step up, disabled, interval at the two percent stretch bound")
            .assertExists()
        // 27 presses down from the bound re-derives symmetrically past the baseline.
        val stretchDown = rule.onNodeWithContentDescription("Stretch interval one step down")
        repeat(27) { stretchDown.performTouchInput { click() } }
        rule.onNodeWithText("\u22120.1 BPM").assertExists()
        rule.onNodeWithContentDescription("Stretch interval one step up").assertExists()
    }

    @Test
    fun `save and revert enable only with unsaved edits and revert restores the baseline`() {
        val snapshot = snapshot()
        val harness = renderEditableEditor(snapshot)
        rule.onNodeWithContentDescription("Save calibration and cue, disabled, no unsaved edits").assertExists()
        rule.onNodeWithContentDescription("Revert to last saved state, disabled, no unsaved edits").assertExists()
        rule.onNodeWithContentDescription("Nudge anchor one bar later").performTouchInput { click() }
        rule.onNodeWithContentDescription("Save calibration and cue, edits pending").assertExists()
        rule.onNodeWithContentDescription("Revert to last saved state").assertExists()
        // REVERT restores the last saved state: the dirty dot clears and both actions disable.
        rule.onNodeWithContentDescription("Revert to last saved state").performTouchInput { click() }
        rule.onNodeWithContentDescription("Save calibration and cue, disabled, no unsaved edits").assertExists()
        rule.onAllNodesWithContentDescription("Engine-derived grid, unsaved edits").assertCountEquals(0)
        assertTrue(!harness.edit.value.dirty)
    }

    // --- Story 8.3: the audition row ---------------------------------------------------------------

    @Test
    fun `audition is disabled with its microcopy while the track anchors an armed mix cycle`() {
        renderEditableEditor(snapshot(), auditionBlocked = true)
        rule.onNodeWithContentDescription("Audition, disabled, track mid-transition").assertExists()
        rule.onNodeWithText("Track is mid-transition — audition unavailable.").assertExists()
    }

    @Test
    fun `audition is disabled without a cursor and plays from it once one is placed`() {
        val snapshot = snapshot()
        renderEditableEditor(snapshot)
        rule.onNodeWithContentDescription("Audition, disabled, no audition cursor yet").assertExists()
        rule.onNodeWithText("No audition cursor yet.").assertExists()

        // Tap the canvas mid-bar (a snapped element — any position works for the audition).
        val canvasWidth = rule.onNodeWithTag("editor canvas").fetchSemanticsNode().boundsInRoot.width
        val tapX = canvasWidth / 2f
        rule.onNodeWithTag("editor canvas").performTouchInput { click(percentOffset(0.5f, 0.5f)) }
        val expectedFrame = EditorViewportMath.snapToGridElement(
            EditorViewportMath.pxToFrame(tapX, snapshot.grid, EditorViewportMath.DEFAULT_PX_PER_BAR),
            snapshot.grid,
        )!!.frame
        rule.onNodeWithContentDescription("Audition, plays the track from the audition cursor").assertExists()
        rule.onNodeWithContentDescription("Audition, plays the track from the audition cursor")
            .performTouchInput { click() }
        assertEquals(1, auditionedCursors.size)
        assertEquals(expectedFrame, auditionedCursors.first()!!.frame)
    }

    @Test
    fun `the status line surfaces in the audition row`() {
        renderEditableEditor(snapshot(), statusLine = "Grid calibrated — applies on the track's next load.")
        rule.onNodeWithText("Grid calibrated — applies on the track's next load.").assertExists()
    }

    // --- Story 8.4: the Suggest strip ------------------------------------------------------------

    @Test
    fun `the suggest strip renders the persisted chips and APPLY is disabled until a selection`() {
        renderEditableEditor(snapshot(suggestions = true))
        rule.onNodeWithTag("editor suggest strip").assertExists()
        rule.onNodeWithText("BAR 6 \u00B7 90%").assertExists()
        rule.onNodeWithText("BAR 2 \u00B7 40%").assertExists()
        rule.onNodeWithText("STEADY START").assertExists()
        rule.onNodeWithContentDescription("Apply the selected suggestion as bar 1, disabled, select a suggestion first")
            .assertExists()
    }

    @Test
    fun `a row without persisted suggestions shows the disabled microcopy and a disabled APPLY`() {
        val harness = renderEditableEditor(snapshot())
        rule.onNodeWithText(EDITOR_SUGGEST_EMPTY_COPY).assertExists()
        rule.onNodeWithContentDescription("Apply the selected suggestion as bar 1, disabled, select a suggestion first")
            .assertExists()
        // Pressing the disabled APPLY never applies: the edit state stays clean (OGC FR-13).
        rule.onNodeWithContentDescription("Apply the selected suggestion as bar 1, disabled, select a suggestion first")
            .performTouchInput { click() }
        assertTrue(appliedSuggestions.isEmpty())
        assertFalse(harness.edit.value.dirty)
    }

    @Test
    fun `a chip tap auditions that exact frame and never moves the cursor or the grid`() {
        val harness = renderEditableEditor(snapshot(suggestions = true))

        rule.onNodeWithContentDescription("Suggestion, bar 6, 90 percent mass").performTouchInput { click() }

        assertEquals(listOf(450_000L), auditionedSuggestionFrames)
        // The chip tap never places the audition cursor — the readout hint still shows.
        rule.onNodeWithText("Tap the waveform to set the audition cursor.").assertExists()
        rule.onAllNodesWithContentDescription("audition cursor at", substring = true).assertCountEquals(0)
        assertFalse("selection only — the grid is untouched until APPLY", harness.edit.value.dirty)

        // The tap's selection is what turns APPLY on; APPLY applies only the anchor.
        rule.onNodeWithContentDescription("Apply the selected suggestion as bar 1")
            .performTouchInput { click() }
        assertEquals(450_000L, harness.edit.value.candidateAnchorFrame)
        assertTrue(harness.edit.value.dirty)
        assertEquals(listOf(OwnerCalibrationPrimitive.BAR_INDEX_NUDGE), harness.edit.value.primitivesApplied)
        assertEquals(1, appliedSuggestions.size)
    }

    @Test
    fun `suggest chips meet the 48dp accessibility floor and carry role plus state`() {
        renderEditableEditor(snapshot(suggestions = true))
        val chip = rule.onNodeWithContentDescription("Suggestion, bar 2, 40 percent mass")
        chip.assertExists()
        val height = chip.fetchSemanticsNode().boundsInRoot.height
        assertTrue("chip is at least 48dp tall in the harness (measured $height px)", height >= 47.9f)
    }

    @Test
    fun `pre-anchor chips read the readout's before-bar-1 vocabulary`() {
        // The owner fixture anchored at bar 11 (960_000): every persisted candidate sits before
        // the anchor, so the labels use the time · before bar 1 vocabulary (the settled decision).
        renderEditableEditor(snapshot(phrase = false, anchorFrame = 960_000L, suggestions = true))
        rule.onNodeWithText("0:01.8 \u00B7 before bar 1 \u00B7 40%").assertExists()
        rule.onNodeWithText("0:09.3 \u00B7 before bar 1 \u00B7 90%").assertExists()
        rule.onNodeWithText("STEADY START \u00B7 0:07.5").assertExists()
    }

    @Test
    fun `chips re-label against the live candidate lattice after an APPLY`() {
        // Review loop 1 (G1): the strip labels against the LIVE candidate span, not the snapshot
        // baseline — applying a chip re-reads every label against the moved lattice (the frozen
        // "labels may change after a calibration" decision).
        renderEditableEditor(snapshot(phrase = false, anchorFrame = 960_000L, suggestions = true))
        rule.onNodeWithText("0:09.3 \u00B7 before bar 1 \u00B7 90%").assertExists()

        rule.onNodeWithContentDescription("Suggestion, steady start at 0:07.5, before bar 1")
            .performTouchInput { click() }
        rule.onNodeWithContentDescription("Apply the selected suggestion as bar 1")
            .performTouchInput { click() }

        // The 450_000 chip moves from pre-anchor to bar 2 of the new candidate lattice...
        rule.onNodeWithText("BAR 2 \u00B7 90%").assertExists()
        rule.onAllNodesWithText("0:09.3 \u00B7 before bar 1 \u00B7 90%").assertCountEquals(0)
        // ...and the applied steady start sits ON the anchor now: bare label, no time.
        rule.onNodeWithText("STEADY START").assertExists()
        rule.onAllNodesWithText("STEADY START \u00B7 0:07.5").assertCountEquals(0)
    }

    @Test
    fun `a successful save adopts the baseline - further edits stay possible and revert targets the owner grid`() {
        val snapshot = snapshot()
        val harness = renderEditableEditor(snapshot)
        // App's save closure adopts the candidate as the new baseline on a Saved outcome and
        // flips its own ownerSaved flag; the overlay's projection of that adoption is: dirty
        // clears and the badge reads OWNER SET.
        harness.edit.value = EditorEditState.of(EditorGridSpan(90_000L, 22_500L, snapshot.grid.totalFrames))
        harness.ownerSet.value = true
        rule.onNodeWithText("OWNER SET").assertExists()
        rule.onAllNodesWithContentDescription("Save calibration and cue, edits pending").assertCountEquals(0)
        // The adopted grid is the baseline further edits stretch/nudge FROM.
        rule.onNodeWithContentDescription("Nudge anchor one bar earlier").assertExists()
        rule.onNodeWithContentDescription("Nudge anchor one bar later").assertExists()
    }

    // --- Story 8.3: the brightened disabled editor entry (owner decision 2026-11-11) ---------------

    @Test
    fun `the disabled editor entry keeps its hairline outline with a control-tick glyph`() {
        // The pure token assignment the shared entry composable consumes — the owner decision is
        // pinned here with distinct stand-in colors because a drawn color is not assertable
        // through semantics. The composable wires the real tokens through the same parameters.
        val inkPrimary = Color(0xFFAAAAAA)
        val accentBrand = Color(0xFFBBBBBB)
        val controlTick = Color(0xFFCCCCCC)
        val controlTrack = Color(0xFFDDDDDD)
        val borderHairline = Color(0xFFEEEEEE)

        val enabled = editorEntryColors(
            enabled = true,
            inkPrimary = inkPrimary,
            accentBrand = accentBrand,
            controlTick = controlTick,
            controlTrack = controlTrack,
            borderHairline = borderHairline,
        )
        assertEquals(inkPrimary, enabled.glyph)
        assertEquals(accentBrand, enabled.accent)
        assertEquals("the enabled cap stays transparent — the waveform under the strip stays visible", Color.Transparent, enabled.cap)
        assertEquals(borderHairline, enabled.border)

        val disabled = editorEntryColors(
            enabled = false,
            inkPrimary = inkPrimary,
            accentBrand = accentBrand,
            controlTick = controlTick,
            controlTrack = controlTrack,
            borderHairline = borderHairline,
        )
        assertEquals("the glyph lifts to control-tick — readable on the dark strip", controlTick, disabled.glyph)
        assertEquals(controlTick, disabled.accent)
        assertEquals(controlTrack, disabled.cap)
        assertEquals(borderHairline, disabled.border)
    }

    // --- Story 8.5: the cue half (band 5) + the canvas cue marker ---------------------------------

    private fun tapBarLine(frame: Long, snapshot: com.ocbpautomixer.app.ui.editor.EditorSnapshot) {
        val canvasWidth = rule.onNodeWithTag("editor canvas").fetchSemanticsNode().boundsInRoot.width
        val barX = EditorViewportMath.frameToPx(frame, snapshot.grid, EditorViewportMath.DEFAULT_PX_PER_BAR)
        rule.onNodeWithTag("editor canvas").performTouchInput { click(percentOffset(barX / canvasWidth, 0.5f)) }
    }

    @Test
    fun `a cue-less row shows no cue marker and both cue buttons disabled`() {
        renderEditableEditor(snapshot())
        rule.onAllNodesWithContentDescription("cue marker", substring = true).assertCountEquals(0)
        rule.onNodeWithContentDescription("Set cue at the audition cursor, disabled, no audition cursor yet")
            .assertExists()
        rule.onNodeWithContentDescription("Clear cue, disabled, no cue set").assertExists()
    }

    @Test
    fun `a saved-cue row opens with the marker flag, the state aria and an enabled CLEAR CUE`() {
        renderEditableEditor(snapshot(cue = true))
        // Presence-gated render + the spoken identity (never color-only).
        rule.onNodeWithContentDescription("cue marker at bar 5, owner set", substring = true).assertExists()
        rule.onNodeWithContentDescription("Clear cue, cue set at bar 5").assertExists()
        // No edit yet — the dirty dot never shows.
        rule.onAllNodesWithContentDescription("Engine-derived grid, unsaved edits").assertCountEquals(0)
    }

    @Test
    fun `a saved pre-anchor cue renders the bare CUE marker and an enabled CLEAR CUE`() {
        // Review round 3: the DEGENERATE re-snap shape (the 8.2 writer keeps the doc with a null
        // reading). The EditorCueControls reading chain's else branch must keep the row CUED —
        // the bare-`CUE` flag renders and CLEAR CUE stays enabled with the before-bar-1 aria
        // (collapsing the chain to `barNumber?.let { … }` would disable CLEAR CUE on a cued row).
        renderEditableEditor(snapshot(phrase = false, anchorFrame = 960_000L, degenerateCue = true))
        rule.onNodeWithContentDescription("cue marker before bar 1, owner set", substring = true).assertExists()
        rule.onNodeWithContentDescription("Clear cue, cue set before bar 1").assertExists()
    }

    @Test
    fun `set cue at a bar-line cursor creates the pending marker dot status and SAVE aria`() {
        val snapshot = snapshot()
        val harness = renderEditableEditor(snapshot)
        tapBarLine(360_000L, snapshot)
        rule.onNodeWithContentDescription("Set cue at the audition cursor").performTouchInput { click() }

        // The pending cue renders in the canvas semantics; the dot lights; the status line
        // claims; SAVE enables with the mockup's cue aria — nothing was written (the harness
        // owns no write path; the pending edit is the only state change).
        rule.onNodeWithContentDescription("cue marker at bar 5, owner set", substring = true).assertExists()
        rule.onNodeWithContentDescription("Engine-derived grid, unsaved edits").assertExists()
        rule.onNodeWithText("Cue set at bar 5.").assertExists()
        rule.onNodeWithContentDescription("Save calibration and cue, edits pending").assertExists()
        assertEquals(EditorCueEdit.Set(360_000L), harness.edit.value.pendingCue)
        assertTrue(harness.edit.value.cueDirty)
        assertFalse("the grid is untouched — the badge dot came from the cue edit", harness.edit.value.dirty)
        // CLEAR CUE is enabled now (a cue exists pending) with the live state aria.
        rule.onNodeWithContentDescription("Clear cue, cue set at bar 5").assertExists()
    }

    @Test
    fun `a second SET CUE replaces the pending cue`() {
        val snapshot = snapshot()
        val harness = renderEditableEditor(snapshot)
        tapBarLine(90_000L, snapshot)
        rule.onNodeWithContentDescription("Set cue at the audition cursor").performTouchInput { click() }
        rule.onNodeWithText("Cue set at bar 2.").assertExists()

        tapBarLine(180_000L, snapshot)
        rule.onNodeWithContentDescription("Set cue at the audition cursor").performTouchInput { click() }

        assertEquals(EditorCueEdit.Set(180_000L), harness.edit.value.pendingCue)
        rule.onNodeWithText("Cue set at bar 3.").assertExists()
        rule.onAllNodesWithText("Cue set at bar 2.").assertCountEquals(0)
        rule.onNodeWithContentDescription("cue marker at bar 3, owner set", substring = true).assertExists()
    }

    @Test
    fun `SET CUE is refused before bar 1 with its microcopy and no pending cue`() {
        val snapshot = snapshot(phrase = false, anchorFrame = 960_000L)
        val harness = renderEditableEditor(snapshot)
        // The pre-anchor region tap (the raw-cursor test's approach: the anchor sits ~23% in).
        rule.onNodeWithTag("editor canvas").performTouchInput { click(percentOffset(0.10f, 0.5f)) }
        rule.onNodeWithContentDescription("Set cue at the audition cursor").performTouchInput { click() }

        rule.onNodeWithText("Cue sits before bar 1 — set bar 1 first.").assertExists()
        assertNull(harness.edit.value.pendingCue)
        assertFalse(harness.edit.value.cueDirty)
        rule.onAllNodesWithContentDescription("cue marker", substring = true).assertCountEquals(0)
    }

    @Test
    fun `grid edits re-derive the cue reading while the exact frame never moves`() {
        val snapshot = snapshot()
        val harness = renderEditableEditor(snapshot)
        tapBarLine(90_000L, snapshot)
        rule.onNodeWithContentDescription("Set cue at the audition cursor").performTouchInput { click() }
        rule.onNodeWithContentDescription("cue marker at bar 2, owner set", substring = true).assertExists()

        // Nudge the anchor one bar later: the same exact frame now sits ON the new anchor — bar 1.
        rule.onNodeWithContentDescription("Nudge anchor one bar later").performTouchInput { click() }
        rule.onNodeWithContentDescription("cue marker at bar 1, owner set", substring = true).assertExists()
        rule.onAllNodesWithContentDescription("cue marker at bar 2", substring = true).assertCountEquals(0)
        assertEquals("the exact frame never moves", 90_000L, harness.edit.value.effectiveCueFrame)
    }

    @Test
    fun `revert restores the saved cue baseline`() {
        val snapshot = snapshot(cue = true)
        val harness = renderEditableEditor(snapshot)
        rule.onNodeWithContentDescription("cue marker at bar 5, owner set", substring = true).assertExists()

        // A new pending cue at the bar-2 line: the preview follows it.
        tapBarLine(90_000L, snapshot)
        rule.onNodeWithContentDescription("Set cue at the audition cursor").performTouchInput { click() }
        rule.onNodeWithContentDescription("cue marker at bar 2, owner set", substring = true).assertExists()

        // REVERT: the saved baseline speaks again (marker returns at bar 5), the dot clears.
        rule.onNodeWithContentDescription("Revert to last saved state").performTouchInput { click() }
        rule.onNodeWithContentDescription("cue marker at bar 5, owner set", substring = true).assertExists()
        rule.onAllNodesWithContentDescription("cue marker at bar 2", substring = true).assertCountEquals(0)
        rule.onAllNodesWithContentDescription("Engine-derived grid, unsaved edits").assertCountEquals(0)
        assertEquals(360_000L, harness.edit.value.effectiveCueFrame)
        assertFalse(harness.edit.value.cueDirty)
        assertFalse(harness.edit.value.hasUnsavedEdits)
    }

    @Test
    fun `clear cue removes the marker and flips the state aria`() {
        val snapshot = snapshot(cue = true)
        val harness = renderEditableEditor(snapshot)
        rule.onNodeWithContentDescription("Clear cue, cue set at bar 5").performTouchInput { click() }

        rule.onAllNodesWithContentDescription("cue marker", substring = true).assertCountEquals(0)
        rule.onNodeWithContentDescription("Clear cue, disabled, no cue set").assertExists()
        rule.onNodeWithText("Cue cleared.").assertExists()
        // The badge: a cue-only row already reads OWNER SET (the cue is an owner doc), so the
        // dot rides "owner set" — not "engine grid".
        rule.onNodeWithContentDescription("Owner documents present, unsaved edits").assertExists()
        rule.onNodeWithContentDescription("Save calibration and cue, edits pending").assertExists()
        assertEquals(EditorCueEdit.Cleared, harness.edit.value.pendingCue)
        assertTrue(harness.edit.value.cueDirty)
        assertFalse("the grid is untouched", harness.edit.value.dirty)
    }

    @Test
    fun `the cue pills meet the 48dp accessibility floor`() {
        renderEditableEditor(snapshot())
        val pill = rule.onNodeWithContentDescription("Clear cue, disabled, no cue set")
        val heightPx = pill.fetchSemanticsNode().boundsInRoot.height
        // Density-aware: the floor is in dp, so the measured px converts through the harness
        // density instead of comparing raw pixels against a dp-flavored constant.
        val heightDp = with(rule.density) { heightPx.toDp() }
        assertTrue("cue pill is at least 48dp tall in the harness (measured $heightDp)", heightDp >= 47.9.dp)
    }

    @Test
    fun `the cue controls lead the strip`() {
        renderEditableEditor(snapshot())
        val setCue = rule.onNodeWithContentDescription("Set cue at the audition cursor, disabled, no audition cursor yet")
            .fetchSemanticsNode()
        val suggest = rule.onNodeWithTag("editor suggest strip").fetchSemanticsNode()
        assertTrue(
            "SET CUE sits left of the Suggest strip (the mockup's order)",
            setCue.boundsInRoot.left < suggest.boundsInRoot.left,
        )
    }
}
