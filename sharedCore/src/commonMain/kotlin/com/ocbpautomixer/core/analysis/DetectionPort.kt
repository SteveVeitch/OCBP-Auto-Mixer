package com.ocbpautomixer.core.analysis

/**
 * A detected BPM plus the measured phase of its beat grid, in [sampleRate]'s frame space
 * (Story 3.10 F1): [startFrame] is the on-beat grid anchor that `computeBeatGrid`/`BeatGrid`
 * persistence carries. A `bpm <= 0f` means no reliable estimate (startFrame is then 0).
 */
data class BpmGridPhase(val bpm: Float, val startFrame: Long)

/**
 * Pure port (AD-18 dependency-inversion pattern, established Story 2.1 for
 * `AudioEnginePort`): sharedCore defines the shape, `platformAudio`'s `detect/`
 * package implements the concrete detection kernels. No platform types appear
 * in this signature.
 */
interface DetectionPort {
    /**
     * Estimated BPM, or a non-positive value if no reliable estimate could be made.
     *
     * [minBpm]/[maxBpm] bound the search band (Story 2.23) — defaulting to the original 60-200
     * DJ range so callers that don't pass a band keep today's behavior. Implementations must
     * constrain the returned BPM to `[minBpm, maxBpm]` (the lag search window itself is bounded,
     * not merely post-filtered).
     */
    fun detectBpm(samples: FloatArray, sampleRate: Int, minBpm: Double = 60.0, maxBpm: Double = 200.0): Float

    /**
     * Story 3.10 F1 (FR-1.4/AD-9 groundwork): as [detectBpm], plus the measured on-beat grid phase.
     * DEFAULT = BPM via [detectBpm] with an unmeasured phase (startFrame 0) — implementations and
     * test fakes that do not override it keep today's exact behavior; the phase measurement is an
     * OPT-IN refinement (only the concrete detector implements it for MVP).
     */
    fun detectBpmWithGridPhase(
        samples: FloatArray,
        sampleRate: Int,
        minBpm: Double = 60.0,
        maxBpm: Double = 200.0,
    ): BpmGridPhase = BpmGridPhase(bpm = detectBpm(samples, sampleRate, minBpm, maxBpm), startFrame = 0L)

    /** Camelot-notation musical key (e.g. `"8A"`), or null if no reliable estimate could be made. */
    fun detectKey(samples: FloatArray, sampleRate: Int): String?

    /** The BPM-downsampled beat grid (AD-10 degradation path) for an already-detected [bpm]. */
    fun computeBeatGrid(bpm: Float, sampleRate: Int, startFrame: Long = 0L): BeatGrid

    /**
     * Story 5-3 (AD-9's waveform-overview item): a compact fixed-bin amplitude-peaks overview of
     * the DECODED [samples] the detection lane already holds — never a separate decode pass.
     * `null` = this implementor produces no overview; the default keeps every pre-existing
     * implementation/test fake compiling unchanged (the same opt-in pattern as
     * [detectBpmWithGridPhase]). An EMPTY array (not null) means the overview was computed but
     * the input was degenerate (empty/undersized) — see [Analyzer] and the sidecar's
     * merge-preserve semantics in [com.ocbpautomixer.core.metadata.AnalysisRepository].
     */
    fun computeWaveformOverview(samples: FloatArray, sampleRate: Int): FloatArray? = null

    /**
     * Story 6-1 (AD-26/AD-27) — the structure lane's raw-signal entry point: opens a streaming
     * whole-track capture ([StructureCapture]) that emits [StructureSignals] (beat positions,
     * Downbeat/anchor candidates, a coarse energy/novelty envelope) as decoded chunks are fed in.
     *
     * DEFAULT = `null` ("this implementor produces no structure signals"), matching the opt-in
     * pattern of [detectBpmWithGridPhase]/[computeWaveformOverview] so every pre-existing
     * implementation and test fake compiles unchanged and produces no capture — the whole-track
     * capture then simply never runs for that port (only `KotlinDetectionPort` overrides this).
     *
     * Returns `null` when unsupported. No platform types appear in the signature (AD-18). The
     * capture is bounded and fail-closed: a degenerate stream yields
     * [StructureSignals.EMPTY] from [StructureCapture.finish], never a throw (see
     * [StructureCapture]'s contract).
     */
    fun openStructureCapture(sampleRate: Int): StructureCapture? = null
}
