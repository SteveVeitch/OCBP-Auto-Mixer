package com.ocbpautomixer.audio

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.ocbpautomixer.audio.diagnostics.OwnerCalibrationParityCases
import com.ocbpautomixer.core.metadata.db.AppDatabase
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Story 8.7 (AC-6, Fold7 ART half): the SAME owner-document cases as
 * [OwnerCalibrationParityTest], compiled from `src/diagnosticTest` into this source set and
 * compared with the identical pins — a divergence is a `sharedCore` defect (AD-3/AD-18), never a
 * platform branch.
 */
@RunWith(AndroidJUnit4::class)
class OwnerCalibrationParityInstrumentedTest {
    @Test fun controlDecisionJsonIsIdentical() {
        assertEquals(
            OwnerCalibrationParityCases.CONTROL_166_DECISION_JSON,
            OwnerCalibrationParityCases.controlDecisionJson(),
        )
    }

    @Test fun whichBarCalibrationDigest() = withDatabase {
        assertEquals(OwnerCalibrationParityCases.WHICH_BAR_DIGEST, OwnerCalibrationParityCases.whichBarCalibrationDigest(it))
    }

    @Test fun meterPhaseCalibrationDigest() = withDatabase {
        assertEquals(OwnerCalibrationParityCases.METER_PHASE_DIGEST, OwnerCalibrationParityCases.meterPhaseCalibrationDigest(it))
    }

    @Test fun microStretchBoundOnThe65Interval() = withDatabase {
        assertEquals(OwnerCalibrationParityCases.MICRO_STRETCH_OUTCOMES, OwnerCalibrationParityCases.microStretchBoundOnThe65Interval(it))
    }

    @Test fun rankedPoolAndCommitAreOwnerInvariant() = withDatabase {
        assertEquals(OwnerCalibrationParityCases.RANKED_POOL_EVIDENCE, OwnerCalibrationParityCases.rankedPoolAndCommitAreOwnerInvariant(it))
    }

    @Test fun cueDecisionJsonIsIdentical() {
        assertEquals(OwnerCalibrationParityCases.CUE_DECISION_JSON, OwnerCalibrationParityCases.cueDecisionJson())
    }

    private fun <T> withDatabase(block: (AppDatabase) -> T): T {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.ocbpautomixer.audio.test")
        val driver = AndroidSqliteDriver(AppDatabase.Schema, context, null)
        return try { block(AppDatabase(driver)) } finally { driver.close() }
    }
}
