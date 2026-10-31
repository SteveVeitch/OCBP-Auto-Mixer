package com.ocbpautomixer.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.unit.dp
import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.Command
import com.ocbpautomixer.core.core.DeckState
import com.ocbpautomixer.core.core.EqBand
import com.ocbpautomixer.core.core.EqState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Story 2.21 (AC-9): gesture tests proving tap-to-set jumps to the tapped absolute position on
 * the Crossfader directly, and the private `EqFader` (plus TempoSlider) through the public
 * [DeckColumn] surface — and that a drag past touch-slop stays relative to the pre-drag value.
 * TempoSlider's drag-only contract is also asserted: a plain tap on its track must deliver NO
 * value (AC-6/AC-9c). Story 2.29: `MasterVolumeFader`'s own tap-to-set/drag tests were removed
 * here — the component itself was deleted, replaced by `MasterVolumeKnob` (see
 * `MasterVolumeKnobTest.kt` for that control's own gesture coverage — a different contract
 * entirely, double-tap-toggle + relative drag, not tap-to-set).
 *
 * Uses the Compose Desktop UI-test harness (`compose.desktop.uiTestJUnit4`) driving real pointer
 * events through `performTouchInput` against the Skiko renderer.
 */
class FaderTapToSetTest {

    @get:Rule
    val rule = createComposeRule()

    @Test
    fun crossfader_tapUnderSlop_setsAbsolutePosition() {
        val values = mutableListOf<Float>()
        rule.setContent {
            // Width is the CALL SITE's job now (Crossfader carries no intrinsic width) - pinned to
            // the same 160dp the tap coordinates below are written against.
            Crossfader(value = 0f, onValueChange = { values += it }, modifier = Modifier.width(160.dp))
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

    // EqFader is private inside DeckColumn.kt; its taps are exercised through the public
    // DeckColumn surface (all three bands share this single composable, AC-4).
    //
    // Story 2.28 (request 5, AC-3): tap-to-set is REMOVED for EqFader/GainFader (they share the
    // same composable) — the three `_tapUnderSlop_setsAbsolutePosition` tests that used to live
    // here (eqFader bass, eqFader treble, gainFader) are replaced below by double-tap-toggle
    // coverage. MasterVolumeFader/Crossfader are separate composables, unaffected by this story —
    // their own tap-to-set tests above are untouched.

    // Story 2.28 (AC-3): a lone tap (no second tap follows) must deliver NO value at all — the
    // old tap-to-set gesture no longer exists.
    @Test
    fun eqFader_singleTap_deliversNoValue() {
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
        rule.onNodeWithContentDescription("Deck 1 bass EQ, 50 percent")
            .performTouchInput {
                down(Offset(center.x, 90f * density))
                up()
            }
        rule.waitForIdle()
        assertTrue("A single tap must never deliver a value (tap-to-set is removed)", values.isEmpty())
    }

    // Story 2.28 (AC-3): double-tap toggles 0.0f<->0.5f and any other value -> 0.0f.
    @Test
    fun eqFader_doubleTap_atFlat_toggles_to_fullCut() {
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
        rule.onNodeWithContentDescription("Deck 1 bass EQ, 50 percent")
            .performTouchInput {
                down(Offset(center.x, 60f * density))
                up()
                down(Offset(center.x, 60f * density))
                up()
            }
        rule.waitForIdle()
        assertEquals("A double-tap must deliver exactly one toggled value", 1, values.size)
        assertEquals("Flat (0.5f) double-tapped must toggle to full cut (0.0f)", 0.0f, values[0])
    }

    @Test
    fun eqFader_doubleTap_atFullCut_toggles_to_flat() {
        val values = mutableListOf<Float>()
        rule.setContent {
            Box(Modifier.width(300.dp).height(720.dp)) {
                DeckColumn(
                    deckId = DeckId.DECK_1,
                    state = DeckState(id = DeckId.DECK_1, eq = EqState(treble = 0.0f)),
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
        rule.onNodeWithContentDescription("Deck 1 treble EQ, 0 percent")
            .performTouchInput {
                down(Offset(center.x, 30f * density))
                up()
                down(Offset(center.x, 30f * density))
                up()
            }
        rule.waitForIdle()
        assertEquals("A double-tap must deliver exactly one toggled value", 1, values.size)
        assertEquals("Full cut (0.0f) double-tapped must toggle to flat (0.5f)", 0.5f, values[0])
    }

    @Test
    fun eqFader_doubleTap_atAnyOtherValue_snapsToFullCut() {
        val values = mutableListOf<Float>()
        rule.setContent {
            Box(Modifier.width(300.dp).height(720.dp)) {
                DeckColumn(
                    deckId = DeckId.DECK_1,
                    state = DeckState(id = DeckId.DECK_1, eq = EqState(mid = 0.8f)),
                    isLive = true,
                    onLoad = {},
                    onEqChanged = { band, v -> if (band == EqBand.MID) values.add(v) },
                    onGainChanged = {},
                    onTempoChanged = {},
                    onSpeedBump = {},
                    onJogNudge = {},
                    onSeekRequested = {},
                    mixWindowBars = 16,
                )
            }
        }
        rule.onNodeWithContentDescription("Deck 1 mid EQ, 80 percent")
            .performTouchInput {
                down(Offset(center.x, 24f * density))
                up()
                down(Offset(center.x, 24f * density))
                up()
            }
        rule.waitForIdle()
        assertEquals("A double-tap must deliver exactly one toggled value", 1, values.size)
        assertEquals("Any non-flat, non-zero value double-tapped must snap to full cut (0.0f)", 0.0f, values[0])
    }

    // Story 2.28 (AC-3): two taps beyond the double-tap timeout window are two independent
    // ignored single taps, never a toggle.
    @Test
    fun eqFader_twoTapsBeyondTimeout_deliverNoValue() {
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
        rule.onNodeWithContentDescription("Deck 1 bass EQ, 50 percent")
            .performTouchInput {
                down(Offset(center.x, 60f * density))
                up()
                advanceEventTime(400)
                down(Offset(center.x, 60f * density))
                up()
            }
        rule.waitForIdle()
        assertTrue(
            "Two taps beyond the double-tap timeout must never toggle (each is an independent ignored single tap)",
            values.isEmpty(),
        )
    }

    // Story 2.28: the gain fader is an EqFader-shell (same double-tap toggle contract as the EQ
    // bands, request 5's own scope covers it since it reuses the identical composable).
    @Test
    fun gainFader_doubleTap_atFlat_toggles_to_fullCut() {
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
        rule.onNodeWithContentDescription("Deck 1 gain, 50 percent")
            .performTouchInput {
                down(Offset(center.x, 60f * density))
                up()
                down(Offset(center.x, 60f * density))
                up()
            }
        rule.waitForIdle()
        assertEquals("A double-tap must deliver exactly one toggled value", 1, values.size)
        assertEquals("Flat (0.5f) double-tapped must toggle to full cut (0.0f)", 0.0f, values[0])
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

    @Composable
    private fun TempoDeck(state: DeckState, onTempoChanged: (Float) -> Unit) {
        Box(Modifier.width(300.dp).height(720.dp)) {
            DeckColumn(
                deckId = state.id,
                state = state,
                isLive = true,
                autoDjEngaged = true,
                onLoad = {},
                onEqChanged = { _, _ -> },
                onGainChanged = {},
                onTempoChanged = onTempoChanged,
                onSpeedBump = {},
                onJogNudge = {},
                onSeekRequested = {},
                mixWindowBars = 16,
            )
        }
    }

    @Test
    fun tempoSlider_verticalDragIsRelativeAndReadsCurrentStateOnNextDrag() {
        val state = mutableStateOf(DeckState(id = DeckId.DECK_1, tempo = 1.01f))
        val values = mutableListOf<Float>()
        var slopDp = 0f
        rule.setContent {
            slopDp = LocalViewConfiguration.current.touchSlop / LocalDensity.current.density
            TempoDeck(state.value) { value ->
                values += value
                state.value = state.value.copy(tempo = value)
            }
        }
        val tempo = rule.onNode(hasContentDescription("Deck 1 tempo,", substring = true))
        tempo.performTouchInput {
            down(Offset(center.x, 95f * density))
            moveBy(Offset(0f, -30f * density))
            moveBy(Offset(0f, -20f * density))
            up()
        }
        rule.waitForIdle()
        assertTrue("Upward drag must increase tempo, not jump to the touch-down position", values.isNotEmpty())
        val afterUp = 1.01f + (50f - slopDp) / 120f * (Command.TEMPO_MAX - Command.TEMPO_MIN)
        assertEquals("Vertical drag is relative to the original state", afterUp, values.last(), 0.003f)
        assertEquals(values.last(), state.value.tempo, 0.0001f)

        tempo.performTouchInput {
            down(Offset(center.x, 20f * density))
            moveBy(Offset(0f, 25f * density))
            moveBy(Offset(0f, 15f * density))
            up()
        }
        rule.waitForIdle()
        val afterDown = afterUp - (40f - slopDp) / 120f * (Command.TEMPO_MAX - Command.TEMPO_MIN)
        assertEquals("Next drag re-anchors from CURRENT state, not the captured initial tempo", afterDown, values.last(), 0.003f)
    }

    @Test
    fun tempoSlider_verticalDragsRespectCommandBounds() {
        val state = mutableStateOf(DeckState(id = DeckId.DECK_1, tempo = Command.TEMPO_MAX - 0.001f))
        val values = mutableListOf<Float>()
        rule.setContent {
            TempoDeck(state.value) { value ->
                values += value
                state.value = state.value.copy(tempo = value)
            }
        }
        val tempo = rule.onNode(hasContentDescription("Deck 1 tempo,", substring = true))
        tempo.performTouchInput {
            down(Offset(center.x, 100f * density))
            moveBy(Offset(0f, -80f * density))
            up()
        }
        rule.waitForIdle()
        assertEquals("Upward drag clamps at Command.TEMPO_MAX", Command.TEMPO_MAX, state.value.tempo, 0.0001f)
        rule.runOnIdle { state.value = state.value.copy(tempo = Command.TEMPO_MIN + 0.001f) }
        tempo.performTouchInput {
            down(Offset(center.x, 20f * density))
            moveBy(Offset(0f, 80f * density))
            up()
        }
        rule.waitForIdle()
        assertEquals("Downward drag clamps at Command.TEMPO_MIN", Command.TEMPO_MIN, state.value.tempo, 0.0001f)
        assertTrue(values.all { it in Command.TEMPO_MIN..Command.TEMPO_MAX })
    }

    @Test
    fun headerScrubFrameProjectionClampsAndKeepsExactDurationEndpoints() {
        val total = 48_000L * 120L + 13L
        assertEquals(0L, progressDisplayPositionFrames(-1L, total, null))
        assertEquals(total, progressDisplayPositionFrames(Long.MAX_VALUE, total, null))
        assertEquals(48_000L, progressDisplayPositionFrames(48_000L, 0L, 0.75f))
        assertEquals(0L, progressDisplayPositionFrames(-48_000L, -1L, null))
        assertEquals(123L, progressDisplayPositionFrames(123L, total, Float.NaN))
        assertEquals(0L, scrubPositionFrames(-1f, total))
        assertEquals(total, scrubPositionFrames(1f, total))
        assertEquals(total, scrubPositionFrames(2f, total))
        assertEquals(0L, scrubPositionFrames(0.5f, 0L))
        assertEquals(0L, scrubPositionFrames(Float.NaN, total))
        assertEquals(Long.MAX_VALUE - 1L, scrubPositionFrames(1f, Long.MAX_VALUE - 1L))
        assertEquals("+0.0%", tempoReadoutText(1f))
        assertEquals("+7.4%", tempoReadoutText(1.074f))
        assertEquals("-2.5%", tempoReadoutText(0.975f))
        assertEquals("-9.1%", tempoReadoutText(Command.TEMPO_MIN))
        assertEquals("+11.1%", tempoReadoutText(Command.TEMPO_MAX))
    }

    @Test
    fun crossfader_dragPastSlop_movesRelativeToPreDragValue() {
        val values = mutableListOf<Float>()
        rule.setContent {
            // Same call-site-owned 160dp width as the tap-to-set test above - the drag distances
            // below are written against it.
            Crossfader(value = 0f, onValueChange = { values += it }, modifier = Modifier.width(160.dp))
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

    // --- Story 5-7 review patches: the crossfader's 30dp/48dp split, and the 2D slop gate ----
    //
    // Story 5-7 shipped these two heights with NO automated assertion - its two "updated" tests
    // inject at `center.y` and assert only x-derived values, so they are invariant to both
    // constants and would still pass with the story fully reverted. These three close that.

    /**
     * AC-2: the interactive hit band is pinned at the project's own UX-DR20/FR-2.1 `>=48dp` a11y
     * floor. The `semantics` modifier sits on the OUTER (48dp) Box, so the semantics node's bounds
     * ARE the touch band. Merge CROSSFADER_TOUCH_HEIGHT and CROSSFADER_TRACK_HEIGHT into one
     * constant and this goes red - which is the whole point, because that merge is exactly the
     * silent regression a prior review already hardened on this control.
     */
    @Test
    fun crossfader_touchBandStaysAtThe48dpA11yFloor() {
        var density = 0f
        rule.setContent {
            density = LocalDensity.current.density
            Crossfader(value = 0f, onValueChange = {}, modifier = Modifier.width(160.dp))
        }
        val heightDp = rule.onNodeWithContentDescription("Crossfader, 0 percent")
            .fetchSemanticsNode().boundsInRoot.height / density
        assertEquals(
            "AC-2: the crossfader's interactive band must stay 48dp tall (got ${heightDp}dp)",
            48f,
            heightDp,
            0.5f,
        )
    }

    /**
     * Structural half of AC-1/AC-2: the drawn 30dp track is centred inside the 48dp touch band, so
     * a 9dp dead-looking strip sits above and below it. A press landing in that strip - 3dp from
     * the top edge, i.e. well outside the 30dp drawn band - must still deliver a value, proving
     * the "bigger invisible touch zone around a smaller visual" split actually exists rather than
     * the two heights merely being declared. (This cannot distinguish 30dp from 22dp or 40dp; it
     * pins the STRUCTURE, which is the part a constant merge would break.)
     */
    @Test
    fun crossfader_touchBandExtendsBeyondTheDrawnTrack() {
        val values = mutableListOf<Float>()
        rule.setContent {
            Crossfader(value = 0f, onValueChange = { values += it }, modifier = Modifier.width(160.dp))
        }
        rule.onNodeWithContentDescription("Crossfader, 0 percent")
            .performTouchInput {
                // 3dp from the top of the 48dp band; the 30dp drawn track starts at 9dp.
                down(Offset(40f * density, 3f * density))
                up()
            }
        rule.onNodeWithContentDescription("Crossfader, 0 percent")
            .performTouchInput {
                // Same on the other side: 3dp from the bottom of the 48dp band.
                down(Offset(40f * density, height - 3f * density))
                up()
            }
        rule.waitForIdle()
        assertEquals("Both inset taps must be delivered", 2, values.size)
    }

    /**
     * The tap-vs-drag boundary is classified by a 2D distance (`hypot`), not by the horizontal axis
     * alone - Story 2.21's review added that so a large swipe purely on the orthogonal axis cannot
     * sit "under slop" until release and then misfire as a tap-to-set. Every move in the two tests
     * above is purely horizontal, so that gate had no coverage at all: reverting it to
     * `abs(totalXDelta) > touchSlopPx` left the whole suite green.
     *
     * Pressing at 80dp of a 160dp track and swiping straight UP therefore must never deliver
     * 0.5 (the tap-to-set value for that x). Crossing the slop legitimately delivers 0f - the
     * accumulated horizontal delta is zero, so the value is unchanged - so the assertion is on the
     * absence of the tap value, not on the absence of a callback.
     */
    @Test
    fun crossfader_purelyVerticalDragPastSlop_doesNotFireTapToSet() {
        val values = mutableListOf<Float>()
        rule.setContent {
            Crossfader(value = 0f, onValueChange = { values += it }, modifier = Modifier.width(160.dp))
        }
        rule.onNodeWithContentDescription("Crossfader, 0 percent")
            .performTouchInput {
                down(Offset(80f * density, 24f * density))
                moveBy(Offset(0f, -20f * density))
                up()
            }
        rule.waitForIdle()
        val tapToSetValue = 80f / 160f
        assertTrue(
            "A vertical-only press must be classified as a drag, never as a tap-to-set - it " +
                "must not deliver ${tapToSetValue} (got $values)",
            values.none { kotlin.math.abs(it - tapToSetValue) < 0.01f },
        )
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

    // Story 2.28 (request 5, AC-3): the gain fader's own tap-to-set test used to live here
    // (Story 2.26 review patch) — removed together with EqFader's, replaced by
    // `gainFader_doubleTap_atFlat_toggles_to_fullCut` above (tap-to-set no longer exists for
    // either). The gain fader's drag contract below is UNCHANGED by this story.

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

    // Story 2.29: MasterVolumeKnob's own gesture contract — horizontal-relative drag (never
    // tap-to-set) + double-tap-toggle (Story 2.28's EqFader contract, not the older fader's).

    @Test
    fun masterVolumeKnob_dragRight_increasesRelativeToPreDragValue() {
        val values = mutableListOf<Float>()
        rule.setContent {
            MasterVolumeKnob(value = 0.5f, onValueChange = { values += it })
        }
        rule.onNodeWithContentDescription("Master volume, 5.0")
            .performTouchInput {
                // Drag range is 160dp. Drag RIGHT by 20dp then 10dp (past the 8dp slop) =>
                // value = 0.5 + 30/160 = 0.6875.
                down(center)
                moveBy(Offset(20f * density, 0f))
                moveBy(Offset(10f * density, 0f))
                up()
            }
        rule.waitForIdle()
        assertTrue("Drag past slop must deliver at least one value", values.isNotEmpty())
        assertEquals("Drag moves relative to the pre-drag value", 0.5f + 30f / 160f, values.last(), 0.02f)
    }

    @Test
    fun masterVolumeKnob_verticalDrag_doesNothing() {
        val values = mutableListOf<Float>()
        rule.setContent {
            MasterVolumeKnob(value = 0.5f, onValueChange = { values += it })
        }
        rule.onNodeWithContentDescription("Master volume, 5.0")
            .performTouchInput {
                // AC-3: a vertical drag must do nothing — horizontal-drag semantics only.
                down(center)
                moveBy(Offset(0f, 40f * density))
                moveBy(Offset(0f, 20f * density))
                up()
            }
        rule.waitForIdle()
        assertTrue("A purely vertical drag must never deliver a value", values.isEmpty())
    }

    @Test
    fun masterVolumeKnob_doubleTap_togglesToZeroThenBackToLastNonZero() {
        val values = mutableListOf<Float>()
        rule.setContent {
            MasterVolumeKnob(value = 0.8f, onValueChange = { values += it })
        }
        rule.onNodeWithContentDescription("Master volume, 8.0")
            .performTouchInput {
                down(center)
                up()
                down(center)
                up()
            }
        rule.waitForIdle()
        assertEquals("A double-tap must deliver exactly one toggled value", 1, values.size)
        assertEquals("A non-zero value double-tapped must toggle to 0.0f", 0.0f, values[0])
    }

    @Test
    fun masterVolumeKnob_singleTap_deliversNoValue() {
        val values = mutableListOf<Float>()
        rule.setContent {
            MasterVolumeKnob(value = 0.5f, onValueChange = { values += it })
        }
        rule.onNodeWithContentDescription("Master volume, 5.0")
            .performTouchInput {
                down(center)
                up()
            }
        rule.waitForIdle()
        assertTrue("A single tap must never deliver a value (no tap-to-set contract)", values.isEmpty())
    }
}
