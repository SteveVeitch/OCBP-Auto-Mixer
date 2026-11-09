# Live-session evidence — 2026-11-08 (Windows, revs 1–8)

Load-bearing numbers behind `SPEC.md`. Source: the owner's physical listening pass over the running
`run-windows-client.bat` session — the full `[OCBP-MIX]` arm/release/complete log plus UI screenshots.
All recordings here are verbatim from that log; the MixPlan/sidecar numbers were read read-only from
`C:/Users/steve/.ocbp_auto_mixer/ocbp_auto_mixer.db`.

## What was verified clean (do not re-litigate in these stories)

| Rev | Track (playing → incoming) | R (preRoll) | S → E | Delivery |
|---|---|---|---|---|
| 1 | Hot Pepper (17) → When We Murder Sound (977) | 572,578 (11.9s) | 10,693,822 (222.8s) → 11,752,382 (244.8s), D = exactly 16 bars | released @ observed **10693822** = planned; complete @ **11752382** = planned |
| 2 | When We Murder Sound (977) → The One I Need (149) | 2,642,581 (55.1s) | 6,662,061 (138.8s) → 9,304,642 (193.8s), extended (E = A) | released @ **6662061** = planned; complete @ planned |
| 3 | The One I Need (149) → Rodan (114) | 2,119,973 (44.2s) | 3,697,328 (77.0s) → 5,817,301 (121.2s), extended (E = A) | released @ **3697328** = planned; complete @ planned |
| 4 | Rodan (114) → Still The Same - Special Request Remix (178) | 151,653 (3.2s) | 12,024,640 (250.5s) → 13,083,200 (272.6s) | released @ **12024640** = planned; complete @ planned (Mix-Out Point 13,084,374 — 0.025s margin) |
| 5 | Still The Same (178) → WTFAMB (100) | 531,737 (11.1s) | 17,082,988 (355.9s) → 18,141,356 (377.9s) | released @ **17082988** = planned; complete @ planned |
| 6 | WTFAMB (100) → Rocket Sex (65) | 1,078,397 (22.5s) | 5,538,956 (115.4s) → 6,617,353 (137.9s) | released @ **5538956** = planned; complete @ planned |
| 7 | Rocket Sex (65) → Tethys | 1,177,203 (24.5s) | 5,197,834 (108.3s) → 6,375,037 (132.8s) | released @ **5197834** = planned; complete @ planned |
| 8 | Tethys → OMGF (Waeys Remix) | 2,120,071 (44.2s) | 10,438,716 (217.5s) → ... — armed, then the session was closed (six normal `interruptArmedTransition` shutdown lines; benign decode-ahead EOS resync on id 114 exactly at its decoded end 13,167,777) | |

**Scheduler/delivery/markers to-contract:** every R = the incoming track's stored downbeat anchor
(Δ ≤ 300 frames of tempo rounding); every A = the playing deck's MEASURED-grid phrase boundary
(≤ 70 ms). D = max(W,R) held; ceilings respected; committed markers truthful in all screenshots.
The three fixes therefore do NOT touch scheduling math.

## CAP-1 evidence — the anchor mis-number

User perception: "the incoming track started playing approx 4 beats late into the bar" — on revs 1,
2, and 5 (and consistent on others). Mechanism that fits **all** data:

- R (run-up) = the **labeled** anchor of the incoming track (see R deltas above: e.g. rev 1's
  R = 572,578 vs id 977's `beat_grid_start_frame` 572,640 — the label, not the audible truth).
- A is phrase-aligned **on the labeled grid** — so if the labeled bar 1 sits one bar *before* the true
  first steady downbeat, the audible kick crosses the outgoing boundary at A + 1 bar = **4 beats late**.
- Involved grids: id 977 (`confidence 0.717`, `MEASURED`), id 100 (`0.807`, `MEASURED`,
  `outro=UNEVEN`), id 65 (`0.670`, `MEASURED`, `outro=UNEVEN`). Confidence measures interval
  stability — it cannot catch a wrong downbeat **index**, which is why every involved grid read
  "trusted" while the groove heard otherwise.
- Hot Pepper family sanity: id 86 is a LOW_CONFIDENCE row (`conf 0.0`, BPM-fallback, UNEVEN
  outro, no phrase map) for a *different* file that was never involved in the flagged transitions —
  do not confuse it with id 17 (Hot Pepper Objectiv Remix, `conf 0.975, MEASURED`, the actual
  rev 1 outgoing).

## CAP-2 evidence — frozen outgoing readback (gain AND EQ)

- Arm log shape: `playing gain: 1.00 → 1.00` (phase[0] hold) then `1.00 → 0.00`
  (phase[1]) — the whole curve is committed; per-phase publishes are inert under the program
  (7-4's contract). The 2-26 readback lane was built on those publishes.
- Owner stills 19:19:47–19:34:37 window: deck 1 (outgoing) G stays pinned at ~0.95–1.0 through the
  fading phase (shots at 6:08 and 6:12 elapsed), while deck 2 (incoming) animates up (its arm-time
  publish carried the 0→1 glide the UI could animate). Owner report: "gain controller on the
  outgoing track doesn't move when the gain is reducing during the mix (happens on both decks).
  When next track is loaded it correctly resets to 0" — restart-of-mirror at each load.
- **Owner follow-up observation (2026-11-09): "it's not just gain that is not in sync with the mix
  — bass EQ, and presumably the other EQ controls are also not in sync."** Same seam, and expected
  structurally: 7-4 Task 6 deleted the blend's `glideEqAutomation`/`setEqAutomationNow` polling
  lanes and folded EQ automation into precomputed `EqBandCurve` knots inside the program — nothing
  republishes evaluated band values to the UI during a program, so bass/mid/treble faders freeze
  exactly like the gain fader, and the automation-glow ownership display (UX-DR17) is dead with
  them. The readback story covers all four controls symmetrically.

## CAP-3 evidence — totals vs decoded

| Track (id) | decoded (analysis) | deck UI total | drift |
|---|---|---|---|
| When We Murder Sound (977) | 9,705,738 / 202.2s | 3:32 (212s) | +~10s |
| The One I Need (149) | 6,330,156 / 131.9s | 1:32/3:52 family (composite arm reads) | — |
| Hot Pepper (17) | 12,942,237 / 269.6s | 4:11 (251s) family | — |
| Rodan (114) | 13,167,777 / 274.3s | 4:36 (276s) | ≈ +1.7s |
| Still The Same (178) | 18,348,932 / 382.3s | 6:25 (385s) | +~2.7s |
| WTFAMB (100) | 7,675,878 / 159.9s | 2:46 (166s) | +~6.1s |
| Rocket Sex (65) | 6,635,888 / 138.2s | 2:23 (143s) | +~4.8s |

Drift is signed-positive (readout ≥ decoded) and varies per track; source of the deck's
`totalFrames` unverified (assumption in SPEC). Strip fractions are computed against a different
basis than the readout (rev 1's incoming band measured ~[0, 8.9%] ⇒ decoded-basis while the
readout said 3:32).

## R/A anchor-identity table (for the audit fixtures)

| Rev | R vs incoming anchor (frame Δ) | A vs playing grid phrase boundary |
|---|---|---|
| 1 | 572,578 vs 572,640 (−62) | 11,266,400 vs boundary 11,266,400 (Δ −0.01s) |
| 2 | 2,642,581 vs 2,642,880 (−299) | 9,304,642 vs boundary 9,305,760 (+0.02s) |
| 3 | 2,119,973 vs 2,119,680 (+293) | 5,817,301 vs boundary 5,817,984 (+0.01s) |
| 4 | 151,653 vs 151,680 (−27) | A 12,175,680 vs phrase boundary 12,174,784 (A +0.02s past; bar-phase +0.05 beats — the bar-lane fallback anchored on a measured grid ✓; nearest phrase sits >1 bar away) |
| 5 | 531,737 vs 531,840 (−103) | 17,614,725 vs boundary 17,617,920 (+0.06s) |

Rev 4 note: nearest phrase boundary (12,174,784) is >1 bar away; the bar-lane fallback anchored A
12,166,400 (bar-phase +0.05 beats) — bar-lane alignment worked on a measured grid.
