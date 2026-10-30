package com.ocbpautomixer.audio

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.ocbpautomixer.audio.diagnostics.StructureDegradationPolicyCases
import com.ocbpautomixer.core.metadata.db.AppDatabase
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StructureDegradationParityInstrumentedTest {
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
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.ocbpautomixer.audio.test")
        val driver = AndroidSqliteDriver(AppDatabase.Schema, context, null)
        return try { block(AppDatabase(driver)) } finally { driver.close() }
    }
}
