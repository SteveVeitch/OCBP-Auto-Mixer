# Run: CAP-3 truthful deck total (stories.yaml story 3) — 2026-11-09

## Summary
Ran bmad-build on story 3 of `spec-epic7-live-session-followups` (`Truthful deck total — readout equals decoded length`). Root-caused the readout's `totalFrames` source, implemented verified-decoded-length adoption at the controller's transport-sync publish with an invalidating memoized lane, red→green tested (5 CAP-3 tests), and landed everything green on the standing suites + four Android compile tasks, committed after a Blind-Hunter review pass whose findings were patched (one deferred with a seam decision recorded).

## Agents

### 🔧 build / primary agent (oneshot bmad-build run)
**Tools used:** read/grep/glob (many×), edit (13×), write (2×), shell (12×), subagent (3×), skill (2×)
**Files changed:** `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`, `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt`, `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/DeckState.kt`, `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt`, `_bmad-output/specs/spec-epic7-live-session-followups/stories/3-truthful-deck-total-readout-equals-decoded-length.md` (new), `_bmad-output/implementation-artifacts/deferred-work.md`
**Commands run:** `uv run --no-cache _bmad/scripts/render_skill.py` (bmad-build), gradle `:sharedCore:jvmTest` (filtered + full), `:platformAudio:desktopTest`, `:composeApp:desktopTest`, `:sharedCore:compileDebugKotlinAndroid`, `:platformAudio:compileDebugKotlinAndroid`, `:composeApp:compileDebugKotlinAndroid`, `:platformAudio:compileDebugAndroidTestKotlin` — all with `JAVA_HOME` = provisioned JDK 17 (`eclipse_adoptium-17-amd64-windows.2`); `git add/commit`.

#### Actions
- Step 1 (clarify): resolved the explicit spec-folder + story-id path from `stories.yaml` story id `3`; no story spec file existed → derived `3-truthful-deck-total-readout-equals-decoded-length.md`; confirmed this spec's stories are post-epic follow-ups (no sprint-status `story_key`), clean tree on `master`.
- Step 2 (plan): read SPEC.md + live-session-evidence CAP-3 table; two parallel explore subagents traced (a) the UI readout/strip-fraction paths and (b) the total's data sources on both targets; route gate = no intent gaps / nothing irreversible / small → oneshot; wrote the minimal spec.
- Oneshot implement: RED tests first (4 new `CAP-3` tests; 3 red / 1 fallback lock), then implemented in `MixerController.kt` — poll-site override preferring `AnalysisRepository.loadAnalysis(trackId).decodedTotalFrames`, per-deck memoized cache with eager invalidation (load child detect, scan detect, scan verify escalation) + bounded 5 s re-check catch-all (`MixCycleEngine.awaitAnalysis` lane), post-EOS state pass-through so the readout can't jump, KDoc contract on `Command`/`DeckState`.
- Review: Blind Hunter found 10 findings; classified → 8 patched (API-23 `removeIf` risk → iterator sweep; scan-arm invalidation alignment; cache comment honesty; EOS-test hardening; KDoc three-arm contract + planner-vs-state clarification; 5 s re-check coverage test added; spec latency note), 1 split verdict (defer 3 coverage items needing an `AnalysisRepository` seam), deferred entry appended.
- Finalize: spec `status: done` + Review Triage Log; final verification re-run green (803 shared-core / 0 failures); committed.

#### Narrative
The investigation proved the readout's drift is metadata-only (desktop file-length/bitrate estimate billing ID3 bytes as audio + VBR mis-estimation; Android container duration), while the truthful decoded length already existed in the sidecar and already drove the transition planner. The implementation chose the controller's existing 200 ms transport-sync publish as the single both-target adoption seam so `Deck`-side and `TransitionPlanner` semantics stay untouched, and guarded readback-facing races (post-EOS identity clear) that would otherwise swap the display total to the inflated header value the instant a track ends. The review pass hardened toolchain-level risk (interface default method vs minSdk 23) and test robustness before the commit.

### 🔍 explore subagents (2, parallel)
**Tools used:** grep/read/glob only.
#### Narrative
One mapped the Compose readout (`DeckColumn.kt:602`, `framesToMmSs`, `ProgressLine` denominators, `BlendTimingMarkers` flow) and consumers (projection, session, EOS); the other traced the total's writers (`Deck.load` → `TrackDecoder.totalFrames()`), per-platform sources (`DesktopDecodePort` CBR estimate / `AndroidDecodePort` KEY_DURATION), the analysis lane's verified counter (`sampleForAnalysis`/`verifyDecodedLength` → `decoded_total_frames`), and `TransitionPlanner.remainingAudibleFrames`' verified-basis discipline. Together they pinned the root cause and turned the spec's STEP 1 assumption into recorded fact.

### 🌐 general subagent (Blind Hunter review)
**Tools used:** git diff + file inspection.
#### Narrative
Context-free reviewer over the changed files; produced 10 findings with the required finding-floor arithmetic (N=5). All 10 were classified at source with verdicts in the spec's Review Triage Log; the process captured a real API-level runtime hazard that the compile-only Android verification could not catch.

## Test Results
✅ 803 shared-core tests passed, 0 failed (final post-review run; includes the 5 new CAP-3 tests — verified-preference, header fallback lock, EOS no-regression, no-stale-cache, bounded re-check convergence). ✅ `:platformAudio:desktopTest`, ✅ `:composeApp:desktopTest` (same run). One pre-patch full-suite run failed story 3.5's `the loop survives…` on a 5 s wall-clock wait (passes 3/3 isolated; unrelated to this change — recorded in the spec).

## Commits
- `a0e4548` fix(core): deck total readback carries the verified decoded length (CAP-3)

## Notes
- Deferred to `deferred-work.md`: invalidation-hook adoption-timing / repository-failure-swallow / read-count-cadence test coverage needs an `AnalysisRepository` extraction seam (concrete non-open class today) — decide before further display-side work.
- Left untouched untracked: `_bmad-output/routines/logs/cap2-story2-blend-readback-2026-11-09.md` (previous session's story-2 log, not part of this story).
- Not run: device/instrumented tests (no device attached this session; ART compile-check only, consistent with story 1/2 closeouts).
