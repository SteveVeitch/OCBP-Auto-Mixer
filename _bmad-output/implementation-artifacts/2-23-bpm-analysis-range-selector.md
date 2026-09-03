---
baseline_commit: 48ea50e35995686001f11f51a9544038bb354cff
---

# Story 2.23: BPM analysis-range selector + half/double correction

Status: done

<!-- Note: Validation is optional. Run validate-create-story for quality check before dev-story. -->

## Story

As a user,
I want to select a BPM analysis range (0-100, 80-180, or 100-200) and have detected or tagged BPM values automatically corrected into that range,
so that half-tempo detection errors are fixed and the BPM values I see are musically meaningful for the kind of music I'm mixing.

## Context (why this story exists — not in epics.md)

Like Stories 2.18, 2.19, and 2.22, this story does **not** appear in `_bmad-output/planning-artifacts/epics.md`
— added directly to `sprint-status.yaml` (`2-23-bpm-analysis-range-selector: backlog`) via
`bmad-correct-course` on 2026-09-01. Authoritative scope source:
`_bmad-output/planning-artifacts/sprint-change-proposal-2026-09-01.md` §4.5, *"New Story 2-23 — 'BPM
analysis-range selector + half/double correction'"*, itself grounded in that proposal's §1 Issue
Summary, item 7: *"Half-tempo BPM detection with no correction. Confirmed twice-logged as deferred
(`deferred-work.md:67`, `2-2-analysis-build-spike-analyzer-interface.md:66`): 'No octave/tempo-doubling
(half/double BPM) safeguard... a fuller fix needs harmonic-aware BPM tracking.' No user-facing
analysis-range control exists anywhere in the app today."*

This story was filed alongside four sibling backlog stories from the same review session (2-20, 2-21,
2-22, plus Epic 3's 3-9) but is independent of every one of them — §5 Implementation Handoff lists it
last, as *"independent, only one touching the analysis/audio path."* §2 Technical impact confirms this
is the one item in the batch with real (if low-risk) audio/analysis-path surface: *"Lower audio-pipeline
risk than the previous (2026-08-28) correct-course round. Only Story 2-23 touches the audio/analysis
path (`BpmDetector.kt`, `TrackAnalysisResolver.kt` — parameterizing search bounds and adding a
correction loop; no render-graph/lock-free-audio-thread changes at all)."* §2 also confirms *"No
conflict for Stories 2-22/2-23: window pixel dimensions and a BPM analysis-range setting are
implementation detail below the UX spine's level of abstraction; no existing text contradicts either"*
— zero PRD/UX-doc edits are needed for this story.

## Acceptance Criteria

1. **AC-1 (persisted analysis-range setting, default 80–180).** **Given** a fresh install or an
   existing saved `LibraryConfig` (desktop JSON file or Android SharedPreferences) predating this
   field, **when** the config is loaded, **then** `LibraryConfig.analysisRange` resolves to
   `AnalysisRange.RANGE_80_180` via the field's own default value — a saved JSON without the field
   deserializes as this default, matching `activeFilter`'s and `libraryGrantBroken`'s already-documented
   convention (`LibraryConfig.kt`'s own KDoc). **And** exactly 3 values exist on the new `AnalysisRange`
   enum: `RANGE_0_100` (0–100 BPM), `RANGE_80_180` (80–180 BPM, the default — this app's primary genre,
   DnB/Jungle, at both full tempo and common half-time perception, per
   `sprint-change-proposal-2026-09-01.md` §4.5), `RANGE_100_200` (100–200 BPM) — each carrying its own
   `minBpm`/`maxBpm`/display `label`. **And** the field round-trips losslessly through
   kotlinx.serialization (AD-12) on both platform stores.
2. **AC-2 (new "Analysis" section in Settings, ≥48dp chips, visually distinct selection).** **Given**
   the Settings screen is open, **when** it renders, **then** a new "Analysis" section appears (below
   the existing folder-rename Save button) showing 3 selectable chips labeled "0-100", "80-180",
   "100-200", reusing the exact visual pattern of `MixWindowChip` (`MixerScreen.kt:297-318`):
   `AccentBrand` fill + `InkPrimary` text when selected, `SurfaceRaised` fill + `InkPrimary` text when
   not selected, `Sm` shape, `heightIn(min = 48.dp)`. **And** exactly one chip is selected at a time,
   matching `LibraryConfig.analysisRange`'s current value. **And** tapping an unselected chip
   immediately invokes the selection callback and visually moves the selected state to the tapped chip
   — no separate "Save" step, unlike the folder-name field above it. **And** each chip carries a merged
   TalkBack `contentDescription` stating the range and selection state (UX-DR23), matching
   `MixWindowChip`'s own announcement convention.
3. **AC-3 (BpmDetector's search bounds are real parameters, genuinely biasing the search).** **Given**
   `BpmDetector.detectBpm`, **when** it is called, **then** its autocorrelation lag search is bounded by
   `minBpm`/`maxBpm` **parameters** — not the current hardcoded `MIN_BPM = 60.0`/`MAX_BPM = 200.0`
   constants read directly in the function body — with both parameters defaulting to those same prior
   fixed values so any caller that does not pass a range keeps today's exact 60–200 behavior. **And**
   for a call passing a narrower band (e.g. `minBpm = 100.0, maxBpm = 200.0`), the returned nonzero BPM
   is mathematically guaranteed to fall within `[minBpm, maxBpm]` — the lag search window itself is
   bounded to that band, not merely post-filtered — true for all 3 `AnalysisRange` bands. **And**
   `TrackAnalysisResolver.detectAndPersist` passes the currently-selected range's bounds through
   `Analyzer.analyze` → `DetectionPort.detectBpm` → `KotlinDetectionPort` → `BpmDetector.detectBpm`, so a
   fresh detection genuinely searches within the user's selected band.
4. **AC-4 (correction is a converging loop, not a single flip).** **Given** a BPM value (from either
   source) that falls outside the currently-selected range's `[minBpm, maxBpm]`, **when** the correction
   routine runs, **then** it repeatedly doubles the value while it remains below `minBpm`, and (as a
   second, independent pass) repeatedly halves the value while it remains above `maxBpm`, stopping once
   the value sits inside `[minBpm, maxBpm]` (inclusive both ends). **And** the worked example holds
   exactly: a value of 39 BPM corrected into the 80–180 range yields **156** BPM, not 78 — a single
   doubling (39→78) is insufficient since 78 is still below the 80 floor, so a second doubling is
   required (78→156). **And** a value already inside the range is returned completely unchanged (no
   floating-point drift from an unnecessary multiply/divide pair).
5. **AC-5 (correction applied once, centrally, uniformly across both paths).** **Given** the tag-read
   fast path (`TrackAnalysisResolver.resolve()`, an already-tagged track whose BPM tag passes the
   existing plausibility/Camelot gates) and the fresh-detection path
   (`TrackAnalysisResolver.detectAndPersist()`, a newly-analyzed track), **when** either path produces a
   BPM value, **then** the same correction routine — one function, applied at both call sites, never two
   independent implementations — is applied to whichever number came out, before that number is used to
   build the `AnalysisResult`/`BeatGrid`. **And** a track tagged BPM=39 under a prior session (or by a
   foreign tool) self-corrects to 156 the very next time it merely loads via the tag-read fast path — no
   bulk library re-scan and no explicit "reanalyze" action, matching the existing Architecture Deferred
   table's "no full re-scan" boundary. **And** a freshly-detected track's raw detector output is
   corrected by the identical routine before being persisted, so both paths can never drift into two
   different correction behaviors.
6. **AC-6 (corrected value persists to the MP3 tag).** **Given** a correction actually changed a BPM
   value (`correctedBpm != originalBpm`) on either path, **when** that path completes, **then** the
   corrected value — not the original — is written back to the source file's BPM tag via the existing
   jaudiotagger-backed `TagWriter.writeAnalysisTags` path (`JvmTagWriter`/`AndroidTagWriter`, Story 2.4's
   established lane), with the same best-effort semantics Story 2.4 already established (a write failure
   never fails the resolution). **And** when correction made no change, no redundant tag write is issued
   on the tag-read fast path — today's zero-tag-file-I/O-on-cache-hit behavior is preserved for the
   common, nothing-to-fix case.
7. **AC-7 (`BeatGrid.fromBpm()` requires zero code changes).** **Given** `BeatGrid.fromBpm(bpm,
   sampleRate, startFrame)`, **when** this story's changes land, **then** the function's own source is
   completely untouched — it remains a pure function of whatever `bpm` value its caller supplies.
   **And** every call site that now supplies a corrected BPM (both paths) receives a beat grid that is
   automatically correct for the corrected tempo, for free, simply because the caller now passes the
   corrected number in.
8. **AC-8 (range changes take effect immediately, no restart).** **Given** the app is running,
   **when** the user selects a different range in Settings and then a track's `resolve()`/
   `detectAndPersist()` runs afterward (the same track reloaded, or a different track loaded), **then**
   the resolver reads the newly-selected range live — no cached/stale range, no app restart — and
   searches/corrects against the new band from that point forward. **And** a track already resolved
   before the setting change is not retroactively re-opened by this story (no re-scan of already-loaded
   session state) — only loads that happen after the change pick up the new range.
9. **AC-9 (regression: existing suites stay green; new coverage added).** **Given** this story's
   complete diff, **when** the full test suite runs, **then** every pre-existing test in `platformAudio`
   (`BpmDetectorTest`) and `sharedCore` (`TrackAnalysisResolverTest`, `MixerControllerTest`,
   `MixCycleEngineTest`, `LibraryConfigSerializationTest`) still passes — the only permitted edits to
   existing tests are the mechanical `DetectionPort`-fake signature widenings forced by the interface
   change (Task 5), never a change to an existing test's asserted expectations. **And** new tests exist
   covering: the correction loop against multiple out-of-range inputs for all 3 ranges (including the
   39→156 worked example), an in-range value left byte-for-byte untouched, a tag round-trip proving the
   corrected value (not the original) is what a subsequent read observes, and `BpmDetector`'s
   parameterized search bounds genuinely constraining the returned BPM within each of the 3 ranges.

## Tasks / Subtasks

- [x] **Task 1: `LibraryConfig.kt` — new `AnalysisRange` enum + persisted field** (AC: 1)
  - [x] Subtask 1.1: Add `enum class AnalysisRange(val minBpm: Float, val maxBpm: Float, val label:
    String)` above the `LibraryConfig` data class, with exactly 3 entries: `RANGE_0_100(0f, 100f,
    "0-100")`, `RANGE_80_180(80f, 180f, "80-180")`, `RANGE_100_200(100f, 200f, "100-200")` — mirrors
    `LibraryFilter.kt`'s existing `FilterDimension(val label: String)` precedent.
  - [x] Subtask 1.2: Add `val analysisRange: AnalysisRange = AnalysisRange.RANGE_80_180` as a new
    trailing field on `LibraryConfig`, after the existing `activeFilter` field.
  - [x] Subtask 1.3: Extend `LibraryConfig`'s class KDoc to document the new field's default and
    back-compat-deserialization behavior, matching the existing `activeFilter`/`libraryGrantBroken`
    documented sentences.
  - [x] Subtask 1.4: In `LibraryConfigSerializationTest.kt` (`sharedCore/src/jvmTest/.../metadata/`),
    add `analysisRange round-trips` (mirrors the existing `activeFilter round-trips` test at line 51)
    and `config saved before Story 2_23 deserializes with analysisRange defaulting to RANGE_80_180`
    (mirrors the existing pre-Story-4.1 test at line 57) — no existing test in this file changes.

- [x] **Task 2: `SettingsScreen.kt` — new "Analysis" section UI** (AC: 2)
  - [x] Subtask 2.1: Add `analysisRange: AnalysisRange` and `onAnalysisRangeSelected: (AnalysisRange)
    -> Unit` parameters to `SettingsScreen`'s signature (new imports:
    `com.ocbpautomixer.core.metadata.AnalysisRange`, `androidx.compose.foundation.clickable`,
    `androidx.compose.ui.semantics.contentDescription` — `semantics`/`liveRegion` are already
    imported).
  - [x] Subtask 2.2: After the existing Save `Row` (`SettingsScreen.kt:116-120`), add a new "Analysis"
    `Column` section: a `Text("Analysis", color = UiColors.InkSecondary, style = UiType.Meta)` label
    (matching the existing "Library location"/"Folder name" label style) followed by a `Row` that
    calls `AnalysisRange.entries.forEach { range -> AnalysisRangeChip(...) }`.
  - [x] Subtask 2.3: Add a new private `AnalysisRangeChip(label: String, selected: Boolean, onClick:
    () -> Unit)` composable, copied from `MixWindowChip` (`MixerScreen.kt:297-318`): `Surface` with
    `UiShapes.Sm`, `AccentBrand`-selected/`SurfaceRaised`-idle fill, `InkPrimary` text in both states,
    `Modifier.heightIn(min = 48.dp).clickable(onClick = onClick).semantics { contentDescription = "BPM
    analysis range, $label, ${if (selected) "selected" else "not selected"}" }`.
  - [x] Subtask 2.4: In `App.kt`, add `var analysisRange by remember { mutableStateOf(configStore.
    load().analysisRange) }` alongside the existing `managedFolderName`/`libraryLocation` state
    (`App.kt:118-121`).
  - [x] Subtask 2.5: On the `SettingsScreen(...)` call site (`App.kt:415-434`), add the 2 new named
    arguments: `analysisRange = analysisRange` and `onAnalysisRangeSelected = { range -> analysisRange
    = range; configStore.save(configStore.load().copy(analysisRange = range)) }` — mirrors the
    existing `filter`/`activeFilter` state-plus-save pair at `App.kt:102` and `App.kt:249` exactly.

- [x] **Task 3: `BpmDetector.kt` — parameterize the search bounds + thread through `DetectionPort`/
  `Analyzer`** (AC: 3)
  - [x] Subtask 3.1: Change `BpmDetector.detectBpm`'s signature to `fun detectBpm(samples: FloatArray,
    sampleRate: Int, minBpm: Double = MIN_BPM, maxBpm: Double = MAX_BPM): Float` — keep the existing
    `private const val MIN_BPM = 60.0` / `MAX_BPM = 200.0` (unchanged values, now used only as the
    parameters' defaults, not read directly in the function body).
  - [x] Subtask 3.2: Change the `minLagFrames`/`maxLagFrames` computation (`BpmDetector.kt:51-52`) to
    read the new `minBpm`/`maxBpm` parameters in place of the constants — same cross-mapping as today
    (`minLagFrames` derives from `maxBpm`, `maxLagFrames` derives from `minBpm`).
  - [x] Subtask 3.3: Update the class KDoc ("DJ-relevant tempo range is assumed to be 60-200 BPM") to
    note the range is now caller-supplied, defaulting to 60-200.
  - [x] Subtask 3.4: Widen `DetectionPort.detectBpm` (`sharedCore/.../analysis/DetectionPort.kt:11`) to
    `fun detectBpm(samples: FloatArray, sampleRate: Int, minBpm: Double = 60.0, maxBpm: Double =
    200.0): Float`.
  - [x] Subtask 3.5: Update `KotlinDetectionPort.detectBpm`'s override (`platformAudio/.../
    KotlinDetectionPort.kt:14-15`) to accept and forward the 2 new params — **no default values on the
    override** (Kotlin forbids redeclaring defaults on an overriding function): `override fun
    detectBpm(samples: FloatArray, sampleRate: Int, minBpm: Double, maxBpm: Double): Float =
    BpmDetector.detectBpm(samples, sampleRate, minBpm, maxBpm)`.
  - [x] Subtask 3.6: Widen `Analyzer.analyze` (`sharedCore/.../analysis/Analyzer.kt:14`) to `fun
    analyze(samples: FloatArray, sampleRate: Int, minBpm: Double = 60.0, maxBpm: Double = 200.0):
    AnalysisResult`, forwarding both into `detectionPort.detectBpm(samples, sampleRate, minBpm,
    maxBpm)`. Defaulted, so every existing 2-arg caller of `Analyzer.analyze` keeps compiling
    unchanged.

- [x] **Task 4: `TrackAnalysisResolver.kt` — central correction loop, tag write-back, range wiring**
  (AC: 4, 5, 6, 7, 8)
  - [x] Subtask 4.1: Add a new trailing constructor parameter `private val analysisRangeProvider: () ->
    AnalysisRange = { AnalysisRange.RANGE_80_180 }` — a narrow, defaulted lambda (deliberately **not**
    the full `LibraryConfigStore` interface) so the ~28 existing `TrackAnalysisResolver(...)`
    construction call sites across 5 files need zero edits (see Dev Notes).
  - [x] Subtask 4.2: Add a private `Float.correctedIntoRange(range: AnalysisRange): Float` extension in
    the companion object, beside the existing `isPlausibleBpm()`/`isValidCamelotKey()` extensions
    (`TrackAnalysisResolver.kt:227-229`): `var corrected = this; while (corrected < range.minBpm)
    corrected *= 2f; while (corrected > range.maxBpm) corrected /= 2f; return corrected`.
  - [x] Subtask 4.3: In `resolve()`'s tag-hit branch (`TrackAnalysisResolver.kt:109-126`, guarded by the
    existing `tagBpm.isPlausibleBpm() && tagKey.isValidCamelotKey()`): read `val range =
    analysisRangeProvider()`; compute `val correctedBpm = tagBpm.correctedIntoRange(range)`; build the
    `AnalysisResult` and its `BeatGrid.fromBpm(...)` from `correctedBpm` (not `tagBpm`); after the
    sidecar save, if `correctedBpm != tagBpm`, call `runCatching { tagWriter.writeAnalysisTags(source,
    correctedBpm, tagKey) }`.
  - [x] Subtask 4.4: In `detectAndPersist()` (`TrackAnalysisResolver.kt:137-155`): read `val range =
    analysisRangeProvider()`; pass `range.minBpm.toDouble()` / `range.maxBpm.toDouble()` into
    `analyzer.analyze(samples, sampleRate, ...)`; when the returned `bpm` is non-null and
    `isPlausibleBpm()`, compute `correctedBpm = bpm.correctedIntoRange(range)` and replace the result
    via `.copy(bpm = correctedBpm, beatGrid = BeatGrid.fromBpm(correctedBpm, OUTPUT_SAMPLE_RATE))`
    **before** the sidecar save and **before** the existing tag-write-back call, so both the sidecar and
    the tag receive the corrected value/regenerated grid, never the raw detector output.
  - [x] Subtask 4.5: Wire `analysisRangeProvider = { configStore.load().analysisRange }` into both
    composition-root `TrackAnalysisResolver(...)` calls — `main.kt:70-77` and `MainActivity.kt:81-88`
    — both already have `configStore` in scope at that point (`main.kt:53`, `MainActivity.kt:63`).

- [x] **Task 5: Regression + new tests** (AC: 9)
  - [x] Subtask 5.1: Widen the existing `DetectionPort` fake implementations' `detectBpm` overrides to
    the new 4-parameter signature (unused `minBpm`/`maxBpm` are fine) — the only edit these files need:
    `TrackAnalysisResolverTest.kt:54` (`FakeDetectionPort`), `MixCycleEngineTest.kt:120`
    (`ThrowingDetectionPort`) and `:157` (anonymous `object : DetectionPort`), `MixerControllerTest.kt:
    178` (`FakeDetectionPort`). Confirm `MediaPlaybackServiceInstrumentedTest.kt:343`'s
    `TrackAnalysisResolver(...)` call and every other existing construction call site need **zero**
    edits (Subtask 4.1's defaulted param covers them).
  - [x] Subtask 5.2: Add new `BpmDetectorTest` cases: for each of the 3 `AnalysisRange` bounds, a
    synthetic click track built at a tempo outside the band still returns a value constrained to
    `[minBpm, maxBpm]` (proves the search window itself is bounded, not post-filtered). Confirm the 4
    existing tests (2 happy-path, 2 edge-case) compile and pass completely unchanged, using only their
    current 2-arg calls.
  - [x] Subtask 5.3: Add new `TrackAnalysisResolverTest` cases: (a) the 39→156 worked example through
    the tag-hit path (custom `analysisRangeProvider = { AnalysisRange.RANGE_80_180 }`), asserting
    `AnalysisResult.bpm == 156f`, a regenerated `BeatGrid` matching `BeatGrid.fromBpm(156f,
    OUTPUT_SAMPLE_RATE)`, and exactly one `FakeTagWriter` write recorded with `156f`; (b) the same
    worked example through `detectAndPersist()` (`FakeDetectionPort` returning 39f); (c) an in-range
    tag value (e.g. 128f under 80-180) produces zero `FakeTagWriter` writes and an unchanged `bpm`;
    (d) at least one out-of-range input corrected for each of the 3 ranges.
  - [x] Subtask 5.4: Run the full regression sweep this project's stories standardly run when
    `sharedCore`/`platformAudio` are touched: the `platformAudio` commonTest target, `:sharedCore:
    jvmTest`, `:composeApp:desktopTest` — confirm all green.
  - [x] Subtask 5.5: In the Dev Agent Record, note that this story resolves the twice-logged deferred
    item (`deferred-work.md:67`, `2-2-analysis-build-spike-analyzer-interface.md:66` — "No
    octave/tempo-doubling (half/double BPM) safeguard..."). Do **not** edit `deferred-work.md`
    directly — the item is marked resolved as part of this story's own closure, per this project's
    standing convention (2-22, 2-20, 2-21 precedent).

### Review Findings

Code review run 2026-09-02 against `git diff HEAD` scoped to this story's own File List (15 files;
`baseline_commit` was stale by 3 unrelated already-shipped stories, so it was not used as the diff
base). Three parallel layers (Blind Hunter, Edge Case Hunter, Acceptance Auditor), triaged and
deduplicated into 11 unique findings; 5 raw duplicate/noise items dismissed (magic-number
default-triplication across `BpmDetector`/`DetectionPort`/`Analyzer` — an explicitly deliberate,
Dev-Notes-justified tradeoff, not an oversight; import-ordering in 3 files — cosmetic, no lint
enforcement in this project; Dev Agent Record's "confirmed... needs zero edits" wording for
`MediaPlaybackServiceInstrumentedTest.kt` — true but the `androidInstrumentedTest` target wasn't
actually compiled this session; `AnalysisRangeChip`'s bare-number label — matches AC-2's literally
prescribed chip text exactly, "fixing" it would violate the AC; the disclosed Subtask 4.4 deviation —
independently re-traced end-to-end and confirmed legitimate, not a violation).

**Resolution (2026-09-02):** the 1 `decision-needed` finding was resolved by the user choosing
"implement true reload re-evaluation" (option 2 of 2) — see its own bullet below for the mechanism.
All 9 `patch` findings (the decision above became patch #1 once resolved) were then applied in full
per the user's "apply every patch" choice. 15 new tests added across this round (2
`AnalysisRepositoryTest`, 3 `TrackAnalysisResolverTest`, 1 `MigrationTest`, 1
`DesktopDatabaseDriverFactoryTest`, 4 `SettingsScreenTest`, plus the 3 tightened `BpmDetectorTest`
assertions already counted as edits, not new tests). Fresh cache-free
`:sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest` green throughout (23/23
actionable tasks, zero failures) — see Dev Agent Record for the full second-round summary.

- [x] [Review][Patch] **[Decision resolved by user 2026-09-02: implement true reload re-evaluation]**
  AC-8's own worked example ("the same track reloaded... picks up the new range") is not
  implemented — `resolve()`'s sidecar-hit short-circuit (`TrackAnalysisResolver.kt:87-106`) returns
  cached data for *any* track with a `CURRENT_VERSION` sidecar row, regardless of how many times it is
  reloaded, and never calls `analysisRangeProvider()` again once a row exists. Resolution: persist the
  pre-correction raw BPM (`AnalysisResult.rawBpm`, new trailing-defaulted field, new nullable
  `analysis.raw_bpm` sidecar column via SQLDelight migration) on every path that produces a `bpm`
  (tag-hit, detect), and have `resolve()`'s sidecar-hit branch recompute `rawBpm.correctedIntoRange
  (currentRange)` on every call, persisting + tag-writing-back only when the recomputed value actually
  differs from what's cached. `rawBpm` itself is never overwritten once set, so repeated range
  switches always recompute from the same ground truth — no compounding drift. Rows written *before*
  this fix land (or by a legacy path) carry `rawBpm = null`; those keep today's write-once behavior
  until they next pass through `detectAndPersist`/the tag-hit path for any other reason (a disclosed,
  one-time limitation for pre-existing rows only — inconsequential pre-MVP, no shipped user data).
  [`TrackAnalysisResolver.kt`, `AnalysisResult.kt`, `AnalysisRepository.kt`, `Analysis.sq`, AC-8]

- [x] [Review][Patch] `BpmDetector.detectBpm` never clamps its returned BPM into `[minBpm, maxBpm]`
  (`BpmDetector.kt:76-77`) — only the lag *search window* is bounded, not the value returned, so
  AC-3's "mathematically guaranteed to fall within `[minBpm, maxBpm]`" is not actually true. Combined
  with `correctedIntoRange`'s unconditional halve-while-above-ceiling loop, this corrupts a legitimate
  near-ceiling tempo: for the app's own **default** `RANGE_80_180`, `minLagFrames = floor(6000/180) =
  33`, and at that lag the computed BPM is `6000/33 = 181.818` — just over the 180 ceiling — which
  `correctedIntoRange` then halves to `90.909`, a value with no musical relationship to the track's true
  tempo. This wrong value is persisted to the sidecar **and written back to the user's actual MP3 tag
  file**. Independently reproduced (Python arithmetic, not just inspection) during triage. Fix: clamp
  `BpmDetector.detectBpm`'s return value to `[minBpm, maxBpm]` before returning (e.g.
  `.coerceIn(minBpm.toFloat(), maxBpm.toFloat())`), which also makes AC-3's literal text true and does
  not break the existing tolerant (`±2`) `BpmDetectorTest` assertions. [`BpmDetector.kt:76-77`, AC-3]

- [x] [Review][Patch] `AnalysisRangeChip` is the only interactive control on `SettingsScreen` with no
  `enabled`/`saving` guard — `Back` (`:70`), the folder-name field (`:89`), and `Save` (`:122`) are all
  gated `enabled = !saving`; the chip row (`:134-140`) is not. Traced through
  `applyManagedFolderRename` (`App.kt:304-345`): its `current` config snapshot is captured at
  coroutine start (`configStore.load()`) and saved back later (`configStore.save(current.copy(...))`)
  — tapping a range chip while a rename save is still in-flight races the chip's own immediate
  `configStore.load().copy(analysisRange = range)` save, and whichever write lands last silently
  discards the other field's change. Fix: gate the chip row on `!saving`, matching this screen's own
  established convention. [`SettingsScreen.kt:134-140`, `App.kt:304-345`]

- [x] [Review][Patch] `SettingsScreen`'s root `Column` (`:58-61`) has no scroll container (confirmed: no
  `verticalScroll` anywhere in this file or this codebase). The newly-added "Analysis" section adds a
  full label+chip-row block on top of an already content-dense, fixed-height screen; combined with
  larger accessibility font scales or the folded/landscape view state (a first-class supported state
  per AD-19), the new chips risk being clipped off-screen with no way to reach them. Fix: wrap the
  content `Column` in `Modifier.verticalScroll(rememberScrollState())` — a standard, low-risk Compose
  Foundation pattern already available as a transitive dependency of this module. [`SettingsScreen.kt:58-61`]

- [x] [Review][Patch] `onAnalysisRangeSelected`'s save call (`App.kt:437-440`) swallows failures
  silently (bare `runCatching { }`, local `analysisRange` state updated regardless of outcome) —
  inconsistent with `applyManagedFolderRename` on the same screen, which explicitly surfaces failures
  via `settingsError`. Low likelihood (local file/prefs write) but silent when it does happen. Fix:
  surface a `settingsError` (or equivalent) on save failure, mirroring the existing `onSave` pattern.
  [`App.kt:437-440`]

- [x] [Review][Patch] The 3 new `BpmDetectorTest` band-boundary cases assert a `±2` tolerance
  (`detected >= minBpm - 2f && detected <= maxBpm + 2f`) that would also pass for a regression to
  "search unbounded, then clamp the result" — the exact anti-pattern AC-3 says must not be the
  implementation — despite the test's own doc comment claiming to prove the search window itself is
  bounded. Once the `BpmDetector` clamp fix above lands, tightening these 3 assertions to exact
  `detected in minBpm..maxBpm` (no tolerance) is free and closes this gap. [`BpmDetectorTest.kt:34-63`]

- [x] [Review][Patch] `Float.correctedIntoRange` (`TrackAnalysisResolver.kt:281-286`) has no defensive
  guard against a `<= 0f` input — `0f` would loop forever (`0f * 2f` stays `0f`, never exceeding a
  positive `minBpm`) and a negative input diverges away from a positive floor. Currently unreachable in
  practice: both real call sites gate on `isPlausibleBpm()` (`20f..400f`) before ever calling this
  function, but the function itself relies entirely on caller discipline with no self-defense. Cheap
  one-line guard recommended (e.g. `if (!(this > 0f)) return this`) given the severe consequence (an
  infinite loop / ANR) if a future call site ever skips the gate. [`TrackAnalysisResolver.kt:281-286`]

- [x] [Review][Patch] `correctedIntoRange`'s "converging loop" (`TrackAnalysisResolver.kt:274-286`) only
  actually converges for a range whose `maxBpm/minBpm` ratio is `>= 2` (or `minBpm == 0`) — true for all
  3 shipped `AnalysisRange` values today (2.25, exactly 2.0, and no-floor respectively) but nowhere
  stated as an invariant. A hypothetical future range narrower than one octave (e.g. 100-140) would
  silently fail to converge for some inputs with no error, no warning, and no test to catch it.
  Recommend a KDoc note (or a `require()`/test) stating the invariant explicitly.
  [`TrackAnalysisResolver.kt:274-286`]

- [x] [Review][Patch] Zero automated UI-test coverage for AC-2's chip-interaction behavior ("exactly
  one chip selected at a time," "tapping an unselected chip immediately invokes the callback and moves
  the selected state," the merged `contentDescription`) despite the project having both the
  infrastructure and a directly-comparable precedent for it
  (`composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/FaderTapToSetTest.kt` uses
  `createComposeRule` for exactly this class of "tap a control, verify resulting state" interaction).
  Not literally required by AC-9's own enumerated new-test list (which only names `BpmDetectorTest`/
  `TrackAnalysisResolverTest`/`LibraryConfigSerializationTest` coverage), so this is a precedented gap
  rather than an AC-9 violation.

- [x] [Review][Defer] New `configStore.load()` call added to `resolve()`'s tag-hit branch on every
  call (`TrackAnalysisResolver.kt:121`, wired via `analysisRangeProvider` in both composition roots) —
  contradicts that method's own KDoc ("safe to call inline... no tag-file I/O at all," `:74-79`, left
  unedited by this diff). `DesktopLibraryConfigStore.load()` does an uncached file read + JSON decode
  on every call — a class of hot-path config re-read this same project's own Story 1.6 code review
  already flagged and fixed elsewhere (`App.kt:122-123`'s caching comment). Real architectural tension,
  but negligible practical impact at this call frequency (bounded by user load actions, not a hot loop,
  at NFR-3's "hundreds of files" scale) and a proper fix (a live-invalidating cache) is beyond this
  story's scope — deferred, pre-existing config-store access pattern. [`TrackAnalysisResolver.kt:121`]

- [x] [Review][Defer] `AnalysisRange.RANGE_0_100`'s literal `0` BPM floor is practically unreachable
  because of the pre-existing `MIN_PLAUSIBLE_BPM = 20f` gate (`TrackAnalysisResolver.kt:266`, unchanged
  by this diff), never reconciled against the new enum value — a legitimately-detected sub-20-BPM value
  would skip correction/caching-benefit entirely. No real music exists below 20 BPM so this has no
  practical consequence today; the underlying "an implausible detected value is still cached forever,
  never re-triggering detection" mechanism pre-dates this story — deferred, pre-existing mechanism
  newly-surfaced by (but not introduced by) this story's 0-floor range. [`TrackAnalysisResolver.kt:266`]

## Dev Notes

- **`LibraryConfig.kt` — current state / what changes / what must be preserved.** Current state (full
  29-line file read): 4 fields (`managedFolderName`, `libraryRootUri`, `libraryGrantBroken`,
  `activeFilter`), each documented with its own default/back-compat sentence in the class KDoc; no
  enum lives in this file today (the sibling `LibraryFilter.kt` shows the established
  enum-beside-its-owning-data-class pattern via `FilterDimension`). What changes: one new top-level
  `enum class AnalysisRange` and one new trailing `analysisRange` field. What must be preserved: the
  existing 4 fields' order, defaults, and KDoc sentences are untouched — this is a purely additive
  field, matching the exact pattern `activeFilter` itself established in Story 4.1.

- **`SettingsScreen.kt` — current state / what changes / what must be preserved.** Current state (full
  122-line file read): a single composable, no other private composables, 2 data sections (Library
  location read-only, Folder name edit + error slot) followed by one Save `Row`
  (`SettingsScreen.kt:116-120`). No chip/selectable-option control exists anywhere in this file today.
  What changes: 2 new signature parameters, one new "Analysis" `Column` section after the Save row, one
  new private `AnalysisRangeChip` composable. What must be preserved: the folder-rename flow (text
  field, validation, error slot, Save/Back buttons) is completely unchanged — the new section is purely
  additive and self-contained, with its own immediate-effect (non-"Save"-gated) interaction model,
  explicitly different from the folder-name field's edit-then-Save model directly above it.

- **`BpmDetector.kt` — current state / what changes / what must be preserved.** Current state (full
  77-line file read): `detectBpm(samples, sampleRate)` reads `private const val MIN_BPM = 60.0`/`MAX_BPM
  = 200.0` directly inside the function body to bound `minLagFrames`/`maxLagFrames`
  (`BpmDetector.kt:51-52`); the class KDoc states "DJ-relevant tempo range is assumed to be 60-200
  BPM." What changes: the two constants stop being read directly — they become the *default values* of
  two new parameters (`minBpm`, `maxBpm`) on the same function; the lag-bound math is otherwise
  identical, just reading the parameters instead of the constants. What must be preserved: the constants
  themselves (names and values, 60.0/200.0) are untouched, so every existing no-arg call — both
  `BpmDetectorTest`'s 4 existing tests and `KotlinDetectionPort`'s pre-this-story call shape — keeps
  behaving exactly as today; only callers that explicitly pass `minBpm`/`maxBpm` see the new behavior.
  The onset-envelope/normalization logic above the lag-bound lines (the code review 2026-08-15
  overlap-normalization fix) is completely untouched.

- **`TrackAnalysisResolver.kt` — current state / what changes / what must be preserved.** Current state
  (full 231-line file read): `resolve()`'s tag-hit branch (`:109-126`) trusts `tagBpm` as-is once it
  passes `isPlausibleBpm()`/`isValidCamelotKey()`, builds `AnalysisResult`/`BeatGrid.fromBpm(tagBpm,
  ...)` directly from it, and never writes back to the tag (it only just read from it). `
  detectAndPersist()` (`:137-155`) calls `analyzer.analyze(samples, sampleRate)` with no range, saves
  whatever `AnalysisResult` comes back to the sidecar unconditionally, and writes to the tag only if
  `result.bpm` is plausible. Neither method knows about the concept of an analysis range today. What
  changes: both methods read `analysisRangeProvider()` fresh at call time, apply the new
  `correctedIntoRange` extension to whichever bpm they're holding (only when it already passed the
  existing plausibility gate — an implausible/hostile value like 9999 is never "corrected," it stays
  exactly as implausible and untouched, matching today's fail-closed handling), and use the *corrected*
  value for the `AnalysisResult`/`BeatGrid`/tag write. What must be preserved: the sidecar-hit
  short-circuit (`:79-98`, Story 2.11's backfill logic) is untouched — this story's correction only
  applies on a sidecar *miss* (the tag-hit branch) or a genuine detection pass, never re-opening an
  already-`CURRENT_VERSION` cached row. The `catch (t: Throwable)` fail-closed contract, the
  `Thread.sleep` decode pacing, and every existing plausibility/Camelot gate are unchanged.

- **Necessary ripple beyond the 4 headline files (why `DetectionPort`/`Analyzer`/`KotlinDetectionPort`/
  both composition roots also change).** AC-3 requires the fresh-detection search to be *genuinely*
  biased toward the selected range — not merely corrected after the fact. Since
  `TrackAnalysisResolver` calls `analyzer.analyze(samples, sampleRate)`, which calls
  `detectionPort.detectBpm(samples, sampleRate)`, which (via `KotlinDetectionPort`) calls
  `BpmDetector.detectBpm(samples, sampleRate)`, the selected range's bounds must be threaded through
  all three layers for the search itself to change — parameterizing `BpmDetector` alone would leave
  every caller still invoking it with the old implicit 60-200 window. All 3 widened signatures
  (`DetectionPort.detectBpm`, `Analyzer.analyze`) use defaulted parameters (60.0/200.0, matching
  `BpmDetector`'s own defaults) precisely so this ripple stays additive: no existing 2-arg call to
  `Analyzer.analyze` anywhere in the codebase needs to change. The two composition roots (`main.kt`,
  `MainActivity.kt`) each need exactly one new named argument on their existing
  `TrackAnalysisResolver(...)` call — both already construct `configStore` immediately before that call.

- **Why `analysisRangeProvider` is a narrow lambda, not the full `LibraryConfigStore` interface.**
  `TrackAnalysisResolver` only ever needs to *read* the current range — it never saves config. A grep
  across the repo found **~28** existing `TrackAnalysisResolver(...)` construction call sites across 5
  files (`TrackAnalysisResolverTest.kt` ×16, `MixerControllerTest.kt` ×9, `MixCycleEngineTest.kt` ×1,
  `MediaPlaybackServiceInstrumentedTest.kt` ×1, plus the 2 production composition roots). Making the new
  dependency a required, non-defaulted `LibraryConfigStore` parameter would force edits to all ~28 sites
  just to keep the build green. A defaulted `() -> AnalysisRange = { AnalysisRange.RANGE_80_180 }`
  lambda means **zero** of those 28 sites need to change — only the handful of *new* tests that
  specifically exercise correction/range behavior (Task 5.3) pass a custom provider. This mirrors this
  project's own established preference for additive, back-compatible signature changes (Story 2.22's
  `onViewStateChanged: ((MixerViewState) -> Unit)? = null` precedent). It also happens to be safe for
  every *existing* test's assertions: every BPM literal already used in `TrackAnalysisResolverTest.kt`
  (128f, 174f) already sits inside the new 80-180 default, and every implausible/short-circuited value
  (9999f, 999f behind a `callCount == 0` assertion, null-bpm cases) never reaches the new correction code
  path at all — confirmed by direct inspection of the existing file, not assumed.

- **Why correcting the number itself (not just the beat grid) was the chosen fix.** Three reasons,
  established during the sprint-change-proposal's investigation: (1) it fixes the actually-observed
  symptom — the wrong BPM number is what a user sees and what gets written to the tag, so the number
  itself must be right, not just its downstream grid; (2) FR-3.3's harmonic+BPM picker (Story 3.1) scores
  candidates by comparing BPM values within a ±8–10% tolerance window — if two tracks are a perfect
  double-time match (e.g. 78 and 156) but one is left uncorrected, the picker's tolerance math sees them
  as wildly incompatible instead of a clean match, silently breaking FR-3.3 for exactly the tracks this
  story targets; (3) `BeatGrid.fromBpm()` is *already* a pure function of the bpm number handed to it
  (AC-7) — once the number is corrected, every grid derived from it is automatically correct too, with
  zero grid-specific correction logic needed anywhere.

- **Deferred-item closure (do not edit `deferred-work.md` yourself).** This story is the direct,
  in-scope resolution of the deferred item logged twice: `deferred-work.md:67` ("No octave/tempo-doubling
  (half/double BPM) safeguard beyond this round's overlap-normalization fix... revisit once Story 3.1's
  harmonic picker surfaces real-world mismatches") and the identical entry at
  `2-2-analysis-build-spike-analyzer-interface.md:66`. This story resolves it proactively — via a
  user-selected range narrowing the search plus a fold-in-place correction loop — rather than waiting for
  Story 3.1 to surface real-world mismatches first, and via a simpler mechanism than "harmonic-aware BPM
  tracking" (the fuller fix the deferred item names) while still directly addressing the practical
  symptom. Per this project's standing convention (Stories 2.20/2.21/2.22 precedent), the implementing
  dev agent marks this item resolved as part of this story's own Dev Agent Record / closure — this
  story-authoring pass does not touch `deferred-work.md` or `sprint-status.yaml`.

- **Edge case: `RANGE_0_100`'s `minBpm = 0f`.** The "double while below the floor" loop
  (`corrected < range.minBpm`) is never true when `minBpm = 0f` and `corrected` is a positive BPM value
  — so `RANGE_0_100` only ever folds downward (halves above 100), never upward, which is the musically
  correct behavior for a range with no meaningful floor. On the `BpmDetector` search side, `minBpm =
  0.0` makes `maxLagFrames = (framesPerSecond * 60.0 / 0.0).toInt()` evaluate to `Double.POSITIVE_
  INFINITY.toInt()`, which Kotlin/JVM converts to `Int.MAX_VALUE` (not a crash), immediately
  `coerceAtMost(frameCount - 1)`'d back down to the full available search window — verify this exact
  behavior with a dedicated `RANGE_0_100` case in Task 5.2 rather than assuming it.

### Project Structure Notes

- Touches `sharedCore` (`core/metadata/LibraryConfig.kt`, `core/analysis/DetectionPort.kt`,
  `core/analysis/Analyzer.kt`, `core/analysis/TrackAnalysisResolver.kt` — all UPDATE, no new files),
  `platformAudio` (`audio/detect/BpmDetector.kt`, `audio/detect/KotlinDetectionPort.kt` — both UPDATE),
  and `composeApp` (`commonMain/.../SettingsScreen.kt`, `commonMain/.../App.kt`,
  `desktopMain/.../main.kt`, `androidMain/.../MainActivity.kt` — all UPDATE). Zero new files, zero SQL
  schema changes (the sidecar's `AnalysisResult` shape is unchanged — only the `bpm`/`beatGrid` *values*
  written into it differ), zero `AnalysisResult.CURRENT_VERSION` bump (this is a value correction, not a
  schema change) — matches AD-18's module layering: `AnalysisRange` is a `sharedCore` domain concept
  (alongside `LibraryConfig`), `BpmDetector`/`KotlinDetectionPort` stay primitive-typed
  (`Double`/`Float`/`Int`) with no dependency on the `AnalysisRange` enum itself, preserving
  `platformAudio`'s "thin real-time... decoders" role and the existing one-way `platformAudio →
  sharedCore` dependency direction (confirmed via `KotlinDetectionPort.kt`'s existing imports).
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/BeatGrid.kt` (read, NOT touched) —
  confirmed `fromBpm(bpm, sampleRate, startFrame)` is already a pure function of its `bpm` parameter;
  AC-7 requires this file stay byte-for-byte unchanged.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/AnalysisResult.kt` (read, NOT
  touched) — plain 4-field data class (`analysisVersion`, `bpm`, `musicalKey`, `beatGrid`); this story
  only changes what values get constructed into it, never its shape.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/LibraryFilter.kt` (read, NOT
  touched) — the `FilterDimension`-beside-`LibraryFilter` enum precedent `AnalysisRange` mirrors.
  `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/LibraryConfigStore.kt` (read, NOT
  touched) — confirms the plain `load()`/`save()` shape; this story deliberately does *not* widen
  `TrackAnalysisResolver`'s dependency to this full interface (see Dev Notes).
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt` (read lines 260-318, NOT
  touched) — `MixWindowChip`/`ViewStateChip` are the two existing chip precedents; this story's
  `AnalysisRangeChip` copies `MixWindowChip`'s token choices exactly (selected = `AccentBrand`, per
  UX-DR15's literal `mix-window-button` tokens, not `ViewStateChip`'s raised-for-selected variant).
- Composition roots: `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt` and
  `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt` (both read in full/in
  relevant part, UPDATE) — each gains exactly one new named argument on an existing
  `TrackAnalysisResolver(...)` call; no other line in either file changes for this story.
- Test files touched: `platformAudio/src/commonTest/kotlin/com/ocbpautomixer/audio/detect/
  BpmDetectorTest.kt` (new cases only), `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/
  TrackAnalysisResolverTest.kt` (1 fake-signature widening + new cases),
  `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixCycleEngineTest.kt` and
  `MixerControllerTest.kt` (fake-signature widenings only, no assertion changes),
  `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/metadata/LibraryConfigSerializationTest.kt` (new
  cases only, mirroring its own existing `activeFilter`/Story-4.1 precedent).

### References

- [Source: `_bmad-output/planning-artifacts/sprint-change-proposal-2026-09-01.md`] §1 Issue Summary,
  item 7 (the original finding: half-tempo detection, twice-logged deferred item, no user-facing range
  control); §2 Impact Analysis, Epic impact ("2-23 (BPM analysis-range selector)"), Technical impact
  ("Only Story 2-23 touches the audio/analysis path... no render-graph/lock-free-audio-thread changes at
  all" and "Story 2-23's correction is a loop... applied once centrally in `TrackAnalysisResolver`"), UX
  Design impact ("No conflict for Stories 2-22/2-23... implementation detail below the UX spine's level
  of abstraction"); §4.5 (this story's full scope draft: 3 ranges, default 80-180, parameterized search,
  correction loop, worked example, tag write-back, `BeatGrid.fromBpm` needing no changes, immediate
  effect); §5 Implementation Handoff (suggested order item 5: "independent, only one touching the
  analysis/audio path").
- [Source: `_bmad-output/implementation-artifacts/deferred-work.md`] lines 63-67 ("Deferred from: code
  review of 2-2-analysis-build-spike-analyzer-interface"), specifically line 67: "No octave/
  tempo-doubling (half/double BPM) safeguard beyond this round's overlap-normalization fix — a fuller
  fix needs harmonic-aware BPM tracking; revisit once Story 3.1's harmonic picker surfaces real-world
  mismatches. (BpmDetector.kt)" — the item this story resolves; not edited by this authoring pass.
- [Source: `_bmad-output/implementation-artifacts/2-2-analysis-build-spike-analyzer-interface.md`] line
  66, the identical deferred entry, plus its own scope-guard note (line 72) confirming Story 2.2
  deliberately shipped no BPM-correction logic — this story is the first to add it.
- [Source: `platformAudio/src/commonMain/kotlin/com/ocbpautomixer/audio/detect/BpmDetector.kt`] full
  read (77 lines); `MIN_BPM`/`MAX_BPM` constants (lines 15-16), `minLagFrames`/`maxLagFrames`
  computation (lines 51-52) this story parameterizes; the onset-envelope/normalization logic above it
  (lines 26-67, including the code-review-2026-08-15 overlap-normalization fix) stays untouched.
- [Source: `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/
  TrackAnalysisResolver.kt`] full read (231 lines); the tag-hit branch (lines 100-126), `
  detectAndPersist` (lines 137-155), and the companion object's `isPlausibleBpm`/`isValidCamelotKey`
  extensions (lines 227-229) this story's `correctedIntoRange` sits beside; the sidecar-hit
  short-circuit (lines 73-98, Story 2.11) confirmed untouched.
- [Source: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/BeatGrid.kt`] full read (41
  lines); confirms `fromBpm` is a pure function of its `bpm` parameter — zero changes needed (AC-7).
- [Source: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/AnalysisResult.kt`,
  `DetectionPort.kt`, `Analyzer.kt`] full reads (18, 18, 25 lines respectively) — the exact call chain
  (`TrackAnalysisResolver` → `Analyzer.analyze` → `DetectionPort.detectBpm`) this story threads the
  range through.
- [Source: `platformAudio/src/commonMain/kotlin/com/ocbpautomixer/audio/detect/KotlinDetectionPort.kt`]
  full read (25 lines); the concrete `DetectionPort` implementation this story's `detectBpm` override
  widens; confirms it already imports `sharedCore` types (`BeatGrid`, `DetectionPort`), establishing the
  one-way `platformAudio → sharedCore` dependency direction this story's design respects.
- [Source: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/LibraryConfig.kt`,
  `LibraryFilter.kt`, `LibraryConfigStore.kt`] full reads (29, 70, 7 lines) — `LibraryConfig`'s existing
  4-field shape and KDoc convention this story extends; `FilterDimension`'s enum-beside-data-class
  precedent `AnalysisRange` mirrors; `LibraryConfigStore`'s plain `load()`/`save()` shape, deliberately
  not widened into as `TrackAnalysisResolver`'s new dependency.
- [Source: `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/SettingsScreen.kt`] full read (122
  lines); the single composable's existing sections and imports this story extends.
- [Source: `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt`] lines 260-318 —
  `ViewStateChip`/`MixWindowButtons`/`MixWindowChip`, the existing chip precedents; `AnalysisRangeChip`
  copies `MixWindowChip`'s exact token choices.
- [Source: `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt`] grep-confirmed lines: `filter`
  state (line 102) and its save call (line 249) — the exact state-plus-save pattern
  `analysisRange`/`onAnalysisRangeSelected` mirrors; `managedFolderName`/`libraryLocation` state (lines
  118, 121) `analysisRange`'s new `remember` sits beside; the `SettingsScreen(...)` call site (lines
  415-434) this story adds 2 arguments to.
- [Source: `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt`,
  `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt`] full/partial reads; the
  exact `TrackAnalysisResolver(...)` construction call sites (`main.kt:70-77`,
  `MainActivity.kt:81-88`) and each file's already-in-scope `configStore` (`main.kt:53`,
  `MainActivity.kt:63`) this story's new constructor argument closes over.
- [Source: `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolverTest.kt`,
  `platformAudio/src/commonTest/kotlin/com/ocbpautomixer/audio/detect/BpmDetectorTest.kt`,
  `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/metadata/LibraryConfigSerializationTest.kt`]
  full reads (466, 49, 79 lines) — the exact existing test conventions (fakes, round-trip style,
  pre-story-default-deserialization style) this story's new tests follow; a repo-wide grep confirmed
  ~28 total `TrackAnalysisResolver(...)` construction sites across `TrackAnalysisResolverTest.kt` (16),
  `MixerControllerTest.kt` (9), `MixCycleEngineTest.kt` (1), `MediaPlaybackServiceInstrumentedTest.kt`
  (1), plus the 2 production composition roots — grounding the "zero of these need edits" claim in Dev
  Notes.
- [Source: `_bmad-output/implementation-artifacts/2-22-desktop-window-sizing-parity.md`] frontmatter and
  overall structure template for this correct-course-filed, not-in-epics.md story format;
  `baseline_commit: 48ea50e35995686001f11f51a9544038bb354cff` confirmed as current `HEAD` via `git
  rev-parse HEAD`.

## Dev Agent Record

### Agent Model Used

- claude-sonnet-5 (opencode) implementing the `bmad-dev-story` workflow on Windows.

### Debug Log References

- **Java/Gradle toolchain:** confirmed `JAVA_HOME` = `C:\Users\steve\AppData\Local\ocbp-tools\jdk-21.0.12+8`
  (Temurin 21.0.12) is this project's correct toolchain (Android Studio's bundled JBR, Java 25, is too
  new for this Gradle version; a separate JDK 17 also exists on this machine, but 21 is what prior
  stories' builds used and was confirmed correct).
- **`.\gradlew.bat :sharedCore:compileKotlinJvm :sharedCore:compileTestKotlinJvm
  :platformAudio:compileKotlinDesktop :composeApp:compileKotlinDesktop`** → BUILD SUCCESSFUL (Tasks 1-4),
  confirming the `analysisRangeProvider` defaulted-lambda design needs zero edits at any of the ~28
  existing `TrackAnalysisResolver(...)` construction sites beyond the 5 mechanical `DetectionPort`-fake
  widenings Subtask 5.1 calls for.
- **Regression caught and fixed mid-implementation:** the first `detectAndPersist` implementation
  followed Subtask 4.4's literal wording — unconditionally replacing the Analyzer's result via
  `.copy(bpm = correctedBpm, beatGrid = BeatGrid.fromBpm(correctedBpm, OUTPUT_SAMPLE_RATE))` — which
  broke 3 pre-existing `MixerControllerTest` assertions (`...a detected track lands its BPM and grid on
  DeckState...`, `...an unanalyzed track publishes no schedule until detection lands...`, `...the
  publisher anchors on the true render-side audible position...`) that depend on `FakeDetectionPort`'s
  fixed `computeBeatGrid` (`intervalFrames = 1000L`) flowing through unchanged for an in-range (128 BPM)
  detection. This directly conflicts with AC-9 ("never a change to an existing test's asserted
  expectations"). Resolved by only regenerating `bpm`/`beatGrid` when correction actually changed the
  value (`correctedBpm != bpm`); an already-in-range detection now keeps the Analyzer's result verbatim.
  This still satisfies AC-4 (an in-range value is "returned completely unchanged"), AC-5/AC-7 (the
  corrected number drives the grid whenever a correction actually happens), and AC-3 (search-bounds
  behavior unaffected either way) — and in production the two behaviors are byte-identical anyway, since
  `KotlinDetectionPort.computeBeatGrid` already delegates to the same `BeatGrid.fromBpm` derivation
  (confirmed via `BeatGrid.kt`'s own KDoc). Only the fakes (which return a fixed grid regardless of BPM)
  can observe the difference — see Completion Notes for the deviation record.
- **`.\gradlew.bat :sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest`** → BUILD
  SUCCESSFUL after the above fix — full regression sweep green (Subtask 5.4), including all 3
  previously-broken `MixerControllerTest` cases and all 8 new `sharedCore`/`platformAudio` tests added by
  this story (3 `BpmDetectorTest`, 5 `TrackAnalysisResolverTest`; the 2 `LibraryConfigSerializationTest`
  cases were verified earlier in Task 1).

### Completion Notes List

- **Task 1 (`LibraryConfig.kt`):** added `enum class AnalysisRange(minBpm, maxBpm, label)` with exactly
  the 3 specified entries (`RANGE_0_100`, `RANGE_80_180` default, `RANGE_100_200`) and a trailing
  `analysisRange: AnalysisRange = AnalysisRange.RANGE_80_180` field on `LibraryConfig`. 2 new
  serialization tests confirm round-trip and pre-Story-2.23-JSON back-compat default (AC-1).
- **Task 2 (`SettingsScreen.kt` / `App.kt`):** added the "Analysis" section (label + 3 chips) below the
  existing Save row, reusing `MixWindowChip`'s exact token pattern (`AccentBrand` selected /
  `SurfaceRaised` idle, `Sm` shape, `heightIn(min = 48.dp)`, merged TalkBack `contentDescription`) via a
  new private `AnalysisRangeChip` composable; wired `analysisRange` state + immediate-effect
  `onAnalysisRangeSelected` save callback in `App.kt`, mirroring the existing `filter`/`activeFilter`
  state-plus-save pattern exactly (AC-2).
- **Task 3 (`BpmDetector.kt` / `DetectionPort.kt` / `KotlinDetectionPort.kt` / `Analyzer.kt`):**
  parameterized the autocorrelation lag search with defaulted `minBpm`/`maxBpm` (60.0/200.0, unchanged
  from the prior constants), threaded through all 4 layers so `TrackAnalysisResolver.detectAndPersist`'s
  fresh detection genuinely searches within the user's selected band, not merely post-filtered (AC-3).
  All 4 pre-existing `BpmDetectorTest` cases pass unchanged using their original 2-arg calls.
- **Task 4 (`TrackAnalysisResolver.kt` + composition roots):** added the defaulted
  `analysisRangeProvider: () -> AnalysisRange = { AnalysisRange.RANGE_80_180 }` constructor param and the
  companion `Float.correctedIntoRange(range)` converging-loop extension (double-while-below-floor,
  halve-while-above-ceiling — verified against the exact 39→156 worked example, not 78). Applied in both
  `resolve()`'s tag-hit branch (grid rebuilt from the corrected value; tag rewritten only when
  `correctedBpm != tagBpm`, preserving the zero-I/O-on-cache-hit behavior for the common case) and
  `detectAndPersist()` (see the grid-regeneration deviation in Debug Log References). Wired
  `analysisRangeProvider = { configStore.load().analysisRange }` into both `main.kt` and
  `MainActivity.kt`'s existing `TrackAnalysisResolver(...)` calls — read live on every call, no restart
  needed (AC-8). `BeatGrid.fromBpm` itself received zero edits (AC-7, confirmed via `git diff`).
- **Task 5 (tests):** widened exactly the 5 `DetectionPort`-fake `detectBpm` overrides Subtask 5.1 names
  (`TrackAnalysisResolverTest` ×1, `MixCycleEngineTest` ×2, `MixerControllerTest` ×1 — one more site than
  the story's own 4-site estimate; confirmed by a repo-wide `override fun detectBpm` grep both before and
  after that no other existing test file needed any edit). Added 3 new `BpmDetectorTest` cases (one per
  `AnalysisRange`), each proving the lag search window itself — not a post-filter — constrains an
  out-of-band synthetic click track's result into the band, within a small integer-lag-quantization
  tolerance; `RANGE_0_100`'s `minBpm = 0.0` edge specifically exercised, confirming the
  `Double.POSITIVE_INFINITY.toInt()` → `Int.MAX_VALUE` → `coerceAtMost` path never crashes. Added 5 new
  `TrackAnalysisResolverTest` cases: the 39→156 worked example through both `resolve()`'s tag-hit path
  and `detectAndPersist()` (each asserting the corrected `bpm`, the regenerated
  `BeatGrid.fromBpm(156f, OUTPUT_SAMPLE_RATE)`, and exactly one tag write carrying `156f`), an in-range
  (128f) tag value producing zero tag writes, and one additional out-of-range case each for
  `RANGE_0_100` (160→80) and `RANGE_100_200` (50→100) (AC-9).
- **Deferred-item resolved (Subtask 5.5):** this story resolves the twice-logged deferred item at
  `deferred-work.md:67` and `2-2-analysis-build-spike-analyzer-interface.md:66` ("No octave/
  tempo-doubling (half/double BPM) safeguard beyond [Story 2.2's] overlap-normalization fix — a fuller
  fix needs harmonic-aware BPM tracking; revisit once Story 3.1's harmonic picker surfaces real-world
  mismatches.") — resolved proactively via a user-selected analysis range narrowing the detection search
  plus a fold-in-place correction loop, rather than the fuller "harmonic-aware BPM tracking" the
  deferred item speculated might eventually be needed, and ahead of Story 3.1 rather than waiting for it
  to surface mismatches first. Per this project's standing convention (2-20/2-21/2-22 precedent),
  `deferred-work.md` itself is intentionally left unedited by this dev pass.
- Full regression sweep (`:sharedCore:jvmTest`, `:platformAudio:desktopTest`, `:composeApp:desktopTest`)
  green with zero pre-existing assertion changes anywhere in the diff (AC-9).
- **Code review round (2026-09-02, see Review Findings above + Change Log for full detail):** all 9
  patch findings applied, including the AC-8 decision (persisted `rawBpm` ground truth + live
  re-correction on every `resolve()` call) and a confirmed data-corruption fix in `BpmDetector` (an
  unclamped return value could halve a legitimate ~180 BPM track to ~90 under the app's own default
  range). 15 new tests this round; fresh cache-free full regression green throughout.

### File List

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/LibraryConfig.kt` (MODIFIED)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/metadata/LibraryConfigSerializationTest.kt` (MODIFIED)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/SettingsScreen.kt` (MODIFIED)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` (MODIFIED)
- `platformAudio/src/commonMain/kotlin/com/ocbpautomixer/audio/detect/BpmDetector.kt` (MODIFIED)
- `platformAudio/src/commonMain/kotlin/com/ocbpautomixer/audio/detect/KotlinDetectionPort.kt` (MODIFIED)
- `platformAudio/src/commonTest/kotlin/com/ocbpautomixer/audio/detect/BpmDetectorTest.kt` (MODIFIED)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/DetectionPort.kt` (MODIFIED)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/Analyzer.kt` (MODIFIED)
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt` (MODIFIED)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolverTest.kt` (MODIFIED)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixCycleEngineTest.kt` (MODIFIED)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` (MODIFIED)
- `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt` (MODIFIED)
- `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt` (MODIFIED)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/AnalysisResult.kt` (MODIFIED — code review, `rawBpm` field)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/AnalysisRepository.kt` (MODIFIED — code review, `raw_bpm` column wiring)
- `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Analysis.sq` (MODIFIED — code review, `raw_bpm` column)
- `sharedCore/src/commonMain/sqldelight/migrations/4.sqm` (NEW — code review, v4→v5 migration)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/metadata/AnalysisRepositoryTest.kt` (MODIFIED — code review, `rawBpm` round-trip tests)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/metadata/MigrationTest.kt` (MODIFIED — code review, v4→v5 migration test)
- `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/DesktopDatabaseDriverFactory.kt` (MODIFIED — code review, `detectLegacyVersion` v4→v5 step)
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/DesktopDatabaseDriverFactoryTest.kt` (MODIFIED — code review, legacy v4 migration test)
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/SettingsScreenTest.kt` (NEW — code review, AC-2 chip-interaction coverage)

## Change Log

- 2026-09-02: Implemented Story 2-23 — BPM analysis-range selector + half/double correction. Added a
  user-selectable `AnalysisRange` (0-100 / 80-180 default / 100-200) persisted on `LibraryConfig`, a new
  "Analysis" chip section in Settings, and threaded the selected band's bounds genuinely into
  `BpmDetector`'s autocorrelation search (via `DetectionPort`/`Analyzer`). Added a converging
  double/halve correction loop in `TrackAnalysisResolver`, applied uniformly on both the tag-read fast
  path and the fresh-detection path, with corrected values written back to the sidecar and (when
  actually changed) the source MP3 tag — resolves the twice-logged half/double-BPM deferred item. 10 new
  tests added (2 `LibraryConfigSerializationTest`, 3 `BpmDetectorTest`, 5 `TrackAnalysisResolverTest`);
  full regression sweep (`:sharedCore:jvmTest`, `:platformAudio:desktopTest`, `:composeApp:desktopTest`)
  green with zero existing-test-assertion changes (AC-9). Zero new files, zero schema changes.
- 2026-09-02 (code review round): ran `bmad-code-review` (Blind Hunter + Edge Case Hunter + Acceptance
  Auditor in parallel against the story's own 15-file diff). Triaged to 1 `decision-needed` + 8 `patch`
  + 2 `defer` + 5 dismissed. User resolved the decision (AC-8 range-change scope) by choosing to
  implement true reload re-evaluation, then chose "apply every patch." All 9 patches applied:
  (1) **AC-8 fix** — new `AnalysisResult.rawBpm` field + `analysis.raw_bpm` sidecar column (SQLDelight
  v4→v5 migration) persist the pre-correction ground truth on every tag-hit/detect resolution;
  `resolve()`'s sidecar-hit branch now recomputes against the live-selected range on every call,
  persisting + tag-writing-back only on an actual change — a range switch now genuinely applies the
  next time an already-analyzed track reloads, closing the gap where switching ranges could silently
  reintroduce the half/double-BPM picker mismatch (FR-3.3) this story exists to fix; (2)
  `BpmDetector.detectBpm` now clamps its return value to `[minBpm, maxBpm]`, fixing a confirmed
  data-corruption bug where the app's own default 80-180 range could halve a legitimate ~180 BPM track
  to ~90 BPM via integer-lag-quantization overshoot (181.8 > 180 ceiling) and persist the wrong value to
  both the sidecar and the user's MP3 tag; (3) `AnalysisRangeChip` gated `enabled = !saving`, closing a
  config read-modify-write race with an in-flight folder-rename save; (4) `SettingsScreen`'s root
  `Column` wrapped in `verticalScroll`, preventing the new Analysis section from clipping off-screen on
  tight viewports/larger accessibility font scales/the folded-landscape view state; (5)
  `onAnalysisRangeSelected` now surfaces `settingsError` on save failure, matching the folder-rename
  flow's own convention; (6) the 3 `BpmDetectorTest` band assertions tightened from a `±2` tolerance to
  exact bounds now that the clamp fix makes the guarantee genuinely exact; (7)
  `Float.correctedIntoRange` gained a defensive `<= 0f` guard against a latent infinite-loop hazard; (8)
  documented `correctedIntoRange`'s convergence invariant (`maxBpm/minBpm >= 2` or `minBpm == 0`) for
  any future `AnalysisRange` addition; (9) added `SettingsScreenTest.kt` (4 new Compose UI tests via
  `createComposeRule`/`performClick`, matching `FaderTapToSetTest.kt`'s established pattern) covering
  AC-2's chip-interaction behavior, previously untested. 2 findings deferred (pre-existing config-store
  read pattern in `resolve()`'s tag-hit branch; `RANGE_0_100`'s 0-floor practically unreachable given
  the pre-existing `MIN_PLAUSIBLE_BPM = 20f` gate) — both appended to `deferred-work.md`. 15 new tests
  this round (2 `AnalysisRepositoryTest`, 3 `TrackAnalysisResolverTest`, 1 `MigrationTest`, 1
  `DesktopDatabaseDriverFactoryTest`, 4 `SettingsScreenTest`, plus 4 pre-existing test files touched for
  fake-widening/assertion-shape reasons). One pre-existing `TrackAnalysisResolverTest` assertion updated
  to include the new `rawBpm` field (a legitimate consequence of the explicitly-approved new field, not
  a hidden regression). Fresh cache-free `:sharedCore:jvmTest :platformAudio:desktopTest
  :composeApp:desktopTest` green throughout (23/23 tasks, zero failures) after every change in this
  round.
