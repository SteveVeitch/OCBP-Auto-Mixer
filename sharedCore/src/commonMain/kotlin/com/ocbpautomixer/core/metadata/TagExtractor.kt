package com.ocbpautomixer.core.metadata

/**
 * Platform seam for reading MP3 tags (AD-9). Implementations live in platform source sets:
 * jvmMain uses jaudiotagger directly, androidMain copies the `content://` source to a cache
 * file then hands it to the JVM extractor. Fail-closed, never throws (AC-4): a readable file
 * with no tags returns `Ok(null)`, a read/parse failure returns `Malformed`.
 */
interface TagExtractor {
    fun extract(source: AudioSource): TagReadResult
}
