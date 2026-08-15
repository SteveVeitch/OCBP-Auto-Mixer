package com.ocbpautomixer.core.audio

import com.ocbpautomixer.core.metadata.AudioSource
import java.util.concurrent.atomic.AtomicBoolean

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
 */
class Deck(
    private val decodePort: DecodePort,
    private val pushFrames: (FloatArray, Int) -> Int,
) {
    @Volatile
    private var decoder: TrackDecoder? = null

    @Volatile
    var transportState: DeckTransportState = DeckTransportState.STOPPED
        private set

    /** Review, code review 2026-08-15: set when [load] or the decode-ahead loop hits an
     *  unexpected failure (a `canDecode` false-positive, a corrupt/truncated file mid-stream,
     *  a codec stall) - callers should surface this as the AC-5 "can't be played" message
     *  rather than let the exception propagate uncaught. Cleared on the next successful [load]. */
    @Volatile
    var lastError: String? = null
        private set

    private val running = AtomicBoolean(false)
    private var ioThread: Thread? = null

    /** AC-5: false if [source] cannot be decoded on this target - callers must show the "can't play" message and not call [load]/[play]. */
    fun canLoad(source: AudioSource): Boolean = decodePort.canDecode(source)

    /**
     * Loads [source], stopping any track already playing on this deck first. `canDecode`
     * (called by UI layers via [canLoad]) does not guarantee [DecodePort.openDecoder] succeeds
     * (review, code review 2026-08-15: e.g. Android's `MediaCodec.configure` can still fail for a
     * MIME type `MediaExtractor` reported as present) - a failure here is caught, recorded in
     * [lastError], and never left as an uncaught exception for the caller (typically a UI click
     * handler) to crash on.
     */
    fun load(source: AudioSource) {
        stop()
        lastError = null
        decoder = try {
            decodePort.openDecoder(source)
        } catch (e: Exception) {
            lastError = "This file can't be played on this device."
            null
        }
    }

    fun play() {
        if (decoder == null) return
        transportState = DeckTransportState.PLAYING
        if (running.compareAndSet(false, true)) {
            val thread = Thread(::decodeAheadLoop, "ocbp-deck-decode-io")
            thread.isDaemon = true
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
        transportState = DeckTransportState.STOPPED
        running.set(false)
        ioThread?.join(JOIN_TIMEOUT_MS)
        ioThread = null
        decoder?.close()
        decoder = null
    }

    /** True once the decode-ahead thread has genuinely finished consuming the whole stream. */
    val isAtEndOfStream: Boolean
        get() = decoder == null && transportState == DeckTransportState.STOPPED

    private fun decodeAheadLoop() {
        val chunk = FloatArray(CHUNK_FRAMES * CHANNELS)
        while (running.get()) {
            if (transportState != DeckTransportState.PLAYING) {
                Thread.sleep(IDLE_POLL_MS)
                continue
            }
            val currentDecoder = decoder
            if (currentDecoder == null) {
                running.set(false)
                break
            }
            // Review, code review 2026-08-15: a thrown exception here (malformed/truncated file,
            // codec stall) used to kill this daemon thread silently while transportState stayed
            // PLAYING forever - now caught, recorded, and the deck stops cleanly instead.
            val framesDecoded = try {
                currentDecoder.decodeNextChunk(chunk)
            } catch (e: Exception) {
                lastError = "Playback stopped - this file could not be decoded."
                currentDecoder.close()
                decoder = null
                transportState = DeckTransportState.STOPPED
                running.set(false)
                break
            }
            if (framesDecoded <= 0) {
                // End of stream - stop cleanly rather than spin on decodeNextChunk returning 0.
                currentDecoder.close()
                decoder = null
                transportState = DeckTransportState.STOPPED
                running.set(false)
                break
            }
            var offsetFrames = 0
            while (offsetFrames < framesDecoded && running.get() && transportState == DeckTransportState.PLAYING) {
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
                }
            }
        }
    }

    private companion object {
        const val CHUNK_FRAMES = 4_096
        const val CHANNELS = 2
        const val JOIN_TIMEOUT_MS = 2_000L
        const val IDLE_POLL_MS = 20L
        const val BACKOFF_MS = 5L
    }
}
