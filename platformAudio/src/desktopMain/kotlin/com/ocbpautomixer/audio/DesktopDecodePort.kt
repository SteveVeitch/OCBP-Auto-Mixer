package com.ocbpautomixer.audio

import com.ocbpautomixer.core.audio.DecodePort
import com.ocbpautomixer.core.audio.TrackDecoder
import com.ocbpautomixer.core.metadata.AudioSource
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import javax.sound.sampled.AudioSystem
import javazoom.jl.decoder.Bitstream
import javazoom.jl.decoder.Decoder
import javazoom.jl.decoder.SampleBuffer

private const val OUTPUT_SAMPLE_RATE = 48_000

/**
 * Desktop [DecodePort] (Story 2.3, AD-23): wav via `javax.sound.sampled`, mp3 via JLayer
 * (`javazoom:jlayer:1.0.1`, pinned during this story's build spike - resolves and decodes real
 * MP3 files on the desktop JVM, no other coordinate needed). Declares mp3+wav only - desktop
 * format parity is explicitly capped there (AD-23, FLAC DEFERRED).
 */
class DesktopDecodePort : DecodePort {
    override fun canDecode(source: AudioSource): Boolean {
        val path = (source as? AudioSource.FilePath)?.path ?: return false
        return when (path.substringAfterLast('.', "").lowercase()) {
            "wav", "mp3" -> true
            else -> false
        }
    }

    override fun openDecoder(source: AudioSource): TrackDecoder {
        val path = (source as? AudioSource.FilePath)?.path
            ?: throw IllegalArgumentException("DesktopDecodePort only decodes FilePath sources")
        return when (path.substringAfterLast('.', "").lowercase()) {
            "wav" -> WavTrackDecoder(File(path))
            "mp3" -> Mp3TrackDecoder(File(path))
            else -> throw IllegalArgumentException("Unsupported format: $path")
        }
    }
}

/** Decodes a WAV file to 48 kHz stereo float PCM via `javax.sound.sampled`. */
private class WavTrackDecoder(private val file: File) : TrackDecoder {
    private var stream = AudioSystem.getAudioInputStream(file)
    private val format = stream.format
    private val bytesPerFrame = format.frameSize
    private val sourceChannels = format.channels
    private val sourceSampleRate = format.sampleRate.toInt()
    private val bitsPerSample = format.sampleSizeInBits
    private val bigEndian = format.isBigEndian
    private var pendingStereo: FloatArray = FloatArray(0)
    private var pendingFrames = 0
    private var pendingOffsetFrames = 0

    /**
     * Bug fix (Story 5.1 review, post-ship): cumulative 48 kHz OUTPUT frames this decoder has
     * ever emitted from [decodeNextChunk] (including frames discarded by [seekTo] itself) — the
     * single source of truth for "where the underlying stream cursor actually is," in the same
     * units [seekTo]'s [outputFrame] parameter uses. Without this, [seekTo] had no way to tell
     * an ABSOLUTE target frame (the interface contract) apart from a RELATIVE distance to skip
     * from wherever `stream` currently sat — it skipped `outputFrame` MORE frames forward from
     * the CURRENT position instead of TO that position, silently overshooting by however much of
     * the track had already played before the seek (root cause of a real on-device bug: seeking
     * ~10% forward mid-track caused genuine end-of-stream far earlier than the displayed total,
     * because every seek after the first compounded the already-elapsed position on top of the
     * intended target).
     */
    private var framesConsumedSoFar: Long = 0

    override fun decodeNextChunk(out: FloatArray): Int {
        val outFrames = out.size / 2
        var written = 0

        while (written < outFrames) {
            if (pendingOffsetFrames >= pendingFrames) {
                if (!decodeOneSourceChunk()) break // end of stream
            }
            val available = pendingFrames - pendingOffsetFrames
            if (available <= 0) break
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
        framesConsumedSoFar += written
        return written
    }

    /**
     * Reads and resamples one source chunk into [pendingStereo]. Review, code review
     * 2026-08-15: previously any resampled frames beyond the caller's `out` size were silently
     * dropped every call (no carry-over) for any non-48kHz source - now staged in
     * [pendingStereo]/[pendingOffsetFrames], matching [Mp3TrackDecoder]'s/`AndroidTrackDecoder`'s
     * pattern, so nothing decoded is ever discarded.
     */
    private fun decodeOneSourceChunk(): Boolean {
        val rawBytes = ByteArray(SOURCE_CHUNK_FRAMES * bytesPerFrame)
        val bytesRead = stream.readNBytes(rawBytes, 0, rawBytes.size)
        val framesRead = if (bytesPerFrame > 0) bytesRead / bytesPerFrame else 0
        if (framesRead <= 0) return false

        val mono = if (sourceChannels == 1) FloatArray(framesRead) else null
        val stereo = if (sourceChannels >= 2) FloatArray(framesRead * 2) else null

        var byteOffset = 0
        val bytesPerSample = bitsPerSample / 8
        for (frame in 0 until framesRead) {
            for (channel in 0 until sourceChannels) {
                val sample = readSample(rawBytes, byteOffset, bytesPerSample, bigEndian)
                byteOffset += bytesPerSample
                when {
                    sourceChannels == 1 -> mono!![frame] = sample
                    channel < 2 -> stereo!![frame * 2 + channel] = sample
                    // Extra channels beyond stereo are dropped (desktop parity is stereo).
                }
            }
        }

        val stereoBuffer = mono?.let { AudioResampler.monoToStereo(it, framesRead) } ?: stereo!!
        pendingStereo = AudioResampler.resampleStereo(stereoBuffer, framesRead, sourceSampleRate, OUTPUT_SAMPLE_RATE)
        pendingFrames = pendingStereo.size / 2
        pendingOffsetFrames = 0
        return true
    }

    private fun readSample(bytes: ByteArray, offset: Int, bytesPerSample: Int, bigEndian: Boolean): Float = when (bytesPerSample) {
        2 -> {
            val b0 = bytes[offset].toInt() and 0xFF
            val b1 = bytes[offset + 1].toInt() and 0xFF
            val raw = if (bigEndian) (b0 shl 8) or b1 else (b1 shl 8) or b0
            val signed = raw.toShort().toInt()
            signed / 32768.0f
        }
        1 -> ((bytes[offset].toInt() and 0xFF) - 128) / 128.0f
        else -> 0f // Unsupported bit depth - fail closed to silence rather than misread bytes.
    }

    /**
     * Seeks ABSOLUTELY to [outputFrame] (bug fix, Story 5.1 review — see [framesConsumedSoFar]'s
     * KDoc). A forward target decode-and-discards the DELTA from the current cursor; a backward
     * target re-opens the file from byte 0 (`AudioInputStream` cannot rewind) and decode-and-
     * discards from there — both paths converge on the same "decode via [decodeNextChunk] into a
     * scratch buffer" mechanism so [framesConsumedSoFar] and [pendingStereo]/[pendingOffsetFrames]
     * always stay consistent with the real stream position, whichever direction the seek moved.
     */
    override fun seekTo(outputFrame: Long) {
        if (outputFrame < framesConsumedSoFar) {
            stream.close()
            stream = AudioSystem.getAudioInputStream(file)
            framesConsumedSoFar = 0
            pendingFrames = 0
            pendingOffsetFrames = 0
        }
        val discardChunk = FloatArray(SEEK_DISCARD_CHUNK_FRAMES * 2)
        while (framesConsumedSoFar < outputFrame) {
            val decoded = decodeNextChunk(discardChunk)
            if (decoded <= 0) break // end of stream reached before the target
        }
    }

    override fun close() {
        stream.close()
    }

    /**
     * Story 2.9 (FR-2.2/AC-3): [stream.frameLength] (source-rate frames, already held by
     * `AudioInputStream`) converted to this port's 48 kHz output-frame contract. Returns `-1L`
     * (unknown, not a zero-length track) if the WAV header didn't specify a frame length
     * (`AudioSystem.NOT_SPECIFIED`) - a metadata-only read, no decode/render-graph involvement.
     */
    override fun totalFrames(): Long {
        val sourceFrameLength = stream.frameLength
        if (sourceFrameLength < 0 || sourceFrameLength.toInt() == AudioSystem.NOT_SPECIFIED) return -1L
        return (sourceFrameLength * OUTPUT_SAMPLE_RATE.toDouble() / sourceSampleRate).toLong()
    }

    private companion object {
        const val SOURCE_CHUNK_FRAMES = 4_096
        const val SEEK_DISCARD_CHUNK_FRAMES = 4_096
    }
}

/** Decodes an MP3 file to 48 kHz stereo float PCM via JLayer. */
private class Mp3TrackDecoder(file: File) : TrackDecoder {
    private val input = BufferedInputStream(FileInputStream(file))
    private val bitstream = Bitstream(input)
    private val decoder = Decoder()
    private var pendingStereo: FloatArray = FloatArray(0)
    private var pendingFrames = 0
    private var pendingOffsetFrames = 0
    private var sourceSampleRate = OUTPUT_SAMPLE_RATE

    // Story 2.9 (FR-2.2/AC-3): a best-effort CBR-style duration ESTIMATE, computed once at
    // construction time via a throwaway Bitstream peek at the first frame header (JLayer's
    // Header.bitrate() is only available once a frame header has been read) - never
    // frame-accurate for VBR files, and deliberately never presented as such (see this story's
    // Dev Notes). Does not consume/disturb the real `bitstream` used for actual playback decode.
    private val estimatedTotalFrames: Long = estimateTotalFrames(file)

    private fun estimateTotalFrames(file: File): Long {
        return try {
            BufferedInputStream(FileInputStream(file)).use { peekInput ->
                val header = Bitstream(peekInput).readFrame() ?: return -1L
                val bitrateBps = header.bitrate()
                // review, code review 2026-08-16: a hostile/corrupted header reporting an
                // implausibly low but positive bitrate (Story 1.5's "reads fail closed" precedent
                // for malformed tags) would otherwise blow up durationSeconds toward
                // Double.MAX_VALUE, which .toLong() silently clamps to Long.MAX_VALUE rather than
                // throwing - a garbage, permanently-near-zero progress line instead of a crash.
                // 8_000bps is below the lowest real MP3 bitrate (MPEG-1 Layer III's floor is
                // 32kbps; this margin also tolerates MPEG-2.5/free-format edge cases) - anything
                // lower is treated the same as "no usable bitrate," matching the existing
                // bitrateBps <= 0 fallback below.
                if (bitrateBps < 8_000) return -1L
                val durationSeconds = file.length() * 8.0 / bitrateBps
                (durationSeconds * OUTPUT_SAMPLE_RATE).toLong()
            }
        } catch (e: Exception) {
            -1L
        }
    }

    override fun decodeNextChunk(out: FloatArray): Int {
        val outFrames = out.size / 2
        var written = 0

        while (written < outFrames) {
            if (pendingOffsetFrames >= pendingFrames) {
                if (!decodeOneMp3Frame()) break // end of stream
            }
            val available = pendingFrames - pendingOffsetFrames
            val toCopy = minOf(available, outFrames - written)
            if (toCopy <= 0) break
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

    /** Decodes one MP3 frame via JLayer, resamples it to 48 kHz stereo, and stages it in [pendingStereo]. Returns false at end-of-stream. */
    private fun decodeOneMp3Frame(): Boolean {
        val header = bitstream.readFrame() ?: return false
        val sampleBuffer = decoder.decodeFrame(header, bitstream) as SampleBuffer
        bitstream.closeFrame()

        sourceSampleRate = sampleBuffer.sampleFrequency
        val channels = sampleBuffer.channelCount
        val pcm = sampleBuffer.buffer
        val frameCount = sampleBuffer.bufferLength / channels

        val stereoAtSourceRate = FloatArray(frameCount * 2)
        for (i in 0 until frameCount) {
            val left = pcm[i * channels] / 32768.0f
            val right = if (channels >= 2) pcm[i * channels + 1] / 32768.0f else left
            stereoAtSourceRate[i * 2] = left
            stereoAtSourceRate[i * 2 + 1] = right
        }

        val resampled = AudioResampler.resampleStereo(stereoAtSourceRate, frameCount, sourceSampleRate, OUTPUT_SAMPLE_RATE)
        pendingStereo = resampled
        pendingFrames = resampled.size / 2
        pendingOffsetFrames = 0
        return true
    }

    override fun seekTo(outputFrame: Long) {
        // JLayer has no random-access API; decode-and-discard MP3 frames until the accumulated
        // output (48 kHz) frames reach the target. Expensive but correct — this runs on the IO
        // thread, never the real-time audio thread.
        var accumulatedOutputFrames = 0L
        val discardChunk = FloatArray(SEEK_DISCARD_CHUNK_FRAMES * 2) // stereo
        while (accumulatedOutputFrames < outputFrame) {
            val decoded = decodeNextChunk(discardChunk)
            if (decoded <= 0) break
            accumulatedOutputFrames += decoded
        }
        // Discard any staged-but-unwritten frames from the partial last chunk (if we overshot).
        pendingOffsetFrames = pendingFrames
    }

    override fun close() {
        bitstream.close()
    }

    override fun totalFrames(): Long = estimatedTotalFrames

    private companion object {
        const val SEEK_DISCARD_CHUNK_FRAMES = 4_096
    }
}
