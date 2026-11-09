package com.ocbpautomixer.core.core

import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.audio.DeckTransportState
import com.ocbpautomixer.core.audio.GainRamp
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/**
 * One deck's full authoritative state (Story 2.5, AD-3/AD-4/AD-21). Reuses the existing
 * [DeckTransportState] enum from Story 2.3 rather than redefining it.
 *
 * [volume], [tempo], and [jogPhaseOffset] were seeded in Story 2.5 — no [Command] in that story
 * ever changed them; they existed purely so the shape was final.
 * [gain]'s seed doc at Story 2.5 promised it would stay render-side-only until Epic 3's
 * automation ran on it; **Story 2.26 (gain fader) made it a real, user-writable per-deck control**
 * (sprint-change-proposal-2026-09-10-gain-fader.md) — [Command.DeckGainChanged] writes it, it is
 * reset to identity by the load/stop/EOS resets, and [gainEnvelope] mirrors the live automation
 * envelope so the UI can read the automation-driven value.
 *
 * [automationEngaged] defaults every [ControlId] to `false` — no automation exists yet.
 */
@Serializable
data class DeckState(
    val id: DeckId,
    val transportState: DeckTransportState = DeckTransportState.STOPPED,
    val nowPlayingTrackId: Long? = null,
    val nowPlayingTitle: String? = null,
    /** Story 2.20 (AC-1): the loaded track's artist, for the deck's NowPlaying block. Same three-writer lifecycle as [nowPlayingTitle] (write on [Command.DeckTrackLoaded], clear on [Command.DeckStopped] and end-of-stream [Command.DeckTransportSynced]). */
    val nowPlayingArtist: String? = null,
    val statusMessage: String = "",
    val eq: EqState = EqState(),
    val volume: Float = 1.0f,
    val gain: Float = 1.0f,
    /**
     * Story 2.26 (gain fader): the controller→UI mirror of this deck's TRUE automation
     * envelope ([Command.DeckGainEnvelopeChanged]), written on every envelope publish/revoke.
     * The fader's readback is `gainEnvelope.gainAt(positionFrames)` while automation drives
     * (ControlId.GAIN engaged), else the held/resumed [gain] — so the surface always shows the
     * level that is actually sounding. `null` = no envelope active (deck at identity, gain 1f).
     * Cleared with the deck by the load/stop/EOS resets. Never written by the user hold path.
     */
    val gainEnvelope: GainRamp? = null,
    val tempo: Float = 1.0f,
    val jogPhaseOffset: Float = 0f,
    val automationEngaged: Map<ControlId, Boolean> = ControlId.entries.associateWith { false },
    /**
     * Decode-ahead playback position, in 48 kHz output frames (Story 2.9, FR-2.2/AC-3). An
     * honest, documented proxy for decode-ahead progress — NOT true audible playback position
     * (AD-13's decode-ahead margin means the ring buffer runs measurably ahead of what is
     * actually sounding). Mirrors `Deck.positionFrames`'s own KDoc.
     */
    val positionFrames: Long = 0,
    /**
     * Track total duration in 48 kHz output frames. `-1` = duration unknown, not a zero-length
     * track (the field's original convention mirrors `TrackDecoder.totalFrames()`). CAP-3
     * (spec-epic7-live-session-followups story 3): the published value prefers the analysis
     * lane's VERIFIED decoded length (`AnalysisResult.decodedTotalFrames`), falling back to the
     * decoder's header/container estimate when no verified length exists (an un-analyzed track,
     * a legacy row, a non-positive verified length, or an unavailable row); a deck whose
     * now-playing identity was cleared (end-of-stream/stop) keeps the state's last displayed
     * value. One truthful total therefore feeds the mm:ss readout, the progress line's "line end
     * = track end", the committed [S,A,E]/[0,D] band-fraction denominators, and the car
     * projection — the auto-mix PLANNER does not consume this field for runway: it reads the
     * same source row (`TransitionPlanner.remainingAudibleFrames`), which is why the two agree,
     * not because one value flows to both.
     */
    val totalFrames: Long = -1,

    /**
     * The currently-loaded track's resolved BPM (Story 2.11 / Prep B, AD-3/AD-8). `null` until the
     * analysis lane resolves — and cleared back to `null` on a fresh load ([Command.DeckTrackLoaded]),
     * a stop ([Command.DeckStopped]), and a natural end-of-stream ([Command.DeckTransportSynced]
     * with `isAtEndOfStream`). A resolved value is written only by [Command.DeckAnalysisResolved]
     * (guarded against stale results by the reducer's `nowPlayingTrackId` check); the load/stop/EOS
     * resets above are the only other writers. Feeds the sync indicator readout
     * (UX-DR13/Story 2.8 AC-4) and, later, the Epic 3 picker/tempo auto-lock.
     */
    val bpm: Float? = null,

    /** The currently-loaded track's resolved beat grid (Story 2.11 / Prep B, AD-9/AD-10). Same lifecycle as [bpm]; never synthetic, always a real resolved value. */
    val beatGrid: BeatGrid? = null,

    /**
     * Story 5.11 (PRD FR-2.6, UX `cue-button`: CUE presses seek here): this deck's cue point, in
     * 48 kHz source frames — the same space [positionFrames] and `Deck.seekTo` live in. Defaulted
     * `0` = track start (FR-2.6's standard CDJ "cue at the start, or wherever I set it" floor);
     * a user-settable cue point is explicitly OUT of scope this story (AC-2), so the field is
     * additive-and-inert: per-deck CUE simply seeks to `cuePointFrames`. Persisted (additive,
     * defaulted — schema-compatible with the frozen Story 3.7 / AD-5 contract, AC-5) so a
     * restored session could honour a future user-set cue point without a migration.
     */
    val cuePointFrames: Long = 0,

    /**
     * Story 5.11: transient CUE press-and-hold flag — `true` while the user holds CUE, `false`
     * otherwise. The CUE button's engaged (`AccentBrand`) visual is a PURE PROJECTION of this
     * state (AD-3), never local component state — [Command.DeckCueHeldChanged] is the only writer.
     * `@Transient` (NOT serialized, so a restored session always starts at `false`): a held cue
     * must never leak across a save/restore, the same transient-only character as a real jog
     * press/phase gesture, which is also never persisted (AC-5).
     */
    @Transient
    val cueHeld: Boolean = false,
)
