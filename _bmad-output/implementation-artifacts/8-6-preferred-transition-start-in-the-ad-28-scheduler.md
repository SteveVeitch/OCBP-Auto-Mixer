---
title: 'Preferred Transition Start in the AD-28 scheduler (Epic 8, story 8.6)'
type: 'feature'
created: '2026-11-13'
status: 'done'
route: 'dispatch'
review_loop_iteration: 1
context: []
baseline_commit: 8a62c8ce528466f30285afe5dc7065aef555d268
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** The owner cue (8.5) is stored but nothing consumes it: the planner still reads the outgoing track's COMMITTED grid (8.2's documented interim — an owner-calibrated outgoing track plans MVP-degraded on the pre-calibration grid while the deck shows the owner grid, and the owner-rebased phrase doc decodes absent), and the cue never anchors a transition. AD-30's Preferred Transition Start is unimplemented.

**Approach:** Close the interim and honor the cue: the planner reads the outgoing track's **Effective Grid** (owner calibration → trusted, else committed — the same `effectiveGridOf` lane the load/pre-roll/publisher already use) and evaluates the cue as the **preferred Alignment Point candidate** before the default search — honored iff the anchored full/extended envelope (`D = max(W, R)`, `S = A − R` by construction) completes at/before the hard Mix-Out ceiling; every not-honored outcome + reason is recorded in the MixPlan alongside the default outcome, with owner-grid provenance. No-cue tracks schedule byte-identically.

## Boundaries & Constraints

**Always:** the cue is a **control-thread read at plan time** from the analysis row `armCommittedTransition` already loads (no new fetch, no new consumer of `DeckState`/`MixerState`, nothing crosses the lock-free boundary); A anchors at the **cued phrase/bar** with `S = A − R` by construction — exact-S honoring is never attempted; **honored** iff the anchored envelope uses the full/extended duration `D = max(selected window, incoming run-up)` and completes at/before the Mix-Out ceiling `C` — the ceiling stays hard and the Mix Window stays a default duration, never a floor; an **early cue** moves the whole envelope earlier at the same duration (never extended to the ceiling); a non-Phrase-Boundary cue anchors at **its own bar line** (bar-lane — the phrase-over-bar preference governs only the uncued default search); the cue's anchoring lane is determined against the **current Effective phrase map** at plan time (the doc's stored label is provenance, not the authority); when the cue is not honored the **default 4-class search proceeds unchanged** and the plan records BOTH the default outcome and the not-honored reason; every plan records `ownerGridUsed`; the reason vocabulary and the `selectionOutcome` classes reuse 7.5's exactly; all new MixPlan fields are **additive, trailing, nullable with legacy-safe defaults** (the existing JSON `ignoreUnknownKeys` lane — no Analysis Version bump, no migration); tracks with **no owner documents schedule byte-identically** to pre-8.6 behavior (Effective Grid == committed, cue fields null); an edit saved while the track is active applies at its next load and never re-plans an armed/in-flight cycle mid-flight (8.2's discipline — the cue is read when the plan is made).

**Never:** no picker, no-repeat pool, or AD-8 commit-gate changes (the cue affects timing and exit only); no cue-as-exact-S and no cue-as-deck-start-in (the 7.4 frame-0 origin contract — addendum §B's rejected alternatives stay rejected); **no compression-honoring of a late cue** (deferred wholesale — the full/extended class always wins); no cue state in the audio-facing snapshots or across the lock-free boundary; no new UI surface (a cue-honored plan flows through 7.5's existing `BlendTimingMarkers` projection; the editor shows nothing about honoring — that lives in the MixPlan); no derivation-lane changes (8-2's finding-15/D1 outro-refresh filter stays the defined ENH FR-7 degradation — flagged here, not silently dropped); no tag writes; no live mutation of committed markers through any path other than the existing arm/seek lifecycle.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|---|---|---|---|
| PLAN | Playing track with no owner documents | Byte-identical to pre-8.6: Effective Grid == committed, the MVP/precedence path unchanged, cue fields null | Degenerate/absent signals → the existing planner guards |
| PLAN | Cue on a phrase boundary of the Effective phrase map; full/extended fit (`S = A − R ≥ lead`, `E = S + D ≤ C`, `D = max(W, R)`) | **Honored**: the plan anchors at the cue, the default search is skipped, outcome = the fit class (`full-phrase`/`extended-phrase`), `cueHonored = true` | N/A |
| PLAN | Cue on a plain bar line (not a phrase boundary); full/extended fit | **Honored bar-lane**: A = the cue's own bar line, outcome = `full-bar`/`extended-bar`, `cueHonored = true` | N/A |
| PLAN | Early cue (earlier than the default pick) | The whole envelope moves earlier at the same duration — the handoff completes earlier, never extended to the ceiling | N/A |
| PLAN | Cue admitting only genuine compression (the full/extended envelope fails for ANY reason — passing `C`, or an unreachable `S = A − R` — and a compressed one at the cue would fit) | **Not honored**, reason `cue-compression-only` (deferred wholesale); the default search proceeds and its outcome is recorded unchanged | The default outcome + the reason share the same decision record |
| PLAN | Cue anchoring no viable envelope — NOTHING at the cue fits: past `C`, `S` unreachable (`A − R < lead`) with no compressed fit either, runway below the minimum-envelope floor, degenerate null reading, or a past-EOF doc | **Not honored**, reason `cue-no-viable-envelope`; the default search proceeds unchanged | Corrupt/oversized cue bytes decode fail-closed → treated as no cue (byte-identical) |
| PLAN | Owner-calibrated track without a cue | The planner reads the Effective Grid (the 8.2 interim closes): the owner-rebased phrase doc decodes, the plan schedules on the owner lattice, `ownerGridUsed = true`, cue fields null | Blanked/absent grids → the existing guards |
| RECORD | Every plan on a cued or calibrated track | `MixPlan.structureSchedule` carries the additive fields (`cueHonored`, `cueNotHonoredReason`, `cueAnchorSourceFrame`, `ownerGridUsed`) on the SAME row (the existing enrich-the-commitment UPDATE) | Legacy plans decode with nulls; no migration |
| MARKERS | Cue-honored plan armed | The existing `BlendTimingMarkers` projection shows the committed source-frame S/A/E — no new UI surface | No commit / blend over → the existing estimate fallback |

**Decisions (owner resolution 2026-11-13, review loop 1):**

- **Not-honored classification (owner ruling on review finding P1):** the classification is keyed to the failure MODE, not the input — `cue-compression-only` whenever a compressed envelope at the cue would fit (whatever failed the full/extended class: a passing ceiling OR an unreachable `S = A − R`), `cue-no-viable-envelope` when nothing at the cue fits (each row trigger scoped under its row header). The implementation already matched this ruling — kept as-is; the MixPlan `cueNotHonoredReason` KDoc aligns, and a planner fixture pins the previously-unpinned cell (`lead ≤ A ≤ ceiling`, `A − R < lead`, ceiling − lead ≥ the minimum-envelope floor → `cue-compression-only`).

</frozen-after-approval>

## Code Map

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/StructureAwareTransitionPlanner.kt` — the ONE AD-28 owner: insert the cue as the **preferred candidate** at the top of `decide()` (L63-234), before the Class-1 phrase search. Build the cue anchor from a plain data carrier (the snapped source bar line), determine its lane against the current Effective phrase map (boundary → phrase lane via `BarPhaseMath.sourceGridBoundaryToAudible` L29-37; else bar-lane), evaluate `S = A − R ≥ lead` and `E = S + D ≤ C` with `D = max(W, R)`; honored → record the fit class + `cueHonored = true` + `cueAnchorSourceFrame` and skip the default search; not honored → record the reason (`cue-compression-only` when a compressed envelope at the cue would fit, else `cue-no-viable-envelope`) and fall through to the untouched 4-class search. Keep the byte-identical MVP delegation (L122-127) intact for cue-less, structure-less rows.
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` — `armCommittedTransition` (L3120): rewire the outgoing reads to the Effective Grid — split the lane for owner-observability, null-safe on the nullable row: `playingOwnerGrid = playingAnalysis?.let { ownerGridOf(it) }`, `playingGrid = playingOwnerGrid ?: playingAnalysis?.beatGrid` — closing the L3186-3200 interim; decode the cue from the SAME row (`OwnerCueDoc.decode(playingAnalysis?.ownerCueDoc)`, no new fetch) and pass the anchor into `decide()` (L3248-3263); set `ownerGridUsed` from whether the Effective Grid is the owner's. Close the interim comments at L623-624 (publisher) and the `clearOwnerCue` KDoc (L1642).
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/MixPlan.kt` — `StructureScheduleDecision` (L105-152): add trailing nullable fields `cueHonored: Boolean? = null`, `cueNotHonoredReason: String? = null`, `cueAnchorSourceFrame: Long? = null`, `ownerGridUsed: Boolean? = null` — the AD-28 Recorded-clause pattern (separately named, legacy meanings retained).
- Tests — `StructureAwareTransitionPlannerTest` (cue-honored phrase/bar, early-cue-earlier-at-same-D, cue-beats-the-default-latest-first-pick, both not-honored reasons, byte-identical no-cue extension of the AC-4 pins, owner-grid provenance), `AudibleBlendTimingTest` (the cue candidate inside the hand-computed S/A/E fixtures), `MixerControllerTest` (the Story 7_1 record-assertion pattern extended: honored/not-honored + owner-grid provenance on the SAME MixPlan row; the Effective-Grid planner read; the owner-rebased phrase doc now decoding at plan time).
- Interim comments to close: `MixerController.kt` L623-624, L3186-3200; `OwnerCueDoc.kt` L27 ("8.5/8.6 own the UI/scheduler sides").
- Do NOT touch: the picker/no-repeat pool/AD-8 gate, `BlendProgramCompiler` + the 7.4 delivery/origin contracts (consumed as-is), the warm-up/promotion lane, `OwnerDocumentWriter`, tags, the derivation lane (8-2 D1's outro-refresh filter), the UI marker projection.

## Tasks & Acceptance

**Execution:**
- [x] `MixPlan.kt` -- the four additive `StructureScheduleDecision` fields with legacy-safe defaults -- the AD-28 Recorded-clause pattern; no migration.
- [x] `StructureAwareTransitionPlanner.kt` -- the preferred cue candidate (honored/not-honored + reasons, class outcomes, default-search fallthrough) -- AD-30's predicate as one owned evaluation.
- [x] `MixerController.kt` -- the Effective-Grid outgoing reads + the cue decode/pass + `ownerGridUsed` + interim-comment closure -- closes 8.2's interim at its exact site.
- [x] Tests -- every I/O-matrix row + the record assertions at planner/timing/controller level -- the matrix is the contract.

**Acceptance Criteria:**
- Given a playing track carrying an owner cue whose position anchors a viable full/extended envelope below the Mix-Out ceiling, when the transition is planned, then the plan anchors at the cued phrase/bar with `S = A − R`, the default search is skipped, the outcome carries the fit class with `cueHonored = true`, and the committed markers show the cued S/A/E.
- Given a cue that only admits compression or anchors no viable envelope, when the transition is planned, then the plan records the DEFAULT outcome plus the not-honored reason (`cue-compression-only` / `cue-no-viable-envelope`) and schedules byte-identically to the uncued search.
- Given a playing track with no owner documents, when any transition is planned, then the schedule, the outcome vocabulary, and the recorded decision are byte-identical to pre-8.6 behavior.
- Given an owner-calibrated outgoing track, when the transition is planned, then the plan schedules on the Effective Grid (the owner-rebased phrase map decodes), `ownerGridUsed = true`, and the MixPlan row carries the owner-grid provenance — while the picker, the no-repeat pool, and the AD-8 commit gate behave exactly as before.

## Implementation Notes

- Built 2026-11-13 against baseline `8a62c8c`. All four tasks done; every I/O-matrix row covered by a ran-and-passed test.
- `MixPlan.kt`: four trailing nullable fields (`cueHonored`, `cueNotHonoredReason`, `cueAnchorSourceFrame`, `ownerGridUsed`) on `StructureScheduleDecision` with legacy-safe `null` defaults — the existing `ignoreUnknownKeys` JSON lane, no Analysis Version bump, no migration.
- `StructureAwareTransitionPlanner.decide()` gained a trailing defaulted `ownerCue: OwnerCueDoc? = null` (forwarded by `planTransition`; only `snappedBarFrame` is consumed — the stored label/index are provenance). The cue block sits between the `build` helper and the MVP delegation: honored iff `A = sourceGridBoundaryToAudible(snappedBarFrame)` exists, `S = A − R ≥ lead` and `E = S + D ≤ C` with `D = max(W, R)` (overflow-guarded like Class 1) — then it returns the full/extended plan (`phrase` lane when the snapped bar line IS a boundary of the current Effective phrase map, else `bar` lane; class outcome `full-phrase`/`extended-phrase`/`full-bar`/`extended-bar`), skipping the default search. Otherwise it records `cueHonored = false` + the reason (`cue-compression-only` when the Class-3 clamped arithmetic at the cue's own alignment clears the minimum-envelope floor, else `cue-no-viable-envelope` — covering past-ceiling, S-unreachable, sub-floor runway, off-lattice snaps and degenerate null readings) and falls through so the untouched 4-class search + byte-identical MVP delegation deliver the default outcome; all three cue fields attach to EVERY record via the shared `result()` helper. The honor decision is deliberately re-evaluated per plan (no caching).
- `MixerController.armCommittedTransition`: the outgoing read is now `playingOwnerGrid = ownerGridOf(playingAnalysis)` + `playingGrid = playingOwnerGrid ?: playingAnalysis?.beatGrid` (the `effectiveGridOf` lane split so owner-ness is observable — no second resolution exists); the cue decodes from the SAME row (`OwnerCueDoc.decode(playingAnalysis?.ownerCueDoc)`, fail-closed); `ownerGridUsed` = `true`/`false` when the row carries owner documents (calibration or cue), else `null`, stamped on the SAME enrich-the-commitment UPDATE next to `incomingPreRollFrames`. The phrase map now decodes against the Effective grid (an owner-rebased doc is lattice-compatible). Interim comments closed at the publisher (L623), the pre-roll site, the try-block planner read, `clearOwnerCue`'s KDoc and `OwnerCueDoc`'s degenerate-reading note. Nothing else moved: picker/no-repeat/AD-8 gate, `BlendProgramCompiler`, the 7.4 delivery contracts, the warm-up lane, `OwnerDocumentWriter`, tags, the UI marker projection (a cue-honored plan flows through 7.5's existing `BlendTimingMarkers` — its S is the plan's own start boundary).
- Tests: 22 new `@Test`s — 14 in `StructureAwareTransitionPlannerTest` (honored phrase/bar/extended lanes, early-cue-same-D-earlier, both not-honored reasons incl. prompt-default survival, the S-unreachable-with-compressed-fit ruling cell, window sensitivity, degenerate null reading, off-lattice snap, a stale cue behind the playhead, the provenance-not-authority pin, no-cue nulls), 2 in `AudibleBlendTimingTest` (the cue candidate inside the hand-computed AC-1 S/A/E fixtures, and a cue confirming the default pick), 5 in `MixerControllerTest` (honored + compression-only + owner-calibrated-no-cue + owner-calibrated-with-cue + corrupt-bytes, all on the persisted MixPlan row via the 7.1 record pattern) plus 4 null-provenance assertions added to the existing `Story 7_1` record test (the byte-identical no-owner-doc pin), and 1 in `MixPlanSerializationTest` (the provenance round-trip + the legacy-decode nulls).
- Step-03 matrix-audit note: the no-viable-envelope row's "past-EOF doc" input is covered PIECEWISE — a past-EOF cue classifies through the same `A > ceiling` path the past-C test pins (E = A − R + D ≥ A > C for any D ≥ R), with no dedicated end-of-track fixture; every other row has a direct test.

## Spec Change Log

- 2026-11-13 (review loop 1, P1 → owner ruling): the frozen I/O matrix's not-honored rows were internally contradictory on one cell — the no-viable row listed "S unreachable (`A − R < lead`)" as a flat `cue-no-viable-envelope` trigger while the compression row's own definition ("a compressed one at the cue would fit") is satisfied by the same input. The owner ruled the failure-MODE reading (option A): `cue-compression-only` whenever a compressed envelope at the cue fits — whatever failed the full/extended class (a passing ceiling OR an unreachable S); `cue-no-viable-envelope` when nothing at the cue fits (each trigger scoped under its row header). Both frozen rows were rewritten accordingly and a Decisions bullet records the ruling. Known-bad state avoided: a future maintainer flipping the code's classification to the flat reading (recording "no viable envelope" for a cue that admits a compressed blend — a lie the closed vocabulary would then carry), or treating the matrix's flat trigger list as an unimplemented requirement. KEEP instructions: the failure-MODE classification, the cue-first-but-feasibility-gated evaluation, the default-search fallthrough, and the byte-identical no-owner-doc behavior must survive any re-derivation.

## Review Triage Log

<!-- Step-04 review loop 1, 2026-11-13: three layers (blind-hunter BH, edge-case-hunter ECH, verification-gap VG). 18 findings; every verdict verified at the cited location. -->

- BH-1 — intent_gap (P1) — **The frozen matrix and the code disagree on the S-unreachable-with-compressed-fit classification cell.** Verified: the matrix's no-viable row lists "S unreachable (`A − R < lead`)" as a flat `cue-no-viable-envelope` trigger, while the code records `cue-compression-only` whenever the Class-3 clamped check at the cue clears the floor — and a cue with a reachable alignment but unreachable S whose clamped compressed envelope WOULD fit satisfies both rows' literal triggers (they collide). AD-30's own text names only "past C" and "sub-floor runway" as no-viable triggers and defines compression-only as "only admits genuine compression" — the code matches AD-30; the matrix's flat trigger list is this spec's drafting overbreadth. Frozen text — the human resolves.
- BH-2 — carried into P1 (BH-1) — the same cell's missing fixture (neither classification is pinned for `lead ≤ A ≤ ceiling, A − R < lead, ceiling − lead ≥ minimumWindow`).
- BH-3 — patch (P5) — **`cueHonored = true` survives the arm-time prompt rebuild without KDoc documentation.** Verified: the rebuild (MixerController L3315-3342) overwrites `selectionOutcome`/nulls `alignmentAudibleFrame` via `record.copy(...)` and keeps the rest of the planner's provenance — the same pattern that already keeps `phraseStartSourceFrame` — so the flag's meaning ("the cue anchored the PLANNER's decision") is consistent but undocumented. Fix: one KDoc sentence on `cueHonored` (the planner-decision-vs-executed-shape split, the rebuild's existing provenance pattern). A controller rebuild fixture is disproportionate — the combination is copy-preservation by construction and the sub-floor planner test already pins a prompt record carrying cue fields.
- BH-4 — patch (P5) — **`cueAnchorSourceFrame`'s KDoc overclaims** ("set whenever a cue was evaluated (honored or not)") — the degenerate null-reading case records a FALSE cue with a NULL anchor (pinned by the degenerate-reading test). Fix: "set whenever a cue with a non-null snapped reading was evaluated".
- BH-5 — patch (P2) — **No `extended-phrase` honored coverage**: the cue-on-phrase-boundary-with-run-up->W branch is never exercised (the planner covers `extended-bar` only; all controller cue fixtures run zero run-up). Fix: one planner fixture.
- BH-6 — patch (P4) — **The AC's marker claim is verified only by proxy** (the gain-envelope mirror; no `BlendTimingMarkers` assertion for a cue-honored plan). The projection is unchanged 7.5 code, but the AC names it — extend one controller cue test with a markers assertion.
- BH-7 — rejected (false) — **Cue evaluation silently dropped on the degrade paths** (a null/blank grid → `degradeAndContinueLoop`; `decide()`'s input guards). Refuted: the degrade path is 3.5's established no-structure-scheduling survival (ENH FR-7) — the cue is one of many structure signals legitimately inert there, the plan row's `structureSchedule = null` is the pre-existing recorded shape, and AD-30's recording duty attaches to the planner's not-honored EVALUATIONS, which do not occur when there is no planning; the `decide()` guard-null path is defensively unreachable (the inputs are validated upstream).
- BH-8 — rejected (false) — **The controller comment's "corrupt/oversized bytes decode to null" overclaims** (the codec has no size gate). Refuted: `AnalysisResult.ownerCueDoc` is produced by the repository's size-gated `decodeDoc` (the MAX_DOC gate reads oversized BLOBs as absent, pinned by AnalysisRepositoryTest), so an oversized doc is null before `OwnerCueDoc.decode` runs — the comment describes the composed fail-closure accurately.
- BH-9 — patch (P6) — **Fixture comments off-by-one** ("the 20th bar line" / "the 36th" vs the 1-based `barIndex = 21L/37L` — the code is right, the comments are wrong; the owner-grid fixture's "bar 10" is the consistent one). Fix: two comment corrections.
- BH-10 — patch (P7) — **The story file lacks the convention sections** (`## Dev Agent Record`, `## File List`, `## Change Log` — the dev-record content lives in Implementation Notes). Fix: restructure into the sibling-story sections.
- BH-11 — patch (P7) — **The Verification Commands list omits two checks the Implementation Notes claim** (the targeted `--rerun-tasks` run; `:platformAudio:compileTestKotlinDesktop`). Fix: add both.
- BH-12 — patch (P7) — **Code Map drift**: the spec's `effectiveGridOf(...) ?: beatGrid` double-fallback wouldn't compile against the nullable row and misses the owner-observability split the implementation deliberately made (`ownerGridOf(...) ?: beatGrid`). Fix: amend the Code Map to the implemented split.
- BH-13 — patch (P3) — **Window sensitivity unpinned**: honoring depends on the user-settable mix window (a cue honored at 16 bars can fail at 64 as D = max(W, R) grows past the ceiling) and no cue fixture varies it. Fix: one planner fixture pinning the window-dependent classification.
- BH-14 — patch (P7) — **Undocumented mode-label divergence**: a cue-honored plan on a structure-less track records `mode = "bar"` where the uncued equivalent records `"mvp"` (different planning lanes — honest, but unstated). Fix: one Design Notes sentence.
- BH-15 — rejected (low) — **Test-helper duplication** (the `cue()` helper in two files; the seeding block across three controller tests). The per-file helper is the repo's established test idiom; extracting shared fixtures is refactoring beyond the story.
- ECH-1 — carried into P1 (BH-1) — the same classification cell (align the MixPlan KDoc with whichever side the human picks).
- ECH-2 — rejected (false) — the degrade-path recording gap; same refutation as BH-7.
- VG-main — carried into P1 (BH-1, pre-verified) — the unpinned cell + the reconcile-either-side disposition; the fixture is part of the fix under either answer.
- VG-other-1 — carried into P5 (BH-3) — the rebuild-preserved cue fields; the KDoc sentence + the existing copy-preservation reasoning.

### Loop-1 routing (2026-11-13)

- **intent_gap (loopback):** P1 = BH-1 + BH-2 + ECH-1 + VG-main — the frozen matrix's flat "S unreachable" trigger vs the code's compressed-fit classification on the `lead ≤ A ≤ ceiling, A − R < lead, ceiling − lead ≥ minimumWindow` cell. Loop counter → 1. The code is NOT reverted: it matches AD-30's own semantics and honest recording; the resolution amends the frozen wording (or flips the classification if the human prefers the flat reading). **RESOLVED 2026-11-13: the owner ruled option A — the code's failure-MODE classification stands; the frozen rows were amended and the MixPlan KDoc aligns.**
- **defer:** none this loop.
- **patches (applied after the owner's resolution, review round 2):** P1's fixture (the S-unreachable-with-compressed-fit cell → `cue-compression-only`, pinned) + the MixPlan KDoc alignment · P2 BH-5 (extended-phrase fixture) · P3 BH-13 (window-sensitivity fixture) · P4 BH-6 (markers assertion) · P5 BH-3+BH-4 (KDoc fixes) · P6 BH-9 (comment off-by-one) · P7 BH-10/11/12/14 (story-file restructure + Commands + Code Map + mode note).
- **rejected:** BH-7, BH-8, BH-15 (+ECH-2).

### Review loop 2 (2026-11-13) — fresh 3-layer pass on the patched tree; 18 findings (the edge-case layer's full walk found every path handled and filed none)

- BH2-1 — patch (doc, D1) — **Stale test inventory in Implementation Notes** ("17 new `@Test`s — 10 planner") vs the actual 13 planner fixtures at the time (the three loop-1 patch fixtures postdated the count) and the File List's own "13". Verified; the inventory now reads the final totals (22: 14 planner + 2 timing + 5 controller + 1 serialization).
- BH2-2 — patch (doc, D2) — **Status lag**: the story frontmatter and sprint-status still read `in-progress` while the record claims implementation complete. Verified; both advanced to `review` (the workspace convention token).
- BH2-3 — patch (doc, D3) — **The frozen-block amendments are untraceable** (no amendment marker; an empty Spec Change Log). Verified; the change-log entry now records the P1 ruling, the row rewrites, the known-bad state, and KEEP instructions.
- BH2-4 — patch (doc, D4) — **The frozen Boundaries overclaim vocabulary reuse** ("the reason vocabulary and the `selectionOutcome` classes reuse 7.5's exactly" — the two reason strings are 8.6-new, from AD-30's own clauses, in the new field). Verified as a drafting imprecision; documented in the Design Notes' vocabulary-provenance sentence (the frozen clause is left untouched — the outcome classes DO reuse 7.5's exactly, and AD-30 names the new reasons).
- BH2-5 — rejected (false) — **`cueCompressedWouldFit`'s reduction is unsound for W ∈ 1–3** (the comment's "the floor never exceeds the selected window" fails below MIN_ENVELOPE_BARS). Refuted: the mix window's shipped controls are 16/32/64 bars (FR-3.5, Story 3.9), so every reachable W ≥ 4 and the reduction holds; the guard's 1..64 range is defensive and a sub-4 window is UI-unreachable.
- BH2-6 — patch (D5, subagent) — **No serialization round-trip for the new fields' non-default values** (the additive/legacy-safe claim exercised only at defaults). Verified; `MixPlanSerializationTest` now round-trips all four fields non-default AND pins the legacy-JSON decode to four nulls.
- BH2-7 — patch (D6, subagent) — **Missing past-playhead cue coverage** (A < `playingAudibleNow` — the most common stale-cue case — classifying `cue-no-viable-envelope` via the `alignment < lead` branch, unfixtured). Verified; the stale-cue fixture pins it.
- BH2-8 — patch (D7, subagent) — **"Provenance, not authority" never pinned** (no fixture feeds a wrong stored `barIndex`/label). Verified; the honored phrase fixture now carries a deliberately wrong `barIndex = 99` + a disagreeing label, and the lane still derives from `snappedBarFrame` alone.
- BH2-9 — patch (D8, subagent) — **Undocumented forwarding overload** (`planTransition`'s `ownerCue` lacks the consumed-field contract). Verified; one KDoc line added.
- BH2-10 — patch (doc, D9) — **The Code Map snippet still wouldn't compile** (`ownerGridOf(playingAnalysis)` unguarded on the nullable row). Verified; the snippet now matches the implementation's null-safe form.
- BH2-11 — patch (D10, subagent) — **`ownerGridUsed`'s KDoc underclaims its `false` trigger set** (also false when a calibration is present but fails to decode). Verified; the fail-closed clause added.
- BH2-12 — rejected (low) — **Controller-level cued plans only verified at zero run-up** (the S = A − R wiring with real `preRollFrames` unverified end-to-end). Refuted as a story gap: the run-up arithmetic is pinned at planner level (14 fixtures incl. extended), the R computation by 8.2's pre-roll tests, and the controller's contribution is a one-token parameter pass; a controller fixture with a non-zero-anchor incoming grid is disproportionate to that risk.
- BH2-13 — patch (D11, subagent) — **Honored-invariant assertion gaps** (the honored bar-lane/extended-bar tests omit the reason-null assertion; `usedPhraseMap` never asserted on a cue-honored phrase-lane plan). Verified; the assertions added.
- BH2-14 — patch (doc, D12) — **The Dev Agent Record's evidence list omits `AudibleBlendTimingTest`'s targeted count**. Verified; added (15).
- BH2-15 — rejected (low) — **The MARKERS row's error branch (estimate fallback) untested for cue-honored plans.** Refuted: the fallback is unchanged 7.5 machinery pinned by 7.5's own tests; 8.6 changed only the plan's coordinates, which the committed-path tests pin.
- BH2-16 — rejected (false) — **"Process trivia" in the sprint comment** ("kept full at ~2.5k tokens"). Refuted: the sibling stories' tracker comments record the same approval artifact (8-4's comment carries the identical line) — the established run-comment style.
- VG2-main — defer — **Cue provenance on arm-time prompt-REBUILT plans is unverified** (pre-verified): the rebuild's `record.copy` preservation could be refactored away silently, dropping the cue fields from prompt-rebuilt cue plans with no test failing. Filed disposition defer (loop-1 BH-3 adjudicated the combination as documented-by-KDoc with a fixture disproportionate; the property is shared with the pre-existing 7.5 provenance fields). Ledgered with the settling fixture direction.
- VG2-other — carried into D1 (BH2-1) — the same stale inventory.

### Loop-2 routing (2026-11-13)

- **defer:** VG2-main — appended to deferred-work.md.
- **patches (applied, review round 3):** D5/D6/D7/D8/D10/D11 via the dispatch subagent (serialization round-trip + legacy decode, the stale-cue fixture, the provenance-not-authority pin, the honored-invariant assertions, the overload KDoc, the `ownerGridUsed` fail-closed clause) · D1/D2/D3/D4/D9/D12 applied directly to the story record.
- **rejected:** BH2-5, BH2-12, BH2-15, BH2-16.

## Dev Agent Record

**Status:** implemented (dispatch subagent, 2026-11-13, baseline `8a62c8c`) — all four execution tasks complete; review loop 1 triaged (1 owner-ruled intent gap, 7 patch groups applied, 3 rejections); suites green.

**Evidence:**
- `.\gradlew.bat :sharedCore:jvmTest` — green (0 failures across all suites; the 7.1/7.5 byte-identical and precedence pins stayed green); targeted `--rerun-tasks` runs of the touched test classes green after each patch round (final: `StructureAwareTransitionPlannerTest` 29, `AudibleBlendTimingTest` 15, `MixerControllerTest` 190, `MixPlanSerializationTest` 9, `MixPlanRepositoryTest` 9 — all 0 failures).
- `.\gradlew.bat :composeApp:desktopTest` — green (markers/UI projection regression guard).
- `.\gradlew.bat :composeApp:compileDebugKotlinAndroid` — BUILD SUCCESSFUL.
- `.\gradlew.bat :platformAudio:compileTestKotlinDesktop` — green (the diagnostic module's planner calls compile unchanged against the new optional parameter).
- Review round 2 (2026-11-13, targeted only): `StructureAwareTransitionPlannerTest` 29, `AudibleBlendTimingTest` 15, `MixPlanSerializationTest` 9, `MixPlanRepositoryTest` 9 — all 0 failures (`MixerControllerTest` unchanged this round).

**Key decisions (for review):**
- `ownerCue` rides `decide()`/`planTransition()` as a trailing defaulted `OwnerCueDoc?` — only `snappedBarFrame` is consumed (the stored label/index are provenance); the anchoring lane is re-determined at plan time against the current Effective phrase map.
- `ownerGridUsed` is stamped at the arm site (which owns the Effective-Grid resolution): `true`/`false` when the row carries owner documents, `null` otherwise — byte-identical recording for no-owner-doc rows.
- A cue-honored plan later rebuilt by the arm-time prompt safety valve keeps `cueHonored = true` beside the rebuilt `prompt` outcome — the planner's cue decision vs the executed shape, the rebuild's existing copy-preservation provenance pattern (documented on the field).
- `cueAnchorSourceFrame` is recorded for not-honored cues with a non-null snapped reading too (the failed candidate's provenance); a degenerate null-reading cue records a false cue with a null anchor.

## File List

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/MixPlan.kt` — the four additive `StructureScheduleDecision` fields + their KDocs.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/StructureAwareTransitionPlanner.kt` — the preferred cue candidate (honored/not-honored + reasons, class outcomes, default-search fallthrough).
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` — the Effective-Grid outgoing reads, the cue decode/pass, `ownerGridUsed` stamping, interim-comment closure.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/OwnerCueDoc.kt` — the degenerate-reading KDoc note updated (scheduler side now owned).
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/schedule/StructureAwareTransitionPlannerTest.kt` — 13 new cue fixtures (honored phrase/bar/extended, early-cue, both reasons, window sensitivity, degenerate/off-lattice, no-cue nulls).
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/schedule/AudibleBlendTimingTest.kt` — 2 new cue fixtures in the hand-computed S/A/E geometry.
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` — 5 new persisted-row cue tests + the `BlendTimingMarkers` assertion + the Story 7_1 null-provenance pin.
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/mixplan/MixPlanSerializationTest.kt` — the Story 8_6 provenance round-trip at non-default values + the legacy-null decode pin (round 2).
- `_bmad-output/implementation-artifacts/sprint-status.yaml` — the 8-6 entry.

## Change Log

- 2026-11-13: implemented Story 8.6 (AD-30 Preferred Transition Start) — the cue evaluated first as the preferred Alignment Point candidate (honored iff the full/extended envelope completes at/before the hard ceiling; `cue-compression-only`/`cue-no-viable-envelope` reasons per the owner's failure-MODE ruling), the planner's outgoing reads moved to the Effective Grid (8.2's interim closed; the owner-rebased phrase doc decodes at plan time), the four additive MixPlan provenance fields, and all four interim comments closed. sharedCore only; no migration; no UI surface. Suites green.
- 2026-11-13: review round 2 (dispatch review) — 6 findings, all fixed with production code unchanged (KDoc/test-only): the Story 8_6 provenance round-trip + legacy-null decode pinned in `MixPlanSerializationTest` (all four fields non-default encode/decode equal; a raw legacy JSON without them decodes all four null); a stale-cue-behind-the-playhead fixture (A < `playingAudibleNow` → not honored `cue-no-viable-envelope`, the byte-identical MVP-delegation plan delivered); the "provenance, not authority" contract pinned (the honored phrase fixture's cue now carries a deliberately WRONG `barIndex` and a disagreeing phrase label — only `snappedBarFrame` is consumed, the phrase lane still anchors); honored-invariant assertions completed (`assertNull(cueNotHonoredReason)` on the honored bar-lane and extended-bar fixtures, `usedPhraseMap == true` on both cue-honored phrase-lane fixtures); `planTransition`'s overload gained the `@param ownerCue` line pointing at `decide()`'s contract; `ownerGridUsed`'s KDoc covers the fail-closed calibration decode path (corrupt bytes → committed grid; `false` when a cue survives on the row, `null` with no other owner document).

## Design Notes

The cue candidate is **preferred, not sovereign**: it is evaluated FIRST, but it wins only by the same feasibility rules the default candidates obey (full/extended class, hard ceiling, S-reachability). A failing cue never distorts the default outcome — the search falls through untouched, which is what keeps no-cue behavior byte-identical and keeps the cue from manufacturing runway (AD-30's Prevents list). The class outcome vocabulary stays closed (`full-phrase`/`extended-phrase`/`full-bar`/`extended-bar`/`compressed-bar`/`missed-alignment`/`prompt`); the cue's participation rides the additive `cueHonored`/`cueNotHonoredReason`/`cueAnchorSourceFrame` fields, so legacy MixPlan consumers and the diagnostic golden keep decoding unchanged.

```
decide():
  cueAnchor = ownerCue?.let { lane(it, phraseMap) }      // phrase lane if the cue's bar line is a boundary, else bar-lane
  if (cueAnchor != null && fullExtendedFits(cueAnchor))  // S = A − R ≥ lead && E = S + D ≤ C, D = max(W, R)
      return honored(cueAnchor)                          // default search skipped
  if (cueAnchor != null) record cueNotHonoredReason      // cue-compression-only | cue-no-viable-envelope
  ...existing 4-class precedence, byte-identical MVP delegation...
```

Mode labels stay lane-honest: a cue-honored plan on a structure-less track records `mode = "bar"` (the bar-lane anchored plan it is), where the uncued equivalent row delegates to the MVP planner and records `"mvp"` — different planning lanes, both truthful. Vocabulary provenance: the `selectionOutcome` classes reuse 7.5's exactly; the two not-honored reason strings are 8.6-new names in the new `cueNotHonoredReason` field, taken from AD-30's own clause ("only admits genuine compression" / "anchoring no viable envelope") — they do not extend 7.5's vocabulary.

## Verification

**Commands:**
- `.\gradlew.bat :sharedCore:jvmTest` -- expected: green; the new planner/timing/controller cue tests included, the 7.1/7.5 byte-identical and precedence pins stay green
- `.\gradlew.bat :composeApp:desktopTest` -- expected: green (the markers/UI projection unchanged; regression guard)
- `.\gradlew.bat :composeApp:compileDebugKotlinAndroid` -- expected: BUILD SUCCESSFUL
- `.\gradlew.bat :platformAudio:compileTestKotlinDesktop` -- expected: BUILD SUCCESSFUL (the diagnostic module compiles unchanged against the new optional parameter)
- Targeted `--rerun-tasks` runs of the touched test classes (`StructureAwareTransitionPlannerTest`, `AudibleBlendTimingTest`, `MixerControllerTest`, `MixPlanSerializationTest`, `MixPlanRepositoryTest`) -- expected: green after each patch round

**Manual checks:**
- With a saved cue on a track at a phrase boundary: the next transition anchors at the cue (the deck strip's committed S/A/E move to it); a cue past the Mix-Out ceiling or in a no-viable position: the transition schedules exactly as before and the MixPlan records the not-honored reason; a cue-less track: indistinguishable behavior.
