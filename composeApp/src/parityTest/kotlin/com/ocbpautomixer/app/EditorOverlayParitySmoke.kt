package com.ocbpautomixer.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.percentOffset
import androidx.compose.ui.unit.dp
import com.ocbpautomixer.app.ui.UiTheme
import com.ocbpautomixer.app.ui.editor.EditorCloseOutcome
import com.ocbpautomixer.app.ui.editor.EditorEditState
import com.ocbpautomixer.app.ui.editor.EditorGridElement
import com.ocbpautomixer.app.ui.editor.EditorOverlay
import com.ocbpautomixer.app.ui.editor.EditorSnapshot
import com.ocbpautomixer.app.ui.editor.EditorViewportMath
import com.ocbpautomixer.app.ui.editor.buildEditorSnapshot
import com.ocbpautomixer.app.ui.editor.editorAnchorSelection
import com.ocbpautomixer.app.ui.editor.editorCloseRequest
import com.ocbpautomixer.app.ui.editor.editorCueSetStatus
import com.ocbpautomixer.core.analysis.AnalysisResult
import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.analysis.OwnerCueDoc
import com.ocbpautomixer.core.analysis.SuggestCandidate
import com.ocbpautomixer.core.analysis.SuggestCandidatesDoc
import com.ocbpautomixer.core.audio.DeckTransportState
import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.DeckState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Story 8.7 (AC-6): one shared Compose smoke over the editor's eight user-facing surfaces, run on
 * BOTH targets (this file is compiled into `desktopTest` and `androidInstrumentedTest` through
 * `src/parityTest/kotlin`). Assertions are semantics nodes/text, never pixels — the repo has no
 * pixel-assertion idiom. The richer per-surface coverage lives in `EditorOverlayTest`; this file
 * exists to prove the shared surface renders and behaves identically on Windows and the Fold7.
 */
class EditorOverlayParitySmoke {

    @get:Rule
    val rule = createComposeRule()

    private val totalFrames = 5_000_000L
    private val grid = BeatGrid(0L, 22_500L)

    /** The 231-calibrated fixture: an owner grid two bars later than the committed grid. */
    private fun calibratedSnapshot(): EditorSnapshot {
        val analysis = AnalysisResult(
            analysisVersion = AnalysisResult.CURRENT_VERSION,
            bpm = 176f,
            musicalKey = "8A",
            beatGrid = grid,
            decodedTotalFrames = totalFrames,
            waveformOverview = List(64) { (it % 7 + 1) / 7f },
            ownerGridCalibrationDoc = com.ocbpautomixer.core.analysis.OwnerGridCalibrationDoc.encode(
                com.ocbpautomixer.core.analysis.OwnerGridCalibrationDoc(anchorFrame = 180_000L, intervalFrames = 22_500L),
            ),
            suggestCandidatesDoc = SuggestCandidatesDoc.encode(
                SuggestCandidatesDoc(
                    steadyStartFrame = 90_000L,
                    candidates = listOf(SuggestCandidate(barLineFrame = 360_000L, candidateIndex = 2, relativeMass = 0.6f)),
                ),
            ),
            ownerCueDoc = OwnerCueDoc.encode(OwnerCueDoc(exactFrame = 450_000L, snappedBarFrame = 450_000L, barIndex = 6L)),
        )
        return buildEditorSnapshot(7L, "Barbera", analysis)!!
    }

    /** The 126-uncalibrated fixture: just a committed grid (the cases' control shape). */
    private fun uncalibratedSnapshot(): EditorSnapshot {
        val analysis = AnalysisResult(
            analysisVersion = AnalysisResult.CURRENT_VERSION,
            bpm = 175f,
            musicalKey = "8A",
            beatGrid = grid,
            decodedTotalFrames = totalFrames,
            waveformOverview = List(64) { (it % 5 + 1) / 5f },
        )
        return buildEditorSnapshot(8L, "On The Gas", analysis)!!
    }

    private fun renderEditor(
        snapshot: EditorSnapshot,
        editable: Boolean = false,
        auditionBlocked: Boolean = false,
        onClose: () -> Unit = {},
    ): androidx.compose.runtime.MutableState<EditorEditState> {
        val edit = androidx.compose.runtime.mutableStateOf(EditorEditState.of(snapshot.grid, snapshot.cueFrame))
        rule.setContent {
            UiTheme {
                Box(Modifier.width(900.dp).height(700.dp)) {
                    EditorOverlay(
                        snapshot = snapshot,
                        edit = edit.value,
                        auditionBlocked = auditionBlocked,
                        onSetAnchorFromCursor = { cursor ->
                            editorAnchorSelection(cursor)?.let { edit.value = edit.value.setAnchorToBarLine(it) }
                        },
                        onNudgeBars = { bars -> edit.value = edit.value.nudgeBars(bars, totalFrames) },
                        onRotateHalfBeats = { half -> edit.value = edit.value.rotateHalfBeats(half, totalFrames) },
                        onStretchInterval = { steps -> edit.value = edit.value.stretchInterval(steps) },
                        onRevert = { edit.value = edit.value.reverted() },
                        onAuditionSuggestion = {},
                        onApplySuggestion = { suggestion ->
                            edit.value = edit.value.applySuggestedAnchor(suggestion.frame, totalFrames)
                        },
                        onSetCue = { cursor ->
                            cursor?.let { c ->
                                when (val r = edit.value.setCueAt(c.frame, edit.value.candidateSpan(totalFrames))) {
                                    is com.ocbpautomixer.app.ui.editor.EditorCueSetResult.Applied ->
                                        if (r.edit != edit.value) edit.value = r.edit
                                    com.ocbpautomixer.app.ui.editor.EditorCueSetResult.PreAnchor -> Unit
                                }
                            }
                        },
                        onClose = onClose,
                    )
                }
            }
        }
        return edit
    }

    private fun tapCanvasFraction(fraction: Float) {
        rule.onNodeWithTag("editor canvas").performTouchInput {
            click(percentOffset(fraction, 0.5f))
        }
    }

    // --- AC-6 surfaces -------------------------------------------------------------------------
    //
    // Naming note (2026-12-04, first on-device run of this shared file): these test methods are
    // ALSO compiled into the Fold7 instrumented source set, where D8 refuses method names
    // containing spaces for DEX versions below 040 - and this module's minSdk 23 produces DEX 039.
    // The whole file therefore fails to DEX in `:composeApp:dexBuilderDebugAndroidTest`
    // ("Space characters in SimpleName ... are not allowed prior to DEX version 040") even though
    // it compiles. Backticked human-readable names stay legal on the desktop JVM only, so the
    // surface + intent is carried in each method name as underscores and in the comment above it.
    // Do not reintroduce spaces here.

    @Test
    fun entries_deckEntryEnabled_forAnalyzedFixture_disabledWithMicrocopyWithoutGrid() {
        rule.setContent {
            UiTheme {
                Box(Modifier.width(640.dp).height(760.dp)) {
                    androidx.compose.foundation.layout.Row(Modifier.width(640.dp).height(760.dp)) {
                        Box(Modifier.width(300.dp).height(760.dp)) { EditorParityDeck(DeckId.DECK_1, analyzed = true) }
                        Box(Modifier.width(300.dp).height(760.dp)) { EditorParityDeck(DeckId.DECK_2, analyzed = false) }
                    }
                }
            }
        }
        rule.onNodeWithContentDescription("Edit grid, Deck 1").assertExists()
        rule.onNodeWithContentDescription("Edit grid, Deck 2, analysis incomplete").assertExists()
    }

    @Test
    fun canvas_calibratedSnapshot_namesOwnerGridAndCommittedGhost() {
        renderEditor(calibratedSnapshot())
        rule.onNodeWithContentDescription("Engine grid ghost, hidden").performClick()
        rule.onNodeWithContentDescription("engine grid ghost shown", substring = true).assertExists()
        rule.onNodeWithContentDescription("Bar 1 anchor marker", substring = true).assertExists()
    }

    @Test
    fun primitives_setAsBar1_atBarLineCursor_movesBar1AndLightsDirtyDot() {
        val snapshot = calibratedSnapshot()
        val edit = renderEditor(snapshot)
        val width = rule.onNodeWithTag("editor canvas").fetchSemanticsNode().boundsInRoot.width
        // Tap the fixture's bar-3 line (180_000) at the opening zoom.
        val x = EditorViewportMath.frameToPx(360_000L, snapshot.grid, EditorViewportMath.DEFAULT_PX_PER_BAR)
        tapCanvasFraction(x / width)
        rule.onNodeWithContentDescription("Selected bar line, bar 3").assertExists()
        rule.onNodeWithContentDescription("Set selected bar line as bar 1").performTouchInput { click() }
        assertEquals(360_000L, edit.value.candidateAnchorFrame)
        rule.onNodeWithContentDescription("unsaved edits", substring = true).assertExists()
    }

    @Test
    fun primitives_beatTickCursor_leavesSetAsBar1Disabled() {
        val snapshot = calibratedSnapshot()
        renderEditor(snapshot)
        val width = rule.onNodeWithTag("editor canvas").fetchSemanticsNode().boundsInRoot.width
        val x = EditorViewportMath.frameToPx(22_500L, snapshot.grid, EditorViewportMath.DEFAULT_PX_PER_BAR)
        tapCanvasFraction(x / width)
        rule.onNodeWithContentDescription(
            "Set selected bar line as bar 1, disabled, select a bar line first",
        ).assertExists()
    }

    @Test
    fun suggest_persistedDocumentRendersChips_applyMovesOnlyAnchor() {
        val snapshot = calibratedSnapshot()
        val edit = renderEditor(snapshot)
        rule.onNodeWithText("BAR 3 \u00B7 60%").assertExists()
        rule.onNodeWithText("STEADY START", substring = true).assertExists()
        // UX-DR31 "Suggest proposes": select the bar-3 chip, then APPLY — the anchor moves to the
        // chip's frame as one bar-index nudge and the interval is untouched.
        val intervalBefore = edit.value.candidateIntervalFrames
        rule.onNodeWithContentDescription("Suggestion, bar 3, 60 percent mass").performTouchInput { click() }
        rule.onNodeWithContentDescription("Apply the selected suggestion as bar 1").performTouchInput { click() }
        assertEquals(360_000L, edit.value.candidateAnchorFrame)
        assertEquals(intervalBefore, edit.value.candidateIntervalFrames)
        assertTrue(edit.value.dirty)
    }

    @Test
    fun cue_setCueAtBarLineCursor_showsMarkerFlagAndStatusLine() {
        val snapshot = uncalibratedSnapshot()
        val edit = renderEditor(snapshot)
        val width = rule.onNodeWithTag("editor canvas").fetchSemanticsNode().boundsInRoot.width
        val frame = 270_000L // bar 4 on the 0-anchored 90_000 bar lattice
        tapCanvasFraction(EditorViewportMath.frameToPx(frame, snapshot.grid, EditorViewportMath.DEFAULT_PX_PER_BAR) / width)
        rule.onNodeWithContentDescription("Set cue at the audition cursor").performTouchInput { click() }
        assertEquals(270_000L, edit.value.effectiveCueFrame)
        rule.onNodeWithContentDescription("cue marker at bar 4", substring = true).assertExists()
    }

    @Test
    fun audition_disabledWithoutCursor_showsMidTransitionMicrocopyWhenBlocked() {
        renderEditor(calibratedSnapshot(), auditionBlocked = true)
        rule.onNodeWithContentDescription("Audition, disabled, track mid-transition").assertExists()
        rule.onNodeWithText("Track is mid-transition — audition unavailable.").assertExists()
        rule.onAllNodesWithContentDescription("Audition, plays the track from the audition cursor").assertCountEquals(0)
    }

    @Test
    fun saveRevert_saveAndRevertCarryAria_revertRestoresBaseline() {
        val snapshot = calibratedSnapshot()
        val edit = renderEditor(snapshot)
        rule.onNodeWithContentDescription("Nudge anchor one bar later").performTouchInput { click() }
        rule.onNodeWithContentDescription("Save calibration and cue, edits pending").assertExists()
        rule.onNodeWithContentDescription("Revert to last saved state").performTouchInput { click() }
        rule.onNodeWithContentDescription("Revert to last saved state, disabled, no unsaved edits").assertExists()
        assertTrue(!edit.value.hasUnsavedEdits)
    }

    @Test
    fun foldMidEdit_closeDecisionPromptsOnlyWithUnsavedEdits_appRootWiringDeferred() {
        assertTrue(editorCloseRequest(hasUnsavedEdits = false) is EditorCloseOutcome.CloseSilently)
        assertTrue(editorCloseRequest(hasUnsavedEdits = true) is EditorCloseOutcome.PromptUnsaved)
    }
}

/** A minimal deck column host for the entries surface (mirrors the real DeckColumn wiring). */
@Composable
private fun EditorParityDeck(deckId: DeckId, analyzed: Boolean) {
    DeckColumn(
        deckId = deckId,
        state = DeckState(
            id = deckId,
            tempo = 1f,
            totalFrames = 5_000_000L,
            bpm = if (analyzed) 176f else null,
            beatGrid = if (analyzed) BeatGrid(0L, 22_500L) else null,
            nowPlayingTrackId = if (analyzed) 7L else 8L,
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
        waveform = if (analyzed) listOf(0.5f, 1f, 0.25f, 0.75f) else null,
        showEditorEntry = true,
        onOpenEditor = {},
    )
}
