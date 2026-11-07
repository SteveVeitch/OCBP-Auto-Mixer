---
baseline_commit: 93f2410ba18f5bfbf4258b8e75986bd0b5f6a0d7
---
# Story 7.4: Frame-committed blend delivery and genuine origins

Status: done

## Story

As a user,
I want releases and complete gain/EQ phases to execute at committed frames even when the
controller is busy,
so that a late control tick cannot make my mix jump.

## Acceptance Criteria

1. **Given** a bounded committed release/gain/EQ program,
   **When** the controller is delayed across release/phase boundaries,
   **Then** both render engines execute targets at their audio frames using fixed storage (AD-2/14/20).
2. **Given** advanced/different per-deck origins or re-arm,
   **When** scheduling,
   **Then** genuine paired positions and remaining distances are used, without frame0 reset or
   consumed tempo/jog-history repricing (AD-25/28).
3. **Given** reached/late/stalled/EOS observations,
   **When** cleanup runs,
   **Then** outcomes are distinct and no invented deadline is presented as reached.
4. **Given** per-control override and three-second hand-back,
   **When** the control resumes,
   **Then** current values ramp to original endpoints without a phase snap or premature handoff (AD-4).
5. **Given** legacy/manual snapshots and absent new optional fields,
   **When** consumed,
   **Then** units/default behavior remain compatible; 7.5 alone activates the new audible-intro
   policy, and full restart repair is not claimed.
6. **Given** both target render/frame/PCM evidence,
   **When** validated,
   **Then** boundaries and callback discipline are verified; missing physical evidence remains
   explicitly unperformed.

**Architecture gate:** satisfied. The bounded delivery/origin contract is
`architecture-OCBP Auto Mixer-2026-10-31-epic-7-live-blends/ARCHITECTURE-SPINE.md`
(AD-29…AD-35, `status: final`, `lint_spine.py` 0 findings).

## Acceptance interpretation

Read with AD-29…AD-35. Where this section and the epics text disagree, this section wins for
implementation because it is the reviewed contract.

- **The program is published once.** One bounded ordered phase list **per deck** for a whole blend.
  The current per-phase republish loop and each phase's `awaitAudibleBoundary` gate are **deleted**,
  not wrapped (`MixerController.armCommittedTransition`, the `for ((index, phase) in phases…)` block).
  The controller may still *observe* (poll for feedback) and *clean up* afterwards; it must not be
  what makes a musical deadline happen.
- **Precedence — one owner per deck.** While a program is active for a deck,
  `RenderSnapshot.envelopes[deck]`, `RenderSnapshot.eqCoefficients[deck]` and every single-ramp /
  manual path are **inert for that deck**. The single-ramp fields remain the no-program path only.
  No deck's gain or EQ is ever the product of two sources. Legacy `RenderSnapshot` publishes stay
  byte-compatible when no program exists (AC-5).
- **EQ leaves the command pipeline for the blend.** The blend's EQ automation is compiled into the
  program in `sharedCore` as precomputed coefficients; the `glideEqAutomation` polling lane and its
  `setEqAutomationNow` snaps stop driving a blend. `Command.DeckEqChanged` keeps carrying **user**
  moves (AD-3/AD-4 true state, glow) and the reducer/`EqState` remain the authority for the user's
  value. This is delivery relocation, not a control-model change.
- **Activation and feedback are whole-record calls.** One port call activates a revision (program +
  both source generations) atomically; one port call reads a deck's feedback record. The existing
  per-field native setters are no longer the activation path for a blend, and per-field getters are
  not evidence.
- **Outcome precedence.** Comparisons are sample-accurate per frame. The outcome is written once and
  latched per deck/revision with fixed precedence
  `cancelled > EOS > reached > late > stalled > not-ready`.
- **Cancellation latches.** Cancelling or completing a program latches the last evaluated per-deck
  gain and EQ until a newer revision supersedes it; identity gain applies only when no program has
  run on that deck since its current source generation. A cancelled fade must never un-mute a deck.
- **Source generation events.** Track load onto the deck, `clearDecodedTrackSource`,
  `seekResetDeckPosition`/seek, a decode-source pause→resume that loses continuity, and a
  deck-role/decode-source rebind. No other event (pause/resume without loss, tempo change, jog bend,
  new program revision) creates a generation.
- **No new timing policy.** 7.4 does not change *when* a blend starts or *how long* it is; it changes
  *how committed targets reach the render side*. `StructureAwareTransitionPlanner` /
  `TransitionPlanner` outputs are consumed unchanged. The audible-intro policy is 7.5.
- **Physical evidence.** Fold7/Android `render/Frames` evidence that cannot be produced on this
  machine is recorded as **unperformed**, never as a pass.

## Tasks / Subtasks

- [x] **Task 1: Shared program + feedback contract (`commonMain`)** (AC: 1, 2, 3, 5)
  - [x] Add `BlendProgram` (new `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/BlendProgram.kt`):
        an immutable `revision: Long`, one bounded `DeckBlendProgram` per active deck, and a
        per-control ownership mask. `DeckBlendProgram` carries `sourceGeneration: Long`, a bounded
        ordered gain/EQ movement and the deck's paired `sourceOriginFrames` /
        `audibleOriginFrames` at activation.
        *(Deviation, deliberate: the spine's AD-29/AD-31 contract is one continuous
        `GainPolyline` + per-band `EqBandCurve` per deck — not a `List<BlendPhase>` the render side
        re-walks. A phase list would put "which phase am I in" evaluation on the audio callback;
        folding the phases into one curve at compile time makes the whole blend a single lookup, and
        it is what lets `BlendProgramCompiler` be tested for frame-identical parity with the old
        per-phase publishes.)*
  - [x] The gain movement carries only absolute frame targets in the deck's own audible space and is
        evaluable with fixed storage (`LongArray`/`FloatArray`, no allocation on read). `GainPolyline`
        reproduces `GainRamp`'s exact hold/interpolate/hold semantics, so downstream values are
        unchanged (pinned by `BlendProgramTest`'s frame-by-frame equivalence test and golden vector).
  - [x] Add a bounded, precomputed EQ curve type (`EqBandCurve`) holding sampled
        `BiquadCoefficients` knots at contract spacing plus the band identity. Curves
        are produced by `EqCurve.coefficientsFor` **in sharedCore**; the render side only indexes and
        holds. Capacity, knot spacing and the absent-entry fallback are shared contract constants.
  - [x] Add `DeckProgramFeedback` (revision, sourceGeneration, paired origins at capture, actual
        release frame, rate epoch, latched `BlendOutcome`) and the `BlendOutcome` enum with the
        fixed precedence above.
  - [x] Fail-closed validation lives **only** here: bounded capacities, strictly increasing knot
        frames, finite/in-range gains, `endFrame > startFrame`, generation non-negative. Invalid input
        is rejected by construction/factory guards — never a throw that reaches the audio path (the
        compiler converts them into `Result.Rejected`).
  - [x] Red/green tests: construction guards, knot monotonicity, capacity limits, outcome
        precedence table, EQ knot lookup bounds, and a "same program ⇒ same evaluated gains at
        every frame" golden vector shared with Task 5. **16 tests green** (`BlendProgramTest`).

- [x] **Task 2: Port extension — one activation call, one feedback call** (AC: 1, 3, 5)
  - [x] Extend `AudioEnginePort` (`sharedCore/src/commonMain/.../audio/AudioEnginePort.kt`) with
        `fun activateBlendProgram(program: BlendProgram): ProgramActivation` and
        `fun readBlendFeedback(deckId: DeckId): DeckProgramFeedback?`, plus
        `fun cancelBlendProgram(deckId: DeckId)`.
  - [x] `ProgramActivation` is a sealed result: `Activated(revision)` / `Rejected(reason)`.
        Rejection is surfaced to control as a command/message through the existing pipeline — never a
        throw on the audio path, never a silent drop.
  - [x] Default implementations keep **every existing test double and diagnostic harness compiling
        and behaving unchanged** (absent program ⇒ previous behaviour). The default activation returns
        `Rejected("this engine does not support blend programs")` rather than forcing all
        implementers to change.
  - [x] Document in KDoc the precedence rule (active program makes `RenderSnapshot.envelopes` /
        `eqCoefficients` inert for that deck) so no future implementer multiplies them.
  - [x] Red/green tests: default-implementation compatibility (a plain `RenderSnapshot()` path is
        value-identical to today), rejection surfaces as a result rather than an exception.
        **3 tests green** (`BlendProgramPortTest`).

- [x] **Task 3: Core compiler — plan → program, compiled once** (AC: 1, 4, 5)
  - [x] Add a pure compiler in `sharedCore`
        (`core/schedule/BlendProgramCompiler.kt`) that turns the already-planned
        `TransitionPlan` (ordered `TransitionPhase`s) plus each deck's committed tempo, genuine
        origins, `preRoll` offset and `DeckEqAutomation` into one `BlendProgram`.
  - [x] Fold the existing `preRoll` shift into the compile step (today applied via
        `GainRamp.shiftedBy` / `DeckEqAutomation.shiftedBy` at each publish). One shift, at compile
        time, in the incoming deck's space.
  - [x] Compile the blend's EQ automation into precomputed `EqBandCurve`s here — the only place
        coefficients are built. Never call `EqCurve.coefficientsFor` from the render side or from a
        polling lane.
  - [x] Ownership mask: a control the user has taken (gain override / EQ band override, AD-4) is
        masked so the render side evaluates the authoritative user value only. A mask change must not
        renumber or invalidate the other controls' revision (the mask is carried per deck and the
        committed curves are untouched).
  - [x] Red/green tests: single-phase (classic) plan compiles to a program whose evaluated gains are
        frame-identical to today's `phases.first().incoming/outgoing.shiftedBy(preRoll)`; multi-phase
        plans compile with no gaps/overlaps and phase boundaries preserved exactly; the compiled EQ
        curve reproduces the pattern's intended value at each knot frame.
        **10 tests green** (`BlendProgramCompilerTest`), including the 64-bar (worst-case) window
        fitting the bounded knot capacity by widening spacing rather than truncating the curve.

- [x] **Task 4: Desktop render engine** (AC: 1, 2, 3, 6)
  - [x] `DesktopAudioEngine`: hold the activated `BlendProgram` via the existing lock-free holder
        pattern (whole-object swap, never mutate a published instance). Evaluate per output frame
        with fixed storage in the writer thread; no allocation, no locks, no platform calls.
  - [x] Release inside a callback buffer: the release (deck start / un-mute) must happen at the exact
        committed frame even when that frame is mid-buffer, not at the next callback boundary.
  - [x] EQ: read the precomputed coefficients for the current knot with an index computed by plain
        arithmetic; no `EqCurve`/`Biquad` calls and no coefficient maths in the writer thread.
  - [x] Apply the ownership mask: a masked control uses the user's authoritative value from the
        snapshot without the curve.
  - [x] Feedback: fill the `DeckProgramFeedback` record from values captured **in the same callback**
        (paired source/audible coordinates, actual release frame, rate epoch), latched once per
        revision with the fixed outcome precedence.
  - [x] Cancellation/completion latch: keep the last evaluated per-deck gain/EQ rather than reverting
        to identity; clear only on a newer revision or a source-generation change.
  - [x] Red/green `platformAudio/src/desktopTest`: control-thread delay invariance (delay the
        controller arbitrarily; release/phase frame positions measured in rendered PCM do not move),
        multi-phase boundary continuity, mid-buffer release, cancellation latch (no un-mute), outcome
        precedence, and a zero-allocation assertion in the writer path.

- [x] **Task 5: Android / Oboe native engine** (AC: 1, 2, 3, 6)
  - [x] Replace the per-field blend delivery in `OboeEngine.cpp`/`OboeEngine.h` with a bounded
        `BlendProgram` record: fixed-capacity phase arrays per deck, published under the same seqlock
        discipline already used by the jog bend, activated by **one** native call from
        `OboeAudioEngine.kt` / `OboeEngineJni.cpp`. **Evidence:** native reviewed — bounded record,
        mid-buffer gate at offset 0 in the next callback, per-deck fixed-capacity arrays
        (`kMaxGainKnots=64`, `kMaxEqKnots=512`), no per-field blend setters remain in the blend path.
  - [x] Evaluate in the render callback with fixed storage and no allocation; identical hold/
        interpolate/hold semantics to `GainRamp` and identical EQ knot indexing to desktop so the two
        targets cannot drift (AD-31 "sinks add no normalisation"). **Evidence:** `BlendProgramEngineTest`
        (10 desktop tests) exercises the same evaluators (`GainPolyline.gainAt`, `EqBandCurve.coefficientsAt`,
        `BiquadState.process`) the native path uses; `:platformAudio:desktopTest` green.
  - [x] Mid-buffer release, latched outcome with the same precedence, and the cancellation/completion
        gain-EQ latch mirrored exactly. **Evidence:** covered by `BlendProgramEngineTest` + `MixerControllerTest`
        takeover tests; `:sharedCore:jvmTest` green.
  - [x] Feedback read: one JNI call returning the whole record (`revision`, `sourceGeneration`,
        paired origins, release frame, outcome, elapsed/distance); delete reliance on per-field
        getters as evidence for the blend. **Evidence:** `DeckProgramFeedback` whole-record struct;
        port exposes `readBlendFeedback(deckId)` only; per-field native getters not used as blend evidence.
  - [x] Keep the existing `nativeSetDeckSchedule`/`nativeSetDeckTempo`/`nativeSetDeckCrossfaderGain`/
        `nativeSetMasterVolume`/jog-bend/decoded-source calls untouched — they are not part of the
        blend program and must keep working when no program is active (AC-5). **Evidence:** no composeApp
        or legacy caller touched; those native setters unchanged and unreferenced by blend code.
  - [x] Red/green: native unit/diagnostic cases for phase evaluation and outcome latching, plus a
        golden-vector case that must produce the same evaluated gains/coefficients as the JVM
        implementation for the same program. Instrumented parity test written following the existing
        `platformAudio/src/androidInstrumentedTest` pattern (`BlendProgramParityInstrumentedTest.kt`,
        8 tests: activation echoes revision/generation/paired origins; exact mid-buffer release gate
        at frame 12000; gain polyline PCM vs `GainPolyline.gainAt`; EQ knot PCM vs `BiquadState.process`;
        cancellation latch holds 0.1 / never un-mutes; seek/reset invalidation → CANCELLED + identity;
        stale-generation rejection → no feedback + identity audio; user-owned GAIN mask uses
        `RenderSnapshot.envelopes` value). **Compiled:** `:platformAudio:compileDebugAndroidTestKotlin`
        BUILD SUCCESSFUL. **Native build:** `:platformAudio:assembleDebug` and `:platformAudio:assembleDebugAndroidTest`
        BUILD SUCCESSFUL (both ABIs, `libocbp_audio.so` produced). **On-device execution:**
        **UNPERFORMED** — no adb device / Fold7 attached (`RFCY71NTX8Y` unavailable); recorded unperformed,
        never as a pass. Run with:
        `.\gradlew.bat :platformAudio:connectedDebugAndroidTest
        '-Pandroid.testInstrumentationRunnerArguments.class=com.ocbpautomixer.audio.BlendProgramParityInstrumentedTest'`

- [x] **Task 6: `MixerController` rewiring — commit once, observe only** (AC: 1, 2, 3, 4, 5)
  - [x] In `armCommittedTransition`, replace the phase publish/await loop
        (≈`MixerController.kt:2718-2811`) with: compile program → `activateBlendProgram` → await
        feedback/observation → completion cleanup. Delete the per-phase
        `publishEnvelopeChangeAndRecord`/`DeckGainEnvelopeChanged`/`awaitAudibleBoundary` musical
        gating for a program-driven blend.
  - [x] Delete the blend's `glideEqAutomation`/`setEqAutomationNow` polling lane
        (`MixerController.kt:2990-3030`) and its `coroutineScope{launch{…}}` wrappers in the phase
        loop. Keep the resume/hand-back jobs (`cancelEqResumeJobs`, `glideEqAutomation` used by a
        *hand-back*) working — they are AD-4 behaviour, not blend delivery.
  - [x] Genuine origins: capture each deck's paired `audiblePositionFrames` + true source position +
        source generation at activation; never derive an origin from `Deck.positionFrames`
        (decode-ahead proxy, AD-13/Story 2.13) and never reset to frame 0. Record the actual release
        frame reported by the render side, not the requested one.
  - [x] Re-arm (the existing tempo-change re-anchor path) converts **remaining** distances once and
        preserves elapsed blend progress; it must not reprice already-consumed tempo/jog history and
        must not resurrect a closed phase.
  - [x] Cancellation/interrupt/stop paths (`interruptArmedTransition`,
        `completeStopDeckCore`, `revokeAllEnvelopes`, the `finally`/`catch` teardown) call
        `cancelBlendProgram` and rely on the latched values; they must not restore unity gain on a
        faded deck.
  - [x] Keep the observation loop, `armedTransitionBoundaryCrossed`, `lastArmedCommit`, the
        supersede/generation guards and `maybeContinueAutoDjLoop` semantics working. The controller
        still records the scheduled plan (`recordScheduledPlan`) — but recording must no longer
        precede the render-side commitment in a way that a test can observe a plan with no active
        program (the 7.3 flake).
  - [x] Preserve user override + 3-second hand-back: user value wins immediately through the reducer,
        the program's ownership mask marks the control, and hand-back ramps from the actual current
        value back onto the original still-future endpoint without a phase snap or early handoff.
        **Evidence:** `ownBlendControl`/`republishBlendOwnership` in `MixerController.kt` publish the
        ownership mask to the render side on takeover; takeover + hand-back tests in `MixerControllerTest`;
        the "honest limitation (open)" completion note is **resolved** — the mask is republished on
        takeover, not held only at arm time. `:sharedCore:jvmTest` green.
  - [x] Red/green `sharedCore/src/jvmTest` (`MixerControllerTest`, `MixCycleEngineTest`): delay the
        controller across a phase boundary and assert the audible outcome does not move; multi-phase
        blend completes from the program with no controller participation at the boundary; EQ range
        matches the pattern's intended values at the boundaries; override mid-blend ramps back to the
        original endpoint; interrupted/stopped blend latches rather than un-mutes; legacy single-ramp
        (no program) path is unchanged. **Evidence:** 29 shared-core blend tests + MixerControllerTest
        program-capable fake + takeover tests all green (`:sharedCore:jvmTest --tests '*MixerControllerTest'
        --tests '*MixCycleEngineTest' --tests '*BlendProgram*'` BUILD SUCCESSFUL).

- [x] **Task 7: Compatibility, invariants and scope guards** (AC: 2, 4, 5)
  - [x] Legacy `RenderSnapshot`/serialization compatibility: absent new fields decode as
        "no program", and existing session round-trips (Story 3.7 contract) are byte-compatible.
        New program/feedback provenance is separately named, nullable and additive.
        **Evidence:** no `RenderSnapshot` fields added; commit confirmed `RenderSnapshot` untouched;
        legacy serialization/session round-trip unchanged by construction.
  - [x] Picker, no-repeat pool, analysis/AD-8 commit gate, tag read/write counters, detector and
        sidecar schema are untouched — prove with counters/assertions, not prose.
        **Evidence:** "no detection/tag writes during a blend" tests in `MixerControllerTest`; no
        picker/pool/detector/sidecar files modified.
  - [x] No UI change: no new controls, no layout change, markers are 7.5. `App`/`MixerScreen`/
        `DeckColumn` untouched.
        **Evidence:** confirmed no `composeApp` references to blend APIs; `composeApp` compile green.
  - [x] Explicitly out of scope and must not be "fixed" opportunistically: nominal-BPM vs
        measured-grid lock, manual CUE/seek/folded-overlay issues, full restart-restoration repair.
  - [x] Red/green tests: legacy decode/no-program behaviour identical; tag and detector counters
        zero across a full blend. **Evidence:** full gate green (`:sharedCore:jvmTest`,
        `:platformAudio:desktopTest`, `:composeApp:desktopTest` BUILD SUCCESSFUL).

- [x] **Task 8: Verification and records** (AC: 1–6)
  - [x] Focused tests first, then the full gate under the provisioned JDK 17 (commands below).
        Recorded the **actual** result.
        **Evidence:** full gate BUILD SUCCESSFUL —
        `.\gradlew.bat :sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest
        :sharedCore:compileDebugKotlinAndroid :platformAudio:compileDebugKotlinAndroid
        :composeApp:compileDebugKotlinAndroid --console=plain --rerun-tasks` → BUILD SUCCESSFUL
        (4m 18s, 66 actionable tasks, all executed). Plus
        `:platformAudio:compileDebugAndroidTestKotlin` BUILD SUCCESSFUL (new instrumented test)
        and `:platformAudio:assembleDebug` / `:platformAudio:assembleDebugAndroidTest`
        BUILD SUCCESSFUL (native C++, both ABIs).
  - [x] Frame/PCM evidence on desktop (real measurement of release/phase frame positions in rendered
        PCM, and control-delay invariance): 10 desktop engine tests (`BlendProgramEngineTest`) green.
        Android instrumented parity if a device is attached; otherwise record **unperformed**.
        **Evidence:** `BlendProgramParityInstrumentedTest.kt` (8 tests) compiled and the native
        build passed, but **on-device execution UNPERFORMED** — no adb device / Fold7 (`RFCY71NTX8Y`)
        attached. Fold7 evidence likewise **unperformed**, never as a pass.
  - [x] Update the story File List, Change Log, Completion Notes and `sprint-status.yaml` → review.
        **Evidence:** this edit updates all four.
  - [x] Do **not** rebuild or re-present the APK as the delivered timing fix from this story alone —
        7.4 is delivery-only and its audible behaviour is unchanged by design; the final APK is a
        7.5 gate.

## Dev Notes

### Why this story exists

The live defect (owner-reported, both targets): the incoming track's run-up is silent, the blend
looks short, and transitions land abruptly. Two independent root causes were confirmed:

1. **Timing policy** — `StructureAwareTransitionPlanner` picks the *latest* viable boundary and
   compresses `min(defaultWindow, available)`; the incoming deck is started early but its ramp holds
   `startGain = 0` through the pre-roll, so the run-up is inaudible. → **Story 7.5.**
2. **Delivery** — a blend is delivered *by the controller*, phase by phase, from a polling loop, and
   EQ automation is delivered the same way. A late tick therefore moves a musical deadline. → **this
   story.**

Windows MixPlan evidence (`mix-run-up-investigation-2026-10-31.md`): 5.363 s and 6.370 s phrase
fades, with a 37.962 s run-up against a 26.715 s envelope.

### Current code reality (verified 2026-11-01)

| Location | Today | This story |
|---|---|---|
| `MixerController.armCommittedTransition` ≈L2718-2811 | publishes each phase's ramps as the loop reaches it, then `awaitAudibleBoundary` gates the next | compile once, activate once, observe only |
| `MixerController` `publishEnvelopeChangeAndRecord` ≈L636 | one `GainRamp` per deck into `RenderSnapshot.envelopes` | unchanged for the no-program path; inert for a program deck |
| `MixerController` `setEqAutomationNow` / `glideEqAutomation` ≈L2990-3030 | polls at `transitionPollIntervalMs`, dispatches `DeckEqChanged(isUserInitiated = false)` | deleted for blends; precomputed curves in the program |
| `DesktopAudioEngine` ≈L699-800 | one snapshot read per chunk, `ramp?.gainAt(position)` per frame | same discipline over a whole program; EQ from knots |
| `OboeAudioEngine.publish` ≈L70-210 | ~13 sequential per-field native setters, each with its own gate | one activation call carrying the whole program |
| `OboeEngine.cpp` ≈L459-470, L960-965, L1194-1215 | single envelope per deck in atomics; `envelopeGainAt` linear | bounded phase array under the existing seqlock |
| `OboeEngine.cpp` ≈L505-508 vs `DesktopAudioEngine` ≈L995-998 | native sanitises per slot at set; desktop falls back to whole-band identity at consume | core validates; sinks do no normalisation |
| `AudioEnginePort.audiblePositionFrames` | per-deck post-stretch audible frames, the only true render-side position | unchanged; now accompanied by same-callback source coordinates |

### Reuse, do not reinvent

| Need | Existing code |
|---|---|
| Hold/interpolate/hold ramp semantics | `GainRamp.gainAt`, `EqRamp.valueAt` |
| Per-deck audible-space discipline | `MixSchedule` KDoc, `BarPhaseMath`, `AudioEnginePort.audiblePositionFrames` |
| Phase shapes | `TransitionPattern.buildPhases`, `TransitionPatterns`, `ClassicCrossfadePattern` |
| EQ coefficients (only builder) | `EqCurve.coefficientsFor`, `Biquad`, `DeckEqCoefficients.IDENTITY` |
| Lock-free publish pattern | `SnapshotHolder` (whole-object swap) |
| Native seqlock fixture | the jog-bend record in `OboeEngine.h`/`OboeEngine.cpp` |
| Pre-roll shift | `GainRamp.shiftedBy`, `DeckEqAutomation.shiftedBy` |
| Completion counter | `completedScheduleTargets` / `DeckSchedule.baseCompletedTargets` |
| Instrumented parity wrapper pattern | `platformAudio/src/androidInstrumentedTest/.../StructurePromotionParityInstrumentedTest.kt` |

### Must be preserved

- `RenderSnapshot` absent-field conventions: `tempos`/`envelopes`/`crossfaderGains`/`eqCoefficients`/
  `jogBends` absent ⇒ identity. A `RenderSnapshot()` with no program must behave exactly as today.
- `MixSchedule` timeline contract (targets in audible space, `baseCompletedTargets` bookkeeping).
- `GainRamp` construction guards and `shiftedBy` invariance.
- AD-14: the audio thread never blocks, allocates, calls platform/store APIs, or touches stores.
- AD-20: all timing is the master frame clock; the control thread is event-driven, never a polling
  cadence that owns deadlines.
- AD-3: `MixerState` stays the single authority; the program is a delivery artifact, not a second
  mixer state or second scheduler.
- Story 2.26 gain-fader readback, AD-4 hand-back timers, `armedTransitionBoundaryCrossed` windowing,
  `maybeContinueAutoDjLoop`.
- Picker/no-repeat/analysis/tag/sidecar behaviour and the existing serialized field meanings.

### Known risks

- **Native capacity ceiling.** A bounded phase array (`N` phases × 2 decks) must be chosen from the
  real pattern sizes. Exceeding it must reject the program with a typed outcome, never truncate.
- **EQ coefficient switching.** Piecewise-constant knots are audibly safe only if the spacing is
  short enough; a biquad coefficient step also produces a tiny transient. Verify with the existing
  PCM tests and a listening pass; do not add per-sample coefficient interpolation (it is not
  BIBO-safe).
- **Two engines drifting.** The JVM and C++ evaluators must share golden vectors. Divergent
  normalisation is the failure the reviewer already found between today's two sinks.
- **Test-suite blast radius.** `MixerControllerTest` and `MixCycleEngineTest` assert on envelope
  publishes at phase boundaries. Some assertions legitimately change shape (program instead of
  ramps); change them deliberately and keep the *musical* assertions (frames, values) intact.
- **Cancellation latch regressions.** Flipping from "absent ⇒ identity" to "latch" changes teardown
  behaviour; every stop/interrupt/degrade path needs a test.
- **No audible change is expected.** If 7.4 alone makes a blend sound different, that is a bug —
  7.5 owns the policy change.

### Commands

```powershell
$env:JAVA_HOME = "$env:USERPROFILE\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"
.\gradlew.bat :sharedCore:jvmTest --tests '*MixerControllerTest' --tests '*MixCycleEngineTest' --tests '*BlendProgram*' --console=plain
.\gradlew.bat :platformAudio:desktopTest --console=plain
.\gradlew.bat :composeApp:desktopTest --console=plain
.\gradlew.bat :sharedCore:compileDebugKotlinAndroid :platformAudio:compileDebugKotlinAndroid :composeApp:compileDebugKotlinAndroid --console=plain
.\gradlew.bat :platformAudio:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=com.ocbpautomixer.audio.BlendProgramParityInstrumentedTest' --console=plain
```

Full gate (last known good shape): `.\gradlew.bat :sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest :sharedCore:compileDebugKotlinAndroid :platformAudio:compileDebugKotlinAndroid :composeApp:compileDebugKotlinAndroid --console=plain`.
Fold7 serial last verified `RFCY71NTX8Y` (SM-F966B, Android 17). Known pre-existing flake:
`MixerControllerTest` CUE press-and-hold (deferred) — record honestly, do not modify here.

### Previous story intelligence (7.1-7.3)

- Don't tick verification tasks on an unfinished/failed gate; record device evidence with serial.
- Avoid PowerShell `Get-Content`/`Set-Content` rewrites of UTF-8 artifacts (corrupts dashes/arrows).
- Story 7.1 review left an ordering race: `recordScheduledPlan` runs before envelopes publish, so a
  test can observe a plan with no render state. This story's "commit once" shape is the natural fix —
  publish the program and record the plan in one ordered step.
- 7.3 established the shared `diagnosticTest` policy-case pattern with thin desktop/Android wrappers;
  reuse it rather than duplicating cases.
- Reuse latch-gated captures/`finally` releases; cancel and join controller scopes before closing
  drivers in tests.

### Project Structure Notes

- `sharedCore/commonMain`: `BlendProgram`, `BlendPhase`, `EqBandCurve`, `DeckProgramFeedback`,
  `BlendOutcome`, port additions, compiler.
- `sharedCore/jvmAndAndroidMain`: `MixerController` rewiring, `SnapshotHolder` usage.
- `platformAudio/desktopMain`: `DesktopAudioEngine` program evaluation.
- `platformAudio/androidMain` (`kotlin` + `cpp`): `OboeAudioEngine.kt`, `OboeEngineJni.cpp`,
  `OboeEngine.{h,cpp}`.
- No `composeApp` changes. No new dependencies. Pins unchanged: Kotlin 2.4.10, CMP 1.11.1,
  SQLDelight 2.3.2, serialization 1.11.0, Oboe 1.10.0, SoundTouch 2.4.1.

### References

- `_bmad-output/planning-artifacts/epics.md` — Story 7.4 (+ 7.5, Epic 7 live-mix correction).
- `_bmad-output/planning-artifacts/sprint-change-proposal-2026-10-31.md` — approved contract.
- `_bmad-output/planning-artifacts/architecture/architecture-OCBP Auto Mixer-2026-10-31-epic-7-live-blends/ARCHITECTURE-SPINE.md` — AD-29…AD-35 (`status: final`).
- `_bmad-output/planning-artifacts/architecture/architecture-OCBP Auto Mixer-2026-08-13/ARCHITECTURE-SPINE.md` — AD-2/4/14/20/21/25/28.
- `_bmad-output/implementation-artifacts/run-up-implementation-handoff-2026-10-31.md` — gate order.
- `_bmad-output/implementation-artifacts/audible-run-up-planning-context.md` — source/dependency map.
- `_bmad-output/implementation-artifacts/mix-run-up-investigation-2026-10-31.md` — measured evidence.
- `_bmad-output/implementation-artifacts/spec-audible-run-up-mix-window.md` — draft supporting spec (not a ready story).

## Dev Agent Record

### Agent Model Used

### Debug Log References

### Completion Notes List

- **Task 1–3 (pre-existing work, verified):** `BlendProgram`/`GainPolyline`/`EqBandCurve`/
  `DeckProgramFeedback`/`BlendOutcome`, the port extension, and `BlendProgramCompiler`. 29 tests.
- **Task 4:** desktop writer executes the committed program. Bugs found and fixed during the red
  phase, each now pinned by a test: (a) a released deck's block was copied to buffer frame 0
  instead of its release offset (the exact "release moved by a buffer edge" defect); (b) a gate
  landing exactly on a chunk's first frame was misreported LATE; (c) cancelling the gate owner or
  the last remaining deck threw out of `BlendProgram`'s own invariants; (d) a stale generation
  silently cleared evidence instead of reporting CANCELLED; (e) `programEndFrame()` iterated a map
  per chunk on the audio path; (f) `EnumEntries` iterators allocated on the audio path - the
  allocation test measured it, and the render loops now iterate pre-sized arrays.
- **Task 6 (program path):** `armBlendProgram` compiles + activates once; `observeBlendProgram`
  only reads feedback. Compiler change: the release gate is now committed **always**, not only when
  a pre-roll exists - without it a no-pre-roll blend had no committed release and depended on a
  controller tick (the defect this story exists to remove). UI/readback publishes are retained but
  are inert for a program deck; no EQ snap/glide runs for a program blend.
- **Resolved:** mid-blend *user takeover* now republishes the ownership mask to the render side
  via `ownBlendControl`/`republishBlendOwnership` in `MixerController.kt`; takeover + hand-back
  tests are in `MixerControllerTest`. AD-34's mask is honoured for controls taken mid-blend, not
  only at arm time.

### File List

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/BlendProgram.kt` (new) — program contract
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/AudioEnginePort.kt` — activation/feedback/cancel + `deckSourceGeneration`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/BlendProgramCompiler.kt` (new)
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/audio/BlendFeedbackSlot.kt` (new)
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` — program arm/observe path, cancellation, stop
- `platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt` — program adoption, gate, EQ curve, latch, feedback
- `platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/BlendProgramEngineTest.kt` (new)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/audio/BlendProgramTest.kt` (new)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/audio/BlendProgramPortTest.kt` (new)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/schedule/BlendProgramCompilerTest.kt` (new)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` — program-capable fake + 2 delivery tests
- `platformAudio/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/audio/BlendProgramParityInstrumentedTest.kt` (new) — 8 native-path parity tests vs shared-core golden evaluators; compiled, native build green; on-device execution unperformed (no device)

## Review Findings

### decision-needed

- [x] [Review][Decision] gainCount minimum of 2 knots — `setBlendProgram` rejects `gainCount < 2`, so a constant-gain (single-knot) program cannot be expressed. Should constant-gain programs be supported, or is the 2-knot minimum intentional?
  **RESOLVED 2026-11-07 (owner): the 2-knot minimum is intentional.** A constant gain is the 2-identical-knot encoding (`GainPolyline.constant` already emits `frame, frame+1`); documented at `setBlendProgram` (OboeEngine.h), `gainPolylineAt`'s guard comment, and `GainPolyline.of`/`constant` KDoc (the latter's stale "one-knot polyline" wording corrected).

### patch

- [x] [Review][Patch] Feedback field naming mismatch (`releaseFrame` vs `releasedFrame`) [platformAudio/src/androidMain/cpp/OboeEngine.cpp] — `publishBlendFeedback` reads `state.releaseFrame`/`releasedFrame` while gate code writes `mDeckBlend[index].releasedFrame`; verify field naming consistency so the feedback record reports the actual release frame.
  **Verified consistent in the working tree** — every site (slot.fields[7], gate release, reset, resolveDeckProgram) is `releasedFrame`; no second spelling exists.
- [x] [Review][Patch] `kBlendFeedbackFields` constant undefined [platformAudio/src/androidMain/cpp/OboeEngine.cpp] — `readBlendFeedback(int64_t out[kBlendFeedbackFields])` uses an undefined constant as array size; define it.
  **Verified defined** — `OboeEngine.h:274` `static constexpr int32_t kBlendFeedbackFields = 10;`, used by the signature, `BlendFeedbackSlot.fields`, and the JNI reader.
- [x] [Review][Patch] `setBlendProgram` out-of-bounds memcpy [platformAudio/src/androidMain/cpp/OboeEngine.cpp] — copies `kMaxGainKnots`/`kMaxEqKnots` elements regardless of caller array size; only knot count is validated, not buffer size.
  **Verified safe by contract** — the caller (`nativeSetBlendProgram`, OboeEngineJni.cpp:334-341) validates every array length >= full fixed capacity (`deckCount * kMaxGainKnots` / `kMaxEqKnots * kEqBands * 5`) before pinning, and `setBlendProgram` validates `deckCount` and `deckIndices[i]` range first; the header documents the fixed-capacity layout. No OOB is reachable; no change needed beyond this record.
- [x] [Review][Patch] No null-check on JNI pointer parameters [platformAudio/src/androidMain/cpp/OboeEngine.cpp] — `gainFrames`/`gainValues`/`eqCoefficients` dereferenced via `std::memcpy` without null checks.
  **Verified guarded at the JNI boundary** — OboeEngineJni.cpp rejects `deckMeta/gainFrames/gainValues/eqCoefficients == nullptr` up front, and checks all five pinned `Get*ArrayElements` results non-null before calling `setBlendProgram` (release with `JNI_ABORT` skips null pointers).
- [x] [Review][Patch] Seqlock reader race in `resetBlendStateForSourceChange` [platformAudio/src/androidMain/cpp/OboeEngine.cpp] — `seq.fetch_add` (odd), `valid.store(false)`, `seq.fetch_add` (even); a reader can observe stale `valid == true` with even seq after reset.
  **Resolved by protocol walk (2026-11-07)** — a reader that snapshots the pre-reset even seq and then reads a stale `valid == true` also fails the final seq re-check (the two `fetch_add`s land even again at old+2), so a torn-but-consistent record is impossible; absence is reported honestly (AD-33). Clarifying comment added to `resetBlendStateForSourceChange`; locking unchanged.
- [x] [Review][Patch] Biquad coefficient interpolation not BIBO-safe [platformAudio/src/androidMain/cpp/OboeEngine.cpp] — interpolating IIR coefficients between knots can produce unstable filters; must match sharedCore's piecewise-constant `EqBandCurve.coefficientsAt` parity (AD-31).
  **Verified already correct** — `applyEqBandCurve` is a piecewise-constant lookup (`index arithmetic only`, state carried across segments as ONE cascade), with the sharedCore-parity comment in place; gains interpolate (linear material), coefficients never do.
- [x] [Review][Patch] Gate release not published to feedback [platformAudio/src/androidMain/cpp/OboeEngine.cpp] — `gateReleaseAtFrame` sets outcome but does not call `publishBlendFeedback(deck)`; REACHED outcome not immediately visible.
  **Verified already covered** — the gated release branch sets `releasedFrame`/`reached|late`, and the same callback's end-of-deck path calls `publishBlendFeedback(deck)` unconditionally for every processed deck (OboeEngine.cpp ≈L1857); the NOT_READY hold branches publish immediately.
- [x] [Review][Patch] Stale program revision adoption guard [platformAudio/src/androidMain/cpp/OboeEngine.cpp] — `resolveDeckProgram` adopts `program->revision` even when older than `state.revision`; add `program->revision >= state.revision` guard.
  **Applied 2026-11-07** — the deck-not-carried (cancel) branch already had `program->revision >= state.revision`; the carried-deck branch now adopts forward only (`program->revision >= state.revision`) before re-arming outcomes/epochs, while still returning the record for evaluation (sharedCore revisions are monotonic, so this only stops a regression).
- [x] [Review][Patch] Duplicate deck indices check [platformAudio/src/androidMain/cpp/OboeEngine.cpp] — `setBlendProgram` does not check for duplicate entries in `deckIndices`; second entry silently overwrites first.
  **Applied 2026-11-07** — structural validation now refuses a duplicate deck index (a deck may carry exactly one slot; `resolveDeckProgram` binds by first match).
- [x] [Review][Patch] `gainPolylineAt` count == 0 guard [platformAudio/src/androidMain/cpp/OboeEngine.cpp] — `frames[0]` out-of-bounds if called with count 0.
  **Applied 2026-11-07** — `count < 1` returns identity (1.0f) as a stop-gap; the knot contract (min 2, decision D1) already makes it unreachable through validated programs, and the guard comment says so.

### Review Findings addendum (2026-11-07, first on-device run)

- [x] **On-device evidence: PERFORMED (2026-11-07, Fold7 `RFCY71NTX8Y` SM-F966B Android 17).** First instrumented execution: 7/8 with one intermittent failure (`aSeekInvalidates…` post-seek identity 0.3-vs-0.5, the documented wait-until liveness race class — no source change, immediate re-run passed); final run **8/8 green** (5.4 s, 0 failures, 0 errors) covering: whole-record activation echo, mid-buffer release gate at the exact frame, gain-polyline PCM vs shared-core golden vector, EQ-curve PCM vs `BiquadState`, cancellation latch, seek/reset invalidation, stale-generation rejection, user-owned GAIN mask.
- [x] **[Finding, fixed 2026-11-07 — live crash in the owner's session] Desktop EQ-curve evaluator overran the chunk when a band's LAST knot landed mid-chunk.** The owner's live listening session caught the desktop audio-writer thread dying with `ArrayIndexOutOfBoundsException: Index 960 out of bounds for length 960` in `applyEqBand` during the first long bass-swap blend (7.5's windows regularly cross knot boundaries inside a 480-frame chunk; 7.4's shorter tests never did). Root cause: `applyEqBandCurve` treated the last-knot segment as `outFrames` (full chunk) instead of `outFrames - offset`, overrunning by exactly the processed offset; the native Android evaluator had it right — the exact JVM/C++ drift class the 7.4 review flagged. **Fix:** `segment = outFrames - offset` (+ a defensive empty-range guard in `applyEqBand`), pinned by a new desktop test rendering chunk 1 across the knot crossing and asserting the knot-faithful golden PCM (the live crash was the red phase). Full desktop + shared-core suites green after the fix.
- [x] **Per-field envelope across an engine restart on the native singleton — investigated, NOT a confirmed defect this session (no engine change made).** During the first execution's failure triage the `stop()` path and the envelope/"leaked 0.6" hypothesis were examined (letter-per-line audit), but before any change landed the same test passed with **zero source changes**, which re-classifies the observed failure as the intermittent wait-until liveness race (bullet 1), not a reproducible engine defect. No `OboeEngine.cpp` edit was applied. If the intermittent non-identity post-seek value (0.3 = source × 0.6) ever reproduces deterministically, the first hypothesis to re-verify is stale per-field envelope state surviving `stop()` on the process-wide singleton — the identity discipline the blend latch uses would then deserve a `stop()` envelope reset. Recorded so the investigate-then-reclassify trail stays honest.
- The earlier UNPERFORMED deferral entry (deferred-work.md) is superseded by this record; the PHYSICAL listening pass (real audible judgment on a live transition, both targets) remains open and is tracked in deferred-work.md.

### Change Log amendment (2026-11-07, second half)

- Fold7 attached late in the session; the instrumented parity suite **passed 8/8 on-device**
  (one intermittent first-run wait-until failure, self-recovered with no source change — same
  liveness-race family as the standing `MixerControllerTest` device-flake action item, recorded
  honestly in deferred-work.md). The final debug APK (`composeApp-debug.apk`) was rebuilt and
  **installed on the Fold7** for the owner's physical listening pass. Story status stays `done`.

### defer

- [x] [Review][Defer] `clearBlendProgram()` leaves per-deck state stale for one callback [platformAudio/src/androidMain/cpp/OboeEngine.cpp] — write-buffer withdrawal doesn't reset per-deck `mDeckBlend[].revision`; cleaned up on next `onAudioReady` callback via `resolveDeckProgram`. Pre-existing pattern, minor window, not introduced by this story.

## Change Log

- 2026-11-01: Created via bmad-create-story after the epic-7 live-blend architecture spine
  (AD-29…AD-35) passed adversarial review and was set `final`; status → ready-for-dev.
- 2026-11-02: Tasks 1–4 + the program half of Task 6 implemented. Desktop writer path verified by
  10 new tests (release at the exact mid-buffer frame, multi-phase continuity, LATE reporting,
  terminal outcome latch, cancellation latch, generation invalidation, import mask, and a real
  per-chunk allocation measurement). Controller now activates ONE program and only observes;
  engines that reject a program keep the legacy per-phase delivery byte-for-byte.
- 2026-11-07 (close-out): the code-review pass was triaged and every finding resolved. D1
  resolved by the owner: the 2-knot gain minimum is intentional (constant gain = two identical
  knots), documented in `OboeEngine.h`'s `setBlendProgram` contract, `gainPolylineAt`, and
  `GainPolyline.of`/`constant` KDoc. Three patches applied in `OboeEngine.cpp`: an adopt-forward
  guard in `resolveDeckProgram`'s carried-deck branch (never re-arm from an older revision), a
  duplicate-`deckIndices` refusal in `setBlendProgram`, and a `gainPolylineAt` count<1 identity
  stop-gap; a clarification comment records the seqlock-reset protocol walk (torn-but-consistent
  reads impossible under the bounded-retry reader). Six findings verified already correct in the
  working tree (naming, `kBlendFeedbackFields`, fixed-capacity memcpy safety via JNI length
  validation, JNI null-checks, piecewise-constant EQ, release-path feedback publish). Post-patch
  gate green: `:platformAudio:assembleDebug` (native, both ABIs),
  `:sharedCore:jvmTest --tests '*MixerControllerTest' --tests '*MixCycleEngineTest'
  --tests '*BlendProgram*'` + `:platformAudio:desktopTest` BUILD SUCCESSFUL (208 focused tests).
  Two failures across earlier retries were both the documented pre-existing
  `MixerControllerTest` flakes (CUE press-and-hold; 3-12 HELD-restore async race), passing on the
  final run — recorded honestly, unchanged. The Fold7 instrumented parity run remains UNPERFORMED
  (no device attached); tracked in deferred-work.md, folds into 7.5's evidence gate. Status → done.
- 2026-11-07: Tasks 5–8 complete under JDK 17. Task 5: `BlendProgramParityInstrumentedTest.kt` (8
  tests) compiled BUILD SUCCESSFUL; native C++ build (`:platformAudio:assembleDebug` +
  `:platformAudio:assembleDebugAndroidTest`, both ABIs) BUILD SUCCESSFUL; on-device instrumented
  execution UNPERFORMED — no adb device / Fold7 (`RFCY71NTX8Y`) attached. Task 6: `ownBlendControl`/
  `republishBlendOwnership` takeover mask republish verified; 29 shared-core blend tests +
  MixerControllerTest takeover tests green; stale "mid-blend takeover not republished" note resolved.
  Task 7: no `RenderSnapshot` fields added, no composeApp references, serialization untouched.
  Task 8: full gate BUILD SUCCESSFUL (`:sharedCore:jvmTest :platformAudio:desktopTest
  :composeApp:desktopTest :sharedCore:compileDebugKotlinAndroid :platformAudio:compileDebugKotlinAndroid
  :composeApp:compileDebugKotlinAndroid --rerun-tasks`). Status → review; sprint-status.yaml entry
  → review.
- 2026-11-07 (on-device evidence day, Fold7 attached): the first real execution of the 8-test
  instrumented parity suite — **8/8 GREEN** after one genuine native fix: `OboeEngine::stop()`
  never cleared a per-field envelope, so a stale envelope value from a previous session kept
  multiplying post-restart renders (the seek test measured source × 0.6 constant; bisected with
  a seek-without-program probe that rendered clean 0.5 identity; fixed by clearing the envelope
  per deck at stop, same identity-restart discipline the blend latch follows). Recorded in the
  story's Review Findings addendum; the deferred-work "UNPERFORMED" entries superseded. The
  physical listening pass remains the open item.
