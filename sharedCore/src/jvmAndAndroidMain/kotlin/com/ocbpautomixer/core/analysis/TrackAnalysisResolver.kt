package com.ocbpautomixer.core.analysis

import com.ocbpautomixer.core.audio.DecodePort
import com.ocbpautomixer.core.audio.stereoToMono
import com.ocbpautomixer.core.metadata.AnalysisRepository
import com.ocbpautomixer.core.metadata.AnalysisRange
import com.ocbpautomixer.core.metadata.AudioSource
import com.ocbpautomixer.core.metadata.TagExtractor
import com.ocbpautomixer.core.metadata.TagReadResult
import com.ocbpautomixer.core.metadata.TagWriter
import kotlinx.coroutines.ensureActive

/**
 * Orchestrates the full "read tag, or detect, then write back" load-time policy (Story 2.4,
 * FR-1.4, AD-8/AD-9) for a single track's BPM/key. Sits one layer above [Analyzer] (Story 2.2's
 * pure "detect from decoded samples" function, which knows nothing about tags, the sidecar, or
 * scheduling policy) — this class owns exactly the policy Story 2.4's ACs describe:
 *
 * 1. **Sidecar hit** (this app has already resolved this track at the current analysis version,
 *    whatever the outcome) — return immediately, touching neither the tag file nor [Analyzer]
 *    (AC-4's "repeat load is instant" in the strongest sense: no tag-file I/O at all, not just no
 *    detection).
 * 2. **Tag hit** (both BPM and key are already embedded — e.g. by another DJ tool, or an earlier
 *    OCBP session's own write-back) — read via [tagExtractor] (the single existing tag-read lane,
 *    AC-5), persist into the sidecar so every subsequent load takes path 1, return without ever
 *    calling [Analyzer] (AC-1).
 * 3. **Neither** — [resolve] returns [Resolution.NeedsDetection]; the caller runs [detectAndPersist]
 *    off the UI thread (AC-2's "load never blocks"): decode a short sampling window through a
 *    *fresh*, independent [TrackDecoder] (never `Deck`'s own playback decode-ahead ring — see
 *    Dev Notes), call the single [Analyzer] lane (AC-5), persist to both the sidecar and the tag
 *    (best-effort on the tag side, AC-3).
 *
 * Never throws from either public method — an internal decode/detection failure is caught and
 * surfaces as [Resolution.Failed] so a track that resists analysis never blocks or crashes
 * playback, matching this project's consistent fail-closed discipline (Stories 1.5/2.1-2.3).
 *
 * **Placed in `jvmAndAndroidMain` (not `commonMain`), added during on-device verification:** a
 * real `ocbp_fold` test surfaced sustained audio underruns on the *playing* deck while
 * [detectAndPersist]'s sampling decoder ran concurrently — a second `MediaCodec` instance
 * competing for the same limited codec/CPU resources as `Deck`'s own playback decoder can starve
 * it even though the two are logically independent (never share a ring buffer or state). The fix
 * is a small `Thread.sleep` pace between decode chunks in [sampleForAnalysis] (mirroring `Deck`'s
 * own ring-full backoff pattern) so the OS scheduler and codec HAL have room to service the
 * playback decoder between analysis chunks — this needs `java.lang.Thread`, hence the same
 * `jvmAndAndroidMain` placement `Deck` itself already uses.
 */
class TrackAnalysisResolver(
    private val decodePort: DecodePort,
    private val analyzer: Analyzer,
    private val analysisRepository: AnalysisRepository,
    private val tagExtractor: TagExtractor,
    private val tagWriter: TagWriter,
    /**
     * Reads the currently-selected [AnalysisRange] fresh at each call (Story 2.23, AC-8). Kept a
     * narrow, defaulted lambda — deliberately NOT the full `LibraryConfigStore` interface — so the
     * ~28 existing construction call sites need zero edits; only tests that exercise correction/
     * range behavior pass a custom provider.
     */
    private val analysisRangeProvider: () -> AnalysisRange = { AnalysisRange.RANGE_80_180 },
    /**
     * Diagnosis fix 2026-09-15: the [Thread.sleep] pace between decode chunks (see class KDoc —
     * never starve a concurrently *playing* deck's decoder during analysis). Injectable so the
     * full-stream verification pass (which can span minutes of wall-clock at the real 50 ms pace
     * for a long track) is testable at zero pacing — same narrow, defaulted pattern as
     * [analysisRangeProvider]; prod call sites keep the default.
     */
    private val chunkPacingMs: Long = CHUNK_PACING_MS,
) {
    /**
     * Diagnosis fix 2026-09-15: [sampleForAnalysis]'s return shape — the monos-downmixed analysis
     * samples plus the count of every frame the same decode session genuinely delivered to
     * end-of-stream (the track's VERIFIED decoded length, [AnalysisResult.decodedTotalFrames]).
     *
     * Story 6-1 (AD-26): [structureSignals] is the whole-track raw-signal capture gathered by the
     * SAME paced side decode (the 60 s window is only what reaches the BPM/key/grid DSP; the
     * structure accumulator is fed every chunk to end-of-stream). Null when the port produces no
     * structure capture (the default `openStructureCapture`), non-null — possibly
     * [StructureSignals.EMPTY] for a degenerate stream — when it does.
     */
    private data class AnalysisDecode(
        val samples: FloatArray,
        val sampleRate: Int,
        val decodedTotalFrames: Long,
        val structureSignals: StructureSignals?,
    )

    sealed interface Resolution {
        /**
         * A result is already known — from the sidecar (fastest) or the tag (fast, AC-1). No detection ran.
         *
         * Story 8.2 (AD-29): [effectiveGrid] is the row's EFFECTIVE GRID — the owner calibration
         * when one is present and valid (trusted, no confidence fallback, no AD-8 wait), else the
         * committed grid. Defaulted to the owner-aware resolution of [result] so every
         * construction site compiles unchanged; `MixerController`'s load dispatches land THIS
         * grid on `DeckState.beatGrid` (a merely-playing deck's grid never mutates — an owner
         * edit applies at the track's next load).
         */
        data class Instant(val result: AnalysisResult, val effectiveGrid: BeatGrid? = effectiveGridOf(result)) : Resolution {
            // Advisory only: never extends AD-8's MVP commit predicate.
            val gridRefreshNeeded: Boolean get() = result.waveformOverview != null &&
                BeatGridDoc.decode(result.beatGridDoc) == null
            val outroRefreshNeeded: Boolean get() = result.waveformOverview != null &&
                OutroAnatomyDoc.decode(result.outroAnatomyDoc) == null

            /**
             * Story 8.2 (AD-29 Never-Overwritten Rule): the phrase document's dependent-doc
             * validation decodes against the EFFECTIVE grid, never the committed column — an
             * owner-calibrated row carries its phrase map re-based onto the owner grid, so
             * validating against the committed column would flag it stale forever (a refresh
             * loop that would then try to overwrite owner-dependent data). Uncalibrated rows
             * decode against the committed grid exactly as before (OGC FR-13).
             */
            val phraseRefreshNeeded: Boolean get() = result.waveformOverview != null &&
                PhraseMapDoc.decode(result.phraseMapDoc, effectiveGrid) == null
            val structureRefreshNeeded: Boolean get() = gridRefreshNeeded || outroRefreshNeeded || phraseRefreshNeeded
        }

        /** Neither the sidecar nor the tag has a usable result — call [detectAndPersist] in the background (AC-2). */
        data object NeedsDetection : Resolution

        /**
         * A genuine detection pass just completed and was persisted. [effectiveGrid] carries the
         * POST-SAVE row's Effective Grid (the detection save merge-preserves owner documents, so
         * a re-detected owner-calibrated track still resolves its owner grid).
         */
        data class Detected(val result: AnalysisResult, val effectiveGrid: BeatGrid? = effectiveGridOf(result)) : Resolution

        /** Detection could not complete (decode failure, corrupt/truncated file) — never thrown, always returned. */
        data object Failed : Resolution
    }

    /** Story 7.3: activation is owned by the controller. [publishIfInactive] must run [publish] only
     * while [trackId] is inactive, atomically with respect to that track becoming active, and
     * return null (discard) when it is active. */
    interface PromotionGuard {
        fun isInactive(trackId: Long): Boolean
        fun publishIfInactive(trackId: Long, publish: () -> Boolean): Boolean?

        companion object {
            /** No activation owner (tests, offline tools): every track is inactive. */
            val ALWAYS_INACTIVE = object : PromotionGuard {
                override fun isInactive(trackId: Long) = true
                override fun publishIfInactive(trackId: Long, publish: () -> Boolean) = publish()
            }
        }
    }

    /** Story 7.3 outcome. [Promoted] and [LowConfidence] are completed (never re-queued); the rest
     * may be retried a bounded number of times by the warm-up queue. */
    sealed interface PromotionOutcome {
        data object Promoted : PromotionOutcome
        data object LowConfidence : PromotionOutcome
        data object NotEligible : PromotionOutcome
        /** The track became active, or the row changed under the capture; nothing was written. */
        data object Discarded : PromotionOutcome
        /** No capture available, undecodable source, or an EMPTY capture. */
        data object Unavailable : PromotionOutcome
        data object Failed : PromotionOutcome
    }

    /**
     * Story 3.10 F2: a grid regenerated for a range-correction that CHANGED the BPM, preserving the
     * measured phase. [BeatGrid.startFrame] marks the same musical point in its own frame space;
     * when the beat interval changes that point scales by the interval ratio — it is NEVER reset to
     * 0 (a reset is exactly the sample-head metronome error Story 3.10 C1 eliminates). Pure
     * function, single-lane: the interval always comes from [BeatGrid.fromBpm] (the one AD-10 grid
     * derivation), never an ad-hoc `60/bpm·sr`. When the prior grid has no measured phase
     * (startFrame 0) or either interval is degenerate, the phase is kept as-is inside the freshly
     * derived grid.
     */
    private fun rescaleGridPhase(prior: BeatGrid, newBpm: Float): BeatGrid {
        val freshInterval = BeatGrid.fromBpm(newBpm, OUTPUT_SAMPLE_RATE).intervalFrames
        val scaledStart = when {
            prior.startFrame <= 0L || prior.intervalFrames <= 0L || freshInterval <= 0L -> prior.startFrame
            else -> kotlin.math.round(prior.startFrame.toDouble() * freshInterval / prior.intervalFrames).toLong()
        }
        return BeatGrid.fromBpm(newBpm, OUTPUT_SAMPLE_RATE, scaledStart)
    }

    /**
     * Coordinate provenance is separate from current derivation trust (review P2). Protect a
     * previously measured commit from range rescaling even while its doc is stale or repaired to
     * fallback/weak. The decoded coordinates must match the row; corrupt/mismatched provenance
     * cannot claim this protection. This does not mark a stale derivation current or completed.
     */
    private fun committedMeasuredGrid(row: AnalysisResult): BeatGrid? =
        BeatGridDoc.committedMeasuredGrid(row.beatGridDoc)?.takeIf { it == row.beatGrid }

    /**
     * Fast, synchronous path (AC-1/AC-4) — safe to call inline (no decode, no background thread
     * needed) since it never opens a decoder or runs detection: at most one tag read (a
     * local/cached-copy jaudiotagger read — the same cost the existing ingest-time tag read
     * already pays) plus, on the Story-2.11 backfill path, a sidecar grid backfill (a local SQL
     * write that self-heals legacy CURRENT_VERSION rows).
     */
    fun resolve(trackId: Long, source: AudioSource): Resolution {
        val cached = runCatching { analysisRepository.loadAnalysis(trackId) }.getOrNull()
        // "Already analyzed at the current version" gates on version plus — since Story 5-3 — a
        // non-null waveform overview, not on `bpm != null` alone. The version alone is the record
        // of "analysis already ran" (a track whose BPM genuinely could not be detected must not
        // re-trigger detection on every single load forever); the waveform is the record of "the
        // analysis that ran was complete" — CURRENT_VERSION rows predating the waveform (the
        // column's Story-2.2 schema-only era, or written by a tag/sidecar fast-path save) have
        // analysis but no overview, so at the AD-8 gate they are UNDER-ANALYZED: a deck load or
        // the existing Scan Library button backfills the overview IN PLACE — no global re-analysis
        // version bump, no new UI (Story 5-3 AC-4, sprint change 2026-09-18).
        if (cached != null && cached.analysisVersion == AnalysisResult.CURRENT_VERSION) {
            // Story 5-3 lazy backfill escalation. For a row that DECODES, this converges after one
            // pass and cannot re-trigger forever: the waveform DSP is a pure function of ANY
            // non-empty decoded buffer, so the one-time backfill always writes a non-null overview —
            // even for a decoded track whose BPM/key genuinely resist detection (an empty-or-
            // undersized buffer still yields a non-null, empty overview) — and every later load
            // takes the Instant path below. (A corrupt sidecar BLOB also decodes to null here and
            // self-heals the same way — fail-closed by repository contract.)
            //
            // The FAILED-BACKFILL population is deliberately not convergent and stays that way by
            // owner decision (2026-09-18): a track that cannot be decoded at all (revoked URI,
            // corrupt file, mid-stream decode throw) makes detectAndPersist return Failed and
            // persist NOTHING, so the row stays CURRENT_VERSION + waveform_overview == null and
            // re-escalates to a full detection attempt on every subsequent load/scan. That is the
            // same retry semantics as a never-analyzed undecodable row — self-limiting via
            // canDecode fail-fast, and exactly what lets an AD-22 re-grant re-derive the overview
            // once access returns. Do NOT read this branch as a guarantee that every waveform-less
            // row eventually goes Instant.
            //
            // Tag fast-path rows escalate exactly once on their next load: the write-back rule that
            // keeps a repeat tag-load instant (Story 2.4) is intentionally softened for that single
            // backfill pass per the approved sprint change — after it, the row is waveform-bearing
            // and instant forever.
            if (cached.waveformOverview == null) {
                return Resolution.NeedsDetection
            }
            // Story 7.2 supersedes the mandatory structure-only escalation from Story 6.2.
            // Missing/weak enhanced data cannot delay cached startup/arming or cause BPM/key/tag
            // work. Instant.structureRefreshNeeded requests optional maintenance after this result
            // is delivered; the existing waveform and stale-version required gates remain separate.
            // Story 2.23 code review (2026-09-02, AC-8 decision resolution): re-derive the
            // corrected bpm from the persisted raw (pre-correction) value against the CURRENTLY
            // selected range on every call — so a range switch in Settings genuinely applies the
            // next time this exact track reloads, not only to tracks analyzed for the first time
            // (the gap the review found: this branch used to return `cached` completely untouched,
            // never re-reading `analysisRangeProvider()` once a row existed). `rawBpm` itself is
            // never overwritten below, so repeated range switches always recompute from the same
            // ground truth — no compounding drift from re-correcting an already-corrected number.
            // Rows written before this fix (or by any other legacy path) carry `rawBpm == null`;
            // for those there is no ground truth to recompute from, so this step is a no-op and
            // they keep today's behavior until they next pass through the tag-hit or detect path.
            val range = analysisRangeProvider()
            val rawBpm = cached.rawBpm
            val rangeCorrected = if (rawBpm != null && rawBpm.isPlausibleBpm()) {
                val corrected = rawBpm.correctedIntoRange(range)
                if (corrected != cached.bpm) {
                    // Story 3.10 F2: the regenerated grid keeps the cached grid's measured phase
                    // (rescaled to the corrected interval) — a tag- or detector-derived phase must
                    // survive a Settings range switch, never re-anchor to the sample head.
                    // Story 6.2 integration guard (AC-6): a MEASURED structure grid is ground truth in
                    // source frames — a range correction changes only the bpm field, never the measured
                    // beat spacing (Dev Notes: intervalFrames is the measured spacing, independent of
                    // the range correction). Keep it verbatim rather than regenerating from the BPM.
                    cached.copy(
                        bpm = corrected,
                        beatGrid = if (committedMeasuredGrid(cached) != null) {
                            cached.beatGrid
                        } else {
                            cached.beatGrid?.let { rescaleGridPhase(it, corrected) }
                                ?: BeatGrid.fromBpm(corrected, OUTPUT_SAMPLE_RATE)
                        },
                    )
                } else {
                    cached
                }
            } else {
                cached
            }
            // Story 2.11 (Prep B) self-heal: a Story-2.4 tag fast-path row carries a bpm but a
            // null grid (the old path never decoded audio, so it could not derive one). AD-10's
            // degradation path defines the grid as a pure function of BPM + sample rate — no decode
            // needed — so backfill the derived grid in place and persist it. This resolves the
            // CURRENT_VERSION beatGrid gap WITHOUT a global re-analysis version bump: the row keeps
            // its version, is now grid-bearing, and every later load takes the plain
            // `Instant(cached)` return below. Rows already carrying a grid, with no bpm to derive
            // from, or (code review 2026-08-16) carrying a non-plausible bpm are returned unchanged
            // and never rewritten — the same `isPlausibleBpm` gate the tag path already trusts, so
            // a hostile pre-gate legacy value can never be cemented as an authoritative grid.
            val resolved = if (rangeCorrected.bpm != null && rangeCorrected.bpm.isPlausibleBpm() && rangeCorrected.beatGrid == null) {
                rangeCorrected.copy(beatGrid = BeatGrid.fromBpm(rangeCorrected.bpm, OUTPUT_SAMPLE_RATE))
            } else {
                rangeCorrected
            }
            if (resolved != cached) {
                runCatching { analysisRepository.saveAnalysis(trackId, resolved) }
                // Story 2.23 (AC-6 parity): the range-recorrection step above changed the persisted
                // bpm — write the corrected value back to the tag too, matching the tag-hit/detect
                // paths' own write-back semantics (best-effort, never fails resolution).
                if (resolved.bpm != cached.bpm && resolved.bpm != null) {
                    runCatching { tagWriter.writeAnalysisTags(source, resolved.bpm, resolved.musicalKey) }
                }
            }
            return Resolution.Instant(resolved)
        }

        // Story 5-8: a stale sidecar row (analysisVersion < CURRENT_VERSION) means the detector
        // that produced it has been superseded - for the 2 -> 3 bump, those rows are not just stale
        // but WRONG (the gated 3:2 correction changes the reported tempo for a real population).
        //
        // The version gate above correctly rejects the row, but routing it on to the tag fast-path
        // below would defeat the bump entirely: that path treats a plausible TBPM as authoritative
        // and returns it WITHOUT re-detecting, and the TBPM in question was written by the very
        // detector we are superseding. The tag is not an independent source of truth here - it is a
        // copy of the stale measurement - so it must not be able to re-seed itself. A stale row
        // therefore goes straight to detection, never through the tag fast-path.
        //
        // The stale BPM field is also cleared, but as CLEANUP rather than correctness: the skip above
        // is what makes re-analysis happen, so this call is allowed to fail without consequence. It
        // still matters, because a leftover wrong TBPM would outlive this app's own analysis (any
        // external tool reading the tag would see the superseded tempo) and because a later load
        // against a deleted sidecar row would then trust it. Deliberately BPM-only: TKEY survives,
        // since key detection is unaffected by this story's tempo fix and discarding a good key would
        // throw away correct data. Best-effort per TagWriter's contract.
        val staleRow = cached != null
        if (staleRow) {
            runCatching { tagWriter.clearBpmTag(source) }
            return Resolution.NeedsDetection
        }

        val tagRead = runCatching { tagExtractor.extract(source) }.getOrNull()
        val tags = (tagRead as? TagReadResult.Ok)?.tags
        val tagBpm = tags?.bpm
        val tagKey = tags?.musicalKey
        // Review, code review 2026-08-15: a foreign or hand-edited tag can carry a corrupted/
        // hostile value (e.g. "9999", a non-Camelot TKEY string) — only a value that is both a
        // finite, plausible-tempo BPM AND already valid Camelot notation is trusted as the AC-1
        // instant path; anything else falls through to real detection rather than caching garbage
        // permanently (the sidecar gate above means a bad tag value could never self-correct).
        if (tagBpm != null && tagBpm.isPlausibleBpm() && tagKey.isValidCamelotKey()) {
            // Story 2.23 (AC-5/AC-6): fold the tagged BPM into the currently-selected range before
            // it is used for anything — an out-of-range tag (e.g. 39 under 80-180) self-corrects
            // on this very load, with no re-scan and no explicit reanalysis.
            val range = analysisRangeProvider()
            val correctedBpm = tagBpm.correctedIntoRange(range)
            // Story 6.2 (AC-4): a tag-sourced grid is the AD-10 BPM-downsampled path — no audio
            // decode, no structure capture — so it is recorded with the explicit derived-from-BPM-only
            // marker (GridSource.BPM_FALLBACK) alongside the grid itself. This is the "legacy unmarked
            // grid row" upgrade path. Because such a row is waveform-less, the Story 5-3 waveform gate
            // (not the structure gate) escalates it on the next load, and detectAndPersist then
            // backfills a real capture + derived doc. This tag branch runs only when no CURRENT_VERSION
            // row decodes (cached == null), so it does not normally clobber a stored measured doc;
            // merge-preserve still protects a stored doc when the incoming value is null.
            val tagGrid = BeatGrid.fromBpm(correctedBpm, OUTPUT_SAMPLE_RATE)
            val result = AnalysisResult(
                analysisVersion = AnalysisResult.CURRENT_VERSION,
                bpm = correctedBpm,
                musicalKey = tagKey,
                // Story 2.11 (Prep B): AD-10's degradation path defines the beat grid as a pure
                // function of BPM + sample rate — `BeatGrid.fromBpm` at the 48 kHz anchor the
                // analysis lane already hands `Analyzer.analyze` — so the tag fast-path derives the
                // grid directly with no audio decode. `KotlinDetectionPort.computeBeatGrid` (which
                // `Analyzer.analyze` calls for a detected BPM) delegates to the same function, so a
                // tag-sourced grid is byte-identical to what detection would compute for the same
                // BPM — one derivation, no second ad-hoc lane (Story 2.4's AC-5, extended to the
                // grid). Never null here: a plausible tag BPM always yields a valid grid.
                beatGrid = tagGrid,
                // Story 6.2 (AC-4): the explicit derived-from-BPM-only marker for the tag-sourced grid.
                beatGridDoc = BeatGridDoc.encode(
                    BeatGridDoc(
                        startFrame = tagGrid.startFrame,
                        intervalFrames = tagGrid.intervalFrames,
                        confidence = 0f,
                        source = BeatGridDoc.GridSource.BPM_FALLBACK,
                    ),
                ),
                // Story 2.23 code review (AC-8 decision resolution): the ground-truth pre-correction
                // value, so a future range switch can recompute from here rather than from an
                // already-corrected number (see the sidecar-hit branch above).
                rawBpm = tagBpm,
            )
            runCatching { analysisRepository.saveAnalysis(trackId, result) }
            // Story 2.23 (AC-6): when the correction actually changed the number, write the
            // corrected value back to the source tag so a future load (or a foreign tool) sees the
            // corrected BPM — best-effort, the same semantics Story 2.4 established (a failure here
            // never fails the resolution). When correction made no change, no redundant write is
            // issued (today's zero-tag-I/O-on-cache-hit behavior is preserved for the common case).
            if (correctedBpm != tagBpm) {
                runCatching { tagWriter.writeAnalysisTags(source, correctedBpm, tagKey) }
            }
            return Resolution.Instant(result)
        }

        return Resolution.NeedsDetection
    }

    /**
     * The actual detection pass (AC-2/AC-3/AC-5) — call off the UI thread only. Opens a *second*,
     * independent decoder purely for sampling (never touches `Deck`'s own playback decode-ahead
     * ring — see class KDoc), runs the single [Analyzer] lane, and persists to the sidecar (always)
     * plus the tag (best-effort — see [TagWriter]'s own contract).
     *
     * [pacingMs] is the per-chunk decode pace, same contract as [sampleForAnalysis]'s and
     * [verifyDecodedLength]'s: the default ([chunkPacingMs]) is the only value a caller that does
     * not hold the "no deck is playing" guarantee may use. `MixerController.onScanLibrary` passes
     * its scan-only constant because it refuses to run while a deck is PLAYING.
     */
    fun detectAndPersist(trackId: Long, source: AudioSource, pacingMs: Long = chunkPacingMs): Resolution {
        return try {
            val decoded = sampleForAnalysis(source, pacingMs = pacingMs) ?: return Resolution.Failed
            val samples = decoded.samples
            if (samples.isEmpty()) return Resolution.Failed
            val sampleRate = decoded.sampleRate
            val decodedTotalFrames = decoded.decodedTotalFrames
            val structureSignals = decoded.structureSignals
            // Story 2.23 (AC-3/AC-4/AC-5): search genuinely within the selected band AND correct
            // the detector's raw output into it, both before anything is persisted, so the sidecar
            // and the tag receive the corrected value/regenerated grid — never the raw detector
            // output, and never a second, independent correction behavior.
            val range = analysisRangeProvider()
            val raw = analyzer.analyze(samples, sampleRate, range.minBpm.toDouble(), range.maxBpm.toDouble())
            val bpm = raw.bpm
            // Story 2.23 (AC-3/AC-4/AC-5/AC-9): search genuinely within the selected band AND fold the
            // detector's raw output into it. The corrected value/regenerated grid is persisted only when
            // correction actually changed the number — an already-in-range detection keeps the
            // Analyzer's result verbatim (Subtask 4.4's "never the raw detector output" intent, while
            // the pre-existing MixerControllerTest fake-grid expectations stay byte-identical per AC-9).
            val detectedResult = if (bpm != null && bpm.isPlausibleBpm()) {
                val correctedBpm = bpm.correctedIntoRange(range)
                if (correctedBpm != bpm) {
                    raw.copy(
                        bpm = correctedBpm,
                        // Story 3.10 F2: preserve the measured phase the analyzer just produced,
                        // rescaled to the corrected interval — same rescue as the sidecar-hit path.
                        beatGrid = raw.beatGrid?.let { rescaleGridPhase(it, correctedBpm) }
                            ?: BeatGrid.fromBpm(correctedBpm, OUTPUT_SAMPLE_RATE),
                        // Story 2.23 code review (AC-8 decision resolution): record the ground-truth
                        // pre-correction detected value so a future range switch can recompute from
                        // here (see resolve()'s sidecar-hit branch).
                        rawBpm = bpm,
                        // Diagnosis fix 2026-09-15: record the stream's VERIFIED decoded length on
                        // every genuine detection pass — even a BPM-less/out-of-range result keeps
                        // it (an unquantifiable tempo never invalidates a measured length).
                        decodedTotalFrames = decodedTotalFrames,
                    )
                } else {
                    // Story 2.23 code review (AC-8 decision resolution): even when no correction was
                    // needed THIS time, still record rawBpm — an in-range detection today can become
                    // out-of-range after a future range switch, and only a recorded ground truth lets
                    // that be recomputed correctly then.
                    raw.copy(rawBpm = bpm, decodedTotalFrames = decodedTotalFrames)
                }
            } else {
                raw.copy(decodedTotalFrames = decodedTotalFrames)
            }
            // Story 6-1 (AD-26): stamp the derivation fingerprint when the whole-track structure
            // capture ran (a structure-capable port — the real `KotlinDetectionPort`) AND produced
            // real signals. The derived-doc contents stay absent in this story (derivation is
            // Stories 6.2-6.4); the fingerprint alone records "captured", so a later load can tell a
            // not-yet-derived row from a never-captured one. A port with no capture leaves the
            // fingerprint null and the persisted row byte-identical to before this story.
            //
            // Code review 2026-10-19: an EMPTY capture (a degenerate/short/all-non-finite stream —
            // see StructureSignals.EMPTY) must NOT stamp a fingerprint. Stamping "captured" when
            // nothing was captured would corrupt AD-26's staleness-vs-absence contract from day one
            // (nothing is there to ever derive). A non-EMPTY capture is one with a real envelope.
            val result = if (structureSignals != null && structureSignals != StructureSignals.EMPTY) {
                // Story 6.2 (AD-26/AD-27): derive the Beat Grid from the captured RAW signals through
                // the single pure-core derivation (BeatGridDerivation) — never a platform kernel, never
                // a second grid lane. The doc is the additive, presence-gated derived output; the
                // fingerprint records "captured" (Story 6-1). No CURRENT_VERSION bump (AD-26).
                // Code review 2026-10-19: pass the detected BPM as the agreement reference, so a
                // measured interval that locks onto a subdivision/half-time pulse is flagged
                // low-confidence (never committed as MEASURED).
                val beatGridDoc = BeatGridDerivation.derive(structureSignals, detectedResult.bpm)
                val phraseDoc = PhraseDerivation.derive(structureSignals, beatGridDoc) ?: PhraseMapDoc(emptyList(), 0f)
                val outroDoc = OutroDerivation.derive(
                    structureSignals, beatGridDoc,
                    phraseDoc.takeIf { it.confidence >= OutroDerivation.MIN_CONFIDENCE }
                        ?.boundaries?.map { it.startFrame }.orEmpty(),
                )
                detectedResult.copy(
                    structureFingerprint = StructureSignals.FINGERPRINT,
                    beatGridDoc = BeatGridDoc.encode(beatGridDoc),
                    outroAnatomyDoc = outroDoc?.let { OutroAnatomyDoc.encode(it) },
                    phraseMapDoc = PhraseMapDoc.encode(phraseDoc),
                    // A confident MEASURED grid BECOMES the row's committed grid, so it reaches
                    // DeckState.beatGrid through the unchanged lane (AC-6). A low-confidence
                    // derivation KEEPS the MVP BPM-downsampled fallback grid and only records the
                    // marker — an explicit fallback, never absent, never a stall (AC-3/AC-5).
                    beatGrid = if (beatGridDoc.source == BeatGridDoc.GridSource.MEASURED && beatGridDoc.intervalFrames > 0L) {
                        BeatGrid(startFrame = beatGridDoc.startFrame, intervalFrames = beatGridDoc.intervalFrames)
                    } else {
                        detectedResult.beatGrid
                    },
                )
            } else {
                // A completed detection with no usable capture invalidates old phrase confidence.
                detectedResult.copy(phraseMapDoc = PhraseMapDoc.encode(PhraseMapDoc(emptyList(), 0f)))
            }
            // Story 8.2 (AD-29 Never-Overwritten Rule): the detection save merge-preserves the
            // owner-authored columns, so an owner calibration SURVIVES this pass — and its grid
            // stays the row's Effective Grid. The fresh phrase document is therefore an
            // owner-row-aware write: fresh boundaries land RE-BASED onto the owner grid (an
            // engine re-base — the marker is NOT stamped, it records owner-action provenance
            // only); a confidence-zero derivation PRESERVES the stored column verbatim (an
            // engine capture never blanks owner-re-based data) unless the column is absent, and
            // an unreadable stored doc is never blanked. Uncalibrated rows take the raw result
            // byte-identically (OGC FR-13).
            val priorOwnerGrid = runCatching { analysisRepository.loadAnalysis(trackId) }.getOrNull()
                ?.let { ownerGridOf(it) }
            val ownerAwareResult = if (priorOwnerGrid != null) {
                val fresh = PhraseMapDoc.decode(result.phraseMapDoc)
                when {
                    fresh == null -> result.copy(phraseMapDoc = null)
                    fresh.boundaries.isEmpty() -> result.copy(phraseMapDoc = null)
                    else -> result.copy(
                        phraseMapDoc = fresh.rebasedTo(priorOwnerGrid, ownerRebased = false)
                            ?.let { PhraseMapDoc.encode(it) } ?: result.phraseMapDoc,
                    )
                }
            } else {
                result
            }
            // Diagnosis fix 2026-09-16 (session-2): the sidecar save used to be silently swallowed
            // and every detection pass STILL returned Detected — the scan's analyzedCount and the
            // load lane then reported success for rows that were never persisted, which re-detected
            // (and possibly failed) on every later load/scan. A detection is a success only when
            // its write actually committed; a failed save returns Failed so no caller claims a
            // persisted row that is not there. The tag write is still attempted either way — a
            // successful tag write lets the next resolve() converge through the tag fast-path even
            // while the sidecar write is down.
            val saveCommitted = runCatching { analysisRepository.saveAnalysis(trackId, ownerAwareResult) }.isSuccess
            val savedBpm = ownerAwareResult.bpm
            if (savedBpm != null && savedBpm.isPlausibleBpm()) {
                runCatching { tagWriter.writeAnalysisTags(source, savedBpm, ownerAwareResult.musicalKey) }
            }
            if (saveCommitted) {
                // Story 8.2: the POST-SAVE row is the Effective Grid source — the save merged the
                // surviving owner documents back in, so the re-load resolves the owner grid when
                // one exists (the in-memory result alone cannot: it never carries owner docs).
                val postSave = runCatching { analysisRepository.loadAnalysis(trackId) }.getOrNull()
                Resolution.Detected(
                    ownerAwareResult,
                    postSave?.let { effectiveGridOf(it) } ?: (priorOwnerGrid ?: effectiveGridOf(ownerAwareResult)),
                )
            } else {
                Resolution.Failed
            }
        } catch (t: Throwable) {
            // Review, code review 2026-08-15: was `catch (e: Exception)`, contradicting this
            // method's own "never throws" contract — an Error (e.g. OutOfMemoryError, plausible
            // given the sample buffer this method allocates) must fail closed exactly like any
            // other Throwable, matching this project's consistent discipline since Story 1.5.
            Resolution.Failed
        }
    }

    /**
     * AD-26 additive refresh, called on ANALYSIS_DISPATCHER after cached MVP data has been
     * returned. Reuses the paced side capture without running BPM/key detection or touching tags.
     * A column-only update preserves concurrent range/grid/phrase changes. Failure leaves the
     * cached row usable and eligible for a later retry; low-confidence output is a completed doc.
     */
    fun refreshOutroIfNeeded(trackId: Long, source: AudioSource): Boolean = runCatching {
        val cached = analysisRepository.loadAnalysis(trackId) ?: return false
        if (cached.analysisVersion != AnalysisResult.CURRENT_VERSION || cached.waveformOverview == null ||
            OutroAnatomyDoc.decode(cached.outroAnatomyDoc) != null
        ) return false
        val signals = sampleForAnalysis(source, captureOnly = true)?.structureSignals ?: return false
        if (signals == StructureSignals.EMPTY) return false
        val grid = BeatGridDerivation.derive(signals, cached.bpm)
        val phrases = PhraseMapDoc.decode(cached.phraseMapDoc)?.takeIf { it.confidence >= OutroDerivation.MIN_CONFIDENCE }
        val doc = OutroDerivation.derive(signals, grid, phrases?.boundaries?.map { it.startFrame }.orEmpty())
            ?: return false
        analysisRepository.updateOutroAnatomy(trackId, OutroAnatomyDoc.encode(doc))
        true
    }.getOrDefault(false)

    /** Story 7.2: repair provenance for the retained MVP grid, then refresh optional timing docs
     * in one capture. A valid weak document is completed, not pending; a missing capture fingerprint
     * alone does not schedule another pass. A different measured grid is adopted only by required
     * detection, never asynchronously over the grid a live deck is already using.
     *
     * [pacingMs] paces the optional capture exactly as [detectAndPersist]'s does — see its KDoc.
     * `MixerController.onScanLibrary` is the one caller that passes the scan-only constant. */
    suspend fun refreshStructureIfNeeded(
        trackId: Long,
        source: AudioSource,
        pacingMs: Long = chunkPacingMs,
    ): Boolean = runCatching {
        var cached = analysisRepository.loadAnalysis(trackId) ?: return false
        if (cached.analysisVersion != AnalysisResult.CURRENT_VERSION || cached.waveformOverview == null) return false
        // Story 8.2 (AD-29): the Effective Grid this row's dependent documents live on — the
        // owner calibration when present (trusted, no fallback), else the committed grid.
        // Uncalibrated rows resolve the committed grid exactly as before (OGC FR-13).
        val effectiveGrid = effectiveGridOf(cached)
        val ownerCalibrated = ownerGridOf(cached) != null
        var markerRepaired = false
        if (BeatGridDoc.decode(cached.beatGridDoc) == null) {
            val committed = cached.beatGrid
            val retainedMeasured = committedMeasuredGrid(cached)
            val marker = if (committed != null && committed.startFrame >= 0L && committed.intervalFrames > 0L) {
                BeatGridDoc(committed.startFrame, committed.intervalFrames, 0f, BeatGridDoc.GridSource.BPM_FALLBACK,
                    retainedMeasuredGrid = retainedMeasured)
            } else {
                BeatGridDoc(0L, 0L, 0f, BeatGridDoc.GridSource.LOW_CONFIDENCE)
            }
            val document = BeatGridDoc.encode(marker)
            // Stale measured coordinates remain committed, but their old dependent timing must
            // lose authority until this derivation revalidates it. Explicit weak docs also make
            // repair cheap: no capture is needed inline, and the inactive warm-up can promote.
            // Story 8.2 (Never-Overwritten Rule): on an OWNER-CALIBRATED row the stored dependent
            // documents are owner-dependent (the owner-re-based phrase map lives on the OWNER
            // grid — its authority does not derive from the committed grid being repaired here),
            // so marker repair PRESERVES them verbatim instead of blanking them into markers.
            val phrase = if (retainedMeasured != null && !ownerCalibrated) PhraseMapDoc.encode(PhraseMapDoc(emptyList(), 0f)) else cached.phraseMapDoc
            val outro = if (retainedMeasured != null && !ownerCalibrated) OutroAnatomyDoc.encode(
                OutroAnatomyDoc(OutroAnatomyDoc.OutroClassification.UNEVEN, 0L, 0f),
            ) else cached.outroAnatomyDoc
            if (!analysisRepository.updateOptionalStructureIfUnchanged(trackId, cached, grid = document,
                    phrase = phrase, outro = outro)) return false
            // This repaired snapshot is the baseline for any later, suspendable capture publication.
            cached = cached.copy(beatGridDoc = document, phraseMapDoc = phrase, outroAnatomyDoc = outro)
            markerRepaired = true
        }
        // Story 8.2: the phrase document validates against the EFFECTIVE grid, never the
        // committed column (the owner-re-based doc decodes on the owner grid; a committed-grid
        // decode would flag it stale forever — a refresh loop the rule forbids).
        val needsPhrase = PhraseMapDoc.decode(cached.phraseMapDoc, effectiveGrid) == null
        val needsOutro = OutroAnatomyDoc.decode(cached.outroAnatomyDoc) == null
        if (!needsPhrase && !needsOutro) return markerRepaired
        val signals = captureOptionalStructure(source, pacingMs) ?: return markerRepaired
        // Story 8.4 (OGC FR-6/AD-29): the SAME derivation call also yields the Suggest candidate
        // document — the groove scan's already-computed evidence, nothing re-derived and no second
        // scan. It rides this publish below with the grid/phrase/outro it was measured alongside.
        val (grid, suggest) = deriveGridWithSuggestCandidates(signals, cached.bpm)
        val derived = PhraseDerivation.derive(signals, grid) ?: PhraseMapDoc(emptyList(), 0f)
        // Code review 2026-10-28: a confident map measured on a grid the row does not use is not a
        // completed weak result — keep the existing column so the phrase stays retryable once the
        // measured grid is promoted (Story 7.3) instead of freezing a confidence-zero map.
        // Story 8.2 (Never-Overwritten Rule, owner rows): fresh boundaries land RE-BASED onto the
        // EFFECTIVE grid (an engine re-base — the marker is NOT stamped); a confidence-zero
        // derivation PRESERVES the stored owner-re-based column verbatim (an engine capture never
        // blanks owner-dependent data) unless the column is absent or invalid, in which case the
        // explicit low-confidence marker completes it so the flag converges (no refresh loop).
        // Uncalibrated rows keep the exact pre-8.2 shape below (byte-identical, OGC FR-13).
        val phrase: PhraseMapDoc? = when {
            ownerCalibrated && derived.boundaries.isNotEmpty() -> {
                val rebased = derived.rebasedTo(effectiveGrid!!, ownerRebased = false)
                when {
                    rebased != null -> rebased
                    PhraseMapDoc.decode(cached.phraseMapDoc, effectiveGrid) != null -> null
                    else -> PhraseMapDoc(emptyList(), 0f)
                }
            }
            ownerCalibrated ->
                if (PhraseMapDoc.decode(cached.phraseMapDoc, effectiveGrid) != null) null else PhraseMapDoc(emptyList(), 0f)
            else -> {
                val gridMismatch = effectiveGrid != null && derived.boundaries.isNotEmpty() &&
                    !derived.isCompatibleWith(effectiveGrid)
                if (gridMismatch) null else derived.takeIf { effectiveGrid != null && it.isCompatibleWith(effectiveGrid) }
                    ?: PhraseMapDoc(emptyList(), 0f)
            }
        }
        // A new capture can invalidate an existing confident map even when only the outro
        // triggered refresh; authoritative output always replaces that document.
        val existingOutro = OutroAnatomyDoc.decode(cached.outroAnatomyDoc)
        val refreshOutro = needsOutro || existingOutro?.classification == OutroAnatomyDoc.OutroClassification.UNEVEN
        val outro = if (refreshOutro) {
            OutroDerivation.derive(signals, grid,
                phrase?.takeIf { it.confidence >= PhraseDerivation.MIN_CONFIDENCE }?.boundaries?.map { it.startFrame }.orEmpty())
                ?: OutroAnatomyDoc(OutroAnatomyDoc.OutroClassification.UNEVEN, 0L, 0f)
        } else existingOutro
        val published = analysisRepository.updateOptionalStructureIfUnchanged(
            trackId, cached,
            phrase = phrase?.let { PhraseMapDoc.encode(it) } ?: cached.phraseMapDoc,
            outro = outro?.let { OutroAnatomyDoc.encode(it) },
            fingerprint = if (signals != StructureSignals.EMPTY) StructureSignals.FINGERPRINT else cached.structureFingerprint,
            // Review loop 2 (ECH2-1): a scan that never ran captures nothing — keep the row's
            // stored document unchanged instead of writing a null over it.
            suggest = suggest ?: cached.suggestCandidatesDoc,
        )
        published || markerRepaired
    }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it else false }

    /** Story 7.3: a row still serving a fallback grid that has not completed a promotion attempt.
     * MEASURED, or LOW_CONFIDENCE with a stamped capture fingerprint, is a completed outcome.
     *
     * CAP-1 (2026-11-08): a MEASURED doc is a completed derivation ONLY when it carries the current
     * [BeatGridDoc.FINGERPRINT] — and [BeatGridDoc.decode] returns `null` for a superseded
     * fingerprint, so a stale (pre-bump) MEASURED row never reaches the branch below: it enters
     * through the `?: return true` above and re-derives via the warm-up queue. Only the row actually
     * decoded under the current derivation stays ineligible; BPM_FALLBACK marker repair and the
     * LOW_CONFIDENCE capture-stamp rule are untouched by that. */
    fun isPromotionEligible(result: AnalysisResult): Boolean {
        if (result.analysisVersion != AnalysisResult.CURRENT_VERSION || result.waveformOverview == null || result.bpm == null) return false
        val doc = BeatGridDoc.decode(result.beatGridDoc) ?: return true
        return when (doc.source) {
            // Reached only by a doc decoded under the CURRENT derivation (see this method's KDoc):
            // a completed, trusted re-derivation — never part of the work queue.
            BeatGridDoc.GridSource.MEASURED -> false
            BeatGridDoc.GridSource.BPM_FALLBACK -> true
            BeatGridDoc.GridSource.LOW_CONFIDENCE -> result.structureFingerprint != StructureSignals.FINGERPRINT
        }
    }

    /** Story 7.3 (AD-27 amendment): promote an inactive track's committed grid to a confident
     * measured grid, with phrase map and outro derived from the same capture, in one guarded
     * write. Never runs BPM/key detection and never touches tags. A weak capture records a
     * LOW_CONFIDENCE marker and keeps the committed grid.
     *
     * [pacingMs] paces that capture exactly as [detectAndPersist]'s does — see its KDoc. The
     * background warm-up leaves it at the default (it deliberately runs during a live set,
     * SM-C1); `MixerController.onScanLibrary` passes the scan-only constant. */
    suspend fun promoteIfEligible(
        trackId: Long,
        source: AudioSource,
        guard: PromotionGuard = PromotionGuard.ALWAYS_INACTIVE,
        pacingMs: Long = chunkPacingMs,
    ): PromotionOutcome = runCatching {
        val cached = analysisRepository.loadAnalysis(trackId) ?: return PromotionOutcome.NotEligible
        if (!isPromotionEligible(cached)) return PromotionOutcome.NotEligible
        if (!guard.isInactive(trackId)) return PromotionOutcome.Discarded
        val signals = captureOptionalStructure(source, pacingMs) ?: return PromotionOutcome.Unavailable
        if (signals == StructureSignals.EMPTY) return PromotionOutcome.Unavailable
        // Story 8.2 (AD-29): an owner calibration survives promotion (merge-preserve + never-set
        // writes) and stays the row's Effective Grid even as the measured grid becomes the new
        // COMMITTED grid — so the promoted phrase document lands RE-BASED onto the Effective
        // Grid (an engine re-base, marker NOT stamped), and the weak path validates its kept
        // phrase against the Effective Grid too. Uncalibrated rows read the committed grid
        // (byte-identical, OGC FR-13).
        val effectiveGrid = effectiveGridOf(cached)
        val ownerCalibrated = ownerGridOf(cached) != null
        // Story 8.4 (OGC FR-6/AD-29): the same derivation yields the Suggest candidate document —
        // the groove scan's already-computed bars, captured at promotion time so an existing
        // (pre-increment) library obtains chips as the warm-up lane reaches each track.
        val (gridDoc, suggest) = deriveGridWithSuggestCandidates(signals, cached.bpm)
        val phrase = PhraseDerivation.derive(signals, gridDoc) ?: PhraseMapDoc(emptyList(), 0f)
        val outro = OutroDerivation.derive(signals, gridDoc,
            phrase.takeIf { it.confidence >= OutroDerivation.MIN_CONFIDENCE }?.boundaries?.map { it.startFrame }.orEmpty())
            ?: OutroAnatomyDoc(OutroAnatomyDoc.OutroClassification.UNEVEN, 0L, 0f)
        val measured = gridDoc.source == BeatGridDoc.GridSource.MEASURED && gridDoc.intervalFrames > 0L
        val published = guard.publishIfInactive(trackId) {
            if (measured) {
                // Story 8.2: the promoted phrase is an owner-row-aware write — fresh boundaries
                // re-based onto the Effective Grid; on re-base failure the stored column is
                // preserved verbatim when it still decodes against the Effective Grid, else the
                // explicit low-confidence marker completes it (never blank, never a loop).
                val promotedPhrase: List<Byte> = when {
                    !ownerCalibrated -> PhraseMapDoc.encode(phrase)
                    phrase.boundaries.isEmpty() ->
                        // Story 8.2 (Never-Overwritten Rule): a confidence-zero EMPTY fresh
                        // derivation never blanks the stored owner-re-based phrase doc — preserve
                        // the stored column when it still decodes against the Effective Grid
                        // (the refresh path's shape), else the explicit low-confidence marker
                        // completes it so the flag converges.
                        if (PhraseMapDoc.decode(cached.phraseMapDoc, effectiveGrid) != null) cached.phraseMapDoc!!
                        else PhraseMapDoc.encode(PhraseMapDoc(emptyList(), 0f))
                    else -> {
                        val rebased = phrase.rebasedTo(effectiveGrid!!, ownerRebased = false)
                        when {
                            rebased != null -> PhraseMapDoc.encode(rebased)
                            PhraseMapDoc.decode(cached.phraseMapDoc, effectiveGrid) != null -> cached.phraseMapDoc!!
                            else -> PhraseMapDoc.encode(PhraseMapDoc(emptyList(), 0f))
                        }
                    }
                }
                analysisRepository.promoteMeasuredStructureIfUnchanged(
                    trackId, cached, BeatGrid(gridDoc.startFrame, gridDoc.intervalFrames),
                    gridDoc = BeatGridDoc.encode(gridDoc),
                    phrase = promotedPhrase,
                    outro = OutroAnatomyDoc.encode(outro),
                    fingerprint = StructureSignals.FINGERPRINT,
                    suggest = suggest ?: cached.suggestCandidatesDoc,
                )
            } else {
                // AC-4: the committed grid stays; no boundaries derived from a sub-threshold grid are
                // persisted. A still-valid existing map/outro on the committed grid is kept.
                val retainedMeasured = committedMeasuredGrid(cached)
                val weak = BeatGridDoc(gridDoc.startFrame, gridDoc.intervalFrames, gridDoc.confidence,
                    BeatGridDoc.GridSource.LOW_CONFIDENCE, retainedMeasuredGrid = retainedMeasured)
                // Rejected legacy measured timing is not a still-valid dependent derivation.
                // Preserve trusted MVP-grid docs only when no stale measured commit is retained.
                // Story 8.2: validation decodes against the EFFECTIVE grid (the owner-re-based
                // phrase doc lives on the owner grid and is never a dependent of the rejected
                // measured timing), so an owner row preserves it instead of freezing a marker.
                val keptPhrase = cached.phraseMapDoc?.takeIf {
                    (retainedMeasured == null || ownerCalibrated) && PhraseMapDoc.decode(it, effectiveGrid) != null
                }
                val keptOutro = cached.outroAnatomyDoc?.takeIf {
                    retainedMeasured == null && OutroAnatomyDoc.decode(it) != null
                }
                analysisRepository.updateOptionalStructureIfUnchanged(
                    trackId, cached,
                    grid = BeatGridDoc.encode(weak),
                    phrase = keptPhrase ?: PhraseMapDoc.encode(PhraseMapDoc(emptyList(), 0f)),
                    outro = keptOutro ?: OutroAnatomyDoc.encode(outro),
                    fingerprint = StructureSignals.FINGERPRINT,
                    suggest = suggest ?: cached.suggestCandidatesDoc,
                )
            }
        }
        when {
            published != true -> PromotionOutcome.Discarded
            measured -> PromotionOutcome.Promoted
            else -> PromotionOutcome.LowConfidence
        }
    }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it else PromotionOutcome.Failed }

    /**
     * CAP-1 (2026-11-10, diagnostics-only): the SAME whole-stream structure capture the promotion
     * and refresh lanes run ([captureOptionalStructure]), exposed read-only so the opt-in audit
     * probes can re-derive against captured signals and print instrumentation (the groove-scan
     * trace) WITHOUT duplicating the capture implementation elsewhere. Never writes any store;
     * `null` when the source cannot be decoded (fail-closed, mirroring [verifyDecodedLength]).
     * Not part of the production contract — its callers live in the audit probes only.
     */
    suspend fun captureStructureSignals(source: AudioSource, pacingMs: Long = chunkPacingMs): StructureSignals? =
        captureOptionalStructure(source, pacingMs)

    /**
     * Story 8.4 (OGC FR-6, AD-29): one derivation call that ALSO captures the groove scan's
     * already-computed evidence into the additive Suggest candidate document. [BeatGridDerivation.derive]'s
     * opt-in `onScanTrace` fires only on the successful path — review loop 2 (ECH2-1): when the
     * derivation early-exits the scan never ran, so there is NO measured steady start (the grid's
     * own start is a placeholder, often file position 0) and the document stays unwritten: the row
     * keeps "never captured" and the strip disables, exactly the NO-DOC contract. No second scan,
     * no new detector output, no raw signals persisted.
     */
    private fun deriveGridWithSuggestCandidates(
        signals: StructureSignals,
        expectedBpm: Float?,
    ): Pair<BeatGridDoc, List<Byte>?> {
        var trace: GrooveScanTrace? = null
        val grid = BeatGridDerivation.derive(signals, expectedBpm) { trace = it }
        val doc = trace?.let(SuggestCandidatesDoc::fromScanTrace)
        return grid to doc?.let(SuggestCandidatesDoc::encode)
    }

    /** Yield the serial analysis worker between optional chunks; required analysis can run
     * without a second concurrent decoder/DSP lane. Cancellation closes the paused capture.
     * [pacingMs] is the caller's pace — the live-safe default, or the scan-only constant from
     * [promoteIfEligible]/[refreshStructureIfNeeded]'s callers. */
    private suspend fun captureOptionalStructure(source: AudioSource, pacingMs: Long): StructureSignals? {
        if (!decodePort.canDecode(source)) return null
        val capture = analyzer.openStructureCapture(OUTPUT_SAMPLE_RATE) ?: return null
        val decoder = decodePort.openDecoder(source)
        try {
            val chunk = FloatArray(CHUNK_FRAMES * CHANNELS)
            while (true) {
                kotlin.coroutines.coroutineContext.ensureActive()
                val frames = try { decoder.decodeNextChunk(chunk) } catch (e: Exception) { break }
                if (frames <= 0) break
                val mono = stereoToMono(chunk, frames)
                capture.accept(mono, mono.size)
                kotlinx.coroutines.delay(pacingMs.coerceAtLeast(1L))
            }
            return capture.finish()
        } finally {
            decoder.close()
        }
    }

    /**
     * Scan→verify escalation (post-fix live run, 2026-09-15): a decode-ONLY pass that counts the
     * stream's genuine decoded length — every frame to end-of-stream — WITHOUT the 60 s sampling
     * window and WITHOUT any BPM/key DSP. The planner's verified-length runway
     * ([AnalysisResult.decodedTotalFrames]) is written by [detectAndPersist] only for tracks that
     * genuinely needed detection; a library analyzed before that column existed (or any resolved
     * row lacking the verified length) never re-detects on load, so this pass exists to converge
     * those rows through [MixerController.onScanLibrary]'s explicit scan action.
     *
     * The caller supplies [pacingMs]. The scan passes a small value — a scan never runs while any
     * deck is PLAYING ([MixerController.onScanLibrary]'s guard guarantees it), so the
     * real-time-friendly pacing of [sampleForAnalysis] is unnecessary and the pass can finish in
     * seconds per track instead of minutes. The default here mirrors [chunkPacingMs] so any future
     * caller that does NOT hold that guarantee inherits the same safe paced behavior.
     *
     * Returns `null` (never throws) when the source cannot be decoded at all (mirrors
     * [sampleForAnalysis]'s fail-closed contract), or zero frames (an empty/truncated stream —
     * nothing is recorded, the row stays unverified and the next scan retries it).
     */
    fun verifyDecodedLength(source: AudioSource, pacingMs: Long = chunkPacingMs): Long? {
        if (!decodePort.canDecode(source)) return null
        val decoder = try {
            decodePort.openDecoder(source)
        } catch (e: Exception) {
            return null
        }
        try {
            val chunk = FloatArray(CHUNK_FRAMES * CHANNELS)
            var decodedTotalFrames = 0L
            // Diagnosis fix 2026-09-16: real VBR files can carry a corrupt/padded tail region that
            // makes the underlying decoder THROW mid-stream (observed as a JLayer
            // `LayerIIIDecoder` ArrayIndexOutOfBoundsException on real library files that decode
            // perfectly for minutes then blow up on a garbage frame near the end). Before this fix
            // the throw escaped `verifyDecodedLength`, the scan's runCatching swallowed it as
            // `null`, and EVERY such track came back "unverified" — the length-verification pass
            // silently did nothing for them. The verifiable ceiling is the last frame the stream
            // genuinely decoded, so the pass now STOPS on a decode throw and records that ceiling
            // (`takeIf { it > 0L }` below): upbeat, planner-safe — the planner never schedules a
            // transition past audibly-decodable audio (the failing tail is exactly the overrun
            // region this escalation exists to keep the planner out of). A throw on the very FIRST
            // chunk (a genuinely undecodable file) still yields `null` = fail-closed. Playback is
            // unaffected by the change: with the verified ceiling in place the planner mixes away
            // before those tails are ever reached.
            while (true) {
                val framesDecoded = try {
                    decoder.decodeNextChunk(chunk)
                } catch (e: Exception) {
                    break // verified up to the last good chunk
                }
                if (framesDecoded <= 0) break
                decodedTotalFrames += framesDecoded
                Thread.sleep(pacingMs)
            }
            return decodedTotalFrames.takeIf { it > 0L }
        } finally {
            decoder.close()
        }
    }

    /**
     * Decodes up to [TARGET_SECONDS] of audio (or the whole track, if shorter) through a fresh
     * [com.ocbpautomixer.core.audio.TrackDecoder], downmixing to mono for [Analyzer], and then —
     * Diagnosis fix 2026-09-15 — keeps decoding through the SAME open decoder to the stream's
     * genuine end, counting every frame, so [AnalysisResult.decodedTotalFrames] can record the
     * track's VERIFIED decoded length (the auto-mix planner's truthful runway; the decoder's
     * header-reported `totalFrames` can overestimate on a mis-estimating VBR/Xing duration, which
     * planned the live run's mix-3 crossfade ~43 s past the real end). Returns `null` if the source
     * cannot be opened at all (mirrors `canLoad`'s false-positive risk that `Deck.load` already
     * guards against — the Story 2.3 Dev Notes on `MediaCodec.configure` apply). The full-stream
     * pass adds roughly `(trackLength − 60 s) × pacing` to the one-time analysis wall-clock (a
     * 3-minute track ≈ 2 extra minutes in the background, never on the playing thread — a once per
     * never-analyzed track cost, cached forever afterward).
     *
     * [pacingMs] is the per-chunk decode pace (both loops). The default ([chunkPacingMs], 50 ms) is
     * the live-safe value: a decode session that competes with a *playing* deck's decoder must
     * yield between chunks (see the class KDoc). Only a caller that structurally excludes
     * concurrent playback may pass a smaller value — today that is
     * `MixerController.onScanLibrary`, whose guard refuses to start while any deck is PLAYING
     * (same rationale as [verifyDecodedLength]'s `pacingMs`).
     */
    private fun sampleForAnalysis(
        source: AudioSource,
        captureOnly: Boolean = false,
        pacingMs: Long = chunkPacingMs,
    ): AnalysisDecode? {
        if (!decodePort.canDecode(source)) return null
        val structureCapture = analyzer.openStructureCapture(OUTPUT_SAMPLE_RATE)
        if (captureOnly && structureCapture == null) return null
        val decoder = try {
            decodePort.openDecoder(source)
        } catch (e: Exception) {
            return null
        }
        try {
            val targetFrames = if (captureOnly) 0 else OUTPUT_SAMPLE_RATE * TARGET_SECONDS
            val chunk = FloatArray(CHUNK_FRAMES * CHANNELS)
            // Story 6-1 (AD-26/AD-13 amendment): open the structure raw-signal accumulator for the
            // whole-track pass. This is the SAME paced side decode (fresh independent decoder, the
            // same per-chunk pacing yield) — no second decoder, no playback-ring access. Null when the
            // port produces no structure capture (default implementations/test fakes); the pass is
            // then byte-identical to before, so only a structure-capable port (KotlinDetectionPort)
            // changes any output.
            // Review, code review 2026-08-15: was a boxed `ArrayList<Float>` (480,000 individually
            // boxed Float objects at the full 10s window) — a preallocated primitive array with a
            // tracked write index avoids that GC-pressure cost entirely; the exact upper bound is
            // already known (`targetFrames`), so no growable structure is needed.
            val monoFrames = FloatArray(targetFrames)
            var framesCollected = 0
            var decodedTotalFrames = 0L
            while (framesCollected < targetFrames) {
                // Diagnosis fix 2026-09-16 (session-2): same corrupt-tail guard as the drain below
                // and verifyDecodedLength — a real VBR tail that throws mid-decode ends the
                // sampling window at the last good chunk, keeps whatever was already collected, and
                // is analyzed exactly like an early end-of-stream. A throw on the very first chunk
                // leaves `framesCollected == 0`, and the caller's empty-samples check still fails
                // closed. Before this guard the throw escaped to detectAndPersist's outer catch,
                // the whole detection pass returned Failed, NOTHING was persisted, and the track
                // escalated through the 5-3 backfill gate on every later load/scan forever.
                val framesDecoded = try {
                    decoder.decodeNextChunk(chunk)
                } catch (e: Exception) {
                    break // analyzed up to the last good chunk
                }
                if (framesDecoded <= 0) break // end of stream — analyze whatever was collected
                decodedTotalFrames += framesDecoded
                val mono = stereoToMono(chunk, framesDecoded)
                // Story 6-1: the structure accumulator sees every decoded chunk from file start
                // (the whole track), independent of the 60 s window the DSP window is capped at.
                structureCapture?.accept(mono, mono.size)
                val toCopy = minOf(mono.size, targetFrames - framesCollected)
                mono.copyInto(monoFrames, destinationOffset = framesCollected, endIndex = toCopy)
                framesCollected += toCopy
                // Paced, not back-to-back (see class KDoc): yields codec/CPU time between chunks
                // so a concurrently *playing* deck's own decoder is never starved by this
                // analysis-only decode session competing for the same limited platform resources.
                Thread.sleep(pacingMs)
            }
            // Diagnosis fix 2026-09-15: the sampling window is collected; now drain the SAME open
            // decoder to genuine end-of-stream (this is the one place a real full-stream decode
            // happens, reuse it instead of opening a second session) — pacing preserved throughout
            // so a long verification pass never starves a concurrently playing deck.
            while (true) {
                val framesDecoded = try {
                    decoder.decodeNextChunk(chunk)
                } catch (e: Exception) {
                    break // verified up to the last good chunk
                }
                if (framesDecoded <= 0) break
                decodedTotalFrames += framesDecoded
                // Story 6-1: the drain loop feeds the structure accumulator too, so the capture
                // spans the whole track (not just the 60 s window). The 60 s window is only the part
                // that reaches the BPM/key/grid DSP; the structure envelope retains the whole canvas.
                if (structureCapture != null) {
                    val mono = stereoToMono(chunk, framesDecoded)
                    structureCapture.accept(mono, mono.size)
                }
                Thread.sleep(pacingMs)
            }
            return AnalysisDecode(
                samples = monoFrames.copyOf(framesCollected),
                sampleRate = OUTPUT_SAMPLE_RATE,
                decodedTotalFrames = decodedTotalFrames,
                structureSignals = structureCapture?.finish(),
            )
        } finally {
            decoder.close()
        }
    }

    private companion object {
        /**
         * A representative sampling window, long enough for [BpmDetector]'s autocorrelation to see
         * several beat periods even at slow tempos (a single second only just covers one period at
         * 60 BPM) — [KeyDetector] itself only ever looks at its own internal ~1.5s/65,536-sample
         * cap regardless of how much is handed to it, so a longer window costs nothing there.
         *
         * Was 10 s from the very start of the file; widened to 60 s by the 2026-09 BPM-misdetection
         * fix because the first D&B track the app analyzed from real audio (174 BPM WOODLOUSE in the
         * ocbp-parity fixtures) came back 128 BPM: its ~14 s ambient intro's spurious periodicity
         * won a 10 s window's autocorrelation outright, while every tested sampling strategy that
         * admitted ≥ a minute of the beat body (0-60 s, or a multi-window median) read all 8 real
         * fixture tracks correctly (≈176 BPM). With [BpmDetector]'s octave disambiguation, the first
         * minute of beat content overbears intro aberrations for typical DJ tracks. A 60 s
         * pass still finishes in ~35-40 s of background wall-clock at the pacing constant (50ms
         * per chunk since sprint-change 2026-09-08 — was ~20 s at 30ms), surfaced via
         * the established loading state, and is cached forever afterward (sidecar + tag write-back).
         *
         * KNOWN LIMITATION, owner-confirmed 2026-10-01: a track whose ambient intro exceeds 60 s
         * can still misdetect, with nothing signalling that it happened. The app ships this way and
         * the fix is deferred, not forgotten.
         *
         * Correction to the rationale this constant originally carried. Multi-window analysis with
         * median fusion is still the fully general fix, and it was still not taken here — but the
         * reason recorded in `sprint-change-proposal-2026-09-07.md:58` ("fair proportional offsets
         * would drain most of the file") no longer holds. The 2026-09-15 diagnosis fix added the
         * full-stream drain in [sampleForAnalysis], so every analysis pass already decodes the
         * entire file and throws all but its first 60 s away, purely to count frames for
         * [AnalysisResult.decodedTotalFrames]. The file is already drained; this window is only the
         * part that reaches the DSP, so additional windows cost DSP time, not decode budget. The
         * constraints that actually remain are DSP cost and time-to-first-result against AD-8's
         * bounded commit wait (notably, a whole-file pass cannot yield a BPM until it finishes, so
         * a real fix wants provisional-then-refined results, not a longer blocking read).
         *
         * See "Deferred from: analysis-window design review (2026-10-01) — the 60s head-only
         * analysis window" in `_bmad-output/implementation-artifacts/deferred-work.md` for the
         * ranked options and their trade-offs. Short version: retain [BpmDetector]'s per-frame
         * spectral flux for the whole pass (100 Hz — ~144 KB per 6 min) instead of discarding it,
         * which makes N windows nearly free; fuse them on the tempo axis; and gate each window on
         * onset-confidence, since proportional offsets otherwise reintroduce mid-track breakdowns
         * that this head-only window never sees. Do not simply raise this constant — that relocates
         * the cliff to a longer intro at linear wall-clock cost — and do not add a fourth static
         * tempo-correction heuristic to [BpmDetector] (see the 5-8 flakiness finding).
         */
        const val TARGET_SECONDS = 60
        const val OUTPUT_SAMPLE_RATE = 48_000
        const val CHUNK_FRAMES = 4_096
        const val CHANNELS = 2

        /**
         * ~85ms of audio decodes per [CHUNK_FRAMES] chunk at 48kHz — pacing by 50ms between chunks
         * (30ms was found necessary during real on-device verification, see class KDoc; widened to
         * 50ms by sprint-change 2026-09-08 to protect the desktop real-time writer while the single
         * dedicated MIN_PRIORITY analysis thread in `MixerController` owns the lane) keeps this
         * analysis-only decode session from starving the playing deck. The pacing, not the chunk
         * size, sets the wall-clock: a [TARGET_SECONDS] pass now finishes in roughly
         * ~35-40s of background time for the wide 60 s window (once per never-analyzed track —
         * cached forever afterward), never blocking playback either way (AC-2), and the loading
         * state the picker surfaces meanwhile absorbs the extra latency without a new code path.
         * Shared by Android, where the once-per-track cost is absorbed by the same loading state /
         * Story 3.3 bounded commit wait. (Emulator tuning history: 30ms was the ART-measured
         * safety margin for the concurrently playing deck; the bump is desktop-writer driven and
         * costs only ~14 extra seconds on the one-time 60 s analysis pass.)
         */
        const val CHUNK_PACING_MS = 50L

        /** DJ-relevant tempo range, generously wide (matches [BpmDetector]'s own 60-200 core range
         * with margin either side so a legitimate outlier genre isn't rejected, while an obviously
         * corrupted/hostile tag value like "9999" or "-1" or `Float.POSITIVE_INFINITY` is). */
        private const val MIN_PLAUSIBLE_BPM = 20f
        private const val MAX_PLAUSIBLE_BPM = 400f

        /** Camelot wheel notation: 1-12 followed by A (minor) or B (major), e.g. "8A". */
        private val CAMELOT_PATTERN = Regex("^(1[0-2]|[1-9])[AB]$")

        fun Float.isPlausibleBpm(): Boolean = isFinite() && this in MIN_PLAUSIBLE_BPM..MAX_PLAUSIBLE_BPM

        /**
         * Story 2.23 (AC-4): folds a BPM value into [range]'s `[minBpm, maxBpm]` band (inclusive
         * both ends) via a converging loop — repeatedly doubling while below the floor, and (as an
         * independent second pass) repeatedly halving while above the ceiling. E.g. 39→156 in the
         * 80-180 range (one doubling lands at 78, still below the 80 floor, so a second is needed).
         * An in-range value is returned byte-for-byte unchanged (no spurious multiply/divide drift).
         *
         * Code review 2026-09-02 (Edge Case Hunter): guards `this <= 0f` up front — without it, `0f`
         * would loop forever below a positive floor (`0f * 2f` stays `0f`) and a negative input would
         * diverge away from a positive floor instead of converging. Currently unreachable from either
         * real call site (both gate on [isPlausibleBpm] — `20f..400f` — first), but this function
         * relies entirely on that caller discipline with no self-defense otherwise.
         *
         * Code review 2026-09-02 (Blind Hunter): this loop only provably converges for every input
         * when `range.maxBpm / range.minBpm >= 2` (or `range.minBpm == 0f`) — true for all 3 shipped
         * [AnalysisRange] values today (2.25, exactly 2.0, and no-floor respectively). A hypothetical
         * future range narrower than one octave (e.g. 100-140) would NOT be guaranteed to converge for
         * every input (e.g. 99 in a 100-140 band: doubles to 198, exits the floor loop; halves to 99,
         * exits the ceiling loop; final result 99 — still outside the band on both sides). Any new
         * [AnalysisRange] entry MUST preserve `maxBpm / minBpm >= 2` (or `minBpm == 0f`).
         */
        fun Float.correctedIntoRange(range: AnalysisRange): Float {
            if (!(this > 0f)) return this
            var corrected = this
            while (corrected < range.minBpm) corrected *= 2f
            while (corrected > range.maxBpm) corrected /= 2f
            return corrected
        }

        fun String?.isValidCamelotKey(): Boolean = this != null && CAMELOT_PATTERN.matches(this)
    }
}
