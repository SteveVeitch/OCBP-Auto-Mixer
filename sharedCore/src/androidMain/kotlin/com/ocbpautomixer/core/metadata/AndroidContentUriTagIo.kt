package com.ocbpautomixer.core.metadata

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.util.logging.Level
import java.util.logging.Logger

private val LOG = Logger.getLogger("OcbpTagIo")

/** 1 GB hobby-scope cap (AC-4, Story 1.5) — real library files are far smaller. Shared by read and write paths. */
internal const val MAX_CONTENT_SIZE_BYTES = 1_073_741_824L

/**
 * Shared `content://` cache round-trip helpers (Story 1.2/1.5's read-side [copyContentUriToCache]
 * extracted here in Story 2.4 so the new write-back path ([copyCacheFileBackToContentUri]) can
 * reuse the exact same bounds-checking and extension-resolution logic rather than duplicating it —
 * [AndroidTagExtractor] delegates to this file unchanged from its prior behavior.
 */
internal fun querySize(contentResolver: ContentResolver, uri: Uri): Long? = runCatching {
    contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
        ?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
        }
}.getOrNull()

/**
 * Resolves the file extension for a `content://` URI so a cache copy keeps it — jaudiotagger
 * dispatches its audio reader/writer by file extension, so a `.tmp`-named copy can never be
 * read or written correctly.
 */
internal fun resolveExtension(contentResolver: ContentResolver, uri: Uri): String {
    val fromPath = uri.lastPathSegment
        ?.substringAfterLast('.', "")
        ?.takeIf { it.isNotEmpty() }
        ?.lowercase()
    if (fromPath != null) return fromPath
    return runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getString(0)
                        ?.substringAfterLast('.', "")
                        ?.takeIf { it.isNotEmpty() }
                        ?.lowercase()
                } else null
            }
    }.getOrNull() ?: "mp3"
}

/**
 * Copies [uri] into [cacheDir] (bounds-checked against [MAX_CONTENT_SIZE_BYTES], AC-4) so
 * jaudiotagger can read/write it as a plain [File] — jaudiotagger has no `content://` stream API.
 * [namePrefix] distinguishes read-only cache copies (`"tagread_"`) from write-then-copy-back
 * copies (`"tagwrite_"`) for easier debugging; behavior is otherwise identical.
 */
internal fun copyContentUriToCache(
    contentResolver: ContentResolver,
    cacheDir: File,
    uri: Uri,
    namePrefix: String,
): File {
    val size = querySize(contentResolver, uri)
    if (size != null && size > MAX_CONTENT_SIZE_BYTES) {
        LOG.log(Level.FINE, "Content uri size $size bytes exceeds the $MAX_CONTENT_SIZE_BYTES cap for $uri")
        throw IllegalArgumentException("content size $size bytes exceeds the $MAX_CONTENT_SIZE_BYTES cap")
    }
    val cacheFile = File(cacheDir, "$namePrefix${System.nanoTime()}.${resolveExtension(contentResolver, uri)}")
    try {
        contentResolver.openInputStream(uri).use { input ->
            requireNotNull(input) { "No input stream for $uri" }
            cacheFile.outputStream().use { output -> input.copyTo(output) }
        }
    } catch (t: Throwable) {
        cacheFile.delete()
        throw t
    }
    return cacheFile
}

/**
 * Story 2.4: copies [cacheFile]'s (now tag-written) bytes back over the original `content://`
 * destination — new territory for this project (Story 1.2/1.5 only ever read `content://`
 * sources, never wrote back to one). `"wt"` mode truncates then writes, matching the SAF
 * `DocumentsProvider` contract for overwriting an existing document's full contents. The
 * destination's write permission was already granted at library-grant time
 * (`FLAG_GRANT_WRITE_URI_PERMISSION`, `AndroidLibraryPicker`) — a revoked/read-only grant here
 * fails closed (returns `false`), it never crashes or throws.
 *
 * **Post-write size verification (review, code review 2026-08-15):** `"wt"` truncates the
 * destination *before* streaming the new bytes over it — if the copy fails partway (storage
 * full, permission revoked mid-write, I/O error), the destination is left truncated with no
 * automatic recovery, since a `content://` document has no atomic-rename-and-swap primitive this
 * function can rely on (unlike the desktop path's write-to-temp-then-atomic-replace). This can't
 * fully prevent that partial-write outcome, but it can *detect* it: re-querying the destination's
 * reported size after the copy and comparing it against the source `cacheFile`'s size catches the
 * common failure shape (a truncated destination shorter than what was actually written) rather
 * than silently reporting success on a corrupted file. A genuinely bulletproof fix needs either a
 * documented-safe atomic-replace primitive for arbitrary `DocumentsProvider`s (none exists
 * generically) or deck/tag-writer coordination to guarantee no concurrent reader — both are
 * deferred as a follow-up (see this story's Review Findings).
 */
internal fun copyCacheFileBackToContentUri(contentResolver: ContentResolver, cacheFile: File, uri: Uri): Boolean {
    return try {
        val stream = contentResolver.openOutputStream(uri, "wt") ?: return false
        stream.use { output -> cacheFile.inputStream().use { input -> input.copyTo(output) } }
        val writtenSize = querySize(contentResolver, uri)
        if (writtenSize != null && writtenSize != cacheFile.length()) {
            LOG.log(
                Level.FINE,
                "Copy-back to $uri size mismatch: destination reports $writtenSize bytes, expected ${cacheFile.length()} - possible partial write",
            )
            return false
        }
        true
    } catch (t: Throwable) {
        LOG.log(Level.FINE, "Copy-back to $uri failed: ${t.message}")
        false
    }
}
