package com.ocbpautomixer.core.metadata

import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.audio.wav.WavOptions
import org.jaudiotagger.audio.wav.WavSaveOptions
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.TagOptionSingleton
import org.jaudiotagger.tag.wav.WavTag
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Env-gated fixture generator for the Story 1.4 Android E2E run. A no-op unless `OCBP_FIXTURES_OUT`
 * points at an output directory. Writes small valid PCM WAV files carrying jaudiotagger tags, then
 * self-verifies each tagged file through the production read path ([readTagsFromFile]) so the
 * fixtures are proven readable on both targets before they are pushed to the emulator.
 *
 * Fixture set (Story 1.4 dev notes): 2 "Drum & Bass" (one case-variant genre), 2 "Dubstep",
 * 1 untagged control. Title falls back to filename for the untagged file, exactly like the
 * library's existing behaviour. Story 1.5 adds a hostile fixture (a text file renamed `.mp3`)
 * self-verified against the fail-closed [TagReadResult.Malformed] path (AC-4).
 */
class TaggedFixtureGeneratorTest {

    @Test
    fun generateTaggedFixtures() {
        // `isNotBlank()` guard (review P6): an empty-string env var would otherwise resolve
        // `File("")` to the working directory and scatter fixtures into the repo.
        val out = System.getenv("OCBP_FIXTURES_OUT")?.takeIf { it.isNotBlank() } ?: return
        TagOptionSingleton.getInstance().wavSaveOptions = WavSaveOptions.SAVE_BOTH

        val dir = File(out).apply { mkdirs() }
        val specs = listOf(
            Fixture("ap_horizon.wav", "Horizon", "Alix Perez", "1984", "Drum & Bass", "2020"),
            Fixture("dlr_mumbai.wav", "Mumbai Science", "DLR", "10 Tonne", "drum & bass", "2019"),
            Fixture("distance_traffic.wav", "Traffic", "Distance", "My Demons", "Dubstep", "2018"),
            Fixture("dmvu_blush.wav", "Blush", "DMVU", "Visions", "Dubstep", "2018"),
        )

        specs.forEach { fixture ->
            val file = File(dir, fixture.fileName)
            writePcmWav(file)
            writeTags(file, fixture)
            val result = readTagsFromFile(file)
            assertTrue(result is TagReadResult.Ok, "expected Ok for ${fixture.fileName}, got $result")
            val tags = result.tags
            assertEquals(fixture.title, tags?.title, "title round-trip ${fixture.fileName}")
            assertEquals(fixture.genre, tags?.genre, "genre round-trip ${fixture.fileName}")
            assertEquals(fixture.artist, tags?.artist, "artist round-trip ${fixture.fileName}")
            assertEquals(fixture.album, tags?.album, "album round-trip ${fixture.fileName}")
            assertEquals(fixture.year, tags?.year, "year round-trip ${fixture.fileName}")
        }

        // Untagged control: no tags written, genre must be absent so the genre filter excludes it.
        val untagged = File(dir, "untitled_tone.wav")
        writePcmWav(untagged)
        val untaggedResult = readTagsFromFile(untagged)
        assertTrue(untaggedResult is TagReadResult.Ok, "untagged control should read cleanly")
        assertEquals(null, untaggedResult.tags?.genre, "untagged control stays untagged")

        // Hostile fixture (Story 1.5, AC-4): a text file renamed `.mp3` must fail closed — skipped,
        // never a crash — proven through the production read path before it reaches the emulator.
        val hostile = File(dir, "hostile_poison.mp3")
        hostile.writeText("this is not an mp3 file, it is a poison pill for the tag reader")
        val hostileResult = readTagsFromFile(hostile)
        assertTrue(hostileResult is TagReadResult.Malformed, "hostile fixture must be Malformed, got $hostileResult")
    }

    private fun writeTags(file: File, fixture: Fixture) {
        val audioFile = AudioFileIO.read(file)
        val tag = (audioFile.tag as? WavTag)?.also { audioFile.setTag(it) } ?: WavTag(WavOptions.READ_ID3_UNLESS_ONLY_INFO)
        audioFile.setTag(tag)
        tag.setID3Tag(WavTag.createDefaultID3Tag())
        tag.setField(FieldKey.TITLE, fixture.title)
        tag.setField(FieldKey.ARTIST, fixture.artist)
        tag.setField(FieldKey.ALBUM, fixture.album)
        tag.setField(FieldKey.GENRE, fixture.genre)
        tag.setField(FieldKey.YEAR, fixture.year)
        AudioFileIO.write(audioFile)
    }

    /** Minimal valid PCM WAV — 0.25s 440Hz sine, mono, 16-bit, 8kHz. */
    private fun writePcmWav(file: File) {
        val sampleRate = 8000
        val numSamples = (sampleRate * 0.25).toInt()
        val dataSize = numSamples * 2
        val buffer = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray(Charsets.US_ASCII))
        buffer.putInt(36 + dataSize)
        buffer.put("WAVE".toByteArray(Charsets.US_ASCII))
        buffer.put("fmt ".toByteArray(Charsets.US_ASCII))
        buffer.putInt(16)
        buffer.putShort(1)
        buffer.putShort(1)
        buffer.putInt(sampleRate)
        buffer.putInt(sampleRate * 2)
        buffer.putShort(2)
        buffer.putShort(16)
        buffer.put("data".toByteArray(Charsets.US_ASCII))
        buffer.putInt(dataSize)
        repeat(numSamples) { i ->
            val sample = (Math.sin(2.0 * Math.PI * 440.0 * i / sampleRate) * Short.MAX_VALUE * 0.3)
                .toInt()
                .toShort()
            buffer.putShort(sample)
        }
        FileOutputStream(file).use { it.write(buffer.array()) }
    }

    private data class Fixture(
        val fileName: String,
        val title: String,
        val artist: String,
        val album: String,
        val genre: String,
        val year: String,
    )
}
