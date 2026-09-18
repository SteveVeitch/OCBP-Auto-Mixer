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
     * into [DetectionPort.detectBpmWithGridPhase] — defaulted to 60-200 so every existing 2-arg
     * caller keeps today's behavior. Detection runs ONCE through the phase-carrying lane (Story
     * 3.10 F1); the measured [BpmGridPhase.startFrame] flows into [DetectionPort.computeBeatGrid]
     * so the persisted grid carries the real on-beat anchor, never a sample-head metronome.
     */
    fun analyze(samples: FloatArray, sampleRate: Int, minBpm: Double = 60.0, maxBpm: Double = 200.0): AnalysisResult {
        val gridDetection = detectionPort.detectBpmWithGridPhase(samples, sampleRate, minBpm, maxBpm).takeIf { it.bpm > 0f }
        val bpm = gridDetection?.bpm
        val key = detectionPort.detectKey(samples, sampleRate)
        val beatGrid = gridDetection?.let { detectionPort.computeBeatGrid(it.bpm, sampleRate, it.startFrame) }
        // Story 5-3: the waveform overview is derived from THE SAME decoded buffer the single
        // detection lane just consumed — no second decode (AD-9). Defaulted port == null overview;
        // optimizer-friendly storage (platformAudio's DSP returns FloatArray; the result surfaces
        // it as a List for structural equality with re-loaded sidecar rows).
        val waveformOverview = detectionPort.computeWaveformOverview(samples, sampleRate)?.toList()
        return AnalysisResult(
            analysisVersion = AnalysisResult.CURRENT_VERSION,
            bpm = bpm,
            musicalKey = key,
            beatGrid = beatGrid,
            waveformOverview = waveformOverview,
        )
    }
}
