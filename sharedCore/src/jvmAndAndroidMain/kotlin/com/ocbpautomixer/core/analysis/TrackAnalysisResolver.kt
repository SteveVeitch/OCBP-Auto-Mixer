package com.ocbpautomixer.core.analysis

import com.ocbpautomixer.core.audio.DecodePort
import com.ocbpautomixer.core.audio.stereoToMono
import com.ocbpautomixer.core.metadata.AnalysisRepository
import com.ocbpautomixer.core.metadata.AudioSource
import com.ocbpautomixer.core.metadata.TagExtractor
import com.ocbpautomixer.core.metadata.TagReadResult
import com.ocbpautomixer.core.metadata.TagWriter

/**
 * Orchestrates the full "read tag, or detect, then write back" load-time policy (Story 2.4,
 * FR-1.4, AD-8/AD-9) for a single track's BPM/key. Sits one layer above [Analyzer] (Story 2.2's
 * pure "detect from decoded samples" function, which knows nothing about tags, the sidecar, or
 * scheduling policy) — this class owns exactly the policy Story 2.4's ACs describe:
 *
 * 1. **Sidecar hit** (this app has already resolved this track at the current analysis version,
 *    whatever the outcome) — return immediately, touching neither the tag file nor [Analyzer]
 *    (AC-4's "repeat load is instant" in the strongest sense: no tag-file I/O at all, not just no
 *    detection).
 * 2. **Tag hit** (both BPM and key are already embedded — e.g. by another DJ tool, or an earlier
 *    OCBP session's own write-back) — read via [tagExtractor] (the single existing tag-read lane,
 *    AC-5), persist into the sidecar so every subsequent load takes path 1, return without ever
 *    calling [Analyzer] (AC-1).
 * 3. **Neither** — [resolve] returns [Resolution.NeedsDetection]; the caller runs [detectAndPersist]
 *    off the UI thread (AC-2's "load never blocks"): decode a short sampling window through a
 *    *fresh*, independent [TrackDecoder] (never `Deck`'s own playback decode-ahead ring — see
 *    Dev Notes), call the single [Analyzer] lane (AC-5), persist to both the sidecar and the tag
 *    (best-effort on the tag side, AC-3).
 *
 * Never throws from either public method — an internal decode/detection failure is caught and
 * surfaces as [Resolution.Failed] so a track that resists analysis never blocks or crashes
 * playback, matching this project's consistent fail-closed discipline (Stories 1.5/2.1-2.3).
 *
 * **Placed in `jvmAndAndroidMain` (not `commonMain`), added during on-device verification:** a
 * real `ocbp_fold` test surfaced sustained audio underruns on the *playing* deck while
 * [detectAndPersist]'s sampling decoder ran concurrently — a second `MediaCodec` instance
 * competing for the same limited codec/CPU resources as `Deck`'s own playback decoder can starve
 * it even though the two are logically independent (never share a ring buffer or state). The fix
 * is a small `Thread.sleep` pace between decode chunks in [sampleForAnalysis] (mirroring `Deck`'s
 * own ring-full backoff pattern) so the OS scheduler and codec HAL have room to service the
 * playback decoder between analysis chunks — this needs `java.lang.Thread`, hence the same
 * `jvmAndAndroidMain` placement `Deck` itself already uses.
 */
class TrackAnalysisResolver(
    private val decodePort: DecodePort,
    private val analyzer: Analyzer,
    private val analysisRepository: AnalysisRepository,
    private val tagExtractor: TagExtractor,
    private val tagWriter: TagWriter,
) {
    sealed interface Resolution {
        /** A result is already known — from the sidecar (fastest) or the tag (fast, AC-1). No detection ran. */
        data class Instant(val result: AnalysisResult) : Resolution

        /** Neither the sidecar nor the tag has a usable result — call [detectAndPersist] in the background (AC-2). */
        data object NeedsDetection : Resolution

        /** A genuine detection pass just completed and was persisted. */
        data class Detected(val result: AnalysisResult) : Resolution

        /** Detection could not complete (decode failure, corrupt/truncated file) — never thrown, always returned. */
        data object Failed : Resolution
    }

    /**
     * Fast, synchronous path (AC-1/AC-4) — safe to call inline (no decode, no background thread
     * needed) since it never opens a decoder or runs detection: at most one tag read (a
     * local/cached-copy jaudiotagger read — the same cost the existing ingest-time tag read
     * already pays) plus, on the Story-2.11 backfill path, a sidecar grid backfill (a local SQL
     * write that self-heals legacy CURRENT_VERSION rows).
     */
    fun resolve(trackId: Long, source: AudioSource): Resolution {
        val cached = runCatching { analysisRepository.loadAnalysis(trackId) }.getOrNull()
        // "Already analyzed at the current version" gates on version alone, not on `bpm != null` —
        // a track whose BPM genuinely could not be detected (e.g. ambient/noise) must not
        // re-trigger detection on every single load forever; the version alone is the record of
        // "analysis already ran," independent of what it found.
        if (cached != null && cached.analysisVersion == AnalysisResult.CURRENT_VERSION) {
            // Story 2.11 (Prep B) self-heal: a Story-2.4 tag fast-path row carries a bpm but a
            // null grid (the old path never decoded audio, so it could not derive one). AD-10's
            // degradation path defines the grid as a pure function of BPM + sample rate — no decode
            // needed — so backfill the derived grid in place and persist it. This resolves the
            // CURRENT_VERSION beatGrid gap WITHOUT a global re-analysis version bump: the row keeps
            // its version, is now grid-bearing, and every later load takes the plain
            // `Instant(cached)` return below. Rows already carrying a grid, with no bpm to derive
            // from, or (code review 2026-08-16) carrying a non-plausible bpm are returned unchanged
            // and never rewritten — the same `isPlausibleBpm` gate the tag path already trusts, so
            // a hostile pre-gate legacy value can never be cemented as an authoritative grid.
            val resolved = if (cached.bpm != null && cached.bpm.isPlausibleBpm() && cached.beatGrid == null) {
                val backfilled = cached.copy(beatGrid = BeatGrid.fromBpm(cached.bpm, OUTPUT_SAMPLE_RATE))
                runCatching { analysisRepository.saveAnalysis(trackId, backfilled) }
                backfilled
            } else {
                cached
            }
            return Resolution.Instant(resolved)
        }

        val tagRead = runCatching { tagExtractor.extract(source) }.getOrNull()
        val tags = (tagRead as? TagReadResult.Ok)?.tags
        val tagBpm = tags?.bpm
        val tagKey = tags?.musicalKey
        // Review, code review 2026-08-15: a foreign or hand-edited tag can carry a corrupted/
        // hostile value (e.g. "9999", a non-Camelot TKEY string) — only a value that is both a
        // finite, plausible-tempo BPM AND already valid Camelot notation is trusted as the AC-1
        // instant path; anything else falls through to real detection rather than caching garbage
        // permanently (the sidecar gate above means a bad tag value could never self-correct).
        if (tagBpm != null && tagBpm.isPlausibleBpm() && tagKey.isValidCamelotKey()) {
            val result = AnalysisResult(
                analysisVersion = AnalysisResult.CURRENT_VERSION,
                bpm = tagBpm,
                musicalKey = tagKey,
                // Story 2.11 (Prep B): AD-10's degradation path defines the beat grid as a pure
                // function of BPM + sample rate — `BeatGrid.fromBpm` at the 48 kHz anchor the
                // analysis lane already hands `Analyzer.analyze` — so the tag fast-path derives the
                // grid directly with no audio decode. `KotlinDetectionPort.computeBeatGrid` (which
                // `Analyzer.analyze` calls for a detected BPM) delegates to the same function, so a
                // tag-sourced grid is byte-identical to what detection would compute for the same
                // BPM — one derivation, no second ad-hoc lane (Story 2.4's AC-5, extended to the
                // grid). Never null here: a plausible tag BPM always yields a valid grid.
                beatGrid = BeatGrid.fromBpm(tagBpm, OUTPUT_SAMPLE_RATE),
            )
            runCatching { analysisRepository.saveAnalysis(trackId, result) }
            return Resolution.Instant(result)
        }

        return Resolution.NeedsDetection
    }

    /**
     * The actual detection pass (AC-2/AC-3/AC-5) — call off the UI thread only. Opens a *second*,
     * independent decoder purely for sampling (never touches `Deck`'s own playback decode-ahead
     * ring — see class KDoc), runs the single [Analyzer] lane, and persists to the sidecar (always)
     * plus the tag (best-effort — see [TagWriter]'s own contract).
     */
    fun detectAndPersist(trackId: Long, source: AudioSource): Resolution {
        return try {
            val (samples, sampleRate) = sampleForAnalysis(source) ?: return Resolution.Failed
            if (samples.isEmpty()) return Resolution.Failed
            val result = analyzer.analyze(samples, sampleRate)
            runCatching { analysisRepository.saveAnalysis(trackId, result) }
            val bpm = result.bpm
            if (bpm != null && bpm.isPlausibleBpm()) {
                runCatching { tagWriter.writeAnalysisTags(source, bpm, result.musicalKey) }
            }
            Resolution.Detected(result)
        } catch (t: Throwable) {
            // Review, code review 2026-08-15: was `catch (e: Exception)`, contradicting this
            // method's own "never throws" contract — an Error (e.g. OutOfMemoryError, plausible
            // given the sample buffer this method allocates) must fail closed exactly like any
            // other Throwable, matching this project's consistent discipline since Story 1.5.
            Resolution.Failed
        }
    }

    /**
     * Decodes up to [TARGET_SECONDS] of audio (or the whole track, if shorter) through a fresh
     * [com.ocbpautomixer.core.audio.TrackDecoder], downmixing to mono for [Analyzer]. Returns
     * `null` if the source cannot be opened at all (mirrors `canLoad`'s false-positive risk that
     * `Deck.load` already guards against — see Story 2.3's Dev Notes on `MediaCodec.configure`).
     */
    private fun sampleForAnalysis(source: AudioSource): Pair<FloatArray, Int>? {
        if (!decodePort.canDecode(source)) return null
        val decoder = try {
            decodePort.openDecoder(source)
        } catch (e: Exception) {
            return null
        }
        try {
            val targetFrames = OUTPUT_SAMPLE_RATE * TARGET_SECONDS
            val chunk = FloatArray(CHUNK_FRAMES * CHANNELS)
            // Review, code review 2026-08-15: was a boxed `ArrayList<Float>` (480,000 individually
            // boxed Float objects at the full 10s window) — a preallocated primitive array with a
            // tracked write index avoids that GC-pressure cost entirely; the exact upper bound is
            // already known (`targetFrames`), so no growable structure is needed.
            val monoFrames = FloatArray(targetFrames)
            var framesCollected = 0
            while (framesCollected < targetFrames) {
                val framesDecoded = decoder.decodeNextChunk(chunk)
                if (framesDecoded <= 0) break // end of stream — analyze whatever was collected
                val mono = stereoToMono(chunk, framesDecoded)
                val toCopy = minOf(mono.size, targetFrames - framesCollected)
                mono.copyInto(monoFrames, destinationOffset = framesCollected, endIndex = toCopy)
                framesCollected += toCopy
                // Paced, not back-to-back (see class KDoc): yields codec/CPU time between chunks
                // so a concurrently *playing* deck's own decoder is never starved by this
                // analysis-only decode session competing for the same limited platform resources.
                Thread.sleep(CHUNK_PACING_MS)
            }
            return monoFrames.copyOf(framesCollected) to OUTPUT_SAMPLE_RATE
        } finally {
            decoder.close()
        }
    }

    private companion object {
        /**
         * A representative sampling window, long enough for [BpmDetector]'s autocorrelation to see
         * several beat periods even at slow tempos (a single second only just covers one period at
         * 60 BPM) — [KeyDetector] itself only ever looks at its own internal ~1.5s/65,536-sample
         * cap regardless of how much is handed to it, so a longer window costs nothing there.
         */
        const val TARGET_SECONDS = 10
        const val OUTPUT_SAMPLE_RATE = 48_000
        const val CHUNK_FRAMES = 4_096
        const val CHANNELS = 2

        /**
         * ~85ms of audio decodes per [CHUNK_FRAMES] chunk at 48kHz — pacing by 30ms between chunks
         * (found necessary during real on-device verification, see class KDoc) keeps this
         * analysis-only decode session from monopolizing the codec/CPU against the concurrently
         * playing deck's own decoder, while still finishing a [TARGET_SECONDS] pass in a few
         * seconds of background wall-clock time (never blocking playback either way, AC-2).
         */
        const val CHUNK_PACING_MS = 30L

        /** DJ-relevant tempo range, generously wide (matches [BpmDetector]'s own 60-200 core range
         * with margin either side so a legitimate outlier genre isn't rejected, while an obviously
         * corrupted/hostile tag value like "9999" or "-1" or `Float.POSITIVE_INFINITY` is). */
        private const val MIN_PLAUSIBLE_BPM = 20f
        private const val MAX_PLAUSIBLE_BPM = 400f

        /** Camelot wheel notation: 1-12 followed by A (minor) or B (major), e.g. "8A". */
        private val CAMELOT_PATTERN = Regex("^(1[0-2]|[1-9])[AB]$")

        fun Float.isPlausibleBpm(): Boolean = isFinite() && this in MIN_PLAUSIBLE_BPM..MAX_PLAUSIBLE_BPM

        fun String?.isValidCamelotKey(): Boolean = this != null && CAMELOT_PATTERN.matches(this)
    }
}
