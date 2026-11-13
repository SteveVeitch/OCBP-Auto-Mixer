# Reconciliation — CAP-1 spot-check listen sheet → Owner Grid/Cue Editor PRD (2026-11-10)

**Input:** `test-artifacts/cap1-spotcheck-listen-sheet-2026-11-10.md`
**Checked:** `prd.md` + `addendum.md` in this folder.
**Reading rule applied (per tasking):** round-1 verdicts are SUPERSEDED/RETRACTED (not
durable); round-3 content is a follow-up; durable content = the corrected re-run verdicts
(routing tally + class table), the 68 two-timestamp follow-up, the degeneracy caveat, and the
staged candidate A/B round table.

**Verdict: no material gaps.** Every durable item is carried into the PRD/addendum, and every
superseded claim was correctly *not* carried (§C). Five minor findings (G1–G5) and three
provenance observations (O1–O3), none requirement-breaking.

---

## A. Extract — requirement-relevant items

### A.1 Selection, conventions, provenance

- Spot-check = the **six biggest movers by |Δ bars| among MEASURED rows with resolvable
  files** (tracks-table lookup, read-only). Substitutes named but unused: 989 Wrong Phase,
  Right Time (+8.00), 66 Pushy Party (+7.75), 50 Substance (−7.75), 157 That's Basically It
  (−7.50).
- Routing context: the owner's dedicated listens found the CAP-1 groove rule **3-for-3 LATE on
  977/100/65**, overturning the 2026-11-08 "+1 bar wanted" premise; the **library-wide
  154-mover re-derivation was suspect** pending these spot-checks (resolved by routing (b),
  A.5).
- Conversion conventions (evidence integrity): anchors are **48 kHz-anchor frames**; seconds =
  frames ÷ 48,000 (exact for every row); timestamps assume the **app/file timeline starts at
  0** — the same convention as the 65/100/977 listens, which matched the owner's player.
- Session discipline: read-only — no DB writes, no tags opened, no code changed.

### A.2 The six tracks (anchors used as evidence)

| # | id | file (`C:\Users\steve\Music\…`) | OLD anchor (pre-CAP-1) | NEW anchor (groove rule) | rule direction | Δ bars | conf |
|---|----|--------------------------------|------------------------|--------------------------|----------------|--------|------|
| 1 | 176 | `YT-Liked\Rufige Kru, Goldie & Submotive - People & Places (Submotive VIP).mp3` | **0:48.92** (2,348,160) | **0:22.43** (1,076,640) | backward (−26.49 s) | −19.00 | 0.65 |
| 2 | 126 | `YT-Liked\MANIA - On The Gas.mp3` | **0:24.72** (1,186,560) | **0:07.93** (380,640) | backward (−16.79 s) | −12.25 | 0.83 |
| 3 | 13 | `YT-Liked\A.M.C & Phantom - Lose Your Shit.mp3` | **0:21.98** (1,055,040) | **0:08.27** (396,960) | backward (−13.71 s) | −10.00 | 0.67 |
| 4 | 231 | `YT-Liked\Voltage - Barbera (VIP).mp3` | **0:39.47** (1,894,560) | **0:26.11** (1,253,280) | backward (−13.36 s) | −9.75 | 0.87 |
| 5 | 68 | `YT-Liked\Flowidus & Frisco - Outlaw.mp3` | **0:22.12** (1,061,760) | **0:33.15** (1,591,200) | forward (+11.03 s) | +8.00 | 0.89 |
| 6 | 166 | `YT-Liked\Rendah - Dub Monster (VIP).mp3` | **0:10.61** (509,280) | **0:21.51** (1,032,480) | forward (+10.90 s) | +8.00 | 0.81 |

Round-1 listen notes (superseded context): 126/13 NEW anchors sit very early (~8 s,
plausibly intro territory); 166's OLD anchor sits early (~10.6 s) with the rule moving ~11 s
later. The sheet was deliberately neutral — no candidate pre-briefing.

### A.3 Settled routing plan (what each verdict feeds)

- **Backward movers (176/126/13/231):** OLD true → rule's backward move wrong on a track it
  moved EARLIER (strengthens unwind; rule error independent of direction). NEW true → rule
  earned its move. NEITHER-earlier → both anchors late (right direction, undershot —
  bar-0-inclusive establishment candidate).
- **Forward movers (68/166):** OLD true → forward move wrong = 3-for-3 late-landing pattern
  confirmed outside the involved tracks. NEW true → rule earned its move. NEITHER-earlier →
  both late again.
- **Aggregation:** majority-OLD → scope the CAP-1 unwind story (derivation fingerprint v2
  whose establishment includes the steady-start **bar 0** as a mass-gated candidate; the 65
  meter/fit-phase class is **NOT expressible as a same-lattice rule change** — separate
  deferred lane; owner approval before implementing). **Mixed → no unwind; keep the rule; file
  the per-track classes.** Under no variant are the **planner/UI lanes touched**.
  *(Scoping note: this constraint belongs to the routing decision — see O1.)*

### A.4 Round 1 — SUPERSEDED / RETRACTED (not durable)

- Owner verdicts + tally (2 NEW-true [176, 166] / 0 OLD-true / 4 neither) **retracted same
  evening**: owner self-identified the protocol error ("I was checking for the wrong thing" —
  positions not pinned to the groove's first downbeat). Routing was DEFERRED, then resolved by
  the re-run.
- Protocol refinements (same evening): report the **steady groove's first complete bar's
  beat-1 onset — practically the kick that starts that bar** (sub/bass joining is
  corroboration, never the reference — bass entries can lag or re-trigger mid-bar); verify a
  bar-start kick via snares ≈ +0.34 s / +1.03 s and next "1" ≈ +1.38 s (~174 BPM); the bar
  must be the **first complete bar of the steady pattern** (intro bars don't count); if the
  groove is already going at/near 0:00, report that first bar-1 — **never wait for a phrase
  boundary** (16-bar phrase-start observation stays optional metadata).
- Owner's row-2 answer typed "122" → interpreted as **126** (sheet row 2; id 122 is a
  LOW_CONFIDENCE row that was not on the sheet).
- What round 1 still established (retained by the sheet): the **lattice-classification method
  works** (126/231 on exact bar lines, 13 at bar-line − 1 beat, 68 off-phase), and the
  **per-track committed intervals** for later math (48 kHz frames): **13: 16,460; 68: 16,541;
  126: 16,445 (live/retained); 166: 16,352; 176: 16,733 (retained); 231: 16,446**.
- Round-1 claim "re-promotion should FIX 176" — **overturned by round 2** (A.5).
- The earlier 65/100/977 dedicated-listen verdicts were picks among exact grid-line candidates
  (not ordinal counts) and stand.

### A.5 Round 2 — corrected re-run verdicts (DURABLE)

Owner free-listened all six files (groove's first complete bar's beat-1, kick-verified):
**176 → ≈1:07.00; 126 → ≈0:43.60; 13 → ≈0:45.00; 231 → ≈0:44.00; 68 → ≈0:44.00; 166 →
≈0:21.50.**

| id | report | committed-lattice reading | report off by | class |
|----|--------|---------------------------|---------------|-------|
| 166 | 0:21.50 | **= committed anchor** (the rule's NEW, k=0) | 0.010 s | **rule correct** — protocol and engine semantics agree |
| 231 | 0:44.00 | committed bar **+13** line (43.926 s) | 0.073 s | **which-bar** — anchor 13 bars before the audible groove start |
| 176 | 1:07.00 | retained-lattice bar **+13** line (67.047 s) | 0.047 s | **which-bar** — retained anchor 13 bars before; audit fresh NEW 32 bars before |
| 13 | 0:45.00 | committed bar-27 line **− 1 beat** (44.962 s; phase 3.11) | 0.038 s | **meter/fit-phase** (65-class) |
| 126 | 0:43.60 | committed bar-14 line **− 1 beat** (43.563 s; phase 3.11) | 0.037 s | **meter/fit-phase** (65-class) |
| 68 | 0:44.00 | NOT on-lattice — bar-phase **3.485** beats; nearest committed bar line 44.177 s (+0.177 s) | 0.177 s | **ambiguous — finer pass needed** (fit-interval error ≈ −1.6% / off-phase / precision) |

**Tally: 0 OLD-true / 1 committed-true / 5 neither → routing (b) MIXED: no unwind; keep the
rule; file the per-track classes** (filed in `deferred-work.md`, 2026-11-10 section). Route
(a) is unreachable: 0 of 6 favor the pre-rule anchors. Planner/UI lanes untouched; no fix
story scoped. Findings carried to the ledger:

- **Meter/fit-phase class now 3 members (65, 13, 126)** with the identical signature (musical
  "1" = committed bar line − 1 beat); for 13 the phase read ≈3.0 beats in BOTH rounds at
  positions ~20 bars apart → a **stable 1-beat fit-phase displacement** (tempo right, phase
  wrong), not drift.
- **Which-bar class members (231, 176)**: right lattice, wrong bar — both anchored ~13 bars
  before the owner's groove start.
- **Signed per-track scatter confirmed in both directions**: engine anchor sits before the
  owner's groove start on 5/6 (by ~8–32 bars), matches on 1/6; the involved tracks
  (977/100/65) had it landing late.
- **176 operational**: neither the retained OLD (0:48.92) nor the audit fresh NEW (0:22.43)
  lands the owner's groove start (1:07.05) — **re-promotion alone will NOT fix 176** (the
  fresh fit is 32 bars early).
- **68 open**: finer pass requested (report the picked "1" AND the next "1" — two timestamps
  pin local phase + interval); outcome refines 68's class only, routing unaffected.

### A.6 Round 3 — 68 two-timestamp follow-up (DURABLE, post-routing)

- Owner finer pass: 0:44.00 → next "1" ≈ 1:06.00 — gap **22.00 s = 16 bars at 1.375 s/bar
  (≈174.5 BPM)**; the committed fit's tempo confirmed **within ~0.27%** (kills the
  fit-interval hypothesis).
- Owner then self-corrected: the reports were **32-bar marks counted from 0:00** (44.00 =
  32×1.375; 66.00 = 48×1.375 — exact), not groove-detected downbeats → the **½-beat fit-phase
  reading is withdrawn as count-derived**; **68 stays unresolved**. Useful datum regardless:
  the owner's perceptual count-grid puts bar-1 at ≈0:00 on 68 and **agrees with the committed
  lattice on the bar lines**; the open question is the anchor's bar index (which-bar) and the
  true groove start.
- **Degeneracy caveat** (recorded in `deferred-work.md`): **5/6 committed lattices are
  ≈0-start-aligned** (anchor within 0.04–0.11 s of a bar-multiple from 0; 166 the exception),
  so count-marks from 0:00 nearly coincide with committed bar lines → round-2 bar-line fits
  for **231/176 are provisional** (count-mark-indistinguishable); **13/126 keep best-explained
  meter/fit-phase status** (no count-mark reading fits within 0.25 s); **166 stays robust**
  (report = committed anchor to 0.01 s, fits no count-mark). **Routing (b) unchanged.**

### A.7 Staged candidate A/B round (protocol-hardened instrument; pending)

Premise: free-position reports failed three rounds; **candidate picks produced every robust
verdict (65/100/977/166)**. Instrument change for further rounds: given moments, owner picks
the ONE that is the groove's first downbeat; "None of these" is valid. Staged candidates
(committed-lattice / owner-report positions, exact conversions):

| id | candidates |
|----|------------|
| 68 | 0:22.12 (OLD anchor) · 0:33.15 (committed anchor — the rule's pick) · 0:44.00 (32-bar mark) · 0:44.18 (committed bar-8 line) |
| 231 | 0:26.11 (committed anchor) · 0:39.47 (OLD anchor) · 0:43.93 (committed bar +13 ≈ owner's 0:44.00) |
| 176 | 0:48.92 (retained OLD anchor — currently live) · 0:22.43 (audit fresh NEW) · 1:07.05 (committed-lattice bar +13 ≈ owner's 1:07.00) |
| 13 | 0:08.27 (committed anchor) · 0:21.98 (OLD anchor) · 0:44.96 (bar-27 − 1 beat ≈ owner's 0:45.00) · 0:45.31 (bar-27 line) |
| 126 | 0:24.72 (retained OLD anchor — currently live) · 0:07.93 (audit fresh NEW) · 0:43.56 (bar-14 − 1 beat ≈ owner's 0:43.60) · 0:43.91 (bar-14 line) |
| 166 | control: 0:21.51 (committed anchor — expect this picked) |

Purpose: the 13/126 ±1-beat pairs directly test the meter/fit-phase class; the 68/231/176
anchor-vs-mark picks resolve which-bar vs count-artifact. **Optional machine-side complement:**
a groove-scan trace run on 68 (existing `OCBP_DOWNBEAT_GROOVE_TRACE` probe, ~4 min, provisioned
JDK 17) — **on owner approval** (would show the rule's establishment-window masses around
0:33–0:44, per `deferred-work.md`).

### A.8 Superseded / retracted (explicitly NOT durable)

Round-1 verdicts and tally; round-1 per-track classifications (126 "on-lattice wrong-bar", 68
"ambiguous" pre-two-timestamps, 13 as "first recurrence" of the 65 class, 166 "NEW true",
176 "NEW true"); "re-promotion should FIX 176"; round-3's ½-beat fit-phase reading (withdrawn
as count-derived); listen-note speculation (126/13 ~8 s intro territory; 166 OLD early); the
2026-11-08 "+1 bar wanted" premise (overturned).

---

## B. Gap analysis

### B.1 Coverage matrix — durable input items vs artifacts

| Durable item | Carried at | Status |
|---|---|---|
| Routing tally 0 OLD-true / 1 committed-true / 5 neither → (b) MIXED, no unwind, rule kept, route (a) unreachable | addendum §A "Routing (b) stands: 0 OLD-true across every round; 166 rule-correct at 0.01 s"; PRD §6 Non-Goals ("CAP-1 routing (b) stands … establishment rule is kept as-is") | ✔ essence carried (the 1/5 split implied by the class table) |
| Failure-class members + signatures (which-bar: 977/100/231/176, ~13 bars before; meter/fit-phase: 65/13/126, "musical 1 = committed bar line − 1 beat", 13 stable across ~20 bars, not drift; unresolved: 68; control: 166 at 0.01 s) | addendum §A class table; PRD FR-3 ("231, 176, 977, 100"), FR-4 ("65, 13, 126"), UJ-1, UJ-2 | ✔ |
| 176 per-track fact: re-promotion alone will NOT fix (fresh fit 32 bars early) | addendum §A "176 operational"; PRD UJ-2 ("will not be fixed by re-promotion alone") | ✔ |
| 68 two-timestamp follow-up (tempo confirmed ~0.27%; interval hypothesis killed; 32-bar-marks self-correction; ½-beat reading withdrawn; 68 unresolved) | addendum §A unresolved row ("two-timestamp pass killed the fit-interval hypothesis (tempo confirmed within ~0.27%); owner count-grid puts bar-1 ≈0:00; the open question is the anchor's bar index + the true groove start") | ✔ |
| Degeneracy caveat (5/6 ≈0-start-aligned; 231/176 provisional; 13/126 best-explained; 166 robust) | addendum §A verbatim + "now moot for calibration … the editor sidesteps the degeneracy entirely" | ✔ (quantifier 0.04–0.11 s co-sourced from `deferred-work.md`, see O2) |
| Staged candidate A/B round — supersession of free-position reporting; diagnostic-only, outside the app; member set 68/231/176/13/126 + 166 control | addendum §A ("staged sheet on the listen sheet … retains diagnostic value only — for a possible future rule amendment … explicitly not this increment"); PRD §6 ("parked candidate A/B round keeps diagnostic value only, outside the app — the editor supersedes it") | ✔ |
| Three-rounds-failed / candidate-picks-robust framing | PRD §1; addendum §A ("round 1 retracted on protocol, round 3 self-corrected as count-marks from 0:00; only candidate picks produced robust verdicts (65/100/977/166)") | ✔ (round-2 label "beat-5" — see G5) |
| Track IDs + timestamps as evidence (A.2/A.5/A.7 tables) | addendum §A table (members); per-track timestamps live in the input + `deferred-work.md`, which the PRD §0 cites | ✔ (timestamp-level detail correctly left to the evidence docs) |
| Per-track committed intervals (A.4), conversion conventions (48 kHz anchor, timeline 0) | PRD §3 glossary ("source-file frames at the 48 kHz anchor"); intervals are classification math provenance, not downstream requirements | ✔ adequately |
| "Signed scatter in both directions" (engine early on 5/6 by ~8–32 bars; late on 977/100/65) | PRD §1 ("three signed failure classes no library-wide rule can express"); addendum class rows | ✔ qualitatively (the 8–32-bar quantifier not carried — immaterial) |
| Read-only session discipline / no planner-UI touch from routing | addendum §A + PRD §6 (rule changes none) | ✔ (see O1 for FR-8 provenance) |

### B.2 Findings

- **G1 — 68's provisioned machine diagnostic absent from the PRD/addendum digest (minor
  drop).** The sheet (and `deferred-work.md`'s CAP-1 section) stages an optional groove-scan
  trace on 68 (`OCBP_DOWNBEAT_GROOVE_TRACE`, ~4 min, provisioned JDK 17, **on owner
  approval**) — the machine-side complement for exactly the open question addendum §A names
  ("the anchor's bar index + the true groove start"), and the same instrument family that
  feeds FR-6's Suggest candidates. The PRD/addendum park the A/B round but never mention the
  pending trace; SM-1 requires "68 resolved" with no pointer to this cheaper pre-path. It is
  recorded in `deferred-work.md` (a cited co-input), so nothing is lost globally — but the
  addendum's 68 row would be the natural place for it. Also relevant to FR-6's assumption:
  68 is a legacy row (Suggest disabled until a capture persists candidates); the trace is how
  its candidates would first exist.
- **G2 — provisionality of the 231/176 which-bar reading not echoed where the PRD body cites
  it (nuance placement).** Per the degeneracy caveat, round-2 which-bar fits for 231/176 are
  provisional (count-mark-indistinguishable). The addendum retains the caveat, but PRD UJ-1
  ("the anchor marker sits ~13 bars before the audible groove") and FR-3's member list state
  it as settled fact. No design consequence (the primitives serve all classes either way and
  the editor sidesteps the degeneracy), but the PRD body reads more settled than the evidence
  sheet claims.
- **G3 — UJ-2's class parenthetical is inconsistent with the class table (minor wording).**
  "(which-bar + meter/fit-phase classes: 65/13/126.)" lists three meter/fit-phase members
  under a two-class label and omits **176** — the stranded which-bar member named in the same
  sentence; 65 is not among the sheet's six movers and is not a named stranded row in this
  input. FR-3 (231, 176, 977, 100) and FR-4 (65, 13, 126) rosters are correct; only UJ-2's
  parenthetical is off.
- **G4 — "only fix lane" roster narrower in the addendum than in the PRD (minor).** Addendum
  §A scopes "Owner calibration is the only fix lane" to 176 (+ same-shape 114/149/178 —
  verified co-sourced from `deferred-work.md`/companion logs, not from this sheet); PRD UJ-2
  asserts it for "176/126". The sheet's data supports 126 as well (truth ≈0:43.60 vs retained
  OLD 0:24.72 vs audit fresh NEW 0:07.93 — neither anchor lands), but the addendum never names
  126 in that claim.
- **G5 — the "beat-5" round label is untraceable to this input (wording; co-sourced).** PRD §1
  and addendum §A say the three verbal rounds were "bar-1 / beat-5 / phrase-count reports";
  the label originates in the `deferred-work.md` owner proposal (line ~127), not in this
  sheet. The sheet's own protocol labels are: round 1 = bar-1 reports (retracted); round 2 =
  **beat-1 onset of the groove's first complete bar** (kick-verified); round 3 = 32-bar
  count-marks ("phrase-count"). If "beat-5" is meant as round 2's label it conflicts with the
  sheet's explicit "beat-1" protocol; if it describes round 1's ordinal-count error mode, the
  sheet doesn't say so. Verify against `cap1-lead-investigation-2026-11-10.md` if the label
  matters downstream; it does not affect any requirement.

### B.3 Observations (provenance / verification notes, not gaps)

- **O1 — "planner/UI lanes untouched" vs FR-8.** The sheet's constraint scopes the CAP-1
  routing outcome (no unwind → no rule/planner change *from the spot-check*). FR-8's scheduler
  touch (Preferred Transition Start) comes from the separate owner proposal in
  `deferred-work.md`, and PRD §6 still holds "no detector or derivation rule changes". No
  contradiction — noted so a reviewer doesn't read the sheet line as prohibiting the cue's
  AD-28 preference slot.
- **O2 — degeneracy quantifier.** Addendum's "anchor within 0.04–0.11 s of a bar multiple from
  0:00" is not stated numerically in this sheet; it is co-sourced from `deferred-work.md`
  (line ~107). Recomputation from the sheet's own numbers (committed intervals × anchors)
  gives 13 ≈ 0.040 s, 126 ≈ 0.053 s, 231 ≈ 0.071 s, 68 ≈ 0.068 s, 176 ≈ 0.115 s, 166 ≈ 0.29 s
  (the robust exception) — five of six ✔, but 176 sits marginally above the stated 0.11 upper
  bound (0.115). Rounding-level only; the set membership (5/6, 166 exceptional) is correct.
- **O3 — "each confirmed against the owner's ear" (PRD §1)** is generous for 68, which the
  sheet keeps unresolved; the PRD's own "one unresolved track" phrasing and SM-1's "68
  resolved" keep it honest.

### B.4 Supersession check — retracted/superseded content correctly NOT carried

- Round-1 verdicts and the 2/0/4 tally: absent from both artifacts; routing is stated from the
  re-run only ("0 OLD-true across every round" is also true of the retracted round, so the
  phrase is safe).
- "Re-promotion should FIX 176" (round 1): correctly replaced by the durable round-2 fact
  (re-promotion alone will NOT fix) — the inversion is carried, not the retracted claim.
- Round-1 per-track classifications (126 wrong-bar; 68 "ambiguous" in its pre-two-timestamp
  form): replaced by the re-run classes / the unresolved class.
- Round-3's ½-beat fit-phase reading: withdrawn as count-derived; neither artifact repeats it
  (the addendum's 68 row reflects only the durable open question).
- Round-1 listen-note speculation (~8 s intro territory): dropped — correctly, superseded by
  the re-run truth positions (~43–45 s).

---

## C. Conclusion

No material gaps. The PRD + addendum faithfully digest the listen sheet's durable content
(re-run verdicts/routing tally, class table with members and signatures, 68 two-timestamp
follow-up, degeneracy caveat, staged A/B round as a parked diagnostic superseded by the
editor) and consistently exclude the retracted/superseded material. Address G1–G3 if the
addendum's §A digest is ever revised; G4–G5 and O1–O3 are record-only.
