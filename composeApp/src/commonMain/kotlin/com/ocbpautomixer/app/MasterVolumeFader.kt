package com.ocbpautomixer.app

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material.Text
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.ocbpautomixer.app.ui.UiColors
import com.ocbpautomixer.app.ui.UiShapes
import com.ocbpautomixer.app.ui.UiType

/**
 * Movement threshold below which a press-and-release counts as tap-to-set rather than a drag.
 * A fixed, project-owned value (not the platform's own ViewConfiguration.touchSlop) so the
 * tap/drag boundary is identical on Android and Windows (NFR-1) rather than drifting with
 * platform/density defaults.
 */
private val TAP_TO_SET_TOUCH_SLOP = 8.dp

/**
 * The real master-volume control (Story 2.7, UX-DR10/AD-21/AC-4). Visually identical in
 * construction to `EqFader` (same track/cap/drag-gesture technique) but **never** wrapped in the
 * automation-glow border — there is no `automationEngaged` flag for master volume at all, by
 * design (see [com.ocbpautomixer.core.core.ControlId]'s KDoc); it is user-only, full stop.
 *
 * Lives in the real bottom bar (unfolded view only, alongside `Crossfader`) per DESIGN.md's
 * canonical "vertical fader right of the bottom bar" slot (Story 2.9 relocated it here from a
 * temporary placement inside the deck row).
 *
 * **Story 2.21: dual-gesture contract.** Tap-to-set and relative-delta drag are both now the
 * deliberate, intentional contract (see `sprint-change-proposal-2026-09-01.md` §4.2) — a tap
 * under [TAP_TO_SET_TOUCH_SLOP] jumps the value to the tapped absolute position, and a press
 * that passes the slop falls into the existing relative-delta drag unchanged. This **supersedes**
 * Story 2.7's documented drag-only decision as a conscious product-direction change — it is not
 * a reintroduction of the zero-length-drag tap-to-jump bug Story 2.7's review found and fixed
 * (that bug snapped to the raw touch-down point even when no movement happened; the drag path
 * here only engages after the slop is exceeded, exactly like the corrected pattern's
 * `onDragStart`).
 */
@Composable
fun MasterVolumeFader(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    var heightPx by remember { mutableStateOf(0) }
    // review, code review 2026-08-16: rememberUpdatedState + relative-delta dragging, same
    // tap-to-jump fix as EqFader - see its KDoc for the full rationale.
    val currentValue = rememberUpdatedState(value)
    val valuePercent = (value.coerceIn(0f, 1f) * 100).toInt()
    Column(modifier = modifier.width(48.dp)) {
        Text("Master", color = UiColors.InkSecondary, style = UiType.Meta)
        Box(
            modifier = Modifier
                .width(12.dp)
                .height(120.dp)
                .onSizeChanged { heightPx = it.height }
                .background(UiColors.ControlTrack, UiShapes.Full)
                .pointerInput(Unit) {
                    val touchSlopPx = TAP_TO_SET_TOUCH_SLOP.toPx()
                    while (true) {
                        awaitPointerEventScope {
                            val down = awaitFirstDown()
                            val pointerId = down.id
                            var lastPosition = down.position
                            var totalYDelta = 0f
                            var dragBaseValue = currentValue.value
                            var dragging = false
                            while (true) {
                                val change = awaitPointerEvent().changes.firstOrNull { it.id == pointerId } ?: break
                                if (change.pressed) {
                                    val deltaY = change.position.y - lastPosition.y
                                    lastPosition = change.position
                                    if (!dragging) {
                                        totalYDelta += deltaY
                                        if (kotlin.math.abs(totalYDelta) > touchSlopPx) {
                                            dragging = true
                                            dragBaseValue = currentValue.value
                                        } else {
                                            continue
                                        }
                                    }
                                    change.consume()
                                    if (heightPx > 0) {
                                        dragBaseValue = (dragBaseValue - deltaY / heightPx).coerceIn(0f, 1f)
                                        onValueChange(dragBaseValue)
                                    }
                                } else {
                                    // The pointer is up or the gesture was cancelled. A cancelled
                                    // release arrives with its change consumed (same shape
                                    // `detectTapGestures`'s waitForUpOrCancellation checks) — never
                                    // interpret a cancellation as a tap-to-set.
                                    if (!dragging && !change.isConsumed && heightPx > 0) {
                                        val tapped = (1f - change.position.y / heightPx).coerceIn(0f, 1f)
                                        onValueChange(tapped)
                                    }
                                    break
                                }
                            }
                        }
                    }
                }
                .semantics { contentDescription = "Master volume, $valuePercent percent" },
            contentAlignment = Alignment.BottomCenter,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height((120 * value.coerceIn(0f, 1f)).dp)
                    .background(UiColors.ControlCap, UiShapes.Full),
            )
        }
    }
}
