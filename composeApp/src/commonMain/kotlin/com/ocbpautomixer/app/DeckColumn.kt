package com.ocbpautomixer.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import kotlin.math.roundToInt
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ocbpautomixer.app.ui.UiColors
import com.ocbpautomixer.app.ui.UiShapes
import com.ocbpautomixer.app.ui.UiSpacing
import com.ocbpautomixer.app.ui.UiType
import com.ocbpautomixer.app.ui.editor.EditorEntryIconButton
import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.core.Command
import com.ocbpautomixer.core.core.BlendTimingMarkers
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

/** Compact mixer-only typography and approved fader geometry; the global theme is unchanged. */
private val DECK_CONTROL_STYLE = UiType.ControlLabel.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
private val FADER_HIT_WIDTH = 48.dp
private val FADER_TRAVEL = 120.dp
private val FADER_CAP_WIDTH = 18.dp
private val FADER_CAP_HEIGHT = 26.dp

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

/** Sum the SAME rounded pixels used by each child, not round an aggregate dp width. */
internal data class MixerControlFootprints(
    val hit: Int,
    val travel: Int,
    val jog: Int,
    val s1: Int,
    val s2: Int,
    val s4: Int,
    val s5: Int,
    val gainEq: Int,
    val compactGainEq: Int,
    val wideBand: Int,
    val narrowBand: Int,
    val compactNarrowBand: Int,
    val jogCluster: Int,
    val manualAndJog: Int,
)

internal fun Density.mixerControlFootprints(): MixerControlFootprints {
    val hit = FADER_HIT_WIDTH.roundToPx()
    val jog = JOG_OUTER_DIAMETER.roundToPx()
    val s1 = UiSpacing.S1.roundToPx()
    val s2 = UiSpacing.S2.roundToPx()
    val s4 = UiSpacing.S4.roundToPx()
    val s5 = UiSpacing.S5.roundToPx()
    val gainEq = 4 * hit + s4 + 2 * s1
    val compactGainEq = 4 * hit + s2 + 2 * s1
    val jogCluster = 2 * hit + jog + 2 * s4
    return MixerControlFootprints(hit, FADER_TRAVEL.roundToPx(), jog, s1, s2, s4, s5,
        gainEq, compactGainEq, gainEq + s4 + 2 * hit + s2,
        gainEq + s4 + hit, compactGainEq + s2 + hit, jogCluster,
        2 * hit + s2 + s4 + jogCluster)
}

private enum class DeckControlArrangement { HORIZONTAL, FULL_WIDTH, NARROW_LANE, WRAPPED_RAILS }

private data class DeckTextHeights(val nowPlaying: Int, val control: Int, val tempoReadout: Int)

/** Native one-line text heights are part of the fitting footprint, including font scale. */
@Composable
private fun deckTextHeights(state: DeckState, widthPx: Int): DeckTextHeights {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(measurer, density, widthPx, state.nowPlayingTitle, state.nowPlayingArtist, state.bpm, state.statusMessage) {
        fun line(text: String, style: TextStyle): Int = measurer.measure(text,
            // Text's explicit styles do not inherit Material body1's line height.
            style = style, maxLines = 1, softWrap = false,
            constraints = Constraints(maxWidth = widthPx.coerceAtLeast(0))).size.height
        val title = state.nowPlayingTitle
        val meta = listOfNotNull(state.nowPlayingArtist?.trim()?.takeIf { it.isNotEmpty() },
            state.bpm?.let { "${kotlin.math.round(it).toInt()} bpm" }).joinToString(" \u00B7 ")
        val description = when {
            state.statusMessage.isEmpty() -> meta
            meta.isEmpty() -> state.statusMessage
            else -> "$meta - ${state.statusMessage}"
        }
        val spacing = with(density) { UiSpacing.S1.roundToPx() }
        val nowPlaying = if (title == null) {
            line("Pick a track to start the set.", UiType.Meta) +
                if (state.statusMessage.isEmpty()) 0 else spacing + line(state.statusMessage, UiType.Meta)
        } else {
            line(title, DECK_CONTROL_STYLE.copy(fontSize = 16.sp)) +
                if (description.isEmpty()) 0 else spacing + line(description, UiType.Meta)
        }
        DeckTextHeights(nowPlaying, line("T", DECK_CONTROL_STYLE),
            line("+11.1%", UiType.Meta.copy(fontSize = 11.sp, fontFeatureSettings = "tnum")))
    }
}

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
 * Shared deck strip: compact deck-id/time/SYNC header → now-playing → gain/EQ/vertical tempo
 * band → progress and jog. Wide, short frames use progress/jog beside the faders; narrow frames
 * stack bumps in the tempo lane and use the space beneath EQ for progress/jog. Manual transport
 * wraps as an intrinsic group rather than starving the jog. Loading remains the inner circle.
 * Story 2.20 review (deck-switch affordance): the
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
    // Story 7.5 (AD-35): the controller's committed blend-timing projection for THIS deck
    // (source-frame S/A/E from the active blend decision). Side-band display data - deliberately
    // NOT MixerState (same contract boundary as [waveform]). `null` = no valid committed
    // projection: the strip falls back to the Story 5-4 preview markers, visibly labeled as an
    // estimate. Defaulted so pre-existing test call sites compile unchanged.
    blendMarkers: BlendTimingMarkers? = null,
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
    // Story 8.1 (UX-DR26/OGC FR-2): the deck waveform strip's editor entry — rendered only where
    // the caller shows it (the unfolded views; the folded view hosts no editor entry, UX-DR19/20
    // — Story 5-11 gating style: boolean/threaded params, {}-defaulted for test call sites).
    // Disabled with microcopy while no track is loaded or the track's waveform/committed grid
    // has not landed; opening or browsing never triggers analysis (AD-8).
    showEditorEntry: Boolean = false,
    onOpenEditor: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    // review, code review 2026-08-15: exhaustive `when` (not if/else) - a future third DeckId
    // would be a compile error here instead of silently falling into "Deck 2".
    val deckLabel = when (deckId) {
        DeckId.DECK_1 -> "Deck 1"
        DeckId.DECK_2 -> "Deck 2"
    }
    // UI-local preview only. Reset when a track/duration changes; never copy or mutate MixerState.
    var scrubFraction by remember(state.nowPlayingTrackId, state.totalFrames) { mutableStateOf<Float?>(null) }
    val displayPosition = progressDisplayPositionFrames(state.positionFrames, state.totalFrames, scrubFraction)
    BoxWithConstraints(
        modifier = modifier
            .fillMaxHeight()
            .background(UiColors.SurfaceBase, UiShapes.Md)
            .testTag("$deckLabel column"),
    ) {
        val density = LocalDensity.current
        val footprint = remember(density) { density.mixerControlFootprints() }
        // Select padding from the resulting inner width, never the unpadded maxWidth.
        val sidePaddingPx = if (constraints.maxWidth - 2 * footprint.s2 >= footprint.wideBand) footprint.s2 else footprint.s1
        val contentWidthPx = (constraints.maxWidth - 2 * sidePaddingPx).coerceAtLeast(0)
        val sidePadding = with(density) { sidePaddingPx.toDp() }
        val textHeights = deckTextHeights(state, contentWidthPx)
        val eqHeight = footprint.travel + footprint.s1 + textHeights.control
        val tempoHeight = eqHeight + footprint.s1 + textHeights.tempoReadout
        // Story 8.1: the strip row exists whenever the waveform is drawn OR the editor entry is
        // shown — the entry renders visibly-but-disabled even before analysis lands (I/O matrix:
        // "waveform or committed grid missing → disabled with microcopy"), so the layout math
        // reserves its height whenever either is present.
        val stripRowVisible = waveform != null || showEditorEntry
        val progressHeight = footprint.hit + if (!stripRowVisible) 0 else with(density) { WAVEFORM_STRIP_HEIGHT.roundToPx() } + footprint.s1
        val standardNarrowFits = contentWidthPx >= footprint.narrowBand
        val separatingGapPx = if (standardNarrowFits) footprint.s4 else footprint.s2
        val gainEqWidthPx = if (standardNarrowFits) footprint.gainEq else footprint.compactGainEq
        val verticalArrangement = when {
            contentWidthPx >= footprint.wideBand -> DeckControlArrangement.FULL_WIDTH
            contentWidthPx >= footprint.compactNarrowBand -> DeckControlArrangement.NARROW_LANE
            else -> DeckControlArrangement.WRAPPED_RAILS
        }
        fun jogHeight(width: Int, gap: Int): Int =
            if (autoDjEngaged || width >= footprint.manualAndJog) footprint.jog else footprint.hit + gap + footprint.jog
        fun bodyHeight(arrangement: DeckControlArrangement, gap: Int): Int = when (arrangement) {
            DeckControlArrangement.HORIZONTAL -> maxOf(tempoHeight, progressHeight + gap + jogHeight(contentWidthPx - footprint.wideBand - footprint.s5, gap))
            DeckControlArrangement.FULL_WIDTH -> tempoHeight + 2 * gap + progressHeight + jogHeight(contentWidthPx, gap)
            DeckControlArrangement.NARROW_LANE -> maxOf(tempoHeight + 2 * footprint.hit + 2 * footprint.s1,
                eqHeight + 2 * gap + progressHeight + jogHeight(gainEqWidthPx, gap))
            DeckControlArrangement.WRAPPED_RAILS -> eqHeight + 2 * gap + maxOf(tempoHeight, progressHeight) + jogHeight(contentWidthPx, gap)
        }
        fun arrangement(gap: Int, bottom: Int): DeckControlArrangement {
            val available = constraints.maxHeight - footprint.hit - textHeights.nowPlaying - 2 * gap - bottom
            val horizontalWidthFits = contentWidthPx >= footprint.wideBand + footprint.s5 + footprint.jogCluster
            return if (horizontalWidthFits && bodyHeight(DeckControlArrangement.HORIZONTAL, gap) <= available) {
                DeckControlArrangement.HORIZONTAL
            } else verticalArrangement
        }
        // Preserve ordinary spacing whenever it fits. Short clients compact only gaps/padding,
        // using the existing half-S1 token convention rather than squeezing measured controls.
        val gapChoices = listOf(footprint.s2, footprint.s1, with(density) { (UiSpacing.S1 / 2).roundToPx() })
        val gapPx = gapChoices.firstOrNull { candidate ->
            footprint.hit + textHeights.nowPlaying + 3 * candidate +
                bodyHeight(arrangement(candidate, candidate), candidate) <= constraints.maxHeight
        } ?: gapChoices.last()
        val chosenArrangement = arrangement(gapPx, gapPx)
        val gap = with(density) { gapPx.toDp() }
        val separatingGap = with(density) { separatingGapPx.toDp() }
        val gainEqWidth = with(density) { gainEqWidthPx.toDp() }
        val progress: @Composable () -> Unit = {
            ProgressLine(
                deckLabel = deckLabel,
                state = state,
                displayPositionFrames = displayPosition,
                onScrubFractionChanged = { scrubFraction = it },
                onSeekRequested = onSeekRequested,
                mixWindowBars = mixWindowBars,
                waveform = waveform,
                blendMarkers = blendMarkers,
                showEditorEntry = showEditorEntry,
                onOpenEditor = onOpenEditor,
            )
        }
        val jogTransport: @Composable () -> Unit = {
            DeckJogTransportBand(
                deckLabel = deckLabel,
                state = state,
                autoDjEngaged = autoDjEngaged,
                onLoad = onLoad,
                onJogNudge = onJogNudge,
                onStartStop = onStartStop,
                onCuePressed = onCuePressed,
                onCueReleased = onCueReleased,
                verticalGap = gap,
            )
        }
        Column(
            modifier = Modifier.fillMaxSize().padding(start = sidePadding, end = sidePadding, bottom = gap),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            if (isLive) {
                DeckHeader(
                    deckLabel = deckLabel,
                    state = state,
                    displayPositionFrames = displayPosition,
                    compact = contentWidthPx < footprint.wideBand,
                    isTransportTargeted = isTransportTargeted,
                    onSelect = onSelectTransportDeck,
                    otherState = otherState,
                    onSyncToPlaying = onSyncToPlaying,
                )
                NowPlaying(state = state)
                when (chosenArrangement) {
                    DeckControlArrangement.HORIZONTAL -> Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(UiSpacing.S5),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FaderBand(deckLabel, state, onEqChanged, onGainChanged, onTempoChanged, onSpeedBump)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(gap)) {
                            progress()
                            jogTransport()
                        }
                    }
                    DeckControlArrangement.NARROW_LANE -> Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(separatingGap, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.Top,
                    ) {
                        // Reuse the otherwise empty space beneath EQ while bumps stack in their
                        // own right-hand lane. This avoids a tall, scroll-dependent narrow deck.
                        Column(Modifier.width(gainEqWidth), verticalArrangement = Arrangement.spacedBy(gap)) {
                            GainAndEqFaders(deckLabel, state, onEqChanged, onGainChanged, separatingGap)
                            progress()
                            jogTransport()
                        }
                        TempoGroup(deckLabel, state, onTempoChanged, onSpeedBump, stackedBumps = true)
                    }
                    DeckControlArrangement.FULL_WIDTH -> Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                        FaderBand(deckLabel, state, onEqChanged, onGainChanged, onTempoChanged, onSpeedBump, Modifier.fillMaxWidth())
                        progress()
                        jogTransport()
                    }
                    DeckControlArrangement.WRAPPED_RAILS -> Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                        // Below the minimum five-rail footprint, wrap intact control groups;
                        // never shrink their native hits or impose a window minimum.
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                            GainAndEqFaders(deckLabel, state, onEqChanged, onGainChanged)
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(UiSpacing.S2), verticalAlignment = Alignment.CenterVertically) {
                            TempoGroup(deckLabel, state, onTempoChanged, onSpeedBump, stackedBumps = false)
                            Box(Modifier.weight(1f)) { progress() }
                        }
                        jogTransport()
                    }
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
}

@Composable
private fun GainAndEqFaders(deckLabel: String, state: DeckState, onEqChanged: (EqBand, Float) -> Unit, onGainChanged: (Float) -> Unit, separatingGap: Dp = UiSpacing.S4) {
    Row(horizontalArrangement = Arrangement.spacedBy(separatingGap), verticalAlignment = Alignment.Top) {
        GainFader(deckLabel = deckLabel, state = state, onGainChanged = onGainChanged)
        EqFaderRow(deckLabel = deckLabel, state = state, onEqChanged = onEqChanged)
    }
}

@Composable
private fun FaderBand(
    deckLabel: String,
    state: DeckState,
    onEqChanged: (EqBand, Float) -> Unit,
    onGainChanged: (Float) -> Unit,
    onTempoChanged: (Float) -> Unit,
    onSpeedBump: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(UiSpacing.S4, Alignment.CenterHorizontally), verticalAlignment = Alignment.Top) {
        GainAndEqFaders(deckLabel, state, onEqChanged, onGainChanged)
        TempoGroup(deckLabel, state, onTempoChanged, onSpeedBump, stackedBumps = false)
    }
}

@Composable
private fun DeckJogTransportBand(
    deckLabel: String,
    state: DeckState,
    autoDjEngaged: Boolean,
    onLoad: () -> Unit,
    onJogNudge: (Float) -> Unit,
    onStartStop: () -> Unit,
    onCuePressed: () -> Unit,
    onCueReleased: () -> Unit,
    verticalGap: Dp,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val footprint = remember(density) { density.mixerControlFootprints() }
        val manual: @Composable () -> Unit = { DeckTransportGroup(deckLabel, state, onStartStop, onCuePressed, onCueReleased) }
        if (!autoDjEngaged && constraints.maxWidth < footprint.manualAndJog) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(verticalGap)) {
                manual()
                JogCluster(deckLabel, onLoad, onJogNudge)
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(UiSpacing.S4, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                if (!autoDjEngaged) manual()
                JogCluster(deckLabel, onLoad, onJogNudge)
            }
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
    displayPositionFrames: Long,
    compact: Boolean,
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
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
    }
    val headerStyle = DECK_CONTROL_STYLE.copy(fontSize = if (compact) 12.sp else 13.sp, fontFeatureSettings = "tnum")
    Row(
        modifier = modifier.testTag("$deckLabel header"),
        horizontalArrangement = Arrangement.spacedBy(UiSpacing.S2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = deckLabel.uppercase(),
            // The aimed deck's label flips to the "active" accent (same color the sync lock uses),
            // keeping a visible affordance for the deck-switch target — no chrome, tokens only.
            color = if (isTransportTargeted) UiColors.AccentActive else UiColors.InkPrimary,
            style = headerStyle,
            modifier = Modifier.widthIn(min = 48.dp),
            maxLines = 1,
            softWrap = false,
        )
        Text(
            text = "${framesToMmSs(displayPositionFrames)} / ${if (state.totalFrames > 0L) framesToMmSs(state.totalFrames) else "--:--"}",
            color = UiColors.InkSecondary,
            style = headerStyle.copy(fontWeight = FontWeight.Normal),
            modifier = Modifier.weight(1f).testTag("$deckLabel timer"),
            textAlign = TextAlign.Center,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
        SyncIndicator(deckLabel = deckLabel, state = state, otherState = otherState, onSyncToPlaying = onSyncToPlaying, compact = compact)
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

/** Approved compact header circle — `UiShapes.Full`, 8dp diameter; accuracy meaning unchanged. */
private val SYNC_ACCURACY_CIRCLE_DIAMETER = 8.dp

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
private fun SyncIndicator(deckLabel: String, state: DeckState, otherState: DeckState?, onSyncToPlaying: () -> Unit, compact: Boolean) {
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
            .widthIn(min = 48.dp)
            .testTag("$deckLabel sync")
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
            style = DECK_CONTROL_STYLE.copy(fontSize = if (compact) 12.sp else 13.sp, fontFeatureSettings = "tnum"),
            maxLines = 1,
            softWrap = false,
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
 * uses a mixer-only 16sp, semibold copy of the control-label role; no global theme change.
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
            Text(text = "Pick a track to start the set.", color = UiColors.InkSecondary, style = UiType.Meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
            StatusMessageLine(state = state)
        }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(UiSpacing.S1)) {
        Text(
            text = title,
            color = UiColors.InkPrimary,
            style = DECK_CONTROL_STYLE.copy(fontSize = 16.sp),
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
            Text(text = "LF", color = UiColors.InkSecondary, style = DECK_CONTROL_STYLE)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(UiSpacing.S1)) {
            EqFader(
                value = state.eq.mid,
                automationEngaged = state.automationEngaged.getValue(EqBand.MID.controlId),
                onValueChange = { onEqChanged(EqBand.MID, it) },
                contentDescriptionLabel = "$deckLabel mid EQ",
            )
            Text(text = "MF", color = UiColors.InkSecondary, style = DECK_CONTROL_STYLE)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(UiSpacing.S1)) {
            EqFader(
                value = state.eq.treble,
                automationEngaged = state.automationEngaged.getValue(EqBand.TREBLE.controlId),
                onValueChange = { onEqChanged(EqBand.TREBLE, it) },
                contentDescriptionLabel = "$deckLabel treble EQ",
            )
            Text(text = "HF", color = UiColors.InkSecondary, style = DECK_CONTROL_STYLE)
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
        Text(text = "G", color = UiColors.InkSecondary, style = DECK_CONTROL_STYLE)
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
            .width(FADER_HIT_WIDTH)
            .height(FADER_TRAVEL)
            .testTag(contentDescriptionLabel)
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
            .semantics {
                contentDescription = "$contentDescriptionLabel, $valuePercent percent" +
                    if (automationEngaged) ", automation engaged" else ""
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .width(22.dp)
                .height(FADER_TRAVEL)
                .testTag("$contentDescriptionLabel track")
                .background(UiColors.ControlTrack, UiShapes.Full)
                .then(
                    if (automationEngaged) {
                        Modifier.border(BorderStroke(1.dp, UiColors.AccentActive), UiShapes.Full)
                    } else {
                        Modifier
                    },
                ),
        )
        FaderCap(value, contentDescriptionLabel)
    }
}

/** The 18x26dp capsule is separate from the track, with full visibility at both endpoints. */
@Composable
private fun BoxScope.FaderCap(fraction: Float, label: String) {
    val top = (FADER_TRAVEL.value * (1f - fraction.coerceIn(0f, 1f)) - FADER_CAP_HEIGHT.value / 2f)
        .coerceIn(0f, FADER_TRAVEL.value - FADER_CAP_HEIGHT.value)
    Box(
        Modifier.align(Alignment.TopCenter).offset(y = top.dp).size(FADER_CAP_WIDTH, FADER_CAP_HEIGHT)
            .background(UiColors.ControlCap, UiShapes.Full).testTag("$label cap"),
    )
}

/** UX-DR8: vertical, upward-increasing RELATIVE drag only; a tap never relocates the capsule. */
@Composable
private fun TempoSlider(deckLabel: String, state: DeckState, onTempoChanged: (Float) -> Unit) {
    var heightPx by remember { mutableStateOf(0) }
    val currentValue = rememberUpdatedState(state.tempo)
    val currentOnTempoChanged = rememberUpdatedState(onTempoChanged)
    val automationEngaged = state.automationEngaged.getValue(ControlId.TEMPO)
    val fraction = ((state.tempo - Command.TEMPO_MIN) / (Command.TEMPO_MAX - Command.TEMPO_MIN)).coerceIn(0f, 1f)
    // review, code review 2026-08-16: kotlin.math.round (not toInt()'s truncation) so the
    // announced percentage matches the visually-displayed thumb position (e.g. 4.5 -> "+5", not "+4").
    val percentValue = kotlin.math.round((state.tempo - 1f) * 100).toInt()
    val percentDelta = if (percentValue >= 0) "+$percentValue" else "$percentValue"
    val tickColor = UiColors.ControlTick
    Box(
        modifier = Modifier
            .width(FADER_HIT_WIDTH)
            .height(FADER_TRAVEL)
            .testTag("$deckLabel tempo")
            .onSizeChanged { heightPx = it.height }
            .pointerInput(Unit) {
                var dragBaseValue = currentValue.value
                detectVerticalDragGestures(
                    onDragStart = { dragBaseValue = currentValue.value },
                ) { change, dragAmount ->
                    change.consume()
                    if (heightPx > 0) {
                        val range = Command.TEMPO_MAX - Command.TEMPO_MIN
                        dragBaseValue = (dragBaseValue - dragAmount / heightPx * range)
                            .coerceIn(Command.TEMPO_MIN, Command.TEMPO_MAX)
                        currentOnTempoChanged.value(dragBaseValue)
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
        Box(Modifier.width(FADER_HIT_WIDTH).height(FADER_TRAVEL).drawBehind {
            val left = 10.dp.toPx()
            val step = 12.dp.toPx()
            for (tick in 0..10) {
                val y = (tick * step).coerceAtMost(size.height - 1.dp.toPx())
                drawLine(tickColor, Offset(left, y), Offset(left + 7.dp.toPx(), y), strokeWidth = 1.dp.toPx())
            }
        }.testTag("$deckLabel tempo ticks"))
        Box(
            modifier = Modifier
                .width(8.dp)
                .height(FADER_TRAVEL)
                .testTag("$deckLabel tempo track")
                .background(UiColors.ControlTrack, UiShapes.Full)
                .then(
                    if (automationEngaged) {
                        Modifier.border(BorderStroke(1.dp, UiColors.AccentActive), UiShapes.Full)
                    } else {
                        Modifier
                    },
                ),
        )
        FaderCap(fraction, "$deckLabel tempo")
    }
}

/** Compact, tabular signed percent; the actual multiplier and its units are unchanged. */
internal fun tempoReadoutText(tempo: Float): String {
    val tenths = kotlin.math.round((tempo - 1f) * 1000f).toInt()
    val magnitude = kotlin.math.abs(tenths)
    return "${if (tenths >= 0) "+" else "-"}${magnitude / 10}.${magnitude % 10}%"
}

/** Tempo and bumps form one distinct band. The callback deltas remain +/-0.01f, not the labels. */
@Composable
private fun TempoGroup(deckLabel: String, state: DeckState, onTempoChanged: (Float) -> Unit, onSpeedBump: (Float) -> Unit, stackedBumps: Boolean) {
    val slider: @Composable () -> Unit = {
        Column(Modifier.width(FADER_HIT_WIDTH), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(UiSpacing.S1)) {
            TempoSlider(deckLabel, state, onTempoChanged)
            Text("T", color = UiColors.InkSecondary, style = DECK_CONTROL_STYLE, maxLines = 1, softWrap = false,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            Text(tempoReadoutText(state.tempo), color = UiColors.InkSecondary, style = UiType.Meta.copy(fontSize = 11.sp, fontFeatureSettings = "tnum"),
                maxLines = 1, softWrap = false, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().testTag("$deckLabel tempo readout"))
        }
    }
    val bumps: @Composable () -> Unit = {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(if (stackedBumps) UiSpacing.S1 else UiSpacing.S2)) {
            SpeedBumpButton(deckLabel, label = "+0.1", direction = "plus", onClick = { onSpeedBump(SPEED_BUMP_DELTA) })
            SpeedBumpButton(deckLabel, label = "\u22120.1", direction = "minus", onClick = { onSpeedBump(-SPEED_BUMP_DELTA) })
        }
    }
    if (stackedBumps) {
        Column(Modifier.width(FADER_HIT_WIDTH).testTag("$deckLabel tempo group"), verticalArrangement = Arrangement.spacedBy(UiSpacing.S1)) {
            slider()
            bumps()
        }
    } else {
        Row(Modifier.testTag("$deckLabel tempo group"), horizontalArrangement = Arrangement.spacedBy(UiSpacing.S2), verticalAlignment = Alignment.Top) {
            slider()
            Box(Modifier.width(FADER_HIT_WIDTH).height(FADER_TRAVEL), contentAlignment = Alignment.Center) { bumps() }
        }
    }
}

/** 40px visual circle per DESIGN.md, wrapped in a 48dp touch target (same "visual smaller than touch target" technique already used for Button/TextButton, Story 2.6's review finding). */
@Composable
private fun SpeedBumpButton(deckLabel: String, label: String, direction: String, onClick: () -> Unit) {
    var pressed by remember { mutableStateOf(false) }
    val currentOnClick = rememberUpdatedState(onClick)
    Box(
        modifier = Modifier
            .size(48.dp)
            .testTag("$deckLabel tempo $direction")
            .semantics {
                role = Role.Button
                contentDescription = "$deckLabel tempo $direction 0.1"
                onClick { currentOnClick.value(); true }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        currentOnClick.value()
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
                .border(BorderStroke(1.dp, UiColors.BorderHairline), UiShapes.Full)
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
 * transition start under the PLAIN MVP search [TransitionPlanner.previewMixStartFrame]. Story 7.5:
 * this is now only the ESTIMATE fallback — the committed arm plans through
 * [StructureAwareTransitionPlanner] with the run-up included, so a live committed projection (when
 * one exists) supersedes this preview in [ProgressLine]; between commits the estimate remains the
 * best available pure prediction. SOURCE-frame result divided by [totalFrames], clamped to
 * `0f..1f`.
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
 * preview, shared with the header) rather than [DeckState.positionFrames] — the deck has not actually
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
private fun ProgressLine(
    deckLabel: String,
    state: DeckState,
    displayPositionFrames: Long,
    onScrubFractionChanged: (Float?) -> Unit,
    onSeekRequested: (Long) -> Unit,
    mixWindowBars: Int,
    waveform: List<Float>? = null,
    blendMarkers: BlendTimingMarkers? = null,
    // Story 8.1 (UX-DR26/OGC FR-2): the deck editor entry rendered at the waveform strip's end.
    showEditorEntry: Boolean = false,
    onOpenEditor: () -> Unit = {},
) {
    val totalFrames = state.totalFrames
    val seekable = totalFrames > 0
    val displayFraction = if (seekable) {
        (displayPositionFrames.toDouble() / totalFrames).toFloat().coerceIn(0f, 1f)
    } else {
        0f
    }
    // Header and fill consume the same clamped, source-frame preview. No duplicated timer row.
    val displayMmSs = framesToMmSs(displayPositionFrames)
    val totalMmSs = if (seekable) framesToMmSs(totalFrames) else "--:--"

    val grid = state.beatGrid
    // Story 7.5 (AD-35): a CURRENT committed projection overrides the preview entirely — the
    // marker line pair is then the ACTUAL committed S/E (source frames, E not auto-EOF), and the
    // optional A alignment point draws its own distinct passive marker. The projection must be
    // current (deck's track + positive duration); anything else leaves the preview in place and
    // the strip labels it an estimate. All fractions are simple source/total reads — the UI
    // derives nothing (no planner re-run here under a live decision).
    val committed = blendMarkers?.takeIf { it.trackId == state.nowPlayingTrackId && seekable }
    val fractionFrom = { source: Long -> (source.toFloat() / totalFrames).coerceIn(0f, 1f) }
    val committedStart = committed?.let { fractionFrom(it.startSourceFrame) }
    // Review patch (2026-11-07): clamp E symmetrically with A — an end past the deck's duration
    // would draw the "actual E" marker exactly at EOF; the clamp keeps the marker honest (at or
    // before track end) while never shipping a pre-EOF-less committed claim alone.
    val committedEnd = committed?.let {
        if (it.endSourceFrame > 0L && it.endSourceFrame <= state.totalFrames) fractionFrom(it.endSourceFrame) else null
    }
    val committedAlignment = committed?.alignmentSourceFrame
        ?.takeIf { it > 0L }
        ?.let { if (it <= state.totalFrames) fractionFrom(it) else null }
    // remember-keyed on only the inputs that actually change the result (never state.positionFrames,
    // which ticks ~5x/second via the transport-sync loop and would otherwise re-run this bar-
    // boundary search on every recomposition for no reason - the mix-start fraction is a pure
    // function of grid/tempo/duration/window alone, see the helper KDoc's "now = 0" contract).
    // Story 5-4: delegates to the extracted `mixStartFraction` helper — the same
    // previewMixStartFrame search `MixerController.armCommittedTransition` performed PRE-7.5.
    // Story 7.5: the committed arm no longer runs this preview at all (the run-up-aware planner
    // with full-fits-first precedence decides the real window), so a preview marker is exactly
    // that — an estimate, automatically superseded the moment a committed projection exists.
    val previewMixStart = remember(grid, state.tempo, totalFrames, mixWindowBars, seekable) {
        if (seekable) mixStartFraction(grid, state.tempo, totalFrames, mixWindowBars) else null
    }
    val mixStart = committedStart ?: previewMixStart
    val mixEnd = committedEnd ?: mixEndFraction(totalFrames)
    val hasCommittedMarkers = committedStart != null

    var widthPx by remember { mutableStateOf(0) }
    val currentOnSeekRequested = rememberUpdatedState(onSeekRequested)
    val currentOnScrubFractionChanged = rememberUpdatedState(onScrubFractionChanged)
    val currentTotalFrames = rememberUpdatedState(totalFrames)
    val trackId = state.nowPlayingTrackId
    val currentTrackId = rememberUpdatedState(trackId)

    Column(Modifier.fillMaxWidth().testTag("$deckLabel progress group"), verticalArrangement = Arrangement.spacedBy(UiSpacing.S1)) {
        // Story 5-4 (AC: waveform strip): the track's waveform + beat-grid ticks + mix start/end
        // marker lines, drawn as a glanceable strip directly ABOVE the progress line (same full
        // width, same fraction space, so the markers delimit the green mix-zone band below them).
        // Story 8.1 (UX-DR26/OGC FR-2): the editor entry icon overlays the strip's trailing end
        // — overlaying (rather than shrinking the strip into a Row) keeps the strip and the
        // progress line in the SAME fraction space, so every marker stays aligned with the
        // mix-zone band. The 48dp icon is vertically centered on the 24dp strip and overflows
        // evenly into the surrounding gaps (parents don't clip input by default).
        if (waveform != null || showEditorEntry) {
            Box(modifier = Modifier.fillMaxWidth().height(WAVEFORM_STRIP_HEIGHT)) {
                if (waveform != null) {
                    WaveformStrip(
                        deckLabel = deckLabel,
                        waveform = waveform,
                        grid = grid,
                        tempo = state.tempo,
                        totalFrames = totalFrames,
                        mixStartFraction = mixStart,
                        mixEndFraction = mixEnd,
                        alignmentFraction = committedAlignment,
                        committed = hasCommittedMarkers,
                    )
                }
                if (showEditorEntry) {
                    // Story 8.1 (I/O matrix): visible-but-disabled while no track is loaded or
                    // the waveform/committed grid has not landed — microcopy carries the reason,
                    // and opening/browsing never triggers analysis (AD-8).
                    val editorEntryEnabled = state.nowPlayingTrackId != null && waveform != null && state.beatGrid != null
                    EditorEntryIconButton(
                        contentDescription = when {
                            editorEntryEnabled -> "Edit grid, $deckLabel"
                            state.nowPlayingTrackId == null -> "Edit grid, $deckLabel, no track loaded"
                            else -> "Edit grid, $deckLabel, analysis incomplete"
                        },
                        enabled = editorEntryEnabled,
                        onClick = onOpenEditor,
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .testTag("$deckLabel edit grid"),
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("$deckLabel progress")
                .onSizeChanged { widthPx = it.width }
                .then(
                    if (seekable) {
                        Modifier.pointerInput(state.nowPlayingTrackId, totalFrames) {
                            try {
                                while (true) {
                                    awaitPointerEventScope {
                                        val down = awaitFirstDown()
                                        val pointerId = down.id
                                        var preview = if (widthPx > 0) (down.position.x / widthPx).coerceIn(0f, 1f) else null
                                        currentOnScrubFractionChanged.value(preview)
                                        while (true) {
                                            val change = awaitPointerEvent().changes.firstOrNull { it.id == pointerId } ?: break
                                            if (change.pressed) {
                                                change.consume()
                                                if (widthPx > 0) {
                                                    preview = (change.position.x / widthPx).coerceIn(0f, 1f)
                                                    currentOnScrubFractionChanged.value(preview)
                                                }
                                            } else {
                                                val validRelease = !change.isConsumed && currentTotalFrames.value == totalFrames && currentTrackId.value == trackId
                                                change.consume()
                                                if (validRelease) preview?.let { currentOnSeekRequested.value(scrubPositionFrames(it, totalFrames)) }
                                                currentOnScrubFractionChanged.value(null)
                                                break
                                            }
                                        }
                                    }
                                }
                            } finally {
                                currentOnScrubFractionChanged.value(null)
                            }
                        }
                    } else {
                        Modifier
                    },
                )
                .semantics { contentDescription = "Track progress, $displayMmSs of $totalMmSs" },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .testTag("$deckLabel progress track")
                    .background(UiColors.ControlTrack),
            ) {
                // Mix-zone highlight, drawn FIRST (bottom layer) so the position fill below can
                // naturally overlay it once playback reaches that section. Story 7.5 (review
                // patch 2026-11-07): the band MUST span exactly [mixStart, mixEnd] - the committed
                // E is NOT auto-EOF, so a plain `CenterEnd + fillMaxWidth(width)` would render the
                // band at [1-(E-S), 1] (right-anchored at EOF, the review's headline bug). This
                // layout modifier places the child at `mixStart * width` with exact width
                // `(mixEnd - mixStart) * width`, in the same fraction space as the marker lines.
                if (mixStart != null && mixEnd != null && mixEnd > mixStart) {
                    Box(
                        modifier = Modifier
                            .then(
                                Modifier.layout { measurable, constraints ->
                                    val width = constraints.maxWidth
                                    val leftPx = (mixStart * width).roundToInt()
                                    val bandWidth = (((mixEnd - mixStart) * width).roundToInt()).coerceAtLeast(1)
                                    val bandConstraints = constraints.copy(minWidth = bandWidth, maxWidth = bandWidth)
                                    val placeable = measurable.measure(bandConstraints)
                                    layout(width, placeable.height) { placeable.place(leftPx, 0) }
                                },
                            )
                            .height(4.dp)
                            .background(UiColors.AccentActive),
                    )
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .fillMaxWidth(displayFraction)
                        .height(4.dp)
                        .testTag("$deckLabel progress fill")
                        .background(UiColors.AccentBrand),
                )
            }
        }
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
    deckLabel: String,
    waveform: List<Float>?,
    grid: BeatGrid?,
    tempo: Float,
    totalFrames: Long,
    mixStartFraction: Float?,
    // Story 7.5: the committed (or fallback preview) end fraction — the preview path keeps the
    // legacy EOF end, the committed path draws the ACTUAL E (never auto-assumed track end).
    mixEndFraction: Float?,
    // Story 7.5: the distinct passive Alignment Point A marker, when the committed projection
    // carries one for this deck.
    alignmentFraction: Float? = null,
    // Story 7.5: true when the marker pair is the ACTUAL committed window (AD-35); false labels
    // the fallback preview visibly as an estimate.
    committed: Boolean = false,
) {
    if (waveform == null) return
    // Tick positions are a pure function of grid/tempo/duration alone - never positionFrames, so
    // they are remember-keyed on exactly those three inputs (the same discipline as ProgressLine's
    // own mix-start remember above; positionFrames ticks ~5x/second and must not re-derive the map).
    val tickFractions = remember(grid, tempo, totalFrames) { beatGridTickFractions(grid, tempo, totalFrames) }
    val hasTicks = tickFractions.isNotEmpty()
    val hasMixMarkers = mixStartFraction != null && mixEndFraction != null
    val markerDescription = when {
        committed && hasMixMarkers -> when (alignmentFraction) {
            null -> "committed mix window shown"
            else -> "committed mix window shown with alignment point"
        }
        hasMixMarkers -> "predicted mix markers shown (estimate)"
        else -> "no mix markers"
    }
    val waveformDescription = "Waveform, " +
        (if (hasTicks) "beat grid visible, " else "no beat grid, ") +
        markerDescription
    // Story 5.9 (AC-1): capture token colours in composable scope before the DrawScope lambda —
    // UiColors is a @Composable property and cannot be called from inside drawBehind.
    val waveformBarColor = UiColors.AccentBrand
    val tickColor = UiColors.InkSecondary
    val markerColor = UiColors.AccentActive
    val alignmentColor = UiColors.InkPrimary
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(WAVEFORM_STRIP_HEIGHT)
            .testTag("$deckLabel waveform")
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
                // pair renders together — the end line sits at the (committed or preview) end
                // fraction, NOT auto-EOF (Story 7.5). The committed projection adds the distinct
                // passive alignment marker A: a thin InkPrimary pin, visually distinct from the
                // full-height accent-active S/E pair.
                if (hasMixMarkers) {
                    val markerWidth = WAVEFORM_STRIP_MARKER_WIDTH.toPx()
                    val maxX = (stripWidth - markerWidth).coerceAtLeast(0f)
                    val startX = (stripWidth * mixStartFraction).coerceIn(0f, maxX)
                    drawRect(color = markerColor, topLeft = Offset(startX, 0f), size = Size(markerWidth, stripHeight))
                    val endX = (stripWidth * mixEndFraction).coerceIn(0f, maxX)
                    drawRect(color = markerColor, topLeft = Offset(endX, 0f), size = Size(markerWidth, stripHeight))
                    if (alignmentFraction != null) {
                        val alignmentX = (stripWidth * alignmentFraction).coerceIn(0f, maxX)
                        drawRect(
                            color = alignmentColor,
                            topLeft = Offset(alignmentX, stripHeight / 3f),
                            size = Size(markerWidth, stripHeight / 3f),
                        )
                    }
                }
            }
            .semantics { contentDescription = waveformDescription },
    )
}

/** UI-only source-frame projection; unknown duration retains non-negative elapsed time. */
internal fun progressDisplayPositionFrames(position: Long, total: Long, preview: Float?): Long =
    if (total > 0L) {
        if (preview != null && preview.isFinite()) scrubPositionFrames(preview, total) else position.coerceIn(0L, total)
    } else {
        position.coerceAtLeast(0L)
    }

/** Double precision avoids Float rounding past the decoded duration; seek endpoints are exact. */
internal fun scrubPositionFrames(fraction: Float, total: Long): Long {
    if (total <= 0L || !fraction.isFinite()) return 0L
    // Long durations above 2^53 cannot be represented exactly by Double. Do not round endpoints.
    if (fraction <= 0f) return 0L
    if (fraction >= 1f) return total
    return (fraction.toDouble() * total.toDouble()).toLong().coerceIn(0L, total)
}

/** Converts 48 kHz source frames to a non-negative "m:ss" tabular header readout. */
private fun framesToMmSs(frames: Long): String {
    val totalSeconds = frames.coerceAtLeast(0L) / 48_000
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
            .testTag("$deckLabel jog")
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
                .size(JOG_LOAD_HIT_DIAMETER)
                .testTag("$deckLabel load")
                .semantics {
                    role = Role.Button
                    contentDescription = "Load a track, $deckLabel"
                    onClick(label = "Load a track") {
                        onLoad()
                        true
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(JOG_INNER_DIAMETER).border(BorderStroke(JOG_INNER_STROKE_WIDTH, UiColors.ControlTick), UiShapes.Full))
        }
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
            .testTag("$deckLabel jog $direction")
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
                .border(BorderStroke(1.dp, UiColors.BorderHairline), UiShapes.Full)
                .background(if (pressed) UiColors.AccentBrand else UiColors.SurfaceRaised, UiShapes.Full),
            contentAlignment = Alignment.Center,
        ) {
            Text(label, color = UiColors.InkSecondary, style = UiType.ControlLabel.copy(fontSize = 19.sp, fontWeight = FontWeight.SemiBold))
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
        modifier = Modifier.testTag("$deckLabel manual transport"),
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
            .testTag("$deckLabel cue")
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
 * Its intrinsic 192dp width is never weighted down beside manual transport; the owning band
 * wraps the transport group when the two cannot fit.
 */
@Composable
private fun JogCluster(deckLabel: String, onLoad: () -> Unit, onJogNudge: (Float) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.testTag("$deckLabel jog cluster"),
        horizontalArrangement = Arrangement.spacedBy(UiSpacing.S4, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        JogNudgeButton(deckLabel = deckLabel, label = "\u2212", direction = "slower") { onJogNudge(-JOG_TAP_DELTA) }
        Jog(deckLabel = deckLabel, onLoad = onLoad, onJogNudge = onJogNudge)
        JogNudgeButton(deckLabel = deckLabel, label = "+", direction = "faster") { onJogNudge(JOG_TAP_DELTA) }
    }
}
