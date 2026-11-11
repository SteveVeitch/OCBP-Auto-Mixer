# Epic 8 Context: Owner Grid/Cue Editor

<!-- Compiled from planning artifacts. Edit freely. Regenerate with compile-epic-context if planning docs change. -->

## Goal

Ship the per-track owner calibration instrument: a modal editor drawing each track's beat grid, phrase map, and Mix-Out marker over its waveform, making the owner's ear - not the automatic detector - the ground truth for the Effective Grid and transition-start cue, because the structure lane leaves per-track anchor errors (wrong bar index, wrong beat phase, rare tempo drift) no library-wide rule can fix. Owner-facing and timing-only: the picker, no-repeat pool, and analysis commit gate are untouched; tracks without owner documents behave exactly as before.

## Stories

- Story 8.1: Editor overlay + waveform canvas + entries
- Story 8.2: Owner calibration storage + Effective Grid resolution
- Story 8.3: Calibration primitives UI + audition
- Story 8.4: Suggest affordance - persisted scan candidates
- Story 8.5: Owner Cue Point authoring
- Story 8.6: Preferred Transition Start in the scheduler
- Story 8.7: Failure-class regression + cross-target parity

## Requirements & Constraints

- Timing-only scope: the cue and calibration affect transition timing and exit only - picker scoring (harmonic-key + BPM), the no-repeat pool, and the analysis commit gate are unchanged; no-owner-document tracks schedule byte-identically to pre-editor behavior, the picker pool never depends on owner documents, and uncalibrated tracks gain no audio-path work.
- Never-Overwritten Rule: re-derivation, warm-up promotion, and re-analysis never overwrite or clear an owner-authored document; promotion updates engine docs only and the owner grid stays in effect.
- Active-track discipline: an edit on a loaded/committed/armed/in-flight track never mutates a live deck's grid - applies at next load; armed/in-flight cycles are never re-planned mid-flight; audition is disabled while the track anchors an armed/in-flight cycle.
- Live-set safety: editing never stalls the set, underruns, or dead-airs.
- One Grid Calibration Doc and one Cue Doc per track; latest calibration wins; clearing removes; atomic expected-row-guarded writes survive kill/restart.
- Cue honoring: only when the anchored envelope uses the full/extended duration (D = max(selected window, incoming run-up)) and completes at/before the Mix-Out ceiling; an early cue moves the whole envelope earlier at the same duration; compression-only and no-viable-envelope cues are not honored. Not-honored outcomes + reasons and owner-grid provenance are recorded in the MixPlan; replay shows the owner signals as the engine saw them.
- BPM/key tag behavior unchanged; owner edits are sidecar-only; the editor never triggers analysis at edit time. Identical behavior on Android (unfolded) and Windows - one shared surface, platform entry wiring only.
- Success criteria: each diagnosed failure class (which-bar, meter/fit-phase, unresolved) gets an owner-verified correction; every viable cue starts at the cue with deviations recorded; zero editing casualties while a set runs. Counter-metrics: no uncalibrated-track behavior drift; no per-edit re-analysis.

## Technical Decisions

- Storage: two additive, presence-gated, nullable docs on the versioned analysis sidecar row (waveform_overview precedent - no analysis-version bump). Grid-calibration doc: anchor + interval in source-file frames at the 48 kHz anchor, Owner-Authored Marker, provenance (primitives applied, prior grid fingerprint, timestamp). Cue doc: exact owner frame + snapped bar/phrase reading + marker.
- Effective Grid resolution: owner calibration present -> the owner grid is what the engine schedules against, trusted, no confidence fallback; absent -> the engine's committed grid. Resolves into deck state at load, generation-guarded - never a live mutation of a playing deck.
- A saved calibration re-bases the phrase map geometrically in the same atomic write (boundaries = owner anchor + block * 4 * bar; labels retained; no raw signals, no analysis pass); the outro Mix-Out Point survives unchanged. On an owner-calibrated row all dependent-doc validation and refresh/promotion paths evaluate against the Effective Grid, never the committed column; the owner-re-based phrase doc is Never-Overwritten-protected.
- Interval micro-stretch bounded to +/-2% of the current bar interval.
- Scheduler anchoring: the Alignment Point anchors at the cued phrase/bar; the Audible Blend Start follows at A - run-up by construction (exact-start honoring breaks the lattice candidate set). A non-Phrase-Boundary cue anchors at its own bar line; the phrase-over-bar preference governs only the uncued default search.
- Suggest candidates persist at capture as an additive, engine-derived, fingerprint-stamped doc of already-computed data (mass-gated groove-scan bars + the steady-start bar-0 line) - no new detector output. Legacy rows lack it: Suggest disabled with microcopy until the next capture; the editor never runs analysis to fill it.
- Edits flow as commands through the command pipeline (pure projection); writes are control-thread-only. The audition's unsaved in-editor grid rides the load command as a transient for that deck generation only; kill/restore restores as loaded; audition never writes the sidecar.
- Module split: calibration transform, storage, and scheduler cue consumption in sharedCore; one shared composeApp editor surface; audition reuses existing load/transport/seek (no new audio-path surface). Cue/grid reads never enter audio-facing deck/mixer state or cross the lock-free boundary.

## UX & Interaction Patterns

- Modal editing context, unfolded views of both targets only (folded hosts no editor); while open it owns input; the surface beneath is not gesture-targetable. Folding mid-edit prompts save-or-discard - never silent loss. Entries: >=48dp edit-grid icon at the end of a loaded deck's waveform strip and a trailing icon on library rows (row tap-to-load unchanged), both opening the same overlay; disabled with microcopy when no track is loaded or analysis is incomplete.
- Waveform canvas: waveform overview with the Effective Grid (beat ticks, bar lines), phrase blocks, anchor/cue/Mix-Out markers, and the audition cursor - presence-gated, no placeholders. Pan/zoom; tap sets the audition cursor snapping to the nearest grid element; a ghost toggle shows the committed engine grid beneath; calibrations re-render instantly and phrase blocks/cue re-snap.
- Grid edits are select-then-act with discrete buttons: tap bar line -> SET AS BAR 1 (plus +/-1 BAR); +/-1 beat and +/- half-beat rotate; micro-stretch +/- with delta readout; primitives may combine. Never free-drag grid lines or markers.
- Suggest strip: candidate chips (bar / relative mass); tap = audition, APPLY = calibration (persisted only on SAVE). Disabled with microcopy when nothing persists; free placement always available. Suggest proposes, the owner disposes.
- SET CUE snaps to the containing bar line and announces the snapped reading; CLEAR CUE removes; one cue per track.
- Audition: fresh deck load carrying the in-editor grid (saved or unsaved) at the chosen position via the normal engine path - no separate preview pipeline. Deck policy: free deck, else the holding deck (restarting a playing deck confirms first); disabled while the track anchors an armed/in-flight cycle.
- Header: OWNER SET / ENGINE badge + warning bordered-ring dirty dot when unsaved (never a fill). SAVE commits through the command pipeline; REVERT restores the last saved state; saving on a merely-loaded track applies at next load (microcopy says so). Cue honored/not-honored is not shown in the editor - that lives in the MixPlan and the deck's committed markers.
- Tokens by name; flat tonal layering, no drop shadows; no automation-glow semantics; >=48dp targets; TalkBack labels carry role + state; marker identity never color-only; tabular display readouts; booth-engineer microcopy (no emojis/exclamations). Visual reference: ux-designs/ux-OCBP Auto Mixer-2026-11-10/mockups/editor-overlay.html (spines rule on conflict).

## Cross-Story Dependencies

- Prerequisites: the structure analysis lane (derived beat grid, phrase map, and outro docs in the sidecar), the promotion/warm-up lane, and the frame-position scheduler with its delivery/origin contract are done. The cue plugs into that scheduler's precedence: full/extended before compression, hard Mix-Out ceiling, selected window a default duration never a floor.
- 8.2 is the storage/resolution foundation: 8.3/8.4/8.5 build on its docs and write path; 8.6 consumes 8.5's cue doc and 8.2's Effective Grid; 8.7 validates against the failure-class fixtures. 8.1 hosts 8.3-8.5's components.
- Owner edits reuse the promotion/warm-up write template (atomic expected-row-guarded writes, discard-on-active). MixPlan recording follows the existing provenance pattern; uncalibrated byte-identical scheduling is the invariant every story preserves.
