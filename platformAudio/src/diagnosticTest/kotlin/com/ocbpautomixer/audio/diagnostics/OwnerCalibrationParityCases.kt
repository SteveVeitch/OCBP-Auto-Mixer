package com.ocbpautomixer.audio.diagnostics

import com.ocbpautomixer.core.analysis.AnalysisResult
import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.analysis.BeatGridDoc
import com.ocbpautomixer.core.analysis.OwnerCalibrationPrimitive
import com.ocbpautomixer.core.analysis.OwnerCueDoc
import com.ocbpautomixer.core.analysis.OwnerGridCalibrationDoc
import com.ocbpautomixer.core.analysis.OwnerGridCalibrationRequest
import com.ocbpautomixer.core.analysis.PhraseMapDoc
import com.ocbpautomixer.core.analysis.StructureSignals
import com.ocbpautomixer.core.core.schedule.ClassicCrossfadePattern
import com.ocbpautomixer.core.core.schedule.StructureAwareTransitionPlanner
import com.ocbpautomixer.core.metadata.AnalysisRepository
import com.ocbpautomixer.core.metadata.LibraryRepository
import com.ocbpautomixer.core.metadata.NoRepeatPoolRepository
import com.ocbpautomixer.core.metadata.OwnerDocumentOutcome
import com.ocbpautomixer.core.metadata.OwnerDocumentWriter
import com.ocbpautomixer.core.metadata.db.AppDatabase
import com.ocbpautomixer.core.mixplan.HarmonicBpmPicker
import com.ocbpautomixer.core.mixplan.MixPlan
import com.ocbpautomixer.core.mixplan.MixPlanRepository
import kotlinx.serialization.json.Json

/**
 * Story 8.7 (AC-1/AC-2/AC-3/AC-5/AC-6, OGC FR-13): the owner-document cases as ONE shared file,
 * compiled into both the desktop JVM test set and the Android instrumented set (the
 * `StructureDegradationPolicyCases` / `BeatGridIntervalFitParityCases` precedent). Every function
 * returns a stable string; each target compares it with the pinned constant below, so a divergence
 * is a `sharedCore` defect (AD-3/AD-18), never a platform branch.
 *
 * Fixtures are the real 2026-11-10 CAP-1 anchors/intervals (control 166, which-bar 231/176,
 * meter/fit-phase 126/13/65). Phrase maps are synthesized as contiguous
 * [INTRO 4, UP 8, DROP 16, DOWN 16, OUTRO 8] blocks on the committed lattice — the real tracks'
 * phrase documents are not in the evidence set. No outro document is seeded.
 */
object OwnerCalibrationParityCases {
    private const val SESSION = "owner-calibration-parity"
    private val json = Json { ignoreUnknownKeys = true }

    /** C1: the 166 control decision's persisted JSON — no owner/cue keys anywhere. */
    fun controlDecisionJson(): String = json.encodeToString(
        decide(
            grid = BeatGrid(1_032_480L, 16_352L),
            phrase = cap1Phrase(BeatGrid(1_032_480L, 16_352L)),
            cue = null,
            audibleNow = 2_000_000L,
        ).record,
    )

    /** C2: which-bar 231/176 — owner doc bytes + the re-based phrase bytes the writer persisted. */
    fun whichBarCalibrationDigest(database: AppDatabase): String {
        val repository = AnalysisRepository(database)
        val writer = OwnerDocumentWriter(repository, clockMs = { 1_762_000_000_000L })
        val cases = listOf(
            Triple("231", 1_253_280L to 16_446L, 2_108_472L),
            Triple("176", 2_348_160L to 16_733L, 3_218_276L),
        )
        return cases.joinToString(";") { (name, committed, ownerAnchor) ->
            val id = fixtureTrack(database, repository, "which-bar-$name", committed.first, committed.second)
            val outcome = writer.saveGridCalibration(
                id,
                OwnerGridCalibrationRequest(
                    anchorFrame = ownerAnchor,
                    intervalFrames = committed.second,
                    primitivesApplied = listOf(OwnerCalibrationPrimitive.BAR_INDEX_NUDGE),
                ),
            )
            check(outcome == OwnerDocumentOutcome.Saved) { "which-bar $name calibration must save" }
            val row = repository.loadAnalysis(id)!!
            "$name=${hex(row.ownerGridCalibrationDoc)}|${hex(row.phraseMapDoc)}"
        }
    }

    /** C3: meter/fit-phase 126/13/65 — the same owner-doc + re-based-phrase bytes. */
    fun meterPhaseCalibrationDigest(database: AppDatabase): String {
        val repository = AnalysisRepository(database)
        val writer = OwnerDocumentWriter(repository, clockMs = { 1_762_000_000_000L })
        val cases = listOf(
            Triple("126", Triple(1_186_560L, 16_445L, 2_091_035L), 2_107_480L),
            Triple("13", Triple(396_960L, 16_460L, 2_158_180L), 2_174_640L),
            Triple("65", Triple(962_400L, 16_540L, 1_078_180L), 1_094_720L),
        )
        return cases.joinToString(";") { (name, values, _) ->
            val (committedAnchor, interval, ownerAnchor) = values
            val id = fixtureTrack(database, repository, "meter-$name", committedAnchor, interval)
            val outcome = writer.saveGridCalibration(
                id,
                OwnerGridCalibrationRequest(
                    anchorFrame = ownerAnchor,
                    intervalFrames = interval,
                    primitivesApplied = listOf(
                        OwnerCalibrationPrimitive.BAR_INDEX_NUDGE,
                        OwnerCalibrationPrimitive.BEAT_PHASE_ROTATE,
                    ),
                ),
            )
            check(outcome == OwnerDocumentOutcome.Saved) { "meter $name calibration must save" }
            val row = repository.loadAnalysis(id)!!
            "$name=${hex(row.ownerGridCalibrationDoc)}|${hex(row.phraseMapDoc)}"
        }
    }

    /** C4: the 65 interval's exact ±2% acceptance — four requests, four outcomes. */
    fun microStretchBoundOnThe65Interval(database: AppDatabase): String {
        val repository = AnalysisRepository(database)
        val writer = OwnerDocumentWriter(repository, clockMs = { 1_762_000_000_000L })
        val requests = listOf(16_870L to "up-in", 16_871L to "up-over", 16_210L to "down-in", 16_209L to "down-over")
        return requests.joinToString(",") { (interval, label) ->
            // A FRESH row per request: a saved stretch becomes the next request's baseline.
            val id = fixtureTrack(database, repository, "stretch-$label", 962_400L, 16_540L)
            val before = repository.loadAnalysis(id)!!
            val outcome = writer.saveGridCalibration(id, OwnerGridCalibrationRequest(962_400L, interval))
            val after = repository.loadAnalysis(id)!!
            "$interval=${outcomeName(outcome)}:${if (after == before) "unchanged" else "written"}"
        }
    }

    /** C5: the ranked pool + commit are identical with owner documents absent and present (OGC FR-13). */
    fun rankedPoolAndCommitAreOwnerInvariant(database: AppDatabase): String {
        val repository = AnalysisRepository(database)
        val plans = MixPlanRepository(database)
        val noRepeat = NoRepeatPoolRepository(database)
        val library = LibraryRepository(database, NoTagExtractor) { null }
        val picker = HarmonicBpmPicker(library, repository, noRepeat, plans) { true }

        val reference = track(database, repository, "reference", 128f, "8A")
        val best = track(database, repository, "a-best", 128f, "8A")
        track(database, repository, "b-tie", 128f, "9A")
        track(database, repository, "c-widened", 145f, "9A")
        track(database, repository, "d-far", 170f, "3B")

        val now = HarmonicBpmPicker.NO_REPEAT_TTL_FRAMES + 10_000L
        val before = picker.pickNext(SESSION, now, com.ocbpautomixer.core.metadata.LibraryFilter(genre = "DnB"), reference, 128f)!!
        // Add owner documents to the reference and the harmonic best, then rank again.
        val writer = OwnerDocumentWriter(repository, clockMs = { 1_762_000_000_000L })
        val referenceGrid = repository.loadAnalysis(reference)!!.beatGrid!!
        val barOfReference = referenceGrid.intervalFrames * 4L
        check(writer.saveGridCalibration(
            reference,
            OwnerGridCalibrationRequest(
                anchorFrame = 13L * barOfReference,
                intervalFrames = referenceGrid.intervalFrames,
                primitivesApplied = listOf(OwnerCalibrationPrimitive.BAR_INDEX_NUDGE),
            ),
        ) == OwnerDocumentOutcome.Saved)
        check(writer.saveCue(reference, 2_688_000L) == OwnerDocumentOutcome.Saved)
        check(writer.saveCue(best, 2_688_000L) == OwnerDocumentOutcome.Saved)
        val after = picker.pickNext(SESSION, now, com.ocbpautomixer.core.metadata.LibraryFilter(genre = "DnB"), reference, 128f)!!
        return evidence(before) + "\n" + evidence(after)
    }

    /** C6: the cue decision JSON (honored and not-honored) — provenance is stable across targets. */
    fun cueDecisionJson(): String {
        val grid = BeatGrid(1_253_280L, 16_446L)
        val ownerGrid = BeatGrid(2_108_472L, 16_446L)
        val phrase = cap1Phrase(ownerGrid)
        val boundaryCue = OwnerCueDoc(exactFrame = 2_897_880L, snappedBarFrame = 2_897_880L, barIndex = 13L)
        val behindCue = OwnerCueDoc(exactFrame = 2_108_472L, snappedBarFrame = 2_108_472L, barIndex = 1L)
        val honored = StructureAwareTransitionPlanner.decide(
            ownerGrid, 1f, 2_000_000L, 3_000_000L, 16, ClassicCrossfadePattern,
            StructureAwareTransitionPlanner.StructureSignals(phrase, null), 0L, boundaryCue,
        )!!.record
        val notHonored = StructureAwareTransitionPlanner.decide(
            ownerGrid, 1f, 2_500_000L, 3_000_000L, 16, ClassicCrossfadePattern,
            StructureAwareTransitionPlanner.StructureSignals(phrase, null), 0L, behindCue,
        )!!.record
        return json.encodeToString(honored) + "\n" + json.encodeToString(notHonored)
    }

    // --- pinned expectations (produced by the desktop run, then compared on both targets) -------

    const val CONTROL_166_DECISION_JSON =
        """{"startAudibleFrame":3910432,"endAudibleFrame":4956960,"phraseStartSourceFrame":3910432,"mixOutSourceFrame":null,"mixOutAudibleFrame":null,"usedPhraseMap":true,"usedOutro":false,"mode":"phrase","committedTempo":1.0,"alignmentAudibleFrame":3910432,"requestedDurationAudibleFrames":1046528,"selectionOutcome":"full-phrase"}"""

    const val WHICH_BAR_DIGEST = "231=7b226d61726b6572223a226f776e65722d617574686f7265642d7631222c22616e63686f724672616d65223a323130383437322c22696e74657276616c4672616d6573223a31363434362c227072696d6974697665734170706c696564223a5b224241525f494e4445585f4e55444745225d2c227072696f724772696446696e6765727072696e74223a22626561742d677269642f65737461626c69736865642d67726f6f76652d7631222c2274696d657374616d704d73223a313736323030303030303030307d|7b22626f756e646172696573223a5b7b2273746172744672616d65223a323130383437322c22626172436f756e74223a342c226c6162656c223a22494e54524f227d2c7b2273746172744672616d65223a323337313630382c22626172436f756e74223a382c226c6162656c223a225550227d2c7b2273746172744672616d65223a323839373838302c22626172436f756e74223a31362c226c6162656c223a2244524f50227d2c7b2273746172744672616d65223a333935303432342c22626172436f756e74223a31362c226c6162656c223a22444f574e227d2c7b2273746172744672616d65223a353030323936382c22626172436f756e74223a382c226c6162656c223a224f5554524f227d5d2c22636f6e666964656e6365223a302e392c2264657269766174696f6e46696e6765727072696e74223a227068726173652f666f75722d6261722d72656c61746976652d6e6f76656c74792d7632222c226772696453746172744672616d65223a323130383437322c2267726964496e74657276616c4672616d6573223a31363434362c226f776e6572526562617365644d61726b6572223a226f776e65722d726562617365642d7631227d;176=7b226d61726b6572223a226f776e65722d617574686f7265642d7631222c22616e63686f724672616d65223a333231383237362c22696e74657276616c4672616d6573223a31363733332c227072696d6974697665734170706c696564223a5b224241525f494e4445585f4e55444745225d2c227072696f724772696446696e6765727072696e74223a22626561742d677269642f65737461626c69736865642d67726f6f76652d7631222c2274696d657374616d704d73223a313736323030303030303030307d|7b22626f756e646172696573223a5b7b2273746172744672616d65223a333231383237362c22626172436f756e74223a342c226c6162656c223a22494e54524f227d2c7b2273746172744672616d65223a333438363030342c22626172436f756e74223a382c226c6162656c223a225550227d2c7b2273746172744672616d65223a343032313436302c22626172436f756e74223a31362c226c6162656c223a2244524f50227d2c7b2273746172744672616d65223a353039323337322c22626172436f756e74223a31362c226c6162656c223a22444f574e227d2c7b2273746172744672616d65223a363136333238342c22626172436f756e74223a382c226c6162656c223a224f5554524f227d5d2c22636f6e666964656e6365223a302e392c2264657269766174696f6e46696e6765727072696e74223a227068726173652f666f75722d6261722d72656c61746976652d6e6f76656c74792d7632222c226772696453746172744672616d65223a333231383237362c2267726964496e74657276616c4672616d6573223a31363733332c226f776e6572526562617365644d61726b6572223a226f776e65722d726562617365642d7631227d"
    const val METER_PHASE_DIGEST = "126=7b226d61726b6572223a226f776e65722d617574686f7265642d7631222c22616e63686f724672616d65223a323039313033352c22696e74657276616c4672616d6573223a31363434352c227072696d6974697665734170706c696564223a5b224241525f494e4445585f4e55444745222c22424541545f50484153455f524f54415445225d2c227072696f724772696446696e6765727072696e74223a22626561742d677269642f65737461626c69736865642d67726f6f76652d7631222c2274696d657374616d704d73223a313736323030303030303030307d|7b22626f756e646172696573223a5b7b2273746172744672616d65223a323039313033352c22626172436f756e74223a342c226c6162656c223a22494e54524f227d2c7b2273746172744672616d65223a323335343135352c22626172436f756e74223a382c226c6162656c223a225550227d2c7b2273746172744672616d65223a323838303339352c22626172436f756e74223a31362c226c6162656c223a2244524f50227d2c7b2273746172744672616d65223a333933323837352c22626172436f756e74223a31362c226c6162656c223a22444f574e227d2c7b2273746172744672616d65223a343938353335352c22626172436f756e74223a382c226c6162656c223a224f5554524f227d5d2c22636f6e666964656e6365223a302e392c2264657269766174696f6e46696e6765727072696e74223a227068726173652f666f75722d6261722d72656c61746976652d6e6f76656c74792d7632222c226772696453746172744672616d65223a323039313033352c2267726964496e74657276616c4672616d6573223a31363434352c226f776e6572526562617365644d61726b6572223a226f776e65722d726562617365642d7631227d;13=7b226d61726b6572223a226f776e65722d617574686f7265642d7631222c22616e63686f724672616d65223a323135383138302c22696e74657276616c4672616d6573223a31363436302c227072696d6974697665734170706c696564223a5b224241525f494e4445585f4e55444745222c22424541545f50484153455f524f54415445225d2c227072696f724772696446696e6765727072696e74223a22626561742d677269642f65737461626c69736865642d67726f6f76652d7631222c2274696d657374616d704d73223a313736323030303030303030307d|7b22626f756e646172696573223a5b7b2273746172744672616d65223a323135383138302c22626172436f756e74223a342c226c6162656c223a22494e54524f227d2c7b2273746172744672616d65223a323432313534302c22626172436f756e74223a382c226c6162656c223a225550227d2c7b2273746172744672616d65223a323934383236302c22626172436f756e74223a31362c226c6162656c223a2244524f50227d2c7b2273746172744672616d65223a343030313730302c22626172436f756e74223a31362c226c6162656c223a22444f574e227d2c7b2273746172744672616d65223a353035353134302c22626172436f756e74223a382c226c6162656c223a224f5554524f227d5d2c22636f6e666964656e6365223a302e392c2264657269766174696f6e46696e6765727072696e74223a227068726173652f666f75722d6261722d72656c61746976652d6e6f76656c74792d7632222c226772696453746172744672616d65223a323135383138302c2267726964496e74657276616c4672616d6573223a31363436302c226f776e6572526562617365644d61726b6572223a226f776e65722d726562617365642d7631227d;65=7b226d61726b6572223a226f776e65722d617574686f7265642d7631222c22616e63686f724672616d65223a313037383138302c22696e74657276616c4672616d6573223a31363534302c227072696d6974697665734170706c696564223a5b224241525f494e4445585f4e55444745222c22424541545f50484153455f524f54415445225d2c227072696f724772696446696e6765727072696e74223a22626561742d677269642f65737461626c69736865642d67726f6f76652d7631222c2274696d657374616d704d73223a313736323030303030303030307d|7b22626f756e646172696573223a5b7b2273746172744672616d65223a313037383138302c22626172436f756e74223a342c226c6162656c223a22494e54524f227d2c7b2273746172744672616d65223a313334323832302c22626172436f756e74223a382c226c6162656c223a225550227d2c7b2273746172744672616d65223a313837323130302c22626172436f756e74223a31362c226c6162656c223a2244524f50227d2c7b2273746172744672616d65223a323933303636302c22626172436f756e74223a31362c226c6162656c223a22444f574e227d2c7b2273746172744672616d65223a333938393232302c22626172436f756e74223a382c226c6162656c223a224f5554524f227d5d2c22636f6e666964656e6365223a302e392c2264657269766174696f6e46696e6765727072696e74223a227068726173652f666f75722d6261722d72656c61746976652d6e6f76656c74792d7632222c226772696453746172744672616d65223a313037383138302c2267726964496e74657276616c4672616d6573223a31363534302c226f776e6572526562617365644d61726b6572223a226f776e65722d726562617365642d7631227d"
    const val MICRO_STRETCH_OUTCOMES = "16870=Saved:written,16871=Rejected(INTERVAL_BOUND):unchanged,16210=Saved:written,16209=Rejected(INTERVAL_BOUND):unchanged"
    const val RANKED_POOL_EVIDENCE = """chosen=128.0/8A/HARMONIC pending=false exhausted=false pool=1.0/1.0/1.0,1.0/1.0/1.0,0.0/0.5/1.0,0.0/0.0/0.0
chosen=128.0/8A/HARMONIC pending=false exhausted=false pool=1.0/1.0/1.0,1.0/1.0/1.0,0.0/0.5/1.0,0.0/0.0/0.0"""
    const val CUE_DECISION_JSON = """{"startAudibleFrame":2897880,"endAudibleFrame":3950424,"phraseStartSourceFrame":2897880,"mixOutSourceFrame":null,"mixOutAudibleFrame":null,"usedPhraseMap":true,"usedOutro":false,"mode":"phrase","committedTempo":1.0,"alignmentAudibleFrame":2897880,"requestedDurationAudibleFrames":1052544,"selectionOutcome":"full-phrase","cueHonored":true,"cueAnchorSourceFrame":2897880}
{"startAudibleFrame":3950424,"endAudibleFrame":5002968,"phraseStartSourceFrame":3950424,"mixOutSourceFrame":null,"mixOutAudibleFrame":null,"usedPhraseMap":true,"usedOutro":false,"mode":"phrase","committedTempo":1.0,"alignmentAudibleFrame":3950424,"requestedDurationAudibleFrames":1052544,"selectionOutcome":"full-phrase","cueHonored":false,"cueNotHonoredReason":"cue-no-viable-envelope","cueAnchorSourceFrame":2108472}"""

    // --- helpers --------------------------------------------------------------------------------

    private fun outcomeName(outcome: OwnerDocumentOutcome): String = when (outcome) {
        OwnerDocumentOutcome.Saved -> "Saved"
        OwnerDocumentOutcome.Discarded -> "Discarded"
        is OwnerDocumentOutcome.Rejected -> "Rejected(${outcome.reason})"
    }

    private fun hex(bytes: List<Byte>?): String =
        bytes?.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') } ?: "absent"

    private fun decide(
        grid: BeatGrid,
        phrase: PhraseMapDoc?,
        cue: OwnerCueDoc?,
        audibleNow: Long,
        remaining: Long = 3_000_000L,
    ): StructureAwareTransitionPlanner.Decision = StructureAwareTransitionPlanner.decide(
        grid, 1f, audibleNow, remaining, 16, ClassicCrossfadePattern,
        StructureAwareTransitionPlanner.StructureSignals(phrase, null), 0L, cue,
    )!!

    private fun cap1Phrase(grid: BeatGrid): PhraseMapDoc {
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
        return PhraseMapDoc(boundaries, 0.9f, gridStartFrame = grid.startFrame, gridIntervalFrames = grid.intervalFrames)
    }

    private fun fixtureTrack(
        database: AppDatabase,
        repository: AnalysisRepository,
        name: String,
        anchor: Long,
        interval: Long,
    ): Long {
        val uri = "file:///$name.wav"
        database.tracksQueries.insertOrIgnore(uri, "$name.mp3", name)
        val id = database.tracksQueries.trackIdByUri(uri).executeAsOne()
        val grid = BeatGrid(anchor, interval)
        repository.saveAnalysis(id, AnalysisResult(
            AnalysisResult.CURRENT_VERSION, 176f, "8A", grid,
            rawBpm = 176f, waveformOverview = listOf(0.25f, 0.75f), decodedTotalFrames = 5_000_000L,
            structureFingerprint = StructureSignals.FINGERPRINT,
            beatGridDoc = BeatGridDoc.encode(BeatGridDoc(anchor, interval, 0.9f, BeatGridDoc.GridSource.MEASURED)),
            phraseMapDoc = PhraseMapDoc.encode(cap1Phrase(grid)),
        ))
        return id
    }

    private fun track(
        database: AppDatabase,
        repository: AnalysisRepository,
        name: String,
        bpm: Float,
        key: String,
    ): Long {
        val uri = "file:///$name.wav"
        database.tracksQueries.insertOrIgnore(uri, "$name.mp3", name)
        val id = database.tracksQueries.trackIdByUri(uri).executeAsOne()
        database.tagsQueries.insertOrReplaceMerging(id, "DnB", "Artist", "Album", "2026")
        repository.saveAnalysis(id, AnalysisResult(
            AnalysisResult.CURRENT_VERSION, bpm, key, BeatGrid.fromBpm(bpm, 48_000),
            rawBpm = bpm, waveformOverview = listOf(0.25f, 0.75f), decodedTotalFrames = 5_000_000L,
            structureFingerprint = StructureSignals.FINGERPRINT,
            beatGridDoc = BeatGridDoc.encode(
                BeatGridDoc(BeatGrid.fromBpm(bpm, 48_000).startFrame, BeatGrid.fromBpm(bpm, 48_000).intervalFrames, 0.9f, BeatGridDoc.GridSource.MEASURED),
            ),
        ))
        return id
    }

    private object NoTagExtractor : com.ocbpautomixer.core.metadata.TagExtractor {
        override fun extract(source: com.ocbpautomixer.core.metadata.AudioSource): com.ocbpautomixer.core.metadata.TagReadResult =
            com.ocbpautomixer.core.metadata.TagReadResult.Ok(null)
    }

    private fun evidence(plan: MixPlan): String = buildString {
        append("chosen=").append(plan.chosenBpm).append("/").append(plan.chosenKey).append("/").append(plan.matchType)
        append(" pending=").append(plan.analysisPending)
        append(" exhausted=").append(plan.exhausted)
        append(" pool=")
        append(plan.candidatePool.joinToString(",") { "${it.bpmScore}/${it.totalScore}/${it.harmonicScore}" })
    }
}
