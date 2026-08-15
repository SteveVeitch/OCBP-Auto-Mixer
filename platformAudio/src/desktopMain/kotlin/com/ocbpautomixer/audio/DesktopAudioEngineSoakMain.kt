package com.ocbpautomixer.audio

import com.ocbpautomixer.core.audio.RenderSnapshot

/**
 * Story 2.1 build-spike verification harness ONLY - proves [DesktopAudioEngine] end-to-end for
 * the AC-4 sustained-output soak test. Run via the `:platformAudio:runDesktopAudioSoak` Gradle
 * task (see `platformAudio/build.gradle.kts`), which passes the soak duration in seconds as the
 * first argument (default 1200 = 20 minutes).
 *
 * This is intentionally NOT wired into composeApp: platformAudio's desktop target already
 * produces runnable JVM classes, so a standalone `main` avoids the temporary
 * composeApp-\>platformAudio Gradle edge the Android harness needed (Android has no way to run
 * code without an installed app component; desktop does not have that constraint).
 */
fun main(args: Array<String>) {
    val durationSeconds = args.getOrNull(0)?.toLongOrNull() ?: 1200L
    val engine = DesktopAudioEngine()

    // Ensures the line/writer thread are released even on an early process
    // kill (Ctrl+C) mid-soak, not just on a clean fall-through.
    Runtime.getRuntime().addShutdownHook(Thread { engine.stop() })

    try {
        engine.publish(RenderSnapshot(testToneAmplitude = 0.05f, testToneFrequencyHz = 440f))
        engine.start()
        println("Desktop audio engine started. usingFloatFormat=${engine.usingFloatFormat}. Running for ${durationSeconds}s...")

        val startMillis = System.currentTimeMillis()
        val endMillis = startMillis + durationSeconds * 1_000L
        var lastReportMillis = startMillis
        while (System.currentTimeMillis() < endMillis) {
            Thread.sleep(1_000)
            val now = System.currentTimeMillis()
            if (now - lastReportMillis >= 10_000) {
                lastReportMillis = now
                val elapsedSeconds = (now - startMillis) / 1000
                println("t=${elapsedSeconds}s frameCount=${engine.currentFrame()} underrunCount=${engine.underrunCount()}")
            }
        }

        val finalFrames = engine.currentFrame()
        val finalUnderruns = engine.underrunCount()
        println("Desktop audio engine stopped. Total frames=$finalFrames underrunCount=$finalUnderruns durationSeconds=$durationSeconds")
        if (finalUnderruns > 0L) {
            println("WARNING: underruns were logged during the soak test - see AC-4.")
        }
    } finally {
        // Guarantees the line/writer thread are released even if the loop
        // above throws (e.g. an unexpected line I/O failure mid-run).
        engine.stop()
    }
}
