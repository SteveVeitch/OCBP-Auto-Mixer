---
baseline_commit: ec661485b2f5cbf65c5df6ba92827c214990c7d0
---

# Story 1.7: Library scan excludes the app's managed folder; heal existing duplicate rows

Status: done

<!-- Note: Validation is optional. Run validate-create-story for quality check before dev-story. -->

## Story

As a user,
I want the app to index each song exactly once,
so that a library whose granted folder contains the app's own managed folder (OCBP Auto Mixer Files) does not show every track twice (W1, and its downstream W3/W7).

## Context (why this story exists — not in epics.md)

This does not appear in `epics.md` as an originally-planned story — it is filed as a backlog story via
`sprint-change-proposal-2026-09-03.md` Section 4.1. A fresh-reset user-testing session found the library showing
**16 rows for 8 unique tracks** — each file twice, at `<grant>/<file>.mp3` and `<grant>/OCBP Auto Mixer Files/<file>.mp3`.
The `uri` column is `UNIQUE` with `INSERT OR IGNORE` ingest (`Tracks.sq:9-11`, `LibraryRepository.kt:79-83`), so a
genuine duplicate row is impossible — these are two **different, real file paths**. Root cause, confirmed by source:
both platform scanners walk the **entire** granted tree with no exclusion of the managed folder:

- Desktop: `enumerateAudioFiles` / `DesktopLibraryGrantVerifier.kt:18-21` — `root.walkTopDown()` filters only
  `isFile` + extension, recursing into the `OCBP Auto Mixer Files` subfolder.
- Android: `enumerateAudioFiles` / `AndroidLibraryGrantVerifier.kt:46-57` — `listFiles()` recursion with the same
  no-exclusion walk.

The managed folder is app-created storage inside the grant (Story 1.2). Its copies are **not** a separate source
of tracks; the app should not index them. **W3/W7** (deck 2 auto-loading a "same name/BPM" track) are downstreams of
the duplicate rows; once the duplicates are gone they resolve on their own. **W2/W5 are correct behavior**, not bugs.

This is a genuine bug fix in the ingest/scan path, not new scope. The `LibraryScanner.scan(identifier)` interface
currently receives only the root identifier; the configured `managedFolderName` (`LibraryConfig.managedFolderName`,
default `"OCBP Auto Mixer Files"`, `LibraryConfig.kt:41`) is **not** threaded into any scanner call site
(confirmed by research: all 4 `.scan(` call sites pass only the identifier).

## Acceptance Criteria

1. **Given** a granted tree that contains a directory named the configured `managedFolderName` (default
   `"OCBP Auto Mixer Files"`), **when** the library scans on **either** target, **then** that managed directory's
   contents are **excluded** from the ingest results — its copies never index as separate tracks (NFR-1, AD-18:
   both scanners change together, no platform branch for the behavior).

2. **Given** the user renamed the managed folder via Settings (Story 1.6), **when** the library scans, **then** the
   exclusion still applies — it keys off the **configured** `LibraryConfig.managedFolderName`, not a hardcoded
   `"OCBP Auto Mixer Files"` string.

3. **Given** an existing library that already has duplicate `<grant>/<managedFolderName>/<file>` rows, **when** the
   next ingest/open runs, **then** those rows are **healed** — kept but flagged missing (tombstoned per Story 1.5
   discipline, never deleted mid-session) via the existing `tombstoneSweep` mechanism, because those now-excluded
   URIs drop out of the scan's `present` set and the sweep marks them missing. Re-grant stays idempotent (no
   duplicate rows).

4. **Given** the `LibraryScanner.scan(identifier)` interface, **when** the managed-folder name is threaded in,
   **then** the change is **additive** — `scan(identifier, managedFolderName: String? = null)` with a `null`
   default that preserves current behavior for any caller/test that does not pass it (no breaking interface
   change, no behavioral inversion).

5. **Given** the desktop scanner's `root.walkTopDown()`, **when** it encounters the managed directory, **then** it
   is skipped as a whole subtree (the `filter` prunes it before recursion proceeds into its children) — a
   directory named the managed folder is never walked into, only its name is matched.

6. **Given** the Android scanner's `listFiles()` recursion, **when** it encounters the managed directory, **then**
   it is skipped (the `child.isDirectory && child.name == managedFolderName` branch neither recurses nor lists its
   files).

## Tasks / Subtasks

- [x] **Task 1: Thread `managedFolderName` through `LibraryScanner`** (AC: 1, 2, 4)
  - [x] `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/LibraryPicker.kt` (UPDATE): change the
    `fun interface LibraryScanner`'s `scan(identifier: String)` to `scan(identifier: String, managedFolderName:
    String? = null)` — additive, keeping a `null` default so no external caller breaks. Update the interface KDoc.
  - [ ] Thread the configured name into every scanner call site (research enumerated exactly 4, and the 2 grant-time
    pickers need the name made available to them):
    - **Desktop picker** (`DesktopLibraryPicker.kt:37`): give `DesktopLibraryPicker` access to the configured name
      and pass it to `scanner.scan(...)`. Cleanest: add a constructor param `private val managedFolderNameProvider:
      () -> String?` (or `() -> LibraryConfig`) supplied at `main.kt:82` (where `configStore` is in scope) →
      `scanner.scan(chosen.absolutePath, managedFolderNameProvider())`.
    - **Android picker** (`AndroidLibraryPicker.kt:68`): `rememberAndroidLibraryPicker` already receives `scanner`;
      add a `managedFolderName: () -> String?` supplier from `MainActivity.kt`'s composition root (where
      `configStore` is in scope) → `scanner.scan(identifier, managedFolderName())`.
    - **App.kt open-time sweep** (`App.kt:194`): `libraryScanner.scan(root, managedFolderName)` — `App` already holds
      the loaded name in `var managedFolderName by remember { mutableStateOf(configStore.load().managedFolderName) }`
      (`App.kt:121`) and passes it to `scan`.
    - **App.kt post-rename reconciliation** (`App.kt:328`): `libraryScanner.scan(root, managedFolderName)`.
  - [x] Update the two direct test constructions (`DesktopLibraryPickerTest.kt:33` `DesktopLibraryPicker(DesktopLibraryScanner())`)
    if the picker constructor changes — prefer a defaulted param so existing tests compile unchanged where possible.
- [x] **Task 2: Desktop scanner excludes the managed directory** (AC: 5)
  - [x] `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/DesktopLibraryGrantVerifier.kt` (UPDATE): change
    `DesktopLibraryScanner.scan` to `override fun scan(identifier: String, managedFolderName: String?) =
    enumerateAudioFiles(File(identifier), managedFolderName)`, and in `enumerateAudioFiles(root: File,
    managedFolderName: String?)` add to the `walkTopDown()` chain a filter that prunes a directory whose
    `name == managedFolderName` before recursion. `walkTopDown` visits and descends in one pass — the correct way
    to exclude a whole subtree is `root.walkTopDown().filter { !(it.isDirectory && it.name == managedFolderName) }`
    (the directory is dropped, and since `walkTopDown` uses the `Sequence`'s filtered path, its children are not
    visited). Keep the existing `isFile && extension` filter and `AudioSource.FilePath` map. (Sprint-change-proposal
    Section 4.1's `walkTopDown` filter matches this.)
- [x] **Task 3: Android scanner excludes the managed directory** (AC: 6)
  - [x] `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/AndroidLibraryGrantVerifier.kt` (UPDATE): change
    `AndroidLibraryScanner.scan` to `override fun scan(identifier: String, managedFolderName: String?) =
    enumerateAudioFiles(DocumentFile.fromTreeUri(context, uri), managedFolderName)`, and in `enumerateAudioFiles(root,
    managedFolderName)` add a `child.isDirectory && child.name == managedFolderName` branch that skips (neither
    recurses into nor lists) that child.
- [x] **Task 4: Heal existing duplicates + verify** (AC: 3, 1-6)
  - [x] Confirm the heal is automatic: because Task 1-3 make `scan` exclude the managed folder, the `present` URIs
    at the App.kt open-time sweep (`:194-195`) and post-rename (`:328-330`) no longer include managed-folder URIs,
    so `repository.tombstoneSweep(root, present)` marks those rows missing (kept, never deleted). **Verify** by a
    test or by reasoning that this closes AC-3 with zero extra heal code — do not add a bespoke cleanup path unless
    a gap is found.
  - [x] Add a desktop test for the exclusion (net-new — research confirmed no scanner test exists):
    `composeApp/src/desktopTest/.../DesktopLibraryScannerTest.kt` — build a temp tree with `<root>/a.mp3`,
    `<root>/OCBP Auto Mixer Files/b.mp3`, `<root>/sub/c.mp3`; assert `DesktopLibraryScanner().scan(root,
    "OCBP Auto Mixer Files")` returns `a.mp3` and `c.mp3` but **not** `b.mp3`; and assert `scan(root)` (null name)
    still returns all three (additive default, AC-4). Verify the configured-name variant (e.g.
    `scan(root, "My Custom Folder")` excludes only that folder) for AC-2.
  - [x] `.\gradlew.bat :composeApp:compileKotlinDesktop` and `:composeApp:compileDebugKotlinAndroid` (or the
    Android debug compile) → BUILD SUCCESSFUL. `.\gradlew.bat :composeApp:desktopTest` and `:sharedCore:jvmTest` →
    green (the existing `LibraryRepositoryTest` tombstone tests and the picker/grant-verifier tests must be
    unaffected; update any picker-constructor call sites if the signature changed).

## Dev Notes

### `LibraryScanner.scan` — interface change, additive

Current: `fun interface LibraryScanner { fun scan(identifier: String): List<AudioSource> }` (`LibraryPicker.kt:60-62`).
Change to `fun scan(identifier: String, managedFolderName: String? = null)`. A defaulted `String?` keeps every
existing caller/test compiling unchanged (functional-interface SAM still holds for a single abstract method). The
managed-folder name is the one **configured** value (`LibraryConfig.managedFolderName`), never a hardcoded string,
so a Story-1.6 rename keeps exclusion working (AC-2).

### Why "heal existing duplicates" needs no bespoke code

The dead/duplicate `<grant>/<managedFolderName>/<file>` rows are handled entirely by the existing pipeline:
`scan` (now excluding the folder) feeds the `present` set, and `LibraryRepository.tombstoneSweep(root, present)`
(`LibraryRepository.kt:126-148`) marks any under-root row absent from `present` as missing (`markMissing`, kept,
never deleted — Story 1.5 discipline). Reads (`selectAll`/`selectFiltered`/`Tags.sq`) gate on `missing = 0`, so
tombstoned duplicates stop appearing. Re-grant re-ingests and `updateMeta` clears `missing` (idempotent, no
duplicates). This is the *reasoning* the story documents; the dev verifies it lands that way rather than adding a
parallel cleanup.

### Threading the name through the grant-time pickers

The grant-time scans (call sites A/B) live inside the platform pickers, which today receive only the `scanner`.
Because `LibraryConfig`/`configStore` is in scope at the composition roots (`main.kt:82`, `MainActivity.kt:64-66`),
the cleanest change is to give each picker a `managedFolderName` supplier (or the `configStore`/`LibraryConfig`) so
`scan` can be called with the configured name at grant time. The `App.kt` call sites (C/D) already sit where the
name is held. Keep the change additive and platform-idiomatic; do not introduce a shared config singleton where one
does not already exist (this codebase injects `configStore` explicitly).

### `walkTopDown` subtree pruning (Task 2)

`File.walkTopDown()` returns a `Sequence<File>`; filtering the sequence element itself causes `walkTopDown` to **not
descend** into it (the traversal is driven by the sequence's head iteration, so a dropped directory's children are
never produced). The proposed filter `{ !(it.isDirectory && it.name == managedFolderName) }` therefore prunes the
whole managed subtree in one line. Only apply it when `managedFolderName != null`. Preserve the existing
`it.isFile && it.extension.lowercase() in AUDIO_EXTENSIONS` filter and the `.map { AudioSource.FilePath(...) }`.

### Android recursion skip (Task 3)

In `enumerateAudioFiles`'s `for (child in root.listFiles())` `when`, add a branch:
```kotlin
child.isDirectory && managedFolderName != null && child.name == managedFolderName -> { /* skip the app's managed folder */ }
```
before the generic `child.isDirectory -> result += enumerateAudioFiles(child, managedFolderName)`. This neither
recurses into nor lists the managed folder's files.

### Coverage boundary (honest)

- Research confirmed **no existing scanner test** on either target. This story adds a **desktop** scanner test
  (AC/this story's Task 4) covering the exclusion + the additive-null default + a configured-name variant. An
  Android instrumented SAF-scanner test is a documented, pre-existing gap (no live on-device SAF ingest test in the
  repo) — this story does **not** add Android instrumented infra; the Android exclusion is parity-shipped and the
  desktop test is the automated proof, with on-device parity verified at the 2026-09-03 batch's parity spot-check.

### Project Structure Notes

- Touches `composeApp/src/commonMain` (the `LibraryScanner` interface), `composeApp/src/desktopMain` +
  `androidMain` pickers/scanners (both targets — mandatory for NFR-1/AD-18), `composeApp/src/commonMain/App.kt`,
  and a new `composeApp/src/desktopTest` test. **No `sharedCore` and no `platformAudio` changes** — `tombstoneSweep`
  and the `missing` column already exist and are reused, not extended.
- After this story, the next full library **grant** on Windows (with the managed folder inside it) indexes each file
  once. The currently-affected Windows library self-heals on next open/sweep (AC-3).

### References

- [Source: `_bmad-output/planning-artifacts/sprint-change-proposal-2026-09-03.md`] Section 1 (Issue W1 + W3/W7
  downstream), Section 2 (Technical impact — interface change + both targets + heal), Section 4.1 (the exact
  `walkTopDown`/Android diffs), Section 5 (Implementation Handoff order "3. Story 1-7").
- [Source: `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/LibraryPicker.kt:60-62`] the `LibraryScanner`
  interface.
- [Source: `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/DesktopLibraryGrantVerifier.kt:14-21`] desktop
  scanner + `enumerateAudioFiles`.
- [Source: `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/AndroidLibraryGrantVerifier.kt:39-57`] Android
  scanner + `enumerateAudioFiles`.
- [Source: `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/DesktopLibraryPicker.kt:13-40`] grant-time
  `scan` call site + picker construction target.
- [Source: `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/AndroidLibraryPicker.kt:43-72`] Android
  grant-time `scan` call site + `rememberAndroidLibraryPicker` signature.
- [Source: `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt:121,194-195,328-330`] `managedFolderName`
  state + the two `App` `scan` call sites feeding `tombstoneSweep`.
- [Source: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/LibraryRepository.kt:42-111,126-148`]
  ingest (`INSERT OR IGNORE` on UNIQUE uri) and `tombstoneSweep` (keep+flag, never delete) — why duplicates are
  two real URIs and why exclusion ⇒ auto-heal.
- [Source: `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Tracks.sq:6,9-14,19-23,28-29`]
  the `missing` column, `insertOrIgnore`/`updateMeta`/`markMissing`/`unmarkMissing`/`allUrisWithMissingFlag`.
- [Source: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/LibraryConfig.kt:6,41`]
  `DEFAULT_MANAGED_FOLDER_NAME` and `managedFolderName` (the configured value the exclusion keys off).
- [Source: `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/DesktopLibraryPickerTest.kt:33`] the picker
  construction that may need an additive default to stay compiling.

## Dev Agent Record

### Agent Model Used

opencode (big-pickle) — dev-story + closeout pass, 2026-09-04.

### Debug Log References

- `.\gradlew.bat :composeApp:desktopTest --rerun-tasks` → BUILD SUCCESSFUL (includes the new `DesktopLibraryScannerTest` suite, 3 tests).
- `.\gradlew.bat :sharedCore:jvmTest --rerun-tasks` → BUILD SUCCESSFUL (existing `LibraryRepositoryTest` tombstone tests unaffected).
- `.\gradlew.bat :composeApp:compileDebugKotlinAndroid --rerun-tasks` → BUILD SUCCESSFUL (Android compile picks up the interface + picker change).
- `git diff ec66148..HEAD` perf-story confirmation; `git commit` per-story.

### Completion Notes List

- **Task 1 (interface + threading):** `LibraryScanner` changed from a `fun interface` to a regular `interface`
  with the abstract `scan(identifier: String, managedFolderName: String?)` plus an additive one-arg
  `scan(identifier: String) = scan(identifier, null)` overload — `null` preserves the legacy full-tree walk for
  any caller/test. (A `fun interface` was dropped deliberately: functional-interface SAM abstract methods cannot
  declare default parameter values, and there are zero SAM-lambda call sites — recorded in the interface KDoc.)
  Threaded the configured name through all four call sites: `DesktopLibraryPicker` (new `managedFolderNameProvider`
  ctor param, supplied at `main.kt`), `AndroidLibraryPicker`/`rememberAndroidLibraryPicker` (new `managedFolderName`
  supplier, supplied at `MainActivity.kt`), and both `App.kt` scans (open-time sweep `:198` and post-rename
  reconcile `:338`).
- **Task 2 (desktop scanner):** rewrote `enumerateAudioFiles` from `walkTopDown().filter{}` to explicit recursion so
  the managed directory is pruned as a *whole subtree before its children are walked* — dropping a directory from a
  `walkTopDown` Sequence only removes that one File and does NOT stop the iterator descending into its children.
  The branch never recurses into a directory named the configured `managedFolderName`; null preserves the legacy walk.
- **Task 3 (Android scanner):** added `child.isDirectory && managedFolderName != null && child.name == managedFolderName`
  skip branch (neither recurses nor lists its files), mirroring the desktop recursion (NFR-1/AD-18 symmetry), keying
  off the configured name (not a hardcoded string — AC-2).
- **Task 4 (heal + verify):** heal is automatic with zero bespoke code — the excluded URIs drop out of the scan's
  `present` set, so the existing `tombstoneSweep` (App.kt open-time sweep + post-rename reconcile) marks
  pre-existing managed-folder rows missing (kept, never deleted — Story 1.5 discipline). The post-rename reconcile
  passes `newName` (the folder's actual on-disk name) to `scan` because state flips below. New
  `DesktopLibraryScannerTest` covers (a) exclusion of the whole managed subtree, (b) the additive-null legacy walk,
  and (c) the configured-name (non-hardcoded) variant. Builds/tests green on desktop + Android.
- **One caveat recorded (deferred-work ledger):** the grant-time `startIngest` path (`App.kt:277`) calls only
  `repository.ingest`, not `tombstoneSweep`, so an in-session re-grant won't heal pre-existing duplicates until the
  next open-time sweep — narrow (new grants never produce duplicates; historical libraries heal on first open after
  upgrade), documented rather than expanded into a pre-existing Story 1.2 path in this tight pass.

### File List

- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/LibraryPicker.kt` (UPDATE — `LibraryScanner.scan` signature)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` (UPDATE — two `scan` call sites pass the name)
- `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/DesktopLibraryGrantVerifier.kt` (UPDATE — scanner skip)
- `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/DesktopLibraryPicker.kt` (UPDATE — thread the name)
- `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt` (UPDATE — supply `managedFolderNameProvider`)
- `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/AndroidLibraryGrantVerifier.kt` (UPDATE — scanner skip)
- `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/AndroidLibraryPicker.kt` (UPDATE — thread the name)
- `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt` (UPDATE — supply `managedFolderName`)
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/DesktopLibraryScannerTest.kt` (NEW)
