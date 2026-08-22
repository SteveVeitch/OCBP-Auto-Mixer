---
baseline_commit: 4755b425afa8d480ad989e58eb7364b71c5999b4
status: done
---

# Story 3.3: MixPlan + commit gating + survival

Status: done

<!-- Note: Validation is optional. Run validate-create-story for quality check before dev-story. -->

## Story

As a user,
I want the engine to commit to a next track with a recorded, replayable decision,
So that I can see why any pick happened and the set survives weak candidates (AD-6, AD-7).

> **Reframed 2026-08-17** (Sprint Change Proposal): defines what "commit" concretely means against
> Story 2.12's already-bounded `Deck.load()`, and names the exact repositories (Story 2.14) this
> story populates instead of a generic "MixPlan artifact."
>
> **Context source:** `spec-3-3-mixplan-commit-gating-survival.md` (loop-authored investigation at
> this baseline; intent-contract, I/O matrix, and design notes ported into Dev Notes below).

## Acceptance Criteria

**Given** a playing deck with `DeckState.bpm` and a stopped freed deck,
**When** `requestMixCycle` runs,
**Then** the best analyzed candidate is loaded onto the freed deck via `Deck.load` and a `MixPlan` recording pool → filter → score → choice → commit is persisted.
**And** given the best candidate lacks analysis, when the cycle reaches commit, then a loading state is surfaced, detection is kicked through the existing resolver lane, and the candidate commits only if analysis lands within the bounded wait — otherwise it is skipped, never committed unanalyzed (AD-8).
**And** given `Deck.load` sets `lastError`, when a candidate fails to load, then it is recorded attempted-but-failed in that cycle's `MixPlan` and the next-best candidate is tried without hanging.
**And** given no candidate fits strict tolerances, when softening runs, then BPM tolerance widens before key requirements relax, a least-bad analyzed candidate commits as `LEAST_BAD`, and the playing track is never chosen (AD-7).
**And** given every candidate is excluded, failing, or pending past waits, when the cycle ends, then `PoolStateRepository` carries `exhausted=true`, the exhausted state is surfaced, no commit occurs, and the recorded plan carries `exhausted=true`.

## Tasks / Subtasks

- [x] Task 1: Ranked-candidate API with softening ladder in `HarmonicBpmPicker` (AC: survival + ordered fall-through)
  - [x] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/HarmonicBpmPicker.kt` — test-first: add a ranked-candidate API implementing the softening ladder (S0 strict ±10% + Camelot → S1 BPM ±20% + Camelot → S2 BPM ±10% any key → S3 least-bad by BPM distance among analyzed candidates, emitting `LEAST_BAD`); preserve `pickNext` behavior and existing tests
- [x] Task 2: Additive MixPlan fields (AC: attempted-but-failed recorded)
  - [x] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/MixPlan.kt` + `MixPlanRepositoryTest.kt` — additive `attemptFailed`/`exhausted` fields with defaults + JSON round-trip including legacy rows
- [x] Task 3: MixCycleEngine (ACs: gating, fall-through, survival, exhaustion)
  - [x] `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixCycleEngine.kt` + `MixCycleEngineTest.kt` — NEW engine covering the full I/O matrix with fakes; analysis wait bound injectable; detection kicked through the existing resolver lane (`audioSourceFor(uri)`), never a private decode/sidecar path
- [x] Task 4: MixerController integration (AC: integration holds true-state)
  - [x] `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` + `MixerControllerTest.kt` — `sessionId = Uuid.random().toString()` per instance; `requestMixCycle(activeFilter, playingDeckId, freedDeckId)` launches the engine on the controller scope; success path mirrors `onTrackTap`'s dispatch sequence; loading/exhausted/refusal `DeckMessage`s; `markPlayed`; pool-state writes; `publishScheduleIfDue(freedDeck)` after commit
- [x] Task 5: Composition-root wiring (composition proof on both targets)
  - [x] `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt` + `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt` — construct and inject the new collaborators (wiring-only)
- [x] Task 6: Full regression per Verification, real parsed JUnit counts as evidence (checkbox discipline)

### Review Findings

<!-- Code review 2026-08-21: 8 patch, 2 defer, 10 dismissed. The one decision-needed finding
     (frozen master clock makes the bounded analysis wait infinite) was resolved by Steve as
     "stalled-poll escape" and converted to a patch below. -->

- [x] [Review][Patch] Refused/Exhausted cycle cancels freed-deck automation-resume timers; automation never re-engages (AD-4) [`sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`:469]
- [x] [Review][Patch] No exception boundary around engine.runCycle — an engine throw escapes scope.launch and crashes Android [`sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`:476]
- [x] [Review][Patch] planId omits sessionId vs global PRIMARY KEY + plain INSERT — cross-session duplicate throws [`sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixCycleEngine.kt`:275]
- [x] [Review][Patch] Pending→landed candidate records chosenKey=null; detected key lost from the MixPlan [`sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixCycleEngine.kt`:183]
- [x] [Review][Patch] rankCandidates calls loadAnalysis ~3× per candidate (+ misaligned KDoc `*`) [`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/HarmonicBpmPicker.kt`:168]
- [x] [Review][Patch] Missing test: pending candidate times out and the NEXT ranked analyzed candidate commits (I/O matrix row uncovered) [`sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixCycleEngineTest.kt`]
- [x] [Review][Patch] sprint-status.yaml mojibake + BOM from PS edit; story sub-task checkboxes left `[ ]`; spec frontmatter status stale `in-progress` [`_bmad-output/implementation-artifacts/sprint-status.yaml`:1]
- [x] [Review][Patch] Frozen master clock makes the bounded analysis wait infinite when output is not running — stalled-poll escape per Steve's call [`sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixCycleEngine.kt`:228]
- [x] [Review][Defer] DeckPlaying dispatch could override a user pause landing mid-commit race [`sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`:503] — deferred, pre-existing onTrackTap pattern
- [x] [Review][Defer] Rapid double requestMixCycle can leave superseded cycle's deck PLAYING, poisoning successor into spurious Refused [`sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`:474] — deferred, "newer supersedes" design choice

## Dev Notes

### Boundaries & constraints (from intent contract)

**Always:**
- Reference BPM comes only from the playing deck's `DeckState.bpm`; `musicalKey` only from `AnalysisRepository` — never added to `DeckState`/`MixerState`.
- Only fully analyzed candidates are ever committed; analysis-pending candidates score last-resort and are skipped at commit unless their analysis lands within the bounded wait.
- `decisionFrame` and `markPlayed` frames come from `AudioEnginePort.currentFrame()` (master clock, AD-20) — never wall-clock.
- The currently playing track is never a fallback; no-repeat exclusions always hold; every cycle records its plan via `MixPlanRepository.recordPlan()`.
- New `MixPlan` fields are additive with defaults (JSON-blob column — no `.sq` change); no `schemaVersion` (Story 3.7 owns versioning).
- Loading and pool-exhausted conditions surface through the existing deck `statusMessage` channel (`Command.DeckMessage`) in UX-DR25 tone.

**Block If:**
- An AC turns out to require an action only a human outside the repo can perform — finish everything agent-doable, commit, then set status `awaiting-operator` with an `operator_actions` list.
- Commit gating cannot be implemented without a SQL schema migration or without changing Story 3.1's recorded scoring semantics.
- The bounded wait cannot be made deterministically testable without wall-clock musical timing.

**Never:**
- No continuous auto-DJ loop or automatic cycle triggering (3.5); no transition scheduling, envelope, gain-ramp, or SoundTouch wiring (3.4); no skip/force commands (3.6 — `MatchType.OVERRIDE` stays unemitted); no serialization contract (3.7).
- No UI layout/component changes — messaging rides existing surfaces only.
- Do not touch `applyGainPassthrough`, SoundTouch classes, the 200 ms transport-sync loop, or the known-flaky `MixerControllerTest` polling-loop test (open action item).
- Half/double-time BPM confusion and `analysisVersion` checking stay deferred (deferred-work.md).

### I/O & edge-case matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|----------|--------------|---------------------------|----------------|
| Happy commit | Analyzed harmonic candidate, freed deck stopped | Candidate loaded and playing on freed deck; plan recorded (HARMONIC or BPM_ONLY); `markPlayed` + `PoolStateRepository.upsert(exhausted=false)`; schedule republished for the freed deck | None |
| Pending lands in time | Best candidate unanalyzed, detection completes inside wait bound | Loading message on freed deck, then normal commit of that candidate | None |
| Pending times out | Detection exceeds wait bound | Candidate skipped (never committed unanalyzed); next ranked analyzed candidate commits | Skipped candidate visible in plan trail |
| Load failure | `deck.lastError` set after `load()` | Attempt flagged attempted-but-failed in the cycle plan; fall through to next-best | Playback unaffected, no hang |
| No good match | Nothing fits strict tolerances | Stepwise soften: widen BPM first, then relax key, then least-bad analyzed candidate as `LEAST_BAD` | Current track never fallback |
| Pool exhausted | All candidates excluded/failed/pending past waits | `markExhausted`; exhausted message surfaced; plan recorded with `exhausted=true`, no commit | Playing deck untouched |
| Freed deck busy | Freed deck not stopped | Cycle refuses up front; no state change | Refusal surfaced; nothing recorded as a commit |

### Code map

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/HarmonicBpmPicker.kt` — scoring + pool filtering; gains ranked output + softening ladder (`LEAST_BAD` emission); `purgeExpired` already inside
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/MixPlan.kt` — additive `CandidateRecord.attemptFailed` / `MixPlan.exhausted` fields
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/PoolStateRepository.kt` — `upsert`/`get`/`markExhausted` get first production callers; stale KDoc cleanup (deferred item)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/NoRepeatPoolRepository.kt` — `markPlayed` first production caller
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixCycleEngine.kt` — NEW: pick → gate → commit → fall-through engine
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` — sessionId origin, one-shot `requestMixCycle` entry, command dispatch, `publishScheduleIfDue` hook
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/audio/Deck.kt` — `canLoad`/`load`/`lastError` contract (no changes expected)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt` — message constants if needed
- `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt`, `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt` — construct picker/repositories/engine (wiring-only)
- Tests: `HarmonicBpmPickerTest.kt`, `MixPlanRepositoryTest.kt`, NEW `MixCycleEngineTest.kt`, `MixerControllerTest.kt`

### Design notes

- The ladder yields one ORDERED candidate list (stage order preserved, best→worst) so commit walks it and stops at the first successful load.
- Bounded wait: `ANALYSIS_COMMIT_WAIT_MS` default 10_000 (injectable), polling `AnalysisRepository` every 250 ms with `delay()` — a deadline-driven bounded wait at a known moment (Story 3.2's documented AD-20 allowance), not a cadence.
- `sessionId` is process-scoped until Story 4.1 persists sessions; document that in the controller KDoc.
- Exhausted plans use `chosenTrackId = -1L` (documented sentinel) since `MixPlan` requires the field.
- The engine runs on `Dispatchers.Default` via the controller scope; `Deck.load`'s bounded blocking join is accepted there (`onTrackTap` precedent). Never the audio thread.
- AD-18: the engine sits beside `MixerController` (same level, may touch `Deck`); picker/scoring stay commonMain-pure.

### Verification

**Commands:**
- `:sharedCore:jvmTest` — expected: green except the known-flaky polling-loop test (if it fails, verify against clean HEAD via `git stash --include-untracked`; never fix it here)
- `:platformAudio:desktopTest`, `:platformAudio:testDebugUnitTest`, `:composeApp:desktopTest` — expected: green
- `:platformAudio:assembleDebug`, `:composeApp:assembleDebug`, `:composeApp:compileKotlinDesktop` — expected: BUILD SUCCESSFUL

**Manual checks:**
- Grep the diff: no `System.currentTimeMillis`/`nanoTime` in new code, no `OVERRIDE` emission, no `.sq` changes, no SoundTouch/gain-passthrough edits.

## Dev Agent Record

### Implementation Plan

- Task 1: `rankCandidates` softening ladder in `HarmonicBpmPicker` — S0 ±10%+Camelot → S1 ±20%+Camelot
  (`WIDENED_BPM_TOLERANCE_FRACTION = 0.20f`) → S2 ±10% any key → S3 least-bad by BPM distance among
  analyzed candidates → stage-4 tail (pending, or all when no reference BPM); per-stage score-desc
  stable sorts; pure (records nothing); `pickNext` untouched.
- Task 2: additive `CandidateRecord.attemptFailed` / `MixPlan.exhausted` fields with defaults;
  round-trip + legacy-blob tests in `MixPlanRepositoryTest`.
- Task 3: NEW `MixCycleEngine` (jvmAndAndroidMain) — one-shot pick → gate → commit → fall-through
  cycle over the existing repositories/resolver lane; bounded analysis wait measured against the
  MASTER FRAME CLOCK (`AudioEnginePort.currentFrame()`, default 480_000 frames = 10 s @48 kHz);
  pool-state upsert at decision time (the `.sq` UPDATE is a silent no-op on a missing row);
  exhausted plan uses the `-1L` choice sentinel with `exhausted = true`; commit mechanics mirror
  `onTrackTap`'s load sequence exactly.
- Task 4: `MixerController.requestMixCycle(...)` — per-instance `sessionId = Uuid.random()` (the
  first production sessionId source), engine launched on the controller scope, engine events/outcomes
  translated into commands (loading message; on commit: clear → `DeckTrackLoaded` →
  `DeckAnalysisResolved` → `DeckPlaying` → `publishScheduleIfDue`, mirroring `onTrackTap`;
  exhausted/refusal messages as new `Command` constants); entry cancels the freed deck's stale
  automation-resume timers and any prior cycle.
- Task 5: composition-root wiring in `main.kt` + `MainActivity.kt` — picker + engine constructed
  from the same repositories/decode port everything else uses; injected into `MixerController`.

### Debug Log

- 2026-08-21 (session 1, manual dev after bmad-loop retired): Read all Code Map sources in full
  (picker, MixPlan, repositories, Deck, MixerController, AudioEnginePort, Command, resolver,
  CamelotWheel, AudioSource + existing picker/repository tests). Wrote RED tests for Task 1's
  `rankCandidates` softening ladder (6 new tests appended to `HarmonicBpmPickerTest.kt`).
  First gradle run blocked on JAVA_HOME — **correction to the note below**: Android Studio's JBR
  (Java 25) is REJECTED by Gradle 8.14.5 ("What went wrong: 25.0.2"); the working JDK is Gradle's
  auto-provisioned Adoptium 17 (`$env:USERPROFILE\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2`).
  RED run was interrupted by end of session; resumed session 2 same day.
- 2026-08-21 (session 2): RED confirmed for Task 1 (Unresolved `rankCandidates`), then GREEN:
  ladder implemented; one ladder-ordering test had a fixture bug (152 BPM candidate was within
  widened ±20% AND harmonic → legitimately stage 1; moved to 158 BPM ≈23% off). Task 2 RED/GREEN
  (legacy JSON blob inserted directly via `recordPlan` decodes false defaults). Task 3: engine +
  6 tests green after three fixes — (a) test-helper name clashes resolved by prefixing
  (`EngineFakeTrackDecoder`, `engineInMemoryDatabase`, `engineSource`; note PowerShell `-replace`
  is case-insensitive and briefly double-prefixed one rename); (b) fake decode streams drained in
  milliseconds so decks raced PLAYING→STOPPED — fixed with an always-full ring `{ _, _ -> 0 }`,
  which parks decode-ahead deterministically; (c) bounded-wait test hung because
  `cancelAndJoin` blocked ~35 s behind paced decode (switched to plain `cancel()`, orphaned-
  bounded-work precedent = Deck stuck-open) and an `.apply { this.advancePerCall = ... }`
  receiver-shadowing bug froze the fake frame clock (fixed via `this@Fixture`). Task 4 RED/GREEN:
  refusal assertion initially raced the async dispatch (wrapped in `waitUntil`) and the phantom
  playing-track id `1L` collided with the real inserted candidate row id `1L`, emptying the pool
  via the playing-track exclusion (tap now uses phantom id `101L`). Task 5 wiring hit the same
  `MixPlanRepository` package slip (it lives in `core.mixplan`, not `core.metadata`) plus a missing
  explicit `MixCycleEngine` import in both composition roots. Task 6: full suite green
  (43 suites / 354 tests / 0 failures / 0 skipped, parsed from JUnit XML); the known-flaky
  polling-loop test failed once and passed on rerun with zero code changes between runs — clean-HEAD
  comparison is not possible here because `57082f8` intentionally contains failing RED tests;
  treated as the documented pre-existing flake. Builds green; greps clean (only KDoc mentions of
  Story 3.6's future `MatchType.OVERRIDE`; no wall-clock calls; no `.sq`/SoundTouch/gain edits).
- 2026-08-21 (session 3, code-review patches): All 8 patch findings applied (P1 resume-timer
  cancels moved into the Committed branch only; P2 `try/catch` boundary around `engine.runCycle`
  with rethrown `CancellationException` + new `Command.MIX_CYCLE_FAILED_MESSAGE`; P3 planId now
  `$sessionId-cycle-$frame-$trackId`; P4 `chosenKey` taken from the landed analysis for
  pending→committed candidates; P5 one `loadAnalysis` per candidate via an id-keyed map +
  LadderInput carries its key + misaligned KDoc star fixed; P6 two new engine tests —
  timed-out-pending falls through to the next ranked ANALYZED candidate, and a frozen master
  clock expires the bounded wait via the new stalled-poll escape; P7 sprint-status.yaml
  mojibake+BOM repaired by cp1252 round-trip, story sub-checkboxes ticked, spec frontmatter →
  review; P8 stalled-poll escape in `awaitAnalysis` — N consecutive unchanged frame reads expire
  the wait, default 12 polls ≈3 s, injectable, pure liveness guard not a timing source). The
  happy-path pending test disables the escape (`maxStalledPolls = Int.MAX_VALUE`) because its
  fake clock never advances. Verification: targeted suites green; full matrix green on rerun —
  sharedCore jvmTest 278 tests / 0 failures / 0 skipped (parsed XML), testDebugUnitTest +
  platformAudio:test + composeApp:test + all four compile/assemble tasks BUILD SUCCESSFUL.
  FLAKE INVESTIGATION: the known-flaky polling-loop test failed repeatedly during this session,
  so it was A/B tested properly — clean HEAD (`c10f2ad`, throwaway worktree) passed twice while
  the patched tree failed 4×, then bisecting single files gave contradictory single-shot results,
  until a control probe showed CLEAN HEAD ALSO FAILING the same single-method run minutes later:
  the flake rate swings with machine state over time and every earlier "diff vs HEAD" sample was
  noise. The test never calls any changed code path (requestMixCycle is unreferenced by it);
  verdict: pre-existing environmental flake per its own documented thread-pressure history —
  left untouched per the story Never-list. Also: the session's own PS `Set-Content -Encoding
  utf8` edit briefly re-added a BOM to this story file; caught and stripped immediately
  (python round-trip), content verified intact.

### Completion Notes

- All six tasks done test-first; every AC exercised by tests named for it (ladder ordering,
  attempted-but-failed recording, legacy round-trip, gating/bounded wait/fall-through/survival/
  exhaustion/refusal, controller integration, both-target composition).
- AD compliance notes: bounded wait uses the master frame clock, never wall-clock (AD-20 spirit);
  the engine opens no private decode/sidecar path — detection kicks through the existing resolver
  lane and reads go through `AnalysisRepository` (AD-9/Story 2.2 contract); all state changes flow
  through the command pipeline so UI stays a pure projection (AD-3); pool-state upsert precedes any
  `markExhausted` UPDATE; the currently playing track can never be picked (excluded by identity)
  and exhaustion surfaces instead of dead air or a re-pick (AD-7).
- Deliberate scope boundaries honored: no skip/force override paths (3.6), no transition scheduling
  or envelope work (3.4), no SoundTouch/gain-passthrough changes, no `.sq` schema changes.

## File List

- sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/HarmonicBpmPicker.kt (modified — ranked-candidate ladder)
- sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/MixPlan.kt (modified — additive attemptFailed/exhausted)
- sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixCycleEngine.kt (new)
- sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt (modified — requestMixCycle integration)
- sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt (modified — POOL_EXHAUSTED_MESSAGE / MIX_CYCLE_REFUSED_MESSAGE)
- sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/mixplan/HarmonicBpmPickerTest.kt (modified — 7 new tests)
- sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/mixplan/MixPlanRepositoryTest.kt (modified — 2 new tests)
- sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixCycleEngineTest.kt (new — 8 tests)
- sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt (modified — 4 new tests)
- composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt (modified — wiring)
- composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt (modified — wiring)

## Change Log

- 2026-08-21: Story 3.3 implemented (Tasks 1–6, test-first). HarmonicBpmPicker gains the
  `rankCandidates` softening ladder (AD-7); MixPlan carries additive `attemptFailed`/`exhausted`
  (AD-6); new MixCycleEngine gates commits on completed analysis with a frame-clock-bounded wait,
  falls through failed loads to the next-best candidate, records every decision via
  MixPlanRepository, and marks pool exhaustion (AD-8/AD-7/AD-6); MixerController exposes
  `requestMixCycle` translating engine outcomes into commands with a per-instance sessionId
  (AD-3); both composition roots wire the new collaborators. Status → review.
- 2026-08-21: Code review (bmad-code-review, run inline — subagent infra returned empty payloads):
  8 patch findings all resolved, 2 deferred (deferred-work.md), 10 dismissed as noise; the one
  decision-needed finding (frozen clock ⇒ infinite bounded wait) resolved by Steve as the
  stalled-poll escape and implemented as a patch. sprint-status.yaml encoding repaired;
  spec frontmatter synced. Status → done.
