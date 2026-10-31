package com.ocbpautomixer.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.Density
import com.ocbpautomixer.core.audio.DeckTransportState
import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.DeckState
import com.ocbpautomixer.core.core.EqState
import com.ocbpautomixer.core.core.Command
import com.ocbpautomixer.core.core.ControlId
import com.ocbpautomixer.core.core.EqBand
import com.ocbpautomixer.core.audio.GainRamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import kotlin.math.roundToInt

private typealias Interactions = MixerFixtureEvents

/**
 * Approved Fold7 control relayout: REAL renderer constraints, not a large Box in the default
 * 1024x768 scene. These tests were added and run against the unchanged baseline first.
 *
 * Fixtures are client areas AFTER platform-owned insets. The Windows 852x883 unfolded and
 * 970x443 folded defaults include the real view selector; the 600x800 comparison models Android
 * with no selector. Both modes and font scales 1.0/1.3 run at density 1, with the narrow cases
 * repeated at density 1.5. They are not physical Fold7 measurements.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(Parameterized::class)
class MixerLayoutTest(private val fixture: ViewportFixture) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun fixtures(): List<Array<ViewportFixture>> = buildList {
            for (auto in listOf(true, false)) {
                for (fontScale in listOf(1f, 1.3f)) {
                    add(arrayOf(ViewportFixture(852, 883, MixerViewState.UNFOLDED, true, auto, fontScale)))
                    add(arrayOf(ViewportFixture(600, 800, MixerViewState.UNFOLDED, false, auto, fontScale)))
                    add(arrayOf(ViewportFixture(970, 443, MixerViewState.FOLDED, true, auto, fontScale)))
                    add(arrayOf(ViewportFixture(600, 800, MixerViewState.UNFOLDED, false, auto, fontScale, 1.5f)))
                }
            }
        }
    }

    private val deck1 = loadedDeck(DeckId.DECK_1)
    private val deck2 = loadedDeck(DeckId.DECK_2)
    private val waveform = List(160) { (it % 13 + 1) / 13f }
    private var controlCapColor = Color.Unspecified

    private fun inViewport(block: suspend SkikoComposeUiTest.() -> Unit) {
        runSkikoComposeUiTest(
            size = Size((fixture.widthDp * fixture.dpDensity).roundToInt().toFloat(),
                (fixture.heightDp * fixture.dpDensity).roundToInt().toFloat()),
            density = Density(fixture.dpDensity, fixture.fontScale),
            block = block,
        )
    }

    @Composable
    private fun RenderMixer(
        first: DeckState = deck1,
        second: DeckState = deck2,
        bins: List<Float>? = waveform,
        events: Interactions = Interactions(),
        auto: Boolean = fixture.auto,
        master: Float = 0.8f,
        xf: Float = 0.5f,
    ) {
        MixerFixture(fixture, first, second, bins, events, auto, master, xf) { controlCapColor = it }
    }

    @Test
    fun rendererRootAndCompleteNormalControlsAreContained() = inViewport {
        setContent { RenderMixer() }
        assertRealViewport()
        for (deck in visibleDecks()) {
            val jog = onNodeWithContentDescription("Jog, Deck $deck").dpBounds()
            assertSize("Deck $deck jog", jog, 64f, 64f)
            assertContained("Deck $deck jog", jog)
            for (direction in listOf("slower", "faster")) {
                val nudge = onNodeWithContentDescription("Jog $direction, Deck $deck").dpBounds()
                assertSize("Deck $deck $direction nudge", nudge, 48f, 48f)
                assertContained("Deck $deck $direction nudge", nudge)
                assertDisjoint("nudge/jog", jog, nudge)
            }
            val state = if (deck == 1) deck1 else deck2
            val gain = onNodeWithContentDescription("Deck $deck gain, 50 percent").dpBounds()
            assertSize("gain hit/travel", gain, 48f, 120f)
            assertContained("gain", gain)
            for (band in listOf("bass", "mid", "treble")) {
                val fader = onNodeWithContentDescription("Deck $deck $band EQ, 50 percent").dpBounds()
                assertSize("$band hit/travel", fader, 48f, 120f)
                assertContained(band, fader)
            }
            val tempo = onNodeWithContentDescription("Deck $deck tempo, ${if (deck == 1) "+3" else "-3"} percent").dpBounds()
            assertSize("vertical tempo hit/travel", tempo, 48f, 120f)
            assertContained("tempo", tempo)
            val progress = onNodeWithContentDescription(progressDescription(state)).dpBounds()
            assertSize("progress hit", progress, progress.width, 48f)
            assertContained("progress", progress)
            assertDisjoint("progress/jog", progress, jog)
            if (!fixture.auto) {
                val startStop = onNodeWithContentDescription(if (deck == 1) "Stop Deck 1" else "Start Deck 2").dpBounds()
                val cue = onNodeWithContentDescription("Deck $deck cue, press and hold to play from cue point").dpBounds()
                for ((label, bounds) in listOf("start/stop" to startStop, "cue" to cue)) {
                    assertSize(label, bounds, 48f, 48f)
                    assertContained(label, bounds)
                    assertDisjoint("$label/jog", bounds, jog)
                    for (direction in listOf("slower", "faster")) {
                        assertDisjoint("$label/nudge", bounds, onNodeWithContentDescription("Jog $direction, Deck $deck").dpBounds())
                    }
                }
                assertDisjoint("manual buttons", startStop, cue)
            }
        }
        if (fixture.auto) {
            for (label in listOf("Pause", "Skip", "Stop")) {
                val button = onNodeWithContentDescription(label).dpBounds()
                assertSize("shared $label", button, 48f, 48f)
                assertContained("shared $label", button)
            }
        }
        assertDeckScopedBounds()
        saveViewportEvidence()
    }

    @Test
    fun timerIsBetweenDeckIdAndIndependentSyncWithCompactToolbarSeparation() = inViewport {
        setContent { RenderMixer() }
        assertRealViewport()
        for (deck in visibleDecks()) {
            val label = onNodeWithText("DECK $deck", useUnmergedTree = true).dpBounds()
            val timer = onNodeWithText(if (deck == 1) "2:05 / 7:43" else "0:37 / 5:19", useUnmergedTree = true).dpBounds()
            val sync = onNodeWithContentDescription("Deck $deck sync indicator, ${if (deck == 1) "165" else "155"} BPM, inaccurate").dpBounds()
            assertTrue("timer must be horizontally between deck id and SYNC: $label $timer $sync",
                label.right <= timer.left && timer.right <= sync.left)
            assertEquals("header timer stays on the header centreline", sync.center.y, timer.center.y, 1f)
            assertContained("header timer", timer)
            if (fixture.viewState == MixerViewState.UNFOLDED) {
                val toolbar = onNodeWithTag("Mixer toolbar").dpBounds()
                val header = onNodeWithTag("Deck $deck header").dpBounds()
                assertEquals("toolbar-to-header gap is UiSpacing.S1 (baseline had 32dp stacked deck padding)", 4f, header.top - toolbar.bottom, 1f)
            }
        }
    }

    @Test
    fun distinctTempoBandHasMatchingSeparatingGapAndPlusAboveMinus() = inViewport {
        setContent { RenderMixer() }
        assertRealViewport()
        val plusNodes = onAllNodesWithText("+0.1", useUnmergedTree = true).fetchSemanticsNodes().sortedBy { it.boundsInRoot.left }
        val minusNodes = onAllNodesWithText("\u22120.1", useUnmergedTree = true).fetchSemanticsNodes().sortedBy { it.boundsInRoot.left }
        assertEquals(visibleDecks().size, plusNodes.size)
        assertEquals(visibleDecks().size, minusNodes.size)
        for (deck in visibleDecks()) {
            val gain = onNodeWithContentDescription("Deck $deck gain, 50 percent").dpBounds()
            val bass = onNodeWithContentDescription("Deck $deck bass EQ, 50 percent").dpBounds()
            val hf = onNodeWithContentDescription("Deck $deck treble EQ, 50 percent").dpBounds()
            val tempo = onNodeWithContentDescription("Deck $deck tempo, ${if (deck == 1) "+3" else "-3"} percent").dpBounds()
            assertTrue("tempo must be right of HF", tempo.left >= hf.right)
            assertEquals("gain/EQ and HF/tempo use the same separating gap", bass.left - gain.right, tempo.left - hf.right, 1f)
            assertEquals("separating gap is UiSpacing.S4", 16f, tempo.left - hf.right, 1f)
            assertEquals("tempo and EQ tracks share their top", hf.top, tempo.top, 1f)
            val plus = onNodeWithTag("Deck $deck tempo plus", useUnmergedTree = true).dpBounds()
            val minus = onNodeWithTag("Deck $deck tempo minus", useUnmergedTree = true).dpBounds()
            assertSize("plus hit", plus, 48f, 48f)
            assertSize("minus hit", minus, 48f, 48f)
            assertContained("plus", plus)
            assertContained("minus", minus)
            assertEquals("bumps share one lane", plus.center.x, minus.center.x, 1f)
            assertTrue("+0.1 must be above -0.1", plus.bottom <= minus.top)
            assertTrue("bumps stay within the right-hand tempo lane", plus.left >= tempo.left && minus.left >= tempo.left)
        }
    }

    @Test
    fun drawnCapsAreDiscreteAndMasterReadoutIsInsideOutlinedKnob() = inViewport {
        setContent { RenderMixer() }
        assertRealViewport()
        for (deck in visibleDecks()) {
            for (label in listOf("gain", "bass EQ", "mid EQ", "treble EQ")) {
                val hit = onNodeWithContentDescription("Deck $deck $label, 50 percent")
                val cap = capPixelBounds(hit)
                assertSize("$label capsule layout", onNodeWithTag("Deck $deck $label cap", useUnmergedTree = true).dpBounds(), 18f, 26f)
                assertPixelCapSize("$label actual drawn capsule", cap, 18f, 26f)
                assertEquals("half-value capsule is centred in 120dp travel", 60f, cap.center.y, 1f)
            }
        }
        if (fixture.viewState == MixerViewState.UNFOLDED) {
            val crossfader = onNodeWithContentDescription("Crossfader, 50 percent")
            val cap = capPixelBounds(crossfader)
            assertSize("crossfader capsule layout", onNodeWithTag("Crossfader cap", useUnmergedTree = true).dpBounds(), 24f, 30f)
            assertPixelCapSize("actual crossfader traveling cap", cap, 24f, 30f)
            assertEquals("centred crossfader cap", crossfader.dpBounds().width / 2f, cap.center.x, 1f)
            val knob = onNodeWithContentDescription("Master volume, 8.0").dpBounds()
            assertSize("master knob", knob, 48f, 48f)
            val readout = onNodeWithText("8.0", useUnmergedTree = true).dpBounds()
            assertTrue("small numeric readout must be INSIDE the knob: $knob $readout", contains(knob, readout))
            val label = onNodeWithText("MASTER", useUnmergedTree = true).dpBounds()
            assertTrue("MASTER sits beneath the knob", label.top >= knob.bottom)
        }
    }

    @Test
    fun headerSelectionAndSyncRemainIndependentPointerAndAccessibilityActions() = inViewport {
        val events = Interactions()
        setContent { RenderMixer(events = events) }
        for (deck in visibleDecks()) {
            onNodeWithTag("Deck $deck header", useUnmergedTree = true).performTouchInput { click(Offset(20f * density, center.y)) }
            if (fixture.viewState == MixerViewState.UNFOLDED) {
                val selectedBefore = events.selected.toList()
                val syncedBefore = events.synced.toList()
                val loadedBefore = events.loaded.toList()
                val jogsBefore = events.jogs.toList()
                onNodeWithTag("Deck $deck header", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick) { assertTrue(it()) }
                assertEquals("direct header OnClick selects exactly this deck", selectedBefore + deckId(deck), events.selected)
                assertEquals(syncedBefore, events.synced)
                assertEquals(loadedBefore, events.loaded)
                assertEquals(jogsBefore, events.jogs)
            } else {
                assertTrue("folded header remains inert", !onNodeWithTag("Deck $deck header", useUnmergedTree = true)
                    .fetchSemanticsNode().config.contains(SemanticsActions.OnClick))
            }
            val selections = events.selected.toList()
            onNodeWithTag("Deck $deck sync", useUnmergedTree = true).performTouchInput { click() }
            assertEquals("SYNC pointer tap must not aim the header transport", selections, events.selected)
            onNodeWithTag("Deck $deck sync", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick) { it() }
            assertEquals("SYNC accessibility action must not aim the header transport", selections, events.selected)
        }
        assertEquals(if (fixture.viewState == MixerViewState.UNFOLDED) visibleDecks().flatMap { listOf(deckId(it), deckId(it)) } else emptyList<DeckId>(), events.selected)
        assertEquals(visibleDecks().flatMap { listOf(deckId(it), deckId(it)) }, events.synced)
        assertTrue(events.tempos.isEmpty() && events.jogs.isEmpty() && events.loaded.isEmpty())
        if (fixture.selector) {
            onNodeWithText("Unfolded").performClick()
            onNodeWithText("Folded").performClick()
            assertEquals("the existing Windows selector callbacks stay intact", listOf(MixerViewState.UNFOLDED, MixerViewState.FOLDED), events.views)
        }
    }

    @Test
    fun deckScopedBumpsKeepExactDeltasAndStateDrivesReadoutAndCaps() = inViewport {
        val first = mutableStateOf(deck1)
        val second = mutableStateOf(deck2)
        val events = Interactions().apply {
            onBump = { id, delta ->
                val target = if (id == DeckId.DECK_1) first else second
                target.value = target.value.copy(tempo = (target.value.tempo + delta).coerceIn(Command.TEMPO_MIN, Command.TEMPO_MAX))
            }
        }
        setContent { RenderMixer(first.value, second.value, events = events) }
        val initialCap = onNodeWithTag("Deck 1 tempo cap", useUnmergedTree = true).dpBounds()
        onNodeWithTag("Deck 1 tempo plus", useUnmergedTree = true).performTouchInput { click() }
        onNodeWithTag("Deck 1 tempo readout", useUnmergedTree = true).assertTextEquals("+4.0%")
        assertEquals(listOf(DeckId.DECK_1 to 0.01f), events.bumps)
        assertEquals("other deck tempo must stay untouched", 0.97f, second.value.tempo, 0.0001f)
        val increasedCap = onNodeWithTag("Deck 1 tempo cap", useUnmergedTree = true).dpBounds()
        assertTrue("a state-driven tempo increase moves the capsule UP", increasedCap.top < initialCap.top)
        if (fixture.viewState == MixerViewState.UNFOLDED) {
            onNodeWithTag("Deck 2 tempo minus", useUnmergedTree = true).performTouchInput { click() }
            onNodeWithTag("Deck 2 tempo readout", useUnmergedTree = true).assertTextEquals("-4.0%")
            assertEquals(DeckId.DECK_2 to -0.01f, events.bumps.last())
            assertEquals(1.04f, first.value.tempo, 0.0001f)
        } else {
            onNodeWithTag("Deck 2 tempo group", useUnmergedTree = true).assertDoesNotExist()
        }
        onNodeWithTag("Deck 1 tempo minus", useUnmergedTree = true).performTouchInput { click() }
        onNodeWithTag("Deck 1 tempo readout", useUnmergedTree = true).assertTextEquals("+3.0%")
        assertEquals(DeckId.DECK_1 to -0.01f, events.bumps.last())
        val calls = events.bumps.size
        runOnIdle { first.value = first.value.copy(tempo = 0.98f) }
        onNodeWithTag("Deck 1 tempo readout", useUnmergedTree = true).assertTextEquals("-2.0%")
        assertEquals("readback must never synthesize another command", calls, events.bumps.size)
        runOnIdle { first.value = first.value.copy(tempo = Command.TEMPO_MAX) }
        onNodeWithTag("Deck 1 tempo plus", useUnmergedTree = true).performTouchInput { click() }
        onNodeWithTag("Deck 1 tempo readout", useUnmergedTree = true).assertTextEquals("+11.1%")
        assertEquals("callback still carries the unchanged delta at the limit", DeckId.DECK_1 to 0.01f, events.bumps.last())
        assertEquals(Command.TEMPO_MAX, first.value.tempo, 0.0001f)
        assertTrue("bumps must not route into Load, jog, or slider callbacks", events.loaded.isEmpty() && events.jogs.isEmpty() && events.tempos.isEmpty())
    }

    @Test
    fun relocatedGainAndEqKeepRelativeGesturesAndOnlyTheirDeckCallbacksFire() = inViewport {
        val events = Interactions()
        setContent { RenderMixer(events = events) }
        for (deck in visibleDecks()) {
            onNodeWithTag("Deck $deck gain", useUnmergedTree = true).performTouchInput {
                down(center); up(); down(center); up()
            }
            assertEquals("gain double-tap retains its full-cut toggle", deckId(deck) to 0f, events.gains.last())
            onNodeWithTag("Deck $deck bass EQ", useUnmergedTree = true).performTouchInput {
                down(center); up(); down(center); up()
            }
            assertEquals(Triple(deckId(deck), EqBand.BASS, 0f), events.eq.last())
            onNodeWithTag("Deck $deck mid EQ", useUnmergedTree = true).performTouchInput {
                down(Offset(center.x, 80f * density))
                moveBy(Offset(0f, -24f * density))
                up()
            }
            assertEquals(deckId(deck), events.eq.last().first)
            assertEquals(EqBand.MID, events.eq.last().second)
            assertEquals("EQ keeps full accumulated relative movement over 120dp", 0.7f, events.eq.last().third, 0.003f)
        }
        assertEquals(visibleDecks().map(::deckId), events.gains.map { it.first })
        assertTrue("EQ/gain must not touch tempo, jog, Load, seek, or transport", events.tempos.isEmpty() && events.bumps.isEmpty() && events.jogs.isEmpty() && events.loaded.isEmpty() && events.seeks.isEmpty() && events.started.isEmpty())
    }

    @Test
    fun jogTapHoldReleaseAndLoadRemainIsolatedIncludingFoldedLoadNoOp() = inViewport {
        val events = Interactions()
        setContent { RenderMixer(events = events) }
        for (deck in visibleDecks()) {
            val ring = onNodeWithTag("Deck $deck jog", useUnmergedTree = true)
            val beforeLoad = events.loaded.size
            val beforeJog = events.jogs.size
            ring.performTouchInput { click(center) }
            // 23dp is outside the 15dp VISUAL inner ring but inside the unchanged 24dp Load radius.
            ring.performTouchInput { click(Offset(center.x + 23f * density, center.y)) }
            onNodeWithTag("Deck $deck load", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick) { it() }
            assertEquals("Load never nudges phase", beforeJog, events.jogs.size)
            assertEquals("folded Load remains a no-op at the MixerScreen policy boundary", beforeLoad + if (fixture.viewState == MixerViewState.UNFOLDED) 3 else 0, events.loaded.size)
            ring.performTouchInput { click(Offset(center.x - 28f * density, center.y)) }
            assertEquals(deckId(deck) to -0.01f, events.jogs.last())
            ring.performTouchInput { click(Offset(center.x + 28f * density, center.y)) }
            assertEquals(deckId(deck) to 0.01f, events.jogs.last())
            onNodeWithTag("Deck $deck jog slower", useUnmergedTree = true).performTouchInput { click() }
            assertEquals(deckId(deck) to -0.01f, events.jogs.last())
            onNodeWithTag("Deck $deck jog faster", useUnmergedTree = true).performTouchInput { click() }
            assertEquals(deckId(deck) to 0.01f, events.jogs.last())
            assertNudgeHold("Deck $deck jog", deckId(deck), 0.01f, events, ringOffset = 28f)
            assertNudgeHold("Deck $deck jog slower", deckId(deck), -0.01f, events)
        }
        assertTrue("phase-only jog gestures never call tempo, bumps, seek, or transport", events.tempos.isEmpty() && events.bumps.isEmpty() && events.seeks.isEmpty() && events.started.isEmpty())
    }

    @Test
    fun headerAndProgressShareScrubPreviewAndSeekExactlyOnceOnRelease() = inViewport {
        val total = 48_000L * 120L
        val first = mutableStateOf(deck1.copy(positionFrames = 48_000L * 12L, totalFrames = total))
        val events = Interactions().apply {
            onSeek = { id, frame -> if (id == DeckId.DECK_1) first.value = first.value.copy(positionFrames = frame) }
        }
        setContent { RenderMixer(first.value, events = events) }
        val progress = onNodeWithTag("Deck 1 progress", useUnmergedTree = true)
        progress.performTouchInput { down(Offset(width * 0.5f, center.y)) }
        onNodeWithTag("Deck 1 timer", useUnmergedTree = true).assertTextEquals("1:00 / 2:00")
        assertProgressFraction(1, 0.5f)
        assertTrue("press only previews; it must not seek", events.seeks.isEmpty())
        runOnIdle { first.value = first.value.copy(positionFrames = 48_000L * 45L) }
        onNodeWithTag("Deck 1 timer", useUnmergedTree = true).assertTextEquals("1:00 / 2:00")
        assertProgressFraction(1, 0.5f)
        progress.performTouchInput { moveTo(Offset(width * 0.75f, center.y)) }
        onNodeWithTag("Deck 1 timer", useUnmergedTree = true).assertTextEquals("1:30 / 2:00")
        assertProgressFraction(1, 0.75f)
        assertTrue("drag only previews; it must not seek", events.seeks.isEmpty())
        progress.performTouchInput { up() }
        onNodeWithTag("Deck 1 timer", useUnmergedTree = true).assertTextEquals("1:30 / 2:00")
        assertEquals(listOf(DeckId.DECK_1 to total * 3L / 4L), events.seeks)
        onAllNodesWithText("1:30 / 2:00", useUnmergedTree = true).assertCountEquals(1)

        progress.performTouchInput { click(Offset(width * 0.25f, center.y)) }
        onNodeWithTag("Deck 1 timer", useUnmergedTree = true).assertTextEquals("0:30 / 2:00")
        assertProgressFraction(1, 0.25f)
        assertEquals("a tap also seeks once on release", 2, events.seeks.size)
        assertEquals(DeckId.DECK_1 to total / 4L, events.seeks.last())

        progress.performTouchInput {
            down(center)
            moveTo(Offset(-width * 0.25f, center.y))
        }
        onNodeWithTag("Deck 1 timer", useUnmergedTree = true).assertTextEquals("0:00 / 2:00")
        assertProgressFraction(1, 0f)
        assertEquals(2, events.seeks.size)
        progress.performTouchInput { up() }
        assertEquals(DeckId.DECK_1 to 0L, events.seeks.last())
        progress.performTouchInput {
            down(center)
            moveTo(Offset(width * 1.25f, center.y))
        }
        onNodeWithTag("Deck 1 timer", useUnmergedTree = true).assertTextEquals("2:00 / 2:00")
        assertProgressFraction(1, 1f)
        progress.performTouchInput { up() }
        assertEquals("right overshoot seeks the exact decoded duration", DeckId.DECK_1 to total, events.seeks.last())
        assertEquals(4, events.seeks.size)
        assertTrue(events.loaded.isEmpty() && events.selected.isEmpty() && events.synced.isEmpty() && events.jogs.isEmpty())
    }

    @Test
    fun headerClampsNegativeAndOvershootPositionsAndUnknownDurationDisablesSeek() = inViewport {
        val first = mutableStateOf(deck1.copy(totalFrames = 48_000L * 120L, positionFrames = Long.MAX_VALUE))
        val events = Interactions()
        setContent { RenderMixer(first.value, events = events) }
        onNodeWithTag("Deck 1 timer", useUnmergedTree = true).assertTextEquals("2:00 / 2:00")
        assertProgressFraction(1, 1f)
        runOnIdle { first.value = first.value.copy(positionFrames = -48_000L) }
        onNodeWithTag("Deck 1 timer", useUnmergedTree = true).assertTextEquals("0:00 / 2:00")
        assertProgressFraction(1, 0f)
        runOnIdle { first.value = first.value.copy(totalFrames = 0L, positionFrames = 48_000L * 5L) }
        onNodeWithTag("Deck 1 timer", useUnmergedTree = true).assertTextEquals("0:05 / --:--")
        assertProgressFraction(1, 0f)
        onNodeWithTag("Deck 1 progress", useUnmergedTree = true).performTouchInput { click() }
        assertTrue("unknown duration is not seekable", events.seeks.isEmpty())
        runOnIdle { first.value = first.value.copy(totalFrames = -1L, positionFrames = -48_000L) }
        onNodeWithTag("Deck 1 timer", useUnmergedTree = true).assertTextEquals("0:00 / --:--")
        onNodeWithTag("Deck 1 progress", useUnmergedTree = true).performTouchInput { click() }
        assertTrue("non-positive duration stays unseekable", events.seeks.isEmpty())
        // Losing duration during a held scrub must clear its preview, not invent a release seek.
        runOnIdle { first.value = first.value.copy(totalFrames = 48_000L * 120L, positionFrames = 48_000L * 10L) }
        onNodeWithTag("Deck 1 progress", useUnmergedTree = true).performTouchInput { down(Offset(width * 0.75f, center.y)) }
        onNodeWithTag("Deck 1 timer", useUnmergedTree = true).assertTextEquals("1:30 / 2:00")
        runOnIdle { first.value = first.value.copy(totalFrames = 0L) }
        onRoot().performTouchInput { up() }
        onNodeWithTag("Deck 1 timer", useUnmergedTree = true).assertTextEquals("0:10 / --:--")
        assertProgressFraction(1, 0f)
        assertTrue("duration-change cancellation must not commit a stale scrub", events.seeks.isEmpty())
    }

    private fun SkikoComposeUiTest.assertProgressFraction(deck: Int, fraction: Float) {
        val track = onNodeWithTag("Deck $deck progress track", useUnmergedTree = true).dpBounds()
        val fill = onNodeWithTag("Deck $deck progress fill", useUnmergedTree = true).dpBounds()
        assertEquals("header and progress project the same source-frame preview", track.width * fraction, fill.width, 1f)
    }

    @Test
    fun stateDrivenCapsKeepExactGeometryAndFullEndpointVisibilityWithAutomationReadback() = inViewport {
        val first = mutableStateOf(deck1)
        val second = mutableStateOf(deck2)
        val xf = mutableStateOf(0.5f)
        val master = mutableStateOf(0.8f)
        setContent { RenderMixer(first.value, second.value, xf = xf.value, master = master.value) }
        for (fraction in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
            runOnIdle {
                val tempo = Command.TEMPO_MIN + fraction * (Command.TEMPO_MAX - Command.TEMPO_MIN)
                first.value = first.value.copy(gain = fraction, eq = EqState(fraction, fraction, fraction), tempo = tempo)
                second.value = second.value.copy(gain = fraction, eq = EqState(fraction, fraction, fraction), tempo = tempo)
                xf.value = fraction
                master.value = fraction
            }
            for (deck in visibleDecks()) {
                for (label in listOf("gain", "bass EQ", "mid EQ", "treble EQ", "tempo")) {
                    val hit = onNodeWithTag("Deck $deck $label", useUnmergedTree = true).dpBounds()
                    val cap = onNodeWithTag("Deck $deck $label cap", useUnmergedTree = true).dpBounds()
                    assertSize("$label cap at $fraction", cap, 18f, 26f)
                    assertEquals("caps track live values while clamping their edges", (120f * (1f - fraction) - 13f).coerceIn(0f, 94f), cap.top - hit.top, 1f)
                    assertTrue("caps remain fully visible at both endpoints", contains(hit, cap))
                }
                val readout = onNodeWithTag("Deck $deck tempo readout", useUnmergedTree = true).textLayout()
                assertEquals("tabular signed-percent readout", "tnum", readout.layoutInput.style.fontFeatureSettings)
                assertTrue("signed-percent readout fits its tempo lane at ${fixture.fontScale}, fraction=$fraction text=${readout.layoutInput.text}",
                    !readout.hasVisualOverflow && readout.multiParagraph.intrinsics.maxIntrinsicWidth <= 48f * fixture.dpDensity + 0.5f)
            }
            if (fixture.viewState == MixerViewState.UNFOLDED) {
                val hit = onNodeWithTag("Crossfader", useUnmergedTree = true).dpBounds()
                val track = onNodeWithTag("Crossfader track", useUnmergedTree = true).dpBounds()
                val cap = onNodeWithTag("Crossfader cap", useUnmergedTree = true).dpBounds()
                assertSize("crossfader hit", hit, hit.width, 48f)
                assertSize("crossfader drawn track", track, hit.width, 30f)
                assertSize("crossfader traveling cap", cap, 24f, 30f)
                assertEquals("crossfader live-value cap position", (hit.width * fraction - 12f).coerceIn(0f, hit.width - 24f), cap.left - hit.left, 1f)
                assertTrue("crossfader full endpoint cap visibility", contains(hit, cap))
                assertEquals("cap and track vertical alignment", track.center.y, cap.center.y, 1f)
                val knob = onNodeWithTag("Master knob", useUnmergedTree = true).dpBounds()
                val readout = onNodeWithTag("Master readout", useUnmergedTree = true)
                readout.assertTextEquals(when (fraction) { 0f -> "0.0"; 0.25f -> "2.5"; 0.5f -> "5.0"; 0.75f -> "7.5"; else -> "10.0" })
                assertTrue("actual 0..10 readout stays inside knob", contains(knob, readout.dpBounds()))
            }
        }
        runOnIdle {
            first.value = first.value.copy(
                gain = 1f,
                positionFrames = 4_800_000L,
                gainEnvelope = GainRamp(0L, 9_600_000L, 0f, 1f),
                automationEngaged = first.value.automationEngaged + (ControlId.GAIN to true) + (ControlId.TEMPO to true),
            )
        }
        val gain = onNodeWithTag("Deck 1 gain", useUnmergedTree = true)
        assertTrue("gain readback still carries its live automation flag", gain.fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single().contains("50 percent, automation engaged"))
        assertEquals("automation reads the live envelope, not held gain=1", 47f, onNodeWithTag("Deck 1 gain cap", useUnmergedTree = true).dpBounds().top - gain.dpBounds().top, 1f)
        assertTrue("tempo flag remains authoritative", onNodeWithTag("Deck 1 tempo", useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single().contains("automation engaged"))
        runOnIdle { first.value = first.value.copy(automationEngaged = first.value.automationEngaged + (ControlId.GAIN to false)) }
        assertEquals("manual gain ignores the envelope and reflects held state", 0f, onNodeWithTag("Deck 1 gain cap", useUnmergedTree = true).dpBounds().top - gain.dpBounds().top, 1f)
    }

    @Test
    fun controlModeGatingAndCueCancellationKeepExistingTransportRouting() = inViewport {
        val auto = mutableStateOf(fixture.auto)
        val first = mutableStateOf(deck1)
        val second = mutableStateOf(deck2)
        val events = Interactions().apply {
            onToggle = { auto.value = !auto.value }
            onCueDown = { id ->
                val target = if (id == DeckId.DECK_1) first else second
                target.value = target.value.copy(cueHeld = true)
            }
            onCueUp = { id ->
                val target = if (id == DeckId.DECK_1) first else second
                target.value = target.value.copy(cueHeld = false)
            }
        }
        setContent { RenderMixer(first.value, second.value, events = events, auto = auto.value) }
        fun setMode(engaged: Boolean) {
            if (auto.value == engaged) return
            if (fixture.viewState == MixerViewState.UNFOLDED) {
                onNodeWithText("AUTO MIX").performSemanticsAction(SemanticsActions.OnClick) { it() }
            } else {
                runOnIdle { auto.value = engaged } // Folded deliberately has no toolbar toggle.
            }
        }
        fun assertMode(engaged: Boolean) {
            for (deck in visibleDecks()) {
                onAllNodesWithTag("Deck $deck manual transport", useUnmergedTree = true).assertCountEquals(if (engaged) 0 else 1)
            }
            onAllNodesWithText("16").assertCountEquals(if (engaged && fixture.viewState == MixerViewState.UNFOLDED) 1 else 0)
            for (label in listOf("Pause", "Skip", "Stop")) {
                onNodeWithContentDescription(label).let { if (engaged) it.assertExists() else it.assertDoesNotExist() }
            }
        }
        assertMode(auto.value)
        setMode(true)
        assertMode(true)
        onNodeWithContentDescription("Pause").performTouchInput { click() }
        onNodeWithContentDescription("Skip").performTouchInput { click() }
        onNodeWithContentDescription("Stop").performTouchInput { click() }
        assertEquals("one shared skip in either view", 1, events.skips)
        assertEquals(if (fixture.viewState == MixerViewState.FOLDED) 1 else 0, events.directPlay)
        assertEquals(if (fixture.viewState == MixerViewState.FOLDED) 1 else 0, events.directStop)
        assertEquals(if (fixture.viewState == MixerViewState.UNFOLDED) 1 else 0, events.sharedPlay)
        assertEquals(if (fixture.viewState == MixerViewState.UNFOLDED) 1 else 0, events.sharedStop)
        setMode(false)
        assertMode(false)
        for (deck in visibleDecks()) {
            onNodeWithContentDescription(if (deck == 1) "Stop Deck 1" else "Start Deck 2").performTouchInput { click() }
        }
        assertEquals(visibleDecks().map(::deckId), events.started)
        onNodeWithTag("Deck 1 cue", useUnmergedTree = true).performTouchInput { down(center) }
        runOnIdle { assertTrue("CUE held is state-driven", first.value.cueHeld) }
        assertEquals(listOf(DeckId.DECK_1), events.cuePressed)
        assertTrue("held CUE has not released yet", events.cueReleased.isEmpty())
        setMode(true) // Removal must invoke the original finally/onCueReleased path.
        assertMode(true)
        onRoot().performTouchInput { up() }
        runOnIdle { assertTrue("mode-change cancellation clears CUE held", !first.value.cueHeld) }
        assertEquals("CUE removal releases exactly once", listOf(DeckId.DECK_1), events.cueReleased)
    }

    @Test
    fun masterAndCrossfaderKeepTheirGestureUnitsAndStateDrivenReadback() = inViewport {
        val events = Interactions()
        val master = mutableStateOf(0.5f)
        val xf = mutableStateOf(0.5f)
        setContent { RenderMixer(events = events, master = master.value, xf = xf.value) }
        if (fixture.viewState == MixerViewState.FOLDED) {
            onNodeWithTag("Master knob", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag("Crossfader", useUnmergedTree = true).assertDoesNotExist()
            return@inViewport
        }
        val knob = onNodeWithTag("Master knob", useUnmergedTree = true)
        knob.performTouchInput {
            down(center)
            moveBy(Offset(20f * density, 0f))
            moveBy(Offset(10f * density, 0f))
            up()
        }
        assertEquals("master retains fixed 160dp relative gain", 0.5f + 30f / 160f, events.masters.last(), 0.003f)
        onNodeWithTag("Master readout", useUnmergedTree = true).assertTextEquals("5.0")
        runOnIdle { master.value = events.masters.last() }
        onNodeWithTag("Master readout", useUnmergedTree = true).assertTextEquals("6.9")
        assertTrue("master readout remains small and internal", contains(knob.dpBounds(), onNodeWithTag("Master readout", useUnmergedTree = true).dpBounds()))
        val crossfader = onNodeWithTag("Crossfader", useUnmergedTree = true)
        crossfader.performTouchInput {
            down(Offset(width * 0.8f, center.y))
            moveBy(Offset(20f * density, 0f))
            moveBy(Offset(10f * density, 0f))
            up()
        }
        assertEquals("crossfader retains fixed 160dp relative gain at every call-site width", 0.5f + 30f / 160f, events.crossfaders.last(), 0.003f)
        val hit = crossfader.dpBounds()
        var cap = onNodeWithTag("Crossfader cap", useUnmergedTree = true).dpBounds()
        assertEquals("before committed readback the cap retains authoritative 0.5 state", hit.center.x, cap.center.x, 1f)
        runOnIdle { xf.value = events.crossfaders.last() }
        cap = onNodeWithTag("Crossfader cap", useUnmergedTree = true).dpBounds()
        assertEquals(hit.width * xf.value - 12f, cap.left - hit.left, 1f)
        crossfader.performTouchInput { click(Offset(width * 0.95f, center.y)) }
        assertEquals("tap-to-set still uses the ACTUAL track width", 0.95f, events.crossfaders.last(), 0.003f)
        knob.performTouchInput {
            down(center)
            up()
            down(center)
            up()
        }
        assertEquals("master double-tap still cuts to zero", 0f, events.masters.last(), 0.0001f)
        runOnIdle { master.value = 0f }
        knob.performTouchInput {
            down(center)
            up()
            down(center)
            up()
        }
        assertEquals("master remembers the last real non-zero value", 0.5f + 30f / 160f, events.masters.last(), 0.003f)
    }

    private fun SkikoComposeUiTest.assertNudgeHold(tag: String, id: DeckId, delta: Float, events: Interactions, ringOffset: Float = 0f) {
        mainClock.autoAdvance = false
        try {
            val before = events.jogs.size
            val node = onNodeWithTag(tag, useUnmergedTree = true)
            node.performTouchInput { down(Offset(center.x + ringOffset * density, center.y)) }
            mainClock.advanceTimeByFrame()
            assertEquals("one immediate nudge on press", before + 1, events.jogs.size)
            mainClock.advanceTimeBy(240)
            assertEquals("no hold repeat before the initial delay", before + 1, events.jogs.size)
            mainClock.advanceTimeBy(360)
            assertTrue("holding repeats correction after 300ms", events.jogs.size >= before + 4)
            assertTrue(events.jogs.drop(before).all { it == id to delta })
            node.performTouchInput { up() }
            mainClock.advanceTimeByFrame()
            val atRelease = events.jogs.size
            mainClock.advanceTimeBy(500)
            assertEquals("release cancels ALL repeated correction", atRelease, events.jogs.size)
        } finally {
            mainClock.autoAdvance = true
        }
    }

    @Test
    fun coldDecksKeepPlaceholdersAndCompleteDisabledManualControls() = inViewport {
        val events = Interactions()
        setContent { RenderMixer(DeckState(DeckId.DECK_1), DeckState(DeckId.DECK_2), bins = null, events = events) }
        assertRealViewport()
        assertDeckScopedBounds()
        onAllNodesWithText("0:00 / --:--", useUnmergedTree = true).assertCountEquals(visibleDecks().size)
        for (deck in visibleDecks()) {
            onNodeWithTag("Deck $deck waveform", useUnmergedTree = true).assertDoesNotExist()
            if (!fixture.auto) {
                onNodeWithContentDescription("Start Deck $deck, no track loaded").performTouchInput { click() }
                onNodeWithContentDescription("Deck $deck cue, no track loaded").performTouchInput { click() }
            }
        }
        assertTrue("Cold manual controls remain inert", events.started.isEmpty() && events.cuePressed.isEmpty() && events.cueReleased.isEmpty())
    }

    @Test
    fun analysisPendingHasNoInventedBpmOrWaveformAndDoesNotWaitToRender() = inViewport {
        val events = Interactions()
        val first = deck1.copy(bpm = null, beatGrid = null, statusMessage = Command.ANALYZING_MESSAGE, transportState = DeckTransportState.PAUSED)
        val second = deck2.copy(bpm = null, beatGrid = null, statusMessage = Command.ANALYZING_MESSAGE)
        setContent { RenderMixer(first, second, bins = null, events = events) }
        assertRealViewport()
        assertDeckScopedBounds()
        for (deck in visibleDecks()) {
            onNodeWithTag("Deck $deck waveform", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithContentDescription("Deck $deck sync indicator, no BPM resolved, no BPM").assertExists()
            if (!fixture.auto) {
                onNodeWithContentDescription("Start Deck $deck, still detecting tempo").performTouchInput { click() }
                onNodeWithContentDescription("Deck $deck cue, still detecting tempo").performTouchInput { click() }
            }
        }
        assertTrue("Pending analysis does not enable manual controls", events.started.isEmpty() && events.cuePressed.isEmpty() && events.cueReleased.isEmpty())
    }

    @Test
    fun resolvedNullWaveformKeepsTheSameHitGeometryAndSingleLineMetadata() = inViewport {
        setContent { RenderMixer(bins = null) }
        assertRealViewport()
        assertDeckScopedBounds()
        for (deck in visibleDecks()) {
            onNodeWithTag("Deck $deck waveform", useUnmergedTree = true).assertDoesNotExist()
            val timer = onNodeWithTag("Deck $deck timer", useUnmergedTree = true).textLayout()
            assertEquals("header timer is a single line", 1, timer.lineCount)
            assertTrue("normal-duration header timer must not ellipsize", !timer.hasVisualOverflow)
            assertEquals("tabular header time", "tnum", timer.layoutInput.style.fontFeatureSettings)
            val title = onNode(hasText(deck1.nowPlayingTitle!!) and hasAnyAncestor(hasTestTag("Deck $deck column")), useUnmergedTree = true).textLayout()
            assertEquals("long title never wraps", 1, title.lineCount)
            val meta = onNode(hasText("${deck1.nowPlayingArtist} · 160 bpm") and hasAnyAncestor(hasTestTag("Deck $deck column")), useUnmergedTree = true).textLayout()
            assertEquals("long metadata never wraps", 1, meta.lineCount)
        }
    }

    /** All real hit/visual bounds, including containment within the OWN deck, not only the root. */
    private fun SkikoComposeUiTest.assertDeckScopedBounds() {
        onAllNodesWithText("TEMPO", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("T", useUnmergedTree = true).assertCountEquals(visibleDecks().size)
        for (deck in visibleDecks()) {
            val outer = onNodeWithTag("Deck $deck column", useUnmergedTree = true).dpBounds()
            assertContained("deck $deck column", outer)
            val header = onNodeWithTag("Deck $deck header", useUnmergedTree = true).dpBounds()
            val progress = onNodeWithTag("Deck $deck progress", useUnmergedTree = true).dpBounds()
            val jog = onNodeWithTag("Deck $deck jog", useUnmergedTree = true).dpBounds()
            val cluster = onNodeWithTag("Deck $deck jog cluster", useUnmergedTree = true).dpBounds()
            val load = onNodeWithTag("Deck $deck load", useUnmergedTree = true).dpBounds()
            assertSize("header touch band", header, header.width, 48f)
            assertSize("progress touch band", progress, progress.width, 48f)
            assertSize("full circular jog", jog, 64f, 64f)
            assertSize("intrinsic jog cluster", cluster, 192f, 64f)
            assertSize("Load hit diameter", load, 48f, 48f)
            assertTrue("48dp Load hit fits inside the 64dp jog", contains(jog, load))
            for ((label, bounds) in listOf("header" to header, "progress" to progress, "jog" to jog, "jog cluster" to cluster)) {
                assertTrue("$fixture $label stays wholly within its own deck: $bounds $outer", contains(outer, bounds))
            }
            assertDisjoint("header/progress", header, progress)
            assertDisjoint("progress/jog cluster", progress, cluster)
            val faders = listOf("gain", "bass EQ", "mid EQ", "treble EQ", "tempo").map { name ->
                val hit = onNodeWithTag("Deck $deck $name", useUnmergedTree = true).dpBounds()
                assertSize("$name hit/travel", hit, 48f, 120f)
                assertTrue("$fixture $name stays wholly within its own deck", contains(outer, hit))
                assertDisjoint("$name/header", hit, header)
                assertDisjoint("$name/progress", hit, progress)
                assertDisjoint("$name/jog cluster", hit, cluster)
                val cap = onNodeWithTag("Deck $deck $name cap", useUnmergedTree = true).dpBounds()
                assertSize("$name cap", cap, 18f, 26f)
                assertTrue("$name cap is fully visible at its value", contains(hit, cap))
                val track = onNodeWithTag("Deck $deck $name track", useUnmergedTree = true).dpBounds()
                assertSize("$name track", track, if (name == "tempo") 8f else 22f, 120f)
                hit
            }
            val tempoLabel = onNode(hasText("T") and hasAnyAncestor(hasTestTag("Deck $deck tempo group")), useUnmergedTree = true).textLayout()
            assertTrue("$fixture visible T label must fit the 48dp lane (intrinsicWidth=${tempoLabel.multiParagraph.intrinsics.maxIntrinsicWidth}px)",
                tempoLabel.multiParagraph.intrinsics.maxIntrinsicWidth <= 48f * fixture.dpDensity + 0.5f)
            val progressGroup = onNodeWithTag("Deck $deck progress group", useUnmergedTree = true).dpBounds()
            assertTrue("waveform plus progress are wholly contained in their deck", contains(outer, progressGroup))
            assertDisjoint("progress group/header", progressGroup, header)
            assertDisjoint("progress group/jog", progressGroup, cluster)
            faders.forEach { assertDisjoint("progress group/fader", progressGroup, it) }
            faders.forEachIndexed { index, first -> faders.drop(index + 1).forEach { second -> assertDisjoint("fader hits", first, second) } }
            val plus = onNodeWithTag("Deck $deck tempo plus", useUnmergedTree = true).dpBounds()
            val minus = onNodeWithTag("Deck $deck tempo minus", useUnmergedTree = true).dpBounds()
            for ((label, hit) in listOf("plus" to plus, "minus" to minus)) {
                assertSize("$label bump hit", hit, 48f, 48f)
                assertTrue("bump stays wholly within its own deck", contains(outer, hit))
                assertDisjoint("$label bump/progress", hit, progress)
                assertDisjoint("$label bump/jog", hit, cluster)
                faders.forEach { assertDisjoint("bump/fader", hit, it) }
            }
            assertTrue("plus is above minus", plus.bottom <= minus.top)
            if (!fixture.auto) {
                val manual = onNodeWithTag("Deck $deck manual transport", useUnmergedTree = true).dpBounds()
                assertSize("intrinsic manual group", manual, 104f, 48f)
                assertTrue("manual group stays within its own deck", contains(outer, manual))
                assertDisjoint("manual/progress", manual, progress)
                assertDisjoint("manual/jog cluster", manual, cluster)
                faders.forEach { assertDisjoint("manual/fader", manual, it) }
                assertDisjoint("manual/plus", manual, plus)
                assertDisjoint("manual/minus", manual, minus)
            }
        }
        if (fixture.viewState == MixerViewState.UNFOLDED) {
            val first = onNodeWithTag("Deck 1 column", useUnmergedTree = true).dpBounds()
            val second = onNodeWithTag("Deck 2 column", useUnmergedTree = true).dpBounds()
            assertEquals("equal unfolded decks", first.width, second.width, 1f)
            assertDisjoint("unfolded decks", first, second)
            val footer = onNodeWithTag("Mixer footer", useUnmergedTree = true).dpBounds()
            assertContained("footer", footer)
            for (deck in visibleDecks()) {
                assertDisjoint("deck/footer", onNodeWithTag("Deck $deck column", useUnmergedTree = true).dpBounds(), footer)
            }
        }
    }

    private fun SemanticsNodeInteraction.textLayout(): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single()
    }

    private fun SkikoComposeUiTest.saveViewportEvidence() {
        // Fake DeckState/waveform only: no App, controller, decoder, or real playback is started.
        val output = writeMixerScreenshot(captureToImage(), "fold7-mixer-${fixture.widthDp}x${fixture.heightDp}-${fixture.viewState.name.lowercase()}-${if (fixture.auto) "auto" else "manual"}-font${fixture.fontScale}-density${fixture.dpDensity}.png")
        val header = onNodeWithTag("Deck 1 header", useUnmergedTree = true).dpBounds()
        val timer = onNodeWithTag("Deck 1 timer", useUnmergedTree = true).dpBounds()
        val gain = onNodeWithTag("Deck 1 gain", useUnmergedTree = true).dpBounds()
        val hf = onNodeWithTag("Deck 1 treble EQ", useUnmergedTree = true).dpBounds()
        val tempo = onNodeWithTag("Deck 1 tempo", useUnmergedTree = true).dpBounds()
        val jog = onNodeWithTag("Deck 1 jog", useUnmergedTree = true).dpBounds()
        val progress = onNodeWithTag("Deck 1 progress", useUnmergedTree = true).dpBounds()
        println("VIEWPORT $fixture pixels=${(fixture.widthDp * fixture.dpDensity).roundToInt()}x${(fixture.heightDp * fixture.dpDensity).roundToInt()} header=$header timer=$timer gain=$gain hf=$hf tempo=$tempo progress=$progress jog=$jog screenshot=${output.name}")
        println("TEST_JVM java.home=${System.getProperty("java.home")} java.version=${System.getProperty("java.version")}")
    }


    private fun SkikoComposeUiTest.assertRealViewport() {
        val image = captureToImage()
        assertEquals("renderer pixel width", (fixture.widthDp * fixture.dpDensity).roundToInt(), image.width)
        assertEquals("renderer pixel height", (fixture.heightDp * fixture.dpDensity).roundToInt(), image.height)
        assertEquals("content density", fixture.dpDensity, onNodeWithTag("viewport").fetchSemanticsNode().layoutInfo.density.density, 0.001f)
        assertEquals("content font scale", fixture.fontScale, onNodeWithTag("viewport").fetchSemanticsNode().layoutInfo.density.fontScale, 0.001f)
        assertSize("actual renderer root", onRoot(useUnmergedTree = true).dpBounds(), fixture.widthDp.toFloat(), fixture.heightDp.toFloat())
        assertSize("fillMaxSize viewport", onNodeWithTag("viewport").dpBounds(), fixture.widthDp.toFloat(), fixture.heightDp.toFloat())
    }

    /** Unclipped layout bounds expose even partially clipped/squeezed controls. Values are dp. */
    private fun SemanticsNodeInteraction.dpBounds(): Rect = fetchSemanticsNode().let {
        // The scene's synthetic root reports density 1 even when its content has another density;
        // use un-clipped PIXEL position/size and the explicitly verified fixture density for both.
        Rect(it.positionInRoot, Size(it.size.width.toFloat(), it.size.height.toFloat())).toDpRect()
    }

    private fun Rect.toDpRect() = Rect(left / fixture.dpDensity, top / fixture.dpDensity, right / fixture.dpDensity, bottom / fixture.dpDensity)

    private fun assertContained(label: String, bounds: Rect) {
        assertTrue("$fixture $label must be COMPLETELY within the client area, got $bounds",
            bounds.width > 0f && bounds.height > 0f && contains(Rect(0f, 0f, fixture.widthDp.toFloat(), fixture.heightDp.toFloat()), bounds))
    }

    private fun contains(outer: Rect, inner: Rect) = inner.left >= outer.left - 0.5f && inner.top >= outer.top - 0.5f &&
        inner.right <= outer.right + 0.5f && inner.bottom <= outer.bottom + 0.5f

    private fun assertSize(label: String, bounds: Rect, width: Float, height: Float) {
        assertEquals("$fixture $label width: $bounds", width, bounds.width, 1f)
        assertEquals("$fixture $label height: $bounds", height, bounds.height, 1f)
    }

    private fun assertPixelCapSize(label: String, bounds: Rect, width: Float, height: Float) {
        // Rounded tips are anti-aliased rather than EXACT ControlCap colour. Tagged layout bounds
        // above prove full geometry; pixel bounds independently reject a fill bar (baseline red).
        assertEquals("$fixture $label drawn width", width, bounds.width, 2f)
        assertEquals("$fixture $label drawn height", height, bounds.height, 2f)
    }

    private fun assertDisjoint(label: String, first: Rect, second: Rect) {
        assertTrue("$fixture $label must not overlap: $first $second",
            first.right <= second.left || second.right <= first.left || first.bottom <= second.top || second.bottom <= first.top)
    }

    /** Checks actual rendered cap pixels, so this already detects the baseline value-fill bars. */
    private fun SkikoComposeUiTest.capPixelBounds(hit: SemanticsNodeInteraction): Rect {
        val pixels = captureToImage(hit.fetchSemanticsNode()).toPixelMap()
        var left = pixels.width
        var top = pixels.height
        var right = -1
        var bottom = -1
        for (y in 0 until pixels.height) {
            for (x in 0 until pixels.width) {
                if (pixels[x, y].toArgb() == controlCapColor.toArgb()) {
                    left = minOf(left, x)
                    top = minOf(top, y)
                    right = maxOf(right, x)
                    bottom = maxOf(bottom, y)
                }
            }
        }
        assertTrue("$fixture cap must be visible", right >= left && bottom >= top)
        return Rect(left.toFloat(), top.toFloat(), (right + 1).toFloat(), (bottom + 1).toFloat()).toDpRect()
    }

    private fun visibleDecks() = if (fixture.viewState == MixerViewState.UNFOLDED) listOf(1, 2) else listOf(1)

    private fun deckId(number: Int) = if (number == 1) DeckId.DECK_1 else DeckId.DECK_2

    private fun progressDescription(state: DeckState) = if (state.id == DeckId.DECK_1) "Track progress, 2:05 of 7:43" else "Track progress, 0:37 of 5:19"

    private fun loadedDeck(id: DeckId) = mixerFixtureDeck(id)
}

data class ViewportFixture(
    val widthDp: Int,
    val heightDp: Int,
    val viewState: MixerViewState,
    val selector: Boolean,
    val auto: Boolean,
    val fontScale: Float,
    val dpDensity: Float = 1f,
) {
    override fun toString() = "${widthDp}x${heightDp}dp-$viewState-${if (selector) "Windows" else "Android-no-selector"}-${if (auto) "AUTO" else "manual"}-font$fontScale-density$dpDensity"
}
