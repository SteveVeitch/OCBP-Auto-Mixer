package com.ocbpautomixer.core.core

import com.ocbpautomixer.core.audio.DeckTransportState

/**
 * The single, pure, total reducer (Story 2.5, AD-3): `reduce(state, command)` is the ONLY place
 * [MixerState] transitions happen. Exhaustive `when` over [Command] — a forgotten variant must be
 * a compile error, never a silent no-op.
 *
 * Faithfully ports the exact precedence rules `App.kt`'s pre-Story-2.5 poller +
 * `onTrackTap`/`onPlayPause`/`onStopDeck` already established (Stories 2.3/2.4) — see each
 * branch's KDoc reference back to the behavior it replicates.
 */
object MixerReducer {
    fun reduce(state: MixerState, command: Command): MixerState {
        // Story 2.7/2.9: MasterVolumeChanged/CrossfaderChanged are the global (deck-less)
        // commands in this vocabulary - branch on them FIRST, before deriving a deckId, since
        // every other command is deck-scoped and the deckIdOrNull() guard below would otherwise
        // silently no-op them.
        if (command is Command.MasterVolumeChanged) {
            return state.copy(masterVolume = command.value.coerceIn(0f, 1f))
        }
        if (command is Command.CrossfaderChanged) {
            return state.copy(crossfader = command.value.coerceIn(0f, 1f))
        }
        val deckId = command.deckIdOrNull() ?: return state
        val deck = state.decks[deckId] ?: return state
        val updatedDeck = when (command) {
            is Command.DeckTrackLoaded -> deck.copy(
                nowPlayingTrackId = command.trackId,
                nowPlayingTitle = command.title,
                statusMessage = "",
            )

            is Command.DeckPlaying -> deck.copy(transportState = DeckTransportState.PLAYING)

            is Command.DeckPaused -> deck.copy(transportState = DeckTransportState.PAUSED)

            is Command.DeckStopped -> deck.copy(
                transportState = DeckTransportState.STOPPED,
                nowPlayingTrackId = null,
                nowPlayingTitle = null,
                statusMessage = "",
            )

            is Command.DeckMessage -> deck.copy(statusMessage = command.message)

            is Command.DeckTransportSynced -> {
                // Mirrors the pre-Story-2.5 poller exactly: transportState always updates; EOS
                // only clears the now-playing identity if a track was actually loaded; lastError
                // only overwrites statusMessage when non-null (a null lastError must never clobber
                // an in-flight analyzing message or any other status text — Deck.lastError?.let{}'s
                // exact null-safe-call semantics). Story 2.9: positionFrames/totalFrames always
                // update unconditionally - they simply track whatever Deck reports each tick.
                var next = deck.copy(
                    transportState = command.transportState,
                    positionFrames = command.positionFrames,
                    totalFrames = command.totalFrames,
                )
                if (command.isAtEndOfStream && next.nowPlayingTrackId != null) {
                    next = next.copy(nowPlayingTrackId = null, nowPlayingTitle = null)
                }
                if (command.lastError != null) {
                    next = next.copy(statusMessage = command.lastError)
                }
                next
            }

            is Command.DeckAnalysisFinished -> {
                // Only touches statusMessage if it is still exactly the analyzing message - if
                // anything else changed it meanwhile (a newer load, a real playback error), this
                // is a complete no-op, matching `if (deckMessage == ANALYZING_MESSAGE) { ... }`.
                if (deck.statusMessage == Command.ANALYZING_MESSAGE) {
                    deck.copy(
                        statusMessage = if (command.succeeded) "" else Command.ANALYSIS_FAILED_MESSAGE,
                    )
                } else {
                    deck
                }
            }

            is Command.DeckEqChanged -> deck.copy(
                eq = deck.eq.with(command.band, command.value.coerceIn(0f, 1f)),
                automationEngaged = deck.automationEngaged + (command.band.controlId to !command.isUserInitiated),
            )

            is Command.EqAutomationResumed -> deck.copy(
                automationEngaged = deck.automationEngaged + (command.band.controlId to true),
            )

            is Command.MasterVolumeChanged -> deck // unreachable — intercepted by the early return above; kept for exhaustiveness.

            is Command.DeckTempoChanged -> deck.copy(
                tempo = command.value.coerceIn(Command.TEMPO_MIN, Command.TEMPO_MAX),
                automationEngaged = deck.automationEngaged + (ControlId.TEMPO to !command.isUserInitiated),
            )

            is Command.TempoAutomationResumed -> deck.copy(
                automationEngaged = deck.automationEngaged + (ControlId.TEMPO to true),
            )

            is Command.DeckJogNudged -> deck.copy(
                // Phase wraps cyclically into [0f, 1f) - a jog nudge past 1.0 wraps to just past
                // 0.0, matching a real jog wheel's continuous rotation (not clamped like
                // tempo/EQ). Double-modulo guards against Kotlin's `%` returning a negative result
                // for a negative delta.
                jogPhaseOffset = ((deck.jogPhaseOffset + command.delta) % 1f + 1f) % 1f,
                automationEngaged = deck.automationEngaged + (ControlId.PHASE to false),
            )

            is Command.PhaseAutomationResumed -> deck.copy(
                automationEngaged = deck.automationEngaged + (ControlId.PHASE to true),
            )

            is Command.CrossfaderChanged -> deck // unreachable — intercepted by the early return above; kept for exhaustiveness.
        }
        return state.copy(decks = state.decks + (deckId to updatedDeck))
    }

    private fun Command.deckIdOrNull(): DeckId? = when (this) {
        is Command.DeckTrackLoaded -> deckId
        is Command.DeckPlaying -> deckId
        is Command.DeckPaused -> deckId
        is Command.DeckStopped -> deckId
        is Command.DeckMessage -> deckId
        is Command.DeckTransportSynced -> deckId
        is Command.DeckAnalysisFinished -> deckId
        is Command.DeckEqChanged -> deckId
        is Command.EqAutomationResumed -> deckId
        is Command.MasterVolumeChanged -> null
        is Command.DeckTempoChanged -> deckId
        is Command.TempoAutomationResumed -> deckId
        is Command.DeckJogNudged -> deckId
        is Command.PhaseAutomationResumed -> deckId
        is Command.CrossfaderChanged -> null
    }
}
