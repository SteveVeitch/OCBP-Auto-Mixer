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

/**
 * Builds the [AudioSource] a raw `LibraryTrack.uri` string represents (Story 3.1, Task 1) —
 * promotes the conversion previously duplicated inline in composeApp's `App.kt` (`onTrackTap`)
 * into `sharedCore`, so any `sharedCore` consumer (e.g. `HarmonicBpmPicker`) can build an
 * [AudioSource] without depending on composeApp (AD-18). A `content://` prefix (Android SAF) maps
 * to [AudioSource.ContentUri]; anything else (a desktop absolute path) maps to
 * [AudioSource.FilePath]. Mechanical dedup only — behavior is unchanged from the prior inline logic.
 */
fun audioSourceFor(uri: String): AudioSource =
    if (uri.startsWith("content://")) AudioSource.ContentUri(uri) else AudioSource.FilePath(uri = uri, path = uri)
