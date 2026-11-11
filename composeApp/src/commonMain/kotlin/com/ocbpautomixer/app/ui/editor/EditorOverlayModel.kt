package com.ocbpautomixer.app.ui.editor

import androidx.compose.runtime.Immutable
import com.ocbpautomixer.app.MixerViewState
import com.ocbpautomixer.core.analysis.AnalysisResult
import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.analysis.OutroAnatomyDoc
import com.ocbpautomixer.core.analysis.PhraseMapDoc
import kotlin.math.roundToLong

/**
 * Story 8.1 (Epic 8, OGC FR-1/FR-2): the Editor Overlay's pure model layer — the frame span the
 * canvas maps, the grid-lattice snap targets, the viewport math (zoom/pan/fraction mapping), the
 * `BAR n · m:ss.t` readout, and the one-shot [EditorSnapshot] the overlay renders. Everything
 * here is pure and deterministic so it is unit-testable from `composeApp`'s desktop test source
 * set without a Compose harness (the [WaveformMixMarkersTest] helper pattern) and identical on
 * Android and Windows (NFR-1).
 *
 * Coordinates are **source-file frames at the 48 kHz anchor** (AD-28) — the same space the
 * committed grid columns and the derived docs already use; this file re-uses the committed
 * values verbatim and never re-derives a conversion.
 */

/** The engine's 4/4 discipline — a bar is four beats of the committed grid. */
internal const val EDITOR_BEATS_PER_BAR = 4L

/** Every editor position is a source-file frame at the 48 kHz output anchor. */
internal const val EDITOR_FRAMES_PER_SECOND = 48_000L

/**
 * Story 8.1: the frame span the editor canvas maps — the track's committed grid (anchor + beat
 * interval, the Effective Grid while no owner calibration exists — owner docs are impossible
 * before Story 8.2) over the VERIFIED decoded length ([AnalysisResult.decodedTotalFrames], the
 * canvas extent per the Code Map).
 */
@Immutable
data class EditorGridSpan(
    val anchorFrame: Long,
    val intervalFrames: Long,
    val totalFrames: Long,
) {
    /** Bar length in frames — [EDITOR_BEATS_PER_BAR] beats per bar. */
    val barFrames: Long get() = intervalFrames * EDITOR_BEATS_PER_BAR
}

/**
 * Story 8.1: one snap target on the grid lattice — a beat tick or a bar line. [beatIndex] counts
 * beats from the anchor (0 = bar 1's first beat), so an element's identity derives from the
 * lattice itself and is never color-only, and the readout derives directly from it.
 */
@Immutable
data class EditorGridElement(
    val beatIndex: Long,
    val frame: Long,
) {
    /** True when this element is a bar line (every [EDITOR_BEATS_PER_BAR]-th beat from the anchor). */
    val isBarLine: Boolean get() = beatIndex % EDITOR_BEATS_PER_BAR == 0L

    /** The 1-based bar this element sits in; bar 1 is the anchor's own bar. */
    val barNumber: Long get() = beatIndex / EDITOR_BEATS_PER_BAR + 1
}

/**
 * Story 8.1 (owner amendment 2026-11-11): where the audition cursor sits. Right of the anchor it
 * is a lattice element (the readout names the bar); a tap in the PRE-ANCHOR region — the off-grid
 * intro this editor exists to calibrate — holds the exact tapped frame instead: no bar exists
 * there to snap to, so the position is raw (never snapped) and the readout says "before bar 1".
 */
@Immutable
sealed interface EditorCursor {
    val frame: Long

    /** On the Effective Grid's lattice — a bar line or beat tick. */
    @Immutable
    data class OnGrid(val element: EditorGridElement) : EditorCursor {
        override val frame: Long get() = element.frame
    }

    /** Before the anchor: the exact tapped frame, clamped into `[0, anchor)`. */
    @Immutable
    data class BeforeGrid(override val frame: Long) : EditorCursor
}

/** Story 8.1: one phrase-map block drawn behind the waveform. Frames at the 48 kHz anchor. */
@Immutable
data class EditorPhraseBlock(
    val startFrame: Long,
    val endFrame: Long,
    val label: String,
)

/**
 * Story 8.1: the one-shot, track-keyed snapshot the Editor Overlay renders. Plain data, fetched
 * ONCE at open off the UI thread (App.kt's fail-closed fetch pattern) — the overlay is keyed to
 * the track it opened for and never re-renders on deck state changes (I/O matrix: no live-follow
 * of the underlying decks; deck transitions neither repaint nor close it).
 */
@Immutable
data class EditorSnapshot(
    val trackId: Long,
    val title: String,
    val waveform: List<Float>,
    val grid: EditorGridSpan,
    val phraseBlocks: List<EditorPhraseBlock>,
    val mixOutPointFrame: Long?,
)

/**
 * Story 8.1: builds the overlay snapshot from a committed analysis row — presence-gated and
 * fail-closed. `null` means the row cannot render an editor (absent waveform, absent committed
 * grid, absent verified decoded length, or a degenerate grid): the caller must not open the
 * overlay and must never trigger analysis to fill the gap (AD-8 — the entries gate on presence
 * instead). Derived docs decode fail-closed (a corrupt BLOB renders as an absent layer, never a
 * crash), presence-gated on the decoded types — never the raw BLOBs.
 */
fun buildEditorSnapshot(trackId: Long, title: String, analysis: AnalysisResult): EditorSnapshot? {
    val waveform = analysis.waveformOverview?.takeIf { it.isNotEmpty() } ?: return null
    val grid = analysis.beatGrid ?: return null
    val totalFrames = analysis.decodedTotalFrames ?: return null
    if (totalFrames <= 0L || grid.intervalFrames <= 0L || grid.startFrame < 0L || grid.startFrame >= totalFrames) {
        return null
    }
    val span = EditorGridSpan(
        anchorFrame = grid.startFrame,
        intervalFrames = grid.intervalFrames,
        totalFrames = totalFrames,
    )
    return EditorSnapshot(
        trackId = trackId,
        title = title,
        waveform = waveform,
        grid = span,
        phraseBlocks = editorPhraseBlocks(analysis.phraseMapDoc, grid, totalFrames),
        mixOutPointFrame = OutroAnatomyDoc.decode(analysis.outroAnatomyDoc)
            ?.mixOutPointFrame
            // Review gate (aligned with barNumberAt): a Mix-Out AT the end is never drawn, so it
            // must never be accepted either — a drawn marker is always a named one.
            ?.takeIf { it in 0 until totalFrames },
    )
}

/**
 * The phrase map decoded against the committed grid (a map inconsistent with the grid the engine
 * actually schedules on is not drawn) and clamped into the canvas extent; blocks are the doc's
 * own validated spans at its own grid geometry.
 */
private fun editorPhraseBlocks(bytes: List<Byte>?, grid: BeatGrid, totalFrames: Long): List<EditorPhraseBlock> {
    val doc = PhraseMapDoc.decode(bytes, grid) ?: return emptyList()
    val barFrames = (doc.gridIntervalFrames ?: grid.intervalFrames) * EDITOR_BEATS_PER_BAR
    if (barFrames <= 0L) return emptyList()
    return doc.boundaries.mapNotNull { boundary ->
        val end = boundary.startFrame + boundary.barCount * barFrames
        if (boundary.startFrame >= totalFrames || end <= 0L) return@mapNotNull null
        EditorPhraseBlock(
            startFrame = boundary.startFrame.coerceAtLeast(0L),
            endFrame = end.coerceAtMost(totalFrames),
            label = editorPhraseLabel(boundary.label),
        )
    }
}

private fun editorPhraseLabel(label: PhraseMapDoc.PhraseLabel): String = when (label) {
    PhraseMapDoc.PhraseLabel.INTRO -> "Intro"
    PhraseMapDoc.PhraseLabel.UP -> "Up"
    PhraseMapDoc.PhraseLabel.DOWN -> "Down"
    PhraseMapDoc.PhraseLabel.DROP -> "Drop"
    PhraseMapDoc.PhraseLabel.OUTRO -> "Outro"
}

/**
 * Story 8.1: the pure viewport math behind the Editor Overlay's waveform canvas — zoom bounds,
 * pan clamping, the frame↔pixel mapping over the snapshot's frame span, snap-to-nearest-grid-
 * element, and the `BAR n · m:ss.t` readout.
 */
object EditorViewportMath {

    /**
     * Zoom bounds in px-per-bar. "Placeholder-reasonable, not precision-critical" constants in
     * the [com.ocbpautomixer.app]'s SPEED_BUMP_DELTA class: the floor keeps a full track legible
     * at maximum zoom-out (beats never closer than ~1px apart at a bar's beat spacing), the
     * ceiling keeps a single bar from overflowing a phone's unfolded width.
     */
    const val MIN_PX_PER_BAR = 6f
    const val MAX_PX_PER_BAR = 320f

    /** Opening zoom — an 80-bar track spans ~2 screens at the desktop window's width. */
    const val DEFAULT_PX_PER_BAR = 24f

    /** Wheel/notch zoom steps (pinch zoom is a continuous gesture ratio, not a step). */
    const val ZOOM_STEP_IN = 1.5f
    const val ZOOM_STEP_OUT = 1f / ZOOM_STEP_IN

    /**
     * Defensive per-frame tick bound ([MAX_GRID_TICKS]' spirit in DeckColumn.kt): a hostile or
     * degenerate grid can never balloon the canvas's per-frame tick work.
     */
    internal const val MAX_CANVAS_TICKS = 4096

    /** Zoom clamped into the defined px-per-bar bounds. */
    fun clampPxPerBar(pxPerBar: Float): Float = pxPerBar.coerceIn(MIN_PX_PER_BAR, MAX_PX_PER_BAR)

    /** Zoomed px-per-bar after a multiplicative step or pinch ratio, clamped to the bounds. */
    fun zoomedPxPerBar(pxPerBar: Float, factor: Float): Float =
        if (!(factor > 0f)) clampPxPerBar(pxPerBar) else clampPxPerBar(pxPerBar * factor)

    /** Total content width for [span] at [pxPerBar]; `0f` for a degenerate span/zoom. */
    fun contentWidthPx(span: EditorGridSpan, pxPerBar: Float): Float {
        if (span.intervalFrames <= 0L || span.totalFrames <= 0L || !(pxPerBar > 0f)) return 0f
        return (span.totalFrames.toFloat() / span.barFrames) * pxPerBar
    }

    /**
     * Pan clamps so the viewport can never leave the content (or invert on a track narrower than
     * the viewport). A non-finite pan clamps to the nearest edge rather than poisoning layout.
     */
    fun clampPan(panPx: Float, contentWidthPx: Float, viewportWidthPx: Float): Float {
        if (!(viewportWidthPx > 0f)) return 0f
        val maxPan = (contentWidthPx - viewportWidthPx).coerceAtLeast(0f)
        return if (panPx.isFinite()) panPx.coerceIn(0f, maxPan) else 0f
    }

    /**
     * Pan after a zoom that keeps the content point under [focusPx] (a viewport x) visually
     * fixed — the standard zoom-about-a-point mapping, then clamped (a clamp that engages wins:
     * the viewport never leaves the content).
     */
    fun panAfterZoom(
        panPx: Float,
        oldPxPerBar: Float,
        newPxPerBar: Float,
        viewportWidthPx: Float,
        focusPx: Float,
        span: EditorGridSpan,
    ): Float {
        if (!(oldPxPerBar > 0f) || !(newPxPerBar > 0f)) {
            return clampPan(panPx, contentWidthPx(span, newPxPerBar), viewportWidthPx)
        }
        val ratio = newPxPerBar / oldPxPerBar
        return clampPan((panPx + focusPx) * ratio - focusPx, contentWidthPx(span, newPxPerBar), viewportWidthPx)
    }

    /** The frame's fraction of the snapshot's total span — the mapping the waveform bins share. */
    fun frameToFraction(frame: Long, span: EditorGridSpan): Float =
        if (span.totalFrames <= 0L) 0f else (frame.toFloat() / span.totalFrames).coerceIn(0f, 1f)

    /** Content-space x for a frame at [pxPerBar] (subtract the pan for the viewport x). */
    fun frameToPx(frame: Long, span: EditorGridSpan, pxPerBar: Float): Float =
        frameToFraction(frame, span) * contentWidthPx(span, pxPerBar)

    /** Inverse of [frameToPx]: the frame under a content-space x, clamped into the span. */
    fun pxToFrame(px: Float, span: EditorGridSpan, pxPerBar: Float): Long {
        if (span.intervalFrames <= 0L || span.totalFrames <= 0L || !(pxPerBar > 0f)) return 0L
        // Double precision: a large px * barFrames product overflows Float's mantissa before the
        // round (the same reason scrubPositionFrames computes in Double).
        return (px.toDouble() * span.barFrames / pxPerBar).roundToLong().coerceIn(0L, span.totalFrames)
    }

    /**
     * The nearest grid element (bar line or beat tick) to [frame] — always an element of the
     * anchor's own lattice, never a fabricated position before the anchor or past the last
     * audible tick. `null` when the span carries no usable grid: a tap with no docs is ignored.
     */
    fun snapToGridElement(frame: Long, span: EditorGridSpan): EditorGridElement? {
        if (span.intervalFrames <= 0L || span.totalFrames <= 0L) return null
        if (span.anchorFrame < 0L || span.anchorFrame >= span.totalFrames) return null
        val lastBeatIndex = (span.totalFrames - span.anchorFrame - 1) / span.intervalFrames
        if (lastBeatIndex < 0L) return null
        val index = kotlin.math.round((frame - span.anchorFrame).toDouble() / span.intervalFrames)
            .toLong()
            .coerceIn(0L, lastBeatIndex)
        return EditorGridElement(beatIndex = index, frame = span.anchorFrame + index * span.intervalFrames)
    }

    /**
     * Story 8.1 (owner amendment 2026-11-11): the cursor a canvas tap produces. Right of the
     * anchor it snaps to the nearest grid element (unchanged); LEFT of the anchor — the off-grid
     * intro region — it holds the tapped frame clamped into `[0, anchor)`, exact and unsnapped,
     * because no bar exists there to snap to. `null` when the span carries no usable grid: a tap
     * with no docs is ignored.
     */
    fun cursorAtTap(frame: Long, span: EditorGridSpan): EditorCursor? {
        if (span.intervalFrames <= 0L || span.totalFrames <= 0L) return null
        if (span.anchorFrame < 0L || span.anchorFrame >= span.totalFrames) return null
        return if (frame < span.anchorFrame) {
            EditorCursor.BeforeGrid(frame.coerceIn(0L, span.anchorFrame))
        } else {
            snapToGridElement(frame, span)?.let { EditorCursor.OnGrid(it) }
        }
    }

    /**
     * The 1-based bar number a frame falls in (bar 1 = the anchor's bar), or `null` before the
     * anchor / outside the span — the canvas semantics use this to name the mix-out marker's bar.
     */
    fun barNumberAt(frame: Long, span: EditorGridSpan): Long? {
        if (span.intervalFrames <= 0L || span.totalFrames <= 0L) return null
        if (frame < span.anchorFrame || frame >= span.totalFrames) return null
        return (frame - span.anchorFrame) / span.barFrames + 1
    }

    /** The `BAR n · m:ss.t` readout for a cursor element (the tabular digits are the caller's role). */
    fun readout(element: EditorGridElement): String =
        "BAR ${element.barNumber} \u00B7 ${formatTime(element.frame)}"

    /**
     * The readout for either cursor shape (the tabular digits are the caller's role): on-grid is
     * `BAR n · m:ss.t`; pre-anchor is `m:ss.t · before bar 1` — the time stays tabular, and the
     * region label carries the why in UX-DR25's voice.
     */
    fun readout(cursor: EditorCursor): String = when (cursor) {
        is EditorCursor.OnGrid -> readout(cursor.element)
        is EditorCursor.BeforeGrid -> "${formatTime(cursor.frame)} \u00B7 before bar 1"
    }

    /**
     * `m:ss.t` at the 48 kHz anchor — the tenths digit keeps the readout width-stable. Digits are
     * composed manually (arithmetic + [Long.toString]/[String.padStart]), never via
     * `String.format`, so non-Latin-digit locales can never localize the readout and break the
     * fixed-width tabular contract.
     */
    fun formatTime(frames: Long): String {
        val clamped = frames.coerceAtLeast(0L)
        val totalSeconds = clamped / EDITOR_FRAMES_PER_SECOND
        val tenths = (clamped % EDITOR_FRAMES_PER_SECOND) / (EDITOR_FRAMES_PER_SECOND / 10L)
        return (totalSeconds / 60L).toString() +
            ":" + (totalSeconds % 60L).toString().padStart(2, '0') +
            "." + tenths.toString()
    }

    /**
     * The opening pan for a viewport: the anchor (bar 1 — the object of the edit) is centered in
     * the view when there is room, clamped by [clampPan] otherwise, so a track whose anchor sits
     * minutes in (the off-grid-intro class) opens with its grid element visible instead of at pan
     * 0. Applied once, when the first real viewport size lands and before any user pan; 0 for a
     * degenerate span (fail-closed to the same opening as before).
     */
    fun initialPan(span: EditorGridSpan, pxPerBar: Float, viewportWidthPx: Float): Float {
        if (!(viewportWidthPx > 0f)) return 0f
        val anchorContentX = frameToPx(span.anchorFrame, span, pxPerBar)
        return clampPan(anchorContentX - viewportWidthPx / 2f, contentWidthPx(span, pxPerBar), viewportWidthPx)
    }
}

/**
 * Story 8.1 (review): the pure view-state gate for the editor — the folded view hosts no editor
 * anywhere (UX-DR19/20), so an OPEN request must not start from a folded view and an OPEN editor
 * must close on a fold. App reuses this for both branches so the rule has one source of truth.
 */
fun editorClosesOn(viewState: MixerViewState): Boolean = viewState == MixerViewState.FOLDED

/**
 * Story 8.1 (review): the pure presentation decision for an editor open request — render nothing
 * ([Closed]), render the transparent input blocker ([Loading]: a request whose snapshot has not
 * landed yet, or a snapshot that cannot render and is about to auto-close), or render the overlay
 * ([Open], carrying the ready snapshot). App has no composable harness, so this decision is
 * extracted here and unit-tested instead of living inline in the render + auto-close branches.
 */
sealed interface EditorPresentation {
    /** No open request — render nothing. */
    data object Closed : EditorPresentation

    /** An open request without a ready snapshot — render the input blocker (auto-close in flight). */
    data object Loading : EditorPresentation

    /** A ready snapshot — render the overlay. */
    data class Open(val snapshot: EditorSnapshot) : EditorPresentation
}

fun editorPresentation(openTrackId: Long?, snapshot: EditorSnapshot?): EditorPresentation = when {
    openTrackId == null -> EditorPresentation.Closed
    snapshot == null -> EditorPresentation.Loading
    else -> EditorPresentation.Open(snapshot)
}
