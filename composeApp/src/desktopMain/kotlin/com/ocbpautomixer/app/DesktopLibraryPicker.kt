package com.ocbpautomixer.app

import java.io.File
import java.io.IOException
import java.nio.file.Files
import javax.swing.JFileChooser

/**
 * Desktop [LibraryPicker] (AD-22): a directory chooser pre-seeded at the user's Music known
 * folder. Runs on the Swing EDT (Compose Desktop handlers run there), so the synchronous
 * callback is safe. The granted-tree walk lives in [DesktopLibraryScanner] (single source).
 */
class DesktopLibraryPicker(
    private val scanner: DesktopLibraryScanner,
    // Story 1.7 (W1): supplies the configured managed-folder name at grant time so the grant-time
    // scan excludes the app's own managed folder. Defaulted `{ null }` keeps prior constructors
    // (and existing callers/tests) compiling unchanged — `null` preserves the legacy full-tree walk.
    private val managedFolderNameProvider: () -> String? = { null },
) : LibraryPicker {
    override fun pickFolder(onResult: (FolderGrant?) -> Unit) {
        val chooser = JFileChooser().apply {
            dialogTitle = "Choose your music library folder"
            fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
            isAcceptAllFileFilterUsed = false
            val music = File(System.getProperty("user.home"), "Music")
            if (music.isDirectory) {
                currentDirectory = music
            }
        }
        val chosen = if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
            chooser.selectedFile
        } else {
            null
        }
        if (chosen == null) {
            onResult(null)
            return
        }
        val grant = FolderGrant(
            identifier = chosen.absolutePath,
            audioSources = scanner.scan(chosen.absolutePath, managedFolderNameProvider()),
        )
        onResult(grant)
    }

    override fun createManagedFolder(
        grant: FolderGrant,
        name: String,
        onResult: (FolderGrant?) -> Unit,
    ) {
        val managed = File(grant.identifier, name)
        val ok = managed.isDirectory || managed.mkdirs()
        if (!ok) {
            onResult(null)
            return
        }
        // AC-6: the full granted tree is indexed whether or not the managed folder was created.
        onResult(FolderGrant(identifier = grant.identifier, audioSources = grant.audioSources))
    }

    override fun renameManagedFolder(
        rootIdentifier: String,
        oldName: String,
        newName: String,
        onResult: (Boolean) -> Unit,
    ) {
        val outcome = runCatching {
            if (!File(rootIdentifier).isDirectory) {
                // The granted root itself is gone — a real failure, distinct from "the managed
                // folder subdirectory was never created" below.
                return@runCatching false
            }
            val oldDir = File(rootIdentifier, oldName)
            if (!oldDir.isDirectory) {
                // Never created (e.g. "Keep existing structure" in Story 1.2's GrantProposal) —
                // nothing to rename physically; the label-only update still proceeds.
                return@runCatching true
            }
            // Files.move (not File.renameTo): a plain boolean gives no failure reason and, on
            // Windows, silently fails rather than overwriting; Files.move throws a specific,
            // catchable exception (FileAlreadyExistsException on collision) instead.
            val newDir = File(rootIdentifier, newName)
            try {
                Files.move(oldDir.toPath(), newDir.toPath())
                true
            } catch (_: IOException) {
                false
            }
        }
        onResult(outcome.getOrDefault(false))
    }
}
