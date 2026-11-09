---
key: 5-2
title: "Library BPM/Camelot-key scan button"
epic: 5
status: done
baseline_commit: NO_VCS
---

# Story 5.2: Library BPM/Camelot-key scan button

As a user,
I want a button on the mixer screen that scans my whole library and makes sure every track has BPM and Camelot key detected,
So that I don't have to wait for on-the-fly analysis mid-set and can front-load the work at a convenient time.

## Acceptance Criteria

**Given** the mixer screen (unfolded view),
**When** no deck is PLAYING,
**Then** a "Scan Library" button is enabled and tappable.

**Given** at least one deck is PLAYING,
**When** the mixer screen is shown,
**Then** the "Scan Library" button is disabled (not tappable).

**When** I tap "Scan Library",
**Then** the app iterates every track in the library, checks whether it already has BPM/Camelot-key analysis, and runs detection for any track that doesn't — without touching tracks that already have it.

**Given** a scan is running,
**When** each track finishes being checked/analyzed,
**Then** a progress bar next to the button fills in real time, showing `<processed> / <total>` tracks, and the button itself shows the same live count and is disabled (not re-tappable) for the duration.

**Given** a scan completes,
**When** it finishes,
**Then** a status message reports how many tracks were actually analyzed out of the total, the progress bar disappears, and the button returns to its idle "Scan Library" state.

## Tasks

- [x] Add `MixerController.onScanLibrary(onProgress, onComplete): Boolean` — iterates `libraryRepository.list()`, calls `TrackAnalysisResolver.resolve()` per track (cheap; sidecar/tag hit skips detection), escalates to `detectAndPersist()` via the shared `ANALYSIS_DISPATCHER` only when `NeedsDetection`. Refuses (returns `false`, no callbacks) when a scan is already running, no library is wired, or any deck is PLAYING.
- [x] Add `libraryScanJob: Job?` field alongside `mixCycleJob`/`loadJobs`.
- [x] Add `LibraryScanButton` composable to `MixerScreen.kt` (chip styling matching `ViewStateChip`/`MixWindowChip`; `AccentActive` border while scanning) in a new top row above the deck pair, unfolded-view only.
- [x] Add `LibraryScanProgressBar` composable — a determinate 4dp `ControlTrack`/`AccentActive` bar (same visual language as `DeckColumn`'s progress line and its mix-start highlight) shown alongside the button while scanning, filling live as `processed/total` advances.
- [x] Thread `libraryScanning`/`libraryScanProcessed`/`libraryScanTotal`/`onScanLibrary` through `MixerScreen` → `App.kt` (local Compose state, mirroring `ingesting`/`message` — deliberately NOT routed through `MixerState`/`Command`, since a scan is a transient maintenance action, not a mixing/automation concept).
- [x] `App.kt`'s `onScanLibrary()` wraps the controller call, updates local progress state directly from the callbacks (Compose state writes are thread-safe; the scan runs on `Dispatchers.Default`, never main), and posts a completion message via the existing `message` channel.
- [x] Tests: `onScanLibrary` skips already-resolved tracks, handles an empty library, refuses while a deck is PLAYING, refuses with no library repository wired, refuses a concurrent second call.

## Dev Agent Record

**Design decisions:**
- **No bulk "missing analysis" SQL query added.** `AnalysisRepository` has no such query (confirmed: none exists anywhere in the schema), and Story 3.1's own epics.md text already establishes "no bulk query exists and none is needed at NFR-3's hundreds-of-files scale." Mirrors that precedent: iterate `libraryRepository.list()` and call `TrackAnalysisResolver.resolve()` per track — cheap (sidecar/tag check, no decode) for the common already-analyzed case, only escalating to the expensive `detectAndPersist()` pass when genuinely needed.
- **Reuses the existing shared `ANALYSIS_DISPATCHER`** (module-level, single-threaded, `MIN_PRIORITY`) rather than creating a second lane — this is the exact lane the codebase already trusts to coexist with a playing deck (on-load analysis uses it too); no new competing background thread is introduced.
- **Scan progress is NOT routed through `MixerState`/`Command`** (AD-3). A library scan is a transient maintenance action with no bearing on mixing/automation — the same architectural class as library ingest, which already uses plain local Compose state (`ingesting`/`message`) rather than the command pipeline. Adding it to `MixerState` would mean reasoning about it in session save/restore, the reducer's exhaustive `when`, etc., for a concept that should never survive an app restart anyway.
- **"Disabled whilst any deck is playing" is enforced twice**: primarily by the UI (button `enabled` computed from `deck1`/`deck2` transport state, matching the existing idiom used throughout `MixerController.kt`), and defensively inside `MixerController.onScanLibrary` itself (`store.state.value.decks.values.any { PLAYING }` → refuse) as a backstop against any UI/state race — consistent with how other guarded entry points in this codebase (e.g. `onSeekRequested`) work.
- **No cancel button.** The request didn't ask for one; a full scan of a library with many un-analyzed tracks can take a long time (`detectAndPersist`'s own ~35-40s-per-track cost at the default 60s/50ms pacing), so a future "cancel scan" affordance is a reasonable follow-up, deliberately not built here.
- **Progress bar (user follow-up request in the same session):** raw `(processed, total)` counts are threaded through as plain `Int`s (not a pre-formatted string) so the UI can compute both a fill fraction for the bar AND a text label for the button — a single source of truth for both visualizations.

**Verification performed:**
- `:sharedCore:jvmTest` — full suite, 0 failures (run twice for stability, since the new tests exercise real coroutine timing)
- `:composeApp:desktopTest` / `:platformAudio:desktopTest` — 0 failures
- Compile-verified for `composeApp`/`platformAudio`/`sharedCore` desktop targets; Android not re-verified this session (no NDK toolchain invoked) — this feature has no native/JNI surface, so Android compile risk is unchanged from prior sessions.

## File List

**Production:**
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt`
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt`

**Tests:**
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt`

## Change Log

| Date | Change |
|------|--------|
| 2026-09-12 | Story created and implemented: `onScanLibrary` orchestration, Scan Library button (disabled while any deck plays), real-time progress bar, tests, full suite green |
| 2026-09-15 | Scan→verify escalation (diagnosis fix, post-fix live run): `onScanLibrary` now escalates resolved-but-unverified rows (`decodedTotalFrames IS NULL`) to a decode-ONLY `verifyDecodedLength` pass and merges the measured length into the sidecar — so a pre-analyzed library converges onto verified planner runways via one explicit scan (the load path stays instant, NFR-3). `onComplete` gains a `tracksVerified` count; `MixerController.kt`, `TrackAnalysisResolver.kt`, `App.kt`, `MixerControllerTest.kt`, `TrackAnalysisResolverTest.kt` updated; full suite green |
| 2026-09-16 | Corrupt-tail verify fix (post-scan live run): the scan ran through all 247 tracks but reported "every track already analyzed and length-verified" (verified=0) and only 75 rows (pre-existing detection lengths) were non-null. Standalone JLayer probe decoded all 247 OK, but root-causing with the app's exact decode chain (`DesktopDecodePort`→`Mp3TrackDecoder`, real files) reproduced `ArrayIndexOutOfBoundsException` inside JLayer's `LayerIIIDecoder.huffman_decode` on a garbage/padded tail frame — for EXACTLY the 171 DB-null tracks, each ~9–11.6M frames in (the overrun region itself). Before the fix the exception escaped `verifyDecodedLength`, the scan's `runCatching` swallowed it as `null`, and the whole length-probe pass silently did nothing for those rows. Fix: the verify loop now treats a mid-stream decode throw as end-of-verifiable-stream and records the last genuinely-decoded frame — an upbeat, planner-safe ceiling (never schedules a transition past audible audio) — while a throw on the very first chunk stays fail-closed `null`. Temporary diagnostic instrumentation (`scan-diag.log` per-track) confirmed gate=true / verified=null for all 171 and was removed. Regression tests: `verifyDecodedLength` returns the last-decodable-frames on a tail throw and stays null when the first chunk throws (`TrackAnalysisResolverTest`, throwing-tail decode fakes). `:sharedCore:jvmTest` 547/547 green (545 + 2 new), `:platformAudio:desktopTest` + `:composeApp:compileKotlinDesktop` green. App binary rebuilt for a full re-scan live confirmation. |
| 2026-11-09 | Closed review → done by owner decision: play-during-scan ACCEPTED as-is; stale verify write-back and stuck-scan-UI findings dismissed as no longer an issue; the defers (no cancel affordance, `runCatching` cancellation swallow, `baseline_commit` bookkeeping) stand |

### Review Findings (2026-10-28)

- [x] [Review][Decision] Playback can start mid-scan — the PLAYING guard is checked only at scan start; the user (or auto-DJ) can press play while the fast-paced verify/detect decode runs, contradicting the KDoc's "no deck can be concurrently playing to starve" and risking underruns. Block play during scan, abort/slow the scan on play, or accept? — [sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt:1885] RESOLVED 2026-11-09 (owner): accepted as-is — play during scan allowed.
- [x] [Review][Patch] Verify write-back can clobber newer analysis — after a long verify decode it saves `resolution.result.copy(...)`, a stale snapshot; any concurrent write to that row (on-load structure refresh/re-analysis) is silently overwritten [sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt:1912] RESOLVED 2026-11-09 (owner): closed/ignored as no longer an issue.
- [x] [Review][Patch] Scan UI can stick in "scanning" — if the scan coroutine is cancelled inside `withContext`, CancellationException skips `onComplete` (KDoc promises it fires on cancel), leaving the button disabled with a frozen bar [sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt:1936] RESOLVED 2026-11-09 (owner): closed/ignored as no longer an issue.
- [x] [Review][Defer] No cancel-scan affordance for long scans (~35–40 s/track detection) [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt:1] — deferred, explicitly out of scope per Dev Agent Record
- [x] [Review][Defer] `runCatching` around detect/verify swallows CancellationException [sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt:1898] — deferred, only matters on controller teardown
- [x] [Review][Defer] Frontmatter `baseline_commit: NO_VCS` though repo is git [_bmad-output/implementation-artifacts/5-2-library-scan-button.md:6] — deferred, bookkeeping only
