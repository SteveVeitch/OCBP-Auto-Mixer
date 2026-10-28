package com.ocbpautomixer.core.analysis

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ocbpautomixer.core.audio.DecodePort
import com.ocbpautomixer.core.audio.TrackDecoder
import com.ocbpautomixer.core.metadata.AnalysisRepository
import com.ocbpautomixer.core.metadata.AudioSource
import com.ocbpautomixer.core.metadata.TagExtractor
import com.ocbpautomixer.core.metadata.TagReadResult
import com.ocbpautomixer.core.metadata.TagWriter
import com.ocbpautomixer.core.metadata.db.AppDatabase
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** Story 7.2: persisted optional data must not turn a usable cache hit into required analysis. */
class StructureDegradationResolverTest {
    private val source = AudioSource.FilePath("file:///legacy.mp3", "/legacy.mp3")
    private val base = AnalysisResult(
        AnalysisResult.CURRENT_VERSION, 128f, "8A", BeatGrid(7_200L, 22_500L),
        rawBpm = 128f, decodedTotalFrames = 5_760_000L, waveformOverview = listOf(0.2f, 0.8f),
    )

    @Test
    fun `complete cached rows stay instant across absent corrupt and weak structure`() {
        val weak = BeatGridDoc.encode(BeatGridDoc(0L, 0L, 0f, BeatGridDoc.GridSource.LOW_CONFIDENCE))
        val variants = listOf(
            base,
            base.copy(structureFingerprint = StructureSignals.FINGERPRINT),
            base.copy(beatGridDoc = weak),
            base.copy(beatGridDoc = listOf(1, 2), phraseMapDoc = listOf(3), outroAnatomyDoc = listOf(4)),
            base.copy(beatGridDoc = weak, structureFingerprint = "structure/old",
                phraseMapDoc = PhraseMapDoc.encode(PhraseMapDoc(emptyList(), 0f)),
                outroAnatomyDoc = OutroAnatomyDoc.encode(OutroAnatomyDoc(
                    OutroAnatomyDoc.OutroClassification.UNEVEN, 0L, 0f))),
        )
        for (row in variants) for (decodable in listOf(true, false)) {
            Fixture(row, decodable).use { fx ->
                repeat(2) {
                    val instant = assertIs<TrackAnalysisResolver.Resolution.Instant>(fx.resolver.resolve(fx.id, source))
                    assertEquals(row, instant.result)
                    assertTrue(instant.result.isAnalysisComplete)
                    assertEquals(row, fx.repository.loadAnalysis(fx.id))
                }
                fx.assertNoRequiredWork()
                assertEquals(0, fx.decoderOpens.get(), "resolve must not capture optional structure inline")
            }
        }
    }

    @Test
    fun `structure documents do not rescue missing waveform or stale MVP analysis`() {
        val marked = base.copy(
            beatGridDoc = BeatGridDoc.encode(BeatGridDoc(7_200L, 22_500L, 1f, BeatGridDoc.GridSource.MEASURED)),
            structureFingerprint = StructureSignals.FINGERPRINT,
        )
        for (row in listOf(marked.copy(waveformOverview = null), marked.copy(analysisVersion = AnalysisResult.CURRENT_VERSION - 1))) {
            Fixture(row).use { fx ->
                assertEquals(TrackAnalysisResolver.Resolution.NeedsDetection, fx.resolver.resolve(fx.id, source))
                assertTrue(!row.isAnalysisComplete)
                assertEquals(0, fx.detectorCalls.get())
                assertEquals(0, fx.tagReads.get())
                assertEquals(0, fx.tagWrites.get())
                assertEquals(if (row.analysisVersion == AnalysisResult.CURRENT_VERSION) 0 else 1, fx.tagClears.get())
            }
        }
    }

    @Test
    fun `legacy marker repair needs neither capture support nor a decodable source`() = runBlocking {
        for (decodable in listOf(true, false)) for (document in listOf<List<Byte>?>(null, listOf(1, 2))) {
            Fixture(base.copy(beatGridDoc = document), decodable).use { fx ->
                assertTrue(fx.resolver.refreshStructureIfNeeded(fx.id, source))
                val saved = assertNotNull(fx.repository.loadAnalysis(fx.id))
                val marker = assertNotNull(BeatGridDoc.decode(saved.beatGridDoc))
                assertEquals(BeatGridDoc.GridSource.BPM_FALLBACK, marker.source)
                assertEquals(base.beatGrid!!.startFrame, marker.startFrame)
                assertEquals(base.beatGrid.intervalFrames, marker.intervalFrames)
                assertEquals(0f, marker.confidence)
                assertEquals(base.copy(beatGridDoc = saved.beatGridDoc), saved)
                assertFalse(fx.resolver.refreshStructureIfNeeded(fx.id, source), "no repeat marker write")
                assertEquals(0, fx.decoderOpens.get())
                fx.assertNoRequiredWork()
            }
        }
        Fixture(base.copy(bpm = null, rawBpm = null, beatGrid = null)).use { fx ->
            assertTrue(fx.resolver.refreshStructureIfNeeded(fx.id, source))
            val saved = assertNotNull(fx.repository.loadAnalysis(fx.id))
            assertEquals(BeatGridDoc.GridSource.LOW_CONFIDENCE, BeatGridDoc.decode(saved.beatGridDoc)?.source)
            assertEquals(null, saved.beatGrid)
            assertFalse(saved.isAnalysisComplete)
        }
    }

    @Test
    fun `optional capture preserves MVP and tags and EMPTY completion converges without a fingerprint`() = runBlocking {
        for (signals in listOf(StructureSignals.EMPTY, StructureSignals(48_000, 100, listOf(0.1f), emptyList(), emptyList()))) {
            Fixture(base).use { fx ->
                fx.captureSignals = signals
                assertTrue(fx.resolver.refreshStructureIfNeeded(fx.id, source))
                val saved = assertNotNull(fx.repository.loadAnalysis(fx.id))
                assertEquals(base.copy(beatGridDoc = saved.beatGridDoc, phraseMapDoc = saved.phraseMapDoc,
                    outroAnatomyDoc = saved.outroAnatomyDoc, structureFingerprint = saved.structureFingerprint), saved)
                assertNotNull(PhraseMapDoc.decode(saved.phraseMapDoc))
                assertNotNull(OutroAnatomyDoc.decode(saved.outroAnatomyDoc))
                assertEquals(if (signals == StructureSignals.EMPTY) null else StructureSignals.FINGERPRINT, saved.structureFingerprint)
                assertFalse(fx.resolver.refreshStructureIfNeeded(fx.id, source))
                val instant = assertIs<TrackAnalysisResolver.Resolution.Instant>(fx.resolver.resolve(fx.id, source))
                assertFalse(instant.structureRefreshNeeded, "completed weak docs are not pending, even without capture fingerprint")
                assertEquals(1, fx.decoderOpens.get())
                assertEquals(1, fx.decoderCloses.get())
                fx.assertNoRequiredWork()
            }
        }
    }

    @Test
    fun `optional capture preserves valid grid documents and cannot promote a different measured grid`() = runBlocking {
        for (provenance in BeatGridDoc.GridSource.entries) {
            val document = BeatGridDoc.encode(BeatGridDoc(7_200L, 22_500L, 0.8f, provenance))
            Fixture(base.copy(beatGridDoc = document)).use { fx ->
                fx.captureSignals = StructureSignals(48_000, 100, List(4000) { 0.1f },
                    List(80) { 40_000L + it * 22_500L }, listOf(40_000L))
                assertTrue(fx.resolver.refreshStructureIfNeeded(fx.id, source))
                val saved = assertNotNull(fx.repository.loadAnalysis(fx.id))
                assertEquals(document, saved.beatGridDoc)
                assertEquals(base.beatGrid, saved.beatGrid)
                assertNull(saved.phraseMapDoc, "an incompatible measured map stays retryable, never a completed weak marker")
                fx.assertNoRequiredWork()
            }
        }
    }

    @Test
    fun `a failed optional capture leaves cached MVP usable and closes its decoder`() = runBlocking {
        Fixture(base).use { fx ->
            fx.captureSignals = StructureSignals.EMPTY
            fx.onCaptureFinish = { error("capture unavailable") }
            assertFalse(fx.resolver.refreshStructureIfNeeded(fx.id, source))
            val saved = assertNotNull(fx.repository.loadAnalysis(fx.id))
            assertNotNull(BeatGridDoc.decode(saved.beatGridDoc), "marker repair precedes capture failure")
            assertEquals(base.copy(beatGridDoc = saved.beatGridDoc), saved)
            assertIs<TrackAnalysisResolver.Resolution.Instant>(fx.resolver.resolve(fx.id, source))
            assertEquals(1, fx.decoderCloses.get())
            fx.assertNoRequiredWork()
        }
    }

    @Test
    fun `an old optional capture cannot publish over new same-version analysis or range correction`() = runBlocking {
        for (provenance in listOf(BeatGridDoc.GridSource.MEASURED, BeatGridDoc.GridSource.BPM_FALLBACK)) {
            Fixture(base).use { fx ->
                fx.captureSignals = StructureSignals(48_000, 100, listOf(0.1f), emptyList(), emptyList())
                val replacement = base.copy(bpm = 160f, rawBpm = 320f, musicalKey = "9B",
                    beatGrid = BeatGrid(11_000L, 18_000L), waveformOverview = listOf(0.9f),
                    decodedTotalFrames = 4_800_000L, structureFingerprint = StructureSignals.FINGERPRINT,
                    beatGridDoc = BeatGridDoc.encode(BeatGridDoc(11_000L, 18_000L, 0.9f, provenance)),
                    phraseMapDoc = PhraseMapDoc.encode(PhraseMapDoc(emptyList(), 0f)),
                    outroAnatomyDoc = OutroAnatomyDoc.encode(OutroAnatomyDoc(
                        OutroAnatomyDoc.OutroClassification.UNEVEN, 4_000_000L, 0f)))
                // Deterministic interleaving: newer control-side work lands after capture started,
                // immediately before the old capture offers its result for publication.
                fx.onCaptureFinish = { fx.repository.saveAnalysis(fx.id, replacement) }
                assertTrue(fx.resolver.refreshStructureIfNeeded(fx.id, source), "the committed marker repair is still reported")
                assertEquals(replacement, fx.repository.loadAnalysis(fx.id))
                fx.assertNoRequiredWork()
            }
        }
    }

    private val offGridBase = AnalysisResult(
        AnalysisResult.CURRENT_VERSION, 120f, "8A", BeatGrid(0L, 24_000L),
        rawBpm = 120f, decodedTotalFrames = 1_968_000L, waveformOverview = listOf(0.2f, 0.8f),
        beatGridDoc = BeatGridDoc.encode(BeatGridDoc(0L, 24_000L, 0f, BeatGridDoc.GridSource.BPM_FALLBACK)),
    )

    /** Off-Grid Intro: two seconds of non-beat audio, then a steady 120 BPM grid from frame 48 000. */
    private val offGridSignals = StructureSignals(48_000, 100,
        List(4100) { if (it % 50 == 0) { if (it < 2400) 1f else 0.1f } else 0f },
        (0 until 80).map { 48_000L + it * 24_000L }, listOf(48_000L))

    @Test
    fun `Story 7_3 - an inactive fallback track promotes grid phrase and outro from one capture`() = runBlocking {
        for (doc in listOf<List<Byte>?>(offGridBase.beatGridDoc, null, listOf(1, 2))) {
            Fixture(offGridBase.copy(beatGridDoc = doc)).use { fx ->
                fx.captureSignals = offGridSignals
                assertEquals(TrackAnalysisResolver.PromotionOutcome.Promoted, fx.resolver.promoteIfEligible(fx.id, source))
                val saved = assertNotNull(fx.repository.loadAnalysis(fx.id))
                assertEquals(BeatGrid(48_000L, 24_000L), saved.beatGrid, "bar 1 is the true Downbeat, not file zero")
                val grid = assertNotNull(BeatGridDoc.decode(saved.beatGridDoc))
                assertEquals(BeatGridDoc.GridSource.MEASURED, grid.source)
                assertEquals(48_000L, grid.startFrame)
                val phrase = assertNotNull(PhraseMapDoc.decode(saved.phraseMapDoc, saved.beatGrid), "phrase map on the promoted grid")
                assertTrue(phrase.boundaries.isNotEmpty())
                assertTrue(phrase.boundaries.all { (it.startFrame - 48_000L) % (4 * 24_000L) == 0L }, "boundaries on bar lines")
                assertNotNull(OutroAnatomyDoc.decode(saved.outroAnatomyDoc))
                assertEquals(StructureSignals.FINGERPRINT, saved.structureFingerprint)
                assertEquals(offGridBase.copy(beatGrid = saved.beatGrid, beatGridDoc = saved.beatGridDoc,
                    phraseMapDoc = saved.phraseMapDoc, outroAnatomyDoc = saved.outroAnatomyDoc,
                    structureFingerprint = saved.structureFingerprint), saved, "MVP fields untouched")
                assertFalse(fx.resolver.isPromotionEligible(saved))
                assertEquals(TrackAnalysisResolver.PromotionOutcome.NotEligible, fx.resolver.promoteIfEligible(fx.id, source))
                assertEquals(1, fx.decoderOpens.get())
                fx.assertNoRequiredWork()
            }
        }
    }

    @Test
    fun `Story 7_3 - a weak capture keeps the committed grid and records a completed low-confidence marker`() = runBlocking {
        Fixture(offGridBase).use { fx ->
            fx.captureSignals = StructureSignals(48_000, 100, List(4100) { 0.1f }, listOf(48_000L, 61_000L, 99_000L), emptyList())
            assertEquals(TrackAnalysisResolver.PromotionOutcome.LowConfidence, fx.resolver.promoteIfEligible(fx.id, source))
            val saved = assertNotNull(fx.repository.loadAnalysis(fx.id))
            assertEquals(offGridBase.beatGrid, saved.beatGrid)
            assertEquals(BeatGridDoc.GridSource.LOW_CONFIDENCE, BeatGridDoc.decode(saved.beatGridDoc)?.source)
            assertTrue(assertNotNull(PhraseMapDoc.decode(saved.phraseMapDoc)).boundaries.isEmpty(), "no boundaries from an untrusted grid")
            assertFalse(fx.resolver.isPromotionEligible(saved), "low confidence is a completed outcome")
            assertIs<TrackAnalysisResolver.Resolution.Instant>(fx.resolver.resolve(fx.id, source))
            fx.assertNoRequiredWork()
        }
    }

    @Test
    fun `Story 7_3 - measured rows and empty or unavailable captures are never promoted`() = runBlocking {
        val measured = offGridBase.copy(beatGridDoc = BeatGridDoc.encode(BeatGridDoc(0L, 24_000L, 0.9f, BeatGridDoc.GridSource.MEASURED)))
        Fixture(measured).use { fx ->
            fx.captureSignals = offGridSignals
            assertEquals(TrackAnalysisResolver.PromotionOutcome.NotEligible, fx.resolver.promoteIfEligible(fx.id, source))
            assertEquals(0, fx.decoderOpens.get())
        }
        for (signals in listOf<StructureSignals?>(null, StructureSignals.EMPTY)) {
            Fixture(offGridBase).use { fx ->
                fx.captureSignals = signals
                assertEquals(TrackAnalysisResolver.PromotionOutcome.Unavailable, fx.resolver.promoteIfEligible(fx.id, source))
                assertEquals(offGridBase, fx.repository.loadAnalysis(fx.id))
                assertTrue(fx.resolver.isPromotionEligible(offGridBase), "unavailable is retryable, not completed")
                fx.assertNoRequiredWork()
            }
        }
    }

    @Test
    fun `Story 7_3 - an active track is never captured and activation mid-capture discards the result`() = runBlocking {
        Fixture(offGridBase).use { fx ->
            fx.captureSignals = offGridSignals
            val active = object : TrackAnalysisResolver.PromotionGuard {
                override fun isInactive(trackId: Long) = false
                override fun publishIfInactive(trackId: Long, publish: () -> Boolean): Boolean? = null
            }
            assertEquals(TrackAnalysisResolver.PromotionOutcome.Discarded, fx.resolver.promoteIfEligible(fx.id, source, active))
            assertEquals(0, fx.decoderOpens.get())
        }
        Fixture(offGridBase).use { fx ->
            fx.captureSignals = offGridSignals
            var activated = false
            fx.onCaptureFinish = { activated = true }
            val guard = object : TrackAnalysisResolver.PromotionGuard {
                override fun isInactive(trackId: Long) = !activated
                override fun publishIfInactive(trackId: Long, publish: () -> Boolean): Boolean? = if (activated) null else publish()
            }
            assertEquals(TrackAnalysisResolver.PromotionOutcome.Discarded, fx.resolver.promoteIfEligible(fx.id, source, guard))
            assertEquals(offGridBase, fx.repository.loadAnalysis(fx.id), "nothing written for a track that became active")
        }
        Fixture(offGridBase).use { fx ->
            fx.captureSignals = offGridSignals
            val newer = offGridBase.copy(bpm = 124f, rawBpm = 124f)
            fx.onCaptureFinish = { fx.repository.saveAnalysis(fx.id, newer) }
            assertEquals(TrackAnalysisResolver.PromotionOutcome.Discarded, fx.resolver.promoteIfEligible(fx.id, source))
            assertEquals(newer, fx.repository.loadAnalysis(fx.id), "a stale capture never overwrites newer analysis")
        }
    }

    private inner class Fixture(row: AnalysisResult, private val decodable: Boolean = true) : AutoCloseable {
        private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        val database = AppDatabase(driver)
        val repository = AnalysisRepository(database)
        val id: Long
        val decoderOpens = AtomicInteger()
        val decoderCloses = AtomicInteger()
        val detectorCalls = AtomicInteger()
        val tagReads = AtomicInteger()
        val tagWrites = AtomicInteger()
        val tagClears = AtomicInteger()
        val resolver: TrackAnalysisResolver
        var captureSignals: StructureSignals? = null
        var onCaptureFinish: () -> Unit = {}

        init {
            AppDatabase.Schema.create(driver)
            database.tracksQueries.insertOrIgnore(source.uri, "legacy.mp3", "Legacy")
            id = database.tracksQueries.trackIdByUri(source.uri).executeAsOne()
            repository.saveAnalysis(id, row)
            val decode = object : DecodePort {
                override fun canDecode(source: AudioSource) = decodable
                override fun openDecoder(source: AudioSource): TrackDecoder {
                    decoderOpens.incrementAndGet()
                    return object : TrackDecoder {
                        private var delivered = false
                        override fun decodeNextChunk(out: FloatArray): Int {
                            if (delivered) return 0
                            delivered = true
                            out.fill(0.1f)
                            return minOf(256, out.size / 2)
                        }
                        override fun totalFrames() = 256L
                        override fun seekTo(outputFrame: Long) = Unit
                        override fun close() { decoderCloses.incrementAndGet() }
                    }
                }
            }
            val detector = object : DetectionPort {
                override fun detectBpm(samples: FloatArray, sampleRate: Int, minBpm: Double, maxBpm: Double): Float {
                    detectorCalls.incrementAndGet()
                    error("Optional enrichment must not detect BPM")
                }
                override fun detectKey(samples: FloatArray, sampleRate: Int): String? {
                    detectorCalls.incrementAndGet()
                    error("Optional enrichment must not detect key")
                }
                override fun computeBeatGrid(bpm: Float, sampleRate: Int, startFrame: Long) = BeatGrid.fromBpm(bpm, sampleRate, startFrame)
                override fun openStructureCapture(sampleRate: Int): StructureCapture? {
                    val signals = captureSignals ?: return null
                    return object : StructureCapture {
                        override fun accept(chunk: FloatArray, frames: Int) = Unit
                        override fun finish(): StructureSignals {
                            onCaptureFinish()
                            return signals
                        }
                    }
                }
            }
            val tags = object : TagExtractor {
                override fun extract(source: AudioSource): TagReadResult {
                    tagReads.incrementAndGet()
                    return TagReadResult.Ok(null)
                }
            }
            val writer = object : TagWriter {
                override fun writeAnalysisTags(source: AudioSource, bpm: Float, musicalKey: String?): Boolean {
                    tagWrites.incrementAndGet()
                    return true
                }
                override fun clearBpmTag(source: AudioSource): Boolean {
                    tagClears.incrementAndGet()
                    return true
                }
            }
            resolver = TrackAnalysisResolver(decode, Analyzer(detector), repository, tags, writer, chunkPacingMs = 0L)
        }

        fun assertNoRequiredWork() {
            assertEquals(0, detectorCalls.get())
            assertEquals(0, tagReads.get())
            assertEquals(0, tagWrites.get())
            assertEquals(0, tagClears.get())
        }

        override fun close() = driver.close()
    }
}
