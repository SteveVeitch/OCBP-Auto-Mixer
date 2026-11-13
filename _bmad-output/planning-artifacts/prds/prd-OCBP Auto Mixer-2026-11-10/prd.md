---
title: OCBP Auto Mixer — Owner Grid/Cue Editor PRD
status: final
created: 2026-11-10
updated: 2026-11-10
---

# PRD: OCBP Auto Mixer — Owner Grid/Cue Editor

## 0. Document Purpose

This PRD covers one enhancement increment: the **per-track grid/cue visual editor** (§1). It
builds on, and does not restate, the MVP PRD (`prd-OCBP Auto Mixer-2026-08-13/`), the Analysis
Enhancements PRD (`prd-OCBP Auto Mixer-2026-10-18/` — whose §6 Non-Goals explicitly deferred
"no manual grid editing" and whose addendum §B captured this exact backlog), and the frozen
architecture spine (AD-26/AD-27/AD-28 govern storage and scheduling precedence). The feature
input is the owner proposal and design seeds in
`implementation-artifacts/deferred-work.md` ("per-track grid/cue visual editor, 2026-11-10")
plus the CAP-1 spot-check evidence (`test-artifacts/cap1-spotcheck-listen-sheet-2026-11-10.md`,
`test-artifacts/cap1-lead-investigation-2026-11-10.md`). FR IDs are local to this PRD
(bare FR-n; downstream assigns the increment-local Owner Grid/Cue (OGC) series and reconciles
the two into the product series). §3 Glossary is the authoritative vocabulary; inline
`[ASSUMPTION]` tags are indexed in §10. Depth that belongs downstream lives in `addendum.md`.

## 1. Vision

The Analysis Enhancements increment taught the engine to derive each track's Beat Grid, Outro
Anatomy, and Phrase map — and the CAP-1 spot-check session proved what remains is **per-track
anchor truth**: three failure classes with signed, per-track errors that no library-wide rule
can express (which-bar, meter/fit-phase, one unresolved track), each confirmed against the
owner's ear. Three rounds of verbal listening failed to pin them; only candidate picks
produced robust verdicts — a protocol clumsy, slow, and living entirely outside the app
(addendum §A).

This increment ships the instrument that retires the verbal protocol: a **visual grid/cue
editor** that puts the waveform, the committed grid overlay (beat ticks, bar lines, phrase
blocks, anchor marker, Mix-Out marker), and the owner's ear on the same screen. The owner sees
where the engine believes bar 1 is, hears where it actually is, and corrects it with three
small primitives that cover the diagnosed failure classes — a calibration is any combination
of them applied as one edit. A per-track **Owner Cue Point** records where transitions should
preferentially start, feeding the scheduler as a preference below the Mix-Out ceiling. The
auto-DJ stays hands-free: the owner calibrates; the engine obeys.

Everything here is **owner-facing and timing-only**. The picker, the no-repeat pool, and the
AD-8 commit gate are untouched; a track with no owner calibration behaves exactly as it does
today.

## 2. Target User

### 2.1 Jobs To Be Done

- When a transition lands off the downbeat, see the grid against the waveform, decide in
  seconds which failure class it is, and fix it with a nudge — not a research session.
- Hear the corrected downbeat immediately (Audition), without running a live mix to find out.
- Tell the engine where blends out of a track should start (Owner Cue Point), and trust the
  engine to honor the cue whenever it is safe to do so.
- Trust that a calibration survives re-derivation, warm-up promotion, and app restarts — it
  never silently reverts.
- Keep the set running while calibrating: editing must never stall the set, cause an
  underrun, or mutate a live deck's grid.

### 2.2 Key User Journeys

*(Local numbering, following the increment-PRD precedent. Steve is the builder and the sole
user.)*

- **UJ-1. Steve fixes a mid-set mis-land from the deck.** A transition's incoming steady beat
  lands a bar late — the deck-column marker disagrees with his ear. He clicks the deck's
  waveform strip (unfolded view); the Editor Overlay opens on the loaded track. He sees the
  anchor marker sits ~13 bars before the audible groove; he selects the true bar line and sets
  it as bar 1. He triggers Audition — the track loads fresh carrying his in-editor
  calibration and plays from the new downbeat, and it lands. He saves. *(which-bar class —
  such as 231/176, provisional readings per the degeneracy caveat, addendum §A.)*
- **UJ-2. Steve batch-calibrates stranded library rows from the library.** The known stranded
  rows (176/126 among them) will not be fixed by re-promotion alone — their fresh fits miss
  the owner's truths. He opens each from its library row, A/Bs positions by ear — Suggest
  candidates where present, free placement otherwise — nudges/rotates until his ear agrees,
  and saves. Next time the tracks play, the transitions land. *(which-bar: 176;
  meter/fit-phase: 65/13/126.)*
- **UJ-3. Steve marks where a track should mix out from.** He finds the Drop is the wrong
  place to blend from and the last phrase block is ideal. He sets the cue on that phrase
  boundary and saves. The next transition out of the track anchors there — full window
  intact, Mix-Out ceiling respected — and the MixPlan records that the cue was honored.

## 3. Glossary

Downstream workflows use these terms exactly as defined. Existing terms (Beat Grid, Downbeat,
Bar, Phrase Boundary, Mix-Out Point, Audible Blend Start, Alignment Point, Blend End, Mix
Window, MixPlan, Analysis Sidecar, Analysis Version) keep their Analysis-Enhancements PRD
meanings and are not redefined here.

- **Owner Grid Calibration** — an owner-authored correction of a track's effective beat grid
  (anchor bar index, beat phase, and/or interval), produced by the editor's three primitives
  (any combination, applied as one edit) and persisted as the **Grid Calibration Doc**.
- **Grid Calibration Doc** — the additive, presence-gated sidecar document carrying an Owner
  Grid Calibration; its contents and provenance are specified in FR-3. Never written by
  re-derivation or warm-up promotion.
- **Owner Cue Point** — an owner-authored per-track position marking where transitions **out
  of** the track should preferentially start; persisted as the **Cue Doc**.
- **Cue Doc** — the additive, presence-gated sidecar document carrying the Owner Cue Point;
  its contents are specified in FR-7.
- **Owner-Authored Marker** — the explicit provenance flag inside both owner documents
  distinguishing owner-authored truth from engine-derived docs; the predicate the
  Never-Overwritten Rule keys on.
- **Effective Grid** — the beat grid the engine actually schedules against for a track: the
  Grid Calibration Doc's grid when present, otherwise the engine's committed grid (Story 6.2 /
  7.3 resolution semantics unchanged).
- **Bar-Index Nudge** — the primitive that re-anchors the Effective Grid by whole bars (sets
  which bar is "1"; interval unchanged). Serves the which-bar class.
- **Beat-Phase Rotate** — the primitive that shifts the Effective Grid's anchor by ±1 beat or
  ±½ beat (interval unchanged). Serves the meter/fit-phase class.
- **Interval Micro-Stretch** — the primitive that adjusts the Effective Grid's bar interval by
  a small drift-scale factor (rare tempo-drift case).
- **Suggest Candidate** — a position surfaced by the editor's Suggest affordance: a
  mass-gated candidate bar from the groove-scan instrument (`GrooveScanTrace`) or the track's
  steady-start bar-0 line.
- **Stranded Row** — an analysis row whose committed grid is a retained BPM_FALLBACK relabel
  (Story 7.2 marker repair) awaiting re-promotion; re-promotion alone may still miss the
  owner's truth, which is what an Owner Grid Calibration fixes.
- **Audition** — playing the track on a deck from a chosen editor position to verify a
  candidate or a saved state, through the normal engine path.
- **Editor Overlay** — the modal editing surface (unfolded view only) hosting the Waveform
  Overlay, the three primitives, cue authoring, Suggest, and Audition controls.
- **Waveform Overlay** — the editor's rendering of the track's `waveform_overview` with the
  committed grid drawn over it; its element inventory is specified in FR-1.
- **Preferred Transition Start** — the scheduler role of the Owner Cue Point: a preferred
  candidate for the blend's Alignment Point — the blend's start follows at A − run-up, hence
  the name — within AD-28's precedence order, always below the Mix-Out Point ceiling.
- **Never-Overwritten Rule** — the hard invariant that re-derivation, warm-up promotion, and
  re-analysis never overwrite or clear an owner-authored document (extends Story 7.3's
  discard-on-active discipline).

## 4. Features

### 4.1 The Editor Surface

**Description:** The Editor Overlay opens over the unfolded view on either target (deck
entry or library entry) and renders the track's Waveform Overlay (element inventory in
FR-1). The owner pans/zooms along the track timeline, taps positions, and drives the
primitives, cue authoring, Suggest, and Audition from here.

**Functional Requirements:**

#### FR-1: Editor Overlay + Waveform Overlay

The Editor Overlay renders the opened track's Waveform Overlay. Realizes UJ-1, UJ-2.

**Consequences (testable):**

- Grid lines are drawn from the Effective Grid (an Owner Grid Calibration is visible the
  moment it is applied); phrase blocks come from the track's phrase map; the Mix-Out marker
  from the outro document when present.
- A track with no phrase map, outro, or owner docs renders only the elements present —
  presence-gated, no placeholder blocks.
- All editor visuals use the UX token system by name (UX-DR1–5); flat tonal layering, no drop
  shadows.
- Editor controls meet the accessibility floor (UX-DR23: labels carry role + state); the
  editor carries no automation-glow semantics — it is an editing context, not a driven
  control.
- Waveform drag/scrub inside the editor positions the editor's own view and Audition point;
  it never writes to a live deck control (composition with UX-DR22's banned-gesture list is
  by construction — see addendum §C).

#### FR-2: Entry points — deck waveform + library row, unfolded only

The editor opens from (a) the deck waveform area of a loaded deck and (b) a library row, on
the unfolded view of both targets. Realizes UJ-1, UJ-2.

**Consequences (testable):**

- Deck entry opens the editor on that deck's loaded track and is disabled with clear
  microcopy when no track is loaded.
- Library entry opens the editor on the row's track; nothing needs to be playing.
- Both entries open the same Editor Overlay component.
- The folded view hosts no editor entry (UX-DR19/20); the editor cannot be opened folded.
  `[ASSUMPTION: folding while the editor is open with unsaved edits prompts to save or
  discard — owner edits are never silently discarded; Sally details the interaction.]`

### 4.2 Grid Calibration Primitives

**Description:** Three primitives correct the Effective Grid, each covering a diagnosed
CAP-1 failure class (track IDs and evidence per addendum §A) — and a calibration may combine
them on one track (the 65 truth is a bar-index nudge and a 1-beat rotate). Every
calibration's result persists as that track's Grid Calibration Doc; the engine's committed
grid document is preserved untouched and the Effective Grid becomes the owner's.

**Functional Requirements:**

#### FR-3: Bar-Index Nudge

The owner can re-anchor the Effective Grid by whole bars — selecting a bar line and setting
it as bar 1 (the Downbeat). The interval is unchanged. Serves the which-bar class (231, 176,
977, 100).

**Consequences (testable):**

- The result persists as a Grid Calibration Doc carrying the new anchor and the
  Owner-Authored Marker; the engine's committed grid doc is preserved untouched; the
  Effective Grid becomes the owner grid.
- Dependent derived documents (phrase map, outro) remain consistent with the calibrated grid
  — re-derived or invalidated in the same atomic write, never stale.
  `[ASSUMPTION: same-atomic-write re-derivation from stored raw signals; architecture
  confirms.]`
- The calibration's provenance (Owner-Authored Marker, primitives applied, the prior grid it
  was calibrated from, timestamp) is persisted with it.
- The calibrated grid is trusted: engine bar/beat/phase scheduling uses it without a
  confidence fallback — the owner is the confidence.

#### FR-4: Beat-Phase Rotate

The owner can shift the Effective Grid's anchor by ±1 beat or ±½ beat. The interval is
unchanged. Serves the meter/fit-phase class (65, 13, 126 — the signature "musical 1 =
committed bar line − 1 beat").

**Consequences (testable):**

- ±1-beat and ±½-beat rotations are first-class actions; the stored calibration records the
  rotations applied and the resulting anchor.
- Persistence, consistency, provenance, and trust follow FR-3 exactly (one calibration per
  track; the latest calibration wins).

#### FR-5: Interval Micro-Stretch

The owner can adjust the Effective Grid's bar interval by a small drift-scale factor.
Covers the rare tempo-drift case. No track in the current evidence set needs it (68's
interval hypothesis was killed by the two-timestamp pass), but the primitive is retained for
the drift-defect class.

**Consequences (testable):**

- The adjusted interval and anchor persist as the Grid Calibration Doc; all bar/beat
  positions re-derive from the new interval.
- `[ASSUMPTION: magnitude is bounded to a drift-scale range — a fine adjust, not a BPM
  replacement; the exact bound is set at architecture.]`

#### FR-6: Suggest affordance

The editor offers Suggest: candidate positions for the track, surfaced for A/B Audition or
one-tap application as a calibration. Realizes UJ-1, UJ-2.

**Consequences (testable):**

- The candidate set includes the groove-scan instrument's mass-gated candidate bars AND the
  track's steady-start bar-0 line — the position class the establishment rule structurally
  never re-picks (the 100/977 truth class).
- Suggest reads persisted candidates; it never triggers a new analysis pass at edit time.
  `[ASSUMPTION: candidates and the bar-0 line persist at capture time as an additive
  presence-gated sidecar doc; architecture confirms the persistence choice.]`
- A row without persisted candidates (including every row derived before this increment)
  shows the affordance disabled with clear microcopy — no silent empty state. Free placement
  (tapping any waveform position) is always available: Suggest is an accelerator, never the
  only path — the editor's ground truth is the owner's ear at any position.
- Applying a candidate is a normal Owner Grid Calibration (same document, same rules);
  auditioning one is a normal Audition (FR-9).
- Suggest proposes; the owner disposes — no auto-apply, the selected anchor stays the
  owner's choice.

### 4.3 Owner Cue Point

**Description:** The owner marks, per track, where transitions out of that track should
preferentially start — expressed as a position on the Effective Grid's bar lattice. The
scheduler consumes it as the **Preferred Transition Start**: when the track is the playing
(outgoing) side, the planner prefers anchoring the incoming blend at the cued position,
within AD-28's existing precedence order. Incoming-side cue semantics (deck start-in) are the
rejected post-MVP option (addendum §B).

**Functional Requirements:**

#### FR-7: Cue authoring + storage

The owner can set, adjust, and clear a per-track Owner Cue Point, snapped to the Effective
Grid's bar lattice. Realizes UJ-3.

**Consequences (testable):**

- The cue persists as a Cue Doc: the exact owner position (source-file frames at the 48 kHz
  anchor), its snapped bar/phrase reading on the Effective Grid, and the Owner-Authored
  Marker.
- Clearing removes the Cue Doc (absence = no preference); re-setting replaces it (one cue per
  track).
- The cue's bar/phrase reading is recomputed against the Effective Grid whenever the grid
  changes (calibration re-snap); the stored exact frame never silently moves.
- `[ASSUMPTION: the editor snaps a mid-bar authored position to the containing bar line; the
  exact frame is retained in the doc. Architecture confirms the snap rule.]`

#### FR-8: Preferred Transition Start in the AD-28 scheduler

When the playing track carries an Owner Cue Point, the scheduler treats the cued position as
the preferred Alignment Point candidate for the blend (the Audible Blend Start follows at
A − run-up by construction), within AD-28's existing precedence order. Realizes UJ-3.

**Consequences (testable):**

- The cue is honored when the envelope it anchors uses the full/extended duration
  (D = max(selected window, incoming run-up)) and completes at/before the Mix-Out Point
  ceiling — the ceiling stays hard; the Mix Window remains a default duration, never a floor.
- An early cue (earlier than the default pick) moves the whole envelope earlier at the same
  duration — the handoff completes earlier; it does not extend the envelope to the ceiling.
- Honoring the cue never forces genuine compression while an uncued full/extended fit exists:
  full/extended precedence stays intact, and the not-honored cue and its reason are recorded.
  `[ASSUMPTION: the owner prefers the safe default over an aggressive late cue;
  compression-honoring is deferred — Open Question 1.]`
- A cue anchoring no viable envelope — its start leaves less runway than the minimum-envelope
  floor requires before the Mix-Out Point ceiling, or sits past the ceiling — is not honored;
  default behavior applies; the not-honored cue and its reason are recorded.
- A track without a cue schedules exactly as today (FR-13).
- The cue affects transition timing only — the pick is unchanged (picker and no-repeat pool
  untouched).

### 4.4 Audition

**Description:** The owner verifies a candidate or a saved state by hearing it: the editor
loads the track onto a deck and plays from a chosen position, so what plays carries the
edited Effective Grid.

**Functional Requirements:**

#### FR-9: Audition — deck load & play

From the editor, the owner can audition a chosen position (editor cursor, Suggest Candidate,
cue, or anchor): the track loads fresh onto a deck carrying the current in-editor Effective
Grid (saved or unsaved) and plays from that position. Realizes UJ-1, UJ-2.

**Consequences (testable):**

- Audition runs through the normal engine path (deck load + transport + existing seek) — the
  edited Effective Grid is what plays; there is no separate preview pipeline.
- A track that is merely loaded and playing can be auditioned: the owner's explicit fresh
  load restarts that deck at the chosen position. While the track anchors an armed or
  in-flight mix cycle, Audition is unavailable with clear microcopy — a mid-transition deck's
  grid is never changed underneath it (Story 7.3 discipline).
- No new audio-path surface is created; existing load/transport/seek machinery is reused.

### 4.5 Persistence, Ownership & Integrity

**Description:** Owner documents are owner-authored truth: they persist per track, survive
re-derivation and restarts, and respect the live-set discipline so a calibration never
mutates a deck that is playing. Every scheduling decision they influence is recorded.

**Functional Requirements:**

#### FR-10: Ownership — never-overwritten + active-track discipline

Owner-authored documents follow the Never-Overwritten Rule and Story 7.3's live-set
discipline.

**Consequences (testable):**

- Edits flow as commands through the AD-3 command pipeline into the reducer — the editor is
  a pure projection of state and never a direct mutator (AD-3).
- Re-derivation, warm-up promotion, and re-analysis never overwrite or clear an
  owner-authored document; promotion of an owner-calibrated row updates engine documents
  only, and the Effective Grid remains the owner's.
- An edit saved while the track is active (loaded/committed/armed/in-flight capture) never
  mutates a live deck's grid underneath it; it applies from the track's next load; an armed
  or in-flight mix cycle is never re-planned mid-flight by an owner edit.

#### FR-11: Persistence & integrity

Owner documents persist per track across kill/restart and write transactionally.

**Consequences (testable):**

- One Grid Calibration Doc and one Cue Doc per track; the latest calibration wins; clearing
  removes.
- Writes are atomic and expected-row-guarded (the Story 7.3 pattern) and survive kill/restart
  (serialized per the sidecar document pattern, AD-12).

#### FR-12: MixPlan recording of owner-signal influence

The MixPlan records owner-signal influence on every schedule decision (AD-6). Realizes UJ-3.

**Consequences (testable):**

- When the playing track carries a cue, the MixPlan records whether it was honored and, if
  not, the reason.
- When the Effective Grid is owner-calibrated, the plan's grid provenance reflects the owner
  calibration.
- Plan replay/inspection shows the owner signals exactly as the engine saw them.

#### FR-13: Uncalibrated tracks unchanged

The engine treats a track with no owner documents exactly as it did before the editor.

**Consequences (testable):**

- No owner documents → scheduling, pick, no-repeat pool, and the AD-8 commit gate are
  identical to today — no behavior delta, no performance delta.
- The picker's eligible pool never depends on owner documents (ENH FR-8 precedent).
- Enabling the feature adds no work to the audio path for uncalibrated tracks.

## 5. Cross-Cutting NFRs (this increment)

- **NFR-A.** Identical behavior on Android (unfolded) and Windows (extends MVP NFR-1); the
  editor is one shared composeApp surface with platform-specific entry wiring only.
- **NFR-B.** Owner documents are additive, presence-gated sidecar documents on the versioned
  analysis row — no Analysis Version bump (AD-26, ENH NFR-D precedent); the sidecar schema
  stays stable; writes are control-thread-only (AD-9/AD-14/AD-26).
- **NFR-C.** BPM/key MP3 tag read/write behavior unchanged; owner edits are sidecar-only and
  never written to tags (ENH NFR-E precedent).
- **NFR-D.** The editor never blocks the audio path: a live set continues through editing
  with no stalls, underruns, or dead air; a live deck's grid never changes underneath it
  (Story 7.3 discipline; FR-10).
- **NFR-E.** UX-DR1–5 tokens throughout the editor; the UX-DR23 accessibility floor applies
  (labels with role + state; sensible focus order for a modal surface); microcopy follows
  UX-DR25's voice (driver-safe, DJ/set language, no emojis or exclamations).

## 6. Non-Goals (Explicit)

- **No detector or derivation rule changes.** CAP-1 routing (b) stands: the establishment
  rule is kept as-is; per-track classes are handled by Owner Grid Calibration. The parked
  candidate A/B round keeps diagnostic value only, outside the app — the editor supersedes it
  as the calibration instrument. No rule amendment is scoped here even if A/B diagnostics
  later justify one.
- **No phrase-map hand-editing.** The owner edits the grid and the cue; phrase labels and
  boundaries follow the Effective Grid automatically (re-derived or invalidated per FR-3).
  No label editing, no boundary dragging.
- **No deck start-in cue.** The rejected alternative (the incoming deck starts at the cue
  instead of file frame 0) is post-MVP — it breaks the frame-0 origin contract Story 7.4
  settled (addendum §B). `[NOTE FOR PM]` The deck start-in cue is the most likely next ask
  once cues prove useful — it composes naturally with the frame-0-origin follow-up already
  deferred from Story 7.4.
- **No silent preview path.** MVP Audition is deck load & play; a separate in-editor preview
  pipeline is post-MVP.
- **No folded-view hosting** (UX-DR19/20 — unfolded/desktop-first, like library picking).
- **No Android Auto changes.** The car projection is untouched; cue/calibration affect what
  it projects only through normal scheduling.
- **No loop-to-extend or beat-jump tooling** beyond the three primitives.
- **No library-wide automatic re-calibration.** Calibration is an explicit owner action per
  track; even the UJ-2 batch workflow is track-by-track.
- **No new live-deck controls.** The editor is an editing context, not a mixer control; no
  automation-glow semantics, no new knobs on the deck column.
- **No full production restart repair** (Story 7.4's boundary stands).

## 7. Increment Scope

### 7.1 In Scope

- Editor surface: the Editor Overlay + Waveform Overlay on the unfolded view of both
  targets, entered from the deck waveform area or a library row (FR-1, FR-2).
- Grid calibration: Bar-Index Nudge, Beat-Phase Rotate, Interval Micro-Stretch, and the
  Suggest affordance (FR-3–FR-6).
- Owner Cue Point: per-track authoring and the Preferred Transition Start in the AD-28
  scheduler (FR-7, FR-8).
- Audition: deck load & play from any editor position (FR-9).
- Integrity: Never-Overwritten ownership, active-track discipline, transactional
  persistence, MixPlan recording, and the uncalibrated-tracks-unchanged invariant
  (FR-10–FR-13).

### 7.2 Out of Scope for Increment

- Declined or deferred (§6 carries the reasons): deck start-in cue; silent preview; folded
  hosting; phrase-map editing; detector/derivation rule changes; the A/B round in-app;
  Android Auto changes; bulk calibration; loop/beat-jump tooling.

## 8. Success Metrics

**Primary**

- **SM-1**: The three diagnosed failure classes each receive an owner-verified correction
  through the editor (which-bar, meter/fit-phase, and the unresolved 68), and
  replayed/auditioned transitions on calibrated tracks land on the owner's ear-verified
  downbeat — the verbal listening protocol is retired as the calibration instrument.
  Validates FR-3–FR-6, FR-9.

**Secondary**

- **SM-2**: Cue honored totality — every transition whose playing track carries an owner cue
  that anchors a viable full/extended envelope starts at the cue, and every deviation is
  recorded with its reason in the MixPlan (FR-12's records). Validates FR-8, FR-12.
- **SM-3**: Zero editing-session casualties — no stalls, underruns, dead air, or live-grid
  mutations during calibration while a set runs. Validates FR-10, FR-11, NFR-D.

**Counter-metrics (do not optimize)**

- **SM-C1**: Uncalibrated-track behavior drift — do not "improve" uncalibrated tracks as a
  side effect; no-owner-document scheduling stays identical (FR-13). Counterbalances SM-1.
- **SM-C2**: Edit-time analysis cost — do not optimize calibration quality by re-running
  analysis per edit; Suggest reads persisted candidates (FR-6). Counterbalances SM-1.

## 9. Open Questions

1. **Late-cue compression**: honoring a late cue currently requires the full/extended
   envelope class; compression-honoring is deferred (assumption in FR-8). Does the owner want
   a "short blend from cue" mode later?
2. **Suggest candidate persistence**: RESOLVED by AD-29 (2026-11-11) — persisted at capture
   time as an additive fingerprint-stamped document (mass-gated candidates + the bar-0
   line); legacy rows show Suggest disabled until the next natural capture.
3. **Dependent-document consistency**: RESOLVED by AD-29 (2026-11-11) — the owner
   calibration re-bases the phrase map **geometrically** (boundaries = owner anchor +
   block·4·bar) in the same atomic write; no stored raw signals exist and none are needed
   (AD-26's raw-signals-not-persisted rule stands); the outro's Mix-Out Point survives
   re-basing unchanged.
4. **Cue anchoring detail**: RESOLVED by AD-29/AD-30 (2026-11-11) — the editor snaps a
   mid-bar cue to the containing bar line (exact frame retained); when the cued position is
   not itself a Phrase Boundary, the scheduler anchors A at the cue's OWN bar line
   (bar-lane class; the phrase-over-bar preference governs only the uncued default search).
5. **Fold-mid-edit behavior**: prompt-to-save/discard on fold with unsaved edits (spec'd in
   the 2026-11-10 UX spines; interaction detail during implementation).
6. **Micro-stretch bound**: RESOLVED by AD-29 (2026-11-11) — bounded to ±2% of the current
   bar interval; control granularity is the UX increment's.

## 10. Assumptions Index

- §4 FR-2 — fold-mid-edit prompts save/discard rather than silently discarding owner edits.
- §4 FR-3 — owner calibration keeps dependent documents consistent in the same atomic write;
  RESOLVED by AD-29 as a geometric re-base (no raw signals needed).
- §4 FR-5 — micro-stretch is bounded to a drift-scale magnitude; RESOLVED by AD-29 as ±2%.
- §4 FR-6 — scan candidates and the bar-0 line are persisted at capture time (additive
  document); RESOLVED by AD-29 (legacy rows show Suggest disabled).
- §4 FR-7 — a mid-bar cue snaps to the containing bar line; the exact frame is retained.
- §4 FR-8 — the cue is honored only within the full/extended envelope class;
  compression-honoring is deferred.
