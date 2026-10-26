package com.ocbpautomixer.audio.diagnostics

import com.ocbpautomixer.core.audio.AudioEnginePort
import com.ocbpautomixer.core.audio.RenderSnapshot
import com.ocbpautomixer.core.core.DeckId
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Native-engine positive control with no controller/reducer/envelope or detector involvement.
 * Feed exact source frames with ring backpressure, retaining stereo channels independently. */
object StretchControl {
    fun run(engine: AudioEnginePort, out: File) {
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
        engine.publish(RenderSnapshot(tempos = mapOf(DeckId.DECK_2 to (176f / 170f))))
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
            File(out, "control.json").writeText("""{"sourceBpm":170,"targetBpm":176,"tempo":${176f / 170f},"releaseMaster":$release,"sentFrames":${sent.get()},"underruns":$underruns,"controller":false,"channels":"identical independent stereo; no envelope"}""")
        } finally {
            alive.set(false)
            producer.join(2000)
            engine.stop()
            check(!producer.isAlive)
        }
    }
}
