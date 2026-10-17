package com.ocbpautomixer.core.core

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ocbpautomixer.core.analysis.AnalysisResult
import com.ocbpautomixer.core.analysis.Analyzer
import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.analysis.DetectionPort
import com.ocbpautomixer.core.analysis.TrackAnalysisResolver
import com.ocbpautomixer.core.audio.AudioEnginePort
import com.ocbpautomixer.core.audio.Deck
import com.ocbpautomixer.core.audio.DeckTransportState
import com.ocbpautomixer.core.audio.DecodePort
import com.ocbpautomixer.core.audio.RenderSnapshot
import com.ocbpautomixer.core.audio.TrackDecoder
import com.ocbpautomixer.core.metadata.AnalysisRepository
import com.ocbpautomixer.core.metadata.AudioSource
import com.ocbpautomixer.core.metadata.LibraryFilter
import com.ocbpautomixer.core.metadata.LibraryRepository
import com.ocbpautomixer.core.metadata.NoRepeatPoolRepository
import com.ocbpautomixer.core.metadata.PoolStateRepository
import com.ocbpautomixer.core.metadata.TagExtractor
import com.ocbpautomixer.core.metadata.TagReadResult
import com.ocbpautomixer.core.metadata.TagWriter
import com.ocbpautomixer.core.metadata.TrackTags
import com.ocbpautomixer.core.metadata.db.AppDatabase
import com.ocbpautomixer.core.mixplan.HarmonicBpmPicker
import com.ocbpautomixer.core.mixplan.MatchType
import com.ocbpautomixer.core.mixplan.MixPlanRepository
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class EngineFakeTrackDecoder(private val totalFrames: Int) : TrackDecoder {
    private var delivered = 0
    override fun decodeNextChunk(out: FloatArray): Int {
        val outFrames = out.size / 2
        val remaining = totalFrames - delivered
        if (remaining <= 0) return 0
        val toDeliver = minOf(outFrames, remaining)
        for (i in 0 until toDeliver) {
            out[i * 2] = 0.1f
            out[i * 2 + 1] = 0.1f
        }
        delivered += toDeliver
        return toDeliver
    }

    override fun totalFrames(): Long = totalFrames.toLong()

    /** Story 5.1: repositions [delivered] so seek tests can assert resumed decode position. */
    override fun seekTo(outputFrame: Long) {
        delivered = outputFrame.toInt().coerceIn(0, totalFrames)
    }

    override fun close() = Unit
}

/** Same shape as MixerControllerTest's fake, plus per-uri open failures for the fall-through test. */
private class EngineFakeDecodePort(
    private val decodable: Boolean = true,
    private val totalFrames: Int = 5_000_000,
    private val openThrowsForUris: Set<String> = emptySet(),
) : DecodePort {
    override fun canDecode(source: AudioSource): Boolean = decodable
    override fun openDecoder(source: AudioSource): TrackDecoder {
        if (source.uri in openThrowsForUris) throw IllegalStateException("simulated stuck/failing codec open")
        return EngineFakeTrackDecoder(totalFrames)
    }
}

/**
 * The engine measures its bounded analysis wait against the MASTER FRAME CLOCK (AD-20), so this
 * fake exposes a settable frame value plus an optional per-call advance so the timeout test can
 * drive the clock forward deterministically without wall-clock sleeps.
 */
private class EngineFakeAudioEnginePort : AudioEnginePort {
    val nowFrames = AtomicLong(0L)
    var advancePerCall: Long = 0L

    private val activeDecks = mutableSetOf<DeckId>()
    private val calls = mutableListOf<String>()

    fun activeDecks(): Set<DeckId> = activeDecks.toSet()
    fun recordedCalls(): List<String> = calls.toList()

    override fun start() = Unit
    override fun stop() = Unit
    override fun publish(snapshot: RenderSnapshot) = Unit

    override fun currentFrame(): Long {
        val value = nowFrames.getAndAdd(advancePerCall)
        return value
    }

    override fun underrunCount(): Long = 0L
    override fun audiblePositionFrames(deckId: DeckId): Long = 0L
    override fun completedScheduleTargets(deckId: DeckId): Int = 0
    override fun pushDecodedFrames(deckId: DeckId, frames: FloatArray, count: Int): Int {
        calls.add("pushDecodedFrames($deckId)")
        return count
    }

    override fun useDecodedTrackSource(deckId: DeckId) {
        calls.add("useDecodedTrackSource($deckId)")
        activeDecks.add(deckId)
    }

    override fun clearDecodedTrackSource(deckId: DeckId) {
        calls.add("clearDecodedTrackSource($deckId)")
        activeDecks.remove(deckId)
    }

    override fun setDecodedSourcePaused(deckId: DeckId, paused: Boolean) {
        calls.add("setDecodedSourcePaused($deckId, $paused)")
    }

    override fun seekResetDeckPosition(deckId: DeckId, audibleTargetFrame: Long) {
        calls.add("seekResetDeckPosition($deckId, $audibleTargetFrame)")
    }
}

/** Detection that always throws — [TrackAnalysisResolver.detectAndPersist] turns this into Failed without writing anything. */
private class ThrowingDetectionPort : DetectionPort {
    override fun detectBpm(samples: FloatArray, sampleRate: Int, minBpm: Double, maxBpm: Double): Float =
        throw IllegalStateException("detection never lands")

    override fun detectKey(samples: FloatArray, sampleRate: Int): String? =
        throw IllegalStateException("detection never lands")

    override fun computeBeatGrid(bpm: Float, sampleRate: Int, startFrame: Long): BeatGrid =
        throw IllegalStateException("detection never lands")
}

private class NoTagExtractor : TagExtractor {
    override fun extract(source: AudioSource): TagReadResult = TagReadResult.Ok(null)
}

/** Story 5-6 P11: a track whose MP3 tags are plausible — the resolver's tag fast path returns an
 *  Instant CURRENT row (lossy integer-rounded bpm, no waveform) WITHOUT any real decode. */
private class PlausibleTagExtractor(private val bpm: Float = 127f, private val key: String = "9A") : TagExtractor {
    override fun extract(source: AudioSource): TagReadResult =
        TagReadResult.Ok(TrackTags(bpm = bpm, musicalKey = key))
}

private class EngineTagWriter : TagWriter {
    override fun writeAnalysisTags(source: AudioSource, bpm: Float, musicalKey: String?): Boolean = true
    override fun clearBpmTag(source: AudioSource): Boolean = true
}

private fun engineInMemoryDatabase(): AppDatabase {
    val driver: SqlDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, java.util.Properties())
    AppDatabase.Schema.create(driver)
    return AppDatabase(driver)
}

private fun engineSource(name: String) = AudioSource.FilePath(uri = "file:///$name.wav", path = "/$name.wav")

/**
 * Story 3.3 (Task 3): exercises [MixCycleEngine] end-to-end over REAL repositories/picker/decks
 * wired to fakes (the established MixerControllerTest pattern), covering the story's full I/O
 * matrix: happy commit, attempted-but-failed fall-through, bounded-wait analysis gating,
 * exhaustion, and refusal.
 */
class MixCycleEngineTest {

    private class Fixture(
        decodable: Boolean = true,
        detectionPort: DetectionPort = object : DetectionPort {
            override fun detectBpm(samples: FloatArray, sampleRate: Int, minBpm: Double, maxBpm: Double): Float = 128f
            override fun detectKey(samples: FloatArray, sampleRate: Int): String? = "8A"
            override fun computeBeatGrid(bpm: Float, sampleRate: Int, startFrame: Long): BeatGrid =
                BeatGrid(startFrame = startFrame, intervalFrames = 1000L)
            // Story 5-6 code review: the fixture's detection port is waveform-capable so a genuine
            // detection pass writes a Story 5-3-complete row (waveform non-null) — the awaitAnalysis
            // poll gate accepts exactly those, and there is no decodedTotalFrames arm to lean on.
            override fun computeWaveformOverview(samples: FloatArray, sampleRate: Int): FloatArray =
                floatArrayOf(0.25f, 0.5f, 1f, 0.5f)
        },
        openThrowsForUris: Set<String> = emptySet(),
        totalFrames: Int = 5_000_000,
        val analysisCommitWaitFrames: Long = 4_800L,
        val advancePerCall: Long = 0L,
        val maxStalledPolls: Int = MixCycleEngine.DEFAULT_MAX_STALLED_POLLS,
        tagExtractor: TagExtractor = NoTagExtractor(),
    ) {
        val database = engineInMemoryDatabase()
        val decodePort = EngineFakeDecodePort(decodable = decodable, totalFrames = totalFrames, openThrowsForUris = openThrowsForUris)
        // Always-full ring ({ _, _ -> 0 }): the decode-ahead loop parks on backoff instead of
        // draining the fake stream, so a committed deck stays PLAYING deterministically (a
        // draining fake decoder would race the test's own assertion to end-of-stream).
        val deck1 = Deck(decodePort) { _, _ -> 0 }
        val deck2 = Deck(decodePort) { _, _ -> 0 }
        val decks = mapOf(DeckId.DECK_1 to deck1, DeckId.DECK_2 to deck2)
        val audioEnginePort = EngineFakeAudioEnginePort().apply { this.advancePerCall = this@Fixture.advancePerCall }
        val analysisRepository = AnalysisRepository(database)
        val poolStateRepository = PoolStateRepository(database)
        val noRepeatPoolRepository = NoRepeatPoolRepository(database)
        val mixPlanRepository = MixPlanRepository(database)
        val libraryRepository = LibraryRepository(
            database,
            tagExtractor = tagExtractor,
            sourceFileName = { null },
        )
        val resolver = TrackAnalysisResolver(
            decodePort = decodePort,
            analyzer = Analyzer(detectionPort),
            analysisRepository = analysisRepository,
            tagExtractor = tagExtractor,
            tagWriter = EngineTagWriter(),
            // Diagnosis fix 2026-09-15: zero out the real 50 ms inter-chunk pacing — detection now
            // full-decodes the stream to verify its length, and at the production pace this
            // fixture's abstract 5_000_000-frame fake would stretch a one-time detection past the
            // bounded-wait tests' timeouts (~61 s). Unit tests exercise the policy, not the pacing.
            chunkPacingMs = 0L,
        )
        val picker = HarmonicBpmPicker(
            libraryRepository = libraryRepository,
            analysisRepository = analysisRepository,
            noRepeatPoolRepository = noRepeatPoolRepository,
            mixPlanRepository = mixPlanRepository,
            canDecode = { decodePort.canDecode(it) },
        )
        val engine = MixCycleEngine(
            picker = picker,
            decks = decks,
            audioEnginePort = audioEnginePort,
            analysisRepository = analysisRepository,
            poolStateRepository = poolStateRepository,
            noRepeatPoolRepository = noRepeatPoolRepository,
            mixPlanRepository = mixPlanRepository,
            trackAnalysisResolver = resolver,
            libraryRepository = libraryRepository,
            analysisCommitWaitFrames = analysisCommitWaitFrames,
            pollIntervalMs = 25L,
            maxStalledPolls = maxStalledPolls,
        )

        fun insertTrack(uri: String, title: String = "Title"): Long {
            database.tracksQueries.insertOrIgnore(uri = uri, file_name = "$uri.mp3", title = title)
            return database.tracksQueries.trackIdByUri(uri).executeAsOne()
        }

        fun analyze(trackId: Long, bpm: Float?, key: String?) {
            analysisRepository.saveAnalysis(
                trackId,
                AnalysisResult(
                    analysisVersion = AnalysisResult.CURRENT_VERSION,
                    bpm = bpm,
                    musicalKey = key,
                    beatGrid = null,
                    // Story 5-3: seeded rows are waveform-bearing so the engine's awaitAnalysis
                    // resolve() fast path returns the seed INSTANT instead of escalating to a
                    // (fake) re-detection that would overwrite the seeded bpm/key before commit.
                    waveformOverview = listOf(0.25f, 0.5f, 1f, 0.5f),
                ),
            )
        }

        /** Story 5-6: models a tag fast-path row — CURRENT_VERSION, integer-rounded bpm/key from the
         *  MP3 tag, waveformOverview null because no decode ever ran. Unlike [analyze], the resolver
         *  escalates this to NeedsDetection, so the engine MUST surface loading and re-detect before
         *  committing (never trust the lossy tag value as detector-grade). */
        fun analyzeTagSourced(trackId: Long, bpm: Float?, key: String?) {
            analysisRepository.saveAnalysis(
                trackId,
                AnalysisResult(
                    analysisVersion = AnalysisResult.CURRENT_VERSION,
                    bpm = bpm,
                    musicalKey = key,
                    beatGrid = null,
                    waveformOverview = null,
                ),
            )
        }
    }

    @Test
    fun `Story 5_6 - a tag-sourced candidate is re-detected before commit and commits the detector's full-precision bpm`() = runBlocking {
        // A tag fast-path row carries an integer-rounded LOSSY bpm the moment no real decode ever
        // ran (waveformOverview == null). The AD-8 commit gate must not pass that value off as
        // detector-grade: surface loading, re-detect through the single resolver lane (which
        // escalates a waveform-less CURRENT row to NeedsDetection), and commit the full-precision
        // bpm the detector actually lands.
        val fx = Fixture(
            maxStalledPolls = Int.MAX_VALUE, // the fake master clock never advances (see the pending test)
            totalFrames = 48_000 * 4, // keep the paced detectAndPersist pass fast
            detectionPort = object : DetectionPort {
                override fun detectBpm(samples: FloatArray, sampleRate: Int, minBpm: Double, maxBpm: Double): Float = 126.3021f
                override fun detectKey(samples: FloatArray, sampleRate: Int): String? = "9A"
                override fun computeBeatGrid(bpm: Float, sampleRate: Int, startFrame: Long): BeatGrid =
                    BeatGrid(startFrame = startFrame, intervalFrames = 1000L)
                // Story 5-6 code review: the landed row must be waveform-bearing so the poll's
                // waveform arm admits it (there is no longer a decodedTotalFrames arm to lean on).
                override fun computeWaveformOverview(samples: FloatArray, sampleRate: Int): FloatArray =
                    floatArrayOf(0.25f, 0.5f, 1f, 0.5f)
            },
        )
        val tagSourcedId = fx.insertTrack("file:///a.wav")
        fx.analyzeTagSourced(tagSourcedId, bpm = 127f, key = "9A") // lossy tag value - would look like a strict harmonic best if trusted
        fx.analyze(999L, bpm = 128f, key = "8A") // playing reference, detector-complete

        val events = mutableListOf<MixCycleEvent>()
        val outcome = withTimeout(60_000) {
            fx.engine.runCycle(
                sessionId = "s1",
                activeFilter = LibraryFilter(),
                playingDeckId = DeckId.DECK_1,
                freedDeckId = DeckId.DECK_2,
                playingTrackId = 999L,
                playingBpm = 128f,
                onEvent = events::add,
            )
        }

        val committed = assertIs<MixCycleOutcome.Committed>(outcome)
        assertEquals(tagSourcedId, committed.plan.chosenTrackId)
        assertEquals(
            126.3021f,
            committed.plan.chosenBpm,
            "the plan records the DETECTOR's full-precision bpm, never the lossy integer-rounded tag value",
        )
        assertFalse(committed.plan.candidatePool.single { it.trackId == tagSourcedId }.attemptFailed, "re-detection succeeded - the commit is real, not a fall-through")
        assertTrue(
            events.any { it is MixCycleEvent.Loading && it.deckId == DeckId.DECK_2 && it.message == Command.ANALYZING_MESSAGE },
            "a tag-sourced candidate must surface the loading state while re-detection runs (AD-8)",
        )
        assertEquals(DeckTransportState.PLAYING, fx.deck2.transportState)
    }

    @Test
    fun `Story 5_6 - the picker demotes a tag-sourced row below a complete in-band candidate - code review`() = runBlocking {
        // Code review 2026-09-27: the single-candidate test cannot prove demotion, so this adds the
        // second complete pool member. The tag-sourced row CLAIMS 9A (harmonically compatible with
        // the playing 8A) at 127 within the strict band — a tier-1 HARMONIC winner IF the lossy tag
        // were trusted. It must instead be classified tier-3 incomplete and demoted to the stage-4
        // tail, so a lower-priority but detector-complete in-band candidate (125, non-harmonic 2A =
        // stage-2 BPM_ONLY) commits first.
        val fx = Fixture(
            maxStalledPolls = Int.MAX_VALUE,
            totalFrames = 48_000 * 4,
            detectionPort = object : DetectionPort {
                override fun detectBpm(samples: FloatArray, sampleRate: Int, minBpm: Double, maxBpm: Double): Float = 126.3021f
                override fun detectKey(samples: FloatArray, sampleRate: Int): String? = "9A"
                override fun computeBeatGrid(bpm: Float, sampleRate: Int, startFrame: Long): BeatGrid =
                    BeatGrid(startFrame = startFrame, intervalFrames = 1000L)
                override fun computeWaveformOverview(samples: FloatArray, sampleRate: Int): FloatArray =
                    floatArrayOf(0.25f, 0.5f, 1f, 0.5f)
            },
        )
        val tagSourcedId = fx.insertTrack("file:///a.wav")
        fx.analyzeTagSourced(tagSourcedId, bpm = 127f, key = "9A") // would be a harmonic best if the tag were trusted
        val completeId = fx.insertTrack("file:///b.wav")
        fx.analyze(completeId, bpm = 125f, key = "2A") // detector-complete, in-band, deliberately non-harmonic
        fx.analyze(999L, bpm = 128f, key = "8A") // playing reference, detector-complete

        val events = mutableListOf<MixCycleEvent>()
        val outcome = withTimeout(20_000) {
            fx.engine.runCycle(
                sessionId = "s1",
                activeFilter = LibraryFilter(),
                playingDeckId = DeckId.DECK_1,
                freedDeckId = DeckId.DECK_2,
                playingTrackId = 999L,
                playingBpm = 128f,
                onEvent = events::add,
            )
        }

        val committed = assertIs<MixCycleOutcome.Committed>(outcome)
        assertEquals(
            completeId,
            committed.plan.chosenTrackId,
            "the complete in-band candidate must outrank the demoted tag-sourced row",
        )
        assertEquals(MatchType.BPM_ONLY, committed.plan.matchType)
        assertEquals(125f, committed.plan.chosenBpm)
        assertFalse(committed.plan.exhausted)
        assertTrue(
            committed.plan.candidatePool.any { it.trackId == tagSourcedId },
            "the demoted tag-sourced row is still recorded in the plan for inspectability (AD-6)",
        )
        assertTrue(events.isEmpty(), "the winner is detector-complete - no loading/re-detection fired")
        val poolState = fx.poolStateRepository.get("s1")
        assertTrue(poolState != null && !poolState.exhausted)
        assertEquals(2L, poolState.totalPoolSize)
        assertEquals(
            1L,
            poolState.analysisPendingCount,
            "the tag-sourced row is the only analysis-pending member under Story 5-6 completeness",
        )
        assertEquals(DeckTransportState.PLAYING, fx.deck2.transportState)
    }

    @Test
    fun `Story 5_6 - a plausible MP3-tag fast path never commits the tag bpm - re-detection first - code review`() = runBlocking {
        // Code review 2026-09-27 (D1): the resolver's tag fast path (TrackAnalysisResolver.kt:218-251)
        // returns an Instant CURRENT row carrying the lossy tag bpm with NO waveform when a track's
        // MP3 tags are plausible but it has no sidecar row yet. Before the fix awaitAnalysis returned
        // that Instant verbatim and committed the tag value as if it were detector-grade. The typed
        // P4 guard now refuses non-definitive Instants (bpm != null && waveformOverview == null) and
        // escalates to a real detection through the single resolver lane.
        val fx = Fixture(
            maxStalledPolls = Int.MAX_VALUE,
            totalFrames = 48_000 * 4,
            tagExtractor = PlausibleTagExtractor(bpm = 127f, key = "9A"),
            detectionPort = object : DetectionPort {
                override fun detectBpm(samples: FloatArray, sampleRate: Int, minBpm: Double, maxBpm: Double): Float = 126.3021f
                override fun detectKey(samples: FloatArray, sampleRate: Int): String? = "9A"
                override fun computeBeatGrid(bpm: Float, sampleRate: Int, startFrame: Long): BeatGrid =
                    BeatGrid(startFrame = startFrame, intervalFrames = 1000L)
                override fun computeWaveformOverview(samples: FloatArray, sampleRate: Int): FloatArray =
                    floatArrayOf(0.25f, 0.5f, 1f, 0.5f)
            },
        )
        val tagOnlyId = fx.insertTrack("file:///a.wav") // NO sidecar row — the plausible tag is the only source
        fx.analyze(999L, bpm = 128f, key = "8A") // playing reference, detector-complete

        val events = mutableListOf<MixCycleEvent>()
        val outcome = withTimeout(60_000) {
            fx.engine.runCycle(
                sessionId = "s1",
                activeFilter = LibraryFilter(),
                playingDeckId = DeckId.DECK_1,
                freedDeckId = DeckId.DECK_2,
                playingTrackId = 999L,
                playingBpm = 128f,
                onEvent = events::add,
            )
        }

        val committed = assertIs<MixCycleOutcome.Committed>(outcome)
        assertEquals(tagOnlyId, committed.plan.chosenTrackId)
        assertEquals(
            126.3021f,
            committed.plan.chosenBpm,
            "the detector's value lands, never the tag's integer-rounded 127",
        )
        assertTrue(
            events.any { it is MixCycleEvent.Loading && it.message == Command.ANALYZING_MESSAGE },
            "the tag fast path must surface loading while re-detection runs",
        )
        assertEquals(DeckTransportState.PLAYING, fx.deck2.transportState)
    }

    @Test
    fun `happy commit loads and plays the best candidate on the freed deck and records its plan`() = runBlocking {
        val fx = Fixture()
        val committedId = fx.insertTrack("file:///a.wav")
        fx.analyze(committedId, bpm = 127f, key = "8A")
        fx.analyze(999L, bpm = 128f, key = "8A") // the "playing" reference track

        val events = mutableListOf<MixCycleEvent>()
        val outcome = withTimeout(20_000) {
            fx.engine.runCycle(
                sessionId = "s1",
                activeFilter = LibraryFilter(),
                playingDeckId = DeckId.DECK_1,
                freedDeckId = DeckId.DECK_2,
                playingTrackId = 999L,
                playingBpm = 128f,
                onEvent = events::add,
            )
        }

        val committed = assertIs<MixCycleOutcome.Committed>(outcome)
        assertEquals(DeckId.DECK_2, committed.deckId)
        assertEquals(committedId, committed.track.id)
        assertEquals(MatchType.HARMONIC, committed.plan.matchType)
        assertEquals(committedId, committed.plan.chosenTrackId)
        assertFalse(committed.plan.exhausted)
        assertTrue(committed.plan.candidatePool.single().let { it.trackId == committedId && !it.attemptFailed })
        assertEquals(DeckTransportState.PLAYING, fx.deck2.transportState)
        assertEquals(
            listOf(
                "clearDecodedTrackSource(DECK_2)",
                "useDecodedTrackSource(DECK_2)",
                "setDecodedSourcePaused(DECK_2, false)",
            ),
            fx.audioEnginePort.recordedCalls(),
        )
        assertTrue(fx.noRepeatPoolRepository.excludedTrackIds("s1").contains(committedId), "the committed track must be marked played")
        val poolState = fx.poolStateRepository.get("s1")
        assertTrue(poolState != null && !poolState.exhausted)
        assertEquals(1L, poolState.totalPoolSize)
        assertTrue(events.isEmpty(), "a fully-analyzed commit must never surface a loading event")
    }

    /**
     * Story 3.4 (Task 6): `autoplay = false` arms the candidate instead of sounding it — the
     * commit sequence stops after clear → load → use, and the caller owns deferred playback
     * start. Everything ELSE about the commit is unchanged: the plan is recorded, the no-repeat
     * pool marks the track played, the outcome is [MixCycleOutcome.Committed].
     */
    @Test
    fun `autoplay-false holds the committed candidate stopped for the caller-owned deferred start`() = runBlocking {
        val fx = Fixture()
        val committedId = fx.insertTrack("file:///a.wav")
        fx.analyze(committedId, bpm = 127f, key = "8A")
        fx.analyze(999L, bpm = 128f, key = "8A")

        val outcome = withTimeout(20_000) {
            fx.engine.runCycle(
                sessionId = "s1",
                activeFilter = LibraryFilter(),
                playingDeckId = DeckId.DECK_1,
                freedDeckId = DeckId.DECK_2,
                playingTrackId = 999L,
                playingBpm = 128f,
                autoplay = false,
                onEvent = {},
            )
        }

        val committed = assertIs<MixCycleOutcome.Committed>(outcome)
        assertEquals(committedId, committed.plan.chosenTrackId)
        assertEquals(
            DeckTransportState.HELD,
            fx.deck2.transportState,
            "autoplay=false must hold the candidate HELD (Story 3.12) - the caller owns deferred playback start",
        )
        assertEquals(
            listOf(
                "clearDecodedTrackSource(DECK_2)",
                // teardown-fix 2026-09-09 + engagement ordering (sprint-change 2026-09-09): PAUSE
                // before ENGAGE — the writer must never see an engaged-but-empty just-cleared ring
                // in the window between useDecodedTrackSource and the pause landing (the per-commit
                // 2-underrun burst the [d1Ur/d2Ur] attribution surfaced).
                "setDecodedSourcePaused(DECK_2, true)",
                "useDecodedTrackSource(DECK_2)",
            ),
            fx.audioEnginePort.recordedCalls(),
            "autoplay=false holds the candidate engine-paused — no unpause/play calls may fire",
        )
        // deck-hold pre-decode (sprint-change 2026-09-09): the held candidate must also be primed,
        // i.e. its decode-ahead thread running so the ring fills during the hold — startHeldDeck's
        // play() then lands on a full ring instead of underrunning on a dry one.
        assertNotNull(fx.deck2.ioThread, "a held (deferred-start) candidate must be primed so its decode ring fills during the hold")
        assertTrue(
            fx.noRepeatPoolRepository.excludedTrackIds("s1").contains(committedId),
            "an armed candidate is still a real commit — no-repeat must be marked",
        )
    }

    @Test
    fun `a load failure falls through to the next ranked candidate and records attempted-but-failed`() = runBlocking {
        val fx = Fixture(openThrowsForUris = setOf("file:///a.wav"))
        val failingId = fx.insertTrack("file:///a.wav")
        val goodId = fx.insertTrack("file:///b.wav")
        fx.analyze(failingId, bpm = 127f, key = "8A") // harmonic -> ranked first
        fx.analyze(goodId, bpm = 130f, key = "3B") // in-range non-harmonic -> ranked second
        fx.analyze(999L, bpm = 128f, key = "8A")

        val outcome = withTimeout(20_000) {
            fx.engine.runCycle(
                sessionId = "s1",
                activeFilter = LibraryFilter(),
                playingDeckId = DeckId.DECK_1,
                freedDeckId = DeckId.DECK_2,
                playingTrackId = 999L,
                playingBpm = 128f,
                onEvent = {},
            )
        }

        val committed = assertIs<MixCycleOutcome.Committed>(outcome)
        assertEquals(goodId, committed.plan.chosenTrackId, "the failed candidate must be skipped, not committed")
        assertEquals(MatchType.BPM_ONLY, committed.plan.matchType)
        val failedRecord = committed.plan.candidatePool.single { it.trackId == failingId }
        val goodRecord = committed.plan.candidatePool.single { it.trackId == goodId }
        assertTrue(failedRecord.attemptFailed, "the failed load must be recorded as attempted-but-failed")
        assertFalse(goodRecord.attemptFailed)
        assertFalse(committed.plan.exhausted)
        assertEquals(DeckTransportState.PLAYING, fx.deck2.transportState)
    }

    @Test
    fun `an unanalyzed best candidate surfaces loading, waits bounded, and commits once detection lands`() = runBlocking {
        // This test's fake master clock NEVER advances (advancePerCall = 0), so the stalled-poll
        // liveness guard would expire the wait before IO-backed detection lands — disable it
        // here; its own dedicated test exercises the guard below. The fake stream is SHORT so the
        // paced detectAndPersist pass lands in well under a second: since sprint-change 2026-09-09
        // engine-kicked detection shares the single module-level ANALYSIS_DISPATCHER lane, a full
        // 60s sampling window (~35-40s wall, the baseline the production bound is sized for)
        // would make the 60s withTimeout a live race in a shared worker JVM. The bounded-wait
        // semantics themselves are asserted by the dedicated timeout tests (analysisCommitWaitFrames
        // + the stalled-poll guard), not by how long a fake stream takes to drain.
        val fx = Fixture(maxStalledPolls = Int.MAX_VALUE, totalFrames = 48_000 * 4)
        val pendingId = fx.insertTrack("file:///a.wav") // no analysis saved - detection must run

        val events = mutableListOf<MixCycleEvent>()
        val outcome = withTimeout(60_000) {
            fx.engine.runCycle(
                sessionId = "s1",
                activeFilter = LibraryFilter(),
                playingDeckId = DeckId.DECK_1,
                freedDeckId = DeckId.DECK_2,
                playingTrackId = null,
                playingBpm = null,
                onEvent = events::add,
            )
        }

        val committed = assertIs<MixCycleOutcome.Committed>(outcome)
        assertEquals(pendingId, committed.plan.chosenTrackId)
        assertEquals(128f, committed.plan.chosenBpm, "the plan records what detection actually found")
        assertTrue(
            events.any { it is MixCycleEvent.Loading && it.deckId == DeckId.DECK_2 && it.message == Command.ANALYZING_MESSAGE },
            "a pending candidate must surface the loading state before committing",
        )
        assertEquals(DeckTransportState.PLAYING, fx.deck2.transportState)
    }

    @Test
    fun `detection that never lands skips the pending candidate within the bounded wait and exhausts the pool`() = runBlocking {
        val fx = Fixture(
            detectionPort = ThrowingDetectionPort(),
            analysisCommitWaitFrames = 4_800L,
            advancePerCall = 2_400L, // the fake master clock advances every read - deadline trips deterministically
        )
        val pendingId = fx.insertTrack("file:///a.wav")

        val events = mutableListOf<MixCycleEvent>()
        val outcome = withTimeout(20_000) {
            fx.engine.runCycle(
                sessionId = "s1",
                activeFilter = LibraryFilter(),
                playingDeckId = DeckId.DECK_1,
                freedDeckId = DeckId.DECK_2,
                playingTrackId = null,
                playingBpm = null,
                onEvent = events::add,
            )
        }

        assertIs<MixCycleOutcome.Exhausted>(outcome)
        assertTrue(events.any { it is MixCycleEvent.Loading }, "the pending candidate must have surfaced loading before being skipped")
        val plan = fx.mixPlanRepository.getLatestPlan("s1")
        assertTrue(plan != null && plan.exhausted, "the cycle must record its exhausted plan")
        assertEquals(-1L, plan.chosenTrackId, "no commit happened - the sentinel choice stands")
        assertEquals(MatchType.LEAST_BAD, plan.matchType)
        assertTrue(fx.poolStateRepository.get("s1")!!.exhausted, "pool state must carry the exhaustion flag")
        assertEquals(DeckTransportState.STOPPED, fx.deck2.transportState, "an unanalyzable candidate must never be loaded")
        assertTrue(!fx.noRepeatPoolRepository.excludedTrackIds("s1").contains(pendingId))
    }

    @Test
    fun `a timed-out pending candidate falls through to the next ranked analyzed candidate`() = runBlocking {
        // playingBpm is null so BOTH candidates land in the stage-4 tail in library order:
        // the pending track first, the analyzed one second. Detection never lands for the
        // pending head; the engine must skip it (never commit unanalyzed) and commit the
        // next ranked ANALYZED candidate instead of exhausting.
        val fx = Fixture(
            detectionPort = ThrowingDetectionPort(),
            advancePerCall = 2_400L, // fake master clock advances every read - deadline trips deterministically
        )
        val pendingId = fx.insertTrack("file:///a.wav", title = "A first") // no analysis - times out
        val analyzedId = fx.insertTrack("file:///b.wav", title = "B second")
        fx.analyze(analyzedId, bpm = 127f, key = "5A")

        val events = mutableListOf<MixCycleEvent>()
        val outcome = withTimeout(20_000) {
            fx.engine.runCycle(
                sessionId = "s1",
                activeFilter = LibraryFilter(),
                playingDeckId = DeckId.DECK_1,
                freedDeckId = DeckId.DECK_2,
                playingTrackId = null,
                playingBpm = null,
                onEvent = events::add,
            )
        }

        val committed = assertIs<MixCycleOutcome.Committed>(outcome)
        assertEquals(analyzedId, committed.plan.chosenTrackId, "the timed-out pending head must be skipped, not fatal")
        assertEquals(MatchType.BPM_ONLY, committed.plan.matchType)
        assertEquals("5A", committed.plan.chosenKey, "the plan records the committed candidate's own key")
        assertFalse(committed.plan.exhausted)
        val pendingRecord = committed.plan.candidatePool.single { it.trackId == pendingId }
        assertFalse(pendingRecord.attemptFailed, "analysis-skip is not an attempted load failure")
        assertTrue(events.any { it is MixCycleEvent.Loading }, "the pending head must have surfaced loading before being skipped")
        assertEquals(DeckTransportState.PLAYING, fx.deck2.transportState)
        assertTrue(fx.noRepeatPoolRepository.excludedTrackIds("s1").contains(analyzedId))
        assertTrue(
            committed.plan.planId.startsWith("s1-cycle-"),
            "planId must be session-scoped so distinct sessions cannot collide on the primary key",
        )
    }

    @Test
    fun `a frozen master frame clock expires the bounded wait via the stalled-poll escape`() = runBlocking {
        // The frame-clock deadline can only advance while output runs; with a frozen clock and
        // detection that never lands, only the stalled-poll liveness guard can end the wait -
        // without it this cycle would hang forever (withTimeout below fails it).
        val fx = Fixture(
            detectionPort = ThrowingDetectionPort(),
            advancePerCall = 0L, // clock frozen from the first read
            maxStalledPolls = 3,
        )
        fx.insertTrack("file:///a.wav")

        val outcome = withTimeout(10_000) {
            fx.engine.runCycle(
                sessionId = "s1",
                activeFilter = LibraryFilter(),
                playingDeckId = DeckId.DECK_1,
                freedDeckId = DeckId.DECK_2,
                playingTrackId = null,
                playingBpm = null,
                onEvent = {},
            )
        }

        assertIs<MixCycleOutcome.Exhausted>(outcome)
        assertEquals(DeckTransportState.STOPPED, fx.deck2.transportState)
    }

    @Test
    fun `a busy freed deck refuses the cycle without recording anything`() = runBlocking {
        val fx = Fixture()
        fx.insertTrack("file:///a.wav")
        fx.deck2.load(engineSource("x"))
        fx.deck2.play()

        val outcome = withTimeout(20_000) {
            fx.engine.runCycle(
                sessionId = "s1",
                activeFilter = LibraryFilter(),
                playingDeckId = DeckId.DECK_1,
                freedDeckId = DeckId.DECK_2,
                playingTrackId = null,
                playingBpm = null,
                onEvent = {},
            )
        }

        assertIs<MixCycleOutcome.Refused>(outcome)
        assertNull(fx.mixPlanRepository.getLatestPlan("s1"), "a refused cycle records nothing as a commit")
        assertNull(fx.poolStateRepository.get("s1"), "a refused cycle leaves pool state untouched")
        assertEquals(DeckTransportState.PLAYING, fx.deck2.transportState, "refusal must not disturb the busy deck")
    }

    @Test
    fun `an empty pool records the exhausted plan with the sentinel choice`() = runBlocking {
        val fx = Fixture() // no tracks inserted

        val events = mutableListOf<MixCycleEvent>()
        val outcome = withTimeout(20_000) {
            fx.engine.runCycle(
                sessionId = "s1",
                activeFilter = LibraryFilter(),
                playingDeckId = DeckId.DECK_1,
                freedDeckId = DeckId.DECK_2,
                playingTrackId = null,
                playingBpm = null,
                onEvent = events::add,
            )
        }

        assertIs<MixCycleOutcome.Exhausted>(outcome)
        assertTrue(events.isEmpty())
        val plan = fx.mixPlanRepository.getLatestPlan("s1")
        assertTrue(plan != null && plan.exhausted)
        assertEquals(-1L, plan.chosenTrackId)
        val poolState = fx.poolStateRepository.get("s1")
        assertTrue(poolState != null && poolState.exhausted)
        assertEquals(0L, poolState.totalPoolSize)
    }

    // ── Story 3.6: force-track override (FR-3.6, AD-6) ─────────────────────────────

    @Test
    fun `forceTrackId bypasses picker and commits the named track with OVERRIDE match type`() = runBlocking {
        val fx = Fixture()
        val forcedId = fx.insertTrack("file:///forced.wav")
        fx.analyze(forcedId, bpm = 140f, key = "5A")

        val outcome = withTimeout(20_000) {
            fx.engine.runCycle(
                sessionId = "s1",
                activeFilter = LibraryFilter(),
                playingDeckId = DeckId.DECK_1,
                freedDeckId = DeckId.DECK_2,
                playingTrackId = null,
                playingBpm = null,
                onEvent = {},
                forceTrackId = forcedId,
            )
        }

        val committed = assertIs<MixCycleOutcome.Committed>(outcome)
        assertEquals(forcedId, committed.plan.chosenTrackId)
        assertEquals(MatchType.OVERRIDE, committed.plan.matchType)
        assertTrue(fx.noRepeatPoolRepository.excludedTrackIds("s1").contains(forcedId))
        assertEquals(DeckTransportState.PLAYING, fx.deck2.transportState)
    }

    @Test
    fun `forceTrackId with a nonexistent track returns Refused`() = runBlocking {
        val fx = Fixture()
        val outcome = withTimeout(20_000) {
            fx.engine.runCycle(
                sessionId = "s1",
                activeFilter = LibraryFilter(),
                playingDeckId = DeckId.DECK_1,
                freedDeckId = DeckId.DECK_2,
                playingTrackId = null,
                playingBpm = null,
                onEvent = {},
                forceTrackId = 999_999L,
            )
        }
        assertIs<MixCycleOutcome.Refused>(outcome)
        assertEquals(DeckTransportState.STOPPED, fx.deck2.transportState)
    }

    @Test
    fun `forceTrackId with an undecodable track returns Refused`() = runBlocking {
        val fx = Fixture(openThrowsForUris = setOf("file:///bad.wav"))
        val forcedId = fx.insertTrack("file:///bad.wav")

        val outcome = withTimeout(20_000) {
            fx.engine.runCycle(
                sessionId = "s1",
                activeFilter = LibraryFilter(),
                playingDeckId = DeckId.DECK_1,
                freedDeckId = DeckId.DECK_2,
                playingTrackId = null,
                playingBpm = null,
                onEvent = {},
                forceTrackId = forcedId,
            )
        }
        assertIs<MixCycleOutcome.Refused>(outcome)
        assertEquals(DeckTransportState.STOPPED, fx.deck2.transportState)
    }

    @Test
    fun `forceTrackId records the plan as exhausted=false with the override in the candidate pool`() = runBlocking {
        val fx = Fixture()
        val forcedId = fx.insertTrack("file:///forced.wav")
        fx.analyze(forcedId, bpm = 130f, key = "1A")

        withTimeout(20_000) {
            fx.engine.runCycle(
                sessionId = "s1",
                activeFilter = LibraryFilter(),
                playingDeckId = DeckId.DECK_1,
                freedDeckId = DeckId.DECK_2,
                playingTrackId = null,
                playingBpm = null,
                onEvent = {},
                forceTrackId = forcedId,
            )
        }

        val plan = fx.mixPlanRepository.getLatestPlan("s1")!!
        assertFalse(plan.exhausted)
        assertEquals(forcedId, plan.chosenTrackId)
        assertEquals(MatchType.OVERRIDE, plan.matchType)
        assertTrue(plan.candidatePool.isEmpty(), "force-track path bypasses the picker — no candidate pool is recorded")
    }

    @Test
    fun `manualOverrideOutcome records an OVERRIDE plan, marks both tracks played, and returns Committed for the loaded deck`() {
        // load-stopped (spec: track-tap-loads-stopped, 2026-10-15): the manual twin of the
        // force-track override block. The deck is ALREADY loaded by the controller, so this only
        // records the decision (never clears/loads/primes).
        val fx = Fixture()
        val loadedId = fx.insertTrack("file:///manual.wav", title = "Manual")
        fx.analyze(loadedId, bpm = 128f, key = "8A")
        val playingId = fx.insertTrack("file:///p.wav")

        val outcome = assertNotNull(
            fx.engine.manualOverrideOutcome(
                sessionId = "s1",
                deckId = DeckId.DECK_2,
                trackId = loadedId,
                playingTrackId = playingId,
                playingBpm = 128f,
            ),
        )

        assertEquals(DeckId.DECK_2, outcome.deckId)
        assertEquals(loadedId, outcome.plan.chosenTrackId)
        assertEquals(MatchType.OVERRIDE, outcome.plan.matchType)
        assertTrue(outcome.plan.candidatePool.isEmpty(), "manual override bypasses the picker — no candidate pool")

        val latest = fx.mixPlanRepository.getLatestPlan("s1")!!
        assertEquals(loadedId, latest.chosenTrackId)
        assertEquals(MatchType.OVERRIDE, latest.matchType)

        // AD-6/AD-7: both the manual pick and the outgoing playing track are marked played so the
        // next cycle cannot immediately re-pick either.
        assertTrue(fx.noRepeatPoolRepository.isExcluded(loadedId, "s1"), "the manual pick must enter the no-repeat pool")
        assertTrue(fx.noRepeatPoolRepository.isExcluded(playingId, "s1"), "the outgoing track must enter the no-repeat pool")
    }

    @Test
    fun `manualOverrideOutcome returns null when the track cannot be resolved`() {
        // The controller falls back to starting the loaded deck immediately when this returns null
        // (the user's selection is never silently dropped).
        val fx = Fixture()
        assertNull(
            fx.engine.manualOverrideOutcome(
                sessionId = "s1",
                deckId = DeckId.DECK_2,
                trackId = 999_999L, // no library row
                playingTrackId = null,
                playingBpm = null,
            ),
        )
    }
}
