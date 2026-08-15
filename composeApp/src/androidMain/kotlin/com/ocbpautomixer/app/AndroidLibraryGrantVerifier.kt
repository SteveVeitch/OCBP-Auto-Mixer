package com.ocbpautomixer.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.ocbpautomixer.core.metadata.AudioSource

private val AUDIO_EXTENSIONS = setOf("mp3", "wav")

/**
 * SAF-based [LibraryGrantVerifier] (AC-1, AD-22): the tree document's existence is what actually
 * determines aliveness. The permission re-apply below is a best-effort step, not a recovery
 * mechanism — `takePersistableUriPermission` cannot resurrect a grant with no live `Intent`-borne
 * permission behind it, so it will typically throw in exactly the "dead grant" scenario this
 * verifier exists for (review, Story 1.5: confirmed this branch is a no-op for that case). Either
 * outcome (throw or success) means the grant is dead or alive on its own merits, respectively — a
 * `SecurityException` here or a deleted tree both mean the grant is dead; the caller flags it for
 * re-grant, never silently drops it.
 */
class AndroidLibraryGrantVerifier(private val context: Context) : LibraryGrantVerifier {
    override fun verify(identifier: String): Boolean {
        val uri = runCatching { Uri.parse(identifier) }.getOrNull() ?: return false
        val alreadyGranted = context.contentResolver.persistedUriPermissions.any { it.uri == uri }
        if (!alreadyGranted) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }.getOrElse { return false }
        }
        val tree = DocumentFile.fromTreeUri(context, uri)
        return tree?.exists() == true && tree.isDirectory
    }
}

/** SAF-based [LibraryScanner] (AD-22): walks a granted tree for audio files, content:// resolved on demand. */
class AndroidLibraryScanner(private val context: Context) : LibraryScanner {
    override fun scan(identifier: String): List<AudioSource> {
        val uri = runCatching { Uri.parse(identifier) }.getOrNull() ?: return emptyList()
        return enumerateAudioFiles(DocumentFile.fromTreeUri(context, uri))
    }
}

private fun enumerateAudioFiles(root: DocumentFile?): List<AudioSource.ContentUri> {
    if (root == null || !root.exists() || !root.isDirectory) return emptyList()
    val result = mutableListOf<AudioSource.ContentUri>()
    for (child in root.listFiles()) {
        when {
            child.isDirectory -> result += enumerateAudioFiles(child)
            child.isFile && child.name?.substringAfterLast('.', "")?.lowercase() in AUDIO_EXTENSIONS ->
                result += AudioSource.ContentUri(child.uri.toString())
        }
    }
    return result
}
