package com.ocbpautomixer.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.DeckState
import com.ocbpautomixer.core.core.EqBand
import com.ocbpautomixer.core.core.EqState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Story 2.21 (AC-9): gesture tests proving tap-to-set jumps to the tapped absolute position on
 * all three components — MasterVolumeFader and Crossfader directly, and the private `EqFader`
 * (plus TempoSlider) through the public [DeckColumn] surface — and that a drag past
 * touch-slop stays relative to the pre-drag value. TempoSlider's drag-only contract is
 * also asserted: a plain tap on its track must deliver NO value (AC-6/AC-9c).
 *
 * Uses the Compose Desktop UI-test harness (`compose.desktop.uiTestJUnit4`) driving real pointer
 * events through `performTouchInput` against the Skiko renderer.
 */
class FaderTapToSetTest {

    @get:Rule
    val rule = createComposeRule()

    @Test
    fun masterVolumeFader_tapUnderSlop_setsAbsolutePosition() {
        val values = mutableListOf<Float>()
        rule.setContent {
            MasterVolumeFader(value = 0f, onValueChange = { values += it })
        }
        rule.onNodeWithContentDescription("Master volume, 0 percent")
            .performTouchInput {
                // Track is 120dp tall. Tap at 30dp down => value = 1 - (30/120) = 0.75.
                down(Offset(center.x, 30f * density))
                up()
            }
        rule.onNodeWithContentDescription("Master volume, 0 percent")
            .performTouchInput {
                // Tap at 90dp down => value = 1 - (90/120) = 0.25.
                down(Offset(center.x, 90f * density))
                up()
            }
        rule.waitForIdle()
        assertEquals("Each tap must deliver a value exactly once", 2, values.size)
        assertEquals("Tap-to-set jumps to the tapped absolute position", 0.75f, values[0], 0.02f)
        assertEquals("Tap-to-set jumps to the tapped absolute position", 0.25f, values[1], 0.02f)
    }

    @Test
    fun crossfader_tapUnderSlop_setsAbsolutePosition() {
        val values = mutableListOf<Float>()
        rule.setContent {
            Crossfader(value = 0f, onValueChange = { values += it })
        }
        rule.onNodeWithContentDescription("Crossfader, 0 percent")
            .performTouchInput {
                // Track is 160dp wide. Tap at 40dp from the left => value = 40/160 = 0.25.
                down(Offset(40f * density, center.y))
                up()
            }
        rule.onNodeWithContentDescription("Crossfader, 0 percent")
            .performTouchInput {
                // Tap at 120dp from the left => value = 120/160 = 0.75.
                down(Offset(120f * density, center.y))
                up()
            }
        rule.waitForIdle()
        assertEquals("Each tap must deliver a value exactly once", 2, values.size)
        assertEquals("Tap-to-set jumps to the tapped absolute position", 0.25f, values[0], 0.02f)
        assertEquals("Tap-to-set jumps to the tapped absolute position", 0.75f, values[1], 0.02f)
    }

    @Test
    fun masterVolumeFader_dragPastSlop_movesRelativeToPreDragValue() {
        val values = mutableListOf<Float>()
        rule.setContent {
            MasterVolumeFader(value = 0.5f, onValueChange = { values += it })
        }
        var expected = -1f
        rule.onNodeWithContentDescription("Master volume, 50 percent")
            .performTouchInput {
                // Start at value 0.5 (track 50% down = 60dp from top). Drag UP by 20dp then 10dp
                // (total 30dp > 8dp slop) => value = 0.5 + 30/120 = 0.75.
                val startY = 60f * density
                expected = 0.5f + 30f / 120f
                down(Offset(center.x, startY))
                moveBy(Offset(0f, -20f * density))
                moveBy(Offset(0f, -10f * density))
                up()
            }
        rule.waitForIdle()
        assertTrue("Drag past slop must deliver at least one value", values.isNotEmpty())
        assertEquals("Drag moves relative to the pre-drag value, never snaps to touch-down point",
            expected, values.last(), 0.05f)
        // AC-2: none of the delivered drag values may equal the tap-down position (1 - 60/120),
        // proving the drag is relative to the pre-drag value and never re-snaps to the touch point.
        val touchDownPosition = 1f - 60f / 120f
        assertTrue("Drag must never deliver the raw touch-down position",
            values.none { kotlin.math.abs(it - touchDownPosition) < 0.001f })
    }

    // EqFader is private inside DeckColumn.kt; its taps are exercised through the public
    // DeckColumn surface (all three bands share this single composable, AC-4).
    @Test
    fun eqFader_tapUnderSlop_setsAbsolutePosition() {
        val values = mutableListOf<Float>()
        rule.setContent {
            Box(Modifier.width(300.dp).height(720.dp)) {
                DeckColumn(
                    deckId = DeckId.DECK_1,
                    state = DeckState(id = DeckId.DECK_1, eq = EqState(bass = 0.5f)),
                    isLive = true,
                    onLoad = {},
                    onEqChanged = { band, v -> if (band == EqBand.BASS) values.add(v) },
                    onGainChanged = {},
                    onTempoChanged = {},
                    onSpeedBump = {},
                    onJogNudge = {},
                    onSeekRequested = {},
                    mixWindowBars = 16,
                )
            }
        }
        var expected = -1f
        rule.onNodeWithContentDescription("Deck 1 bass EQ, 50 percent")
            .performTouchInput {
                // Track is 120dp tall. Tap at 90dp down from the top => value = 1 - (90/120).
                val tapY = 90f * density
                expected = 1f - tapY / (120f * density)
                down(Offset(center.x, tapY))
                up()
            }
        rule.waitForIdle()
        assertEquals("EQ tap must deliver a value exactly once", 1, values.size)
        assertEquals("EQ tap-to-set jumps to the tapped absolute position", expected, values[0], 0.02f)
    }

    // Story 2.21 second-pass review (patch): EqFaderRow's three bands (bass/mid/treble) are each
    // independently wired at their own call site (own value/automationEngaged/onValueChange/
    // contentDescriptionLabel) even though they share this one EqFader composable - testing bass
    // alone would miss a copy-paste slip at another band's call site. Covers treble too.
    @Test
    fun eqFader_treble_tapUnderSlop_setsAbsolutePosition() {
        val values = mutableListOf<Float>()
        rule.setContent {
            Box(Modifier.width(300.dp).height(720.dp)) {
                DeckColumn(
                    deckId = DeckId.DECK_1,
                    state = DeckState(id = DeckId.DECK_1, eq = EqState(treble = 0.5f)),
                    isLive = true,
                    onLoad = {},
                    onEqChanged = { band, v -> if (band == EqBand.TREBLE) values.add(v) },
                    onGainChanged = {},
                    onTempoChanged = {},
                    onSpeedBump = {},
                    onJogNudge = {},
                    onSeekRequested = {},
                    mixWindowBars = 16,
                )
            }
        }
        var expected = -1f
        rule.onNodeWithContentDescription("Deck 1 treble EQ, 50 percent")
            .performTouchInput {
                // Track is 120dp tall. Tap at 30dp down from the top => value = 1 - (30/120).
                val tapY = 30f * density
                expected = 1f - tapY / (120f * density)
                down(Offset(center.x, tapY))
                up()
            }
        rule.waitForIdle()
        assertEquals("Treble EQ tap must deliver a value exactly once", 1, values.size)
        assertEquals("Treble EQ tap-to-set jumps to the tapped absolute position", expected, values[0], 0.02f)
    }

    // AC-9c: TempoSlider keeps its drag-only (no tap-to-jump) contract — a plain tap on its track
    // must deliver no tempo value at all.
    @Test
    fun tempoSlider_tapUnderSlop_deliversNoValue() {
        val tempoValues = mutableListOf<Float>()
        rule.setContent {
            Box(Modifier.width(300.dp).height(720.dp)) {
                DeckColumn(
                    deckId = DeckId.DECK_1,
                    state = DeckState(id = DeckId.DECK_1, tempo = 1.0f),
                    isLive = true,
                    onLoad = {},
                    onEqChanged = { _, _ -> },
                    onGainChanged = {},
                    onTempoChanged = { tempoValues.add(it) },
                    onSpeedBump = {},
                    onJogNudge = {},
                    onSeekRequested = {},
                    mixWindowBars = 16,
                )
            }
        }
        rule.onNodeWithContentDescription("Deck 1 tempo, +0 percent")
            .performTouchInput {
                down(center)
                up()
            }
        rule.waitForIdle()
        assertTrue("TempoSlider must not deliver a value on a plain tap", tempoValues.isEmpty())
    }

    @Test
    fun crossfader_dragPastSlop_movesRelativeToPreDragValue() {
        val values = mutableListOf<Float>()
        rule.setContent {
            Crossfader(value = 0f, onValueChange = { values += it })
        }
        rule.onNodeWithContentDescription("Crossfader, 0 percent")
            .performTouchInput {
                // Down at 30dp from the left (a tap there would give 30/160 = 0.1875). Drag right
                // +50dp then +30dp, both past the 8dp slop => value = 0 + 80/160 = 0.5.
                down(Offset(30f * density, center.y))
                moveBy(Offset(50f * density, 0f))
                moveBy(Offset(30f * density, 0f))
                up()
            }
        rule.waitForIdle()
        assertTrue("Crossfader drag past slop must deliver at least one value", values.isNotEmpty())
        assertEquals("Crossfader drag moves relative to the pre-drag value",
            0.5f, values.last(), 0.05f)
        // AC-2: none of the delivered values may equal the tap-down position (30/160), proving the
        // drag is relative to the pre-drag value and never re-snaps to the touch point.
        val touchDownPosition = 30f / 160f
        assertTrue("Crossfader drag must never deliver the raw touch-down position",
            values.none { kotlin.math.abs(it - touchDownPosition) < 0.001f })
    }

    @Test
    fun eqFader_dragPastSlop_movesRelativeToPreDragValue() {
        val values = mutableListOf<Float>()
        rule.setContent {
            Box(Modifier.width(300.dp).height(720.dp)) {
                DeckColumn(
                    deckId = DeckId.DECK_1,
                    state = DeckState(id = DeckId.DECK_1, eq = EqState(bass = 0f)),
                    isLive = true,
                    onLoad = {},
                    onEqChanged = { band, v -> if (band == EqBand.BASS) values.add(v) },
                    onGainChanged = {},
                    onTempoChanged = {},
                    onSpeedBump = {},
                    onJogNudge = {},
                    onSeekRequested = {},
                    mixWindowBars = 16,
                )
            }
        }
        rule.onNodeWithContentDescription("Deck 1 bass EQ, 0 percent")
            .performTouchInput {
                // Down at 100dp down from the top (a tap there would give 1 - 100/120 = 0.1667).
                // Drag UP: -30dp then -20dp (past the 8dp slop) => value = 0 + 50/120 = 0.4167.
                down(Offset(center.x, 100f * density))
                moveBy(Offset(0f, -30f * density))
                moveBy(Offset(0f, -20f * density))
                up()
            }
        rule.waitForIdle()
        assertTrue("EQ drag past slop must deliver at least one value", values.isNotEmpty())
        assertEquals("EQ drag moves relative to the pre-drag value",
            50f / 120f, values.last(), 0.05f)
        // AC-2: none of the delivered values may equal the tap-down position, proving the drag is
        // relative to the pre-drag value and never re-snaps to the touch point.
        val touchDownPosition = 1f - 100f / 120f
        assertTrue("EQ drag must never deliver the raw touch-down position",
            values.none { kotlin.math.abs(it - touchDownPosition) < 0.001f })
    }

    // Story 2.26 review patch: the gain fader is an EqFader-shell (same dual-gesture contract as
    // the EQ bands) — tap-to-set and relative-drag are asserted explicitly so the gesture
    // contract is covered, not just assumed by construction (blind-hunter finding).
    @Test
    fun gainFader_tapUnderSlop_setsAbsolutePosition() {
        val values = mutableListOf<Float>()
        rule.setContent {
            Box(Modifier.width(300.dp).height(720.dp)) {
                DeckColumn(
                    deckId = DeckId.DECK_1,
                    state = DeckState(id = DeckId.DECK_1, gain = 0.5f),
                    isLive = true,
                    onLoad = {},
                    onEqChanged = { _, _ -> },
                    onGainChanged = { values.add(it) },
                    onTempoChanged = {},
                    onSpeedBump = {},
                    onJogNudge = {},
                    onSeekRequested = {},
                    mixWindowBars = 16,
                )
            }
        }
        var expected = -1f
        rule.onNodeWithContentDescription("Deck 1 gain, 50 percent")
            .performTouchInput {
                // Gain fader shell uses the same 120dp-tall track. Tap at 90dp down from the top
                // => value = 1 - (90/120) = 0.25.
                val tapY = 90f * density
                expected = 1f - tapY / (120f * density)
                down(Offset(center.x, tapY))
                up()
            }
        rule.waitForIdle()
        assertEquals("Gain tap must deliver a value exactly once", 1, values.size)
        assertEquals("Gain tap-to-set jumps to the tapped absolute position", expected, values[0], 0.02f)
    }

    @Test
    fun gainFader_dragPastSlop_movesRelativeToPreDragValue() {
        val values = mutableListOf<Float>()
        rule.setContent {
            Box(Modifier.width(300.dp).height(720.dp)) {
                DeckColumn(
                    deckId = DeckId.DECK_1,
                    state = DeckState(id = DeckId.DECK_1, gain = 0f),
                    isLive = true,
                    onLoad = {},
                    onEqChanged = { _, _ -> },
                    onGainChanged = { values.add(it) },
                    onTempoChanged = {},
                    onSpeedBump = {},
                    onJogNudge = {},
                    onSeekRequested = {},
                    mixWindowBars = 16,
                )
            }
        }
        rule.onNodeWithContentDescription("Deck 1 gain, 0 percent")
            .performTouchInput {
                // Down at 100dp down from the top (a tap there would give 1 - 100/120 = 0.1667).
                // Drag UP: -30dp then -20dp (past the 8dp slop) => value = 0 + 50/120 = 0.4167.
                down(Offset(center.x, 100f * density))
                moveBy(Offset(0f, -30f * density))
                moveBy(Offset(0f, -20f * density))
                up()
            }
        rule.waitForIdle()
        assertTrue("Gain drag past slop must deliver at least one value", values.isNotEmpty())
        assertEquals("Gain drag moves relative to the pre-drag value",
            50f / 120f, values.last(), 0.05f)
        // AC-2: none of the delivered values may equal the tap-down position, proving the drag is
        // relative to the pre-drag value and never re-snaps to the touch point.
        val touchDownPosition = 1f - 100f / 120f
        assertTrue("Gain drag must never deliver the raw touch-down position",
            values.none { kotlin.math.abs(it - touchDownPosition) < 0.001f })
    }
}
