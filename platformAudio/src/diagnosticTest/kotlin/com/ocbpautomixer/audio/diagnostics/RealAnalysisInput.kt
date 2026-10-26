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
}
