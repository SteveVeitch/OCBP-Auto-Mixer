package com.ocbpautomixer.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.ocbpautomixer.app.ui.UiTheme
import com.ocbpautomixer.core.core.Command
import com.ocbpautomixer.core.core.ControlId
import com.ocbpautomixer.core.core.DeckId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.experimental.runners.Enclosed
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File
import kotlin.math.roundToInt

/** Parent-triaged UI-P01..P09 only. UI-D01..D03 are intentionally not failing test gates here. */
@RunWith(Enclosed::class)
class MixerLayoutBoundaryTest {
    @OptIn(ExperimentalTestApi::class)
    @RunWith(Parameterized::class)
    class Geometry(private val case: MixerBoundaryViewport) {
        companion object {
            @JvmStatic
            @Parameterized.Parameters(name = "{0}")
            fun fixtures(): List<Array<MixerBoundaryViewport>> = buildList {
                for (auto in listOf(true, false)) {
                    for (waveform in listOf(false, true)) {
                        for (width in listOf(552, 568, 580, 588, 592, 596, 600)) {
                            add(arrayOf(MixerBoundaryViewport(ViewportFixture(width, 800, MixerViewState.UNFOLDED, false, auto, 1.3f), waveform, "P01")))
                        }
                        for (width in listOf(736, 740, 741, 742, 751, 752, 756)) {
                            add(arrayOf(MixerBoundaryViewport(ViewportFixture(width, 608, MixerViewState.UNFOLDED, false, auto, 1.3f), waveform, "P02")))
                        }
                        for (width in listOf(640, 700, 701, 759, 760, 761, 970)) {
                            add(arrayOf(MixerBoundaryViewport(ViewportFixture(width, 443, MixerViewState.FOLDED, width >= 759, auto, 1.3f), waveform, "P03")))
                        }
                        for (fixture in listOf(
                            ViewportFixture(600, 800, MixerViewState.UNFOLDED, false, auto, 1.3f, 2.7f),
                            ViewportFixture(740, 608, MixerViewState.UNFOLDED, false, auto, 1.3f, 2.7f),
                            ViewportFixture(852, 883, MixerViewState.UNFOLDED, true, auto, 1.3f, 2.7f),
                            ViewportFixture(970, 443, MixerViewState.FOLDED, true, auto, 1.3f, 2.7f),
                            // At density 2.7 these grant 842px / 844px to the right-side band:
                            // round(312dp)=842 is too small for the native 844px child sum.
                            ViewportFixture(721, 443, MixerViewState.FOLDED, false, auto, 1.3f, 2.7f),
                            ViewportFixture(722, 443, MixerViewState.FOLDED, false, auto, 1.3f, 2.7f),
                        )) {
                            add(arrayOf(MixerBoundaryViewport(fixture, waveform, "P04")))
                        }
                    }
                }
            }
        }

        @Test
        fun nativePixelTargetsAndCompleteControlsFitActualRenderer() = inBoundaryViewport(case.fixture) {
            setContent { MixerFixture(case.fixture, bins = if (case.waveform) mixerFixtureWaveform else null) }
            val image = captureToImage()
            assertEquals(case.fixture.pixelWidth, image.width)
            assertEquals(case.fixture.pixelHeight, image.height)
            val root = onRoot(useUnmergedTree = true).pixels()
            assertEquals(case.fixture.pixelWidth, root.width.toInt())
            assertEquals(case.fixture.pixelHeight, root.height.toInt())
            val contentDensity = onNodeWithTag("viewport").fetchSemanticsNode().layoutInfo.density
            assertEquals(case.fixture.dpDensity, contentDensity.density, 0.0001f)
            assertEquals(case.fixture.fontScale, contentDensity.fontScale, 0.0001f)
            val hit = case.fixture.px(48)
            val ring = case.fixture.px(64)
            val visibleDecks = if (case.fixture.viewState == MixerViewState.UNFOLDED) listOf(1, 2) else listOf(1)
            onAllNodesWithText("T", useUnmergedTree = true).assertCountEquals(visibleDecks.size)
            onAllNodesWithText("TEMPO", useUnmergedTree = true).assertCountEquals(0)
            for (deck in visibleDecks) {
                val column = node("Deck $deck column")
                val header = node("Deck $deck header")
                val progress = node("Deck $deck progress")
                val jog = node("Deck $deck jog")
                val hf = node("Deck $deck treble EQ")
                val tempo = node("Deck $deck tempo")
                val plus = node("Deck $deck tempo plus")
                val minus = node("Deck $deck tempo minus")
                println("BOUNDARY $case deck=$deck renderer=${image.width}x${image.height} column=$column header=$header hf=$hf tempo=$tempo plus=$plus minus=$minus progress=$progress jog=$jog")
                contained(root, column, "column")
                exactSize(jog, ring, ring, "64dp jog native pixels")
                val targets = mutableListOf<Rect>()
                for (label in listOf("gain", "bass EQ", "mid EQ", "treble EQ", "tempo")) {
                    val target = node("Deck $deck $label")
                    exactSize(target, hit, case.fixture.px(120), "$label native pixel floor")
                    contained(column, target, label)
                    val cap = node("Deck $deck $label cap")
                    exactSize(cap, case.fixture.px(18), case.fixture.px(26), "$label cap")
                    contained(target, cap, "$label full cap")
                    targets += target
                }
                for ((label, target) in listOf("plus" to plus, "minus" to minus)) {
                    exactSize(target, hit, hit, "$label native 48dp hit floor")
                    contained(column, target, label)
                    targets += target
                }
                assertTrue("plus stays above minus", plus.bottom <= minus.top)
                if (case.fixture.widthDp >= 588 || case.fixture.viewState == MixerViewState.FOLDED) {
                    assertTrue("T remains right of HF when the five-rail band fits", tempo.left >= hf.right)
                }
                val cluster = node("Deck $deck jog cluster")
                exactSize(cluster, 2 * hit + ring + 2 * case.fixture.px(16), ring, "intrinsic jog sum, not round(192dp)")
                contained(column, cluster, "complete jog cluster")
                contained(column, header, "header")
                contained(column, node("Deck $deck progress group"), "waveform + progress group")
                exactSize(progress, progress.width.toInt(), hit, "progress hit height")
                exactSize(node("Deck $deck load"), hit, hit, "Load native hit diameter")
                for (direction in listOf("slower", "faster")) {
                    exactSize(node("Deck $deck jog $direction"), hit, hit, "$direction native nudge floor")
                }
                disjoint(progress, cluster, "progress/jog")
                for (target in targets) {
                    disjoint(target, cluster, "fader/bump versus jog")
                    disjoint(target, progress, "fader/bump versus progress")
                }
                targets.forEachIndexed { index, first -> targets.drop(index + 1).forEach { second -> disjoint(first, second, "independent hit targets") } }
                if (!case.fixture.auto) {
                    val manual = node("Deck $deck manual transport")
                    exactSize(manual, 2 * hit + case.fixture.px(8), hit, "native intrinsic manual sum")
                    contained(column, manual, "manual transport")
                    disjoint(manual, cluster, "manual transport/jog")
                    disjoint(manual, progress, "manual transport/progress")
                    val manualAndJog = 2 * hit + case.fixture.px(8) + case.fixture.px(16) +
                        2 * hit + ring + 2 * case.fixture.px(16)
                    if (progress.width >= manualAndJog) {
                        // Odd native diameters centre with at most half a pixel of position rounding;
                        // hit widths/heights above remain exact integer-pixel assertions.
                        assertEquals("native fitting band keeps manual/jog on one row", manual.center.y, cluster.center.y, 0.5f)
                    } else {
                        assertTrue("native non-fitting band wraps, never squeezes", manual.bottom <= cluster.top)
                    }
                }
            }
            if (case.fixture.auto) {
                for (label in listOf("Pause", "Skip", "Stop")) {
                    val button = onNode(androidx.compose.ui.test.hasContentDescription(label)).pixels()
                    exactSize(button, hit, hit, "shared $label")
                    contained(root, button, "shared $label")
                }
            }
            val fixture = case.fixture
            val capture = writeMixerScreenshot(image,
                "boundary-${case.family}-${fixture.widthDp}x${fixture.heightDp}-${fixture.viewState.name.lowercase()}-${if (fixture.auto) "auto" else "manual"}-font${fixture.fontScale}-density${fixture.dpDensity}-${if (fixture.selector) "win" else "no-selector"}-${if (case.waveform) "wave" else "null"}.png")
            println("BOUNDARY_CAPTURE $case file=${capture.absolutePath}")
        }

        private fun SkikoComposeUiTest.node(tag: String) = onNodeWithTag(tag, useUnmergedTree = true).pixels()
        private fun exactSize(rect: Rect, width: Int, height: Int, label: String) {
            assertEquals("$case $label width $rect", width, rect.width.toInt())
            assertEquals("$case $label height $rect", height, rect.height.toInt())
        }
        private fun contained(outer: Rect, inner: Rect, label: String) {
            assertTrue("$case $label COMPLETE containment: $outer $inner", inner.width > 0 && inner.height > 0 &&
                inner.left >= outer.left && inner.top >= outer.top && inner.right <= outer.right && inner.bottom <= outer.bottom)
        }
        private fun disjoint(first: Rect, second: Rect, label: String) {
            assertTrue("$case $label overlap: $first $second", first.right <= second.left || second.right <= first.left || first.bottom <= second.top || second.bottom <= first.top)
        }
    }

    @OptIn(ExperimentalTestApi::class)
    class Behavior {
        @Test
        fun rtlCrossfaderReadbackUsesPhysicalLeftAxisAndTapMath() {
            for (density in listOf(1f, 2.7f)) {
                val fixture = ViewportFixture(500, 220, MixerViewState.UNFOLDED, false, true, 1.3f, density)
                inBoundaryViewport(fixture) {
                    val value = mutableStateOf(0f)
                    val calls = mutableListOf<Float>()
                    setContent {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                            UiTheme {
                                Box(Modifier.fillMaxSize().testTag("viewport")) {
                                    Crossfader(value.value, { calls += it; value.value = it }, Modifier.width(300.dp))
                                }
                            }
                        }
                    }
                    val hit = onNodeWithTag("Crossfader", useUnmergedTree = true)
                    for (fraction in listOf(0f, 0.5f, 1f)) {
                        runOnIdle { value.value = fraction }
                        val bounds = hit.pixels()
                        val cap = onNodeWithTag("Crossfader cap", useUnmergedTree = true).pixels()
                        val capWidth = fixture.px(24)
                        val expectedLeft = (bounds.width * fraction - capWidth / 2f).coerceIn(0f, bounds.width - capWidth).roundToInt()
                        assertEquals("RTL value $fraction still means PHYSICAL left to right", expectedLeft, (cap.left - bounds.left).roundToInt())
                        assertEquals(capWidth, cap.width.toInt())
                        assertEquals(fixture.px(30), cap.height.toInt())
                    }
                    hit.performTouchInput { click(Offset(width * 0.25f, center.y)) }
                    assertEquals("physical quarter-width tap stays 0.25 in RTL", 0.25f, calls.last(), 0.0001f)
                    val afterTap = onNodeWithTag("Crossfader cap", useUnmergedTree = true).pixels()
                    assertTrue("tap readback cap is physically left of centre", afterTap.center.x < hit.pixels().center.x)
                    runOnIdle { value.value = 0.5f }
                    hit.performTouchInput {
                        down(center)
                        moveBy(Offset(20f * density, 0f))
                        moveBy(Offset(12f * density, 0f))
                        up()
                    }
                    assertEquals("RTL does not change fixed 160dp drag gain", 0.7f, calls.last(), 0.003f)
                }
            }
        }

        @Test
        fun horizontalTempoMovementEmitsNoCommandOrAutomationHold() = inBoundaryViewport(
            ViewportFixture(600, 800, MixerViewState.UNFOLDED, false, true, 1.3f),
        ) {
            val first = mutableStateOf(mixerFixtureDeck(DeckId.DECK_1).copy(
                automationEngaged = mixerFixtureDeck(DeckId.DECK_1).automationEngaged + (ControlId.TEMPO to true),
            ))
            val events = MixerFixtureEvents().apply {
                onTempo = { _, value -> first.value = first.value.copy(tempo = value, automationEngaged = first.value.automationEngaged + (ControlId.TEMPO to false)) }
            }
            setContent { MixerFixture(ViewportFixture(600, 800, MixerViewState.UNFOLDED, false, true, 1.3f), first = first.value, events = events) }
            onNodeWithTag("Deck 1 tempo", useUnmergedTree = true).performTouchInput {
                down(center)
                moveBy(Offset(20f * density, 0f))
                moveBy(Offset(10f * density, 0f))
                up()
            }
            assertTrue("orthogonal movement must not dispatch unchanged tempo commands", events.tempos.isEmpty())
            assertTrue("no command means automation stays engaged", first.value.automationEngaged.getValue(ControlId.TEMPO))
        }

        @Test
        fun realVerticalTempoAdjustmentAtLimitStillDispatchesUserInput() = inBoundaryViewport(
            ViewportFixture(600, 800, MixerViewState.UNFOLDED, false, true, 1.3f),
        ) {
            val events = MixerFixtureEvents()
            setContent { MixerFixture(ViewportFixture(600, 800, MixerViewState.UNFOLDED, false, true, 1.3f),
                first = mixerFixtureDeck(DeckId.DECK_1).copy(tempo = Command.TEMPO_MAX), events = events) }
            onNodeWithTag("Deck 1 tempo", useUnmergedTree = true).performTouchInput {
                down(center)
                moveBy(Offset(0f, -30f * density))
                up()
            }
            assertTrue("a genuine vertical user adjustment at a bound must still dispatch", events.tempos.isNotEmpty())
            assertEquals(Command.TEMPO_MAX, events.tempos.last().second, 0f)
        }

        @Test
        fun fractionalDensityFixedRowsAndNudgesRouteOnlyTheirOwnDeck() = inBoundaryViewport(
            ViewportFixture(852, 883, MixerViewState.UNFOLDED, true, false, 1.3f, 2.7f),
        ) {
            val events = MixerFixtureEvents()
            setContent { MixerFixture(ViewportFixture(852, 883, MixerViewState.UNFOLDED, true, false, 1.3f, 2.7f), events = events) }
            onNodeWithTag("Deck 1 jog slower", useUnmergedTree = true).performTouchInput { click() }
            assertEquals(listOf(DeckId.DECK_1 to -0.01f), events.jogs)
            onNodeWithTag("Deck 2 jog faster", useUnmergedTree = true).performTouchInput { click() }
            assertEquals(listOf(DeckId.DECK_1 to -0.01f, DeckId.DECK_2 to 0.01f), events.jogs)
            onNodeWithTag("Deck 2 tempo plus", useUnmergedTree = true).performTouchInput { click() }
            assertEquals(listOf(DeckId.DECK_2 to 0.01f), events.bumps)
            assertTrue(events.loaded.isEmpty() && events.tempos.isEmpty() && events.started.isEmpty() && events.cuePressed.isEmpty())
        }

        @Test
        fun oddDurationAboveDoubleIntegerPrecisionKeepsExactEndpoints() {
            val total = 9_007_199_254_740_993L
            assertEquals(0L, scrubPositionFrames(0f, total))
            assertEquals(total, scrubPositionFrames(1f, total))
            assertEquals(total, scrubPositionFrames(2f, total))
            assertEquals(2_251_799_813_685_248L, scrubPositionFrames(0.25f, total))
            assertEquals(4_503_599_627_370_496L, scrubPositionFrames(0.5f, total))
            assertEquals(6_755_399_441_055_744L, scrubPositionFrames(0.75f, total))
            assertEquals(0L, scrubPositionFrames(Float.NaN, total))
            assertEquals(0L, scrubPositionFrames(Float.POSITIVE_INFINITY, total))
            assertEquals(0L, scrubPositionFrames(1f, 0L))
        }

        @Test
        fun ordinaryCapturePolicyResolvesToIgnoredBuildDirectoryWithoutWriting() {
            val root = mixerProjectRoot()
            assertEquals(File(root, "composeApp/build/mixer-layout-evidence").canonicalFile,
                mixerCaptureDirectory(root, requested = null).canonicalFile)
        }

        @Test
        fun durableCaptureExportMustBeExplicitAndHonorRequestedNewDirectory() {
            val root = mixerProjectRoot()
            val relative = "_bmad-output/test-artifacts/fold7-mixer-post-review-2026-10-31"
            assertEquals(File(root, relative).canonicalFile, mixerCaptureDirectory(root, relative).canonicalFile)
            val absolute = File(root, relative).absolutePath
            assertEquals(File(absolute).canonicalFile, mixerCaptureDirectory(root, absolute).canonicalFile)
        }

        @Test
        fun bothUnfoldedHeadersActivateDirectOnClickWithoutSiblingActions() = inBoundaryViewport(
            ViewportFixture(852, 883, MixerViewState.UNFOLDED, true, false, 1.3f),
        ) {
            val events = MixerFixtureEvents()
            setContent { MixerFixture(ViewportFixture(852, 883, MixerViewState.UNFOLDED, true, false, 1.3f), events = events) }
            for ((number, id) in listOf(1 to DeckId.DECK_1, 2 to DeckId.DECK_2)) {
                runOnIdle { events.selected.clear() }
                onNodeWithTag("Deck $number header", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick) { assertTrue(it()) }
                assertEquals("direct header semantics activates exactly its own deck", listOf(id), events.selected)
                assertTrue(events.synced.isEmpty() && events.loaded.isEmpty() && events.jogs.isEmpty() && events.tempos.isEmpty() && events.started.isEmpty())
            }
        }

        @Test
        fun foldedHeaderHasNoSelectionActionAndPointerRemainsInert() = inBoundaryViewport(
            ViewportFixture(970, 443, MixerViewState.FOLDED, true, true, 1.3f),
        ) {
            val events = MixerFixtureEvents()
            setContent { MixerFixture(ViewportFixture(970, 443, MixerViewState.FOLDED, true, true, 1.3f), events = events) }
            val header = onNodeWithTag("Deck 1 header", useUnmergedTree = true)
            assertFalse("folded header keeps its inert policy", header.fetchSemanticsNode().config.contains(SemanticsActions.OnClick))
            header.performTouchInput { click(Offset(20f * density, center.y)) }
            assertTrue(events.selected.isEmpty() && events.synced.isEmpty() && events.loaded.isEmpty() && events.jogs.isEmpty())
        }
    }
}

data class MixerBoundaryViewport(val fixture: ViewportFixture, val waveform: Boolean, val family: String) {
    override fun toString() = "$family-$fixture-${if (waveform) "waveform" else "null-waveform"}"
}

private val ViewportFixture.pixelWidth get() = (widthDp * dpDensity).roundToInt()
private val ViewportFixture.pixelHeight get() = (heightDp * dpDensity).roundToInt()
private fun ViewportFixture.px(dp: Int) = (dp * dpDensity).roundToInt()
private fun SemanticsNodeInteraction.pixels(): Rect = fetchSemanticsNode().let {
    Rect(it.positionInRoot, Size(it.size.width.toFloat(), it.size.height.toFloat()))
}

@OptIn(ExperimentalTestApi::class)
private fun inBoundaryViewport(fixture: ViewportFixture, block: suspend SkikoComposeUiTest.() -> Unit) =
    runSkikoComposeUiTest(Size(fixture.pixelWidth.toFloat(), fixture.pixelHeight.toFloat()), Density(fixture.dpDensity, fixture.fontScale), block = block)
