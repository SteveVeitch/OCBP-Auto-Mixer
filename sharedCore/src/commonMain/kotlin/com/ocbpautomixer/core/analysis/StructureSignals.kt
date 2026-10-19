package com.ocbpautomixer.core.analysis

/**
 * Story 6-1 (AD-26/AD-27) — THE raw-signal contract for the structure-analysis lane: the
 * first of AD-26's two schemas (port = raw signals, sidecar = core-derived outputs; see
 * [com.ocbpautomixer.core.metadata.AnalysisRepository] for the derived side).
 *
 * A [DetectionPort] produces these signals; sharedCore's pure derivation logic (Stories
 * 6.2–6.4) turns them into derived documents. This type therefore carries **raw signals
 * only** — never derived labels: no Intro/Up/Down/Drop/Outro, no Mix-Out Point, no
 * confidence/grid markers. A detector that pre-baked labels would violate AD-27.
 *
 * Frame positions ([beatPositions], [downbeatCandidates]) are absolute source-file frames
 * at the 48 kHz output anchor ([sampleRate] frames/second) — the same frame space the beat
 * grid and the rest of the analysis lane use, so downstream derivation needs no unit
 * conversion beyond the one AD-28 prescribes.
 *
 * @property sampleRate the anchor rate the frame positions are expressed in (48 000 in the
 *   shipped lane).
 * @property envelopeRateHz the frame rate of [energyEnvelope]'s cells (e.g. ~100 Hz for a
 *   10 ms analysis frame). Zero for an empty/degenerate capture.
 * @property energyEnvelope the coarse per-cell novelty/energy envelope (spectral flux), the
 *   raw signal Story 6.2–6.4 threshold and segment against. Held as a [List] (not a
 *   `FloatArray`) so two captured signals compare structurally — the same reasoning Story
 *   5-3 recorded for [AnalysisResult.waveformOverview].
 * @property beatPositions every detected onset/beat position, in source frames.
 * @property downbeatCandidates the subset of [beatPositions] strong enough to be a Downbeat
 *   / bar-line anchor candidate — a coarse raw signal Story 6.2 resolves into a true
 *   Downbeat; deliberately not a decided downbeat.
 */
data class StructureSignals(
    val sampleRate: Int,
    val envelopeRateHz: Int,
    val energyEnvelope: List<Float>,
    val beatPositions: List<Long>,
    val downbeatCandidates: List<Long>,
) {
    companion object {
        /**
         * Story 6-1 (AD-26) — the derivation fingerprint: a single constant identifying the
         * derivation algorithm/version + input lane (`"structure/spectral-flux-v1"`). Persisted
         * on the sidecar row's `structure_fingerprint` so a present fingerprint with absent
         * derived docs means "captured but not yet derived (or derived by a superseded
         * algorithm → stale)", while an absent fingerprint means "never captured" — AD-26's
         * staleness-vs-absence distinction. Stories 6.2–6.4 stamp docs under this value; it is
         * computed in exactly one place (this constant) to keep the single-lane discipline.
         */
        const val FINGERPRINT = "structure/spectral-flux-v1"

        /**
         * The fail-closed empty capture: what [StructureCapture.finish] returns for a degenerate
         * input (empty/short/all-non-finite) — non-null so callers can distinguish "captured but
         * produced nothing" from "this port produced no capture at all" (a null
         * [DetectionPort.openStructureCapture] result). [sampleRate] is 0 because there was no
         * meaningful anchor.
         */
        val EMPTY: StructureSignals = StructureSignals(
            sampleRate = 0,
            envelopeRateHz = 0,
            energyEnvelope = emptyList(),
            beatPositions = emptyList(),
            downbeatCandidates = emptyList(),
        )
    }
}

/**
 * Story 6-1 (AD-26/AD-27) — a streaming whole-track capture session, the shape
 * [DetectionPort.openStructureCapture] hands back. Whole-track capture cannot hold the whole
 * decoded PCM resident (~115 MB for a 6-min track at 48 kHz stereo — see the story's memory
 * bound), so the caller feeds successive decoded chunks in and only the bounded
 * [StructureSignals] accumulate (the ~100 Hz envelope is ~144 KB per 6 min).
 *
 * Contract (the same fail-closed discipline as the sibling `detect/` kernels):
 * - [accept] never throws; non-finite samples are ignored (treated as silence).
 * - [finish] never throws and always returns a non-null [StructureSignals]; a degenerate input
 *   yields [StructureSignals.EMPTY] rather than null or an exception.
 * - Both methods are safe to call from the analysis lane only; the returned signals are a
 *   control-thread read and never enter the audio-facing snapshot (AD-14).
 */
interface StructureCapture {
    /**
     * Feeds the next decoded mono chunk. Only the first [frames] samples of [chunk] are read.
     * Implementations are forward-only and bounded: no allocation proportional to the stream
     * length beyond the retained envelope itself.
     */
    fun accept(chunk: FloatArray, frames: Int)

    /** Closes the capture and returns the accumulated raw signals (never null; never throws). */
    fun finish(): StructureSignals
}
