package com.ocbpautomixer.core.metadata

import com.ocbpautomixer.core.analysis.AnalysisResult
import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.analysis.BeatGridDoc
import com.ocbpautomixer.core.analysis.OwnerCueDoc
import com.ocbpautomixer.core.analysis.OwnerGridCalibrationDoc
import com.ocbpautomixer.core.analysis.OwnerGridCalibrationRequest
import com.ocbpautomixer.core.analysis.PhraseMapDoc
import com.ocbpautomixer.core.analysis.effectiveGridOf
import com.ocbpautomixer.core.analysis.ownerGridOf

/**
 * Story 8.2 outcome of an owner-document write. [Saved] and [Rejected] are terminal; a
 * `Discarded` caller may simply retry (the 7.3 discard-on-drift semantics).
 */
sealed interface OwnerDocumentOutcome {
    /** The guarded write committed (or was an idempotent no-op the guard accepted). */
    data object Saved : OwnerDocumentOutcome

    /** The request cannot be honored against this row — deterministic, nothing written. */
    data class Rejected(val reason: Reason) : OwnerDocumentOutcome {
        enum class Reason {
            /** No analysis row / no decodable committed grid / no owner calibration — the Effective Grid does not exist. */
            NO_EFFECTIVE_GRID,

            /** The calibration's interval is malformed or outside the AD-29 ±2% micro-stretch bound. */
            INTERVAL_BOUND,

            /** The cue's exact raw frame sits before the Effective Grid's anchor (lattice-locked). */
            PRE_ANCHOR,

            /** A structurally impossible request (e.g. a negative anchor frame) — fail closed. */
            MALFORMED_REQUEST,
        }
    }

    /** The row changed under the guarded write (concurrent engine save) — nothing was written. */
    data object Discarded : OwnerDocumentOutcome
}

/**
 * Story 8.2 — the owner-document ORCHESTRATION over [AnalysisRepository]'s guarded owner
 * writes: validate the request against the row's current Effective Grid (the AD-29 ±2%
 * micro-stretch bound in exact Long math, the AD-30 lattice lock), compute the geometric
 * consequences (phrase re-base + cue re-snap), stamp provenance, and land everything in ONE
 * atomic expected-row-guarded write (the 7.3 template).
 *
 * Lives in `jvmAndAndroidMain` (per the [TrackAnalysisResolver] placement rationale): its
 * consumers are `MixerController`'s owner entry points on the control thread, and the injectable
 * wall-clock stamp keeps the class free of any platform API while following the same
 * placement discipline as the rest of the metadata orchestration.
 *
 * Never-Overwritten Rule (AD-29): every write here either sets the owner columns (this class's
 * own guarded writes) or preserves them (the repository's merge-preserve detection saves and the
 * never-set promotion/refresh writes). A calibration save writes the owner doc + the re-based
 * phrase doc + the re-snapped cue doc together or writes nothing; latest calibration wins; a
 * cue's stored exact frame never silently moves.
 */
class OwnerDocumentWriter(
    private val analysisRepository: AnalysisRepository,
    /** Injectable so tests can pin provenance timestamps; production keeps wall-clock. */
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    /**
     * Story 8.2 (OGC FR-3/4/5, AD-29): save an owner grid calibration. The interval bound is
     * evaluated against the THEN-Effective Grid's interval ("current bar interval" — the grid
     * the owner is actually calibrating from); anything outside ±2% is rejected with nothing
     * written. The phrase map is re-based onto the resulting Effective Grid (boundaries =
     * owner anchor + block·4·bar, labels/barCounts retained, [PhraseMapDoc.ownerRebasedMarker]
     * set) and an existing cue is re-snapped (exact frame intact) — all in the same atomic
     * guarded write; the committed grid document is untouched.
     */
    fun saveGridCalibration(trackId: Long, request: OwnerGridCalibrationRequest): OwnerDocumentOutcome {
        val row = runCatching { analysisRepository.loadAnalysis(trackId) }.getOrNull()
            ?: return OwnerDocumentOutcome.Rejected(OwnerDocumentOutcome.Rejected.Reason.NO_EFFECTIVE_GRID)
        val currentEffective = effectiveGridOf(row)
            ?: return OwnerDocumentOutcome.Rejected(OwnerDocumentOutcome.Rejected.Reason.NO_EFFECTIVE_GRID)
        // A degenerate grid (interval <= 0, e.g. fromBpm's BPM-less sentinel) is NO usable grid —
        // fail closed here, never as a misleading INTERVAL_BOUND from the micro-stretch bound below.
        if (currentEffective.intervalFrames <= 0L) {
            return OwnerDocumentOutcome.Rejected(OwnerDocumentOutcome.Rejected.Reason.NO_EFFECTIVE_GRID)
        }
        if (request.anchorFrame < 0L) {
            return OwnerDocumentOutcome.Rejected(OwnerDocumentOutcome.Rejected.Reason.MALFORMED_REQUEST)
        }
        if (!withinMicroStretchBound(request.intervalFrames, currentEffective.intervalFrames)) {
            return OwnerDocumentOutcome.Rejected(OwnerDocumentOutcome.Rejected.Reason.INTERVAL_BOUND)
        }
        val newEffective = BeatGrid(startFrame = request.anchorFrame, intervalFrames = request.intervalFrames)
        val calibration = OwnerGridCalibrationDoc(
            anchorFrame = request.anchorFrame,
            intervalFrames = request.intervalFrames,
            primitivesApplied = request.primitivesApplied,
            // Best-effort provenance: the committed grid doc's derivation fingerprint at edit
            // time (null when the committed doc is stale/unreadable — provenance, never trust).
            priorGridFingerprint = BeatGridDoc.decode(row.beatGridDoc)?.derivationFingerprint,
            timestampMs = clockMs(),
        )
        val phraseBytes = rebasedPhraseBytes(row, newEffective)
        val cueBytes = reSnappedCueBytes(row, newEffective)
        val committed = runCatching {
            analysisRepository.saveOwnerGridCalibrationIfUnchanged(trackId, row, OwnerGridCalibrationDoc.encode(calibration), phraseBytes, cueBytes)
        }.getOrDefault(false)
        return if (committed) OwnerDocumentOutcome.Saved else OwnerDocumentOutcome.Discarded
    }

    /**
     * Story 8.2 (OGC FR-11): clear the owner grid calibration — the phrase map is re-based back
     * onto the COMMITTED grid and an existing cue is re-snapped against it, in the same guarded
     * write that removes the owner document. Idempotent: a row without an owner calibration
     * already holds the requested end state, so nothing is written and nothing is spuriously
     * re-marked. A missing analysis row is deterministic `NO_EFFECTIVE_GRID` (same semantics as
     * the save paths), never the retry-inviting `Discarded`.
     */
    fun clearGridCalibration(trackId: Long): OwnerDocumentOutcome {
        val row = runCatching { analysisRepository.loadAnalysis(trackId) }.getOrNull()
            ?: return OwnerDocumentOutcome.Rejected(OwnerDocumentOutcome.Rejected.Reason.NO_EFFECTIVE_GRID)
        if (ownerGridOf(row) == null) return OwnerDocumentOutcome.Saved
        // The re-base target is the committed grid — the Effective Grid the row falls back to
        // once the calibration is gone. Without one there is nothing to re-base into.
        val committedGrid = row.beatGrid
            ?: return OwnerDocumentOutcome.Rejected(OwnerDocumentOutcome.Rejected.Reason.NO_EFFECTIVE_GRID)
        val phraseBytes = rebasedPhraseBytes(row, committedGrid)
        val cueBytes = reSnappedCueBytes(row, committedGrid)
        val committed = runCatching {
            analysisRepository.clearOwnerGridCalibrationIfUnchanged(trackId, row, phraseBytes, cueBytes)
        }.getOrDefault(false)
        return if (committed) OwnerDocumentOutcome.Saved else OwnerDocumentOutcome.Discarded
    }

    /**
     * Story 8.2 (AD-30/OGC FR-7): save the owner cue — the exact raw frame is latticed to the
     * CONTAINING bar line of the current Effective Grid (bar-lane class) and the phrase reading
     * is recorded. A raw frame before the grid's anchor is rejected (lattice-locked; 8.5 owns
     * the microcopy); nothing is written. One cue per track — re-setting replaces.
     */
    fun saveCue(trackId: Long, exactFrame: Long): OwnerDocumentOutcome {
        val row = runCatching { analysisRepository.loadAnalysis(trackId) }.getOrNull()
            ?: return OwnerDocumentOutcome.Rejected(OwnerDocumentOutcome.Rejected.Reason.NO_EFFECTIVE_GRID)
        val effective = effectiveGridOf(row)
            ?: return OwnerDocumentOutcome.Rejected(OwnerDocumentOutcome.Rejected.Reason.NO_EFFECTIVE_GRID)
        // A degenerate grid (interval <= 0) admits no bar lattice — a cue's snapped reading could
        // never exist on it, so fail closed with nothing written.
        if (effective.intervalFrames <= 0L) {
            return OwnerDocumentOutcome.Rejected(OwnerDocumentOutcome.Rejected.Reason.NO_EFFECTIVE_GRID)
        }
        if (exactFrame < effective.startFrame) {
            return OwnerDocumentOutcome.Rejected(OwnerDocumentOutcome.Rejected.Reason.PRE_ANCHOR)
        }
        // The phrase reading comes from the row's CURRENT phrase document, decoded WITHOUT the
        // grid compatibility gate: the reading is a pure block-chain walk (barCounts only), and
        // on an owner-calibrated row the stored document is the owner-re-based doc whose blocks
        // are exactly the blocks this reading reports.
        val phraseMap = PhraseMapDoc.decode(row.phraseMapDoc)
        val cue = OwnerCueDoc.snapped(exactFrame, effective, phraseMap)
        val committed = runCatching {
            analysisRepository.saveOwnerCueIfUnchanged(trackId, row, OwnerCueDoc.encode(cue))
        }.getOrDefault(false)
        return if (committed) OwnerDocumentOutcome.Saved else OwnerDocumentOutcome.Discarded
    }

    /**
     * Story 8.2 (OGC FR-7 "clearing removes"): remove the owner cue in one guarded write.
     * Idempotent: a row without a decodable cue already holds the requested end state, so
     * nothing is written (never a guarded NULL-over-NULL write). A missing analysis row is
     * deterministic `NO_EFFECTIVE_GRID` (same semantics as the save paths), never `Discarded`.
     */
    fun clearCue(trackId: Long): OwnerDocumentOutcome {
        val row = runCatching { analysisRepository.loadAnalysis(trackId) }.getOrNull()
            ?: return OwnerDocumentOutcome.Rejected(OwnerDocumentOutcome.Rejected.Reason.NO_EFFECTIVE_GRID)
        if (OwnerCueDoc.decode(row.ownerCueDoc) == null) return OwnerDocumentOutcome.Saved
        val committed = runCatching {
            analysisRepository.clearOwnerCueIfUnchanged(trackId, row)
        }.getOrDefault(false)
        return if (committed) OwnerDocumentOutcome.Saved else OwnerDocumentOutcome.Discarded
    }

    /**
     * The phrase-map payload for a grid change: the stored document re-based onto [grid] (an
     * OWNER-action re-base — the marker IS stamped, per AD-29's provenance semantics). Fail
     * closed to preservation: an invariant-invalid stored doc keeps its bytes verbatim (a write
     * never blanks a stored doc), an EMPTY (low-confidence) doc is a passthrough.
     */
    private fun rebasedPhraseBytes(row: AnalysisResult, grid: BeatGrid): List<Byte>? {
        val stored = row.phraseMapDoc ?: return null
        return PhraseMapDoc.decode(stored)?.rebasedTo(grid)?.let { PhraseMapDoc.encode(it) } ?: stored
    }

    /**
     * The cue payload for a grid change: the stored cue's EXACT frame re-snapped against [grid]
     * (the reading recomputed; the frame never moved). A corrupt stored cue decodes fail-closed
     * to absent — the re-snap then writes nothing (the column was already effectively absent),
     * matching the repository's fail-closed read contract. A row without a cue stays cueless.
     */
    private fun reSnappedCueBytes(row: AnalysisResult, grid: BeatGrid): List<Byte>? {
        val stored = row.ownerCueDoc ?: return null
        val cue = OwnerCueDoc.decode(stored) ?: return null
        val phraseMap = PhraseMapDoc.decode(row.phraseMapDoc)
        return OwnerCueDoc.encode(OwnerCueDoc.snapped(cue.exactFrame, grid, phraseMap))
    }
}

/**
 * The ±2% micro-stretch bound in EXACT integer math (AD-29): `|new − current| ≤ current/50`
 * ⟺ `50·|new − current| ≤ current` — never a float, never an Int wrap. The overflow guard
 * keeps `50·Δ` from wrapping on a hostile interval (a Δ above `Long.MAX/50` is already
 * outside any 2% window of a non-negative current, so failing closed is exact).
 *
 * Review 2026-11-11 (o): PUBLIC top-level in the metadata package (was [OwnerDocumentWriter]'s
 * private member) — the writer's save validation and the editor's preview both call THIS one
 * function, so the preview and the storage write can never diverge (the frozen Always rule).
 */
fun withinMicroStretchBound(newInterval: Long, currentInterval: Long): Boolean {
    if (currentInterval <= 0L || newInterval <= 0L) return false
    val delta = if (newInterval >= currentInterval) newInterval - currentInterval else currentInterval - newInterval
    return delta <= Long.MAX_VALUE / 50L && delta * 50L <= currentInterval
}
