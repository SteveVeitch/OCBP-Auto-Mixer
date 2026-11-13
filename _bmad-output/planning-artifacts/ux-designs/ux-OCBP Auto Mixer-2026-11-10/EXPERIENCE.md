---
name: OCBP Auto Mixer — Owner Grid/Cue Editor (UX increment)
status: final
sources:
  - planning-artifacts/prds/prd-OCBP Auto Mixer-2026-11-10/prd.md
  - planning-artifacts/prds/prd-OCBP Auto Mixer-2026-11-10/addendum.md
  - planning-artifacts/ux-designs/ux-OCBP Auto Mixer-2026-08-13/DESIGN.md
  - planning-artifacts/ux-designs/ux-OCBP Auto Mixer-2026-08-13/EXPERIENCE.md
updated: 2026-11-11
---

# OCBP Auto Mixer — Editor Experience Spine (increment)

## Foundation

Unfolded-only on both targets (Android unfolded, Windows default/selected unfolded) — the
folded view hosts no editor, same rule as the library browser (UX-DR19/20). The editor is a
**modal editing context** over the mixer or library: while it is open it owns input, and the
surface beneath is not gesture-targetable. It inherits the MVP spines wholesale — all tokens
by name (`{inherits.design}`), voice, and the AD-3 discipline: every edit flows through the
command pipeline; the editor is a pure projection, never a direct mutator. Purpose: make the
owner's ear the direct ground truth for the Effective Grid and the Owner Cue Point — the
instrument that retires the verbal listening protocol.

## Information Architecture

| Surface | Reached from | Purpose |
|---|---|---|
| Editor Overlay (grid/cue) | Deck waveform area click (unfolded, track loaded) · Library row → edit grid/cue | Calibrate the Effective Grid (bar nudge / beat-phase rotate / interval micro-stretch), author the Owner Cue Point, Suggest candidates, Audition, Save |

Entry rules:

- Deck entry: a 48dp edit-grid icon button at the end of the deck's waveform strip; opens on
  that deck's loaded track; disabled with microcopy when no track is loaded.
- Library entry: a trailing 48dp edit-grid icon on the row; the row's tap-to-load behavior
  (UX-DR18) is unchanged; nothing needs to be playing.
- Editor entry is disabled while the row/track has no waveform yet (analysis incomplete) —
  editing never triggers analysis (AD-8; SM-C2).
- Folding the device while the editor is open prompts save-or-discard; owner edits are never
  silently discarded.

## Voice and Tone

Short, booth-engineer microcopy — the set language, not a tutorial. Same voice as the MVP
spine; new editor lines:

| Do | Don't |
|---|---|
| "Bar 1 set at 0:21.5." | "Great! Your downbeat has been updated!" |
| "Grid calibrated — applies on the track's next load." | "Changes saved successfully!" |
| "Deck 1 will restart at the cursor." | "Warning: playback interruption imminent!" |
| "Track is mid-transition — audition unavailable." | "Error: deck busy." |
| "No suggestions yet. Tap the waveform to place bar 1." | "Suggestion engine found nothing. Try again later." |
| "Cue set at bar 24." | "Cue point created!" |
| "Unsaved grid edits — save or discard?" | "You have unsaved changes!" |

## Component Patterns

Behavioral. Visual specs live in the increment `DESIGN.md.components`.

| Component | Surface | Behavioral rules |
|---|---|---|
| waveform-canvas | Editor Overlay | Pan (drag) and zoom (pinch / wheel). Tap sets the audition cursor, snapping to the nearest grid element with the snap target highlighted. Tapping the cue or anchor marker moves the cursor to it — audition-from-cue and audition-from-bar-1 are a marker-tap away. Renders the Effective Grid live — a calibration re-renders instantly, phrase blocks and cue re-snap. Ghost toggle shows the committed engine grid dashed beneath for comparison. |
| bar-index-nudge | Editor Overlay | Tap a bar line to select (highlight), then SET AS BAR 1 — the anchor re-renders as a preview. ±1 BAR buttons nudge the anchor by whole bars. Serves the which-bar class (231/176/977/100). |
| beat-phase-rotate | Editor Overlay | −1 BEAT / +1 BEAT / −½ BEAT / +½ BEAT shift the anchor within the bar; the readout shows the resulting phase. Serves the meter/fit-phase class (65/13/126). A calibration may combine primitives (65 = nudge + 1-beat rotate). |
| interval-micro-stretch | Editor Overlay | Fine ± buttons inside the drift-scale bound; readout shows the interval/BPM delta. Rare drift case — no known member today. |
| suggest-strip | Editor Overlay | Chips = candidate positions (mass-gated scan candidates + the steady-start bar-0 line), labeled bar · mass. Tap chip = audition that candidate; APPLY = one-tap calibration (still saved only on SAVE). Disabled chip + "No suggestions yet…" when nothing is persisted. Placing bar 1 on any bar line is always available — Suggest is an accelerator, never the only path. |
| cue-author | Editor Overlay | Tap a position, SET CUE — snaps to the containing bar line and announces the snapped reading ("Cue set at bar 24."). CLEAR CUE removes. One cue per track. |
| audition-control | Editor Overlay | AUDITION: fresh deck load carrying the in-editor grid (saved or unsaved), playing from the chosen position — the cursor, a marker tap (cue/anchor), or a Suggest chip. Deck policy: a free deck if one exists, else the deck already holding the track — restarting a merely-playing deck confirms first ("Deck 1 will restart at the cursor."). Disabled with microcopy while the track anchors an armed or in-flight mix cycle. During audition the editor cursor stays at the audition start (the deck's own waveform strip and progress line show live position). |
| owner-badge | Editor Overlay | OWNER SET when owner docs exist / ENGINE when the grid shown is engine-derived. `warning` dirty dot while unsaved edits exist. |
| save-revert | Editor Overlay | SAVE commits through the command pipeline (FR-10); REVERT restores the last saved state. While the track is merely loaded/playing, a save lands on its next load and the microcopy says so. |

## State Patterns

| State | Treatment |
|---|---|
| No owner docs | ENGINE badge; engine grid drawn; all primitives available. |
| Owner docs present | OWNER SET badge; owner grid drawn; ghost toggle can show the engine grid. |
| Unsaved in-editor edits | Dirty dot; SAVE/REVERT enabled; close or fold prompts "Unsaved grid edits — save or discard?" |
| Track loaded and playing (not armed) | Audition allowed via explicit fresh load with confirm; edits apply on the track's next load (microcopy states it). |
| Track armed / in-flight mix cycle | Audition disabled with microcopy; a mid-transition deck's grid never changes underneath (7.3 discipline). |
| Analysis incomplete (no waveform/grid) | Editor entry disabled with the analysis-pending marker; never triggers analysis at edit time. |
| No Suggest candidates persisted | Suggest strip disabled with microcopy; free placement + Audition remain the path. |
| Calibration applied (preview) | Canvas re-renders immediately; phrase blocks and cue re-snap; badge shows dirty dot until SAVE. |
| Cue honored / not honored (engine outcome) | Not displayed in the editor — that is the MixPlan's record (FR-12) and the deck projection's committed markers. The editor's job ends at authoring; deliberate scope boundary. |
| Fold mid-edit | Prompt save-or-discard; never silent. |

## Interaction Primitives

- Tap to position (audition cursor; snap target highlighted).
- Drag to pan; pinch (Android) / wheel (Windows) to zoom.
- Select-then-act on grid elements: tap a bar line, then act (SET AS BAR 1 / SET CUE).
- Discrete buttons only for grid adjustments — no drag-to-adjust on the grid, mirroring the
  tempo control philosophy (slider + speed-bump only).
- **UX-DR22 composition:** the banned-gesture list governs *live* controls. Inside the
  editor, waveform drag/scrub is an editing gesture — it positions the editor's own view and
  audition point, never writes a live deck control, and no 3s hand-back applies because no
  automation-driven control is touched. The editor never wears the automation glow.
- The 3s automation-resume rule does not apply inside the editor (nothing there is
  automation-driven).

## Accessibility Floor

- TalkBack labels carry role + state: "Bar 1 marker, owner set", "Suggest candidate bar 27,
  mass rise 54 percent, button", "Audition, disabled, track mid-transition".
- Marker identity is never color-only: each marker carries a label/flag and is announced
  with its state; color is the secondary carrier.
- ≥48dp touch targets everywhere (the editor opens on the unfolded phone).
- Focus order: header (title, badge, close) → waveform canvas → position readout → grid
  primitives → cue → Suggest → audition → save/revert.
- Readouts are `display` tabular and never drop below the AA contrast floor on
  `surface-base`.

## Composition reference

- `mockups/editor-overlay.html` — the Editor Overlay as a windowed desktop sheet: canonical
  which-bar calibration state (OWNER SET, full canvas layer stack, primitives, Suggest,
  audition) plus the audition-disabled alternate ("Track is mid-transition — audition
  unavailable.").
- **Spines win on conflict:** if a mock and a spine disagree, DESIGN.md / EXPERIENCE.md rule.

## Key Flows

### Flow E1 — Steve, mid-set correction (deck entry; UJ-1)

1. A transition lands a bar late; the deck marker disagrees with his ear.
2. He clicks the deck's waveform strip (unfolded); the Editor Overlay opens on the loaded
   track.
3. The anchor marker sits ~13 bars before the audible groove; the ghost toggle shows the
   engine grid beneath.
4. He taps the true bar line, presses SET AS BAR 1 — the canvas re-renders, phrase blocks
   re-snap.
5. He presses AUDITION — the track loads fresh with the in-editor grid and plays from the
   new downbeat. It lands.
6. He saves: "Grid calibrated — applies on the track's next load."

Climax: the next transition into that track lands on the corrected bar, hands-free.
Failures: the track is mid-transition → audition disabled with microcopy; he folds the phone
mid-edit → save-or-discard prompt; he never loses the edit silently.

### Flow E2 — Steve, library batch calibration (library entry; UJ-2)

1. He opens a stranded row from the library (nothing playing).
2. The Suggest strip offers candidates (where persisted); he auditions each from the chip.
3. Where candidates miss the truth, he taps the bar line at the true downbeat and presses
   SET AS BAR 1, then rotates −1 beat — the 65/13/126 signature.
4. SAVE. Next row.

Climax: the stranded rows are calibrated track-by-track; the next live set lands them.
Failures: no candidates persisted → disabled chip, placing bar 1 on any bar line carries
the flow; the row has no waveform yet → entry disabled with the pending marker.

### Flow E3 — Steve, cue authoring (library entry; UJ-3)

1. He opens a track, scrubs to the last phrase block.
2. Taps the boundary, presses SET CUE — "Cue set at bar 24." — the `accent-active` marker
   appears.
3. SAVE.

Climax: the next transition out of the track anchors at the cued boundary, Mix-Out ceiling
respected, and the MixPlan records the cue honored. Failure (engine-side, not editor): the
cue leaves no viable envelope → the plan records the cue not honored with its reason; the
engine default applies.
