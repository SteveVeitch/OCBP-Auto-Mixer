package com.ocbpautomixer.core.audio

import com.ocbpautomixer.core.metadata.AudioSource

/**
 * Pure port (AD-18): sharedCore defines the shape, platformAudio implements the concrete decode
 * kernels (Android MediaExtractor/MediaCodec, desktop JavaSound/JLayer - AD-13/AD-23).
 */
interface DecodePort {
    /**
     * AD-23's "decodable on this target" pool predicate: true if [openDecoder] is expected to
     * succeed. This is a fast pre-check only (container/extension inspection — Android parses the
     * container via `MediaExtractor` and checks for an audio-prefixed MIME type; desktop checks
     * the file extension) — it never configures/starts a real codec, so it does **not** guarantee
     * [openDecoder] succeeds, or even returns at all.
     *
     * **Story 2.12 (Prep C):** the full "decodable on this target" contract a future candidate
     * pool (Prep E / Story 3.1 — not built by this port) can rely on is this predicate **plus** a
     * bounded [openDecoder] attempt: `Deck.canLoad` (this method) is the fast filter, and
     * `Deck.load` now bounds its own wait on the actual open (`loadTimeoutMs`, default 5s) so a
     * hang (a stuck `MediaCodec.configure()`/`.start()`, or an unbounded JLayer resync) can never
     * block a caller indefinitely — see `Deck`'s class KDoc. This port's own implementations
     * (`AndroidDecodePort`, `DesktopDecodePort`) and this method's container/extension-check
     * semantics are unchanged by Story 2.12; no pool/queue/no-repeat construct is introduced here.
     */
    fun canDecode(source: AudioSource): Boolean

    /** Opens a decoder for [source]. Only call when [canDecode] is true. */
    fun openDecoder(source: AudioSource): TrackDecoder
}

/**
 * A single track's decode session. All output is 48 kHz stereo interleaved float PCM (AD-15) -
 * resampling/channel conversion happens inside the implementation, never at the sink.
 */
interface TrackDecoder {
    /**
     * Decodes the next chunk of audio into [out] (interleaved stereo float frames), returning the
     * number of FRAMES written (not samples - a frame is one sample per channel). Returns 0 at
     * end-of-stream. Runs on the caller's thread - callers must use a dedicated IO thread (AD-13),
     * never the real-time audio thread.
     */
    fun decodeNextChunk(out: FloatArray): Int

    /**
     * Total track duration expressed in 48 kHz output frames (Story 2.9, FR-2.2/AC-3 — matches
     * this port's own all-output-is-48kHz-stereo contract). Returns `-1L` if the duration cannot
     * be cheaply determined at decoder-open time (e.g. a VBR MP3 with no reliable header field) —
     * callers must treat `-1` as *unknown*, never as a zero-length track.
     */
    fun totalFrames(): Long

    /**
     * Repositions the decoder to [outputFrame] (in 48 kHz output frames, matching [decodeNextChunk]'s
     * output contract). After this call, the next [decodeNextChunk] returns audio from that position.
     *
     * The implementation may need to decode-and-discard frames to reach the target (MP3 has no
     * random-access API; WAV can seek the underlying stream). This method runs on the caller's
     * IO thread — never the real-time audio thread.
     *
     * Bounds: 0 <= [outputFrame] < [totalFrames]. Callers must clamp; this method does not validate.
     * After a seek, any pending staged frames in [decodeNextChunk]'s internal buffer are discarded.
     */
    fun seekTo(outputFrame: Long)

    /** Releases all decoder resources. Safe to call more than once. */
    fun close()
}
