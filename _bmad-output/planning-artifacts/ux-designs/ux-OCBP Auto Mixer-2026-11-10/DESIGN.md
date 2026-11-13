---
name: OCBP Auto Mixer — Owner Grid/Cue Editor (UX increment)
description: Visual grid/cue editor overlay for the per-track Owner Grid Calibration + Owner Cue Point. Unfolded-only, both targets. Inherits the MVP dark-club token system wholesale — zero new colors.
inherits:
  design: ../ux-OCBP Auto Mixer-2026-08-13/DESIGN.md
colors: inherited
typography: inherited
rounded: inherited
spacing: inherited
components:
  editor-overlay:
    surface: '{colors.surface-base}'
    rounded: '{rounded.lg}'
    phone-unfolded: full-bleed
  waveform-canvas:
    waveform: '{colors.ink-secondary}'
    beat-tick: '{colors.control-tick}'
    bar-line: '{colors.ink-disabled}'
    phrase-block: '{colors.surface-raised}'
    phrase-border: '{colors.border-hairline}'
    phrase-label: '{colors.ink-secondary}'
    anchor-marker: '{colors.accent-brand}'
    cue-marker: '{colors.accent-active}'
    mixout-marker: '{colors.warning}'
    audition-cursor: '{colors.control-cap}'
    ghost-engine-grid: '{colors.control-tick}'
    canvas-share: dominant
  grid-primitive-button:
    min-size: 48px
    idle: '{colors.surface-raised}'
    pressed: '{colors.accent-brand}'
    text: '{colors.ink-primary}'
    rounded: '{rounded.full}'
  suggest-chip:
    min-height: 48px
    idle: '{colors.surface-raised}'
    selected: '{colors.accent-brand}'
    text: '{colors.ink-primary}'
    disabled-text: '{colors.ink-disabled}'
    rounded: '{rounded.sm}'
  owner-badge:
    surface: '{colors.surface-raised}'
    text: '{colors.ink-primary}'
    dirty-dot: bordered-ring-warning-never-a-fill
    rounded: '{rounded.sm}'
  audition-button:
    min-size: 48px
    idle: '{colors.surface-raised}'
    active: '{colors.accent-brand}'
  save-revert:
    save-idle: '{colors.surface-raised}'
    save-active: '{colors.accent-brand}'
    revert-text: '{colors.ink-secondary}'
created: 2026-11-10
updated: 2026-11-11
status: final
sources:
  - planning-artifacts/prds/prd-OCBP Auto Mixer-2026-11-10/prd.md
  - planning-artifacts/prds/prd-OCBP Auto Mixer-2026-11-10/addendum.md
  - planning-artifacts/ux-designs/ux-OCBP Auto Mixer-2026-08-13/DESIGN.md
  - planning-artifacts/ux-designs/ux-OCBP Auto Mixer-2026-08-13/EXPERIENCE.md
---

# OCBP Auto Mixer — Editor Design Spine (increment)

## Brand & Style

The editor is the workshop behind the stage: same dark club, same 13-token palette, same
flat tonal layering — but a precision surface instead of a control plane. Where the mixer is
set-and-forget, the editor is look-closely-and-decide: the owner's ear against the engine's
grid, resolved visually. The MVP rule holds unchanged — reference tokens by name, no new hex,
no theming. **The editor never wears the automation glow** (UX-DR17 is a live-control
semantic; the editor is an editing context). Marker colors below are semantic *assignments*
of existing tokens, not new tokens.

## Colors

All colors inherit from `{inherits.design}`. The editor assigns them by role:

- **`accent-brand`** — the anchor (bar-1) marker and any selected/pressed editor control. The
  Downbeat is the primary object of the edit.
- **`accent-active`** — the owner cue marker. Reads as the engine-lock preference the
  scheduler honors when feasible; a deliberate, scoped bend of the MVP glow rule — accent-
  active here marks owner-authored state, and the automation glow itself never appears in
  the editor.
- **`warning`** — the Mix-Out ceiling line. Bordered vertical, the "do not cross" boundary
  (same bordered-attention semantics as analysis-pending).
- **`control-cap`** — the audition cursor and its grab handle: the gripped, scrubbed element.
- **`ink-secondary`** — the waveform body: legible, never competing with the grid drawn
  over it.
- **`control-tick`** — beat ticks (faintest grid layer) and the ghost engine-grid layer.
- **`ink-disabled`** — bar lines: one step above ticks, still behind markers.
- **`surface-raised`** + **`border-hairline`** — phrase blocks: tonal panels behind the
  waveform with hairline boundaries; phrase labels in `ink-secondary` (`meta`).
- **`ink-primary`** — marker flags' text, owner-badge text, primitive button text.
- **`ink-disabled`** — disabled Suggest chips, disabled controls.

## Typography

Inherited roles. `display` (tabular) for the position readout — bar number and time must
never shift width while scrubbing. `control-label` on primitive buttons and chips.
`meta` for phrase-block labels, Suggest candidate masses, and provenance notes.

## Layout & Spacing

One full-screen modal overlay (phone unfolded: full-bleed; windowed desktop: large centered
sheet, `rounded.lg`). Vertical composition, top to bottom:

1. **Header** — track title (`ink-primary`), owner-state badge, close.
2. **Waveform canvas** — the dominant share of the height; all overlay layers draw here.
3. **Position readout** — `display` numerals: bar number · time at the audition cursor.
4. **Primitive cluster** — bar-index nudge | beat-phase rotate | interval micro-stretch,
   grouped as three labeled sub-clusters.
5. **Cue + Suggest strip** — cue set/clear, then the horizontal Suggest chip list.
6. **Audition + Save/Revert** — bottom row.

Margins `spacing.4` (16); `spacing.1` (4) within a sub-cluster; `spacing.2` (8) between
adjacent controls and sub-clusters; `spacing.5` (24) between major surfaces (header/canvas/
clusters). Every editor control is ≥48dp — the editor opens on the unfolded Fold7 phone too.

## Elevation & Depth

Flat, as everywhere: the overlay is a tonal layer on `surface-base`; canvas elements are
lines and blocks, not chrome. No drop shadows. The only "energy" in the editor is the marker
colors themselves — never a glow, never decoration.

## Shapes

Overlay container `lg` (windowed desktop) / full-bleed (phone unfolded). Suggest chips and
the owner badge `sm`. Primitive and audition buttons `full` (round — gripped). Markers are
1–2px vertical lines with small full-rounded flag caps at the top; the audition cursor
carries a `control-cap` grab handle (full-rounded).

## Components

*(IDs continue the MVP UX-DR series; behavioral rules live in `EXPERIENCE.md`.)*

- **UX-DR26 `editor-overlay`** — full-screen modal editing surface on `surface-base`,
  unfolded views only (UX-DR19/20); hosts every editor component. Entries: a 48dp edit-grid
  icon button at the end of the deck's waveform strip (deck entry) and a trailing 48dp
  edit-grid icon on library rows (library entry) — the row's tap-to-load behavior (UX-DR18)
  is unchanged. The surface beneath is not gesture-targetable while open.
- **UX-DR27 `waveform-canvas`** — the track's `waveform_overview` with the Effective Grid
  drawn over it: beat ticks, bar lines, phrase blocks (at the phrase map's real granularity —
  4/8/16/32-bar blocks, typically 16-bar in this library), the `accent-brand` anchor marker,
  the `accent-active` cue marker, the `warning` Mix-Out ceiling line, and the `control-cap`
  audition cursor. Presence-gated: only present elements render, no placeholders.
  `[ASSUMPTION: a ghost engine-grid comparison layer (dashed `control-tick`) toggles the
  committed engine grid under the effective grid — drop if unwanted.]`
- **UX-DR28 `bar-index-nudge`** — select-then-act: tap a bar line to select it (highlight),
  then SET AS BAR 1. Plus ±1 BAR fine buttons acting on the anchor. Serves the which-bar
  class.
- **UX-DR29 `beat-phase-rotate`** — four round buttons: −1 BEAT · +1 BEAT · −½ BEAT · +½ BEAT,
  shifting the anchor within the bar. Serves the meter/fit-phase class.
- **UX-DR30 `interval-micro-stretch`** — fine ± buttons adjusting the bar interval within a
  drift-scale bound (bound set at architecture); readout shows the interval/BPM delta in
  `display` numerals. Drift-case coverage.
- **UX-DR31 `suggest-strip`** — horizontal chip list of candidate positions (mass-gated scan
  candidates + the steady-start bar-0 line), each labeled bar · relative mass in `meta`.
  Tap = audition that candidate; APPLY = one-tap calibration. Disabled chip + microcopy when
  no candidates are persisted. Suggest proposes; the owner disposes.
- **UX-DR32 `cue-author`** — tap a position, SET CUE (snaps to the containing bar line and
  shows the snapped reading); CLEAR CUE removes. One cue per track; `accent-active` marker.
- **UX-DR33 `audition-control`** — AUDITION button: fresh deck load carrying the in-editor
  grid, playing from the audition cursor. Confirm before restarting a merely-playing deck.
  Disabled with microcopy while the track anchors an armed/in-flight mix cycle.
- **UX-DR34 `owner-badge`** — header state chip: OWNER SET (owner docs present) / ENGINE
  (engine-derived grid), with a `warning` bordered-ring dirty dot when unsaved edits exist
  (bordered, never a fill — the token's attention semantics).
- **UX-DR35 `save-revert`** — SAVE commits the calibration/cue through the AD-3 command
  pipeline (`accent-brand` when edits are pending); REVERT restores the last saved state.

## Do's and Don'ts

| Do | Don't |
|---|---|
| Draw every grid layer from the Effective Grid, presence-gated | Placeholder blocks for absent phrase/outro docs |
| Markers as semantic assignments of the named tokens | New hex colors, editor-only palette drift |
| Select-then-act for grid edits; discrete buttons | Free-dragging grid lines or markers |
| Waveform drag scrubs the EDITOR (view + cursor) | Waveform drag writing to a live deck control |
| ≥48dp on every editor control (unfolded phone included) | Precision taps under 48dp |
| Tabular `display` readouts (bar · time) | Readouts that shift width mid-scrub |
| Show the Mix-Out ceiling as a bordered `warning` line | Filled red danger areas |
| Owner-authored truth visibly badged (OWNER SET / ENGINE) | Hiding which grid the owner is looking at |
