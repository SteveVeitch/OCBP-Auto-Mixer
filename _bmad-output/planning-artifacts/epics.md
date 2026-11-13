---
status: final
stepsCompleted:
  - step-01-validate-prerequisites
  - step-02-design-epics
  - step-03-create-stories
  - step-04-final-validation
inputDocuments:
  - planning-artifacts/prds/prd-OCBP Auto Mixer-2026-08-13/prd.md
  - planning-artifacts/prds/prd-OCBP Auto Mixer-2026-08-13/addendum.md
  - planning-artifacts/architecture/architecture-OCBP Auto Mixer-2026-08-13/ARCHITECTURE-SPINE.md
  - planning-artifacts/ux-designs/ux-OCBP Auto Mixer-2026-08-13/DESIGN.md
  - planning-artifacts/ux-designs/ux-OCBP Auto Mixer-2026-08-13/EXPERIENCE.md
  - planning-artifacts/prds/prd-OCBP Auto Mixer-2026-10-18/prd.md
  - planning-artifacts/prds/prd-OCBP Auto Mixer-2026-10-18/addendum.md
  - planning-artifacts/sprint-change-proposal-2026-10-31.md
  - planning-artifacts/prds/prd-OCBP Auto Mixer-2026-11-10/prd.md
  - planning-artifacts/prds/prd-OCBP Auto Mixer-2026-11-10/addendum.md
  - planning-artifacts/ux-designs/ux-OCBP Auto Mixer-2026-11-10/DESIGN.md
  - planning-artifacts/ux-designs/ux-OCBP Auto Mixer-2026-11-10/EXPERIENCE.md
---

# OCBP Auto Mixer - Epic Breakdown

## Overview

This document provides the complete epic and story breakdown for OCBP Auto Mixer, decomposing the requirements from the PRD, UX Design if it exists, and Architecture requirements into implementable stories.

## Requirements Inventory

### Functional Requirements

- **FR-1.1** Browse a local audio library (MP3 and other files the app decodes).
- **FR-1.2** Dynamic filtering by existing MP3 tags: **Genre, Artist, Album, Year**.
- **FR-1.3** An "include all" (ignore filter) mode.
- **FR-1.4** On track load: read the BPM/key MP3 tag if present; otherwise detect from audio; persist the result back into the tag for reuse.
- **FR-2.1** Two decks. Unfolded Fold7 and Windows show both decks side-by-side; the folded Fold7 (landscape) focuses on one deck with smaller but finger-pressable controls.
- **FR-2.2** Each deck shows a fixed-size progress line filling left→right as the track plays (line end = track end), current/total time, and phrase markers as they are discovered.
- **FR-2.3** Per-deck 3-band EQ (bass/mid/treble) plus master volume. Both user and automation can move the EQ; whoever moves it, the control surface reflects the result.
- **FR-2.4** Crossfader: visible by default on the unfolded view. On the folded view it slides offscreen when idle; swipe up from the bottom of the mixer recalls it; it hides again after a generous delay.
- **FR-2.5** Tempo control per deck: auto-lock to the playing BPM; CDJ-style slider; speed-bump buttons (small, reflected on the slider); jog buttons (faster/slower, phase only — playback BPM unchanged).
- **FR-3.1** Detect BPM and establish a beat grid per track.
- **FR-3.2** Detect bars and phrases; align the incoming steady downbeat to the playing pattern's phrase/bar boundary while allowing an earlier audible intro blend, and complete ahead of the outgoing coda.
- **FR-3.3** Next-track selection: within DJ-standard BPM tolerance (≈±8–10%); prefer harmonically compatible keys per the Camelot Harmonic Wheel (same key, ±1 number same letter, or same number opposite letter); fall back to BPM + no-repeat when no harmonic candidate fits.
- **FR-3.4** Distinguish Audible Blend Start, steady-beat Alignment Point and Blend End. Incoming intro content is mixed gradually before its aligned first steady downbeat; gain/EQ follow incoming low → near parity → outgoing fade.
- **FR-3.5** Mix window: 16 bars (~22s at 174 BPM) default; 16/32/64 controls affect upcoming transitions. It is intended total audible duration including run-up, safely extending when run-up exceeds it. Earlier full/extended fits precede genuine shortening; no extra selected window afterward or unrequested post-beat minimum.
- **FR-3.6** Override support: skip the engine's pick (next-best chosen) or force a specific track to play now.
- **FR-4.1** The auto-DJ runs continuously, alternating decks without dead air.
- **FR-4.2** The mix session (deck state, queue, filters) persists across app kill/restart.
- **FR-4.3** Android Auto: the app registers as a media app and appears as an icon in the car's media launcher, like YT Music's own icon; the set can be started/stopped hands-free from the car screen.
- **FR-5.1** A small YT panel inside the deck area acts as a "third deck" on the Fold7, controlling the installed YT Music app via an accessibility bridge (play/pause/skip, read now-playing). *(DEFERRED post-MVP per Architecture)*
- **FR-5.2** Handoff: when a YT track finishes, the auto-DJ starts a proper mixed set from local files. *(DEFERRED post-MVP per Architecture)*
- **FR-5.3** Windows companion is parity + non-blocking only: it never fights YT Music in the browser and performs no audio manipulation of YT output. *(DEFERRED post-MVP per Architecture)*

### NonFunctional Requirements

- **NFR-1** Functional parity between Android (Fold7) and Windows 11 at all times.
- **NFR-2** Fold7 folded/unfolded states are first-class: two-deck view when unfolded; usable single-deck, landscape, finger-driven controls when folded.
- **NFR-3** Analysis is on-load with caching: BPM/key detection writes to the MP3 tag so repeat loads are instant; library scale target starts at hundreds of files and is designed to scale up.
- **NFR-4** In Android Auto, the mix session continues during background/standby.

### Additional Requirements

Extracted from the Architecture spine (24 ADs). These are implementation-affecting requirements beyond the FR/NFR lists.

**Starter/greenfield (impacts Epic 1 Story 1):** Greenfield KMP project — no starter template is specified; the Structural Seed mandates the module layout `composeApp` / `sharedCore` / `platformAudio` from the first commit.

**Build substrate:**
- AD-1: One Kotlin Multiplatform + Compose Multiplatform codebase (Kotlin 2.4.10, Compose Multiplatform 1.11.1); native interop only at the audio-sink, decoder, and analysis-DSP boundaries.
- AD-18: Module split is a hard rule — `composeApp` (shared UI, reads state + emits commands), `sharedCore` (pure zero-platform decision core), `platformAudio` (thin real-time sinks + decoders). No module reaches across its level.
- AD-11: One shared SQLDelight schema (tracks, tags, phrase points, analysis version, pool/no-repeat state) compiled for Android + Desktop; filtering is plain SQL.
- AD-12: All persistence via kotlinx.serialization (session save/restore, cross-process boundaries).
- AD-24: Android target minSdk 23; media foreground service (type `mediaPlayback`; `FOREGROUND_SERVICE_MEDIA_PLAYBACK` API 34+, `POST_NOTIFICATIONS` API 13+); no server infrastructure — all state is SQLite + local files; CI/signing/crash-reporting DEFERRED.

**Engine/decision core:**
- AD-2: Hybrid engine — pure deterministic decision core on the control thread + pull-based render graph on the audio callback; the callback reads state and interpolates committed frame targets only, never originates a target.
- AD-3: Single authoritative MixerState; all user input + automation emit commands into one pipeline; one reducer applies them; UI is a pure projection (true-state bidirectional controls hold by construction).
- AD-4: User input wins over automation per control, each with its own resume timer; after 3s of no user adjustment, automation re-engages and ramps from the current setting (never an instant jump); jog is phase-only and never aborts BPM-lock/tempo automation; resume arrival time is invariant (ramp re-anchors onto the original musical schedule).
- AD-6: MixPlan is a first-class artifact — each mix cycle records its decision inputs (candidate pool → filter no-repeat/pool → score harmonic+BPM → choose best → commit); inspectable, serializable, replayable, persisted.
- AD-7: Hands-free survival wins — when no good match, soften stepwise (widen BPM + key tolerance), pick the least-bad candidate; the current track is never the fallback.
- AD-8: Deferred/lazy analysis — library load never blocks; analysis runs in a background worker on first mix encounter of an untagged/under-analyzed track; **commit requires analysis** (picker only commits analyzed candidates; waits bounded for nearest completing analysis, surfacing a loading state).
- AD-9: Analysis writes BPM/key to the MP3 tag (via **jaudiotagger**, JVM — works on Android ART + desktop JVM) and derived data (phrase boundaries, waveform overview, analysis version) to a local **analysis-versioned sidecar**; only the control thread touches the sidecar.
- AD-10: MVP analysis scope = BPM + key + beat grid + bar-phase only; phrase/structure detection ships post-MVP behind the stable versioned sidecar interface; key + beat-grid algorithm/library is **pinned at the analysis story via a build spike**; defined degradation path (key from tag when present; Camelot-unchecked BPM-only fallback; beat grid from BPM-downsampled grid).
- AD-20: Master frame clock owns all timing — monotonic frame counter advanced by the audio callback; the core schedules every transition/bar/ramp as frame-position targets; never wall-clock; control thread publishes event-driven, never on a polling cadence.
- AD-21: Per-deck gain node (between EQ and mixer) owns the transition envelope; the crossfader is a separate user-visible control; the user-facing mix controls remain per-deck 3-band EQ, master volume, crossfader, tempo/jog — no new per-deck gain knob in the PRD.

**Persistence/session:**
- AD-5: Session persistence unit = MixerState + MixPlan timeline + frame-accurate progress + per-control automation-engaged flags; **epoch re-anchor** — progress persisted as time-in-current-track + mix-timeline position (not absolute frame count); on restore the clock resets to frame 0 and the position maps back onto the fresh timeline (mid-transition restore resumes at the same musical point).
- AD-12: (see build substrate) kotlinx.serialization for all persistence.

**Audio path:**
- AD-13: Platform decode (Android MediaCodec/MediaExtractor; desktop per AD-23) runs on the control/IO side, feeding per-deck decode ring buffers ahead of the callback; the callback never decodes/calls platform APIs; decode-ahead also feeds the analysis lane; **underrun policy** = emit silence while the clock keeps advancing (no replan, no hold) + log; format support = what the port decodes; no bundled ffmpeg in MVP.
- AD-14: Single lock-free audio thread — never blocks, allocates, calls platform APIs, or touches stores; control flows via lock-free ring buffer / atomic MixerState snapshot; mid-mix re-analysis arrives only as a new snapshot.
- AD-15: 48 kHz output anchor + fixed-buffer strategy (Oboe low-latency Android, fixed buffer Windows); device-adaptive latency tuning DEFERRED.
- AD-16: SoundTouch per-deck time-stretch/pitch (LGPL) + BPM estimation in the analysis lane; ~100 ms processing latency is a fixed pipeline constant the master clock schedules around.
- AD-23: Desktop decode = JavaSound + JLayer (mp3 + wav); desktop format parity with Android declared as mp3 + wav in MVP; **"decodable on this target" is a pool predicate** — a track enters the pickable pool only if the running target's decode port accepts it; FLAC-on-desktop DEFERRED.

**Android/platform:**
- AD-17: Android Auto = Media3 `MediaSessionService` adapter projecting the same MixerState (now-playing, play/pause, skip) through the same command pipeline — no second engine/state; AA skip = "advance now" (same command as phone skip); mid-transition skip aborts the envelope and re-picks at the next bar boundary.
- AD-19: Folded/unfolded are shared first-class view states on both targets — Fold7 trigger = physical fold + landscape; Windows = both selectable, folded auto-selects landscape; full UI/UX lives on Windows as the primary test surface.
- AD-22: Library ingest via folder grant — Android SAF folder picker (persistable URI permission via `takePersistableUriPermission`), Windows folder/file dialog; ingest port yields audio file URIs; metadata layer owns URI→row mapping (content:// resolved on demand via ContentResolver — not plain local files); dead/revoked URI at restore flagged for re-grant, never silently dropped; removed files tombstoned at next ingest/open; full re-scan DEFERRED.

**Stack/build notes:**
- Stack pinned per spine (Kotlin 2.4.10, CMP 1.11.1, SQLDelight 2.3.2, Oboe 1.10.0, SoundTouch 2.4.1); kotlinx.serialization 1.11.0 runtime ships on Kotlin 2.3.20 while the compiler plugin follows Kotlin 2.4.10 — **pin the runtime that ships with 2.4.10 at first build** (lockstep verification spike).
- Media3 and JLayer are intentional floating pins (latest stable at build time).

**Deferred (from Architecture Deferred table):** YT Music companion (FR-5.1–5.3); phrase/structure detection (FR-3.2 remainder + FR-2.2 phrase markers); device-adaptive latency tuning; bundled-ffmpeg full format coverage; full library re-scan/file-watch; FLAC on Windows desktop; CI pipeline, code signing, crash reporting.

<!-- "Fine mix-window tuning beyond 8 bars" resolved 2026-09-01 (sprint-change-proposal-2026-09-01.md): range widened to 16/32/64 bars, default 16 — see FR-3.5 and Story 3.4 below. -->

### UX Design Requirements

Extracted from the UX spine pair (`DESIGN.md` + `EXPERIENCE.md`), `status: final`.

**Design tokens:**
- **UX-DR1** Implement the named color token system (13 tokens): `surface-base #0E0F12`, `surface-raised #17191E`, `ink-primary #F2F0EB`, `ink-secondary #8A8F98`, `ink-disabled #4A4E55`, `accent-brand #FF2E63`, `accent-active #00E5A0`, `border-hairline #23262D`, `control-track #20242B`, `control-tick #3A3F47`, `control-cap #E8E6DF`, `warning #FFB020`, `failure #FF5A5F`. Dark-only (no light fallback in MVP); referenced by name in every screen (no hardcoded hex) so a future theme can hook in.
- **UX-DR2** Implement the spacing token scale `spacing.1–6` (4/8/12/16/24/32 px) and apply it exactly per DESIGN.md Layout & Spacing (margins 16, fader-cluster gaps 4, control gaps 8, deck→transport 16, major surfaces 24).
- **UX-DR3** Implement the three typography roles: `display` (tabular numerals so BPM/time readouts never shift width), `control-label`, `meta`; platform-native type on both targets.
- **UX-DR4** Implement the shape token scale: `sm` 6px / `md` 12px / `lg` 16px / `full`; applied per component (chips/rows sm, deck frames/transport md, folded deck container lg, fader caps + jog ring full).
- **UX-DR5** Elevation & Depth: flat tonal layering only — `surface-raised` distinguishes panels; no drop shadows; the only "light source" is the automation glow (never chrome).

**Components (all 13 — each a story-sized work item):**
- **UX-DR6** `deck-column` — full-height vertical deck strip on `surface-base`; holds EQ, tempo, jog, progress, sync indicator; two on unfolded, one on folded.
- **UX-DR7** `eq-fader` — vertical 3-band (bass/mid/treble) per deck on `control-track` with `control-cap`; wears `automation-glow` when the engine drives it; user touch aborts that band's automation, 3s re-engage ramps from current value (AD-4).
- **UX-DR8** `tempo-slider` — CDJ-style slider with tick scale; must reflect speed-bump values (bump and slider never disagree).
- **UX-DR9** `speed-bump` — 40px round ± buttons beside the tempo slider; `surface-raised` idle / `accent-brand` pressed; labeled small delta (−0.1/+0.1); the slider reflects the bumped value.
- **UX-DR10** `master-volume` — vertical fader right of the bottom bar; **user-only — automation never writes master volume (AD-21)**; never wears the automation glow.
- **UX-DR11** `jog` — 64px circular phase-only nudge; `control-tick` ring idle / `accent-brand` ring while adjusting; playback BPM never changed by the jog (AD-4); tap (small nudge) + tap-and-hold (repeated correction).
- **UX-DR12** `progress-line` — fixed 4px bar above the jog; `control-track` scrim, `accent-brand` fill left→right, line end = track end; `display` numeral time readout.
- **UX-DR13** `sync-indicator` — Serato-style per-deck lock; `accent-active` locked / `ink-secondary` unlocked; shows current BPM in `display` numerals.
- **UX-DR14** `crossfader` — bottom-bar slot + cap; visible by default unfolded; folded = slides offscreen when idle, swipe-up recall, generous auto-hide; never wears the automation glow (automation drives per-deck gain, AD-21).
- **UX-DR15** `mix-window-button` — ≥48dp chip; `surface-raised` idle / `accent-brand` selected; default label "16 BARS"; live-adjusts upcoming transitions (FR-3.5).
- **UX-DR16** `transport-button` — ≥48dp round; `surface-raised` idle / `accent-brand` engaged; play/pause/stop + sibling skip button.
- **UX-DR17** `automation-glow` — `accent-active` halo drawn on exactly the controls automation currently drives; bidirectional true-state (AD-3/FR-2.3); never decoration.
- **UX-DR18** `library-row` + `filter-chip` — 48dp rows (title `ink-primary`, meta `ink-secondary`, hairline divider); `sm`-rounded chips, selected = `surface-raised` + `ink-primary`; Genre/Artist/Album/Year filters + "include all" chip that clears the others.

**Surfaces / view states:**
- **UX-DR19** Unfolded two-deck layout (Fold7 unfolded + Windows default) and folded single-deck landscape (Fold7 folded + Windows selectable, AD-19) as shared first-class view states on both targets; the folded view has NO library browser (picking happens unfolded/desktop).
- **UX-DR20** Folded-view constraints: controls ≥48dp touch targets (FR-2.1); crossfader hidden-when-idle with swipe-up recall + generous auto-hide; content = progress/now-playing/BPM lock, vertical EQ, tempo + speed-bump + jog, play/pause/skip/stop.
- **UX-DR21** Android Auto projection: now-playing (track/artist/time) + progress + play/pause/skip/stop; skip = advance-now (FR-3.6); stop = pause (resumable); "New set" deliberately secondary; no library/EQ/crossfader on the car screen; a pure projection of the same MixerState (AD-17).

**Interaction, accessibility, states:**
- **UX-DR22** Interaction primitives: tap to act; swipe-up from bottom of folded mixer recalls crossfader; jog tap/tap-and-hold; 3s automation resume with ramp (AD-4); banned — drag-to-jump tempo gesture (tempo via slider + speed-bump only), any gesture that steals a control without the 3s hand-back.
- **UX-DR23** Accessibility floor: TalkBack labels with role + state including automation-engaged (e.g. "Bass EQ, automation engaged"); focus order = Deck 1 → Deck 2 → master → crossfader → transport; contrast AA ≥4.5:1 for ink-primary on surface-base, accent-active on surface-base, and all text-on-token combos used by components (ink-secondary on surface-raised, ink-primary on surface-raised); AA car screen high-contrast glanceable, large transport targets.
- **UX-DR24** State patterns to build: cold open no session → MUST pick library folder + first tune (no one-tap "mix everything"); cold open with prior session → auto-continue (AD-5, incl. AA); empty library → ingest prompt; analysis in flight → loading, never commit unanalyzed (AD-8); analysis-pending rows; dead/revoked URI → re-grant flag (AD-22); folder grant dismissed → persists, no workaround; filter yields nothing → empty results + include-all escape; pool exhausted → least-bad candidate, current track never the fallback (AD-7); underrun → silence while clock advances (AD-13); paused = stop (resumable); mid-transition skip → envelope aborts + re-pick at next bar (AD-17); new set (AA secondary).
- **UX-DR25** Voice & tone microcopy: driver-safe, DJ/set language ("Deck 1 loaded.", "Mix resumed.", "Automation holding the EQ.", "You've taken the tempo.", "Next track in 8 bars.", "This folder was unlinked — tap to re-grant access."); no emojis, exclamation marks, or full sentences in the car.

### FR Coverage Map

- FR-1.1: Epic 1 — Library ingest + browse (SAF/folder dialog, AD-22)
- FR-1.2: Epic 1 — Dynamic filtering by Genre/Artist/Album/Year (AD-11)
- FR-1.3: Epic 1 — "Include all" mode (AD-11)
- FR-1.4: Epic 2 — On track load: read BPM/key tag, detect if missing, write back (AD-8/9/10)
- FR-2.1: Epic 2 — Two decks; folded/unfolded layouts (AD-19)
- FR-2.2: Epic 2 — Progress line + current/total time (phrase markers DEFERRED until structure lane ships, AD-10)
- FR-2.3: Epic 2 — Per-deck 3-band EQ + master volume, bidirectional true-state (AD-3/AD-4; master user-only AD-21)
- FR-2.4: Epic 2 — Crossfader visible-by-default + fold hide/reveal (AD-3/AD-19/AD-21)
- FR-2.5: Epic 2 — Tempo auto-lock, CDJ slider, speed-bump, phase-only jog (AD-2/AD-3/AD-4)
- FR-3.1: Epic 3 — BPM detection + beat grid per track (AD-10/AD-16)
- FR-3.2: Epic 3 — Bars/phrases; MVP-scoped (AD-10; phrase detection DEFERRED)
- FR-3.3: Epic 3 — Next-track selection: ±8–10% BPM + Camelot, fallback BPM+no-repeat (AD-6/AD-7/AD-8)
- FR-3.4: Epic 3 — Bar/phrase-aligned transitions + volume envelope (AD-2/AD-10/AD-20/AD-21)
- FR-3.5: Epic 3 — 16-bar mix window, live-adjustable fade-length buttons (16/32/64 bars) (AD-10)
- FR-3.6: Epic 3 — Override: skip the pick / force a track (AD-4/AD-6)
- FR-4.1: Epic 3 — Continuous auto-DJ, alternating decks, no dead air (AD-2/AD-7)
- FR-4.2: Epic 4 — Session persists across kill/restart (AD-5/AD-12)
- FR-4.3: Epic 4 — Android Auto media app: own icon, hands-free start/stop (AD-17/AD-24)
- FR-5.1: DEFERRED post-MVP — YT third-deck panel (Fold7 accessibility bridge)
- FR-5.2: DEFERRED post-MVP — YT track-end handoff to local set
- FR-5.3: DEFERRED post-MVP — Windows YT companion parity, non-blocking

## Epic List

### Epic 1: Music Library & Filtering
Grant a folder; browse, filter by Genre/Artist/Album/Year (+ include-all), and pick from your local library.
**FRs covered:** FR-1.1, FR-1.2, FR-1.3

### Epic 2: Decks & DJ Control Surface
Play any tune on two decks and drive it with familiar DJ controls — EQ, tempo slider, speed-bump, jog, crossfader, master volume — folded or unfolded.
**FRs covered:** FR-2.1, FR-2.2, FR-2.3, FR-2.4, FR-2.5, FR-1.4

### Epic 3: Hands-Free Auto-Mix Engine
Set the stage; the app beat-matches, phrase-aligns, and crossfades indefinitely.
**FRs covered:** FR-3.1, FR-3.2, FR-3.3, FR-3.4, FR-3.5, FR-3.6, FR-4.1

### Epic 4: Sessions, Android Auto & Parity
Kill the app, get in the car; the set resumes hands-free from the car screen.
**FRs covered:** FR-4.2, FR-4.3

<!-- Post-MVP: FR-5.1–5.3 (YT Music companion) — DEFERRED per Architecture Deferred table -->

## Epic 1: Music Library & Filtering

Grant a folder; browse, filter by Genre/Artist/Album/Year (+ include-all), and pick from your local library.

### Story 1.1: App skeleton boots on both targets

As a user,
I want the OCBP Auto Mixer app to build and launch on both my Android Fold7 and Windows 11 PC,
So that everything built later runs identically on each.

**Acceptance Criteria:**

**Given** a greenfield Kotlin Multiplatform project with the pinned stack (Kotlin 2.4.10, Compose Multiplatform 1.11.1, SQLDelight 2.3.2),
**When** the project builds for both targets,
**Then** the Android APK and the Windows desktop app both compile and launch showing an empty app window.
**And** the module split is exactly `composeApp` / `sharedCore` / `platformAudio` (AD-18), `sharedCore` compiles as pure zero-platform Kotlin, and no module reaches across its level.
**And** the kotlinx.serialization runtime is pinned to the version that ships with Kotlin 2.4.10 (lockstep verified by a build spike) and the dependency layering matches the Structural Seed.

### Story 1.2: Grant a folder and ingest the library

As a user,
I want to grant the app a folder and have my audio files indexed,
So that the app can show me what's in my library (FR-1.1).

**Acceptance Criteria:**

**Given** a fresh install with an empty library,
**When** I choose to add a library folder,
**Then** Android opens the SAF tree picker and Windows opens a folder dialog pre-seeded at the user's Music known-folder.
**And** after granting, Android takes a persistable URI permission (`takePersistableUriPermission`) so the grant survives restart (AD-22).
**And** the app proposes creating a managed folder named `OCBP Auto Mixer Files` (configurable default) inside the granted location — I may decline and keep my existing folder structure.
**And** the ingest port yields audio file URIs and the metadata layer indexes them into the SQLDelight `tracks`/`tags` tables (only the tables this story needs), resolving `content://` URIs via `ContentResolver` on demand — never as plain file paths.
**And** on Android the created managed folder inherits the persistable-URI grant; on Windows it is created on confirmation.
**And** the granted tree is fully indexed whether or not the managed folder was created.

### Story 1.3: Browse the library

As a user,
I want to see my indexed tracks listed with title and artist,
So that I can find what I want to play.

**Acceptance Criteria:**

**Given** a library with indexed tracks,
**When** I open the Library screen,
**Then** all tracks are listed from SQL (no re-scan), sorted by artist then title.
**And** each row shows the track title in `ink-primary`, meta in `ink-secondary`, a hairline divider, and a ≥48dp tap target (UX-DR18).
**And** an empty library shows the ingest prompt state (UX-DR24) rather than a blank list.

### Story 1.4: Filter by Genre, Artist, Album, Year + include-all

As a user,
I want to filter my library by existing MP3 tags,
So that I can narrow down what to play (FR-1.2, FR-1.3).

**Acceptance Criteria:**

**Given** an indexed library with tagged tracks,
**When** I select a Genre/Artist/Album/Year filter chip,
**Then** the list filters via plain SQL against the `tags` table and multiple chips combine as AND (AD-11).
**And** the include-all chip clears all active filters (FR-1.3).
**And** filters with no matches show an empty-results state displaying the active filter, with include-all as the escape (UX-DR24).
**And** filter chips use the `filter-chip` tokens (`surface-raised` selected, `sm` rounded, ≥48dp) (UX-DR18).

### Story 1.5: Unlinked folders, removed files and malformed tags

As a user,
I want the app to stay honest when a folder is unlinked, a file disappears, or a tag is broken,
So that my library is never silently corrupted or lost (AD-22).

**Acceptance Criteria:**

**Given** a granted folder that has been revoked or has become unreadable,
**When** the app restores or opens the library,
**Then** the dead/revoked URI is flagged for re-grant with clear microcopy ("This folder was unlinked — tap to re-grant access.") and is never silently dropped.
**And** re-granting the same folder is idempotent — no duplicate rows.
**Given** a file that was removed from the granted tree,
**When** the next ingest/open runs,
**Then** its row is tombstoned (kept, flagged missing), never deleted mid-session.
**Given** a file with a malformed or hostile MP3 tag,
**When** its metadata is read,
**Then** reads fail closed — bounds-checked, parse errors logged and the row skipped — never a crash on the ingest path (Vex's hardening, hobby-scope).

### Story 1.6: Configure the library folder

As a user,
I want to view and rename my library's managed folder,
So that my files live under a name I choose (default `OCBP Auto Mixer Files`).

**Acceptance Criteria:**

**Given** a configured library,
**When** I open Settings,
**Then** I see the current library location and the managed-folder name, and can edit the name.
**And** an invalid name (empty, or containing characters the platform rejects) is rejected with a clear message.
**And** saving the new name renames the existing managed folder where the platform allows (Android `DocumentFile.renameTo` under the grant / Windows filesystem) and always updates the stored label, with no re-grant required.
**And** the chosen name is persisted and applied to folders created on future ingests.

## Epic 2: Decks & DJ Control Surface

Play any tune on two decks and drive it with familiar DJ controls — EQ, tempo slider, speed-bump, jog, crossfader, master volume — folded or unfolded.

### Story 2.1: Master frame clock + lock-free audio discipline

As a user,
I want the app to have a stable, glitch-free audio backbone,
So that playback and later automation are built on disciplined timing.

**Acceptance Criteria:**

**Given** the audio graph initialized on both targets,
**When** the render callback runs,
**Then** the master frame clock advances as a monotonic frame counter driven only by the audio callback (and tests) — never wall-clock (AD-20).
**And** the pull-based render graph reads the latest committed MixerState snapshot and pre-decoded ring buffers — it never blocks, never allocates, never calls platform APIs, and never originates a target (AD-14, AD-2).
**And** output is anchored at 48 kHz with a fixed-buffer strategy (Oboe low-latency API 27+, OpenSL ES fallback on 23–26; WASAPI fixed buffer on desktop) (AD-15).
**And** continuous sustained output (test signal) runs for 20 minutes with zero logged underruns on both targets.

### Story 2.2: Analysis build spike + Analyzer interface

As a user,
I want one analysis lane defined up front,
So that BPM/key/beat-grid detection is built once and shared by everything later.

**Acceptance Criteria:**

**Given** the build spike,
**When** the key + beat-grid library choice is exercised on both targets,
**Then** a KMP-viable library is pinned that builds and runs detection on both Android ART and the desktop JVM (AD-10).
**And** a single `Analyzer` interface + detection-port contract is defined — BPM via SoundTouch estimation (AD-16), key + beat-grid via the pinned native kernels through `platformAudio`'s detection port — with a versioned output schema.
**And** the versioned sidecar cache schema (analysis version, phrase points, waveform overview) is created in the sidecar store (AD-9) — only the tables/fields this story needs.
**And** the contract states that Epic 3 consumes this interface and never opens its own decode-ahead ring or sidecar writer.

### Story 2.3: Play a track on Deck 1

As a user,
I want to load a track from my library onto a deck and play/pause/stop it,
So that I can hear my music through the mixer.

**Acceptance Criteria:**

**Given** an indexed library track,
**When** I load it onto Deck 1,
**Then** the decode-ahead lane feeds per-deck decode ring buffers (MediaCodec/MediaExtractor Android; JavaSound + JLayer desktop) ahead of the audio callback (AD-13, AD-23).
**And** the callback pulls decoded float frames at 48 kHz and never decodes itself (AD-13, AD-14).
**And** play/pause/stop transport works on Deck 1, with state flowing through the command pipeline into the reducer.
**And** an underrun emits silence while the clock keeps advancing (no replan, no hold) and is logged (AD-13).
**And** "decodable on this target" is honored — a track the running target cannot decode shows a clear message and is not loaded (AD-23).

### Story 2.4: BPM/key on load — tag read, detect, write back

As a user,
I want BPM and key known the moment a track loads,
So that tempo matching and harmonic picking work later (FR-1.4).

**Acceptance Criteria:**

**Given** a track with BPM/key MP3 tags present,
**When** it loads,
**Then** the values are read from the tag and no detection runs — the load is instant (AD-8, NFR-3).
**Given** a track missing BPM or key tags,
**When** it loads,
**Then** detection runs once through the `Analyzer` in the background (deferred/lazy), the load never blocks, and a loading state is shown until analysis lands (AD-8).
**And** results persist back into the MP3 tag via jaudiotagger (both targets) and derived data to the versioned sidecar (AD-9).
**And** a repeat load of the same track is instant — reads the tag, no re-detection (NFR-3).
**And** the write-back feeds the single `Analyzer` lane — no second, ad-hoc detection pipeline.

### Story 2.5: MixerState + command pipeline + reducer

As a user,
I want one source of truth for the whole mixer,
So that controls and automation never disagree.

**Acceptance Criteria:**

**Given** any user input or automation event,
**When** it is emitted as a command into the action pipeline,
**Then** a single reducer applies it to the one authoritative MixerState (AD-3).
**And** the UI is a pure projection of MixerState — reads state, emits commands, never mutates directly (AD-3).
**And** the audio graph consumes the latest committed snapshot through the lock-free boundary (AD-14) and the UI reflects the same state — bidirectional true-state holds by construction.
**And** MixerState carries deck state, per-deck EQ/volume/gain, crossfader, tempo/jog phase, and per-control automation-engaged flags (seeding AD-4, AD-21).

### Story 2.6: Deck layout — unfolded two-deck + folded single-deck view states

As a user,
I want my decks laid out the way a DJ expects, folded or unfolded,
So that I can mix on my phone or my PC the same way (FR-2.1, NFR-2).

**Acceptance Criteria:**

**Given** the app on either target,
**When** the unfolded view shows,
**Then** two equal deck columns render side-by-side, each a vertical strip holding EQ, tempo, jog, progress, sync (UX-DR6, UX-DR19).
**And** on the Fold7 the folded state (physical fold + landscape) shows a single usable deck; on Windows both states are selectable and folded auto-selects landscape (AD-19).
**And** folded controls stay ≥48dp and the folded view has no library browser (UX-DR20).
**And** layouts use the spacing, typography, and shape tokens throughout, with flat tonal layering only — no drop shadows, the automation glow is the only light source (UX-DR1–5).

### Story 2.7: EQ, master volume & automation true-state

As a user,
I want per-deck bass/mid/treble EQ and a master volume that always show true state,
So that whoever moves a control, the surface agrees (FR-2.3).

**Acceptance Criteria:**

**Given** a deck,
**When** I move a band,
**Then** the band's value flows through the pipeline and the fader reflects the new state (AD-3, UX-DR7).
**And** automation can move the EQ the same way; whoever moves it, the surface shows the result — bidirectional true-state (FR-2.3).
**And** a user touch aborts that band's automation; after 3s of no adjustment, automation re-engages and ramps from the current value, never an instant jump (AD-4); the automation-glow marks the driven band (UX-DR17).
**And** master volume is user-only — automation never writes it and it never wears the glow (AD-21, UX-DR10).
**And** the per-deck gain node exists in the render graph (between EQ and mixer) to carry future transition envelopes, with no new user-facing gain knob (AD-21).

### Story 2.8: Tempo, speed-bump, jog & sync indicator

As a user,
I want per-deck tempo control that auto-locks and can be overridden like a CDJ,
So that I can correct sync without fighting the automation (FR-2.5).

**Acceptance Criteria:**

**Given** a playing deck,
**When** a second track is loaded,
**Then** its tempo auto-locks to the playing deck's BPM.
**And** the CDJ-style tempo slider moves tempo; speed-bump buttons apply a small delta and the slider reflects the bumped value — they never disagree (UX-DR8, UX-DR9).
**And** jog controls nudge phase only — playback BPM unchanged; tap = small nudge, tap-and-hold = repeated correction; the jog never aborts BPM-lock/tempo automation (AD-4, UX-DR11).
**And** the sync indicator shows lock state (`accent-active` locked / `ink-secondary` unlocked) with the current BPM in `display` numerals (UX-DR13).
**And** drag-to-jump tempo is not implemented — tempo changes via slider and speed-bump only (UX-DR22).

### Story 2.9: Crossfader, progress line & transport

As a user,
I want a crossfader, a progress line with time, and transport buttons,
So that I can shape the mix and see where each track is (FR-2.2, FR-2.4).

**Acceptance Criteria:**

**Given** the unfolded view,
**When** I look at the bottom bar,
**Then** the crossfader is visible by default; on the folded view it hides when idle, swipe-up from the bottom recalls it, and it auto-hides after a generous delay (FR-2.4).
**And** the crossfader never wears the automation glow — automation drives per-deck gain, not the crossfader (AD-21).
**And** each deck shows the fixed 4px progress line filling left→right above the jog — line end = track end — with current/total time in `display` numerals (FR-2.2, UX-DR12).
**And** transport buttons (≥48dp round) provide play/pause/stop with skip as a sibling button (UX-DR16).
**And** TalkBack labels include role + state, including automation-engaged, and focus order is Deck 1 → Deck 2 → master → crossfader → transport (UX-DR23).

## Epic 3: Hands-Free Auto-Mix Engine

Set the stage; the app beat-matches, phrase-aligns, and crossfades indefinitely.
**FRs covered:** FR-3.1, FR-3.2, FR-3.3, FR-3.4, FR-3.5, FR-3.6, FR-4.1

**Prerequisite:** Story 2.17 (Android instrumented audio regression harness, Prep H — see Epic 2's
prep-phase note) must be `done` before Story 3.1 starts. Stories 3.1-3.4 below were reframed
2026-08-17 (`sprint-change-proposal-2026-08-17.md`) against the 7 completed pre-Epic-3 prep stories
(2-10..2-16) — see each story's "Reframed" note for what changed and why.

### Story 3.1: Harmonic + BPM picker

As a user,
I want the engine to choose the best next track from my library,
So that consecutive tracks sit within BPM range and sit harmonically on the Camelot wheel (FR-3.3).

> **Reframed 2026-08-17** (Sprint Change Proposal, post-Epic-2-prep-phase): grounded in the concrete
> classes Prep B/C/E actually built, and closes the "where does key come from" question Story 2.11
> deliberately left open for this story. [Source: `sprint-change-proposal-2026-08-17.md`]

**Acceptance Criteria:**

**Given** the candidate pool assembled from `LibraryRepository.list(activeFilter)` (Epic 1),
**When** the picker builds it,
**Then** it excludes: tracks in `NoRepeatPoolRepository.excludedTrackIds(sessionId)` after first calling `purgeExpired` (AD-6/AD-7 — the repository itself is unbounded; the picker owns bounding it, a Story 2.14 deferred item), tracks that fail `Deck.canLoad()` (AD-23's "decodable on this target" pool predicate, Story 2.12), and the currently playing track.
**And** each remaining candidate's BPM and Camelot key are read via `AnalysisRepository.loadAnalysis(trackId)` (one call per candidate; no bulk query exists and none is needed at NFR-3's hundreds-of-files scale) — a candidate with no analysis yet (bpm/key both null) is analysis-pending and is scored last-resort only, never as a `best`/harmonic match (AD-8: the commit-time bounded-wait for these is Story 3.3's job, not this story's).
**And** the playing track's reference BPM is read from `DeckState.bpm` (already populated by Story 2.11) — never re-derived.
**And** a candidate is scored `best` when its BPM sits within ±8–10% of the playing BPM **and** its key is harmonically compatible per the Camelot Harmonic Wheel — same key, ±1 number with same letter, or same number with opposite letter.
**And** a candidate in range whose key does not harmonically fit is still eligible, ranked below every harmonic match.
**And** when no harmonic candidate fits at all, the picker falls back to BPM + no-repeat (AD-7).
**And** the picker never selects the currently playing track and never violates the no-repeat pool (AD-6/AD-7).
**And** all scoring inputs and the winning pick populate a `MixPlan` (Story 2.14's already-defined data class — populate it, do not redefine it), persisted via `MixPlanRepository.recordPlan()` (AD-6).
**And** `musicalKey` is read directly from `AnalysisRepository`, never added to `DeckState`/`MixerState` (Story 2.11's explicit scope boundary — the picker is a control-thread-only read, not a UI-facing value).

### Story 3.2: Beat grid + bar/phase scheduling

As a user,
I want every mix decision aligned to the music's bars and phase,
So that transitions land on beat-grid and bar boundaries, not mid-bar (FR-3.1, FR-3.2).

> **Reframed 2026-08-17** (Sprint Change Proposal, post-Epic-2-prep-phase): Story 2.13 deliberately
> built ONLY the true render-side position primitive and explicitly deferred the frame-position
> target scheduling/publish mechanism itself to this story — that mechanism does not exist yet.
> [Source: `sprint-change-proposal-2026-08-17.md`, `2-13-ad20-frame-position-targets.md`]

**Acceptance Criteria:**

**Given** a track analyzed through the `Analyzer` (Story 2.2 contract) with `bpm`/`beatGrid` already resolved into `DeckState` (Story 2.11),
**When** the engine schedules any target on it,
**Then** it reads the beat grid + bar-phase from the versioned sidecar (AD-9) via `AnalysisRepository` — the engine never opens its own decode-ahead ring or sidecar writer.
**And** this story builds the frame-position target scheduling/publish mechanism for the first time — committing a target frame, the render side evaluating a committed schedule segment, event-driven publish on state-change/schedule-slot-close, never a polling cadence — consuming `AudioEnginePort.audiblePositionFrames(deckId)` (Story 2.13's true per-deck render-side position, built specifically for this story) — never `Deck.positionFrames` (the decode-ahead proxy, which remains unchanged and continues to serve only the progress-line UI, FR-2.2).
**And** the master frame clock converts musical positions (bar/beat/phase) into frame-position targets using the committed tempo (AD-20) — never wall-clock.
**And** MVP scope is BPM + key + beat grid + bar-phase only; phrase/structure detection is not required (AD-10).
**And** a track lacking sidecar data is treated as analysis-pending and is not scheduled on until analysis lands (AD-8).

### Story 3.3: MixPlan + commit gating + survival

As a user,
I want the engine to commit to a next track with a recorded, replayable decision,
So that I can see why any pick happened and the set survives weak candidates (AD-6, AD-7).

> **Reframed 2026-08-17** (Sprint Change Proposal, post-Epic-2-prep-phase): defines what "commit"
> concretely means against Story 2.12's already-bounded `Deck.load()`, and names the exact
> repositories (Story 2.14) this story populates instead of a generic "MixPlan artifact."
> [Source: `sprint-change-proposal-2026-08-17.md`]

**Acceptance Criteria:**

**Given** a pending mix cycle,
**When** the picker returns a candidate,
**Then** the engine commits only candidates that are fully analyzed; an un-analyzed candidate is never committed (AD-8).
**And** commit waits a bounded time for the nearest completing analysis, surfacing a loading state meanwhile (AD-8).
**And** "commit" means calling `Deck.load()` (Story 2.12's already-bounded, generation-guarded implementation) on the freed deck — a load timeout or failure (`Deck.lastError` set) is treated as candidate failure, not a hang: the engine falls through to the next-best candidate per AD-7's stepwise softening, and the failed candidate is still recorded in the `MixPlan` as attempted-but-failed.
**And** every commit is recorded via `MixPlanRepository.recordPlan()` (Story 2.14) — candidate pool → filter no-repeat/pool → score harmonic+BPM → choose best → commit — inspectable, serializable, replayable, persisted (AD-6). `PoolStateRepository` (Story 2.14) carries the `exhausted` flag this story sets when softening exhausts all candidates.
**And** when no good match exists, the engine softens stepwise (widen BPM tolerance, then key tolerance) and picks the least-bad candidate; the currently playing track is never the fallback (AD-7).
**And** a fully exhausted pool shows the pool-exhausted state (UX-DR24) rather than dead air or a re-pick of the current track.

### Story 3.4: Transition scheduling + volume envelope

As a user,
I want mixes that start on a bar, crossfade in/out smoothly, and honor my chosen mix window,
So that I can leave the app running and the transitions sound intentional (FR-3.4, FR-3.5).

> **Reframed 2026-08-17** (Sprint Change Proposal, post-Epic-2-prep-phase): two gaps confirmed by
> direct source inspection, neither previously assigned anywhere in Epic 3 — SoundTouch (Story 2.15)
> is wired nowhere in the live audio path (zero references in `Deck.kt`/`DesktopAudioEngine.kt`/
> `OboeEngine.cpp`; moving the tempo slider today has no audible effect), and the per-deck gain node
> is a literal no-op passthrough (`applyGainPassthrough`, unused parameters) in both engines today.
> [Source: `sprint-change-proposal-2026-08-17.md`]

**Acceptance Criteria:**

**Given** a committed next track,
**When** the mix window approaches,
**Then** the transition is scheduled to start on a bar at a bar-phase aligned to the playing pattern, using Story 3.2's frame-position target mechanism (FR-3.4, AD-20).
**And** the incoming deck's playback is tempo-shifted to the playing deck's BPM via the SoundTouch bridge (Story 2.15's validated JNI bridge — `SoundTouchPort`/`DesktopSoundTouchBridge`/the Android JNI equivalent) wired into the live per-deck render-graph path for the first time (it is a standalone, unwired proof-of-concept today) — "BPM exactly matched" (UJ-4) requires this; moving the tempo slider today has no audible effect and this story is what makes it real.
**And** the volume envelope replaces the literal no-op `applyGainPassthrough` (both `DesktopAudioEngine.kt` and `OboeEngine.cpp`, seeded as a named, empty seam by Story 2.1 specifically for this story) with real per-deck gain-ramp math: incoming low → near parity → outgoing fade (FR-3.4, AD-21); the crossfader control is not moved by automation (AD-21).
**And** the default mix window is 16 bars (~22s at 174 BPM) (FR-3.5).
**And** fade-length buttons live-adjust the pattern for upcoming transitions — the change applies to future transitions, never retroactively (FR-3.5, UX-DR15).
**And** the UI shows "Next track in 8 bars" style microcopy ahead of the transition (UX-DR25).

### Story 3.5: Continuous auto-DJ loop

As a user,
I want the auto-DJ to keep alternating decks without dead air,
So that the set runs indefinitely with no manual nudging (FR-4.1).

**Acceptance Criteria:**

**Given** the auto-DJ engaged,
**When** a transition completes,
**Then** the control thread immediately begins the next mix cycle — pick → schedule → transition — on the opposite deck, with no dead air between tracks (FR-4.1, AD-2).
**And** all timing is frame-position driven by the master clock; the control thread is event-driven, never polling on a cadence (AD-20).
**And** the loop keeps running across user adjustments (EQ/tempo/jog) since user input wins per control without cancelling the cycle (AD-4).

### Story 3.6: Override support — skip the pick or force a track

As a user,
I want to take control when I disagree with the engine,
So that I can skip its choice or force a specific track to play now (FR-3.6).

**Acceptance Criteria:**

**Given** a committed or scheduled next track,
**When** I press skip,
**Then** the engine discards the pick and re-picks at the next bar boundary (FR-3.6).
**And** when skip lands mid-transition, the envelope is aborted and the re-pick happens at the next bar boundary (AD-17).
**And** when I force a specific track, that track plays now regardless of the picker's score, and it is recorded as an override in the MixPlan (FR-3.6, AD-6).
**And** the forced/skipped track updates the no-repeat pool so the same track is not immediately re-picked (AD-6).

### Story 3.7: Versioned MixerState + MixPlan serialization contract

As a user,
I want the engine's state and decisions serializable to a stable, versioned schema,
So that a later session restore resumes at the same musical point (FR-4.2 groundwork, AD-5).

**Acceptance Criteria:**

**Given** the full engine state (MixerState + MixPlan timeline + per-control automation-engaged flags),
**When** it is serialized,
**Then** it round-trips losslessly through kotlinx.serialization with the runtime pinned to the Kotlin 2.4.10 lockstep (Story 1.1) (AD-12).
**And** the schema carries the epoch re-anchor contract: progress is stored as time-in-current-track + mix-timeline position, never an absolute frame count (AD-5).
**And** the serialized contract is versioned and treated as frozen — Epic 4's restore logic compiles against this schema and this schema does not change silently (AD-5).
**And** the schema is covered by round-trip tests including mid-transition snapshots (AD-5).

## Epic 4: Sessions, Android Auto & Parity

Kill the app, get in the car; the set resumes hands-free from the car screen.
**FRs covered:** FR-4.2, FR-4.3

### Story 4.1: Session save/restore with epoch re-anchor

As a user,
I want my mix session to come back exactly where it left off,
So that killing the app never loses my set (FR-4.2).

**Acceptance Criteria:**

**Given** an active session (decks playing, queue, filters, automation state),
**When** the app is killed and reopened,
**Then** the session is restored from the persisted MixerState + MixPlan timeline and auto-continues (AD-5, UX-DR24).
**And** progress is stored as time-in-current-track + mix-timeline position, never an absolute frame count; on restore the clock resets to frame 0 and the position maps back onto the fresh timeline (AD-5).
**And** a mid-transition snapshot restores to resume at the same musical point of the transition (AD-5, Story 3.7 contract).
**And** a restored session whose folder URI is dead/revoked is flagged for re-grant ("This folder was unlinked — tap to re-grant access."), never silently dropped (AD-22).
**And** a cold open with no prior session shows the library pick flow — no one-tap "mix everything" (UX-DR24).

### Story 4.2: Media foreground service + background continuity

As a user,
I want the mix to keep running when I leave the app or the screen locks,
So that the set continues in the background and from standby (NFR-4, FR-4.2).

**Acceptance Criteria:**

**Given** a session playing,
**When** the app moves to background or the device enters standby,
**Then** the set continues under a media foreground service of type `mediaPlayback` (AD-24), with no dead air.
**And** a media notification shows now-playing with play/pause/skip transport that drives the same command pipeline (AD-3, AD-17).
**And** Android 13+ requests `POST_NOTIFICATIONS`; Android 14+ declares `FOREGROUND_SERVICE_MEDIA_PLAYBACK`; minSdk 23 is respected (AD-24).
**And** the mix session persists and restores even if the foreground service is killed and recreated by the system (FR-4.2, AD-5).

### Story 4.3: Android Auto media projection

As a user,
I want to start and stop my set hands-free from the car screen,
So that the app appears in the car's media launcher like any other media app (FR-4.3).

**Acceptance Criteria:**

**Given** the app installed on an Android Auto head unit,
**When** the car's media launcher opens,
**Then** the app registers as a media app via a Media3 `MediaSessionService` and appears with its own icon, like YT Music's (FR-4.3, AD-17).
**And** the car screen projects the same MixerState — now-playing (track/artist/time), progress, play/pause/skip/stop — through the same command pipeline; there is no second engine or state (AD-17, UX-DR21).
**And** skip on the car equals advance-now (same command as phone skip); a mid-transition skip aborts the envelope and re-picks at the next bar boundary (AD-17).
**And** stop equals pause (resumable); "New set" is deliberately secondary (UX-DR21).
**And** the car screen shows no library, EQ, or crossfader — it is a pure projection (UX-DR21).

### Story 4.4: Cross-target parity gate

As a user,
I want identical behavior on my Fold7 and my Windows 11 PC,
So that everything I learn on one target works on the other (NFR-1, AD-19).

**Acceptance Criteria:**

**Given** the full feature set implemented on both targets,
**When** the parity acceptance run executes on Windows 11 and the Fold7,
**Then** library ingest/browse/filter, deck transport, EQ/tempo/jog/crossfader, and auto-mix behavior behave identically on both targets (NFR-1).
**And** both view states work on both targets — two-deck unfolded, and single-deck folded landscape on the Fold7 / selectable folded on Windows (AD-19).
**And** the Android Auto skip path and the phone skip path produce the same outcome (AD-17).
**And** any parity gap found is fixed in `sharedCore` first (single source of behavior), never papered over with a platform branch (AD-3, AD-18).

<!-- ============================================================================
     ANALYSIS ENHANCEMENTS INCREMENT (added 2026-10-18)
     Source: prds/prd-OCBP Auto Mixer-2026-10-18/ (prd.md + addendum.md)
     Architecture: ARCHITECTURE-SPINE.md AD-26/27/28 + AD-13 capture-scope amendment
     Engine-facing only — no manual control, no AUTO MIX control-mode change.
     Increment-local IDs are ENH FR-n / ENH NFR-n (see the spine's capability map).
     ============================================================================ -->

## Analysis Enhancements Increment — Structure-Aware Auto-Mix

This increment ships the deferred structure lane: **Beatgridding**, **Outro Anatomy**, **Phrase
Analysis**, and the **AUTO MIX integration** that consumes them. The user picks the music; the
engine uses the new signals automatically. It is the deferred remainder of MVP PRD FR-3.2 and the
architecture Deferred row "Phrase/structure detection"; the analysis-versioned sidecar interface
held, so it lands without core re-architecture.

### Functional Requirements (increment)

- **ENH FR-1** Per-track Beat Grid — a Beat Grid (true Downbeat anchor + measured tempo) per track,
  stored in the Analysis Sidecar; a grid whose confidence is too low is not used. (UJ-1)
- **ENH FR-2** Off-Grid Intro handling — the grid latches onto the steady rhythm; an
  acoustic/ambient/uneven-pickup opening is not treated as bar 1 and the true Downbeat is resolved.
  (UJ-1)
- **ENH FR-3** Outro classification + Mix-Out Point — classify each ending as DJ-Friendly /
  Musical-Cold / Uneven and record a Mix-Out Point. (UJ-2)
- **ENH FR-4** Arrangement map — a Phrase map (ordered Intro/Up/Down/Drop/Outro labels with
  boundaries) at 4/8/16/32-bar granularity. (UJ-3)
- **ENH FR-5** Audible run-up with phrase-aligned steady beat — earlier Audible Blend Start S,
  incoming steady-beat Alignment Point A on an outgoing phrase/bar, and safe Blend End E;
  selected window is total audible duration, with long-run-up extension and full-fit priority. (UJ-3)
- **ENH FR-6** Mix-Out-Point exit — complete the outgoing transition at/before the outgoing track's
  Mix-Out Point; no blend runs into a beatless/broken ending. (UJ-2)
- **ENH FR-7** Graceful degradation — a track lacking the new analysis is still mixed on the MVP
  heuristic; no stall, no dead air, no shrunken pool. (UJ-1, UJ-3)
- **ENH FR-8** Picker unchanged — scoring stays harmonic-key + BPM (MVP FR-3.3); the new signals
  affect transition timing/exit only, never the pick.

### NonFunctional Requirements (increment)

- **ENH NFR-A** All three analyses run in the Analysis Lane; never block the UI, a load, or a live
  mix (extends AD-8).
- **ENH NFR-B** Identical behaviour on Android and Windows (extends MVP NFR-1).
- **ENH NFR-C** Per-track analysis stays bounded in time so the AD-8 bounded-wait commit stays
  viable (`[ASSUMPTION: a few seconds/track on the Fold7]`; exact budget set at the build spike).
- **ENH NFR-D** New data is additive, presence-gated sidecar fields; **no Analysis Version bump**;
  schema stays stable (extends AD-9; AD-26). The version is reserved for detector
  raw-signal-semantics changes.
- **ENH NFR-E** BPM/key MP3 tag read/write is unchanged; the new data is not written to tags.

### Additional Requirements (increment, from Architecture)

- **AD-26** Structure outputs are **sidecar-only and additive**: derived docs are nullable fields on
  the versioned `analysis` row (`waveform_overview` precedent), presence-gated; **no
  `CURRENT_VERSION` bump**; two schemas (port = raw-signal contract, sidecar = core-derived
  outputs); a **derivation fingerprint** distinguishes staleness from absence; the control thread is
  the sole sidecar reader/writer.
- **AD-27** Structure derivation is **pure core logic** in sharedCore over **raw signals only** from
  the detection port (beat positions, Downbeat/anchor candidates, a coarse energy/novelty envelope);
  the derived grid carries a **persisted confidence** marker and the tag fast-path `Bpm`-grid an
  explicit **derived-from-BPM-only** marker (legacy unmarked grids read as unmarked fallback and are
  backfilled); **low-confidence ≠ analysis-pending**; the AD-8 commit gate stays the MVP predicate
  and is **not extended**; the detector pin gains a **license axis**.
- **AD-28** One scheduler owns audible S/aligned A/end E, total duration D=max(selected window,
  incoming run-up) and the feasible safe ceiling. Full/extended phrase fits precede full/extended
  bar fits and genuine shortened outcomes. Bounded release/gain/EQ frame delivery and genuine
  origins prevent cadence/stale-coordinate jumps. Picker/no-repeat/analysis are unchanged;
  source 48 kHz positions convert once, separately named nullable provenance/display data preserve
  legacy meanings, and raw structure remains control-thread-only. Approved live amendment 2026-10-31.
- **AD-13 (amended 2026-10-18)** Structure capture uses a **separate, low-priority paced side
  decode off the playback path**; MVP fields keep the decode-ahead stream; the per-track capture
  budget is set by the increment's first build spike.
- **AD-11 (footnote, 2026-10-18)** The keyless `phrase_points` placeholder is **superseded**;
  derived structure lives as serialized docs on the versioned `analysis` row.
- **AD-10** The concrete detector library remains the build-spike pin (AD-26/27 fix *where* the
  logic lives, not *which* algorithm), with the license axis evaluated.

### FR Coverage Map (increment)

- ENH FR-1, FR-2: Epic 6 — Beatgridding (sharedCore derivation + port raw signals) (AD-26/27)
- ENH FR-3: Epic 6 — Outro Anatomy (AD-26/27)
- ENH FR-4: Epic 6 — Phrase Analysis (AD-26/27)
- ENH FR-5, FR-6: Epic 7 — Phrase-aligned start + Mix-Out-Point exit (AD-28/21/20)
- ENH FR-7, FR-8: Epic 7 — Graceful degradation + picker unchanged (AD-28/7/8)
- ENH NFR-A–E: span Epics 6 & 7 (AD-8/9/11/14/26)

## Epic List (increment)

### Epic 6: Structure-Aware Analysis Lane
The analysis lane learns each track's true beat grid, ending anatomy, and phrase arrangement — persisted additively in the sidecar, never blocking playback.
**FRs covered:** ENH FR-1, ENH FR-2, ENH FR-3, ENH FR-4

### Epic 7: Structure-Aware Auto-Mix
The engine blends incoming run-up audibly, aligns its steady beat at an outgoing phrase/bar point and completes safely. Full/extended windows precede genuine compression; missing optional analysis never shrinks the pool. The 2026-10-31 live follow-ups preserve completed history and the approved UI.
**FRs covered:** ENH FR-5, ENH FR-6, ENH FR-7, ENH FR-8 (+ FR-1/2/4 for the existing library via 7.3)

---

## Epic 6: Structure-Aware Analysis Lane

The analysis lane learns each track's true beat grid, ending anatomy, and phrase arrangement — persisted additively in the sidecar (AD-26), derived as pure core logic over raw port signals (AD-27), and never blocking playback (ENH NFR-A).

**Prerequisite:** the MVP analysis lane (Story 2.2 `Analyzer`/detection port, Story 2.11 bpm/beat-grid into `DeckState`) and the sidecar store (AD-9) are `done`.

### Story 6.1: Structure detector build spike + raw-signal port extension

As a user,
I want one structure-analysis lane that produces raw beat/structure signals on both targets,
So that everything built on top of it is shared and never blocks playback (ENH NFR-A; AD-10/AD-27).

**Acceptance Criteria:**

**Given** the AD-10 build spike,
**When** the candidate structure detector is exercised on Android ART and the desktop JVM,
**Then** a KMP-viable detector is pinned that emits **raw signals only** — beat positions, Downbeat/anchor candidates, and a coarse energy/novelty envelope — through `platformAudio`'s detection port, and the **license axis** is evaluated (no distribution-incompatible licence; SoundTouch is LGPL) (AD-27, AD-10).
**And** the detection port's output schema (the **raw-signal** contract, distinct from the sidecar contract) is extended for these signals; `AnalysisResult.CURRENT_VERSION` is bumped only if detector **raw-signal semantics** change (AD-26).
**And** whole-track capture runs on a **separate, low-priority paced side decode off the playback path** (AD-13 amendment), and its per-track wall-clock is **measured on the Fold7**, fixing the ENH NFR-C budget.
**And** the sidecar gains the additive, presence-gated derived-document fields (nullable, `waveform_overview` precedent) on the versioned `analysis` row, plus a **derivation fingerprint**; there is **no `CURRENT_VERSION` bump** and no use of the keyless `phrase_points` placeholder (AD-26, AD-11 footnote).
**And** the lane never blocks the UI, a track load, or a live mix, and the audio thread never touches the sidecar (ENH NFR-A, AD-14).

### Story 6.2: Beat Grid derivation (Beatgridding)

As a user,
I want each track's true beat grid,
So that a blend stays in time even when the track opens off-grid (ENH FR-1, ENH FR-2; UJ-1).

**Acceptance Criteria:**

**Given** a track whose raw signals have been captured (Story 6.1),
**When** sharedCore derives its Beat Grid,
**Then** derivation is pure, deterministic Kotlin in `commonMain` producing a **true Downbeat anchor + measured tempo** (AD-27, AD-18), persisted as an additive sidecar document (AD-26).
**And** for an Off-Grid Intro (acoustic/ambient opening or uneven pickup), bar 1 resolves to the first beat of the steady grid, **not to file position zero** (ENH FR-2).
**And** the derived grid carries a **persisted confidence** value/marker; a low-confidence grid is marked and the engine falls back to the MVP BPM-downsampled heuristic with no stall (ENH FR-1, AD-27).
**And** a grid sourced from the tag fast-path is written with an explicit **derived-from-BPM-only** marker, and a legacy (pre-increment) unmarked grid row reads as an **unmarked fallback** and is backfilled on next encounter (AD-27).
**And** every analyzed track ends with either a measured grid, a marked fallback, or an explicit low-confidence marker — never silently un-gridded (ENH FR-1, AD-27).
**And** bar/beat/phase scheduling uses the measured grid in place of the fallback **only** when it is present and confident (ENH FR-1).

### Story 6.3: Outro Anatomy — classification + Mix-Out Point

As a user,
I want the engine to know how each track ends and where to exit it,
So that a blend never keeps running over a beatless or broken ending (ENH FR-3; UJ-2).

**Acceptance Criteria:**

**Given** a track whose raw signals have been captured (Story 6.1),
**When** sharedCore derives its Outro anatomy,
**Then** it classifies the ending as **DJ-Friendly**, **Musical/Cold**, or **Uneven** and records a **Mix-Out Point**, both persisted as additive sidecar documents (ENH FR-3, AD-26/27).
**And** a DJ-Friendly Outro's Mix-Out Point sits at the start of its stripped ending block; a Musical/Cold Outro's sits before the beat drops out; an Uneven Outro's sits at the **nearest viable Phrase Boundary** (ENH FR-3).
**And** no DJ-style loop-to-extend is applied to an Uneven Outro in this increment (ENH FR-3 non-goal).
**And** every analyzed track ends with an Outro classification and a Mix-Out Point; when derivation is low-confidence it serves the MVP behaviour rather than stalling (AD-27).
**And** derivation is pure core logic over the port's raw signals — no platform-specific structure code (AD-27, AD-18).

### Story 6.4: Phrase Analysis — labelled arrangement map

As a user,
I want each track's arrangement mapped into labelled phrases,
So that transitions have musical boundaries to align to (ENH FR-4; UJ-3).

**Acceptance Criteria:**

**Given** a track whose raw signals have been captured (Story 6.1),
**When** sharedCore derives its Phrase map,
**Then** it produces ordered **Phrase Labels** (Intro / Up / Down / Drop / Outro) with boundaries at 4/8/16/32-bar granularity, persisted as an additive sidecar document (ENH FR-4, AD-26/27).
**And** every Phrase boundary falls on a **bar line of the track's Beat Grid** (ENH FR-4).
**And** the map exposes, at minimum, boundaries usable as transition start points and an Outro block usable to bound a transition (ENH FR-4).
**And** an un-analyzed track has no Phrase map and is scheduled via the MVP fallback (ENH FR-7 groundwork).
**And** derivation is pure core logic over the port's raw signals (AD-27, AD-18).

---

## Epic 7: Structure-Aware Auto-Mix

The engine consumes the three signals with no user action/control-mode change (AD-28). The approved
2026-10-31 live correction distinguishes earlier audible start S, phrase/bar steady-beat alignment A
and safe end E; total full/extended windows precede genuine shortening. Stories 7.1–7.3 below retain
their historical completion intent; 7.4–7.5 explicitly supersede the old silent-intro/latest-short-fit
policy for new live blends. Missing optional analysis leaves the pool/commit gate unchanged.

**Prerequisite:** Epic 6 (`done`) — the sidecar carries derived structure; the picker (Story 3.1) and the frame-position scheduler (Story 3.2) are `done`.

### Story 7.1: Structure-aware transition scheduling (phrase start + Mix-Out-Point exit)

As a user,
I want transitions to start on a phrase and finish before the outgoing track breaks down,
So that a hands-free set reads as intentional (ENH FR-5, ENH FR-6; UJ-2, UJ-3).

**Acceptance Criteria:**

**Given** a committed next track and the outgoing track's Phrase map + Mix-Out Point,
**When** the mix window approaches,
**Then** the transition's start frame corresponds to a **Phrase Boundary** of the playing pattern and the envelope completes **at or before the outgoing track's Mix-Out Point** (ENH FR-5, ENH FR-6, AD-28).
**And** scheduling is **one owned function** using Story 3.2's frame-position target mechanism — the existing Mix Window (16/32/64 bars) governs the envelope duration over that start (ENH FR-5, AD-20/28).
**And** the **precedence total order** holds: Mix-Out Point is a hard ceiling; the Mix Window is a default duration (not a floor) and may compress; the start snaps to the latest Phrase Boundary that still allows a viable envelope; if none qualifies it degrades to a **bar-phase start**, and failing that exits with a shortened envelope at a defined minimum-envelope floor rather than dead-airing (AD-28).
**And** all sidecar positions are read in **source-file frames at the 48 kHz anchor** and converted into the audible space (committed tempo + the AD-25 bend term) **exactly once, at schedule time** in sharedCore's grid math (AD-28).
**And** the chosen start boundary, the Mix-Out Point, and which signals fed the decision are written into the **MixPlan** (ENH FR-5, AD-6/28).
**And** the signals are **control-thread reads only** — never mixed into the audio-facing `DeckState`/`MixerState` snapshot (AD-28, AD-14), and the "Next track in N bars" microcopy stays schedule-driven (UX-DR25).

### Story 7.2: Graceful degradation + picker unchanged

As a user,
I want the improvements to cost nothing when a track isn't analyzed, and the pick to stay the same,
So that nothing stalls, dead-airs, or shrinks my library's usable pool (ENH FR-7, ENH FR-8; UJ-1, UJ-3).

**Acceptance Criteria:**

**Given** a track with no Beat Grid / Phrase map / Outro classification at mix time,
**When** the engine mixes it,
**Then** it falls back to the MVP behaviour (BPM + harmonic pick, Beat Grid fallback, time-in-track window) — no stall, no skip, no dead air (ENH FR-7).
**And** the AD-8 bounded-wait-for-analysis commit behaviour is unchanged, and absence of the new analysis never shrinks the eligible picker pool (ENH FR-7, SM-C2).
**And** the picker's scoring stays harmonic-key + BPM (MVP FR-3.3): for the same pool and playing track, the chosen next track is identical to the MVP picker's choice; the new signals affect only when/how a committed track is blended in (ENH FR-8, AD-28).
**And** a low-confidence signal degrades to MVP behaviour and is **not** treated as analysis-pending (no AD-8 bounded wait) (AD-27).
**And** behaviour is identical on Android and Windows (ENH NFR-B) and the BPM/key MP3 tag read/write is unchanged (ENH NFR-E).

### Story 7.3: Measured-grid promotion + library warm-up

As a user,
I want my whole existing library upgraded to measured beat grids and phrase maps in the background,
So that phrase-aligned, true-downbeat mixes work for every track — not only newly analyzed ones (ENH FR-1, FR-2, FR-4, FR-5; UJ-1, UJ-3).

> **Added 2026-10-28** (`sprint-change-proposal-2026-10-28.md`, from the Story 7.2 code-review decision; AD-27 amendment).

**Acceptance Criteria:**

**Given** a cached track whose committed grid is a BPM-only / legacy / low-confidence fallback,
**When** it is inactive (not on any deck, not the committed/armed next track, not referenced by an in-flight mix cycle) and a capture yields a grid with confidence ≥ `BeatGridDerivation.MIN_CONFIDENCE`,
**Then** the committed `beatGrid`, `beat_grid_doc` (MEASURED), phrase map and outro are replaced in **one atomic, expected-row-guarded write**, all derived from the same capture (AD-27 amendment).
**And** an Off-Grid Intro track's bar 1 resolves to the true Downbeat after promotion, and its phrase boundaries fall on bar lines of the promoted grid (ENH FR-2, FR-4).
**And** a track that becomes active (loaded/committed/armed) while its capture is in flight discards the result — a live or about-to-load deck's grid never changes underneath it (AD-14, AD-28).
**And** a capture below confidence keeps the existing grid, records a LOW_CONFIDENCE marker, leaves no completed phrase map built on an untrusted grid, and is not analysis-pending (AD-27, ENH FR-7).
**And** promotion never runs BPM/key detection and never reads or writes MP3 tags (ENH NFR-E).
**And** a background warm-up queue processes un-promoted tracks on the existing analysis lane at lowest priority, paced and pre-emptible by required analysis, ordered nearest-to-play first (picker ranking against the playing track, then library order), deduplicated with existing structure-refresh jobs; it runs during a live set without stalls, underruns or dead air (ENH NFR-A, SM-C1).
**And** each track is attempted a bounded number of times — a completed outcome (promoted or low-confidence) is never retried endlessly, and the queue converges (SM-C1).
**And** the picker's scoring, pool, no-repeat and the AD-8 commit gate are unchanged; promotion affects only the grid/structure a later load uses (ENH FR-8).
**And** behaviour is identical on Android and Windows, verified by a shared desktop-JVM + Fold7 ART test suite, with per-track promotion cost measured on the Fold7 (ENH NFR-B, NFR-C).

### Live-mix run-up correction — approved 2026-10-31

Source: `sprint-change-proposal-2026-10-31.md`, produced/approved through `bmad-correct-course`.
Scope: live mixing only; no full production restart repair, detector/picker/tag changes or UI rollback.
The existing 3.10/7.1–7.3 developer specifications remain historical; the following stories implement
the explicit superseding live contract after architecture/delivery review.

### Story 7.4: Frame-committed blend delivery and genuine origins

As a user,
I want releases and complete gain/EQ phases to execute at committed frames even when the controller is busy,
So that a late control tick cannot make my mix jump.

**Acceptance Criteria:**

**Given** a bounded committed release/gain/EQ program,
**When** the controller is delayed across release/phase boundaries,
**Then** both render engines execute targets at their audio frames using fixed storage (AD-2/14/20).
**Given** advanced/different per-deck origins or re-arm,
**When** scheduling,
**Then** genuine paired positions and remaining distances are used, without frame0 reset or consumed tempo/jog-history repricing (AD-25/28).
**Given** reached/late/stalled/EOS observations,
**When** cleanup runs,
**Then** outcomes are distinct and no invented deadline is presented as reached.
**Given** per-control override and three-second hand-back,
**When** the control resumes,
**Then** current values ramp to original endpoints without a phase snap or premature handoff (AD-4).
**Given** legacy/manual snapshots and absent new optional fields,
**When** consumed,
**Then** units/default behavior remain compatible; 7.5 alone activates the new audible-intro policy, and full restart repair is not claimed.
**Given** both target render/frame/PCM evidence,
**When** validated,
**Then** boundaries and callback discipline are verified; missing physical evidence remains explicitly unperformed.

**Gate:** architecture review must finalize the bounded delivery/origin contract before development.

### Story 7.5: Audible run-up windows and truthful committed markers

As a user,
I want the incoming intro to blend gradually across a safe full or extended window,
So that the audible handoff and displayed window agree.

**Prerequisite:** approved canonical amendments and Story 7.4 delivery/origin contract.

**Acceptance Criteria:**

**Given** usable run-up/selected duration and feasible runway,
**When** planning/executing,
**Then** distinct S/A/E and total D=max(W,R) apply; intro gain/EQ are active and handoff is not before the aligned steady beat.
**Given** an earlier full/extended phrase or bar fit and a later short fit,
**When** choosing,
**Then** full/extended classes win before compression while preserving the outgoing safe ceiling.
**Given** impossible runway or invalid/weak optional signals,
**When** degrading,
**Then** reasons are explicit without looping, trimming, pool shrinkage or new analysis waits.
**Given** a committed deck/track/generation decision,
**When** either UI view projects timing,
**Then** actual source-frame S/A/E are shown in the existing strip and stale markers clear; uncommitted previews are clearly estimates.
**Given** current mix patterns, tempo/re-arm and user controls,
**When** rendering,
**Then** complete gain/EQ curves remain continuous and use actual incoming progress, not a shifted zero-origin assumption.
**Given** the same pool/analysis and both-target evidence,
**When** compared,
**Then** picker/no-repeat/tag behavior is unchanged and timing/parity claims match the evidence actually collected.

**Preservation:** approved T/+above- controls, jog sizes, header time, themes, progress-line end=track end and mode gating remain unchanged; no new panels/controls or Android Auto clutter.

<!-- ============================================================================
     OWNER GRID/CUE EDITOR INCREMENT (added 2026-11-11)
     Source: prds/prd-OCBP Auto Mixer-2026-11-10/ (prd.md + addendum.md)
     Architecture: ARCHITECTURE-SPINE.md AD-29/AD-30 (2026-11-11 amendment)
     UX: ux-OCBP Auto Mixer-2026-11-10/ (DESIGN.md + EXPERIENCE.md, UX-DR26-35)
     Feature input: implementation-artifacts/deferred-work.md ("per-track grid/cue
     visual editor, 2026-11-10") + the CAP-1 spot-check evidence
     (cap1-spotcheck-listen-sheet / cap1-lead-investigation, 2026-11-10).
     Increment-local IDs are OGC FR-n / OGC NFR-n (the PRD's local bare FR-n).
     ============================================================================ -->

## Owner Grid/Cue Editor Increment — Per-Track Grid/Cue Visual Editor

This increment ships the owner-facing calibration instrument the CAP-1 spot-check session
called for: a visual grid/cue editor that makes the owner's ear the direct ground truth for
each track's **Effective Grid** and **Owner Cue Point**. It is the "per-track
owner-calibration lane" floated for the 65 meter/fit-phase class, generalized to the three
diagnosed failure classes (which-bar: 231/176/977/100; meter/fit-phase: 65/13/126; 68
unresolved) — and it picks up the 2026-10-18 PRD §6 "no manual grid editing" non-goal under
that PRD's recorded revisit condition ("if the automatic grid proves unreliable on specific
library items"), now confirmed. Verbal listening is retired as the calibration instrument;
the parked candidate A/B round keeps diagnostic value only. Everything is **owner-facing and
timing-only**: the picker, the no-repeat pool, and the AD-8 commit gate are untouched; a
track with no owner documents schedules byte-identically to pre-editor behavior. Suggested
epic slot: **Epic 8** (`8-1-owner-grid-cue-editor` and successors).

### Functional Requirements (increment)

- **OGC FR-1** The editor renders the Waveform Overlay for the opened track on the Editor
  Overlay: grid lines from the Effective Grid (owner calibration visible immediately),
  phrase blocks from the phrase map, Mix-Out marker from the outro doc when present,
  presence-gated (no placeholders), UX tokens by name, no automation-glow semantics,
  accessibility floor; waveform drag/scrub positions the editor's own view and audition
  point and never writes a live deck control (UX-DR22 composition by construction).
- **OGC FR-2** The editor opens from (a) the deck waveform area of a loaded deck and (b) a
  library row, on the unfolded view of both targets (folded hosts no editor, UX-DR19/20);
  both entries open the same Editor Overlay; deck entry disabled with no track loaded;
  folding mid-edit prompts save-or-discard, never silent loss.
- **OGC FR-3** Bar-Index Nudge — re-anchor the Effective Grid by whole bars (select a bar
  line, set it as bar 1); interval unchanged; persists as the Grid Calibration Doc with the
  Owner-Authored Marker + provenance; engine grid doc preserved; dependent docs (phrase map
  geometrically re-based, outro untouched) consistent in the same atomic write; the owner
  grid is trusted — no confidence fallback. (Which-bar class: 231/176/977/100.)
- **OGC FR-4** Beat-Phase Rotate — shift the Effective Grid's anchor by ±1 beat or ±½ beat;
  interval unchanged; same persistence/consequences as FR-3. (Meter/fit-phase class:
  65/13/126 — "musical 1 = committed bar line − 1 beat".)
- **OGC FR-5** Interval Micro-Stretch — adjust the bar interval within the AD-29 drift-scale
  bound (±2%); interval + anchor persist; all bar/beat positions re-derive. (Rare
  tempo-drift case; no member in the current evidence set.)
- **OGC FR-6** Suggest affordance — candidate set = the groove-scan's mass-gated candidate
  bars PLUS the steady-start bar-0 line (the position class the establishment rule never
  re-picks: 100/977); reads persisted candidates, never triggers analysis at edit time;
  legacy rows show it disabled with microcopy; free placement (any bar line) always
  available; applying a candidate is a normal calibration; auditioning one is a normal
  Audition; Suggest proposes, the owner disposes.
- **OGC FR-7** Owner Cue Point authoring — set/adjust/clear a per-track cue snapped to the
  Effective Grid's bar lattice; persists as the Cue Doc (exact owner frame + snapped
  bar/phrase reading + Owner-Authored Marker); one cue per track; clearing removes;
  re-snaps on grid change; the stored exact frame never silently moves.
- **OGC FR-8** Preferred Transition Start — when the playing (outgoing) track carries a cue,
  the scheduler anchors the blend's Alignment Point at the cued position (S = A − R by
  construction), within AD-28's precedence: honored iff the full/extended envelope
  (D = max(selected window, run-up)) completes at/before the Mix-Out ceiling; an early cue
  moves the whole envelope earlier at the same duration; a compression-only cue is not
  honored (deferred wholesale); a no-viable-envelope cue is not honored; every not-honored
  outcome + reason recorded; a track without a cue schedules exactly as today; the cue
  affects timing only — the pick is unchanged.
- **OGC FR-9** Audition — from the editor, the track loads fresh onto a deck carrying the
  current in-editor Effective Grid (saved or unsaved transient) and plays from the chosen
  position (cursor, marker tap, or Suggest chip); normal engine path (load + transport +
  existing seek); a merely-playing deck confirms before restarting; unavailable with
  microcopy while the track anchors an armed/in-flight mix cycle; no new audio-path surface.
- **OGC FR-10** Ownership — edits flow as AD-3 commands (UI pure projection); the
  Never-Overwritten Rule: re-derivation, warm-up promotion, and re-analysis never overwrite
  or clear an owner-authored document, promotion updates engine docs only; owner rows
  validate against the Effective Grid (never the committed column), and the owner-re-based
  phrase document is protected by the same rule; an edit on an active track applies at the
  track's next load and never re-plans an armed/in-flight cycle mid-flight; writes are
  control-thread-only; BPM/key tags unchanged; no Analysis Version bump.
- **OGC FR-11** Persistence — one Grid Calibration Doc + one Cue Doc per track; latest
  calibration wins; clearing removes; atomic, expected-row-guarded writes (the 7.3
  pattern) that survive kill/restart.
- **OGC FR-12** MixPlan recording — when the playing track carries a cue, the plan records
  whether it was honored and, if not, the reason; an owner-calibrated Effective Grid is
  reflected in the plan's grid provenance; replay/inspection shows the owner signals
  exactly as the engine saw them (AD-6).
- **OGC FR-13** Uncalibrated tracks unchanged — no owner documents → scheduling, pick,
  no-repeat pool, and the AD-8 commit gate identical to today (no behavior delta, no
  performance delta); the picker's eligible pool never depends on owner documents; enabling
  the feature adds no work to the audio path for uncalibrated tracks.

### NonFunctional Requirements (increment)

- **OGC NFR-A** Identical behavior on Android (unfolded) and Windows (extends MVP NFR-1);
  one shared composeApp surface, platform-specific entry wiring only.
- **OGC NFR-B** Owner documents are additive, presence-gated sidecar documents on the
  versioned analysis row — no Analysis Version bump (AD-26/ENH NFR-D precedent); the
  sidecar schema stays stable; writes are control-thread-only (AD-9/14/26).
- **OGC NFR-C** BPM/key MP3 tag read/write behavior unchanged; owner edits are sidecar-only
  (ENH NFR-E precedent).
- **OGC NFR-D** The editor never blocks the audio path: a live set continues through
  editing with no stalls, underruns, or dead air; a live deck's grid never changes
  underneath it (Story 7.3 discipline).
- **OGC NFR-E** UX-DR1–5 tokens throughout; the UX-DR23 accessibility floor applies; UX-DR25
  microcopy voice.

### Additional Requirements (increment, from Architecture)

- **AD-29** Owner-authored grid/cue documents are **additive, presence-gated nullable
  documents** on the versioned `analysis` row (`owner_grid_calibration_doc` / `owner_cue_doc`,
  the `waveform_overview` precedent) — **no `CURRENT_VERSION` bump**; the **Owner-Authored
  Marker** keys the hard **Never-Overwritten Rule** (extends Story 7.3's discard-on-active
  discipline); **Effective Grid resolution** = owner calibration when present (trusted, no
  confidence fallback) else the engine's committed grid, resolved into `DeckState` **at load**,
  never a live mutation; an owner calibration **re-bases the phrase map geometrically** in the
  same atomic expected-row-guarded write (no raw signals, no analysis pass — AD-26's
  raw-signals-not-persisted rule stands); the outro Mix-Out Point survives re-basing;
  owner rows **validate against the Effective Grid**, and the owner-re-based phrase document is
  protected; the audition's **unsaved-grid transient** rides the load command (kill/restore
  restores as loaded; audition never writes the sidecar); **Suggest candidates** (mass-gated
  scan candidates + the steady-start bar-0 line) persist at capture as an additive
  fingerprint-stamped doc of already-computed data — no new detector output, no bump;
  micro-stretch is bounded to **±2%** of the current bar interval; control-thread-only writes;
  no tag writes.
- **AD-30** The Owner Cue Point is a **Preferred Transition Start** inside AD-28's precedence:
  the scheduler anchors A at the cued phrase/bar (S = A − R by construction; exact-S honoring
  would break the lattice candidate set); **honored** iff the full/extended envelope
  D = max(W, R) completes at/before the Mix-Out ceiling C (ceiling hard, Mix Window a default
  duration never a floor); an early cue moves the whole envelope earlier at the same duration;
  a **compression-only cue is not honored** (compression-honoring deferred wholesale); a cue
  with no viable envelope is not honored; a non-boundary cue anchors A at the **cue's own bar
  line** (bar-lane — the phrase-over-bar preference governs only the uncued default search);
  every not-honored outcome + reason is recorded in **MixPlan** (AD-6, the AD-28 Recorded
  clause pattern) along with owner-grid provenance; the cue affects **timing and exit only** —
  picker scoring, no-repeat pool, and the AD-8 commit gate are untouched; a track without
  owner documents schedules byte-identically to pre-editor behavior; the cue is a
  **control-thread read**, never in the audio-facing `DeckState`/`MixerState` (AD-14/AD-28).

### FR Coverage Map (increment)

- OGC FR-1, FR-2: Epic 8 — Editor surface + entries (UX-DR26/27)
- OGC FR-3, FR-4, FR-5: Epic 8 — Grid calibration primitives + persistence (UX-DR28/29/30)
- OGC FR-6: Epic 8 — Suggest affordance (UX-DR31)
- OGC FR-7: Epic 8 — Cue authoring (UX-DR32)
- OGC FR-8: Epic 8 — Preferred Transition Start in the AD-28 scheduler (AD-30)
- OGC FR-9: Epic 8 — Audition (UX-DR33)
- OGC FR-10–13: Epic 8 — Ownership, persistence, MixPlan recording, uncalibrated-unchanged
- OGC NFR-A–E: span Epic 8 (AD-29/30, AD-18/19/26)

## Epic List (increment)

### Epic 8: Owner Grid/Cue Editor
A visual editor overlay makes the owner's ear the direct ground truth for each track's beat
grid and transition cue: calibrate per failure class, author the cue, audition through the
engine, save — and the scheduler honors the cue below the Mix-Out ceiling while uncalibrated
tracks behave exactly as before.
**FRs covered:** OGC FR-1–13 (+ OGC NFR-A–E)

---

## Epic 8: Owner Grid/Cue Editor

A visual editor overlay makes the owner's ear the direct ground truth for each track's beat
grid and transition cue: calibrate per failure class, author the cue, audition through the
engine, save — and the scheduler honors the cue below the Mix-Out ceiling while uncalibrated
tracks behave exactly as before.
**FRs covered:** OGC FR-1–13, OGC NFR-A–E; governed by AD-29/AD-30; specified by UX-DR26–35
(`ux-OCBP Auto Mixer-2026-11-10`).

**Prerequisite:** Epics 6 & 7 `done` — the sidecar carries derived structure (6.1–6.4), the
measured-grid promotion/warm-up lane (7.3) is landed, and the frame-position scheduler with
its delivery/origin contract (7.1/7.4/7.5) is `done`.

### Story 8.1: Editor overlay + waveform canvas + entries

As a user,
I want to open a visual grid editor on any analyzed track and see the committed grid drawn
over its waveform,
So that I can see where the engine believes bar 1 is before I judge it with my ear.

**Acceptance Criteria:**

**Given** an analyzed track (waveform + grid docs present),
**When** I activate the deck entry (a ≥48dp edit-grid icon at the end of the deck's waveform
strip, unfolded view) or the library entry (a trailing ≥48dp edit-grid icon on the library
row; the row's tap-to-load behavior is unchanged, UX-DR18),
**Then** the same Editor Overlay opens on that track (OGC FR-2, UX-DR26).
**And** the folded view hosts no editor entry (UX-DR19/20); the editor cannot be opened
folded, and folding while it is open with unsaved edits prompts save-or-discard — owner edits
are never silently discarded (OGC FR-2 assumption).
**And** the deck entry is disabled with microcopy when no track is loaded, and both entries
are disabled while the track has no waveform/grid yet (analysis incomplete) — the editor
never triggers analysis at edit time (OGC FR-2/FR-6, AD-29).
**Given** the overlay open,
**When** the canvas renders,
**Then** it draws the track's `waveform_overview` with the Effective Grid as beat ticks and
bar lines, the phrase map as phrase blocks, the anchor (Downbeat) marker, and —
presence-gated — the Mix-Out marker, the cue marker, and the owner-calibration marker; a
track with no phrase map or outro renders only the elements present, no placeholders
(OGC FR-1, UX-DR27).
**And** all colors/spacing/shape/typography reference the inherited token names (UX-DR1–5),
the editor never wears the automation-glow semantics, and flat tonal layering holds (no drop
shadows).
**And** pan (drag) and zoom (pinch/wheel) work; tapping a position sets the audition cursor
snapping to the nearest grid element with the snap target highlighted; the position readout
shows bar · time in tabular `display` numerals (UX-DR27, OGC FR-1).
**And** waveform drag/scrub inside the editor positions the editor's own view and audition
point only — it never writes to a live deck control (UX-DR22 composition, addendum §C).
**And** the header shows the OWNER SET / ENGINE badge with a bordered-ring dirty dot when
unsaved edits exist (UX-DR34), and the ghost engine-grid comparison toggle shows the
committed engine grid dashed beneath the Effective Grid (approved assumption).
**And** TalkBack labels carry role + state ("Bar 1 marker, owner set", "Audition, disabled,
track mid-transition"); marker identity is never color-only; all editor controls are ≥48dp;
focus order is header → canvas → readout → grid primitives → cue → Suggest → audition →
save/revert (UX-DR23, OGC NFR-E).

### Story 8.2: Owner calibration storage + Effective Grid resolution

As a user,
I want a saved calibration to become the track's true grid and never be overwritten by
re-derivation or promotion,
So that what my ear confirmed is what the engine schedules against, permanently.

**Acceptance Criteria:**

**Given** a calibration (any combination of bar-index nudge, beat-phase rotate, interval
micro-stretch within the AD-29 ±2% bound),
**When** it is saved,
**Then** it persists as the track's `owner_grid_calibration_doc` — additive, presence-gated,
nullable on the versioned `analysis` row with **no `CURRENT_VERSION` bump** — carrying the
calibrated anchor and interval in source-file frames at the 48 kHz anchor, the
Owner-Authored Marker, and provenance (primitives applied, prior grid fingerprint,
timestamp) (OGC FR-3/4/5, AD-29).
**And** the engine's committed grid document is preserved untouched; the Effective Grid
becomes the owner grid and is trusted — no confidence fallback, no AD-8 wait (the owner is
the confidence) (AD-29).
**And** the phrase map is re-based **geometrically** in the same atomic,
expected-row-guarded write — boundaries = owner anchor + block·4·bar, labels/block indices
retained, no raw signals and no analysis pass; the outro document's Mix-Out Point (a
source-frame audio position) is unchanged (AD-29, OGC FR-3).
**And** on an owner-calibrated row, dependent-document validation and every
refresh/promotion write path (the 7.3 write template) evaluate against the **Effective
Grid**, never the committed engine column; the owner-re-based phrase document carries
owner-rebase provenance and is never replaced except with a re-base consistent with the
Effective Grid (AD-29).
**Given** the calibrated track,
**When** it is next loaded,
**Then** `DeckState`/`beatGrid` resolve from the Effective Grid at load
(generation-guarded) — never a live mutation; a merely-playing deck keeps its loaded grid
until that next load (AD-29, OGC FR-10).
**And** an edit saved while the track is active (loaded/committed/armed/in-flight capture)
never mutates a live deck's grid, applies at the track's next load, and never re-plans an
armed or in-flight mix cycle mid-flight (the 7.3/AD-27 discard-on-active discipline extended
to owner edits) (OGC FR-10).
**And** one Grid Calibration Doc + one Cue Doc per track; the latest calibration wins;
clearing removes; writes survive kill/restart (OGC FR-11).
**And** edits flow as commands through the AD-3 pipeline (the UI is a pure projection);
writes are control-thread-only (AD-9/14/26); BPM/key tag behavior is unchanged and owner
edits are never written to tags (OGC FR-10, OGC NFR-B/C).
**Given** a track with no owner documents,
**When** the engine schedules or the warm-up/promotion lane runs,
**Then** behavior is byte-identical to pre-editor behavior — scheduling, pick, no-repeat
pool, AD-8 commit gate, promotion eligibility all unchanged (OGC FR-13).

### Story 8.3: Calibration primitives UI + audition

As a user,
I want the three adjustment primitives and an audition button in the editor,
So that I can fix a grid by failure class and hear the corrected downbeat immediately.

**Acceptance Criteria:**

**Given** the editor open on a track,
**When** I select a bar line and press SET AS BAR 1,
**Then** the anchor re-renders as a preview (canvas, phrase blocks, and cue re-snap
immediately; dirty dot appears) — select-then-act, never free-drag on the grid (UX-DR28,
OGC FR-3).
**And** ±1 BAR buttons nudge the anchor by whole bars; −1/+1/−½/+½ BEAT buttons rotate the
anchor within the bar (UX-DR29, OGC FR-4); the micro-stretch control adjusts the interval
only within the ±2% bound with a delta readout (UX-DR30, OGC FR-5, AD-29).
**And** primitives may be combined in one edit (the 65 truth is a nudge plus a 1-beat
rotate); the stored calibration records the primitives applied and the resulting anchor
(OGC FR-3/4).
**And** SAVE commits through the AD-3 command pipeline; REVERT restores the last saved
state; while the track is merely loaded/playing, a save lands on its next load and the
microcopy says so (UX-DR35, OGC FR-10).
**Given** a chosen position (editor cursor, cue or anchor marker tap, or later a Suggest
chip),
**When** I press AUDITION,
**Then** the track loads fresh onto a deck carrying the current in-editor Effective Grid
(saved or unsaved transient) and plays from that position through the normal engine path
(load + transport + existing seek) — no separate preview pipeline (OGC FR-9, AD-29
transient).
**And** the deck policy is a free deck if one exists, else the deck already holding the
track — restarting a merely-playing deck confirms first ("Deck 1 will restart at the
cursor."); while the track anchors an armed or in-flight mix cycle, AUDITION is disabled
with microcopy (UX-DR33, OGC FR-9).
**And** during audition the editor cursor stays at the audition start (the deck's own
waveform strip and progress line show live position); no new audio-path surface is created
(UX-DR33).
**And** TalkBack labels and ≥48dp targets hold for every primitive; microcopy follows
UX-DR25's voice (UX-DR23, OGC NFR-E).

### Story 8.4: Suggest affordance — persisted scan candidates

As a user,
I want the groove-scan's candidate bar positions surfaced in the editor for A/B,
So that likely bar-1 positions are one audition away instead of a research session.

**Acceptance Criteria:**

**Given** a track whose structure capture ran,
**When** the editor opens its Suggest strip,
**Then** the candidates are the groove-scan's mass-gated candidate bars **plus the
track's steady-start bar-0 line** — the position class the establishment rule structurally
never re-picks (the 100/977 truth class) (OGC FR-6, AD-29).
**And** the candidates persist at capture time as an additive, engine-derived,
fingerprint-stamped document of **already-computed** data (the 6.1 `GrooveScanTrace`
mass/gate output) — no new detector-side output, no `CURRENT_VERSION` bump, no raw signals
persisted (AD-29).
**And** Suggest reads persisted candidates only and never triggers a new analysis pass at
edit time; a row without persisted candidates (every pre-increment row) shows the strip
disabled with microcopy — no silent empty state (OGC FR-6, AD-29).
**And** each chip is labeled bar · relative mass in `meta`; tapping a chip auditions that
candidate (the Story 8.3 path); APPLY applies it as a normal calibration (same document,
same rules, saved only on SAVE) (UX-DR31).
**And** Suggest proposes; the owner disposes — no auto-apply; free placement on any bar
line is always available and remains the ground-truth path (UX-DR31, OGC FR-6).

### Story 8.5: Owner Cue Point authoring

As a user,
I want to mark where transitions out of a track should preferentially start,
So that the engine blends from my preferred phrase, not its default pick.

**Acceptance Criteria:**

**Given** the editor open on a track,
**When** I tap a position and press SET CUE,
**Then** the cue is snapped to the containing bar line of the Effective Grid, the
`accent-active` cue marker appears, and the microcopy announces the snapped reading
("Cue set at bar 24.") (UX-DR32, OGC FR-7).
**And** the cue persists as the `owner_cue_doc` — additive, presence-gated, Owner-Authored
Marker, carrying the exact owner position (source frames at the 48 kHz anchor) and its
snapped bar/phrase reading; atomic, expected-row-guarded, restart-safe (OGC FR-7, AD-29).
**And** CLEAR CUE removes the Cue Doc (absence = no preference); re-setting replaces it
(one cue per track) (OGC FR-7).
**And** when the grid changes (a new calibration), the cue's bar/phrase reading is
recomputed against the new Effective Grid in the same atomic write; the stored exact frame
never silently moves (OGC FR-7).

### Story 8.6: Preferred Transition Start in the AD-28 scheduler

As a user,
I want the engine to honor my cue whenever it is safe,
So that transitions out of the track start where I marked without losing the safe envelope.

**Acceptance Criteria:**

**Given** a playing (outgoing) track carrying an owner cue,
**When** the scheduler plans the next transition,
**Then** the cued position is the preferred Alignment Point candidate: A anchors at the
cued phrase/bar and the Audible Blend Start follows at S = A − R by construction — exact-S
honoring is not attempted (it would break the lattice candidate set) (OGC FR-8, AD-30).
**And** the cue is honored iff the anchored envelope uses the full/extended duration
D = max(selected window, incoming run-up) and completes at/before the Mix-Out Point
ceiling — the ceiling stays hard and the Mix Window remains a default duration, never a
floor (OGC FR-8, AD-30).
**And** an early cue (earlier than the default pick) moves the whole envelope earlier at
the same duration — the handoff completes earlier; it does not extend the envelope to the
ceiling (OGC FR-8).
**And** a cue that only admits genuine compression is NOT honored while the full/extended
class always wins (compression-honoring deferred wholesale); a cue anchoring no viable
envelope (past the ceiling, or leaving less runway than the minimum-envelope floor
requires) is NOT honored; every not-honored outcome is recorded with its reason (OGC FR-8,
AD-30).
**And** when the cued position is not itself a Phrase Boundary, A anchors at the cue's own
bar line (bar-lane class) — the phrase-over-bar preference governs only the uncued default
search (AD-30).
**And** the MixPlan records whether the cue was honored and, if not, the reason, plus the
owner-grid provenance of any plan scheduled on the Effective Grid; plan replay/inspection
shows the owner signals exactly as the engine saw them (OGC FR-12, AD-6).
**And** a track without a cue schedules byte-identically to pre-editor behavior; the
picker's scoring, the no-repeat pool, and the AD-8 commit gate are untouched; the cue is a
control-thread read — never mixed into the audio-facing `DeckState`/`MixerState` and never
a live mutation across the lock-free boundary (OGC FR-8/13, AD-30).

### Story 8.7: Failure-class regression + cross-target parity

As a user,
I want the editor proven against the diagnosed failure classes and identical on both
targets,
So that calibration actually fixes my library and everything I learn on one target works on
the other.

**Acceptance Criteria:**

**Given** the diagnosed CAP-1 class tracks as fixtures,
**When** the regression suite runs,
**Then** a control track (166-class, rule-correct) with no calibration schedules
byte-identically — calibration is a no-op unless the owner acts (OGC FR-13, SM-C1).
**And** a which-bar calibration (231/176 signature: anchor ~13 bars before the audible
groove) moves the Effective Grid's anchor to the owner-selected bar and the next plan's
alignment lands there; a meter/fit-phase calibration (65/13/126 signature: combined
bar-index nudge + 1-beat rotate) lands the plan on the owner's bar-line − 1 beat position
(SM-1, OGC FR-3/4).
**And** every plan scheduled on an owner-calibrated grid carries the owner-grid provenance,
and every cue decision carries honored/not-honored + reason (OGC FR-12, SM-2's honored
totality among viable-envelope cues).
**Given** a live set running,
**When** the owner edits, saves, and auditions during the set,
**Then** there are no stalls, underruns, or dead air, and no live deck's grid changes
underneath it; audition on a merely-playing deck restarts only after the owner's explicit
confirm (OGC NFR-D, SM-3, OGC FR-9).
**And** micro-stretch beyond ±2% is rejected by the bound (OGC FR-5, AD-29).
**Given** the full feature set,
**When** the parity acceptance run executes on Windows 11 and the Fold7 (unfolded),
**Then** entries, canvas rendering, primitives, Suggest, cue, audition, save/revert, and
the fold-mid-edit prompt behave identically on both targets (OGC NFR-A, MVP NFR-1); any
parity gap is fixed in `sharedCore` first, never papered over with a platform branch
(AD-3/AD-18).


