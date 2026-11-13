# Reconciliation — `deferred-work.md` (2 input sections) vs Owner Grid/Cue Editor PRD + addendum

- **Input:** `_bmad-output/implementation-artifacts/deferred-work.md`, sections
  (1) "Deferred from: v1.0.0 listening pass (2026-11-10) — CAP-1 remainder, open" (lines 3–121)
  and (2) "Deferred from: owner proposal — per-track grid/cue visual editor (2026-11-10)" (lines 123–162).
- **Artifacts checked:** `prd.md` + `addendum.md` in this folder (`prd-OCBP Auto Mixer-2026-11-10`).
- **Scope of this file:** (a) extract of every requirement-relevant item in the two input
  sections; (b) gap analysis — silently dropped, contradicted, or restated items. Read-only
  reconciliation; nothing here modifies the PRD or addendum.

---

## (a) Extract of requirement-relevant items

### Input section 1 — CAP-1 remainder, open (v1.0.0 listening pass, 2026-11-10)

**R1. The remaining defect is signed, per-track anchor error.** The established-groove anchor
(`BeatGridDerivation.grooveEstablishedAnchor`, CAP-1, commit `188f169`) still mis-lands on the
audible downbeat for several tracks. Initial in-mix hears: 977 ~4 beats late, 100 ~12 beats
late, 65 ~2 beats EARLY, 114 ~8 beats suspect (inconclusive); A2/A4 no complaint.
*Relevance:* this is the defect the editor exists to fix, and it is **per-track and signed**
(not a uniform ±1-bar bias) — the reason the PRD scopes per-track calibration rather than a
rule change.

**R2. Scheduler-side ruled clean; marker path ruled honest.** Read-only DB audit: every
flagged plan's `incomingPreRollFrames` matches the track's re-derived anchor within ≤300
frames; A1's alignment A is a genuine phrase boundary of the outgoing track's re-based phrase
map. Later lead (4) reclassifies marker-vs-audible-start: `publishBlendTimingMarkers` +
`DeckColumn` projection verified plan-faithful end-to-end — the A1/A5/A6 mismatch is
**anchor-truth showing through honest markers, not a UI defect**.
*Relevance:* bounds the problem to anchor truth; the PRD's UJ-1 ("the deck-column marker
disagrees with his ear") presumes exactly this honest-marker finding.

**R3. Per-track correlation of audit anchor moves vs the owner's ear (round-1, superseded in
part).** 977 +1.01 bars / heard ~1 bar late; 100 +1.00 / ~3 bars late; 114 +1.05 / ~2 bars
(suspect); 65 −1.74 (**backward**) / ~0.5 bar early; 178 +0.00 (same-bar) / outgoing of the
worst-heard transition. The only backward mover is the only early report.
*Relevance:* established the signed, multi-bar character of the error; superseded by R7/R9
verdicts but is the evidence trail the addendum's class table condenses.

**R4. Open leads resolved 2026-11-10 (read-only investigation).** (1) Phrase-map re-basing
CONFIRMED CLEAN — every MEASURED row's phrase doc is derived from and validated against the
committed grid anchor (`PhraseDerivation.kt`; stale maps cannot survive a grid change via
`PhraseMapDoc.validSpans`/`isCompatibleWith`). (2) 65's old-vs-new anchor A/B mapped:
candidates 22.45 s (old) vs 20.05 s (new) vs 20.74 s (+2 beats from new), each verdict mapping
to a distinct rule defect. (3) 178/A5 decomposed — MVP-mode confirmed (BPM_FALLBACK + empty
phrase map → "mvp" bar-lane on a pre-CAP-1 anchor phase) AND a stranding finding (114/149/178
committed BPM_FALLBACK conf 0.0 on their PRE-CAP-1 anchors while the same-code fresh capture
produced MEASURED fits: 114 → 2,189,280 @ 0.92, 149 → 2,742,240 @ 0.76, 178 → 151,680 @ 0.77).
*Relevance:* (1) is the consistency invariant the editor's calibration write must preserve
(FR-3's "re-derived or invalidated in the same atomic write, never stale"); (3) is the
stranded-row inventory that motivates the PRD's library entry point (UJ-2).

**R5. Stranding nuance + remediation + code-level follow-up.** The live promotion/relabelling
lane DID visit all six rows; pre-sweep coordinates survive only in
`cap1-downbeat-audit-all-2026-11-09.txt`. `isPromotionEligible` (`TrackAnalysisResolver.kt:608`)
admits BPM_FALLBACK rows unconditionally, and `BeatGridDoc`'s KDoc documents the fallback
relabel as "retained legacy MVP grid — legacy anchors preserved" (Story 7.2 marker repair):
the three rows are designed to be re-promoted on the next warm-up encounter but had not
re-captured by listening-pass time. **Remediation = owner runs Scan Library (or a live
session long enough to churn the warm-up queue) then re-judge A5; code-level follow-up = a
warm-up completion invariant** so "the sweep completed" is not inferable from a probe
artifact alone.
*Relevance:* the warm-up completion invariant is an explicit open engineering lead; the
Scan-Library-then-re-judge step is the owner-side remediation for the stranded rows the
editor's UJ-2 targets.

**R6. Anchor-truth instrument exists.** `BeatGridDerivation.derive` gained an opt-in
`onScanTrace` ([GrooveScanTrace] — per-candidate-bar masses/gates emitted inline, nothing
re-derived; unset ⇒ byte-identical behavior; **collect-then-select** so the trace shows the
whole bounded window while the selected anchor stays "earliest qualifying bar with a
successful snap"); resolver diagnostics-only `captureStructureSignals` delegator; audit probe
prints traces behind `OCBP_DOWNBEAT_GROOVE_TRACE=1`. All rule fixtures re-ran green.
*Relevance:* "the instrument exists" — the direct basis for the PRD's Suggest affordance
(FR-6) and its persisted-candidates assumption.

**R7. Owner groove-landing verdicts (dedicated file listens) — CAP-1 rule 3-for-3 WRONG on the
involved tracks.** 65 → 0:22.45 (OLD anchor 1,077,600; ≈7 beats after the rule's k=1 pick =
k=2's bar line minus 1 beat on today's fit — NOT a current-lattice bar line; the old
coordinate belongs to a pre-6.5-era grid); 100 → ≈0:11.0 (the **steadyStart bar-0 line**
531,840 — a position the scan structurally never re-picks; the k=4 undershoot hypothesis is
DEAD); 977 → 0:11.93 (the **steadyStart bar-0 line** 572,640 = old anchor; the rule's k=1
639,360 rejected). Consequences recorded in the input: (a) the 2026-11-08 "+1 bar wanted"
premise behind the CAP-1 pins is overturned; **the prime suspect for the original mis-hearing
is CAP-2's gain-stuck readback polluting the 11-08 A-pass impressions** (current
understanding: CAP-1 chased a read created by the gain defect — full global mirror never
landed, the incoming stayed silent through the run-up). (b) The library-wide 154-mover
re-derivation was suspect until spot-checks. (c) 65's verdict cannot be expressed by ANY
same-lattice anchor-coordinates rule — finding candidates: include bar 0 as a mass-gated
establishment candidate (100/977 class), and a meter/fit-phase (which-beat-is-1) or
**per-track owner-calibration lane** (65 class). No rule change implemented.
*Relevance:* (c) is the direct origin of the editor feature ("this IS the per-track
owner-calibration lane"); (a) is a causal/epistemic finding about why the CAP-1 pins happened.

**R8. Machine-trace verdicts (superseded where contradicted by owner verdicts).** 100's
k=1→k=4 undershoot matched the in-mix hearing but is DEAD as a fix (owner picked steadyStart
bar 0); 65's mass data cannot produce a beat-level offset from bar selection (k=1 rising
+25.9% snaps 962,400; k=2 +64.4% has NO snappable fitted beat) → fit/meter-phase class;
977's k=2 unanchorable under any current gate (moot — owner anchored bar 0); 178's fresh
MEASURED fit anchors at the SAME 151,680 phase as its fallback commit — re-promotion upgrades
provenance + phrase lane but will NOT move A5's outgoing phase; 114/149 fresh fits remain
un-adopted (fallback-retained) — **re-promotion + re-judge still pending the anchor-rule
decision**.
*Relevance:* establishes which stranded rows re-promotion can and cannot fix — the factual
basis for the addendum's "176 operational" note.

**R9. Spot-check re-run verdicts + routing (b).** Corrected protocol; owner free-listened the
six biggest movers (kick-verified): 166 → 0:21.50 = the committed anchor — rule confirmed
correct; 231 → 0:44.00 = committed bar +13; 176 → 1:07.00 = retained-lattice bar +13; 13 →
0:45.00 = committed bar-27 line − 1 beat; 126 → 0:43.60 = committed bar-14 line − 1 beat; 68 →
0:44.00 = NOT on-lattice (bar-phase 3.485 beats) — ambiguous. **Tally 0 OLD-true / 1
committed-true / 5 neither → routing (b) MIXED: no unwind, keep the rule, file the per-track
classes** (route (a) unreachable). Classes filed: **meter/fit-phase = 65, 13, 126**
(identical "musical 1 = committed bar line − 1 beat" signature; 13's displacement stable
across ~20 bars — constant fit-phase, not drift); **which-bar = 231, 176** (right lattice,
wrong bar, both anchored ~13 bars before the audible groove start); **68 ambiguous**. Signed
scatter confirmed in both directions (engine anchor before groove start on 5/6 spot-checks by
~8–32 bars; late on the involved tracks). **176 operational note:** neither the retained OLD
(0:48.92) nor the audit fresh NEW (0:22.43) lands the owner's groove start (1:07.05) —
re-promotion alone will NOT fix 176 (the fresh fit is 32 bars early); 126/176 remain
BPM_FALLBACK-retained stranded rows. No planner/UI lane touched; no fix story scoped — the
establishment bar-selection and fit-phase lanes remain **open owner-decision items**.
*Relevance:* the failure-class taxonomy the PRD's primitives map 1:1 onto (FR-3/FR-4), the
routing decision the PRD's non-goals freeze, and 166 as the regression control.

**R10. 68 two-timestamp follow-up + degeneracy caveat.** The 22.00 s two-timestamp gap = 16
bars at 1.375 s/bar (≈174.5 BPM) — committed fit's tempo confirmed within ~0.27%, killing the
fit-interval-error hypothesis. The owner then self-corrected: the reports were **32-bar marks
counted from 0:00**, not groove-detected downbeats — the ½-beat fit-phase reading is
**withdrawn as count-derived; 68 stays UNRESOLVED** (open question: the anchor's bar index +
the true groove start). **Degeneracy caveat:** five of six committed lattices are
≈0-start-aligned (anchor within 0.04–0.11 s of a bar-multiple from 0; 166 the exception), so
count-marks from 0 and committed bar lines nearly coincide — round-2 fits for 231/176 are
provisional; 13/126 keep best-explained status; 166 stays robust. **Instrument change for
further rounds: candidate A/B picks** (given moments, owner picks the groove's first "1") —
the protocol that produced every robust verdict (65/100/977/166); free-position reports have
failed three rounds. Candidate sheet staged (68/231/176/13/126 + 166 control). **A machine-side
complement — groove-scan trace on 68 via the existing `OCBP_DOWNBEAT_GROOVE_TRACE` probe
(~4 min, provisioned JDK 17, owner approval needed) — can show the rule's establishment-window
masses around 0:33–0:44.**
*Relevance:* 68's unresolved status is why the PRD's SM-1 demands "68 resolved" and why the
addendum routes 68 to Suggest A/B + Audition; the A/B protocol and the 68 probe are open
diagnostic leads outside the app.

### Input section 2 — owner proposal: per-track grid/cue visual editor

**E1. Proposal + motivation.** Visual grid/cue editor in the app: tap/click the wave for a
track → see grid alignment over the waveform → adjust BOTH the grid and the transition cue
point, persisted to the database. Motivation: the verbal listening protocol (bar-1 / beat-5 /
phrase-count) failed three rounds; a visual instrument makes the owner's ear the direct
ground truth. This IS the "per-track owner-calibration lane" already floated for the 65
meter/fit-phase class. Full story work deferred to a NEW SESSION per the owner.
*Coverage:* PRD §0/§1 (motivation, protocol retired), §1 "the owner calibrates; the engine
obeys". Covered.

**E2. Design seeds.** Entry = waveform area on a deck column / library row detail → editor
overlay showing the `waveform_overview` sidecar field + committed grid overlay (**beat ticks /
bar lines / 16-bar phrase blocks / anchor marker / outro-mix-out if present**). Adjustment
primitives map 1:1 to the diagnosed failure classes: (a) **bar-index nudge** (set which bar is
"1" — which-bar class: 977/100/231/176), (b) **beat-phase rotate** (±1 beat / ±½ beat —
meter/fit-phase class: 65/13/126), (c) **interval micro-stretch** (rare tempo-drift case). A
**"suggest" affordance** can surface the groove-scan trace's mass-gated candidates (the
instrument exists). A per-track **cue point** (preferred transition start phrase/bar) stored
alongside; **how it feeds AD-28's precedence order (below the Mix-Out ceiling?) is the
story's central design decision**.
*Coverage:* FR-1/FR-2 (overlay content, both entries), FR-3/FR-4/FR-5 (primitives with class
members), FR-6 (Suggest), FR-7/FR-8 + glossary "Preferred Transition Start" + OQ-4 (cue in
AD-28, below the ceiling). Covered, with refinements — see G5/G6 notes (16-bar granularity;
cue read as Alignment Point A).

**E3. Storage shape.** Additive, presence-gated sidecar docs on the versioned `analysis` row
(`owner_grid_calibration_doc` / `owner_cue_doc`) — **no `CURRENT_VERSION` bump** (AD-26 /
ENH NFR-D precedent); **control-thread-only writes** (AD-9/AD-14/AD-26); docs carry an
explicit **owner-authored marker** and a hard rule: **re-derivation / warm-up promotion NEVER
overwrites an owner-calibrated row** (extends the 7.3 discard-on-active rule — editing a
loaded/committed track needs the same re-arm discipline).
*Coverage:* glossary (Grid Calibration Doc / Cue Doc / Owner-Authored Marker / Never-Overwritten
Rule), FR-10, FR-11, NFR-B, addendum §E. Fully covered.

**E4. Invariants the story must state.** (i) **edits flow as commands through the AD-3
pipeline (UI pure projection)**; (ii) cue/grid affect transition **TIMING only** —
picker/no-repeat/AD-8 commit gate unchanged (ENH FR-8 precedent); (iii) every cue-influenced
decision recorded in the **MixPlan** (AD-6); (iv) **parity both targets** (NFR-1); (v) UX
tokens throughout (UX-DR1-5); (vi) folded view likely does not host the editor (UX-DR19/20 —
desktop-first like library picking); (vii) waveform drag composes with UX-DR22's
banned-gesture list explicitly (editing context, not live control); (viii) Android Auto
projection untouched; (ix) Audition path = load on a deck and play from the candidate
position (MVP) — silent preview path post-MVP.
*Coverage:* (ii) FR-8/FR-13; (iii) FR-12; (iv) NFR-A; (v) FR-1 + NFR-E; (vi) FR-2 + non-goals
+ addendum §B; (vii) FR-1 + addendum §C; (viii) non-goals; (ix) FR-9 + non-goals.
**(i) is NOT stated anywhere in the PRD or addendum — see G1.**

**E5. Relation to the parked candidate A/B round.** The editor supersedes the A/B round as
the CALIBRATION instrument (owner sets truth directly, no verbal protocol); the A/B round
keeps diagnostic value for classifying the rule's failures library-wide (which decides
whether a rule amendment is ALSO needed beyond per-track calibration) — run later only if
wanted.
*Coverage:* PRD non-goals ("the parked candidate A/B round keeps diagnostic value only … No
rule amendment is scoped here even if A/B diagnostics later justify one") + addendum §A.
Covered.

**E6. Next-session entry + epic slot.** `bmad-product-brief` or straight to `bmad-prd` as an
addendum to the 2026-10-18 PRD, then the canonical path (epics → spec → stories). Suggested
epic slot: **Epic 8** (`8-1-owner-grid-cue-editor`).
*Coverage:* addendum §F (Epic 8 slot). The PRD was written as a standalone increment PRD that
references the 2026-10-18 PRD rather than a literal addendum to it — a process variation, not
a requirement drop.

---

## (b) Gap analysis

Severity scale: **High** = requirement-relevant and actionable now; **Medium** = context or
lead that should be recorded or re-queued; **Low** = nuance/minor wording.

### G1 (High) — AD-3 command-pipeline invariant silently dropped

The input's invariant list explicitly requires the story to state that **"edits flow as
commands through the AD-3 pipeline (UI pure projection)"**. The PRD never says this: no FR,
NFR, or glossary entry mentions the command pipeline, AD-3, or "UI emits commands / pure
projection" for editor edits (grep confirms the only "pipeline" hits are the audio preview
pipeline). The PRD covers the *storage* side of discipline (control-thread-only writes,
FR-10/NFR-D) and the *glow* side ("no automation-glow semantics"), but not the *command-flow*
side. An editor that wrote `MixerState` directly, or applied a calibration outside the
reducer, would violate the spine with nothing in the PRD to catch it. Suggested disposition:
one consequence line under FR-1 or FR-10 ("editor edits are commands through the AD-3
pipeline; the editor is a pure projection, never a direct state mutator").

### G2 (Medium) — CAP-2 gain-stuck readback finding dropped (causal context + epistemic caution)

The input records (R7, consequence (a)) that **the 2026-11-08 "+1 bar wanted" premise behind
the CAP-1 pins is overturned, with the prime suspect being CAP-2's gain-stuck readback
polluting the 11-08 A-pass impressions** — "CAP-1 chased a read created by the gain defect —
full global mirror never landed, the incoming stayed silent through the run-up." Neither the
PRD nor the addendum mentions CAP-2, the gain mirror, or the polluted-impression finding
(grep confirms zero hits). Two reasons it matters:
1. **Epistemic caution for this increment's own evidence:** the Audition path (FR-9) and the
   success metric SM-1 ("replayed/auditioned transitions land on the owner's
   ear-verified downbeat") trust what the owner hears through the deck path. The input's
   finding is precisely that an in-mix verdict can be polluted by a delivery defect
   (silent/stuck gain). A one-line caution — "owner verdicts through the audible path assume
   the CAP-2-class delivery defects stay fixed; a silent run-up invalidates an audition" —
   would protect SM-1 from a false failure (or worse, a false pass).
2. **Narrative honesty:** the PRD's vision says the spot-check "proved what remains is
   per-track anchor truth" without recording that the CAP-1 pins themselves were built on a
   likely-polluted premise. The addendum is the right home (§A evidence digest).

### G3 (Medium) — Stranding/warm-up follow-ups compressed and overstated

Three related input items are absent or restated stronger than the input supports:

- **Warm-up completion invariant (dropped):** the input's explicit code-level follow-up —
  "a warm-up completion invariant so 'the sweep completed' is not inferable from a probe
  artifact alone" (R5) — appears nowhere. It is not an editor requirement, but it is an open
  lead that will be silently lost if this PRD is treated as having consumed the CAP-1
  section. Disposition: re-queue in `deferred-work.md` (it stays open) or a note in the
  addendum's downstream pointers; do not fold it into this increment silently.
- **Owner remediation step (dropped):** "owner runs Scan Library (or a live session long
  enough to churn the warm-up queue) then re-judge" (R5) — the concrete step that determines
  whether 114/149's stranded rows even need calibration. The addendum §A's "176 operational"
  note jumps straight to "Owner calibration is the only fix lane for these rows."
- **"Only fix lane" overstates the input:** the addendum says re-promotion will not fix 176
  and then generalizes: "Same shape for the BPM_FALLBACK-stranded 114/149/178 pending
  re-judge. Owner calibration is the only fix lane for these rows." The input says
  something weaker and different (R8): 114/149's fresh fits are **high-confidence MEASURED
  (0.92 / 0.76) and their re-promotion + re-judge is still pending** — they may well land
  correctly after re-promotion; only 176 (fresh fit 32 bars early) and 178 (fresh fit at the
  same phase as the fallback commit) are known not-fixable-by-re-promotion. "Only fix lane"
  is also self-contradictory with "pending re-judge" in the same sentence. Disposition:
  soften to "for 176/178 re-promotion provably won't fix the phase; for 114/149 re-promotion
  + re-judge is still the first lane, calibration the fallback."

### G4 (Medium) — FR-9's inactive-only Audition contradicts UJ-1 (and the input's deck-entry use case)

The input's audition seed is simply "load on a deck and play from the candidate position
(MVP)" (E4-ix), and its deck entry exists precisely for **mid-set correction on the loaded
track** (E2: "entry = waveform area on a deck column"). The PRD then adds a constraint the
input never stated: FR-9 — "**Audition requires the track inactive (not
loaded/committed/armed); while active, the editor disables Audition**." But the PRD's own
UJ-1 narrates the opposite: the editor opens **on the loaded track** from the deck waveform,
the owner sets bar 1, "hits Audition — the deck plays from the corrected downbeat and it
lands." As written, FR-9 disables the exact flow UJ-1 dramatizes, and with it the input's
primary use case. This is an internal inconsistency the reconciliation must flag even though
the input is silent on the active/inactive rule (the PRD introduced it). Disposition: either
(a) UJ-1 must be rewritten to "save → reload/next load → verify", or (b) FR-9 needs a
defined audition-while-loaded semantic (e.g., audition = seek the loaded deck to the
candidate position with the saved calibration applied on next load, or a reload-through-
Audition command). Owner/architecture decision; do not ship both texts as-is.

### G5 (Low) — 68's machine-side diagnostic probe dropped as an open lead

The input's final lead (R10): a **groove-scan trace on 68 via the existing
`OCBP_DOWNBEAT_GROOVE_TRACE` probe (~4 min, provisioned JDK 17, owner approval needed)** can
show the rule's establishment-window masses around 0:33–0:44 — a cheap machine-side
complement to the editor's Suggest for the one UNRESOLVED track. The PRD routes 68 to
"Suggest A/B + Audition" and makes "68 resolved" part of SM-1, but never records the probe
lead. Low severity (diagnostic, outside the app), but it is the only remaining open
instrumentation item from the CAP-1 section and would otherwise be lost.

### G6 (Low) — Two restated-differently nuances (record, don't necessarily change)

- **Overlay phrase-block granularity:** the input seed specifies "**16-bar** phrase blocks"
  in the committed grid overlay (E2); the PRD's Waveform Overlay says only "phrase blocks"
  and leaves granularity to downstream UX. The Analysis-Enhancements phrase map is 4/8/16/32-bar,
  so a fixed 16-bar display rule is a real display decision, not a free variable — worth one
  line in Sally's DESIGN/EXPERIENCE increment rather than silence.
- **Cue interpreted as Alignment Point A, not the seed's plainer "transition start":** the
  input calls the cue a "preferred **transition start** phrase/bar" (E2); the PRD's glossary
  deliberately reads it as "a preferred candidate for the blend's **Alignment Point** (hence
  start)" — i.e., the audible blend S begins run-up *before* the cued position. This is
  consistent with Story 7.1's "the transition's start frame corresponds to a Phrase
  Boundary of the playing pattern," so it is a defensible interpretation, not an error — but
  it is an interpretation of an ambiguous seed with an audible consequence (the owner hears
  the blend begin before the cue). The addendum's §B rejected-alternatives list records
  "cue = deck start-in" and "cue = grid re-anchor" but not the S-vs-A reading choice. One
  sentence in §B would make the choice explicit and reviewable.

### Coverage confirmed (no action)

The following input items are faithfully carried and were checked explicitly: the proposal
and its motivation (E1); both entry points and unfolded-only hosting with the fold-mid-edit
assumption (E2 → FR-2 + OQ-5); overlay presence-gating with no placeholder blocks (E2 → FR-1);
the three primitives with their exact class memberships 977/100/231/176 and 65/13/126 and
the ±1 / ±½-beat rotate vocabulary (E2 → FR-3/FR-4); interval micro-stretch as a rare,
bounded fine-adjust (E2 → FR-5 + OQ-6); Suggest reading persisted mass-gated candidates with
no edit-time analysis and a disabled-with-microcopy state (E2 → FR-6 + OQ-2); cue authoring
with snap rule, exact-frame retention, clear/replace semantics, and calibration re-snap
(E2 → FR-7 + OQ-4); cue consumption inside AD-28's precedence with the hard Mix-Out ceiling,
full/extended precedence intact, not-honored reasons recorded, and late-cue compression
deferred as an open question (E2 → FR-8 + OQ-1); storage doc names, no version bump,
control-thread-only writes, Owner-Authored Marker, Never-Overwritten Rule extending 7.3's
discard-on-active discipline (E3 → FR-10/FR-11/NFR-B/D, addendum §E); invariants (ii)–(ix)
of E4 as listed above; the A/B round's superseded-as-calibration / retained-as-diagnostics
status (E5 → non-goals + addendum §A); the routing (b) freeze — no detector/derivation rule
changes, establishment rule kept (R9 → non-goals); the failure-class table including 68
unresolved → Suggest/Audition and 166 rule-correct → regression control (R9/R10 → addendum
§A); the degeneracy caveat and its resolution by the editor ("owner sets truth directly") —
the PRD correctly does NOT inherit the withdrawn ½-beat-68 reading while keeping the ±½-beat
primitive from the seed (R10 → addendum §A, FR-4); the Epic 8 slot (E6 → addendum §F).
