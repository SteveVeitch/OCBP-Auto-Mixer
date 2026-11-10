# Live listening pass — v1.0.0 verification checklist

**Purpose:** the open human-verification items after the 2026-11-09 sprint closeout — the
`spec-epic7-live-session-followups` SPEC's success signal (CAP-1/2/3 replay) plus the 7-4/7-5
physical listening / committed-marker passes. Run against the **v1.0.0 release build** (commit
`c53afbd`; contains CAP-1 `188f169`, CAP-2 `ac2b950`/`e5b9ec9`, CAP-3 `a0e4548`).

**Sources:** `specs/spec-epic7-live-session-followups/SPEC.md` (success signals),
`live-session-evidence-2026-11-08.md` (the 8 revs + drift tables this pass replays),
CAP-1/2/3 run logs in `routines/logs/`.

**Success = the SPEC's own wording:** replay the previously-involved transitions with no
"kick lands late" report, the fader/EQ visibly follows automation in both directions, and the
readout equals the strip's total — on **both targets**.

---

## Setup

### Windows (start here — cache is ready)
- Unzip `dist\OCBP-Auto-Mixer-1.0.0-windows-x64.zip` and run `OCBPAutoMixer.exe`
  (or `run-windows-client.bat` for the dev build — same code).
- The CAP-1 whole-library re-derivation **already completed** on the Windows DB
  (264-row sweep, 2026-11-09: 154 anchors moved ≥1 bar, 0 stuck). Anchors are ready to judge.

### Fold7 (separate local cache — anchors NOT yet re-derived there)
- Install the release APK over the existing app to keep data:
  `adb -s "RFCY71NTX8Y" install -r dist\OCBP-Auto-Mixer-1.0.0-android.apk`
- The CAP-1 fingerprint bump (`beat-grid/established-groove-v1`) re-derives via the existing
  warm-up queue on the Fold7's own cache — whole-track capture is paced (~2 min/track class),
  so a full library takes hours. Two options:
  - **Spot-check mode:** start a set; warm-up is ordered nearest-to-play first, so tracks
    about to be picked get re-derived first. Judge Pass A only on tracks already promoted.
  - **Forced mode:** playback paused, press **Scan Library** and let it walk the library.
- Judging an un-re-derived track's bar-alignment against Pass A is a **known false fail** —
  its grid still carries the old label.

---

## Pass A — CAP-1: kick lands on the bar (ear check)

Replay the evidence companion's transition chain; listen for the **incoming track's first
strong kick crossing the outgoing phrase boundary ON the beat** — the 2026-11-08 session heard
it "approx 4 beats late into the bar" on revs 1, 2 and 5.

| # | Transition (outgoing → incoming) | What you should hear |
|---|---|---|
| A1 | Hot Pepper (17) → When We Murder Sound (977) | kick crosses the boundary on the bar |
| A2 | When We Murder Sound (977) → The One I Need (149) | same |
| A3 | The One I Need (149) → Rodan (114) | same |
| A4 | Rodan (114) → Still The Same - Special Request Remix (178) | bar-lane fallback case (nearest phrase >1 bar away) — still on the beat |
| A5 | Still The Same (178) → WTFAMB (100) | same; 100 was a flagged mis-anchor |
| A6 | WTFAMB (100) → Rocket Sex (65) | same; 65 was a flagged mis-anchor |
| A7 | Rocket Sex (65) → Tethys / Tethys → OMGF (Waeys Remix) | free-form set continuation |

- [ ] Windows: no "kick lands late" on any replayed transition
- [ ] Fold7: no "kick lands late" on re-derived tracks only (note which)
- [ ] Sanity: don't confuse id 86 (LOW_CONFIDENCE BPM-fallback, different file) with id 17
      (Hot Pepper Objectiv Remix, MEASURED 0.975) — id 86 mixing on MVP timing is expected.

## Pass B — CAP-2: gain + EQ readback follows automation (eye check)

During a blend program (auto-mix transition in flight):

- [ ] **Outgoing** deck's G fader visibly falls (~1.00 → 0) through the fading phase —
      the 2026-11-08 bug pinned it at ~0.95–1.0 while the gain audibly faded.
- [ ] **Incoming** deck's G fader animates up symmetrically (both directions move).
- [ ] **All three EQ bands** (bass/mid/treble) on both decks track the committed curves —
      the 2026-11-09 owner observation was a frozen bass EQ during the mix.
- [ ] **Automation-glow** marks exactly the controls the program drives (gain + driven EQ
      bands), nothing else (UX-DR17).
- [ ] **User takeover wins:** grab an EQ band or the G fader mid-blend — your value applies
      immediately (no snap), and after ~3s automation ramps back from your value toward the
      original endpoint (AD-4) — listen/look for no phase snap on hand-back.

## Pass C — CAP-3: truthful deck totals (eye check)

The mm:ss total must now equal the decoded length the strip fraction uses. Expected readouts
(2026-11-08 session showed the inflated values in parentheses):

| Track (id) | Expected total | Was (bug) |
|---|---|---|
| When We Murder Sound (977) | ~3:22 | 3:32 |
| The One I Need (149) | ~2:12 | 1:32/3:52 composite |
| Rodan (114) | ~4:34 | 4:36 |
| Still The Same (178) | ~6:22 | 6:25 |
| WTFAMB (100) | ~2:40 | 2:46 |
| Rocket Sex (65) | ~2:18 | 2:23 |

- [ ] Windows: readout matches expected totals (±1s rounding)
- [ ] Fold7: same
- [ ] One screenshot showing the readout equal to the strip's total (the SPEC's explicit ask)

## Pass D — 7-4/7-5 physical listening + committed-marker passes

- [ ] **Audible run-up:** incoming intro is audible from S (gradual blend through the run-up),
      gain/EQ active — never silent pre-roll then a hard handoff; the audible handoff never
      lands before the aligned steady downbeat A.
- [ ] **No crash on long blends:** let at least one long bass-swap blend run to completion on
      each target (the 2026-11-07 desktop EQ-knot crash class — the fix is in, this proves it
      live).
- [ ] **Committed markers:** during a committed transition, the strip shows actual source-frame
      S/A/E markers (not the MVP preview); uncommitted/preview markers remain visibly
      estimates.
- [ ] **Stale markers clear:** mid-blend skip / seek / revision — ghost committed markers
      disappear (7-5's generation-axis patch).
- [ ] **Optional:** underrun watch — note any audible gaps/log underruns on long sessions
      (carries the standing "live audio still needs validation" item; not a blocker).

---

## Evidence to capture

- Per check: timestamped verdict (pass/fail/N-A + one line of what you heard/saw).
- Screenshots: the CAP-3 readout-vs-strip shot; one with automation-glow on driven controls
  mid-blend; one showing committed S/A/E markers.
- If anything fails: note the transition (tracks + rough time), and grab the `[OCBP-MIX]`
  log window around it.

**After the pass:** log results (a run log against this checklist, like the CAP-1/2/3 sessions)
— a full pass on both targets closes the SPEC's success signal and the 7-4/7-5 physical-evidence
deferrals in `deferred-work.md`.
