package com.ocbpautomixer.core.metadata

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ocbpautomixer.core.metadata.db.AppDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LibraryRepositoryTest {

    private fun createRepository(
        tagExtractor: TagExtractor = object : TagExtractor {
            override fun extract(source: AudioSource): TagReadResult = TagReadResult.Ok(
                TrackTags(
                    title = "Title of ${source.uri}",
                    artist = "Artist",
                    album = "Album",
                    genre = "Genre",
                    year = "2020",
                )
            )
        },
        fileNameResolver: (AudioSource) -> String? = { "${it.uri}.mp3" },
    ): LibraryRepository {
        val driver = inMemoryDriver()
        return LibraryRepository(AppDatabase(driver), tagExtractor, fileNameResolver)
    }

    private fun inMemoryDriver(): SqlDriver {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, java.util.Properties())
        AppDatabase.Schema.create(driver)
        return driver
    }

    private fun source(uri: String) = AudioSource.FilePath(uri = uri, path = uri)

    @Test
    fun `ingest indexes tracks and tags`() {
        val repository = createRepository()
        val result = repository.ingest(listOf(source("/music/a.mp3"), source("/music/b.mp3")))

        assertEquals(2, result.added)
        assertEquals(0, result.failed)
        assertEquals(2L, repository.count())
        val tracks = repository.list()
        assertEquals(2, tracks.size)
        val a = tracks.first { it.uri == "/music/a.mp3" }
        assertEquals("Title of /music/a.mp3", a.title)
        assertEquals("Artist", a.artist)
        assertEquals("Album", a.album)
        assertEquals("Genre", a.genre)
        assertEquals("2020", a.year)
    }

    @Test
    fun `re-ingesting the same uri is idempotent`() {
        val repository = createRepository()
        val first = repository.ingest(listOf(source("/music/a.mp3")))
        assertEquals(1, first.added)

        val second = repository.ingest(listOf(source("/music/a.mp3")))
        assertEquals(0, second.added)
        assertEquals(1, second.updated)
        assertEquals(1L, repository.count())
        assertEquals(1, repository.list().size)
    }

    @Test
    fun `unresolvable sources are counted as failed and skipped`() {
        val repository = createRepository(fileNameResolver = { null })
        val result = repository.ingest(listOf(source("/music/a.mp3")))

        assertEquals(1, result.failed)
        assertEquals(0L, repository.count())
    }

    @Test
    fun `title falls back to the file name without extension`() {
        val repository = createRepository(
            tagExtractor = object : TagExtractor {
                override fun extract(source: AudioSource): TagReadResult = TagReadResult.Ok(null)
            },
            fileNameResolver = { it.uri.substringAfterLast('/') },
        )
        repository.ingest(listOf(source("/music/My Track.mp3")))

        val track = repository.list().single()
        assertEquals("My Track.mp3", track.fileName)
        assertEquals("My Track", track.title)
        assertEquals(null, track.artist)
    }

    @Test
    fun `list is sorted by artist then title`() {
        val repository = createRepository(
            tagExtractor = object : TagExtractor {
                override fun extract(source: AudioSource): TagReadResult = TagReadResult.Ok(
                    TrackTags(title = source.uri.substringAfterLast('/'), artist = "Artist ${source.uri.substringAfterLast('/').first()}")
                )
            }
        )
        repository.ingest(
            listOf(
                source("/music/z2.mp3"),
                source("/music/a1.mp3"),
                source("/music/m3.mp3"),
            )
        )

        val tracks = repository.list()
        assertEquals("Artist a", tracks[0].artist)
        assertEquals("Artist m", tracks[1].artist)
        assertEquals("Artist z", tracks[2].artist)
        assertTrue(tracks.map { it.uri } == listOf("/music/a1.mp3", "/music/m3.mp3", "/music/z2.mp3"))
    }

    @Test
    fun `untagged tracks sort after tagged tracks`() {
        val repository = createRepository(
            tagExtractor = object : TagExtractor {
                override fun extract(source: AudioSource): TagReadResult =
                    if (source.uri.endsWith("tagged.mp3")) TagReadResult.Ok(TrackTags(title = "T", artist = "A"))
                    else TagReadResult.Ok(null)
            }
        )
        repository.ingest(
            listOf(
                source("/music/untagged1.mp3"),
                source("/music/tagged.mp3"),
                source("/music/untagged2.mp3"),
            )
        )

        val tracks = repository.list()
        assertEquals(listOf("/music/tagged.mp3", "/music/untagged1.mp3", "/music/untagged2.mp3"), tracks.map { it.uri })
    }

    @Test
    fun `re-ingest with null tags preserves previously stored tags`() {
        var current: ((AudioSource) -> TrackTags?) = {
            TrackTags(title = "T", artist = "A", album = "Al", genre = "G", year = "2020")
        }
        val repository = createRepository(
            tagExtractor = object : TagExtractor {
                override fun extract(source: AudioSource): TagReadResult = TagReadResult.Ok(current(source))
            }
        )
        repository.ingest(listOf(source("/music/a.mp3")))
        assertEquals("A", repository.list().single().artist)

        current = { null }
        repository.ingest(listOf(source("/music/a.mp3")))

        val track = repository.list().single()
        assertEquals("A", track.artist)
    }

    @Test
    fun `re-ingest refreshes stale file name and title`() {
        var current: ((AudioSource) -> TrackTags?) = { null }
        val repository = createRepository(
            tagExtractor = object : TagExtractor {
                override fun extract(source: AudioSource): TagReadResult = TagReadResult.Ok(current(source))
            },
            fileNameResolver = { it.uri.substringAfterLast('/') },
        )
        repository.ingest(listOf(source("/music/a.mp3")))
        assertEquals("a", repository.list().single().title)

        current = { TrackTags(title = "Better Title", artist = "A") }
        repository.ingest(listOf(source("/music/a.mp3")))

        val track = repository.list().single()
        assertEquals("Better Title", track.title)
        assertEquals("A", track.artist)
    }

    @Test
    fun `throwing extractor counts as failed and skips the track (AC-4 fail-closed)`() {
        val repository = createRepository(
            tagExtractor = object : TagExtractor {
                override fun extract(source: AudioSource): TagReadResult = throw RuntimeException("boom")
            },
            fileNameResolver = { it.uri.substringAfterLast('/') },
        )
        val result = repository.ingest(listOf(source("/music/a.mp3")))

        assertEquals(1, result.failed)
        assertEquals(0, result.added)
        assertEquals(0L, repository.count())
        assertTrue(repository.list().isEmpty())
    }

    @Test
    fun `a malformed tag read skips the row (AC-4)`() {
        val repository = createRepository(
            tagExtractor = object : TagExtractor {
                override fun extract(source: AudioSource): TagReadResult = TagReadResult.Malformed("corrupt tag")
            },
            fileNameResolver = { it.uri.substringAfterLast('/') },
        )
        val result = repository.ingest(listOf(source("/music/a.mp3")))

        assertEquals(1, result.failed)
        assertEquals(0, result.added)
        assertEquals(0L, repository.count())
        assertTrue(repository.list().isEmpty())
    }

    @Test
    fun `throwing name resolver counts as failed and skips the track`() {
        val repository = createRepository(fileNameResolver = { throw RuntimeException("boom") })
        val result = repository.ingest(listOf(source("/music/a.mp3")))

        assertEquals(1, result.failed)
        assertEquals(0L, repository.count())
    }

    // --- Story 1.5: unlinked folders, removed files and malformed tags (AC-1/2/3/4, AD-22) ---

    @Test
    fun `tombstoneSweep marks removed files missing and excludes them from list and count`() {
        val repository = createRepository()
        repository.ingest(listOf(source("/music/a.mp3"), source("/music/b.mp3")))
        assertEquals(2L, repository.count())

        val result = repository.tombstoneSweep("/music", present = listOf("/music/a.mp3"))

        assertEquals(1, result.tombstoned)
        assertEquals(0, result.restored)
        assertEquals(1L, repository.count())
        assertEquals(listOf("/music/a.mp3"), repository.list().map { it.uri })
        assertEquals(listOf("/music/a.mp3"), repository.list(LibraryFilter()).map { it.uri })
    }

    @Test
    fun `tombstoneSweep excludes tombstoned rows' tags from filter options`() {
        val repository = filteredRepository(
            mapOf(
                "/music/a.mp3" to TrackTags(title = "A", artist = "Art", genre = "Drum & Bass"),
                "/music/b.mp3" to TrackTags(title = "B", artist = "Bob", genre = "Dubstep"),
            )
        )
        repository.ingest(listOf(source("/music/a.mp3"), source("/music/b.mp3")))

        repository.tombstoneSweep("/music", present = listOf("/music/a.mp3"))

        assertEquals(listOf("Drum & Bass"), repository.filterOptions().genres)
    }

    @Test
    fun `tombstoneSweep restores rows that reappear`() {
        val repository = createRepository()
        repository.ingest(listOf(source("/music/a.mp3")))
        repository.tombstoneSweep("/music", present = emptyList())
        assertEquals(0L, repository.count())

        val result = repository.tombstoneSweep("/music", present = listOf("/music/a.mp3"))

        assertEquals(0, result.tombstoned)
        assertEquals(1, result.restored)
        assertEquals(1L, repository.count())
    }

    @Test
    fun `re-ingesting a tombstoned uri clears the missing flag`() {
        val repository = createRepository()
        repository.ingest(listOf(source("/music/a.mp3")))
        repository.tombstoneSweep("/music", present = emptyList())
        assertEquals(0L, repository.count())

        repository.ingest(listOf(source("/music/a.mp3")))

        assertEquals(1L, repository.count())
    }

    @Test
    fun `re-grant after a sweep is idempotent - no duplicate rows`() {
        val repository = createRepository()
        repository.ingest(listOf(source("/music/a.mp3"), source("/music/b.mp3")))
        repository.tombstoneSweep("/music", present = listOf("/music/a.mp3", "/music/b.mp3"))

        val second = repository.ingest(listOf(source("/music/a.mp3"), source("/music/b.mp3")))

        assertEquals(0, second.added)
        assertEquals(2, second.updated)
        assertEquals(2L, repository.count())
        assertEquals(2, repository.list().size)
    }

    // --- Story 1.6: configure the library folder (AC-3, rename reconciliation) ---

    @Test
    fun `renaming the managed folder tombstones old-URI rows and indexes the new ones`() {
        // Simulates App.kt's post-rename reconciliation (Task 4): a rename changes every URI
        // under the renamed folder (Android path-derived document IDs; desktop absolute paths).
        // Reusing ingest + tombstoneSweep (no new repository method) must tombstone the old rows
        // and index fresh rows for the same physical files under their new URIs.
        var current: ((AudioSource) -> TrackTags?) = {
            when (it.uri.substringAfterLast('/')) {
                "a.mp3" -> TrackTags(title = "A", artist = "Art", genre = "Drum & Bass")
                "b.mp3" -> TrackTags(title = "B", artist = "Bob", genre = "Dubstep")
                else -> null
            }
        }
        val repository = createRepository(
            tagExtractor = object : TagExtractor {
                override fun extract(source: AudioSource): TagReadResult = TagReadResult.Ok(current(source))
            }
        )
        repository.ingest(listOf(source("/music/OldName/a.mp3"), source("/music/OldName/b.mp3")))
        assertEquals(2L, repository.count())

        // "Rename" OldName -> NewName: the same physical files reappear under new URIs.
        repository.ingest(listOf(source("/music/NewName/a.mp3"), source("/music/NewName/b.mp3")))
        val sweep = repository.tombstoneSweep("/music", present = listOf("/music/NewName/a.mp3", "/music/NewName/b.mp3"))

        assertEquals(2, sweep.tombstoned, "the two pre-rename rows must be tombstoned")
        assertEquals(0, sweep.restored)
        assertEquals(2L, repository.count(), "only the two new-URI rows are visible")
        assertEquals(
            setOf("/music/NewName/a.mp3", "/music/NewName/b.mp3"),
            repository.list().map { it.uri }.toSet(),
        )
    }

    // --- Story 1.4: filtering by Genre/Artist/Album/Year + include-all (FR-1.2/1.3, AD-11) ---

    private fun filteredRepository(
        tagsByUri: Map<String, TrackTags?>,
    ): LibraryRepository = createRepository(
        tagExtractor = object : TagExtractor {
            override fun extract(source: AudioSource): TagReadResult = TagReadResult.Ok(tagsByUri[source.uri])
        },
    )

    @Test
    fun `filter narrows by album`() {
        val repository = filteredRepository(
            mapOf(
                "/music/a.mp3" to TrackTags(title = "A", artist = "Art", album = "1984", genre = "Drum & Bass"),
                "/music/b.mp3" to TrackTags(title = "B", artist = "Bob", album = "Other", genre = "Dubstep"),
            )
        )
        repository.ingest(listOf(source("/music/a.mp3"), source("/music/b.mp3")))

        val filtered = repository.list(LibraryFilter(album = "1984"))
        assertEquals(listOf("/music/a.mp3"), filtered.map { it.uri })
    }

    @Test
    fun `filter options keep non-ASCII case variants as separate chips`() {
        val repository = filteredRepository(
            mapOf(
                "/music/a.mp3" to TrackTags(title = "A", artist = "Art", genre = "\u00C9lectro"),
                "/music/b.mp3" to TrackTags(title = "B", artist = "Bob", genre = "\u00E9lectro"),
            )
        )
        repository.ingest(listOf(source("/music/a.mp3"), source("/music/b.mp3")))

        // SQLite NOCASE folds ASCII A-Z only (review P5), so these must stay separate chips and
        // each must match exactly its own rows — merging them would silently drop one.
        val options = repository.filterOptions()
        assertEquals(listOf("\u00C9lectro", "\u00E9lectro"), options.genres)
        assertEquals(listOf("/music/a.mp3"), repository.list(LibraryFilter(genre = "\u00C9lectro")).map { it.uri })
        assertEquals(listOf("/music/b.mp3"), repository.list(LibraryFilter(genre = "\u00E9lectro")).map { it.uri })
    }

    @Test
    fun `partial re-ingest merges tags without clobbering stored values`() {
        var current: ((AudioSource) -> TrackTags?) = {
            TrackTags(title = "T", artist = "A", album = "Al", genre = "G", year = "2020")
        }
        val repository = createRepository(
            tagExtractor = object : TagExtractor {
                override fun extract(source: AudioSource): TagReadResult = TagReadResult.Ok(current(source))
            }
        )
        repository.ingest(listOf(source("/music/a.mp3")))

        // Second read: only the title is readable; the other fields come back null. The merge
        // upsert (review P4) must keep the stored genre/artist/album/year instead of nulling them.
        current = { TrackTags(title = "New Title") }
        repository.ingest(listOf(source("/music/a.mp3")))

        val track = repository.list().single()
        assertEquals("New Title", track.title)
        assertEquals("A", track.artist)
        assertEquals("Al", track.album)
        assertEquals("G", track.genre)
        assertEquals("2020", track.year)
    }

    @Test
    fun `filter narrows by genre via SQL`() {
        val repository = filteredRepository(
            mapOf(
                "/music/a.mp3" to TrackTags(title = "A", artist = "Art", genre = "Drum & Bass"),
                "/music/b.mp3" to TrackTags(title = "B", artist = "Bob", genre = "Dubstep"),
            )
        )
        repository.ingest(listOf(source("/music/a.mp3"), source("/music/b.mp3")))

        val filtered = repository.list(LibraryFilter(genre = "Drum & Bass"))
        assertEquals(listOf("/music/a.mp3"), filtered.map { it.uri })
    }

    @Test
    fun `filters combine as AND across dimensions`() {
        val repository = filteredRepository(
            mapOf(
                "/music/a.mp3" to TrackTags(title = "A", artist = "Alix Perez", album = "1984", genre = "Drum & Bass", year = "2020"),
                "/music/b.mp3" to TrackTags(title = "B", artist = "Distance", album = "1984", genre = "Dubstep", year = "2020"),
                "/music/c.mp3" to TrackTags(title = "C", artist = "Alix Perez", album = "Other", genre = "Drum & Bass", year = "2020"),
            )
        )
        repository.ingest(listOf(source("/music/a.mp3"), source("/music/b.mp3"), source("/music/c.mp3")))

        val filtered = repository.list(LibraryFilter(genre = "Drum & Bass", artist = "Alix Perez"))
        assertEquals(listOf("/music/a.mp3", "/music/c.mp3"), filtered.map { it.uri })

        val narrowed = repository.list(LibraryFilter(genre = "Drum & Bass", artist = "Alix Perez", year = "2020"))
        assertEquals(listOf("/music/a.mp3", "/music/c.mp3"), narrowed.map { it.uri })
    }

    @Test
    fun `genre matching is case-insensitive`() {
        val repository = filteredRepository(
            mapOf(
                "/music/a.mp3" to TrackTags(title = "A", artist = "Art", genre = "Drum & Bass"),
                "/music/b.mp3" to TrackTags(title = "B", artist = "Bob", genre = "drum & bass"),
                "/music/c.mp3" to TrackTags(title = "C", artist = "Cat", genre = "Dubstep"),
            )
        )
        repository.ingest(listOf(source("/music/a.mp3"), source("/music/b.mp3"), source("/music/c.mp3")))

        val filtered = repository.list(LibraryFilter(genre = "DRUM & BASS"))
        assertEquals(setOf("/music/a.mp3", "/music/b.mp3"), filtered.map { it.uri }.toSet())
    }

    @Test
    fun `include-all empty filter returns the full list`() {
        val repository = filteredRepository(
            mapOf(
                "/music/a.mp3" to TrackTags(title = "A", artist = "Art", genre = "Drum & Bass"),
                "/music/b.mp3" to TrackTags(title = "B", artist = "Bob", genre = "Dubstep"),
            )
        )
        repository.ingest(listOf(source("/music/a.mp3"), source("/music/b.mp3")))

        assertEquals(repository.list(), repository.list(LibraryFilter()))
        assertEquals(2, repository.list(LibraryFilter()).size)
    }

    @Test
    fun `a filter with no matches returns an empty list`() {
        val repository = filteredRepository(
            mapOf(
                "/music/a.mp3" to TrackTags(title = "A", artist = "Art", genre = "Drum & Bass"),
                "/music/b.mp3" to TrackTags(title = "B", artist = "Bob", genre = "Dubstep"),
            )
        )
        repository.ingest(listOf(source("/music/a.mp3"), source("/music/b.mp3")))

        assertTrue(repository.list(LibraryFilter(genre = "Techno")).isEmpty())
        assertTrue(repository.list(LibraryFilter(genre = "Drum & Bass", artist = "Bob")).isEmpty())
    }

    @Test
    fun `untagged tracks are excluded by an active dimension filter but present under include-all`() {
        val repository = filteredRepository(
            mapOf(
                "/music/tagged.mp3" to TrackTags(title = "T", artist = "Art", genre = "Drum & Bass"),
                "/music/untagged.mp3" to null,
            )
        )
        repository.ingest(listOf(source("/music/tagged.mp3"), source("/music/untagged.mp3")))

        assertEquals(listOf("/music/tagged.mp3"), repository.list(LibraryFilter(genre = "Drum & Bass")).map { it.uri })
        assertEquals(2, repository.list(LibraryFilter()).size)
    }

    @Test
    fun `filter options are distinct, sorted, non-blank, and case-insensitively deduped`() {
        val repository = filteredRepository(
            mapOf(
                "/music/a.mp3" to TrackTags(title = "A", artist = "zebra", album = "Zulu", genre = "Drum & Bass", year = "2020"),
                "/music/b.mp3" to TrackTags(title = "B", artist = "Alpha", album = "First", genre = "drum & bass", year = "2018"),
                "/music/c.mp3" to TrackTags(title = "C", artist = "Alpha", album = "First", genre = "Dubstep", year = "2018"),
            )
        )
        repository.ingest(listOf(source("/music/a.mp3"), source("/music/b.mp3"), source("/music/c.mp3")))

        val options = repository.filterOptions()
        assertEquals(listOf("Drum & Bass", "Dubstep"), options.genres)
        assertEquals(listOf("Alpha", "zebra"), options.artists)
        assertEquals(listOf("First", "Zulu"), options.albums)
        assertEquals(listOf("2018", "2020"), options.years)
    }

    @Test
    fun `filter toggle selects and deselects per dimension`() {
        val filter = LibraryFilter()
        val selected = filter.toggled(FilterDimension.Genre, "Dubstep")
        assertEquals(LibraryFilter(genre = "Dubstep"), selected)
        assertTrue(selected.isActive)
        assertEquals(listOf("Genre: Dubstep"), selected.activeLabels)
        assertEquals("Dubstep", selected.valueFor(FilterDimension.Genre))
        assertEquals(LibraryFilter(), selected.toggled(FilterDimension.Genre, "Dubstep"))
        assertEquals(LibraryFilter(), selected.cleared())
    }
}
