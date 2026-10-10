package com.ocbpautomixer.core.metadata

import kotlinx.serialization.Serializable

/** Managed library folder name proposed during ingest (configurable default). */
const val DEFAULT_MANAGED_FOLDER_NAME = "OCBP Auto Mixer Files"

/** SQLite database file name used by platform drivers. */
const val DEFAULT_DATABASE_NAME = "ocbp_auto_mixer.db"

/**
 * The BPM band the app searches within and corrects detected/tagged BPM values into (Story 2.23,
 * FR-1.4/FR-3.1) — the user-facing "BPM analysis range" selection in Settings. [minBpm]/[maxBpm]
 * carry the band's inclusive bounds (used to bound [com.ocbpautomixer.core.analysis.Analyzer]'s
 * search and to fold out-of-range values back inside); [label] is the Settings chip text.
 */
enum class AnalysisRange(val minBpm: Float, val maxBpm: Float, val label: String) {
    RANGE_0_100(0f, 100f, "0-100"),
    RANGE_80_180(80f, 180f, "80-180"),
    RANGE_100_200(100f, 200f, "100-200"),
}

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
 * [analysisRange] is the user's last selected BPM analysis range (Story 2.23), applied on the
 * next detection/correction pass — a saved JSON without the field deserializes as
 * [AnalysisRange.RANGE_80_180] (the default; matches [activeFilter]'s and [libraryGrantBroken]'s
 * back-compat-deserialization convention).
 */
@Serializable
data class LibraryConfig(
    val managedFolderName: String = DEFAULT_MANAGED_FOLDER_NAME,
    val libraryRootUri: String? = null,
    val libraryGrantBroken: Boolean = false,
    val activeFilter: LibraryFilter = LibraryFilter(),
    val analysisRange: AnalysisRange = AnalysisRange.RANGE_80_180,
    /**
     * Story 5.9 (AC-4): the user's chosen app theme. Defaults to [ThemePreference.DARK] so
     * existing persisted config files (without this field) deserialise cleanly, preserving the
     * original dark appearance with no migration.
     */
    val themePreference: ThemePreference = ThemePreference.DARK,
)
