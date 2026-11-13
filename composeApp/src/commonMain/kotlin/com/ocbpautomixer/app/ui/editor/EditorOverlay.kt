package com.ocbpautomixer.app.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.Surface
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ocbpautomixer.app.MixerViewStateSelectable
import com.ocbpautomixer.app.ui.UiColors
import com.ocbpautomixer.app.ui.UiShapes
import com.ocbpautomixer.app.ui.UiSpacing
import com.ocbpautomixer.app.ui.UiType

// ---------------------------------------------------------------------------
// Story 8.1 mockup geometry — "placeholder-reasonable, not precision-critical"
// constants in the JOG_DASH_LENGTH/SPEED_BUMP_DELTA class. All colors/spacing/
// shapes/type reference the inherited tokens by name (UX-DR1–5); the editor
// never wears the automation glow.
// ---------------------------------------------------------------------------

/** Mixer-only 17sp semibold header-title style (the mockup's `.ed-title`; DeckColumn's 16sp precedent). */
private val EDITOR_HEADER_TITLE_STYLE = UiType.ControlLabel.copy(fontSize = 17.sp, fontWeight = FontWeight.SemiBold)

/** Mockup badge/chip label style (11px semibold, uppercase text supplied by the caller). */
private val EDITOR_BADGE_STYLE = UiType.ControlLabel.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold)

/** Position readout — the `display` role (tabular numerals) at the mockup's 20px size. */
private val EDITOR_READOUT_STYLE = UiType.Display.copy(fontSize = 20.sp)

private val EDITOR_READOUT_LABEL_STYLE = UiType.ControlLabel.copy(fontSize = 14.sp)

/** Marker flag caps (10px semibold uppercase labels). */
private val EDITOR_FLAG_CAP_STYLE = UiType.ControlLabel.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold)

/** Phrase-block labels — `meta` role at the mockup's 10px size. */
private val EDITOR_PHRASE_LABEL_STYLE = UiType.Meta.copy(
    fontSize = 10.sp,
    fontWeight = FontWeight.SemiBold,
    letterSpacing = 1.sp,
)

/** Primitive sub-cluster labels (mockup `.cluster-label`: 10px semibold uppercase, `ink-secondary`). */
private val EDITOR_CLUSTER_LABEL_STYLE = UiType.Meta.copy(
    fontSize = 10.sp,
    fontWeight = FontWeight.SemiBold,
    letterSpacing = 1.sp,
)

/** Primitive/audition/save pill buttons (mockup `.pbtn`: 12px semibold uppercase). */
internal val EDITOR_PILL_BUTTON_STYLE = UiType.ControlLabel.copy(
    fontSize = 12.sp,
    fontWeight = FontWeight.SemiBold,
)

/** The interval micro-stretch readout (mockup `.ro-interval`: 14px semibold) — review 2026-11-11
 *  (n): derived from the `display` role (the `tnum` font feature rides along) at 14px, per
 *  UX-DR30 and the 8-1 position readout precedent. */
private val EDITOR_INTERVAL_READOUT_STYLE = UiType.Display.copy(fontSize = 14.sp)

/** The status micro line (mockup `.micro`: 12px `ink-secondary`). */
private val EDITOR_MICRO_LINE_STYLE = UiType.ControlLabel.copy(fontSize = 12.sp)

/** Marker lines start below the flag-cap band (the mockup's `.mline{top:24px}`). */
private val EDITOR_FLAG_BAND = 24.dp

/** Flag-cap geometry (mockup `.flag`: 20px tall, 9px horizontal padding, full-rounded). */
private val EDITOR_FLAG_CAP_HEIGHT = 20.dp
private val EDITOR_FLAG_CAP_PAD = 9.dp

/** Ghost lattice dash rhythm — the Jog's own dash constants' values. */
private val EDITOR_GHOST_DASH = 6.dp
private val EDITOR_GHOST_GAP = 4.dp

/** Windowed desktop sheet cap (the mockup's 1170px sheet). */
private val EDITOR_SHEET_MAX_WIDTH = 1170.dp

/** The canvas never collapses to nothing on a short window. */
private val EDITOR_CANVAS_MIN_HEIGHT = 160.dp

private val EDITOR_CANVAS_LABEL_INSET = 10.dp

/**
 * Story 8.1 (UX-DR26 `editor-overlay`): the modal Editor Overlay — an unfolded-views-only
 * editing surface that owns input while open ("the surface beneath is not gesture-targetable",
 * UX-DR26/EXPERIENCE Foundation) and renders ONE track's documents over its waveform, layered
 * bottom→top per the approved mockup: phrase blocks → waveform body → beat ticks → bar lines →
 * ghost dashed lattice → snap highlight → marker lines (anchor `accent-brand`; Mix-Out `warning`,
 * bordered never filled) → audition cursor → flag caps.
 *
 * Story 8.3 fills the mockup's bands 4 and 6 inside this scaffold (DESIGN.md Layout & Spacing:
 * header / canvas / readout / **primitive cluster** / **cue + Suggest strip** / **audition +
 * save-revert**): the three select-then-act primitive sub-clusters, the AUDITION + SAVE/REVERT
 * row, and the OWNER SET badge with its live dirty dot. Story 8.4 fills the Suggest half of band 5
 * with the persisted candidate chips; Story 8.5 fills the cue half with SET CUE / CLEAR CUE
 * (leading the strip per the mockup) and the canvas's `accent-active` cue marker. The
 * [EditorEditState] is
 * hoisted at the App composition root (it keys the save-or-discard prompt and the SAVE request);
 * the overlay is a pure projection of it plus the tap-placed audition cursor, and every press
 * routes back through the callbacks (the AD-3 pipeline — the UI never mutates state directly).
 * The canvas renders the CANDIDATE grid + previewed phrase blocks live; the ghost layer draws
 * the COMMITTED engine grid dashed beneath ([EditorSnapshot.committedGrid] — they coincide on
 * uncalibrated rows).
 *
 * Layout per the mockup + increment DESIGN.md: header (title · owner badge · ghost toggle ·
 * CLOSE) → the dominant canvas → the position readout → the primitive cluster → the audition +
 * save/revert row; full-bleed on the unfolded phone, large centered sheet on the windowed
 * desktop. The [MixerViewStateSelectable] platform seam is the only honest desktop/Android
 * discriminator — the desktop window is sized to the Fold7 AVD's unfolded proportions (852dp),
 * so a width breakpoint cannot separate the two targets.
 */
@Composable
internal fun EditorOverlay(
    snapshot: EditorSnapshot,
    // Story 8.5: the default seeds the saved cue baseline too, so a default-rendered overlay
    // still projects the row's cue marker (App always passes a fully seeded edit state).
    edit: EditorEditState = EditorEditState.of(snapshot.grid, snapshot.cueFrame),
    statusLine: String? = null,
    auditionBlocked: Boolean = false,
    /**
     * Story 8.3: the badge's owner-doc presence — the row's at snapshot time ORed with "a save
     * landed this editor session" (App flips it on a Saved outcome so the badge reads OWNER SET
     * immediately, without refetching the row). Defaults to the snapshot's own decode.
     */
    ownerSet: Boolean = snapshot.ownerSet,
    onSetAnchorFromCursor: (EditorCursor?) -> Unit = {},
    onNudgeBars: (bars: Long) -> Unit = {},
    onRotateHalfBeats: (halfBeats: Int) -> Unit = {},
    onStretchInterval: (steps: Long) -> Unit = {},
    onSave: () -> Unit = {},
    onRevert: () -> Unit = {},
    onAudition: (EditorCursor?) -> Unit = {},
    /**
     * Story 8.4 (OGC FR-6): the Suggest strip's two presses — a chip tap auditions that persisted
     * frame (never the cursor, never the grid), and APPLY turns the selected chip into an
     * anchor-only calibration inside the existing dirty/edit flow (nothing persists before SAVE).
     */
    onAuditionSuggestion: (Long) -> Unit = {},
    onApplySuggestion: (EditorSuggestion) -> Unit = {},
    /**
     * Story 8.5 (OGC FR-7): the cue half's two presses — SET CUE acts at the audition cursor
     * (the pending cue is an in-editor preview), CLEAR CUE marks the saved cue's removal. Both
     * route through App's AD-3 callbacks; nothing persists until SAVE.
     */
    onSetCue: (EditorCursor?) -> Unit = {},
    onClearCue: () -> Unit = {},
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Ghost comparison layer (UX-DR27's approved assumption): off until toggled. Story 8.3 makes
    // it meaningful — the dashed layer draws the COMMITTED engine grid beneath the candidate.
    var ghostOn by remember(snapshot) { mutableStateOf(false) }
    // The tap-placed audition cursor — right of the anchor it is a snapped lattice element; in
    // the pre-anchor region (the off-grid intro) it holds the exact tapped frame (owner
    // amendment 2026-11-11). The RAW position is remembered; its classification re-derives
    // against the candidate grid on every edit (editorRecursor — a moved anchor can pull a
    // pre-anchor cursor onto the new lattice, a stretched lattice re-snaps the frame).
    var cursor by remember(snapshot) { mutableStateOf<EditorCursor?>(null) }
    // Story 8.4: the selected Suggest chip (UX-DR31 — "tap auditions, APPLY proposes"): selection is
    // view state keyed to the snapshot, and the tap never moves the audition cursor or the grid.
    var selectedSuggestion by remember(snapshot) { mutableStateOf<EditorSuggestion?>(null) }

    val totalFrames = snapshot.grid.totalFrames
    val candidateSpan = edit.candidateSpan(totalFrames)
    val previewBlocks = editorPreviewBlocks(snapshot.phraseBlocks, candidateSpan, snapshot.grid)
    val liveCursor = editorRecursor(cursor, candidateSpan)
    Box(modifier = modifier.fillMaxSize()) {
        EditorInputBlocker(modifier = Modifier.fillMaxSize())
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val windowed = MixerViewStateSelectable
            val sheetModifier = if (windowed) {
                Modifier
                    .align(Alignment.Center)
                    .fillMaxHeight()
                    .widthIn(max = EDITOR_SHEET_MAX_WIDTH)
                    .fillMaxWidth()
                    .padding(horizontal = UiSpacing.S6, vertical = UiSpacing.S6)
            } else {
                Modifier.fillMaxSize()
            }
            Surface(
                color = UiColors.SurfaceBase,
                shape = if (windowed) UiShapes.Lg else RectangleShape,
                border = if (windowed) BorderStroke(1.dp, UiColors.BorderHairline) else null,
                modifier = sheetModifier.testTag("editor overlay"),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .padding(UiSpacing.S4),
                    verticalArrangement = Arrangement.spacedBy(UiSpacing.S5),
                ) {
                    EditorHeader(
                        snapshot = snapshot,
                        dirty = edit.hasUnsavedEdits,
                        ownerSet = ownerSet,
                        ghostOn = ghostOn,
                        onGhostToggled = { ghostOn = it },
                        onClose = onClose,
                    )
                    EditorCanvas(
                        snapshot = snapshot,
                        candidateSpan = candidateSpan,
                        previewBlocks = previewBlocks,
                        committedSpan = snapshot.committedGrid,
                        ghostOn = ghostOn,
                        cursor = liveCursor,
                        cueMarker = edit.effectiveCueFrame?.let { editorCueMarker(it, candidateSpan) },
                        onCursorPlaced = { cursor = it },
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                    EditorReadout(cursor = liveCursor)
                    // DESIGN.md band 4 — the three select-then-act primitive sub-clusters.
                    EditorPrimitiveCluster(
                        edit = edit,
                        cursor = liveCursor,
                        totalFrames = totalFrames,
                        onSetAnchorFromCursor = onSetAnchorFromCursor,
                        onNudgeBars = onNudgeBars,
                        onRotateHalfBeats = onRotateHalfBeats,
                        onStretchInterval = onStretchInterval,
                    )
                    // DESIGN.md band 5 — the cue half (8.5) LEADS the strip; the Suggest half
                    // (8.4) follows. Chips label against the LIVE candidate lattice (the frozen
                    // "labels may change after a calibration" decision — review loop 1, G1), the
                    // same span the canvas draws.
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(UiSpacing.S2),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        EditorCueControls(
                            edit = edit,
                            cursor = liveCursor,
                            span = candidateSpan,
                            onSetCue = { onSetCue(liveCursor) },
                            onClearCue = onClearCue,
                        )
                        EditorSuggestStrip(
                            suggestions = snapshot.suggestions,
                            span = candidateSpan,
                            selected = selectedSuggestion,
                            onSelect = { suggestion ->
                                selectedSuggestion = suggestion
                                onAuditionSuggestion(suggestion.frame)
                            },
                            onApply = onApplySuggestion,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    // DESIGN.md band 6 — audition + save/revert with the status micro line.
                    EditorAuditionSaveRow(
                        edit = edit,
                        cursor = liveCursor,
                        auditionBlocked = auditionBlocked,
                        statusLine = statusLine,
                        onSave = onSave,
                        onRevert = onRevert,
                        onAudition = onAudition,
                    )
                }
            }
        }
    }
}

/**
 * Story 8.1 (UX-DR26): a transparent full-size node that consumes every pointer event — the
 * modal ownership contract ("while it is open it owns input, and the surface beneath is not
 * gesture-targetable"). The live set underneath continues unimpeded: this blocks touch input
 * only, never the audio path.
 */
@Composable
internal fun EditorInputBlocker(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent().changes.forEach { it.consume() }
                    }
                }
            },
    )
}

@Composable
private fun EditorHeader(
    snapshot: EditorSnapshot,
    dirty: Boolean,
    ownerSet: Boolean,
    ghostOn: Boolean,
    onGhostToggled: (Boolean) -> Unit,
    onClose: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(UiSpacing.S2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = snapshot.title.ifBlank { "Untitled track" },
            color = UiColors.InkPrimary,
            style = EDITOR_HEADER_TITLE_STYLE,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        OwnerBadge(dirty = dirty, ownerSet = ownerSet)
        GhostToggle(checked = ghostOn, onCheckedChange = onGhostToggled)
        CloseButton(onClick = onClose)
    }
}

/**
 * Story 8.3 (UX-DR34 `owner-badge`), Story 8.5: the header state chip — OWNER SET when the row
 * carries any owner document (the grid calibration OR the cue — [ownerSet], decoded from the
 * same snapshot row as the grid), ENGINE when the row is engine-derived. [dirty] lights the
 * bordered-ring dot (a `warning` ring, never a fill) while unsaved edits exist. The badge is
 * display-only (not a touch control), so it keeps the mockup's compact 28px-scale footprint
 * while its state is still announced to TalkBack as one merged utterance.
 */
@Composable
private fun OwnerBadge(dirty: Boolean, ownerSet: Boolean) {
    val labelText = if (ownerSet) "OWNER SET" else "ENGINE"
    val description = "${if (ownerSet) "Owner documents present" else "Engine-derived grid"}" +
        if (dirty) ", unsaved edits" else ""
    Surface(
        color = UiColors.SurfaceRaised,
        shape = UiShapes.Sm,
        // Review (UX-DR23): merged so badge + text read as one TalkBack utterance.
        modifier = Modifier.semantics(mergeDescendants = true) {
            contentDescription = description
        },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = UiSpacing.S3, vertical = UiSpacing.S1),
            horizontalArrangement = Arrangement.spacedBy(UiSpacing.S1),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (dirty) {
                // UX-DR34: a `warning` bordered ring — never a fill.
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .border(BorderStroke(2.dp, UiColors.Warning), UiShapes.Full),
                )
            }
            Text(text = labelText, color = UiColors.InkPrimary, style = EDITOR_BADGE_STYLE)
        }
    }
}

/**
 * The ghost toggle (UX-DR27's approved ghost engine-grid comparison assumption): a ≥48dp chip
 * that shows/hides the committed engine lattice drawn dashed (`control-tick`) beneath the
 * Effective Grid. `Role.Switch` + state in the TalkBack label — the same idiom the mixer's
 * AUTO MIX toggle uses.
 */
@Composable
private fun GhostToggle(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Surface(
        shape = UiShapes.Sm,
        color = if (checked) UiColors.SurfaceRaised else UiColors.SurfaceBase,
        border = BorderStroke(1.dp, UiColors.BorderHairline),
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clickable { onCheckedChange(!checked) }
            .semantics(mergeDescendants = true) {
                role = Role.Switch
                contentDescription = "Engine grid ghost, ${if (checked) "shown" else "hidden"}"
            },
    ) {
        Text(
            text = "GHOST",
            color = if (checked) UiColors.InkPrimary else UiColors.InkSecondary,
            style = EDITOR_BADGE_STYLE,
            modifier = Modifier.padding(horizontal = UiSpacing.S3, vertical = UiSpacing.S2),
        )
    }
}

/** The ≥48dp CLOSE pill (mockup `.pbtn.close-btn`; role + label for TalkBack). */
@Composable
private fun CloseButton(onClick: () -> Unit) {
    Surface(
        shape = UiShapes.Full,
        color = UiColors.SurfaceRaised,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp)
            .clickable(onClick = onClick)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = "Close editor"
            },
    ) {
        Text(
            text = "CLOSE",
            color = UiColors.InkPrimary,
            style = EDITOR_BADGE_STYLE,
            modifier = Modifier.padding(horizontal = UiSpacing.S3, vertical = UiSpacing.S2),
        )
    }
}

/**
 * Story 8.1 (UX-DR27 `waveform-canvas`): the dominant layered canvas. Pan (drag), zoom (pinch /
 * mouse wheel) and tap place the audition cursor — snapped to the nearest grid element right of
 * the anchor, held as a raw "before bar 1" position in the pre-anchor region (owner amendment
 * 2026-11-11) — [EditorViewportMath] owns every mapping. Presence-gated: only present layers
 * render, no placeholders for absent docs; the anchor marker is always present (a usable grid is
 * an opening precondition).
 *
 * Story 8.3: the canvas renders the CANDIDATE grid + the PREVIEWED phrase blocks live (every
 * primitive press re-renders immediately), and the ghost layer draws the COMMITTED engine grid
 * dashed beneath ([committedSpan] — it coincides with the candidate on uncalibrated rows). The
 * Mix-Out ceiling keeps its source-frame position (it survives a re-base per AD-29); only its
 * bar reading re-derives against the candidate lattice.
 */
@Composable
private fun EditorCanvas(
    snapshot: EditorSnapshot,
    candidateSpan: EditorGridSpan,
    previewBlocks: List<EditorPhraseBlock>,
    committedSpan: EditorGridSpan?,
    ghostOn: Boolean,
    cursor: EditorCursor?,
    /** Story 8.5: the effective cue marker against the candidate lattice (`null` = no cue). */
    cueMarker: EditorCueMarker?,
    onCursorPlaced: (EditorCursor?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val span = candidateSpan
    // Viewport-only state, reset per snapshot (the overlay is keyed to the track it opened for).
    var pxPerBar by remember(snapshot) { mutableStateOf(EditorViewportMath.DEFAULT_PX_PER_BAR) }
    var panPx by remember(snapshot) { mutableStateOf(0f) }
    var viewportWidthPx by remember { mutableStateOf(0) }
    // Review: the opening pan is derived once from the FIRST real viewport size — before any
    // user pan — so the canvas opens centered on the anchor (bar 1). A track whose anchor sits
    // minutes in (the off-grid-intro class) then opens with its grid element visible instead of
    // at pan 0.
    var panInitialized by remember(snapshot) { mutableStateOf(false) }

    // Zoom about a viewport focus point, shared by the wheel loop and the pinch gesture. The
    // local function reads/writes the delegated state directly (the state objects are stable
    // across recompositions), and the gesture blocks below are keyed on the span so a track
    // change restarts them with the fresh geometry.
    fun applyZoom(factor: Float, focusPx: Float) {
        val viewport = viewportWidthPx.toFloat()
        val currentPan = EditorViewportMath.clampPan(
            panPx,
            EditorViewportMath.contentWidthPx(span, pxPerBar),
            viewport,
        )
        val newPxPerBar = EditorViewportMath.zoomedPxPerBar(pxPerBar, factor)
        panPx = EditorViewportMath.panAfterZoom(currentPan, pxPerBar, newPxPerBar, viewport, focusPx, span)
        pxPerBar = newPxPerBar
    }

    fun currentPan(): Float = EditorViewportMath.clampPan(
        panPx,
        EditorViewportMath.contentWidthPx(span, pxPerBar),
        viewportWidthPx.toFloat(),
    )

    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    // Every value the DrawScope lambda needs is hoisted into a val BEFORE it — UiColors is a
    // @Composable property and cannot be read inside drawBehind (WaveformStrip's precedent).
    val surfaceBase = UiColors.SurfaceBase
    val borderHairline = UiColors.BorderHairline
    val surfaceRaised = UiColors.SurfaceRaised
    val inkPrimary = UiColors.InkPrimary
    val inkSecondary = UiColors.InkSecondary
    val inkDisabled = UiColors.InkDisabled
    val controlTick = UiColors.ControlTick
    val controlCap = UiColors.ControlCap
    val accentBrand = UiColors.AccentBrand
    val accentActive = UiColors.AccentActive
    val warning = UiColors.Warning
    val flagBandPx = with(density) { EDITOR_FLAG_BAND.toPx() }
    val capTopPx = with(density) { 4.dp.toPx() }
    val capHeightPx = with(density) { EDITOR_FLAG_CAP_HEIGHT.toPx() }
    val capPadPx = with(density) { EDITOR_FLAG_CAP_PAD.toPx() }
    val capCorner = CornerRadius(capHeightPx / 2f)
    val capStrokePx = with(density) { 1.dp.toPx() }
    val labelInsetPx = with(density) { EDITOR_CANVAS_LABEL_INSET.toPx() }
    val anchorCap = remember(textMeasurer, density) { textMeasurer.measure("BAR 1", EDITOR_FLAG_CAP_STYLE) }
    val mixOutCap = remember(textMeasurer, density) { textMeasurer.measure("MIX-OUT", EDITOR_FLAG_CAP_STYLE) }
    val cursorCap = remember(textMeasurer, density) { textMeasurer.measure("AUDITION", EDITOR_FLAG_CAP_STYLE) }
    // Story 8.5: the cue flag cap — `CUE · BAR n` against the LIVE candidate lattice (bare `CUE`
    // pre-anchor). Measured per flag text (it changes when the reading re-derives), the same
    // remember idiom the sibling caps use — density keyed so a density change re-measures.
    val cueFlag = cueMarker?.let { editorCueFlagLabel(it) }
    val cueCap = remember(textMeasurer, density, cueFlag) { cueFlag?.let { textMeasurer.measure(it, EDITOR_FLAG_CAP_STYLE) } }
    val phraseLabelLayouts = remember(textMeasurer, density, snapshot) {
        previewBlocks.associate { it.label to textMeasurer.measure(it.label.uppercase(), EDITOR_PHRASE_LABEL_STYLE) }
    }
    // Mix-out bar number for the canvas semantics (marker identity is never color-only) — it
    // re-derives against the CANDIDATE lattice as the preview moves. Review 2026-11-11 (q):
    // when the candidate anchor moves PAST the marker's frame (`barNumberAt` returns null), the
    // description keeps naming the marker with its honest new reading instead of dropping it.
    val mixOutBar = snapshot.mixOutPointFrame?.let { EditorViewportMath.barNumberAt(it, span) }
    // Story 8.5 (UX-DR23): the cue marker's identity is spoken in the canvas description — the
    // live bar reading + the owner-set marker, never color-only.
    val cueDescription = cueMarker?.let { editorCueMarkerDescription(it) }
    val canvasDescription = buildString {
        append("Editor waveform canvas")
        if (previewBlocks.isNotEmpty()) append(", ${previewBlocks.size} phrase blocks")
        append(". Bar 1 anchor marker")
        when {
            mixOutBar != null -> append(", mix-out ceiling marker at bar $mixOutBar")
            snapshot.mixOutPointFrame != null ->
                append(", mix-out ceiling marker before bar 1 on the candidate grid")
        }
        cueDescription?.let {
            append(", ")
            append(it)
        }
        cursor?.let {
            append(", audition cursor at ")
            append(EditorViewportMath.readout(it))
        }
        // Review 2026-11-11 (r): the ghost layer's data source is observable — the committed
        // lattice's own identity is named (the established position-naming idiom), so the
        // description proves the dashed layer draws the COMMITTED grid, never the candidate.
        if (ghostOn) {
            append(", engine grid ghost shown")
            committedSpan?.let { append(", its bar 1 at ${EditorViewportMath.formatTime(it.anchorFrame)}") }
        }
    }

    Box(
        modifier = modifier
            .heightIn(min = EDITOR_CANVAS_MIN_HEIGHT)
            .onSizeChanged {
                viewportWidthPx = it.width
                if (!panInitialized && it.width > 0) {
                    panPx = EditorViewportMath.initialPan(span, pxPerBar, it.width.toFloat())
                    panInitialized = true
                }
            }
            .clip(UiShapes.Md)
            .background(surfaceBase)
            .semantics { contentDescription = canvasDescription }
            .testTag("editor canvas")
            // Gesture order: tap first (a clean tap is never disturbed by the others), then the
            // mouse-wheel zoom loop (desktop Scroll events), then drag/pinch. Keyed on the span
            // so a track change restarts every gesture with the fresh geometry.
            .pointerInput(span) {
                detectTapGestures(onTap = { offset ->
                    // A tap with no usable docs places nothing — the cursor is simply not
                    // placed (fail-closed; unreachable while the overlay is open because the
                    // snapshot gate requires a usable grid, kept honest for direct reuse).
                    // Right of the anchor the tap snaps to the nearest grid element; before
                    // the anchor it holds the exact tapped frame (owner amendment).
                    onCursorPlaced(
                        EditorViewportMath.cursorAtTap(
                            frame = EditorViewportMath.pxToFrame(offset.x + currentPan(), span, pxPerBar),
                            span = span,
                        ),
                    )
                })
            }
            .pointerInput(span) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type == PointerEventType.Scroll) {
                            val change = event.changes.firstOrNull() ?: continue
                            // Review guard: only a VERTICAL wheel delta is a canvas zoom — a
                            // horizontal-only scroll is not a zoom gesture and must not step
                            // the zoom (it stays unconsumed for any future panning use).
                            if (change.scrollDelta.y != 0f) {
                                // Wheel up = zoom in about the pointer, wheel down = zoom out.
                                val factor = if (change.scrollDelta.y < 0f) {
                                    EditorViewportMath.ZOOM_STEP_IN
                                } else {
                                    EditorViewportMath.ZOOM_STEP_OUT
                                }
                                applyZoom(factor, focusPx = change.position.x)
                                change.consume()
                            }
                        }
                    }
                }
            }
            .pointerInput(span) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    if (zoom != 1f) applyZoom(zoom, focusPx = centroid.x)
                    if (pan.x != 0f) {
                        panPx = EditorViewportMath.clampPan(
                            currentPan() - pan.x,
                            EditorViewportMath.contentWidthPx(span, pxPerBar),
                            viewportWidthPx.toFloat(),
                        )
                    }
                }
            }
            .drawBehind {
                drawEditorCanvasLayers(
                    snapshot = snapshot,
                    candidateSpan = candidateSpan,
                    previewBlocks = previewBlocks,
                    committedSpan = committedSpan,
                    ghostOn = ghostOn,
                    cursor = cursor,
                    cueMarker = cueMarker,
                    cueCap = cueCap,
                    pxPerBar = pxPerBar,
                    panPx = panPx,
                    viewportWidthPx = viewportWidthPx,
                    surfaceBase = surfaceBase,
                    surfaceRaised = surfaceRaised,
                    borderHairline = borderHairline,
                    inkSecondary = inkSecondary,
                    inkDisabled = inkDisabled,
                    controlTick = controlTick,
                    controlCap = controlCap,
                    accentBrand = accentBrand,
                    accentActive = accentActive,
                    warning = warning,
                    flagBandPx = flagBandPx,
                    capTopPx = capTopPx,
                    capHeightPx = capHeightPx,
                    capPadPx = capPadPx,
                    capCorner = capCorner,
                    capStrokePx = capStrokePx,
                    labelInsetPx = labelInsetPx,
                    anchorCap = anchorCap,
                    mixOutCap = mixOutCap,
                    cursorCap = cursorCap,
                    phraseLabelLayouts = phraseLabelLayouts,
                )
            },
    )
}

/**
 * Story 8.1: draws the mockup's layer stack bottom→top inside the canvas's DrawScope. Split out
 * of [EditorCanvas] so the composable stays a gesture/semantics shell and every layer keeps its
 * own named section. Story 8.3: the layers render the CANDIDATE grid + PREVIEWED blocks; the
 * ghost layer draws the COMMITTED engine grid's bar lines dashed beneath.
 */
private fun DrawScope.drawEditorCanvasLayers(
    snapshot: EditorSnapshot,
    candidateSpan: EditorGridSpan,
    previewBlocks: List<EditorPhraseBlock>,
    committedSpan: EditorGridSpan?,
    ghostOn: Boolean,
    cursor: EditorCursor?,
    /** Story 8.5: the effective cue marker (the containing bar line on the live lattice, or the exact frame pre-anchor). */
    cueMarker: EditorCueMarker?,
    /** Story 8.5: the pre-measured `CUE · BAR n` / `CUE` flag cap. */
    cueCap: TextLayoutResult?,
    pxPerBar: Float,
    panPx: Float,
    viewportWidthPx: Int,
    surfaceBase: Color,
    surfaceRaised: Color,
    borderHairline: Color,
    inkSecondary: Color,
    inkDisabled: Color,
    controlTick: Color,
    controlCap: Color,
    accentBrand: Color,
    accentActive: Color,
    warning: Color,
    flagBandPx: Float,
    capTopPx: Float,
    capHeightPx: Float,
    capPadPx: Float,
    capCorner: CornerRadius,
    capStrokePx: Float,
    labelInsetPx: Float,
    anchorCap: TextLayoutResult,
    mixOutCap: TextLayoutResult,
    cursorCap: TextLayoutResult,
    phraseLabelLayouts: Map<String, TextLayoutResult>,
) {
    // Everything maps through the CANDIDATE grid — the canvas is the live preview (Story 8.3).
    val span = candidateSpan
    val viewportWidth = size.width
    val viewportHeight = size.height
    if (viewportWidth <= 0f || viewportHeight <= 0f) return
    val contentWidth = EditorViewportMath.contentWidthPx(span, pxPerBar)
    val pan = EditorViewportMath.clampPan(panPx, contentWidth, viewportWidthPx.toFloat())
    fun xOf(frame: Long): Float = EditorViewportMath.frameToPx(frame, span, pxPerBar) - pan
    val visibleStartFrame = EditorViewportMath.pxToFrame(pan, span, pxPerBar)
    val visibleEndFrame = EditorViewportMath.pxToFrame(pan + viewportWidth, span, pxPerBar)

    // 1 · Phrase blocks — `surface-raised` panels behind the waveform with a `border-hairline`
    // LEFT border (none on the first block, the mockup's `.band.first`), `ink-secondary` meta
    // labels at each block's bottom-left. Presence-gated: absent phrase map → nothing drawn.
    // Story 8.3: the PREVIEWED blocks re-render live on every primitive press.
    previewBlocks.forEachIndexed { blockIndex, block ->
        val left = xOf(block.startFrame)
        val right = xOf(block.endFrame)
        if (right <= 0f || left >= viewportWidth) return@forEachIndexed
        val visibleLeft = left.coerceAtLeast(0f)
        val visibleRight = right.coerceAtMost(viewportWidth)
        if (visibleRight <= visibleLeft) return@forEachIndexed
        drawRect(
            color = surfaceRaised,
            topLeft = Offset(visibleLeft, 0f),
            size = Size(visibleRight - visibleLeft, viewportHeight),
        )
        if (blockIndex > 0 && left >= 0f) {
            drawRect(
                color = borderHairline,
                topLeft = Offset(left, 0f),
                size = Size(1f, viewportHeight),
            )
        }
        val label = phraseLabelLayouts[block.label]
        if (label != null && left >= 0f && left + label.size.width <= viewportWidth) {
            drawText(
                textLayoutResult = label,
                color = inkSecondary,
                topLeft = Offset(left + labelInsetPx, viewportHeight - label.size.height - labelInsetPx),
            )
        }
    }

    // 2 · Waveform body — `ink-secondary` bins (legible, never competing with the grid over it),
    // peak-centered like the deck's own strip, mapped over the verified frame span.
    val bins = snapshot.waveform
    if (bins.isNotEmpty() && contentWidth > 0f) {
        val slotPx = contentWidth / bins.size
        val drawWidth = slotPx.coerceAtLeast(1f)
        val firstBin = ((visibleStartFrame * bins.size.toLong()) / span.totalFrames)
            .toInt().coerceIn(0, bins.lastIndex)
        val lastBin = (((visibleEndFrame * bins.size.toLong()) / span.totalFrames) + 1)
            .toInt().coerceIn(0, bins.lastIndex)
        for (bin in firstBin..lastBin) {
            val amplitude = bins[bin]
            if (amplitude > 0f && amplitude.isFinite()) {
                val barHeight = amplitude.coerceIn(0f, 1f) * viewportHeight * 0.9f
                val x = bin * slotPx - pan
                if (x + drawWidth < 0f || x > viewportWidth) continue
                drawRect(
                    color = inkSecondary,
                    topLeft = Offset(x, (viewportHeight - barHeight) / 2f),
                    size = Size(drawWidth, barHeight),
                )
            }
        }
    }

    // Grid index range visible this frame (bounded by MAX_CANVAS_TICKS like the deck's own strip).
    val gridUsable = span.intervalFrames > 0L && span.anchorFrame >= 0L && span.anchorFrame < span.totalFrames
    var firstIndex = 0L
    var drawLimit = -1L
    if (gridUsable) {
        val lastBeatIndex = (span.totalFrames - span.anchorFrame - 1) / span.intervalFrames
        if (lastBeatIndex >= 0L) {
            firstIndex = (((visibleStartFrame - span.anchorFrame) / span.intervalFrames) - 1)
                .coerceIn(0L, lastBeatIndex)
            val lastIndex = (((visibleEndFrame - span.anchorFrame) / span.intervalFrames) + 1)
                .coerceIn(0L, lastBeatIndex)
            if (lastIndex >= firstIndex) {
                drawLimit = minOf(lastIndex, firstIndex + EditorViewportMath.MAX_CANVAS_TICKS - 1)
            }
        }
    }

    // 3 + 4 · Beat ticks (`control-tick`, faintest) and bar lines (`ink-disabled`, one step above).
    if (drawLimit >= firstIndex) {
        for (index in firstIndex..drawLimit) {
            val x = xOf(span.anchorFrame + index * span.intervalFrames)
            drawRect(color = controlTick, topLeft = Offset(x - 0.5f, 0f), size = Size(1f, viewportHeight))
            if (index % EDITOR_BEATS_PER_BAR == 0L) {
                drawRect(color = inkDisabled, topLeft = Offset(x - 0.75f, 0f), size = Size(1.5f, viewportHeight))
            }
        }
    }

    // 5 · Ghost engine lattice — dashed `control-tick` bar lines beneath (UX-DR27's approved
    // assumption). Story 8.3: the dashed lines draw the COMMITTED engine grid's bar lines, so an
    // owner-calibrated (or mid-edit) candidate lattice can be compared against what the engine
    // currently schedules on. They coincide on uncalibrated, unedited rows.
    if (ghostOn && committedSpan != null) {
        val ghostBar = committedSpan.intervalFrames * EDITOR_BEATS_PER_BAR
        if (ghostBar > 0L && committedSpan.anchorFrame in 0 until committedSpan.totalFrames) {
            val pathEffect = PathEffect.dashPathEffect(
                floatArrayOf(EDITOR_GHOST_DASH.toPx(), EDITOR_GHOST_GAP.toPx()),
            )
            // Committed-lattice bar lines covering the visible window, bounded like the
            // candidate lattice's own tick loop (MAX_CANVAS_TICKS spirit).
            val firstBar = (((visibleStartFrame - committedSpan.anchorFrame) / ghostBar) - 1L)
                .coerceAtLeast(0L)
            var barIndex = firstBar
            var drawn = 0
            while (drawn < EditorViewportMath.MAX_CANVAS_TICKS) {
                val frame = committedSpan.anchorFrame + barIndex * ghostBar
                if (frame > visibleEndFrame || frame >= committedSpan.totalFrames) break
                val x = xOf(frame)
                drawLine(
                    color = controlTick,
                    start = Offset(x, 0f),
                    end = Offset(x, viewportHeight),
                    strokeWidth = 1.5f,
                    pathEffect = pathEffect,
                )
                barIndex += 1
                drawn += 1
            }
        }
    }

    // 6 · Snap highlight — the tap's snapped grid element, under the cursor that grips it.
    // A pre-anchor cursor is a raw position with no snap target, so no highlight.
    (cursor as? EditorCursor.OnGrid)?.let { onGrid ->
        val x = xOf(onGrid.element.frame)
        if (x >= -4f && x <= viewportWidth + 4f) {
            drawRect(color = accentBrand, topLeft = Offset(x - 3f, 0f), size = Size(6f, viewportHeight))
        }
    }

    // 7 · Marker lines — the anchor (`accent-brand`) and the presence-gated Mix-Out ceiling
    // (`warning`, bordered never filled). Both start below the flag-cap band (the mockup).
    val anchorX = xOf(span.anchorFrame)
    if (anchorX >= -1f && anchorX <= viewportWidth + 1f) {
        drawRect(
            color = accentBrand,
            topLeft = Offset(anchorX - 1f, flagBandPx),
            size = Size(2f, viewportHeight - flagBandPx),
        )
    }
    snapshot.mixOutPointFrame?.let { mixOutFrame ->
        val x = xOf(mixOutFrame)
        if (x >= -4f && x <= viewportWidth + 4f) {
            drawRect(color = warning, topLeft = Offset(x - 3f, flagBandPx), size = Size(1.5f, viewportHeight - flagBandPx))
            drawRect(color = warning, topLeft = Offset(x + 1.5f, flagBandPx), size = Size(1.5f, viewportHeight - flagBandPx))
        }
    }

    // 7b · Cue marker (Story 8.5, UX-DR32) — the `accent-active` 2px line at the cue's containing
    // bar line on the LIVE candidate lattice (the exact frame when no bar line contains it — the
    // pre-anchor cue draws at its raw position). Presence-gated: no cue → nothing drawn. An
    // owner-authored marker, never the automation glow.
    cueMarker?.let { marker ->
        val x = xOf(marker.frame)
        if (x >= -4f && x <= viewportWidth + 4f) {
            drawRect(
                color = accentActive,
                topLeft = Offset(x - 1f, flagBandPx),
                size = Size(2f, viewportHeight - flagBandPx),
            )
        }
    }

    // 8 · Audition cursor — the `control-cap` gripped position (on-grid element or raw
    // pre-anchor frame — both are exact positions on the track).
    cursor?.let { gripped ->
        val x = xOf(gripped.frame)
        drawRect(
            color = controlCap,
            topLeft = Offset(x - 1f, flagBandPx),
            size = Size(2f, viewportHeight - flagBandPx),
        )
    }

    // 9 · Flag caps — small full-rounded labeled caps at the top; marker identity is never
    // color-only. Each cap draws only while its marker is on-screen.
    val anchorCapWidth = anchorCap.size.width + 2 * capPadPx
    if (anchorX >= -anchorCapWidth && anchorX <= viewportWidth) {
        val capX = (anchorX + 2f).coerceIn(0f, (viewportWidth - anchorCapWidth).coerceAtLeast(0f))
        drawRoundRect(
            color = accentBrand,
            topLeft = Offset(capX, capTopPx),
            size = Size(anchorCapWidth, capHeightPx),
            cornerRadius = capCorner,
        )
        drawText(
            textLayoutResult = anchorCap,
            color = surfaceBase,
            topLeft = Offset(capX + capPadPx, capTopPx + (capHeightPx - anchorCap.size.height) / 2f),
        )
    }
    snapshot.mixOutPointFrame?.let { mixOutFrame ->
        val x = xOf(mixOutFrame)
        val capWidth = mixOutCap.size.width + 2 * capPadPx
        if (x >= 0f && x - capWidth <= viewportWidth) {
            // Right-aligned to its marker (the mockup's translateX(-100%) cap).
            val capX = (x - 2f - capWidth).coerceIn(0f, (viewportWidth - capWidth).coerceAtLeast(0f))
            drawRoundRect(
                color = warning,
                topLeft = Offset(capX, capTopPx),
                size = Size(capWidth, capHeightPx),
                cornerRadius = capCorner,
                style = Stroke(width = capStrokePx),
            )
            drawText(
                textLayoutResult = mixOutCap,
                color = warning,
                topLeft = Offset(capX + capPadPx, capTopPx + (capHeightPx - mixOutCap.size.height) / 2f),
            )
        }
    }
    cueMarker?.let { marker ->
        val cap = cueCap ?: return@let
        val x = xOf(marker.frame)
        val capWidth = cap.size.width + 2 * capPadPx
        // The anchor cap's established visibility gate — a marker just past the right edge can
        // never draw an orphaned, clamped cap.
        if (x >= -capWidth && x <= viewportWidth) {
            // Left-aligned to its marker (the anchor cap's idiom), `accent-active` filled.
            val capX = (x + 2f).coerceIn(0f, (viewportWidth - capWidth).coerceAtLeast(0f))
            drawRoundRect(
                color = accentActive,
                topLeft = Offset(capX, capTopPx),
                size = Size(capWidth, capHeightPx),
                cornerRadius = capCorner,
            )
            drawText(
                textLayoutResult = cap,
                color = surfaceBase,
                topLeft = Offset(capX + capPadPx, capTopPx + (capHeightPx - cap.size.height) / 2f),
            )
        }
    }
    cursor?.let { gripped ->
        val x = xOf(gripped.frame)
        val capWidth = cursorCap.size.width + 2 * capPadPx
        if (x >= -capWidth && x <= viewportWidth) {
            val capX = (x + 2f).coerceIn(0f, (viewportWidth - capWidth).coerceAtLeast(0f))
            drawRoundRect(
                color = controlCap,
                topLeft = Offset(capX, capTopPx),
                size = Size(capWidth, capHeightPx),
                cornerRadius = capCorner,
            )
            drawText(
                textLayoutResult = cursorCap,
                color = surfaceBase,
                topLeft = Offset(capX + capPadPx, capTopPx + (capHeightPx - cursorCap.size.height) / 2f),
            )
        }
    }
}

/**
 * Story 8.1: the position readout — `BAR n · m:ss.t` on the grid, `m:ss.t · before bar 1` in the
 * pre-anchor region (owner amendment 2026-11-11), or the no-cursor hint — in tabular `display`
 * numerals (the mockup's `.readout`). Never shifts width mid-scrub: every numeric part renders in
 * the tabular role.
 */
@Composable
private fun EditorReadout(cursor: EditorCursor?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("editor readout")
            // Review (UX-DR23): one merged TalkBack stop — the parts read as a single utterance,
            // never separate stops.
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(UiSpacing.S2),
        verticalAlignment = Alignment.Bottom,
    ) {
        if (cursor == null) {
            Text(
                text = "Tap the waveform to set the audition cursor.",
                color = UiColors.InkSecondary,
                style = UiType.Meta,
            )
        } else when (cursor) {
            is EditorCursor.OnGrid -> {
                Text(text = "BAR", color = UiColors.InkSecondary, style = EDITOR_READOUT_LABEL_STYLE)
                Text(
                    text = "${cursor.element.barNumber}",
                    color = UiColors.InkPrimary,
                    style = EDITOR_READOUT_STYLE,
                    maxLines = 1,
                    softWrap = false,
                )
                Text(text = "\u00B7", color = UiColors.InkSecondary, style = EDITOR_READOUT_LABEL_STYLE)
                Text(
                    text = EditorViewportMath.formatTime(cursor.frame),
                    color = UiColors.InkPrimary,
                    style = EDITOR_READOUT_STYLE,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            is EditorCursor.BeforeGrid -> {
                Text(
                    text = EditorViewportMath.formatTime(cursor.frame),
                    color = UiColors.InkPrimary,
                    style = EDITOR_READOUT_STYLE,
                    maxLines = 1,
                    softWrap = false,
                )
                Text(text = "\u00B7", color = UiColors.InkSecondary, style = EDITOR_READOUT_LABEL_STYLE)
                Text(text = "before bar 1", color = UiColors.InkSecondary, style = EDITOR_READOUT_LABEL_STYLE)
            }
        }
    }
}

/**
 * Story 8.3: the mockup's `.pbtn` pill — ≥48dp, full-rounded, [containerColor] idle with
 * [labelColor] text (SAVE wears `accent-brand` while edits are pending, UX-DR35); visibly
 * disabled per this file's established idiom (gated tap, reason in the TalkBack description).
 * Shared with App.kt's save-or-discard prompt and audition-confirm dialogs so the modal stack
 * reads as one control family.
 */
@Composable
internal fun EditorPillButton(
    label: String,
    contentDescription: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    labelColor: Color = UiColors.InkPrimary,
    containerColor: Color = UiColors.SurfaceRaised,
    modifier: Modifier = Modifier,
) {
    // The tap lambda must read the CURRENT callback: pointerInput restarts only on [enabled]
    // (a disabled pill never fires), while rememberUpdatedState keeps a same-enabled callback
    // change (e.g. AUDITION's cursor argument) live — the EditorEntryIconButton precedent's
    // stale-capture hazard, closed for the pill family.
    val currentOnClick by rememberUpdatedState(onClick)
    Surface(
        shape = UiShapes.Full,
        color = containerColor,
        modifier = modifier
            .heightIn(min = 48.dp)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                this.contentDescription = contentDescription
            }
            .pointerInput(enabled) {
                detectTapGestures(onTap = { if (enabled) currentOnClick() })
            },
    ) {
        Text(
            text = label,
            color = if (enabled) labelColor else UiColors.InkDisabled,
            style = EDITOR_PILL_BUTTON_STYLE,
            modifier = Modifier.padding(horizontal = UiSpacing.S4, vertical = UiSpacing.S2),
            maxLines = 2,
        )
    }
}

/** Story 8.3: one mockup sub-cluster — a 10px uppercase label over its control row (spacing.1 inside). */
@Composable
private fun EditorSubCluster(
    label: String,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(UiSpacing.S1)) {
        Text(
            text = label.uppercase(),
            color = UiColors.InkSecondary,
            style = EDITOR_CLUSTER_LABEL_STYLE,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(UiSpacing.S1),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

/**
 * Story 8.3 (UX-DR28/29/30, DESIGN.md band 4): the three select-then-act primitive sub-clusters —
 * bar index (selected bar line · SET AS BAR 1 · ±1 BAR), beat phase (±1/±½ BEAT), and interval
 * micro-stretch (− · `±N.N BPM` readout · +). Every button is ≥48dp; disabled buttons carry the
 * reason in their TalkBack description; every press routes through the callbacks (App applies
 * the pure [EditorEditState] transform — the overlay is a pure projection, AD-3).
 *
 * UX-DR28's select-then-act: the audition cursor doubles as the bar-line selection — tapping a
 * bar line grips it (the mockup's `BAR 27` selected indicator), and SET AS BAR 1 acts on it; a
 * beat-tick or pre-anchor cursor disables the button with microcopy (the I/O matrix row).
 */
@Composable
private fun EditorPrimitiveCluster(
    edit: EditorEditState,
    cursor: EditorCursor?,
    totalFrames: Long,
    onSetAnchorFromCursor: (EditorCursor?) -> Unit,
    onNudgeBars: (bars: Long) -> Unit,
    onRotateHalfBeats: (halfBeats: Int) -> Unit,
    onStretchInterval: (steps: Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val anchorSelection = editorAnchorSelection(cursor)
    // Enablement = the pure transform changes the state (the same math App applies on press —
    // one shared rule for the disabled visual and the refusal).
    val nudgeDownEnabled = edit.nudgeBars(-1L, totalFrames) != edit
    val nudgeUpEnabled = edit.nudgeBars(1L, totalFrames) != edit
    val rotateDownEnabled = edit.rotateHalfBeats(-2, totalFrames) != edit
    val rotateUpEnabled = edit.rotateHalfBeats(2, totalFrames) != edit
    val rotateHalfDownEnabled = edit.rotateHalfBeats(-1, totalFrames) != edit
    val rotateHalfUpEnabled = edit.rotateHalfBeats(1, totalFrames) != edit
    val stretchDownEnabled = edit.stretchInterval(-1L) != edit
    val stretchUpEnabled = edit.stretchInterval(1L) != edit
    Row(
        modifier = modifier
            .fillMaxWidth()
            // The mockup's 1136px sheet fits all three sub-clusters; an unfolded Fold7 phone
            // cannot at ≥48dp — the cluster scrolls horizontally rather than shrinking any
            // control below the accessibility floor (UX-DR23).
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(UiSpacing.S2),
        verticalAlignment = Alignment.Top,
    ) {
        EditorSubCluster(label = "Bar index") {
            if (anchorSelection != null) {
                // The mockup's selected-bar-line indicator (`sel-ind`): identity is never
                // color-only — the bar number is the state.
                Surface(
                    shape = UiShapes.Full,
                    color = UiColors.AccentBrand,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics(mergeDescendants = true) {
                            contentDescription = "Selected bar line, bar ${anchorSelection.barNumber}"
                        },
                ) {
                    Text(
                        text = "BAR ${anchorSelection.barNumber}",
                        color = UiColors.SurfaceBase,
                        style = EDITOR_PILL_BUTTON_STYLE,
                        modifier = Modifier.padding(horizontal = UiSpacing.S4, vertical = UiSpacing.S2),
                    )
                }
            }
            EditorPillButton(
                label = "SET AS BAR 1",
                contentDescription = if (anchorSelection != null) {
                    "Set selected bar line as bar 1"
                } else {
                    "Set selected bar line as bar 1, disabled, select a bar line first"
                },
                enabled = anchorSelection != null,
                onClick = { onSetAnchorFromCursor(cursor) },
            )
            EditorPillButton(
                label = "\u22121 BAR",
                contentDescription = if (nudgeDownEnabled) {
                    "Nudge anchor one bar earlier"
                } else {
                    "Nudge anchor one bar earlier, disabled, the anchor cannot move earlier"
                },
                enabled = nudgeDownEnabled,
                onClick = { onNudgeBars(-1L) },
            )
            EditorPillButton(
                label = "+1 BAR",
                contentDescription = if (nudgeUpEnabled) {
                    "Nudge anchor one bar later"
                } else {
                    "Nudge anchor one bar later, disabled, the anchor cannot move later"
                },
                enabled = nudgeUpEnabled,
                onClick = { onNudgeBars(1L) },
            )
        }
        EditorSubCluster(label = "Beat phase") {
            EditorPillButton(
                label = "\u22121 BEAT",
                contentDescription = if (rotateDownEnabled) {
                    "Rotate anchor one beat earlier"
                } else {
                    "Rotate anchor one beat earlier, disabled, the anchor cannot move earlier"
                },
                enabled = rotateDownEnabled,
                onClick = { onRotateHalfBeats(-2) },
            )
            EditorPillButton(
                label = "+1 BEAT",
                contentDescription = if (rotateUpEnabled) {
                    "Rotate anchor one beat later"
                } else {
                    "Rotate anchor one beat later, disabled, the anchor cannot move later"
                },
                enabled = rotateUpEnabled,
                onClick = { onRotateHalfBeats(2) },
            )
            EditorPillButton(
                label = "\u2212\u00BD BEAT",
                contentDescription = if (rotateHalfDownEnabled) {
                    "Rotate anchor half a beat earlier"
                } else {
                    "Rotate anchor half a beat earlier, disabled, the anchor cannot move earlier"
                },
                enabled = rotateHalfDownEnabled,
                onClick = { onRotateHalfBeats(-1) },
            )
            EditorPillButton(
                label = "+\u00BD BEAT",
                contentDescription = if (rotateHalfUpEnabled) {
                    "Rotate anchor half a beat later"
                } else {
                    "Rotate anchor half a beat later, disabled, the anchor cannot move later"
                },
                enabled = rotateHalfUpEnabled,
                onClick = { onRotateHalfBeats(1) },
            )
        }
        EditorSubCluster(label = "Interval") {
            EditorPillButton(
                label = "\u2212",
                contentDescription = if (stretchDownEnabled) {
                    "Stretch interval one step down"
                } else {
                    "Stretch interval one step down, disabled, interval at the two percent stretch bound"
                },
                enabled = stretchDownEnabled,
                onClick = { onStretchInterval(-1L) },
                modifier = Modifier.widthIn(min = 48.dp),
            )
            // The BPM-delta readout in `display` numerals (UX-DR30; the digits' tabular role).
            Text(
                text = edit.bpmDeltaReadout(),
                color = UiColors.InkPrimary,
                style = EDITOR_INTERVAL_READOUT_STYLE,
                modifier = Modifier
                    .widthIn(min = 86.dp)
                    .semantics(mergeDescendants = true) {
                        contentDescription = "Interval delta, ${edit.bpmDeltaReadout()}"
                    },
                textAlign = TextAlign.Center,
                maxLines = 1,
                softWrap = false,
            )
            EditorPillButton(
                label = "+",
                contentDescription = if (stretchUpEnabled) {
                    "Stretch interval one step up"
                } else {
                    "Stretch interval one step up, disabled, interval at the two percent stretch bound"
                },
                enabled = stretchUpEnabled,
                onClick = { onStretchInterval(1L) },
                modifier = Modifier.widthIn(min = 48.dp),
            )
        }
    }
}

/**
 * Story 8.5 (OGC FR-7, UX-DR32, DESIGN.md band 5's cue half): SET CUE / CLEAR CUE on the
 * [EditorPillButton] idiom, LEADING the strip per the mockup. SET CUE acts at the audition
 * cursor (disabled without one — the AUDITION row's no-cursor state; a pre-anchor cursor press
 * is App's refusal with its microcopy). CLEAR CUE is enabled while a cue exists in the editor
 * (pending or saved) and disabled — state in its aria — when none does. Both are previews:
 * nothing persists until SAVE routes the edit through 8.2's guarded writes.
 */
@Composable
private fun EditorCueControls(
    edit: EditorEditState,
    cursor: EditorCursor?,
    span: EditorGridSpan,
    onSetCue: () -> Unit,
    onClearCue: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // The aria's state reading derives from the LIVE candidate lattice (the same rule the canvas
    // flag applies — the reading follows the grid; the exact frame never moves).
    val cueReading = edit.effectiveCueFrame
        ?.let { editorCueMarker(it, span) }
        ?.let { if (it.barNumber != null) "cue set at bar ${it.barNumber}" else "cue set before bar 1" }
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(UiSpacing.S1),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        EditorPillButton(
            label = "SET CUE",
            contentDescription = if (cursor != null) {
                "Set cue at the audition cursor"
            } else {
                "Set cue at the audition cursor, disabled, no audition cursor yet"
            },
            enabled = cursor != null,
            onClick = onSetCue,
        )
        EditorPillButton(
            label = "CLEAR CUE",
            contentDescription = if (cueReading != null) {
                "Clear cue, $cueReading"
            } else {
                "Clear cue, disabled, no cue set"
            },
            enabled = cueReading != null,
            onClick = onClearCue,
        )
    }
}

/**
 * Story 8.4 (UX-DR31 `suggest-strip`, DESIGN.md band 5): the persisted candidate chips. The chips are
 * the groove scan's already-computed mass-qualified bars plus the steady-start line (mass-descending,
 * steady-start last — the model's order), read from the snapshot's decoded document: the editor never
 * runs analysis to fill this strip (OGC FR-6/AD-8).
 *
 * A chip tap SELECTS it (`accent-brand`, UX tokens `suggest-chip`) and auditions that exact frame
 * through the existing audition path; APPLY turns the selection into an ordinary anchor-only
 * calibration inside the dirty/edit flow (nothing is written until SAVE — "Suggest proposes, the
 * owner disposes"). With no document (legacy, stale, corrupt or nothing qualified) the strip shows
 * the approved microcopy and every other editor feature is untouched — free placement still works.
 */
@Composable
private fun EditorSuggestStrip(
    suggestions: List<EditorSuggestion>,
    span: EditorGridSpan,
    selected: EditorSuggestion?,
    onSelect: (EditorSuggestion) -> Unit,
    onApply: (EditorSuggestion) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("editor suggest strip"),
        verticalArrangement = Arrangement.spacedBy(UiSpacing.S1),
    ) {
        Text(
            text = "SUGGEST",
            color = UiColors.InkSecondary,
            style = EDITOR_CLUSTER_LABEL_STYLE,
        )
        if (suggestions.isEmpty()) {
            // NO-DOC / STALE land here: one approved line, no placeholder chips, and no analysis
            // triggered to fill it. (A CAPTURE-EMPTY capture still offers its steady-start chip
            // alone — the owner's 2026-11-13 ruling.) APPLY stays rendered, disabled — the I/O
            // matrix's "APPLY is disabled while the strip is disabled" (never hidden).
            Text(
                text = EDITOR_SUGGEST_EMPTY_COPY,
                // Review loop 2 (BH2-2): this line is guidance the owner acts on (the escape hatch
                // from a disabled strip), so it reads at the band-6 status line's InkSecondary
                // (~5.9:1) — not InkDisabled (~2.3:1, reserved for disabled control labels).
                color = UiColors.InkSecondary,
                style = EDITOR_MICRO_LINE_STYLE,
                maxLines = 2,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(UiSpacing.S2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                // The chips scroll horizontally rather than shrinking below the accessibility
                // floor (the primitive cluster's precedent) — APPLY stays pinned to the right.
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(UiSpacing.S1),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                suggestions.forEach { suggestion ->
                    EditorSuggestChip(
                        label = editorSuggestionLabel(suggestion, span),
                        description = editorSuggestionDescription(
                            suggestion = suggestion,
                            span = span,
                            selected = suggestion == selected,
                        ),
                        selected = suggestion == selected,
                        onClick = { onSelect(suggestion) },
                    )
                }
            }
            EditorPillButton(
                label = "APPLY",
                contentDescription = if (selected != null) {
                    "Apply the selected suggestion as bar 1"
                } else {
                    "Apply the selected suggestion as bar 1, disabled, select a suggestion first"
                },
                enabled = selected != null,
                onClick = { selected?.let(onApply) },
            )
        }
    }
}

/**
 * Story 8.4 (UX-DR31, the `suggest-chip` token group): one ≥48dp, `sm`-rounded chip — `surface-raised`
 * idle, `accent-brand` with `surface-base` text when selected (the editor's selected-indicator idiom,
 * legible on the accent). TalkBack gets the role and the full spoken reading, selection included.
 */
@Composable
private fun EditorSuggestChip(
    label: String,
    description: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val currentOnClick by rememberUpdatedState(onClick)
    Surface(
        shape = UiShapes.Sm,
        color = if (selected) UiColors.AccentBrand else UiColors.SurfaceRaised,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = description
            }
            .pointerInput(Unit) {
                detectTapGestures(onTap = { currentOnClick() })
            },
    ) {
        Text(
            text = label,
            color = if (selected) UiColors.SurfaceBase else UiColors.InkPrimary,
            style = EDITOR_PILL_BUTTON_STYLE,
            modifier = Modifier.padding(horizontal = UiSpacing.S3, vertical = UiSpacing.S2),
            maxLines = 1,
            softWrap = false,
        )
    }
}

/**
 * Story 8.3 (UX-DR33/DR35, DESIGN.md band 6): the audition + save/revert row — AUDITION (fresh
 * deck load from the audition cursor; disabled with its microcopy while there is no cursor yet or
 * the track anchors an armed/in-flight mix cycle), the status micro line (the most recent action's
 * booth-voice line, else the audition-disabled reason, else empty), and SAVE/REVERT (enabled only
 * with unsaved edits; SAVE wears `accent-brand` while edits are pending per UX-DR35).
 */
@Composable
private fun EditorAuditionSaveRow(
    edit: EditorEditState,
    cursor: EditorCursor?,
    auditionBlocked: Boolean,
    statusLine: String?,
    onSave: () -> Unit,
    onRevert: () -> Unit,
    onAudition: (EditorCursor?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val auditionEnabled = cursor != null && !auditionBlocked
    val auditionDescription = when {
        auditionBlocked -> "Audition, disabled, track mid-transition"
        cursor == null -> "Audition, disabled, no audition cursor yet"
        else -> "Audition, plays the track from the audition cursor"
    }
    val microLine = statusLine
        ?: if (!auditionEnabled) {
            if (auditionBlocked) "Track is mid-transition — audition unavailable." else "No audition cursor yet."
        } else {
            ""
        }
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(UiSpacing.S2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        EditorPillButton(
            label = "AUDITION",
            contentDescription = auditionDescription,
            enabled = auditionEnabled,
            onClick = { onAudition(cursor) },
        )
        Text(
            text = microLine,
            color = UiColors.InkSecondary,
            style = EDITOR_MICRO_LINE_STYLE,
            modifier = Modifier.weight(1f),
            maxLines = 2,
        )
        EditorPillButton(
            label = "SAVE",
            contentDescription = if (edit.hasUnsavedEdits) {
                "Save calibration and cue, edits pending"
            } else {
                "Save calibration and cue, disabled, no unsaved edits"
            },
            enabled = edit.hasUnsavedEdits,
            labelColor = UiColors.SurfaceBase,
            // UX-DR35: SAVE wears `accent-brand` while edits are pending.
            containerColor = UiColors.AccentBrand,
            onClick = onSave,
        )
        EditorPillButton(
            label = "REVERT",
            contentDescription = if (edit.hasUnsavedEdits) {
                "Revert to last saved state"
            } else {
                "Revert to last saved state, disabled, no unsaved edits"
            },
            enabled = edit.hasUnsavedEdits,
            labelColor = UiColors.InkSecondary,
            onClick = onRevert,
        )
    }
}

/**
 * Story 8.3 (OGC FR-2): the entry icon's token assignment, extracted pure so the owner decision
 * (2026-11-11 — the disabled entry brightens: a hairline outline with the glyph in `control-tick`
 * so the entry reads on the dark strip while staying visibly disabled) is assertable without
 * pixel access. The enabled state is unchanged (transparent cap — the waveform under the deck
 * strip's trailing 48dp stays visible — hairline outline, `ink-primary` glyph).
 */
internal data class EditorEntryColors(
    val glyph: Color,
    val accent: Color,
    val cap: Color,
    val border: Color,
)

internal fun editorEntryColors(
    enabled: Boolean,
    inkPrimary: Color,
    accentBrand: Color,
    controlTick: Color,
    controlTrack: Color,
    borderHairline: Color,
): EditorEntryColors =
    if (enabled) {
        EditorEntryColors(glyph = inkPrimary, accent = accentBrand, cap = Color.Transparent, border = borderHairline)
    } else {
        // Owner decision 2026-11-11: the disabled glyph lifts from `ink-disabled` to
        // `control-tick` — visibly disabled, but readable on the dark strip.
        EditorEntryColors(glyph = controlTick, accent = controlTick, cap = controlTrack, border = borderHairline)
    }

/**
 * Story 8.1 (UX-DR26/OGC FR-2): the 48dp edit-grid icon button BOTH editor entries share — the
 * deck waveform strip's end and the library row's trailing slot. Visible-but-disabled while
 * incomplete (this file's established idiom): the ink drops per [editorEntryColors]' owner
 * decision, the cap to `ControlTrack`, taps are ignored, and [contentDescription] carries the
 * reason (UX-DR23 role + state). Flat tonal layering; never the automation glow (the editor
 * never wears it).
 */
@Composable
internal fun EditorEntryIconButton(
    contentDescription: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = editorEntryColors(
        enabled = enabled,
        inkPrimary = UiColors.InkPrimary,
        accentBrand = UiColors.AccentBrand,
        controlTick = UiColors.ControlTick,
        controlTrack = UiColors.ControlTrack,
        borderHairline = UiColors.BorderHairline,
    )
    Box(
        modifier = modifier
            .size(48.dp)
            // Review: no opaque fill while ENABLED — the strip's trailing 48dp (including the
            // mix-end marker) stays visible under the entry; the hairline border + glyph carry
            // the affordance. Disabled keeps the ControlTrack cap (the established idiom).
            .background(colors.cap, UiShapes.Sm)
            .border(BorderStroke(1.dp, colors.border), UiShapes.Sm)
            .semantics {
                role = Role.Button
                this.contentDescription = contentDescription
            }
            .pointerInput(enabled) {
                detectTapGestures(onTap = { if (enabled) onClick() })
            }
            .drawBehind { drawEditorGridGlyph(colors.glyph, colors.accent) },
    )
}

/** Story 8.1: the entry glyph — a bar-line comb with the middle line in the anchor accent. */
private fun DrawScope.drawEditorGridGlyph(color: Color, accent: Color) {
    val inset = 14.dp.toPx()
    val lineWidth = 2f
    val height = size.height - inset * 2f
    val width = size.width - inset * 2f
    for (step in 0..4) {
        val x = inset + width * (step / 4f)
        drawRect(
            color = if (step == 2) accent else color,
            topLeft = Offset(x - lineWidth / 2f, inset),
            size = Size(lineWidth, height),
        )
    }
}
