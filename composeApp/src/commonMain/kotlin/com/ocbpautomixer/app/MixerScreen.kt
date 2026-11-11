package com.ocbpautomixer.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import com.ocbpautomixer.app.ui.UiColors
import com.ocbpautomixer.app.ui.UiShapes
import com.ocbpautomixer.app.ui.UiSpacing
import com.ocbpautomixer.app.ui.UiType
import com.ocbpautomixer.core.audio.DeckTransportState
import com.ocbpautomixer.core.core.BlendTimingMarkers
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

/** Approved compact type for this mixer surface only; no change to shared/global theme tokens. */
private val MIXER_BUTTON_STYLE = UiType.ControlLabel.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold)

/**
 * The unfolded two-deck / folded single-deck screen (Story 2.6/2.7/2.9/2.10, AC-1..AC-5, AD-19;
 * Story 2.20: one shared Play/Pause/Stop/Skip cluster replaces the old per-deck duplicated
 * transport). Both decks are fully live (Story 2.10, AC-1): Deck 1 and Deck 2 each have real
 * callbacks — [onLoadDeck1]/[onEqChangedDeck1]/... and their Deck 2 mirrors — routing to
 * `MixerController` for their own `DeckId`. [onSharedPlayPause]/[onSharedStop] act on whichever
 * deck [MixerState.resolveSharedTransportDeck] resolves (unfolded only — a `null`
 * `sharedTransportState` means the shared control is a genuine no-op, AC-6); the folded view's own
 * transport always targets Deck 1 directly via [onPlayPauseDeck1]/[onStopDeck1] (no ambiguity
 * there — folded only ever shows one deck). [onSkip] is the single shared Skip callback for BOTH
 * view states — `MixerController.onSkip()` was already deck-agnostic (Story 3.6), so this is a
 * pure simplification, not a behavior change. Story 2.20 review (deck-switch affordance):
 * [sharedTransportTargetDeckId] reflects `MixerState.transportTargetDeckId` (null on desktop/docs
 * when unresolved — and deliberately NOT passed to the folded view), and
 * [onSelectTransportDeck1]/[onSelectTransportDeck2] aim the shared transport at the tapped deck.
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
    sharedTransportTargetDeckId: DeckId?,
    onSelectTransportDeck1: () -> Unit,
    onSelectTransportDeck2: () -> Unit,
    onSyncToPlayingDeck1: () -> Unit,
    onSyncToPlayingDeck2: () -> Unit,
    onLoadDeck1: () -> Unit,
    onPlayPauseDeck1: () -> Unit,
    onStopDeck1: () -> Unit,
    onEqChangedDeck1: (EqBand, Float) -> Unit,
    onGainChangedDeck1: (Float) -> Unit,
    onTempoChangedDeck1: (Float) -> Unit,
    onSpeedBumpDeck1: (Float) -> Unit,
    onJogNudgeDeck1: (Float) -> Unit,
    onSeekRequestedDeck1: (Long) -> Unit,
    onLoadDeck2: () -> Unit,
    onEqChangedDeck2: (EqBand, Float) -> Unit,
    onGainChangedDeck2: (Float) -> Unit,
    onTempoChangedDeck2: (Float) -> Unit,
    onSpeedBumpDeck2: (Float) -> Unit,
    onJogNudgeDeck2: (Float) -> Unit,
    onSeekRequestedDeck2: (Long) -> Unit,
    masterVolume: Float,
    onMasterVolumeChanged: (Float) -> Unit,
    crossfader: Float,
    onCrossfaderChanged: (Float) -> Unit,
    mixWindowBars: Int,
    onMixWindowChanged: (Int) -> Unit,
    sharedTransportState: DeckState?,
    onSharedPlayPause: () -> Unit,
    onSharedStop: () -> Unit,
    onSkip: () -> Unit,
    libraryScanning: Boolean,
    libraryScanProcessed: Int,
    libraryScanTotal: Int,
    onScanLibrary: () -> Unit,
    onResetDecks: () -> Unit,
    // Story 5.10 (AC-1/AC-5): the unfolded top-toolbar AUTO MIX toggle — a true-state projection
    // of `MixerState.autoDjEngaged` plus the single `onToggleAutoDj` callback that drives
    // `MixerController.onToggleAutoDj()`. Defaulted (`false` / no-op) so pre-existing MixerScreen
    // call sites compile unchanged, matching the deck-waveform-param precedent below.
    autoDjEngaged: Boolean = false,
    onToggleAutoDj: () -> Unit = {},
    // Story 5.10 review (decision 2026-10-10): the transient "engaged but waiting for a free deck"
    // projection — a pure read of `MixerState.autoDjPendingFreeDeck` surfaces a visible waiting
    // state on the toggle instead of silent engagement when a fresh enable finds no re-armable freed
    // deck (HELD / both decks PLAYING). Defaulted (`false`) so pre-existing call sites compile
    // unchanged, same precedent as [autoDjEngaged] above.
    autoDjWaiting: Boolean = false,
    // Story 5.11 (FR-2.6 AC-1/AC-6): per-deck START/STOP + CUE callbacks — the controls the
    // control-mode gate (D3/D4) substitutes for the shared transport row + fade-length chips when
    // `autoDjEngaged` is false. Deck-scoped: App.kt wires them to MixerController.onStartStop /
    // onCuePressed / onCueReleased for that deck. Defaulted (`{}`) so pre-existing MixerScreen call
    // sites compile unchanged (same precedent as the Story 5.10 / 5-4 params above).
    onStartStopDeck1: () -> Unit = {},
    onCuePressedDeck1: () -> Unit = {},
    onCueReleasedDeck1: () -> Unit = {},
    onStartStopDeck2: () -> Unit = {},
    onCuePressedDeck2: () -> Unit = {},
    onCueReleasedDeck2: () -> Unit = {},
    // Story 8.1 (UX-DR26/OGC FR-2): the deck editor entries — UNFOLDED ONLY (the folded view
    // hosts no editor entry, UX-DR19/20; this branch's DeckColumns pass `showEditorEntry = true`
    // while the folded branch passes nothing). Defaulted `{}` so pre-existing MixerScreen call
    // sites compile unchanged (the Story 5.10/5.11 param precedent); App wires them to the
    // composition root's trackId-keyed editor state.
    onOpenEditorDeck1: () -> Unit = {},
    onOpenEditorDeck2: () -> Unit = {},
    // Story 5-4 (AC: waveform strip on both states): the sidecar waveform-overview bins for each
    // deck, threaded to every DeckColumn call site (unfolded deck 1 + deck 2, folded deck 1).
    // Nullable with `null` defaults so pre-existing MixerScreen call sites compile unchanged.
    deck1Waveform: List<Float>? = null,
    deck2Waveform: List<Float>? = null,
    // Story 7.5 (AD-35): the controller's committed blend-timing projections per deck (source
    // frame S/A/E) — threaded to every DeckColumn call site alongside the waveforms. Nullable
    // with null defaults so pre-existing call sites compile unchanged (same precedent).
    deck1BlendMarkers: BlendTimingMarkers? = null,
    deck2BlendMarkers: BlendTimingMarkers? = null,
    modifier: Modifier = Modifier,
) {
    // review, code review 2026-08-15 (on-device finding): statusBarsPadding() - MixerScreen is now
    // the app's root screen (Task 5); without this, its own top row (the desktop view-state
    // toggle, and any future top controls) would render under the status bar on API 36's
    // enforced edge-to-edge display, matching the identical LibraryScreen finding.
    val hairlineColor = UiColors.BorderHairline
    ResponsiveMixerFrame(modifier = modifier.fillMaxSize().background(UiColors.SurfaceBase).statusBarsPadding().testTag("Mixer screen"), viewState = viewState) { horizontalSpacing ->
        if (viewStateSelectable) {
            ViewStateToggle(viewState = viewState, onSelect = onViewStateSelect)
        }
        when (viewState) {
            MixerViewState.UNFOLDED -> Column(modifier = Modifier.weight(1f)) {
                // Story 2.27 (AC-1): one-touch "Reset Decks" chip — leading (left-aligned) slot of
                // the top toolbar row, BEFORE the library-adjacent scan cluster. Folded view
                // renders no top toolbar at all (this row lives only inside the UNFOLDED branch —
                // folded has no library-adjacent controls, UX-DR20).
                // Story 2.29 (request 8, AC-1): MasterVolumeKnob relocates here too, right after
                // Reset Decks — still "left-aligned, before Scan Library" (AC-1's own wording);
                // Reset Decks already claimed the absolute leading slot in Story 2.27, so the knob
                // sits immediately beside it rather than displacing it. Focus order stays Deck 1 →
                // Deck 2 → master → crossfader → transport (UX-DR23): the knob's declaration here,
                // ABOVE the deck Row below, still precedes Crossfader in the composition.
                Row(
                    modifier = Modifier.fillMaxWidth().testTag("Mixer toolbar").padding(horizontal = horizontalSpacing, vertical = UiSpacing.S1),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ResetDecksButton(onClick = onResetDecks)
                    Spacer(modifier = Modifier.width(UiSpacing.S4))
                    MasterVolumeKnob(value = masterVolume, onValueChange = onMasterVolumeChanged)
                    Spacer(modifier = Modifier.width(UiSpacing.S4))
                    // Story 5.10 (AC-1): the AUTO MIX toggle — right of Reset Decks + the master
                    // knob, left of the Scan Library cluster (the Spacer(weight(1f)) below keeps
                    // pushing that cluster to the trailing edge). Unfolded-only: this whole Row
                    // lives inside the UNFOLDED branch, so the folded view renders no such button
                    // (UX-DR20).
                    AutoMixToggleButton(engaged = autoDjEngaged, waiting = autoDjWaiting, onClick = onToggleAutoDj)
                    Spacer(modifier = Modifier.weight(1f))
                    if (libraryScanning) {
                        LibraryScanProgressBar(
                            processed = libraryScanProcessed,
                            total = libraryScanTotal,
                            modifier = Modifier.width(160.dp).padding(end = UiSpacing.S3),
                        )
                    }
                    LibraryScanButton(
                        scanning = libraryScanning,
                        progressText = if (libraryScanning) "Scanning $libraryScanProcessed / $libraryScanTotal" else null,
                        enabled = deck1.transportState != DeckTransportState.PLAYING && deck2.transportState != DeckTransportState.PLAYING,
                        onClick = onScanLibrary,
                    )
                }
                Row(
                    modifier = Modifier.weight(1f).fillMaxWidth()
                        .padding(start = horizontalSpacing, end = horizontalSpacing, top = UiSpacing.S1, bottom = UiSpacing.S3),
                    horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
                ) {
                    DeckColumn(
                        deckId = DeckId.DECK_1,
                        state = deck1,
                        isLive = true,
                        isTransportTargeted = sharedTransportTargetDeckId == DeckId.DECK_1,
                        onSelectTransportDeck = onSelectTransportDeck1,
                        otherState = deck2,
                        onSyncToPlaying = onSyncToPlayingDeck1,
                        onLoad = onLoadDeck1,
                        onEqChanged = onEqChangedDeck1,
                        onGainChanged = onGainChangedDeck1,
                        onTempoChanged = onTempoChangedDeck1,
                        onSpeedBump = onSpeedBumpDeck1,
                        onJogNudge = onJogNudgeDeck1,
                        onSeekRequested = onSeekRequestedDeck1,
                        mixWindowBars = mixWindowBars,
                        waveform = deck1Waveform,
                        blendMarkers = deck1BlendMarkers,
                        // Story 5.11 (FR-2.6): per-deck transport group + control-mode gate.
                        autoDjEngaged = autoDjEngaged,
                        onStartStop = onStartStopDeck1,
                        onCuePressed = onCuePressedDeck1,
                        onCueReleased = onCueReleasedDeck1,
                        // Story 8.1 (UX-DR26): the deck's editor entry — unfolded views only.
                        showEditorEntry = true,
                        onOpenEditor = onOpenEditorDeck1,
                        modifier = Modifier.weight(1f),
                    )
                    DeckColumn(
                        deckId = DeckId.DECK_2,
                        state = deck2,
                        // Story 2.10 (AC-1): Deck 2 is now a real live deck — real callbacks, all
                        // routing to MixerController for DECK_2.
                        isLive = true,
                        isTransportTargeted = sharedTransportTargetDeckId == DeckId.DECK_2,
                        onSelectTransportDeck = onSelectTransportDeck2,
                        otherState = deck1,
                        onSyncToPlaying = onSyncToPlayingDeck2,
                        onLoad = onLoadDeck2,
                        onEqChanged = onEqChangedDeck2,
                        onGainChanged = onGainChangedDeck2,
                        onTempoChanged = onTempoChangedDeck2,
                        onSpeedBump = onSpeedBumpDeck2,
                        onJogNudge = onJogNudgeDeck2,
                        onSeekRequested = onSeekRequestedDeck2,
                        mixWindowBars = mixWindowBars,
                        waveform = deck2Waveform,
                        blendMarkers = deck2BlendMarkers,
                        // Story 5.11 (FR-2.6): per-deck transport group + control-mode gate.
                        autoDjEngaged = autoDjEngaged,
                        onStartStop = onStartStopDeck2,
                        onCuePressed = onCuePressedDeck2,
                        onCueReleased = onCueReleasedDeck2,
                        // Story 8.1 (UX-DR26): the deck's editor entry — unfolded views only.
                        showEditorEntry = true,
                        onOpenEditor = onOpenEditorDeck2,
                        modifier = Modifier.weight(1f).drawWithContent {
                            drawContent()
                            drawLine(hairlineColor, Offset.Zero, Offset(0f, size.height), strokeWidth = 1.dp.toPx())
                        },
                    )
                }
                // FR-2.4/UX-DR14: bottom bar - crossfader visible by default unfolded.
                // Story 2.29 (request 8): master volume moved OUT of this row entirely - it now
                // lives as MasterVolumeKnob in the top toolbar row above (see the "Story 2.29"
                // comment there for the focus-order note: the knob's declaration precedes
                // Crossfader's in the composition regardless, since the whole top toolbar Column
                // is declared before this bottom-bar Row - UX-DR23's Deck 1 -> Deck 2 -> master ->
                // crossfader -> transport order still holds).
                Row(
                    modifier = Modifier.fillMaxWidth().testTag("Mixer footer").drawBehind {
                        drawLine(hairlineColor, Offset.Zero, Offset(size.width, 0f), strokeWidth = 1.dp.toPx())
                    }.padding(start = horizontalSpacing, end = horizontalSpacing, top = UiSpacing.S2, bottom = UiSpacing.S3),
                    horizontalArrangement = Arrangement.spacedBy(UiSpacing.S4),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Story 2.28 (request 6, AC-5): a visual-only "--||--" label sits below the
                    // crossfader track, unfolded only. The weight(1f) that used to sit directly
                    // on the Crossfader call moves up onto this wrapping Column (weight is a
                    // RowScope-only modifier - Crossfader is no longer a direct Row child).
                    // Project owner request 2026-09-27: the crossfader now STRETCHES to fill this
                    // whole bottom-left region (Crossfader's own hardcoded width is gone - width
                    // is call-site-owned), and the label is centred under it rather than hugging
                    // the left edge.
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(UiSpacing.S1),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Crossfader(
                            value = crossfader,
                            onValueChange = onCrossfaderChanged,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(text = "--||--", color = UiColors.InkSecondary, style = UiType.Meta.copy(fontSize = 11.sp))
                    }
                    // Story 3.4 Task 7 (FR-3.5/UX-DR15): fade-length chips live in the bottom bar,
                    // after the crossfader (DESIGN.md Layout) — they adjust UPCOMING transitions
                    // only (future-only invariant). Folded view deliberately renders none.
                    // Story 5.11 (D3/D4 control-mode gate): when auto-DJ is ENGAGED these chips (and
                    // the shared transport row below) are the ONLY transport controls on the bar;
                    // when disengaged they hide entirely and the per-deck START/STOP + CUE groups
                    // inside each DeckColumn take over. Mutually exclusive — never both at once.
                    if (autoDjEngaged) {
                        MixWindowButtons(selectedBars = mixWindowBars, onSelect = onMixWindowChanged)
                    }
                    // Story 2.20 (AC-4): the one shared transport cluster, declared AFTER
                    // MixWindowButtons so the accessibility focus order literally ends "...->
                    // crossfader -> transport" (UX-DR23) — do not reorder ahead of it.
                    if (autoDjEngaged) {
                        SharedTransportRow(
                            state = sharedTransportState,
                            onPlayPause = onSharedPlayPause,
                            onStop = onSharedStop,
                            onSkip = onSkip,
                        )
                    }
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
                    Column(
                        modifier = Modifier.fillMaxSize().padding(horizontal = horizontalSpacing, vertical = UiSpacing.S2),
                        verticalArrangement = Arrangement.spacedBy(UiSpacing.S2),
                    ) {
                        DeckColumn(
                            deckId = DeckId.DECK_1,
                            state = deck1,
                            isLive = true,
                            otherState = deck2,
                            onSyncToPlaying = onSyncToPlayingDeck1,
                            onLoad = {},
                            onEqChanged = onEqChangedDeck1,
                            onGainChanged = onGainChangedDeck1,
                            onTempoChanged = onTempoChangedDeck1,
                            onSpeedBump = onSpeedBumpDeck1,
                            onJogNudge = onJogNudgeDeck1,
                            onSeekRequested = onSeekRequestedDeck1,
                            mixWindowBars = mixWindowBars,
                            waveform = deck1Waveform,
                            blendMarkers = deck1BlendMarkers,
                            // Story 5.11 (FR-2.6): per-deck transport group + control-mode gate.
                            autoDjEngaged = autoDjEngaged,
                            onStartStop = onStartStopDeck1,
                            onCuePressed = onCuePressedDeck1,
                            onCueReleased = onCueReleasedDeck1,
                            modifier = Modifier.weight(1f),
                        )
                        // Story 2.20 (AC-4): folded's transport ALWAYS targets Deck 1 directly
                        // (never through the shared active-deck resolution, AC-5) — folded only
                        // ever shows Deck 1, so there is no ambiguity to resolve.
                        // Story 5.11 (D3/D4): folded honours the same control-mode gate as
                        // unfolded — auto-DJ ENGAGED → shared transport; disengaged → per-deck
                        // START/STOP + CUE inside Deck 1's group.
                        if (autoDjEngaged) {
                            SharedTransportRow(
                                state = deck1,
                                onPlayPause = onPlayPauseDeck1,
                                onStop = onStopDeck1,
                                onSkip = onSkip,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    if (crossfaderRevealed) {
                        // Width is pinned HERE (Crossfader no longer carries an intrinsic width) so
                        // the folded overlay keeps its own compact, centered-on-swipe-up footprint —
                        // the stretch-to-fill is an unfolded-bottom-bar-only request.
                        Crossfader(
                            value = crossfader,
                            onValueChange = onCrossfaderChanged,
                            modifier = Modifier.align(Alignment.BottomCenter).width(160.dp).padding(bottom = UiSpacing.S4),
                        )
                    }
                }
            }
        }
    }
}

/** Client-area constraints drive spacing only; callers still own all insets and view selection. */
@Composable
private fun ResponsiveMixerFrame(modifier: Modifier, viewState: MixerViewState, content: @Composable ColumnScope.(Dp) -> Unit) {
    BoxWithConstraints(modifier) {
        val footprint = LocalDensity.current.mixerControlFootprints()
        // Choose outer margins only when the resulting two-deck inner footprint still fits.
        // This prevents a larger window re-entering a taller layout at an unrelated breakpoint.
        val horizontalSpacing = when {
            viewState == MixerViewState.FOLDED -> UiSpacing.S4
            constraints.maxWidth >= 2 * (footprint.wideBand + 2 * footprint.s2) + 3 * footprint.s4 -> UiSpacing.S4
            constraints.maxWidth >= 2 * (footprint.narrowBand + 2 * footprint.s1) + 3 * footprint.s2 -> UiSpacing.S2
            else -> UiSpacing.S1
        }
        Column(Modifier.fillMaxSize()) { content(horizontalSpacing) }
    }
}

/** Desktop-only manual toggle (AD-19: "Windows both selectable") — reuses `LibraryScreen`'s existing filter-chip visual pattern. */
@Composable
private fun ViewStateToggle(
    viewState: MixerViewState,
    onSelect: (MixerViewState) -> Unit,
) {
    Row(
        modifier = Modifier.padding(horizontal = UiSpacing.S4, vertical = UiSpacing.S1),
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
            style = MIXER_BUTTON_STYLE,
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
            MixWindowChip(label = "$bars", selected = bars == selectedBars, onClick = { onSelect(bars) })
        }
    }
}

@Composable
private fun MixWindowChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        shape = UiShapes.Sm,
        color = if (selected) UiColors.AccentBrand else UiColors.SurfaceRaised,
        modifier = Modifier
            .widthIn(min = 48.dp)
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
            style = MIXER_BUTTON_STYLE,
            modifier = Modifier.padding(horizontal = UiSpacing.S2, vertical = UiSpacing.S2),
        )
    }
}

/**
 * Library BPM/Camelot-key scan trigger — a maintenance action against the FULL indexed library,
 * unfolded-only (top row above the deck pair; folded has no library-adjacent controls,
 * UX-DR20). Same `Surface`/`clickable`/`heightIn(48.dp)` chip shell as [ViewStateChip]/
 * [MixWindowChip]. While [scanning] the button shows live progress text (e.g. "Scanning 12 / 340")
 * and wears an `AccentActive` border — the SAME green the automation glow and the progress bar's
 * mix-start highlight already use, so "the app is automatically doing something in the
 * background" reads consistently everywhere — and is never clickable regardless of [enabled]
 * (a scan runs to completion, it is not re-triggerable/cancellable from here). When idle,
 * [enabled] alone gates clickability and the ink color (`InkPrimary` vs `InkDisabled`) —
 * disabled whenever either deck is PLAYING, per the caller's own gate.
 */
@Composable
private fun LibraryScanButton(scanning: Boolean, progressText: String?, enabled: Boolean, onClick: () -> Unit) {
    val clickable = enabled && !scanning
    Surface(
        shape = UiShapes.Sm,
        color = UiColors.SurfaceRaised,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .then(
                if (scanning) {
                    Modifier.border(BorderStroke(2.dp, UiColors.AccentActive), UiShapes.Sm)
                } else {
                    Modifier
                },
            )
            .clickable(enabled = clickable, onClick = onClick)
            .semantics {
                role = Role.Button
                contentDescription = when {
                    scanning -> "Scan library, ${progressText ?: "in progress"}"
                    !enabled -> "Scan library, disabled while a deck is playing"
                    else -> "Scan library"
                }
            },
    ) {
        Text(
            text = progressText ?: "Scan Library",
            color = if (clickable) UiColors.InkPrimary else UiColors.InkDisabled,
            style = MIXER_BUTTON_STYLE,
            modifier = Modifier.padding(horizontal = UiSpacing.S3, vertical = UiSpacing.S2),
        )
    }
}

/**
 * Story 2.27 (AC-1/AC-2): the one-touch "Reset Decks" chip — unfolded-only, leading slot of the
 * top toolbar row above the deck pair (before the Library scan cluster; folded has no
 * library-adjacent controls at all, UX-DR20). Same `Surface`/`clickable`/`heightIn(min = 48.dp)`
 * chip shell as [LibraryScanButton]/[ViewStateChip]/[MixWindowChip]. Always enabled — resetting
 * an already-fresh mixer is a safe, idempotent no-op (the reducer just re-applies fresh-state
 * defaults). Hard hand-back (AD-4): every control returns to its fresh default and the
 * crossfader recenters, so the chip itself is never automation-driven and never wears the
 * automation glow. Tap flows through `MixerController.onResetDecks` → `Command.ResetDecks`.
 */
@Composable
private fun ResetDecksButton(onClick: () -> Unit) {
    Surface(
        shape = UiShapes.Sm,
        color = UiColors.SurfaceRaised,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            // UX-DR23 floor: one merged TalkBack stop — clickable() merges descendants, so the
            // role + description read as a single coherent announcement.
            .semantics {
                role = Role.Button
                contentDescription = "Reset Decks"
            },
    ) {
        Text(
            text = "Reset Decks",
            color = UiColors.InkPrimary,
            style = MIXER_BUTTON_STYLE,
            modifier = Modifier.padding(horizontal = UiSpacing.S3, vertical = UiSpacing.S2),
        )
    }
}

/**
 * Story 5.10 (AC-1..AC-5): the unfolded top-toolbar AUTO MIX toggle — a true-state projection of
 * `MixerState.autoDjEngaged`. [engaged] reflects the flag and a tap calls [onClick], which routes
 * to `MixerController.onToggleAutoDj()` (AC-5). Same `Surface`/`clickable`/`heightIn(min = 48.dp)`
 * chip shell as [ResetDecksButton]/[LibraryScanButton]/[MixWindowChip].
 *
 * Idle (`false`) wears a `SurfaceRaised` fill + `InkPrimary` label — the standard chip look (AC-1).
 * Engaged (`true`) wears an `AccentActive` fill (AC-1) — the SAME green the sync-indicator's
 * "locked" dot, the automation glow, and the progress/scan fills use, so "automation is active"
 * reads consistently everywhere. The label flips to `SurfaceBase` on the green fill to hold AA
 * contrast across every Story 5.9 palette (a light `InkPrimary` on the bright dark-theme green
 * would fail); `SurfaceBase` is a dark ink on each palette's `AccentActive`.
 *
 * Engaged-but-waiting (`[waiting]` — review decision 2026-10-10): the fill stays `AccentActive`
 * (the flag IS on) but a thin `Warning` ring is drawn around the chip and the TalkBack label
 * gains the wait reason ("waiting for a free deck"), so an enable that found a HELD or playing
 * freed deck surfaces its wait instead of silently sitting green over dead air. It is still the
 * same Switch — [onClick] re-runs [onToggleAutoDj] and the wait clears on the next re-arm or on
 * disengage.
 *
 * Never wears the automation glow: this is a user-driven control, not an automation-driven one.
 */
@Composable
private fun AutoMixToggleButton(engaged: Boolean, waiting: Boolean, onClick: () -> Unit) {
    Surface(
        shape = UiShapes.Sm,
        color = if (engaged) UiColors.AccentActive else UiColors.SurfaceRaised,
        border = if (engaged && waiting) BorderStroke(2.dp, UiColors.Warning) else null,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            // AC-4: role + explicit on/off state in one merged TalkBack stop. The decision-2026-10-10
            // waiting state appends its reason so TalkBack never reports "enabled" over a stuck wait.
            .semantics {
                role = Role.Switch
                contentDescription = when {
                    engaged && waiting -> "Auto mix, enabled, waiting for a free deck"
                    engaged -> "Auto mix, enabled"
                    else -> "Auto mix, disabled"
                }
            },
    ) {
        Text(
            text = "AUTO MIX",
            color = if (engaged) UiColors.SurfaceBase else UiColors.InkPrimary,
            style = MIXER_BUTTON_STYLE,
            modifier = Modifier.padding(horizontal = UiSpacing.S3, vertical = UiSpacing.S2),
        )
    }
}

/**
 * Real-time visual companion to [LibraryScanButton] (same request as the button's own feature —
 * a live status indicator, not just the button's own text label). Same 4dp-tall
 * `ControlTrack`/`AccentActive` visual language `DeckColumn`'s progress-line (and its mix-start
 * highlight) already use — a determinate bar filling left-to-right as [processed] approaches
 * [total], so "an automated background process is under way" reads consistently with every other
 * green-progress surface in the app. [total] can legitimately be `0` for the brief window before
 * the first `onProgress` callback lands (or a genuinely empty library) — the fill fraction fails
 * closed to `0f` rather than divide-by-zero.
 */
@Composable
private fun LibraryScanProgressBar(processed: Int, total: Int, modifier: Modifier = Modifier) {
    val fraction = if (total > 0) (processed.toFloat() / total).coerceIn(0f, 1f) else 0f
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(UiSpacing.S1)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .background(UiColors.ControlTrack)
                .semantics { contentDescription = "Library scan progress, $processed of $total tracks" },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .height(4.dp)
                    .background(UiColors.AccentActive),
            )
        }
        Text(
            text = "$processed / $total",
            color = UiColors.InkSecondary,
            style = UiType.Meta,
        )
    }
}

/**
 * Story 2.20 (AC-4): the ONE shared Play/Pause/Stop/Skip cluster — replaces the old per-deck
 * duplicated `TransportRow`. Mockup left-to-right order is Play/Pause, Skip, Stop (NOT the old
 * per-deck row's Play/Pause, Stop, Skip order — following the mockup here is this story's whole
 * point). [state] is the resolved active deck's [DeckState] (unfolded: whatever
 * `MixerState.resolveSharedTransportDeck()` picks; folded: always Deck 1) — a `null` [state]
 * (AC-6's genuine cold-boot no-op case) renders the idle "Play" look without crashing.
 */
@Composable
private fun SharedTransportRow(
    state: DeckState?,
    onPlayPause: () -> Unit,
    onStop: () -> Unit,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val playing = state?.transportState == DeckTransportState.PLAYING
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(UiSpacing.S3, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TransportButton(
            icon = if (playing) TransportIcon.PAUSE else TransportIcon.PLAY,
            engaged = playing,
            contentDescription = if (playing) "Pause" else "Play",
            onClick = onPlayPause,
        )
        TransportButton(icon = TransportIcon.SKIP, engaged = false, contentDescription = "Skip", onClick = onSkip)
        TransportButton(icon = TransportIcon.STOP, engaged = false, contentDescription = "Stop", onClick = onStop)
    }
}

/**
 * UX-DR16: the real transport button (Story 2.9, AC-4; relocated here from `DeckColumn.kt` in
 * Story 2.20 since transport is no longer per-deck) — "≥48dp round button; surface-raised idle,
 * accent-brand engaged." A single 48dp circular `Box` (the visual circle IS the touch target here
 * — unlike `SpeedBumpButton`'s smaller-visual-inside-larger-target technique, a ≥48dp circle
 * satisfies AC-4's literal size requirement directly, so no inner/outer split is needed). Uses
 * `detectTapGestures` (not `Modifier.clickable`) purely to stay consistent with `DeckColumn.kt`'s
 * other custom-gesture controls; a transport tap has no press-and-hold semantics to handle, so no
 * `tryAwaitRelease`-based hold-state is needed here. `elevation`/shadow is never applied anywhere
 * in this codebase's components (AC's flat-tonal-layering rule) — a plain `Modifier.background`
 * shape needs none.
 *
 * `Skip`'s call sites route through `MixerController.onSkip()` (deck-agnostic since Story 3.6) —
 * this composable itself is agnostic to that; it renders correctly regardless of what `onClick`
 * does.
 */
/**
 * Story 2.28 (request 3, AC-1): the four transport glyphs `TransportButton` draws in place of its
 * old text label — a right-pointing triangle (PLAY), two vertical bars (PAUSE), a filled square
 * (STOP), and two right-pointing chevrons (SKIP, "&gt;&gt;"). Purely a drawing selector; carries
 * no TalkBack meaning of its own (that stays on `TransportButton`'s own separate
 * `contentDescription` parameter, unchanged by this story per AC-1's own requirement).
 *
 * Story 5.11 (FR-2.6): promoted `private` → `internal` and gained the [CUE] glyph so
 * `DeckColumn.kt`'s per-deck `DeckTransportGroup` (START/STOP + CUE) can reuse this same
 * 48dp round transport look; `CUE` is drawn as a centred dot (a distinct symbol from PLAY's
 * triangle / PAUSE's bars / STOP's square / SKIP's chevrons).
 */
internal enum class TransportIcon { PLAY, PAUSE, STOP, SKIP, CUE }

/**
 * UX-DR16: the real transport button (Story 2.9, AC-4; relocated here from `DeckColumn.kt` in
 * Story 2.20 since transport is no longer per-deck) — "≥48dp round button; surface-raised idle,
 * accent-brand engaged." A single 48dp circular `Box` (the visual circle IS the touch target here
 * — unlike `SpeedBumpButton`'s smaller-visual-inside-larger-target technique, a ≥48dp circle
 * satisfies AC-4's literal size requirement directly, so no inner/outer split is needed). Uses
 * `detectTapGestures` (not `Modifier.clickable`) purely to stay consistent with `DeckColumn.kt`'s
 * other custom-gesture controls; a transport tap has no press-and-hold semantics to handle, so no
 * `tryAwaitRelease`-based hold-state is needed here. `elevation`/shadow is never applied anywhere
 * in this codebase's components (AC's flat-tonal-layering rule) — a plain `Modifier.background`
 * shape needs none.
 *
 * Story 2.28 (request 3, AC-1): the old text label (`"Play"`/`"Skip"`/`"Stop"`) is replaced by a
 * drawn [TransportIcon] glyph in `ink-primary`, via `Modifier.drawBehind` — this file's own
 * established drawing technique (matching `DeckColumn.kt`'s `Jog` outer-ring dash). The button's
 * 48dp round footprint and `AccentBrand`/`SurfaceRaised` engaged-state background are unchanged;
 * only the glyph inside changed. TalkBack labels stay exactly "Play"/"Pause"/"Skip"/"Stop" via the
 * unchanged, separate `contentDescription` parameter.
 *
 * `Skip`'s call sites route through `MixerController.onSkip()` (deck-agnostic since Story 3.6) —
 * this composable itself is agnostic to that; it renders correctly regardless of what `onClick`
 * does.
 *
 * Story 5.11 (FR-2.6): promoted `private` → `internal` (reused by `DeckColumn.kt`'s per-deck
 * `DeckTransportGroup`) and gained [enabled]. When [enabled] is false the button stays visible
 * (AC-1's visible-but-disabled rule — a deck with nothing loaded, or with analysis still in
 * flight, shows idle START/STOP/CUE rather than vanishing) but the glyph drops to `InkDisabled`,
 * the cap drops to `ControlTrack`, taps are ignored, and the TalkBack label carries the reason —
 * the same disabled idiom `LibraryScanButton` already uses (ink + clickability + description,
 * no `.disabled()` semantics call).
 */
@Composable
internal fun TransportButton(
    icon: TransportIcon,
    engaged: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    val glyphColor = if (enabled) UiColors.InkPrimary else UiColors.InkDisabled
    val capColor = when {
        engaged && enabled -> UiColors.AccentBrand
        enabled -> UiColors.SurfaceRaised
        else -> UiColors.ControlTrack
    }
    Box(
        modifier = Modifier
            .size(48.dp)
            .background(capColor, UiShapes.Full)
            .semantics {
                role = Role.Button
                this.contentDescription = contentDescription
            }
            .pointerInput(Unit) {
                detectTapGestures(onTap = { if (enabled) onClick() })
            }
            .drawBehind { drawTransportIcon(icon, glyphColor) },
    )
}

/**
 * Story 2.28 (AC-1): draws the glyph for [icon], inset from the button's full 48dp bounds so the
 * icon reads as a discrete symbol rather than filling the entire circle — [TRANSPORT_ICON_INSET]
 * leaves a visible ring of the button's own background color around the glyph on every side.
 *
 * Story 5.11 (FR-2.6): promoted `private` → `internal` so `DeckColumn.kt`'s per-deck `CueButton`
 * draws its `CUE` dot from this same single glyph source — one renderer, no per-file copies.
 */
internal fun DrawScope.drawTransportIcon(
    icon: TransportIcon,
    color: Color,
) {
    val inset = TRANSPORT_ICON_INSET.toPx()
    val glyphWidth = size.width - inset * 2f
    val glyphHeight = size.height - inset * 2f
    when (icon) {
        TransportIcon.PLAY -> {
            val path = Path().apply {
                moveTo(inset, inset)
                lineTo(inset, inset + glyphHeight)
                lineTo(inset + glyphWidth, inset + glyphHeight / 2f)
                close()
            }
            drawPath(path, color = color)
        }
        TransportIcon.PAUSE -> {
            val barWidth = glyphWidth * 0.32f
            val gap = glyphWidth - barWidth * 2f
            drawRect(color = color, topLeft = Offset(inset, inset), size = Size(barWidth, glyphHeight))
            drawRect(color = color, topLeft = Offset(inset + barWidth + gap, inset), size = Size(barWidth, glyphHeight))
        }
        TransportIcon.STOP -> {
            drawRect(color = color, topLeft = Offset(inset, inset), size = Size(glyphWidth, glyphHeight))
        }
        TransportIcon.SKIP -> {
            val chevronWidth = glyphWidth * 0.44f
            val chevronGap = glyphWidth - chevronWidth * 2f
            val firstChevron = Path().apply {
                moveTo(inset, inset)
                lineTo(inset, inset + glyphHeight)
                lineTo(inset + chevronWidth, inset + glyphHeight / 2f)
                close()
            }
            val secondChevron = Path().apply {
                val startX = inset + chevronWidth + chevronGap
                moveTo(startX, inset)
                lineTo(startX, inset + glyphHeight)
                lineTo(startX + chevronWidth, inset + glyphHeight / 2f)
                close()
            }
            drawPath(firstChevron, color = color)
            drawPath(secondChevron, color = color)
        }
        TransportIcon.CUE -> {
            drawCircle(color = color, radius = glyphWidth * 0.3f, center = center)
        }
    }
}

/** Story 2.28 (AC-1): the visible margin between a [TransportButton]'s 48dp circle and its glyph. */
internal val TRANSPORT_ICON_INSET = 15.dp
