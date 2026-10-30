package com.ocbpautomixer.audio

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ocbpautomixer.audio.diagnostics.StructureDegradationPolicyCases
import com.ocbpautomixer.core.metadata.db.AppDatabase
import kotlin.test.Test

class StructureDegradationParityTest {
    @Test fun cachedStartupAndNaturalContinuationDoNotAwaitOptionalCapture() = withDatabase {
        StructureDegradationPolicyCases.cachedStartupAndLoopWhileOptionalCaptureIsPending(it)
    }
    @Test fun manualLoadRepairsGridOnlyMetadata() = withDatabase {
        StructureDegradationPolicyCases.gridOnlyMaintenance(it, viaScan = false)
    }
    @Test fun scanRepairsGridOnlyMetadata() = withDatabase {
        StructureDegradationPolicyCases.gridOnlyMaintenance(it, viaScan = true)
    }
    @Test fun rankedPoolScoresAndCommitAreStructureInvariant() {
        val observations = StructureDegradationPolicyCases.OptionalState.entries.map { optional ->
            withDatabase { StructureDegradationPolicyCases.rankedPoolAndCommit(it, optional) }
        }
        check(observations.all { it == observations.first() })
    }
    @Test fun fallbackAndPartialSignalsUseTheExistingTimingPolicy() {
        StructureDegradationPolicyCases.exactFallbackAndPartialSignalControls()
    }
    @Test fun requiredAnalysisStillGatesCommit() {
        for (stale in listOf(false, true)) withDatabase {
            StructureDegradationPolicyCases.requiredAnalysisStillGatesCommit(it, stale)
        }
    }
    @Test fun confidentStructureCannotRescueBpmLessAnalysis() = withDatabase {
        StructureDegradationPolicyCases.bpmLessWithConfidentStructureCannotCommit(it)
    }
    @Test fun requiredWaitUsesTheExistingFrameDeadline() = withDatabase {
        StructureDegradationPolicyCases.requiredWaitRemainsBounded(it, frozenClock = false)
    }
    @Test fun requiredWaitEscapesAStoppedFrameClock() = withDatabase {
        StructureDegradationPolicyCases.requiredWaitRemainsBounded(it, frozenClock = true)
    }

    private fun <T> withDatabase(block: (AppDatabase) -> T): T {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        return try {
            AppDatabase.Schema.create(driver)
            block(AppDatabase(driver))
        } finally { driver.close() }
    }
}
