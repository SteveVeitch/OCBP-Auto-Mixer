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
            // coerceIn is NaN-transparent; fail closed to unity (1f) on non-finite input (review
            // patch, Story 2.18 — a corrupt/NaN value must never reach the sample path).
            val value = if (command.value.isFinite()) command.value.coerceIn(0f, 1f) else 1f
            return state.copy(masterVolume = value)
        }
        if (command is Command.CrossfaderChanged) {
            // Same NaN fail-closed discipline; the conservative read of an undefined position is
            // the default equal-power center (the value a fresh MixerState ships with).
            val value = if (command.value.isFinite()) command.value.coerceIn(0f, 1f) else 0.5f
            return state.copy(crossfader = value)
        }
        // Story 3.4 (FR-3.5): third global command — snaps to the nearest allowed mix window
        // (defensive; the UI only ever offers allowed values) and touches no deck.
        if (command is Command.MixWindowChanged) {
            return state.copy(mixWindowBars = Command.nearestAllowedMixWindow(command.bars))
        }
        // Story 3.5 (FR-4.1): fourth global command — sets autoDjEngaged, touches no deck.
        if (command is Command.AutoDjEngagedChanged) {
            return state.copy(autoDjEngaged = command.engaged)
        }
        // Story 4.1 (AD-5): wholesale restore — replaces the entire state with the restored
        // snapshot's mixer state. Handled before the deckId guard since it is global.
        if (command is Command.SessionRestored) {
            // Code review 2026-09-03 (Story 3.9): a session persisted before an ALLOWED_MIX_WINDOW_
            // BARS change (e.g. the old [4,8,16] list) could carry a mixWindowBars value no longer
            // in the current list - a bare wholesale replace would leave no MixWindowChip showing
            // as selected (MixerScreen.kt's strict bars == selectedBars), breaking AD-3's
            // bidirectional true-state guarantee. Snap through the same normalization
            // MixWindowChanged already trusts, so a restored session is always representable.
            return command.mixerState.copy(
                mixWindowBars = Command.nearestAllowedMixWindow(command.mixerState.mixWindowBars),
            )
        }
        // Story 2.20 review (deck-switch affordance): aims the shared transport at [deckId] —
        // touches only the state-level override field, never any individual deck, so it is handled
        // before the deckId guard like the other global commands.
        if (command is Command.SelectTransportDeck) {
            return state.copy(transportTargetDeckId = command.deckId)
        }
        val deckId = command.deckIdOrNull() ?: return state
        val deck = state.decks[deckId] ?: return state
        val updatedDeck = when (command) {
            is Command.DeckTrackLoaded -> deck.copy(
                nowPlayingTrackId = command.trackId,
                nowPlayingTitle = command.title,
                // Story 2.20 (AC-1): same write-on-load lifecycle as nowPlayingTitle.
                nowPlayingArtist = command.artist,
                statusMessage = "",
                // Story 2.11 (Prep B): a fresh track starts analysis-less — a previous track's
                // resolved BPM/grid must never leak onto the newly-loaded one.
                bpm = null,
                beatGrid = null,
                // Parity gate 4.4 (T3.5 finding, task-7 fix): a freshly-loaded track always
                // starts at IDENTITY tempo. A stale non-identity ratio left on the deck by a
                // prior FR-2.5 auto-lock (auto-commit sets it AFTER this dispatch) or a manual
                // slider position would otherwise make the newly-loaded track play
                // time-stretched (audibly slow/fast) — surprising after a manual load. The
                // auto-DJ commit path re-applies its own lock via DeckTempoChanged afterwards.
                tempo = 1.0f,
                // Review patch 4.4-2026-09-01: a load is a hard hand-back of the control. The
                // auto-lock (DeckTempoChanged, isUserInitiated = false) sets ControlId.TEMPO's
                // automation-engaged flag true, and a manual load must not leave the fresh deck
                // claiming "tempo, automation engaged" (AD-3 true-state, UX-DR17/UX-DR13, UX-DR23)
                // while nothing drives the control. DeckTempoChanged will re-engage it on the path
                // that needs it (auto-commit at MixerController.kt:1068, restore-reconnect
                // re-applies the persisted lock since 4.4-2026-09-01). Clear the flag with the
                // identity reset.
                automationEngaged = deck.automationEngaged + (ControlId.TEMPO to false),
            )

            is Command.DeckPlaying -> deck.copy(transportState = DeckTransportState.PLAYING)

            is Command.DeckPaused -> deck.copy(transportState = DeckTransportState.PAUSED)

            is Command.DeckStopped -> deck.copy(
                transportState = DeckTransportState.STOPPED,
                nowPlayingTrackId = null,
                nowPlayingTitle = null,
                // Story 2.20 (AC-1): same clear-on-stop lifecycle as nowPlayingTitle.
                nowPlayingArtist = null,
                statusMessage = "",
                bpm = null,
                beatGrid = null,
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
                    next = next.copy(
                        nowPlayingTrackId = null,
                        nowPlayingTitle = null,
                        // Story 2.20 (AC-1): same clear-on-EOS lifecycle as nowPlayingTitle.
                        nowPlayingArtist = null,
                        // Story 2.11 (Prep B): natural end-of-stream also clears the resolved
                        // BPM/grid — the deck no longer carries any track.
                        bpm = null,
                        beatGrid = null,
                    )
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

            is Command.DeckAnalysisResolved -> {
                // Story 2.11 (Prep B) stale guard: only writes when the command's trackId is still
                // the deck's loaded track — a late arrival after track-switch/stop (cooperative
                // cancellation can't interrupt a blocking detectAndPersist mid-decode) or natural
                // end-of-stream (which does NOT cancel the analysis child at all) must never write
                // a BPM/grid onto a deck carrying no track or a different one. A matching trackId
                // writes unconditionally — a null bpm/beatGrid honestly clears (a track whose
                // analysis genuinely returned no BPM leaves them null, AC-1).
                if (deck.nowPlayingTrackId == command.trackId) {
                    deck.copy(bpm = command.bpm, beatGrid = command.beatGrid)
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

            is Command.MixWindowChanged -> deck // unreachable — intercepted by the early return above; kept for exhaustiveness.

            is Command.AutoDjEngagedChanged -> deck // unreachable — intercepted by the early return above; kept for exhaustiveness.

            is Command.SessionRestored -> deck // unreachable — intercepted by the early return above; kept for exhaustiveness.
        }
        // Story 2.20 (AC-5): lastActiveDeckId carries forward unchanged for every command except
        // DeckPlaying/DeckTrackLoaded, which set it to that command's own deckId - the two events
        // that make a deck "the one most recently made active" for the shared transport's
        // fallback resolution branch. Story 2.20 review (deck-switch affordance): the
        // transportTargetDeckId override is cleared when its deck is stopped or hits natural
        // end-of-stream, so a stale override can never re-assert itself on a later reload.
        val updatedState = state.copy(decks = state.decks + (deckId to updatedDeck))
        return when (command) {
            is Command.DeckPlaying, is Command.DeckTrackLoaded -> updatedState.copy(lastActiveDeckId = deckId)
            is Command.DeckStopped -> {
                if (state.transportTargetDeckId == deckId) updatedState.copy(transportTargetDeckId = null) else updatedState
            }
            is Command.DeckTransportSynced -> {
                // Natural end-of-stream empties the deck too, and on the Deck side it surfaces
                // through THIS command (transportState STOPPED) rather than always via
                // DeckStopped - so EOS must clear the override as well.
                if (command.isAtEndOfStream && state.transportTargetDeckId == deckId) {
                    updatedState.copy(transportTargetDeckId = null)
                } else {
                    updatedState
                }
            }
            else -> updatedState
        }
    }

    private fun Command.deckIdOrNull(): DeckId? = when (this) {
        is Command.DeckTrackLoaded -> deckId
        is Command.DeckPlaying -> deckId
        is Command.DeckPaused -> deckId
        is Command.DeckStopped -> deckId
        is Command.DeckMessage -> deckId
        is Command.DeckTransportSynced -> deckId
        is Command.DeckAnalysisFinished -> deckId
        is Command.DeckAnalysisResolved -> deckId
        is Command.DeckEqChanged -> deckId
        is Command.EqAutomationResumed -> deckId
        is Command.MasterVolumeChanged -> null
        is Command.DeckTempoChanged -> deckId
        is Command.TempoAutomationResumed -> deckId
        is Command.DeckJogNudged -> deckId
        is Command.PhaseAutomationResumed -> deckId
        is Command.SelectTransportDeck -> deckId // unreachable — intercepted by the early return above; kept for exhaustiveness.
        is Command.CrossfaderChanged -> null
        is Command.MixWindowChanged -> null
        is Command.AutoDjEngagedChanged -> null
        is Command.SessionRestored -> null
    }
}
