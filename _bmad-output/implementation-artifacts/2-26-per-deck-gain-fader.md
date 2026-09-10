---
baseline_commit: c708d62
---

# Story 2.26: Per-deck gain fader revealing the mix automation (AD-21 deviation)

Status: done

## Story

As a user,
I want a per-deck gain fader on the deck surface that shows the auto-mix volume automation — the
fader rides the live envelope while the engine drives it, and I can take the control when I want,
so that the per-deck gain node AD-21 added is no longer invisible and mixes I am not touching
read as intentional (FR-2.3's "whoever moves a control, the surface shows the result").

## Context (why this story exists — not in epics.md)

Filed as a backlog story via `sprint-change-proposal-2026-09-10-gain-fader.md`. User-reported
(2026-09-10): during hands-free auto-mix the crossfader stays centered (user-only, AD-21/UX-DR14)
even though the incoming track's volume visibly rides an envelope — the automation is real but
invisible, and the user has no way to SEE or reach it. This is a **deliberate AD-21 deviation**
(owner-approved): AD-21's "no new user-facing gain knob" is superseded, while its *functional* rule
holds unchanged — per-deck gain node between EQ and mixer, automation drives it, crossfader stays
user-only and glow-free.

Design decisions (from the proposal + this session's self-review findings):

- **Semantics match EQ/tempo exactly** (AD-4 per-control resume): user drag = absolute-hold on the
  deck; GAIN automation flag drops; after 3s idle the deck hands back onto the live envelope via a
  resume ramp that re-anchors onto the envelope's fixed endpoint frame (arrival-time invariant).
- **Hold = static render envelope**: the user-held value is published as a flat `GainRamp` through
  the existing per-deck envelope map — zero `platformAudio`/render-graph diff (NFR-1 parity by
  construction, proposal §2).
- **A user hold clears the envelope mirror** (`DeckGainChanged` isUserInitiated): the fader must
  draw the held absolute value and a stale automation ramp must never linger in state/serialize
  into a session. (Found + fixed during this session's self-review; see Dev Agent Record.)
- **Session restore normalization**: pre-GAIN sessions carry `automationEngaged` maps without the
  `GAIN` key — restore rebuilds every deck's map to full-`ControlId` (missing → false) and clears
  any persisted envelope mirror (render envelopes are never restored; the auto-DJ re-arms fresh).
  (Rediscovered + aligned this session — the pre-existing `SessionPersistenceTest` raw-equality
  assert predated the contract.)
- **Carry-over exclusion**: the dirty working tree from the prior season (`Deck.kt`,
  `MixCycleEngine.kt`, `MixCycleEngineTest.kt`, `DeckTest.kt`, `DesktopAudioEngine.kt`,
  `build-all.bat`) is **not** part of this story's diff (proposal §2, §5).

## Acceptance Criteria

1. **Given** `ControlId` (which excluded the gain node), **when** this story ships, **then** a new
   `ControlId.GAIN` exists, the KDoc's "no tug-of-war on the gain node" rationale is superseded,
   and every deck's `automationEngaged` map carries the GAIN flag (fresh-state default false,
   Story 2.5).

2. **Given** the command pipeline, **when** the gain is written, **then** three new commands exist
   and the reducer handles them with the project's established discipline:
   `DeckGainChanged(deckId, value, isUserInitiated)` writes `DeckState.gain` coerced to `[0f, 1f]`
   with **NaN fail-closed to `1f`** (same as `MasterVolumeChanged`); a user-initiated move clears
   the GAIN flag **and clears the envelope mirror**; an automation write engages the flag and
   preserves the mirror; `GainAutomationResumed(deckId)` sets GAIN flag true without touching the
   value; `DeckGainEnvelopeChanged(deckId, ramp?)` is a **pure mirror** (writes only the envelope,
   never gain or flag).

3. **Given** a loaded/stopped/end-of-stream deck, **when** the state transitions, **then**
   `DeckTrackLoaded`, `DeckStopped`, and `DeckTransportSynced` at end-of-stream each reset gain to
   identity (`1f`), clear `gainEnvelope`, **and** drop the GAIN flag (a hand-back exactly like
   TEMPO's load reset, MixerReducer precedent). `SessionRestored` normalizes every restored deck's
   `automationEngaged` to full-`ControlId` (missing → false) and clears `gainEnvelope`.

4. **Given** the controller, **when** the user drags the gain fader, **then** the drag value is
   dispatched through the pipeline and the deck's render envelope is replaced with a **static hold
   ramp anchored at the deck's audible frame** (effectively forever for a drag), the GAIN flag and
   mirror drop, and the audible position for the hold comes from `AudioEnginePort`'s per-deck
   position — the fader shows absolute deck volume immediately.

5. **Given** a user hold that went idle, **when** the resume delay elapses (default 3s), **then**
   the controller hands the deck back with AD-4's arrival-time invariant: it publishes a resume
   ramp `held → envelopeValue` landing exactly at the envelope's fixed end frame, and
   - **no live envelope** → resumes to `1f` (identity) and republishes a render ramp to identity so
     the old static hold cannot keep pinning the deck;
   - **live envelope** → waits for the audible frame to cross the resume ramp's end, then
     **re-publishes the TRUE automation envelope** (gated so a re-touch/revoke never resurrects a
     stale ramp over a new hold) and mirrors it, so the fader reads the envelope again.

6. **Given** the UI, **when** the fader renders on both fold states, **then** a gain fader sits
   left of the EQ cluster (double-spaced), full-size on the folded single-deck view, driven by a
   pure `gainReadback` (envelope value at the deck's position while GAIN engaged — the honest
   decode-ahead proxy the progress line uses — else the held/resumed `gain`), wearing the
   automation glow only while engaged, with a TalkBack label carrying role + automation-engaged
   state (UX-DR23). Wired end-to-end from `MixerScreen`'s per-deck callback row into
   `App.kt` → `MixerController.onGainChanged`.

7. **Given** the story's scope, **when** it ships, **then** there is **zero `platformAudio` diff**
   attributable to this story (the `DesktopAudioEngine.kt` working-tree changes are carry-over,
   excluded), and the carry-over files (`Deck.kt`, `MixCycleEngine.kt`, `MixCycleEngineTest.kt`,
   `DeckTest.kt`, `DesktopAudioEngine.kt`, `build-all.bat`) are not committed in this story's
   commit.

8. **Given** the verification run, **when** the suites execute with `$env:JAVA_HOME =
   "C:\Users\steve\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"`, **then**
   - `.\gradlew.bat :sharedCore:jvmTest` → BUILD SUCCESSFUL (full suite, incl. new reducer +
     controller + session-persistence gain coverage),
   - `.\gradlew.bat :platformAudio:desktopTest` → BUILD SUCCESSFUL,
   - `.\gradlew.bat :composeApp:desktopTest` → BUILD SUCCESSFUL (incl. new `GainReadbackTest`;
     `FaderTapToSetTest`'s four `DeckColumn` call sites updated for the new `onGainChanged` param),
   - **never** `:composeApp:check`.

## Tasks / Subtasks

- [x] **Task 1: Core type + command surface** (AC: 1, 2)
  - [x] `sharedCore/.../core/ControlId.kt` — add `GAIN`; amend the KDoc (AD-21 no-knob rationale superseded by owner decision, proposal §2).
  - [x] `sharedCore/.../core/Command.kt` — add `DeckGainChanged(deckId, value, isUserInitiated)`, `GainAutomationResumed(deckId)`, `DeckGainEnvelopeChanged(deckId, ramp?)`; extend `deckIdOrNull`.
  - [x] `sharedCore/.../core/DeckState.kt` — active-writer docs for `gain`; new `gainEnvelope: GainRamp?` (default `null`).
  - [x] `sharedCore/.../audio/GainRamp.kt` — `@Serializable` (now carried into `DeckState`); canonical `gainAt` semantics + `IDENTITY_GAIN` unharmed.
- [x] **Task 2: Reducer branches + reset/normalization** (AC: 2, 3)
  - [x] `MixerReducer.kt` — `DeckGainChanged` (NaN fail-closed to `1f`, coercion, flag write, **user hold clears the mirror**), `GainAutomationResumed`, `DeckGainEnvelopeChanged` (pure mirror); gain+envelope+flag resets on `DeckTrackLoaded`/`DeckStopped`/EOS; `SessionRestored` full-`ControlId` automationEngaged normalization + envelope-mirror clear.
  - [x] `MixerReducerTest.kt` — new gain coverage: user write/coerce/flag-clear + mirror-clear + other-deck isolation, NaN fail-closed, automation-flag write, `GainAutomationResumed`, mirror semantics (incl. null clear), load/stop/EOS resets, SessionRestored normalization.
- [x] **Task 3: Controller — hold, resume re-anchor, arm/revoke interplay** (AC: 4, 5)
  - [x] `MixerController.kt` — controller-side true-envelope `ConcurrentHashMap`; `onGainChanged` (dispatch + hold-envelope publish at audible frame + gain resume timer); `resumeGainAutomation` re-anchor job (to-identity **and** live-envelope branches, arrival-time exact at envelope end, mirror re-publish gated on `automationEnvelopes[deckId] == automationRamp`); envelope-mirror dispatches wired into arm/`revokeAllEnvelopes`/interrupt; resume-timer cancellation on load/stop/arm (arm supersedes a hold).
  - [x] `MixerControllerTest.kt` — 4 new tests (arm engages GAIN flag + mirrors both exact ramps; user drag publishes static hold + drops flag/mirror; 3s identity hand-back publishes to-identity render ramp; 3s re-anchor onto the live envelope + render hand-back after the audible crossing). Race hardened: armed preconditions wait on the **state** flag/mirror, not the render snapshot (the arm block publishes render envelopes before the state dispatches).
  - [x] Fixtures: `newTwoDeckController` / `newMixCycleController` accept `automationResumeDelayMs` (pass-through to `MixerController`).
- [x] **Task 4: UI — fader, readback, wiring** (AC: 6)
  - [x] `DeckColumn.kt` — gain fader composable (EqFader shell + dual-gesture contract) left of the EQ cluster, double-spaced, both fold states; pure internal `gainReadback` (envelope vs. held branch, coerce, fail-closed to `IDENTITY_GAIN` when engaged but not yet mirrored); automation glow from flag; TalkBack label role + engaged state.
  - [x] `MixerScreen.kt` — per-deck `onGainChangedDeckX` on both the folded `DeckColumn` and unfolded rows; `App.kt` — `onGainChangedDeck1/2` → `mixerController.onGainChanged(DeckId.DECK_X, value)`.
  - [x] `GainReadbackTest.kt` (new, `composeApp` desktopTest) — 5 pure tests (held when not engaged, out-of-range coercion, envelope value at position when engaged, pre-roll start-hold, engaged-without-mirror fail-closed to unity).
  - [x] `FaderTapToSetTest.kt` — add `onGainChanged = {}` to the four existing `DeckColumn` call sites (compat fix).
- [x] **Task 5: Verification** (AC: 8)
  - [x] `:sharedCore:jvmTest` → BUILD SUCCESSFUL.
  - [x] `:platformAudio:desktopTest` → BUILD SUCCESSFUL.
  - [x] `:composeApp:desktopTest` → BUILD SUCCESSFUL.
- [x] **Task 6: Bookkeeping + commit** (AC: 7)
  - [x] Story file + `sprint-status.yaml` entry; commit carrying only this story's files (carry-over tree excluded).

## Dev Notes

### Files

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/ControlId.kt` — new `GAIN`.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt` — the three commands; `DeckGainChanged` reuses the EQ/tempo `isUserInitiated` convention.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/DeckState.kt` — `gain` + `gainEnvelope`.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/GainRamp.kt` — `@Serializable`.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerReducer.kt` — 3 new branches; load/stop/EOS resets; SessionRestored normalization.
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` — hold/publish/resume-re-anchor/arm/revoke/interrupt interplay + envelope mirrors.
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerReducerTest.kt`, `MixerControllerTest.kt`, `persist/SessionPersistenceTest.kt` — coverage + restore-contract update.
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` — `GainFader` + `gainReadback`.
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt` + `App.kt` — wiring.
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/GainReadbackTest.kt` (new), `FaderTapToSetTest.kt` (compat).

### Coverage boundary (honest)

- No on-device/human-ear pass this session — the fold-state placement and glow rendering are
  verified by construction + compile + the shared UI-surface tests, following the project's
  standing pattern (human visual pass deferred to the next batch parity spot-check, per prior
  stories).
- The controller resume math is covered by the 4 new `MixerControllerTest` cases with real elapsed
  time (`automationResumeDelayMs` shrunk for speed); the render-side behavior is asserted on the
  engine port publish (lastPublishedSnapshot envelopes) — the actual audio sample path is uint
  regression-covered already.

### Self-review findings closed this session (adversarial, pre-commit)

- **Race in armed-controller preconditions** — the arm block publishes RENDER envelopes before the
  STATE mirror/flag dispatches; waiting only on the render snapshot could observe the state before
  the flag dispatch. Fixed all three armed tests to wait on the state flag+mirror.
- **Stale envelope mirror after a user hold** — `DeckGainChanged` (user) left the armed automation
  ramp in `gainEnvelope`; the fader would have read a dead ramp if it ever went engaged again, and
  the value could serialize into a session. Fixed in the reducer (user hold → mirror null) +
  covered in `MixerReducerTest`.
- **`SessionPersistenceTest` raw-equality assert** — predated the restore-normalization contract;
  the expected state now models the normalized deck (`automationEngaged` full-`ControlId`,
  GAIN=false).
- **EOS gate** — the EOS reset only runs with a loaded track (`nowPlayingTrackId != null`); the
  new EOS test was missing the load step and was asserting a reset that cannot apply.
- **`GrainRamp`/float exactness** — `gainAt` mid-ramp is not bit-equal to the `0.7f` literal;
  `GainReadbackTest` asserts with the double-tolerance overload.

## Dev Agent Record

### Agent Model Used

opencode (big-pickle) — dev-story pass, 2026-09-10.

### Debug Log References

- `.\gradlew.bat :sharedCore:jvmTest` → BUILD SUCCESSFUL (full suite, after fixing the 4 red tests:
  DeckStopped/EOS GAIN-flag reset, SessionRestored normalization expectation, armed-test race).
- `.\gradlew.bat :platformAudio:desktopTest` → BUILD SUCCESSFUL.
- `.\gradlew.bat :composeApp:desktopTest` → BUILD SUCCESSFUL (after `FaderTapToSetTest` comp.
  fixes + the `GainReadbackTest` float-tolerance fix).
- Never ran `:composeApp:check`.

### Completion Notes List

- Implemented the full 2.26 scope per the sprint-change-proposal: `ControlId.GAIN`, the three
  commands, reducer branches + hand-back resets, controller hold/envelope/resume-re-anchor with
  arrival-time invariant, UI fader + readback + wiring. Zero `platformAudio` diff attributable to
  this story.
- The user-approved finish-up path (bookkeeping + commit) closed the story to **review** — an
  independent `bmad-code-review` pass over this story's own commit is the recorded next step to
  close it to `done` (project workflow: dev → review → code review).

### File List

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/ControlId.kt` (UPDATE)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt` (UPDATE)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/DeckState.kt` (UPDATE)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/GainRamp.kt` (UPDATE)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerReducer.kt` (UPDATE)
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` (UPDATE)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerReducerTest.kt` (UPDATE)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` (UPDATE)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/persist/SessionPersistenceTest.kt` (UPDATE)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` (UPDATE)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt` (UPDATE)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` (UPDATE)
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/GainReadbackTest.kt` (NEW)
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/FaderTapToSetTest.kt` (UPDATE)
- `_bmad-output/planning-artifacts/sprint-change-proposal-2026-09-10-gain-fader.md` (NEW)
- `_bmad-output/implementation-artifacts/2-26-per-deck-gain-fader.md` (NEW)
- `_bmad-output/implementation-artifacts/sprint-status.yaml` (UPDATE)

## Change Log

- 2026-09-10: story created + implemented + self-reviewed + verification green; closed to review.
- 2026-09-10: `bmad-code-review` full pass over commit `e5e0414` — 8 patch findings applied (resume-vs-arm clobber closed by atomic publish+record under the publish lock, glide paced + glow/mirror re-engage only after the audible crossing, stalled-clock swap guard, NaN fail-closed hold, revoke cancels gain resume jobs, SessionRestored forces GAIN=false, sprint-status YAML indent fix, gain fader gesture tests) + 1 defer appended to `deferred-work.md`; all three suites re-verified green; closed to done.

## Review Findings

Review pass: `bmad-code-review` full, commit `e5e0414`, 2026-09-10. Diff source `git diff c708d62 e5e0414`.

- [x] [Review][Patch] Resume-in-flight clobber — a stale gain-resume burst (publish/glide/flag/mirror) can land over a concurrently committed arm or revoke: the arm writes `automationEnvelopes` and the resume publishes/glides/mirrors are not mutually guarded, so the deck can be pinned to a stale envelope or the flag/mirror wiped. [MixerController.kt:1174-1230]
- [x] [Review][Patch] Glide not paced + flag/mirror dispatched before the audible crossing — the fader shows the true envelope while the render still rides the resume ramp (visible mismatch, AD-3). [MixerController.kt:1194-1208]
- [x] [Review][Patch] Resume re-publish lacks the stalled-clock budget guard — when the audible frame never crosses the resume window's end, the true-envelope re-publish snaps mid-window. [MixerController.kt:1207-1208]
- [x] [Review][Patch] `publishHoldEnvelope` does not fail-closed on NaN — a `GainRamp` require would throw on a non-finite drag value. [MixerController.kt:1141-1146]
- [x] [Review][Patch] `revokeAllEnvelopes` does not cancel the deck's gain resume job — a freed deck's stale resume timer can publish over a later fresh hold. [MixerController.kt:1660-1681]
- [x] [Review][Patch] `SessionRestored` preserves a persisted GAIN=true with no restoreable envelope — the glow can light on nothing after restore. [MixerReducer.kt:43-67]
- [x] [Review][Patch] sprint-status.yaml — the `2-25-sync-bpm-numeral-size-parity` entry lost its 2-space indent, breaking the YAML nesting of the map. [sprint-status.yaml:138]
- [x] [Review][Patch] The gain fader's tap-to-set / drag gesture contract has no automated coverage. [DeckColumn.kt gain fader / FaderTapToSetTest.kt]
- [x] [Review][Defer] Restored mid-hold gain silently dropped on reconnect / state-flag desync when reconnect fails — deferred, pre-existing edge. [MixerController.kt]