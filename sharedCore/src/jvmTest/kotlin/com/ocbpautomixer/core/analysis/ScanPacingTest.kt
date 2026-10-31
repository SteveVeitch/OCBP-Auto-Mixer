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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * Owner-requested scan speed-up (2026-10-31): every analysis decode `MixerController.onScanLibrary`
 * drives takes an explicit pacing, so a scan (which structurally cannot run alongside playback)
 * is not bound by the live-safe 50 ms per-chunk pace.
 *
 * What is worth asserting here, at this layer:
 * 1. The pacing actually reaches the decode loops of [TrackAnalysisResolver.promoteIfEligible],
 *    [TrackAnalysisResolver.detectAndPersist] and [TrackAnalysisResolver.refreshStructureIfNeeded]
 *    — a parameter that is silently dropped would leave a scan at the live pace, which is exactly
 *    the 5-hour full-library pass this change exists to remove. Proven by wall-clock contrast
 *    against a deliberately slow "live" pace with a wide margin (a dropped override is ~2.5 s, a
 *    wired one is ~30 ms).
 * 2. The default stays slow: the warm-up / on-load lanes must inherit the live-safe pace, so the
 *    override is opt-in, never the new default.
 * 3. Pacing is a timing knob only — the derived and committed documents are byte-identical at any
 *    pace.
 */
class ScanPacingTest {
    // In the companion (not instance members) so the nested [Fixture] can read them by simple
    // name — Kotlin forbids a nested class from using the outer instance as a receiver.
    companion object {
        private val source = AudioSource.FilePath("file:///scan-pacing.mp3", "/scan-pacing.mp3")

        /** Stand-in for the real 50 ms live-safe pace: slow enough to be unmistakable in wall-clock. */
        private const val livePacingMs = 100L

        /** Comfortably above a wired override (~30 ms) and far below a dropped one (~2.5 s). */
        private const val overrideBudgetMs = 1_500L
    }

    /**
     * A row still serving a BPM-downsampled fallback grid — promotion-eligible, which is the state
     * 153 of the owner's 264 library rows were stuck in.
     */
    private val fallbackRow = AnalysisResult(
        AnalysisResult.CURRENT_VERSION, 120f, "8A", BeatGrid(0L, 24_000L),
        rawBpm = 120f, decodedTotalFrames = 7_296_000L, waveformOverview = listOf(0.2f, 0.8f),
        beatGridDoc = BeatGridDoc.encode(BeatGridDoc(0L, 24_000L, 0f, BeatGridDoc.GridSource.BPM_FALLBACK)),
    )

    /** Enough quantised beat observations for the robust fit to commit a measured grid. */
    private val measuredSignals = StructureSignals(
        48_000, 100,
        List(15_200) { if (it % 50 == 0) { if (it < 7_200) 1f else 0.1f } else 0f },
        (0 until 300).map { 48_000L + it * 24_000L }, listOf(48_000L),
    )

    @Test
    fun `scan pacing - promotion honours an explicit pace override`() = runBlocking {
        Fixture(fallbackRow).use { fx ->
            fx.captureSignals = measuredSignals
            val elapsed = timeMillis {
                assertEquals(
                    TrackAnalysisResolver.PromotionOutcome.Promoted,
                    fx.resolver.promoteIfEligible(fx.id, source, pacingMs = 0L),
                )
            }
            assertTrue(
                elapsed < overrideBudgetMs,
                "a $elapsed ms capture means the override never reached the decode loop " +
                    "(${Fixture.CHUNKS} chunks at the ${livePacingMs}ms live pace is ~${Fixture.CHUNKS * livePacingMs} ms)",
            )
            val saved = assertNotNull(fx.repository.loadAnalysis(fx.id))
            assertEquals(BeatGrid(48_000L, 24_000L), saved.beatGrid, "the fast path still promotes the measured grid")
            assertEquals(BeatGridDoc.GridSource.MEASURED, BeatGridDoc.decode(saved.beatGridDoc)?.source)
        }
    }

    @Test
    fun `scan pacing - detection honours an explicit pace override`() = runBlocking {
        Fixture(fallbackRow).use { fx ->
            val elapsed = timeMillis {
                assertIs<TrackAnalysisResolver.Resolution.Detected>(
                    fx.resolver.detectAndPersist(fx.id, source, pacingMs = 0L),
                )
            }
            assertTrue(elapsed < overrideBudgetMs, "detection ignored the override: took $elapsed ms")
            assertEquals(1, fx.decoderOpens.get())
            assertEquals(1, fx.decoderCloses.get())
        }
    }

    @Test
    fun `scan pacing - optional structure refresh honours an explicit pace override`() = runBlocking<Unit> {
        val row = fallbackRow.copy(
            beatGridDoc = BeatGridDoc.encode(BeatGridDoc(0L, 24_000L, 0.9f, BeatGridDoc.GridSource.MEASURED)),
        )
        Fixture(row).use { fx ->
            fx.captureSignals = measuredSignals
            val elapsed = timeMillis {
                assertTrue(fx.resolver.refreshStructureIfNeeded(fx.id, source, pacingMs = 0L))
            }
            assertTrue(elapsed < overrideBudgetMs, "optional refresh ignored the override: took $elapsed ms")
            val saved = assertNotNull(fx.repository.loadAnalysis(fx.id))
            // The capture genuinely completed at the fast pace: it stamped its fingerprint and kept
            // the committed grid (an optional refresh never replaces a measured grid).
            assertEquals(StructureSignals.FINGERPRINT, saved.structureFingerprint)
            assertEquals(row.beatGrid, saved.beatGrid)
        }
    }

    @Test
    fun `scan pacing - the live default is never fast by accident`() = runBlocking {
        Fixture(fallbackRow, chunks = 4).use { fx ->
            fx.captureSignals = measuredSignals
            val elapsed = timeMillis {
                assertEquals(
                    TrackAnalysisResolver.PromotionOutcome.Promoted,
                    fx.resolver.promoteIfEligible(fx.id, source),
                )
            }
            // delay() guarantees a lower bound, so this is not flaky: 4 chunks x 100 ms = 400 ms.
            assertTrue(
                elapsed >= 4 * livePacingMs - 10,
                "the default must stay at the resolver's live-safe pace, but the capture took only $elapsed ms",
            )
        }
    }

    @Test
    fun `scan pacing - pacing is a timing knob only, never a different derivation`() = runBlocking {
        val paced = Fixture(fallbackRow).use { fx ->
            fx.captureSignals = measuredSignals
            fx.resolver.promoteIfEligible(fx.id, source, pacingMs = 0L)
            assertNotNull(fx.repository.loadAnalysis(fx.id))
        }
        val live = Fixture(fallbackRow, chunks = 3).use { fx ->
            fx.captureSignals = measuredSignals
            fx.resolver.promoteIfEligible(fx.id, source, pacingMs = 1L)
            assertNotNull(fx.repository.loadAnalysis(fx.id))
        }
        assertEquals(live, paced, "pace must not change the committed grid, phrase map or outro")
    }

    private inline fun timeMillis(block: () -> Unit): Long = kotlin.system.measureTimeMillis(block)

    private class Fixture(row: AnalysisResult, chunks: Int = CHUNKS) : AutoCloseable {
        private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        private val database = AppDatabase(driver)
        val repository = AnalysisRepository(database)
        val id: Long
        val decoderOpens = java.util.concurrent.atomic.AtomicInteger()
        val decoderCloses = java.util.concurrent.atomic.AtomicInteger()
        val resolver: TrackAnalysisResolver
        var captureSignals: StructureSignals? = null

        init {
            AppDatabase.Schema.create(driver)
            database.tracksQueries.insertOrIgnore(source.uri, "scan-pacing.mp3", "Scan Pacing")
            id = database.tracksQueries.trackIdByUri(source.uri).executeAsOne()
            repository.saveAnalysis(id, row)
            val decode = object : DecodePort {
                override fun canDecode(source: AudioSource) = true
                override fun openDecoder(source: AudioSource): TrackDecoder {
                    decoderOpens.incrementAndGet()
                    return object : TrackDecoder {
                        private var delivered = 0
                        override fun decodeNextChunk(out: FloatArray): Int {
                            if (delivered >= chunks) return 0
                            delivered++
                            out.fill(0.1f)
                            return out.size / 2
                        }
                        override fun totalFrames() = chunks * (out0 / 2).toLong()
                        override fun seekTo(outputFrame: Long) = Unit
                        override fun close() { decoderCloses.incrementAndGet() }
                    }
                }
            }
            val detector = object : DetectionPort {
                override fun detectBpm(samples: FloatArray, sampleRate: Int, minBpm: Double, maxBpm: Double) = 174f
                override fun detectKey(samples: FloatArray, sampleRate: Int): String = "8A"
                override fun computeBeatGrid(bpm: Float, sampleRate: Int, startFrame: Long) =
                    BeatGrid.fromBpm(bpm, sampleRate, startFrame)
                override fun computeWaveformOverview(samples: FloatArray, sampleRate: Int) =
                    floatArrayOf(0.25f, 0.5f, 1f, 0.5f)
                override fun openStructureCapture(sampleRate: Int): StructureCapture? {
                    val signals = captureSignals ?: return null
                    return object : StructureCapture {
                        override fun accept(chunk: FloatArray, frames: Int) = Unit
                        override fun finish(): StructureSignals = signals
                    }
                }
            }
            val tags = object : TagExtractor {
                override fun extract(source: AudioSource) = TagReadResult.Ok(null)
            }
            val writer = object : TagWriter {
                override fun writeAnalysisTags(source: AudioSource, bpm: Float, musicalKey: String?): Boolean = true
                override fun clearBpmTag(source: AudioSource): Boolean = true
            }
            resolver = TrackAnalysisResolver(
                decode, Analyzer(detector), repository, tags, writer, chunkPacingMs = livePacingMs,
            )
        }

        override fun close() = driver.close()

        companion object {
            /** 25 chunks ≈ 2.5 s at the stand-in live pace, ~30 ms when the pace is overridden. */
            const val CHUNKS = 25

            /** The chunk frame count the resolver asks for, mirrored by the fake decoder. */
            private const val out0 = 8_192
        }
    }
}
