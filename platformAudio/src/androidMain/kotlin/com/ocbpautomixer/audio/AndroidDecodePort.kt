package com.ocbpautomixer.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaExtractor.SEEK_TO_CLOSEST_SYNC
import android.net.Uri
import com.ocbpautomixer.core.audio.DecodePort
import com.ocbpautomixer.core.audio.TrackDecoder
import com.ocbpautomixer.core.metadata.AudioSource

private const val OUTPUT_SAMPLE_RATE = 48_000
private const val DEQUEUE_TIMEOUT_US = 10_000L

/**
 * Android [DecodePort] (Story 2.3, AD-13/AD-23): `MediaExtractor` + `MediaCodec` (synchronous
 * buffer-queue API - simpler to reason about than async callbacks at this scale, and never
 * touches the real-time audio thread either way). `MediaExtractor` resolves `content://` URIs
 * natively (no cache-copy needed, unlike Story 1.2's jaudiotagger seam) via its own
 * `Context`/`Uri` overload.
 */
class AndroidDecodePort(private val context: Context) : DecodePort {
    override fun canDecode(source: AudioSource): Boolean {
        val extractor = MediaExtractor()
        return try {
            when (source) {
                is AudioSource.ContentUri -> extractor.setDataSource(context, Uri.parse(source.uri), null)
                is AudioSource.FilePath -> extractor.setDataSource(source.path)
            }
            (0 until extractor.trackCount).any { i ->
                extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }
        } catch (e: Exception) {
            false
        } finally {
            extractor.release()
        }
    }

    override fun openDecoder(source: AudioSource): TrackDecoder = AndroidTrackDecoder(context, source)
}

private class AndroidTrackDecoder(context: Context, source: AudioSource) : TrackDecoder {
    private val extractor = MediaExtractor()
    private val codec: MediaCodec
    private val sourceSampleRate: Int
    private val sourceChannelCount: Int
    private var sawInputEos = false
    private var sawOutputEos = false
    private var pendingStereo: FloatArray = FloatArray(0)
    private var pendingFrames = 0
    private var pendingOffsetFrames = 0
    private val bufferInfo = MediaCodec.BufferInfo()

    // Story 2.9 (FR-2.2/AC-3): read once from the MediaFormat at decoder-open time (metadata
    // only - never touches the codec/render path). -1L if the KEY_DURATION key is absent
    // (MediaFormat's own contract allows this, rare but real).
    private val cachedTotalFrames: Long

    init {
        when (source) {
            is AudioSource.ContentUri -> extractor.setDataSource(context, Uri.parse(source.uri), null)
            is AudioSource.FilePath -> extractor.setDataSource(source.path)
        }
        val trackIndex = (0 until extractor.trackCount).firstOrNull { i ->
            extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: throw IllegalArgumentException("No audio track found")
        extractor.selectTrack(trackIndex)
        val format = extractor.getTrackFormat(trackIndex)
        sourceSampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        sourceChannelCount = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val mime = format.getString(MediaFormat.KEY_MIME) ?: throw IllegalArgumentException("Missing MIME type")
        cachedTotalFrames = if (format.containsKey(MediaFormat.KEY_DURATION)) {
            val durationUs = format.getLong(MediaFormat.KEY_DURATION)
            durationUs * OUTPUT_SAMPLE_RATE / 1_000_000L
        } else {
            -1L
        }

        codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()
    }

    override fun decodeNextChunk(out: FloatArray): Int {
        val outFrames = out.size / 2
        var written = 0

        while (written < outFrames) {
            if (pendingOffsetFrames >= pendingFrames) {
                if (!fillPendingBuffer()) break // true end-of-stream, nothing more to decode
            }
            val available = pendingFrames - pendingOffsetFrames
            if (available <= 0) {
                if (sawOutputEos) break
                continue
            }
            val toCopy = minOf(available, outFrames - written)
            pendingStereo.copyInto(
                destination = out,
                destinationOffset = written * 2,
                startIndex = pendingOffsetFrames * 2,
                endIndex = (pendingOffsetFrames + toCopy) * 2,
            )
            pendingOffsetFrames += toCopy
            written += toCopy
        }
        return written
    }

    /** Feeds the codec's input side and drains one output buffer into [pendingStereo]. Returns false once fully drained at end-of-stream. */
    private fun fillPendingBuffer(): Boolean {
        // Review, code review 2026-08-15: bounded retry, not an infinite loop - a genuinely
        // stuck codec (hardware/driver fault) must eventually surface as a failure (caught by
        // Deck's decodeAheadLoop try/catch) rather than hang the IO thread forever.
        var attempts = 0
        while (attempts < MAX_FILL_ATTEMPTS) {
            attempts++
            if (!sawInputEos) {
                val inputIndex = codec.dequeueInputBuffer(DEQUEUE_TIMEOUT_US)
                if (inputIndex >= 0) {
                    val inputBuffer = codec.getInputBuffer(inputIndex)
                    val sampleSize = inputBuffer?.let { extractor.readSampleData(it, 0) } ?: -1
                    if (sampleSize < 0) {
                        codec.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        sawInputEos = true
                    } else {
                        codec.queueInputBuffer(inputIndex, 0, sampleSize, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }

            val outputIndex = codec.dequeueOutputBuffer(bufferInfo, DEQUEUE_TIMEOUT_US)
            if (outputIndex >= 0) {
                val outputBuffer = codec.getOutputBuffer(outputIndex)
                if (bufferInfo.size > 0 && outputBuffer != null) {
                    val shortBuffer = outputBuffer.order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                    val sampleCount = bufferInfo.size / 2
                    val frameCount = sampleCount / sourceChannelCount
                    val stereoAtSourceRate = FloatArray(frameCount * 2)
                    for (i in 0 until frameCount) {
                        val left = shortBuffer.get(i * sourceChannelCount) / 32768.0f
                        val right = if (sourceChannelCount >= 2) shortBuffer.get(i * sourceChannelCount + 1) / 32768.0f else left
                        stereoAtSourceRate[i * 2] = left
                        stereoAtSourceRate[i * 2 + 1] = right
                    }
                    codec.releaseOutputBuffer(outputIndex, false)
                    pendingStereo = AudioResampler.resampleStereo(stereoAtSourceRate, frameCount, sourceSampleRate, OUTPUT_SAMPLE_RATE)
                    pendingFrames = pendingStereo.size / 2
                    pendingOffsetFrames = 0
                    if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        sawOutputEos = true
                    }
                    return pendingFrames > 0 || !sawOutputEos
                } else {
                    codec.releaseOutputBuffer(outputIndex, false)
                    if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        sawOutputEos = true
                        return false
                    }
                }
            } else if (outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (sawOutputEos) return false
                // Review, code review 2026-08-15: this used to return false here even when more
                // input was still coming (normal codec warm-up/buffering before the first output
                // frame emerges) - the caller treated that as genuine end-of-stream and stopped
                // the track before it ever played. Retry instead; only MAX_FILL_ATTEMPTS of
                // "still nothing" gives up, and only real EOS (both flags set above) returns
                // false definitively.
                continue
            }
            // INFO_OUTPUT_FORMAT_CHANGED / INFO_OUTPUT_BUFFERS_CHANGED: nothing to do, loop again.
        }
        throw IllegalStateException("MediaCodec produced no output after $MAX_FILL_ATTEMPTS attempts - possible decoder stall")
    }

    override fun seekTo(outputFrame: Long) {
        // Convert 48 kHz output frames to microseconds (MediaExtractor's native time unit).
        val timeUs = outputFrame * 1_000_000L / OUTPUT_SAMPLE_RATE
        extractor.seekTo(timeUs, SEEK_TO_CLOSEST_SYNC)
        codec.flush()
        // Reset staged-but-unwritten frames and EOS flags so the next decode starts fresh.
        pendingOffsetFrames = pendingFrames
        sawInputEos = false
        sawOutputEos = false
    }

    override fun close() {
        codec.stop()
        codec.release()
        extractor.release()
    }

    override fun totalFrames(): Long = cachedTotalFrames

    private companion object {
        // 500 attempts * 10ms dequeue timeout = up to ~5s of genuine buffering/stall tolerance
        // before giving up - generous for codec warm-up, bounded against a truly stuck decoder.
        const val MAX_FILL_ATTEMPTS = 500
    }
}
