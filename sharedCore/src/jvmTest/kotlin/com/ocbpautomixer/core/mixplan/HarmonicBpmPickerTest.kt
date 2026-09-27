package com.ocbpautomixer.core.mixplan

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ocbpautomixer.core.metadata.AnalysisRepository
import com.ocbpautomixer.core.metadata.AudioSource
import com.ocbpautomixer.core.metadata.LibraryFilter
import com.ocbpautomixer.core.metadata.LibraryRepository
import com.ocbpautomixer.core.metadata.NoRepeatPoolRepository
import com.ocbpautomixer.core.metadata.TagExtractor
import com.ocbpautomixer.core.metadata.TagReadResult
import com.ocbpautomixer.core.metadata.TrackTags
import com.ocbpautomixer.core.metadata.db.AppDatabase
import com.ocbpautomixer.core.analysis.AnalysisResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Story 3.1 (Tasks 3-6): `HarmonicBpmPicker` - the harmonic + BPM next-track picker (FR-3.3).
 *
 * Builds a real `LibraryRepository`/`AnalysisRepository`/`NoRepeatPoolRepository`/
 * `MixPlanRepository` all against ONE shared in-memory `AppDatabase` (matching this codebase's
 * established `kotlin.test` + real-SQLDelight convention - no mocking framework is used anywhere).
 */
class HarmonicBpmPickerTest {

    private fun inMemoryDatabase(): AppDatabase {
        val driver: SqlDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, java.util.Properties())
        AppDatabase.Schema.create(driver)
        return AppDatabase(driver)
    }

    private fun source(uri: String) = AudioSource.FilePath(uri = uri, path = uri)

    /** Ingests one track per (uri -> tags) entry, in insertion order, via a real LibraryRepository. */
    private fun ingestTracks(database: AppDatabase, tracks: Map<String, TrackTags>): LibraryRepository {
        val repository = LibraryRepository(
            database = database,
            tagExtractor = object : TagExtractor {
                override fun extract(source: AudioSource): TagReadResult =
                    TagReadResult.Ok(tracks.getValue(source.uri))
            },
            sourceFileName = { "${it.uri}.mp3" },
        )
        repository.ingest(tracks.keys.map { source(it) })
        return repository
    }

    private fun trackId(database: AppDatabase, uri: String): Long =
        database.tracksQueries.trackIdByUri(uri).executeAsOne()

    private fun tags(artist: String, title: String = artist) =
        TrackTags(title = title, artist = artist, album = "Album", genre = "Genre", year = "2024")

    /** Convenience bundle so each test only has to name what actually varies. */
    private inner class Fixture(val database: AppDatabase) {
        val analysisRepository = AnalysisRepository(database)
        val noRepeatPoolRepository = NoRepeatPoolRepository(database)
        val mixPlanRepository = MixPlanRepository(database)
        lateinit var libraryRepository: LibraryRepository

        fun ingest(tracks: Map<String, TrackTags>) {
            libraryRepository = ingestTracks(database, tracks)
        }

        fun id(uri: String) = trackId(database, uri)

        fun analyze(uri: String, bpm: Float?, key: String?, tagSourced: Boolean = false) {
            analysisRepository.saveAnalysis(
                id(uri),
                AnalysisResult(
                    // Story 5-6: seeds are CURRENT_VERSION; a detector-analyzed seed carries the
                    // waveform completeness record (so AnalysisResult.isAnalysisComplete holds),
                    // while a tagSourced seed models a tag fast-path row — bpm/key from the (integer-
                    // rounded) MP3 tag, waveformOverview null because no decode ever ran.
                    analysisVersion = AnalysisResult.CURRENT_VERSION,
                    bpm = bpm,
                    musicalKey = key,
                    beatGrid = null,
                    waveformOverview = if (tagSourced) null else listOf(0.25f, 0.5f, 1f, 0.5f),
                ),
            )
        }

        fun picker(canDecode: (AudioSource) -> Boolean = { true }) = HarmonicBpmPicker(
            libraryRepository = libraryRepository,
            analysisRepository = analysisRepository,
            noRepeatPoolRepository = noRepeatPoolRepository,
            mixPlanRepository = mixPlanRepository,
            canDecode = canDecode,
        )
    }

    @Test
    fun `harmonic-best beats in-range-non-harmonic beats analysis-pending`() {
        val fx = Fixture(inMemoryDatabase())
        fx.ingest(
            mapOf(
                "/m/playing.mp3" to tags("Zero"),
                "/m/pending.mp3" to tags("Aardvark"), // sorts first alphabetically by artist
                "/m/nonharmonic.mp3" to tags("Middle"),
                "/m/harmonic.mp3" to tags("Zzz"), // sorts last - proves tier wins over list order
            ),
        )
        fx.analyze("/m/playing.mp3", bpm = 128f, key = "8A")
        fx.analyze("/m/nonharmonic.mp3", bpm = 130f, key = "3B") // in tolerance, NOT compatible with 8A
        fx.analyze("/m/harmonic.mp3", bpm = 127f, key = "9A") // in tolerance, compatible with 8A
        // "/m/pending.mp3" left unanalyzed - bpm/key both null

        val plan = fx.picker().pickNext(
            sessionId = "s1",
            decisionFrame = 0L,
            activeFilter = LibraryFilter(),
            playingTrackId = fx.id("/m/playing.mp3"),
            playingBpm = 128f,
        )

        assertEquals(fx.id("/m/harmonic.mp3"), plan?.chosenTrackId)
        assertEquals(MatchType.HARMONIC, plan?.matchType)
        assertEquals(false, plan?.analysisPending)
    }

    @Test
    fun `the currently playing track is never selected even if it would otherwise score highest`() {
        val fx = Fixture(inMemoryDatabase())
        fx.ingest(
            mapOf(
                "/m/playing.mp3" to tags("Playing"),
                // Artist "Zzz" sorts AFTER "Playing" alphabetically (code review, Story 3.1): if
                // the `track.id != playingTrackId` exclusion were ever removed, the playing track
                // would tie-break-win against itself (identical bpm/key, sorts first) instead of
                // "only" - so this test genuinely fails without the real exclusion in place,
                // rather than passing by list-order coincidence with an "Only"-vs-"Playing" name.
                "/m/only.mp3" to tags("Zzz"),
            ),
        )
        fx.analyze("/m/playing.mp3", bpm = 128f, key = "8A")
        fx.analyze("/m/only.mp3", bpm = 128f, key = "8A") // identical bpm/key to the playing track

        val plan = fx.picker().pickNext(
            sessionId = "s1",
            decisionFrame = 0L,
            activeFilter = LibraryFilter(),
            playingTrackId = fx.id("/m/playing.mp3"),
            playingBpm = 128f,
        )

        assertEquals(fx.id("/m/only.mp3"), plan?.chosenTrackId)
    }

    @Test
    fun `a track in the no-repeat pool is excluded, and becomes eligible again once its TTL expires`() {
        val fx = Fixture(inMemoryDatabase())
        fx.ingest(
            mapOf(
                "/m/playing.mp3" to tags("Playing"),
                "/m/recentlyPlayed.mp3" to tags("Recently"),
            ),
        )
        fx.analyze("/m/playing.mp3", bpm = 128f, key = "8A")
        fx.analyze("/m/recentlyPlayed.mp3", bpm = 128f, key = "8A")
        fx.noRepeatPoolRepository.markPlayed(fx.id("/m/recentlyPlayed.mp3"), frame = 0L, sessionId = "s1")

        val excludedPlan = fx.picker().pickNext(
            sessionId = "s1",
            decisionFrame = 1_000L, // well within any reasonable TTL
            activeFilter = LibraryFilter(),
            playingTrackId = fx.id("/m/playing.mp3"),
            playingBpm = 128f,
        )
        assertNull(excludedPlan, "the only other candidate is in the no-repeat pool - pool should be exhausted")

        val laterPlan = fx.picker().pickNext(
            sessionId = "s1",
            decisionFrame = HarmonicBpmPicker.NO_REPEAT_TTL_FRAMES + 1_000L, // past the TTL - purgeExpired must run
            activeFilter = LibraryFilter(),
            playingTrackId = fx.id("/m/playing.mp3"),
            playingBpm = 128f,
        )
        assertEquals(fx.id("/m/recentlyPlayed.mp3"), laterPlan?.chosenTrackId)
    }

    @Test
    fun `a candidate rejected by canDecode is excluded`() {
        val fx = Fixture(inMemoryDatabase())
        fx.ingest(
            mapOf(
                "/m/playing.mp3" to tags("Playing"),
                "/m/undecodable.mp3" to tags("Undecodable"),
            ),
        )
        fx.analyze("/m/playing.mp3", bpm = 128f, key = "8A")
        fx.analyze("/m/undecodable.mp3", bpm = 128f, key = "8A")

        val plan = fx.picker(canDecode = { source -> source.uri != "/m/undecodable.mp3" }).pickNext(
            sessionId = "s1",
            decisionFrame = 0L,
            activeFilter = LibraryFilter(),
            playingTrackId = fx.id("/m/playing.mp3"),
            playingBpm = 128f,
        )

        assertNull(plan, "the only other candidate fails canDecode - pool should be exhausted")
    }

    @Test
    fun `pickNext returns null and does not record a plan when every candidate is excluded`() {
        val fx = Fixture(inMemoryDatabase())
        fx.ingest(mapOf("/m/playing.mp3" to tags("Playing")))
        fx.analyze("/m/playing.mp3", bpm = 128f, key = "8A")

        val plan = fx.picker().pickNext(
            sessionId = "s1",
            decisionFrame = 0L,
            activeFilter = LibraryFilter(),
            playingTrackId = fx.id("/m/playing.mp3"),
            playingBpm = 128f,
        )

        assertNull(plan)
        assertNull(fx.mixPlanRepository.getLatestPlan("s1"))
    }

    @Test
    fun `pickNext returns null when every remaining candidate is a known bpm outside tolerance`() {
        val fx = Fixture(inMemoryDatabase())
        fx.ingest(
            mapOf(
                "/m/playing.mp3" to tags("Playing"),
                "/m/tooFast.mp3" to tags("TooFast"),
            ),
        )
        fx.analyze("/m/playing.mp3", bpm = 128f, key = "8A")
        fx.analyze("/m/tooFast.mp3", bpm = 200f, key = "8A") // way outside +/-10% of 128

        val plan = fx.picker().pickNext(
            sessionId = "s1",
            decisionFrame = 0L,
            activeFilter = LibraryFilter(),
            playingTrackId = fx.id("/m/playing.mp3"),
            playingBpm = 128f,
        )

        assertNull(plan, "no tier qualifies - this is the same outcome as pool exhaustion, not a fallback pick")
        assertNull(fx.mixPlanRepository.getLatestPlan("s1"))
    }

    @Test
    fun `a real MixPlanRepository round trip persists the chosen candidate's fields`() {
        val fx = Fixture(inMemoryDatabase())
        fx.ingest(
            mapOf(
                "/m/playing.mp3" to tags("Playing"),
                "/m/excluded.mp3" to tags("Excluded"),
                "/m/harmonic.mp3" to tags("Harmonic"),
            ),
        )
        fx.analyze("/m/playing.mp3", bpm = 128f, key = "8A")
        fx.analyze("/m/excluded.mp3", bpm = 127f, key = "8A")
        fx.analyze("/m/harmonic.mp3", bpm = 127f, key = "8A")
        fx.noRepeatPoolRepository.markPlayed(fx.id("/m/excluded.mp3"), frame = 0L, sessionId = "s1")

        val plan = fx.picker().pickNext(
            sessionId = "s1",
            decisionFrame = 10_000L,
            activeFilter = LibraryFilter(),
            playingTrackId = fx.id("/m/playing.mp3"),
            playingBpm = 128f,
        )
        checkNotNull(plan)

        val persisted = fx.mixPlanRepository.getLatestPlan("s1")
        checkNotNull(persisted)
        assertEquals(plan.planId, persisted.planId)
        assertEquals(fx.id("/m/harmonic.mp3"), persisted.chosenTrackId)
        assertEquals(MatchType.HARMONIC, persisted.matchType)
        assertEquals(false, persisted.analysisPending)
        assertEquals(listOf(fx.id("/m/excluded.mp3")), persisted.noRepeatExcluded)
    }

    @Test
    fun `an unknown playing bpm makes every candidate unscoreable rather than promoting one to harmonic-best`() {
        val fx = Fixture(inMemoryDatabase())
        fx.ingest(
            mapOf(
                "/m/playing.mp3" to tags("Playing"),
                "/m/onlyCandidate.mp3" to tags("Only"),
            ),
        )
        // playing track's own analysis is unresolved - playingBpm is passed as null below,
        // matching DeckState.bpm == null.
        fx.analyze("/m/onlyCandidate.mp3", bpm = 128f, key = "8A") // fully resolved on its own

        val plan = fx.picker().pickNext(
            sessionId = "s1",
            decisionFrame = 0L,
            activeFilter = LibraryFilter(),
            playingTrackId = fx.id("/m/playing.mp3"),
            playingBpm = null,
        )

        checkNotNull(plan)
        assertEquals(fx.id("/m/onlyCandidate.mp3"), plan.chosenTrackId)
        assertEquals(MatchType.BPM_ONLY, plan.matchType)
        // The candidate's OWN analysis is complete - only the reference was unknown - so
        // analysisPending must stay false (it reflects the candidate's state, not the reference's).
        assertEquals(false, plan.analysisPending)
    }

    @Test
    fun `two candidates with identical scores resolve deterministically to the same winner every run`() {
        val fx = Fixture(inMemoryDatabase())
        fx.ingest(
            mapOf(
                "/m/playing.mp3" to tags("Playing"),
                "/m/aFirst.mp3" to tags("AFirst"), // sorts first (artist COLLATE NOCASE)
                "/m/bSecond.mp3" to tags("BSecond"),
            ),
        )
        fx.analyze("/m/playing.mp3", bpm = 128f, key = "8A")
        fx.analyze("/m/aFirst.mp3", bpm = 127f, key = "8A") // identical score to bSecond
        fx.analyze("/m/bSecond.mp3", bpm = 127f, key = "8A")

        val firstRun = fx.picker().pickNext("s1", 0L, LibraryFilter(), fx.id("/m/playing.mp3"), 128f)
        val secondRun = fx.picker().pickNext("s1", 0L, LibraryFilter(), fx.id("/m/playing.mp3"), 128f)

        assertEquals(fx.id("/m/aFirst.mp3"), firstRun?.chosenTrackId)
        assertEquals(firstRun?.chosenTrackId, secondRun?.chosenTrackId)
    }

    @Test
    fun `a true analysis-pending candidate wins as last resort with analysisPending true`() {
        // code review (Story 3.1): the AC's own headline last-resort scenario - the sole
        // remaining candidate has zero analysis and is picked anyway - was never actually
        // constructed by any test before this one.
        val fx = Fixture(inMemoryDatabase())
        fx.ingest(
            mapOf(
                "/m/playing.mp3" to tags("Playing"),
                "/m/neverAnalyzed.mp3" to tags("NeverAnalyzed"),
            ),
        )
        fx.analyze("/m/playing.mp3", bpm = 128f, key = "8A")
        // "/m/neverAnalyzed.mp3" left unanalyzed on purpose - bpm/key both null.

        val plan = fx.picker().pickNext(
            sessionId = "s1",
            decisionFrame = 0L,
            activeFilter = LibraryFilter(),
            playingTrackId = fx.id("/m/playing.mp3"),
            playingBpm = 128f,
        )

        checkNotNull(plan)
        assertEquals(fx.id("/m/neverAnalyzed.mp3"), plan.chosenTrackId)
        assertEquals(MatchType.BPM_ONLY, plan.matchType)
        assertEquals(true, plan.analysisPending)
        assertEquals(null, plan.chosenBpm)
        assertEquals(null, plan.chosenKey)
    }

    @Test
    fun `Story 5_6 - a tag-sourced candidate is last-resort and loses to an analyzed in-tolerance candidate`() {
        // A tag fast-path row carries a non-null BPM/key (from the MP3 tag, integer-rounded and
        // never decoded) but null waveformOverview — it must be classified exactly like an
        // analysis-pending candidate: never a best/harmonic match, never the winner by tag BPM
        // alone when an analyzed candidate exists.
        val fx = Fixture(inMemoryDatabase())
        fx.ingest(
            mapOf(
                "/m/playing.mp3" to tags("Playing"),
                "/m/tagSourced.mp3" to tags("Aardvark"), // sorts FIRST - a list-order win if trusted
                "/m/analyzed.mp3" to tags("Zzz"),
            ),
        )
        fx.analyze("/m/playing.mp3", bpm = 128f, key = "8A")
        // Would be a stage-0 HARMONIC match (127 vs 128, 9A compatible with 8A) if the tag value
        // were trusted — but it is tag-sourced, so it must lose to the analyzed candidate.
        fx.analyze("/m/tagSourced.mp3", bpm = 127f, key = "9A", tagSourced = true)
        fx.analyze("/m/analyzed.mp3", bpm = 130f, key = "9A")

        val plan = fx.picker().pickNext(
            sessionId = "s1",
            decisionFrame = 0L,
            activeFilter = LibraryFilter(),
            playingTrackId = fx.id("/m/playing.mp3"),
            playingBpm = 128f,
        )

        checkNotNull(plan)
        assertEquals(fx.id("/m/analyzed.mp3"), plan.chosenTrackId)
        assertEquals(MatchType.HARMONIC, plan.matchType)
        assertEquals(false, plan.analysisPending)
    }

    @Test
    fun `Story 5_6 - a tag-sourced candidate ranks at the stage 4 last-resort tail, never as a harmonic best`() {
        val fx = Fixture(inMemoryDatabase())
        fx.ingest(
            mapOf(
                "/m/playing.mp3" to tags("Playing"),
                "/m/tagSourced.mp3" to tags("TagSourced"),
                "/m/analyzed.mp3" to tags("Analyzed"),
            ),
        )
        fx.analyze("/m/playing.mp3", bpm = 128f, key = "8A")
        fx.analyze("/m/tagSourced.mp3", bpm = 127f, key = "9A", tagSourced = true)
        fx.analyze("/m/analyzed.mp3", bpm = 127f, key = "9A")

        val ranked = fx.picker().rankCandidates(
            sessionId = "s1",
            decisionFrame = 0L,
            activeFilter = LibraryFilter(),
            playingTrackId = fx.id("/m/playing.mp3"),
            playingBpm = 128f,
        )

        assertEquals(listOf(MatchType.HARMONIC, MatchType.BPM_ONLY), ranked.ordered.map { it.matchType })
        assertEquals(0, ranked.ordered[0].stage)
        assertEquals(4, ranked.ordered[1].stage, "the tag-sourced candidate lands at the last-resort tail, never a harmonic/best rung")
        assertEquals(true, ranked.ordered[0].isAnalysisComplete)
        assertEquals(false, ranked.ordered[1].isAnalysisComplete)
    }

    @Test
    fun `a genuine in-range-non-harmonic candidate wins tier 2 when no harmonic candidate exists`() {
        // code review (Story 3.1): the only pre-existing MatchType.BPM_ONLY assertion covered the
        // degenerate playingBpm-unknown case - a real, non-degenerate tier-2 win (both BPMs known
        // and verified in tolerance, key simply doesn't fit the Camelot wheel) was never tested.
        val fx = Fixture(inMemoryDatabase())
        fx.ingest(
            mapOf(
                "/m/playing.mp3" to tags("Playing"),
                "/m/nonharmonicOnly.mp3" to tags("NonharmonicOnly"),
            ),
        )
        fx.analyze("/m/playing.mp3", bpm = 128f, key = "8A")
        fx.analyze("/m/nonharmonicOnly.mp3", bpm = 130f, key = "3B") // in tolerance, NOT compatible with 8A

        val plan = fx.picker().pickNext(
            sessionId = "s1",
            decisionFrame = 0L,
            activeFilter = LibraryFilter(),
            playingTrackId = fx.id("/m/playing.mp3"),
            playingBpm = 128f,
        )

        checkNotNull(plan)
        assertEquals(fx.id("/m/nonharmonicOnly.mp3"), plan.chosenTrackId)
        assertEquals(MatchType.BPM_ONLY, plan.matchType)
        assertEquals(false, plan.analysisPending)
        assertEquals(130f, plan.chosenBpm)
        assertEquals("3B", plan.chosenKey)
    }

    @Test
    fun `a real MixPlanRepository round trip records every candidate's scores in candidatePool`() {
        // code review (Story 3.1): no prior test asserted anything about candidatePool's
        // contents at all - half of the AC's "all scoring inputs... populate a MixPlan" was
        // unverified.
        val fx = Fixture(inMemoryDatabase())
        fx.ingest(
            mapOf(
                "/m/playing.mp3" to tags("Playing"),
                "/m/harmonic.mp3" to tags("Harmonic"),
                "/m/nonharmonic.mp3" to tags("Nonharmonic"),
                "/m/pending.mp3" to tags("Pending"),
            ),
        )
        fx.analyze("/m/playing.mp3", bpm = 128f, key = "8A")
        fx.analyze("/m/harmonic.mp3", bpm = 127f, key = "9A")
        fx.analyze("/m/nonharmonic.mp3", bpm = 130f, key = "3B")
        // "/m/pending.mp3" left unanalyzed.

        val plan = fx.picker().pickNext(
            sessionId = "s1",
            decisionFrame = 0L,
            activeFilter = LibraryFilter(),
            playingTrackId = fx.id("/m/playing.mp3"),
            playingBpm = 128f,
        )
        checkNotNull(plan)

        val persisted = fx.mixPlanRepository.getLatestPlan("s1")
        checkNotNull(persisted)
        assertEquals(3, persisted.candidatePool.size, "one CandidateRecord per non-excluded candidate")

        val harmonicRecord = persisted.candidatePool.single { it.trackId == fx.id("/m/harmonic.mp3") }
        assertEquals(127f, harmonicRecord.bpm)
        assertEquals("9A", harmonicRecord.key)
        assertEquals(1f, harmonicRecord.harmonicScore)
        assertTrue(harmonicRecord.bpmScore > 0f)

        val nonharmonicRecord = persisted.candidatePool.single { it.trackId == fx.id("/m/nonharmonic.mp3") }
        assertEquals(0f, nonharmonicRecord.harmonicScore)
        assertTrue(nonharmonicRecord.bpmScore > 0f)

        val pendingRecord = persisted.candidatePool.single { it.trackId == fx.id("/m/pending.mp3") }
        assertEquals(null, pendingRecord.bpm)
        assertEquals(0f, pendingRecord.bpmScore)
    }

    @Test
    fun `pickNext honors a real active LibraryFilter, not just the include-all default`() {
        // code review (Story 3.1): every other test used LibraryFilter() (include-all) - the AC's
        // explicit "candidate pool assembled from LibraryRepository.list(activeFilter)" pass-through
        // was never exercised with a real, narrowing filter.
        val fx = Fixture(inMemoryDatabase())
        val database = fx.database
        val playing = mapOf("/m/playing.mp3" to tags("Playing"))
        fx.ingest(playing)
        // Ingest the rest directly with distinct genres so an active genre filter can narrow them.
        val techno = LibraryRepository(
            database = database,
            tagExtractor = object : TagExtractor {
                override fun extract(source: AudioSource): TagReadResult = TagReadResult.Ok(
                    TrackTags(title = "Techno Match", artist = "TechnoArtist", genre = "Techno"),
                )
            },
            sourceFileName = { "${it.uri}.mp3" },
        )
        techno.ingest(listOf(source("/m/technoMatch.mp3")))
        val house = LibraryRepository(
            database = database,
            tagExtractor = object : TagExtractor {
                override fun extract(source: AudioSource): TagReadResult = TagReadResult.Ok(
                    TrackTags(title = "House NotMatch", artist = "HouseArtist", genre = "House"),
                )
            },
            sourceFileName = { "${it.uri}.mp3" },
        )
        house.ingest(listOf(source("/m/houseNotMatch.mp3")))

        fx.analyze("/m/playing.mp3", bpm = 128f, key = "8A")
        fx.analyze("/m/technoMatch.mp3", bpm = 128f, key = "8A")
        fx.analyze("/m/houseNotMatch.mp3", bpm = 128f, key = "8A") // would win on score alone if not filtered out

        val plan = fx.picker().pickNext(
            sessionId = "s1",
            decisionFrame = 0L,
            activeFilter = LibraryFilter(genre = "Techno"),
            playingTrackId = fx.id("/m/playing.mp3"),
            playingBpm = 128f,
        )

        checkNotNull(plan)
        assertEquals(fx.id("/m/technoMatch.mp3"), plan.chosenTrackId)
        assertEquals(1, plan.candidatePool.size, "the House track must never enter the pool at all")
    }

    // ---- Story 3.3 (Task 1): ranked-candidate API implementing the AD-7 softening ladder ----

    @Test
    fun `ladder orders harmonic in-tolerance above widened-harmonic above any-key above least-bad above pending`() {
        val fx = Fixture(inMemoryDatabase())
        fx.ingest(
            mapOf(
                "/m/playing.mp3" to tags("Zero"),
                "/m/s0.mp3" to tags("AsZero"), // 127f "9A" - in +/-10%, harmonic -> stage 0
                "/m/s1.mp3" to tags("Aone"), // 145f "9A" - ~13% off, harmonic -> stage 1
                "/m/s2.mp3" to tags("Atwo"), // 130f "3B" - in +/-10%, NOT harmonic -> stage 2
                "/m/s3near.mp3" to tags("Athree"), // 158f "8A" - ~23% off (> widened 20%) -> stage 3
                "/m/s3far.mp3" to tags("Afour"), // 165f "3B" - ~29% off -> stage 3, farther
                "/m/pending.mp3" to tags("Afive"), // unanalyzed -> pending tail
            ),
        )
        fx.analyze("/m/playing.mp3", bpm = 128f, key = "8A")
        fx.analyze("/m/s0.mp3", bpm = 127f, key = "9A")
        fx.analyze("/m/s1.mp3", bpm = 145f, key = "9A")
        fx.analyze("/m/s2.mp3", bpm = 130f, key = "3B")
        fx.analyze("/m/s3near.mp3", bpm = 158f, key = "8A")
        fx.analyze("/m/s3far.mp3", bpm = 165f, key = "3B")

        val ranked = fx.picker().rankCandidates(
            sessionId = "s1",
            decisionFrame = 0L,
            activeFilter = LibraryFilter(),
            playingTrackId = fx.id("/m/playing.mp3"),
            playingBpm = 128f,
        )

        assertEquals(
            listOf(
                fx.id("/m/s0.mp3"),
                fx.id("/m/s1.mp3"),
                fx.id("/m/s2.mp3"),
                fx.id("/m/s3near.mp3"),
                fx.id("/m/s3far.mp3"),
                fx.id("/m/pending.mp3"),
            ),
            ranked.ordered.map { it.track.id },
            "one ORDERED list, stage order preserved best-to-worst",
        )
        assertEquals(
            listOf(
                MatchType.HARMONIC,
                MatchType.HARMONIC,
                MatchType.BPM_ONLY,
                MatchType.LEAST_BAD,
                MatchType.LEAST_BAD,
                MatchType.BPM_ONLY,
            ),
            ranked.ordered.map { it.matchType },
        )
    }

    @Test
    fun `rankCandidates ranks against the effective audible tempo rather than the raw analyzed BPM when supplied`() {
        // This session's fix: the user's live tempo slider has scaled the playing deck (e.g. 128
        // BPM x 1.10 slider ≈ 140.8 audible). A 154-BPM harmonic candidate sits 26 off the RAW
        // 128 (outside even the widened 20% = 25.6 rung -> stage-3 LEAST_BAD only), but 13.2 off
        // the EFFECTIVE value (inside its strict 10% = 14.08 window) -> stage 0 HARMONIC. The
        // raw-value call sites (no effective arg) must stay byte-identical to the pre-fix behavior.
        val fx = Fixture(inMemoryDatabase())
        fx.ingest(
            mapOf(
                "/m/playing.mp3" to tags("Zero"),
                "/m/candidate.mp3" to tags("Aone"),
            ),
        )
        fx.analyze("/m/playing.mp3", bpm = 128f, key = "8A")
        fx.analyze("/m/candidate.mp3", bpm = 154f, key = "9A")

        val raw = fx.picker().rankCandidates(
            sessionId = "s1",
            decisionFrame = 0L,
            activeFilter = LibraryFilter(),
            playingTrackId = fx.id("/m/playing.mp3"),
            playingBpm = 128f,
        )
        assertEquals(MatchType.LEAST_BAD, raw.ordered.single().matchType, "raw 128 leaves the 154 candidate a least-bad fallback")
        assertEquals(3, raw.ordered.single().stage)

        val effective = fx.picker().rankCandidates(
            sessionId = "s1",
            decisionFrame = 0L,
            activeFilter = LibraryFilter(),
            playingTrackId = fx.id("/m/playing.mp3"),
            playingBpm = 128f,
            playingEffectiveBpm = 140.8f,
        )
        assertEquals(MatchType.HARMONIC, effective.ordered.single().matchType, "effective 140.8 brings the 154 candidate to a strict harmonic match")
        assertEquals(0, effective.ordered.single().stage)
    }

    @Test
    fun `stage 1 still requires harmonic compatibility at the widened tolerance`() {
        val fx = Fixture(inMemoryDatabase())
        fx.ingest(
            mapOf(
                "/m/playing.mp3" to tags("Zero"),
                "/m/widenedHarmonic.mp3" to tags("Aone"), // 145f "9A" - harmonic, ~13% off -> stage 1
                "/m/widenedNonharmonic.mp3" to tags("Atwo"), // 145f "3B" - non-harmonic, ~13% off -> NOT stage 1
            ),
        )
        fx.analyze("/m/playing.mp3", bpm = 128f, key = "8A")
        fx.analyze("/m/widenedHarmonic.mp3", bpm = 145f, key = "9A")
        fx.analyze("/m/widenedNonharmonic.mp3", bpm = 145f, key = "3B")

        val ranked = fx.picker().rankCandidates(
            sessionId = "s1",
            decisionFrame = 0L,
            activeFilter = LibraryFilter(),
            playingTrackId = fx.id("/m/playing.mp3"),
            playingBpm = 128f,
        )

        assertEquals(fx.id("/m/widenedHarmonic.mp3"), ranked.ordered[0].track.id)
        assertEquals(MatchType.HARMONIC, ranked.ordered[0].matchType)
        // The non-harmonic widened candidate misses stage 1 AND stage 2 (outside +/-10%), so it
        // survives only as least-bad (LEAST_BAD), after every tighter-stage candidate.
        assertEquals(fx.id("/m/widenedNonharmonic.mp3"), ranked.ordered[1].track.id)
        assertEquals(MatchType.LEAST_BAD, ranked.ordered[1].matchType)
    }

    @Test
    fun `stage 3 orders least-bad candidates by absolute bpm distance`() {
        val fx = Fixture(inMemoryDatabase())
        fx.ingest(
            mapOf(
                "/m/playing.mp3" to tags("Zero"),
                "/m/far.mp3" to tags("Aone"), // 160f - distance 32
                "/m/near.mp3" to tags("Atwo"), // 140f - distance 12
            ),
        )
        fx.analyze("/m/playing.mp3", bpm = 128f, key = "8A")
        fx.analyze("/m/far.mp3", bpm = 160f, key = "8A")
        fx.analyze("/m/near.mp3", bpm = 140f, key = "8A")

        val ranked = fx.picker().rankCandidates(
            sessionId = "s1",
            decisionFrame = 0L,
            activeFilter = LibraryFilter(),
            playingTrackId = fx.id("/m/playing.mp3"),
            playingBpm = 128f,
        )

        assertEquals(
            listOf(fx.id("/m/near.mp3"), fx.id("/m/far.mp3")),
            ranked.ordered.map { it.track.id },
            "least-bad walk tries the nearest-BPM candidate first",
        )
    }

    @Test
    fun `an unknown playing bpm yields a single last-resort stage in library order`() {
        val fx = Fixture(inMemoryDatabase())
        fx.ingest(
            mapOf(
                "/m/playing.mp3" to tags("Zero"),
                "/m/aFirst.mp3" to tags("AFirst"),
                "/m/bSecond.mp3" to tags("BSecond"),
            ),
        )
        fx.analyze("/m/aFirst.mp3", bpm = 128f, key = "8A")
        fx.analyze("/m/bSecond.mp3", bpm = 140f, key = "3B")

        val ranked = fx.picker().rankCandidates(
            sessionId = "s1",
            decisionFrame = 0L,
            activeFilter = LibraryFilter(),
            playingTrackId = fx.id("/m/playing.mp3"),
            playingBpm = null,
        )

        assertEquals(
            listOf(fx.id("/m/aFirst.mp3"), fx.id("/m/bSecond.mp3")),
            ranked.ordered.map { it.track.id },
            "no reference BPM - no comparison is possible; library order is the whole list",
        )
        assertTrue(ranked.ordered.all { it.matchType == MatchType.BPM_ONLY })
    }

    @Test
    fun `rankCandidates excludes no-repeat playing and undecodable tracks and never records a plan`() {
        val fx = Fixture(inMemoryDatabase())
        fx.ingest(
            mapOf(
                "/m/playing.mp3" to tags("Zero"),
                "/m/excluded.mp3" to tags("Aone"),
                "/m/undecodable.mp3" to tags("Atwo"),
                "/m/eligible.mp3" to tags("Athree"),
            ),
        )
        fx.analyze("/m/playing.mp3", bpm = 128f, key = "8A")
        fx.analyze("/m/excluded.mp3", bpm = 128f, key = "8A")
        fx.analyze("/m/undecodable.mp3", bpm = 128f, key = "8A")
        fx.analyze("/m/eligible.mp3", bpm = 128f, key = "8A")
        fx.noRepeatPoolRepository.markPlayed(fx.id("/m/excluded.mp3"), frame = 0L, sessionId = "s1")

        val ranked = fx.picker(canDecode = { source -> source.uri != "/m/undecodable.mp3" }).rankCandidates(
            sessionId = "s1",
            decisionFrame = 0L,
            activeFilter = LibraryFilter(),
            playingTrackId = fx.id("/m/playing.mp3"),
            playingBpm = 128f,
        )

        val orderedIds = ranked.ordered.map { it.track.id }
        assertTrue(fx.id("/m/playing.mp3") !in orderedIds, "playing track never ranked")
        assertTrue(fx.id("/m/excluded.mp3") !in orderedIds, "no-repeat exclusion always holds")
        assertTrue(fx.id("/m/undecodable.mp3") !in orderedIds, "undecodable track never ranked")
        assertEquals(listOf(fx.id("/m/eligible.mp3")), orderedIds)
        assertEquals(listOf(fx.id("/m/eligible.mp3")), ranked.candidateRecords.map { it.trackId })
        assertNull(
            fx.mixPlanRepository.getLatestPlan("s1"),
            "ranking alone records nothing - the engine owns plan recording after commit",
        )
    }

    @Test
    fun `rankCandidates reports pool size and analysis-pending count for the pool-state snapshot`() {
        val fx = Fixture(inMemoryDatabase())
        fx.ingest(
            mapOf(
                "/m/playing.mp3" to tags("Zero"),
                "/m/analyzed.mp3" to tags("Aone"),
                "/m/pending.mp3" to tags("Atwo"),
            ),
        )
        fx.analyze("/m/playing.mp3", bpm = 128f, key = "8A")
        fx.analyze("/m/analyzed.mp3", bpm = 128f, key = "8A")

        val ranked = fx.picker().rankCandidates(
            sessionId = "s1",
            decisionFrame = 0L,
            activeFilter = LibraryFilter(),
            playingTrackId = fx.id("/m/playing.mp3"),
            playingBpm = 128f,
        )

        assertEquals(2, ranked.totalPoolSize, "pool size after exclusions")
        assertEquals(1, ranked.analysisPendingCount, "only the unanalyzed candidate counts as pending")
    }
}
