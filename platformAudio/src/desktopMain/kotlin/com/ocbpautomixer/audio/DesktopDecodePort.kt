package com.ocbpautomixer.audio

import com.ocbpautomixer.core.audio.DecodePort
import com.ocbpautomixer.core.audio.TrackDecoder
import com.ocbpautomixer.core.metadata.AudioSource
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import javax.sound.sampled.AudioFormat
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
private class WavTrackDecoder(file: File) : TrackDecoder {
    private val stream = AudioSystem.getAudioInputStream(file)
    private val format = stream.format
    private val bytesPerFrame = format.frameSize
    private val sourceChannels = format.channels
    private val sourceSampleRate = format.sampleRate.toInt()
    private val bitsPerSample = format.sampleSizeInBits
    private val bigEndian = format.isBigEndian
    private var pendingStereo: FloatArray = FloatArray(0)
    private var pendingFrames = 0
    private var pendingOffsetFrames = 0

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

    override fun close() {
        stream.close()
    }

    private companion object {
        const val SOURCE_CHUNK_FRAMES = 4_096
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

    override fun close() {
        bitstream.close()
    }
}
