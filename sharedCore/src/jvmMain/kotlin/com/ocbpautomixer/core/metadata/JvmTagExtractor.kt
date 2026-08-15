package com.ocbpautomixer.core.metadata

import java.io.File

/** Desktop [TagExtractor]: reads tags directly from a local file path (AD-23). Fail-closed (AC-4). */
class JvmTagExtractor : TagExtractor {
    override fun extract(source: AudioSource): TagReadResult = when (source) {
        is AudioSource.FilePath -> readTagsFromFile(File(source.path))
        is AudioSource.ContentUri -> TagReadResult.Malformed("content:// sources are not decodable on desktop")
    }
}
