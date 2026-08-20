package com.ocbpautomixer.core.audio

import com.ocbpautomixer.core.core.DeckId

/**
 * One deck's committed schedule segment (Story 3.2, Task 2): the frame-position targets the
 * control side has committed for this deck, plus the bookkeeping that keeps render-side
 * completion indices consistent across republishes.
 *
 * @param baseCompletedTargets the deck's [AudioEnginePort.completedScheduleTargets] counter value
 *   at commit time. Targets in [barTargetFrames] correspond to counter values
 *   `baseCompletedTargets + 1 .. baseCompletedTargets + barTargetFrames.size`, so a republish
 *   never resets or double-counts the render-side counter (Story 3.2, Task 3).
 * @param barTargetFrames sorted, strictly-increasing bar-boundary target frames. **Timeline
 *   contract (the invariant that matters):** targets are committed in AUDIBLE-POSITION space —
 *   the same per-deck timeline [AudioEnginePort.audiblePositionFrames] advances and the one
 *   timeline render-side evaluation closes slots against (`audible >= target`, like-for-like).
 *   Story 3.2's Dev Notes explicitly picked this over expressing targets on the global
 *   [AudioEnginePort.currentFrame] master-clock timeline: it is self-consistent, immune to
 *   `currentFrame()` drift between publish and evaluation, and closure then compares the two
 *   numbers it actually has. The master clock still owns ALL timing (AD-20) — the boundaries are
 *   derived from the beat grid + committed tempo by `BarPhaseMath` (frames, never wall-clock);
 *   they are merely *indexed* by the deck's audible position so reset semantics line up
 *   ([clearDecodedTrackSource] resets both the audible position and the completion counter).
 */
class DeckSchedule(
    val baseCompletedTargets: Int,
    val barTargetFrames: LongArray,
) {
    /**
     * [LongArray] breaks data-class equality, so equality/hashCode are overridden explicitly with
     * content semantics — without this, a structurally identical schedule would compare unequal
     * (or an identity-equality bug could fake a green test, Story 3.2 Task 2's stated caveat).
     */
    override fun equals(other: Any?): Boolean =
        other is DeckSchedule &&
            baseCompletedTargets == other.baseCompletedTargets &&
            barTargetFrames.contentEquals(other.barTargetFrames)

    override fun hashCode(): Int = 31 * baseCompletedTargets + barTargetFrames.contentHashCode()

    override fun toString(): String =
        "DeckSchedule(baseCompletedTargets=$baseCompletedTargets, barTargetFrames=${barTargetFrames.contentToString()})"
}

/**
 * The committed schedule carried inside [RenderSnapshot] (Story 3.2, Task 2) — the lock-free
 * publish channel from the control-side scheduler to the render side (AD-2: "evaluating a
 * committed schedule is not deciding"; the render side only reads and evaluates).
 *
 * **Instances are NEVER mutated after publish.** A republish swaps a fresh whole [RenderSnapshot]
 * through the existing [SnapshotHolder] atomic reference (lock-free by construction, AD-14); the
 * render side may still be reading the previous instance, which is exactly why mutation is
 * forbidden. Per-deck entries live in [decks]; a deck absent from the map has no committed
 * schedule (which is what publishing [NONE] means — e.g. analysis-pending per AD-8, or revoked
 * on stop/clear).
 */
data class MixSchedule(val decks: Map<DeckId, DeckSchedule>) {
    companion object {
        /** The empty schedule — no deck has committed targets. */
        val NONE = MixSchedule(emptyMap())
    }
}
