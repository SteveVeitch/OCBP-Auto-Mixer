package com.ocbpautomixer.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.Surface
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.ocbpautomixer.app.ui.UiSpacing
import com.ocbpautomixer.app.ui.UiType
import com.ocbpautomixer.core.core.Command
import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.DeckState
import com.ocbpautomixer.core.core.EqBand
import kotlinx.coroutines.delay

/** FR-2.4/UX-DR20: how long a swipe-up-recalled folded crossfader stays visible before auto-hiding again. */
private const val CrossfaderFoldedAutoHideDelayMs = 5_000L

/**
 * review, code review 2026-08-16: a real named threshold (Dev Notes' own documented design,
 * previously missing) - a bare `dragAmount < 0f` reveals the crossfader on the tiniest upward
 * jitter (e.g. the natural wobble at the start of any other drag). Requires a deliberate net
 * upward accumulation past this many px before revealing, same class of placeholder-reasonable
 * constant as Story 2.8's `SPEED_BUMP_DELTA`/`JOG_TAP_DELTA`.
 */
private const val SwipeUpRevealThresholdPx = -120f

/**
 * review, code review 2026-08-16: fraction of the folded frame's height, measured from the top,
 * below which a drag must ORIGINATE for the swipe-up-recall gesture to engage at all - fixes a
 * real gesture conflict the code review found: without this guard, the ancestor `Box` below wraps
 * the entire folded `DeckColumn`, including `EqFader`'s own vertical-drag detector near the top of
 * the frame, so raising an EQ band (upward drag) could race with / be swallowed by this swipe-
 * recall detector. Restricting to drags that start in the bottom band (matching DESIGN.md's
 * literal "swipe up FROM THE BOTTOM of the folded mixer" wording) keeps the two gesture regions
 * non-overlapping in practice, since `EqFader`/`TempoSlider`/`Jog` all live well above this band.
 */
private const val SwipeUpOriginBottomFraction = 0.85f

/**
 * The unfolded two-deck / folded single-deck screen (Story 2.6/2.7/2.9/2.10, AC-1..AC-5, AD-19).
 * Both decks are fully live (Story 2.10, AC-1): Deck 1 and Deck 2 each have real callbacks —
 * [onLoadDeck1]/[onPlayPauseDeck1]/[onStopDeck1]/[onEqChangedDeck1]/... and their Deck 2 mirrors
 * — routing to `MixerController` for their own `DeckId`. [onSkipDeck1]/[onSkipDeck2] are
 * honestly-documented no-ops (Story 3.6 owns real skip, same scope decision as Story 2.9 AC-4).
 *
 * Flat tonal layering only (AC-4, UX-DR5) — no `Modifier.shadow`/Material `elevation` anywhere
 * here.
 */
@Composable
fun MixerScreen(
    viewState: MixerViewState,
    viewStateSelectable: Boolean,
    onViewStateSelect: (MixerViewState) -> Unit,
    deck1: DeckState,
    deck2: DeckState,
    onLoadDeck1: () -> Unit,
    onPlayPauseDeck1: () -> Unit,
    onStopDeck1: () -> Unit,
    onSkipDeck1: () -> Unit,
    onEqChangedDeck1: (EqBand, Float) -> Unit,
    onTempoChangedDeck1: (Float) -> Unit,
    onSpeedBumpDeck1: (Float) -> Unit,
    onJogNudgeDeck1: (Float) -> Unit,
    onLoadDeck2: () -> Unit,
    onPlayPauseDeck2: () -> Unit,
    onStopDeck2: () -> Unit,
    onSkipDeck2: () -> Unit,
    onEqChangedDeck2: (EqBand, Float) -> Unit,
    onTempoChangedDeck2: (Float) -> Unit,
    onSpeedBumpDeck2: (Float) -> Unit,
    onJogNudgeDeck2: (Float) -> Unit,
    masterVolume: Float,
    onMasterVolumeChanged: (Float) -> Unit,
    crossfader: Float,
    onCrossfaderChanged: (Float) -> Unit,
    mixWindowBars: Int,
    onMixWindowChanged: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    // review, code review 2026-08-15 (on-device finding): statusBarsPadding() - MixerScreen is now
    // the app's root screen (Task 5); without this, its own top row (the desktop view-state
    // toggle, and any future top controls) would render under the status bar on API 36's
    // enforced edge-to-edge display, matching the identical LibraryScreen finding.
    Column(modifier = modifier.fillMaxSize().background(UiColors.SurfaceBase).statusBarsPadding()) {
        if (viewStateSelectable) {
            ViewStateToggle(viewState = viewState, onSelect = onViewStateSelect)
        }
        when (viewState) {
            MixerViewState.UNFOLDED -> Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.weight(1f).fillMaxWidth().padding(UiSpacing.S4),
                    horizontalArrangement = Arrangement.spacedBy(UiSpacing.S4),
                ) {
                    DeckColumn(
                        deckId = DeckId.DECK_1,
                        state = deck1,
                        isLive = true,
                        onLoad = onLoadDeck1,
                        onPlayPause = onPlayPauseDeck1,
                        onStop = onStopDeck1,
                        onSkip = onSkipDeck1,
                        onEqChanged = onEqChangedDeck1,
                        onTempoChanged = onTempoChangedDeck1,
                        onSpeedBump = onSpeedBumpDeck1,
                        onJogNudge = onJogNudgeDeck1,
                        modifier = Modifier.weight(1f),
                    )
                    DeckColumn(
                        deckId = DeckId.DECK_2,
                        state = deck2,
                        // Story 2.10 (AC-1): Deck 2 is now a real live deck — real callbacks, all
                        // routing to MixerController for DECK_2 (Skip stays a documented no-op).
                        isLive = true,
                        onLoad = onLoadDeck2,
                        onPlayPause = onPlayPauseDeck2,
                        onStop = onStopDeck2,
                        onSkip = onSkipDeck2,
                        onEqChanged = onEqChangedDeck2,
                        onTempoChanged = onTempoChangedDeck2,
                        onSpeedBump = onSpeedBumpDeck2,
                        onJogNudge = onJogNudgeDeck2,
                        modifier = Modifier.weight(1f),
                    )
                }
                // FR-2.4/UX-DR14: bottom bar - crossfader visible by default unfolded, master
                // volume (UX-DR10) relocated here from its Story 2.7 temporary placement inside the
                // deck Row above. Declaration order is MasterVolumeFader THEN Crossfader
                // (matching AC-5's literal focus-order text: Deck 1 -> Deck 2 -> master ->
                // crossfader -> transport) - do not reorder these two calls.
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = UiSpacing.S4, vertical = UiSpacing.S3),
                    horizontalArrangement = Arrangement.spacedBy(UiSpacing.S4),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MasterVolumeFader(value = masterVolume, onValueChange = onMasterVolumeChanged)
                    Crossfader(value = crossfader, onValueChange = onCrossfaderChanged, modifier = Modifier.weight(1f))
                    // Story 3.4 Task 7 (FR-3.5/UX-DR15): fade-length chips live in the bottom bar,
                    // after the crossfader (DESIGN.md Layout) — they adjust UPCOMING transitions
                    // only (future-only invariant). Folded view deliberately renders none.
                    MixWindowButtons(selectedBars = mixWindowBars, onSelect = onMixWindowChanged)
                }
            }

            // Folded (AC-2/AC-3, Story 2.10): always Deck 1 filling the frame. Both decks are live
            // this story — the single-deck folded layout is a deliberate UX decision (UX-DR20's
            // folded content list is one deck, and the folded view has no library browser), not a
            // wiring limit. No Load-to-Library navigation reachable while folded (AC-3's "no
            // library browser"): DeckColumn's shell is view-state-agnostic (Task 2), so MixerScreen
            // itself supplies a no-op onLoad here rather than coupling DeckColumn to navigation policy.
            // Master volume is deliberately NOT rendered here - UX-DR20's folded-content list
            // (progress/now-playing/BPM lock, vertical EQ, tempo+speed-bump+jog, transport) does
            // not include it.
            MixerViewState.FOLDED -> {
                var crossfaderRevealed by remember { mutableStateOf(false) }
                LaunchedEffect(crossfaderRevealed) {
                    if (crossfaderRevealed) {
                        delay(CrossfaderFoldedAutoHideDelayMs)
                        crossfaderRevealed = false
                    }
                }
                var frameHeightPx by remember { mutableStateOf(0) }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .onSizeChanged { frameHeightPx = it.height }
                        // FR-2.4/UX-DR20/UX-DR22: swipe up from the bottom of the folded mixer
                        // recalls the crossfader. review, code review 2026-08-16: only engages
                        // for drags that ORIGINATE in the bottom band (SwipeUpOriginBottomFraction)
                        // and only reveals once net upward displacement passes
                        // SwipeUpRevealThresholdPx - fixes both a missing-threshold gap and a real
                        // gesture-conflict risk with EqFader's own vertical drag (see both
                        // constants' KDoc above). A drag that doesn't originate in the bottom band
                        // is never consumed here, so it passes through to whatever child control
                        // is actually underneath it untouched.
                        .pointerInput(Unit) {
                            var originInBottomBand = false
                            var accumulated = 0f
                            detectVerticalDragGestures(
                                onDragStart = { offset ->
                                    originInBottomBand = frameHeightPx > 0 && offset.y > frameHeightPx * SwipeUpOriginBottomFraction
                                    accumulated = 0f
                                },
                            ) { change, dragAmount ->
                                if (originInBottomBand) {
                                    change.consume()
                                    accumulated += dragAmount
                                    if (accumulated < SwipeUpRevealThresholdPx) crossfaderRevealed = true
                                }
                            }
                        },
                ) {
                    DeckColumn(
                        deckId = DeckId.DECK_1,
                        state = deck1,
                        isLive = true,
                        onLoad = {},
                        onPlayPause = onPlayPauseDeck1,
                        onStop = onStopDeck1,
                        onSkip = onSkipDeck1,
                        onEqChanged = onEqChangedDeck1,
                        onTempoChanged = onTempoChangedDeck1,
                        onSpeedBump = onSpeedBumpDeck1,
                        onJogNudge = onJogNudgeDeck1,
                        modifier = Modifier.fillMaxSize().padding(UiSpacing.S4),
                    )
                    if (crossfaderRevealed) {
                        Crossfader(
                            value = crossfader,
                            onValueChange = onCrossfaderChanged,
                            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = UiSpacing.S4),
                        )
                    }
                }
            }
        }
    }
}

/** Desktop-only manual toggle (AD-19: "Windows both selectable") — reuses `LibraryScreen`'s existing filter-chip visual pattern. */
@Composable
private fun ViewStateToggle(
    viewState: MixerViewState,
    onSelect: (MixerViewState) -> Unit,
) {
    Row(
        modifier = Modifier.padding(horizontal = UiSpacing.S4, vertical = UiSpacing.S2),
        horizontalArrangement = Arrangement.spacedBy(UiSpacing.S2),
    ) {
        ViewStateChip(label = "Unfolded", selected = viewState == MixerViewState.UNFOLDED, onClick = { onSelect(MixerViewState.UNFOLDED) })
        ViewStateChip(label = "Folded", selected = viewState == MixerViewState.FOLDED, onClick = { onSelect(MixerViewState.FOLDED) })
    }
}

@Composable
private fun ViewStateChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        shape = UiShapes.Sm,
        color = if (selected) UiColors.SurfaceRaised else UiColors.SurfaceBase,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            color = if (selected) UiColors.InkPrimary else UiColors.InkSecondary,
            style = UiType.ControlLabel,
            modifier = Modifier.padding(horizontal = UiSpacing.S3, vertical = UiSpacing.S2),
        )
    }
}

/**
 * Story 3.4 Task 7 (FR-3.5/UX-DR15): fade-length chips for the unfolded bottom bar — the live
 * mix-window control for UPCOMING transitions only (the future-only invariant lives reducer-side;
 * see `MixerReducer`'s `SetMixWindow`). Chips iterate [Command.ALLOWED_MIX_WINDOW_BARS].
 *
 * Token note (UX-DR15): unlike `ViewStateChip` above — which uses raised-for-selected — THIS
 * component's selected state is `AccentBrand` per DESIGN.md's literal `mix-window-button`
 * tokens; text stays `InkPrimary` in both states. Folded view renders none of these
 * (UX-DR20's folded-content list excludes them; picking happens unfolded/desktop).
 */
@Composable
private fun MixWindowButtons(selectedBars: Int, onSelect: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(UiSpacing.S2), verticalAlignment = Alignment.CenterVertically) {
        Command.ALLOWED_MIX_WINDOW_BARS.forEach { bars ->
            MixWindowChip(label = "$bars BARS", selected = bars == selectedBars, onClick = { onSelect(bars) })
        }
    }
}

@Composable
private fun MixWindowChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        shape = UiShapes.Sm,
        color = if (selected) UiColors.AccentBrand else UiColors.SurfaceRaised,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            // UX-DR23 floor: role + selection state in one merged TalkBack stop — clickable()
            // merges descendants, so this description reads as a single coherent announcement.
            .semantics {
                contentDescription = "Mix window, ${label.lowercase()}, ${if (selected) "selected" else "not selected"}"
            },
    ) {
        Text(
            text = label,
            color = UiColors.InkPrimary,
            style = UiType.ControlLabel,
            modifier = Modifier.padding(horizontal = UiSpacing.S3, vertical = UiSpacing.S2),
        )
    }
}
