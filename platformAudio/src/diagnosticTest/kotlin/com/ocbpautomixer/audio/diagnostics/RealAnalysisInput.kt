package com.ocbpautomixer.audio.diagnostics

import com.ocbpautomixer.core.analysis.AnalysisResult
import com.ocbpautomixer.core.analysis.BeatGrid
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlinx.serialization.json.*

object RealAnalysisInput {
    fun read(file: File): AnalysisResult {
        val row = Json.parseToJsonElement(file.readText()).jsonObject
        fun blob(key: String): ByteArray? = row[key]?.jsonPrimitive?.contentOrNull?.let { Base64.getDecoder().decode(it) }
        fun long(key: String) = row[key]?.jsonPrimitive?.longOrNull
        val waveform = blob("waveform_overview")?.let { bytes ->
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            List(b.int) { b.float }
        }
        return AnalysisResult(analysisVersion = row.getValue("analysis_version").jsonPrimitive.int,
            bpm = row["bpm"]?.jsonPrimitive?.floatOrNull,
            musicalKey = row["musical_key"]?.jsonPrimitive?.contentOrNull,
            beatGrid = BeatGrid(long("beat_grid_start_frame")!!, long("beat_grid_interval_frames")!!),
            decodedTotalFrames = long("decoded_total_frames"), waveformOverview = waveform,
            structureFingerprint = row["structure_fingerprint"]?.jsonPrimitive?.contentOrNull,
            beatGridDoc = blob("beat_grid_doc")?.toList(),
            phraseMapDoc = blob("phrase_map_doc")?.toList(), outroAnatomyDoc = blob("outro_anatomy_doc")?.toList())
    }

    /** CAP-1 audit (2026-11-08, spec-epic7-live-session-followups): a preserved live-DB analysis
     * row plus its track identity — the old side of the downbeat audit probe. Lenient: a
     * grid-less row round-trips as `beatGrid = null` (the probe notes it) instead of failing, so
     * the audit pass never fails on a malformed or legacy export. */
    data class AuditRow(val trackId: Long, val uri: String, val title: String, val row: AnalysisResult)

    fun readAudit(file: File): AuditRow {
        val row = Json.parseToJsonElement(file.readText()).jsonObject
        fun blob(key: String): ByteArray? = row[key]?.jsonPrimitive?.contentOrNull?.let { Base64.getDecoder().decode(it) }
        fun long(key: String) = row[key]?.jsonPrimitive?.longOrNull
        val waveform = blob("waveform_overview")?.let { bytes ->
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            List(b.int) { b.float }
        }
        val startFrame = long("beat_grid_start_frame")
        val intervalFrames = long("beat_grid_interval_frames")
        return AuditRow(
            trackId = long("track_id") ?: 0L,
            uri = row["track_uri"]?.jsonPrimitive?.contentOrNull ?: "",
            title = row["track_title"]?.jsonPrimitive?.contentOrNull ?: "",
            row = AnalysisResult(
                analysisVersion = row.getValue("analysis_version").jsonPrimitive.int,
                bpm = row["bpm"]?.jsonPrimitive?.floatOrNull,
                musicalKey = row["musical_key"]?.jsonPrimitive?.contentOrNull,
                beatGrid = if (startFrame != null && intervalFrames != null) BeatGrid(startFrame, intervalFrames) else null,
                rawBpm = row["raw_bpm"]?.jsonPrimitive?.floatOrNull,
                decodedTotalFrames = long("decoded_total_frames"),
                waveformOverview = waveform,
                structureFingerprint = row["structure_fingerprint"]?.jsonPrimitive?.contentOrNull,
                beatGridDoc = blob("beat_grid_doc")?.toList(),
                phraseMapDoc = blob("phrase_map_doc")?.toList(),
                outroAnatomyDoc = blob("outro_anatomy_doc")?.toList(),
            ),
        )
    }
}
