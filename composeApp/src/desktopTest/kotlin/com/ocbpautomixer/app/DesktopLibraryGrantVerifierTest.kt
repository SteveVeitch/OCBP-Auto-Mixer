package com.ocbpautomixer.app

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Story 4.1, AC-4 (AD-22): a restored session whose library folder URI is dead/revoked is flagged
 * for re-grant, never silently dropped. The decision predicate is `LibraryGrantVerifier.verify()`
 * — called at open (Story 1.5's `App.kt` startup effect runs on every open, restored session or
 * not) and feeding the persisted `libraryGrantBroken` re-grant flag that drives `ReGrantBanner`.
 *
 * This suite proves the desktop half of that predicate against the real filesystem: a live granted
 * directory verifies true; the SAME directory after deletion (dead URI) verifies false. The flag
 * persistence half (`libraryGrantBroken` round-trip) is covered by sharedCore's
 * `LibraryConfigSerializationTest`; the App.kt wiring is composition code with no UI-test infra
 * (documented deferred — see `deferred-work.md`), matching Story 1.5's AC-1 coverage pattern.
 */
class DesktopLibraryGrantVerifierTest {

    private lateinit var root: File

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("ocbp-grant-verify").toFile()
    }

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun `live granted directory verifies true`() {
        assertTrue(DesktopLibraryGrantVerifier().verify(root.absolutePath))
    }

    @Test
    fun `deleted directory verifies false - the dead URI that flags re-grant`() {
        val path = root.absolutePath
        root.deleteRecursively()

        assertFalse(DesktopLibraryGrantVerifier().verify(path))
    }

    @Test
    fun `never-existing root verifies false - fails closed, never assumed alive`() {
        assertFalse(DesktopLibraryGrantVerifier().verify(File(root, "no-such-dir").absolutePath))
    }
}