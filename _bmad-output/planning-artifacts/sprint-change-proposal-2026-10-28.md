# Sprint Change Proposal — 2026-10-28

**Project:** OCBP Auto Mixer · **Author:** Steve (via bmad-correct-course) · **Mode:** Incremental
**Status:** Approved 2026-10-28 · **Scope:** Moderate (new story within Epic 7 + architecture amendment)

## 1. Issue Summary

Story 7.2 (done, `f3b30f9`) correctly removed mandatory structure-only re-detection so cached tracks
load instantly. Its code review exposed the consequence: nothing upgrades an existing track's
committed beat grid any more. `refreshStructureIfNeeded` deliberately never changes `beatGrid`; only
required detection (`detectAndPersist`) adopts a measured grid (confidence ≥ 0.6), and tag-fast-path
tracks — most of the library — never reach it. Phrase maps derived on the measured grid are then
incompatible with the retained BPM-only grid.

**Effect:** Off-Grid Intro handling (ENH FR-2), confident grids replacing the fallback (FR-1), and
phrase-aligned starts (FR-4/FR-5) are effectively unavailable for the pre-increment library — short
of the DJ-class measurement goal. The 7.2 review applied an interim fix (incompatible phrase maps
stay retryable rather than frozen weak) so no completed state has to be undone later.

**Evidence:** `TrackAnalysisResolver.kt` optional lane (marker repair + "a different measured grid
is adopted only by required detection"); test "optional refresh cannot move the live grid"; 7.2
review finding (Decision → option 2 + new story).

## 2. Impact Analysis

- **Epic 7:** add Story 7.3. Stories 7.1/7.2 unchanged. **Epic 6:** unchanged (derivations reused).
- **PRD:** no change — 7.3 fulfils FR-1/2/4 for the existing library; NFR-A and SM-C1 constrain it.
- **Architecture:** AD-27 amended with an inactive-track promotion rule + warm-up lane. Code
  analysis confirmed safety: no non-deck reader caches a grid (picker reads bpm/key only; armed path
  loads the grid on demand after the deck load; schedule publish re-reads; session restore re-picks).
  Exclusion must also cover the committed/armed next track (window between commit and
  `DeckAnalysisResolved`) and in-flight cycles. Historical MixPlan frames remain provenance only.
  Also realises AD-8's "unanalyzed tracks are prewarmed in the background" (today only manual scan).
- **UX:** none (engine-only). **Other:** deferred-work + sprint-status updated; reuse 7.2's JVM/ART
  shared test suite pattern.

## 3. Recommended Approach

**Direct adjustment** — new Story 7.3. Effort: medium. Risk: medium (activity-gating race, Fold7
warm-up cost). Rollback of 7.2 rejected (would reintroduce load stalls); no MVP/PRD scope change.

## 4. Detailed Change Proposals (all approved)

1. **ARCHITECTURE-SPINE.md, AD-27** — appended "Measured-grid promotion (amended 2026-10-28)":
   inactive-only promotion (not on a deck, not committed/armed, no in-flight cycle); one atomic
   expected-row-guarded write of grid + doc + phrase + outro from the same capture; no BPM/key/tag
   I/O; historical plans untouched; mid-capture activation discards; warm-up on the AD-8 lane at
   lowest priority, paced, pre-emptible, nearest-to-play first, never blocking.
2. **epics.md** — Story 7.3 "Measured-grid promotion + library warm-up" with 9 ACs (promotion,
   true Downbeat + bar-aligned phrases, active-track discard, low-confidence handling, no tag I/O,
   warm-up queue ordering/pacing/dedupe, bounded attempts/convergence, picker/AD-8 unchanged,
   JVM/ART parity + Fold7 cost measurement); Epic 7 FR coverage line updated.
3. **deferred-work.md** — 7.2 promotion deferral annotated "Scheduled as Story 7.3".
4. **sprint-status.yaml** — `7-3-measured-grid-promotion-library-warm-up: backlog`.

## 5. Implementation Handoff

- **Scope:** Moderate. **Next:** `bmad-create-story 7-3` (Developer/SM) to produce the story file
  with tasks grounded in `TrackAnalysisResolver`, `AnalysisRepository.updateOptionalStructureIfUnchanged`,
  `MixerController` (ANALYSIS_DISPATCHER, `structureRefreshJobs`, `lastArmedCommit`), and
  `HarmonicBpmPicker` ranking; then `bmad-dev-story`, `bmad-code-review`.
- **Success criteria:** existing-library tracks reach MEASURED grids + compatible phrase maps
  without user action; zero stalls/underruns/dead air during warm-up in a live set; no grid change
  on active/committed tracks; queue converges; desktop + Fold7 suites green; Fold7 per-track cost
  recorded.
