# Addendum — OCBP Auto Mixer Owner Grid/Cue Editor

Depth that supports the PRD (`prd.md`) but belongs downstream (architecture, epics, UX) or
earned a place without fitting the PRD body. Not requirements.

## A. Feature input & evidence digest (CAP-1 spot-check, 2026-11-10)

Why the editor exists: three rounds of verbal listening failed to pin the per-track anchor
truth (round 1: free-position bar-1 reports, retracted on protocol; round 2: kick-verified
beat-1 reports under the corrected protocol; round 3: two-timestamp counts that
self-corrected into 32-bar marks from 0:00); only candidate picks produced robust verdicts
(65/100/977/166). The editor makes the owner's ear the direct ground truth per track and
retires the protocol as a calibration instrument.

Failure classes → serving primitive (members per `deferred-work.md`, 2026-11-10 CAP-1
section, and the listen sheet's re-run verdicts):

| Class | Members | Signature | Serving primitive |
|---|---|---|---|
| which-bar | 977, 100 (dedicated listens: steady-start bar 0 / owner's bar), 231, 176 (both ~13 bars before the audible groove) | right lattice, wrong bar index | Bar-Index Nudge (FR-3) |
| meter/fit-phase | 65, 13, 126 | musical "1" = committed bar line − 1 beat; 13's displacement stable across ~20 bars (constant fit-phase, not drift) | Beat-Phase Rotate (FR-4) |
| unresolved | 68 | two-timestamp pass killed the fit-interval hypothesis (tempo confirmed within ~0.27%); owner count-grid puts bar-1 ≈0:00; the open question is the anchor's bar index + the true groove start | Suggest A/B + Audition (FR-6, FR-9) |
| control | 166 | rule-correct at 0.01 s | regression case: calibration must be a no-op |

- **Degeneracy caveat (now moot for calibration, retained for the record):** five of six
  spot-check committed lattices are ≈0-start-aligned (anchor within 0.04–0.11 s of a bar
  multiple from 0:00), so count-marks from 0:00 nearly coincide with committed bar lines —
  round-2 fits for 231/176 are provisional, 13/126 keep best-explained status, 166 stays
  robust. The editor sidesteps the degeneracy entirely: the owner sets truth directly rather
  than reporting positions for lattice classification.
- **Stranding lanes differ per row:** 176 — neither the retained OLD (0:48.92) nor the audit
  fresh NEW (0:22.43) lands the owner's groove start (1:07.05), and 126's fresh fit (0:07.93)
  likewise misses its truth (0:43.60) — re-promotion alone will not fix these; owner
  calibration is their fix lane, which is why the library entry point matters as much as the
  deck entry. 114/149 — fresh fits exist (2,189,280 @ 0.92 / 2,742,240 @ 0.76) but remain
  un-adopted; re-promotion + re-judge is still pending there. 178 — the fresh MEASURED fit
  anchors the SAME 151,680 phase as its fallback commit, so re-promotion upgrades provenance
  and enables the phrase/outro lane without moving the outgoing phase (the A5 12-beat defect
  was pinned on the incoming side, 100).
- **Epistemic caution (CAP-2):** the 2026-11-08 "late" impressions were polluted by CAP-2's
  gain-stuck readback — the incoming deck stayed silent through the run-up, so CAP-1 chased a
  read created by the gain defect. Audition through the deck path is now the ground truth,
  which is another reason FR-9 ships in MVP.
- **68 machine-side complement:** the staged groove-scan trace probe on 68
  (`OCBP_DOWNBEAT_GROOVE_TRACE`, owner approval needed) remains available pre-implementation,
  but the editor supersedes it as 68's resolution path (SM-1). Open leads unrelated to the
  editor (e.g. the warm-up completion invariant) stay filed in `deferred-work.md`.
- **Routing (b) stands — precisely:** the corrected-protocol spot-check rounds returned 0
  OLD-true across the six movers (route (a) unreachable) and 166 rule-correct at 0.01 s — no
  unwind; the CAP-1 establishment rule is kept. The involved-track dedicated listens
  (65 → old anchor 0:22.45; 977 → old anchor 0:11.93; 100 → steady-start bar 0 ≈0:11.0)
  stand as per-track truths — they are exactly what the editor lets the owner set. The
  candidate A/B round (staged sheet: 68/231/176/13/126 + 166 control) retains diagnostic
  value only — for a possible future rule amendment, run later if wanted, explicitly not
  this increment.

## B. Rejected alternatives + design decisions (2026-11-10 decision round, for architecture)

- **Cue = deck start-in point** (the incoming deck starts playing at the cue instead of file
  frame 0, trimming dead intro from the audible run-up): DJ-native, but it breaks the frame-0
  deck-origin assumption Story 7.4 just settled — marker projection, envelope origins
  ("genuine origins"), progress line, and the run-up R ≡ incoming-anchor relation all assume
  a frame-0 deck start. Large engine blast radius; **post-MVP candidate** that composes
  naturally with the origin follow-up already deferred from 7.4.
- **Cue = grid re-anchor** (setting the cue moves the committed anchor): conflates the cue
  and the grid primitives; makes owner-cue vs engine-anchor provenance ambiguous in the
  sidecar; the diagnosed which-bar/fit-phase classes are already served by the primitives.
- **Cue honored as exact S versus Alignment Point A:** the scheduler honors the cue by
  anchoring the Alignment Point A at the cued phrase/bar (the Audible Blend Start follows at
  A − run-up by construction). Honoring an exact S directly would break the lattice candidate
  set — S = A − R with R quantized to the incoming anchor — so A-anchoring preserves all
  lattice math while giving the owner phrase/bar control of where the blend happens.
- **Folded hosting**: UX-DR19/20 folded content budget; touch precision for waveform editing;
  the 5-4 review already flagged the folded-column height concern. Unfolded-only.
- **Single entry point**: both workflows are real — mid-set correction (deck entry) and batch
  stranded-row cleanup (library entry, such as 176/126); one shared Editor Overlay makes the
  second entry cheap.

## C. UX-DR22 composition note (for Sally)

UX-DR22 bans gestures that steal a live control without the 3s hand-back. The Editor Overlay
is a **modal editing context**, which keeps the ban intact by construction: waveform
drag/scrub positions the editor's own view and Audition point; it never writes to a live deck
control; the editor carries no automation-glow semantics; and while the overlay is open it
owns input — the deck surface beneath is not gesture-targetable. State this explicitly in the
DESIGN/EXPERIENCE additions so the banned-gesture list never reads as violated.

## D. Comparables

Prior art per the 2026-10-18 addendum §C: Rekordbox grid edit mode, Serato grid editing,
Traktor auto grid + manual adjust. Common thread: visual grid overlay + small adjustment
primitives + per-track persistence — the editor follows the same shape under this app's
storage (AD-26 sidecar docs) and precedence (AD-28) constraints.

## E. Storage sketch (unique content only; architecture refines)

- `owner_grid_calibration_doc` / `owner_cue_doc`: additive, presence-gated nullable documents
  on the versioned `analysis` row (`waveform_overview` precedent); no `CURRENT_VERSION` bump
  (NFR-B). Both carry the Owner-Authored Marker, which the Never-Overwritten Rule keys on
  (FR-10).
- Edits flow as commands through the AD-3 command pipeline (the UI is a pure projection);
  control-thread-only writes (AD-9/AD-14/AD-26); serialization per the sidecar document
  pattern (AD-12).
- **Effective Grid resolution:** owner calibration present → owner grid; else the engine's
  committed grid (Story 6.2/7.3 semantics unchanged); owner grids carry no confidence
  fallback (FR-3).
- **Suggest candidates** `[ASSUMPTION]`: the candidate set (mass-gated scan candidates + the
  steady-start bar-0 line) persists at capture time as an additional additive, engine-derived
  document, fingerprint-stamped like the derivation fingerprint; architecture confirms
  persistence-at-capture versus on-demand scan for legacy rows.

## F. Downstream pointers

- Suggested epic slot: **Epic 8** (`8-1-owner-grid-cue-editor` and successors) per the
  deferred-work sketch.
- Architecture amendments expected (Winston): storage/precedence as an AD-26-family
  extension; the AD-28 precedence slot for the Preferred Transition Start; the
  7.3/7.4 discipline extension for owner edits of active tracks.
- UX additions expected (Sally): DESIGN.md/EXPERIENCE.md increment for the Editor Overlay,
  Waveform Overlay content, the three primitives, Suggest, and Audition; UX-DR22 composition
  per §C above.
