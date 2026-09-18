---
key: 5-3
title: "Waveform overview — compute + persist"
epic: 5
status: done
baseline_commit: NO_VCS
---

# Story 5.3: Waveform overview — compute + persist

As a user,
I want the app to build a compact waveform overview of each analyzed track and persist it to the sidecar,
So that the deck can later render the track's shape and beat grid (filed via `sprint-change-proposal-2026-09-18.md`, approved — prelude to the mix-point observability work).

## Acceptance Criteria

**Given** any track that goes through a real detection pass (`TrackAnalysisResolver.detectAndPersist` → `Analyzer.analyze`),
**When** the analysis lane produces its result,
**Then** a compact waveform overview is derived from the SAME decoded `FloatArray` the detection lane already holds (`Analyzer.analyze` → `DetectionPort`), never a separate full-stream decode pass (AC: computed once, no second decode — AD-9).

**Given** a detected `AnalysisResult`,
**When** it is persisted via `AnalysisRepository.saveAnalysis`,
**Then** the `waveform_overview` column — schema-only since Story 2.2 (`Analysis.sq`) — is populated for the first time, with no SQL migration required (the column already exists) (AC: persisted on every real detection pass).

**Given** an existing sidecar row that already carries a stored waveform,
**When** a tag/sidecar fast-path save (which carries no waveform) re-saves the row,
**Then** the previously stored overview is PRESERVED — never blanked — using the exact merge-preserve pattern proven by the `decoded_total_frames` column (2026-09-15 fix) (AC: never nulled by fast-path saves).

**Given** a track whose sidecar row has analysis but a NULL `waveform_overview`,
**When** `TrackAnalysisResolver.resolve` evaluates it,
**Then** it is treated as under-analysis at the existing AD-8 escalation gate, so both a deck load and the existing Scan Library button (`MixerController.onScanLibrary`, Story 5-2) naturally backfill the waveform for legacy rows — no new UI (AC: backfill without new UI).

**Given** the detector's waveform method,
**When** called with degenerate input (empty/undersized buffer),
**Then** it returns an empty overview — bounds-checked, never throws, never a crash (the detection lane's established fail-closed convention) (AC: fail-closed).

**Given** a stored waveform,
**When** `AnalysisRepository.loadAnalysis` reads the row,
**Then** the overview round-trips back out so the UI layer (Story 5-4) can render it (AC: round-trips).

## Tasks

- [x] Add `waveformOverview` trailing, defaulted field to `AnalysisResult` (construction-site compatibility proven by `rawBpm` Story 2.23 / `decodedTotalFrames` 2026-09-15) (AC: persisted on every real detection pass)
  - [x] Define the stored representation (e.g. a compact `List<Float>`/primitive array of fixed-bin per-bin peak/RMS amplitudes, normalized; see Dev Notes) — decided: `List<Float>?` on the result (structural equality with re-loaded rows; `FloatArray?` rejected — data-class equality is reference-based), DSP yields `FloatArray`, `Analyzer` converts via `.toList()`; storage BLOB codec = 4-byte-LE bin count + per-bin raw float bits
- [x] Add defaulted waveform method to `DetectionPort` (`computeWaveformOverview`-style; `null`/defaultable for the existing contract-style pattern) (AC: computed once, no second decode; fail-closed)
  - [x] Method returns deterministic output for identical input; empty/degenerate input → empty overview, never crash — `KotlinDetectionPort` delegates to the new pure `WaveformOverview` DSP (256 bins; empty/undersized → empty array, still non-null so the backfill gate converges)
- [x] Wire the waveform call into `Analyzer.analyze` and populate the new `AnalysisResult` field (AC: computed once) — same decoded `FloatArray`, never a second lane
- [x] `AnalysisRepository.saveAnalysis` — write the `waveform_overview` column on new saves; on re-saves merge-preserve the existing overview when the incoming result carries none (mirror the `decoded_total_frames` merge pattern exactly) (AC: persisted; never nulled by fast-path saves)
  - [x] `AnalysisRepository.loadAnalysis` — read the column back into `AnalysisResult.waveformOverview` (AC: round-trips) — fail-closed decode: malformed/truncated BLOB → null → gate self-heals via re-derivation
- [x] `TrackAnalysisResolver` — treat a sidecar row that is analyzed-but-waveform-less as `NeedsDetection` so both deck-load and the Scanner escalate to backfill (AC: backfill without new UI) — gate at the TOP of the CURRENT_VERSION branch, before range-correction/grid-backfill
  - [x] Verify the gate does NOT re-trigger for genuinely-unanalyzable tracks (version-already-set rows keep today's semantics; the escalation must feed off waveform-missing, not re-run forever on detection failure) — convergence proven by test: any decoded buffer (even degenerate) yields a non-null overview, so the one-time backfill always writes one and later loads go Instant; bpm-null-but-waveform-bearing rows stay Instant
- [x] Implement the DSP in `platformAudio`: new `WaveformOverview.kt` (or equivalent) in `detect/` + a real override in `KotlinDetectionPort` (AC: computed once; fail-closed)
  - [x] Bin boundaries defined explicitly (fixed bin count; how `targetFrames` maps to bins; degenerate handling) — 256 bins, `[b*N/256, (b+1)*N/256)`, per-bin peak |sample| normalized to the loudest bin, non-finite samples ignored
- [x] Tests (AC: all):
  - [x] Detector/bin-map pure-function tests: bin boundaries, empty/degenerate input returns empty, deterministic for identical input — `platformAudio/src/commonTest/.../detect/WaveformOverviewTest.kt` (+ delegation + fail-closed pins in `KotlinDetectionPortTest`)
  - [x] `AnalysisRepository` merge-preserve round-trip test: fresh waveform write persists; fast-path null-waveform re-save preserves — `sharedCore/src/jvmTest/.../metadata/AnalysisRepositoryTest.kt` (+ list round-trip, empty-vs-null, fresh-detection overwrite, corrupt-BLOB fail-closed)
  - [x] `TrackAnalysisResolver` escalation-to-detect for waveform-less rows — `sharedCore/src/jvmTest/.../analysis/TrackAnalysisResolverTest.kt` (+ convergence, tag-fast-path-once, corrupt-BLOB self-heal; `AnalyzerTest` forwarding tests)
  - [x] Full `:sharedCore:jvmTest`, `:platformAudio:desktopTest` + `:platformAudio:commonTest`, `:composeApp:desktopTest` green — BUILD SUCCESSFUL (exit 0), all three tasks executed

## Dev Notes

- **Purpose / context:** filed via `sprint-change-proposal-2026-09-18.md` (status approved). The `waveform_overview BLOB` column (`sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Analysis.sq`) has been schema-only since Story 2.2 (AD-9 lists waveform overview as sidecar data). This story fulfills AD-9's waveform-overview item end to end so Story 5-4 can render it. It deliberately does NOT change mix-point behavior — that decision awaits the visualization.
- **Merge-preserve precedent (required pattern):** `AnalysisRepository.saveAnalysis` already merges `decoded_total_frames` so a fast-path save never blanks a verified length (2026-09-15 fix). The Story 1.4 SQL also implements a COALESCE merge in the same schema. Reuse this exact pattern for `waveform_overview` — a tag/sidecar fast-path save that carries no waveform must PRESERVE the stored one.
- **Defaulted-field precedent (required pattern):** `AnalysisResult` already gained `rawBpm` (Story 2.23) and `decodedTotalFrames` (2026-09-15) as trailing, defaulted fields so pre-existing construction sites need zero edits. `waveformOverview` follows the same additive, trailing, defaulted shape.
- **`DetectionPort` defaulted-method precedent:** the interface already carries defaulted methods (e.g. `detectBpmWithGridPhase`), letting `KotlinDetectionPort` add a real override without breaking existing implementors.
- **No `CURRENT_VERSION` bump:** additive display data, no detection-semantics change. `AnalysisResult.CURRENT_VERSION` stays; legacy rows backfill lazily at the AD-8 escalation gate instead of a global re-analysis version bump.
- **No second decode:** the waveform must be derived from the mono `FloatArray` already handed to `Analyzer.analyze` (see `TrackAnalysisResolver.sampleForAnalysis`, 60s window). Do NOT open another decode pass.
- **Store boundaries:** only the analysis lane writes the sidecar (AD-9 — control thread owns the sidecar); this story stays entirely inside `sharedCore` + `platformAudio`, no `composeApp` change (Story 5-4 renders).

### References

- Filed under: `_bmad-output/planning-artifacts/sprint-change-proposal-2026-09-18.md` (approved) §4.1 — complete ACs, files, test strategy.
- Schema: `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Analysis.sq` — `waveform_overview BLOB` column + COALESCE merge pattern.
- Merge precedent: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/AnalysisRepository.kt` (`decoded_total_frames` merge-preserve).
- Defaulted-field precedent: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/AnalysisResult.kt` — `rawBpm`, `decodedTotalFrames`.
- Detection lane: `platformAudio/src/commonMain/kotlin/com/ocbpautomixer/audio/detect/KotlinDetectionPort.kt`, `KeyDetector.kt`, `BpmDetector.kt`, `Fft.kt` (same package for the new DSP).
- Analysis pipeline: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/Analyzer.kt`, `DetectionPort.kt`; `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt` (the AD-8 escalation gate).
- AD-8 (deferred/lazy analysis + commit requires analysis), AD-9 (analysis-versioned sidecar, waveform overview), AD-10 (MVP analysis scope) — in epics.md / architecture.

## Dev Agent Record

### Agent Model Used

opencode (big-pickle), opencode/big-pickle

### Debug Log References

- Baseline full suite run pre-change: green (`:sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest`, offline, JDK 21 @ ocbp-tools) — confirmed before any edit.
- Full suite post-implementation: BUILD SUCCESSFUL, exit 0 (`GRADLE_EXIT_CODE=0`), all three test tasks executed — 2026-09-18.

### Completion Notes List

- **Stored representation (decided):** `AnalysisResult.waveformOverview: List<Float>? = null` (trailing, defaulted — the `rawBpm`/`decodedTotalFrames` precedent). `FloatArray?` was considered and REJECTED: data-class equality compares arrays by reference, which would break the `assertEquals(result, loaded)` round-trip pattern. The DSP seam (`DetectionPort.computeWaveformOverview`) returns `FloatArray`; `Analyzer.analyze` converts via `?.toList()`. Empty-but-non-null is deliberately distinct from null: null = "no overview" (fast paths / non-waveform ports); empty = "detector ran on degenerate input" — and both are what let the backfill gate converge (an empty overview is still non-null, so a decoded-but-unanalyzable track escalates once and then stays Instant).
- **Storage codec:** pure-Kotlin private functions in `AnalysisRepository.kt` — 4-byte-LE bin count followed by per-bin raw float bits (`Float.toRawBits`/`fromBits`). Decode is bounds-checked and fail-closed: null/truncated/malformed BLOB → null (treated as waveform-missing, so the resolver's gate re-derives it — self-healing, never a crash).
- **Merge-preserve:** `saveAnalysis` now reads the existing row once (`existing`), merges `decoded_total_frames` and `waveform_overview` with the identical pattern (incoming non-null wins; incoming null keeps the stored value). The `Analysis.sq` `insertOrReplace` subselect (which preserved the column and is now obsolete) was replaced by the `:waveform_overview` parameter; `selectByTrackId` gained the column; the schema-only column comment updated.
- **Resolver gate (AC-4):** placed at the TOP of the CURRENT_VERSION sidecar-hit branch, before range-correction/grid-backfill: `cached.waveformOverview == null` → `Resolution.NeedsDetection`. Convergence argument (also pinned by tests): the waveform DSP is a pure function of any non-empty decoded buffer, so the one-time backfill always persists a non-null overview; a bpm-null-but-waveform-bearing row stays Instant (keeps the "verified unanalyzable" semantics); a corrupt BLOB decodes to null and self-heals the same way.
- **Intended tradeoff (per approved proposal):** a tag fast-path row (saved waveform-less) escalates EXACTLY ONCE on its next load — Story 2.4's "repeat tag load is instant" (NFR-3) is intentionally softened for that single backfill pass; after it, the row is waveform-bearing and instant forever.
- **Blast-radius fixtures updated:** all CURRENT_VERSION sidecar-hit fixtures in `TrackAnalysisResolverTest`, `MixerControllerTest` (`saveAnalysisRow` default, sentinel-grid, scan `resolvedId`/`preVerifiedId`), and `MixCycleEngineTest.analyze` + the direct commit-candidate seed now carry a waveform so the resolver's cache lane (and `MixCycleEngine.awaitAnalysis`'s resolve fast path) return Instant instead of re-detecting. `FakeDetectionPort` fakes in both test files override `computeWaveformOverview` with a deterministic array. New `AnalysisResult` construction sites use named args — pre-existing positional sites untouched.
- **No composeApp change** (Story 5-4 renders the overview); no `CURRENT_VERSION` bump; no SQL migration (column existed since Story 2.2).

### File List

**Production:**
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/AnalysisResult.kt` — trailing defaulted `waveformOverview: List<Float>?`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/DetectionPort.kt` — defaulted `computeWaveformOverview` (`FloatArray? = null`)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/Analyzer.kt` — wires the waveform call into `analyze()` on the SAME decoded buffer
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/AnalysisRepository.kt` — encode/decode codec + merge-preserve save + load decode
- `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Analysis.sq` — `insertOrReplace` now bound by `:waveform_overview`; `selectByTrackId` returns the column; column comment updated
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt` — waveform-less CURRENT_VERSION row ⇒ `NeedsDetection` at the top of the cache branch
- `platformAudio/src/commonMain/kotlin/com/ocbpautomixer/audio/detect/WaveformOverview.kt` — new pure DSP (256 bins, per-bin peak |sample|, normalized)
- `platformAudio/src/commonMain/kotlin/com/ocbpautomixer/audio/detect/KotlinDetectionPort.kt` — real override delegating to `WaveformOverview`

**Tests:**
- `platformAudio/src/commonTest/kotlin/com/ocbpautomixer/audio/detect/WaveformOverviewTest.kt` — new: bin boundaries, degenerate → empty, determinism, non-finite skipping
- `platformAudio/src/commonTest/kotlin/com/ocbpautomixer/audio/detect/KotlinDetectionPortTest.kt` — delegation + fail-closed pins
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/AnalyzerTest.kt` — single-lane forwarding + default-null contract
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolverTest.kt` — escalation, convergence, tag-fast-path-once, corrupt-BLOB self-heal + fixture waveforms
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/metadata/AnalysisRepositoryTest.kt` — list round-trip, empty-vs-null, merge-preserve, fresh overwrite, corrupt-BLOB fail-closed
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` — scan backfill test + fixture waveforms
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixCycleEngineTest.kt` — seeded rows waveform-bearing (awaitAnalysis resolve fast path)

## Change Log

| Date | Change |
|------|--------|
| 2026-09-18 | Story created from approved `sprint-change-proposal-2026-09-18.md` §4.1 |
| 2026-09-18 | Implemented per proposal §4.1. `AnalysisResult.waveformOverview` (List<Float>?) + `DetectionPort.computeWaveformOverview` default + Analyzer wiring; pure `WaveformOverview` DSP (256 bins) in platformAudio with `KotlinDetectionPort` override; `Analysis.sq` column now written/read; `AnalysisRepository` codec + merge-preserve (`decoded_total_frames` pattern); `TrackAnalysisResolver` gate escalates waveform-less CURRENT_VERSION rows to NeedsDetection (top of cache branch). Full suite green (`:sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest`, exit 0). Status → review. |
| 2026-09-18 | bmad-code-review (3 layers: Blind Hunter, Edge Case Hunter, Acceptance Auditor): all 6 ACs verified satisfied. 1 decision resolved by project owner (failed-backfill retry semantics kept — comment to be corrected, no behavior change). 3 patches left as action items (decodeWaveformOverview Int-overflow alias, WaveformOverview bin-math overflow, gate-comment truthfulness). 2 deferred (deferred-work.md: DetectionPort null-default trap, SQL-merge TOCTOU). 6 dismissed. Status review → in-progress. |
| 2026-09-18 | All 3 review patches applied. (1) `WaveformOverview.compute` bin slicing moved to Long — red-phase proven (`ArrayIndexOutOfBoundsException` pre-fix) + regression test in `WaveformOverviewTest`. (2) `decodeWaveformOverview` expected-length check moved to Long (`bytes.size.toLong() != 4L + count * 4L`) — red-phase proven (`OutOfMemoryError` pre-fix on a hostile `count=0x40000000` 4-byte blob) + regression test in `AnalysisRepositoryTest`. (3) `TrackAnalysisResolver` gate comment rewritten to scope convergence to the decodable population and name the failed-backfill retry semantics + AD-22 re-grant healing (behavior unchanged). Full `:sharedCore:jvmTest` + `:platformAudio:desktopTest` + `:composeApp:desktopTest` BUILD SUCCESSFUL. Status → done. |

## Review Findings

- [x] [Review][Patch] Correct the gate's convergence comment — the "cannot re-trigger forever / instant forever after it" claim (TrackAnalysisResolver.kt:127-137) is only true when the backfill decoder SUCCEEDS. An undecodable row (revoked URI, corrupt file, mid-stream decode throw) returns `Resolution.Failed` from `detectAndPersist` and persists nothing, so the row stays `CURRENT_VERSION` + `waveform_overview == null` and re-escalates to a full detection attempt on every subsequent load/scan — by design (decision 2026-09-18): retry semantics kept, consistent with never-analyzed-undecodable rows, self-limiting via `canDecode` fail-fast, and preserving AD-22 re-grant → re-derive healing. Comment must state the failed-backfill population explicitly instead of claiming unconditional convergence. [sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt:126-140, 252-308] — APPLIED 2026-09-18: comment rewritten to scope convergence to the decodes-successfully population and name the failed-backfill retry semantics + AD-22 re-grant healing explicitly. Behavior unchanged.
- [x] [Review][Patch] `decodeWaveformOverview` length check bypassable via Int overflow — `bytes.size != 4 + count * 4` computes `count * 4` in Int; a corrupt/hostile count ≥ 2^30 wraps the product back to a small non-negative value that can equal a real blob size (e.g. a 4-byte blob `00 00 00 40` = count 1,073,741,824 passes `4 + 0 == 4`), then `List(count)` OOMs or `readIntLE(bytes, 4 + index * 4)` throws IndexOutOfBounds instead of returning null — a crash on load, contradicting the "hostile blobs resolve to null too" comment and the fail-closed never-crash contract. Fix: compute the expected length in Long (`bytes.size != 4L + count * 4L`), or divide: `count < 0 || (bytes.size - 4) % 4 != 0 || count != (bytes.size - 4) / 4`. [sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/AnalysisRepository.kt:83-88] — APPLIED 2026-09-18: check is now `count < 0 || bytes.size.toLong() != 4L + count * 4L`; KDoc corrected. Regression test added (`AnalysisRepositoryTest` hostile-count blob) — red-phase proven: pre-fix `OutOfMemoryError`, post-fix null.
- [x] [Review][Patch] `WaveformOverview.compute` bin mapping `bin * samples.size / BIN_COUNT` overflows Int for buffers ≥ ~8,388,608 samples → negative `start`/`end` → ArrayIndexOutOfBoundsException in a DSP whose contract is "bounds-checked, never throws". Unreachable from the production lane today (`sampleForAnalysis` caps the window at 60s = 2,880,000 samples) but the function is public/pure and Story 5-4 will consume stored overviews only. Fix: slice math in Long (`bin.toLong() * samples.size / BIN_COUNT`), or guard `samples.size > Int.MAX / BIN_COUNT → return empty`. [platformAudio/src/commonMain/kotlin/com/ocbpautomixer/audio/detect/WaveformOverview.kt:20-21] — APPLIED 2026-09-18: slice math now Long (`(bin.toLong() * samples.size / BIN_COUNT).toInt()`). Regression test added (`WaveformOverviewTest` oversized buffer) — red-phase proven: pre-fix `ArrayIndexOutOfBoundsException`, post-fix 256 finite normalized bins.
- [x] [Review][Defer] Default-null `DetectionPort.computeWaveformOverview` + gate escalation = a future port that omits the override keeps every analyzed row in a permanent re-detection loop (no convergence). Not instanced today — both targets instantiate `KotlinDetectionPort`, which always returns non-null; the null return is also codified as valid by `AnalyzerTest`. [sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/DetectionPort.kt:55, TrackAnalysisResolver.kt:126-140] — deferred, contract-level, not reachable with the shipped port
- [x] [Review][Defer] Replacing the atomic SQL-side waveform merge (the `(SELECT waveform_overview ...)` subselect) with a Kotlin read-then-`insertOrReplace` widens a TOCTOU: two concurrent saves of the same track can drop a just-persisted overview. Matches the already-accepted `decoded_total_frames` two-step precedent (same shape since 2026-09-15); rare in the single-user lane and self-limiting (the dropped overview re-escalates and is re-derived once). [sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Analysis.sq, AnalysisRepository.kt:23-40] — deferred, pre-existing pattern