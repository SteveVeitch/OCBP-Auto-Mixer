---
title: 'Restore per-frame blend automation readback (gain + EQ bands) under programs'
type: 'bugfix'
created: '2026-11-09'
status: 'done'
route: 'oneshot'
review_loop_iteration: 0
baseline_commit: '188f16917c191ac5a671020287111a92c9371eb4'
context:
  - '_bmad-output/specs/spec-epic7-live-session-followups/SPEC.md'
  - '_bmad-output/specs/spec-epic7-live-session-followups/live-session-evidence-2026-11-08.md'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** During an active blend program (Story 7-4/7-5's frame-committed machinery; CAP-2, widened 2026-11-09), the UI per-deck gain readback and all three EQ band faders freeze. The per-phase readback publications were deleted: the arm-time mirror carries only `phases.first()` per deck — the incoming deck's whole audible rise animates, but the outgoing deck's phase-0 hold pins it at 1.00 while it audibly fades (owner stills, 2026-11-08) — and EQ never publishes under the program lane at all (owner 2026-11-09: "bass EQ, and presumably the other EQ controls are also not in sync"), so the automation-glow ownership display (UX-DR17/DR23) is dead with them.

**Approach:** Controller-side readback only — inside the existing blend observation loop (`MixerController.observeBlendProgram`), each tick read both decks' true render-side audible positions and evaluate the active committed `BlendProgram` for exactly the controls it still owns (`ownedControls` honored PER CONTROL and PER BAND; user-taken controls are skipped until their 3s AD-4 hand-back rejoins the committed curve), publishing through the existing readback paths: `DeckGainEnvelopeChanged` flat-hold mirrors (the program's `GainPolyline.gainAt` evaluated at the observed position — basis-free against the UI's `positionFrames` evaluation) and `DeckEqChanged` automation writes (`EqBandCurve.valueAt` at the observed position, which re-engages the per-band flag) for every band the program carries. No engine/native change, no UI code change, no `MixerState` structure change, no new panels/buttons (2026-10-31 preservation list). The arm-time mirror publishes stay untouched (2-26 tests pin them; per-tick readback supersedes their display values onward).

</frozen-after-approval>

## Implementation Notes

- Investigation (2026-11-09, verified from source): the freeze is mechanical, not environmental.
  Under the program lane, `armCommittedTransition` mirrors only `phases.first()` per deck
  (`MixerController.kt:2981–2986`) + dispatches `GainAutomationResumed`; the engine treats
  `RenderSnapshot.envelopes` as inert for a program deck and no EQ snap/glide runs (AD-31). So the
  incoming deck animated (its whole audible rise is phase 0's ramp) and the outgoing deck froze at
  its phase-0 hold (1.00→1.00) — exactly the owner stills; and bass/mid/treble never published at
  all (the arm-time EQ impulse was removed with the programs, 7-4 Task 6).
- Existing channels to reuse (no new state, no reducer/UI change): `Command.DeckGainEnvelopeChanged`
  = pure state mirror (`MixerReducer.kt:357`); `Command.DeckEqChanged(band, value,
  isUserInitiated=false)` writes the value AND engages the band's flag (`MixerReducer.kt:297–300`)
  — the glow/TalkBack channel. Gain's engaged UI reads the mirror (`DeckColumn.gainReadback`),
  never `state.gain`.
- Decisions made: (1) publish from `observeBlendProgram` per tick — the loop already paces at
  `transitionPollIntervalMs` and reads both decks' feedback; no new polling path. (2) Position
  source = `AudioEnginePort.audiblePositionFrames(deckId)` (the render-side truth the loop already
  polls for the playing deck), NOT the feedback's event-position (event-captured only). (3) Gain
  mirror shape = flat hold `GainRamp(0, 1, v, v)` evaluated from the program's `GainPolyline.gainAt`
  at the observed position — basis-free against the UI's `positionFrames` evaluation. (4) EQ writes
  = automation `DeckEqChanged` from the program's `EqBandCurve.valueAt` at the observed position.
  (5) Fail-closed: position < 0, missing program/deck, or non-finite evaluation publishes nothing.
- Design-catch during GREEN (2026-11-09): the mask bit is the USER-TAKEN bit, not the
  automation-owned bit — `DeckBlendProgram.isOwned(control)` true means the user owns that
  control/band (the engine then renders the user's snapshot value; the takeover test
  `MixerControllerTest.kt` asserts `isOwned(GAIN)` flips true on drag and the untouched deck stays
  false). The first cut of `publishBlendProgramReadback` published only behind the taken bit and
  therefore never published; RED stayed red through the corrected code — the fix inverts both
  checks (publish when NOT owned).
- Discipline to hold: per-tick publishing must NEVER call `publishEnvelopeChangeAndRecord`
  — that record is the AD-4 hand-back endpoint (`automationEnvelopes`); the takeover/hand-back
  machinery (2-26 + 7-4 variants) already dominates the per-tick channel by mask: while a control
  or band is user-taken the helper skips it (mask per control AND per band via
  `DeckBlendProgram.ownedControls`/`BlendControl.forBand`), and resume lands + releases the mask
  before `GainAutomationResumed`/`EqAutomationResumed` re-engage. A late pre-flip tick can write
  one stray mirror after a takeover — benign: engaged=false makes the UI read the user value, and
  hand-back supersedes the mirror.
- Implementation record (2026-11-09): `MixerController.observeBlendProgram` gained exactly two
  calls — `publishBlendProgramReadback(playingDeckId)` + `(freedDeckId)` right after the per-tick
  feedback reads, before the release/terminal checks — plus the new helper (next to the loop) and
  a KDoc update ("display only; it can never affect delivery"). No other file changed. Tests: four
  named `Story 7_4 CAP-2 - ...` in `MixerControllerTest` (both-deck both-phase readback convergence
  at parked positions off the program's own curves; per-control AND per-band takeover/pause/hand-back
  resumption with control independence; fail-closed on missing position evidence with held last
  truth; undriven bands untouched with a curve-flat program). Red→green: RED 4/4 failed on
  convergence timeouts; first GREEN cut had the mask polarity inverted (caught by RED staying red —
  see the design-catch above); takeover fixture needed a 1 s resume delay + a low re-park so the
  FakeClock hand-backs can't race the takeover window or outlive the program. Filtered suite green
  (4/4) before the standing battery.
- Final battery (provisioned JDK 17, 2026-11-09): `:sharedCore:jvmTest` 795 tests + `:platformAudio:
  desktopTest` 167 + `:composeApp:desktopTest` 479 — 0 failures, BUILD SUCCESSFUL 4m 2s; the three
  Android compile tasks (`:sharedCore`/`:platformAudio`/`:composeApp` `compileDebugKotlinAndroid`)
  green (only the pre-existing L611/L2897/L2898 warnings, none from this change).
- Owner live check (2026-11-09, running Windows client): "gain and EQ now move as mix progresses
  on my testing - looks good on this front" — the CAP-2 seam verified audibly on a real blend
  (this story's success signal, first leg).
- Review round 1 (Blind Hunter, 2026-11-09): 15 findings; verdicts in ↓ Review Triage Log. Patches
  applied on top of the green cut, verified re-green: (a) the AD-4 gain hand-back now lands the
  committed curve's value into the readback mirror as it releases the mask (kills the engaged-with-
  null-mirror 250 ms "1.00 then pop"); (b) the per-tick helper's fetch/evaluate/publish + both
  takeover handlers' fresh-value+mask-flip run under one `publishLock` (stray per-band writes
  impossible); (c) a deck with a latched CANCELLED feedback (seek's generation fence / stop) is
  skipped while the other deck keeps tracking; (d) KDoc truth-up (tick cadence, flat-hold shape,
  valueAt-vs-piecewise-constant visibility tolerance); (e) test hardening (flat-hold shape pinned
  to (0,1) frames, deck-2 liveness parked non-trivially, state-predicate waits for both takeovers
  and both hand-backs, all-band flag coverage, a stop-mid-blend test, a cancelled-deck gate test).
- Review STOP-RACE catch (the big one, 2026-11-09): the new stop test initially failed
  intermittently in the batch, and the mechanism was NOT the readback lane — it is a pre-existing
  arm-block race: an interrupt landing between the arm's `armBlendProgram` and its observe entry
  could be superseded by the resuming arm tail (a cancelled coroutine still executes its
  non-suspending bytecode), re-publishing the arm-time mirrors and/or `GainAutomationResumed` AFTER
  the revoke's clears, with no later tick to undo them (two observed variants: never-null mirror;
  null mirror with an engaged GAIN flag). Fixed with two cooperative checkpoints bracketing the
  arm tail (right after activation, right after the mirror/flag dispatches — never let an
  interrupted arm write past the revoke), the file's existing "interrupted arm never half-commits
  ramps" discipline. This defect predates the story (the pre-2-26 interrupt test only asserted
  `cancelledProgramDecks`) but the readback's resurrectable mirror made user-visible; now fenced
  and pinned by the stop test.
- Live session 2 (owner, Windows client ~40 min, 14 committed revisions, bass-swap + eased-crossfade,
  real 175 BPM library; console archived at `_bmad-output/test-artifacts/cap2-live-session-win-2026-11-09.log`):
  1. The readback lane worked end-to-end on real hardware (the owner's earlier confirmation).
  2. EXPOSED live and then fixed: `resumeEqAutomation`'s no-curve hand-back branch never released the
     ownership mask for a band the committed program does not drive — EVERY easing-program EQ
     takeover in the session (`rev 4/10/11/13/14` mask-taken lines, all on eased crossfades) stayed
     taken for the rest of the blend, and the branch re-lit the band flag (glow for nothing). The
     narrowed fix releases the mask inside a committed blend but PRESERVES the out-of-blend
     flag-re-light convention (pinned by the 2-7/2-26-era tests L961/975/997 — an out-of-blend
     state-lifecycle renegotiation stays deferred with finding 9's class). New test pins the fixed
     behavior (mask released + flag stays false + the user's value stands). RED evidence for this
     one is the live log (masks never handed back), not a fixture — the pre-change code shipped with
     the branch as-is.
  3. Session-ending crash (owner Stop click, `NoClassDefFoundError ... $interruptArmedTransition$2$1`)
     = OPERATIONAL, not a code defect: Gradle compiles ran DURING the live client and the
     incremental class delete/rewrite left a lazily loaded lambda class momentarily missing under
     the running JVM's classloader. Owner confirmed the app was closed by ear/hand ("I closed the
     app"). Process rule going forward: no Gradle builds while a live client is testing.

## Review Triage Log

<!-- Blind Hunter pass 1 (2026-11-09), 15 findings; every claim verified in source by the
     classifier before verdicting. Formats: verdict — finding (evidence). -->

- [medium→patch] gain hand-back engaged-with-null-mirror pop (up to one poll interval of the fader
  fail-closed to 1.00 mid-fade before the per-tick mirror resumes) — verified; fixed: the AD-4
  hand-back lands the committed curve's value into the readback mirror as it releases the mask
  (`resumeGainAutomationOntoBlendProgram`), matching the legacy path's own mirror dispatch.
- [medium→patch] per-band stray write on takeover interleave (a readback `DeckEqChanged(automation)`
  dispatch between the user's fresh value and its mask flip overwrites the value and re-lights the
  flag) — verified in `onEqChanged`'s dispatch→flip sequence; fixed: both takeover handlers' value
  dispatch + flip + the readback's fetch/evaluate/publish now serialize under `publishLock`, so the
  flip and any tick are mutually exclusive. No new public API; reentrant JDK monitors only.
- [medium→patch] revoked-program mirror/flag resurrection via a tick racing the teardown — verified
  the teardown side always holds `publishLock` (`revokeAllEnvelopes`) and `clearActiveBlendProgram`
  clears under the same lock; fixed by running the readback body under that lock (no interleaved
  half-dispatch is possible; "the revoke is always the last writer or the tick sees no program").
- [medium→patch] seek-dropped deck keeps being animated (readback publishes a curve the render no
  longer executes) — verified real (per-deck engine generation fence; the deferred 7.5 seek package
  handled markers only); fixed: a deck whose feedback latched `CANCELLED` (desktop + Android both
  publish it, engine tests pin) is skipped while the other deck keeps tracking; new test pins it.
- [low→patch-doc] title says "per-frame" but the shipped readback is per observation tick (~250 ms
  production), and the arm→first-tick window was undocumented — fixed by KDoc cadence truth-up
  (bound: one poll interval; the arm-time mirror shows the same committed first-phase shape there).
  The story title stands (owner-filed).
- [false] "no value-unchanged elision causes continuous state copies and Compose invalidations" —
  `MixerState` is a data class and the store's StateFlow dedupes unchanged states, so identical
  per-tick mirror values do not re-emit and do not invalidate Compose; the residual reducer copy
  cost (≤6 commands × ~4 Hz) is negligible against a caching layer's added staleness risk.
- [low→patch-doc] helper KDoc said "start == end" ambiguously (frames vs gains) — reworded; the
  flat-hold shape is now spelled as `GainRamp(0, 1, v, v)`.
- [low→patch-test] `readbackFollows` accepted any value-flat ramp (a user static hold also
  qualifies) — pinned to the readback's actual (0,1)-frame flat-hold shape.
- [medium→defer] EQ band flags linger engaged on stopped decks (a lit glow on a deck nothing drives
  until the next load) — verified in the reducer (stop/EOS clear only GAIN; load clears
  TEMPO+GAIN); PRE-EXISTING class with an accepted sibling defer (the TEMPO post-stop residue), a
  state-lifecycle policy decision beyond this display-sideband story's scope → recorded in
  deferred-work.md (owner decides the stop/EOS/load flag-clear sweep).
- [low→patch-test] no stop/interrupt readback coverage — added the stop-mid-blend test (which then
  exposed the arm-tail race below, root-caused and fenced with two cooperative checkpoints;
  pre-existing arm defect, preempted-by-revoke arm tails never re-published).
- [low→defer] band breadth: the per-band path is exercised only with BASS curves (no shipped
  pattern drives MID/TREBLE; a synthetic program needs a test seam) → deferred-work.md.
- [low→patch-test] test 2's deck-2 liveness wait was vacuous (arm mirror already non-null) —
  deck 2 parks at a non-trivial position before the takeover and the wait pins a curve-evaluated
  flat readback there.
- [low→patch-test] test 4 asserted only the EQ_BASS flag — all three band flags now asserted.
- [low→patch-test] test 2's hand-back sequencing relied on wall-clock budgeting (a program count
  could be satisfied by the wrong event) — takeover and hand-back waits now predicate on mask
  STATE (`isOwned(...)` + unchanged revision), never raw counts.
- [low→patch-doc] missing visibility-tolerance caveat — added ("`valueAt` is linear between
  provenance knots while the render executes piecewise-constant coefficients; the displayed band
  value may sit up to half a knot interval from the audible coefficient state", the same tolerance
  the AD-4 EQ hand-back carries).

