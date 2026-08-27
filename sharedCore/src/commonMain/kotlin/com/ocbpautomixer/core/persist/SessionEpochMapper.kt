package com.ocbpautomixer.core.persist

import com.ocbpautomixer.core.core.MixerState

/**
 * Story 4.1 (AD-5, AD-15, AD-20): the pure epoch re-anchor math that maps a persisted session
 * back onto a fresh process.
 *
 * **Epoch re-anchor contract (AD-5/AD-20):** the master frame clock resets to frame 0 on every
 * process start, so absolute frame counts from the previous process are meaningless. Progress is
 * instead stored as `EpochProgress.timeInCurrentTrackMs` (nullable current track) and converted
 * back to a per-track frame offset at the 48 kHz anchor (AD-15) on restore.
 *
 * Note the two frame notions here, kept distinct exactly as the rest of the codebase does:
 * - The *master frame clock* is a global monotonic counter (Story 2.1/AD-20) that always resets
 *   at process start — this helper never stores or restores it.
 * - `DeckState.positionFrames` is a *per-track decode-ahead progress* proxy (Story 2.9/AD-13
 *   semantics) — it IS the "how far into this track" value, so mapping `timeInCurrentTrackMs`
 *   onto it is the correct re-anchor for the deck carrying the current track.
 */
object SessionEpochMapper {

    /** 48 kHz output anchor (AD-15). */
    const val SAMPLE_RATE_HZ = 48_000L

    /** Converts wall-clock milliseconds to 48 kHz output frames. */
    fun msToFrames(ms: Long): Long = ms * SAMPLE_RATE_HZ / 1000L

    /** Converts 48 kHz output frames to wall-clock milliseconds. */
    fun framesToMs(frames: Long): Long = frames * 1000L / SAMPLE_RATE_HZ

    /**
     * Produces the restored [MixerState] for [snapshot], re-anchoring the deck that carries
     * [EpochProgress.currentTrackId]'s position onto `timeInCurrentTrackMs` (as a frame offset).
     *
     * When no current track is recorded (paused/stopped at snapshot time), the saved
     * [MixerState] is returned verbatim — there is nothing to re-anchor. A deck whose loaded
     * track differs from the recorded current track is left untouched (it was the freed/armed
     * or stopped deck of a mid-transition snapshot; its own position is restored as saved and
     * reconcile against the fresh timeline is the transition/arm machinery's job).
     */
    fun applyEpochReanchor(snapshot: SessionSnapshot): MixerState {
        val progress = snapshot.epochProgress
        val currentTrackId = progress.currentTrackId ?: return snapshot.mixerState
        val targetFrames = msToFrames(progress.timeInCurrentTrackMs)
        val decks = snapshot.mixerState.decks.mapValues { (_, deckState) ->
            if (deckState.nowPlayingTrackId == currentTrackId) {
                deckState.copy(positionFrames = targetFrames)
            } else {
                deckState
            }
        }
        return snapshot.mixerState.copy(decks = decks)
    }
}
