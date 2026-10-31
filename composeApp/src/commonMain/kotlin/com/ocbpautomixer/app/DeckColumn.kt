package com.ocbpautomixer.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ocbpautomixer.app.ui.UiColors
import com.ocbpautomixer.app.ui.UiShapes
import com.ocbpautomixer.app.ui.UiSpacing
import com.ocbpautomixer.app.ui.UiType
import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.core.Command
import com.ocbpautomixer.core.core.ControlId
import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.DeckState
import com.ocbpautomixer.core.core.EqBand
import com.ocbpautomixer.core.core.schedule.BarPhaseMath
import com.ocbpautomixer.core.core.schedule.TransitionPlanner
import com.ocbpautomixer.core.audio.GainRamp
import com.ocbpautomixer.core.audio.DeckTransportState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Story 2.8: one press-nudge per jog tap; the tap-and-hold repeat cadence. No numeric spec exists beyond UX-DR11's "small nudge"/"repeated correction" - these are placeholder-reasonable, not precision-critical. */
private const val JOG_TAP_DELTA = 0.01f
private const val JOG_HOLD_INITIAL_DELAY_MS = 300L
private const val JOG_HOLD_REPEAT_INTERVAL_MS = 120L

/**
 * Movement threshold below which a press-and-release counts as tap-to-set rather than a drag.
 * A fixed, project-owned value (not the platform's own ViewConfiguration.touchSlop) so the
 * tap/drag boundary is identical on Android and Windows (NFR-1) rather than drifting with
 * platform/density defaults.
 */
private val TAP_TO_SET_TOUCH_SLOP = 8.dp

/**
 * Story 2.28 (AC-3): the double-tap detection window for [EqFader]'s double-tap-to-toggle
 * gesture — two releases (each under [TAP_TO_SET_TOUCH_SLOP], i.e. genuine taps, not drags)
 * within this many milliseconds of each other count as one double-tap. `300L` matches Android's
 * own standard double-tap timeout (`ViewConfiguration.getDoubleTapTimeout()`), kept as an
 * explicit project-owned constant (like [TAP_TO_SET_TOUCH_SLOP] above) so the value is identical
 * on Android and Windows (NFR-1) rather than drifting with a platform default.
 */
private const val DOUBLE_TAP_TIMEOUT_MS = 300L

/**
 * Story 2.28 (AC-3): the pure double-tap toggle rule [EqFader] applies — extracted so it is
 * unit-testable from `composeApp`'s desktop test source set without a Compose harness. Exact
 * `0.0f`/`0.5f` equality is safe here: both are values only ever reached by this same function's
 * own prior output, a drag/load/reset landing on flat (`EqState()`'s default `0.5f`), or a
 * previous full-cut (this function's own `0.0f` branch) — never an arbitrary float a real-world
 * drag would leave behind (which correctly falls into the `else -> 0.0f` branch below).
 */
internal fun eqDoubleTapToggle(value: Float): Float = when (value) {
    0.0f -> 0.5f
    0.5f -> 0.0f
    else -> 0.0f
}

/**
 * Story 2.8: DESIGN.md's speed-bump token names a literal "−0.1/+0.1" delta, which cannot be a raw
 * multiplier step against this codebase's `[0.9091, 1.1112]` tempo range (the Story 5.5 reciprocal
 * bounds `1/1.10 ≈ 0.9091` … `1/0.90 ≈ 1.1112`; a single bump would jump more than half the entire
 * range). `0.01f` is a 1%-of-normal-speed step per press, matching real
 * CDJ fine-tempo-nudge granularity — the button's visible label stays "−0.1"/"+0.1" per DESIGN.md's
 * literal spec (designer-facing shorthand); the applied multiplier delta is this constant.
 */
private const val SPEED_BUMP_DELTA = 0.01f

/**
 * The speed-bump label's own text style — deliberately smaller than [UiType.ControlLabel]'s 14sp.
 * Owner-reported on the Fold7: at 14sp the "−0.1"/"+0.1" glyphs wrapped onto a second line inside
 * the 40dp visual circle (the device's larger system font scale pushes the label's measured width
 * past the circle's inner width). 11sp keeps the label on a single line at the font scales the
 * Fold7 offers while staying legible; [SpeedBumpButton] additionally pins `maxLines = 1` +
 * `softWrap = false` so no future type-scale change can silently re-wrap it — the label may clip
 * at extreme scales, but it never breaks onto a new line.
 */
private val SPEED_BUMP_LABEL_STYLE = UiType.ControlLabel.copy(fontSize = 11.sp)

/**
 * Story 2.20 (AC-3): the jog cluster's concentric-circle dimensions/stroke — DESIGN.md's `jog`
 * token specifies no dash-length/inner-diameter numbers (only the 64dp outer size, already
 * captured pre-story), so these are new, named, "placeholder-reasonable, not precision-critical"
 * constants, same class as [JOG_TAP_DELTA]/[SPEED_BUMP_DELTA] above.
 */
private val JOG_OUTER_DIAMETER = 64.dp
private val JOG_INNER_DIAMETER = 30.dp
private val JOG_OUTER_STROKE_WIDTH = 2.dp
private val JOG_INNER_STROKE_WIDTH = 1.dp
private val JOG_DASH_LENGTH = 6.dp
private val JOG_DASH_GAP = 4.dp

/**
 * Story 2.20 second-pass review (patch, git-history-verified regression): the Load hit-test zone,
 * decoupled from [JOG_INNER_DIAMETER] (the smaller, mockup-accurate 30dp DRAWN circle) — the old
 * per-deck "Load" `TextButton` this cluster replaced carried an explicit
 * `Modifier.heightIn(min = 48.dp)` (code review 2026-08-15: "Material 2's default Button/
 * TextButton min height is 36dp, not the >=48dp UX-DR20/FR-2.1 folded-view floor"); the Jog
 * redesign lost that floor by hit-testing directly against the 30dp visual radius. This restores
 * it without shrinking the drawn circle, same "bigger invisible touch zone around a smaller
 * visual" technique [SpeedBumpButton]/[EqFader]/[TempoSlider] use.
 */
private val JOG_LOAD_HIT_DIAMETER = 48.dp

/**
 * Story 5-4: the waveform strip's glanceable height — ~3.5x the 4px progress line, small enough
 * not to crowd the deck column on either fold state (UX-DR20's "folded stays glanceable").
 */
private val WAVEFORM_STRIP_HEIGHT = 24.dp

/** Story 5-4: the mix-start/mix-end boundary lines' width (delimiting the accent-active mix-zone band). */
private val WAVEFORM_STRIP_MARKER_WIDTH = 2.dp

/**
 * Story 5-4 (defensive, `TransitionPlanner.MAX_CANDIDATE_BARS` spirit): a grid so dense that more
 * ticks could fit is unrenderable anyway (beats closer than ~half a pixel cannot be drawn
 * distinctly) and indicates a corrupt/degenerate analysis, not a real grid. Realistic 60–180 BPM
 * tracks produce at most a few thousand beats over any track length; this cap exists purely so a
 * pathological grid can never balloon the strip's tick work.
 */
private const val MAX_GRID_TICKS = 4096


/**
 * The vertical deck strip shell (Story 2.6, UX-DR6; redesigned to match the mockup in Story 2.20):
 * deck-header (deck-id + sync-indicator) → now-playing → EQ → tempo-slider → speed-bump →
 * progress-line → jog cluster, top-to-bottom (Pioneer-norm "progress line ABOVE the jog"). No
 * per-deck transport row and no per-deck Load button exist any more — Play/Pause/Stop/Skip are a
 * single shared control living in `MixerScreen` (Story 2.20 AC-4/AC-5); loading a track is now the
 * jog cluster's inner-circle affordance (AC-3). Story 2.20 review (deck-switch affordance): the
 * deck header doubles as a tap target that aims the shared transport at THIS deck
 * ([isTransportTargeted] reflects the live override so true state holds); when
 * [onSelectTransportDeck] is `null` (folded view, seed-only decks) the header is an inert label.
 *
 * [isLive] distinguishes a deck with a real `Deck` wired behind `MixerController` from a mere
 * [DeckState] seed. Since Story 2.10 both [DeckId.DECK_1] and [DeckId.DECK_2] are live, so every
 * real call site passes `isLive = true`; the non-live branch (a disabled-ink placeholder instead
 * of the whole deck body) remains so a future seed-only deck still renders honestly. Story 2.20
 * broadens this gate from "just the old transport slot" to the ENTIRE body (header through jog
 * cluster) — a safe, deliberate simplification: zero production `isLive = false` call sites exist
 * today (both decks have been live since Story 2.10).
 */
@Composable
fun DeckColumn(
    deckId: DeckId,
    state: DeckState,
    isLive: Boolean,
    isTransportTargeted: Boolean = false,
    onSelectTransportDeck: (() -> Unit)? = null,
    // Story 2.30 (AC-1/AC-2): the OTHER deck's state, needed to derive live BPM accuracy
    // (`syncAccuracy`) and a tap-to-sync handler for THIS deck's own SyncIndicator. Nullable with
    // a `null` default so the many pre-existing test call sites (FaderTapToSetTest.kt) that don't
    // care about sync accuracy need no changes — a `null` otherState renders GRAY unless this
    // deck's own automation-engaged flag carries the single-deck fallback.
    otherState: DeckState? = null,
    onSyncToPlaying: () -> Unit = {},
    onLoad: () -> Unit,
    onEqChanged: (EqBand, Float) -> Unit,
    onGainChanged: (Float) -> Unit,
    onTempoChanged: (Float) -> Unit,
    onSpeedBump: (Float) -> Unit,
    onJogNudge: (Float) -> Unit,
    onSeekRequested: (Long) -> Unit,
    mixWindowBars: Int,
    // Story 5-4 (AC: waveform strip): the loaded track's sidecar waveform-overview bins, fetched
    // per nowPlayingTrackId at the composition boundary and threaded to ALL DeckColumn call sites
    // (both fold states). Nullable with a `null` default so pre-existing test call sites
    // (FaderTapToSetTest.kt) compile unchanged — a null value renders no strip (Story 5-1's
    // parameter-threading precedent). Deliberately NOT MixerState (Dev Notes contract boundary).
    waveform: List<Float>? = null,
    // Story 5.11 (FR-2.6 AC-1/AC-6): per-deck START/STOP + CUE transport group. `autoDjEngaged`
    // is the control-mode gate (D3/D4): engaged → THIS group hidden (the shared transport row +
    // fade-length chips own the bar), disengaged → group shown. `onStartStop` routes to
    // `MixerController.onStartStop(deckId)`; `onCuePressed`/`onCueReleased` to the same-named
    // controller methods (already-deck-scoped — MixerScreen threads the per-deck lambdas).
    // Defaulted so the many pre-existing test call sites (FaderTapToSetTest.kt etc.) compile
    // unchanged; the real wiring lives in App.kt.
    autoDjEngaged: Boolean = false,
    onStartStop: () -> Unit = {},
    onCuePressed: () -> Unit = {},
    onCueReleased: () -> Unit = {},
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
        if (isLive) {
            DeckHeader(
                deckLabel = deckLabel,
                state = state,
                isTransportTargeted = isTransportTargeted,
                onSelect = onSelectTransportDeck,
                otherState = otherState,
                onSyncToPlaying = onSyncToPlaying,
            )
            NowPlaying(state = state)
            // Story 2.26 (gain fader, sprint-change-proposal-2026-09-10-gain-fader.md): the
            // per-deck gain fader sits LEFT of the EQ cluster in the SAME row band, double-spaced
            // (UiSpacing.S4 = 16dp = twice the EqFaderRow-internal S1 = 4dp gaps) so it reads as
            // the AD-21 gain node, separate from the 3-band EQ, not a fourth band. The EQ trio
            // recenters in the remaining width. Same full-size in both fold states (the deck
            // column defines the folded layout too — no per-fold resizing precedent exists).
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(UiSpacing.S4, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GainFader(deckLabel = deckLabel, state = state, onGainChanged = onGainChanged)
                Box(modifier = Modifier.weight(1f)) {
                    EqFaderRow(deckLabel = deckLabel, state = state, onEqChanged = onEqChanged)
                }
            }
            TempoSlider(deckLabel = deckLabel, state = state, onTempoChanged = onTempoChanged)
            SpeedBumpRow(onSpeedBump = onSpeedBump)
            ProgressLine(state = state, onSeekRequested = onSeekRequested, mixWindowBars = mixWindowBars, waveform = waveform)
            // Story 5.11 (FR-2.6): the per-deck START/STOP + CUE group and the jog cluster share
            // one row band — group LEFT, jog RIGHT (`weight(1f)` keeps the jog's internal
            // centering intact). Same `UiSpacing.S4` gap pattern as the gain/EQ band above. The
            // control-mode gate hides the group entirely while auto-DJ is engaged (D3/D4) — the
            // shared transport row + fade-length chips own the bar in that mode.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(UiSpacing.S4),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!autoDjEngaged) {
                    DeckTransportGroup(
                        deckLabel = deckLabel,
                        state = state,
                        onStartStop = onStartStop,
                        onCuePressed = onCuePressed,
                        onCueReleased = onCueReleased,
                    )
                }
                JogCluster(
                    deckLabel = deckLabel,
                    onLoad = onLoad,
                    onJogNudge = onJogNudge,
                    modifier = Modifier.weight(1f),
                )
            }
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
 * The mockup's `.deck-header` row (Story 2.20, AC-1): a visible deck-id label beside the existing
 * [SyncIndicator]. Story 2.20 review (deck-switch affordance): when [onSelect] is non-`null` the
 * row is a button that aims the shared transport at this deck; [isTransportTargeted] visibly marks
 * the currently-aimed deck (label in `accent-active`) and reports selection to TalkBack so the
 * true state is verifiable on-device.
 *
 * **Story 2.20 second-pass review (patches #4/#5).** Deliberately does NOT use
 * `Modifier.clickable` — that modifier always merges descendant semantics into one node
 * (`mergeDescendants = true` internally, with no way to opt out), which would swallow
 * [SyncIndicator]'s own independent accessibility stop into this row's single combined
 * announcement — the exact bug class this same commit already diagnosed and fixed for the Jog's
 * inner "Load" circle a few dozen lines away (see [Jog]'s own KDoc). Instead: a manual
 * `pointerInput`/`detectTapGestures` drives the raw tap, and a plain (non-merging) `semantics`
 * block exposes an `onClick` handler for TalkBack — the same technique [Jog]'s outer ring and
 * [SpeedBumpButton] already use elsewhere in this file, deliberately without `clickable`. Also
 * gains a `>=48dp` height floor (`heightIn(min = 48.dp)`, this file's own established touch-target
 * convention — a one-line label could otherwise be as short as ~24-34dp).
 */
@Composable
private fun DeckHeader(
    deckLabel: String,
    state: DeckState,
    isTransportTargeted: Boolean,
    onSelect: (() -> Unit)?,
    otherState: DeckState?,
    onSyncToPlaying: () -> Unit,
) {
    val modifier = if (onSelect != null) {
        val select = onSelect
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .pointerInput(Unit) {
                detectTapGestures(onTap = { select() })
            }
            .semantics {
                role = Role.Button
                selected = isTransportTargeted
                contentDescription = "$deckLabel, " +
                    if (isTransportTargeted) "transport aimed at this deck" else "tap to aim the transport at this deck"
                onClick(label = "Select deck") {
                    select()
                    true
                }
            }
    } else {
        Modifier.fillMaxWidth()
    }
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = deckLabel.uppercase(),
            // The aimed deck's label flips to the "active" accent (same color the sync lock uses),
            // keeping a visible affordance for the deck-switch target — no chrome, tokens only.
            color = if (isTransportTargeted) UiColors.AccentActive else UiColors.InkPrimary,
            style = UiType.ControlLabel,
        )
        SyncIndicator(deckLabel = deckLabel, state = state, otherState = otherState, onSyncToPlaying = onSyncToPlaying)
    }
}

/**
 * Story 2.20 (AC-2, review patch): renders the tempo-adjusted "SYNC nnn" numeral —
 * `round(bpm * tempo)`, `"--"` while no BPM is resolved (analysis pending or no track loaded).
 * A pure string function so AC-7's calculation, including the placeholder path, is unit-testable
 * from `composeApp`'s desktop test source set without a Compose harness.
 */
internal fun syncBpmText(bpm: Float?, tempo: Float): String =
    bpm?.let { kotlin.math.round(it * tempo).toInt().toString() } ?: "--"

/**
 * Story 2.30 (request 11): the derived BPM-accuracy state a [SyncIndicator] renders as its
 * leading accent circle. A pure ternary classification kept OUT of the composable so it stays
 * unit-testable from `composeApp`'s desktop test source set without a Compose harness (Task 2).
 */
internal enum class SyncAccuracy { GREEN, RED, GRAY }

/**
 * Story 2.30 (AC-1): the accuracy tolerance — decks whose *effective* (tempo-adjusted) BPMs sit
 * within this many BPM of each other read as genuinely in-sync (GREEN); beyond it, RED. Proposal
 * §4.4's design decision: "loose enough to accommodate rounding... tight enough to be musically
 * meaningful," explicitly called out as adjustable here if the owner ever wants a tighter value.
 */
internal const val SYNC_ACCURACY_TOLERANCE_BPM = 0.5f

/**
 * Story 2.30 (AC-1): derives [SyncAccuracy] for ONE deck (`ownBpm`/`ownTempo`) relative to the
 * OTHER deck (`otherBpm`/`otherTempo`) — never a raw-`bpm`-only comparison (see the worked example
 * in this story's Dev Notes: bpm=174/tempo=1.0 vs bpm=174/tempo=1.02 is a genuine ~3.5 BPM drift,
 * invisible to a raw-bpm-only check). GREEN when both decks resolve a BPM and the drift is within
 * [SYNC_ACCURACY_TOLERANCE_BPM]; RED when both resolve but drift beyond it; GRAY when neither deck
 * resolves a BPM or THIS deck itself has none. The single-deck fallback (only one deck resolved):
 * GREEN iff this deck's own `ControlId.TEMPO` automation-engaged flag is already true (the exact
 * pre-2.30 color proxy, preserved verbatim as a graceful degradation), GRAY otherwise — there is no
 * comparison to make yet, so no accuracy claim is safe to render as green.
 */
internal fun syncAccuracy(
    ownBpm: Float?,
    ownTempo: Float,
    ownAutomationLocked: Boolean,
    otherBpm: Float?,
    otherTempo: Float,
): SyncAccuracy {
    if (ownBpm == null) return SyncAccuracy.GRAY
    if (otherBpm == null) return if (ownAutomationLocked) SyncAccuracy.GREEN else SyncAccuracy.GRAY
    val drift = kotlin.math.abs(ownBpm * ownTempo - otherBpm * otherTempo)
    return if (drift <= SYNC_ACCURACY_TOLERANCE_BPM) SyncAccuracy.GREEN else SyncAccuracy.RED
}

/** Story 2.30 (AC-1): the accent circle's fixed size — `UiShapes.Full`, 12dp diameter. */
private val SYNC_ACCURACY_CIRCLE_DIAMETER = 12.dp

/**
 * UX-DR13: the sync indicator (Story 2.8, AC-4; Story 2.11 / Prep B, AC-3; Story 2.30, requests
 * 11/12). Story 2.30 replaces the prior `ControlId.TEMPO`-automation-engaged color proxy (a deck
 * could read "locked" while its effective BPM actually drifted) with a genuine derived-accuracy
 * circle ([syncAccuracy]) rendered immediately left of the "SYNC nnn" numeral — green
 * (`accent-active`, accurate), red (`failure`, inaccurate), or gray (`ink-disabled`, no comparison
 * possible yet). The numeral itself is unchanged (Story 2.20 AC-2: tempo-ADJUSTED effective BPM,
 * `round(bpm * tempo)`, `"SYNC --"` while unresolved).
 *
 * Request 12: tapping the label always dispatches [onSyncToPlaying] for THIS deck — the no-op
 * guard for "this deck is actually the one playing" lives entirely in
 * `MixerReducer`'s `SyncToPlaying` branch (AC-3/AC-4), not here, so a stale/duplicate tap can
 * never mis-fire from a UI-side race. `Modifier.clickable` is used deliberately here (unlike
 * [DeckHeader]'s own outer row) — [DeckHeader]'s KDoc already documents its own manual
 * `pointerInput` + non-merging `semantics` specifically so this composable's OWN independent
 * accessibility stop is never swallowed into [DeckHeader]'s combined announcement; `clickable`'s
 * merge only reaches down into THIS composable's own two children (the decorative circle `Box`,
 * which carries no semantics of its own, and the `Text` numeral), never up into the deck-label
 * row around it.
 */
@Composable
private fun SyncIndicator(deckLabel: String, state: DeckState, otherState: DeckState?, onSyncToPlaying: () -> Unit) {
    val accuracy = syncAccuracy(
        ownBpm = state.bpm,
        ownTempo = state.tempo,
        ownAutomationLocked = state.automationEngaged.getValue(ControlId.TEMPO),
        otherBpm = otherState?.bpm,
        otherTempo = otherState?.tempo ?: 1f,
    )
    val circleColor = when (accuracy) {
        SyncAccuracy.GREEN -> UiColors.AccentActive
        SyncAccuracy.RED -> UiColors.Failure
        SyncAccuracy.GRAY -> UiColors.InkDisabled
    }
    val accuracyDescription = when (accuracy) {
        SyncAccuracy.GREEN -> "accurate"
        SyncAccuracy.RED -> "inaccurate"
        SyncAccuracy.GRAY -> "no BPM"
    }
    val bpmText = syncBpmText(state.bpm, state.tempo)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(UiSpacing.S1),
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clickable(onClick = onSyncToPlaying)
            .semantics {
                role = Role.Button
                // The spoken readout avoids the literal "--" placeholder for TalkBack (code review
                // 2026-08-16 precedent): unresolved BPM reads as "no BPM resolved", never "dash
                // dash BPM". The visible text keeps the "--" placeholder per Story 2.8's AC-4.
                val spoken = if (state.bpm == null) "no BPM resolved" else "$bpmText BPM"
                contentDescription = "$deckLabel sync indicator, $spoken, $accuracyDescription"
                onClick(label = "Sync to playing deck") {
                    onSyncToPlaying()
                    true
                }
            },
    ) {
        Box(
            modifier = Modifier
                .size(SYNC_ACCURACY_CIRCLE_DIAMETER)
                .background(circleColor, UiShapes.Full),
        )
        Text(
            text = "SYNC $bpmText",
            color = UiColors.InkPrimary,
            // Story 2.25: SYNC BPM sits at the same size as the deck-id label beside it
            // (ControlLabel) so the deck header reads cohesively — no oversized numeral
            // dominating the row (W4). Unchanged by Story 2.30 — only the color MEANING moved
            // (from this text's own color to the leading circle's color); the numeral's own
            // color is now the neutral ink-primary token, matching the deck-id label beside it.
            style = UiType.ControlLabel,
        )
    }
}

/**
 * Story 2.20 (AC-1): the new now-playing block — title on its own line, "{artist} · {bpm} bpm"
 * below (graceful degradation via the same `listOfNotNull(...).joinToString(" \u00B7 ")` shape
 * `LibraryScreen.kt`'s `LibraryTrack.metaLabel()` already uses). Reads [DeckState.bpm] directly —
 * the raw, un-adjusted tag/detected BPM; the tempo-adjusted SYNC reading is [SyncIndicator]'s job
 * (AC-2), never this block's. Cold-open placeholder (`EXPERIENCE.md`'s approved Voice & Tone
 * microcopy) when no track has ever loaded. Title-text style choice
 * (`MaterialTheme.typography.body1`) mirrors `LibraryScreen.kt`'s `LibraryRow` precedent — none of
 * [UiType]'s 3 named roles fit a title-weight text, and `DESIGN.md` names no dedicated
 * now-playing token.
 *
 * Story 2.24: the deck-column surface for `DeckState.statusMessage` (the transient
 * engine/analysis/pool feedback lines: ANALYZING, ANALYSIS_FAILED, CANNOT_PLAY, POOL_EXHAUSTED,
 * MIX_CYCLE_*, lastError). In the LOADED branch the status is relocated onto the "{artist} · {bpm} bpm"
 * meta line, appended with " - " (the persistent "Next track in N bars." producer was removed in Story
 * 2.24 — see MixerController, so that line never appears). The reducer clears `statusMessage` to "" on
 * task success, so the message + prefix disappear automatically. In the COLD-OPEN branch (no track yet,
 * no BPM meta line to append to) the status keeps rendering on its own line via [StatusMessageLine].
 */
@Composable
private fun NowPlaying(state: DeckState) {
    // A local val (not the property access directly) - smart-casting String? -> String across a
    // module boundary (DeckState is sharedCore, this file is composeApp) is unreliable in Kotlin;
    // capturing into a local var lets the compiler track the null-check correctly.
    val title = state.nowPlayingTitle
    if (title == null) {
        Column(verticalArrangement = Arrangement.spacedBy(UiSpacing.S1)) {
            Text(text = "Pick a track to start the set.", color = UiColors.InkSecondary, style = UiType.Meta)
            StatusMessageLine(state = state)
        }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(UiSpacing.S1)) {
        Text(
            text = title,
            color = UiColors.InkPrimary,
            style = MaterialTheme.typography.body1,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val bpmText = state.bpm?.let { "${kotlin.math.round(it).toInt()} bpm" }
        val metaParts = listOfNotNull(state.nowPlayingArtist?.trim()?.takeIf { it.isNotEmpty() }, bpmText)
        val status = state.statusMessage
        if (metaParts.isNotEmpty() || status.isNotEmpty()) {
            val base = metaParts.joinToString(" \u00B7 ")
            // Story 2.24: transient status feedback is relocated onto the BPM meta line, appended
            // with " - " (e.g. "{artist} · {bpm} bpm - Mix resumed."). The reducer clears
            // statusMessage to "" on success, so the message + prefix disappear on task completion,
            // leaving the bare BPM line. A leading dash is avoided when there is no artist/BPM yet.
            Text(
                text = when {
                    status.isEmpty() -> base
                    base.isEmpty() -> status
                    else -> "$base - $status"
                },
                color = UiColors.InkSecondary,
                style = UiType.Meta,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Story 2.24: the single-line status renderer inside the COLD-OPEN branch of [NowPlaying] (no track
 * loaded — there is no "{artist} · {bpm} bpm" meta line to relocate the status onto). Shows
 * `DeckState.statusMessage` verbatim in `InkSecondary` `meta` when non-empty — nothing otherwise.
 * In the loaded branch the status is appended to the meta line, not rendered here.
 * `InkSecondary` (not `InkDisabled`) because UX-DR23's AA contrast floor holds for every rendered
 * text-on-token combo on `surface-base`.
 */
@Composable
private fun StatusMessageLine(state: DeckState) {
    if (state.statusMessage.isNotEmpty()) {
        Text(
            text = state.statusMessage,
            color = UiColors.InkSecondary,
            style = UiType.Meta,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * UX-DR7: the real, interactive 3-band EQ (Story 2.7, AC-1/AC-2/AC-3) — upgrades Story 2.6's
 * non-interactive `EqPlaceholder` with the exact same visual shell (120dp tall, `UiSpacing.S1`
 * gaps) plus a drag gesture and the automation glow. Story 2.20 second-pass review (user-reported
 * patch #2): the visual band widened 12dp -> 22dp (matching `mixer-unfolded.html`'s own
 * `.fader-track-wrap{width:22px}`), each wrapped in a >=48dp invisible touch zone — see
 * [EqFader]'s own KDoc.
 */
@Composable
private fun EqFaderRow(deckLabel: String, state: DeckState, onEqChanged: (EqBand, Float) -> Unit) {
    // Story 2.20 second-pass review (user-reported patch #1): centered, matching this file's own
    // JogCluster precedent (already correct) and mixer-unfolded.html/mixer-folded.html's shared
    // `.deck-body{align-items:center}` wrapper - previously left-aligned by omission.
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(UiSpacing.S1, Alignment.CenterHorizontally),
    ) {
        // Story 2.28 (request 6, AC-4): each band's fader + visual-only "LF"/"MF"/"HF" label sits
        // in its own Column, spaced UiSpacing.S1 below the fader's own 48dp touch zone. Purely
        // decorative — TalkBack still carries the full role name via the fader's own
        // contentDescription (unchanged), never duplicated onto these Text labels.
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(UiSpacing.S1)) {
            EqFader(
                value = state.eq.bass,
                automationEngaged = state.automationEngaged.getValue(EqBand.BASS.controlId),
                onValueChange = { onEqChanged(EqBand.BASS, it) },
                contentDescriptionLabel = "$deckLabel bass EQ",
            )
            Text(text = "LF", color = UiColors.InkSecondary, style = UiType.ControlLabel)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(UiSpacing.S1)) {
            EqFader(
                value = state.eq.mid,
                automationEngaged = state.automationEngaged.getValue(EqBand.MID.controlId),
                onValueChange = { onEqChanged(EqBand.MID, it) },
                contentDescriptionLabel = "$deckLabel mid EQ",
            )
            Text(text = "MF", color = UiColors.InkSecondary, style = UiType.ControlLabel)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(UiSpacing.S1)) {
            EqFader(
                value = state.eq.treble,
                automationEngaged = state.automationEngaged.getValue(EqBand.TREBLE.controlId),
                onValueChange = { onEqChanged(EqBand.TREBLE, it) },
                contentDescriptionLabel = "$deckLabel treble EQ",
            )
            Text(text = "HF", color = UiColors.InkSecondary, style = UiType.ControlLabel)
        }
    }
}

/**
 * Story 2.26 (sprint-change-proposal-2026-09-10-gain-fader.md): the per-deck gain fader — a pure
 * wrapper over the SAME [EqFader] shell/gesture/glow contract as the EQ bands (tap-to-set +
 * relative drag, `>=48dp` touch target, `accent-active` automation glow, TalkBack with role and
 * automation-engaged state — UX-DR7/UX-DR17/UX-DR23), reading the deck's automation envelope.
 *
 * The displayed value follows the "whoever is driving it, the surface agrees" rule (AD-3/FR-2.3):
 * while automation drives (ControlId.GAIN engaged) it reads the LIVE envelope mirror —
 * `gainEnvelope.gainAt(positionFrames)` (the same honest decode-ahead proxy the progress line
 * uses; the decode-ahead ring runs measurably ahead of audible, so the knob leads the sounding
 * level by up to that margin — documented in the proposal); once the user holds, the mirror is
 * ignored and the held [DeckState.gain] value shows.
 */
@Composable
private fun GainFader(deckLabel: String, state: DeckState, onGainChanged: (Float) -> Unit) {
    // Story 2.28 (request 6, AC-4): a visual-only "G" label below the fader's own touch zone,
    // same Column/spacing technique as EqFaderRow's LF/MF/HF labels.
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(UiSpacing.S1)) {
        EqFader(
            value = gainReadback(state),
            automationEngaged = state.automationEngaged.getValue(ControlId.GAIN),
            onValueChange = onGainChanged,
            contentDescriptionLabel = "$deckLabel gain",
        )
        Text(text = "G", color = UiColors.InkSecondary, style = UiType.ControlLabel)
    }
}

/** Story 2.26: the pure value-readback rule the gain fader displays — unit-testable from `composeApp` desktopTest without a Compose harness. */
internal fun gainReadback(state: DeckState): Float {
    val engaged = state.automationEngaged.getValue(ControlId.GAIN)
    return if (engaged) {
        state.gainEnvelope?.gainAt(state.positionFrames)?.coerceIn(0f, 1f) ?: GainRamp.IDENTITY_GAIN
    } else {
        state.gain.coerceIn(0f, 1f)
    }
}

/**
 * A single vertical EQ band fader (UX-DR7). Bottom = 0f, top = 1f (matches Story 2.6's
 * placeholder fill direction — not inverted). Wears the automation glow
 * (UX-DR17/AC-3, `accent-active` halo) only while [automationEngaged] is true — never decorative,
 * always reflects the live flag.
 *
 * **Story 2.28 (request 5, AC-3): double-tap toggle supersedes tap-to-set.** The Story 2.21
 * tap-to-set gesture documented below is REMOVED — a plain single tap (release under
 * [TAP_TO_SET_TOUCH_SLOP] with no second tap following within [DOUBLE_TAP_TIMEOUT_MS]) is now
 * ignored entirely. In its place: two such taps in quick succession toggle the band —
 * `0.0f → 0.5f` (flat), `0.5f → 0.0f` (full cut), any other value → `0.0f` (full cut is the
 * first double-tap's action from a dragged position; toggle is the repeat action) — see
 * [eqDoubleTapToggle]. The double-tap dispatches through the exact same [onValueChange] callback
 * a drag already uses, so it engages the identical EQ automation-resume timer path
 * (`isUserInitiated = true`) with no separate wiring needed. Deliberately implemented as
 * hand-rolled timing state INSIDE this composable's own single `pointerInput` block (via
 * `PointerInputChange.uptimeMillis`, comparing consecutive non-dragging releases) rather than a
 * second, sibling `Modifier.pointerInput(Unit) { detectTapGestures(onDoubleTap = ...) }` block:
 * the existing manual drag loop unconditionally consumes every pre-slop pointer move (see the
 * "Story 2.21 second-pass review" comment below), and Compose's own `detectTapGestures` cancels
 * its tap tracking on any already-consumed change during the press — a second, independent
 * `pointerInput` block would therefore never reliably observe a clean tap/double-tap once ANY
 * sibling block on the same node consumes press-phase events, an interference risk not worth
 * taking when the single-block approach is just as simple and fully self-contained.
 *
 * **Story 2.21: dual-gesture contract (superseded above).** Tap-to-set and relative-delta drag
 * were both the deliberate, intentional contract (see `sprint-change-proposal-2026-09-01.md`
 * §4.2) — a tap under [TAP_TO_SET_TOUCH_SLOP] jumped the value to the tapped absolute position
 * (`1f - offset.y / heightPx`, bottom-anchored), and a press that passes the slop falls into the
 * existing relative-delta drag unchanged. This **superseded** the "continuous drag, not
 * tap-to-set" language and the Story 2.7 tap-to-jump-bug-fix history documented below as a
 * conscious product-direction change; the drag path here only engages after the slop is exceeded,
 * so it never re-snaps to the raw touch-down point (the bug Story 2.7's review found and fixed).
 * Story 2.28 now supersedes tap-to-set itself with double-tap-to-toggle (above) — the DRAG path
 * itself is completely unchanged by this story.
 *
 * **Story 2.20 second-pass review (user-reported patch #2).** The interactive hit-test zone is a
 * 48dp-wide outer `Box` (this project's own UX-DR20/FR-2.1 `>=48dp` touch-target floor —
 * previously only 12dp, well under it), containing a narrower, mockup-accurate 22dp visual track
 * (`mixer-unfolded.html`'s own `.fader-track-wrap{width:22px}`) centered inside it — the same
 * "bigger invisible touch zone around a smaller visual" technique [SpeedBumpButton] already uses
 * in this file. `heightPx`/the drag-value math are UNCHANGED (still keyed off this outer `Box`'s
 * own height, still 120dp) — only the width moved from the fader itself to this wrapper.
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
    // composable's drag-only contract at the time (Story 2.7; superseded by Story 2.21's
    // dual-gesture contract in the class KDoc above — this fix's RELATIVE-drag guarantee is
    // exactly what Story 2.21's slop-gated drag path still relies on, unchanged). Now a drag
    // only ever moves the value RELATIVE to wherever it already was, exactly like a real
    // fader/knob.
    val currentValue = rememberUpdatedState(value)
    val valuePercent = (value.coerceIn(0f, 1f) * 100).toInt()
    Box(
        modifier = Modifier
            .width(48.dp)
            .height(120.dp)
            .onSizeChanged { heightPx = it.height }
            .pointerInput(Unit) {
                val touchSlopPx = TAP_TO_SET_TOUCH_SLOP.toPx()
                // Story 2.28 (AC-3): persists ACROSS press-release cycles (this outer while(true)
                // loop runs for the composable's whole lifetime, same as currentValue above) so a
                // second tap's release can be compared against the first tap's release time.
                // `null` (never a sentinel Long like 0L) means "no prior tap yet" - a real
                // `uptimeMillis` can legitimately be near 0 early in a fresh gesture-event clock
                // (this bit us in testing: a 0L sentinel made the very FIRST tap of a session
                // register as a false "second tap" whenever the clock's first timestamp was
                // itself under the timeout).
                var lastTapUpTimeMs: Long? = null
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
                                        // (totalYDelta), not just this frame's own deltaY -
                                        // otherwise up to touchSlopPx of real finger movement is
                                        // silently dropped right at the start of every drag,
                                        // diverging from Compose's own reference drag detectors,
                                        // which apply the accumulated overSlop on the first
                                        // post-slop callback.
                                        if (heightPx > 0) {
                                            dragBaseValue = (dragBaseValue - totalYDelta / heightPx).coerceIn(0f, 1f)
                                            onValueChange(dragBaseValue)
                                        }
                                    }
                                } else {
                                    change.consume()
                                    if (heightPx > 0) {
                                        dragBaseValue = (dragBaseValue - deltaY / heightPx).coerceIn(0f, 1f)
                                        onValueChange(dragBaseValue)
                                    }
                                }
                            } else {
                                // The pointer is up or the gesture was cancelled. A cancelled
                                // release arrives with its change consumed (same shape
                                // `detectTapGestures`'s waitForUpOrCancellation checks) — never
                                // interpret a cancellation as a tap.
                                //
                                // Story 2.28 (AC-3): tap-to-set is REMOVED — a genuine tap
                                // (release under slop, uncancelled) no longer sets the value by
                                // itself. Instead, two such taps within DOUBLE_TAP_TIMEOUT_MS of
                                // each other toggle the band via eqDoubleTapToggle: 0.0f<->0.5f,
                                // any other value -> 0.0f. A lone tap just records its own
                                // release time and waits to see if a second tap follows.
                                if (!dragging && !change.isConsumed) {
                                    val now = change.uptimeMillis
                                    val previous = lastTapUpTimeMs
                                    if (previous != null && now - previous <= DOUBLE_TAP_TIMEOUT_MS) {
                                        onValueChange(eqDoubleTapToggle(currentValue.value))
                                        // Reset so a THIRD quick tap doesn't immediately register
                                        // as yet another double-tap against this same release.
                                        lastTapUpTimeMs = null
                                    } else {
                                        lastTapUpTimeMs = now
                                    }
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
            .semantics(mergeDescendants = true) {
                contentDescription = "$contentDescriptionLabel, $valuePercent percent" +
                    if (automationEngaged) ", automation engaged" else ""
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .width(22.dp)
                .height(120.dp)
                .then(
                    if (automationEngaged) {
                        Modifier.border(BorderStroke(2.dp, UiColors.AccentActive), UiShapes.Full)
                    } else {
                        Modifier
                    },
                )
                .background(UiColors.ControlTrack, UiShapes.Full),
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
 *
 * **Story 2.20 second-pass review (user-reported patch #2).** The interactive hit-test zone is a
 * 48dp-tall outer `Box` (this project's own UX-DR20/FR-2.1 `>=48dp` touch-target floor —
 * previously only 8dp, well under it); the original 8dp-tall visual track/thumb is unchanged and
 * centered inside it (same "bigger invisible touch zone around a smaller visual" technique
 * [EqFader]/[SpeedBumpButton] use). `widthPx`/the drag-value math are UNCHANGED (still keyed off
 * this outer `Box`'s own full width) — only the height moved from the track itself to this
 * wrapper.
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
            .height(48.dp)
            .onSizeChanged { widthPx = it.width }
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
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .then(
                    if (automationEngaged) {
                        Modifier.border(BorderStroke(2.dp, UiColors.AccentActive), UiShapes.Full)
                    } else {
                        Modifier
                    },
                )
                .background(UiColors.ControlTrack, UiShapes.Full),
        ) {
            Row(modifier = Modifier.fillMaxWidth()) {
                Box(modifier = Modifier.weight(fraction))
                Box(modifier = Modifier.width(16.dp).height(16.dp).background(UiColors.ControlCap, UiShapes.Full))
                Box(modifier = Modifier.weight(1f - fraction))
            }
        }
    }
}

/** UX-DR9: the real speed-bump buttons (Story 2.8, AC-2) — both route through the same `onSpeedBump` entry point the slider itself ultimately shares via `MixerController.onTempoChanged`, structurally guaranteeing they never disagree. */
@Composable
private fun SpeedBumpRow(onSpeedBump: (Float) -> Unit) {
    // Story 2.20 second-pass review (user-reported patch #1): centered - same fix/reasoning as
    // EqFaderRow above.
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(UiSpacing.S2, Alignment.CenterHorizontally),
    ) {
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
            Text(
                text = label,
                color = UiColors.InkPrimary,
                style = SPEED_BUMP_LABEL_STYLE,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * Story 5-4 (Task 1): maps this deck's resolved beat grid to the fractions of [totalFrames] at
 * which each audible beat lands — the tick positions drawn across the waveform strip. Pure (no
 * Compose harness), so the degenerate cases unit-test directly from `composeApp`'s desktop test
 * source set.
 *
 * Ticks follow the engine's single-lane discipline (BarPhaseMath): the grid's SOURCE-frame
 * `startFrame`/`intervalFrames` are scaled into AUDIBLE space by the committed [tempo] exactly as
 * [TransitionPlanner.previewMixStartFrame] does, then each audible beat is mapped back onto the
 * SOURCE-frame axis the progress line measures (`round(audible * tempo)`, the identical SOURCE↔
 * AUDIBLE round-trip `previewMixStartFrame` performs) — so a tick lands where the engine's musical
 * position actually falls on this track at the live tempo, never a raw un-stretched grid guess.
 * Identity tempo and sample-head grids therefore map exactly onto `startFrame » intervalFrames`
 * (see [BeatGridTest]'s fixture conventions).
 *
 * Fail-closed to `emptyList()`: a null [grid], unknown/non-positive [totalFrames], degenerate
 * [tempo]/anchor, an empty grid, or an anchor past the track's end produce NO ticks — never a
 * fabricated beat (AC: beat-grid ticks / fail-closed; nothing renders before analysis lands).
 */
internal fun beatGridTickFractions(grid: BeatGrid?, tempo: Float, totalFrames: Long): List<Float> {
    if (grid == null || totalFrames <= 0L || !(tempo > 0f)) return emptyList()
    val beatIntervalAudible = BarPhaseMath.effectiveBeatIntervalFrames(grid, tempo)
    if (beatIntervalAudible <= 0L) return emptyList()
    val anchorAudible = BarPhaseMath.audibleAnchorFrames(grid, tempo)
    if (anchorAudible < 0L) return emptyList()
    // The same SOURCE→AUDIBLE whole-track conversion previewMixStartFrame derives from
    // totalSourceFrames (round(totalFrames / tempo)); every audible beat strictly inside it ticks.
    val totalAudibleFrames = kotlin.math.round(totalFrames.toDouble() / tempo).toLong()
    if (totalAudibleFrames <= anchorAudible) return emptyList()
    val maxBeatIndex = ((totalAudibleFrames - anchorAudible - 1) / beatIntervalAudible)
        .coerceAtMost((MAX_GRID_TICKS - 1).toLong())
    val fractions = ArrayList<Float>(maxBeatIndex.toInt() + 1)
    for (beatIndex in 0L..maxBeatIndex) {
        val audible = anchorAudible + beatIndex * beatIntervalAudible
        // AUDIBLE→SOURCE: previewMixStartFrame's exact boundary round-trip — a beat audible at
        // frame A renders at source frame round(A * tempo), the same axis as positionFrames.
        val source = kotlin.math.round(audible * tempo.toDouble()).toLong()
        if (source < 0L || source > totalFrames) break
        fractions.add((source.toFloat() / totalFrames).coerceIn(0f, 1f))
    }
    return fractions
}

/**
 * Story 5-4 (Task 1): the mix-start marker's fraction-of-track position — the engine's predicted
 * transition start, computed by the IDENTICAL pure search [TransitionPlanner.previewMixStartFrame]
 * that `MixerController.armCommittedTransition` performs (DRY: the UI never reimplements the
 * bar-boundary search, so the marker and the engine cannot drift). SOURCE-frame result divided by
 * [totalFrames], clamped to `0f..1f`.
 *
 * Fail-closed to `null` — null [grid], unknown/non-positive [totalFrames], degenerate [tempo], or
 * a degenerate grid/window (`previewMixStartFrame`'s own fail-closed cases) yield NO line (AC:
 * mix start line; fail-closed).
 */
internal fun mixStartFraction(grid: BeatGrid?, tempo: Float, totalFrames: Long, mixWindowBars: Int): Float? {
    if (grid == null || totalFrames <= 0L || !(tempo > 0f)) return null
    return TransitionPlanner.previewMixStartFrame(grid, tempo, totalFrames, mixWindowBars)
        ?.let { (it.toFloat() / totalFrames).coerceIn(0f, 1f) }
}

/**
 * Story 5-4 (Task 1): the mix-end marker's fraction — the outgoing envelope completes at the
 * track's own end ([Story 5-4 Dev Notes]' mix-end semantics), so this is simply the track-end
 * fraction. `null` while [totalFrames] is unknown (`<= 0`) — never a zero-guess at an invented end.
 */
internal fun mixEndFraction(totalFrames: Long): Float? = if (totalFrames > 0L) 1f else null

/**
 * UX-DR12: the real progress line (Story 2.9, FR-2.2/AC-3) — keeps the exact 4dp-tall shell
 * (`ControlTrack` scrim), filled left→right by `AccentBrand` (DESIGN.md's literal progress-line
 * spec — NOT `ControlCap`, the neutral fader/thumb color every other control here uses).
 * [DeckState.positionFrames]/[DeckState.totalFrames] are an honest decode-ahead proxy, not
 * frame-accurate render-graph position (see their own KDoc) — sufficient for a progress *line*
 * per FR-2.2's literal "fills left→right, line end = track end" requirement.
 *
 * **Story 5.1 (progress-bar seek):** tap-to-seek + drag-to-scrub, same "bigger invisible 48dp
 * touch zone around a smaller visual" technique as [TempoSlider]/`EqFader` (UX-DR20/FR-2.1's
 * `>=48dp` touch-target floor) — the visual 4dp line is unchanged, centered inside a 48dp-tall
 * hit-test `Box`. While the user drags, the fill/readout show the DRAGGED position (a scrub
 * preview, [scrubFraction]) rather than [DeckState.positionFrames] — the deck has not actually
 * seeked there yet. [onSeekRequested] fires once, on release (a plain tap is a zero-distance
 * drag that also releases, so both gestures commit through the same call). Disabled entirely
 * (`seekable = false`) when [DeckState.totalFrames] is unknown (`<= 0`) — there is nothing to
 * seek within.
 *
 * **Mix-start preview:** the section of the track from the auto-mix engine's predicted transition
 * start through the track's end is highlighted in `AccentActive` — the SAME green
 * [UX-DR17]'s automation glow already uses, so "this is where automation will act" reads
 * consistently everywhere in the app. Computed via [TransitionPlanner.previewMixStartFrame]
 * against this deck's resolved beat grid, committed tempo, and the LIVE [mixWindowBars]
 * selection — the identical deterministic search `MixerController.armCommittedTransition` itself
 * performs, run here purely for early display. Drawn UNDER the position fill (not instead of it):
 * the unplayed portion of the mix zone shows green; once playback reaches it, the ordinary
 * [UiColors.AccentBrand] progress fill naturally overlays it, same as it does everywhere else on
 * the bar. No highlight (`mixStartFraction == null`) while the grid has not resolved yet
 * (analysis pending/failed) or the duration/tempo/window are degenerate — see that function's
 * own KDoc for the exact fail-closed cases.
 */
@Composable
private fun ProgressLine(state: DeckState, onSeekRequested: (Long) -> Unit, mixWindowBars: Int, waveform: List<Float>? = null) {
    val totalFrames = state.totalFrames
    val seekable = totalFrames > 0
    val fraction = if (seekable) {
        (state.positionFrames.toFloat() / totalFrames).coerceIn(0f, 1f)
    } else {
        0f
    }
    // review, code review 2026-08-16: the readout must clamp to totalFrames too, not just the
    // fill fraction - positionFrames can transiently overshoot totalFrames near track end
    // (AD-13's decode-ahead margin runs the ring buffer ahead of playback), which without this
    // clamp could show e.g. "5:01 / 5:00" even though the bar itself correctly stops at 100%.
    val clampedPositionFrames = if (seekable) state.positionFrames.coerceAtMost(totalFrames) else state.positionFrames
    val currentMmSs = framesToMmSs(clampedPositionFrames)
    val totalMmSs = if (seekable) framesToMmSs(totalFrames) else "--:--"

    val grid = state.beatGrid
    // remember-keyed on only the inputs that actually change the result (never state.positionFrames,
    // which ticks ~5x/second via the transport-sync loop and would otherwise re-run this bar-
    // boundary search on every recomposition for no reason - the mix-start fraction is a pure
    // function of grid/tempo/duration/window alone, see the helper KDoc's "now = 0" contract).
    // Story 5-4: delegates to the extracted `mixStartFraction` helper — the same
    // previewMixStartFrame search `MixerController.armCommittedTransition` performs (DRY).
    val mixStart = remember(grid, state.tempo, totalFrames, mixWindowBars, seekable) {
        if (seekable) mixStartFraction(grid, state.tempo, totalFrames, mixWindowBars) else null
    }

    var scrubFraction by remember { mutableStateOf<Float?>(null) }
    var widthPx by remember { mutableStateOf(0) }
    val displayFraction = scrubFraction ?: fraction
    val displayMmSs = scrubFraction?.let { framesToMmSs((it * totalFrames).toLong()) } ?: currentMmSs

    Column(verticalArrangement = Arrangement.spacedBy(UiSpacing.S1)) {
        // Story 5-4 (AC: waveform strip): the track's waveform + beat-grid ticks + mix start/end
        // marker lines, drawn as a glanceable strip directly ABOVE the progress line (same full
        // width, same fraction space, so the markers delimit the green mix-zone band below them).
        WaveformStrip(
            waveform = waveform,
            grid = grid,
            tempo = state.tempo,
            totalFrames = totalFrames,
            mixStartFraction = mixStart,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .onSizeChanged { widthPx = it.width }
                .then(
                    if (seekable) {
                        Modifier.pointerInput(totalFrames) {
                            while (true) {
                                awaitPointerEventScope {
                                    val down = awaitFirstDown()
                                    val pointerId = down.id
                                    if (widthPx > 0) {
                                        scrubFraction = (down.position.x / widthPx).coerceIn(0f, 1f)
                                    }
                                    while (true) {
                                        val change = awaitPointerEvent().changes.firstOrNull { it.id == pointerId } ?: break
                                        if (change.pressed) {
                                            change.consume()
                                            if (widthPx > 0) {
                                                scrubFraction = (change.position.x / widthPx).coerceIn(0f, 1f)
                                            }
                                        } else {
                                            change.consume()
                                            val finalFraction = scrubFraction
                                            if (finalFraction != null) {
                                                onSeekRequested((finalFraction * totalFrames).toLong())
                                            }
                                            scrubFraction = null
                                            break
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        Modifier
                    },
                )
                .semantics { contentDescription = "Track progress, $currentMmSs of $totalMmSs" },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .background(UiColors.ControlTrack),
            ) {
                // Mix-zone highlight, drawn FIRST (bottom layer) so the position fill below can
                // naturally overlay it once playback reaches that section - aligned to the END of
                // the track (CenterEnd) since it always spans through to the track's own end.
                if (mixStart != null) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .fillMaxWidth(1f - mixStart)
                            .height(4.dp)
                            .background(UiColors.AccentActive),
                    )
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .fillMaxWidth(displayFraction)
                        .height(4.dp)
                        .background(UiColors.AccentBrand),
                )
            }
        }
        Text("$displayMmSs / $totalMmSs", color = UiColors.InkSecondary, style = UiType.Display)
    }
}

/**
 * Story 5-4 (AC: waveform strip): the loaded track's waveform overview, beat-grid ticks, and mix
 * start/end marker lines, rendered as one glanceable strip directly above/behind the 4px
 * [ProgressLine] (UX-DR6/UX-DR20 — identical on the unfolded two-deck and folded single-deck
 * views; never an extra interaction, so the folded deck stays glanceable). FR-2.2's left→right
 * progress semantics are untouched — this strip is a fixed backdrop; the position fill lives in
 * the line below.
 *
 * Drawing stack (bottom→top): `control-track` scrim → `accent-brand` waveform bars ([waveform]
 * bins, peak-centered) → `ink-secondary` beat ticks ([beatGridTickFractions], every audible beat
 * position across the whole track) → [WAVEFORM_STRIP_MARKER_WIDTH]-wide `accent-active` mix-start
 * and mix-end lines ([mixStartFraction]/[mixEndFraction]) delimiting the existing green mix-zone
 * band (the outgoing envelope completes at the track's own end — Dev Notes mix-end semantics).
 * Token-only (UX-DR1/UX-DR5), flat tonal layering, no shadows.
 *
 * Fail-closed (AC: fail-closed): renders NOTHING while [waveform] is null (analysis pending/
 * failed — the AD-8 loading state is unchanged and shared); a null degenerate grid draws no ticks;
 * a null mix start draws no markers. The strip is never a zero-guess.
 *
 * Semantics (AC: semantics/accessibility, UX-DR23): a single unmerged node whose content
 * description carries beat-grid presence + mix-marker state, matching the existing progress-line
 * `contentDescription` pattern. None of this is part of the car projection path (UX-DR21).
 */
@Composable
private fun WaveformStrip(
    waveform: List<Float>?,
    grid: BeatGrid?,
    tempo: Float,
    totalFrames: Long,
    mixStartFraction: Float?,
) {
    if (waveform == null) return
    // Tick positions are a pure function of grid/tempo/duration alone - never positionFrames, so
    // they are remember-keyed on exactly those three inputs (the same discipline as ProgressLine's
    // own mix-start remember above; positionFrames ticks ~5x/second and must not re-derive the map).
    val tickFractions = remember(grid, tempo, totalFrames) { beatGridTickFractions(grid, tempo, totalFrames) }
    val hasTicks = tickFractions.isNotEmpty()
    val hasMixMarkers = mixStartFraction != null
    val endFraction = mixEndFraction(totalFrames)
    val waveformDescription = "Waveform, " +
        (if (hasTicks) "beat grid visible, " else "no beat grid, ") +
        (if (hasMixMarkers) "mix markers shown" else "no mix markers")
    // Story 5.9 (AC-1): capture token colours in composable scope before the DrawScope lambda —
    // UiColors is a @Composable property and cannot be called from inside drawBehind.
    val waveformBarColor = UiColors.AccentBrand
    val tickColor = UiColors.InkSecondary
    val markerColor = UiColors.AccentActive
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(WAVEFORM_STRIP_HEIGHT)
            .background(UiColors.ControlTrack)
            .drawBehind {
                val stripWidth = size.width
                val stripHeight = size.height
                if (stripWidth <= 0f || stripHeight <= 0f) return@drawBehind
                // Waveform bins: peak-centered vertical bars, one slot per bin; silent/non-finite
                // bins are skipped (drawn bars are only ever real, bounded data).
                if (waveform.isNotEmpty()) {
                    val slotWidth = stripWidth / waveform.size
                    val maxBarHeight = stripHeight * 0.9f
                    waveform.forEachIndexed { index, amplitude ->
                        if (amplitude > 0f && amplitude.isFinite()) {
                            val barHeight = amplitude.coerceIn(0f, 1f) * maxBarHeight
                            drawRect(
                                color = waveformBarColor,
                                topLeft = Offset(index * slotWidth, (stripHeight - barHeight) / 2f),
                                size = Size(slotWidth, barHeight),
                            )
                        }
                    }
                }
                // Beat-grid ticks: every audible beat position across the strip (never a wrong grid).
                tickFractions.forEach { fraction ->
                    drawRect(
                        color = tickColor,
                        topLeft = Offset(stripWidth * fraction, 0f),
                        size = Size(1f, stripHeight),
                    )
                }
                // Mix markers: 2px lines delimiting the existing accent-active mix-zone band. The
                // pair renders together — the end line sits at the track end fraction (Dev Notes).
                if (hasMixMarkers && endFraction != null) {
                    val markerWidth = WAVEFORM_STRIP_MARKER_WIDTH.toPx()
                    val maxX = (stripWidth - markerWidth).coerceAtLeast(0f)
                    val startX = (stripWidth * mixStartFraction).coerceIn(0f, maxX)
                    drawRect(color = markerColor, topLeft = Offset(startX, 0f), size = Size(markerWidth, stripHeight))
                    val endX = (stripWidth * endFraction).coerceIn(0f, maxX)
                    drawRect(color = markerColor, topLeft = Offset(endX, 0f), size = Size(markerWidth, stripHeight))
                }
            }
            .semantics { contentDescription = waveformDescription },
    )
}

/** Converts 48 kHz output frames to a "m:ss" readout (Story 2.9, UX-DR3's tabular-numeral display style). */
private fun framesToMmSs(frames: Long): String {
    val totalSeconds = frames / 48_000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "%d:%02d".format(minutes, seconds)
}

/**
 * UX-DR11: the jog cluster's outer ring (Story 2.8, AD-4/AC-3; redesigned in Story 2.20 into a
 * concentric dashed-outer/solid-inner pair matching the mockup, which shows this structure but was
 * never actually built before this story — the pre-2.20 `Jog` was a single non-concentric 64dp
 * circle). A single `pointerInput` on this outer box routes by Euclidean distance from the tap to
 * the box's own center (AC-3): inside [JOG_LOAD_HIT_DIAMETER]'s radius → [onLoad] (always,
 * regardless of load state — equally usable to replace an already-loaded track) — Story 2.20
 * second-pass review: this is a wider invisible zone than the [JOG_INNER_DIAMETER] circle actually
 * drawn, so the Load target meets this file's own `>=48dp` touch-target floor (see
 * [JOG_LOAD_HIT_DIAMETER]'s own KDoc); outside it (the annulus, including the square bounding
 * box's corners) → the **existing, unchanged** jog nudge behavior
 * (direction by which half is pressed, one immediate [JOG_TAP_DELTA] nudge on press, then
 * tap-and-hold repeats every [JOG_HOLD_REPEAT_INTERVAL_MS] after [JOG_HOLD_INITIAL_DELAY_MS]) — the
 * two gestures never compete for the same tap. The outer ring is drawn dashed via
 * `Modifier.drawBehind` + `Stroke(pathEffect = PathEffect.dashPathEffect(...))` (native Compose
 * Graphics — `Modifier.border` cannot draw a dashed stroke); the inner circle is a plain solid
 * `Modifier.border` ring (this file's existing technique), centered inside the outer box.
 *
 * Inner and outer expose SEPARATE, un-merged `Modifier.semantics` nodes (UX-DR23) — inner: `role =
 * Role.Button`, `contentDescription = "Load a track, $deckLabel"`, plus a `semantics { onClick {
 * ... } }` handler so a TalkBack double-tap while the inner circle has accessibility focus
 * genuinely triggers [onLoad] (TalkBack does not use raw-touch offset routing); outer: keeps the
 * pre-existing jog contentDescription pattern, unmerged from the inner node.
 */
@Composable
private fun Jog(deckLabel: String, onLoad: () -> Unit, onJogNudge: (Float) -> Unit) {
    var pressed by remember { mutableStateOf(false) }
    var lastDirectionWasSlower by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val ringColor = if (pressed) UiColors.AccentBrand else UiColors.ControlTick
    Box(
        modifier = Modifier
            .size(JOG_OUTER_DIAMETER)
            .drawBehind {
                val strokeWidthPx = JOG_OUTER_STROKE_WIDTH.toPx()
                drawCircle(
                    color = ringColor,
                    radius = (size.minDimension - strokeWidthPx) / 2f,
                    style = Stroke(
                        width = strokeWidthPx,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(JOG_DASH_LENGTH.toPx(), JOG_DASH_GAP.toPx()), 0f),
                    ),
                )
            }
            .pointerInput(Unit) {
                // Story 2.20 review (density patch): the load hit-test radius is derived from the
                // LIVE minDimension at each press, not a ratio computed once against the layout's
                // initial density — under a fold/rotation the old constant could disagree with
                // the actually-composed circle. The ratio is density-free, so this stays correct
                // no matter how dp land on the screen.
                // Story 2.20 second-pass review (patch): hits-test against JOG_LOAD_HIT_DIAMETER
                // (>=48dp) — NOT JOG_INNER_DIAMETER, the smaller circle actually drawn — see
                // JOG_LOAD_HIT_DIAMETER's own KDoc for why.
                val loadHitRatio = JOG_LOAD_HIT_DIAMETER.value / JOG_OUTER_DIAMETER.value
                detectTapGestures(
                    onPress = { offset ->
                        val center = Offset(size.width / 2f, size.height / 2f)
                        val loadHitRadiusPx = kotlin.math.min(size.width, size.height) / 2f * loadHitRatio
                        if ((offset - center).getDistance() <= loadHitRadiusPx) {
                            onLoad()
                        } else {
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
                            // tryAwaitRelease() returning normally) - defensive cleanup so holdJob
                            // is always cancelled and `pressed` always resets even if a future
                            // gesture API change or cancellation path doesn't return from
                            // tryAwaitRelease() the way it does today.
                            try {
                                tryAwaitRelease()
                            } finally {
                                holdJob.cancel()
                                pressed = false
                            }
                        }
                    },
                )
            }
            // Story 2.20 review (a11y patch): mergeDescendants removed here so the inner
            // "Load a track" button is NOT swallowed into this outer button's semantics — with it,
            // TalkBack could only ever discover ONE control in the cluster (the outer jog), and
            // the load affordance was unreachable by keyboard/switch access.
            .semantics {
                role = Role.Button
                contentDescription = "Jog, $deckLabel" +
                    if (pressed) (if (lastDirectionWasSlower) ", nudging slower" else ", nudging faster") else ""
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(JOG_INNER_DIAMETER)
                .border(BorderStroke(JOG_INNER_STROKE_WIDTH, UiColors.ControlTick), UiShapes.Full)
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = "Load a track, $deckLabel"
                    onClick(label = "Load a track") {
                        onLoad()
                        true
                    }
                },
        )
    }
}

/**
 * Story 2.20 (AC-3): the new "−"/"+" nudge buttons flanking the jog — assembled from
 * [SpeedBumpButton]'s exact 48dp-touch/40dp-visual shell plus [Jog]'s own hold-repeat
 * timing/cancellation pattern. Labels are bare "−"/"+" (not "−0.1"/"+0.1" — [SpeedBumpButton]'s
 * labels are a DIFFERENT control), text color `InkSecondary` matching the mockup's `.nudge-btn`
 * (deliberately distinct from [SpeedBumpButton]'s `InkPrimary`). The pressed-state
 * `AccentBrand`/`SurfaceRaised` swap is not mockup-specified (the mockup is static) but matches
 * every other pressable control in this file for consistent tactile feedback.
 */
@Composable
private fun JogNudgeButton(deckLabel: String, label: String, direction: String, onNudge: () -> Unit) {
    var pressed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Box(
        modifier = Modifier
            .size(48.dp)
            .semantics {
                role = Role.Button
                contentDescription = "Jog $direction, $deckLabel"
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        onNudge()
                        val holdJob = scope.launch {
                            delay(JOG_HOLD_INITIAL_DELAY_MS)
                            while (true) {
                                onNudge()
                                delay(JOG_HOLD_REPEAT_INTERVAL_MS)
                            }
                        }
                        try {
                            tryAwaitRelease()
                        } finally {
                            holdJob.cancel()
                            pressed = false
                        }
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
            Text(label, color = UiColors.InkSecondary, style = UiType.ControlLabel)
        }
    }
}

/**
 * Story 5.11 (FR-2.6 AC-1): the per-deck transport group — START/STOP then CUE, left-to-right —
 * rendered in place of the shared transport row while auto-DJ is disengaged (control-mode gate
 * D3/D4; the caller hides this group entirely when `autoDjEngaged == true`). Start/stop toggles
 * with the deck's transport state via [onStartStop] (`MixerController.onStartStop`); CUE is the
 * press-and-hold play-from-cue / release-returns control via [CueButton]. All three buttons stay
 * VISIBLE but disabled (AC-1: `InkDisabled` glyph on `ControlTrack`, taps ignored, reason in the
 * TalkBack label) until a track is loaded AND its analysis has landed — a deck with nothing
 * loaded (or with the tag-read/detection still in flight) renders the group inert rather than
 * vanishing. `engaged` is deliberately never set here: the per-deck START/STOP is a plain toggle
 * and neither button wears the automation glow (AD-21 keeps automation on per-deck gain; the
 * shared transport is the engaged surface in auto-DJ mode).
 */
@Composable
private fun DeckTransportGroup(
    deckLabel: String,
    state: DeckState,
    onStartStop: () -> Unit,
    onCuePressed: () -> Unit,
    onCueReleased: () -> Unit,
) {
    val controlsEnabled = deckTransportControlsEnabled(state)
    val playing = state.transportState == DeckTransportState.PLAYING
    // Review patch 2026-10-10 (P-3): the group must take its INTRINSIC width — a fillMaxWidth
    // root here starves the weight(1f) JogCluster beside it to ~0 in the shared transport band
    // (the jog, Load affordance, and nudge buttons collapsed). The story's Dev-Note intent was
    // always "group takes its intrinsic width"; the outer Row owns the remaining-layout math.
    Row(
        horizontalArrangement = Arrangement.spacedBy(UiSpacing.S2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TransportButton(
            icon = if (playing) TransportIcon.STOP else TransportIcon.PLAY,
            engaged = false,
            // Review patch 2026-10-10 (P-9): the KDoc promised "reason in the TalkBack label"
            // when disabled; the label now carries it — nothing loaded vs still detecting vs
            // detection failed — per AC-1's visible-but-disabled rule (mirrors the CUE copy, P-10).
            contentDescription = when {
                playing -> "Stop $deckLabel"
                !controlsEnabled && state.nowPlayingTrackId == null -> "Start $deckLabel, no track loaded"
                !controlsEnabled && state.statusMessage == Command.ANALYSIS_FAILED_MESSAGE -> "Start $deckLabel, detection failed"
                !controlsEnabled -> "Start $deckLabel, still detecting tempo"
                else -> "Start $deckLabel"
            },
            onClick = onStartStop,
            enabled = controlsEnabled,
        )
        CueButton(
            deckLabel = deckLabel,
            state = state,
            onCuePressed = onCuePressed,
            onCueReleased = onCueReleased,
            enabled = controlsEnabled,
        )
    }
}

/**
 * Story 5.11 (AC-1): a deck's START/STOP + CUE controls enable only once a track is loaded AND
 * its BPM/key analysis has actually landed. `nowPlayingTrackId` carries the loaded track, and the
 * resolved `bpm`/`beatGrid` (written by the `DeckAnalysisResolved` command for BOTH the Instant
 * tag/sidecar path and the Detected path) carry the landed analysis.
 *
 * Review patch 2026-10-10 (P-11): the gate no longer infers "analysis landed" from the mere
 * ABSENCE of [Command.ANALYZING_MESSAGE] — that string is `""` right after `DeckTrackLoaded` and
 * after a detection failure, both windows where the analysis has NOT landed yet. Requiring the
 * resolved signal itself (bpm/beatGrid present) is the explicit check AC-1's "loaded AND its
 * analysis has landed" calls for. Either missing → disabled (AC-1's visible-but-disabled rule);
 * loaded + resolved → enabled, regardless of transport state.
 */
private fun deckTransportControlsEnabled(state: DeckState): Boolean =
    state.nowPlayingTrackId != null && (state.bpm != null || state.beatGrid != null)

/**
 * Story 5.11 (FR-2.6 AC-5/AC-6): the per-deck CUE button — press-and-hold plays from the cue
 * point, release seeks back to the cue point and stops (the controller's `onCuePressed` /
 * `onCueReleased` pair implements the real semantics against `DeckState.cuePointFrames`). The
 * engaged visual (`AccentBrand` cap) is a PURE projection of [DeckState.cueHeld] — AD-3 true
 * state: the button keeps no local press state, so a hold that ends via this button's own
 * `tryAwaitRelease` and one the controller aborts elsewhere both render the same truth. Gesture
 * trade: reuse `TransportButton`'s shell look but with `detectTapGestures(onPress)` (the
 * [SpeedBumpButton] hold idiom) — a plain `onTap` cannot span press→hold→release, which is this
 * control's entire meaning. [CueButton] has no meaningful "tap" action, so `onTap` is
 * deliberately unwired: a stray quick tap routes through the controller's press+release pair and
 * nets out to the cue point paused (AC-6).
 */
@Composable
private fun CueButton(
    deckLabel: String,
    state: DeckState,
    onCuePressed: () -> Unit,
    onCueReleased: () -> Unit,
    enabled: Boolean,
) {
    val glyphColor = if (enabled) UiColors.InkPrimary else UiColors.InkDisabled
    val capColor = when {
        state.cueHeld && enabled -> UiColors.AccentBrand
        enabled -> UiColors.SurfaceRaised
        else -> UiColors.ControlTrack
    }
    Box(
        modifier = Modifier
            .size(48.dp)
            .background(capColor, UiShapes.Full)
            .semantics {
                role = Role.Button
                // Review patch 2026-10-10 (P-10): the disabled copy no longer misreports every
                // disabled case as "no track loaded" — a loaded-but-still-analyzing deck reads
                // "still detecting tempo" (the tag-read/detection is in flight, AC-1), one whose
                // detection FAILED reads "detection failed", and only a genuinely empty deck
                // reads "no track loaded".
                contentDescription = when {
                    enabled -> "$deckLabel cue, press and hold to play from cue point"
                    state.statusMessage == Command.ANALYSIS_FAILED_MESSAGE -> "$deckLabel cue, detection failed"
                    state.nowPlayingTrackId != null -> "$deckLabel cue, still detecting tempo"
                    else -> "$deckLabel cue, no track loaded"
                }
                // AC-4: TalkBack-accessible equivalent for the hold gesture — double-tap-and-hold
                // is not a reliable TalkBack primitive, so activate performs the press+release
                // pair, netting to (cue point, paused) exactly like a physical tap.
                onClick {
                    if (enabled) {
                        onCuePressed()
                        onCueReleased()
                    }
                    true
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        if (!enabled) return@detectTapGestures
                        onCuePressed()
                        // Review patch 2026-10-10 (P-1): the release must ALWAYS fire, even if the
                        // gesture node is cancelled mid-hold (composition leaves — AUTO MIX toggle
                        // hides the group, fold/unfold, screen recreation, multi-touch path). The
                        // Jog idiom's `try { tryAwaitRelease() } finally { ... }` guarantees the
                        // controller's onCueReleased (seek-back + stop + cueHeld clear) runs no
                        // matter how the hold ends; without it a cancelled hold strands the deck
                        // PLAYING with cueHeld stuck true.
                        try {
                            tryAwaitRelease()
                        } finally {
                            onCueReleased()
                        }
                    },
                )
            }
            .drawBehind { drawTransportIcon(TransportIcon.CUE, glyphColor) },
    )
}

/**
 * Story 2.20 (AC-3): assembles `JogNudgeButton("−") + Jog + JogNudgeButton("+")` in a centered
 * row (`UiSpacing.S4` gap, matching the unfolded mockup's literal 16px `.jog-row` gap — one size
 * for both view states, consistent with this file's existing precedent of not varying
 * EQ/Tempo/Progress/Jog sizing by fold state).
 *
 * Story 5.11 (FR-2.6): gained [modifier] so MixerScreen's control-mode gate can wrap this cluster
 * in `RowScope.weight(1f)` beside the per-deck `DeckTransportGroup` — the cluster's own
 * `fillMaxWidth()` still fills whatever width it is granted, so its internal centering is
 * unchanged in the default full-width case and in the reduced (group-visible) case alike.
 */
@Composable
private fun JogCluster(deckLabel: String, onLoad: () -> Unit, onJogNudge: (Float) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(UiSpacing.S4, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        JogNudgeButton(deckLabel = deckLabel, label = "\u2212", direction = "slower") { onJogNudge(-JOG_TAP_DELTA) }
        Jog(deckLabel = deckLabel, onLoad = onLoad, onJogNudge = onJogNudge)
        JogNudgeButton(deckLabel = deckLabel, label = "+", direction = "faster") { onJogNudge(JOG_TAP_DELTA) }
    }
}
