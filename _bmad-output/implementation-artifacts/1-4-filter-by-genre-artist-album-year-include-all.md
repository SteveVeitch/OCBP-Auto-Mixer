---
baseline_commit: cab71c3
---

# Story 1.4: Filter by Genre, Artist, Album, Year + include-all

Status: done

<!-- Note: Validation is optional. Run validate-create-story for quality check before dev-story. -->

## Story

As a user,
I want to filter my library by existing MP3 tags,
So that I can narrow down what to play (FR-1.2, FR-1.3).

## Acceptance Criteria

1. **AC-1 (SQL AND filter)** — Given an indexed library with tagged tracks, When I select a Genre/Artist/Album/Year filter chip, Then the list filters via plain SQL against the `tags` table and multiple chips combine as AND (AD-11).
2. **AC-2 (include-all)** — And the include-all chip clears all active filters (FR-1.3).
3. **AC-3 (empty results)** — And filters with no matches show an empty-results state displaying the active filter, with include-all as the escape (UX-DR24).
4. **AC-4 (chip tokens)** — And filter chips use the `filter-chip` tokens (`surface-raised` selected, `sm` rounded, ≥48dp) (UX-DR18).

## Tasks / Subtasks

- [x] Task 1: Filter data model + plain-SQL queries in sharedCore (AC: 1)
  - [x] `LibraryFilter` data class (`genre/artist/album/year: String?`, all null = include-all) + `isActive` helper — new file `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/LibraryFilter.kt`
  - [x] `LibraryFilterOptions` data holder (four `List<String>`: genres/artists/albums/years) for the chip options (or three — keep it exactly four dimensions)
  - [x] `Tracks.sq`: add `selectFiltered` — same projection + same `ORDER BY` as `selectAll`, plus `WHERE (? IS NULL OR tags.genre COLLATE NOCASE = ?) AND (... artist ...) AND (... album ...) AND (... year ...)`; pass `null` for inactive dimensions (AD-11 — filtering is plain SQL, no in-memory filtering)
  - [x] `Tags.sq`: add `distinctGenres` / `distinctArtists` / `distinctAlbums` / `distinctYears` — `SELECT DISTINCT <col> FROM tags WHERE <col> IS NOT NULL AND <col> != '' ORDER BY <col> COLLATE NOCASE`
- [x] Task 2: Repository API + jvmTests (AC: 1)
  - [x] `LibraryRepository.list(filter: LibraryFilter = LibraryFilter())` — delegates to `selectFiltered` when the filter is active, `selectAll` otherwise (identical row mapper, no duplication)
  - [x] `LibraryRepository.filterOptions(): LibraryFilterOptions` — the four distinct queries, deduped case-insensitively in Kotlin (`groupBy { it.lowercase() }`, keep first) so "Drum & bass" vs "DRUM & BASS" never show as two chips; each list returned in the SQL's NOCASE order
  - [x] jvmTests in `LibraryRepositoryTest` (in-memory driver + fake extractor, existing pattern): genre-only filter; cross-dimension AND (genre+artist); NOCASE matching; include-all (`LibraryFilter()` == `list()`); no-match filter → empty list; untagged rows excluded by a dimension filter but present under include-all; distinct options sorted, non-null, non-blank, case-insensitively deduped
- [x] Task 3: Filter chip bar UI (AC: 1, 2, 4)
  - [x] Chip composable + bar in `LibraryScreen.kt` (or a new `FilterBar.kt` in the same package): include-all chip first, then the four dimensions' chips from `filterOptions`
  - [x] `filter-chip` tokens: `UiShapes.Sm` rounded (6px), selected = `SurfaceRaised` + `InkPrimary`, unselected = `SurfaceBase` (or `ControlTrack`) + `InkSecondary`, hairline `BorderHairline` border, `heightIn(min = 48.dp)` tap target, label in `UiType.ControlLabel` (UX-DR18)
  - [x] Single-select per dimension, cross-dimension AND (a track has exactly one value per tag — two chips in one dimension would always filter to nothing); tapping the selected chip deselects it; include-all clears all dimensions and shows selected when the filter is inactive (FR-1.3)
  - [x] Chips scroll horizontally (single row per dimension or one combined horizontal row — your call, but it must stay on the Library screen and be ≥48dp tall)
- [x] Task 4: Empty-results state + App wiring (AC: 3)
  - [x] `App.kt`: hoist `filter` + `filterOptions` state; re-query the filtered list on filter change via `LaunchedEffect(filter)` with `withContext(Dispatchers.Default)` (off the UI thread — Story 1.3 review discipline); refresh `filterOptions` after ingest and on first load
  - [x] Distinguish the two empty states by total library size (`repository.count()`, loaded once): `count == 0` → existing ingest prompt (`EmptyLibraryState`, Story 1.3 AC-3 preserved); `count > 0 && filter.isActive && tracks.isEmpty()` → new `FilterEmptyState` showing the active filter + include-all escape
  - [x] `FilterEmptyState`: "No tracks for Genre: X" style microcopy naming the active filter(s) (UX-DR25 tone — no exclamation marks, no emojis) + an include-all chip/button that clears the filter (UX-DR24 escape); never a blank list
- [x] Task 5: Tests + verification (AC: 1, 2, 3, 4)
  - [x] `:sharedCore:jvmTest` — existing 15 tests stay green + the new filter/options tests pass
  - [x] Both-target compile: `:composeApp:assembleDebug` + `:composeApp:compileKotlinDesktop` → BUILD SUCCESSFUL (both targets)
  - [x] Desktop `:composeApp:run` smoke — seed the desktop DB with a few tagged MP3s (see Dev Notes fixture generator), verify it launches clean with chips rendered; empty-filter state launch clean
  - [x] `ocbp_fold` E2E — generate tagged fixtures, push to a NEW folder `/sdcard/Download/ocbp-fixtures-tagged/`, grant it in-app, verify: chips render (include-all + real tag values); tapping a genre chip narrows the list; adding an artist chip ANDs; include-all restores the full list; a no-match combination shows `FilterEmptyState` with the active filter + include-all escape; untagged rows (`Test Tone.wav` from the existing `ocbp-fixtures` grant) are absent under a tag filter and present under include-all

## Dev Notes

- **Scope guard (do not implement beyond ACs):** this story delivers ONLY plain-SQL filtering + include-all + empty-results + chip tokens. NO search field (not in any AC), NO deck loading (Story 2.3 — row taps stay inert), NO analysis-pending rows (Story 3.x), NO filter persistence (in-memory only; session persistence of filters is Epic 4 / Story 4.1), NO multi-select, NO schema changes beyond new queries (the `tracks`/`tags` tables already have every column this story needs). Filter state survives recomposition via `remember` but is NOT saved across app kill (correct for this story).
- **Existing code this story modifies (read before editing):**
  - `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Tracks.sq` — has `selectAll` (LEFT JOIN tags, `ORDER BY tags.artist IS NULL, tags.artist COLLATE NOCASE, tracks.title COLLATE NOCASE` — untagged last). `selectFiltered` must keep this exact projection + ORDER BY, only adding the optional WHERE clauses.
  - `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Tags.sq` — `tags(track_id PK, genre, artist, album, year)`, all nullable TEXT. `year` is TEXT (kept as-is — never convert to INTEGER).
  - `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/LibraryRepository.kt` — `LibraryTrack` data class, `count()`, `list()`. Extend, don't rewrite; `ingest`/`count` untouched.
  - `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` — post-Story-1.3-review shape: `tracks`/`tracksLoaded`/`pendingGrant`/`message`/`ingesting`/`pickerOpen` state, `StagedGrantRegistry`, app-lifetime `remember { CoroutineScope(Dispatchers.Default) }`, `LaunchedEffect(Unit)` initial off-thread load, root `Column { Box(weight 1f) { when {...} }; message Text }`. Keep ALL of this; add the filter/options state + the two-empty-state gate. `startIngest`'s completion must also refresh `filterOptions` and re-query with the current filter.
  - `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/LibraryScreen.kt` — `LibraryScreen(tracks, onAddLibrary)` renders header + list panel (`surface-raised`). Add the chip bar above the list (inside `LibraryScreen` — it owns the visual layout; filter state itself lives in `App` and is passed down with an `onFilterChange` callback, so the screen stays a pure projection).
  - `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/ui/UiTokens.kt` — tokens exist (`UiColors`, `UiSpacing`, `UiShapes`, `UiType`). Reuse; do not add new tokens unless a chip genuinely needs one (if you must, follow the token-naming pattern and do not hardcode hex in screens).
- **SQL specifics (AC-1, AD-11):**
  - Optional-filter pattern: `WHERE (? IS NULL OR tags.genre COLLATE NOCASE = ?)` per dimension. SQLDelight 2.3.2 generates the method with nullable params; callers pass `null` for inactive dimensions. Verified working pattern on the pinned SQLDelight — do NOT try to build WHERE clauses with string concatenation (SQL injection + SQLDelight doesn't allow dynamic SQL in `.sq` files).
  - NOCASE on the comparison makes filters case-insensitive (matches the existing sort collation). SQLite `DISTINCT` IS case-sensitive, so dedupe the distinct results in Kotlin (lowercase-keyed `groupBy`) — and filter with NOCASE so either casing matches the chip label.
  - Untagged rows (tags row null) can never satisfy an active dimension filter (they have no value to compare) — correct behavior, not a bug. Verify it with a test.
- **UI state shape (AC-3):** the ingest-prompt gate stays on TOTAL library size (`repository.count()`), so Story 1.3's empty-library prompt is preserved and a filtered-empty library does not regress it into a blank list or a wrong prompt. Render gate order in `App.kt`: `!tracksLoaded -> Unit` → `count == 0L -> EmptyLibraryState` → `filter.isActive && tracks.isEmpty() -> FilterEmptyState` → `else -> LibraryScreen`.
- **Previous-story intelligence (Story 1.2 + 1.3, do not regress):**
  - Build combo: JDK 21 (`C:\Users\steve\AppData\Local\ocbp-tools\jdk-21.0.12+8` — set `JAVA_HOME` first), Gradle wrapper 8.14.5, AGP 8.13.2, `jvmToolchain(17)`, Kotlin 2.4.x, CMP 1.11.1, `compose.material` (Material2). Do not bump.
  - CMP 1.11.1 gotchas: `TextStyle.fontFeatureSettings` is a `String` (`"tnum"`), not a class; `48.dp` needs an explicit `androidx.compose.ui.unit.dp` import; Material2 has `FilterChip` in `androidx.compose.material` if you want it, but the token-specified look (custom colors/shape) is usually cleaner with a `Surface(shape = UiShapes.Sm, ...)` + `Modifier.clickable` — match the existing `LibraryRow` style.
  - SQLDelight 2.3.2: `SqlDriver.executeQuery` mapper receives `(SqlCursor) -> QueryResult<R>`; `cursor.next().value` is Boolean; nullable `getString` returns `String?` (matches `tags.genre` etc.). The desktop schema gate in `DesktopDatabaseDriverFactory` probes `sqlite_master` — new queries need no migration (no schema change), but re-running the desktop app against an existing DB just works (no `CREATE TABLE` change → no schema-version bump).
  - Story 1.3 review discipline baked into the current `App.kt` — preserve it: no blocking DB/file I/O on the UI thread (filtered re-query on `LaunchedEffect(filter)` + `withContext(Dispatchers.Default)`), no silent failure (the root-level message slot must stay reachable — do not bury it), `runCatching` around DB reads at startup, `configStore.load()` remembered, staged grant survives recreation, no `!!` on `pendingGrant`.
  - AVD `ocbp_fold` (emulator-5554, density 390 → 48dp = 117px). E2E driver: `uiautomator dump /sdcard/ui.xml` + `adb pull` + parse text/bounds, then `adb shell input tap <cx> <cy>`. PowerShell `>` corrupts binary output — pull the dump to a file first.
  - Known benign warnings: `D8: Unexpected error during rewriting of Kotlin metadata` (Kotlin 2.4.x vs R8) — cosmetic, ignore.
  - No git commits for implementation files (everything untracked); baseline stays `cab71c3`. Reviews diff via `git diff --no-index`.
- **Fixture generator for E2E (needed because the only tagged-free fixture is `Test Tone.wav`):** add a jvmTest-gated generator in `sharedCore/src/jvmTest` (jaudiotagger is on the jvmTest classpath via `implementation(libs.jaudiotagger)` in sharedCore — version 3.0.1). Pattern:
  - `@Test fun generateTaggedFixtures() { val out = System.getenv("OCBP_FIXTURES_OUT") ?: return; ... }` — a no-op unless the env var is set (stays green in normal runs).
  - Use `AudioFileIO.createNewFile(File)` (jaudiotagger 3.0.1 has it — creates a minimal MP3 with a blank ID3 tag), then `tag.setField(FieldKey.TITLE/ARTIST/ALBUM/GENRE/YEAR, ...)` and `AudioFileIO.write(file)`. If `createNewFile` proves finicky, fall back to embedding a tiny base64 silent MP3 resource in the test source and re-tagging it — do NOT shell out to ffmpeg or add a runtime dependency.
  - Generate a small deterministic set with a known no-match hole, e.g.: 2 tracks Genre "Drum & Bass" / artists "Alix Perez" + "DLR"; 2 tracks Genre "Dubstep" / artists "Distance" + "DMVU"; 1 untagged. Different albums/years so all four dimensions yield options. Include a case-variant (e.g., genre "drum & bass" on one) to prove NOCASE dedup + matching.
  - Run: `$env:OCBP_FIXTURES_OUT="C:\Users\steve\AppData\Local\Temp\opencode\ocbp-fixtures-tagged"; gradlew :sharedCore:jvmTest --tests "*generateTaggedFixtures*"`. Then `adb push` the folder to `/sdcard/Download/ocbp-fixtures-tagged` and grant it in-app (SAF: USE THIS FOLDER → ALLOW → Keep existing structure). This exercises the exact Story 1.2/1.3 ingest path with real tags.
- **Testing standards:** no CI — verify locally. Red-green-refactor; never mark a task done without `:sharedCore:jvmTest` passing + both-target builds green. The SQL filter contract lives in sharedCore tests (this is where the AND/NOCASE/dedup correctness is proven); the emulator E2E proves chips render + taps drive the list + empty-results state. Run order: jvmTest → sharedCore compile both targets → composeApp assembleDebug → desktop run → emulator install/drive.

### Project Structure Notes

- Follows the Structural Seed (AD-18). New/changed files:
  - `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/LibraryFilter.kt` (new — `LibraryFilter` + `LibraryFilterOptions`)
  - `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Tracks.sq` (UPDATE — add `selectFiltered`)
  - `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Tags.sq` (UPDATE — add 4 distinct-value queries)
  - `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/LibraryRepository.kt` (UPDATE — `list(filter)` + `filterOptions()`)
  - `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/metadata/LibraryRepositoryTest.kt` (UPDATE — filter/options tests)
  - `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/metadata/TaggedFixtureGenerator.kt` (new, env-gated)
  - `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/LibraryScreen.kt` (UPDATE — filter chip bar)
  - `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` (UPDATE — filter/options state, re-query wiring, `FilterEmptyState` gate)
- Module split (AD-18): all SQL + filter logic in `sharedCore` (pure, zero-platform — the SQL queries are plain `.sq`, no platform code); all chip/state UI in `composeApp` commonMain. No new module edges. `platformAudio` untouched.
- The filter queries touch only the existing `tags` table — no schema change, so no SQLDelight migration, no desktop schema-gate change, and existing installed DBs (desktop `~/.ocbp_auto_mixer/ocbp_auto_mixer.db`, Android in-app DB) keep working.

### References

- [Source: `_bmad-output/planning-artifacts/epics.md` — Story 1.4, Epic 1: the 4 ACs above; FR-1.2 (filter by existing MP3 tags), FR-1.3 (include-all)]
- [Source: ARCHITECTURE-SPINE.md — AD-11 (plain-SQL filtering, one shared SQLDelight schema), AD-18 (module split: decision/logic in sharedCore, UI in composeApp)]
- [Source: `_bmad-output/planning-artifacts/ux-designs/ux-OCBP Auto Mixer-2026-08-13/DESIGN.md` — UX-DR18 `filter-chip` (`sm` rounded, selected = `surface-raised` + `ink-primary`, include-all clears the others), UX-DR5 (flat tonal layering), UX-DR4 (shape `sm` 6px)]
- [Source: `_bmad-output/planning-artifacts/ux-designs/ux-OCBP Auto Mixer-2026-08-13/EXPERIENCE.md` — UX-DR24 "Filter yields nothing → empty results with the active filter shown; include-all is the escape", UX-DR25 microcopy tone]
- [Source: `_bmad-output/implementation-artifacts/1-3-browse-the-library.md` — current `App.kt`/`LibraryScreen.kt` shape, review patches that must not regress, build combo, E2E pattern, tokens]
- [Source: `_bmad-output/implementation-artifacts/1-2-grant-a-folder-and-ingest-the-library.md` — `tags`/`tracks` schema, `selectAll` sort, ingest path]

## Dev Agent Record

### Agent Model Used

opencode/big-pickle (story context engine run, 2026-08-15)

### Debug Log References

### Completion Notes List

- Implemented per tasks 1–5, red-green-refactor: model + SQL (Task 1), repository + tests (Task 2, RED confirmed on `list()` signature change, GREEN at 18/18 repository tests), chip bar UI (Task 3), empty-results + App wiring (Task 4), full verification (Task 5).
- `LibraryFilter`/`LibraryFilterOptions` in new `LibraryFilter.kt`; `selectFiltered` uses named-param `WHERE (:genre IS NULL OR tags.genre COLLATE NOCASE = :genre) ...` (SQLDelight 2.3.2 nullable params); `Tags.sq` gained `distinctGenres/Artists/Albums/Years`; Kotlin-side case-insensitive dedupe (`dedupeCaseInsensitive`) because SQLite `DISTINCT` is case-sensitive.
- Generated row types live as top-level `SelectAll`/`SelectFiltered` data classes in the package (not nested under `TracksQueries`); two tiny private mappers, one per query — resolved a compile error where the if/else `rows` type could not be mapped by a single extension.
- Filter state is hoisted in `App.kt` (`filter`/`filterOptions`/`librarySize`), re-queried off-thread via `LaunchedEffect(filter)`, refreshed after ingest; render gate: `!tracksLoaded` → `count == 0` (ingest prompt, Story 1.3 preserved) → `filter.isActive && tracks.isEmpty()` (`FilterEmptyState`) → `LibraryScreen`.
- Chip bar: include-all first, then dimension headers + values in one horizontally scrolling `LazyRow`; chips = `Surface(UiShapes.Sm)` + hairline border + `heightIn(min = 48.dp)`, selected `SurfaceRaised`+`InkPrimary`, single-select per dimension (toggle deselects), AND across dimensions.
- **Fixture generator deviation:** Dev Notes suggested `AudioFileIO.createNewFile` (3.0.1 has NO such static — confirmed via javap). Wrote `TaggedFixtureGeneratorTest` instead: generates minimal valid PCM WAV (pure-JVM ByteBuffer) then tags via `AudioFileIO.read` → `WavTag` + `WavTag.createDefaultID3Tag()` + `FieldKey` set + `AudioFileIO.write` (env-gated `OCBP_FIXTURES_OUT`, no-op otherwise), and SELF-VERIFIES each file round-trips through the production `readTagsFromFile` path (shared by Android + desktop).
- Verification results: `:sharedCore:jvmTest` GREEN — 29 tests, 0 failures (5 TagExtractor + 3 ConfigSerialization + 18 LibraryRepository incl. 8 new filter tests + 2 Lockstep + 1 generator self-check). `:composeApp:assembleDebug` + `:composeApp:compileKotlinDesktop` BUILD SUCCESSFUL. Desktop `:composeApp:run` smoke: launched clean, window "OCBP Auto Mixer", running, no stderr exceptions (killed after).
- `ocbp_fold` E2E (fresh `pm clear`): granted `/sdcard/Download/ocbp-fixtures-tagged/` (5 fixtures: 4 tagged + 1 untagged control) → "Indexed 5 new, 0 refreshed, 0 failed." visible; chips rendered (Include all, Genre: Drum & Bass/Dubstep — case-variant "drum & bass" deduped, Artist: Alix Perez/DLR/Distance/DMVU, Album, Year); tapping "Drum & Bass" narrowed to 2 rows (Horizon, Mumbai Science — NOCASE); + artist "DLR" ANDed to 1 row (Mumbai Science); include-all restored all 5; "Dubstep" + "Alix Perez" → `FilterEmptyState` "No tracks match your filters." + "Active filters: Genre: Dubstep, Artist: Alix Perez" + Include all escape; escape restored all 5. No FATAL in logcat.

### File List

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/LibraryFilter.kt` (new — `LibraryFilter`, `LibraryFilterOptions`, `FilterDimension`)
- `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Tracks.sq` (added `selectFiltered`)
- `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Tags.sq` (added `distinctGenres/Artists/Albums/Years`)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/LibraryRepository.kt` (`list(filter)`, `filterOptions()`, `dedupeCaseInsensitive`, two `toLibraryTrack` mappers)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/metadata/LibraryRepositoryTest.kt` (+8 filter/options tests)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/metadata/TaggedFixtureGeneratorTest.kt` (new, env-gated fixture generator with round-trip self-verification)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/LibraryScreen.kt` (filter chip bar; signature now `(tracks, options, filter, onFilterChange, onAddLibrary)`)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` (filter/options/librarySize state, `LaunchedEffect(filter)` re-query, `FilterEmptyState`, gate order, ingest refresh)

### Review Findings

- [x] [Review][Patch] `startIngest` can overwrite the filtered list with stale-filter rows — `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt:119-137` — the ingest coroutine captures `filter` at launch and writes `tracks = refreshed` at completion; a chip tapped mid-ingest races the completion, leaving the list showing the old filter's rows under the new selected chip with no re-trigger.
- [x] [Review][Patch] Stale list renders between a chip tap and the query landing; the empty-state gate can flash on stale data — `App.kt:169-172`, `LibraryScreen.kt:62-70` — `tracks` and `filter` update independently, so the list and the `filter.isActive && tracks.isEmpty()` gate read stale rows during the re-query window.
- [x] [Review][Patch] `LazyRow` chip keys collide for a tag value exactly `"header"`, crashing on untrusted tags — `LibraryScreen.kt:99-113` — header key `"${dimension.name}-header"` collides with chip key `"${dimension.name}-$it"` when a genre/artist/album/year value is `header`.
- [x] [Review][Patch] Ingest `INSERT OR REPLACE` null-clobbers previously stored tags on a partial re-read — `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/LibraryRepository.kt:81-89` — the guard comment says "only overwrite tags when non-null" but the guard is only at `TrackTags`-level; a non-null `TrackTags` with null fields overwrites good stored values with `null`.
- [x] [Review][Patch] Chip dedupe uses Unicode `lowercase()` while SQLite `COLLATE NOCASE` folds ASCII only — `LibraryRepository.kt:143-146`, `Tracks.sq:33` — non-ASCII case variants (e.g. `Électro`/`électro`) merge into one chip that the SQL comparison can only partially match, silently dropping rows; `lowercase()` is also locale-dependent.
- [x] [Review][Patch] Fixture generator runs on an empty-string `OCBP_FIXTURES_OUT`, writing fixtures into the working directory — `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/metadata/TaggedFixtureGeneratorTest.kt:53` — `File("")` resolves to CWD and `mkdirs()` does not throw.
- [x] [Review][Patch] Remove dead `ingestFilterFixtures` helper; add an album-dimension filter test; assert album/year round-trip in the fixture generator — `LibraryRepositoryTest.kt:210-220`, `TaggedFixtureGeneratorTest.kt`.
- [x] [Review][Defer] No indexes on `tags` filter columns; `filterOptions()` runs four `DISTINCT` scans and the COLLATE comparisons are not index-usable — deferred, pre-existing — `Tags.sq` — at NFR-3 "designed to scale up" the options load is a full scan per dimension per start/ingest; fine at hundreds of files.
- [x] [Review][Defer] Concurrent DB access across the three async paths can surface transient busy/locked read failures as "Could not load the library." — deferred, pre-existing — `App.kt` — single-user app; phased ingest limits write-lock hold time.
- [x] [Review][Defer] A failed `list(filter)` under an active filter is indistinguishable from a genuine empty result — deferred, pre-existing — `App.kt` — the root message slot still shows the error; no retry surface yet.
- [x] [Review][Defer] Year chips order lexicographically as TEXT (e.g. `1995` vs `95`) — deferred, pre-existing — `Tags.sq` — `year` is TEXT by design (Story 1.2 schema); numeric ordering is a future improvement.

## Change Log

- 2026-08-15 — Story 1.4 created (`backlog` → `ready-for-dev`): plain-SQL filtering (AD-11) + include-all (FR-1.3) + empty-results state (UX-DR24) + `filter-chip` tokens (UX-DR18). Baseline `cab71c3`.
- 2026-08-15 — Story 1.4 implemented (`ready-for-dev` → `review`): `LibraryFilter`/`LibraryFilterOptions` model, `selectFiltered` (named-param NOCASE optional WHERE) + 4 `Tags.sq` distinct-value queries, `LibraryRepository.list(filter)` + `filterOptions()` with case-insensitive dedupe, 8 new jvmTests (RED→GREEN; 29/29 suite green), filter chip bar in `LibraryScreen` (include-all first, single-select per dimension, AND across), `FilterEmptyState` + App wiring (off-thread re-query on filter change, count-based gate keeps the ingest prompt), env-gated `TaggedFixtureGeneratorTest` (WAV + jaudiotagger tags, round-trip self-verified). Verified: `:sharedCore:jvmTest` 29/29, both targets BUILD SUCCESSFUL, desktop smoke clean, `ocbp_fold` E2E (grant `ocbp-fixtures-tagged` → 5 indexed; chips render; "Drum & Bass" narrows to 2 incl. case-variant NOCASE; +artist ANDs to 1; include-all restores 5; no-match combo → empty-results with active filter + include-all escape; no FATAL).
- 2026-08-15 — Code review round 1 applied 7 patches (`review` → `done`): (1) `startIngest` no longer captures `filter` at launch — ingest completion bumps `reloadTick` and the keyed `LaunchedEffect(filter, reloadTick)` re-queries with the current filter; (2) list rendered as `Pair<LibraryFilter, List<LibraryTrack>>` so a chip tap shows a `LibraryLoading` placeholder until the matching query lands — never stale rows, never a wrong-state empty gate; (3) chip keys namespaced (`-dimension`/`-chip-`) so a tag value `"header"` cannot collide; (4) `Tags.sq` merge upsert via `COALESCE(:field, (SELECT field FROM tags ...))` so partial re-reads preserve stored tags; (5) chip dedupe now ASCII-only case folding (matches SQLite NOCASE semantics; `Électro`/`électro` stay separate chips); (6) fixture generator requires a non-blank `OCBP_FIXTURES_OUT`; (7) removed dead `ingestFilterFixtures`, added album-narrow, Unicode-variant, and partial re-ingest merge tests + album/year round-trip asserts in the generator. Re-verified: `:sharedCore:jvmTest` 32/32 green (21 repo incl. 3 new), both targets compile, desktop smoke clean, `ocbp_fold` re-check (install -r over data): Drum & Bass → 2, +DLR → 1, include-all → 5, Dubstep+Alix Perez → empty-results + escape → 5; no FATAL. 4 defers recorded in `deferred-work.md`.
