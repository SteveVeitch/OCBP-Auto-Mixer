package com.ocbpautomixer.audio

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ocbpautomixer.audio.detect.KotlinDetectionPort
import com.ocbpautomixer.audio.diagnostics.RealAnalysisInput
import com.ocbpautomixer.core.analysis.AnalysisResult
import com.ocbpautomixer.core.analysis.Analyzer
import com.ocbpautomixer.core.analysis.BeatGridDerivation
import com.ocbpautomixer.core.analysis.BeatGridDoc
import com.ocbpautomixer.core.analysis.GrooveCandidateBarDiag
import com.ocbpautomixer.core.analysis.GrooveScanTrace
import com.ocbpautomixer.core.analysis.StructureSignals
import com.ocbpautomixer.core.analysis.TrackAnalysisResolver
import com.ocbpautomixer.core.metadata.AnalysisRepository
import com.ocbpautomixer.core.metadata.AudioSource
import com.ocbpautomixer.core.metadata.TagExtractor
import com.ocbpautomixer.core.metadata.TagWriter
import com.ocbpautomixer.core.metadata.db.AppDatabase
import java.io.File
import java.time.LocalDate
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.Assume.assumeTrue

/**
 * CAP-1 (spec-epic7-live-session-followups, 2026-11-08) — the **opt-in whole-library downbeat
 * audit**: evidence, not CI. For every MEASURED row preserved from the live session sidecar (the
 * old side, exported by `tools/auto-mix-diagnostics/prepare_real.py` and read through
 * [RealAnalysisInput.readAudit]), the stored derivation fingerprint is stale under the CAP-1
 * bump, so the row re-derives through the exact Story 7.3 promotion path — a fresh capture from
 * the REAL audio file, the hardened derivation, one guarded publish — and the probe prints
 * `track id | title | old anchor | new anchor | delta bars | confidence (re-derived) | source`
 * (the confidence column is always the RE-DERIVED side; `|` in titles is neutralised so columns
 * stay aligned). Bar length always comes from the old row's own stored grid, movers are flagged
 * two-tier (≥ 1 bar vs 0.5–1 bars), and a summary breakdown closes the pass.
 *
 * Read-only against preserved rows and the live DB: only a per-row in-memory SQLite database is
 * ever written; tags are never opened or modified; BPM/key detection never runs (promotion
 * reuses the row's stored bpm). Absent files, unreadable exports and non-MEASURED rows are
 * skipped and noted; the pass never fails on them. The involved tracks (977 When We Murder
 * Sound, 100 WTFAMB) must move **exactly +1 bar, within one beat** of where the groove was
 * heard — asserted when their exports and audio files are present on this machine. The +1-bar
 * "wanted" figure is the OWNER's audible diagnosis (live-session evidence companion) projected
 * through the stored label and the old row's grid, not a measurement this probe performs.
 *
 * The asymmetry with the row-eligibility gate is deliberate and documented in
 * [com.ocbpautomixer.core.analysis.BeatGridDerivation]: this probe decodes the old side's docs
 * fingerprint-INSENSITIVELY (raw JSON) so a superseded fingerprint's coordinates remain readable
 * provenance, while eligibility keys off `BeatGridDoc.decode` returning null for superseded
 * fingerprints. Do not harden one side onto the other.
 *
 * Run:
 * ```
 * $env:JAVA_HOME = "$env:USERPROFILE\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"
 * uv run --no-project python tools/auto-mix-diagnostics/prepare_real.py   # fresh old-side rows, read-only DB
 * $env:OCBP_DOWNBEAT_AUDIT = "1"
 * .\gradlew.bat :platformAudio:desktopTest --tests '*RealLibraryDownbeatAuditProbeTest' --console=plain
 * ```
 * Escape hatches, documented (machine-specific by design — anything absent is skipped, noted):
 * - `OCBP_DOWNBEAT_AUDIT_ROWS_DIR` — the export dir prepare_real.py wrote the old side to
 *   (default `platformAudio/build/diagnostic-real/audit`).
 * - `OCBP_DOWNBEAT_AUDIT_IDS` — comma-separated track ids for a focused sweep; the evidence
 *   file's scope suffix is derived from it, so a focused run can never overwrite a full run's
 *   table or vice versa.
 * - `OCBP_LIVE_DB` — prepare_real.py's live-session DB override; the probe itself NEVER opens
 *   the live DB (its rows are the exports only).
 * - `OCBP_DOWNBEAT_AUDIT_EVIDENCE` — explicit evidence filename (inside `_bmad-output/
 *   test-artifacts/`) for a run that must keep a prior run's file beside it.
 * - `OCBP_DOWNBEAT_GROOVE_TRACE` — set to `1` for FOCUSED sweeps (an id filter) to also print,
 *   per row, the 2026-11-10 groove-scan evidence ([GrooveScanTrace]): every scanned candidate
 *   bar's entering/within masses and gates plus the scan's resolution, from a fresh deterministic
 *   capture via the diagnostics-only [TrackAnalysisResolver.captureStructureSignals]. The trace
 *   capture costs a second whole-file decode per row, so the full sweep does not trace (noted).
 * Capture the printed table under `_bmad-output/test-artifacts/` beside the session log (the
 * Design Notes requirement) — incremental writes handle that automatically, and a failed capture
 * is reported in the table itself.
 */
class RealLibraryDownbeatAuditProbeTest {

    /** Escape hatch: prepare_real.py's export dir for the old-side rows (its own default is
     * `platformAudio/build/diagnostic-real/audit`, relative to the repo root). */
    private val rowsDir = File(
        System.getenv("OCBP_DOWNBEAT_AUDIT_ROWS_DIR")
            ?: "build/diagnostic-real/audit",
    )

    private val involved = linkedSetOf(977L, 100L)

    private data class Involved(val oldAnchor: Long, val newAnchor: Long, val oldInterval: Long)

    /** Per involved track, the sweep's old-anchor → new-anchor outcome for the +1-bar pin. */
    private val involvedResults = mutableMapOf<Long, Involved>()

    /**
     * Evidence artifact for this run, resolved once per test invocation. Scope-safe naming: the id
     * scope (full sweep vs the [involved] filter) and the day are part of the filename, and
     * `OCBP_DOWNBEAT_AUDIT_EVIDENCE` overrides the whole name — a focused run must never
     * overwrite a different scope's preserved table (the 2026-11-09 review's clobber finding).
     */
    private fun evidenceFile(idScope: String): File {
        val override = System.getenv("OCBP_DOWNBEAT_AUDIT_EVIDENCE")
        val name = override?.takeIf { it.isNotBlank() }
            ?: "cap1-downbeat-audit-$idScope-${LocalDate.now()}.txt"
        return File("..", "_bmad-output/test-artifacts/$name")
    }

    /** Number of failed evidence snapshots; the first with its reason is reported in the table. */
    private var evidenceWriteFailures = 0

    private val docJson = Json { ignoreUnknownKeys = true }

    /** Opt-in (focused runs only, see the KDoc): print the CAP-1 groove-scan evidence per row. */
    private val grooveTraceEnabled = System.getenv("OCBP_DOWNBEAT_GROOVE_TRACE") == "1"

    /** [rederive] and [grooveScanTraceLines] share one tag rule: the audit never reads/writes tags. */
    private val auditNoTags = object : TagExtractor, TagWriter {
        override fun extract(source: AudioSource) = error("audit must not read tags")
        override fun writeAnalysisTags(source: AudioSource, bpm: Float, musicalKey: String?) =
            error("audit must not write tags")
        override fun clearBpmTag(source: AudioSource) = error("audit must not clear tags")
    }

    /**
     * CAP-1 harness insurance (not a derivation rule): the healthy per-row rate measured on the
     * focused run is ≈40 s, so a row's full promotion gets a hard [ROW_TIMEOUT_MS] budget. A
     * timed-out row is recorded as stuck and swept past — it keeps its committed grid and doc,
     * exactly like a failed or absent capture — and the sweep continues.
     *
     * The promote call runs on [Dispatchers.Default] under [withTimeout]: a suspension that
     * never regains a carrier cannot hold the whole pass, and the timer still fires for a
     * coroutine parked off-dispatcher (the observed 19:59:52 hang class).
     */
    private val ROW_TIMEOUT_MS = 90_000L

    /** Overall wall cap for the whole pass: on breach the sweep writes whatever table exists and
     * notes the remaining rows, rather than running unbounded. Generous above the healthy
     * full-sweep estimate (264 rows × ~40 s ≈ 3 h). */
    private val OVERALL_CAP_NANOS = 4L * 60 * 60 * 1_000_000_000L

    private data class OldRow(val audit: RealAnalysisInput.AuditRow, val doc: BeatGridDoc?)

    /** Pipe-in-titles previously misaligned the columns; the title is display text only. */
    private fun OldRow.titleOrBlank(): String =
        audit.title.ifBlank { "<untitled>" }.replace('|', '/')

    @Test
    fun `CAP-1 - every MEASURED row reports old vs new anchor with the involved movers pinned`() {
        assumeTrue("Set OCBP_DOWNBEAT_AUDIT=1 to run the downbeat audit",
            System.getenv("OCBP_DOWNBEAT_AUDIT") == "1")
        assumeTrue(
            "No old-side rows under ${rowsDir.absolutePath} — run tools/auto-mix-diagnostics/prepare_real.py first",
            rowsDir.isDirectory && rowsDir.listFiles().orEmpty().isNotEmpty(),
        )
        val idFilter = System.getenv("OCBP_DOWNBEAT_AUDIT_IDS")?.split(',')?.map { it.trim().toLongOrNull() }
            ?.filterNotNull()?.toSet()
        val idScope = when {
            idFilter.isNullOrEmpty() -> "all"
            else -> "focused-" + idFilter.sorted().joinToString("-")
        }
        val evidence = evidenceFile(idScope)
        val overallDeadline = System.nanoTime() + OVERALL_CAP_NANOS

        val report = StringBuilder()
        report.appendLine(
            "CAP-1 downbeat audit (desktop JVM, fresh capture from the real files, hardened " +
                "derivation, guarded promotion; delta bars measured on each old row's own stored grid)",
        )
        report.appendLine("track id | title | old anchor | new anchor | delta bars | confidence (re-derived) | source")

        var swept = 0
        var movedLeastOneBar = 0
        var movedHalfToOne = 0
        var movedBackward = 0
        var stayedSameBar = 0
        var skipped = 0
        var stuck = 0
        writeEvidence(report, evidence)
        for (export in rowsDir.listFiles().orEmpty().sortedBy { it.nameWithoutExtension.toLongOrNull() ?: Long.MAX_VALUE }) {
            if (!export.isFile) continue // directory entries are not exports
            val id = export.nameWithoutExtension.toLongOrNull()
            if (id == null) {
                // A non-numeric export name cannot name a track row; note it like every other
                // skip path so an unexpected file shape (notes.json, 977.json.bak) is visible.
                report.appendLine("${export.name} | non-numeric export name — no track id; skipped, noted")
                skipped++
                writeEvidence(report, evidence)
                continue
            }
            if (idFilter != null && id !in idFilter) continue
            if (System.nanoTime() > overallDeadline) {
                report.appendLine(
                    "OVERALL WALL CAP REACHED (${OVERALL_CAP_NANOS / 1_000_000_000.0 / 3600.0} h) — " +
                        "the remaining rows were not swept; the table above is the pass's complete output " +
                        "(per-row timeouts make the tail rows each ≤ 90 s).",
                )
                writeEvidence(report, evidence)
                break
            }
            val old = try { readOldRow(export) } catch (t: Throwable) {
                report.appendLine("$id | ${export.name} | unreadable export (${t::class.simpleName}) — skipped, noted")
                skipped++
                writeEvidence(report, evidence)
                continue
            }
            // CAP-1 (2026-11-10): the opt-in groove-scan evidence — printed for every focused row
            // INCLUDING fallback rows (the stranding class), before the MEASURED-only gate. The
            // trace path builds its own in-memory DB + resolver purely for read-only capture
            // delegation; the LIVE DB can never be touched and tags are never opened.
            if (grooveTraceEnabled) {
                if (idFilter == null) {
                    report.appendLine("$id | ${old.titleOrBlank()} | groove-scan skipped (focused runs only)")
                    writeEvidence(report, evidence)
                } else {
                    val traceAudio = File(old.audit.uri)
                    if (!traceAudio.isFile) {
                        report.appendLine("$id | ${old.titleOrBlank()} | groove-scan skipped (file absent)")
                        writeEvidence(report, evidence)
                    } else {
                        for (line in grooveScanTraceLines(id, old.titleOrBlank(), old.audit.row, traceAudio)) {
                            report.appendLine(line)
                        }
                        writeEvidence(report, evidence)
                    }
                }
            }
            val oldAnchor: Long? = old.doc?.takeIf { it.source == BeatGridDoc.GridSource.MEASURED }?.startFrame
            val oldInterval: Long? = old.doc?.takeIf { it.source == BeatGridDoc.GridSource.MEASURED }?.intervalFrames
            if (oldAnchor == null || oldInterval == null || oldInterval <= 0L) {
                // CAP-1 (2026-11-10): the fallback relabel keeps the legacy measured coordinates in
                // [BeatGridDoc.retainedMeasuredGrid] — print them so a stranding (fallback label on
                // an old anchor that a fresh capture demonstrably beats) is visible IN the artifact.
                val retainedNote = old.doc?.retainedMeasuredGrid
                    ?.let { " (retained measured ${it.startFrame}/${it.intervalFrames})" } ?: ""
                report.appendLine(
                    "$id | ${old.titleOrBlank()} | not a MEASURED row (${old.doc?.source}) — " +
                        "outside the audit scope$retainedNote",
                )
                skipped++
                writeEvidence(report, evidence)
                continue
            }
            val audio = File(old.audit.uri)
            if (!audio.isFile) {
                report.appendLine("$id | ${old.titleOrBlank()} | old anchor $oldAnchor | file absent — skipped, noted")
                skipped++
                writeEvidence(report, evidence)
                continue
            }
            val preserved = old.audit.row
            if (!(preserved.waveformOverview != null && preserved.bpm != null &&
                    preserved.analysisVersion == AnalysisResult.CURRENT_VERSION)
            ) {
                report.appendLine("$id | ${old.titleOrBlank()} | old anchor $oldAnchor | not a completable row — skipped, noted")
                skipped++
                writeEvidence(report, evidence)
                continue
            }
            when (val outcome = rederive(preserved, audio)) {
                is Rederive.Derived -> {
                    val delta = (outcome.doc.startFrame - oldAnchor).toDouble() / (4.0 * oldInterval)
                    val flag = when {
                        abs(delta) >= 1.0 -> "MOVED>=1bar"
                        abs(delta) >= 0.5 -> "MOVED 0.5-1bar"
                        else -> "same-bar"
                    }
                    report.appendLine(
                        "$id | ${old.titleOrBlank()} | $oldAnchor | ${outcome.doc.startFrame} | " +
                            "${"%.2f".format(delta)} $flag | ${outcome.doc.confidence} | ${outcome.doc.source}",
                    )
                    if (abs(delta) >= 1.0) movedLeastOneBar++ else if (abs(delta) >= 0.5) movedHalfToOne++
                    else stayedSameBar++
                    if (delta <= -0.5) movedBackward++
                    if (id in involved) involvedResults[id] = Involved(oldAnchor, outcome.doc.startFrame, oldInterval)
                    swept++
                    writeEvidence(report, evidence)
                }
                is Rederive.Stuck -> {
                    report.appendLine(
                        "$id | ${old.titleOrBlank()} | old anchor $oldAnchor | no new anchor (row stuck past " +
                            "${ROW_TIMEOUT_MS / 1000}s in promotion) — kept; noted",
                    )
                    stuck++
                    writeEvidence(report, evidence)
                }
                is Rederive.NotRederived -> {
                    report.appendLine(
                        "$id | ${old.titleOrBlank()} | old anchor $oldAnchor | no new anchor (${outcome.reason}) " +
                            "— kept; noted",
                    )
                    skipped++
                    writeEvidence(report, evidence)
                }
            }
        }
        report.appendLine(
            "swept $swept MEASURED rows (per-row in-memory sidecars only; live library untouched); " +
                "$skipped rows skipped-noted, $stuck rows stuck-noted above",
        )
        // Mover breakdown, two-tier so "movers >= 1 bar" (the SPEC's reporting clause) is exact
        // while sub-bar drift stays visible; backward movers (delta <= -0.5) are counted inside
        // their tier because they are owner-reviewable evidence, not pins.
        report.appendLine(
            "movers: $movedLeastOneBar at >=1 bar, $movedHalfToOne at 0.5-1 bar, $stayedSameBar same-bar " +
                "(backward movers among them: $movedBackward)",
        )

        // CAP-1 success numbers: the involved tracks' audibly-late groove moves exactly one bar.
        val involvedLines = mutableListOf<String>()
        var allInvolvedPinned = involved.isNotEmpty()
        for (id in involved) {
            val result = involvedResults[id]
            if (result == null) {
                involvedLines.add("track $id | NOT re-derived this run (absent export/file, focused sweep only)")
                allInvolvedPinned = false
                continue
            }
            val (oldAnchor, newAnchor, oldInterval) = result
            val oneBarFrame = oldAnchor + 4L * oldInterval
            val ok = newAnchor - oldAnchor >= oldInterval / 2 && abs(newAnchor - oneBarFrame) <= oldInterval
            allInvolvedPinned = allInvolvedPinned && ok
            involvedLines.add(
                "track $id | old $oldAnchor -> new $newAnchor (wanted $oneBarFrame; delta bars " +
                    "${"%.2f".format((newAnchor - oldAnchor).toDouble() / (4.0 * oldInterval))}) — " +
                    if (ok) "exactly +1 bar, within one beat" else "CAP-1 +1-bar assertion FAILED",
            )
        }
        report.appendLine(involvedLines.joinToString("\n"))
        // Only claim a pin when the involved tracks actually re-derived this run (a focused or
        // absent-file run must not assert what it did not exercise — the 2026-11-09 review).
        report.appendLine(
            if (allInvolvedPinned) {
                "involved tracks 977/100 asserted: moved exactly +1 bar, within one beat of the +1-bar target"
            } else {
                "involved tracks pin NOT exercised this run (see the NOT re-derived / failed lines above)"
            },
        )
        // Evidence, not CI: persist the WHOLE table — summary, involved and pin lines included —
        // before asserting, so a failed pin still leaves the complete run record beside the
        // session log (Design Notes requirement).
        writeEvidence(report, evidence)
        for (line in involvedLines) {
            assertTrue(!line.endsWith("CAP-1 +1-bar assertion FAILED"), line)
        }

        println(report)
    }

    /**
     * Whole-file snapshot of the run's table after every row (and once before the sweep), so a
     * killed or capped pass still leaves every processed row beside the session log. Returns
     * false — and appends a report line, so the failure is visible in the printed table too —
     * when the capture cannot be written (an unwritable path must never silently void the
     * evidence requirement while the test still passes).
     */
    private fun writeEvidence(report: StringBuilder, evidence: File): Boolean {
        return try {
            evidence.parentFile.mkdirs()
            evidence.writeText(report.toString())
            true
        } catch (t: Throwable) {
            val first = ++evidenceWriteFailures == 1
            if (first) {
                report.appendLine("EVIDENCE CAPTURE FAILED at ${evidence.path} (${t::class.simpleName}) — the table below is stdout-only")
            }
            false
        }
    }

    private fun readOldRow(export: File): OldRow {
        val audit = RealAnalysisInput.readAudit(export)
        val doc = runCatching {
            val bytes = audit.row.beatGridDoc ?: return@runCatching null
            val text = ByteArray(bytes.size) { bytes[it] }.decodeToString()
            // Plain JSON decode, deliberately fingerprint-INSENSITIVE: the old side is audit
            // provenance (see the class KDoc's asymmetry note).
            docJson.decodeFromString(BeatGridDoc.serializer(), text)
        }.getOrNull()
        return OldRow(audit, doc)
    }

    /** A timed-out row (harness insurance, not a derivation outcome): the row keeps its committed
     * grid/doc exactly like a failed capture, and its id is recorded. */
    private sealed interface Rederive {
        data class Derived(val doc: BeatGridDoc) : Rederive
        data class Stuck(val reason: String) : Rederive
        data class NotRederived(val reason: String) : Rederive
    }

    /** Depth-bounded cause walk: does this cancellation chain carry a [TimeoutCancellationException]? */
    private fun wrapsTimeout(jammed: Throwable, depth: Int): Boolean {
        if (jammed is TimeoutCancellationException) return true
        val cause = jammed.cause ?: return false
        return depth < 8 && wrapsTimeout(cause, depth + 1)
    }

    /** One row's full Story 7.3 promotion through the real desktop decode + detection ports. */
    private fun rederive(preserved: AnalysisResult, audio: File): Rederive {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            AppDatabase.Schema.create(driver)
            val database = AppDatabase(driver)
            database.tracksQueries.insertOrIgnore(audio.absolutePath, audio.name, "Audit")
            val trackId = database.tracksQueries.trackIdByUri(audio.absolutePath).executeAsOne()
            val repository = AnalysisRepository(database)
            repository.saveAnalysis(trackId, preserved)
            val noTags = auditNoTags
            val resolver = TrackAnalysisResolver(
                decodePort = DesktopDecodePort(),
                analyzer = Analyzer(KotlinDetectionPort()),
                analysisRepository = repository,
                tagExtractor = noTags,
                tagWriter = noTags,
                // No pacing: a batch probe, nothing else is decoding.
                chunkPacingMs = 0L,
            )
            if (!resolver.isPromotionEligible(preserved)) return Rederive.NotRederived("not promotion-eligible")
            val source = AudioSource.FilePath(audio.absolutePath, audio.absolutePath)
            // Harness insurance (review 2026-11-09): one row's promotion/decode failure — a schema
            // error, a corrupt audio file, any non-cancellation Throwable — is that row's outcome,
            // never the pass's: catch it into NotRederived so the sweep continues, and rethrow
            // ONLY a true non-wrapped CancellationException (a genuine cancellation of the pass).
            return try {
                val outcome = try {
                    runBlocking {
                        withTimeout(ROW_TIMEOUT_MS) {
                            withContext(Dispatchers.Default) { resolver.promoteIfEligible(trackId, source) }
                        }
                    }
                } catch (jammed: TimeoutCancellationException) {
                    return Rederive.Stuck("row stuck past ${ROW_TIMEOUT_MS / 1000}s in promotion")
                } catch (jammed: kotlinx.coroutines.CancellationException) {
                    // promoteIfEligible rethrows cancellation verbatim; a timeout that arrives
                    // wrapped (a cause chain) is still this row's 90 s budget, not a test failure.
                    if (wrapsTimeout(jammed, 0)) {
                        return Rederive.Stuck("row stuck past ${ROW_TIMEOUT_MS / 1000}s in promotion")
                    }
                    throw jammed
                }
                val saved = repository.loadAnalysis(trackId)
                val doc = saved?.let { BeatGridDoc.decode(it.beatGridDoc) }
                when {
                    outcome == TrackAnalysisResolver.PromotionOutcome.Promoted && saved != null && doc != null ->
                        Rederive.Derived(doc)
                    else -> Rederive.NotRederived(
                        "outcome=${outcome::class.simpleName} (failed/weak capture keeps the committed grid)",
                    )
                }
            } catch (jammed: kotlinx.coroutines.CancellationException) {
                throw jammed
            } catch (sneaky: Throwable) {
                Rederive.NotRederived("rederivation threw ${sneaky::class.simpleName}: ${sneaky.message}")
            }
        } finally {
            driver.close()
        }
    }

    /**
     * CAP-1 (2026-11-10): one row's groove-scan evidence — a fresh deterministic full capture
     * (the same [TrackAnalysisResolver.captureStructureSignals] the production lanes use, no rule
     * duplication anywhere), one traced derive whose ONLY purpose is the printed evidence, and the
     * fresh doc's anchor for direct comparison with the row's committed coordinates. Read-only:
     * the in-memory DB is never loaded with the row and nothing here writes anything.
     */
    private fun grooveScanTraceLines(
        id: Long,
        title: String,
        preserved: AnalysisResult,
        audio: File,
    ): List<String> {
        val lines = mutableListOf<String>()
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            AppDatabase.Schema.create(driver)
            val database = AppDatabase(driver)
            val resolver = TrackAnalysisResolver(
                decodePort = DesktopDecodePort(),
                analyzer = Analyzer(KotlinDetectionPort()),
                analysisRepository = AnalysisRepository(database),
                tagExtractor = auditNoTags,
                tagWriter = auditNoTags,
                // No pacing: a batch probe, nothing else is decoding (mirrors rederive).
                chunkPacingMs = 0L,
            )
            runCatching {
                runBlocking {
                    withTimeout(ROW_TIMEOUT_MS) {
                        withContext(Dispatchers.Default) {
                            val signals = resolver.captureStructureSignals(
                                AudioSource.FilePath(audio.absolutePath, audio.absolutePath),
                                pacingMs = 0L,
                            )
                            if (signals == null || signals == StructureSignals.EMPTY) {
                                lines.add("$id | $title | groove-scan | capture unavailable (undecodable/empty) — noted")
                                return@withContext
                            }
                            val traces = mutableListOf<GrooveScanTrace>()
                            val doc = BeatGridDerivation.derive(signals, preserved.bpm) { traces.add(it) }
                            traces.forEach { trace ->
                                lines.addAll(grooveTraceRowLines(id, title, trace))
                            }
                            val committed = preserved.beatGrid
                            lines.add(
                                "$id | $title | groove-scan | fresh derive anchor=${doc.startFrame} " +
                                    "interval=${doc.intervalFrames} source=${doc.source} conf=${doc.confidence} | " +
                                    "committed anchor=${committed?.startFrame}/${committed?.intervalFrames}",
                            )
                        }
                    }
                }
            }.onFailure { t ->
                lines.add("$id | $title | groove-scan failed (${t::class.simpleName}) — noted")
            }
        } finally {
            driver.close()
        }
        return lines
    }

    /** The human-parseable rows for one [GrooveScanTrace] (header + one line per scanned bar).
     * k prints the rule's own candidate bar number (the [GrooveCandidateBarDiag.candidateIndex]
     * convention) — the first cut added 1 twice, mislabeling every bar by one (caught on the
     * 2026-11-10 evidence run). */
    private fun grooveTraceRowLines(id: Long, title: String, trace: GrooveScanTrace): List<String> {
        fun Double?.f(): String = if (this == null || !isFinite()) "null" else "%.4f".format(this)
        val lines = mutableListOf(
            "$id | $title | groove-scan | resolvedBar=${trace.resolvedCandidateBar ?: "null"} " +
                "steadyStart=${trace.steadyStartFrame} " +
                "fittedInterval=${trace.fittedIntervalFrames} fittedAnchor=${
                    if (trace.fittedAnchorFrame.isFinite()) "%.2f".format(trace.fittedAnchorFrame) else "nan"
                } tolerance=${
                    if (trace.toleranceFrames.isFinite()) "%.2f".format(trace.toleranceFrames) else "nan"
                } peak=${trace.scanPeakMass.f()} noiseFloor=${trace.noiseFloorMass.f()} " +
                "resolved=${trace.resolvedAnchor ?: "null"} by=${trace.resolvedBy}",
        )
        trace.bars.forEach { bar: GrooveCandidateBarDiag ->
            lines.add(
                "$id | $title | groove-scan | k=${bar.candidateIndex} " +
                    "barLine=${bar.barLineFrame.f()} entering=${bar.enteringMass.f()} " +
                    "within=${bar.withinMass.f()} massOK=${bar.massQualified} " +
                    "change=${bar.change.f()} changeOK=${bar.changeQualified} " +
                    "snap=${bar.snappedBeat ?: "null"}",
            )
        }
        return lines
    }
}
