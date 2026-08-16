package com.ocbpautomixer.core.core

/**
 * Identifies a physical deck slot in [MixerState] (Story 2.5, AD-3). Both slots exist in
 * [MixerState] from the initial state onward, seeding the two-deck shape FR-2.1 ultimately
 * needs — only [DECK_1] has a live `Deck`/audio-engine instance wired behind it this story (see
 * `MixerController`'s KDoc); [DECK_2]'s [DeckState] simply stays at its idle default until a
 * future story constructs a second live `Deck`.
 */
enum class DeckId {
    DECK_1,
    DECK_2,
}
