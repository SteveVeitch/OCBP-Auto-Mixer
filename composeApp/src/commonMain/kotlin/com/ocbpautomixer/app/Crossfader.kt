package com.ocbpautomixer.app

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import com.ocbpautomixer.app.ui.UiColors
import com.ocbpautomixer.app.ui.UiShapes

/**
 * Movement threshold below which a press-and-release counts as tap-to-set rather than a drag.
 * A fixed, project-owned value (not the platform's own ViewConfiguration.touchSlop) so the
 * tap/drag boundary is identical on Android and Windows (NFR-1) rather than drifting with
 * platform/density defaults.
 */
private val TAP_TO_SET_TOUCH_SLOP = 8.dp

/**
 * Height of the crossfader's INTERACTIVE hit-test band — this project's own UX-DR20/FR-2.1
 * `>=48dp` touch-target floor. Deliberately NOT reduced when the visual track was halved in
 * Story 5.7: shrinking the hit band below 48dp would silently regress the a11y floor a prior
 * code review explicitly hardened on this very control. This is the same VALUE `TempoSlider`
 * uses for its touch band (`DeckColumn.kt`). Note `EqFader` also uses 48dp, but as its WIDTH
 * (its height is 120dp), so it is not a height precedent.
 */
private val CROSSFADER_TOUCH_HEIGHT = 48.dp

/**
 * Horizontal finger travel that maps to a full 0→1 crossfader drag, INDEPENDENT of the drawn
 * track's width.
 *
 * This is deliberately NOT `widthPx`. Story 5.7 made the unfolded track stretch to fill the
 * bottom-left region (~460–490dp at the 852dp reference window) while the folded overlay stays
 * 160dp. Dividing the drag delta by the track width therefore made the *same control* roughly 3x
 * less sensitive unfolded than folded — a silent interaction regression that the change's own
 * KDoc initially (and wrongly) claimed could not happen. A fixed travel distance keeps the two
 * instances feeling identical, and mirrors the sibling `MasterVolumeKnob`, which uses
 * `KNOB_DRAG_RANGE = 160.dp` for exactly this reason: track length is not a proxy for finger
 * travel.
 *
 * **Tap-to-set still keys off the real `widthPx`** — the track genuinely is that wide, so tapping
 * near its right end must still land at ~1.0. Only DRAG gain is decoupled.
 */
private val CROSSFADER_DRAG_RANGE = 160.dp

/**
 * Height of the crossfader's DRAWN track/cap band (project owner request 2026-09-27: "half the
 * height of the crossfader control so it reads like the EQ controls' width") — 30dp, half of
 * Story 2.29's 60dp, giving a slim horizontal band of the same visual weight as `EqFader`'s 22dp
 * visual track and `TempoSlider`'s 8dp visual track. (Both of those figures are WIDTHS for
 * `EqFader` and a height only for `TempoSlider`; see the touch-height constant for the precise
 * attribution.) The visible band only; the touch band above stays at
 * [CROSSFADER_TOUCH_HEIGHT] — the same "bigger invisible touch zone around a smaller visual"
 * technique `TempoSlider` uses on the height axis.
 */
private val CROSSFADER_TRACK_HEIGHT = 30.dp
private val CROSSFADER_CAP_WIDTH = 24.dp

/**
 * The real crossfader control (Story 2.9, UX-DR14/AD-21/AC-1/AC-2). A horizontal drag fader
 * copying `EqFader`/`TempoSlider`/`MasterVolumeFader`'s corrected `rememberUpdatedState` +
 * relative-delta drag pattern verbatim (never snap to the raw touch-down position). Range
 * `[0f, 1f]`.
 *
 * **Never wrapped in the `AccentActive` automation-glow border** (AC-2) — there is no
 * `automationEngaged` check for it at all, matching `MasterVolumeFader`'s own "never wrapped, no
 * flag exists" precedent — the crossfader has zero automation surface at all, by construction
 * (see `ControlId`'s KDoc, which deliberately excludes it).
 *
 * **Story 2.21: dual-gesture contract.** Tap-to-set and relative-delta drag are both now the
 * deliberate, intentional contract (see `sprint-change-proposal-2026-09-01.md` §4.2) — a tap
 * under [TAP_TO_SET_TOUCH_SLOP] jumps the value to the tapped absolute position
 * (`offset.x / widthPx`, left-anchored), and a press that passes the slop falls into the
 * existing relative-delta drag unchanged. This **supersedes** Story 2.7's documented
 * drag-only decision as a conscious product-direction change — not a reintroduction of the
 * tap-to-jump bug that review found and fixed.
 *
 * **Story 2.21 second-pass review (superseded by the 2026-09-27 note below).** This raised the
 * interactive hit-test zone from 12dp to a 48dp-tall outer `Box` (the project's own
 * UX-DR20/FR-2.1 floor — previously only 12dp, well under it), matching the exact gap Story
 * 2.20's review had already found and fixed for `EqFader`/`TempoSlider`. The drawn track stayed
 * 12dp at that point; Story 5.7 later moved it to 30dp (see below).
 *
 * **Story 2.29 (request 9): 60dp track/touch height.** The outer touch-target `Box` and the
 * inner visual track both grew from 48dp/12dp to a uniform **60dp**. `widthPx`/the drag-value math
 * were STILL unchanged (keyed off width, never height) — only the vertical dimension moved.
 *
 * **Project owner request 2026-09-27 (Story 5.7): width is call-site-owned, visual band halved.**
 * The hardcoded `160.dp` width is GONE from this composable — it no longer imposes an intrinsic
 * width, so a caller lays it out (`fillMaxWidth()` in the unfolded bottom bar, an explicit
 * `160.dp` for the folded overlay). [CROSSFADER_TRACK_HEIGHT] (30dp) is the new drawn band, while
 * [CROSSFADER_TOUCH_HEIGHT] (48dp) keeps the hit band at the UX-DR20/FR-2.1 `>=48dp` floor.
 *
 * **Story 5.7 code review (2026-09-29): drag gain decoupled from track width.** Because width
 * became call-site-owned, the two instances now differ ~3x in width, and dividing the drag delta
 * by `widthPx` made the unfolded crossfader ~3x less sensitive than the folded one. DRAG now
 * divides by the fixed [CROSSFADER_DRAG_RANGE]; TAP-TO-SET still divides by the real `widthPx`.
 * So neither height constant NOR the track width is read by the drag path any more — see
 * [CROSSFADER_DRAG_RANGE] for why, and do not "simplify" the two paths back into one.
 */
@Composable
fun Crossfader(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    var widthPx by remember { mutableStateOf(0) }
    val currentValue = rememberUpdatedState(value)
    val valuePercent = (value.coerceIn(0f, 1f) * 100).toInt()
    Box(
        modifier = modifier
            .height(CROSSFADER_TOUCH_HEIGHT)
            .testTag("Crossfader")
            .onSizeChanged { widthPx = it.width }
            .pointerInput(Unit) {
                val touchSlopPx = TAP_TO_SET_TOUCH_SLOP.toPx()
                val dragRangePx = CROSSFADER_DRAG_RANGE.toPx()
                while (true) {
                    awaitPointerEventScope {
                        val down = awaitFirstDown()
                        val pointerId = down.id
                        var lastPosition = down.position
                        var totalXDelta = 0f
                        var totalYDelta = 0f
                        var dragBaseValue = currentValue.value
                        var dragging = false
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == pointerId } ?: break
                            if (change.pressed) {
                                val deltaX = change.position.x - lastPosition.x
                                val deltaY = change.position.y - lastPosition.y
                                lastPosition = change.position
                                if (!dragging) {
                                    // Story 2.21 second-pass review (patch): consume pre-slop
                                    // movement too, matching detectDragGestures' own progressive
                                    // consumption - previously only post-slop drag events were
                                    // consumed, leaving every pre-slop move (and the release
                                    // below) unconsumed and visible to any future sibling/ancestor
                                    // gesture handler.
                                    change.consume()
                                    totalXDelta += deltaX
                                    totalYDelta += deltaY
                                    // Story 2.21 second-pass review (patch): the slop-crossing
                                    // check is now 2D distance (matching Compose's own
                                    // awaitTouchSlopOrCancellation), not this axis alone - a large
                                    // swipe purely on the orthogonal axis must not stay classified
                                    // as "still under slop" all the way to release, where it would
                                    // wrongly fire as a tap-to-set.
                                    if (kotlin.math.hypot(totalXDelta, totalYDelta) > touchSlopPx) {
                                        dragging = true
                                        dragBaseValue = currentValue.value
                                        // Story 2.21 second-pass review (patch): the crossing
                                        // frame applies the FULL accumulated pre-slop movement
                                        // (totalXDelta), not just this frame's own deltaX -
                                        // otherwise up to touchSlopPx of real finger movement is
                                        // silently dropped right at the start of every drag,
                                        // diverging from Compose's own reference drag detectors,
                                        // which apply the accumulated overSlop on the first
                                        // post-slop callback.
                                        if (dragRangePx > 0) {
                                            dragBaseValue = (dragBaseValue + totalXDelta / dragRangePx).coerceIn(0f, 1f)
                                            onValueChange(dragBaseValue)
                                        }
                                    }
                                } else {
                                    change.consume()
                                    if (dragRangePx > 0) {
                                        dragBaseValue = (dragBaseValue + deltaX / dragRangePx).coerceIn(0f, 1f)
                                        onValueChange(dragBaseValue)
                                    }
                                }
                            } else {
                                // The pointer is up or the gesture was cancelled. A cancelled
                                // release arrives with its change consumed (same shape
                                // `detectTapGestures`'s waitForUpOrCancellation checks) — never
                                // interpret a cancellation as a tap-to-set.
                                if (!dragging && !change.isConsumed && widthPx > 0) {
                                    val tapped = (change.position.x / widthPx).coerceIn(0f, 1f)
                                    onValueChange(tapped)
                                }
                                // Story 2.21 second-pass review (patch): consume the release too,
                                // after the cancellation check above (which needs the ORIGINAL
                                // isConsumed state to detect a cancelled gesture correctly).
                                change.consume()
                                break
                            }
                        }
                    }
                }
            }
            .semantics {
                role = Role.Button
                contentDescription = "Crossfader, $valuePercent percent"
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(CROSSFADER_TRACK_HEIGHT)
                .testTag("Crossfader track")
                .background(UiColors.ControlTrack, UiShapes.Full),
        )
        // Discrete traveling cap, not a value-fill bar. Clamp its edges (not the value) so both
        // endpoints remain fully visible; tap and fixed-160dp relative drag math above is intact.
        Box(
            modifier = Modifier.align(AbsoluteAlignment.CenterLeft)
                .absoluteOffset {
                    // Pointer/value math is physical-left-origin, independent of layout direction.
                    val capWidthPx = CROSSFADER_CAP_WIDTH.roundToPx().toFloat()
                    val left = (widthPx * value.coerceIn(0f, 1f) - capWidthPx / 2f)
                        .coerceIn(0f, (widthPx - capWidthPx).coerceAtLeast(0f))
                    IntOffset(left.roundToInt(), 0)
                }
                .width(CROSSFADER_CAP_WIDTH)
                .height(CROSSFADER_TRACK_HEIGHT)
                .testTag("Crossfader cap")
                .background(UiColors.ControlCap, UiShapes.Full),
        )
    }
}
