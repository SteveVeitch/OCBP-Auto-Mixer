package com.ocbpautomixer.core.metadata

import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class JvmTagExtractorTest {

    private val extractor = JvmTagExtractor()

    @Test
    fun `extracts tags from a tagged wav fixture`() {
        val file = java.io.File.createTempFile("ocbp", ".wav").also { it.delete() }
        writeWav(file)
        val audioFile = AudioFileIO.read(file)
        val tag = audioFile.tagOrCreateAndSetDefault
        tag.setField(FieldKey.TITLE, "Test Title")
        tag.setField(FieldKey.ARTIST, "Test Artist")
        tag.setField(FieldKey.ALBUM, "Test Album")
        tag.setField(FieldKey.GENRE, "Drum & Bass")
        tag.setField(FieldKey.YEAR, "2020")
        AudioFileIO.write(audioFile)

        val result = extractor.extract(AudioSource.FilePath(uri = file.absolutePath, path = file.absolutePath))

        assertTrue(result is TagReadResult.Ok)
        val tags = result.tags
        assertEquals("Test Title", tags?.title)
        assertEquals("Test Artist", tags?.artist)
        assertEquals("Test Album", tags?.album)
        assertEquals("Drum & Bass", tags?.genre)
        assertEquals("2020", tags?.year)
    }

    @Test
    fun `story 2-4 - extracts bpm and key from a tagged wav fixture`() {
        val file = java.io.File.createTempFile("ocbp", ".wav").also { it.delete() }
        writeWav(file)
        val audioFile = AudioFileIO.read(file)
        val tag = audioFile.tagOrCreateAndSetDefault
        tag.setField(FieldKey.BPM, "128")
        tag.setField(FieldKey.KEY, "8A")
        AudioFileIO.write(audioFile)

        val result = extractor.extract(AudioSource.FilePath(uri = file.absolutePath, path = file.absolutePath))

        assertTrue(result is TagReadResult.Ok)
        assertEquals(128f, result.tags?.bpm)
        assertEquals("8A", result.tags?.musicalKey)
    }

    @Test
    fun `story 2-4 - tolerates a fractional bpm tag value`() {
        val file = java.io.File.createTempFile("ocbp", ".wav").also { it.delete() }
        writeWav(file)
        val audioFile = AudioFileIO.read(file)
        val tag = audioFile.tagOrCreateAndSetDefault
        tag.setField(FieldKey.BPM, "127.5")
        AudioFileIO.write(audioFile)

        val result = extractor.extract(AudioSource.FilePath(uri = file.absolutePath, path = file.absolutePath))

        assertTrue(result is TagReadResult.Ok)
        assertEquals(127.5f, result.tags?.bpm)
    }

    @Test
    fun `story 2-4 - a malformed non-numeric bpm tag is treated as absent, not a crash (AC-2 fall-through)`() {
        val file = java.io.File.createTempFile("ocbp", ".wav").also { it.delete() }
        writeWav(file)
        val audioFile = AudioFileIO.read(file)
        val tag = audioFile.tagOrCreateAndSetDefault
        // Hand-edited/corrupted BPM field - not parseable as a float.
        tag.setField(FieldKey.BPM, "not-a-number")
        AudioFileIO.write(audioFile)

        val result = extractor.extract(AudioSource.FilePath(uri = file.absolutePath, path = file.absolutePath))

        assertTrue(result is TagReadResult.Ok)
        assertEquals(null, result.tags?.bpm)
    }

    @Test
    fun `story 2-4 - bpm and key are null when no tag block is present`() {
        val file = java.io.File.createTempFile("ocbp", ".wav").also { it.delete() }
        writeWav(file)

        val result = extractor.extract(AudioSource.FilePath(uri = file.absolutePath, path = file.absolutePath))

        assertTrue(result is TagReadResult.Ok)
        assertEquals(null, result.tags?.bpm)
        assertEquals(null, result.tags?.musicalKey)
    }

    @Test
    fun `story 2-4 - review - an empty KEY field is treated as absent, not a crash (AC-2 fall-through)`() {
        val file = java.io.File.createTempFile("ocbp", ".wav").also { it.delete() }
        writeWav(file)
        val audioFile = AudioFileIO.read(file)
        val tag = audioFile.tagOrCreateAndSetDefault
        tag.setField(FieldKey.BPM, "128")
        tag.setField(FieldKey.KEY, "")
        AudioFileIO.write(audioFile)

        val result = extractor.extract(AudioSource.FilePath(uri = file.absolutePath, path = file.absolutePath))

        assertTrue(result is TagReadResult.Ok)
        assertEquals(128f, result.tags?.bpm)
        assertEquals(null, result.tags?.musicalKey)
    }

    @Test
    fun `returns Ok with no tags for a file with no tag block`() {
        val file = java.io.File.createTempFile("ocbp", ".wav").also { it.delete() }
        writeWav(file)

        val result = extractor.extract(AudioSource.FilePath(uri = file.absolutePath, path = file.absolutePath))

        assertTrue(result is TagReadResult.Ok)
        val tags = result.tags
        assertTrue(tags == null || tags.title == null)
    }

    @Test
    fun `returns Malformed for garbage bytes (AC-4 fail-closed)`() {
        val file = java.io.File.createTempFile("ocbp", ".mp3").also { it.delete() }
        file.writeBytes(ByteArray(1024) { (it % 256).toByte() })

        val result = extractor.extract(AudioSource.FilePath(uri = file.absolutePath, path = file.absolutePath))

        assertTrue(result is TagReadResult.Malformed)
    }

    @Test
    fun `returns Malformed for a missing file (AC-4 fail-closed)`() {
        val missing = File("C:/definitely/not/here.mp3")
        val result = extractor.extract(AudioSource.FilePath(uri = missing.path, path = missing.path))

        assertTrue(result is TagReadResult.Malformed)
    }

    @Test
    fun `returns Malformed for a content uri source on the desktop seam`() {
        val result = extractor.extract(AudioSource.ContentUri("content://media/external/audio/1"))

        assertTrue(result is TagReadResult.Malformed)
    }

    /** Minimal 16-bit mono PCM WAV, silence. */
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
