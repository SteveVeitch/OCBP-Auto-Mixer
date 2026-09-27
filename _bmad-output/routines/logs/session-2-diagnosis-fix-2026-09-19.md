# Run: Session-2 Diagnosis Fix — 2026-09-19

## Summary
Diagnosed the session-2 root cause: corrupt/padded VBR tails (JLayer `LayerIIIDecoder` AIOOBE) threw out of the unguarded `sampleForAnalysis` drain, the whole detection pass returned `Failed`, nothing was persisted, and the Story 5-3 backfill gate re-escalated those tracks on every later load/scan. Implemented the three approved fixes (decode throw-guard, honest `Detected`-only-on-committed-write, waveform re-fetch when analysis lands mid-session), added regression tests, verified both test suites, and committed as `c6c0213`.

## Agents

### 🔧 Primary agent (build)
**Tools used:** Read (12×), Grep (5×), Edit (7×), Bash (7×), Todowrite (2×), Question (2×), Skill (1×), Write (1×)
**Files changed:** `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt`, `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt`, `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolverTest.kt`, `_bmad-output/routines/logs/session-2-diagnosis-fix-2026-09-19.md`
**Commands run:** `git status`, `git log --oneline -5`, `git diff --stat`, `git add` + `git commit`, `gradlew.bat :sharedCore:jvmTest --tests TrackAnalysisResolverTest`, `gradlew.bat :sharedCore:jvmTest`, `gradlew.bat :composeApp:desktopTest` — all with the Gradle-provisioned Temurin 17 `JAVA_HOME`

#### Actions
- Ruled out the schema/migration hypothesis: `waveform_overview` has existed in `CREATE TABLE analysis` since schema v3 (2.sqm); `saveAnalysis` merge-preserve writes correctly (AnalysisRepository.kt:16-41).
- Established the causal chain from the user's session-2 report: the 8h scan is the by-design 5-3 backfill gate (~2-4 min/track over ~120-190 pre-5-3 rows); Moulin Rouge re-detecting 3:45 with SYNC `--` = detection returned `Failed` (nothing persisted); DECK 2 SYNC-with-BPM-but-no-waveform = the engine path checks only `CURRENT_VERSION` (MixCycleEngine.kt:372-374, MixerController.kt:1900-1908) while the render path requires the waveform.
- Identified the smoking gun: `sampleForAnalysis`'s drain loop called `decodeNextChunk` without a throw guard, while `verifyDecodedLength` (patched 2026-09-16 for the same JLayer tail class) already guarded. A corrupt-tail track threw near the end of the ~4-min drain -> whole detection `Failed` -> row stayed `CURRENT_VERSION` + waveform null -> FAILED-BACKFILL escalation forever.
- User answers confirmed the asymmetry (Castles converged; Moulin Rouge was in the first 40-50% of scan order and still failed); user approved the three fixes, then approved both commit and run log.
- Fix 1 (`TrackAnalysisResolver.sampleForAnalysis`): both the 60s sampling loop and the full-stream drain now break on a decoder throw at the last good chunk, mirroring `verifyDecodedLength`; a first-chunk throw still fail-closes via the empty-samples check (line 266).
- Fix 2 (`detectAndPersist`): the sidecar save is no longer silently swallowed — `Detected` only when `saveAnalysis` committed, else `Failed`; the tag write remains best-effort either way so a future resolve can converge via the tag fast-path.
- Fix 3 (`App.kt`): waveform `LaunchedEffect` re-keyed on `(nowPlayingTrackId, bpm)` so an analysis landing after `DeckTrackLoaded` (via `DeckAnalysisResolved` writing bpm, DeckState.kt:60) re-fetches the strip.
- Added three regression tests in `TrackAnalysisResolverTest` reusing the existing `ThrowingTailDecodePort` fake: tail-throw converges + persists waveform + counts verified frames (zero pacing); first-chunk throw stays fail-closed; delayed sidecar write (analysis table dropped on a raw driver, MigrationTest pattern) returns `Failed`.
- Ran the targeted test, then the full `:sharedCore:jvmTest` and `:composeApp:desktopTest` suites — all green.
- Committed as `c6c0213`.

#### Narrative
This session carried forward the session-2 investigation, delivered the confirmed root-cause narrative, and landed the user-approved fix set. The decisive move was recognising that the same JLayer corrupt-tail class already guarded in `verifyDecodedLength` was unguarded in `sampleForAnalysis`'s drain — converting a one-time tail annoyance into a permanent FAILED-BACKFILL track — and the silent `runCatching { saveAnalysis }` + one-shot waveform fetch compound the symptom on top of it. All three fixes were pinned by regression tests before the full build/test pass.

## Test Results
✅ `TrackAnalysisResolverTest` (targeted): 3/3 new regressions pass.
✅ `:sharedCore:jvmTest` full suite: PASS (3 new tests included).
✅ `:composeApp:desktopTest`: PASS (App.kt re-key compiles and existing desktop tests green).
No failures.

## Commits
- `c6c0213` Diagnosis fix 2026-09-16 (session-2): corrupt-VBR-tail detection no longer aborts, honest Detected only on committed sidecar write, waveform strip re-fetches when analysis lands mid-session (5-3/5-4)

## Notes
- Fix 3 covers the analysis-lands-after-load case via `bpm`. A rare bpm-null-but-waveform-present successful detection (undetectable tempo) would not re-key the strip — accepted as out of scope; would need a DeckState analysis-finished flag.
- The remaining 8-hour one-time scan cost is by-design backfill, not a hang. DECK-2's "BPM but no waveform" was a pre-5-3 tag-hit row needing its backfill pass; with Fix 1 such rows now converge.
- Known warning (pre-existing, untouched): MixerController.kt:464 unnecessary `!!`.