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
        // Story 5.10 review (decision 2026-10-10): fifth global command — the transient
        // "engaged but waiting for a free deck" projection. Sets autoDjPendingFreeDeck, touches no
        // deck. Not persisted by design (defaulted transient field).
        if (command is Command.AutoDjWaitingChanged) {
            return state.copy(autoDjPendingFreeDeck = command.waiting)
        }
        // Story 2.27: reset BOTH decks plus the crossfader. The fifth global (deck-less)
        // command — handled before the deckId guard. Each deck is stopped like DeckStopped
        // (now-playing identity, status message, position, and resolved BPM/grid cleared) AND
        // reset to its full fresh-state defaults: identity tempo, flat EqState, unity gain, a
        // cleared envelope mirror, jogPhaseOffset 0f, and every automationEngaged flag false (a
        // reset is a hard hand-back of every control, AD-4). The transport override is cleared
        // (both decks are stopped — a stale target must not re-assert itself). Review decisions
        // 2026-09-15: totalFrames resets to a fresh deck's -1 (no stale duration, and no
        // `totalFrames > 0` "hasTrack" read survives a reset), and autoDjEngaged is
        // deterministically disengaged HERE — an interrupted armed transition releases its HELD
        // deck asynchronously and may also disengage, so the reducer owning the change makes
        // every ordering converge to engaged = false. Deliberately does NOT touch masterVolume
        // (AD-21 user-only) or mixWindowBars (BARS preference survives).
        if (command is Command.ResetDecks) {
            return state.copy(
                decks = state.decks.mapValues { (_, deck) ->
                    deck.copy(
                        transportState = DeckTransportState.STOPPED,
                        nowPlayingTrackId = null,
                        nowPlayingTitle = null,
                        nowPlayingArtist = null,
                        statusMessage = "",
                        eq = EqState(),
                        gain = 1.0f,
                        gainEnvelope = null,
                        tempo = 1.0f,
                        jogPhaseOffset = 0f,
                        automationEngaged = ControlId.entries.associateWith { false },
                        positionFrames = 0,
                        totalFrames = -1,
                        bpm = null,
                        beatGrid = null,
                        // Story 5.11: a reset is a hard hand-back — a held CUE must visually and
                        // behaviourally clear too (the transient flag never persists; this makes
                        // the reset-and-render path agree even mid-hold). cuePointFrames stays at
                        // its default 0 (a user-settable cue is out of scope, AC-2), so it is
                        // deliberately not reset here.
                        cueHeld = false,
                    )
                },
                crossfader = 0.5f,
                transportTargetDeckId = null,
                autoDjEngaged = false,
            )
        }
        // Story 2.30 (request 12): manual click-to-sync. Needs BOTH decks (the tapped/freed deck
        // AND the playing reference deck) at once, so - like ResetDecks/SessionRestored above -
        // this is handled before the deckId guard even though it carries a real per-deck [DeckId]
        // (the guard only ever forwards ONE deck's DeckState into the per-deck `when` below, which
        // cannot see the other deck to compute a locked-tempo ratio against).
        //
        // "The playing deck" is resolved as `command.deckId.other()` - the only OTHER deck in this
        // two-deck system - never a literal `transportState == PLAYING` scan. This matches AC-3's
        // per-deck tap semantics exactly: tapping a deck's own SYNC label always names THAT deck as
        // the sync TARGET; if that same deck happens to already be the one actually playing, the
        // guard below no-ops (a tap on the playing deck's own label must do nothing - the playing
        // deck is the reference, it never syncs to itself).
        if (command is Command.SyncToPlaying) {
            val target = state.decks[command.deckId]
            val playing = state.decks[command.deckId.other()]
            val noOp = target == null ||
                playing == null ||
                target.transportState == DeckTransportState.PLAYING ||
                target.bpm == null ||
                playing.bpm == null
            if (noOp) return state
            val lockedTempo = playing.bpm * playing.tempo / target.bpm
            return reduce(state, Command.DeckTempoChanged(command.deckId, lockedTempo, isUserInitiated = false))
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
            val restored = command.mixerState
            // Story 2.26: a session persisted before `ControlId.GAIN` existed carries no GAIN key
            // in its per-deck automationEngaged maps - the UI reads those maps with getValue and
            // would crash. Normalize every deck's map, defaulting missing ControlIds to false
            // (Story 2.5's fresh-state default), so a restored session is always readable. A
            // persisted GAIN-envelope mirror is cleared too: render envelopes are NEVER restored
            // (only state is — the auto-DJ loop re-arms fresh envelopes on reconnect), so a
            // saved mid-transition ramp would show a stale value the render side is not playing.
            val normalizedDecks = restored.decks.mapValues { (_, deck) ->
                deck.copy(
                    automationEngaged = ControlId.entries.associateWith {
                        // Story 2.26 review patch: a persisted GAIN=true can never restore — render
                        // envelopes are not persisted, so nothing would actually be automated after
                        // restore; force GAIN back to false (identity, no glow) rather than light the
                        // automation glow on nothing. Every OTHER control keeps its persisted
                        // automation state — their automation IS state-driven and restores
                        // meaningfully.
                        if (it == ControlId.GAIN) false else (deck.automationEngaged[it] ?: false)
                    },
                    gainEnvelope = null,
                )
            }
            return restored.copy(
                mixWindowBars = Command.nearestAllowedMixWindow(restored.mixWindowBars),
                decks = normalizedDecks,
            )
        }
        // Story 8.2 (OGC FR-10, AD-3): the owner grid/cue editor's four write commands are PURE
        // pass-through records — the reducer touches no state (the real guarded write runs in
        // MixerController's owner entry points via OwnerDocumentWriter, the DeckSeekRequested
        // precedent: there is no store observation hook, so side effects live in the controller).
        // Handled before the deckId guard because they are deck-less (per-TRACK) commands.
        if (command is Command.OwnerGridCalibrationRequested || command is Command.OwnerGridCalibrationCleared ||
            command is Command.OwnerCueRequested || command is Command.OwnerCueCleared
        ) {
            return state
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
                // load-stopped (spec: track-tap-loads-stopped, 2026-10-15): a load only LOADS —
                // the deck is silent until the engine or the user starts it. Projecting STOPPED
                // here (identity retained) keeps store truth immediate instead of lying PLAYING
                // for up to the 200 ms transport-mirror tick after a manual load. The auto-DJ arm
                // path is unaffected: its freed deck is already STOPPED (or HELD live, mirrored
                // later) in the store, and every start path still dispatches DeckPlaying.
                transportState = DeckTransportState.STOPPED,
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
                automationEngaged = deck.automationEngaged + (ControlId.TEMPO to false) + (ControlId.GAIN to false),
                // Story 2.26 (gain fader): a load is a hard hand-back of the gain control too.
                // Any residual deck gain (a held value, a mid-envelope snapshot, a stale resume
                // glide) resets to identity with the fresh track, the envelope mirror is cleared,
                // and the GAIN automation flag drops — nothing may claim "gain,
                // automation engaged" on a deck automation is not (yet) driving.
                gain = 1.0f,
                gainEnvelope = null,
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
                // Story 5.11 review patch 2026-10-10 (P-2): a stopped deck can no longer be held —
                // clears cueHeld for any stop-without-release (natural end-of-stream or teardown
                // mid-hold strands the flag otherwise; onCueReleased is the primary clear, this is
                // belt-and-suspenders so no stop path can leave it set).
                cueHeld = false,
                // Story 2.26 (gain fader): same hard hand-back as a load — a stopped deck carries
                // no track to automate, so gain returns to identity, the envelope mirror clears,
                // and the GAIN flag drops (envelopes are revoked by the controller's stop path,
                // this is the state-side bookkeeping to match).
                gain = 1.0f,
                gainEnvelope = null,
                automationEngaged = deck.automationEngaged + (ControlId.GAIN to false),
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
                        // Story 2.26 (gain fader): EOS empties the deck exactly like a stop, so
                        // the same gain hand-back applies — identity gain, cleared envelope
                        // mirror, GAIN flag dropped (the controller's EOS path also revokes the
                        // published envelope; this is the state-side match).
                        gain = 1.0f,
                        gainEnvelope = null,
                        automationEngaged = next.automationEngaged + (ControlId.GAIN to false),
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

            // Story 2.26 (gain fader): writes DeckState.gain — the user-facing copy of AD-21's
            // per-deck gain node. Same NaN fail-closed discipline as MasterVolumeChanged (a
            // corrupt value must never reach the readback/sample path); a non-finite input
            // reads as identity (1f). isUserInitiated true = user hold (flag false), false =
            // the resume hand-back / any future automation write (flag true) — the UI renders
            // the envelope mirror while engaged, else this value.
            is Command.DeckGainChanged -> deck.copy(
                gain = if (command.value.isFinite()) command.value.coerceIn(0f, 1f) else 1f,
                automationEngaged = deck.automationEngaged + (ControlId.GAIN to !command.isUserInitiated),
                // A user hold (isUserInitiated = true) REPLACES the envelope mirror: the fader must
                // draw the held absolute value, and a stale automation ramp must never linger in
                // state (it would serialize into a session and misrepresent what the render is
                // playing). Automation writes (the glide glossed in AD-3-speaking terms, or any
                // future real automation write) preserve the live mirror untouched.
                gainEnvelope = if (command.isUserInitiated) null else deck.gainEnvelope,
            )

            // Story 2.26: the user's hold went quiet and the controller's hand-back ramp
            // completed — re-engage the automation flag so the fader resumes reading the
            // envelope mirror instead of the held value.
            is Command.GainAutomationResumed -> deck.copy(
                automationEngaged = deck.automationEngaged + (ControlId.GAIN to true),
            )

            // Story 2.26: pure controller→UI mirror of the true automation envelope — no value
            // write, no flag write. A null current envelope honestly clears the mirror (deck
            // back at identity).
            is Command.DeckGainEnvelopeChanged -> deck.copy(gainEnvelope = command.ramp)

            // Story 5.1: seek is a pure action — no state transition here. The position update
            // arrives on the next DeckTransportSynced tick after the decoder repositions.
            is Command.DeckSeekRequested -> deck

            // Story 5.11: pure transient-flag projection write — the CUE button's engaged visual.
            // Sets `cueHeld` and does NOTHING else: the real cue behaviour (play-from-cue on
            // press, return-and-pause on release) lives in MixerController's cue methods, which
            // reuse the existing seek + play/pause engine paths (AD-3 — the reducer never touches
            // the engine, and the engine paths never touch this flag).
            is Command.DeckCueHeldChanged -> deck.copy(cueHeld = command.held)

            is Command.CrossfaderChanged -> deck // unreachable — intercepted by the early return above; kept for exhaustiveness.

            is Command.MixWindowChanged -> deck // unreachable — intercepted by the early return above; kept for exhaustiveness.

            is Command.AutoDjEngagedChanged -> deck // unreachable — intercepted by the early return above; kept for exhaustiveness.
            is Command.AutoDjWaitingChanged -> deck // unreachable — intercepted by the early return above; kept for exhaustiveness.

            is Command.ResetDecks -> deck // unreachable — intercepted by the early return above; kept for exhaustiveness.

            is Command.SyncToPlaying -> deck // unreachable — intercepted by the early return above; kept for exhaustiveness.

            is Command.SessionRestored -> deck // unreachable — intercepted by the early return above; kept for exhaustiveness.

            is Command.OwnerGridCalibrationRequested -> deck // unreachable — intercepted by the early return above; kept for exhaustiveness.

            is Command.OwnerGridCalibrationCleared -> deck // unreachable — intercepted by the early return above; kept for exhaustiveness.

            is Command.OwnerCueRequested -> deck // unreachable — intercepted by the early return above; kept for exhaustiveness.

            is Command.OwnerCueCleared -> deck // unreachable — intercepted by the early return above; kept for exhaustiveness.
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
        is Command.DeckGainChanged -> deckId
        is Command.GainAutomationResumed -> deckId
        is Command.DeckGainEnvelopeChanged -> deckId
        is Command.DeckSeekRequested -> deckId
        is Command.DeckCueHeldChanged -> deckId
        is Command.SelectTransportDeck -> deckId // unreachable — intercepted by the early return above; kept for exhaustiveness.
        is Command.CrossfaderChanged -> null
        is Command.MixWindowChanged -> null
        is Command.AutoDjEngagedChanged -> null
        is Command.AutoDjWaitingChanged -> null
        is Command.ResetDecks -> null
        is Command.SyncToPlaying -> null
        is Command.SessionRestored -> null
        is Command.OwnerGridCalibrationRequested -> null // unreachable — intercepted by the early return above; kept for exhaustiveness.
        is Command.OwnerGridCalibrationCleared -> null // unreachable — intercepted by the early return above; kept for exhaustiveness.
        is Command.OwnerCueRequested -> null // unreachable — intercepted by the early return above; kept for exhaustiveness.
        is Command.OwnerCueCleared -> null // unreachable — intercepted by the early return above; kept for exhaustiveness.
    }
}
