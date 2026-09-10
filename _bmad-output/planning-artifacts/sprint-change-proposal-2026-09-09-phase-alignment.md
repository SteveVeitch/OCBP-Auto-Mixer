---
title: "Sprint Change Proposal — Beat-grid phase measurement (F1), phase-preserving BPM correction (F2), incoming-deck phase-roll (F3), fractional-lag tempo (F4)"
date: 2026-09-09
status: approved
trigger: "User-reported auto-mix beat misalignment ('in time but not aligned' — BPM-matched tracks still clash audibly). Full source-traced investigation recorded in _bmad-output/routines/logs/run-phase-alignment-2026-09-09.md confirmed three root causes and the F1–F4 fix scope; the project owner approved the full F1+F2+F3+F4 scope in-session."
---

# Sprint Change Proposal — 2026-09-09 (Phase Alignment)

## 1. Issue Summary

During a hands-free auto-mix, consecutive tracks are BPM-matched (the auto-lock and the
SoundTouch bridge working as shipped) yet still crash into each other — the grid says both
tracks share a tempo, but their *downbeats and bar starts* do not line up, so transition
boundaries land mid-phrase and the two beat trains slip against each other across the mix
window. Source-traced end-to-end (`BeatGrid` → `BarPhaseMath` → `TransitionPlanner` →
`MixCycleEngine` → `MixerController.armCommittedTransition/startHeldDeck` → `Analyzer` →
`KotlinDetectionPort` → `BpmDetector` → `TrackAnalysisResolver`), three root causes, each
verified against the current source:

1. **C1 (dominant) — the beat grid carries no musical phase.** `BeatGrid.fromBpm`
   (`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/BeatGrid.kt:35`) defaults
   `startFrame = 0L`, and every grid producer takes that default: the detection lane
   (`KotlinDetectionPort.computeBeatGrid` — `platformAudio/.../detect/KotlinDetectionPort.kt:25-26`),
   the `Analyzer` (`Analyzer.kt:22`), the tag-read fast path
   (`sharedCore/.../analysis/TrackAnalysisResolver.kt:165`), and the range-correction regens
   (`TrackAnalysisResolver.kt:104` and `:213`). `BarPhaseMath` derives *every* bar boundary from
   that anchor (`BarPhaseMath.kt:48-68`'s `nextBarBoundaries`), so "start on a bar" today means
   "start on the sample-0 metronome", not a musical bar. The transition then starts the incoming
   deck at its own frame 0 (`MixerController.kt:1273-1331`, `TransitionPlanner.kt:136-141`), so
   each track's real phase offset from sample 0 — quiet intros, pick-up beats, production lead-ins —
   is baked into the mix as a clash.
2. **C2 — tempo quantization drift.** `BpmDetector` locks a whole integer 10 ms analysis-frame lag
   (`BpmDetector.kt:74-96`); the grid interval is `round(60/bpm·sr)` of that quantized BPM → up to
   ±1.4% period error → roughly 300 ms of beat-train slip accumulated over a 16-bar window at
   174 BPM even from a *perfect* phase-locked start (Story 3.4's default window).
3. **C3 — no phase-roll cue.** There is no render-graph seek (`MixerController.kt:462`), so the
   incoming deck's head cannot be cued to land its grid bar-start on the outgoing deck's boundary —
   the incoming deck always comes up from its own file head, out of phase with the boundary it was
   scheduled against.

All three stay inside MVP AD-10 scope (BPM + key + beat grid + bar-phase only); phrase/downbeat
detection remains deferred.

## 2. Impact Analysis

### Epic impact

- **Epic 2 ("Decks & DJ Control Surface")** — already `in-progress` (never formally closed).
  F1's detection-lane changes (`BpmDetector` comb-align + fractional lag, `DetectionPort` phase
  carry, `Analyzer`) and F2's regen-path scaling (`TrackAnalysisResolver`) land in Epic 2 story
  territory, but are filed *as part of the single Epic 3 story* because the four fixes are one
  coupled system (the measured phase is meaningless without the phase-roll + drift fix that
  consumes it, and vice-versa). No separate Epic 2 story added.
- **Epic 3 ("Hands-Free Auto-Mix Engine")** — already `in-progress`. **One new backlog story
  added: 3-10** (`grid-phase-measurement-and-phase-roll`) — filed under Epic 3 because the
  dominant FRs are FR-3.1 (beat grid) and FR-3.2 (bar/phase-aligned scheduling), and the
  scheduling half of the fix (C3/F3) is pure Epic 3 (`TransitionPlanner`/`MixerController`).

### Artifact conflicts

- **PRD / Architecture / UX**: none. AD-10 already scopes BPM + key + beat grid + bar-phase as
  MVP; nothing here reaches into phrase/structure detection (still deferred). `BarPhaseMath`
  requires **zero math changes** — `BeatGrid.startFrame` is already a persisted, serialized,
  single-lane-derived anchor (`Analysis.sq.` `beat_grid_start_frame`), so the measured phase
  propagates with no schema or math work. UX-DR25 microcopy unchanged.
- **Rendering contract (flagged design decision, reviewed with owner):** `GainRamp.gainAt`
  currently returns IDENTITY below `startFrame`
  (`sharedCore/.../audio/GainRamp.kt` KDoc; mirrored at `platformAudio/src/androidMain/cpp/OboeEngine.cpp:444-445`
  *"before the ramp: identity (desktop GainRamp parity)"*). F3 needs the incoming deck to be
  **silent through its pre-roll** (head → downbeat), which this semantics make audible at unity.
  Change: below-`startFrame` returns the ramp's own `startGain` (unity for the fade-out pass —
  behavior-identical — silence for the fade-in pass). Applied to both engines together (NFR-1
  parity), with KDoc + native comment updated. **Counted in-story, not a separate story.**
- **Sprint tracking**: `sprint-status.yaml` gains one backlog entry (`3-10-...: backlog`) under
  `epic-3`. No new `action_items` — this is a scoped bug-fix batch, not a process gap.

### Technical impact

- **F1 + F4 live in `BpmDetector.kt`** (pure Kotlin, `platformAudio` `commonMain` — shared
  verbatim on Android ART and desktop JVM, so both targets get the fix; the run log already
  confirmed no Android-build remoteness for detection-lane code). F4's parabolic peak refinement
  changes the **returned BPM** slightly (fractional lag), so `BpmDetectorTest` expected values
  need updating; the octave-correction logic stays integer-lag as today (its half-lag score check
  is defined against integer lags).
- **F1 plumbing touches the detection contract additively**: `DetectionPort` gains one **defaulted**
  method returning BPM + grid phase. Defaults keep every existing fake (MixerControllerTest,
  MixCycleEngineTest, TrackAnalysisResolverTest) compiling unmodified (phase = 0, today's
  behavior); `KotlinDetectionPort` overrides it to the comb-aligned implementation, and
  `Analyzer.analyze` consumes it. Single-lane grid derivation is preserved: the interval still
  comes from `BeatGrid.fromBpm`, only the `startFrame` argument differs — no second derivation
  exists.
- **F2** touches only `TrackAnalysisResolver.kt` regen paths `:104`/`:213` (scale prior
  `startFrame` by the interval ratio, never reset to 0); the tag fast-path `:165` stays
  phase-less at `startFrame = 0` (no phase data in an MP3 tag — AD-10's documented degradation
  path; already-persisted analyzed tracks keep their measured phase through the regen).
- **F3** touches `MixerController.armCommittedTransition` + `TransitionPlanner.buildPlan`:
  compute `preRoll = first incoming-grid bar boundary at/after frame 0` via `BarPhaseMath` (single
  lane), publish the incoming ramp shifted to `(preRoll, preRoll + window)`, and start the held
  deck `preRoll` frames before the boundary. Legacy / tag-path grids (`startFrame = 0`) collapse
  to `preRoll = 0` — byte-identical to today's path. The render graph gets no seek
  (C3's search infrastructure remains descoped); the pre-roll *plays silently* (the `GainRamp`
  contract change) while the ring stays pre-filled (the 2026-09-09 deck-hold prime work), so no
  underrun risk is introduced.
- **Carry-over exclusion (discipline):** the dirty working tree from the prior season
  (`Deck.kt`, `MixCycleEngine.kt`, `MixCycleEngineTest.kt`, `DeckTest.kt`, `DesktopAudioEngine.kt`,
  `build-all.bat` — see run log §Notes) is **not** part of this story's diff; the story's commits
  touch only its own files.

## 3. Recommended Approach

**Selected: Direct adjustment (Option 1), scope Moderate — one coupled bug-fix story.** No PRD
rework, no MVP-scope reduction, no rollback. The four fixes build on working shipped systems
(analysis lane, `BarPhaseMath` single-lane scheduling, deck-hold prime) and each other.

**Effort estimate:** Small-to-Medium — one story. F1 is the bulk (comb-align + fractional lag +
contract plumbing + tests); F2/F3 are small; the `GainRamp` contract change is a two-liner on
both engines plus KDoc/test updates.
**Risk estimate:** Low-Medium. The two real risks are bounded and disclosed: (a) the `GainRamp`
below-start semantic change touches a shared, cross-target render contract (mitigated: it is
behavior-identical on every path that exists today — only a fade-in ramp in its pre-fade region
differs, and that region is unobservable until F3 creates it) and (b) BPM outputs shift by a
fraction of a percent (F4), which re-pins a handful of detector tests.

## 4. Detailed Change Proposal

### 4.1 New Story 3-10 — "Beat-grid phase measurement + incoming-deck phase-roll" (backlog, to be created via `bmad-create-story`)

**Files:**

- `platformAudio/.../detect/BpmDetector.kt` — F1: comb-align the already-computed spectral-flux
  onset curve at the detected integer lag → on-beat offset `φ`; F4: parabolic interpolation of the
  autocorrelation peak around `bestLag` → fractional lag → fractional BPM (drift fix), octave
  correction unchanged.
- `sharedCore/.../analysis/DetectionPort.kt` — new **defaulted** method
  `detectBpmWithGridPhase(samples, sampleRate, minBpm, maxBpm)` returning BPM + `startFrame`
  (default impl = existing `detectBpm` + `startFrame = 0L`, so fakes compile unchanged).
- `platformAudio/.../detect/KotlinDetectionPort.kt` — override the defaulted method with the
  comb-aligned implementation (`startFrame = φ·frameSize` at the analysis sample rate; the
  resolver feeds 48 kHz so this is already master-clock frames).
- `sharedCore/.../analysis/Analyzer.kt` — consume the new method and pass the measured
  `startFrame` into `computeBeatGrid`.
- `sharedCore/.../analysis/BeatGrid.kt` — no math change; KDoc note that the detection lane may
  now supply a non-zero (measured) `startFrame`.
- `sharedCore/.../analysis/TrackAnalysisResolver.kt` — F2: regen paths `:104`/`:213` scale the
  prior `startFrame` by `newInterval/oldInterval` (rounded, same rounding lane) instead of
  `BeatGrid.fromBpm(corrected, sr, 0)`; tag path `:165` unchanged.
- `sharedCore/.../audio/GainRamp.kt` + `platformAudio/.../cpp/OboeEngine.cpp` — below-`startFrame`
  returns `startGain` (was IDENTITY). KDoc + native comment + any asserting tests updated. Oboe
  mirror kept bit-identical (NFR-1).
- `sharedCore/.../core/schedule/TransitionPlanner.kt` — `buildPlan` gains the incoming deck's
  `preRoll` input and emits the incoming ramp as `(preRoll, preRoll + window)` (legacy `preRoll = 0`
  is byte-identical to today).
- `sharedCore/.../core/MixerController.kt` — `armCommittedTransition`: read the committed
  candidate's grid, compute `preRoll` via `BarPhaseMath.nextBarBoundaries(grid, tempo, from = 0, 1)`
  (collapses to `0` when the grid is unmeasured), publish the shifted incoming ramp, and
  `awaitAudibleBoundary(startBoundaryFrame - preRoll)` before `startHeldDeck` (guarded ≥ 0).
- Tests: `BpmDetectorTest` (fractional-lag refinement + comb-phase on synthetic click trains,
  incl. a quiet-intro/pickup track), `KotlinDetectionPortTest`, `AnalyzerTest`,
  `TrackAnalysisResolverTest` (F2 regen preserves phase), `TransitionPlannerTest` (shifted ramp),
  `MixerControllerTest` (phase-rolled start timing + preRoll=0 unchanged path + skip-during-pre-roll
  envelope abort), native/desktop envelope parity assert.

**Hand-off note for the next session in this proposal's implementation:** the run log's hand-off
chain is `sprint-change-proposal-2026-09-09-phase-alignment.md` → story 3-10 → `bmad-dev-story`
(red-green-refactor), tests = `.\gradlew.bat :sharedCore:jvmTest` and
`:platformAudio:desktopTest` (JAVA_HOME `C:\Users\steve\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2`),
never `:composeApp:check`; stop the launched desktop app first (`launch_ocbp.ps1` /
`ocbp_retest.pid` are stale from the previous build) before any `createDistributable`.

## 5. Implementation Handoff

**Scope classification: Moderate** — one coupled bug-fix story (3-10) across the analysis lane
(Epic 2 files) and scheduling (Epic 3 files), one flagged rendering-contract change, plus
`sprint-status.yaml` bookkeeping.

- **Immediate (this session, mechanical):** apply the `sprint-status.yaml` entry (`3-10-grid-phase-measurement-and-phase-roll: backlog` under `epic-3`).
- **Next (Developer agent via `bmad-dev-story`, after `bmad-create-story`):** implement 3-10 red-green-refactor, per the files/scope above, excluding the carried-over dirty-tree files from the diff.
- **Success criteria:** unit verification, not just compile: a synthetic track with a known lead-in/pickup makes the detector land a non-zero `startFrame` within one analysis frame; a range-corrected regen keeps its phase; a planned transition with a measured incoming grid starts the deck preRoll early with the downbeat on the boundary and silence through the head; `preRoll = 0` legacy path is unchanged; both suites green with the new envelope semantics mirrored on desktop + Oboe.