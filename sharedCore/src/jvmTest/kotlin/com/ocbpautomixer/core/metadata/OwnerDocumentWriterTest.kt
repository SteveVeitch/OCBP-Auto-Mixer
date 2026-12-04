package com.ocbpautomixer.core.metadata

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ocbpautomixer.core.analysis.AnalysisResult
import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.analysis.BeatGridDoc
import com.ocbpautomixer.core.analysis.OwnerCueDoc
import com.ocbpautomixer.core.analysis.OwnerGridCalibrationDoc
import com.ocbpautomixer.core.analysis.OwnerGridCalibrationRequest
import com.ocbpautomixer.core.analysis.PhraseMapDoc
import com.ocbpautomixer.core.metadata.db.AppDatabase
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Story 8.2: [OwnerDocumentWriter]'s orchestration over the guarded repository writes — the
 * AD-29 ±2% micro-stretch bound (exact Long math, evaluated against the then-Effective Grid),
 * the AD-30 lattice lock (pre-anchor cue rejection), the atomic re-base + re-snap computation,
 * provenance stamping, and the Saved/Rejected/Discarded outcomes.
 */
class OwnerDocumentWriterTest {

    private fun inMemoryDatabase(): AppDatabase {
        val driver: SqlDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties())
        AppDatabase.Schema.create(driver)
        return AppDatabase(driver)
    }

    private fun insertTrack(database: AppDatabase, uri: String): Long {
        database.tracksQueries.insertOrIgnore(uri = uri, file_name = "$uri.mp3", title = "Title")
        return database.tracksQueries.trackIdByUri(uri).executeAsOne()
    }

    private val committedGrid = BeatGrid(0L, 22_500L)
    private val bar = committedGrid.intervalFrames * 4L

    /** An analyzed row: waveform-bearing, committed grid, a valid phrase lattice on the committed grid. */
    private fun analyzedRow(phraseOnGrid: BeatGrid = committedGrid): AnalysisResult {
        val barOfPhrase = phraseOnGrid.intervalFrames * 4L
        val phrase = PhraseMapDoc(
            boundaries = listOf(
                PhraseMapDoc.PhraseBoundary(startFrame = phraseOnGrid.startFrame, barCount = 4, label = PhraseMapDoc.PhraseLabel.INTRO),
                PhraseMapDoc.PhraseBoundary(startFrame = phraseOnGrid.startFrame + 4 * barOfPhrase, barCount = 8, label = PhraseMapDoc.PhraseLabel.UP),
            ),
            confidence = 0.9f,
            gridStartFrame = phraseOnGrid.startFrame,
            gridIntervalFrames = phraseOnGrid.intervalFrames,
        )
        return AnalysisResult(
            analysisVersion = AnalysisResult.CURRENT_VERSION,
            bpm = 128f,
            musicalKey = "8A",
            beatGrid = committedGrid,
            waveformOverview = listOf(0.25f, 0.5f),
            decodedTotalFrames = 9_600_000L,
            beatGridDoc = BeatGridDoc.encode(BeatGridDoc(0L, 22_500L, 1f, BeatGridDoc.GridSource.BPM_FALLBACK)),
            phraseMapDoc = PhraseMapDoc.encode(phrase),
        )
    }

    private fun newWriter(database: AppDatabase, nowMs: Long = 1_762_000_000_000L): OwnerDocumentWriter =
        OwnerDocumentWriter(AnalysisRepository(database), clockMs = { nowMs })

    // ---- saveGridCalibration ----

    @Test
    fun `a calibration within the bound writes owner doc re-based phrase and re-snapped cue atomically`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "file:///w1.wav")
        val repository = AnalysisRepository(database)
        val withCue = analyzedRow().copy(ownerCueDoc = OwnerCueDoc.encode(OwnerCueDoc(exactFrame = 100_000L, snappedBarFrame = 90_000L, barIndex = 2L)))
        repository.saveAnalysis(trackId, withCue)
        val writer = newWriter(database)

        // Anchor moves half a beat in (4_500); the interval is unchanged (Δ0 — inside the bound).
        val outcome = writer.saveGridCalibration(
            trackId,
            OwnerGridCalibrationRequest(
                anchorFrame = 4_500L,
                intervalFrames = 22_500L,
                primitivesApplied = listOf(com.ocbpautomixer.core.analysis.OwnerCalibrationPrimitive.BAR_INDEX_NUDGE),
            ),
        )

        assertEquals(OwnerDocumentOutcome.Saved, outcome)
        val loaded = repository.loadAnalysis(trackId)!!
        val calibration = OwnerGridCalibrationDoc.decode(loaded.ownerGridCalibrationDoc)!!
        assertEquals(4_500L, calibration.anchorFrame)
        assertEquals(22_500L, calibration.intervalFrames)
        assertEquals(listOf(com.ocbpautomixer.core.analysis.OwnerCalibrationPrimitive.BAR_INDEX_NUDGE), calibration.primitivesApplied, "provenance: primitives applied")
        assertEquals(BeatGridDoc.decode(withCue.beatGridDoc)?.derivationFingerprint, calibration.priorGridFingerprint, "provenance: the prior grid fingerprint")
        assertEquals(1_762_000_000_000L, calibration.timestampMs, "provenance: the injected clock stamps the wall-clock time")
        assertEquals(OwnerGridCalibrationDoc.MARKER, calibration.marker)
        // The committed grid document is untouched by an owner write.
        assertEquals(withCue.beatGridDoc, loaded.beatGridDoc)
        assertEquals(withCue.beatGrid, loaded.beatGrid)
        // The phrase map is re-based onto the new Effective Grid in the SAME write.
        val reBasedPhrase = PhraseMapDoc.decode(loaded.phraseMapDoc, BeatGrid(4_500L, 22_500L))!!
        assertEquals(listOf(4, 8), reBasedPhrase.boundaries.map { it.barCount }, "the block chain is preserved")
        assertEquals(4_500L, reBasedPhrase.boundaries[0].startFrame, "boundary 0 = the owner anchor")
        assertEquals(PhraseMapDoc.OWNER_REBASED_MARKER, reBasedPhrase.ownerRebasedMarker)
        // The cue is re-snapped against the NEW grid, its exact frame intact.
        val cue = OwnerCueDoc.decode(loaded.ownerCueDoc)!!
        assertEquals(100_000L, cue.exactFrame, "the owner's exact frame never silently moves")
        assertEquals(94_500L, cue.snappedBarFrame, "re-snapped to the containing bar line of the new grid (4_500 + 90_000)")
        assertEquals(2L, cue.barIndex)
        assertEquals(PhraseMapDoc.PhraseLabel.INTRO, cue.phraseLabel, "the phrase reading recomputed against the re-based map")
    }

    @Test
    fun `the ±2 percent micro-stretch bound is exact Long math against the then-Effective interval`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "file:///w2.wav")
        val repository = AnalysisRepository(database)
        repository.saveAnalysis(trackId, analyzedRow())
        val writer = newWriter(database)

        // Δ450 on 22_500 is EXACTLY 2%: 450·50 == 22_500 → inside (inclusive).
        assertEquals(
            OwnerDocumentOutcome.Saved,
            writer.saveGridCalibration(trackId, OwnerGridCalibrationRequest(0L, 22_050L)),
            "the bound is inclusive",
        )
        assertEquals(
            22_050L,
            OwnerGridCalibrationDoc.decode(repository.loadAnalysis(trackId)!!.ownerGridCalibrationDoc)!!.intervalFrames,
        )

        // The bound re-evaluates against the THEN-Effective interval (now 22_050): Δ441 is exactly
        // 2% of 22_050 (441·50 == 22_050) → inside.
        assertEquals(
            OwnerDocumentOutcome.Saved,
            writer.saveGridCalibration(trackId, OwnerGridCalibrationRequest(0L, 22_491L)),
            "a stretch back is measured against the current effective interval",
        )
        // One frame over the bound (relative to the then-Effective 22_491) is rejected with
        // nothing written: Δ450 → 450·50 == 22_500 > 22_491.
        val before = repository.loadAnalysis(trackId)!!
        assertEquals(
            OwnerDocumentOutcome.Rejected(OwnerDocumentOutcome.Rejected.Reason.INTERVAL_BOUND),
            writer.saveGridCalibration(trackId, OwnerGridCalibrationRequest(0L, 22_041L)),
        )
        assertEquals(
            OwnerDocumentOutcome.Rejected(OwnerDocumentOutcome.Rejected.Reason.INTERVAL_BOUND),
            writer.saveGridCalibration(trackId, OwnerGridCalibrationRequest(0L, 22_941L)),
        )
        assertEquals(before, repository.loadAnalysis(trackId), "a rejected bound writes NOTHING")
    }

    @Test
    fun `a calibration on an unanalyzed or gridless row is rejected with nothing written`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "file:///w3.wav")
        val repository = AnalysisRepository(database)
        val writer = newWriter(database)

        assertEquals(
            OwnerDocumentOutcome.Rejected(OwnerDocumentOutcome.Rejected.Reason.NO_EFFECTIVE_GRID),
            writer.saveGridCalibration(trackId, OwnerGridCalibrationRequest(0L, 22_500L)),
            "no analysis row = no Effective Grid",
        )

        // The clear paths carry the same deterministic semantics (never the retry-inviting
        // Discarded for a row that simply is not there).
        assertEquals(
            OwnerDocumentOutcome.Rejected(OwnerDocumentOutcome.Rejected.Reason.NO_EFFECTIVE_GRID),
            writer.clearGridCalibration(trackId),
            "no analysis row = no Effective Grid, on the clear path too",
        )
        assertEquals(
            OwnerDocumentOutcome.Rejected(OwnerDocumentOutcome.Rejected.Reason.NO_EFFECTIVE_GRID),
            writer.clearCue(trackId),
        )

        // A gridless analyzed row (no decodable committed grid) is equally not calibratable.
        repository.saveAnalysis(
            trackId,
            AnalysisResult(
                analysisVersion = AnalysisResult.CURRENT_VERSION, bpm = 128f, musicalKey = "8A",
                beatGrid = null, waveformOverview = listOf(0.5f),
            ),
        )
        assertEquals(
            OwnerDocumentOutcome.Rejected(OwnerDocumentOutcome.Rejected.Reason.NO_EFFECTIVE_GRID),
            writer.saveGridCalibration(trackId, OwnerGridCalibrationRequest(0L, 22_500L)),
        )
        assertNull(repository.loadAnalysis(trackId)?.ownerGridCalibrationDoc, "nothing written")
    }

    @Test
    fun `a failed guarded write surfaces as Discarded`() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties())
        AppDatabase.Schema.create(driver)
        // A deterministic sabotage: EVERY analysis UPDATE aborts, so the writer's guarded writes
        // fail AFTER their load — the Discarded mapping, single-threaded (the setup uses
        // INSERT OR REPLACE, which is not an UPDATE and still works). clearCue needs a cue
        // PRESENT to attempt its guarded write (a cueless row idempotently short-circuits).
        driver.execute(null, "CREATE TRIGGER refuse_analysis_update BEFORE UPDATE ON analysis BEGIN SELECT RAISE(ABORT, 'refused'); END;", 0)
        val database = AppDatabase(driver)
        val trackId = insertTrack(database, "file:///w4.wav")
        val repository = AnalysisRepository(database)
        val withCue = analyzedRow().copy(ownerCueDoc = OwnerCueDoc.encode(OwnerCueDoc(exactFrame = 100_000L, snappedBarFrame = 90_000L, barIndex = 2L)))
        repository.saveAnalysis(trackId, withCue)
        val writer = newWriter(database)

        assertEquals(
            OwnerDocumentOutcome.Discarded,
            writer.saveGridCalibration(trackId, OwnerGridCalibrationRequest(0L, 22_500L)),
        )
        assertEquals(
            OwnerDocumentOutcome.Discarded,
            writer.saveCue(trackId, 45_000L),
        )
        assertEquals(
            OwnerDocumentOutcome.Discarded,
            writer.clearCue(trackId),
        )
        assertEquals(withCue, repository.loadAnalysis(trackId), "nothing was written")
    }

    // ---- saveCue ----

    @Test
    fun `a cue save before the grid anchor is rejected (lattice-locked) with nothing written`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "file:///w5.wav")
        val repository = AnalysisRepository(database)
        // A committed grid whose anchor is NOT file zero: nothing before frame 20_000 is on the
        // lattice (a bar 1 at frame 0 would make every frame post-anchor).
        val anchoredGrid = BeatGrid(20_000L, 22_500L)
        val phrase = PhraseMapDoc(
            boundaries = listOf(
                PhraseMapDoc.PhraseBoundary(startFrame = 20_000L, barCount = 4, label = PhraseMapDoc.PhraseLabel.INTRO),
            ),
            confidence = 0.9f,
            gridStartFrame = 20_000L,
            gridIntervalFrames = 22_500L,
        )
        repository.saveAnalysis(
            trackId,
            analyzedRow().copy(beatGrid = anchoredGrid, phraseMapDoc = PhraseMapDoc.encode(phrase)),
        )
        val writer = newWriter(database)

        assertEquals(
            OwnerDocumentOutcome.Rejected(OwnerDocumentOutcome.Rejected.Reason.PRE_ANCHOR),
            writer.saveCue(trackId, 1_000L),
            "a raw frame before the grid anchor is lattice-locked",
        )
        assertNull(repository.loadAnalysis(trackId)?.ownerCueDoc, "nothing written")
    }

    @Test
    fun `a cue save snaps to the containing bar line and reads the phrase block`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "file:///w6.wav")
        val repository = AnalysisRepository(database)
        repository.saveAnalysis(trackId, analyzedRow())
        val writer = newWriter(database)

        // bar = 90_000; bar 1 = 0, bar 2 = 90_000, bar 5 = 360_000 (the UP block starts there).
        assertEquals(OwnerDocumentOutcome.Saved, writer.saveCue(trackId, 100_000L))
        var cue = OwnerCueDoc.decode(repository.loadAnalysis(trackId)!!.ownerCueDoc)!!
        assertEquals(100_000L, cue.exactFrame)
        assertEquals(90_000L, cue.snappedBarFrame, "the cue anchors at its own containing bar line")
        assertEquals(2L, cue.barIndex)
        assertEquals(PhraseMapDoc.PhraseLabel.INTRO, cue.phraseLabel, "bar 2 sits in the INTRO block")

        // Re-setting replaces (one cue per track) and the reading follows the map.
        assertEquals(OwnerDocumentOutcome.Saved, writer.saveCue(trackId, 400_000L))
        cue = OwnerCueDoc.decode(repository.loadAnalysis(trackId)!!.ownerCueDoc)!!
        assertEquals(400_000L, cue.exactFrame)
        assertEquals(360_000L, cue.snappedBarFrame)
        assertEquals(5L, cue.barIndex)
        assertEquals(PhraseMapDoc.PhraseLabel.UP, cue.phraseLabel, "bar 5 sits in the UP block")
    }

    @Test
    fun `a cue save on an owner-calibrated row snaps against the OWNER grid`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "file:///w7.wav")
        val repository = AnalysisRepository(database)
        repository.saveAnalysis(trackId, analyzedRow())
        val writer = newWriter(database)
        assertEquals(OwnerDocumentOutcome.Saved, writer.saveGridCalibration(trackId, OwnerGridCalibrationRequest(anchorFrame = 4_500L, intervalFrames = 22_500L)))

        // exactFrame 100_000 on the OWNER grid (anchor 4_500, bar 90_000): containing bar line 94_500.
        assertEquals(OwnerDocumentOutcome.Saved, writer.saveCue(trackId, 100_000L))
        val cue = OwnerCueDoc.decode(repository.loadAnalysis(trackId)!!.ownerCueDoc)!!
        assertEquals(94_500L, cue.snappedBarFrame, "the lattice is the Effective (owner) grid, not the committed one")
        assertEquals(2L, cue.barIndex)
    }

    // ---- clearGridCalibration / clearCue ----

    @Test
    fun `clear re-bases the phrase back onto the committed grid and re-snaps the cue against it`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "file:///w8.wav")
        val repository = AnalysisRepository(database)
        val withCue = analyzedRow().copy(ownerCueDoc = OwnerCueDoc.encode(OwnerCueDoc(exactFrame = 100_000L, snappedBarFrame = 94_500L, barIndex = 2L)))
        repository.saveAnalysis(trackId, withCue)
        val writer = newWriter(database)
        assertEquals(OwnerDocumentOutcome.Saved, writer.saveGridCalibration(trackId, OwnerGridCalibrationRequest(anchorFrame = 4_500L, intervalFrames = 22_500L)))
        assertNotNull(OwnerGridCalibrationDoc.decode(repository.loadAnalysis(trackId)!!.ownerGridCalibrationDoc), "precondition: calibrated")

        assertEquals(OwnerDocumentOutcome.Saved, writer.clearGridCalibration(trackId))

        val cleared = repository.loadAnalysis(trackId)!!
        assertNull(cleared.ownerGridCalibrationDoc, "the owner calibration is removed")
        val phrase = PhraseMapDoc.decode(cleared.phraseMapDoc, committedGrid)!!
        assertEquals(0L, phrase.boundaries[0].startFrame, "the phrase is re-based back onto the COMMITTED grid")
        assertEquals(committedGrid.startFrame, phrase.gridStartFrame)
        assertEquals(PhraseMapDoc.OWNER_REBASED_MARKER, phrase.ownerRebasedMarker, "still an owner-re-based document (owner-action provenance)")
        val cue = OwnerCueDoc.decode(cleared.ownerCueDoc)!!
        assertEquals(100_000L, cue.exactFrame, "the exact frame survives both directions")
        assertEquals(90_000L, cue.snappedBarFrame, "re-snapped against the committed grid")
    }

    @Test
    fun `clearing an uncalibrated row is an idempotent no-op that never stamps the phrase doc`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "file:///w9.wav")
        val repository = AnalysisRepository(database)
        val row = analyzedRow()
        repository.saveAnalysis(trackId, row)
        val writer = newWriter(database)

        assertEquals(OwnerDocumentOutcome.Saved, writer.clearGridCalibration(trackId), "the requested end state already holds")
        assertEquals(row, repository.loadAnalysis(trackId), "nothing changed — no spurious owner-rebased marker, no write")
    }

    @Test
    fun `clearCue removes the cue document`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "file:///w10.wav")
        val repository = AnalysisRepository(database)
        val row = analyzedRow().copy(ownerCueDoc = OwnerCueDoc.encode(OwnerCueDoc(exactFrame = 100_000L, snappedBarFrame = 90_000L, barIndex = 2L)))
        repository.saveAnalysis(trackId, row)
        val writer = newWriter(database)

        assertEquals(OwnerDocumentOutcome.Saved, writer.clearCue(trackId))
        assertNull(repository.loadAnalysis(trackId)?.ownerCueDoc, "clearing removes the cue (absence = no preference)")
    }

    @Test
    fun `a re-snap-degenerate cue keeps its exact frame with a null snapped reading`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "file:///w11.wav")
        val repository = AnalysisRepository(database)
        val withCue = analyzedRow().copy(ownerCueDoc = OwnerCueDoc.encode(OwnerCueDoc(exactFrame = 10_000L, snappedBarFrame = 0L, barIndex = 1L)))
        repository.saveAnalysis(trackId, withCue)
        val writer = newWriter(database)

        // The calibration moves the anchor PAST the cue's exact frame (10_000 → anchor 20_000).
        assertEquals(OwnerDocumentOutcome.Saved, writer.saveGridCalibration(trackId, OwnerGridCalibrationRequest(anchorFrame = 20_000L, intervalFrames = 22_500L)))

        val cue = OwnerCueDoc.decode(repository.loadAnalysis(trackId)!!.ownerCueDoc)!!
        assertEquals(10_000L, cue.exactFrame, "the exact frame never silently moves")
        assertNull(cue.snappedBarFrame, "an honest null reading (before bar 1) — never silently removed")
        assertNull(cue.barIndex)
        assertNull(cue.phraseLabel)
        assertEquals(cue, OwnerCueDoc.decode(repository.loadAnalysis(trackId)?.ownerCueDoc), "the degenerate doc still decodes from storage")
    }

    @Test
    fun `a degenerate committed grid is no usable grid for a calibration (never a misleading INTERVAL_BOUND)`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "file:///w12.wav")
        val repository = AnalysisRepository(database)
        // A degenerate committed grid (interval 0 — e.g. fromBpm's BPM-less sentinel) is non-null
        // so it passes the bare presence checks; the micro-stretch bound must never be what
        // rejects it.
        val degenerate = analyzedRow().copy(
            beatGrid = BeatGrid(0L, 0L),
            beatGridDoc = BeatGridDoc.encode(BeatGridDoc(0L, 0L, 0f, BeatGridDoc.GridSource.LOW_CONFIDENCE)),
        )
        repository.saveAnalysis(trackId, degenerate)
        val writer = newWriter(database)

        assertEquals(
            OwnerDocumentOutcome.Rejected(OwnerDocumentOutcome.Rejected.Reason.NO_EFFECTIVE_GRID),
            writer.saveGridCalibration(trackId, OwnerGridCalibrationRequest(0L, 22_500L)),
        )
        assertEquals(degenerate, repository.loadAnalysis(trackId), "nothing was written")
    }

    @Test
    fun `a degenerate committed grid is no usable grid for a cue save (nothing snaps, nothing writes)`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "file:///w13.wav")
        val repository = AnalysisRepository(database)
        val degenerate = analyzedRow().copy(
            beatGrid = BeatGrid(0L, 0L),
            beatGridDoc = BeatGridDoc.encode(BeatGridDoc(0L, 0L, 0f, BeatGridDoc.GridSource.LOW_CONFIDENCE)),
        )
        repository.saveAnalysis(trackId, degenerate)
        val writer = newWriter(database)

        assertEquals(
            OwnerDocumentOutcome.Rejected(OwnerDocumentOutcome.Rejected.Reason.NO_EFFECTIVE_GRID),
            writer.saveCue(trackId, 45_000L),
            "a cue whose snapped reading could never exist is not saved",
        )
        assertNull(repository.loadAnalysis(trackId)?.ownerCueDoc, "nothing was written")
    }

    @Test
    fun `clearCue on a cueless row is an idempotent Saved no-op that never writes`() {
        val database = inMemoryDatabase()
        val trackId = insertTrack(database, "file:///w14.wav")
        val repository = AnalysisRepository(database)
        val row = analyzedRow()
        repository.saveAnalysis(trackId, row)
        val writer = newWriter(database)

        assertEquals(OwnerDocumentOutcome.Saved, writer.clearCue(trackId), "absence is the requested end state")
        assertEquals(row, repository.loadAnalysis(trackId), "no guarded NULL-over-NULL write ran")
    }

    @Test
    fun `Story 8_7 - the 65 interval accepts a stretch of exactly two percent and rejects one frame more with nothing written`() {
        val database = inMemoryDatabase()
        val repository = AnalysisRepository(database)
        val writer = newWriter(database)
        // The real CAP-1 65 interval (16_540). Δ330 frames is exactly 2% (330·50 == 16_540);
        // Δ331 is one frame past it. Each request starts from a FRESH row at 16_540 (a saved
        // stretch becomes the next request's baseline, so a shared row would mask the bound).
        fun freshRow(uri: String): Long {
            val id = insertTrack(database, uri)
            repository.saveAnalysis(id, analyzedRow().copy(
                beatGrid = BeatGrid(962_400L, 16_540L),
                beatGridDoc = BeatGridDoc.encode(BeatGridDoc(962_400L, 16_540L, 0.9f, BeatGridDoc.GridSource.MEASURED)),
            ))
            return id
        }

        val acceptedUp = freshRow("file:///cap1-65-up.wav")
        assertEquals(
            OwnerDocumentOutcome.Saved,
            writer.saveGridCalibration(acceptedUp, OwnerGridCalibrationRequest(962_400L, 16_870L)),
            "Δ330 on 16_540 is exactly 2% (inclusive)",
        )
        assertEquals(
            16_870L,
            OwnerGridCalibrationDoc.decode(repository.loadAnalysis(acceptedUp)!!.ownerGridCalibrationDoc)!!.intervalFrames,
        )

        val rejectedUp = freshRow("file:///cap1-65-up-over.wav")
        val beforeUp = repository.loadAnalysis(rejectedUp)!!
        assertEquals(
            OwnerDocumentOutcome.Rejected(OwnerDocumentOutcome.Rejected.Reason.INTERVAL_BOUND),
            writer.saveGridCalibration(rejectedUp, OwnerGridCalibrationRequest(962_400L, 16_871L)),
            "Δ331 on 16_540 is one frame past ±2% (331·50 > 16_540)",
        )
        assertEquals(beforeUp, repository.loadAnalysis(rejectedUp), "a rejected bound writes NOTHING")

        val acceptedDown = freshRow("file:///cap1-65-down.wav")
        assertEquals(
            OwnerDocumentOutcome.Saved,
            writer.saveGridCalibration(acceptedDown, OwnerGridCalibrationRequest(962_400L, 16_210L)),
        )

        val rejectedDown = freshRow("file:///cap1-65-down-over.wav")
        val beforeDown = repository.loadAnalysis(rejectedDown)!!
        assertEquals(
            OwnerDocumentOutcome.Rejected(OwnerDocumentOutcome.Rejected.Reason.INTERVAL_BOUND),
            writer.saveGridCalibration(rejectedDown, OwnerGridCalibrationRequest(962_400L, 16_209L)),
        )
        assertEquals(beforeDown, repository.loadAnalysis(rejectedDown), "a rejected bound writes NOTHING")
    }
}
