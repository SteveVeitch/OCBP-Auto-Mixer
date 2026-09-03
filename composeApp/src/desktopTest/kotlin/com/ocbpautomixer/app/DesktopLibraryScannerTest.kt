package com.ocbpautomixer.app

import com.ocbpautomixer.core.metadata.AudioSource
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Story 1.7 (W1) coverage for [DesktopLibraryScanner.scan]: the app's own managed folder (a child
 * of the granted tree) must be pruned as a whole subtree so its copies are never indexed as
 * separate tracks — on Windows this manifested as every track appearing twice (W1, plus the
 * downstream W3/W7). Also proves the additive `managedFolderName: String? = null` default keeps
 * the legacy full-tree walk for callers that don't pass a name (AC-4), and that the exclusion keys
 * off the CONFIGURED name, not a hardcoded "OCBP Auto Mixer Files" (AC-2). Real temp filesystem,
 * matching [DesktopLibraryPickerTest]'s portable pattern.
 */
class DesktopLibraryScannerTest {

    private lateinit var root: File

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("ocbp-scanner-test").toFile()
        // <root>/a.mp3 (legit track)
        File(root, "a.mp3").writeText("fake mp3 a")
        // <root>/OCBP Auto Mixer Files/b.mp3 (managed-folder copy — must be excluded)
        File(File(root, "OCBP Auto Mixer Files").apply { mkdirs() }, "b.mp3").writeText("fake mp3 b")
        // <root>/OCBP Auto Mixer Files/Deep/nested.mp3 (managed-folder copy at any depth)
        File(File(root, "OCBP Auto Mixer Files").apply { mkdirs() }, "Deep").mkdirs()
        File(File(File(root, "OCBP Auto Mixer Files"), "Deep"), "nested.mp3").writeText("fake mp3 nested")
        // <root>/sub/c.mp3 (legit track in an ordinary subfolder)
        File(File(root, "sub").apply { mkdirs() }, "c.mp3").writeText("fake mp3 c")
        // <root>/My Custom Folder/d.mp3 (a DIFFERENT, non-excluded folder — must still be indexed)
        File(File(root, "My Custom Folder").apply { mkdirs() }, "d.mp3").writeText("fake mp3 d")
    }

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun names(sources: List<AudioSource>): Set<String> =
        sources.map {
            when (it) {
                is AudioSource.FilePath -> File(it.uri).name
                is AudioSource.ContentUri -> error("desktop scanner must not produce content:// sources")
            }
        }.toSet()

    private fun scanner() = DesktopLibraryScanner()

    @Test
    fun `scan with the configured managed folder name excludes its whole subtree (AC-1, AC-5)`() {
        val found = names(scanner().scan(root.absolutePath, "OCBP Auto Mixer Files"))
        assertEquals(setOf("a.mp3", "d.mp3", "c.mp3"), found, "managed-folder copies (b.mp3, nested.mp3) must never be indexed")
    }

    @Test
    fun `scan without a managed folder name keeps the legacy full-tree walk (AC-4) - null default`() {
        val found = names(scanner().scan(root.absolutePath))
        assertEquals(
            setOf("a.mp3", "b.mp3", "nested.mp3", "d.mp3", "c.mp3"),
            found,
            "a null managedFolderName must preserve the pre-Story-1.7 full-tree behavior",
        )
    }

    @Test
    fun `exclusion keys off the configured name, not a hardcoded string (AC-2)`() {
        val found = names(scanner().scan(root.absolutePath, "My Custom Folder"))
        assertEquals(
            setOf("a.mp3", "b.mp3", "nested.mp3", "c.mp3"),
            found,
            "only the configured folder is excluded; the default managed-folder name is not special-cased",
        )
    }
}
