package com.ocbpautomixer.audio.diagnostics

import com.ocbpautomixer.core.analysis.*
import com.ocbpautomixer.core.audio.*
import com.ocbpautomixer.core.core.*
import com.ocbpautomixer.core.core.schedule.*
import com.ocbpautomixer.core.metadata.*
import com.ocbpautomixer.core.metadata.db.AppDatabase
import com.ocbpautomixer.core.mixplan.*
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicIntegerArray
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** Story 7.3: measured-grid promotion + library warm-up policy, run against real core/SQL on JVM
 * and ART. Ports are bounded fakes; this suite makes no claim about physical audio timing. */
object StructurePromotionPolicyCases {
    private const val SESSION = "structure-promotion-policy"
    private const val TOTAL_FRAMES = 48_000L * 180
    private const val INTERVAL = 24_000L

    /** Review D2: a full quantised capture supports the precision promise, unlike the old 80-beat toy. */
    val offGridSignals = StructureSignals(48_000, 100,
        List(18_000) { if (it % 50 == 0) { if (it < 7_200) 1f else 0.1f } else 0f },
        (0 until 300).map { 48_000L + it * INTERVAL }, listOf(48_000L))

    /** AC-1/2/6/8: inactive tracks promote nearest-to-play first; the loaded track never does. */
    fun warmUpPromotesInRankOrderAndNeverTheLoadedTrack(database: AppDatabase) {
        Fixture(database).use { fx ->
            val playing = fx.track("a-playing", fallback(120f, "8A"))
            val far = fx.track("b-far", fallback(90f, "3B"))
            val near = fx.track("c-near", fallback(120f, "8A"))
            val parked = fx.track("d-parked", fallback(120f, "8A"))
            val controller = fx.controller()
            // A loaded-but-stopped deck (stop-as-pause) keeps its track identity: never promoted.
            controller.onTrackTap(DeckId.DECK_2, parked, "Parked", source("d-parked"))
            await("deck 2 loaded") { controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId == parked }
            controller.onTrackTap(DeckId.DECK_1, playing, "Playing", source("a-playing"))
            await("deck 1 loaded") { controller.state.value.decks.getValue(DeckId.DECK_1).nowPlayingTrackId == playing }
            controller.onPlayPause(DeckId.DECK_1)
            await("deck 1 playing") { controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING }
            val rankingBefore = fx.engine.rankForWarmUp(SESSION, LibraryFilter(), playing, 120f, 120f)
            controller.start()
            await("both inactive tracks completed", 20_000L) { completed(fx, near) && completed(fx, far) }
            check(fx.engine.rankForWarmUp(SESSION, LibraryFilter(), playing, 120f, 120f) == rankingBefore) {
                "promotion changed the picker's ranking (AC-8)"
            }

            val promoted = fx.analysis.loadAnalysis(near)!!
            check(promoted.beatGrid == BeatGrid(48_000L, INTERVAL)) { "near track not promoted to the true Downbeat: ${promoted.beatGrid}" }
            check(BeatGridDoc.decode(promoted.beatGridDoc)?.source == BeatGridDoc.GridSource.MEASURED)
            check(PhraseMapDoc.decode(promoted.phraseMapDoc, promoted.beatGrid) != null) { "phrase map not on the promoted grid" }
            val order = fx.ports.captureOrder.filter { !it.contains("a-playing") }
            check(order.indexOfFirst { it.contains("c-near") } < order.indexOfFirst { it.contains("b-far") }) {
                "warm-up must follow the picker ranking (near before far): $order"
            }
            val loaded = fx.analysis.loadAnalysis(playing)!!
            check(loaded.beatGrid == BeatGrid(0L, INTERVAL)) { "the loaded track's grid changed under its deck" }
            check(BeatGridDoc.decode(loaded.beatGridDoc)?.source != BeatGridDoc.GridSource.MEASURED)
            check(controller.state.value.decks.getValue(DeckId.DECK_1).beatGrid == loaded.beatGrid)
            val stopped = fx.analysis.loadAnalysis(parked)!!
            check(controller.state.value.decks.getValue(DeckId.DECK_2).transportState != DeckTransportState.PLAYING)
            check(stopped.beatGrid == BeatGrid(0L, INTERVAL)) { "a stopped-but-loaded deck's track was promoted" }
            check(BeatGridDoc.decode(stopped.beatGridDoc)?.source != BeatGridDoc.GridSource.MEASURED)
            fx.ports.assertNoRequiredWork()
        }
    }

    /** AC-3: a track that becomes active while its capture is in flight discards the result —
     * both when activation lands mid-capture (cancellation) and at the last instant before publish
     * (the atomic activation guard is then the only protection). */
    fun activationDuringCaptureDiscards(database: AppDatabase) {
        Fixture(database).use { fx ->
            val target = fx.track("x-target", fallback(120f, "8A"))
            val controller = fx.controller()
            fx.ports.onFinish.set { controller.onTrackTap(DeckId.DECK_2, target, "Target", source("x-target")) }
            controller.start()
            await("deck 2 loaded", 20_000L) { controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId == target }
            await("deck 2 grid resolved") { controller.state.value.decks.getValue(DeckId.DECK_2).beatGrid != null }
            Thread.sleep(300L)
            val row = fx.analysis.loadAnalysis(target)!!
            check(row.beatGrid == BeatGrid(0L, INTERVAL)) { "a track activated before publish was promoted: ${row.beatGrid}" }
            check(BeatGridDoc.decode(row.beatGridDoc)?.source != BeatGridDoc.GridSource.MEASURED)
            check(controller.state.value.decks.getValue(DeckId.DECK_2).beatGrid == BeatGrid(0L, INTERVAL))
            fx.ports.assertNoRequiredWork()
        }
    }

    /** AC-3: activation landing while the capture is held mid-stream (cooperative cancellation). */
    fun activationMidCaptureDiscards(database: AppDatabase) {
        Fixture(database).use { fx ->
            val target = fx.track("y-target", fallback(120f, "8A"))
            fx.ports.captureGate = CountDownLatch(1)
            val controller = fx.controller()
            controller.start()
            check(fx.ports.captureStarted.await(10, TimeUnit.SECONDS)) { "warm-up capture did not start" }
            controller.onTrackTap(DeckId.DECK_2, target, "Target", source("y-target"))
            await("deck 2 loaded") { controller.state.value.decks.getValue(DeckId.DECK_2).nowPlayingTrackId == target }
            await("deck 2 grid resolved") { controller.state.value.decks.getValue(DeckId.DECK_2).beatGrid != null }
            val heldGrid = controller.state.value.decks.getValue(DeckId.DECK_2).beatGrid
            fx.ports.captureGate!!.countDown()
            await("in-flight capture finished", 20_000L) { fx.ports.captureFinishes.get() >= 1 }
            Thread.sleep(300L)
            val row = fx.analysis.loadAnalysis(target)!!
            check(row.beatGrid == BeatGrid(0L, INTERVAL)) { "a now-active track was promoted: ${row.beatGrid}" }
            check(BeatGridDoc.decode(row.beatGridDoc)?.source != BeatGridDoc.GridSource.MEASURED)
            check(heldGrid == BeatGrid(0L, INTERVAL))
            check(controller.state.value.decks.getValue(DeckId.DECK_2).beatGrid == heldGrid)
            fx.ports.assertNoRequiredWork()
        }
    }

    /** AC-6: warm-up never starts a capture while required analysis is pending or running. */
    fun warmUpYieldsToRequiredAnalysis(database: AppDatabase) {
        Fixture(database).use { fx ->
            val pending = fx.track("p-pending", fallback(120f, "8A"))
            val required = fx.track("r-required", AnalysisResult(AnalysisResult.CURRENT_VERSION, null, null, null))
            fx.ports.detectGate = CountDownLatch(1)
            val controller = fx.controller()
            controller.onTrackTap(DeckId.DECK_1, required, "Required", source("r-required"))
            check(fx.ports.detectStarted.await(10, TimeUnit.SECONDS)) { "required detection did not start" }
            controller.start()
            Thread.sleep(500L)
            check(fx.ports.captureOrder.none { it.contains("p-pending") }) { "warm-up captured while required analysis was in flight" }
            check(fx.analysis.loadAnalysis(pending)!!.beatGrid == BeatGrid(0L, INTERVAL))
            fx.ports.detectGate!!.countDown()
            await("required analysis landed") { fx.analysis.loadAnalysis(required)?.waveformOverview != null }
            await("warm-up resumed after required analysis", 20_000L) { completed(fx, pending) }
        }
    }

    /** AC-7: completed outcomes are never re-queued and failures are capped; the queue drains. */
    fun warmUpConverges(database: AppDatabase) {
        Fixture(database).use { fx ->
            val good = fx.track("g-good", fallback(120f, "8A"))
            val empty = fx.track("e-empty", fallback(120f, "8A"))
            fx.ports.signalsByName["e-empty"] = StructureSignals.EMPTY
            val controller = fx.controller()
            controller.start()
            // Review D2 tripled this synthetic track to provide enough quantised precision
            // evidence. Scale only the harness's paced-decode allowance, not the retry cap or
            // any production deadline; a full capture still yields between every chunk.
            await("good promoted", 60_000L) { completed(fx, good) }
            await("empty attempted to the cap", 60_000L) { fx.ports.captureOrder.count { it.contains("e-empty") } >= 2 }
            Thread.sleep(500L)
            val settled = fx.ports.captureOrder.size
            Thread.sleep(500L)
            check(fx.ports.captureOrder.size == settled) { "warm-up kept capturing after draining: ${fx.ports.captureOrder}" }
            check(fx.ports.captureOrder.count { it.contains("g-good") } == 1) { "a completed track was re-queued" }
            check(fx.ports.captureOrder.count { it.contains("e-empty") } == 2) { "failure attempts not capped at 2" }
            check(fx.analysis.loadAnalysis(empty) == fallback(120f, "8A")) { "an EMPTY capture must write nothing" }
            fx.ports.assertNoRequiredWork()
        }
    }

    /** AC-6/8: the auto-DJ commits and arms with warm-up running; every deck's grid matches the
     * stored row (a grid never changes underneath a deck) and the picker still commits. */
    fun setKeepsCyclingWithWarmUp(database: AppDatabase) {
        Fixture(database).use { fx ->
            val first = fx.track("a-first", fallback(120f, "8A"))
            val second = fx.track("b-second", fallback(120f, "8A"))
            val spare = fx.track("c-spare", fallback(120f, "8A"))
            fx.noRepeat.markPlayed(first, 0L, SESSION)
            val controller = fx.controller()
            controller.start()
            controller.onAutoDjEngagedChanged(true)
            controller.onTrackTap(DeckId.DECK_1, first, "First", source("a-first"))
            var analyzingSeen = false
            await("first armed transition", 20_000L) {
                if (controller.state.value.decks.values.any { it.statusMessage == Command.ANALYZING_MESSAGE }) analyzingSeen = true
                controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING &&
                    fx.plans.getLatestPlan(SESSION)?.structureSchedule != null && fx.audio.snapshot.get().envelopes.size == 2
            }
            await("warm-up promoted the spare track", 20_000L) {
                if (controller.state.value.decks.values.any { it.statusMessage == Command.ANALYZING_MESSAGE }) analyzingSeen = true
                completed(fx, spare) || fx.plans.getLatestPlan(SESSION)?.chosenTrackId == spare
            }
            check(!analyzingSeen) { "warm-up must never surface a required-analysis loading state" }
            val plan = fx.plans.getLatestPlan(SESSION)!!
            check(plan.chosenTrackId == second || plan.chosenTrackId == spare) { "picker did not commit an eligible track" }
            check(!plan.exhausted && !plan.analysisPending)
            Thread.sleep(500L)
            for (deck in DeckId.entries) {
                val state = controller.state.value.decks.getValue(deck)
                val id = state.nowPlayingTrackId ?: continue
                check(state.beatGrid == fx.analysis.loadAnalysis(id)!!.beatGrid) { "deck $deck grid diverged from its stored row" }
            }
            check(controller.state.value.autoDjEngaged)
            fx.ports.assertNoRequiredWork()
        }
    }

    private fun completed(fx: Fixture, id: Long): Boolean {
        val row = fx.analysis.loadAnalysis(id) ?: return false
        val doc = BeatGridDoc.decode(row.beatGridDoc) ?: return false
        return doc.source == BeatGridDoc.GridSource.MEASURED ||
            (doc.source == BeatGridDoc.GridSource.LOW_CONFIDENCE && row.structureFingerprint == StructureSignals.FINGERPRINT)
    }

    private fun fallback(bpm: Float, key: String) = AnalysisResult(
        AnalysisResult.CURRENT_VERSION, bpm, key, BeatGrid(0L, INTERVAL),
        rawBpm = bpm, waveformOverview = listOf(0.25f, 0.75f), decodedTotalFrames = TOTAL_FRAMES,
        beatGridDoc = BeatGridDoc.encode(BeatGridDoc(0L, INTERVAL, 0f, BeatGridDoc.GridSource.BPM_FALLBACK)),
    )

    private fun source(name: String) = AudioSource.FilePath("file:///$name.wav", "/$name.wav")

    private fun await(label: String, timeoutMs: Long = 5_000L, condition: () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Timed out waiting for $label" }
            Thread.sleep(5L)
        }
    }

    private class Ports : DecodePort, DetectionPort, TagExtractor, TagWriter {
        val detectorCalls = AtomicInteger()
        val tagCalls = AtomicInteger()
        val captureOpens = AtomicInteger()
        val captureFinishes = AtomicInteger()
        val captureStarted = CountDownLatch(1)
        val captureOrder: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val signalsByName = java.util.concurrent.ConcurrentHashMap<String, StructureSignals>()
        @Volatile var captureGate: CountDownLatch? = null
        /** Runs once inside the first capture's finish(): after the last cancellation checkpoint. */
        val onFinish = AtomicReference<(() -> Unit)?>(null)
        val detectStarted = CountDownLatch(1)
        @Volatile var detectGate: CountDownLatch? = null
        private val pendingCapture = ThreadLocal<CaptureRecord?>()

        private inner class CaptureRecord : StructureCapture {
            @Volatile var uri: String = ""
            override fun accept(chunk: FloatArray, frames: Int) {
                captureGate?.let { check(it.await(20, TimeUnit.SECONDS)) { "promotion test capture was not released" } }
            }
            override fun finish(): StructureSignals {
                captureFinishes.incrementAndGet()
                onFinish.getAndSet(null)?.invoke()
                val name = signalsByName.keys.firstOrNull { uri.contains(it) }
                return name?.let { signalsByName.getValue(it) } ?: offGridSignals
            }
        }

        override fun canDecode(source: AudioSource) = true
        override fun openDecoder(source: AudioSource): TrackDecoder {
            pendingCapture.get()?.let {
                it.uri = source.uri
                captureOrder += source.uri
                pendingCapture.set(null)
            }
            return object : TrackDecoder {
                private var position = 0L
                override fun decodeNextChunk(out: FloatArray): Int {
                    val count = minOf((out.size / 2).toLong(), TOTAL_FRAMES - position).toInt()
                    position += count
                    return count
                }
                override fun totalFrames() = TOTAL_FRAMES
                override fun seekTo(outputFrame: Long) { position = outputFrame.coerceIn(0L, TOTAL_FRAMES) }
                override fun close() = Unit
            }
        }
        override fun detectBpm(samples: FloatArray, sampleRate: Int, minBpm: Double, maxBpm: Double): Float {
            val gate = detectGate
            if (gate != null) {
                detectStarted.countDown()
                check(gate.await(20, TimeUnit.SECONDS)) { "required-detection test gate was not released" }
                return 120f
            }
            detectorCalls.incrementAndGet()
            error("Promotion must not invoke required BPM detection")
        }
        override fun detectKey(samples: FloatArray, sampleRate: Int): String? {
            if (detectGate != null) return "8A"
            detectorCalls.incrementAndGet()
            error("Promotion must not invoke required key detection")
        }
        override fun computeBeatGrid(bpm: Float, sampleRate: Int, startFrame: Long) = BeatGrid.fromBpm(bpm, sampleRate, startFrame)
        override fun computeWaveformOverview(samples: FloatArray, sampleRate: Int) = floatArrayOf(0.5f)
        override fun openStructureCapture(sampleRate: Int): StructureCapture? {
            captureOpens.incrementAndGet()
            captureStarted.countDown()
            return CaptureRecord().also { pendingCapture.set(it) }
        }
        override fun extract(source: AudioSource): TagReadResult {
            tagCalls.incrementAndGet()
            return TagReadResult.Ok(null)
        }
        override fun writeAnalysisTags(source: AudioSource, bpm: Float, musicalKey: String?): Boolean {
            tagCalls.incrementAndGet()
            return true
        }
        override fun clearBpmTag(source: AudioSource): Boolean {
            tagCalls.incrementAndGet()
            return true
        }
        fun assertNoRequiredWork() {
            check(detectorCalls.get() == 0) { "required detection ran during promotion" }
            check(tagCalls.get() == 0) { "promotion touched tags" }
        }
    }

    private class FramePort : AudioEnginePort {
        val master = AtomicLong()
        val audible = AtomicLongArray(2)
        val paused = AtomicIntegerArray(2)
        val snapshot = AtomicReference(RenderSnapshot())
        private val buffered = AtomicIntegerArray(2)
        override fun start() = Unit
        override fun stop() = Unit
        override fun publish(snapshot: RenderSnapshot) { this.snapshot.set(snapshot) }
        override fun currentFrame(): Long = master.get()
        override fun underrunCount() = 0L
        override fun audiblePositionFrames(deckId: DeckId) = audible.get(deckId.ordinal)
        override fun completedScheduleTargets(deckId: DeckId) = 0
        override fun pushDecodedFrames(deckId: DeckId, frames: FloatArray, count: Int): Int {
            val index = deckId.ordinal
            while (true) {
                val before = buffered.get(index)
                val accepted = minOf(count, 48_000 * 3 - before).coerceAtLeast(0)
                if (buffered.compareAndSet(index, before, before + accepted)) return accepted
            }
        }
        override fun useDecodedTrackSource(deckId: DeckId) = Unit
        override fun clearDecodedTrackSource(deckId: DeckId) {
            buffered.set(deckId.ordinal, 0)
            audible.set(deckId.ordinal, 0L)
        }
        override fun setDecodedSourcePaused(deckId: DeckId, paused: Boolean) { this.paused.set(deckId.ordinal, if (paused) 1 else 0) }
        override fun seekResetDeckPosition(deckId: DeckId, audibleTargetFrame: Long) {
            buffered.set(deckId.ordinal, 0)
            audible.set(deckId.ordinal, audibleTargetFrame)
        }
    }

    private class Fixture(val database: AppDatabase) : AutoCloseable {
        val ports = Ports()
        val audio = FramePort()
        val analysis = AnalysisRepository(database)
        val library = LibraryRepository(database, ports) { null }
        val plans = MixPlanRepository(database)
        val noRepeat = NoRepeatPoolRepository(database)
        val decks = DeckId.entries.associateWith { id -> Deck(ports) { samples, count -> audio.pushDecodedFrames(id, samples, count) } }
        val resolver = TrackAnalysisResolver(ports, Analyzer(ports), analysis, ports, ports, chunkPacingMs = 0L)
        val picker = HarmonicBpmPicker(library, analysis, noRepeat, plans, ports::canDecode)
        val engine = MixCycleEngine(picker, decks, audio, analysis, PoolStateRepository(database), noRepeat, plans,
            resolver, library, pollIntervalMs = 5L)
        private var controller: MixerController? = null

        fun track(name: String, row: AnalysisResult): Long {
            val source = source(name)
            database.tracksQueries.insertOrIgnore(source.uri, "$name.wav", name)
            val id = database.tracksQueries.trackIdByUri(source.uri).executeAsOne()
            database.tagsQueries.insertOrReplaceMerging(id, "DnB", "Artist", "Album", "2026")
            analysis.saveAnalysis(id, row)
            return id
        }
        fun controller(): MixerController = controller ?: MixerController(decks, audio, resolver, analysis, library,
            mixCycleEngine = engine, sessionId = SESSION, transitionPatternSelector = { ClassicCrossfadePattern },
            transitionPollIntervalMs = 5L, transitionMaxStalledPolls = 10_000,
            libraryWarmUpEnabled = true, warmUpPacingMs = 5L).also { controller = it }

        override fun close() {
            ports.captureGate?.countDown()
            ports.detectGate?.countDown()
            try {
                for (owner in listOfNotNull(controller, engine)) {
                    // Existing diagnostic ownership seam: join all children before the caller closes SQL.
                    val field = owner.javaClass.getDeclaredField("scope").apply { isAccessible = true }
                    val job = (field.get(owner) as CoroutineScope).coroutineContext[Job]!!
                    runBlocking { withTimeout(10_000L) { job.cancelAndJoin() } }
                }
            } finally {
                decks.values.forEach { it.stop() }
                audio.stop()
            }
        }
    }
}
