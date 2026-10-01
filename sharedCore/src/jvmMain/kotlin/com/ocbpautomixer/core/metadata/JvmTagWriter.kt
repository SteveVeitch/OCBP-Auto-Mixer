package com.ocbpautomixer.core.metadata

import java.io.File

/**
 * Desktop [TagWriter] (Story 2.4, AD-23): writes directly to the local file — no round-trip
 * needed, unlike Android's `content://` path. `content://` sources are not meaningful on desktop
 * (matches [JvmTagExtractor]'s identical read-side stance).
 */
class JvmTagWriter : TagWriter {
    override fun writeAnalysisTags(source: AudioSource, bpm: Float, musicalKey: String?): Boolean = when (source) {
        is AudioSource.FilePath -> writeAnalysisTagsToFile(File(source.path), bpm, musicalKey)
        is AudioSource.ContentUri -> false
    }

    override fun clearBpmTag(source: AudioSource): Boolean = when (source) {
        is AudioSource.FilePath -> clearBpmTagFromFile(File(source.path))
        is AudioSource.ContentUri -> false
    }
}
