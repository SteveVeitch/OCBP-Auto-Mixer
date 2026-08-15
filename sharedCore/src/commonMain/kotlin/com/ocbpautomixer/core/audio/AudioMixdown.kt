package com.ocbpautomixer.core.audio

/**
 * Pure downmix helper (Story 2.4): [com.ocbpautomixer.core.analysis.Analyzer]/`DetectionPort`
 * (Story 2.2) operate on mono float samples indexed by time — [KeyDetector]'s FFT bin-to-frequency
 * mapping (`bin * sampleRate / fftSize`) and [BpmDetector]'s frame-wise RMS envelope both assume
 * one amplitude value per sample tick, not interleaved stereo pairs. `Deck`/`DecodePort`
 * (Story 2.3) only ever produce interleaved stereo, so the analysis-sampling path
 * ([com.ocbpautomixer.core.analysis.TrackAnalysisResolver]) must downmix before calling
 * `Analyzer.analyze`. Deliberately trivial (average of both channels) rather than a full
 * platformAudio dependency — sharedCore must never depend on platformAudio (AD-18), and this is a
 * two-line pure-Kotlin operation with no platform API involved.
 */
fun stereoToMono(stereo: FloatArray, frames: Int): FloatArray {
    // Review, code review 2026-08-15: currently unreachable in production (every TrackDecoder
    // caps decodeNextChunk's returned frame count to its own output buffer's capacity), but a
    // defensive bounds check costs nothing and matches this project's established discipline for
    // newly-introduced pure utility functions (e.g. AudioResampler's Story 2.3 review guards).
    require(frames >= 0 && frames * 2 <= stereo.size) {
        "frames=$frames exceeds stereo buffer capacity (${stereo.size} samples)"
    }
    val mono = FloatArray(frames)
    for (i in 0 until frames) {
        mono[i] = (stereo[i * 2] + stereo[i * 2 + 1]) * 0.5f
    }
    return mono
}
