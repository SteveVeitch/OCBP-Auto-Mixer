package com.ocbpautomixer.app

import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ocbpautomixer.app.ui.UiColors
import com.ocbpautomixer.app.ui.UiSpacing
import com.ocbpautomixer.app.ui.UiType
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.round
import kotlin.math.sin

/** Story 2.29: the knob's visual + touch diameter — the visual circle IS the touch target here, same "no inner/outer split needed" reasoning [TransportButton] already documents for its own 48dp circle. */
private val KNOB_DIAMETER = 48.dp

/** Approved short rim indicator and outlined 48dp shell; angle/brightness math is unchanged. */
private val KNOB_INDICATOR_LENGTH = 11.dp
private val KNOB_INDICATOR_STROKE_WIDTH = 2.dp
private val KNOB_OUTLINE_WIDTH = 2.dp

/**
 * Story 2.29 (AC-3): total horizontal drag distance mapped across the full `0f..1f` range —
 * there is no natural "track length" for a circular knob the way a linear fader has one, so this
 * is an independently-chosen, documented constant rather than any true angular/physical
 * relationship to finger movement.
 *
 * Story 5.7 review: the original justification here cited `[Crossfader]`'s width as the ~160dp
 * precedent, which stopped being true when Story 5.7 made the crossfader's width call-site-owned
 * (the unfolded track is now ~460–490dp). `Crossfader` adopted this same 160dp figure for its
 * DRAG range for the same reason — see `CROSSFADER_DRAG_RANGE` in `Crossfader.kt` — so the two
 * controls now deliberately agree, and the fader cluster keeps a consistent horizontal drag
 * scale. Do not reintroduce a dependency on any control's rendered width here.
 */
private val KNOB_DRAG_RANGE = 160.dp

/**
 * Movement threshold below which a press-and-release counts as a tap (a double-tap candidate)
 * rather than a drag — the same fixed, project-owned convention every other fader in this file
 * uses (never the platform's own `ViewConfiguration.touchSlop`), so the tap/drag boundary is
 * identical on Android and Windows (NFR-1).
 */
private val TAP_TO_SET_TOUCH_SLOP = 8.dp

/**
 * Story 2.29 (AC-4): the double-tap detection window — two releases (each under
 * [TAP_TO_SET_TOUCH_SLOP]) within this many milliseconds of each other count as one double-tap.
 * Matches `EqFader`'s own Story 2.28 constant and rationale (Android's standard double-tap
 * timeout), implemented the same way: hand-rolled timing state inside this composable's own
 * single `pointerInput` block rather than a second, sibling `detectTapGestures` block (see
 * `EqFader`'s KDoc, `DeckColumn.kt`, for the full interference rationale this mirrors).
 */
private const val DOUBLE_TAP_TIMEOUT_MS = 300L

/**
 * Story 2.29 (AC-2): the knob's 0–10 numeric readout, one decimal place (e.g. "0.0", "5.0",
 * "10.0") — a pure function so `composeApp` desktopTest can cover it without a Compose harness.
 * Manual round-to-tenths (not `String.format`/`"%.1f"`, which is JVM-only and unavailable from
 * this `commonMain` source set) — matches this file's own `DeckColumn.kt` neighbors' established
 * `kotlin.math.round`-based readout convention.
 */
internal fun volumeReadoutText(value: Float): String {
    val roundedTenths = round(value.coerceIn(0f, 1f) * 100f).toInt()
    val whole = roundedTenths / 10
    val tenth = roundedTenths % 10
    return "$whole.$tenth"
}

/**
 * Story 2.29 (AC-5): the indicator/ring glow's alpha as a function of [value] — dim (`0.3`) at
 * `0.0f`, full brightness (`1.0`) at `1.0f`, linear in between. A pure function for the same
 * no-Compose-harness testing reason as [volumeReadoutText].
 */
internal fun knobGlowAlpha(value: Float): Float = 0.3f + 0.7f * value.coerceIn(0f, 1f)

/**
 * Story 2.29 (AC-2): the knob's drawn rotation angle, in the standard Android/Compose
 * `drawArc`/trig convention (0° = 3 o'clock/east, positive = clockwise, matching
 * [androidx.compose.ui.graphics.drawscope.DrawScope]'s own Y-down coordinate system) —
 * `90 + value * 270`: `value = 0f` → 90° (6 o'clock), `value = 1.0f` → 360°(≡0°, 3 o'clock), a
 * single continuous 270° clockwise sweep that necessarily passes through 9 o'clock (180°) then
 * 12 o'clock (270°) along the way, in that order, exactly like a real physical rotary
 * potentiometer.
 *
 * **Design note (deviation from AC-2's literal wording, disclosed):** AC-2 additionally states
 * 12 o'clock is the sweep's exact "midpoint" (`value = 0.5f`). A UNIFORM (single linear
 * relationship between angle and value) 270° sweep from 6 o'clock to 3 o'clock cannot literally
 * satisfy that: 6→12 o'clock is inherently 180° of arc and 12→3 o'clock is inherently 90° of arc
 * (they are fixed points on a circle) — 180°+90°=270° total, but that is NOT a 135°/135° split,
 * so 12 o'clock is reached at `value ≈ 0.667`, not `0.5`, under any single uniform sweep. A
 * literal "12 o'clock at exactly value = 0.5" is only achievable with a non-uniform (piecewise)
 * angle/value relationship, which would make the knob's rotation rate visually inconsistent
 * (faster for the first half of the drag, slower for the second, or vice versa) — worse UX than
 * a real knob's uniform feel. This implementation prioritizes the literal, geometrically
 * consistent endpoints (0f→6 o'clock, 1.0f→3 o'clock, exactly 270° total, uniform rotation rate)
 * over the imprecise "midpoint" wording, matching how every real physical rotary knob actually
 * behaves. The sweep still genuinely passes through 12 o'clock along the way, just not at the
 * numeric halfway point.
 */
internal fun knobAngleDegrees(value: Float): Float = 90f + value.coerceIn(0f, 1f) * 270f

/**
 * Story 2.29 (request 8): the master-volume rotary knob — replaces [MasterVolumeFader] entirely,
 * relocated from the bottom bar into the top toolbar row (left-aligned, before the Library scan
 * cluster). **Never wears the automation glow** (AD-21/UX-DR10) — there is no `automationEngaged`
 * flag for master volume at all, by design (see [com.ocbpautomixer.core.core.ControlId]'s KDoc);
 * the glow this knob draws is purely a VALUE-brightness indicator ([knobGlowAlpha]), never an
 * automation signal, and is drawn in `ink-primary` only — never `accent-active`.
 *
 * **Gesture contract (AC-3/AC-4):** horizontal drag rotates the knob (drag-left decreases,
 * drag-right increases) — relative-delta, matching every other fader in this file
 * (`rememberUpdatedState` + slop-gated drag, never snapping to the raw touch-down position). A
 * VERTICAL drag does nothing: only the horizontal accumulated delta is used for both the
 * slop-crossing test and the value math (never `hypot`/2D distance, unlike the other faders in
 * this file, which deliberately track 2D motion for their own slop gate). A plain tap (release
 * under slop, no follow-up) is ignored; two such taps within [DOUBLE_TAP_TIMEOUT_MS] toggle the
 * value between `0.0f` and the last non-zero value (Story 2.28's `EqFader` double-tap-toggle
 * contract, not the older `MasterVolumeFader`/`Crossfader` tap-to-set contract — this is a NEW
 * component built after that paradigm shift).
 */
@Composable
fun MasterVolumeKnob(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentValue = rememberUpdatedState(value)
    // Story 2.29 (AC-4): "remembered as 1.0f initially, updated on every non-zero change."
    var lastNonZero by remember { mutableStateOf(1.0f) }
    LaunchedEffect(value) {
        if (value > 0f) lastNonZero = value
    }
    val readout = volumeReadoutText(value)
    val glowAlpha = knobGlowAlpha(value)
    val angleDegrees = knobAngleDegrees(value)
    val indicatorColor = UiColors.InkPrimary.copy(alpha = glowAlpha)
    // Story 5.9 (AC-1): capture token colour for use in drawBehind (DrawScope is not composable).
    val knobBackgroundColor = UiColors.SurfaceRaised
    val knobRimColor = UiColors.ControlTick

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(UiSpacing.S1 / 2),
    ) {
        Box(
            modifier = Modifier
                .size(KNOB_DIAMETER)
                .testTag("Master knob")
                .pointerInput(Unit) {
                    val dragRangePx = KNOB_DRAG_RANGE.toPx()
                    val touchSlopPx = TAP_TO_SET_TOUCH_SLOP.toPx()
                    // Story 2.29 (AC-4): persists ACROSS press-release cycles for the whole
                    // lifetime of this pointerInput coroutine (pointerInput(Unit) never restarts)
                    // — `null` (never a `0L` sentinel) means "no prior tap yet"; see `EqFader`'s
                    // identical Story 2.28 fix for why a magic `0L` is unsafe (a fresh gesture
                    // clock can itself start near zero, making the very first tap of a session
                    // misfire as a false "second tap").
                    var lastTapUpTimeMs: Long? = null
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
                                        change.consume()
                                        totalXDelta += deltaX
                                        // AC-3: horizontal-only slop test (never hypot/2D) — a
                                        // vertical drag must never engage rotation.
                                        if (abs(totalXDelta) > touchSlopPx) {
                                            dragging = true
                                            dragBaseValue = currentValue.value
                                            if (dragRangePx > 0f) {
                                                dragBaseValue = (dragBaseValue + totalXDelta / dragRangePx).coerceIn(0f, 1f)
                                                onValueChange(dragBaseValue)
                                            }
                                        }
                                    } else {
                                        change.consume()
                                        if (dragRangePx > 0f) {
                                            dragBaseValue = (dragBaseValue + deltaX / dragRangePx).coerceIn(0f, 1f)
                                            onValueChange(dragBaseValue)
                                        }
                                    }
                                } else {
                                    // The pointer is up or the gesture was cancelled. A cancelled
                                    // release arrives with its change consumed — never treat a
                                    // cancellation as a tap.
                                    if (!dragging && !change.isConsumed) {
                                        val now = change.uptimeMillis
                                        val previous = lastTapUpTimeMs
                                        if (previous != null && now - previous <= DOUBLE_TAP_TIMEOUT_MS) {
                                            val toggled = if (currentValue.value == 0f) lastNonZero else 0f
                                            onValueChange(toggled)
                                            lastTapUpTimeMs = null
                                        } else {
                                            lastTapUpTimeMs = now
                                        }
                                    }
                                    change.consume()
                                    break
                                }
                            }
                        }
                    }
                }
                .semantics {
                    role = Role.Button
                    contentDescription = "Master volume, $readout"
                    onClick(label = "Toggle master volume") {
                        val toggled = if (currentValue.value == 0f) lastNonZero else 0f
                        onValueChange(toggled)
                        true
                    }
                }
                .drawBehind {
                    val radiusPx = size.minDimension / 2f
                    val center = Offset(size.width / 2f, size.height / 2f)
                    drawCircle(color = knobBackgroundColor, radius = radiusPx)
                    val outlinePx = KNOB_OUTLINE_WIDTH.toPx()
                    drawCircle(color = knobRimColor, radius = radiusPx - outlinePx / 2f, style = Stroke(outlinePx))
                    val angleRadians = angleDegrees * (PI / 180.0).toFloat()
                    val indicatorLengthPx = KNOB_INDICATOR_LENGTH.toPx().coerceAtMost(radiusPx)
                    val endRadiusPx = radiusPx - 3.dp.toPx()
                    val startRadiusPx = (endRadiusPx - indicatorLengthPx).coerceAtLeast(0f)
                    val end = Offset(
                        x = center.x + endRadiusPx * cos(angleRadians),
                        y = center.y + endRadiusPx * sin(angleRadians),
                    )
                    val start = Offset(
                        x = center.x + startRadiusPx * cos(angleRadians),
                        y = center.y + startRadiusPx * sin(angleRadians),
                    )
                    drawLine(
                        color = indicatorColor,
                        start = start,
                        end = end,
                        strokeWidth = KNOB_INDICATOR_STROKE_WIDTH.toPx(),
                        cap = Stroke.DefaultCap,
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = readout,
                color = UiColors.InkPrimary,
                style = UiType.Display.copy(fontSize = 10.sp),
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.offset(y = UiSpacing.S1 / 2).testTag("Master readout"),
            )
        }
        Text(
            text = "MASTER",
            color = UiColors.InkSecondary,
            style = UiType.ControlLabel.copy(fontSize = 9.sp),
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.testTag("Master label"),
        )
    }
}
