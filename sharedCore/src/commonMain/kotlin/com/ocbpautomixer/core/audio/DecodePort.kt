package com.ocbpautomixer.core.audio

import com.ocbpautomixer.core.metadata.AudioSource

/**
 * Pure port (AD-18): sharedCore defines the shape, platformAudio implements the concrete decode
 * kernels (Android MediaExtractor/MediaCodec, desktop JavaSound/JLayer - AD-13/AD-23).
 */
interface DecodePort {
    /** AD-23's "decodable on this target" pool predicate: true if [openDecoder] is expected to succeed. */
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

    /** Releases all decoder resources. Safe to call more than once. */
    fun close()
}
