package com.ocbpautomixer.app

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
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
 * `>=48dp` touch-target floor, the same value [EqFader]/[TempoSlider] use. Deliberately NOT
 * reduced when the visual track was halved: shrinking the hit band below 48dp would silently
 * regress the a11y floor a prior code review explicitly hardened on this very control.
 */
private val CROSSFADER_TOUCH_HEIGHT = 48.dp

/**
 * Height of the crossfader's DRAWN track/cap band (project owner request 2026-09-27: "half the
 * height of the crossfader control so it reads like the EQ controls' width") — 30dp, half of
 * Story 2.29's 60dp, giving a slim horizontal band visually close to `EqFader`'s 22dp visual
 * track. The visible band only; the touch band above stays at [CROSSFADER_TOUCH_HEIGHT], the same
 * "bigger invisible touch zone around a smaller visual" technique [EqFader]/[TempoSlider] use.
 */
private val CROSSFADER_TRACK_HEIGHT = 30.dp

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
 * **Story 2.21 second-pass review (patch).** The interactive hit-test zone is a 48dp-tall outer
 * `Box` (this project's own UX-DR20/FR-2.1 `>=48dp` touch-target floor — previously only 12dp,
 * well under it, matching the exact gap Story 2.20's review already found and fixed for
 * `EqFader`/`TempoSlider`), containing the unchanged 12dp visual track centered inside it —
 * `widthPx`/the drag-value math are UNCHANGED (still keyed off this outer `Box`'s own width,
 * still 160dp).
 *
 * **Story 2.29 (request 9): 60dp track/touch height.** The outer touch-target `Box` and the
 * inner visual track both grew from 48dp/12dp to a uniform **60dp** — a visible horizontal band,
 * comfortably past the `>=48dp` floor above rather than merely meeting it, matching the fader
 * cluster's own visual weight. `widthPx`/the drag-value math are STILL unchanged (keyed off
 * width, never height) — only the vertical dimension moved.
 *
 * **Project owner request 2026-09-27: width is now call-site-owned, visual band halved.** The
 * hardcoded `160.dp` width is GONE from this composable — it no longer imposes an intrinsic width,
 * so a caller lays it out (`fillMaxWidth()` in the unfolded bottom bar, an explicit `160.dp` for
 * the folded overlay). [CROSSFADER_TRACK_HEIGHT] (30dp) is the new drawn band — half of Story
 * 2.29's 60dp, so the control reads as a slim fader like the EQ bands' 22dp visual — while
 * [CROSSFADER_TOUCH_HEIGHT] (48dp) keeps the hit band at the UX-DR20/FR-2.1 `>=48dp` floor, i.e.
 * the exact "bigger invisible touch zone around a smaller visual" split [EqFader]/[TempoSlider]
 * already use. Both value conversions still key off `widthPx` (never height), so the gesture
 * contract is untouched by either change.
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
            .onSizeChanged { widthPx = it.width }
            .pointerInput(Unit) {
                val touchSlopPx = TAP_TO_SET_TOUCH_SLOP.toPx()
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
                                        if (widthPx > 0) {
                                            dragBaseValue = (dragBaseValue + totalXDelta / widthPx).coerceIn(0f, 1f)
                                            onValueChange(dragBaseValue)
                                        }
                                    }
                                } else {
                                    change.consume()
                                    if (widthPx > 0) {
                                        dragBaseValue = (dragBaseValue + deltaX / widthPx).coerceIn(0f, 1f)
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
                .background(UiColors.ControlTrack, UiShapes.Full),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(value.coerceIn(0.01f, 0.99f))
                    .height(CROSSFADER_TRACK_HEIGHT)
                    .background(UiColors.ControlCap, UiShapes.Full),
            )
        }
    }
}
