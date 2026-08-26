package com.ocbpautomixer.core.core

import kotlinx.serialization.Serializable

/**
 * Identifies a physical deck slot in [MixerState] (Story 2.5, AD-3). Both slots exist in
 * [MixerState] from the initial state onward, seeding the two-deck shape FR-2.1 ultimately
 * needs — only [DECK_1] has a live `Deck`/audio-engine instance wired behind it this story (see
 * `MixerController`'s KDoc); [DECK_2]'s [DeckState] simply stays at its idle default until a
 * future story constructs a second live `Deck`.
 */
@Serializable
enum class DeckId {
    DECK_1,
    DECK_2,
}

/** Story 3.6: returns the other deck in a two-deck system. */
fun DeckId.other(): DeckId = when (this) {
    DeckId.DECK_1 -> DeckId.DECK_2
    DeckId.DECK_2 -> DeckId.DECK_1
}
