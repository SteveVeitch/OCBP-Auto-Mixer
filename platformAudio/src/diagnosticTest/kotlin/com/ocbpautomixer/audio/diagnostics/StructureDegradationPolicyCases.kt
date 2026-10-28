package com.ocbpautomixer.audio.diagnostics

import com.ocbpautomixer.core.analysis.*
import com.ocbpautomixer.core.audio.*
import com.ocbpautomixer.core.core.*
import com.ocbpautomixer.core.core.schedule.*
import com.ocbpautomixer.core.metadata.*
import com.ocbpautomixer.core.metadata.db.AppDatabase
import com.ocbpautomixer.core.mixplan.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicIntegerArray
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** Story 7.2: identical public-policy scenarios run against real core/SQL on JVM and ART.
 * Ports are bounded fakes; this suite makes no claim about physical audio/DAC timing. */
object StructureDegradationPolicyCases {
    private const val SESSION = "structure-degradation-policy"
    private const val TOTAL_FRAMES = 48_000L * 180

    enum class OptionalState { ABSENT, VALID, WEAK, CORRUPT, STALE, PHRASE_ONLY, OUTRO_ONLY }
    data class RankingEvidence(val raw: RankedPool, val effective: RankedPool, val strict: MixPlan,
        val committed: MixPlan, val pool: PoolState)

    fun rankedPoolAndCommit(database: AppDatabase, optional: OptionalState): RankingEvidence = runBlocking {
        Fixture(database).use { fx ->
            val now = HarmonicBpmPicker.NO_REPEAT_TTL_FRAMES + 10_000L
            val reference = fx.track("z-reference", withOptional(complete(), optional))
            // Deliberate counterexample: the better candidate lacks structure while the worse/tied
            // alternatives can carry fully confident structure. Music still determines the winner.
            val best = fx.track("a-best", if (optional == OptionalState.VALID) complete() else withOptional(complete(), optional))
            val tie = fx.track("b-tie", withOptional(complete(128f, "9A"), optional))
            val expired = fx.track("c-expired", withOptional(complete(127f), optional))
            val widened = fx.track("d-widened", withOptional(complete(145f, "9A"), optional))
            val bpmOnly = fx.track("e-bpm-only", withOptional(complete(130f, "3B"), optional))
            val leastBad = fx.track("f-least-bad", withOptional(complete(170f, "3B"), optional))
            val tagged = fx.track("g-tagged", withOptional(complete(127f).copy(waveformOverview = null), optional))
            val pending = fx.track("h-pending", withOptional(complete().copy(bpm = null, rawBpm = null), optional))
            val excluded = fx.track("i-no-repeat", withOptional(complete(), optional))
            fx.track("j-undecodable", withOptional(complete(), optional))
            fx.track("k-filtered", withOptional(complete(), optional), genre = "Other")
            fx.noRepeat.markPlayed(expired, 0L, SESSION)
            fx.noRepeat.markPlayed(excluded, now, SESSION)
            val filter = LibraryFilter(genre = "DnB")
            val raw = fx.picker.rankCandidates(SESSION, now, filter, reference, 128f)
            check(raw.ordered.map { it.track.id } == listOf(best, tie, expired, widened, bpmOnly, leastBad, tagged, pending))
            check(raw.ordered.map { it.stage } == listOf(0, 0, 0, 1, 2, 3, 4, 4))
            check(raw.totalPoolSize == 8 && raw.analysisPendingCount == 2)
            check(raw.excludedIds == listOf(excluded) && !fx.noRepeat.isExcluded(expired, SESSION))
            val effective = fx.picker.rankCandidates(SESSION, now, filter, reference, 128f, 140.8f)
            check(effective.ordered.first().track.id == widened)
            val strict = fx.picker.pickNext(SESSION, now, filter, reference, 128f)!!
            check(strict.chosenTrackId == best && strict.chosenBpm == 128f && strict.chosenKey == "8A")
            check(strict.candidatePool == raw.candidateRecords && !strict.analysisPending)
            check(fx.plans.getLatestPlan(SESSION) == strict)

            fx.audio.master.set(now + 96L)
            val events = mutableListOf<MixCycleEvent>()
            val outcome = fx.engine.runCycle(SESSION, filter, DeckId.DECK_1, DeckId.DECK_2,
                reference, 128f, autoplay = false, onEvent = events::add)
            check(outcome is MixCycleOutcome.Committed && outcome.plan.chosenTrackId == best)
            check(events.isEmpty()) { "optional $optional data introduced required-analysis loading" }
            check(outcome.plan.candidatePool == raw.candidateRecords && !outcome.plan.exhausted)
            check(outcome.plan.chosenBpm == 128f && outcome.plan.chosenKey == "8A")
            check(fx.noRepeat.isExcluded(best, SESSION) && fx.noRepeat.isExcluded(reference, SESSION))
            check(fx.audio.paused.get(1) == 1)
            val pool = PoolStateRepository(database).get(SESSION)!!
            check(pool.totalPoolSize == 8L && pool.analysisPendingCount == 2L && !pool.exhausted)
            fx.ports.assertNoRequiredWork()
            // Only pickNext's random identifier is non-semantic. All scores, ordering, exclusions,
            // filter, pending flags, chosen fields and commit/pool observations remain comparable.
            RankingEvidence(raw, effective, strict.copy(planId = "strict-id"), outcome.plan, pool)
        }
    }

    fun exactFallbackAndPartialSignalControls() {
        val patterns: List<TransitionPattern> = listOf(ClassicCrossfadePattern, EasedCrossfadePattern, BassSwapPattern)
        val grid = BeatGrid(7_200L, 22_500L)
        val row = complete().copy(beatGrid = grid)
        for (bars in listOf(16, 32, 64)) for (tempo in listOf(1f, 1.05f)) for (pattern in patterns) {
            val baseline = TransitionPlanner.planTransition(grid, tempo, 100_000L, 50_000_000L, bars, pattern)!!
            for (optional in listOf(OptionalState.ABSENT, OptionalState.WEAK, OptionalState.CORRUPT, OptionalState.STALE)) {
                val data = withOptional(row, optional)
                val decision = StructureAwareTransitionPlanner.decide(grid, tempo, 100_000L, 50_000_000L, bars, pattern,
                    StructureAwareTransitionPlanner.StructureSignals(
                        PhraseMapDoc.decode(data.phraseMapDoc, grid), OutroAnatomyDoc.decode(data.outroAnatomyDoc)))!!
                check(decision.plan == baseline) { "$optional altered MVP plan for $bars/${pattern.id}/$tempo" }
                check(decision.record.mode == "mvp" && !decision.record.usedPhraseMap && !decision.record.usedOutro)
                check(decision.record.patternId == pattern.id && decision.record.requestedPatternId == pattern.id)
            }
            val wrongGrid = trustedPhrase(grid).copy(gridStartFrame = grid.startFrame + grid.intervalFrames * 2,
                boundaries = trustedPhrase(grid).boundaries.map { it.copy(startFrame = it.startFrame + grid.intervalFrames * 2) })
            val incompatible = PhraseMapDoc.decode(PhraseMapDoc.encode(wrongGrid), grid)
            check(incompatible == null)
            check(StructureAwareTransitionPlanner.planTransition(grid, tempo, 100_000L, 50_000_000L, bars, pattern,
                StructureAwareTransitionPlanner.StructureSignals(incompatible, null)) == baseline)

            for (partial in listOf(OptionalState.PHRASE_ONLY, OptionalState.OUTRO_ONLY)) {
                val data = withOptional(row, partial)
                val decision = StructureAwareTransitionPlanner.decide(grid, tempo, 100_000L, 50_000_000L, bars, pattern,
                    StructureAwareTransitionPlanner.StructureSignals(
                        PhraseMapDoc.decode(data.phraseMapDoc, grid), OutroAnatomyDoc.decode(data.outroAnatomyDoc)))!!
                check(decision.plan != baseline) { "trusted $partial was discarded" }
                check(decision.record.usedPhraseMap == (partial == OptionalState.PHRASE_ONLY))
                check(decision.record.usedOutro == (partial == OptionalState.OUTRO_ONLY))
                if (partial == OptionalState.OUTRO_ONLY) {
                    check(decision.record.endAudibleFrame <= decision.record.mixOutAudibleFrame!!)
                }
            }
        }
        val golden = StructureAwareTransitionPlanner.planTransition(BeatGrid(0L, 22_500L), 1f, 0L,
            TOTAL_FRAMES, 16, ClassicCrossfadePattern, StructureAwareTransitionPlanner.StructureSignals(null, null))!!
        check(golden.startBoundaryFrame == 7_200_000L && golden.phases.single().outgoing.endFrame == 8_640_000L)
    }

    fun requiredAnalysisStillGatesCommit(database: AppDatabase, stale: Boolean) = runBlocking {
        Fixture(database, stalledPolls = Int.MAX_VALUE).use { fx ->
            val reference = fx.track("reference", complete())
            val row = withOptional(complete(), OptionalState.VALID).let {
                if (stale) it.copy(analysisVersion = AnalysisResult.CURRENT_VERSION - 1) else it.copy(waveformOverview = null)
            }
            val candidate = fx.track("candidate", row)
            fx.ports.requiredGate = CountDownLatch(1)
            val events = java.util.concurrent.CopyOnWriteArrayList<MixCycleEvent>()
            val cycle = async(Dispatchers.Default) {
                fx.engine.runCycle(SESSION, LibraryFilter(), DeckId.DECK_1, DeckId.DECK_2, reference, 128f,
                    autoplay = false, onEvent = events::add)
            }
            try {
                check(fx.ports.requiredStarted.await(5, TimeUnit.SECONDS)) { "required detection did not start" }
                check(events.size == 1 && events.single() is MixCycleEvent.Loading)
                check(!cycle.isCompleted && fx.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.STOPPED)
                check(!fx.noRepeat.isExcluded(candidate, SESSION))
                fx.ports.requiredGate!!.countDown()
                val outcome = withTimeout(5_000L) { cycle.await() }
                check(outcome is MixCycleOutcome.Committed && outcome.plan.chosenTrackId == candidate)
                check(outcome.plan.chosenBpm == 126.5f && outcome.plan.chosenKey == "9A")
                check(fx.analysis.loadAnalysis(candidate)!!.isAnalysisComplete)
                check(fx.ports.detectorCalls.get() == 2)
            } finally {
                fx.ports.requiredGate!!.countDown()
                cycle.cancelAndJoin()
            }
        }
    }

    fun bpmLessWithConfidentStructureCannotCommit(database: AppDatabase) = runBlocking {
        Fixture(database).use { fx ->
            val reference = fx.track("reference", complete())
            val candidate = fx.track("candidate", withOptional(complete().copy(bpm = null, rawBpm = null), OptionalState.VALID))
            val events = mutableListOf<MixCycleEvent>()
            val outcome = fx.engine.runCycle(SESSION, LibraryFilter(), DeckId.DECK_1, DeckId.DECK_2,
                reference, 128f, onEvent = events::add)
            check(outcome == MixCycleOutcome.Exhausted && events.single() is MixCycleEvent.Loading)
            check(!fx.noRepeat.isExcluded(candidate, SESSION))
            check(fx.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.STOPPED)
            fx.ports.assertNoRequiredWork() // cached, definitive "no BPM" keeps the existing early exit
        }
    }

    fun requiredWaitRemainsBounded(database: AppDatabase, frozenClock: Boolean) = runBlocking {
        Fixture(database, pollMs = if (frozenClock) 25L else 5L,
            stalledPolls = if (frozenClock) MixCycleEngine.DEFAULT_MAX_STALLED_POLLS else Int.MAX_VALUE).use { fx ->
            val reference = fx.track("reference", complete())
            val candidate = fx.track("candidate", withOptional(complete().copy(waveformOverview = null), OptionalState.VALID))
            fx.ports.requiredGate = CountDownLatch(1)
            val events = java.util.concurrent.CopyOnWriteArrayList<MixCycleEvent>()
            val cycle = async(Dispatchers.Default) {
                fx.engine.runCycle(SESSION, LibraryFilter(), DeckId.DECK_1, DeckId.DECK_2, reference, 128f,
                    autoplay = false, onEvent = events::add)
            }
            try {
                check(fx.ports.requiredStarted.await(5, TimeUnit.SECONDS))
                if (!frozenClock) {
                    val reads = fx.audio.masterReads.get()
                    await("required-analysis frame polling") { fx.audio.masterReads.get() >= reads + 3 }
                    fx.audio.master.set(2_880_000L - 1L)
                    val beforeDeadline = fx.audio.masterReads.get()
                    await("poll below the 60-second frame deadline") { fx.audio.masterReads.get() >= beforeDeadline + 3 }
                    check(!cycle.isCompleted) { "AD-8 wait ended before its existing frame deadline" }
                    fx.audio.master.set(2_880_000L)
                }
                check(withTimeout(5_000L) { cycle.await() } == MixCycleOutcome.Exhausted)
                check(events.size == 1 && events.single() is MixCycleEvent.Loading)
                check(fx.ports.requiredGate!!.count == 1L) { "analysis must still be outstanding at timeout" }
                check(fx.ports.detectorCalls.get() == 0)
                check(!fx.analysis.loadAnalysis(candidate)!!.isAnalysisComplete)
                check(!fx.noRepeat.isExcluded(candidate, SESSION))
                if (frozenClock) check(fx.audio.master.get() == 0L)
            } finally {
                fx.ports.requiredGate!!.countDown()
                cycle.cancelAndJoin()
            }
        }
    }

    private fun trustedPhrase(grid: BeatGrid) = PhraseMapDoc(listOf(
        PhraseMapDoc.PhraseBoundary(grid.startFrame, 16, PhraseMapDoc.PhraseLabel.INTRO),
        PhraseMapDoc.PhraseBoundary(grid.startFrame + grid.intervalFrames * 4 * 16, 16, PhraseMapDoc.PhraseLabel.OUTRO),
    ), 0.9f, gridStartFrame = grid.startFrame, gridIntervalFrames = grid.intervalFrames)

    private fun withOptional(row: AnalysisResult, state: OptionalState): AnalysisResult {
        if (state == OptionalState.ABSENT) return row
        val grid = row.beatGrid ?: BeatGrid(0L, 22_500L)
        val phrase = trustedPhrase(grid)
        val outro = OutroAnatomyDoc(OutroAnatomyDoc.OutroClassification.DJ_FRIENDLY,
            grid.startFrame + grid.intervalFrames * 4 * 32, 0.9f)
        return row.copy(
            structureFingerprint = if (state == OptionalState.WEAK) null else StructureSignals.FINGERPRINT,
            beatGridDoc = when (state) {
                OptionalState.CORRUPT -> listOf(1, 2)
                OptionalState.WEAK -> BeatGridDoc.encode(BeatGridDoc(0L, 0L, 0f, BeatGridDoc.GridSource.LOW_CONFIDENCE))
                else -> BeatGridDoc.encode(BeatGridDoc(grid.startFrame, grid.intervalFrames, 0.9f, BeatGridDoc.GridSource.MEASURED))
            },
            phraseMapDoc = when (state) {
                OptionalState.OUTRO_ONLY -> null
                OptionalState.WEAK -> PhraseMapDoc.encode(PhraseMapDoc(emptyList(), 0f))
                OptionalState.CORRUPT -> listOf(3, 4)
                OptionalState.STALE -> PhraseMapDoc.encode(phrase.copy(derivationFingerprint = "phrase/old"))
                else -> PhraseMapDoc.encode(phrase)
            },
            outroAnatomyDoc = when (state) {
                OptionalState.PHRASE_ONLY -> null
                OptionalState.WEAK -> OutroAnatomyDoc.encode(outro.copy(confidence = 0f))
                OptionalState.CORRUPT -> listOf(5, 6)
                OptionalState.STALE -> OutroAnatomyDoc.encode(outro.copy(derivationFingerprint = "outro/old"))
                else -> OutroAnatomyDoc.encode(outro)
            },
        )
    }

    fun gridOnlyMaintenance(database: AppDatabase, viaScan: Boolean) {
        Fixture(database).use { fx ->
            val id = fx.track("legacy", complete().copy(
                phraseMapDoc = PhraseMapDoc.encode(PhraseMapDoc(emptyList(), 0f)),
                outroAnatomyDoc = OutroAnatomyDoc.encode(OutroAnatomyDoc(
                    OutroAnatomyDoc.OutroClassification.UNEVEN, 0L, 0f)),
            ))
            val controller = fx.controller()
            if (viaScan) {
                val complete = CountDownLatch(1)
                check(controller.onScanLibrary({ _, _ -> }, { _, _, _ -> complete.countDown() }))
                check(complete.await(5, TimeUnit.SECONDS)) { "cached scan did not finish" }
            } else {
                controller.onTrackTap(DeckId.DECK_1, id, "Legacy", source("legacy"))
                await("cached BPM") { controller.state.value.decks.getValue(DeckId.DECK_1).bpm == 128f }
            }
            await("grid-only optional marker repair (scan=$viaScan)") {
                BeatGridDoc.decode(fx.analysis.loadAnalysis(id)?.beatGridDoc) != null
            }
            val marker = BeatGridDoc.decode(fx.analysis.loadAnalysis(id)!!.beatGridDoc)!!
            check(marker.source == BeatGridDoc.GridSource.BPM_FALLBACK)
            check(fx.ports.captureOpens.get() == 0) { "marker-only repair must not decode" }
            fx.ports.assertNoRequiredWork()
        }
    }

    fun cachedStartupAndLoopWhileOptionalCaptureIsPending(database: AppDatabase) {
        Fixture(database).use { fx ->
            val first = fx.track("a-first", complete())
            val second = fx.track("b-second", complete())
            val third = fx.track("c-third", complete())
            fx.noRepeat.markPlayed(first, 0L, SESSION)
            fx.ports.captureGate = CountDownLatch(1)
            val controller = fx.controller()
            controller.start()
            controller.onAutoDjEngagedChanged(true)
            controller.onTrackTap(DeckId.DECK_1, first, "First", source("a-first"))
            check(fx.ports.captureStarted.await(5, TimeUnit.SECONDS)) { "optional capture did not start" }
            await("cached engine start and first MVP arm") {
                controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING &&
                    fx.plans.getLatestPlan(SESSION)?.structureSchedule != null &&
                    fx.audio.snapshot.get().envelopes.size == 2
            }
            check(fx.ports.captureGate!!.count == 1L)
            check(fx.ports.captureFinishes.get() == 0)
            check(controller.state.value.decks.values.none { it.statusMessage == Command.ANALYZING_MESSAGE })
            check(controller.state.value.decks.getValue(DeckId.DECK_1).bpm == 128f)
            val firstPlan = fx.plans.getLatestPlan(SESSION)!!
            check(firstPlan.chosenTrackId == second && !firstPlan.exhausted && !firstPlan.analysisPending)
            val record = firstPlan.structureSchedule!!
            check(record.mode == "mvp" && !record.usedPhraseMap && !record.usedOutro)
            val expected = TransitionPlanner.planTransition(
                complete().beatGrid!!, 1f, 0L, TOTAL_FRAMES, 16, ClassicCrossfadePattern,
            )!!
            val outgoing = fx.audio.snapshot.get().envelopes.getValue(DeckId.DECK_1)
            val incoming = fx.audio.snapshot.get().envelopes.getValue(DeckId.DECK_2)
            check(outgoing == expected.phases.single().outgoing)
            check(incoming == expected.phases.single().incoming)
            check(record.startAudibleFrame == outgoing.startFrame && record.endAudibleFrame == outgoing.endFrame)
            check(fx.audio.paused.get(1) == 1) { "candidate must remain held before its boundary" }

            fx.audio.master.set(outgoing.startFrame)
            fx.audio.audible.set(0, outgoing.startFrame)
            await("incoming release while optional capture is pending") {
                fx.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING && fx.audio.paused.get(1) == 0
            }
            check(fx.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING)

            fx.audio.master.set(outgoing.endFrame)
            fx.audio.audible.set(1, incoming.endFrame)
            fx.audio.audible.set(0, outgoing.endFrame)
            await("next natural cycle with optional capture still pending") {
                val next = fx.plans.getLatestPlan(SESSION)
                next != null && next.planId != firstPlan.planId && next.chosenTrackId == third && next.structureSchedule != null
            }
            val next = fx.plans.getLatestPlan(SESSION)!!
            val nextRecord = next.structureSchedule!!
            check(nextRecord.mode == "mvp" && !nextRecord.usedPhraseMap && !nextRecord.usedOutro && !next.exhausted)
            // Code review 2026-10-28 (Task 3.3): the second cycle's published ramps must match its
            // persisted MVP provenance and keep the same MVP 16-bar envelope shape as the first.
            await("second-cycle envelopes published") {
                fx.audio.snapshot.get().envelopes[DeckId.DECK_2]?.startFrame == nextRecord.startAudibleFrame
            }
            val nextOutgoing = fx.audio.snapshot.get().envelopes.getValue(DeckId.DECK_2)
            val nextIncoming = fx.audio.snapshot.get().envelopes.getValue(DeckId.DECK_1)
            check(nextRecord.endAudibleFrame == nextOutgoing.endFrame)
            check(nextOutgoing.endFrame - nextOutgoing.startFrame == outgoing.endFrame - outgoing.startFrame)
            check(nextIncoming.endFrame - nextIncoming.startFrame == incoming.endFrame - incoming.startFrame)
            check(fx.decks.getValue(DeckId.DECK_2).transportState == DeckTransportState.PLAYING)
            check(fx.noRepeat.isExcluded(second, SESSION) && fx.noRepeat.isExcluded(third, SESSION))
            check(controller.state.value.autoDjEngaged)
            check(fx.ports.captureFinishes.get() == 0)
            fx.ports.assertNoRequiredWork()
        }
    }

    private fun complete(bpm: Float = 128f, key: String? = "8A") = AnalysisResult(
        AnalysisResult.CURRENT_VERSION, bpm, key, BeatGrid.fromBpm(bpm, 48_000),
        rawBpm = bpm, waveformOverview = listOf(0.25f, 0.75f), decodedTotalFrames = TOTAL_FRAMES,
    )

    private fun source(name: String) = AudioSource.FilePath("file:///$name.wav", "/$name.wav")

    private fun await(label: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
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
        @Volatile var captureGate: CountDownLatch? = null
        val requiredStarted = CountDownLatch(1)
        @Volatile var requiredGate: CountDownLatch? = null

        override fun canDecode(source: AudioSource) = !source.uri.contains("undecodable")
        override fun openDecoder(source: AudioSource): TrackDecoder {
            requiredGate?.let {
                requiredStarted.countDown()
                check(it.await(20, TimeUnit.SECONDS)) { "required-analysis test gate was not released" }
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
            detectorCalls.incrementAndGet()
            if (requiredGate != null) return 126.5f
            error("Optional data must not invoke required BPM detection")
        }
        override fun detectKey(samples: FloatArray, sampleRate: Int): String? {
            detectorCalls.incrementAndGet()
            if (requiredGate != null) return "9A"
            error("Optional data must not invoke required key detection")
        }
        override fun computeBeatGrid(bpm: Float, sampleRate: Int, startFrame: Long) = BeatGrid.fromBpm(bpm, sampleRate, startFrame)
        override fun computeWaveformOverview(samples: FloatArray, sampleRate: Int) = floatArrayOf(0.5f)
        override fun openStructureCapture(sampleRate: Int): StructureCapture? {
            val gate = captureGate ?: return null
            captureOpens.incrementAndGet()
            captureStarted.countDown()
            return object : StructureCapture {
                override fun accept(chunk: FloatArray, frames: Int) {
                    check(gate.await(20, TimeUnit.SECONDS)) { "optional test capture was not released" }
                }
                override fun finish(): StructureSignals {
                    captureFinishes.incrementAndGet()
                    return StructureSignals.EMPTY
                }
            }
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
            check(detectorCalls.get() == 0) { "required detection ran for optional data" }
            check(tagCalls.get() == 0) { "optional maintenance touched tags" }
        }
    }

    private class FramePort : AudioEnginePort {
        val master = AtomicLong()
        val masterReads = AtomicInteger()
        val audible = AtomicLongArray(2)
        val paused = AtomicIntegerArray(2)
        val snapshot = AtomicReference(RenderSnapshot())
        private val buffered = AtomicIntegerArray(2)
        override fun start() = Unit
        override fun stop() = Unit
        override fun publish(snapshot: RenderSnapshot) { this.snapshot.set(snapshot) }
        override fun currentFrame(): Long { masterReads.incrementAndGet(); return master.get() }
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

    private class Fixture(val database: AppDatabase, pollMs: Long = 5L,
        stalledPolls: Int = MixCycleEngine.DEFAULT_MAX_STALLED_POLLS) : AutoCloseable {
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
            resolver, library, pollIntervalMs = pollMs, maxStalledPolls = stalledPolls)
        private var controller: MixerController? = null

        fun track(name: String, row: AnalysisResult, genre: String = "DnB"): Long {
            val source = source(name)
            database.tracksQueries.insertOrIgnore(source.uri, "$name.wav", name)
            val id = database.tracksQueries.trackIdByUri(source.uri).executeAsOne()
            database.tagsQueries.insertOrReplaceMerging(id, genre, "Artist", "Album", "2026")
            analysis.saveAnalysis(id, row)
            return id
        }
        fun controller(): MixerController = controller ?: MixerController(decks, audio, resolver, analysis, library,
            mixCycleEngine = engine, sessionId = SESSION, transitionPatternSelector = { ClassicCrossfadePattern },
            transitionPollIntervalMs = 5L, transitionMaxStalledPolls = 10_000).also { controller = it }

        override fun close() {
            ports.captureGate?.countDown()
            ports.requiredGate?.countDown()
            try {
                for (owner in listOfNotNull(controller, engine)) {
                    // Existing diagnostic ownership seam: join all children before the caller closes SQL.
                    val field = owner.javaClass.getDeclaredField("scope").apply { isAccessible = true }
                    val job = (field.get(owner) as CoroutineScope).coroutineContext[Job]!!
                    runBlocking { withTimeout(5_000L) { job.cancelAndJoin() } }
                }
            } finally {
                decks.values.forEach { it.stop() }
                audio.stop()
            }
        }
    }
}
