---
baseline_commit: f486b6a
---

# Story 3.12: Transport semantics rework — stop/pause/held states

Status: done

> **Architect review required before implementation.** This story rewrites the transport
> state semantics at the core (`DeckTransportState.HELD`, stop vs pause edge cases, resume
> schedule snap) — the AD-4 (resume timers / no instant jumps), AD-5 (epoch re-anchor / progress
> semantics), AD-17 (Android Auto projection parity), and AD-20 (frame-position scheduling)
> invariants are all implicated. Three open decisions are flagged below for owner + architect
> resolution at implementation time. Filed from `sprint-change-proposal-2026-09-14.md` §4.6.

## Story

As a user,
I want transport semantics that reflect what a DJ actually means — pause, stop, and "hold until
the beat resumes" — without corrupting the schedule or the auto-DJ loop (requests 2, 10, 13).

## Context (why this story exists — not in epics.md)

Filed via `sprint-change-proposal-2026-09-14.md` (approved). User-reported (2026-09-14):

- Request 2 / Request 10: with auto-DJ engaged, pressing Stop (or the car's Stop) currently kills
  the playing track's loop; pressing Play then does not cleanly resume. The stop path isn't part of
  the "same command pipeline" promise that the notification/car commands make (AD-17), and currently
  Stop tears down deck state rather than pausing resumably.
- Request 13: the current `DeckTransportState` has only `PLAYING | PAUSED | STOPPED`. There is no way
  to express "still in a mix but waiting at a boundary" — a state that exists in real DJ decks
  (pause → wait for beat → resume at the bar). A `HELD` state is proposed so the render graph can
  keep the deck warmed (decode-ahead ring position preserved) while the control thread waits for the
  next bar boundary of the playing pattern.
- The `deferred-work.md` ledger carries a related pre-roll skip/stop/force "gain-pop" item that this
  story's envelope-abort semantics must not regress.

Standing pre-existing facts (re-confirmed 2026-09-14): `MixerController.onPlayPause` (~line 906)
handles the play/pause toggle; `onSkip` (~1133) → `completeStopDeckCore` (~962);
`mixCycleJob` reassigned at ~1557 in `requestMixCycle` (1557); `MixerState.resolveSharedTransportDeck`
is at line 86. The cheap car/notification "Stop = pause (resumable)" semantics (UX-DR21) should act
on the **resolved shared transport deck** exactly like Play/Pause, never tear the deck down.

## Acceptance Criteria

1. **Given** a `DeckTransportState` enum, **when** it is extended, **then** it has four states:
   `PLAYING`, `PAUSED`, `HELD`, `STOPPED`. (Decision A: wake via a real `HELD` enum member — the
   recommended option — rather than a PAUSED+held-flag shim. This must be resolved by the architect
   before impl; the alternative is `PAUSED` + a new `MixerState.held: Boolean`.) Both options are
   equivalent for the switch sites in `Deck.kt` / `MixerReducer.kt`, but the enum member keeps the
   state transition table explicit. `resolveSharedTransportDeck` (~line 86) maps STOPPED | PAUSED |
   HELD to the "non-playing" deck the same way it maps the current pair.
2. **Given** a deck in `HELD` (automation suspended the deck at a boundary), **when** the next bar
   boundary of the playing pattern arrives, **then** the deck resumes to `PLAYING` and its
   resume schedule snaps to that next bar boundary (never the original absolute frame) (AD-20).
3. **Given** a user Stop on the resolved deck, **when** it lands in the pipeline, **then** it acts
   as Pause (resumable) and the notification/car Stop button drives the identical command path as
   the screen Stop (AD-17). **Never** does a Stop-first action tear down the deck state that Pause
   doesn't already (i.e. the deck remains restorable: decode-ahead position, `positionFrames`,
   `beatsElapsed` retained).
4. **Given** a notification/AA "pause" action, **when** it fires, **then** it is the same
   `Command.DeckPlayPause` (or new `DeckPause`) flow as the on-screen Pause, and the notification
   label reads "Paused" (not "Stopped") when the deck is PAUSED/HELD — `EXPERIENCE.md` UX-DR25 微copy
   ("Mix resumed.") stays intact on resume.
5. **Given** the pre-roll skip/stop/force path from `deferred-work.md`, **when** 3-12 lands, **then**
   no gain-pop regression is introduced — the envelope-abort and resume-timer behavior remains byte-
   compatible where 3-11's skip-rearm fix already landed.
6. **Given** the verification run, **when** the suites execute with
   `$env:JAVA_HOME = "C:\Users\steve\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"`, **then**
   `.\gradlew.bat :sharedCore:jvmTest` → BUILD SUCCESSFUL and `.\gradlew.bat :composeApp:desktopTest`
   → BUILD SUCCESSFUL (transport-semantics tests for HELD/Paused/Stop→Pause-resumable added to
   `MixerReducerTest`; never `:composeApp:check`).

## Tasks / Subtasks

- [x] **Task 1: Architect review + decisions** (AC: 1, 2, 4)
  - [x] Resolve Decision A (`DeckTransportState.HELD` enum member vs PAUSED+flag).
  - [x] Resolve Decision B: resume schedule snap — when a HELD deck resumes, is it at the next bar
        boundary of the playing pattern (recommended) or the original schedule frame? Verify against
        AD-5's epoch-re-anchor story (Story 3.7 frozen schema) — the schema must not need rev to
        carry HELD.
  - [x] Resolve Decision C: notification labeling — confirm "Paused" for PAUSED/HELD and "Stopped"
        only for STOPPED; update `EXPERIENCE.md` UX-DR25 microcopy mapping if the current list lacks
        a "held" label. Record the decisions in the Dev Agent Record.
- [x] **Task 2: State machine** (AC: 1, 2, 3, 4)
  - [x] `DeckTransportState` — add `HELD` (or PAUSED+held flag per Decision A).
  - [x] `MixerState.resolveSharedTransportDeck` (~line 86) — include PAUSED/HELD in the non-playing
        deck computation; keep STOPPED semantics.
  - [x] `MixerReducer` / `MixerController.onPlayPause` (~906) and the skip path — map Pause/Stop/
        Resume transitions to the four states; retain decode-ahead ring + `positionFrames` +
        `beatsElapsed` on Pause/Stop (never null them).
  - [x] On resume: schedule snap to next bar boundary (Decision B) — consume `AudioEnginePort`
        audible position through the frame-position target mechanism (Story 3.2) so the resume lands
        on a beat, not mid-bar (AD-20).
- [x] **Task 3: Notification + AA wording** (AC: 3, 4)
  - [x] Map the media-notification/AA Stop button to the Pause command (resumable) and label
        PAUSED/HELD as "Paused"; only a genuine STOPPED shows "Stopped" (AD-17; UX-DR21 "stop =
        pause (resumable)").
- [x] **Task 4: No-gain-pop / deferred-work regression guard** (AC: 5)
  - [x] Confirm the `deferred-work.md` pre-roll gain-pop item's affected files (likely `Deck.kt`
        and `MixerReducer.kt`) still behave after this story — add/adjust a regression test that the
        envelope-abort path does not emit a gain spike.
- [x] **Task 5: Tests + verification** (AC: 6)
  - [x] `MixerReducerTest.kt` — HELD transition, Stop→Pause-resumable (deck state retained), resume
        snap regression, notification-label mapping.
  - [x] `.\gradlew.bat :sharedCore:jvmTest` → BUILD SUCCESSFUL.
  - [x] `.\gradlew.bat :composeApp:desktopTest` → BUILD SUCCESSFUL.

## Dev Notes

### Files

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/DeckTransportState.kt` — HELD
  addition (or the PAUSED+held-flag alternative).
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerState.kt` — `resolveSharedTransportDeck` (line 86)
  mapping update.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerReducer.kt` — transport
  transitions.
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` —
  `onPlayPause` (~906), stop/skip paths (onSkip ~1133, completeStopDeckCore ~962), resume-snap logic.
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/Deck.kt` — switch sites for
  HELD vs PAUSED.
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerReducerTest.kt` — new transport tests.
- Notification/AA projection files (per `App.kt` / Media3 service wiring) — button mapping + labels.
- `_bmad-output/implementation-artifacts/deferred-work.md` — regression ledger item.

### Dependency on Story 3.11 (approved order dependency)

3-12 **lands after** 3-11 (`3-11-auto-mix-rearm-on-skip`). 3-11 fixes the skip-rearm loop in
`MixerController.kt`; 3-12 then rewrites the same file's transport semantics. Coordination is
required: apply 3-12's changes on top of 3-11's committed result.

### Skipping carries the dirty-tree hazard

`MixerController.kt`, `MixerReducer`-adjacent core files, and `MixerControllerTest.kt` are dirty in
the carry-over tree (uncommitted changes from the previous season; baseline `f486b6a`). Read the
**live working-tree state** (not the baseline commit) before editing; discriminate carry-over hunks
from this story's hunks; keep this story's commit scoped to transport semantics. Any overlap with
carry-over content must be surfaced in the Dev Agent Record, as in 3-11.

### Coverage boundary (honest)

- The resume-snap-onto-next-bar and HELD→PLAYING scheduling claims are covered by reducer/controller
  tests with real elapsed time; the notification/"Paused" wording is verified by plain label-mapping
  tests + compile. No on-device/human-ear pass in this story (deferred to the batch parity
  spot-check).

## Dev Agent Record

### Architect Decision Record (2026-09-14, Winston — `bmad-agent-architect`)

Review complete pre-implementation; all three open decisions resolved against the live working
tree (baseline `f486b6a`). Task 1's Checklist items A/B/C are answered here; the dev compiles
against this record — do not re-open the decisions without a sprint-change proposal.

**Decision A — `HELD` is a real enum member AND a real `Deck.transportState` value.** Not
PAUSED+flag. The armed candidate is already called "held" everywhere it exists (it is encoded
as STOPPED+`primed` today — `Deck.prime()` at `Deck.kt:248`); promoting it to a state removes
the STOPPED overloading and keeps the 200 ms `DeckTransportSynced` mirror the single projection
path (AD-3). `primed` folds into HELD: `prime()` → HELD, `play()` → PLAYING, `pause()` → PAUSED,
`stop()` → STOPPED; `isAtEndOfStream` (`decoder == null && STOPPED`) stays correct; decode-ahead
runs on `PLAYING || HELD` (`Deck.kt:369`); prefill still never advances `positionFrames`; a HELD
deck hitting natural EOS during the hold sets STOPPED exactly as today.

**Decision B — resume schedule snaps to the next bar boundary of the playing pattern.** Target
re-derived at resume time from master clock + committed tempo + `AudioEnginePort
.audiblePositionFrames` through Story 3.2's frame-position target mechanism — never the
arm-time absolute frame (AD-20/AD-5). Fallback: zero PLAYING decks or no committed grid ⇒ no
snap target ⇒ immediate resume from the retained position (AC3; never fabricate a boundary on a
dead pattern). Schema verified: additive enum member ⇒ `schemaVersion` stays 1 and the frozen
Story 3.7 contract needs **no rev** — new app reads old snapshots fine; old app reading a HELD
payload falls back via `deserializeOrFallback` (both targets ship together, acceptable).

**Decision C — media/AA labeling.** `HELD → MediaSessionProjection.TransportState.PAUSED`
(`MediaSessionProjection.kt:54`) so `PlaybackStateCompat` reports paused/"Paused" for PAUSED and
HELD, "Stopped" only for STOPPED. `hasResumableSession()` (`MediaPlaybackService.kt:178`)
becomes PLAYING|PAUSED|HELD; `SessionCallback.onPlay` (:471) matches PAUSED|HELD;
`SessionCallback.onStop` (:493) iterates PLAYING|PAUSED|HELD (its call stays `controller.onStop`,
which this story redefines as pause). No Voice & Tone microcopy row needed (HELD is never a
spoken verb; "Mix resumed." — UX-DR25 — covers resume). A State Patterns row "Held at boundary"
is added to `EXPERIENCE.md` (approved by owner).

**Restore normalization (owner-approved 2026-09-14):** a persisted HELD deck collapses to
**PAUSED** on restore via `SessionEpochMapper.applyEpochReanchor` — the warm ring is
unrecoverable after process death (same class as the non-restored `gainEnvelope` precedent);
`reconnectRestoredDecks` (`MixerController.kt:648`) then re-links it loaded-but-silent without
autoplay.

**Implementation rules (Task 2/4, binding):**
1. Stop = Pause (resumable): user/car/notification Stop on the resolved deck pauses and retains
   decode-ahead ring + `positionFrames` + `beatsElapsed` (AC3). Genuine teardown survives only
   on the AA "New set" / deck-empty path. **Stop mid-transition still releases the armed
   candidate to STOPPED** (its schedule died with the boundary reference) and `onStop`'s
   `interruptArmedTransition` keeps 3-11's envelope-abort ordering — the AC5 baseline is
   byte-compatible, no gain-pop regression.
2. `resolveSharedTransportDeck` needs no logic change — HELD is non-PLAYING and the armed
   candidate carries `nowPlayingTrackId`, so it falls into the existing loaded-deck bucket.
   Add tests, not logic.
3. `MixerReducer` needs a projection path for HELD on `DeckTransportSynced` (mirror trust) and a
   `Command.DeckPlaying`-style exit; `SessionSerializerTest` must round-trip HELD.

### Agent Model Used

opencode (big-pickle) — create-story pass, 2026-09-14.

### Debug Log References

- `$env:JAVA_HOME = "C:\Users\steve\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"; .\gradlew.bat :sharedCore:jvmTest --rerun-tasks` — BUILD SUCCESSFUL, all ~527 tests green (two full consecutive runs, no flakiness observed beyond one pre-existing unrelated flake — `starting the controller reflects a Deck's own natural end-of-stream...` — confirmed flaky independent of this story's changes, passes in isolation and on re-run).
- `$env:JAVA_HOME = "C:\Users\steve\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"; .\gradlew.bat :composeApp:desktopTest --rerun-tasks` — BUILD SUCCESSFUL (two consecutive runs).
- `.\gradlew.bat :composeApp:compileDebugKotlinAndroid` — BUILD SUCCESSFUL (compile-only verification for the Android-only `MediaPlaybackService.kt` edits; no `androidTest`/Robolectric run exists for this file — pre-existing project-wide gap, see `deferred-work.md` line 179).

### Completion Notes List

- **Decisions A/B/C**: already resolved and recorded by the architect (Winston) before this dev
  pass — see the Architect Decision Record above. Implemented exactly as written; no decisions
  re-opened.
- **`DeckTransportState`**: added `HELD` as a fourth member (Decision A). `@Serializable`,
  encoded by name — additive, no schema rev (confirmed: `SessionSnapshot.schemaVersion` stays 1).
- **`Deck.kt`**: folded the private `primed: Boolean` flag entirely into a real
  `transportState = HELD`. `prime()` now sets `HELD` directly (was: set `primed = true`, left
  `transportState` at `STOPPED`); `play()`/`stop()` no longer need to separately clear `primed`
  (setting `PLAYING`/`STOPPED` already supersedes any prior state); the decode-ahead loop's three
  `!primed`/`|| primed` checks became `transportState == HELD` checks. Behavior is byte-identical
  (same decode-ahead-while-held, same positionFrames-frozen-while-held guard) — only the exposed
  label changed from an invisible internal flag to a real, reported enum value.
- **`MediaSessionProjection.kt`** (Decision C): added `HELD -> TransportState.PAUSED`. This is the
  ONLY exhaustive `when (DeckTransportState)` anywhere in the codebase (confirmed via a full-repo
  audit before implementation) — every other site is a plain `==`/`!=` comparison, so adding
  `HELD` could only ever break compilation at this one location.
- **`MixerReducer.kt` / `MixerState.kt`**: confirmed, via full-repo audit plus new regression
  tests, that NEITHER file needed a logic change (Implementation rules 2/3 of the Architect
  Decision Record) — `resolveSharedTransportDeck` already treats any non-PLAYING loaded deck
  uniformly (HELD falls into the existing "loaded-but-idle" bucket unchanged), and
  `Command.DeckTransportSynced`'s reducer branch already mirrors `command.transportState`
  generically via `deck.copy(transportState = command.transportState, ...)` with zero
  enum-specific branching. `Command.DeckPlaying -> deck.copy(transportState = PLAYING)` is the
  pre-existing "exit" path `startHeldDeck` already used. Added tests for both to lock this in as
  a deliberate contract, not an accident.
- **`MixerController.onStop`** (AC-3): reworked from an unconditional full teardown
  (`Deck.stop()` + `clearDecodedTrackSource` + `Command.DeckStopped`) to a conditional pause
  (`if (deck.transportState == PLAYING) { deck.pause(); setDecodedSourcePaused(true);
  DeckPaused }`), mirroring `onPlayPause`'s own pause branch exactly — no cancellation of
  load-jobs or per-control resume timers (matching `onPlayPause`, which never cancelled them
  either; a paused deck's resume-timer firing later only updates a cosmetic control value, never
  an audible event, since the writer stays paused). `completeStopDeckCore` itself is UNCHANGED
  (still used, unmodified, by the four other genuine-teardown call sites: envelope-completion,
  skip, force-track, degrade).
- **`MixerController.interruptArmedTransition`**: extended to release any deck the caller finds
  in `HELD` to a genuine `STOPPED` (via the existing `completeStopDeckCore`, launched
  asynchronously on the controller scope so a synchronous caller is never blocked by `Deck.stop`'s
  bounded thread join). This is NEW, necessary behavior Story 3.12 itself introduces: pre-3.12, an
  interrupted HELD candidate was invisibly "fine" because it already reported `STOPPED` (the old
  shim); post-3.12, without this release step, an interrupted candidate would report `HELD`
  forever (no wake-up mechanism survives the cancelled coroutine). Locked in by the pre-existing
  `a user stop mid-window interrupts the armed transition...` test, which now genuinely exercises
  this path (previously it passed by coincidence — see next note).
- **Found and fixed a latent bug surfaced by promoting HELD to a real state**:
  `reAnchorOrInterruptArmedTransition` (the tempo-change re-anchor-in-place path) checked
  `freedState?.transportState != DeckTransportState.STOPPED` to detect "is the committed
  candidate still held" — correct pre-3.12 (a held candidate DID report `STOPPED`), but silently
  WRONG post-3.12 (a held candidate now reports `HELD`, so the check was always true, permanently
  falling through to the discard-and-interrupt branch on every tempo change during an armed
  transition — the exact `170`+-line "re-anchor in place" feature would have been dead code).
  Fixed to check `HELD`. A second, subtler bug surfaced once the first was fixed: the check must
  read the LIVE `Deck.transportState` (`decks[freedDeckId]?.transportState`), not the
  `store.state.value` projection — `Deck.prime()` sets `HELD` synchronously the instant
  `MixCycleEngine.commit` runs, but `MixerState`'s mirror only catches up on the next 200 ms
  `DeckTransportSynced` poll tick; a tempo change arriving inside that window (a real case — nothing
  makes the user wait for the poller) would read the deck's stale pre-commit default and again
  always fall through to interrupt. Both fixes verified by re-running the pre-existing
  `a tempo change during an armed transition re-anchors in place instead of evicting the
  candidate` test, which failed cleanly at each intermediate (wrong) state and now passes
  genuinely exercising the re-anchor branch (confirmed via the `[OCBP-MIX]` observation log).
- **`SessionEpochMapper.applyEpochReanchor`** (Decision B, owner-approved restore normalization):
  a persisted `HELD` deck unconditionally collapses to `PAUSED` (including the previously-early-return
  no-current-track case) — the live hold coroutine waiting on the master frame clock never survives
  a process restart, so there is no wake-up left to ever leave `HELD`. `PAUSED` is the closest
  real, resumable state, and `MixerController.reconnectRestoredDecks` already re-links a restored
  `PAUSED` deck loaded-but-silent (load → play → immediately pause), which needed NO change to
  correctly handle an ex-HELD deck too.
- **`MediaPlaybackService.kt`** (Android, Decision C): `hasResumableSession()` widened to
  `PLAYING|PAUSED|HELD` (this check reads the RAW persisted snapshot directly, never through
  `SessionEpochMapper`, so it can genuinely observe `HELD` if a save landed mid-hold);
  `SessionCallback.onPlay()` widened to match `PAUSED|HELD` (a user Play tap force-starts a held
  deck immediately, ahead of the automation's own boundary — AD-4 user wins); `onStop()` widened
  to iterate `PLAYING|PAUSED|HELD` (belt-and-suspenders — `controller.onStop`'s own
  `interruptArmedTransition` already releases a HELD candidate regardless of whether this loop's
  own condition matches it). Compile-verified only (`:composeApp:compileDebugKotlinAndroid`); no
  Android instrumented/Robolectric test exists for this file (pre-existing gap, `deferred-work.md`
  line 179) — consistent with this project's established boundary for Android-Kotlin-only classes.
- **Honest, disclosed boundary found during this story's own audit (not named by any AC)**:
  restoring a session saved exactly mid-HELD reconnects that deck loaded-but-`PAUSED` (per
  Decision B above) — but a `PAUSED`-with-loaded-track deck is, by the pre-existing, deliberate
  "a PAUSED other deck cannot bootstrap a new set onto it (patch 2 gate)" design rule,
  indistinguishable from a deck the USER deliberately left paused. `maybeReArmRestoredSet`'s
  freed-deck search (which requires a genuinely `STOPPED` deck, matching
  `MixCycleEngine.commit`'s own commit-target gate) therefore never matches it, and auto-DJ
  cleanly disengages rather than seamlessly continuing across that exact restart window — a
  narrower outcome than the pre-3.12 world (where the held candidate restored as a fake,
  track-less `STOPPED` deck and a brand-new candidate re-armed seamlessly onto it). Never a
  crash or a hang; the user can resume the paused deck manually or re-engage auto-DJ. Documented
  as an accepted trade-off in `deferred-work.md` and locked in with a dedicated regression test
  (`Story 3_12 - restoring a session with a HELD candidate reconnects it paused and gracefully
  disengages auto-DJ`) so this degradation is deliberate and tested, not silent.
- **AC-5 / Task 4 (no-gain-pop regression)**: confirmed the `interruptArmedTransition`
  revoke-then-stop ordering is unchanged (the new HELD-release forEach runs strictly AFTER
  `revokeAllEnvelopes()`, same position as the pre-existing pattern) — no new regression, and the
  pre-existing `deferred-work.md` item is annotated confirming this. `onStop` now has its own
  dedicated interrupt-path regression test (previously only `onSkip` did, per that same item);
  `onForceTrack` still has none (unchanged, disclosed).
- **`EXPERIENCE.md`**: already carried the "Held at boundary" and "Paused = stop" State Patterns
  rows from the architect's own pass (2026-09-14) — verified present, no further edit needed.
- **Dirty-tree hazard** (per this story's own Dev Notes): `MixerController.kt` and
  `MixerControllerTest.kt` carry pre-existing, uncommitted carry-over hunks from this session's
  prior stories (2-27, 2-30, 2-28, 3-11, 2-29; baseline `f486b6a`). This story's own edits were
  made against the live working tree, discriminating carry-over content from this story's own
  hunks by re-reading each function before editing. A future commit covering this story alone
  must use `git add -p` to stage only this story's own hunks — never a blanket `git add .`.

### File List

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/DeckTransportState.kt` (UPDATE) — added `HELD`.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MediaSessionProjection.kt` (UPDATE) — `HELD -> TransportState.PAUSED`.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/persist/SessionEpochMapper.kt` (UPDATE) — HELD→PAUSED restore collapse.
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/audio/Deck.kt` (UPDATE) — folded `primed` into `HELD`.
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` (UPDATE, carries pre-existing unrelated carry-over hunks — see Completion Notes) — `onStop` reworked to Pause-resumable; `interruptArmedTransition` releases HELD candidates; `reAnchorOrInterruptArmedTransition` HELD-check + live-Deck-read fix.
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/audio/DeckTest.kt` (UPDATE) — HELD assertions replacing STOPPED-while-primed assertions.
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MediaSessionProjectionTest.kt` (UPDATE) — HELD→PAUSED mapping test.
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixCycleEngineTest.kt` (UPDATE) — HELD assertion fix.
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` (UPDATE, carries pre-existing unrelated carry-over hunks — see Completion Notes) — Stop→Pause-resumable tests, HELD-release regression, tempo-reanchor coverage, restore-mid-HELD boundary test.
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerReducerTest.kt` (UPDATE) — HELD mirror-trust + DeckPlaying-exit tests.
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerStateTest.kt` (UPDATE) — `resolveSharedTransportDeck` HELD test.
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/persist/SessionPersistenceTest.kt` (UPDATE) — HELD→PAUSED epoch-reanchor tests.
- `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MediaPlaybackService.kt` (UPDATE) — `hasResumableSession`/`onPlay`/`onStop` widened to HELD.
- `_bmad-output/implementation-artifacts/deferred-work.md` (UPDATE) — annotated the pre-roll gain-pop item and the skip/stop/force coverage item.
- `_bmad-output/implementation-artifacts/3-12-transport-semantics-rework.md` (UPDATE — this file).
- `_bmad-output/implementation-artifacts/sprint-status.yaml` (UPDATE).

## Change Log

- 2026-09-14: story created via `bmad-create-story` from approved
  `sprint-change-proposal-2026-09-14.md` §4.6. Architect review + Decisions A/B/C open;
  lands after 3-11 by the approved order.
- 2026-09-14: architect review applied (Winston, `bmad-agent-architect`) — Decisions A (real
  HELD enum member + Deck state, `primed` folded in), B (next-bar-boundary snap, no schema rev,
  HELD→PAUSED restore), and C (HELD→TransportState.PAUSED; resumability sets widened) resolved
  and recorded in the Dev Agent Record with binding implementation rules. Experiment adds a
  "Held at boundary" State Patterns row to `EXPERIENCE.md`. Status unchanged (ready-for-dev).
- 2026-09-15: implemented per the architect's binding rules — `DeckTransportState.HELD` added;
  `Deck.kt`'s `primed` flag folded into a real `HELD` transportState; `MediaSessionProjection`
  maps `HELD -> PAUSED`; `MixerController.onStop` reworked to Pause-resumable (AC-3);
  `interruptArmedTransition` releases any HELD candidate to a genuine STOPPED;
  `SessionEpochMapper` collapses a persisted HELD deck to PAUSED on restore;
  `MediaPlaybackService` widened to recognize HELD for resumability/Play/Stop. Confirmed (audit +
  tests) that `resolveSharedTransportDeck` and `MixerReducer`'s `DeckTransportSynced`/`DeckPlaying`
  paths needed no logic change. Found and fixed a real latent regression in
  `reAnchorOrInterruptArmedTransition` (a stale `STOPPED` check that would have permanently
  disabled the tempo re-anchor-in-place feature, plus a related live-Deck-vs-projected-state
  read race) — both confirmed via the pre-existing tempo-reanchor test now genuinely passing.
  Discovered and disclosed one honest boundary: restoring a session saved exactly mid-HELD now
  degrades auto-DJ to a clean disengage rather than a seamless re-arm (locked in with a dedicated
  test, documented in `deferred-work.md`). No gain-pop regression (Task 4/AC-5) — the
  `interruptArmedTransition` revoke-then-stop ordering is unchanged; `onStop` gained its own
  dedicated interrupt-path test. `.\gradlew.bat :sharedCore:jvmTest` and
  `.\gradlew.bat :composeApp:desktopTest` both BUILD SUCCESSFUL (two consecutive runs each,
  ~527 sharedCore tests). `:composeApp:compileDebugKotlinAndroid` BUILD SUCCESSFUL
  (`MediaPlaybackService.kt` compile-only verification — no Android instrumented test exists for
  this file, pre-existing gap). Status → review.
- 2026-11-09: closed review → done by owner decision — the 2026-10-28 batch-review patch (async
  `completeStopDeckCore` tearing down a just-started HELD deck's play) is dismissed as no longer
  an issue; the behavior is accepted as-is. The Android-service test and mid-HELD-restore defers
  stand (tracked in deferred-work.md).

### Review Findings (2026-10-28)

- [x] [Review][Patch] Play on a HELD deck is torn down right after starting — `onPlayPause` calls `interruptArmedTransition()`, which `scope.launch`es `completeStopDeckCore` for every HELD deck, then synchronously `deck.play()`s that same deck; the async stop lands afterwards and stops/clears the track the user (or AA/notification `onPlay`, which explicitly targets HELD) just started. Release should skip the deck the caller is about to play, or re-check `transportState == HELD` inside the launched block [sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt:3534] RESOLVED 2026-11-09 (owner): dismissed as no longer an issue — accepted as-is.
- [x] [Review][Defer] No Android test for MediaPlaybackService HELD handling (`hasResumableSession`/`onPlay`/`onStop`) [composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MediaPlaybackService.kt:479] — deferred, pre-existing project-wide gap for Android-only service classes
- [x] [Review][Defer] Restoring a session saved mid-HELD disengages auto-DJ instead of re-arming [sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/persist/SessionEpochMapper.kt:76] — deferred, owner-accepted trade-off already tested and logged in deferred-work.md