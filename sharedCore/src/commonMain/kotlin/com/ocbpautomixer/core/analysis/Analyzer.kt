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
    /**
     * [minBpm]/[maxBpm] bound the detection search band (Story 2.23, AC-3), forwarded unchanged
     * into [DetectionPort.detectBpm] — defaulted to 60-200 so every existing 2-arg caller keeps
     * today's behavior.
     */
    fun analyze(samples: FloatArray, sampleRate: Int, minBpm: Double = 60.0, maxBpm: Double = 200.0): AnalysisResult {
        val bpm = detectionPort.detectBpm(samples, sampleRate, minBpm, maxBpm).takeIf { it > 0f }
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
