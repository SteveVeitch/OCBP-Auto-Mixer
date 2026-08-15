package com.ocbpautomixer.app

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Real-filesystem coverage for [DesktopLibraryPicker.renameManagedFolder] (Story 1.6, AC-3;
 * added in code review, 2026-08-15 — the story's own desktop verification was originally a
 * throwaway test, deleted after manual confirmation; this makes that coverage permanent). Uses a
 * fresh temp directory per test, cleaned up afterward — portable across machines/CI, unlike the
 * hardcoded-path throwaway version.
 */
class DesktopLibraryPickerTest {

    private lateinit var root: File

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("ocbp-rename-test").toFile()
    }

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun picker() = DesktopLibraryPicker(DesktopLibraryScanner())

    @Test
    fun `renaming an existing managed folder moves it on disk and reports success`() {
        val oldDir = File(root, "OldName").apply { mkdirs() }
        File(oldDir, "track1.mp3").writeText("fake mp3 content 1")
        File(oldDir, "track2.mp3").writeText("fake mp3 content 2")

        var result: Boolean? = null
        picker().renameManagedFolder(root.absolutePath, "OldName", "NewName") { result = it }

        assertEquals(true, result)
        assertFalse(File(root, "OldName").exists(), "old directory must no longer exist")
        assertTrue(File(root, "NewName").isDirectory, "new directory must exist")
        assertTrue(File(root, "NewName/track1.mp3").isFile)
        assertTrue(File(root, "NewName/track2.mp3").isFile)
    }

    @Test
    fun `renaming a managed folder that was never created is a label-only no-op success`() {
        var result: Boolean? = null
        picker().renameManagedFolder(root.absolutePath, "NeverCreated", "AlsoNeverCreated") { result = it }

        assertEquals(true, result)
        assertFalse(File(root, "AlsoNeverCreated").exists())
    }

    @Test
    fun `renaming to a name that already exists fails cleanly, no crash`() {
        File(root, "Existing").mkdirs()
        File(root, "AlreadyThere").mkdirs()

        var result: Boolean? = null
        picker().renameManagedFolder(root.absolutePath, "Existing", "AlreadyThere") { result = it }

        assertEquals(false, result)
        assertTrue(File(root, "Existing").isDirectory, "source must be untouched on failure")
    }

    @Test
    fun `an unresolvable root reports failure, not a label-only success (code review, Story 1_6)`() {
        val deadRoot = File(root, "does-not-exist").absolutePath

        var result: Boolean? = null
        picker().renameManagedFolder(deadRoot, "OldName", "NewName") { result = it }

        assertEquals(false, result)
    }
}
