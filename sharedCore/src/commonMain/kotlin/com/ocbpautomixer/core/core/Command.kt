package com.ocbpautomixer.core.core

import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.analysis.OwnerGridCalibrationRequest
import com.ocbpautomixer.core.audio.DeckTransportState
import com.ocbpautomixer.core.audio.GainRamp

/**
 * The single, mandatory-exhaustive-`when` command vocabulary flowing through [MixerReducer]
 * (Story 2.5, AD-3: "all user input and automation emit commands into one action pipeline; a
 * single reducer applies them"). One variant per real event this story's `MixerController`
 * actually dispatches — no speculative EQ/tempo/crossfader/jog commands are added here; Stories
 * 2.7-2.9 each add their own variants when they add the real controls that emit them.
 */
sealed interface Command {
    /** Track finished loading and is about to play — sets the deck's now-playing identity, clears any prior status message. [artist] (Story 2.20, AC-1) feeds the deck's NowPlaying block; trailing default-valued so no existing call site needs updating unless it has a real artist to pass. */
    data class DeckTrackLoaded(val deckId: DeckId, val trackId: Long, val title: String, val artist: String? = null) : Command

    /** The deck is (now) playing — transport-state-only transition. */
    data class DeckPlaying(val deckId: DeckId) : Command

    /** The deck is (now) paused — transport-state-only transition. */
    data class DeckPaused(val deckId: DeckId) : Command

    /** The deck has (now) stopped — clears the now-playing identity and any status message. */
    data class DeckStopped(val deckId: DeckId) : Command

    /** Unconditionally sets a deck's single-line status message (can't-play, load-error, tap-start clear, or the in-flight analyzing message). */
    data class DeckMessage(val deckId: DeckId, val message: String) : Command

    /**
     * Reconciles [MixerState] with a `Deck`'s own asynchronous, background-IO-thread-driven state
     * (dispatched every ~200ms by `MixerController`'s polling loop). A `null` [lastError] must
     * leave the existing `statusMessage` untouched (see [MixerReducer]'s handling) — this mirrors
     * `Deck.lastError?.let { ... }`'s exact null-safe-call semantics from Story 2.3/2.4.
     *
     * [positionFrames]/[totalFrames] (Story 2.9, FR-2.2/AC-3): the deck's decode-ahead position
     * and the track's total duration, both in 48 kHz output frames. Always overwritten
     * unconditionally (no guard needed — they simply track whatever `Deck` reports each tick, see
     * [DeckState.positionFrames]'s KDoc for the "decode-ahead proxy, not true audible position"
     * caveat). CAP-3 (spec-epic7-live-session-followups story 3): the PUBLISHED [totalFrames]
     * prefers the analysis lane's verified decoded length, falls back to `Deck.totalFrames`'
     * header estimate when no verified length exists, and — for a deck whose state carries no
     * now-playing identity (natural end-of-stream, or any stop that cleared it) — passes the
     * state's OWN value through so an ended track's readout keeps showing the verified truth it
     * was already showing instead of jumping to the header estimate. See
     * [DeckState.totalFrames] for the shared-truth contract. The reducer's mirror semantics here
     * are unchanged: it still applies what it is given, unconditionally.
     */
    data class DeckTransportSynced(
        val deckId: DeckId,
        val transportState: DeckTransportState,
        val lastError: String?,
        val isAtEndOfStream: Boolean,
        val positionFrames: Long = 0,
        val totalFrames: Long = -1,
    ) : Command

    /**
     * BPM/key detection for this deck's currently-loaded track finished. Only overwrites
     * `statusMessage` if it currently equals [ANALYZING_MESSAGE] — if something else changed it
     * meanwhile (a newer load, a real playback error), this is a no-op on `statusMessage`.
     */
    data class DeckAnalysisFinished(val deckId: DeckId, val succeeded: Boolean) : Command

    /**
     * Carries one track's resolved analysis into [DeckState] (Story 2.11 / Prep B, AD-3/AD-8):
     * dispatched by `MixerController` for BOTH the `Instant` resolution path (sidecar or tag hit —
     * previously silently discarded) and the `Detected` path (after `detectAndPersist`). The only
     * command that carries a *resolved* [DeckState.bpm]/[DeckState.beatGrid] (the reducer's
     * [DeckTrackLoaded]/[DeckStopped]/EOS `DeckTransportSynced` branches also write them — clearing
     * them to `null`).
     *
     * Carries [trackId] so the reducer can guard against stale results: the analysis child
     * coroutine is structured-cancelled on track-switch and stop but NOT on natural end-of-stream,
     * and cooperative cancellation can't interrupt a blocking `detectAndPersist` mid-decode — the
     * reducer's `deck.nowPlayingTrackId == trackId` check makes any such late arrival a no-op by
     * construction (belt-and-suspenders on top of the structured-child cancellation, same guard
     * style as [DeckAnalysisFinished]'s `ANALYZING_MESSAGE` check). A matching `trackId` writes
     * unconditionally — a `null` [bpm]/[beatGrid] honestly clears, mirroring the "genuinely no BPM"
     * case (AC-1).
     *
     * **Scope boundary (Story 2.11 Dev Notes):** deliberately does NOT carry `musicalKey` — adding
     * key to `DeckState` is Story 3.1's harmonic-picker reframe's call, not speculative plumbing
     * here.
     */
    data class DeckAnalysisResolved(val deckId: DeckId, val trackId: Long, val bpm: Float?, val beatGrid: BeatGrid?) : Command

    /**
     * Writes one EQ band's value (Story 2.7, AD-3/AC-1/AC-2). The ONLY command that ever writes
     * an [EqState] band. [isUserInitiated] `true` clears that band's [ControlId] entry in
     * [DeckState.automationEngaged] (a user touch aborts automation for that control, AD-4);
     * `false` sets it (automation wrote this value — "whoever moves it, the surface shows the
     * result", AC-2).
     *
     * **Scope boundary (Story 2.7 Dev Notes):** `isUserInitiated = true` is dispatched by the
     * real `EqFader` drag gesture — this is the only real production dispatcher this story has.
     * `isUserInitiated = false` has **no production caller this story** — there is no automation
     * engine yet (Epic 3). It exists solely so [MixerReducerTest]/[MixerControllerTest] can prove
     * the pipeline's AC-2 bidirectional contract with a synthetic "automation wrote a value"
     * dispatch. Do not wire any UI control to dispatch this with `isUserInitiated = false`.
     */
    data class DeckEqChanged(val deckId: DeckId, val band: EqBand, val value: Float, val isUserInitiated: Boolean) : Command

    /**
     * A user touch on this band went quiet for [MixerController]'s resume delay (3s by default,
     * AD-4/AC-3) — sets that band's [ControlId] entry in [DeckState.automationEngaged] back to
     * `true`. Dispatched only by `MixerController`'s real resume timer. Deliberately does **not**
     * change the EQ value — there is no automation engine with a target value to ramp toward yet
     * (Epic 3's job); "ramps from the current value, never an instant jump" (AC-3) is trivially
     * satisfied by not changing the value at all on resume, a correct degenerate case.
     */
    data class EqAutomationResumed(val deckId: DeckId, val band: EqBand) : Command

    /**
     * Sets [MixerState.masterVolume] (Story 2.7, AD-21/AC-4). The only global (deck-less)
     * command in this vocabulary. Always user-originated — master volume has no automation
     * surface at all, by construction (see [ControlId]'s KDoc); this command deliberately has no
     * `isUserInitiated` field and never will.
     */
    data class MasterVolumeChanged(val value: Float) : Command

    /**
     * Writes `DeckState.tempo` (Story 2.8, AD-3/AC-1/AC-2). The ONLY command that writes a
     * *non-identity* tempo — `DeckTrackLoaded` also writes it, always to identity (1f), as the
     * parity-gate Task 7.1 load-time reset (MixerReducer.kt); everything else flows through here.
     * `isUserInitiated = true` is dispatched by BOTH the real tempo-slider drag AND the
     * speed-bump buttons, funneled through the same `MixerController.onTempoChanged` entry point
     * — structurally, not just conventionally, guaranteeing AC-2's "slider always reflects the
     * bumped value; they never disagree." Clears `ControlId.TEMPO`'s automation-engaged flag
     * (AD-4).
     *
     * **Production callers:** `isUserInitiated = true` flows through `MixerController.onTempoChanged`
     * (slider + speed-bump). `isUserInitiated = false` is Story 3.4 Task 6's first real automation
     * write: `requestMixCycle`'s commit-time BPM auto-lock (`playing/chosen`, reducer-coerced into
     * [TEMPO_MIN]/[TEMPO_MAX]) — it engages the TEMPO flag and starts NO resume timer (AD-4's 3 s
     * hand-back belongs to user-touched controls; an auto-locked deck stays automation-held until
     * the user touches the slider or bump). The AD-5 restore path re-applies the persisted ratio
     * through this command after `DeckTrackLoaded` clears it (MixerController.kt,
     * reconnectRestoredDecks) — `isUserInitiated` carries the saved lock state so a user-held
     * tempo restores without becoming a fake automation hold.
     */
    data class DeckTempoChanged(val deckId: DeckId, val value: Float, val isUserInitiated: Boolean) : Command

    /**
     * A user touch on the tempo slider/speed-bump went quiet for the resume delay (AD-4/AC-3) —
     * sets `ControlId.TEMPO`'s flag back to `true` without changing `tempo` (no automation engine
     * exists yet to ramp toward — Epic 3's job; same degenerate-but-correct "no instant jump" as
     * [EqAutomationResumed]).
     */
    data class TempoAutomationResumed(val deckId: DeckId) : Command

    /**
     * Nudges `DeckState.jogPhaseOffset` by [delta] (Story 2.8, AD-4/AC-3). The ONLY command that
     * ever writes it. **Deliberately has no `isUserInitiated` field** — per AD-4, a jog nudge is
     * ALWAYS user-input by construction (automation never originates a "jog" event; it would
     * drive phase directly if it existed) — same "always user-originated, no automation variant,
     * and never will be" reasoning as [MasterVolumeChanged], not [DeckEqChanged]'s "has both, one
     * is test-only" shape. Every dispatch unconditionally clears `ControlId.PHASE`'s flag — there
     * is no `false` path to omit clearing it (this is the concrete mechanism proving AC-3's "jog
     * never aborts BPM-lock/tempo automation": a jog dispatch never references `ControlId.TEMPO`
     * anywhere).
     */
    data class DeckJogNudged(val deckId: DeckId, val delta: Float) : Command

    /** Mirrors [TempoAutomationResumed]/[EqAutomationResumed] for `ControlId.PHASE` — sets the flag back to `true` without touching `jogPhaseOffset`. */
    data class PhaseAutomationResumed(val deckId: DeckId) : Command

    /**
     * Story 2.26 (sprint-change-proposal-2026-09-10-gain-fader.md): writes `DeckState.gain` —
     * the user-facing copy of the per-deck gain node AD-21 placed between EQ and the mixer (the
     * node the render graphs multiply as `gain = envelope · crossfaderGain`). The ONLY command
     * that writes `gain` (apart from the reducer's load/stop/EOS identity resets, same pattern
     * as [DeckTrackLoaded]'s tempo reset).
     *
     * **Semantics (owner-confirmed absolute deck-volume override):** while the user holds the
     * fader, the DECK sounds at exactly the dragged value — the controller publishes the held
     * value as a static hold `GainRamp` in the render envelope map, so the audible gain follows
     * the hold, not the automation envelope. After the 3 s resume delay (AD-4), the controller
     * ramps the deck back onto the live automation envelope (arrival-time exact at the ramp's end
     * frame) and re-engages the [ControlId.GAIN] flag.
     *
     * `isUserInitiated = true` clears `ControlId.GAIN`'s automation-engaged flag (user touch
     * aborts automation for the control, AD-4); `false` sets it (the resume hand-back / a future
     * automation write — "whoever moves it, the surface shows the result", FR-2.3/AD-3). NaN or
     * non-finite input fails closed to `1f` (identity), the same discipline as
     * [MasterVolumeChanged].
     */
    data class DeckGainChanged(val deckId: DeckId, val value: Float, val isUserInitiated: Boolean) : Command

    /**
     * Story 2.26: re-engages the deck's gain automation — sets `ControlId.GAIN → true` so the UI
     * reads the envelope mirror and lights the automation glow. Dispatched by `MixerController`
     * in the two places automation (re)takes the deck's gain:
     * - at ARM time, the moment a transition's fade envelopes are committed (the best moment the
     *   glow can first light — the mix is shaping the deck's level from here on);
     * - at HAND-BACK completion, after the 3 s user-hold resume ramp has landed the deck exactly
     *   on its live envelope (then the mirror update that follows is what switches the readback).
     * Unlike [EqAutomationResumed]/[TempoAutomationResumed] (degenerate no-op-value resumes — no
     * automation engine target exists yet), gain's re-engagement HAS a real target: the
     * controller has already ramped the render envelope back onto the live schedule or will do so
     * right beside this dispatch.
     */
    data class GainAutomationResumed(val deckId: DeckId) : Command

    /**
     * Story 2.26: controller→UI mirror of the deck's TRUE automation envelope (the one the arm
     * path committed to the render graphs). Written on every envelope publish/revoke so the UI
     * can show the live envelope value even while automation (not the user) drives the deck and
     * so the fader's readback never needs the render side directly. `null` = no envelope active
     * (deck at identity, `gain = 1f`). NEVER dispatched by the user hold path — a hold is a
     * static publish, not a new envelope — so the UI can distinguish
     * "automation envelope active" from "user holding" via [DeckGainChanged]'s flag.
     */
    data class DeckGainEnvelopeChanged(val deckId: DeckId, val ramp: GainRamp?) : Command

    /**
     * Story 2.20 review (deck-switch affordance): aims the shared Play/Pause/Stop transport
     * control at [deckId] — dispatched when the user taps a deck's header/now-playing card in the
     * unfolded view. Sets [MixerState.transportTargetDeckId], a user-explicit override of the
     * automatic [MixerState.resolveSharedTransportDeck] resolution, so a loaded-but-idle deck
     * becomes reachable from the shared transport even while the other deck is PLAYING. Cleared by
     * [MixerReducer] when that deck is stopped or hits natural end-of-stream.
     */
    data class SelectTransportDeck(val deckId: DeckId) : Command

    /**
     * Sets [MixerState.crossfader] (Story 2.9, AD-21/AC-1/AC-2). The second global (deck-less)
     * command in this vocabulary, alongside [MasterVolumeChanged] — copies its exact "always
     * user, no automation variant, never will be" shape verbatim, NOT [DeckEqChanged]/
     * [DeckTempoChanged]'s "has both, one is test-only" shape. The crossfader has zero automation
     * surface at all, by construction (see [ControlId]'s KDoc, which deliberately excludes it) —
     * this command has no `isUserInitiated` field and never will.
     */
    data class CrossfaderChanged(val value: Float) : Command

    /**
     * Sets [MixerState.mixWindowBars] (Story 3.4, FR-3.5). The third global (deck-less) command,
     * alongside [MasterVolumeChanged]/[CrossfaderChanged] — same "always user, no automation
     * variant, never will be" shape. The mix window is a user PREFERENCE about future transitions,
     * not a control automation ever writes (AD-21 adjacency: envelopes are computed at arm time
     * from whatever the setting is then, so the change applies to FUTURE transitions only, never
     * retroactively). Out-of-set values are snapped to the nearest entry of
     * [ALLOWED_MIX_WINDOW_BARS] by the reducer (defensive; the UI only ever offers allowed values).
     */
    data class MixWindowChanged(val bars: Int) : Command

    /**
     * Story 3.5 (FR-4.1, AD-2/AD-4): sets [MixerState.autoDjEngaged]. The fourth global
     * (deck-less) command — same "always user, no automation variant" shape as
     * [MasterVolumeChanged]/[CrossfaderChanged]/[MixWindowChanged]. Dispatched by the UI when
     * the user starts a set (engaged = `true`) or explicitly stops both decks (engaged =
     * `false`). NOT toggled by individual play/pause, EQ/tempo/jog, or skip/force — user input
     * wins per control (AD-4) without cancelling the loop.
     */
    data class AutoDjEngagedChanged(val engaged: Boolean) : Command

    /**
     * Story 5.10 review (decision 2026-10-10): sets [MixerState.autoDjPendingFreeDeck] — the
     * transient "engaged but waiting for a free deck" projection. Dispatched by
     * `MixerController.onToggleAutoDj`'s enable path when auto-DJ engages or stays engaged but the
     * freed deck is not re-armable right now (HELD, or both decks PLAYING — the "HELD and
     * both-playing still wait, but surface a visible state instead of silent engagement" decision),
     * and cleared (`false`) whenever a mix cycle is actually requested or auto-DJ is disengaged.
     * Fifth-deck-adjacent global command, handled by the reducer before the deckId guard;
     * `deckIdOrNull()` maps it to `null`.
     */
    data class AutoDjWaitingChanged(val waiting: Boolean) : Command

    /**
     * Story 2.27: one-touch "Reset Decks" — stops BOTH decks and clears every per-deck control
     * back to its fresh-state default, then recenters the crossfader. Each deck is stopped like
     * [DeckStopped] (transport STOPPED, now-playing identity, status message, resolved BPM/grid,
     * and decode-ahead position all cleared — no decoded track survives), and in addition the full
     * clean-state reset applies: `tempo` → 1f, `eq` → flat [EqState], `gain` → 1f,
     * `gainEnvelope` → null, `jogPhaseOffset` → 0f, `totalFrames` → -1 (a fresh deck's value — no
     * stale duration or "hasTrack" read survives a reset), and **every** `automationEngaged` flag
     * → false (a reset is a hard hand-back of every control, AD-4).
     *
     * Deliberately does NOT touch [MixerState.masterVolume] (AD-21: user-only, never reset by an
     * automation-adjacent action) or [MixerState.mixWindowBars] (the user's BARS preference
     * survives). It deterministically sets [MixerState.autoDjEngaged] → false (review decision
     * 2026-09-15): a reset returns automation to a disengaged state, and because an interrupted
     * armed transition releases its HELD deck asynchronously the reducer owns the change so every
     * ordering converges — this is NOT a substitute for the user's own engage/disengage toggle.
     * The fifth global (deck-less) command, alongside [MasterVolumeChanged]/[CrossfaderChanged]/
     * [MixWindowChanged]/[AutoDjEngagedChanged] — the reducer handles it before the deckId guard;
     * `deckIdOrNull()` maps it to `null`.
     */
    data object ResetDecks : Command

    /**
     * Story 5.1: user-initiated seek to [targetFrame] (48 kHz output frames) within the loaded
     * track. Dispatched by the progress-line tap/drag gesture; handled by `MixerController` which
     * performs the actual decoder reposition. The reducer treats this as a pure pass-through — the
     * real position update arrives on the next `DeckTransportSynced` tick.
     */
    data class DeckSeekRequested(val deckId: DeckId, val targetFrame: Long) : Command

    /**
     * Story 8.2 (OGC FR-3/4/5, AD-3/AD-29): the owner grid/cue editor's SAVE dispatch, carrying
     * the calibration [request] (anchor + interval in 48 kHz source frames + primitives applied)
     * for [trackId]. The `DeckSeekRequested` pass-through precedent: the controller dispatches
     * this command for the AD-3 pipeline record and performs the real guarded write itself via
     * `OwnerDocumentWriter` — the reducer is a pure no-op (there is no store observation hook;
     * `MixerStore.dispatch` is a CAS loop over the pure reducer, so side effects live in the
     * controller, matching `onScanLibrary`). Global (deck-less): the write is per-TRACK, not
     * per-deck — an edit on an active track applies at its next load and never re-plans an
     * armed/in-flight cycle.
     */
    data class OwnerGridCalibrationRequested(val trackId: Long, val request: OwnerGridCalibrationRequest) : Command

    /** Story 8.2: the editor's CLEAR-CALIBRATION dispatch — pure pass-through record, see [OwnerGridCalibrationRequested]. */
    data class OwnerGridCalibrationCleared(val trackId: Long) : Command

    /** Story 8.2 (AD-30/OGC FR-7): the editor's SET-CUE dispatch — pure pass-through record, see [OwnerGridCalibrationRequested]. */
    data class OwnerCueRequested(val trackId: Long, val exactFrame: Long) : Command

    /** Story 8.2: the editor's CLEAR-CUE dispatch — pure pass-through record, see [OwnerGridCalibrationRequested]. */
    data class OwnerCueCleared(val trackId: Long) : Command

    /**
     * Story 5.11 (PRD FR-2.6, UX `cue-button`): pure projection write that toggles the transient
     * `DeckState.cueHeld` flag (AC-2/AC-5). The CUE button's engaged (`AccentBrand`) visual is a
     * projection of `MixerState` (AD-3), never local component state — this command is the one
     * writer, dispatched by `MixerController.onCuePressed` (`held = true`) and
     * `onCueReleased` (`held = false`). The reducer sets `cueHeld` and does NOTHING else: the
     * real cue behaviour (play-from-cue on press, return-and-pause on release) lives in
     * `MixerController`, reusing the existing seek + play/pause engine paths. Deliberately never
     * mutates any automation-engaged flag and never moves tempo/BPM/gain (AD-4) — the same
     * always-user, no-automation-variant shape as `DeckJogNudged`.
     */
    data class DeckCueHeldChanged(val deckId: DeckId, val held: Boolean) : Command

    /**
     * Story 2.30 (request 12): manual click-to-sync. [deckId] names the deck to be synced (the
     * NON-playing, freed/next deck — tapping the SYNC label on a deck always names THAT deck,
     * regardless of its own transport state). The reducer resolves the other deck as the
     * reference: if [deckId]'s own deck is actually the one currently PLAYING, or either deck
     * lacks a resolved BPM, this is a no-op (AC-4) — the guard lives in the reducer, not the UI,
     * so a stale/duplicate tap can never mis-fire. On success the reducer computes
     * `lockedTempo = playingDeck.bpm * playingDeck.tempo / freedDeck.bpm` (the same formula
     * `armCommittedTransition` already uses for its own auto-lock,
     * `MixerController.kt:1692-1693`) and applies it exactly like
     * `Command.DeckTempoChanged(deckId, lockedTempo, isUserInitiated = false)` — engaging
     * `ControlId.TEMPO`'s automation-engaged flag with no resume timer (an auto-lock, not a user
     * drag).
     */
    data class SyncToPlaying(val deckId: DeckId) : Command

    /**
     * Story 4.1 (AD-5): replaces the ENTIRE [MixerState] with a restored session snapshot's
     * mixer state (deck states, EQ, tempo, crossfader, automation-engaged flags — AC-3). Carries
     * the full pre-restored state produced by the epoch re-anchor (see
     * `SessionEpochMapper.applyEpochReanchor`), which has already mapped per-deck positions back
     * from `EpochProgress.timeInCurrentTrackMs`.
     *
     * This is a global (deck-less) command dispatched ONCE by `MixerController.restoreSession`
     * during startup, before any user input or audio transport sync lands. It is intentionally
     * not a per-deck transition — restore is a wholesale state hydration.
     */
    data class SessionRestored(val mixerState: MixerState) : Command

    companion object {
        /**
         * FR-3.3's BPM tolerance — the real, reducer-enforced tempo range. Story 5.5 (D1 code review
         * 2026-09-27): the picker admits any candidate within ±10% of the playing BPM
         * ([HarmonicBpmPicker.BPM_TOLERANCE_FRACTION]), but the auto-lock lands at
         * `playingBpm / chosenBpm` — so the true edge locks are the RECIPROCALS of the band edges:
         * fastest = 1 / (1 − 0.10) ≈ 1.1112 (a candidate 10% below the playing BPM), slowest =
         * 1 / (1 + 0.10) ≈ 0.9091 (a candidate 10% above). The naive 0.90/1.10 window left admitted
         * fast-side locks clipped up to ~1% off-beat (117 of 2_561 admitted BPMs in one measured
         * sample). These reciprocal bounds cover the strict band EXACTLY; a survival-rung ±20%
         * winner still gets clipped to the band edge by design (its documented least-bad AD-7
         * character).
         */
        const val TEMPO_MIN = 1f / 1.10f
        const val TEMPO_MAX = 1f / 0.90f

        /** The exact in-flight-analysis message `MixerReducer`/`MixerController` compare against — matches Story 2.4's `ANALYZING_MESSAGE`. */
        const val ANALYZING_MESSAGE = "Detecting BPM/key\u2026"

        /** The exact failure message Story 2.4's `App.kt` used — carried forward verbatim. */
        const val ANALYSIS_FAILED_MESSAGE = "Couldn't detect BPM/key for this track."

        /** The exact can't-play message Story 2.3's `App.kt` used — carried forward verbatim. */
        const val CANNOT_PLAY_MESSAGE = "This file can't be played on this device."

        /**
         * Story 3.3: surfaced on the freed deck when a mix cycle exhausts every candidate
         * (AD-7's floor) — driver-safe UX-DR25 tone, no dead air promise is made here.
         */
        const val POOL_EXHAUSTED_MESSAGE = "No suitable next track found in this library."

        /**
         * Story 3.3: surfaced on the freed deck when a mix cycle refuses because that deck was
         * not stopped — the set keeps playing untouched.
         */
        const val MIX_CYCLE_REFUSED_MESSAGE = "That deck isn't free - the mix will hold."

        /**
         * Story 3.3 (code review): surfaced on the freed deck when the mix cycle itself fails
         * unexpectedly — the engine's exception boundary translates the throw into this message
         * instead of letting it escape the controller scope (an uncaught coroutine exception
         * would crash the app on Android).
         */
        const val MIX_CYCLE_FAILED_MESSAGE = "Something went wrong starting the next track."

        /**
         * Story 3.4 Task 6: surfaced on the freed deck when a mix cycle commits but the PLAYING
         * deck has no beat grid to plan a transition against — the candidate plays immediately
         * instead of being held for a boundary-aligned start (AD-8's honest-degradation path).
         */
        const val MIX_CYCLE_NO_GRID_MESSAGE = "Playing now - no beat grid for the current track yet."

        /**
         * Story 3.4 Task 6: surfaced when a transition could not be planned even with a grid in
         * hand (planner fail-closed — e.g. no synced runway) — same immediate-play degradation as
         * [MIX_CYCLE_NO_GRID_MESSAGE], different disclosed reason.
         */
        const val MIX_CYCLE_NO_EXIT_MESSAGE = "Playing now - no clean exit point in this track."

        /**
         * FR-3.5: the default mix window — 16 bars (~22s at 174 BPM). The single source.
         * Story 3.9 (sprint-change-proposal-2026-09-01): widened from the original 8-bar default,
         * resolving the PRD's own flagged-open "fine mix-window tuning beyond 8 bars" item — the
         * first real sessions showed 4/8/16 was too short for the desired mix style.
         */
        const val DEFAULT_MIX_WINDOW_BARS = 16

        /**
         * FR-3.5 / UX-DR15: the coarse mix-window set the UI offers ("siblings for other lengths").
         * Story 3.9: widened from `[4, 8, 16]` to `[16, 32, 64]` (~22s/44s/88s at 174 BPM). The
         * 64-bar ceiling is deliberately short of the originally-discussed 96 bars (~132s) to limit
         * how often the larger window pushes shorter tracks into Story 3.8's AD-7
         * earliest-viable-boundary degrade path (`TransitionPlanner.planTransition`'s fallback when
         * no boundary satisfies lead+window before the coda) — see ARCHITECTURE-SPINE.md's Deferred
         * table entry for this exact trade-off. The reducer still snaps anything else to the
         * nearest entry.
         */
        val ALLOWED_MIX_WINDOW_BARS = listOf(16, 32, 64)

        /** Nearest entry of [ALLOWED_MIX_WINDOW_BARS] to [bars] — the reducer's snap rule, shared with tests/UI. */
        fun nearestAllowedMixWindow(bars: Int): Int =
            ALLOWED_MIX_WINDOW_BARS.minByOrNull { kotlin.math.abs(it - bars) } ?: DEFAULT_MIX_WINDOW_BARS
    }
}
