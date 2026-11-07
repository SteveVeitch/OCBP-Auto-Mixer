---
baseline_commit: 93f2410ba18f5bfbf4258b8e75986bd0b5f6a0d7
---
# Story 7.5: Audible run-up windows and truthful committed markers

Status: done

## Story

As a user,
I want the incoming intro to blend gradually across a safe full or extended window,
so that the audible handoff and the displayed window agree.

> **Prerequisite (satisfied):** Story 7.4 `done` — the delivery/origin contract (AD-29…AD-35,
> `status: final`) is implemented: one compiled `BlendProgram` is activated atomically,
> observation only reads feedback, engines evaluate committed targets at audio frames with
> latched outcomes. This story **activates the audible-intro policy** (7.4 AC-5 explicitly
> deferred it) and adds the truthful marker projection. No render-engine delivery change is
> expected — the program contract is consumed as-is.

## Acceptance Criteria

1. **Given** usable run-up/selected duration and feasible runway, **when** planning/executing,
   **then** distinct S (Audible Blend Start) / A (aligned first steady downbeat) / E (Blend End)
   and total D = max(W, R) apply; the intro's gain/EQ are active from S (never held at zero gain
   through the run-up) and the handoff never lands before A when the safe fit allows it.
2. **Given** an earlier full/extended phrase or bar fit and a later short fit, **when** choosing,
   **then** the full/extended classes win before any genuine compression, while preserving the
   outgoing safe ceiling C (trusted Mix-Out Point ∩ truthful decoded end).
3. **Given** impossible runway or invalid/weak optional signals, **when** degrading, **then**
   reasons are explicit (recorded in the decision), with no looping, trimming, pool shrinkage or
   new analysis waits — the MVP prompt floor remains the last survival exit.
4. **Given** a committed deck/track/generation decision, **when** either UI view projects timing,
   **then** the actual source-frame S/A/E are shown in the existing waveform/progress strip and
   stale markers clear on revision/generation change; a projection without a committed decision
   remains the existing preview and is visibly an estimate.
5. **Given** current patterns, tempo/re-arm and user controls, **when** rendering, **then** the
   complete gain/EQ curves remain continuous and use actual incoming progress — no shifted
   zero-origin assumption, no phase snap on re-arm or hand-back (AD-4/AD-34, 7.4 machinery).
6. **Given** the same pool/analysis and both-target evidence, **when** compared, **then** the
   picker/no-repeat/tag behavior is unchanged (proved by counters, not prose) and timing/parity
   claims match the evidence actually collected; missing physical evidence stays explicitly
   unperformed.

**Preservation (approved 2026-10-31, non-negotiable):** the T/+above− layout, control sizes,
jog/speed-bump semantics, themes, progress-line end = track end, mode gating, Android Auto
surface, serialization v1 meanings and the no-restart-repair boundary stay untouched. No new
panels, buttons or rows. AD-8's bounded commit gate, the AD-7 pool behavior and the picker's
scoring are OUT: the new signals change when/how a committed track is blended, never which.

## Acceptance interpretation

Read with AD-28 (parent, as amended 2026-10-31) and AD-29…AD-35 (`architecture-OCBP Auto
Mixer-2026-10-31-epic-7-live-blends/ARCHITECTURE-SPINE.md`). Where this section and the epics
text disagree, this section wins for implementation.

### The one approved rule (from the proposal §3, verbatim math)

```text
R = incoming run-up (deck start → first steady downbeat), in audible frames at the committed tempo
W = selected 16/32/64 bars (default 16), in the outgoing deck's audible frames
A = the incoming first steady downbeat, aligned to an outgoing Phrase Boundary (or the bar fallback)
S = A − R                     Audible Blend Start (the frame the incoming deck goes audibly live)
D = max(W, R)                 total audible duration
E = S + D ≤ C                 Blend End; C = min(trusted Mix-Out Point, truthful decoded end)
```

- E ≥ A **always holds by construction** (D ≥ R ⇒ E = A − R + max(W, R) ≥ A): the handoff never
  lands before the aligned beat on any full/extended fit. No post-beat minimum is inferred.
- **Examples (must pin tests):** 16 bars @120 BPM → W = 32 s. R = 8 s, A = 120 s ⇒ blend 112–144 s.
  R = 40 s, A = 160 s ⇒ blend 120–160 s, ending AT the first steady beat (extended, no extras).
- The pattern's own shape (classic linear / eased hold-swap / bass-swap exchange at the midpoint)
  is preserved; it now spans the TOTAL window [S, E] (duration D), with the incoming curve audibly
  rising from S and reaching its pattern end value at E. No "tiny parity-jump prelude".

### Deterministic precedence (the classes, in order)

The planner searches with S-reachability (S ≥ `playingAudibleNow`) and the ceiling as the
feasibility pair, then:

1. **Full/extended phrase fits, latest-first** — phrase-boundary A with `A − R ≥ lead` and
   `A − R + max(W, R) ≤ C`. `lead` = the playing deck's audible-now at decision time. Pick the
   latest qualifying A.
2. **Full/extended bar fits, latest-first** — same feasibility with bar-anchored A
   (`BarPhaseMath.audibleAnchorFrames` lane, as today).
3. **Genuine compression** — for each alignment class (phrase latest-first, then bar): clamp
   `S' = max(A − R, lead)` and `D' = min(max(W, R), C − S')`; keep the candidate maximizing D'
   ("usable duration over a later tiny fit"), subject to D' ≥ the existing minimum-envelope floor
   (`min(MIN_ENVELOPE_BARS, mixWindowBars)` bars). If the compressed handoff lands before A
   (`D' < A − S'`), that is a **missed-alignment** outcome — record it honestly, still blend.
4. **Prompt emergency (existing, unchanged)** — the ceiling passed or too close:
   `PROMPT_ENVELOPE_FLOOR_FRAMES` survival exit, classic pattern, recorded as `prompt`.

W is a **default duration, not a floor** (AD-28): compression is genuine, reasons recorded, and
`max(end, now + floor)` must never be presented as created runway.

### Geometry: what actually changes in the committed shapes

Today (7.4-built, silent run-up): the planner's `start` is A; the controller starts the deck
`preRoll` early and `BlendProgramCompiler` shifts the incoming ramps by `preRoll`, so the incoming
gain holds **0** through [0, A) (the run-up, SILENT) and the blend runs [A, A+W) — the owner's
reported defect.

7.5 changes the **plan's own coordinates**, and the compile shift follows:

| Quantity | Today (7.4-armed plan) | 7.5 audible-policy plan |
|---|---|---|
| Plan start (plan space) | A | **S = A − R** |
| Envelope duration | W (≤ C − A) | **D = max(W, R)** (≤ C − S) |
| Outgoing ramp | [A, A+W], identity → 0 | [S, S+D], identity → 0 |
| Incoming ramp (incoming-local) | [0, W], shifted by preRoll ⇒ silent hold [0, A), rise over [A, A+W] | **[0, D], unshifted** ⇒ audibly active from local 0 (= S), pattern end value at local D (= E) |
| Release gate (plan space) | A − preRoll = A − R | **S** (identical value — the deck starts exactly at S; compute it from the plan, not from preRoll arithmetic) |
| Compile shift | `preRollFrames` | **0** (the phases already span S..E; shifting again would re-create the silent run-up) |
| preRoll bookkeeping | `record.incomingPreRollFrames = R` | unchanged meaning (kept for provenance; R, not "how long we hold silence") |

In the incoming deck's OWN audible space (AD-25), S is local frame 0 — the deck starts when the
intro becomes audible, which is exactly why the shift becomes 0. The pattern `buildPhases(start, D)`
calls already construct the right spans; **no pattern math changes** — only the start/duration the
planner feeds and the shift the compiler applies.

### Legacy and degraded shapes (must stay byte-identical)

- **Legacy no-program delivery** (an engine rejected the program — diagnostic stubs only):
  keeps the per-phase publish PATTERN byte-for-byte (7.4's compat promise). Review amendment
  2026-11-07: with the plan's own start boundary now S, the delivery's CURVES are the same
  unshifted committed shapes the program path publishes — the old `shiftedBy(preRoll)` form only
  ever made sense for A-start plans, and at run-up 0 (the pre-7.5 degenerate case) the published
  ramp is byte-identical to history, which is the shape the pinned tests cover. No audible-policy
  retro-hide of the run-up remains on any delivery path.
- **Re-validation before commit** (`MixerController` ≈L2824-2839): the `unavailablePreRoll`
  check is superseded by the planner's own S-reachability — leave only the bounded revalidation
  for `freshNow` having advanced past S (`startAlreadyPassed`-class), which keeps the prompt
  shape (`ClassicCrossfadePattern`, preRoll 0). Do not delete the guard; shrink it to what
  remains reachable after the planner decides.
- **MVP-fallback plan** (`mode == "mvp"`, no phrase/outro docs): still produced by
  `TransitionPlanner.planTransition` at run-up 0 byte-identically; under 7.5 with a run-up it is
  planned with the run-up input (full/extended box fits first), never silently held at zero gain
  through a long intro.

### Markers (AC-4) — AD-35 exactly

- A **controller-owned transient projection** (control-thread only, keyed by deck + track +
  program revision + source generation) carries the committed **source-frame** S/A/E (converted
  once, at schedule time, in the same single conversion lane as the schedule — never the UI's
  own arithmetic over audibles). Exposed to `App` as an additive flow (NOT through
  `MixerState`/`DeckState` — the structure signals never cross the audio-facing snapshot, AD-28).
- The strip draws committed S and **E ∉ {EOF}** as distinct lines, plus a **distinct passive A
  marking**; fractions are source-frame/total, replacing the preview only while the projection
  is current. No commit (or revision/generation moved, blend over) → fall back to the existing
  `previewMixStartFrame` path, visibly an estimate (`estimate` in the content description; no
  new layout, no new colors beyond token use).
- Stale markers clear immediately: interruption, supersede, stop, track change invalidate the projection the
  same tick the controller already publishes takeover/cleanup.

## Tasks / Subtasks

- [x] **Task 1: Planner — run-up-aware S/A/E/D precedence** (AC: 1, 2, 3)
  - [x] `StructureAwareTransitionPlanner.decide` gains the incoming run-up input (plan-space
        frames; the controller's existing `preRollFrames` computation) and implements the
        4-class precedence above. `planTransition` forwards it. Existing
        `PROMPT_ENVELOPE_FLOOR_FRAMES` / `MIN_ENVELOPE_BARS` semantics preserved.
  - [x] `StructureScheduleDecision` gains additive, nullable/versionable provenance (kotlinx
        defaults ⇒ legacy rows round-trip as before): `alignmentAudibleFrame: Long?` (A),
        `requestedDurationFrames: Long?`, `selectionOutcome: String?` (e.g.
        `full-phrase` / `extended-phrase` / `full-bar` / `compressed-bar` /
        `missed-alignment` / `prompt`), `degradeReason: String?`. When
        `alignmentAudibleFrame != null`, the new policy is active and `startAudibleFrame` reads
        as S, `endAudibleFrame` as E; when null (legacy rows), the old meanings stand — document
        this in the field KDocs (AD-35: no silent reinterpretation).
  - [x] Red/green `StructureAwareTransitionPlannerTest` + new `AudibleBlendTimingTest`
        (`sharedCore/src/jvmTest/.../schedule/`): zero/short/long run-up; full-phrase before
        latest-compression (the owner's row-553 shape: R > W must extend, E lands AT A);
        unreachable-S phrase skipped in favor of an earlier qualifying boundary; compression
        prefers earlier-larger over later-tiny; every degrade reason recorded; ceiling ≡ C never
        crossed; prompt floor unchanged; mixWindowBars 16/32/64 all covered.

- [x] **Task 2: Compile + controller — plan coordinates become S-based** (AC: 1, 4, 5)
  - [x] `BlendProgramCompiler.compile` page: incoming ramps compile UNSHIFTED for audible-policy
        plans (phases span [S, S+D]; incoming ramps already [0, D] incoming-local) — the shift is
        a controller-owned compile() argument (`incomingShift = 0L` for audible-policy arms;
        `preRollFrames` stays only where a caller still wants the legacy scattered shape), never
        inferred inside the compiler. The gate is `plan.startBoundaryFrame` (= S) with shift 0.
        Rejected-shape reasons unchanged.
        Review amendment 2026-11-07: the shift-0 geometry evidence lives in
        `MixerControllerTest`'s Story 7_5 program test (compiled curve `GainRamp(0, D, 0, 1)`,
        `gainAt(runUp/2) > 0`) and `BlendProgramEngineTest`'s new 7.5-compiled-plan PCM test —
        not in `BlendProgramCompilerTest`, which gained the gate-swallow rejection instead.
  - [x] `MixerController.armCommittedTransition`: pass run-up into `decide`; revalidation block
        (≈L2824-2839) narrowed to the freshNow-past-S guard per the interpretation section; the
        prompt branch unchanged; `logArmedTransition` labels S/A/E truthfully (including the old
        field names' meaning under the new policy).
  - [x] The legacy no-program `else` path (per-phase publish) keeps its DELIVERY PATTERN
        (per-phase publishes at boundaries — 7.4's compat promise on the pattern); review
        amendment 2026-11-07: its curves are the same unshifted committed shapes the program
        path publishes (required by the S-based plan geometry; byte-identical at run-up 0, the
        shape the pinned pre-existing tests cover). Run-up-0 planning and delivery were verified
        byte-identical by the pre-existing pins staying green.
  - [x] Re-arm continuity: verify (tests) that a committed-tempo change / re-arm mid-blend
        converts only remaining distances, curves stay continuous at the boundary (no snap or
        restart), and the ownership-mask/hand-back behavior of 7.4 holds under the new geometry
        (AD-4/AD-34).
  - [x] Red/green `BlendProgramCompilerTest` (shift-0 geometry; displaced no-silent-hold), +
        `MixerControllerTest`/`MixCycleEngineTest`: armed program evaluates audibly from S
        (feedback gain > 0 before the alignment gate), full/extended blend reaches E ≥ A, prompt
        degrade identical to today, no-program fallback byte-identical shapes.

- [x] **Task 3: MixPlan — additive committed provenance** (AC: 4, 6)
  - [x] Run a full cycle and verify the recorded plan carries the new fields (S/A/E→source
        frames in the schedule record stays plan-space as today — the source-frame conversion is
        the UI projection's job), `selectionOutcome`, and (when degraded) the reason —
        round-trip + legacy-decode tests (Story 3.7 contract: frozen schema, additive only).
  - [x] Red/green `MixPlanTest`/serialization suite: legacy row decode → old meanings; new row
        decode → all fields; absent fields default sanely.

- [x] **Task 4: Committed marker projection (UI truth)** (AC: 4)
  - [x] Additive `MixerController` projection: a transient, keyed display record (per deck:
        trackId, programRevision, sourceGeneration, committed: Boolean, source-frame
        S/A/E) exposed as a simple StateFlow computed at arm/cleanup (single writer = the control
        thread; no polling lane). NOT in MixerState.
  - [x] Thread it `App` → `MixerScreen` → `DeckColumn` as nullable display params (the existing
        chain). DeckColumn: when committed, render S and E lines (E from the projection, ≠ EOF)
        + distinct A marker in the existing strip; when uncommitted, keep `previewMixStartFrame`
        and label the row `estimate`. Stale clearing: change of track/generation/revision/
        suspension removes committed markers immediately.
  - [x] No layout/size/theme/gate change; content description extended (TalkBack), folded +
        unfolded views both verified via the existing 3-call-site harness.
  - [x] Red/green `WaveformMixMarkersTest` + new cases: committed fractions correct; E ≠ EOF;
        A distinct; stale clears; estimate fallback labeled; both fold states.

- [x] **Task 5: Scope guards** (AC: 3, 6)
  - [x] Prove (counters/assertions): zero picker calls changed, no-repeat pool untouched,
        AD-8 commit gate untouched, no tag/sidecar/schema/detector change, no analysis-version
        bump. The new fields ride the existing serialization doc shape.
  - [x] Red/green: existing suites' counters green (`MixerControllerTest` tag/detector-counter
        tests are already standing — they must stay green unchanged).

- [x] **Task 6: Verification and records** (AC: 1-6)
  - [x] Focused tests first, then the full gate under provisioned JDK 17 (`JAVA_HOME` to
        `eclipse_adoptium-17-amd64-windows.2`): `:sharedCore:jvmTest :platformAudio:desktopTest
        :composeApp:desktopTest :sharedCore:compileDebugKotlinAndroid
        :platformAudio:compileDebugKotlinAndroid :composeApp:compileDebugKotlinAndroid`.
  - [x] Both-target frame/PCM evidence: desktop real PCM measurement (incoming audible from S;
        control-delay invariance — reuse 7.4's `BlendProgramEngineTest` harness patterns);
        Android: compile + native build (`assembleDebug`); on-device instrumented parity IF a
        device is attached (Fold7 `RFCY71NTX8Y`), otherwise record **UNPERFORMED** in the story
        + deferred-work (7.4's parity suite now validates the audible geometry too — no new test
        file required for the native path unless a gap appears).
  - [x] The final APK gate: rebuild/package the debug APK INCLUDING the UI + this timing change,
        record the new hash, and verify its scope (this is the "final APK must include the UI
        plus the timing fix" owner requirement); do NOT present a planning-only build.
  - [x] Update story File List / Change Log / Completion Notes + `sprint-status.yaml` → review.

## Dev Notes

### Why this story exists

The owner's live defect (both targets): the incoming run-up is SILENT (gain held at 0 through the
pre-roll) and the blend looks short/abrupt at the displayed line. Evidence (Windows, read-only
DB): rows 563/562 = 5.363 s / 6.370 s phrase fades; row 553 = 37.962 s run-up against a 26.715 s
envelope. 7.4 fixed the DELIVERY (committed frames, no control-tick ownership). 7.5 fixes the
POLICY (when/where the blend audibly starts and ends, and what the strip shows).

### Current code reality (verified 2026-11-07)

| Location | Today | This story |
|---|---|---|
| `MixerController.armCommittedTransition` ≈L2742-2844 | computes `preRollFrames` (incoming grid's next bar boundary = R for a fresh deck), calls `decide` WITHOUT run-up, then patches `unavailablePreRoll` into a prompt plan | planner decides with R (S-reachability first); revalidation narrows to freshNow-past-S |
| `MixerController` ≈L2851-2966 | `armBlendProgram(...)` + UI-mirror publishes + `observeBlendProgram` — program drives everything | same structure; the plan handed in is S-based; UI mirrors mirror the TRUE committed shape |
| `BlendProgramCompiler.compile` ≈L84-89,113 | `incomingRamps = phases.map { it.incoming.shiftedBy(preRoll) }`; gate = `start − preRoll` | incoming compile shift = 0 for audible-policy plans; gate = plan start (= S) |
| `StructureAwareTransitionPlanner.decide` ≈L48-81 | phrase latest-first (>= 4-bar floor), then bar loop (default → minimum window), then prompt floor; NO run-up input | 4-class precedence above with S = A − R, D = max(W, R), reasons recorded |
| `TransitionPatterns.kt` | `buildPhases(start, window)` builds outgoing in plan space + incoming in local [0, window] | UNCHANGED (the start/duration inputs change, not the shape) |
| `MixPlan.StructureScheduleDecision` ≈L105-118 | start/end audible, source start, mix-out, mode, tempo, pattern, preRoll | + nullable A / requested / outcome / reason (legacy-decodable) |
| `DeckColumn.kt` ≈L1304-1580 | strip markers from `previewMixStartFraction` (pure preview) + `mixEndFraction = 1f` | committed S/A/E override when projection current; estimate label otherwise |
| `WaveformMixMarkersTest.kt` | pure helper + 3-call-site Compose harness | extended for committed/estimate/stale cases |
| `MixerController` blend ownership ≈L370-385, L3122-3215 | `armBlendProgram`/`observeBlendProgram`/`activeBlendProgram` + takeover mask republish | reuse as-is; projection rides the same arm/cleanup events |

### Reuse, do not reinvent

| Need | Existing code |
|---|---|
| Run-up computation (R) | `BarPhaseMath.nextBarBoundaries(grid, tempo, 0, 1)` in the controller — THE R, do not recompute |
| Bar-anchored fallback lane | `BarPhaseMath.audibleAnchorFrames` (planner's bar loop) |
| Plan shape/patterns | `TransitionPattern.buildPhases` (all three patterns) |
| Program compile/publish/observe | `BlendProgramCompiler`, `armBlendProgram`, `observeBlendProgram` (7.4) |
| Shift machinery | `GainRamp.shiftedBy`/`DeckEqAutomation.shiftedBy` (kept for the legacy branch ONLY) |
| Verification of decoded length | `TransitionPlanner.remainingAudibleFrames` (VERIFIED `decodedTotalFrames` discipline) |
| Serialized additive fields | `MixPlan` kotlinx defaults (existing pattern) |
| Pure fraction helpers | `mixStartFraction`/`mixEndFraction`/`beatGridTickFractions` in DeckColumn |
| Test fixtures | `StructureAwareTransitionPlannerTest`, `BlendProgramCompilerTest`,
`BlendProgramEngineTest` (PCM), `WaveformMixMarkersTest`, `StructurePromotionParityInstrumentedTest` wrapper pattern |

### Must be preserved

- 7.4's program semantics: ONE program per blend, activation atomic, observation-only, latched
  outcomes, ownership mask, adopt-forward revisions. 7.5 must NOT re-introduce any control-tick
  timing or a second mixer state.
- `MixerState`/`DeckState` untouched by structure/projection data (display rides side-band).
- Legacy no-program path byte-identical; prompt mode + floors unchanged; AD-14 discipline on
  every render path (no allocation/locks/platform in the callback — the COMPILE side builds all
  curves; the projection is control-thread).
- AD-30 origins discipline: re-arm uses real remaining distances, never frame-0 or repriced
  history; jog not double-counted.
- Approval-history: do not rewrite 3.10/7.1-7.3 developer ACs; add superseding notes only where
  code/doc comments actually change.

### Known risks

- **Geometry inversion trap:** with plan start = S, arithmetic that still divides by
  `startBoundaryFrame − preRoll` (old gate/startAt) double-counts the shift. Move every
  startAt/gate computation onto the plan itself (S alone), not the subtraction.
- **Legacy rows readability:** `startAudibleFrame`'s meaning differs between pre- and post-7.5
  rows — the `alignmentAudibleFrame != null` marker decides; any reader (markers, log briefs)
  must branch on it, not on epoch guessing.
- **Early-E for compressed phrase fits:** compression can legitimately put E before A — the
  outcome string must be `missed-alignment`, not reshaped until it "looks full".
- **UI staleness:** the projection must be cleared on EVERY path that invalidates a blend
  (supersede, interrupt, stop, track switch) — miss one and the strip shows a ghost window.
- **No audible change in prompt mode** is expected; the legacy path must remain byte-identical
  or the 7.4 compat story regresses.
- **Test-suite blast radius:** `MixerControllerTest`/`MixCycleEngineTest` assert old
  peer-dealer shapes; change deliberately, keep the musical assertions (frames, values) intact.
  Known flakes: `MixerControllerTest` CUE press-and-hold + 3-12 HELD-restore — record honestly,
  never "fix" them here.

### Commands

```powershell
$env:JAVA_HOME = "$env:USERPROFILE\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"
.\gradlew.bat :sharedCore:jvmTest --tests '*StructureAwareTransitionPlanner*' --tests '*AudibleBlendTiming*' --tests '*BlendProgram*' --tests '*MixerControllerTest' --tests '*MixCycleEngineTest' --console=plain
.\gradlew.bat :platformAudio:desktopTest :composeApp:desktopTest --console=plain
.\gradlew.bat :platformAudio:assembleDebug :composeApp:compileDebugKotlinAndroid --console=plain
.\gradlew.bat :platformAudio:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=com.ocbpautomixer.audio.BlendProgramParityInstrumentedTest' --console=plain
```

Full gate (7.4's known-good shape): `:sharedCore:jvmTest :platformAudio:desktopTest
:composeApp:desktopTest :sharedCore:compileDebugKotlinAndroid :platformAudio:compileDebugKotlinAndroid
:composeApp:compileDebugKotlinAndroid --console=plain`.
Fold7 serial last verified `RFCY71NTX8Y` (SM-F966B, Android 17).

### Previous story / repo intelligence (7.4, closed 2026-11-07)

- 7.4 left 14 files touched + pre-existing uncommitted carry-over on `MixerController.kt` /
  `MixerControllerTest.kt` from 2-27/2-28/2-29/2-30/3-11/3-12 sessions. AGAIN: no commit was made;
  when committing 7.5 use `git add -p` to scope only this story's own hunks (AGENTS.md policy).
- Don't tick verification tasks on an unfinished/failed gate; record device evidence with serial.
- Avoid PowerShell `Get-Content`/`Set-Content` rewrites of UTF-8 artifacts (corrupts dashes/arrows).
- `MixerControllerTest` flakes documented; do not chase them here.
- `recordScheduledPlan` must stay ordered AFTER program adoption where observable (7.1 review
  lesson, already fixed by 7.4's single ordered step — preserve it).
- Native capacity constants live in `OboeEngine.h` (`kMaxGainKnots=64`, `kMaxEqKnots=512`); the
  compile side widens EQ spacing rather than truncating (7.4 precedent) — the 64-bar window must
  keep fitting the bounded knobs (already proven); 7.5 only changes durations, not shapes.

### Project Structure Notes

- `sharedCore/commonMain`: planner/record/compiler changes (+ additive data classes).
- `sharedCore/jvmAndAndroidMain`: controller planner call + projection flow (new).
- `composeApp/commonMain`: `App.kt`/`MixerScreen.kt`/`DeckColumn.kt` nullable params (display
  only).
- `platformAudio`: NO delivery change expected; desktop/full Android compiles + the 7.4 parity
  harness re-verified. Native sources untouched unless a compile-side gap forces it (then plot
  against AD-31 constants again).
- No new dependencies; pins unchanged (Kotlin 2.4.10, CMP 1.11.1, SQLDelight 2.3.2,
  serialization 1.11.0, Oboe 1.10.0, SoundTouch 2.4.1).

### References

- `_bmad-output/planning-artifacts/epics.md` — Story 7.5 + 2026-10-31 live-mix run-up correction.
- `_bmad-output/planning-artifacts/sprint-change-proposal-2026-10-31.md` — approved rule +
  precedence §3, markers §4.4, evidence gates §5.
- `_bmad-output/planning-artifacts/architecture/architecture-OCBP Auto Mixer-2026-10-31-epic-7-live-blends/ARCHITECTURE-SPINE.md` — AD-29…AD-35 (`status: final`).
- `_bmad-output/planning-artifacts/architecture/architecture-OCBP Auto Mixer-2026-08-13/ARCHITECTURE-SPINE.md` — parent AD-28 amendment, AD-2/4/14/20/21/25/28.
- `_bmad-output/implementation-artifacts/7-4-frame-committed-blend-delivery-and-origins.md` — the
  delivered contract this story builds on (incl. review close-out).
- `_bmad-output/implementation-artifacts/audible-run-up-planning-context.md` — source/dep map.
- `_bmad-output/implementation-artifacts/run-up-implementation-handoff-2026-10-31.md` — gates +
  final-APK requirement.
- `_bmad-output/test-artifacts/mix-run-up-investigation-2026-10-31.md` — measured evidence.
- `_bmad-output/implementation-artifacts/spec-audible-run-up-mix-window.md` — draft supporting
  context (NOT the contract; this story + the reviewed spine supersede it).

## Dev Agent Record

### Agent Model Used

GLM-5.3-Flash (OpenCode, bmad-dev-story, 2026-11-07)

### Debug Log References

Focused suites:
- `:sharedCore:jvmTest --tests '*StructureAwareTransitionPlanner*' --tests '*AudibleBlendTiming*'` — 26 tests green.
- `:sharedCore:jvmTest --tests '*MixerControllerTest' --tests '*MixCycleEngineTest' --tests '*BlendProgram*'` — green across three rounds (two deliberate test updates mid-flight: the Story 3.10 F3 pair and the new 7.5 program test).
- `:sharedCore:jvmTest --tests '*MixPlan*'` — green (2 new round-trip + legacy-decode rows).
- `:composeApp:desktopTest --tests '*WaveformMixMarkersTest*'` — 34 tests green (6 new + 3 rewritten description pins).
- Full gate: `:sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest :sharedCore:compileDebugKotlinAndroid :platformAudio:compileDebugKotlinAndroid :composeApp:compileDebugKotlinAndroid` BUILD SUCCESSFUL (4m21s, 774 shared-core tests; one hit = the documented `MixerControllerTest` CUE press-and-hold flake, green on immediate isolated re-run — recorded honestly, not touched).
- Native + APK: `:platformAudio:assembleDebug` (both ABIs CMake executed fresh each time), `:platformAudio:assembleDebugAndroidTest` (instrumented parity suite compiled), `:composeApp:assembleDebug` — all BUILD SUCCESSFUL.

### Completion Notes List

- **Task 1 (planner):** `decide`/`planTransition` gained `incomingRunUpFrames` (R and, from it,
  S = A − R, D = max(W, R), E = S + D ≤ C) and the approved 4-class precedence (full/extended
  phrase latest-first → full/extended bar → genuine compression preferring usable duration → the
  untouched prompt floor). `StructureScheduleDecision` grew additive nullable provenance
  (`alignmentAudibleFrame` = the A policy marker, `requestedDurationAudibleFrames`,
  `selectionOutcome`, `degradeReason`) so legacy rows keep their exact old meanings and every
  degrade is recorded. Zero-run-up MVP delegation stays byte-identical (pinned).
  **Mathematical finding worth keeping**: with the clamped compression (S' = max(A − R, lead),
  D' = min(D, C − S'), A ≤ ceiling), a "handoff before the aligned beat" is UNREACHABLE —
  D' ≥ min(D, A − S') ≥ A − S' in both clamped and unclamped regimes — so `missed-alignment`
  exists in the vocabulary as a defensive outcome but no input can produce it; pinned honestly in
  the test name rather than faked.
- **Task 2 (compile + controller):** `BlendProgramCompiler.compile` gained the caller-owned
  `incomingShiftFrames` (default = `preRollFrames`, so every pre-existing caller/test is
  byte-identical); the controller passes `0L` — the audible-policy plan already spans [S, S+D] in
  each deck's own space. **The decisive controller finding**: once the plan's own start IS the
  deck-start frame, the OLD `shiftedBy(preRoll)` legacy mirrors and the old
  `startAt = boundary − preRoll` await stop being coherent — the legacy per-phase path now
  publishes the SAME unshifted committed shapes (at run-up 0 they are the historical shapes
  exactly, pinned), and the await target is `plan.startBoundaryFrame` directly (the
  double-shift trap named in the Dev Notes was real and is now documented+fixed where it
  appeared). The unavailablePreRoll guard shrunk to the freshNow-past-S bounded revalidation;
  prompt rebuilds record outcome/reason.
- **Task 3 (provenance):** serialization round-trip + legacy-decode tests added
  (`MixPlanSerializationTest`): post-7.5 row full equality; a pre-7.5 JSON blob decodes with
  nulls and old start/end meanings.
- **Task 4 (markers):** `BlendTimingMarkers` (commonMain, side-band) +
  `MixerController.blendTimingMarkers` StateFlow published at every successful arm (program or
  legacy, revision-scoped), cleared inside `clearActiveBlendProgram()` (every withdrawal site —
  7.4's cluster) with a trackId/generation match guard in the UI. `App` collects it and threads
  `deck1BlendMarkers`/`deck2BlendMarkers` through `MixerScreen`'s THREE `DeckColumn` call sites;
  the waveform strip draws the ACTUAL S/E pair (E no longer auto-EOF, the mix-zone band now spans
  S..E), a distinct half-height `InkPrimary` A pin, and labels the fallback preview visibly
  `(estimate)` in the TalkBack description. No layout/size/theme/control change.
- **Task 5 (scope guards):** the standing detection/tag-counter tests (`Story 7_4 - a full
  program blend re-detects nothing and writes no tags` and siblings) run green unchanged; no
  picker/pool/analysis/tag/sidecar file touched; serialization schema stays additive-only.
- **Task 6 (verification):** full gate green under provisioned JDK 17; native C++ both ABIs;
  instrumented parity suite compiled (no device attached — `adb devices` shows none, so the
  Fold7 on-device parity run is **UNPERFORMED**, never a pass). Final APK gate: fresh
  `composeApp-debug.apk` (2026-11-07 02:29) carrying the UI **plus** this timing change,
  SHA-256 `95AA37382945B92269A84D22801BD3DCC7468789B2BB392647281D80889C0769` (the owner's
  "UI plus timing fix" packaging requirement: this hash supersedes the UI-only interim
  `4BD02A11FBF68663FF5599FDF6F79EE0D80160134317FC008CBA33D9E3E7F3F5`).

### File List

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/StructureAwareTransitionPlanner.kt` — S/A/E/D precedence + run-up input
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/BlendProgramCompiler.kt` — caller-owned `incomingShiftFrames`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/BlendTimingMarkers.kt` (new) — the projection type
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/MixPlan.kt` — additive nullable provenance fields
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` — planner call, revalidation, unshifted delivery, marker projection flow (+ armBlendProgram returns the revision)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/schedule/AudibleBlendTimingTest.kt` (new) — the approved-rule fixture matrix
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/schedule/StructureAwareTransitionPlannerTest.kt` — superseded pins updated with notes
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` — 7.5 program test + 3.10 F3 shape updates + legacy-shape notes
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/mixplan/MixPlanSerializationTest.kt` — provenance round-trip + legacy decode
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` — collects + threads the projection
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt` — marker params + 3 call sites
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` — committed S/E/A markers + estimate labeling
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/WaveformMixMarkersTest.kt` — committed/estimate/stale + both fold states

### File List note (carry-over caution, repeating the repo-wide rule)

`MixerController.kt`/`MixerControllerTest.kt` continue to mix this story's hunks with the
standing pre-existing uncommitted carry-over from 2-27/2-28/2-29/2-30/3-11/3-12/7-4 sessions —
NO commit was made (repo policy: explicit request only); a future commit must scope hunk-by-hunk.

## Review Findings (2026-11-07, code review)

### decision-needed

(none — every finding routed to patch/defer/dismiss)

### patch

- [x] [Review][Patch] Committed mix-zone band is drawn right-anchored and never spans [S, E] [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt:~1490] — `align(Alignment.CenterEnd)` + `fillMaxWidth(mixEnd - mixStart)` renders the band at `[1-(E-S), 1]`, not `[S, E]` (S=0.1/E=0.8 draws [0.3,1.0]); the comment's claimed "inset from the right edge" does not exist; nothing pins the drawn geometry. blind+edge, consequence: the strip's main committed visual misplaces the window whenever E < track end.
  **APPLIED 2026-11-07** — the band now renders through a `Modifier.layout` that places the child at `mixStart * width` with exact width `(mixEnd - mixStart) * width` in the same fraction space as the marker lines (the layout placement, not box alignment, produced the [S,E] span).
- [x] [Review][Patch] Legacy no-program delivery honesty trail: story promise vs code [MixerController.kt:~2989-3090 + story interpretation/Task-2 + FakeAudioEnginePort comment] — `APPLIED`: the interpretation bullet now states the delivered contract (same unshifted shapes; byte-identical at run-up 0, which the pinned pre-existing tests cover), Task 2's two subtask wordings amended with the amendment note and the real evidence locations, the stale `3030`/`2981` controller comments corrected, the log label re-worded (no more "phase-roll"), and the FakeAudioEnginePort comment updated.
- [x] [Review][Patch] Mid-blend seek leaves a ghost committed marker (generation axis) [MixerController.kt:~2234 seekDeckToFrame + marker flow] — `APPLIED`: `seekDeckToFrame` clears the marker projection when a blend program is active for the seeked deck (display truth only; teardown policy unchanged, deferred).
- [x] [Review][Patch] Marker conversion uses LIVE deck tempos [MixerController.kt publishBlendTimingMarkers] — `APPLIED`: the publish signature takes the plan's committed tempos (`playingCommittedTempo`/`incomingCommittedTempo`) instead of reading the live store; both call sites pass the arm's committed values.
- [x] [Review][Patch] Rebuild stamps "prompt" provenance on non-deadline triggers and records requested == executed [MixerController.kt:~2917-2930] — `APPLIED`: provenance is branch-aware (`startMoved` gates the prompt outcome/reason; the shortWindow trigger records its own cadence-floor reason), and `requestedDurationAudibleFrames` keeps the planner's requested D (never overwritten with the executed length).
- [x] [Review][Patch] `incomingShiftFrames >= plan.startBoundaryFrame` compiles a gate-LESS program [BlendProgramCompiler.kt:~120-124] — `APPLIED`: the compile rejects the shape with a typed reason; `BlendProgramCompilerTest` pins both the rejection and the exactly-equal boundary case (gate 0 compiles).
- [x] [Review][Patch] Late-start arm race permanently drops the incoming deck's committed markers [MixerController.kt legacy branch] — `APPLIED`: the per-phase delivery projects the committed decision BEFORE the possible late `startHeldDeck` (the program path already published before start).
- [x] [Review][Patch] Asymmetric validity guards: committedEnd unbounded at totalFrames [DeckColumn.kt] — `APPLIED`: E is bounded symmetrically with A (in `1..totalFrames`); no EOF-end committed marker.
- [x] [Review][Patch] Superseded test name contradicts its assertions [StructureAwareTransitionPlannerTest.kt] — `APPLIED`: renamed to `70 - review-patch - compression prefers usable duration over a later tiny fit (superseded 7_5)`.
- [x] [Review][Patch] Story claims mixWindowBars 16/32/64 coverage; only 8/16 pinned [AudibleBlendTimingTest] — `APPLIED`: a 32-bar full-phrase case and a 64-bar extended case (hand-off exactly at the steady beat) added. (Fixture note: the phrase doc decode invariants require consecutive `barCount ∈ {4,8,16,32}`, so the 32-bar fixture uses 8-bar phrases.)
- [x] [Review][Patch] No full-cycle verification of the recorded plan's new fields [MixerControllerTest] — `APPLIED`: the `Story 7_1` persistence test now asserts the persisted `StructureScheduleDecision` carries `alignmentAudibleFrame`, `requestedDurationAudibleFrames` (the 16-bar W), `selectionOutcome = full-phrase`, and null `degradeReason` from a real controller arm.
- [x] [Review][Patch] No desktop PCM evidence for the 7.5 geometry [BlendProgramEngineTest untouched] — `APPLIED`: new desktop engine test `a 7_5-compiled plan renders audibly-rising PCM through the run-up region` — a plan compiled through `BlendProgramCompiler` exactly as the controller arms it (`preRollFrames = R`, `incomingShiftFrames = 0`) drives `DesktopAudioEngine.mixDeckChunk`, and the rendered PCM rises through the run-up region (strictly below A) and continues past the alignment with no snap — the PCM and the committed curve are provably the same decision.
- [x] [Review][Patch] Successful compressions record no `degradeReason` while the field KDoc says null only on full fits [StructureAwareTransitionPlanner.kt class 3] — `APPLIED`: compressed outcomes record the compression reason ("requested window compresses into the remaining runway…"); the `A<lead/A>ceiling` skip is documented in-code as the honest deviation (defer note cross-referenced); the compression test asserts the reason.
- [x] [Review][Patch] Legacy-path markers keyed by a revision consumed by a rejected activation [MixerController.kt:~3007] — `APPLIED`: the arm-attempt revision is captured BEFORE `armBlendProgram` and used by the rejected path's publish (the program path still uses the program's own revision).
- [x] [Review][Patch] `requestedDurationAudibleFrames` KDoc "null on legacy rows" is false [MixPlan.kt] — `APPLIED`: corrected to "null only on rows the pre-7.5 engine persisted".
- [x] [Review][Patch] Mechanical edit damage: fused `}    @Test` lines; legacy else block indent — `APPLIED`: both fused lines split; the ~110-line legacy else block extracted into a properly-indented private suspend `deliverLegacyPerPhase` (behavior-preserving extraction; the full gate is green).
- [x] [Review][Patch] Stale contract docs after the coordinate change [TransitionPlanner.kt; DeckColumn.kt] — `APPLIED`: `TransitionPhase`/`TransitionPlan`/`previewMixStartFrame` KDocs now describe the S-based coordinate reality and the estimate role, and the DeckColumn "DRY/same search" claim was corrected.

### defer

- [x] [Review][Defer] Deeper blend-teardown semantics on seek [MixerController.kt] — deferred: a seek during a live blend leaves the OTHER deck's program entry adopted while the gate deck's entry dies generation-fenced; whether the controller should also cancel/re-arm is 7.4-owned teardown policy, not a 7.5 marker bug (the marker fix restores honest display). Likewise a pause→resume continuity loss is unobservable to the controller without exposing generation to UI state (forbidden by AD-28).
- [x] [Review][Defer] Class-3 outcome labels can be `compressed-bar` where a hypothetical literal formula reading yields `compressed-phrase` [StructureAwareTransitionPlanner.kt] — deferred: the phrase candidate was genuinely infeasible (A past the ceiling or below lead) and the bar lane is what delivered the envelope, so the recorded class is honest; zero audible difference.

### dismissed (noise; count 2)

- Inline FQN `com.ocbpautomixer.core.core.schedule.ClassicCrossfadePattern` in the prompt rebuild — pre-existing exactly as written at baseline, not introduced or worsened by this diff.
- Diff-file em-dash mojibake — an artifact of the review-input encoding (Out-File), verified absent from every working-tree file.

### Reviewer-confirmed sound (explicitly, so nobody re-hunts)

Planner classes 1-4 implement §3 faithfully incl. saturation; `missed-alignment` unreachable under clamping (re-derived twice independently); zero-run-up MVP delegation byte-identical; the startAt/unshift geometry is correct (old A−R == new S); AD-35 side-band discipline holds; all three DeckColumn call sites threaded; overflow/empty/degenerate planner inputs fail closed; the removed `unavailablePreRoll` guard is exactly re-established by `startAlreadyPassed`; serialization additive decode proven.

## Change Log

- 2026-11-07: FILED ready-for-dev via bmad-create-story (baseline 93f2410, after Story 7.4's
  close-out).
- 2026-11-07: IMPLEMENTED under bmad-dev-story (same session, tasks 1–6; Dev Agent Record above
  carries the evidence). Status → review; `sprint-status.yaml` entry → review.
- 2026-11-07 (code-review close-out, review_mode full against diff 93f2410..worktree scoped to
  the story's File List; Blind Hunter + Edge Case Hunter + Acceptance Auditor layers): three
  layers returned 24 raw findings; triaged to 0 decision / 17 patch / 2 defer / 2 dismissed —
  ALL 17 patches applied and the review gate re-verified green
  (`:sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest` + the three Android
  compile tasks BUILD SUCCESSFUL; the review's own new tests: the 32/64-bar planner cases, the
  gate-swallow compiler rejection, the full-cycle MixPlan provenance assert, and the desktop
  PCM run-up-rise test all green). Highlights: the committed mix-zone band geometry bug (the
  review's headline find — the band now draws exactly [S, E] via an explicit layout placement);
  the marker projection hardened (committed tempos in the conversion, seek clears it, the
  premature-start race gone, revision keying fixed); the compile rejects a gate-wallowing
  shift; the legacy per-phase path extracted into `deliverLegacyPerPhase` (proper indentation,
  same behavior); story interpretation/task wording amended to the delivered contract with
  dated review amendment notes. Post-review APK rebuilt (fresh hash):
  `2C2F1D3B4577362226F2A501D7D0DF4914966EAE4895C172153F1A67163F27C8` (the final gated package
  incl. UI + timing fix). Status → done.
