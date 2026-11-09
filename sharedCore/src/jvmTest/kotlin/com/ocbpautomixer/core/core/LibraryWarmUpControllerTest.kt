package com.ocbpautomixer.core.core

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ocbpautomixer.core.analysis.AnalysisResult
import com.ocbpautomixer.core.analysis.Analyzer
import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.analysis.BeatGridDoc
import com.ocbpautomixer.core.analysis.DetectionPort
import com.ocbpautomixer.core.analysis.StructureCapture
import com.ocbpautomixer.core.analysis.StructureSignals
import com.ocbpautomixer.core.analysis.TrackAnalysisResolver
import com.ocbpautomixer.core.audio.AudioEnginePort
import com.ocbpautomixer.core.audio.Deck
import com.ocbpautomixer.core.audio.DecodePort
import com.ocbpautomixer.core.audio.RenderSnapshot
import com.ocbpautomixer.core.audio.TrackDecoder
import com.ocbpautomixer.core.metadata.AnalysisRepository
import com.ocbpautomixer.core.metadata.AudioSource
import com.ocbpautomixer.core.metadata.LibraryRepository
import com.ocbpautomixer.core.metadata.TagExtractor
import com.ocbpautomixer.core.metadata.TagWriter
import com.ocbpautomixer.core.metadata.db.AppDatabase
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Story 7.3: the warm-up's required-analysis gate, observed directly through the shared counter
 * (the end-to-end suite cannot distinguish it from the FIFO worker's own serialisation). */
class LibraryWarmUpControllerTest {
    private val source = AudioSource.FilePath("file:///warm.wav", "/warm.wav")
    private val row = AnalysisResult(
        AnalysisResult.CURRENT_VERSION, 120f, "8A", BeatGrid(0L, 24_000L),
        rawBpm = 120f, waveformOverview = listOf(0.5f), decodedTotalFrames = 480_000L,
        beatGridDoc = BeatGridDoc.encode(BeatGridDoc(0L, 24_000L, 0f, BeatGridDoc.GridSource.BPM_FALLBACK)),
    )
    // Review D2: a measured outcome needs sufficient quantised evidence; this remains a fake
    // capture independent of the short decoder used to test worker yielding, not physical DSP.
    private val signals = StructureSignals(48_000, 100, List(15_200) { if (it % 50 == 0) 1f else 0f },
        (0 until 300).map { 48_000L + it * 24_000L }, listOf(48_000L))

    @Test
    fun `Story 7_3 - warm-up starts no capture while required analysis is in flight and resumes after`() {
        warmUpResumesAfterRequiredAnalysis(row, expectedNewFingerprint = null)
    }

    @Test
    fun `CAP-1 - a stale-fingerprint MEASURED row re-derives through the warm-up queue with the new fingerprint`() {
        // The live library's pre-CAP-1 shape: a MEASURED doc under the superseded interval-fit
        // derivation. BeatGridDoc.decode fails for it (stale), so it must queue like a fallback row
        // and come back as a completed MEASURED re-derivation under the CURRENT fingerprint.
        val staleRow = row.copy(
            beatGrid = BeatGrid(0L, 24_000L),
            beatGridDoc = BeatGridDoc.encode(
                BeatGridDoc(0L, 24_000L, 0.9f, BeatGridDoc.GridSource.MEASURED)
                    .copy(derivationFingerprint = "beat-grid/robust-interval-fit-v2"),
            ),
            structureFingerprint = StructureSignals.FINGERPRINT,
        )
        warmUpResumesAfterRequiredAnalysis(staleRow, expectedNewFingerprint = BeatGridDoc.FINGERPRINT)
    }

    /**
     * The shared queue exercise: seed [row], hold required analysis, release it, and let the
     * warm-up drive the track to a MEASURED outcome ([expectedNewFingerprint] non-null additionally
     * asserts the CAP-1 re-derivation semantics — published all-three-docs, MVP/tag columns
     * untouched, and the doc under the new fingerprint, no longer eligible).
     */
    private fun warmUpResumesAfterRequiredAnalysis(
        row: AnalysisResult,
        expectedNewFingerprint: String?,
    ) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        AppDatabase.Schema.create(driver)
        val database = AppDatabase(driver)
        val captures = AtomicInteger()
        val decode = object : DecodePort {
            override fun canDecode(source: AudioSource) = true
            override fun openDecoder(source: AudioSource): TrackDecoder = object : TrackDecoder {
                private var left = 48_000
                override fun decodeNextChunk(out: FloatArray): Int {
                    val n = minOf(left, out.size / 2)
                    left -= n
                    return n
                }
                override fun totalFrames() = 48_000L
                override fun seekTo(outputFrame: Long) = Unit
                override fun close() = Unit
            }
        }
        val detector = object : DetectionPort {
            override fun detectBpm(samples: FloatArray, sampleRate: Int, minBpm: Double, maxBpm: Double) = error("no detection")
            override fun detectKey(samples: FloatArray, sampleRate: Int): String? = error("no detection")
            override fun computeBeatGrid(bpm: Float, sampleRate: Int, startFrame: Long) = BeatGrid.fromBpm(bpm, sampleRate, startFrame)
            override fun openStructureCapture(sampleRate: Int): StructureCapture {
                captures.incrementAndGet()
                return object : StructureCapture {
                    override fun accept(chunk: FloatArray, frames: Int) = Unit
                    override fun finish() = signals
                }
            }
        }
        val tags = object : TagExtractor, TagWriter {
            override fun extract(source: AudioSource) = error("warm-up must not read tags")
            override fun writeAnalysisTags(source: AudioSource, bpm: Float, musicalKey: String?) = error("warm-up must not write tags")
            override fun clearBpmTag(source: AudioSource) = error("warm-up must not clear tags")
        }
        val audio = object : AudioEnginePort {
            override fun start() = Unit
            override fun stop() = Unit
            override fun publish(snapshot: RenderSnapshot) = Unit
            override fun currentFrame() = 0L
            override fun underrunCount() = 0L
            override fun audiblePositionFrames(deckId: DeckId) = 0L
            override fun completedScheduleTargets(deckId: DeckId) = 0
            override fun pushDecodedFrames(deckId: DeckId, frames: FloatArray, count: Int) = count
            override fun useDecodedTrackSource(deckId: DeckId) = Unit
            override fun clearDecodedTrackSource(deckId: DeckId) = Unit
            override fun setDecodedSourcePaused(deckId: DeckId, paused: Boolean) = Unit
            override fun seekResetDeckPosition(deckId: DeckId, audibleTargetFrame: Long) = Unit
        }
        database.tracksQueries.insertOrIgnore(source.uri, "warm.wav", "Warm")
        val id = database.tracksQueries.trackIdByUri(source.uri).executeAsOne()
        val analysis = AnalysisRepository(database)
        analysis.saveAnalysis(id, row)
        val resolver = TrackAnalysisResolver(decode, Analyzer(detector), analysis, tags, tags, chunkPacingMs = 0L)
        val controller = MixerController(
            decks = mapOf(DeckId.DECK_1 to Deck(decode) { _, count -> count }),
            audioEnginePort = audio, trackAnalysisResolver = resolver, analysisRepository = analysis,
            libraryRepository = LibraryRepository(database, tags) { null },
            libraryWarmUpEnabled = true, warmUpPacingMs = 5L,
        )
        REQUIRED_ANALYSIS_IN_FLIGHT.incrementAndGet()
        try {
            controller.start()
            Thread.sleep(400L)
            assertEquals(0, captures.get(), "warm-up must not start while required analysis is in flight")
        } finally {
            REQUIRED_ANALYSIS_IN_FLIGHT.decrementAndGet()
        }
        val deadline = System.nanoTime() + 10_000_000_000L
        while (BeatGridDoc.decode(analysis.loadAnalysis(id)?.beatGridDoc)?.source != BeatGridDoc.GridSource.MEASURED) {
            assertTrue(System.nanoTime() < deadline, "warm-up did not resume after required analysis")
            Thread.sleep(5L)
        }
        assertEquals(BeatGrid(48_000L, 24_000L), analysis.loadAnalysis(id)!!.beatGrid)
        assertEquals(1, captures.get())
        if (expectedNewFingerprint != null) {
            // CAP-1: the guarded publish replaced every derived doc from the one capture, the
            // MVP analysis columns are untouched, and the re-derived row left the queue.
            val saved = analysis.loadAnalysis(id)!!
            val doc = BeatGridDoc.decode(saved.beatGridDoc)!!
            assertEquals(expectedNewFingerprint, doc.derivationFingerprint, "the re-derived doc carries the current fingerprint")
            assertEquals(row.bpm, saved.bpm, "promotion never touches MVP analysis")
            assertEquals(row.musicalKey, saved.musicalKey, "promotion never touches MVP analysis")
            assertEquals(row.waveformOverview, saved.waveformOverview, "the waveform survives promotion")
            assertEquals(row.decodedTotalFrames, saved.decodedTotalFrames, "the decoded length survives promotion")
            assertEquals(StructureSignals.FINGERPRINT, saved.structureFingerprint)
            assertTrue(!resolver.isPromotionEligible(saved), "a completed re-derivation leaves the queue")
        }
        driver.close()
    }
}
