package com.ocbpautomixer.audio

import com.ocbpautomixer.core.audio.Deck
import com.ocbpautomixer.core.core.DeckId
import com.ocbpautomixer.core.metadata.AudioSource
import java.io.ByteArrayInputStream
import java.io.File
import javax.sound.sampled.AudioFileFormat
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem

/**
 * Story 2.3 build-spike verification harness ONLY - proves the REAL decode-ahead pipeline
 * (Deck -> DesktopDecodePort -> DecodeRingBuffer -> DesktopAudioEngine) end-to-end for the AC-4
 * sustained-playback soak, as distinct from Story 2.1's synthetic-test-tone engine soak. Run via
 * `:platformAudio:runDesktopDecodeSoak`. Generates a long WAV fixture on the fly (no committed
 * binary audio asset) and exercises play -> pause -> resume -> stop mid-run.
 */
fun main(args: Array<String>) {
    val durationSeconds = args.getOrNull(0)?.toLongOrNull() ?: 300L
    val fixtureSeconds = durationSeconds + 30 // longer than the soak so it never hits natural EOS

    val tempFile = File.createTempFile("ocbp-decode-soak", ".wav")
    tempFile.deleteOnExit()
    generateWavFixture(tempFile, sampleRate = 44_100, channels = 2, seconds = fixtureSeconds.toDouble(), frequencyHz = 440.0)
    println("Generated a ${fixtureSeconds}s fixture at ${tempFile.absolutePath} (${tempFile.length() / 1_000_000}MB)")

    val engine = DesktopAudioEngine()
    val decodePort = DesktopDecodePort()
    // Story 2.10: deck-scoped pushFrames - the soak exercises deck 1 (the identical single-deck
    // semantics as before Story 2.10's two-deck mix).
    val deck = Deck(decodePort) { frames, count -> engine.pushDecodedFrames(DeckId.DECK_1, frames, count) }

    Runtime.getRuntime().addShutdownHook(Thread {
        deck.stop()
        engine.clearDecodedTrackSource(DeckId.DECK_1)
        engine.stop()
    })

    engine.start()
    val source = AudioSource.FilePath(uri = tempFile.absolutePath, path = tempFile.absolutePath)
    check(deck.canLoad(source)) { "expected the generated WAV fixture to be decodable" }
    deck.load(source)
    engine.useDecodedTrackSource(DeckId.DECK_1)
    deck.play()
    println("Playing. Running for ${durationSeconds}s (with a pause/resume check partway through)...")

    val startMillis = System.currentTimeMillis()
    val endMillis = startMillis + durationSeconds * 1_000L
    var lastReportMillis = startMillis
    var pausedTested = false

    while (System.currentTimeMillis() < endMillis) {
        Thread.sleep(1_000)
        val now = System.currentTimeMillis()
        val elapsedSeconds = (now - startMillis) / 1000

        // Exercise pause/resume at roughly the halfway point, proving the review fix: paused
        // must emit silence without draining the ring, so frame count keeps advancing (the
        // master clock never stops - AD-20) while underrunCount does NOT climb during the pause.
        if (!pausedTested && elapsedSeconds >= durationSeconds / 2) {
            pausedTested = true
            println("t=${elapsedSeconds}s: pausing for 3s to verify silence-without-drain...")
            deck.pause()
            engine.setDecodedSourcePaused(DeckId.DECK_1, true)
            val underrunsBeforePause = engine.underrunCount()
            Thread.sleep(3_000)
            val underrunsAfterPause = engine.underrunCount()
            println("t=${elapsedSeconds}s: underruns before pause=$underrunsBeforePause after 3s paused=$underrunsAfterPause")
            engine.setDecodedSourcePaused(DeckId.DECK_1, false)
            deck.play()
            println("t=${elapsedSeconds}s: resumed.")
        }

        if (now - lastReportMillis >= 10_000) {
            lastReportMillis = now
            println("t=${elapsedSeconds}s frameCount=${engine.currentFrame()} underrunCount=${engine.underrunCount()} transportState=${deck.transportState}")
        }
    }

    val finalFrames = engine.currentFrame()
    val finalUnderruns = engine.underrunCount()
    deck.stop()
    engine.clearDecodedTrackSource(DeckId.DECK_1)
    engine.stop()
    tempFile.delete()
    println("Decode soak stopped. Total frames=$finalFrames underrunCount=$finalUnderruns durationSeconds=$durationSeconds")
    if (finalUnderruns > 0L) {
        println("WARNING: underruns were logged during the decode soak test - see AC-4.")
    }
}

private fun generateWavFixture(file: File, sampleRate: Int, channels: Int, seconds: Double, frequencyHz: Double) {
    val format = AudioFormat(sampleRate.toFloat(), 16, channels, true, false)
    val frameCount = (sampleRate * seconds).toInt()
    val bytesPerFrame = channels * 2
    val data = ByteArray(frameCount * bytesPerFrame)
    for (i in 0 until frameCount) {
        val sample = (Short.MAX_VALUE * 0.2 * kotlin.math.sin(2.0 * Math.PI * frequencyHz * i / sampleRate)).toInt().toShort()
        for (c in 0 until channels) {
            val offset = i * bytesPerFrame + c * 2
            data[offset] = (sample.toInt() and 0xFF).toByte()
            data[offset + 1] = ((sample.toInt() shr 8) and 0xFF).toByte()
        }
    }
    val stream = AudioInputStream(ByteArrayInputStream(data), format, frameCount.toLong())
    AudioSystem.write(stream, AudioFileFormat.Type.WAVE, file)
}
