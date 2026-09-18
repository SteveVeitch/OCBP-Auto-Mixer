package com.ocbpautomixer.core.audio

import kotlinx.serialization.Serializable

/** Seed deck transport state (Story 2.3) - see [Deck] KDoc for the Story 2.5 forward-reference. */
@Serializable
enum class DeckTransportState {
    PLAYING,
    PAUSED,
    /**
     * Story 3.12 (Decision A, architect Winston 2026-09-14): a deck loaded and decode-ahead
     * primed for a deferred auto-mix start, waiting at a boundary for the mix cycle to resume it
     * to [PLAYING]. Replaces the pre-3.12 `STOPPED` + private `Deck.primed` flag shim — the
     * armed candidate is already called "held" everywhere it exists; this promotes that to a
     * real, reported state so the 200 ms `DeckTransportSynced` mirror (AD-3) never has to lie
     * about a deck that is actually warmed and about to play. Serialized by name (additive —
     * `SessionSnapshot.schemaVersion` stays 1, no rev needed); a persisted `HELD` deck is
     * collapsed to [PAUSED] on restore ([com.ocbpautomixer.core.persist.SessionEpochMapper]) since
     * the live hold coroutine waiting on the master frame clock never survives a process restart.
     */
    HELD,
    STOPPED,
}
