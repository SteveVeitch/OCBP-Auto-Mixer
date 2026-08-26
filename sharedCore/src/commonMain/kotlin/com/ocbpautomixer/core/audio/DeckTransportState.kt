package com.ocbpautomixer.core.audio

import kotlinx.serialization.Serializable

/** Seed deck transport state (Story 2.3) - see [Deck] KDoc for the Story 2.5 forward-reference. */
@Serializable
enum class DeckTransportState {
    PLAYING,
    PAUSED,
    STOPPED,
}
