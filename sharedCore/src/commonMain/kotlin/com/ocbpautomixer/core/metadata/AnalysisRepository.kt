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
        val existingDecodedTotalFrames = database.analysisQueries.selectByTrackId(trackId)
            .executeAsOneOrNull()?.decoded_total_frames
        database.analysisQueries.insertOrReplace(
            track_id = trackId,
            bpm = result.bpm?.toDouble(),
            musical_key = result.musicalKey,
            beat_grid_start_frame = result.beatGrid?.startFrame,
            beat_grid_interval_frames = result.beatGrid?.intervalFrames,
            analysis_version = result.analysisVersion.toLong(),
            raw_bpm = result.rawBpm?.toDouble(),
            decoded_total_frames = result.decodedTotalFrames ?: existingDecodedTotalFrames,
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
        )
    }
}
