package com.ocbpautomixer.core.metadata

/**
 * Outcome of reading a source's tags (AC-4, Story 1.5): distinguishes a clean no-tags file from a
 * malformed one. A file that reads cleanly but carries no tag block is [Ok] with `tags = null`
 * (still indexed with a filename title); a file whose tag read fails or produces hostile data is
 * [Malformed] and its row is skipped by the ingest path.
 */
sealed interface TagReadResult {
    /** The file was readable. [tags] is null when it carries no readable tag block. */
    data class Ok(val tags: TrackTags?) : TagReadResult

    /** The tag read failed or the source is unreadable; the source is not indexed (row skipped). */
    data class Malformed(val reason: String) : TagReadResult
}
