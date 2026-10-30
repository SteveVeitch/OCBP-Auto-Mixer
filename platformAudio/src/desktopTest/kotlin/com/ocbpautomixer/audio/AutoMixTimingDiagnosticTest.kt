package com.ocbpautomixer.audio

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ocbpautomixer.audio.diagnostics.*
import com.ocbpautomixer.audio.detect.KotlinDetectionPort
import com.ocbpautomixer.core.metadata.db.AppDatabase
import java.io.File
import com.ocbpautomixer.core.metadata.AudioSource
import kotlin.test.Test

class AutoMixTimingDiagnosticTest {
    private fun output(name: String) = DiagnosticRun.case(File("build/diagnostics"),
        System.getenv("OCBP_TIMING_RUN_ID") ?: error("Missing OCBP_TIMING_RUN_ID"), name)
    @Test fun nativeStretchPositiveControl() {
        if (System.getenv("OCBP_TIMING_DIAGNOSTIC") != "1") return
        val engine = DesktopAudioEngine()
        val capture = BoundedPcmCapture(48_000 * 40)
        engine.diagnosticCapture = capture
        val out = output("stretch-control")
        try { StretchControl.run(engine, out) } finally {
            engine.stop()
            engine.assertDiagnosticQuiescent()
            out.mkdirs()
            java.io.DataOutputStream(File(out, "final-pcm-f32be.raw").outputStream().buffered()).use { stream ->
                for (i in 0 until capture.frames * 2) stream.writeFloat(capture.samples[i])
            }
            File(out, "capture.json").writeText("""{"frames":${capture.frames},"overflow":${capture.overflowFrames},"start":${capture.startMasterFrame},"first":${capture.firstConsumptionMaster.toList()},"positions":${capture.firstConsumptionPosition.toList()},"quiescent":true}""")
        }
    }
    @Test fun realPairsPreservedAnalysis() {
        if (System.getenv("OCBP_TIMING_DIAGNOSTIC") != "1") return
        val base = File("../_bmad-output/test-artifacts/auto-mix-timing-diagnostic-2026-10-25/baseline-complete/inputs/desktop")
        for (pair in listOf(76 to 220, 220 to 30)) {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            AppDatabase.Schema.create(driver)
            val engine = DesktopAudioEngine()
            val capture = BoundedPcmCapture(48_000 * 90)
            engine.diagnosticCapture = capture
            val out = output("real-${pair.first}-${pair.second}")
            try {
                val ids = listOf(pair.first, pair.second)
                val sources = ids.map { id -> File(base, "$id.mp3").absoluteFile.let { AudioSource.FilePath(it.path, it.path) } }
                ControllerDiagnostic(AppDatabase(driver), engine, KotlinDetectionPort()).run(out,
                    realDecode = DesktopDecodePort(), realSources = sources,
                    preservedAnalysis = ids.map { RealAnalysisInput.read(File("build/diagnostic-real/desktop/$it.json")) })
                sources.forEachIndexed { index, source -> ReferenceDecode.write(DesktopDecodePort(), source, File(out, "source-$index-f32be.raw")) }
            } finally {
                engine.stop()
                engine.assertDiagnosticQuiescent()
                out.mkdirs()
                java.io.DataOutputStream(File(out, "final-pcm-f32be.raw").outputStream().buffered()).use { stream ->
                    for (i in 0 until capture.frames * 2) stream.writeFloat(capture.samples[i])
                }
                File(out, "capture.json").writeText("""{"frames":${capture.frames},"overflow":${capture.overflowFrames},"start":${capture.startMasterFrame},"first":${capture.firstConsumptionMaster.toList()},"positions":${capture.firstConsumptionPosition.toList()}}""")
                driver.close()
            }
        }
    }
    @Test fun seededUnityRealControllerAndWriter() {
        if (System.getenv("OCBP_TIMING_DIAGNOSTIC") != "1") return
        val failures = mutableListOf<String>()
        val variants = System.getenv("OCBP_TIMING_CASES")?.split(',') ?: listOf("seeded-unity", "seeded-stretch", "detected-unity", "measured-structure")
        for (variant in variants) for (repeat in 1..3) {
            try { runCase(variant, repeat) } catch (e: Exception) { failures += "$variant-$repeat: $e" }
        }
        check(failures.isEmpty()) { failures.joinToString("\n") }
    }
    private fun runCase(variant: String, repeat: Int) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        AppDatabase.Schema.create(driver)
        val engine = DesktopAudioEngine()
        val capture = BoundedPcmCapture(48_000 * 65)
        engine.diagnosticCapture = capture
        val out = output("$variant-$repeat")
        val observing = java.util.concurrent.atomic.AtomicBoolean(true)
        val states = mutableListOf<String>()
        val observer = Thread {
            val sourcesField = engine.javaClass.getDeclaredField("deckSources").apply { isAccessible = true }
            val source = (sourcesField.get(engine) as Map<*, *>).values.last()!!
            val fields = listOf("stretchProducerEngaged", "stretchRetirePending", "writerReadingDecodeRing", "decodedSourcePaused", "stretchTargetTempo", "appliedStretchTempo", "soundTouch")
                .map { source.javaClass.getDeclaredField(it).apply { isAccessible = true } }
            while (observing.get()) {
                states += "${engine.currentFrame()},${engine.audiblePositionFrames(com.ocbpautomixer.core.core.DeckId.DECK_2)}," + fields.joinToString(",") { it.get(source)?.toString() ?: "null" }
                Thread.sleep(50)
            }
        }.apply { isDaemon = true; start() }
        try { ControllerDiagnostic(AppDatabase(driver), engine, KotlinDetectionPort()).run(out,
            if (variant == "seeded-stretch") 170 else 176, variant == "detected-unity",
            measuredStructure = variant == "measured-structure") }
        finally {
            engine.stop()
            engine.assertDiagnosticQuiescent()
            observing.set(false)
            observer.join()
            out.mkdirs()
            File(out, "desktop-state.csv").writeText("master,incoming,engaged,retire,writerOwns,paused,target,applied,handle\n" + states.joinToString("\n"))
            java.io.DataOutputStream(File(out, "final-pcm-f32be.raw").outputStream().buffered()).use { stream ->
                for (i in 0 until capture.frames * 2) stream.writeFloat(capture.samples[i])
            }
            File(out, "capture.txt").writeText("frames=${capture.frames}\noverflow=${capture.overflowFrames}\nstart=${capture.startMasterFrame}\nfirst=${capture.firstConsumptionMaster.toList()}\npositions=${capture.firstConsumptionPosition.toList()}\n")
            File(out, "capture.json").writeText("""{"frames":${capture.frames},"overflow":${capture.overflowFrames},"start":${capture.startMasterFrame},"first":${capture.firstConsumptionMaster.toList()},"positions":${capture.firstConsumptionPosition.toList()}}""")
            driver.close()
        }
    }
}
