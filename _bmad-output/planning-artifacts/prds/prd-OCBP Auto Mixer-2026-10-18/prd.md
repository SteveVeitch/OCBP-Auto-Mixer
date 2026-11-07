---
title: OCBP Auto Mixer — Analysis Enhancements PRD
status: final
created: 2026-10-18
updated: 2026-10-31
---

# PRD: OCBP Auto Mixer — Analysis Enhancements

## 0. Document Purpose

This PRD covers one post-MVP enhancement increment for OCBP Auto Mixer: three analysis-lane
capabilities (**Beatgridding**, **Outro Anatomy**, **Phrase Analysis**) and the **AUTO MIX
integration** that consumes them. It builds on, and does not restate, the MVP PRD
(`planning-artifacts/prds/prd-OCBP Auto Mixer-2026-08-13/`) and the frozen architecture spine
(`planning-artifacts/architecture/architecture-OCBP Auto Mixer-2026-08-13/ARCHITECTURE-SPINE.md`,
AD-8/AD-9/AD-10). §3 Glossary is the authoritative vocabulary; features are grouped in §4 with
FRs nested. FR IDs are local to this PRD and map back to the MVP PRD's deferred items — the
`FR-3.2` structure remainder (phrase/structure detection) and the `FR-2.2` "phrase markers"
portion. Downstream (`bmad-architecture`, `bmad-create-epics-and-stories`) reconciles these IDs
into the product series. Inline `[ASSUMPTION]` tags are indexed in §10. Depth that belongs
downstream — the raw domain primer, the manual-editing backlog, comparables — lives in
`addendum.md`.

**Live-mix correction (approved 2026-10-31):** `sprint-change-proposal-2026-10-31.md`
separates an earlier audible intro-blend start from the phrase/bar Alignment Point and safe
Blend End, prefers full/extended windows before compression, and adds truthful passive timing
projection. It adds no manual control, detector/tag change or full restart-restoration scope.

## 1. Vision

The MVP auto-DJ mixes by BPM + harmonic key and a time-in-track heuristic, and it assumes the beat
grid is trustworthy and that a track's ending is a clean, predictable block. Real Drum & Bass
libraries break both assumptions. Tracks open with acoustic or ambient intros before the steady
rhythm starts; tracks end "cold" (melody out, no driving beat), or with a broken 6- or 9-bar
sequence that never lands on a clean boundary. Today the engine has no way to see any of that, so
the rough edges — a blend that drifts because the grid locked to the wrong beat, a transition that
keeps running after the outgoing beat has already dropped out — are exactly the "jarring edit"
the MVP was meant to eliminate.

This increment gives the engine **structure awareness**. It learns each track's true beat grid
(including where the *real* first bar is, past an off-grid intro), maps the track's arrangement into
labelled phrases, and classifies how the track *ends* — locating the point at which it should be
exited. The engine then mixes on that structure: the incoming intro becomes audible gradually,
its steady downbeat aligns at an outgoing phrase/bar point, and the blend completes by the
outgoing track's mix-out point. The result is a hands-free set that stays
musical on a messy real library, without the user touching anything.

Everything here is **engine-facing**. The user picks the music; the engine uses the new signals
automatically. There is no new manual control and no AUTO MIX mode change in this increment.

## 2. Target User

### 2.1 Jobs To Be Done

- Load a folder of DnB, hit play, and leave it running for an hour without touching it.
- Have the set stay in time even when the library has tracks that open off-grid (acoustic, ambient,
  spoken, uneven pickup beats).
- Never hear a blend keep running over a track that has already ended, and never hear an awkward
  cut when an outgoing track ends "cold" or on a broken bar count.
- Trust that these improvements cost nothing at play time — no stalls, no waiting, no skipped
  tracks.

### 2.2 Key User Journeys

Steve is the builder and the user.

- **UJ-1.** *Steve mixes in an off-grid-intro track and it lands in time.* Steve's next pick opens
  with 20 seconds of ambient pads before the drums; the engine's grid latches onto the steady
  rhythm, so the blend is in time even though the track begins off-grid.
- **UJ-2.** *Steve's set exits a cold outro cleanly.* The outgoing track's outro has no beat; the
  engine completes the transition at the located mix-out point, before the melody plays out — no
  awkward overlap with a beatless ending.
- **UJ-3.** *Steve leaves a one-hour set running.* Incoming steady beats align at phrase boundaries
  inside safe audible blends; intros are not withheld until that line, and the set reads as
  intentional without a routine short handoff or trainwreck.

## 3. Glossary

Downstream workflows use these terms exactly; FRs, UJs and SMs use them verbatim.

- **Beat** — one pulse of the steady rhythm; the grid's atomic unit.
- **Bar** — a group of beats (4 in the DnB library this targets).
- **Downbeat** — the first beat of a bar (the "1"). A **Grid Marker** marks the Downbeat where a
  grid begins.
- **Beat Grid** — the per-track lattice of beat positions derived from a true Downbeat anchor at a
  measured tempo. The engine schedules bar/beat/phase against the Beat Grid (MVP; AD-10/AD-20).
- **Off-Grid Intro / Anacrusis** — a track opening with an acoustic intro, ambient noise, or an
  uneven/pickup count of beats before the steady electronic rhythm begins.
- **Flexible Beatgridding / Time-Warping** — a grid that is not assumed to start at file position
  zero and can accommodate a non-steady opening; the engine resolves the first true Downbeat rather
  than assuming it.
- **Phrase** — a structural block of bars (4/8/16/32 in this library). A **Phrase Boundary** is the
  start of a Phrase.
- **Phrase Analysis** — automatic mapping of a track's arrangement into labelled Phrase blocks.
- **Phrase Label** — one of **Intro**, **Up** (build-up), **Down** (breakdown), **Drop** (chorus),
  **Outro**.
- **Arrangement** — the ordered sequence of Phrase blocks across a track (a.k.a. Energy Analysis).
- **Outro Anatomy** — the engine's classification of how a track *ends* (see the three Outro types
  below) and the location of its Mix-Out Point.
- **Mix-Out Point** — the position in an outgoing track at which a transition should be complete;
  the engine never keeps a blend running past it into a beatless or broken ending.
- **DJ-Friendly Outro / Extended Outro** — a structured, predictable ending (typically 16–32 bars)
  that strips down to percussion precisely so another track can be beat-matched underneath it.
- **Musical Outro / Cold Outro** — a non-percussive ending where the melody plays out, vocals fade,
  or the track stops abruptly without a driving beat.
- **Uneven Outro / Broken Phrasing** — an ending that does not conform to standard 8-bar blocks
  (e.g. a 6- or 9-bar sequence).
- **Audible Blend Start** — the point at which available incoming intro content begins blending
  through a rising gain/EQ envelope; it may precede the Alignment Point.
- **Alignment Point** — the incoming first steady downbeat aligned to a Phrase Boundary of the
  playing pattern, or the bar-phase fallback when a usable Phrase map is absent.
- **Blend End** — the outgoing handoff/silence point; at/before safe outgoing exit and no earlier
  than the incoming steady beat whenever jointly feasible.
- **Mix Window** — the live-adjustable intended total audible envelope duration (16/32/64 bars;
  default 16), including run-up. It extends only when run-up exceeds it; no extra selected window
  afterward or unrequested post-beat minimum is implied.
- **Phrase-Aligned Transition** — an audible blend whose Alignment Point is snapped to an
  outgoing Phrase Boundary and whose Blend End meets the safe Mix-Out ceiling. Its earlier
  Audible Blend Start need not coincide with that phrase boundary.
- **Mix Plan** — the recorded, replayable decision artifact for each mix cycle (MVP; AD-6).
- **Analysis Lane** — the background analysis pipeline (`Analyzer`, AD-8) that produces per-track
  analysis without blocking the UI, a load, or a live mix.
- **Analysis Sidecar** — the analysis-versioned local store holding derived per-track data
  (MVP; AD-9).
- **Analysis Version** — the version stamp on sidecar data; a bump invalidates and recomputes stale
  entries. Reserved for detector raw-signal-semantics changes: this increment adds its fields
  **additively** (presence-gated) and bumps no version.

## 4. Features

### 4.1 Beatgridding

**Description:** The Analysis Lane produces a real per-track Beat Grid instead of the MVP's
BPM-downsampled fallback: it resolves a true Downbeat and a consistent beat lattice, and it latches
onto the steady rhythm so an Off-Grid Intro does not drag the grid away from the true Downbeat. When the
grid's confidence is low, the engine ignores it and uses the existing MVP heuristic rather than
refusing the track. Realizes UJ-1.

**Functional Requirements:**

#### FR-1: Per-track Beat Grid

The engine produces a Beat Grid (true Downbeat anchor + measured tempo) per track and stores it in
the Analysis Sidecar under the current Analysis Version; a grid whose confidence is too low is not
used. Realizes UJ-1.

**Consequences (testable):**
- Every analyzed track has a persisted Beat Grid (or an explicit low-confidence marker) in the
  sidecar; no track is left silently un-gridded.
- When a grid is present and confident, the engine's bar/beat/phase math uses it in place of the
  MVP BPM-downsampled fallback.
- When a grid is absent or low-confidence, the engine's schedule behaves exactly as the MVP
  heuristic does today (no stall, no refusal).
- Producing a Beat Grid never blocks the UI, a track load, or a live mix (Analysis Lane).

#### FR-2: Off-Grid Intro handling

The Beat Grid latches onto the steady rhythm; a track's Off-Grid Intro (acoustic/ambient opening or
uneven pickup beats) is not treated as the first bar, and the true Downbeat is resolved. Realizes
UJ-1.

**Consequences (testable):**
- For a track with a pickup/anacrusis intro, bar-1 (Downbeat) resolves to the first beat of the
  steady grid, not to file position zero.
- A transition scheduled against a track with an Off-Grid Intro still lands in time (the incoming
  deck's phase is anchored to the true Downbeat).

### 4.2 Outro Anatomy

**Description:** The engine classifies how a track ends — DJ-Friendly, Musical/Cold, or Uneven — and
locates a Mix-Out Point at which an outgoing transition should be complete. Uneven outros resolve to
the nearest viable Phrase Boundary; the engine does not loop to extend an outro in this increment.
Realizes UJ-2.

**Functional Requirements:**

#### FR-3: Outro classification + Mix-Out Point

The engine classifies the ending of each track as a DJ-Friendly, Musical/Cold, or Uneven Outro and
records a Mix-Out Point in the sidecar. Realizes UJ-2.

**Consequences (testable):**
- Every analyzed track carries an Outro classification and a Mix-Out Point position.
- A DJ-Friendly Outro's Mix-Out Point sits at the start of its stripped ending block; a
  Musical/Cold Outro's sits before the beat drops out; an Uneven Outro's sits at the nearest viable
  Phrase Boundary.
- No DJ-style loop-to-extend is applied to Uneven outros in this increment.

**Out of Scope:**
- Automatically looping an Uneven Outro to build a predictable extension before exit (deferred).

### 4.3 Phrase Analysis

**Description:** The engine maps a track's arrangement into labelled Phrase blocks (Intro / Up /
Down / Drop / Outro) at 4/8/16/32-bar granularity and stores the map in the sidecar, giving the
scheduler phrase boundaries to align to. Realizes UJ-3.

**Functional Requirements:**

#### FR-4: Arrangement map

The engine produces a Phrase map — ordered Phrase Labels with boundaries — per track and stores it
in the sidecar. Realizes UJ-3.

**Consequences (testable):**
- Every analyzed track carries a Phrase map whose boundaries fall on bar lines of its Beat Grid.
- The map exposes, at minimum, phrase boundaries usable as transition start points and an Outro
  block usable to bound a transition.
- An un-analyzed track has no Phrase map and is scheduled via the MVP fallback (FR-8).

### 4.4 AUTO MIX Integration

**Description:** The auto-mix engine consumes the three signals above with no user action and no
control-mode change: it makes incoming run-up audible, aligns its steady beat to the playing pattern,
and completes the full/extended audible window by the outgoing Mix-Out Point when feasible.
Genuine impossible-runway shortening is recorded rather than implied to fulfil the selected window. When the new signals are
missing, it degrades to the MVP heuristic. Realizes UJ-2, UJ-3.

**Functional Requirements:**

#### FR-5: Phrase-aligned steady beat within an audible blend

The engine aligns the incoming first steady downbeat at an outgoing Phrase Boundary or bar-phase
fallback, while the incoming intro can already be audible from an earlier blend start. The one
scheduler uses both tracks' grids and available outgoing structure/runway. Realizes UJ-3.

**Consequences (testable):**
- A committed blend records distinct audible start, steady-beat Alignment Point and end; the
  Alignment Point corresponds to an outgoing Phrase Boundary when a usable map exists.
- The selected 16/32/64 bars govern the intended total audible duration including run-up; extend
  when run-up is longer, and prefer earlier full/extended phrase/bar fits before compression.
- Gain and pattern-dependent EQ span the audible blend; the whole intro is not held at zero gain.
- Passive markers reflect actual committed start/alignment/end, with estimates distinguished and
  stale projections cleared. The owner-removed persistent countdown is not reintroduced.

#### FR-6: Mix-Out Point exit

The engine completes the outgoing transition at/before the outgoing track's Mix-Out Point. Realizes
UJ-2.

**Consequences (testable):**
- The outgoing deck's envelope reaches silence at or before the Mix-Out Point; no blend runs into a
  beatless or broken ending.
- For an Uneven Outro, the transition completes by its safe Mix-Out Point. When constraints are
  already impossible, a shortened/missed-alignment/late-ceiling outcome is recorded explicitly;
  no new minimum fade pretends to create runway beyond the ceiling.

#### FR-7: Graceful degradation

When a track lacks the new analysis at mix time, the engine falls back to the MVP behaviour (BPM +
harmonic pick, Beat Grid fallback, time-in-track window) rather than stalling or skipping.
Realizes UJ-1, UJ-3.

**Consequences (testable):**
- A track with no Beat Grid / Phrase map / Outro classification is still mixed using the MVP
  heuristic.
- The bounded-wait-for-analysis commit behaviour (AD-8) is unchanged; absence of the new analysis
  never produces dead air.
- The picker's eligible pool is not shrunken by the new analysis (a track is never excluded merely
  because its new analysis is absent).

#### FR-8: Picker unchanged

The picker's scoring stays harmonic-key + BPM driven (MVP FR-3.3); the new signals affect
transition timing/exit only, never the pick.

**Consequences (testable):**
- Test/observation shows the chosen next track is identical to the MVP picker's choice for the same
  pool and playing track.
- New analysis influences when/how a committed track is blended in, not which track is chosen.

## 5. Cross-Cutting NFRs (this increment)

- **NFR-A.** All three analyses run in the Analysis Lane and never block the UI, a load, or a live
  mix (extends AD-8).
- **NFR-B.** Behaviour is identical on Android and Windows (extends MVP NFR-1).
- **NFR-C.** Per-track analysis stays bounded in time so the bounded-wait-for-analysis commit
  (AD-8) remains viable. `[ASSUMPTION: target is a few seconds per track on the Fold7; exact budget
  set at architecture.]`
- **NFR-D.** New analysis data lives in the Analysis Sidecar as **additive, presence-gated
  fields** — there is **no Analysis Version bump** for this increment (a pre-increment row's
  bpm/key/grid is still correct; only the new fields are missing), and the sidecar schema stays
  stable (extends AD-9). The Analysis Version is reserved for detector raw-signal-semantics
  changes. (Reconciled to the architecture spine's AD-26, 2026-10-18.)
- **NFR-E.** BPM/key MP3 tag read/write behaviour is unchanged; the new data is not written to
  tags.

## 6. Non-Goals (Explicit)

- **No manual grid editing.** No beat-grid editor, Grid Marker drop, or downbeat-nudge UI. Correcting
  a miscalculated grid by hand is deferred to backlog.
- **No loop-to-extend** of Uneven Outros in this increment.
- **No energy-reactive / drop-avoidance mixing** — the engine does not avoid mixing during a Drop,
  nor react to the Up/Down energy curve beyond using boundaries.
- **No picker scoring change** — picking stays harmonic-key + BPM (FR-8).
- **No YT Music companion work** (MVP FR-5.1–5.3 remain deferred).
- **No change to manual (non-auto) mixing** — this increment only changes what the auto-mix engine
  does.
- **No AUTO MIX control-mode change** — the new signals are consumed automatically.

## 7. Increment Scope

### 7.1 In Scope

- Beatgridding: per-track Beat Grid + Downbeat anchor + Off-Grid Intro handling (FR-1, FR-2).
- Outro Anatomy: ending classification + Mix-Out Point location (FR-3).
- Phrase Analysis: labelled arrangement map (FR-4).
- AUTO MIX integration: audible run-up, phrase-aligned steady beat, safe full/extended or honestly
  shortened window, committed passive timing projection, graceful degradation and unchanged picker
  (FR-5–FR-8; approved live follow-up 2026-10-31).
- Analysis Lane + Analysis Sidecar extensions and versioning (NFR-A, NFR-D).

### 7.2 Out of Scope for Increment

- Manual grid editing / downbeat nudge — deferred to backlog (see `addendum.md`).
- Loop-to-extend for Uneven Outros — deferred (candidate next increment).
- Drop-avoidance / energy-reactive timing — deferred.
- `[NOTE FOR PM]` The manual grid-editor is the most likely "next ask" once grids are trusted;
  revisit if the automatic grid proves unreliable on specific library items.

## 8. Success Metrics

**Primary**

- **SM-1**: Across a 45-minute hands-free DnB set that includes tracks with acoustic/off-grid
  intros and cold/uneven outros, there are **zero trainwrecks and no audible mid-phrase cuts**.
  Validates FR-1–FR-8.

**Secondary**

- **SM-2**: Fraction of feasible committed blends whose Alignment Point lands on a Phrase Boundary
  of the outgoing track is high (measurable from separately named Mix Plan timing records).
  Audible Blend Start is not silently substituted for that alignment metric. Validates FR-4, FR-5.

**Counter-metrics (do not optimize)**

- **SM-C1**: Per-track analysis wall-clock — do not optimize for ever-more-perfect grids at
  unbounded compute cost; it must stay bounded enough to keep the bounded-wait commit viable.
  Counterbalances SM-1.
- **SM-C2**: Size of the eligible picker pool — do not reach SM-1 by shrinking the pool to only
  "easy" tracks; the picker's behaviour is unchanged (FR-8). Counterbalances SM-1.

## 9. Open Questions

1. How is grid confidence measured, and what threshold falls back to the MVP heuristic?
2. Which Phrase Labels are actually needed by the engine this increment (all five, or just
   Intro/Outro + boundaries)?
3. Which algorithm/library provides Beat Grid + Phrase detection on both targets? (AD-10 already
   defers the pin to a build spike at the analysis story.)
4. Do Up/Down/Drop labels influence anything beyond boundaries (currently non-goal)?
5. Exact Analysis Sidecar schema additions. (No new Analysis Version number — the increment adds
   fields additively; resolved against the architecture spine's AD-26, 2026-10-18.)

## 10. Assumptions Index

- §5 NFR-C — analysis budget is "a few seconds per track on the Fold7"; exact value set at
  architecture.
