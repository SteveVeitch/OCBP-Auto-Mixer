package com.ocbpautomixer.core.metadata

/**
 * A reference to an audio file. `uri` is stored verbatim and resolved on demand by the
 * platform tag-extraction seam — never treated as a plain file path (AD-22).
 */
sealed interface AudioSource {
    /** Stable identifier persisted in `tracks.uri` — stored verbatim and resolved on demand, never treated as a plain path (AD-22). */
    val uri: String

    /** A `content://` URI from an Android SAF grant. */
    data class ContentUri(override val uri: String) : AudioSource

    /** An absolute file path on desktop. */
    data class FilePath(override val uri: String, val path: String) : AudioSource
}
