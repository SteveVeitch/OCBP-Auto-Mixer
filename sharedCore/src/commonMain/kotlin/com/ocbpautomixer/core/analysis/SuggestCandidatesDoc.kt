package com.ocbpautomixer.core.analysis

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * Story 8.4 (OGC FR-6, AD-29) — one persisted Suggest candidate: a position the groove scan already
 * measured, recorded so the owner grid/cue editor can offer it without re-running any analysis.
 *
 * Coordinates are **source-file frames at the 48 kHz anchor** (the same space as [BeatGrid] and every
 * other sidecar document) — never pre-scaled by tempo (AD-28).
 *
 * @property barLineFrame the candidate bar's downbeat line, rounded from the scan's own
 *   [GrooveCandidateBarDiag.barLineFrame]. `>= 0`.
 * @property candidateIndex the scan's 1-based candidate bar number k (`1..GROOVE_SCAN_BARS`) — the
 *   same identity the trace and the audit probe use.
 * @property relativeMass the bar's within-bar envelope mass relative to the scan's peak
 *   (`withinMass / scanPeakMass`), bounded `0f..1f`. The editor renders it as the chip's `m%`.
 */
@Serializable
data class SuggestCandidate(
    val barLineFrame: Long,
    val candidateIndex: Int,
    val relativeMass: Float,
)

/**
 * Story 8.4 (OGC FR-6, AD-29) — the **already-computed** groove-scan candidate document: the
 * mass-gated candidate bars of [GrooveScanTrace] plus the track's steady-start (bar-0) line, stamped
 * with the current derivation fingerprint.
 *
 * The doc is an ADDITIVE, presence-gated record on the versioned `analysis` row's
 * `suggest_candidates_doc` BLOB ([AnalysisResult.suggestCandidatesDoc]);
 * [AnalysisResult.CURRENT_VERSION] is NOT bumped (AD-26/AD-29). It persists evidence the derivation
 * already produced — no new detector output, no raw signals ([StructureSignals] is never stored
 * here) and no second scan. The editor reads it; it never validates, schedules or picks.
 *
 * A present document with an EMPTY [candidates] list is a real outcome ("capture ran, the scan
 * gated nothing") — under the owner's 2026-11-13 CAPTURE-EMPTY ruling the editor still renders its
 * steady-start chip alone. A document only ever EXISTS when the scan actually ran: a derive
 * early-exit fires no trace and stamps nothing, so an absent column always means "never captured /
 * stale" and the strip disables (the I/O matrix's NO-DOC/STALE rows).
 *
 * @property steadyStartFrame the steady region's start (the scan's bar-0 basis), source-file frames.
 *   The steady-start chip is anchored here — the position class the establishment rule structurally
 *   never re-picks (the 100/977 truth class).
 * @property candidates one row per mass-qualified scanned bar, in scan order. At most
 *   [BeatGridDerivation.GROOVE_SCAN_BARS] rows.
 * @property derivationFingerprint Story 8.4 (AD-29): the derivation-algorithm marker
 *   ([BeatGridDoc.FINGERPRINT]), presence-checked exactly like [BeatGridDoc.derivationFingerprint].
 *   A document under a superseded fingerprint decodes as **absent** (stale → the strip disables),
 *   which is how a derivation change is versioned without touching
 *   [AnalysisResult.CURRENT_VERSION] or [StructureSignals.FINGERPRINT].
 */
@Serializable
data class SuggestCandidatesDoc(
    val steadyStartFrame: Long,
    val candidates: List<SuggestCandidate> = emptyList(),
    val derivationFingerprint: String = BeatGridDoc.FINGERPRINT,
) {
    companion object {
        /**
         * Bounded via [ignoreUnknownKeys] so a doc written by a superset build still decodes; a
         * truly forward-incompatible change (a removed/renamed field) fails closed to `null` (the
         * [com.ocbpautomixer.core.metadata.AnalysisRepository] `decodeDoc` contract — a hostile or
         * truncated BLOB is "absent").
         *
         * [encodeDefaults] is required so [derivationFingerprint] is always written — the presence
         * check in [decode] depends on it (mirrors [BeatGridDoc]/[PhraseMapDoc]).
         */
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        /**
         * Story 8.4 (AD-29): the pure capture-time factory. [trace] is the same evidence
         * [GrooveScanTrace] the audit probe consumes (the derivation's own values, nothing
         * re-derived); it fires only when the scan actually ran — a derive early-exit produces no
         * trace and therefore NO document (review loop 2, ECH2-1: a placeholder frame is never a
         * measured steady start, so a scan that never ran stays "never captured"). Only
         * mass-qualified bars are persisted (the gate the scan already applied), and the relative
         * mass is scaled by the scan's own [GrooveScanTrace.scanPeakMass].
         */
        fun fromScanTrace(trace: GrooveScanTrace): SuggestCandidatesDoc {
            val steadyStart = trace.steadyStartFrame.coerceAtLeast(0L)
            val peak = trace.scanPeakMass
            val candidates = trace.bars
                .filter { it.massQualified }
                .mapNotNull { bar ->
                    val within = bar.withinMass ?: return@mapNotNull null
                    if (!peak.isFinite() || peak <= 0.0 || !within.isFinite() ||
                        !bar.barLineFrame.isFinite() || bar.barLineFrame < 0.0
                    ) {
                        return@mapNotNull null
                    }
                    SuggestCandidate(
                        barLineFrame = kotlin.math.round(bar.barLineFrame).toLong(),
                        candidateIndex = bar.candidateIndex,
                        relativeMass = (within / peak).coerceIn(0.0, 1.0).toFloat(),
                    )
                }
                .sortedBy { it.candidateIndex }
                .take(BeatGridDerivation.GROOVE_SCAN_BARS)
            return SuggestCandidatesDoc(steadyStartFrame = steadyStart, candidates = candidates)
        }

        /**
         * Encodes to the `suggest_candidates_doc` BLOB shape (a `List<Byte>` — the structural-
         * equality precedent). Pure and deterministic: identical docs encode byte-identically
         * (kotlinx.serialization field order is stable), the AD-12 path.
         */
        fun encode(doc: SuggestCandidatesDoc): List<Byte> =
            json.encodeToString(serializer(), doc).encodeToByteArray().toList()

        /**
         * Inverse of [encode]. Fail-closed: `null`/truncated/hostile bytes decode to `null`
         * (never a throw), so a corrupt column is treated as "no suggestions" and the strip
         * disables — every other editor feature and the picker behave exactly as before.
         *
         * A doc without [derivationFingerprint] (or under a superseded one) also decodes to `null`:
         * stale, not absent, and the strip disables until the derivation rewrites it.
         */
        fun decode(bytes: List<Byte>?): SuggestCandidatesDoc? {
            if (bytes == null) return null
            return runCatching {
                val text = ByteArray(bytes.size) { bytes[it] }.decodeToString()
                if ("derivationFingerprint" !in json.parseToJsonElement(text).jsonObject) return null
                json.decodeFromString(serializer(), text)
            }.getOrNull()?.takeIf { it.hasValidInvariants() }
        }

        /**
         * Enforces this type's documented invariants on a decoded doc: the fingerprint must be the
         * current [BeatGridDoc.FINGERPRINT], the steady start non-negative, at most
         * [BeatGridDerivation.GROOVE_SCAN_BARS] rows, and every row a real scan candidate
         * (non-negative bar line, `1..GROOVE_SCAN_BARS` index, finite `0f..1f` relative mass).
         * Bounds are in `Long`/`Double` where they can overflow. A parseable-but-invalid doc is
         * treated as absent (fail-closed).
         */
        private fun SuggestCandidatesDoc.hasValidInvariants(): Boolean =
            derivationFingerprint == BeatGridDoc.FINGERPRINT &&
                steadyStartFrame >= 0L &&
                candidates.size <= BeatGridDerivation.GROOVE_SCAN_BARS &&
                candidates.all { candidate ->
                    candidate.barLineFrame >= 0L &&
                        candidate.candidateIndex in 1..BeatGridDerivation.GROOVE_SCAN_BARS &&
                        candidate.relativeMass.isFinite() && candidate.relativeMass in 0f..1f
                }
    }
}
