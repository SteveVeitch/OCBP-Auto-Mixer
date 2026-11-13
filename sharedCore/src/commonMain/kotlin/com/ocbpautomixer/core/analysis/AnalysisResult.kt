package com.ocbpautomixer.core.analysis

/**
 * Versioned output schema for the analysis lane (AD-9). Bump [CURRENT_VERSION]
 * whenever the detection algorithm or this shape changes, so a later story's
 * "commit requires analysis" gate (AD-8) can tell a stale analysis from a
 * current one.
 */
data class AnalysisResult(
    val analysisVersion: Int,
    val bpm: Float?,
    val musicalKey: String?,
    val beatGrid: BeatGrid?,
    /**
     * The BPM as read from the tag or as raw detector output, BEFORE any analysis-range correction
     * (Story 2.23 code review, AC-8 decision resolution) — persisted so a later analysis-range
     * change can recompute the corrected [bpm] from this ground truth on the next `resolve()` call,
     * instead of a correction being permanently frozen at whichever range was selected the first
     * time this track was ever analyzed. Trailing and defaulted so every pre-existing 4-arg/4-named-
     * arg construction site across the codebase keeps compiling unchanged. Null for rows that predate
     * this field, or when there was no plausible raw value to record.
     */
    val rawBpm: Float? = null,
    /**
     * Diagnosis fix 2026-09-15: the track's VERIFIED decoded length in 48 kHz output frames, counted
     * by the analysis lane's own full-stream decode (the same [DecodePort] the render path uses —
     * the ground truth the auto-mix planner needs, because the decoder's header-reported
     * `totalFrames` can overestimate, e.g. a mis-estimating VBR/Xing duration). Null = never
     * verified; the planner then falls back to the decoder-reported total (status quo behavior for
     * legacy rows and tag/sidecar fast-path saves, which never decode). Trailing + defaulted so
     * every pre-existing construction site compiles unchanged.
     */
    val decodedTotalFrames: Long? = null,
    /**
     * Story 5-3: the compact fixed-bin amplitude-peaks overview (per-bin peak |sample|, normalized
     * to the loudest bin) of the SAME decoded buffer the BPM/key/grid detection pass consumed —
     * computed once per detection (AD-9's waveform-overview sidecar item) and rendered later by the
     * deck (Story 5-4). Null = no detector produced one (the tag/sidecar fast paths never decode,
     * and contract-style [DetectionPort] implementations without the waveform method return null);
     * an EMPTY (size-0) list means the detector ran but the input was degenerate — deliberately
     * distinct from "no overview" so the resolver's lazy-backfill gate converges. In
     * [com.ocbpautomixer.core.metadata.AnalysisRepository.saveAnalysis], null carries the
     * merge-preserve meaning: a null-carrying save never blanks a stored overview. Trailing +
     * defaulted so every pre-existing construction site compiles unchanged ([rawBpm] /
     * [decodedTotalFrames] precedent).
     */
    val waveformOverview: List<Float>? = null,
    /**
     * Story 6-1 (AD-26): the additive, presence-gated **derived-document** fields for the
     * structure lane, one per derived output (the [waveformOverview] precedent). Each is a
     * self-contained serialized document produced by sharedCore's pure derivation logic
     * (Stories 6.2–6.4); this story only carries the STORAGE shape — the contents stay
     * empty/absent here. `null` = absent (never derived, or a legacy row). Held as a `List<Byte>`
     * for structural equality — the serialized-document shape every doc field on this row
     * shares ([waveformOverview] is its own `List<Float>` payload). In
     * [com.ocbpautomixer.core.metadata.AnalysisRepository.saveAnalysis], null carries the
     * merge-preserve meaning: a null-carrying save never blanks a stored doc.
     */
    val beatGridDoc: List<Byte>? = null,
    val outroAnatomyDoc: List<Byte>? = null,
    val phraseMapDoc: List<Byte>? = null,
    /**
     * Story 6-1 (AD-26): the **derivation fingerprint** ([StructureSignals.FINGERPRINT]) — written
     * when a whole-track structure capture succeeded, so a present-fingerprint + absent-doc row is
     * distinguishable from a never-captured row (staleness vs absence). A later derivation by a
     * superseded algorithm leaves a recognisably different fingerprint → stale, re-derive. `null`
     * = never captured. Merge-preserved on save like the doc fields. Trailing + defaulted so every
     * pre-existing construction site compiles unchanged.
     */
    val structureFingerprint: String? = null,
    /**
     * Story 8.2 (AD-29): the additive, presence-gated **owner-authored** documents (the
     * [beatGridDoc] precedent, "owner-authored-v1" markers inside). `ownerGridCalibrationDoc`
     * carries the owner's calibrated Effective Grid (anchor + interval in source-file frames at
     * the 48 kHz anchor, applied primitives, prior grid fingerprint, timestamp);
     * `ownerCueDoc` carries the owner's per-track cue (exact raw frame + grid-snapped bar/phrase
     * reading). `null` = uncalibrated — every read, write, resolution and dispatch is then
     * byte-identical to pre-editor behavior (OGC FR-13). Presence keys the Never-Overwritten
     * Rule: detection saves merge-preserve these columns and promotion/refresh never set them.
     * Held as a `List<Byte>` for structural equality, the same shape as the derived-doc fields
     * ([beatGridDoc]/[outroAnatomyDoc]/[phraseMapDoc]). Trailing +
     * defaulted so every pre-existing construction site compiles unchanged.
     */
    val ownerGridCalibrationDoc: List<Byte>? = null,
    val ownerCueDoc: List<Byte>? = null,
    /**
     * Story 8.4 (OGC FR-6, AD-29): the additive, presence-gated **engine-derived** Suggest
     * candidate document ([com.ocbpautomixer.core.analysis.SuggestCandidatesDoc]) — the groove
     * scan's already-computed mass-qualified candidate bars plus the steady-start line, stamped
     * with the derivation fingerprint. `null` = never captured (or stale/corrupt: the editor's
     * fail-closed decode treats both as absent); a present document with an empty candidate list
     * means the capture ran and nothing qualified. No `CURRENT_VERSION` bump — an additive
     * document, not a detector raw-signal-semantics change. Merge-preserved on save like every
     * other doc column, so a tag/sidecar fast-path save never blanks it. Held as a `List<Byte>`
     * for structural equality ([beatGridDoc] precedent). Trailing + defaulted so every
     * pre-existing construction site compiles unchanged.
     */
    val suggestCandidatesDoc: List<Byte>? = null,
) {
    /**
     * Story 5-6: a row counts as DETECTOR-complete only when it carries the completeness record — a
     * CURRENT_VERSION bpm AND a non-null [waveformOverview]. The tag/sidecar fast paths never
     * decode, so their rows carry `bpm != null` but `waveformOverview == null` — the integer-rounded,
     * lossy tag value (measured real-world: tag `115` vs the detector's `115.8066`). [TrackAnalysisResolver]'s
     * Story 5-3 gate escalates exactly these (`TrackAnalysisResolver.kt:149-151`); the auto-DJ
     * lane reads this same marker through this property so the picker and commit gate classify
     * tag-sourced rows as under-analysis too (AD-8: never score or commit the tag value as if it
     * were detector-grade). Detector-analyzed rows always carry a waveform (even an empty list for
     * a degenerate input), so they stay complete/instant — the escalation only ever applies to
     * waveform-less CURRENT_VERSION rows (NFR-3).
     */
    val isAnalysisComplete: Boolean
        get() = analysisVersion == CURRENT_VERSION && bpm != null && waveformOverview != null

    companion object {
        // Bumped 1 -> 2 by the Story 3.10 code review (2026-09-10, decision D1): Story 3.10 F1/F4
        // changed the detection algorithm AND its output semantics (fractional-lag BPM + a measured
        // on-beat grid anchor), so pre-bump rows are stale and must re-analyze lazily — the
        // TrackAnalysisResolver CURRENT_VERSION gate serves cached rows only at the current version.
        //
        // Bumped 2 -> 3 by Story 5-8 (2026-10-01): the gated 3:2 dotted-quarter correction changes
        // which BPM the detector reports for a real population of tracks. Calibrated over the whole
        // 239-track library, it promoted exactly the 63 tracks that had been stored below 130 BPM
        // (a 3:2 collapse reported at 2/3 of truth) and left all 176 others untouched. Those 63 rows
        // are therefore not merely stale, they are WRONG, so every pre-bump row must re-analyze.
        //
        // The bump is necessary but NOT sufficient on its own, because the tag fast-path in
        // TrackAnalysisResolver treats a plausible TBPM as authoritative and never re-detects: a
        // tag written by the superseded algorithm would outlive the bump and permanently re-seed
        // the wrong tempo, defeating the entire fix. Hence the additive `TagWriter.clearBpmTag`
        // (BPM field only, TKEY preserved) that the resolver applies when - and only when - it finds
        // a stale row. See that call site for why the waveform needs no equivalent handling.
        const val CURRENT_VERSION = 3
    }
}
