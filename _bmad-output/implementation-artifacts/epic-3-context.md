# Epic 3 Context: Hands-Free Auto-Mix Engine

<!-- Generated from planning artifacts. Regenerate with compile-epic-context if planning docs change. -->

## Goal

Build the hands-free brain of the mixer: given a playing deck and the filtered library, the engine picks the best next track (BPM range + Camelot harmony), schedules every transition on the music's own grid via frame-position targets, runs the volume envelope through per-deck gain, and loops deck-to-deck indefinitely without dead air or trainwrecks. Every decision is recorded as a replayable MixPlan, user overrides are honored, and the engine state serializes to a stable versioned contract so a later session resumes at the same musical point. Success: a ~45-minute hands-free Drum & Bass set with no trainwreck and no jarring edit.

## Stories

- Story 3.1: Harmonic + BPM picker
- Story 3.2: Beat grid + bar/phase scheduling
- Story 3.3: MixPlan + commit gating + survival
- Story 3.4: Transition scheduling + volume envelope
- Story 3.5: Continuous auto-DJ loop
- Story 3.6: Override support — skip the pick or force a track
- Story 3.7: Versioned MixerState + MixPlan serialization contract

## Requirements & Constraints

**Picking:** Candidates come from the active library filter, minus no-repeat-pool exclusions, minus tracks undecodable on the running target, minus the currently playing track (never a fallback). Best = BPM within ≈±8–10% of the playing deck AND harmonically compatible on the Camelot wheel (same key; ±1 number same letter; same number opposite letter). In-range but non-harmonic candidates are eligible yet rank below every harmonic match; no harmonic fit at all falls back to BPM + no-repeat. No track repeats until everything in the filtered pool has played, then the pool resets and cycles. The pool store is unbounded — the picker owns purging/bounding it. A candidate lacking analysis (no BPM/key) is analysis-pending: scored last-resort only, never committed.

**Commit gating:** commit requires full analysis. When the pool is thin, wait bounded for the nearest completing analysis with a visible loading state — never commit unanalyzed. A load timeout/failure at commit is candidate failure, not a hang: fall through to next-best and record the attempt as failed in the MixPlan.

**Survival:** when nothing good fits, soften stepwise (widen BPM tolerance, then key tolerance) and pick the least-bad; the set stays alive and the current track is never the fallback. A fully exhausted pool surfaces an exhausted state instead of dead air.

**Transitions:** start on a bar at a phrase start aligned to the playing pattern; envelope = incoming low → near parity → outgoing fade. Default mix window 8 bars (~10–12 s at 174 BPM); fade-length buttons live-adjust upcoming transitions only, never retroactively. MVP structure scope is BPM + key + beat grid + bar-phase; true phrase/structure detection is post-MVP.

**Continuity:** the auto-DJ alternates decks continuously with no dead air; when a transition completes, the next mix cycle starts immediately on the freed deck.

**Overrides:** skip discards the pick and re-picks at the next bar boundary; a mid-transition skip aborts the envelope first. Force-a-track plays now regardless of score and is recorded as an override in the MixPlan. Both update the no-repeat pool.

**Serialization groundwork:** MixerState + MixPlan timeline + per-control automation-engaged flags round-trip losslessly through a versioned, frozen schema. Progress is stored as time-in-current-track + mix-timeline position (never absolute frame count) so restore re-anchors onto a fresh timeline, including mid-transition snapshots.

## Technical Decisions

- Hybrid engine: a pure deterministic decision core on the control thread computes the mix as frame-position targets; the real-time callback only reads committed snapshots and interpolates committed segments — it never originates a target.
- The master frame clock (monotonic frame counter advanced by the audio callback) owns all timing; musical positions convert to frame targets using committed tempo. Never wall-clock; the control thread publishes event-driven, never on a polling cadence.
- One authoritative MixerState: user input and automation both emit commands into one pipeline applied by a single reducer; UI is a pure projection. User input wins per control — a touch aborts that control's automation; after 3 s idle, automation re-engages with a ramp from the current value back onto the original musical schedule (arrival time invariant). Jog is phase-only and never aborts tempo/BPM-lock automation.
- MixPlan is a first-class artifact recording each cycle's decision inputs (pool → filter → score → choose → commit); inspectable, serializable, replayable, persisted.
- The transition envelope lives on a per-deck gain stage between EQ and mixer — an internal render-graph node, not a new user-facing knob; the crossfader is never automation-driven.
- Incoming playback is tempo-shifted to the playing BPM via the SoundTouch bridge (pitch-preserving); SoundTouch's ~100 ms processing latency is a fixed pipeline constant the clock schedules around.
- Analysis data has one source: the versioned sidecar read via the analysis repository. The engine never opens decode rings or sidecar files directly; a track without sidecar data is not scheduled on until analysis lands.
- All persistence uses kotlinx.serialization; the serialized engine-state schema is versioned and frozen once consumers exist.
- Underrun policy: emit silence while the clock keeps advancing — no replan, no hold.

## UX & Interaction Patterns

- Automation glow (accent-active halo) marks exactly the controls automation currently drives — true-state, never decoration; EQ bands wear it during envelopes; master volume and crossfader never do.
- Mix-window buttons: ≥48dp chips, raised-surface idle / brand-accent selected, default label "8 BARS".
- Driver-safe DJ microcopy ahead of transitions ("Next track in 8 bars."); no emojis, exclamation marks, or full sentences on the car surface.
- States to honor: analysis in flight → loading, never commit unanalyzed; pool exhausted → least-bad pick keeps the mix alive; mid-transition skip → envelope aborts, re-pick at next bar; stop = pause, always resumable; skip means advance-now identically from phone and car.

## Cross-Story Dependencies

- Hard gate: the Android instrumented audio regression harness (Story 2.17, Prep H) must be done before Story 3.1 starts.
- Stories 3.1–3.4 were reframed (2026-08-17 sprint change proposal) onto Epic 2 prep foundations — consume, don't rebuild: library listing with active filters, the no-repeat pool repository (with purge), the analysis repository (per-track BPM/key/sidecar loads), `Deck.canLoad()` and bounded generation-guarded `Deck.load()`, `DeckState.bpm`, the MixPlan/MixPlanRepository/PoolStateRepository data classes, the render-side `AudioEnginePort.audiblePositionFrames(deckId)` position primitive (not the decode-ahead proxy that feeds the progress line), the validated-but-unwired SoundTouch bridge, and the seeded no-op per-deck gain seam in both engines.
- Internal flow: 3.1's picker feeds 3.3's commit gating; 3.2 builds the frame-position target mechanism that 3.4 (transitions) and 3.5 (loop) consume; 3.7 freezes the serialization contract Epic 4's session restore and Android Auto stories compile against.
