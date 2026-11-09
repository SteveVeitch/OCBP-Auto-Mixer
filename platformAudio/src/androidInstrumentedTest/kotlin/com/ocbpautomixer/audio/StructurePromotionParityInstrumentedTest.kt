package com.ocbpautomixer.audio

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.ocbpautomixer.audio.detect.KotlinDetectionPort
import com.ocbpautomixer.audio.diagnostics.BeatGridIntervalFitParityCases
import com.ocbpautomixer.audio.diagnostics.StructurePromotionPolicyCases
import com.ocbpautomixer.core.analysis.AnalysisResult
import com.ocbpautomixer.core.analysis.Analyzer
import com.ocbpautomixer.core.analysis.BeatGrid
import com.ocbpautomixer.core.analysis.BeatGridDoc
import com.ocbpautomixer.core.analysis.TrackAnalysisResolver
import com.ocbpautomixer.core.metadata.AnalysisRepository
import com.ocbpautomixer.core.metadata.AudioSource
import com.ocbpautomixer.core.metadata.TagExtractor
import com.ocbpautomixer.core.metadata.TagReadResult
import com.ocbpautomixer.core.metadata.TagWriter
import com.ocbpautomixer.core.metadata.db.AppDatabase
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StructurePromotionParityInstrumentedTest {
    @Test fun shortAndLongQuantisedFitsDegradeHonestly() {
        BeatGridIntervalFitParityCases.shortAndLongQuantisedFitsDegradeHonestly()
    }
    /** Review P5: same warmed six-minute budget as the desktop probe; first-call cost is logged. */
    @Test fun sixMinuteGridFitCost() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("ocbpGridFitCost") == "1")
        for (cost in BeatGridIntervalFitParityCases.sixMinuteFitCosts()) {
            android.util.Log.i("OcbpGridFitCost", "period=${cost.period} beats=${cost.beats} " +
                "firstMs=${cost.firstNanos / 1e6} medianMs=${cost.medianNanos / 1e6} p95Ms=${cost.p95Nanos / 1e6}")
            check(cost.medianNanos < 10_000_000L) { "AC-2: warmed fit median is ${cost.medianNanos / 1e6} ms" }
        }
    }
    @Test fun quantisedFitPreservesSteadyPhaseAndFingerprint() {
        BeatGridIntervalFitParityCases.quantisedFitPreservesSteadyPhaseAndFingerprint()
    }
    @Test fun padIntroAnchorIsTheEstablishedGrooveBar() {
        BeatGridIntervalFitParityCases.padIntroAnchorIsTheEstablishedGrooveBar()
    }
    @Test fun staleRowsRepairPromoteAndConvergeWithoutRequiredAnalysis() = withDatabase {
        BeatGridIntervalFitParityCases.staleRowsRepairPromoteAndConvergeWithoutRequiredAnalysis(it)
    }
    @Test fun warmUpPromotesInRankOrderAndNeverTheLoadedTrack() = withDatabase {
        StructurePromotionPolicyCases.warmUpPromotesInRankOrderAndNeverTheLoadedTrack(it)
    }
    @Test fun activationDuringCaptureDiscards() = withDatabase {
        StructurePromotionPolicyCases.activationDuringCaptureDiscards(it)
    }
    @Test fun activationMidCaptureDiscards() = withDatabase {
        StructurePromotionPolicyCases.activationMidCaptureDiscards(it)
    }
    @Test fun warmUpYieldsToRequiredAnalysis() = withDatabase {
        StructurePromotionPolicyCases.warmUpYieldsToRequiredAnalysis(it)
    }
    @Test fun warmUpConverges() = withDatabase {
        StructurePromotionPolicyCases.warmUpConverges(it)
    }
    @Test fun setKeepsCyclingWithWarmUp() = withDatabase {
        StructurePromotionPolicyCases.setKeepsCyclingWithWarmUp(it)
    }

    /** Story 7.3 (AC-9, ENH NFR-C): opt-in on-device cost of one promotion at the production
     * pacing, through the real MediaCodec decode port and the real structure detector. Enable with
     * `-Pandroid.testInstrumentationRunnerArguments.ocbpPromotionCost=1`. */
    @Test(timeout = 600_000) fun promotionCostAtDefaultPacing() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("ocbpPromotionCost") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.ocbpautomixer.audio.test")
        val seconds = 180
        val file = File(context.cacheDir, "promotion-cost-120bpm.wav")
        writeClickTrack(file, seconds)
        val source = AudioSource.FilePath(file.toURI().toString(), file.path)
        val driver = AndroidSqliteDriver(AppDatabase.Schema, context, null)
        try {
            val db = AppDatabase(driver)
            db.tracksQueries.insertOrIgnore(source.uri, file.name, "Promotion cost fixture")
            val id = db.tracksQueries.trackIdByUri(source.uri).executeAsOne()
            val repository = AnalysisRepository(db)
            repository.saveAnalysis(id, AnalysisResult(AnalysisResult.CURRENT_VERSION, 120f, "8A", BeatGrid(0L, 24_000L),
                rawBpm = 120f, waveformOverview = listOf(0.5f), decodedTotalFrames = seconds * 48_000L,
                beatGridDoc = BeatGridDoc.encode(BeatGridDoc(0L, 24_000L, 0f, BeatGridDoc.GridSource.BPM_FALLBACK))))
            val noTags = object : TagExtractor, TagWriter {
                override fun extract(source: AudioSource) = error("promotion must not read tags")
                override fun writeAnalysisTags(source: AudioSource, bpm: Float, musicalKey: String?) = error("promotion must not write tags")
                override fun clearBpmTag(source: AudioSource) = error("promotion must not clear tags")
            }
            val resolver = TrackAnalysisResolver(AndroidDecodePort(context), Analyzer(KotlinDetectionPort()), repository, noTags, noTags)
            val start = System.nanoTime()
            val outcome = runBlocking { resolver.promoteIfEligible(id, source) }
            val elapsed = (System.nanoTime() - start) / 1e9
            val row = repository.loadAnalysis(id)
            android.util.Log.i("OcbpPromotionCost",
                "audioSeconds=$seconds elapsedSeconds=$elapsed outcome=${outcome::class.simpleName} " +
                    "grid=${row?.beatGrid} source=${BeatGridDoc.decode(row?.beatGridDoc)?.source}")
            check(outcome != TrackAnalysisResolver.PromotionOutcome.Failed) { "promotion failed on device" }
        } finally {
            driver.close()
            file.delete()
        }
    }

    /** 16-bit stereo 48 kHz WAV: 2 s of quiet noise (off-grid intro), then a 120 BPM kick grid. */
    private fun writeClickTrack(file: File, seconds: Int) {
        val frames = seconds * 48_000
        val data = ByteArray(frames * 4)
        val random = java.util.Random(7)
        for (i in 0 until frames) {
            val sinceGrid = i - 96_000
            val sample = if (sinceGrid < 0) {
                (random.nextGaussian() * 300).toInt()
            } else {
                val inBeat = sinceGrid % 24_000
                val accent = if ((sinceGrid / 24_000) % 4 == 0) 1.0 else 0.6
                if (inBeat < 2_400) (Math.sin(inBeat * 2 * Math.PI * 60 / 48_000) * 20_000 * accent * (1 - inBeat / 2_400.0)).toInt()
                else (random.nextGaussian() * 200).toInt()
            }.coerceIn(-32_768, 32_767)
            for (channel in 0..1) {
                data[i * 4 + channel * 2] = sample.toByte()
                data[i * 4 + channel * 2 + 1] = (sample shr 8).toByte()
            }
        }
        RandomAccessFile(file, "rw").use { out ->
            out.setLength(0)
            fun int(v: Int) = out.write(byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte()))
            fun short(v: Int) = out.write(byteArrayOf(v.toByte(), (v shr 8).toByte()))
            out.write("RIFF".toByteArray()); int(36 + data.size); out.write("WAVE".toByteArray())
            out.write("fmt ".toByteArray()); int(16); short(1); short(2); int(48_000); int(48_000 * 4); short(4); short(16)
            out.write("data".toByteArray()); int(data.size); out.write(data)
        }
    }

    private fun <T> withDatabase(block: (AppDatabase) -> T): T {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.ocbpautomixer.audio.test")
        val driver = AndroidSqliteDriver(AppDatabase.Schema, context, null)
        return try { block(AppDatabase(driver)) } finally { driver.close() }
    }
}
