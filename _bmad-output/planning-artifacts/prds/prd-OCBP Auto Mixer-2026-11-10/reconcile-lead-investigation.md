# Reconciliation — CAP-1 lead investigation (2026-11-10) vs Owner Grid/Cue Editor PRD draft

**Input:** `_bmad-output/test-artifacts/cap1-lead-investigation-2026-11-10.md`
**Artifacts checked:** `prd.md`, `addendum.md` (this directory). Neither modified by this pass.
**Date:** 2026-11-10 · **Method:** full extract of requirement-relevant content → checked line-by-line against the PRD and addendum.

**Headline:** The draft's class table already encodes the evening dedicated-listen truths for 977/100 (bar 0 / steadyStart), and addendum §B correctly cites the pipeline's R ≡ incoming-anchor finding — but §A's routing paragraph and PRD §6 still assert the pre-evening state ("0 OLD-true across every round", "no unwind", "routing (b) stands") that the input's key section explicitly overturns ("the routing changed", 3-for-3 against the groove rule, a verdict-backed unwind floated). Plus one design-level blind spot (Suggest vs bar-0 truths) and two smaller accuracy items.

---

## (a) Extract — requirement-relevant content

### A1. Owner verdict coordinates — the pre-CAP-1 truths (input §"Owner verdicts (evening, post-instrument) — the routing changed", lines 158–174)

Dedicated file listens at the traced candidates:

| Track | Rule's committed pick | Owner's ear (truth) | Input's reading |
|---|---|---|---|
| 65 | 962,400 ≈ 0:20.05 (k=1) | **0:22.45** — the OLD anchor 1,077,600 = "the k=2 bar line minus ~1 beat on today's fit — NOT a current-lattice bar line" | rule undershoot in some form; the earlier 0:20.74 (+2 beats) hypothesis was NOT picked |
| 100 | 598,080 ≈ 0:12.46 (k=1) | **≈0:11.0** — the steadyStart **bar 0** "the scan never re-picks"; the k=4 (+54.6 % rise, "strongest fix case") hypothesis is **dead**; the whole k=1..k=6 ladder (0:12.46–0:19.35) rejected |
| 977 | 639,360 ≈ 0:13.32 (k=1) | **0:11.93** — steadyStart bar 0 = **old anchor 572,640**; the rule's k=1 rejected AND the k=2 candidate (0:14.70) not picked |

- **3-for-3 against the groove rule.** "Every rule pick lands AFTER the ear's bar-1, and two of the three truths are bar 0 — the position the CAP-1 KDoc declares can never be the establishment ('Bar 0 is today's selection by definition... the scan asks where the groove moves from it')." *(Precision note: directionally true for 977/100; for 65 the rule pick sits ~1.75 bars BEFORE the owner's truth — the input's own verdict map classes 65 as "rule undershoot in some form".)*
- **The 2026-11-08 "+1 bar wanted" premise is overturned.** Prime suspect for its origin: CAP-2's gain-stuck readback polluting the 11-08 A-pass impressions (the incoming stayed silent through the run-up, so its "late" kick impression was an audibility artifact, mis-scoped to the anchor).
- **The library-wide 154-mover re-derivation is suspect pending spot-checks** (owner listens 5–6 of the biggest movers from `cap1-downbeat-audit-all-2026-11-09.txt`).
- **Fix candidates after spot-checks (nothing implemented):** (i) bar-0-inclusive mass-gated establishment (100/977 class); (ii) a meter/fit-phase **or per-track calibration lane** (65 class — "not expressible as a same-lattice rule change"); (iii) a **verdict-backed unwind of the CAP-1 moves**. Candidate (ii)'s per-track lane is essentially this PRD's editor; (i) and (iii) are library-wide rule actions outside it.

### A2. Failure-class facts — "the per-track failing set is exactly the MEASURED set" (input lines 136–156)

| # | incoming | committed grid class | owner's ear |
|---|---|---|---|
| A1 | 977 | MEASURED (conf 0.67) | ❌ ~4 beats late |
| A2 | 149 | BPM_FALLBACK | no complaint |
| A3 | 114 | BPM_FALLBACK | ❓ ~8 beats suspect |
| A4 | 178 | BPM_FALLBACK | no complaint |
| A5 | 100 | MEASURED (conf 0.80) | ❌ ~12 beats late (outgoing 178 pre-CAP-1 phase, MVP lane) |
| A6 | 65 | MEASURED (conf 0.68) | ❌ ~2 beats EARLY *(pass report; the evening verdict moves the truth further, to the old anchor — see A1; the two candidate truths sit ~1.7 s apart)* |

- Every failing ear sits on a CAP-1 groove-rule anchor (A5: a stale fallback outgoing against a groove-ruled incoming); every clean ear sits on a BPM-lane anchor.
- The 2026-11-08 class diagnosis ("label one bar before true groove") resolved only the uniform ±1-bar leg; the residual is per-track rule landing + metadata freshness.
- Stated priority order: instrumented per-bar groove-scan evidence → owner listen verdicts on 65/100 → stranding re-promotion. (The verdicts have since landed — A1 above.)

### A3. Engine-mechanics facts bounding where the editor's fixes can and cannot act

1. **R ≡ incoming anchor, by code** (input lines 14–21). `MixerController.kt:2949-2951` computes `preRollFrames` from the incoming deck's own `beatGrid`; `BarPhaseMath.nextBarBoundaries` with `fromFrameInclusive = 0L` returns the anchor itself — so the run-up equals the incoming deck's own (tempo-scaled) anchor. Audit deltas ≤300 frames (977 −69, 100 −115, 149 −299, 65 +711 — rounding/snap residue). *Binds the editor:* calibrating an INCOMING track's anchor moves both the alignment lattice and the audible start (S = A − R); no editor requirement may treat run-up as independent of the incoming grid.
2. **Planner is grid-exact** (lines 22–25). `StructureAwareTransitionPlanner.kt:54-234`: S = A − R; A only ever on a phrase boundary of the source grid (`sourceGridBoundaryToAudible`) or on the outgoing bar lattice (`anchor + k·bar`) — off-lattice scheduling is impossible by construction. *Binds the editor:* a Cue Doc snapped to the Effective Grid must still resolve to a planner-legal A (PRD Open Question 4 is the right hook); FR-3's atomic dependent-document re-derivation is what keeps a calibrated grid phrase-legal.
3. **Marker projection is plan-faithful** (lines 26–33). `publishBlendTimingMarkers` (`MixerController.kt:466-531`) + `DeckColumn.kt:1377-1430` (committed pair preferred over the Story 5-4 preview; preview labelled an estimate). The A1/A5/A6 displayed-vs-audible-start mismatch is **NOT a UI/projection bug** — the honest marker shows a plan built from an anchor the ear disputes. No UI-only change is scoped; the owner's Pass D "committed S/A/E markers" item remains an owner-ear item; the six screenshots show the bands but do not prove committedness. *Binds the editor:* fixing the grid at the source is the correct instrument; after calibration the deck markers agree with the ear because the plan's grid does.
4. **Phrase-map re-basing per track: CONFIRMED CLEAN** (lines 35–52). Every boundary is `grid.startFrame + block·4·bar` on the committed anchor; DB-verified `phrase_map_doc.gridStartFrame == beat_grid_doc.startFrame` and `boundaries[0].startFrame == startFrame` (17 → 531,840; 977 → 639,360; 100 → 598,080; 65 → 962,400). `PhraseMapDoc.validSpans()` enforces anchor congruence + contiguity; `isCompatibleWith(grid)` rejects stale docs after a grid change. Already filed elsewhere, not this defect: the 2026-10-19 merge-preserve TOCTOU in `AnalysisRepository.saveAnalysis`.
5. **Stranding mechanics** (lines 89–98, 190–198). 114/149/178 are committed BPM_FALLBACK conf 0.0 with their PRE-CAP-1 anchors (2,119,680 / 2,642,880 / 151,680), while fresh same-code captures derive MEASURED fits (114 → 2,189,280 @ 0.92; 149 → 2,742,240 @ 0.76; **178 → 151,680 @ 0.77 — the same phase as its fallback commit**). The fallback relabel is Story 7.2's documented marker repair; `isPromotionEligible` admits BPM_FALLBACK rows unconditionally (`TrackAnalysisResolver.kt:608`) — re-promotion is owner-run (Scan Library / queue churn), not a code defect. The 2026-11-09 "264-row sweep / 0 stuck" claim was the audit PROBE's sweep over exports (in-memory, never writes the live DB); **the live warm-up queue has no durable per-row completion record — code-level follow-up: a warm-up completion invariant**.
6. **A5 decomposition** (lines 98–103). Outgoing 178's stale fallback phase (empty phrase map, outro conf 0.0) forced MVP mode (`StructureAwareTransitionPlanner.kt:144`), Class 2 aligning A to 178's BPM-lattice bar at anchor 151,680 — a pre-CAP-1 phase kept under the fallback label. Re-promoting 178 upgrades provenance and re-opens the phrase/outro lane but does NOT move the phase — **A5's 12-beat defect is pinned on the INCOMING side (100)**.
7. **Per-track rule-truth facts** (lines 104–123). 977: the owner-truth candidate k=2 carries a below-margin plateau (5.26) — **under ANY current-gate rule k=2 cannot anchor; a fix there requires a margin/gate change, not a window or tie-break tweak**. 65: no in-window bar-selection rule can produce a +2-beat audible offset (k=2 carries the window's biggest change, +64.4 %, but `snap=null`); the mass evidence leaves the half-bar/meter-phase class as the live hypothesis. 100: the k=4 "prefer a materially-larger later qualifier" case is dead per the evening verdict.
8. **Instrument + evidence facts** (lines 199–205). `BeatGridDerivation.derive` gained the opt-in `onScanTrace` ([GrooveScanTrace]) — per-candidate-bar masses/gates recorded inline, unset ⇒ byte-identical; resolver gained the diagnostics-only `captureStructureSignals`; the probe prints traces behind `OCBP_DOWNBEAT_GROOVE_TRACE=1`; all fixtures green (rule anchors verified byte-identical). Committed fingerprints: `established-groove-v1` (grid) / `four-bar-relative-novelty-v2` (phrase) / `outro/local-rhythm-v2`. **Export-dir correction:** `platformAudio/build/diagnostic-real/audit/` is now POST-sweep state — the old anchors exist only in `cap1-downbeat-audit-all-2026-11-09.txt`.

---

## (b) Gap analysis

### G1 — Material (contradiction): "routing (b) stands / 0 OLD-true / no unwind" vs the input's "the routing changed"
- PRD §6 (lines 404–408): "**No detector or derivation rule changes.** CAP-1 routing (b) stands: the establishment rule is kept as-is; per-track classes are handled by Owner Grid Calibration... No rule amendment is scoped here even if A/B diagnostics later justify one."
- Addendum §A (lines 35–38): "**Routing (b) stands:** 0 OLD-true across every round; 166 rule-correct at 0.01 s; **no unwind**; the CAP-1 establishment rule is kept."
- Input (lines 158–174): the section is titled "**the routing changed**"; the verdicts are **3-for-3 against the groove rule**; **65's and 977's owner truths ARE the old anchors** (0:22.45 / 0:11.93), so "0 OLD-true" no longer holds for the newest round; "**a verdict-backed unwind of the CAP-1 moves**" is floated as a fix candidate; the library-wide 154-mover re-derivation is "suspect pending spot-checks".
- The addendum is internally split: its class table (line 19) already encodes the evening truths ("977, 100 (dedicated listens: steadyStart bar-0 / owner's bar)" — and 977's bar-0 truth equals the old anchor), while the routing paragraph two lines below denies OLD-true and unwind.
- The increment-level scoping decision (no rule change *inside this increment*) can stand, but as written the artifacts present the routing as evidence-settled when the input makes it evidence-contested with named pending verification. **Required:** rephrase §6/§A to "no rule change scoped in this increment; the establishment rule and the CAP-1 sweep are under verdict-pending suspicion (3-for-3 owner rejection on 65/100/977); bar-0-inclusive establishment and a verdict-backed unwind remain live post-spot-check candidates outside the editor" — otherwise architecture inherits a false "rule validated" premise.

### G2 — Material (silent drop + design blind spot): Suggest (FR-6) cannot surface the bar-0 truths, and is disabled for the very rows UJ-2 narrates
- Input: the owner truths for 100/977 sit at the steadyStart **bar 0** — the position the scan **by construction never re-picks** (KDoc quoted at lines 165–166); 977's only other truth candidate is below the gate's margin (5.26), so "under ANY current-gate rule k=2 cannot anchor" (lines 120–121). The PRD's Suggest (FR-6) surfaces "the groove-scan instrument's mass-gated candidate bars" — the same k≥1, mass-gated space that provably excludes the class's true positions. Suggest can A/B the owner among wrong candidates; it can never surface the right one for 100/977.
- Compounding: under the PRD's own FR-6 assumption (candidates persisted at capture time; pre-increment rows show Suggest disabled), **every named member row (231/176/977/100/65/13/126 — all captured before this increment) has Suggest disabled** — yet UJ-2 narrates the batch workflow as "uses Suggest to A/B the scan's mass-gated candidates".
- **Required:** FR-6/UJ-2 must state the blind spot explicitly — Suggest proposes only scan-visible candidates and can never surface a bar-0/old-anchor truth; the owner path for the 100/977 class is a manual Bar-Index Nudge (bar 0 / the steadyStart must be a first-class selectable bar line) with Audition contrast against the current anchor; and the OQ-2 persistence decision should weigh that the rows needing Suggest most are exactly the legacy rows the default assumption disables.

### G3 — Moderate (states differently): 65's class story and the "primitives map 1:1 onto the failure classes" claim
- PRD FR-4 (lines 216–217) assigns 65 to meter/fit-phase with the signature "musical 1 = committed bar line − 1 beat"; the Vision (line 43) claims the primitives "map 1:1 onto the diagnosed failure classes".
- Input: 65's evening truth (0:22.45 = old anchor 1,077,600) is a current-lattice bar line minus ~1 beat — i.e. a **combined** bar-index (+2 bars from the rule's pick) and phase (−1 beat) move; the input floats "a meter/fit-phase **or per-track calibration lane** (65 class — not expressible as a same-lattice rule change)" (lines 172–173). A single Beat-Phase Rotate cannot express it; only a combined Owner Grid Calibration can (the Glossary's "and/or" permits it, but no FR states combined calibrations are first-class).
- **Required:** state that one Grid Calibration Doc may combine primitives (anchor index + phase in one calibration), and carry the evening coordinates (0:22.45 / old anchor 1,077,600) on the 65 row so architecture does not size FR-4 as a pure ±½-beat fix.

### G4 — Minor (states differently): 178 mis-grouped into the "needs owner calibration" shape; A5's two-sided decomposition absent
- Addendum §A (lines 33–34): "Same shape for the BPM_FALLBACK-stranded 114/149/178 pending re-judge" — grouped with 176's "re-promotion alone will NOT fix".
- Input: 178's fresh MEASURED fit anchors at the **same 151,680 phase** as its fallback commit; the owner registered no complaint on 178's anchor (A4 clean); re-promotion upgrades provenance and re-opens the phrase/outro lane (killing MVP mode for A5) without moving the phase; **A5's 12-beat defect is pinned on the incoming side (100)** (lines 98–103, 146).
- **Required:** split 178 out as a likely re-promotion-only case (pending re-judge) and record the A5 decomposition (stale outgoing provenance + incoming anchor truth) so nobody expects a 178 calibration to cure A5.

### G5 — Minor (silent drop): load-bearing pending verification and follow-ups carried nowhere
- The spot-check gate (owner listens on 5–6 of the biggest movers, `cap1-downbeat-audit-all-2026-11-09.txt`) now decides between bar-0-inclusive rule change / per-track lane / unwind. The addendum's A/B note ("retains diagnostic value only... run later if wanted", lines 36–38) understates it as optional, yet the PRD's member lists (UJ-1/UJ-2, FR-3/FR-4) ride on CAP-1 outputs that these spot-checks may revise.
- The **warm-up completion invariant** (live warm-up queue has no durable per-row completion record; the "264-row sweep / 0 stuck" claim was the in-memory probe) is an engine follow-up the PRD neither carries nor names as an explicit out-of-scope dependency, although FR-10's discipline builds on warm-up promotion.
- Evidence hygiene: the export dir `platformAudio/build/diagnostic-real/audit/` is post-sweep state; old anchors exist only in the 2026-11-09 audit artifact — any downstream verification referencing the export dir would read the wrong era.

### Checked and consistent (no action)
- FR-8's "Audible Blend Start follows at A − run-up by construction" matches the R ≡ incoming-anchor finding.
- Addendum §B's deck start-in rejection correctly cites "the run-up R ≡ incoming-anchor relation" among the frame-0 assumptions the pipeline verification established.
- OQ-4 (cue adjacency) is the right hook for the planner's A-on-lattice-only constraint; FR-3's atomic dependent-document re-derivation keeps calibrated grids phrase-legal (phrase re-basing verified clean in the input).
- FR-10 / Never-Overwritten Rule vs re-promotion mechanics; no Analysis Version bump; tags untouched — consistent with the committed fingerprints and sidecar facts.
- The 977/100 member rows in the addendum's class table reflect the evening bar-0 truths; the 166 control (rule-correct at 0.01 s) is retained.
- No UI/marker-fix requirement is scoped — correct per the plan-faithful projection finding; the input actively supports the editor-at-the-source approach.

---

## Verdict

Two material gaps (**G1** routing/OLD-true contradiction; **G2** Suggest bar-0 blind spot + legacy-row availability), one moderate (**G3** 65 needs a combined calibration), two minor (**G4** 178 grouping / A5 decomposition; **G5** pending-verification + warm-up-invariant bookkeeping). The draft's core editor concept survives reconciliation — the pipeline findings actively support it — but §A/§6's routing language must be re-based on the evening verdicts before architecture consumes it.
