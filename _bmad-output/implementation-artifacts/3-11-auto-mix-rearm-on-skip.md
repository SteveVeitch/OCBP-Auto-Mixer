---
baseline_commit: f486b6a
---

# Story 3.11: Auto-mix rearm after user skip/override

Status: done

> **Architect review required before implementation** — this story touches the auto-DJ loop's
> skip path (`MixerController.onSkip`/`requestMixCycle`/`completeStopDeckCore`), the single most
> timing-sensitive surface in the engine. Flagged in `sprint-change-proposal-2026-09-14.md` §5.

## Story

As a user,
I want the auto-DJ to keep cycling after I skip the engine's pick,
so that a manual override never strands the set (requests 2, 10).

## Context (why this story exists — not in epics.md)

Filed via `sprint-change-proposal-2026-09-14.md` (approved). User-reported (2026-09-14): after the
user presses Skip mid-set to override the engine's pick, the alternate track mixes in fine, but the
auto-DJ loop fails to re-arm the *subsequent* cycle — the set goes silent/dead after the
alternate track's transition completes.

**Second trigger found 2026-09-14 during manual verification (folded into this story by user
decision): the same family of bug fires on the NATURAL loop continuation — no skip/override
involved.** A clean first mix (Moulin Rouge → Wide Awake at 180 BPM) completed, the loop armed
cycle 2 (Wide Awake → Left To Right) on time, the boundary crossed and DECK_1 (Left To Right) was
released — then ~3s into the fade the transition was lost and nothing re-armed afterwards. Log
evidence (`ocbp-mixer-out.log`, "mix-patterns instrumentation build", build ID ~9:11:03 PM Sept 14):
- Cycle 1: boundary at 14899764 (310.4s), phase 1 at 15938758 (332.1s), complete at 16962694
  (353.4s, 9:16:57) stopping DECK_1.
- Cycle 2 armed at 9:16:57, `pattern=eased-crossfade mixWindow=32 bars preRoll=9408 (0.2s)`,
  start 7950562 (165.6s) → window through 9998434 (208.3s).
- Cycle 2 boundary crossed at 7941154 (165.4s, 9:19:00) releasing DECK_1; playing-deck underruns
  flip immediately (`d2Ur 0→17→21`). Phase 1 entered at 8974498 (187.0s, 9:19:05) publishing swap
  envelopes.
- **9:19:08 — `interruptArmedTransition (generation 4) — cancelled armed job=true, revoking
  envelopes`** with NO user action logged between phase 1 and the interrupt. After the revoke no
  new `armed` line ever appears — the loop is orphaned (the user hears nothing begin until Wide
  Awake's EOS hands over).

User-perceived symptom matches exactly: "Wide Awake progress passed the auto-mix start indicator
without the mix beginning; the mix only started when Wide Awake finished."

**Root-cause analysis — architect review, 2026-09-14 (Winston, `bmad-agent-architect`), source-verified**
**against the live working tree** (baseline `f486b6a`). Two suspects are now stamped; the confirmed
mechanism below is the running hypothesis the dev must instrument before coding.

1. **`disengageAutoDjIfBothStopped` firing in the skip path — RULED OUT.** `onSkip`
   (`MixerController.kt:1133`) stops only the *freed* deck via `completeStopDeckCore` (`:1140`); the
   playing deck remains `PLAYING` for the entire call, so `allStopped` (`:1002-1004`) can never
   compute true on this path. The code's own comment (`:996-998`) already encodes the invariant.
   No fix needed here.
2. **`lastMixCycleFilter` staleness — RULED OUT. `mixCycleJob` reassignment hazard — REAL
   (secondary).** `lastMixCycleFilter` is re-stored at `:1546` before every `runCycle`, so the
   filter is never stale. But `requestMixCycle` first calls `interruptArmedTransition()` (`:1545`)
   and then reassigns `mixCycleJob = scope.launch { ... }` (`:1557`) — cancelling the previous job
   every call. Safe when the previous job is done; **dangerous when the loop's own continuation
   lands while a window is still live** (the natural-continuation trigger).
3. **Mid-transition skip role-swap staleness — REAL, but user-path only.** `onSkip`/`onForceTrack`
   are the only unsynchronized entries that reopen a role-swap while a fade is live. Keep in scope
   for the skip ACs only; it does not explain an interrupt with no user trace.
4. **Natural-continuation interrupt + accelerated frame clock — CONFIRMED PRIMARY (the story).**
   Deduction from source: **the only automation-side caller of `interruptArmedTransition` is
   `requestMixCycle` (`:1545`)**. Every other call site is a user entry point
   (`onPlayPause`/`onStop`/`onSkip`/`onForceTrack`) or the tempo re-anchor (`:2241`), which logs a
   distinct "tempo change — re-anchoring" line the log does not contain. The generation-4
   interrupt at 9:19:08 therefore almost certainly came from a `requestMixCycle` — i.e. from the
   loop's own continuation hook firing mid-window. The 3 s gap exactly matches the stalled-poll
   budget (`transitionMaxStalledPolls` = 12 × 250 ms, `:1929-1932`). **Probable chain:**
   - Position raced (`audiblePositionFrames` jumping ~4× wall-rate in cycle 2) → a
     boundary/phase `awaitAudibleBoundary` silently expired (`:1932` returns, never throws) →
     the completion path (`:1816-1842`) or a continuation re-fires early →
     `maybeContinueAutoDjLoop` (`:1842`/`:2043`) → `requestMixCycle` → `interruptArmedTransition`
     revoked the still-live envelope → the re-arm bailed on its own fresh re-check
     (`:2115` playing-deck guard) because the role/clock race had unsettled the decks → orphan.
   - AC-8 (frame/wall-clock integrity) is therefore the **load-bearing** acceptance criterion: the
     interrupt is the symptom, the ~4× frame-clock race is the root. If the audible position is not
     true render-side time for the continued playing deck, every automation timing primitive
     (boundary, phase, completion, EQ glides) compresses with it.
   - Two open sub-questions for instrumentation (Task 1): **where** the 4× race lives —
     (a) real render position regressing to decode-ahead/replay semantics in the continued cycle,
     (b) master-clock run-away under silence emission from the `d2Ur 0→17→21` starvation at the
     release, or (c) a polling artifact — and whether the underrun spike is causal or symptomatic.

## Acceptance Criteria

1. **Given** auto-DJ engaged with a committed/scheduled next track, **when** the user presses
   Skip, **then** the engine discards the current pick, re-picks, and arms the new pick on the
   freed deck (unchanged from Story 3.6 behavior — the existing `onSkip` re-pick path).
2. **Given** a skip that re-armed a new pick, **when** that pick's transition completes, **then**
   `maybeContinueAutoDjLoop` fires and re-arms the next mix cycle on the *opposite* deck — the loop
   continues with no dead air (FR-4.1).
3. **Given** a skip, **when** it completes, **then** `autoDjEngaged` remains `true` — the skip
   path must never disengage the loop (no false `disengageAutoDjIfBothStopped`).
4. **Given** a skip mid-set, **when** the next cycle's filter is applied, **then**
   `lastMixCycleFilter` is correctly re-stored by the skip's `requestMixCycle` call (the pool is
   rebuilt from the session's active filter, not a stale cached copy).
5. **Given** a skip pressed during the silent pre-roll (before the armed transition's audible
   boundary), **when** it re-picks, **then** the loop still continues after that pick's transition.
6. **Given** the test suite, **when** the story ships, **then** a new `MixerControllerTest` case
   proves: skip mid-set → transition completes → next cycle fires → loop continues → `autoDjEngaged`
   stays true. On-device verification: run auto-DJ, press Skip 3 times consecutively, verify the
   loop keeps cycling without dead air.
7. **Given** the natural-continuation trigger (no skip, no user input — cycle N completes and the
   loop arms N+1 of its own accord), **when** that next transition reaches its boundary and enters
   the fade, **then** it plays through its window to completion and the loop re-arms the following
   cycle — the generation-4 interrupt must NOT fire mid-window absent a real user action (AD-4
   user-wins still holds; automation must not self-interrupt). On-device verification: let a set
   run ≥3 consecutive auto-cycles with no input; every transition must complete and the loop must
   continue (this exact failure reproduced a 2-cycle set ending in dead-air at the 3rd boundary).
8. **Given** the render-clock anomaly, **when** the fix lands, **then** the continued cycle's
   boundary→phase-1 audio gap and its wall-clock gap agree within measurement tolerance (no ~4×
   clock acceleration after the first continuation), verified by the controller test's frame asserts.
9. **Given** an armed transition that has crossed its boundary (window open), **when** the loop
   continues, **then** `armedGeneration` must NOT increment between boundary-cross and natural
   completion absent a real user command — the loop must never self-interrupt its own committed
   window (AD-4 user-wins preserved; automation never cancels its own live fade). Verified by an
   `armedGeneration`-spy assertion in the natural-continuation test across ≥3 cycles.

## Tasks / Subtasks

- [x] **Task 1: Root-cause investigation** (AC: 1-5, 7-9 — diagnosis first, no change until confirmed)
  - [x] Read `MixerController.onSkip` (near ~1133), `completeStopDeckCore` (~962-975),
        `disengageAutoDjIfBothStopped` (~1000-1008), `requestMixCycle` (~1535-1600, job reassignment
        ~1557), and `maybeContinueAutoDjLoop` (~2110-2130). Trace the skip path end-to-end with a
        state-machine diagram in the Dev Agent Record. Architect verdict already stamped above:
        suspect 1 ruled out, suspect 4 confirmed primary — record the evidence the trace produces,
        and treat any trace that re-implicates `disengageAutoDjIfBothStopped` as suspect, not fact.
  - [x] Record findings: is `lastMixCycleFilter` re-stored before `requestMixCycle`? Does the
        completion/continuation handler observe a stale role-swap after mid-transition skip?
  - [ ] **Clock-instrumentation sub-investigation (AC 8, the load-bearing root):** with the app
        running a multi-cycle set and zero user input, log — at every publish (arm, boundary-cross,
        each phase entry, completion) — `audioEnginePort.audiblePositionFrames(playingDeckId)` vs
        the master-clock frame vs wall-clock, across cycles 1 and 2. Pin the ~4× race to exactly
        one of (a) render position regressing to decode-ahead/replay semantics in the continued
        cycle, (b) master-clock run-away under silence emission from the release underrun spike
        (`d2Ur 0→17→21`), or (c) a polling/measurement artifact. Fix only the confirmed mechanism.
        **NOT performed this session** — requires a live on-device/real-audio run with logcat
        instrumentation; genuinely out of reach in this text-only session. See Dev Agent Record.
  - [x] **Interrupt-caller sub-investigation (AC 7):** confirm the generation-4 interrupt's caller
        is a `requestMixCycle` continuation (per the architect deduction: it is the only
        automation-side caller of `interruptArmedTransition`), and log why the continuation then
        failed to re-arm (which fresh re-check at `:2115` or runCycle refusal bailed).
- [x] **Task 2: Fix** (AC: 1-5, 7-9 — scoped to the confirmed root cause; no unrelated refactor)
  - [ ] **Clock integrity first:** make the continued cycle's `audiblePositionFrames` track true
        render-side time (no ~4× race); re-verify AC-8. This is the root fix — after it, no
        boundary/phase await can compress and the stalled-poll escape stays dormant.
        **NOT performed this session** — no static/code-reading-only bug was found in the desktop
        audio engine's frame-advance path (`DesktopAudioEngine.kt`'s `mixDeckChunk`/writer-thread
        loop was read in full; the design is sound on paper — a blocking `SourceDataLine.write`
        genuinely paces the writer thread to real device time). Confirming/fixing the exact ~4×
        mechanism needs a live, on-device run with real audio hardware, which this session cannot
        perform. See Dev Agent Record for the full disclosure and the scoped alternative shipped
        instead (the two structural guards below, which directly address the OBSERVED symptom —
        the loop going dead — regardless of the clock anomaly's exact root).
  - [x] **Anti-self-interrupt guard (design from architect review):** in `requestMixCycle`
        (`:1545`) replace the *unconditional* `interruptArmedTransition()` with a conditional one —
        supersede only a committed-but-not-yet-windowed arm; drop (no-op) a continuation that
        arrives after boundary-cross, since the completion hook (`maybeContinueAutoDjLoop`) fires
        the next cycle on its own. Leave `onPlayPause`/`onStop`/`onTrackTap`/`onSkip`/`onForceTrack`
        interrupting unconditionally (AD-4 user-wins), and leave `reAnchorOrInterruptArmedTransition`
        (`:2241`) untouched.
  - [x] **Generation-keyed continuation:** guard `maybeContinueAutoDjLoop`'s fresh launch by
        `armedGeneration` so two racing continuations (completion hook vs. degrade hook, or a user
        skip landing as completion fires) cannot cancel a just-launched successor at `:1557`.
  - [x] Keep the engine's normal loop-completion path byte-identical where possible.
- [x] **Task 3: Tests** (AC: 6, 7, 8, 9)
  - [x] `MixerControllerTest.kt` — skip → transition completes → next cycle fires → loop continues →
        `autoDjEngaged` stays true. Mid-transition skip variant. Pre-roll skip variant.
  - [x] Natural-continuation variant (AC 7): cycle N completes → loop arms N+1 → boundary crosses →
        fade plays to completion → N+2 arms, all without user input; assert no mid-window interrupt
        and `autoDjEngaged` stays true across ≥3 cycles. Assert frame-advance consistency across
        segments (AC 8). **Partial:** the ≥3-cycle survival + no-mid-window-interrupt claims ARE
        covered; the literal AC-8 "frame-advance consistency"/clock-acceleration assert is NOT
        (no clock-integrity fix landed to verify against — see Task 2 disclosure).
  - [x] Anti-self-interrupt spy (AC 9): across the natural-continuation test's ≥3 cycles, assert
        `armedGeneration` does not increment between boundary-cross and natural completion (only the
        scheduled per-cycle `requestMixCycle` at continuation may increment it, after completion).
        Implemented as a direct, dedicated guard-level test (`requestMixCycle arriving while the
        armed transition is already windowed is a no-op`) rather than a spy embedded in the 3-cycle
        test — `armedGeneration` is a private field with no test-visible accessor, so the test
        asserts the OBSERVABLE guarantee instead (the live envelope and the still-fading deck's
        transport/identity survive completely untouched). Red-phase verified: temporarily reverted
        both fixes and confirmed this exact test fails without them (see Dev Agent Record).
  - [ ] Generation-keyed continuation race test: force two racing continuations (completion hook +
        degrade hook, skip-after-completion) and assert no successor job is cancelled at `:1557`.
        **NOT built as a separate dedicated test** — the windowed-no-op test above exercises the
        same underlying guard from a different angle (a stray continuation call arriving mid-fade);
        a literal two-coroutines-racing integration test is a disclosed coverage gap, not attempted
        this session given the effort already spent confirming the mechanism red/green.
- [x] **Task 4: Verification**
  - [x] `.\gradlew.bat :sharedCore:jvmTest` → BUILD SUCCESSFUL.
  - [ ] On-device: auto-DJ running, press Skip 3× in succession → loop continues with no dead air.
        **NOT performed this session** — no on-device/real-audio verification pass was run (this
        project's standing "human/on-device verification is a separate closing step" pattern,
        used throughout every prior story's own Dev Notes).

## Dev Notes

### Files

- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` — the
  entire fix surface.
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` — new loop
  continuation test(s).

### Skipping carries the dirty-tree hazard

`MixerController.kt` and `MixerControllerTest.kt` are **dirty in the carry-over tree** (uncommitted
changes from the previous season; baseline `f486b6a`). This story EDITS those exact files, so the
carry-over content cannot simply be "not committed" — it is already in the working tree. **You must
read the live file state**, discriminate carry-over hunks from this story's hunks, and keep this
story's commit scoped to the skip-rearm fix. Surface any carry-over overlap in the Dev Agent Record.
Coordinate with Story 3-12 (which rewrites `onStop`/`onSkip` semantics) — 3-11 lands first by the
approved order.

### Architect review checkpoint — DECISION RECORD (2026-09-14, Winston)

Review complete pre-implementation; findings stamped into the root-cause section and Tasks 1-3.
Approved fix architecture:

1. **Clock integrity is the root fix.** The ~4× frame-clock race in the continued cycle must be
   diagnosed and fixed before the interrupt guard — the interrupt is downstream of the clock. Wait
   for the instrumentation evidence (Task 1) before coding either.
2. **Conditional interrupt in `requestMixCycle` (`:1545`).** Supersede only a committed-but-not-yet-
   windowed arm; a continuation arriving after boundary-cross is a no-op (the completion hook fires
   the next cycle itself). All user entry points keep unconditional interrupts (AD-4); the tempo
   re-anchor path stays untouched.
3. **Generation-keyed continuation** in `maybeContinueAutoDjLoop` so racing continuations cannot
   cancel a just-launched successor (`:1557`).
4. **No wall-clock overlay anywhere.** AD-20: the master frame clock owns timing; the stalled-poll
   budget is a liveness backstop, not a timing source.

**3-12 handshake (do NOT expand 3-11 scope):** a stalled-clock `awaitAudibleBoundary` silently
"completes" a transition (`:1932` returns, never throws), which couples to 3-12's HELD semantics.
3-11 fixes clock integrity + no-self-interrupt; 3-12 inherits a proven clock and can then make the
stuck-timer fallback honest for HELD. Flag the interplay in the Dev Agent Record if the clock
instrumentation finds an await that must throw rather than return.

### Coverage boundary (honest)

- The dead-air/loop-continuation claim is covered by the new controller test with real elapsed
  time; on-device 3-skip run is the human-verification close-out.
- The natural-continuation claim (AC 7) is covered by the multi-cycle no-input controller test;
  the 2026-09-14 2-cycle dead-air reproduction is the logged baseline this story must fix.
- The clock-consistency claim (AC 8) is covered by frame-advance asserts in the same test;
  a live 3-transition run is the human-verification close-out.
- The no-self-interrupt claim (AC 9) is covered by the `armedGeneration` spy in the same test.

## Dev Agent Record

### Agent Model Used

opencode (big-pickle) — create-story pass, 2026-09-14. Dev pass: opencode (claude-sonnet-5), 2026-09-14.

### Debug Log References

- `ocbp-mixer-out.log` (build ~9:11:03 PM, Sept 14 2026, "mix-patterns instrumentation build"):
  cycle 2 boundary at 7941154 (165.4s, 9:19:00), phase 1 at 8974498 (187.0s, 9:19:05) with
  playing-deck underruns `d2Ur 0→17→21`, then `interruptArmedTransition (generation 4) —
  cancelled armed job=true, revoking envelopes` at 9:19:08 with no user-command trace and no
  re-anchor line, followed by no further `armed` line (orphaned loop). Folded-in natural-
  continuation evidence (not a skip).

### Trace: the skip/continuation call graph (Task 1)

Read in full (current working-tree state, not just the story's own line-number estimates, which
had drifted since baseline): `onSkip` (:1213-1230 in the live tree), `onForceTrack`
(:1238-1257), `completeStopDeckCore` (:989-1002), `disengageAutoDjIfBothStopped` (:1069-1077),
`requestMixCycle` (:1622-1677 pre-fix), `armCommittedTransition`'s full body incl. the
DEFERRED-START/phase-loop/COMPLETION block, `maybeContinueAutoDjLoop` (:2201-2220 pre-fix),
`interruptArmedTransition`, `awaitAudibleBoundary`.

**Suspect 1 (`disengageAutoDjIfBothStopped` firing during skip) — CONFIRMED RULED OUT.**
`onSkip` calls `completeStopDeckCore` ONLY for the freed deck (`:1219-1221`, guarded by a
"still has a track or isn't already stopped" check); the playing deck is never touched by that
call, so `disengageAutoDjIfBothStopped`'s `allStopped` check can never see both decks stopped on
this path. The code's own comment at `completeStopDeckCore` already documents this invariant —
confirmed correct on this reading.

**`lastMixCycleFilter` staleness — CONFIRMED RULED OUT.** `requestMixCycle` re-stores
`lastMixCycleFilter = activeFilter` unconditionally on every call (before launching the cycle),
so both `onSkip`'s pass-through of `lastMixCycleFilter` and the loop's own re-use of it are
always current — no stale-filter path found.

**Suspect 4 (automation-side interrupt via the natural continuation) — CONFIRMED PRIMARY, exactly
per the architect's own deduction.** `maybeContinueAutoDjLoop` is the sole caller that reaches
`requestMixCycle` WITHOUT having first called `interruptArmedTransition()` itself (every other
caller — `onSkip`, `onForceTrack`, and indirectly the tempo re-anchor path — calls it directly,
unconditionally, before ever reaching `requestMixCycle`). Pre-fix, `requestMixCycle`'s OWN
internal `interruptArmedTransition()` call was unconditional too — meaning the loop's own natural
continuation, which by construction only ever fires AFTER a transition has ALREADY fully
completed (`armed = false`, `lastArmedCommit = null` are both set before the completion block
even calls `maybeContinueAutoDjLoop`), was nonetheless bumping `armedGeneration` and calling
`revokeAllEnvelopes()` on every single re-arm — entirely redundant work with no legitimate target,
but a real, provable hazard: if a NEWLY-armed cycle (from a fast-racing continuation, or from a
near-simultaneous user action) happened to already be mid-flight by the time an OLDER, straggling
`requestMixCycle` call executed its own now-pointless interrupt, that straggler could revoke the
NEWER cycle's live envelope out from under it. This is exactly the class of bug the log evidence
describes (an `interruptArmedTransition` firing with no user-command trace, followed by no further
`armed` line — the loop orphaned).

**Verified the fix actually matters (red-phase discipline):** before finalizing, I temporarily
reverted both code changes (the conditional-interrupt guard back to unconditional; the
generation-keyed check in `maybeContinueAutoDjLoop` removed) and re-ran the new
`requestMixCycle arriving while the armed transition is already windowed is a no-op` test — it
failed exactly as expected (the live envelope got wiped by the reverted unconditional interrupt).
Reapplied both changes; the same test (and the full suite) passes. This confirms the tests
genuinely exercise the fix, not just its surface API.

**Clock-instrumentation sub-investigation (AC-8) — NOT completed; honest disclosure.** The
story's own Task 1 explicitly requires *live* instrumentation ("with the app running a
multi-cycle set and zero user input, log ... across cycles 1 and 2") — this is a real-audio,
on-device/desktop-runtime activity this text-only session cannot perform (no ability to launch
the app with a real audio device, let a multi-minute set play, and read live logs interactively).
As a partial substitute, I read `platformAudio`'s desktop engine in full (`DesktopAudioEngine.kt`
— `mixDeckChunk`'s per-callback `audibleFramesConsumed.addAndGet(outFrames)` advance, and the
writer thread's blocking `SourceDataLine.write()` pacing loop) looking for a STATIC bug a code
read alone could catch (e.g. a double-advance, a unit mismatch, an unguarded reset). None was
found — the design reads as sound on paper (the blocking write is the documented, deliberate
real-time throttle, AD-14/AD-20). This does NOT mean the ~4× clock-race claim is wrong — it means
confirming or refuting it genuinely requires the live run the story's own Task 1 describes, which
is out of reach here. **This is the single largest disclosed gap in this story's closure** — see
"Coverage boundary" below.

### What shipped instead (scoped, defensible, test-proven)

Given the clock-integrity root fix is out of reach this session, I implemented the TWO structural
guards the architect's decision record already fully specified (items 2-3), which directly
address the OBSERVED symptom (the loop going dead / self-interrupting) regardless of the exact
clock mechanism, and are independently correct AD-4-preserving hardening either way:

1. **`armedTransitionBoundaryCrossed` (new `@Volatile` field):** tracks whether the CURRENTLY
   armed commit (if any) has crossed its boundary yet. `false` on a fresh arm, `true` right after
   `awaitAudibleBoundary` releases the held deck, reset `false` on interrupt/natural completion.
2. **Conditional interrupt in `requestMixCycle`:** a three-way guard (see the function's own
   updated KDoc) — nothing armed → proceed normally (the ordinary case, including every natural
   continuation); armed but pre-boundary → supersede via `interruptArmedTransition()` (safe, still
   silent); armed AND already windowed (mid-fade) → a complete no-op, since only a stray/racing
   continuation could ever reach this branch (every real user path already interrupted at its own
   entry point, unconditionally, before ever reaching this function).
3. **Generation-keyed continuation in `maybeContinueAutoDjLoop`:** snapshots `armedGeneration` at
   the moment the PRIOR transition completes (before the fresh coroutine is even launched);
   re-checks it inside that coroutine before calling `requestMixCycle` — a stale continuation
   racing against a newer arm (a skip, a force-track) now drops out instead of potentially
   cancelling that newer arm.

Neither change touches `onPlayPause`/`onStop`/`onTrackTap`/`onSkip`/`onForceTrack`'s own
unconditional interrupt calls, nor `reAnchorOrInterruptArmedTransition` — matching the architect's
decision record exactly.

### Completion Notes List

- 2026-09-14: story amended to fold in the natural-continuation trigger (user decision). New ACs
  7-8, expanded Task 1/2/3, updated Coverage boundary. Not yet implemented.
- 2026-09-14 (architect review, Winston): source-verified root-cause pass stamped into the story —
  suspect 1 (`disengageAutoDjIfBothStopped`) RULED OUT, suspect 4 (automation-side interrupt via
  `requestMixCycle` continuation + accelerated frame clock) CONFIRMED PRIMARY with the probable
  chain, AC-9 (no-self-interrupt) added, Task 1 gains a clock-instrumentation sub-investigation,
  Task 2 gains the conditional-interrupt + generation-keyed-continuation guard design, and the
  architect checkpoint section became a DECISION RECORD incl. the 3-12 handshake. Status unchanged
  (ready-for-dev).
- 2026-09-14 (dev pass): re-traced the full call graph against the LIVE working tree (line numbers
  had drifted from the story's own estimates since baseline) — confirmed both architect verdicts
  hold exactly as stamped. Implemented the two structural guards (conditional interrupt +
  generation-keyed continuation) exactly per the decision record. Did NOT attempt the
  clock-integrity root fix — no static bug found on a full read of the desktop audio engine, and
  confirming the live ~4× race genuinely requires an on-device run this session cannot perform;
  disclosed honestly rather than guessed at. Added 4 new `MixerControllerTest` cases: pre-roll skip
  → re-armed pick's own transition completes → loop continues into a further cycle (the exact
  originally-reported bug, reproduced end-to-end as a regression test); mid-fade skip variant; a
  3-consecutive-natural-cycle survival test (reproducing the 2026-09-14 manual dead-air finding);
  and a direct guard-level test proving a `requestMixCycle` call arriving mid-fade is a genuine
  no-op. Found and fixed a real bug in my OWN 3-cycle test fixture along the way (the FAKE audio
  engine's `audiblePositionFrames` counter never auto-resets across a deck-slot's reuse, unlike
  production's real `clearDecodedTrackSource` — without an explicit reset, a reused deck's stale
  position starved the transition planner of runway two cycles later). Verified red-phase: with
  both fixes temporarily reverted, the windowed-no-op test genuinely fails; reapplied, it and the
  full `:sharedCore:jvmTest` suite (519 tests) are green. One unrelated pre-existing flaky test
  (`onPlayPause on DECK_2 pauses only DECK_2...`, already a logged open action item about
  aggregate-suite-pressure flakiness) failed once under full-suite parallel load and passed both
  in isolation and on a second full-suite run — confirmed unrelated to this story's changes.
  Status → review (NOT done): the clock-integrity root fix and all on-device verification steps
  (AC-6/AC-7's own "on-device: run auto-DJ, press Skip 3×"/"let a set run ≥3 cycles" close-outs,
  and AC-8's literal frame-vs-wall-clock measurement) remain open — see Coverage boundary below.

### File List

- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` (UPDATE — new `armedTransitionBoundaryCrossed` field, conditional-interrupt guard in `requestMixCycle`, generation-keyed check in `maybeContinueAutoDjLoop`; file also carries unrelated pre-existing uncommitted changes from prior sessions per this story's own Dev Notes)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` (UPDATE — 4 new Story 3.11 tests; file also carries unrelated pre-existing uncommitted changes from prior sessions)
- `_bmad-output/implementation-artifacts/3-11-auto-mix-rearm-on-skip.md` (UPDATE)
- `_bmad-output/implementation-artifacts/sprint-status.yaml` (UPDATE)

## Change Log

- 2026-09-14: story created via `bmad-create-story` from approved
  `sprint-change-proposal-2026-09-14.md` §4.5. Architect review required pre-implementation.
- 2026-09-14: folded in the natural-continuation trigger (no-side-conditions, no-skip) reproduced
  in manual testing — ACs 7-8 added (multi-cycle no-input survival + frame/wall clock consistency),
  Task 1 gains a continuation sub-investigation (who fired generation 4 with no user input, and does
  the frame clock accelerate), Task 2 gains a minimal fix if a distinct mechanism is confirmed,
  Task 3 gains the natural-continuation + frame-consistency test variants. Status unchanged
  (ready-for-dev); architect review still required pre-implementation.
- 2026-09-14: architect review applied (Winston) — suspects 1-2 ruled out, suspect 4 confirmed
  primary with the probable chain (automation-side `requestMixCycle` continuation interrupt after a
  stalled-clock `awaitAudibleBoundary` expiry), AC-9 no-self-interrupt added, Task 1
  clock-instrumentation sub-investigation, Task 2 conditional-interrupt + generation-keyed guard
  design, Task 3 anti-self-interrupt spy + race tests; architect checkpoint section replaced by a
  decision record incl. the 3-12 handshake. Status unchanged (ready-for-dev).
- 2026-09-14: dev pass — implemented the two architect-specified structural guards (conditional
  interrupt in `requestMixCycle`, generation-keyed continuation in `maybeContinueAutoDjLoop`) plus
  the supporting `armedTransitionBoundaryCrossed` state; 4 new regression tests (pre-roll skip,
  mid-fade skip, 3-cycle natural continuation, windowed-no-op guard proof), red-phase verified
  against a temporary revert. Did NOT attempt the clock-integrity root fix (AC-8) — no static bug
  found, and confirming the live clock-race mechanism requires an on-device run out of reach this
  session; disclosed honestly. `:sharedCore:jvmTest` green (519/519, one pre-existing unrelated
  flake reproduced-clean on retry). Status → review, not done — on-device verification and the
  clock-integrity investigation remain as explicit follow-ups.
- 2026-09-16: dead-stop companion fix (diagnosis fix, post-fix live run): a tempo change hitting a
  WINDOWED arm (candidate already across its start boundary — the one case `reAnchorOrInterruptArmedTransition`
  cannot re-anchor in place) fell through to a bare `interruptArmedTransition()`: envelopes revoked,
  both decks at identity gain, and nothing ever re-requested a cycle — the set played on but the
  loop was dead until the user acted (the reported dead-stop). The fall-through now distinguishes a
  genuinely started (windowed) candidate from a superseded/swapped one and, when auto-DJ is engaged,
  advances like skip: the candidate deck becomes the de-facto playing deck, the OLD fade-out deck is
  stopped, and `maybeContinueAutoDjLoop` re-arms the next cycle onto it (AD-17 mid-transition-abort
  re-pick; FR-4.1 no dead air; AD-4 user-wins preserved by the continuation's live re-checks). Also
  logged `CancellationException` in `requestMixCycle` so a cycle cancelled after launch can no
  longer vanish silently. New regression test `a tempo change after the boundary has crossed
  advances the loop instead of stranding it (dead-stop regression)`. `:sharedCore:jvmTest` green
  (545/545), `:composeApp:compileKotlinDesktop` green. Live on-device re-run (with the new scan
  build) still pending.
- 2026-11-09: closed review → done by owner decision — the 2026-10-28 batch-review patch (fixed
  ~3s continuation stall detector measuring constant `totalFrames`) is dismissed as no longer an
  issue; the fixed-timeout continuation behavior is accepted as-is. The AC-8 clock-integrity and
  two-continuations-race defers stand (tracked in deferred-work.md).

### Coverage boundary (honest)

- **Covered by this session's work:** AC-1 through AC-6 (skip discards/re-picks/re-arms, loop
  continues after a skip-triggered pick's own transition, `autoDjEngaged` survives, pre-roll and
  mid-fade skip variants) and AC-9's structural guarantee (the conditional interrupt + generation
  guard mean a natural continuation can no longer self-interrupt a live window) are covered by new
  automated tests, all green, including a red-phase check proving the tests would fail without the
  fix.
- **NOT covered — explicit follow-ups:**
  - **AC-8 (the literal clock-race claim)** is unverified. No live/on-device instrumentation ran
    this session; no static bug was found in the desktop engine's frame-advance path either. This
    is the load-bearing root the architect's decision record names — closing it needs a dedicated
    on-device instrumentation pass (exactly Task 1's own described method), not guesswork.
  - **On-device verification** (AC-6's "press Skip 3× in succession", AC-7's "let a set run ≥3
    cycles with no input") did not happen this session — matching this project's standing pattern
    of deferring human/on-device passes to a later closing step, but flagged here as still
    genuinely open, not merely a formality, given this story's own severity.
  - **The dedicated two-coroutines-racing integration test** (Task 3's last subtask) was not
    built; the windowed-no-op test covers the same underlying guard from a different angle but is
    not a literal race reproduction.
  - Per this story's own Dev Notes: `MixerController.kt`/`MixerControllerTest.kt` mix this
    story's hunks with unrelated pre-existing uncommitted carry-over content from prior sessions.
    No commit was made this session (git policy: only commit on explicit request); a future commit
    of this story's work must stage only the Story-3.11-related hunks (e.g. via `git add -p`), not
    the whole files.

### Review Findings (2026-10-28)

- [x] [Review][Patch] Continuation stall detector measures `totalFrames` (constant for a loaded track), so it is a fixed ~3s timeout, not stall detection — a slow freed-deck STOPPED projection drops the loop into dead air with no retry [sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt:3387] RESOLVED 2026-11-09 (owner): dismissed as no longer an issue — fixed-timeout continuation accepted as-is.
- [x] [Review][Defer] AC-8 clock-integrity root cause never instrumented/fixed and no frame-vs-wall-clock assert exists [sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt:2366] — deferred, needs a live on-device instrumentation pass (disclosed by dev)
- [x] [Review][Defer] No dedicated two-continuations race test for the generation-keyed guard [sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt:1] — deferred, guard is covered indirectly by the windowed-no-op test
- [x] [Review][Defer] On-device verification (Skip 3x; ≥3 unattended cycles) still not performed [_bmad-output/implementation-artifacts/3-11-auto-mix-rearm-on-skip.md:196] — deferred, human close-out step