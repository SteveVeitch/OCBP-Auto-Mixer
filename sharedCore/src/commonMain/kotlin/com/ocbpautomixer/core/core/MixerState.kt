package com.ocbpautomixer.core.core

import kotlinx.serialization.Serializable

/**
 * The single authoritative mixer state (Story 2.5, AD-3): "one MixerState owned by the engine
 * core; all user input and automation emit commands into one action pipeline; a single reducer
 * applies them; UI is a pure projection." Both [DeckId.DECK_1] and [DeckId.DECK_2] are present
 * from the initial state — see [DeckId]'s KDoc for why only DECK_1 has a live engine behind it
 * this story.
 *
 * Crossfader/master volume have no per-control automation-engaged flag (AD-21: neither is ever
 * automated — crossfader is user-only per-deck-gain-drives-the-envelope-instead, master volume is
 * explicitly user-only).
 */
@Serializable
data class MixerState(
    val decks: Map<DeckId, DeckState> = DeckId.entries.associateWith { DeckState(id = it) },
    val crossfader: Float = 0.5f,
    val masterVolume: Float = 1.0f,
    /**
     * FR-3.5: the mix window for UPCOMING transitions (Story 3.4) — global user preference,
     * defaulting to [Command.DEFAULT_MIX_WINDOW_BARS] (8 bars, ~10–12s at 174 BPM). Transition
     * envelopes are computed at arm time from this value, so changing it applies to future
     * transitions only, never retroactively.
     */
    val mixWindowBars: Int = Command.DEFAULT_MIX_WINDOW_BARS,

    /**
     * Story 3.5 (FR-4.1, AD-2): when `true`, the auto-DJ loop continues after each transition
     * completes — the control thread immediately begins the next mix cycle on the opposite deck.
     * Set to `true` when the user starts a set via library pick; set to `false` when the user
     * explicitly stops both decks or the session ends. NOT toggled by individual play/pause on
     * one deck, EQ/tempo/jog adjustments, or skip/force — user input wins per control (AD-4)
     * without cancelling the loop.
     */
    val autoDjEngaged: Boolean = false,
)
