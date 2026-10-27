package com.ocbpautomixer.audio

import androidx.test.platform.app.InstrumentationRegistry
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.ocbpautomixer.audio.detect.KotlinDetectionPort
import com.ocbpautomixer.audio.diagnostics.ControllerDiagnostic
import com.ocbpautomixer.core.metadata.db.AppDatabase
import java.io.File
import org.junit.Test
import com.ocbpautomixer.core.metadata.*
import com.ocbpautomixer.core.analysis.*
import com.ocbpautomixer.audio.diagnostics.RealAnalysisInput
import com.ocbpautomixer.audio.diagnostics.ReferenceDecode
import com.ocbpautomixer.audio.diagnostics.StretchControl
import com.ocbpautomixer.audio.diagnostics.DiagnosticRun

class AutoMixTimingDiagnosticTest {
    private fun enabled() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("ocbpTimingDiagnostic") == "1")
    }
    private fun output(name: String): File {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return DiagnosticRun.case(File(context.filesDir, "diagnostics"),
            InstrumentationRegistry.getArguments().getString("runId") ?: error("Missing runId"), name)
    }
    @Test fun nativeStretchPositiveControl() {
        enabled()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.ocbpautomixer.audio.test")
        val engine = OboeAudioEngine()
        engine.configureDiagnosticCapture(48_000 * 40)
        val out = output("stretch-control")
        try { StretchControl.run(engine, out) } finally {
            engine.stop()
            out.mkdirs()
            java.io.DataOutputStream(File(out, "final-pcm-f32be.raw").outputStream().buffered()).use { stream ->
                engine.readDiagnosticPcm().forEach { stream.writeFloat(it) }
            }
            val pcm = engine.readDiagnosticPcm()
            val t = engine.readDiagnosticTelemetry()
            File(out, "capture.json").writeText("""{"frames":${pcm.size / 2},"overflow":${t[1]},"start":${t[0]},"first":[${t[2]},${t[3]}],"positions":[${t[4]},${t[5]}],"quiescent":true}""")
            engine.configureDiagnosticCapture(0)
        }
    }
    /** Story 5.15 control experiment: the SAME stream, feeder and capture as the stretch control but
     *  with an identity tempo, so SoundTouch stays bypassed. Any callback overrun / xRun that still
     *  appears here is the environment (scheduler, thermal, sink), not the stretcher's render cost. */
    @Test fun nativeIdentityWatchdogControl() {
        enabled()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.ocbpautomixer.audio.test")
        val engine = OboeAudioEngine()
        engine.configureDiagnosticCapture(48_000 * 40)
        val out = output("identity-watchdog-control")
        try { StretchControl.run(engine, out, targetTempo = 1f) } finally {
            engine.stop()
            out.mkdirs()
            java.io.DataOutputStream(File(out, "final-pcm-f32be.raw").outputStream().buffered()).use { stream ->
                engine.readDiagnosticPcm().forEach { stream.writeFloat(it) }
            }
            val pcm = engine.readDiagnosticPcm()
            val t = engine.readDiagnosticTelemetry()
            File(out, "capture.json").writeText("""{"frames":${pcm.size / 2},"overflow":${t[1]},"start":${t[0]},"first":[${t[2]},${t[3]}],"positions":[${t[4]},${t[5]}],"quiescent":true}""")
            engine.configureDiagnosticCapture(0)
        }
    }
    @Test fun realPairsPreservedAnalysis() {
        enabled()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.ocbpautomixer.audio.test")
        for (pair in listOf(76 to 228, 228 to 30)) {
            val driver = AndroidSqliteDriver(AppDatabase.Schema, context, null)
            val engine = OboeAudioEngine()
            engine.configureDiagnosticCapture(48_000 * 90)
            val out = output("real-${pair.first}-${pair.second}")
            try {
                val ids = listOf(pair.first, pair.second)
                val sources = ids.map { id -> File(context.filesDir, "inputs/$id.mp3").let { AudioSource.FilePath(it.path, it.path) } }
                ControllerDiagnostic(AppDatabase(driver), engine, KotlinDetectionPort()).run(out,
                    realDecode = AndroidDecodePort(context), realSources = sources,
                    preservedAnalysis = ids.map { RealAnalysisInput.read(File(context.filesDir, "inputs/$it.json")) })
                sources.forEachIndexed { index, source -> ReferenceDecode.write(AndroidDecodePort(context), source, File(out, "source-$index-f32be.raw")) }
            } finally {
                engine.stop()
                out.mkdirs()
                val pcm = engine.readDiagnosticPcm()
                java.io.DataOutputStream(File(out, "final-pcm-f32be.raw").outputStream().buffered()).use { stream -> pcm.forEach { stream.writeFloat(it) } }
                val t = engine.readDiagnosticTelemetry()
                File(out, "capture.json").writeText("""{"frames":${pcm.size / 2},"overflow":${t[1]},"start":${t[0]},"first":[${t[2]},${t[3]}],"positions":[${t[4]},${t[5]}]}""")
                engine.configureDiagnosticCapture(0)
                driver.close()
            }
        }
    }
    @Test(timeout = 360_000) fun defaultPacedWholeTrackBudget() {
        enabled()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.ocbpautomixer.audio.test")
        val driver = AndroidSqliteDriver(AppDatabase.Schema, context, null)
        val db = AppDatabase(driver)
        val file = File(context.filesDir, "inputs/76.mp3")
        val source = AudioSource.FilePath(file.toURI().toString(), file.path)
        val noTags = object : TagWriter {
            override fun writeAnalysisTags(source: AudioSource, bpm: Float, musicalKey: String?) = false
            override fun clearBpmTag(source: AudioSource) = false
        }
        val tags = object : TagExtractor { override fun extract(source: AudioSource) = TagReadResult.Ok(null) }
        db.tracksQueries.insertOrIgnore(source.uri, "76.mp3", "Bigwanar diagnostic copy")
        val id = db.tracksQueries.trackIdByUri(source.uri).executeAsOne()
        val repository = AnalysisRepository(db)
        val resolver = TrackAnalysisResolver(AndroidDecodePort(context), Analyzer(KotlinDetectionPort()), repository, tags, noTags)
        val start = System.nanoTime()
        val oldPriority = Thread.currentThread().priority
        try {
            Thread.currentThread().priority = Thread.MIN_PRIORITY
            val result = resolver.detectAndPersist(id, source)
            val elapsed = (System.nanoTime() - start) / 1e9
            val row = repository.loadAnalysis(id)
            val out = output("budget")
            out.mkdirs()
            File(out, "budget.json").writeText("""{"elapsedSeconds":$elapsed,"decodedFrames":${row?.decodedTotalFrames},"result":"${result::class.simpleName}","grid":"${BeatGridDoc.decode(row?.beatGridDoc)?.source}","defaultPacing":true,"file":"76.mp3"}""")
            check(result is TrackAnalysisResolver.Resolution.Detected)
        } finally { Thread.currentThread().priority = oldPriority; driver.close() }
    }
    @Test fun seededUnityRealControllerAndNativeCallback() {
        enabled()
        val failures = mutableListOf<String>()
        for (variant in listOf("seeded-unity", "seeded-stretch", "detected-unity", "measured-structure")) for (repeat in 1..3) {
            try { runCase(variant, repeat) } catch (e: Exception) { failures += "$variant-$repeat: $e" }
        }
        check(failures.isEmpty()) { failures.joinToString("\n") }
    }
    private fun runCase(variant: String, repeat: Int) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.ocbpautomixer.audio.test") { "Unsafe test target: ${context.packageName}" }
        val driver = AndroidSqliteDriver(AppDatabase.Schema, context, null)
        val engine = OboeAudioEngine()
        engine.configureDiagnosticCapture(48_000 * 65)
        val out = output("$variant-$repeat")
        try { ControllerDiagnostic(AppDatabase(driver), engine, KotlinDetectionPort()).run(out,
            if (variant == "seeded-stretch") 170 else 176, variant == "detected-unity",
            measuredStructure = variant == "measured-structure") }
        finally {
            engine.stop()
            out.mkdirs()
            val pcm = engine.readDiagnosticPcm()
            java.io.DataOutputStream(File(out, "final-pcm-f32be.raw").outputStream().buffered()).use { stream ->
                for (sample in pcm) stream.writeFloat(sample)
            }
            File(out, "capture.txt").writeText("frames=${pcm.size / 2}\ntelemetry=${engine.readDiagnosticTelemetry().toList()}\n")
            val telemetry = engine.readDiagnosticTelemetry()
            File(out, "capture.json").writeText("""{"frames":${pcm.size / 2},"overflow":${telemetry[1]},"start":${telemetry[0]},"first":[${telemetry[2]},${telemetry[3]}],"positions":[${telemetry[4]},${telemetry[5]}]}""")
            engine.configureDiagnosticCapture(0)
            driver.close()
        }
    }
}
