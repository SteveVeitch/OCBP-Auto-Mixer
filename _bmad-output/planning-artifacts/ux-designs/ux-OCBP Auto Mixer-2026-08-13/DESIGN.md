---
name: OCBP Auto Mixer
description: Automatic DJ for Android (Samsung Galaxy Z Fold7) + Windows 11 — hands-free local-file auto-mixing with parity across targets. Dark-club DJ control plane.
colors:
  surface-base: '#0E0F12'
  surface-raised: '#17191E'
  ink-primary: '#F2F0EB'
  ink-secondary: '#8A8F98'
  ink-disabled: '#4A4E55'
  accent-active: '#00E5A0'
  accent-brand: '#FF2E63'
  border-hairline: '#23262D'
  control-track: '#20242B'
  control-tick: '#3A3F47'
  control-cap: '#E8E6DF'
  warning: '#FFB020'
  failure: '#FF5A5F'
typography:
  display:
    note: 'Platform native — Android Display Small · Windows Segoe UI Semibold. Numerals tabular so BPM/time readouts never shift.'
  control-label:
    note: 'Platform native — Android Label Medium · Windows Segoe UI 12 semibold.'
  meta:
    note: 'Platform native — Android Body Small · Windows Segoe UI 11.'
rounded:
  sm: 6px
  md: 12px
  lg: 16px
  full: 9999px
spacing:
  '1': 4px
  '2': 8px
  '3': 12px
  '4': 16px
  '5': 24px
  '6': 32px
components:
  deck-column:
    width: '1fr'
    surface: '{colors.surface-base}'
    gap: '{spacing.2}'
  eq-fader:
    track: '{colors.control-track}'
    cap: '{colors.control-cap}'
    rounded: '{rounded.full}'
    travel: 240px
  tempo-slider:
    track: '{colors.control-track}'
    tick: '{colors.control-tick}'
    cap: '{colors.control-cap}'
    rounded: '{rounded.full}'
  speed-bump:
    size: 40px
    idle: '{colors.surface-raised}'
    active: '{colors.accent-brand}'
    rounded: '{rounded.full}'
    label: small-delta
  master-volume:
    track: '{colors.control-track}'
    cap: '{colors.control-cap}'
    rounded: '{rounded.full}'
    travel: 200px
    automation: never
  jog:
    size: 64px
    ring: '{colors.control-tick}'
    active-ring: '{colors.accent-brand}'
  progress-line:
    track: '{colors.control-track}'
    fill: '{colors.accent-brand}'
    height: 4px
    rounded: '{rounded.full}'
  crossfader:
    track: '{colors.control-track}'
    cap: '{colors.control-cap}'
    rounded: '{rounded.full}'
  mix-window-button:
    min-size: 48px
    idle: '{colors.surface-raised}'
    selected: '{colors.accent-brand}'
    text-idle: '{colors.ink-primary}'
    text-selected: '{colors.ink-primary}'
    default-label: 16 BARS
  transport-button:
    min-size: 48px
    idle: '{colors.surface-raised}'
    active: '{colors.accent-brand}'
  start-stop-button:
    min-size: 48px
    idle: '{colors.surface-raised}'
    active: '{colors.accent-brand}'
    glyph-idle: play
    glyph-active: stop
    gating: manual-mode-only
  cue-button:
    min-size: 48px
    idle: '{colors.surface-raised}'
    active: '{colors.accent-brand}'
    glyph: cue
    behavior: press-and-hold-play-from-cue-release-returns-to-cue-and-pauses
    gating: manual-mode-only
  sync-indicator:
    locked: '{colors.accent-active}'
    unlocked: '{colors.ink-secondary}'
  automation-glow:
    color: '{colors.accent-active}'
    strength: subtle-halo
  library-row:
    min-height: 48px
    surface: '{colors.surface-base}'
    border: '{colors.border-hairline}'
  filter-chip:
    selected-surface: '{colors.surface-raised}'
    border: '{colors.border-hairline}'
    text: '{colors.ink-primary}'
created: 2026-08-13
updated: 2026-10-31
status: final
sources:
  - planning-artifacts/prds/prd-OCBP Auto Mixer-2026-08-13/prd.md
  - planning-artifacts/prds/prd-OCBP Auto Mixer-2026-08-13/addendum.md
  - planning-artifacts/architecture/architecture-OCBP Auto Mixer-2026-08-13/ARCHITECTURE-SPINE.md
---

## Brand & Style

OCBP Auto Mixer is an instrument first, an app second. DARK-CLUB-DJ: a near-black stage where the music and a few bright accents do the talking. The control plane reads like familiar DJ hardware — per-deck vertical EQ channels, CDJ-style tempo sliders, jog, a bottom crossfader — aligned to Serato/Virtual DJ ≈ Pioneer norms, but made our own. Stakes are personal/hobby; the MVP targets ease-of-use and control, not spectacle. No high-res skinning, no theming framework in MVP (dark-only); tokens stay cleanly named so a future theme can hook in without rework. The intent: after startup there is little need to touch it — the mixer is a stage you set and leave running.

## Colors

- **`surface-base`** (`#0E0F12`) — the canvas: near-black so the stage disappears behind the music.
- **`surface-raised`** (`#17191E`) — panels that lift off the canvas: deck frames, transport cluster, selected filter chips.
- **`ink-primary`** (`#F2F0EB`) — labels and numerals; warm off-white for legibility on black.
- **`ink-secondary`** (`#8A8F98`) — track/artist/time metadata, unlocked sync state.
- **`ink-disabled`** (`#4A4E55`) — inactive scale ticks, placeholder readouts.
- **`accent-brand`** (`#FF2E63`) — primary transport/active state: play, active jog ring, progress fill, primary actions.
- **`accent-active`** (`#00E5A0`) — automation-engaged glow and locked sync — the one "energy" color. Drawn only as a halo on a control automation currently drives; never decoration.
- **`border-hairline`** (`#23262D`) — lowest-contrast separators between rows and panels.
- **`control-track`** (`#20242B`) — recessed slots: fader/slider/crossfader channels, progress scrim.
- **`control-tick`** (`#3A3F47`) — scale ticks and readout markers on tracks.
- **`control-cap`** (`#E8E6DF`) — fader caps and slider thumbs: the gripped, raised element.
- **`warning`** (`#FFB020`) — analysis-pending / loading attention (AD-8). Bordered, never a fill.
- **`failure`** (`#FF5A5F`) — unlinked-folder / re-grant flag (AD-22). Border + glyph only, no red fills.

## Typography

Platform conventions are the spec — Compose native on Android and Windows. Three roles. `display` numerals are tabular so BPM and time readouts never shift width while playing. `control-label` for short, caps-free labels on faders and buttons. `meta` for track info, timestamps, and filter counts. No display faces, no all-caps, no decorative type.

## Layout & Spacing

Scale: `spacing.1`–`spacing.6` (4 / 8 / 12 / 16 / 24 / 32). Unfolded (Fold7 unfolded, Windows default): two equal deck columns; each deck is a vertical strip — 3-band EQ, tempo slider, speed-bump, jog — with the per-deck progress line ABOVE the jog (Pioneer norm); a bottom bar carries master volume + crossfader, mix-window (16-bar) buttons, and transport. Folded (Fold7 folded landscape, Windows selectable, AD-19): a single deck fills the frame; controls stay ≥48dp — smaller than unfolded but always finger-pressable (FR-2.1); the crossfader hides when idle. Margins `spacing.4` (16); `spacing.1` (4) within a fader cluster; `spacing.2` (8) between adjacent controls; `spacing.4` (16) between deck and transport; `spacing.5` (24) between major surfaces. Progress fills left→right; the line end is the track end (FR-2.2).

## Elevation & Depth

Flat tonal layering — `surface-raised` distinguishes panels; nothing else. No drop shadows in MVP. The single "light source" is the automation glow: a subtle accent halo that reads as energy on a control, not chrome. Active and focus states are accent color, never elevation.

## Shapes

`sm` (6px): filter chips, library rows, small buttons. `md` (12px): deck frames, transport cluster, panels. `lg` (16px): large surfaces such as the folded deck container. `full`: fader caps, slider thumbs, jog ring, round transport buttons — anything a thumb grips. Fader caps are full-rounded on purpose: they are touched, not looked at.

## Components

- **deck-column** — full-height vertical strip per deck on `surface-base`; holds EQ, tempo, jog, progress, sync indicator. Two on unfolded, one on folded.
- **eq-fader** — vertical 3-band (bass/mid/treble) on `control-track` with a `control-cap`; wears the automation glow when the engine drives it (AD-3 true-state). Drag or tap-to-set (2026-09-01, `sprint-change-proposal-2026-09-01.md`): a tap jumps directly to the tapped position; a drag continues to move relative to the current value.
- **tempo-slider** — CDJ-style slider with a tick scale; the slider reflects speed-bump values so bump and slider never disagree.
- **speed-bump** — 40px round ± buttons beside the tempo slider; `surface-raised` idle, `accent-brand` while pressed; small, labeled delta (−0.1 / +0.1). Slider reflects the bumped value.
- **master-volume** — vertical fader on the right of the bottom bar, `control-track` + `control-cap`. **User-only: automation never writes master volume (AD-21).** Never wears the automation glow. Drag or tap-to-set (2026-09-01) — same dual-gesture support as eq-fader.
- **jog** — circular, phase-only nudge; `control-tick` ring idle, `accent-brand` ring while adjusting. Playback BPM is never changed by the jog (AD-4).
- **progress-line** — fixed 4px bar above the jog; `control-track` scrim with `accent-brand` fill left→right; line end = track end; time readout in `display` numerals. Approved live timing projection (2026-10-31) stays inside the existing waveform/progress area: passive committed audible-start/end markers and a distinguishable alignment marker, using named tokens. Blend End need not be EOF. Uncommitted previews are explicitly estimates and stale projections clear; no new rows, controls, sizing or layout change.
- **crossfader** — bottom bar slot + cap; visible by default unfolded; folded it slides offscreen when idle, recalled by swipe-up, auto-hides after a generous delay. Never wears the automation glow — automation drives per-deck gain, not the crossfader (AD-21). Drag or tap-to-set (2026-09-01) — same dual-gesture support as eq-fader/master-volume.
- **mix-window-button** — ≥48dp chip, `surface-raised` idle / `accent-brand` selected; default label "16 BARS", siblings for other lengths (FR-3.5); selected state marks the live-adjust mix window.
- **transport-button** — ≥48dp round button; `surface-raised` idle, `accent-brand` engaged; play/pause/stop. Skip is a sibling button with the same footprint.
- **sync-indicator** — Serato-style per-deck lock; `accent-active` locked, `ink-secondary` unlocked; shows current BPM in `display` numerals.
- **automation-glow** — `accent-active` halo, drawn on exactly the controls automation currently drives; bidirectional true-state per AD-3/FR-2.3.
- **library-row** — 48dp row: track title in `ink-primary`, meta below in `ink-secondary`; hairline divider.
- **filter-chip** — `sm` rounded; selected = `surface-raised` + `ink-primary`; "include all" is a chip that clears the others.

## Do's and Don'ts

| Do | Don't |
|---|---|
| Dark club stage; bright accents only for active/engaged | Chrome, gradients, glossy skinning, light-mode fallback |
| Draw the automation glow on the control being driven | Glow as decoration, or color-coding unrelated state |
| Tabular numerals on BPM/time readouts | Readouts that shift width every second |
| Full-rounded, finger-grippable fader caps | Tiny caps or hairline-only controls |
| ≥48dp touch targets on the folded view | Folded controls that demand precision taps |
| Hairline separators at lowest legible contrast | Card shadows or elevation for hierarchy |
| Progress left→right, line end = track end | Circular or decorative progress metaphors |
| Reference tokens by name (future theme hook) | Hardcoded colors per screen |
