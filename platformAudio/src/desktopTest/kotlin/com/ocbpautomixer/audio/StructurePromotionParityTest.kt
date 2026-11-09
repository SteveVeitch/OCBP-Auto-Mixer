package com.ocbpautomixer.audio

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ocbpautomixer.audio.diagnostics.BeatGridIntervalFitParityCases
import com.ocbpautomixer.audio.diagnostics.StructurePromotionPolicyCases
import com.ocbpautomixer.core.metadata.db.AppDatabase
import kotlin.test.Test

class StructurePromotionParityTest {
    @Test fun shortAndLongQuantisedFitsDegradeHonestly() {
        BeatGridIntervalFitParityCases.shortAndLongQuantisedFitsDegradeHonestly()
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

    private fun <T> withDatabase(block: (AppDatabase) -> T): T {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        return try {
            AppDatabase.Schema.create(driver)
            block(AppDatabase(driver))
        } finally { driver.close() }
    }
}
