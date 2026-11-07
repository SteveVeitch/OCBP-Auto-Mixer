---
title: 'Audible run-up-aware auto-mix windows'
type: 'bugfix'
created: '2026-10-31'
status: 'draft'
review_loop_iteration: 0
baseline_commit: '93f2410ba18f5bfbf4258b8e75986bd0b5f6a0d7'
context:
  - '{project-root}/AGENTS.md'
  - '{project-root}/_bmad-output/implementation-artifacts/audible-run-up-planning-context.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** Both targets can hold the incoming intro silent until its phase point, then perform a short fade inconsistent with the displayed window. Recorded Windows plans include 5.363s/6.370s fades and a 37.962s run-up paired with a 26.715s envelope.

**Approach:** Make the incoming run-up audible within the blend, extend when needed, and choose an earlier safe full-duration window before compressing. Distinguish audible blend start, steady-beat alignment and handoff; display the committed window rather than the old heuristic.

## Boundaries & Constraints

**Always:** One shared frame-based decision; first steady downbeat remains aligned when feasible. Include run-up in gain and pattern EQ timing. Preserve the outgoing trusted Mix-Out/decoded end ceiling, picker/no-repeat/analysis/tag behavior, per-control user ownership, native render discipline and the approved UI. Retain existing serialized units and legacy decoding; do not claim repair of the known production restart gap.

**Ask First:** Canonical phrase-start rule amendments, broader restart restoration, new timing-policy choices, or any need to reinterpret existing data fields.

**Never:** Fake extra runway, loop the outro, trim the intro without permission, hold the whole intro at zero gain, shrink the pool, add manual controls, or claim unperformed device/audio parity.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
| --- | --- | --- | --- |
| Short run-up | Run-up shorter than selected bars | Audible intro within the selected-duration blend; aligned steady beat | Search earlier full fits |
| Long run-up | Intro exceeds selected duration | Extend so handoff is not before steady beat | Respect the outgoing ceiling |
| Late tiny phrase | Earlier full window exists | Prefer earlier full/extended fit over latest four-bar compression | Record chosen alignment |
| No feasible runway | Required intro/window cannot fit | Recorded safe survival exit, not a false full-window promise | No invented future ceiling |
| Advanced/re-armed deck | Incoming already consumed frames or tempo changes | Preserve actual origins, consumed history and held values | No frame-zero reset/jump |
| Legacy/weak analysis | Missing optional structure or old records | Existing pool/commit behavior and legacy units preserved | Explicit fallback, no new wait |

</frozen-after-approval>

## Code Map

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/StructureAwareTransitionPlanner.kt` — scheduling owner and precedence.
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` — release, envelope publication, origins and display projection.
- `audible-run-up-planning-context.md` — exact pattern, render, persistence and marker file map; confirmed dependencies.

## Tasks & Acceptance

**Execution:**
- [ ] `_bmad-output/planning-artifacts/sprint-change-proposal-2026-10-31.md` — produce the canonical change proposal through BMad; reconcile AD-28/PRD phrase-start meanings before code.
- [ ] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/StructureAwareTransitionPlanner.kt` — accept incoming run-up/origins, select full/extended fits before compression, record truthful infeasibility.
- [ ] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/{TransitionPlanner,TransitionPatterns}.kt` — represent distinct blend/alignment/end points and scale gain/EQ phases across the audible window.
- [ ] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/AudioEnginePort.kt` and mapped platform engines — precommit bounded release/gain/EQ targets; do not execute deadlines on controller polling.
- [ ] `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` — use actual paired origins, preserve re-arm/override endpoints, classify late/stalled/EOS outcomes and publish transient marker data.
- [ ] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/MixPlan.kt` — add separately named nullable timing/provenance fields with legacy decoding, without changing existing units.
- [ ] `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/{App,MixerScreen,DeckColumn}.kt` — pass nullable committed source-frame bounds through the existing display path; no raw structure in audio state.
- [ ] `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/schedule/AudibleBlendTimingTest.kt` plus mapped controller/render/marker suites — red/green all matrix cases, curve boundaries, delivery and backward compatibility.

**Acceptance Criteria:**
- Given feasible incoming run-up, when AUTO MIX executes, then gain rises during the intro and the safe full/extended blend finishes no earlier than its steady beat.
- Given an earlier full phrase fit and a later compressed fit, when planning, then the full fit wins without violating the outgoing ceiling.
- Given committed scheduling, when rendering or projecting markers, then both consume the same blend/alignment/end decision rather than independently predicting it.
- Given late release, re-arm or user override, when frames advance, then no consumed history is repriced and no stale phase causes a gain/EQ jump.
- Given identical inputs on both targets, when tested, then timing/delivery outcomes agree; unsupported physical/audio claims remain explicitly unverified.

## Spec Change Log

## Design Notes

For a fresh track, proposed audible times: run-up `R`, selected duration `W`, alignment `A`, start `S=A−R`, duration `D=max(W,R)`, end `E=S+D≤C` (safe ceiling). At120BPM/16bars, R8s/A120s gives112–144s; R40s/A160s extends120–160s. No unrequested post-beat minimum is added. Re-armed tracks require real remaining distances/origins, not this file-head shortcut.

## Verification

- Explicitly set the provisioned JDK17 before Gradle. Run shared planner/controller/serialization, desktop/Android render-contract and Compose marker tests, then desktop suites and debug APK build.
- Capture actual release/ramp/PCM bounds on Windows and Fold7; persisted plans alone are not listening evidence.

## Readiness Gate

**Draft, not yet a development story:** Steve approved the complete live-only change proposal;
canonical PRD/AD-28/UX/epic planning updates and7.4/7.5 backlog entries are applied. The remaining
gate is the concrete bounded delivery/origin/data contract and architecture review before dedicated
Story7.4 creation/development, followed by7.5. Preserve the approved total-duration examples and
legacy units; no full restart-restoration expansion. This combined draft is supporting context,
not authorization to skip the per-story gates. No engine code has been changed.
