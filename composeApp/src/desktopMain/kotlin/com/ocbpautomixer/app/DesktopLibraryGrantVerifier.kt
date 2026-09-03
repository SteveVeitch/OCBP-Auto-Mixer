package com.ocbpautomixer.app

import com.ocbpautomixer.core.metadata.AudioSource
import java.io.File

private val AUDIO_EXTENSIONS = setOf("mp3", "wav")

/** Desktop [LibraryGrantVerifier] (AC-1, AD-22): the granted root is reachable iff the directory exists. */
class DesktopLibraryGrantVerifier : LibraryGrantVerifier {
    override fun verify(identifier: String): Boolean = File(identifier).isDirectory
}

/** Desktop [LibraryScanner] (AD-22): walks a local directory for audio files. */
class DesktopLibraryScanner : LibraryScanner {
    override fun scan(identifier: String, managedFolderName: String?): List<AudioSource> =
        enumerateAudioFiles(File(identifier), managedFolderName)
}

// Story 1.7 (W1): explicit recursion (not `walkTopDown().filter{}`) so the app's own managed
// folder is pruned as a whole subtree BEFORE its children are walked — dropping a directory from a
// `walkTopDown()` Sequence only removes that one File from the emitted stream and does NOT stop the
// iterator from descending into and emitting its children. The branch below never recurses into a
// managed directory, which is the only way to guarantee its copies are never indexed (mirrors the
// Android `enumerateAudioFiles` recursion exactly, keeping the two target walks symmetric — NFR-1).
private fun enumerateAudioFiles(root: File, managedFolderName: String?): List<AudioSource.FilePath> {
    if (!root.isDirectory) return emptyList()
    val result = mutableListOf<AudioSource.FilePath>()
    for (child in root.listFiles() ?: emptyArray()) {
        when {
            child.isDirectory ->
                if (managedFolderName != null && child.name == managedFolderName) {
                    // The app's own managed folder — never walked into, copies not indexed.
                } else {
                    result += enumerateAudioFiles(child, managedFolderName)
                }
            child.isFile && child.extension.lowercase() in AUDIO_EXTENSIONS ->
                result += AudioSource.FilePath(uri = child.absolutePath, path = child.absolutePath)
        }
    }
    return result
}
