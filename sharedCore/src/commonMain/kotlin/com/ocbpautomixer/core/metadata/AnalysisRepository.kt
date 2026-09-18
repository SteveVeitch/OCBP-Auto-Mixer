package com.ocbpautomixer.core.metadata

import com.ocbpautomixer.core.analysis.AnalysisResult
import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.metadata.db.AppDatabase

/**
 * Plain-SQL sidecar repository for [AnalysisResult] (AD-9/AD-11). Pure Kotlin,
 * zero platform code - mirrors [LibraryRepository]'s shape. Lives in `metadata/`
 * per AD-18's Structural Seed ("metadata/ - SQLDelight schema, sidecar cache"),
 * distinct from `analysis/`'s orchestration-only role (moved here in code
 * review, 2026-08-15 - originally landed in `analysis/` alongside the
 * `Analyzer`/`DetectionPort` orchestration types it was built next to).
 */
class AnalysisRepository(private val database: AppDatabase) {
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
        )
    }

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
