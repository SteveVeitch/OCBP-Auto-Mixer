---
name: OCBP Auto Mixer — Epic 7 live-blend delivery
type: architecture-spine
purpose: build-substrate
altitude: epic
paradigm: layered pure control core with lock-free pull-based render evaluation
scope: Story 7.4 delivery/origins and Story 7.5 audible-window integration
status: final
created: 2026-10-31
updated: 2026-11-01
binds: [Story-7.4, Story-7.5, AD-1, AD-2, AD-3, AD-4, AD-5, AD-6, AD-7, AD-8, AD-9, AD-10, AD-11, AD-12, AD-13, AD-14, AD-15, AD-16, AD-17, AD-18, AD-19, AD-20, AD-21, AD-22, AD-23, AD-24, AD-25, AD-26, AD-27, AD-28]
sources:
  - planning-artifacts/architecture/architecture-OCBP Auto Mixer-2026-08-13/ARCHITECTURE-SPINE.md
  - planning-artifacts/sprint-change-proposal-2026-10-31.md
companions: []
---

# Architecture Spine — Epic 7 live-blend delivery

## Design Paradigm

Layered pure control core with lock-free pull-based render evaluation. sharedCore commits one
bounded live-blend program; platformAudio evaluates it and reports genuine progress; composeApp
projects the same state/timing. This epic slice fixes only the delivery/origin seams for 7.4–7.5.

## Inherited Invariants

The product spine in `sources` is the read-only parent. Its original AD IDs are not renumbered
or locally weakened. The approved 2026-10-31 parent amendment is inherited, not re-decided.

| Inherited | From parent | Binds here |
| --- | --- | --- |
| AD-1, AD-18, AD-19 | Product spine | One codebase, dependency direction, both targets/shared UI. |
| AD-2, AD-14, AD-20 | Product spine | Control-owned targets, fixed render evaluation, audio frame clock. |
| AD-3, AD-4, AD-21 | Product spine | Authoritative state, per-control ownership, gain/EQ envelope; no automatic master/crossfader. |
| AD-5, AD-12 | Product spine | Existing epoch/serialization meanings; no full restore-repair claim. |
| AD-6, AD-7, AD-8 | Product spine | Recorded decisions, survival, unchanged picker/analysis commit gate. |
| AD-9, AD-10, AD-11, AD-26, AD-27 | Product spine | Source-48kHz/sidecar/version/control-thread rules; no detector/tag/schema changes. |
| AD-13, AD-15, AD-16, AD-23 | Product spine | Decode-ahead, 48 kHz/fixed buffer, stretch priming, existing formats. |
| AD-17, AD-24 | Product spine | Existing media/operational envelope; no server/CI/deploy redesign. |
| AD-22 | Product spine | Existing grant/library model, unchanged. |
| AD-25 | Product spine | One per-deck post-stretch audible space; jog shift applied once. |
| AD-28 | Product spine | Audible S/aligned A/safe E, total D=max(W,R), full-fit priority and scope. |

## Invariants & Rules

### AD-29 — One complete executable program, not deadline polling [ADOPTED]

- **Binds:** Stories 7.4–7.5, core publication, both render sinks.
- **Prevents:** late release/phase jumps, two independent phase drivers, incomplete program
  execution, one deck's gain having two owners.
- **Rule:** sharedCore owns one validated immutable two-deck release/gain/EQ program. The program
  is **one bounded ordered phase list per deck, published once** for a blend. The current
  per-phase republish from a controller loop and the per-phase `awaitAudibleBoundary` gate are
  **removed, not wrapped**: no coroutine await, poll or tick makes a musical deadline, and
  controller observation/cleanup never executes one. Rendering executes the committed targets at
  the existing per-deck audible frame positions, including a release inside a callback buffer; it
  does not wait for a controller tick or choose a fallback. Source/stretch readiness and the
  inherited priming allowance are validated before activation.
  **Precedence is fixed:** while a program is active for a deck, `RenderSnapshot.envelopes[deck]`
  and every single-ramp/manual path are **inert** for that deck — the single-ramp field is the
  no-program path only, and no deck's gain or EQ may ever be evaluated from two sources at once.
  Absent programs retain the legacy/manual ramp paths, without introducing a second MixerState.

### AD-30 — Genuine paired origins and prepared-audio provenance

- **Binds:** scheduling, release feedback, advanced decks, tempo/jog re-arm, both engines.
- **Prevents:** frame-zero assumptions, repricing consumed/queued history, double jog displacement,
  source positions reconstructed from a later tempo.
- **Rule:** program activation binds paired genuine source/audible origins, source generations
  and actual release frames. The existing per-deck post-stretch audible domain remains the
  envelope/schedule clock; source position is mapping/provenance in the already-defined source
  domain, not another clock. **Render feedback reports source and audible coordinates captured in
  the same callback, together with the rate epoch then in force.** sharedCore owns the piecewise
  source↔audible mapping across rate epochs, and **source positions are never recomputed by
  multiplying audible frames by a newer tempo** — a projection that cannot be served from a real
  epoch is reported absent, never approximated. Mapping preserves the rate/source epochs of
  genuinely prepared and consumed PCM, not the newest tempo applied retroactively. Re-arm converts
  remaining distances once and retains elapsed blend progress. Decode-ahead writes, stretcher-fed
  input and master uptime are not substitutes for audible origins. Jog already integrated into
  audible progress is not added again.
- **Source generation increments only on:** track load onto the deck, `clearDecodedTrackSource`,
  any seek/reset including `seekResetDeckPosition`, a decode-source pause→resume that loses
  continuity, and a deck-role/decode-source rebind that re-points the deck at different PCM. No
  other event — including pause/resume without loss, a tempo change, a jog bend or a new program
  revision — creates a source generation.

### AD-31 — Control-owned precomputed EQ curves [ADOPTED]

- **Binds:** core program compilation, desktop/Android evaluation, control/UI projection.
- **Prevents:** callback coefficient allocation/CPU spikes, independent curve approximations, and
  two sinks sanitising the same program differently.
- **Rule:** compute the bounded EQ coefficient/curve program in sharedCore before publication.
  Both sinks use the same encoded curve, normalized coefficient meaning, numerical interpolation
  and bounds defined by the shared contract; neither independently rebuilds or truncates it.
  **Only the core validates a program. Sinks perform no normalisation, clamping or repair beyond
  the single contract-defined fallback — whole-band identity for a deck entry the contract leaves
  absent — so an invalid or rejected program can never sound different on one target.** Render
  lookup/evaluation uses fixed storage only. Gain/EQ value projections derive from that same
  committed program and current ownership, not stale static phase values. Common golden vectors
  and finite/bounded validation bind the JVM and native port. Capacities/representation are
  code-owned shared-contract constants, not sink-local choices.

### AD-32 — Whole-program validation and source-generation fences

- **Binds:** core publish, snapshot/JNI adaptation, activation/replacement/cancellation.
- **Prevents:** torn programs, different sink clamping, stale releases resurrecting another track,
  a revision half-applied across per-field setters.
- **Rule:** validate the entire bounded program through the shared contract before acceptance.
  **Activation is one revision-fenced call carrying the whole program — the existing sequence of
  per-field native setters is replaced, not decorated — so a program and its source generation
  become live together or not at all and the render side never observes a partially applied
  revision. The fixture used is the seqlock gate the jog bend already uses.** Publish/activate/
  replace/cancel as one revision fenced by both source identities/generations. A stale or invalid
  program cannot partially overwrite active targets or silently normalize differently on each
  sink. **Feedback is read through one call returning the complete record — revision, both source
  identities/generations, paired origins, latched outcome — and per-field native setters/getters
  are neither activation nor evidence.** Stale feedback cannot mutate a newer state. All storage
  stays bounded; capacity failure, validation rejection and stale/duplicate rejection are
  **reported as commands/messages into the reducer through the existing pipeline — never thrown
  from the audio path, never silently dropped**.

### AD-33 — Feedback reports reality; only control chooses recovery

- **Binds:** release/phase/completion feedback, late/not-ready/stall/EOS/interrupt handling.
- **Prevents:** expired waits treated as reached targets, invented future safe runway, un-muted
  decks after cancellation, order-dependent outcome reporting.
- **Rule:** fixed render feedback records actual paired release origins and distinct reached,
  late, not-ready, stalled, EOS, cancelled and completed outcomes under program revision/source
  fences. **Frame comparison is sample-accurate per frame; an outcome is written once and latched
  per deck/revision, with fixed precedence `cancelled > EOS > reached > late > stalled > not-ready`
  when several qualify within one callback.** Reporting/evaluation originates no replacement
  target and makes no callback store or platform call. Control observes the outcome and alone
  chooses valid replacement or recorded survival. It never labels an unmet target reached or
  manufactures a safe ceiling. **Cancellation and completion latch the last evaluated per-deck
  gain and EQ until a newer revision supersedes them, so a cancelled or finished fade cannot
  un-mute a deck; identity applies only when no program has run on that deck since its current
  source generation.** The inherited underrun/clock behavior is retained; cleanup latency cannot
  replay a closed program.

### AD-34 — Overrides and hand-back do not revive phases [ADOPTED]

- **Binds:** scheduled gain/EQ controls, tempo re-arm, per-control snapshots and reducer.
- **Prevents:** whole-blend cancellation, phase-start snaps, past endpoints revived by resume,
  silent blending of a user value with an automation curve.
- **Rule:** user override bypasses only that scheduled control through authoritative state. **The
  program carries a per-control ownership mask; a masked control evaluates the authoritative user
  value only — never a blend of user value and curve — and a mask flip is the sole representation
  of an override, leaving the revision identity of unmasked controls unchanged.** Three-second
  hand-back starts from the actual current/user value and rejoins the remaining committed curve at
  an original still-future endpoint; it does not replay an old phase, invent a later musical
  endpoint, or reset the incoming track. Closed endpoints remain closed. Control owns
  retirement/next-program/idle state transitions, and sinks do not restore unity or reclaim a held
  control independently. Existing jog/tempo meanings and source-change reset semantics remain
  inherited; this adds no new phase-automation mechanism or manual control policy.

### AD-35 — Additive provenance and a single transient display projection [ADOPTED]

- **Binds:** MixPlan/program metadata, legacy snapshots/decoding, App→MixerScreen→DeckColumn.
- **Prevents:** silently redefined v1 units, dual UI planners, stale or invented timing markers.
- **Rule:** new program/timing metadata is separately named and nullable/version-compatible;
  existing ramp/epoch/legacy meanings and absent-field paths are retained. Record the approved
  S/A/E/run-up/requested-versus-actual duration/outcome without reinterpreting older records.
  Controller transient source-frame display data is keyed by deck/track/program revision and
  derives from the same active decision. **UI values are produced by evaluating the committed
  program at the last feedback-reported audible frame for that deck and revision — never from a
  mirrored state position, a wall-clock interpolation, or an estimate presented as committed.**
  Clear stale projections when the revision or source generation moves, and distinguish preview
  estimates from committed markers. No raw structure docs cross the audio boundary, and no layout,
  detector/tag/version/picker or full restart-restoration repair is introduced. The final timing
  APK includes the approved UI and verified 7.4/7.5 work; no physical/runtime claim is made without
  matching evidence.

## Consistency Conventions

| Concern | Convention |
| --- | --- |
| Targets and units | Existing per-deck post-stretch audible frames; source-48kHz mapping/provenance; parent S/A/E definitions. |
| Program identity | Shared validated bounded contract; source generation + program revision on every activation/event/projection. |
| Program precedence | Active program makes the single-ramp `envelopes`/manual path inert for that deck; absent program leaves legacy paths untouched. |
| Activation and feedback | One revision-fenced activation call and one whole-record feedback call; per-field setters/getters are never activation or evidence. |
| Control ownership | Per-control mask in the program; masked control evaluates the user value only; mask flips never renumber unmasked controls. |
| Numerical behavior | Core-owned capacities, interpolation/validation and common native/JVM golden vectors; sinks add no normalisation beyond whole-band identity for an absent entry. |
| State | One command/reducer authority; derived program evaluation/projection is not a second mixer engine. |
| Operations | Inherit AD-17/24; existing local Android/Windows builds and fixed audio substrate, no infrastructure change. |

## Structural Seed

```mermaid
flowchart LR
    ui[composeApp projection] -->|commands| core[sharedCore control authority]
    core -->|one validated revision-fenced program + ownership mask| port[sharedCore AudioEnginePort contract]
    port -->|same fixed targets, one activation call| desktop[desktop render evaluator]
    port -->|same fixed targets, one activation call| android[Android native evaluator]
    desktop -->|one whole-record revision/source-fenced feedback| port
    android -->|one whole-record revision/source-fenced feedback| port
    port -->|paired origins, latched outcomes| core
    core -->|program-evaluated timing and control projection| ui
```

No stack/library version is newly bound. Existing code/pins and parent operational envelope are
inherited. The shared contract owns the detailed data shape once implemented; adapters may not
invent a second variant. Story 7.4 supplies delivery/origins before 7.5 activates audible-window
policy.

## Capability → Architecture Map

| Capability / Area | Lives in | Governed by |
| --- | --- | --- |
| 7.4 release and complete phase delivery | core program + both evaluators | AD-29/31/32; parent AD-2/14/20 |
| 7.4 genuine origins/tempo/jog re-arm | core mapping + fixed render feedback | AD-30/33; parent AD-25/28 |
| 7.4 user control/legacy compatibility | reducer + program override/provenance | AD-34/35; parent AD-3/4/5/12 |
| 7.5 audible total/full/extended window | core scheduling/pattern program | parent AD-28; AD-29–34 |
| 7.5 truthful committed markers | controller display projection + shared UI | AD-35; parent AD-3/19/28 |
| Final APK and evidence | existing build/test/deploy surface | AD-35; parent AD-1/14/17/19/24 |

## Deferred

| Item | Why it can wait | Revisit condition |
| --- | --- | --- |
| Full production restart-restoration repair | Owner selected live-only scope; do not reinterpret v1 or claim repair. | Separate owner-approved restore story. |
| Detector/tag/schema/picker or measured-grid/BPM-lock changes | Not this delivery/window goal; inherited interfaces/pool remain unchanged. | Separate focused approved increment or demonstrated blocker. |
| New UI layout/manual controls/architecture presentation | Owner chose implementer contract only and preserves completed UI. | New explicit UX request. |
| Adaptive latency/decoder/stack/CI work | Parent operational/format rules already bind this slice. | Parent revisit conditions. |

Detailed capacities, field names and filter-knot storage are implementation seed owned by the
single shared contract, not deferred opportunities for incompatible per-target choices. Required
frame/PCM/control-delay/allocation/legacy tests are Story 7.4/7.5 gates; unavailable device
evidence remains unperformed rather than a success claim.
