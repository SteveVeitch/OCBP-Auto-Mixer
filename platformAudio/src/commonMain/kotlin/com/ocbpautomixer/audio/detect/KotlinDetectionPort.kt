package com.ocbpautomixer.audio.detect

import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.analysis.BpmGridPhase
import com.ocbpautomixer.core.analysis.DetectionPort
import com.ocbpautomixer.core.analysis.StructureCapture

/**
 * Concrete [DetectionPort] implementation (Story 2.2 build spike). Pure Kotlin
 * in `platformAudio`'s `commonMain` - KMP-viable by construction on both
 * Android ART and the desktop JVM since no platform API is used (see the
 * story's Dev Notes for why this replaces a native SoundTouch/key-detection
 * library integration for MVP).
 */
class KotlinDetectionPort : DetectionPort {
    // Story 2.23: forwards the caller-supplied search band (no defaults on the override - Kotlin
    // forbids redeclaring them; BpmDetector supplies its own defaults).
    override fun detectBpm(samples: FloatArray, sampleRate: Int, minBpm: Double, maxBpm: Double): Float =
        BpmDetector.detectBpm(samples, sampleRate, minBpm, maxBpm)

    // Story 3.10 F1: THE single detector lane now also measures the on-beat grid phase; Analyzer
    // consumes THIS method (never detectBpm again), so the measured startFrame reaches
    // computeBeatGrid exactly once — no second, ad-hoc detection pipeline.
    override fun detectBpmWithGridPhase(samples: FloatArray, sampleRate: Int, minBpm: Double, maxBpm: Double): BpmGridPhase =
        BpmDetector.detectBpmAndGridPhase(samples, sampleRate, minBpm, maxBpm)

    override fun detectKey(samples: FloatArray, sampleRate: Int): String? =
        KeyDetector.detectKey(samples, sampleRate)

    // Story 2.11 (Prep B): delegates to BeatGrid.fromBpm — THE single AD-10 derivation, shared with
    // TrackAnalysisResolver's tag fast-path so detection- and tag-sourced grids are byte-identical
    // for the same BPM. The guard + rounding live in exactly one place now.
    override fun computeBeatGrid(bpm: Float, sampleRate: Int, startFrame: Long): BeatGrid =
        BeatGrid.fromBpm(bpm, sampleRate, startFrame)

    // Story 5-3: the concrete overview kernel — the same pure-Kotlin DSP on both targets.
    override fun computeWaveformOverview(samples: FloatArray, sampleRate: Int): FloatArray =
        WaveformOverview.compute(samples, sampleRate)

    // Story 6-1: the concrete structure-capture kernel — same pure-Kotlin spectral-flux machinery
    // as BpmDetector (no new dependency, license-clean; the pinned build-spike approach), so the
    // lane emits raw signals on both targets by construction (AD-18/AD-27).
    override fun openStructureCapture(sampleRate: Int): StructureCapture? =
        StructureDetector.open(sampleRate)
}
