package com.ocbpautomixer.app.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.Surface
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
 * UX-DR26/EXPERIENCE Foundation) and renders ONE track's committed documents over its waveform,
 * layered bottom→top per the approved mockup: phrase blocks → waveform body → beat ticks → bar
 * lines → ghost dashed lattice → snap highlight → marker lines (anchor `accent-brand`; Mix-Out
 * `warning`, bordered never filled) → audition cursor → flag caps.
 *
 * Read-only over the committed sidecar docs: it never writes sidecar/decks/tags and never
 * triggers analysis (AD-8); the [EditorSnapshot] is fetched once at open and never re-rendered
 * on deck state changes. Stories 8.2–8.5 add storage/primitives/cue/audition inside this
 * scaffold — the sheet's Column deliberately leaves their rows room without rendering them.
 *
 * Layout per the mockup + increment DESIGN.md: header (title · owner badge · ghost toggle ·
 * CLOSE) → the dominant canvas → the position readout; full-bleed on the unfolded phone, large
 * centered sheet on the windowed desktop. The [MixerViewStateSelectable] platform seam is the
 * only honest desktop/Android discriminator — the desktop window is sized to the Fold7 AVD's
 * unfolded proportions (852dp), so a width breakpoint cannot separate the two targets.
 */
@Composable
internal fun EditorOverlay(
    snapshot: EditorSnapshot,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Ghost comparison layer (UX-DR27's approved assumption): off until toggled. In 8.1 the
    // effective grid IS the committed grid, so the dashed ghost lattice coincides with the
    // drawn one; Story 8.2 owns owner docs and the meaningful divergence.
    var ghostOn by remember(snapshot) { mutableStateOf(false) }
    // The tap-placed audition cursor — right of the anchor it is a snapped lattice element; in
    // the pre-anchor region (the off-grid intro) it holds the exact tapped frame (owner
    // amendment 2026-11-11).
    var cursor by remember(snapshot) { mutableStateOf<EditorCursor?>(null) }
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
                        ghostOn = ghostOn,
                        onGhostToggled = { ghostOn = it },
                        onClose = onClose,
                    )
                    EditorCanvas(
                        snapshot = snapshot,
                        ghostOn = ghostOn,
                        cursor = cursor,
                        onCursorPlaced = { cursor = it },
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                    EditorReadout(cursor = cursor)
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
        OwnerBadge(dirty = false)
        GhostToggle(checked = ghostOn, onCheckedChange = onGhostToggled)
        CloseButton(onClick = onClose)
    }
}

/**
 * UX-DR34 `owner-badge`: the header state chip. Story 8.1 always renders ENGINE (owner docs are
 * impossible before Story 8.2) and [dirty] is always false — the bordered-ring dot is styled per
 * the token spec (`warning` bordered ring, never a fill) but can never become visible in this
 * story; Story 8.2 owns flipping both. The badge is display-only (not a touch control), so it
 * keeps the mockup's compact 28px-scale footprint while its state is still announced to TalkBack.
 */
@Composable
private fun OwnerBadge(dirty: Boolean) {
    Surface(
        color = UiColors.SurfaceRaised,
        shape = UiShapes.Sm,
        // Review (UX-DR23): merged so badge + text read as one TalkBack utterance.
        modifier = Modifier.semantics(mergeDescendants = true) {
            contentDescription = "Grid provenance, engine grid"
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
            Text(text = "ENGINE", color = UiColors.InkPrimary, style = EDITOR_BADGE_STYLE)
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
 * render, no placeholders for absent docs; the anchor marker is always present (the committed
 * grid is an opening precondition).
 */
@Composable
private fun EditorCanvas(
    snapshot: EditorSnapshot,
    ghostOn: Boolean,
    cursor: EditorCursor?,
    onCursorPlaced: (EditorCursor?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val span = snapshot.grid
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
    val phraseLabelLayouts = remember(textMeasurer, density, snapshot) {
        snapshot.phraseBlocks.associate { it.label to textMeasurer.measure(it.label.uppercase(), EDITOR_PHRASE_LABEL_STYLE) }
    }
    // Mix-out bar number for the canvas semantics (marker identity is never color-only).
    val mixOutBar = snapshot.mixOutPointFrame?.let { EditorViewportMath.barNumberAt(it, span) }
    val canvasDescription = buildString {
        append("Editor waveform canvas")
        if (snapshot.phraseBlocks.isNotEmpty()) append(", ${snapshot.phraseBlocks.size} phrase blocks")
        append(". Bar 1 anchor marker")
        if (mixOutBar != null) append(", mix-out ceiling marker at bar $mixOutBar")
        cursor?.let {
            append(", audition cursor at ")
            append(EditorViewportMath.readout(it))
        }
        if (ghostOn) append(", engine grid ghost shown")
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
                    ghostOn = ghostOn,
                    cursor = cursor,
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
 * own named section.
 */
private fun DrawScope.drawEditorCanvasLayers(
    snapshot: EditorSnapshot,
    ghostOn: Boolean,
    cursor: EditorCursor?,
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
    val span = snapshot.grid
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
    snapshot.phraseBlocks.forEachIndexed { blockIndex, block ->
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
    // assumption). In 8.1 the committed lattice coincides with the Effective Grid; Story 8.2's
    // owner docs are what make the comparison meaningful.
    if (ghostOn && drawLimit >= firstIndex) {
        val pathEffect = PathEffect.dashPathEffect(
            floatArrayOf(EDITOR_GHOST_DASH.toPx(), EDITOR_GHOST_GAP.toPx()),
        )
        var barIndex = ((firstIndex + EDITOR_BEATS_PER_BAR - 1) / EDITOR_BEATS_PER_BAR) * EDITOR_BEATS_PER_BAR
        while (barIndex <= drawLimit) {
            val x = xOf(span.anchorFrame + barIndex * span.intervalFrames)
            drawLine(
                color = controlTick,
                start = Offset(x, 0f),
                end = Offset(x, viewportHeight),
                strokeWidth = 1.5f,
                pathEffect = pathEffect,
            )
            barIndex += EDITOR_BEATS_PER_BAR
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
 * Story 8.1 (UX-DR26/OGC FR-2): the 48dp edit-grid icon button BOTH editor entries share — the
 * deck waveform strip's end and the library row's trailing slot. Visible-but-disabled while
 * incomplete (this file's established idiom): the ink drops to `InkDisabled`, the cap to
 * `ControlTrack`, taps are ignored, and [contentDescription] carries the reason (UX-DR23 role +
 * state). Flat tonal layering; never the automation glow (the editor never wears it).
 */
@Composable
internal fun EditorEntryIconButton(
    contentDescription: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val glyphColor = if (enabled) UiColors.InkPrimary else UiColors.InkDisabled
    val accentColor = if (enabled) UiColors.AccentBrand else UiColors.InkDisabled
    Box(
        modifier = modifier
            .size(48.dp)
            // Review: no opaque fill while ENABLED — the strip's trailing 48dp (including the
            // mix-end marker) stays visible under the entry; the hairline border + glyph carry
            // the affordance. Disabled keeps the ControlTrack cap (the established idiom).
            .background(if (enabled) Color.Transparent else UiColors.ControlTrack, UiShapes.Sm)
            .border(BorderStroke(1.dp, UiColors.BorderHairline), UiShapes.Sm)
            .semantics {
                role = Role.Button
                this.contentDescription = contentDescription
            }
            .pointerInput(enabled) {
                detectTapGestures(onTap = { if (enabled) onClick() })
            }
            .drawBehind { drawEditorGridGlyph(glyphColor, accentColor) },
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
