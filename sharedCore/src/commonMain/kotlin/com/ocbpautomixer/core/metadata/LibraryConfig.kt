package com.ocbpautomixer.core.metadata

import kotlinx.serialization.Serializable

/** Managed library folder name proposed during ingest (configurable default). */
const val DEFAULT_MANAGED_FOLDER_NAME = "OCBP Auto Mixer Files"

/** SQLite database file name used by platform drivers. */
const val DEFAULT_DATABASE_NAME = "ocbp_auto_mixer.db"

/**
 * Library configuration persisted via kotlinx.serialization (AD-12). [managedFolderName] is the
 * user-chosen (or default) label for the managed folder — viewable and editable in Settings
 * (Story 1.6, AC-1/AC-4); it stays in sync with the on-disk folder name whenever a rename
 * succeeds (the managed folder is always re-derivable as [libraryRootUri] + [managedFolderName],
 * so no separate persisted identifier is needed for it). [libraryGrantBroken] flags a
 * dead/revoked grant at restore/open (AC-1, AD-22) so the UI can surface the re-grant prompt —
 * a saved JSON without the field deserializes as false (default). [activeFilter] is the user's
 * last active library filter, persisted across restarts via this config layer (Story 4.1 review
 * decision D3 — the frozen `SessionSnapshot` schema has no filter carrier, so the config layer
 * carries it; a saved JSON without the field deserializes as the empty include-all filter).
 */
@Serializable
data class LibraryConfig(
    val managedFolderName: String = DEFAULT_MANAGED_FOLDER_NAME,
    val libraryRootUri: String? = null,
    val libraryGrantBroken: Boolean = false,
    val activeFilter: LibraryFilter = LibraryFilter(),
)
