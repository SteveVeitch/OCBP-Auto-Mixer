package com.ocbpautomixer.core.metadata

/**
 * MP3 tag metadata extracted from a source. All fields nullable — a missing tag value is `null`.
 *
 * Story 2.4 (FR-1.4): [bpm]/[musicalKey] are read from the same single jaudiotagger pass as the
 * other fields (AC-5's "single lane" discipline applies to reads, not just detection) — no second
 * tag-read call site exists for analysis fields. [musicalKey] is Camelot notation (e.g. `"8A"`)
 * when it was written by this app; a foreign `TKEY` value from another tool is passed through
 * verbatim and is not guaranteed to already be Camelot (Story 3.1's harmonic picker consumes
 * [com.ocbpautomixer.core.analysis.AnalysisResult.musicalKey], not this raw tag field, directly).
 */
data class TrackTags(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val genre: String? = null,
    val year: String? = null,
    val bpm: Float? = null,
    val musicalKey: String? = null,
)
