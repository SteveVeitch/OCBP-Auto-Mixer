---
title: OCBP Auto Mixer — PRD
status: final
created: 2026-08-13
updated: 2026-10-31
---

# OCBP Auto Mixer — Product Requirements Document

## Overview

An automatic DJ that runs on Android (Samsung Galaxy Z Fold7) and Windows 11 with
functionally identical behavior on both. You pick the music and the tempo; the app
beat-matches, phrase-aligns, and crossfades tracks hands-free, indefinitely. Windows is the
dev/test machine; the Fold7 is the deployment target.

Success is defined as: **a 45-minute hands-free session mixing Drum & Bass for roughly an
hour, with no trainwreck and no jarring edit.**

## User journeys

- **UJ-1 — Load the first tune.** Open the app, select Deck 1, choose a library, filter
  songs dynamically by existing MP3 tags, pick a track, set the tempo (BPM-based), play.
- **UJ-2 — Prep Deck 2.** Move to Deck 2 (library and filter carry over), pick a track; the
  tempo auto-locks to the playing deck's BPM. Overridable: CDJ-style tempo slider,
  speed-bump buttons (slider reflects the bump), and jog buttons that nudge phase only,
  without changing playback BPM.
- **UJ-3 — Auto-DJ takes over.** With a track playing, the app chooses the next tune unless
  overridden (skip the pick, or force a specific track). It alternates Deck 1 → Deck 2 →
  Deck 1 forever; the freed deck is re-loaded and a mix returns to it at an appropriate
  phrase. Per-deck bass/mid/treble EQ and master volume are adjustable at any time — by user
  or automation, with the control surface always showing true state.
- **UJ-4 — The transition.** The incoming intro becomes audible gradually from the Audible
  Blend Start; its first steady downbeat reaches an Alignment Point on the playing track's
  phrase/bar pattern, BPM matched. Gain/EQ curves cover the total audible blend: incoming low
  → near parity → outgoing fades out. Blend End is no earlier than that steady beat and no
  later than the outgoing safe Mix-Out/decoded end whenever jointly feasible. When the outgoing
  deck is silent, a new track is selected for it. Genuine impossible-runway outcomes are recorded
  explicitly, not presented as a fulfilled full-window blend.
- **UJ-5 — Session continuity.** The set loops through the filtered library with no track
  repeats until the pool is exhausted, then cycles. The mix session (deck state, queue)
  survives app kill/restart and resumes where it left off — including Android Auto.

## Features & requirements

### F1. Library & filtering
- **FR-1.1** Browse a local audio library (MP3 and other files the app decodes).
- **FR-1.2** Dynamic filtering by existing MP3 tags: **Genre, Artist, Album, Year**.
- **FR-1.3** An "include all" (ignore filter) mode.
- **FR-1.4** On track load: read the BPM/key MP3 tag if present; otherwise detect from audio;
  persist the result back into the tag for reuse.

### F2. Decks & control surface
- **FR-2.1** Two decks. Unfolded Fold7 and Windows show both decks side-by-side; the folded
  Fold7 (landscape) focuses on one deck with smaller but finger-pressable controls.
- **FR-2.2** Each deck shows a fixed-size progress line filling left→right as the track
  plays (line end = track end), current/total time, and phrase markers as they are
  discovered.
- **FR-2.3** Per-deck 3-band EQ (bass/mid/treble) plus master volume. Both user and
  automation can move the EQ; whoever moves it, the control surface reflects the result.
- **FR-2.4** Crossfader: visible by default on the unfolded view. On the folded view it
  slides offscreen when idle; swipe up from the bottom of the mixer recalls it; it hides
  again after a generous delay.
- **FR-2.5** Tempo control per deck: auto-lock to the playing BPM; CDJ-style slider;
  speed-bump buttons (small, reflected on the slider); jog buttons (faster/slower, phase
  only — playback BPM unchanged).
- **FR-2.6** Per-deck manual transport: each deck exposes a START/STOP toggle and a CUE
  control (placed left of the jog) when auto-mix is disengaged. START/STOP starts/stops that
  deck; CUE (press-and-hold) plays the deck from its cue point (track start) and returns to
  cue and pauses on release. When auto-mix is engaged the shared transport cluster and the
  mix-window (16/32/64) buttons are shown instead; when disengaged they are hidden.
  *(Added 2026-10-10 — sprint-change-proposal-2026-10-10.md.)*

### F3. Auto-mix engine
- **FR-3.1** Detect BPM and establish a beat grid per track.
- **FR-3.2** Detect bars and phrases; use musical structure (intro, phrase, chorus, bridge)
  to align the incoming steady downbeat to the playing pattern's phrase/bar boundary, while
  allowing an earlier audible intro blend, and complete ahead of the outgoing coda.
- **FR-3.3** Next-track selection: within DJ-standard BPM tolerance (≈±8–10%); prefer
  harmonically compatible keys per the Camelot Harmonic Wheel (same key, ±1 number same
  letter, or same number opposite letter); fall back to BPM + no-repeat when no harmonic
  candidate fits.
- **FR-3.4** AUTO MIX distinguishes Audible Blend Start, Alignment Point and Blend End.
  Incoming intro content is mixed gradually before its first steady downbeat; that downbeat
  aligns at the playing pattern's phrase/bar Alignment Point within or at the end of the
  audible window. Gain/EQ curves follow incoming low → near parity → outgoing fade.
- **FR-3.5** Mix window: 16 bars (~22s at 174 BPM) by default; **live-adjustable via
  fade-length buttons** (16/32/64 bars) for upcoming transitions. The selection is the intended
  total audible envelope duration, including incoming run-up; extend only when the run-up
  exceeds it so a feasible handoff is not before the incoming steady beat. Prefer earlier safe
  full/extended fits before genuine compression, retaining the outgoing safe-exit ceiling.
  No extra selected window after the intro or unrequested post-beat minimum is implied.
- **FR-3.6** Override support: skip the engine's pick (next-best chosen) or force a specific
  track to play now.

### F4. Sessions & playback
- **FR-4.1** The auto-DJ runs continuously, alternating decks without dead air.
- **FR-4.2** The mix session (deck state, queue, filters) persists across app kill/restart.
- **FR-4.3** Android Auto: the app registers as a media app and appears as an icon in the
  car's media launcher, like YT Music's own icon; the set can be started/stopped hands-free
  from the car screen.

### F5. YouTube Music companion
- **FR-5.1** A small YT panel inside the deck area acts as a "third deck" on the Fold7,
  controlling the installed YT Music app via an accessibility bridge (play/pause/skip, read
  now-playing).
- **FR-5.2** Handoff: when a YT track finishes, the auto-DJ starts a proper mixed set from
  local files.
- **FR-5.3** Windows companion is parity + non-blocking only: it never fights YT Music in the
  browser and performs no audio manipulation of YT output.

## Non-goals (explicitly out of MVP scope)

- Beat-matched mixing of live YouTube Music streams (no public audio API).
- yt-dlp-style ingestion of streaming content.
- Decryption of YT Music's official offline downloads.
- Other streaming services (Spotify, etc.).
- Recording / mixing the session down to a file.

## Non-functional requirements

- **NFR-1** Functional parity between Android (Fold7) and Windows 11 at all times.
- **NFR-2** Fold7 folded/unfolded states are first-class: two-deck view when unfolded; usable
  single-deck, landscape, finger-driven controls when folded.
- **NFR-3** Analysis is on-load with caching: BPM/key detection writes to the MP3 tag so
  repeat loads are instant; library scale target starts at hundreds of files and is designed
  to scale up.
- **NFR-4** In Android Auto, the mix session continues during background/standby.

## Open items

- **Assumption (confirmed):** "test location" means Windows 11 is the dev/test machine and
  the Fold7 is the deployment target, with identical functionality — not a GPS feature.
- **Assumption:** the YT "third deck" behaves as a guest interlude — one music source outputs
  at a time (Android audio focus); the local engine stands by while YT plays and resumes on
  handoff.
- **Resolved (2026-09-01):** mix-window fine-tuning, per `sprint-change-proposal-2026-09-01.md` —
  the first real sessions showed the original 4/8/16-bar range was too short; the default and
  allowed range moved to 16/32/64 bars (default 16), deliberately capped at 64 rather than a
  higher option to limit how often a larger window pushes shorter tracks into the AD-7
  earliest-viable-boundary fallback.

- **Resolved live-mix interpretation (2026-10-31):** audible run-up is part of the blend;
  phrase alignment refers to the incoming steady-beat Alignment Point, not necessarily the
  earlier Audible Blend Start. Full/extended-fit priority and truthful committed markers are
  approved in `planning-artifacts/sprint-change-proposal-2026-10-31.md`. This follow-up preserves
  the selected control range, picker/analysis behavior and the completed UI; it does not claim
  repair of the independently incomplete production restart path.
