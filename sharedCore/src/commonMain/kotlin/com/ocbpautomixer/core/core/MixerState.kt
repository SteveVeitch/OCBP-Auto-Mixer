package com.ocbpautomixer.core.core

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
data class MixerState(
    val decks: Map<DeckId, DeckState> = DeckId.entries.associateWith { DeckState(id = it) },
    val crossfader: Float = 0.5f,
    val masterVolume: Float = 1.0f,
)
