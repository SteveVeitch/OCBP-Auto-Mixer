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
