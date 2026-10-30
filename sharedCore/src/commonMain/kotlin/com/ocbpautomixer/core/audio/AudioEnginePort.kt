package com.ocbpautomixer.core.audio

import com.ocbpautomixer.core.core.DeckId

/**
 * The render graph's committed-state channel (Story 2.1 introduced it to prove the lock-free
 * publish/read discipline; Story 2.5 built the full MixerState/command-pipeline/reducer as the
 * control-side authority this snapshot is projected FROM — this type remains the render-side
 * half of that split, and Story 3.2 adds [schedule] to it: the per-deck frame-position targets
 * the control side has committed for the real-time path to evaluate).
 *
 * Still deliberately NOT a second MixerState: only values the real-time path actually consumes
 * belong here. Master volume and the crossfader crossed this boundary in Story 2.18
 * ([masterVolume]/[crossfaderGains]); EQ crossed it in Story 2.19 ([eqCoefficients]) — all three
 * because the real-time path genuinely consumes them now, not speculatively.
 */
data class RenderSnapshot(
    val testToneAmplitude: Float = 0f,
    val testToneFrequencyHz: Float = 0f,
    /** Story 3.2: the committed bar-boundary schedule; defaults to [MixSchedule.NONE] (no deck scheduled). */
    val schedule: MixSchedule = MixSchedule.NONE,
    /**
     * Story 3.4 (AD-16): each deck's committed playback tempo — a time-stretch factor the render
     * side feeds to its SoundTouch stretch path (`1f` = no stretch, the identity; values below 1
     * slow the deck down, above 1 speed it up). Absent entry = identity (`1f`), the same "absent
     * = identity" convention as every other per-deck map here. Consumed per-deck (not a global).
     */
    val tempos: Map<DeckId, Float> = emptyMap(),
    /**
     * Story 3.4, Task 3: each deck's committed gain envelope ([GainRamp], evaluated against that
     * deck's own audible position — AD-21's per-deck transition-envelope node). Absent entry =
     * identity gain ([GainRamp.IDENTITY_GAIN]). Never mutated after publish.
     */
    val envelopes: Map<DeckId, GainRamp> = emptyMap(),
    /**
     * Story 2.18: the "master" render-graph stage (AD-2) — a single final gain applied AFTER the
     * two decks are summed, right before the sink. Defaults to `1f` (unity/identity) so any code
     * path that never publishes a mixer-levels snapshot (a raw engine test, the Story 2.1 soak
     * harnesses) behaves exactly as before this story.
     */
    val masterVolume: Float = 1f,
    /**
     * Story 2.18: each deck's precomputed equal-power crossfader gain ([CrossfaderCurve]),
     * applied per-deck BEFORE the mixer sum, multiplied together with (never replacing) that same
     * deck's [envelopes] entry. Absent entry = identity gain `1f` — same "absent = identity"
     * convention as [tempos]/[envelopes], so a bare `RenderSnapshot()` leaves every existing
     * caller's output unaffected (Story 2.18 AC-6).
     */
    val crossfaderGains: Map<DeckId, Float> = emptyMap(),
    /**
     * Story 2.19: each deck's precomputed 3-band EQ coefficients ([EqCurve]), applied per-deck
     * immediately after time-stretch and BEFORE [envelopes]/[crossfaderGains] (AD-2's exact chain
     * order: stretch → EQ → gain). Absent entry = [DeckEqCoefficients.IDENTITY] (flat/pass-through)
     * — same "absent = identity" convention as every other per-deck map here.
     */
    val eqCoefficients: Map<DeckId, DeckEqCoefficients> = emptyMap(),
    /**
     * Story 5.13 (AD-25): each deck's committed jog rate-bend ([JogBend]), evaluated by the render
     * side as a consumer-side fractional resampler immediately after the read/stretch stage and
     * BEFORE [eqCoefficients] (AD-2's chain order: stretch → jog-bend → EQ → gain). Absent entry =
     * identity (no bend) — the same "absent = identity" convention as every other per-deck map
     * here. Keyed in master-audible frame space ([AudioEnginePort.audiblePositionFrames]). Never
     * mutated after publish; a stale entry past its window evaluates as identity (AC-7).
     */
    val jogBends: Map<DeckId, JogBend> = emptyMap(),
)

/**
 * Pure port (AD-18 dependency-inversion pattern, established in Epic 1 for
 * TagExtractor/DatabaseDriverFactory/LibraryPicker): sharedCore defines the shape,
 * platformAudio implements the concrete real-time engine (Oboe on Android,
 * javax.sound.sampled on desktop), and composeApp's composition root wires the
 * concrete instance in. sharedCore must never depend on platformAudio.
 */
interface AudioEnginePort {
    /** Opens the output stream/line and starts the real-time render loop. */
    fun start()

    /** Stops and releases the output stream/line. Safe to call when not started. */
    fun stop()

    /**
     * Publishes a new committed snapshot for the render callback / writer thread to
     * read on its next cycle. Must be safe to call from the control thread while the
     * render callback is concurrently reading the previous snapshot (AD-14) - never
     * blocks, never mutates a value already handed to the render side in place.
     */
    fun publish(snapshot: RenderSnapshot)

    /**
     * Monotonic frame counter advanced ONLY by the real-time audio callback /
     * dedicated writer thread (AD-20) - never wall-clock, never advanced by this
     * getter itself. Nothing outside the audio callback/writer-thread and tests
     * may advance the clock.
     *
     * A single **global**, engine-uptime counter (frames handed to the sink since [start]) -
     * NOT per-deck, NOT a track position. See [audiblePositionFrames] (Story 2.13) for the
     * per-deck equivalent this method deliberately is not.
     */
    fun currentFrame(): Long

    /**
     * Total underrun events observed since [start] (AD-13 policy: emit silence and
     * keep the clock advancing, never replan/hold - this counter is for
     * verification/logging, not remediation).
     */
    fun underrunCount(): Long

    /**
     * Story 2.13 (Prep D, AD-20): the true render-side audible position for [deckId], in 48 kHz
     * frames - how many frames the real-time mix stage has actually read out of that deck's
     * decode ring for genuine output. Advanced ONLY inside the audio callback / dedicated writer
     * thread (same discipline as [currentFrame]), and only by frames genuinely consumed - a
     * partial/underrun read for this deck advances it by the short-read count only, never a full
     * callback's frame count (real silence is not simulated track progress). Resets to 0 on
     * [clearDecodedTrackSource] for that deck.
     *
     * This is deliberately one of **three** distinct "position" numbers in this codebase - do not
     * confuse them:
     * 1. [currentFrame] - a single global engine-uptime counter, not per-deck.
     * 2. `Deck.positionFrames` (sharedCore `jvmAndAndroidMain`) - a per-deck **decode-ahead**
     *    proxy, advanced at ring-*write* time, running measurably ahead of this value by up to
     *    the decode-ahead ring's ~3s capacity. Powers the progress-line UI (FR-2.2) unchanged.
     * 3. This method - a per-deck **true render-side** position, advanced at ring-*read* (real
     *    output) time. The primitive Story 3.2's future bar/beat-aligned scheduling will read;
     *    this port does NOT itself provide any frame-position target / scheduling mechanism -
     *    that remains Story 3.2's job, built on top of this true position.
     */
    fun audiblePositionFrames(deckId: DeckId): Long

    /**
     * Story 3.2 (AD-20): monotonic per-deck count of committed schedule targets whose frame has
     * been passed by that deck's TRUE audible position (see [audiblePositionFrames]) since the
     * last reset ([clearDecodedTrackSource] for that deck, or an engine stop/start). Advanced
     * ONLY inside the real-time path — the audio callback / dedicated writer thread, same
     * discipline as [currentFrame] and [audiblePositionFrames] — never by this getter, never by
     * the control thread. This is the control-thread-observable "schedule slot closed" signal:
     * consumers (Stories 3.4/3.6) decide how to await it; nothing here wakes anyone.
     *
     * Closure is underrun-honest by construction: evaluation compares against the framesRead-
     * advanced audible position only, so an underrun delays slot closure by exactly the missing
     * frames and never fakes completion. A paused deck's slots cannot close (its audible position
     * is frozen). Targets correspond to counter values via [DeckSchedule.baseCompletedTargets],
     * keeping indices consistent across republishes.
     */
    fun completedScheduleTargets(deckId: DeckId): Int

    /**
     * Story 2.3: pushes decoded audio frames (interleaved stereo float, 48 kHz - AD-15) from a
     * deck's decode-ahead IO thread (AD-13) into the real-time sink's decode ring buffer. Returns
     * the number of FRAMES actually accepted (may be less than [count] if the ring is full - the
     * caller must retry the remainder, never block here). Never call from the real-time audio
     * thread itself - this is a control/IO-thread-side write into the ring the audio thread reads.
     *
     * Story 2.10: [deckId] routes the frames into that deck's own per-deck ring buffer - each
     * deck feeds an independent ring, and the render callback mixes all active decks together
     * (deck-agnostic [Deck] stays unchanged; the composition root binds the deck's identity when
     * it wires [Deck.pushFrames] to this port).
     */
    fun pushDecodedFrames(deckId: DeckId, frames: FloatArray, count: Int): Int

    /** Story 2.10: [deckId] scopes the source switch to that deck's ring - each deck toggles independently, deck 1 and deck 2 can both be live at once. */
    fun useDecodedTrackSource(deckId: DeckId)

    /** Story 2.10: [deckId] scopes the clear to that deck's ring - discards that deck's buffered decoded frames and switches it back to silence/test-tone mode. */
    fun clearDecodedTrackSource(deckId: DeckId)

    /**
     * Story 2.3 review: pauses/resumes the decoded-track source without discarding buffered
     * frames. While paused, the real-time sink emits silence and does NOT drain the ring buffer -
     * unlike [clearDecodedTrackSource], resuming continues exactly where playback left off with
     * zero data loss (Task 3's "PAUSED/STOPPED feed silence" requirement).
     *
     * Story 2.10: [deckId] scopes the pause to that deck - one deck can be paused while the other
     * keeps sounding.
     */
    fun setDecodedSourcePaused(deckId: DeckId, paused: Boolean)

    /**
     * Story 5.1: lightweight position reset for seek — flushes the decode ring, resets the
     * render-side audible position counter to [audibleTargetFrame], and retires any active
     * stretcher, but does NOT disengage the decoded source ([useDecodedTrackSource] is not
     * undone). This lets the decoder reposition and re-fill from the new position without a full
     * clear/re-engage cycle.
     *
     * Post-ship review fix: [audibleTargetFrame] MUST be in the same POST-STRETCH "audible"
     * frame space [audiblePositionFrames] itself reports (every [com.ocbpautomixer.core.core.schedule.BarPhaseMath]
     * bar-boundary lookup is keyed off that space) — callers seeking by a SOURCE/decode-ahead
     * frame value (e.g. [com.ocbpautomixer.core.audio.Deck.positionFrames]) must divide by the
     * deck's committed tempo first (mirroring `MixerController.armCommittedTransition`'s own
     * `totalFrames / tempo` conversion). The original implementation always reset to a bare `0`
     * regardless of where in the track the seek landed, permanently desyncing the audible counter
     * from the track's own [com.ocbpautomixer.core.analysis.BeatGrid.startFrame] anchor for the
     * rest of that track.
     */
    fun seekResetDeckPosition(deckId: DeckId, audibleTargetFrame: Long)
}
