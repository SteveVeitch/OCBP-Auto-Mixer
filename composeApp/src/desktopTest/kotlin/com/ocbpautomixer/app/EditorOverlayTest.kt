package com.ocbpautomixer.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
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
import com.ocbpautomixer.app.ui.UiTheme
import com.ocbpautomixer.app.ui.editor.EditorCursor
import com.ocbpautomixer.app.ui.editor.EditorOverlay
import com.ocbpautomixer.app.ui.editor.EditorViewportMath
import com.ocbpautomixer.app.ui.editor.buildEditorSnapshot
import com.ocbpautomixer.core.analysis.AnalysisResult
import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.analysis.OutroAnatomyDoc
import com.ocbpautomixer.core.analysis.PhraseMapDoc
import com.ocbpautomixer.core.audio.DeckTransportState
import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.DeckState
import com.ocbpautomixer.core.core.EqBand
import com.ocbpautomixer.core.metadata.LibraryTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
        rule.onAllNodesWithContentDescription("audition cursor", substring = true).assertCountEquals(0)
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
}
