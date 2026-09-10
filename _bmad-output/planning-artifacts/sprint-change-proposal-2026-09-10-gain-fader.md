---
title: "Sprint Change Proposal — Per-deck gain fader revealing the mix automation (deliberate AD-21 deviation)"
date: 2026-09-10
status: approved
trigger: "User-reported (2026-09-10): during hands-free auto-mix the crossfader stays centered even though the incoming track's volume is visibly riding an envelope — the per-deck gain node AD-21 added is invisible, so the user cannot SEE or reach the automation that is shaping the mix. Project owner requested a per-deck gain control added to the mixer UI that shows the automation, and confirmed interactive AD-4 semantics + placement (vertical fader to the LEFT of the EQ cluster, double-spaced, full-size on both fold states)."
---

# Sprint Change Proposal — 2026-09-10 (Per-deck gain fader)

## 1. Issue Summary

The auto-mix volume automation is real but invisible. `A/B` crossfade/mix shaping during a
hands-free set runs on AD-21's internal per-deck gain node:

- `TransitionPlanner.planTransition` computes incoming/outgoing `GainRamp`s
  (`sharedCore/.../core/schedule/TransitionPlanner.kt`, `GainRamp.kt`), and
  `MixerController.armCommittedTransition` commits them to the render graph
  (`MixerController.kt:1277`/`:1283` via `publishEnvelopeChange` `:340`).
- The render graphs evaluate those ramps per frame — `gain = envelope · crossfaderGain`
  (`platformAudio` desktop `DesktopAudioEngine.kt` / Android `OboeEngine.cpp`).
- The crossfader control is user-only by design (`Command.CrossfaderChanged`, AD-21/UX-DR14),
  so it **sits centered** through every transition while the actual mix level lives on the
  per-deck gain envelopes.

The user has no way to see the automation (the envelope is render-side only) and no way to
take the control of a deck mid-mix except by fighting the whole transition. AD-21 explicitly
declared "no new user-facing gain knob" and `ControlId`'s KDoc excludes the gain node for the
same reason (`ControlId.kt:9-11`). The project owner has now overridden that: the per-deck
gain becomes a real, user-facing, automatable control.

## 2. Impact Analysis

### Epic impact

- **Epic 2 ("Decks & DJ Control Surface")** — currently `in-progress`. **One new story filed:
  `2-26-per-deck-gain-fader`.** The control is fundamentally a deck-surface control (FR-2.3's
  "whoever moves a control, the surface shows the result" adjacency), rendered on both fold
  states (FR-2.1/NFR-2), and its purpose is to reveal an Epic 3 mechanism — but the story is
  filed under Epic 2 because every change it makes is deck-surface/command-pipeline/UI scope.

### Artifact conflicts

- **Architecture (AD-21):** deliberate deviation, count it explicitly. AD-21's "no new
  user-facing gain knob" was a scoping decision to keep the deck surface at EQ/master/
  crossfader/tempo/jog; the owner has elected to surface the per-deck gain node. AD-21's
  *functional* rule still holds unchanged: the per-deck gain node sits between EQ and the
  mixer, automation drives it, and **the crossfader remains user-only and glow-free** — this
  story does not move automation onto the crossfader.
- **Architecture (AD-4):** the existing per-control resume pattern (user wins → 3s idle →
  automation re-engages, ramp never an instant jump) extends verbatim. The gain control gets
  its own `ControlId.GAIN` entry, own resume-timer map, and own ramp hand-back. **Resume
  semantics for gain are stronger than EQ/tempo's today:** EQ/tempo have no automation engine
  yet (resume only re-lights the glow); gain's resume *re-anchors the deck onto the live
  envelope schedule* (AD-4's arrival-time invariant applied against `GainRamp`, whose
  endpoint frame is fixed at arm time).
- **UX (UX-DR7/UX-DR14/UX-DR17/UX-DR23):** the new control reuses the EqFader visual shell +
  dual-gesture (tap-to-set / relative-drag) contract and the automation-glow, and gains a
  TalkBack label including the automation-engaged state and the live value. UX-DR10 (master
  volume, user-only) and UX-DR14 (crossfader, never glows) are untouched.
- **Session schema (Story 3.7 / 4.1, AD-5):** `DeckState` is `@Serializable`; it gains
  `gainEnvelope` (the UI-visible envelope copy) whose cell type `GainRamp` must become
  `@Serializable`, plus two control writes to existing fields. Backward-compatible (kotlinx
  defaults). `ControlId` gains `GAIN` — persisted `automationEngaged` maps from older sessions
  lack the key, so restore normalizes missing keys (`.getValue` would otherwise throw).
- **Rendering contract:** no `RenderSnapshot`/`AudioEnginePort`/render-graph changes at all —
  the user-held value is itself published as a **hold `GainRamp`** through the existing
  envelope map, and the true automation envelope is tracked controller-side for the hand-back.
  Both targets unchanged at the sample level → parity by construction (NFR-1) and zero
  platformAudio diff.

### Technical impact

- **Control surface (`sharedCore` commonMain, reducer):** new commands
  `DeckGainChanged(deckId, value, isUserInitiated)` (writes `DeckState.gain`, mode flag
  engages/disengages `automationEngaged[GAIN]`), `GainAutomationResumed(deckId)` (hand-back),
  and `DeckGainEnvelopeChanged(deckId, ramp?)` (controller→UI mirror of the true envelope +
  engaged state). NaN fail-closed to `1f` on `DeckGainChanged` (same discipline as
  `MasterVolumeChanged`, `MixerReducer.kt:20-31`). Load/stop/EOS reset `gain`, the envelope
  copy, and the flag like `DeckTrackLoaded` already resets `TEMPO` (`MixerReducer.kt:79-88`).
- **Controller (`jvmAndAndroidMain`):** a controller-side `ConcurrentHashMap` holds each deck's
  TRUE automation envelope; the arm path (`armCommittedTransition`) and revoke path
  (`revokeAllEnvelopes`, `interruptArmedTransition`) publish those and mirror them into state.
  New `onGainChanged` → dispatch user command + publish a **hold envelope** at the current
  audible frame + (re)start that deck's gain resume timer (the exact `onEqChanged` shape,
  `MixerController.kt:915-926`). On resume: compute the envelope's value at the resume ramp's
  end frame, publish `userValue → envelopeValue` ramp, then re-publish the true envelope tail
  (arrival-time invariant), and glide the state value so the fader never jumps. Arm-point rule
  (documented): a newly armed transition supersedes any still-held override on that deck
  (cancels its resume timer, re-engages the envelope) — the user is free to re-grab.
- **UI (`composeApp`):** a new deck-scoped fader composable (EqFader shell + gesture contract,
  wider inter-cluster spacing to read as separate) rendered **left of the EQ cluster** in
  `DeckColumn`, so it appears identically on both fold states through `MixerScreen`'s existing
  rows. Value = the live envelope readback (`gainEnvelope.gainAt(positionFrames)` — the same
  honest decode-ahead proxy the progress line uses) while automation drives, else the held/
  resumed value; automation glow from the flag. Wired through `MixerScreen`'s per-deck callback
  row and `App.kt` to `MixerController.onGainChanged`.
- **Parity:** all logic lands in `sharedCore` + shared `composeApp` commonMain; no
  platform branch (AD-3/AD-18), so Fold7 and Windows behave identically by construction.
- **Carry-over exclusion (discipline):** the dirty working tree from the prior season
  (`Deck.kt`, `MixCycleEngine.kt`, `MixCycleEngineTest.kt`, `DeckTest.kt`,
  `DesktopAudioEngine.kt`, `build-all.bat`) is **not** part of this story's diff.

## 3. Recommended Approach

**Selected: Direct feature addition — one Epic 2 story (`2-26-per-deck-gain-fader`).** No PRD
rework worth the ceremony: the owner's explicit override of AD-21's no-knob clause is the
decision. The control reuses three proven, shipped mechanisms verbatim (EqFader interaction,
AD-4 resume timers, envelope publish discipline), so this is a contained, medium-size story.

**Effort estimate:** Medium — one story across `Command`/`ControlId`/`MixerReducer`/
`DeckState`/`GainRamp` (core), `MixerController` (override/hand-back/arm interplay), and
`DeckColumn`/`MixerScreen`/`App` (UI).
**Risk estimate:** Low-Medium. Bounded, disclosed risks: (a) a user hold active at the exact
moment a transition completes is re-absorbed by the completion's `revokeAllEnvelopes` — an
audible snap back to identity, rare (user must be actively touching within the ~3s window at
completion), accepted for MVP and counted; (b) mid-hold transitions take over the deck on arm
(user re-grabs), documented above; (c) the fader's live readback rides `positionFrames` (the
decode-ahead proxy), so it leads the audible envelope by up to the ring margin — same accepted
proxy the progress line already uses.

## 4. Detailed Change Proposal

### 4.1 New Story `2-26-per-deck-gain-fader` (backlog, to be created via `bmad-create-story`)

**Files:**

- `sharedCore/.../core/ControlId.kt` — add `GAIN`; amend the KDoc (the "no tug-of-war on the
  gain node" rationale is superseded by owner decision).
- `sharedCore/.../core/Command.kt` — add `DeckGainChanged` (with `isUserInitiated`),
  `GainAutomationResumed`, `DeckGainEnvelopeChanged`; extend `deckIdOrNull`.
- `sharedCore/.../core/MixerReducer.kt` — the three new branches (NaN fail-closed to `1f`,
  flag writes per existing EQ/tempo pattern), load/stop/EOS gain+envelope reset, and
  `SessionRestored` normalization of missing `ControlId` entries in `automationEngaged`.
- `sharedCore/.../core/DeckState.kt` — active writer docs for `gain`; new
  `gainEnvelope: GainRamp?` field (default `null`).
- `sharedCore/.../audio/GainRamp.kt` — add `@Serializable` (now carried into `DeckState`).
- `sharedCore/.../core/MixerController.kt` — `onGainChanged`, `cancelGainResumeJobs`,
  controller-side true-envelope map, envelope-mirror dispatches wired into
  `publishEnvelopeChange`/`revokeAllEnvelopes`/`interruptArmedTransition`/`armCommittedTransition`,
  gain resume-timer cancellation on track-load/stop/arm, resume-ramp-re-anchor coroutine,
  `armedGeneration`-safe behavior on interrupt.
- `composeApp/.../DeckColumn.kt` — new gain fader composable + placement left of the EQ
  cluster double-spaced; both fold states via `MixerScreen`.
- `composeApp/.../MixerScreen.kt` + `App.kt` — per-deck `onGainChangedDeck1/2` wiring.
- Tests: `MixerReducerTest` (writes/flags/NaN fail-closed/session-restore normalization),
  `MixerControllerTest` (hold-envelope publish on drag; resume publishes ramp then true
  envelope tail; user override mid-transition; interrupt re-engages; completion revoke clears
  the mirror), a pure function for the readback math (`envelope·position → displayed gain`)
  unit-tested from `composeApp` desktopTest, TalkBack label coverage.
- `sprint-status.yaml` — `2-26-per-deck-gain-fader: backlog` under `epic-2`.

## 5. Implementation Handoff

**Scope classification: Medium** — one Epic 2 story, deliberately AD-21-deviating (owner
approved), no render-graph/platformAudio changes, sharedCore + composeApp only.

- **Immediate (this session):** apply the `sprint-status.yaml` entry, then implement
  red-green-refactor per the files/scope above, excluding the carried-over dirty-tree files
  from the diff.
- **Success criteria:** unit verification, not just compile — a held fader publishes a static
  hold envelope; an idle 3s hand-back ramps the deck back onto the live envelope (arrival-time
  exact at the ramp's end frame); a held value never reaches the reducer path as NaN (fail
  closed to unity); the fader value and TalkBack label mirror envelope vs. held state;
  load/stop/EOS/interrupt reset gain state honestly; both suites green
  (`.\gradlew.bat :sharedCore:jvmTest` then `:platformAudio:desktopTest`, JAVA_HOME
  `C:\Users\steve\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2`, never `:composeApp:check`).
- **Cross-target parity:** verified by construction (no platform branch), re-spot-checked on
  both fold states of the desktop app during the human pass; full parity confirmation awaits
  the standing 4.4 spot-check.