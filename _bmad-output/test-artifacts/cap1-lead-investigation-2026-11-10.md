# CAP-1 lead investigation — 2026-11-10 (post listening pass)

Follow-up to the 2026-11-10 live listening pass
(`listening-pass-results-v1.0.0.md`, run log
`listening-pass-v1.0.0-2026-11-10.md`). Worked the four CAP-1 leads filed in
`deferred-work.md` (2026-11-10 section). Scheduler/grid-freshness re-checks were
NOT redone (ruled clean 2026-11-10). All DB access read-only
(`sqlite3.connect("file:...?mode=ro")`); no live-DB writes, no tags opened;

## Pipeline verification (establishes where the defect cannot live)

Read-control-flow chain traced and verified end-tends-end:

1. **Run-up R = the incoming deck's own anchor, by code.**
   `MixerController.kt:2949-2951`: `preRollFrames = analysis?.beatGrid?.let {
   BarPhaseMath.nextBarBoundaries(it, tempo, fromFrameInclusive = 0L) }`. With
   `startFrame >= 0`, `BarPhaseMath.nextBarBoundaries` (`BarPhaseMath.kt:92-108`)
   returns the anchor itself for `fromFrameInclusive = 0L` — so
   **R ≡ incoming anchor (tempo-scaled)**. This confirms the 2026-11-10 audit's
   finding (planned R matches the current re-derived anchor within ≤300 frames:
   977 −69, 100 −115, 149 −299, 65 +711 — all rounding/snap residue).
2. **Planner is grid-exact.** `StructureAwareTransitionPlanner.kt:54-234`:
   S = A − R, A always on a phrase boundary (`sourceGridBoundaryToAudible`, only
   `startFrame + k·interval` accepted) or on the outgoing bar lattice
   (`anchor + k·bar`) — off-lattice scheduling is impossible by construction.
3. **Marker projection is plan-faithful.** `MixerController.kt:466-531`
   (`publishBlendTimingMarkers`): outgoing S/E = plan boundaries converted once
   with the committed tempos; incoming start is always frame 0, A = preRoll, E =
   total duration. `DeckColumn.kt:1377-1430` prefers the committed pair (`blend
   markers?.trackId == nowPlaying`) over the Story 5-4 preview, and labels the
   preview as an estimate. **Conclusion: the displayed-vs-audible-start
   mismatch reported on A1/A5/A6 is NOT a UI/projection bug** — the honest
   marker shows the plan built from an anchor the ear disputes (see below).

## Lead 1 — Phrase-map re-basing per track: CONFIRMED CLEAN

- `PhraseDerivation.kt:8-63` derives every boundary as
  `grid.startFrame + block·4·bar` — the phrase map is re-based on the
  **committed** grid anchor per track, not interval-only math from file start.
- DB cross-check (read-only): every MEASURED row carries
  `phrase_map_doc.gridStartFrame == beat_grid_doc.startFrame` and
  `boundaries[0].startFrame == startFrame`:
  17 → 531,840 (✓ exact — the A1 alignment 10,852,800 is its own 8-bar UP
  boundary), 977 → 639,360, 100 → 598,080, 65 → 962,400. BPM_FALLBACK rows
  (114, 149, 178) carry empty maps by design (confidence 0.0 → invalid for the
  planner), so the bar-lane fallback ran for them.
- `PhraseMapDoc.validSpans()` (`PhraseMapDoc.kt:52-61`) enforces
  `startFrame ≡ anchor (mod bar)` and contiguity, and
  `isCompatibleWith(grid)` rejects a doc whose stored pair disagrees with the
  live committed grid — a stale map cannot survive a grid change.
- Remaining open (already filed, unchanged): the 2026-10-19 merge-preserve
  TOCTOU in `AnalysisRepository.saveAnalysis`. Not this defect.

## Lead 2 — 65 old-vs-new anchor A/B (1,077,600 vs 962,400) — MAPPED, listen plan

- Old 1,077,600 = **22.45 s**; new 962,400 = **20.05 s**; delta −1.74 bars on
  the OLD row's own grid (audit note: deltas are measured on the old grid's own
  stored interval, so non-integer deltas are cross-era artifacts, not
  same-lattice moves). A 2-beats-early residual from the new anchor ≈
  **995,480 ≈ 20.74 s**.
- **Full-window groove-scan evidence (2026-11-10 groovetrace run):** the rule
  anchored k = 1 (barLine 961,840.8 → snap 962,400; masses 154.35 → 180.24,
  RISING +25.9 %). k = 2 (barLine 1,028,001.6 ≈ **21.42 s**) carries the
  window's biggest change (+64.4 %) but **no snappable fitted beat**
  (`snap=null`); k = 3–6 are sub-margin or unsnappable; k = 7 (+30.9) also
  unsnappable. So **no in-window bar-selection rule can produce a +2-beat
  audible offset for 65** — the mass evidence leaves the
  **half-bar/meter-phase class** (the fitted lattice's "1" not being the
  musical 1) as the live hypothesis; the owner's ear A/B is the verdict
  instrument.
- Deterministic A/B the owner can run (no code change): listen to Rocket Sex at
  **0:20.05** (k=1, the rule's pick), **0:20.74** (+2 beats, the meter-phase
  case), **0:21.42** (k=2's bar line — a valid future-candidate position though
  currently unsnappable), and **0:22.45** (old anchor) — pick the one that
  reads as the true bar-1 downbeat of the established groove. Verdicts map to:
  0:20.05 = rule correct (then A6's residual is meter-phase elsewhere),
  0:20.74 = the fitted lattice is a half-bar off the musical downbeats
  (meter-phase fix required in sharedCore), 0:21.42/0:22.45 = rule undershoot
  in some form.

## Lead 3 — 178 / MVP-mode bar-phase (the 12-beat A5 anomaly) — DECOMPOSED

- **Why A5 ran MVP mode:** outgoing 178's committed grid is BPM_FALLBACK conf
  0.0 with an empty phrase map, and outro doc confidence 0.0 → planner sees
  phrase = null, exit = null, runUp > 0 (incoming 100's anchor ≈ 598,080) →
  `StructureAwareTransitionPlanner.kt:144` selects mode "mvp" and Class 2 aligns
  A to **178's BPM-lattice bar** built from its anchor 151,680 = a **pre-CAP-1
  anchor phase kept under the fallback label**.
- **The stranding finding (2026-11-10):** rows 114, 149 and 178 are committed
  BPM_FALLBACK conf 0.0 with their PRE-CAP-1 anchors (2,119,680, 2,642,880,
  151,680), while fresh same-code captures derive MEASURED fits for them
  (114 → 2,189,280 @ 0.92, 149 → 2,742,240 @ 0.76, 178 → 151,680 @ 0.77). The
  fallback relabel is Story 7.2's documented marker repair and
  `isPromotionEligible` admits BPM_FALLBACK rows unconditionally
  (`TrackAnalysisResolver.kt:608`) — so re-promotion is **owner-run** (Scan
  Library / queue churn), not a code defect; the code-level follow-up is a
  warm-up completion invariant.
- **Full-window groove-scan (groovetrace run) — 178's fresh MEASURED fit anchors
  at the SAME 151,680 phase as its fallback commit (k = 1 qualify).** Re-
  promoting 178 will therefore NOT move A5's outgoing phase: it upgrades
  provenance and gives the planner a phrase/outro lane (mvp-mode disappears),
  but the anchor itself stays. A5's 12-beat defect is therefore pinned on the
  INCOMING side — see the next bullet.
- **100's anchor matches the owner's hearing (deterministic trace):** the rule
  anchored k = 1 (598,080, falling −26.0 %); the trace shows a **+54.6 % rise at
  k = 4** (152.99 → 207.58, snap 796,800 ≈ 16.6 s) — exactly **3 bars after** the
  rule's pick — with even stronger k = 5/k = 6 moves (85/90 %). The owner's
  "~12 beats (3 bars) late" is numerically the distance from k = 1 to k = 4: the
  earliest-qualifier rule anchored on an intro-level departure, and the felt
  groove entrance appears to be the k = 4 rise. **Strongest fix case of the six**
  — a "prefer a materially-larger later qualifier over the earliest one"
  amendment needs owner confirmation on the listen candidates below.
- Owner listen candidates for 100 (anchored in the groove-scan bar lines):
  **0:12.46** (k=1, current anchor), **0:13.84** (k=2, +26.9 rising),
  **0:15.22** (k=3, falling −27.7), **0:16.60** (k=4, the +54.6 rise), and the
  larger k=5/k=6 moves at **0:17.98**/0:19.35 (each louder but later).
- 977 (the ~4-beats-late A1 row): the rule anchored k = 1 (639,360, falling
  102.79 → 84.57 — a genuine plateau departure OFF the intro level). The
  owner's +4-beat truth candidate k = 2 (704,960 ≈ 14.70 s) carries a
  below-margin plateau (5.26) — under ANY current-gate rule k = 2 cannot anchor,
  so a fix there requires a margin/gate change, not a window or tie-break
  tweak. Ear verdict: **0:13.32** (k=1) vs **0:14.70** (k=2) vs the old anchor
  572,640 = 0:11.93.

## Lead 4 — Marker-vs-audible-start mismatch — RECLASSIFIED

- With markers plan-faithful (see Pipeline verification), the A1/A5 mismatch and
  A6's early-vs-line report reduce to the anchor-truth class on the incoming
  side (977, 100, 65) — the same three MEASURED landing the pass flagged — plus
  178's stale outgoing phase for A5. The 7-5 projection and the W4 preview
  divergence did not recur as the operative defect in the committed-marker case;
  no UI-only change is scoped. The owner's Pass D "committed S/A/E markers"
  item remains an owner-ear item; the six screenshots show the bands but do
  not prove committedness (noted in the results file Evidence section).

## The per-track failing set is exactly the MEASURED set

Pass A fail/inconclusive rows vs incoming-track grid class (DB, read-only):

| # | incoming | committed grid class | owner's ear |
|---|---|---|---|
| A1 | 977 | MEASURED (conf 0.67) | ❌ ~4 beats late |
| A2 | 149 | BPM_FALLBACK | no complaint |
| A3 | 114 | BPM_FALLBACK | ❓ ~8 beats suspect |
| A4 | 178 | BPM_FALLBACK | no complaint |
| A5 | 100 | MEASURED (conf 0.80) | ❌ ~12 beats late (outgoing 178 pre-CAP-1 phase, MVP lane) |
| A6 | 65 | MEASURED (conf 0.68) | ❌ ~2 beats EARLY |

Every failing ear sits on a CAP-1 groove-rule anchor (or, for A5, a stale
fallback outgoing against a groove-ruled incoming); every clean ear sits on a
BPM-lane anchor. The 2026-11-08 class diagnosis ("label one bar before true
groove") resolved only the uniform ±1-bar leg; the residual is per-track rule
landing + metadata freshness. The anchor-truth fix lane should therefore
prioritise: instrumented per-bar groove-scan evidence (the probe extension),
owner listen verdicts on 65/100, and the stranding re-promotion — in that
order.

## Owner verdicts (evening, post-instrument) — the routing changed

Dedicated file listens at the traced candidates: **65 → 0:22.45** (old anchor 1,077,600 = the
k=2 bar line minus ~1 beat on today's fit — NOT a current-lattice bar line), **100 → ≈0:11.0**
(the steadyStart **bar 0** the scan never re-picks — the k=4 hypothesis is dead), **977 →
0:11.93** (the steadyStart bar 0 = old anchor 572,640; the rule's k=1 639,360 rejected).
3-for-3 against the groove rule: every rule pick lands AFTER the ear's bar-1, and two of the
three truths are bar 0 — the position the CAP-1 KDoc declares can never be the establishment
("Bar 0 is today's selection by definition... the scan asks where the groove moves from it").
The 2026-11-08 "+1 bar wanted" premise is overturned; prime suspect for its origin: CAP-2's
gain-stuck readback polluting the 11-08 A-pass impressions (the incoming stayed silent through
the run-up, so its "late" kick impression was an audibility artifact, mis-scoped to the anchor).
The library-wide 154-mover re-derivation is suspect pending spot-checks (owner listens 5–6 of
the biggest movers from `cap1-downbeat-audit-all-2026-11-09.txt`). Fix candidates after
spot-checks: bar-0-inclusive mass-gated establishment (100/977 class), a meter/fit-phase or
per-track calibration lane (65 class — not expressible as a same-lattice rule change), or a
verdict-backed unwind of the CAP-1 moves. Nothing implemented.

## Evidence pointers

- DB read queries (read-only): `analysis`/`tracks`/`mix_plans` rows for
  17, 65, 100, 114, 149, 178, 977; committed docs all fingerprint
  `established-groove-v1` (grid) / `four-bar-relative-novelty-v2` (phrase) /
  `outro/local-rhythm-v2`.
- `_bmad-output/test-artifacts/cap1-downbeat-audit-all-2026-11-09.txt` — the pre-sweep old-side
  coordinates. **Correction (2026-11-10):** the export dir
  (`platformAudio/build/diagnostic-real/audit/`) is now POST-sweep state — a later
  `prepare_real.py` re-ran on 2026-11-09 04:39 with the live rows already relabelled, so the old
  anchors exist only in the audit artifact above. The focused 2026-11-10 probe rerun
  (`cap1-downbeat-audit-focused-65-100-114-149-178-977-2026-11-10.txt`) demonstrated this:
  65/100 exported CURRENT committed docs → "not promotion-eligible" (post-CAP-1 fingerprints —
  the sweep did visit them); 114/149/178 exported the BPM_FALLBACK relabels.
- **Stranding mechanism refined 2026-11-10:** the fallback relabel is Story 7.2's documented
  marker repair ("retained legacy MVP grid — legacy anchors preserved",
  `BeatGridDoc.kt:61-63`), and `isPromotionEligible` admits BPM_FALLBACK rows unconditionally
  (`TrackAnalysisResolver.kt:608`) — so the three rows are designed to be re-promoted on the
  next warm-up encounter; they simply had not re-captured by the listening pass. The 2026-11-09
  "264-row sweep / 0 stuck" claim was the audit PROBE's sweep over exports (in-memory only,
  never writes the live DB) — the live warm-up queue's per-row completion has no durable record.
  Remediation is therefore owner-run (Scan Library or a session long enough to churn the queue)
  rather than a code defect; the code-level follow-up is a warm-up completion invariant.
- **Anchor-truth instrument (2026-11-10, owner-approved):** `BeatGridDerivation.derive` gained
  the opt-in `onScanTrace` ([GrooveScanTrace]) — per-candidate-bar masses/gates recorded inline,
  no recomputation, unset ⇒ byte-identical; resolver gained the diagnostics-only
  `captureStructureSignals`; the probe prints the trace for focused rows behind
  `OCBP_DOWNBEAT_GROOVE_TRACE=1`. All fixtures green (the rule's anchors verified
  byte-identical). Trace run:
  `cap1-downbeat-audit-focused-65-100-114-149-178-977-groovetrace-2026-11-10.txt`.
