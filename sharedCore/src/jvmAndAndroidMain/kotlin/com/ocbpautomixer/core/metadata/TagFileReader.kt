package com.ocbpautomixer.core.metadata

import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import java.io.File
import java.util.logging.Level
import java.util.logging.Logger

private val LOG = Logger.getLogger("OcbpTagReader")

/** Upper bound for a single tag field (AC-4): a hostile multi-MB tag value is truncated, never stored. */
private const val MAX_TAG_FIELD_LENGTH = 512

/**
 * Reads MP3 tags from a local file via jaudiotagger (AD-9). Fail-closed (AC-4): any read/parse
 * error returns [TagReadResult.Malformed] (the caller skips the row), never throws. A file that
 * reads cleanly but carries no tag block returns [TagReadResult.Ok] with null tags. Tag fields are
 * bounds-checked — over-long values are truncated + logged before they can reach SQLite. Shared by
 * the desktop and Android seams — Android copies its `content://` source to a cache file first.
 */
internal fun readTagsFromFile(file: File): TagReadResult {
    val audioFile = try {
        AudioFileIO.read(file)
    } catch (t: Throwable) {
        LOG.log(Level.FINE, "Tag read failed for ${file.name}: ${t.message}")
        return TagReadResult.Malformed(t.message ?: "unreadable audio file")
    }
    val tag = audioFile.tag ?: return TagReadResult.Ok(null)
    return TagReadResult.Ok(
        TrackTags(
            title = tag.first(FieldKey.TITLE, file),
            artist = tag.first(FieldKey.ARTIST, file),
            album = tag.first(FieldKey.ALBUM, file),
            genre = tag.first(FieldKey.GENRE, file),
            year = tag.first(FieldKey.YEAR, file),
            bpm = tag.firstBpm(file),
            musicalKey = tag.first(FieldKey.KEY, file),
        )
    )
}

/**
 * Story 2.4: a malformed/non-numeric BPM tag value (hand-edited, corrupted, or a foreign tool's
 * unexpected format) is treated identically to "absent" (AC-2 falls through to detection) — never
 * a parse crash. Tolerates both integer ("128") and fractional ("128.0") conventions.
 */
private fun org.jaudiotagger.tag.Tag.firstBpm(file: File): Float? {
    val raw = first(FieldKey.BPM, file) ?: return null
    return raw.toFloatOrNull()?.takeIf { it > 0f }
}

private fun org.jaudiotagger.tag.Tag.first(key: FieldKey, file: File): String? {
    val value = runCatching { getFirst(key) }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (value.length <= MAX_TAG_FIELD_LENGTH) return value
    LOG.log(Level.FINE, "Truncated over-long ${key.name} tag (${value.length} chars) for ${file.name} to $MAX_TAG_FIELD_LENGTH")
    val truncated = value.take(MAX_TAG_FIELD_LENGTH)
    // review, Story 1.5: String.take cuts by UTF-16 code unit, not codepoint — never leave a
    // dangling high surrogate with no matching low surrogate at the truncation boundary.
    return if (truncated.isNotEmpty() && truncated.last().isHighSurrogate()) truncated.dropLast(1) else truncated
}
