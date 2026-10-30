---
baseline_commit: 6183098643c0f5e82e83bd002ff399805a3c8340
---
# Story 7.3: Measured-grid promotion + library warm-up

Status: done

## Story

As a user,
I want my whole existing library upgraded to measured beat grids and phrase maps in the background,
so that phrase-aligned, true-downbeat mixes work for every track — not only newly analyzed ones (ENH FR-1, FR-2, FR-4, FR-5; UJ-1, UJ-3).

## Acceptance Criteria

1. **Given** a cached track whose committed grid is a BPM-only / legacy / low-confidence fallback,
   **When** it is inactive (not on any deck, not the committed/armed next track, not referenced by an in-flight mix cycle) and a capture yields a grid with confidence ≥ `BeatGridDerivation.MIN_CONFIDENCE`,
   **Then** the committed `beatGrid`, `beat_grid_doc` (MEASURED), phrase map and outro are replaced in **one atomic, expected-row-guarded write**, all derived from the same capture (AD-27 amendment).
2. **And** an Off-Grid Intro track's bar 1 resolves to the true Downbeat after promotion, and its phrase boundaries fall on bar lines of the promoted grid (ENH FR-2, FR-4).
3. **And** a track that becomes active (loaded/committed/armed) while its capture is in flight discards the result — a live or about-to-load deck's grid never changes underneath it (AD-14, AD-28).
4. **And** a capture below confidence keeps the existing grid, records a LOW_CONFIDENCE marker, leaves no completed phrase map built on an untrusted grid, and is not analysis-pending (AD-27, ENH FR-7).
5. **And** promotion never runs BPM/key detection and never reads or writes MP3 tags (ENH NFR-E).
6. **And** a background warm-up queue processes un-promoted tracks on the existing analysis lane at lowest priority, paced and pre-emptible by required analysis, ordered nearest-to-play first (picker ranking against the playing track, then library order), deduplicated with existing structure-refresh jobs; it runs during a live set without stalls, underruns or dead air (ENH NFR-A, SM-C1).
7. **And** each track is attempted a bounded number of times — a completed outcome (promoted or low-confidence) is never retried endlessly, and the queue converges (SM-C1).
8. **And** the picker's scoring, pool, no-repeat and the AD-8 commit gate are unchanged; promotion affects only the grid/structure a later load uses (ENH FR-8).
9. **And** behaviour is identical on Android and Windows, verified by a shared desktop-JVM + Fold7 ART test suite, with per-track promotion cost measured on the Fold7 (ENH NFR-B, NFR-C).

### Acceptance interpretation

- **"Un-promoted / eligible"** = current `analysisVersion`, waveform present (MVP-complete), and the
  decoded `beat_grid_doc` is absent, corrupt, or `BPM_FALLBACK`, **or** `LOW_CONFIDENCE` without a
  stamped capture fingerprint. A row whose doc is `MEASURED`, or `LOW_CONFIDENCE` **with**
  `structure_fingerprint == StructureSignals.FINGERPRINT`, is a **completed outcome** and is never
  re-queued (this is the persistent half of AC-7's convergence — no schema change needed).
- **"Inactive"** = trackId is not `nowPlayingTrackId` of any deck (paused/stopped decks keep their
  identity — stop-as-pause), is not `lastArmedCommit?.track?.id`, and no mix cycle is in flight
  (`mixCycleJob?.isActive`, `pendingMixCycleRetryJob`, or any candidate currently in the engine's
  commit walk). When in doubt, treat as active — skipping a promotion is always safe.
- **AC-4 "no completed phrase map built on an untrusted grid"**: on a low-confidence capture, write
  the grid doc as `LOW_CONFIDENCE` (real measured start/interval, confidence) and the phrase map
  `PhraseDerivation` returns for a non-MEASURED grid (the empty, confidence-0 fallback — it contains
  no boundaries, so it is compatible with any grid and converges). Never persist boundaries derived
  from a sub-threshold grid. The committed `beatGrid` columns stay unchanged.
- **AC-3 discard** must be race-free: the final "still inactive?" check and the guarded write must
  be atomic with respect to activation (load/commit/arm). A check-then-write with a window between
  them does not satisfy AC-3.
- **AC-6 pre-emption**: the analysis worker (`ANALYSIS_DISPATCHER`) is a single FIFO thread with no
  priority. Optional capture already suspends between chunks (`delay`) so queued required work runs
  between chunks. Warm-up must additionally (a) run **one** capture at a time, (b) not start a new
  track while required analysis is pending/in flight or a library scan is running, and (c) never
  use the blocking `sampleForAnalysis`/`Thread.sleep` path.

## Tasks / Subtasks

- [x] **Task 1: Guarded promotion write — repository + SQL** (AC: 1, 3, 5, 8)
  - [x] Add a named query to `Analysis.sq` (no schema change, no migration, no `CURRENT_VERSION`
        bump), e.g. `promoteMeasuredStructure`: `UPDATE analysis SET beat_grid_start_frame,
        beat_grid_interval_frames, beat_grid_doc, phrase_map_doc, outro_anatomy_doc,
        structure_fingerprint WHERE track_id AND analysis_version`.
  - [x] Add `AnalysisRepository.promoteMeasuredStructureIfUnchanged(trackId, expected, grid: BeatGrid,
        gridDoc, phrase, outro, fingerprint): Boolean` mirroring `updateOptionalStructureIfUnchanged`:
        one short `transactionWithResult`, `loadAnalysis(trackId) == expected` guard, version +
        waveform precondition, `encodeDoc` size cap. Never touches bpm/key/raw_bpm/waveform/
        decoded_total_frames. Do **not** use `saveAnalysis` (unguarded, rewrites BPM/key).
  - [x] Red/green repository tests: success writes all six columns atomically; stale `expected`
        (changed bpm/range/grid/docs, newer same-version detection) returns false and writes nothing;
        BPM/key/raw/waveform/decoded length byte-identical after promotion.

- [x] **Task 2: Resolver promotion entry point** (AC: 1, 2, 4, 5, 7, 8)
  - [x] Add `suspend fun promoteIfEligible(trackId, source, stillInactive: () -> Boolean,
        publishGuard: <atomic activation guard, see Task 3>): PromotionOutcome` to
        `TrackAnalysisResolver` with a sealed `PromotionOutcome` (`Promoted`, `LowConfidence`,
        `NotEligible`, `Discarded` (became active / stale row), `Unavailable` (no capture / undecodable),
        `Failed`).
  - [x] Eligibility predicate per "Acceptance interpretation"; expose it (e.g.
        `fun isPromotionEligible(result: AnalysisResult): Boolean`) for the queue builder. Keep it
        separate from `Resolution.Instant` advisory flags and from AD-8's MVP predicate.
  - [x] Reuse `captureOptionalStructure` (suspend, paced, cancellable, decoder closed in `finally`).
        Check `stillInactive()` before opening the decoder and abort early when false.
  - [x] Derive with the **same chain as `detectAndPersist`** (L406-439): `BeatGridDerivation.derive(signals,
        cached.bpm)` → `PhraseDerivation.derive(signals, gridDoc) ?: PhraseMapDoc(emptyList(), 0f)` →
        `OutroDerivation.derive(signals, gridDoc, confident phrase boundaries)`. One capture, one
        provenance. `MEASURED` → committed `BeatGrid(doc.startFrame, doc.intervalFrames)`.
  - [x] Low confidence (AC-4): publish via the existing `updateOptionalStructureIfUnchanged` (grid doc
        `LOW_CONFIDENCE`, fallback phrase, derived outro, fingerprint stamped only for non-EMPTY
        signals); committed grid untouched. EMPTY signals → `Unavailable` (retryable, not completed).
  - [x] Never call `analyzer` BPM/key detection, `tagExtractor`, `tagWriter`, or `clearBpmTag`.
  - [x] Do **not** change `refreshStructureIfNeeded` semantics (7.2: never moves the committed grid;
        incompatible phrase maps stay retryable). After a promotion, its `gridMismatch` path naturally
        stops firing because phrase and grid now agree.
  - [x] Resolver tests (extend `StructureDegradationResolverTest` or a new
        `StructurePromotionResolverTest`, reusing `SteadyStructureDetectionPort` and the Fixture
        pattern): BPM_FALLBACK/legacy/no-doc rows promote; Off-Grid Intro fixture (steady beats
        starting well after frame 0) yields grid start = first steady beat and phrase boundaries on
        bar lines of the promoted grid (`PhraseMapDoc.decode(doc, promotedGrid) != null`);
        low-confidence keeps grid + writes LOW_CONFIDENCE + no boundaries; MEASURED and completed
        LOW_CONFIDENCE rows are `NotEligible`; zero detector/tag calls (`assertNoRequiredWork`);
        `stillInactive` false before capture → no decoder opened; stale row at publish → `Discarded`.

- [x] **Task 3: Activation guard in `MixerController`** (AC: 3, 8)
  - [x] Introduce a single activation lock/guard owned by the controller. Mark a track active under
        it **before** its grid can be read for a deck: manual load (`onTrackTap`/load job), engine
        commit (`MixCycleOutcome.Committed` → `lastArmedCommit` set, L2342/L2489), restore
        (`restoreSession` deck reloads), and while a mix cycle is in flight.
  - [x] Promotion publish runs `check inactive → guarded write` inside the same guard so activation
        and publish are mutually exclusive (keep the critical section to the DB transaction only;
        never hold it across capture or suspension).
  - [x] Cancel an in-flight promotion job for a track when it becomes active (cooperative; its result
        is discarded either way).
  - [x] Tests (shared policy suite, Task 6): promotion gated while the track is loaded on Deck 1/2
        (including PAUSED), while it is `lastArmedCommit`, and while a cycle is in flight; activation
        landing mid-capture (use `captureGate`) → `Discarded`, deck/`DeckState.beatGrid`, pre-roll and
        published envelopes unchanged, committed row unchanged.

- [x] **Task 4: Warm-up queue** (AC: 6, 7, 8)
  - [x] Add a small orchestrator (e.g. `LibraryWarmUp` in
        `sharedCore/src/jvmAndAndroidMain/.../core/`) owned by `MixerController`, launched from
        `start()` on the controller scope. One promotion at a time on `ANALYSIS_DISPATCHER`.
  - [x] Ordering: when a deck is playing, rank via the picker's **side-effect-free**
        `HarmonicBpmPicker.rankCandidates(...)` (never `pickNext`, which records a MixPlan). Add a
        narrow passthrough on `MixCycleEngine` (its `picker` is private) rather than injecting a second
        picker. Append remaining eligible tracks in `libraryRepository.list()` order. Re-order on deck
        change / commit; no ordering requires a playing deck.
  - [x] Pre-emption: do not start the next track while required analysis is pending or in flight
        (add a small in-flight counter around the existing required `detectAndPersist` dispatches —
        controller on-load path L1093-1102 and `MixCycleEngine.awaitAnalysis` L434-470), while a
        library scan runs (`libraryScanJob`), or while the track is active. Pace between tracks.
  - [x] Dedup: share the per-track job map with `refreshStructureInBackground`
        (`structureRefreshJobs`) so a track is never captured twice concurrently.
  - [x] Convergence: persistent completion via the eligibility predicate (Task 2); per-process
        attempt cap (e.g. 2) for `Unavailable`/`Failed`/`Discarded` so failures never loop. Queue
        terminates when no eligible, under-cap track remains; it re-arms on library scan/ingest.
  - [x] Library scan: for inactive `Instant` rows that are promotion-eligible, the scan calls the
        same promotion entry (through the shared job map) instead of a plain optional refresh, so
        there is one promotion lane.
  - [x] No new UI, settings, status text, or loading state (engine-only; UX unchanged).

- [x] **Task 5: Invariants preserved** (AC: 5, 8)
  - [x] Picker ranking/commit/no-repeat/pool results identical before and after promotion for the
        same inputs except where a later load uses the promoted grid (reuse 7.2
        `rankedPoolAndCommit` style comparison with promoted vs un-promoted rows).
  - [x] AD-8 commit gate unchanged: a promotion-eligible row is committable immediately; warm-up never
        produces Loading/`ANALYZING_MESSAGE`; required-analysis wait/deadline tests still pass.
  - [x] Tag read/write counters zero across all promotion and warm-up scenarios.

- [x] **Task 6: Cross-target policy suite + Fold7 cost** (AC: 3, 6, 7, 9)
  - [x] Add `StructurePromotionPolicyCases` under `platformAudio/src/diagnosticTest/.../diagnostics/`
        with thin wrappers `platformAudio/src/desktopTest/.../StructurePromotionParityTest.kt` and
        `platformAudio/src/androidInstrumentedTest/.../StructurePromotionParityInstrumentedTest.kt`
        (same pattern as 7.2's `StructureDegradation*`; Gradle already wires `diagnosticTest`).
  - [x] Cases: promotion of inactive tracks; active-track gating (on deck, paused, armed, in-flight
        cycle); mid-capture activation discard; warm-up order follows ranking then library order;
        warm-up yields to required analysis (required job queued mid-warm-up completes before the next
        warm-up track starts); set keeps cycling with warm-up running (no stall/dead air, MVP
        envelopes); convergence (queue drains, no re-queue of completed outcomes, failure cap).
  - [x] Fold7 cost: an opt-in (disabled-by-default, like the existing timing diagnostic) instrumented
        measurement of per-track promotion wall-clock at default `CHUNK_PACING_MS` on the Fold7 for
        at least one 3–6 minute track; record result vs the pacing model (~105 s / 3 min,
        ~211 s / 6 min) in the verification note. This closes the 6.1 NFR-C on-device deferral for
        the promotion path.

- [x] **Task 7: Verification + records** (AC: 1–9)
  - [x] Focused tests, then the full gate under the provisioned JDK 17 (see commands). Record the
        **actual** result; never tick this task on a failed or pending gate (7.2 review lesson).
  - [x] Filtered Fold7 run of `StructurePromotionParityInstrumentedTest` (device serial recorded).
  - [x] Update `deferred-work.md` (close the 7.2 promotion deferral entry), the story File List,
        Change Log, Completion Notes, and sprint status → review.

## Dev Notes

### Why this story exists

Story 7.2 removed mandatory structure-only re-detection (correct — instant loads), so the only path
that adopts a measured grid is required detection (`detectAndPersist`), which tag-fast-path tracks
never reach. The 7.2 code review chose: keep incompatible phrase maps retryable now (done in
`f3b30f9`), and promote measured grids for inactive tracks here. Source:
`sprint-change-proposal-2026-10-28.md`; AD-27 amendment in `ARCHITECTURE-SPINE.md`.

### Safety analysis (verified 2026-10-28 against code)

- Picker reads only bpm/key (`HarmonicBpmPicker.kt:114,126,227,238`); committed MixPlans store
  bpm/key, not grid frames.
- Armed path loads the incoming deck first (`DeckTrackLoaded`, `MixerController.kt:2354`) then reads
  its grid on demand (L2355-2363) → pre-roll (L2389-2391) → planner reads playing-deck grid/docs
  fresh (L2398-2455). **Risk window:** between `Committed` and the L2355 read the track is chosen but
  not loaded — this is why "committed/armed" counts as active.
- `publishScheduleIfDue` (L442-469) re-reads the on-deck track's grid from the repository each time.
- Session restore re-picks (`maybeReArmRestoredSet` L3241-3274); persisted schedule frames are never
  replayed. Historical MixPlan frames remain provenance only (AD-6).

### Current code to reuse (do not reinvent)

| Need | Existing code |
|---|---|
| Paced, cancellable capture | `TrackAnalysisResolver.captureOptionalStructure` (L543-561; `delay`-based, decoder closed in `finally`) |
| Derivation chain | `detectAndPersist` L406-439 (grid → phrase → outro, MEASURED adoption rule) |
| Guarded optional write | `AnalysisRepository.updateOptionalStructureIfUnchanged` (L30-50) |
| Per-track job dedupe | `MixerController.structureRefreshJobs` + `refreshStructureInBackground` (L1135-1148) |
| Analysis worker | `ANALYSIS_DISPATCHER` (L79-86): single daemon thread, `MIN_PRIORITY`, FIFO |
| Side-effect-free ranking | `HarmonicBpmPicker.rankCandidates` (L205); records no MixPlan (only TTL `purgeExpired`) |
| Armed/next track | `@Volatile lastArmedCommit` (L324); `mixCycleJob` (L240); `pendingMixCycleRetryJob` (L293) |
| Deck identity | `store.state.value.decks[id]?.nowPlayingTrackId` |
| Fixtures | `SteadyStructureDetectionPort` (MEASURED), `StructureDegradationResolverTest.Fixture`, `StructureDegradationPolicyCases.Ports/Fixture` (`captureGate`, `requiredGate`) |

### Must be preserved

- `refreshStructureIfNeeded` never moves the committed grid (test "optional refresh cannot move the
  live grid"); 7.2 marker repair, `gridMismatch` retryable phrase, `published || markerRepaired`.
- `resolve()` stays synchronous, decode-free, and its AD-8 / stale-version / tag fast-path rules.
- `detectAndPersist` behaviour including its tag write-back (required path only).
- Scan refusal while any deck plays; 7.1 scheduler, envelopes, provenance; 7.2 policy suite green.
- AD-14/18/20: no store access from the audio callback; nothing structure-related in audio-facing
  snapshots; production logic stays in sharedCore.

### Architecture constraints

- AD-27 amendment (2026-10-28): inactive-only promotion; one atomic expected-row-guarded write of
  grid + doc + phrase + outro from the same capture; no BPM/key/tags; mid-capture activation
  discards; warm-up on the AD-8 lane, lowest priority, paced, pre-emptible, nearest-to-play first.
- AD-26: additive, presence-gated; no `CURRENT_VERSION` bump; `MIN_CONFIDENCE` 0.6 (grid), 0.4
  (phrase/outro).
- AD-28: positions in source-file frames at 48 kHz; conversion once at schedule time — promotion only
  changes stored source-frame values.
- ENH NFR-A/C, SM-C1: never block UI/load/mix; bounded cost; no "ever-more-perfect" re-analysis loop.

### Known risks

- **Decoder concurrency:** a paused optional capture keeps its decoder open while required work runs;
  multiple concurrent captures each hold a decoder. Hence one warm-up capture at a time.
- **Blocking work on the worker:** `detectAndPersist`/`verifyDecodedLength` block the thread for
  minutes; warm-up simply waits — never interleave blocking capture into warm-up.
- **Fold7 cost:** pacing model ≈105 s per 3-min track; a 500-track library is many hours of low-
  priority work. Ordering (nearest-to-play) is what makes this useful early; measure on device.
- `rankCandidates` performs an idempotent TTL `purgeExpired` write — acceptable; do not add a second
  ranking implementation.

### Commands

```powershell
$env:JAVA_HOME = "$env:USERPROFILE\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"
.\gradlew.bat :sharedCore:jvmTest --tests '*StructurePromotion*' --tests '*StructureDegradationResolverTest' --tests '*TrackAnalysisResolverTest' --tests '*AnalysisRepositoryTest' --console=plain
.\gradlew.bat :platformAudio:desktopTest --tests '*StructurePromotionParityTest' --tests '*StructureDegradationParityTest' --console=plain
.\gradlew.bat :platformAudio:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=com.ocbpautomixer.audio.StructurePromotionParityInstrumentedTest' --console=plain
.\gradlew.bat :sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest :sharedCore:compileDebugKotlinAndroid :platformAudio:compileDebugKotlinAndroid :composeApp:compileDebugKotlinAndroid --console=plain
```

Fold7 serial last verified `RFCY71NTX8Y` (SM-F966B, Android 17). Known flake: `MixerControllerTest`
CUE press-and-hold (L1390, deferred) — record honestly if it recurs; do not modify it here.

### Project Structure Notes

- sharedCore `commonMain`: repository + SQL. sharedCore `jvmAndAndroidMain`: resolver, controller,
  warm-up orchestrator (same source set as `MixerController`/`MixCycleEngine`).
- platformAudio `diagnosticTest`: shared JVM/ART policy cases; thin desktop/Android wrappers.
- No composeApp changes expected beyond any constructor wiring needed if `MixCycleEngine` gains a
  passthrough (`main.kt` L133-153, `MainActivity.kt` L109-130, `MediaPlaybackServiceInstrumentedTest`).
- No new dependencies. Pins: Kotlin 2.4.10, SQLDelight 2.3.2, serialization 1.11.0, coroutines 1.9.0.

### Previous story intelligence (7.2)

- Expected-row compare-and-set via full `AnalysisResult` equality works on both targets; compare
  against a fresh `loadAnalysis` snapshot, never a resolver-adjusted copy.
- `saveAnalysis` merge-preserves null docs — use fresh rows/databases for absence variants.
- Use latch-gated captures with `finally` release; cancel/join controller scopes before closing
  drivers (reflection helper already in `StructureDegradationPolicyCases.Fixture.close`).
- Don't tick verification tasks on an unfinished/failed gate; record Fold7 evidence with serial.
- Avoid PowerShell `Get-Content`/`Set-Content` rewrites of UTF-8 artifacts (corrupts dashes/arrows).

### References

- `_bmad-output/planning-artifacts/epics.md` — Story 7.3 (+ 7.2, Epic 6).
- `_bmad-output/planning-artifacts/sprint-change-proposal-2026-10-28.md`.
- `_bmad-output/planning-artifacts/architecture/architecture-OCBP Auto Mixer-2026-08-13/ARCHITECTURE-SPINE.md` — AD-8, AD-26, AD-27 (amended 2026-10-28), AD-28, AD-14/18/20.
- `_bmad-output/planning-artifacts/prds/prd-OCBP Auto Mixer-2026-10-18/prd.md` — FR-1/2/4/5, NFR-A/C, SM-C1/C2.
- `_bmad-output/implementation-artifacts/7-2-graceful-degradation-picker-unchanged.md` — review findings + decision.
- `_bmad-output/implementation-artifacts/6-1-…`, `6-2-…`, `6-4-…` — capture lane, grid derivation, phrase compatibility.
- `_bmad-output/routines/logs/auto-mix-timing-diagnostic-2026-10-25.md` — only Fold7 whole-track figure (176 s / 280 s audio, full pass).

## Dev Agent Record

### Agent Model Used

Claude Opus 5.5 (`github-copilot/claude-opus-5.5`).

### Debug Log References

- Task 1: 3 repository tests added (red = missing API/compile), green 21/21 `AnalysisRepositoryTest`.
- Task 2: 4 resolver promotion tests in `StructureDegradationResolverTest`; written together with the
  implementation (not a strict red-first run). Green: 11/11 + `TrackAnalysisResolverTest` 53/53.
- Task 3/6 negative control: with the save-time guard bypassed (`publishIfInactive` always
  publishing), `activationDuringCaptureDiscards` FAILED ("a track activated before publish was
  promoted: BeatGrid(48000, 24000)"); restored → PASS. The mid-capture variant is additionally
  protected by cooperative cancellation (`markTrackActive` cancels the promotion job).
- Task 4 negative control: the end-to-end `warmUpYieldsToRequiredAnalysis` could NOT detect removal
  of the required-analysis counter (required work already blocks the single FIFO worker), so a direct
  sharedCore test `LibraryWarmUpControllerTest` was added; with the counter check removed it FAILED
  (expected 0 captures, was 1); restored → PASS.
- Desktop: `StructurePromotionParityTest` 6/6, `StructureDegradationParityTest` 9/9.
- Fold7 `RFCY71NTX8Y` (SM-F966B, Android 17): `StructurePromotionParityInstrumentedTest` 6 pass + 1
  opt-in skipped (2026-10-28T23:21:51); `StructureDegradationParityInstrumentedTest` 9/9
  (2026-10-28T23:22:08).
- Fold7 promotion cost (opt-in `ocbpPromotionCost=1`, real `AndroidDecodePort` + `KotlinDetectionPort`,
  default 50 ms pacing, synthetic 180 s 120 BPM WAV with a 2 s off-grid intro): **117.8 s** elapsed,
  outcome `Promoted`, grid `BeatGrid(96000, 24000)` `MEASURED` (true Downbeat after the intro).
  Pacing model predicted ≈105 s; ≈12% decode/DSP overhead on device.
- Full gate (JDK 17): run 1 — sharedCore 700 tests / 1 failed (`Story 7_1 review - prompt bass swap…`,
  `MixerControllerTest.kt:2522`, `NoSuchElementException: Key DECK_1`): pre-existing race — the plan is
  recorded (`recordScheduledPlan`, L2655) before envelopes publish (L2666/2671) and the test reads the
  snapshot as soon as the plan appears; it passed in the previous full run. platformAudio 145/0,
  composeApp 97/0, all three Android compiles green. Run 2 (sharedCore re-run): 700/0.
  Logs: `%LOCALAPPDATA%/Temp/opencode/story-7-3-{core,gate,gate-retry,promo-desktop,fold7,fold7-final,fold7-72}.log`.

### Implementation Plan

- Repository: one guarded transaction writes committed grid + docs + fingerprint (new
  `promoteMeasuredStructure` query; no schema change).
- Resolver: `isPromotionEligible` (completed = MEASURED, or LOW_CONFIDENCE with capture fingerprint) and
  `promoteIfEligible(trackId, source, PromotionGuard)` reusing the paced optional capture and the
  `detectAndPersist` derivation chain; no detector/tag calls.
- Controller: activation epochs under one lock — `markTrackActive` at manual load, session restore,
  engine commit and arm (before any grid read); a promotion publishes only when its track is off both
  decks, not armed, and its epoch is unchanged since capture began. Warm-up loop lives in the
  controller (one track at a time, picker ranking then library order, waits while required analysis /
  scan runs, per-process attempt cap 2, idles when drained, re-armed after a scan). Scan reuses the
  same promotion path and falls back to 7.2 optional maintenance when promotion doesn't complete.
- Warm-up is a constructor switch (`libraryWarmUpEnabled`, default false so existing tests are
  unchanged), enabled in desktop `main.kt` and Android `MainActivity`; no UI/settings.

### Completion Notes List

- Ultimate context engine analysis completed - comprehensive developer guide created.
- All 7 tasks implemented and verified on desktop and the Fold7; ACs 1–9 covered by repository,
  resolver, controller and shared JVM/ART policy tests plus the opt-in on-device cost measurement.
- `REQUIRED_ANALYSIS_IN_FLIGHT` wraps on-load and engine-kicked `detectAndPersist`; the scan's own
  required pass is covered by the warm-up's scan-running check instead.
- Limitations: the armed-track exclusion is exercised through the live auto-DJ cycle (decks' grids
  always equal their stored rows) rather than by forcing a promotion at the exact commit instant; the
  per-process attempt cap resets on app restart (completed outcomes persist, failures may retry once
  per launch); the cost figure uses a synthetic WAV, not a real MP3 library track.
- New deferred item: the Story 7.1 prompt-bass-swap test race (above).

### File List

- `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Analysis.sq`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/AnalysisRepository.kt`
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt`
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixCycleEngine.kt`
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/metadata/AnalysisRepositoryTest.kt`
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/StructureDegradationResolverTest.kt`
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/LibraryWarmUpControllerTest.kt` (new)
- `platformAudio/src/diagnosticTest/kotlin/com/ocbpautomixer/audio/diagnostics/StructurePromotionPolicyCases.kt` (new)
- `platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/StructurePromotionParityTest.kt` (new)
- `platformAudio/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/audio/StructurePromotionParityInstrumentedTest.kt` (new)
- `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt`
- `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt`
- `_bmad-output/implementation-artifacts/7-3-measured-grid-promotion-library-warm-up.md`
- `_bmad-output/implementation-artifacts/sprint-status.yaml`
- `_bmad-output/implementation-artifacts/deferred-work.md`
- `_bmad-output/test-artifacts/story-7-3-verification-2026-10-28.md` (new)

## Change Log

- 2026-10-28: Created via bmad-create-story from the approved sprint change proposal; status → ready-for-dev.
- 2026-10-28: Implemented Tasks 1–7 (guarded promotion write, resolver promotion, activation guard,
  library warm-up, shared JVM/ART suite + Fold7 cost); status → review.
- 2026-10-28: Code review — 6 patches applied (in-flight engine candidate counted as active;
  resilient/restartable warm-up loop; attempt cap counts only Unavailable/Failed — deliberately
  narrower than Task 4's original wording, so Discarded/dedupe skips retry; bounded idle/blocked
  re-check; refresh cancels a stale promotion; paused-deck + no-Loading assertions), 4 deferred.
  Gate: sharedCore 700/0, platformAudio 145/0, composeApp 97/0, Android compiles green; Fold7
  promotion 6 pass + 1 opt-in skipped (23:34:21), degradation 9/9 (23:34:33). Armed and in-flight
  candidate exclusion remain verified indirectly (live auto-DJ cycle invariant), not by a forced
  commit-instant race test. Status → done.

## Review Findings

Code review 2026-10-28 (Blind Hunter + Edge Case Hunter + Acceptance Auditor; same model as dev — a different-model re-review is still recommended).

- [x] [Review][Patch] An auto-DJ candidate is not "active" while the engine's commit walk is evaluating/loading it (before `Committed` returns) — expose the in-flight candidate from `MixCycleEngine` (incl. force path) and include it in `isTrackActiveLocked` [MixCycleEngine.kt ~L174/L266; MixerController.kt isTrackActiveLocked]
- [x] [Review][Patch] Warm-up loop has no per-iteration error handling — one throw (bad URI, ranking) kills it for the process; wake cannot restart it [MixerController.kt startLibraryWarmUp/wakeLibraryWarmUp]
- [x] [Review][Patch] Attempt cap counts non-failures: a dedupe skip (`null`) and `Discarded` (activation/stale row) consume attempts, locking out tracks the user plays; count only `Unavailable`/`Failed` [MixerController.kt startLibraryWarmUp]
- [x] [Review][Patch] A drained warm-up only re-arms after a scan (not ingest, new analysis or unload) and a Blocked queue re-scans the whole library every second while the playing track is eligible — bounded idle re-check + slower Blocked re-check [MixerController.kt startLibraryWarmUp/nextWarmUpPick]
- [x] [Review][Patch] `refreshStructureInBackground` does not dedupe against an active promotion job for the same track — cancel it [MixerController.kt refreshStructureInBackground]
- [x] [Review][Patch] Ticked tests missing: paused-deck gating and "warm-up never shows Loading/ANALYZING" assertions; armed/in-flight gating only indirect — add the paused/Loading checks and record the remaining limitation honestly [StructurePromotionPolicyCases.kt]
- [x] [Review][Defer] Library scan runs promotion captures inline (longer scans; scan blocks warm-up ordering) — deferred, scan is user-initiated and refused while playing
- [x] [Review][Defer] `publishIfInactive` holds `activationLock` across the short guarded DB transaction, so `markTrackActive` (UI path) can wait one transaction — deferred, low
- [x] [Review][Defer] Per-process attempt cap / module-global `REQUIRED_ANALYSIS_IN_FLIGHT` / sleep-based negative checks in tests / opt-in cost test has no budget assertion — deferred, low
- [x] [Review][Defer] Repository stale-row test covers one combined variant (no docs-only or stale-version case) — deferred, coverage gap

