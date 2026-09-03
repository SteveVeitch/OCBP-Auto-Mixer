package com.ocbpautomixer.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.documentfile.provider.DocumentFile
import com.ocbpautomixer.core.metadata.AudioSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Process-wide registry for the in-flight SAF picker callback. Kept outside the composition so an
 * activity recreation while the picker is open does not drop the user's grant; the request id is
 * saved via [rememberSaveable] and survives recreation in the same process.
 */
private object PendingPickRegistry {
    private var nextId = 0L
    private val callbacks = mutableMapOf<Long, (FolderGrant?) -> Unit>()

    fun register(callback: (FolderGrant?) -> Unit): Long {
        val id = ++nextId
        callbacks[id] = callback
        return id
    }

    fun consume(id: Long): ((FolderGrant?) -> Unit)? = callbacks.remove(id)
}

/**
 * SAF-based [LibraryPicker] (AD-22): opens the tree picker, takes the persistable URI
 * permission, and walks the granted tree for audio files. The created managed folder is a
 * child of the granted tree, so it inherits the grant.
 */
@Composable
fun rememberAndroidLibraryPicker(
    context: Context,
    scanner: AndroidLibraryScanner,
    // Story 1.7 (W1): supplies the configured managed-folder name at grant time so the grant-time
    // scan excludes the app's own managed folder. Defaulted `{ null }` keeps prior callers (and any
    // tests/composition without a config store) compiling unchanged — `null` preserves the legacy
    // full-tree walk.
    managedFolderName: () -> String? = { null },
): LibraryPicker {
    val scope = rememberCoroutineScope()
    var pendingPickId by rememberSaveable { mutableStateOf(0L) }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        val callback = PendingPickRegistry.consume(pendingPickId)
        if (callback == null) return@rememberLauncherForActivityResult
        if (treeUri == null) {
            callback(null)
            return@rememberLauncherForActivityResult
        }
        try {
            context.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        } catch (_: SecurityException) {
            // Grant unavailable — enumerate what we can in-session; a dead grant is flagged at
            // restore/open by AndroidLibraryGrantVerifier (Story 1.5, AC-1).
        }
        val identifier = treeUri.toString()
        scope.launch(Dispatchers.IO) {
            val sources = scanner.scan(identifier, managedFolderName())
            val grant = FolderGrant(identifier, sources)
            scope.launch(Dispatchers.Main) { callback(grant) }
        }
    }

    return object : LibraryPicker {
        override fun pickFolder(onResult: (FolderGrant?) -> Unit) {
            pendingPickId = PendingPickRegistry.register(onResult)
            launcher.launch(null)
        }

        override fun createManagedFolder(
            grant: FolderGrant,
            name: String,
            onResult: (FolderGrant?) -> Unit,
        ) {
            val treeUri = Uri.parse(grant.identifier)
            val root = DocumentFile.fromTreeUri(context, treeUri)
            val created = root?.createDirectory(name)
            if (created == null) {
                onResult(null)
                return
            }
            // AC-6: the full granted tree is indexed whether or not the managed folder was created.
            onResult(FolderGrant(grant.identifier, grant.audioSources))
        }

        override fun renameManagedFolder(
            rootIdentifier: String,
            oldName: String,
            newName: String,
            onResult: (Boolean) -> Unit,
        ) {
            // review, Story 1.6: DocumentsContract.renameDocument (which DocumentFile.renameTo
            // wraps) was added in API 21 (verified against the official Android API reference) —
            // this project's minSdk is 23, already above that floor, so no version guard is
            // needed here at all. (An earlier revision of this code incorrectly gated on API 24,
            // which would have silently skipped the physical rename on every API-23 device.)
            val outcome = runCatching {
                val treeUri = Uri.parse(rootIdentifier)
                val root = DocumentFile.fromTreeUri(context, treeUri)
                if (root == null || !root.isDirectory) {
                    // The granted root itself is unresolvable/dead — a real failure, distinct
                    // from "the managed folder subdirectory was never created" below.
                    return@runCatching false
                }
                val existing = root.findFile(oldName)
                if (existing == null) {
                    // Never created (e.g. "Keep existing structure" in Story 1.2's GrantProposal)
                    // — nothing to rename physically; the label-only update still proceeds.
                    return@runCatching true
                }
                existing.renameTo(newName)
            }
            onResult(outcome.getOrDefault(false))
        }
    }
}

/** Resolves a display file name for a `content://` source via [ContentResolver] (AD-22). */
fun resolveFileName(context: Context, source: AudioSource): String? = when (source) {
    is AudioSource.ContentUri -> {
        val uri = runCatching { Uri.parse(source.uri) }.getOrNull() ?: return null
        runCatching {
            context.contentResolver.query(
                uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
    }
    is AudioSource.FilePath -> null
}
