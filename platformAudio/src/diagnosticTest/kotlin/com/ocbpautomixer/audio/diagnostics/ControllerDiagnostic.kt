package com.ocbpautomixer.audio.diagnostics

import com.ocbpautomixer.core.analysis.*
import com.ocbpautomixer.core.audio.*
import com.ocbpautomixer.core.core.*
import com.ocbpautomixer.core.core.schedule.ClassicCrossfadePattern
import com.ocbpautomixer.core.metadata.*
import com.ocbpautomixer.core.metadata.db.AppDatabase
import com.ocbpautomixer.core.mixplan.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

/** Test-only shared wiring: actual controller, decks, resolver, picker and mix engine. */
class ControllerDiagnostic(private val db: AppDatabase, private val sink: AudioEnginePort,
    private val detector: DetectionPort) {
    data class Release(val masterBefore: Long, val masterAfter: Long,
        val outgoingBefore: Long, val outgoingAfter: Long)
    @Volatile var release: Release? = null
    private val publications = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val events = java.util.concurrent.CopyOnWriteArrayList<String>()
    val port = object : AudioEnginePort by sink {
        override fun clearDecodedTrackSource(deckId: DeckId) {
            events.add("${sink.currentFrame()},clear,$deckId")
            sink.clearDecodedTrackSource(deckId)
        }
        override fun publish(snapshot: RenderSnapshot) {
            sink.publish(snapshot)
            publications.add("${sink.currentFrame()},${snapshot.tempos[DeckId.DECK_2]},${snapshot.envelopes[DeckId.DECK_2]}")
        }
        override fun setDecodedSourcePaused(deckId: DeckId, paused: Boolean) {
            val mb = sink.currentFrame()
            val ob = sink.audiblePositionFrames(DeckId.DECK_1)
            sink.setDecodedSourcePaused(deckId, paused)
            if (deckId == DeckId.DECK_2 && !paused) release = Release(mb, sink.currentFrame(),
                ob, sink.audiblePositionFrames(DeckId.DECK_1))
        }
    }
    fun run(out: File, incomingBpm: Int = 176, detected: Boolean = false,
            realDecode: DecodePort? = null, realSources: List<AudioSource>? = null,
            preservedAnalysis: List<AnalysisResult>? = null, measuredStructure: Boolean = false) {
        out.mkdirs()
        val manifests = listOf(TimingFixtures.Manifest(176, 7_123, 96, 1500),
            TimingFixtures.Manifest(incomingBpm, 11_123, 96, 3000))
        val signals = manifests.map { TimingFixtures.stereo(it) }
        File(out, "fixture-reference.json").writeText("""{
            "sampleRate":48000,"reference":"absolute rational source times; no accumulated rounding",
            "outgoing":{"bpm":176,"pickupFrames":7123,"beats":96,"carrierHz":1500},
            "incoming":{"bpm":$incomingBpm,"pickupFrames":11123,"beats":96,"carrierHz":3000},
            "barAccents":"beat index modulo four equals zero; 0.7 amplitude, other beats 0.4",
            "realSources":${realSources != null}
        }""")
        val decode = realDecode ?: object : DecodePort {
            override fun canDecode(source: AudioSource) = true
            override fun openDecoder(source: AudioSource): TrackDecoder {
                val index = if (source.uri.contains("outgoing")) 0 else 1
                val pcm = signals[index]
                return object : TrackDecoder {
                    var position = 0
                    override fun decodeNextChunk(out: FloatArray): Int {
                        val frames = minOf(out.size / 2, pcm.size / 2 - position)
                        pcm.copyInto(out, 0, position * 2, (position + frames) * 2)
                        position += frames
                        return frames
                    }
                    override fun totalFrames() = (pcm.size / 2).toLong()
                    override fun seekTo(outputFrame: Long) { position = outputFrame.toInt().coerceIn(0, pcm.size / 2) }
                    override fun close() = Unit
                }
            }
        }
        val tags = object : TagExtractor { override fun extract(source: AudioSource) = TagReadResult.Ok(null) }
        val noTags = object : TagWriter {
            override fun writeAnalysisTags(source: AudioSource, bpm: Float, musicalKey: String?) = false
            override fun clearBpmTag(source: AudioSource) = false
        }
        val analysis = AnalysisRepository(db)
        val library = LibraryRepository(db, tags) { null }
        val plans = MixPlanRepository(db)
        val noRepeat = NoRepeatPoolRepository(db)
        val pool = PoolStateRepository(db)
        val decks = DeckId.entries.associateWith { id -> Deck(decode) { frames, count -> port.pushDecodedFrames(id, frames, count) } }
        val resolver = TrackAnalysisResolver(decode, Analyzer(detector), analysis, tags, noTags)
        val picker = HarmonicBpmPicker(library, analysis, noRepeat, plans) { true }
        val mixEngine = MixCycleEngine(picker, decks, port, analysis, pool, noRepeat, plans, resolver, library)
        val controller = MixerController(decks, port, resolver, analysis, library,
            mixCycleEngine = mixEngine, sessionId = "timing-diagnostic",
            transitionPatternSelector = { ClassicCrossfadePattern })
        val sources = realSources ?: listOf("outgoing", "incoming").map { AudioSource.FilePath("file:///$it.wav", "/$it.wav") }
        val ids = sources.mapIndexed { index, source ->
            db.tracksQueries.insertOrIgnore(source.uri, "$index.wav", "$index")
            val id = db.tracksQueries.trackIdByUri(source.uri).executeAsOne()
            val m = manifests[index]
            val phase = if (detected) detector.detectBpmWithGridPhase(
                FloatArray(signals[index].size / 2) { signals[index][it * 2] }, 48_000, 160.0, 185.0) else null
            val bpm = phase?.bpm ?: m.bpm.toFloat()
            val measured = if (measuredStructure) BeatGridDerivation.derive(StructureSignals(
                48_000, 100, emptyList(), (0 until m.beats).map { m.beatFrame(it) },
                (0 until m.beats step 4).map { m.beatFrame(it) }), bpm) else null
            if (measured != null) check(measured.source == BeatGridDoc.GridSource.MEASURED)
            val grid = if (measured != null) BeatGrid(measured.startFrame, measured.intervalFrames)
                else if (phase != null) detector.computeBeatGrid(bpm, 48_000, phase.startFrame)
                else BeatGrid(m.pickupFrames.toLong(), (48_000L * 60 + m.bpm / 2) / m.bpm)
            if (detected) {
                val mono = FloatArray(signals[index].size / 2) { signals[index][it * 2] }
                val capture = detector.openStructureCapture(48_000)
                if (capture != null) {
                    capture.accept(mono, mono.size)
                    val raw = capture.finish()
                    val derived = BeatGridDerivation.derive(raw, bpm)
                    File(out, "structure-$index.json").writeText("""{
                        "source":"${derived.source}","confidence":${derived.confidence},
                        "anchor":${derived.startFrame},"interval":${derived.intervalFrames},
                        "rawBeatCount":${raw.beatPositions.size},"downbeatCandidateCount":${raw.downbeatCandidates.size},
                        "schedulerGrid":"MVP detector BPM/phase comparison; structure derivation recorded separately",
                        "rejectionReason":"${if (derived.source == BeatGridDoc.GridSource.MEASURED) "none" else "production confidence/BPM-agreement/steady-run gates rejected structure; no gate modified"}"
                    }""")
                }
            }
            analysis.saveAnalysis(id, preservedAnalysis?.get(index) ?: AnalysisResult(analysisVersion = AnalysisResult.CURRENT_VERSION,
                bpm = bpm, musicalKey = "8A", beatGrid = grid,
                waveformOverview = listOf(.5f), decodedTotalFrames = m.totalFrames.toLong(),
                structureFingerprint = StructureSignals.FINGERPRINT,
                phraseMapDoc = PhraseMapDoc.encode(PhraseMapDoc(emptyList(), 0f,
                    gridStartFrame = grid.startFrame, gridIntervalFrames = grid.intervalFrames)),
                outroAnatomyDoc = OutroAnatomyDoc.encode(OutroAnatomyDoc(
                    OutroAnatomyDoc.OutroClassification.UNEVEN, m.totalFrames.toLong(), 0f)),
                beatGridDoc = BeatGridDoc.encode(measured ?: BeatGridDoc(grid.startFrame, grid.intervalFrames, 1f, BeatGridDoc.GridSource.BPM_FALLBACK))))
            id
        }
        var failure: String? = null
        var underruns = 0L
        try {
            val startupFailed = java.util.concurrent.atomic.AtomicBoolean(false)
            controller.start { startupFailed.set(true) }
            await { startupFailed.get() || sink.currentFrame() >= 960 }
            check(!startupFailed.get()) { "Production controller startup failed" }
            controller.onTrackTap(DeckId.DECK_1, ids[0], "outgoing", sources[0])
            await { controller.state.value.decks.getValue(DeckId.DECK_1).bpm != null }
            controller.onPlayPause(DeckId.DECK_1)
            await { controller.state.value.decks.getValue(DeckId.DECK_1).transportState == DeckTransportState.PLAYING }
            if (realSources != null) {
                val length = preservedAnalysis!![0].decodedTotalFrames!!
                val interval = preservedAnalysis[0].beatGrid!!.intervalFrames
                // Skip only the diagnostic outgoing intro, retaining >16 bars runway.
                controller.onSeekRequested(DeckId.DECK_1, (length - interval * 80).coerceAtLeast(0))
                Thread.sleep(1000)
            }
            controller.requestMixCycle(LibraryFilter(), DeckId.DECK_1, DeckId.DECK_2)
            await { plans.getLatestPlan("timing-diagnostic")?.structureSchedule != null }
            await(60_000) { release != null }
            // Fixed observation window: absent/delayed PCM is a valid negative experiment when
            // the master/output capture remains healthy, not a harness progress timeout.
            // 26s covers beats 4..68 at 176 BPM plus processor latency, without deliberately
            // running the finite 96-beat incoming fixture past EOS and manufacturing underruns.
            val end = sink.currentFrame() + 48_000 * 26
            await(45_000) { sink.currentFrame() >= end }
        } catch (e: Exception) { failure = e.toString() }
        finally {
            // Native stop resets its counters; preserve the live measurement first.
            underruns = sink.underrunCount()
            try {
                // Test-only lifecycle ownership: cancel/join the controller's entire supervisor,
                // including optional refresh/load/reset/mix children, before closing the DB.
                val field = controller.javaClass.getDeclaredField("scope").apply { isAccessible = true }
                val job = (field.get(controller) as CoroutineScope).coroutineContext[Job]!!
                runBlocking { job.cancelAndJoin() }
                decks.values.forEach { it.stop() }
            } catch (e: Exception) {
                failure = listOfNotNull(failure, "teardown: $e").joinToString("; ")
            } finally { sink.stop() }
        }
        val plan = plans.getLatestPlan("timing-diagnostic")
        File(out, "publications.csv").writeText(publications.joinToString("\n"))
        File(out, "events.csv").writeText(events.joinToString("\n"))
        File(out, "controller.txt").writeText("failure=$failure\nrelease=$release\nplan=$plan\nunderruns=$underruns\n")
        val schedule = plan?.structureSchedule
        File(out, "run.json").writeText("""{
          "failure": ${failure?.let { JsonPrimitive(it) } ?: JsonNull},
          "releaseAttribution":"unknown: boundary decision not instrumented; target/stall/EOS cannot be inferred from unpause alone",
          "incomingBpm": $incomingBpm, "detected": $detected, "measuredStructure": $measuredStructure,
          "target": ${schedule?.startAudibleFrame ?: -1}, "preRoll": ${schedule?.incomingPreRollFrames ?: -1},
          "releaseOutgoingBefore": ${release?.outgoingBefore ?: -1}, "releaseOutgoingAfter": ${release?.outgoingAfter ?: -1},
          "releaseMasterBefore": ${release?.masterBefore ?: -1}, "releaseMasterAfter": ${release?.masterAfter ?: -1},
          "underruns": $underruns,
          "analysis": [${ids.joinToString { id -> analysis.loadAnalysis(id)!!.let { a ->
            """{"bpm":${a.bpm},"anchor":${a.beatGrid?.startFrame},"interval":${a.beatGrid?.intervalFrames},"gridSource":"${BeatGridDoc.decode(a.beatGridDoc)?.source}"}"""
          } }}]
        }""")
        check(failure == null) { failure!! }
        check(release != null) { "Missing incoming release" }
    }
    private fun await(timeout: Long = 15_000, predicate: () -> Boolean) {
        val end = System.nanoTime() + timeout * 1_000_000
        while (!predicate()) { check(System.nanoTime() < end) { "Diagnostic timeout/EOS/stalled escape" }; Thread.sleep(10) }
    }
}
