package com.ocbpautomixer.audio

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ocbpautomixer.audio.detect.KotlinDetectionPort
import com.ocbpautomixer.audio.diagnostics.RealAnalysisInput
import com.ocbpautomixer.audio.diagnostics.BeatGridIntervalFitParityCases
import com.ocbpautomixer.core.analysis.AnalysisResult
import com.ocbpautomixer.core.analysis.Analyzer
import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.analysis.BeatGridDerivation
import com.ocbpautomixer.core.analysis.BeatGridDoc
import com.ocbpautomixer.core.analysis.PhraseMapDoc
import com.ocbpautomixer.core.analysis.TrackAnalysisResolver
import com.ocbpautomixer.core.metadata.AnalysisRepository
import com.ocbpautomixer.core.metadata.AudioSource
import com.ocbpautomixer.core.metadata.TagExtractor
import com.ocbpautomixer.core.metadata.TagReadResult
import com.ocbpautomixer.core.metadata.TagWriter
import com.ocbpautomixer.core.metadata.db.AppDatabase
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue

/**
 * Story 6.5 (AC-8) — the **opt-in real-library evidence probe**. Runs the real analysis lane
 * (DesktopDecodePort → the real whole-track `StructureDetector` capture via
 * `KotlinDetectionPort.openStructureCapture` → `BeatGridDerivation`) over the repository's real MP3
 * fixtures and proves the robust interval fit replaces the 16 320-frame quantisation artefact with a
 * measured grid that agrees with the precise BPM-derived grid.
 *
 * Opt-in by design: the fixtures are git-ignored test artefacts and the run costs a full decode +
 * spectral capture per file, so this is not part of the default gate. JUnit reports an explicit skip
 * when `OCBP_GRID_PROBE` is not `1` or the fixtures are absent. When preserved analysis exports are
 * present, they seed an in-memory copy and run the real promotion path without BPM/key/tag work.
 *
 * Run:
 * ```
 * $env:JAVA_HOME = "$env:USERPROFILE\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"
 * $env:OCBP_GRID_PROBE = "1"
 * .\gradlew.bat :platformAudio:desktopTest --tests '*RealLibraryBeatGridProbeTest' --console=plain -i
 * ```
 */
class RealLibraryBeatGridProbeTest {

    private val fixtures = File(
        System.getenv("OCBP_GRID_PROBE_FIXTURES_DIR")
            ?: "../_bmad-output/test-artifacts/auto-mix-timing-diagnostic-2026-10-25/baseline-complete/inputs/desktop",
    )

    /**
     * The four tracks measured by the 2026-10-30 investigation, when their files are on this machine
     * (machine-specific paths by design — the probe skips any file that is absent).
     */
    private data class Investigated(val name: String, val file: File, val referenceInterval: Long, val requireMeasured: Boolean = true)
    private val investigated = listOf(
        Investigated("MONSTA", File("C:/Users/steve/Music/Turno - BONUS LEVELS FINALS/MP3/2. TURNO - MONSTA (BONUS LEVELS).mp3"), 16_540L),
        Investigated("PAY ATTENTION", File("C:/Users/steve/Music/Turno - BONUS LEVELS FINALS/MP3/4. TURNO - PAY ATTENTION (BOUNUS LEVELS).mp3"), 16_444L),
        Investigated("BOMBOCLAT DUB", File("C:/Users/steve/Music/YT-Liked/Drum Dad & Bass Boy - BOMBOCLAT DUB.mp3"), 16_536L),
        Investigated("Obsolete VIP", File("C:/Users/steve/Music/YT-Liked/Trinist - Obsolete VIP.mp3"), 16_352L, requireMeasured = false),
    )

    @Test
    fun `Story 6_5 AC-8 - real fixtures derive a MEASURED grid that matches the BPM grid`() {
        assumeTrue("Set OCBP_GRID_PROBE=1 to run the real-library probe", System.getenv("OCBP_GRID_PROBE") == "1")
        val files = listOf(30, 76, 220).map { File(fixtures, "$it.mp3") }
        assumeTrue("Real MP3 fixtures absent under ${fixtures.absolutePath}", files.all { it.isFile })

        val report = StringBuilder()
        report.appendLine("Story 6.5 real-library beat-grid probe (desktop JVM, 48 kHz anchor)")
        report.appendLine("file | bpm | bpmGrid | fitted | delta% | confidence | source | phraseConf | outro")
        var preservedRows = 0
        var measuredRows = 0
        for (file in files) {
            val export = File("build/diagnostic-real/desktop/${file.nameWithoutExtension}.json")
            val baseline = export.takeIf { it.isFile }?.let { RealAnalysisInput.read(it) }
            if (baseline != null) {
                assertNullLegacyDoc(baseline, file.name)
                preservedRows++
            }
            val row = analyse(file, baseline)
            val doc = assertNotNull(BeatGridDoc.decode(row.beatGridDoc), "${file.name}: no grid doc")
            val bpmGrid = assertNotNull(row.beatGrid, "${file.name}: no committed grid")
            val bpmInterval = BeatGrid.fromBpm(assertNotNull(row.bpm), 48_000).intervalFrames
            val deltaPercent = abs(doc.intervalFrames - bpmInterval).toDouble() / bpmInterval * 100.0
            val phrase = PhraseMapDoc.decode(row.phraseMapDoc, row.beatGrid)
            report.appendLine(
                "${file.name} | ${row.bpm} | $bpmInterval | ${doc.intervalFrames} | " +
                    "${"%.2f".format(deltaPercent)} | ${doc.confidence} | ${doc.source} | " +
                    "${phrase?.confidence ?: "none"} (${phrase?.boundaries?.size ?: 0} bounds) | " +
                    "${row.outroAnatomyDoc != null}",
            )

            // AC-8 assertions.
            assertEquals(BeatGridDoc.GridSource.MEASURED, doc.source, "${file.name}: expected a MEASURED grid")
            assertTrue(doc.confidence >= BeatGridDerivation.MIN_CONFIDENCE, "${file.name}: confidence ${doc.confidence}")
            assertTrue(deltaPercent <= 2.0, "${file.name}: fitted ${doc.intervalFrames} is $deltaPercent% from $bpmInterval")
            assertTrue(doc.intervalFrames != 16_320L, "${file.name}: the 10 ms quantisation artefact survived")
            // The committed grid must be the fitted grid, not the BPM fallback.
            assertEquals(doc.intervalFrames, bpmGrid.intervalFrames, "${file.name}: committed grid is not the fitted grid")
            measuredRows++
        }
        report.appendLine("fixture cohort: $preservedRows preserved stale rows; after=$measuredRows MEASURED, " +
            "${files.size - measuredRows} LOW_CONFIDENCE (in-memory sidecar only; live library untouched)")

        println(report)
    }

    @Test
    fun `Story 6_5 review P7 P8 - investigated files run independently and meet their measured reference`() {
        assumeTrue("Set OCBP_GRID_PROBE=1 to run investigated tracks", System.getenv("OCBP_GRID_PROBE") == "1")
        assumeTrue("No investigated MP3 files on this machine", investigated.any { it.file.isFile })
        val report = StringBuilder()
        report.appendLine("2026-10-30 investigated tracks (reference figures: MONSTA 16 540, PAY ATTENTION 16 444, " +
            "BOMBOCLAT DUB 16 536, Obsolete VIP 16 352)")
        for (case in investigated) {
            val name = case.name
            val file = case.file
            if (!file.isFile) {
                report.appendLine("$name | file absent — skipped")
                continue
            }
            val row = analyse(file)
            val doc = assertNotNull(BeatGridDoc.decode(row.beatGridDoc), "$name: no grid doc")
            val bpmInterval = row.bpm?.let { BeatGrid.fromBpm(it, 48_000).intervalFrames }
            report.appendLine(
                "$name | ${row.bpm} | $bpmInterval | ${doc.intervalFrames} | ${doc.confidence} | ${doc.source}",
            )
            assertInvestigatedFit(doc, case.referenceInterval, case.requireMeasured, name)
        }
        println(report)
    }

    @Test
    fun `Story 6_5 review P7 - investigated assertions reject degenerate wrong and weak fits`() {
        assertFailsWith<AssertionError> {
            assertInvestigatedFit(BeatGridDoc(0L, 0L, 0f, BeatGridDoc.GridSource.LOW_CONFIDENCE), 16_540L, true, "zero")
        }
        assertFailsWith<AssertionError> {
            assertInvestigatedFit(BeatGridDoc(0L, 16_320L, 1f, BeatGridDoc.GridSource.MEASURED), 16_540L, true, "wrong")
        }
        val weak = BeatGridDoc(0L, 16_540L, 0.4f, BeatGridDoc.GridSource.LOW_CONFIDENCE)
        assertFailsWith<AssertionError> { assertInvestigatedFit(weak, 16_540L, true, "weak") }
        assertInvestigatedFit(weak, 16_540L, false, "weak interval-only reference")
    }

    private fun assertInvestigatedFit(doc: BeatGridDoc, reference: Long, requireMeasured: Boolean, name: String) {
        assertTrue(doc.intervalFrames > 0L, "$name: no fitted interval")
        assertTrue(abs(doc.intervalFrames - reference) <= 4L, "$name: ${doc.intervalFrames} disagrees with reference $reference")
        if (requireMeasured) {
            assertEquals(BeatGridDoc.GridSource.MEASURED, doc.source, "$name: expected a measured fit")
            assertTrue(doc.confidence >= BeatGridDerivation.MIN_CONFIDENCE, "$name: confidence ${doc.confidence}")
        }
    }

    @Test
    fun `Story 6_5 AC-2 - six minute interval fit cost`() {
        assumeTrue("Set OCBP_GRID_PROBE=1 to measure interval-fit cost", System.getenv("OCBP_GRID_PROBE") == "1")
        for (cost in BeatGridIntervalFitParityCases.sixMinuteFitCosts()) {
            println("six-minute fit: period=${cost.period} beats=${cost.beats} firstMs=${cost.firstNanos / 1e6} " +
                "medianMs=${cost.medianNanos / 1e6} p95Ms=${cost.p95Nanos / 1e6}")
            assertTrue(cost.medianNanos < 10_000_000L, "AC-2: warmed six-minute fit must take single-digit milliseconds; " +
                "period=${cost.period} median=${cost.medianNanos / 1e6} ms")
        }
    }

    private fun assertNullLegacyDoc(row: AnalysisResult, name: String) {
        assertTrue(row.beatGridDoc != null && BeatGridDoc.decode(row.beatGridDoc) == null,
            "$name: preserved analysis must exercise stale-doc promotion")
    }

    /**
     * The real lane, end to end: a fresh in-memory sidecar, the real decode port, the real detection
     * port (so the real `StructureDetector` capture runs over the whole file), and the real
     * `TrackAnalysisResolver` promotion (when a preserved row is supplied) or detection pass.
     * Tag adapters never open or modify files; only an in-memory SQLite database is written.
     */
    private fun analyse(file: File, baseline: AnalysisResult? = null): AnalysisResult {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            AppDatabase.Schema.create(driver)
            val database = AppDatabase(driver)
            val uri = file.absoluteFile.toURI().toString()
            database.tracksQueries.insertOrIgnore(uri, file.name, "Probe")
            val trackId = database.tracksQueries.trackIdByUri(uri).executeAsOne()
            val repository = AnalysisRepository(database)
            if (baseline != null) repository.saveAnalysis(trackId, baseline)
            val resolver = TrackAnalysisResolver(
                decodePort = DesktopDecodePort(),
                analyzer = Analyzer(KotlinDetectionPort()),
                analysisRepository = repository,
                tagExtractor = object : TagExtractor {
                    // The probe must never touch the fixtures' tags.
                    override fun extract(source: AudioSource) = TagReadResult.Ok(null)
                },
                tagWriter = object : TagWriter {
                    override fun writeAnalysisTags(source: AudioSource, bpm: Float, musicalKey: String?) = true
                    override fun clearBpmTag(source: AudioSource) = true
                },
                // No pacing: this is a batch probe, nothing else is decoding.
                chunkPacingMs = 0L,
            )
            val source = AudioSource.FilePath(uri, file.path)
            if (baseline == null) {
                val resolution = resolver.detectAndPersist(trackId, source)
                assertTrue(resolution is TrackAnalysisResolver.Resolution.Detected, "${file.name}: $resolution")
            } else {
                assertTrue(resolver.isPromotionEligible(baseline), "${file.name}: preserved row must be queued")
                val outcome = runBlocking { resolver.promoteIfEligible(trackId, source) }
                assertEquals(TrackAnalysisResolver.PromotionOutcome.Promoted, outcome, "${file.name}: promotion failed")
            }
            return assertNotNull(repository.loadAnalysis(trackId), "${file.name}: no persisted row")
        } finally {
            driver.close()
        }
    }
}
