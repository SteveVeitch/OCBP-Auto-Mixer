package com.ocbpautomixer.core.audio

import com.ocbpautomixer.core.metadata.AudioSource
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Seed deck orchestration (Story 2.3) - this is NOT Story 2.5's real MixerState/command-pipeline/
 * reducer. `play()`/`pause()`/`stop()` are seed transport commands called directly; Story 2.5
 * wraps these in the real command/action pipeline routed through a single reducer (same
 * forward-reference resolution Story 2.1 used for `RenderSnapshot` and Story 2.2 used for
 * "commit requires analysis").
 *
 * Owns one decode session and a background decode-ahead IO thread (AD-13: "decode runs on
 * dedicated IO threads, one per deck, separate from the control thread") that keeps [pushFrames]
 * fed. [pushFrames] is the seam into whichever real-time sink platformAudio provides (via
 * `AudioEnginePort.pushDecodedFrames`) - `Deck` itself never touches platformAudio directly
 * (AD-18).
 *
 * Placed in `jvmAndAndroidMain` (not `commonMain`) because it uses `java.lang.Thread` - both of
 * sharedCore's actual targets (`androidTarget()`, `jvm()`) are JVM-family, matching the
 * `jvmAndAndroidMain` precedent already established for `SnapshotHolder` (Story 2.1) and
 * jaudiotagger (Story 1.2).
 *
 * **Story 2.12 (Prep C) — bounded [load]:** `canLoad`/`DecodePort.canDecode` is a fast pre-check
 * only; it never guarantees [DecodePort.openDecoder] returns at all (a stuck Android
 * `MediaCodec.configure()`/`.start()`, or an unbounded JLayer `Bitstream` resync, can hang
 * indefinitely with nothing throwing — the confirmed cause of the "Blush"-style Epic-1
 * placeholder-row hang, Epic 2 retro readiness gap #5). [load] now runs the actual open attempt
 * on a background daemon thread and bounds its own wait to [loadTimeoutMs] via `Thread.join` — a
 * hang surfaces as the same [lastError] "can't be played" message instead of blocking the caller
 * forever. Native decode calls cannot be safely force-stopped, so a genuinely stuck attempt is
 * left running in the background past the timeout (an accepted, bounded cost: one extra daemon
 * thread pinned on a stuck native call until it eventually returns or the JVM exits — never the
 * audio callback thread, so AD-14's lock-free real-time constraint is untouched). [loadGeneration]
 * guards against that orphaned attempt ever clobbering a later, different [load]/[stop] call: the
 * background thread only writes [decoder]/[totalFrames]/[lastError] if its own generation still
 * matches the current one at the moment it completes — the exact same stale-dispatch discipline
 * Story 2.11's `DeckAnalysisResolved` trackId guard already established for this project.
 */
class Deck(
    private val decodePort: DecodePort,
    private val loadTimeoutMs: Long = 5_000L,
    private val pushFrames: (FloatArray, Int) -> Int,
) {
    @Volatile
    private var decoder: TrackDecoder? = null

    /** The [AudioSource] currently loaded - retained so [decodeAheadLoop]'s bounded
     *  decoder-failure recovery can reopen and resync the decoder (desktop JLayer's
     *  [TrackDecoder.seekTo] re-decodes-and-discards from the file start, so the stream itself
     *  need not be reopened from a random position; only the decoder object is recreated). */
    @Volatile
    private var source: AudioSource? = null

    @Volatile
    var transportState: DeckTransportState = DeckTransportState.STOPPED
        private set

    /** Review, code review 2026-08-15: set when [load] or the decode-ahead loop hits an
     *  unexpected failure (a `canDecode` false-positive, a corrupt/truncated file mid-stream,
     *  a codec stall) - callers should surface this as the AC-5 "can't be played" message
     *  rather than let the exception propagate uncaught. Cleared on the next successful [load].
     *  Story 2.12: also set when the bounded [load] timeout expires before the background open
     *  attempt completes - the same message, since from the caller's perspective both are simply
     *  "this file can't be played." */
    @Volatile
    var lastError: String? = null
        private set

    /**
     * Story 2.9 (FR-2.2/AC-3): decode-ahead playback position, in 48 kHz output frames — an
     * honest, documented proxy for decode-ahead PROGRESS, not true audible playback position.
     * AD-13's decode-ahead margin means the ring buffer (and therefore this counter) runs
     * measurably ahead of what is actually sounding at any given instant. Accumulated from the
     * exact same `accepted`-frames count [decodeAheadLoop] already computes as a side effect of
     * feeding the ring buffer via [pushFrames] (Story 2.3) — no new decode/render-graph work.
     *
     * Story 2.13 (Prep D, AD-20): this proxy still powers the progress-line UI unchanged (FR-2.2
     * has no sample-accuracy requirement). For the true render-side/audible position — how many
     * frames the real-time mix stage has actually consumed from this deck's ring for genuine
     * output — see `AudioEnginePort.audiblePositionFrames`, a deliberately separate number this
     * field is never replaced by or reconciled with.
     */
    @Volatile
    var positionFrames: Long = 0
        private set

    /** Frames the current decoder has actually emitted in 48 kHz output frames — accumulated from
     *  every successful [TrackDecoder.decodeNextChunk] return, INCLUDING while [transportState] is
     *  [DeckTransportState.HELD] (unlike [positionFrames], which deliberately stays at 0 during a
     *  hold so the progress projection never shows a deck that hasn't sounded yet). This counter
     *  is the exact continuation point (in the source's own frame timeline) the decode-failure
     *  recovery reopens and resyncs to. Cleared on [load] and [stop], repositioned by [seekTo]. */
    @Volatile
    internal var decodedFramesProduced: Long = 0
        private set

    /** Monotonic budget for [decodeAheadLoop]'s decode-failure recovery — after [MAX_DECODE_RECOVERY_ATTEMPTS]
     *  reopen-and-resync incidents on one load the deck hard-fails with [lastError] rather than
     *  exercising a genuinely corrupt file forever (the genuine-EOF case costs exactly one). */
    private var decodeRecoveryAttempts = 0

    /** [decodedFramesProduced] at the most recent recovery resync (-1 = none yet this load). An
     *  exception with the decoder at the SAME position as this is thrown again is the decoder's
     *  end-of-stream artifact re-throwing on the final frames (see [decodeAheadLoop]) — treated as
     *  clean EOS, not a recovery-budget burn. Cleared on [load] and [stop]. */
    private var lastRecoveryResync: Long = -1

    /** Total track duration in 48 kHz output frames, read once from [TrackDecoder.totalFrames] at [load] time. `-1` = duration unknown, not a zero-length track. */
    @Volatile
    var totalFrames: Long = -1
        private set

    private val running = AtomicBoolean(false)

    /**
     * sprint-change 2026-09-09 (follow-up): made `internal` so the naive decode-ahead thread
     * priority discipline (see [DECODE_AHEAD_THREAD_PRIORITY]) is assertable in `jvmTest` —
     * the same test seam pattern `DesktopAudioEngine` uses for its render-graph stages.
     */
    internal var ioThread: Thread? = null

    /**
     * Story 2.12 (Prep C): incremented on every [load] and every [stop] (regardless of whether a
     * follow-up [load] happens). The background open thread launched by [load] captures its own
     * generation number and only applies its result if this counter still matches when it
     * finishes — a late-arriving open (or failure) from a superseded attempt is always a safe
     * no-op (close-and-discard) rather than a silent state corruption.
     *
     * Review, code review 2026-08-16: the generation check and the [decoder]/[totalFrames]/
     * [lastError] writes it guards must happen atomically together - reading [loadGeneration] and
     * writing those fields as separate, unsynchronized statements left a real (if narrow) window
     * where a concurrent [stop]/[load] could bump the generation *between* the check and the
     * write, letting a stale attempt still land its decoder. [loadLock] closes that window: both
     * the generation bump ([stop]'s and [load]'s own) and the background thread's check-and-write
     * now happen under the same monitor, so the two can never interleave.
     */
    private val loadGeneration = AtomicLong(0)

    /** Review, code review 2026-08-16: guards [loadGeneration] reads/bumps together with the
     *  background open thread's check-and-write in [load], closing the TOCTOU race described on
     *  [loadGeneration]'s own KDoc. */
    private val loadLock = Any()

    /** AC-5: false if [source] cannot be decoded on this target - callers must show the "can't play" message and not call [load]/[play]. */
    fun canLoad(source: AudioSource): Boolean = decodePort.canDecode(source)

    /**
     * Loads [source], stopping any track already playing on this deck first. `canDecode`
     * (called by UI layers via [canLoad]) does not guarantee [DecodePort.openDecoder] succeeds
     * (review, code review 2026-08-15: e.g. Android's `MediaCodec.configure` can still fail for a
     * MIME type `MediaExtractor` reported as present) - a failure here is caught, recorded in
     * [lastError], and never left as an uncaught exception for the caller (typically a UI click
     * handler) to crash on.
     *
     * Story 2.12 (Prep C): `canDecode` also does not guarantee [DecodePort.openDecoder] *returns
     * at all* — the actual open attempt now runs on a background daemon thread, and this method
     * bounds its own wait to [loadTimeoutMs] (`Thread.join`). A timeout sets [lastError] to the
     * same "can't be played" message and returns immediately; it does not interrupt the
     * background thread (native decode calls cannot be safely force-stopped). See the class KDoc
     * for the [loadGeneration] guard that keeps a late-arriving result from that orphaned attempt
     * from ever corrupting a subsequent, different [load]/[stop] call. A late arrival that
     * *succeeds* without being superseded clears any timeout-set [lastError] too (review, code
     * review 2026-08-16) - a deck must never simultaneously carry a playable decoder and a stale
     * "can't be played" message.
     */
    fun load(source: AudioSource) {
        stop()
        this.source = source
        lastError = null
        positionFrames = 0
        decodedFramesProduced = 0
        decodeRecoveryAttempts = 0
        lastRecoveryResync = -1
        totalFrames = -1
        val myGeneration = synchronized(loadLock) { loadGeneration.incrementAndGet() }

        val openThread = Thread({
            val opened = try {
                decodePort.openDecoder(source)
            } catch (t: Throwable) {
                synchronized(loadLock) {
                    if (loadGeneration.get() == myGeneration) {
                        lastError = "This file can't be played on this device."
                    }
                }
                return@Thread
            }
            // Story 2.9: a totalFrames() failure (a malformed/truncated header, an unexpected
            // decoder-specific exception) must never fail the whole load - fall back to -1
            // (unknown) and keep lastError reserved for a genuine decode failure only. Computed
            // BEFORE the generation check (review, code review 2026-08-16) so the synchronized
            // section below is a pure check-and-write with no further work (and therefore no
            // further race window) inside it.
            val openedTotalFrames = try {
                opened.totalFrames()
            } catch (e: Exception) {
                -1L
            }
            synchronized(loadLock) {
                if (loadGeneration.get() != myGeneration) {
                    // A newer load()/stop() superseded this attempt while it was in flight
                    // (including the case where this exact attempt already timed out below) —
                    // never adopt a stale decoder onto whatever the deck is doing now.
                    opened.close()
                    return@Thread
                }
                totalFrames = openedTotalFrames
                decoder = opened
                // Review, code review 2026-08-16: a late-but-unsuperseded success must clear any
                // "can't be played" message the timeout branch below already set - the deck is
                // now genuinely playable and must not keep reporting the earlier failure.
                lastError = null
            }
        }, "ocbp-deck-open")
        openThread.isDaemon = true
        openThread.priority = DECODE_AHEAD_THREAD_PRIORITY
        openThread.start()
        try {
            openThread.join(loadTimeoutMs)
        } catch (e: InterruptedException) {
            // Review, code review 2026-08-16: join() can throw if the calling thread is
            // interrupted mid-wait - this method's own contract is "never an uncaught exception
            // for the caller," so restore the interrupt flag (standard Java convention) and fall
            // through to the same bounded-timeout handling below rather than propagating.
            Thread.currentThread().interrupt()
        }

        if (openThread.isAlive) {
            // Story 2.12, AC-1: bounded wait, not an infinite hang - a stuck MediaCodec.configure()/
            // .start() or an unbounded JLayer Bitstream resync never throws, so nothing else here
            // would ever surface a failure. The thread above keeps running in the background (see
            // class KDoc); its loadGeneration guard ensures it can never clobber a later attempt.
            synchronized(loadLock) {
                if (loadGeneration.get() == myGeneration) {
                    lastError = "This file can't be played on this device."
                }
            }
        }
    }

    /** sprint-change 2026-09-09 (deck-hold pre-decode); folded into a real [DeckTransportState.HELD]
     *  state by Story 3.12 (Decision A, architect Winston 2026-09-14). Starts the decode-ahead
     *  thread so it fills the ring while [transportState] moves to [DeckTransportState.HELD]
     *  (held for a deferred start) rather than staying overloaded onto STOPPED. This is the
     *  bridge between [load] (decoder ready, ring empty) and [play] (ring drained by the writer):
     *  without priming the held deck's decode ring is empty when [play] fires, so the writer
     *  underruns on the first ~few chunks (~49 at 10 ms each ≈ 0.5 s of stutter at the
     *  transition). With priming the decode-ahead thread fills the ring to capacity during the
     *  hold; [play] at the bar boundary flips [transportState] to PLAYING (the already-running
     *  decode thread stops idling and starts pushing frames) and the writer finds a full ring
     *  immediately — zero burst, plus the next track is decoded ahead of the mix as the auto-DJ
     *  design intended.
     *
     *  The decode-ahead loop runs at [DECODE_AHEAD_THREAD_PRIORITY] (same low-priority policy as
     *  [play]'s own thread). [play] on a held deck simply flips [transportState] to PLAYING
     *  without attempting to start a second thread ([running] is already true). [stop] flips
     *  [transportState] to STOPPED and joins the thread as usual.
     *
     *  Deck layout during a held hold:
     *  - [transportState] = HELD (projection reports the deck as held/warmed, mapped to "Paused"
     *    at the media-session boundary — Story 3.12 Decision C; decoder is present, so
     *    [isAtEndOfStream] is false — the natural-EOS sweep correctly skips this deck).
     *  - Engine-side: [AudioEnginePort.useDecodedTrackSource] already set;
     *    [AudioEnginePort.setDecodedSourcePaused] set to true by the caller; the writer skips
     *    the paused deck (no underrun while the ring fills).
     *  - Decode-ahead: thread running, fills decode ring to capacity then backs off (ring-full);
     *    positionFrames stays at 0 while held (sprint-change 2026-09-09: the prefill must not
     *    advance the projectable position - the incoming deck reports 0:00 until it actually
     *    plays, so the mix never appears out of phase by the prefill amount; the guard lives in
     *    [decodeAheadLoop]).
     */
    fun prime() {
        if (decoder == null) return
        transportState = DeckTransportState.HELD
        if (running.compareAndSet(false, true)) {
            val thread = Thread(::decodeAheadLoop, "ocbp-deck-decode-io")
            thread.isDaemon = true
            thread.priority = DECODE_AHEAD_THREAD_PRIORITY
            ioThread = thread
            thread.start()
        }
    }

    fun play() {
        if (decoder == null) return
        transportState = DeckTransportState.PLAYING
        if (running.compareAndSet(false, true)) {
            val thread = Thread(::decodeAheadLoop, "ocbp-deck-decode-io")
            thread.isDaemon = true
            // sprint-change 2026-09-09 (follow-up): decode-ahead must never time-slice the
            // real-time writer thread (ocbp-desktop-audio-writer / the Oboe callback). On desktop,
            // an auto-DJ that works means a second deck is preloaded/armed and decoding ahead
            // _permanently_; two normal-priority decode loops continuously descheduled the
            // writer, fully draining the 80 ms line between writes and counting an underrun
            // every 10 ms chunk (the "storm" the failed run showed, still present after the
            // analysis-lane fix). The decode loop feeds a ring with ~2-3 s of headroom, so its
            // latency is never audible; running it at MIN_PRIORITY (mirroring ANALYSIS_DISPATCHER),
            // the writer always wins its slot while decode still saturates the box's idle cores.
            thread.priority = DECODE_AHEAD_THREAD_PRIORITY
            ioThread = thread
            thread.start()
        }
    }

    fun pause() {
        if (transportState == DeckTransportState.PLAYING) {
            transportState = DeckTransportState.PAUSED
        }
    }

    fun stop() {
        // Story 2.12 (Prep C): supersede any still-in-flight background open attempt even when no
        // follow-up load() happens - a bare stop() must be able to guard against a late arrival
        // resurrecting a decoder the user explicitly stopped (see class KDoc). Synchronized on
        // loadLock (review, code review 2026-08-16) so this bump can never interleave with the
        // background thread's own generation check-and-write in load().
        synchronized(loadLock) {
            loadGeneration.incrementAndGet()
        }
        transportState = DeckTransportState.STOPPED
        running.set(false)
        ioThread?.join(JOIN_TIMEOUT_MS)
        ioThread = null
        decoder?.close()
        decoder = null
        // Story 2.9: reset position only - totalFrames stays as-is until the next load() (a
        // stopped-but-still-loaded deck's total duration is still meaningful to show; DeckStopped/
        // DeckTransportSynced's existing semantics already clear nowPlayingTrackId on stop, which
        // is what actually blanks the UI).
        positionFrames = 0
        decodedFramesProduced = 0
        lastRecoveryResync = -1
    }

    /** True once the decode-ahead thread has genuinely finished consuming the whole stream. */
    val isAtEndOfStream: Boolean
        get() = decoder == null && transportState == DeckTransportState.STOPPED

    /**
     * Repositions playback to [targetFrame] (in 48 kHz output frames). Stops the decode-ahead
     * thread, flushes the ring buffer via [seekReset] (passed the CLAMPED target frame, so the
     * caller can reset the render-side position to a value that actually corresponds to this
     * seek rather than an unconditional `0` — post-ship review fix, see
     * `MixerController.onSeekRequested`'s KDoc for the coordinate-mismatch this closed),
     * repositions the decoder, resets [positionFrames], and resumes playback if the deck was
     * playing. If paused, stays paused at the new position. No-op when no decoder is loaded or
     * [targetFrame] is out of bounds.
     *
     * Runs on the control thread — the decode-thread join may block briefly (same bounded wait
     * as [stop]), and the decoder reposition may also block (MP3 decode-and-discard on desktop).
     */
    fun seekTo(targetFrame: Long, seekReset: (Long) -> Unit) {
        val currentDecoder = decoder ?: return
        val clampedFrame = targetFrame.coerceIn(0, (totalFrames - 1).coerceAtLeast(0))
        val wasPlaying = transportState == DeckTransportState.PLAYING

        // Stop the decode-ahead thread (same bounded join as [stop]).
        running.set(false)
        ioThread?.join(JOIN_TIMEOUT_MS)
        ioThread = null

        // Flush the ring buffer and reset the render-side position.
        seekReset(clampedFrame)

        // Reposition the decoder.
        try {
            currentDecoder.seekTo(clampedFrame)
        } catch (e: Exception) {
            lastError = "Seek failed - this file could not be decoded."
            transportState = DeckTransportState.STOPPED
            return
        }

        // Reset the decode-ahead proxy to the target.
        positionFrames = clampedFrame
        decodedFramesProduced = clampedFrame

        // Resume playback if the deck was playing.
        if (wasPlaying) {
            transportState = DeckTransportState.PLAYING
            if (running.compareAndSet(false, true)) {
                val thread = Thread(::decodeAheadLoop, "ocbp-deck-decode-io")
                thread.isDaemon = true
                thread.priority = DECODE_AHEAD_THREAD_PRIORITY
                ioThread = thread
                thread.start()
            }
        }
    }

    private fun decodeAheadLoop() {
        val chunk = FloatArray(CHUNK_FRAMES * CHANNELS)
        while (running.get()) {
            if (transportState != DeckTransportState.PLAYING && transportState != DeckTransportState.HELD) {
                Thread.sleep(IDLE_POLL_MS)
                continue
            }
            val currentDecoder = decoder
            if (currentDecoder == null) {
                running.set(false)
                break
            }
            // Decode-failure recovery (post-ship, jlayer huffman_decode AIOOBE): JLayer throws an
            // "Index 580 out of bounds for length 580" from LayerIIIDecoder.huffman_decode both on
            // genuinely corrupt frames AND as an end-of-stream artifact on the read past the final
            // frame - and, under the live multi-deck pipeline, on frames a single-threaded probe
            // decodes clean. A hard STOPPED here was killing the whole auto-mix (dead air at a
            // freed deck's release, loop collapse). Recovery: reopen the same source and resync to
            // [decodedFramesProduced] via [TrackDecoder.seekTo] (which, for these decoders,
            // re-decodes-and-discards from the file start) - the stream picks up exactly where it
            // died. Genuine EOF costs one recovery (resync returns 0 -> clean end-of-stream); a
            // mid-file glitch costs a short skip (~one MP3 frame, inaudible under the ring's
            // cushion); a really broken file exhausts the budget and hard-fails with the existing
            // message. The ring buffer is untouched by recovery, so the audible clock and any
            // scheduled mix targets never shift (AD-20 unaffected).
            val framesDecoded = try {
                currentDecoder.decodeNextChunk(chunk)
            } catch (e: Exception) {
                decodeRecoveryAttempts++
                // Freeze-hardening 2026-09-26 (recovery burn at EOF, live run): at a genuine
                // end-of-stream the decoder re-throws on the SAME final frames every re-open —
                // recovery resyncs to the unchanged [decodedFramesProduced] and the freshly-opened
                // decoder emits nothing new before throwing again. A repeat-resync at the identical
                // position (>0) is the decoder proving it cannot get past the tail, i.e. clean EOS:
                // treat it as such instead of burning the recovery budget re-opening and re-decoding
                // the tail (observed 9 x reopen+seekTo storm before budget exhaustion).
                if (decodedFramesProduced == lastRecoveryResync && decodedFramesProduced > 0L) {
                    println("[OCBP-MIX] deck decode-ahead CLEAN END OF STREAM via no-progress resync (attempt $decodeRecoveryAttempts, resync=$decodedFramesProduced)")
                    runCatching { currentDecoder.close() }
                    decoder = null
                    transportState = DeckTransportState.STOPPED
                    running.set(false)
                    break
                }
                lastRecoveryResync = decodedFramesProduced
                if (recoverFromDecodeException(e)) {
                    println("[OCBP-MIX] deck decode-ahead RECOVERY resync after ${e::class.simpleName} (attempt $decodeRecoveryAttempts, resync=$decodedFramesProduced)")
                    continue
                }
                println("[OCBP-MIX] deck decode-ahead RECOVERY EXHAUSTED after $decodeRecoveryAttempts attempts (${e::class.simpleName}: ${e.message})")
                lastError = "Playback stopped - this file could not be decoded."
                runCatching { currentDecoder.close() }
                decoder = null
                transportState = DeckTransportState.STOPPED
                running.set(false)
                break
            }
            if (framesDecoded <= 0) {
                // End of stream - stop cleanly rather than spin on decodeNextChunk returning 0.
                println("[OCBP-MIX] deck decode-ahead CLEAN END OF STREAM (no exception)")
                currentDecoder.close()
                decoder = null
                transportState = DeckTransportState.STOPPED
                running.set(false)
                break
            }
            decodedFramesProduced += framesDecoded
            var offsetFrames = 0
            while (offsetFrames < framesDecoded && running.get() && (transportState == DeckTransportState.PLAYING || transportState == DeckTransportState.HELD)) {
                val remainingFrames = framesDecoded - offsetFrames
                val slice = if (offsetFrames == 0) {
                    chunk
                } else {
                    chunk.copyOfRange(offsetFrames * CHANNELS, framesDecoded * CHANNELS)
                }
                val accepted = pushFrames(slice, remainingFrames)
                if (accepted <= 0) {
                    // Ring buffer full - back off briefly rather than busy-spinning the IO thread.
                    Thread.sleep(BACKOFF_MS)
                } else {
                    offsetFrames += accepted
                    // Story 2.9: decode-ahead position, accumulated from the exact same
                    // `accepted`-frames count already computed as a side effect of feeding the
                    // ring buffer - see positionFrames' own KDoc for the "decode-ahead proxy, not
                    // true audible position" caveat.
                    // sprint-change 2026-09-09 (deck-hold pre-decode): a HELD deck must NOT
                    // advance the position proxy while it only pre-fills its ring. The incoming
                    // deck's audible position starts at 0:00 on play, so the proxy must read 0:00
                    // too - otherwise the deck appears ~2-3s (the prefill) into its track before it
                    // ever sounds, and the mix reads as out of phase.
                    if (transportState != DeckTransportState.HELD) positionFrames += accepted
                }
            }
        }
    }

    /**
     * Post-ship decode-failure recovery (runs on the decode-ahead IO thread): closes the toast
     * decoder, reopens [source] fresh, and resyncs it to [decodedFramesProduced] (the exact frame
     * the dead decoder had already emitted). Returns true when the deck now has a healthy decoder
     * positioned to continue the stream; false when recovery is impossible (no source, reopen or
     * resync throws) and the caller hard-fails as before. The freshly opened decoder replaces
     * [decoder] so the loop's next iteration decodes the continuation. Never touches the decode
     * ring or transportState, so the audible clock and mix schedule are unaffected.
     */
    private fun recoverFromDecodeException(e: Exception): Boolean {
        if (decodeRecoveryAttempts > MAX_DECODE_RECOVERY_ATTEMPTS) return false
        val sourceToRecover = source
        if (sourceToRecover == null) return false
        return try {
            decoder?.close()
            val reopened = decodePort.openDecoder(sourceToRecover)
            reopened.seekTo(decodedFramesProduced)
            decoder = reopened
            true
        } catch (t: Throwable) {
            println("[OCBP-MIX] deck decode-ahead RECOVERY failed to reopen/resync: ${t::class.simpleName}: ${t.message}")
            false
        }
    }

    private companion object {
        const val CHUNK_FRAMES = 4_096
        const val CHANNELS = 2
        const val JOIN_TIMEOUT_MS = 2_000L
        const val IDLE_POLL_MS = 20L
        const val BACKOFF_MS = 5L
        /** Post-ship decode-failure budget: genuinely-corrupt files hard-fail after this many
         *  reopen-and-resync incidents; the genuine-EOF artifact costs exactly one. */
        const val MAX_DECODE_RECOVERY_ATTEMPTS = 8

        /**
         * sprint-change 2026-09-09 (follow-up): decode-ahead (and the bounded decoder-open) run
         * at MIN_PRIORITY on both targets. The real-time writer thread (`ocbp-desktop-audio-writer`
         * / the Oboe callback) must never be time-sliced by decode: two normal-priority decode
         * loops — the natural state once auto-DJ preloads the freed deck for the next transition —
         * persistently descheduled the writer on Windows and fully drained the 80 ms line between
         * writes, counting an underrun every 10 ms chunk. The decode loop feeds a ring with ~2-3 s
         * of headroom, so its own latency tail is never audible; the writer owns the strict real-
         * time slot. Mirrors [com.ocbpautomixer.core.core.ANALYSIS_DISPATCHER]'s thread policy
         * (same scheduled-priority rationale, AD-13's "never starve the writer").
         */
        const val DECODE_AHEAD_THREAD_PRIORITY = Thread.MIN_PRIORITY
    }
}
