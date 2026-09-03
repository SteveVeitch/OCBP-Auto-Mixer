package com.ocbpautomixer.core.core

import com.ocbpautomixer.core.audio.DeckTransportState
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
     * defaulting to [Command.DEFAULT_MIX_WINDOW_BARS] (16 bars, ~22s at 174 BPM — Story 3.9 widened
     * this from the original 8-bar/~11s default). Transition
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

    /**
     * Story 2.20 (AC-5): the deck most recently made active — set by [MixerReducer] whenever the
     * command being reduced is [Command.DeckPlaying] or [Command.DeckTrackLoaded] (to that
     * command's `deckId`); no other command touches it. Feeds [resolveSharedTransportDeck]'s
     * fallback branch when neither/both decks are unambiguously the one to act on. `null` until
     * either of those two commands has ever landed (the true cold-boot case, AC-6).
     */
    val lastActiveDeckId: DeckId? = null,

    /**
     * Story 2.20 review (deck-switch affordance): a user-explicit target for the shared
     * Play/Pause/Stop transport — set by [Command.SelectTransportDeck] (tapping a deck's
     * header/now-playing card in the unfolded view). When non-`null` and that deck still carries
     * a loaded track, [resolveSharedTransportDeck] returns it ahead of every automatic branch —
     * the one way a loaded-but-idle deck is reachable while the other deck is PLAYING. Cleared by
     * the reducer when the target deck is stopped or hits natural end-of-stream (a stale target
     * must never re-assert itself on a later reload). Referenced from the UI at true state via
     * this projection — the target selection is a pure state field, testable like everything else.
     */
    val transportTargetDeckId: DeckId? = null,
)

/**
 * Story 2.20 (AC-5): resolves which deck the shared Play/Pause/Stop transport control acts on —
 * unfolded view only (the folded view always targets [DeckId.DECK_1] directly, never this
 * function; see `MixerScreen`'s folded branch). A pure function of [MixerState] alone, with no
 * [MixerController] involvement, independently unit-testable. Applies, in order: (0) a
 * non-`null` [MixerState.transportTargetDeckId] whose deck is still loaded -> that deck (the
 * deck-switch override, Story 2.20 review); (a) exactly one
 * deck PLAYING -> that deck; (b) neither PLAYING but exactly one deck has a loaded track -> that
 * deck; (c) otherwise (both decks loaded, neither loaded, or both simultaneously PLAYING) ->
 * [MixerState.lastActiveDeckId], which is `null` in the true cold-boot case (AC-6) - a `null`
 * result means the shared control is a genuine no-op, never an undefined dispatch. [Command.DeckPlaying]/
 * [Command.DeckTrackLoaded] never sees the *keys* of [MixerState.decks] because DECK_1/DECK_2 are
 * seeded unconditionally (see [MixerState]'s own KDoc), so `decks.filterValues { ... }.keys` is a
 * safe, exhaustive scan.
 */
fun MixerState.resolveSharedTransportDeck(): DeckId? {
    // Deck-switch override (Story 2.20 review): honored only while the targeted deck still
    // carries a loaded track; a stale target (already cleared on stop/EOS by the reducer) would
    // fall harmlessly through to the automatic resolution below either way.
    val explicitTarget = transportTargetDeckId
    if (explicitTarget != null && decks[explicitTarget]?.nowPlayingTrackId != null) return explicitTarget
    val playingDecks = decks.filterValues { it.transportState == DeckTransportState.PLAYING }.keys
    if (playingDecks.size == 1) return playingDecks.first()
    if (playingDecks.isEmpty()) {
        val loadedDecks = decks.filterValues { it.nowPlayingTrackId != null }.keys
        if (loadedDecks.size == 1) return loadedDecks.first()
    }
    return lastActiveDeckId
}
