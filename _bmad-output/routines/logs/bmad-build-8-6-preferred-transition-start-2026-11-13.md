# Run: bmad-build story 8-6 preferred-transition-start — 2026-11-13

## Summary
Ran the full bmad-build workflow for Epic 8 Story 8.6 (Preferred Transition Start in the AD-28 scheduler): spec planning (step-02, ~2.5k tokens, owner-approved at CHECKPOINT 1 "keep full"), implementation via a dispatch subagent, a two-loop 3-layer review (36 findings total), the owner's failure-MODE classification ruling (frozen rows amended), 13 applied patch groups, 1 defer ledgered, and the workflow commit. Fresh full runs green: sharedCore 906 tests + desktop 645, 0 failures; Android compile green.

## Agents

### 🔧 build orchestrator (GLM-5.3-Flash, this session)
**Tools used:** shell (~25×), read (~25×), edit (~25×), write (2×), grep (~12×), subagent (11×), question (3×), skill (2×)
**Files changed:** `_bmad-output/implementation-artifacts/8-6-preferred-transition-start-in-the-ad-28-scheduler.md` (spec + triage + change log + Dev Agent Record/File List/Change Log), `_bmad-output/implementation-artifacts/sprint-status.yaml` (8-6 entry: in-progress → review → done), `_bmad-output/implementation-artifacts/deferred-work.md` (VG2 entry)
**Commands run:** `git status/log/diff/add/commit`, `.\gradlew.bat :sharedCore:jvmTest :composeApp:desktopTest :composeApp:compileDebugKotlinAndroid` (3 runs: final 906/645 tests, 0 failures), `uv run --no-cache render_skill.py`

#### Actions
- Step-01/02: epic-8 context still valid; 8-5 continuity in context; two explore subagents (the AD-28 scheduler map — `StructureAwareTransitionPlanner.decide()`, the MixPlan Recorded-clause structure, the 8-2 interim's exact site; the 7.1/7.4/7.5/8.2 + PRD/AD-30 scheduler contracts). Wrote the spec; CHECKPOINT 1: owner kept the full spec, approved.
- Step-03: baseline `8a62c8c`, dispatched implementation, verified the full diff (planner cue block, controller Effective-Grid rewiring, additive MixPlan fields, 17 tests), matrix-audited, re-ran all three gates (sharedCore 901 → 904).
- Step-04 loop 1: three review layers (18 findings) → 1 intent gap (P1: the frozen matrix's flat "S unreachable" trigger vs the code's failure-MODE classification — the two matrix rows collide on the S-unreachable-with-compressed-fit cell), 7 patch groups, 3 rejections; loop counter → 1.
- P1 loopback: the owner ruled option A (the failure-MODE classification stands — compression-only whenever a compressed envelope at the cue fits; frozen rows amended; Spec Change Log entry written). Code not reverted (it already matched).
- Patches + loop 2: re-engaged the dispatch subagent twice (7 + 6 patch groups); fresh full verification (906/645, 0 fails); loop-2 review (18 findings — the edge-case walk found every path handled): 12 patch items, 1 defer (VG2: prompt-rebuilt cue provenance), 4 rejections.
- Step-05: spec + tracker → done; workflow commit `a02e68a` (no push; `.gitignore`/`graphify-out` left out).

#### Narrative
The story closed the last committed-grid consumer (the planner's outgoing reads) and made the owner cue the scheduler's preferred Alignment Point candidate under AD-30's feasibility rules. The decisive review finding was the frozen matrix's internally contradictory not-honored classification — resolved by the owner's failure-MODE ruling with the rows amended. The byte-identical invariant was preserved by construction (the default search falls through untouched on a failing cue).

### 🌐 explore: AD-28 scheduler map (step-02)
**Key output:** `StructureAwareTransitionPlanner.decide()` (the one AD-28 owner, 4-class precedence, byte-identical MVP delegation at L122-127), `MixPlan.structureSchedule`/`StructureScheduleDecision` (the Recorded-clause pattern), the arm site's single row read (the cue doc rides it), the 8-2 interim's exact lines, the test classes + the 7.1 record-assertion pattern.

### 🌐 explore: scheduler contracts (step-02)
**Key output:** 7.1's precedence + conversion-once + control-thread rules; 7.5's S/A/E math, the 4-class order, the outcome/reason vocabulary, the BlendTimingMarkers contract; 7.4's delivery boundary (plan coordinates only); 8.2's interim + the deferred findings (past-EOF cue, degenerate reading, finding-15/D1); AD-30's exact predicate + the rejected alternatives.

### 🔧 build/dispatch subagent (implementation + 3 patch rounds, ses_e2cc220c…)
**Files changed:** MixPlan.kt, StructureAwareTransitionPlanner.kt, MixerController.kt, OwnerCueDoc.kt (KDoc), StructureAwareTransitionPlannerTest.kt, AudibleBlendTimingTest.kt, MixerControllerTest.kt, MixPlanSerializationTest.kt + story/tracker bookkeeping
**Result:** the cue-first-but-feasibility-gated evaluation (honored → the default search skipped; not honored → the reason + the untouched search), the Effective-Grid outgoing reads with `ownerGridUsed` stamping, the four additive MixPlan fields, 22 new tests across four classes; suites green throughout.

### 🌐 review layers: blind-hunter / edge-case-hunter / verification-gap (loop 1 ×1, loop 2 ×1 each)
**Output:** loop 1: 18 findings (P1 intent gap; BH-3/4/5/6/9-14 patches; BH-7/8/15 + ECH-2 rejections). Loop 2: 18 findings (the edge-case walk found every path handled; BH2-6/7/8/9/10/11/13 + VG2 patches; BH2-5/12/15/16 rejections; VG2-main deferred).

## Test Results
✅ Final fresh runs: sharedCore 906 passed / 0 failed (`:sharedCore:jvmTest`), composeApp 645 / 0 (`:composeApp:desktopTest`), `:composeApp:compileDebugKotlinAndroid` BUILD SUCCESSFUL. Intermediate: 901 (implementation), 904 (loop-1 patches).

## Commits
- `a02e68a` — story 8-6: preferred transition start in the AD-28 scheduler — the cue-first AD-30 evaluation with the failure-MODE not-honored classification, the Effective-Grid outgoing reads (8-2's interim closed), the four additive MixPlan provenance fields; owner ruling recorded; 3-layer reviewed loop 1 + loop 2 (13 patch groups, 1 defer), suites green (906 + 645 tests, 0 failures).

## Notes
- The foreign `.gitignore` modification + untracked `graphify-out/` (graphify tooling) were excluded from the diff and the commit per the owner's instruction.
- VG2 defer (prompt-rebuilt cue provenance) is in deferred-work.md with the settling fixture direction; it sits in the same App-root verification family as 8-5's two entries.
- 8-2's finding-15/D1 (outro-refresh capture-grid filter vs owner-rebased frames) remains the defined ENH FR-7 degradation — explicitly out of 8.6's scope and still ledgered.
- Story 8.7 (failure-class regression + cross-target parity) is Epic 8's last story.
