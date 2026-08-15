package com.ocbpautomixer.core.metadata

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class JvmTagWriterTest {

    private val writer = JvmTagWriter()
    private val extractor = JvmTagExtractor()

    @Test
    fun `story 2-4 - writes bpm and key then reads them back unchanged (AC-3, AC-4 round trip)`() {
        val file = File.createTempFile("ocbp", ".wav").also { it.delete() }
        writeWav(file)

        val wrote = writer.writeAnalysisTags(
            source = AudioSource.FilePath(uri = file.absolutePath, path = file.absolutePath),
            bpm = 128f,
            musicalKey = "8A",
        )
        assertTrue(wrote, "write-back should succeed for a plain local file")

        val result = extractor.extract(AudioSource.FilePath(uri = file.absolutePath, path = file.absolutePath))
        assertTrue(result is TagReadResult.Ok)
        assertEquals(128f, result.tags?.bpm)
        assertEquals("8A", result.tags?.musicalKey)
    }

    @Test
    fun `story 2-4 - rounds a fractional bpm to the conventional integer tag string`() {
        val file = File.createTempFile("ocbp", ".wav").also { it.delete() }
        writeWav(file)

        writer.writeAnalysisTags(
            source = AudioSource.FilePath(uri = file.absolutePath, path = file.absolutePath),
            bpm = 127.6f,
            musicalKey = null,
        )

        val result = extractor.extract(AudioSource.FilePath(uri = file.absolutePath, path = file.absolutePath))
        assertTrue(result is TagReadResult.Ok)
        assertEquals(128f, result.tags?.bpm)
    }

    @Test
    fun `story 2-4 - writing to a content uri source is unsupported on desktop and fails closed`() {
        val wrote = writer.writeAnalysisTags(
            source = AudioSource.ContentUri("content://media/external/audio/1"),
            bpm = 128f,
            musicalKey = "8A",
        )
        assertTrue(!wrote)
    }

    @Test
    fun `story 2-4 - a write to a nonexistent file fails closed rather than throwing`() {
        val missing = File("C:/definitely/not/here.wav")
        val wrote = writer.writeAnalysisTags(
            source = AudioSource.FilePath(uri = missing.path, path = missing.path),
            bpm = 128f,
            musicalKey = "8A",
        )
        assertTrue(!wrote)
    }

    @Test
    fun `story 2-4 - review - a non-finite bpm is rejected rather than silently clamped`() {
        val file = File.createTempFile("ocbp", ".wav").also { it.delete() }
        writeWav(file)

        val wrote = writer.writeAnalysisTags(
            source = AudioSource.FilePath(uri = file.absolutePath, path = file.absolutePath),
            bpm = Float.POSITIVE_INFINITY,
            musicalKey = "8A",
        )

        assertTrue(!wrote, "an Infinity bpm must be rejected, not clamped to Int.MAX_VALUE")
        val result = extractor.extract(AudioSource.FilePath(uri = file.absolutePath, path = file.absolutePath))
        assertTrue(result is TagReadResult.Ok)
        assertEquals(null, result.tags?.bpm, "the original file must be untouched by a rejected write")
    }

    @Test
    fun `story 2-4 - review - an implausibly large bpm is rejected`() {
        val file = File.createTempFile("ocbp", ".wav").also { it.delete() }
        writeWav(file)

        val wrote = writer.writeAnalysisTags(
            source = AudioSource.FilePath(uri = file.absolutePath, path = file.absolutePath),
            bpm = 9999f,
            musicalKey = "8A",
        )

        assertTrue(!wrote)
    }

    @Test
    fun `story 2-4 - review - a failed write leaves the original file completely untouched (atomic write-then-replace)`() {
        val file = File.createTempFile("ocbp", ".wav").also { it.delete() }
        writeWav(file)
        val originalBytes = file.readBytes()

        // An implausible bpm is rejected before any temp file is even created/moved.
        writer.writeAnalysisTags(
            source = AudioSource.FilePath(uri = file.absolutePath, path = file.absolutePath),
            bpm = -5f,
            musicalKey = "8A",
        )

        assertTrue(originalBytes.contentEquals(file.readBytes()), "a rejected/failed write must never touch the original file's bytes")
        // No leftover temp file should remain in the same directory.
        val leftovers = file.parentFile?.listFiles { f -> f.name.contains("ocbp-tagwrite") } ?: emptyArray()
        assertTrue(leftovers.isEmpty(), "no temp write-back artifact should be left behind")
    }

    /** Minimal 16-bit mono PCM WAV, silence — matches the fixture convention already used across Story 1.x/2.x tests. */
    private fun writeWav(file: File) {
        val sampleRate = 44100
        val dataSize = sampleRate * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray())
        header.putInt(36 + dataSize)
        header.put("WAVE".toByteArray())
        header.put("fmt ".toByteArray())
        header.putInt(16)
        header.putShort(1)
        header.putShort(1)
        header.putInt(sampleRate)
        header.putInt(sampleRate * 2)
        header.putShort(2)
        header.putShort(16)
        header.put("data".toByteArray())
        header.putInt(dataSize)
        file.outputStream().use { out ->
            out.write(header.array())
            out.write(ByteArray(dataSize))
        }
    }
}
