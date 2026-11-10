# CAP-1 unwind spot-check — listen sheet (2026-11-10)

Companion to `cap1-lead-investigation-2026-11-10.md` (Owner verdicts section) and
`cap1-downbeat-audit-all-2026-11-09.txt`. Routing context: the owner's dedicated listens found
the CAP-1 groove rule 3-for-3 LATE on 977/100/65, overturning the 2026-11-08 "+1 bar wanted"
premise; the library-wide 154-mover re-derivation is suspect pending these spot-checks.

**Selection:** the six biggest movers by |Δ bars| among MEASURED rows with resolvable files
(tracks-table lookup, read-only). All ten top movers resolved; substitutes if needed:
989 Wrong Phase, Right Time (+8.00), 66 Pushy Party (+7.75), 50 Substance (−7.75),
157 That's Basically It (−7.50).

**Conversion:** anchors are 48 kHz-anchor frames; seconds = frames ÷ 48,000 (exact for all
rows below). Timestamps assume the app/file timeline starts at 0 — the same convention as the
65/100/977 listens, which matched the owner's player.

## The listen

For each track: open the file, jump to the OLD timestamp, then the NEW timestamp, and pick
which reads as the **true bar-1 downbeat of the established groove** (same judgment as the
dedicated 65/100/977 listens). Two third options from those verdicts are also valid answers:
"neither — true bar-1 is at ≈\<position\>" (the steadyStart **bar-0** class), or
"neither — the fitted lattice is a half-bar/meter off" (the **65 meter-phase** class).

| # | id | file (`C:\Users\steve\Music\…`) | OLD anchor (pre-CAP-1) | NEW anchor (groove rule) | rule direction | Δ bars | conf |
|---|----|--------------------------------|------------------------|--------------------------|----------------|--------|------|
| 1 | 176 | `YT-Liked\Rufige Kru, Goldie & Submotive - People & Places (Submotive VIP).mp3` | **0:48.92** (2,348,160) | **0:22.43** (1,076,640) | backward (−26.49 s) | −19.00 | 0.65 |
| 2 | 126 | `YT-Liked\MANIA - On The Gas.mp3` | **0:24.72** (1,186,560) | **0:07.93** (380,640) | backward (−16.79 s) | −12.25 | 0.83 |
| 3 | 13 | `YT-Liked\A.M.C & Phantom - Lose Your Shit.mp3` | **0:21.98** (1,055,040) | **0:08.27** (396,960) | backward (−13.71 s) | −10.00 | 0.67 |
| 4 | 231 | `YT-Liked\Voltage - Barbera (VIP).mp3` | **0:39.47** (1,894,560) | **0:26.11** (1,253,280) | backward (−13.36 s) | −9.75 | 0.87 |
| 5 | 68 | `YT-Liked\Flowidus & Frisco - Outlaw.mp3` | **0:22.12** (1,061,760) | **0:33.15** (1,591,200) | forward (+11.03 s) | +8.00 | 0.89 |
| 6 | 166 | `YT-Liked\Rendah - Dub Monster (VIP).mp3` | **0:10.61** (509,280) | **0:21.51** (1,032,480) | forward (+10.90 s) | +8.00 | 0.81 |

Listen notes: the NEW anchors of 126/13 sit very early (~8 s) — plausibly intro territory; and
166's OLD anchor sits early (~10.6 s) with the rule moving ~11 s later. No candidate pre-briefing
was done — the sheet is deliberately neutral.

## What each verdict feeds (routing, per the settled plan)

- **Backward movers (176/126/13/231):** OLD true → the rule's backward move was wrong on a
  track where it moved EARLIER — strengthens the unwind case (rule error independent of
  direction). NEW true → the rule earned its move there. NEITHER-earlier → both anchors late
  (right direction, undershot — bar-0-inclusive establishment candidate).
- **Forward movers (68/166):** OLD true → the rule's forward move wrong = the 3-for-3
  late-landing pattern confirmed outside the involved tracks (unwind evidence). NEW true → the
  rule earned its move. NEITHER-earlier → both late again.
- **Aggregation:** majority favor OLD/pre-rule anchors → scope the CAP-1 unwind story
  (derivation fingerprint v2 whose establishment includes the steady-start bar 0 as a
  mass-gated candidate; the 65 meter/fit-phase class is NOT expressible as a same-lattice rule
  change — separate deferred lane; owner approval before implementing). Mixed → no unwind; keep
  the rule; file the per-track classes. Under no variant are the planner/UI lanes touched.

*Read-only session: no DB writes, no tags opened, no code changed for this sheet.*

## Owner verdicts (returned 2026-11-10, same day) — **SUPERSEDED, re-run pending**

> **2026-11-10 protocol correction (owner-reported, same evening):** the owner self-identified
> that the reported positions were not pinned to the groove's first downbeat ("I was checking
> for the wrong thing"). **All six verdicts below are RETRACTED pending a protocol re-run** —
> per track, the owner will report the timestamp where the **steady groove's first downbeat**
> lands (the bar's beat-1, wherever it occurs; explicitly NOT an ordinal beat counted from
> 0:00). **Protocol refinement (same evening):** if the steady groove is already going at/near
> 0:00, report that first bar-1 — do NOT wait for a phrase boundary; the only file-start check
> is whether the first audible beat is a bar's "1" or a pickup before the first complete bar.
> Wait only for a groove-vs-intro transition (steady drums locking in), never for a phrase
> boundary; the 16-bar phrase-start observation stays optional metadata, never a reason to
> move the reported timestamp. **Cue clarification (owner Q&A, same evening):** the reported
> moment is the **beat-1 onset of the groove's first complete bar** — in this library,
> practically the timestamp of the **kick that starts that bar** (sub/bass joining it is
> corroboration, not the reference: bass entries can lag or re-trigger mid-bar). Verify the
> picked kick is a bar-start kick, not an off-beat one: from the reported "1", snares land
> ≈+0.34 s and ≈+1.03 s (beats 2/4 at ~174 BPM) and the next "1" ≈+1.38 s; the bar it starts
> must be the first complete bar of the steady pattern (intro bars don't count). The classification table is retained: the lattice math is convention-robust (a ±1-bar
> shift preserves bar-phase; on-lattice stays on-lattice) and will be re-applied to the
> corrected positions. **Routing is DEFERRED** — the mixed/no-unwind call must not be taken
> from retracted verdicts. (The earlier 65/100/977 dedicated-listen verdicts were picks among
> exact grid-line candidates and do not rest on an ordinal count; they stand unless the
> owner's ear changes.) **Routing was DEFERRED — resolved by the re-run section below.**

Owner's row-2 answer was typed "122" — interpreted as **126 On The Gas** (sheet row 2; id 122
is a LOW_CONFIDENCE row that was not on the sheet). Classifications below are read-only DB
lookups of each track's live committed `beat_grid_doc` (48 kHz frames; all conversions exact).

| # | id | verdict | truth position | classification (vs the live committed lattice) |
|---|----|---------|----------------|-----------------------------------------------|
| 1 | 176 | **NEW true** | 0:22.43 | fresh-fit bar line −19 bars vs the retained-legacy anchor (phase 0.01 beat). Live row = **BPM_FALLBACK retained OLD** (2,348,160/16,733) — stranded on the owner-rejected bar; re-promotion should FIX 176. |
| 2 | 126 | neither | ≈0:22.00 | live-lattice **bar −2 exactly** (21.98 s; phase 0.06 beat) — on-lattice **wrong-bar** class. Cross-lattice caveat: the audit's fresh NEW (0:07.93) sits at old-lattice bar −13 phase ≈3.0, but its own fresh interval is not on record. |
| 3 | 13 | neither | ≈0:23.00 | committed-lattice **bar-11 line − 1 beat** (phase 2.96 beats) — the **65 meter/fit-phase class, first recurrence**. OLD is on-lattice bar +10; truth = OLD + 3 beats. |
| 4 | 231 | neither | ≈0:39.80 | live-lattice **bar +10 exactly** (39.82 s; phase 3.96≈4.0 beats) — on-lattice **wrong-bar** class. OLD = that same bar line − 1 beat (the 65-phase signature on the old coordinate). |
| 5 | 68 | neither | ≈0:44.00 | **not a committed bar line** within stated ±0.1 s precision (phase ≈3.48 beats ≈ mid-bar); nearest bar line = anchor+8 bars = 0:44.18 (0.18 s off the report). **Ambiguous** — needs a finer listen; possible interval/tempo-fit error. OLD is on-lattice bar −8. |
| 6 | 166 | **NEW true** | 0:21.51 | rule's +8-bar move confirmed (OLD = bar −8, phase 0.004 beat). |

~~**Tally: 2 NEW-true / 0 OLD-true / 4 neither → routing (b) MIXED**~~ — **retracted with the
verdicts** (owner self-reported the protocol error); routing deferred to the re-run. Nothing
was filed to `deferred-work.md` from this round; no planner/UI lane touched; no fix story
scoped. What the retracted round still established: the lattice-classification method works
(126/231 landed on exact bar lines, 13 at bar-line−1-beat, 68 off-phase) and the per-track
committed intervals for the re-run's math (13: 16,460; 68: 16,541; 126: 16,445 live/retained;
166: 16,352; 176: 16,733 retained; 231: 16,446).

## Re-run verdicts (corrected protocol, 2026-11-10)

Owner free-listened all six files under the corrected protocol (groove's first complete bar's
beat-1, kick-verified) and reported: 176 → ≈1:07.00, 126 → ≈0:43.60, 13 → ≈0:45.00,
231 → ≈0:44.00, 68 → ≈0:44.00, 166 → ≈0:21.50. Classified against each track's committed
`beat_grid_doc` (read-only params from the round-1 probe; conversions exact at 48 kHz):

| id | report | committed-lattice reading | report off by | class |
|----|--------|---------------------------|---------------|-------|
| 166 | 0:21.50 | **= committed anchor** (the rule's NEW, k=0) | 0.010 s | **rule correct** — protocol and engine semantics agree |
| 231 | 0:44.00 | committed bar **+13** line (43.926 s) | 0.073 s | **which-bar** — anchor 13 bars before the audible groove start |
| 176 | 1:07.00 | retained-lattice bar **+13** line (67.047 s) | 0.047 s | **which-bar** — retained anchor 13 bars before; audit fresh NEW 32 bars before |
| 13 | 0:45.00 | committed bar-27 line **− 1 beat** (44.962 s; phase 3.11) | 0.038 s | **meter/fit-phase** (65-class) |
| 126 | 0:43.60 | committed bar-14 line **− 1 beat** (43.563 s; phase 3.11) | 0.037 s | **meter/fit-phase** (65-class) |
| 68 | 0:44.00 | NOT on-lattice — bar-phase **3.485** beats; nearest committed bar line 44.177 s (+0.177 s) | 0.177 s | **ambiguous — finer pass needed** (fit-interval error ≈−1.6% / off-phase / precision) |

**Tally: 0 OLD-true / 1 committed-true / 5 neither → routing (b) MIXED: no unwind; keep the
rule; file the per-track classes** (filed in `deferred-work.md`, 2026-11-10 section). Route (a)
is unreachable: 0 of 6 favor the pre-rule anchors. Planner/UI lanes untouched; no fix story
scoped. Findings carried to the ledger:

- **Meter/fit-phase class now 3 members (65, 13, 126)** with the identical signature (musical
  "1" = committed bar line − 1 beat); for 13 the phase read ≈3.0 beats in BOTH rounds at
  positions ~20 bars apart → a **stable 1-beat fit-phase displacement** (tempo right, phase
  wrong), not drift.
- **Which-bar class members (231, 176)**: right lattice, wrong bar — both anchored ~13 bars
  before the owner's groove start.
- **Signed per-track scatter confirmed in both directions**: on the corrected protocol the
  engine's anchor sits before the owner's groove start on 5/6 (by ~8–32 bars) and matches on
  1/6; the involved tracks (977/100/65) had it landing late.
- **176 operational**: neither the retained OLD (0:48.92) nor the audit fresh NEW (0:22.43)
  lands the owner's groove start (1:07.05) — re-promotion alone will NOT fix 176 (the fresh
  fit is 32 bars early).
- **68 open**: finer pass requested (report the picked "1" AND the next "1" — two timestamps
  pin local phase + interval); outcome refines 68's class only, routing unaffected.

## 68 two-timestamp follow-up + protocol round 3 (2026-11-10, post-routing)

Owner's finer pass: 0:44.00 → next "1" ≈1:06.00 (gap 22.00 s = 16 bars at 1.375 s/bar ≈
174.5 BPM — the committed fit's tempo confirmed within ~0.27%). Owner then self-corrected:
the reports were **32-bar marks counted from 0:00** (44.00 = 32×1.375, 66.00 = 48×1.375,
exact), not groove-detected downbeats → the ½-beat fit-phase reading is **withdrawn as
count-derived; 68 stays unresolved**. Degeneracy caveat recorded in `deferred-work.md`: 5/6
committed lattices are ≈0-start-aligned, so round-2 bar-line fits for **231/176 are
provisional** (count-mark-indistinguishable); **13/126 keep best-explained meter/fit-phase
status** (no count-mark reading fits within 0.25 s); **166 stays robust**. Routing (b)
unchanged.

### Candidate A/B round (protocol-hardened instrument)

Free-position reports have failed three rounds; candidate picks produced every robust verdict
(65/100/977/166). For each track: listen to the moments below and pick the ONE that is the
groove's first downbeat ("1" of the groove's first bar). "None of these" is a valid answer.

| id | candidates (committed-lattice / owner-report positions, exact conversions) |
|----|-----------------------------------------------------------------------------|
| 68 | 0:22.12 (OLD anchor) · 0:33.15 (committed anchor — the rule's pick) · 0:44.00 (your 32-bar mark) · 0:44.18 (committed bar-8 line) |
| 231 | 0:26.11 (committed anchor) · 0:39.47 (OLD anchor) · 0:43.93 (committed bar +13 ≈ your 0:44.00) |
| 176 | 0:48.92 (retained OLD anchor — currently live) · 0:22.43 (audit fresh NEW) · 1:07.05 (committed-lattice bar +13 ≈ your 1:07.00) |
| 13 | 0:08.27 (committed anchor) · 0:21.98 (OLD anchor) · 0:44.96 (bar-27 − 1 beat ≈ your 0:45.00) · 0:45.31 (bar-27 line) |
| 126 | 0:24.72 (retained OLD anchor — currently live) · 0:07.93 (audit fresh NEW) · 0:43.56 (bar-14 − 1 beat ≈ your 0:43.60) · 0:43.91 (bar-14 line) |
| 166 | control: 0:21.51 (committed anchor — expect this picked) |

The 13/126 ±1-beat pairs directly test the meter/fit-phase class; the 68/231/176 anchor-vs-
mark picks resolve which-bar vs count-artifact. Optional machine-side complement: a
groove-scan trace run on 68 (existing `OCBP_DOWNBEAT_GROOVE_TRACE` probe, ~4 min, provisioned
JDK 17) — on owner approval.
