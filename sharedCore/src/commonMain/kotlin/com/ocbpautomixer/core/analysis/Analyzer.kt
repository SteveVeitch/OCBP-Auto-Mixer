package com.ocbpautomixer.core.analysis

/**
 * Orchestration-only per AD-18 ("analysis/ - orchestration only: worker
 * lifecycle, sidecar versioning, results merge"). Runs the injected
 * [DetectionPort] against decoded audio and produces a versioned
 * [AnalysisResult].
 *
 * Epic 3's picker/scheduler consumes [AnalysisResult] through this class
 * only - it must never open its own decode-ahead ring or sidecar writer
 * (AD-8/AD-9).
 */
class Analyzer(private val detectionPort: DetectionPort) {
    fun analyze(samples: FloatArray, sampleRate: Int): AnalysisResult {
        val bpm = detectionPort.detectBpm(samples, sampleRate).takeIf { it > 0f }
        val key = detectionPort.detectKey(samples, sampleRate)
        val beatGrid = bpm?.let { detectionPort.computeBeatGrid(it, sampleRate) }
        return AnalysisResult(
            analysisVersion = AnalysisResult.CURRENT_VERSION,
            bpm = bpm,
            musicalKey = key,
            beatGrid = beatGrid,
        )
    }
}
