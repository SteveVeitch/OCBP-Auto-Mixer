package com.ocbpautomixer.core.core.schedule

import com.ocbpautomixer.core.analysis.BeatGrid
import kotlin.math.round

/**
 * Story 3.2, Task 1 — pure musical-position math over a [BeatGrid] and the deck's committed tempo
 * (AD-20: every conversion is frames-on-the-master-clock; never wall-clock). Zero platform
 * dependencies (`commonMain`-pure, AD-18): plain arithmetic only, no clock, no I/O, no state.
 *
 * Single-lane discipline (Story 2.4 AC-5 style): ALL bar-boundary/phase derivation in the codebase
 * goes through this object, anchored to the grid's own [BeatGrid.startFrame] — no second anchor
 * derivation may exist anywhere else.
 *
 * **Bar = [BEATS_PER_BAR] beats (4/4 assumption).** No planning doc pins a time signature (checked
 * prd.md, addendum.md, ARCHITECTURE-SPINE.md, epics.md); the beat grid itself is meter-free (a pure
 * BPM function, Story 2.11). 4/4 is the DJ-standard default for this app's DnB-dominant library,
 * expressed as this one named constant and tunable later — deliberately NOT a time-signature field
 * on any type (AD-10's degradation philosophy: derived, not stored).
 *
 * **Committed-tempo scaling:** a grid's [BeatGrid.intervalFrames] is derived at the track's NATIVE
 * BPM (Story 2.11); the committed tempo scales it ([effectiveBeatIntervalFrames]). Pre-SoundTouch
 * (Story 3.4) a user-moved tempo has no audible effect, so boundaries computed with a non-default
 * tempo intentionally diverge from unscaled audible playback until 3.4 wires the stretch — the math
 * is already correct for the moment it lands. Do not "fix" this by ignoring tempo.
 */
object BarPhaseMath {
    /** Musical boundaries share the committed grid's rounded beat-spacing lane. */
    fun sourceGridBoundaryToAudible(sourceFrame: Long, grid: BeatGrid, tempo: Float): Long? {
        if (sourceFrame < grid.startFrame || grid.startFrame < 0L || grid.intervalFrames <= 0L ||
            (sourceFrame - grid.startFrame) % grid.intervalFrames != 0L) return null
        val beat = effectiveBeatIntervalFrames(grid, tempo)
        val anchor = audibleAnchorFrames(grid, tempo)
        val index = (sourceFrame - grid.startFrame) / grid.intervalFrames
        if (beat <= 0L || anchor < 0L || index > (Long.MAX_VALUE - anchor) / beat) return null
        return anchor + index * beat
    }

    /** Source -> post-stretch tape coordinate. AD-25's bend is already integrated into
     * audiblePositionFrames by the consumer (the counter advances by actual tape consumption),
     * so subtracting an accumulated jog shift here would apply it twice. */
    fun sourceToAudibleFrame(sourceFrame: Long, tempo: Float): Long? {
        if (sourceFrame < 0L || !tempo.isFinite() || tempo <= 0f) return null
        val target = sourceFrame.toDouble() / tempo.toDouble()
        if (!target.isFinite() || target >= Long.MAX_VALUE.toDouble()) return null
        return round(target).toLong()
    }

    /** Beats per bar (4/4 assumption — see class KDoc). The only place this number exists. */
    const val BEATS_PER_BAR = 4

    /**
     * The grid's beat interval scaled by the committed [tempo], in master-clock frames:
     * [BeatGrid.intervalFrames] / [tempo], ROUNDED (the same rounding lane as
     * [BeatGrid.fromBpm], so truncation bias can never compound into grid drift).
     *
     * Fail-closed to `0L` when the grid is empty ([BeatGrid.intervalFrames] `<= 0`) or
     * [tempo] is not strictly positive (`!(tempo > 0f)` also catches NaN — the same
     * NaN-tightened guard style as [BeatGrid.fromBpm]).
     */
    fun effectiveBeatIntervalFrames(grid: BeatGrid, tempo: Float): Long {
        if (grid.intervalFrames <= 0L || !(tempo > 0f)) return 0L
        return round(grid.intervalFrames.toDouble() / tempo).toLong()
    }

    /**
     * The grid's measured phase anchor ([BeatGrid.startFrame], SOURCE-frame space — Story 2.11 keeps
     * the grid on the track's native axis) expressed in AUDIBLE master-clock frames at the committed
     * [tempo]: consuming S source frames yields S/t output frames, so the on-beat anchor sits at
     * `startFrame / tempo`. Identity (returns [BeatGrid.startFrame] exactly) when there is no phase
     * to scale (`startFrame <= 0`), [tempo] is degenerate, or [tempo] is exactly `1f` (the division
     * is then exact anyway). Code review 2026-09-10 (decision D2): the anchor must ride the SAME
     * tempo division as [effectiveBeatIntervalFrames] — an unscaled source anchor amid tempo-scaled
     * spacings was, at locked-tempo != 1, a `startFrame·(t−1)/t`-frame audible misalignment of every
     * boundary that flows through this lane.
     */
    fun audibleAnchorFrames(grid: BeatGrid, tempo: Float): Long {
        if (grid.startFrame <= 0L || !(tempo > 0f) || tempo == 1f) return grid.startFrame
        return round(grid.startFrame.toDouble() / tempo).toLong()
    }

    /**
     * The next [count] bar-boundary frames at or after [fromFrameInclusive], anchored to the
     * grid's phase ([BeatGrid.startFrame] plus whole multiples of one bar).
     *
     * A boundary exactly ON [fromFrameInclusive] is included ("at or after"); a boundary strictly
     * inside the bar containing [fromFrameInclusive] is not — the first result is that bar's END.
     * Results are strictly increasing and every value is `>=` [fromFrameInclusive]. Returns an
     * empty list when the grid is empty (interval `<= 0`, including the fail-closed tempo cases of
     * [effectiveBeatIntervalFrames]) or [count] `<= 0`.
     */
    fun nextBarBoundaries(grid: BeatGrid, tempo: Float, fromFrameInclusive: Long, count: Int): List<Long> {
        val beatInterval = effectiveBeatIntervalFrames(grid, tempo)
        // Fail closed before multiplying: a degenerate tempo (e.g. 1e-30f) saturates the division
        // to Long.MAX_VALUE, and barFrames = interval * BEATS_PER_BAR would wrap negative —
        // producing decreasing "boundaries" instead of the empty-list contract.
        if (beatInterval <= 0L || beatInterval > Long.MAX_VALUE / BEATS_PER_BAR || count <= 0) return emptyList()
        val barFrames = beatInterval * BEATS_PER_BAR
        // The ANCHOR is tempo-scaled into audible space too ([audibleAnchorFrames]) so k=0 sits
        // at the audible downbeat, matching the tempo-scaled spacing (single lane).
        val anchor = audibleAnchorFrames(grid, tempo)
        // Smallest k >= 0 with anchor + k*barFrames >= fromFrameInclusive. ceil-div over
        // non-negative values only (offset <= 0 means the anchor itself is the first boundary),
        // so plain integer arithmetic is exact with no floating point involved.
        val offset = fromFrameInclusive - anchor
        val firstK = if (offset <= 0L) 0L else (offset + barFrames - 1) / barFrames
        return List(count) { i -> anchor + (firstK + i) * barFrames }
    }

    /**
     * Position within the current bar as `0f..<1f`, or `null` when the grid is empty /
     * fail-closed or [frame] is before [BeatGrid.startFrame] (before the anchor there is no
     * phase). Pure arithmetic over the same anchor as [nextBarBoundaries] — no second anchor
     * derivation exists (single-lane discipline).
     */
    fun barPhase(grid: BeatGrid, tempo: Float, frame: Long): Float? {
        val beatInterval = effectiveBeatIntervalFrames(grid, tempo)
        // Same overflow guard as [nextBarBoundaries]: a saturated interval would make barFrames
        // wrap negative and the modulo yield an out-of-contract (negative) phase.
        if (beatInterval <= 0L || beatInterval > Long.MAX_VALUE / BEATS_PER_BAR) return null
        val barFrames = beatInterval * BEATS_PER_BAR
        // Same tempo-scaled audible anchor as [nextBarBoundaries] — before it there is no phase.
        val anchor = audibleAnchorFrames(grid, tempo)
        if (frame < anchor) return null
        val withinBar = (frame - anchor) % barFrames
        return (withinBar.toDouble() / barFrames).toFloat()
    }
}
