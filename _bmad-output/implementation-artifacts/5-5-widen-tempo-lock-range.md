---
key: 5-5
title: "Widen tempo-lock range to cover the picker's full tolerance"
epic: 5
status: done
baseline_commit: 796f506
---

# Story 5.5: Widen tempo-lock range to cover the picker's full tolerance

As a user,
I want the engine's tempo lock to reach every BPM ratio the picker can legitimately admit,
So that an admitted candidate is never clamped to a tempo that leaves it audibly off-beat.

## Acceptance Criteria

**Given** the picker's strict admission band is `HarmonicBpmPicker.BPM_TOLERANCE_FRACTION` = ±10%
(`0.10f`),
**When** `MixerController.armCommittedTransition` computes the auto-lock from the chosen track's BPM
(`lockedTempo = playingBpm * playingDeckTempo / chosenBpm`, `MixerController.kt:1927-1931`),
**Then** the reducer's tempo clamp never trims a ratio the strict band can produce — `Command.TEMPO_MIN`
and `Command.TEMPO_MAX` must span at least ±10% around the identity point (AC: strict-band coverage,
FR-3.3).

**Given** the picker's AD-7 survival rung `WIDENED_BPM_TOLERANCE_FRACTION` = ±20% (`0.20f`),
**When** a stage-1 ladder winner sits between ±10% and ±20%,
**Then** the clamp must NOT silently flatten it to the old ±8% boundary — the story's decision is
recorded for the widened rung (clamp to ±10% [RECOMMENDED] vs. clamp to ±20%) and executed as
decided (AC: survival-rung decision, executed).

**Given** the UI and the engine agree on one range,
**When** `DeckColumn.TempoSlider` reads `Command.TEMPO_MIN`/`Command.TEMPO_MAX` for its thumb mapping
(`DeckColumn.kt:839-873`),
**Then** the slider's visual span and the reducer's enforced range are the SAME constants — widened
together as one change, no independent literals (AC: single source of truth).

**Given** any deck's tempo value,
**When** it is below `TEMPO_MIN` or above `TEMPO_MAX`,
**Then** `MixerReducer.reduce` coerces it exactly as today (`tempo = value.coerceIn(TEMPO_MIN, TEMPO_MAX)`,
`MixerReducer.kt:285`) — only the bound constants change, never the coercion semantics (AC:
coercion behavior preserved).

## Tasks / Subtasks

- [x] Decide the strict-band + survival-rung range (owner: project owner; RECOMMENDED: strict ±10% → `TEMPO_MIN = 0.90f`, `TEMPO_MAX = 1.10f`; survival rung NOT covered — stage-1 winners beyond ±10% keep the documented least-bad character) (AC: strict-band coverage; AC: survival-rung decision)
  - [x] Record the decision + rationale in this story's Dev Notes (drafted there; confirm or amend)
- [x] Widen `Command.TEMPO_MIN`/`Command.TEMPO_MAX` to the decided range — the ONLY production change (AC: strict-band coverage)
- [x] Verify the widened range reaches all consumers through the existing constants, no leftover ±8% literals:
  - [x] `MixerReducer.reduce` `coerceIn` — unchanged code, new bounds flow through (AC: coercion behavior preserved)
  - [x] `DeckColumn.TempoSlider` thumb mapping / drag delta bounds — reads the same constants (AC: single source of truth)
  - [x] `MixerController` restore-path comment + lock formula — no hardcoded `0.92`/`1.08` anywhere (AC: single source of truth)
- [x] Fix tests that pin the OLD ±8% boundary as the expected clamp:
  - [x] `MixerControllerTest.kt:2361-2379` — `174/128 = 1.359` far-out-of-range clamp: update the comment, keep asserting `Command.TEMPO_MAX` (which now = new value) — verify the test still passes with the widened constant
  - [x] `MixerReducerTest.kt:408-419` — `tooHigh = 5f` / `tooLow = 0.1f` clamp assertions reference `Command.TEMPO_MAX`/`TEMPO_MIN` symbolically (already range-agnostic); verify no numeric literal pins the old bound
  - [x] Grep the repo for any literal `0.92`/`1.08`/`TEMPO_` numeric pin outside `Command.kt`
- [x] Add a regression test proving the strict band is covered: a locked tempo exactly at ±10% of identity is NOT clipped below/above `TEMPO_MIN`/`TEMPO_MAX` (AC: strict-band coverage)
- [x] Full suite green: `:sharedCore:jvmTest`, `:platformAudio:desktopTest`, `:composeApp:desktopTest`

## Dev Notes

- **Range decision (owner-confirmed via "go", executed 2026-09-27):** strict ±10% → `TEMPO_MIN =
  0.90f`, `TEMPO_MAX = 1.10f`; the AD-7 survival rung (±20%) is NOT covered. Rationale: the strict
  band is the picker's honest, always-executed contract (harmonics within ±10% should always play
  ON beat — AD-6 "the picker chooses, the mix honors"); the survivor rung is only ever a least-bad
  AD-7 fallback, so flattening a ±10–20% winner to the ±10% edge preserves its fallback character
  without shrinking usable slider travel or inviting user-visible artifacts. A future story can
  cover the survivor rung (0.80f/1.20f) behind a UX check on slider granularity.

- **Purpose / context:** filed by project owner 2026-09-27 (follow-up to the session-3 hands-free mix
  pacing diagnosis). The picker's strict BPM tolerance is `HarmonicBpmPicker.BPM_TOLERANCE_FRACTION =
  0.10f` (`HarmonicBpmPicker.kt:380`), yet the reducer only enforces ±8% (`Command.TEMPO_MIN =
  0.92f`, `TEMPO_MAX = 1.08f`; `Command.kt:310-312`). A candidate admitted at, say, 1.10× the
  playing BPM produces a lock ratio that today gets clamped to 1.08 — the track then plays ~2% off
  despite being a legitimate pick. AD-6's decision-record promise (the picker chooses, the mix
  honors it) is broken by the reducer's narrower clamp.
- **Where the clamp bites is audible:** `lockedTempo = playingBpm * playingDeckTempo / chosenBpm`
  (`MixerController.kt:1927-1931`, `armCommittedTransition`) dispatches `DeckTempoChanged` with
  `isUserInitiated = false`; the reducer coerces at `MixerReducer.kt:285`. The desktop engine treats
  any `|tempo - 1| ≥ IDENTITY_TEMPO_EPSILON` (`1e-3f`, `DesktopAudioEngine.kt:1159`) as a real
  stretch — so a 1.08-clamped 1.10 lock is a genuine ~+0.9% residual pitch/tempo error audible in
  the blend, not a rounding artifact.
- **Survival rung decision (needs owner confirmation):** `WIDENED_BPM_TOLERANCE_FRACTION = 0.20f`
  (`HarmonicBpmPicker.kt:388`) admits stage-1 ladder winners up to ±20%. RECOMMENDED: clamp only to
  ±10% (strict band) and accept that a ±10–20% stage-1 winner gets clipped to 1.10 — it was already
  the least-bad AD-7 fallback, and a ±20% slider range both shrinks the usable slider travel and
  invites user-visible artifacts. Covering ±20% would need `0.80f`/`1.20f` and a UX check on slider
  granularity. The `TempoSlider` thumb mapping caps at 1% short of the range edges
  (`DeckColumn.kt:845-848`) — still fine with either bound.
- **Single source of truth already holds:** `DeckColumn.TempoSlider` reads `Command.TEMPO_MIN`/
  `TEMPO_MAX` (`DeckColumn.kt:822, 847, 864-866`) — no independent slider literals to chase. The
  only production edit expected is the two constants in `Command.kt`.
- **Restore path:** `MixerController.kt:708` notes values are "already TEMPO_MIN/MAX-coerced" on
  session restore — a comment reference to the constants, shields it automatically; verify no
  literal crept in.
- **Speed-bump / jog unchanged by this story:** `SPEED_BUMP_DELTA = 0.01f` (`DeckColumn.kt:107`)
  and jog are small-delta controls; the bump+/bump- net-back test (`MixerControllerTest.kt:932-940`)
  does not depend on the range width. Out of scope to change here.
- **No engine/audio change:** `DesktopAudioEngine.kt` (stretch application) and `OboeEngine.cpp`
  (no tempo clamp found — `grep` only surfaced the master-sum clamp at line 712) consume whatever
  tempo the snapshot carries; the reducer alone is the enforcement point.
- **Test blast radius is small:** the two clamp-pinning tests reference the constants symbolically;
  the one literal-comment test (`MixerControllerTest.kt:2377`) needs its comment text updated. The
  new ±10%-boundary regression test pins the ACTUAL guarantee this story exists to make.

### References

- FR-3.3 (Camelot/±8–10% picker tolerance) + FR-2.5 (tempo auto-lock) — `epics.md` Epic 3 / Epic 2.
- `HarmonicBpmPicker.kt:380` `BPM_TOLERANCE_FRACTION = 0.10f`; `:388` `WIDENED_BPM_TOLERANCE_FRACTION = 0.20f`.
- `Command.kt:310-312` `TEMPO_MIN`/`TEMPO_MAX`; `MixerReducer.kt:285` `coerceIn`.
- `MixerController.kt:1927-1931` lock formula (`armCommittedTransition`); `:708` restore comment.
- `DeckColumn.kt:822, 839-873` `TempoSlider` (reads the constants); `:107` `SPEED_BUMP_DELTA`.
- `DesktopAudioEngine.kt:1159` `IDENTITY_TEMPO_EPSILON`.
- Story 2.8 (tempo slider/speed-bump/jog) + Story 3.4 (transition envelope) — the established tempo surface.

## Dev Agent Record

### Agent Model Used

opencode (big-pickle), opencode/big-pickle

### Debug Log References

- Story-creation session 2026-09-27: verifiable baseline `git log` HEAD = `796f506` (clean tree at story start).
- Live-session facts: [OCBP-MIX] stretch setTempo observations; desktop engine `IDENTITY_TEMPO_EPSILON = 1e-3f`.

### Completion Notes List

- Implemented (2026-09-27): widened `Command.TEMPO_MIN`/`TEMPO_MAX` 0.92/1.08 → 0.90/1.10 (the ONLY production change), so every lock ratio the picker's strict ±10% band (`HarmonicBpmPicker.BPM_TOLERANCE_FRACTION`) can admit rides the reducer unclipped. Executed the recommended owner decision: survival-rung ±20% NOT covered by design. Red-green: two new regression tests FAILED under the old bound first (reducer `MixerReducerTest` at-strict-edge 1.10→1.08 clip; controller scenario 128→117 lock 1.094→1.08 clip), then passed after the constant change. Updated the Story 3.10 D2 pre-roll test (`128/118 ≈ 1.0847` now UNCLIPPED, pre-roll 10_417→10_371 = round(11_250/1.0847)) and the +-8% comment in the out-of-range clamp test (assertion stays symbolic `Command.TEMPO_MAX`, as designed). DeckColumn KDoc `[0.92, 1.08]` → `[0.90, 1.10]`. Grep confirms zero numeric tempo-range pins outside `Command.kt` (all remaining `0.92/1.08/±8%` mentions are historical-bug documentation).
- Verification: JDK 17 (`%USERPROFILE%\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2`), `:sharedCore:jvmTest`, `:platformAudio:desktopTest`, `:composeApp:desktopTest` all BUILD SUCCESSFUL. Re-verified green after the code-review D1 follow-up.
- Code review D1 follow-up (2026-09-27): the initial `0.90/1.10` widening was incorrect for the band's slow-BPM edge — the lock is `reference/candidate`, so the strict band admits `1/0.9 ≈ 1.1112` which 1.10 still clipped. Final production values: `TEMPO_MIN = 1f/1.10f ≈ 0.9091`, `TEMPO_MAX = 1f/0.90f ≈ 1.1112` — the reciprocal bounds of the picker's strict ±10% band, so every admitted ratio rides the reducer unclipped. Regression tests now pin `1f/(1f±BPM_TOLERANCE_FRACTION)` both sides (reducer) and a 128→116 lock (controller).

### File List

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt` (modified: `TEMPO_MIN`/`TEMPO_MAX` 0.92/1.08 → reciprocal bounds `1f/1.10f`/`1f/0.90f` + KDoc)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerReducerTest.kt` (modified: NEW regression test pinning both reciprocal ratios unclipped + `HarmonicBpmPicker` import)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` (modified: NEW strict-band scenario regression 128→116; D2 pre-roll test updated to uncapped lock; +-8% comment updated)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` (modified: KDoc tempo range → `[0.9091, 1.1112]`)

## Change Log

| Date | Change |
|------|--------|
| 2026-09-27 | Story created from project-owner request ("widen TEMPO_MAX/MIN to cover the picker's full tolerance"), Epic 5 story 5-5. |
| 2026-09-27 | Dev: widened `Command.TEMPO_MIN`/`TEMPO_MAX` 0.92/1.08 → 0.90/1.10; 2 new regression tests (reducer at-strict-edge, controller 128→117 lock); D2 pre-roll test + clamp-test comment updated; full suite green. Status → review. |
| 2026-09-27 | Code review D1: decision finding that `0.90/1.10` still clips the band's slow-BPM edge (`1/0.9 ≈ 1.1112`) resolved via option A — constants became the reciprocal bounds `TEMPO_MIN = 1f/1.10f ≈ 0.9091` / `TEMPO_MAX = 1f/0.90f ≈ 1.1112`; regression tests rebuilt (reducer pinning both reciprocal ratios, controller 128→116 exercise); `DeckColumn.kt` KDoc updated; full suite green. |

## Review Findings

### decision-needed

- [x] [Review][Decision] TEMPO bounds `0.90/1.10` do not cover the strict band's slow-BPM side, so the AC ("the reducer's tempo clamp never trims a ratio the strict band can produce") is not met as shipped. The lock is `reference / candidate` (`MixerController.kt:1928-1929`), so a candidate at the strict band's low-BPM edge (0.9× the playing BPM) yields `1/0.9 ≈ 1.1112 > TEMPO_MAX 1.10` and is still clipped — ~1% off-beat, exactly the bug class this story exists to kill. A probe over the picker's admitted set found 117 of 2561 candidate BPMs still clipped (contiguous ≈115.2–116.36 vs a 128 reference). The recorded decision (`0.90/1.10`, owner "go") conflicts with the AC text. The new regression tests structurally cannot catch it: the reducer test feeds `1f ± BPM_TOLERANCE_FRACTION` (a tempo ratio, not the `1/0.9` ratio production actually produces) and both new tests probe only the ratio>1 side. Also note the `playingDeckTempo` compounding factor and the TempoSlider travel/granularity side-effects any widening carries — the UX check the story itself demanded for the ±20% rung. Options: (A) `TEMPO_MIN = 1f/1.10f ≈ 0.9091`, `TEMPO_MAX = 1f/0.90f ≈ 1.1112` — literally meets the AC, then rebuild the two regression tests to pin the reciprocal ratios; (B) keep `0.90/1.10` and amend the AC to "±10% around identity", accepting up to ~1% residual at the band edge. **Resolved (D1, owner): option A adopted** — `TEMPO_MIN = 1f/1.10f`, `TEMPO_MAX = 1f/0.90f`; both regression tests rebuilt to pin the reciprocal ratios on both sides (reducer at-strict-edge feeds `1f/(1f-BPM_TOLERANCE_FRACTION)`/`1f/(1f+BPM_TOLERANCE_FRACTION)` unclipped; controller scenario 128→116 exercise replaces 128→117 so the lock `128/116 ≈ 1.10345` would have been clipped by the old 1.10 bound); `DeckColumn.kt` TempoSlider KDoc updated `[0.90, 1.10]` → `[0.9091, 1.1112]`. Full suite green.

### patch

- [x] [Review][Patch] (follows from the decision above) — the two regression tests were rebuilt to pin the reciprocal ratios, and the TempoSlider KDoc text updated; no additional code finding.

### defer

- (none)