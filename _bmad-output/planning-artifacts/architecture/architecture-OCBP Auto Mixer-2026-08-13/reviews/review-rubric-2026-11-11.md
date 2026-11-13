# Rubric-Walker Review — Architecture Spine (Owner Grid/Cue Editor amendment, 2026-11-11)

**Reviewer:** rubric-walker (Reviewer Gate) · **Date:** 2026-11-11
**Subject:** `ARCHITECTURE-SPINE.md` working-copy amendment folding in `prd-OCBP Auto Mixer-2026-11-10`
(+ addendum) and the `ux-OCBP Auto Mixer-2026-11-10` spines — **AD-29**, **AD-30**, the six OGC
capability-map rows, and the resolved "Manual grid editing / downbeat nudge" Deferred row.
Scope confirmed by `git diff`: frontmatter (scope/sources/updated) + those blocks only;
AD-1..AD-28 text is untouched and treated as inherited and binding on itself.

**Cross-checks performed:** PRD + addendum read in full; DESIGN/EXPERIENCE increments read in
full; the four codebase contract sites the amendment touches were inspected —
`PhraseMapDoc`/`OutroAnatomyDoc`/`BeatGridDoc` schemas and invariants,
`TrackAnalysisResolver` (resolution flags, `refreshStructureIfNeeded`, `refreshOutroIfNeeded`,
`isPromotionEligible`, `promoteIfEligible`), `MixerController`'s planner signal load, and
`Deck.load(source)`.

## Verdict: **PASS-WITH-FINDINGS**

The amendment is sound where it matters most: owner truth lands as additive presence-gated
sidecar docs with **no version bump** (correctly keyed to AD-26's version-owner rule — owner
fields are neither detector raw-signal semantics nor derived-doc staleness), the cue slots
**into** AD-28's precedence rather than beside it (ceiling hard, Mix Window a default never a
floor, full/extended intact, S = A − R by construction), the picker/no-repeat/AD-8 gate are
explicitly untouched, and the uncalibrated byte-identical invariant (FR-13/SM-C1) is stated as
a rule, not an aspiration. The geometric re-base is the *right* answer to PRD Open Question 3 —
the PRD's own assumption ("re-derive from stored raw signals in the same atomic write") is
impossible under AD-26's raw-signals-not-persisted rule, and AD-29 correctly overrides it, and
it is implementable against the real doc schemas (`PhraseMapDoc` carries `barCount` +
`gridStartFrame`/`gridIntervalFrames`; `OutroAnatomyDoc` is frame-only and genuinely survives
re-basing). No inherited AD is weakened. But **two real divergence points for the level below
were missed** (Findings 1–2), one AD-30 clause is ambiguous enough to fork (Finding 3), and two
decisions the PRD explicitly assigned to architecture were silently dropped (Finding 4).

---

## Findings

### 1. (high) Audition with an **unsaved** in-editor Effective Grid has no ruled path into the deck load

**What's wrong.** FR-9 and the UX spines require the audition's fresh load to carry the
in-editor grid *saved or unsaved* (PRD FR-9: "carrying the current in-editor Effective Grid
(saved or unsaved)"; EXPERIENCE audition-control: "fresh deck load carrying the in-editor grid
(saved or unsaved)"; Flow E1 auditions **before** SAVE, and UX-DR31 keeps APPLY "still saved
only on SAVE" — so an auto-save-then-load reading is excluded by the sources). AD-29 defines
Effective Grid resolution **exclusively over persisted state**: owner calibration doc present →
owner grid; absent → committed grid; `DeckState`/`beatGrid` resolution "reads the Effective
Grid **at load** (generation-guarded)". An unsaved in-editor grid is neither doc. There is no
third source in the spine, no command-shape ruling for a load that carries a transient grid,
and no statement of what happens to the session (AD-5) if the app dies mid-audition on a grid
that exists nowhere persistent. Concretely, `Deck.load(source: AudioSource)` takes no grid
parameter today and the grid is resolved from `AnalysisRepository` at load — so an
implementation must invent either a load-command grid override or a save-reordering, and two
implementations can pick differently.

**Why it matters.** This is UJ-1, the increment's headline journey ("He triggers Audition …
carrying his in-editor calibration … He saves"), and the SM-1 instrument. It is a missed
divergence point for the level below (checklist item 1) and a PRD capability (FR-9, map row
"OGC FR-9") that the governing ADs do not actually decide.

**Suggested fix.** One clause in AD-29: an **audition load may carry the in-editor Effective
Grid as a transient, generation-guarded load parameter** through the AD-3 command pipeline —
it populates `DeckState.beatGrid` for that load exactly as a saved calibration would, is never
written to the sidecar or tags, and is **not session-persisted** (a kill/restore of a deck
playing an unsaved grid re-anchors onto the doc-based Effective Grid; the editor's dirty state
survives independently). Optionally note that SAVE-then-audition is the only path for a
restored session.

### 2. (high) The owner-re-based phrase map is unprotected against the existing engine writers, and the decode gate is keyed to the wrong grid

**What's wrong.** Three concrete frictions between AD-29 and the brownfield it must rule:

- **The marker does not cover the re-based doc.** The Never-Overwritten Rule keys on the
  Owner-Authored Marker, which lives in the two owner documents only. The re-based
  `PhraseMapDoc` carries no marker, so "re-derivation … never overwrite[s] … an
  owner-authored document" does not protect it. The brownfield re-derivation writer
  `refreshStructureIfNeeded` — which runs on ordinary load/scan paths ("after cached MVP data
  has been returned") — decodes the phrase doc against the **row's committed grid column**
  (`PhraseMapDoc.decode(cached.phraseMapDoc, cached.beatGrid)`, line 560; also
  `Resolution.Instant.phraseRefreshNeeded`, line 96, and the retention check at line 656). A
  re-based doc fails that compatibility invariant *by construction* whenever the owner anchor
  offset is not a 4-bar multiple of the engine grid (a 13-bar nudge) or the owner interval
  differs (micro-stretch) — so `phraseRefreshNeeded` is permanently true and the very next
  refresh **rewrites the phrase doc against the committed grid or blanks it**
  (`PhraseMapDoc(emptyList(), 0f)`), silently reverting the owner re-base. PRD FR-3 promises
  "remain consistent with the calibrated grid … never stale"; the JTBD promises "never
  silently reverts."
- **"Promotion of an owner-calibrated row updates engine documents only" does not enumerate
  the write set.** Story 7.3's promotion template writes **grid + `beat_grid_doc` + phrase +
  outro** in one guarded write (`promoteMeasuredStructureIfUnchanged(..., phrase=..., outro=...,
  ...)`). Phrase map and outro *are* engine documents in the ordinary case, so the carve-out
  sentence is ambiguous exactly where the existing template would clobber the re-base. The
  intended reading (on owner rows: grid + `beat_grid_doc` only; phrase map keeps the owner
  re-base; outro frame ceiling is capture-derived either way) should be spelled out.
- **No doc-resolution rule for owner rows.** AD-29 names "Effective Grid consumers (AD-28,
  AD-30)" in Binds but never states that **sidecar document validation on an owner-calibrated
  row keys the Effective Grid, not the committed column**. The scheduling read happens to work
  (`MixerController` decodes the planner's phrase map against `playingGrid`, the deck's grid,
  which is the Effective Grid at load) — but every persistence-side validator keys the
  committed column (Finding above), so one half of the code disagrees with the other.

**Why it matters.** This is the amendment's core promise (owner truth never reverts) and it is
not enforceable as written — checklist items 1 and 2. It is also the one place the amendment
**contradicts** rather than ratifies the brownfield.

**Suggested fix.** Extend AD-29 with: (a) the re-based phrase doc is **owner-influenced** —
either stamp it (an owner-rebase marker beside `derivationFingerprint`, which the
Never-Overwritten Rule then also keys) or state that on an owner-calibrated row **no engine
writer rewrites the phrase doc** (refresh, promotion, re-analysis all skip it); (b) the
promotion write-set on owner rows is grid + `beat_grid_doc` only; (c) on an owner-calibrated
row, phrase-doc presence/compatibility is evaluated against the **Effective Grid**. One
paragraph, three sentences.

### 3. (medium) AD-30's compression-only-cue case is ambiguous enough to fork

**What's wrong.** AD-30: "A cue that only admits genuine compression is not honored **while an
uncued full/extended fit exists** … (full/extended precedence intact; compression-honoring of a
late cue is deferred)." The qualifier "while an uncued full/extended fit exists" leaves the
complementary case — compression-only cue, **no** uncued full/extended fit — undecided, while
"compression-honoring of a late cue is deferred" reads as absolute (never honored). PRD SM-2
settles the intent (honored iff the cue "anchors a viable full/extended envelope"; every
deviation recorded with reason), but SM-2 lives in the PRD, not the spine. A scheduler
implemented to the spine's letter can honor compression-only cues when compression was
inevitable anyway; another can never honor them — a genuine two-unit divergence on the exact
decision AD-30 claims to own, with NFR-1/ENH NFR-B parity exposure.

**Suggested fix.** One clause: "a cue is honored **iff** it anchors a viable full/extended
envelope (D = max(W, R)) completing at/before C; a cue admitting only genuine compression is
**not honored** (recorded with reason) — compression-honoring is deferred (PRD Open Question
1)." If compression-when-inevitable is actually wanted, say that instead — but say it.

### 4. (medium) Two PRD-assigned architecture decisions are neither decided, deferred, nor recorded as open

**What's wrong.**

- **Interval Micro-Stretch bound.** PRD FR-5: "[ASSUMPTION: magnitude is bounded to a
  drift-scale range … the exact bound is set at architecture]"; OQ-6: "the drift-scale ± range
  … architecture sets"; UX-DR30: "drift-scale bound (bound set at architecture)". AD-29 stores
  "the calibrated anchor and interval" and stops. No bound anywhere in the spine, and no
  Deferred/open row carrying it. Without a bound the editor could author a "calibration" that
  is a BPM rewrite (the exact thing the PRD says a micro-stretch must not be: "a fine adjust,
  not a BPM replacement").
- **Cue anchoring when the cued position is not a phrase boundary.** PRD OQ-4: "whether the
  planner anchors A at the boundary containing/adjacent-below the cue — preserving the
  phrase-over-bar preference — and how adjacency is defined … architecture decides." AD-30 says
  only "A = the cued phrase/bar position", which gestures without deciding; the cue doc's
  "snapped bar/phrase reading" carries both readings and neither the containing-vs-below choice
  nor the adjacency definition is fixed. AD-28's precedence (phrase fits, then bar fits) makes
  the choice observable (an anchored phrase boundary moves S and E differently than the raw bar
  line).

**Why it matters.** Checklist items 2 and 8: a dimension the altitude owns, assigned by the
spec, left silent. (Contrast: OQ-2 and OQ-3 *were* answered in AD-29 — Suggest persistence and
geometric re-base — so the pattern of answering assigned questions exists and was simply not
completed.)

**Suggested fix.** (a) One clause in AD-29: the micro-stretch drift-scale bound is a fine
adjust (state the shape, e.g. ±N% of the committed bar interval, N small), with the numeric
value pinned at the editor story alongside the existing build-spike pattern — or add a Deferred
row if genuinely open. (b) One clause in AD-30: the cue anchors A at the **phrase boundary
containing or immediately below the cued bar line** (phrase-over-bar preference preserved,
adjacency = the latest phrase boundary ≤ the cue on the Effective Grid), falling to the cued
bar line itself when no phrase boundary qualifies; or state whichever rule you want — the
divergence prevented matters more than the choice.

### 5. (low) The Suggest-candidates doc presumes the pinned raw signals suffice to derive "mass-gated candidate bars" — unstated contingency

**What's wrong.** AD-29 persists "the groove-scan's mass-gated candidate bars plus the
steady-start bar-0 line … as an additional additive, engine-derived, fingerprint-stamped
document — no raw signals are persisted" with no version bump. Whether per-candidate **mass**
is derivable from the pinned raw-signal contract (`StructureSignals`: ~100 Hz spectral-flux
`energyEnvelope` + `beatPositions` + `downbeatCandidates`) by pure core logic is plausible
(envelope integration over candidate bar windows) but unverified; the groove-scan
(`GrooveScanTrace`) is currently a staged diagnostic probe, not shipped lane code (no `*.kt`
matches). If the detector must emit per-candidate mass as a new raw output, that is a
raw-signal-semantics change and AD-26's version-owner rule forces a `CURRENT_VERSION` bump —
the exact outcome AD-29's no-bump clause presumes away.

**Suggested fix.** Half a sentence in AD-29: candidates derive from the **existing** raw-signal
contract (beat positions + energy/novelty envelope; mass = envelope mass over the candidate
bar), and any detector-side mass output would be a raw-signal-semantics change routed through
AD-26's version rule and the AD-10 pin spike.

### 6. (low) OGC capability-map rows omit the increment's NFR-A–E

**What's wrong.** The ENH table carries an explicit "ENH NFR-A–E" row; the OGC table covers
FR-1..13 only. The 2026-11-10 PRD's §5 NFRs (parity; additive sidecar/no bump; tags unchanged;
no audio-path blocking; UX token/accessibility floor) are real spec capabilities whose
governing ADs (AD-1/19, AD-26/29, AD-9/30, AD-14/27, UX-DR1–5/23) exist but are mapped only
implicitly through the FR rows.

**Suggested fix.** One row: "OGC NFR-A–E Parity; additive sidecar, no version bump; tags
unchanged; no audio-path blocking; UX floor | all modules | AD-1, AD-19, AD-26, AD-29, AD-30,
AD-9, AD-14."

---

## Coherence with inherited ADs (verified, for the record)

- **AD-3/AD-18**: edits flow as commands; editor a pure projection; entry points in
  composeApp; no module reach. Coherent. The "modal editing context" (EXPERIENCE) keeps
  UX-DR22's banned-gesture composition intact by construction — no live control is touched, so
  AD-4's 3s hand-back correctly does not apply.
- **AD-6/AD-7/AD-8**: picker scoring, no-repeat pool, and the MVP commit predicate untouched;
  not-honored cue outcomes and owner-grid provenance recorded in MixPlan per the AD-28 Recorded
  clause (separately named nullable fields, legacy meanings retained); absence of owner docs
  never shrinks the pool or triggers a bounded wait. Coherent — AD-27's "no fifth predicate"
  discipline holds (owner docs gate nothing).
- **AD-9/AD-14/AD-26**: control-thread-only writes; additive nullable docs on the versioned
  `analysis` row; **no `CURRENT_VERSION` bump** correctly reasoned ("owner fields are owner
  truth, not detector raw-signal semantics") — consistent with AD-26's version-owner clause and
  with the shipped `derivationFingerprint` staleness mechanism; tags never written (NFR-C).
  Coherent.
- **AD-27/7.3**: discard-on-active extended to owner edits; the live-set discipline (a save
  lands on next load; an armed/in-flight cycle never re-planned mid-flight) matches the shipped
  `PromotionOutcome.Discarded` guard semantics. One wording nit: "it applies at the track's
  next load" sits next to "an armed/in-flight cycle is never re-planned mid-flight" — the
  in-flight cycle's own transition load *is* the track's next load; the intent (first load
  **after** the track ceases to be active) is recoverable from the second clause but would be
  safer stated as such.
- **AD-28**: the cue is injected **within** the existing precedence (full/extended class,
  hard ceiling C, W a default never a floor, no post-hoc window, S = A − R by construction —
  matching AD-28's fresh-file-head math and addendum §B's lattice rationale); early cue moves
  the envelope whole; no runway manufacturing; MixOut ceiling hard. Except Finding 3's
  compression gap, the slot is faithful. AD-25/coordinate space: owner anchor and cue stored in
  source-file frames at the 48 kHz anchor, converted once at schedule time — coherent.
- **AD-19/UX-DR19/20**: editor unfolded-only, both targets, folded hosts nothing. Coherent.
- **Deferred**: the resolved "Manual grid editing" row is honest (real residual — deck
  start-in cue — with a correct rationale anchored to AD-28's frame-0 origins contract); while
  deferred, current behavior is fixed, so nothing under Deferred can let two units diverge.
- **Stack**: unchanged; no new named tech (the editor is sharedCore + composeApp) — pin
  plausibility unchallenged. The prior tech-currency deferrals (Oboe 1.10.0, SQLDelight 2.3.2)
  remain correctly parked with a revisit condition.
- **Brownfield ratification**: promotion/warm-up lane, `BeatGridDoc.GridSource`
  (MEASURED/BPM_FALLBACK/LOW_CONFIDENCE), `StructureSignals` raw contract, and
  `audiblePositionFrames` all exist and match the spine's references. The one contradiction is
  Finding 2 — the re-base as written does not survive the shipped writer/gate reality.

## Checklist results

| # | Item | Result |
|---|---|---|
| 1 | Fixes the real divergence points below, misses none | **No** — owner-doc provenance, Effective Grid resolution, cue-within-precedence, and active-track discipline are fixed; but the unsaved-grid audition load (F1) and the owner-row doc validation/write-set reality (F2) are missed divergences. |
| 2 | Every AD's Rule enforceable and prevents its stated divergence | **Mostly** — AD-29's Prevents list is directly testable except the phrase-doc protection gap (F2) and the unbounded micro-stretch (F4a); AD-30's honored predicate is ambiguous in the compression case (F3) and the anchoring rule is unfinished (F4b). |
| 3 | Nothing under Deferred could let two units diverge | **Yes.** Resolved row carries a real, correctly-rationaled residual; all open rows fix current behavior while parked. |
| 4 | Named tech verified-current (pin-plausibility) | **Yes** — no new library; Stack untouched; SEED posture maintained. |
| 5 | Ratifies rather than contradicts the brownfield | **Mostly** — all referenced mechanisms exist; F2 is the one place the amendment contradicts the shipped writer/decode-gate reality instead of ruling it. |
| 6 | Covers the driving spec's capabilities | **Mostly** — all 13 OGC FRs map to ADs; FR-9's unsaved-grid semantics (F1) and the increment's NFR row (F6) are the residual touchpoints; F4's two assigned decisions are uncovered. |
| 7 | No new AD weakens an inherited one | **Yes.** AD-29 extends AD-26/27 additively without a bump and reuses 7.3's disciplines; AD-30 stays inside AD-28's precedence with ceiling/class/duration clauses intact; AD-3/AD-9/AD-14 boundaries restated, not diluted. |
| 8 | Every owned dimension decided, deferred, or open | **Mostly** — F4's two dimensions (micro-stretch bound, cue anchoring adjacency) are PRD-assigned to architecture and silent; F5 is an unstated dependency. |

## Bottom line

Fix **Findings 1 and 2 before the story layer picks this up** — both are the difference between
"owner truth never silently reverts" as a rule and as an accident, and both are one-paragraph
edits to AD-29 (plus a load-parameter clause). Finding 3 is a one-clause AD-30 edit and should
ride the same pass; Findings 4–6 are small and can land with it or at story level with explicit
resolution notes. No structural rework is needed: the storage choice, the no-bump stance, the
geometric re-base, and the cue's slot inside AD-28's precedence are the right shapes.
