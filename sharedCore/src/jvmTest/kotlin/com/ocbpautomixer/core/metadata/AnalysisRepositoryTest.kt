package com.ocbpautomixer.core.metadata

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ocbpautomixer.core.analysis.AnalysisResult
import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.metadata.db.AppDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AnalysisRepositoryTest {

    private fun inMemoryDatabase(): AppDatabase {
        val driver: SqlDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, java.util.Properties())
        AppDatabase.Schema.create(driver)
        return AppDatabase(driver)
    }

    private fun insertTrack(database: AppDatabase, uri: String): Long {
        database.tracksQueries.insertOrIgnore(uri = uri, file_name = "$uri.mp3", title = "Title")
        return database.tracksQueries.trackIdByUri(uri).executeAsOne()
    }

    @Test
    fun `save then load round-trips the exact analysis result`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://a")
        val repository = AnalysisRepository(database)
        val result = AnalysisResult(
            analysisVersion = AnalysisResult.CURRENT_VERSION,
            bpm = 128.5f,
            musicalKey = "8A",
            beatGrid = BeatGrid(startFrame = 0L, intervalFrames = 22_500L),
        )

        repository.saveAnalysis(trackId, result)
        val loaded = repository.loadAnalysis(trackId)

        assertEquals(result, loaded)
    }

    @Test
    fun `loadAnalysis returns null when no analysis exists for the track`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://b")
        val repository = AnalysisRepository(database)

        assertNull(repository.loadAnalysis(trackId))
    }

    @Test
    fun `presence query returns only tracks with waveform, committed grid AND verified length (Story 8_1)`() {
        val database = inMemoryDatabase()
        val repository = AnalysisRepository(database)
        val withBoth = insertTrack(database, "content://p1")
        val waveformOnly = insertTrack(database, "content://p2")
        val gridOnly = insertTrack(database, "content://p3")
        val noVerifiedLength = insertTrack(database, "content://p5")
        insertTrack(database, "content://p4") // no analysis row at all

        repository.saveAnalysis(
            withBoth,
            AnalysisResult(
                analysisVersion = AnalysisResult.CURRENT_VERSION,
                bpm = 128f,
                musicalKey = "8A",
                beatGrid = BeatGrid(startFrame = 0L, intervalFrames = 22_500L),
                decodedTotalFrames = 7_200_000L,
                waveformOverview = listOf(0.5f, 1f),
            ),
        )
        // Waveform but no committed grid (grid columns null).
        repository.saveAnalysis(
            waveformOnly,
            AnalysisResult(analysisVersion = AnalysisResult.CURRENT_VERSION, bpm = 128f, musicalKey = "8A", beatGrid = null, waveformOverview = listOf(0.5f)),
        )
        // Committed grid but no waveform (the tag/sidecar fast-path shape).
        repository.saveAnalysis(
            gridOnly,
            AnalysisResult(analysisVersion = AnalysisResult.CURRENT_VERSION, bpm = 128f, musicalKey = "8A", beatGrid = BeatGrid(startFrame = 0L, intervalFrames = 22_500L)),
        )
        // Waveform + grid but no VERIFIED length (a legacy pre-length-verification v3 row): the
        // editor's canvas extent is the verified length, so the row is not present — the entry
        // stays disabled instead of opening on a tap that would fail closed.
        repository.saveAnalysis(
            noVerifiedLength,
            AnalysisResult(
                analysisVersion = AnalysisResult.CURRENT_VERSION,
                bpm = 128f,
                musicalKey = "8A",
                beatGrid = BeatGrid(startFrame = 0L, intervalFrames = 22_500L),
                waveformOverview = listOf(0.5f, 1f),
            ),
        )

        assertEquals(setOf(withBoth), repository.trackIdsWithWaveformAndGrid())
    }

    @Test
    fun `presence query is read-only - saving between calls is reflected, writes never disturb rows (Story 8_1)`() {
        val database = inMemoryDatabase()
        val repository = AnalysisRepository(database)
        val trackId = insertTrack(database, "content://p5")

        assertEquals(emptySet<Long>(), repository.trackIdsWithWaveformAndGrid())
        repository.saveAnalysis(
            trackId,
            AnalysisResult(
                analysisVersion = AnalysisResult.CURRENT_VERSION,
                bpm = 174f,
                musicalKey = "11A",
                beatGrid = BeatGrid(startFrame = 0L, intervalFrames = 16_552L),
                decodedTotalFrames = 15_129_210L,
                waveformOverview = listOf(0.1f),
            ),
        )
        assertEquals(setOf(trackId), repository.trackIdsWithWaveformAndGrid())
        // The row's stored waveform/grid are untouched by repeated reads.
        assertEquals(setOf(trackId), repository.trackIdsWithWaveformAndGrid())
    }

    @Test
    fun `save is idempotent - a re-save replaces the previous result`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://c")
        val repository = AnalysisRepository(database)

        repository.saveAnalysis(trackId, AnalysisResult(1, 120f, "5A", BeatGrid(0, 100)))
        repository.saveAnalysis(trackId, AnalysisResult(1, 128f, "8B", BeatGrid(0, 90)))

        val loaded = repository.loadAnalysis(trackId)
        assertEquals(128f, loaded?.bpm)
        assertEquals("8B", loaded?.musicalKey)
    }

    @Test
    fun `a result with a null bpm and key round-trips a null beat grid`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://d")
        val repository = AnalysisRepository(database)
        val result = AnalysisResult(analysisVersion = 1, bpm = null, musicalKey = null, beatGrid = null)

        repository.saveAnalysis(trackId, result)

        assertEquals(result, repository.loadAnalysis(trackId))
    }

    @Test
    fun `rawBpm round-trips through save and load (Story 2_23 code review, AC-8)`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://e")
        val repository = AnalysisRepository(database)
        val result = AnalysisResult(
            analysisVersion = AnalysisResult.CURRENT_VERSION,
            bpm = 156f,
            musicalKey = "8A",
            beatGrid = BeatGrid(startFrame = 0L, intervalFrames = 18_462L),
            rawBpm = 39f,
        )

        repository.saveAnalysis(trackId, result)

        assertEquals(result, repository.loadAnalysis(trackId))
        assertEquals(39f, repository.loadAnalysis(trackId)?.rawBpm)
    }

    @Test
    fun `a result with no rawBpm supplied round-trips a null rawBpm`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://f")
        val repository = AnalysisRepository(database)
        val result = AnalysisResult(analysisVersion = AnalysisResult.CURRENT_VERSION, bpm = 128f, musicalKey = "8A", beatGrid = null)

        repository.saveAnalysis(trackId, result)

        assertEquals(null, repository.loadAnalysis(trackId)?.rawBpm)
    }

    @Test
    fun `decodedTotalFrames round-trips through save and load (diagnosis fix 2026-09-15)`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://g")
        val repository = AnalysisRepository(database)
        val result = AnalysisResult(
            analysisVersion = AnalysisResult.CURRENT_VERSION,
            bpm = 174f,
            musicalKey = "11A",
            beatGrid = BeatGrid(startFrame = 0L, intervalFrames = 16_552L),
            decodedTotalFrames = 15_129_210L,
        )

        repository.saveAnalysis(trackId, result)

        assertEquals(result, repository.loadAnalysis(trackId))
        assertEquals(15_129_210L, repository.loadAnalysis(trackId)?.decodedTotalFrames)
    }

    @Test
    fun `a fast-path save with no decodedTotalFrames preserves a previously verified length (merges, never nulls)`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://h")
        val repository = AnalysisRepository(database)

        // Detection pass first — a real full-stream decode records the verified length.
        repository.saveAnalysis(
            trackId,
            AnalysisResult(
                analysisVersion = AnalysisResult.CURRENT_VERSION,
                bpm = 174f,
                musicalKey = "11A",
                beatGrid = BeatGrid.fromBpm(174f, 48_000),
                decodedTotalFrames = 15_129_210L,
            ),
        )
        // Then a tag/sidecar fast-path save re-runs (e.g. a tag edit or a later instant load re-save)
        // WITHOUT decoding — decodedTotalFrames is null again.
        repository.saveAnalysis(
            trackId,
            AnalysisResult(analysisVersion = AnalysisResult.CURRENT_VERSION, bpm = 174f, musicalKey = "11A", beatGrid = null),
        )

        val loaded = repository.loadAnalysis(trackId)
        assertEquals(15_129_210L, loaded?.decodedTotalFrames, "the verified length must survive a null-carrying fast-path save")
        assertEquals(null, loaded?.beatGrid, "the fast-path save's own fields still replace theirs")
    }

    @Test
    fun `Story 5_3 - a waveform overview round-trips through save and load as a structural list`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://w1")
        val repository = AnalysisRepository(database)
        val bins = (0 until 256).map { (it % 16) / 15f }
        val result = AnalysisResult(
            analysisVersion = AnalysisResult.CURRENT_VERSION,
            bpm = 174f,
            musicalKey = "11A",
            beatGrid = BeatGrid(startFrame = 0L, intervalFrames = 16_552L),
            waveformOverview = bins,
        )

        repository.saveAnalysis(trackId, result)
        val loaded = repository.loadAnalysis(trackId)

        // Structural (List) equality is the point of the type choice here: FloatArray would compare
        // by reference and every persisted overview would look "lost" after a reload.
        assertEquals(result, loaded)
        assertEquals(bins, loaded?.waveformOverview)
    }

    @Test
    fun `Story 5_3 - an empty overview survives the round trip - 'degenerate input' stays distinct from 'no overview'`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://w2")
        val repository = AnalysisRepository(database)
        val result = AnalysisResult(
            analysisVersion = AnalysisResult.CURRENT_VERSION,
            bpm = null,
            musicalKey = null,
            beatGrid = null,
            waveformOverview = emptyList(),
        )

        repository.saveAnalysis(trackId, result)

        assertEquals(emptyList(), repository.loadAnalysis(trackId)?.waveformOverview, "an empty-but-non-null overview must never read back as null")
    }

    @Test
    fun `Story 5_3 - a fast-path save with no waveform preserves a previously stored overview (merges, never nulls)`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://w3")
        val repository = AnalysisRepository(database)

        // Detection pass first — the real detection had decoded audio, so it stored the overview.
        repository.saveAnalysis(
            trackId,
            AnalysisResult(
                analysisVersion = AnalysisResult.CURRENT_VERSION,
                bpm = 174f,
                musicalKey = "11A",
                beatGrid = BeatGrid.fromBpm(174f, 48_000),
                waveformOverview = listOf(0.25f, 0.5f, 1f, 0.5f),
            ),
        )
        // Then a tag/sidecar fast-path save re-runs WITHOUT decoding — waveformOverview is null again.
        repository.saveAnalysis(
            trackId,
            AnalysisResult(analysisVersion = AnalysisResult.CURRENT_VERSION, bpm = 174f, musicalKey = "11A", beatGrid = null),
        )

        val loaded = repository.loadAnalysis(trackId)
        assertEquals(
            listOf(0.25f, 0.5f, 1f, 0.5f),
            loaded?.waveformOverview,
            "the stored overview must survive a null-carrying fast-path save",
        )
        assertEquals(null, loaded?.beatGrid, "the fast-path save's own fields still replace theirs")
    }

    @Test
    fun `Story 5_3 - a fresh detection overwrites the stored overview - merge-preserve is incoming-null-only`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://w4")
        val repository = AnalysisRepository(database)

        repository.saveAnalysis(
            trackId,
            AnalysisResult(
                analysisVersion = AnalysisResult.CURRENT_VERSION,
                bpm = 174f,
                musicalKey = "11A",
                beatGrid = BeatGrid.fromBpm(174f, 48_000),
                waveformOverview = listOf(0.25f, 0.5f, 1f, 0.5f),
            ),
        )
        // A genuine re-detection carries a fresh overview — the incoming value must win.
        repository.saveAnalysis(
            trackId,
            AnalysisResult(
                analysisVersion = AnalysisResult.CURRENT_VERSION,
                bpm = 174f,
                musicalKey = "11A",
                beatGrid = BeatGrid.fromBpm(174f, 48_000),
                waveformOverview = listOf(1f, 0.75f, 0.5f),
            ),
        )

        assertEquals(listOf(1f, 0.75f, 0.5f), repository.loadAnalysis(trackId)?.waveformOverview)
    }

    @Test
    fun `Story 5_3 - a corrupt waveform BLOB decodes to null - fail-closed on load, never a crash`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://w5")
        val repository = AnalysisRepository(database)
        // count=999 with a short tail -> exact-length check fails -> null (the resolver then
        // escalates to re-derivation; the gate self-heals the row).
        database.analysisQueries.insertOrReplace(
            track_id = trackId,
            bpm = 128.0,
            musical_key = "8A",
            beat_grid_start_frame = 0L,
            beat_grid_interval_frames = 22_500L,
            analysis_version = AnalysisResult.CURRENT_VERSION.toLong(),
            raw_bpm = null,
            decoded_total_frames = null,
            beat_grid_doc = null,
            outro_anatomy_doc = null,
            phrase_map_doc = null,
            structure_fingerprint = null,
            waveform_overview = byteArrayOf(0xE7.toByte(), 0x03, 0x00, 0x00, 0x40, 0x20, 0x00, 0x00),
        )

        assertEquals(null, repository.loadAnalysis(trackId)?.waveformOverview, "a malformed blob must fail closed to 'no overview'")
        assertEquals(128f, repository.loadAnalysis(trackId)?.bpm, "the rest of the row still loads fine")
    }

    @Test
    fun `Story 5_3 code review - a hostile BLOB whose count overflows Int decodes to null, never OOMs or throws`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://w6")
        val repository = AnalysisRepository(database)
        // count = 0x40000000 (1,073,741,824). In Int, `4 + count * 4` wraps to exactly 4 — this
        // 4-byte blob's own size — so the pre-fix exact-length check passed and `List(count)` OOM'd
        // or threw. Long arithmetic makes the expected length 4,294,967,300 != 4 -> fail closed null.
        database.analysisQueries.insertOrReplace(
            track_id = trackId,
            bpm = 128.0,
            musical_key = "8A",
            beat_grid_start_frame = 0L,
            beat_grid_interval_frames = 22_500L,
            analysis_version = AnalysisResult.CURRENT_VERSION.toLong(),
            raw_bpm = null,
            decoded_total_frames = null,
            beat_grid_doc = null,
            outro_anatomy_doc = null,
            phrase_map_doc = null,
            structure_fingerprint = null,
            waveform_overview = byteArrayOf(0x00, 0x00, 0x00, 0x40),
        )

        assertEquals(null, repository.loadAnalysis(trackId)?.waveformOverview, "an Int-overflowing count must fail closed to 'no overview'")
    }

    @Test
    fun `Story 6_1 - the additive structure docs and fingerprint round-trip through save and load (AD-26)`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://s1")
        val repository = AnalysisRepository(database)
        val result = AnalysisResult(
            analysisVersion = AnalysisResult.CURRENT_VERSION,
            bpm = 174f,
            musicalKey = "11A",
            beatGrid = BeatGrid(startFrame = 0L, intervalFrames = 16_552L),
            beatGridDoc = listOf<Byte>(1, 2, 3, 4),
            outroAnatomyDoc = listOf<Byte>(5, 6),
            phraseMapDoc = listOf<Byte>(7, 8, 9),
            structureFingerprint = "structure/spectral-flux-v1",
        )

        repository.saveAnalysis(trackId, result)
        val loaded = repository.loadAnalysis(trackId)

        // Structural (List) equality is the point of the doc type choice — a ByteArray would compare
        // by reference and every persisted doc would look "lost" after a reload (the 5-3 precedent).
        assertEquals(result, loaded)
        assertEquals(listOf<Byte>(1, 2, 3, 4), loaded?.beatGridDoc)
        assertEquals(listOf<Byte>(5, 6), loaded?.outroAnatomyDoc)
        assertEquals(listOf<Byte>(7, 8, 9), loaded?.phraseMapDoc)
        assertEquals("structure/spectral-flux-v1", loaded?.structureFingerprint)
    }

    @Test
    fun `Story 6_1 - a fast-path save with null structure preserves previously stored docs and fingerprint (merges, never nulls)`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://s2")
        val repository = AnalysisRepository(database)

        // A structure-capable capture pass first — it stored the derived docs + fingerprint.
        repository.saveAnalysis(
            trackId,
            AnalysisResult(
                analysisVersion = AnalysisResult.CURRENT_VERSION,
                bpm = 174f,
                musicalKey = "11A",
                beatGrid = BeatGrid.fromBpm(174f, 48_000),
                beatGridDoc = listOf<Byte>(10, 11),
                structureFingerprint = "structure/spectral-flux-v1",
            ),
        )
        // Then a tag/sidecar fast-path save re-runs WITHOUT a structure pass — all null again.
        repository.saveAnalysis(
            trackId,
            AnalysisResult(analysisVersion = AnalysisResult.CURRENT_VERSION, bpm = 174f, musicalKey = "11A", beatGrid = null),
        )

        val loaded = repository.loadAnalysis(trackId)
        assertEquals(listOf<Byte>(10, 11), loaded?.beatGridDoc, "the stored structure doc must survive a null-carrying fast-path save")
        assertEquals("structure/spectral-flux-v1", loaded?.structureFingerprint, "the stored fingerprint must survive a null-carrying fast-path save")
        assertEquals(null, loaded?.beatGrid, "the fast-path save's own fields still replace theirs")
    }

    @Test
    fun `Story 6_1 - a fresh structure capture overwrites the stored docs - merge-preserve is incoming-null-only`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://s3")
        val repository = AnalysisRepository(database)

        repository.saveAnalysis(
            trackId,
            AnalysisResult(
                analysisVersion = AnalysisResult.CURRENT_VERSION,
                bpm = 174f,
                musicalKey = "11A",
                beatGrid = BeatGrid.fromBpm(174f, 48_000),
                phraseMapDoc = listOf<Byte>(1, 1),
            ),
        )
        // A genuine re-capture carries a fresh doc — the incoming value must win.
        repository.saveAnalysis(
            trackId,
            AnalysisResult(
                analysisVersion = AnalysisResult.CURRENT_VERSION,
                bpm = 174f,
                musicalKey = "11A",
                beatGrid = BeatGrid.fromBpm(174f, 48_000),
                phraseMapDoc = listOf<Byte>(2, 2, 2),
            ),
        )

        assertEquals(listOf<Byte>(2, 2, 2), repository.loadAnalysis(trackId)?.phraseMapDoc)
    }

    @Test
    fun `Story 6_1 - a blank or oversized fingerprint is rejected to null (hostile input fails closed)`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://s4")
        val repository = AnalysisRepository(database)

        repository.saveAnalysis(
            trackId,
            AnalysisResult(
                analysisVersion = AnalysisResult.CURRENT_VERSION,
                bpm = 174f,
                musicalKey = "11A",
                beatGrid = BeatGrid.fromBpm(174f, 48_000),
                structureFingerprint = "x".repeat(200),
            ),
        )
        assertNull(repository.loadAnalysis(trackId)?.structureFingerprint, "an oversized fingerprint must not be persisted")

        // A blank fingerprint is equally not a derivation marker.
        repository.saveAnalysis(
            trackId,
            AnalysisResult(
                analysisVersion = AnalysisResult.CURRENT_VERSION,
                bpm = 174f,
                musicalKey = "11A",
                beatGrid = BeatGrid.fromBpm(174f, 48_000),
                structureFingerprint = "   ",
            ),
        )
        assertNull(repository.loadAnalysis(trackId)?.structureFingerprint, "a blank fingerprint must not be persisted")
    }

    private fun promotable() = AnalysisResult(
        analysisVersion = AnalysisResult.CURRENT_VERSION, bpm = 128f, musicalKey = "8A",
        beatGrid = BeatGrid(0L, 22_500L), rawBpm = 128f, waveformOverview = listOf(0.25f, 0.75f),
        decodedTotalFrames = 9_600_000L, beatGridDoc = listOf(1, 2, 3),
    )

    @Test
    fun `Story 7_3 - promotion replaces grid docs and fingerprint atomically and leaves MVP fields untouched`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://p")
        val repository = AnalysisRepository(database)
        repository.saveAnalysis(trackId, promotable())
        val expected = repository.loadAnalysis(trackId)!!

        val promoted = repository.promoteMeasuredStructureIfUnchanged(
            trackId, expected, BeatGrid(7_200L, 22_500L),
            gridDoc = listOf(9), phrase = listOf(8), outro = listOf(7), fingerprint = "structure/x",
        )

        assertEquals(true, promoted)
        assertEquals(
            expected.copy(beatGrid = BeatGrid(7_200L, 22_500L), beatGridDoc = listOf(9), phraseMapDoc = listOf(8),
                outroAnatomyDoc = listOf(7), structureFingerprint = "structure/x"),
            repository.loadAnalysis(trackId),
        )
    }

    @Test
    fun `Story 7_3 - a stale expected row discards promotion and writes nothing`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://q")
        val repository = AnalysisRepository(database)
        repository.saveAnalysis(trackId, promotable())
        val expected = repository.loadAnalysis(trackId)!!
        val newer = promotable().copy(bpm = 140f, rawBpm = 140f, beatGrid = BeatGrid(100L, 20_571L))
        repository.saveAnalysis(trackId, newer)
        val before = repository.loadAnalysis(trackId)

        val promoted = repository.promoteMeasuredStructureIfUnchanged(
            trackId, expected, BeatGrid(7_200L, 22_500L), listOf(9), listOf(8), listOf(7), "structure/x",
        )

        assertEquals(false, promoted)
        assertEquals(before, repository.loadAnalysis(trackId))
    }

    @Test
    fun `Story 7_3 - promotion refuses a stale-version or waveform-less expected row`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://r")
        val repository = AnalysisRepository(database)
        repository.saveAnalysis(trackId, promotable().copy(waveformOverview = null))
        val expected = repository.loadAnalysis(trackId)!!

        assertEquals(false, repository.promoteMeasuredStructureIfUnchanged(
            trackId, expected, BeatGrid(7_200L, 22_500L), listOf(9), listOf(8), null, "structure/x"))
        assertEquals(expected, repository.loadAnalysis(trackId))
    }
}
