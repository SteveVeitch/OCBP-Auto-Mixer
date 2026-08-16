package com.ocbpautomixer.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ocbpautomixer.app.ui.UiColors
import com.ocbpautomixer.app.ui.UiShapes
import com.ocbpautomixer.app.ui.UiSpacing
import com.ocbpautomixer.app.ui.UiType
import com.ocbpautomixer.core.audio.DeckTransportState
import com.ocbpautomixer.core.core.Command
import com.ocbpautomixer.core.core.ControlId
import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.DeckState
import com.ocbpautomixer.core.core.EqBand
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Story 2.8: one press-nudge per jog tap; the tap-and-hold repeat cadence. No numeric spec exists beyond UX-DR11's "small nudge"/"repeated correction" - these are placeholder-reasonable, not precision-critical. */
private const val JOG_TAP_DELTA = 0.01f
private const val JOG_HOLD_INITIAL_DELAY_MS = 300L
private const val JOG_HOLD_REPEAT_INTERVAL_MS = 120L

/**
 * Story 2.8: DESIGN.md's speed-bump token names a literal "−0.1/+0.1" delta, which cannot be a raw
 * multiplier step against this codebase's `[0.92, 1.08]` tempo range (a single bump would jump
 * more than half the entire range). `0.01f` is a 1%-of-normal-speed step per press, matching real
 * CDJ fine-tempo-nudge granularity — the button's visible label stays "−0.1"/"+0.1" per DESIGN.md's
 * literal spec (designer-facing shorthand); the applied multiplier delta is this constant.
 */
private const val SPEED_BUMP_DELTA = 0.01f


/**
 * The vertical deck strip shell (Story 2.6, UX-DR6): sync-indicator → EQ → tempo-slider →
 * progress-line → jog → transport row, top-to-bottom (Pioneer-norm "progress line ABOVE the
 * jog"). Every region above the transport row is a **non-interactive placeholder** that only
 * ever reflects [state]'s current (always-default, this story) value — no drag gestures, no
 * automation glow, no command dispatch. Real interactivity for EQ/tempo/jog/progress is Stories
 * 2.7/2.8/2.9's job (see the story's Dev Notes scope guard).
 *
 * [isLive] distinguishes a deck with a real `Deck` wired behind `MixerController` from a mere
 * [DeckState] seed — [onLoad]/[onPlayPause]/[onStop] must only ever be wired to something real
 * when `isLive` is true. Since Story 2.10 both [DeckId.DECK_1] and [DeckId.DECK_2] are live, so
 * every real call site passes `isLive = true`; the non-live branch (a disabled-ink placeholder
 * instead of the transport row) remains so a future seed-only deck still renders honestly.
 */
@Composable
fun DeckColumn(
    deckId: DeckId,
    state: DeckState,
    isLive: Boolean,
    onLoad: () -> Unit,
    onPlayPause: () -> Unit,
    onStop: () -> Unit,
    onSkip: () -> Unit,
    onEqChanged: (EqBand, Float) -> Unit,
    onTempoChanged: (Float) -> Unit,
    onSpeedBump: (Float) -> Unit,
    onJogNudge: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    // review, code review 2026-08-15: exhaustive `when` (not if/else) - a future third DeckId
    // would be a compile error here instead of silently falling into "Deck 2".
    val deckLabel = when (deckId) {
        DeckId.DECK_1 -> "Deck 1"
        DeckId.DECK_2 -> "Deck 2"
    }
    Column(
        modifier = modifier
            .fillMaxHeight()
            .background(UiColors.SurfaceBase, UiShapes.Md)
            .padding(UiSpacing.S4),
        verticalArrangement = Arrangement.spacedBy(UiSpacing.S2),
    ) {
        SyncIndicator(deckLabel = deckLabel, state = state)
        EqFaderRow(deckLabel = deckLabel, state = state, onEqChanged = onEqChanged)
        TempoSlider(deckLabel = deckLabel, state = state, onTempoChanged = onTempoChanged)
        SpeedBumpRow(onSpeedBump = onSpeedBump)
        ProgressLine(state = state)
        Jog(deckLabel = deckLabel, onJogNudge = onJogNudge)
        if (isLive) {
            TransportRow(state = state, onLoad = onLoad, onPlayPause = onPlayPause, onStop = onStop, onSkip = onSkip)
        } else {
            Text(
                text = "$deckLabel isn't wired to live audio yet.",
                color = UiColors.InkDisabled,
                style = UiType.Meta,
            )
        }
    }
}

/**
 * UX-DR13: the sync indicator (Story 2.8, AC-4; Story 2.11 / Prep B, AC-3). Color reflects
 * `ControlId.TEMPO`'s automation-engaged flag: `AccentActive` when engaged ("locked"),
 * `InkSecondary` otherwise ("unlocked") — a genuine, live, test-verifiable proxy for lock state
 * (there is no real automation engine yet to actually auto-lock BPM against, Epic 3's job — see
 * Story 2.8's Dev Notes). The numeral readout is the loaded track's real resolved BPM from
 * [DeckState.bpm] (rounded to an integer, the same `kotlin.math.round` convention the
 * `TempoSlider` readout uses — Story 2.8's review fix), or the `"--"` placeholder while no BPM is
 * resolved (analysis pending, or no track loaded). The contentDescription carries the BPM value so
 * the readout is machine-verifiable via uiautomator dump on-device (Task 8).
 */
@Composable
private fun SyncIndicator(deckLabel: String, state: DeckState) {
    val locked = state.automationEngaged.getValue(ControlId.TEMPO)
    val bpmText = state.bpm?.let { kotlin.math.round(it).toInt().toString() } ?: "--"
    Text(
        text = bpmText,
        color = if (locked) UiColors.AccentActive else UiColors.InkSecondary,
        style = UiType.Display,
        modifier = Modifier.semantics {
            // The spoken readout avoids the literal "--" placeholder for TalkBack (code review
            // 2026-08-16): unresolved BPM reads as "no BPM resolved", never "dash dash BPM". The
            // visible text keeps the "--" placeholder per Story 2.8's AC-4.
            val spoken = if (state.bpm == null) "no BPM resolved" else "$bpmText BPM"
            contentDescription = "$deckLabel sync indicator, $spoken, " + if (locked) "locked" else "unlocked"
        },
    )
}

/**
 * UX-DR7: the real, interactive 3-band EQ (Story 2.7, AC-1/AC-2/AC-3) — upgrades Story 2.6's
 * non-interactive `EqPlaceholder` with the exact same visual shell (120dp tall, 12dp wide per
 * band, `UiSpacing.S1` gaps) plus a drag gesture and the automation glow.
 */
@Composable
private fun EqFaderRow(deckLabel: String, state: DeckState, onEqChanged: (EqBand, Float) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(UiSpacing.S1)) {
        EqFader(
            value = state.eq.bass,
            automationEngaged = state.automationEngaged.getValue(EqBand.BASS.controlId),
            onValueChange = { onEqChanged(EqBand.BASS, it) },
            contentDescriptionLabel = "$deckLabel bass EQ",
        )
        EqFader(
            value = state.eq.mid,
            automationEngaged = state.automationEngaged.getValue(EqBand.MID.controlId),
            onValueChange = { onEqChanged(EqBand.MID, it) },
            contentDescriptionLabel = "$deckLabel mid EQ",
        )
        EqFader(
            value = state.eq.treble,
            automationEngaged = state.automationEngaged.getValue(EqBand.TREBLE.controlId),
            onValueChange = { onEqChanged(EqBand.TREBLE, it) },
            contentDescriptionLabel = "$deckLabel treble EQ",
        )
    }
}

/**
 * A single vertical EQ band fader (UX-DR7). Bottom = 0f, top = 1f (matches Story 2.6's
 * placeholder fill direction — not inverted). A continuous drag control, not tap-to-set, matching
 * a real DJ EQ fader's feel. Wears the automation glow (UX-DR17/AC-3, `accent-active` halo) only
 * while [automationEngaged] is true — never decorative, always reflects the live flag.
 */
@Composable
private fun EqFader(
    value: Float,
    automationEngaged: Boolean,
    onValueChange: (Float) -> Unit,
    contentDescriptionLabel: String,
) {
    var heightPx by remember { mutableStateOf(0) }
    // review, code review 2026-08-16: rememberUpdatedState so the long-lived drag-gesture
    // coroutine (pointerInput(Unit) never restarts) always reads the CURRENT authoritative value
    // when a new drag begins - fixes a real tap-to-jump bug: the previous implementation snapped
    // the value to the raw touch-down position on every onDragStart, contradicting this
    // composable's own "continuous drag, not tap-to-set" contract. Now a drag only ever moves the
    // value RELATIVE to wherever it already was, exactly like a real fader/knob.
    val currentValue = rememberUpdatedState(value)
    val valuePercent = (value.coerceIn(0f, 1f) * 100).toInt()
    Box(
        modifier = Modifier
            .width(12.dp)
            .height(120.dp)
            .onSizeChanged { heightPx = it.height }
            .then(
                if (automationEngaged) {
                    Modifier.border(BorderStroke(2.dp, UiColors.AccentActive), UiShapes.Full)
                } else {
                    Modifier
                },
            )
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
            .semantics(mergeDescendants = true) {
                contentDescription = "$contentDescriptionLabel, $valuePercent percent" +
                    if (automationEngaged) ", automation engaged" else ""
            },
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

/**
 * UX-DR8: the real, interactive CDJ-style tempo slider (Story 2.8, AC-2/AC-5). Keeps the exact
 * same visual shell Story 2.6 established (8dp-tall `UiColors.ControlTrack` track, 16dp round
 * `UiColors.ControlCap` thumb) — reads/writes against `Command.TEMPO_MIN`/`Command.TEMPO_MAX`
 * (the real, reducer-enforced range) instead of the old display-only local constants.
 *
 * Drag gesture copies `EqFader`'s corrected pattern verbatim (`rememberUpdatedState` + relative-
 * delta dragging on the horizontal axis) — a plain tap on the track must NEVER relocate the thumb
 * (AC-5/UX-DR22's literal "no drag-to-jump tempo gesture" ban is, concretely, a ban on
 * re-introducing the tap-to-jump bug Story 2.7's code review found and fixed in `EqFader`).
 */
@Composable
private fun TempoSlider(deckLabel: String, state: DeckState, onTempoChanged: (Float) -> Unit) {
    var widthPx by remember { mutableStateOf(0) }
    val currentValue = rememberUpdatedState(state.tempo)
    val automationEngaged = state.automationEngaged.getValue(ControlId.TEMPO)
    // review, code review 2026-08-16: coerced to [0.01f, 0.99f] (not [0f, 1f]) - a Row's
    // weight() modifier requires a strictly positive value; letting fraction reach exactly 0f/1f
    // at the tempo range extremes would crash. This caps the visual thumb 1% short of the true
    // TEMPO_MIN/MAX, a deliberate, harmless display-only trade-off.
    val fraction = ((state.tempo - Command.TEMPO_MIN) / (Command.TEMPO_MAX - Command.TEMPO_MIN)).coerceIn(0.01f, 0.99f)
    // review, code review 2026-08-16: kotlin.math.round (not toInt()'s truncation) so the
    // announced percentage matches the visually-displayed thumb position (e.g. 4.5 -> "+5", not "+4").
    val percentValue = kotlin.math.round((state.tempo - 1f) * 100).toInt()
    val percentDelta = if (percentValue >= 0) "+$percentValue" else "$percentValue"
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(8.dp)
            .onSizeChanged { widthPx = it.width }
            .then(
                if (automationEngaged) {
                    Modifier.border(BorderStroke(2.dp, UiColors.AccentActive), UiShapes.Full)
                } else {
                    Modifier
                },
            )
            .background(UiColors.ControlTrack, UiShapes.Full)
            .pointerInput(Unit) {
                var dragBaseValue = currentValue.value
                detectDragGestures(
                    onDragStart = { dragBaseValue = currentValue.value },
                ) { change, dragAmount ->
                    change.consume()
                    if (widthPx > 0) {
                        val range = Command.TEMPO_MAX - Command.TEMPO_MIN
                        dragBaseValue = (dragBaseValue + dragAmount.x / widthPx * range)
                            .coerceIn(Command.TEMPO_MIN, Command.TEMPO_MAX)
                        onTempoChanged(dragBaseValue)
                    }
                }
            }
            .semantics {
                role = Role.Button
                contentDescription = "$deckLabel tempo, $percentDelta percent" +
                    if (automationEngaged) ", automation engaged" else ""
            },
    ) {
        Row(modifier = Modifier.fillMaxWidth()) {
            Box(modifier = Modifier.weight(fraction))
            Box(modifier = Modifier.width(16.dp).height(16.dp).background(UiColors.ControlCap, UiShapes.Full))
            Box(modifier = Modifier.weight(1f - fraction))
        }
    }
}

/** UX-DR9: the real speed-bump buttons (Story 2.8, AC-2) — both route through the same `onSpeedBump` entry point the slider itself ultimately shares via `MixerController.onTempoChanged`, structurally guaranteeing they never disagree. */
@Composable
private fun SpeedBumpRow(onSpeedBump: (Float) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(UiSpacing.S2)) {
        SpeedBumpButton(label = "\u22120.1", onClick = { onSpeedBump(-SPEED_BUMP_DELTA) })
        SpeedBumpButton(label = "+0.1", onClick = { onSpeedBump(SPEED_BUMP_DELTA) })
    }
}

/** 40px visual circle per DESIGN.md, wrapped in a 48dp touch target (same "visual smaller than touch target" technique already used for Button/TextButton, Story 2.6's review finding). */
@Composable
private fun SpeedBumpButton(label: String, onClick: () -> Unit) {
    var pressed by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .size(48.dp)
            .semantics { role = Role.Button }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        onClick()
                        tryAwaitRelease()
                        pressed = false
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .background(if (pressed) UiColors.AccentBrand else UiColors.SurfaceRaised, UiShapes.Full),
            contentAlignment = Alignment.Center,
        ) {
            Text(label, color = UiColors.InkPrimary, style = UiType.ControlLabel)
        }
    }
}

/**
 * UX-DR12: the real progress line (Story 2.9, FR-2.2/AC-3) — keeps the exact 4dp-tall shell
 * (`ControlTrack` scrim), filled left→right by `AccentBrand` (DESIGN.md's literal progress-line
 * spec — NOT `ControlCap`, the neutral fader/thumb color every other control here uses).
 * [DeckState.positionFrames]/[DeckState.totalFrames] are an honest decode-ahead proxy, not
 * frame-accurate render-graph position (see their own KDoc) — sufficient for a progress *line*
 * per FR-2.2's literal "fills left→right, line end = track end" requirement.
 */
@Composable
private fun ProgressLine(state: DeckState) {
    val fraction = if (state.totalFrames > 0) {
        (state.positionFrames.toFloat() / state.totalFrames).coerceIn(0f, 1f)
    } else {
        0f
    }
    // review, code review 2026-08-16: the readout must clamp to totalFrames too, not just the
    // fill fraction - positionFrames can transiently overshoot totalFrames near track end
    // (AD-13's decode-ahead margin runs the ring buffer ahead of playback), which without this
    // clamp could show e.g. "5:01 / 5:00" even though the bar itself correctly stops at 100%.
    val clampedPositionFrames = if (state.totalFrames > 0) state.positionFrames.coerceAtMost(state.totalFrames) else state.positionFrames
    val currentMmSs = framesToMmSs(clampedPositionFrames)
    val totalMmSs = if (state.totalFrames > 0) framesToMmSs(state.totalFrames) else "--:--"
    Column(verticalArrangement = Arrangement.spacedBy(UiSpacing.S1)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .background(UiColors.ControlTrack)
                .semantics { contentDescription = "Track progress, $currentMmSs of $totalMmSs" },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .height(4.dp)
                    .background(UiColors.AccentBrand),
            )
        }
        Text("$currentMmSs / $totalMmSs", color = UiColors.InkSecondary, style = UiType.Display)
    }
}

/** Converts 48 kHz output frames to a "m:ss" readout (Story 2.9, UX-DR3's tabular-numeral display style). */
private fun framesToMmSs(frames: Long): String {
    val totalSeconds = frames / 48_000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "%d:%02d".format(minutes, seconds)
}

/**
 * UX-DR11: the real jog (Story 2.8, AD-4/AC-3) — 64dp circular phase-only nudge, tap/tap-and-hold
 * ONLY (no drag, unlike EQ/tempo — matches this component's own literal spec). Direction is which
 * half of the circle was pressed. Visual state (`ControlTick` idle / `AccentBrand` pressed) is a
 * DESIGN.md-literal **press-state indicator, NOT the automation glow** — `ControlId.PHASE`'s
 * automation-engaged flag is still fully real and unit-tested at the controller/reducer level
 * (Tasks 1-2), it is simply not rendered as a second border here (a deliberate scope decision, see
 * this story's Dev Notes — adding an `AccentActive` glow here would invent a third visual state
 * DESIGN.md never specifies for this component).
 */
@Composable
private fun Jog(deckLabel: String, onJogNudge: (Float) -> Unit) {
    var pressed by remember { mutableStateOf(false) }
    var lastDirectionWasSlower by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Box(
        modifier = Modifier
            .size(64.dp)
            .border(BorderStroke(2.dp, if (pressed) UiColors.AccentBrand else UiColors.ControlTick), UiShapes.Full)
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = { offset ->
                        val slower = offset.x < size.width / 2f
                        lastDirectionWasSlower = slower
                        val direction = if (slower) -1f else 1f
                        pressed = true
                        // Tap = one immediate small nudge.
                        onJogNudge(direction * JOG_TAP_DELTA)
                        val holdJob = scope.launch {
                            delay(JOG_HOLD_INITIAL_DELAY_MS)
                            // Tap-and-hold = repeated correction until released.
                            while (true) {
                                onJogNudge(direction * JOG_TAP_DELTA)
                                delay(JOG_HOLD_REPEAT_INTERVAL_MS)
                            }
                        }
                        // review, code review 2026-08-16: try/finally (not relying on
                        // tryAwaitRelease() returning normally) - defensive cleanup so holdJob is
                        // always cancelled and `pressed` always resets even if a future gesture
                        // API change or cancellation path doesn't return from tryAwaitRelease()
                        // the way it does today.
                        try {
                            tryAwaitRelease()
                        } finally {
                            holdJob.cancel()
                            pressed = false
                        }
                    },
                )
            }
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = "Jog, $deckLabel" +
                    if (pressed) (if (lastDirectionWasSlower) ", nudging slower" else ", nudging faster") else ""
            },
    )
}

/**
 * Relocates Story 2.3's `DeckOneTransportBar` logic verbatim, plus one new "Load" affordance
 * (Story 2.6), upgraded to UX-DR16's round transport-button treatment plus a `Skip` sibling
 * (Story 2.9, AC-4). `Skip`'s `onClick` is an honestly-documented no-op at every real call site
 * this story — see [TransportButton]'s own KDoc / this story's Dev Notes for the reasoning.
 */
@Composable
private fun TransportRow(
    state: DeckState,
    onLoad: () -> Unit,
    onPlayPause: () -> Unit,
    onStop: () -> Unit,
    onSkip: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(UiSpacing.S1)) {
        // review, code review 2026-08-15: explicit heightIn(min = 48.dp) - Material 2's default
        // Button/TextButton min height is 36dp, not the ≥48dp UX-DR20/FR-2.1 folded-view floor
        // this row must satisfy (the Jog placeholder already did this correctly; these did not).
        TextButton(
            onClick = onLoad,
            modifier = Modifier.heightIn(min = 48.dp).semantics { role = Role.Button },
        ) {
            Text("Load", color = UiColors.InkPrimary, style = UiType.ControlLabel)
        }
        if (state.nowPlayingTitle != null || state.statusMessage.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = state.statusMessage.ifEmpty {
                        "${state.nowPlayingTitle.orEmpty()} (${state.transportState.name.lowercase()})"
                    },
                    color = UiColors.InkPrimary,
                    style = UiType.Meta,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (state.nowPlayingTitle != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(UiSpacing.S2)) {
                        TransportButton(
                            label = if (state.transportState == DeckTransportState.PLAYING) "Pause" else "Play",
                            engaged = state.transportState == DeckTransportState.PLAYING,
                            contentDescription = if (state.transportState == DeckTransportState.PLAYING) "Pause" else "Play",
                            onClick = onPlayPause,
                        )
                        TransportButton(
                            label = "Stop",
                            engaged = false,
                            contentDescription = "Stop",
                            onClick = onStop,
                        )
                        TransportButton(
                            label = "Skip",
                            engaged = false,
                            contentDescription = "Skip",
                            onClick = onSkip,
                        )
                    }
                }
            }
        }
    }
}

/**
 * UX-DR16: the real transport button (Story 2.9, AC-4) — "≥48dp round button; surface-raised
 * idle, accent-brand engaged." A single 48dp circular `Box` (the visual circle IS the touch
 * target here — unlike `SpeedBumpButton`'s smaller-visual-inside-larger-target technique, a
 * ≥48dp circle satisfies AC-4's literal size requirement directly, so no inner/outer split is
 * needed). Uses `detectTapGestures` (not `Modifier.clickable`) purely to stay consistent with
 * this file's other custom-gesture controls; a transport tap has no press-and-hold semantics to
 * handle, so no `tryAwaitRelease`-based hold-state is needed here (unlike `SpeedBumpButton`'s
 * fire-on-press pattern). `elevation`/shadow is never applied anywhere in this codebase's
 * components (AC's flat-tonal-layering rule) — a plain `Modifier.background` shape needs none.
 *
 * `Skip`'s call sites pass `engaged = false` unconditionally — it has no "engaged" concept (same
 * as `Stop`) and its `onClick` is an honestly-documented no-op until Story 3.6 gives it real
 * advance-now behavior (Epic 3's picker/MixPlan/queue does not exist yet — see this story's Dev
 * Notes for the full reasoning); this composable itself is agnostic to that — it renders
 * correctly today regardless of what `onClick` eventually does.
 */
@Composable
private fun TransportButton(
    label: String,
    engaged: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .background(if (engaged) UiColors.AccentBrand else UiColors.SurfaceRaised, UiShapes.Full)
            .semantics {
                role = Role.Button
                this.contentDescription = contentDescription
            }
            .pointerInput(Unit) {
                detectTapGestures(onTap = { onClick() })
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = UiColors.InkPrimary, style = UiType.ControlLabel)
    }
}
