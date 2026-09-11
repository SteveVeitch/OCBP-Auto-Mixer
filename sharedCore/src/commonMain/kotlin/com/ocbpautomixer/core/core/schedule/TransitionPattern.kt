package com.ocbpautomixer.core.core.schedule

/**
 * A reusable MIX PATTERN (transition style) for the auto-DJ engine: given a committed transition
 * start ([startBoundaryFrame], the PLAYING deck's audible-space frame the mix begins on) and the
 * window length ([windowFrames]), produce the ordered phases that shape the whole mix.
 *
 * Patterns own the *shape* only — boundary selection, pre-roll, tempo lock, and the enforcement of
 * AD-4/AD-3 remain the planner/controller's. A pattern is pure arithmetic over the two frames it
 * is handed (commonMain-pure, AD-18) and must be safe to call at every arm; instances are
 * stateless singletons.
 *
 * Adding a new pattern is the whole point of this interface: implement [TransitionPattern],
 * register it in the [TransitionPatternRegistry] (extending the random rotation), and the engine
 * picks it — no caller changes. See `EasedCrossfadePattern`/`BassSwapPattern` for the two shipped
 * shapes.
 *
 * **Phase contract (built by [buildPhases]):**
 * - Phase 0 starts at [startBoundaryFrame] = StartBoundaryFrame argument.
 * - Each phase N > 0 starts at phase N-1's `outgoing.endFrame` — phases tile the window back-to-back.
 * - The final phase's `outgoing.endFrame` <= `startBoundaryFrame + windowFrames`.
 * - The incoming ramps live in the INCOMING deck's OWN frame space, counted from frame 0
 *   (unshifted; the controller shifts them by the pre-roll).
 * - The controller stops the outgoing deck exactly when the final phase's outgoing ramp completes,
 *   so a pattern must take the playing deck all the way to silence by the end of its last phase.
 */
interface TransitionPattern {
    /** Stable machine id (e.g. `"bass-swap"`) — persisted/audited, never user-facing. */
    val id: String

    /** Short human label (e.g. "Bass Swap") for surfaces that want to disclose the mix style. */
    val displayName: String

    /**
     * Builds the ordered phases for one mix. Must match the phase contract above; in particular
     * the closing phase must end the outgoing gain at silence (0f).
     */
    fun buildPhases(startBoundaryFrame: Long, windowFrames: Long): List<TransitionPhase>
}