package com.ocbpautomixer.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Story 8.7 (AC-6, Fold7): the instrumented runner for the shared editor parity smoke. The same
 * nine surfaces run here directly from `src/parityTest/kotlin`; this thin runner only proves the
 * shared file is wired into the Android instrumented set.
 */
@RunWith(AndroidJUnit4::class)
class EditorOverlayParityInstrumentedTest {
    @Test
    fun sharedParitySmokeIsWiredForAndroid() {
        assertEquals(
            "com.ocbpautomixer.app.EditorOverlayParitySmoke",
            EditorOverlayParitySmoke::class.java.name,
        )
    }
}
