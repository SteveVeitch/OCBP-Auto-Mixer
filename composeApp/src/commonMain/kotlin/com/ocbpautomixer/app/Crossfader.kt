package com.ocbpautomixer.app

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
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
 * The real crossfader control (Story 2.9, UX-DR14/AD-21/AC-1/AC-2). A horizontal drag fader
 * copying `EqFader`/`TempoSlider`/`MasterVolumeFader`'s corrected `rememberUpdatedState` +
 * relative-delta drag pattern verbatim (never snap to the raw touch-down position). Range
 * `[0f, 1f]`.
 *
 * **Never wrapped in the `AccentActive` automation-glow border** (AC-2) — there is no
 * `automationEngaged` check for it at all, matching `MasterVolumeFader`'s own "never wrapped, no
 * flag exists" precedent — the crossfader has zero automation surface at all, by construction
 * (see `ControlId`'s KDoc, which deliberately excludes it).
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
                var dragBaseValue = currentValue.value
                detectDragGestures(
                    onDragStart = { dragBaseValue = currentValue.value },
                ) { change, dragAmount ->
                    change.consume()
                    if (widthPx > 0) {
                        dragBaseValue = (dragBaseValue + dragAmount.x / widthPx).coerceIn(0f, 1f)
                        onValueChange(dragBaseValue)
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
