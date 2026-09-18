---
title: "Sprint Change Proposal — Track visualization: waveform + beat grid + mix start/end markers"
date: 2026-09-18
status: approved
trigger: "User-reported (2026-09-18): the auto-mix transition doesn't appear to begin at the intended beat-grid mix point. Before changing any behavior the project owner asked for a per-track visualization on load — waveform + beat grid, with vertical lines showing where each auto-mix starts and where it ends on that track — so the actual mix-point selection can be SEEN, not assumed."
---

# Sprint Change Proposal — 2026-09-18 (track visualization: waveform + beat grid + mix markers)

## 1. Issue Summary

After the full feature set shipped (Stories 1-1 through 5-2), manual listening raised a
question about the auto-mix engine's transition point: the incoming track does not always
sound like it starts on the beat on the first bar of its own beat grid when the outgoing
track is at least the mix window (16/32/64 bars) from its end. The owner's reported
suspicion is that the app "just counts N bars before the end" rather than aligning to the
beat grid on the beat. **Before** changing any mix-point behavior, the owner asked for a
visualization of each loaded track — waveform + beat grid, with vertical lines marking
where the mix starts and ends on that track — so the selection can be confirmed against
reality.

### Investigation findings (already verified against the live working tree)

1. **Mix-point selection IS grid-anchored in current code** — `TransitionPlanner.planTransition`
   (`sharedCore/.../core/schedule/TransitionPlanner.kt`) picks the LATEST bar boundary of the
   playing deck's grid (≥1 bar ahead) whose full mix window completes before the track's end,
   walking `BarPhaseMath.nextBarBoundaries`. It is not naive `duration − N bars` arithmetic.
2. **But it anchors against file length, not musical structure** — the window end is sized
   against the decoder-reported/verified decoded length, never a phrase boundary (phrase
   detection deferred, AD-10). No phase anchor exists on the incoming side's grid for the
   fast-path resolution (Story 3.10 AC-3 explicitly left tag fast-path / null-grid paths with
   sample-0-anchored grids, `startFrame = 0`), so the incoming deck's phase-roll lands on a
   sample-head metronome whenever the track was resolved from its MP3 tag BPM rather than a
   real detection pass.
3. **No visualization exists at all** — no waveform is computed anywhere; the
   `waveform_overview BLOB` column (Analysis.sq:10) has been schema-only since Story 2.2
   (AD-9 lists it as sidecar data); the only mix-point surface is the 4px progress line's
   green mix-zone band from `TransitionPlanner.previewMixStartFrame` (Story 5-1's feature
   addition).

The owner's instinct is therefore: **you cannot tell which case you are in without seeing
the waveform and grid.** This proposal files the visualization as two stories under Epic 5.
It deliberately does NOT change mix-point behavior yet — the visualization comes first so
the owner can SEE the actual numbers before deciding whether a fix story is needed.

## 2. Impact Analysis

### Epic impact

| Epic | Impact | New stories |
|------|--------|-------------|
| Epic 5 (ad-hoc follow-up epic, per sprint-status.yaml:331) | 2 new stories — waveform overview computation + persistence; waveform/beat-grid/mix-marker deck UI | 5-3, 5-4 |

No new epics, no removals, no resequencing. Epic 5 remains the ad-hoc home for follow-up
stories outside the original epics.md breakdown (5-1 seek, 5-2 scan button).

### Artifact conflicts

- **PRD** — none. FR-2.2's progress-line component is unchanged; FR-3.4's mix-point
  behavior is NOT modified by these stories; they exist to make FR-3.4's choice observable.
- **Architecture spine** — AD-9 ("derived data (phrase boundaries, **waveform overview**,
  analysis version) to a local analysis-versioned sidecar") is finally **fulfilled** by Story
  5-3, after sitting as a schema-only placeholder since Story 2.2. AD-2/AD-3 hold: the
  visualization is read-side only; the waveform stays OUT of `MixerState`, so the AD-5/Story
  3.7 persisted session contract is untouched. AD-8's lazy-analysis rule is extended at the
  same escalation gate (missing waveform ⇒ under-analysis), reusing the already-built loading
  state (Story 2.4).
- **UX DESIGN.md** — additive component only (`waveform-overview` strip behind/above the
  progress line), using existing tokens exclusively: `control-track` scrim, `accent-brand`
  fill, `accent-active` for mix markers (the SAME green the automation glow and the existing
  mix-zone band already use), `display` numerals for the readout, `spacing.2` between
  controls. No new chrome, no drop shadows (UX-DR5). Optional DESIGN.md token addition;
  not required for implementation.
- **Session schema (Story 3.7 / AD-5)** — the frozen serialization contract is unchanged.
  `AnalysisResult` gains one trailing defaulted display-data field (same additive pattern as
  `rawBpm` Story 2.23 and `decodedTotalFrames` 2026-09-15); no existing construction site
  changes.

### Technical impact

- **sharedCore** — `AnalysisResult` gains a trailing, defaulted waveform field; the SQLDelight
  schema needs NO migration (column exists since Story 2.2); `AnalysisRepository.saveAnalysis`
  adopts the exact merge-preserve pattern proven by `decoded_total_frames` (2026-09-15 fix);
  `DetectionPort` gains a defaulted waveform method; `Analyzer.analyze()` wires it;
  `TrackAnalysisResolver` treats a resolved-but-waveform-less track as under-analysis at the
  existing AD-8 escalation gate (backfill via deck-load AND the existing Scan Library button —
  no new UI).
- **platformAudio** — `detect/` lane gains a pure-Kotlin waveform-overview DSP (downsampled
  per-bin peak/RMS on the same decoded `FloatArray` the lane already holds; no second decode).
- **composeApp** — `DeckColumn` renders the waveform strip + per-beat tick lines (mapped from
  `state.beatGrid` `startFrame`/`intervalFrames` to fractions of `totalFrames`) + vertical mix
  start/end lines. Mix START uses the existing pure `TransitionPlanner.previewMixStartFrame`
  (identical to what `armCommittedTransition` commits); mix END is the track end (where the
  outgoing envelope completes). Waveform pixels are supplied per `nowPlayingTrackId` from the
  sidecar, memoized — kept out of MixerState on purpose (see AD-5 above).
- **Parity (NFR-1)** — all rendering lands in shared `composeApp` commonMain + shared
  `sharedCore`; no platform branch.

## 3. Recommended Approach

**Selected: Option 1 — Direct Adjustment.** Two new stories under Epic 5, filed in sprint
status as `ready-for-dev` after this proposal is approved. No rollback, no MVP reduction.

**Rationale:** The trigger is a new stakeholder request (visualization to make an existing
behavior observable), not a failed approach. The groundwork is unusually well-prepared: the
DB column, the merge-upsert pattern, the pure `previewMixStartFrame` function, and the AD-8
escalation gate already exist. Effort is therefore low to moderate and the risk is low.

**Explicitly out of scope (owner decision, not filed here):** changing mix-point selection
itself (phase-anchored fast-path grids, phrase-aware mix-end). The whole point of these
stories is to gather the visual evidence for that decision.

**Effort estimate:** Low-Medium overall (Story 5-3: Medium — DSP + persistence + backfill
gate; Story 5-4: Medium — new deck rendering on both fold states).

**Risk estimate:** Low. Additive data + additive rendering; the only sharedCore touch is the
same trailing-defaulted-field pattern reviewers already approved twice.

## 4. Detailed Change Proposals

### 4.1 Story 5-3: Waveform overview — compute + persist (backlog)

As a user, I want the app to build a compact waveform overview of each analyzed track and
persist it to the sidecar, so that the deck can later render the track's shape and beat grid.

**Scope:** populate the schema-only `waveform_overview` column for the first time (AD-9),
end to end: `DetectionPort` → `Analyzer` → `AnalysisResult` → `AnalysisRepository` merge +
load, plus a backfill gate at the existing AD-8 escalation point.

**ACs:**
- **Computed once, no second decode:** the waveform overview is derived from the SAME decoded
  `FloatArray` the detection lane already holds (`Analyzer.analyze` → `DetectionPort`),
  never a separate full-stream decode pass. The `DetectionPort` gains a defaulted
  `computeWaveformOverview`-style method returning a compact fixed-bin amplitude overview
  (deterministic for identical input; bounds-checked; empty/degenerate input yields an empty
  overview, never a crash — the existing detection lane's fail-closed convention).
- **Persisted on every real detection pass:** `AnalysisResult` gains a trailing, defaulted
  `waveformOverview` field (construction-site compatibility as proven by `rawBpm`/`decodedTotalFrames`)
  and `AnalysisRepository.saveAnalysis` writes it — the existing `waveform_overview` column,
  which has been schema-only since Story 2.2, is populated for the first time. No schema
  migration is required (column exists in v1 + migration 2.sqm).
- **Never nulled by fast-path saves:** a tag/sidecar fast-path save that carries no waveform
  must PRESERVE the previously stored overview (exactly the `decoded_total_frames` merge
  pattern added 2026-09-15 and the Story 1.4 COALESCE pattern the SQL already implements) —
  a re-save never blanks an existing waveform.
- **Round-trips:** `loadAnalysis` returns the stored overview so the UI layer (Story 5-4) can
  read it.
- **Backfill without new UI:** `TrackAnalysisResolver` treats a track whose sidecar row has
  analysis but a NULL waveform overview as under-analysis at the existing AD-8 escalation
  gate — so both a deck load and the existing Scan Library button (Story 5-2's
  `onScanLibrary`) naturally produce a waveform for legacy rows, reusing the established
  loading state. `AnalysisResult.CURRENT_VERSION` is NOT bumped (additive display data, no
  detection-semantics change); legacy rows backfill lazily at the gate instead.
- **Test coverage:** detector/bin-map pure-function tests (bin boundaries, degenerate input);
  `AnalysisRepository` merge-preserve round-trip test (fresh waveform write, fast-path
  null-waveform re-save preserves); `TrackAnalysisResolver` escalation-to-detect for
  waveform-less rows; full `:sharedCore:jvmTest` + `:platformAudio:desktopTest` +
  `:composeApp:desktopTest` green.

**Files:**
- `sharedCore/.../core/analysis/AnalysisResult.kt` — trailing defaulted `waveformOverview`.
- `sharedCore/.../core/analysis/DetectionPort.kt` — defaulted waveform method.
- `sharedCore/.../core/analysis/Analyzer.kt` — wire the method into `analyze()`.
- `sharedCore/.../core/analysis/BeatGrid.kt` — unchanged (grid data already in the sidecar).
- `sharedCore/.../core/metadata/AnalysisRepository.kt` — write/merge + read the column.
- `sharedCore/.../core/metadata/TrackAnalysisResolver.kt` — waveform-less ⇒ under-analysis.
- `platformAudio/.../detect/KotlinDetectionPort.kt` (+ a new `WaveformOverview.kt`/bin-map
  DSP in the same package) — the pure-Kotlin implementation.
- Tests in `sharedCore/jvmTest`, `platformAudio/commonTest`/`desktopTest`.

### 4.2 Story 5-4: Waveform + beat grid + mix start/end markers (backlog)

As a user, I want to see the loaded track's waveform and beat grid, with vertical lines
showing where the auto-mix starts and where it ends on that track, so I can see how the
engine picks the mix location (FR-3.4 observability).

**Scope:** render the persisted waveform + the existing beat grid + explicit vertical mix
markers in the deck column on both fold states. Uses only data already in `DeckState`
(`state.beatGrid`, `totalFrames`, `tempo`) + the waveform from Story 5-3 + the existing pure
`TransitionPlanner.previewMixStartFrame`.

**ACs:**
- **Waveform strip:** each deck column renders the track's waveform overview (Story 5-3
  data) as a vertical strip above/behind the existing `ProgressLine`, filled left→right to
  the track end (FR-2.2 semantics preserved). Unfolded deck column and the folded single
  deck both render it (UX-DR6/UX-DR20; folded stays glanceable, no extra interaction).
  Tokens only: `control-track` scrim background, `accent-brand` fill — no hardcoded colors,
  no shadows (UX-DR1/-DR5).
- **Beat-grid ticks:** vertical tick lines render at every beat position derived from
  `state.beatGrid` (`startFrame` + `intervalFrames`, mapped to fractions of `totalFrames`),
  across the waveform strip. No ticks when `state.beatGrid == null` (analysis pending/failed)
  — never a wrong grid or a guess. Tick spacing/type use `spacing.1` (4px) insets; tick color
  `ink-secondary`/`ink-disabled` (secondary vs scrim contrast, AX-AA for ink-secondary on
  surface-base per UX-DR23).
- **Mix start line:** a vertical line at the engine's predicted transition start, computed by
  the existing pure `TransitionPlanner.previewMixStartFrame(grid, tempo, totalFrames,
  mixWindowBars)` — the IDENTICAL deterministic search `MixerController.armCommittedTransition`
  performs — and the live `mixWindowBars` selection, exactly as the existing green mix-zone
  band already does (Story 5-1). Re-computed `remember`-keyed on the same inputs; never
  keyed on `state.positionFrames`.
- **Mix end line:** a vertical line at the point where the outgoing mix envelope completes —
  the track's end (`totalFrames`), since the mix zone spans mix-start → track end. The green
  `accent-active` mix-zone band (already rendered) additionally gains its boundary lines so
  the zone is explicitly delimited, not just shaded.
- **Fail-closed:** no waveform/markers render before analysis lands; the AD-8 loading state
  (Story 2.4) is unchanged and shared.
- **Semantics/accessibility:** TalkBack content description on the waveform strip includes
  beat-grid presence and mix-marker state (consistent with the existing progress-line
  contentDescription pattern, UX-DR23). No new hardcoded strings in the car projection path.
- **Session-safe:** waveform pixels are fetched per `nowPlayingTrackId` from the sidecar and
  memoized at the composition boundary — MixerState, the persisted session schema (Story
  3.7), and AD-5 are untouched.
- **Test coverage:** pure fraction-map helpers for grid ticks + mix markers (no Compose
  harness) covering degenerate cases (null grid, unknown duration, non-identity tempo);
  `DeckColumn`/`ProgressLine` call-site parity on both fold states; full
  `:composeApp:desktopTest` + `:sharedCore:jvmTest` green; Android compile-verified.

**Files:**
- `composeApp/.../DeckColumn.kt` — waveform + tick + marker rendering (extends `ProgressLine`).
- `composeApp/.../MixerScreen.kt` / `composeApp/.../App.kt` — thread waveform data +
  `mixWindowBars` to all deck call sites (both fold states).
- `sharedCore/.../core/schedule/TransitionPlanner.kt` — unchanged (reused as-is).
- New pure-helper tests in `composeApp/src/desktopTest` (+ existing `FaderTapToSetTest` call
  sites updated for any new required parameter, same as Story 5-1's precedent).

## 5. Implementation Handoff

**Scope classification: Moderate** — 2 new Epic 5 stories in a strict dependency order.

**Recommended implementation order:**
1. **5-3** (Waveform overview compute + persist) — data lane first; nothing renders without it.
2. **5-4** (Waveform + beat grid + mix markers UI) — depends on 5-3's sidecar read.

**Handoff recipients:**
- **5-3, 5-4:** Developer agent via `bmad-create-story` → `bmad-dev-story`.

**Success criteria:**
- Story 5-3: `waveform_overview` populated by real detection; fast-path re-save never blanks
  it; legacy rows backfill at the existing AD-8 gate; all suites green.
- Story 5-4: waveform + beat-grid ticks + explicit mix start/end vertical lines render on
  both fold states on both targets; markers agree with the engine's committed boundary by
  construction (shared `previewMixStartFrame`); all suites green.
- Post-5-4 (owner): visually confirm the mix-point behavior on real tracks; decide whether a
  follow-up mix-point-fix story (phase-anchored fast-path grids, phrase-aware mix end) is
  warranted — explicitly NOT filed here.

---

## Appendix: Request-to-story traceability

| # | Request | Story |
|---|---------|-------|
| 1 | Compute + persist a waveform overview per analyzed track (existing schema-only BLOB, AD-9) | 5-3 |
| 2 | Render waveform + beat-grid tick lines + vertical mix start/end lines per deck on both fold states | 5-4 |
| 3 | (Not filed — owner decision deferred until visualization exists) phase-anchored fast-path grids / phrase-aware mix window | follow-up |