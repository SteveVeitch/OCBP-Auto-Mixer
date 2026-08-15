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
    override fun scan(identifier: String): List<AudioSource> = enumerateAudioFiles(File(identifier))
}

private fun enumerateAudioFiles(root: File): List<AudioSource.FilePath> =
    root.walkTopDown()
        .filter { it.isFile && it.extension.lowercase() in AUDIO_EXTENSIONS }
        .map { AudioSource.FilePath(uri = it.absolutePath, path = it.absolutePath) }
        .toList()
