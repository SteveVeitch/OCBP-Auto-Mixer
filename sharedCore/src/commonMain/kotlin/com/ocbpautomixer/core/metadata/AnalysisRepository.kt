package com.ocbpautomixer.core.metadata

import com.ocbpautomixer.core.analysis.AnalysisResult
import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.analysis.effectiveGridOf
import com.ocbpautomixer.core.metadata.db.AppDatabase

/** Story 6-1 (AD-26): an upper bound on a plausible derivation fingerprint, so a hostile/corrupt
 * `structure_fingerprint` column value is normalized to `null` instead of being trusted. */
private const val MAX_STRUCTURE_FINGERPRINT_LENGTH = 128

/** Story 6-1 code review (AD-26): an upper bound on a plausible derived structure document, so a
 * hostile/corrupt/oversized `*_doc` BLOB fails closed to `null` on read instead of being boxed into
 * a `List<Byte>` (a ~16x transient on every `loadAnalysis`, which Epic 3's picker calls once per
 * candidate per mix cycle). Real derived docs (beat grid / outro anatomy / phrase map) are at most a
 * few KB even for a long track, so this is a generous ceiling. */
private const val MAX_STRUCTURE_DOC_BYTES = 1 shl 20

/**
 * Plain-SQL sidecar repository for [AnalysisResult] (AD-9/AD-11). Pure Kotlin,
 * zero platform code - mirrors [LibraryRepository]'s shape. Lives in `metadata/`
 * per AD-18's Structural Seed ("metadata/ - SQLDelight schema, sidecar cache"),
 * distinct from `analysis/`'s orchestration-only role (moved here in code
 * review, 2026-08-15 - originally landed in `analysis/` alongside the
 * `Analyzer`/`DetectionPort` orchestration types it was built next to).
 */
class AnalysisRepository(private val database: AppDatabase) {
    /** Story 7.2: an optional capture may yield while required analysis or range correction writes
     * the same versioned row. Compare and publish in one short transaction; never hold it over
     * capture/derivation. Only optional columns can change, and stale work is discarded. */
    fun updateOptionalStructureIfUnchanged(
        trackId: Long,
        expected: AnalysisResult,
        grid: List<Byte>? = expected.beatGridDoc,
        phrase: List<Byte>? = expected.phraseMapDoc,
        outro: List<Byte>? = expected.outroAnatomyDoc,
        fingerprint: String? = expected.structureFingerprint,
        // Story 8.4 (AD-29): the Suggest candidate document travels in the SAME guarded publish as
        // the grid/phrase/outro it was derived alongside. Defaults to the expected row's own bytes,
        // so a caller that captured nothing (the marker-repair path) writes the column unchanged.
        suggest: List<Byte>? = expected.suggestCandidatesDoc,
    ): Boolean = database.transactionWithResult {
        if (expected.analysisVersion != AnalysisResult.CURRENT_VERSION || expected.waveformOverview == null ||
            loadAnalysis(trackId) != expected
        ) return@transactionWithResult false
        database.analysisQueries.updateOptionalStructureDocuments(
            beat_grid_doc = grid?.let { encodeDoc(it) },
            phrase_map_doc = phrase?.let { encodeDoc(it) },
            outro_anatomy_doc = outro?.let { encodeDoc(it) },
            structure_fingerprint = normalizeFingerprint(fingerprint),
            suggest_candidates_doc = suggest?.let { encodeDoc(it) },
            track_id = trackId,
            analysis_version = expected.analysisVersion.toLong(),
        )
        true
    }

    /** Story 7.3 (AD-27 amendment): an inactive track's committed grid and every structure document
     * derived from the same capture become visible together, or not at all. Same short guarded
     * transaction as [updateOptionalStructureIfUnchanged]; BPM/key/raw BPM/waveform/length are never
     * written, so promotion can never disturb MVP analysis or tags. */
    fun promoteMeasuredStructureIfUnchanged(
        trackId: Long,
        expected: AnalysisResult,
        grid: BeatGrid,
        gridDoc: List<Byte>,
        phrase: List<Byte>?,
        outro: List<Byte>?,
        fingerprint: String?,
        // Story 8.4 (AD-29): the promoted capture's Suggest candidate document becomes visible
        // with the grid it was measured on. Defaulted to the expected row's own bytes so a
        // pre-8.4 caller keeps writing the column unchanged.
        suggest: List<Byte>? = expected.suggestCandidatesDoc,
    ): Boolean = database.transactionWithResult {
        if (expected.analysisVersion != AnalysisResult.CURRENT_VERSION || expected.waveformOverview == null ||
            grid.startFrame < 0L || grid.intervalFrames <= 0L || loadAnalysis(trackId) != expected
        ) return@transactionWithResult false
        database.analysisQueries.promoteMeasuredStructure(
            beat_grid_start_frame = grid.startFrame,
            beat_grid_interval_frames = grid.intervalFrames,
            beat_grid_doc = encodeDoc(gridDoc),
            phrase_map_doc = phrase?.let { encodeDoc(it) },
            outro_anatomy_doc = outro?.let { encodeDoc(it) },
            structure_fingerprint = normalizeFingerprint(fingerprint),
            suggest_candidates_doc = suggest?.let { encodeDoc(it) },
            track_id = trackId,
            analysis_version = expected.analysisVersion.toLong(),
        )
        true
    }

    // ---- Story 8.2 (AD-29/OGC FR-10/11): guarded owner-document writes ----

    /**
     * The guarded-write precondition shared by every owner-document write (the
     * [updateOptionalStructureIfUnchanged] L30-50 template): the row is still EXACTLY [expected]
     * (full-row equality — a concurrent detection save, promotion or refresh between the
     * caller's load and this write refuses), it is CURRENT_VERSION and waveform-bearing, and an
     * Effective Grid exists (owner calibration already present, else the committed grid) — no
     * calibration/cue without analysis, AD-29/OGC FR-13's boundary.
     */
    private fun ownerRowUnchanged(trackId: Long, expected: AnalysisResult): Boolean =
        expected.analysisVersion == AnalysisResult.CURRENT_VERSION && expected.waveformOverview != null &&
            effectiveGridOf(expected) != null && loadAnalysis(trackId) == expected

    /**
     * Story 8.2 (AD-29/OGC FR-3/FR-11): an owner grid calibration becomes visible TOGETHER with
     * its consequences — the owner document, the phrase map re-based onto the resulting Effective
     * Grid, and the re-snapped cue document — in one guarded write (the 7.3 atomic template), or
     * nothing is written and `false` is returned (outcome `Discarded`; the caller may retry).
     * The committed grid document is never touched here.
     *
     * `phraseDoc`/`cueDoc` are the FULL intended payloads derived from [expected] by the caller
     * ([com.ocbpautomixer.core.metadata.OwnerDocumentWriter]): `null` binds SQL NULL, which is
     * exactly right whenever [expected] carried no phrase/cue (the equality guard proves the row
     * still matches), and verbatim-preserved bytes when a re-base could not be computed.
     */
    fun saveOwnerGridCalibrationIfUnchanged(
        trackId: Long,
        expected: AnalysisResult,
        calibrationDoc: List<Byte>,
        phraseDoc: List<Byte>?,
        cueDoc: List<Byte>?,
    ): Boolean = database.transactionWithResult {
        if (!ownerRowUnchanged(trackId, expected)) return@transactionWithResult false
        database.analysisQueries.updateOwnerGridCalibration(
            owner_grid_calibration_doc = encodeDoc(calibrationDoc),
            phrase_map_doc = phraseDoc?.let { encodeDoc(it) },
            owner_cue_doc = cueDoc?.let { encodeDoc(it) },
            track_id = trackId,
            analysis_version = expected.analysisVersion.toLong(),
        )
        true
    }

    /**
     * Story 8.2 (OGC FR-11 "latest wins"/clearing): the owner calibration is REMOVED in one
     * guarded write together with its consequences — the phrase map re-based back onto the
     * COMMITTED grid and the cue re-snapped against it. `null` phrase/cue payloads bind SQL NULL
     * exactly as in [saveOwnerGridCalibrationIfUnchanged].
     */
    fun clearOwnerGridCalibrationIfUnchanged(
        trackId: Long,
        expected: AnalysisResult,
        phraseDoc: List<Byte>?,
        cueDoc: List<Byte>?,
    ): Boolean = database.transactionWithResult {
        if (!ownerRowUnchanged(trackId, expected)) return@transactionWithResult false
        database.analysisQueries.updateOwnerGridCalibration(
            owner_grid_calibration_doc = null,
            phrase_map_doc = phraseDoc?.let { encodeDoc(it) },
            owner_cue_doc = cueDoc?.let { encodeDoc(it) },
            track_id = trackId,
            analysis_version = expected.analysisVersion.toLong(),
        )
        true
    }

    /** Story 8.2 (AD-30/OGC FR-7): the owner cue saved alone — one guarded write, one per track. */
    fun saveOwnerCueIfUnchanged(trackId: Long, expected: AnalysisResult, cueDoc: List<Byte>): Boolean =
        database.transactionWithResult {
            if (!ownerRowUnchanged(trackId, expected)) return@transactionWithResult false
            database.analysisQueries.updateOwnerCueDoc(
                owner_cue_doc = encodeDoc(cueDoc),
                track_id = trackId,
                analysis_version = expected.analysisVersion.toLong(),
            )
            true
        }

    /** Story 8.2 (OGC FR-7 "clearing removes"): the owner cue removed in one guarded write. */
    fun clearOwnerCueIfUnchanged(trackId: Long, expected: AnalysisResult): Boolean =
        database.transactionWithResult {
            if (!ownerRowUnchanged(trackId, expected)) return@transactionWithResult false
            database.analysisQueries.updateOwnerCueDoc(
                owner_cue_doc = null,
                track_id = trackId,
                analysis_version = expected.analysisVersion.toLong(),
            )
            true
        }

    /** Phrase and its dependent exit become visible in one statement. */
    fun updateStructureDocuments(trackId: Long, phrase: List<Byte>, outro: List<Byte>?) {
        database.analysisQueries.updateStructureDocuments(
            phrase_map_doc = encodeDoc(phrase), outro_anatomy_doc = outro?.let { encodeDoc(it) },
            track_id = trackId, analysis_version = AnalysisResult.CURRENT_VERSION.toLong(),
        )
    }
    /** Only the phrase document changes; an explicit low-confidence marker invalidates old maps. */
    fun updatePhraseMap(trackId: Long, document: List<Byte>) {
        database.analysisQueries.updatePhraseMap(
            phrase_map_doc = encodeDoc(document), track_id = trackId,
            analysis_version = AnalysisResult.CURRENT_VERSION.toLong(),
        )
    }

    /** Additive structure refresh never rewrites BPM/key or any other concurrently updated field. */
    fun updateOutroAnatomy(trackId: Long, document: List<Byte>) {
        database.analysisQueries.updateOutroAnatomy(
            outro_anatomy_doc = encodeDoc(document), track_id = trackId,
            analysis_version = AnalysisResult.CURRENT_VERSION.toLong(),
        )
    }

    fun saveAnalysis(trackId: Long, result: AnalysisResult) {
        // Diagnosis fix 2026-09-15: the verified decode length is MERGED, never nulled by a
        // fast-path save. A tag/sidecar instant resolution re-saves the row with
        // decodedTotalFrames == null (it never decodes); clobbering an existing verified length
        // there would throw away ground truth (and silently re-arm the planner's over-reporting
        // fallback) for no benefit — the verified value stays true until a genuine re-detection
        // writes a fresh one, exactly the Story 1.4 waveform-merge pattern above.
        val existing = database.analysisQueries.selectByTrackId(trackId).executeAsOneOrNull()
        database.analysisQueries.insertOrReplace(
            track_id = trackId,
            bpm = result.bpm?.toDouble(),
            musical_key = result.musicalKey,
            beat_grid_start_frame = result.beatGrid?.startFrame,
            beat_grid_interval_frames = result.beatGrid?.intervalFrames,
            analysis_version = result.analysisVersion.toLong(),
            raw_bpm = result.rawBpm?.toDouble(),
            decoded_total_frames = result.decodedTotalFrames ?: existing?.decoded_total_frames,
            // Story 5-3: merge-preserve in BOTH directions. A detection pass carries a fresh
            // overview (incoming writes it, exactly like decoded_total_frames). A tag/sidecar
            // fast-path save carries none (incoming null → keep the stored overview — never blank
            // it), so the waveform survives re-saves of rows it once enriched. The two
            // merge-preserve columns are identical in shape: a null-carrying save doesn't clobber
            // ground truth, a value-carrying one overwrites it.
            waveform_overview = result.waveformOverview?.let { encodeWaveformOverview(it) } ?: existing?.waveform_overview,
            // Story 6-1: the structure derived docs + fingerprint reuse the same merge-preserve shape
            // as decoded_total_frames/waveform_overview — a null-carrying fast-path save (tag edit,
            // instant re-load) never blanks a stored derived doc or the fingerprint; a value-carrying
            // save (a structure pass) overwrites them.
            beat_grid_doc = result.beatGridDoc?.let { encodeDoc(it) } ?: existing?.beat_grid_doc,
            outro_anatomy_doc = result.outroAnatomyDoc?.let { encodeDoc(it) } ?: existing?.outro_anatomy_doc,
            phrase_map_doc = result.phraseMapDoc?.let { encodeDoc(it) } ?: existing?.phrase_map_doc,
            // Story 6-1 code review: the merge-preserve fallback is normalized too, so a corrupt or
            // oversized STORED fingerprint (hand-edited/tampered) is rewritten to a clean absent
            // (`null`) state on the next save instead of being re-cemented forever verbatim.
            structure_fingerprint = normalizeFingerprint(result.structureFingerprint) ?: normalizeFingerprint(existing?.structure_fingerprint),
            // Story 8.2 (AD-29 Never-Overwritten Rule): the owner-authored columns are
            // merge-preserved like the waveform — NO engine save (detection, tag fast-path, scan
            // verify) ever carries an owner doc, so the incoming value is always null and the
            // stored owner calibration/cue survives every re-save verbatim. Only the guarded
            // owner writes below ever set these columns.
            owner_grid_calibration_doc = result.ownerGridCalibrationDoc?.let { encodeDoc(it) } ?: existing?.owner_grid_calibration_doc,
            owner_cue_doc = result.ownerCueDoc?.let { encodeDoc(it) } ?: existing?.owner_cue_doc,
            // Story 8.4 (AD-29): the engine-derived Suggest document merge-preserves on the same
            // shape — a detection/tag/fast-path save carries none and never blanks the evidence a
            // structure capture already recorded; the guarded capture publishes below overwrite it.
            suggest_candidates_doc = result.suggestCandidatesDoc?.let { encodeDoc(it) } ?: existing?.suggest_candidates_doc,
        )
    }

    fun loadAnalysis(trackId: Long): AnalysisResult? {
        val row = database.analysisQueries.selectByTrackId(trackId).executeAsOneOrNull() ?: return null
        val beatGrid = if (row.beat_grid_start_frame != null && row.beat_grid_interval_frames != null) {
            BeatGrid(startFrame = row.beat_grid_start_frame, intervalFrames = row.beat_grid_interval_frames)
        } else {
            null
        }
        return AnalysisResult(
            analysisVersion = row.analysis_version.toInt(),
            bpm = row.bpm?.toFloat(),
            musicalKey = row.musical_key,
            beatGrid = beatGrid,
            rawBpm = row.raw_bpm?.toFloat(),
            decodedTotalFrames = row.decoded_total_frames,
            waveformOverview = decodeWaveformOverview(row.waveform_overview),
            // Story 6-1: the structure derived docs + fingerprint read back as their structural
            // shape, fail-closed (a hostile/oversized fingerprint reads as absent — see
            // normalizeFingerprint; the docs are opaque passthrough bytes).
            beatGridDoc = decodeDoc(row.beat_grid_doc),
            outroAnatomyDoc = decodeDoc(row.outro_anatomy_doc),
            phraseMapDoc = decodeDoc(row.phrase_map_doc),
            structureFingerprint = normalizeFingerprint(row.structure_fingerprint),
            // Story 8.2 (AD-29): the owner-authored docs read back as their structural shape,
            // fail-closed (a hostile/oversized BLOB reads as absent — uncalibrated; the docs are
            // opaque passthrough bytes exactly like every other doc column).
            ownerGridCalibrationDoc = decodeDoc(row.owner_grid_calibration_doc),
            ownerCueDoc = decodeDoc(row.owner_cue_doc),
            // Story 8.4 (AD-29): the engine-derived Suggest document reads back as its structural
            // shape (fail-closed passthrough bytes, exactly like every other doc column — the 8.4
            // doc type's own `decode` is the editor's gate).
            suggestCandidatesDoc = decodeDoc(row.suggest_candidates_doc),
        )
    }

    /**
     * Story 8.1 (OGC FR-2/FR-13): the track IDs whose committed analysis row carries a waveform
     * overview, a committed grid, AND a verified decoded length — the owner grid/cue editor
     * entries' bulk presence set. The verified length is part of the gate because it is the
     * canvas extent the editor renders against (a row without it would open on an entry whose
     * snapshot then fails closed). Strictly read-only: the editor path never triggers analysis
     * (AD-8) and never writes; a caller wraps this in runCatching and fails closed to an empty
     * set (every entry disabled) rather than enabling on a broken read.
     */
    fun trackIdsWithWaveformAndGrid(): Set<Long> =
        database.analysisQueries.selectTrackIdsWithWaveformAndGrid().executeAsList().toHashSet()

    /**
     * Story 5-3 codec: a fixed-bin [List] of floats as a raw 4-byte-LE float-bits BLOB (the
     * "floats as compact primitives" spirit of AD-12; kotlinx.serialization is overkill for a
     * flat primitive array and this stays pure-JVM-safe via explicit byte math — commonMain has
     * no java.nio). Self-describing via a leading bin count so [decodeWaveformOverview] can
     * bounds-check. Opaque as far as the rest of the core is concerned — the DSP's bin layout is
     * platformAudio/WaveformOverview's concern (Story 5-4 renders whatever comes back).
     */
    private fun encodeWaveformOverview(bins: List<Float>): ByteArray {
        val bytes = ByteArray(4 + bins.size * 4)
        writeIntLE(bytes, 0, bins.size)
        bins.forEachIndexed { index, value -> writeIntLE(bytes, 4 + index * 4, value.toRawBits()) }
        return bytes
    }

    /**
     * Inverse of [encodeWaveformOverview]. Fail-closed: null/truncated/oversized/malformed BLOBs
     * decode to null — the same "no overview" the resolver's lazy-backfill gate escalates on
     * (self-healing: a corrupt column is re-derived on the next load), never a crash on read.
     * The expected length is computed in Long (Story 5-3 code review): `4 + count * 4` in Int wraps
     * for a hostile count >= 2^30 (e.g. count 0x40000000 yields 4, so a bare 4-byte blob would pass
     * the check and then OOM/throw in `List(count)`), so the comparison must not use Int arithmetic.
     */
    private fun decodeWaveformOverview(bytes: ByteArray?): List<Float>? {
        if (bytes == null || bytes.size < 4) return null
        val count = readIntLE(bytes, 0)
        if (count < 0 || bytes.size.toLong() != 4L + count * 4L) return null
        return List(count) { index -> Float.fromBits(readIntLE(bytes, 4 + index * 4)) }
    }

    /**
     * Story 6-1: a derived structure document as raw bytes. The doc's internal layout is the
     * derivation logic's concern (Stories 6.2–6.4) — the repository only stores/returns the opaque
     * bytes, so it never needs to know the doc schema. `List<Byte>` is the round-trip shape (mirrors
     * [decodeWaveformOverview]'s structural-equality rationale); content is bound as-is.
     */
    private fun encodeDoc(doc: List<Byte>): ByteArray = doc.toByteArray()

    /**
     * Inverse of [encodeDoc]. Byte-array → `List<Byte>` for a plausible blob; `null`/oversized
     * stays `null`. Fail-closed like [decodeWaveformOverview]: a hostile/corrupt stored blob larger
     * than [MAX_STRUCTURE_DOC_BYTES] is treated as absent (the derivation lane re-derives it) rather
     * than boxed into a `List<Byte>`. Never throws.
     */
    private fun decodeDoc(bytes: ByteArray?): List<Byte>? =
        bytes?.takeIf { it.size <= MAX_STRUCTURE_DOC_BYTES }?.toList()

    /**
     * Story 6-1 (AD-26): the derivation fingerprint is validated for plausibility before it is
     * trusted — non-null, non-blank, and within [MAX_STRUCTURE_FINGERPRINT_LENGTH]. A hostile or
     * corrupt value (empty, whitespace, or an unbounded string) is normalized to `null` (treated as
     * "never captured") rather than cemented; combined with the merge-preserve bind, a null result
     * keeps any previously stored fingerprint. The
     * [com.ocbpautomixer.core.analysis.StructureSignals.FINGERPRINT] constant is always short, so a
     * real value is never rejected.
     */
    private fun normalizeFingerprint(value: String?): String? =
        value?.takeIf { it.isNotBlank() && it.length <= MAX_STRUCTURE_FINGERPRINT_LENGTH }

    private fun writeIntLE(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = value.toByte()
        bytes[offset + 1] = (value shr 8).toByte()
        bytes[offset + 2] = (value shr 16).toByte()
        bytes[offset + 3] = (value shr 24).toByte()
    }

    private fun readIntLE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}
