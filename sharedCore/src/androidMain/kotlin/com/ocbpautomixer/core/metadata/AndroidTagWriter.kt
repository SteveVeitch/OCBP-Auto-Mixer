package com.ocbpautomixer.core.metadata

import android.content.ContentResolver
import android.net.Uri
import java.io.File

/**
 * Android [TagWriter] (Story 2.4, AD-9/AD-22): plain files write directly; `content://` sources
 * round-trip through [cacheDir] — copy in, write tags to the cache copy, copy the tagged bytes
 * back over the original destination via [copyCacheFileBackToContentUri]. This reverse direction
 * (cache → SAF destination) is new territory — Story 1.2/1.5's [AndroidTagExtractor] only ever
 * copied the other way (SAF source → cache, read-only).
 *
 * Fail-closed throughout (matches every other tag operation in this project): a revoked grant, a
 * read-only destination, or any I/O failure returns `false` — never throws, never blocks or
 * interrupts playback (the caller, [com.ocbpautomixer.core.analysis.TrackAnalysisResolver],
 * treats a `false` as "skip the tag write, the sidecar write already landed").
 */
class AndroidTagWriter(
    private val contentResolver: ContentResolver,
    private val cacheDir: File,
) : TagWriter {
    override fun writeAnalysisTags(source: AudioSource, bpm: Float, musicalKey: String?): Boolean = when (source) {
        is AudioSource.FilePath -> writeAnalysisTagsToFile(File(source.path), bpm, musicalKey)
        is AudioSource.ContentUri -> writeToContentUri(source.uri, bpm, musicalKey)
    }

    private fun writeToContentUri(uriString: String, bpm: Float, musicalKey: String?): Boolean {
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return false
        val cacheFile = runCatching { copyContentUriToCache(contentResolver, cacheDir, uri, "tagwrite_") }.getOrNull()
            ?: return false
        return try {
            val wrote = writeAnalysisTagsToFile(cacheFile, bpm, musicalKey)
            wrote && copyCacheFileBackToContentUri(contentResolver, cacheFile, uri)
        } finally {
            cacheFile.delete()
        }
    }
}
