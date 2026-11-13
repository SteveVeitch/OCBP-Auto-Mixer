package com.ocbpautomixer.app.ui.editor

import androidx.compose.runtime.Immutable
import com.ocbpautomixer.app.MixerViewState
import com.ocbpautomixer.core.analysis.AnalysisResult
import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.analysis.OutroAnatomyDoc
import com.ocbpautomixer.core.analysis.OwnerCalibrationPrimitive
import com.ocbpautomixer.core.analysis.OwnerCueDoc
import com.ocbpautomixer.core.analysis.OwnerGridCalibrationDoc
import com.ocbpautomixer.core.analysis.PhraseMapDoc
import com.ocbpautomixer.core.analysis.SuggestCandidate
import com.ocbpautomixer.core.analysis.SuggestCandidatesDoc
import com.ocbpautomixer.core.analysis.ownerGridOf
import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.core.DeckState
import com.ocbpautomixer.core.audio.DeckTransportState
import com.ocbpautomixer.core.metadata.OwnerDocumentOutcome
import com.ocbpautomixer.core.metadata.withinMicroStretchBound
import kotlin.math.abs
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
 * Story 8.3 (interval micro-stretch, UX-DR30): the BPM↔beat-interval conversion constant at the
 * 48 kHz anchor — `bpm = 60 [s/min] · 48 000 [frames/s] / beat-interval-frames`. The same relation
 * `BeatGrid.fromBpm` derives intervals from, inverted.
 */
internal const val EDITOR_BPM_SCALER = 2_880_000.0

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
    /**
     * Story 8.3: this block's bar count — the block chain the LIVE PREVIEW re-base needs. A
     * primitive press re-derives every block as `candidateAnchor + Σ(earlier barCounts) · 4 ·
     * candidate bar` (the same chain `PhraseMapDoc.rebasedTo` will write at SAVE time), so the
     * canvas always previews exactly the geometry storage would accept (labels + barCounts are
     * preserved; only the absolute frames move).
     */
    val barCount: Int,
)

/**
 * Story 8.4 (OGC FR-6, AD-29): one Suggest chip's data — a persisted groove-scan candidate, or the
 * track's steady-start (bar-0) line. Frames are source-file frames at the 48 kHz anchor (the same
 * space every editor position uses); the label derives at render time from the LIVE candidate
 * lattice, so a calibration re-labels the chips without touching the stored document.
 *
 * @property isSteadyStart `true` for the steady-start chip (no mass figure — nothing borrowed,
 *   nothing invented); the mass-qualified scan bars carry [relativeMass].
 * @property relativeMass the scan bar's within-bar envelope mass relative to the scan peak
 *   (`0f..1f`), rendered as the chip's `m%`. `null` only for the steady-start chip.
 */
@Immutable
data class EditorSuggestion(
    val frame: Long,
    val isSteadyStart: Boolean,
    val relativeMass: Float? = null,
)

/**
 * Story 8.1: the one-shot, track-keyed snapshot the Editor Overlay renders. Plain data, fetched
 * ONCE at open off the UI thread (App.kt's fail-closed fetch pattern) — the overlay is keyed to
 * the track it opened for and never re-renders on deck state changes (I/O matrix: no live-follow
 * of the underlying decks; deck transitions neither repaint nor close it).
 *
 * Story 8.3 (AD-29): [grid] is the row's **Effective Grid** — the owner calibration when the row
 * carries one (trusted, no confidence fallback), else the committed grid. [committedGrid] carries
 * the committed engine grid for the ghost comparison layer (they coincide on uncalibrated rows)
 * and [ownerSet] keys the OWNER SET / ENGINE badge — all decoded from the same `loadAnalysis` row
 * the 8.1 fetch already reads, never a second fetch. The snapshot is still the BASELINE: Story
 * 8.3's [EditorEditState] carries the live candidate on top of it.
 *
 * Story 8.4: [suggestions] is the persisted, already-computed Suggest candidate set (mass-descending
 * scan bars with the steady-start chip last — unconditionally part of the set, so a capture that
 * qualified nothing still offers its steady-start chip alone; the owner's 2026-11-13 CAPTURE-EMPTY
 * ruling). An absent/stale/corrupt document decodes to an empty list — the strip disables with
 * microcopy, and NO analysis is triggered to fill it (AD-8).
 *
 * Story 8.5 (OGC FR-7): [cueFrame] is the saved owner cue's EXACT frame — the cue baseline the
 * edit state previews from and REVERT restores. A corrupt/oversized/out-of-span cue document
 * decodes fail-closed to absent (like the Mix-Out gate), and [ownerSet] reads "owner docs present"
 * (a calibration OR a cue) for the UX-DR34 badge.
 */
@Immutable
data class EditorSnapshot(
    val trackId: Long,
    val title: String,
    val waveform: List<Float>,
    val grid: EditorGridSpan,
    val phraseBlocks: List<EditorPhraseBlock>,
    val mixOutPointFrame: Long?,
    /** Story 8.3 (AD-29): the committed engine grid the ghost layer draws dashed — `null` when the row's committed grid cannot host a lattice. */
    val committedGrid: EditorGridSpan? = null,
    /** Story 8.5 (UX-DR34): `true` when the row carries any decodable owner document — the grid calibration ([ownerGridSet], the RAW decode; its renderability is the snapshot's Effective-grid gate every rendered row passes) or the cue ([cueFrame] != null, span-gated here). */
    val ownerSet: Boolean = false,
    /** Story 8.5 (UX-DR34): `true` when the row carries a decodable owner grid calibration document — the badge's grid half (the cue half is [cueFrame] != null). */
    val ownerGridSet: Boolean = false,
    /** Story 8.5 (OGC FR-7/AD-29): the saved owner cue's EXACT frame — the editor's cue baseline. `null` when the row carries no decodable, in-span cue document (fail-closed, like the Mix-Out gate). */
    val cueFrame: Long? = null,
    /** Story 8.4 (OGC FR-6): the persisted Suggest candidates (mass-descending, steady-start last); empty = no document / stale — a capture that gated nothing still offers its steady-start chip alone (the owner's 2026-11-13 CAPTURE-EMPTY ruling). */
    val suggestions: List<EditorSuggestion> = emptyList(),
)

/**
 * Story 8.1: builds the overlay snapshot from a committed analysis row — presence-gated and
 * fail-closed. `null` means the row cannot render an editor (absent waveform, absent committed
 * grid, absent verified decoded length, or a degenerate grid): the caller must not open the
 * overlay and must never trigger analysis to fill the gap (AD-8 — the entries gate on presence
 * instead). Derived docs decode fail-closed (a corrupt BLOB renders as an absent layer, never a
 * crash), presence-gated on the decoded types — never the raw BLOBs.
 *
 * Story 8.3 (AD-29): one decode also covers the owner documents — the Effective Grid resolves
 * through [ownerGridOf] (owner calibration when present and valid — trusted, never a confidence
 * fallback), the committed grid becomes the ghost layer's span, and [ownerSet] keys the badge. A
 * corrupt/hostile owner BLOB decodes fail-closed to absent (the committed grid schedules — the
 * 8.2 reader contract). An Effective grid the canvas cannot render (degenerate interval, or an
 * anchor outside the verified span) fails the whole snapshot closed, exactly like the committed
 * gate — the editor never opens onto an unrenderable grid.
 */
fun buildEditorSnapshot(trackId: Long, title: String, analysis: AnalysisResult): EditorSnapshot? {
    val waveform = analysis.waveformOverview?.takeIf { it.isNotEmpty() } ?: return null
    val committed = analysis.beatGrid
    val totalFrames = analysis.decodedTotalFrames ?: return null
    val effectiveGrid = ownerGridOf(analysis) ?: committed
    if (totalFrames <= 0L || effectiveGrid == null || effectiveGrid.intervalFrames <= 0L ||
        effectiveGrid.startFrame < 0L || effectiveGrid.startFrame >= totalFrames
    ) {
        return null
    }
    val span = EditorGridSpan(
        anchorFrame = effectiveGrid.startFrame,
        intervalFrames = effectiveGrid.intervalFrames,
        totalFrames = totalFrames,
    )
    val ownerDoc = OwnerGridCalibrationDoc.decode(analysis.ownerGridCalibrationDoc)
    // Story 8.5 (OGC FR-7): the owner cue decodes fail-closed and is span-gated like the Mix-Out
    // point — a cue whose exact frame sits at/past the verified end (or before 0) is absent to the
    // editor in every respect (no marker, CLEAR CUE disabled, ENGINE badge on a cue-only row).
    val cueDoc = OwnerCueDoc.decode(analysis.ownerCueDoc)
        ?.takeIf { it.exactFrame in 0 until totalFrames }
    return EditorSnapshot(
        trackId = trackId,
        title = title,
        waveform = waveform,
        grid = span,
        phraseBlocks = editorPhraseBlocks(analysis.phraseMapDoc, effectiveGrid, totalFrames),
        mixOutPointFrame = OutroAnatomyDoc.decode(analysis.outroAnatomyDoc)
            ?.mixOutPointFrame
            // Review gate (aligned with barNumberAt): a Mix-Out AT the end is never drawn, so it
            // must never be accepted either — a drawn marker is always a named one.
            ?.takeIf { it in 0 until totalFrames },
        committedGrid = committed
            // Same renderability gate as the Effective grid: the ghost layer only draws a lattice
            // the canvas could name. On uncalibrated rows the two grids are identical, so the
            // gate can never separate them.
            ?.takeIf { it.intervalFrames > 0L && it.startFrame in 0 until totalFrames }
            ?.let { EditorGridSpan(it.startFrame, it.intervalFrames, totalFrames) },
        ownerSet = ownerDoc != null || cueDoc != null,
        ownerGridSet = ownerDoc != null,
        cueFrame = cueDoc?.exactFrame,
        suggestions = editorSuggestions(analysis.suggestCandidatesDoc, totalFrames),
    )
}

/**
 * Story 8.4 (OGC FR-6, AD-29): decodes the persisted Suggest document into the chip list — pure,
 * presence-gated and fail-closed. An absent, stale-fingerprint or corrupt document yields an
 * empty list (the strip disables); a document whose candidates all fall outside the verified span
 * contributes only what the canvas can name. Order is the settled one: masses descending, then the
 * steady-start chip LAST (the position class the establishment rule structurally never re-picks).
 */
fun editorSuggestions(bytes: List<Byte>?, totalFrames: Long): List<EditorSuggestion> {
    if (totalFrames <= 0L) return emptyList()
    val doc = SuggestCandidatesDoc.decode(bytes) ?: return emptyList()
    // CAPTURE-EMPTY (owner resolution 2026-11-13, review loop 1): the steady-start chip is part of
    // the candidate set unconditionally (FR-6) — a capture that qualifies zero scan bars still
    // shows its steady-start chip alone; only an absent/stale/corrupt document disables the strip.
    val candidates = doc.candidates
        .filter { it.barLineFrame in 0 until totalFrames }
        .sortedWith(compareByDescending<SuggestCandidate> { it.relativeMass }.thenBy { it.candidateIndex })
        .map { EditorSuggestion(frame = it.barLineFrame, isSteadyStart = false, relativeMass = it.relativeMass) }
    val steadyStart = doc.steadyStartFrame
        .takeIf { it in 0 until totalFrames }
        ?.let { EditorSuggestion(frame = it, isSteadyStart = true) }
    return if (steadyStart == null) candidates else candidates + steadyStart
}

/** Story 8.4: the strip's approved disabled microcopy (no-document / stale / nothing qualified). */
internal const val EDITOR_SUGGEST_EMPTY_COPY = "No suggestions yet. Tap the waveform to place bar 1."

/** Story 8.4: the chip's `m%` — the scan's within-bar mass relative to its peak, as whole percent.
 *  Floored (review loop 2, BH2-10): only the true peak bar ever reads 100% — a 0.995 sub-peak bar
 *  rounds to 99%, never claiming the peak's identity. */
internal fun editorRelativeMassPercent(relativeMass: Float?): Int =
    ((relativeMass ?: 0f) * 100f).toInt().coerceIn(0, 100)

/**
 * Story 8.4 (the settled chip-label decision): a candidate at/after the anchor reads
 * `BAR n · m%`; one BEFORE it reads `m:ss.t · before bar 1 · m%` — the editor readout's own
 * vocabulary (`barNumberAt` returns `null` there). The steady-start chip carries no mass figure: it
 * reads `STEADY START`, plus its time when it sits before the anchor. Labels derive from the LIVE
 * candidate span, so they change after a calibration (the stored document never does).
 */
fun editorSuggestionLabel(suggestion: EditorSuggestion, span: EditorGridSpan): String {
    if (suggestion.isSteadyStart) {
        return if (suggestion.frame < span.anchorFrame) {
            "STEADY START \u00B7 ${EditorViewportMath.formatTime(suggestion.frame)}"
        } else {
            "STEADY START"
        }
    }
    val mass = editorRelativeMassPercent(suggestion.relativeMass)
    val bar = EditorViewportMath.barNumberAt(suggestion.frame, span)
        ?: return "${EditorViewportMath.formatTime(suggestion.frame)} \u00B7 before bar 1 \u00B7 $mass%"
    return "BAR $bar \u00B7 $mass%"
}

/**
 * Story 8.4 (UX-DR23 role + state): the chip's TalkBack label — the visible reading spoken in full
 * ("Suggestion, bar 12, 74 percent mass"), plus its selected state. Identity is never color-only:
 * the label always names the position the chip would anchor at.
 */
fun editorSuggestionDescription(
    suggestion: EditorSuggestion,
    span: EditorGridSpan,
    selected: Boolean,
): String {
    val state = if (selected) ", selected" else ""
    if (suggestion.isSteadyStart) {
        val where = if (suggestion.frame < span.anchorFrame) {
            "steady start at ${EditorViewportMath.formatTime(suggestion.frame)}, before bar 1"
        } else {
            "steady start"
        }
        return "Suggestion, $where$state"
    }
    val mass = editorRelativeMassPercent(suggestion.relativeMass)
    val bar = EditorViewportMath.barNumberAt(suggestion.frame, span)
    val where = if (bar != null) {
        "bar $bar, $mass percent mass"
    } else {
        "${EditorViewportMath.formatTime(suggestion.frame)} before bar 1, $mass percent mass"
    }
    return "Suggestion, $where$state"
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
            barCount = boundary.barCount,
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

// ---------------------------------------------------------------------------
// Story 8.3 — the calibration edit state (UX-DR28/29/30) and the pure decisions
// the App composition root needs (the [editorClosesOn]/[editorPresentation]
// precedent: App has no composable harness, so every decision it makes about the
// editor lives here and is unit-tested instead).
//
// Select-then-act only: every primitive is a discrete, pure transform on
// [EditorEditState] — never a free drag. The candidate interval is bounded by the
// AD-29 ±2% micro-stretch window of the BASELINE interval (the saved Effective
// Grid's interval) with the exact-Long math storage validates with
// ([com.ocbpautomixer.core.metadata.withinMicroStretchBound] — the UI preview never
// diverges from what storage would accept), and the anchor can never leave the
// audible track (a step that would leave the track is refused — the offending button disables
// rather than clamping, so the anchor stays a real position).
// ---------------------------------------------------------------------------

/**
 * Story 8.3: the AD-29 micro-stretch bound — review 2026-11-11 (o): a DELEGATE to the shared
 * core validator ([com.ocbpautomixer.core.metadata.withinMicroStretchBound], the exact-Long
 * math `OwnerDocumentWriter` validates saves with), never a line-for-line copy — the editor's
 * preview and the storage write can never diverge.
 */
internal fun editorWithinMicroStretchBound(candidateIntervalFrames: Long, baselineIntervalFrames: Long): Boolean =
    withinMicroStretchBound(candidateIntervalFrames, baselineIntervalFrames)

/**
 * Story 8.5 (OGC FR-7, UX-DR32): the in-editor cue edit — a pending [Set] (the owner's exact raw
 * pick) or [Cleared], layered over the saved baseline ([EditorSnapshot.cueFrame]). The edit is an
 * in-editor PREVIEW: nothing persists until SAVE routes it through 8.2's guarded writes. One cue
 * per track — SET replaces, CLEAR removes, absence = no preference.
 */
@Immutable
sealed interface EditorCueEdit {
    /** The owner's exact raw pick in source-file frames at the 48 kHz anchor — never silently moved; the bar/phrase READING derives at render time from the live candidate lattice. */
    @Immutable
    data class Set(val exactFrame: Long) : EditorCueEdit

    /** The saved cue's removal — pending until SAVE lands the guarded clear. */
    @Immutable
    data object Cleared : EditorCueEdit
}

/**
 * Story 8.3: the in-editor calibration — the saved Effective Grid ([baselineAnchorFrame]/
 * [baselineIntervalFrames], the ±2% stretch baseline and REVERT's target) plus the live
 * candidate the canvas previews, and the accumulated primitive provenance the SAVE request
 * carries ([OwnerGridCalibrationRequest.primitivesApplied]; each press that changed state is one
 * full primitive application). Pure and immutable — App hoists one instance (remembered per
 * snapshot) and every primitive is one of the transforms below.
 *
 * Story 8.5 (OGC FR-7): the cue edit rides the same instance — [baselineCueFrame] is the saved
 * cue (the snapshot's decoded baseline) and [pendingCue] is the in-editor preview. [dirty] stays
 * GRID-ONLY (the audition transient contract must not change — a cue-only edit sends no
 * transient grid); the badge dot, the close prompt and SAVE/REVERT enablement key on
 * [hasUnsavedEdits] (`dirty || cueDirty`) instead.
 */
@Immutable
data class EditorEditState(
    val baselineAnchorFrame: Long,
    val baselineIntervalFrames: Long,
    val candidateAnchorFrame: Long,
    val candidateIntervalFrames: Long,
    val primitivesApplied: List<OwnerCalibrationPrimitive>,
    /** Story 8.5: the SAVED cue's exact frame (`null` = no saved cue) — REVERT's cue target and `cueDirty`'s reference. */
    val baselineCueFrame: Long? = null,
    /** Story 8.5: the pending cue edit — `null` when the cue is untouched. */
    val pendingCue: EditorCueEdit? = null,
) {
    /** Unsaved GRID edits exist — the audition transient's gate (grid-only, unchanged by 8.5). */
    val dirty: Boolean
        get() = candidateAnchorFrame != baselineAnchorFrame || candidateIntervalFrames != baselineIntervalFrames

    /**
     * Story 8.5: the cue the editor currently previews — the pending edit's frame, else the
     * saved baseline. Every marker/aria/render reading derives from THIS (the live candidate
     * lattice re-derives the bar reading at render time; the exact frame never moves).
     */
    val effectiveCueFrame: Long?
        get() = when (val pending = pendingCue) {
            null -> baselineCueFrame
            is EditorCueEdit.Set -> pending.exactFrame
            EditorCueEdit.Cleared -> null
        }

    /**
     * Story 8.5: unsaved CUE edits exist — the pending edit moves the cue away from the saved
     * baseline (a re-set of the exact baseline frame is not an edit, matching the grid's own
     * round-trip-is-not-dirty rule).
     */
    val cueDirty: Boolean
        get() = pendingCue != null && effectiveCueFrame != baselineCueFrame

    /** Story 8.5: ANY unsaved edit (grid or cue) — the badge dot, the close prompt, SAVE/REVERT enablement. */
    val hasUnsavedEdits: Boolean
        get() = dirty || cueDirty

    /** The candidate bar length in frames. */
    val candidateBarFrames: Long get() = candidateIntervalFrames * EDITOR_BEATS_PER_BAR

    /** The candidate interval's BPM at the 48 kHz anchor (the micro-stretch readout's unit). */
    val candidateBpm: Double get() = EDITOR_BPM_SCALER / candidateIntervalFrames

    /** The baseline interval's BPM — the stretch delta's zero. */
    private val baselineBpm: Double get() = EDITOR_BPM_SCALER / baselineIntervalFrames

    companion object {
        /** A clean edit state over [span] (the snapshot's Effective Grid) with the saved cue [cueFrame] as the cue baseline. */
        fun of(span: EditorGridSpan, cueFrame: Long? = null): EditorEditState = EditorEditState(
            baselineAnchorFrame = span.anchorFrame,
            baselineIntervalFrames = span.intervalFrames,
            candidateAnchorFrame = span.anchorFrame,
            candidateIntervalFrames = span.intervalFrames,
            primitivesApplied = emptyList(),
            baselineCueFrame = cueFrame,
            pendingCue = null,
        )
    }

    /** The candidate grid the canvas previews. */
    fun candidateSpan(totalFrames: Long): EditorGridSpan =
        EditorGridSpan(candidateAnchorFrame, candidateIntervalFrames, totalFrames)

    /**
     * UX-DR28 SET AS BAR 1: the candidate anchor becomes the selected bar line's frame. A press
     * on the anchor's own bar line is a no-op (nothing changed — no provenance, no dirty state).
     */
    fun setAnchorToBarLine(barLine: EditorGridElement): EditorEditState = setAnchorAt(barLine.frame)

    /**
     * Story 8.4 (OGC FR-6, the settled APPLY rule): a Suggest chip's bar line becomes the anchor as
     * ONE `BAR_INDEX_NUDGE` primitive — no new [OwnerCalibrationPrimitive] value, so an older build
     * never meets an unknown enum. A frame outside the audible track is refused (the anchor stays a
     * real position); APPLY never persists anything, it only dirties the existing edit flow.
     */
    fun applySuggestedAnchor(frame: Long, totalFrames: Long): EditorEditState {
        if (frame < 0L || frame >= totalFrames) return this
        return setAnchorAt(frame)
    }

    /** The shared anchor placement rule: a move records one bar-index nudge; no move is a no-op. */
    private fun setAnchorAt(frame: Long): EditorEditState {
        if (frame == candidateAnchorFrame) return this
        return copy(
            candidateAnchorFrame = frame,
            primitivesApplied = primitivesApplied + OwnerCalibrationPrimitive.BAR_INDEX_NUDGE,
        )
    }

    /**
     * UX-DR28 ±1 BAR: the candidate anchor moves [bars] whole bars (−1 earlier / +1 later). A
     * step that would leave the audible track (`< 0` or `≥ [totalFrames]`) is refused — the
     * anchor stays a real lattice position (the offending button disables rather than clamping).
     */
    fun nudgeBars(bars: Long, totalFrames: Long): EditorEditState {
        val bar = candidateBarFrames
        if (bar <= 0L) return this
        val target = candidateAnchorFrame + bars * bar
        if (target < 0L || target >= totalFrames || target == candidateAnchorFrame) return this
        return copy(
            candidateAnchorFrame = target,
            primitivesApplied = primitivesApplied + OwnerCalibrationPrimitive.BAR_INDEX_NUDGE,
        )
    }

    /**
     * UX-DR29 beat-phase rotate: the candidate anchor shifts by [halfBeats] half-beats
     * (±2 = one whole beat, ±1 = half a beat). The half-beat is `interval / 2` (floor for odd
     * intervals — whole beats stay exact); a step that would leave the audible track is refused.
     */
    fun rotateHalfBeats(halfBeats: Int, totalFrames: Long): EditorEditState {
        if (halfBeats == 0 || candidateIntervalFrames <= 0L) return this
        val target = candidateAnchorFrame + halfBeats.toLong() * candidateIntervalFrames / 2L
        if (target < 0L || target >= totalFrames || target == candidateAnchorFrame) return this
        return copy(
            candidateAnchorFrame = target,
            primitivesApplied = primitivesApplied + OwnerCalibrationPrimitive.BEAT_PHASE_ROTATE,
        )
    }

    /**
     * UX-DR30 interval micro-stretch: each press moves the effective tempo [steps] tenths of a
     * BPM from the BASELINE (the presses accumulate — the Design Note's ±0.1 BPM step), and the
     * candidate interval re-derives as `round(2_880_000 / bpm)`, at least 1 frame. A step that
     * would not move the stored interval, or that would leave the AD-29 ±2% window of the
     * baseline interval (the exact-Long bound storage validates with), is refused — the offending
     * button disables at the bound rather than clamping.
     */
    fun stretchInterval(steps: Long): EditorEditState {
        if (steps == 0L || baselineIntervalFrames <= 0L || candidateIntervalFrames <= 0L) return this
        val nextTenths = stretchDeltaTenths() + steps
        val nextBpm = baselineBpm + nextTenths / 10.0
        if (!(nextBpm > 0.0)) return this
        val nextInterval = (EDITOR_BPM_SCALER / nextBpm).roundToLong().coerceAtLeast(1L)
        // A press that cannot move the stored interval is an honest no-op (the readout stays
        // consistent with what would actually be stored).
        if (nextInterval == candidateIntervalFrames) return this
        if (!editorWithinMicroStretchBound(nextInterval, baselineIntervalFrames)) return this
        return copy(
            candidateIntervalFrames = nextInterval,
            primitivesApplied = primitivesApplied + OwnerCalibrationPrimitive.INTERVAL_MICRO_STRETCH,
        )
    }

    /** The signed stretch delta from the baseline, in tenths of a BPM (the readout's source). */
    fun stretchDeltaTenths(): Long =
        ((EDITOR_BPM_SCALER / candidateIntervalFrames - baselineBpm) * 10.0).roundToLong()

    /** The `±N.N BPM` micro-stretch readout — `display` numerals are the caller's role. */
    fun bpmDeltaReadout(): String {
        val tenths = stretchDeltaTenths()
        val magnitude = abs(tenths)
        val sign = if (tenths < 0) "\u2212" else "+"
        return sign + (magnitude / 10).toString() + "." + (magnitude % 10).toString() + " BPM"
    }

    /**
     * UX-DR35 REVERT: the candidate returns to the last saved state; the provenance clears.
     * Story 8.5: the pending cue edit restores too (the saved baseline speaks again — marker
     * returns or disappears accordingly).
     */
    fun reverted(): EditorEditState = copy(
        candidateAnchorFrame = baselineAnchorFrame,
        candidateIntervalFrames = baselineIntervalFrames,
        primitivesApplied = emptyList(),
        pendingCue = null,
    )

    /**
     * Story 8.5 (OGC FR-7, UX-DR32 select-then-act): SET CUE at the audition cursor's frame —
     * the cue's containing bar line must exist on the CANDIDATE lattice ([barNumberAt] non-null);
     * a frame before candidate bar 1 is refused ([EditorCueSetResult.PreAnchor] — the same
     * lattice lock [OwnerDocumentWriter.saveCue] enforces at SAVE time) and creates no pending
     * cue. One cue per track: SET replaces any pending cue; a re-set at the already-pending
     * exact frame is an honest no-op (the returned edit equals [this], so the caller claims
     * nothing). The exact frame is retained verbatim — the bar READING is returned for the
     * status line and re-derives at render time.
     */
    fun setCueAt(frame: Long, candidateSpan: EditorGridSpan): EditorCueSetResult {
        val barNumber = EditorViewportMath.barNumberAt(frame, candidateSpan)
            ?: return EditorCueSetResult.PreAnchor
        return EditorCueSetResult.Applied(
            edit = copy(pendingCue = EditorCueEdit.Set(exactFrame = frame)),
            barNumber = barNumber,
        )
    }

    /**
     * Story 8.5 (OGC FR-7): CLEAR CUE — the pending removal of the cue the editor currently
     * shows. `null` when there is no cue to clear (none saved, none pending) or the removal is
     * already pending — the disabled button's no-op (the I/O matrix's "disabled when no cue
     * exists").
     */
    fun clearedCue(): EditorEditState? =
        if (effectiveCueFrame == null || pendingCue == EditorCueEdit.Cleared) {
            null
        } else {
            copy(pendingCue = EditorCueEdit.Cleared)
        }

    /**
     * Story 8.5: the landed GRID save's adoption — the candidate grid becomes the baseline
     * (provenance clears) while the cue edit passes through UNTOUCHED (the cue write is still to
     * come, or landed as its own part). Pure — the composition and the part adoption both build
     * on it, so they can never diverge.
     */
    fun adoptedGridBaseline(): EditorEditState = copy(
        baselineAnchorFrame = candidateAnchorFrame,
        baselineIntervalFrames = candidateIntervalFrames,
        primitivesApplied = emptyList(),
    )

    /**
     * Story 8.5: the landed CUE save/clear's adoption — the effective cue becomes the saved
     * baseline and the pending edit clears (the in-editor preview is now the stored truth).
     */
    fun adoptedCueBaseline(): EditorEditState = copy(
        baselineCueFrame = effectiveCueFrame,
        pendingCue = null,
    )
}

/** Story 8.5: the SET CUE press's outcome — the applied edit with the cue's bar reading, or the pre-anchor refusal. */
sealed interface EditorCueSetResult {
    /** The pending cue was created/replaced; [barNumber] is the containing bar on the candidate lattice (the status line's reading). */
    data class Applied(val edit: EditorEditState, val barNumber: Long) : EditorCueSetResult

    /** The frame sits before candidate bar 1 — no pending cue created (the writer would reject the save with PRE_ANCHOR). */
    data object PreAnchor : EditorCueSetResult
}

/**
 * Story 8.3: the phrase-map block list re-based onto the CANDIDATE grid — the live preview of the
 * geometric re-base the SAVE will write ([PhraseMapDoc.rebasedTo]'s block-chain semantics:
 * boundaries = candidate anchor + Σ(earlier barCounts) · 4 · candidate bar, labels + barCounts
 * preserved). Blocks keep the same visibility rule the stored decode applies (clamped into the
 * canvas extent, degenerate spans dropped); at `candidate == baseline` the chain reproduces the
 * stored geometry exactly.
 *
 * Review 2026-11-11 (p): `PhraseMapDoc.validSpans` permits a LEAD-IN GAP — the first boundary
 * may sit `k·bar` past the anchor (`isCompatibleWith` allows `gridStartFrame ≥ grid.startFrame`
 * by the same modulo). The chain's own start offset is therefore preserved: it derives from the
 * BASELINE geometry (`(blocks.first().startFrame − baselineAnchor) / baselineBar`), and the
 * preview chain starts there (`candidateAnchor + startOffsetBars · candidateBar + Σ(barCounts)`),
 * so a gap-doc's preview reproduces its stored geometry at candidate == baseline and moves the
 * whole chain (gap included) with the anchor.
 */
fun editorPreviewBlocks(
    blocks: List<EditorPhraseBlock>,
    span: EditorGridSpan,
    baselineSpan: EditorGridSpan,
): List<EditorPhraseBlock> {
    if (blocks.isEmpty()) return blocks
    val bar = span.intervalFrames * EDITOR_BEATS_PER_BAR
    if (bar <= 0L) return blocks
    val baselineBar = baselineSpan.barFrames
    val startOffsetBars =
        if (baselineBar <= 0L) 0L else (blocks.first().startFrame - baselineSpan.anchorFrame) / baselineBar
    val preview = ArrayList<EditorPhraseBlock>(blocks.size)
    var barsBefore = 0L
    for (block in blocks) {
        val start = span.anchorFrame + (startOffsetBars + barsBefore) * bar
        barsBefore += block.barCount
        val end = start + block.barCount * bar
        if (start >= span.totalFrames || end <= 0L) continue
        preview += EditorPhraseBlock(
            startFrame = start.coerceAtLeast(0L),
            endFrame = end.coerceAtMost(span.totalFrames),
            label = block.label,
            barCount = block.barCount,
        )
    }
    return preview
}

/**
 * Story 8.3: the cursor re-derived against the [span] the canvas now previews — the raw position
 * stays, its classification re-reads (a pre-anchor cursor can land on the new lattice when the
 * anchor moves earlier; a stretched lattice re-snaps the frame to its nearest element).
 */
fun editorRecursor(cursor: EditorCursor?, span: EditorGridSpan): EditorCursor? =
    cursor?.let { EditorViewportMath.cursorAtTap(it.frame, span) }

/**
 * Story 8.3 (UX-DR28 select-then-act): the bar line the cursor currently grips — `null` for a
 * beat-tick or pre-anchor cursor (SET AS BAR 1 is disabled with microcopy in both cases).
 */
fun editorAnchorSelection(cursor: EditorCursor?): EditorGridElement? =
    (cursor as? EditorCursor.OnGrid)?.element?.takeIf { it.isBarLine }

// ---------------------------------------------------------------------------
// Story 8.5 — the cue marker's render data (UX-DR32) and the cue SAVE's
// booth-voice lines. The reading derives at render time from the LIVE candidate
// lattice (the frozen rule: the exact frame never silently moves — only the
// displayed bar/phrase reading follows the grid the canvas previews).
// ---------------------------------------------------------------------------

/**
 * Story 8.5 (UX-DR32): the cue marker against a lattice — [frame] is the drawn position (the
 * containing bar line of the exact frame, the exact frame itself when no bar line contains it —
 * the pre-anchor cue), [barNumber] the 1-based reading (`null` pre-anchor — the bare `CUE` flag),
 * and [exactFrame] the owner's untouched pick.
 */
@Immutable
data class EditorCueMarker(
    val frame: Long,
    val barNumber: Long?,
    val exactFrame: Long,
)

/**
 * Story 8.5: the cue marker for [cueFrame] against the LIVE candidate [span] — the containing
 * bar line of the exact frame on that lattice (the same floor math [OwnerCueDoc.snapped] applies
 * at save time), or the exact frame itself when the cue sits before bar 1 (never a fabricated
 * lattice position).
 */
fun editorCueMarker(cueFrame: Long, span: EditorGridSpan): EditorCueMarker {
    val barNumber = EditorViewportMath.barNumberAt(cueFrame, span)
    return if (barNumber != null) {
        EditorCueMarker(
            frame = span.anchorFrame + (barNumber - 1L) * span.barFrames,
            barNumber = barNumber,
            exactFrame = cueFrame,
        )
    } else {
        EditorCueMarker(frame = cueFrame, barNumber = null, exactFrame = cueFrame)
    }
}

/** Story 8.5: the cue flag cap's text — `CUE · BAR n` on the lattice, bare `CUE` pre-anchor (identity never color-only). */
fun editorCueFlagLabel(marker: EditorCueMarker): String =
    if (marker.barNumber != null) "CUE \u00B7 BAR ${marker.barNumber}" else "CUE"

/** Story 8.5 (UX-DR23): the cue marker's spoken identity in the canvas description — "Cue marker, bar n, owner set". */
fun editorCueMarkerDescription(marker: EditorCueMarker): String =
    if (marker.barNumber != null) {
        "cue marker at bar ${marker.barNumber}, owner set"
    } else {
        "cue marker before bar 1, owner set"
    }

/** Story 8.5: the SET CUE press's booth-voice line — "Cue set at bar n." (UX-DR25). */
fun editorCueSetStatus(barNumber: Long): String = "Cue set at bar $barNumber."

/** Story 8.5: the SET CUE refusal's line — the exact frame sits before the candidate bar 1 (no pending cue created). */
internal const val EDITOR_CUE_PRE_ANCHOR_LINE = "Cue sits before bar 1 — set bar 1 first."

/** Story 8.5: the CLEAR CUE press's line. */
internal const val EDITOR_CUE_CLEARED_LINE = "Cue cleared."

/**
 * Story 8.3: the close request's outcome — a clean editor closes silently (the 8.1 contract);
 * unsaved edits prompt "save or discard?" at the App root instead (never silent loss). Used by
 * the fold effect, the CLOSE button, and the system back seam — one rule, one source of truth.
 */
sealed interface EditorCloseOutcome {
    /** No unsaved edits — close immediately. */
    data object CloseSilently : EditorCloseOutcome

    /** Unsaved edits — show the save-or-discard prompt; the editor stays open. */
    data object PromptUnsaved : EditorCloseOutcome
}

fun editorCloseRequest(hasUnsavedEdits: Boolean): EditorCloseOutcome =
    if (hasUnsavedEdits) EditorCloseOutcome.PromptUnsaved else EditorCloseOutcome.CloseSilently

/**
 * Story 8.3 (review 2026-11-11 (t), the [editorCloseRequest] precedent): the App-root SAVE
 * outcome decision, pure and unit-tested — App's `saveEditorCalibration` shrinks to dispatch +
 * apply. One [EditorSaveAdoption] per outcome:
 *
 * - a DEAD session (the editor was closed/reopened while the save was in flight) handles
 *   NOTHING — no status, no baseline, no close (the (j) dead-session skip);
 * - a [OwnerDocumentOutcome.Saved] against the STILL-live edit instance adopts the candidate as
 *   the new baseline (dirty clears, the badge flips OWNER SET in the caller) and signals close
 *   via the PROMPT path's close callback ([EditorSaveAdoption.closeEditor]) — the in-editor
 *   SAVE passes none, per the owner's 2026-11-13 SAVE-close ruling (a landed in-editor save
 *   keeps the overlay open; only the prompt's save-and-close path closes); the
 *   CUE edit passes through untouched (Story 8.5 — the cue write is still to come, or landed as
 *   its own part of the two-part save);
 * - a [OwnerDocumentOutcome.Saved] against a REPLACED edit instance (an interim primitive press
 *   made a newer state while the save ran) keeps that newer state — the landed save must never
 *   adopt over it — and asks for a second save;
 * - every [OwnerDocumentOutcome.Rejected] reason and [OwnerDocumentOutcome.Discarded] keep the
 *   edits retained with their booth-voice retry line (never close, never adopt).
 *
 * Story 8.5: `outcome == null` means the guarded write THREW (a dead store, a cancelled
 * transaction) — the per-part retry line, edits retained, never close.
 *
 * @param edit the edit state captured at save launch (the request's source).
 * @param outcome the guarded write's outcome, or `null` when the write threw.
 * @param sessionUnchanged `true` when the editor session that launched the save is still the
 *   live one (App compares its [editorTrack]-equivalent session token by identity).
 * @param sameEditInstance `true` when the live edit state is still the instance the save was
 *   built from (App compares by reference — every primitive press builds a new instance).
 */
data class EditorSaveAdoption(
    /** The next edit state, or `null` to keep the live one untouched. */
    val nextEdit: EditorEditState?,
    /** The booth-voice status line, or `null` when the dead session skips all handling. */
    val statusLine: String?,
    /** Whether the caller runs its close callback (the prompt's save-and-close path). */
    val closeEditor: Boolean,
)

/** Story 8.5: the shared booth-voice lines the grid part, the cue part and the composition all speak (one source, no drift). */
internal const val EDITOR_GRID_SAVED_LINE = "Grid calibrated — applies on the track's next load."
internal const val EDITOR_CUE_SAVED_LINE = "Cue saved — applies on the track's next load."
internal const val EDITOR_GRID_AND_CUE_SAVED_LINE = "Grid and cue saved — applies on the track's next load."
internal const val EDITOR_SAVE_NEWER_EDITS_LINE = "Saved — newer edits kept, save again to include them."
internal const val EDITOR_INTERVAL_BOUND_LINE = "That interval is outside the two percent stretch bound."
internal const val EDITOR_NO_EFFECTIVE_GRID_LINE = "This track's grid is gone — re-analyze it first."
internal const val EDITOR_MALFORMED_REQUEST_LINE = "That calibration can't be applied — adjust it and save again."
internal const val EDITOR_DISCARDED_LINE = "The track changed while saving — try again."
internal const val EDITOR_SAVE_GRID_THREW_LINE = "Couldn't save the calibration — try again."
internal const val EDITOR_SAVE_CUE_THREW_LINE = "Couldn't save the cue — try again."

fun editorSaveAdoption(
    edit: EditorEditState,
    outcome: OwnerDocumentOutcome?,
    sessionUnchanged: Boolean,
    sameEditInstance: Boolean,
): EditorSaveAdoption {
    if (!sessionUnchanged) return EditorSaveAdoption(nextEdit = null, statusLine = null, closeEditor = false)
    return when (outcome) {
        is OwnerDocumentOutcome.Saved ->
            if (sameEditInstance) {
                EditorSaveAdoption(
                    nextEdit = edit.adoptedGridBaseline(),
                    statusLine = EDITOR_GRID_SAVED_LINE,
                    closeEditor = true,
                )
            } else {
                EditorSaveAdoption(
                    nextEdit = null,
                    statusLine = EDITOR_SAVE_NEWER_EDITS_LINE,
                    closeEditor = false,
                )
            }
        is OwnerDocumentOutcome.Rejected -> EditorSaveAdoption(
            nextEdit = null,
            statusLine = when (outcome.reason) {
                OwnerDocumentOutcome.Rejected.Reason.INTERVAL_BOUND ->
                    EDITOR_INTERVAL_BOUND_LINE
                OwnerDocumentOutcome.Rejected.Reason.NO_EFFECTIVE_GRID ->
                    EDITOR_NO_EFFECTIVE_GRID_LINE
                OwnerDocumentOutcome.Rejected.Reason.MALFORMED_REQUEST ->
                    EDITOR_MALFORMED_REQUEST_LINE
                // A cue-only rejection reason: unreachable from a calibration save — the real
                // cue line (Story 8.5), never a calibration placeholder.
                OwnerDocumentOutcome.Rejected.Reason.PRE_ANCHOR ->
                    EDITOR_CUE_PRE_ANCHOR_LINE
            },
            closeEditor = false,
        )
        OwnerDocumentOutcome.Discarded -> EditorSaveAdoption(
            nextEdit = null,
            statusLine = EDITOR_DISCARDED_LINE,
            closeEditor = false,
        )
        // Story 8.5: the write itself threw — the per-part retry line, edits retained.
        null -> EditorSaveAdoption(
            nextEdit = null,
            statusLine = EDITOR_SAVE_GRID_THREW_LINE,
            closeEditor = false,
        )
    }
}

/**
 * Story 8.5 (the [editorSaveAdoption] sibling): the CUE write's per-outcome adoption, pure and
 * unit-tested — the same rules against the cue edit's parts:
 *
 * - a [OwnerDocumentOutcome.Saved] against the STILL-live cue edit adopts the effective cue as
 *   the new saved baseline (the pending edit clears; a landed clear adopts the absent baseline)
 *   and signals close via the PROMPT path's close callback — the in-editor SAVE passes none,
 *   per the owner's 2026-11-13 SAVE-close ruling (a landed in-editor save keeps the overlay
 *   open; only the prompt's save-and-close path closes);
 * - a [OwnerDocumentOutcome.Saved] against a REPLACED cue edit keeps the newer edit and asks for
 *   a second save (the landed write must never adopt over it);
 * - every [OwnerDocumentOutcome.Rejected] reason and [OwnerDocumentOutcome.Discarded] keep the
 *   cue edit with its booth-voice line (the cue edit is retained — the owner can re-set it);
 * - `outcome == null` (the write threw) surfaces the per-part retry line.
 *
 * The dead-session skip is total (the [editorSaveAdoption] precedent).
 */
fun editorCueSaveAdoption(
    edit: EditorEditState,
    outcome: OwnerDocumentOutcome?,
    sessionUnchanged: Boolean,
    sameEditInstance: Boolean,
): EditorSaveAdoption {
    if (!sessionUnchanged) return EditorSaveAdoption(nextEdit = null, statusLine = null, closeEditor = false)
    return when (outcome) {
        is OwnerDocumentOutcome.Saved ->
            if (sameEditInstance) {
                EditorSaveAdoption(
                    nextEdit = edit.adoptedCueBaseline(),
                    statusLine = EDITOR_CUE_SAVED_LINE,
                    closeEditor = true,
                )
            } else {
                EditorSaveAdoption(
                    nextEdit = null,
                    statusLine = EDITOR_SAVE_NEWER_EDITS_LINE,
                    closeEditor = false,
                )
            }
        is OwnerDocumentOutcome.Rejected -> EditorSaveAdoption(
            nextEdit = null,
            statusLine = when (outcome.reason) {
                // The exact frame sits before the Effective Grid's anchor at write time — the
                // lattice lock (AD-30). The cue edit is retained; the owner re-sets it.
                OwnerDocumentOutcome.Rejected.Reason.PRE_ANCHOR ->
                    EDITOR_CUE_PRE_ANCHOR_LINE
                OwnerDocumentOutcome.Rejected.Reason.NO_EFFECTIVE_GRID ->
                    EDITOR_NO_EFFECTIVE_GRID_LINE
                // Calibration-only reasons: unreachable from a cue write (fail closed, honest line).
                OwnerDocumentOutcome.Rejected.Reason.INTERVAL_BOUND ->
                    EDITOR_INTERVAL_BOUND_LINE
                OwnerDocumentOutcome.Rejected.Reason.MALFORMED_REQUEST ->
                    EDITOR_MALFORMED_REQUEST_LINE
            },
            closeEditor = false,
        )
        OwnerDocumentOutcome.Discarded -> EditorSaveAdoption(
            nextEdit = null,
            statusLine = EDITOR_DISCARDED_LINE,
            closeEditor = false,
        )
        null -> EditorSaveAdoption(
            nextEdit = null,
            statusLine = EDITOR_SAVE_CUE_THREW_LINE,
            closeEditor = false,
        )
    }
}

/**
 * Story 8.5 (Design Note): the two-part SAVE's composed outcome — pure and unit-tested, the
 * [editorSaveAdoption]/[editorCueSaveAdoption] pair composed. The grid part runs FIRST (the cue
 * write's internal snap must see the post-calibration row); the cue part runs after (App skips
 * it when the grid part met newer edits — the I/O matrix's skip). The composition rule:
 *
 * - close only when every dirty part LANDED (a failed part keeps its edits and the editor open);
 * - the GRID part's line wins on its failure (the cue part's line is suppressed — the owner
 *   learns why the grid didn't land first);
 * - a landed part adopts its baseline even when the other part failed (symmetric with the rule
 *   above);
 * - both parts landing speak the combined line ("Grid and cue saved — …") and close;
 * - the interim-instance rule spans both parts: a landed write must never adopt over a REPLACED
 *   edit instance — the newer edits stay and ask for a second save (the 8.3 rule, now across
 *   both parts); a part that RAN AND FAILED keeps its own line in that branch (the grid part
 *   over the cue part, the line priority below);
 * - the badge counters ([EditorSaveComposition.gridLanded]/[cueLanded]) reflect the DB truth
 *   even when an adoption was suppressed.
 *
 * @param edit the edit state captured at save launch (both parts' requests were built from it).
 * @param sessionUnchanged `true` when the editor session that launched the save is still live.
 * @param sameEditInstance `true` when the live edit state is still the captured instance AT
 *   COMPOSE TIME (after both writes settled — one check covers both parts).
 * @param gridRan whether the grid write ran (the captured grid was dirty).
 * @param gridOutcome the grid write's outcome, or `null` when it threw (or didn't run).
 * @param cueRan whether the cue write ran (the captured cue was dirty and not skipped).
 * @param cueOutcome the cue write's outcome, or `null` when it threw (or didn't run).
 */
data class EditorSaveComposition(
    /** The composed next edit state (every landed part's baseline adopted), or `null` to keep the live one. */
    val nextEdit: EditorEditState?,
    /** The composed booth-voice status line, or `null` when the dead session skips all handling. */
    val statusLine: String?,
    /** Whether the caller closes the editor (only when every dirty part landed). */
    val closeEditor: Boolean,
    /** The grid write LANDED — the badge's grid half counts it. */
    val gridLanded: Boolean,
    /** The cue write LANDED (a save or a clear) — the badge's cue half counts it. */
    val cueLanded: Boolean,
)

fun editorComposeSaveOutcome(
    edit: EditorEditState,
    sessionUnchanged: Boolean,
    sameEditInstance: Boolean,
    gridRan: Boolean,
    gridOutcome: OwnerDocumentOutcome?,
    cueRan: Boolean,
    cueOutcome: OwnerDocumentOutcome?,
): EditorSaveComposition {
    if (!sessionUnchanged) {
        return EditorSaveComposition(null, null, closeEditor = false, gridLanded = false, cueLanded = false)
    }
    if (!gridRan && !cueRan) {
        return EditorSaveComposition(null, null, closeEditor = false, gridLanded = false, cueLanded = false)
    }
    val gridPart = if (gridRan) editorSaveAdoption(edit, gridOutcome, sessionUnchanged, sameEditInstance) else null
    val cuePart = if (cueRan) editorCueSaveAdoption(edit, cueOutcome, sessionUnchanged, sameEditInstance) else null
    val gridLanded = gridRan && gridOutcome is OwnerDocumentOutcome.Saved
    val cueLanded = cueRan && cueOutcome is OwnerDocumentOutcome.Saved
    // The interim-instance rule across both parts: a landed write never adopts over newer edits.
    if (!sameEditInstance && (gridLanded || cueLanded)) {
        // A part that RAN AND FAILED has nothing landed from it, so its own booth-voice line
        // wins over the newer-edits line (the compose's line priority: the grid part over the
        // cue part) — the owner learns why the failed part didn't land, not a misleading "newer
        // edits kept". When no ran part failed, the shared line stands (the branch requires at
        // least one landed part, so both-failed never reaches it).
        val statusLine = when {
            gridRan && !gridLanded -> gridPart!!.statusLine
            cueRan && !cueLanded -> cuePart!!.statusLine
            else -> EDITOR_SAVE_NEWER_EDITS_LINE
        }
        return EditorSaveComposition(
            nextEdit = null,
            statusLine = statusLine,
            closeEditor = false,
            gridLanded = gridLanded,
            cueLanded = cueLanded,
        )
    }
    // Adopt: every landed part moves its baseline onto the captured edit; failed parts keep theirs.
    var next = edit
    if (gridLanded) next = next.adoptedGridBaseline()
    if (cueLanded) next = next.adoptedCueBaseline()
    val nextEdit = if (gridLanded || cueLanded) next else null
    // Lines: the grid part's line wins on its failure; both landed speak the combined line;
    // the single remaining landed part speaks its own line.
    val statusLine = when {
        gridPart != null && !gridLanded -> gridPart.statusLine
        gridLanded && cueLanded -> EDITOR_GRID_AND_CUE_SAVED_LINE
        cuePart != null && !cueLanded -> cuePart.statusLine
        gridLanded -> gridPart!!.statusLine
        else -> cuePart!!.statusLine
    }
    // Close only when every dirty part landed (a part that didn't run was not dirty).
    val closeEditor = (gridPart == null || gridLanded) && (cuePart == null || cueLanded)
    return EditorSaveComposition(nextEdit, statusLine, closeEditor, gridLanded, cueLanded)
}

/**
 * Story 8.3 (review 2026-11-11 (t)): the audition's transient grid — the UNSAVED in-editor grid
 * rides the load as a one-generation AD-29 transient ONLY while unsaved edits exist; a clean
 * editor passes none (the normal Effective-Grid resolution covers it, keeping uncalibrated
 * loads byte-identical). Pure and unit-tested (the transient-only-when-dirty rule).
 */
fun editorTransientGrid(edit: EditorEditState, dirty: Boolean): BeatGrid? =
    if (dirty) BeatGrid(edit.candidateAnchorFrame, edit.candidateIntervalFrames) else null

/**
 * Story 8.3 (UX-DR33): the AUDITION deck policy, evaluated at press time from the live mixer
 * state — a free deck (DECK_1 then DECK_2) if one exists, else the deck already holding the
 * track, else DECK_1. A merely-PLAYING target confirms first ([NeedsConfirm]); everything else
 * auditions directly ([Direct]).
 */
sealed interface EditorAuditionPlan {
    /** Play now on this deck — a free deck, or a target that is not PLAYING. */
    data class Direct(val deckId: DeckId) : EditorAuditionPlan

    /** A merely-PLAYING target deck — confirm before restarting it (UX-DR33). */
    data class NeedsConfirm(val deckId: DeckId, val holdsThisTrack: Boolean) : EditorAuditionPlan
}

fun editorAuditionPlan(deck1: DeckState?, deck2: DeckState?, trackId: Long): EditorAuditionPlan {
    if (deck1?.nowPlayingTrackId == null) return auditionPlanFor(DeckId.DECK_1, deck1, trackId)
    if (deck2?.nowPlayingTrackId == null) return auditionPlanFor(DeckId.DECK_2, deck2, trackId)
    val holding = when {
        deck1.nowPlayingTrackId == trackId -> DeckId.DECK_1
        deck2.nowPlayingTrackId == trackId -> DeckId.DECK_2
        else -> DeckId.DECK_1
    }
    return auditionPlanFor(holding, if (holding == DeckId.DECK_1) deck1 else deck2, trackId)
}

private fun auditionPlanFor(deckId: DeckId, deck: DeckState?, trackId: Long): EditorAuditionPlan =
    if (deck?.transportState == DeckTransportState.PLAYING) {
        EditorAuditionPlan.NeedsConfirm(deckId, deck.nowPlayingTrackId == trackId)
    } else {
        EditorAuditionPlan.Direct(deckId)
    }

/**
 * Story 8.3: the UX-DR33 confirm copy — accurate about what the audition will do. Review loop 1
 * (G3): [origin] names where the audition starts — the default "cursor" wording for the audition
 * row, "the selected suggestion" for a Suggest chip's tap (no cursor was placed).
 */
fun editorAuditionConfirmCopy(deckId: DeckId, holdsThisTrack: Boolean, origin: String = "cursor"): String {
    val deckName = if (deckId == DeckId.DECK_1) "Deck 1" else "Deck 2"
    return if (holdsThisTrack) {
        "$deckName will restart at the $origin."
    } else {
        "Auditioning replaces $deckName's current track."
    }
}
