package com.ocbpautomixer.core.metadata

import com.ocbpautomixer.core.metadata.db.AppDatabase

/** A track row joined with its tags, as returned by [LibraryRepository.list]. [missing] carries
 *  the AD-22 tombstone flag (`selectById` only — the browse queries filter missing rows out, so
 *  a listed track is never missing; a getById'd row may be). */
data class LibraryTrack(
    val id: Long,
    val uri: String,
    val fileName: String,
    val title: String,
    val genre: String?,
    val artist: String?,
    val album: String?,
    val year: String?,
    val missing: Boolean = false,
)

/** Outcome of an ingest pass. */
data class IngestResult(
    val added: Int,
    val updated: Int,
    val failed: Int,
) {
    val total: Int get() = added + updated + failed
}

/** Outcome of an open-time tombstone sweep (AC-3, AD-22). */
data class TombstoneSweepResult(
    val tombstoned: Int,
    val restored: Int,
)

/**
 * Pure metadata layer (AD-11): indexes audio sources into the `tracks`/`tags` tables.
 * Resolves nothing platform-specific itself — [sourceFileName] and [TagExtractor] are injected
 * seams supplied by the platform source sets. Ingest is idempotent on `uri`.
 */
class LibraryRepository(
    private val database: AppDatabase,
    private val tagExtractor: TagExtractor,
    private val sourceFileName: (AudioSource) -> String?,
) {
    fun ingest(sources: List<AudioSource>): IngestResult {
        var added = 0
        var updated = 0
        var failed = 0
        // Phase 1 — resolve file names + tags OUTSIDE the transaction: per-source file I/O
        // (ContentResolver copies, jaudiotagger parses) must not hold the SQLite write lock,
        // and a single bad source must not roll back the whole batch.
        val prepared = sources.mapNotNull { source ->
            val fileName = runCatching { sourceFileName(source) }.getOrNull()
            if (fileName.isNullOrBlank()) {
                failed += 1
                null
            } else {
                val tags = try {
                    tagExtractor.extract(source)
                } catch (t: Throwable) {
                    failed += 1
                    null
                }
                // AC-4 fail-closed: a Malformed/hostile tag read skips the row entirely — never a
                // crash, never an indexed row for garbage. A clean no-tags file (Ok(null)) still
                // indexes with the filename-fallback title.
                when (tags) {
                    is TagReadResult.Ok -> source to (fileName to tags.tags)
                    is TagReadResult.Malformed -> {
                        failed += 1
                        null
                    }
                    null -> null
                }
            }
        }
        // Phase 2 — DB writes in one transaction.
        database.transaction {
            for ((source, meta) in prepared) {
                val (fileName, tags) = meta
                val title = tags?.title?.takeIf { it.isNotBlank() } ?: fileName.withoutExtension()
                val insertResult = database.tracksQueries.insertOrIgnore(
                    uri = source.uri,
                    file_name = fileName,
                    title = title,
                )
                if (insertResult.value == 0L) {
                    updated += 1
                    // Row already existed — refresh stale meta (transient tag reads must not
                    // destroy previously stored good tags: only overwrite tags when non-null).
                    database.tracksQueries.updateMeta(
                        uri = source.uri,
                        file_name = fileName,
                        title = title,
                    )
                } else {
                    added += 1
                }
                val trackId = database.tracksQueries.trackIdByUri(source.uri).executeAsOne()
                if (tags != null) {
                    // Merge upsert: a partial re-read (some tag fields null) preserves the previously
                    // stored values for the missing fields instead of clobbering them (review P4).
                    database.tagsQueries.insertOrReplaceMerging(
                        track_id = trackId,
                        genre = tags.genre,
                        artist = tags.artist,
                        album = tags.album,
                        year = tags.year,
                    )
                }
            }
        }
        return IngestResult(added = added, updated = updated, failed = failed)
    }

    fun count(): Long = database.tracksQueries.count().executeAsOne()

    /** Story 3.6: look up a single track by primary key — for force-track override (AD-6). */
    fun getById(id: Long): LibraryTrack? = database.tracksQueries.selectById(id).executeAsOneOrNull()?.toLibraryTrack()

    /**
     * Open-time sweep (AC-3, AD-22): rows under [rootIdentifier] that are no longer present on disk
     * are tombstoned (kept, flagged `missing`) — never deleted mid-session; rows that have come
     * back are unflagged so re-appearing files are listed again. The [present] URIs come from the
     * platform scan seam (resolved on demand, never plain paths). Prefix matching is done in Kotlin
     * (`String.startsWith` + a path-boundary check, never SQL `LIKE`, which treats the literal
     * `%`/`_` characters in SAF tree URIs as wildcards).
     */
    fun tombstoneSweep(rootIdentifier: String, present: Collection<String>): TombstoneSweepResult {
        val presentSet = present.toHashSet()
        var tombstoned = 0
        var restored = 0
        val rows = database.tracksQueries.allUrisWithMissingFlag().executeAsList()
            .filter { it.uri.isUnderRoot(rootIdentifier) }
        database.transaction {
            for (row in rows) {
                val isMissing = row.missing != 0L
                when {
                    row.uri !in presentSet && !isMissing -> {
                        database.tracksQueries.markMissing(row.uri)
                        tombstoned += 1
                    }
                    row.uri in presentSet && isMissing -> {
                        database.tracksQueries.unmarkMissing(row.uri)
                        restored += 1
                    }
                }
            }
        }
        return TombstoneSweepResult(tombstoned = tombstoned, restored = restored)
    }

    fun list(): List<LibraryTrack> = list(LibraryFilter())

    /** Plain-SQL filtered list (AD-11): include-all when the filter is inactive, AND across active dimensions. */
    fun list(filter: LibraryFilter): List<LibraryTrack> {
        if (!filter.isActive) {
            return database.tracksQueries.selectAll().executeAsList().map { it.toLibraryTrack() }
        }
        return database.tracksQueries.selectFiltered(
            genre = filter.genre,
            artist = filter.artist,
            album = filter.album,
            year = filter.year,
        ).executeAsList().map { it.toLibraryTrack() }
    }

    /** Distinct tag values present in the library, one list per dimension — the filter-chip options. */
    fun filterOptions(): LibraryFilterOptions = LibraryFilterOptions(
        genres = database.tagsQueries.distinctGenres().executeAsList().dedupeCaseInsensitive(),
        artists = database.tagsQueries.distinctArtists().executeAsList().dedupeCaseInsensitive(),
        albums = database.tagsQueries.distinctAlbums().executeAsList().dedupeCaseInsensitive(),
        years = database.tagsQueries.distinctYears().executeAsList().dedupeCaseInsensitive(),
    )

    private fun SelectFiltered.toLibraryTrack() = LibraryTrack(
        id = id,
        uri = uri,
        fileName = file_name,
        title = title,
        genre = genre,
        artist = artist,
        album = album,
        year = year,
    )

    private fun SelectAll.toLibraryTrack() = LibraryTrack(
        id = id,
        uri = uri,
        fileName = file_name,
        title = title,
        genre = genre,
        artist = artist,
        album = album,
        year = year,
    )

    private fun SelectById.toLibraryTrack() = LibraryTrack(
        id = id,
        uri = uri,
        fileName = file_name,
        title = title,
        missing = missing != 0L,
        genre = genre,
        artist = artist,
        album = album,
        year = year,
    )

    /**
     * SQLite `DISTINCT` is case-sensitive and `COLLATE NOCASE` folds ASCII `A-Z` only — fold the
     * same way so a chip key exactly matches what the SQL comparison can match (review P5).
     * `lowercase()` is Unicode + locale-dependent: it would merge `Électro`/`électro` into one chip
     * that the ASCII-only NOCASE comparison could only partially satisfy, silently dropping rows.
     * Non-ASCII case variants stay separate chips, each matching exactly its rows.
     */
    private fun List<String>.dedupeCaseInsensitive(): List<String> {
        val seen = mutableSetOf<String>()
        return filter { seen.add(it.asciiFoldCase()) }
    }

    private fun String.asciiFoldCase(): String {
        val builder = StringBuilder(length)
        for (c in this) builder.append(if (c in 'A'..'Z') c + 32 else c)
        return builder.toString()
    }

    private fun String.withoutExtension(): String {
        val dot = lastIndexOf('.')
        return if (dot > 0) substring(0, dot) else this
    }

    /**
     * Exact-prefix match with a path-boundary guard (review, Story 1.5): `.../Music` must not match
     * `.../MusicBackup/track.mp3` merely because the string starts the same way — the character
     * immediately after the prefix must be a path separator, or the URI must equal the root exactly.
     */
    private fun String.isUnderRoot(root: String): Boolean {
        if (this == root) return true
        if (!startsWith(root)) return false
        return when (getOrNull(root.length)) {
            '/', '\\', '?' -> true // handle content URIs where root ends with path and query follows? better check
            else -> false
        }
    }
}
