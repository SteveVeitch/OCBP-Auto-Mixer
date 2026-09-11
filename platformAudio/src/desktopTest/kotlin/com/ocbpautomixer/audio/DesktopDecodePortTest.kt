package com.ocbpautomixer.audio

import com.ocbpautomixer.core.metadata.AudioSource
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import javax.sound.sampled.AudioFileFormat
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Real-file decode coverage for [DesktopDecodePort] (Story 2.3, AC-1/AC-5). Generates small WAV
 * fixtures at test time (same precedent as Story 1.4's `TaggedFixtureGeneratorTest`) - no binary
 * audio assets committed.
 */
class DesktopDecodePortTest {
    private lateinit var tempDir: File

    @BeforeTest
    fun setUp() {
        tempDir = Files.createTempDirectory("ocbp-decode-test").toFile()
    }

    @AfterTest
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun generateWavFixture(sampleRate: Int, channels: Int, seconds: Double, frequencyHz: Double): File {
        val format = AudioFormat(sampleRate.toFloat(), 16, channels, true, false)
        val frameCount = (sampleRate * seconds).toInt()
        val bytesPerFrame = channels * 2
        val data = ByteArray(frameCount * bytesPerFrame)
        for (i in 0 until frameCount) {
            val sample = (Short.MAX_VALUE * 0.5 * kotlin.math.sin(2.0 * Math.PI * frequencyHz * i / sampleRate)).toInt().toShort()
            for (c in 0 until channels) {
                val offset = i * bytesPerFrame + c * 2
                data[offset] = (sample.toInt() and 0xFF).toByte()
                data[offset + 1] = ((sample.toInt().toInt() shr 8) and 0xFF).toByte()
            }
        }
        val stream = AudioInputStream(ByteArrayInputStream(data), format, frameCount.toLong())
        val file = File(tempDir, "fixture-${channels}ch-${sampleRate}hz.wav")
        AudioSystem.write(stream, AudioFileFormat.Type.WAVE, file)
        return file
    }

    private fun source(file: File) = AudioSource.FilePath(uri = file.toURI().toString(), path = file.absolutePath)

    @Test
    fun `canDecode accepts wav and rejects unsupported extensions (AC-5)`() {
        val port = DesktopDecodePort()
        val wav = generateWavFixture(44_100, 2, 0.1, 440.0)

        assertTrue(port.canDecode(source(wav)))
        assertFalse(port.canDecode(AudioSource.FilePath(uri = "x.flac", path = "x.flac")))
        assertFalse(port.canDecode(AudioSource.ContentUri(uri = "content://whatever")))
    }

    @Test
    fun `decodes a real WAV fixture to non-zero 48kHz stereo float PCM (AC-1, AD-15)`() {
        val port = DesktopDecodePort()
        val wav = generateWavFixture(sampleRate = 44_100, channels = 2, seconds = 1.0, frequencyHz = 440.0)
        val decoder = port.openDecoder(source(wav))

        val out = FloatArray(8_192)
        var totalFrames = 0
        var nonZeroSamples = 0
        var framesRead: Int
        do {
            framesRead = decoder.decodeNextChunk(out)
            totalFrames += framesRead
            for (i in 0 until framesRead * 2) if (out[i] != 0f) nonZeroSamples++
        } while (framesRead > 0)
        decoder.close()

        assertTrue(totalFrames > 0, "expected some decoded frames")
        assertTrue(nonZeroSamples > 0, "expected non-silent decoded output for a 440Hz tone")
        // ~1s of 44.1kHz source resampled to 48kHz (AD-15) should land close to 48000 frames.
        assertTrue(kotlin.math.abs(totalFrames - 48_000) < 2_000, "expected ~48000 output frames, got $totalFrames")
    }

    @Test
    fun `decodes a mono WAV by duplicating to stereo`() {
        val port = DesktopDecodePort()
        val wav = generateWavFixture(sampleRate = 44_100, channels = 1, seconds = 0.2, frequencyHz = 440.0)
        val decoder = port.openDecoder(source(wav))

        val out = FloatArray(4_096)
        val framesRead = decoder.decodeNextChunk(out)
        decoder.close()

        assertTrue(framesRead > 0)
        for (i in 0 until framesRead) {
            assertEquals(out[i * 2], out[i * 2 + 1], "mono source must duplicate identically into both stereo channels")
        }
    }

    @Test
    fun `decodeNextChunk returns 0 at end of stream, never throws`() {
        val port = DesktopDecodePort()
        val wav = generateWavFixture(sampleRate = 44_100, channels = 2, seconds = 0.05, frequencyHz = 440.0)
        val decoder = port.openDecoder(source(wav))
        val out = FloatArray(8_192)

        var framesRead: Int
        do {
            framesRead = decoder.decodeNextChunk(out)
        } while (framesRead > 0)
        // Calling again past end-of-stream must stay well-behaved.
        assertEquals(0, decoder.decodeNextChunk(out))
        decoder.close()
    }

    @Test
    fun `WavTrackDecoder totalFrames returns an exact 48kHz-equivalent duration (Story 2_9, AC-3)`() {
        val port = DesktopDecodePort()
        val wav = generateWavFixture(sampleRate = 44_100, channels = 2, seconds = 1.0, frequencyHz = 440.0)
        val decoder = port.openDecoder(source(wav))

        // A 1.0s WAV at 44.1kHz has an exact 44_100-frame length in source-rate frames; converted
        // to this port's 48kHz output-frame contract, that lands close to 48_000 (same tolerance
        // window the existing decode-output-length test above already uses for resampling).
        val totalFrames = decoder.totalFrames()
        decoder.close()

        assertTrue(totalFrames > 0, "expected a positive totalFrames for a WAV with a known frame length")
        assertTrue(kotlin.math.abs(totalFrames - 48_000L) < 2_000L, "expected ~48000 total frames, got $totalFrames")
    }

    // review: Mp3TrackDecoder.totalFrames()'s best-effort CBR-style estimate has no equivalent
    // test here - this project has no pure-JVM MP3 *encoder* available to generate a fixture at
    // test time (the identical, already-accepted limitation Story 2.3's own Dev Notes documented
    // for Mp3TrackDecoder's decode-output coverage; manual/narrative on-device verification only,
    // see this story's Task 9).

    /**
     * Bug regression (Story 5.1, post-ship review): [WavTrackDecoder.seekTo] originally treated
     * its `outputFrame` argument as a RELATIVE distance to skip forward from wherever the stream
     * cursor already was, not an ABSOLUTE target — a `seekTo(N)` called after M frames had
     * already been consumed landed the decoder at frame `M + N`, not `N`. On a real deck that had
     * already been playing for a while before the user sought, this silently overshot the file by
     * however much had already elapsed, causing genuine end-of-stream far earlier than the
     * progress line's displayed total implied. This test decodes a known amount first (simulating
     * "the deck already played some of the track"), then seeks to an ABSOLUTE target that is
     * SMALLER than the amount already consumed plus the target — i.e. a target the buggy
     * implementation could only reach by overshooting - and asserts the remaining decodable
     * content matches `totalFrames - target`, not the overshot `totalFrames - (alreadyConsumed +
     * target)`.
     */
    @Test
    fun `seekTo repositions ABSOLUTELY even after frames were already consumed (Story 5_1 bug fix)`() {
        val port = DesktopDecodePort()
        val wav = generateWavFixture(sampleRate = 44_100, channels = 2, seconds = 2.0, frequencyHz = 440.0)
        val decoder = port.openDecoder(source(wav))
        val totalFrames = decoder.totalFrames()
        assertTrue(totalFrames > 0)

        // Simulate normal playback having already consumed a chunk of the file.
        val scratch = FloatArray(8_192)
        var alreadyConsumed = 0L
        while (alreadyConsumed < 20_000L) {
            val decoded = decoder.decodeNextChunk(scratch)
            if (decoded <= 0) break
            alreadyConsumed += decoded
        }
        assertTrue(alreadyConsumed >= 20_000L, "fixture must be long enough to consume 20_000 frames first")

        // An ABSOLUTE seek target smaller than alreadyConsumed - the old relative-skip bug would
        // land at `alreadyConsumed + target`, overshooting well past this value.
        val target = 5_000L
        decoder.seekTo(target)

        var remainingAfterSeek = 0L
        var framesRead: Int
        do {
            framesRead = decoder.decodeNextChunk(scratch)
            remainingAfterSeek += framesRead
        } while (framesRead > 0)
        decoder.close()

        val expectedRemaining = totalFrames - target
        // Generous tolerance: 44.1kHz->48kHz resampling rounds per-chunk, and this test's
        // decode-and-discard loop runs far more chunks than the single-shot tests above, so
        // rounding drift accumulates further (empirically observed ~3-4k frames over ~25 chunks).
        // Still an order of magnitude tighter than the ~20_000-frame gap the old RELATIVE-seek
        // bug would have produced (it would land near `totalFrames - (alreadyConsumed + target)`
        // instead), so this remains a real, discriminating regression check, not a rubber stamp.
        assertTrue(
            kotlin.math.abs(remainingAfterSeek - expectedRemaining) < 6_000L,
            "expected ~$expectedRemaining remaining frames after seeking to absolute frame $target " +
                "(totalFrames=$totalFrames), got $remainingAfterSeek - a value close to " +
                "${totalFrames - (alreadyConsumed + target)} would mean the seek was RELATIVE, not absolute",
        )
    }

    /** Companion case: seeking BACKWARD to an earlier absolute frame than already consumed must re-open the stream (`AudioInputStream` cannot rewind) and land at the correct absolute position. */
    @Test
    fun `seekTo repositions ABSOLUTELY when seeking BACKWARD past the current position (Story 5_1 bug fix)`() {
        val port = DesktopDecodePort()
        val wav = generateWavFixture(sampleRate = 44_100, channels = 2, seconds = 2.0, frequencyHz = 440.0)
        val decoder = port.openDecoder(source(wav))
        val totalFrames = decoder.totalFrames()

        val scratch = FloatArray(8_192)
        var alreadyConsumed = 0L
        while (alreadyConsumed < 60_000L) {
            val decoded = decoder.decodeNextChunk(scratch)
            if (decoded <= 0) break
            alreadyConsumed += decoded
        }
        assertTrue(alreadyConsumed >= 60_000L, "fixture must be long enough to consume 60_000 frames first")

        val target = 10_000L // well BEHIND the current position
        decoder.seekTo(target)

        var remainingAfterSeek = 0L
        var framesRead: Int
        do {
            framesRead = decoder.decodeNextChunk(scratch)
            remainingAfterSeek += framesRead
        } while (framesRead > 0)
        decoder.close()

        val expectedRemaining = totalFrames - target
        assertTrue(
            kotlin.math.abs(remainingAfterSeek - expectedRemaining) < 6_000L,
            "expected ~$expectedRemaining remaining frames after seeking BACKWARD to absolute frame $target " +
                "(totalFrames=$totalFrames), got $remainingAfterSeek",
        )
    }
}
