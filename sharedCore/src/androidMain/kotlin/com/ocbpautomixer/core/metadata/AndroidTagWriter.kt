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

    override fun clearBpmTag(source: AudioSource): Boolean = when (source) {
        is AudioSource.FilePath -> clearBpmTagFromFile(File(source.path))
        is AudioSource.ContentUri -> clearBpmTagOnContentUri(source.uri)
    }

    private fun writeToContentUri(uriString: String, bpm: Float, musicalKey: String?): Boolean =
        mutateContentUri(uriString, "tagwrite_") { cacheFile -> writeAnalysisTagsToFile(cacheFile, bpm, musicalKey) }

    private fun clearBpmTagOnContentUri(uriString: String): Boolean =
        mutateContentUri(uriString, "tagclear_") { cacheFile -> clearBpmTagFromFile(cacheFile) }

    /**
     * Shared cache round-trip for both tag mutations: copy the `content://` source into [cacheDir],
     * apply [mutate] to the cache copy, then copy the mutated bytes back over the SAF destination.
     * Factored out by Story 5-8 so the BPM-clear path cannot drift from the BPM-write path's
     * cache/cleanup handling.
     */
    private fun mutateContentUri(uriString: String, prefix: String, mutate: (File) -> Boolean): Boolean {
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return false
        val cacheFile = runCatching { copyContentUriToCache(contentResolver, cacheDir, uri, prefix) }.getOrNull()
            ?: return false
        return try {
            val wrote = mutate(cacheFile)
            wrote && copyCacheFileBackToContentUri(contentResolver, cacheFile, uri)
        } finally {
            cacheFile.delete()
        }
    }
}
