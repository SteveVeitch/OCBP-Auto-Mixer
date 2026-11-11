# Run: Story 8-2 Owner calibration storage + Effective Grid resolution — 2026-11-11

## Summary
Implemented `_bmad-output/implementation-artifacts/8-2-owner-grid-persistence.md` end to end in `sharedCore`: the two additive presence-gated owner documents on the versioned `analysis` row (AD-29, `7.sqm` v7→v8 migration, no `CURRENT_VERSION` bump), the guarded owner-document writes with atomic phrase re-base + cue re-snap, the `OwnerDocumentWriter` orchestration (±2% exact-Long bound, pre-anchor lattice lock), the four pass-through commands, owner-aware resolver maintenance (Never-Overwritten Rule, no refresh loops), and Effective Grid resolution into `DeckState.beatGrid` at load/arm time. `composeApp` untouched; nothing committed (parent session owns version control).

## Agents

### 🔧 dev subagent (bmad-dev-story, dispatched by parent session)
**Tools used:** read (25×), edit (30×), write (7×), shell/gradle (14×), grep (6×), glob (1×), skill (1×)
**Files changed:**
- `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Analysis.sq` (2 BLOB columns + `insertOrReplace`/`selectByTrackId` + `updateOwnerGridCalibration`/`updateOwnerCueDoc`)
- `sharedCore/src/commonMain/sqldelight/migrations/7.sqm` (new, v7→v8)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/AnalysisResult.kt` (trailing-defaulted `ownerGridCalibrationDoc`/`ownerCueDoc`)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/PhraseMapDoc.kt` (`ownerRebasedMarker` + pure `rebasedTo`)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/OwnerGridCalibrationDoc.kt` (new; + `OwnerGridCalibrationRequest`, `effectiveGridOf`, `ownerGridOf`)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/OwnerCueDoc.kt` (new; `snapped`, `phraseReadingOf`)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt` (4 pass-through owner commands)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerReducer.kt` (global pre-guard no-op handling + exhaustive arms)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/AnalysisRepository.kt` (merge-preserve + 4 guarded owner writes over `ownerRowUnchanged`)
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/metadata/OwnerDocumentWriter.kt` (new)
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt` (`Instant`/`Detected.effectiveGrid`, effective-grid phrase validation, owner-aware detect/refresh/promotion)
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` (4 owner entry points; load ×2 / arm / pre-roll dispatch the Effective Grid)
- Tests: `OwnerDocumentsTest.kt` (new, 17), `OwnerDocumentWriterTest.kt` (new, 11), `AnalysisRepositoryTest.kt` (+7), `MigrationTest.kt` (+1 case + chain assertions), `TrackAnalysisResolverTest.kt` (+7), `MixerReducerTest.kt` (+1), `MixerControllerTest.kt` (+3); 3 seeded `insertOrReplace` call sites updated
- `_bmad-output/implementation-artifacts/8-2-owner-grid-persistence.md` (task checkboxes + Dev Agent Record + File List; frozen sections untouched; status left `in-progress` for the parent's review loop)

**Commands run:** `.\gradlew.bat :sharedCore:jvmTest` (full, ×3), `--tests` filtered runs (OwnerDocumentsTest, OwnerDocumentWriterTest, AnalysisRepositoryTest+MigrationTest, MixerReducerTest, TrackAnalysisResolverTest, MixerControllerTest), `:sharedCore:compileDebugKotlinAndroid`/`compileKotlinJvm`, `:composeApp:desktopTest`, `:composeApp:compileDebugKotlinAndroid` — all with `JAVA_HOME` = the provisioned JDK 17.

#### Actions
- Loaded the spec + every Code Map anchor (Analysis.sq, migrations, AnalysisResult/BeatGridDoc/PhraseMapDoc/OutroAnatomyDoc, AnalysisRepository, TrackAnalysisResolver, MixerController/Reducer/Store/Command, all 7 test files) before writing code.
- Red-green: each task's tests written with the change; caught and fixed a real contract gap mid-run (the phrase re-base could emit a boundary violating the doc's own span invariant — added the per-boundary span guard).
- Explicitly left the schedule publisher and the planner's outgoing-grid reads on the committed grid (the spec's Design Notes interim scope, closed in 8.6); no scheduler/picker/no-repeat/AD-8-gate/MixPlan/audition changes; no composeApp changes.

#### Narrative
Followed the spec as sole source of truth, implementing storage-first then doc types, repository guard template, writer orchestration, command plumbing, resolver owner-awareness, and controller dispatch. Key decisions recorded in code comments: `OwnerDocumentOutcome.Rejected.MALFORMED_REQUEST` added for a negative anchor (the matrix's named outcomes kept exact); idempotent clears short-circuit so an uncalibrated row never gains a spurious owner-rebased marker; engine re-bases never stamp `ownerRebasedMarker` (owner-action provenance only); `detectAndPersist` computes `Detected.effectiveGrid` from the post-save row because the in-memory result never carries owner docs. Verified by the spec's three gradle commands plus class-level filtered runs; one pre-existing timing-sensitive Story 5_11 CUE test flaked once in a full run and passed on every repeat (documented, not touched).

## Test Results
✅ `:sharedCore:jvmTest` full suite green (~830 tests, 0 failures on final runs; 1 transient pre-existing flake noted above). New/updated classes green individually: OwnerDocumentsTest 17, OwnerDocumentWriterTest 11, AnalysisRepositoryTest 23, MigrationTest 8, MixerReducerTest (all), TrackAnalysisResolverTest 61, MixerControllerTest 244. ✅ `:composeApp:desktopTest` green. ✅ `:composeApp:compileDebugKotlinAndroid` green.

## Commits
No commits this session (parent session owns version control).

## Notes
- Story status left `in-progress` with a complete Dev Agent Record; the parent session owns the review-loop transition and `review_loop_iteration`.
- Interim scheduler state (per spec): owner-calibrated outgoing tracks plan on the committed grid until 8.6 rewires the planner reads; the re-based phrase doc decodes absent there — defined ENH FR-7 degradation, no stall/dead air.
- The ±2% bound is inclusive at exactly 2% (`50·Δ ≤ current`); the pre-anchor rejection reason is `PRE_ANCHOR`; 8.5 owns cue microcopy, 8.6 owns cue honoring.
