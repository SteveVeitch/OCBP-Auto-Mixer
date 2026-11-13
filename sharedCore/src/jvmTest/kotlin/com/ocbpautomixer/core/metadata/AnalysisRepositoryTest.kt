package com.ocbpautomixer.core.metadata

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ocbpautomixer.core.analysis.AnalysisResult
import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.analysis.OwnerCueDoc
import com.ocbpautomixer.core.analysis.OwnerGridCalibrationDoc
import com.ocbpautomixer.core.analysis.PhraseMapDoc
import com.ocbpautomixer.core.analysis.SuggestCandidate
import com.ocbpautomixer.core.analysis.SuggestCandidatesDoc
import com.ocbpautomixer.core.analysis.effectiveGridOf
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
            owner_grid_calibration_doc = null,
            owner_cue_doc = null,
            suggest_candidates_doc = null,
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
            owner_grid_calibration_doc = null,
            owner_cue_doc = null,
            suggest_candidates_doc = null,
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

    // ---- Story 8.2 (AD-29/OGC FR-10/11): guarded owner-document writes ----

    /** A waveform-bearing, grid-bearing row whose phrase doc is a valid lattice on the committed grid. */
    private fun ownerRowFixture(): AnalysisResult {
        val bar = 22_500L * 4
        val phrase = PhraseMapDoc(
            boundaries = listOf(
                PhraseMapDoc.PhraseBoundary(startFrame = 0L, barCount = 4, label = PhraseMapDoc.PhraseLabel.INTRO),
                PhraseMapDoc.PhraseBoundary(startFrame = 4 * bar, barCount = 8, label = PhraseMapDoc.PhraseLabel.UP),
            ),
            confidence = 0.9f,
            gridStartFrame = 0L,
            gridIntervalFrames = 22_500L,
        )
        return AnalysisResult(
            analysisVersion = AnalysisResult.CURRENT_VERSION,
            bpm = 128f,
            musicalKey = "8A",
            beatGrid = BeatGrid(0L, 22_500L),
            waveformOverview = listOf(0.25f, 0.5f),
            decodedTotalFrames = 9_600_000L,
            phraseMapDoc = PhraseMapDoc.encode(phrase),
        )
    }

    @Test
    fun `Story 8_2 - the owner calibration write lands owner doc phrase and cue together and leaves the committed grid doc untouched`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://o1")
        val repository = AnalysisRepository(database)
        repository.saveAnalysis(trackId, ownerRowFixture())
        val expected = repository.loadAnalysis(trackId)!!
        val reBasedPhrase = PhraseMapDoc.encode(
            PhraseMapDoc.decode(expected.phraseMapDoc)!!.rebasedTo(BeatGrid(4_500L, 22_500L))!!,
        )
        val reSnappedCue = OwnerCueDoc.encode(OwnerCueDoc(exactFrame = 100_000L, snappedBarFrame = 94_500L, barIndex = 1L))
        val calibration = OwnerGridCalibrationDoc.encode(
            OwnerGridCalibrationDoc(anchorFrame = 4_500L, intervalFrames = 22_500L, timestampMs = 7L),
        )

        val saved = repository.saveOwnerGridCalibrationIfUnchanged(trackId, expected, calibration, reBasedPhrase, reSnappedCue)
        val loaded = repository.loadAnalysis(trackId)

        assertEquals(true, saved)
        assertEquals(calibration, loaded?.ownerGridCalibrationDoc, "the owner doc became visible")
        assertEquals(reBasedPhrase, loaded?.phraseMapDoc, "the re-based phrase became visible in the SAME write")
        assertEquals(reSnappedCue, loaded?.ownerCueDoc, "the re-snapped cue became visible in the SAME write")
        // The committed grid document and every MVP field are untouched by an owner write.
        assertEquals(expected.copy(phraseMapDoc = reBasedPhrase, ownerGridCalibrationDoc = calibration, ownerCueDoc = reSnappedCue), loaded)
    }

    @Test
    fun `Story 8_2 - a drifted expected row refuses the owner write and changes nothing`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://o2")
        val repository = AnalysisRepository(database)
        repository.saveAnalysis(trackId, ownerRowFixture())
        val expected = repository.loadAnalysis(trackId)!!
        // A concurrent engine save (a detection/refresh) landed between the load and the write.
        repository.saveAnalysis(trackId, ownerRowFixture().copy(bpm = 130f))
        val before = repository.loadAnalysis(trackId)

        val saved = repository.saveOwnerGridCalibrationIfUnchanged(
            trackId, expected,
            OwnerGridCalibrationDoc.encode(OwnerGridCalibrationDoc(anchorFrame = 1L, intervalFrames = 22_500L)), listOf(1), listOf(2),
        )

        assertEquals(false, saved, "the guarded write refuses on row drift")
        assertEquals(before, repository.loadAnalysis(trackId), "nothing was written")
    }

    @Test
    fun `Story 8_2 - latest calibration wins and the write survives a reload (kill-restart proxy)`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://o3")
        val repository = AnalysisRepository(database)
        repository.saveAnalysis(trackId, ownerRowFixture())
        val expected = repository.loadAnalysis(trackId)!!
        val first = OwnerGridCalibrationDoc.encode(OwnerGridCalibrationDoc(anchorFrame = 0L, intervalFrames = 22_500L, timestampMs = 1L))
        val second = OwnerGridCalibrationDoc.encode(OwnerGridCalibrationDoc(anchorFrame = 90_000L, intervalFrames = 22_500L, timestampMs = 2L))

        assertEquals(true, repository.saveOwnerGridCalibrationIfUnchanged(trackId, expected, first, expected.phraseMapDoc, null))
        val afterFirst = repository.loadAnalysis(trackId)!!
        assertEquals(first, afterFirst.ownerGridCalibrationDoc)
        assertEquals(expected.phraseMapDoc, afterFirst.phraseMapDoc, "a null-phrase payload means 'no phrase' — the fixture passes the existing doc")

        // Latest wins: a second save (against the refreshed expected row) replaces the doc.
        assertEquals(true, repository.saveOwnerGridCalibrationIfUnchanged(trackId, afterFirst, second, expected.phraseMapDoc, null))
        // Reload through a FRESH repository instance over the same database — the persistence path
        // a kill/restart takes — sees the latest doc.
        val reloaded = AnalysisRepository(database).loadAnalysis(trackId)!!
        assertEquals(second, reloaded.ownerGridCalibrationDoc)
    }

    @Test
    fun `Story 8_2 - clear paths remove the owner documents in one write`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://o4")
        val repository = AnalysisRepository(database)
        repository.saveAnalysis(trackId, ownerRowFixture())
        val expected = repository.loadAnalysis(trackId)!!
        val calibration = OwnerGridCalibrationDoc.encode(OwnerGridCalibrationDoc(anchorFrame = 0L, intervalFrames = 22_500L))
        val cue = OwnerCueDoc.encode(OwnerCueDoc(exactFrame = 50_000L, snappedBarFrame = 45_000L, barIndex = 1L))
        val reBased = PhraseMapDoc.encode(PhraseMapDoc.decode(expected.phraseMapDoc)!!.rebasedTo(BeatGrid(0L, 22_500L))!!)
        assertEquals(true, repository.saveOwnerGridCalibrationIfUnchanged(trackId, expected, calibration, reBased, cue))

        val clearedRow = repository.loadAnalysis(trackId)!!
        // Clearing the calibration re-bases the phrase back onto the committed grid in the SAME write.
        val phraseBack = PhraseMapDoc.encode(PhraseMapDoc.decode(reBased)!!.rebasedTo(BeatGrid(0L, 22_500L))!!)
        assertEquals(true, repository.clearOwnerGridCalibrationIfUnchanged(trackId, clearedRow, phraseBack, cue))
        val afterClear = repository.loadAnalysis(trackId)!!
        assertNull(afterClear.ownerGridCalibrationDoc, "the owner calibration is removed")
        assertEquals(phraseBack, afterClear.phraseMapDoc)
        assertEquals(cue, afterClear.ownerCueDoc, "clearing the calibration does not silently drop the cue")

        assertEquals(true, repository.clearOwnerCueIfUnchanged(trackId, afterClear))
        assertNull(repository.loadAnalysis(trackId)?.ownerCueDoc, "clearing removes the cue doc")
    }

    @Test
    fun `Story 8_2 - a detection save merge-preserves the owner columns (Never-Overwritten Rule)`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://o5")
        val repository = AnalysisRepository(database)
        repository.saveAnalysis(trackId, ownerRowFixture())
        val expected = repository.loadAnalysis(trackId)!!
        val calibration = OwnerGridCalibrationDoc.encode(OwnerGridCalibrationDoc(anchorFrame = 0L, intervalFrames = 22_500L))
        val cue = OwnerCueDoc.encode(OwnerCueDoc(exactFrame = 50_000L, snappedBarFrame = 45_000L, barIndex = 1L))
        assertEquals(true, repository.saveOwnerGridCalibrationIfUnchanged(trackId, expected, calibration, expected.phraseMapDoc, cue))

        // A fresh DETECTION save carries no owner docs (they are never set by engine writes) and
        // must never blank the stored ones — merge-preserve like the waveform.
        repository.saveAnalysis(
            trackId,
            ownerRowFixture().copy(
                bpm = 174f,
                rawBpm = 174f,
                beatGrid = BeatGrid.fromBpm(174f, 48_000),
                waveformOverview = listOf(1f),
                decodedTotalFrames = 12_000_000L,
            ),
        )

        val loaded = repository.loadAnalysis(trackId)!!
        assertEquals(calibration, loaded.ownerGridCalibrationDoc, "the owner calibration survives a detection save")
        assertEquals(cue, loaded.ownerCueDoc, "the owner cue survives a detection save")
        assertEquals(174f, loaded.bpm, "the detection save's own fields still replace theirs")
    }

    @Test
    fun `Story 8_2 - owner writes are refused without analysis (no waveform, no grid, or no row)`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://o6")
        val repository = AnalysisRepository(database)
        val calibration = OwnerGridCalibrationDoc.encode(OwnerGridCalibrationDoc(anchorFrame = 0L, intervalFrames = 22_500L))

        // No analysis row at all.
        assertEquals(false, repository.saveOwnerGridCalibrationIfUnchanged(
            trackId, ownerRowFixture(), calibration, null, null), "no row = no Effective Grid")
        // A waveform-less row (the tag fast-path shape) is not a calibration target.
        repository.saveAnalysis(
            trackId,
            AnalysisResult(
                analysisVersion = AnalysisResult.CURRENT_VERSION, bpm = 128f, musicalKey = "8A",
                beatGrid = BeatGrid(0L, 22_500L),
            ),
        )
        val waveformLess = repository.loadAnalysis(trackId)!!
        assertEquals(false, repository.saveOwnerGridCalibrationIfUnchanged(
            trackId, waveformLess, calibration, null, null), "no waveform = not an analyzed row")

        // A gridless row has no Effective Grid either.
        repository.saveAnalysis(trackId, ownerRowFixture().copy(beatGrid = null))
        val gridless = repository.loadAnalysis(trackId)!!
        assertEquals(false, repository.saveOwnerCueIfUnchanged(
            trackId, gridless, OwnerCueDoc.encode(OwnerCueDoc(exactFrame = 1L))), "no grid = no lattice to snap to")
    }

    @Test
    fun `Story 8_2 - an oversized hostile owner BLOB fails closed to absent on load`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://o7")
        val repository = AnalysisRepository(database)
        repository.saveAnalysis(trackId, ownerRowFixture())
        // Bypass the API and plant an oversized garbage owner BLOB directly (hostile DB state).
        database.analysisQueries.updateOwnerGridCalibration(
            owner_grid_calibration_doc = ByteArray(MAX_DOC_TEST_BYTES + 1) { 0x42 },
            phrase_map_doc = null,
            owner_cue_doc = ByteArray(MAX_DOC_TEST_BYTES + 1) { 0x42 },
            track_id = trackId,
            analysis_version = AnalysisResult.CURRENT_VERSION.toLong(),
        )

        val loaded = repository.loadAnalysis(trackId)!!
        assertNull(loaded.ownerGridCalibrationDoc, "an oversized owner BLOB reads as absent (fail-closed)")
        assertNull(loaded.ownerCueDoc, "an oversized owner BLOB reads as absent (fail-closed)")
        assertEquals(BeatGrid(0L, 22_500L), effectiveGridOf(loaded), "fail-closed owner doc → the committed grid schedules")
        // The rest of the row still loads fine.
        assertEquals(128f, loaded.bpm)
    }

    // ---- Story 8.4 (OGC FR-6/AD-29): the additive Suggest candidate document ----

    private fun suggestBytes(barLineFrame: Long = 270_000L) = SuggestCandidatesDoc.encode(
        SuggestCandidatesDoc(
            steadyStartFrame = 90_000L,
            candidates = listOf(
                SuggestCandidate(barLineFrame = barLineFrame, candidateIndex = 2, relativeMass = 0.75f),
            ),
        ),
    )

    @Test
    fun `Story 8_4 - the suggest candidate document round-trips through save and load`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://su1")
        val repository = AnalysisRepository(database)
        val result = AnalysisResult(
            analysisVersion = AnalysisResult.CURRENT_VERSION,
            bpm = 128f,
            musicalKey = "8A",
            beatGrid = BeatGrid(90_000L, 22_500L),
            suggestCandidatesDoc = suggestBytes(),
        )

        repository.saveAnalysis(trackId, result)

        assertEquals(result, repository.loadAnalysis(trackId))
        assertEquals(suggestBytes(), repository.loadAnalysis(trackId)?.suggestCandidatesDoc)
    }

    @Test
    fun `Story 8_4 - a fast-path save with a null document preserves the stored candidates (merges, never nulls)`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://su2")
        val repository = AnalysisRepository(database)

        repository.saveAnalysis(
            trackId,
            AnalysisResult(
                analysisVersion = AnalysisResult.CURRENT_VERSION, bpm = 128f, musicalKey = "8A",
                beatGrid = BeatGrid(90_000L, 22_500L), suggestCandidatesDoc = suggestBytes(),
            ),
        )
        // The tag/sidecar fast-path never captures structure — every optional doc is null again.
        repository.saveAnalysis(
            trackId,
            AnalysisResult(analysisVersion = AnalysisResult.CURRENT_VERSION, bpm = 128f, musicalKey = "8A", beatGrid = null),
        )

        assertEquals(
            suggestBytes(),
            repository.loadAnalysis(trackId)?.suggestCandidatesDoc,
            "a null-carrying fast-path save must never clear the previously captured candidates",
        )
    }

    @Test
    fun `Story 8_4 - the capture publish writes the candidates in the SAME guarded write as grid phrase and outro`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://su3")
        val repository = AnalysisRepository(database)
        repository.saveAnalysis(trackId, ownerRowFixture())
        val expected = repository.loadAnalysis(trackId)!!
        val candidates = suggestBytes(barLineFrame = 450_000L)

        val published = repository.updateOptionalStructureIfUnchanged(
            trackId, expected, grid = listOf(1), phrase = listOf(2), outro = listOf(3), suggest = candidates,
        )

        assertEquals(true, published)
        assertEquals(
            expected.copy(beatGridDoc = listOf(1), phraseMapDoc = listOf(2), outroAnatomyDoc = listOf(3), suggestCandidatesDoc = candidates),
            repository.loadAnalysis(trackId),
            "candidate evidence becomes visible with the structure it was measured alongside",
        )
    }

    @Test
    fun `Story 8_4 - a publish that captured nothing leaves the stored candidates untouched`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://su4")
        val repository = AnalysisRepository(database)
        repository.saveAnalysis(trackId, ownerRowFixture().copy(suggestCandidatesDoc = suggestBytes()))
        val expected = repository.loadAnalysis(trackId)!!

        // The marker-repair path carries no `suggest` argument: the default is the expected row's
        // own bytes, so the column is written unchanged.
        assertEquals(true, repository.updateOptionalStructureIfUnchanged(trackId, expected, grid = listOf(1)))

        assertEquals(suggestBytes(), repository.loadAnalysis(trackId)?.suggestCandidatesDoc)
    }

    @Test
    fun `Story 8_4 - a drifted expected row discards the publish and writes no candidates`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://su5")
        val repository = AnalysisRepository(database)
        repository.saveAnalysis(trackId, ownerRowFixture())
        val expected = repository.loadAnalysis(trackId)!!
        repository.saveAnalysis(trackId, expected.copy(bpm = 140f))
        val before = repository.loadAnalysis(trackId)

        val published = repository.updateOptionalStructureIfUnchanged(trackId, expected, suggest = suggestBytes())

        assertEquals(false, published, "a stale expected row never publishes")
        assertEquals(before, repository.loadAnalysis(trackId), "nothing was written")
        assertNull(repository.loadAnalysis(trackId)?.suggestCandidatesDoc)
    }

    @Test
    fun `Story 8_4 - promotion and capture publish change only the candidates on an owner-calibrated row`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://su6")
        val repository = AnalysisRepository(database)
        repository.saveAnalysis(trackId, ownerRowFixture())
        val baseRow = repository.loadAnalysis(trackId)!!
        val calibration = OwnerGridCalibrationDoc.encode(
            OwnerGridCalibrationDoc(anchorFrame = 4_500L, intervalFrames = 22_500L, timestampMs = 7L),
        )
        val cue = OwnerCueDoc.encode(OwnerCueDoc(exactFrame = 100_000L, snappedBarFrame = 90_000L, barIndex = 2L))
        assertEquals(
            true,
            repository.saveOwnerGridCalibrationIfUnchanged(
                trackId, baseRow, calibration, PhraseMapDoc.encode(PhraseMapDoc.decode(baseRow.phraseMapDoc)!!.rebasedTo(BeatGrid(4_500L, 22_500L))!!), cue,
            ),
        )
        val ownerRow = repository.loadAnalysis(trackId)!!

        val refreshed = suggestBytes(barLineFrame = 540_000L)
        assertEquals(
            true,
            repository.updateOptionalStructureIfUnchanged(trackId, ownerRow, grid = listOf(9), suggest = refreshed),
        )
        val afterCapture = repository.loadAnalysis(trackId)!!
        assertEquals(calibration, afterCapture.ownerGridCalibrationDoc, "an engine capture never touches the owner grid")
        assertEquals(cue, afterCapture.ownerCueDoc, "an engine capture never touches the owner cue")
        assertEquals(refreshed, afterCapture.suggestCandidatesDoc, "only the candidate evidence changes")

        val promoted = suggestBytes(barLineFrame = 630_000L)
        assertEquals(
            true,
            repository.promoteMeasuredStructureIfUnchanged(
                trackId, afterCapture, BeatGrid(9_000L, 22_500L), gridDoc = listOf(5),
                phrase = null, outro = null, fingerprint = "structure/x", suggest = promoted,
            ),
        )
        val afterPromotion = repository.loadAnalysis(trackId)!!
        assertEquals(calibration, afterPromotion.ownerGridCalibrationDoc, "promotion never touches the owner grid")
        assertEquals(cue, afterPromotion.ownerCueDoc, "promotion never touches the owner cue")
        assertEquals(promoted, afterPromotion.suggestCandidatesDoc, "promotion publishes its own capture's candidates")
    }

    @Test
    fun `Story 8_4 - an oversized hostile suggest BLOB fails closed to absent on load`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "content://su7")
        val repository = AnalysisRepository(database)
        repository.saveAnalysis(trackId, ownerRowFixture())
        // Bypass the API and plant an oversized garbage candidate BLOB directly (hostile DB state).
        database.analysisQueries.updateOptionalStructureDocuments(
            beat_grid_doc = null,
            phrase_map_doc = null,
            outro_anatomy_doc = null,
            structure_fingerprint = null,
            suggest_candidates_doc = ByteArray(MAX_DOC_TEST_BYTES + 1) { 0x42 },
            track_id = trackId,
            analysis_version = AnalysisResult.CURRENT_VERSION.toLong(),
        )

        val loaded = repository.loadAnalysis(trackId)!!
        assertNull(loaded.suggestCandidatesDoc, "an oversized candidate BLOB reads as absent (fail-closed)")
        assertEquals(128f, loaded.bpm, "the rest of the row still loads fine")
    }

    private companion object {
        /** Mirrors AnalysisRepository.MAX_STRUCTURE_DOC_BYTES (private) — one byte over fails closed. */
        const val MAX_DOC_TEST_BYTES = 1 shl 20
    }
}
