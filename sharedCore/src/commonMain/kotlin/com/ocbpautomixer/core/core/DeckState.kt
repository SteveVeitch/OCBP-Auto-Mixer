package com.ocbpautomixer.core.core

import com.ocbpautomixer.core.audio.DeckTransportState

/**
 * One deck's full authoritative state (Story 2.5, AD-3/AD-4/AD-21). Reuses the existing
 * [DeckTransportState] enum from Story 2.3 rather than redefining it.
 *
 * [gain] (AD-21's per-deck gain node), [tempo], and [jogPhaseOffset] (Story 2.8's controls) are
 * seeded fields only — no [com.ocbpautomixer.core.core.Command] in this story ever changes them;
 * they exist purely so this shape is final and Stories 2.7/2.8/2.9/3.4 don't need to reshape it
 * later. [automationEngaged] defaults every [ControlId] to `false` — no automation exists yet.
 */
data class DeckState(
    val id: DeckId,
    val transportState: DeckTransportState = DeckTransportState.STOPPED,
    val nowPlayingTrackId: Long? = null,
    val nowPlayingTitle: String? = null,
    val statusMessage: String = "",
    val eq: EqState = EqState(),
    val volume: Float = 1.0f,
    val gain: Float = 1.0f,
    val tempo: Float = 1.0f,
    val jogPhaseOffset: Float = 0f,
    val automationEngaged: Map<ControlId, Boolean> = ControlId.entries.associateWith { false },
    /**
     * Decode-ahead playback position, in 48 kHz output frames (Story 2.9, FR-2.2/AC-3). An
     * honest, documented proxy for decode-ahead progress — NOT true audible playback position
     * (AD-13's decode-ahead margin means the ring buffer runs measurably ahead of what is
     * actually sounding). Mirrors `Deck.positionFrames`'s own KDoc.
     */
    val positionFrames: Long = 0,
    /** Track total duration in 48 kHz output frames. `-1` = duration unknown, not a zero-length track — mirrors `TrackDecoder.totalFrames()`'s own convention. */
    val totalFrames: Long = -1,
)
