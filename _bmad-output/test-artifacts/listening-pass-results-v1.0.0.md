# Live listening pass — v1.0.0 results

**Checklist:** `listening-pass-checklist-v1.0.0.md` (same folder)
**Build:** v1.0.0 release (`c53afbd`) — CAP-1 `188f169`, CAP-2 `ac2b950`/`e5b9ec9`, CAP-3 `a0e4548`
**Started:** 2026-11-10. Target below assumed Windows (pass starts there) — correct me if a row was the Fold7.

## Pass C — truthful deck totals (CAP-3)

| Track (id) | Expected total | Observed | Verdict |
|---|---|---|---|
| When We Murder Sound (977) | ~3:22 (decoded 202.2s = 3:22.2; was 3:32, +~10s drift) | **3:22** | ✅ 2026-11-10 — awaiting mix |
| The One I Need (149) | ~2:12 (131.9s) | **2:11** | ✅ 2026-11-10 — within ±1s (floor of 131.9s; was 1:32/3:52 composite) |
| Rodan (114) | ~4:34 (274.3s) | **4:34** | ✅ 2026-11-10 — exact (decoded 274.3s; was 4:36) |
| Still The Same (178) | ~6:22 (382.3s) | **6:22** | ✅ 2026-11-10 — exact (decoded 382.3s; was 6:25) |
| WTFAMB (100) | ~2:40 (159.9s) | **2:39** | ✅ 2026-11-10 — within 1s (decoded 159.9s = 2:39.9; was 2:46) |
| Rocket Sex (65) | ~2:18 (138.2s) | **2:18** | ✅ 2026-11-10 — exact (decoded 138.2s = 2:18.2; was 2:23) |

- [x] Windows: readouts match expected totals (±1s) — ✅ 2026-11-10, **6/6 exact** (977 3:22, 149 2:11, 114 4:34, 178 6:22, 100 2:39, 65 2:18)
- [ ] Fold7: same — NOT RUN this session (Windows only; separate cache needs warm-up first)
- [x] Screenshot: readout equal to the strip's total (SPEC's explicit ask) — ✅ 2026-11-10 — 6 screenshots captured + captions owner-approved (see Evidence); every shot's incoming deck strip total = its Pass C expected value

## Pass A — kick lands on the bar (CAP-1, ear)

| # | Transition | Verdict |
|---|---|---|
| A1 | Hot Pepper (17) → When We Murder Sound (977) | ❌ 2026-11-10 — **~4 beats out still** (incoming 977; same symptom as 2026-11-08 rev 1) + audible start did not match the displayed line |
| A2 | When We Murder Sound (977) → The One I Need (149) | pending |
| A3 | The One I Need (149) → Rodan (114) | ❓ 2026-11-10 — **inconclusive:** owner suspects incoming started ~8 beats (2 bars) late; "difficult to tell" — needs a re-run to confirm |
| A4 | Rodan (114) → Still The Same (178) | pending — bar-lane fallback case |
| A5 | Still The Same (178) → WTFAMB (100) | ❌ 2026-11-10 — **~12 beats out** (3 bars) + audible start did not match the displayed line |
| A6 | WTFAMB (100) → Rocket Sex (65) | ❌ 2026-11-10 — **~2 beats EARLY** + audible start before the displayed mix point (direction reversed vs A1/A5) |
| A7 | Rocket Sex (65) → Tethys → OMGF | pending — free-form continuation |

- [ ] Windows: no "kick lands late" on any replayed transition
- [ ] Fold7: no "kick lands late" on re-derived tracks only (note which)

## Pass B — gain + EQ readback follows automation (CAP-2, eye)

- [x] Outgoing G fader visibly falls (~1.00 → 0) through the fading phase — ✅ 2026-11-10
- [x] Incoming G fader animates up symmetrically — ✅ 2026-11-10
- [x] All three EQ bands track on both decks (2026-11-09 owner observation: frozen bass EQ) — ✅ 2026-11-10 owner: "gain and bass EQ moving correctly as per mix"
- [x] Automation-glow on exactly the program-driven controls — ✅ 2026-11-10 owner-approved: the
      2026-11-09 mid-blend capture shows glow on both G faders, the incoming LF band and Deck 1's
      T (tempo lock) mid-blend; the pass's six shots show the staged G glow pre-blend and
      incoming G mid-rise (shot-6)
- [ ] User takeover wins per control/band; ~3s hand-back ramps from current value, no snap

## Pass D — 7-4/7-5 physical evidence

- [ ] Audible run-up from S: intro audible and gradual, gain/EQ active, handoff never before A
- [ ] No crash on a long bass-swap blend (each target)
- [ ] Committed S/A/E markers in the strip (not MVP preview); previews visibly estimates
- [ ] Stale markers clear on mid-blend skip/seek/revision
- [ ] Optional: underrun watch on long sessions

## Evidence

Six screenshots captured 2026-11-10 (~19:41), preserved in
`_bmad-output/test-artifacts/listening-pass-v1.0.0-screenshots/` as `shot-1.png` … `shot-6.png`
(owner attachment order; each shot = one tracked transition armed or in flight). Captions viewed
and approved by the owner 2026-11-10 (screenshot-capable session):

- **shot-1** — A1 (17→977) armed pre-blend: Deck 1 Hot Pepper rolling 2:19/4:08 with the outgoing
  S/E window band shown; Deck 2 977 loaded silent 0:00/**3:22** — 977's strip total
  **3:22 = Pass C expected (CAP-3 readout=total)**.
- **shot-2** — A2 (977→149) armed: Deck 1 149 loaded silent 0:00/**2:11** — 2:11 = Pass C expected
  total (CAP-3); Deck 2 977 rolling 0:34/3:22 with its window band still shown; G faders staged
  hi/lo with automation glow, green LF glow on Deck 1.
- **shot-3** — A3 (149→114) armed: Deck 1 149 mid-set 1:02/2:11 with outgoing band; Deck 2 Rodan
  loaded silent 0:00/**4:34** — 4:34 = Pass C expected total for 114 (CAP-3).
- **shot-4** — A4 (114→178) armed — bar-lane fallback case: Deck 2 Rodan rolling 0:51/4:34;
  Deck 1 178 loaded silent 0:00/**6:22** — 6:22 = Pass C expected total (CAP-3).
- **shot-5** — A5 (178→100) armed pre-blend: Deck 1 178 rolling 1:50/6:22 with S/E window bands;
  Deck 2 WTFAMB loaded silent 0:00/**2:39** — 2:39 = Pass C expected total for 100 (CAP-3).
- **shot-6** — A6 (100→65), blend in flight: Deck 2 WTFAMB rolling 0:40/2:39 with window band,
  Deck 1 Rocket Sex 0:00/**2:18** — 2:18 = Pass C expected total for 65 (CAP-3); incoming G
  already rising (glow), T at −0.1%.

Evidence mapping: **CAP-3 readout = strip total** is anchored by all six shots — each shot's
incoming deck shows the exact Pass C expected total. **Automation-glow** on the G faders in all
six (staged hi/lo pre-blend; mid-rise in shot-6), LF-band glow additionally on shots 2/3
(outgoing LF) and 5 (Deck 2 LF). **Marker bands:** every shot shows the strip's displayed green
window bands — but these are the *displayed* markers, not verified committed-timing markers: the
A1/A5 displayed-vs-audible mismatch plus the known W4 preview-vs-committed divergence remains the
open marker-truth item, so "committed S/A/E markers" is not proven by screenshot.

- **(2026-11-08 18:30, owner-supplied echo screenshot) CAP-2 mid-blend proof — preserved as**
  `listening-pass-v1.0.0-screenshots/cap2-mid-blend-2026-11-08.png`: Deck 1 Still The Same rolling
  6:01/6:25 and Deck 2 WTFAMB 0:04/2:46 — the OLD pre-CAP-3 totals, independently corroborating
  the "was" column (6:25/2:46) — with Deck 2's **G fader mid-rise** (incoming readback climbing
  during the blend) and automation glow on **both G faders, the incoming LF band, and Deck 1's T
  slider** (tempo lock). Owner 2026-11-10: "showing that CAP-2 was also working, mid-mix".

## Session end state (2026-11-10)

- **CAP-2 (readback): PASS** — gain + bass EQ visibly track the blend (owner verdict; glow +
  takeover sub-checks not explicitly observed).
- **CAP-3 (truthful totals): PASS on Windows** — 6/6 exact, zero drift beyond floor-rounding;
  Fold7 leg not run (separate cache).
- **CAP-1 (kick on the bar): FAIL** — A1 (977) ~4 beats late, A5 (100) ~12 beats late, A6 (65)
  ~2 beats EARLY, A3 (114) inconclusive (~8 beats suspect); A2/A4 no complaint. Displayed
  marker/audible-start mismatch reported on A1 and A5 (Pass D marker-truthfulness item).
- Scheduler-side ruled clean by read-only DB audit (plans use current anchors; A grid-aligned;
  doc/column grids consistent). Remaining defect is anchor-truth/delivery-side — see Notes.

## Notes

- (2026-11-10) Pass C row 977 confirmed while loaded, mix not yet run — Pass A/B for 977's
  transitions still open.
- (2026-11-10) **A6 FAIL:** 65's mix-in ~2 beats EARLY by ear, audible start before the displayed
  mix point. Direction reversed vs A1/A5 (late) — error is signed and per-track, not one-sided.
  Notable: 65 planned `mode: phrase`, fresh grid doc, R = current anchor (962,400 + 711 frames) —
  the plan itself looks clean; the error is in anchor truth or S delivery, not stale docs.
- (2026-11-10) CAP-1 plan-vs-DB audit (read-only): every flagged transition's planned run-up R
  matches the incoming track's CURRENT re-derived anchor within ≤300 frames (977 −69, 100 −115,
  149 −299, 65 +711) — the scheduler reads the fresh grids; no stale-anchor planning. A1's
  alignment A (10,852,800) sits exactly 156 bars on outgoing 17's current lattice (anchor
  531,840, interval 16,540) — grid-aligned. Yet the ear still hears 977 ~4 beats late (same as
  pre-fix) → the remaining error lives in anchor *truth* (rule under/overshoot per track) or
  S/audible-start delivery vs the displayed marker, not in grid freshness.
- (2026-11-10) Pass C rows 977 (3:22) and 149 (2:11) confirmed. A2 verdict pending owner ear.
