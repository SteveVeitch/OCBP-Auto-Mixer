---
baseline_commit: cab71c3
---

# Story 1.3: Browse the library

Status: done

<!-- Note: Validation is optional. Run validate-create-story for quality check before dev-story. -->

## Story

As a user,
I want to see my indexed tracks listed with title and artist,
So that I can find what I want to play.

## Acceptance Criteria

1. **AC-1 (SQL list, no re-scan)** — Given a library with indexed tracks, When I open the Library screen, Then all tracks are listed from SQL (no re-scan), sorted by artist then title.
2. **AC-2 (row tokens)** — And each row shows the track title in `ink-primary`, meta in `ink-secondary`, a hairline divider, and a ≥48dp tap target (UX-DR18).
3. **AC-3 (empty state)** — And an empty library shows the ingest prompt state (UX-DR24) rather than a blank list.

## Tasks / Subtasks

- [x] Task 1: Design tokens in commonMain (AC: 2, UX-DR1/DR2/DR3/DR4)
  - [x] `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/ui/UiTokens.kt` — the named color token system (all 13: `surface-base #0E0F12`, `surface-raised #17191E`, `ink-primary #F2F0EB`, `ink-secondary #8A8F98`, `ink-disabled #4A4E55`, `accent-brand #FF2E63`, `accent-active #00E5A0`, `border-hairline #23262D`, `control-track #20242B`, `control-tick #3A3F47`, `control-cap #E8E6DF`, `warning #FFB020`, `failure #FF5A5F`) as named constants — screens reference the token name, never a raw hex (dark-only, no light fallback, UX-DR1)
  - [x] Spacing token scale `spacing.1–6` (4/8/12/16/24/32 px) (UX-DR2) and shape tokens `sm` 6 / `md` 12 / `lg` 16 / `full` (UX-DR4)
  - [x] Typography roles: `display` (tabular numerals), `control-label`, `meta`; platform-native type (UX-DR3). Only the roles Story 1.3 actually uses (meta + display-ready) are required to exist; do not build the full component system yet
  - [x] Wire tokens into the existing `MaterialTheme` (dark color scheme) so the Library screen uses them; `App.kt` keeps `MaterialTheme` as the root
- [x] Task 2: Library list screen from SQL (AC: 1, 2)
  - [x] `LibraryScreen` composable listing `repository.list()` (SQL-backed `selectAll`, already sorted `tags.artist IS NULL, artist COLLATE NOCASE, title COLLATE NOCASE` — Story 1.2) — NO re-scan; rows render from the rows already in the DB
  - [x] `LazyColumn` of rows; each `library-row` shows title in `ink-primary`, meta (artist · album, or file name fallback) in `ink-secondary`, hairline divider in `border-hairline`, ≥48dp tap target that is clickable but inert (loading/playing a track is Story 2.3) (UX-DR18)
  - [x] Rows use the spacing scale (`spacing.3` 12/`spacing.4` 16 gaps and padding per UX-DR2); no drop shadows — flat tonal layering only, `surface-raised` for the list surface (UX-DR5)
- [x] Task 3: Empty state + App wiring (AC: 3)
  - [x] In `App.kt`: when the library is empty (`repository.count() == 0`) show the ingest prompt state (UX-DR24) — the existing Story 1.2 grant flow ("Add a library folder" + managed-folder proposal) — never a blank list
  - [x] When the library is non-empty, show `LibraryScreen` with an "Add a library folder" affordance that re-runs the existing grant flow (Story 1.2 seams unchanged: `LibraryPicker`, `LibraryRepository.ingest` off the UI thread, `IngestResult` message)
  - [x] After an ingest completes, refresh the list state (from SQL — no manual list building); keep the "Indexed N new, N refreshed, N failed." feedback pattern from Story 1.2 review
- [x] Task 4: Tests + verification (AC: 1, 3)
  - [x] Run `:sharedCore:jvmTest` — the artist→title + untagged-last sort assertions already live in `LibraryRepositoryTest` (`list is sorted by artist then title`, `untagged tracks sort after tagged tracks`) and must stay green (AC-1 relies on them)
  - [x] `./gradlew :sharedCore:compileKotlinJvm :sharedCore:compileDebugKotlinAndroid :composeApp:assembleDebug :composeApp:compileKotlinDesktop` → BUILD SUCCESSFUL both targets
  - [x] Desktop `:composeApp:run` smoke on Windows 11 — with the existing indexed DB the Library screen lists rows; with an empty DB the ingest prompt shows (wipe `~/.ocbp_auto_mixer/ocbp_auto_mixer.db` to verify, then re-verify with data)
  - [x] `ocbp_fold` E2E — reinstall, open: empty state first (ingest prompt, UX-DR24); grant `Download/ocbp-fixtures` → list shows `Test Tone.wav` row (title fallback `Test Tone`, artist meta absent) — verify via uiautomator dump (previous session pattern)
  - [x] Layering re-audit: no new module edges; tokens + screen live in `composeApp` commonMain; sharedCore untouched by this story unless a repository gap is found (if one is, extend sharedCore + tests per AD-18, never platform code in sharedCore)

### Review Findings

- [x] [Review][Patch] Dead `ingesting` guard — proposal buttons never disabled during ingest [App.kt:50,151,154]
- [x] [Review][Patch] Unsafe `pendingGrant!!` in callbacks that null the field — NPE on second invocation [App.kt:76,88]
- [x] [Review][Patch] SQLite reads on the UI thread (list at composition + ingest-complete; empty gate loads full list) + cross-thread driver access vs ingest on Default [App.kt:47,66,173]
- [x] [Review][Patch] `configStore.load()` runs on every recomposition (file/SharedPreferences + JSON decode on UI thread) [App.kt:52]
- [x] [Review][Patch] `metaLabel()` renders a bare " · " when artist/album are empty strings rather than null [LibraryScreen.kt:86-88]
- [x] [Review][Patch] Message/Spacer emitted as root children after fillMaxSize content — feedback invisible (no-silent-failure broken) [App.kt:100-108]
- [x] [Review][Patch] Grant flow/ingest does not survive recreation: staged `pendingGrant` in plain `remember`; ingest completion dropped when composition scope is disposed [App.kt:48,51]
- [x] [Review][Patch] `pickAndStage` has no re-entry guard — double picker launch orphans the pending callback (Android) / queues a second dialog (desktop) [App.kt:55-64]
- [x] [Review][Patch] Uncaught exceptions from `ingest`/initial `list()`/`persistConfig` crash the app (no runCatching; desktop IOException propagates; Android commit() failure ignored) [App.kt:47,165-175]
- [x] [Review][Patch] Empty/no-audio grant reports misleading "Indexed 0 new, 0 refreshed, 0 failed." — no "no audio found" feedback (UX-DR24) [App.kt:65-68]
- [x] [Review][Patch] `createManagedFolder` null (managed folder already exists on re-grant) — misleading error + drops the still-valid grant [App.kt:77-84]
- [x] [Review][Patch] List surface uses `surface-base`; Task 2 requires `surface-raised` for the list surface (UX-DR5) [LibraryScreen.kt:38]
- [x] [Review][Patch] Empty-state app title uses `h6` rather than the `display` type role (UX-DR3) [App.kt:120]

**Build order:** tokens (Task 1) → list screen (Task 2) → empty state + wiring (Task 3) → tests + E2E verification (Task 4).

## Dev Notes

- **Scope guard (do not implement beyond ACs):** this story delivers ONLY SQL-backed browse + row tokens + empty ingest-prompt state. NO filter chips (Story 1.4), NO tap-to-play / deck loading (Story 2.3), NO library re-scan / file-watch (DEFERRED), NO search, NO multi-select. Row tap targets exist and are ≥48dp but are inert. `sharedCore` schema is NOT extended here.
- **Existing code this story replaces (read before editing):**
  - `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` — currently a count-only surface ("N track(s) in library" + grant/managed-folder proposal + "Indexed N new, N refreshed, N failed."). Keep: the `LibraryPicker`-driven grant flow, the managed-folder proposal, off-UI-thread `ingest(...)` helper, `persistConfig(...)`, and the `ingesting` guard. Replace the count-only rendering with the Library screen / empty state.
  - `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/LibraryPicker.kt` — `FolderGrant` + `LibraryPicker` seam (Story 1.2) — unchanged, reuse as-is.
- **Data source (AC-1):** `LibraryRepository.list(): List<LibraryTrack>` from `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Tracks.sq` — `selectAll` LEFT JOINs `tags` and sorts `ORDER BY tags.artist IS NULL, tags.artist COLLATE NOCASE, tracks.title COLLATE NOCASE` (untagged last — Story 1.2 review fix). `LibraryTrack` carries `title`, `fileName`, `genre/artist/album/year?`. Title fallback ("file name without extension") is already handled by the repository. The screen is a pure projection of these rows — never re-queries the filesystem.
- **Tokens (UX-DR1):** exactly the 13 hex values listed in Task 1. Screens reference token names only; the hex constants live in exactly one file. Dark-only. The story's screens use at most: `surface-base` (background), `surface-raised` (list surface / row), `ink-primary` (title), `ink-secondary` (meta), `ink-disabled` (unused rows), `border-hairline` (dividers), `accent-brand` (primary action buttons — existing `Button` default can map to it). No drop shadows anywhere (UX-DR5); the automation glow is a later story.
- **Compose specifics:** the project uses `compose.material` (Material2, in `commonMain` deps) + `compose.foundation`. Use `LazyColumn` from `androidx.compose.foundation.lazy`, `HorizontalDivider` (Compose 1.11 has `HorizontalDivider`; if unresolved use `Divider`) with `border-hairline`. `Modifier.clickable` rows with `heightIn(min = 48.dp)` for the ≥48dp target (UX-DR18). For tabular-numeral `display` type (UX-DR3), use `FontFeatureSettings("tnum")` on `TextStyle` (available in `androidx.compose.ui.text`); do not pull a custom font.
- **Module split (AD-18):** tokens + LibraryScreen + App wiring all live in `composeApp/src/commonMain`. `sharedCore` stays pure zero-platform and is only *consumed* via `repository.list()`. No new module edges, no platformAudio reference.
- **Previous-story intelligence (Story 1.2):**
  - Build combo verified: JDK 21 (`C:\Users\steve\AppData\Local\ocbp-tools\jdk-21.0.12+8` — set `JAVA_HOME`), Gradle wrapper 8.14.5, AGP 8.13.2, `jvmToolchain(17)` everywhere. Do not bump.
  - AVD `ocbp_fold` (emulator-5554); fixtures at `/sdcard/Download/ocbp-fixtures/` (`Test Tone.wav`, `notes.txt`, managed-folder variants from prior runs). Use uiautomator dump + `input tap` to drive E2E (previous-session pattern; PowerShell `>` corrupts binary — use `cmd /c` if writing files).
  - SQLDelight 2.3.2: schema gate on desktop probes `sqlite_master` (SqlCursor mapper API) — don't regress `DesktopDatabaseDriverFactory`.
  - Review discipline from Story 1.2: no blocking DB/file I/O on the UI thread (ingest runs on `Dispatchers.Default`), no silent failure messages, `commit()` not `apply()` for durable config, UI reflects true state from SQL.
  - Story 1.2 left `App.kt` ingest message as "Indexed N new, N refreshed, N failed." — keep this wording.
- **Testing standards:** no CI yet — verify locally. Red-green-refactor; never mark a task done without the build/tests passing. `:sharedCore:jvmTest` covers the list sort contract this screen projects. Compose UI-test infra is not set up — E2E is manual on the emulator + desktop smoke. Run order: jvmTest → sharedCore compile both targets → composeApp assembleDebug → desktop run → emulator install/drive.

### Project Structure Notes

- Follows the Structural Seed (AD-18). New files:
  - `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/ui/UiTokens.kt` (new — colors/spacing/shapes/typography tokens)
  - `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/LibraryScreen.kt` (new — SQL list + row + empty state)
  - `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` (UPDATE — replace count-only view with Library/empty state; keep grant flow)
  - `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/LibraryPicker.kt` (unchanged — reuse)
- Story 1.2 dirs (`sharedCore/metadata`, pickers, drivers) remain as-is; this story touches no platform source set.

### References

- [Source: `_bmad-output/planning-artifacts/epics.md` — Story 1.3, Epic 1 overview]
- [Source: ARCHITECTURE-SPINE.md — AD-11 (plain-SQL list), AD-18 (module split: UI reads state in composeApp), AD-22 (ingest port; no re-scan in MVP)]
- [Source: `_bmad-output/planning-artifacts/prds/prd-OCBP Auto Mixer-2026-08-13/prd.md` — FR-1.1 (browse local library)]
- [Source: `_bmad-output/planning-artifacts/ux-designs/ux-OCBP Auto Mixer-2026-08-13/DESIGN.md` — UX-DR1 (13 color tokens), UX-DR2 (spacing), UX-DR3 (typography roles incl. display tabular numerals), UX-DR4 (shape scale), UX-DR5 (flat tonal layering, no shadows), UX-DR18 (`library-row` tokens)]
- [Source: `_bmad-output/planning-artifacts/ux-designs/ux-OCBP Auto Mixer-2026-08-13/EXPERIENCE.md` — UX-DR24 "Empty library → ingest prompt" state pattern, UX-DR25 microcopy tone ("Grant a folder to get started", no exclamation marks/emojis)]
- [Source: `_bmad-output/implementation-artifacts/1-2-grant-a-folder-and-ingest-the-library.md` — repository/schema/selectAll sort, App.kt ingest flow, review fixes (off-thread ingest, token discipline), build combo, AVD/fixture paths]

## Dev Agent Record

### Agent Model Used

opencode/big-pickle (story context engine run, 2026-08-15)

### Debug Log References

- Desktop full-state run: clean (no stderr), `:composeApp:run` task active at capture; DB `~/.ocbp_auto_mixer/ocbp_auto_mixer.db` (backed up to `.db.bak-13`, restored).
- Desktop empty-state run: DB moved aside (`.db.aside13`), clean run, DB restored.
- Android E2E (`ocbp_fold`, emulator-5554, density 390): `uiautomator` dumps verified empty state → grant flow → Library list.
- Known benign warnings: `D8: Unexpected error during rewriting of Kotlin metadata` for new composeApp classes (Kotlin 2.4.x metadata vs R8 version) — cosmetic, already present in Story 1.2 builds; no functional impact.

### Completion Notes List

- Story 1.3 complete and verified on both targets (all ACs satisfied).
- **AC-1 (SQL list, sorted):** `LibraryScreen` is a pure projection of `repository.list()` — no re-scan. Sort contract (`tags.artist IS NULL, artist COLLATE NOCASE, title COLLATE NOCASE`) is covered by existing `sharedCore` jvmTests `list is sorted by artist then title` / `untagged tracks sort after tagged tracks`; full `:sharedCore:jvmTest` green (15 tests).
- **AC-2 (row tokens):** New `UiTokens.kt` implements the 13-token color system, spacing 1–6, shape sm/md/lg/full, and the three typography roles (`display` with `fontFeatureSettings = "tnum"` — CMP 1.11.1 exposes this as a `String`, not a class). `LibraryRow` renders title in `UiColors.InkPrimary`, meta in `UiColors.InkSecondary` with `UiType.Meta`, hairline `Divider` in `UiColors.BorderHairline`, and a clickable row with `heightIn(min = 48.dp)`. On-device row tap target measured 143 px ≥ 117 px (48 dp @ 390 dpi). No hardcoded hex in screens; `UiTheme` maps tokens into `MaterialTheme` (dark-only).
- **AC-3 (empty state):** Empty library renders the ingest prompt ("No music in your library yet. Grant a folder to get started." + "Add a library folder") instead of a blank list — verified on-device after `pm clear` and on desktop with the DB moved aside.
- **E2E (Android, ocbp_fold):** empty state → tap "Add a library folder" → SAF picker → grant `ocbp-fixtures` (ALLOW) → proposal "Keep existing structure" → `Indexed 1 new, 0 refreshed, 0 failed.` → Library screen lists "Test Tone" (title fallback) + "Test Tone.wav" (meta fallback).
- **Desktop smoke (Windows 11):** both full (indexed DB → rows) and empty (ingest prompt) states launched clean with zero stderr.
- **Compile-time findings:** CMP 1.11.1 has no `FontFeatureSettings` class — `TextStyle.fontFeatureSettings` is a `String?` on both Android and desktop targets; and `48.dp` needed an explicit `androidx.compose.ui.unit.dp` import in `LibraryScreen.kt`. Both fixed; `assembleDebug` + `compileKotlinDesktop` BUILD SUCCESSFUL.
- **Scope held:** no filter chips (Story 1.4), no tap-to-play (Story 2.3), no re-scan. `sharedCore` untouched. Row taps are inert by design.

### File List

- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/ui/UiTokens.kt` (new — 13 color tokens, spacing scale, shape scale, type roles, `UiTheme`)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/LibraryScreen.kt` (new — `LibraryScreen`, `LibraryRow`, `metaLabel`)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` (updated — empty state vs Library screen wiring, grant flow preserved, `ingest` on `Dispatchers.Default`, message format preserved)
- `_bmad-output/implementation-artifacts/sprint-status.yaml` (updated — 1-3 to in-progress then review)

## Change Log

- 2026-08-15 — Story 1.3 created (SQL-backed library browse + row tokens + empty ingest-prompt state). Baseline `cab71c3` (current HEAD; Story 1.1/1.2 implementation files remain uncommitted in the working tree). Status: `backlog` → `ready-for-dev`.
- 2026-08-15 — Story 1.3 implemented (`ready-for-dev` → `review`): `UiTokens.kt` (13-token system + spacing/shape/typography roles + `UiTheme`), `LibraryScreen.kt` (SQL list, row tokens, ≥48dp inert tap targets), `App.kt` wiring (empty ingest-prompt state vs browse list, grant flow preserved, off-thread ingest). Verified: `:sharedCore:jvmTest` 15/15, both targets BUILD SUCCESSFUL, desktop smoke (full + empty, clean), Android `ocbp_fold` E2E (empty state → grant → ingest → Library list).
- 2026-08-15 — Code review complete (Blind Hunter / Edge Case Hunter / Acceptance Auditor): 0 `decision-needed`, 13 `patch`, 0 `defer`, 2 dismissed as noise. All 13 patches applied in one round. `App.kt` reworked: `StagedGrantRegistry` (process-wide staged grant survives recreation), app-lifetime `CoroutineScope` so in-flight ingest completion isn't dropped, `LaunchedEffect` off-thread initial list load + re-read on recreation, `pickerOpen` re-entry guard, `runCatching` around initial `list()`/`ingest`/`persistConfig`, `ingesting` actually set during ingest so proposal buttons disable, `pendingGrant` captured then nulled before async work (no `!!`), "No audio files found in that folder." for empty/no-audio grants, managed-folder-create-null falls back to keep-existing + full-tree ingest (idempotent re-grant), message moved to a real root slot below the weighted content area (no-silent-failure visible again), `configStore.load()` remembered, `LibraryScreen` list on a `surface-raised` panel (UX-DR5), empty-state title on `display` role (UX-DR3), `metaLabel()` filters blank artist/album tags. Re-verified: `:sharedCore:jvmTest` 15/15, forced recompile of both targets BUILD SUCCESSFUL, desktop launch clean, Android E2E (empty state → SAF grant → proposal → ingest → Library list with visible "Indexed 1 new, 0 refreshed, 0 failed." message; re-grant over existing managed folder indexed idempotently — "1 new, 0 refreshed"). Status: `review` → `done`.
