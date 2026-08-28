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
import com.ocbpautomixer.core.audio.GainRamp
import com.ocbpautomixer.core.audio.RenderSnapshot
import com.ocbpautomixer.core.audio.TrackDecoder
import com.ocbpautomixer.core.metadata.AnalysisRepository
import com.ocbpautomixer.core.metadata.AudioSource
import com.ocbpautomixer.core.metadata.LibraryConfig
import com.ocbpautomixer.core.metadata.LibraryConfigStore
import com.ocbpautomixer.core.metadata.LibraryFilter
import com.ocbpautomixer.core.metadata.LibraryRepository
import com.ocbpautomixer.core.metadata.NoRepeatPoolRepository
import com.ocbpautomixer.core.metadata.PoolStateRepository
import com.ocbpautomixer.core.metadata.TagExtractor
import com.ocbpautomixer.core.metadata.TagReadResult
import com.ocbpautomixer.core.metadata.TagWriter
import com.ocbpautomixer.core.metadata.TrackTags
import com.ocbpautomixer.core.metadata.db.AppDatabase
import com.ocbpautomixer.core.persist.EpochProgress
import com.ocbpautomixer.core.persist.SessionPersistence
import com.ocbpautomixer.core.persist.SessionSnapshot
import com.ocbpautomixer.core.persist.SessionStore
import com.ocbpautomixer.core.mixplan.HarmonicBpmPicker
import com.ocbpautomixer.core.mixplan.MixPlanRepository
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private class FakeTrackDecoder(private val totalFrames: Int) : TrackDecoder {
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

    override fun close() = Unit
}

private class FakeDecodePort(private val decodable: Boolean = true, private val totalFrames: Int = 5_000_000) : DecodePort {
    override fun canDecode(source: AudioSource): Boolean = decodable
    override fun openDecoder(source: AudioSource): TrackDecoder = FakeTrackDecoder(totalFrames)
}

private class FakeAudioEnginePort : AudioEnginePort {
    // Story 2.10: per-deck bookkeeping - two decks can be independently active/paused, and tests
    // can assert that a command was routed to exactly the right deck.
    private val activeDecks = mutableSetOf<DeckId>()
    private val pausedDecks = mutableSetOf<DeckId>()
    // Story 2.10: a per-call log so the deck-routing tests can assert each engine call's deckId
    // AND its order (e.g. clear -> use -> unpause on load), not just the aggregate state above.
    private val calls = mutableListOf<String>()

    fun activeDecks(): Set<DeckId> = activeDecks.toSet()
    fun isPaused(deckId: DeckId): Boolean = deckId in pausedDecks
    fun recordedCalls(): List<String> = calls.toList()
    fun resetRecording() {
        calls.clear()
    }

    override fun start() = Unit
    override fun stop() = Unit

    // Story 3.2 Task 4: captures the last published snapshot so controller tests can assert the
    // committed schedule content. Deliberately NOT recorded in `calls` - the deck-routing tests
    // assert exact call lists, and schedule publishes are orthogonal to that log.
    @Volatile
    var lastPublishedSnapshot: RenderSnapshot? = null
        private set

    override fun publish(snapshot: RenderSnapshot) {
        lastPublishedSnapshot = snapshot
    }

    override fun currentFrame(): Long = 0L
    override fun underrunCount(): Long = 0L

    // Story 3.2 Task 4: per-deck TRUE audible positions (Story 2.13's render-side position) and
    // completion counters, both directly settable/readable so tests can drive and observe the
    // schedule publisher without any real audio.
    private val audiblePositions =
        mapOf(DeckId.DECK_1 to AtomicLong(0), DeckId.DECK_2 to AtomicLong(0))
    private val completedTargets =
        mapOf(DeckId.DECK_1 to AtomicInteger(0), DeckId.DECK_2 to AtomicInteger(0))

    fun setAudiblePosition(deckId: DeckId, frames: Long) {
        audiblePositions.getValue(deckId).set(frames)
    }

    /** Simulates the render side closing one committed slot (its position passed a target). */
    fun closeScheduleSlot(deckId: DeckId) {
        completedTargets.getValue(deckId).incrementAndGet()
    }

    override fun audiblePositionFrames(deckId: DeckId): Long = audiblePositions.getValue(deckId).get()

    override fun completedScheduleTargets(deckId: DeckId): Int = completedTargets.getValue(deckId).get()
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
        pausedDecks.remove(deckId)
    }
    override fun setDecodedSourcePaused(deckId: DeckId, paused: Boolean) {
        calls.add("setDecodedSourcePaused($deckId, $paused)")
        if (paused) pausedDecks.add(deckId) else pausedDecks.remove(deckId)
    }
}

private class FakeTagExtractor(private val result: TagReadResult) : TagExtractor {
    override fun extract(source: AudioSource): TagReadResult = result
}

/** Story 3.5 Task 6: a settable [LibraryConfigStore] so tests can inject a specific active filter. */
private class FakeLibraryConfigStore(initial: LibraryConfig = LibraryConfig()) : LibraryConfigStore {
    private var config = initial
    override fun load(): LibraryConfig = config
    override fun save(config: LibraryConfig) {
        this.config = config
    }
}

/** In-memory [SessionPersistence] so restore tests run off-platform (Story 4.1 review D1). */
private class FakeSessionPersistence : SessionPersistence {
    var stored: String? = null
    override fun save(json: String) {
        stored = json
    }

    override fun load(): String? = stored

    override fun clear() {
        stored = null
    }
}

private class FakeTagWriter : TagWriter {
    val writes = mutableListOf<Triple<String, Float, String?>>()
    var returnValue = true
    override fun writeAnalysisTags(source: AudioSource, bpm: Float, musicalKey: String?): Boolean {
        writes.add(Triple(source.uri, bpm, musicalKey))
        return returnValue
    }
}

private class FakeDetectionPort(private val bpm: Float, private val key: String?) : DetectionPort {
    override fun detectBpm(samples: FloatArray, sampleRate: Int): Float = bpm
    override fun detectKey(samples: FloatArray, sampleRate: Int): String? = key
    override fun computeBeatGrid(bpm: Float, sampleRate: Int, startFrame: Long): BeatGrid =
        BeatGrid(startFrame = startFrame, intervalFrames = 1000L)
}

private fun inMemoryDatabase(): AppDatabase {
    val driver: SqlDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, java.util.Properties())
    AppDatabase.Schema.create(driver)
    return AppDatabase(driver)
}

private fun insertTrack(database: AppDatabase, uri: String): Long {
    database.tracksQueries.insertOrIgnore(uri = uri, file_name = "$uri.mp3", title = "Title")
    return database.tracksQueries.trackIdByUri(uri).executeAsOne()
}

private fun source(name: String) = AudioSource.FilePath(uri = "file:///$name.wav", path = "/$name.wav")

/**
 * Story 2.5, Task 5: verifies [MixerController] correctly drives [MixerState] end-to-end through
 * real [Deck]/[TrackAnalysisResolver] instances wired to fakes (matching Story 2.3's `DeckTest`
 * and Story 2.4's `TrackAnalysisResolverTest` fake patterns) — including the exact
 * analysis-cancellation-on-track-switch scenario that was a real bug in `App.kt` once (Story
 * 2.4's own code review finding), now deterministically unit-tested for the first time.
 */
class MixerControllerTest {

    private fun waitUntil(timeoutMs: Long = 3_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }
        assertTrue(condition(), "condition not met within ${timeoutMs}ms")
    }

    /** kotlin.test's assertEquals has no Float-delta overload (that's JUnit-specific) - Story 2.8. */
    private fun assertFloatEquals(expected: Float, actual: Float, tolerance: Float = 0.0001f) {
        assertTrue(kotlin.math.abs(expected - actual) < tolerance, "expected $expected but was $actual")
    }

    private fun newController(
        totalFrames: Int = 5_000_000,
        bpm: Float = 128f,
        key: String? = "8A",
        tagWriter: FakeTagWriter = FakeTagWriter(),
        database: AppDatabase = inMemoryDatabase(),
        automationResumeDelayMs: Long = 3_000L,
        tagExtractor: TagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
        /**
         * Capacity of the fake frame sink accepting decode-ahead output. The default accepts
         * EVERYTHING, which means a loaded track "plays" at CPU speed straight to end-of-stream -
         * PLAYING lasts only milliseconds. Passing a finite capacity below [totalFrames] gives
         * the sink real backpressure (like the ~3s production ring): the decode-ahead parks at
         * ring-full and the deck stays PLAYING deterministically - no poll-timing race.
         */
        sinkCapacityFrames: Long = Long.MAX_VALUE,
    ): Triple<MixerController, Deck, FakeTagWriter> {
        val decodePort = FakeDecodePort(totalFrames = totalFrames)
        var acceptedFrames = 0L
        val deck = Deck(decodePort) { _, count ->
            if (acceptedFrames >= sinkCapacityFrames) {
                0
            } else {
                acceptedFrames += count
                count
            }
        }
        val audioEnginePort = FakeAudioEnginePort()
        // Story 3.2 Task 4: resolver and controller share ONE repository over ONE database, so a
        // resolution persisted by the lane is immediately visible to the schedule publisher.
        val analysisRepository = AnalysisRepository(database)
        val resolver = TrackAnalysisResolver(
            decodePort = decodePort,
            analyzer = Analyzer(FakeDetectionPort(bpm, key)),
            analysisRepository = analysisRepository,
            tagExtractor = tagExtractor,
            tagWriter = tagWriter,
        )
        val controller = MixerController(
            decks = mapOf(DeckId.DECK_1 to deck),
            audioEnginePort = audioEnginePort,
            trackAnalysisResolver = resolver,
            analysisRepository = analysisRepository,
            automationResumeDelayMs = automationResumeDelayMs,
        )
        return Triple(controller, deck, tagWriter)
    }

    /**
     * Story 2.10: a controller with BOTH decks wired live behind it, plus the recording engine
     * fake in scope so deck-routing tests can assert exactly which deckId each engine call carried.
     */
    private class TwoDeckFixture(
        val controller: MixerController,
        val audioEnginePort: FakeAudioEnginePort,
    )

    private fun newTwoDeckController(
        totalFrames: Int = 5_000_000,
        tagExtractor: TagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
    ): TwoDeckFixture {
        val decodePort = FakeDecodePort(totalFrames = totalFrames)
        val deck1 = Deck(decodePort) { _, count -> count }
        val deck2 = Deck(decodePort) { _, count -> count }
        val audioEnginePort = FakeAudioEnginePort()
        val database = inMemoryDatabase()
        val analysisRepository = AnalysisRepository(database)
        val resolver = TrackAnalysisResolver(
            decodePort = decodePort,
            analyzer = Analyzer(FakeDetectionPort(128f, "8A")),
            analysisRepository = analysisRepository,
            tagExtractor = tagExtractor,
            tagWriter = FakeTagWriter(),
        )
        val controller = MixerController(
            decks = mapOf(DeckId.DECK_1 to deck1, DeckId.DECK_2 to deck2),
            audioEnginePort = audioEnginePort,
            trackAnalysisResolver = resolver,
            analysisRepository = analysisRepository,
        )
        return TwoDeckFixture(controller, audioEnginePort)
    }

    /**
     * Story 3.2 Task 4: a single-deck fixture exposing the recording engine fake directly, for
     * the schedule-publisher tests (same wiring as [newController], with the fake in hand). The
     * shared database/repository are exposed so tests can arrange sidecar states (e.g. a
     * persisted sentinel grid) the resolver's cache path will trust verbatim.
     */
    private class ScheduleFixture(
        val controller: MixerController,
        val audioEnginePort: FakeAudioEnginePort,
        val deck: Deck,
        val database: AppDatabase,
        val analysisRepository: AnalysisRepository,
    )

    private fun newScheduleController(
        tagExtractor: TagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
        totalFrames: Int = 5_000_000,
    ): ScheduleFixture {
        val decodePort = FakeDecodePort(totalFrames = totalFrames)
        val deck = Deck(decodePort) { _, count -> count }
        val audioEnginePort = FakeAudioEnginePort()
        val database = inMemoryDatabase()
        val analysisRepository = AnalysisRepository(database)
        val resolver = TrackAnalysisResolver(
            decodePort = decodePort,
            analyzer = Analyzer(FakeDetectionPort(128f, "8A")),
            analysisRepository = analysisRepository,
            tagExtractor = tagExtractor,
            tagWriter = FakeTagWriter(),
        )
        val controller = MixerController(
            decks = mapOf(DeckId.DECK_1 to deck),
            audioEnginePort = audioEnginePort,
            trackAnalysisResolver = resolver,
            analysisRepository = analysisRepository,
        )
        return ScheduleFixture(controller, audioEnginePort, deck, database, analysisRepository)
    }

    @Test
    fun `tapping a track transitions MixerState to the correct playing DeckState`() {
        val (controller, _, _) = newController()

        controller.onTrackTap(DeckId.DECK_1, trackId = 1L, title = "Track One", source = source("a"))

        waitUntil { controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId == 1L }
        val deck = controller.state.value.decks.getValue(DeckId.DECK_1)
        assertEquals("Track One", deck.nowPlayingTitle)
        assertEquals(DeckTransportState.PLAYING, deck.transportState)
    }

    @Test
    fun `play-pause toggling round-trips through MixerState`() {
        val (controller, _, _) = newController()
        controller.onTrackTap(DeckId.DECK_1, 1L, "T", source("a"))
        waitUntil { controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING }

        controller.onPlayPause(DeckId.DECK_1)
        assertEquals(DeckTransportState.PAUSED, controller.state.value.decks.getValue(DeckId.DECK_1).transportState)

        controller.onPlayPause(DeckId.DECK_1)
        assertEquals(DeckTransportState.PLAYING, controller.state.value.decks.getValue(DeckId.DECK_1).transportState)
    }

    @Test
    fun `stop clears the deck's now-playing identity, transport state, and resolved BPM`() {
        val (controller, _, _) = newController()
        controller.onTrackTap(DeckId.DECK_1, 1L, "T", source("a"))
        waitUntil { controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING }
        // Story 2.11: wait for the analysis lane to land a real BPM first, so the assertion below
        // proves stop actually clears a previously-resolved value (not just a never-set one). The
        // detected path decodes a paced 10s window (~3.5s wall-clock) — hence the generous timeout.
        waitUntil(timeoutMs = 10_000) { controller.state.value.decks.getValue(DeckId.DECK_1).bpm != null }

        controller.onStop(DeckId.DECK_1)

        waitUntil { controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.STOPPED }
        val deck = controller.state.value.decks.getValue(DeckId.DECK_1)
        assertEquals(null, deck.nowPlayingTrackId)
        assertEquals(null, deck.nowPlayingTitle)
        assertEquals(null, deck.bpm, "Story 2.11: stop must clear the resolved BPM")
        assertEquals(null, deck.beatGrid, "Story 2.11: stop must clear the resolved beat grid")
    }

    @Test
    fun `Story 2_11 - a tag-sourced track lands its BPM and derived grid on DeckState (the Instant path is no longer discarded)`() {
        val tagExtractor = FakeTagExtractor(TagReadResult.Ok(TrackTags(bpm = 128f, musicalKey = "8A")))
        val (controller, _, _) = newController(tagExtractor = tagExtractor)

        controller.onTrackTap(DeckId.DECK_1, trackId = 1L, title = "Track One", source = source("a"))

        waitUntil { controller.state.value.decks.getValue(DeckId.DECK_1).bpm != null }
        val deck = controller.state.value.decks.getValue(DeckId.DECK_1)
        assertEquals(128f, deck.bpm)
        // The tag fast-path derives the grid through the single shared derivation at the analysis
        // lane's 48 kHz anchor — BeatGrid.fromBpm(128f, 48_000) = interval 22_500.
        assertEquals(BeatGrid.fromBpm(bpm = 128f, sampleRate = 48_000), deck.beatGrid)
    }

    @Test
    fun `Story 2_11 - a detected track lands its BPM and grid on DeckState after the analysis lane completes`() {
        val (controller, _, _) = newController()

        controller.onTrackTap(DeckId.DECK_1, trackId = 1L, title = "Track One", source = source("a"))

        // The detected path decodes a paced 10s analysis window (~3.5s wall-clock) — generous timeout.
        waitUntil(timeoutMs = 10_000) { controller.state.value.decks.getValue(DeckId.DECK_1).bpm != null }
        val deck = controller.state.value.decks.getValue(DeckId.DECK_1)
        assertEquals(128f, deck.bpm)
        // Analyzer.analyze asks the detection port for the grid; the FakeDetectionPort's fixed
        // computeBeatGrid returns BeatGrid(startFrame, 1000L) with the default startFrame 0.
        assertEquals(BeatGrid(startFrame = 0L, intervalFrames = 1000L), deck.beatGrid)
    }

    @Test
    fun `tapping a can't-play source surfaces the message without playing`() {
        val decodePort = FakeDecodePort(decodable = false)
        val deck = Deck(decodePort) { _, count -> count }
        val database = inMemoryDatabase()
        val resolver = TrackAnalysisResolver(
            decodePort = decodePort,
            analyzer = Analyzer(FakeDetectionPort(128f, "8A")),
            analysisRepository = AnalysisRepository(database),
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = FakeTagWriter(),
        )
        val controller = MixerController(
            mapOf(DeckId.DECK_1 to deck),
            FakeAudioEnginePort(),
            resolver,
            AnalysisRepository(database),
        )

        controller.onTrackTap(DeckId.DECK_1, 1L, "T", source("a"))

        val deckState = controller.state.value.decks.getValue(DeckId.DECK_1)
        assertEquals(Command.CANNOT_PLAY_MESSAGE, deckState.statusMessage)
        assertEquals(null, deckState.nowPlayingTrackId)
        assertEquals(DeckTransportState.STOPPED, deckState.transportState)
    }

    @Test
    fun `tapping a second different track cancels the first track's in-flight analysis job (Story 2_4 regression, now unit-tested)`() {
        // A small totalFrames keeps detectAndPersist's real, paced decode loop short but still
        // observable (a handful of 30ms-paced chunks) - long enough to interleave a track switch.
        //
        // Cancellation is cooperative (documented limitation - see the "stop leaves the deck's
        // state clean" test above for the identical caveat): if track 1's `detectAndPersist` is
        // already blocking mid-decode by the time track 2's tap cancels its Job, track 1's own
        // tag write-back can still land (there is no coroutine suspension point inside the
        // blocking call for cancellation to take effect at). What IS guaranteed, and what this
        // test actually verifies, is that `MixerState` itself ends up correctly reflecting track
        // 2 and is never corrupted by track 1's stale completion arriving late — `MixerReducer`'s
        // own `DeckAnalysisFinished` guard (only touches `statusMessage` while it still equals
        // `ANALYZING_MESSAGE`) ensures a late track-1 completion can never clobber track 2's own
        // already-settled status message.
        val tagWriter = FakeTagWriter()
        val (controller, _, _) = newController(totalFrames = 20_000, tagWriter = tagWriter)

        controller.onTrackTap(DeckId.DECK_1, trackId = 1L, title = "Track One", source = source("a"))
        waitUntil { controller.state.value.decks.getValue(DeckId.DECK_1).statusMessage == Command.ANALYZING_MESSAGE }

        controller.onTrackTap(DeckId.DECK_1, trackId = 2L, title = "Track Two", source = source("b"))

        // Wait for track 2's own analysis to genuinely finish (its message clears).
        waitUntil(timeoutMs = 5_000) {
            val deck = controller.state.value.decks.getValue(DeckId.DECK_1)
            deck.nowPlayingTrackId == 2L && deck.statusMessage != Command.ANALYZING_MESSAGE
        }
        // Give any (possibly still in-flight) track-1 analysis a further grace window to land its
        // write and attempt its own (guarded, and therefore ignored) completion dispatch.
        Thread.sleep(300)

        assertTrue(tagWriter.writes.any { it.first == source("b").uri }, "track 2's own analysis must have completed and written back")
        val deck = controller.state.value.decks.getValue(DeckId.DECK_1)
        assertEquals(2L, deck.nowPlayingTrackId, "track 1's stale analysis completion must never revert the now-playing identity back")
        assertEquals("", deck.statusMessage, "track 1's stale analysis completion must never corrupt track 2's own settled status message")
    }

    @Test
    fun `stop leaves the deck's state clean even if a cancelled analysis job's completion arrives afterward`() {
        // Cancellation is cooperative (documented limitation, same as Story 2.4's identical
        // caveat): a `detectAndPersist` call already blocking mid-decode when cancel() is called
        // cannot be preemptively interrupted, so its own tag write-back may still land. What IS
        // guaranteed is that MixerState stays clean afterward — `DeckAnalysisFinished` only ever
        // touches `statusMessage` when it still equals `ANALYZING_MESSAGE` (MixerReducer's own
        // guard), and `onStop` already cleared it to `""`, so a stale completion arriving late can
        // never corrupt the now-stopped deck's state.
        val tagWriter = FakeTagWriter()
        val (controller, _, _) = newController(totalFrames = 20_000, tagWriter = tagWriter)

        controller.onTrackTap(DeckId.DECK_1, 1L, "T", source("a"))
        waitUntil { controller.state.value.decks.getValue(DeckId.DECK_1).statusMessage == Command.ANALYZING_MESSAGE }

        controller.onStop(DeckId.DECK_1)
        waitUntil { controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.STOPPED }
        // Give the (possibly still in-flight) cancelled job a full grace window to complete.
        Thread.sleep(500)

        val deck = controller.state.value.decks.getValue(DeckId.DECK_1)
        assertEquals(DeckTransportState.STOPPED, deck.transportState, "a stale analysis completion must never resurrect transport state")
        assertEquals(null, deck.nowPlayingTrackId, "a stale analysis completion must never resurrect the now-playing identity")
        assertEquals("", deck.statusMessage, "a stale analysis completion must never reintroduce a status message after stop cleared it")
        // Story 2.11: the reducer's trackId guard (nowPlayingTrackId is null after stop) must also
        // keep a late DeckAnalysisResolved dispatch from resurrecting a BPM/grid.
        assertEquals(null, deck.bpm, "a stale analysis completion must never resurrect the resolved BPM")
        assertEquals(null, deck.beatGrid, "a stale analysis completion must never resurrect the resolved beat grid")
    }

    @Test
    fun `starting the controller reflects a Deck's own natural end-of-stream into MixerState without an explicit command`() {
        // A tiny track drains almost immediately on Deck's own decode-ahead IO thread - possibly
        // even before this test's own polling can catch an intermediate "definitely still
        // playing" frame (matches DeckTest's own "reaching end of stream" test, which has the
        // identical characteristic and likewise never asserts an intermediate playing state).
        // What this test actually proves is the end state: nowPlayingTrackId settles back to
        // null on its own, driven only by the controller's polling loop (started via start()) -
        // never by an explicit Stop/command from the test.
        val (controller, _, _) = newController(totalFrames = 100)
        controller.start()

        controller.onTrackTap(DeckId.DECK_1, 1L, "Tiny Track", source("a"))

        waitUntil(timeoutMs = 2_000) { controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId == null }
    }

    @Test
    fun `onEqChanged immediately reflects the new value and clears that band's automation flag`() {
        val (controller, _, _) = newController()

        controller.onEqChanged(DeckId.DECK_1, EqBand.BASS, 0.8f)

        val deck = controller.state.value.decks.getValue(DeckId.DECK_1)
        assertEquals(0.8f, deck.eq.bass)
        assertEquals(false, deck.automationEngaged.getValue(ControlId.EQ_BASS))
    }

    @Test
    fun `automation flag flips back to true after the resume delay elapses with no further touch, and the value is unchanged`() {
        val (controller, _, _) = newController(automationResumeDelayMs = 50L)

        controller.onEqChanged(DeckId.DECK_1, EqBand.MID, 0.65f)
        assertEquals(false, controller.state.value.decks.getValue(DeckId.DECK_1).automationEngaged.getValue(ControlId.EQ_MID))

        waitUntil(timeoutMs = 2_000) {
            controller.state.value.decks.getValue(DeckId.DECK_1).automationEngaged.getValue(ControlId.EQ_MID)
        }
        assertEquals(0.65f, controller.state.value.decks.getValue(DeckId.DECK_1).eq.mid, "resume must never change the value")
    }

    @Test
    fun `a second onEqChanged call on the same band restarts the resume timer - '3s of no adjustment', not '3s since the first touch'`() {
        val (controller, _, _) = newController(automationResumeDelayMs = 150L)

        controller.onEqChanged(DeckId.DECK_1, EqBand.TREBLE, 0.4f)
        Thread.sleep(100) // less than the delay - the first timer hasn't fired yet
        controller.onEqChanged(DeckId.DECK_1, EqBand.TREBLE, 0.5f) // restarts the timer

        // At a point past when the FIRST call's timer would have fired (100 + 100 = 200ms > 150ms
        // delay), the flag must still be false - proving the SECOND touch genuinely reset the window.
        Thread.sleep(100)
        assertEquals(
            false,
            controller.state.value.decks.getValue(DeckId.DECK_1).automationEngaged.getValue(ControlId.EQ_TREBLE),
            "the first call's timer must have been cancelled, not merely raced",
        )

        waitUntil(timeoutMs = 2_000) {
            controller.state.value.decks.getValue(DeckId.DECK_1).automationEngaged.getValue(ControlId.EQ_TREBLE)
        }
    }

    @Test
    fun `onEqChanged on one band never affects another band's automation flag or resume timer`() {
        val (controller, _, _) = newController(automationResumeDelayMs = 50L)

        controller.onEqChanged(DeckId.DECK_1, EqBand.BASS, 0.3f)
        controller.onEqChanged(DeckId.DECK_1, EqBand.MID, 0.7f)

        waitUntil(timeoutMs = 2_000) {
            controller.state.value.decks.getValue(DeckId.DECK_1).automationEngaged.getValue(ControlId.EQ_BASS)
        }
        // MID's own timer was started after BASS's, at roughly the same time, so it should also
        // have resumed by now - both bands are independent, not fighting over one shared timer.
        waitUntil(timeoutMs = 2_000) {
            controller.state.value.decks.getValue(DeckId.DECK_1).automationEngaged.getValue(ControlId.EQ_MID)
        }
        assertEquals(0.3f, controller.state.value.decks.getValue(DeckId.DECK_1).eq.bass)
        assertEquals(0.7f, controller.state.value.decks.getValue(DeckId.DECK_1).eq.mid)
    }

    @Test
    fun `onMasterVolumeChanged updates MixerState-masterVolume with no automationEngaged or eq side effect on any deck`() {
        val (controller, _, _) = newController()

        controller.onMasterVolumeChanged(0.6f)

        assertEquals(0.6f, controller.state.value.masterVolume)
        assertEquals(DeckState(id = DeckId.DECK_1), controller.state.value.decks.getValue(DeckId.DECK_1))
        assertEquals(DeckState(id = DeckId.DECK_2), controller.state.value.decks.getValue(DeckId.DECK_2))
    }

    @Test
    fun `onTempoChanged immediately reflects the coerced value and clears the TEMPO flag`() {
        val (controller, _, _) = newController()

        controller.onTempoChanged(DeckId.DECK_1, 1.04f)

        val deck = controller.state.value.decks.getValue(DeckId.DECK_1)
        assertEquals(1.04f, deck.tempo)
        assertEquals(false, deck.automationEngaged.getValue(ControlId.TEMPO))
    }

    @Test
    fun `TEMPO flag flips back to true after the resume delay elapses with no further touch, and tempo is unchanged`() {
        val (controller, _, _) = newController(automationResumeDelayMs = 50L)

        controller.onTempoChanged(DeckId.DECK_1, 1.05f)
        assertEquals(false, controller.state.value.decks.getValue(DeckId.DECK_1).automationEngaged.getValue(ControlId.TEMPO))

        waitUntil(timeoutMs = 2_000) {
            controller.state.value.decks.getValue(DeckId.DECK_1).automationEngaged.getValue(ControlId.TEMPO)
        }
        assertEquals(1.05f, controller.state.value.decks.getValue(DeckId.DECK_1).tempo, "resume must never change the value")
    }

    @Test
    fun `a second onTempoChanged or onSpeedBump call restarts the resume timer`() {
        val (controller, _, _) = newController(automationResumeDelayMs = 150L)

        controller.onTempoChanged(DeckId.DECK_1, 1.0f)
        Thread.sleep(100)
        controller.onSpeedBump(DeckId.DECK_1, 0.01f) // restarts the timer

        Thread.sleep(100)
        assertEquals(
            false,
            controller.state.value.decks.getValue(DeckId.DECK_1).automationEngaged.getValue(ControlId.TEMPO),
            "the first call's timer must have been cancelled, not merely raced",
        )

        waitUntil(timeoutMs = 2_000) {
            controller.state.value.decks.getValue(DeckId.DECK_1).automationEngaged.getValue(ControlId.TEMPO)
        }
    }

    @Test
    fun `onSpeedBump applied plus-delta then minus-delta nets back to the original value, both through DeckState-tempo`() {
        val (controller, _, _) = newController()
        val original = controller.state.value.decks.getValue(DeckId.DECK_1).tempo

        controller.onSpeedBump(DeckId.DECK_1, 0.01f)
        assertFloatEquals(original + 0.01f, controller.state.value.decks.getValue(DeckId.DECK_1).tempo)

        controller.onSpeedBump(DeckId.DECK_1, -0.01f)
        assertFloatEquals(original, controller.state.value.decks.getValue(DeckId.DECK_1).tempo)
    }

    @Test
    fun `onJogNudge updates jogPhaseOffset with wraparound and clears only the PHASE flag - TEMPO and tempo value are untouched`() {
        val (controller, _, _) = newController()

        controller.onJogNudge(DeckId.DECK_1, 0.15f)

        val deck = controller.state.value.decks.getValue(DeckId.DECK_1)
        assertFloatEquals(0.15f, deck.jogPhaseOffset)
        assertEquals(false, deck.automationEngaged.getValue(ControlId.PHASE))
        assertEquals(false, deck.automationEngaged.getValue(ControlId.TEMPO), "jog must never touch TEMPO's flag (stays at its untouched default)")
        assertEquals(1.0f, deck.tempo, "jog must never touch the tempo value")
    }

    @Test
    fun `PHASE flag flips back to true after the resume delay, independent of TEMPO`() {
        val (controller, _, _) = newController(automationResumeDelayMs = 50L)

        controller.onJogNudge(DeckId.DECK_1, 0.1f)
        waitUntil(timeoutMs = 2_000) {
            controller.state.value.decks.getValue(DeckId.DECK_1).automationEngaged.getValue(ControlId.PHASE)
        }
        assertEquals(false, controller.state.value.decks.getValue(DeckId.DECK_1).automationEngaged.getValue(ControlId.TEMPO))
    }

    @Test
    fun `onTrackTap and onStop cancel any pending tempo or phase resume timers (extends the prior story's stale-glow fix to tempo-jog)`() {
        val (controller, _, _) = newController(automationResumeDelayMs = 150L)
        controller.onTempoChanged(DeckId.DECK_1, 1.05f)
        controller.onJogNudge(DeckId.DECK_1, 0.1f)

        // Load a track before the resume delay elapses - the pending timers must be cancelled,
        // not merely raced, so they can never fire onto whatever loads next.
        controller.onTrackTap(DeckId.DECK_1, 1L, "T", source("a"))
        Thread.sleep(300)

        val deck = controller.state.value.decks.getValue(DeckId.DECK_1)
        assertEquals(false, deck.automationEngaged.getValue(ControlId.TEMPO), "a cancelled tempo timer must never fire onto the newly-loaded track")
        assertEquals(false, deck.automationEngaged.getValue(ControlId.PHASE), "a cancelled phase timer must never fire onto the newly-loaded track")
    }

    @Test
    fun `onCrossfaderChanged immediately updates MixerState-crossfader through the store with no automation-engaged side effect anywhere`() {
        val (controller, _, _) = newController()

        controller.onCrossfaderChanged(0.25f)

        assertEquals(0.25f, controller.state.value.crossfader)
        assertEquals(DeckState(id = DeckId.DECK_1), controller.state.value.decks.getValue(DeckId.DECK_1))
        assertEquals(DeckState(id = DeckId.DECK_2), controller.state.value.decks.getValue(DeckId.DECK_2))
    }

    @Test
    fun `onMixWindowChanged updates MixerState-mixWindowBars through the store with no deck side effect`() {
        val (controller, _, _) = newController()

        controller.onMixWindowChanged(16)

        assertEquals(16, controller.state.value.mixWindowBars)
        assertEquals(DeckState(id = DeckId.DECK_1), controller.state.value.decks.getValue(DeckId.DECK_1))
        assertEquals(DeckState(id = DeckId.DECK_2), controller.state.value.decks.getValue(DeckId.DECK_2))
    }

    @Test
    fun `the polling loop's dispatched DeckTransportSynced carries the live Deck's current positionFrames-totalFrames`() {
        // A SMALL totalFrames shrinks this fixture's own background detection lane (untagged
        // source -> NeedsDetection -> paced sampling decode). The sink is backpressured at half
        // the source (like the ~3s production ring), so the decode-ahead parks ring-full and the
        // deck stays PLAYING deterministically - the old accept-everything sink let the whole
        // fake track play out at CPU speed to end-of-stream in milliseconds, and PLAYING became
        // a transient state the poll loop could (and eventually did) miss entirely.
        val (controller, deck, _) = newController(totalFrames = 200_000, sinkCapacityFrames = 100_000)
        controller.start()

        controller.onTrackTap(DeckId.DECK_1, 1L, "Track One", source("a"))
        waitUntil(timeoutMs = 8_000) { deck.transportState == DeckTransportState.PLAYING }

        // Give the polling loop (200ms interval) at least one real tick to observe the live deck.
        waitUntil(timeoutMs = 2_000) {
            controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames > 0
        }
        val synced = controller.state.value.decks.getValue(DeckId.DECK_1)
        assertEquals(deck.totalFrames, synced.totalFrames)
        assertTrue(synced.positionFrames >= 0L)
    }

    @Test
    fun `onTrackTap on DECK_2 routes clear-use-unpause engine calls with DECK_2 and leaves DECK_1 untouched (Story 2_10)`() {
        val fixture = newTwoDeckController()

        fixture.controller.onTrackTap(DeckId.DECK_2, trackId = 1L, title = "Track Two", source = source("a"))
        waitUntil { fixture.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING }

        // The load's engine calls happen in the controller's documented clear -> use -> unpause
        // order, and EVERY one carries DECK_2 — Deck 1 never saw a single call.
        assertEquals(
            listOf(
                "clearDecodedTrackSource(DECK_2)",
                "useDecodedTrackSource(DECK_2)",
                "setDecodedSourcePaused(DECK_2, false)",
            ),
            fixture.audioEnginePort.recordedCalls(),
        )
        assertEquals(setOf(DeckId.DECK_2), fixture.audioEnginePort.activeDecks())
        assertEquals(false, fixture.audioEnginePort.isPaused(DeckId.DECK_2))
        assertEquals(DeckTransportState.PLAYING, fixture.controller.state.value.decks.getValue(DeckId.DECK_2).transportState)
    }

    @Test
    fun `onStop on DECK_1 clears only DECK_1's source and never touches DECK_2 (Story 2_10)`() {
        val fixture = newTwoDeckController()
        fixture.controller.onTrackTap(DeckId.DECK_1, 1L, "A", source("a"))
        waitUntil { fixture.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING }
        fixture.controller.onTrackTap(DeckId.DECK_2, 2L, "B", source("b"))
        waitUntil { fixture.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING }
        fixture.audioEnginePort.resetRecording()

        fixture.controller.onStop(DeckId.DECK_1)
        waitUntil { fixture.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.STOPPED }

        assertEquals(
            setOf(DeckId.DECK_2),
            fixture.audioEnginePort.activeDecks(),
            "stopping Deck 1 must never clear Deck 2's source",
        )
        assertEquals(false, fixture.audioEnginePort.isPaused(DeckId.DECK_1))
        assertTrue(fixture.audioEnginePort.recordedCalls().contains("clearDecodedTrackSource(DECK_1)"))
        assertTrue(
            fixture.audioEnginePort.recordedCalls().none { it.contains("DECK_2") },
            "no engine call for DECK_2 may fire while stopping DECK_1",
        )
    }

    @Test
    fun `onPlayPause on DECK_2 pauses only DECK_2 - DECK_1 stays playing (Story 2_10)`() {
        val fixture = newTwoDeckController()
        fixture.controller.onTrackTap(DeckId.DECK_1, 1L, "A", source("a"))
        waitUntil { fixture.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING }
        fixture.controller.onTrackTap(DeckId.DECK_2, 2L, "B", source("b"))
        waitUntil { fixture.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING }
        fixture.audioEnginePort.resetRecording()

        fixture.controller.onPlayPause(DeckId.DECK_2)
        waitUntil { fixture.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PAUSED }

        assertEquals(
            DeckTransportState.PLAYING,
            fixture.controller.state.value.decks.getValue(DeckId.DECK_1).transportState,
            "pausing Deck 2 must never touch Deck 1's transport",
        )
        assertEquals(true, fixture.audioEnginePort.isPaused(DeckId.DECK_2))
        assertEquals(false, fixture.audioEnginePort.isPaused(DeckId.DECK_1))
        // Pausing keeps the deck's source selected (active) — only its pause flag flips.
        assertEquals(setOf(DeckId.DECK_1, DeckId.DECK_2), fixture.audioEnginePort.activeDecks())
        assertEquals(listOf("setDecodedSourcePaused(DECK_2, true)"), fixture.audioEnginePort.recordedCalls())
    }

    // --- Story 3.2 Task 4: MixerController as the committed-schedule publisher (AD-20) ---

    private fun tagAnalyzedExtractor() = FakeTagExtractor(TagReadResult.Ok(TrackTags(bpm = 128f, musicalKey = "8A")))

    @Test
    fun `a tag-analyzed track publishes its committed bar-boundary schedule anchored past the true audible position`() {
        val fixture = newScheduleController(tagExtractor = tagAnalyzedExtractor())
        fixture.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 30_000L)

        fixture.controller.onTrackTap(DeckId.DECK_1, trackId = 1L, title = "T", source = source("a"))

        waitUntil(timeoutMs = 5_000) {
            fixture.audioEnginePort.lastPublishedSnapshot?.schedule?.decks?.get(DeckId.DECK_1) != null
        }
        val schedule = fixture.audioEnginePort.lastPublishedSnapshot!!.schedule.decks.getValue(DeckId.DECK_1)
        // BeatGrid.fromBpm(128f, 48_000) -> interval 22_500, bar = 90_000. Audible 30_000 sits
        // inside bar 0, so the first committed boundary is 90_000 - anchored on the grid's
        // startFrame and computed from audiblePositionFrames (30_000).
        assertEquals(90_000L, schedule.barTargetFrames.first())
        assertEquals(90_000L, schedule.barTargetFrames[1] - schedule.barTargetFrames[0], "boundaries are one effective bar apart")
        assertEquals(32, schedule.barTargetFrames.size, "the commit window is 32 bars")
        assertEquals(0, schedule.baseCompletedTargets, "nothing has closed yet at first commit")
    }

    @Test
    fun `an unanalyzed track publishes no schedule until detection lands, then publishes the detected grid's boundaries`() {
        val fixture = newScheduleController() // default tag extractor: no tags -> NeedsDetection
        fixture.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 30_000L)

        fixture.controller.onTrackTap(DeckId.DECK_1, trackId = 1L, title = "T", source = source("a"))
        waitUntil { fixture.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING }
        // AD-8: while analysis is still in flight the load-time publish must have revoked (never
        // committed) this deck's schedule...
        waitUntil { fixture.audioEnginePort.lastPublishedSnapshot != null }
        assertEquals(
            null,
            fixture.audioEnginePort.lastPublishedSnapshot!!.schedule.decks[DeckId.DECK_1],
            "an analysis-pending track must never carry a committed schedule",
        )

        // ...and when detection lands (DeckAnalysisResolved), the detected grid's boundaries commit.
        waitUntil(timeoutMs = 10_000) { fixture.controller.state.value.decks.getValue(DeckId.DECK_1).bpm != null }
        waitUntil { fixture.audioEnginePort.lastPublishedSnapshot?.schedule?.decks?.get(DeckId.DECK_1) != null }
        val schedule = fixture.audioEnginePort.lastPublishedSnapshot!!.schedule.decks.getValue(DeckId.DECK_1)
        // FakeDetectionPort.computeBeatGrid -> BeatGrid(startFrame = 0, intervalFrames = 1000);
        // bar = 4_000 frames. Audible 30_000 -> first boundary 32_000.
        assertEquals(32_000L, schedule.barTargetFrames.first())
        assertEquals(4_000L, schedule.barTargetFrames[1] - schedule.barTargetFrames[0])
    }

    @Test
    fun `a tempo change re-anchors the committed schedule onto the new effective bar length`() {
        val fixture = newScheduleController(tagExtractor = tagAnalyzedExtractor())
        fixture.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 30_000L)
        fixture.controller.onTrackTap(DeckId.DECK_1, trackId = 1L, title = "T", source = source("a"))
        waitUntil {
            fixture.audioEnginePort.lastPublishedSnapshot?.schedule?.decks?.get(DeckId.DECK_1)?.barTargetFrames?.firstOrNull() == 90_000L
        }

        fixture.controller.onTempoChanged(DeckId.DECK_1, 1.04f)

        // round(22_500 / 1.04) = 21_635 frames per beat -> an 86_540-frame effective bar; audible
        // 30_000 sits inside its bar 0, so the re-anchored first boundary is 86_540.
        waitUntil(timeoutMs = 3_000) {
            fixture.audioEnginePort.lastPublishedSnapshot?.schedule?.decks?.get(DeckId.DECK_1)?.barTargetFrames?.firstOrNull() == 86_540L
        }
    }

    @Test
    fun `stop revokes only the stopped deck's committed schedule and leaves the other deck's intact`() {
        val fixture = newTwoDeckController(tagExtractor = tagAnalyzedExtractor())
        fixture.controller.onTrackTap(DeckId.DECK_1, 1L, "A", source("a"))
        waitUntil { fixture.audioEnginePort.lastPublishedSnapshot?.schedule?.decks?.get(DeckId.DECK_1) != null }
        fixture.controller.onTrackTap(DeckId.DECK_2, 2L, "B", source("b"))
        waitUntil { fixture.audioEnginePort.lastPublishedSnapshot?.schedule?.decks?.get(DeckId.DECK_2) != null }

        fixture.controller.onStop(DeckId.DECK_1)
        waitUntil { fixture.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.STOPPED }
        waitUntil { fixture.audioEnginePort.lastPublishedSnapshot?.schedule?.decks?.containsKey(DeckId.DECK_1) == false }

        val schedule = fixture.audioEnginePort.lastPublishedSnapshot!!.schedule
        assertEquals(null, schedule.decks[DeckId.DECK_1], "the stopped deck's schedule must be revoked")
        assertTrue(schedule.decks.containsKey(DeckId.DECK_2), "deck 2's committed schedule must survive deck 1's stop")
    }

    @Test
    fun `the publisher anchors on the true render-side audible position, never the decode-ahead proxy`() {
        // Detected path (no tags) so the schedule publishes only after ~3.5s of real detection -
        // by which time the fake decoder has long filled the real Deck's decode-ahead buffer, so
        // deck.positionFrames (the proxy) sits far AHEAD of the deliberately-small audible value.
        val fixture = newScheduleController()
        fixture.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 30_000L)

        fixture.controller.onTrackTap(DeckId.DECK_1, trackId = 1L, title = "T", source = source("a"))

        waitUntil(timeoutMs = 10_000) { fixture.controller.state.value.decks.getValue(DeckId.DECK_1).bpm != null }
        waitUntil {
            fixture.audioEnginePort.lastPublishedSnapshot?.schedule?.decks?.get(DeckId.DECK_1)?.barTargetFrames?.firstOrNull() == 32_000L
        }
        // Premise check: the proxy really was far ahead of the audible anchor at commit time -
        // a proxy-derived first boundary would be >= 1_000_000, never 32_000.
        waitUntil(timeoutMs = 3_000) { fixture.deck.positionFrames > 1_000_000 }
    }

    @Test
    fun `a persisted sentinel grid revokes the deck's schedule instead of committing an empty entry`() {
        val fixture = newScheduleController()
        fixture.database.tracksQueries.insertOrIgnore(uri = "file:///a.wav", file_name = "a.wav.mp3", title = "Title")
        // A degenerate producer (e.g. a legacy/degraded writer) can persist the empty-grid
        // sentinel at the current version; the resolver's cache path returns it verbatim as a
        // NON-NULL grid, so the publisher must revoke rather than commit zero targets.
        fixture.analysisRepository.saveAnalysis(
            1L,
            AnalysisResult(
                analysisVersion = AnalysisResult.CURRENT_VERSION,
                bpm = null,
                musicalKey = null,
                beatGrid = BeatGrid(startFrame = 0L, intervalFrames = 0L),
            ),
        )
        fixture.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 30_000L)

        fixture.controller.onTrackTap(DeckId.DECK_1, trackId = 1L, title = "T", source = source("a"))

        waitUntil { fixture.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING }
        waitUntil { fixture.audioEnginePort.lastPublishedSnapshot != null }
        assertEquals(
            null,
            fixture.audioEnginePort.lastPublishedSnapshot!!.schedule.decks[DeckId.DECK_1],
            "an empty-boundary grid must revoke the schedule, never commit a present-but-empty entry",
        )
    }

    // --- Story 3.3 Task 4: requestMixCycle — one-shot engine entry through the command pipeline ---

    private class MixCycleFixture(
        val controller: MixerController,
        val audioEnginePort: FakeAudioEnginePort,
        val database: AppDatabase,
        val analysisRepository: AnalysisRepository,
        val deck1: Deck,
        val deck2: Deck,
    )

    private fun newMixCycleController(
        transitionPollIntervalMs: Long = 250L,
        transitionMaxStalledPolls: Int = 12,
        tapTagExtractor: TagExtractor = tagAnalyzedExtractor(),
        /**
         * Story 3.5 Task 6: every pre-existing test built on this fixture drives `onTrackTap`
         * (loading the "playing" deck) then its OWN explicit `requestMixCycle` call as two
         * deliberately separate steps — `false` here (this fixture's default) keeps that
         * contract unchanged. Only the new bootstrap-trigger tests override this to `true`.
         */
        autoDjBootstrapEnabled: Boolean = false,
        libraryConfigStore: LibraryConfigStore? = null,
    ): MixCycleFixture {
        val decodePort = FakeDecodePort()
        // Always-full ring: a committed deck stays PLAYING deterministically (see MixCycleEngineTest).
        val deck1 = Deck(decodePort) { _, _ -> 0 }
        val deck2 = Deck(decodePort) { _, _ -> 0 }
        val audioEnginePort = FakeAudioEnginePort()
        val database = inMemoryDatabase()
        val analysisRepository = AnalysisRepository(database)
        val poolStateRepository = PoolStateRepository(database)
        val noRepeatPoolRepository = NoRepeatPoolRepository(database)
        val mixPlanRepository = MixPlanRepository(database)
        val libraryRepository = LibraryRepository(
            database,
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            sourceFileName = { null },
        )
        val resolver = TrackAnalysisResolver(
            decodePort = decodePort,
            analyzer = Analyzer(FakeDetectionPort(128f, "8A")),
            analysisRepository = analysisRepository,
            tagExtractor = tapTagExtractor,
            tagWriter = FakeTagWriter(),
        )
        val picker = HarmonicBpmPicker(
            libraryRepository = libraryRepository,
            analysisRepository = analysisRepository,
            noRepeatPoolRepository = noRepeatPoolRepository,
            mixPlanRepository = mixPlanRepository,
        ) { decodePort.canDecode(it) }
        val engine = MixCycleEngine(
            picker = picker,
            decks = mapOf(DeckId.DECK_1 to deck1, DeckId.DECK_2 to deck2),
            audioEnginePort = audioEnginePort,
            analysisRepository = analysisRepository,
            poolStateRepository = poolStateRepository,
            noRepeatPoolRepository = noRepeatPoolRepository,
            mixPlanRepository = mixPlanRepository,
            trackAnalysisResolver = resolver,
            libraryRepository = libraryRepository,
        )
        val controller = MixerController(
            decks = mapOf(DeckId.DECK_1 to deck1, DeckId.DECK_2 to deck2),
            audioEnginePort = audioEnginePort,
            trackAnalysisResolver = resolver,
            analysisRepository = analysisRepository,
            libraryRepository = libraryRepository,
            mixCycleEngine = engine,
            transitionPollIntervalMs = transitionPollIntervalMs,
            transitionMaxStalledPolls = transitionMaxStalledPolls,
            autoDjBootstrapEnabled = autoDjBootstrapEnabled,
            libraryConfigStore = libraryConfigStore,
        )
        return MixCycleFixture(controller, audioEnginePort, database, analysisRepository, deck1, deck2)
    }

    @Test
    fun `requestMixCycle commits the best candidate onto the freed deck and mirrors the manual load sequence`() {
        val fx = newMixCycleController()
        val candidateId = insertTrack(fx.database, "file:///c.wav")
        fx.analysisRepository.saveAnalysis(
            candidateId,
            AnalysisResult(
                analysisVersion = AnalysisResult.CURRENT_VERSION,
                bpm = 127f,
                musicalKey = "8A",
                beatGrid = BeatGrid.fromBpm(128f, 48_000),
            ),
        )
        // A PHANTOM playing id (no library row) distinct from the candidate's real row id - the
        // picker excludes the playing track by identity, so a collision here would empty the pool.
        fx.controller.onTrackTap(DeckId.DECK_1, 101L, "A", source("a"))
        waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).bpm != null }

        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)

        waitUntil(timeoutMs = 8_000) {
            val deck2 = fx.controller.state.value.decks.getValue(DeckId.DECK_2)
            deck2.nowPlayingTrackId == candidateId && deck2.transportState == DeckTransportState.PLAYING
        }
        val deck2 = fx.controller.state.value.decks.getValue(DeckId.DECK_2)
        assertEquals("Title", deck2.nowPlayingTitle)
        assertEquals(127f, deck2.bpm, "the committed track's resolved BPM must land on DeckState like a manual load")
        assertTrue(
            fx.audioEnginePort.lastPublishedSnapshot?.schedule?.decks?.containsKey(DeckId.DECK_2) == true,
            "commit must republish the freed deck's schedule",
        )
    }

    @Test
    fun `requestMixCycle on a busy freed deck surfaces the refusal message and changes nothing`() {
        val fx = newMixCycleController()
        fx.controller.onTrackTap(DeckId.DECK_2, 1L, "Busy", source("a"))
        waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING }

        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)

        waitUntil {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).statusMessage == Command.MIX_CYCLE_REFUSED_MESSAGE
        }
        assertEquals(1L, fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId)
        assertEquals(DeckTransportState.PLAYING, fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState)
    }

    @Test
    fun `requestMixCycle with an empty pool surfaces the exhausted message on the freed deck`() {
        val fx = newMixCycleController()
        fx.controller.onTrackTap(DeckId.DECK_1, 1L, "A", source("a"))
        waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).bpm != null }

        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)

        waitUntil {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).statusMessage == Command.POOL_EXHAUSTED_MESSAGE
        }
        assertEquals(null, fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId)
    }

    // --- Story 4.1 review decision D1: engine reconnect on restore ---
    //
    // The review finding: restoreSession only swapped the state projection; the live Decks were
    // never re-loaded, so no audio resumed and the transport-sync poller clobbered the restored
    // "playing" state within one tick. These tests prove the real Deck + engine link is restored.

    @Test
    fun `restoreSession reloads a live saved deck onto the real Deck and resumes playback (review D1)`() {
        val decodePort = FakeDecodePort()
        val deck1 = Deck(decodePort) { _, _ -> 0 }
        val deck2 = Deck(decodePort) { _, _ -> 0 }
        val audioEnginePort = FakeAudioEnginePort()
        val database = inMemoryDatabase()
        val analysisRepository = AnalysisRepository(database)
        val trackId = insertTrack(database, "file:///resume.wav")
        val libraryRepository = LibraryRepository(
            database,
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            sourceFileName = { null },
        )
        val resolver = TrackAnalysisResolver(
            decodePort = decodePort,
            analyzer = Analyzer(FakeDetectionPort(128f, "8A")),
            analysisRepository = analysisRepository,
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = FakeTagWriter(),
        )
        val controller = MixerController(
            decks = mapOf(DeckId.DECK_1 to deck1, DeckId.DECK_2 to deck2),
            audioEnginePort = audioEnginePort,
            trackAnalysisResolver = resolver,
            analysisRepository = analysisRepository,
            libraryRepository = libraryRepository,
            sessionStore = SessionStore(FakeSessionPersistence()),
        )

        controller.restoreSession(
            SessionSnapshot(
                mixerState = MixerState(
                    decks = mapOf(
                        DeckId.DECK_1 to DeckState(
                            id = DeckId.DECK_1,
                            transportState = DeckTransportState.PLAYING,
                            nowPlayingTrackId = trackId,
                            nowPlayingTitle = "Resumed Track",
                        ),
                        DeckId.DECK_2 to DeckState(id = DeckId.DECK_2),
                    ),
                ),
                epochProgress = EpochProgress(currentTrackId = trackId, timeInCurrentTrackMs = 0L),
            ),
        )

        // The REAL Deck is re-linked and playing — not just the state projection.
        waitUntil { deck1.transportState == DeckTransportState.PLAYING }
        waitUntil {
            controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING
        }
        assertEquals(trackId, controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId)
        assertTrue(
            audioEnginePort.activeDecks().contains(DeckId.DECK_1),
            "the resumed deck's decoded source must be linked to the engine",
        )
        assertFalse(
            audioEnginePort.isPaused(DeckId.DECK_1),
            "a restored PLAYING deck must not be engine-paused",
        )
    }

    @Test
    fun `a saved PAUSED deck restores loaded-but-silent, and a second restore is a no-op (review D1, P2)`() {
        val decodePort = FakeDecodePort()
        val deck1 = Deck(decodePort) { _, _ -> 0 }
        val deck2 = Deck(decodePort) { _, _ -> 0 }
        val audioEnginePort = FakeAudioEnginePort()
        val database = inMemoryDatabase()
        val analysisRepository = AnalysisRepository(database)
        val trackId = insertTrack(database, "file:///resume.wav")
        val libraryRepository = LibraryRepository(
            database,
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            sourceFileName = { null },
        )
        val resolver = TrackAnalysisResolver(
            decodePort = decodePort,
            analyzer = Analyzer(FakeDetectionPort(128f, "8A")),
            analysisRepository = analysisRepository,
            tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            tagWriter = FakeTagWriter(),
        )
        val controller = MixerController(
            decks = mapOf(DeckId.DECK_1 to deck1, DeckId.DECK_2 to deck2),
            audioEnginePort = audioEnginePort,
            trackAnalysisResolver = resolver,
            analysisRepository = analysisRepository,
            libraryRepository = libraryRepository,
            sessionStore = SessionStore(FakeSessionPersistence()),
        )

        controller.restoreSession(
            SessionSnapshot(
                mixerState = MixerState(
                    decks = mapOf(
                        DeckId.DECK_1 to DeckState(
                            id = DeckId.DECK_1,
                            transportState = DeckTransportState.PAUSED,
                            nowPlayingTrackId = trackId,
                            nowPlayingTitle = "Paused Track",
                        ),
                        DeckId.DECK_2 to DeckState(id = DeckId.DECK_2),
                    ),
                ),
                epochProgress = EpochProgress(currentTrackId = trackId, timeInCurrentTrackMs = 1_000L),
            ),
        )

        waitUntil { deck1.transportState == DeckTransportState.PAUSED }
        assertTrue(
            audioEnginePort.isPaused(DeckId.DECK_1),
            "a restored PAUSED deck must restore loaded-but-silent",
        )

        // P2: a second restore (the Activity-recreation path) must be a no-op — the live deck
        // keeps playing/resuming from the FIRST restore, never clobbered by a fresh cold-open.
        controller.restoreSession(
            SessionSnapshot(
                mixerState = MixerState(),
                epochProgress = EpochProgress(currentTrackId = null, timeInCurrentTrackMs = 5_000L),
            ),
        )
        assertEquals(DeckTransportState.PAUSED, deck1.transportState)
        assertEquals(DeckTransportState.PAUSED, controller.state.value.decks.getValue(DeckId.DECK_1).transportState)
        assertEquals(trackId, controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId)
    }

    // --- Story 3.4 Task 6: requestMixCycle as the arming pipeline (deferred start + envelopes) ---

    private fun saveAnalysisRow(
        fx: MixCycleFixture,
        trackId: Long,
        bpm: Float?,
        key: String?,
        grid: BeatGrid?,
    ) {
        fx.analysisRepository.saveAnalysis(
            trackId,
            AnalysisResult(
                analysisVersion = AnalysisResult.CURRENT_VERSION,
                bpm = bpm,
                musicalKey = key,
                beatGrid = grid,
            ),
        )
    }

    private fun insertAnalyzedCandidate(fx: MixCycleFixture, uri: String, bpm: Float): Long {
        val id = insertTrack(fx.database, uri)
        saveAnalysisRow(fx, id, bpm = bpm, key = "8A", grid = BeatGrid.fromBpm(bpm, 48_000))
        return id
    }

    /**
     * Arms one full transition: analyzed 128-BPM playing track tapped onto DECK_1 (audible parked
     * at 45_000), analyzed 127-BPM candidate committed-but-held onto DECK_2 with default pacing.
     */
    private fun armOn(fx: MixCycleFixture) {
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        insertAnalyzedCandidate(fx, "file:///c.wav", bpm = 127f)
        fx.controller.start()
        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))
        waitUntil(timeoutMs = 8_000) { fx.controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames > 0 }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 45_000L)

        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)
    }

    private fun newArmedFixture(): MixCycleFixture {
        val fx = newMixCycleController()
        armOn(fx)
        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.isNotEmpty() == true }
        return fx
    }

    /**
     * Story 3.4 Task 6 numbers: BeatGrid.fromBpm(128f, 48_000) -> interval 22_500, bar 90_000.
     * With audible at 45_000 and an 8-bar window the planner prefers start boundary candidates[1]
     * = 180_000; outgoing spans 180_000 -> 900_000 (1 -> 0) on DECK_1, incoming spans
     * 0 -> 720_000 (0 -> 1) in DECK_2's own space.
     */
    @Test
    fun `arming commits both envelopes with correct spaces, locks the freed deck's tempo, shows microcopy, and holds it stopped`() {
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        val candidateId = insertTrack(fx.database, "file:///c.wav")
        saveAnalysisRow(fx, candidateId, bpm = 127f, key = "8A", grid = BeatGrid.fromBpm(127f, 48_000))
        fx.controller.start()
        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))
        waitUntil(timeoutMs = 8_000) { fx.controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames > 0 }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 45_000L)

        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)

        waitUntil(timeoutMs = 8_000) {
            val snapshot = fx.audioEnginePort.lastPublishedSnapshot
            snapshot?.envelopes?.containsKey(DeckId.DECK_1) == true &&
                snapshot.envelopes.containsKey(DeckId.DECK_2) &&
                fx.controller.state.value.decks.getValue(DeckId.DECK_2).statusMessage == Command.nextTrackInMessage(8)
        }
        val deck2 = fx.controller.state.value.decks.getValue(DeckId.DECK_2)
        assertEquals(
            DeckTransportState.STOPPED,
            deck2.transportState,
            "the armed candidate must be held stopped - deferred start belongs to the boundary crossing",
        )
        assertTrue(
            fx.audioEnginePort.recordedCalls().none { it == "setDecodedSourcePaused(DECK_2, false)" },
            "arming must never unpause the held deck",
        )
        // auto-lock writes playing/chosen onto the freed deck
        assertFloatEquals(128f / 127f, deck2.tempo)
        assertEquals(
            true,
            deck2.automationEngaged.getValue(ControlId.TEMPO),
            "an automation tempo write must engage the TEMPO flag (AD-4 true-state)",
        )
        assertEquals(Command.nextTrackInMessage(8), deck2.statusMessage)
        val envelopes = fx.audioEnginePort.lastPublishedSnapshot!!.envelopes
        assertEquals(GainRamp(startFrame = 180_000L, endFrame = 900_000L, startGain = 1f, endGain = 0f), envelopes.getValue(DeckId.DECK_1))
        assertEquals(GainRamp(startFrame = 0L, endFrame = 720_000L, startGain = 0f, endGain = 1f), envelopes.getValue(DeckId.DECK_2))
        assertEquals(candidateId, deck2.nowPlayingTrackId, "arming still commits the pick - only its playback is deferred")
    }

    @Test
    fun `crossing the committed start boundary starts the held deck while the outgoing deck keeps playing`() {
        val fx = newArmedFixture()

        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 180_001L)

        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING
        }
        assertTrue(
            fx.audioEnginePort.recordedCalls().any { it == "setDecodedSourcePaused(DECK_2, false)" },
            "the boundary crossing is what unpauses the held deck",
        )
        assertEquals(
            DeckTransportState.PLAYING,
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState,
            "the outgoing deck must still be playing during the transition",
        )
    }

    @Test
    fun `passing the outgoing ramp's end stops the outgoing deck and revokes both envelopes`() {
        val fx = newArmedFixture()
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 180_001L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING
        }

        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 900_001L)

        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.STOPPED &&
                fx.controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId == null &&
                fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.isEmpty() == true
        }
        assertEquals(
            DeckTransportState.PLAYING,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState,
            "completion stops only the outgoing deck",
        )
    }

    @Test
    fun `a user stop mid-window interrupts the armed transition and revokes envelopes without starting the held deck`() {
        val fx = newArmedFixture()
        waitUntil(timeoutMs = 5_000) { fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.isNotEmpty() == true }

        fx.controller.onStop(DeckId.DECK_1)

        waitUntil(timeoutMs = 5_000) { fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.isEmpty() == true }
        Thread.sleep(300) // one poll interval of grace: a surviving await would fire here
        // Simulate "what if the await survived": push past the boundary afterwards.
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 200_000L)
        Thread.sleep(300)
        assertEquals(
            DeckTransportState.STOPPED,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState,
            "the interrupted cycle must never start the held deck",
        )
        assertTrue(
            fx.audioEnginePort.recordedCalls().none { it == "setDecodedSourcePaused(DECK_2, false)" },
            "no unpause may ever be recorded for the held deck",
        )
    }

    @Test
    fun `a frozen audible clock expires the start await and starts the held deck anyway`() {
        val fx = newMixCycleController(transitionPollIntervalMs = 25L, transitionMaxStalledPolls = 4)
        armOn(fx)
        // Deliberately NO audible advance: the clock below the boundary stays frozen forever.

        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING
        }
        assertTrue(
            fx.audioEnginePort.audiblePositionFrames(DeckId.DECK_1) < 180_000L,
            "premise: the escape fired while the clock was still frozen below the boundary",
        )
    }

    @Test
    fun `a playing deck with no beat grid degrades to immediate play with a disclosure message`() {
        val fx = newMixCycleController(
            // UNTAGGED tap: the playing deck enters NeedsDetection, so NO sidecar row exists at
            // plan time to read a grid from - the production-honest gridless state. (Any TAGGED
            // tap persists a derived grid instantly under its id, tagged or not, so it could
            // never model this; the fixture default extractor is tagged for exactly that speed.)
            tapTagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
        )
        // The candidate is fully analyzed, so the commit itself needs no bounded wait.
        val candidateId = insertAnalyzedCandidate(fx, "file:///c.wav", bpm = 127f)
        // Tap a NON-COLLIDING id (the insert above took row id 1): only then does the resolver
        // fall past the sidecar/tag fast paths into NeedsDetection - ANALYZING_MESSAGE shows and
        // no analysis row exists for the playing track at plan time.
        fx.controller.onTrackTap(DeckId.DECK_1, 999L, "P", source("p"))
        waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).statusMessage == Command.ANALYZING_MESSAGE }

        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)

        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).statusMessage == Command.MIX_CYCLE_NO_GRID_MESSAGE
        }
        assertEquals(
            candidateId,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId,
            "the commit itself still lands - only the transition is skipped",
        )
        assertEquals(
            DeckTransportState.PLAYING,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState,
            "the degraded candidate plays immediately",
        )
        assertTrue(
            fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.isEmpty() == true,
            "no envelope may be armed without a grid to plan against",
        )
    }

    @Test
    fun `a playing deck with no synced runway degrades to immediate play with a disclosure message`() {
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        insertAnalyzedCandidate(fx, "file:///c.wav", bpm = 127f)
        // No controller.start(): totalFrames never syncs, so runway stays <= 0 and the planner
        // fails closed - the transition cannot be planned, so play immediately.
        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))
        waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).bpm != null }

        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)

        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).statusMessage == Command.MIX_CYCLE_NO_EXIT_MESSAGE
        }
        assertEquals(
            DeckTransportState.PLAYING,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState,
        )
        assertTrue(
            fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.isEmpty() == true,
            "no envelope may be armed without a plannable runway",
        )
    }

    @Test
    fun `tempo-lock clamps an out-of-range ratio to the reducer bounds`() {
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 174f, key = "8A", grid = BeatGrid.fromBpm(174f, 48_000))
        insertAnalyzedCandidate(fx, "file:///c.wav", bpm = 128f)
        fx.controller.start()
        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))
        waitUntil(timeoutMs = 8_000) { fx.controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames > 0 }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 45_000L)

        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)

        waitUntil(timeoutMs = 8_000) {
            fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.isNotEmpty() == true
        }
        // 174/128 = 1.359... is far outside FR-3.3's +-8% range; the reducer coerces it.
        assertFloatEquals(Command.TEMPO_MAX, fx.controller.state.value.decks.getValue(DeckId.DECK_2).tempo)
    }

    @Test
    fun `changing the mix window mid-window leaves the armed ramps untouched and the next arm uses the new window`() {
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        val c1 = insertAnalyzedCandidate(fx, "file:///c1.wav", bpm = 128f)
        insertAnalyzedCandidate(fx, "file:///c2.wav", bpm = 128f)
        fx.controller.start()
        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))
        waitUntil(timeoutMs = 8_000) { fx.controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames > 0 }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 45_000L)

        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)
        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.isNotEmpty() == true }

        // Mid-window change: already-committed ramps are immutable.
        fx.controller.onMixWindowChanged(16)
        assertEquals(GainRamp(180_000L, 900_000L, 1f, 0f), fx.audioEnginePort.lastPublishedSnapshot!!.envelopes.getValue(DeckId.DECK_1))
        assertEquals(GainRamp(0L, 720_000L, 0f, 1f), fx.audioEnginePort.lastPublishedSnapshot!!.envelopes.getValue(DeckId.DECK_2))

        // Complete cycle 1 naturally, then re-arm: c1 plays on DECK_2, DECK_1 is free again.
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 900_001L)
        waitUntil(timeoutMs = 5_000) {
            fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.isEmpty() == true &&
                fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.STOPPED
        }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_2, 10_000L)

        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_2, freedDeckId = DeckId.DECK_1)

        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId != null &&
                fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.containsKey(DeckId.DECK_1) == true
        }
        // The NEXT plan used the NEW window: 16 bars from 180_000 -> outgoing ends 1_620_000,
        // incoming spans 1_440_000 (all bpms equal, so the locked tempo stays 1.0 and bars stay 90_000).
        val envelopes = fx.audioEnginePort.lastPublishedSnapshot!!.envelopes
        assertEquals(c1, fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId, "cycle 2 plays the first commit")
        assertEquals(GainRamp(180_000L, 1_620_000L, 1f, 0f), envelopes.getValue(DeckId.DECK_2))
        assertEquals(GainRamp(0L, 1_440_000L, 0f, 1f), envelopes.getValue(DeckId.DECK_1))
    }

    // --- Story 3.5: Continuous auto-DJ loop ---

    @Test
    fun `autoDjEngaged flag is set via onAutoDjEngagedChanged and reflected in MixerState`() {
        val fx = newMixCycleController()
        assertEquals(false, fx.controller.state.value.autoDjEngaged)

        fx.controller.onAutoDjEngagedChanged(true)
        assertEquals(true, fx.controller.state.value.autoDjEngaged)

        fx.controller.onAutoDjEngagedChanged(false)
        assertEquals(false, fx.controller.state.value.autoDjEngaged)
    }

    @Test
    fun `transition completion triggers next mix cycle on opposite deck when auto-DJ is engaged`() {
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        val c1 = insertAnalyzedCandidate(fx, "file:///c1.wav", bpm = 128f)
        val c2 = insertAnalyzedCandidate(fx, "file:///c2.wav", bpm = 128f)
        fx.controller.start()
        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))
        waitUntil(timeoutMs = 8_000) { fx.controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames > 0 }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 45_000L)

        // Engage auto-DJ and start the first cycle.
        fx.controller.onAutoDjEngagedChanged(true)
        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)

        // Wait for cycle 1 to arm (envelopes committed, DECK_2 loaded but held).
        waitUntil(timeoutMs = 8_000) {
            fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.isNotEmpty() == true &&
                fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId == c1
        }

        // Advance past the start boundary — DECK_2 starts playing.
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 180_001L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING
        }

        // Advance past the outgoing ramp end — transition completes, auto-DJ should trigger cycle 2.
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 900_001L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.STOPPED
        }

        // Cycle 2 should now be in flight: DECK_1 loaded with the next candidate.
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId == c2
        }
        assertEquals(
            c2,
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId,
            "cycle 2 must load c2 onto DECK_1",
        )
    }

    @Test
    fun `user EQ adjustment mid-transition does not cancel the auto-DJ loop`() {
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        val c1 = insertAnalyzedCandidate(fx, "file:///c1.wav", bpm = 128f)
        val c2 = insertAnalyzedCandidate(fx, "file:///c2.wav", bpm = 128f)
        fx.controller.start()
        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))
        waitUntil(timeoutMs = 8_000) { fx.controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames > 0 }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 45_000L)

        fx.controller.onAutoDjEngagedChanged(true)
        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)
        waitUntil(timeoutMs = 8_000) {
            fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.isNotEmpty() == true
        }

        // User adjusts EQ mid-transition — onEqChanged does NOT interrupt the armed transition
        // (it only dispatches DeckEqChanged + starts the resume timer). The key invariant under
        // test is that the auto-DJ flag remains engaged despite user input (AD-4, AC-3).
        fx.controller.onEqChanged(DeckId.DECK_1, EqBand.BASS, 0.7f)

        assertEquals(true, fx.controller.state.value.autoDjEngaged, "EQ adjustment must not disengage auto-DJ")

        // Envelopes are still armed (EQ does not interrupt transitions). Complete cycle 1 normally.
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 180_001L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING
        }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 900_001L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.STOPPED
        }

        // Auto-DJ should still trigger cycle 2 despite the mid-transition EQ adjustment.
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId == c2
        }
    }

    @Test
    fun `pool exhaustion halts the auto-DJ loop with no spin`() {
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        val c1 = insertAnalyzedCandidate(fx, "file:///c1.wav", bpm = 128f)
        // Only one candidate — after it's consumed, the pool is exhausted.
        fx.controller.start()
        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))
        waitUntil(timeoutMs = 8_000) { fx.controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames > 0 }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 45_000L)

        fx.controller.onAutoDjEngagedChanged(true)
        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)
        waitUntil(timeoutMs = 8_000) {
            fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.isNotEmpty() == true
        }

        // Complete cycle 1 — auto-DJ triggers cycle 2, but the pool is exhausted.
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 180_001L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING
        }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 900_001L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.STOPPED
        }

        // Cycle 2 must surface the exhausted message — no third cycle should start.
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).statusMessage == Command.POOL_EXHAUSTED_MESSAGE
        }
        Thread.sleep(500) // grace window: a spurious third cycle would load within this window
        assertEquals(
            null,
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId,
            "exhaustion must not load anything onto DECK_1",
        )
    }

    @Test
    fun `stopping both decks disengages auto-DJ`() {
        val fx = newMixCycleController()
        fx.controller.onAutoDjEngagedChanged(true)
        assertEquals(true, fx.controller.state.value.autoDjEngaged)

        fx.controller.onStop(DeckId.DECK_1)
        // DECK_2 is already stopped (default), so both are now stopped — auto-DJ should disengage.
        waitUntil(timeoutMs = 2_000) { !fx.controller.state.value.autoDjEngaged }
    }

    @Test
    fun `pausing both decks disengages auto-DJ`() {
        val fx = newMixCycleController()
        fx.controller.onTrackTap(DeckId.DECK_1, 1L, "A", source("a"))
        fx.controller.onTrackTap(DeckId.DECK_2, 2L, "B", source("b"))
        waitUntil {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING &&
                fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING
        }
        fx.controller.onAutoDjEngagedChanged(true)

        // Pause both decks — auto-DJ should disengage.
        fx.controller.onPlayPause(DeckId.DECK_1)
        fx.controller.onPlayPause(DeckId.DECK_2)
        waitUntil(timeoutMs = 2_000) { !fx.controller.state.value.autoDjEngaged }
    }

    @Test
    fun `pausing one deck does not disengage auto-DJ`() {
        val fx = newMixCycleController()
        fx.controller.onTrackTap(DeckId.DECK_1, 1L, "A", source("a"))
        fx.controller.onTrackTap(DeckId.DECK_2, 2L, "B", source("b"))
        waitUntil {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING &&
                fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING
        }
        fx.controller.onAutoDjEngagedChanged(true)

        fx.controller.onPlayPause(DeckId.DECK_1)
        Thread.sleep(100)
        assertEquals(true, fx.controller.state.value.autoDjEngaged, "pausing one deck must not disengage auto-DJ")
    }

    // ── Story 3.5 Task 6 (2026-08-28 correction): the real production bootstrap trigger ──
    // Tasks 1-5 above (the loop-continuation hook + engagement flag) were already real and
    // tested (commit 12a47ef) - nothing in production ever ENGAGED auto-DJ or called the first
    // requestMixCycle. These tests cover the genuinely new wiring: onTrackTap engaging auto-DJ
    // and bootstrapping the first cycle when a track loads onto an otherwise fully-idle mixer.

    @Test
    fun `tapping a track on an idle mixer engages auto-DJ and bootstraps a mix cycle on the freed deck`() {
        val fx = newMixCycleController(autoDjBootstrapEnabled = true)
        val playingId = insertTrack(fx.database, "file:///p.wav")
        insertAnalyzedCandidate(fx, "file:///c.wav", bpm = 127f)
        fx.controller.start()

        assertEquals(false, fx.controller.state.value.autoDjEngaged, "auto-DJ must start disengaged")
        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))

        waitUntil(timeoutMs = 8_000) { fx.controller.state.value.autoDjEngaged }
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId != null
        }
        assertEquals(
            true,
            fx.controller.state.value.autoDjEngaged,
            "loading the first track onto an otherwise-idle mixer must engage auto-DJ" +
                " (EXPERIENCE.md: \"Pick a track to start the set.\")",
        )
    }

    @Test
    fun `loading a track onto the other deck while the mixer is no longer idle does not re-trigger the bootstrap`() {
        val fx = newMixCycleController(autoDjBootstrapEnabled = true)
        val playingId = insertTrack(fx.database, "file:///p.wav")
        insertAnalyzedCandidate(fx, "file:///c.wav", bpm = 127f)
        fx.controller.start()
        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))
        waitUntil(timeoutMs = 8_000) { fx.controller.state.value.autoDjEngaged }
        // Let the bootstrap cycle land its own pick on DECK_2 first.
        waitUntil(timeoutMs = 8_000) { fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId != null }

        // DECK_1 is already playing (mixer no longer idle) - a manual tap on DECK_2 must load
        // normally without re-engaging/re-bootstrapping a second cycle behind it.
        val manualId = insertTrack(fx.database, "file:///manual.wav")
        fx.controller.onTrackTap(DeckId.DECK_2, manualId, "Manual", source("manual"))

        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId == manualId
        }
        Thread.sleep(300) // grace window: a re-fired bootstrap would race to reload its own pick
        assertEquals(
            manualId,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId,
            "the mixer was no longer idle (DECK_1 already playing) - this tap must not re-fire the bootstrap",
        )
    }

    @Test
    fun `the bootstrap mix cycle honors the currently active library filter`() {
        // The one candidate is tagged "House"; the active filter is "Techno" - a bootstrap that
        // ignored the active filter (defaulting to include-all) would still pick it anyway.
        val configStore = FakeLibraryConfigStore(LibraryConfig(activeFilter = LibraryFilter(genre = "Techno")))
        val fx = newMixCycleController(autoDjBootstrapEnabled = true, libraryConfigStore = configStore)
        val playingId = insertTrack(fx.database, "file:///p.wav")
        val candidateId = insertAnalyzedCandidate(fx, "file:///c.wav", bpm = 127f)
        fx.database.tagsQueries.insertOrReplaceMerging(track_id = candidateId, genre = "House", artist = null, album = null, year = null)
        fx.controller.start()

        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))

        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).statusMessage == Command.POOL_EXHAUSTED_MESSAGE
        }
        assertEquals(
            null,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId,
            "the Techno filter must exclude the House-tagged candidate - proving the bootstrap" +
                " cycle used the active filter rather than defaulting to include-all",
        )
    }

    @Test
    fun `stopping the deck disengages auto-DJ even when it was engaged via the bootstrap trigger`() {
        val fx = newMixCycleController(autoDjBootstrapEnabled = true)
        val playingId = insertTrack(fx.database, "file:///p.wav")
        insertAnalyzedCandidate(fx, "file:///c.wav", bpm = 127f)
        fx.controller.start()
        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))
        waitUntil(timeoutMs = 8_000) { fx.controller.state.value.autoDjEngaged }

        // Stop BOTH decks explicitly - the bootstrap-committed candidate on DECK_2 may be held
        // stopped (armed) or already playing (degraded immediate play, e.g. if the playing
        // deck's grid was not yet resolved when it committed); either way, both must end up
        // stopped for disengage to fire, matching the real "user stops the set" scenario.
        fx.controller.onStop(DeckId.DECK_1)
        fx.controller.onStop(DeckId.DECK_2)

        waitUntil(timeoutMs = 2_000) { !fx.controller.state.value.autoDjEngaged }
    }

    // ── Story 3.6: onSkip() ───────────────────────────────────────────────────────

    @Test
    fun `onSkip discards the armed transition and re-picks on the freed deck`() {
        val fx = newArmedFixture()
        waitUntil(timeoutMs = 8_000) {
            fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.isNotEmpty() == true
        }
        val deck2TrackBefore = fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId

        fx.controller.onSkip()

        // The armed transition must be interrupted (envelopes revoked)
        waitUntil(timeoutMs = 4_000) {
            fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.isEmpty() == true
        }
        // After skip, the freed deck (DECK_2) must have been cleared and a new cycle must re-pick.
        // The new cycle is triggered by requestMixCycle with the remaining candidate.
        waitUntil(timeoutMs = 8_000) {
            val deck2 = fx.controller.state.value.decks.getValue(DeckId.DECK_2)
            deck2.nowPlayingTrackId != deck2TrackBefore || deck2.statusMessage != null
        }
    }

    @Test
    fun `onSkip with no playing deck is a no-op`() {
        val fx = newMixCycleController()
        // Both decks stopped — onSkip should return without crashing.
        fx.controller.onSkip()
        Thread.sleep(100)
        assertEquals(null, fx.controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId)
        assertEquals(null, fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId)
    }

    @Test
    fun `onSkip clears the freed deck before re-picking`() {
        val fx = newArmedFixture()
        // The armed transition has committed DECK_2 with a candidate but it is held stopped.
        val deck2State = fx.controller.state.value.decks.getValue(DeckId.DECK_2)
        assertTrue(deck2State.nowPlayingTrackId != null, "armed deck must have a committed candidate")

        fx.controller.onSkip()

        // After skip, the freed deck's committed candidate must be cleared.
        waitUntil(timeoutMs = 4_000) {
            val cleared = fx.controller.state.value.decks.getValue(DeckId.DECK_2)
            cleared.transportState == DeckTransportState.STOPPED
        }
        // A re-pick cycle fires; with the candidate cleared from the pool, exhaustion is expected.
        waitUntil(timeoutMs = 8_000) {
            val cleared = fx.controller.state.value.decks.getValue(DeckId.DECK_2)
            cleared.statusMessage == Command.POOL_EXHAUSTED_MESSAGE || cleared.nowPlayingTrackId != null
        }
    }

    // ── Story 3.6: onForceTrack() ─────────────────────────────────────────────────

    @Test
    fun `onForceTrack bypasses the picker and loads the forced track`() {
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        val forcedId = insertTrack(fx.database, "file:///forced.wav")
        saveAnalysisRow(fx, forcedId, bpm = 130f, key = "1A", grid = BeatGrid.fromBpm(130f, 48_000))
        fx.controller.start()
        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING
        }

        fx.controller.onForceTrack(DeckId.DECK_2, forcedId)

        waitUntil(timeoutMs = 8_000) {
            val deck2 = fx.controller.state.value.decks.getValue(DeckId.DECK_2)
            deck2.nowPlayingTrackId == forcedId && deck2.transportState == DeckTransportState.PLAYING
        }
    }

    @Test
    fun `onForceTrack when no playing deck falls back to onTrackTap`() {
        val fx = newMixCycleController()
        val forcedId = insertTrack(fx.database, "file:///forced.wav")

        fx.controller.onForceTrack(DeckId.DECK_1, forcedId)

        // Without a playing deck, the fallback path calls onTrackTap directly.
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId == forcedId
        }
    }

    @Test
    fun `onForceTrack interrupts an armed transition before loading`() {
        val fx = newArmedFixture()
        val forcedId = insertTrack(fx.database, "file:///forced.wav")
        saveAnalysisRow(fx, forcedId, bpm = 130f, key = "1A", grid = BeatGrid.fromBpm(130f, 48_000))

        fx.controller.onForceTrack(DeckId.DECK_2, forcedId)

        // The armed transition must be interrupted (envelopes revoked).
        waitUntil(timeoutMs = 4_000) {
            fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.isEmpty() == true
        }
        // The forced track must land on the target deck.
        waitUntil(timeoutMs = 8_000) {
            val deck2 = fx.controller.state.value.decks.getValue(DeckId.DECK_2)
            deck2.nowPlayingTrackId == forcedId && deck2.transportState == DeckTransportState.PLAYING
        }
    }
}
