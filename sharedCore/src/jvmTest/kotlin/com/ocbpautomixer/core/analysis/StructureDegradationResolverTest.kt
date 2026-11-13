package com.ocbpautomixer.core.analysis

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ocbpautomixer.core.audio.DecodePort
import com.ocbpautomixer.core.audio.TrackDecoder
import com.ocbpautomixer.core.metadata.AnalysisRepository
import com.ocbpautomixer.core.metadata.AnalysisRange
import com.ocbpautomixer.core.metadata.AudioSource
import com.ocbpautomixer.core.metadata.TagExtractor
import com.ocbpautomixer.core.metadata.TagReadResult
import com.ocbpautomixer.core.metadata.TagWriter
import com.ocbpautomixer.core.metadata.db.AppDatabase
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** Story 7.2: persisted optional data must not turn a usable cache hit into required analysis. */
class StructureDegradationResolverTest {
    private val source = AudioSource.FilePath("file:///legacy.mp3", "/legacy.mp3")
    private val base = AnalysisResult(
        AnalysisResult.CURRENT_VERSION, 128f, "8A", BeatGrid(7_200L, 22_500L),
        rawBpm = 128f, decodedTotalFrames = 5_760_000L, waveformOverview = listOf(0.2f, 0.8f),
    )

    @Test
    fun `complete cached rows stay instant across absent corrupt and weak structure`() {
        val weak = BeatGridDoc.encode(BeatGridDoc(0L, 0L, 0f, BeatGridDoc.GridSource.LOW_CONFIDENCE))
        val variants = listOf(
            base,
            base.copy(structureFingerprint = StructureSignals.FINGERPRINT),
            base.copy(beatGridDoc = weak),
            base.copy(beatGridDoc = listOf(1, 2), phraseMapDoc = listOf(3), outroAnatomyDoc = listOf(4)),
            base.copy(beatGridDoc = weak, structureFingerprint = "structure/old",
                phraseMapDoc = PhraseMapDoc.encode(PhraseMapDoc(emptyList(), 0f)),
                outroAnatomyDoc = OutroAnatomyDoc.encode(OutroAnatomyDoc(
                    OutroAnatomyDoc.OutroClassification.UNEVEN, 0L, 0f))),
        )
        for (row in variants) for (decodable in listOf(true, false)) {
            Fixture(row, decodable).use { fx ->
                repeat(2) {
                    val instant = assertIs<TrackAnalysisResolver.Resolution.Instant>(fx.resolver.resolve(fx.id, source))
                    assertEquals(row, instant.result)
                    assertTrue(instant.result.isAnalysisComplete)
                    assertEquals(row, fx.repository.loadAnalysis(fx.id))
                }
                fx.assertNoRequiredWork()
                assertEquals(0, fx.decoderOpens.get(), "resolve must not capture optional structure inline")
            }
        }
    }

    @Test
    fun `structure documents do not rescue missing waveform or stale MVP analysis`() {
        val marked = base.copy(
            beatGridDoc = BeatGridDoc.encode(BeatGridDoc(7_200L, 22_500L, 1f, BeatGridDoc.GridSource.MEASURED)),
            structureFingerprint = StructureSignals.FINGERPRINT,
        )
        for (row in listOf(marked.copy(waveformOverview = null), marked.copy(analysisVersion = AnalysisResult.CURRENT_VERSION - 1))) {
            Fixture(row).use { fx ->
                assertEquals(TrackAnalysisResolver.Resolution.NeedsDetection, fx.resolver.resolve(fx.id, source))
                assertTrue(!row.isAnalysisComplete)
                assertEquals(0, fx.detectorCalls.get())
                assertEquals(0, fx.tagReads.get())
                assertEquals(0, fx.tagWrites.get())
                assertEquals(if (row.analysisVersion == AnalysisResult.CURRENT_VERSION) 0 else 1, fx.tagClears.get())
            }
        }
    }

    @Test
    fun `legacy marker repair needs neither capture support nor a decodable source`() = runBlocking {
        for (decodable in listOf(true, false)) for (document in listOf<List<Byte>?>(null, listOf(1, 2))) {
            Fixture(base.copy(beatGridDoc = document), decodable).use { fx ->
                assertTrue(fx.resolver.refreshStructureIfNeeded(fx.id, source))
                val saved = assertNotNull(fx.repository.loadAnalysis(fx.id))
                val marker = assertNotNull(BeatGridDoc.decode(saved.beatGridDoc))
                assertEquals(BeatGridDoc.GridSource.BPM_FALLBACK, marker.source)
                assertEquals(base.beatGrid!!.startFrame, marker.startFrame)
                assertEquals(base.beatGrid.intervalFrames, marker.intervalFrames)
                assertEquals(0f, marker.confidence)
                assertEquals(base.copy(beatGridDoc = saved.beatGridDoc, suggestCandidatesDoc = saved.suggestCandidatesDoc), saved)
                assertFalse(fx.resolver.refreshStructureIfNeeded(fx.id, source), "no repeat marker write")
                assertEquals(0, fx.decoderOpens.get())
                fx.assertNoRequiredWork()
            }
        }
        Fixture(base.copy(bpm = null, rawBpm = null, beatGrid = null)).use { fx ->
            assertTrue(fx.resolver.refreshStructureIfNeeded(fx.id, source))
            val saved = assertNotNull(fx.repository.loadAnalysis(fx.id))
            assertEquals(BeatGridDoc.GridSource.LOW_CONFIDENCE, BeatGridDoc.decode(saved.beatGridDoc)?.source)
            assertEquals(null, saved.beatGrid)
            assertFalse(saved.isAnalysisComplete)
        }
    }

    @Test
    fun `optional capture preserves MVP and tags and EMPTY completion converges without a fingerprint`() = runBlocking {
        for (signals in listOf(StructureSignals.EMPTY, StructureSignals(48_000, 100, listOf(0.1f), emptyList(), emptyList()))) {
            Fixture(base).use { fx ->
                fx.captureSignals = signals
                assertTrue(fx.resolver.refreshStructureIfNeeded(fx.id, source))
                val saved = assertNotNull(fx.repository.loadAnalysis(fx.id))
                assertEquals(base.copy(beatGridDoc = saved.beatGridDoc, phraseMapDoc = saved.phraseMapDoc,
                    outroAnatomyDoc = saved.outroAnatomyDoc, structureFingerprint = saved.structureFingerprint,
                    suggestCandidatesDoc = saved.suggestCandidatesDoc), saved)
                assertNotNull(PhraseMapDoc.decode(saved.phraseMapDoc))
                assertNotNull(OutroAnatomyDoc.decode(saved.outroAnatomyDoc))
                assertEquals(if (signals == StructureSignals.EMPTY) null else StructureSignals.FINGERPRINT, saved.structureFingerprint)
                assertFalse(fx.resolver.refreshStructureIfNeeded(fx.id, source))
                val instant = assertIs<TrackAnalysisResolver.Resolution.Instant>(fx.resolver.resolve(fx.id, source))
                assertFalse(instant.structureRefreshNeeded, "completed weak docs are not pending, even without capture fingerprint")
                assertEquals(1, fx.decoderOpens.get())
                assertEquals(1, fx.decoderCloses.get())
                fx.assertNoRequiredWork()
            }
        }
    }

    @Test
    fun `optional capture preserves valid grid documents and cannot promote a different measured grid`() = runBlocking {
        for (provenance in BeatGridDoc.GridSource.entries) {
            val document = BeatGridDoc.encode(BeatGridDoc(7_200L, 22_500L, 0.8f, provenance))
            Fixture(base.copy(beatGridDoc = document)).use { fx ->
                fx.captureSignals = StructureSignals(48_000, 100, List(4000) { 0.1f },
                    List(80) { 40_000L + it * 22_500L }, listOf(40_000L))
                assertTrue(fx.resolver.refreshStructureIfNeeded(fx.id, source))
                val saved = assertNotNull(fx.repository.loadAnalysis(fx.id))
                assertEquals(document, saved.beatGridDoc)
                assertEquals(base.beatGrid, saved.beatGrid)
                assertNull(saved.phraseMapDoc, "an incompatible measured map stays retryable, never a completed weak marker")
                fx.assertNoRequiredWork()
            }
        }
    }

    @Test
    fun `a failed optional capture leaves cached MVP usable and closes its decoder`() = runBlocking {
        Fixture(base).use { fx ->
            fx.captureSignals = StructureSignals.EMPTY
            fx.onCaptureFinish = { error("capture unavailable") }
            assertFalse(fx.resolver.refreshStructureIfNeeded(fx.id, source))
            val saved = assertNotNull(fx.repository.loadAnalysis(fx.id))
            assertNotNull(BeatGridDoc.decode(saved.beatGridDoc), "marker repair precedes capture failure")
            assertEquals(base.copy(beatGridDoc = saved.beatGridDoc), saved)
            assertIs<TrackAnalysisResolver.Resolution.Instant>(fx.resolver.resolve(fx.id, source))
            assertEquals(1, fx.decoderCloses.get())
            fx.assertNoRequiredWork()
        }
    }

    @Test
    fun `an old optional capture cannot publish over new same-version analysis or range correction`() = runBlocking {
        for (provenance in listOf(BeatGridDoc.GridSource.MEASURED, BeatGridDoc.GridSource.BPM_FALLBACK)) {
            Fixture(base).use { fx ->
                fx.captureSignals = StructureSignals(48_000, 100, listOf(0.1f), emptyList(), emptyList())
                val replacement = base.copy(bpm = 160f, rawBpm = 320f, musicalKey = "9B",
                    beatGrid = BeatGrid(11_000L, 18_000L), waveformOverview = listOf(0.9f),
                    decodedTotalFrames = 4_800_000L, structureFingerprint = StructureSignals.FINGERPRINT,
                    beatGridDoc = BeatGridDoc.encode(BeatGridDoc(11_000L, 18_000L, 0.9f, provenance)),
                    phraseMapDoc = PhraseMapDoc.encode(PhraseMapDoc(emptyList(), 0f)),
                    outroAnatomyDoc = OutroAnatomyDoc.encode(OutroAnatomyDoc(
                        OutroAnatomyDoc.OutroClassification.UNEVEN, 4_000_000L, 0f)))
                // Deterministic interleaving: newer control-side work lands after capture started,
                // immediately before the old capture offers its result for publication.
                fx.onCaptureFinish = { fx.repository.saveAnalysis(fx.id, replacement) }
                assertTrue(fx.resolver.refreshStructureIfNeeded(fx.id, source), "the committed marker repair is still reported")
                assertEquals(replacement, fx.repository.loadAnalysis(fx.id))
                fx.assertNoRequiredWork()
            }
        }
    }

    private val offGridBase = AnalysisResult(
        AnalysisResult.CURRENT_VERSION, 120f, "8A", BeatGrid(0L, 24_000L),
        rawBpm = 120f, decodedTotalFrames = 7_296_000L, waveformOverview = listOf(0.2f, 0.8f),
        beatGridDoc = BeatGridDoc.encode(BeatGridDoc(0L, 24_000L, 0f, BeatGridDoc.GridSource.BPM_FALLBACK)),
    )

    /** Review D2: enough quantised observations to establish +/-4-frame precision, still anchored after the intro. */
    private val offGridSignals = StructureSignals(48_000, 100,
        List(15_200) { if (it % 50 == 0) { if (it < 7_200) 1f else 0.1f } else 0f },
        (0 until 300).map { 48_000L + it * 24_000L }, listOf(48_000L))

    @Test
    fun `Story 7_3 - an inactive fallback track promotes grid phrase and outro from one capture`() = runBlocking {
        for (doc in listOf<List<Byte>?>(offGridBase.beatGridDoc, null, listOf(1, 2))) {
            Fixture(offGridBase.copy(beatGridDoc = doc)).use { fx ->
                fx.captureSignals = offGridSignals
                assertEquals(TrackAnalysisResolver.PromotionOutcome.Promoted, fx.resolver.promoteIfEligible(fx.id, source))
                val saved = assertNotNull(fx.repository.loadAnalysis(fx.id))
                assertEquals(BeatGrid(48_000L, 24_000L), saved.beatGrid, "bar 1 is the true Downbeat, not file zero")
                val grid = assertNotNull(BeatGridDoc.decode(saved.beatGridDoc))
                assertEquals(BeatGridDoc.GridSource.MEASURED, grid.source)
                assertEquals(48_000L, grid.startFrame)
                val phrase = assertNotNull(PhraseMapDoc.decode(saved.phraseMapDoc, saved.beatGrid), "phrase map on the promoted grid")
                assertTrue(phrase.boundaries.isNotEmpty())
                assertTrue(phrase.boundaries.all { (it.startFrame - 48_000L) % (4 * 24_000L) == 0L }, "boundaries on bar lines")
                assertNotNull(OutroAnatomyDoc.decode(saved.outroAnatomyDoc))
                assertEquals(StructureSignals.FINGERPRINT, saved.structureFingerprint)
                assertEquals(offGridBase.copy(beatGrid = saved.beatGrid, beatGridDoc = saved.beatGridDoc,
                    phraseMapDoc = saved.phraseMapDoc, outroAnatomyDoc = saved.outroAnatomyDoc,
                    structureFingerprint = saved.structureFingerprint,
                    suggestCandidatesDoc = saved.suggestCandidatesDoc), saved, "MVP fields untouched")
                assertFalse(fx.resolver.isPromotionEligible(saved))
                assertEquals(TrackAnalysisResolver.PromotionOutcome.NotEligible, fx.resolver.promoteIfEligible(fx.id, source))
                assertEquals(1, fx.decoderOpens.get())
                fx.assertNoRequiredWork()
            }
        }
    }

    @Test
    fun `Story 7_3 - a weak capture keeps the committed grid and records a completed low-confidence marker`() = runBlocking {
        Fixture(offGridBase).use { fx ->
            fx.captureSignals = StructureSignals(48_000, 100, List(4100) { 0.1f }, listOf(48_000L, 61_000L, 99_000L), emptyList())
            assertEquals(TrackAnalysisResolver.PromotionOutcome.LowConfidence, fx.resolver.promoteIfEligible(fx.id, source))
            val saved = assertNotNull(fx.repository.loadAnalysis(fx.id))
            assertEquals(offGridBase.beatGrid, saved.beatGrid)
            assertEquals(BeatGridDoc.GridSource.LOW_CONFIDENCE, BeatGridDoc.decode(saved.beatGridDoc)?.source)
            assertTrue(assertNotNull(PhraseMapDoc.decode(saved.phraseMapDoc)).boundaries.isEmpty(), "no boundaries from an untrusted grid")
            assertFalse(fx.resolver.isPromotionEligible(saved), "low confidence is a completed outcome")
            assertIs<TrackAnalysisResolver.Resolution.Instant>(fx.resolver.resolve(fx.id, source))
            fx.assertNoRequiredWork()
        }
    }

    @Test
    fun `Story 7_3 - measured rows and empty or unavailable captures are never promoted`() = runBlocking {
        val measured = offGridBase.copy(beatGridDoc = BeatGridDoc.encode(BeatGridDoc(0L, 24_000L, 0.9f, BeatGridDoc.GridSource.MEASURED)))
        Fixture(measured).use { fx ->
            fx.captureSignals = offGridSignals
            assertEquals(TrackAnalysisResolver.PromotionOutcome.NotEligible, fx.resolver.promoteIfEligible(fx.id, source))
            assertEquals(0, fx.decoderOpens.get())
        }
        for (signals in listOf<StructureSignals?>(null, StructureSignals.EMPTY)) {
            Fixture(offGridBase).use { fx ->
                fx.captureSignals = signals
                assertEquals(TrackAnalysisResolver.PromotionOutcome.Unavailable, fx.resolver.promoteIfEligible(fx.id, source))
                assertEquals(offGridBase, fx.repository.loadAnalysis(fx.id))
                assertTrue(fx.resolver.isPromotionEligible(offGridBase), "unavailable is retryable, not completed")
                fx.assertNoRequiredWork()
            }
        }
    }

    @Test
    fun `Story 7_3 - an active track is never captured and activation mid-capture discards the result`() = runBlocking {
        Fixture(offGridBase).use { fx ->
            fx.captureSignals = offGridSignals
            val active = object : TrackAnalysisResolver.PromotionGuard {
                override fun isInactive(trackId: Long) = false
                override fun publishIfInactive(trackId: Long, publish: () -> Boolean): Boolean? = null
            }
            assertEquals(TrackAnalysisResolver.PromotionOutcome.Discarded, fx.resolver.promoteIfEligible(fx.id, source, active))
            assertEquals(0, fx.decoderOpens.get())
        }
        Fixture(offGridBase).use { fx ->
            fx.captureSignals = offGridSignals
            var activated = false
            fx.onCaptureFinish = { activated = true }
            val guard = object : TrackAnalysisResolver.PromotionGuard {
                override fun isInactive(trackId: Long) = !activated
                override fun publishIfInactive(trackId: Long, publish: () -> Boolean): Boolean? = if (activated) null else publish()
            }
            assertEquals(TrackAnalysisResolver.PromotionOutcome.Discarded, fx.resolver.promoteIfEligible(fx.id, source, guard))
            assertEquals(offGridBase, fx.repository.loadAnalysis(fx.id), "nothing written for a track that became active")
        }
        Fixture(offGridBase).use { fx ->
            fx.captureSignals = offGridSignals
            val newer = offGridBase.copy(bpm = 124f, rawBpm = 124f)
            fx.onCaptureFinish = { fx.repository.saveAnalysis(fx.id, newer) }
            assertEquals(TrackAnalysisResolver.PromotionOutcome.Discarded, fx.resolver.promoteIfEligible(fx.id, source))
            assertEquals(newer, fx.repository.loadAnalysis(fx.id), "a stale capture never overwrites newer analysis")
        }
    }

    /**
     * Story 6.5: the JSON a pre-fix build wrote — no `derivationFingerprint`, so [BeatGridDoc.decode]
     * treats it as stale (absent), exactly like a corrupt column.
     */
    private fun legacyDoc(startFrame: Long, intervalFrames: Long, confidence: Float, source: String): List<Byte> =
        """{"startFrame":$startFrame,"intervalFrames":$intervalFrames,"confidence":$confidence,"source":"$source"}"""
            .encodeToByteArray().toList()

    @Test
    fun `Story 6_5 - a legacy measured doc is stale, so the row is promotion-eligible again`() = runBlocking {
        val legacyMeasured = offGridBase.copy(
            beatGridDoc = legacyDoc(0L, 24_000L, 0.9f, "MEASURED"),
            structureFingerprint = StructureSignals.FINGERPRINT,
        )
        Fixture(legacyMeasured).use { fx ->
            assertNull(BeatGridDoc.decode(legacyMeasured.beatGridDoc), "a pre-6.5 doc decodes as stale")
            val instant = assertIs<TrackAnalysisResolver.Resolution.Instant>(fx.resolver.resolve(fx.id, source))
            assertTrue(instant.gridRefreshNeeded, "a stale grid doc requests optional maintenance, not required analysis")
            assertEquals(legacyMeasured.beatGrid, instant.result.beatGrid, "decoding a stale doc never moves the committed grid")
            assertTrue(
                fx.resolver.isPromotionEligible(legacyMeasured),
                "a stale MEASURED row must be re-derived, not short-circuited as completed",
            )
            fx.captureSignals = offGridSignals
            assertEquals(TrackAnalysisResolver.PromotionOutcome.Promoted, fx.resolver.promoteIfEligible(fx.id, source))
            val saved = assertNotNull(fx.repository.loadAnalysis(fx.id))
            assertEquals(BeatGrid(48_000L, 24_000L), saved.beatGrid)
            assertEquals(BeatGridDoc.GridSource.MEASURED, BeatGridDoc.decode(saved.beatGridDoc)?.source)
            assertNotNull(PhraseMapDoc.decode(saved.phraseMapDoc, saved.beatGrid), "phrase map promoted with the grid")
            assertNotNull(OutroAnatomyDoc.decode(saved.outroAnatomyDoc), "outro promoted with the grid")
            assertFalse(fx.resolver.isPromotionEligible(saved), "a completed re-derivation leaves the queue")
            fx.assertNoRequiredWork()
        }
    }

    @Test
    fun `CAP-1 - a superseded-fingerprint measured doc is stale and re-derives under the new fingerprint`() = runBlocking {
        // The live library's pre-CAP-1 shape: a real MEASURED doc carrying the superseded v2
        // derivation marker. Same queue behavior as a legacy doc: stale, re-derive, converge.
        val supersededMeasured = offGridBase.copy(
            beatGridDoc = """{"startFrame":0,"intervalFrames":24000,"confidence":0.9,"source":"MEASURED",
                "derivationFingerprint":"beat-grid/robust-interval-fit-v2"}""".encodeToByteArray().toList(),
            structureFingerprint = StructureSignals.FINGERPRINT,
        )
        Fixture(supersededMeasured).use { fx ->
            assertNull(BeatGridDoc.decode(supersededMeasured.beatGridDoc), "a superseded-fingerprint doc decodes as stale")
            assertTrue(fx.resolver.isPromotionEligible(supersededMeasured), "stale-fingerprint MEASURED = eligible")
            fx.captureSignals = offGridSignals
            assertEquals(TrackAnalysisResolver.PromotionOutcome.Promoted, fx.resolver.promoteIfEligible(fx.id, source))
            val saved = assertNotNull(fx.repository.loadAnalysis(fx.id))
            val doc = assertNotNull(BeatGridDoc.decode(saved.beatGridDoc))
            assertEquals(BeatGridDoc.FINGERPRINT, doc.derivationFingerprint, "re-derived under the current fingerprint")
            assertEquals(BeatGrid(48_000L, 24_000L), saved.beatGrid)
            assertTrue(supersededMeasured.copy(beatGrid = saved.beatGrid, beatGridDoc = saved.beatGridDoc,
                phraseMapDoc = saved.phraseMapDoc, outroAnatomyDoc = saved.outroAnatomyDoc,
                suggestCandidatesDoc = saved.suggestCandidatesDoc) == saved,
                "MVP/tag-era columns untouched (bpm/key/rawBpm/decoded/waveform)")
            assertFalse(fx.resolver.isPromotionEligible(saved), "a completed re-derivation leaves the queue")
            fx.assertNoRequiredWork()
        }
    }

    @Test
    fun `CAP-1 - a stale measured row whose capture fails keeps the grid and stays eligible`() = runBlocking {
        val staleMeasured = offGridBase.copy(
            beatGridDoc = """{"startFrame":0,"intervalFrames":24000,"confidence":0.9,"source":"MEASURED",
                "derivationFingerprint":"beat-grid/robust-interval-fit-v2"}""".encodeToByteArray().toList(),
            structureFingerprint = StructureSignals.FINGERPRINT,
        )
        for (signals in listOf<StructureSignals?>(null, StructureSignals.EMPTY)) {
            Fixture(staleMeasured).use { fx ->
                fx.captureSignals = signals
                assertEquals(TrackAnalysisResolver.PromotionOutcome.Unavailable, fx.resolver.promoteIfEligible(fx.id, source))
                assertEquals(staleMeasured, fx.repository.loadAnalysis(fx.id), "a failed/absent capture keeps the grid and its doc")
                assertTrue(
                    fx.resolver.isPromotionEligible(staleMeasured),
                    "unavailable is retryable (bounded later by the queue), not completed",
                )
                fx.assertNoRequiredWork()
            }
        }
    }

    @Test
    fun `Story 6_5 - a stale measured marker repairs without a capture or a committed grid change`() = runBlocking {
        val oldGrid = assertNotNull(offGridBase.beatGrid)
        val stale = offGridBase.copy(
            beatGridDoc = legacyDoc(oldGrid.startFrame, oldGrid.intervalFrames, 0.9f, "MEASURED"),
            structureFingerprint = StructureSignals.FINGERPRINT,
            phraseMapDoc = PhraseMapDoc.encode(PhraseMapDoc(emptyList(), 0f)),
            outroAnatomyDoc = OutroAnatomyDoc.encode(OutroAnatomyDoc(
                OutroAnatomyDoc.OutroClassification.UNEVEN, 0L, 0f,
            )),
        )
        Fixture(stale).use { fx ->
            assertTrue(fx.resolver.refreshStructureIfNeeded(fx.id, source))
            val saved = assertNotNull(fx.repository.loadAnalysis(fx.id))
            val marker = assertNotNull(BeatGridDoc.decode(saved.beatGridDoc))
            assertEquals(BeatGridDoc.GridSource.BPM_FALLBACK, marker.source)
            assertEquals(oldGrid, saved.beatGrid)
            assertEquals(stale.copy(beatGridDoc = saved.beatGridDoc), saved, "only the stale provenance marker is repaired")
            assertTrue(fx.resolver.isPromotionEligible(saved), "marker repair must not falsely complete re-derivation")
            assertFalse(fx.resolver.refreshStructureIfNeeded(fx.id, source), "marker repair converges")
            assertEquals(0, fx.decoderOpens.get(), "valid dependent docs make marker repair capture-free")
            fx.assertNoRequiredWork()
        }
    }

    @Test
    fun `Story 6_5 - a guard-rejected fit keeps the committed grid and records the fitted marker`() = runBlocking {
        Fixture(offGridBase).use { fx ->
            // 23 400 frames ≈ 123.08 BPM against the row's 120 BPM: 2.56 % apart. That clears the
            // 5 % octave gate but fails the 2 % adoption guard, so the fit is recorded and never
            // committed — the row keeps its BPM-downsampled grid.
            fx.captureSignals = StructureSignals(
                48_000, 100, List(4100) { 0.1f },
                (0 until 80).map { 48_000L + it * 23_400L }, listOf(48_000L),
            )
            assertEquals(TrackAnalysisResolver.PromotionOutcome.LowConfidence, fx.resolver.promoteIfEligible(fx.id, source))
            val saved = assertNotNull(fx.repository.loadAnalysis(fx.id))
            assertEquals(offGridBase.beatGrid, saved.beatGrid, "the committed grid is kept")
            val marker = assertNotNull(BeatGridDoc.decode(saved.beatGridDoc))
            assertEquals(BeatGridDoc.GridSource.LOW_CONFIDENCE, marker.source)
            assertEquals(23_400L, marker.intervalFrames, "the fitted interval is recorded, never zeroed")
            assertTrue(assertNotNull(PhraseMapDoc.decode(saved.phraseMapDoc)).boundaries.isEmpty(), "no map on an unadopted grid")
            assertFalse(fx.resolver.isPromotionEligible(saved), "low confidence is a completed outcome")
            assertEquals(TrackAnalysisResolver.PromotionOutcome.NotEligible, fx.resolver.promoteIfEligible(fx.id, source))
            assertEquals(1, fx.decoderOpens.get(), "completed weak fits must not be captured again")
            fx.assertNoRequiredWork()
        }
    }

    @Test
    fun `Story 6_5 review P2 - legacy measured range protection survives marker repair and persistence`() = runBlocking {
        val oldGrid = BeatGrid(45_120L, 22_560L)
        val legacy = base.copy(
            beatGrid = oldGrid,
            beatGridDoc = legacyDoc(oldGrid.startFrame, oldGrid.intervalFrames, 0.9f, "MEASURED"),
            phraseMapDoc = PhraseMapDoc.encode(PhraseMapDoc(emptyList(), 0f)),
            outroAnatomyDoc = OutroAnatomyDoc.encode(OutroAnatomyDoc(OutroAnatomyDoc.OutroClassification.UNEVEN, 0L, 0f)),
        )
        for (repairFirst in listOf(false, true)) {
            Fixture(legacy).use { fx ->
                if (repairFirst) {
                    assertTrue(fx.resolver.refreshStructureIfNeeded(fx.id, source))
                    assertEquals(0, fx.decoderOpens.get())
                }
                fx.range = AnalysisRange.RANGE_0_100
                val resolved = assertIs<TrackAnalysisResolver.Resolution.Instant>(fx.resolver.resolve(fx.id, source))
                assertEquals(64f, resolved.result.bpm)
                assertEquals(oldGrid, resolved.result.beatGrid, "a stale measured grid never rescales before promotion")
                assertEquals(oldGrid, fx.repository.loadAnalysis(fx.id)?.beatGrid)
                assertTrue(fx.resolver.isPromotionEligible(resolved.result), "provenance is not permission to trust/complete a stale fit")
                fx.range = AnalysisRange.RANGE_80_180
                val restored = assertIs<TrackAnalysisResolver.Resolution.Instant>(fx.resolver.resolve(fx.id, source))
                assertEquals(oldGrid, restored.result.beatGrid, "range toggles must not compound phase/interval changes")
            }
        }
    }

    @Test
    fun `Story 6_5 review P1 - a rejected legacy measured fit clears trusted phrase and outro documents`() = runBlocking {
        val grid = BeatGrid(0L, 16_320L)
        val phrase = PhraseMapDoc(listOf(
            PhraseMapDoc.PhraseBoundary(0L, 4, PhraseMapDoc.PhraseLabel.INTRO),
            PhraseMapDoc.PhraseBoundary(16L * grid.intervalFrames, 4, PhraseMapDoc.PhraseLabel.OUTRO),
        ), 0.8f, gridStartFrame = 0L, gridIntervalFrames = grid.intervalFrames)
        val legacy = offGridBase.copy(
            bpm = 180f, rawBpm = 180f, beatGrid = grid,
            beatGridDoc = legacyDoc(0L, grid.intervalFrames, 0.9f, "MEASURED"),
            phraseMapDoc = PhraseMapDoc.encode(phrase),
            outroAnatomyDoc = OutroAnatomyDoc.encode(OutroAnatomyDoc(
                OutroAnatomyDoc.OutroClassification.DJ_FRIENDLY, 1_500_000L, 0.9f,
            )),
            structureFingerprint = StructureSignals.FINGERPRINT,
        )
        for (repairFirst in listOf(false, true)) {
            Fixture(legacy).use { fx ->
                if (repairFirst) assertTrue(fx.resolver.refreshStructureIfNeeded(fx.id, source))
                fx.captureSignals = StructureSignals(48_000, 100, List(12_000) { 0.1f },
                    List(300) { it * 16_540L / 480L * 480L }, emptyList())
                assertEquals(TrackAnalysisResolver.PromotionOutcome.LowConfidence, fx.resolver.promoteIfEligible(fx.id, source))
                val saved = assertNotNull(fx.repository.loadAnalysis(fx.id))
                assertEquals(grid, saved.beatGrid)
                assertEquals(BeatGridDoc.GridSource.LOW_CONFIDENCE, BeatGridDoc.decode(saved.beatGridDoc)?.source)
                assertTrue(assertNotNull(PhraseMapDoc.decode(saved.phraseMapDoc, grid)).boundaries.isEmpty())
                assertTrue(assertNotNull(OutroAnatomyDoc.decode(saved.outroAnatomyDoc)).confidence < OutroDerivation.MIN_CONFIDENCE)
                assertFalse(fx.resolver.isPromotionEligible(saved))
                fx.assertNoRequiredWork()
            }
        }
    }

    @Test
    fun `Story 6_5 review D2 - insufficient quantised precision is a completed nonblocking fallback`() = runBlocking {
        Fixture(offGridBase).use { fx ->
            fx.captureSignals = StructureSignals(48_000, 100, List(100) { 0.1f },
                listOf(0L, 16_320L, 32_640L, 49_440L), emptyList())
            // Same-period reference makes this precision-only, not an adoption/octave rejection.
            val before = assertNotNull(fx.repository.loadAnalysis(fx.id)).copy(bpm = 174.6f, rawBpm = 174.6f)
            fx.repository.saveAnalysis(fx.id, before)
            assertEquals(TrackAnalysisResolver.PromotionOutcome.LowConfidence, fx.resolver.promoteIfEligible(fx.id, source))
            val saved = assertNotNull(fx.repository.loadAnalysis(fx.id))
            assertEquals(before.beatGrid, saved.beatGrid)
            assertFalse(fx.resolver.isPromotionEligible(saved))
            assertIs<TrackAnalysisResolver.Resolution.Instant>(fx.resolver.resolve(fx.id, source))
            fx.assertNoRequiredWork()
        }
    }

    private inner class Fixture(row: AnalysisResult, private val decodable: Boolean = true) : AutoCloseable {
        private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        val database = AppDatabase(driver)
        val repository = AnalysisRepository(database)
        val id: Long
        val decoderOpens = AtomicInteger()
        val decoderCloses = AtomicInteger()
        val detectorCalls = AtomicInteger()
        val tagReads = AtomicInteger()
        val tagWrites = AtomicInteger()
        val tagClears = AtomicInteger()
        val resolver: TrackAnalysisResolver
        var captureSignals: StructureSignals? = null
        var onCaptureFinish: () -> Unit = {}
        var range = AnalysisRange.RANGE_80_180

        init {
            AppDatabase.Schema.create(driver)
            database.tracksQueries.insertOrIgnore(source.uri, "legacy.mp3", "Legacy")
            id = database.tracksQueries.trackIdByUri(source.uri).executeAsOne()
            repository.saveAnalysis(id, row)
            val decode = object : DecodePort {
                override fun canDecode(source: AudioSource) = decodable
                override fun openDecoder(source: AudioSource): TrackDecoder {
                    decoderOpens.incrementAndGet()
                    return object : TrackDecoder {
                        private var delivered = false
                        override fun decodeNextChunk(out: FloatArray): Int {
                            if (delivered) return 0
                            delivered = true
                            out.fill(0.1f)
                            return minOf(256, out.size / 2)
                        }
                        override fun totalFrames() = 256L
                        override fun seekTo(outputFrame: Long) = Unit
                        override fun close() { decoderCloses.incrementAndGet() }
                    }
                }
            }
            val detector = object : DetectionPort {
                override fun detectBpm(samples: FloatArray, sampleRate: Int, minBpm: Double, maxBpm: Double): Float {
                    detectorCalls.incrementAndGet()
                    error("Optional enrichment must not detect BPM")
                }
                override fun detectKey(samples: FloatArray, sampleRate: Int): String? {
                    detectorCalls.incrementAndGet()
                    error("Optional enrichment must not detect key")
                }
                override fun computeBeatGrid(bpm: Float, sampleRate: Int, startFrame: Long) = BeatGrid.fromBpm(bpm, sampleRate, startFrame)
                override fun openStructureCapture(sampleRate: Int): StructureCapture? {
                    val signals = captureSignals ?: return null
                    return object : StructureCapture {
                        override fun accept(chunk: FloatArray, frames: Int) = Unit
                        override fun finish(): StructureSignals {
                            onCaptureFinish()
                            return signals
                        }
                    }
                }
            }
            val tags = object : TagExtractor {
                override fun extract(source: AudioSource): TagReadResult {
                    tagReads.incrementAndGet()
                    return TagReadResult.Ok(null)
                }
            }
            val writer = object : TagWriter {
                override fun writeAnalysisTags(source: AudioSource, bpm: Float, musicalKey: String?): Boolean {
                    tagWrites.incrementAndGet()
                    return true
                }
                override fun clearBpmTag(source: AudioSource): Boolean {
                    tagClears.incrementAndGet()
                    return true
                }
            }
            resolver = TrackAnalysisResolver(decode, Analyzer(detector), repository, tags, writer,
                analysisRangeProvider = { range }, chunkPacingMs = 0L)
        }

        fun assertNoRequiredWork() {
            assertEquals(0, detectorCalls.get())
            assertEquals(0, tagReads.get())
            assertEquals(0, tagWrites.get())
            assertEquals(0, tagClears.get())
        }

        override fun close() = driver.close()
    }
}
