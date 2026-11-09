package com.ocbpautomixer.audio.diagnostics

import com.ocbpautomixer.core.analysis.AnalysisResult
import com.ocbpautomixer.core.analysis.Analyzer
import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.analysis.BeatGridDerivation
import com.ocbpautomixer.core.analysis.BeatGridDoc
import com.ocbpautomixer.core.analysis.DetectionPort
import com.ocbpautomixer.core.analysis.OutroAnatomyDoc
import com.ocbpautomixer.core.analysis.PhraseMapDoc
import com.ocbpautomixer.core.analysis.StructureCapture
import com.ocbpautomixer.core.analysis.StructureSignals
import com.ocbpautomixer.core.analysis.TrackAnalysisResolver
import com.ocbpautomixer.core.audio.DecodePort
import com.ocbpautomixer.core.audio.TrackDecoder
import com.ocbpautomixer.core.metadata.AnalysisRepository
import com.ocbpautomixer.core.metadata.AnalysisRange
import com.ocbpautomixer.core.metadata.AudioSource
import com.ocbpautomixer.core.metadata.TagExtractor
import com.ocbpautomixer.core.metadata.TagReadResult
import com.ocbpautomixer.core.metadata.TagWriter
import com.ocbpautomixer.core.metadata.db.AppDatabase
import kotlin.math.abs
import kotlinx.coroutines.runBlocking

/** Story 6.5: identical assertions over the real derivation/resolver on desktop JVM and Fold7 ART.
 * Captured raw signals are synthetic; this suite makes no claim about physical audio timing. */
object BeatGridIntervalFitParityCases {
    private fun quantised(interval: Long, start: Long = 0L) = StructureSignals(
        48_000, 100, List(12_000) { if (it < 8_000) 1f else 0.1f },
        List(300) { (start + it * interval) / 480L * 480L }, listOf(start / 480L * 480L),
    )

    fun quantisedFitPreservesSteadyPhaseAndFingerprint() {
        for (interval in listOf(16_540L, 16_444L)) {
            val signals = quantised(interval)
            val doc = BeatGridDerivation.derive(signals)
            check(doc.source == BeatGridDoc.GridSource.MEASURED) { "quantised train not measured: $doc" }
            check(abs(doc.intervalFrames - interval) <= 4L) { "cell quantisation survived: $doc" }
            check(doc.confidence >= 0.95f && doc.startFrame == 0L)
            check(BeatGridDoc.encode(doc) == BeatGridDoc.encode(BeatGridDerivation.derive(signals)))
            check(BeatGridDoc.decode(BeatGridDoc.encode(doc)) == doc)
            check(BeatGridDoc.decode(BeatGridDoc.encode(doc.copy(derivationFingerprint = "beat-grid/old"))) == null)
        }
        val nonAligned = quantised(16_540L, 50_000L)
        check(nonAligned.beatPositions.first() == 49_920L)
        val nonAlignedDoc = BeatGridDerivation.derive(nonAligned, 174.6f)
        check(nonAlignedDoc.startFrame == 49_920L && nonAlignedDoc.source == BeatGridDoc.GridSource.MEASURED)
        val start = 206_400L
        val steady = quantised(16_540L, start)
        val signals = steady.copy(beatPositions = listOf(0L, 16_320L, 32_640L) + steady.beatPositions,
            downbeatCandidates = listOf(0L, start))
        val doc = BeatGridDerivation.derive(signals, 174.6f)
        check(doc.startFrame == start && doc.source == BeatGridDoc.GridSource.MEASURED && doc.confidence >= 0.95f) {
            "a locally regular pickup stole the fitted phase: $doc"
        }
    }

    /**
     * CAP-1 (spec-epic7-live-session-followups, 2026-11-08; level-change amendment 2026-11-09):
     * the pad-intro anchor case — a quiet steady bar precedes the groove bar, so bar 1 is the bar
     * the groove establishes, within one beat of its audible strong beat. Runs the identical
     * synthetic-signal assertion on desktop JVM and Fold7 ART (ENH NFR-B). Also pins the two
     * "no qualifying level change keeps today's selection" controls: a uniform envelope and a
     * missing envelope both keep the pre-rule anchor.
     */
    fun padIntroAnchorIsTheEstablishedGrooveBar() {
        val interval = 16_540L
        val padBars = 2
        val startFrame = 206_400L
        val cellFrames = 480L
        val totalBeats = (padBars + 75) * 4
        val beats = (0 until totalBeats).map { (startFrame + it.toLong() * interval) / cellFrames * cellFrames }
        val spanCells = ((startFrame + totalBeats.toLong() * interval) / cellFrames + 1L).toInt()
        val barAmplitude = { bar: Int -> if (bar < padBars) 0.1f else 1f }
        val envelope = FloatArray(spanCells)
        beats.forEachIndexed { index, frame -> envelope[(frame / cellFrames).toInt()] = barAmplitude(index / 4) }
        val signals = StructureSignals(48_000, 100, envelope.toList(), beats, emptyList())

        val doc = BeatGridDerivation.derive(signals, 174.6f)
        check(doc.source == BeatGridDoc.GridSource.MEASURED) { "the fit must still be adopted: $doc" }
        check(abs(doc.intervalFrames - interval) <= 4L) { "cell quantisation survived: $doc" }
        val grooveStart = beats[padBars * 4]
        check(doc.startFrame == grooveStart &&
            abs(doc.startFrame - (startFrame + padBars * 4 * interval)) <= interval) {
            "the pad bar anchored bar 1 (expected the groove bar $grooveStart): ${doc.startFrame}"
        }

        val flat = signals.copy(energyEnvelope = List(spanCells) { 1f })
        val flatDoc = BeatGridDerivation.derive(flat, 174.6f)
        check(flatDoc.startFrame == beats.first() && flatDoc.source == BeatGridDoc.GridSource.MEASURED) {
            "a uniform envelope must keep today's selection: $flatDoc"
        }

        val noEnvelope = signals.copy(energyEnvelope = emptyList())
        check(
            BeatGridDerivation.derive(noEnvelope, 174.6f).startFrame == beats.first()
        ) { "no envelope data must keep today's selection" }
    }

    fun staleRowsRepairPromoteAndConvergeWithoutRequiredAnalysis(database: AppDatabase) = runBlocking {
        for (referenceBpm in listOf(174.6f, 180f)) {
            val source = AudioSource.FilePath("file:///grid-fit-$referenceBpm.mp3", "/grid-fit-$referenceBpm.mp3")
            database.tracksQueries.insertOrIgnore(source.uri, "grid-fit.mp3", "Grid fit")
            val id = database.tracksQueries.trackIdByUri(source.uri).executeAsOne()
            val repository = AnalysisRepository(database)
            val oldGrid = BeatGrid(0L, 16_320L)
            val oldPhrase = PhraseMapDoc(listOf(
                PhraseMapDoc.PhraseBoundary(0L, 4, PhraseMapDoc.PhraseLabel.INTRO),
                PhraseMapDoc.PhraseBoundary(16L * oldGrid.intervalFrames, 4, PhraseMapDoc.PhraseLabel.OUTRO),
            ), 0.8f, gridStartFrame = 0L, gridIntervalFrames = oldGrid.intervalFrames)
            val baseline = AnalysisResult(
                AnalysisResult.CURRENT_VERSION, referenceBpm, "8A", oldGrid,
                rawBpm = referenceBpm, waveformOverview = listOf(0.5f), decodedTotalFrames = 5_000_000L,
                beatGridDoc = """{"startFrame":0,"intervalFrames":16320,"confidence":0.8,"source":"MEASURED"}"""
                    .encodeToByteArray().toList(),
                phraseMapDoc = PhraseMapDoc.encode(oldPhrase),
                outroAnatomyDoc = OutroAnatomyDoc.encode(OutroAnatomyDoc(
                    OutroAnatomyDoc.OutroClassification.DJ_FRIENDLY, 4_000_000L, 0.9f,
                )),
                structureFingerprint = StructureSignals.FINGERPRINT,
            )
            repository.saveAnalysis(id, baseline)
            var captures = 0
            var requiredCalls = 0
            var tagCalls = 0
            var range = AnalysisRange.RANGE_80_180
            var allowRangeTagWrite = false
            val ports = object : DecodePort, DetectionPort, TagExtractor, TagWriter {
                override fun canDecode(source: AudioSource) = true
                override fun openDecoder(source: AudioSource) = object : TrackDecoder {
                    private var done = false
                    override fun decodeNextChunk(out: FloatArray): Int {
                        if (done) return 0
                        done = true
                        return 1
                    }
                    override fun totalFrames() = 1L
                    override fun seekTo(outputFrame: Long) = Unit
                    override fun close() = Unit
                }
                override fun detectBpm(samples: FloatArray, sampleRate: Int, minBpm: Double, maxBpm: Double): Float {
                    requiredCalls++
                    error("promotion must not detect BPM")
                }
                override fun detectKey(samples: FloatArray, sampleRate: Int): String? {
                    requiredCalls++
                    error("promotion must not detect key")
                }
                override fun computeBeatGrid(bpm: Float, sampleRate: Int, startFrame: Long) = BeatGrid.fromBpm(bpm, sampleRate, startFrame)
                override fun openStructureCapture(sampleRate: Int): StructureCapture {
                    captures++
                    return object : StructureCapture {
                        override fun accept(chunk: FloatArray, frames: Int) = Unit
                        override fun finish() = quantised(16_540L, 206_400L)
                    }
                }
                override fun extract(source: AudioSource): TagReadResult {
                    tagCalls++
                    error("promotion must not read tags")
                }
                override fun writeAnalysisTags(source: AudioSource, bpm: Float, musicalKey: String?): Boolean {
                    tagCalls++
                    if (allowRangeTagWrite) return true
                    error("promotion must not write tags")
                }
                override fun clearBpmTag(source: AudioSource): Boolean {
                    tagCalls++
                    error("promotion must not clear tags")
                }
            }
            val resolver = TrackAnalysisResolver(ports, Analyzer(ports), repository, ports, ports,
                analysisRangeProvider = { range }, chunkPacingMs = 0L)
            val instant = resolver.resolve(id, source) as TrackAnalysisResolver.Resolution.Instant
            check(instant.gridRefreshNeeded && instant.result.beatGrid == oldGrid)
            check(resolver.isPromotionEligible(instant.result))
            check(resolver.refreshStructureIfNeeded(id, source))
            val repaired = checkNotNull(repository.loadAnalysis(id))
            check(repaired.beatGrid == oldGrid && captures == 0) { "marker repair changed the grid or captured inline" }
            check(BeatGridDoc.decode(repaired.beatGridDoc)?.source == BeatGridDoc.GridSource.BPM_FALLBACK)
            check(BeatGridDoc.decode(repaired.beatGridDoc)?.retainedMeasuredGrid == oldGrid)
            check(PhraseMapDoc.decode(repaired.phraseMapDoc)?.boundaries?.isEmpty() == true)
            check((OutroAnatomyDoc.decode(repaired.outroAnatomyDoc)?.confidence ?: 1f) < 0.4f)
            check(resolver.isPromotionEligible(repaired))

            val outcome = resolver.promoteIfEligible(id, source)
            val saved = checkNotNull(repository.loadAnalysis(id))
            val marker = checkNotNull(BeatGridDoc.decode(saved.beatGridDoc))
            check(abs(marker.intervalFrames - 16_540L) <= 4L)
            if (referenceBpm == 174.6f) {
                check(outcome == TrackAnalysisResolver.PromotionOutcome.Promoted)
                check(saved.beatGrid == BeatGrid(marker.startFrame, marker.intervalFrames))
                val phrase = checkNotNull(PhraseMapDoc.decode(saved.phraseMapDoc, saved.beatGrid))
                check(phrase.boundaries.isNotEmpty()) { "promotion did not replace the old weak map" }
                check(OutroAnatomyDoc.decode(saved.outroAnatomyDoc) != null)
            } else {
                check(outcome == TrackAnalysisResolver.PromotionOutcome.LowConfidence)
                check(saved.beatGrid == oldGrid && marker.source == BeatGridDoc.GridSource.LOW_CONFIDENCE)
                check(PhraseMapDoc.decode(saved.phraseMapDoc)?.boundaries?.isEmpty() == true)
                check((OutroAnatomyDoc.decode(saved.outroAnatomyDoc)?.confidence ?: 1f) < 0.4f)
            }
            check(!resolver.isPromotionEligible(saved))
            check(resolver.promoteIfEligible(id, source) == TrackAnalysisResolver.PromotionOutcome.NotEligible)
            check(captures == 1 && requiredCalls == 0 && tagCalls == 0) { "promotion failed to converge or ran required/tag work" }
            // A real user range change still follows the EXISTING BPM/tag rule, but neither a
            // current measured commit nor retained legacy coordinates may be rescaled by it.
            val committed = saved.beatGrid
            allowRangeTagWrite = true
            range = AnalysisRange.RANGE_0_100
            val recorrected = resolver.resolve(id, source) as TrackAnalysisResolver.Resolution.Instant
            check(recorrected.result.beatGrid == committed) { "range correction rescaled measured coordinates" }
            check(tagCalls == 1 && captures == 1 && requiredCalls == 0)
        }
    }

    fun shortAndLongQuantisedFitsDegradeHonestly() {
        val short = quantised(16_540L).copy(beatPositions = listOf(0L, 16_320L, 32_640L, 49_440L))
        val shortDoc = BeatGridDerivation.derive(short, 174.6f)
        check(shortDoc.source == BeatGridDoc.GridSource.LOW_CONFIDENCE && shortDoc.intervalFrames > 0L)
        val belowBand = quantised(144_200L)
        check(BeatGridDerivation.derive(belowBand, 20f).source == BeatGridDoc.GridSource.LOW_CONFIDENCE)
        val long = quantised(16_540L).copy(beatPositions = List(20_000) { it.toLong() * 33_081L / 960L * 480L })
        val longDoc = BeatGridDerivation.derive(long, (2_880_000.0 / 16_540.5).toFloat())
        check(longDoc.source == BeatGridDoc.GridSource.LOW_CONFIDENCE && longDoc.confidence < 0.6f)
    }

    data class FitCost(val period: Long, val beats: Int, val firstNanos: Long, val medianNanos: Long, val p95Nanos: Long)

    /** Test-only cost observer shared by desktop JVM and ART; first-call cost is reported, not hidden. */
    fun sixMinuteFitCosts(): List<FitCost> = listOf(16_540L, 24_001L, 35_999L, 143_999L).map { period ->
        val count = (360L * 48_000L / period).toInt()
        val signals = StructureSignals(48_000, 100, emptyList(),
            List(count) { it * period / 480L * 480L }, emptyList())
        val reference = (2_880_000.0 / period).toFloat()
        fun measured(): Long {
            val start = System.nanoTime()
            val doc = BeatGridDerivation.derive(signals, reference)
            val elapsed = System.nanoTime() - start
            val expected = if (period == 143_999L) BeatGridDoc.GridSource.LOW_CONFIDENCE else BeatGridDoc.GridSource.MEASURED
            check(doc.source == expected) { "unexpected precision outcome: $doc" }
            return elapsed
        }
        val first = measured()
        repeat(25) { measured() }
        val samples = List(31) { measured() }.sorted()
        FitCost(period, count, first, samples[15], samples[29])
    }
}
