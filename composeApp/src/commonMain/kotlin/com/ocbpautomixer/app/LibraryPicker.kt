package com.ocbpautomixer.app

import com.ocbpautomixer.core.metadata.AudioSource

/** A granted library folder and the audio files found under it (FR-1.1). */
data class FolderGrant(
    /** Stable identifier of the granted root — `content://` tree URI on Android, absolute path on desktop (AD-22). */
    val identifier: String,
    val audioSources: List<AudioSource>,
)

/**
 * Platform seam for the folder-grant flow (AD-22). Android implements it over the SAF tree
 * picker + `takePersistableUriPermission`; desktop over a directory chooser. Callbacks run on
 * the UI thread; `null` result means the user cancelled.
 */
interface LibraryPicker {
    fun pickFolder(onResult: (FolderGrant?) -> Unit)

    /** Create a managed folder named [name] inside [grant]. The returned grant still covers the full granted root (AC-6), or null on failure. */
    @Deprecated("Managed folder creation disabled; the app now indexes granted folders as-is.")
    fun createManagedFolder(grant: FolderGrant, name: String, onResult: (FolderGrant?) -> Unit)

    /**
     * Rename the managed folder from [oldName] to [newName] under the granted root
     * [rootIdentifier] (AC-3, Story 1.6). If the granted root itself is unresolvable/dead, or the
     * physical rename is attempted and fails (name collision, permission, or an unsupported
     * platform path), implementations report `false` — callers keep the previous stored name. If
     * the managed folder doesn't exist on disk (e.g. the user chose "Keep existing structure" and
     * no managed folder was ever created), there is nothing to rename physically — implementations
     * report `true` (label-only update still proceeds).
     *
     * Blocking; callers are responsible for invoking this off the UI thread. **Contract:**
     * [onResult] MUST be invoked synchronously, before this function returns — callers rely on
     * this (see `App.kt`'s `applyManagedFolderRename`, which reads a captured `var` immediately
     * after calling this). A future implementation that needs genuine asynchrony (e.g. a
     * multi-step SAF operation) would have to change this contract explicitly, not just its body.
     */
    fun renameManagedFolder(rootIdentifier: String, oldName: String, newName: String, onResult: (Boolean) -> Unit)
}

/** Platform seam resolving a display file name for an [AudioSource] (ContentResolver / filesystem). */
fun interface FileNameResolver {
    fun resolve(source: AudioSource): String?
}

/**
 * Platform seam verifying a persisted grant root is still reachable (AC-1, AD-22, Story 1.5).
 * Android re-applies the persistable URI permission and checks the tree document exists; desktop
 * checks the directory. Called at restore/open to set the `libraryGrantBroken` flag.
 */
fun interface LibraryGrantVerifier {
    /** True when [identifier] (SAF tree URI / absolute path) still resolves to an existing directory. */
    fun verify(identifier: String): Boolean
}

/**
 * Platform seam listing the audio files under a granted root (AD-22) — reused by the open-time
 * tombstone sweep so the walk lives in one place per target instead of duplicated in the pickers.
 *
 * Story 1.7 (W1): the app's own managed folder ([managedFolderName], e.g. "OCBP Auto Mixer Files")
 * is a child of the granted tree whose copies must NOT be indexed as separate tracks. Scanners
 * exclude a directory whose name equals the configured [managedFolderName] during the walk. The
 * managed-folder argument is additive: the single-argument [scan] overload preserves the original
 * full-tree behavior for callers/tests that don't pass a name. (A regular interface, not a
 * `fun interface` — functional-interface abstract methods cannot declare default parameter values,
 * and there are no SAM-lambda call sites for this seam.)
 */
interface LibraryScanner {
    /** Scan under [identifier], stopping the walk short of a directory named [managedFolderName] (may be null = full tree). */
    fun scan(identifier: String, managedFolderName: String?): List<AudioSource>

    /** Legacy full-tree scan (managed-folder exclusion not applied). */
    fun scan(identifier: String): List<AudioSource> = scan(identifier, null)
}
