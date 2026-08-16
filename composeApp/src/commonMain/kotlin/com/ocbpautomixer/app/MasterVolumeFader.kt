package com.ocbpautomixer.app

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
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
 * The real master-volume control (Story 2.7, UX-DR10/AD-21/AC-4). Visually identical in
 * construction to `EqFader` (same track/cap/drag-gesture technique) but **never** wrapped in the
 * automation-glow border — there is no `automationEngaged` flag for master volume at all, by
 * design (see [com.ocbpautomixer.core.core.ControlId]'s KDoc); it is user-only, full stop.
 *
 * Lives in the real bottom bar (unfolded view only, alongside `Crossfader`) per DESIGN.md's
 * canonical "vertical fader right of the bottom bar" slot (Story 2.9 relocated it here from a
 * temporary placement inside the deck row).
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
                    var dragBaseValue = currentValue.value
                    detectDragGestures(
                        onDragStart = { dragBaseValue = currentValue.value },
                    ) { change, dragAmount ->
                        change.consume()
                        if (heightPx > 0) {
                            dragBaseValue = (dragBaseValue - dragAmount.y / heightPx).coerceIn(0f, 1f)
                            onValueChange(dragBaseValue)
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
