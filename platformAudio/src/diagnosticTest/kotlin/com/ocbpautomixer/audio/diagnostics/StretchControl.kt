package com.ocbpautomixer.audio.diagnostics

import com.ocbpautomixer.core.audio.AudioEnginePort
import com.ocbpautomixer.core.audio.RenderSnapshot
import com.ocbpautomixer.core.core.DeckId
import java.io.File
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean

/** Native-engine positive control with no controller/reducer/envelope or detector involvement.
 * Feed exact source frames with ring backpressure, retaining stereo channels independently. */
object StretchControl {
    /** Shared across targets: desktop has no native callback diagnostics. Only that known absence
     *  is optional; a renamed Android accessor, broken JNI binding, bad return type or invocation
     *  failure must fail the control run instead of turning into a green run with -1 counters. */
    private fun diagnosticMethod(engine: AudioEnginePort, name: String): Method? = try {
        engine.javaClass.getMethod(name)
    } catch (missing: NoSuchMethodException) {
        if (engine.javaClass.name != "com.ocbpautomixer.audio.DesktopAudioEngine") throw missing
        null
    }

    private fun readOptionalCounter(engine: AudioEnginePort, name: String): Long =
        diagnosticMethod(engine, name)?.let { it.invoke(engine) as Long } ?: -1L

    /** Same idea for the callback-timing array: [count, budgetNanos, overBudget, maxNanos, totalNanos]. */
    private fun readCallbackStats(engine: AudioEnginePort): LongArray {
        val method = diagnosticMethod(engine, "callbackStats") ?: return LongArray(0)
        return (method.invoke(engine) as LongArray).also {
            check(it.size == 5) { "callbackStats must return five counters, got ${it.size}" }
        }
    }

    /** Same idea for the spike ring:
     *  [spikeCount, fedCallbacks, overBudgetFed, overBudgetNoFeed, (index, durationNanos, fedFrames,
     *  producedFrames) x min(spikeCount, 16)]. */
    private fun readDiagSpikes(engine: AudioEnginePort): LongArray {
        val method = diagnosticMethod(engine, "diagSpikes") ?: return LongArray(0)
        return (method.invoke(engine) as LongArray).also {
            check(it.size >= 4 && (it.size - 4) % 4 == 0 && it[0] >= 0L) {
                "Malformed native spike diagnostics"
            }
            check((it.size - 4) / 4 >= minOf(it[0], 16L)) { "Missing native spike rows" }
        }
    }

    fun run(engine: AudioEnginePort, out: File, targetTempo: Float = 176f / 170f) {
        out.mkdirs()
        val manifest = TimingFixtures.Manifest(170, 11123, 96, 3000)
        val pcm = TimingFixtures.stereo(manifest)
        val alive = AtomicBoolean(true)
        val sent = java.util.concurrent.atomic.AtomicInteger()
        engine.start()
        engine.clearDecodedTrackSource(DeckId.DECK_2)
        engine.setDecodedSourcePaused(DeckId.DECK_2, true)
        engine.useDecodedTrackSource(DeckId.DECK_2)
        // The control deliberately lets clear/retire finish before publishing tempo, unlike
        // controller's observed racing publication. This is explicit test setup, not a fix.
        Thread.sleep(100)
        engine.publish(RenderSnapshot(tempos = mapOf(DeckId.DECK_2 to targetTempo)))
        val producer = Thread {
            val chunk = FloatArray(4800)
            while (alive.get() && sent.get() < pcm.size / 2) {
                val position = sent.get()
                val count = minOf(2400, pcm.size / 2 - position)
                pcm.copyInto(chunk, 0, position * 2, (position + count) * 2)
                val accepted = engine.pushDecodedFrames(DeckId.DECK_2, chunk, count)
                sent.addAndGet(accepted)
                if (accepted == 0) Thread.sleep(1)
            }
        }.apply { isDaemon = true; start() }
        var underruns = 0L
        try {
            Thread.sleep(100)
            val release = engine.currentFrame()
            engine.setDecodedSourcePaused(DeckId.DECK_2, false)
            val end = release + 48_000 * 26
            val deadline = System.nanoTime() + 35_000_000_000L
            while (engine.currentFrame() < end) {
                check(System.nanoTime() < deadline) { "Master stalled in stretch control" }
                Thread.sleep(10)
            }
            underruns = engine.underrunCount()
            // Story 5.15 diagnostics: underrunCount() folds two different failures together. Split
            // them so a crackle on the device can be attributed: engine-side starvation shows up in
            // the captured PCM; an AAudio stream xRun never does.
            val stubUnderruns = readOptionalCounter(engine, "stubUnderrunCount")
            val streamXRuns = readOptionalCounter(engine, "streamXRunCount")
            val stats = readCallbackStats(engine)
            val callbackCount = stats.getOrNull(0) ?: -1L
            val callbackBudgetMs = (stats.getOrNull(1) ?: -1L) / 1e6
            val callbackOverBudget = stats.getOrNull(2) ?: -1L
            val callbackMaxMs = (stats.getOrNull(3) ?: -1L) / 1e6
            val callbackMeanMs = if ((stats.getOrNull(0) ?: 0L) > 0L) (stats.getOrNull(4) ?: 0L) / 1e6 / stats[0] else -1.0
            File(out, "control.json").writeText("""{"sourceBpm":170,"targetBpm":${170f * targetTempo},"tempo":$targetTempo,"releaseMaster":$release,"sentFrames":${sent.get()},"underruns":$underruns,"stubUnderruns":$stubUnderruns,"streamXRuns":$streamXRuns,"callbackCount":$callbackCount,"callbackBudgetMs":$callbackBudgetMs,"callbackOverBudget":$callbackOverBudget,"callbackMaxMs":$callbackMaxMs,"callbackMeanMs":$callbackMeanMs,"controller":false,"channels":"identical independent stereo; no envelope"}""")
            // Story 5.15 diagnostics: the shape of the worst callbacks, so a periodic DSP cost
            // (spikes at a regular callback interval) is distinguishable from an OS stall
            // (scattered indices, no correlation with how much the callback fed).
            val spikes = readDiagSpikes(engine)
            if (spikes.size >= 4) {
                val slots = minOf(spikes[0], 16L, ((spikes.size - 4) / 4).toLong()).toInt()
                val rows = (0 until slots).joinToString(",") { slot ->
                    val base = 4 + slot * 4
                    """{"slot":$slot,"callback":${spikes[base]},"durationMs":${spikes[base + 1] / 1e6},"fed":${spikes[base + 2]},"produced":${spikes[base + 3]}}"""
                }
                File(out, "spikes.json").writeText(
                    """{"spikeCount":${spikes[0]},"fedCallbacks":${spikes[1]},"overBudgetFed":${spikes[2]},"overBudgetNoFeed":${spikes[3]},"slots":[$rows]}""",
                )
            }
        } finally {
            alive.set(false)
            producer.join(2000)
            engine.stop()
            check(!producer.isAlive)
        }
    }
}
