package com.ocbpautomixer.core.metadata

/**
 * Platform seam for writing analysis results (BPM/key) back into a source's MP3 tag (Story 2.4,
 * AD-9). This is the first production tag-*write* path in the project — prior stories only ever
 * read tags (Story 1.2/1.5's [TagExtractor]).
 *
 * Best-effort by design (AD-9: the tag is a secondary interop convenience, the sidecar via
 * [AnalysisRepository] is the durable, authoritative store): a locked file, a read-only
 * filesystem, or a revoked/read-only `content://` grant must never throw and never block or
 * interrupt a track that is already loaded/playing. Implementations return `false` on any
 * failure and log at most at a low level — the caller must treat `false` as "skip the tag write,
 * keep going," never as a reason to fail the overall analysis flow.
 */
interface TagWriter {
    /**
     * Writes [bpm] (and [musicalKey], if non-null) back into [source]'s tag. Returns `true` only
     * if the write genuinely landed; `false` on any failure (never throws).
     */
    fun writeAnalysisTags(source: AudioSource, bpm: Float, musicalKey: String?): Boolean

    /**
     * Removes [source]'s BPM tag field, leaving every other field (notably the musical key) intact.
     * Returns `true` only if the field genuinely landed; `false` on any failure (never throws).
     *
     * Story 5-8. This exists because a detector fix cannot correct an already-written tag: the
     * tag fast-path in [com.ocbpautomixer.core.analysis.TrackAnalysisResolver] treats a plausible
     * tagged BPM as authoritative and never re-detects, so a stale tag written by the superseded
     * algorithm would silently outlive both a version bump and a sidecar re-analysis. The key is
     * deliberately NOT cleared — key detection is unaffected by this story, and throwing away a
     * good `TKEY` to re-derive it would mean paying the key-detection cost for no reason.
     */
    fun clearBpmTag(source: AudioSource): Boolean
}
