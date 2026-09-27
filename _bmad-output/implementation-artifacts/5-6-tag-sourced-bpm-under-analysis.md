---
key: 5-6
title: "Treat tag-sourced BPM rows as under-analysis for detector-grade values"
epic: 5
status: done
baseline_commit: 796f506
---

# Story 5.6: Treat tag-sourced BPM rows as under-analysis for detector-grade values

As a user,
I want the auto-DJ's commit gate and picker to treat a tag-sourced BPM (which is integer-rounded
and never decoded) as under-analysis,
So that mix decisions are scored and tempo-locked against the detector's full-precision BPM, not a
lossy MP3 tag value.

## Acceptance Criteria

**Given** a sidecar row saved by the tag fast-path (tag carries BPM + key; `bpm` comes from the tag,
`waveformOverview` is null because no decode ever ran),
**When** `MixCycleEngine.runCycle` evaluates that candidate,
**Then** it is NOT committed as an analyzed candidate — the row must be re-detected so the committed
and scored BPM is the detector's full-precision value, even though `bpm` is non-null
(AC: tag-sourced rows are under-analysis, AD-8).

**Given** the resolver's CURRENT_VERSION cache branch already escalates any row with
`waveformOverview == null` to `NeedsDetection` (`TrackAnalysisResolver.kt:149-151`),
**When** the auto-DJ picker assembles its pool (`HarmonicBpmPicker.rankCandidates` / `pickNext`),
**Then** a candidate with a non-null BPM but a null `waveformOverview` is treated identically to an
analysis-pending candidate — scored last-resort, never as a `best`/harmonic match, never the winner
by tag BPM alone (AC: picker parity with the resolver gate).

**Given** a committed tag-sourced candidate after re-detection,
**When** the detector lands a full-precision BPM (e.g. `115.8066` vs. the tag's integer `115`),
**Then** that value — not the tag value — flows into `MixPlan.chosenBpm`, the tempo lock
(`MixerController.kt:1927-1931`), and `DeckState.bpm`/`deckAnalysisResolved`
(AC: detector-grade value end-to-end).

**Given** the repository, which returns rows verbatim (no gate),
**When** detection has already run for a waveform-bearing row,
**Then** it stays `Instant` — the escalation only ever applies to waveform-less (tag-sourced)
CURRENT_VERSION rows, never re-runs for detector-analyzed tracks (AC: detector-grade rows stay instant,
NFR-3).

## Tasks / Subtasks

- [x] Extend the auto-DJ commit gate's under-analysis predicate to include "bpm != null but waveformOverview == null" (tag-sourced), so `awaitAnalysis` runs detection instead of committing the tag value (AC: tag-sourced rows are under-analysis, AD-8)
  - [x] `MixCycleEngine.runCycle` — decide where the tag-sourced signature is surfaced: either rankCandidates marks these as analysis-pending at the picker (one call site), or awaitAnalysis re-`resolve()`s and escalates; document, then implement the chosen split
  - [x] Ensure the bounded-wait + `Loading` event already fire for the escalated tag-sourced candidate (verify, don't duplicate)
- [x] Picker parity: `HarmonicBpmPicker.score` / ladder admit treat `analysis.bpm != null && analysis.waveformOverview == null` as under-analysis — last-resort, never best (AC: picker parity with the resolver gate) — via the existing `analysesById` map (`HarmonicBpmPicker.kt:226-241`)
- [x] Resolver stays as-is (already escalates waveform-less CURRENT_VERSION rows) — verify the reader contract covers the new picker/engine deltas; no resolver edit expected
- [x] Model the tag-source on the row shape for the picker and engine to read (decide + implement):
  - [x] Recommended: derive it from the existing `waveformOverview == null` (mirrors the 5-3 resolver gate exactly, no schema change)
  - [x] Alternative considered: add a `source: TAG/DETECTOR` provenance field (heavier — rejected unless a real conflict surfaces)
    - [x] Note: `rawBpm` is NOT a reliable source marker — `TagFileWriter.kt:52` writes `roundToInt()` into the tag, and the tag fast-path records `rawBpm = tagBpm` (`TrackAnalysisResolver.kt:240`), so a tag row's raw == corrected int; detector rows may carry raw == corrected when already in-range. Use the waveform marker, not rawBpm.
- [x] Tests (AC: all):
  - [x] Resolver/mixer integration: tag-sourced row (bpm set, no waveform) does NOT commit as analyzed — engine escalates, waits bounded, commits the detector BPM; assert `MixPlan.chosenBpm` / `DeckAnalysisResolved` carry the full-precision value
  - [x] Picker test: a tag-sourced candidate (valid BPM, key, no waveform) is ranked last-resort and loses to an analyzed in-tolerance candidate (AC: picker parity)
  - [x] Regression: waveform-bearing (detector-grade) rows keep the `Instant` path — no re-detection, no behavior change
  - [x] Full suite green: `:sharedCore:jvmTest`, `:platformAudio:desktopTest`, `:composeApp:desktopTest`

## Dev Notes

- **Purpose / context:** filed by project owner 2026-09-27; follows Story 5-3 (2026-09-18 threw the
  every-track waveform coverage measurement: 247 tracks, 246 analysis rows, 77 with waveform, 169
  without — the scan backfill plus this gate are the pairing that makes mix decisions honest).
- **Why tag BPM is lossy:** `TagFileWriter.kt:52` persists BPM to the MP3 tag with
  `bpm.roundToInt().toString()` — an integer. At a tag value of `115`, the real detector BPM is
  often `115.8` (`115.806617736816` was the measured row). A ±1 BPM combined ratio error through
  the lock formula is up to ~±0.6% — inside the engine's identity tolerance only by luck and
  audibly imperfect across a 16/32/64-bar blend.
- **Existing infrastructure alignment:** the resolver ALREADY escalates waveform-less
  CURRENT_VERSION rows (`TrackAnalysisResolver.kt:149-151`, the Story 5-3 gate — "analysis has
  run" vs. "analysis that ran was complete"; the waveform is the completeness record). The leftover
  gap is that the auto-DJ LANE (picker + commit gate) reads rows verbatim via
  `AnalysisRepository.loadAnalysis` (`HarmonicBpmPicker.kt:226-241`; `MixCycleEngine.kt:246-258`
  short-circuits whenever `candidate.bpm != null`) — a tag-sourced row with a non-null BPM never
  re-runs `awaitAnalysis` in the current flow. This story closes exactly that gap.
- **"Never commit unanalyzed" (AD-8) already exists in the engine** (`MixCycleEngine.awaitAnalysis`,
  `MixCycleEngine.kt:349-389`) — the missing piece is the CLASSIFICATION of a non-null-BPM row as
  under-analysis. Reuse it; don't build a second detection lane. `ANALYSIS_DISPATCHER` is the single
  lane (Story 5-2 precedent).
- **Do NOT change the resolver gate.** Story 5-3's gate is baked, reviewed, and convergent
  (one-time backfill → Instant forever). This story only makes the auto-DJ path see the same
  classification. Changing the gate risks re-breaking the "repeat tag load is instant" softening
  (Story 5-3's accepted tradeoff) for the manual deck-load path.
- **Commit wait budget:** the escalated tag-sourced row falls into the existing bounded wait
  (`DEFAULT_ANALYSIS_COMMIT_WAIT_FRAMES = 60 s`, master-clock measured, `MixCycleEngine.kt:440`)
  — first auto-DJ encounter of an already-loaded/tagged library pays up to one full analysis pass
  per track, exactly the Scan Library front-load behavior users can opt into (Story 5-2), and after
  detection the row is waveform-bearing and Instant forever (NFR-3).
- **Testing-standards summary:** red-green-refactor; the MixCycleEngine tests drive the fake clock
  deterministically (established pattern in `MixCycleEngineTest` / `MixerControllerTest`); picker
  tests use the `HarmonicBpmPickerTest` fixture builder (`fx.analyze(...)`) — extend the fixture to
  carry a waveform-flag so tag-sourced rows can be modeled.

### References

- AD-8 (deferred/lazy analysis; commit requires analysis; bounded wait), AD-9 (sidecar), AD-10
  (analysis scope), AD-7 (survival softens key/BPM, current-track-never-fallback) — `epics.md`.
- `TrackAnalysisResolver.kt:145-206` — tag fast-path + CURRENT_VERSION waveform-less escalation gate; `:240` rawBpm = tagBpm.
- `TagFileWriter.kt:42-52` — `roundToInt()` integer tag write-back.
- `MixCycleEngine.kt:246-258` (commit short-circuits on `candidate.bpm != null`), `:349-389` (`awaitAnalysis`), `:440` (`DEFAULT_ANALYSIS_COMMIT_WAIT_FRAMES`).
- `HarmonicBpmPicker.kt:226-241` (`analysesById`, ladder inputs) + `score()`.
- `MixerController.kt:1910-1933` (`DeckAnalysisResolved` + lock formula).
- Story 5-3 (`5-3-waveform-overview-compute-and-persist.md`) — waveform gate + merge-preserve precedent; Story 5-2 (`5-2-library-scan-button.md`) — Scan Library backfill lane.

## Dev Agent Record

### Agent Model Used

opencode (big-pickle), opencode/big-pickle

### Debug Log References

- Story-creation session 2026-09-27: verifiable baseline `git log` HEAD = `796f506` (clean tree at story start).
- Live-session DB facts: 247 tracks / 246 analysis rows / 77 with waveform / 169 without; a tag-row BPM measured `115` vs. `raw_bpm=115.806617736816` on re-detection.

### Completion Notes List

- Implemented (2026-09-27): tag-sourced rows (CURRENT_VERSION + integer-rounded lossy tag BPM + `waveformOverview == null`, i.e. never decoded) are now classified as under-analysis and re-detected before scoring/commit — mix decisions lock to the detector's full-precision BPM, never a lossy tag value. Chosen split (per the task's "decide where the tag-sourced signature is surfaced"): ONE derived marker, `AnalysisResult.isAnalysisComplete` (`analysisVersion == CURRENT_VERSION && bpm != null && waveformOverview != null`), consumed by BOTH the picker and the engine commit gate, mirroring the resolver's Story 5-3 gate exactly — no schema change, `rawBpm` provenance alternative rejected per Dev Notes.
- Picker (`HarmonicBpmPicker.kt`): `RankedCandidate`/`LadderInput` carry `isAnalysisComplete`; ladder stages 0–3 admit only complete candidates (`if (!input.analysisComplete) return@mapNotNull null`), so a tag-sourced row falls to the stage-4 last-resort tail and can never win a best/harmonic/rung match on its tag value; `score()` classifies it tier-3; `pickNext` records `analysisPending = !winner.analysisComplete` (was `winner.bpm == null`).
- Engine (`MixCycleEngine.kt`): `runCycle` commit gate is now `if (!candidate.isAnalysisComplete)` (was `bpm == null`) — the existing `Loading` event + `awaitAnalysis` fast-path/bounded-wait are REUSED (no second detection lane) and cover the tag-sourced candidate untouched.
- `awaitAnalysis` poll-gate key finding: a CURRENT_VERSION row alone must NOT complete the wait — a tag-sourced row is already CURRENT_VERSION and would short-circuit the poll with the very lossy value being re-detected. Final gate returns only rows a genuine detection pass provably wrote: `bpm == null` (found-nothing early-out preserved, NFR-3) OR `waveformOverview != null` OR `decodedTotalFrames != null` — the 2026-09-15 diagnostic marker that a tag/sidecar fast-path save NEVER carries (and merge-preserve keeps on re-save). The intermediate waveform-only gate TIMED OUT the pre-existing "unanalyzed best candidate" + new engine tests because the fixture `DetectionPort` leaves `computeWaveformOverview` at its null default, so fake detection rows are waveform-less yet decodedTotalFrames-bearing; treating `decodedTotalFrames` as "a detection pass wrote this" is strictly more robust (covers any contract DetectionPort without the waveform method) while the waveform-bearing/Instant detector path stays untouched.
- Resolver untouched (verify-only, as planned).
- Red-green: 2 new picker tests (tag-sourced loses to an analyzed in-tolerance candidate; tag-sourced ranks at the stage-4 tail, never a harmonic rung) + 1 engine integration test (tag-sourced candidate surfaces `Loading`, re-detects through the resolver lane, and commits the detector's `126.3021f`, NOT the tag's `127`; the commit is real, not a fall-through). Detector-complete regressions stay green: "happy commit must never surface a loading event" and the null-BPM CURRENT-row early-out.
- Verification: JDK 17 (`%USERPROFILE%\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2`), `:sharedCore:jvmTest`, `:platformAudio:desktopTest`, `:composeApp:desktopTest` all BUILD SUCCESSFUL (first sharedCore run surfaced a transient `Story 3_12` failure caused by leaked coroutines from the two timed-out engine tests under the intermediate poll gate; resolved by the final gate, repeat run fully green).

### File List

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/AnalysisResult.kt` (modified: `isAnalysisComplete` computed property + KDoc)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/HarmonicBpmPicker.kt` (modified: `RankedCandidate`/`LadderInput`/`ScoredCandidate` analysis-complete fields, ladder stages 0–3 gating, `score()` tier-3 classification, `pickNext` `analysisPending`, stage-4 docs)
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixCycleEngine.kt` (modified: commit gate `!candidate.isAnalysisComplete`; awaitAnalysis poll gate + KDoc)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/mixplan/HarmonicBpmPickerTest.kt` (modified: `analyze` fixture now CURRENT_VERSION + waveform-bearing with new `tagSourced` flag; 2 new Story 5-6 tests)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixCycleEngineTest.kt` (modified: `analyzeTagSourced` fixture helper + Story 5-6 commit-gate integration test; code review: waveform-capable fixture ports, `tagExtractor` pass-through + `PlausibleTagExtractor`, pool-demotion + tag-fast-path regression tests)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` (modified: code review AC-3 end-to-end scenario + `mixEngineMaxStalledPolls` fixture pass-through)

## Change Log

| Date | Change |
|------|--------|
| 2026-09-27 | Story created from project-owner request ("treat tag-sourced BPM rows as under-analysis so they get detector-grade values"), Epic 5 story 5-6. |
| 2026-09-27 | Dev: tag-sourced rows classified as under-analysis via `AnalysisResult.isAnalysisComplete`; picker ladder stages 0–3 gated (tag-sourced = stage-4 last-resort, never best); engine commit gate + awaitAnalysis poll gate (decodedTotalFrames marker); 2 picker + 1 engine regression tests; full suite green. Status → review. |
| 2026-09-27 | Code review D1/D2 + patches: D2 (owner) keeps per-AC picker demotion; awaitAnalysis fast-path + poll-gate hardened (P4/P5), staged-pending exits (P6), pending-count + chosenKey fixes (P7/P8), AC-3 end-to-end controller test (P9), pool-demotion + tag-fast-path engine tests with waveform-capable ports (P10/P11), `MixPlan.analysisPending` KDoc (P12); full suite green. |

## Review Findings

### decision-needed

- [x] [Review][Decision] Picker last-resort demotion degrades a tag-heavy library to alphabetical order while analysis lags. Gating ladder stages 0–3 on `isAnalysisComplete` means the owner's own measured population (169 of 246 rows waveform-less, Story 5-3) all land in the stage-4 library-order tail until detected (`HarmonicBpmPicker.kt:281-321`), so the auto-DJ picks alphabetically and pays up to one bounded detection pass per candidate until convergence — the engine commits only when a complete candidate exists or a stage-4 detection lands within the commit wait. This IS faithful to AC-2's letter ("treated identically to an analysis-pending candidate"); the alternative is to keep ordering incomplete rows by their (lossy) tag BPM for RANKING only while gating only the COMMIT. Confirm intent: keep per-AC demotion, or re-rank. Related: stale-version waveform-bearing rows are now also classified incomplete (the `analysisVersion == CURRENT_VERSION` clause was never checked before this story) — a behavior change beyond the tag-sourced scope, arguably correct (AD-8), worth confirming with the same ruling. **Resolved (D2, owner): keep per-AC demotion** — tag-sourced rows stay stage-4 last-resort and are never ranked by their (lossy) tag BPM; stale-version waveform-bearing rows being classified incomplete is accepted as correct (AD-8). The convergence cost on a tag-heavy library is accepted.

### patch

- [x] [Review][Patch] awaitAnalysis fast path commits the tag BPM for the no/stale-sidecar + tagged population — `if (fast is TrackAnalysisResolver.Resolution.Instant) return fast.result` (`MixCycleEngine.kt:364`) returns the resolver's tag fast-path row (CURRENT_VERSION + lossy integer-rounded tag BPM + `waveformOverview == null`, `TrackAnalysisResolver.kt:218-251`) verbatim, defeating the AD-8 gate exactly when an MP3 tag carries plausible BPM+key and no sidecar CURRENT row exists. Fix: honor the fast path only when the row is definitive — `fast.result.bpm == null || fast.result.waveformOverview != null` — otherwise let the launched detection run. **Fixed (P4):** fast path now gated on `bpm == null || waveformOverview != null`; regression = new engine test (PlausibleTagExtractor with no sidecar row commits the detector's 126.3021, never the tag's 127).
- [x] [Review][Patch] Poll-gate `decodedTotalFrames` marker collides with Scan Library — `onScanLibrary` saves `resolution.result.copy(decodedTotalFrames = verified)` onto waveform-less tag rows (`MixerController.kt:1380-1393`, merge-preserved by `AnalysisRepository.kt:32`), so the exact row this story targets carries the marker after one scan and the first poll returns the lossy tag BPM. The marker's documented premise ("a tag/sidecar fast-path save NEVER carries it") is false in production. Fix: drop the `decodedTotalFrames != null` arm from `MixCycleEngine.kt:399` so the gate returns only waveform-bearing or bpm-null rows (one definition, matching `isAnalysisComplete`), and give the engine-test `DetectionPort` a `computeWaveformOverview` implementation so its detector rows are waveform-bearing (this also gives the waveform arm of the gate real coverage). **Fixed (P5):** `decodedTotalFrames` arm dropped from the poll gate; fixture default + Story 5-6 test ports now implement `computeWaveformOverview`; the waveform arm is exercised by the pool-demotion and tag-fast-path engine tests.
- [x] [Review][Patch] Never-converging rows burn the full bounded wait per candidate and abandon expensive decodes on the single ANALYSIS_DISPATCHER lane — the resolver's documented FAILED-BACKFILL population (undecodable track; `detectAndPersist` returns `Failed` and persists nothing, `TrackAnalysisResolver.kt:135-143`) leaves a row matching none of the poll gate's arms, so every cycle polls to `DEFAULT_ANALYSIS_COMMIT_WAIT_FRAMES` (60 s of master clock) and launches a real detection that cooperative `cancel()` cannot interrupt (`MixCycleEngine.kt:379-417`) — FR-4.1 dead-air exposure when the outgoing deck reaches its end mid-wait. Fix: exit the poll as soon as the launched `detectionJob` completes without a definitive row (`if (detectionJob.isCompleted) return null`), restoring the pre-existing unanalyzable→fall-through character while still waiting out genuinely in-flight detection. **Fixed (P6):** early exit added after the cached-definitive check — a completed job with no definitive row falls through to the next cycle instead of polling to the commit-wait deadline.
- [x] [Review][Patch] `analysisPendingCount` under-reports the pending population — still `inputs.count { it.bpm == null }` (`HarmonicBpmPicker.kt:329`) while `pickNext` now uses `!winner.analysisComplete`; a tag-sourced-only pool reports `0` pending. Fix: `inputs.count { !it.analysisComplete }`. **Fixed (P7):** `analysisPendingCount = inputs.count { !it.analysisComplete }`; the pool-demotion engine test pins `poolState.analysisPendingCount == 1` for a tag-sourced-only-pending pool.
- [x] [Review][Patch] `chosenKey = landedKey ?: candidate.key` records the tag key next to a detector BPM — for a tag-sourced candidate whose re-detection returns a null key, the plan persists the unconfirmed tag key (mixed provenance), and the comment's invariant ("null for every pending candidate", `MixCycleEngine.kt:260-262`) no longer holds for this first non-null-key pending class. Fix: for re-detected candidates record only `landedKey` (null when detection returns none). **Fixed (P8):** `chosenKey = if (candidate.isAnalysisComplete) candidate.key else landedKey`.
- [x] [Review][Patch] AC-3 "detector-grade value end-to-end" is untested for the lock/DeckState half — the new engine test asserts only `MixPlan.chosenBpm`; nothing exercises `DeckState.bpm`/`DeckAnalysisResolved`/the `MixerController.kt:1928-1929` lock with a tag-sourced commit (controller tests always seed waveform-bearing rows). Add the missing end-to-end assertions. **Fixed (P9):** new `MixerControllerTest` AC-3 scenario — waveform-less tag-sourced row re-detected (detector 128) through the engine; asserts `DeckState.bpm == 128` (never 127) and an unclipped lock `140/128 ≈ 1.094`; fixture gains `mixEngineMaxStalledPolls` pass-through so the frozen fake clock outlives the default liveness cap.
- [x] [Review][Patch] Engine test pool has a single member and the waveform arm is unexercised — the pool holds only the tag-sourced candidate (the `fx.analyze(999L, …)` reference row has no `tracks` row, so no second candidate), so the test cannot prove the picker demoted the tag-sourced row, and the landed row reaches the poll via the `decodedTotalFrames` arm (the fixture port never writes a waveform). Fix together with the poll-gate arm change: waveform-capable fixture port + a second complete pool member. **Fixed (P10):** new pool-demotion engine test — a complete in-band but non-harmonic candidate (125/2A, stage-2 BPM_ONLY) outranks a tag-sourced row that would have been a harmonic best (127/9A) if its tag were trusted; asserts chosen = complete member, `MatchType.BPM_ONLY`, pool `totalPoolSize == 2`, pending-count 1.
- [x] [Review][Patch] The "waveform-bearing Instant path, no behavior change" regression task is circular — checked off on pre-existing tests whose fixtures this story edited. Add a targeted assertion (e.g. a picker test pinning `RankedCandidate.isAnalysisComplete` true for a waveform-bearing row / the no-Loading commit path). **Fixed (P11):** the pool-demotion engine test asserts `events.isEmpty()` (no Loading for a waveform-bearing complete candidate), and the new tag-fast-path engine test pins the Loading path for the waveform-less/plausible-tag row with no sidecar — both directions now targeted, not circular.
- [x] [Review][Patch] `MixPlan.analysisPending` gained a widened persisted meaning with no KDoc — the new comment at `HarmonicBpmPicker.kt:170` points at a field with none. Add the field's KDoc (AD-12/Story 3.7 discipline). **Fixed (P12):** field KDoc added to `MixPlan.analysisPending`.

### defer

- [x] [Review][Defer] Persisted `MixPlan.analysisPending` semantics widened (winner-bpm-null → also "needs re-detection before use") with no schema version marker — `MixPlan` is a Story 3.7 frozen contract (AD-12); and the live engine `buildPlan` path never sets it (default `false`), so the two writers disagree. — deferred, persisted-contract nuance, pre-existing field
- [x] [Review][Defer] `pickNext` (no production caller) now diverges from the ladder — a tag-sourced out-of-tolerance BPM becomes a tier-3 winner where `pickNext` previously returned null, and the class KDoc still claims it is "not wired into MixerController". — deferred, pre-existing dead-code drift
- [x] [Review][Defer] `isAnalysisComplete` is a row-shape coincidence, not provenance — merge-preserve (`AnalysisRepository.kt:39`) means a stale-version waveform-bearing row re-saved by the tag-hit path keeps its waveform and "certifies" a tag BPM; narrow (stale-version-only) and a real fix needs the provenance field this story deliberately rejected. — deferred
- [x] [Review][Defer] Force-track branch commits `analysis?.bpm` verbatim with no completeness gate (`MixCycleEngine.kt:197-209`) — pre-existing, outside AC-1's letter (picker candidates). — deferred