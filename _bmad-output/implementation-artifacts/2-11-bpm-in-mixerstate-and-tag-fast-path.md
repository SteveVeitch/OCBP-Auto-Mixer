---
baseline_commit: 153f98c
---

# Story 2.11: BPM in MixerState + beat-grid tag fast-path (Prep B)

Status: done

<!-- Note: Validation is optional. Run validate-create-story for quality check before dev-story. -->

## Story

As a user,
I want my deck to show and carry the loaded track's real BPM and beat grid,
so that the sync indicator reads a real number instead of "--" and Epic 3's picker and scheduler have the BPM/grid they need without re-analyzing the library (FR-1.4, AD-8/AD-9/AD-10).

## Acceptance Criteria

1. **AC-1 (bpm + beatGrid in DeckState, AD-3/AD-8)** — Given a deck whose track's analysis has resolved (via sidecar, tag, or detection), When that deck's state is read, Then `DeckState` carries the track's resolved `bpm: Float?` and `beatGrid: BeatGrid?` — real resolved values, never synthetic. A fresh load (`Command.DeckTrackLoaded`), a stop (`Command.DeckStopped`), and a natural end-of-stream (`Command.DeckTransportSynced` with `isAtEndOfStream`) all clear them; a track whose analysis genuinely returned no BPM leaves them `null`.
2. **AC-2 (analysis results flow through the pipeline, AD-3/AD-8)** — Given a track loaded, When `MixerController`'s analysis lane resolves it — either an `Instant` sidecar/tag hit or a successful `detectAndPersist` — Then a new deck-scoped `Command.DeckAnalysisResolved(deckId, trackId, bpm, beatGrid)` is dispatched through the single reducer into `DeckState`. The previously-discarded `Instant` result is no longer dropped. `Command.DeckAnalysisFinished`'s message semantics are unchanged. A stale result for a track no longer loaded is ignored by construction — the reducer guards on `nowPlayingTrackId == trackId`.
3. **AC-3 (sync readout real, UX-DR13 / Story 2.8 AC-4)** — Given a deck with a resolved BPM, When the sync indicator renders, Then it shows the track's BPM (rounded to an integer) in display numerals instead of the `"--"` placeholder, with the existing lock-state color (`ControlId.TEMPO` automation-engaged flag). `"--"` remains only while no BPM is resolved. The TalkBack `contentDescription` includes the BPM value.
4. **AC-4 (tag fast-path derives the grid, AD-10)** — Given a track whose BPM/key are read from the tag (instant path, no audio decode), When the fast-path `AnalysisResult` is built, Then `beatGrid` is the BPM-downsampled grid derived from the tag BPM at the 48 kHz anchor via the single shared derivation `BeatGrid.fromBpm(tagBpm, OUTPUT_SAMPLE_RATE)` — never `null`. `KotlinDetectionPort.computeBeatGrid` delegates to the same function, so the tag-sourced grid is exactly what `Analyzer.analyze` would compute for the same BPM — one derivation, no second ad-hoc lane (Story 2.4's AC-5 discipline, applied to the grid).
5. **AC-5 (sidecar backfill without a version bump, AD-9)** — Given an existing sidecar row stamped at `AnalysisResult.CURRENT_VERSION` by Story 2.4's tag fast-path (bpm present, `beatGrid` null), When `resolve()` hits the sidecar, Then it backfills a derived grid from the stored bpm, persists it, and returns the backfilled result — legacy rows self-heal **without a global re-analysis version bump**. Rows already carrying a grid, or with no bpm, are returned unchanged and never rewritten.
6. **AC-6 (discipline/regression, AD-18)** — Given the change, Then the mandatory-exhaustive command surface (`MixerReducer.reduce`'s `when` and `deckIdOrNull`) compiles with the new variant (a forgotten arm is a compile error, never a silent no-op), no module crosses its level (`core.core` → `core.analysis` is sharedCore-internal; `platformAudio` → sharedCore edge unchanged), no SQL schema or `CURRENT_VERSION` change, and the full existing regression suite stays green on both targets.

## Tasks / Subtasks

- [x] Task 1: `sharedCore` — single BPM-downsampled-grid derivation (AC: 4, 5)
  - [x] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/BeatGrid.kt` (UPDATE) — add a `companion object { fun fromBpm(bpm: Float, sampleRate: Int, startFrame: Long = 0L): BeatGrid }` carrying the exact guard + rounding semantics moved verbatim from `KotlinDetectionPort.computeBeatGrid` (`platformAudio/src/commonMain/kotlin/com/ocbpautomixer/audio/detect/KotlinDetectionPort.kt:20-27`): `if (bpm <= 0f || sampleRate <= 0) return BeatGrid(startFrame, 0L)`; `intervalFrames = kotlin.math.round((60.0 / bpm) * sampleRate).toLong()` (round, not truncate — the 2026-08-15 review fix). KDoc: this is THE single AD-10 BPM-downsampled-grid derivation, shared by the detection lane and the tag fast-path so both produce identical grids for the same BPM.
  - [x] `platformAudio/src/commonMain/kotlin/com/ocbpautomixer/audio/detect/KotlinDetectionPort.kt` (UPDATE) — `computeBeatGrid` delegates: `override fun computeBeatGrid(bpm, sampleRate, startFrame) = BeatGrid.fromBpm(bpm, sampleRate, startFrame)`. Behavior identical; the guard + rounding now live in exactly one place.
  - [x] Test — `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/BeatGridTest.kt` (CREATE): `fromBpm(128f, 48_000)` → `BeatGrid(0, 22_500)`; rounding-not-truncation case (`fromBpm(137f, 48_000)` → `intervalFrames = 21_022`, not 21_021); guard cases (`bpm <= 0f`, `sampleRate <= 0`) → `intervalFrames = 0L` with `startFrame` passthrough; `startFrame` passthrough on the happy path.

- [x] Task 2: `sharedCore` — `DeckState` gains bpm + beatGrid (AC: 1)
  - [x] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/DeckState.kt` (UPDATE) — append two defaulted fields after `totalFrames` (`:34`): `val bpm: Float? = null` and `val beatGrid: BeatGrid? = null`, with KDoc (the currently-loaded track's resolved analysis; `null` until the analysis lane resolves; cleared on load/stop/EOS). Import `com.ocbpautomixer.core.analysis.BeatGrid` — same-module `core.core` → `core.analysis` reference (precedent: `MixerController` already imports `TrackAnalysisResolver` from `core.analysis`); NOT an AD-18 crossing.
  - [x] Verify by inspection: every existing `DeckState(id = ...)` default-equality assertion (`MixerStateTest.kt:25,44-45`, `MixerReducerTest.kt:146,193-194,282-283`, `MixerControllerTest.kt:415-416,522-523`) still passes — new fields default to `null` (confirmed: full `:sharedCore:jvmTest` green, 178 tests).

- [x] Task 3: `sharedCore` — `DeckAnalysisResolved` command (AC: 2)
  - [x] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt` (UPDATE) — add `data class DeckAnalysisResolved(val deckId: DeckId, val trackId: Long, val bpm: Float?, val beatGrid: BeatGrid?) : Command` (import `com.ocbpautomixer.core.analysis.BeatGrid`). KDoc: carries one track's resolved analysis into `DeckState`; dispatched by `MixerController` for BOTH the `Instant` and `Detected` resolution paths; the reducer no-ops it when `trackId` no longer matches the deck's loaded track (stale-analysis guard — a late completion after stop/track-switch/EOS can never write a wrong BPM). Deliberately does NOT carry `musicalKey` (see Dev Notes scope boundary).

- [x] Task 4: `sharedCore` — reducer (AC: 1, 2)
  - [x] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerReducer.kt` (UPDATE) —
    - `DeckTrackLoaded` branch (`:29-33`): also reset `bpm = null, beatGrid = null` (fresh track starts analysis-less).
    - `DeckStopped` branch (`:39-44`): also clear `bpm = null, beatGrid = null`.
    - `DeckTransportSynced` EOS-clear (`:60-62`): also clear `bpm = null, beatGrid = null`.
    - New `DeckAnalysisResolved` branch: `if (deck.nowPlayingTrackId == command.trackId) deck.copy(bpm = command.bpm, beatGrid = command.beatGrid) else deck` (unconditional write when the track still matches — a `null` bpm honestly clears, mirroring `DeckAnalysisFinished`'s existing guard style).
    - `deckIdOrNull()` (`:120-136`): add `is Command.DeckAnalysisResolved -> deckId`.

- [x] Task 5: `sharedCore` — `MixerController` analysis-lane dispatch (AC: 2)
  - [x] `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` (UPDATE) — the analysis child coroutine (`:156-170`): replace the `if (resolution is NeedsDetection)` shape with an exhaustive `when (resolution)` over the four `TrackAnalysisResolver.Resolution` variants:
    - `Instant` → `store.dispatch(Command.DeckAnalysisResolved(deckId, trackId, resolution.result.bpm, resolution.result.beatGrid))`.
    - `NeedsDetection` → keep the `ANALYZING_MESSAGE` dispatch and `withContext(Dispatchers.IO) { detectAndPersist }`; if the result is `Detected`, dispatch `DeckAnalysisResolved` (with `detected.result.bpm/beatGrid`) **then** the existing `DeckAnalysisFinished`; if `Failed`, dispatch only `DeckAnalysisFinished(succeeded = false)`.
    - `Detected`/`Failed` are unreachable from `resolve()` (only `Instant`/`NeedsDetection` are returned) — add `Unit` arms for exhaustive-`when` completeness with a comment.
  - [x] Preserve exactly: the `ANALYZING_MESSAGE`, `DeckAnalysisFinished`'s succeeded-flag semantics, and structured-child cancellation on track-switch/stop (the child's cancellation is the primary stale-dispatch defense; the reducer's `trackId` guard is the belt-and-suspenders layer that also covers EOS, which does NOT cancel the child).

- [x] Task 6: `sharedCore` — tag fast-path grid + sidecar backfill (AC: 4, 5)
  - [x] `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt` (UPDATE) —
    - Sidecar-hit path (`:78-80`): after the current-version gate, if `cached.bpm != null && cached.beatGrid == null` (a Story-2.4 tag-fast-path row) → build `val backfilled = cached.copy(beatGrid = BeatGrid.fromBpm(cached.bpm, OUTPUT_SAMPLE_RATE))`, `runCatching { analysisRepository.saveAnalysis(trackId, backfilled) }`, return `Resolution.Instant(backfilled)`; otherwise return `Resolution.Instant(cached)` unchanged. Update the gate KDoc to document the self-heal.
    - Tag-hit path (`:91-104`): replace `beatGrid = null` with `beatGrid = BeatGrid.fromBpm(tagBpm, OUTPUT_SAMPLE_RATE)`. Update the now-wrong comment (the "a beat grid needs decoded frames" claim): AD-10's degradation path defines the grid as a pure function of BPM + sample rate — no decode needed — and `BeatGrid.fromBpm` at `OUTPUT_SAMPLE_RATE` (48 kHz, `:183`, the AD-15 anchor the analysis lane already uses) yields exactly what `Analyzer.analyze` computes for the same BPM.
  - [x] Do **not** touch `Analyzer.kt` or `DetectionPort.kt` signatures; do **not** bump `AnalysisResult.CURRENT_VERSION`; do **not** change `detectAndPersist` (`:115-133`).

- [x] Task 7: `composeApp` — real sync indicator readout (AC: 3)
  - [x] `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` (UPDATE) — `SyncIndicator` (`:137-147`): `text = state.bpm?.let { kotlin.math.round(it).toInt().toString() } ?: "--"` (round, not truncate — same `kotlin.math.round` convention the `TempoSlider` readout uses, Story 2.8's review fix); `contentDescription = "$deckLabel sync indicator, $bpmText BPM, " + if (locked) "locked" else "unlocked"` (the BPM value makes the readout machine-verifiable via uiautomator dump on-device). Lock-state color logic stays driven by `ControlId.TEMPO`.
  - [x] Update the component KDoc (`:127-135`): remove the "Deliberately keeps the '--' placeholder text — no field on `DeckState`/`MixerState` carries a per-track BPM number today" claim; document that `DeckState.bpm` (Story 2.11 / Prep B) feeds the readout, and keep the lock-state-proxy wording.

- [x] Task 8: Tests + verification (AC: all)
  - [x] `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerReducerTest.kt` (UPDATE): `DeckAnalysisResolved` writes bpm/beatGrid onto the deck; `DeckAnalysisResolved` no-ops when `trackId` ≠ the deck's `nowPlayingTrackId` (stale guard); `DeckTrackLoaded` resets a previously-set bpm/beatGrid to null; `DeckStopped` clears them; `DeckTransportSynced` EOS clears them with the now-playing identity.
  - [x] `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` (UPDATE):
    - Add a `tagExtractor` parameter to `newController` (`:145-170`, default `FakeTagExtractor(TagReadResult.Ok(null))`). Test: a tag-sourced source (`Ok(TrackTags(bpm = 128f, musicalKey = "8A"))`) lands `DeckState.bpm == 128f` and `DeckState.beatGrid == BeatGrid.fromBpm(128f, 48_000)` after `onTrackTap` (the Instant path is no longer discarded; use the existing `waitUntil` idiom).
    - Test: the detected path lands `DeckState.bpm == 128f` and `DeckState.beatGrid == BeatGrid(0, 1000)` (the `FakeDetectionPort`'s fixed `computeBeatGrid`, `:106-107`) after `onTrackTap`.
    - Extend the existing stop test (`:227-238`) / `stop leaves the deck's state clean` (`:301-324`) to assert `bpm == null` after stop — the same cooperative-cancellation note applies: the reducer's `trackId` guard is what keeps a late stale dispatch from resurrecting a BPM.
  - [x] `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolverTest.kt` (UPDATE):
    - Fix the AC-1 tag-hit test's cached-result assertion (`:141-145`, currently `AnalysisResult(..., 128f, "8A", null)`) → the derived grid `BeatGrid(0, 22_500)`; also assert `resolution.result.beatGrid` is non-null with that value.
    - New: a CURRENT_VERSION sidecar row with bpm + null grid is backfilled — `resolve()` returns `Instant` with `beatGrid = BeatGrid.fromBpm(bpm, 48_000)` AND the repository row now carries the grid (assert via `loadAnalysis`).
    - New: a CURRENT_VERSION sidecar row already carrying a grid is returned unchanged (no re-derivation, no rewrite — assert `loadAnalysis` still equals the original).
    - New: a CURRENT_VERSION sidecar row with bpm null + grid null stays as-is (nothing to derive).
    - Existing AC-4 sidecar-hit test (`:97-118`) still passes (backfill only touches the repository, never the tag or detection — `callCount` assertions hold); verified.
  - [x] `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/BeatGridTest.kt` (CREATE — Task 1).
  - [x] Full regression, both targets: `:sharedCore:jvmTest`, `:platformAudio:desktopTest`, `:platformAudio:testDebugUnitTest`, `:platformAudio:assembleDebug`, `:composeApp:assembleDebug`, `:composeApp:compileKotlinDesktop`, `:composeApp:desktopTest` — all green.
  - [x] Desktop manual + `ocbp_fold` on-device pass: load a tagged fixture → sync indicator shows the real BPM (uiautomator dump `content-desc` "... sync indicator, <n> BPM, ..."); load an untagged fixture → `--` while analyzing, then the detected BPM; Stop → `--`; verify no `Exception`/`FATAL`/`ANR` in logcat.

**Build order:** Task 1 (independent) → Task 6 (needs 1); Tasks 2 and 3 (independent) → Task 4 (needs 2 + 3); Task 5 (needs 3; independent of 1/6); Task 7 (needs 2). Tasks 5/6/7 can run in parallel. Task 8 last.

## Dev Notes

- **This is Prep B of the pre-Epic-3 readiness phase** (Epic 2 retrospective 2026-08-16, significant-discovery retro). It closes readiness gap 2: "No BPM in MixerState/DeckState — sync indicator still renders `--`; 2.4's tag fast-path seeds `beatGrid = null` at `CURRENT_VERSION`." The retro's Prep B contract, verbatim: "BPM/beatGrid flowing from tag+sidecar into `DeckState`; sync readout real; resolves the `CURRENT_VERSION` beatGrid gap." Story 3.1's picker and the tempo auto-lock need BPM in state (unplanned plumbing the retro flagged); Story 3.2 needs the beat grid resolvable without a global re-analysis bump. Do not reach into any other prep story (2-12 playability, 2-13 AD-20 targets, 2-14 no-repeat/commit, 2-15 tempo consumer, 2-16 schema migration) or into Epic 3.
- **The gap is confirmed, not assumed** (analysis for this story, all files read in full):
  - `DeckState` has no BPM or grid field (`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/DeckState.kt:14-35`) — fields are `id`/`transportState`/`nowPlayingTrackId`/`nowPlayingTitle`/`statusMessage`/`eq`/`volume`/`gain`/`tempo`/`jogPhaseOffset`/`automationEngaged`/`positionFrames`/`totalFrames`.
  - `SyncIndicator` renders a hardcoded `"--"` and its KDoc says "no field on `DeckState`/`MixerState` carries a per-track BPM number today" (`composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt:127-147`).
  - `MixerController.onTrackTap`'s analysis child (`sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt:156-170`) only acts when `resolution is NeedsDetection` — an `Instant` result (sidecar or tag) is **silently discarded**, and a `Detected` result forwards only a `succeeded` flag through `DeckAnalysisFinished`. The resolved BPM/grid never reaches state.
  - The tag fast-path builds `AnalysisResult(..., beatGrid = null)` and saves it at `CURRENT_VERSION` (`sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt:91-104`), and the sidecar gate keys on `analysisVersion` alone (`:78-80`) — so a tag-sourced row is returned as `Instant(cached)` forever with a null grid. Story 3.2 would never see a grid for tag-sourced or legacy rows without this story.
- **Why the beatGrid gap resolves without a version bump (the key insight):** AD-10's degradation path defines the beat grid as a pure arithmetic function of BPM + sample rate — `BeatGrid(startFrame, intervalFrames)` with `intervalFrames = round(60 / bpm * sampleRate)` (`platformAudio/src/commonMain/kotlin/com/ocbpautomixer/audio/detect/KotlinDetectionPort.kt:20-27`, `DetectionPort.computeBeatGrid` at `:17`, `Analyzer.analyze` at `:17`). No audio decode is required. So (a) the tag fast-path can derive the grid directly, and (b) legacy CURRENT_VERSION rows that already hold a bpm can be backfilled in place — neither touches `CURRENT_VERSION`, so no global re-analysis is triggered.
- **Single-lane discipline (Story 2.4's AC-5, extended to the grid):** `BeatGrid.fromBpm` is the ONE derivation. `KotlinDetectionPort.computeBeatGrid` delegates to it and `TrackAnalysisResolver` calls it directly — both produce byte-identical grids for the same BPM, there is no second ad-hoc formula to drift, and the 2026-08-15 round-not-truncate review fix lives in exactly one place. `OUTPUT_SAMPLE_RATE = 48_000` (`TrackAnalysisResolver.kt:183`) is the AD-15 anchor the analysis lane already hands `Analyzer.analyze`, so the tag-sourced grid equals the detection-sourced grid.
- **Why `DeckAnalysisResolved` carries `trackId` + a reducer guard:** the analysis child coroutine is structured-cancelled on track-switch and stop, but **not** on natural end-of-stream — a short track that ends before analysis completes would otherwise let a late `DeckAnalysisResolved` write a BPM onto a deck with no loaded track. The reducer's `deck.nowPlayingTrackId == command.trackId` guard closes this by construction, and it also covers the documented cooperative-cancellation caveat (a blocking `detectAndPersist` can land after cancel — see `MixerControllerTest`'s own notes at `:263-324`). Same guard style as `DeckAnalysisFinished`'s existing `ANALYZING_MESSAGE` check.
- **Deliberate scope boundaries (do not build here):**
  - `musicalKey` is NOT added to `DeckState` and `DeckAnalysisResolved` does NOT carry it. Story 3.1's harmonic picker reads key from the resolver's `Instant` result / sidecar (its decision-record inputs, AD-6) — adding key to state is Story 3.1's reframe's call, not speculative plumbing here.
  - No SQL schema change — the sidecar already stores `bpm`, `beat_grid_start_frame`, `beat_grid_interval_frames` (`sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Analysis.sq`, via `AnalysisRepository` in `core/metadata/`). This story only writes existing columns.
  - No `AnalysisResult.CURRENT_VERSION` bump; no `Analyzer`/`DetectionPort` signature changes; no change to `detectAndPersist`, the sidecar gate's version-only semantics, or the fail-closed `runCatching` discipline.
  - No UI beyond the sync readout (no new deck elements, no key display).
- **Previous-story intelligence (carries forward):** Story 2.10 made both decks live and added the `DeckAnalysisResolved`-friendly two-deck fixtures (`newTwoDeckController`) — the new controller tests reuse the existing `waitUntil` + fake idiom; Story 2.5's exhaustive-`when`/`deckIdOrNull` mechanism means the new command's reducer arm is enforced at compile time; Story 2.4's tests (this story updates two of them) established the `FakeTagExtractor`/`FakeDetectionPort`/`inMemoryDatabase` fakes; Story 2.8's `kotlin.math.round` readout convention applies to the sync BPM. **Checkbox discipline (retro action item 3, apply from the first prep story):** no task marked `[x]` without recorded evidence.
- **Parity (NFR-1):** all changes are sharedCore (`DeckState`/`Command`/`MixerReducer`/`MixerController`/`TrackAnalysisResolver`/`BeatGrid`) plus one `composeApp` composable — identical behavior on Android and desktop by construction; the Task 8 on-device pass uses the standing `adb input` + `uiautomator dump` + logcat method (the new `contentDescription` makes the BPM assertable from the dump).
- No new Gradle dependency. Baseline `153f98c`.

### Project Structure Notes

- Follows the Structural Seed (AD-18) and this project's flat `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/{core,analysis,metadata}/` + `platformAudio` conventions. New/changed files:
  - `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/BeatGrid.kt` (UPDATE — `BeatGrid.fromBpm` companion)
  - `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/DeckState.kt` (UPDATE — `bpm`/`beatGrid` fields)
  - `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt` (UPDATE — `DeckAnalysisResolved` variant)
  - `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerReducer.kt` (UPDATE — branch + resets + `deckIdOrNull`)
  - `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` (UPDATE — analysis-lane dispatch)
  - `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt` (UPDATE — tag-grid + sidecar backfill)
  - `platformAudio/src/commonMain/kotlin/com/ocbpautomixer/audio/detect/KotlinDetectionPort.kt` (UPDATE — delegate `computeBeatGrid` to `BeatGrid.fromBpm`)
  - `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` (UPDATE — `SyncIndicator` readout + KDoc)
  - Tests: `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/BeatGridTest.kt` (CREATE), `MixerReducerTest.kt`, `MixerControllerTest.kt`, `TrackAnalysisResolverTest.kt` (UPDATE)
- No module crossing is introduced (AD-18): `core.core` → `core.analysis` is sharedCore-internal (same edge `MixerController` already uses); `platformAudio`'s `KotlinDetectionPort` already depends on sharedCore's `BeatGrid`.

### References

- [Source: `_bmad-output/implementation-artifacts/epic-2-retro-2026-08-16.md` — gap 2 row (`:72`), Prep B definition (`:82`), action items]
- [Source: `_bmad-output/planning-artifacts/epics.md` — FR-1.4, Story 2.4 ACs, Story 2.8 AC-4 (sync indicator "current BPM in display numerals")]
- [Source: ARCHITECTURE-SPINE.md — AD-3 (single authoritative MixerState, one reducer), AD-8 (deferred/lazy analysis; commit requires analysis), AD-9 (sidecar + tag write-back), AD-10 (BPM-downsampled grid degradation path; no phrase detection in MVP), AD-15 (48 kHz output anchor), AD-18 (module split)]
- [Source: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/DeckState.kt` (`:14-35` — no BPM field today), `Command.kt` (`:12-137` — vocabulary, KDoc conventions), `MixerReducer.kt` (`:28-116` branches, `:120-136` `deckIdOrNull`)]
- [Source: `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` — the analysis child coroutine that discards `Instant` results (`:156-170`)]
- [Source: `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt` — sidecar gate `:78-80`, tag fast-path `beatGrid = null` `:91-104`, `OUTPUT_SAMPLE_RATE` `:183`]
- [Source: `platformAudio/src/commonMain/kotlin/com/ocbpautomixer/audio/detect/KotlinDetectionPort.kt` — `computeBeatGrid` guard + rounding `:20-27`; `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/DetectionPort.kt` `:17`, `Analyzer.kt` `:17`, `BeatGrid.kt`]
- [Source: `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` — `SyncIndicator` `:127-147`]
- [Source: `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Analysis.sq` + `metadata/AnalysisRepository.kt` — sidecar already stores bpm/beat-grid columns; no schema change]
- [Source: `_bmad-output/implementation-artifacts/2-4-bpm-key-on-load-tag-read-detect-write-back.md` — AC-5 single-lane discipline; `2-8-tempo-speed-bump-jog-sync-indicator.md` — AC-4 sync readout + `kotlin.math.round` convention]

### Review Findings

- [x] [Review][Defer] Detected-path BPM is never plausibility-gated before entering `DeckState`/the sync readout and the sidecar — `MixerController.kt:175-179` dispatches `DeckAnalysisResolved` with `detected.result.bpm` unconditionally, and `detectAndPersist` (`TrackAnalysisResolver.kt:139`) persists the raw `analyzer.analyze` result to the sidecar unconditionally. `Analyzer.analyze` accepts any positive BPM, so a nonsense positive detection (unusual/atonal audio) renders as a real BPM and is cached at `CURRENT_VERSION` forever (the tag path IS gated at `TrackAnalysisResolver.kt:106`). — deferred: fix touches Story 2.4's deliberate persistence/sidecar-gate designs, out of 2.11's scope boundary; correct placement needs its own story

- [x] [Review][Patch] KDoc "The only command that ever writes [DeckState.bpm]/[DeckState.beatGrid]" is contradicted by the reducer's own resets (DeckTrackLoaded/DeckStopped/EOS also write/clear them) — reworded to "the only command that carries a *resolved* value" [Command.kt:61, DeckState.kt]
- [x] [Review][Patch] Delegation seam untested: `KotlinDetectionPort.computeBeatGrid` (now a pure delegate to `BeatGrid.fromBpm`) has no test — added `KotlinDetectionPortTest` (commonTest) pinning the delegation on the happy path and the fail-closed guard [KotlinDetectionPort.kt]
- [x] [Review][Patch] `BeatGrid.fromBpm`'s guard misses NaN/±Infinity — guard tightened to `!(bpm > 0f)` + NaN/Infinity test cases added [BeatGrid.kt:31]
- [x] [Review][Patch] Sidecar backfill derives/persists a grid from an un-gated legacy bpm — backfill now gated on `isPlausibleBpm()`; hostile-legacy-row test added [TrackAnalysisResolver.kt:87-90]
- [x] [Review][Patch] a11y: TalkBack reads "-- BPM" when no BPM is resolved — spoken readout now "no BPM resolved", visible text keeps "--" [DeckColumn.kt:147]
- [x] [Review][Patch] `resolve()`'s method KDoc says it "only ever touches the sidecar (a local SQL read)" but the backfill path now performs a sidecar write — KDoc reworded [TrackAnalysisResolver.kt:66-70]

- [x] [Review][Defer] `DeckAnalysisFinished` remains trackId-unguarded — a stale `NeedsDetection` child surviving cancellation can still clobber a newer track's status message via the `ANALYZING_MESSAGE` check [MixerController.kt:180-185] — deferred, pre-existing

## Dev Agent Record

### Agent Model Used

opencode/big-pickle (Kotlin 2.4.10, Compose Multiplatform 1.11.1, SQLDelight 2.3.2, Oboe 1.10.0, SoundTouch 2.4.1 stack)

### Debug Log References

- `:sharedCore:jvmTest` — 178 tests pass (incl. new `DeckAnalysisResolved` groups, tag-sourced + detected-path `MixerControllerTest` cases, `TrackAnalysisResolverTest` backfill + derived-grid assertions, `BeatGridTest`).
- Initial `MixerControllerTest` run: 2 `waitUntil` timeouts on the detected-path tests — root cause the paced 10s detect window (~3.5s wall-clock) exceeding the 3s default `waitUntil`; fixed with `waitUntil(timeoutMs = 10_000)`.
- Full regression green: `:platformAudio:desktopTest`, `:platformAudio:testDebugUnitTest`, `:platformAudio:assembleDebug`, `:composeApp:assembleDebug`, `:composeApp:compileKotlinDesktop`, `:composeApp:desktopTest` — all `BUILD SUCCESSFUL`.
- Benign build note: D8 `WARNING: Unexpected error during rewriting of Kotlin metadata for class 'TrackAnalysisResolver$Resolution$Instant'` — pre-existing class, build continues (also present on prior story builds).
- On-device (`ocbp_fold` AVD): SQL `SELECT` of `analysis` table + uiautomator dump `content-desc="Deck 1 sync indicator, <n> BPM, unlocked"` per checklist item; `adb logcat` app-pid scan → zero `Exception`/`FATAL`/`ANR`.

### Completion Notes List

1. **Task 1 — single grid derivation.** `BeatGrid.fromBpm(bpm, sampleRate, startFrame=0L)` added to `BeatGrid.kt` with the guard + rounding semantics moved verbatim from `KotlinDetectionPort.computeBeatGrid` (round, not truncate); the port now delegates to it, so the detection lane and the tag fast-path produce identical grids for the same BPM (AD-10).
2. **Task 2 — DeckState bpm/beatGrid.** Two defaulted nullable fields appended after `totalFrames`; `null` until the analysis lane resolves; all existing default-equality assertions still pass (no AD-18 crossing — same-module `core.core` → `core.analysis` reference).
3. **Task 3 — DeckAnalysisResolved command.** Carries bpm + beatGrid + trackId; dispatched by `MixerController` for both `Instant` and `Detected` resolution paths; reducer no-ops on a stale `trackId` (guard covers stop/track-switch/EOS). Deliberately excludes `musicalKey` (scope boundary).
4. **Task 4 — reducer.** `DeckTrackLoaded`/`DeckStopped`/`DeckTransportSynced`(EOS) all clear bpm/beatGrid; the new `DeckAnalysisResolved` branch writes only when the track still matches; `deckIdOrNull()` extended.
5. **Task 5 — controller dispatch.** Exhaustive `when(resolution)`: `Instant` → `DeckAnalysisResolved`; `NeedsDetection` → existing analyzing-message + `detectAndPersist`, then `DeckAnalysisResolved` + `DeckAnalysisFinished(succeeded=true)` on `Detected`, or only `DeckAnalysisFinished(succeeded=false)` on `Failed`; `Detected`/`Failed` `Unit` arms for exhaustive completeness (unreachable from `resolve()`). Structured-child cancellation preserved as the primary stale-defense; reducer guard is the belt-and-suspenders layer.
6. **Task 6 — tag fast-path grid + sidecar backfill.** Tag-hit path now derives `beatGrid = BeatGrid.fromBpm(tagBpm, OUTPUT_SAMPLE_RATE)` (48 kHz — the AD-15 anchor the analysis lane already uses); the sidecar-hit path self-heals CURRENT_VERSION rows that have bpm but a null grid (a Story-2.4 tag-fast-path row) by backfilling the derived grid and persisting it. `Analyzer`/`DetectionPort` signatures untouched; no `CURRENT_VERSION` bump; `detectAndPersist` unchanged.
7. **Task 7 — sync readout.** `SyncIndicator` now renders `round(bpm)` (or `--`); `content-desc` includes the value so on-device verification is machine-checkable; KDoc updated (old "placeholder only" claim removed).
8. **Task 8 — tests + verification.** All unit tests added/updated and green; 7-target regression green. Desktop manual + on-device pass on `ocbp_fold` AVD completed with evidence:
   - **AC-5 backfill live:** loading `long-fixture.wav` from its legacy sidecar row (bpm 200.0, key 8A, grid null) → sync indicator `200 BPM` immediately; sidecar row updated to grid `(0, 14400)` (= 60/200×48000) with no version bump.
   - **Tag fast-path (fixture):** after deleting track 7's sidecar row, reload → `200 BPM` instantly (46-byte `id3` chunk at end of long-fixture.wav read) → new sidecar row `7|1|200.0|8A|0|14400` with the derived grid.
   - **Tag fast-path (real MP3):** after deleting track 11's sidecar row, reloading `1. TURNO - UAV ONLINE (BONUS LEVELS).mp3` → `122 BPM` instantly with no "Detecting" message → new sidecar row `11|1|122.0|7B|0|23607` (grid = round(60/122×48000) = 23607). The device file itself was pulled and parsed: it carries an ID3v2.2 tag with frames `TBP`="122" and `TKE`="7B" — direct proof the app wrote BPM+key back into the real MP3 after detection.
   - **Untagged → detected BPM:** loading the untagged Turno MP3 → `-- BPM` + "Detecting BPM/key." at `0:05 / 2:33` → `122 BPM` by `0:22 / 2:33`; sidecar row `11|1|122.44898223877|7B|0|23520` (raw detected value). `Test Tone` (1s WAV) caught the `--`-while-analyzing window but never completes detection — the known Story-2.4 short-fixture limitation; the real MP3 supplied the clean detected-BPM proof.
   - **Stop → `--`** reconfirmed three times.
   - **logcat:** app-pid scan across the whole session — zero `Exception`/`FATAL`/`ANR`.
   - Note: the 8 Turno MP3s + detect-fixture.wav were also added to the emulator library at the user's request (re-ingest via SAF re-pick; 16 tracks indexed) — a follow-on exercise, not part of Story 2.11's ACs, and it exercised the ingest path with real content.

### File List

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/BeatGrid.kt` — CHANGED — `BeatGrid.fromBpm(bpm, sampleRate, startFrame)` companion (single AD-10 grid derivation).
- `platformAudio/src/commonMain/kotlin/com/ocbpautomixer/audio/detect/KotlinDetectionPort.kt` — CHANGED — `computeBeatGrid` delegates to `BeatGrid.fromBpm`.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/DeckState.kt` — CHANGED — `bpm: Float?`, `beatGrid: BeatGrid?` fields.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt` — CHANGED — `DeckAnalysisResolved(deckId, trackId, bpm, beatGrid)` command.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerReducer.kt` — CHANGED — bpm/beatGrid resets on load/stop/EOS; `DeckAnalysisResolved` branch with stale-trackId guard; `deckIdOrNull` case.
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` — CHANGED — exhaustive resolution `when`; `Instant`/`Detected` dispatch `DeckAnalysisResolved`.
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt` — CHANGED — tag-hit path derives grid at `OUTPUT_SAMPLE_RATE`; sidecar-hit path backfills null grids for CURRENT_VERSION rows (self-heal, no bump).
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` — CHANGED — `SyncIndicator` renders `round(bpm)`; content-desc carries the value.
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/BeatGridTest.kt` — CREATED — Task 1 grid tests.
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerReducerTest.kt` — CHANGED — `DeckAnalysisResolved` + reset test groups.
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` — CHANGED — `tagExtractor` param; tag-sourced + detected-path BPM/grid tests; stop-clear assertion.
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolverTest.kt` — CHANGED — derived-grid assertions; backfill/unchanged/as-is sidecar tests.

## Change Log

- 2026-08-16 — Dev (opencode/big-pickle): Story 2.11 implemented and verified. All 8 tasks complete; 178 jvmTests + 7 build/test targets green; on-device `ocbp_fold` pass proves AC-1 (bpm/grid in DeckState), AC-2 (both lanes dispatch into state), AC-3 (sync readout shows real BPM / `--`), AC-4 (tag fast-path derives grid, real-MP3 proof), AC-5 (sidecar self-heal backfill without version bump). Status → review.
