package com.ocbpautomixer.core.metadata

import kotlinx.serialization.Serializable

/** The four tag dimensions a track can be filtered by (FR-1.2). */
enum class FilterDimension(val label: String) {
    Genre("Genre"),
    Artist("Artist"),
    Album("Album"),
    Year("Year"),
}

/**
 * Four-dimension tag filter (AD-11): all values null = include-all (FR-1.3). Chips combine as AND
 * across dimensions; a track has exactly one value per dimension, so per-dimension it is
 * single-select. Pure value object. Marked [Serializable] so the active filter survives across
 * app restarts via `LibraryConfig.activeFilter` (Story 4.1 review — a config-layer channel, not
 * the frozen Story 3.7 session schema; session persistence is Story 4.1).
 */
@Serializable
data class LibraryFilter(
    val genre: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val year: String? = null,
) {
    val isActive: Boolean
        get() = listOfNotNull(genre, artist, album, year).isNotEmpty()

    /** The active dimensions' "Dimension: value" labels, for the empty-results message (UX-DR24). */
    val activeLabels: List<String>
        get() = buildList {
            genre?.let { add("Genre: $it") }
            artist?.let { add("Artist: $it") }
            album?.let { add("Album: $it") }
            year?.let { add("Year: $it") }
        }

    fun cleared(): LibraryFilter = LibraryFilter()

    /** Single-select per dimension: selecting the already-selected value deselects it. */
    fun toggled(dimension: FilterDimension, value: String): LibraryFilter = when (dimension) {
        FilterDimension.Genre -> copy(genre = if (genre == value) null else value)
        FilterDimension.Artist -> copy(artist = if (artist == value) null else value)
        FilterDimension.Album -> copy(album = if (album == value) null else value)
        FilterDimension.Year -> copy(year = if (year == value) null else value)
    }

    fun valueFor(dimension: FilterDimension): String? = when (dimension) {
        FilterDimension.Genre -> genre
        FilterDimension.Artist -> artist
        FilterDimension.Album -> album
        FilterDimension.Year -> year
    }
}

/** Distinct tag values present in the library, one list per dimension — the filter-chip options. */
data class LibraryFilterOptions(
    val genres: List<String> = emptyList(),
    val artists: List<String> = emptyList(),
    val albums: List<String> = emptyList(),
    val years: List<String> = emptyList(),
) {
    fun valuesFor(dimension: FilterDimension): List<String> = when (dimension) {
        FilterDimension.Genre -> genres
        FilterDimension.Artist -> artists
        FilterDimension.Album -> albums
        FilterDimension.Year -> years
    }
}
