---
title: 'Owner calibration storage + Effective Grid resolution (Epic 8, story 8.2)'
type: 'feature'
created: '2026-11-11'
status: 'done'
route: 'dispatch'
review_loop_iteration: 0
baseline_commit: a5fb37a59b81a4c5e05030ebfa9c0824c8776b37
context: []
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** Epic 8's editor scaffold (8-1) can only render the engine's committed documents — there is nowhere to store an owner's grid calibration or cue, and nothing resolves an owner-confirmed grid into the engine at load, so the owner's ear cannot become the ground truth for scheduling (AD-29/AD-30, OGC FR-3/4/5/7/10/11/13).

**Approach:** sharedCore-only foundation: two additive, presence-gated, nullable owner documents on the versioned `analysis` row (`owner_grid_calibration_doc`, `owner_cue_doc` — the `waveform_overview` precedent, NO `CURRENT_VERSION` bump), guarded owner-document writes (the 7.3 template) that atomically re-base the phrase map and re-snap the cue, Effective Grid resolution into `DeckState.beatGrid` at load (owner grid trusted, committed grid otherwise), and command plumbing for the 8.3/8.5 UIs per the AD-3 pipeline. `composeApp` stays untouched — 8.3 owns the primitives UI + SAVE button, 8.5 the cue authoring, 8.6 the scheduler cue consumption.

## Boundaries & Constraints

**Always:**
- Storage shape per AD-29: nullable doc BLOBs on the `analysis` row; `7.sqm` additive migration (the 6.sqm pattern); owner docs held as opaque `List<Byte>` on `AnalysisResult` (structural-equality precedent) with fail-closed typed decode; Owner-Authored Marker constants key the Never-Overwritten Rule.
- Every owner write is atomic + expected-row-guarded (version + waveform + full-row equality, `updateOptionalStructureIfUnchanged`'s template): a calibration save writes owner doc + re-based phrase doc + re-snapped cue doc together or nothing; clear paths remove in one write; latest calibration wins.
- Geometric phrase re-base only: boundaries = effective-grid anchor + preserved block chain (barCount·4·bar), labels + barCounts retained, embedded grid fields updated, `ownerRebasedMarker` set; no raw signals, no analysis pass; the outro doc is never touched by re-basing (Mix-Out Point survives).
- Effective Grid = owner calibration when present (trusted — no confidence fallback, no AD-8 wait), else the committed grid; resolved into `DeckState.beatGrid` at load via `DeckAnalysisResolved` (manual load ×2 + arm-time dispatch + arm-time pre-roll), generation-guarded by the existing stale-guard; never a live mutation of a playing deck — an edit on an active track applies at its next load and never re-plans an armed/in-flight cycle.
- All writes control-thread-only (controller methods / writer); UI never touches the repository for writes. BPM/key tag behavior unchanged; owner edits never written to tags; no changes to the audio-facing snapshot beyond what `DeckAnalysisResolved` already carries.
- Never-Overwritten Rule in every engine write path: detection saves merge-preserve owner columns; promotion/refresh writes never set owner columns and their dependent-doc validation decodes against the Effective Grid; on owner-calibrated rows a phrase-doc write is re-based onto the Effective Grid (or the existing owner-re-based column is preserved verbatim); the `Instant` refresh flags must not loop on an owner-calibrated row.
- Micro-stretch bound validated at storage: |new interval − current effective interval| ≤ 2% (exact Long math), else the save is rejected with nothing written.
- Cue semantics per AD-30: the save request carries the owner's exact raw frame; storage snaps it to the containing bar line of the Effective Grid (bar-lane class) + records the phrase-block reading; a raw frame before the grid anchor is rejected (lattice-locked — 8.5 owns the microcopy); one cue per track; clearing removes; re-snap on grid change keeps the exact frame.

**Never:**
- No `CURRENT_VERSION` bump; no raw signals persisted; no Suggest-candidates doc (8.4's); no scheduler/picker/no-repeat/AD-8-commit-gate change; no cue honoring in the planner (8.6's); no MixPlan changes (8.6's); no audition transient (8.3's — load-time resolution takes no override parameter yet).
- No composeApp changes: no primitives UI, no SAVE/REVERT, no cue button, no editor-model changes (8-1's read-only scaffold keeps rendering committed docs); the 8-1 open owner item (disabled entry visibility) stays open for 8-3.
- No calibration without analysis: owner writes require a row with a decodable committed grid (the Effective Grid exists); corrupt/hostile owner BLOBs decode fail-closed to absent, never crash.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|----------|--------------|---------------------------|----------------|
| Save calibration | analyzed row, calibration within bounds | owner doc + phrase re-based onto the new Effective Grid + cue re-snapped (exact frame intact) in one guarded write; committed grid doc untouched; outcome `Saved` | N/A |
| Save calibration, interval drift | new interval outside ±2% of the current effective interval | `Rejected(bound)`; nothing written | N/A |
| Save cue, pre-anchor | raw frame < effective grid anchor | `Rejected(preAnchor)`; nothing written (8.5 owns microcopy) | N/A |
| Save cue | raw frame ≥ anchor | cue doc: exact frame + snapped bar line + bar index + phrase reading (nullable when no phrase map); one per track | N/A |
| Re-save calibration | owner doc exists (latest wins) | replaces owner doc; phrase re-based onto the new grid; cue re-snapped; cue's exact frame unchanged; if the cue now sits pre-anchor its snapped reading reads null (honest "before bar 1"), never silently removed | N/A |
| Clear calibration | owner doc exists | owner doc removed + phrase doc re-based back onto the committed grid + cue re-snapped, one write | N/A |
| Row changed under the save | concurrent promotion/refresh between load and write | guarded write refuses; outcome `Discarded`; caller may retry | N/A |
| Engine writes on owner-calibrated row | detection save / marker repair / phrase refresh / promotion | owner columns preserved; phrase writes re-based onto the Effective Grid or kept verbatim; validation decodes against the Effective Grid; no refresh loop | N/A |
| Load owner-calibrated track | resolve() / arm-time | `DeckAnalysisResolved` carries the owner grid (trusted, no AD-8 wait); merely-playing deck's `beatGrid` never mutates | N/A |
| No owner documents | uncalibrated row | every read, write, resolution, and dispatch byte-identical to pre-editor behavior (OGC FR-13) | N/A |
| Hostile/corrupt owner BLOB | oversized/garbage column bytes | fail-closed decode → absent → committed grid; never a crash | N/A |

</frozen-after-approval>

## Code Map

- `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Analysis.sq` — table `analysis` L1-43; `insertOrReplace` L45 (13 binds), `selectByTrackId` L88, guarded-update queries L63-86; add 2 nullable BLOB columns to CREATE TABLE + `insertOrReplace` + `selectByTrackId`, plus `updateOwnerGridCalibration` (owner doc + phrase + cue, version-guarded WHERE) and `updateOwnerCueDoc`. Test seeds calling `insertOrReplace` with all binds must gain the new params: `AnalysisRepositoryTest.kt` L339/L367, `TrackAnalysisResolverTest.kt` L1620.
- `sharedCore/src/commonMain/sqldelight/migrations/7.sqm` (new) — two `ALTER TABLE analysis ADD COLUMN … BLOB` (exactly `6.sqm` L5-8); `MigrationTest.kt` proves v6→v7 by hand-building the v6 `analysis` table then `AppDatabase.Schema.migrate` (the v1→v2 pattern, L20-40).
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/AnalysisResult.kt` — `CURRENT_VERSION = 3` L104; add trailing-defaulted `ownerGridCalibrationDoc: List<Byte>?`/`ownerCueDoc: List<Byte>?` (the L58-60 doc-field precedent; equality feeds the guarded-row check at `AnalysisRepository` L39/L66).
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/BeatGridDoc.kt` — `GridSource` L69, invariants + fail-closed `decode` L116/L147 — the doc-type template (marker presence check, `encodeDefaults`, bounded JSON).
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/PhraseMapDoc.kt` — boundaries L20-24, embedded grid L16-17, `isCompatibleWith` L65-68 (the geometry-validation precedent); add `ownerRebasedMarker: String? = null` + pure `rebasedTo(grid: BeatGrid)`.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/` NEW `OwnerGridCalibrationDoc.kt` + `OwnerCueDoc.kt` — the two docs (marker consts, provenance, invariants, encode/decode), the `OwnerGridCalibrationRequest` carrier, and the pure `effectiveGridOf(AnalysisResult): BeatGrid?` resolution helper (owner doc → `BeatGrid(anchor, interval)` when valid, else `analysis.beatGrid`).
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/AnalysisRepository.kt` — `saveAnalysis` L104-140 (merge-preserve pattern — extend to owner columns), guarded template L30-50 (`transactionWithResult` + version/waveform/full-row-equality guard), `promoteMeasuredStructureIfUnchanged` L56-79; add guarded owner writes: `saveOwnerGridCalibrationIfUnchanged`, `saveOwnerCueIfUnchanged`, `clearOwnerCueIfUnchanged`, `clearOwnerGridCalibrationIfUnchanged`.
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/metadata/OwnerDocumentWriter.kt` (new) — the 8.2 orchestration over the repository: validate bound/lattice, compute re-base + re-snap + provenance stamp, guarded write, `Saved`/`Rejected(reason)`/`Discarded` outcomes; injectable clock for `timestampMs` (jvmAndAndroidMain per the `TrackAnalysisResolver` placement rationale).
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt` — `Resolution` L87-108 (add effectiveGrid to `Instant`/`Detected`, defaulted), refresh flags L91-97 (`phraseRefreshNeeded` decodes against the effective grid), `resolve()` L174-277, `detectAndPersist` L381-499, marker repair L537-559 + phrase validation L560-573 + promotion L621-675 (owner-aware per the matrix).
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` — load dispatch L1284/L1311 (`DeckAnalysisResolved(… resolution.result.beatGrid)` → effective grid), arm-time dispatch L2915-2923 + pre-roll L2949-2951 (same), activation epochs L1354-1377 (`isTrackActiveLocked` = deck/armed/in-flight — read-only reference for the active-track discipline), `onScanLibrary` L2095-2154 (the controller-method side-effect template: dispatch + repo writes on the control thread).
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt` — sealed interface L14; `DeckSeekRequested` L297 is the pass-through-command precedent.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerReducer.kt` — global commands handled pre-deckId-guard (L60/L104); per-deck pass-through at L361; `DeckAnalysisResolved` population L282-295 (`deck.copy(bpm, beatGrid)` under the `nowPlayingTrackId == trackId` stale-guard) — unchanged; new owner commands pass through here.
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/metadata/` — `AnalysisRepositoryTest.kt` (in-memory fixture L14-23; guarded-write/stale-row test shapes L514-560), `MigrationTest.kt`; `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerReducerTest.kt` L317 (pass-through test shape); `MixerControllerTest.kt` (controller fixture `fx.analysisRepository`).

## Tasks & Acceptance

**Execution:**
- [x] `sharedCore/src/commonMain/sqldelight/migrations/7.sqm` + `Analysis.sq` -- two additive BLOB columns (CREATE TABLE + `insertOrReplace` + `selectByTrackId`) and the two owner update queries -- storage shape per AD-29; extend the 3 test seeds' `insertOrReplace` binds; add the `MigrationTest` v6→v7 case (columns exist, v6 rows survive). *(Done 2026-11-11: `7.sqm` migrates v7→v8 — the file-number→version offset the 6.sqm precedent establishes; the MigrationTest case hand-builds the v7 table and proves columns exist + v7 rows survive, and the full v1→current chain test asserts both new columns.)*
- [x] `OwnerGridCalibrationDoc.kt` + `OwnerCueDoc.kt` (new, `analysis/`) -- the two @Serializable docs (anchor/interval in 48 kHz source frames, primitives applied, prior grid fingerprint, timestamp, Owner-Authored Marker; cue exact frame + nullable snapped bar/phrase reading + marker), invariant-checked fail-closed encode/decode, `effectiveGridOf`, `OwnerGridCalibrationRequest` -- doc round-trip/invariant tests (new `OwnerDocumentsTest.kt`).
- [x] `PhraseMapDoc.kt` -- `ownerRebasedMarker` field + pure `rebasedTo(grid)` preserving labels/barCounts/block chain, updating the embedded grid, fail-closed on a non-lattice doc -- rebase unit tests incl. empty/absent-grid passthrough.
- [x] `AnalysisResult.kt` -- trailing-defaulted owner-doc fields -- compiles everywhere, no construction-site churn.
- [x] `AnalysisRepository.kt` -- merge-preserve owner columns in `saveAnalysis`; the four guarded owner write methods (the L30-50 template; calibration write sets owner doc + phrase + cue together) -- repository tests: atomic rebase/resnap visibility, guarded-drift refusal, latest-wins, clear-removes, merge-preserve under a detection save, restart-survival via reload.
- [x] `OwnerDocumentWriter.kt` (new, `metadata/` jvmAndAndroidMain) -- bound (±2%, Long math), lattice lock, re-base + re-snap computation, provenance stamping, outcomes -- writer tests incl. pre-anchor cue rejection, re-snap-degenerate cue (snapped reading → null, frame intact), clear re-bases the phrase back onto the committed grid.
- [x] `Command.kt` + `MixerReducer.kt` -- `OwnerGridCalibrationRequested`/`OwnerGridCalibrationCleared`/`OwnerCueRequested`/`OwnerCueCleared` (request payloads; global pre-guard handling) as pure pass-throughs -- `MixerReducerTest` cases per the L317 shape.
- [x] `TrackAnalysisResolver.kt` -- `Instant`/`Detected` carry the effective grid (defaulted; `resolve()` fills from the owner-aware row, `detectAndPersist` from the post-save row); `phraseRefreshNeeded` + `refreshStructureIfNeeded` validation/repair and `promoteIfEligible` phrase writes evaluate against the Effective Grid (owner rows never refresh-loop; marker repair preserves owner-dependent docs; promotion persists its phrase re-based onto the Effective Grid) -- resolver tests: owner row no-loop, promote-on-owner-row preserves owner docs + re-based phrase, uncalibrated byte-identical.
- [x] `MixerController.kt` -- four entry points (`saveOwnerGridCalibration`, `clearOwnerGridCalibration`, `saveOwnerCue`, `clearOwnerCue`: dispatch the command for the AD-3 record, then run the writer control-thread, returning its outcome); load dispatch (L1284/L1311) + arm dispatch (L2916-2923) + pre-roll (L2949-2951) resolve the Effective Grid -- controller tests: save-on-merely-playing deck leaves `DeckState.beatGrid` untouched until next load; a subsequent load dispatches the owner grid; uncalibrated dispatch byte-identical.

**Acceptance Criteria:**
- Given an analyzed track, when a calibration within the ±2% bound is saved, then the owner doc, the re-based phrase doc (boundaries = owner anchor + block·4·bar, labels retained, `ownerRebasedMarker` set), and the re-snapped cue become visible together atomically, the committed grid document is untouched, and the write survives kill/restart.
- Given an owner-calibrated track, when it is next loaded (tap or arm), then `DeckState.beatGrid` resolves from the owner grid — trusted, no confidence fallback, no AD-8 wait — while a merely-playing deck keeps its loaded grid and no armed/in-flight cycle is re-planned.
- Given an owner-calibrated row, when any engine write path runs (detection save, marker repair, refresh, promotion), then owner documents are never overwritten or cleared and dependent-document validation and phrase writes evaluate against the Effective Grid, never the committed column.
- Given a cue, when the grid changes, then the cue's snapped bar/phrase reading is recomputed in the same atomic write and its stored exact frame never moves; clearing removes the doc; one cue + one calibration per track, latest wins.
- Given a track with no owner documents, when scheduling-relevant reads, engine writes, and loads run, then behavior is byte-identical to pre-editor behavior (OGC FR-13); corrupt owner BLOBs fail closed to absent.

## Implementation Notes

## Spec Change Log

## Review Triage Log

<!-- Step-04 review (2026-11-11): Blind Hunter (14), Edge Case Hunter (4), Verification Gap (1
     pre-verified + 2 other). One row per finding; verdicts rendered after verification at the
     cited locations. -->

| # | Finding (layer) | Verdict | Evidence |
|---|---|---|---|
| 1 | Promotion blanks a valid owner-re-based phrase doc when the fresh derivation is empty (BH/ECH) | medium | Verified: `promoteIfEligible`'s measured branch sends `phrase.boundaries.isEmpty()` unconditionally to `promoteMeasuredStructureIfUnchanged`, which overwrites the phrase column — the owner-re-based doc (decoded fine against the Effective grid) is replaced by a confidence-zero marker, contradicting the refresh path's own preserve semantics for the identical row state. Reachable: a confident-beat/low-phrase capture on an owner row. |
| 2 | `publishScheduleIfDue` still reads the committed grid — loaded calibrated deck runs DeckState (owner) vs schedule (committed) lattices (BH/ECH/VG-other) | medium | Verified at MixerController.kt:590: the publisher builds the deck's bar-target segment from the row's committed grid and republishes immediately after the effective-grid dispatch — the deck's live schedule (skip re-pick boundaries, beat clock) rides the pre-calibration lattice while `DeckState.beatGrid` and JogBendMath ride the owner grid. Not covered by the spec's declared interim scope (which named only the planner's outgoing reads). |
| 3 | The four controller owner entry points run the writer inline on the caller's thread (BH) | medium | Verified: plain `fun`s calling the writer synchronously (two full-row loads + a guarded transaction) — every other repository-touching controller path (`onScanLibrary`, the load lane, the arm path) launches on `scope`; the KDoc's "inline exactly like the other controller side-effect methods" is inaccurate, and 8-3's UI would inherit main-thread DB work. |
| 4 | Degenerate committed grid mishandled: interval-0 grid yields misleading `INTERVAL_BOUND`; `saveCue` on a 0-interval grid stores an un-snap-able null-reading cue as `Saved` (BH) | low (interval-0) / false (negative anchor) | Verified: `fromBpm` writes an interval-0 sentinel for a BPM-less detection, and `ownerRowUnchanged`/`effectiveGridOf` null-check only — calibration then rejects with `INTERVAL_BOUND` (should be no-usable-grid) and `saveCue` saves a cue whose snapped reading can never exist. The negative-anchor sub-claim is unreachable: every committed-anchor producer (`fromBpm` 0, doc invariants ≥0, marker repair's ≥0 gate, `rescaleGridPhase` ≥0) keeps anchors non-negative. |
| 5 | A calibrated row whose committed-grid columns get blanked can never be cleared (BH) | false | Unreachable via production paths: owner writes require an Effective Grid (non-blanked columns), owner rows are current-version+waveform so `detectAndPersist` never routes them, the tag fast-path runs only on a null row, and the range-corrected save carries `cached.beatGrid` (non-null) — no production save can blank the columns beneath owner docs. Future version-bump routing could reach it; noted for 8.6's scope, not this story. |
| 6 | Inconsistent outcome semantics across save/clear paths (missing row → Rejected vs Discarded; clearCue does a full write on a cueless row) (BH) | low | Verified in `OwnerDocumentWriter`: `saveGridCalibration` rejects on a missing row while `clearGridCalibration`/`clearCue` return the retry-inviting `Discarded`; `clearCue` on a cueless row performs a guarded NULL-over-NULL write instead of the idempotent short-circuit `clearGridCalibration` uses. Developer-facing inconsistency in a brand-new API 8-3 will consume. |
| 7 | Dead branch in the detection owner-aware write (BH) | low | Verified: `fresh != null` implies `result.phraseMapDoc != null`, so `fresh.boundaries.isEmpty() && result.phraseMapDoc != null` always fires before `fresh.boundaries.isEmpty() -> result` — the third branch is unreachable. |
| 8 | ±2% bound permits unbounded cumulative drift with unreconstructable provenance (BH) | false | Spec-settled deliberate decision (Design Notes: the bound is evaluated per save against the then-Effective interval — "current bar interval"); AD-29 requires primitives/fingerprint/timestamp provenance, not magnitudes. Each save is a distinct owner action; the recorded design is the intent. |
| 9 | A rejected save leaves a phantom AD-3 pipeline record (BH) | false | The dispatch-then-act record is the repo's own `DeckSeekRequested` precedent (dispatched for the record, the act may still no-op); the record states the owner requested the write, which is true regardless of the outcome. |
| 10 | `saveCue` has no upper bound on the exact frame (past decodedTotalFrames storable) (BH) | low — rejected | Real but defined downstream: a past-EOF cue has no viable envelope → 8.6's not-honored-with-reason path (AD-30), and the 8-1 canvas clamps cursor positions to `[0, totalFrames]` so UI-originated cues cannot exceed it. A guard would need conditional handling of an unverified (null) length — more than a direct correction. |
| 11 | Test-coverage gaps: pre-roll run-up unasserted (VG-1, pre-verified); promotion+empty-phrase combo untested; controller cue/clear wrappers, Detected-fallback and rebase-failure branches untested (BH) | medium (pre-roll + promotion combo) / low (rest, rejected) | VG-1 pre-verified: reverting the pre-roll line to the committed grid leaves every test green — the run-up/envelope assertion is missing and routes to patch. The promotion+empty-phrase combo is the regression test for finding 1's fix. The remaining named gaps cover one-line wrappers over tested writer methods and defensive fallback branches unreachable in practice — marginal. |
| 12 | `ownerRebasedMarker` protection documented but never enforced; post-clear the marker persists on a freely-replaceable doc (BH) | low | Verified: protection keys on the owner calibration's presence, not the marker — correct behavior, but the KDoc's absolute "may be replaced only with a re-base consistent with the Effective Grid" overstates (it holds only while the row is owner-calibrated). Rewording is the direct fix; enforcing the marker would add a second truth source. |
| 13 | Duplicated marker/JSON/decode machinery across the two owner docs (BH) | low — rejected | Two small sibling classes with identical constants and tested decode shapes; the named harm (a future marker bump diverging) is rare and visible (both constants sit in adjacent files with round-trip tests). The fix is a shared-helper refactor — more than a direct correction. |
| 14 | KDoc/test nits: "exactly like [waveformOverview]" (List<Float> vs List<Byte>); "third of AD-26's two-schemas layers"; duplicated `OwnerCueCleared` assertion (BH) | low | Verified: all three are real accuracy/duplication nits with one-line direct fixes. |
| 15 | Owner-row outro refresh feeds owner-rebased phrase frames against the capture grid's lattice filter (ECH) | low — defer | Verified at OutroDerivation.kt:92-94: the UNEVEN fallback's modulo filter drops off-lattice phrase frames. The mismatch class is pre-existing (pre-8.2 phrase frames were committed-grid-space vs the capture grid); on owner rows it becomes systematic but the outcome is the defined ENH FR-7 degradation (bar-phase fallback, never a stall), and the gated re-base fix touches derivation semantics that 8.6's Effective-Grid rewiring redesigns anyway. |
| 16 | Detection re-base failure writes capture-lattice bytes over the owner-re-based phrase doc (ECH) | false | Unreachable: `rebasedTo` fails only on a non-lattice fresh doc (PhraseDerivation always produces one), an unsafe grid (the effective interval is within ±2% of a guard-bounded committed interval), or Long overflow (needs intervals/blocks far beyond the ±2% window). The `?: result.phraseMapDoc` fallback is defensive dead code in practice. |
| 17 | Owner-grid pre-roll at arm time is unverified — a revert ships undetected (VG, pre-verified) | medium | Pre-verified: the only owner arm test asserts `DeckState.beatGrid`, the pre-roll tests run uncalibrated rows, and reverting `analysis?.let { effectiveGridOf(it) }` to `analysis?.beatGrid` leaves the suite green while the run-up reverts to the committed lattice (anchor 0 → preRoll 0). Disposition filed: patch. |
| 18 | `saveAnalysis` merge-preserves a hostile oversized owner BLOB verbatim, unlike the normalized fingerprint column (VG-other) | low — rejected | No observable behavioral consequence: `decodeDoc` fails closed on read, the row schedules byte-identically, re-calibration overwrites the inert bytes, and the fingerprint normalization's stated rationale (re-cementing a trusted-looking value) does not apply to opaque doc bytes the reader never trusts. |

**Grouped entries → routes (no intent_gap / bad_spec; no loopback):**

| Group | Members | Highest verdict | Route |
|---|---|---|---|
| P1 Publisher grid read | 2, 18(VG-o1) | medium | patch — `publishScheduleIfDue` L590 resolves the Effective Grid; comment + a controller test pinning the published schedule to the owner grid |
| P2 Promotion blanking | 1 | medium | patch — preserve the stored owner-re-based phrase when the fresh derivation is empty and still decodes against the Effective grid; regression test for the owner+measured+empty-phrase shape |
| P3 Caller-thread entry points | 3 | medium | patch — the four entry points become `suspend` + `withContext(Dispatchers.Default)`; KDoc corrected; tests updated |
| P4 Degenerate-grid guards | 4 | low | patch — effective-interval ≤ 0 → `NO_EFFECTIVE_GRID` in both save paths (calibration reason + cue refusal); tests |
| P5 Dead branch | 7 | low | patch — delete the unreachable branch |
| P6 KDoc/nits | 12, 14 | low | patch — three KDoc rewordings + delete the duplicated assertion |
| P7 Outcome uniformity | 6 | low | patch — missing row → `Rejected(NO_EFFECTIVE_GRID)` on the clear paths; idempotent clearCue short-circuit; tests |
| P8 Pre-roll verification | 17, 11(pre-roll) | medium | patch — extend the arm-time controller test with the run-up/envelope assertion (the Story 3_10 F3 shape) |
| D1 Outro phrase-frames vs capture lattice | 15 | low | defer — pre-existing mismatch class, defined degradation, 8.6's rewiring scope |

## Dev Agent Record

**Completed 2026-11-11** (subagent implementation against baseline `a5fb37a`).

- **Storage (AD-29):** `Analysis.sq` gains `owner_grid_calibration_doc`/`owner_cue_doc` BLOB columns (CREATE TABLE + `insertOrReplace` 15 binds + `selectByTrackId`), plus `updateOwnerGridCalibration` (owner doc + phrase + cue, version-guarded) and `updateOwnerCueDoc`. `migrations/7.sqm` is the v7→v8 additive migration (the 6.sqm pattern); `AppDatabase.Schema.version` is now 8. All three seeded `insertOrReplace` call sites updated.
- **Docs:** new `OwnerGridCalibrationDoc.kt` (marker, anchor/interval + overflow-bounded invariants, primitives/fingerprint/timestamp provenance, `OwnerGridCalibrationRequest`, `effectiveGridOf` + `ownerGridOf`) and `OwnerCueDoc.kt` (exact frame + nullable snapped bar/barIndex/phraseLabel, `snapped()` bar-lane snap, `phraseReadingOf()` block-chain walk) — both fail-closed (marker presence check, hostile/truncated/invalid → absent).
- **Re-base:** `PhraseMapDoc.ownerRebasedMarker` + pure `rebasedTo(grid, ownerRebased)` — block chain (barCounts) + labels preserved, embedded grid updated, output re-validated against the span invariant (a test found the initial implementation could emit a boundary violating `start + barCount·bar ≤ MAX`; fixed with a per-boundary span guard). Empty docs pass through without stamping; engine re-bases pass `ownerRebased = false`.
- **Repository:** `saveAnalysis` merge-preserves both owner columns (Never-Overwritten Rule for every engine save); `loadAnalysis` reads them; four guarded writes (`saveOwnerGridCalibrationIfUnchanged`, `clearOwnerGridCalibrationIfUnchanged`, `saveOwnerCueIfUnchanged`, `clearOwnerCueIfUnchanged`) over a shared `ownerRowUnchanged` precondition (full-row equality + CURRENT_VERSION + waveform + Effective Grid exists).
- **Writer:** `OwnerDocumentWriter` (jvmAndAndroidMain/metadata) — exact-Long ±2% bound (`50·Δ ≤ current`, evaluated against the then-Effective interval), pre-anchor lattice lock, atomic re-base + re-snap computation, injectable clock, `Saved`/`Rejected(NO_EFFECTIVE_GRID|INTERVAL_BOUND|PRE_ANCHOR|MALFORMED_REQUEST)`/`Discarded` outcomes, idempotent clears (a clear on an uncalibrated row writes nothing, so no spurious owner-rebased marker), corrupt stored cue → absent on re-snap.
- **Commands/reducer:** four global pre-guard pass-through commands (the `DeckSeekRequested` precedent) with exhaustive-when arms; reducer is a tested no-op.
- **Resolver:** `Instant`/`Detected` gain a defaulted `effectiveGrid` (owner-aware); `phraseRefreshNeeded` decodes against the Effective Grid; `detectAndPersist` re-bases the fresh phrase onto the surviving owner grid (confident) or preserves the stored doc verbatim (empty derivation) and returns the POST-SAVE row's Effective Grid; `refreshStructureIfNeeded` marker repair preserves owner-dependent docs on owner rows and its fresh phrase derivation re-bases onto the Effective Grid (convergence proven by a second-refresh-returns-false test); `promoteIfEligible` re-bases the promoted phrase onto the Effective Grid and the weak path validates/preserves against it. Uncalibrated rows are byte-identical (effectiveGrid == committed grid everywhere).
- **Controller:** four owner entry points (dispatch the command for the AD-3 record, then run the writer on the control thread); load dispatch ×2, arm-time dispatch, and the arm-time pre-roll resolve the Effective Grid through `effectiveGridOf`. The schedule publisher and the planner's outgoing-grid reads deliberately stay committed-grid (the Design Notes' interim scope, closed in 8.6).

**Verification (JAVA_HOME = provisioned JDK 17):**
- `.\gradlew.bat :sharedCore:jvmTest` — green, full suite (~830 tests incl. all new owner-document/writer/resolver/controller/reducer/migration tests; one pre-existing timing-sensitive Story 5_11 CUE test flaked once mid-run and passed on every subsequent full/class run).
- `.\gradlew.bat :composeApp:desktopTest` — green (composeApp untouched; regression only).
- `.\gradlew.bat :composeApp:compileDebugKotlinAndroid` — green (Android target compiles).

**Review patches (2026-11-11, groups P1–P8 from the Review Triage Log — 18 raw findings triaged to 8 patch groups (all applied + re-verified) / 7 rejects-with-refutation / 1 defer (deferred-work.md) / 1 low-reject + 1 split):**

- **P1 Publisher grid read (findings 2 + VG-o1):** `publishScheduleIfDue` now resolves its deck-grid read through `effectiveGridOf(...)` — the loaded deck's live bar schedule, skip re-pick boundaries, and beat clock agree with `DeckState.beatGrid`/JogBendMath on a calibrated deck; uncalibrated rows byte-identical. The interim comments now name exactly what stays committed-grid until 8.6 (the planner's outgoing reads only). New test pins the published schedule's bar boundaries to the owner grid.
- **P2 Promotion blanking (finding 1):** `promoteIfEligible`'s measured branch preserves the stored owner-re-based phrase doc when the fresh derivation is empty and still decodes against the Effective grid (else the low-confidence marker) — matching the refresh path's semantics. Regression test: owner row + measured promotion + empty phrase → doc preserved verbatim, owner docs intact, promotion still lands MEASURED.
- **P3 Caller-thread entry points (finding 3):** the four owner entry points are now `suspend` + `withContext(Dispatchers.Default)` — the writer's two full-row loads + guarded transaction never run on the caller's thread; KDoc corrected; the controller test call site uses `runBlocking`.
- **P4 Degenerate-grid guards (finding 4):** both save paths reject with `NO_EFFECTIVE_GRID` when the effective grid's interval ≤ 0 (the `fromBpm` BPM-less sentinel) — the calibration no longer misreports `INTERVAL_BOUND`, and a cue can no longer be saved as a never-valid null-reading doc. Two tests pin both rejections.
- **P5 Dead branch (finding 7):** the unreachable `fresh.boundaries.isEmpty() -> result` branch deleted from `detectAndPersist`'s owner-aware write.
- **P6 KDoc/nits (findings 12 + 14):** `AnalysisResult`'s `List<Byte>` KDocs no longer claim "exactly like [waveformOverview]"; `OwnerGridCalibrationDoc` reworded to "a third document layer alongside AD-26's two schemas"; `PhraseMapDoc.ownerRebasedMarker`'s protection scoped to "on an owner-calibrated row"; the duplicated `OwnerCueCleared` assertion deleted from MixerReducerTest.
- **P7 Outcome uniformity (finding 6):** the clear paths map a missing row to `Rejected(NO_EFFECTIVE_GRID)` (not `Discarded`), and `clearCue` short-circuits idempotently on a cueless row; tests updated.
- **P8 Pre-roll verification (findings 17 + 11):** the arm-time controller test now asserts the owner-grid run-up through the Story 3_10 F3 `lastPublishedSnapshot` GainRamp shape (R = round(90 000·127/128) = 89 297 → `GainRamp(3_510_703, 4_950_703, 1, 0)`; a silent revert to the committed anchor would yield `GainRamp(3_510_000, …)` and fail).

Patch verification: full fresh re-runs on the patched tree — `:sharedCore:jvmTest --rerun-tasks` green (5m46s), `:composeApp:desktopTest --rerun-tasks` + `:composeApp:compileDebugKotlinAndroid` green; the four targeted suites also ran green at patch time.

**Process note:** the review patches were applied by a fresh self-contained subagent launch (the patch message carried every file/fix/verification note) rather than a continuation of the original implementation session — an outcome-equivalent deviation from step-04's re-engagement preference, recorded here for the audit trail.

## File List

- `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Analysis.sq` (modified)
- `sharedCore/src/commonMain/sqldelight/migrations/7.sqm` (new)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/AnalysisResult.kt` (modified)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/PhraseMapDoc.kt` (modified)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/OwnerGridCalibrationDoc.kt` (new)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/OwnerCueDoc.kt` (new)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt` (modified)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerReducer.kt` (modified)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/AnalysisRepository.kt` (modified)
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/metadata/OwnerDocumentWriter.kt` (new)
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt` (modified)
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` (modified)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/OwnerDocumentsTest.kt` (new)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/metadata/OwnerDocumentWriterTest.kt` (new)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/metadata/AnalysisRepositoryTest.kt` (modified)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/metadata/MigrationTest.kt` (modified)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolverTest.kt` (modified)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerReducerTest.kt` (modified)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` (modified)

## Design Notes

- **Pass-through command record:** the `DeckSeekRequested` precedent — the controller dispatches the command for the AD-3 pipeline record (reducer no-op, tested) and performs the real write itself; there is no store observation hook (`MixerStore.dispatch` is a CAS loop over the pure reducer), so side effects live in the controller, matching `onScanLibrary`.
- **Cue re-snap degenerate case (deliberate):** a calibration can move the anchor past an existing cue's frame. The cue is owner-authored and its exact frame never silently moves, so the doc stays with a null snapped reading (an honest "before bar 1"); it is never silently removed and never honored without a valid reading — 8.5/8.6 own the UI/scheduler sides of that state.
- **Micro-stretch baseline (deliberate):** the ±2% bound is evaluated per save against the then-Effective Grid's interval ("current bar interval"), the grid the owner is actually calibrating from.
- **Interim scheduler state (scope boundary, closes in 8.6):** the planner's outgoing-grid reads (L2958-3015) stay committed-grid; an owner-calibrated outgoing track therefore plans on the committed grid (pre-calibration scheduling behavior — defined MVP degradation, no stall/dead air, ENH FR-7) while `DeckState`/the deck strip show the owner grid, and the re-based phrase doc decodes absent at the planner's committed-grid decode. 8.6 rewires those reads to the Effective Grid + cue.
- **Marker constants:** `OwnerGridCalibrationDoc.MARKER` / `OwnerCueDoc.MARKER` ("owner-authored-v1" style) key the Never-Overwritten Rule; `PhraseMapDoc.ownerRebasedMarker` marks owner-re-based phrase docs; a legacy doc without it is engine-derived (absence = untouched paths).

## Verification

**Commands:**
- `.\gradlew.bat :sharedCore:jvmTest` -- green incl. all new owner-document/writer/resolver/controller/reducer/migration tests, with `JAVA_HOME` = `%USERPROFILE%\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2`.
- `.\gradlew.bat :composeApp:desktopTest` -- green (composeApp untouched; regression only).
- `.\gradlew.bat :composeApp:compileDebugKotlinAndroid` -- Android target compiles.
