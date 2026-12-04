package com.ocbpautomixer.core.analysis

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ocbpautomixer.core.core.schedule.ClassicCrossfadePattern
import com.ocbpautomixer.core.core.schedule.StructureAwareTransitionPlanner
import com.ocbpautomixer.core.metadata.AnalysisRepository
import com.ocbpautomixer.core.metadata.OwnerDocumentOutcome
import com.ocbpautomixer.core.metadata.OwnerDocumentWriter
import com.ocbpautomixer.core.metadata.db.AppDatabase
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Story 8.7 (AC-1/AC-2/AC-3): the diagnosed CAP-1 failure classes as fixtures through the REAL
 * chain — the editor's calibration request → [OwnerDocumentWriter]'s guarded write over a real
 * SQLDelight database → the reloaded analysis row → [StructureAwareTransitionPlanner.decide].
 *
 * Fixture provenance: anchors/intervals are the real 2026-11-10 CAP-1 evidence values
 * (`cap1-spotcheck-listen-sheet-2026-11-10.md`, `cap1-lead-investigation-2026-11-10.md`):
 * control 166, which-bar 231/176, meter/fit-phase 65/13/126, steady-start 100. Where the evidence
 * has no value the fixture says so instead of implying a measurement:
 * - phrase maps are SYNTHESIZED as contiguous blocks [INTRO 4, UP 8, DROP 16, DOWN 16, OUTRO 8]
 *   bars on the committed lattice (the real tracks' phrase documents are not in the evidence set);
 * - no outro document is seeded, so the Mix-Out ceiling is the decoded end (5_000_000 frames);
 * - tempo is unity and source frames equal audible frames (identity);
 * - **METER_65 provenance note:** the owner truth used here is 1_078_180 — the CLASS-SIGNATURE
 *   construction (the bar+2 line 1_094_720 minus one beat, 16_540). The evidence sheet's own 65
 *   candidate reads 1_077_600 (22.45 s), 580 frames earlier than that construction. The fixture
 *   keeps the class-signature value because the class is "bar line − 1 beat" and that is exactly
 *   what is exercised; the evidence value is NOT claimed as a measured anchor for this fixture.
 *   Track 13's and 126's owner truths do match their evidence values.
 *
 * Control 166's arithmetic (48 kHz frames): anchor 1_032_480, interval 16_352, bar 65_408. The
 * synthesized OUTRO block starts 44 bars in (3_910_432) and its 16-bar envelope ends at 4_956_960,
 * inside the 5_000_000 decoded end — the latest full phrase fit for a playhead at 2_000_000.
 */
class OwnerFailureClassRegressionTest {

    private fun inMemoryDatabase(): AppDatabase {
        val driver: SqlDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties())
        AppDatabase.Schema.create(driver)
        return AppDatabase(driver)
    }

    private fun insertTrack(database: AppDatabase, uri: String): Long {
        database.tracksQueries.insertOrIgnore(uri = uri, file_name = "$uri.mp3", title = "Title")
        return database.tracksQueries.trackIdByUri(uri).executeAsOne()
    }

    private val lead = 2_000_000L
    private val remaining = 3_000_000L

    /** The synthesized CAP-1 phrase map on [grid]. */
    private fun phraseOn(grid: BeatGrid): PhraseMapDoc {
        val bar = grid.intervalFrames * 4L
        var offsetBars = 0L
        val blocks = listOf(
            4 to PhraseMapDoc.PhraseLabel.INTRO,
            8 to PhraseMapDoc.PhraseLabel.UP,
            16 to PhraseMapDoc.PhraseLabel.DROP,
            16 to PhraseMapDoc.PhraseLabel.DOWN,
            8 to PhraseMapDoc.PhraseLabel.OUTRO,
        )
        val boundaries = blocks.map { (barCount, label) ->
            val boundary = PhraseMapDoc.PhraseBoundary(grid.startFrame + offsetBars * bar, barCount, label)
            offsetBars += barCount
            boundary
        }
        return PhraseMapDoc(
            boundaries = boundaries,
            confidence = 0.9f,
            gridStartFrame = grid.startFrame,
            gridIntervalFrames = grid.intervalFrames,
        )
    }

    private fun row(
        anchor: Long,
        interval: Long,
        bpm: Float,
        gridSource: BeatGridDoc.GridSource = BeatGridDoc.GridSource.MEASURED,
    ): AnalysisResult {
        val grid = BeatGrid(anchor, interval)
        return AnalysisResult(
            analysisVersion = AnalysisResult.CURRENT_VERSION,
            bpm = bpm,
            musicalKey = "8A",
            beatGrid = grid,
            decodedTotalFrames = 5_000_000L,
            waveformOverview = listOf(0.25f, 0.75f),
            structureFingerprint = StructureSignals.FINGERPRINT,
            beatGridDoc = BeatGridDoc.encode(BeatGridDoc(anchor, interval, 0.9f, gridSource)),
            phraseMapDoc = PhraseMapDoc.encode(phraseOn(grid)),
        )
    }

    private fun fixture(
        anchor: Long,
        interval: Long,
        bpm: Float,
        gridSource: BeatGridDoc.GridSource = BeatGridDoc.GridSource.MEASURED,
    ): Triple<AppDatabase, AnalysisRepository, Long> {
        val database = inMemoryDatabase()
        val repository = AnalysisRepository(database)
        val trackId = insertTrack(database, "file:///cap1.wav")
        repository.saveAnalysis(trackId, row(anchor, interval, bpm, gridSource))
        return Triple(database, repository, trackId)
    }

    private fun writer(repository: AnalysisRepository) =
        OwnerDocumentWriter(repository, clockMs = { 1_762_000_000_000L })

    /** Decide from the CURRENT persisted row, the way the controller's arm does. */
    private fun decide(
        repository: AnalysisRepository,
        trackId: Long,
        audibleNow: Long = lead,
        remainingAudible: Long = remaining,
    ): StructureAwareTransitionPlanner.Decision {
        val analysis = repository.loadAnalysis(trackId)!!
        val grid = effectiveGridOf(analysis)!!
        val decision = StructureAwareTransitionPlanner.decide(
            playingGrid = grid,
            playingTempo = 1f,
            playingAudibleNow = audibleNow,
            playingRemainingAudibleFrames = remainingAudible,
            mixWindowBars = 16,
            pattern = ClassicCrossfadePattern,
            structureSignals = StructureAwareTransitionPlanner.StructureSignals(
                phraseMap = PhraseMapDoc.decode(analysis.phraseMapDoc, grid),
                outroAnatomy = OutroAnatomyDoc.decode(analysis.outroAnatomyDoc),
            ),
            incomingRunUpFrames = 0L,
            ownerCue = OwnerCueDoc.decode(analysis.ownerCueDoc),
        )
        return assertNotNull(decision, "the fixture must admit a transition plan")
    }

    private fun assertNoCueProvenance(record: com.ocbpautomixer.core.mixplan.StructureScheduleDecision) {
        assertNull(record.cueHonored)
        assertNull(record.cueNotHonoredReason)
        assertNull(record.cueAnchorSourceFrame)
    }

    @Test
    fun `AC-1 - control 166 with no owner documents plans on its committed lattice and records no owner or cue provenance`() {
        val (_, repository, trackId) = fixture(1_032_480L, 16_352L, 176f)
        val decision = decide(repository, trackId)
        val record = decision.record
        // The latest full phrase fit: the OUTRO block at bar offset 44.
        assertEquals(3_910_432L, record.phraseStartSourceFrame)
        assertEquals(3_910_432L, record.alignmentAudibleFrame)
        assertEquals(0L, (record.phraseStartSourceFrame!! - 1_032_480L) % (4L * 65_408L))
        assertEquals("phrase", record.mode)
        assertEquals(true, record.usedPhraseMap)
        assertNoCueProvenance(record)
        // ownerGridUsed is stamped by the controller's arm site; at planner level it is unset.
        assertNull(record.ownerGridUsed)
    }

    @Test
    fun `AC-1 - undecodable owner bytes on the control row read as absent and leave the plan and record equal`() {
        val (_, repository, trackId) = fixture(1_032_480L, 16_352L, 176f)
        val baseline = decide(repository, trackId)
        val clean = repository.loadAnalysis(trackId)!!
        // Deliberately hostile/truncated bytes in BOTH owner columns: fail-closed decode = absent.
        repository.saveAnalysis(trackId, clean.copy(
            ownerGridCalibrationDoc = listOf<Byte>(0x7B, 0x22),
            ownerCueDoc = listOf<Byte>(0x7B, 0x22),
        ))
        assertNull(OwnerGridCalibrationDoc.decode(repository.loadAnalysis(trackId)!!.ownerGridCalibrationDoc))
        assertNull(OwnerCueDoc.decode(repository.loadAnalysis(trackId)!!.ownerCueDoc))
        val after = decide(repository, trackId)
        assertEquals(baseline.plan, after.plan)
        assertEquals(baseline.record, after.record)
    }

    @Test
    fun `AC-2 - which-bar 231 - bar 1 at the committed bar plus 13 moves the anchor and the next plan aligns on the owner phrase lattice`() {
        val (_, repository, trackId) = fixture(1_253_280L, 16_446L, 176f)
        val before = repository.loadAnalysis(trackId)!!
        val outcome = writer(repository).saveGridCalibration(
            trackId,
            OwnerGridCalibrationRequest(
                anchorFrame = 2_108_472L,
                intervalFrames = 16_446L,
                primitivesApplied = listOf(OwnerCalibrationPrimitive.BAR_INDEX_NUDGE),
            ),
        )
        assertEquals(OwnerDocumentOutcome.Saved, outcome)
        val after = repository.loadAnalysis(trackId)!!
        val owner = assertNotNull(OwnerGridCalibrationDoc.decode(after.ownerGridCalibrationDoc))
        assertEquals(2_108_472L, owner.anchorFrame)
        assertEquals(16_446L, owner.intervalFrames)
        assertEquals(listOf(OwnerCalibrationPrimitive.BAR_INDEX_NUDGE), owner.primitivesApplied)
        // The ENGINE's committed columns are preserved untouched (Never-Overwritten Rule).
        assertEquals(before.beatGrid, after.beatGrid)
        assertEquals(before.beatGridDoc, after.beatGridDoc)
        // The stored phrase document was re-based in the SAME write: it decodes against the OWNER
        // grid and carries the owner-action marker.
        val ownerGrid = BeatGrid(2_108_472L, 16_446L)
        val phrase = assertNotNull(PhraseMapDoc.decode(after.phraseMapDoc, ownerGrid))
        assertEquals(PhraseMapDoc.OWNER_REBASED_MARKER, phrase.ownerRebasedMarker)
        assertEquals(2_108_472L, phrase.boundaries.first().startFrame)

        val record = decide(repository, trackId).record
        // Owner lattice [0, 4, 12, 28, 44] bars off 2_108_472: the latest full fit is bar offset
        // 12 (2_897_880), ending 3_950_424 inside the 5_000_000 decoded end.
        assertEquals(2_897_880L, record.alignmentAudibleFrame)
        assertEquals(2_897_880L, record.phraseStartSourceFrame)
        assertEquals("phrase", record.mode)
        // A whole number of bars from the committed anchor — but NOT a multiple of four, i.e. the
        // plan left the committed four-bar grid for the owner's.
        assertEquals(65_784L, (record.alignmentAudibleFrame!! - 1_253_280L) % (4L * 65_784L))
        assertNoCueProvenance(record)
    }

    @Test
    fun `AC-2 - which-bar 176 - the same nudge on a BPM_FALLBACK retained lattice lands the plan on the owner lattice`() {
        val (_, repository, trackId) = fixture(2_348_160L, 16_733L, 176f, BeatGridDoc.GridSource.BPM_FALLBACK)
        val outcome = writer(repository).saveGridCalibration(
            trackId,
            OwnerGridCalibrationRequest(
                anchorFrame = 3_218_276L,
                intervalFrames = 16_733L,
                primitivesApplied = listOf(OwnerCalibrationPrimitive.BAR_INDEX_NUDGE),
            ),
        )
        assertEquals(OwnerDocumentOutcome.Saved, outcome)
        val record = decide(repository, trackId).record
        // Owner lattice: the latest feasible full phrase fit is the bar-offset-4 block.
        assertEquals(3_486_004L, record.alignmentAudibleFrame)
        assertEquals("phrase", record.mode)
        assertEquals(66_932L, (record.alignmentAudibleFrame!! - 2_348_160L) % (4L * 66_932L))
        assertEquals(0L, (record.alignmentAudibleFrame!! - 3_218_276L) % 66_932L)
        assertNoCueProvenance(record)
    }

    @Test
    fun `AC-2 - meter-fit-phase 126, 13 and 65 - bar-line anchor plus a one-beat rotate lands the plan one beat before the committed bar line`() {
        // committed anchor, interval, owner truth (bar line − 1 beat), exact expected alignment A
        val cases = listOf(
            MeterCase(1_186_560L, 16_445L, 2_091_035L, expectedAlignment = 3_932_875L),
            MeterCase(396_960L, 16_460L, 2_158_180L, expectedAlignment = 2_948_260L),
            MeterCase(962_400L, 16_540L, 1_078_180L, expectedAlignment = 2_930_660L),
        )
        for (case in cases) {
            val (committedAnchor, interval, ownerAnchor) = case
            val (_, repository, trackId) = fixture(committedAnchor, interval, 175f)
            val outcome = writer(repository).saveGridCalibration(
                trackId,
                OwnerGridCalibrationRequest(
                    anchorFrame = ownerAnchor,
                    intervalFrames = interval,
                    primitivesApplied = listOf(
                        OwnerCalibrationPrimitive.BAR_INDEX_NUDGE,
                        OwnerCalibrationPrimitive.BEAT_PHASE_ROTATE,
                    ),
                ),
            )
            assertEquals(OwnerDocumentOutcome.Saved, outcome, "the meter/fit-phase calibration must save")
            val record = decide(repository, trackId).record
            val bar = interval * 4L
            val alignment = assertNotNull(record.alignmentAudibleFrame, "the owner plan must have an A")
            // Exact expected A: the latest full phrase fit on the owner lattice (hand-computed and
            // confirmed at first run — the OUTRO-block offset that still ends inside 5_000_000).
            assertEquals(case.expectedAlignment, alignment, "exact alignment for the $committedAnchor fixture")
            // One beat before a committed bar line: A − committedAnchor + interval is whole bars.
            assertEquals(0L, (alignment - committedAnchor + interval) % bar)
            // ...and a whole number of owner bars off the owner anchor.
            assertEquals(0L, (alignment - ownerAnchor) % bar)
            assertNoCueProvenance(record)
        }
    }

    /** A METER fixture row: committed anchor/interval, the owner truth, and the exact expected A. */
    private data class MeterCase(
        val committedAnchor: Long,
        val interval: Long,
        val ownerAnchor: Long,
        val expectedAlignment: Long,
    )

    @Test
    fun `AC-3 - a calibrated row records owner-grid provenance with a honored cue, a not-honored cue and no cue`() {
        val (_, repository, trackId) = fixture(1_253_280L, 16_446L, 176f)
        val calibration = writer(repository).saveGridCalibration(
            trackId,
            OwnerGridCalibrationRequest(
                anchorFrame = 2_108_472L,
                intervalFrames = 16_446L,
                primitivesApplied = listOf(OwnerCalibrationPrimitive.BAR_INDEX_NUDGE),
            ),
        )
        assertEquals(OwnerDocumentOutcome.Saved, calibration)
        val writer = writer(repository)

        // 1) A cue exactly on an owner phrase boundary that admits the full envelope: honored.
        assertEquals(OwnerDocumentOutcome.Saved, writer.saveCue(trackId, 2_897_880L))
        val honored = decide(repository, trackId).record
        assertEquals(true, honored.cueHonored)
        assertNull(honored.cueNotHonoredReason)
        assertEquals(2_897_880L, honored.cueAnchorSourceFrame)
        assertEquals(2_897_880L, honored.alignmentAudibleFrame)

        // 2) A cue behind the playhead at the owner bar 1: nothing fits at the cue, so it is
        //    recorded honestly and the default search delivers the outcome.
        assertEquals(OwnerDocumentOutcome.Saved, writer.saveCue(trackId, 2_108_472L))
        val notHonored = decide(repository, trackId, audibleNow = 2_500_000L).record
        assertEquals(false, notHonored.cueHonored)
        assertEquals("cue-no-viable-envelope", notHonored.cueNotHonoredReason)
        assertEquals(2_108_472L, notHonored.cueAnchorSourceFrame)
        // The default search is untouched by the cue (AD-30: timing only).
        assertNotNull(notHonored.alignmentAudibleFrame)
        assertTrue(notHonored.alignmentAudibleFrame!! > 2_500_000L)

        // 3) No cue at all: all three cue fields null (byte-identical to a pre-8.6 row).
        assertEquals(OwnerDocumentOutcome.Saved, writer.clearCue(trackId))
        val noCue = decide(repository, trackId).record
        assertNoCueProvenance(noCue)
    }

    @Test
    fun `AC-2 - steady-start 100 - applying the steady start as the anchor lands the plan on the bar-0 lattice`() {
        val (_, repository, trackId) = fixture(598_080L, 16_540L, 174f)
        val outcome = writer(repository).saveGridCalibration(
            trackId,
            OwnerGridCalibrationRequest(
                anchorFrame = 531_840L,
                intervalFrames = 16_540L,
                primitivesApplied = listOf(OwnerCalibrationPrimitive.BAR_INDEX_NUDGE),
            ),
        )
        assertEquals(OwnerDocumentOutcome.Saved, outcome)
        val record = decide(repository, trackId).record
        val alignment = assertNotNull(record.alignmentAudibleFrame)
        // Exact expected A: the OUTRO block at bar offset 44 — owner anchor + 44 bars.
        assertEquals(3_442_880L, alignment)
        assertEquals(0L, (alignment - 531_840L) % 66_160L)
        assertEquals("phrase", record.mode)
    }
}
