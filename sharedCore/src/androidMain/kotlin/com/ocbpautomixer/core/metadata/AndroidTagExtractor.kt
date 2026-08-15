package com.ocbpautomixer.core.metadata

import android.content.ContentResolver
import android.net.Uri
import java.io.File

/**
 * Android [TagExtractor] (AD-22): resolves `content://` URIs on demand via [ContentResolver],
 * copying the source to [cacheDir] so jaudiotagger can read it — never a plain file path.
 * Fail-closed (AC-4): unreadable/unresolvable sources and absurd-size entries (bounded by
 * [MAX_CONTENT_SIZE_BYTES]) return [TagReadResult.Malformed] and are skipped, never a crash.
 *
 * Story 2.4: the cache round-trip logic now lives in [copyContentUriToCache] (shared with the new
 * write-back path in [AndroidTagWriter]) — this class's own behavior is unchanged.
 */
class AndroidTagExtractor(
    private val contentResolver: ContentResolver,
    private val cacheDir: File,
) : TagExtractor {
    override fun extract(source: AudioSource): TagReadResult = when (source) {
        is AudioSource.FilePath -> readTagsFromFile(File(source.path))
        is AudioSource.ContentUri -> extractFromContentUri(source.uri)
    }

    private fun extractFromContentUri(uriString: String): TagReadResult {
        val uri = runCatching { Uri.parse(uriString) }.getOrNull()
            ?: return TagReadResult.Malformed("unparseable content uri")
        val cacheFile = runCatching { copyContentUriToCache(contentResolver, cacheDir, uri, "tagread_") }.getOrNull()
            ?: return TagReadResult.Malformed("could not copy content uri to cache")
        return try {
            readTagsFromFile(cacheFile)
        } finally {
            cacheFile.delete()
        }
    }
}
