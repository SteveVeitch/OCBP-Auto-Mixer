package com.ocbpautomixer.core.analysis

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ocbpautomixer.core.audio.DecodePort
import com.ocbpautomixer.core.audio.TrackDecoder
import com.ocbpautomixer.core.analysis.AnalysisResult
import com.ocbpautomixer.core.analysis.BeatGridDoc
import com.ocbpautomixer.core.analysis.OwnerCueDoc
import com.ocbpautomixer.core.analysis.OwnerGridCalibrationDoc
import com.ocbpautomixer.core.analysis.effectiveGridOf
import com.ocbpautomixer.core.metadata.AnalysisRepository
import com.ocbpautomixer.core.metadata.AudioSource
import com.ocbpautomixer.core.metadata.TagExtractor
import com.ocbpautomixer.core.metadata.TagReadResult
import com.ocbpautomixer.core.metadata.TagWriter
import com.ocbpautomixer.core.metadata.AnalysisRange
import com.ocbpautomixer.core.metadata.TrackTags
import com.ocbpautomixer.core.metadata.db.AppDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.launch

/**
 * Story 2.4: verifies [TrackAnalysisResolver]'s policy (AC-1/AC-2/AC-4/AC-5) with fakes — no real
 * audio decode needed at this layer, matching Story 2.2's [Analyzer] test pattern and Story 2.3's
 * `DeckTest` pattern (fake ports).
 */
class TrackAnalysisResolverTest {

    private fun inMemoryDatabase(): AppDatabase {
        val driver: SqlDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, java.util.Properties())
        AppDatabase.Schema.create(driver)
        return AppDatabase(driver)
    }

    private fun insertTrack(database: AppDatabase, uri: String): Long {
        database.tracksQueries.insertOrIgnore(uri = uri, file_name = "$uri.mp3", title = "Title")
        return database.tracksQueries.trackIdByUri(uri).executeAsOne()
    }

    private class FakeTagExtractor(private val result: TagReadResult) : TagExtractor {
        var callCount = 0
            private set
        override fun extract(source: AudioSource): TagReadResult {
            callCount++
            return result
        }
    }

    private class FakeTagWriter : TagWriter {
        val writes = mutableListOf<Triple<AudioSource, Float, String?>>()
        var returnValue = true
        // Story 5-8: the resolver clears a stale row's BPM tag before re-reading it, so the fake
        // records clears alongside writes and can be told to fail them.
        val clears = mutableListOf<AudioSource>()
        var clearReturnValue = true
        override fun writeAnalysisTags(source: AudioSource, bpm: Float, musicalKey: String?): Boolean {
            writes.add(Triple(source, bpm, musicalKey))
            return returnValue
        }
        override fun clearBpmTag(source: AudioSource): Boolean {
            clears.add(source)
            return clearReturnValue
        }
    }

    private class FakeDetectionPort(private val bpm: Float, private val key: String?) : DetectionPort {
        var callCount = 0
            private set
        override fun detectBpm(samples: FloatArray, sampleRate: Int, minBpm: Double, maxBpm: Double): Float {
            callCount++
            return bpm
        }
        override fun detectKey(samples: FloatArray, sampleRate: Int): String? = key
        override fun computeBeatGrid(bpm: Float, sampleRate: Int, startFrame: Long): BeatGrid =
            BeatGrid(startFrame = startFrame, intervalFrames = 1000L)
        // Story 5-3: a non-null deterministic overview so detection-persisted rows converge (a
        // waveform-less row would escalate forever under the AC-4 backfill gate).
        override fun computeWaveformOverview(samples: FloatArray, sampleRate: Int): FloatArray =
            floatArrayOf(0.25f, 0.5f, 1f, 0.5f)
    }

    /**
     * Story 6-1 (AD-26): a detection port that ALSO exposes a structure capture, like the real
     * `KotlinDetectionPort`. Records the total frames it was fed so a test can prove the WHOLE
     * stream — not just the 60 s sampling window — reached the accumulator.
     */
    private class StructureCapableDetectionPort(
        private val bpm: Float, private val key: String?, private val captured: StructureSignals? = null,
    ) : DetectionPort {
        var acceptedFrames = 0L
            private set
        override fun detectBpm(samples: FloatArray, sampleRate: Int, minBpm: Double, maxBpm: Double): Float = bpm
        override fun detectKey(samples: FloatArray, sampleRate: Int): String? = key
        override fun computeBeatGrid(bpm: Float, sampleRate: Int, startFrame: Long): BeatGrid =
            BeatGrid(startFrame = startFrame, intervalFrames = 1000L)
        override fun computeWaveformOverview(samples: FloatArray, sampleRate: Int): FloatArray =
            floatArrayOf(0.25f, 0.5f, 1f, 0.5f)
        override fun openStructureCapture(sampleRate: Int): StructureCapture = object : StructureCapture {
            override fun accept(chunk: FloatArray, frames: Int) {
                acceptedFrames += frames
            }
            override fun finish(): StructureSignals = captured ?: StructureSignals(
                sampleRate = sampleRate,
                envelopeRateHz = 100,
                energyEnvelope = listOf(1f),
                beatPositions = listOf(0L),
                downbeatCandidates = listOf(0L),
            )
        }
    }

    /**
     * Story 6.2 code review 2026-10-19 (P-5): a structure port that emits a STEADY on-grid beat train
     * long enough to derive a MEASURED grid — [StructureCapableDetectionPort] emits a single beat
     * (below MIN_BEATS), so it only ever exercises the LOW_CONFIDENCE path. Proves the resolver
     * commits a MEASURED grid and honours the measured-grid range guard.
     */
    private class SteadyStructureDetectionPort(
        private val bpm: Float,
        private val key: String?,
        private val beatPositions: List<Long>,
        private val downbeatCandidates: List<Long>,
        private val energyEnvelope: List<Float> = List(beatPositions.size) { 1f },
    ) : DetectionPort {
        override fun detectBpm(samples: FloatArray, sampleRate: Int, minBpm: Double, maxBpm: Double): Float = bpm
        override fun detectKey(samples: FloatArray, sampleRate: Int): String? = key
        override fun computeBeatGrid(bpm: Float, sampleRate: Int, startFrame: Long): BeatGrid =
            BeatGrid(startFrame = startFrame, intervalFrames = 1000L)
        override fun computeWaveformOverview(samples: FloatArray, sampleRate: Int): FloatArray =
            floatArrayOf(0.25f, 0.5f, 1f, 0.5f)
        override fun openStructureCapture(sampleRate: Int): StructureCapture = object : StructureCapture {
            override fun accept(chunk: FloatArray, frames: Int) = Unit
            override fun finish(): StructureSignals = StructureSignals(
                sampleRate = sampleRate,
                envelopeRateHz = 100,
                energyEnvelope = energyEnvelope,
                beatPositions = beatPositions,
                downbeatCandidates = downbeatCandidates,
            )
        }
    }

private class FakeTrackDecoder(private val totalFrames: Int) : TrackDecoder {
    private var delivered = 0
    override fun decodeNextChunk(out: FloatArray): Int {
        val outFrames = out.size / 2
        val remaining = totalFrames - delivered
        if (remaining <= 0) return 0
        val toDeliver = minOf(outFrames, remaining)
        for (i in 0 until toDeliver) {
            out[i * 2] = 0.5f
            out[i * 2 + 1] = 0.5f
        }
        delivered += toDeliver
        return toDeliver
    }
    override fun totalFrames(): Long = totalFrames.toLong()
    override fun seekTo(outputFrame: Long) {
        delivered = outputFrame.toInt().coerceIn(0, totalFrames)
    }
    override fun close() = Unit
}

    private class FakeDecodePort(private val totalFrames: Int = 48_000, private val decodable: Boolean = true) : DecodePort {
        var openCount = 0
            private set
        override fun canDecode(source: AudioSource): Boolean = decodable
        override fun openDecoder(source: AudioSource): TrackDecoder {
            openCount++
            return FakeTrackDecoder(totalFrames)
        }
    }

    /** Roots the regression for the 2026-09-16 diagnosis fix: a corrupt/padded stream tail that makes the REAL decoder throw (JLayer AIOOBE on garbage frames near end-of-stream, observed live) must never abort the verification pass. */
    private class ThrowingTailDecoder(private val framesBeforeThrow: Int) : TrackDecoder {
        private var delivered = 0
        override fun decodeNextChunk(out: FloatArray): Int {
            val outFrames = out.size / 2
            val remaining = framesBeforeThrow - delivered
            if (remaining <= 0) {
                // The stream has delivered everything it will ever deliver; the next call throws,
                // exactly like the real corrupt-tail region does mid-iteration.
                throw ArrayIndexOutOfBoundsException("Index 580 out of bounds for length 580")
            }
            val toDeliver = minOf(outFrames, remaining)
            for (i in 0 until toDeliver) {
                out[i * 2] = 0.25f
                out[i * 2 + 1] = 0.25f
            }
            delivered += toDeliver
            return toDeliver
        }
        override fun totalFrames(): Long = Long.MAX_VALUE
        override fun seekTo(outputFrame: Long) { delivered = outputFrame.toInt() }
        override fun close() = Unit
    }

    /** Fake port that hands out a mid-stream-throwing decoder (see [ThrowingTailDecoder]). */
    private class ThrowingTailDecodePort(private val framesBeforeThrow: Int) : DecodePort {
        override fun canDecode(source: AudioSource): Boolean = true
        override fun openDecoder(source: AudioSource): TrackDecoder = ThrowingTailDecoder(framesBeforeThrow)
    }

    private val source = AudioSource.FilePath(uri = "file:///a.mp3", path = "/a.mp3")

    /**
     * Explicit provenance for tests of already-marked cache rows. Story 7.2 separately exercises
     * legacy rows without this marker; optional absence no longer requires BPM/key re-detection.
     */
    private fun fallbackDoc(
        startFrame: Long = 0L,
        intervalFrames: Long = 22_500L,
    ): List<Byte> = BeatGridDoc.encode(
        BeatGridDoc(startFrame, intervalFrames, 1f, BeatGridDoc.GridSource.BPM_FALLBACK),
    )

    /** A marked low-confidence doc (for rows that carry no derivable grid). */
    private fun lowConfidenceDoc(): List<Byte> = BeatGridDoc.encode(
        BeatGridDoc(0L, 0L, 0f, BeatGridDoc.GridSource.LOW_CONFIDENCE),
    )

    @Test
    fun `AC-4 - a sidecar hit at the current version is instant and never reads the tag or detects`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        analysisRepository.saveAnalysis(trackId, AnalysisResult(AnalysisResult.CURRENT_VERSION, 128f, "8A", null, waveformOverview = listOf(0.25f, 0.5f, 1f, 0.5f), structureFingerprint = StructureSignals.FINGERPRINT, beatGridDoc = fallbackDoc()))
        val tagExtractor = FakeTagExtractor(TagReadResult.Ok(null))
        val detectionPort = FakeDetectionPort(999f, "1A")
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(),
            analyzer = Analyzer(detectionPort),
            analysisRepository = analysisRepository,
            tagExtractor = tagExtractor,
            tagWriter = FakeTagWriter(),
        )

        val resolution = resolver.resolve(trackId, source)

        assertTrue(resolution is TrackAnalysisResolver.Resolution.Instant)
        assertEquals(128f, resolution.result.bpm)
        assertEquals(0, tagExtractor.callCount, "the sidecar-hit path must never touch the tag file")
        assertEquals(0, detectionPort.callCount, "the sidecar-hit path must never run detection")
    }

    @Test
    fun `code review 2026-10-19 - a confident structure capture commits a MEASURED grid to the sidecar`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        // 128 BPM => interval 22500 at 48 kHz; eight steady beats clears MIN_BEATS with a steady run.
        val interval = 22_500L
        val beats = (0 until 8).map { it * interval }
        val port = SteadyStructureDetectionPort(bpm = 128f, key = "8A", beatPositions = beats, downbeatCandidates = emptyList())
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(),
            analyzer = Analyzer(port),
            analysisRepository = analysisRepository,
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = FakeTagWriter(),
        )

        val resolution = resolver.detectAndPersist(trackId, source)

        assertTrue(resolution is TrackAnalysisResolver.Resolution.Detected)
        assertEquals(
            BeatGrid(startFrame = 0L, intervalFrames = interval),
            resolution.result.beatGrid,
            "a MEASURED derivation must BECOME the committed grid (AC-6), not the BPM-downsampled fallback",
        )
        assertEquals(
            BeatGrid(startFrame = 0L, intervalFrames = interval),
            analysisRepository.loadAnalysis(trackId)?.beatGrid,
        )
        assertEquals(
            BeatGridDoc.GridSource.MEASURED,
            BeatGridDoc.decode(analysisRepository.loadAnalysis(trackId)?.beatGridDoc)?.source,
        )
    }

    @Test
    fun `Story 6_5 - a fitted grid more than 2 percent from the detected BPM keeps the committed grid`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        // A steady train at 23 400 frames ≈ 123.08 BPM against a detected 120 BPM: 2.56 % apart, so
        // it clears the 5 % octave gate but fails the tighter 2 % adoption guard (AC-5). The call
        // sites need no change — `derive` returns the fitted values as LOW_CONFIDENCE and both
        // `detectAndPersist` and `promoteIfEligible` already branch on `source == MEASURED`.
        val interval = 23_400L
        val beats = (0 until 8).map { it * interval }
        val port = SteadyStructureDetectionPort(bpm = 120f, key = "8A", beatPositions = beats, downbeatCandidates = emptyList())
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(),
            analyzer = Analyzer(port),
            analysisRepository = analysisRepository,
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = FakeTagWriter(),
        )

        val resolution = resolver.detectAndPersist(trackId, source)

        assertTrue(resolution is TrackAnalysisResolver.Resolution.Detected)
        assertEquals(
            BeatGrid(startFrame = 0L, intervalFrames = 1_000L),
            resolution.result.beatGrid,
            "a guard-rejected fit must keep the committed BPM-downsampled grid",
        )
        val doc = assertNotNull(BeatGridDoc.decode(resolution.result.beatGridDoc))
        assertEquals(BeatGridDoc.GridSource.LOW_CONFIDENCE, doc.source)
        assertEquals(interval, doc.intervalFrames, "the fitted interval is still recorded, never zeroed")
        assertEquals(BeatGridDoc.GridSource.LOW_CONFIDENCE, BeatGridDoc.decode(analysisRepository.loadAnalysis(trackId)?.beatGridDoc)?.source)
    }

    @Test
    fun `code review 2026-10-19 - a range correction never rescales a MEASURED grid`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        val measured = BeatGrid(startFrame = 45_000L, intervalFrames = 22_000L)
        analysisRepository.saveAnalysis(
            trackId,
            AnalysisResult(
                AnalysisResult.CURRENT_VERSION,
                bpm = 256f,
                musicalKey = "8A",
                beatGrid = measured,
                rawBpm = 256f,
                waveformOverview = listOf(0.25f, 0.5f, 1f, 0.5f),
                structureFingerprint = StructureSignals.FINGERPRINT,
                beatGridDoc = BeatGridDoc.encode(BeatGridDoc(45_000L, 22_000L, 1f, BeatGridDoc.GridSource.MEASURED)),
            ),
        )
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(),
            analyzer = Analyzer(FakeDetectionPort(999f, "1A")),
            analysisRepository = analysisRepository,
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = FakeTagWriter(),
            // 256 is out of [80,180] and halves to 128 — a MEASURED grid must survive verbatim.
            analysisRangeProvider = { AnalysisRange.RANGE_80_180 },
        )

        val resolution = resolver.resolve(trackId, source)

        assertTrue(resolution is TrackAnalysisResolver.Resolution.Instant)
        assertEquals(128f, resolution.result.bpm, "the bpm field is range-corrected")
        assertEquals(measured, resolution.result.beatGrid, "the measured spacing is ground truth, never rescaled")
    }

    @Test
    fun `Story 7_2 - a fingerprinted row with no derived doc stays cached regardless of decode support`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        // A 6-1-era row: fingerprint stamped, no derived doc written.
        analysisRepository.saveAnalysis(
            trackId,
            AnalysisResult(AnalysisResult.CURRENT_VERSION, 128f, "8A", BeatGrid.fromBpm(128f, 48_000), waveformOverview = listOf(0.25f, 0.5f, 1f, 0.5f), structureFingerprint = StructureSignals.FINGERPRINT),
        )

        fun resolver(decodable: Boolean) = TrackAnalysisResolver(
            decodePort = FakeDecodePort(decodable = decodable),
            analyzer = Analyzer(FakeDetectionPort(999f, "1A")),
            analysisRepository = analysisRepository,
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = FakeTagWriter(),
        )

        assertTrue(resolver(decodable = true).resolve(trackId, source) is TrackAnalysisResolver.Resolution.Instant,
            "a doc-less fingerprinted row uses optional maintenance, never required re-detection")
        val cached = resolver(decodable = false).resolve(trackId, source)
        assertTrue(cached is TrackAnalysisResolver.Resolution.Instant)
        assertEquals(128f, cached.result.bpm, "an undecodable row keeps serving its cached bpm, never loses it")
    }

    @Test
    fun `Story 2_11 - a CURRENT_VERSION sidecar row with bpm but no grid is backfilled in place without re-detection`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        // The exact legacy shape Story 2.4's tag fast-path wrote: current version, bpm present,
        // grid null (its path never decoded audio, so it could not derive one). Story 5-3 adds the
        // waveform so the row stays in the cache lane (a waveform-less row escalates to
        // detection under the AC-4 gate).
        analysisRepository.saveAnalysis(trackId, AnalysisResult(AnalysisResult.CURRENT_VERSION, 128f, "8A", null, waveformOverview = listOf(0.25f, 0.5f, 1f, 0.5f), structureFingerprint = StructureSignals.FINGERPRINT, beatGridDoc = fallbackDoc()))
        val tagExtractor = FakeTagExtractor(TagReadResult.Ok(null))
        val detectionPort = FakeDetectionPort(999f, "1A")
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(),
            analyzer = Analyzer(detectionPort),
            analysisRepository = analysisRepository,
            tagExtractor = tagExtractor,
            tagWriter = FakeTagWriter(),
        )

        val resolution = resolver.resolve(trackId, source)

        // The derived grid is exactly what the single shared derivation computes at the 48 kHz
        // anchor — identical to what detection would produce for the same BPM.
        assertTrue(resolution is TrackAnalysisResolver.Resolution.Instant)
        assertEquals(BeatGrid(startFrame = 0L, intervalFrames = 22_500L), resolution.result.beatGrid)
        // The backfill was persisted — every later load takes the plain Instant return.
        assertEquals(
            AnalysisResult(
                AnalysisResult.CURRENT_VERSION,
                128f,
                "8A",
                BeatGrid(startFrame = 0L, intervalFrames = 22_500L),
                waveformOverview = listOf(0.25f, 0.5f, 1f, 0.5f),
                structureFingerprint = StructureSignals.FINGERPRINT,
                beatGridDoc = fallbackDoc(),
            ),
            analysisRepository.loadAnalysis(trackId),
        )
        assertEquals(0, tagExtractor.callCount, "the backfill path must never touch the tag file")
        assertEquals(0, detectionPort.callCount, "the backfill path must never run detection")
        assertEquals(AnalysisResult.CURRENT_VERSION, resolution.result.analysisVersion, "no global re-analysis version bump")
    }

    @Test
    fun `Story 2_11 - a CURRENT_VERSION sidecar row already carrying a grid is returned unchanged and never rewritten`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        val alreadyGridded = AnalysisResult(AnalysisResult.CURRENT_VERSION, 174f, "12B", BeatGrid(startFrame = 96_000L, intervalFrames = 16_551L), waveformOverview = listOf(0.25f, 0.5f, 1f, 0.5f), structureFingerprint = StructureSignals.FINGERPRINT, beatGridDoc = fallbackDoc(96_000L, 16_551L))
        analysisRepository.saveAnalysis(trackId, alreadyGridded)
        val tagExtractor = FakeTagExtractor(TagReadResult.Ok(null))
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(),
            analyzer = Analyzer(FakeDetectionPort(999f, "1A")),
            analysisRepository = analysisRepository,
            tagExtractor = tagExtractor,
            tagWriter = FakeTagWriter(),
        )

        val resolution = resolver.resolve(trackId, source)

        assertTrue(resolution is TrackAnalysisResolver.Resolution.Instant)
        assertEquals(alreadyGridded, resolution.result, "a grid-bearing row must round-trip unchanged")
        assertEquals(alreadyGridded, analysisRepository.loadAnalysis(trackId), "no re-derivation, no rewrite")
        assertEquals(0, tagExtractor.callCount)
    }

    @Test
    fun `Story 2_11 - a CURRENT_VERSION sidecar row with no bpm to derive from stays as-is`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        // A track whose BPM genuinely could not be detected (ambient/noise) — nothing to derive a
        // grid from, so the row must be returned unchanged (and never rewritten). Story 5-3: the
        // row still carries a waveform (an empty-but-non-null overview is enough to converge), so
        // "verified unanalyzable" stays Instant instead of escalating forever.
        analysisRepository.saveAnalysis(trackId, AnalysisResult(AnalysisResult.CURRENT_VERSION, null, null, null, waveformOverview = listOf(0.25f, 0.5f, 1f, 0.5f), structureFingerprint = StructureSignals.FINGERPRINT, beatGridDoc = lowConfidenceDoc()))
        val tagExtractor = FakeTagExtractor(TagReadResult.Ok(null))
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(),
            analyzer = Analyzer(FakeDetectionPort(999f, "1A")),
            analysisRepository = analysisRepository,
            tagExtractor = tagExtractor,
            tagWriter = FakeTagWriter(),
        )

        val resolution = resolver.resolve(trackId, source)

        assertTrue(resolution is TrackAnalysisResolver.Resolution.Instant)
        assertEquals(
            AnalysisResult(AnalysisResult.CURRENT_VERSION, null, null, null, waveformOverview = listOf(0.25f, 0.5f, 1f, 0.5f), structureFingerprint = StructureSignals.FINGERPRINT, beatGridDoc = lowConfidenceDoc()),
            resolution.result,
        )
        assertEquals(
            AnalysisResult(AnalysisResult.CURRENT_VERSION, null, null, null, waveformOverview = listOf(0.25f, 0.5f, 1f, 0.5f), structureFingerprint = StructureSignals.FINGERPRINT, beatGridDoc = lowConfidenceDoc()),
            analysisRepository.loadAnalysis(trackId),
        )
        assertEquals(0, tagExtractor.callCount)
    }

    @Test
    fun `Story 2_11 - a CURRENT_VERSION row with an implausible bpm is never backfilled or rewritten`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        // A legacy pre-gate hostile value (e.g. 9999): deriving a grid from it would cement a
        // nonsense interval as authoritative. The same isPlausibleBpm gate the tag path trusts must
        // leave such rows untouched (code review 2026-08-16).
        val hostile = AnalysisResult(AnalysisResult.CURRENT_VERSION, 9999f, "8A", null, waveformOverview = listOf(0.25f, 0.5f, 1f, 0.5f), structureFingerprint = StructureSignals.FINGERPRINT, beatGridDoc = fallbackDoc())
        analysisRepository.saveAnalysis(trackId, hostile)
        val tagExtractor = FakeTagExtractor(TagReadResult.Ok(null))
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(),
            analyzer = Analyzer(FakeDetectionPort(999f, "1A")),
            analysisRepository = analysisRepository,
            tagExtractor = tagExtractor,
            tagWriter = FakeTagWriter(),
        )

        val resolution = resolver.resolve(trackId, source)

        assertTrue(resolution is TrackAnalysisResolver.Resolution.Instant)
        assertEquals(hostile, resolution.result, "an implausible-bpm row must round-trip unchanged")
        assertEquals(hostile, analysisRepository.loadAnalysis(trackId), "no backfill write for an implausible bpm")
        assertEquals(0, tagExtractor.callCount)
    }

    @Test
    fun `AC-1 - a sidecar miss but both bpm and key present in the tag is instant, persists to the sidecar, never detects`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        val tagExtractor = FakeTagExtractor(TagReadResult.Ok(TrackTags(bpm = 128f, musicalKey = "8A")))
        val detectionPort = FakeDetectionPort(999f, "1A")
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(),
            analyzer = Analyzer(detectionPort),
            analysisRepository = analysisRepository,
            tagExtractor = tagExtractor,
            tagWriter = FakeTagWriter(),
        )

        val resolution = resolver.resolve(trackId, source)

        assertTrue(resolution is TrackAnalysisResolver.Resolution.Instant)
        assertEquals(128f, resolution.result.bpm)
        assertEquals("8A", resolution.result.musicalKey)
        // Story 2.11 (Prep B): the tag fast-path now derives the grid via the single shared
        // derivation at the 48 kHz anchor — never null. 60/128 * 48000 = 22500.0 exactly.
        assertEquals(BeatGrid(startFrame = 0L, intervalFrames = 22_500L), resolution.result.beatGrid)
        assertEquals(0, detectionPort.callCount, "AC-1: no detection runs when both tag fields are present")
        assertEquals(
            // Story 2.23 code review (AC-8 decision resolution): the tag-hit path now always
            // records rawBpm (the ground-truth pre-correction value) alongside the corrected bpm.
            // Story 6.2 (AC-4): the tag fast-path also stamps the explicit derived-from-BPM-only
            // marker (GridSource.BPM_FALLBACK) on its BPM-downsampled grid — the doc carries the
            // same start/interval as the grid.
            AnalysisResult(
                AnalysisResult.CURRENT_VERSION,
                128f,
                "8A",
                BeatGrid(startFrame = 0L, intervalFrames = 22_500L),
                rawBpm = 128f,
                beatGridDoc = BeatGridDoc.encode(
                    BeatGridDoc(startFrame = 0L, intervalFrames = 22_500L, confidence = 0f, source = BeatGridDoc.GridSource.BPM_FALLBACK),
                ),
            ),
            analysisRepository.loadAnalysis(trackId),
            "the tag-read result must be cached into the sidecar so the next load takes the faster path",
        )
    }

    @Test
    fun `AC-2 - missing bpm in the tag needs detection`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val tagExtractor = FakeTagExtractor(TagReadResult.Ok(TrackTags(bpm = null, musicalKey = "8A")))
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(),
            analyzer = Analyzer(FakeDetectionPort(128f, "8A")),
            analysisRepository = AnalysisRepository(database),
            tagExtractor = tagExtractor,
            tagWriter = FakeTagWriter(),
        )

        assertEquals(TrackAnalysisResolver.Resolution.NeedsDetection, resolver.resolve(trackId, source))
    }

    @Test
    fun `AC-2 - missing key in the tag needs detection even when bpm is present`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val tagExtractor = FakeTagExtractor(TagReadResult.Ok(TrackTags(bpm = 128f, musicalKey = null)))
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(),
            analyzer = Analyzer(FakeDetectionPort(128f, "8A")),
            analysisRepository = AnalysisRepository(database),
            tagExtractor = tagExtractor,
            tagWriter = FakeTagWriter(),
        )

        assertEquals(TrackAnalysisResolver.Resolution.NeedsDetection, resolver.resolve(trackId, source))
    }

    @Test
    fun `review - an implausible tag bpm (corrupted TBPM) falls through to detection instead of being cached`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val tagExtractor = FakeTagExtractor(TagReadResult.Ok(TrackTags(bpm = 9999f, musicalKey = "8A")))
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(),
            analyzer = Analyzer(FakeDetectionPort(128f, "8A")),
            analysisRepository = AnalysisRepository(database),
            tagExtractor = tagExtractor,
            tagWriter = FakeTagWriter(),
        )

        assertEquals(TrackAnalysisResolver.Resolution.NeedsDetection, resolver.resolve(trackId, source))
    }

    @Test
    fun `review - a non-Camelot tag key (foreign tool's TKEY convention) falls through to detection instead of being cached`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        // "Am" (a standard, non-Camelot key name) must not be trusted as Camelot notation.
        val tagExtractor = FakeTagExtractor(TagReadResult.Ok(TrackTags(bpm = 128f, musicalKey = "Am")))
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(),
            analyzer = Analyzer(FakeDetectionPort(128f, "8A")),
            analysisRepository = AnalysisRepository(database),
            tagExtractor = tagExtractor,
            tagWriter = FakeTagWriter(),
        )

        assertEquals(TrackAnalysisResolver.Resolution.NeedsDetection, resolver.resolve(trackId, source))
    }

    @Test
    fun `review - a valid Camelot tag key with a plausible bpm is still trusted (no false-positive rejection)`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val tagExtractor = FakeTagExtractor(TagReadResult.Ok(TrackTags(bpm = 174f, musicalKey = "12B")))
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(),
            analyzer = Analyzer(FakeDetectionPort(999f, "1A")),
            analysisRepository = AnalysisRepository(database),
            tagExtractor = tagExtractor,
            tagWriter = FakeTagWriter(),
        )

        val resolution = resolver.resolve(trackId, source)
        assertTrue(resolution is TrackAnalysisResolver.Resolution.Instant)
        assertEquals(174f, resolution.result.bpm)
        assertEquals("12B", resolution.result.musicalKey)
    }

    @Test
    fun `AC-3, AC-5 - detectAndPersist runs the single Analyzer lane exactly once, saves the sidecar, writes the tag`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        val tagWriter = FakeTagWriter()
        val detectionPort = FakeDetectionPort(128f, "8A")
        val decodePort = FakeDecodePort(totalFrames = 48_000 * 3)
        val resolver = TrackAnalysisResolver(
            decodePort = decodePort,
            analyzer = Analyzer(detectionPort),
            analysisRepository = analysisRepository,
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = tagWriter,
        )

        val resolution = resolver.detectAndPersist(trackId, source)

        assertTrue(resolution is TrackAnalysisResolver.Resolution.Detected)
        assertEquals(128f, resolution.result.bpm)
        assertEquals(1, detectionPort.callCount, "AC-5: exactly one detection pass, no second ad-hoc pipeline")
        assertEquals(1, decodePort.openCount, "a fresh, independent decoder is opened for sampling")
        assertEquals(128f, analysisRepository.loadAnalysis(trackId)?.bpm, "the sidecar must be updated")
        assertEquals(1, tagWriter.writes.size, "the tag must receive the write-back")
        assertEquals(128f, tagWriter.writes.first().second)
        assertEquals("8A", tagWriter.writes.first().third)
    }

    @Test
    fun `review P1 P4 - incompatible measured anchors degrade and EMPTY recapture invalidates confidence`() = kotlinx.coroutines.runBlocking {
        val database = inMemoryDatabase()
        val id = insertTrack(database, source.uri)
        val repository = AnalysisRepository(database)
        val grid = BeatGrid(0L, 24_000L)
        val prior = AnalysisResult(AnalysisResult.CURRENT_VERSION, 120f, "8A", grid,
            waveformOverview = listOf(0.5f), decodedTotalFrames = 5_856_000L,
            beatGridDoc = fallbackDoc(0L, 24_000L), structureFingerprint = StructureSignals.FINGERPRINT)
        repository.saveAnalysis(id, prior)
        val beats = (0 until 240).map { 48_000L + it * 24_000L }
        val port = SteadyStructureDetectionPort(120f, "8A", beats, listOf(48_000L),
            List(12_200) { if (it % 50 == 0) { if (it < 7_200) 1f else 0.1f } else 0f })
        val resolver = TrackAnalysisResolver(FakeDecodePort(122 * 48_000), Analyzer(port), repository,
            FakeTagExtractor(TagReadResult.Ok(null)), FakeTagWriter(), chunkPacingMs = 0L)
        assertTrue(resolver.refreshStructureIfNeeded(id, source))
        val saved = repository.loadAnalysis(id)!!
        assertEquals(grid, saved.beatGrid, "optional refresh cannot move the live grid")
        assertNull(saved.phraseMapDoc, "an incompatible measured map stays retryable (code review 2026-10-28)")

        val confident = PhraseMapDoc(listOf(
            PhraseMapDoc.PhraseBoundary(0L, 4, PhraseMapDoc.PhraseLabel.INTRO),
            PhraseMapDoc.PhraseBoundary(384_000L, 4, PhraseMapDoc.PhraseLabel.OUTRO)), 0.8f,
            gridStartFrame = 0L, gridIntervalFrames = 24_000L)
        val wrongGrid = confident.copy(gridStartFrame = 48_000L,
            boundaries = confident.boundaries.map { it.copy(startFrame = it.startFrame + 48_000L) })
        repository.updatePhraseMap(id, PhraseMapDoc.encode(wrongGrid))
        assertTrue((resolver.resolve(id, source) as TrackAnalysisResolver.Resolution.Instant).phraseRefreshNeeded,
            "well-formed documents on a different grid must request repair")
        repository.saveAnalysis(id, prior.copy(phraseMapDoc = PhraseMapDoc.encode(confident),
            outroAnatomyDoc = listOf(1, 2)))
        val empty = TrackAnalysisResolver(FakeDecodePort(), Analyzer(StructureCapableDetectionPort(120f, "8A", StructureSignals.EMPTY)),
            repository, FakeTagExtractor(TagReadResult.Ok(null)), FakeTagWriter(), chunkPacingMs = 0L)
        assertTrue(empty.refreshStructureIfNeeded(id, source))
        val marker = PhraseMapDoc.decode(repository.loadAnalysis(id)?.phraseMapDoc)!!
        assertEquals(0f, marker.confidence)
        assertTrue(marker.boundaries.isEmpty())
        assertTrue(!empty.refreshStructureIfNeeded(id, source), "completed EMPTY markers must converge")
    }

    @Test
    fun `review P2 - optional decode releases the single analysis worker for required detection`() = kotlinx.coroutines.runBlocking {
        val database = inMemoryDatabase()
        val optionalId = insertTrack(database, source.uri)
        val requiredSource = AudioSource.FilePath("file:///required.mp3", "/required.mp3")
        val requiredId = insertTrack(database, requiredSource.uri)
        val repository = AnalysisRepository(database)
        repository.saveAnalysis(optionalId, AnalysisResult(AnalysisResult.CURRENT_VERSION, 120f, "8A", BeatGrid.fromBpm(120f, 48_000),
            waveformOverview = listOf(0.5f), beatGridDoc = fallbackDoc(), structureFingerprint = StructureSignals.FINGERPRINT))
        val captureStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val optionalDecode = object : DecodePort {
            override fun canDecode(source: AudioSource) = true
            override fun openDecoder(source: AudioSource): TrackDecoder {
                captureStarted.complete(Unit)
                return FakeTrackDecoder(48_000 * 60)
            }
        }
        val optional = TrackAnalysisResolver(optionalDecode, Analyzer(StructureCapableDetectionPort(120f, "8A")),
            repository, FakeTagExtractor(TagReadResult.Ok(null)), FakeTagWriter(), chunkPacingMs = 50L)
        val required = TrackAnalysisResolver(FakeDecodePort(4800), Analyzer(FakeDetectionPort(128f, "8A")),
            repository, FakeTagExtractor(TagReadResult.Ok(null)), FakeTagWriter(), chunkPacingMs = 0L)
        val job = launch(com.ocbpautomixer.core.core.ANALYSIS_DISPATCHER) { optional.refreshStructureIfNeeded(optionalId, source) }
        try {
            kotlinx.coroutines.withTimeout(2000L) {
                captureStarted.await()
                val detected = kotlinx.coroutines.withContext(com.ocbpautomixer.core.core.ANALYSIS_DISPATCHER) {
                    required.detectAndPersist(requiredId, requiredSource)
                }
                assertTrue(detected is TrackAnalysisResolver.Resolution.Detected)
                assertTrue(job.isActive, "required detection completes before the optional whole-track pass")
            }
        } finally {
            job.cancel()
            job.join()
        }
    }

    @Test
    fun `Story 6_4 - background phrase refresh upgrades cached rows and invalidates stale confident maps`() = kotlinx.coroutines.runBlocking {
        val database = inMemoryDatabase()
        val id = insertTrack(database, source.uri)
        val repository = AnalysisRepository(database)
        val interval = 24_000L
        val beats = (0 until 320).map { it * interval }
        val envelope = List(16000) { cell -> if (cell % 50 == 0) listOf(0.1f, 0.5f, 0.2f, 1f, 0.1f)[cell / 3200] else 0f }
        val prior = AnalysisResult(AnalysisResult.CURRENT_VERSION, 120f, "8A", BeatGrid.fromBpm(120f, 48_000),
            waveformOverview = listOf(0.5f), decodedTotalFrames = 7_680_000L,
            beatGridDoc = fallbackDoc(0L, interval), structureFingerprint = StructureSignals.FINGERPRINT,
            outroAnatomyDoc = OutroAnatomyDoc.encode(OutroAnatomyDoc(OutroAnatomyDoc.OutroClassification.UNEVEN, 7_000_000L, 0.5f)))
        repository.saveAnalysis(id, prior)
        val writer = FakeTagWriter()
        val port = SteadyStructureDetectionPort(999f, "1A", beats, listOf(0L), envelope)
        val decode = FakeDecodePort(160 * 48_000)
        val resolver = TrackAnalysisResolver(decode, Analyzer(port), repository, FakeTagExtractor(TagReadResult.Ok(null)), writer, chunkPacingMs = 0L)
        val instant = resolver.resolve(id, source) as TrackAnalysisResolver.Resolution.Instant
        assertTrue(instant.phraseRefreshNeeded)
        assertTrue(resolver.refreshStructureIfNeeded(id, source))
        val saved = repository.loadAnalysis(id)!!
        val phrase = PhraseMapDoc.decode(saved.phraseMapDoc)!!
        assertTrue(phrase.confidence >= PhraseDerivation.MIN_CONFIDENCE)
        assertEquals(PhraseMapDoc.PhraseLabel.OUTRO, phrase.boundaries.last().label)
        assertEquals(prior.copy(phraseMapDoc = saved.phraseMapDoc, outroAnatomyDoc = saved.outroAnatomyDoc,
            suggestCandidatesDoc = saved.suggestCandidatesDoc), saved)
        val exit = OutroAnatomyDoc.decode(saved.outroAnatomyDoc)!!
        assertTrue(phrase.boundaries.any { it.startFrame == exit.mixOutPointFrame })
        assertTrue(!resolver.refreshStructureIfNeeded(id, source))
        assertEquals(1, decode.openCount)
        assertTrue(writer.writes.isEmpty())
        assertTrue(writer.clears.isEmpty())

        for (bad in listOf(listOf<Byte>(1, 2), PhraseMapDoc.encode(phrase.copy(derivationFingerprint = "phrase/old")))) {
            repository.updatePhraseMap(id, bad)
            assertTrue((resolver.resolve(id, source) as TrackAnalysisResolver.Resolution.Instant).phraseRefreshNeeded)
            assertTrue(resolver.refreshStructureIfNeeded(id, source))
            assertEquals(phrase, PhraseMapDoc.decode(repository.loadAnalysis(id)?.phraseMapDoc))
        }

        // A completed low-confidence capture must overwrite, not merge-preserve, the old map.
        val weak = TrackAnalysisResolver(FakeDecodePort(48_000), Analyzer(StructureCapableDetectionPort(120f, "8A")),
            repository, FakeTagExtractor(TagReadResult.Ok(null)), writer, chunkPacingMs = 0L)
        assertTrue(weak.detectAndPersist(id, source) is TrackAnalysisResolver.Resolution.Detected)
        val marker = PhraseMapDoc.decode(repository.loadAnalysis(id)?.phraseMapDoc)!!
        assertTrue(marker.boundaries.isEmpty() && marker.confidence == 0f)
        assertTrue(!(weak.resolve(id, source) as TrackAnalysisResolver.Resolution.Instant).phraseRefreshNeeded)
    }

    @Test
    fun `P1 P4 - cached outro absence corruption and staleness refresh without altering MVP or tags`() {
        for (oldDoc in listOf<List<Byte>?>(null, listOf(1, 2), OutroAnatomyDoc.encode(
            OutroAnatomyDoc(OutroAnatomyDoc.OutroClassification.UNEVEN, 1L, 0.9f, "outro/old"),
        ))) {
            val database = inMemoryDatabase()
            val trackId = insertTrack(database, source.uri)
            val repository = AnalysisRepository(database)
            val prior = AnalysisResult(
                AnalysisResult.CURRENT_VERSION, 120f, "8A", BeatGrid.fromBpm(120f, 48_000),
                waveformOverview = listOf(0.2f), rawBpm = 120f, decodedTotalFrames = 5_760_000L,
                structureFingerprint = StructureSignals.FINGERPRINT, beatGridDoc = fallbackDoc(0L, 24_000L),
                outroAnatomyDoc = oldDoc,
            )
            repository.saveAnalysis(trackId, prior)
            val beats = (0 until 240).map { it * 24_000L }
            val port = SteadyStructureDetectionPort(999f, "1A", beats, beats.filterIndexed { i, _ -> i % 4 == 0 },
                List(12_000) { if (it % 50 == 0) { if (it < 7_200) 1f else 0.1f } else 0f })
            val writer = FakeTagWriter()
            val extractor = FakeTagExtractor(TagReadResult.Ok(null))
            val decode = FakeDecodePort(120 * 48_000)
            val resolver = TrackAnalysisResolver(decode, Analyzer(port), repository, extractor, writer, chunkPacingMs = 0L)
            val instant = resolver.resolve(trackId, source)
            assertTrue(instant is TrackAnalysisResolver.Resolution.Instant)
            assertEquals(120f, instant.result.bpm)
            assertEquals(0, decode.openCount, "resolve must return cached MVP data without capture")
            assertTrue(instant.outroRefreshNeeded)
            assertTrue(resolver.refreshOutroIfNeeded(trackId, source))
            val saved = repository.loadAnalysis(trackId)!!
            val doc = OutroAnatomyDoc.decode(saved.outroAnatomyDoc)!!
            assertEquals(72L * 48_000L, doc.mixOutPointFrame, "same 60%-body/40%-stripped shape with enough precision evidence")
            assertEquals(prior.copy(outroAnatomyDoc = saved.outroAnatomyDoc,
                suggestCandidatesDoc = saved.suggestCandidatesDoc), saved)
            assertTrue(writer.writes.isEmpty())
            assertTrue(writer.clears.isEmpty())
            assertEquals(0, extractor.callCount)
            assertTrue(!(resolver.resolve(trackId, source) as TrackAnalysisResolver.Resolution.Instant).outroRefreshNeeded)
            assertTrue(!resolver.refreshOutroIfNeeded(trackId, source))
            assertEquals(1, decode.openCount, "fresh doc must not decode again")
        }
    }

    @Test
    fun `Story 6_3 - outro derivation persists source frames and leaves tags and analysis version unchanged`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val repository = AnalysisRepository(database)
        val writer = FakeTagWriter()
        val beats = (0 until 240).map { it * 24_000L }
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(totalFrames = 120 * 48_000),
            analyzer = Analyzer(SteadyStructureDetectionPort(
                120f, "8A", beats, beats.filterIndexed { i, _ -> i % 4 == 0 },
                List(12_000) { if (it < 7_200) 1f else 0.1f },
            )),
            analysisRepository = repository,
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = writer,
            chunkPacingMs = 0L,
        )
        val resolution = resolver.detectAndPersist(trackId, source)
        assertTrue(resolution is TrackAnalysisResolver.Resolution.Detected)
        val saved = repository.loadAnalysis(trackId)!!
        val outro = OutroAnatomyDoc.decode(saved.outroAnatomyDoc)!!
        assertEquals(OutroAnatomyDoc.OutroClassification.DJ_FRIENDLY, outro.classification)
        assertEquals(72L * 48_000L, outro.mixOutPointFrame, "source-frame exit on the scaled, sufficiently long fixture")
        assertEquals(OutroAnatomyDoc.FINGERPRINT, outro.derivationFingerprint)
        assertEquals(AnalysisResult.CURRENT_VERSION, saved.analysisVersion)
        assertEquals(120f, saved.bpm)
        assertEquals("8A", saved.musicalKey)
        assertEquals(1, writer.writes.size)
        assertEquals(source, writer.writes.single().first)
        assertEquals(120f, writer.writes.single().second)
        assertEquals("8A", writer.writes.single().third)
        assertTrue(writer.clears.isEmpty())
        assertTrue(resolver.resolve(trackId, source) is TrackAnalysisResolver.Resolution.Instant)
    }

    @Test
    fun `Story 6_1 - detectAndPersist stamps the structure fingerprint and feeds the whole stream to the capture (AD-26)`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        val detectionPort = StructureCapableDetectionPort(128f, "8A")
        // 75 s of audio @ 48 kHz — past the 60 s sampling window, so the drain loop runs and the
        // capture must be fed there too (not only during the windowed phase).
        val longTrackFrames = 3_600_000
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(totalFrames = longTrackFrames),
            analyzer = Analyzer(detectionPort),
            analysisRepository = analysisRepository,
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = FakeTagWriter(),
            chunkPacingMs = 0L,
        )

        val resolution = resolver.detectAndPersist(trackId, source)

        assertTrue(resolution is TrackAnalysisResolver.Resolution.Detected)
        val outro = OutroAnatomyDoc.decode(analysisRepository.loadAnalysis(trackId)?.outroAnatomyDoc)!!
        assertTrue(outro.confidence < OutroDerivation.MIN_CONFIDENCE)
        assertEquals(
            StructureSignals.FINGERPRINT,
            analysisRepository.loadAnalysis(trackId)?.structureFingerprint,
            "a structure-capable port records its derivation fingerprint on the persisted row",
        )
        assertEquals(
            StructureSignals.FINGERPRINT,
            resolution.result.structureFingerprint,
            "the returned resolution carries the same stamp as the persisted row",
        )
        assertEquals(
            longTrackFrames.toLong(),
            detectionPort.acceptedFrames,
            "the capture must see the WHOLE stream - the 60 s window plus the drain pass",
        )
    }

    @Test
    fun `Story 6_1 - a port with no structure capture leaves the fingerprint null - the persisted row is unchanged`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(totalFrames = 48_000 * 3),
            analyzer = Analyzer(FakeDetectionPort(128f, "8A")),
            analysisRepository = analysisRepository,
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = FakeTagWriter(),
        )

        val resolution = resolver.detectAndPersist(trackId, source)

        assertTrue(resolution is TrackAnalysisResolver.Resolution.Detected)
        assertNull(analysisRepository.loadAnalysis(trackId)?.structureFingerprint, "a non-structure port must never stamp a fingerprint")
        assertNull(resolution.result.structureFingerprint)
    }

    @Test
    fun `AC-3 - a tag write-back failure never fails detectAndPersist - sidecar write still lands`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        val tagWriter = FakeTagWriter().apply { returnValue = false }
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(totalFrames = 48_000 * 3),
            analyzer = Analyzer(FakeDetectionPort(128f, "8A")),
            analysisRepository = analysisRepository,
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = tagWriter,
        )

        val resolution = resolver.detectAndPersist(trackId, source)

        assertTrue(resolution is TrackAnalysisResolver.Resolution.Detected)
        assertEquals(128f, analysisRepository.loadAnalysis(trackId)?.bpm)
    }

    @Test
    fun `diagnosis fix 2026-09-15 - a track longer than the sampling window records its full-stream decoded length`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        // 75 s of audio @ 48 kHz — well past the 60 s sampling window, forcing the drain pass.
        val longTrackFrames = 3_600_000
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(totalFrames = longTrackFrames),
            analyzer = Analyzer(FakeDetectionPort(128f, "8A")),
            analysisRepository = analysisRepository,
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = FakeTagWriter(),
            // Zero out the real 50 ms inter-chunk pacing: exercising a full-stream verification
            // pass at the production pace would stall the suite for a minute per long track.
            chunkPacingMs = 0L,
        )

        val resolution = resolver.detectAndPersist(trackId, source)

        assertTrue(resolution is TrackAnalysisResolver.Resolution.Detected)
        assertEquals(
            longTrackFrames.toLong(), resolution.result.decodedTotalFrames,
            "the detected result must carry the total frames decoded to genuine end-of-stream",
        )
        assertEquals(
            longTrackFrames.toLong(), analysisRepository.loadAnalysis(trackId)?.decodedTotalFrames,
            "the verified length must be persisted into the sidecar for the planner",
        )
    }

    @Test
    fun `diagnosis fix 2026-09-15 - a short track ending inside the sampling window still records its full length`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        // A 3-second clip: the sampling loop reaches end-of-stream itself and the drain pass is a
        // no-op — the length must still equal everything the one decode session delivered.
        val shortTrackFrames = 48_000 * 3
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(totalFrames = shortTrackFrames),
            analyzer = Analyzer(FakeDetectionPort(128f, "8A")),
            analysisRepository = analysisRepository,
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = FakeTagWriter(),
            chunkPacingMs = 0L,
        )

        val resolution = resolver.detectAndPersist(trackId, source)

        assertTrue(resolution is TrackAnalysisResolver.Resolution.Detected)
        assertEquals(shortTrackFrames.toLong(), resolution.result.decodedTotalFrames)
    }

    @Test
    fun `diagnosis fix 2026-09-15 - instant tag and sidecar hits never decode, so they carry no verified length`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        analysisRepository.saveAnalysis(
            trackId,
            AnalysisResult(
                AnalysisResult.CURRENT_VERSION,
                128f,
                "8A",
                BeatGrid.fromBpm(128f, 48_000),
                waveformOverview = listOf(0.25f, 0.5f, 1f, 0.5f),
                structureFingerprint = StructureSignals.FINGERPRINT,
                beatGridDoc = fallbackDoc(0L, 22_500L),
            ),
        )
        val detectionPort = FakeDetectionPort(999f, "1A")
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(),
            analyzer = Analyzer(detectionPort),
            analysisRepository = analysisRepository,
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = FakeTagWriter(),
        )

        val resolution = resolver.resolve(trackId, source)

        assertTrue(resolution is TrackAnalysisResolver.Resolution.Instant)
        assertEquals(null, resolution.result.decodedTotalFrames, "fast paths never decode, so nothing is verified")
        assertEquals(0, detectionPort.callCount)
    }

    @Test
    fun `diagnosis fix 2026-09-15 - verifyDecodedLength measures the full stream without any BPM or key detection`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        analysisRepository.saveAnalysis(trackId, AnalysisResult(AnalysisResult.CURRENT_VERSION, 128f, "8A", null))
        val detectionPort = FakeDetectionPort(999f, "1A")
        val tagExtractor = FakeTagExtractor(TagReadResult.Ok(null))
        val decodePort = FakeDecodePort(totalFrames = 48_000 * 3)
        val resolver = TrackAnalysisResolver(
            decodePort = decodePort,
            analyzer = Analyzer(detectionPort),
            analysisRepository = analysisRepository,
            tagExtractor = tagExtractor,
            tagWriter = FakeTagWriter(),
        )

        val verified = resolver.verifyDecodedLength(source)

        assertEquals(48_000L * 3L, verified, "the verify pass must count every frame decoded to end-of-stream")
        assertEquals(0, detectionPort.callCount, "verification is decode-only - BPM/key detection must not run")
        assertEquals(0, tagExtractor.callCount, "verification must not touch the tag file")
        assertEquals(1, decodePort.openCount, "one fresh decode session for the verification pass")
    }

    @Test
    fun `diagnosis fix 2026-09-16 - verifyDecodedLength records the last decodable frame when the tail throws instead of aborting`() {
        // Real VBR files can carry a corrupt/padded tail that makes the decoder throw (JLayer
        // AIOOBE) — before this fix the exception escaped this method, the scan treated the track
        // as unverified, and the whole length-probe pass silently did nothing for it. The verified
        // length must instead be the last frame the stream genuinely decoded (a SAFE ceiling: the
        // planner never schedules past it), and the method never throws.
        val framesBeforeThrow = 48_000L * 3L / 2L // a 1.5-track: decoded fine, then the tail blows up
        val resolver = TrackAnalysisResolver(
            decodePort = ThrowingTailDecodePort(framesBeforeThrow.toInt()),
            analyzer = Analyzer(FakeDetectionPort(128f, "8A")),
            analysisRepository = AnalysisRepository(inMemoryDatabase()),
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = FakeTagWriter(),
        )

        val verified = resolver.verifyDecodedLength(source)

        assertEquals(framesBeforeThrow, verified, "the pass must stop at the last good frame and return it, not null")
    }

    @Test
    fun `diagnosis fix 2026-09-16 - verifyDecodedLength still fails closed when the very first chunk throws`() {
        val resolver = TrackAnalysisResolver(
            decodePort = ThrowingTailDecodePort(framesBeforeThrow = 0),
            analyzer = Analyzer(FakeDetectionPort(128f, "8A")),
            analysisRepository = AnalysisRepository(inMemoryDatabase()),
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = FakeTagWriter(),
        )

        assertEquals(null, resolver.verifyDecodedLength(source), "an immediately-undecodable stream stays fail-closed null")
    }

    @Test
    fun `diagnosis fix 2026-09-15 - verifyDecodedLength fails closed when the track cannot be decoded`() {
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(decodable = false),
            analyzer = Analyzer(FakeDetectionPort(128f, "8A")),
            analysisRepository = AnalysisRepository(inMemoryDatabase()),
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = FakeTagWriter(),
        )

        assertEquals(null, resolver.verifyDecodedLength(source), "an undecodable source must yield null, never throw")
    }

    @Test
    fun `session-2 fix - detectAndPersist survives a mid-stream decoder throw and still converges`() {
        // Session-2 regression: a corrupt/padded VBR tail that makes the REAL decoder throw (the
        // same JLayer AIOOBE class verifyDecodedLength already guards) used to escape
        // sampleForAnalysis into detectAndPersist's outer catch, returning Failed and persisting
        // NOTHING — so the row stayed CURRENT_VERSION+waveform-null and the Story 5-3 backfill
        // gate escalated it on every later load/scan forever (observed live on Moulin Rouge while
        // Castles converged). 90 s of decodable audio = the full 60 s sampling window plus 30 s of
        // drain before the tail blows up, exercising both guarded loops end to end.
        val framesBeforeThrow = 48_000 * 90
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        val resolver = TrackAnalysisResolver(
            decodePort = ThrowingTailDecodePort(framesBeforeThrow),
            analyzer = Analyzer(FakeDetectionPort(128f, "8A")),
            analysisRepository = analysisRepository,
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = FakeTagWriter(),
            chunkPacingMs = 0L, // the scan runs zero-paced; keep the unit test fast too
        )

        val resolution = resolver.detectAndPersist(trackId, source)

        assertTrue(resolution is TrackAnalysisResolver.Resolution.Detected, "a tail throw must terminate at the last good chunk, never fail the whole pass")
        assertEquals(128f, resolution.result.bpm)
        assertEquals(framesBeforeThrow.toLong(), resolution.result.decodedTotalFrames, "the pass counts exactly the stream's genuinely decodable frames")
        val stored = analysisRepository.loadAnalysis(trackId)
        assertTrue(stored != null && !stored.waveformOverview.isNullOrEmpty(), "the row must be persisted WITH its waveform so the 5-3 gate stops escalating it")
    }

    @Test
    fun `session-2 fix - detectAndPersist still fails closed when the very first chunk throws`() {
        val resolver = TrackAnalysisResolver(
            decodePort = ThrowingTailDecodePort(framesBeforeThrow = 0),
            analyzer = Analyzer(FakeDetectionPort(128f, "8A")),
            analysisRepository = AnalysisRepository(inMemoryDatabase()),
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = FakeTagWriter(),
            chunkPacingMs = 0L,
        )

        assertEquals(TrackAnalysisResolver.Resolution.Failed, resolver.detectAndPersist(1L, source), "an immediately-undecodable stream stays fail-closed Failed")
    }

    @Test
    fun `session-2 fix - detectAndPersist returns Failed when the sidecar write does not commit`() {
        // Session-2 regression: a swallowed saveAnalysis returned Detected even though nothing was
        // persisted — the scan's analyzedCount and the load lane claimed success for rows that
        // re-detected (and possibly failed) on every later load/scan. A detection is a success only
        // when its write actually committed, so a failing sidecar write must surface as Failed.
        val driver: SqlDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, java.util.Properties())
        AppDatabase.Schema.create(driver)
        // Simulate a dead sidecar store: the analysis table is gone, so the save throws (pattern
        // from MigrationTest's raw-SQL-on-a-trapped-driver approach).
        driver.execute(null, "DROP TABLE IF EXISTS analysis", 0)
        val database = AppDatabase(driver)
        val trackId = insertTrack(database, source.uri)
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(),
            analyzer = Analyzer(FakeDetectionPort(128f, "8A")),
            analysisRepository = AnalysisRepository(database),
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = FakeTagWriter(),
            chunkPacingMs = 0L,
        )

        assertEquals(TrackAnalysisResolver.Resolution.Failed, resolver.detectAndPersist(trackId, source), "a detection whose write fails is not a success")
    }

    @Test
    fun `a source that cannot be decoded fails closed rather than throwing`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(decodable = false),
            analyzer = Analyzer(FakeDetectionPort(128f, "8A")),
            analysisRepository = AnalysisRepository(database),
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = FakeTagWriter(),
        )

        assertEquals(TrackAnalysisResolver.Resolution.Failed, resolver.detectAndPersist(trackId, source))
    }

    @Test
    fun `a track that could not be reliably bpm-detected still counts as analyzed - no infinite re-detection`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        // bpm <= 0f -> Analyzer.analyze converts it to a null bpm (Story 2.2 behavior).
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(totalFrames = 48_000 * 3),
            analyzer = Analyzer(StructureCapableDetectionPort(0f, null)),
            analysisRepository = analysisRepository,
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = FakeTagWriter(),
        )

        resolver.detectAndPersist(trackId, source)
        // A second resolve() call must see this as "already analyzed," not re-trigger detection.
        val second = resolver.resolve(trackId, source)

        assertTrue(second is TrackAnalysisResolver.Resolution.Instant)
    }

    @Test
    fun `review - detectAndPersist fails closed even on a non-Exception Throwable (e_g_ an Error)`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val decodePort = object : DecodePort {
            override fun canDecode(source: AudioSource): Boolean = true
            override fun openDecoder(source: AudioSource): TrackDecoder = throw OutOfMemoryError("simulated")
        }
        val resolver = TrackAnalysisResolver(
            decodePort = decodePort,
            analyzer = Analyzer(FakeDetectionPort(128f, "8A")),
            analysisRepository = AnalysisRepository(database),
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = FakeTagWriter(),
        )

        // Must never propagate the Error - always returns Failed (this method's own "never throws" contract).
        assertEquals(TrackAnalysisResolver.Resolution.Failed, resolver.detectAndPersist(trackId, source))
    }

    @Test
    fun `review - a detected bpm that is implausible is never written to the tag`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val tagWriter = FakeTagWriter()
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(totalFrames = 48_000 * 3),
            analyzer = Analyzer(FakeDetectionPort(9999f, "8A")),
            analysisRepository = AnalysisRepository(database),
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = tagWriter,
        )

        resolver.detectAndPersist(trackId, source)

        assertTrue(tagWriter.writes.isEmpty(), "an implausible detected bpm must never reach the tag writer")
    }

    @Test
    fun `Story 2_23 - tag-hit with an out-of-range bpm is folded into the selected range, cached, and written back once`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        val tagExtractor = FakeTagExtractor(TagReadResult.Ok(TrackTags(bpm = 39f, musicalKey = "8A")))
        val tagWriter = FakeTagWriter()
        val detectionPort = FakeDetectionPort(999f, "1A")
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(),
            analyzer = Analyzer(detectionPort),
            analysisRepository = analysisRepository,
            tagExtractor = tagExtractor,
            tagWriter = tagWriter,
            analysisRangeProvider = { AnalysisRange.RANGE_80_180 },
        )

        val resolution = resolver.resolve(trackId, source)

        assertTrue(resolution is TrackAnalysisResolver.Resolution.Instant)
        // Story 2.23's worked example: 39 -> 39*2=78 (still below the 80 floor) -> 78*2=156 in [80,180].
        assertEquals(156f, resolution.result.bpm)
        assertEquals("8A", resolution.result.musicalKey)
        // Grid regenerated from the corrected BPM via the single shared derivation (48 kHz anchor).
        assertEquals(BeatGrid(startFrame = 0L, intervalFrames = 18_462L), resolution.result.beatGrid)
        assertEquals(0, detectionPort.callCount, "the tag fast-path must never run detection")
        // The corrected value is persisted to the sidecar AND written back to the tag exactly once.
        assertEquals(156f, analysisRepository.loadAnalysis(trackId)?.bpm)
        assertEquals(1, tagWriter.writes.size)
        assertEquals(156f, tagWriter.writes.first().second)
        assertEquals("8A", tagWriter.writes.first().third)
    }

    @Test
    fun `Story 2_23 - detectAndPersist corrects an out-of-band detected bpm into the selected range, sidecar + tag`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        val tagWriter = FakeTagWriter()
        val detectionPort = FakeDetectionPort(39f, "8A")
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(totalFrames = 48_000 * 3),
            analyzer = Analyzer(detectionPort),
            analysisRepository = analysisRepository,
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = tagWriter,
            analysisRangeProvider = { AnalysisRange.RANGE_80_180 },
        )

        val resolution = resolver.detectAndPersist(trackId, source)

        assertTrue(resolution is TrackAnalysisResolver.Resolution.Detected)
        assertEquals(156f, resolution.result.bpm)
        assertEquals(BeatGrid(startFrame = 0L, intervalFrames = 18_462L), resolution.result.beatGrid)
        assertEquals(156f, analysisRepository.loadAnalysis(trackId)?.bpm, "the sidecar must hold the corrected value")
        assertEquals(1, tagWriter.writes.size, "the tag must receive the corrected write-back")
        assertEquals(156f, tagWriter.writes.first().second)
    }

    @Test
    fun `Story 2_23 - an in-range tagged bpm is left unchanged and never written back`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        val tagExtractor = FakeTagExtractor(TagReadResult.Ok(TrackTags(bpm = 128f, musicalKey = "8A")))
        val tagWriter = FakeTagWriter()
        val detectionPort = FakeDetectionPort(999f, "1A")
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(),
            analyzer = Analyzer(detectionPort),
            analysisRepository = analysisRepository,
            tagExtractor = tagExtractor,
            tagWriter = tagWriter,
            analysisRangeProvider = { AnalysisRange.RANGE_80_180 },
        )

        val resolution = resolver.resolve(trackId, source)

        assertTrue(resolution is TrackAnalysisResolver.Resolution.Instant)
        assertEquals(128f, resolution.result.bpm, "an in-range value must round-trip byte-for-byte unchanged")
        assertTrue(tagWriter.writes.isEmpty(), "an in-range tagged bpm must not trigger a write-back")
        assertEquals(128f, analysisRepository.loadAnalysis(trackId)?.bpm)
        assertEquals(0, detectionPort.callCount)
    }

    @Test
    fun `Story 2_23 - RANGE_0_100 folds a halved value down into its band`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(),
            analyzer = Analyzer(FakeDetectionPort(999f, "1A")),
            analysisRepository = AnalysisRepository(database),
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(TrackTags(bpm = 160f, musicalKey = "8A"))),
            tagWriter = FakeTagWriter(),
            analysisRangeProvider = { AnalysisRange.RANGE_0_100 },
        )

        val resolution = resolver.resolve(trackId, source)

        assertTrue(resolution is TrackAnalysisResolver.Resolution.Instant)
        // 160 > 100 -> halve -> 80, in [0,100].
        assertEquals(80f, resolution.result.bpm)
    }

    @Test
    fun `Story 2_23 - RANGE_100_200 folds a doubled value up into its band`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(),
            analyzer = Analyzer(FakeDetectionPort(999f, "1A")),
            analysisRepository = AnalysisRepository(database),
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(TrackTags(bpm = 50f, musicalKey = "8A"))),
            tagWriter = FakeTagWriter(),
            analysisRangeProvider = { AnalysisRange.RANGE_100_200 },
        )

        val resolution = resolver.resolve(trackId, source)

        assertTrue(resolution is TrackAnalysisResolver.Resolution.Instant)
        // 50 < 100 -> double -> 100, in [100,200].
        assertEquals(100f, resolution.result.bpm)
    }

    @Test
    fun `code review 2026-09-02 (AC-8) - a sidecar-hit re-corrects against a newly-selected range using the persisted rawBpm`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        // Simulates a row already corrected under RANGE_0_100 (raw 160 -> halved to 80) before the
        // user switched ranges. The sentinel 999L grid makes "did this actually get recomputed"
        // unambiguous in the assertions below.
        analysisRepository.saveAnalysis(
            trackId,
            AnalysisResult(
                AnalysisResult.CURRENT_VERSION,
                bpm = 80f,
                musicalKey = "8A",
                beatGrid =                 BeatGrid(startFrame = 999L, intervalFrames = 999L),
                rawBpm = 160f,
                waveformOverview = listOf(0.25f, 0.5f, 1f, 0.5f),
                structureFingerprint = StructureSignals.FINGERPRINT,
                beatGridDoc = fallbackDoc(999L, 999L),
            ),
        )
        val tagWriter = FakeTagWriter()
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(),
            analyzer = Analyzer(FakeDetectionPort(999f, "1A")),
            analysisRepository = analysisRepository,
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = tagWriter,
            // The user has since switched to RANGE_100_200 - 160 (the ground truth) already sits
            // inside [100,200], so no halving is needed under this range.
            analysisRangeProvider = { AnalysisRange.RANGE_100_200 },
        )

        val resolution = resolver.resolve(trackId, source)

        assertTrue(resolution is TrackAnalysisResolver.Resolution.Instant)
        assertEquals(160f, resolution.result.bpm, "re-corrected from the persisted rawBpm=160, not re-derived from the stale bpm=80")
        // Story 3.10 F2: the sentinel 999-phase grid is now PRESERVED and rescaled to the corrected
        // interval, not dropped to sample 0 — round(999 * 18000/999) = 18000 (the sentinel's
        // absurd interval ratio makes the "recomputed, phase preserved" unambiguously visible).
        assertEquals(
            BeatGrid.fromBpm(160f, 48_000, startFrame = 18_000L),
            resolution.result.beatGrid,
            "the range re-correction must rescale the grid phase, never reset it to 0",
        )
        assertEquals(160f, analysisRepository.loadAnalysis(trackId)?.bpm, "the sidecar must hold the re-corrected value")
        assertEquals(1, tagWriter.writes.size, "the re-correction must also write back to the tag, matching the tag-hit/detect paths")
        assertEquals(160f, tagWriter.writes.first().second)
    }

    @Test
    fun `code review 2026-09-02 (AC-8) - a sidecar-hit under an unchanged range makes no redundant save or tag write`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        analysisRepository.saveAnalysis(
            trackId,
            AnalysisResult(
                AnalysisResult.CURRENT_VERSION,
                bpm = 156f,
                musicalKey = "8A",
                beatGrid =                 BeatGrid.fromBpm(156f, 48_000),
                rawBpm = 39f,
                waveformOverview = listOf(0.25f, 0.5f, 1f, 0.5f),
                structureFingerprint = StructureSignals.FINGERPRINT,
                beatGridDoc = fallbackDoc(),
            ),
        )
        val tagWriter = FakeTagWriter()
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(),
            analyzer = Analyzer(FakeDetectionPort(999f, "1A")),
            analysisRepository = analysisRepository,
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = tagWriter,
            // The same range the row was already corrected under - 39 -> 156 again, unchanged.
            analysisRangeProvider = { AnalysisRange.RANGE_80_180 },
        )

        val resolution = resolver.resolve(trackId, source)

        assertTrue(resolution is TrackAnalysisResolver.Resolution.Instant)
        assertEquals(156f, resolution.result.bpm)
        assertTrue(tagWriter.writes.isEmpty(), "an unchanged range must not trigger a redundant tag write")
    }

    @Test
    fun `Story 3_10 F2 - a range re-correction rescales the cached grid's measured phase, never re-anchors to sample 0`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        // Row corrected under RANGE_0_100 (raw 160 -> halved to 80); its grid carries the REAL
        // measured phase collected at detection time — 45000 frames in at 80 BPM (interval 36000).
        analysisRepository.saveAnalysis(
            trackId,
            AnalysisResult(
                AnalysisResult.CURRENT_VERSION,
                bpm = 80f,
                musicalKey = "8A",
                beatGrid =                 BeatGrid(startFrame = 45_000L, intervalFrames = 36_000L),
                rawBpm = 160f,
                waveformOverview = listOf(0.25f, 0.5f, 1f, 0.5f),
                structureFingerprint = StructureSignals.FINGERPRINT,
                beatGridDoc = fallbackDoc(45_000L, 36_000L),
            ),
        )
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(),
            analyzer = Analyzer(FakeDetectionPort(999f, "1A")),
            analysisRepository = analysisRepository,
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = FakeTagWriter(),
            // The user switched to RANGE_100_200: 160 -> interval 18000 (halved), so the phase
            // must halve too: 45000 * 18000/36000 = 22500 — the same musical offset, new grid.
            analysisRangeProvider = { AnalysisRange.RANGE_100_200 },
        )

        val resolution = resolver.resolve(trackId, source)

        assertTrue(resolution is TrackAnalysisResolver.Resolution.Instant)
        assertEquals(160f, resolution.result.bpm)
        assertEquals(
            BeatGrid.fromBpm(160f, 48_000, startFrame = 22_500L),
            resolution.result.beatGrid,
            "the measured phase must survive the range switch, rescaled to the corrected interval",
        )
    }

    @Test
    fun `code review 2026-09-02 (AC-8) - a legacy sidecar row with no rawBpm on record is left completely unchanged regardless of range`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        // Simulates a row written before this fix existed - no rawBpm was ever recorded for it.
        val legacy = AnalysisResult(AnalysisResult.CURRENT_VERSION, bpm = 156f, musicalKey = "8A", beatGrid = BeatGrid.fromBpm(156f, 48_000), waveformOverview = listOf(0.25f, 0.5f, 1f, 0.5f), structureFingerprint = StructureSignals.FINGERPRINT, beatGridDoc = fallbackDoc())
        analysisRepository.saveAnalysis(trackId, legacy)
        val tagWriter = FakeTagWriter()
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(),
            analyzer = Analyzer(FakeDetectionPort(999f, "1A")),
            analysisRepository = analysisRepository,
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = tagWriter,
            // A range switch that WOULD have changed 39's lineage if rawBpm were on record - but a
            // legacy row has no ground truth to recompute from, so this must be a complete no-op.
            analysisRangeProvider = { AnalysisRange.RANGE_0_100 },
        )

        val resolution = resolver.resolve(trackId, source)

        assertTrue(resolution is TrackAnalysisResolver.Resolution.Instant)
        assertEquals(legacy, resolution.result, "a legacy row with no rawBpm on record must round-trip unchanged")
        assertTrue(tagWriter.writes.isEmpty())
    }

    @Test
    fun `Story 5_3 - a CURRENT_VERSION sidecar row with a NULL waveform overview escalates to detection (AC-4 lazy backfill)`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        // The exact shape Story 5-3 targets: a row that HAS analysis (CURRENT_VERSION, bpm + grid)
        // but predates the waveform column (or was written by a fast-path save). The AD-8 gate must
        // treat it as under-analysis so a deck load / Scan Library backfills the overview in place.
        analysisRepository.saveAnalysis(
            trackId,
            AnalysisResult(AnalysisResult.CURRENT_VERSION, 128f, "8A", BeatGrid.fromBpm(128f, 48_000)),
        )
        val detectionPort = FakeDetectionPort(999f, "1A")
        val tagExtractor = FakeTagExtractor(TagReadResult.Ok(null))
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(),
            analyzer = Analyzer(detectionPort),
            analysisRepository = analysisRepository,
            tagExtractor = tagExtractor,
            tagWriter = FakeTagWriter(),
        )

        val resolution = resolver.resolve(trackId, source)

        assertEquals(TrackAnalysisResolver.Resolution.NeedsDetection, resolution, "analysis without a waveform is under-analysis at the gate")
        assertEquals(0, detectionPort.callCount, "escalation itself never runs detection - the caller backfills")
        assertEquals(0, tagExtractor.callCount, "the sidecar-hit escalation never touches the tag file")
    }

    @Test
    fun `Story 5_3 - the escalated backfill converges - one detection pass persists the overview and the next load is Instant`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        // Waveform-less CURRENT_VERSION row - the AC-4 target shape.
        analysisRepository.saveAnalysis(
            trackId,
            AnalysisResult(AnalysisResult.CURRENT_VERSION, 128f, "8A", BeatGrid.fromBpm(128f, 48_000)),
        )
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(totalFrames = 48_000 * 3),
            analyzer = Analyzer(StructureCapableDetectionPort(128f, "8A")),
            analysisRepository = analysisRepository,
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = FakeTagWriter(),
            chunkPacingMs = 0L,
        )

        assertTrue(resolver.resolve(trackId, source) is TrackAnalysisResolver.Resolution.NeedsDetection, "precondition: under-analysis")
        assertTrue(resolver.detectAndPersist(trackId, source) is TrackAnalysisResolver.Resolution.Detected, "the backfill pass lands")
        assertEquals(
            listOf(0.25f, 0.5f, 1f, 0.5f),
            analysisRepository.loadAnalysis(trackId)?.waveformOverview,
            "the detection pass must persist the overview through the repository codec",
        )

        val next = resolver.resolve(trackId, source)

        assertTrue(next is TrackAnalysisResolver.Resolution.Instant, "a waveform-bearing row must be a cache hit - no re-detection forever")
    }

    @Test
    fun `Story 5_3 - AC-1 stays instant on the first load, and a tag fast-path row escalates exactly once on the next load`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        val tagExtractor = FakeTagExtractor(TagReadResult.Ok(TrackTags(bpm = 128f, musicalKey = "8A")))
        val detectionPort = FakeDetectionPort(999f, "1A")
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(),
            analyzer = Analyzer(detectionPort),
            analysisRepository = analysisRepository,
            tagExtractor = tagExtractor,
            tagWriter = FakeTagWriter(),
        )

        assertTrue(resolver.resolve(trackId, source) is TrackAnalysisResolver.Resolution.Instant, "AC-1: the very first load from tags is instant")
        assertEquals(1, tagExtractor.callCount)
        assertEquals(0, detectionPort.callCount)

        // The tag fast-path cached a waveform-LESS row (it never decodes). Per the approved sprint
        // change, the NEXT load escalates ONCE so the deck / Scan Library backfills the overview -
        // repeat-load instant comes back permanently the pass after that.
        assertTrue(resolver.resolve(trackId, source) is TrackAnalysisResolver.Resolution.NeedsDetection, "the tag fast-path row is under-analysis the next load")
        assertEquals(1, tagExtractor.callCount, "the escalation is a sidecar-hit decision - the tag is not re-read")
    }

    @Test
    fun `Story 5_3 - a corrupt waveform BLOB decodes to no overview and self-heals to detection - never a crash on load`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        // counts of 3 with one float - a truncated/corrupt BLOB that the codec must fail closed on.
        database.analysisQueries.insertOrReplace(
            track_id = trackId,
            bpm = 128.0,
            musical_key = "8A",
            beat_grid_start_frame = 0L,
            beat_grid_interval_frames = 22_500L,
            analysis_version = AnalysisResult.CURRENT_VERSION.toLong(),
            raw_bpm = 128.0,
            decoded_total_frames = null,
            beat_grid_doc = null,
            outro_anatomy_doc = null,
            phrase_map_doc = null,
            structure_fingerprint = null,
            owner_grid_calibration_doc = null,
            owner_cue_doc = null,
            suggest_candidates_doc = null,
            waveform_overview = byteArrayOf(3, 0, 0, 0, 0x40, 0x00),
        )
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(),
            analyzer = Analyzer(FakeDetectionPort(999f, "1A")),
            analysisRepository = analysisRepository,
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = FakeTagWriter(),
        )

        val resolution = resolver.resolve(trackId, source)

        assertEquals(TrackAnalysisResolver.Resolution.NeedsDetection, resolution, "a malformed overview is treated as no overview - the gate re-derives it")
    }

    // ---- Story 5-8: stale-analysis invalidation must not be defeated by the tag fast-path ----

    @Test
    fun `Story 5_8 - a stale-version row has its BPM tag cleared before the tag is re-read`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        // A row written by the superseded detector: current BPM 115 (a 3:2 collapse reported at 2/3
        // of a ~174 BPM truth) and the old version. The tag still carries the same wrong TBPM.
        analysisRepository.saveAnalysis(
            trackId,
            AnalysisResult(STALE_VERSION, 115f, "8A", BeatGrid.fromBpm(115f, 48_000), waveformOverview = listOf(1f, 2f)),
        )
        val tagWriter = FakeTagWriter()
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(),
            analyzer = Analyzer(FakeDetectionPort(174f, "8A")),
            analysisRepository = analysisRepository,
            // The tag still reads back the stale 115 - the exact situation the clear exists to fix.
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(TrackTags(bpm = 115f, musicalKey = "8A"))),
            tagWriter = tagWriter,
        )

        val resolution = resolver.resolve(trackId, source)

        assertEquals(listOf<AudioSource>(source), tagWriter.clears, "a stale row must have its BPM tag cleared")
        assertEquals(
            TrackAnalysisResolver.Resolution.NeedsDetection, resolution,
            "the stale tag must NOT be trusted as an instant value - the resolver must re-detect",
        )
    }

    @Test
    fun `Story 5_8 - a clear that returns false still escalates to detection rather than trusting the tag`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        analysisRepository.saveAnalysis(
            trackId,
            AnalysisResult(STALE_VERSION, 115f, "8A", BeatGrid.fromBpm(115f, 48_000), waveformOverview = listOf(1f, 2f)),
        )
        val tagWriter = FakeTagWriter().apply { clearReturnValue = false }
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(),
            analyzer = Analyzer(FakeDetectionPort(174f, "8A")),
            analysisRepository = analysisRepository,
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(TrackTags(bpm = 115f, musicalKey = "8A"))),
            tagWriter = tagWriter,
        )

        val resolution = resolver.resolve(trackId, source)

        assertEquals(listOf<AudioSource>(source), tagWriter.clears, "the clear is still attempted")
        // Best-effort by contract: a failed clear must not block re-analysis. It cannot change the
        // outcome here because the tag fast-path is skipped whenever the sidecar row is stale.
        assertEquals(TrackAnalysisResolver.Resolution.NeedsDetection, resolution)
    }

    @Test
    fun `Story 5_8 - a current-version row is served from the sidecar with no tag I-O at all`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, source.uri)
        val analysisRepository = AnalysisRepository(database)
        analysisRepository.saveAnalysis(
            trackId,
            AnalysisResult(AnalysisResult.CURRENT_VERSION, 174f, "8A", BeatGrid.fromBpm(174f, 48_000), waveformOverview = listOf(1f, 2f), structureFingerprint = StructureSignals.FINGERPRINT, beatGridDoc = fallbackDoc(0L, BeatGrid.fromBpm(174f, 48_000).intervalFrames)),
        )
        val tagWriter = FakeTagWriter()
        val tagExtractor = FakeTagExtractor(TagReadResult.Ok(TrackTags(bpm = 115f, musicalKey = "8A")))
        val resolver = TrackAnalysisResolver(
            decodePort = FakeDecodePort(),
            analyzer = Analyzer(FakeDetectionPort(999f, "1A")),
            analysisRepository = analysisRepository,
            tagExtractor = tagExtractor,
            tagWriter = tagWriter,
        )

        val resolution = resolver.resolve(trackId, source)

        assertTrue(resolution is TrackAnalysisResolver.Resolution.Instant)
        assertTrue(tagWriter.clears.isEmpty(), "a healthy row must never clear the tag")
        assertEquals(0, tagExtractor.callCount, "a healthy row must never read the tag file")
        assertTrue(tagWriter.writes.isEmpty(), "a healthy row must never rewrite the tag")
    }

    // ---- Story 8.2 (AD-29): owner documents, the Effective Grid, and the Never-Overwritten Rule
    // ---- across the resolver's read/write paths.

    /** A phrase document on [grid] (lattice-valid, marker-free unless asked). */
    private fun phraseOn(grid: BeatGrid, vararg labels: Pair<Int, PhraseMapDoc.PhraseLabel>, ownerRebased: Boolean = false): PhraseMapDoc {
        val bar = grid.intervalFrames * 4L
        var blockBars = 0L
        val boundaries = labels.map { (barCount, label) ->
            val boundary = PhraseMapDoc.PhraseBoundary(grid.startFrame + blockBars * bar, barCount, label)
            blockBars += barCount
            boundary
        }
        return PhraseMapDoc(
            boundaries = boundaries,
            confidence = 0.8f,
            gridStartFrame = grid.startFrame,
            gridIntervalFrames = grid.intervalFrames,
            ownerRebasedMarker = if (ownerRebased) PhraseMapDoc.OWNER_REBASED_MARKER else null,
        )
    }

    private fun ownerCalibrationDoc(anchorFrame: Long, intervalFrames: Long): List<Byte> =
        OwnerGridCalibrationDoc.encode(OwnerGridCalibrationDoc(anchorFrame = anchorFrame, intervalFrames = intervalFrames))

    @Test
    fun `Story 8_2 - resolve() carries the Effective Grid and an owner-rebased phrase doc is not refresh-pending`() = kotlinx.coroutines.runBlocking {
        val database = inMemoryDatabase()
        val id = insertTrack(database, source.uri)
        val repository = AnalysisRepository(database)
        val committed = BeatGrid(0L, 24_000L)
        val ownerGrid = BeatGrid(90_000L, 24_000L)
        val row = AnalysisResult(
            AnalysisResult.CURRENT_VERSION, 120f, "8A", committed,
            waveformOverview = listOf(0.5f), decodedTotalFrames = 7_680_000L,
            beatGridDoc = fallbackDoc(0L, 24_000L), structureFingerprint = StructureSignals.FINGERPRINT,
            phraseMapDoc = PhraseMapDoc.encode(phraseOn(ownerGrid, 4 to PhraseMapDoc.PhraseLabel.INTRO, 8 to PhraseMapDoc.PhraseLabel.UP, ownerRebased = true)),
            ownerGridCalibrationDoc = ownerCalibrationDoc(90_000L, 24_000L),
        )
        repository.saveAnalysis(id, row)
        val resolver = TrackAnalysisResolver(FakeDecodePort(), Analyzer(FakeDetectionPort(999f, "1A")),
            repository, FakeTagExtractor(TagReadResult.Ok(null)), FakeTagWriter(), chunkPacingMs = 0L)

        val instant = resolver.resolve(id, source) as TrackAnalysisResolver.Resolution.Instant

        assertEquals(ownerGrid, instant.effectiveGrid, "the owner grid is trusted — no confidence fallback, no AD-8 wait")
        assertEquals(committed, instant.result.beatGrid, "resolution never rewrites the committed column")
        assertTrue(!instant.gridRefreshNeeded, "the committed grid doc is current — engine doc, unchanged by owner docs")
        assertTrue(!instant.phraseRefreshNeeded, "the owner-re-based doc decodes against the EFFECTIVE grid — no refresh loop")
        // Resolution is read-only for a healthy row: the stored row is untouched.
        assertEquals(row, repository.loadAnalysis(id))
    }

    @Test
    fun `Story 8_2 - an uncalibrated row resolves byte-identically to pre-editor behavior`() = kotlinx.coroutines.runBlocking {
        val database = inMemoryDatabase()
        val id = insertTrack(database, source.uri)
        val repository = AnalysisRepository(database)
        val committed = BeatGrid(0L, 24_000L)
        val row = AnalysisResult(
            AnalysisResult.CURRENT_VERSION, 120f, "8A", committed,
            waveformOverview = listOf(0.5f), decodedTotalFrames = 7_680_000L,
            beatGridDoc = fallbackDoc(0L, 24_000L), structureFingerprint = StructureSignals.FINGERPRINT,
            phraseMapDoc = PhraseMapDoc.encode(phraseOn(committed, 4 to PhraseMapDoc.PhraseLabel.INTRO, 8 to PhraseMapDoc.PhraseLabel.UP)),
        )
        repository.saveAnalysis(id, row)
        val resolver = TrackAnalysisResolver(FakeDecodePort(), Analyzer(FakeDetectionPort(999f, "1A")),
            repository, FakeTagExtractor(TagReadResult.Ok(null)), FakeTagWriter(), chunkPacingMs = 0L)

        val instant = resolver.resolve(id, source) as TrackAnalysisResolver.Resolution.Instant

        assertEquals(committed, instant.effectiveGrid, "no owner docs = the committed grid")
        assertTrue(!instant.phraseRefreshNeeded, "the pre-editor phrase validation shape is unchanged")
        assertEquals(row, repository.loadAnalysis(id), "OGC FR-13: no owner columns appear, nothing is written")
    }

    @Test
    fun `Story 8_2 - a detection on an owner row preserves owner docs and re-bases the fresh phrase onto the Effective Grid`() = kotlinx.coroutines.runBlocking {
        val database = inMemoryDatabase()
        val id = insertTrack(database, source.uri)
        val repository = AnalysisRepository(database)
        val ownerGrid = BeatGrid(90_000L, 24_000L)
        val storedPhrase = phraseOn(ownerGrid, 4 to PhraseMapDoc.PhraseLabel.INTRO, ownerRebased = true)
        val cue = OwnerCueDoc.encode(OwnerCueDoc(exactFrame = 100_000L, snappedBarFrame = 90_000L, barIndex = 1L))
        val prior = AnalysisResult(
            AnalysisResult.CURRENT_VERSION, 120f, "8A", BeatGrid.fromBpm(120f, 48_000),
            waveformOverview = listOf(0.5f), decodedTotalFrames = 7_680_000L,
            beatGridDoc = fallbackDoc(0L, 24_000L), structureFingerprint = StructureSignals.FINGERPRINT,
            phraseMapDoc = PhraseMapDoc.encode(storedPhrase),
            ownerCueDoc = cue, ownerGridCalibrationDoc = ownerCalibrationDoc(90_000L, 24_000L),
        )
        repository.saveAnalysis(id, prior)
        // The Story 6_4 confident-capture fixture: a MEASURED grid + confident phrase map derive.
        val beats = (0 until 320).map { it * 24_000L }
        val envelope = List(16000) { cell -> if (cell % 50 == 0) listOf(0.1f, 0.5f, 0.2f, 1f, 0.1f)[cell / 3200] else 0f }
        val port = SteadyStructureDetectionPort(120f, "8A", beats, listOf(0L), envelope)
        val resolver = TrackAnalysisResolver(FakeDecodePort(160 * 48_000), Analyzer(port), repository,
            FakeTagExtractor(TagReadResult.Ok(null)), FakeTagWriter(), chunkPacingMs = 0L)

        val detected = resolver.detectAndPersist(id, source)

        assertTrue(detected is TrackAnalysisResolver.Resolution.Detected)
        val saved = repository.loadAnalysis(id)!!
        // Never-Overwritten Rule: owner documents survive the detection save verbatim.
        assertEquals(prior.ownerGridCalibrationDoc, saved.ownerGridCalibrationDoc)
        assertEquals(prior.ownerCueDoc, saved.ownerCueDoc)
        // The fresh phrase doc landed RE-BASED onto the Effective (owner) grid — an engine
        // re-base records no owner-action marker.
        val phrase = PhraseMapDoc.decode(saved.phraseMapDoc, ownerGrid)
        assertNotNull(phrase, "the phrase doc decodes against the Effective grid — no refresh loop")
        assertTrue(phrase!!.confidence >= PhraseDerivation.MIN_CONFIDENCE, "the fresh capture's confident boundaries landed")
        assertNull(phrase.ownerRebasedMarker, "an engine re-base is not an owner action")
        val bar = ownerGrid.intervalFrames * 4L
        assertTrue(
            phrase.boundaries.all { (it.startFrame - ownerGrid.startFrame) % bar == 0L },
            "the fresh boundaries sit on the owner lattice",
        )
        // Detected carries the POST-SAVE row's Effective Grid (the owner grid, not the fresh
        // committed one).
        assertEquals(ownerGrid, detected.effectiveGrid)
        assertEquals(120f, detected.result.bpm)
    }

    @Test
    fun `Story 8_2 - refresh on an owner row validates against the Effective Grid and converges without a loop`() = kotlinx.coroutines.runBlocking {
        val database = inMemoryDatabase()
        val id = insertTrack(database, source.uri)
        val repository = AnalysisRepository(database)
        val ownerGrid = BeatGrid(90_000L, 24_000L)
        // The phrase doc is on the COMMITTED grid (the preserved-verbatim shape a failed owner
        // re-base leaves behind) — it does NOT decode against the Effective grid.
        val row = AnalysisResult(
            AnalysisResult.CURRENT_VERSION, 120f, "8A", BeatGrid(0L, 24_000L),
            waveformOverview = listOf(0.5f), decodedTotalFrames = 7_680_000L,
            beatGridDoc = fallbackDoc(0L, 24_000L), structureFingerprint = StructureSignals.FINGERPRINT,
            phraseMapDoc = PhraseMapDoc.encode(phraseOn(BeatGrid(0L, 24_000L), 4 to PhraseMapDoc.PhraseLabel.INTRO, 8 to PhraseMapDoc.PhraseLabel.UP)),
            ownerGridCalibrationDoc = ownerCalibrationDoc(90_000L, 24_000L),
        )
        repository.saveAnalysis(id, row)
        val resolver = TrackAnalysisResolver(FakeDecodePort(160 * 48_000), Analyzer(FakeDetectionPort(999f, "1A")), repository,
            FakeTagExtractor(TagReadResult.Ok(null)), FakeTagWriter(), chunkPacingMs = 0L)
        assertTrue((resolver.resolve(id, source) as TrackAnalysisResolver.Resolution.Instant).phraseRefreshNeeded,
            "a committed-grid phrase doc on an owner row IS refresh-pending (validated against the Effective grid)")

        // The Story 6_4 confident-capture fixture: the fresh derivation re-bases onto the owner grid.
        val beats = (0 until 320).map { it * 24_000L }
        val envelope = List(16000) { cell -> if (cell % 50 == 0) listOf(0.1f, 0.5f, 0.2f, 1f, 0.1f)[cell / 3200] else 0f }
        val capture = TrackAnalysisResolver(FakeDecodePort(160 * 48_000), Analyzer(SteadyStructureDetectionPort(120f, "8A", beats, listOf(0L), envelope)),
            repository, FakeTagExtractor(TagReadResult.Ok(null)), FakeTagWriter(), chunkPacingMs = 0L)

        assertTrue(capture.refreshStructureIfNeeded(id, source))
        val saved = repository.loadAnalysis(id)!!
        assertEquals(row.ownerGridCalibrationDoc, saved.ownerGridCalibrationDoc, "the owner calibration is never overwritten")
        val phrase = PhraseMapDoc.decode(saved.phraseMapDoc, ownerGrid)
        assertNotNull(phrase, "the fresh boundaries landed re-based onto the Effective (owner) grid")
        assertTrue(phrase!!.boundaries.all { (it.startFrame - ownerGrid.startFrame) % (ownerGrid.intervalFrames * 4L) == 0L })
        // CONVERGENCE: a second refresh finds nothing to do — no per-load capture loop.
        assertTrue(!capture.refreshStructureIfNeeded(id, source), "the flags must converge after one owner-aware refresh")
        assertTrue(!(capture.resolve(id, source) as TrackAnalysisResolver.Resolution.Instant).phraseRefreshNeeded)
    }

    @Test
    fun `Story 8_2 - marker repair on an owner row preserves owner-dependent docs`() = kotlinx.coroutines.runBlocking {
        val database = inMemoryDatabase()
        val id = insertTrack(database, source.uri)
        val repository = AnalysisRepository(database)
        val ownerGrid = BeatGrid(90_000L, 24_000L)
        val committed = BeatGrid(0L, 24_000L)
        // A superseded-fingerprint MEASURED committed doc: BeatGridDoc.decode fails (stale), so
        // marker repair runs — and committedMeasuredGrid is non-null (pre-8.2 this blanked the
        // phrase + outro into markers; on an owner row they must be preserved).
        val staleMeasuredDoc = BeatGridDoc.encode(
            BeatGridDoc(0L, 24_000L, 0.9f, BeatGridDoc.GridSource.MEASURED, derivationFingerprint = "beat-grid/superseded"),
        )
        val ownerPhrase = PhraseMapDoc.encode(phraseOn(ownerGrid, 4 to PhraseMapDoc.PhraseLabel.INTRO, 8 to PhraseMapDoc.PhraseLabel.UP, ownerRebased = true))
        val row = AnalysisResult(
            AnalysisResult.CURRENT_VERSION, 120f, "8A", committed,
            waveformOverview = listOf(0.5f), decodedTotalFrames = 7_680_000L,
            beatGridDoc = staleMeasuredDoc, structureFingerprint = StructureSignals.FINGERPRINT,
            phraseMapDoc = ownerPhrase,
            ownerGridCalibrationDoc = ownerCalibrationDoc(90_000L, 24_000L),
        )
        repository.saveAnalysis(id, row)
        val resolver = TrackAnalysisResolver(FakeDecodePort(48_000), Analyzer(StructureCapableDetectionPort(120f, "8A")), repository,
            FakeTagExtractor(TagReadResult.Ok(null)), FakeTagWriter(), chunkPacingMs = 0L)

        assertTrue(resolver.refreshStructureIfNeeded(id, source), "the committed doc marker is repaired")

        val saved = repository.loadAnalysis(id)!!
        assertEquals(ownerPhrase, saved.phraseMapDoc, "the owner-re-based phrase doc is preserved verbatim by marker repair")
        assertEquals(BeatGridDoc.GridSource.BPM_FALLBACK, BeatGridDoc.decode(saved.beatGridDoc)?.source, "the committed doc marker was repaired (engine doc)")
        assertEquals(row.ownerGridCalibrationDoc, saved.ownerGridCalibrationDoc)
    }

    @Test
    fun `Story 8_2 - promotion on an owner row preserves owner docs and re-bases the promoted phrase onto the Effective Grid`() = kotlinx.coroutines.runBlocking {
        val database = inMemoryDatabase()
        val id = insertTrack(database, source.uri)
        val repository = AnalysisRepository(database)
        val ownerGrid = BeatGrid(90_000L, 24_000L)
        val storedPhrase = phraseOn(ownerGrid, 4 to PhraseMapDoc.PhraseLabel.INTRO, ownerRebased = true)
        val cue = OwnerCueDoc.encode(OwnerCueDoc(exactFrame = 100_000L, snappedBarFrame = 90_000L, barIndex = 1L))
        val prior = AnalysisResult(
            AnalysisResult.CURRENT_VERSION, 120f, "8A", BeatGrid.fromBpm(120f, 48_000),
            waveformOverview = listOf(0.5f), decodedTotalFrames = 7_680_000L,
            beatGridDoc = fallbackDoc(0L, 24_000L), structureFingerprint = StructureSignals.FINGERPRINT,
            phraseMapDoc = PhraseMapDoc.encode(storedPhrase),
            ownerCueDoc = cue, ownerGridCalibrationDoc = ownerCalibrationDoc(90_000L, 24_000L),
        )
        repository.saveAnalysis(id, prior)
        // The Story 6_4 confident-capture fixture again: promotion lands a MEASURED committed grid.
        val beats = (0 until 320).map { it * 24_000L }
        val envelope = List(16000) { cell -> if (cell % 50 == 0) listOf(0.1f, 0.5f, 0.2f, 1f, 0.1f)[cell / 3200] else 0f }
        val resolver = TrackAnalysisResolver(FakeDecodePort(160 * 48_000), Analyzer(SteadyStructureDetectionPort(120f, "8A", beats, listOf(0L), envelope)),
            repository, FakeTagExtractor(TagReadResult.Ok(null)), FakeTagWriter(), chunkPacingMs = 0L)

        val outcome = resolver.promoteIfEligible(id, source)

        assertEquals(TrackAnalysisResolver.PromotionOutcome.Promoted, outcome)
        val saved = repository.loadAnalysis(id)!!
        assertEquals(prior.ownerGridCalibrationDoc, saved.ownerGridCalibrationDoc, "promotion updates engine docs only")
        assertEquals(prior.ownerCueDoc, saved.ownerCueDoc)
        // Review loop 2 (VG2-1): the PROMOTED publish carries its capture's candidates — the exact
        // population the promotion-site capture exists for (legacy rows reached by the warm-up lane).
        val promotedDoc = assertNotNull(SuggestCandidatesDoc.decode(saved.suggestCandidatesDoc),
            "a measured promotion publishes the suggest candidates in the same guarded write")
        assertEquals(BeatGridDoc.FINGERPRINT, promotedDoc.derivationFingerprint)
        assertTrue(BeatGridDoc.decode(saved.beatGridDoc)?.source == BeatGridDoc.GridSource.MEASURED, "the committed grid doc became the measured doc")
        val phrase = PhraseMapDoc.decode(saved.phraseMapDoc, ownerGrid)
        assertNotNull(phrase, "the promoted phrase decodes against the Effective (owner) grid")
        assertNull(phrase!!.ownerRebasedMarker, "an engine re-base is not an owner action")
        assertTrue(phrase.boundaries.all { (it.startFrame - ownerGrid.startFrame) % (ownerGrid.intervalFrames * 4L) == 0L })
        // The Effective Grid stays the owner grid even after the committed grid moved.
        assertEquals(ownerGrid, effectiveGridOf(saved))
    }

    @Test
    fun `Story 8_2 - a weak promotion on an owner row preserves the owner-re-based phrase doc verbatim`() = kotlinx.coroutines.runBlocking {
        val database = inMemoryDatabase()
        val id = insertTrack(database, source.uri)
        val repository = AnalysisRepository(database)
        val ownerGrid = BeatGrid(90_000L, 24_000L)
        val storedPhrase = phraseOn(ownerGrid, 4 to PhraseMapDoc.PhraseLabel.INTRO, ownerRebased = true)
        val prior = AnalysisResult(
            AnalysisResult.CURRENT_VERSION, 120f, "8A", BeatGrid.fromBpm(120f, 48_000),
            waveformOverview = listOf(0.5f), decodedTotalFrames = 7_680_000L,
            beatGridDoc = fallbackDoc(0L, 24_000L), structureFingerprint = StructureSignals.FINGERPRINT,
            phraseMapDoc = PhraseMapDoc.encode(storedPhrase),
            ownerGridCalibrationDoc = ownerCalibrationDoc(90_000L, 24_000L),
        )
        repository.saveAnalysis(id, prior)
        // StructureCapableDetectionPort emits a single beat → a LOW_CONFIDENCE derivation (the weak path).
        val resolver = TrackAnalysisResolver(FakeDecodePort(48_000), Analyzer(StructureCapableDetectionPort(120f, "8A")), repository,
            FakeTagExtractor(TagReadResult.Ok(null)), FakeTagWriter(), chunkPacingMs = 0L)

        val outcome = resolver.promoteIfEligible(id, source)

        assertEquals(TrackAnalysisResolver.PromotionOutcome.LowConfidence, outcome)
        val saved = repository.loadAnalysis(id)!!
        assertEquals(PhraseMapDoc.encode(storedPhrase), saved.phraseMapDoc,
            "the owner-re-based phrase doc does not decode against the committed grid — an owner row PRESERVES it instead of freezing a marker")
        assertEquals(prior.ownerGridCalibrationDoc, saved.ownerGridCalibrationDoc)
        assertTrue(PhraseMapDoc.decode(saved.phraseMapDoc, ownerGrid) != null, "still valid on the Effective grid — no refresh loop")
        assertEquals(BeatGridDoc.GridSource.LOW_CONFIDENCE, BeatGridDoc.decode(saved.beatGridDoc)?.source)
    }

    @Test
    fun `Story 8_2 - a measured promotion whose fresh phrase is empty preserves the owner-re-based phrase doc`() = kotlinx.coroutines.runBlocking {
        val database = inMemoryDatabase()
        val id = insertTrack(database, source.uri)
        val repository = AnalysisRepository(database)
        val ownerGrid = BeatGrid(90_000L, 24_000L)
        val storedPhrase = phraseOn(ownerGrid, 4 to PhraseMapDoc.PhraseLabel.INTRO, ownerRebased = true)
        val prior = AnalysisResult(
            AnalysisResult.CURRENT_VERSION, 120f, "8A", BeatGrid.fromBpm(120f, 48_000),
            waveformOverview = listOf(0.5f), decodedTotalFrames = 7_680_000L,
            beatGridDoc = fallbackDoc(0L, 24_000L), structureFingerprint = StructureSignals.FINGERPRINT,
            phraseMapDoc = PhraseMapDoc.encode(storedPhrase),
            ownerGridCalibrationDoc = ownerCalibrationDoc(90_000L, 24_000L),
        )
        repository.saveAnalysis(id, prior)
        // The steady beat train still derives a MEASURED committed grid, but the capture's
        // envelope is too short to host two phrase blocks (1 s at 100 Hz against a 384_000-frame
        // block = blockCount 0), so PhraseDerivation falls back to the confidence-zero EMPTY doc.
        val beats = (0 until 320).map { it * 24_000L }
        val resolver = TrackAnalysisResolver(
            FakeDecodePort(160 * 48_000),
            Analyzer(SteadyStructureDetectionPort(120f, "8A", beats, listOf(0L), energyEnvelope = List(100) { 1f })),
            repository, FakeTagExtractor(TagReadResult.Ok(null)), FakeTagWriter(), chunkPacingMs = 0L,
        )

        val outcome = resolver.promoteIfEligible(id, source)

        assertEquals(TrackAnalysisResolver.PromotionOutcome.Promoted, outcome, "the promotion itself still lands a MEASURED grid")
        val saved = repository.loadAnalysis(id)!!
        assertTrue(BeatGridDoc.decode(saved.beatGridDoc)?.source == BeatGridDoc.GridSource.MEASURED)
        // The identical row state on the refresh path preserves the owner-re-based doc — the
        // promotion path must not overwrite it with the confidence-zero empty derivation.
        assertEquals(PhraseMapDoc.encode(storedPhrase), saved.phraseMapDoc,
            "a confidence-zero EMPTY fresh derivation never blanks the stored owner-re-based phrase doc")
        assertTrue(PhraseMapDoc.decode(saved.phraseMapDoc, ownerGrid) != null, "still valid on the Effective grid")
        assertEquals(prior.ownerGridCalibrationDoc, saved.ownerGridCalibrationDoc, "owner docs intact")
        assertEquals(prior.ownerCueDoc, saved.ownerCueDoc, "owner docs intact")
    }

    // --- Story 8.4 (OGC FR-6/AD-29): the capture sites stamp the Suggest candidate document ------

    @Test
    fun `Story 8_4 - a confident structure capture publishes the suggest candidates in the SAME guarded write`() = kotlinx.coroutines.runBlocking {
        val database = inMemoryDatabase()
        val id = insertTrack(database, source.uri)
        val repository = AnalysisRepository(database)
        // The Story 6_4 confident-capture fixture: a steady beat train over a five-plateau envelope.
        val interval = 24_000L
        val beats = (0 until 320).map { it * interval }
        val envelope = List(16000) { cell -> if (cell % 50 == 0) listOf(0.1f, 0.5f, 0.2f, 1f, 0.1f)[cell / 3200] else 0f }
        val prior = AnalysisResult(AnalysisResult.CURRENT_VERSION, 120f, "8A", BeatGrid.fromBpm(120f, 48_000),
            waveformOverview = listOf(0.5f), decodedTotalFrames = 7_680_000L,
            beatGridDoc = fallbackDoc(0L, interval), structureFingerprint = StructureSignals.FINGERPRINT,
            outroAnatomyDoc = OutroAnatomyDoc.encode(OutroAnatomyDoc(OutroAnatomyDoc.OutroClassification.UNEVEN, 7_000_000L, 0.5f)))
        repository.saveAnalysis(id, prior)
        val port = SteadyStructureDetectionPort(999f, "1A", beats, listOf(0L), envelope)
        val decode = FakeDecodePort(160 * 48_000)
        val resolver = TrackAnalysisResolver(decode, Analyzer(port), repository, FakeTagExtractor(TagReadResult.Ok(null)), FakeTagWriter(), chunkPacingMs = 0L)
        assertTrue((resolver.resolve(id, source) as TrackAnalysisResolver.Resolution.Instant).phraseRefreshNeeded)

        assertTrue(resolver.refreshStructureIfNeeded(id, source))

        val saved = repository.loadAnalysis(id)!!
        // The candidate evidence became visible in the SAME publish as the grid/phrase/outro —
        // nothing else on the row moved (CAPTURE row of the I/O matrix).
        assertEquals(
            prior.copy(phraseMapDoc = saved.phraseMapDoc, outroAnatomyDoc = saved.outroAnatomyDoc,
                suggestCandidatesDoc = saved.suggestCandidatesDoc),
            saved,
        )
        val doc = SuggestCandidatesDoc.decode(saved.suggestCandidatesDoc)!!
        assertEquals(BeatGridDoc.FINGERPRINT, doc.derivationFingerprint)
        assertTrue(doc.steadyStartFrame >= 0L)
        assertEquals(doc.candidates.sortedBy { it.candidateIndex }, doc.candidates, "scan order is preserved in the stored document")
        assertTrue(doc.candidates.all {
            it.candidateIndex in 1..BeatGridDerivation.GROOVE_SCAN_BARS &&
                it.barLineFrame >= 0L && it.relativeMass in 0f..1f
        })
        // Convergence: the refreshed row is already-structured — the early return stands, the
        // document is never re-captured and no second decode opens.
        assertTrue(!resolver.refreshStructureIfNeeded(id, source))
        assertEquals(1, decode.openCount)
        // And the document is EXACTLY the already-computed scan evidence, re-derived by nobody:
        // replay the same derivation the capture ran and compare the documents byte for byte.
        val signals = resolver.captureStructureSignals(source)!!
        var replayedTrace: GrooveScanTrace? = null
        val replayedGrid = BeatGridDerivation.derive(signals, 120f) { replayedTrace = it }
        val replayedDoc = replayedTrace?.let(SuggestCandidatesDoc::fromScanTrace)
        assertEquals(
            replayedDoc,
            SuggestCandidatesDoc.decode(saved.suggestCandidatesDoc),
            "the stored document is the derivation's own evidence, not a second scan",
        )
    }

    @Test
    fun `Story 8_4 - a capture that never scans stamps nothing - the row stays never-captured`() = kotlinx.coroutines.runBlocking {
        val database = inMemoryDatabase()
        val id = insertTrack(database, source.uri)
        val repository = AnalysisRepository(database)
        val prior = AnalysisResult(AnalysisResult.CURRENT_VERSION, 120f, "8A", BeatGrid.fromBpm(120f, 48_000),
            waveformOverview = listOf(0.5f), decodedTotalFrames = 7_680_000L,
            beatGridDoc = fallbackDoc(0L, 24_000L), structureFingerprint = StructureSignals.FINGERPRINT)
        repository.saveAnalysis(id, prior)
        // StructureCapableDetectionPort emits a single beat -> the derivation early-exits below
        // MIN_BEATS and the groove scan never runs (no trace) — the weak-promotion path. Review
        // loop 2 (ECH2-1): a scan that never ran has no measured steady start, so the row keeps
        // "never captured" (the strip disables) instead of a placeholder-at-file-zero chip.
        val resolver = TrackAnalysisResolver(FakeDecodePort(48_000), Analyzer(StructureCapableDetectionPort(120f, "8A")),
            repository, FakeTagExtractor(TagReadResult.Ok(null)), FakeTagWriter(), chunkPacingMs = 0L)

        assertEquals(TrackAnalysisResolver.PromotionOutcome.LowConfidence, resolver.promoteIfEligible(id, source))

        assertNull(
            repository.loadAnalysis(id)?.suggestCandidatesDoc,
            "no scan ran - no document: 'never captured', never a placeholder STEADY START at file zero",
        )
    }

    @Test
    fun `Story 8_4 - an already-structured row never gains a document and no capture is triggered to fill it`() = kotlinx.coroutines.runBlocking {
        val database = inMemoryDatabase()
        val id = insertTrack(database, source.uri)
        val repository = AnalysisRepository(database)
        val grid = BeatGrid(0L, 24_000L)
        val prior = AnalysisResult(AnalysisResult.CURRENT_VERSION, 120f, "8A", grid,
            waveformOverview = listOf(0.5f), decodedTotalFrames = 7_680_000L,
            beatGridDoc = fallbackDoc(0L, 24_000L), structureFingerprint = StructureSignals.FINGERPRINT,
            phraseMapDoc = PhraseMapDoc.encode(phraseOn(grid, 4 to PhraseMapDoc.PhraseLabel.INTRO)),
            outroAnatomyDoc = OutroAnatomyDoc.encode(OutroAnatomyDoc(OutroAnatomyDoc.OutroClassification.DJ_FRIENDLY, 7_000_000L, 0.9f)))
        repository.saveAnalysis(id, prior)
        val decode = FakeDecodePort(160 * 48_000)
        val resolver = TrackAnalysisResolver(decode, Analyzer(SteadyStructureDetectionPort(999f, "1A", (0 until 320).map { it * 24_000L }, listOf(0L))),
            repository, FakeTagExtractor(TagReadResult.Ok(null)), FakeTagWriter(), chunkPacingMs = 0L)

        // Phrase + outro both decode: the already-structured early return stands. The row keeps
        // the ABSENT document (the editor's NO-DOC strip disables with microcopy) and no capture
        // ever opens to fill it — the editor reads persisted candidates only (AD-8/OGC FR-6).
        assertTrue(!resolver.refreshStructureIfNeeded(id, source))
        assertNull(repository.loadAnalysis(id)?.suggestCandidatesDoc)
        assertEquals(0, decode.openCount)
    }

    /**
     * Story 8.7 (AC-2): the retained-lattice 176 CAP-1 row (committed 2_348_160 / 16_733, a
     * BPM_FALLBACK `beatGridDoc`) carries an owner calibration at 3_218_276. Resolve takes the
     * cache lane and returns the OWNER Effective Grid — no detection, no tag write, and the
     * committed column is never rewritten (AD-29; OGC FR-13 for the ungoverned columns).
     */
    @Test
    fun `Story 8_7 - resolve on the retained-lattice 176 row with an owner calibration returns the owner Effective Grid on the cache lane`() = kotlinx.coroutines.runBlocking {
        val database = inMemoryDatabase()
        val id = insertTrack(database, source.uri)
        val repository = AnalysisRepository(database)
        val committed = BeatGrid(2_348_160L, 16_733L)
        val ownerGrid = BeatGrid(3_218_276L, 16_733L)
        repository.saveAnalysis(id, AnalysisResult(
            AnalysisResult.CURRENT_VERSION, 176f, "8A", committed,
            waveformOverview = listOf(0.5f), decodedTotalFrames = 7_680_000L,
            beatGridDoc = fallbackDoc(2_348_160L, 16_733L),
            structureFingerprint = StructureSignals.FINGERPRINT,
            phraseMapDoc = PhraseMapDoc.encode(phraseOn(ownerGrid, 4 to PhraseMapDoc.PhraseLabel.INTRO, ownerRebased = true)),
            ownerGridCalibrationDoc = ownerCalibrationDoc(3_218_276L, 16_733L),
        ))
        val decoderPort = FakeDecodePort()
        val detector = FakeDetectionPort(999f, "1A")
        val tagWriter = FakeTagWriter()
        val resolver = TrackAnalysisResolver(
            decoderPort, Analyzer(detector), repository,
            FakeTagExtractor(TagReadResult.Ok(null)), tagWriter, chunkPacingMs = 0L,
        )

        val instant = resolver.resolve(id, source) as TrackAnalysisResolver.Resolution.Instant

        assertEquals(ownerGrid, instant.effectiveGrid, "the owner calibration is trusted (AD-29)")
        assertEquals(committed, instant.result.beatGrid, "the committed engine column is untouched")
        assertEquals(0, detector.callCount, "the cache lane never detects")
        assertTrue(tagWriter.writes.isEmpty() && tagWriter.clears.isEmpty(), "resolution never touches tags")
        assertEquals(0, decoderPort.openCount, "a healthy cache row never decodes")
    }

    /** The version Story 5-8 superseded; a row carrying it must re-analyze. */
    private companion object {
        const val STALE_VERSION = AnalysisResult.CURRENT_VERSION - 1
    }
}
