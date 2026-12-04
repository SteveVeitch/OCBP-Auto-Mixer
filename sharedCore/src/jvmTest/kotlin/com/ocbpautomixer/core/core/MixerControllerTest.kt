package com.ocbpautomixer.core.core

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ocbpautomixer.core.analysis.AnalysisResult
import com.ocbpautomixer.core.analysis.Analyzer
import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.analysis.BeatGridDoc
import com.ocbpautomixer.core.analysis.DetectionPort
import com.ocbpautomixer.core.analysis.OwnerCueDoc
import com.ocbpautomixer.core.analysis.OwnerGridCalibrationDoc
import com.ocbpautomixer.core.analysis.OwnerGridCalibrationRequest
import com.ocbpautomixer.core.analysis.OutroAnatomyDoc
import com.ocbpautomixer.core.analysis.PhraseMapDoc
import com.ocbpautomixer.core.analysis.StructureCapture
import com.ocbpautomixer.core.analysis.StructureSignals
import com.ocbpautomixer.core.analysis.TrackAnalysisResolver
import com.ocbpautomixer.core.audio.AudioEnginePort
import com.ocbpautomixer.core.audio.BlendControl
import com.ocbpautomixer.core.audio.BlendOutcome
import com.ocbpautomixer.core.audio.BlendProgram
import com.ocbpautomixer.core.audio.CrossfaderCurve
import com.ocbpautomixer.core.audio.Deck
import com.ocbpautomixer.core.audio.DeckProgramFeedback
import com.ocbpautomixer.core.audio.DeckTransportState
import com.ocbpautomixer.core.audio.ProgramActivation
import com.ocbpautomixer.core.audio.DecodePort
import com.ocbpautomixer.core.audio.EqCurve
import com.ocbpautomixer.core.audio.EqRamp
import com.ocbpautomixer.core.audio.GainRamp
import com.ocbpautomixer.core.audio.RenderSnapshot
import com.ocbpautomixer.core.core.schedule.BassSwapPattern
import com.ocbpautomixer.core.core.schedule.BarPhaseMath
import com.ocbpautomixer.core.core.schedule.ClassicCrossfadePattern
import com.ocbpautomixer.core.core.schedule.EasedCrossfadePattern
import com.ocbpautomixer.core.core.schedule.TransitionPattern
import com.ocbpautomixer.core.audio.TrackDecoder
import com.ocbpautomixer.core.metadata.AnalysisRepository
import com.ocbpautomixer.core.metadata.AudioSource
import com.ocbpautomixer.core.metadata.LibraryConfig
import com.ocbpautomixer.core.metadata.LibraryConfigStore
import com.ocbpautomixer.core.metadata.LibraryFilter
import com.ocbpautomixer.core.metadata.LibraryRepository
import com.ocbpautomixer.core.metadata.NoRepeatPoolRepository
import com.ocbpautomixer.core.metadata.OwnerDocumentOutcome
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
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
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

    /** Story 5.1: repositions [delivered] so seek tests can assert resumed decode position. */
    override fun seekTo(outputFrame: Long) {
        delivered = outputFrame.toInt().coerceIn(0, totalFrames)
    }

    override fun close() = Unit
}

private open class FakeDecodePort(private val decodable: Boolean = true, private val totalFrames: Int = 5_000_000) : DecodePort {
    override fun canDecode(source: AudioSource): Boolean = decodable
    override fun openDecoder(source: AudioSource): TrackDecoder = FakeTrackDecoder(totalFrames)
}

/** Story 8.7 F-B: a decoder whose seek fails — `Deck.seekTo` records `lastError` and STOPs. */
private class SeekFailingDecoder(private val totalFrames: Int) : TrackDecoder {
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
    override fun seekTo(outputFrame: Long) = error("simulated seek failure")
    override fun close() = Unit
}

/**
 * Story 8.7 F-D: a short decoder that emits its whole (paced) stream, so the deck genuinely
 * reaches `isAtEndOfStream` (decoder null + STOPPED) during a test.
 */
private class SlowEndingDecoder(
    private val totalFrames: Int = 480_000,
    private val chunkFrames: Int = 4_096,
    private val sleepMs: Long = 15L,
) : TrackDecoder {
    private var delivered = 0
    override fun decodeNextChunk(out: FloatArray): Int {
        Thread.sleep(sleepMs)
        val remaining = totalFrames - delivered
        if (remaining <= 0) return 0
        val toDeliver = minOf(out.size / 2, chunkFrames, remaining)
        for (i in 0 until toDeliver) {
            out[i * 2] = 0.1f
            out[i * 2 + 1] = 0.1f
        }
        delivered += toDeliver
        return toDeliver
    }
    override fun totalFrames(): Long = totalFrames.toLong()
    override fun seekTo(outputFrame: Long) {
        delivered = outputFrame.toInt().coerceIn(0, totalFrames)
    }
    override fun close() = Unit
}

private open class FakeAudioEnginePort : AudioEnginePort {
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

    /**
     * Story 7.4: the ordered history of non-empty envelope publishes, so a hand-back test can
     * assert the AD-4 arrival invariant (the ramp's END value is the program curve's value at that
     * same frame) rather than only the final mask state.
     */
    private val envelopeHistory = mutableListOf<Map<DeckId, GainRamp>>()

    fun publishedEnvelopes(): List<Map<DeckId, GainRamp>> = synchronized(envelopeHistory) {
        envelopeHistory.toList()
    }

    override fun publish(snapshot: RenderSnapshot) {
        lastPublishedSnapshot = snapshot
        if (snapshot.envelopes.isNotEmpty()) {
            synchronized(envelopeHistory) { envelopeHistory.add(snapshot.envelopes) }
        }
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

    // Story 7.4: opt-in blend-program support. OFF by default so most pre-existing tests keep the
    // legacy per-phase DELIVERY PATTERN (per-phase publishes at boundaries) — its port's real
    // default rejects too, which makes that path testable rather than assumed. Story 7.5 ribbon:
    // the CURVES both deliveries carry are the same unshifted committed shapes (S-based plan);
    // the run-up-0 byte-identical guarantees are pinned by the planner/controller tests.
    var blendProgramsSupported = false
    private val activatedPrograms = mutableListOf<BlendProgram>()
    private val blendFeedbacks = mutableMapOf<DeckId, DeckProgramFeedback>()
    private val cancelledProgramDeckLog = mutableListOf<DeckId>()

    fun activatedPrograms(): List<BlendProgram> = synchronized(activatedPrograms) { activatedPrograms.toList() }

    fun cancelledProgramDecks(): List<DeckId> = synchronized(cancelledProgramDeckLog) { cancelledProgramDeckLog.toList() }

    /** Simulates the render side reporting a deck's program feedback (null = no evidence yet). */
    fun setBlendFeedback(deckId: DeckId, feedback: DeckProgramFeedback?) {
        synchronized(blendFeedbacks) {
            if (feedback == null) blendFeedbacks.remove(deckId) else blendFeedbacks[deckId] = feedback
        }
    }

    override fun activateBlendProgram(program: BlendProgram): ProgramActivation {
        if (!blendProgramsSupported) return ProgramActivation.Rejected("fake engine: blend programs disabled")
        synchronized(activatedPrograms) { activatedPrograms.add(program) }
        return ProgramActivation.Activated(program.revision)
    }

    override fun readBlendFeedback(deckId: DeckId): DeckProgramFeedback? =
        synchronized(blendFeedbacks) { blendFeedbacks[deckId] }

    override fun cancelBlendProgram(deckId: DeckId) {
        synchronized(cancelledProgramDeckLog) { cancelledProgramDeckLog.add(deckId) }
    }

    /** Story 5.1: records the call (with the tempo-converted audible target) so seek tests can assert the ring/position flush happened. */
    override fun seekResetDeckPosition(deckId: DeckId, audibleTargetFrame: Long) {
        calls.add("seekResetDeckPosition($deckId, $audibleTargetFrame)")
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
    // Story 5-8: the resolver clears a stale row's BPM tag before re-reading it.
    override fun clearBpmTag(source: AudioSource): Boolean = true
}

private class FakeDetectionPort(
    private val bpm: Float,
    private val key: String?,
    /**
     * review patch (spec: track-tap-loads-stopped, 2026-10-15): artificial detection latency so the
     * load+analysis window — the span `disengageAutoDjIfBothStopped`'s in-flight-load guard protects
     * — is wide enough for a 200 ms transport-sync sweep tick to land mid-window. This makes the
     * "a tap replacing the last live deck must never disengage AUTO MIX" regression deterministic
     * (without it a tagged/instant load resolves faster than a sweep tick and the race never fires).
     * 0 preserves every other test's instant detection.
     */
    private val delayMs: Long = 0L,
) : DetectionPort {
    override fun detectBpm(samples: FloatArray, sampleRate: Int, minBpm: Double, maxBpm: Double): Float {
        if (delayMs > 0L) Thread.sleep(delayMs)
        return bpm
    }
    override fun detectKey(samples: FloatArray, sampleRate: Int): String? = key
    override fun computeBeatGrid(bpm: Float, sampleRate: Int, startFrame: Long): BeatGrid =
        BeatGrid(startFrame = startFrame, intervalFrames = 1000L)
    // Story 5-3: detection-persisted rows must carry a non-null overview so later resolve() calls
    // stay in the cache lane (a waveform-less row would re-escalate under the AC-4 backfill gate).
    override fun computeWaveformOverview(samples: FloatArray, sampleRate: Int): FloatArray =
        floatArrayOf(0.25f, 0.5f, 1f, 0.5f)
}

/**
 * Story 6-1: a [DetectionPort] that also exposes a whole-track structure capture — the behaviour the
 * real `KotlinDetectionPort` now provides via `openStructureCapture` (default port implementations
 * return null, so only a port like this produces a structure pass). Records the thread the capture
 * was opened on so the Story 6-1 controller test can prove the capture executes on the analysis
 * lane, off the tap thread, and feed the decoder's stream through `accept`.
 */
private class StructureRecordingDetectionPort(
    private val bpm: Float,
    private val key: String?,
    private val finishGate: java.util.concurrent.CountDownLatch? = null,
) : DetectionPort {
    @Volatile
    var captureOpenThread: String? = null
        private set

    @Volatile
    var captureAcceptedFrames: Long = 0L
        private set

    override fun detectBpm(samples: FloatArray, sampleRate: Int, minBpm: Double, maxBpm: Double): Float = bpm
    override fun detectKey(samples: FloatArray, sampleRate: Int): String? = key
    override fun computeBeatGrid(bpm: Float, sampleRate: Int, startFrame: Long): BeatGrid =
        BeatGrid(startFrame = startFrame, intervalFrames = 1000L)
    override fun computeWaveformOverview(samples: FloatArray, sampleRate: Int): FloatArray =
        floatArrayOf(0.25f, 0.5f, 1f, 0.5f)

    override fun openStructureCapture(sampleRate: Int): StructureCapture {
        captureOpenThread = Thread.currentThread().name
        return object : StructureCapture {
            override fun accept(chunk: FloatArray, frames: Int) {
                captureAcceptedFrames += frames
            }

            override fun finish(): StructureSignals {
                finishGate?.await(10, java.util.concurrent.TimeUnit.SECONDS)
                return StructureSignals(
                sampleRate = sampleRate,
                envelopeRateHz = 100,
                energyEnvelope = listOf(0.1f, 0.5f, 1f, 0.2f),
                beatPositions = listOf(0L, 24_000L, 48_000L),
                downbeatCandidates = listOf(0L),
            )
            }
        }
    }
}

/**
 * Story 7.4 Task 7: counts every detection-lane entry, so a blend can be proven to run NO new
 * analysis (the picker/analysis/commit gate are out of delivery's scope). Delegates to the same
 * fake the rest of the fixture uses, so behaviour is unchanged.
 */
private class CountingDetectionPort(
    private val delegate: DetectionPort = FakeDetectionPort(128f, "8A"),
) : DetectionPort {
    private val counter = java.util.concurrent.atomic.AtomicInteger(0)

    val calls: Int get() = counter.get()

    override fun detectBpm(samples: FloatArray, sampleRate: Int, minBpm: Double, maxBpm: Double): Float {
        counter.incrementAndGet()
        return delegate.detectBpm(samples, sampleRate, minBpm, maxBpm)
    }

    override fun detectKey(samples: FloatArray, sampleRate: Int): String? {
        counter.incrementAndGet()
        return delegate.detectKey(samples, sampleRate)
    }

    override fun computeBeatGrid(bpm: Float, sampleRate: Int, startFrame: Long): BeatGrid {
        counter.incrementAndGet()
        return delegate.computeBeatGrid(bpm, sampleRate, startFrame)
    }

    override fun computeWaveformOverview(samples: FloatArray, sampleRate: Int): FloatArray? {
        counter.incrementAndGet()
        return delegate.computeWaveformOverview(samples, sampleRate)
    }
}

/**
 * Story 7.4: drives a fake deck's audible position forward like the real master clock, so a
 * committed program's frame targets are genuinely reached inside a test (and the controller's
 * observation loop does not expire on a frozen clock). ~2.5x real time at 48 kHz.
 */
private class FakeClock(
    private val port: FakeAudioEnginePort,
    private val deckId: DeckId,
    private val stepFrames: Long = 1_200L,
    private val everyMs: Long = 10L,
) : AutoCloseable {
    private val running = java.util.concurrent.atomic.AtomicBoolean(true)
    private val thread = Thread {
        while (running.get()) {
            port.setAudiblePosition(deckId, port.audiblePositionFrames(deckId) + stepFrames)
            try {
                Thread.sleep(everyMs)
            } catch (e: InterruptedException) {
                break
            }
        }
    }.apply {
        isDaemon = true
        start()
    }

    override fun close() {
        running.set(false)
        thread.interrupt()
    }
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
            // Mix-patterns: pin the deterministic classic plan so THIS harness's exact-ramp
            // assertions are unaffected by the random pattern rotation (pattern-specific tests
            // inject the pattern they mean explicitly).
            transitionPatternSelector = { ClassicCrossfadePattern },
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
        automationResumeDelayMs: Long = 3_000L,
        /** Story 5.1 review: same backpressure seam as [newController]'s own `sinkCapacityFrames` - unbounded by default (unchanged for every existing caller); a finite value keeps BOTH decks deterministically PLAYING instead of racing to end-of-stream. */
        sinkCapacityFrames: Long = Long.MAX_VALUE,
    ): TwoDeckFixture {
        val decodePort = FakeDecodePort(totalFrames = totalFrames)
        var acceptedFrames = 0L
        val pushFrames: (FloatArray, Int) -> Int = { _, count ->
            if (acceptedFrames >= sinkCapacityFrames) {
                0
            } else {
                acceptedFrames += count
                count
            }
        }
        val deck1 = Deck(decodePort, pushFrames = pushFrames)
        val deck2 = Deck(decodePort, pushFrames = pushFrames)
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
            automationResumeDelayMs = automationResumeDelayMs,
            // Mix-patterns: two-deck fixture also pins classic for its armed-transition tests.
            transitionPatternSelector = { ClassicCrossfadePattern },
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
        /**
         * Story 5.1: same backpressure seam as [newController]'s own `sinkCapacityFrames` — the
         * default (`Long.MAX_VALUE`, unbounded) is UNCHANGED for every existing caller of this
         * fixture; a finite value parks the decode-ahead at ring-full so the deck stays PLAYING
         * deterministically instead of racing to end-of-stream before a test's own assertions run.
         */
        sinkCapacityFrames: Long = Long.MAX_VALUE,
        /** Story 8-7/R5: an injectable sink so the cue-release ordering test can hold the
         *  post-seek publish open and deterministically expose the decode-ahead window. */
        audioEnginePort: FakeAudioEnginePort = FakeAudioEnginePort(),
        /** Story 8-7/R5: optional decoder seam (a paced, non-draining track for the cue-order test). */
        decodePort: DecodePort? = null,
    ): ScheduleFixture {
        val decoderPort = decodePort ?: FakeDecodePort(totalFrames = totalFrames)
        var acceptedFrames = 0L
        val deck = Deck(decoderPort) { _, count ->
            if (acceptedFrames >= sinkCapacityFrames) {
                0
            } else {
                acceptedFrames += count
                count
            }
        }
        val database = inMemoryDatabase()
        val analysisRepository = AnalysisRepository(database)
        val resolver = TrackAnalysisResolver(
            decodePort = decoderPort,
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
            transitionPatternSelector = { ClassicCrossfadePattern },
        )
        return ScheduleFixture(controller, audioEnginePort, deck, database, analysisRepository)
    }

    @Test
    fun `tapping a track transitions MixerState to the correct playing DeckState`() {
        // Tagged so this transport-only test never launches a full-window detection on the shared
        // single-thread analysis lane (sprint-change 2026-09-08: CHUNK_PACING_MS 30 -> 50 makes an
        // abandoned 60s-window analysis hold the lane ~35-40s; tests that don't wait for BPM must
        // not leave one behind to wedge later detection tests).
        val (controller, _, _) = newController(tagExtractor = tagAnalyzedExtractor())

        tapAndPlay(controller, DeckId.DECK_1, trackId = 1L, title = "Track One", source = source("a"))

        val deck = controller.state.value.decks.getValue(DeckId.DECK_1)
        assertEquals("Track One", deck.nowPlayingTitle)
        assertEquals(DeckTransportState.PLAYING, deck.transportState)
    }

    @Test
    fun `play-pause toggling round-trips through MixerState`() {
        // Story 2.20 review fix: the default accept-everything sink lets the whole fake track
        // play out at CPU speed to end-of-stream in milliseconds - by the time this test's SECOND
        // onPlayPause (resume) call runs, the deck's decoder could already be null (natural EOF),
        // making deck.play() a no-op and (correctly, per the new AC-6 guard) not dispatch
        // DeckPlaying - a pre-existing test fragility the old unconditional-dispatch bug had been
        // masking. Same backpressure fix already established elsewhere in this file (see the
        // detection-lane test's identical comment): a small totalFrames + a sink backpressured at
        // half of it keeps the deck genuinely, deterministically PLAYING for this test's duration.
        // Tagged: this transport test never waits for BPM, so it must not leave an analysis on the
        // shared single-thread detection lane behind it (see the first story-2.20 test's comment).
        val (controller, _, _) = newController(totalFrames = 200_000, sinkCapacityFrames = 100_000, tagExtractor = tagAnalyzedExtractor())
        tapAndPlay(controller, DeckId.DECK_1, 1L, "T", source("a"))

        controller.onPlayPause(DeckId.DECK_1)
        assertEquals(DeckTransportState.PAUSED, controller.state.value.decks.getValue(DeckId.DECK_1).transportState)

        controller.onPlayPause(DeckId.DECK_1)
        assertEquals(DeckTransportState.PLAYING, controller.state.value.decks.getValue(DeckId.DECK_1).transportState)
    }

    @Test
    fun `onPlayPause on a deck with nothing loaded is a safe no-op (Story 2_20 AC-6)`() {
        // The new shared transport row is unconditionally visible (unlike the old per-deck
        // TransportRow, which only rendered once a track was loaded), so "Play tapped with
        // nothing loaded" becomes reachable for the first time. deck.play() is already a safe
        // no-op when nothing is loaded (decoder == null) - this proves MixerController.onPlayPause
        // never projects a misleading PLAYING transportState onto MixerState in that case.
        val (controller, _, _) = newController()

        controller.onPlayPause(DeckId.DECK_1)

        assertEquals(DeckTransportState.STOPPED, controller.state.value.decks.getValue(DeckId.DECK_1).transportState)
    }

    @Test
    fun `Story 3_12 - stop pauses the deck, retaining its now-playing identity, transport state, and resolved BPM`() {
        // Tag-sourced BPM lands instantly (no decode-dependent analysis timing at all), and a
        // finite sinkCapacityFrames gives the fake real backpressure so the deck stays
        // deterministically PLAYING (an unbounded sink drains "at CPU speed" straight to
        // end-of-stream in milliseconds - see newController's own KDoc - which would race this
        // test's premise that the deck is still PLAYING when onStop fires).
        val (controller, _, _) = newController(
            totalFrames = 5_000_000,
            sinkCapacityFrames = 10_000L,
            tagExtractor = tagAnalyzedExtractor(),
        )
        tapAndPlay(controller, DeckId.DECK_1, 1L, "T", source("a"))
        waitUntil(timeoutMs = 10_000) { controller.state.value.decks.getValue(DeckId.DECK_1).bpm != null }

        controller.onStop(DeckId.DECK_1)

        // Story 3.12 (AC-3, AD-17): Stop now acts as Pause (resumable) - it never tears the deck
        // down. transportState settles at PAUSED (never STOPPED), and the now-playing identity /
        // resolved BPM / beat grid are all retained exactly as onPlayPause's own pause branch
        // already retains them.
        waitUntil { controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PAUSED }
        val deck = controller.state.value.decks.getValue(DeckId.DECK_1)
        assertEquals(1L, deck.nowPlayingTrackId, "Story 3.12: stop-as-pause must retain the now-playing identity")
        assertEquals("T", deck.nowPlayingTitle)
        assertNotNull(deck.bpm, "Story 3.12: stop-as-pause must retain the resolved BPM")
        assertNotNull(deck.beatGrid, "Story 3.12: stop-as-pause must retain the resolved beat grid")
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
        // short fixture track also bounds the detected path's decode by end-of-stream (~5.9s paced
        // wall-clock at CHUNK_PACING_MS, sprint-change 2026-09-08 bumped 30ms -> 50ms) rather than
        val (controller, _, _) = newController(totalFrames = 48_000 * 10)

        controller.onTrackTap(DeckId.DECK_1, trackId = 1L, title = "Track One", source = source("a"))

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
            transitionPatternSelector = { ClassicCrossfadePattern },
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
        // observable (a handful of 50ms-paced chunks) - long enough to interleave a track switch.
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

        // Wait for track 2's own analysis to genuinely finish - its tag write-back is the only
        // unambiguous completion signal. On the shared single-thread analysis lane (sprint-change
        // 2026-09-08) track 1's stale completion can clear the ANALYZING message BEFORE track 2's
        // analysis has even started, so watching the message alone would let this wait pass early.
        waitUntil(timeoutMs = 5_000) { tagWriter.writes.any { it.first == source("b").uri } }
        // Give any (possibly still in-flight) track-1 analysis a further grace window to land its
        // own write and attempt its (guarded, and therefore ignored) completion dispatch.
        Thread.sleep(300)

        val deck = controller.state.value.decks.getValue(DeckId.DECK_1)
        assertEquals(2L, deck.nowPlayingTrackId, "track 1's stale analysis completion must never revert the now-playing identity back")
        assertEquals("", deck.statusMessage, "track 1's stale analysis completion must never corrupt track 2's own settled status message")
    }

    @Test
    fun `Story 3_12 - a genuine teardown (reset) leaves the deck's state clean even if a cancelled analysis job's completion arrives afterward`() {
        // Cancellation is cooperative (documented limitation, same as Story 2.4's identical
        // caveat): a `detectAndPersist` call already blocking mid-decode when cancel() is called
        // cannot be preemptively interrupted, so its own tag write-back may still land. What IS
        // guaranteed is that MixerState stays clean afterward — `DeckAnalysisFinished` only ever
        // touches `statusMessage` when it still equals `ANALYZING_MESSAGE` (MixerReducer's own
        // guard), and a genuine teardown already cleared it to `""`, so a stale completion
        // arriving late can never corrupt the now-empty deck's state.
        //
        // Story 3.12: `onStop` no longer performs a genuine teardown (it is now Pause-resumable,
        // AC-3) — `onResetDecks` is this test's stand-in for "the deck's identity is genuinely
        // cleared," exercising the identical stale-guard this test was written to cover.
        val tagWriter = FakeTagWriter()
        val (controller, _, _) = newController(totalFrames = 20_000, tagWriter = tagWriter)

        controller.onTrackTap(DeckId.DECK_1, 1L, "T", source("a"))
        waitUntil { controller.state.value.decks.getValue(DeckId.DECK_1).statusMessage == Command.ANALYZING_MESSAGE }

        controller.onResetDecks()
        waitUntil { controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.STOPPED }
        // Give the (possibly still in-flight) cancelled job a full grace window to complete.
        Thread.sleep(500)

        val deck = controller.state.value.decks.getValue(DeckId.DECK_1)
        assertEquals(DeckTransportState.STOPPED, deck.transportState, "a stale analysis completion must never resurrect transport state")
        assertEquals(null, deck.nowPlayingTrackId, "a stale analysis completion must never resurrect the now-playing identity")
        assertEquals("", deck.statusMessage, "a stale analysis completion must never reintroduce a status message after reset cleared it")
        // Story 2.11: the reducer's trackId guard (nowPlayingTrackId is null after reset) must also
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
        waitUntil { controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId == 1L }
        controller.onPlayPause(DeckId.DECK_1)

        waitUntil(timeoutMs = 2_000) { controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId == null }
    }

    @Test
    fun `natural end-of-stream clears the decoded source only once the audible tail drains - edge-triggered, re-arms on re-load (sprint-change 2026-09-09)`() {
        // Fix 3's core contract, driven deterministically: a DrainGate keeps the fake deck PLAYING
        // (always-full ring) until released, so when the decode-ahead finally hits end-of-stream
        // the test already owns the audible position timeline. While the position keeps ADVANCING
        // across transport-sync ticks (the ~2-3s decode-ahead tail still sounding) the source must
        // NOT be cleared; once the position plateaus for two consecutive ticks (tail drained) the
        // source is cleared exactly once; a re-load re-arms the latch for the next episode.
        val decodePort = FakeDecodePort(totalFrames = 480)
        var drain = false
        val deck = Deck(decodePort) { _, count -> if (drain) count else 0 }
        val audioEnginePort = FakeAudioEnginePort()
        val database = inMemoryDatabase()
        val analysisRepository = AnalysisRepository(database)
        val resolver = TrackAnalysisResolver(
            decodePort = decodePort,
            analyzer = Analyzer(FakeDetectionPort(128f, "8A")),
            analysisRepository = analysisRepository,
            tagExtractor = tagAnalyzedExtractor(),
            tagWriter = FakeTagWriter(),
        )
        val controller = MixerController(
            decks = mapOf(DeckId.DECK_1 to deck),
            audioEnginePort = audioEnginePort,
            trackAnalysisResolver = resolver,
            analysisRepository = analysisRepository,
            transitionPatternSelector = { ClassicCrossfadePattern },
        )
        val trackId = insertTrack(database, "file:///eos.wav")

        controller.start()
        controller.onTrackTap(DeckId.DECK_1, trackId, "Tiny", source("eos"))
        waitUntil { controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId == trackId }
        controller.onPlayPause(DeckId.DECK_1)
        waitUntil { deck.transportState == DeckTransportState.PLAYING }
        // Hold the loaded deck PLAYING past at least one transport-sync tick so the loop observes
        // the not-at-end-of-stream state and RESETS the latch (the load itself lasts only
        // milliseconds - a drain fired immediately would race the 200ms tick cadence and the latch
        // could still carry a stale clear from the startup empty-deck sweep).
        Thread.sleep(600)
        audioEnginePort.setAudiblePosition(DeckId.DECK_1, 100_000L)
        // The load's own clear already ran; reset so we count only the sweep's clear below.
        audioEnginePort.resetRecording()

        // Release the deck into natural EOS but keep the audible position ADVANCING - consecutive
        // sync ticks must never see two equal readings, so the clear must NOT fire on the edge.
        drain = true
        var audible = 100_001L
        val rampEnd = System.currentTimeMillis() + 1_500
        while (System.currentTimeMillis() < rampEnd) {
            audioEnginePort.setAudiblePosition(DeckId.DECK_1, audible++)
            Thread.sleep(5)
        }
        assertTrue(
            audioEnginePort.recordedCalls().none { it == "clearDecodedTrackSource(DECK_1)" },
            "must not clear on the EOS edge while the audible tail is still advancing",
        )

        // The tail finally goes silent: hold the position steady and wait for the two-tick plateau.
        audioEnginePort.resetRecording()
        audioEnginePort.setAudiblePosition(DeckId.DECK_1, audible)
        waitUntil(timeoutMs = 5_000) {
            audioEnginePort.recordedCalls().any { it == "clearDecodedTrackSource(DECK_1)" }
        }
        assertEquals(
            1,
            audioEnginePort.recordedCalls().count { it == "clearDecodedTrackSource(DECK_1)" },
            "edge-triggered: exactly one clear per natural-end episode",
        )
        assertFalse(
            audioEnginePort.activeDecks().contains(DeckId.DECK_1),
            "the drained dead deck must be un-engaged from the render graph",
        )

        // A fresh load re-arms the latch: the second natural end clears again.
        drain = false
        controller.onTrackTap(DeckId.DECK_1, trackId, "Tiny", source("eos"))
        waitUntil { controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId == trackId }
        controller.onPlayPause(DeckId.DECK_1)
        waitUntil { deck.transportState == DeckTransportState.PLAYING }
        // Same reset guarantee as the first episode: keep the re-loaded deck PLAYING past a sync
        // tick so the latch re-arms (cleared -> false) BEFORE the drain fires the second EOS.
        Thread.sleep(600)
        audioEnginePort.setAudiblePosition(DeckId.DECK_1, 200_000L)
        audioEnginePort.resetRecording()
        drain = true
        Thread.sleep(700)
        waitUntil(timeoutMs = 5_000) {
            audioEnginePort.recordedCalls().any { it == "clearDecodedTrackSource(DECK_1)" }
        }
        assertEquals(
            1,
            audioEnginePort.recordedCalls().count { it == "clearDecodedTrackSource(DECK_1)" },
            "the latch re-arms on a re-load",
        )
    }

    @Test
    fun `a STOPPED armed deck with a decoded source is never blanket-cleared by the natural-EOS sweep (sprint-change 2026-09-09)`() {
        // Fix 3's "never blanket-clear on STOPPED" guard: an armed transition holds the freed deck
        // STOPPED but with an intentional decoded source (decoder present -> isAtEndOfStream
        // false). Letting transport-sync ticks run over that state must not add a single extra
        // clear for the held deck.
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
            fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.containsKey(DeckId.DECK_2) == true
        }
        assertEquals(
            DeckTransportState.STOPPED,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState,
            "the armed candidate must be held stopped",
        )
        val clearsForDeck2 = fx.audioEnginePort.recordedCalls().count { it == "clearDecodedTrackSource(DECK_2)" }
        // A few sync ticks over the armed-stopped state must not add any sweep clear.
        Thread.sleep(700)
        assertEquals(
            clearsForDeck2,
            fx.audioEnginePort.recordedCalls().count { it == "clearDecodedTrackSource(DECK_2)" },
            "the natural-EOS sweep must never clear a STOPPED but intentionally-loaded armed deck",
        )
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
    fun `onEqChanged publishes the recomputed coefficients for that one deck only - Story 2-19 AC-5`() {
        val fx = newScheduleController()

        fx.controller.onEqChanged(DeckId.DECK_1, EqBand.BASS, 0.9f)

        val published = fx.audioEnginePort.lastPublishedSnapshot?.eqCoefficients
        val expectedBass = EqCurve.coefficientsFor(EqState(bass = 0.9f), 48_000).bass
        assertEquals(expectedBass, published?.get(DeckId.DECK_1)?.bass)
        // Mid/treble stay at their own flat default (0.5f) - only bass changed.
        assertEquals(EqCurve.coefficientsFor(EqState(), 48_000).mid, published?.get(DeckId.DECK_1)?.mid)
        assertFalse(
            published?.containsKey(DeckId.DECK_2) == true,
            "a deck never touched must have no published entry - render side defaults it to flat/identity",
        )
    }

    @Test
    fun `restoring a session with non-flat EQ on both decks publishes both decks' coefficients - Story 2-19 AC-5`() {
        val fx = newScheduleController()

        fx.controller.restoreSession(
            SessionSnapshot(
                mixerState = MixerState(
                    decks = mapOf(
                        DeckId.DECK_1 to DeckState(id = DeckId.DECK_1, eq = EqState(bass = 0.1f, mid = 0.5f, treble = 0.9f)),
                        DeckId.DECK_2 to DeckState(id = DeckId.DECK_2, eq = EqState(bass = 0.8f, mid = 0.5f, treble = 0.2f)),
                    ),
                ),
                epochProgress = EpochProgress(currentTrackId = null, timeInCurrentTrackMs = 0L),
            ),
        )

        val published = fx.audioEnginePort.lastPublishedSnapshot?.eqCoefficients
        assertEquals(
            EqCurve.coefficientsFor(EqState(bass = 0.1f, mid = 0.5f, treble = 0.9f), 48_000),
            published?.get(DeckId.DECK_1),
        )
        assertEquals(
            EqCurve.coefficientsFor(EqState(bass = 0.8f, mid = 0.5f, treble = 0.2f), 48_000),
            published?.get(DeckId.DECK_2),
        )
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
    fun `onMasterVolumeChanged publishes the new value to the audio engine - Story 2-18 AC-1-AC-5`() {
        val fx = newScheduleController()

        fx.controller.onMasterVolumeChanged(0.6f)

        assertEquals(0.6f, fx.audioEnginePort.lastPublishedSnapshot?.masterVolume)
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
        // The loaded track is tagged so this timer test never enqueues a detection on the shared
        // analysis lane - it only cares that the AIO timers are cancelled, never about BPM/grid.
        val (controller, _, _) = newController(automationResumeDelayMs = 150L, tagExtractor = tagAnalyzedExtractor())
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

    // --- Story 5.13 (AD-25): the jog nudge's audible rate-bend commit (AC-1/AC-3/AC-5/AC-6/AC-7) ---

    /**
     * The default `tapTagExtractor` (`tagAnalyzedExtractor`) tags the deck with bpm=128, so
     * [JogBendMath.beatIntervalFrames] resolves one beat to `BeatGrid.fromBpm(128, 48_000)` =
     * 22 500 frames and one nudge's net shift to 22 500 / 8 = 2 812 frames.
     */
    @Test
    fun `a forward jog nudge commits a beat-derived rate-bend anchored at the true audible position (AC-1, AC-3)`() {
        val fx = newMixCycleController()
        val id = insertTrack(fx.database, "file:///p.wav")
        tapAndPlay(fx.controller, DeckId.DECK_1, id, "P", source("p"))
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 45_000L)

        fx.controller.onJogNudge(DeckId.DECK_1, 0.1f)

        val bend = fx.audioEnginePort.lastPublishedSnapshot!!.jogBends.getValue(DeckId.DECK_1)
        assertEquals(45_000L, bend.startFrame, "the bend must anchor to the render-side audible position, never Deck.positionFrames")
        assertEquals(22_500L, bend.durationFrames, "the window is one beat")
        assertEquals(2_812L, bend.netShiftFrames, "(+) nudge -> forward (positive) one-eighth beat")
        // AC-2: phase-only - the committed tempo and TEMPO automation are untouched.
        val deck = fx.controller.state.value.decks.getValue(DeckId.DECK_1)
        assertFloatEquals(1.0f, deck.tempo)
        assertEquals(false, deck.automationEngaged.getValue(ControlId.TEMPO))
    }

    @Test
    fun `a backward jog nudge commits a negative net shift of the same magnitude (AC-1)`() {
        val fx = newMixCycleController()
        val id = insertTrack(fx.database, "file:///p.wav")
        tapAndPlay(fx.controller, DeckId.DECK_1, id, "P", source("p"))
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 12_345L)

        fx.controller.onJogNudge(DeckId.DECK_1, -0.1f)

        val bend = fx.audioEnginePort.lastPublishedSnapshot!!.jogBends.getValue(DeckId.DECK_1)
        assertEquals(12_345L, bend.startFrame)
        assertEquals(-2_812L, bend.netShiftFrames, "(-) nudge -> backward (negative) one-eighth beat")
    }

    @Test
    fun `the per-phase-window ledger clamps the requested shift to plus-or-minus one beat (AC-6)`() {
        val fx = newMixCycleController()
        val id = insertTrack(fx.database, "file:///p.wav")
        tapAndPlay(fx.controller, DeckId.DECK_1, id, "P", source("p"))

        // Advance the render-side audible position past each bend's window before the next nudge so
        // the carry is zero between nudges (review patch, 5.13: a re-anchor before the prior window
        // elapses folds the prior bend's unrealized remainder into the new one). The LEDGER, which
        // is what AC-6 clamps, is unaffected by elapsed time - it only resets on a PHASE resume.
        var audible = 0L
        val beat = 22_500L
        repeat(8) {
            fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, audible)
            fx.controller.onJogNudge(DeckId.DECK_1, 0.1f)
            audible += beat
        }
        // 8 forward nudges accumulate 8 * 2812 = 22 496 frames of the 22 500-frame cap; a 9th asks
        // for another 2 812 but is clamped to the remaining 4 frames of headroom (never overshooting).
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, audible)
        fx.controller.onJogNudge(DeckId.DECK_1, 0.1f)

        assertEquals(4L, fx.audioEnginePort.lastPublishedSnapshot!!.jogBends.getValue(DeckId.DECK_1).netShiftFrames,
            "the 9th nudge must be clamped to the +one-beat cap's remaining headroom")

        // Once at the cap a further nudge is a complete no-op - the published entry does not change.
        fx.controller.onJogNudge(DeckId.DECK_1, 0.1f)
        assertEquals(4L, fx.audioEnginePort.lastPublishedSnapshot!!.jogBends.getValue(DeckId.DECK_1).netShiftFrames)
    }

    @Test
    fun `pausing the deck revokes the bend so no stale bend can fire on unpause (AC-7)`() {
        val fx = newMixCycleController()
        val id = insertTrack(fx.database, "file:///p.wav")
        tapAndPlay(fx.controller, DeckId.DECK_1, id, "P", source("p"))
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 5_000L)
        fx.controller.onJogNudge(DeckId.DECK_1, 0.1f)
        assertEquals(true, fx.audioEnginePort.lastPublishedSnapshot!!.jogBends.containsKey(DeckId.DECK_1))

        fx.controller.onPlayPause(DeckId.DECK_1)
        waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState != DeckTransportState.PLAYING }

        assertEquals(false, fx.audioEnginePort.lastPublishedSnapshot?.jogBends?.containsKey(DeckId.DECK_1) == true,
            "a paused deck must carry no live bend (AC-7)")
    }

    @Test
    fun `the PHASE resume window resets the ledger and revokes the bend (AC-6, AC-7)`() {
        val fx = newMixCycleController(automationResumeDelayMs = 50L)
        val id = insertTrack(fx.database, "file:///p.wav")
        tapAndPlay(fx.controller, DeckId.DECK_1, id, "P", source("p"))

        // Advance the audible position past each window so the carry stays zero between nudges
        // (review patch, 5.13); the ledger clamp this test checks is time-independent.
        var audible = 0L
        val beat = 22_500L
        repeat(8) {
            fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, audible)
            fx.controller.onJogNudge(DeckId.DECK_1, 0.1f)
            audible += beat
        }
        waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).automationEngaged.getValue(ControlId.PHASE) }
        assertEquals(false, fx.audioEnginePort.lastPublishedSnapshot?.jogBends?.containsKey(DeckId.DECK_1) == true,
            "resume must revoke the (by-now inactive) bend entry")

        // The ledger reset to zero: a fresh burst re-clamps with the SAME headroom (22 500 - 8*2812
        // = 4) - had it carried over the pre-resume accumulation, the 2nd of these would already be
        // a no-op at the cap.
        repeat(8) {
            fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, audible)
            fx.controller.onJogNudge(DeckId.DECK_1, 0.1f)
            audible += beat
        }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, audible)
        fx.controller.onJogNudge(DeckId.DECK_1, 0.1f)
        assertEquals(4L, fx.audioEnginePort.lastPublishedSnapshot!!.jogBends.getValue(DeckId.DECK_1).netShiftFrames)
    }

    /**
     * Review patch, 5.13 (decision: carry): a re-anchor that lands at the very start of the prior
     * bend's window has realized almost none of its net shift, so the new bend must fold the prior
     * bend's unrealized remainder into its own net shift - otherwise a rapid tap-and-hold would
     * repeatedly abandon unrealized shift and the nudge would feel weak/fade.
     */
    @Test
    fun `a re-anchor before the prior window elapses carries the prior bend's unrealized remainder (AC-1)`() {
        val fx = newMixCycleController()
        val id = insertTrack(fx.database, "file:///p.wav")
        tapAndPlay(fx.controller, DeckId.DECK_1, id, "P", source("p"))
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 10_000L)

        fx.controller.onJogNudge(DeckId.DECK_1, 0.1f)
        val first = fx.audioEnginePort.lastPublishedSnapshot!!.jogBends.getValue(DeckId.DECK_1)
        assertEquals(10_000L, first.startFrame)
        assertEquals(2_812L, first.netShiftFrames, "first nudge: no prior bend -> no carry")

        // Second nudge at the very START of the first window (s=0 -> the full 2 812-frame shift is
        // still unrealized) folds that remainder in, so the re-anchored net shift is 2 812 + 2 812.
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 10_000L)
        fx.controller.onJogNudge(DeckId.DECK_1, 0.1f)
        val second = fx.audioEnginePort.lastPublishedSnapshot!!.jogBends.getValue(DeckId.DECK_1)
        assertEquals(10_000L, second.startFrame, "the re-anchor is anchored at the (unchanged) audible position")
        assertEquals(5_624L, second.netShiftFrames,
            "carry (full prior 2 812) + the new 2 812 step = 5 624")

        // Third nudge mid-window: at s=0.5 the prior bend (net shift 5 624) is half realized, so its
        // remainder is 2 812; + the 2 812 step = 5 624.
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 10_000L + 11_250L)
        fx.controller.onJogNudge(DeckId.DECK_1, 0.1f)
        val third = fx.audioEnginePort.lastPublishedSnapshot!!.jogBends.getValue(DeckId.DECK_1)
        assertEquals(5_624L, third.netShiftFrames,
            "carry (half of prior 5 624 = 2 812) + the new 2 812 step = 5 624")
    }

    @Test
    fun `a jog nudge commits no bend when the deck has a now-playing track but no beat reference (AC-5)`() {
        // No tag, and a waveform-bearing cache row whose bpm/grid are both null is trusted verbatim
        // by the resolver (no re-detection) - so the playing deck lands with neither a grid nor a BPM.
        val fx = newMixCycleController(tapTagExtractor = FakeTagExtractor(TagReadResult.Ok(null)))
        val id = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, id, bpm = null, key = null, grid = null)
        tapAndPlay(fx.controller, DeckId.DECK_1, id, "P", source("p"))
        assertEquals(null, fx.controller.state.value.decks.getValue(DeckId.DECK_1).bpm, "precondition: no BPM reference")

        fx.controller.onJogNudge(DeckId.DECK_1, 0.1f)

        assertEquals(false, fx.audioEnginePort.lastPublishedSnapshot?.jogBends?.containsKey(DeckId.DECK_1) == true,
            "no beat reference -> no bend committed (fail-closed, AC-5)")
        // The control path still ran - the phase nudge is unchanged (AC-2).
        assertFloatEquals(0.1f, fx.controller.state.value.decks.getValue(DeckId.DECK_1).jogPhaseOffset)
    }

    @Test
    fun `a jog nudge on an empty deck commits no bend (AC-5)`() {
        val fx = newMixCycleController()
        fx.controller.onJogNudge(DeckId.DECK_1, 0.1f)
        assertEquals(false, fx.audioEnginePort.lastPublishedSnapshot?.jogBends?.containsKey(DeckId.DECK_1) == true,
            "no now-playing track -> no bend")
    }

    @Test
    fun `onSeekRequested repositions the deck and flushes the render-side position (Story 5_1)`() {
        // Bounded sink capacity (same seam newController's own tests use) - keeps the deck
        // deterministically PLAYING instead of racing to end-of-stream before onSeekRequested runs.
        // tagAnalyzedExtractor (Story 5.1 review): a tag hit takes the Instant path - onTrackTap
        // never queues a background detection job onto the shared single-thread
        // ANALYSIS_DISPATCHER, so this test can never starve/delay other tests sharing that lane.
        val (controller, deck, _) = newController(sinkCapacityFrames = 10_000L, tagExtractor = tagAnalyzedExtractor())
        // load-stopped (spec: track-tap-loads-stopped, 2026-10-15): onSeekRequested is gated on a
        // PLAYING/PAUSED deck, so a tap alone (STOPPED) would no-op the seek — start it explicitly
        // (tapAndPlay lands the deck PLAYING), then PAUSE it. A paused deck is seekable (the gate
        // accepts PLAYING or PAUSED) and repositions DETERMINISTICALLY: seekTo only resumes the
        // decode-ahead for a PLAYING deck, so `positionFrames` stays exactly at the target instead
        // of racing the resumed decode-ahead past it (the previous PLAYING form won that race only
        // by timing luck).
        tapAndPlay(controller, DeckId.DECK_1, 1L, "T", source("a"))
        controller.onPlayPause(DeckId.DECK_1)
        waitUntil(timeoutMs = 8_000) {
            controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PAUSED
        }

        controller.onSeekRequested(DeckId.DECK_1, 200_000L)

        assertEquals(200_000L, deck.positionFrames, "the real Deck must be repositioned to the requested frame")
        // Story 5.1 review: a ring-full-parked deck's decode-ahead thread never reaches EOS on
        // its own - explicitly stop it so this test doesn't leave a permanently-spinning daemon
        // thread behind for the rest of the suite (the ANALYSIS_DISPATCHER-contention regression
        // this exact leak caused, found via `git stash` bisection during this story's own review).
        deck.stop()
    }

    @Test
    fun `onSeekRequested calls seekResetDeckPosition on the audio engine for the correct deck (Story 5_1)`() {
        // tagAnalyzedExtractor (Story 5.1 review): see the sibling test above for why this must
        // never let onTrackTap queue a background analysis job.
        val fx = newScheduleController(sinkCapacityFrames = 10_000L, tagExtractor = tagAnalyzedExtractor())
        // load-stopped (spec: track-tap-loads-stopped, 2026-10-15): onSeekRequested is gated on a
        // PLAYING/PAUSED deck, so a tap alone (STOPPED) would no-op the seek — start it explicitly.
        tapAndPlay(fx.controller, DeckId.DECK_1, 1L, "T", source("a"))
        fx.audioEnginePort.resetRecording()

        fx.controller.onSeekRequested(DeckId.DECK_1, 50_000L)

        assertTrue(
            fx.audioEnginePort.recordedCalls().contains("seekResetDeckPosition(${DeckId.DECK_1}, 50000)"),
            "onSeekRequested must flush this deck's ring/audible position via the audio engine port, converted through the deck's identity (1.0) tempo",
        )
        // Story 5.1 review: same cleanup as the sibling test above - never leave a ring-full-parked
        // decode-ahead thread spinning past this test's own scope.
        fx.deck.stop()
    }

    @Test
    fun `onSeekRequested is a no-op when nothing is loaded on the deck (Story 5_1)`() {
        val (controller, deck, _) = newController()

        controller.onSeekRequested(DeckId.DECK_1, 1_000L)

        assertEquals(0L, deck.positionFrames, "an empty deck must never be seeked")
    }

    @Test
    fun `onSeekRequested never touches the OTHER deck's loaded candidate (Story 5_1 post-ship regression)`() {
        // Regression test for a real on-device report ("the next track doesn't load ready for
        // mix" after seeking): an earlier fix called interruptArmedTransition() then, if auto-DJ
        // was engaged, unconditionally discarded whatever was already loaded on the OTHER deck
        // and forced a brand-new pick from scratch - meaning a fully-loaded/primed candidate got
        // thrown away on every single seek. This asserts the corrected behavior: seeking DECK_1
        // must never dispatch DeckStopped / clear the decoded source / touch anything on DECK_2,
        // whether or not auto-DJ is engaged.
        val fx = newTwoDeckController(sinkCapacityFrames = 20_000L, tagExtractor = tagAnalyzedExtractor())
        fx.controller.onTrackTap(DeckId.DECK_1, 1L, "Track One", source("a"))
        fx.controller.onTrackTap(DeckId.DECK_2, 2L, "Track Two", source("b"))
        Thread.sleep(100)
        val deck2BeforeSeek = fx.controller.state.value.decks.getValue(DeckId.DECK_2)
        assertEquals(2L, deck2BeforeSeek.nowPlayingTrackId, "precondition: DECK_2 has a track loaded")

        fx.controller.onAutoDjEngagedChanged(true)
        fx.audioEnginePort.resetRecording()

        fx.controller.onSeekRequested(DeckId.DECK_1, 100_000L)

        val deck2AfterSeek = fx.controller.state.value.decks.getValue(DeckId.DECK_2)
        assertEquals(
            deck2BeforeSeek.nowPlayingTrackId,
            deck2AfterSeek.nowPlayingTrackId,
            "seeking DECK_1 must never discard DECK_2's already-loaded candidate",
        )
        assertEquals(
            deck2BeforeSeek.transportState,
            deck2AfterSeek.transportState,
            "seeking DECK_1 must never change DECK_2's transport state",
        )
        assertFalse(
            fx.audioEnginePort.recordedCalls().any { it.contains("clearDecodedTrackSource(${DeckId.DECK_2})") },
            "seeking DECK_1 must never clear DECK_2's decoded source",
        )
    }

    @Test
    fun `Story 5_11 - onStartStop stops a PLAYING deck and starts it again from PAUSED`() {
        // Tag-sourced BPM + bounded sink (same rationale as the Story 3.12 test): keeps the deck
        // deterministically PLAYING instead of racing to end-of-stream before onStartStop runs.
        val (controller, deck, _) = newController(
            totalFrames = 5_000_000,
            sinkCapacityFrames = 10_000L,
            tagExtractor = tagAnalyzedExtractor(),
        )
        tapAndPlay(controller, DeckId.DECK_1, 1L, "T", source("a"))

        controller.onStartStop(DeckId.DECK_1)
        waitUntil { controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PAUSED }
        assertEquals(
            1L,
            controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId,
            "START/STOP's stop path is Story 3.12 stop-as-pause — the deck must stay loaded and resumable",
        )

        controller.onStartStop(DeckId.DECK_1)
        waitUntil { controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING }
        // Story 5.1 review pattern: never leave a ring-full-parked decode-ahead thread running
        // past this test's scope (same discipline the seek tests enforce).
        deck.stop()
    }

    @Test
    fun `Story 5_11 - onStartStop on a deck with nothing loaded is a safe no-op`() {
        // Mirrors onPlayPause's own AC-6 guarantee (Story 2.20): the per-deck START/STOP button is
        // visible-but-disabled when nothing is loaded (AC-1), and even if still invoked it must
        // never project a misleading PLAYING state onto MixerState.
        val (controller, _, _) = newController()

        controller.onStartStop(DeckId.DECK_1)

        assertEquals(DeckTransportState.STOPPED, controller.state.value.decks.getValue(DeckId.DECK_1).transportState)
    }

    @Test
    fun `Story 5_11 - CUE press-and-hold plays from the cue point and release returns and stops (AC-6)`() {
        // Press with the deck PAUSED (via stop-as-pause) so the "press starts" half is meaningful:
        // press must PLAY from cuePointFrames (0 = track start), release must seek back and pause.
        val fx = newScheduleController(sinkCapacityFrames = 10_000L, tagExtractor = tagAnalyzedExtractor())
        tapAndPlay(fx.controller, DeckId.DECK_1, 1L, "T", source("a"))
        fx.controller.onStop(DeckId.DECK_1)
        waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PAUSED }
        fx.audioEnginePort.resetRecording()

        fx.controller.onCuePressed(DeckId.DECK_1)

        val deckPressed = fx.controller.state.value.decks.getValue(DeckId.DECK_1)
        waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING }
        assertEquals(0L, deckPressed.cuePointFrames, "this story ships cuePointFrames at its default 0 = track start (AC-2)")
        // Press order is play-then-seek (`MixerController.onCuePressed` runs onPlayPause BEFORE
        // seekDeckToFrame), so onPlayPause lands the deck PLAYING first and the resumed
        // decode-ahead has already advanced past the cue point by the time PLAYING is observable.
        // A literal `positionFrames == 0` assert here is therefore NOT a property of the shipped
        // behaviour — it was a race that failed whole-suite runs consistently (observed 12_288 =
        // 3 x Deck.CHUNK_FRAMES; green in isolation). The reposition is proven DETERMINISTICALLY by
        // the seek-reset call-log assert below, and the live position is proven on the release half
        // (release pauses the deck, so the exact cue frame is stable there).
        assertEquals(true, fx.controller.state.value.decks.getValue(DeckId.DECK_1).cueHeld, "press must light the CUE engaged projection")
        assertTrue(
            fx.audioEnginePort.recordedCalls().contains("seekResetDeckPosition(${DeckId.DECK_1}, 0)"),
            "press must flush this deck's ring/audible position to the cue point, converted through tempo (1.0) - " +
                "this call is the deterministic proof of the reposition (the live positionFrames races the decode-ahead)",
        )

        fx.controller.onCueReleased(DeckId.DECK_1)

        waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PAUSED }
        assertEquals(0L, fx.deck.positionFrames, "release must return the deck to the cue point")
        assertEquals(false, fx.controller.state.value.decks.getValue(DeckId.DECK_1).cueHeld, "release must clear the CUE engaged projection")
        fx.deck.stop()
    }

    @Test
    fun `Story 5_11 - a repeated CUE tap nets to the cue point paused with no cueHeld leakage (AC-6)`() {
        val fx = newScheduleController(sinkCapacityFrames = 10_000L, tagExtractor = tagAnalyzedExtractor())
        tapAndPlay(fx.controller, DeckId.DECK_1, 1L, "T", source("a"))

        fx.controller.onCuePressed(DeckId.DECK_1)
        fx.controller.onCueReleased(DeckId.DECK_1)

        // Release pauses FIRST and then seeks (Story 8-7/R5), so a PAUSED deck is repositioned and
        // its decode-ahead is not restarted: the rest position is exactly the cue deterministically
        // (no post-seek decode-ahead window).
        waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PAUSED }
        val deck = fx.controller.state.value.decks.getValue(DeckId.DECK_1)
        assertEquals(DeckTransportState.PAUSED, deck.transportState, "a full cue tap must net to stopped-at-cue (stop-as-pause)")
        assertEquals(0L, fx.deck.positionFrames, "a full cue tap must leave the deck at the cue point")
        assertEquals(false, deck.cueHeld, "the transient hold flag must never leak past the release")
        fx.deck.stop()
    }

    @Test
    fun `Story 5_11 - CUE release pauses before the seek so the deck rests exactly at the cue`() {
        // Deterministic reproduction of the structural ordering race: the release's post-seek
        // publish is held open (a slow scheduler tick) while the deck is still PLAYING, so the
        // decode-ahead advances exactly as it did in the aggregate run (observed 12_288 =
        // 3 x CHUNK_FRAMES). If the release seeks BEFORE pausing, the pause then freezes the deck
        // on that advanced frame; pause-then-seek leaves a PAUSED deck where Deck.seekTo does not
        // restart the decode-ahead, so the rest position is exactly the cue.
        val released = java.util.concurrent.CountDownLatch(1)
        val armed = java.util.concurrent.atomic.AtomicBoolean(false)
        val port = object : FakeAudioEnginePort() {
            override fun publish(snapshot: RenderSnapshot) {
                if (armed.compareAndSet(true, false)) {
                    val releaser = Thread {
                        Thread.sleep(250L)
                        released.countDown()
                    }
                    releaser.isDaemon = true
                    releaser.start()
                    released.await(2, java.util.concurrent.TimeUnit.SECONDS)
                }
                super.publish(snapshot)
            }
        }
        val slowDecoder = object : DecodePort {
            override fun canDecode(source: AudioSource): Boolean = true
            override fun openDecoder(source: AudioSource): TrackDecoder =
                SlowEndingDecoder(totalFrames = 48_000_000, sleepMs = 2L)
        }
        val fx = newScheduleController(
            sinkCapacityFrames = Long.MAX_VALUE,
            audioEnginePort = port,
            decodePort = slowDecoder,
            tagExtractor = tagAnalyzedExtractor(),
        )
        tapAndPlay(fx.controller, DeckId.DECK_1, 1L, "T", source("a"))
        waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING }
        fx.controller.onCuePressed(DeckId.DECK_1)
        waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING }

        armed.set(true)
        fx.controller.onCueReleased(DeckId.DECK_1)

        waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PAUSED }
        assertEquals(
            0L,
            fx.deck.positionFrames,
            "release must leave the deck resting exactly at the cue (cuePointFrames = 0), deterministically",
        )
        fx.deck.stop()
    }

    @Test
    fun `Story 5_11 - CUE never moves tempo or BPM and never mutates automation-engaged flags (AD-4)`() {
        val (controller, deck, _) = newController(sinkCapacityFrames = 10_000L, tagExtractor = tagAnalyzedExtractor())
        tapAndPlay(controller, DeckId.DECK_1, 1L, "T", source("a"))
        waitUntil { controller.state.value.decks.getValue(DeckId.DECK_1).bpm != null }
        controller.onStop(DeckId.DECK_1)
        waitUntil { controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PAUSED }

        controller.onCuePressed(DeckId.DECK_1)
        controller.onCueReleased(DeckId.DECK_1)

        val deckState = controller.state.value.decks.getValue(DeckId.DECK_1)
        assertFloatEquals(1.0f, deckState.tempo)
        assertEquals(128f, deckState.bpm, "CUE must never change the resolved BPM")
        for (control in ControlId.entries) {
            assertEquals(
                false,
                deckState.automationEngaged.getValue(control),
                "CUE must never engage or clear any automation-engaged flag (got $control)",
            )
        }
        deck.stop()
    }

    @Test
    fun `Story 5_11 - CUE press and release never touch the OTHER deck (deck-scoped)`() {
        val fx = newTwoDeckController(sinkCapacityFrames = 20_000L, tagExtractor = tagAnalyzedExtractor())
        tapAndPlay(fx.controller, DeckId.DECK_1, 1L, "Track One", source("a"))
        tapAndPlay(fx.controller, DeckId.DECK_2, 2L, "Track Two", source("b"))
        val deck2Before = fx.controller.state.value.decks.getValue(DeckId.DECK_2)
        // Story 5.1 review pattern: let both decks' load commits fully settle so the recording
        // starts clean (a load's own DECK_2 calls can otherwise still be in-flight off-thread).
        Thread.sleep(100)
        fx.audioEnginePort.resetRecording()

        fx.controller.onCuePressed(DeckId.DECK_1)
        fx.controller.onCueReleased(DeckId.DECK_1)

        val deck2After = fx.controller.state.value.decks.getValue(DeckId.DECK_2)
        assertEquals(deck2Before.nowPlayingTrackId, deck2After.nowPlayingTrackId, "cueing DECK_1 must never change DECK_2's loaded track")
        assertEquals(deck2Before.transportState, deck2After.transportState, "cueing DECK_1 must never change DECK_2's transport state")
        // Same routing invariant the Story 5_1 seek test asserts: cueing DECK_1 must never route
        // ANY of the operations that would actually disturb DECK_2's own decoded source/position
        // (a DECK_2 unpause left over from DECK_2's own load is not a routing violation).
        assertFalse(
            fx.audioEnginePort.recordedCalls().any { it.contains("seekResetDeckPosition(${DeckId.DECK_2}") },
            "cueing DECK_1 must never reposition DECK_2's ring (got ${fx.audioEnginePort.recordedCalls()})",
        )
        assertFalse(
            fx.audioEnginePort.recordedCalls().any { it.contains("clearDecodedTrackSource(${DeckId.DECK_2})") },
            "cueing DECK_1 must never clear DECK_2's decoded source",
        )
        assertFalse(
            fx.audioEnginePort.recordedCalls().any { it.contains("setDecodedSourcePaused(${DeckId.DECK_2}, true)") },
            "cueing DECK_1 must never pause DECK_2",
        )
        fx.controller.onStop(DeckId.DECK_1); fx.controller.onStop(DeckId.DECK_2)
    }

    @Test
    fun `Story 5_11 - CUE press on a deck with nothing loaded is a safe no-op`() {
        val fx = newScheduleController()

        fx.controller.onCuePressed(DeckId.DECK_1)

        val deck = fx.controller.state.value.decks.getValue(DeckId.DECK_1)
        assertEquals(DeckTransportState.STOPPED, deck.transportState, "an empty deck must never be started by CUE")
        assertEquals(false, deck.cueHeld, "an empty deck must not light the CUE engaged projection")
        assertTrue(
            fx.audioEnginePort.recordedCalls().none { it.contains("seekResetDeckPosition") },
            "an empty deck must never be seeked",
        )

        fx.controller.onCueReleased(DeckId.DECK_1)
        assertEquals(false, fx.controller.state.value.decks.getValue(DeckId.DECK_1).cueHeld)
    }

    @Test
    fun `Story 5_11 - onStartStop never touches the OTHER deck (deck-scoped, review P-7)`() {
        val fx = newTwoDeckController(sinkCapacityFrames = 20_000L, tagExtractor = tagAnalyzedExtractor())
        tapAndPlay(fx.controller, DeckId.DECK_1, 1L, "Track One", source("a"))
        tapAndPlay(fx.controller, DeckId.DECK_2, 2L, "Track Two", source("b"))
        val deck2Before = fx.controller.state.value.decks.getValue(DeckId.DECK_2)
        Thread.sleep(100)
        fx.audioEnginePort.resetRecording()

        fx.controller.onStartStop(DeckId.DECK_1)
        waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PAUSED }

        val deck2After = fx.controller.state.value.decks.getValue(DeckId.DECK_2)
        assertEquals(
            deck2Before.nowPlayingTrackId,
            deck2After.nowPlayingTrackId,
            "starting/stopping DECK_1 must never change DECK_2's loaded track",
        )
        assertEquals(
            DeckTransportState.PLAYING,
            deck2After.transportState,
            "starting/stopping DECK_1 must never stop DECK_2",
        )
        assertFalse(
            fx.audioEnginePort.recordedCalls().any {
                it.contains("clearDecodedTrackSource(${DeckId.DECK_2})") ||
                    it.contains("setDecodedSourcePaused(${DeckId.DECK_2}, true)")
            },
            "per-deck START/STOP must never route to the OTHER deck's decoded source (got ${fx.audioEnginePort.recordedCalls()})",
        )

        fx.controller.onStartStop(DeckId.DECK_1)
        waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING }
        assertEquals(
            DeckTransportState.PLAYING,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState,
            "the toggled deck alone must resume; DECK_2's state is untouched by either toggle direction",
        )
        fx.controller.onStop(DeckId.DECK_1); fx.controller.onStop(DeckId.DECK_2)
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
    fun `onCrossfaderChanged publishes the computed equal-power gains to the audio engine - Story 2-18 AC-2-AC-3-AC-5`() {
        val fx = newScheduleController()

        fx.controller.onCrossfaderChanged(0.25f)

        assertEquals(CrossfaderCurve.gainsFor(0.25f), fx.audioEnginePort.lastPublishedSnapshot?.crossfaderGains)
    }

    @Test
    fun `starting the controller publishes the DEFAULT masterVolume and crossfader gains without any user touch - Story 2-18 AC-4`() {
        val fx = newScheduleController()

        fx.controller.start()

        assertEquals(1f, fx.audioEnginePort.lastPublishedSnapshot?.masterVolume, "default masterVolume is unity")
        assertEquals(
            CrossfaderCurve.gainsFor(0.5f),
            fx.audioEnginePort.lastPublishedSnapshot?.crossfaderGains,
            "default crossfader position (0.5, equal-power center) must reach the engine before any user touch",
        )
    }

    @Test
    fun `restoring a session with non-default masterVolume and crossfader publishes them to the audio engine - Story 2-18 AC-4`() {
        val fx = newScheduleController()

        fx.controller.restoreSession(
            SessionSnapshot(
                mixerState = MixerState(masterVolume = 0.42f, crossfader = 0.8f),
                epochProgress = EpochProgress(currentTrackId = null, timeInCurrentTrackMs = 0L),
            ),
        )

        assertEquals(0.42f, fx.audioEnginePort.lastPublishedSnapshot?.masterVolume)
        assertEquals(CrossfaderCurve.gainsFor(0.8f), fx.audioEnginePort.lastPublishedSnapshot?.crossfaderGains)
    }

    @Test
    fun `onMixWindowChanged updates MixerState-mixWindowBars through the store with no deck side effect`() {
        val (controller, _, _) = newController()

        // Story 3.9: 16 is now the default, so asserting onMixWindowChanged(16) would prove
        // nothing (a same-value round-trip); 32 proves the command genuinely changes state.
        controller.onMixWindowChanged(32)

        assertEquals(32, controller.state.value.mixWindowBars)
        assertEquals(DeckState(id = DeckId.DECK_1), controller.state.value.decks.getValue(DeckId.DECK_1))
        assertEquals(DeckState(id = DeckId.DECK_2), controller.state.value.decks.getValue(DeckId.DECK_2))
    }

    @Test
    fun `onSelectTransportDeck sets MixerState-transportTargetDeckId through the store with no deck side effect`() {
        // Story 2.20 review (deck-switch affordance): pure state projection - the override field
        // is set, and no deck's own state changes.
        val (controller, _, _) = newController()

        controller.onSelectTransportDeck(DeckId.DECK_2)

        assertEquals(DeckId.DECK_2, controller.state.value.transportTargetDeckId)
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
        // Tagged track: this test watches positionFrames/totalFrames, never BPM - no detection
        // belongs on the shared analysis lane here (see the first story-2.20 test's comment).
        val (controller, deck, _) = newController(totalFrames = 200_000, sinkCapacityFrames = 100_000, tagExtractor = tagAnalyzedExtractor())
        controller.start()

        tapAndPlay(controller, DeckId.DECK_1, 1L, "Track One", source("a"))

        // Give the polling loop (200ms interval) at least one real tick to observe the live deck.
        waitUntil(timeoutMs = 2_000) {
            controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames > 0
        }
        val synced = controller.state.value.decks.getValue(DeckId.DECK_1)
        assertEquals(deck.totalFrames, synced.totalFrames)
        assertTrue(synced.positionFrames >= 0L)
    }

    // CAP-3 (spec-epic7-live-session-followups story 3): the deck's DISPLAYED total must be the
    // same truthful decoded length the transition planner already consumes (7-5's "truthful
    // decoded end" discipline). Today the readout's only source is the decoder's load-time
    // header/container estimate — desktop bills file-length/first-frame-bitrate (ID3 bytes as
    // audio, VBR first-frame bitrate) and Android reads the container duration — which drifts
    // signed-positive with per-track variance. These tests pin the verified-length adoption,
    // the header fallback, and two no-regression invariants.

    @Test
    fun `CAP-3 - the synced deck total prefers the analysis lane's verified decoded length`() {
        // Header/container estimate = 200_000 here; the analysis row's VERIFIED decoded length =
        // 150_000. The synced deck state (readout, progress line, band-fraction denominators, car
        // projection) must carry the verified value; the Deck's own header field stays the
        // decoder estimate (TransitionPlanner reads it as its fallback basis, untouched).
        val database = inMemoryDatabase()
        val (controller, deck, _) = newController(
            totalFrames = 200_000,
            sinkCapacityFrames = 100_000,
            tagExtractor = tagAnalyzedExtractor(),
            database = database,
        )
        val trackId = insertTrack(database, "file:///verified-total.wav")
        AnalysisRepository(database).saveAnalysis(
            trackId,
            AnalysisResult(
                AnalysisResult.CURRENT_VERSION,
                128f,
                "8A",
                null,
                decodedTotalFrames = 150_000L,
                waveformOverview = listOf(0.5f),
                structureFingerprint = StructureSignals.FINGERPRINT,
            ),
        )
        controller.start()

        tapAndPlay(controller, DeckId.DECK_1, trackId, "Verified", source("verified-total"))

        waitUntil(timeoutMs = 2_000) {
            controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames == 150_000L
        }
        assertEquals(150_000L, controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames)
        assertEquals(200_000L, deck.totalFrames, "the Deck's own header field stays the decoder estimate")
    }

    @Test
    fun `CAP-3 - without a verified decoded length the synced deck total is the header estimate`() {
        // Same fixture, NO analysis row: the header/container estimate keeps carrying — the
        // graceful-degradation fallback (ENH FR-7 class: no stall, never an unknown when the
        // decoder does know a length).
        val (controller, _, _) = newController(
            totalFrames = 200_000,
            sinkCapacityFrames = 100_000,
            tagExtractor = tagAnalyzedExtractor(),
        )
        controller.start()

        tapAndPlay(controller, DeckId.DECK_1, 1L, "Header Total", source("header-total"))

        waitUntil(timeoutMs = 2_000) {
            controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames == 200_000L
        }
        assertEquals(200_000L, controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames)
    }

    @Test
    fun `CAP-3 - a natural end-of-stream never regresses the displayed total to the header estimate`() {
        // The reducer clears now-playing identity at EOS; the header estimate still sits on
        // Deck.totalFrames (it survives stop). The ending track's truthful length is the verified
        // one it was already showing, so the null-identity tick must not clobber it back to the
        // header value — the readout must not visibly jump the moment a track ends.
        val database = inMemoryDatabase()
        val (controller, deck, _) = newController(
            totalFrames = 200_000,
            tagExtractor = tagAnalyzedExtractor(),
            database = database,
        )
        val trackId = insertTrack(database, "file:///eos-total.wav")
        AnalysisRepository(database).saveAnalysis(
            trackId,
            AnalysisResult(
                AnalysisResult.CURRENT_VERSION,
                128f,
                "8A",
                null,
                decodedTotalFrames = 150_000L,
                waveformOverview = listOf(0.5f),
                structureFingerprint = StructureSignals.FINGERPRINT,
            ),
        )
        controller.start()

        tapAndPlay(controller, DeckId.DECK_1, trackId, "EOS", source("eos-total"))
        waitUntil(timeoutMs = 4_000) {
            controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames == 150_000L
        }
        waitUntil(timeoutMs = 4_000) {
            val synced = controller.state.value.decks.getValue(DeckId.DECK_1)
            synced.nowPlayingTrackId == null && synced.transportState == DeckTransportState.STOPPED
        }
        // At least six further poll ticks (200ms cadence) past the identity clear — the budget
        // absorbs a stalled Default-pool tick the way this suite's own full-run flake evidence
        // demonstrates for neighboring wall-clock tests (CAP-3 review).
        Thread.sleep(1_200)
        assertEquals(
            150_000L,
            controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames,
            "the ended track's verified total must survive the EOS identity clear",
        )
        // The surviving value demonstrably came from the state pass-through, not any deck-side
        // source: the deck still carries the header estimate (CAP-3 review).
        assertEquals(200_000L, deck.totalFrames)
    }

    @Test
    fun `CAP-3 - a re-load adopts the new track's verified total without a stale cache`() {
        // Two analyzed rows with DIFFERENT verified lengths on one deck: the second load must
        // show the new track's value — a per-track cached lookup must never leak the previous
        // track's total into the next load.
        val database = inMemoryDatabase()
        val (controller, _, _) = newController(
            totalFrames = 200_000,
            sinkCapacityFrames = 100_000,
            tagExtractor = tagAnalyzedExtractor(),
            database = database,
        )
        val repository = AnalysisRepository(database)
        val trackA = insertTrack(database, "file:///total-a.wav")
        val trackB = insertTrack(database, "file:///total-b.wav")
        repository.saveAnalysis(
            trackA,
            AnalysisResult(
                AnalysisResult.CURRENT_VERSION,
                128f,
                "8A",
                null,
                decodedTotalFrames = 150_000L,
                waveformOverview = listOf(0.5f),
                structureFingerprint = StructureSignals.FINGERPRINT,
            ),
        )
        repository.saveAnalysis(
            trackB,
            AnalysisResult(
                AnalysisResult.CURRENT_VERSION,
                128f,
                "8A",
                null,
                decodedTotalFrames = 130_000L,
                waveformOverview = listOf(0.5f),
                structureFingerprint = StructureSignals.FINGERPRINT,
            ),
        )
        controller.start()

        tapAndPlay(controller, DeckId.DECK_1, trackA, "Track A", source("total-a"))
        waitUntil(timeoutMs = 2_000) {
            controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames == 150_000L
        }

        controller.onTrackTap(DeckId.DECK_1, trackB, "Track B", source("total-b"))
        waitUntil(timeoutMs = 4_000) {
            controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId == trackB
        }
        waitUntil(timeoutMs = 4_000) {
            controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames == 130_000L
        }
        assertEquals(130_000L, controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames)
    }

    @Test
    fun `CAP-3 - a verified length backfilled after the load is adopted via the bounded re-check`() {
        // The engine's commit-gated detect lane (MixCycleEngine.awaitAnalysis) is the one writer
        // with no invalidation hook: a row that gains its verified length AFTER the deck's cache
        // already holds UNKNOWN must still converge — the name-tagged tag-analyzed load saves no
        // row up front, so the first lookup records null, then the row appears mid-play and the
        // 5s bounded re-check is the ONLY path that can adopt it (CAP-3 review coverage).
        val database = inMemoryDatabase()
        val (controller, _, _) = newController(
            totalFrames = 200_000,
            sinkCapacityFrames = 100_000,
            tagExtractor = tagAnalyzedExtractor(),
            database = database,
        )
        val trackId = insertTrack(database, "file:///late-verified.wav")
        controller.start()

        tapAndPlay(controller, DeckId.DECK_1, trackId, "Late Verified", source("late-verified"))
        waitUntil(timeoutMs = 2_000) {
            // Settled on the header fallback — the cache now holds an UNKNOWN (null) entry.
            controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames == 200_000L
        }

        AnalysisRepository(database).saveAnalysis(
            trackId,
            AnalysisResult(
                AnalysisResult.CURRENT_VERSION,
                128f,
                "8A",
                null,
                decodedTotalFrames = 150_000L,
                waveformOverview = listOf(0.5f),
                structureFingerprint = StructureSignals.FINGERPRINT,
            ),
        )

        waitUntil(timeoutMs = 8_000) {
            controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames == 150_000L
        }
        assertEquals(150_000L, controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames)
    }

    @Test
    fun `onTrackTap on DECK_2 routes clear-use-pause engine calls with DECK_2 and leaves DECK_1 untouched (Story 2_10)`() {
        val fixture = newTwoDeckController(tagExtractor = tagAnalyzedExtractor())

        fixture.controller.onTrackTap(DeckId.DECK_2, trackId = 1L, title = "Track Two", source = source("a"))
        waitUntil { fixture.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId == 1L }

        // load-stopped (spec: track-tap-loads-stopped, 2026-10-15): a tap only LOADS — the load's
        // engine calls now run in the documented clear -> PAUSE -> use order (pause-before-engage:
        // the decoded source is engaged already paused, never unpaused; the start belongs to AUTO
        // MIX or the user), and EVERY one carries DECK_2 — Deck 1 never saw a single call.
        assertEquals(
            listOf(
                "clearDecodedTrackSource(DECK_2)",
                "setDecodedSourcePaused(DECK_2, true)",
                "useDecodedTrackSource(DECK_2)",
            ),
            fixture.audioEnginePort.recordedCalls(),
        )
        assertEquals(setOf(DeckId.DECK_2), fixture.audioEnginePort.activeDecks())
        assertEquals(true, fixture.audioEnginePort.isPaused(DeckId.DECK_2))
        assertEquals(DeckTransportState.STOPPED, fixture.controller.state.value.decks.getValue(DeckId.DECK_2).transportState)
    }

    @Test
    fun `onResetDecks stops both decks, clears both decoded sources, disengages auto-DJ, and never touches masterVolume`() {
        val fixture = newTwoDeckController(totalFrames = 200_000, sinkCapacityFrames = 100_000, tagExtractor = tagAnalyzedExtractor())
        tapAndPlay(fixture.controller, DeckId.DECK_1, 1L, "A", source("a"))
        tapAndPlay(fixture.controller, DeckId.DECK_2, 2L, "B", source("b"))
        fixture.controller.onMasterVolumeChanged(0.4f)
        fixture.controller.onAutoDjEngagedChanged(true)
        fixture.audioEnginePort.resetRecording()

        fixture.controller.onResetDecks()

        waitUntil {
            fixture.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.STOPPED &&
                fixture.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.STOPPED
        }
        waitUntil { fixture.audioEnginePort.activeDecks().isEmpty() }

        assertEquals(null, fixture.controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId)
        assertEquals(null, fixture.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId)
        assertEquals(-1L, fixture.controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames, "a reset returns totalFrames to a fresh deck's -1")
        assertEquals(-1L, fixture.controller.state.value.decks.getValue(DeckId.DECK_2).totalFrames)
        // Story 2.27 AC-3 / AD-21: a reset clears the decks bare but must never reset the
        // user-only master volume. auto-DJ is deterministically disengaged by the reducer
        // (review decision 2026-09-15), not touched here on the controller side.
        assertEquals(0.4f, fixture.controller.state.value.masterVolume, "master volume is user-only - a reset must never touch it")
        assertEquals(false, fixture.controller.state.value.autoDjEngaged, "a reset deterministically disengages the auto-DJ (review decision 2026-09-15)")
        assertTrue(fixture.audioEnginePort.recordedCalls().contains("clearDecodedTrackSource(DECK_1)"), "both decoded sources must be cleared")
        assertTrue(fixture.audioEnginePort.recordedCalls().contains("clearDecodedTrackSource(DECK_2)"), "both decoded sources must be cleared")
    }

    @Test
    fun `onResetDecks revokes both decks' committed schedules`() {
        val fixture = newTwoDeckController(tagExtractor = tagAnalyzedExtractor())
        fixture.controller.onTrackTap(DeckId.DECK_1, 1L, "A", source("a"))
        waitUntil { fixture.audioEnginePort.lastPublishedSnapshot?.schedule?.decks?.get(DeckId.DECK_1) != null }
        fixture.controller.onTrackTap(DeckId.DECK_2, 2L, "B", source("b"))
        waitUntil { fixture.audioEnginePort.lastPublishedSnapshot?.schedule?.decks?.get(DeckId.DECK_2) != null }

        fixture.controller.onResetDecks()

        waitUntil { fixture.audioEnginePort.lastPublishedSnapshot?.schedule?.decks?.isEmpty() == true }
        val schedule = fixture.audioEnginePort.lastPublishedSnapshot!!.schedule
        assertTrue(!schedule.decks.containsKey(DeckId.DECK_1), "a reset must revoke deck 1's committed schedule")
        assertTrue(!schedule.decks.containsKey(DeckId.DECK_2), "a reset must revoke deck 2's committed schedule")
        // review, code review 2026-09-15 (patch): the render snapshot must see the recentered
        // crossfader and both decks' flat EQ coefficients — reset cannot leave the render mixing
        // through stale levels/EQ while the UI shows the fresh surface (AD-3).
        val snapshot = fixture.audioEnginePort.lastPublishedSnapshot
        assertEquals(CrossfaderCurve.gainsFor(0.5f), snapshot?.crossfaderGains, "the render snapshot must see the recentered crossfader")
        assertTrue(snapshot?.eqCoefficients?.containsKey(DeckId.DECK_1) == true, "the render snapshot must carry deck 1's flat EQ coefficients")
        assertTrue(snapshot?.eqCoefficients?.containsKey(DeckId.DECK_2) == true, "the render snapshot must carry deck 2's flat EQ coefficients")
    }

    @Test
    fun `Story 3_12 - onStop on DECK_1 pauses only DECK_1 and never clears its source or touches DECK_2`() {
        // Finite sinkCapacityFrames keeps both decks deterministically PLAYING (see
        // newTwoDeckController's own KDoc: unbounded drains "at CPU speed" to end-of-stream in
        // milliseconds, which would race this test's premise that DECK_1 is still PLAYING when
        // onStop fires).
        val fixture = newTwoDeckController(tagExtractor = tagAnalyzedExtractor(), sinkCapacityFrames = 10_000L)
        tapAndPlay(fixture.controller, DeckId.DECK_1, 1L, "A", source("a"))
        tapAndPlay(fixture.controller, DeckId.DECK_2, 2L, "B", source("b"))
        fixture.audioEnginePort.resetRecording()

        fixture.controller.onStop(DeckId.DECK_1)
        waitUntil { fixture.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PAUSED }

        // Story 3.12 (AC-3): Stop = Pause (resumable) - the source stays engaged (paused, not
        // cleared) on DECK_1, and DECK_2 is completely untouched.
        assertEquals(
            setOf(DeckId.DECK_1, DeckId.DECK_2),
            fixture.audioEnginePort.activeDecks(),
            "stopping (pausing) Deck 1 must never clear its own engaged source, and must never touch Deck 2's",
        )
        assertEquals(true, fixture.audioEnginePort.isPaused(DeckId.DECK_1))
        assertTrue(
            fixture.audioEnginePort.recordedCalls().none { it.contains("clearDecodedTrackSource") },
            "Story 3.12: stop-as-pause must never clear a decoded track source",
        )
        assertTrue(
            fixture.audioEnginePort.recordedCalls().none { it.contains("DECK_2") },
            "no engine call for DECK_2 may fire while stopping DECK_1",
        )
    }

    @Test
    fun `onPlayPause on DECK_2 pauses only DECK_2 - DECK_1 stays playing (Story 2_10)`() {
        val fixture = newTwoDeckController(tagExtractor = tagAnalyzedExtractor(), sinkCapacityFrames = 10_000L)
        tapAndPlay(fixture.controller, DeckId.DECK_1, 1L, "A", source("a"))
        tapAndPlay(fixture.controller, DeckId.DECK_2, 2L, "B", source("b"))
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
    fun `Story 8_2 - the schedule publisher pins bar boundaries to the owner grid for a calibrated deck`() {
        val fixture = newScheduleController(tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)))
        val committed = BeatGrid.fromBpm(128f, 48_000)
        // Owner anchor one beat INTO the track: its bar lattice sits 22_500 frames later than the
        // committed one, so the published boundaries distinguish the two grids.
        val ownerGrid = BeatGrid(committed.intervalFrames, committed.intervalFrames)
        fixture.analysisRepository.saveAnalysis(
            1L,
            AnalysisResult(
                analysisVersion = AnalysisResult.CURRENT_VERSION,
                bpm = 128f,
                musicalKey = "8A",
                beatGrid = committed,
                decodedTotalFrames = 4_800_000L,
                waveformOverview = listOf(0.25f, 0.5f),
                structureFingerprint = StructureSignals.FINGERPRINT,
                beatGridDoc = BeatGridDoc.encode(BeatGridDoc(committed.startFrame, committed.intervalFrames, 1f, BeatGridDoc.GridSource.BPM_FALLBACK)),
                ownerGridCalibrationDoc = OwnerGridCalibrationDoc.encode(
                    OwnerGridCalibrationDoc(anchorFrame = ownerGrid.startFrame, intervalFrames = ownerGrid.intervalFrames),
                ),
            ),
        )
        fixture.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 30_000L)

        fixture.controller.onTrackTap(DeckId.DECK_1, trackId = 1L, title = "T", source = source("a"))

        waitUntil { fixture.controller.state.value.decks.getValue(DeckId.DECK_1).beatGrid == ownerGrid }
        waitUntil { fixture.audioEnginePort.lastPublishedSnapshot?.schedule?.decks?.get(DeckId.DECK_1) != null }
        val schedule = fixture.audioEnginePort.lastPublishedSnapshot!!.schedule.decks.getValue(DeckId.DECK_1)
        // Owner anchor 22_500, bar = 90_000: the first boundary at/after audible 30_000 is
        // 112_500 — the committed lattice (anchor 0) would commit 90_000, so this pins the
        // schedule to the Effective (owner) grid the load dispatch landed on DeckState.
        assertEquals(112_500L, schedule.barTargetFrames.first())
        assertEquals(90_000L, schedule.barTargetFrames[1] - schedule.barTargetFrames[0], "boundaries are one effective bar apart")
    }

    @Test
    fun `an unanalyzed track publishes no schedule until detection lands, then publishes the detected grid's boundaries`() {
        // Short fixture track (< the 60s TARGET_SECONDS window) bounds the detected path's decode
        // by end-of-stream (~5.9s paced wall-clock) rather than the full baseline window; this test
        // only requires detection to land, never a particular track length.
        val fixture = newScheduleController(totalFrames = 48_000 * 10) // default tag extractor: no tags -> NeedsDetection
        fixture.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 30_000L)

        fixture.controller.onTrackTap(DeckId.DECK_1, trackId = 1L, title = "T", source = source("a"))
        // load-stopped (spec: track-tap-loads-stopped, 2026-10-15): the tap only loads, so this test
        // no longer needs a PLAYING premise — it only requires the load-time publish to have run.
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
    fun `Story 3_12 - stop (pause) retains the paused deck's committed schedule and leaves the other deck's intact`() {
        // Finite sinkCapacityFrames keeps both decks deterministically PLAYING (see
        // newTwoDeckController's own KDoc) so DECK_1 is still PLAYING when onStop fires.
        val fixture = newTwoDeckController(tagExtractor = tagAnalyzedExtractor(), sinkCapacityFrames = 10_000L)
        tapAndPlay(fixture.controller, DeckId.DECK_1, 1L, "A", source("a"))
        waitUntil { fixture.audioEnginePort.lastPublishedSnapshot?.schedule?.decks?.get(DeckId.DECK_1) != null }
        tapAndPlay(fixture.controller, DeckId.DECK_2, 2L, "B", source("b"))
        waitUntil { fixture.audioEnginePort.lastPublishedSnapshot?.schedule?.decks?.get(DeckId.DECK_2) != null }

        fixture.controller.onStop(DeckId.DECK_1)
        waitUntil { fixture.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PAUSED }
        // Story 3.12 (AC-3): a paused deck is never republished/revoked - onStop no longer calls
        // publishScheduleIfDue (matching onPlayPause's own pause branch, which never did either).
        // A brief grace window rules out an async revoke that would otherwise land right after
        // the transportState assertion above.
        Thread.sleep(300)

        val schedule = fixture.audioEnginePort.lastPublishedSnapshot!!.schedule
        assertTrue(schedule.decks.containsKey(DeckId.DECK_1), "Story 3.12: a paused deck's committed schedule must survive stop-as-pause")
        assertTrue(schedule.decks.containsKey(DeckId.DECK_2), "deck 2's committed schedule must survive deck 1's stop")
    }

    @Test
    fun `the publisher anchors on the true render-side audible position, never the decode-ahead proxy`() {
        // Detected path (no tags) so the schedule publishes only after the analysis lane decodes
        // and persists. The fake stream is 1.2M frames (~25s): JUST long enough for the premise
        // check below (proxy > 1,000,000 decoded frames - the always-accepting sink lets the
        // decode-ahead drain to end-of-stream immediately) while keeping the analysis window far
        // shorter than the 60s baseline so BPM lands in ~12-15s of paced decode - since sprint-
        // change 2026-09-09 engine-kicked analysis shares the single module-level
        // ANALYSIS_DISPATCHER lane, a full 60s-window pass (~35-40s wall) under the 60s waitUntil
        // is a live race, and this test's INTENT is the anchoring, not the window duration.
        val fixture = newScheduleController(totalFrames = 1_200_000)
        fixture.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 30_000L)

        // load-stopped (spec: track-tap-loads-stopped, 2026-10-15): the deck must actually PLAY for
        // the always-accepting sink to drain the decode-ahead to its ~1.2M-frame end — the premise
        // check below relies on the proxy running far past the audible anchor. A tap alone now only
        // LOADS (STOPPED), so start it explicitly (the schedule itself still publishes at load).
        tapAndPlay(fixture.controller, DeckId.DECK_1, 1L, "T", source("a"))

        // BPM lands once the shortened analysis window decodes (~12-15s) - generous timeout.
        waitUntil(timeoutMs = 60_000) { fixture.controller.state.value.decks.getValue(DeckId.DECK_1).bpm != null }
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
                // Story 5-3: the row must be waveform-bearing (analysis complete) so the resolver's
                // cache lane returns the sentinel grid ver batim; a waveform-less row would escalate
                // to detection and defeat this test's whole premise before the grid is even seen.
                // Story 6.2: it must also be structure-fingerprinted so the AC-7 gate does not
                // escalate it for a structure backfill (same cache-lane premise).
                waveformOverview = listOf(0.25f, 0.5f, 1f, 0.5f),
                structureFingerprint = StructureSignals.FINGERPRINT,
                beatGridDoc = BeatGridDoc.encode(BeatGridDoc(0L, 0L, 0f, BeatGridDoc.GridSource.LOW_CONFIDENCE)),
            ),
        )
        fixture.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 30_000L)

        fixture.controller.onTrackTap(DeckId.DECK_1, trackId = 1L, title = "T", source = source("a"))

        // load-stopped (spec: track-tap-loads-stopped, 2026-10-15): the tap only loads — the
        // sentinel-grid revoke happens at load-time publish, so no PLAYING premise is required.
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
        val tagWriter: FakeTagWriter,
    )

    private fun newMixCycleController(
        sessionId: String = "controller-test",
        transitionPollIntervalMs: Long = 250L,
        transitionMaxStalledPolls: Int = 12,
        automationResumeDelayMs: Long = 3_000L,
        /** This session's fix: the auto-DJ first-pick grace after a manual tap. Default 0 keeps
         *  every pre-existing test's immediate first-cycle contract unchanged; the grace tests
         *  pass a small non-zero value. */
        autoDjPickGraceMs: Long = 0L,
        tapTagExtractor: TagExtractor = tagAnalyzedExtractor(),
        libraryConfigStore: LibraryConfigStore? = null,
        /** Story 3.8: lets a test simulate a realistic track LENGTH (default preserves every
         *  pre-existing test's abstract 5_000_000-frame stand-in unchanged). */
        totalFrames: Int = 5_000_000,
        /** Mix-patterns: the pattern injected for this fixture's transitions (default pins the
         *  deterministic classic single-phase plan so every pre-patterns exact-ramp test is
         *  unchanged; pattern tests pass {@code { EasedCrossfadePattern }} or similar). */
        transitionPatternSelector: () -> TransitionPattern = { ClassicCrossfadePattern },
        /** Diagnosis fix 2026-09-15: override for the fixture's decode port — lets a retry test
         *  inject a port whose [DecodePort.canDecode] throws, forcing the cycle to fail inside the
         *  picker (default preserves every pre-existing test's benign fully-decodable port). */
        decodePort: DecodePort? = null,
        /** review patch (spec: track-tap-loads-stopped, 2026-10-15): override for the fixture's
         *  detection port — lets a test inject latency ([FakeDetectionPort.delayMs]) so the
         *  load+analysis window is wide enough for a transport-sync sweep tick to land inside it,
         *  deterministically exercising the both-stopped-disengage guard. Default preserves every
         *  pre-existing test's instant detection. */
        detectionPort: DetectionPort = FakeDetectionPort(128f, "8A"),
        /** Story 5-6 P9 (code review 2026-09-27): passed through to the fixture's [MixCycleEngine]
         *  so a re-detecting AC-3 test can outlive the default 12-stalled-poll liveness cap on this
         *  fixture's frozen fake master clock (the real audio clock advances; this one's static). */
        mixEngineMaxStalledPolls: Int = MixCycleEngine.DEFAULT_MAX_STALLED_POLLS,
        /** Story 7.4 Task 7: the resolver's tag writer, exposed so a blend can be proven to write
         *  no tags at all (ENH NFR-E: the tag path is untouched by delivery). */
        tagWriter: FakeTagWriter = FakeTagWriter(),
        /** Story 8.7 F-D: the deck's decode-ahead sink acceptance. The default `{ _, _ -> 0 }`
         *  keeps every fixture deck's ring permanently "full" (deterministic PLAYING, no decode
         *  progress — every pre-existing test's contract). F-D passes an accepting sink so a paced
         *  decoder genuinely reaches natural end-of-stream. */
        deckPush: (FloatArray, Int) -> Int = { _, _ -> 0 },
    ): MixCycleFixture {
        val decodePort = decodePort ?: FakeDecodePort(totalFrames = totalFrames)
        // Always-full ring: a committed deck stays PLAYING deterministically (see MixCycleEngineTest).
        val deck1 = Deck(decodePort, pushFrames = deckPush)
        val deck2 = Deck(decodePort, pushFrames = deckPush)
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
            analyzer = Analyzer(detectionPort),
            analysisRepository = analysisRepository,
            tagExtractor = tapTagExtractor,
            tagWriter = tagWriter,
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
            maxStalledPolls = mixEngineMaxStalledPolls,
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
            automationResumeDelayMs = automationResumeDelayMs,
            autoDjPickGraceMs = autoDjPickGraceMs,
            libraryConfigStore = libraryConfigStore,
            transitionPatternSelector = transitionPatternSelector,
            sessionId = sessionId,
        )
        return MixCycleFixture(controller, audioEnginePort, database, analysisRepository, deck1, deck2, tagWriter)
    }

    @Test
    fun `Story 6_1 - a tap load never blocks on the structure capture, which runs on the analysis lane`() {
        // No tag hit and no cache row -> resolve() takes the NeedsDetection path, so the structure-
        // capable detection lane runs (the real KotlinDetectionPort's new openStructureCapture).
        // A small totalFrames keeps the paced detectAndPersist pass fast (seconds, not the ~35-40s
        // a full 60s window costs) while still feeding many chunks through the capture.
        val detectionPort = StructureRecordingDetectionPort(128f, "8A")
        val fx = newMixCycleController(
            tapTagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            totalFrames = 48_000 * 4,
            detectionPort = detectionPort,
        )
        val trackId = insertTrack(fx.database, "file:///s6.wav")
        val tapThread = Thread.currentThread().name

        fx.controller.onTrackTap(DeckId.DECK_1, trackId, "S", source("s"))

        // The tap returned while detection (and its whole-track structure capture) is still running
        // off-thread: the paced pass takes seconds, so the deck cannot yet hold a resolved BPM. A
        // load path that awaited the capture would have blocked here for the whole pass.
        assertNull(
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).bpm,
            "the tap must return before detection/structure capture completes (non-blocking load)",
        )

        waitUntil(timeoutMs = 15_000) {
            fx.analysisRepository.loadAnalysis(trackId)?.structureFingerprint != null
        }

        // The capture ran on the analysis lane (a different thread than the tap) and consumed the
        // decoded stream; the fingerprint was stamped on persist (AD-26/AD-27).
        assertNotNull(detectionPort.captureOpenThread, "the structure capture must have been opened")
        assertNotEquals(
            tapThread,
            detectionPort.captureOpenThread,
            "the capture must run off the tap/load thread (on the analysis lane)",
        )
        assertTrue(detectionPort.captureAcceptedFrames > 0L, "the capture must have consumed decoded frames")
        assertEquals(
            StructureSignals.FINGERPRINT,
            fx.analysisRepository.loadAnalysis(trackId)?.structureFingerprint,
            "the structure-pass fingerprint must be stamped on persist",
        )

        // File convention (see the onSeekRequested tests): never leave the fixture's decode-ahead
        // threads parked past this test's own scope — the ANALYSIS_DISPATCHER-contention regression
        // class this suite has hit before.
        fx.deck1.stop()
        fx.deck2.stop()
    }

    @Test
    fun `Story 6_3 P1 - cached tap resolves before optional outro capture finishes`() {
        val gate = java.util.concurrent.CountDownLatch(1)
        val port = StructureRecordingDetectionPort(999f, "1A", gate)
        val fx = newMixCycleController(detectionPort = port, totalFrames = 48_000)
        val id = insertTrack(fx.database, "file:///cached.wav")
        val cached = AnalysisResult(
            AnalysisResult.CURRENT_VERSION, 120f, "8A", BeatGrid.fromBpm(120f, 48_000),
            waveformOverview = listOf(0.5f), decodedTotalFrames = 48_000L,
            structureFingerprint = StructureSignals.FINGERPRINT,
            beatGridDoc = BeatGridDoc.encode(BeatGridDoc(0L, 24_000L, 0.9f, BeatGridDoc.GridSource.MEASURED)),
        )
        fx.analysisRepository.saveAnalysis(id, cached)
        try {
            fx.controller.onTrackTap(DeckId.DECK_1, id, "Cached", source("cached"))
            waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).bpm == 120f }
            waitUntil { port.captureOpenThread != null }
            assertNull(fx.analysisRepository.loadAnalysis(id)?.outroAnatomyDoc, "MVP state lands while capture is gated")
            gate.countDown()
            waitUntil { fx.analysisRepository.loadAnalysis(id)?.outroAnatomyDoc != null }
            val updated = fx.analysisRepository.loadAnalysis(id)!!
            assertEquals(
                cached.copy(outroAnatomyDoc = updated.outroAnatomyDoc, phraseMapDoc = updated.phraseMapDoc,
                    suggestCandidatesDoc = updated.suggestCandidatesDoc),
                updated,
            )
            val phrase = com.ocbpautomixer.core.analysis.PhraseMapDoc.decode(updated.phraseMapDoc)!!
            assertTrue(phrase.confidence == 0f && phrase.boundaries.isEmpty())
            assertTrue(port.captureOpenThread?.startsWith("ocbp-analysis") == true)
            assertEquals(120f, fx.controller.state.value.decks.getValue(DeckId.DECK_1).bpm)
        } finally {
            gate.countDown()
            fx.deck1.stop()
            fx.deck2.stop()
        }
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
                // Story 5-3: waveform-bearing so the engine's awaitAnalysis resolve() fast path
                // returns this seed INSTANT — a waveform-less seed would escalate to a fake
                // re-detection (bpm 128) and break the committed-BPM assertion below. Story 6.2:
                // the structure fingerprint is likewise required — a waveform-bearing row with no
                // fingerprint escalates under the AC-7 gate, re-detecting through the fake port.
                waveformOverview = listOf(0.25f, 0.5f, 1f, 0.5f),
                structureFingerprint = StructureSignals.FINGERPRINT,
                beatGridDoc = BeatGridDoc.encode(BeatGridDoc(0L, BeatGrid.fromBpm(128f, 48_000).intervalFrames, 1f, BeatGridDoc.GridSource.BPM_FALLBACK)),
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
    fun `Story 5_6 AC-3 - a tag-sourced waveform-less row is re-detected before commit and the lock rides the detector bpm - code review`() {
        // Code review 2026-09-27: the engine must never commit a tag-sourced (CURRENT, waveform-less,
        // lossy tag bpm) row verbatim. The poll gate escalates it to a real detection through the
        // single resolver lane, so the committed deck lands the DETECTOR bpm (128) with an unclipped
        // tempo lock 140/128 — never the tag fast path's integer 127.
        val fx = newMixCycleController(
            totalFrames = 48_000 * 4, // keep the paced detectAndPersist pass fast
            mixEngineMaxStalledPolls = Int.MAX_VALUE, // the frozen fake clock must not trip the liveness guard mid-wait
        )
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 140f, key = "8A", grid = BeatGrid.fromBpm(140f, 48_000))
        val candidateId = insertTrack(fx.database, "file:///c.wav")
        // The tag-sourced persistence shape: CURRENT, waveform-less, lossy integer-rounded bpm.
        saveAnalysisRow(fx, candidateId, bpm = 127f, key = "9A", grid = BeatGrid.fromBpm(127f, 48_000), waveformOverview = null)
        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))
        waitUntil(timeoutMs = 8_000) { fx.controller.state.value.decks.getValue(DeckId.DECK_1).bpm != null }

        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)

        waitUntil(timeoutMs = 20_000) {
            val deck2 = fx.controller.state.value.decks.getValue(DeckId.DECK_2)
            deck2.nowPlayingTrackId == candidateId && deck2.transportState == DeckTransportState.PLAYING
        }
        val deck2 = fx.controller.state.value.decks.getValue(DeckId.DECK_2)
        val bpm = deck2.bpm
        val tempo = deck2.tempo
        assertTrue(bpm != null, "the freed deck resolved its BPM through the detection lane")
        assertFloatEquals(128f, bpm)
        assertTrue(bpm != 127f, "DeckState.bpm is the DETECTOR value (128), never the tag fast path's 127")
        assertTrue(tempo != null, "the freed deck's tempo locked")
        assertFloatEquals(140f / 128f, tempo)
        assertTrue(
            tempo < 1.10f && tempo > 0.90f,
            "the lock 140/128 ~= 1.094 must sit inside the open ±10% band unclipped — clamping would hide a stale tag commit",
        )
    }

    @Test
    fun `requestMixCycle on a busy freed deck surfaces the refusal message and changes nothing`() {
        val fx = newMixCycleController()
        tapAndPlay(fx.controller, DeckId.DECK_2, 1L, "Busy", source("a"))

        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)

        // 8 s (not the 3 s default): the dispatch rides Dispatchers.Default, which the full parallel
        // test suite saturates heavily (the analysis lane full-decoding a 5M-frame fake under load);
        // the assertion itself is unchanged — the REFUSED message must land.
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).statusMessage == Command.MIX_CYCLE_REFUSED_MESSAGE
        }
        assertEquals(1L, fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId)
        assertEquals(DeckTransportState.PLAYING, fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState)
    }

    // --- Diagnosis fix 2026-09-15 (post-fix live run, 3rd-cycle silent stall): the auto-DJ loop
    // must never dead-end on a failed/refused cycle. A single refusal/threw used to end the set in
    // dead air: nothing re-armed, the playing deck ran to its true end, silence until a human
    // intervened. These tests prove the bounded retry re-picks instead and only a streak of
    // consecutive failures disengages. ---

    @Test
    fun `a refused mix cycle with auto-DJ engaged retries the pick and only disengages after the retry budget`() {
        val fx = newMixCycleController()
        // DECK_2 stays PLAYING ("busy") the whole test → every single cycle refuses.
        tapAndPlay(fx.controller, DeckId.DECK_2, 1L, "Busy", source("a"))
        // The "playing" reference deck for the request.
        fx.controller.onTrackTap(DeckId.DECK_1, 2L, "P", source("p"))
        waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).bpm != null }
        fx.controller.onAutoDjEngagedChanged(true)

        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)

        waitUntil {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).statusMessage == Command.MIX_CYCLE_REFUSED_MESSAGE
        }
        // The loop must NOT stay engaged in silence: with every cycle refusing, the bounded retry
        // budget (2 s x {MIX_CYCLE_RETRY_MAX_ATTEMPTS}) winds down and auto-DJ disengages with a
        // log instead of dead-ending forever. Passing this assertion proves the retries actually
        // ran — engagement never clears without them.
        waitUntil(timeoutMs = 15_000) { !fx.controller.state.value.autoDjEngaged }
        // Nothing may have been committed onto the busy deck.
        assertEquals(1L, fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId)
        assertEquals(DeckTransportState.PLAYING, fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState)
    }

    @Test
    fun `an exception in the pick pipeline with auto-DJ engaged surfaces the failure message and disengages after the retry budget`() {
        val gate = object : FakeDecodePort() {
            var failCanDecode = false
            override fun canDecode(source: AudioSource): Boolean {
                if (failCanDecode) throw IllegalStateException("probe decodability failed")
                return true
            }
        }
        val fx = newMixCycleController(decodePort = gate)
        // The playing track must be loaded while the port is still benign: the manual load path
        // also probes canDecode (Deck.canLoad, MixerController.onTrackTap).
        fx.controller.onTrackTap(DeckId.DECK_1, 101L, "A", source("a"))
        waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).bpm != null }
        // One real library candidate: the pool is NON-empty, so rankCandidates actually probes the
        // candidate via canDecode once the gate flips.
        insertTrack(fx.database, "file:///c.wav")
        gate.failCanDecode = true
        fx.controller.onAutoDjEngagedChanged(true)

        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)

        waitUntil {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).statusMessage == Command.MIX_CYCLE_FAILED_MESSAGE
        }
        // Same guarantee as the refusal path: the loop disengages after the bounded retry budget
        // rather than sitting in dead air with a swallowed exception (which is exactly the
        // observable bug this diagnosis-fix exists for).
        waitUntil(timeoutMs = 15_000) { !fx.controller.state.value.autoDjEngaged }
        assertEquals(null, fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId)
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
            transitionPatternSelector = { ClassicCrossfadePattern },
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
            transitionPatternSelector = { ClassicCrossfadePattern },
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

    @Test
    fun `restoreSession re-applies a persisted FR-2_5 auto-lock tempo so a resumed set never shifts to natural speed (review D2, patch 4-4)`() {
        // Parity gate 4.4 / Task 7.1 review finding: DeckTrackLoaded now RESETS tempo to identity
        // on load, and reconnectRestoredDecks was re-dispatching it — so a session killed mid-set
        // with an active lock (tempo != 1f, TEMPO flag engaged) restored at NATURAL speed, and the
        // next freed-deck lock was computed against the wrong reference (AD-5 "resume at the same
        // musical point"). The reconnect path must re-apply the saved ratio immediately after the
        // load, mirroring armCommittedTransition's reset-then-lock.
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
            transitionPatternSelector = { ClassicCrossfadePattern },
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
                            tempo = 0.94f,
                            automationEngaged = mapOf(ControlId.TEMPO to true),
                        ),
                        DeckId.DECK_2 to DeckState(id = DeckId.DECK_2),
                    ),
                ),
                epochProgress = EpochProgress(currentTrackId = trackId, timeInCurrentTrackMs = 0L),
            ),
        )

        waitUntil { deck1.transportState == DeckTransportState.PLAYING }
        waitUntil {
            controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING
        }
        val restored = controller.state.value.decks.getValue(DeckId.DECK_1)
        assertEquals(
            0.94f,
            restored.tempo,
            "a restored auto-locked deck must keep its persisted ratio, not snap back to identity (AD-5)",
        )
        assertEquals(
            true,
            restored.automationEngaged.getValue(ControlId.TEMPO),
            "a re-applied auto-lock re-engages the TEMPO flag (the load cleared it, the restore re-locks)",
        )
    }

    // --- Story 3.4 Task 6: requestMixCycle as the arming pipeline (deferred start + envelopes) ---

    @Test
    fun `Story 7_1 review - prompt bass swap commits one complete fade and drops unavailable preroll`() {
        val fx = newMixCycleController(transitionPatternSelector = { BassSwapPattern },
            transitionPollIntervalMs = 250L, transitionMaxStalledPolls = 200)
        val playing = insertTrack(fx.database, "file:///prompt.wav")
        val candidate = insertTrack(fx.database, "file:///long-intro.wav")
        val grid = BeatGrid(0L, 24_000L)
        saveAnalysisRow(fx, playing, 120f, "8A", grid)
        saveAnalysisRow(fx, candidate, 120f, "8A", BeatGrid(96_000L, 24_000L))
        fx.analysisRepository.updateOutroAnatomy(playing, com.ocbpautomixer.core.analysis.OutroAnatomyDoc.encode(
            com.ocbpautomixer.core.analysis.OutroAnatomyDoc(
                com.ocbpautomixer.core.analysis.OutroAnatomyDoc.OutroClassification.MUSICAL_COLD, 4000L, 0.8f)))
        try {
            tapAndPlay(fx.controller, DeckId.DECK_1, playing, "Prompt", source("prompt"))
            waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).bpm == 120f }
            fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 5000L)
            fx.controller.requestMixCycle(LibraryFilter(), DeckId.DECK_1, DeckId.DECK_2)
            val plans = MixPlanRepository(fx.database)
            waitUntil { plans.getLatestPlan("controller-test")?.structureSchedule != null }
            val record = plans.getLatestPlan("controller-test")!!.structureSchedule!!
            val ramps = fx.audioEnginePort.lastPublishedSnapshot!!.envelopes
            val outgoing = ramps.getValue(DeckId.DECK_1)
            val incoming = ramps.getValue(DeckId.DECK_2)
            assertEquals(0f, outgoing.gainAt(record.endAudibleFrame), "no second phase publish needed")
            assertEquals(0L, incoming.startFrame, "unavailable two-second pre-roll cannot mute emergency handoff")
            assertTrue(incoming.gainAt(120L) > 0f)
            assertEquals("classic-crossfade", record.patternId)
            assertEquals("bass-swap", record.requestedPatternId)
            assertTrue(!fx.audioEnginePort.isPaused(DeckId.DECK_2))
        } finally {
            fx.controller.onStop(DeckId.DECK_1)
            fx.deck1.stop()
            fx.deck2.stop()
        }
    }

    @Test
    fun `Story 7_1 - armed envelope persists the structure decision on its existing MixPlan`() {
        val fx = newMixCycleController(transitionPollIntervalMs = 50L, transitionMaxStalledPolls = 200)
        val playing = insertTrack(fx.database, "file:///playing.wav")
        val candidate = insertTrack(fx.database, "file:///candidate.wav")
        val grid = BeatGrid(0L, 24_000L)
        saveAnalysisRow(fx, playing, 120f, "8A", grid)
        saveAnalysisRow(fx, candidate, 120f, "8A", grid)
        val phrase = com.ocbpautomixer.core.analysis.PhraseMapDoc(listOf(
            com.ocbpautomixer.core.analysis.PhraseMapDoc.PhraseBoundary(2_688_000L, 4,
                com.ocbpautomixer.core.analysis.PhraseMapDoc.PhraseLabel.OUTRO)), 0.8f,
            gridStartFrame = 0L, gridIntervalFrames = 24_000L)
        val outro = com.ocbpautomixer.core.analysis.OutroAnatomyDoc(
            com.ocbpautomixer.core.analysis.OutroAnatomyDoc.OutroClassification.DJ_FRIENDLY, 4_608_000L, 0.8f)
        fx.analysisRepository.updateStructureDocuments(playing,
            com.ocbpautomixer.core.analysis.PhraseMapDoc.encode(phrase),
            com.ocbpautomixer.core.analysis.OutroAnatomyDoc.encode(outro))
        try {
            tapAndPlay(fx.controller, DeckId.DECK_1, playing, "Playing", source("playing"))
            waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).bpm == 120f }
            fx.controller.requestMixCycle(LibraryFilter(), DeckId.DECK_1, DeckId.DECK_2)
            val plans = com.ocbpautomixer.core.mixplan.MixPlanRepository(fx.database)
            waitUntil { plans.getLatestPlan("controller-test")?.structureSchedule != null }
            val record = plans.getLatestPlan("controller-test")!!.structureSchedule!!
            assertEquals("phrase", record.mode)
            assertEquals(2_688_000L, record.startAudibleFrame)
            assertEquals(4_608_000L, record.mixOutSourceFrame)
            assertTrue(record.endAudibleFrame <= 4_608_000L)
            // P11 (review 2026-11-07): a REAL controller arm records the 7.5 provenance on the
            // persisted plan — A present (this fixture's run-up is 0, so S == A), the requested
            // total duration = the 16-bar window, the full-phrase precedence outcome, and no
            // degrade reason for a successful full fit.
            assertEquals(2_688_000L, record.alignmentAudibleFrame)
            assertEquals(16 * 96_000L, record.requestedDurationAudibleFrames)
            assertEquals("full-phrase", record.selectionOutcome)
            assertNull(record.degradeReason)
            // Story 8.6: a row with NO owner documents records no owner/cue provenance — the
            // additive fields stay null and the plan schedules byte-identically (AC byte-identical
            // extension; OGC FR-13).
            assertNull(record.cueHonored)
            assertNull(record.cueNotHonoredReason)
            assertNull(record.cueAnchorSourceFrame)
            assertNull(record.ownerGridUsed)
            waitUntil { fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.get(DeckId.DECK_1) != null }
            assertEquals(record.startAudibleFrame,
                fx.audioEnginePort.lastPublishedSnapshot!!.envelopes.getValue(DeckId.DECK_1).startFrame)
        } finally {
            fx.controller.onStop(DeckId.DECK_1)
            fx.deck1.stop()
            fx.deck2.stop()
        }
    }

    // ---- Story 8.2 (AD-29/OGC FR-10): the controller's owner entry points + Effective Grid
    // ---- dispatch (manual load ×2, arm-time dispatch; the merely-playing deck never mutates).

    @Test
    fun `Story 8_2 - saving a calibration on a merely-loaded deck leaves DeckState beatGrid untouched until the next load dispatches the owner grid`() {
        val fx = newScheduleController(tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)))
        val committed = BeatGrid.fromBpm(128f, 48_000)
        val ownerGrid = BeatGrid(90_000L, committed.intervalFrames)
        val plainRow = {
            AnalysisResult(
                analysisVersion = AnalysisResult.CURRENT_VERSION,
                bpm = 128f,
                musicalKey = "8A",
                beatGrid = committed,
                decodedTotalFrames = 4_800_000L,
                waveformOverview = listOf(0.25f, 0.5f),
                structureFingerprint = StructureSignals.FINGERPRINT,
                beatGridDoc = BeatGridDoc.encode(BeatGridDoc(committed.startFrame, committed.intervalFrames, 1f, BeatGridDoc.GridSource.BPM_FALLBACK)),
            )
        }
        fx.analysisRepository.saveAnalysis(1L, plainRow())
        fx.analysisRepository.saveAnalysis(2L, plainRow())
        try {
            fx.controller.onTrackTap(DeckId.DECK_1, 1L, "T", source("a"))
            waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).beatGrid == committed }

            val outcome = kotlinx.coroutines.runBlocking {
                fx.controller.saveOwnerGridCalibration(
                    1L,
                    OwnerGridCalibrationRequest(anchorFrame = 90_000L, intervalFrames = committed.intervalFrames),
                )
            }
            assertEquals(OwnerDocumentOutcome.Saved, outcome)
            assertEquals(
                committed,
                fx.controller.state.value.decks.getValue(DeckId.DECK_1).beatGrid,
                "an edit on an active track never mutates a live deck's grid — it applies at the next load",
            )

            // The NEXT LOAD dispatches the owner grid: clear the deck via a different track's
            // load (loads are the only per-deck reset; onStop is stop-as-pause and keeps the
            // identity), then reload the calibrated track.
            fx.controller.onTrackTap(DeckId.DECK_1, 2L, "T2", source("b"))
            waitUntil {
                val deck = fx.controller.state.value.decks.getValue(DeckId.DECK_1)
                deck.nowPlayingTrackId == 2L && deck.beatGrid == committed
            }
            fx.controller.onTrackTap(DeckId.DECK_1, 1L, "T", source("a"))
            waitUntil {
                val deck = fx.controller.state.value.decks.getValue(DeckId.DECK_1)
                deck.nowPlayingTrackId == 1L && deck.beatGrid == ownerGrid
            }
            // The committed grid column itself is untouched by the owner write (engine doc).
            assertEquals(committed, fx.analysisRepository.loadAnalysis(1L)?.beatGrid)
            assertTrue(OwnerGridCalibrationDoc.decode(fx.analysisRepository.loadAnalysis(1L)?.ownerGridCalibrationDoc) != null)
        } finally {
            fx.deck.stop()
        }
    }

    @Test
    fun `Story 8_2 - an uncalibrated load dispatches the committed grid byte-identically`() {
        val fx = newScheduleController(tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)))
        val committed = BeatGrid.fromBpm(128f, 48_000)
        fx.analysisRepository.saveAnalysis(
            1L,
            AnalysisResult(
                analysisVersion = AnalysisResult.CURRENT_VERSION,
                bpm = 128f,
                musicalKey = "8A",
                beatGrid = committed,
                decodedTotalFrames = 4_800_000L,
                waveformOverview = listOf(0.25f, 0.5f),
                structureFingerprint = StructureSignals.FINGERPRINT,
                beatGridDoc = BeatGridDoc.encode(BeatGridDoc(committed.startFrame, committed.intervalFrames, 1f, BeatGridDoc.GridSource.BPM_FALLBACK)),
            ),
        )
        try {
            fx.controller.onTrackTap(DeckId.DECK_1, 1L, "T", source("a"))
            waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).beatGrid != null }

            // OGC FR-13: no owner documents → the dispatch is the committed grid exactly as
            // pre-editor, and no owner columns appear anywhere.
            assertEquals(committed, fx.controller.state.value.decks.getValue(DeckId.DECK_1).beatGrid)
            val row = fx.analysisRepository.loadAnalysis(1L)!!
            assertNull(row.ownerGridCalibrationDoc)
            assertNull(row.ownerCueDoc)
            assertEquals(committed, row.beatGrid)
        } finally {
            fx.deck.stop()
        }
    }

    @Test
    fun `Story 8_2 - the arm-time dispatch resolves the Effective Grid for a calibrated candidate`() {
        val fx = newMixCycleController()
        val candidateId = insertTrack(fx.database, "file:///c.wav")
        saveAnalysisRow(fx, candidateId, bpm = 127f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        val ownerGrid = BeatGrid(90_000L, BeatGrid.fromBpm(128f, 48_000).intervalFrames)
        val seeded = fx.analysisRepository.loadAnalysis(candidateId)!!
        fx.analysisRepository.saveAnalysis(
            candidateId,
            seeded.copy(
                ownerGridCalibrationDoc = OwnerGridCalibrationDoc.encode(
                    OwnerGridCalibrationDoc(anchorFrame = 90_000L, intervalFrames = ownerGrid.intervalFrames),
                ),
            ),
        )
        try {
            // A PHANTOM playing id (no library row) — the same shape as the base commit test.
            fx.controller.onTrackTap(DeckId.DECK_1, 101L, "A", source("a"))
            waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).bpm != null }

            fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)

            waitUntil(timeoutMs = 8_000) {
                fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.isNotEmpty() == true &&
                    fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId == candidateId
            }
            // Story 3_10 F3 run-up shape (the same `lastPublishedSnapshot` GainRamp comparison):
            // the owner anchor 90_000 (source frames) rides the locked tempo 128/127 into
            // R = round(90_000·127/128) = 89_297 audible frames of pre-roll. The fixture's
            // COMMITTED anchor is 0 — reverting the pre-roll read to the committed grid would
            // yield R = 0 and the unshifted base shape GainRamp(3_510_000, 4_950_000, ...) — so
            // these assertions cannot pass on a silently-reverted line. With R, the full-bar
            // alignment becomes A = 3_600_000 (the largest 90_000 lattice bar with
            // A − R + 1_440_000 ≤ coda 5_000_000): S = 3_600_000 − 89_297 = 3_510_703.
            val expectedLockedTempo = 128f / 127f
            val preRollFrames = Math.round(ownerGrid.startFrame.toDouble() / expectedLockedTempo.toDouble()) // = 89_297
            val alignmentA = 3_600_000L
            assertEquals(
                GainRamp(alignmentA - preRollFrames, alignmentA + 1_440_000L - preRollFrames, 1f, 0f),
                fx.audioEnginePort.lastPublishedSnapshot!!.envelopes.getValue(DeckId.DECK_1),
            )
            assertEquals(
                GainRamp(0L, 1_440_000L, 0f, 1f),
                fx.audioEnginePort.lastPublishedSnapshot!!.envelopes.getValue(DeckId.DECK_2),
            )

            waitUntil(timeoutMs = 8_000) {
                val deck2 = fx.controller.state.value.decks.getValue(DeckId.DECK_2)
                deck2.nowPlayingTrackId == candidateId && deck2.transportState == DeckTransportState.PLAYING
            }
            assertEquals(
                ownerGrid,
                fx.controller.state.value.decks.getValue(DeckId.DECK_2).beatGrid,
                "the arm-time dispatch resolves the Effective (owner) grid — trusted, no AD-8 wait",
            )
        } finally {
            fx.deck1.stop()
            fx.deck2.stop()
        }
    }

    // ---- Story 8.6 (AD-30): the Preferred Transition Start — the cue anchors the plan when it
    // ---- admits a viable full/extended envelope below the hard Mix-Out ceiling; every
    // ---- not-honored outcome + reason is recorded on the SAME MixPlan row; the owner-grid
    // ---- provenance rides the enrich-the-commitment UPDATE. Fixture family: interval 24_000
    // ---- @ 120 BPM -> bar 96_000, 16-bar window D = 1_536_000, decoded total 5_000_000,
    // ---- trusted Mix-Out ceiling 4_608_000.

    private fun seedCuedFixture(fx: MixCycleFixture, playing: Long) {
        val phrase = com.ocbpautomixer.core.analysis.PhraseMapDoc(listOf(
            com.ocbpautomixer.core.analysis.PhraseMapDoc.PhraseBoundary(2_688_000L, 4,
                com.ocbpautomixer.core.analysis.PhraseMapDoc.PhraseLabel.OUTRO)), 0.8f,
            gridStartFrame = 0L, gridIntervalFrames = 24_000L)
        val outro = com.ocbpautomixer.core.analysis.OutroAnatomyDoc(
            com.ocbpautomixer.core.analysis.OutroAnatomyDoc.OutroClassification.DJ_FRIENDLY, 4_608_000L, 0.8f)
        fx.analysisRepository.updateStructureDocuments(playing,
            com.ocbpautomixer.core.analysis.PhraseMapDoc.encode(phrase),
            com.ocbpautomixer.core.analysis.OutroAnatomyDoc.encode(outro))
    }

    private fun armCueCycleAndAwaitRecord(fx: MixCycleFixture, playing: Long): com.ocbpautomixer.core.mixplan.StructureScheduleDecision {
        tapAndPlay(fx.controller, DeckId.DECK_1, playing, "Playing", source("playing"))
        waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).bpm == 120f }
        fx.controller.requestMixCycle(LibraryFilter(), DeckId.DECK_1, DeckId.DECK_2)
        val plans = MixPlanRepository(fx.database)
        waitUntil { plans.getLatestPlan("controller-test")?.structureSchedule != null }
        return plans.getLatestPlan("controller-test")!!.structureSchedule!!
    }

    private fun stopArmFixtures(fx: MixCycleFixture) {
        fx.controller.onStop(DeckId.DECK_1)
        fx.deck1.stop()
        fx.deck2.stop()
    }

    @Test
    fun `Story 8_6 - a cued outgoing track anchors the plan at the cue and records the honoring on the SAME MixPlan row`() {
        val fx = newMixCycleController(transitionPollIntervalMs = 50L, transitionMaxStalledPolls = 200)
        val playing = insertTrack(fx.database, "file:///playing.wav")
        val candidate = insertTrack(fx.database, "file:///candidate.wav")
        saveAnalysisRow(fx, playing, 120f, "8A", BeatGrid(0L, 24_000L))
        saveAnalysisRow(fx, candidate, 120f, "8A", BeatGrid(0L, 24_000L))
        seedCuedFixture(fx, playing)
        // Owner cue at the 21st bar line (1_920_000 source frames, barIndex 21), EARLIER than
        // the default latest-first pick (2_688_000): the honored envelope runs
        // 1_920_000 -> 3_456_000 (D = max(16 bars, 0 run-up) = 1_536_000 <= the 4_608_000
        // ceiling). 1_920_000 is a plain bar line, not a phrase boundary -> the bar lane.
        val seeded = fx.analysisRepository.loadAnalysis(playing)!!
        fx.analysisRepository.saveAnalysis(playing, seeded.copy(ownerCueDoc = OwnerCueDoc.encode(
            OwnerCueDoc(exactFrame = 1_920_000L, snappedBarFrame = 1_920_000L, barIndex = 21L))))
        try {
            val record = armCueCycleAndAwaitRecord(fx, playing)
            assertEquals(1_920_000L, record.startAudibleFrame)
            assertEquals(3_456_000L, record.endAudibleFrame)
            assertEquals(1_920_000L, record.alignmentAudibleFrame)
            assertEquals("bar", record.mode)
            assertEquals("full-bar", record.selectionOutcome)
            assertEquals(true, record.cueHonored)
            assertNull(record.cueNotHonoredReason)
            assertEquals(1_920_000L, record.cueAnchorSourceFrame)
            // A cue with NO calibration: the Effective Grid is the committed grid — the
            // provenance records false honestly (owner documents ARE present).
            assertEquals(false, record.ownerGridUsed)
            assertEquals(4_608_000L, record.mixOutSourceFrame, "the Mix-Out ceiling stays hard and recorded")
            assertTrue(record.endAudibleFrame <= 4_608_000L)
            waitUntil { fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.get(DeckId.DECK_1) != null }
            assertEquals(1_920_000L,
                fx.audioEnginePort.lastPublishedSnapshot!!.envelopes.getValue(DeckId.DECK_1).startFrame,
                "the committed markers show the cued S = A - R (A at zero run-up)")
            // The AC's marker claim against the ACTUAL BlendTimingMarkers projection (the 7.5
            // side-band flow, not just the gain-envelope mirror): at tempo 1 / zero run-up the
            // outgoing deck carries the cued S = 1_920_000 and E = 3_456_000; the fresh
            // incoming deck carries S = its frame 0, A = its pre-roll 0, E at local D = 1_536_000.
            waitUntil { fx.controller.blendTimingMarkers.value.containsKey(DeckId.DECK_1) }
            val outgoingMarkers = fx.controller.blendTimingMarkers.value.getValue(DeckId.DECK_1)
            assertEquals(playing, outgoingMarkers.trackId)
            assertEquals(1_920_000L, outgoingMarkers.startSourceFrame, "the committed markers show the cued S")
            assertEquals(3_456_000L, outgoingMarkers.endSourceFrame, "the committed markers show the cued E")
            val incomingMarkers = fx.controller.blendTimingMarkers.value.getValue(DeckId.DECK_2)
            assertEquals(0L, incomingMarkers.startSourceFrame)
            assertEquals(0L, incomingMarkers.alignmentSourceFrame, "A rides the zero run-up at the incoming deck's frame 0")
            assertEquals(1_536_000L, incomingMarkers.endSourceFrame, "E at local D = the total duration")
        } finally {
            stopArmFixtures(fx)
        }
    }

    @Test
    fun `Story 8_6 - a compression-only cue is not honored and the plan records the DEFAULT outcome plus the reason`() {
        val fx = newMixCycleController(transitionPollIntervalMs = 50L, transitionMaxStalledPolls = 200)
        val playing = insertTrack(fx.database, "file:///playing.wav")
        val candidate = insertTrack(fx.database, "file:///candidate.wav")
        saveAnalysisRow(fx, playing, 120f, "8A", BeatGrid(0L, 24_000L))
        saveAnalysisRow(fx, candidate, 120f, "8A", BeatGrid(0L, 24_000L))
        seedCuedFixture(fx, playing)
        // Cue at the 37th bar line (3_456_000, barIndex 37): its FULL envelope would end at
        // 4_992_000, past
        // the 4_608_000 ceiling; a compressed envelope at the cue WOULD fit (S' = 3_456_000,
        // usable 1_152_000 >= the 4-bar floor 384_000) -> cue-compression-only, deferred
        // wholesale. The untouched default search still delivers the 7_1 pin: A = 2_688_000.
        val seeded = fx.analysisRepository.loadAnalysis(playing)!!
        fx.analysisRepository.saveAnalysis(playing, seeded.copy(ownerCueDoc = OwnerCueDoc.encode(
            OwnerCueDoc(exactFrame = 3_456_000L, snappedBarFrame = 3_456_000L, barIndex = 37L))))
        try {
            val record = armCueCycleAndAwaitRecord(fx, playing)
            assertEquals(2_688_000L, record.startAudibleFrame, "the default outcome is delivered unchanged")
            assertEquals("full-phrase", record.selectionOutcome)
            assertEquals("phrase", record.mode)
            assertEquals(false, record.cueHonored)
            assertEquals("cue-compression-only", record.cueNotHonoredReason)
            assertEquals(3_456_000L, record.cueAnchorSourceFrame)
            assertEquals(false, record.ownerGridUsed)
        } finally {
            stopArmFixtures(fx)
        }
    }

    @Test
    fun `Story 8_6 - an owner-calibrated outgoing track plans on the Effective Grid with the owner-rebased phrase doc decoding`() {
        val fx = newMixCycleController(transitionPollIntervalMs = 50L, transitionMaxStalledPolls = 200)
        val playing = insertTrack(fx.database, "file:///playing.wav")
        val candidate = insertTrack(fx.database, "file:///candidate.wav")
        saveAnalysisRow(fx, playing, 120f, "8A", BeatGrid(0L, 24_000L))
        saveAnalysisRow(fx, candidate, 120f, "8A", BeatGrid(0L, 24_000L))
        // Engine-shaped phrase doc on the COMMITTED lattice, owner-re-based onto the owner grid:
        val enginePhrase = com.ocbpautomixer.core.analysis.PhraseMapDoc(listOf(
            com.ocbpautomixer.core.analysis.PhraseMapDoc.PhraseBoundary(0L, 4,
                com.ocbpautomixer.core.analysis.PhraseMapDoc.PhraseLabel.INTRO),
            com.ocbpautomixer.core.analysis.PhraseMapDoc.PhraseBoundary(384_000L, 4,
                com.ocbpautomixer.core.analysis.PhraseMapDoc.PhraseLabel.OUTRO)), 0.8f,
            gridStartFrame = 0L, gridIntervalFrames = 24_000L)
        val rebased = enginePhrase.rebasedTo(BeatGrid(90_000L, 24_000L))!!
        val outro = com.ocbpautomixer.core.analysis.OutroAnatomyDoc(
            com.ocbpautomixer.core.analysis.OutroAnatomyDoc.OutroClassification.DJ_FRIENDLY, 4_608_000L, 0.8f)
        fx.analysisRepository.updateStructureDocuments(playing,
            com.ocbpautomixer.core.analysis.PhraseMapDoc.encode(rebased),
            com.ocbpautomixer.core.analysis.OutroAnatomyDoc.encode(outro))
        val seeded = fx.analysisRepository.loadAnalysis(playing)!!
        fx.analysisRepository.saveAnalysis(playing, seeded.copy(ownerGridCalibrationDoc =
            OwnerGridCalibrationDoc.encode(OwnerGridCalibrationDoc(anchorFrame = 90_000L, intervalFrames = 24_000L))))
        try {
            val record = armCueCycleAndAwaitRecord(fx, playing)
            // The owner-rebased phrase doc DECODES against the Effective grid (the 8.2 interim
            // decoded it absent against the committed grid) and the latest owner-lattice
            // boundary wins: A = 474_000, S = 474_000 (zero run-up), E = 2_010_000 <= the
            // 4_608_000 ceiling -> full-phrase. The committed-grid interim would have decoded
            // NO phrase doc and delivered the bar lane at 3_072_000 instead.
            assertEquals(474_000L, record.startAudibleFrame)
            assertEquals(2_010_000L, record.endAudibleFrame)
            assertEquals(474_000L, record.alignmentAudibleFrame)
            assertEquals("phrase", record.mode)
            assertEquals("full-phrase", record.selectionOutcome)
            assertEquals(474_000L, record.phraseStartSourceFrame)
            assertEquals(true, record.usedPhraseMap)
            assertEquals(true, record.ownerGridUsed)
            assertNull(record.cueHonored)
            assertNull(record.cueNotHonoredReason)
            assertNull(record.cueAnchorSourceFrame)
            // The pick is untouched: the same harmonic candidate the uncued planner commits
            // (the cue/grid provenance affects timing only, AD-30).
            assertEquals(candidate,
                MixPlanRepository(fx.database).getLatestPlan("controller-test")?.chosenTrackId)
            waitUntil { fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.get(DeckId.DECK_1) != null }
            assertEquals(474_000L,
                fx.audioEnginePort.lastPublishedSnapshot!!.envelopes.getValue(DeckId.DECK_1).startFrame)
        } finally {
            stopArmFixtures(fx)
        }
    }

    @Test
    fun `Story 8_6 - a cue on an owner-calibrated track anchors on the owner lattice with owner-grid provenance`() {
        val fx = newMixCycleController(transitionPollIntervalMs = 50L, transitionMaxStalledPolls = 200)
        val playing = insertTrack(fx.database, "file:///playing.wav")
        val candidate = insertTrack(fx.database, "file:///candidate.wav")
        saveAnalysisRow(fx, playing, 120f, "8A", BeatGrid(0L, 24_000L))
        saveAnalysisRow(fx, candidate, 120f, "8A", BeatGrid(0L, 24_000L))
        val enginePhrase = com.ocbpautomixer.core.analysis.PhraseMapDoc(listOf(
            com.ocbpautomixer.core.analysis.PhraseMapDoc.PhraseBoundary(0L, 4,
                com.ocbpautomixer.core.analysis.PhraseMapDoc.PhraseLabel.INTRO),
            com.ocbpautomixer.core.analysis.PhraseMapDoc.PhraseBoundary(384_000L, 4,
                com.ocbpautomixer.core.analysis.PhraseMapDoc.PhraseLabel.OUTRO)), 0.8f,
            gridStartFrame = 0L, gridIntervalFrames = 24_000L)
        val rebased = enginePhrase.rebasedTo(BeatGrid(90_000L, 24_000L))!!
        val outro = com.ocbpautomixer.core.analysis.OutroAnatomyDoc(
            com.ocbpautomixer.core.analysis.OutroAnatomyDoc.OutroClassification.DJ_FRIENDLY, 4_608_000L, 0.8f)
        fx.analysisRepository.updateStructureDocuments(playing,
            com.ocbpautomixer.core.analysis.PhraseMapDoc.encode(rebased),
            com.ocbpautomixer.core.analysis.OutroAnatomyDoc.encode(outro))
        val seeded = fx.analysisRepository.loadAnalysis(playing)!!
        fx.analysisRepository.saveAnalysis(playing, seeded.copy(
            ownerGridCalibrationDoc =
                OwnerGridCalibrationDoc.encode(OwnerGridCalibrationDoc(anchorFrame = 90_000L, intervalFrames = 24_000L)),
            // Cue at the owner bar line 90_000 + 9*96_000 = 954_000 (bar 10; NOT a phrase
            // boundary of the owner-re-based map [90_000, 474_000] -> the bar lane):
            // A = 954_000, S = 954_000 (zero run-up), E = 2_490_000 <= 4_608_000 -> honored
            // full-bar, and the default owner-grid plan (474_000) is skipped.
            ownerCueDoc = OwnerCueDoc.encode(
                OwnerCueDoc(exactFrame = 954_000L, snappedBarFrame = 954_000L, barIndex = 10L))))
        try {
            val record = armCueCycleAndAwaitRecord(fx, playing)
            assertEquals(954_000L, record.startAudibleFrame)
            assertEquals(2_490_000L, record.endAudibleFrame)
            assertEquals(954_000L, record.alignmentAudibleFrame)
            assertEquals("bar", record.mode)
            assertEquals("full-bar", record.selectionOutcome)
            assertEquals(true, record.cueHonored)
            assertNull(record.cueNotHonoredReason)
            assertEquals(954_000L, record.cueAnchorSourceFrame)
            assertEquals(true, record.ownerGridUsed)
            waitUntil { fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.get(DeckId.DECK_1) != null }
            assertEquals(954_000L,
                fx.audioEnginePort.lastPublishedSnapshot!!.envelopes.getValue(DeckId.DECK_1).startFrame)
        } finally {
            stopArmFixtures(fx)
        }
    }

    @Test
    fun `Story 8_6 - corrupt cue bytes decode fail-closed and the track schedules byte-identically`() {
        val fx = newMixCycleController(transitionPollIntervalMs = 50L, transitionMaxStalledPolls = 200)
        val playing = insertTrack(fx.database, "file:///playing.wav")
        val candidate = insertTrack(fx.database, "file:///candidate.wav")
        saveAnalysisRow(fx, playing, 120f, "8A", BeatGrid(0L, 24_000L))
        saveAnalysisRow(fx, candidate, 120f, "8A", BeatGrid(0L, 24_000L))
        seedCuedFixture(fx, playing)
        val seeded = fx.analysisRepository.loadAnalysis(playing)!!
        // Truncated JSON: never a decodable cue — read as "no cue" (OGC FR-13), byte-identical.
        fx.analysisRepository.saveAnalysis(playing, seeded.copy(ownerCueDoc = listOf<Byte>(0x7B, 0x22)))
        try {
            val record = armCueCycleAndAwaitRecord(fx, playing)
            assertEquals(2_688_000L, record.startAudibleFrame, "the corrupt cue is treated as absent")
            assertEquals("full-phrase", record.selectionOutcome)
            assertNull(record.cueHonored)
            assertNull(record.cueNotHonoredReason)
            assertNull(record.cueAnchorSourceFrame)
            assertNull(record.ownerGridUsed)
        } finally {
            stopArmFixtures(fx)
        }
    }

    // ---- Story 8.7 (AC-4, the 2026-12-03 owner ruling): an audition may run during a live set.
    // ---- The narrow 8.3 refusal (the anchored track / an in-flight commit walk) is untouched;
    // ---- what this test pins is that an audition which genuinely interrupts an armed cycle
    // ---- RE-ARMS the loop, so the set continues with no dead air (Story 3.5's contract).

    @Test
    fun `Story 8_7 - an audition that interrupts an armed cycle re-arms the loop so the set continues`() {
        val fx = newMixCycleController(transitionMaxStalledPolls = 10_000)
        val playing = insertTrack(fx.database, "file:///playing.wav")
        val candidate = insertTrack(fx.database, "file:///candidate.wav")
        val auditioned = insertTrack(fx.database, "file:///auditioned.wav")
        val spare1 = insertTrack(fx.database, "file:///spare1.wav")
        val spare2 = insertTrack(fx.database, "file:///spare2.wav")
        saveAnalysisRow(fx, playing, 120f, "8A", BeatGrid(0L, 24_000L))
        saveAnalysisRow(fx, candidate, 120f, "8A", BeatGrid(0L, 24_000L))
        saveAnalysisRow(fx, auditioned, 120f, "9A", BeatGrid(0L, 24_000L))
        saveAnalysisRow(fx, spare1, 120f, "8A", BeatGrid(0L, 24_000L))
        saveAnalysisRow(fx, spare2, 120f, "8A", BeatGrid(0L, 24_000L))
        try {
            // A live set: AUTO MIX engaged, one deck playing, an armed cycle on the other. The
            // parked position keeps the arm's boundary await genuinely holding the candidate.
            fx.controller.onToggleAutoDj()
            fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 2_000_000L)
            tapEngineStart(fx.controller, DeckId.DECK_1, playing, "Playing", source("playing"))
            waitUntil(timeoutMs = 8_000) {
                fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.isNotEmpty() == true &&
                    fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId == candidate
            }
            assertEquals(
                DeckTransportState.PLAYING,
                fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState,
                "the outgoing deck is the playing reference the armed cycle was planned on",
            )
            val plans = MixPlanRepository(fx.database)
            val armedPlanId = plans.getLatestPlan("controller-test")!!.planId

            // The audition is allowed (the ruling): no refusal for "a cycle is armed", because on
            // a two-deck mixer the armed cycle owns both decks and the editor's audition would be
            // permanently unavailable during any hands-free set (Story 3.5 re-arms every time).
            val transient = BeatGrid(0L, 20_000L)
            val outcome = kotlinx.coroutines.runBlocking {
                fx.controller.onAuditionTrack(
                    deckId = DeckId.DECK_1,
                    trackId = auditioned,
                    title = "Auditioned",
                    source = source("auditioned"),
                    transientGrid = transient,
                    startFrame = 500_000L,
                )
            }
            assertEquals(AuditionOutcome.Started, outcome)

            // The audition landed on the outgoing deck, playing from the cursor with its transient
            // grid (AD-29 unchanged), and the interrupted cycle did not silently stop the set: the
            // loop re-arms with the auditioned track as the new playing reference, so the opposite
            // (freed) deck receives the next armed envelope.
            waitUntil(timeoutMs = 8_000) {
                val deck = fx.controller.state.value.decks.getValue(DeckId.DECK_1)
                deck.nowPlayingTrackId == auditioned && deck.transportState == DeckTransportState.PLAYING
            }
            waitUntil(timeoutMs = 8_000) {
                fx.controller.state.value.decks.getValue(DeckId.DECK_1).beatGrid == transient
            }
            waitUntil(timeoutMs = 10_000) {
                val history = plans.getPlanHistory("controller-test", 10)
                fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.containsKey(DeckId.DECK_2) == true &&
                    history.size >= 2 &&
                    history.any { it.planId != armedPlanId && it.playingTrackId == auditioned }
            }
            // Both plans share the fake clock's decision_frame 0, so `getLatestPlan` cannot order
            // them — select the post-audition row by identity.
            val plan = plans.getPlanHistory("controller-test", 10).first { it.planId != armedPlanId }
            assertEquals(auditioned, plan.playingTrackId, "the auditioned track is the new reference")
            assertTrue(plan.chosenTrackId != auditioned, "the re-arm must pick a NEXT track, never re-arm the audition itself")
            // No failure/degrade surfaced on either deck: the set continued, it did not die.
            val mixCycleMessages = setOf(
                Command.MIX_CYCLE_REFUSED_MESSAGE,
                Command.MIX_CYCLE_FAILED_MESSAGE,
                Command.MIX_CYCLE_NO_GRID_MESSAGE,
                Command.MIX_CYCLE_NO_EXIT_MESSAGE,
            )
            fx.controller.state.value.decks.values.forEach { deck ->
                assertTrue(
                    deck.statusMessage !in mixCycleMessages,
                    "the interrupted cycle must re-arm cleanly, not degrade (saw: ${deck.statusMessage})",
                )
            }
        } finally {
            fx.controller.onStop(DeckId.DECK_1)
            fx.deck1.stop()
            fx.deck2.stop()
        }
    }

    // ---- Story 8.7 (AC-1/AC-2/AC-3/AC-4/AC-5): the CAP-1 failure classes end-to-end through the
    // ---- controller's own entry points. Fixture values are the real CAP-1 anchors/intervals from
    // ---- the 2026-11-10 evidence; phrase maps are synthesized as contiguous
    // ---- [INTRO 4, UP 8, DROP 16, DOWN 16, OUTRO 8] blocks on the committed lattice (the real
    // ---- tracks' phrase documents are not in the evidence set), and no outro document is seeded
    // ---- (the Mix-Out ceiling is the decoded end, 5_000_000 frames at the default fixture size).

    /** The synthesized CAP-1 phrase map on [grid] through the repository's structure write. */
    private fun seedCap1PhraseMap(fx: MixCycleFixture, trackId: Long, grid: BeatGrid) {
        val bar = grid.intervalFrames * 4L
        val blocks = listOf(
            4 to PhraseMapDoc.PhraseLabel.INTRO,
            8 to PhraseMapDoc.PhraseLabel.UP,
            16 to PhraseMapDoc.PhraseLabel.DROP,
            16 to PhraseMapDoc.PhraseLabel.DOWN,
            8 to PhraseMapDoc.PhraseLabel.OUTRO,
        )
        var offsetBars = 0L
        val boundaries = blocks.map { (barCount, label) ->
            val boundary = PhraseMapDoc.PhraseBoundary(
                grid.startFrame + offsetBars * bar, barCount, label,
            )
            offsetBars += barCount
            boundary
        }
        val phrase = PhraseMapDoc(
            boundaries = boundaries,
            confidence = 0.9f,
            gridStartFrame = grid.startFrame,
            gridIntervalFrames = grid.intervalFrames,
        )
        fx.analysisRepository.updateStructureDocuments(trackId, PhraseMapDoc.encode(phrase), null)
    }

    @Test
    fun `Story 8_7 - control 166 arms on its committed lattice with no owner or cue provenance on the persisted row`() {
        val fx = newMixCycleController(transitionMaxStalledPolls = 10_000)
        val playing = insertTrack(fx.database, "file:///166.wav")
        val candidate = insertTrack(fx.database, "file:///c.wav")
        val committed = BeatGrid(1_032_480L, 16_352L)
        saveAnalysisRow(fx, playing, 176f, "8A", committed, decodedTotalFrames = 5_000_000L)
        saveAnalysisRow(fx, candidate, 176f, "8A", BeatGrid(0L, 16_352L), decodedTotalFrames = 5_000_000L)
        seedCap1PhraseMap(fx, playing, committed)
        try {
            tapAndPlay(fx.controller, DeckId.DECK_1, playing, "166", source("166"))
            waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).bpm == 176f }
            fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 2_000_000L)
            fx.controller.requestMixCycle(LibraryFilter(), DeckId.DECK_1, DeckId.DECK_2)
            val plans = MixPlanRepository(fx.database)
            waitUntil(timeoutMs = 8_000) { plans.getLatestPlan("controller-test")?.structureSchedule != null }
            val record = plans.getLatestPlan("controller-test")!!.structureSchedule!!
            // The latest full phrase fit: OUTRO block at bar offset 44 = committedAnchor + 44 bars,
            // whose 16-bar envelope ends at 4_956_960, inside the 5_000_000 decoded end.
            assertEquals(3_910_432L, record.alignmentAudibleFrame)
            assertEquals(
                1_032_480L % 65_408L,
                record.alignmentAudibleFrame!! % 65_408L,
                "the control plan sits on its committed bar lattice",
            )
            assertNull(record.cueHonored)
            assertNull(record.cueNotHonoredReason)
            assertNull(record.cueAnchorSourceFrame)
            assertNull(record.ownerGridUsed, "no owner documents = the pre-editor record shape")
        } finally {
            fx.controller.onStop(DeckId.DECK_1)
            fx.deck1.stop()
            fx.deck2.stop()
        }
    }

    @Test
    fun `Story 8_7 - a which-bar calibration on 231 saved through the controller lands the next armed plan on the owner lattice without touching the live deck grid`() {
        val fx = newMixCycleController(transitionMaxStalledPolls = 10_000)
        val playing = insertTrack(fx.database, "file:///231.wav")
        val candidate = insertTrack(fx.database, "file:///c.wav")
        val committed = BeatGrid(1_253_280L, 16_446L)
        saveAnalysisRow(fx, playing, 176f, "8A", committed, decodedTotalFrames = 5_000_000L)
        saveAnalysisRow(fx, candidate, 176f, "8A", BeatGrid(0L, 16_446L), decodedTotalFrames = 5_000_000L)
        seedCap1PhraseMap(fx, playing, committed)
        try {
            tapAndPlay(fx.controller, DeckId.DECK_1, playing, "231", source("231"))
            waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).bpm == 176f }
            fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 2_000_000L)
            // The owner sets bar 1 at the committed bar plus 13 (2_108_472) — a whole-bar nudge,
            // interval unchanged.
            val saved = kotlinx.coroutines.runBlocking {
                fx.controller.saveOwnerGridCalibration(
                    playing,
                    OwnerGridCalibrationRequest(
                        anchorFrame = 2_108_472L,
                        intervalFrames = 16_446L,
                        primitivesApplied = listOf(com.ocbpautomixer.core.analysis.OwnerCalibrationPrimitive.BAR_INDEX_NUDGE),
                    ),
                )
            }
            assertEquals(OwnerDocumentOutcome.Saved, saved)
            fx.controller.requestMixCycle(LibraryFilter(), DeckId.DECK_1, DeckId.DECK_2)
            val plans = MixPlanRepository(fx.database)
            waitUntil(timeoutMs = 8_000) { plans.getLatestPlan("controller-test")?.structureSchedule != null }
            val record = plans.getLatestPlan("controller-test")!!.structureSchedule!!
            // Owner lattice [0, 4, 12, 28, 44] bars off 2_108_472: the latest full fit is the
            // bar-offset-12 block (2_897_880), ending 3_950_424 inside the decoded end.
            assertEquals(2_897_880L, record.alignmentAudibleFrame)
            assertEquals(2_897_880L, record.phraseStartSourceFrame)
            assertEquals("phrase", record.mode)
            assertEquals(true, record.ownerGridUsed)
            // The live deck keeps the grid it LOADED — an edit applies at the next load (AD-29).
            assertEquals(committed, fx.controller.state.value.decks.getValue(DeckId.DECK_1).beatGrid)
        } finally {
            fx.controller.onStop(DeckId.DECK_1)
            fx.deck1.stop()
            fx.deck2.stop()
        }
    }

    @Test
    fun `Story 8_7 - a meter-fit-phase calibration on 126 lands the next armed plan one beat before the committed bar line`() {
        val fx = newMixCycleController(transitionMaxStalledPolls = 10_000)
        val playing = insertTrack(fx.database, "file:///126.wav")
        val candidate = insertTrack(fx.database, "file:///c.wav")
        val committed = BeatGrid(1_186_560L, 16_445L)
        val measured = BeatGridDoc.encode(BeatGridDoc(committed.startFrame, committed.intervalFrames, 0.9f, BeatGridDoc.GridSource.MEASURED))
        saveAnalysisRow(fx, playing, 175f, "8A", committed, decodedTotalFrames = 5_000_000L, beatGridDoc = measured)
        saveAnalysisRow(fx, candidate, 175f, "8A", BeatGrid(0L, 16_445L), decodedTotalFrames = 5_000_000L)
        seedCap1PhraseMap(fx, playing, committed)
        try {
            tapAndPlay(fx.controller, DeckId.DECK_1, playing, "126", source("126"))
            waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).bpm == 175f }
            fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 2_000_000L)
            // SET AS BAR 1 at 2_107_480, then −1 BEAT: the owner truth is 2_091_035.
            val saved = kotlinx.coroutines.runBlocking {
                fx.controller.saveOwnerGridCalibration(
                    playing,
                    OwnerGridCalibrationRequest(
                        anchorFrame = 2_091_035L,
                        intervalFrames = 16_445L,
                        primitivesApplied = listOf(
                            com.ocbpautomixer.core.analysis.OwnerCalibrationPrimitive.BAR_INDEX_NUDGE,
                            com.ocbpautomixer.core.analysis.OwnerCalibrationPrimitive.BEAT_PHASE_ROTATE,
                        ),
                    ),
                )
            }
            assertEquals(OwnerDocumentOutcome.Saved, saved)
            fx.controller.requestMixCycle(LibraryFilter(), DeckId.DECK_1, DeckId.DECK_2)
            val plans = MixPlanRepository(fx.database)
            waitUntil(timeoutMs = 8_000) { plans.getLatestPlan("controller-test")?.structureSchedule != null }
            val record = plans.getLatestPlan("controller-test")!!.structureSchedule!!
            // One beat before a committed bar line: (A − committedAnchor + interval) is a whole
            // number of bars. Owner lattice off 2_091_035: also a whole number of bars.
            val bar = 65_780L
            assertEquals(0L, (record.alignmentAudibleFrame!! - committed.startFrame + 16_445L) % bar)
            assertEquals(0L, (record.alignmentAudibleFrame!! - 2_091_035L) % bar)
            assertEquals(true, record.ownerGridUsed)
        } finally {
            fx.controller.onStop(DeckId.DECK_1)
            fx.deck1.stop()
            fx.deck2.stop()
        }
    }

    @Test
    fun `Story 8_7 - a calibration and a cue saved on the outgoing track of an armed cycle never re-plan it and the cycle completes into the next one`() {
        val fx = newMixCycleController(transitionMaxStalledPolls = 10_000)
        val playing = insertTrack(fx.database, "file:///166.wav")
        val committed = BeatGrid(1_032_480L, 16_352L)
        saveAnalysisRow(fx, playing, 176f, "8A", committed, decodedTotalFrames = 5_000_000L)
        insertAnalyzedCandidate(fx, "file:///c1.wav", bpm = 176f)
        insertAnalyzedCandidate(fx, "file:///c2.wav", bpm = 176f)
        seedCap1PhraseMap(fx, playing, committed)
        try {
            // A live set: AUTO MIX engaged; the arm plans from the parked position (the boundary
            // sits ahead, so the armed cycle genuinely holds).
            fx.controller.onToggleAutoDj()
            fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 2_000_000L)
            tapEngineStart(fx.controller, DeckId.DECK_1, playing, "166", source("166"))
            val plans = MixPlanRepository(fx.database)
            waitUntil(timeoutMs = 8_000) { plans.getLatestPlan("controller-test")?.structureSchedule != null }
            val armedPlan = plans.getLatestPlan("controller-test")!!
            val armedRecord = armedPlan.structureSchedule!!
            // The plan row is recorded BEFORE the envelopes are published (the same ordering the
            // Story 7.1 ledger entry records), so waiting on the row alone can capture an EMPTY
            // envelope map - which then fails the "envelopes unchanged" assertion below by
            // construction. Wait for the arm's own publish (both decks carry a ramp) first.
            waitUntil(timeoutMs = 8_000) {
                val published = fx.audioEnginePort.lastPublishedSnapshot?.envelopes
                published?.containsKey(DeckId.DECK_1) == true && published.containsKey(DeckId.DECK_2)
            }
            val armedEnvelopes = fx.audioEnginePort.lastPublishedSnapshot!!.envelopes
            val completedTrackId = assertNotNull(
                fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId,
                "the armed candidate is loaded on the freed deck",
            )

            // The owner edits the OUTGOING track mid-cycle: a which-bar calibration plus a cue.
            val savedGrid = kotlinx.coroutines.runBlocking {
                fx.controller.saveOwnerGridCalibration(
                    playing,
                    OwnerGridCalibrationRequest(
                        anchorFrame = 1_882_784L, // committed anchor + 13 bars
                        intervalFrames = 16_352L,
                        primitivesApplied = listOf(com.ocbpautomixer.core.analysis.OwnerCalibrationPrimitive.BAR_INDEX_NUDGE),
                    ),
                )
            }
            assertEquals(OwnerDocumentOutcome.Saved, savedGrid)
            val savedCue = kotlinx.coroutines.runBlocking { fx.controller.saveOwnerCue(playing, 2_000_000L) }
            assertEquals(OwnerDocumentOutcome.Saved, savedCue)

            // Nothing re-planned: one row, the same record, the same published envelopes, and the
            // live deck still carries the grid it loaded.
            assertEquals(1, plans.getPlanHistory("controller-test", 10).size, "owner edits never write a MixPlan row")
            assertEquals(armedPlan.planId, plans.getLatestPlan("controller-test")!!.planId)
            assertEquals(armedRecord, plans.getLatestPlan("controller-test")!!.structureSchedule)
            assertEquals(armedEnvelopes, fx.audioEnginePort.lastPublishedSnapshot!!.envelopes)
            assertEquals(committed, fx.controller.state.value.decks.getValue(DeckId.DECK_1).beatGrid)

            // Cross the armed envelope: the cycle completes on its ORIGINAL geometry and the loop
            // re-arms the next cycle on the freed deck.
            fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, armedRecord.startAudibleFrame + 1L)
            waitUntil(timeoutMs = 5_000) {
                fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING
            }
            fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, armedRecord.endAudibleFrame + 1L)
            waitUntil(timeoutMs = 5_000) {
                fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.STOPPED
            }
            waitUntil(timeoutMs = 10_000) {
                // Pre-completion the armed snapshot ALREADY carries a DECK_2 envelope (the incoming
                // ramp), so envelope presence alone proves nothing. Plan-based evidence: a NEW
                // MixPlan row exists, recorded for the NEW playing reference (the track that just
                // crossed the boundary), with its own schedule start.
                val history = plans.getPlanHistory("controller-test", 10)
                val next = history.firstOrNull { it.planId != armedPlan.planId }
                val nextRecord = next?.structureSchedule
                history.size == 2 && next?.playingTrackId == completedTrackId && nextRecord != null &&
                    // `get`, not `getValue`: between the completion revoke and the new cycle's
                    // publish the envelopes map legitimately has no DECK_2 entry, and a throwing
                    // predicate inside waitUntil fails the test instead of retrying.
                    fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.get(DeckId.DECK_2)?.startFrame ==
                    nextRecord.startAudibleFrame
            }
            val history = plans.getPlanHistory("controller-test", 10)
            val nextPlan = history.first { it.planId != armedPlan.planId }
            assertEquals(2, history.size, "exactly one new MixPlan row — the re-armed next cycle")
            assertEquals(completedTrackId, nextPlan.playingTrackId, "the loop re-armed on the completed candidate")
            assertNotEquals(armedPlan.planId, nextPlan.planId)
            assertNotEquals(
                armedEnvelopes.getValue(DeckId.DECK_2).startFrame,
                fx.audioEnginePort.lastPublishedSnapshot!!.envelopes.getValue(DeckId.DECK_2).startFrame,
                "the DECK_2 envelope is the NEW cycle's outgoing ramp, not the pre-completion incoming one",
            )
            val mixCycleMessages = setOf(
                Command.MIX_CYCLE_REFUSED_MESSAGE,
                Command.MIX_CYCLE_FAILED_MESSAGE,
                Command.MIX_CYCLE_NO_GRID_MESSAGE,
                Command.MIX_CYCLE_NO_EXIT_MESSAGE,
            )
            fx.controller.state.value.decks.values.forEach { deck ->
                assertTrue(deck.statusMessage !in mixCycleMessages, "the cycle completed without a degrade")
            }
        } finally {
            fx.controller.onStop(DeckId.DECK_1)
            fx.deck1.stop()
            fx.deck2.stop()
        }
    }

    @Test
    fun `Story 8_7 - cue provenance survives the arm-time prompt rebuild on the persisted row`() {
        val fx = newMixCycleController(transitionPollIntervalMs = 50L, transitionMaxStalledPolls = 200)
        val playing = insertTrack(fx.database, "file:///playing.wav")
        val candidate = insertTrack(fx.database, "file:///candidate.wav")
        saveAnalysisRow(fx, playing, 120f, "8A", BeatGrid(0L, 24_000L))
        saveAnalysisRow(fx, candidate, 120f, "8A", BeatGrid(0L, 24_000L))
        seedCuedFixture(fx, playing)
        // A cue at the bar line 20 bars in (1_920_000; `barIndex = 21` on the 1-based reading),
        // far BEHIND the playhead parked at 4_600_000, 8_000 frames before the 4_608_000 Mix-Out
        // ceiling: nothing at the cue can anchor, so the planner records
        // `cue-no-viable-envelope` and the whole decision is the emergency prompt exit.
        val seeded = fx.analysisRepository.loadAnalysis(playing)!!
        fx.analysisRepository.saveAnalysis(playing, seeded.copy(ownerCueDoc = OwnerCueDoc.encode(
            OwnerCueDoc(exactFrame = 1_920_000L, snappedBarFrame = 1_920_000L, barIndex = 21L))))
        try {
            tapAndPlay(fx.controller, DeckId.DECK_1, playing, "Playing", source("playing"))
            waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).bpm == 120f }
            fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 4_600_000L)
            fx.controller.requestMixCycle(LibraryFilter(), DeckId.DECK_1, DeckId.DECK_2)
            val plans = MixPlanRepository(fx.database)
            waitUntil(timeoutMs = 8_000) { plans.getLatestPlan("controller-test")?.structureSchedule != null }
            val record = plans.getLatestPlan("controller-test")!!.structureSchedule!!
            assertEquals("prompt", record.mode, "the arm-time prompt rebuild is the executed shape")
            assertEquals(false, record.cueHonored)
            assertEquals("cue-no-viable-envelope", record.cueNotHonoredReason)
            assertEquals(1_920_000L, record.cueAnchorSourceFrame)
            assertEquals(false, record.ownerGridUsed, "a cue without a calibration is owner documents present")
        } finally {
            fx.controller.onStop(DeckId.DECK_1)
            fx.deck1.stop()
            fx.deck2.stop()
        }
    }

    @Test
    fun `Story 8_7 - an over-bound stretch through the controller is rejected and leaves no owner column`() {
        val fx = newMixCycleController()
        val trackId = insertTrack(fx.database, "file:///65.wav")
        val committed = BeatGrid(962_400L, 16_540L)
        val measured = BeatGridDoc.encode(BeatGridDoc(committed.startFrame, committed.intervalFrames, 0.9f, BeatGridDoc.GridSource.MEASURED))
        saveAnalysisRow(fx, trackId, 174f, "8A", committed, beatGridDoc = measured)
        val before = fx.analysisRepository.loadAnalysis(trackId)!!
        // Δ331 frames on the 16_540 interval: 331·50 = 16_550 > 16_540 — one frame past ±2%.
        val outcome = kotlinx.coroutines.runBlocking {
            fx.controller.saveOwnerGridCalibration(
                trackId,
                OwnerGridCalibrationRequest(anchorFrame = 962_400L, intervalFrames = 16_871L),
            )
        }
        assertEquals(
            OwnerDocumentOutcome.Rejected(OwnerDocumentOutcome.Rejected.Reason.INTERVAL_BOUND),
            outcome,
        )
        assertEquals(before, fx.analysisRepository.loadAnalysis(trackId), "a rejected bound writes nothing")
        assertNull(fx.analysisRepository.loadAnalysis(trackId)!!.ownerGridCalibrationDoc)
        fx.deck1.stop()
        fx.deck2.stop()
    }

    // ---- Story 8.7 review round 1 (F1): the OTHER reachable audition path — the audition lands
    // ---- on the armed/free deck while the reference deck is still PLAYING. The audition must stay
    // ---- a probe (never armed as the next candidate) and the loop must re-arm a FRESH pick.

    @Test
    fun `Story 8_7 F1 - an audition on the non-playing deck stays audible and the loop resumes when the probe ends`() {
        // The active filter makes the auditioned track UNPICKABLE ("Other" vs the set's "DnB"), so
        // the "never chosen" assertion can only fail if the audition armed ITSELF.
        val configStore = FakeLibraryConfigStore(LibraryConfig(activeFilter = LibraryFilter(genre = "DnB")))
        val fx = newMixCycleController(transitionMaxStalledPolls = 10_000, libraryConfigStore = configStore)
        val playing = insertTrack(fx.database, "file:///playing.wav")
        val candidate = insertTrack(fx.database, "file:///candidate.wav")
        val auditioned = insertTrack(fx.database, "file:///auditioned.wav")
        val spare1 = insertTrack(fx.database, "file:///spare1.wav")
        val spare2 = insertTrack(fx.database, "file:///spare2.wav")
        listOf(playing, candidate, spare1, spare2).forEach { id ->
            fx.database.tagsQueries.insertOrReplaceMerging(id, "DnB", "Artist", "Album", "2026")
        }
        fx.database.tagsQueries.insertOrReplaceMerging(auditioned, "Other", "Artist", "Album", "2026")
        saveAnalysisRow(fx, playing, 120f, "8A", BeatGrid(0L, 24_000L))
        saveAnalysisRow(fx, candidate, 120f, "8A", BeatGrid(0L, 24_000L))
        saveAnalysisRow(fx, auditioned, 120f, "9A", BeatGrid(0L, 24_000L))
        saveAnalysisRow(fx, spare1, 120f, "8A", BeatGrid(0L, 24_000L))
        saveAnalysisRow(fx, spare2, 120f, "8A", BeatGrid(0L, 24_000L))
        try {
            // Live set on DECK_2; the armed candidate loads onto DECK_1 (the non-playing deck).
            fx.controller.onToggleAutoDj()
            fx.audioEnginePort.setAudiblePosition(DeckId.DECK_2, 2_000_000L)
            tapEngineStart(fx.controller, DeckId.DECK_2, playing, "Playing", source("playing"))
            val plans = MixPlanRepository(fx.database)
            waitUntil(timeoutMs = 8_000) {
                plans.getLatestPlan("controller-test")?.structureSchedule != null &&
                    fx.controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId == candidate
            }
            val armedPlan = plans.getLatestPlan("controller-test")!!
            assertTrue(
                plans.getPlanHistory("controller-test", 10).none { it.chosenTrackId == auditioned },
                "precondition: the auditioned track is never part of the set before the audition",
            )

            // The editor's deck policy falls through `holding` → DECK_1 here (both decks carry a
            // track, the auditioned one is neither) and DECK_1 is not PLAYING → Direct, no confirm.
            fx.audioEnginePort.resetRecording()
            val transient = BeatGrid(0L, 20_000L)
            val outcome = kotlinx.coroutines.runBlocking {
                fx.controller.onAuditionTrack(
                    deckId = DeckId.DECK_1,
                    trackId = auditioned,
                    title = "Auditioned",
                    source = source("auditioned"),
                    transientGrid = transient,
                    startFrame = 500_000L,
                )
            }
            assertEquals(AuditionOutcome.Started, outcome)
            assertTrue(
                fx.audioEnginePort.recordedCalls().contains("seekResetDeckPosition(${DeckId.DECK_1}, 500000)"),
                "the audition sought to its cursor on the freed deck",
            )
            assertTrue(fx.audioEnginePort.recordedCalls().contains("setDecodedSourcePaused(${DeckId.DECK_1}, false)"))

            // THE CONTRACT: the probe is AUDIBLE and stays playing — the deck is not freed for a
            // fresh pick while the owner is listening. Bounded settle: several poll intervals.
            waitUntil(timeoutMs = 8_000) {
                val deck = fx.controller.state.value.decks.getValue(DeckId.DECK_1)
                deck.nowPlayingTrackId == auditioned && deck.transportState == DeckTransportState.PLAYING
            }
            Thread.sleep(600L)
            val probe = fx.controller.state.value.decks.getValue(DeckId.DECK_1)
            assertEquals(auditioned, probe.nowPlayingTrackId, "the probe must stay on the deck, audible")
            assertEquals(DeckTransportState.PLAYING, probe.transportState, "the probe must keep playing")
            assertEquals(transient, probe.beatGrid)
            assertEquals(DeckTransportState.PLAYING, fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState)
            // No fresh pick landed on the probe deck and the probe is never a MixPlan chosen track.
            assertEquals(1, plans.getPlanHistory("controller-test", 10).size, "no fresh cycle is armed over the probe")
            assertTrue(plans.getPlanHistory("controller-test", 10).none { it.chosenTrackId == auditioned })

            // End the probe (owner stop of the probe deck) — the set resumes from the still-playing
            // reference deck with a fresh pick onto the now-free probe deck.
            fx.controller.onStop(DeckId.DECK_1)
            waitUntil(timeoutMs = 10_000) {
                val history = plans.getPlanHistory("controller-test", 10)
                history.size == 2 && history.any {
                    it.planId != armedPlan.planId && it.playingTrackId == playing
                }
            }
            val fresh = plans.getPlanHistory("controller-test", 10).first { it.planId != armedPlan.planId }
            assertEquals(playing, fresh.playingTrackId, "the resume is relative to the still-playing reference")
            assertTrue(fresh.chosenTrackId != auditioned && fresh.chosenTrackId != playing)
            assertEquals(
                DeckTransportState.PLAYING,
                fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState,
                "no dead air: the reference kept playing through the probe and the resume",
            )
            waitUntil(timeoutMs = 8_000) {
                fx.controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId == fresh.chosenTrackId
            }
            assertTrue(
                fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState != DeckTransportState.HELD,
                "the freed deck receives the fresh pick, never an armed HELD probe",
            )
            assertTrue(plans.getPlanHistory("controller-test", 10).none { it.chosenTrackId == auditioned })
        } finally {
            fx.controller.onStop(DeckId.DECK_2)
            fx.deck1.stop()
            fx.deck2.stop()
        }
    }

    // ---- Story 8.7 review round 3 (2026-12-04): the audition-resume state machine's remaining
    // ---- edges — a failed audition load, a failed audition seek, and a replacement probe.

    @Test
    fun `Story 8_7 F-A - a failed audition load during an armed cycle restores the set`() {
        val openFailsForAudition = object : DecodePort {
            override fun canDecode(source: AudioSource): Boolean = true
            override fun openDecoder(source: AudioSource): TrackDecoder {
                if (source.uri.contains("bad-audition")) error("simulated open failure")
                return FakeTrackDecoder(5_000_000)
            }
        }
        val fx = newMixCycleController(decodePort = openFailsForAudition, transitionMaxStalledPolls = 10_000)
        val playing = insertTrack(fx.database, "file:///playing.wav")
        val candidate = insertTrack(fx.database, "file:///candidate.wav")
        val auditioned = insertTrack(fx.database, "file:///bad-audition.wav")
        val spare = insertTrack(fx.database, "file:///spare.wav")
        saveAnalysisRow(fx, playing, 120f, "8A", BeatGrid(0L, 24_000L))
        saveAnalysisRow(fx, candidate, 120f, "8A", BeatGrid(0L, 24_000L))
        saveAnalysisRow(fx, auditioned, 120f, "9A", BeatGrid(0L, 24_000L))
        saveAnalysisRow(fx, spare, 120f, "8A", BeatGrid(0L, 24_000L))
        try {
            fx.controller.onToggleAutoDj()
            fx.audioEnginePort.setAudiblePosition(DeckId.DECK_2, 2_000_000L)
            tapEngineStart(fx.controller, DeckId.DECK_2, playing, "Playing", source("playing"))
            val plans = MixPlanRepository(fx.database)
            waitUntil(timeoutMs = 8_000) {
                plans.getLatestPlan("controller-test")?.structureSchedule != null &&
                    fx.controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId == candidate
            }
            val armedPlan = plans.getLatestPlan("controller-test")!!

            val outcome = kotlinx.coroutines.runBlocking {
                fx.controller.onAuditionTrack(
                    deckId = DeckId.DECK_1,
                    trackId = auditioned,
                    title = "Bad",
                    source = source("bad-audition"),
                    transientGrid = BeatGrid(0L, 20_000L),
                    startFrame = 500_000L,
                )
            }
            // The editor's outcome stays honest: the audition failed…
            assertEquals(AuditionOutcome.Refused(AuditionOutcome.Refused.Reason.LOAD_FAILED), outcome)
            // …and the interrupted cycle is restored: a fresh pick relative to the still-playing
            // reference, with the reference deck still playing.
            waitUntil(timeoutMs = 12_000) {
                val history = plans.getPlanHistory("controller-test", 10)
                history.size == 2 && history.any { it.planId != armedPlan.planId && it.playingTrackId == playing }
            }
            assertEquals(
                DeckTransportState.PLAYING,
                fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState,
                "the reference keeps playing through the failed audition",
            )
            val fresh = plans.getPlanHistory("controller-test", 10).first { it.planId != armedPlan.planId }
            assertTrue(fresh.chosenTrackId != auditioned)
        } finally {
            fx.controller.onStop(DeckId.DECK_2)
            fx.deck1.stop()
            fx.deck2.stop()
        }
    }

    @Test
    fun `Story 8_7 F-B - a failed audition seek never suppresses the loop`() {
        val seekFailsForAudition = object : DecodePort {
            override fun canDecode(source: AudioSource): Boolean = true
            override fun openDecoder(source: AudioSource): TrackDecoder =
                if (source.uri.contains("bad-seek")) SeekFailingDecoder(5_000_000) else FakeTrackDecoder(5_000_000)
        }
        val fx = newMixCycleController(decodePort = seekFailsForAudition, transitionMaxStalledPolls = 10_000)
        val playing = insertTrack(fx.database, "file:///playing.wav")
        val candidate = insertTrack(fx.database, "file:///candidate.wav")
        val auditioned = insertTrack(fx.database, "file:///bad-seek.wav")
        val spare = insertTrack(fx.database, "file:///spare.wav")
        saveAnalysisRow(fx, playing, 120f, "8A", BeatGrid(0L, 24_000L))
        saveAnalysisRow(fx, candidate, 120f, "8A", BeatGrid(0L, 24_000L))
        saveAnalysisRow(fx, auditioned, 120f, "9A", BeatGrid(0L, 24_000L))
        saveAnalysisRow(fx, spare, 120f, "8A", BeatGrid(0L, 24_000L))
        try {
            fx.controller.onToggleAutoDj()
            fx.audioEnginePort.setAudiblePosition(DeckId.DECK_2, 2_000_000L)
            tapEngineStart(fx.controller, DeckId.DECK_2, playing, "Playing", source("playing"))
            val plans = MixPlanRepository(fx.database)
            waitUntil(timeoutMs = 8_000) {
                plans.getLatestPlan("controller-test")?.structureSchedule != null &&
                    fx.controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId == candidate
            }
            val armedPlan = plans.getLatestPlan("controller-test")!!

            val outcome = kotlinx.coroutines.runBlocking {
                fx.controller.onAuditionTrack(
                    deckId = DeckId.DECK_1,
                    trackId = auditioned,
                    title = "Bad seek",
                    source = source("bad-seek"),
                    transientGrid = BeatGrid(0L, 20_000L),
                    startFrame = 500_000L,
                )
            }
            assertEquals(AuditionOutcome.Refused(AuditionOutcome.Refused.Reason.LOAD_FAILED), outcome)
            // The probe never sounded, so no pending resume may be parked on it: the set is
            // restored instead of being suppressed indefinitely.
            waitUntil(timeoutMs = 12_000) {
                val history = plans.getPlanHistory("controller-test", 10)
                history.size == 2 && history.any { it.planId != armedPlan.planId && it.playingTrackId == playing }
            }
            assertEquals(
                DeckTransportState.PLAYING,
                fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState,
            )
        } finally {
            fx.controller.onStop(DeckId.DECK_2)
            fx.deck1.stop()
            fx.deck2.stop()
        }
    }

    @Test
    fun `Story 8_7 F-C - a replacement audition keeps the pending resume and stopping it restores the set`() {
        val fx = newMixCycleController(transitionMaxStalledPolls = 10_000)
        val playing = insertTrack(fx.database, "file:///playing.wav")
        val candidate = insertTrack(fx.database, "file:///candidate.wav")
        val firstProbe = insertTrack(fx.database, "file:///probe-a.wav")
        val secondProbe = insertTrack(fx.database, "file:///probe-b.wav")
        val spare = insertTrack(fx.database, "file:///spare.wav")
        saveAnalysisRow(fx, playing, 120f, "8A", BeatGrid(0L, 24_000L))
        saveAnalysisRow(fx, candidate, 120f, "8A", BeatGrid(0L, 24_000L))
        saveAnalysisRow(fx, firstProbe, 120f, "9A", BeatGrid(0L, 24_000L))
        saveAnalysisRow(fx, secondProbe, 120f, "9A", BeatGrid(0L, 24_000L))
        saveAnalysisRow(fx, spare, 120f, "8A", BeatGrid(0L, 24_000L))
        try {
            fx.controller.onToggleAutoDj()
            fx.audioEnginePort.setAudiblePosition(DeckId.DECK_2, 2_000_000L)
            tapEngineStart(fx.controller, DeckId.DECK_2, playing, "Playing", source("playing"))
            val plans = MixPlanRepository(fx.database)
            waitUntil(timeoutMs = 8_000) {
                plans.getLatestPlan("controller-test")?.structureSchedule != null &&
                    fx.controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId == candidate
            }
            val armedPlan = plans.getLatestPlan("controller-test")!!
            // Audition A lands on the armed/non-playing deck and parks the pending resume.
            val first = kotlinx.coroutines.runBlocking {
                fx.controller.onAuditionTrack(
                    DeckId.DECK_1, firstProbe, "A", source("probe-a"),
                    BeatGrid(0L, 20_000L), 500_000L,
                )
            }
            assertEquals(AuditionOutcome.Started, first)
            waitUntil(timeoutMs = 8_000) {
                fx.controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId == firstProbe
            }
            // Audition B replaces A on the same deck — the set still owes a resume.
            val second = kotlinx.coroutines.runBlocking {
                fx.controller.onAuditionTrack(
                    DeckId.DECK_1, secondProbe, "B", source("probe-b"),
                    BeatGrid(0L, 20_000L), 500_000L,
                )
            }
            assertEquals(AuditionOutcome.Started, second)
            waitUntil(timeoutMs = 8_000) {
                fx.controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId == secondProbe
            }
            // Stopping the final probe restores the set from the still-playing reference.
            fx.controller.onStop(DeckId.DECK_1)
            waitUntil(timeoutMs = 10_000) {
                val history = plans.getPlanHistory("controller-test", 10)
                history.size == 2 && history.any { it.planId != armedPlan.planId && it.playingTrackId == playing }
            }
            assertEquals(
                DeckTransportState.PLAYING,
                fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState,
                "no dead air: the reference kept playing through both probes",
            )
        } finally {
            fx.controller.onStop(DeckId.DECK_2)
            fx.deck1.stop()
            fx.deck2.stop()
        }
    }

    @Test
    fun `Story 8_7 F-D - a natural end-of-stream on an audition probe resumes the set`() {
        // The fake render port accepts every pushed frame (no ring backpressure), so a plain
        // FakeTrackDecoder would drain a 5-minute track in milliseconds. SlowEndingDecoder paces
        // each 4_096-frame chunk, keeping the reference genuinely PLAYING for the test's duration
        // while the short (480_000-frame ≈ 1.8 s paced) probe actually reaches isAtEndOfStream.
        val port = object : DecodePort {
            override fun canDecode(source: AudioSource): Boolean = true
            override fun openDecoder(source: AudioSource): TrackDecoder =
                if (source.uri.contains("probe-eos")) SlowEndingDecoder(totalFrames = 480_000)
                else SlowEndingDecoder(totalFrames = 48_000_000)
        }
        // The probe is unpickable ("Other"), so "never chosen" can only fail if it armed itself.
        val configStore = FakeLibraryConfigStore(LibraryConfig(activeFilter = LibraryFilter(genre = "DnB")))
        val fx = newMixCycleController(
            decodePort = port,
            transitionMaxStalledPolls = 10_000,
            libraryConfigStore = configStore,
            deckPush = { _, count -> count },
        )
        val playing = insertTrack(fx.database, "file:///playing.wav")
        val candidate = insertTrack(fx.database, "file:///candidate.wav")
        val probe = insertTrack(fx.database, "file:///probe-eos.wav")
        val spare = insertTrack(fx.database, "file:///spare.wav")
        listOf(playing, candidate, spare).forEach { id ->
            fx.database.tagsQueries.insertOrReplaceMerging(id, "DnB", "Artist", "Album", "2026")
        }
        fx.database.tagsQueries.insertOrReplaceMerging(probe, "Other", "Artist", "Album", "2026")
        saveAnalysisRow(fx, playing, 120f, "8A", BeatGrid(0L, 24_000L))
        saveAnalysisRow(fx, candidate, 120f, "8A", BeatGrid(0L, 24_000L))
        saveAnalysisRow(fx, probe, 120f, "9A", BeatGrid(0L, 24_000L))
        saveAnalysisRow(fx, spare, 120f, "8A", BeatGrid(0L, 24_000L))
        try {
            // The transport-sync loop is the only observer of natural EOS — it must be running.
            fx.controller.start()
            fx.controller.onToggleAutoDj()
            fx.audioEnginePort.setAudiblePosition(DeckId.DECK_2, 2_000_000L)
            tapEngineStart(fx.controller, DeckId.DECK_2, playing, "Playing", source("playing"))
            val plans = MixPlanRepository(fx.database)
            waitUntil(timeoutMs = 10_000) {
                plans.getLatestPlan("controller-test")?.structureSchedule != null &&
                    fx.controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId == candidate
            }
            val armedPlan = plans.getLatestPlan("controller-test")!!

            val outcome = kotlinx.coroutines.runBlocking {
                fx.controller.onAuditionTrack(
                    DeckId.DECK_1, probe, "Probe", source("probe-eos"), BeatGrid(0L, 20_000L), 0L,
                )
            }
            assertEquals(AuditionOutcome.Started, outcome)
            waitUntil(timeoutMs = 8_000) {
                val deck = fx.controller.state.value.decks.getValue(DeckId.DECK_1)
                deck.nowPlayingTrackId == probe && deck.transportState == DeckTransportState.PLAYING
            }
            // NO onStop here: the probe's own natural end-of-stream must resume the set.
            waitUntil(timeoutMs = 25_000) {
                val history = plans.getPlanHistory("controller-test", 10)
                history.size >= 2 && history.any { it.planId != armedPlan.planId && it.playingTrackId == playing }
            }
            assertEquals(
                DeckTransportState.PLAYING,
                fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState,
                "the reference deck keeps playing through the probe's natural end",
            )
            assertTrue(plans.getPlanHistory("controller-test", 10).none { it.chosenTrackId == probe })
        } finally {
            fx.controller.onStop(DeckId.DECK_2)
            fx.deck1.stop()
            fx.deck2.stop()
        }
    }

    private fun saveAnalysisRow(
        fx: MixCycleFixture,
        trackId: Long,
        bpm: Float?,
        key: String?,
        grid: BeatGrid?,
        /** Diagnosis fix 2026-09-15: the analysis lane's VERIFIED decoded length for that track — a
         *  test supplies it to prove the planner sizes the runway against ground truth, not the
         *  decoder's (possibly inflated) header-reported totalFrames. Default null: the row carries
         *  no verification, the planner falls back to the decoder total, exactly like a legacy
         *  pre-fix or fast-path-analyzed track. */
        decodedTotalFrames: Long? = null,
        /** Story 5-3: every seeded mix-cycle row is waveform-bearing by default — a waveform-less
         *  CURRENT_VERSION row escalates to detection under the resolver's AC-4 gate, and these
         *  tests' premise is the cache lane (the engine's awaitAnalysis fast path hits resolve too). */
        waveformOverview: List<Float>? = listOf(0.25f, 0.5f, 1f, 0.5f),
        /** Story 6.2: alongside the waveform, every seeded mix-cycle row carries a structure
         *  fingerprint by default — the resolver's AC-7 gate escalates a waveform-bearing row with no
         *  fingerprint, and these tests' premise is the cache lane. A test that wants to exercise the
         *  escalation itself passes `structureFingerprint = null`. */
        structureFingerprint: String? = StructureSignals.FINGERPRINT,
        /** Story 6.2 code review 2026-10-19: a fully-analyzed cache row must also carry a derived doc,
         *  or the resolver's new doc-absence gate escalates it into a (fake-port) detection that never
         *  writes a doc. Defaults to a BPM-fallback marker built from the seeded grid (or a marked
         *  low-confidence doc when the row carries no grid). */
        beatGridDoc: List<Byte>? = grid?.let {
            BeatGridDoc.encode(BeatGridDoc(it.startFrame, it.intervalFrames, 1f, BeatGridDoc.GridSource.BPM_FALLBACK))
        } ?: BeatGridDoc.encode(BeatGridDoc(0L, 0L, 0f, BeatGridDoc.GridSource.LOW_CONFIDENCE)),
    ) {
        fx.analysisRepository.saveAnalysis(
            trackId,
            AnalysisResult(
                analysisVersion = AnalysisResult.CURRENT_VERSION,
                bpm = bpm,
                musicalKey = key,
                beatGrid = grid,
                decodedTotalFrames = decodedTotalFrames,
                waveformOverview = waveformOverview,
                structureFingerprint = structureFingerprint,
                beatGridDoc = beatGridDoc,
            ),
        )
    }

    private fun insertAnalyzedCandidate(fx: MixCycleFixture, uri: String, bpm: Float): Long {
        val id = insertTrack(fx.database, uri)
        saveAnalysisRow(fx, id, bpm = bpm, key = "8A", grid = BeatGrid.fromBpm(bpm, 48_000))
        return id
    }

    /**
     * Test helper (spec: track-tap-loads-stopped, 2026-10-15): a tap now only LOADS — the deck
     * projects STOPPED with identity intact and no sound. Playback start belongs to AUTO MIX (when
     * engaged) or to the user otherwise. This helper reproduces the OLD tap-then-playing sequence
     * explicitly for the many pre-existing tests whose PREMISE is "a deck is playing" but whose
     * SUBJECT is something else (EQ, tempo, envelopes, session, skip, scans): tap to load, wait for
     * the load to land on the deck's identity, toggle play via [MixerController.onPlayPause], and
     * wait for the deck to actually project PLAYING. Use it only where the tap is the seed of a
     * DISENGAGED deck; an engaged freed deck is started by the engine, never by this helper.
     */
    private fun tapAndPlay(
        controller: MixerController,
        deckId: DeckId,
        trackId: Long,
        title: String,
        source: AudioSource,
    ) {
        controller.onTrackTap(deckId, trackId, title, source)
        waitUntil(timeoutMs = 8_000) {
            controller.state.value.decks.getValue(deckId).nowPlayingTrackId == trackId
        }
        controller.onPlayPause(deckId)
        waitUntil(timeoutMs = 8_000) {
            controller.state.value.decks.getValue(deckId).transportState == DeckTransportState.PLAYING
        }
    }

    /**
     * Test helper (spec: track-tap-loads-stopped, 2026-10-15): the ENGAGED context twin of
     * [tapAndPlay]. With AUTO MIX engaged and nothing playing, a tap engine-starts the tapped
     * track (unpause + play + DeckPlaying) — so this must NOT call [MixerController.onPlayPause]
     * afterwards (that would PAUSE the already-started deck). Tap, then wait for the engine to
     * bring the deck to PLAYING. Use it where AUTO MIX is engaged before the tap; use [tapAndPlay]
     * where the tap seeds a DISENGAGED deck.
     */
    private fun tapEngineStart(
        controller: MixerController,
        deckId: DeckId,
        trackId: Long,
        title: String,
        source: AudioSource,
    ) {
        controller.onTrackTap(deckId, trackId, title, source)
        waitUntil(timeoutMs = 8_000) {
            controller.state.value.decks.getValue(deckId).nowPlayingTrackId == trackId
        }
        waitUntil(timeoutMs = 8_000) {
            controller.state.value.decks.getValue(deckId).transportState == DeckTransportState.PLAYING
        }
    }

    /**
     * Arms one full transition: analyzed 128-BPM playing track tapped onto DECK_1 (audible parked
     * at 45_000), analyzed 127-BPM candidate committed-but-held onto DECK_2 with default pacing.
     */
    /**
     * Story 7.4 (AD-29/AD-33): a program-capable engine receives the WHOLE blend in one activation,
     * and the controller only observes. The release is fed back by the render side and mirrored into
     * state; completion still runs the controller-owned cleanup (stop the outgoing deck).
     */
    @Test
    fun `Story 7_4 - a program-capable engine receives the whole blend once and its release is observed`() {
        val fx = newMixCycleController()
        fx.audioEnginePort.blendProgramsSupported = true
        armOn(fx)

        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.activatedPrograms().isNotEmpty() }
        val program = fx.audioEnginePort.activatedPrograms().single()
        assertEquals(2, program.decks.size, "both decks' whole movement is committed in ONE program")
        assertNotNull(program.programFor(DeckId.DECK_1))
        assertNotNull(program.programFor(DeckId.DECK_2))
        val gate = assertNotNull(program.gate, "the release is committed as a gate frame")
        assertTrue(
            fx.audioEnginePort.recordedCalls().none { it == "setDecodedSourcePaused(DECK_2, false)" },
            "the incoming deck must not be started by a controller tick - the committed gate releases it",
        )

        // The render side reports the release it actually executed; the controller mirrors it.
        fx.audioEnginePort.setBlendFeedback(
            DeckId.DECK_2,
            DeckProgramFeedback(
                revision = program.revision,
                sourceGeneration = 0L,
                sourceOriginFrames = 0L,
                audibleOriginFrames = 0L,
                audiblePositionFrames = 0L,
                sourcePositionFrames = null,
                rateEpoch = 1f,
                releaseFrame = gate.frameInclusive,
                outcome = BlendOutcome.REACHED,
            ),
        )
        waitUntil(timeoutMs = 8_000) {
            fx.audioEnginePort.recordedCalls().contains("setDecodedSourcePaused(DECK_2, false)")
        }

        // Past the last committed frame the blend completes and the controller stops the outgoing deck.
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 6_000_000L)
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.STOPPED
        }
    }

    /** Story 7.4 (AD-32): a user stop wins over automation - the committed program is withdrawn. */
    @Test
    fun `Story 7_4 - interrupting an armed blend withdraws the committed program`() {
        val fx = newMixCycleController()
        fx.audioEnginePort.blendProgramsSupported = true
        armOn(fx)
        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.activatedPrograms().isNotEmpty() }

        fx.controller.onStop(DeckId.DECK_1)

        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.cancelledProgramDecks().isNotEmpty() }
        assertTrue(
            fx.audioEnginePort.cancelledProgramDecks().contains(DeckId.DECK_1),
            "the stopped deck's program entry must be withdrawn",
        )
    }

    /**
     * Story 7.4 (AD-34): a mid-blend gain takeover is represented as an ownership-mask flip on the
     * SAME revision — the unmasked control's committed curves are carried through unchanged, so a
     * takeover never renumbers or re-plans the blend.
     */
    @Test
    fun `Story 7_4 - a mid-blend gain takeover masks that control on the same program revision`() {
        val fx = newMixCycleController(transitionPollIntervalMs = 10L, transitionMaxStalledPolls = 2)
        fx.audioEnginePort.blendProgramsSupported = true
        armOn(fx)
        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.activatedPrograms().isNotEmpty() }
        val armed = fx.audioEnginePort.activatedPrograms().last()

        fx.controller.onGainChanged(DeckId.DECK_1, 0.25f)

        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.activatedPrograms().size == 2 }
        val masked = fx.audioEnginePort.activatedPrograms().last()
        assertEquals(armed.revision, masked.revision, "AD-34: a mask flip must not renumber the program")
        assertTrue(
            masked.programFor(DeckId.DECK_1)!!.isOwned(BlendControl.GAIN),
            "the taken gain must be masked for the deck the user touched",
        )
        assertFalse(masked.programFor(DeckId.DECK_2)!!.isOwned(BlendControl.GAIN), "the other deck is untouched")
        assertEquals(
            armed.programFor(DeckId.DECK_1)!!.gain,
            masked.programFor(DeckId.DECK_1)!!.gain,
            "a mask flip must not alter the committed gain curve",
        )
        assertEquals(
            armed.programFor(DeckId.DECK_2)!!,
            masked.programFor(DeckId.DECK_2)!!,
            "the unmasked deck's whole committed program entry is unchanged",
        )
    }

    /**
     * Story 7.4 (AC-4/AD-34): the 3 s hand-back ramps from the user's actual value onto the
     * COMMITTED curve's value at the resume window's end (arrival invariant), then releases the
     * mask — no phase snap and no premature handoff.
     */
    @Test
    fun `Story 7_4 - the gain hand-back ramps onto the committed curve and then releases the mask`() {
        val fx = newMixCycleController(
            transitionPollIntervalMs = 10L,
            transitionMaxStalledPolls = 2,
            automationResumeDelayMs = 20L,
        )
        fx.audioEnginePort.blendProgramsSupported = true
        armOn(fx)
        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.activatedPrograms().isNotEmpty() }
        val armed = fx.audioEnginePort.activatedPrograms().last()

        fx.controller.onGainChanged(DeckId.DECK_1, 0.25f)
        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.activatedPrograms().size == 2 }

        val handedBack = FakeClock(fx.audioEnginePort, DeckId.DECK_1).use {
            waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.activatedPrograms().size >= 3 }
            fx.audioEnginePort.activatedPrograms().last()
        }
        assertEquals(armed.revision, handedBack.revision, "the hand-back stays on the same revision")
        assertFalse(
            handedBack.programFor(DeckId.DECK_1)!!.isOwned(BlendControl.GAIN),
            "after the hand-back the blend drives the deck's gain again",
        )

        // AD-4 arrival invariant: the resume ramp STARTS at the value the user left the gain at and
        // ENDS at the committed curve's value for that same frame.
        val curve = handedBack.programFor(DeckId.DECK_1)!!.gain
        val resume = fx.audioEnginePort.publishedEnvelopes()
            .mapNotNull { it[DeckId.DECK_1] }
            .lastOrNull { it.startGain == 0.25f && it.endGain != it.startGain }
        assertNotNull(resume, "the hand-back must publish a ramp from the user's held value")
        assertEquals(0.25f, resume.startGain)
        assertFloatEquals(curve.gainAt(resume.endFrame), resume.endGain, 0.0001f)
    }

    /**
     * Story 7.5 (AC-1, approved 2026-10-31 rule): the program delivery runs the audible-intro
     * policy — the plan starts at S = A − R, the incoming curve is compiled UNSHIFTED
     * (`incomingShiftFrames = 0`) so the run-up is audibly live from the deck start, and the total
     * envelope covers D = max(W, R). The UI mirror carries the same unshifted shape (no silent
     * hold on the gain readback). Fixture numbers follow the Story 3.9/3.10 math: playing grid
     * 128 BPM (interval 22_500, bar 90_000), fake totalFrames 5_000_000, audible 45_000, and a
     * phase-anchored 127-BPM candidate whose grid anchor lands half a beat in (11_250 source
     * frames → the run-up R in audible space at the locked tempo 128/127).
     */
    @Test
    fun `Story 7_5 - the program blend keeps the run-up audibly live with the total window from S`() {
        val fx = newMixCycleController(
            transitionPollIntervalMs = 1_000L,
            transitionMaxStalledPolls = 10_000,
        )
        fx.audioEnginePort.blendProgramsSupported = true
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        // Phase-anchored candidate: the intro grooves half a beat in, so the run-up R is nonzero.
        val candidateGrid = BeatGrid.fromBpm(127f, 48_000, startFrame = 11_250L)
        val candidateId = insertTrack(fx.database, "file:///c.wav")
        saveAnalysisRow(fx, candidateId, bpm = 127f, key = "8A", grid = candidateGrid)
        fx.controller.start()
        tapAndPlay(fx.controller, DeckId.DECK_1, playingId, "P", source("p"))
        waitUntil(timeoutMs = 8_000) { fx.controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames > 0 }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 45_000L)

        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)

        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.activatedPrograms().isNotEmpty() }
        val program = fx.audioEnginePort.activatedPrograms().last()

        // The same lanes the controller used: run-up R at the locked tempo 128/127, alignment A on
        // the playing grid's bar, S = A - R, D = max(W, R) = W here.
        val lockedTempo = 128f / 127f
        val runUpFrames = BarPhaseMath.nextBarBoundaries(candidateGrid, lockedTempo, fromFrameInclusive = 0L, count = 1).first()
        val window = 1_440_000L // 16 bars at 128 BPM/48 kHz
        val totalDuration = maxOf(window, runUpFrames)
        val expectedAlignment = 3_510_000L // latest bar admitting the FULL envelope with the run-up included
        val expectedStart = expectedAlignment - runUpFrames
        val gate = assertNotNull(program.gate)
        assertEquals(expectedStart, gate.frameInclusive, "the release gate sits at the Audible Blend Start S")

        // Cancellation-safe latching assert of the audible-intro geometry: the incoming deck's
        // curve is audibly live THROUGH the run-up (gain > 0 long before the alignment), while
        // the OLD delivery would have held 0 below the alignment frame.
        val incoming = program.programFor(DeckId.DECK_2)!!
        assertEquals(0f, incoming.gain.gainAt(0L), "the intro starts at the ramp's low end (audible blend start)")
        assertTrue(
            incoming.gain.gainAt(runUpFrames / 2) > 0f,
            "the run-up is audibly rising - the old silent pre-roll held 0 through this span",
        )
        assertFloatEquals(1f, incoming.gain.gainAt(totalDuration), 0.001f)
        assertTrue(
            incoming.gain.gainAt(totalDuration - 1L) > 0.99f,
            "the incoming curve reaches parity at the end of the total duration D = max(W, R)",
        )
        // The playing deck's fade runs over the SAME total envelope from S:
        val playing = program.programFor(DeckId.DECK_1)!!
        assertFloatEquals(1f, playing.gain.gainAt(expectedStart), 0.0001f)
        assertFloatEquals(0f, playing.gain.gainAt(expectedStart + totalDuration), 0.0001f)

        assertTrue(
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId == candidateId,
            "the candidate commits as usual",
        )
        // The control mirror is the UNSHIFTED committed shape (true-state: it is what the program
        // actually evaluates).
        assertEquals(
            GainRamp(0L, totalDuration, 0f, 1f),
            fx.audioEnginePort.lastPublishedSnapshot!!.envelopes.getValue(DeckId.DECK_2),
        )
    }

    /**
     * Story 7.4 (AC-4/AD-34): an EQ band takeover inside a blend is masked, and its hand-back glides
     * the authoritative value back onto the committed curve's value before releasing the mask.
     * Bass Swap is used because it is the pattern that actually commits a bass curve.
     */
    @Test
    fun `Story 7_4 - an EQ band takeover is masked and its hand-back rejoins the committed curve`() {
        val fx = newMixCycleController(
            transitionPollIntervalMs = 10L,
            transitionMaxStalledPolls = 2,
            automationResumeDelayMs = 20L,
            transitionPatternSelector = { BassSwapPattern },
        )
        fx.audioEnginePort.blendProgramsSupported = true
        armOn(fx)
        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.activatedPrograms().isNotEmpty() }
        val armed = fx.audioEnginePort.activatedPrograms().last()
        val committedCurve = assertNotNull(
            armed.programFor(DeckId.DECK_1)!!.eq[EqBand.BASS],
            "bass-swap commits a bass curve for the outgoing deck",
        )

        fx.controller.onEqChanged(DeckId.DECK_1, EqBand.BASS, 0.9f)
        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.activatedPrograms().size == 2 }
        assertEquals(armed.revision, fx.audioEnginePort.activatedPrograms().last().revision)
        assertTrue(fx.audioEnginePort.activatedPrograms().last().programFor(DeckId.DECK_1)!!.isOwned(BlendControl.EQ_BASS))
        assertEquals(0.9f, fx.controller.state.value.decks.getValue(DeckId.DECK_1).eq.bass)

        val handedBack = FakeClock(fx.audioEnginePort, DeckId.DECK_1).use {
            waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.activatedPrograms().size >= 3 }
            fx.audioEnginePort.activatedPrograms().last()
        }
        assertFalse(handedBack.programFor(DeckId.DECK_1)!!.isOwned(BlendControl.EQ_BASS))
        // The committed curve is flat (0.5) before the bass ramp starts, so the band must have
        // glided away from the user's 0.9 back toward it rather than snapping to it in one step.
        assertFloatEquals(committedCurve.valueAt(0L), 0.5f, 0.0001f)
        assertFloatEquals(fx.controller.state.value.decks.getValue(DeckId.DECK_1).eq.bass, 0.5f, 0.02f)
    }

    /**
     * Story 7.4 Task 7 (ENH NFR-E, AD-28): delivering a whole blend runs no analysis and writes no
     * MP3 tag — the program channel is a pure delivery change. Counters, not prose.
     */
    @Test
    fun `Story 7_4 - a full program blend re-detects nothing and writes no tags`() {
        val detection = CountingDetectionPort()
        val fx = newMixCycleController(
            transitionPollIntervalMs = 10L,
            transitionMaxStalledPolls = 2,
            detectionPort = detection,
        )
        fx.audioEnginePort.blendProgramsSupported = true
        armOn(fx)
        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.activatedPrograms().isNotEmpty() }
        // Baseline AFTER the arm: the blend's own delivery must add nothing.
        val baselineDetections = detection.calls
        val baselineTagWrites = fx.tagWriter.writes.size

        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 6_000_000L)
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.STOPPED
        }

        assertEquals(baselineDetections, detection.calls, "a blend must not launch any detection work")
        assertEquals(baselineTagWrites, fx.tagWriter.writes.size, "a blend must never write an MP3 tag")
    }

    // -----------------------------------------------------------------------
    // Story 7_4 CAP-2 (widened 2026-11-09; spec: spec-epic7-live-session-followups
    // story 2, "restore per-frame blend automation readback"): during a committed
    // program the UI's GAIN readback AND every driven EQ band must follow the
    // committed curves per observation tick (published through the existing mirror
    // paths), ownership-masked per control AND per band. The arm-time mirror only
    // carries phases.first() per deck — which animated the incoming run-up and froze
    // the outgoing fader at 1.00 (owner stills 19:19:47-19:34:37) — and the program
    // lane publishes NOTHING for EQ (owner 2026-11-09: "bass EQ ... not in sync"),
    // so the readback must be evaluated continuously while the program is live.
    // -----------------------------------------------------------------------

    /** The mirror's flat-hold marker: start == end (a per-tick published evaluation). */
    private fun stateDeck(fx: MixCycleFixture, deckId: DeckId) =
        fx.controller.state.value.decks.getValue(deckId)

    private fun readbackFollows(fx: MixCycleFixture, deckId: DeckId, curveValue: Float): Boolean {
        val deck = stateDeck(fx, deckId)
        val mirror = deck.gainEnvelope ?: return false
        return mirror.startGain == mirror.endGain &&
            // Pin the readback's actual shape, not merely "any value-flat ramp": a user static
            // hold is also a value-flat GainRamp (a long hold span) and must never satisfy this
            // probe — only the per-tick readback's (0..1)-frame flat hold may.
            mirror.startFrame == 0L && mirror.endFrame == 1L &&
            kotlin.math.abs(mirror.startGain - curveValue) < 0.001f
    }

    @Test
    fun `Story 7_4 CAP-2 - program readback follows the committed gain and driven EQ curves on both decks`() {
        val fx = newMixCycleController(
            transitionPollIntervalMs = 10L,
            transitionMaxStalledPolls = 500,
            transitionPatternSelector = { BassSwapPattern },
        )
        fx.audioEnginePort.blendProgramsSupported = true
        armOn(fx)
        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.activatedPrograms().isNotEmpty() }
        val program = fx.audioEnginePort.activatedPrograms().last()
        val outgoing = program.programFor(DeckId.DECK_1)!!
        val incoming = program.programFor(DeckId.DECK_2)!!

        // Phase 0: the incoming deck's readback sits at its committed evaluation (silent hold at
        // the ramp's low end while the held deck waits for the gate) — a per-tick flat mirror,
        // not the non-flat arm-time run-up ramp. (The outgoing deck's phase-0 hold is flat at 1.0
        // BOTH ways — arm-time mirror and per-tick — so it carries no distinguishing evidence and
        // is asserted only in the phase-1 stages below.)
        waitUntil(timeoutMs = 8_000) {
            readbackFollows(fx, DeckId.DECK_2, incoming.gain.gainAt(0L))
        }

        // Phase 0 -> phase 1: park both decks deep into the fade — where the arm-time-only
        // mirror could never reach. The outgoing fader must leave 1.00 and track the committed
        // fall; the incoming must keep rising.
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 4_500_000L)
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_2, 300_000L)
        waitUntil(timeoutMs = 8_000) {
            readbackFollows(fx, DeckId.DECK_1, outgoing.gain.gainAt(4_500_000L)) &&
                readbackFollows(fx, DeckId.DECK_2, incoming.gain.gainAt(300_000L))
        }

        // The driven EQ band follows the same way — a program curve evaluated per tick, not the
        // stale arm value. BassSwap drives each deck's BASS curve only.
        val outgoingBass = outgoing.eq.getValue(EqBand.BASS)
        val incomingBass = incoming.eq.getValue(EqBand.BASS)
        waitUntil(timeoutMs = 8_000) {
            val d1 = stateDeck(fx, DeckId.DECK_1)
            val d2 = stateDeck(fx, DeckId.DECK_2)
            kotlin.math.abs(d1.eq.bass - outgoingBass.valueAt(4_500_000L)) < 0.001f &&
                kotlin.math.abs(d2.eq.bass - incomingBass.valueAt(300_000L)) < 0.001f
        }

        // The program-driven controls wear the automation-glow state again (UX-DR17/DR23 — glow
        // and automation-engaged TalkBack are projections of these flags in the UI).
        val d1 = stateDeck(fx, DeckId.DECK_1)
        val d2 = stateDeck(fx, DeckId.DECK_2)
        assertEquals(true, d1.automationEngaged.getValue(ControlId.GAIN))
        assertEquals(true, d2.automationEngaged.getValue(ControlId.GAIN))
        assertEquals(true, d1.automationEngaged.getValue(ControlId.EQ_BASS))
        assertEquals(true, d2.automationEngaged.getValue(ControlId.EQ_BASS))

        // Per-frame: a later parking spot moves every readback again.
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 4_740_000L)
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_2, 1_300_000L)
        waitUntil(timeoutMs = 8_000) {
            readbackFollows(fx, DeckId.DECK_1, outgoing.gain.gainAt(4_740_000L)) &&
                readbackFollows(fx, DeckId.DECK_2, incoming.gain.gainAt(1_300_000L)) &&
                kotlin.math.abs(stateDeck(fx, DeckId.DECK_1).eq.bass - outgoingBass.valueAt(4_740_000L)) < 0.001f &&
                kotlin.math.abs(stateDeck(fx, DeckId.DECK_2).eq.bass - incomingBass.valueAt(1_300_000L)) < 0.001f
        }
    }

    /**
     * Story 7_4 CAP-2 (AD-34): a user takeover wins PER CONTROL and PER BAND — the per-tick
     * readback pauses for exactly that control/band while the blend keeps publishing every other
     * one, and resumes once the AD-4 hand-back rejoins the committed curve and releases the mask.
     */
    @Test
    fun `Story 7_4 CAP-2 - a user-taken control or band wins, per-tick readback pauses for it and resumes on hand-back`() {
        val fx = newMixCycleController(
            transitionPollIntervalMs = 10L,
            transitionMaxStalledPolls = 500,
            // 1 s: comfortably longer than the takeover-window assertions below (which stay
            // race-free), so the AD-4 resume cannot glide over them; the hand-back itself is
            // exercised after the FakeClock starts.
            automationResumeDelayMs = 1_000L,
            transitionPatternSelector = { BassSwapPattern },
        )
        fx.audioEnginePort.blendProgramsSupported = true
        armOn(fx)
        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.activatedPrograms().isNotEmpty() }
        val program = fx.audioEnginePort.activatedPrograms().last()
        val outgoing = program.programFor(DeckId.DECK_1)!!
        val incoming = program.programFor(DeckId.DECK_2)!!
        val committedGain = outgoing.gain
        val committedBass = outgoing.eq.getValue(EqBand.BASS)

        // Get the per-tick readback live at a parked phase-1 position first.
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 4_500_000L)
        waitUntil(timeoutMs = 8_000) { readbackFollows(fx, DeckId.DECK_1, committedGain.gainAt(4_500_000L)) }
        // Park deck 2 NOW (before the takeover): its arm-time mirror is already non-null, so only
        // a curve-evaluated flat readback at a non-trivial position proves the loop keeps ticking
        // while deck 1's control is user-owned below (the old `!= null` wait was vacuous).
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_2, 300_000L)
        waitUntil(timeoutMs = 8_000) { readbackFollows(fx, DeckId.DECK_2, incoming.gain.gainAt(300_000L)) }

        // The user takes deck 1's GAIN — the user value wins, the flag drops with the hold, and
        // the mask republishes on the same revision. Wait on the mask STATE, not a raw program
        // count: a same-size bump could otherwise be satisfied by an unrelated republish.
        fx.controller.onGainChanged(DeckId.DECK_1, 0.25f)
        waitUntil(timeoutMs = 8_000) {
            fx.audioEnginePort.activatedPrograms().last().programFor(DeckId.DECK_1)!!.isOwned(BlendControl.GAIN)
        }
        assertEquals(program.revision, fx.audioEnginePort.activatedPrograms().last().revision)
        assertEquals(false, stateDeck(fx, DeckId.DECK_1).automationEngaged.getValue(ControlId.GAIN))
        assertEquals(0.25f, stateDeck(fx, DeckId.DECK_1).gain)

        // Moving the observed position must NOT re-publish the taken control's readback: the
        // user hold cleared the mirror and nothing automation-side may resurrect it. Deck 2's
        // per-tick readback keeps tracking meanwhile (loop-liveness contrast).
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 4_740_000L)
        waitUntil(timeoutMs = 8_000) { readbackFollows(fx, DeckId.DECK_2, incoming.gain.gainAt(300_000L)) }
        Thread.sleep(80)
        assertNull(
            stateDeck(fx, DeckId.DECK_1).gainEnvelope,
            "a user-taken gain must stay user-owned: no per-tick mirror resurrection",
        )
        assertEquals(0.25f, stateDeck(fx, DeckId.DECK_1).gain)

        // Per-control/per-band independence: the OTHER deck's unmasked readback keeps tracking
        // through a position move of its own.
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_2, 1_300_000L)
        waitUntil(timeoutMs = 8_000) { readbackFollows(fx, DeckId.DECK_2, incoming.gain.gainAt(1_300_000L)) }

        // The user takes deck 1's BASS band — per-band masking, same discipline; wait on the
        // mask STATE (explicit per-band bit + same revision), never a bare program count.
        fx.controller.onEqChanged(DeckId.DECK_1, EqBand.BASS, 0.9f)
        waitUntil(timeoutMs = 8_000) {
            val last = fx.audioEnginePort.activatedPrograms().last()
            last.revision == program.revision &&
                last.programFor(DeckId.DECK_1)!!.isOwned(BlendControl.EQ_BASS)
        }
        assertEquals(false, stateDeck(fx, DeckId.DECK_1).automationEngaged.getValue(ControlId.EQ_BASS))
        Thread.sleep(80)
        assertEquals(0.9f, stateDeck(fx, DeckId.DECK_1).eq.bass, "a taken band keeps the user's value")

        // AD-4 hand-back: after the resume delay the taken controls glid back onto the committed
        // curves, the masks are released (BOTH bits off the last program), and per-tick readback
        // publishing resumes. Park deck 1 near the arm position FIRST: the clocks-marched resume
        // needs ~48k frames of runway to cross its landing frame, and parking close to the program
        // end would let the FakeClock finish the whole blend before the hand-backs release.
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 45_000L)
        FakeClock(fx.audioEnginePort, DeckId.DECK_1).use {
            waitUntil(timeoutMs = 8_000) {
                val last = fx.audioEnginePort.activatedPrograms().last()
                val deckProgram = last.programFor(DeckId.DECK_1)!!
                last.revision == program.revision &&
                    !deckProgram.isOwned(BlendControl.GAIN) && !deckProgram.isOwned(BlendControl.EQ_BASS)
            }
        }
        // Story 7_4 CAP-2 (review): the mask releases with the flag re-engaged AND the landing
        // mirror already in place — never engaged-with-null-mirror (the engaged UI reads the
        // MIRROR and would fail closed to identity for up to one tick).
        waitUntil(timeoutMs = 8_000) {
            val d1 = stateDeck(fx, DeckId.DECK_1)
            d1.automationEngaged.getValue(ControlId.GAIN) && d1.gainEnvelope != null
        }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 4_740_000L)
        waitUntil(timeoutMs = 8_000) {
            readbackFollows(fx, DeckId.DECK_1, committedGain.gainAt(4_740_000L)) &&
                kotlin.math.abs(stateDeck(fx, DeckId.DECK_1).eq.bass - committedBass.valueAt(4_740_000L)) < 0.001f
        }
        assertEquals(true, stateDeck(fx, DeckId.DECK_1).automationEngaged.getValue(ControlId.GAIN))
        assertEquals(true, stateDeck(fx, DeckId.DECK_1).automationEngaged.getValue(ControlId.EQ_BASS))
    }

    /**
     * Story 7_4 CAP-2: readback is fail-closed — missing position evidence publishes nothing (no
     * invented values), the observer keeps running, and a recovered position resumes publishing.
     */
    @Test
    fun `Story 7_4 CAP-2 - readback is fail-closed on missing position evidence and resumes after recovery`() {
        val fx = newMixCycleController(
            transitionPollIntervalMs = 10L,
            transitionMaxStalledPolls = 500,
            transitionPatternSelector = { BassSwapPattern },
        )
        fx.audioEnginePort.blendProgramsSupported = true
        armOn(fx)
        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.activatedPrograms().isNotEmpty() }
        val program = fx.audioEnginePort.activatedPrograms().last()
        val committedGain = program.programFor(DeckId.DECK_1)!!.gain
        val committedBass = program.programFor(DeckId.DECK_1)!!.eq.getValue(EqBand.BASS)

        // Converge at a phase-1 position so the mirrors carry knowable values.
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 4_500_000L)
        waitUntil(timeoutMs = 8_000) { readbackFollows(fx, DeckId.DECK_1, committedGain.gainAt(4_500_000L)) }

        // Pull the position evidence away (-1 = no render position): no new publications...
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, -1L)
        Thread.sleep(80)
        val frozenMirror = stateDeck(fx, DeckId.DECK_1).gainEnvelope
        assertNotNull(frozenMirror)
        assertEquals(
            committedGain.gainAt(4_500_000L),
            frozenMirror.startGain,
            "no position evidence - no invented readback value (the last evaluated truth is held)",
        )
        assertFloatEquals(
            committedBass.valueAt(4_500_000L),
            stateDeck(fx, DeckId.DECK_1).eq.bass,
        )

        // ...and the observer itself is intact: a recovered position resumes publishing per tick.
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 4_740_000L)
        waitUntil(timeoutMs = 8_000) { readbackFollows(fx, DeckId.DECK_1, committedGain.gainAt(4_740_000L)) }
    }

    /** Story 7_4 CAP-2: undriven bands are never touched by the readback (no spurious writes). */
    @Test
    fun `Story 7_4 CAP-2 - a program that drives no EQ publishes no EQ readback so untouched bands stay put`() {
        val fx = newMixCycleController(
            transitionPollIntervalMs = 10L,
            transitionMaxStalledPolls = 500,
        )
        fx.audioEnginePort.blendProgramsSupported = true
        armOn(fx)
        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.activatedPrograms().isNotEmpty() }
        val program = fx.audioEnginePort.activatedPrograms().last()
        val outgoingGain = program.programFor(DeckId.DECK_1)!!.gain
        assertTrue(program.programFor(DeckId.DECK_1)!!.eq.isEmpty(), "the classic crossfade commits no EQ bands")
        val before = stateDeck(fx, DeckId.DECK_1).eq

        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 4_500_000L)
        waitUntil(timeoutMs = 8_000) { readbackFollows(fx, DeckId.DECK_1, outgoingGain.gainAt(4_500_000L)) }
        Thread.sleep(40)

        val after = stateDeck(fx, DeckId.DECK_1).eq
        assertEquals(before, after, "fewer driven bands than the program carries - none may be published")
        // Every band's engagement flag must stay OFF — a stray per-tick write on an undriven band
        // would show as a lit glow even if its value round-tripped identically.
        assertEquals(false, stateDeck(fx, DeckId.DECK_1).automationEngaged.getValue(ControlId.EQ_BASS))
        assertEquals(false, stateDeck(fx, DeckId.DECK_1).automationEngaged.getValue(ControlId.EQ_MID))
        assertEquals(false, stateDeck(fx, DeckId.DECK_1).automationEngaged.getValue(ControlId.EQ_TREBLE))
    }

    /**
     * Story 7_4 CAP-2 (review): a user STOP mid-blend revokes the program — the readback mirror
     * and the per-tick publishing must end with it, and no stray tick may resurrect a mirror for a
     * withdrawn program (the whole fetch/evaluate/publish runs under the same lock the revocation
     * holds, so either the revoke's clears land last or the readback sees no program at all).
     */
    @Test
    fun `Story 7_4 CAP-2 - a user stop mid-blend ends the readback and no stray tick resurrects the mirror`() {
        val fx = newMixCycleController(
            transitionPollIntervalMs = 10L,
            transitionMaxStalledPolls = 500,
        )
        fx.audioEnginePort.blendProgramsSupported = true
        armOn(fx)
        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.activatedPrograms().isNotEmpty() }

        fx.controller.onStop(DeckId.DECK_1)

        waitUntil(timeoutMs = 8_000) { stateDeck(fx, DeckId.DECK_1).gainEnvelope == null }
        // Any tick that survived the cancellation must find the program withdrawn...
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 4_740_000L)
        Thread.sleep(120)
        assertNull(
            stateDeck(fx, DeckId.DECK_1).gainEnvelope,
            "a withdrawn program's mirror stays cleared — never resurrected by a late readback tick",
        )
        assertEquals(
            false,
            stateDeck(fx, DeckId.DECK_1).automationEngaged.getValue(ControlId.GAIN),
            "a stopped deck claims no automation engaged",
        )
    }

    /**
     * Story 7_4 CAP-2 (review): a deck the ENGINE dropped (its feedback observed a latched
     * CANCELLED — a seek's generation fence or a stop) is no longer animated by the readback:
     * the render no longer executes that deck's committed curve, so publishing it would be a lie.
     * The OTHER deck's entry stays adopted and keeps tracking (the 7.5 deferred seek-teardown
     * policy — this story's display lane only follows what each deck's program entry still runs).
     */
    @Test
    fun `Story 7_4 CAP-2 - an engine-dropped deck (CANCELLED) stops being read back while the other keeps tracking`() {
        val fx = newMixCycleController(
            transitionPollIntervalMs = 10L,
            transitionMaxStalledPolls = 500,
        )
        fx.audioEnginePort.blendProgramsSupported = true
        armOn(fx)
        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.activatedPrograms().isNotEmpty() }
        val program = fx.audioEnginePort.activatedPrograms().last()
        val outgoingCurve = program.programFor(DeckId.DECK_1)!!.gain
        val incomingCurve = program.programFor(DeckId.DECK_2)!!.gain

        // The engine generation-fences deck 1's program entry (e.g. a seek) and latches CANCELLED
        // into its next feedback record (the same contract the desktop/Android engines publish).
        fx.audioEnginePort.setBlendFeedback(
            DeckId.DECK_1,
            DeckProgramFeedback(
                revision = program.revision,
                sourceGeneration = 0L,
                sourceOriginFrames = 0L,
                audibleOriginFrames = 0L,
                audiblePositionFrames = 0L,
                sourcePositionFrames = null,
                rateEpoch = 1f,
                releaseFrame = null,
                outcome = BlendOutcome.CANCELLED,
            ),
        )
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 4_500_000L)
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_2, 1_300_000L)

        // Deck 2 (adopted) keeps its per-tick readback; after it converges, deck 1's mirror must
        // NOT have become the per-tick flat readback shape at its parked position.
        waitUntil(timeoutMs = 8_000) { readbackFollows(fx, DeckId.DECK_2, incomingCurve.gainAt(1_300_000L)) }
        Thread.sleep(120)
        assertFalse(
            readbackFollows(fx, DeckId.DECK_1, outgoingCurve.gainAt(4_500_000L)),
            "a dropped deck is no longer animated by the readback lane",
        )
    }

    /**
     * CAP-2 live-session fix (2026-11-09): a band the committed program does NOT drive (an eased
     * crossfade commits no EQ curves) must still HAND BACK its ownership mask after the AD-4 resume
     * delay - and must NOT re-light the automation-engaged flag, because nothing drives it. Observed
     * live: every easing-program take in the 40-minute session never released its mask (the old
     * branch skipped the release and re-lit the flag for a band with no committed curve).
     */
    @Test
    fun `Story 7_4 CAP-2 - a taken band with no committed curve hands its mask back without re-lighting the flag`() {
        val fx = newMixCycleController(
            transitionPollIntervalMs = 10L,
            transitionMaxStalledPolls = 500,
            automationResumeDelayMs = 20L,
            transitionPatternSelector = { EasedCrossfadePattern },
        )
        fx.audioEnginePort.blendProgramsSupported = true
        armOn(fx)
        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.activatedPrograms().isNotEmpty() }
        val program = fx.audioEnginePort.activatedPrograms().last()
        assertTrue(
            program.programFor(DeckId.DECK_1)!!.eq.isEmpty(),
            "the eased crossfade commits no EQ curves (the undriven-band precondition)",
        )

        fx.controller.onEqChanged(DeckId.DECK_1, EqBand.BASS, 0.9f)
        waitUntil(timeoutMs = 8_000) {
            fx.audioEnginePort.activatedPrograms().last().programFor(DeckId.DECK_1)!!.isOwned(BlendControl.EQ_BASS)
        }
        assertEquals(false, stateDeck(fx, DeckId.DECK_1).automationEngaged.getValue(ControlId.EQ_BASS))

        // The hand-back releases the mask on the same revision and leaves the flag user-held:
        // automation never drove this band, so the glow must not light for it.
        waitUntil(timeoutMs = 8_000) {
            val last = fx.audioEnginePort.activatedPrograms().last()
            last.revision == program.revision &&
                !last.programFor(DeckId.DECK_1)!!.isOwned(BlendControl.EQ_BASS)
        }
        assertEquals(
            false,
            stateDeck(fx, DeckId.DECK_1).automationEngaged.getValue(ControlId.EQ_BASS),
            "an undriven band's hand-back must not light the automation glow for nothing",
        )
        assertEquals(0.9f, stateDeck(fx, DeckId.DECK_1).eq.bass, "the user's value stands; nothing rewrites it")
    }

    private fun armOn(fx: MixCycleFixture) {
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        insertAnalyzedCandidate(fx, "file:///c.wav", bpm = 127f)
        fx.controller.start()
        tapAndPlay(fx.controller, DeckId.DECK_1, playingId, "P", source("p"))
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
     * Story 3.4 Task 6 numbers, updated Story 3.8, updated Story 3.9 code review (2026-09-03):
     * BeatGrid.fromBpm(128f, 48_000) -> interval 22_500, bar 90_000. With audible at 45_000, the
     * default fake totalFrames=5_000_000 (tempo 1, codaLimit=5_000_000), and the 16-bar DEFAULT
     * window (1_440_000 frames — was 8-bar/720_000 pre-Story-3.9), the planner prefers the LATEST
     * viable boundary (Story 3.8) = 3_510_000 (=90_000*39; 3510000+1440000=4950000<=5000000; next
     * boundary 3600000+1440000=5040000 would overrun). Outgoing spans 3_510_000 -> 4_950_000
     * (1 -> 0) on DECK_1, incoming spans 0 -> 1_440_000 (0 -> 1) in DECK_2's own space.
     */
    @Test
    fun `arming commits both envelopes with correct spaces, locks the freed deck's tempo, and holds it stopped`() {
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
                snapshot.envelopes.containsKey(DeckId.DECK_2)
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
        val envelopes = fx.audioEnginePort.lastPublishedSnapshot!!.envelopes
        // Story 3.8: TransitionPlanner now prefers the LATEST viable boundary (maximizing how much
        // of the track plays before mixing out), not the earliest. Fixture: bar=90000 (128 BPM @
        // 48kHz), audibleNow=45000, default fake totalFrames=5_000_000 (tempo 1) -> codaLimit=
        // 5_000_000. Story 3.9: window is now the 16-bar DEFAULT (1_440_000 frames, was 8-bar/
        // 720_000). Latest start with start+1_440_000<=5_000_000 is 3_510_000 (=90_000*39;
        // 3510000+1440000=4950000<=5000000; next boundary 3600000+1440000=5040000>5000000 fails).
        assertEquals(GainRamp(startFrame = 3_510_000L, endFrame = 4_950_000L, startGain = 1f, endGain = 0f), envelopes.getValue(DeckId.DECK_1))
        assertEquals(GainRamp(startFrame = 0L, endFrame = 1_440_000L, startGain = 0f, endGain = 1f), envelopes.getValue(DeckId.DECK_2))
        assertEquals(candidateId, deck2.nowPlayingTrackId, "arming still commits the pick - only its playback is deferred")
    }

    @Test
    fun `diagnosis fix 2026-09-15 - when the analysis lane has verified the playing track's length, arming clamps the runway to it instead of the inflated decoder total`() {
        // The live run's failing shape at the unit seam: the decoder (and Deck) report
        // totalFrames=5_000_000 — an INFLATED header estimate (the mis-estimating VBR/Xing
        // duration that planned Wide Awake's crossfade ~43 s past its real end) — while the analysis
        // lane has genuinely full-decoded the track and verified 4_000_000 frames. The outgoing
        // envelope must end inside 4_000_000, not reach toward 4_950_000.
        //
        // Hand-computed with the same arithmetic as the canonical arming test: bar=90_000 (128 BPM
        // @ 48 kHz), audibleNow=45_000, tempo 1. Verified runway -> codaLimit = 45_000 +
        // (4_000_000 - 45_000) = 4_000_000. Latest boundary `start` with start+1_440_000<=4_000_000
        // is 2_520_000 (=90_000*28); 2_520_000+1_440_000=3_960_000<=4_000_000, and the next
        // boundary 2_610_000+1_440_000=4_050_000>4_000_000 fails. Outgoing 2_520_000->3_960_000.
        val fx = newMixCycleController(totalFrames = 5_000_000)
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(
            fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000),
            decodedTotalFrames = 4_000_000L,
        )
        insertAnalyzedCandidate(fx, "file:///c.wav", bpm = 127f)
        fx.controller.start()
        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))
        waitUntil(timeoutMs = 8_000) { fx.controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames > 0 }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 45_000L)

        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)

        waitUntil(timeoutMs = 8_000) {
            val snapshot = fx.audioEnginePort.lastPublishedSnapshot
            snapshot?.envelopes?.containsKey(DeckId.DECK_1) == true &&
                snapshot.envelopes.containsKey(DeckId.DECK_2)
        }
        val outgoing = fx.audioEnginePort.lastPublishedSnapshot!!.envelopes.getValue(DeckId.DECK_1)
        assertEquals(GainRamp(startFrame = 2_520_000L, endFrame = 3_960_000L, startGain = 1f, endGain = 0f), outgoing)
        assertTrue(
            outgoing.endFrame <= 4_000_000L,
            "the outgoing ramp must complete inside the VERIFIED decoded length - was ${outgoing.endFrame}",
        )
        assertEquals(
            GainRamp(startFrame = 0L, endFrame = 1_440_000L, startGain = 0f, endGain = 1f),
            fx.audioEnginePort.lastPublishedSnapshot!!.envelopes.getValue(DeckId.DECK_2),
            "the incoming window unchanged by the verified clamp",
        )
    }

    @Test
    fun `diagnosis fix 2026-09-15 - without any verified length arming degrades to the decoder total exactly as before`() {
        // The inverse: a legacy row (no decoded_total_frames in the DB) must plan byte-for-byte
        // like the pre-fix code — the verified clamp is strictly additive, never a regression for
        // rows that resist verification. Decoder total 5_000_000 -> the historically asserted
        // 3_510_000->4_950_000 window (the canonical arming test's exact numbers, re-derivation only).
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        insertAnalyzedCandidate(fx, "file:///c.wav", bpm = 127f)
        fx.controller.start()
        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))
        waitUntil(timeoutMs = 8_000) { fx.controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames > 0 }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 45_000L)

        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)

        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.containsKey(DeckId.DECK_1) == true }
        assertEquals(
            GainRamp(startFrame = 3_510_000L, endFrame = 4_950_000L, startGain = 1f, endGain = 0f),
            fx.audioEnginePort.lastPublishedSnapshot!!.envelopes.getValue(DeckId.DECK_1),
        )
    }

    // --- Story 3.8: transition pacing - a track plays through most of its own length, not ~10-20s ---

    @Test
    fun `an armed transition on a realistic multi-minute track starts near its end, not cut short - Story 3-8 AC-6`() {
        // Story 3.8's whole reason for existing, proven numerically: a realistic 4-minute, 128 BPM
        // track (totalFrames = 4*60*48000 = 11_520_000; bar = 90_000, so the track is an EXACT
        // 128 bars) is picked up moments after it starts playing (audibleNow=45_000 - the exact
        // "auto-DJ loop just re-triggered a pick" scenario the bug report described).
        //
        // Under the OLD (pre-3.8) earliest-viable selection, this scenario would have produced
        // startBoundaryFrame=180_000 - the track cut to ~180_000/48_000 + a bit ~= 3.75s before
        // even starting its 15s fade (matching the reported "~10-20s per track" symptom exactly).
        // The NEW (Story 3.8) latest-viable selection instead plays the overwhelming majority of
        // the track first — 87.5% under Story 3.9's widened 16-bar default window (was 93.75%
        // under the pre-3.9 8-bar default; the wider window mechanically consumes a larger share
        // of the tail for its own fade).
        val fx = newMixCycleController(totalFrames = 11_520_000)
        val playingId = insertTrack(fx.database, "file:///realistic.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        insertAnalyzedCandidate(fx, "file:///c.wav", bpm = 128f)
        fx.controller.start()
        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))
        waitUntil(timeoutMs = 8_000) { fx.controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames > 0 }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 45_000L)

        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)

        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.containsKey(DeckId.DECK_1) == true }
        val outgoing = fx.audioEnginePort.lastPublishedSnapshot!!.envelopes.getValue(DeckId.DECK_1)

        // Story 3.9: exact hand-computed value with the new 16-bar (1_440_000-frame) default
        // window: latest bar boundary `start` with start+1_440_000<=11_520_000 is 10_080_000
        // (10080000+1440000=11520000 - an EXACT fit, since 11_520_000/90_000=128 bars exactly
        // and 10_080_000/90_000=112 bars exactly); the fade then completes exactly as the track ends.
        assertEquals(GainRamp(startFrame = 10_080_000L, endFrame = 11_520_000L, startGain = 1f, endGain = 0f), outgoing)
        // Qualitative proof, independent of the exact-fit arithmetic above: the overwhelming
        // majority of the track plays before mixing out. Story 3.9: threshold lowered from 90% to
        // 85% — the wider 16-bar default window mechanically leaves less runway before the coda
        // than the old 8-bar default did (87.5% exact here, still comfortably the vast majority).
        assertTrue(
            outgoing.startFrame > 11_520_000L * 0.85,
            "expected the transition to start after at least 85% of the track played, was ${outgoing.startFrame}/11520000",
        )
    }

    @Test
    fun `a completed transition re-arms the loop and the next pick ALSO arms near its own end - Story 3-8 AC-6 (multi-cycle)`() {
        // Story 3.8's bug lived in the interaction the single-plan AC-6 test could not see: the
        // LOOP firing requestMixCycle the instant a deck goes solo (audibleNow ~ 0), so "earliest
        // viable" always cut the track short. Prove the whole loop keeps arming latest-viable:
        // bootstrap cycle 1 (outgoing near the END of DECK_1's 4-minute track), complete it
        // naturally, and let maybeContinueAutoDjLoop re-arm cycle 2 - whose outgoing envelope must
        // also sit near ITS end (DECK_2 last sounded 0 frames ago, the exact re-trigger scenario).
        val total = 11_520_000 // 4 min @128 BPM = exactly 128 bars at 90_000/bar.
        val fx = newMixCycleController(totalFrames = total)
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        insertAnalyzedCandidate(fx, "file:///c1.wav", bpm = 128f)
        insertAnalyzedCandidate(fx, "file:///c2.wav", bpm = 128f)
        fx.controller.start()
        // load-stopped (spec: track-tap-loads-stopped, 2026-10-15): a tap no longer engages AUTO MIX
        // (that is the user's toggle alone, Story 5.10). Engage first; the manual load of the first
        // track onto an engaged-but-silent mixer engine-starts it and seeds the loop.
        fx.controller.onToggleAutoDj()
        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING
        }

        // Cycle 1 armed: outgoing envelope near the END of DECK_1, not 1 bar in.
        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.containsKey(DeckId.DECK_1) == true }
        val first = fx.audioEnginePort.lastPublishedSnapshot!!.envelopes.getValue(DeckId.DECK_1)
        // Story 3.9: 16-bar default window (1_440_000 frames) - same exact-fit derivation as the
        // single-cycle AC-6 test above (10_080_000+1_440_000=11_520_000).
        assertEquals(GainRamp(10_080_000L, 11_520_000L, 1f, 0f), first, "cycle 1 must arm near DECK_1's end")

        // Cross the start boundary (DECK_2 starts) then the outgoing ramp's end (cycle 1 completes,
        // outgoing deck stops - the loop-continuation hook fires the re-arm).
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 10_080_001L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING
        }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 11_520_001L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.STOPPED
        }

        // Cycle 2 re-armed by the loop itself: outgoing on the now-solo DECK_2, again near ITS end.
        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.containsKey(DeckId.DECK_2) == true }
        val second = fx.audioEnginePort.lastPublishedSnapshot!!.envelopes.getValue(DeckId.DECK_2)
        // Story 3.9: threshold lowered from 90% to 85% (see the single-cycle AC-6 test's identical
        // note) - the wider 16-bar default window leaves 87.5% exact here too, still comfortably
        // the vast majority.
        assertTrue(
            second.startFrame > total * 0.85,
            "the loop's re-armed cycle 2 must also start after ~85% of DECK_2's track, was ${second.startFrame}/$total",
        )
        assertEquals(true, fx.controller.state.value.autoDjEngaged, "the loop must survive into cycle 2")
    }

    @Test
    fun `crossing the committed start boundary starts the held deck while the outgoing deck keeps playing`() {
        val fx = newArmedFixture()

        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 3_510_001L)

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
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 3_510_001L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING
        }

        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 4_950_001L)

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
            // Story 3.9 code review (2026-09-03): the real committed boundary is now 3_510_000 (see
            // the "arming commits..." test's fixture-math comment) - the frozen clock (stuck at
            // 45_000, armOn's set position) is comfortably below it either way.
            fx.audioEnginePort.audiblePositionFrames(DeckId.DECK_1) < 3_510_000L,
            "premise: the escape fired while the clock was still frozen below the boundary",
        )
    }

    @Test
    fun `a playing deck reaching natural end-of-stream bails the awaits immediately instead of stalling - regression 2026-09-15`() {
        // Diagnosed bug (instrumented desktop mix): at a track's real decoded end the outgoing
        // deck's decode ring drains to 0 and the audible clock freezes BELOW the transition
        // planner's end frame (the plan trusts decoder-reported totalFrames, which overestimates
        // the truly decodable length). Awaiting that unreachable frame, the transition sat silent
        // for the full transitionMaxStalledPolls budget (12 x 250ms = 3s of dead air with every
        // chunk underrunning) before the completion fired, delaying every following mix.
        // The fix: a deck at natural EOS (isAtEndOfStream = decoder null + STOPPED) whose audible
        // reading is frozen counts as arrival on the FIRST poll. A huge stall budget here makes
        // the OLD behavior hang ~25s; the EOS-bail must start the held deck within a normal window.
        val fx = newMixCycleController(transitionPollIntervalMs = 25L, transitionMaxStalledPolls = 1_000)
        armOn(fx)
        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.isNotEmpty() == true }

        // Simulate the playing deck's true end-of-stream arriving mid-await: forcing its decoder
        // shut flips isAtEndOfStream (decoder null + STOPPED) while the audible stays frozen at
        // armOn's 45_000, well below the committed 3_510_000 boundary.
        fx.deck1.stop()

        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING
        }
        assertTrue(
            fx.audioEnginePort.audiblePositionFrames(DeckId.DECK_1) < 3_510_000L,
            "premise: the escape fired while the playing clock was still frozen below the boundary",
        )
        assertTrue(fx.deck1.isAtEndOfStream, "premise: the playing deck reached natural EOS")
    }

    @Test
    fun `a playing deck with no beat grid degrades to immediate play with a disclosure message`() {
        val fx = newMixCycleController()
        // The candidate is fully analyzed, so the commit itself needs no bounded wait.
        val candidateId = insertAnalyzedCandidate(fx, "file:///c.wav", bpm = 127f)
        // Ambient/beatless track (KEEP a non-colliding phantom id - the insert above took row
        // id 1): a CURRENT_VERSION sidecar row with a genuinely null BPM is returned by the
        // resolver's sidecar fast path with NO derivable grid, so the playing deck is
        // deterministically gridless at plan time. (The earlier untagged-tap recipe raced the
        // detectAndPersist lane - the sidecar row removes that race entirely.)
        saveAnalysisRow(fx, 999L, bpm = null, key = null, grid = null)
        tapAndPlay(fx.controller, DeckId.DECK_1, 999L, "P", source("p"))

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
    fun `a playing deck with no remaining runway degrades to immediate play with a disclosure message`() {
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        insertAnalyzedCandidate(fx, "file:///c.wav", bpm = 127f)
        fx.controller.start()
        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))
        waitUntil(timeoutMs = 8_000) { fx.controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames > 0 }
        // Park the playing deck at the very end of its (5M-frame) track: a grid and a synced
        // runway both exist, but the FULL window cannot complete ahead of the coda - remaining
        // runway is exactly 0, so the planner fails closed and the candidate plays immediately
        // (AD-7 floor). Deterministic NO_EXIT (the previous recipe relied on the transport-sync
        // state lag, which the review patch's live-runway fix closed; positive runway never
        // nulls - the planner degrades to ASAP start instead).
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 5_000_000L)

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
        // 174/128 = 1.359... is far outside FR-3.3's +-10% strict band (Story 5.5); the reducer coerces it.
        assertFloatEquals(Command.TEMPO_MAX, fx.controller.state.value.decks.getValue(DeckId.DECK_2).tempo)
    }

    @Test
    fun `changing the mix window mid-window leaves the armed ramps untouched and the next arm uses the new window`() {
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        val c1 = insertAnalyzedCandidate(fx, "file:///c1.wav", bpm = 128f)
        // Second candidate: the re-armed cycle's own post-transition re-arm must not hit an
        // exhausted pool before the engaged assertion (FR-4.1 survival after kill/restart).
        insertAnalyzedCandidate(fx, "file:///c2.wav", bpm = 128f)
        fx.controller.start()
        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))
        waitUntil(timeoutMs = 8_000) { fx.controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames > 0 }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 45_000L)

        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)
        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.isNotEmpty() == true }

        // Mid-window change: already-committed ramps are immutable. 16 is now the DEFAULT (it
        // was the TOP of the old [4,8,16] list) - change to 32 (the new list's middle tier) to
        // prove a genuine change, not a same-value no-op.
        fx.controller.onMixWindowChanged(32)
        // Story 3.9: the FIRST commit used the NEW DEFAULT (16 bars = 1_440_000 frames; bar =
        // 90_000 frames @128 BPM/48kHz). codaLimit = totalFrames = 5_000_000 regardless of
        // playingAudibleNow (Story 3.8's own finding: codaLimit is independent of audibleNow when
        // remaining = totalFrames - audibleNow). Candidates from audibleNow=45_000 (mid bar 0):
        // 90_000, 180_000, ... (= 90_000*(k+1)). Latest with start+1_440_000<=5_000_000 is
        // 3_510_000 (= 90_000*39; 3_510_000+1_440_000=4_950_000<=5_000_000; next candidate
        // 3_600_000+1_440_000=5_040_000>5_000_000 fails).
        assertEquals(GainRamp(3_510_000L, 4_950_000L, 1f, 0f), fx.audioEnginePort.lastPublishedSnapshot!!.envelopes.getValue(DeckId.DECK_1))
        assertEquals(GainRamp(0L, 1_440_000L, 0f, 1f), fx.audioEnginePort.lastPublishedSnapshot!!.envelopes.getValue(DeckId.DECK_2))

        // Complete cycle 1 naturally, then re-arm: c1 plays on DECK_2, DECK_1 is free again.
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 4_950_001L)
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
        // Story 3.9: the NEXT plan uses the NEW 32-bar window (2_880_000 frames). codaLimit =
        // 10_000 + (5_000_000-10_000) = 5_000_000; candidates are the SAME 90_000-spaced sequence
        // from anchor 0 (10_000 sits in the same bar-0 span as 45_000 did). Latest with
        // start+2_880_000<=5_000_000 is 2_070_000 (= 90_000*23; 2_070_000+2_880_000=4_950_000
        // <=5_000_000; next candidate 2_160_000+2_880_000=5_040_000>5_000_000 fails).
        val envelopes = fx.audioEnginePort.lastPublishedSnapshot!!.envelopes
        assertEquals(c1, fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId, "cycle 2 plays the first commit")
        assertEquals(GainRamp(2_070_000L, 4_950_000L, 1f, 0f), envelopes.getValue(DeckId.DECK_2))
        assertEquals(GainRamp(0L, 2_880_000L, 0f, 1f), envelopes.getValue(DeckId.DECK_1))
    }

    @Test
    fun `Story 3_10 F3 - a phase-anchored candidate arms a pre-rolled fade-in and starts early (audible-plan shapes)`() {
        // Story 7.5: the plan now starts at S = A - R and spans D = max(W, R) in each deck's own
        // space, so BOTH deliveries (per-phase and program) publish these shapes: the outgoing
        // fade runs [S, E) and the incoming curve is audibly live from deck start (an unshifted
        // GainRamp(0, window)). The alignment A still sits at start + R - held-deck start gate
        // math is unchanged (see the crossing step below).
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        // The committed candidate's measured grid phase sits half a beat into the track
        // (11_250 frames = 22_500/2 @128 BPM/48 kHz): the music grooves THERE, so the deck must
        // start 11_250 frames BEFORE the mix boundary to be bar-aligned exactly at it.
        val preRollFrames = 11_250L
        val candidateId = insertTrack(fx.database, "file:///c.wav")
        saveAnalysisRow(fx, candidateId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000, startFrame = preRollFrames))
        fx.controller.start()
        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))
        waitUntil(timeoutMs = 8_000) { fx.controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames > 0 }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 45_000L)

        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)

        waitUntil(timeoutMs = 8_000) {
            fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.isNotEmpty() == true &&
                fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId == candidateId
        }

        // Story 7.5 shapes: the alignment A = 3_510_000 with the 16-bar window is the Story 3.9
        // fixture math; the plan starts at S = A - 11_250 = 3_498_750 (the run-up is audibly
        // covered, D = max(1_440_000, R) = 1_440_000 through E = 4_938_750), and the INCOMING
        // mirror is UNSHIFTED - audible from deck start, parity at deck-local D.
        assertEquals(GainRamp(3_510_000L - preRollFrames, 4_950_000L - preRollFrames, 1f, 0f), fx.audioEnginePort.lastPublishedSnapshot!!.envelopes.getValue(DeckId.DECK_1))
        assertEquals(
            GainRamp(0L, 1_440_000L, 0f, 1f),
            fx.audioEnginePort.lastPublishedSnapshot!!.envelopes.getValue(DeckId.DECK_2),
        )

        // The start gate is moved EARLY by exactly the pre-roll (= S): crossing 3_498_750 + 1
        // releases the held deck so its steady beat lands exactly on the boundary at A.
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 3_510_000L - preRollFrames + 1L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING
        }
        assertEquals(
            DeckTransportState.PLAYING,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState,
"crossing the early start gate plays the phase-rolled candidate",
        )
    }

    @Test
    fun `Story 3_10 F3 - skip during the pre-roll stays clean`() {
        // AC-5: a skip between arming and the held deck's start must cancel exactly today's way —
        // envelopes revoked, the not-yet-started held deck never orphaned playing, and a fresh
        // re-pick from the playing deck. Modeled on `onSkip clears the freed deck before re-picking`
        // but with a measured-phase candidate whose START GATE sits ahead of the current position.
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        val preRollFrames = 11_250L
        val candidateId = insertTrack(fx.database, "file:///c.wav")
        saveAnalysisRow(fx, candidateId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000, startFrame = preRollFrames))
        fx.controller.start()
        tapAndPlay(fx.controller, DeckId.DECK_1, playingId, "P", source("p"))
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 45_000L)

        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)
        waitUntil(timeoutMs = 8_000) {
            fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.isNotEmpty() == true &&
                fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId == candidateId
        }

        // Stay BELOW the early start gate (3_510_000 - 11_250 = 3_498_750): the deck is held stopped.
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 3_510_000L - preRollFrames - 50L)
        fx.controller.onSkip()

        // Envelopes revoked (interruptArmedTransition), the not-yet-started held deck cleared to STOPPED.
        waitUntil(timeoutMs = 4_000) {
            fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.isEmpty() == true
        }
        waitUntil(timeoutMs = 4_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.STOPPED
        }
        // A fresh cycle fires from the playing deck; the sole candidate was skipped, so exhaustion surfaces.
        waitUntil(timeoutMs = 8_000) {
            val deck2 = fx.controller.state.value.decks.getValue(DeckId.DECK_2)
            deck2.statusMessage == Command.POOL_EXHAUSTED_MESSAGE || deck2.nowPlayingTrackId != null
        }
    }

    @Test
    fun `Story 3_10 F3 - the pre-roll scales by the locked tempo into audible space - code review D2`() {
        // Decision D2 (2026-09-10): the measured grid anchor is SOURCE frames; audible frames =
        // source/lockedTempo. A committed 118 BPM under a 128 BPM deck locks at 128/118 ≈ 1.0847 —
        // inside the ±10% strict band (Story 5.5), so it rides the reducer UNCLIPPED (the old ±8%
        // TEMPO_MAX cut it to 1.08) — and the 11_250-frame source anchor becomes
        // round(11_250 / 1.0847) = 10_371 audible frames of pre-roll, never the unscaled 11_250.
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        val sourceAnchorFrames = 11_250L
        val candidateId = insertTrack(fx.database, "file:///c.wav")
        saveAnalysisRow(fx, candidateId, bpm = 118f, key = "8A", grid = BeatGrid.fromBpm(118f, 48_000, startFrame = sourceAnchorFrames))
        val expectedLockedTempo = 128f / 118f
        val preRollFrames: Long = Math.round(sourceAnchorFrames.toDouble() / expectedLockedTempo.toDouble()) // round(10371.09) = 10_371
        fx.controller.start()
        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))
        waitUntil(timeoutMs = 8_000) { fx.controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames > 0 }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 45_000L)

        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)

        waitUntil(timeoutMs = 8_000) {
            fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.isNotEmpty() == true &&
                fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId == candidateId
        }
        assertFloatEquals(expectedLockedTempo, fx.controller.state.value.decks.getValue(DeckId.DECK_2).tempo)

        // Story 7.5 shapes: the plan starts at S = A - R = 3_510_000 - 10_371 = 3_499_629
        // (the tempo-scaled run-up is audibly covered), and the INCOMING mirror is unshifted -
        // audible from deck start, parity at deck-local D = 1_440_000.
        assertEquals(GainRamp(3_510_000L - preRollFrames, 4_950_000L - preRollFrames, 1f, 0f), fx.audioEnginePort.lastPublishedSnapshot!!.envelopes.getValue(DeckId.DECK_1))
        assertEquals(
            GainRamp(0L, 1_440_000L, 0f, 1f),
            fx.audioEnginePort.lastPublishedSnapshot!!.envelopes.getValue(DeckId.DECK_2),
        )

        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 3_510_000L - preRollFrames + 1L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING
        }
        assertEquals(
            DeckTransportState.PLAYING,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState,
"crossing the tempo-scaled early start gate plays the phase-rolled candidate",
        )
    }

    @Test
    fun `strict-band lock at 128 vs 116 rides through the reducer unclipped - Story 5_5`() {
        // Story 5.5 regression (D1, code review 2026-09-27): the picker admits any candidate within
        // ±10% of the playing BPM (HarmonicBpmPicker.BPM_TOLERANCE_FRACTION). 116 sits inside 128's
        // strict band (diff 12 <= 12.8), so the auto-lock 128/116 = 1.10345... is a legitimate
        // admitted lock — but it is ABOVE the old naive 1.10 cap, which would have cut it to 1.10
        // and left the blend ~0.3% off-beat. The reciprocal bound 1/0.90 ≈ 1.1112 admits it exactly,
        // so the tempo must land uncapped at the raw ratio.
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        val candidateId = insertTrack(fx.database, "file:///c.wav")
        saveAnalysisRow(fx, candidateId, bpm = 116f, key = "8A", grid = BeatGrid.fromBpm(116f, 48_000))
        fx.controller.start()
        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))
        waitUntil(timeoutMs = 8_000) { fx.controller.state.value.decks.getValue(DeckId.DECK_1).totalFrames > 0 }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 45_000L)

        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)

        waitUntil(timeoutMs = 8_000) {
            fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.isNotEmpty() == true &&
                fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId == candidateId
        }
        val expectedLockedTempo = 128f / 116f
        assertFloatEquals(expectedLockedTempo, fx.controller.state.value.decks.getValue(DeckId.DECK_2).tempo)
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

    // ── Story 5.10: onToggleAutoDj() — the AUTO MIX toolbar toggle ─────────────────────────────

    @Test
    fun `onToggleAutoDj disable - stops the loop but lets a windowed transition complete`() {
        val fx = newArmedFixture()
        fx.controller.onAutoDjEngagedChanged(true)
        // Cross the start boundary: DECK_2 begins playing, so the arm is genuinely mid-fade
        // ("windowed") — an audible blend the disable path must NOT cut short.
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 3_510_001L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING
        }
        val envelopeBefore = fx.audioEnginePort.lastPublishedSnapshot!!.envelopes.getValue(DeckId.DECK_1)

        fx.controller.onToggleAutoDj()

        assertEquals(false, fx.controller.state.value.autoDjEngaged, "toggle off must drop the engaged flag")
        assertEquals(
            envelopeBefore,
            fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.get(DeckId.DECK_1),
            "a windowed transition's live envelope must NOT be interrupted by disabling auto-mix",
        )
        assertEquals(
            DeckTransportState.PLAYING,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState,
            "the still-fading incoming deck must keep playing to the end of the blend",
        )
    }

    @Test
    fun `onToggleAutoDj enable - re-arms immediately when a deck is playing`() {
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        val candidateId = insertAnalyzedCandidate(fx, "file:///c.wav", bpm = 128f)
        fx.controller.start()
        tapAndPlay(fx.controller, DeckId.DECK_1, playingId, "P", source("p"))
        assertEquals(false, fx.controller.state.value.autoDjEngaged, "precondition: auto-mix starts disengaged")

        fx.controller.onToggleAutoDj()

        assertEquals(true, fx.controller.state.value.autoDjEngaged, "toggle on must engage the flag")
        // A mix cycle must fire immediately (no grace delay) and commit onto the stopped deck.
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId == candidateId
        }
    }

    @Test
    fun `onToggleAutoDj enable - re-arms onto a loaded-but-paused freed deck, replacing the paused candidate`() {
        // Decision 2026-10-10: a loaded-but-PAUSED freed deck (Story 3.12 stop-as-pause — the
        // normal state a user leaves a deck in) is re-armable; the commit replaces the paused
        // candidate exactly like onTrackTap replaces a paused deck. The AC-3 Given ("exactly one
        // deck is currently playing") must now fire the Then's mix cycle.
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        val candidateId = insertAnalyzedCandidate(fx, "file:///c.wav", bpm = 128f)
        val pausedOnDeck2 = insertAnalyzedCandidate(fx, "file:///manual.wav", bpm = 130f)
        fx.controller.start()
        tapAndPlay(fx.controller, DeckId.DECK_1, playingId, "P", source("p"))
        tapAndPlay(fx.controller, DeckId.DECK_2, pausedOnDeck2, "Manual", source("manual"))
        fx.controller.onStop(DeckId.DECK_2)
        assertEquals(
            DeckTransportState.PAUSED,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState,
            "precondition: DECK_2 is loaded-but-paused (Story 3.12 stop-as-pause)",
        )
        assertEquals(
            pausedOnDeck2,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId,
            "precondition: the paused candidate is what DECK_2 currently carries",
        )

        fx.controller.onToggleAutoDj()

        assertEquals(true, fx.controller.state.value.autoDjEngaged, "toggle on must engage the flag")
        assertEquals(
            false,
            fx.controller.state.value.autoDjPendingFreeDeck,
            "a PAUSED freed deck is re-armable - no waiting projection",
        )
        // The paused candidate is committed OVER: DECK_2 now carries the engine's pick, and the
        // manual track is gone exactly as a fresh onTrackTap replacement would leave it.
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId == candidateId
        }
    }

    @Test
    fun `onToggleAutoDj enable - both decks playing surfaces the wait instead of silent engagement`() {
        // Decision 2026-10-10: with no re-armable freed deck (both decks PLAYING), the flag
        // engages but the wait is surfaced (autoDjPendingFreeDeck) — green toggle over dead air
        // is no longer silent.
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        val secondId = insertAnalyzedCandidate(fx, "file:///s.wav", bpm = 128f)
        val candidateId = insertAnalyzedCandidate(fx, "file:///c.wav", bpm = 128f)
        fx.controller.start()
        tapAndPlay(fx.controller, DeckId.DECK_1, playingId, "P", source("p"))
        tapAndPlay(fx.controller, DeckId.DECK_2, secondId, "S", source("s"))

        fx.controller.onToggleAutoDj()

        assertEquals(true, fx.controller.state.value.autoDjEngaged, "toggle on must engage the flag")
        assertEquals(
            true,
            fx.controller.state.value.autoDjPendingFreeDeck,
            "no free deck - the wait must be surfaced, never silent engagement",
        )
        // No cycle may have committed over either deck's live track.
        assertNotEquals(
            candidateId,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId,
            "both decks playing must not commit a candidate over a live deck",
        )
        assertEquals(
            secondId,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId,
            "DECK_2 keeps its own track while the engine waits",
        )
    }

    @Test
    fun `onToggleAutoDj enable - both decks stopped engages without the waiting projection`() {
        // AC-3: with both decks stopped there is nothing to re-arm — the flag engages and the user
        // must load a track to start a set. That documented state is NOT a wait, so the projection
        // stays false (a visible waiting pulse on a deliberate both-stopped engage would be noise).
        val fx = newMixCycleController()
        fx.controller.start()
        fx.controller.onToggleAutoDj()
        assertEquals(true, fx.controller.state.value.autoDjEngaged, "toggle on must engage the flag")
        assertEquals(
            false,
            fx.controller.state.value.autoDjPendingFreeDeck,
            "both decks STOPPED is the documented load-to-start state, not a wait",
        )
    }

    @Test
    fun `onToggleAutoDj disable - clears the waiting-for-free-deck projection`() {
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        val secondId = insertAnalyzedCandidate(fx, "file:///s.wav", bpm = 128f)
        fx.controller.start()
        tapAndPlay(fx.controller, DeckId.DECK_1, playingId, "P", source("p"))
        tapAndPlay(fx.controller, DeckId.DECK_2, secondId, "S", source("s"))
        fx.controller.onToggleAutoDj()
        assertEquals(true, fx.controller.state.value.autoDjPendingFreeDeck, "precondition: wait surfaced")

        fx.controller.onToggleAutoDj()

        assertEquals(false, fx.controller.state.value.autoDjEngaged, "toggle off drops the engaged flag")
        assertEquals(
            false,
            fx.controller.state.value.autoDjPendingFreeDeck,
            "disengaging must clear the waiting projection",
        )
    }

    @Test
    fun `toggle on with both decks stopped then a manual load bootstraps the first cycle (AC-3 second Given)`() {
        // P-5: AC-3 documents "the user must manually load a track to start a set", but a set
        // STARTED that way must not sit idle and fall to dead air when that first track ends —
        // once engaged, the manual load's analysis-resolved hook must bootstrap the loop even
        // though the pre-tap wasIdleMixer snapshot is definitionally false (autoDjEngaged already
        // true). "Otherwise idle" is re-derived live: the other deck STOPPED, no in-flight load.
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        val candidateId = insertAnalyzedCandidate(fx, "file:///c.wav", bpm = 128f)
        fx.controller.start()
        fx.controller.onToggleAutoDj()
        assertEquals(true, fx.controller.state.value.autoDjEngaged, "precondition: engaged with both decks stopped")

        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING
        }

        // The engaged + manual-load path must seed the loop: a candidate is committed onto DECK_2.
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId == candidateId
        }
        assertEquals(
            true,
            fx.controller.state.value.autoDjEngaged,
            "the manual load into an engaged mixer must bootstrap the loop, not leave dead air",
        )
    }

    @Test
    fun `transition completion triggers next mix cycle on opposite deck when auto-DJ is engaged`() {
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        val c1 = insertAnalyzedCandidate(fx, "file:///c1.wav", bpm = 128f)
        val c2 = insertAnalyzedCandidate(fx, "file:///c2.wav", bpm = 128f)
        fx.controller.start()
        tapAndPlay(fx.controller, DeckId.DECK_1, playingId, "P", source("p"))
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
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 3_510_001L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING
        }

        // Advance past the outgoing ramp end — transition completes, auto-DJ should trigger cycle 2.
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 4_950_001L)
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
        tapAndPlay(fx.controller, DeckId.DECK_1, playingId, "P", source("p"))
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
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 3_510_001L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING
        }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 4_950_001L)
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
        tapAndPlay(fx.controller, DeckId.DECK_1, playingId, "P", source("p"))
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 45_000L)

        fx.controller.onAutoDjEngagedChanged(true)
        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)
        waitUntil(timeoutMs = 8_000) {
            fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.isNotEmpty() == true
        }

        // Complete cycle 1 — auto-DJ triggers cycle 2, but the pool is exhausted.
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 3_510_001L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING
        }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 4_950_001L)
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
        val playingId = insertTrack(fx.database, "file:///p.wav")
        // The set must have ACTUALLY started first (user requirement 2026-10-11): a never-started
        // both-stopped engage is AC-3's load-a-track-to-start wait and stays engaged — only a set
        // that ran and then got stopped (or paused/ended) disengages.
        fx.controller.start()
        tapAndPlay(fx.controller, DeckId.DECK_1, playingId, "P", source("p"))
        // load-stopped (spec: track-tap-loads-stopped, 2026-10-15): engagement is the user's toggle
        // (Story 5.10), which marks the set as started (a live deck) so stopping it disengages.
        fx.controller.onToggleAutoDj()
        assertEquals(true, fx.controller.state.value.autoDjEngaged)

        fx.controller.onStop(DeckId.DECK_1)
        // DECK_2 is already stopped (default), so both are now stopped AND a track had played —
        // auto-DJ should disengage.
        waitUntil(timeoutMs = 2_000) { !fx.controller.state.value.autoDjEngaged }
    }

    @Test
    fun `engaging with both decks stopped stays engaged across transport-sync sweeps (AC-3 load-to-start, user requirement 2026-10-11)`() {
        // User requirement 2026-10-11 (the observed toggle flash): engaging AUTO MIX with both
        // decks stopped is the documented AC-3 "user must load a track to start a set" state.
        // Before this fix the transport-sync loop's disengage sweep flipped the flag off ~200 ms
        // later (TRANSPORT_SYNC_INTERVAL_MS) — the UI flashed engaged then reverted. The flag must
        // survive every sweep tick while nothing has loaded, and stay engaged through multiple.
        val fx = newMixCycleController()
        fx.controller.start()
        fx.controller.onToggleAutoDj()
        assertEquals(true, fx.controller.state.value.autoDjEngaged)
        Thread.sleep(700) // comfortably beyond 3 x TRANSPORT_SYNC_INTERVAL_MS (200 ms) sweep ticks
        assertEquals(
            true,
            fx.controller.state.value.autoDjEngaged,
            "a fresh both-stopped engage must survive the transport-sync disengage sweep (no toggle flash)",
        )
        assertEquals(false, fx.controller.state.value.autoDjPendingFreeDeck, "not a wait — the load-to-start state")
    }

    @Test
    fun `pausing both decks disengages auto-DJ`() {
        val fx = newMixCycleController()
        val id1 = insertTrack(fx.database, "file:///a.wav")
        val id2 = insertTrack(fx.database, "file:///b.wav")
        tapAndPlay(fx.controller, DeckId.DECK_1, id1, "A", source("a"))
        tapAndPlay(fx.controller, DeckId.DECK_2, id2, "B", source("b"))
        fx.controller.onAutoDjEngagedChanged(true)

        // Pause both decks — auto-DJ should disengage.
        fx.controller.onPlayPause(DeckId.DECK_1)
        fx.controller.onPlayPause(DeckId.DECK_2)
        waitUntil(timeoutMs = 2_000) { !fx.controller.state.value.autoDjEngaged }
    }

    @Test
    fun `pausing one deck does not disengage auto-DJ`() {
        val fx = newMixCycleController()
        val id1 = insertTrack(fx.database, "file:///a.wav")
        val id2 = insertTrack(fx.database, "file:///b.wav")
        tapAndPlay(fx.controller, DeckId.DECK_1, id1, "A", source("a"))
        tapAndPlay(fx.controller, DeckId.DECK_2, id2, "B", source("b"))
        fx.controller.onAutoDjEngagedChanged(true)

        fx.controller.onPlayPause(DeckId.DECK_1)
        Thread.sleep(100)
        assertEquals(true, fx.controller.state.value.autoDjEngaged, "pausing one deck must not disengage auto-DJ")
    }

    // ── AUTO MIX engagement (reworked by spec: track-tap-loads-stopped, 2026-10-15) ──
    // load-stopped: a tap ONLY loads a track (STOPPED) — it never engages auto-DJ. Engagement is
    // the user's AUTO MIX toggle alone (Story 5.10). The tests below cover the two manual-load
    // paths once engaged: (a) both decks stopped = AC-3 load-a-track-to-start — the first tapped
    // track is engine-started and seeds the loop; (b) a deck already playing = the tapped track is
    // armed as the next pick (the AD-4 manual override), never a second bootstrap cycle.

    @Test
    fun `toggling auto-DJ on then tapping a track on an idle mixer engine-starts it and seeds the loop`() {
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        insertAnalyzedCandidate(fx, "file:///c.wav", bpm = 127f)
        // Second candidate: with only one, the loop's post-transition re-arm would exhaust the
        // pool and disengage before this test's final engaged assertion - the point here is that
        // the set STAYS alive, so give the loop something to keep going (FR-4.1).
        insertAnalyzedCandidate(fx, "file:///c2.wav", bpm = 127f)
        fx.controller.start()

        assertEquals(false, fx.controller.state.value.autoDjEngaged, "auto-DJ must start disengaged")
        // load-stopped (spec: track-tap-loads-stopped, 2026-10-15): the toggle alone engages; with
        // both decks stopped this is AC-3's load-a-track-to-start wait.
        fx.controller.onToggleAutoDj()
        assertEquals(true, fx.controller.state.value.autoDjEngaged, "toggle-on with both decks stopped stays engaged")
        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))

        // The tapped track is engine-started and the loop seeds its first cycle onto DECK_2.
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING
        }
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId != null
        }
        assertEquals(
            true,
            fx.controller.state.value.autoDjEngaged,
            "an engaged mixer must stay engaged once the first track is loaded and the loop seeds" +
                " (EXPERIENCE.md: \"Pick a track to start the set.\")",
        )
    }

    @Test
    fun `a manual tap on the other deck while engaged arms it as the next pick instead of a second cycle`() {
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        insertAnalyzedCandidate(fx, "file:///c.wav", bpm = 127f)
        fx.controller.start()
        // load-stopped (spec: track-tap-loads-stopped, 2026-10-15): engage first, then the manual
        // load engine-starts DECK_1 and seeds the loop (the engine starts it, so tapEngineStart —
        // NOT tapAndPlay, whose onPlayPause would pause the just-started deck).
        fx.controller.onToggleAutoDj()
        tapEngineStart(fx.controller, DeckId.DECK_1, playingId, "P", source("p"))
        // Let the seeded cycle land its own pick on DECK_2 first.
        waitUntil(timeoutMs = 8_000) { fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId != null }

        // DECK_1 is already playing (mixer no longer idle) - a manual tap on DECK_2 while engaged
        // arms the tapped track as the next pick (the AD-4 manual override) without a second cycle.
        val manualId = insertTrack(fx.database, "file:///manual.wav")
        fx.controller.onTrackTap(DeckId.DECK_2, manualId, "Manual", source("manual"))

        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId == manualId
        }
        Thread.sleep(300) // grace window: a re-fired bootstrap would race to reload its own pick
        assertEquals(
            manualId,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId,
            "the manual tap on the other deck must win the next pick (AD-4 override), not fire a second cycle",
        )
    }

    @Test
    fun `spec track-tap-loads-stopped - engaged with the reference deck playing primes the tap HELD and blends it at the boundary`() {
        // I/O matrix row 47: AUTO MIX on + other deck PLAYING -> the tap is primed HELD and blended
        // at the next bar boundary (never an immediate cut).
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        val manualId = insertTrack(fx.database, "file:///manual.wav")
        saveAnalysisRow(fx, manualId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        fx.controller.start()
        tapAndPlay(fx.controller, DeckId.DECK_1, playingId, "P", source("p"))
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 45_000L)
        // Raw projection engagement (not the toolbar toggle) so the manual arm path is isolated
        // from the loop's own first pick — the SUBJECT here is the tap, not the auto pick.
        fx.controller.onAutoDjEngagedChanged(true)

        fx.controller.onTrackTap(DeckId.DECK_2, manualId, "Manual", source("manual"))

        // The tapped deck is primed HELD (an armed pre-roll) — never started immediately.
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.HELD
        }
        assertEquals(manualId, fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId)
        assertTrue(
            fx.audioEnginePort.recordedCalls().none { it == "setDecodedSourcePaused(DECK_2, false)" },
            "an armed manual selection must never unpause the held deck before the boundary",
        )

        // Cross the start boundary (same arithmetic as the canonical arming test: 128 BPM bar =
        // 90_000, audibleNow = 45_000, 16-bar window 1_440_000, totalFrames 5_000_000 -> the latest
        // viable boundary is 3_510_000) -> the held deck blends in under its envelope.
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 3_510_001L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING
        }
        assertTrue(
            fx.audioEnginePort.recordedCalls().contains("setDecodedSourcePaused(DECK_2, false)"),
            "the boundary release must pair the held deck's start with an unpause (render safety)",
        )
    }

    @Test
    fun `spec track-tap-loads-stopped - engaged with the other deck PAUSED loads the tap stopped and does nothing`() {
        // I/O matrix row 49: the user paused the set (the non-tapped deck is PAUSED) and taps the
        // other deck -> it loads STOPPED only; no arm, no start, no loop seed.
        val fx = newMixCycleController()
        val id1 = insertTrack(fx.database, "file:///a.wav")
        val id2 = insertTrack(fx.database, "file:///b.wav")
        fx.controller.start()
        tapAndPlay(fx.controller, DeckId.DECK_1, id1, "A", source("a"))
        tapAndPlay(fx.controller, DeckId.DECK_2, id2, "B", source("b"))
        // Pause DECK_2 (the "other" deck for the tap below); DECK_1 stays PLAYING so auto-DJ stays live.
        fx.controller.onPlayPause(DeckId.DECK_2)
        waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PAUSED }
        fx.controller.onAutoDjEngagedChanged(true)

        // Tap a NEW track on DECK_1 (the playing deck) — the other deck (DECK_2) is PAUSED.
        // Reset the recorded engine calls first: the tapAndPlay setup above already emitted
        // setDecodedSourcePaused(DECK_1, false) when it started DECK_1, which would otherwise
        // satisfy the assertion below spuriously.
        fx.audioEnginePort.resetRecording()
        val manualId = insertTrack(fx.database, "file:///manual.wav")
        fx.controller.onTrackTap(DeckId.DECK_1, manualId, "Manual", source("manual"))
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId == manualId
        }

        Thread.sleep(300) // grace window: a spurious arm/start would land inside this window
        assertEquals(
            DeckTransportState.STOPPED,
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState,
            "tapping the previous deck while the other is PAUSED must load stopped, never start",
        )
        assertTrue(
            fx.audioEnginePort.recordedCalls().none { it == "setDecodedSourcePaused(DECK_1, false)" },
            "the PAUSED-other branch must never unpause the tapped deck",
        )
        assertEquals(
            DeckTransportState.PAUSED,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState,
            "the paused deck must be untouched by the tap",
        )
        // review patch (spec: track-tap-loads-stopped, 2026-10-15): matrix rows 49/50 — engaged + a
        // loaded-stopped deck + nothing playing must STAY engaged across the transport-sync sweeps.
        // The tap must never flash AUTO MIX off (its sibling is PAUSED, so both decks are non-live).
        assertEquals(
            true,
            fx.controller.state.value.autoDjEngaged,
            "an engaged mixer whose tapped deck loaded-stopped (sibling PAUSED) must stay engaged",
        )
    }

    @Test
    fun `spec track-tap-loads-stopped - tapping a new track on the only live deck while engaged keeps AUTO MIX engaged and starts it`() {
        // Regression for the "tap replaces the last live deck" disengage flash: the tap loads
        // DECK_1 STOPPED (a transient all-decks-non-live window) while AUTO MIX is engaged and
        // autoDjSetHasStarted is already true (the deck was engine-started a moment ago) — the
        // ~200 ms transport-sync sweep must NOT disengage during the load+analysis window. Then the
        // engaged ownership decision (nothing playing) engine-starts the tapped track.
        val fx = newMixCycleController(
            // The seeded FIRST track resolves instantly (sidecar row); a NEW untagged tap goes
            // NeedsDetection with an 800 ms detection delay so a 200 ms sweep tick lands mid-window.
            tapTagExtractor = FakeTagExtractor(TagReadResult.Ok(null)),
            // A SHORT fixture track: detectAndPersist decodes the 60 s sampling window (and drains
            // the tail) at 50 ms per 4096-frame chunk ON THE SHARED ANALYSIS_DISPATCHER lane — a
            // default 5_000_000-frame track would take ~60 s and starve every later detection test
            // in the suite. A ~1 s track finishes in ~a dozen chunks; the injected delay above
            // supplies the deterministic load+analysis window the sweep must ride out.
            totalFrames = 48_000,
            detectionPort = FakeDetectionPort(128f, "8A", delayMs = 800L),
            // Keep DECK_2 STOPPED for the whole test: the loop's first auto pick must not commit a
            // candidate onto it (which would make it live and mask the disengage flash).
            autoDjPickGraceMs = 60_000L,
        )
        val firstId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, firstId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        fx.controller.start()
        fx.controller.onToggleAutoDj()
        tapEngineStart(fx.controller, DeckId.DECK_1, firstId, "P", source("p"))
        assertTrue(fx.controller.state.value.autoDjEngaged, "precondition: engaged while DECK_1 plays")
        assertEquals(DeckTransportState.STOPPED, fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState)

        // Tap a NEW untagged track on DECK_1 — its analysis takes 800 ms (the load+analysis window).
        val newId = insertTrack(fx.database, "file:///new.wav")
        fx.controller.onTrackTap(DeckId.DECK_1, newId, "N", source("new"))
        waitUntil(timeoutMs = 20_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId == newId
        }
        // Mid-window: DECK_1 is loaded-stopped and DECK_2 is STOPPED — all decks non-live, and
        // setHasStarted is true (the deck was live a moment ago). More than one 200 ms sweep tick
        // fires inside the detection window; none may disengage AUTO MIX.
        Thread.sleep(350)
        assertEquals(
            DeckTransportState.STOPPED,
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState,
            "the tap loads DECK_1 stopped (identity set, not started)",
        )
        assertTrue(
            fx.controller.state.value.autoDjEngaged,
            "a tap replacing the only live deck must never disengage AUTO MIX mid-load",
        )
        // The engaged ownership decision (nothing playing) engine-starts the tapped track.
        waitUntil(timeoutMs = 20_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING
        }
        assertTrue(fx.controller.state.value.autoDjEngaged, "and stays engaged once the tapped track is started")
    }

    @Test
    fun `spec track-tap-loads-stopped - engaging with a loaded-stopped deck stays engaged across transport-sync sweeps (AC-4)`() {
        // AC-4: AUTO MIX engaged and a loaded-stopped deck (no set started) must not flash the flag
        // off as the 200 ms transport-sync sweeps run.
        val fx = newMixCycleController()
        val loadedId = insertTrack(fx.database, "file:///l.wav")
        fx.controller.start()
        // Load a track while DISENGAGED — a tap only loads (STOPPED), never engages (matrix row 45).
        fx.controller.onTrackTap(DeckId.DECK_1, loadedId, "L", source("l"))
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId == loadedId
        }
        assertEquals(
            DeckTransportState.STOPPED,
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState,
            "a disengaged tap must land STOPPED (identity set, no sound)",
        )
        // Let the load's analysis lane fully settle while still DISENGAGED: the engine-start
        // ownership decision (handleManualLoadWhileEngaged) runs at the END of the load's analysis
        // child. If we toggled before it ran it would observe engaged=true and engine-start the
        // deck (matrix row 48) — this test's subject is the row-50 sweep, not that handoff, so
        // wait for the tag analysis to land (bpm) plus a settle margin before engaging.
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).bpm != null
        }
        Thread.sleep(200)

        // Engage: a loaded-stopped deck with nothing playing is AC-3's load-a-track-to-start wait.
        fx.controller.onToggleAutoDj()
        assertEquals(true, fx.controller.state.value.autoDjEngaged, "engaging with a loaded-stopped deck stays engaged")
        Thread.sleep(700) // comfortably beyond 3 x TRANSPORT_SYNC_INTERVAL_MS (200 ms) sweep ticks
        assertEquals(
            true,
            fx.controller.state.value.autoDjEngaged,
            "engaged + loaded-stopped (no set started) must survive the transport-sync disengage sweep",
        )
        assertEquals(
            DeckTransportState.STOPPED,
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState,
            "the sweeps must not start the loaded-stopped deck",
        )
    }

    @Test
    fun `the bootstrap mix cycle honors the currently active library filter`() {
        // The one candidate is tagged "House"; the active filter is "Techno" - a bootstrap that
        // ignored the active filter (defaulting to include-all) would still pick it anyway.
        val configStore = FakeLibraryConfigStore(LibraryConfig(activeFilter = LibraryFilter(genre = "Techno")))
        val fx = newMixCycleController(libraryConfigStore = configStore)
        val playingId = insertTrack(fx.database, "file:///p.wav")
        val candidateId = insertAnalyzedCandidate(fx, "file:///c.wav", bpm = 127f)
        fx.database.tagsQueries.insertOrReplaceMerging(track_id = candidateId, genre = "House", artist = null, album = null, year = null)
        fx.controller.start()

        // load-stopped (spec: track-tap-loads-stopped, 2026-10-15): engage first, then load.
        fx.controller.onToggleAutoDj()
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
    fun `stopping the deck disengages auto-DJ even when it was engaged via the AUTO MIX toggle`() {
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        insertAnalyzedCandidate(fx, "file:///c.wav", bpm = 127f)
        insertAnalyzedCandidate(fx, "file:///c2.wav", bpm = 127f)
        fx.controller.start()
        // load-stopped (spec: track-tap-loads-stopped, 2026-10-15): engage first, then load it —
        // the engaged engine starts the tapped track (tapEngineStart, not tapAndPlay).
        fx.controller.onToggleAutoDj()
        tapEngineStart(fx.controller, DeckId.DECK_1, playingId, "P", source("p"))

        // Stop BOTH decks explicitly - the committed candidate on DECK_2 may be held
        // stopped (armed) or already playing (degraded immediate play, e.g. if the playing
        // deck's grid was not yet resolved when it committed); either way, both must end up
        // stopped for disengage to fire, matching the real "user stops the set" scenario.
        fx.controller.onStop(DeckId.DECK_1)
        fx.controller.onStop(DeckId.DECK_2)

        waitUntil(timeoutMs = 2_000) { !fx.controller.state.value.autoDjEngaged }
    }

    // ── This session's fixes (user decisions): first-pick grace + effective-tempo ranking +
    //    tempo-change re-anchor in place ──

    @Test
    fun `a fresh set started by a manual tap waits the pick grace before its first auto pick`() {
        // This session's fix (user decision "only after manual action"): the bootstrap defers its
        // FIRST pick by [autoDjPickGraceMs] after the manual tap, so the user can set the tempo /
        // confirm the first track without the cycle committing a second track out from under them
        // immediately — but the pick still lands on its own (no dead air / no stuck set).
        val fx = newMixCycleController(autoDjPickGraceMs = 500L)
        val playingId = insertTrack(fx.database, "file:///p.wav")
        insertAnalyzedCandidate(fx, "file:///c.wav", bpm = 127f)
        fx.controller.start()
        // load-stopped (spec: track-tap-loads-stopped, 2026-10-15): engage first; the tap then
        // engine-starts DECK_1 and the grace gate defers the first auto pick.
        fx.controller.onToggleAutoDj()
        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))

        // DECK_1 is engine-started immediately, but the first pick is held back inside the grace.
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING
        }
        Thread.sleep(250)
        assertEquals(
            null,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId,
            "the first auto pick must wait out the grace after a manual tap",
        )

        // ...and lands on its own once the grace elapses.
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId != null
        }
    }

    @Test
    fun `the first auto pick scores against the effective audible tempo after a manual tempo adjustment`() {
        // This session's fix: the user's tempo slider has scaled the playing deck's BPM (128 x
        // 1.08 ≈ 138.24 audible). The bootstrap's grace-gated first pick must rank against that
        // EFFECTIVE tempo — so a 140-BPM candidate beats the raw-128 one once the deck is actually
        // playing ~138 — and the tempo tweak inside the grace window must NOT cancel the pending
        // first pick.
        val fx = newMixCycleController(autoDjPickGraceMs = 1_500L)
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        val closerId = insertAnalyzedCandidate(fx, "file:///closer.wav", bpm = 128f)
        saveAnalysisRow(fx, closerId, bpm = 128f, key = "9A", grid = BeatGrid.fromBpm(128f, 48_000))
        val effectiveId = insertAnalyzedCandidate(fx, "file:///effective.wav", bpm = 140f)
        saveAnalysisRow(fx, effectiveId, bpm = 140f, key = "9A", grid = BeatGrid.fromBpm(140f, 48_000))
        fx.controller.start()
        // load-stopped (spec: track-tap-loads-stopped, 2026-10-15): engage first, then engine-start.
        fx.controller.onToggleAutoDj()
        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING
        }

        // Inside the grace window: bump the playing deck's tempo. This must NOT evict the pending
        // pick, and the pick must now rank the 140-BPM candidate best (0.2 off 138.24 vs the
        // closerId's 128 = ~10.2 off), which the RAW 128 reference would never have done.
        fx.controller.onTempoChanged(DeckId.DECK_1, 1.08f)

        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId != null
        }
        assertEquals(
            effectiveId,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId,
            "the effective (bpm x slider) tempo must drive the first pick's ranking",
        )
    }

    @Test
    fun `a tempo change during an armed transition re-anchors in place instead of evicting the candidate`() {
        // This session's fix (user decision "re-anchor in place"): a tempo change mid-window must
        // NOT evict the committed candidate or revoke its envelopes (revoking mid-fade was the
        // reported gain-jump + orphaned-loop bug at 180 BPM). The armed transition is re-run with
        // the SAME candidate at the new tempo — recomputed envelopes — and the loop stays alive.
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        val candidateId = insertAnalyzedCandidate(fx, "file:///c.wav", bpm = 127f)
        fx.controller.start()
        tapAndPlay(fx.controller, DeckId.DECK_1, playingId, "P", source("p"))
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 45_000L)
        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)

        waitUntil(timeoutMs = 8_000) {
            val snapshot = fx.audioEnginePort.lastPublishedSnapshot
            snapshot?.envelopes?.containsKey(DeckId.DECK_1) == true &&
                snapshot.envelopes.containsKey(DeckId.DECK_2)
        }
        val preArm = fx.audioEnginePort.lastPublishedSnapshot!!.envelopes.getValue(DeckId.DECK_2)
        assertEquals(
            DeckTransportState.STOPPED,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState,
            "sanity: the candidate is armed-but-held before the tempo change",
        )

        // The user drags Deck 1's tempo mid-window.
        fx.controller.onTempoChanged(DeckId.DECK_1, 1.04f)

        // The candidate survives, still held stopped — NOT evicted, NOT revoked.
        assertEquals(
            candidateId,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId,
            "the re-anchor must keep the committed candidate",
        )
        assertEquals(
            DeckTransportState.STOPPED,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState,
            "the re-anchored candidate stays held stopped until the new boundary",
        )
        // The re-anchored arm republishes the envelopes recomputed at the NEW tempo: deck 2's
        // incoming pre-roll shrank as its locked tempo rose (128/127 ≈ 1.008 before the change vs
        // 128 x 1.04/127 ≈ 1.048 after). Waiting for the published envelope to CHANGE proves the
        // re-arm actually re-published — the pre-arm envelope staying in the snapshot by design
        // (never revoked, that was the bug) would otherwise pass a stale instant read.
        waitUntil(timeoutMs = 8_000) {
            fx.audioEnginePort.lastPublishedSnapshot?.envelopes
                ?.get(DeckId.DECK_2)?.startFrame != preArm.startFrame
        }

        // The loop keeps running: the boundary is now far past the parked audible, so the bounded
        // stalled-poll liveness escape force-starts the held deck — the transition never hangs.
        waitUntil(timeoutMs = 10_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING
        }
    }

    @Test
    fun `a tempo change after the boundary has crossed advances the loop instead of stranding it (dead-stop regression)`() {
        // Diagnosis fix 2026-09-15 (dead-stop): when the committed candidate has ALREADY crossed
        // its start boundary (audibly mid-fade on the freed deck — the "windowed" arm), a tempo
        // change can no longer re-anchor in place (nothing is held to re-anchor). The historical
        // fall-through was a plain interrupt: envelopes revoked, both decks sounding at identity
        // gain, and NOTHING ever re-requesting a cycle — the set kept playing but the loop was
        // dead until the user acted. FR-4.1's no-dead-air / AD-17's mid-transition-abort re-pick
        // require the loop to advance instead: the candidate deck becomes the de-facto playing
        // deck, the OLD fade-out deck is stopped, and the next cycle is re-armed onto it.
        val fx = newMixCycleController()
        val firstId = insertTrack(fx.database, "file:///first.wav")
        saveAnalysisRow(fx, firstId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        val candidateId = insertAnalyzedCandidate(fx, "file:///candidate.wav", bpm = 127f)
        saveAnalysisRow(fx, candidateId, bpm = 127f, key = "8A", grid = BeatGrid.fromBpm(127f, 48_000))
        insertAnalyzedCandidate(fx, "file:///next1.wav", bpm = 127f)
        insertAnalyzedCandidate(fx, "file:///next2.wav", bpm = 127f)
        fx.controller.start()
        // load-stopped (spec: track-tap-loads-stopped, 2026-10-15): engage first, then engine-start
        // (tapEngineStart, not tapAndPlay — the engaged engine starts the first track itself).
        fx.controller.onToggleAutoDj()
        tapEngineStart(fx.controller, DeckId.DECK_1, firstId, "First", source("first"))
        // First auto pick commits the candidate onto DECK_2 (armed-but-held).
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId == candidateId
        }
        // Cross the start boundary so DECK_2 is genuinely PLAYING (the arm is now windowed).
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 3_510_001L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING
        }

        // The user nudges the playing deck's tempo mid-fade: the historical bug died the loop here.
        fx.controller.onTempoChanged(DeckId.DECK_1, 1.04f)

        // The loop must NOT strand: DECK_1 (the old fade-out deck) is stopped and re-armed with a
        // fresh pick while DECK_2 keeps playing the candidate and the set stays engaged.
        waitUntil(timeoutMs = 10_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId != null
        }
        assertEquals(
            candidateId,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId,
            "the candidate deck keeps playing through the abort",
        )
        assertEquals(true, fx.controller.state.value.autoDjEngaged, "the loop must stay engaged")
    }

    // ── Story 3.5 review patch 2026-08-27: loop disengage / survival / restore tests ──
    // Code-review patches 1, 2, 2b, 4, 6 and 8 — see the story file findings.

    @Test
    fun `a deck's natural end-of-stream with the other deck idle disengages auto-DJ (patch 2 sweep)`() {
        // Both decks accept every pushed frame (no backpressure), so a 200-frame track drains to
        // natural end-of-stream almost immediately on the decode-ahead IO thread — no explicit
        // Stop/command ever fires (the existing `natural end-of-stream` test proves the same
        // drain). The transport-sync loop is the only observer of EOS, and its disengage sweep
        // must drop the engaged flag when the stream ends and the other deck never started.
        val decodePort = FakeDecodePort(totalFrames = 200)
        val deck1 = Deck(decodePort) { _, count -> count }
        val deck2 = Deck(decodePort) { _, count -> count }
        val audioEnginePort = FakeAudioEnginePort()
        val database = inMemoryDatabase()
        val tinyId = insertTrack(database, "file:///tiny.wav")
        val analysisRepository = AnalysisRepository(database)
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
            sessionStore = SessionStore(FakeSessionPersistence()),
            transitionPatternSelector = { ClassicCrossfadePattern },
        )
        controller.start()
        controller.onAutoDjEngagedChanged(true)
        controller.onTrackTap(DeckId.DECK_1, tinyId, "Tiny", source("tiny"))

        waitUntil(timeoutMs = 4_000) {
            !controller.state.value.autoDjEngaged &&
                controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId == null
        }
    }

    @Test
    fun `a PAUSED other deck cannot bootstrap a new set onto it`() {
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        val c1 = insertAnalyzedCandidate(fx, "file:///c1.wav", bpm = 127f)
        fx.controller.start()
        // load-stopped (spec: track-tap-loads-stopped, 2026-10-15): engage first, then engine-start
        // (tapEngineStart, not tapAndPlay — the engaged engine starts the deck itself).
        fx.controller.onToggleAutoDj()
        tapEngineStart(fx.controller, DeckId.DECK_1, playingId, "P", source("p"))
        // First auto pick commits c1 onto DECK_2 (held stopped).
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId == c1
        }
        // Cross the start boundary so DECK_2 is really PLAYING.
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 3_510_001L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING
        }
        // Pause DECK_2, stop DECK_1: the set is parked/paused, engaged drops (both not playing).
        fx.controller.onPlayPause(DeckId.DECK_2)
        fx.controller.onStop(DeckId.DECK_1)
        waitUntil(timeoutMs = 2_000) { !fx.controller.state.value.autoDjEngaged }

        // Manually load a NEW track on the PAUSED deck: a tap only loads (STOPPED) and never
        // engages auto-DJ — the user's AUTO MIX toggle is the only engagement path (Story 5.10),
        // so a set the user left paused is not resurrected by a load.
        val manualId = insertTrack(fx.database, "file:///manual.wav")
        fx.controller.onTrackTap(DeckId.DECK_2, manualId, "Manual", source("manual"))
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId == manualId
        }
        Thread.sleep(300) // grace window: a spurious engagement would fire inside this window
        assertEquals(false, fx.controller.state.value.autoDjEngaged)
    }

    @Test
    fun `a plain tap never engages auto-DJ (load-stopped)`() {
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId == playingId
        }
        Thread.sleep(300)
        assertEquals(false, fx.controller.state.value.autoDjEngaged)
    }

    @Test
    fun `a degraded cycle hands off the decks and the loop re-arms the next cycle (patch 1)`() {
        val fx = newMixCycleController()
        val c1 = insertAnalyzedCandidate(fx, "file:///c1.wav", bpm = 128f)
        val c2 = insertAnalyzedCandidate(fx, "file:///c2.wav", bpm = 128f)
        val c3 = insertAnalyzedCandidate(fx, "file:///c3.wav", bpm = 128f)
        // Ambient playing track (sidecar CURRENT_VERSION, genuinely null BPM -> no derivable
        // grid): the resolver's sidecar fast path hands it back instantly, so the playing deck
        // is DETERMINISTICALLY gridless at plan time -> the cycle degrades, every time (the
        // untagged-tap recipe raced the detectAndPersist lane for the same outcome).
        saveAnalysisRow(fx, 999L, bpm = null, key = null, grid = null)
        fx.controller.start()
        tapAndPlay(fx.controller, DeckId.DECK_1, 999L, "P", source("p"))

        fx.controller.onAutoDjEngagedChanged(true)
        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)

        // Degrade: D2 plays c1 immediately (NO_GRID hand-off), the role-swapped D1 is stopped.
        waitUntil(timeoutMs = 8_000) {
            val d1 = fx.controller.state.value.decks.getValue(DeckId.DECK_1)
            val d2 = fx.controller.state.value.decks.getValue(DeckId.DECK_2)
            d2.nowPlayingTrackId == c1 &&
                d2.transportState == DeckTransportState.PLAYING &&
                d2.statusMessage == Command.MIX_CYCLE_NO_GRID_MESSAGE &&
                d1.transportState == DeckTransportState.STOPPED
        }

        // The loop survives the degrade: cycle 2 commits a fresh candidate onto the freed D1
        // while engaged stays ON — no dead air, no stuck set (AD-7, FR-4.1).
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId in setOf(c2, c3)
        }
        assertEquals(true, fx.controller.state.value.autoDjEngaged)
    }

    @Test
    fun `pool exhaustion disengages the auto-DJ flag (patch 2b)`() {
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        val c1 = insertAnalyzedCandidate(fx, "file:///c1.wav", bpm = 128f)
        fx.controller.start()
        tapAndPlay(fx.controller, DeckId.DECK_1, playingId, "P", source("p"))
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 45_000L)
        fx.controller.onAutoDjEngagedChanged(true)
        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)
        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.isNotEmpty() == true }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 3_510_001L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING
        }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 4_950_001L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.STOPPED
        }
        // Cycle 2 exhausts (c1 now sits in the no-repeat pool) -> the flag must come OFF so a
        // later New-set tap can re-engage cleanly through the bootstrap.
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).statusMessage == Command.POOL_EXHAUSTED_MESSAGE
        }
        waitUntil(timeoutMs = 2_000) { !fx.controller.state.value.autoDjEngaged }
    }

    @Test
    fun `stopping the playing deck mid-transition never re-arms a ghost cycle (patch 4)`() {
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        val c1 = insertAnalyzedCandidate(fx, "file:///c1.wav", bpm = 128f)
        fx.controller.start()
        tapAndPlay(fx.controller, DeckId.DECK_1, playingId, "P", source("p"))
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 45_000L)
        fx.controller.onAutoDjEngagedChanged(true)
        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)
        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.isNotEmpty() == true }

        // User stops the playing deck mid-transition (candidate still held): AD-4 user wins, the
        // armed transition is cancelled outright - its completion hook never runs.
        fx.controller.onStop(DeckId.DECK_1)
        waitUntil(timeoutMs = 5_000) { !fx.controller.state.value.autoDjEngaged }

        Thread.sleep(400) // grace window: a ghost re-arm would load a new pick inside this window
        // Story 3.12 (Decision A / Implementation rule 1): the interrupted transition releases
        // its HELD candidate to a genuine STOPPED (completeStopDeckCore - decoder closed,
        // nowPlayingTrackId cleared), NOT the pre-3.12 shim where a held-but-abandoned candidate
        // stayed loaded (STOPPED+primed, c1 still shown) forever with its decode-ahead thread
        // orphaned. Asserting null here is the stronger proof of "no re-arm": a ghost re-arm would
        // have loaded some OTHER non-null candidate, never left the field null.
        assertEquals(
            null,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId,
            "no cycle may re-arm after the set was stopped - the interrupted held candidate ($c1) is released, not resurrected as a new pick",
        )
        assertEquals(
            DeckTransportState.STOPPED,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState,
        )
    }

    @Test
    fun `a restored engaged session re-arms the next cycle once the playing deck is re-linked (patch 6)`() {
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        val c1 = insertAnalyzedCandidate(fx, "file:///c1.wav", bpm = 128f)
        fx.controller.start()

        fx.controller.restoreSession(
            SessionSnapshot(
                mixerState = MixerState(
                    autoDjEngaged = true,
                    decks = mapOf(
                        DeckId.DECK_1 to DeckState(
                            id = DeckId.DECK_1,
                            transportState = DeckTransportState.PLAYING,
                            nowPlayingTrackId = playingId,
                            nowPlayingTitle = "Resumed P",
                            bpm = 128f,
                        ),
                        DeckId.DECK_2 to DeckState(id = DeckId.DECK_2),
                    ),
                ),
                epochProgress = EpochProgress(currentTrackId = playingId, timeInCurrentTrackMs = 0L),
            ),
        )

        // reconnectRestoredDecks re-links p onto the live DECK_1 deck; the re-arm's bounded poll
        // waits until that real deck is genuinely playing with a loaded track, then commits the
        // next candidate onto the freed DECK_2 — the loop resumes after kill/restart (AD-5).
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId == playingId
        }
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId == c1
        }
        assertEquals(true, fx.controller.state.value.autoDjEngaged)
    }

    @Test
    fun `Story 3_12 - restoring a session with a HELD candidate reconnects it paused and gracefully disengages auto-DJ`() {
        // Story 3.12 (Decision B, owner-approved restore normalization): a persisted HELD deck
        // collapses to PAUSED on restore (SessionEpochMapper) and reconnectRestoredDecks re-links
        // it loaded-but-silent, without autoplay - exactly like any other restored PAUSED deck.
        //
        // Known, accepted boundary (discovered auditing this story, not named by any AC): a
        // PAUSED-with-loaded-track deck is indistinguishable from a deck the USER deliberately
        // left paused (by design - see "a PAUSED other deck cannot bootstrap a new set onto it
        // (patch 2 gate)" elsewhere in this file), so maybeReArmRestoredSet's freed-deck search
        // (which requires a genuinely STOPPED deck, matching MixCycleEngine.commit's own
        // commit-target gate) never matches it. The set therefore does NOT seamlessly continue
        // auto-mixing across this exact restart window - auto-DJ cleanly disengages instead
        // (never a crash, never a hang; the user can resume DECK_2 manually or re-engage auto-DJ
        // themselves). This is a narrower outcome than the pre-3.12 world (where the held
        // candidate restored as a fake, track-less STOPPED deck and a brand-new candidate
        // re-armed seamlessly onto it) - disclosed in deferred-work.md as an accepted trade-off
        // of promoting HELD to a real, reported state.
        val fx = newMixCycleController()
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        val heldId = insertAnalyzedCandidate(fx, "file:///c1.wav", bpm = 128f)
        fx.controller.start()

        fx.controller.restoreSession(
            SessionSnapshot(
                mixerState = MixerState(
                    autoDjEngaged = true,
                    decks = mapOf(
                        DeckId.DECK_1 to DeckState(
                            id = DeckId.DECK_1,
                            transportState = DeckTransportState.PLAYING,
                            nowPlayingTrackId = playingId,
                            nowPlayingTitle = "Resumed P",
                            bpm = 128f,
                        ),
                        DeckId.DECK_2 to DeckState(
                            id = DeckId.DECK_2,
                            transportState = DeckTransportState.HELD,
                            nowPlayingTrackId = heldId,
                            nowPlayingTitle = "Held Candidate",
                        ),
                    ),
                ),
                epochProgress = EpochProgress(currentTrackId = playingId, timeInCurrentTrackMs = 0L),
            ),
        )

        // The HELD->PAUSED collapse is pure, synchronous state math (SessionEpochMapper) - true
        // immediately, no waitUntil needed.
        assertEquals(DeckTransportState.PAUSED, fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState)
        // reconnectRestoredDecks' own re-link is async - wait for it to land, then confirm the
        // deck stays PAUSED (loaded-but-silent, never autoplayed) per Decision B.
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId == heldId
        }
        assertEquals(
            DeckTransportState.PAUSED,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState,
            "Decision B: reconnectRestoredDecks re-links a restored PAUSED deck loaded-but-silent, never autoplaying it",
        )
        // Known boundary (see test KDoc above): auto-DJ gracefully disengages rather than hanging
        // or crashing, since the reconnected PAUSED-with-track deck is never treated as "freed."
        waitUntil(timeoutMs = 8_000) { !fx.controller.state.value.autoDjEngaged }
    }

    @Test
    fun `a restored engaged session with both decks stopped keeps the AUTO MIX mode in place (user requirement 2026-10-11)`() {
        // User requirement 2026-10-11: at startup the AUTO MIX mode from the prior session must be
        // in place with the expected control layout (automix disabled only when there is no prior
        // session). A restored snapshot that was engaged with both decks stopped is exactly AC-3's
        // load-a-track-to-start state — the flag must NOT normalize off, and the transport-sync
        // sweep must not flash it off either (a fresh controller has autoDjSetHasStarted=false;
        // restore re-links no stopped deck, so nothing ever marks a set started).
        val fx = newMixCycleController()
        fx.controller.start()
        fx.controller.restoreSession(
            SessionSnapshot(
                mixerState = MixerState(
                    autoDjEngaged = true,
                    decks = mapOf(
                        DeckId.DECK_1 to DeckState(id = DeckId.DECK_1),
                        DeckId.DECK_2 to DeckState(id = DeckId.DECK_2),
                    ),
                ),
                epochProgress = EpochProgress(currentTrackId = null, timeInCurrentTrackMs = 0L),
            ),
        )
        Thread.sleep(700) // comfortably beyond several TRANSPORT_SYNC_INTERVAL_MS (200 ms) sweep ticks
        assertEquals(
            true,
            fx.controller.state.value.autoDjEngaged,
            "the restored engaged AUTO MIX mode stays in place across restore + transport-sync sweep",
        )
        // The set then starts the normal engaged way: a manual load boots the first track and the
        // set is genuinely running (P-5 / AC-3 second Given) with the flag still engaged.
        // load-stopped (spec: track-tap-loads-stopped, 2026-10-15): a manual load while engaged
        // with nothing playing engine-starts the tapped track and seeds the loop. The seed cycle
        // EXCLUDES the now-current track, so the pool needs a real next pick or the cycle exhausts
        // and (correctly) disengages auto-DJ — provide an analyzed candidate so the set genuinely runs.
        val trackId = insertTrack(fx.database, "file:///loaded.wav")
        insertAnalyzedCandidate(fx, "file:///next.wav", bpm = 128f)
        fx.controller.onTrackTap(DeckId.DECK_1, trackId, "Loaded", source("loaded"))
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING
        }
        assertEquals(true, fx.controller.state.value.autoDjEngaged, "the manual load starts the set, AUTO MIX stays on")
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

    // ── Story 3.11: auto-mix rearm after user skip/override + natural continuation ─

    /**
     * The originally reported bug, reproduced end-to-end as a regression test: "after the user
     * presses Skip mid-set to override the engine's pick, the alternate track mixes in fine, but
     * the auto-DJ loop fails to re-arm the SUBSEQUENT cycle." This test proves the fix by driving
     * a skip pressed during the silent pre-roll (AC-5) all the way through the re-armed pick's
     * OWN transition to completion, and asserting the loop then arms a FURTHER cycle on its own
     * (AC-1, AC-2, AC-3, AC-4, AC-6) — exactly the step the original bug lost.
     */
    @Test
    fun `onSkip during the pre-roll - the re-armed pick's own transition completes and the loop continues into a further cycle`() {
        val total = 11_520_000 // 4 min @128 BPM = exactly 128 bars at 90_000-per-bar (same exact-fit derivation as Story 3-8 AC-6).
        val fx = newMixCycleController(totalFrames = total)
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        // 3 spare candidates: one is discarded by the skip, one lands the skip's own re-pick, one
        // is left over for the loop's OWN subsequent re-arm (a fresh no-repeat pool entry).
        insertAnalyzedCandidate(fx, "file:///c1.wav", bpm = 128f)
        insertAnalyzedCandidate(fx, "file:///c2.wav", bpm = 128f)
        insertAnalyzedCandidate(fx, "file:///c3.wav", bpm = 128f)
        fx.controller.start()
        // load-stopped (spec: track-tap-loads-stopped, 2026-10-15): engage first, then the manual
        // load of the first track engine-starts it and seeds the loop (a tap no longer engages).
        fx.controller.onToggleAutoDj()
        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING
        }

        // Bootstrap cycle 1 committed pre-boundary (silent pre-roll) — the pick this skip discards.
        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.containsKey(DeckId.DECK_1) == true }
        val discardedTrackId = fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId
        assertTrue(discardedTrackId != null, "the bootstrap cycle must have committed a candidate onto DECK_2 before the skip")

        // AC-5: skip pressed during the pre-roll (nothing audible has changed yet — DECK_2 is
        // still held stopped, DECK_1's position is still ~0, well before the 10_080_000 boundary).
        fx.controller.onSkip()

        // AC-1/AC-4: the skip discards the old pick and re-arms a NEW one on the freed deck.
        waitUntil(timeoutMs = 8_000) {
            val deck2 = fx.controller.state.value.decks.getValue(DeckId.DECK_2)
            deck2.nowPlayingTrackId != null && deck2.nowPlayingTrackId != discardedTrackId
        }
        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.containsKey(DeckId.DECK_1) == true }

        // Let the skip's own re-armed transition run all the way through: cross the start
        // boundary (DECK_2 starts) then the outgoing ramp's end (DECK_1 stops, completing the
        // transition the skip itself triggered).
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 10_080_001L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING
        }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 11_520_001L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.STOPPED
        }

        // AC-2/AC-3/AC-6 (the exact step the original bug lost): the loop re-arms a FURTHER cycle
        // on the now-solo DECK_2, entirely on its own, with no further user input.
        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.containsKey(DeckId.DECK_2) == true }
        assertEquals(
            true,
            fx.controller.state.value.autoDjEngaged,
            "autoDjEngaged must remain true through the skip and into the following cycle (AC-3)",
        )
    }

    /**
     * The "mid-transition skip" variant Task 3 calls out separately: the user's skip lands AFTER
     * the current transition has already crossed its boundary (genuinely mid-fade), not during
     * the silent pre-roll. AD-4 user-wins still applies — the skip's own direct
     * `interruptArmedTransition()` call (unconditional, at `onSkip`'s own top) still tears down
     * the live fade — and the loop must still recover and continue afterward, exactly like the
     * pre-roll variant above.
     */
    @Test
    fun `onSkip mid-fade (after the boundary crosses) still lets the loop recover and continue`() {
        val total = 11_520_000
        val fx = newMixCycleController(totalFrames = total)
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        insertAnalyzedCandidate(fx, "file:///c1.wav", bpm = 128f)
        insertAnalyzedCandidate(fx, "file:///c2.wav", bpm = 128f)
        fx.controller.start()
        // load-stopped (spec: track-tap-loads-stopped, 2026-10-15): engage first, then the manual
        // load engine-starts the first track and seeds the loop.
        fx.controller.onToggleAutoDj()
        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING
        }
        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.containsKey(DeckId.DECK_1) == true }

        // Cross the boundary — the transition is now genuinely mid-fade ("windowed") before the
        // user acts.
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 10_080_001L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING
        }

        fx.controller.onSkip()

        // The mid-fade skip still recovers: a fresh cycle re-arms and the loop keeps running.
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState != DeckTransportState.PLAYING ||
                fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState != DeckTransportState.STOPPED
        }
        assertEquals(true, fx.controller.state.value.autoDjEngaged, "autoDjEngaged must survive a mid-fade skip")
    }

    /**
     * AC-7/AC-9 (the natural-continuation trigger — no skip, no user input at all): reproduces
     * the 2026-09-14 manual-testing finding that a clean multi-cycle set could go dead-air at the
     * 3rd boundary. Drives 3 full natural cycles back-to-back with zero user input and asserts
     * the loop survives every single one — the generation-keyed continuation guard
     * ([MixerController.maybeContinueAutoDjLoop]) is what makes cycle 3 reachable at all: without
     * it, a stray/racing continuation call could self-interrupt a still-live window (AC-9).
     */
    @Test
    fun `the loop survives at least 3 consecutive natural cycles with zero user input`() {
        val total = 11_520_000
        // Story 3.11: a generous stalled-poll budget (vs. the 250ms/12-poll = 3s production
        // default) - this test drives 3 whole cycles' worth of `waitUntil` polling in real wall-
        // clock time before each of its own `setAudiblePosition` calls lands; without this, the
        // BACKGROUND `awaitAudibleBoundary` coroutine (which polls on a REAL `delay`, not a virtual
        // clock) can itself hit the production stall ceiling first and silently self-complete on a
        // stale (never-advanced) reading - exactly the AC-8 stalled-clock hazard this story's own
        // root-cause section flags, reproduced here as a test-timing artifact rather than a real
        // production bug. A generous budget removes the race entirely; it changes nothing about
        // what is under test (the loop-continuation/generation-guard logic itself).
        val fx = newMixCycleController(totalFrames = total, transitionMaxStalledPolls = 10_000)
        val playingId = insertTrack(fx.database, "file:///p.wav")
        saveAnalysisRow(fx, playingId, bpm = 128f, key = "8A", grid = BeatGrid.fromBpm(128f, 48_000))
        insertAnalyzedCandidate(fx, "file:///c1.wav", bpm = 128f)
        insertAnalyzedCandidate(fx, "file:///c2.wav", bpm = 128f)
        insertAnalyzedCandidate(fx, "file:///c3.wav", bpm = 128f)
        fx.controller.start()
        // load-stopped (spec: track-tap-loads-stopped, 2026-10-15): engage first, then the manual
        // load engine-starts the first track and seeds the loop.
        fx.controller.onToggleAutoDj()
        fx.controller.onTrackTap(DeckId.DECK_1, playingId, "P", source("p"))
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING
        }

        // Cycle 1: DECK_1 -> DECK_2.
        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.containsKey(DeckId.DECK_1) == true }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 10_080_001L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING
        }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 11_520_001L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.STOPPED
        }
        assertEquals(true, fx.controller.state.value.autoDjEngaged, "the loop must survive into cycle 2 (no user input)")

        // Cycle 2: DECK_2 (now solo) -> DECK_1. DECK_2 last sounded 0 frames ago at the moment
        // cycle 2 arms, so its own committed candidate again arms latest-viable (10_080_000).
        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.containsKey(DeckId.DECK_2) == true }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_2, 10_080_001L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING
        }
        // Story 3.11 (test-fixture note): the FAKE audio engine's audiblePositionFrames counter
        // never auto-resets across a deck-slot's reuse (unlike production's real
        // clearDecodedTrackSource, which zeroes it on every fresh load) — DECK_1 is about to begin
        // its OWN fresh playback from frame 0 as cycle 2's incoming deck, so this reset mirrors
        // what a genuine restart would do. Without it, DECK_1 would carry cycle 1's stale
        // 11_520_001 reading into cycle 3 (where DECK_1 becomes the "playing" reference again),
        // starving the planner of runway and degrading cycle 3 instead of arming it.
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 0L)
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_2, 11_520_001L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.STOPPED
        }
        assertEquals(
            true,
            fx.controller.state.value.autoDjEngaged,
            "the loop must survive into cycle 3 — this is exactly the boundary the 2026-09-14 dead-air reproduction lost",
        )

        // Cycle 3: DECK_1 (now solo again) -> DECK_2. Reaching this cycle's own arm at all is the
        // regression assertion — the original bug went silent before a 3rd cycle ever armed.
        waitUntil(timeoutMs = 8_000) { fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.containsKey(DeckId.DECK_1) == true }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 10_080_001L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING
        }
        assertEquals(true, fx.controller.state.value.autoDjEngaged, "the loop must still be engaged after 3 full natural cycles")
    }

    /**
     * AC-9's direct guard-level proof: a `requestMixCycle` call landing while the CURRENT arm is
     * already past its boundary (genuinely mid-fade, "windowed") must be a complete no-op — it
     * must never call `interruptArmedTransition()` (which would bump `armedGeneration` and revoke
     * the still-live envelope out from under an active fade). This is the defensive half of the
     * fix: even if some racing caller (a stray/duplicate loop-continuation) reaches
     * `requestMixCycle` while a real fade is live, the live envelope and the still-fading deck's
     * transport state must survive completely untouched.
     */
    @Test
    fun `requestMixCycle arriving while the armed transition is already windowed is a no-op`() {
        val fx = newArmedFixture()
        fx.controller.onAutoDjEngagedChanged(true)

        // Cross the boundary — DECK_2 starts, the transition is now genuinely mid-fade.
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 3_510_001L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING
        }
        val envelopeBefore = fx.audioEnginePort.lastPublishedSnapshot!!.envelopes.getValue(DeckId.DECK_1)
        val deck2TrackBefore = fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId

        // Simulate a stray/racing continuation call landing mid-fade.
        fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)

        Thread.sleep(200) // give an (incorrect) interrupt every chance to land before asserting.
        assertEquals(
            envelopeBefore,
            fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.get(DeckId.DECK_1),
            "a requestMixCycle call arriving mid-fade must never touch the live envelope",
        )
        assertEquals(
            DeckTransportState.PLAYING,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState,
            "the still-fading incoming deck must not be reset by a no-op continuation",
        )
        assertEquals(
            deck2TrackBefore,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId,
            "the still-fading incoming deck's identity must not change",
        )
        assertEquals(true, fx.controller.state.value.autoDjEngaged)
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
        tapAndPlay(fx.controller, DeckId.DECK_1, playingId, "P", source("p"))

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

    // --- Library BPM/Camelot-key scan ---

    private class ScanFixture(
        val controller: MixerController,
        val analysisRepository: AnalysisRepository,
        val database: AppDatabase,
    )

    /**
     * A dedicated, real (non-mix-cycle) fixture for `onScanLibrary` tests: a real [LibraryRepository]
     * backed by an in-memory database (so `list()` returns genuine rows), a real
     * [TrackAnalysisResolver] wired to a short (2s) [FakeDecodePort] fixture so
     * `detectAndPersist`'s paced decode loop (`CHUNK_PACING_MS`) finishes in about a second per
     * track needing detection instead of the ~35-40s a full 60s `TARGET_SECONDS` window would cost.
     */
    private fun newScanController(tagExtractor: TagExtractor = FakeTagExtractor(TagReadResult.Ok(null))): ScanFixture {
        val database = inMemoryDatabase()
        val decodePort = FakeDecodePort(totalFrames = 48_000 * 2)
        // Ring-full pushFrames: a played deck stays deterministically PLAYING (only this fixture's
        // scan-refusal test loads a deck; the other scan tests never do, so a full ring is inert).
        val deck1 = Deck(decodePort) { _, _ -> 0 }
        val deck2 = Deck(decodePort) { _, _ -> 0 }
        val audioEnginePort = FakeAudioEnginePort()
        val analysisRepository = AnalysisRepository(database)
        val libraryRepository = LibraryRepository(database, tagExtractor = FakeTagExtractor(TagReadResult.Ok(null)), sourceFileName = { null })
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
            libraryRepository = libraryRepository,
            transitionPatternSelector = { ClassicCrossfadePattern },
        )
        return ScanFixture(controller, analysisRepository, database)
    }

    @Test
    fun `onScanLibrary analyzes tracks missing analysis and verifies lengths for already-resolved ones`() {
        val fx = newScanController()
        val resolvedId = insertTrack(fx.database, "file:///resolved.wav")
        fx.analysisRepository.saveAnalysis(
            resolvedId,
            AnalysisResult(AnalysisResult.CURRENT_VERSION, 128f, "8A", null, waveformOverview = listOf(0.25f, 0.5f, 1f, 0.5f), structureFingerprint = StructureSignals.FINGERPRINT, beatGridDoc = BeatGridDoc.encode(BeatGridDoc(0L, 0L, 0f, BeatGridDoc.GridSource.LOW_CONFIDENCE))),
        )
        val missingId = insertTrack(fx.database, "file:///missing.wav")
        // Already resolved AND already length-verified — must NOT be re-verified (no fresh decode,
        // the persisted value survives).
        val preVerifiedId = insertTrack(fx.database, "file:///preverified.wav")
        fx.analysisRepository.saveAnalysis(
            preVerifiedId,
            AnalysisResult(AnalysisResult.CURRENT_VERSION, 132f, "9A", null, decodedTotalFrames = 12_345L, waveformOverview = listOf(0.25f, 0.5f, 1f, 0.5f), structureFingerprint = StructureSignals.FINGERPRINT, beatGridDoc = BeatGridDoc.encode(BeatGridDoc(0L, 0L, 0f, BeatGridDoc.GridSource.LOW_CONFIDENCE))),
        )

        val progressCalls = mutableListOf<Pair<Int, Int>>()
        var completedAnalyzed = -1
        var completedVerified = -1
        var completedTotal = -1
        val started = fx.controller.onScanLibrary(
            onProgress = { processed, total -> progressCalls.add(processed to total) },
            onComplete = { analyzed, verified, total ->
                completedAnalyzed = analyzed
                completedVerified = verified
                completedTotal = total
            },
        )

        assertTrue(started, "a scan must start when no deck is playing and a library is wired")
        waitUntil(timeoutMs = 20_000) { completedTotal >= 0 }

        assertEquals(3, completedTotal, "all library tracks must be counted")
        assertEquals(1, completedAnalyzed, "only the track missing analysis needed real detection")
        assertEquals(1, completedVerified, "only the resolved-but-unverified track needed a length verification pass")
        assertTrue(progressCalls.isNotEmpty(), "onProgress must fire at least once")
        assertEquals(3, progressCalls.last().first, "progress must reach the full total by the end")
        assertNotNull(fx.analysisRepository.loadAnalysis(missingId), "the previously-missing track must now have a persisted analysis result")
        assertEquals(
            96_000L,
            fx.analysisRepository.loadAnalysis(missingId)?.decodedTotalFrames,
            "a genuinely detected track records its verified decode length (the 2s fake supplies 96,000 frames)",
        )
        val resolved = fx.analysisRepository.loadAnalysis(resolvedId)
        assertEquals(96_000L, resolved?.decodedTotalFrames, "the resolved track's length is verified without re-detecting BPM/key")
        assertEquals(128f, resolved?.bpm, "verification preserves the resolved BPM")
        assertEquals("8A", resolved?.musicalKey, "verification preserves the resolved key")
        assertEquals(
            12_345L,
            fx.analysisRepository.loadAnalysis(preVerifiedId)?.decodedTotalFrames,
            "an already-verified track is not re-decoded and its value is preserved",
        )
    }

    @Test
    fun `onScanLibrary backfills the waveform overview for an analyzed-but-waveform-less row (Story 5-3 AC-4)`() {
        val fx = newScanController()
        // EXACTLY the shape Story 5-3 targets: a CURRENT_VERSION row with full analysis but a NULL
        // waveform overview (a pre-5-3 detection row, or a tag fast-path row). The AD-8 gate must
        // classify it as under-analysis, so Scan Library re-detects to backfill the overview IN
        // PLACE — counted as ANALYZED (never as the verify-only path, which assumes a complete row).
        val legacyId = insertTrack(fx.database, "file:///backfill.wav")
        fx.analysisRepository.saveAnalysis(
            legacyId,
            AnalysisResult(
                analysisVersion = AnalysisResult.CURRENT_VERSION,
                bpm = 128f,
                musicalKey = "8A",
                beatGrid = BeatGrid.fromBpm(128f, 48_000),
            ),
        )

        var completedAnalyzed = -1
        var completedVerified = -1
        var completedTotal = -1
        val started = fx.controller.onScanLibrary(
            onProgress = { _, _ -> },
            onComplete = { analyzed, verified, total ->
                completedAnalyzed = analyzed
                completedVerified = verified
                completedTotal = total
            },
        )

        assertTrue(started)
        waitUntil(timeoutMs = 20_000) { completedTotal >= 0 }

        assertEquals(1, completedTotal)
        assertEquals(1, completedAnalyzed, "a waveform-less row is under-analysis and must be (re-)detected")
        assertEquals(0, completedVerified, "the backfill is a genuine detection pass, never the verify-only path")
        val backfilled = fx.analysisRepository.loadAnalysis(legacyId)
        assertEquals(
            listOf(0.25f, 0.5f, 1f, 0.5f),
            backfilled?.waveformOverview,
            "the re-detection must persist the overview through the repository codec",
        )
        assertEquals(
            96_000L,
            backfilled?.decodedTotalFrames,
            "the backfill pass covers the full stream like any real detection (the 2s fake supplies 96,000 frames)",
        )
    }

    @Test
    fun `onScanLibrary handles an empty library`() {
        val fx = newScanController()

        var completedTotal = -1
        val started = fx.controller.onScanLibrary(
            onProgress = { _, _ -> },
            onComplete = { _, _, total -> completedTotal = total },
        )

        assertTrue(started)
        waitUntil(timeoutMs = 5_000) { completedTotal >= 0 }
        assertEquals(0, completedTotal)
    }

    @Test
    fun `onScanLibrary refuses to start while a deck is PLAYING`() {
        val fx = newScanController()
        val playingTrackId = insertTrack(fx.database, "file:///playing.wav")
        tapAndPlay(fx.controller, DeckId.DECK_1, playingTrackId, "Playing", source("playing"))

        var completeFired = false
        val started = fx.controller.onScanLibrary(
            onProgress = { _, _ -> },
            onComplete = { _, _, _ -> completeFired = true },
        )

        assertFalse(started, "a scan must refuse to start while a deck is PLAYING")
        Thread.sleep(200) // generous grace window - onComplete must never fire for a refused scan
        assertFalse(completeFired, "neither callback may ever fire for a refused scan")
    }

    @Test
    fun `onScanLibrary refuses to start when no library repository is wired`() {
        val (controller, _, _) = newController() // no libraryRepository passed - defaults to null

        val started = controller.onScanLibrary(onProgress = { _, _ -> }, onComplete = { _, _, _ -> })

        assertFalse(started)
    }

    @Test
    fun `a second onScanLibrary call while one is already running is refused`() {
        val fx = newScanController()
        // Two tracks needing real detection so the first scan is still genuinely in flight
        // (running on Dispatchers.Default) when the second call lands immediately afterward.
        insertTrack(fx.database, "file:///a.wav")
        insertTrack(fx.database, "file:///b.wav")

        val firstStarted = fx.controller.onScanLibrary(onProgress = { _, _ -> }, onComplete = { _, _, _ -> })
        val secondStarted = fx.controller.onScanLibrary(onProgress = { _, _ -> }, onComplete = { _, _, _ -> })

        assertTrue(firstStarted)
        assertFalse(secondStarted, "a second scan must be refused while the first is still running")
    }

    // --- Story 2.26: per-deck gain fader (sprint-change-proposal-2026-09-10-gain-fader.md) ---

    @Test
    fun `arming a transition engages the GAIN flag and mirrors both decks' envelopes`() {
        // Story 2.26 arm-block wiring (Story 3.4's already-existing arm path, extended): the fader's
        // readback and glow ride these state mirrors, so arming must engage them exactly like the
        // render-side envelope commit.
        val fx = newMixCycleController(transitionMaxStalledPolls = 1_000)
        armOn(fx)
        // The arm block publishes the RENDER envelopes first, then the STATE mirrors + GAIN flag
        // dispatches - wait on the state condition, or a fast read of the render snapshot races
        // the flag/mirror assertions below.
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).automationEngaged.getValue(ControlId.GAIN)
        }
        val deck1 = fx.controller.state.value.decks.getValue(DeckId.DECK_1)
        val deck2 = fx.controller.state.value.decks.getValue(DeckId.DECK_2)
        assertTrue(deck1.automationEngaged.getValue(ControlId.GAIN), "arming engages the playing deck's gain automation")
        assertTrue(deck2.automationEngaged.getValue(ControlId.GAIN), "arming engages the held deck's gain automation")
        assertEquals(GainRamp(startFrame = 3_510_000L, endFrame = 4_950_000L, startGain = 1f, endGain = 0f), deck1.gainEnvelope)
        assertEquals(GainRamp(startFrame = 0L, endFrame = 1_440_000L, startGain = 0f, endGain = 1f), deck2.gainEnvelope)
    }

    @Test
    fun `a user gain drag publishes a static hold ramp and drops the GAIN flag and mirror - the fader shows absolute deck volume`() {
        // User wins (AD-4) applied to the gain node: the deck sounds at EXACTLY the dragged value
        // (the render envelope IS the per-deck gain path, so a flat hold ramp replaces the
        // automation ramp), the flag drops, and the envelope mirror clears so the readback shows
        // the held value — not "automation engaged".
        val fx = newMixCycleController(transitionMaxStalledPolls = 1_000)
        armOn(fx)
        // Same race guard as the arming test above: wait for the STATE flag, not the render
        // snapshot, before the "precondition: armed" assert.
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).automationEngaged.getValue(ControlId.GAIN)
        }
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 45_000L)

        fx.controller.onGainChanged(DeckId.DECK_1, 0.3f)

        val deck1 = fx.controller.state.value.decks.getValue(DeckId.DECK_1)
        assertFloatEquals(0.3f, deck1.gain)
        assertEquals(false, deck1.automationEngaged.getValue(ControlId.GAIN), "a user drag must drop the gain automation flag")
        assertEquals(null, deck1.gainEnvelope, "a user hold is NOT automation - the envelope mirror must clear (the fader draws the held value)")
        val hold = fx.audioEnginePort.lastPublishedSnapshot!!.envelopes.getValue(DeckId.DECK_1)
        assertEquals(45_000L, hold.startFrame, "the hold anchors at the deck's audible frame")
        assertEquals(48_000L * 3_600L, hold.endFrame - hold.startFrame, "the hold is a long static ramp - effectively forever for a drag")
        assertFloatEquals(0.3f, hold.startGain)
        assertFloatEquals(0.3f, hold.endGain)
    }

    @Test
    fun `after 3s idle the gain fader hands back to identity when no automation envelope is live`() {
        // The deck is under NO transition: the hand-back returns to 1f, the GAIN flag stays clear
        // (nothing is automated), and - critically - the RENDER envelope is replaced with a
        // to-identity ramp so the old static hold cannot keep pinning the deck to the held value.
        val fx = newTwoDeckController(automationResumeDelayMs = 40L)

        fx.controller.onGainChanged(DeckId.DECK_1, 0.4f)
        assertFloatEquals(0.4f, fx.controller.state.value.decks.getValue(DeckId.DECK_1).gain)

        waitUntil(timeoutMs = 4_000) {
            kotlin.math.abs(1f - fx.controller.state.value.decks.getValue(DeckId.DECK_1).gain) < 0.0001f
        }
        val deck1 = fx.controller.state.value.decks.getValue(DeckId.DECK_1)
        assertEquals(false, deck1.automationEngaged.getValue(ControlId.GAIN), "identity hand-back must not claim automation")
        assertEquals(null, deck1.gainEnvelope)
        val ramp = fx.audioEnginePort.lastPublishedSnapshot!!.envelopes.getValue(DeckId.DECK_1)
        assertEquals(GainRamp(startFrame = 0L, endFrame = 48_000L, startGain = 0.4f, endGain = 1f), ramp, "the render envelope must follow the hand-back to identity (not hold the user value)")
    }

    @Test
    fun `after 3s idle the gain fader re-anchors onto a live automation envelope and hands the render back past the resume window`() {
        // The arrival-invariant (AD-4): the deck ramps from its held value onto the LIVE envelope,
        // landing at exactly the envelope's value at the resume window's end frame - then the render
        // envelope swaps back to the true automation ramp (both agree there by construction) so the
        // ongoing fade continues instead of a stale ramp-end value pinning the deck.
        // Review patch (2026-09-10): the glow + envelope mirror now re-engage ONLY once the audible
        // frame has actually crossed the resume window's end - until then the fader keeps drawing
        // the glided state gain (AD-3: the surface shows what the deck actually sounds like, not an
        // envelope the render is not yet running).
        val fx = newMixCycleController(
            automationResumeDelayMs = 40L,
            transitionPollIntervalMs = 250L,
            transitionMaxStalledPolls = 1_000,
        )
        armOn(fx)
        // Same race guard as the tests above: wait for the STATE flag so automationEnvelopes
        // (recorded in the same arm-block sequence, just before the flag dispatch) is populated -
        // the resume hand-back reads it.
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).automationEngaged.getValue(ControlId.GAIN)
        }
        // armed: DECK_1's TRUE envelope is the outgoing ramp, audible parked at 45_000 (armOn).
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 45_000L)

        fx.controller.onGainChanged(DeckId.DECK_1, 0.3f)
        assertFloatEquals(0.3f, fx.controller.state.value.decks.getValue(DeckId.DECK_1).gain)

        // Hand-back: resume window [45_000, 93_000); the outgoing ramp holds 1f until 3_510_000, so
        // the deck ramps back toward 1f (NOT the user's 0.3) - re-anchoring onto the mix schedule.
        // WHILE the audible frame is still inside the window, the fader follows the paced glide:
        // flag clear (no glow), envelope mirror null (not yet re-engaged), render rides the resume
        // ramp.
        waitUntil(timeoutMs = 4_000) {
            kotlin.math.abs(1f - fx.controller.state.value.decks.getValue(DeckId.DECK_1).gain) < 0.0001f
        }
        val midResume = fx.controller.state.value.decks.getValue(DeckId.DECK_1)
        assertFloatEquals(1f, midResume.gain)
        assertEquals(
            false, midResume.automationEngaged.getValue(ControlId.GAIN),
            "the glow must not light mid-hand-back - the render is still on the resume ramp",
        )
        assertEquals(null, midResume.gainEnvelope, "the fader reads the glide, not the envelope, until the crossing")
        assertEquals(
            GainRamp(startFrame = 45_000L, endFrame = 93_000L, startGain = 0.3f, endGain = 1f),
            fx.audioEnginePort.lastPublishedSnapshot!!.envelopes.getValue(DeckId.DECK_1),
            "while the glide lands the render runs the resume ramp",
        )

        // Cross the resume window's end frame: the render envelope must hand back to the TRUE
        // automation ramp (the outgoing fade continues toward 0) - otherwise the ramp-end holds 1f -
        // and the glow + envelope mirror re-engage together so the fader reads the envelope again.
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 94_000L)
        waitUntil(timeoutMs = 4_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).automationEngaged.getValue(ControlId.GAIN) &&
                fx.controller.state.value.decks.getValue(DeckId.DECK_1).gainEnvelope != null
        }
        val afterResume = fx.controller.state.value.decks.getValue(DeckId.DECK_1)
        assertFloatEquals(1f, afterResume.gain)
        assertEquals(GainRamp(startFrame = 3_510_000L, endFrame = 4_950_000L, startGain = 1f, endGain = 0f), afterResume.gainEnvelope)
        waitUntil(timeoutMs = 4_000) {
            fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.get(DeckId.DECK_1) ==
                GainRamp(startFrame = 3_510_000L, endFrame = 4_950_000L, startGain = 1f, endGain = 0f)
        }
    }

    // --- Mix-patterns (the two-pattern rotation feature) ---

    /**
     * Mix-patterns — BassSwap: arming a mix cycle plans through the injected pattern and the first
     * phase's EQ automation lands NOW. In this harness the numbers are the classic fixture's
     * (bar=90_000, 16-bar window -> start 3_510_000, split 720_000, halfEnd 4_230_000); the
     * two-phase bass-swap arm publishes phase 0 only: outgoing HOLDS identity over the first half
     * while the incoming builds 0 -> 0.8, and the incoming deck's low end is snapped to the 40%
     * cut at arm (the "set low end EQ to 40%" impulse) with its EQ_BASS glow lit.
     */
    @Test
    fun `a bass-swap arm publishes only phase 0 and snaps the incoming low end to the 40 percent cut at arm - mix-patterns`() {
        val fx = newMixCycleController(transitionPatternSelector = { BassSwapPattern })
        armOn(fx)
        // The arm block dispatches the EQ snap AFTER the GAIN-flag dispatch, so wait on the EQ value.
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).eq.bass == BassSwapPattern.BASS_CUT
        }
        val envelopes = fx.audioEnginePort.lastPublishedSnapshot!!.envelopes
        assertEquals(
            GainRamp(3_510_000L, 4_230_000L, 1f, 1f),
            envelopes.getValue(DeckId.DECK_1),
            "phase 0's outgoing must HOLD identity across the first half (the pattern's 'hold')",
        )
        assertEquals(
            GainRamp(0L, 720_000L, 0f, BassSwapPattern.BASS_SWAP_CROSS_GAIN),
            envelopes.getValue(DeckId.DECK_2),
            "phase 0's incoming builds to the swap gain in its own unshifted space",
        )
        val deck2 = fx.controller.state.value.decks.getValue(DeckId.DECK_2)
        assertEquals(BassSwapPattern.BASS_CUT, deck2.eq.bass, "the incoming low end is cut to 40% from the arm")
        assertEquals(
            true,
            deck2.automationEngaged.getValue(ControlId.EQ_BASS),
            "the pattern's EQ drive must light the low-end glow (AD-4 true-state)",
        )
        assertEquals(
            GainRamp(3_510_000L, 4_230_000L, 1f, 1f),
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).gainEnvelope,
            "the playing deck's mirror holds identity across phase 0 (the hold)",
        )
        assertEquals(
            GainRamp(0L, 720_000L, 0f, BassSwapPattern.BASS_SWAP_CROSS_GAIN),
            deck2.gainEnvelope,
            "the incoming deck's mirror rides its own armed ramp",
        )
    }

    /**
     * Mix-patterns — multi-phase execution: as the playing deck crosses the mid-window boundary,
     * the eased pattern publishes phase 1's swaps (outgoing identity -> silence; incoming
     * 0.8 -> parity) in the middle of the mix — proving the arm-time publish + phase-loop republish
     * schedule actually steps through the plan's phases in order and the incoming deck is started
     * at the boundary as ever.
     */
    @Test
    fun `the eased pattern publishes the phase 1 swap envelopes when the playing deck crosses the mid-window boundary - mix-patterns`() {
        val fx = newMixCycleController(transitionPatternSelector = { EasedCrossfadePattern })
        armOn(fx)
        waitUntil(timeoutMs = 8_000) {
            fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.get(DeckId.DECK_2) ==
                GainRamp(0L, 720_000L, 0f, EasedCrossfadePattern.CROSS_GAIN)
        }

        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 4_500_000L)

        waitUntil(timeoutMs = 5_000) {
            val snapshot = fx.audioEnginePort.lastPublishedSnapshot
            snapshot?.envelopes?.get(DeckId.DECK_1) == GainRamp(4_230_000L, 4_950_000L, 1f, 0f) &&
                snapshot.envelopes[DeckId.DECK_2] == GainRamp(720_000L, 1_440_000L, EasedCrossfadePattern.CROSS_GAIN, 1f)
        }
        // The mid-window boundary crossing is still a boundary crossing: it starts the held deck.
        assertEquals(
            DeckTransportState.PLAYING,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState,
            "phase 1 publishing must follow the deferred start - the held deck plays from the boundary",
        )
        val deck1 = fx.controller.state.value.decks.getValue(DeckId.DECK_1)
        assertEquals(
            GainRamp(4_230_000L, 4_950_000L, 1f, 0f),
            deck1.gainEnvelope,
            "the state mirror must follow the swap to phase 1's outgoing fade",
        )
    }

    /**
     * Mix-patterns — BassSwap EQ lanes: the per-band glides are driven through the command pipeline
     * (true-state surface), so as phase 1 runs the incoming low end rides its curve from the 40%
     * cut toward middle and the outgoing low end falls from middle toward the cut. The glide paces
     * on the deck's own audible position, so both values converge on exactly the curve's value at
     * the parked audible frames.
     */
    @Test
    fun `the bass-swap EQ glide drives both decks' low end along the phase 1 curves while the fade runs - mix-patterns`() {
        val fx = newMixCycleController(
            transitionPatternSelector = { BassSwapPattern },
            transitionMaxStalledPolls = 1_000,
        )
        armOn(fx)
        // The inbound low-end cut lands at arm (impulse), before the fade runs.
        waitUntil(timeoutMs = 8_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).eq.bass == BassSwapPattern.BASS_CUT
        }

        // Park both decks mid-phase-1: playing deck 4_500_000 (in [halfEnd, windowEnd]), incoming
        // 1_300_000 (in [split, window]).
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 4_500_000L)
        fx.audioEnginePort.setAudiblePosition(DeckId.DECK_2, 1_300_000L)
        waitUntil(timeoutMs = 5_000) {
            fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.get(DeckId.DECK_1) ==
                GainRamp(4_230_000L, 4_950_000L, 1f, 0f)
        }

        val outgoingCurve = EqRamp(4_230_000L, 4_950_000L, EqRamp.MIDDLE_VALUE, BassSwapPattern.BASS_CUT)
        val incomingCurve = EqRamp(720_000L, 1_440_000L, BassSwapPattern.BASS_CUT, EqRamp.MIDDLE_VALUE)
        val expectedOutgoing = outgoingCurve.valueAt(4_500_000L)
        val expectedIncoming = incomingCurve.valueAt(1_300_000L)
        waitUntil(timeoutMs = 5_000) {
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).eq.bass == expectedOutgoing &&
                fx.controller.state.value.decks.getValue(DeckId.DECK_2).eq.bass == expectedIncoming
        }
        assertFloatEquals(expectedOutgoing, fx.controller.state.value.decks.getValue(DeckId.DECK_1).eq.bass)
        assertFloatEquals(expectedIncoming, fx.controller.state.value.decks.getValue(DeckId.DECK_2).eq.bass)
        assertEquals(
            true,
            fx.controller.state.value.decks.getValue(DeckId.DECK_1).automationEngaged.getValue(ControlId.EQ_BASS),
            "both decks' low end must wear the glow while the pattern drives it",
        )
        assertEquals(
            true,
            fx.controller.state.value.decks.getValue(DeckId.DECK_2).automationEngaged.getValue(ControlId.EQ_BASS),
        )
    }

    // ---- Story 8.3 (UX-DR33/OGC FR-9, AD-29): the audition entry point — the normal engine path
    // ---- (fresh load stopped + the one-generation transient grid + seek + play), the armed/
    // ---- in-flight press-time refusal, and the transient never reaching the sidecar.

    @Test
    fun `Story 8_3 - the audition loads stopped with the transient grid and lands playing at the cursor`() {
        // Analyzed row (the Instant cache lane — never a long detection on the shared analysis
        // lane), transient grid ≠ the row's committed grid: only the transient could land it.
        val fx = newMixCycleController()
        val trackId = insertTrack(fx.database, "file:///a.wav")
        saveAnalysisRow(fx, trackId, bpm = 128f, key = "8A", grid = BeatGrid(0L, 22_500L), decodedTotalFrames = 5_000_000L)
        val transient = BeatGrid(90_000L, 22_500L)
        val startFrame = 240_000L
        try {
            val outcome = kotlinx.coroutines.runBlocking {
                fx.controller.onAuditionTrack(
                    deckId = DeckId.DECK_2,
                    trackId = trackId,
                    title = "Auditioned",
                    source = source("a"),
                    transientGrid = transient,
                    startFrame = startFrame,
                )
            }
            assertEquals(AuditionOutcome.Started, outcome)
            waitUntil(timeoutMs = 8_000) {
                val deck = fx.controller.state.value.decks.getValue(DeckId.DECK_2)
                deck.nowPlayingTrackId == trackId && deck.transportState == DeckTransportState.PLAYING
            }
            waitUntil(timeoutMs = 8_000) {
                fx.controller.state.value.decks.getValue(DeckId.DECK_2).beatGrid == transient
            }
            // The in-editor grid rode the load — the row's committed grid is (0, 22_500), so only
            // the transient could have landed this one on the deck (AD-29, one generation only).
            assertEquals(
                transient,
                fx.controller.state.value.decks.getValue(DeckId.DECK_2).beatGrid,
                "the audition's transient grid dispatches for this deck generation (AD-29)",
            )
            // The seek landed at the cursor through the normal seek core (tempo 1f: the audible
            // target equals the clamped source frame), and the deck is unpaused + playing.
            assertTrue(
                fx.audioEnginePort.recordedCalls().contains("seekResetDeckPosition(${DeckId.DECK_2}, $startFrame)"),
                "the audition seeks to the cursor",
            )
            assertTrue(fx.audioEnginePort.recordedCalls().contains("setDecodedSourcePaused(${DeckId.DECK_2}, false)"))
            // The loaded deck is engine-engaged, never through onTrackTap's play/pause toggle.
            assertTrue(fx.audioEnginePort.activeDecks().contains(DeckId.DECK_2))
        } finally {
            fx.controller.onStop(DeckId.DECK_2)
            fx.deck1.stop()
            fx.deck2.stop()
        }
    }

    @Test
    fun `Story 8_3 - the audition refuses a track anchoring an armed mix cycle and leaves the decks untouched`() {
        // A generous stalled-poll budget (the natural-cycle test's trick): the arm's boundary
        // await must genuinely HOLD for this test's duration — the candidate stays the armed
        // anchor the refusal keys on.
        val fx = newMixCycleController(transitionMaxStalledPolls = 10_000)
        val playing = insertTrack(fx.database, "file:///playing.wav")
        val candidate = insertTrack(fx.database, "file:///candidate.wav")
        saveAnalysisRow(fx, playing, bpm = 128f, key = "8A", grid = BeatGrid(0L, 24_000L), decodedTotalFrames = 5_000_000L)
        saveAnalysisRow(fx, candidate, bpm = 127f, key = "8A", grid = BeatGrid(0L, 24_000L), decodedTotalFrames = 5_000_000L)
        try {
            tapAndPlay(fx.controller, DeckId.DECK_1, playing, "Playing", source("playing"))
            waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).bpm != null }
            // Park the playing deck mid-track so the planned start boundary sits AHEAD of the
            // audible position — the arm's boundary await genuinely holds (the candidate stays
            // the armed anchor the refusal keys on).
            fx.audioEnginePort.setAudiblePosition(DeckId.DECK_1, 2_000_000L)
            fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)
            waitUntil(timeoutMs = 8_000) {
                fx.audioEnginePort.lastPublishedSnapshot?.envelopes?.isNotEmpty() == true &&
                    fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId == candidate
            }
            // The committed candidate anchors the armed cycle (the boundary await holds it
            // loaded-STOPPED — the commit path primes nothing; HELD belongs to the engaged
            // manual-load arm, not the mix-cycle commit).
            assertTrue(
                fx.controller.isTrackAnchoringMixCycle(candidate),
                "the committed candidate anchors the armed cycle",
            )
            assertFalse(fx.controller.isTrackAnchoringMixCycle(playing), "the playing track is not an armed anchor")
            assertEquals(
                DeckTransportState.STOPPED,
                fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState,
                "the armed candidate sits loaded-stopped behind the boundary await",
            )
            val outcome = kotlinx.coroutines.runBlocking {
                fx.controller.onAuditionTrack(
                    deckId = DeckId.DECK_2,
                    trackId = candidate,
                    title = "Candidate",
                    source = source("candidate"),
                    transientGrid = null,
                    startFrame = 90_000L,
                )
            }
            assertEquals(
                AuditionOutcome.Refused(AuditionOutcome.Refused.Reason.ARMED_IN_FLIGHT),
                outcome,
            )
            // Nothing was disturbed: the armed candidate stays loaded-stopped exactly as before.
            assertEquals(DeckTransportState.STOPPED, fx.controller.state.value.decks.getValue(DeckId.DECK_2).transportState)
            assertEquals(candidate, fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId)
            assertTrue(
                fx.audioEnginePort.recordedCalls().none { it.contains("seekResetDeckPosition") && it.contains(DeckId.DECK_2.toString()) },
                "no seek touched the armed deck",
            )
        } finally {
            fx.controller.onStop(DeckId.DECK_1)
            fx.deck1.stop()
            fx.deck2.stop()
        }
    }

    /**
     * Review 2026-11-11 (f): the held-open commit-walk guard. A mix-cycle commit walk whose
     * `Deck.load` is held OPEN (a DecodePort whose `openDecoder` blocks on a gate) keeps
     * [MixerController.isTrackAnchoringMixCycle] true for its candidate (the second disjunct —
     * [MixCycleEngine.inFlightCandidateTrackId]) and makes the audition refuse with
     * ARMED_IN_FLIGHT for ANY track while the walk is in flight (the strengthened guard): the
     * walk is loading the freed deck, and a concurrent audition load on that deck races it.
     */
    @Test
    fun `Story 8_3 - an audition refuses while ANY mix-cycle commit walk is in flight`() {
        val walkGate = java.util.concurrent.CountDownLatch(1)
        val firstOpen = java.util.concurrent.atomic.AtomicBoolean(true)
        val holdingPort = object : DecodePort {
            override fun canDecode(source: AudioSource): Boolean = true
            override fun openDecoder(source: AudioSource): TrackDecoder {
                // The playing deck's tap load passes through; every later open (the commit
                // walk's candidate load) holds the walk OPEN on the gate.
                if (firstOpen.compareAndSet(true, false)) return FakeTrackDecoder(5_000_000)
                walkGate.await()
                return FakeTrackDecoder(5_000_000)
            }
        }
        val fx = newMixCycleController(decodePort = holdingPort)
        val playing = insertTrack(fx.database, "file:///playing.wav")
        val candidate = insertTrack(fx.database, "file:///candidate.wav")
        // A third library track that is NOT the walk's candidate (eligible but non-harmonic —
        // ranked below every harmonic match): auditioning it is only refusable by the
        // strengthened any-walk-in-flight guard, never by the candidate-equality disjunct.
        val third = insertTrack(fx.database, "file:///third.wav")
        saveAnalysisRow(fx, playing, bpm = 128f, key = "8A", grid = BeatGrid(0L, 24_000L), decodedTotalFrames = 5_000_000L)
        saveAnalysisRow(fx, candidate, bpm = 127f, key = "8A", grid = BeatGrid(0L, 24_000L), decodedTotalFrames = 5_000_000L)
        saveAnalysisRow(fx, third, bpm = 128f, key = "1A", grid = BeatGrid(0L, 24_000L), decodedTotalFrames = 5_000_000L)
        try {
            tapAndPlay(fx.controller, DeckId.DECK_1, playing, "Playing", source("playing"))
            waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).bpm != null }
            fx.controller.requestMixCycle(activeFilter = LibraryFilter(), playingDeckId = DeckId.DECK_1, freedDeckId = DeckId.DECK_2)
            // The commit walk is in flight with the candidate loaded-never-yet (its openDecoder
            // is blocked on the gate) — the walk's candidate anchors the cycle.
            waitUntil(timeoutMs = 8_000) { fx.controller.isTrackAnchoringMixCycle(candidate) }
            assertTrue(
                fx.controller.isTrackAnchoringMixCycle(candidate),
                "the walk's in-flight candidate anchors the cycle while its load is held open",
            )
            val candidateOutcome = kotlinx.coroutines.runBlocking {
                fx.controller.onAuditionTrack(
                    deckId = DeckId.DECK_2,
                    trackId = candidate,
                    title = "Candidate",
                    source = source("candidate"),
                    transientGrid = null,
                    startFrame = 0L,
                )
            }
            assertEquals(
                AuditionOutcome.Refused(AuditionOutcome.Refused.Reason.ARMED_IN_FLIGHT),
                candidateOutcome,
            )
            // The strengthened guard: a DIFFERENT track is refused too — no audition load may
            // race the walk's own load of the freed deck.
            val thirdOutcome = kotlinx.coroutines.runBlocking {
                fx.controller.onAuditionTrack(
                    deckId = DeckId.DECK_2,
                    trackId = third,
                    title = "Third",
                    source = source("third"),
                    transientGrid = null,
                    startFrame = 0L,
                )
            }
            assertEquals(
                AuditionOutcome.Refused(AuditionOutcome.Refused.Reason.ARMED_IN_FLIGHT),
                thirdOutcome,
            )
            // Neither audition touched the freed deck: its still-OPEN commit walk holds it.
            assertNull(fx.controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId)
        } finally {
            walkGate.countDown()
            fx.controller.onStop(DeckId.DECK_1)
            fx.deck1.stop()
            fx.deck2.stop()
        }
    }

    @Test
    fun `Story 8_3 - the audition transient never reaches the analysis row and uncalibrated rows stay byte-identical`() {
        val fx = newScheduleController()
        val committed = BeatGrid.fromBpm(128f, 48_000)
        val transient = BeatGrid(90_000L, committed.intervalFrames)
        fx.analysisRepository.saveAnalysis(
            1L,
            AnalysisResult(
                analysisVersion = AnalysisResult.CURRENT_VERSION,
                bpm = 128f,
                musicalKey = "8A",
                beatGrid = committed,
                decodedTotalFrames = 4_800_000L,
                waveformOverview = listOf(0.25f, 0.5f),
                structureFingerprint = StructureSignals.FINGERPRINT,
                beatGridDoc = BeatGridDoc.encode(BeatGridDoc(committed.startFrame, committed.intervalFrames, 1f, BeatGridDoc.GridSource.BPM_FALLBACK)),
            ),
        )
        try {
            val outcome = kotlinx.coroutines.runBlocking {
                fx.controller.onAuditionTrack(
                    deckId = DeckId.DECK_1,
                    trackId = 1L,
                    title = "T",
                    source = source("a"),
                    transientGrid = transient,
                    startFrame = 90_000L,
                )
            }
            assertEquals(AuditionOutcome.Started, outcome)
            waitUntil(timeoutMs = 8_000) {
                fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING
            }
            assertEquals(
                transient,
                fx.controller.state.value.decks.getValue(DeckId.DECK_1).beatGrid,
                "the deck shows the in-editor grid",
            )
            // The sidecar is untouched: no owner document was written and the committed grid
            // column is exactly what it was (the transient is one deck generation, AD-29).
            val row = fx.analysisRepository.loadAnalysis(1L)!!
            assertNull(row.ownerGridCalibrationDoc)
            assertNull(row.ownerCueDoc)
            assertEquals(committed, row.beatGrid)
        } finally {
            fx.deck.stop()
        }
    }

    @Test
    fun `Story 8_3 - auditioning the deck's own track restarts it at the cursor, never a play-pause toggle`() {
        val fx = newScheduleController()
        val committed = BeatGrid.fromBpm(128f, 48_000)
        fx.analysisRepository.saveAnalysis(
            1L,
            AnalysisResult(
                analysisVersion = AnalysisResult.CURRENT_VERSION,
                bpm = 128f,
                musicalKey = "8A",
                beatGrid = committed,
                decodedTotalFrames = 4_800_000L,
                waveformOverview = listOf(0.25f, 0.5f),
                structureFingerprint = StructureSignals.FINGERPRINT,
                beatGridDoc = BeatGridDoc.encode(BeatGridDoc(committed.startFrame, committed.intervalFrames, 1f, BeatGridDoc.GridSource.BPM_FALLBACK)),
            ),
        )
        try {
            fx.controller.onTrackTap(DeckId.DECK_1, 1L, "T", source("a"))
            waitUntil { fx.controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId == 1L }
            // The deck holds the track, STOPPED. A play/pause toggle (onTrackTap's first branch)
            // would start it from frame 0 with no seek; the audition is a fresh load + seek.
            assertEquals(DeckTransportState.STOPPED, fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState)
            fx.audioEnginePort.resetRecording()

            val outcome = kotlinx.coroutines.runBlocking {
                fx.controller.onAuditionTrack(
                    deckId = DeckId.DECK_1,
                    trackId = 1L,
                    title = "T",
                    source = source("a"),
                    transientGrid = null,
                    startFrame = 180_000L,
                )
            }
            assertEquals(AuditionOutcome.Started, outcome)
            waitUntil(timeoutMs = 8_000) {
                fx.controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING
            }
            assertTrue(
                fx.audioEnginePort.recordedCalls().contains("seekResetDeckPosition(${DeckId.DECK_1}, 180000)"),
                "the restart seeks to the cursor",
            )
        } finally {
            fx.deck.stop()
        }
    }

    @Test
    fun `Story 8_3 - the audition refuses an undecodable source without touching the deck`() {
        val fx = newMixCycleController(decodePort = FakeDecodePort(decodable = false))
        try {
            val outcome = kotlinx.coroutines.runBlocking {
                fx.controller.onAuditionTrack(
                    deckId = DeckId.DECK_1,
                    trackId = 1L,
                    title = "T",
                    source = source("a"),
                    transientGrid = null,
                    startFrame = 0L,
                )
            }
            assertEquals(
                AuditionOutcome.Refused(AuditionOutcome.Refused.Reason.UNDECODABLE),
                outcome,
            )
            assertNull(fx.controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId)
            assertTrue(fx.audioEnginePort.recordedCalls().none { it.contains("useDecodedTrackSource") })
        } finally {
            fx.deck1.stop()
            fx.deck2.stop()
        }
    }

    @Test
    fun `Story 8_3 - an audition load that never lands surfaces LOAD_FAILED`() {
        val failingPort = object : DecodePort {
            override fun canDecode(source: AudioSource): Boolean = true
            override fun openDecoder(source: AudioSource): TrackDecoder = throw IllegalStateException("open failed")
        }
        val fx = newMixCycleController(decodePort = failingPort)
        try {
            val outcome = kotlinx.coroutines.runBlocking {
                fx.controller.onAuditionTrack(
                    deckId = DeckId.DECK_1,
                    trackId = 1L,
                    title = "T",
                    source = source("a"),
                    transientGrid = null,
                    startFrame = 0L,
                )
            }
            assertEquals(
                AuditionOutcome.Refused(AuditionOutcome.Refused.Reason.LOAD_FAILED),
                outcome,
                "a load whose decoder never opens refuses with a reason, never hangs",
            )
            assertNull(fx.controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId)
        } finally {
            fx.deck1.stop()
            fx.deck2.stop()
        }
    }
}
