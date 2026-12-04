package com.ocbpautomixer.audio

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ocbpautomixer.audio.diagnostics.OwnerCalibrationParityCases
import com.ocbpautomixer.core.metadata.db.AppDatabase
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Story 8.7 (AC-6): the desktop-JVM half of the owner-document parity lane. The cases live in
 * `src/diagnosticTest` so the SAME code runs on ART ([OwnerCalibrationParityInstrumentedTest]),
 * and every expectation is pinned in the shared case file.
 */
class OwnerCalibrationParityTest {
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
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        return try {
            AppDatabase.Schema.create(driver)
            block(AppDatabase(driver))
        } finally {
            driver.close()
        }
    }
}
