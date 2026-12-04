package com.ocbpautomixer.app

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Story 8.7 (AC-6): the desktop runner for the shared editor parity smoke. The smoke's nine
 * surfaces are compiled into this source set from `src/parityTest/kotlin` and run here directly;
 * this thin runner only proves the shared file is wired into the desktop test set.
 */
class EditorOverlayParityTest {
    @Test
    fun sharedParitySmokeIsWiredForDesktop() {
        assertEquals(
            "com.ocbpautomixer.app.EditorOverlayParitySmoke",
            EditorOverlayParitySmoke::class.java.name,
        )
    }
}
