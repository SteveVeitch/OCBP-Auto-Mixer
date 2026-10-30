# Addendum — OCBP Auto Mixer Analysis Enhancements

Depth that supports the PRD (`prd.md`) but belongs downstream (architecture, epics) or earned a
place without fitting the PRD body. Not requirements.

## A. Domain primer (source: user, 2026-10-18)

Verbatim domain framing supplied during Discovery. Terminology is folded into the PRD Glossary
(§3); this preserves the raw source and the DJ-software context.

### 1. Analysing beats & uneven intros — Beatgridding

Locating where the beats start and ensuring the digital timing lines up is **Beatgridding**
(setting the Beat Grid).

- **The Downbeat Marker:** the first beat of a bar (the "1") is the **Downbeat**. DJs manually drop
  a **Grid Marker** / **Downbeat Marker** here when the software miscalculates it.
- **Uneven / Off-Grid Intros:** when a track has an acoustic intro, ambient noise, or an uneven
  number of beats before the steady electronic rhythm, it is an **Off-Grid Intro** or **Anacrusis**
  (pickup beats). DJs use **Flexible Beatgridding** / **Time-Warping** to tell the software where
  the true, consistent mathematical bars begin.

### 2. Evaluating the exit — Outro Anatomy Assessment

Assessing the ending is analysing the **Track Anatomy** — specifically the **Mix-Out Point**. The
outgoing structure falls into three technical categories:

- **DJ-Friendly Outro (Extended Outro):** a structured, predictable ending (typically 16–32 bars)
  that strips down to basic percussion so another track can be beat-matched underneath it.
- **Musical Outro / Cold Outro:** a non-percussive ending — melody plays out, vocals fade, or the
  track abruptly stops ("cold stop") with no driving beat.
- **Uneven Outro ("Broken" Phrasing):** an outro not conforming to standard 8-bar blocks (e.g. a
  sudden 6- or 9-bar ending). DJs pre-program a **Loop** to extension-build a predictable grid
  before the song cuts out.

### 3. Monitoring energy progression — Phrase Analysis

Assessing how a track progresses structurally in energy is **Phrase Analysis**.

- Dance music is built in predictable blocks of 4/8/16/32 bars, known as **Phrases**.
- Industry-standard software (e.g. Pioneer DJ's **Rekordbox**) features automated Phrase Analysis:
  it maps the track into structural blocks by energy — **Intro, Up (build-up), Down (breakdown),
  Chorus/Drop, Outro**. Manually studying this is **Energy Analysis** / mapping the track's
  **Arrangement**.

## B. Deferred — manual deck-UI surface (backlog)

Explicitly deferred at Discovery. The DJ-practice framing ("DJs must manually drop a Grid Marker")
implies a possible manual editor; it is **not** in this increment. Captured so it is not lost:

- Beat-grid editor / manual **Grid Marker** placement.
- **Downbeat nudge** / half-/double-time correction.
- **Time-Warp** anchor editing for off-grid intros.
- Manual Outro / Mix-Out Point override.
- Manual Loop-to-extend for Uneven Outros.

Revisit condition: if the automatic Beat Grid proves unreliable on specific library items in real
use, or if hands-off mixing feels wrong for a track the engine mis-analyzes.

## C. Comparables (landscape)

Named by the user; useful prior art for the analysis approach (not requirements):

- **Pioneer DJ Rekordbox** — automated Phrase Analysis with Intro/Up/Down/Chorus(Drop)/Outro
  labels; quantised Beat Grid with manual grid-marker correction; beat/bar analysis feeding
  rekordbox's mix features.
- **Serato DJ** — Beat Grid with manual grid editing and "beat jump"/loop tooling; flexible grid
  handling.
- **Mixed In Key** — key + energy (energy-level) tagging used for harmonic and energy-aware set
  building.
- **Traktor** — auto grid + manual grid adjust; loop-based outro extension is standard DJ practice.

Common thread for architecture: automatic analysis with a confidence/quality notion, a manual
correction escape hatch (deferred here), and a stored per-track analysis cache (the Analysis
Sidecar, AD-9).

## D. MVP-origin mapping

These enhancements were already anticipated/deferred in the MVP artifacts:

- **MVP PRD FR-3.2** — "Detect bars and phrases; be aware of musical structure (intro, phrase,
  chorus, bridge) well enough that mixes begin at phrase starts and complete ahead of the coda" —
  this PRD is the deferred remainder.
- **MVP PRD FR-2.2** — "phrase markers as they are discovered" on the progress line — remains
  **out of scope** here (no deck-UI change; that is a UI feature, not engine-facing).
- **Architecture AD-8/AD-9/AD-10** — deferred/lazy analysis, analysis-versioned sidecar, MVP
  analysis scope limited to BPM + key + beat grid + bar-phase with phrase/structure detection
  explicitly deferred to this lane.
- **Architecture Deferred table** — "Phrase/structure detection (FR-3.2 remainder)" row; this
  increment is where that lane ships.
