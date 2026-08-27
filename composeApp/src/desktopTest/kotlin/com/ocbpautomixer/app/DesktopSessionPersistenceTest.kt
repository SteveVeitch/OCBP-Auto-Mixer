package com.ocbpautomixer.app

import com.ocbpautomixer.core.persist.EpochProgress
import com.ocbpautomixer.core.persist.SessionSerializer
import com.ocbpautomixer.core.persist.SessionSnapshot
import java.nio.file.Files
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Real-filesystem coverage for [DesktopSessionPersistence] (Story 4.1, Task 3 / Task 7 bullet 1 —
 * the "Desktop" half of the platform-implementation round-trip test). Runs against a fresh temp
 * directory per test via the injectable `file` seam; the production wiring keeps the default
 * `~/.ocbp-automixer/session.json` path. The Android implementation needs a real `Context` (no
 * Robolectric infrastructure — see `deferred-work.md`), so its JVM coverage is the in-memory
 * `SessionPersistenceTest` sharedCore suite through the same [SessionStore] port.
 */
class DesktopSessionPersistenceTest {

    private lateinit var dir: File

    @BeforeTest
    fun setUp() {
        dir = Files.createTempDirectory("ocbp-session-test").toFile()
    }

    @AfterTest
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun persistence() = DesktopSessionPersistence(File(dir, "session.json"))

    @Test
    fun `save then load round-trips through SessionSerializer (Task 7 bullet 1)`() {
        val json = SessionSerializer.serialize(
            SessionSnapshot(
                epochProgress = EpochProgress(currentTrackId = 42L, timeInCurrentTrackMs = 12_000L),
            ),
        )

        persistence().save(json)

        assertEquals(json, persistence().load())
        // Review P6 (code review 2026-08-27): the loaded platform bytes must also pass the schema
        // gate — the read path is only trusted if deserialize() accepts what the file produced.
        val restored = SessionSerializer.deserialize(persistence().load()!!)!!
        assertEquals(42L, restored.epochProgress.currentTrackId)
        assertEquals(12_000L, restored.epochProgress.timeInCurrentTrackMs)
        // The file landed in the configured location, with the parent directory created.
        val written = File(dir, "session.json")
        assertEquals(true, written.isFile)
    }

    @Test
    fun `first launch with no session file reads null - cold open`() {
        assertNull(persistence().load())
    }

    @Test
    fun `clear removes the persisted session`() {
        val p = persistence()
        p.save("""awaiting-serialization-check""")
        assertEquals("""awaiting-serialization-check""", p.load())

        p.clear()

        assertNull(p.load())
    }
}