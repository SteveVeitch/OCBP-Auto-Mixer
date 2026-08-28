---
title: "Sprint Change Proposal — Core mixer controls and auto-DJ trigger unwired"
date: 2026-08-28
status: approved
trigger: "Manual test on Android + Windows found master volume, EQ, crossfader, and deck-to-deck automated mixing all non-functional despite being marked done across Epics 2 and 3"
---

# Sprint Change Proposal — 2026-08-28

## 1. Issue Summary

A manual test pass on both shipped targets (Android Fold7 build, Windows desktop build) found:

1. Master volume fader has no audible effect.
2. EQ (bass/mid/treble) faders have no audible effect.
3. The crossfader has no audible effect.
4. There is no way to make the app mix automatically between Deck 1 and Deck 2 — the core "auto-DJ" experience the product exists to deliver.

All four controls/behaviors are associated with stories already marked `done` (Epic 2: Stories 2.7, 2.9; Epic 3: Story 3.5). Direct code inspection (not story-file claims) confirms this is real, not a discoverability issue:

- **Master volume**: zero references to `masterVolume` in either audio engine (`DesktopAudioEngine.kt`, `OboeEngine.cpp`). The shared `AudioEnginePort.kt:25-26` doc comment states outright: *"EQ/crossfader/master volume still have NO render consumption and must not be added speculatively."*
- **EQ**: `applyEqPassthrough()` is a literal empty function on both engines (`DesktopAudioEngine.kt:683-685`, `OboeEngine.cpp:32-35`, body = `// no-op this story`). This one *was* previously flagged as a deliberate MVP scope question (`deferred-work.md:157`, from the 2026-08-17 Epic 3 kickoff correct-course) — but that "revisit as a product decision" was never actually put to the project owner. It sat as an open deferred item.
- **Crossfader**: zero references to crossfader position in either audio engine. A different, real mechanism exists (Story 3.4's per-deck transition-envelope gain, used only during automated mix transitions) but the user-facing crossfader slider never touches it.
- **Auto-DJ**: the decision engine (`MixerController.requestMixCycle`/`onSkip`, the harmonic/BPM picker, the loop-continuation hook) is real and unit-tested. But nothing in the shipped UI ever calls `onAutoDjEngagedChanged`, and the in-app Skip button is hardcoded to `onSkipDeck1 = {}` / `onSkipDeck2 = {}` (`App.kt:388,396`) despite `MixerController.onSkip()` being fully implemented since Story 3.6. **Story 3.5's own story file still shows `status: ready-for-dev` with every task unchecked and an empty Dev Agent Record — yet `sprint-status.yaml` records it `done`.** The state-layer plumbing that does exist (`autoDjEngaged` field, reducer, loop-continuation hook) was folded into an unrelated commit (`12a47ef`, "fix: mark outgoing track in no-repeat pool...") rather than delivered and closed out as Story 3.5's own verified work.

Full investigation detail (file:line evidence for every claim above) is preserved in this session's research; see Section 4 for the corrected story-level scope.

### Project-owner decisions (this session)

- **EQ**: implement real 3-band filter DSP (not accepted as control-surface-only).
- **Crossfader**: wire it to real per-deck output balance (not accepted as automation-only/inert).
- **Master volume**: confirmed must-fix.
- **Auto-DJ trigger gap**: confirmed must-fix, highest priority (this is the product's core success metric — PRD: *"a 45-minute hands-free session... with no trainwreck"* — currently undemonstrable on either target).

## 2. Impact Analysis

### Epic impact

- **Epic 2 ("Decks & DJ Control Surface") — was `done`, must reopen to `in-progress`.** Stories 2.7 (EQ/master volume) and 2.9 (crossfader) delivered the command pipeline, reducer, and UI faders correctly (bidirectional true-state genuinely holds) but never delivered the audio-side consumption FR-2.3/FR-2.4 assume. Two new stories are needed (Section 4).
- **Epic 3 ("Hands-Free Auto-Mix Engine") — was `done`, must reopen to `in-progress`.** Story 3.5 needs to be genuinely finished, not just have its status corrected. This is the epic that owns FR-4.1 ("the auto-DJ runs continuously, alternating decks without dead air") — that requirement is currently unmet on both targets.
- **Epic 4 ("Sessions, Android Auto & Parity") — no status change, but a real sequencing dependency.** Story 4.4 (cross-target parity gate, `backlog`) explicitly tests "auto-mix behavior behaves identically on both targets" — this cannot meaningfully pass while auto-mixing is unreachable from either UI. Story 4.3 (Android Auto media projection, `ready-for-dev`) does **not** strictly depend on the phone-side fix (Android Auto's Skip already reaches the real, working `onSkip()` via `MediaPlaybackService`), so it can proceed in parallel if desired, but shipping "Android Auto can skip your set" while "the phone app's own Skip button does nothing" would be an odd sequencing choice.

### Artifact conflicts

- **PRD**: no conflict with stated goals — the fixes below make the shipped app match the PRD, not deviate from it. FR-2.3's literal wording ("control surface reflects the result") is technically satisfiable without audio, but the project owner has now decided the audible behavior is required; this is a clarification, not a scope reduction.
- **Architecture**: no conflict. AD-2's render-graph chain (*"...3-band EQ → per-deck gain → mixer/crossfader → master → sink"*) and AD-21 (*"the per-deck gain node... the crossfader is a separate user-visible control"*) already reserved exactly the right places for this work — the architecture correctly anticipated these stages; they were simply never implemented past the passthrough stub. No AD changes needed.
- **UX design**: no conflict, and a genuinely useful find — `EXPERIENCE.md` already specifies the intended trigger for automated mixing (*"Pick a track to start the set."*, line 45) and that Skip applies to *"Mixer + AA"* (line 62), i.e. both surfaces, not just Android Auto. The fix below implements the UX spec as written; it does not invent new UX.
- **Sprint tracking**: `sprint-status.yaml` currently misrepresents Story 3.5 as `done`. This needs correcting regardless of anything else, independent of the fix itself.

### Technical impact

- Touches the render graph on both platforms (`DesktopAudioEngine.kt`, `OboeEngine.cpp`) — the most safety-critical, most-hardened code in the project (AD-14's lock-free audio thread discipline applies). Real DSP/gain-staging risk if rushed; must not compromise the existing 20-minute-zero-underrun bar Story 2.1 established.
- No new dependencies anticipated for master volume/crossfader (simple gain multiplies). Real 3-band EQ filtering may need a small build-spike to pin a filter design/approach that behaves identically on Kotlin (desktop) and C++/Oboe (Android) — same pattern Story 2.2 used for BPM/key detection.
- `App.kt`'s Skip wiring fix is a small, contained change (two callback bindings).
- The auto-DJ engagement trigger touches `MixerController.onTrackTap` (or an equivalent "first track goes live" hook) — needs care not to re-trigger on every subsequent track load, only the set's actual start.

## 3. Recommended Approach

**Selected: Option 1 (Direct Adjustment), scope Moderate.** No PRD/architecture rework is needed — this is "finish implementing what was already correctly designed," not a strategic pivot. Rollback (Option 2) doesn't apply (nothing to revert; functionality needs to be added, not undone). MVP-scope reduction (Option 3) was considered for EQ/crossfader specifically and explicitly declined by the project owner this session.

**Effort estimate:** Medium (EQ DSP is the largest single chunk and may warrant its own build-spike; master volume + crossfader gain-staging is mechanical; the auto-DJ trigger + Skip fix is small but must be verified against a real multi-track hands-free session, not just unit tests).
**Risk estimate:** Medium — real-time audio path changes always carry regression risk against Story 2.1's zero-underrun bar; mitigate with the existing regression suite plus a genuine on-device soak/listen test before closing each story.

## 4. Detailed Change Proposals

### 4.1 `sprint-status.yaml`

```diff
- epic-2: done
+ epic-2: in-progress
  ...
  2-17-android-instrumented-audio-regression-harness: done
+ 2-18-master-volume-and-crossfader-audio-wiring: backlog
+ 2-19-real-eq-dsp: backlog

- epic-3: done
+ epic-3: in-progress
  ...
  3-4-transition-scheduling-volume-envelope: done
- 3-5-continuous-auto-dj-loop: done
+ 3-5-continuous-auto-dj-loop: in-progress
  3-6-override-support-skip-the-pick-or-force-a-track: done
  3-7-versioned-mixerstate-mixplan-serialization-contract: done
- epic-3-retrospective: done
+ epic-3-retrospective: optional
```

New `action_items` entry (epic: 3):

> **Action:** Story 3.5 was marked `done` in sprint tracking without ever being executed — its own story file shows `status: ready-for-dev`, every task unchecked, and an empty Dev Agent Record. The state-layer plumbing that *does* exist (`autoDjEngaged` field/reducer/loop-continuation hook) landed inside an unrelated commit (`12a47ef`, a no-repeat-pool bug fix) rather than through a verified story closure. **Owner:** Amelia (Dev) / process note for whoever runs `bmad-dev-story` next. **Status:** open. **Note:** re-verify story-closure discipline — a story reaching `done` in `sprint-status.yaml` must correspond to real, verified work recorded in that story's own Dev Agent Record, never a status flip alone.

### 4.2 Story 3-5 (`3-5-continuous-auto-dj-loop.md`) — status + scope correction

```diff
- status: ready-for-dev
+ status: in-progress
```
```diff
- Status: ready-for-dev
+ Status: in-progress
```

Add to Dev Notes (new subsection, "Correction — 2026-08-28"):

> This story was previously marked `done` in sprint tracking without being executed. Reopened via `sprint-change-proposal-2026-08-28.md` after a manual test found no way to trigger automated mixing on either platform. **What is already real** (landed in commit `12a47ef`, a no-repeat-pool bug-fix commit — not this story's own delivery): `MixerState.autoDjEngaged` field, `MixerReducer`'s `AutoDjEngagedChanged` branch, `MixerController.onAutoDjEngagedChanged()`, and the loop-continuation hook at the end of `armCommittedTransition` (`MixerController.kt:998-1009`) that re-triggers `requestMixCycle` when `autoDjEngaged == true`. **What remains — this story's actual real scope now:**
> 1. Wire the moment a track starts playing on an otherwise-idle mixer (no other deck has ever played this session) to set `autoDjEngaged = true` and kick off the first `requestMixCycle` targeting the other deck — implementing `EXPERIENCE.md`'s existing UX spec, *"Pick a track to start the set."* (line 45), not inventing new UX. Decide precisely in-story: does this fire from `onTrackTap`, or a dedicated "first play" transition? Must not re-fire on every subsequent track load once a set is already running.
> 2. Fix `App.kt:388,396` — `onSkipDeck1`/`onSkipDeck2` are hardcoded to `{}` (no-ops) despite `MixerController.onSkip()` being fully implemented and tested since Story 3.6 (`55d6fc1`). `EXPERIENCE.md:62` scopes Skip to *"Mixer + AA"* — both surfaces, not just Android Auto. Wire both to `mixerController.onSkip()`.
> 3. Verify for real: a genuine, on-device, multi-transition hands-free session on **both** platforms (matching the PRD's own success metric — a real listened-to session, not just unit tests) — no track repeats until pool exhaustion, harmonically/BPM-matched picks, bar-aligned transitions, no dead air. Record what was actually observed, not what the engine's tests claim in isolation (carrying forward the lesson from Story 4.2's code review: manually-simulated or test-only evidence is not proof a user-facing behavior works).
> 4. Confirm the auto-DJ loop disengages correctly when the user manually stops both decks (already implemented — `disengageAutoDjIfBothStopped()` — verify, don't rebuild).

### 4.3 New Story 2-18 — "Master volume + crossfader real audio wiring" (backlog, to be created via `bmad-create-story`)

**Scope:** Wire `MixerState.masterVolume` and `MixerState.crossfader` to genuinely scale output samples in `DesktopAudioEngine.kt` and `OboeEngine.cpp`, at the render-graph stages AD-2 already reserved for them (*"...per-deck gain → mixer/crossfader → master → sink"*). Master volume: single final gain multiply before the sink. Crossfader: a per-deck gain law (equal-power or linear — pin the choice in-story) applied before the two decks sum, composed correctly with the already-working Story 3.4 transition-envelope gain (decide and document the exact multiply order: e.g. `sample × eqPassthrough × transitionEnvelopeGain × crossfaderGain`, summed across decks, `× masterVolume`, then clamp). Must not regress Story 2.1's zero-underrun bar or Story 3.4's transition-envelope behavior.

### 4.4 New Story 2-19 — "Real 3-band EQ DSP" (backlog, to be created via `bmad-create-story`)

**Scope:** Replace `applyEqPassthrough`'s no-op body on both engines with real bass/mid/treble filtering driven by `DeckState.eq`. Likely needs a short build-spike sub-task to pin a filter design/library approach that behaves equivalently on desktop (Kotlin) and Android (C++/Oboe native) — mirroring Story 2.2's BPM/key detection spike. Closes the `deferred-work.md:157` item as resolved (superseded by this story) rather than leaving it open indefinitely.

## 5. Implementation Handoff

**Scope classification: Moderate** — backlog reorganization (reopen 2 epics, correct one story's status/scope, add two new stories) plus real engineering work, but no PRD/architecture rework.

- **Immediate (this session, mechanical):** apply the `sprint-status.yaml` and Story 3.5 status/Dev-Notes corrections above.
- **Next (Developer agent via `bmad-create-story` + `bmad-dev-story`):**
  1. Finish Story 3.5 against its corrected scope (Section 4.2) — highest priority, this is the product's core value proposition.
  2. Create and implement Story 2-18 (master volume + crossfader).
  3. Create and implement Story 2-19 (real EQ DSP) — likely the largest single chunk; consider its own build-spike.
  4. Re-run Story 4.4 (cross-target parity gate) only after 3.5/2-18/2-19 are done, since it depends on all three being real.
- **Success criteria:** a real, on-device, hands-free multi-transition session is observed (not just claimed) on both Android and Windows, with all four controls audibly affecting output as expected.
