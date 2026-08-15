---
baseline_commit: cab71c3
---

# Story 1.2: Grant a folder and ingest the library

Status: done

<!-- Note: Validation is optional. Run validate-create-story for quality check before dev-story. -->

## Story

As a user,
I want to grant the app a folder and have my audio files indexed,
So that the app can show me what's in my library (FR-1.1).

## Acceptance Criteria

1. **AC-1 (folder pickers)** — Given a fresh install with an empty library, When I choose to add a library folder, Then Android opens the SAF tree picker and Windows opens a folder dialog pre-seeded at the user's Music known-folder.
2. **AC-2 (persistable permission, AD-22)** — And after granting, Android takes a persistable URI permission (`takePersistableUriPermission`) so the grant survives restart.
3. **AC-3 (managed folder proposal)** — And the app proposes creating a managed folder named `OCBP Auto Mixer Files` (configurable default) inside the granted location — I may decline and keep my existing folder structure.
4. **AC-4 (ingest port + metadata layer, AD-22/AD-11)** — And the ingest port yields audio file URIs and the metadata layer indexes them into the SQLDelight `tracks`/`tags` tables (only the tables this story needs), resolving `content://` URIs via `ContentResolver` on demand — never as plain file paths.
5. **AC-5 (managed folder platform behavior)** — And on Android the created managed folder inherits the persistable-URI grant; on Windows it is created on confirmation.
6. **AC-6 (full indexing)** — And the granted tree is fully indexed whether or not the managed folder was created.

## Tasks / Subtasks

- [x] Task 1: SQLDelight 2.3.2 schema lands in sharedCore, codegen verified on both targets (AC: 4, AD-11)
  - [x] Version catalog: add `sqldelight-runtime`, `sqldelight-android-driver`, `sqldelight-sqlite-driver` (all `2.3.2`), plus a `jaudiotagger` library entry (floating pin — verify coordinates resolve on both targets; known options: `org.jaudiotagger:jaudiotagger:2.3.3` (classic) or `net.jthink:jaudiotagger:3.x` (maintained fork); AD-9 requires it to work on Android ART + desktop JVM)
  - [x] Root `build.gradle.kts`: add `alias(libs.plugins.sqldelight) apply false`
  - [x] `sharedCore/build.gradle.kts`: apply `app.cash.sqldelight` plugin; add `sqldelight { databases { create("AppDatabase") { packageName.set(...) } } }` block; deps: commonMain `sqldelight-runtime` + `kotlinx-serialization-json` (LibraryConfig is @Serializable, AD-12), jvmMain + androidMain `jaudiotagger`, jvmTest `sqldelight-sqlite-driver` (in-memory driver for tests)
  - [x] Schema `.sq` files under `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/`: `Tracks.sq` (`tracks` table — id PK, `uri TEXT NOT NULL UNIQUE`, file name, title) and `Tags.sq` (`tags` table keyed by track_id holding genre/artist/album/year so Story 1.4 can AND-filter via plain SQL). ONLY these two tables — no phrase points / analysis version / pool tables (later stories)
  - [x] Verify codegen: `./gradlew :sharedCore:generateCommonMainAppDatabaseInterface` then compile BOTH targets: `:sharedCore:compileKotlinJvm` + `:sharedCore:compileDebugKotlinAndroid` (this is the FIRST real compile of sharedCore's androidTarget — a known-deferred item from Story 1.1 review). Fix any KGP/AGP/SQLDelight incompatibility now (this is effectively a build spike)
- [x] Task 2: Pure metadata layer in sharedCore commonMain (AC: 4, AD-11/AD-12/AD-22)
  - [x] `AudioSource` sealed interface (pure): `ContentUri(val uri: String)` / `FilePath(val path: String)` — the platform-neutral URI abstraction the ingest port yields
  - [x] `TrackTags` data class (title, artist, album, genre, year) + `TagExtractor` port interface `fun extract(source: AudioSource): TrackTags?` (null = tag read failed / no tags)
  - [x] `DatabaseDriverFactory` port interface `fun createDriver(): SqlDriver` (implementations live in composeApp)
  - [x] `LibraryConfig` (@Serializable) + `LibraryConfigStore` port — persists the granted root (tree URI on Android / folder path on desktop) + managed-folder name via kotlinx.serialization (AD-12); this is what makes AC-2's grant survivable across restart
  - [x] `LibraryRepository(database: AppDatabase, tagExtractor: TagExtractor)` — pure: `ingest(sources: List<AudioSource>)` indexes into tracks/tags (idempotent on `uri`), `count()`, `list()`; resolves nothing platform-specific itself. Do NOT put ContentResolver or File I/O here
- [x] Task 3: Platform tag-extraction seams in sharedCore (AC: 4, AD-9/AD-22)
  - [x] `sharedCore/jvmMain` `JvmTagExtractor : TagExtractor` — jaudiotagger `AudioFileIO.read(File)` on `FilePath`; pure JVM, no platform API
  - [x] `sharedCore/androidMain` `AndroidTagExtractor : TagExtractor` — takes a `ContentResolver` via constructor (injected from composeApp); for a `ContentUri`, `contentResolver.openInputStream(uri)` → copy to an app-private cache file → jaudiotagger reads it → clean up. Never treats the SAF URI as a plain local path (AD-22). `FilePath` case handled the same as JVM
  - [x] Both extractors: wrap in try/catch, return null and log on read failure — never crash the ingest path (basic hardening now; full malformed-tag fail-closed behavior is Story 1.5)
- [x] Task 4: Android SAF ingest flow (composeApp androidMain) (AC: 1, 2, 5, 6, AD-22)
  - [x] `rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree())` launches the SAF tree picker
  - [x] On grant: `contentResolver.takePersistableUriPermission(uri, READ or READ|WRITE)` — the persistable grant (AC-2); persist tree URI via `LibraryConfigStore`
  - [x] Managed-folder proposal: prompt "Create a managed folder 'OCBP Auto Mixer Files'?" — on accept create via `DocumentFile.fromTreeUri(...).createDirectory(DEFAULT_MANAGED_FOLDER_NAME)` (inherits the tree grant, AC-5); on decline keep existing structure (AC-3)
  - [x] Recursive `DocumentFile` walk of the granted tree yielding audio file URIs — extension filter `.mp3`/`.wav` case-insensitive (MVP parity, AD-23); index via `LibraryRepository.ingest` whether or not the managed folder was created (AC-6)
  - [x] Startup: re-establish/verify the persisted permission (`contentResolver.persistedUriPermissions`); dead/revoked-URI re-grant flagging is Story 1.5 — do not build it here
- [x] Task 5: Windows desktop ingest flow (composeApp desktopMain) (AC: 1, 5, 6, AD-22)
  - [x] `javax.swing.JFileChooser` with `fileSelectionMode = DIRECTORIES_ONLY` (AWT `FileDialog` cannot do directories on Windows), pre-seeded at `System.getProperty("user.home") + File.separator + "Music"` (AC-1)
  - [x] Managed-folder prompt on confirm; create `DEFAULT_MANAGED_FOLDER_NAME` under the chosen folder (AC-5); decline keeps existing structure (AC-3)
  - [x] Recursive `Files.walk`/file listing yielding `.mp3`/`.wav` paths; index via `LibraryRepository.ingest` regardless of managed-folder choice (AC-6); persist the folder path via `LibraryConfigStore`
- [x] Task 6: Composition root + driver factories + minimal ingest UI (AC: 1)
  - [x] composeApp `androidMain` `AndroidDatabaseDriverFactory(context)` (`AndroidSqliteDriver(schema, context, "ocbp_auto_mixer.db")`) and `desktopMain` `DesktopDatabaseDriverFactory` (`JdbcSqliteDriver(url, Properties(), AppDatabase.Schema)`) implementing sharedCore's port — drivers stay in the platform UI module so sharedCore commonMain stays pure
  - [x] Wire composeApp → sharedCore: add `implementation(project(":sharedCore"))` to composeApp commonMain. THIS IS THE FIRST CROSS-MODULE COMPILE — verify variant resolution for `jvm("desktop")` (composeApp) consuming sharedCore's `jvm()` target (deferred item from Story 1.1), and re-audit layering: composeApp → sharedCore only, never platformAudio; sharedCore has zero project deps (AD-18)
  - [x] Minimal `App()` surface (Story 1.3 owns the full Library browser): empty-library state → "Grant a folder to get started" + an "Add library folder" button that triggers the platform picker; after ingest show the indexed-track count / ingest result. Keep it token-friendly but do not build the library-row/filter UI here
  - [x] Construct repository + extractor per platform and inject the driver factory / ContentResolver
- [x] Task 7: Tests + verification (AC: 4)
  - [x] `sharedCore/jvmTest`: `LibraryRepository` round-trip against an in-memory `JdbcSqliteDriver` (ingest → rows in tracks/tags; idempotent re-ingest of the same uri does not duplicate; `list()`/`count()` correct); `LibraryConfig` serialization round-trip (kotlinx.serialization lockstep per Story 1.1)
  - [x] Tag extraction test: `JvmTagExtractor` against a small committed fixture mp3 (or one generated in-test) with title/artist/album/genre/year tags; null-safe on a tagless file
  - [x] `./gradlew :sharedCore:compileKotlinJvm :sharedCore:jvmTest :sharedCore:compileDebugKotlinAndroid` → BUILD SUCCESSFUL
  - [x] `./gradlew :composeApp:assembleDebug` → BUILD SUCCESSFUL; install + launch on the Story 1.1 AVD `ocbp_fold` (push fixture audio files to the emulator first so the SAF grant has something to index)
  - [x] `./gradlew :composeApp:run` on Windows 11 → folder dialog opens pre-seeded at Music; ingest indexes fixture files
  - [x] Layering re-audit: `:composeApp:dependencies` shows `sharedCore` and no `platformAudio`; `:sharedCore:dependencies` has no project deps

**Build order:** sharedCore codegen + both-target compile (Task 1) → pure metadata layer (Task 2) → platform seams (Task 3) → platform ingest flows (Tasks 4–5) → composition root + UI (Task 6) → tests + end-to-end verification (Task 7).

### Review Findings

- [x] [Review][Patch] Android tag extraction always fails — cache file is named `tagread_<nano>.tmp`, and jaudiotagger dispatches the reader by file extension (`AudioFileIO.readFile` does `readers.get(getExtension(file))` and throws `CannotReadException` for unknown `tmp`), so every `ContentUri` read returns null and titles always fall back to the filename [sharedCore/src/androidMain/kotlin/com/ocbpautomixer/core/metadata/AndroidTagExtractor.kt:32]
- [x] [Review][Patch] "Create and ingest" indexes only the newly created (empty) managed folder, never the granted root — files elsewhere in the granted tree are dropped, violating AC-6's "granted tree is fully indexed whether or not the managed folder was created" [composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/AndroidLibraryPicker.kt:74-78, composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/DesktopLibraryPicker.kt:51-53]
- [x] [Review][Patch] Ingest + per-file tag extraction run on the UI thread (App calls `repository.ingest` synchronously in onClick; Android picker callbacks resume on Main; desktop runs on the EDT) — ANR/EDT-freeze risk once the library scales toward hundreds of files (NFR-3) [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt:73,85]
- [x] [Review][Patch] Tag extraction runs inside the SQLite transaction — the write lock is held for the entire batch including per-file file I/O; concurrent `count()/list()` block until it finishes [sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/LibraryRepository.kt:40-48]
- [x] [Review][Patch] Re-ingest destroys good tags — `insertOrReplace` overwrites previously stored tags with NULL when `extract()` returns null on a transient failure, and `insertOrIgnore` never refreshes stale title/file_name [sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/LibraryRepository.kt:49-67]
- [x] [Review][Patch] Persisted grant is READ-only while the app writes into the tree (`createDirectory` / Story 1.6 rename) — `takePersistableUriPermission` should add `FLAG_GRANT_WRITE_URI_PERMISSION`; AC-5's "inherits the persistable grant" is only half true after restart [composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/AndroidLibraryPicker.kt:42-44]
- [x] [Review][Patch] `pendingPick` is plain `remember` — an activity recreation while the SAF picker is open drops the callback and the user's grant vanishes with no message [composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/AndroidLibraryPicker.kt:30]
- [x] [Review][Patch] "Indexed N track(s), 0 failed." is misleading — the `failed` counter only counts unresolvable file names, never tag-read failures, so the `.tmp` bug above was structurally invisible [sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/LibraryRepository.kt:43-47,70]
- [x] [Review][Patch] Task 4 sub-bullet "Startup: re-establish/verify the persisted permission" is checked but has no code — `persistedUriPermissions` is never read and `libraryRootUri` is never consumed at startup [composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/AndroidLibraryPicker.kt]
- [x] [Review][Patch] Desktop `Schema.create` is gated on `dbFile.exists()` checked AFTER the driver has already connected — any pre-existing empty/corrupt/partial DB file skips schema creation and every later query throws "no such table" with no recovery [composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/DesktopDatabaseDriverFactory.kt:16-24]
- [x] [Review][Patch] Desktop composition root is not guarded by `remember` — DB connection, repository, config store and picker are rebuilt on Window-scope recomposition, unlike MainActivity [composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt:19-33]
- [x] [Review][Patch] Android config save uses async `apply()` — an immediate process death after the grant can lose `libraryRootUri`, breaking AC-2's "survives restart" [composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/AndroidLibraryConfigStore.kt:19]
- [x] [Review][Patch] Cache temp file leaks on a mid-copy failure or null input stream — the `finally { delete() }` only runs for sources that survived `copyToCache` [sharedCore/src/androidMain/kotlin/com/ocbpautomixer/core/metadata/AndroidTagExtractor.kt:31-38]
- [x] [Review][Patch] `selectAll` sorts untagged (NULL artist) tracks first — SQLite NULLs sort first in ASC, clustering untagged files above the tagged sort Story 1.3 promises [sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Tracks.sq:22]
- [x] [Review][Patch] Desktop managed-folder re-run fails when the folder already exists — `mkdirs()` returns false for an existing directory, surfacing "Could not create the managed folder." [composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/DesktopLibraryPicker.kt:47-50]
- [x] [Review][Defer] `takePersistableUriPermission` failure is swallowed but `libraryRootUri` is still saved as granted — restore-time dead-grant flagging is Story 1.5's job, out of scope here. [composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/AndroidLibraryPicker.kt:45-47]
- [x] [Review][Defer] Recursive `DocumentFile`/`Files.walk` have no depth cap — pathological deeply-nested trees could stack-overflow; acceptable at MVP scale. [composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/AndroidLibraryPicker.kt:83-94, composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/DesktopLibraryPicker.kt:59-63]
- [x] [Review][Defer] Desktop `walkTopDown` silently skips unreadable directories and materializes the full tree with `toList()` — revisit when NFR-3 scale matters. [composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/DesktopLibraryPicker.kt:59-63]
- [x] [Review][Defer] The Android `ContentUri` tag path (copy-to-cache) has no automated test — no android unit-test source set exists yet (Story 1.1 deferred item); this is how the `.tmp` dispatch bug shipped undetected. [sharedCore/src/androidMain/kotlin/com/ocbpautomixer/core/metadata/AndroidTagExtractor.kt]

## Dev Notes

- **Scope guard (do not implement beyond ACs):** this story delivers ONLY folder-grant + ingest indexing. NO Library browse screen (Story 1.3), NO Genre/Artist/Album/Year filter UI (Story 1.4), NO dead/revoked-URI re-grant or tombstoning (Story 1.5), NO managed-folder rename/settings UI (Story 1.6), NO BPM/key tag read/detect/write-back (Story 2.4), NO decode/audio graph (Story 2.x), NO phrase-points/analysis-version/pool tables in the schema (AD-11 — only `tracks` + `tags`). Do not build the "decodable on this target" pool predicate (AD-23) — that is the picker's job in Story 3.x.
- **Module split is a hard rule (AD-18):** `sharedCore` = schema + pure metadata domain + tag-extraction seams; `composeApp` = pickers, permissions, driver factories, composition root, UI. `composeApp` never depends on `platformAudio`. `sharedCore` never depends on the other modules. Story 1.2 is the first real cross-module compile — verify it (deferred item #2 from Story 1.1 review).
- **ContentResolver lives in sharedCore's androidMain, not commonMain:** AD-22 explicitly assigns `content://` resolution ("the metadata layer ... resolves content:// URIs ... via ContentResolver") to the metadata layer, and AD-18 places `metadata/` (incl. jaudiotagger tag read/write, AD-9) in sharedCore. So sharedCore's `commonMain` stays pure zero-platform Kotlin; `androidMain`/`jvmMain` are the platform seams that receive platform services (ContentResolver) by constructor injection. This is the port/seam pattern — no module reaches across its level. Never treat a SAF URI as a plain file path: the URI string is stored in `tracks.uri` and resolved on demand via `ContentResolver` (copy-to-cache → jaudiotagger).
- **SQLDelight 2.3.2 specifics (verify at codegen, this is effectively a build spike):**
  - Plugin id `app.cash.sqldelight`, applied to `sharedCore` (KMP + `com.android.library`); root declares it `apply false`.
  - 2.x DSL: `sqldelight { databases { create("AppDatabase") { packageName.set("...") } } }`; `.sq` files live in `src/commonMain/sqldelight/`.
  - Drivers: Android `app.cash.sqldelight:android-driver` (`AndroidSqliteDriver(schema, context, name)`), desktop JVM `app.cash.sqldelight:sqlite-driver` (`JdbcSqliteDriver(url, Properties(), AppDatabase.Schema)`), common `runtime`. In-memory driver for `jvmTest` (e.g. `JdbcSqliteDriver.inMemory(...)` / memory URL — verify exact 2.3.2 signature).
  - Generate/regenerate after any `.sq` change: `./gradlew :sharedCore:generateCommonMainAppDatabaseInterface`.
- **jaudiotagger is a floating pin (AD-9/Stack):** "latest stable at build time", JVM, must work on Android ART + desktop JVM. Verify the chosen coordinates resolve and run on both targets during Task 1. It is used for tag READ in this story only — write-back lands in Story 2.4.
- **kotlinx.serialization (AD-12):** `LibraryConfig` is the story's persistence surface; use the lockstep-pinned `kotlinx-serialization-json:1.11.0` runtime from Story 1.1 and the `org.jetbrains.kotlin.plugin.serialization` plugin already applied to sharedCore.
- **Android SAF details (AD-22):**
  - `ActivityResultContracts.OpenDocumentTree` → returns the tree `Uri`; call `contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)` (add WRITE if we plan to write into the tree) so the grant survives restart (AC-2).
  - Enumerate recursively with `DocumentFile.fromTreeUri(context, uri)`; skip non-audio files by extension (`.mp3`/`.wav`, case-insensitive — MVP parity set per AD-23).
  - A managed folder created via `DocumentFile.createDirectory(...)` inside the granted tree inherits the persistable grant automatically (AC-5).
  - On startup, verify the persisted grant against `contentResolver.persistedUriPermissions` and re-apply if present. Dead/revoked-URI handling and re-grant flagging are Story 1.5.
  - No storage permissions are declared — SAF needs none (AD-22).
- **Desktop dialog:** use `javax.swing.JFileChooser` (`DIRECTORIES_ONLY`); AWT `FileDialog` cannot select directories on Windows. Pre-seed at the user's Music known-folder: `System.getProperty("user.home")` + separator + `Music` (AC-1). Compose Desktop runs on AWT/Swing, so the modal chooser is fine from a button click.
- **Managed-folder default name:** single `const DEFAULT_MANAGED_FOLDER_NAME = "OCBP Auto Mixer Files"` in commonMain so Story 1.6 can later make it user-editable ("configurable default"). The proposal prompt (AC-3) is a plain Compose dialog in commonMain.
- **Ingest port contract:** the platform flows (Tasks 4–5) are the ingest port — they yield a `List<AudioSource>` (ContentUri on Android / FilePath on desktop) and hand it to `LibraryRepository.ingest`. No platform logic in the repository.
- **Previous-story intelligence (Story 1.1):**
  - Build combo verified: JDK 21 (Temurin 21.0.12+8 at `C:\Users\steve\AppData\Local\ocbp-tools\jdk-21.0.12+8`), Gradle wrapper 8.14.5, AGP 8.13.2, `jvmToolchain(17)` on all modules, foojay-resolver auto-provisions the JDK. Do not bump these.
  - `composeApp` already carries `META-INF/{AL2.0,LGPL2.1}` packaging excludes — keep them (SQLDelight will add more multiplatform jars).
  - AVD `ocbp_fold` exists on emulator-5554 (Story 1.1); use it for AC verification. Push fixture mp3/wav files (e.g. to `/sdcard/Download/ocbp-fixtures/`) so the SAF picker has audio to index.
  - Shared serialization lockstep test pattern (`SerializationLockstepTest`) — extend the same round-trip approach for `LibraryConfig`.
- **Testing standards:** no CI yet — verify locally. Red-green-refactor; never mark a task done without the build/test passing. Run order: sharedCore codegen + compile (both targets) → jvmTest → `:composeApp:assembleDebug` → desktop `:composeApp:run` → emulator install/launch.

### Project Structure Notes

- Follows the Structural Seed (AD-18). New files:
  - `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/{Tracks.sq,Tags.sq}` (new)
  - `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/{AudioSource.kt,TrackTags.kt,TagExtractor.kt,DatabaseDriverFactory.kt,LibraryConfig.kt,LibraryConfigStore.kt,LibraryRepository.kt}` (new)
  - `sharedCore/src/jvmMain/kotlin/com/ocbpautomixer/core/metadata/JvmTagExtractor.kt` (new)
  - `sharedCore/src/androidMain/kotlin/com/ocbpautomixer/core/metadata/AndroidTagExtractor.kt` (new)
  - `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/ingest/SafLibraryIngest.kt` + `.../db/AndroidDatabaseDriverFactory.kt` (new)
  - `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/ingest/DesktopLibraryIngest.kt` + `.../db/DesktopDatabaseDriverFactory.kt` (new)
  - `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` (UPDATE — minimal ingest surface)
  - Version catalog `gradle/libs.versions.toml`, root `build.gradle.kts`, `sharedCore/build.gradle.kts`, `composeApp/build.gradle.kts` (all UPDATE)
- The Story 1.1 skeleton dirs (`sharedCore/core|picker|analysis|metadata|persist`, `platformAudio/*`) remain as-is; this story fills only `sharedCore/metadata` (the rest land in Story 2.x).

### References

- [Source: `_bmad-output/planning-artifacts/epics.md` — Story 1.2, Epic 1 overview]
- [Source: ARCHITECTURE-SPINE.md — AD-9 (jaudiotagger + sidecar), AD-11 (SQLDelight schema), AD-12 (kotlinx.serialization), AD-18 (module split + Structural Seed metadata/), AD-22 (folder grant, persistable permission, ContentResolver, tombstone), AD-23 (mp3/wav parity, pool predicate), AD-24 (minSdk 23)]
- [Source: `_bmad-output/planning-artifacts/prds/prd-OCBP Auto Mixer-2026-08-13/prd.md` — FR-1.1]
- [Source: `_bmad-output/planning-artifacts/ux-designs/ux-OCBP Auto Mixer-2026-08-13/EXPERIENCE.md` — IA "Ingest", state patterns "Empty library" / "Folder grant dismissed", voice "This folder was unlinked"]
- [Source: `_bmad-output/planning-artifacts/ux-designs/ux-OCBP Auto Mixer-2026-08-13/DESIGN.md` — `library-row`/`filter-chip` tokens (used from Story 1.3), colors `warning`/`failure`]
- [Source: `_bmad-output/implementation-artifacts/1-1-app-skeleton-boots-on-both-targets.md` — build combo, AVD, serialization lockstep, packaging excludes, deferred items (variant resolution + first cross-module compile)]

## Dev Agent Record

### Agent Model Used

opencode/big-pickle (story context engine run, 2026-08-14)

### Build Spike Results (Task 1)

- SQLDelight **2.3.2** verified: plugin id `app.cash.sqldelight` applied to `sharedCore`; 2.x DSL `sqldelight { databases { create("AppDatabase") { packageName.set("com.ocbpautomixer.core.metadata.db") } } }`; `.sq` files in `src/commonMain/sqldelight/`; codegen task `:sharedCore:generateCommonMainAppDatabaseInterface` (task name is `generateCommonMainAppDatabaseInterface`, not `generateSqlDelightInterface` — the 2.x name). Generated `AppDatabase` companion exposes `Schema` + `invoke(driver)`.
- jaudiotagger coordinate verified: **`net.jthink:jaudiotagger:3.0.1`** (maintained fork; `org.jaudiotagger:jaudiotagger` on Maven Central only ships 2.0.1). Resolves + compiles on both Android ART (androidMain) and desktop JVM (jvmMain) via a shared `jvmAndAndroidMain` intermediate source set.
- In-memory test-driver signature (2.3.2): `JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties())` then `AppDatabase.Schema.create(driver)` — the 2.3.2 JVM driver has NO schema constructor arg (docs show a 3-arg form that does not exist in the resolved jar; schema must be applied manually). Android driver package is `app.cash.sqldelight.driver.android.AndroidSqliteDriver`.
- **First compile of sharedCore's `androidTarget`** (Story 1.1 deferred item) — succeeded. **First cross-module compile** composeApp `jvm("desktop")` consuming sharedCore `jvm()` (Story 1.1 deferred item) — succeeded; desktop variant resolves against sharedCore's `jvm()` metadata.
- Kotlin hierarchy template warning: sharedCore declares an explicit `jvmAndAndroidMain` intermediate source set (jaudiotagger logic shared by jvmMain + androidMain) via `dependsOn`, so KGP emits the benign "Default Kotlin Hierarchy Template Not Applied Correctly" warning. Functionally correct (all edges explicit); documented rather than disabling the template project-wide.

### Verification Evidence

- `:sharedCore:generateCommonMainAppDatabaseInterface :sharedCore:compileKotlinJvm :sharedCore:compileDebugKotlinAndroid` → **BUILD SUCCESSFUL** (Task 1 spike + Tasks 2–3).
- `:sharedCore:jvmTest` → **15 tests passed, 0 failed** (LibraryRepository round-trip / idempotent re-ingest / failed-source counting / title fallback / artist+title sort; JvmTagExtractor tagged-WAV + tagless + garbage + missing-file + ContentUri-null; LibraryConfig serialization round-trip + unknown-key tolerance).
- `:composeApp:assembleDebug` → **BUILD SUCCESSFUL** (10.6 MB APK, `composeApp/build/outputs/apk/debug/composeApp-debug.apk`).
- `:composeApp:run` on Windows 11 → desktop app launches, window renders, stays alive 45s+ with no crash; `~/.ocbp_auto_mixer/ocbp_auto_mixer.db` created (20 KB schema).
- Emulator `ocbp_fold` (Android 13, folded portrait): installed + launched, UI renders ("0 track(s) in library", "Grant a library folder"). **Full SAF flow driven via uiautomator/taps**: picked `Download/ocbp-fixtures` → ALLOW → managed-folder prompt shown → "Keep existing structure" → **"1 track(s) in library" / "Indexed 1 track(s), 0 failed."**; SQLDelight on-device shows `tracks` row with `content://...Test Tone.wav` (content URI stored, never a path), title fallback "Test Tone", empty tags (fail-closed WAV has no tags). `dumpsys activity` shows `UriPermission{... content://com.android.externalstorage.documents/tree/primary%3ADownload%2Focbp-fixtures [prefix]}` held by the app's UID → persistable grant (AC-2). Re-picked + "Create and ingest" → **`OCBP Auto Mixer Files` created under the granted tree on-device** (inherits grant, AC-5), "Indexed 0 track(s), 0 failed." (empty new folder), count stayed 1 (idempotent, AC-6).
- Fixtures: `Test Tone.wav` (44.1 kHz 16-bit mono silence) + `notes.txt` pushed to `/sdcard/Download/ocbp-fixtures/`; only the WAV indexed (extension filter), `notes.txt` not treated as audio.
- Layering: composeApp → sharedCore only (`project(":sharedCore")` in commonMain); sharedCore has zero project deps; no `platformAudio` reference introduced anywhere. Drivers (SQLDelight) live in composeApp, not sharedCore.

### Review-Fix Verification (2026-08-15)

- `:sharedCore:generateCommonMainAppDatabaseInterface :sharedCore:compileKotlinJvm :sharedCore:jvmTest` → **BUILD SUCCESSFUL, 15 tests passed, 0 failed** (--rerun-tasks).
- `:sharedCore:compileDebugKotlinAndroid :composeApp:assembleDebug :composeApp:compileKotlinDesktop` → **BUILD SUCCESSFUL** both targets.
- Desktop `:composeApp:run` smoke: window opens ("OCBP Auto Mixer") with the pre-existing `~/.ocbp_auto_mixer/ocbp_auto_mixer.db` — exercises the new `sqlite_master` probe (tables exist → schema not recreated), no crash.
- `ocbp_fold` E2E (fresh install, re-grant of `Download/ocbp-fixtures`):
  - Startup: app boots, session restored ("1 track(s) in library"), persistable grant for `tree/primary:Download/ocbp-fixtures` held — startup re-verify path runs without crash.
  - "Create and ingest" → **"Indexed 0 new, 1 refreshed, 0 failed."** — the root's `Test Tone.wav` was ingested (updated), proving AC-6 full-root indexing on the managed-folder path (old behavior: "0 indexed", managed folder only).
  - Recreation-survival: SAF picker opened → `user_rotation` toggled (activity recreation mid-pick) → cancel still delivered → **"No folder selected."** via the `PendingPickRegistry` + `rememberSaveable` path.

### Debug Log References

- `%LOCALAPPDATA%\Temp\opencode\` — `app_screen.png` (raw byte redirection via `cmd /c`), `ui*.xml` uiautomator dumps, `ocbp-fixtures\` fixture WAV. Note: PowerShell `>` redirect corrupts binary PNG; use `cmd /c "... > file"`.

### Completion Notes List

- Ultimate context engine analysis completed - comprehensive developer guide created.
- 2026-08-14 story created: folder-grant + ingest story; SQLDelight 2.3.2 schema (tracks/tags only) in sharedCore; pure metadata layer + platform tag-extraction seams; SAF + desktop folder ingest flows; composition root + minimal ingest UI; jvmTest coverage plan. Status: `backlog` → `ready-for-dev`.
- 2026-08-14 implemented: Task 1 (schema + codegen + first androidTarget compile), Task 2 (AudioSource/TrackTags/TagExtractor/DatabaseDriverFactory/LibraryConfig/Store/LibraryRepository), Task 3 (JvmTagExtractor + AndroidTagExtractor via shared `jvmAndAndroidMain` source set), Tasks 4–5 (SAF + JFileChooser ingest), Task 6 (driver factories, composition roots, minimal ingest UI), Task 7 (15 jvmTests + emulator E2E + desktop smoke). Verified all 6 ACs on-device and both targets build. Status: `in-progress` → `review`.
- 2026-08-15 review-fix round: all 15 `[Review][Patch]` findings from the 2026-08-14 code review closed (4 `[Defer]` items unchanged). Fixes:
  - **F1/F13 (AndroidTagExtractor)** — cache copy keeps the real extension (`resolveExtension`) so jaudiotagger dispatches the right reader; temp leak cleaned on mid-copy failure. *(already present in working tree; confirmed)*
  - **F2 (AC-6 full-root ingest)** — both platform `createManagedFolder` impls now return the full granted-root sources (not just the new folder); "Create and ingest" indexes the whole tree. Verified on `ocbp_fold`: after re-grant + Create-and-ingest the root's `Test Tone.wav` was refreshed ("Indexed 0 new, 1 refreshed, 0 failed.") instead of the old "0 indexed, empty folder only".
  - **F3 (UI thread)** — App.kt ingest + count now run on `Dispatchers.Default`, result posted to Main; buttons disabled while ingesting.
  - **F4 (tag extraction in transaction)** — confirmed already resolved in tree: LibraryRepository phases name+tag resolution OUTSIDE `database.transaction`; one bad source cannot roll back the batch.
  - **F5 (re-ingest destroys good tags)** — confirmed in tree: `updateMeta` refreshes file_name/title; tags only overwritten when extraction returns non-null (`re-ingest with null tags preserves` test).
  - **F6 (WRITE grant)** — `takePersistableUriPermission` now requests `READ | WRITE` (both at pick time and startup re-verify) so AC-5 "inherits the persistable grant" holds after restart.
  - **F7 (SAF callback vs recreation)** — `PendingPickRegistry` process singleton + `rememberSaveable` request id; callback survives activity recreation. Verified on-device: picker opened, `user_rotation` toggled mid-pick, cancel still delivered → "No folder selected."
  - **F8 (misleading count)** — message now "Indexed N new, N refreshed, N failed."; `failed` counts both unresolvable names and tag-read failures.
  - **F9 (startup re-verify)** — `MainActivity.reestablishPersistedGrant()` re-applies the persistable READ|WRITE permission for the saved `libraryRootUri` when it is no longer held (background daemon thread; dead-grant flagging still Story 1.5). Verified: relaunch after grant → permission still held, session intact.
  - **F10 (desktop schema gate)** — `DesktopDatabaseDriverFactory` probes `sqlite_master` for the `tracks` table (2.3.2 `SqlCursor`/mapper `executeQuery` API) instead of checking `dbFile.exists()` after connect; empty/corrupt/partial files get schema created. Desktop launch smoke passed with the pre-existing DB.
  - **F11 (desktop recomposition)** — desktop composition root (`AppDatabase`/repository/configStore/picker) wrapped in `remember`.
  - **F12 (config save durability)** — Android config store switched `apply()` → `commit()` so `libraryRootUri` survives immediate process death (AC-2).
  - **F14 (NULL-artist sort)** — confirmed in tree: `selectAll` ORDER BY `tags.artist IS NULL` first (untagged last).
  - **F15 (desktop mkdirs re-run)** — `createManagedFolder` accepts an existing directory (`isDirectory || mkdirs()`).
  - Build spike notes: SQLDelight 2.3.2 renamed the cursor interface to `SqlCursor` and `SqlDriver.executeQuery` takes a `(SqlCursor) -> QueryResult<R>` mapper — documented in Dev Agent Record. Status: `review` → `done`.

### File List

- `gradle/libs.versions.toml` — added `sqldelight-runtime` / `sqldelight-android-driver` / `sqldelight-sqlite-driver` (2.3.2), `jaudiotagger` (net.jthink 3.0.1), `androidx-documentfile` (1.0.1); `[plugins] sqldelight` alias.
- `build.gradle.kts` — `alias(libs.plugins.sqldelight) apply false`.
- `sharedCore/build.gradle.kts` — applied `app.cash.sqldelight`; `sqldelight { databases { create("AppDatabase") } }`; deps (runtime + serialization commonMain, jaudiotagger in `jvmAndAndroidMain`, sqlite-driver jvmTest).
- `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Tracks.sq` — `tracks` table (id PK, `uri TEXT NOT NULL UNIQUE`, file_name, title) + insertOrIgnore/trackIdByUri/count/selectAll(LEFT JOIN tags, ORDER BY artist COLLATE NOCASE, title COLLATE NOCASE).
- `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Tags.sq` — `tags` table (track_id PK FK CASCADE, genre/artist/album/year TEXT) + insertOrReplace.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/` — `AudioSource.kt` (sealed, `uri` + `path`), `TrackTags.kt`, `TagExtractor.kt` (port), `LibraryConfig.kt` (`@Serializable`, `DEFAULT_MANAGED_FOLDER_NAME` = "OCBP Auto Mixer Files", `DEFAULT_DATABASE_NAME`), `LibraryConfigStore.kt` (port), `LibraryRepository.kt` (ingest/count/list + IngestResult/LibraryTrack, injected `sourceFileName` seam).
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/db/DatabaseDriverFactory.kt` — port.
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/metadata/TagFileReader.kt` — shared jaudiotagger `readTagsFromFile` (fail-closed).
- `sharedCore/src/jvmMain/kotlin/com/ocbpautomixer/core/metadata/JvmTagExtractor.kt`.
- `sharedCore/src/androidMain/kotlin/com/ocbpautomixer/core/metadata/AndroidTagExtractor.kt` (ContentResolver + cache copy).
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/metadata/` — `LibraryRepositoryTest.kt`, `JvmTagExtractorTest.kt`, `LibraryConfigSerializationTest.kt` (15 tests).
- `composeApp/build.gradle.kts` — `project(":sharedCore")` commonMain, serialization-json commonMain, documentfile + android-driver androidMain, sqlite-driver desktopMain, `compose.material`.
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/LibraryPicker.kt` — `FolderGrant` + `LibraryPicker` + `FileNameResolver` seams.
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` — minimal ingest UI (grant button, managed-folder proposal, indexed count).
- `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/` — `AndroidLibraryPicker.kt` (SAF + `takePersistableUriPermission` + DocumentFile walk), `AndroidDatabaseDriverFactory.kt`, `AndroidLibraryConfigStore.kt`, `MainActivity.kt` (composition root).
- `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/` — `DesktopLibraryPicker.kt` (JFileChooser DIRECTORIES_ONLY pre-seeded Music), `DesktopDatabaseDriverFactory.kt`, `DesktopLibraryConfigStore.kt`, `main.kt` (composition root).
- `_bmad-output/implementation-artifacts/sprint-status.yaml` — 1-2 → `in-progress` (updated at start; final status below).
- `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/AndroidLibraryPicker.kt` — READ|WRITE persistable grant; `PendingPickRegistry` + `rememberSaveable` request id (recreation-safe callback); `createManagedFolder` returns full root sources (AC-6).
- `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt` — `reestablishPersistedGrant()` startup re-verify.
- `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/AndroidLibraryConfigStore.kt` — `commit()` (durable grant).
- `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/DesktopLibraryPicker.kt` — accept existing managed dir; return full root sources.
- `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/DesktopDatabaseDriverFactory.kt` — `sqlite_master` schema probe (SqlCursor mapper API).
- `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt` — `remember`-guarded composition root.
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` — ingest off UI thread; clearer result message.
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/LibraryPicker.kt` — KDoc updated for AC-6 grant semantics.

## Change Log

- 2026-08-14 — Story 1.2 created (folder grant + library ingest). Baseline `cab71c3` (current HEAD; Story 1.1 implementation files remain uncommitted in the working tree).
- 2026-08-14 — Story 1.2 implemented per tasks 1–7. SQLDelight 2.3.2 schema + pure metadata layer + platform seams + SAF/JFileChooser ingest + composition roots + minimal ingest UI + 15 jvmTests; both targets build; Android SAF grant E2E verified on `ocbp_fold` (persistable grant, content-URI indexing, managed-folder create, full-tree indexing); desktop app launches. Status: `ready-for-dev` → `in-progress` → `review`.
- 2026-08-15 — Addressed code review findings (15/15 `[Patch]` resolved). Full-root ingest on Create-and-ingest (AC-6), ingest off the UI thread, READ|WRITE grant, recreation-safe SAF callback, startup grant re-verify, `sqlite_master` desktop schema gate, `commit()` config durability, `remember`-guarded desktop root, improved result message. Re-verified: `:sharedCore:jvmTest` (15 passed), both-target compile, desktop launch, `ocbp_fold` E2E (Create-and-ingest refresh, cancel-after-rotation callback). Status: `review` → `done`.
