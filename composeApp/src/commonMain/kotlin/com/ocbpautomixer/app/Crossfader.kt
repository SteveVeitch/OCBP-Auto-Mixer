package com.ocbpautomixer.app

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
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
            .width(160.dp)
            .height(12.dp)
            .onSizeChanged { widthPx = it.width }
            .background(UiColors.ControlTrack, UiShapes.Full)
.pointerInput(Unit) {
                    val touchSlopPx = TAP_TO_SET_TOUCH_SLOP.toPx()
                    while (true) {
                        awaitPointerEventScope {
                            val down = awaitFirstDown()
                            val pointerId = down.id
                            var lastPosition = down.position
                            var totalXDelta = 0f
                            var dragBaseValue = currentValue.value
                            var dragging = false
                            while (true) {
                                val change = awaitPointerEvent().changes.firstOrNull { it.id == pointerId } ?: break
                                if (change.pressed) {
                                    val deltaX = change.position.x - lastPosition.x
                                    lastPosition = change.position
                                    if (!dragging) {
                                        totalXDelta += deltaX
                                        if (kotlin.math.abs(totalXDelta) > touchSlopPx) {
                                            dragging = true
                                            dragBaseValue = currentValue.value
                                        } else {
                                            continue
                                        }
                                    }
                                    change.consume()
                                    if (widthPx > 0) {
                                        dragBaseValue = (dragBaseValue + deltaX / widthPx).coerceIn(0f, 1f)
                                        onValueChange(dragBaseValue)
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
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(value.coerceIn(0.01f, 0.99f))
                .height(12.dp)
                .background(UiColors.ControlCap, UiShapes.Full),
        )
    }
}
