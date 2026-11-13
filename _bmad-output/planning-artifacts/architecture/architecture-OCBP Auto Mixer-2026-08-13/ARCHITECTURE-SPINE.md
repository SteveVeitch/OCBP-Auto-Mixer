---
name: OCBP Auto Mixer
type: architecture-spine
purpose: build-substrate
altitude: initiative
paradigm: 'layered with a pure decision core (control thread) + lock-free real-time render layer (pull-based DSP graph)'
scope: Android Fold7 + Windows 11 auto-DJ mixer — local-file auto-mix engine, decks & control surface, sessions & persistence, Android Auto projection, functional parity across targets; structure-aware audible run-up blends with phrase-aligned steady-beat points and safe exits; per-track owner grid/cue calibration
status: final
created: 2026-08-13
updated: 2026-11-11
binds: [product-wide]
sources:
  - planning-artifacts/prds/prd-OCBP Auto Mixer-2026-08-13/prd.md
  - planning-artifacts/prds/prd-OCBP Auto Mixer-2026-08-13/addendum.md
  - planning-artifacts/prds/prd-OCBP Auto Mixer-2026-10-18/prd.md
  - planning-artifacts/prds/prd-OCBP Auto Mixer-2026-10-18/addendum.md
  - planning-artifacts/prds/prd-OCBP Auto Mixer-2026-11-10/prd.md
  - planning-artifacts/prds/prd-OCBP Auto Mixer-2026-11-10/addendum.md
  - planning-artifacts/sprint-change-proposal-2026-10-31.md
companions: []
---

# Architecture Spine — OCBP Auto Mixer

## Design Paradigm

Layered with a pure decision core + lock-free real-time render layer. The system splits
into a control/real-time boundary: one thread computes "what the mix should be at time t",
another pulls frames through a read-only DSP graph. One master audio frame clock owns all
timing; the core is *clock-less* in the sense that it never reads wall-clock — it schedules
against the frame clock's timeline.

- **sharedCore** — the decision core (control thread): pure, deterministic mixing state
  machine. Owns MixerState, the command/reducer pipeline, MixPlan picking, analysis
  *orchestration* (worker lifecycle, sidecar versioning, results merge — pure logic) and
  **structure derivation** (Beat Grid anchor, Phrase map, Outro classification, Mix-Out
  Point — pure logic over the detection port's raw signals, AD-27), metadata, persistence.
  Zero-platform Kotlin. Expresses every timing decision as a
  frame-position target on the master clock; never reads wall-clock (AD-20).
- **platformAudio** — the real-time render layer: pull-based DSP render graph
  (per-deck decode ring buffer → time-stretch/pitch → 3-band EQ → gain → mixer/crossfader →
  master → sink) plus the native analysis-DSP kernels (raw BPM/beat-grid/key/beat-position/
  downbeat/energy signals via a detection port — AD-10; the core derives structure from
  them, AD-27). The render callback only reads state and decoded frames; it never decides.
- **composeApp** — pure projection: reads MixerState, emits commands. No mutation, no
  rendering logic.

## Invariants & Rules

Dependency direction is a rule. sharedCore knows nothing of platformAudio or composeApp;
platformAudio adapts sharedCore's graph to a real sink; composeApp reads state + emits
commands; composeApp reaches platformAudio only via sharedCore's audio port.

```mermaid
flowchart TD
    composeApp[composeApp — shared Compose UI]
    sharedCore[sharedCore — pure decision core]
    platformAudio[platformAudio — real-time render sinks]
    composeApp -->|reads MixerState, emits commands| sharedCore
    sharedCore -->|audio port: snapshots + bounded release/gain/EQ frame targets| platformAudio
    platformAudio -->|master frame clock + render callback reads latest snapshot| sharedCore
    composeApp -.->|no direct dependency - only via sharedCore audio port| platformAudio
```

### AD-1 — Kotlin Multiplatform + Compose Multiplatform stack

- **Binds:** whole product
- **Prevents:** engine duplication across two native stacks; divergent parity between targets
- **Rule:** one Kotlin codebase; shared UI (Jetpack Compose native on Android, Compose for
  Desktop on Windows) and shared engine; native interop only at the audio-sink, decoder, and
  analysis-DSP boundaries.

### AD-2 — Hybrid engine: decision core + pull-based render graph

- **Binds:** entire engine + tests
- **Prevents:** decision logic coupled to the real-time callback (untestable without audio
  hardware); trainwrecks from undisciplined timing
- **Rule:** a pure, deterministic mixing state machine on the control thread computes the mix
  at time t (track, offset, BPM, gain/EQ/crossfader) as frame-position targets; the render
  callback runs the pull-based graph (per-deck decode ring buffer → time-stretch/pitch →
  3-band EQ → per-deck gain → mixer/crossfader → master → sink) and only reads state, never
  decides. **Evaluating a committed schedule is not deciding:** the callback may interpolate
  a committed frame-target segment at its frame (sample-accurate ramps); it never originates
  a target (AD-20). The per-deck gain stage (AD-21) carries the transition envelope.

### AD-3 — Single authoritative MixerState + command pipeline

- **Binds:** UI layer, automation engine, engine core, persistence
- **Prevents:** UI/engine state drift on bidirectional controls
- **Rule:** one MixerState owned by the engine core; all user input and automation emit
  commands into one action pipeline; a single reducer applies them; UI is a pure projection.
  Bidirectional EQ/crossfader "surface shows true state" holds by construction.

### AD-4 — User input wins over automation, per control

- **Binds:** automation engine, input handling, reducer
- **Prevents:** user tweaks being clobbered; automation dying permanently from one touch;
  jarring snap-back
- **Rule:** automation owns controls independently, each with its own resume timer. A user
  adjustment aborts that control's automation; after 3 s of no user adjustment to it,
  automation re-engages and ramps from the user's current setting toward the plan target (a
  gradual re-engagement, never an instant jump to the pre-user value). Jog is phase-only and
  never aborts BPM-lock or tempo automation (AD-2/addendum: jog changes phase, not BPM;
  AD-25 governs the jog's audible render-side mechanism); tempo slider and speed-bump do. A
  jog suspends that deck's phase automation under the same
  rule: phase re-engages after 3 s of no jog, ramping from the current phase toward the plan
  target. **Resume arrival time is invariant:** on re-engagement the
  ramp re-anchors the value onto the original musical schedule (the plan target time does not
  slide); a mid-envelope interruption resumes the same envelope path from the new value.

### AD-5 — Session persistence unit = MixerState + MixPlan timeline

- **Binds:** persistence layer, engine core, Android Auto integration
- **Prevents:** session loss on kill/restart; drift between restored UI and engine
- **Rule:** serialize MixerState, the active MixPlan, frame-accurate progress position, and
  per-control automation-engaged flags on kill/background; restore on boot, including under
  Android Auto. The restored unit must be replayable: decision inputs recorded, progress
  position preserved, AD-4 flags preserved. **Epoch re-anchor:** the master frame clock resets
  on every process start (AD-20), so the persisted "frame-accurate progress" is stored as
  *time-in-current-track + mix-timeline position*, not as an absolute frame count; on restore
  the engine re-anchors the clock at frame 0 and maps the persisted position back onto the
  fresh timeline, so a mid-transition restore resumes from the same musical point.

### AD-6 — MixPlan as a first-class artifact

- **Binds:** picking logic, mix timeline, persistence, tests
- **Prevents:** hidden pick decisions that can't be explained/replayed/recovered after
  kill-restart
- **Rule:** each mix cycle builds a fresh MixPlan (candidate pool → filter no-repeat/pool →
  score harmonic+BPM → choose best → commit to timeline) recording its decision inputs; the
  plan is inspectable, serializable, replayable, and persisted with the session; the pure
  core consumes MixPlans.

### AD-7 — Hands-free survival wins

- **Binds:** planner scoring, mix continuity
- **Prevents:** dead-air/stuck-track stretches; trainwrecks from forced bad mixes
- **Rule:** when the pool yields no good match, soften stepwise (widen BPM + key tolerance
  beyond the FR-3.3 base), pick the least-bad candidate, keep the mix alive; the no-trainwreck
  line holds and the current track is never the fallback.

### AD-8 — Deferred/lazy analysis

- **Binds:** library load path, engine first-mix path, metadata layer
- **Prevents:** import stalls from analysis; blocked first-mix path
- **Rule:** library load never blocks on analysis; BPM/key/beat-grid detection runs in a
  background worker on first mix encounter of an untagged/under-analyzed track; the engine
  handles "not analyzed yet" gracefully mid-session. Analysis results flow back through the
  command pipeline into the reducer, landing in a fresh MixerState snapshot — never mutated
  in place into what the audio thread reads (AD-14). **Commit requires analysis:** the picker
  only commits an analyzed candidate to a deck; unanalyzed tracks are prewarmed in the
  background and enter the pool when their analysis lands. If the pool is exhausted at commit
  time, the engine waits for the nearest completing analysis (bounded), surfacing a loading
  state — it never commits an unanalyzed track, and the current track is never the fallback
  (AD-7).

### AD-9 — Analysis results → MP3 tag + analysis-versioned sidecar

- **Binds:** metadata layer, analysis worker, sidecar cache
- **Prevents:** losing phrase-marker data to tag limitations; re-analysis drift across versions
- **Rule:** analysis writes BPM/key to the MP3 tag (interop surface) and derived data with no
  standard tag slot (phrase boundaries, waveform overview, analysis version) to a local
  versioned sidecar cache. MP3 tag read/write uses **jaudiotagger** (JVM — works on both the
  Android ART runtime and the desktop JVM; no KMP pure-Kotlin tag library is mature enough
  yet). Only the control thread touches the sidecar; the audio thread never reads it (AD-14).

### AD-10 — MVP analysis scope

- **Binds:** analysis worker, sidecar schema, mix transition logic, MVP scope
- **Prevents:** MVP timeline hostage to unproven structure-detection research; later
  re-architecture (interface versioned up front)
- **Rule:** MVP analysis = BPM + key + beat grid + bar-phase only; phrase/structure detection
  ships post-MVP as a pluggable analysis lane behind the stable versioned sidecar interface;
  MVP transitions on beat/bar-aligned points + 16-bar window + time-in-track heuristic.
  Detection tech: BPM via SoundTouch BPM estimation (AD-16); key + beat-grid via native DSP
  kernels exposed through the platformAudio detection port (per-platform impl, e.g. Oboe-fed
  DSP on Android, JavaSound-fed on desktop); the port's output schema is the versioned
  sidecar contract, so a swap of the underlying key/beat-grid library does not touch the core.
  The concrete key/beat-grid algorithm/library is pinned at the analysis story (a build spike
  verifies the KMP-viable choice for both targets) with a defined degradation path: key read
  from the MP3 tag when present, Camelot-unchecked BPM-only match as fallback; beat grid from
  the BPM-downsampled grid. Detection data therefore has a single source: the sidecar, filled
   by the detection port. **(2026-10-18)** the "port output schema = sidecar contract" identity
   holds **only for the MVP fields** (bpm / key / grid-from-sample); the increment's
   derived-structure sidecar contract is the *core's output* (AD-27) — see AD-26; do not re-derive
   that the port emits phrase/outro fields. FR-3.2's structure lane now ships (2026-10-18
   increment); FR-2.2 "phrase markers as discovered" are backed by the Phrase map (rendering them
   is a separate UI story).

### AD-11 — SQLDelight shared schema

- **Binds:** library index, sidecar cache, no-repeat pool, filter queries
- **Prevents:** dual-schema drift between Android and Windows targets
- **Rule:** one shared SQL schema (tracks, tags, phrase points, analysis version,
  pool/no-repeat state) compiled for Android + Desktop; library filtering
  (Genre/Artist/Album/Year) and pool state are plain SQL. **(2026-10-18)** the `phrase_points`
  placeholder table is **superseded** for the increment — derived structure is stored as serialized
  documents on the versioned `analysis` row (AD-26); a later story may replace the placeholder with
  keyed, version-stamped rows, but the keyless/versionless shape is not used.

### AD-12 — kotlinx.serialization for all persistence

- **Binds:** persistence layer, session restore
- **Prevents:** two hand-rolled formats diverging across targets
- **Rule:** all persistence — MixPlan + MixerState session save/restore and any cross-process
  boundary — uses kotlinx.serialization.

### AD-13 — Platform decode path, decoded ahead of the callback

- **Binds:** render graph input stage, import/analysis pipeline
- **Prevents:** ffmpeg-native maintenance burden in MVP; platform-API calls inside the audio
  callback (a known glitch source)
- **Rule:** file decoding delegates to each platform's native/port decode (Android
  MediaCodec/MediaExtractor; desktop per AD-23) and runs on the control/IO side, feeding
  per-deck decode ring buffers *ahead* of the audio callback; the callback pulls already
  decoded float frames, never decodes or calls platform APIs (AD-14). The decode-ahead lane
  also feeds the analysis lane (AD-8/AD-10 detection port consumes the same decoded float
  stream), so an unanalyzed track is fully decoded and analyzed before it is ever committed
  to a deck — the wait in AD-8 is bounded by this ring buffer, never by a live decode on the
  audio thread. Decode runs on dedicated IO threads (one per deck), separate from the control
  thread. **Underrun policy:** if the callback finds an empty deck ring buffer, the render
  graph emits silence while the master clock keeps advancing (scheduling stays on the musical
  frame — no replan, no hold) and logs the underrun; decode-ahead refills. Format support =
   what the port decodes; no bundled ffmpeg in MVP; a decode-port interface exists for later
   extension. **Analysis capture scope (2026-10-18):** the *MVP* fields (bpm / key / grid) may be
   sourced from the decode-ahead lane's float stream; but the increment's **structure fields**
   (Phrase map, Outro classification, Mix-Out Point) need **whole-track capture**, which runs on
   the analysis lane's **own, separate, low-priority paced decode** — *not* the deck's playback
   ring (bounded and forward-only; it cannot assemble a whole-track envelope before commit, and a
   concurrent codec instance on it previously caused playback underruns). The earlier
   "decode-ahead feeds the analysis lane" sentence is therefore **narrowed to the MVP fields
   only**. The whole-track capture cost is materially longer than the MVP sampling window —
   acceptable because the AD-8 commit wait is bounded and AD-28's degradation covers
   not-yet-derived tracks; the exact per-track budget is the increment's **first build spike**,
   ahead of the detector-library pin.

### AD-14 — Single lock-free audio thread

- **Binds:** render graph, state machine publish path, all DSP nodes
- **Prevents:** priority inversion, callback stalls, audio glitches from lock contention under
  live EQ ramps; data races on analysis data
- **Rule:** one audio thread runs the render graph; it never blocks, never allocates, never
  calls platform APIs, never touches SQLDelight/sidecar/tag stores. Control flows via a
  lock-free ring buffer / atomic MixerState snapshot — the state machine publishes, the audio
  thread reads the latest snapshot plus its pre-decoded deck ring buffers. Mid-mix
  re-analysis results arrive only as a new snapshot (AD-8), never as a live mutation of what
  the callback reads.

### AD-15 — 48 kHz anchor + fixed-buffer strategy

- **Binds:** decode port, render graph, both platform audio paths
- **Prevents:** divergent buffer/rate strategies across targets; MVP scope creep into latency
  tuning
- **Rule:** output anchored at 48 kHz; other native rates (e.g. 44.1 kHz) resampled at the
  decode port; fixed-buffer strategy on both targets (Oboe low-latency Android, fixed buffer
  Windows); device-adaptive latency tuning deferred post-MVP.

### AD-16 — SoundTouch per-deck time-stretch/pitch

- **Binds:** render-graph per-deck node, analysis worker
- **Prevents:** hand-rolling WSOLA time-stretching; divergent pitch-shift approaches between
  decks
- **Rule:** per-deck tempo/pitch (pitch-preserving) uses SoundTouch (LGPL); the analysis lane
  uses its BPM estimation. SoundTouch's ~100 ms processing latency is a fixed pipeline
  constant the master clock schedules around (AD-20) — it is not a control-time free variable.

### AD-17 — Android Auto as media-session adapter (Media3)

- **Binds:** androidMain media-session adapter, command pipeline
- **Prevents:** a second AA state source drifting from the app state
- **Rule:** AA is a UI projection of the same MixerState — a Media3 `MediaSessionService`
  adapter (now-playing, play/pause, skip) that renders shared state and sends the same
  commands through the same pipeline as the phone UI; no second engine/state; the app runs a
  media foreground service so the mixer stays alive in background (AD-24). **AA "skip" =
  "advance now":** it sends the same skip-the-pick/advance-now command as the phone skip
  (FR-3.6), mid-transition or not; a mid-transition skip aborts the current envelope and the
  picker re-picks at the next bar boundary (AD-7 applies if the pool is exhausted).

### AD-18 — Module split composeApp / sharedCore / platformAudio

- **Binds:** whole codebase layout
- **Prevents:** cross-level reach (UI reaching into sinks; engine depending on platforms)
- **Rule:** composeApp = shared Compose UI (androidMain + desktopMain); sharedCore = pure
  Kotlin zero-platform brain (picker/state/audio-orchestration/analysis/metadata/persist);
  platformAudio = thin real-time sinks + decoders (Android Oboe + platform codecs, desktop
  WASAPI + JavaSound/JLayer). sharedCore knows nothing of the other two; platformAudio adapts
  sharedCore's graph to a real sink; composeApp reads state + emits commands; no module
  reaches across its level.

### AD-19 — Folded/unfolded view states shared on both targets

- **Binds:** UI layer, Compose Multiplatform code
- **Prevents:** Fold7-only layout code unreachable from the test target; device-upload churn
  for every test
- **Rule:** folded/unfolded are shared first-class view states on both targets; on Fold7 the
  trigger is physical fold + landscape orientation (folded = landscape single-deck); on
  Windows both states are selectable and folded auto-selects landscape; full UI/UX lives on
  Windows — the primary test surface — so engine changes are testable without uploading to
  the Fold7.

### AD-20 — Master frame clock owns all timing

- **Binds:** render graph, state machine scheduling, transition logic, tests
- **Prevents:** two incompatible timing architectures (render-side evaluation vs timer-driven
  control publishing) silently diverging
- **Rule:** platformAudio owns the master frame clock — a monotonic frame counter advancing on
  the audio callback. The core schedules every transition, bar boundary, and ramp as a
  frame-position target on that clock; it never uses wall-clock. The render callback advances
  the clock and evaluates the committed schedule segment at its frame (AD-2); the control
  thread publishes new targets **event-driven** (on state change / schedule slot close), never
  on a fixed polling cadence — so transitions start at their committed frame, not one control
  tick late. Audio/tests drive the clock; nothing else does.
  **Live-blend delivery clarification (2026-10-31):** release and complete gain/EQ phase programs
  are bounded precommitted targets, evaluated with fixed render storage. Controller observation,
  completion cleanup and display updates do not execute musical deadlines on a polling cadence.
  The existing stretch-priming allowance is included in release validation; no callback allocation,
  blocking, platform/store call or target origination is introduced.

### AD-21 — Per-deck gain node owns the transition envelope

- **Binds:** render graph, automation engine, crossfader UI
- **Prevents:** the transition envelope riding the crossfader (two owners of one control);
  broken true-state promises when the crossfader is hidden on fold
- **Rule:** each deck has a dedicated gain stage between EQ and the mixer. Automation drives
  the transition envelope (incoming low → near-parity → outgoing fade) on the per-deck gain;
  the crossfader is a separate user-visible control. AD-4 governs which side drives a given
  gain control at any moment. The per-deck gain is an internal render-graph stage, not a new
  user-facing control — the user-facing mix controls remain the per-deck 3-band EQ, master
  volume, crossfader, and tempo/jog (FR-2.3/FR-2.4/FR-2.5); the PRD does not gain a per-deck
  gain knob.

### AD-22 — Library ingest via folder grant

- **Binds:** library load path, androidMain permissions, composeApp ingest UI
- **Prevents:** MediaStore scan/observer complexity and storage-permission sprawl in MVP
- **Rule:** Android ingest uses the Storage Access Framework folder picker — one directory
  grant, no broad storage permissions; desktop uses a folder/file dialog. The ingest port
  yields a list of audio file URIs and takes a **persistable URI permission** on Android
  (`takePersistableUriPermission`) so the grant survives restarts. The metadata layer owns
  the URI→track-row mapping and resolves `content://` URIs to a persisted stream on demand
  (via `ContentResolver`), so SAF URIs are *not* treated as plain local files. A dead or
  revoked URI at restore is flagged for re-grant, never silently dropped. Removed files are
  tombstoned (row kept, flagged missing) at next ingest/open — a full re-scan is DEFERRED.

### AD-23 — Desktop decode = JavaSound + JLayer, mp3 + wav

- **Binds:** platformAudio desktop decode path, format-support claims
- **Prevents:** unverified desktop format parity claims; ffmpeg-native burden on desktop
- **Rule:** Windows desktop decodes mp3 via the JLayer SPI and wav natively on JavaSound;
  desktop format parity with Android is declared as mp3 + wav in MVP. FLAC-on-desktop is
  DEFERRED; if desktop needs it, extend via the decode-port (AD-13). **"Decodable on this
  target" is a pool predicate:** a track enters the pickable pool only if the running
  target's decode port accepts it (AD-6/AD-11 pool filter); ingest indexes everything the
  platform reports, but the pool excludes tracks the target cannot decode — so NFR-1 parity
  holds per target and the picker never commits an undecodable track.

### AD-24 — Operational envelope: foreground service, min SDK, no infra

- **Binds:** Android target, AA keep-alive, deploy packaging
- **Prevents:** the session-persistence promise (AD-5) resting on no mechanism; silent ops gaps
- **Rule:** Android target minSdk 23 (SQLDelight 2.3.2 driver requirement; Oboe's AAudio
  low-latency path needs API 27+, 23–26 falls back to OpenSL ES — the low-latency claim is
  API-gated). The app runs a media foreground service with type `mediaPlayback`
  (`FOREGROUND_SERVICE_MEDIA_PLAYBACK` API 34+, `POST_NOTIFICATIONS` API 13+) while mixing so
  background/AA playback is not killed (AD-17). No server infrastructure; all state is SQLite
  + local files. CI, code signing, and crash reporting are DEFERRED (see Deferred) — local
  builds are the MVP path.

### AD-25 — Jog is an audible per-deck render-side rate-bend

- **Binds:** FR-2.5 (jog), render-graph per-deck output stage, the render snapshot, both engines
- **Prevents:** two units inventing different jog magnitudes/endpoints; a fractured deck-position
  coordinate space; per-tap glitching from a mid-stream tempo re-price of the desktop producer;
  a pitch-preserved (SoundTouch) artifact passed off as a jog; a second owner of committed tempo
- **Rule:** the jog's audible effect is a per-deck **consumer-side rate-bend** — a fractional
  resampler at each deck's output stage. **The control thread owns the bend**, committing it as a
  **frame-indexed schedule** on the render snapshot (a start frame, a bend profile, and a signed
  net target of ≈±1/8 beat derived from the deck's grid/BPM) — a new snapshot field crossing the
  `AudioEnginePort` boundary like `tempos`/`envelopes`; engines only **evaluate** the committed
  schedule at their frame (AD-2 — evaluating is not deciding), never originate a bend. `DeckState
  .tempo` is never written, so AD-4's phase-only rule holds by construction. `jogPhaseOffset`
  remains the UI/phase record only — engines never integrate it, so it is not a second source of
  the bend; AD-4's phase-automation *resume* ramp is a separate concern this decision does not
  supply a mechanism for (open item). The bend is **frame-indexed** (AD-20), never wall-clock.
  It is deliberately **not** carried by SoundTouch tempo (AD-16): a mid-stream tempo change
  re-prices the desktop producer's pacing clock, and a jog bends pitch while SoundTouch preserves
  it. **One deck-position space:** the bend is a phase shift within the deck's single post-stretch
  audible position ([`audiblePositionFrames`]) — the same space `BarPhaseMath` and transition-
  envelope indexing already share; the bend must not introduce a second convention, and must not
  be defined against `Deck.positionFrames` (the decode-ahead proxy) or the master `currentFrame`.
  RT-safe (AD-14: fixed scratch, per-deck fraction carry, no allocation); a short read emits
  silence while the clock advances (AD-13) — which also bounds a sustained ring-drain.
  **Placement (AD-18, `Biquad`/`EqCurve` precedent):** the canonical bend math lives in
  `sharedCore` commonMain; the desktop engine applies it directly and the Android callback carries
  a synced port of the per-sample kernel, with the committed schedule crossing as data.

### AD-26 — Analysis enhancement outputs are sidecar-only and additive (not a version bump)

- **Binds:** analysis worker (AD-8), analysis sidecar + SQLDelight schema (AD-9, AD-11), detection
  port output contract (AD-10, AD-27), every signal consumer
- **Prevents:** two consumers reading divergent sidecar shapes; an MP3-tag write from an analysis
  refresh (contradicting NFR-E); a gratuitous `CURRENT_VERSION` bump routing the whole library
  through the shipped stale→`clearBpmTag`+re-detect path; a silent reuse of a pre-increment row as
  if it were complete; a fractured "which schema is the port contract" reading vs AD-27
- **Rule:** the new derived analysis — the **Beat Grid** (Downbeat anchor + measured tempo), the
  **Phrase map** (Intro / Up / Down / Drop / Outro with boundaries), and the **Outro classification
  + Mix-Out Point** — is written **only** to the analysis sidecar (AD-9), never to MP3 tags; the
  BPM/key tag read/write behaviour is unchanged (no new tag slots, interop surface fixed).
  **Two schemas, not one:** the detection port's output schema is the **raw-signal** contract
  (AD-27); the **sidecar contract** is the core-derived outputs. AD-10's "the port's output schema
  is the versioned sidecar contract" identity holds **only for the MVP fields** (bpm / key /
  grid-from-sample); for the derived-structure fields the sidecar contract is the core's output, so
  swapping the underlying detector *still* does not touch the core (the AD-10 guarantee is
  preserved, not inverted). **Additive, not a version bump:** the new fields are added as nullable
  sidecar fields — serialized documents on the versioned `analysis` row (the `waveform_overview`
  precedent) — NULL on a pre-increment row, presence-gated and backfilled per consumer. There is
  **no `CURRENT_VERSION` bump** for this increment: a pre-increment row's bpm/key/grid is correct
  (only the new fields are missing), so a bump would send every row down the resolver's stale path
  (`clearBpmTag` + full re-detect) — a tag *write* that contradicts NFR-E and a whole-library
  re-detect wave the increment does not need. **Version owner:** `sharedCore`
  `AnalysisResult.CURRENT_VERSION` is bumped **only** when *detector raw-signal semantics* change
  (the 2→3 tempo-collapse class); a change to the *derivation* heuristics (pure Kotlin, AD-27) is
  covered by the additive fields' presence, not by the version. **Raw signals are not persisted**
  (derived outputs only), so re-derivation implies a fresh detection pass — which is exactly why the
  version is not bumped gratuitously. **Staleness vs absence:** field presence handles *absence* (a
  NULL field triggers derivation); a **derivation fingerprint** carried on each derived document
  handles *staleness* (a derivation-heuristic change invalidates only the derived docs and
  re-derives them — still with no detector `CURRENT_VERSION` bump and no BPM-tag write). Derived
  structure is stored as serialized documents on the
  versioned `analysis` row; the keyless/versionless `phrase_points` placeholder (AD-11) is
  superseded for this increment (a later story may replace it with keyed, version-stamped rows — but
  the unversioned middle ground does not survive this increment). The control thread is the sole
  reader/writer of the sidecar; the audio thread never touches it (AD-14).

### AD-27 — Structure derivation is pure core logic over raw port signals; low-confidence ≠ pending

- **Binds:** analysis-lane module split (AD-18), detection port (AD-10), sharedCore analysis,
  AD-8 commit gate, transition scheduler (AD-28)
- **Prevents:** phrase/outro heuristics smeared into per-platform native code (untestable,
  divergent between targets); a low-confidence result conflated with analysis-pending (a stall); a
  track left silently un-gridded; a BPM-fallback grid mistaken for a measured grid; a fifth
  "analyzed" predicate drifting from the others
- **Rule:** the detection port yields **raw signals only** — beat positions, Downbeat/anchor
  candidates, and any coarse energy/novelty envelope — as native DSP per AD-10. sharedCore derives
  the **musical outputs** as pure, deterministic Kotlin: the Beat Grid anchor, the Phrase map, the
  Outro classification, and the Mix-Out Point. Same module-split precedent as the picker and
  AD-25's bend math (AD-18): canonical logic in `commonMain`, testable without audio hardware
  (AD-2, AD-19). **Confidence is persisted, not implied:** the detector-derived Beat Grid carries a
  persisted confidence value (or marker) beside it, and the tag fast-path's `BeatGrid.fromBpm`
  fallback grid is written with an explicit **derived-from-BPM-only** marker, so a fallback grid is
  never mistaken for a measured one — the scheduler can always tell them apart. Every analyzed
  track carries either a measured grid, a marked fallback grid, or an explicit low-confidence
  marker (no silent un-gridded track). A pre-increment grid row (written before this increment, no
  marker) is treated as an **unmarked fallback** on read and is backfilled with the marker on next
  encounter — so a legacy fallback grid is never mistaken for a measured one. **Confidence vs pending:** a low-confidence grid/output is
  **not** analysis-pending — it never triggers AD-8's bounded wait (that is for *pending* analysis
  only); it falls back to the MVP BPM-downsampled heuristic and the track mixes normally. **One
  predicate, one owner:** AD-8's commit gate stays the **MVP predicate** (`analysisVersion` +
  detector-complete bpm + waveform) and does **not** extend to the new fields — a
  tag-fast-path row with no phrase data is still committable (so FR-7/SM-C2 hold: absence of the
  new analysis never shrinks the pool or dead-airs). The new fields are checked only by the
  scheduler's AD-28 degradation path (absent / low-confidence → current behaviour); there is no
  fifth predicate. **Measured-grid promotion (amended 2026-10-28):** a confident measured grid (≥
  the derivation's MIN_CONFIDENCE) may replace a track's committed `beatGrid` outside required
  detection **only while the track is inactive** — not loaded on any deck, not the engine's
  committed/armed next track, and with no in-flight mix cycle referencing it. Promotion is one
  atomic, expected-row-guarded sidecar write of grid + `beat_grid_doc` + phrase map + outro, all
  derived from the **same capture** (never mixed provenance); it never touches BPM/key or tags.
  Previously recorded MixPlans keep their historical frames (provenance, not replay targets). A
  track that becomes active mid-capture discards the result. Background **warm-up** runs on the
  AD-8 analysis lane at lowest priority, paced, pre-emptible by required analysis, ordered
  nearest-to-play first (picker ranking relative to the playing track), and never blocks UI, load
  or live mix (ENH NFR-A, SM-C1). **Algorithm pin:** the concrete detector library that produces the raw signals
  remains the AD-10 build-spike pin — this decision fixes *where* the logic lives, not *which*
  algorithm — and the spike gains a **license axis** (the project already ships LGPL SoundTouch;
  avoid a detector licence incompatible with distribution).

### AD-28 — Audible run-up blend + aligned steady beat + safe exit; picker unchanged

- **Binds:** transition scheduler (AD-20, AD-21), picker (AD-6, AD-7), MixPlan (AD-6), the
  render-snapshot boundary (AD-14), sidecar position space (AD-25, AD-26)
- **Prevents:** two units re-scoring picks on the new signals (scope creep, pool shrinkage); a
  second owner of the "when to start / when to exit" decision; a schedule against a fallback grid
  as if measured; a dead-air exit when phrase-start × window × Mix-Out cannot be jointly
  satisfied; a sidecar-position coordinate fracture; the new signals creeping into the audio
  thread
- **Rule (owner-approved live amendment, 2026-10-31):** enhancement signals change **timing and
  exit only**. One scheduler distinguishes **Audible Blend Start S**, **Alignment Point A** and
  **Blend End E**. Available incoming intro content becomes audible gradually from S; its first
  steady downbeat aligns at A on an outgoing **Phrase Boundary**, or the bar-phase fallback.
  S may precede A. Gain and pattern-dependent EQ span the total audible blend; the whole intro
  is not held at zero gain. Outgoing E is at/before the trusted **Mix-Out Point/decoded end C**
  and no earlier than A whenever those constraints are jointly feasible. Picker scoring remains
  **untouched**, harmonic-key + BPM (AD-6/7), and no-repeat/pool/analysis gating is unchanged.
  No track is excluded merely for missing optional structure. The following clauses keep one owner:
  - **Coordinate space:** every sidecar position (grid anchor, Phrase Boundary, Mix-Out Point) is
    stored in **source-file frames at the 48 kHz decode anchor**. Conversion into the audible
    space — including the committed tempo and the AD-25 bend term — happens **exactly once, at
    schedule time**, in sharedCore's existing grid math. No derivation-time conversion; no second
    deck-position convention (AD-25).
  - **Duration and precedence:** W is the selected 16/32/64-bar intended **total audible duration**
    (default 16), including run-up R. At a fresh file-head origin, S=A−R, D=max(W,R), E=S+D;
    require reachable S and E≤C/E≥A for a complete feasible intro handoff. Search all full/extended
    phrase fits latest-first within that class, then full/extended bar fits. Only afterward choose
    genuinely necessary compression, preferring usable duration before later alignment tie-breaks.
    Do not add another selected window after R or an unrequested post-beat minimum. The control
    range stays capped at 64; actual duration extends only for longer run-up when safe.
  - **Impossible constraints:** C remains the feasible hard ceiling. A passed/too-near ceiling
    cannot be satisfied retroactively, and a click-limiting minimum must not manufacture future
    runway past it. Record shortened/missed-alignment/late-ceiling survival explicitly rather than
    claim all guarantees were met. No outro looping, intro trimming, pool shrinkage or dead-air
    stall is introduced; the current track is never the fallback (AD-7).
  - **Origins/delivery/ownership:** use genuine paired per-deck audible origins and elapsed blend
    progress, not frame0 for an advanced/late/re-armed deck or the decode-ahead UI proxy. Convert
    remaining distances only; never reprice consumed tempo history or double-apply jog shift.
    Release and complete bounded gain/EQ programs are precommitted per AD-20. Reached/late/stalled/EOS
    observations are distinct. AD-4 preserves held values and per-control hand-back onto original
    endpoints, without phase snaps or a premature automatic handoff.
  - **Recorded:** separately named nullable timing/provenance records carry S/A/E, requested/actual
    duration, run-up, chosen phrase/bar, safe ceiling and fallback reason in **MixPlan**. Existing
    serialized field meanings and legacy defaults are retained, not silently repurposed. SM-2
    measures A's phrase alignment, not earlier S. Full production restart-restoration repair is
    outside this live amendment; no new claim of that independently incomplete behavior is made.
  - **Boundary:** the signals are **control-thread reads only** (the `musicalKey` precedent) for
    scheduling; they are **not** mixed into the audio-thread snapshot (`DeckState`/`MixerState`
    audio-facing fields) and never a live mutation crossing the lock-free boundary (AD-14). A
    UI reads a controller-owned transient **source-frame S/A/E display projection**, keyed by
    deck/track/generation, through the existing display-data path (AD-3), not raw sidecar docs.
    Committed markers reflect the actual audible window; estimates are distinguished and stale
    projections clear. No new control/layout or Android Auto clutter is introduced. Derived frame
    targets may cross the render boundary; raw analysis signals/documents may not.
  Absent/low-confidence optional signals preserve the existing eligible pool and bounded commit
  behavior (AD-10/27), using explicit bar/time fallback without inventing a measured anchor.
  Stories 7.4–7.5 implement this approved contract; this planning amendment is not runtime evidence.

### AD-29 — Owner-authored grid/cue documents: additive, presence-gated, never overwritten

- **Binds:** analysis sidecar + SQLDelight schema (AD-9, AD-11, AD-26), promotion/warm-up lane
  (AD-8, AD-27), command pipeline + reducer (AD-3), editor surface (composeApp), Effective Grid
  consumers (AD-28, AD-30)
- **Prevents:** re-derivation, warm-up promotion or re-analysis silently reverting owner truth;
  two live grids with ambiguous provenance; a UI write bypassing the command pipeline; an owner
  edit mutating a live deck's grid mid-play; an MP3-tag write from the editor; a `CURRENT_VERSION`
  bump for owner fields; an edit-time analysis pass
- **Rule (2026-11-11 owner grid/cue editor amendment):** two **additive, presence-gated nullable
  documents** join the versioned `analysis` row (the `waveform_overview` precedent; no
  `CURRENT_VERSION` bump — owner fields are owner truth, not detector raw-signal semantics):
  **`owner_grid_calibration_doc`** — the calibrated anchor and interval in **source-file frames at
  the 48 kHz decode anchor** (the AD-28 coordinate rule), the **Owner-Authored Marker**, and
  provenance (primitives applied, the prior grid fingerprint it was calibrated from, timestamp);
  the interval adjustment (micro-stretch) is bounded to **±2% of the current bar interval**
  (drift-scale; the control granularity is the UX increment's);
  **`owner_cue_doc`** — the exact owner position (source frames) plus its snapped bar/phrase
  reading on the then-current grid, and the marker. **Effective Grid resolution:** owner
  calibration present → the owner grid is what the engine schedules against, **trusted — no
  confidence fallback** (the owner is the confidence); absent → the engine's committed grid
  (Story 6.2/7.3 semantics unchanged). `DeckState`/`beatGrid` resolution reads the Effective Grid
  **at load** (generation-guarded), never as a live mutation (AD-14; the AD-27 promotion
  discipline). **Never-Overwritten Rule:** the Owner-Authored Marker keys a hard invariant —
  re-derivation, warm-up promotion and re-analysis never overwrite or clear an owner-authored
  document; promotion of an owner-calibrated row updates engine documents only. **Dependent-doc
  consistency:** an owner calibration re-bases the phrase map **geometrically in the same atomic,
  expected-row-guarded write** — boundaries = owner anchor + block·4·bar, labels/block indices
  retained; the re-base is a pure transform of the stored doc and needs **no raw signals and no
  analysis pass** (AD-26's raw-signals-not-persisted rule stands); the outro document's Mix-Out
  Point is a source-frame audio position and survives grid re-basing unchanged. **Owner rows
  validate against the Effective Grid:** on an owner-calibrated row, every dependent-document
  validation and refresh/promotion write path (the 7.3 write template: grid + grid doc + phrase
  map + outro) evaluates against the **Effective Grid**, never the committed engine column — a
  refresh key that still reads the committed column would see the owner-re-based phrase document
  as permanently stale and clobber it. The owner-re-based phrase document carries the owner-rebase
  provenance and is protected by the same Never-Overwritten Rule: promotion and refresh update
  engine documents only and never replace an owner-re-based phrase document except with a re-base
  consistent with the Effective Grid. **Audition transient:** the audition's fresh load may carry
  the **unsaved in-editor Effective Grid as an explicit transient in the load command** (AD-3) —
  the transient applies only to that load's deck generation; SAVE is what persists it to the
  document; a kill/restore restores the deck as loaded (the audition grid rides the deck's loaded
  state, not the sidecar), and an audition never writes the sidecar. **Writes:** edits
  flow as commands through the AD-3 pipeline (UI pure projection); writes are control-thread-only
  (AD-9/AD-14/AD-26); an edit on an active track (loaded/committed/armed/in-flight capture) never
  mutates a live deck's grid — it applies at the track's next load, and an armed/in-flight cycle
  is never re-planned mid-flight (the AD-27 discard-on-active discipline extended to owner edits);
  BPM/key tag behaviour is unchanged and owner edits are never written to tags. **Suggest
  candidates:** the groove-scan's mass-gated candidate bars **plus the steady-start bar-0 line**
  (the position class the establishment rule structurally never re-picks) persist at capture time
  as an additional additive, engine-derived, fingerprint-stamped document — no raw signals are
  persisted; pre-increment rows lack it and the editor's Suggest affordance shows disabled until
  the next natural capture, and the editor never triggers analysis at edit time. The candidates
  document persists what the derivation pass **already computed** (the Story 6.1 `GrooveScanTrace`
  mass/gate data plus the derivation's steady-start bar-0 line) — it requires **no new
  detector-side output**, so the no-bump clause holds without a raw-signal-semantics change.

### AD-30 — Owner Cue Point = Preferred Transition Start; uncalibrated behavior unchanged

- **Binds:** transition scheduler (AD-28's precedence order), picker + no-repeat + AD-8 commit
  gate (AD-6, AD-7, AD-8), MixPlan (AD-6), Effective Grid (AD-29), render-snapshot boundary
  (AD-14)
- **Prevents:** the cue overriding the Mix-Out ceiling or manufacturing runway; a second owner of
  start selection; cue semantics leaking into the pick, the pool or the commit gate; uncalibrated
  tracks changing behavior; cue state crossing the lock-free boundary
- **Rule (2026-11-11):** when the **playing (outgoing) track** carries an owner cue, the
  scheduler treats the cued position as the **preferred Alignment Point candidate** within
  AD-28's existing precedence order — the blend is anchored at A = the cued phrase/bar position,
  with the Audible Blend Start following at S = A − R by construction (honoring an exact S
  directly would break the lattice candidate set, since S = A − R with R quantized to the
  incoming anchor). **Honored** iff the anchored envelope uses the full/extended duration
  D = max(W, R) and completes at/before the Mix-Out Point ceiling C — the ceiling stays hard and
  the Mix Window stays a default duration, never a floor. An **early cue** (earlier than the
  default pick) moves the whole envelope earlier at the same duration; it does not extend the
  envelope to the ceiling. A cue that only admits **genuine compression** is not honored —
  compression-honoring of a late cue is deferred wholesale and the full/extended class always
  wins; the not-honored outcome and its reason are recorded. When the cued position is not itself
  a Phrase Boundary, the scheduler anchors A at the **cue's own bar line** (the bar-lane class) —
  the phrase-over-bar preference governs only the uncued default search, never an owner-marked
  position. A cue anchoring **no viable envelope** (past C, or leaving less runway
  than the minimum-envelope floor requires) is not honored. Every not-honored outcome is recorded
  with its reason in **MixPlan** (AD-6; separately named nullable fields per the AD-28 Recorded
  clause, legacy meanings retained), as is the owner-grid provenance of any plan scheduled on the
  Effective Grid. The cue affects **timing and exit only**: picker scoring stays harmonic-key +
  BPM, the no-repeat pool and the AD-8 bounded commit gate are untouched, and a track with no
  owner documents schedules byte-identically to pre-editor behavior. The cue is a **control-thread
  read** for scheduling (the `musicalKey` precedent) — never mixed into the audio-facing
  `DeckState`/`MixerState` and never a live mutation across the lock-free boundary (AD-14, AD-28).

## Consistency Conventions

| Concern | Convention |
| --- | --- |
| Naming | Single Kotlin codebase, one name per module: `composeApp`, `sharedCore`, `platformAudio`. Domain terms: `MixerState`, `MixPlan`, `command`/`action`, decks. |
| Data & formats | All persistence via kotlinx.serialization (AD-12); SQLDelight is the single schema source (AD-11); audio frames are float at 48 kHz (AD-15); analysis data versioned in the sidecar (AD-9, AD-26); BPM/key also written to the MP3 tag via jaudiotagger for interop; raw detection DSP lives in the platformAudio detection port (AD-10), while structure derivation (Beat Grid anchor, Phrase map, Outro classification, Mix-Out Point) is pure core logic over those signals (AD-27). |
| State & cross-cutting | One MixerState projection (AD-3); mutations only through the command/action pipeline + single reducer — no direct mutation from UI; user input wins over automation per control with 3 s resume (AD-4); audio thread reads only snapshot + decode ring buffers, never stores (AD-14). |
| Timing | All scheduling expressed as frame-position targets on the master frame clock (AD-20); never wall-clock. |

## Stack

SEED — verified current at authoring; the code owns this once it exists. Media3 and JLayer
are **intentional floating pins** ("latest stable at build time") — fast-moving components
resolved at build time; every other row is pinned.

| Name | Version |
| --- | --- |
| Kotlin | 2.4.10 |
| Compose Multiplatform | 1.11.1 |
| SQLDelight | 2.3.2 (Android driver requires minSdk 23) |
| kotlinx.serialization | 1.11.0 (runtime built on Kotlin 2.3.20; compiler plugin ships in lockstep with Kotlin 2.4.10 — the serialization Gradle plugin version follows the Kotlin version, the runtime artifact lags; pin the runtime that ships with 2.4.10 at first build) |
| Oboe (Android low-latency audio) | 1.10.0 |
| SoundTouch (time-stretch/pitch + BPM estimation) | 2.4.x (2.4.1) |
| jaudiotagger (MP3 tag read/write) | latest stable at build time (JVM, both targets) |
| Key + beat-grid detection | native DSP kernels in platformAudio detection port (algorithm choice pinned at analysis story; sidecar contract versioned) |
| Android Media3 (AA media session) | latest stable at build time |
| JLayer (desktop mp3 SPI) | latest stable at build time |
| Platforms | Android Galaxy Z Fold7 (deploy) / Windows 11 desktop (dev/test) |
| Note | 192/256 are bitrates (kbps), not sample rates; the 48 kHz output anchor does not affect MP3 quality. |

## Structural Seed

Container view:

```mermaid
flowchart LR
    subgraph composeApp[composeApp — shared Compose UI]
        uiCommon[commonMain: view states, projections]
        uiAndroid[androidMain: Fold7 app + SAF folder grant]
        uiDesktop[desktopMain: Windows app]
        aaAdapter[Android Auto Media3 MediaSessionService]
    end
    subgraph sharedCore[sharedCore — pure Kotlin, zero-platform]
        engine[decision core: picker, MixerState + reducer, orchestration, analysis, metadata, persist]
    end
    subgraph platformAudio[platformAudio — thin real-time layer]
        sinkAndroid[android: Oboe low-latency + MediaCodec decode-ahead]
        sinkDesktop[desktop: WASAPI fixed buffer + JavaSound/JLayer]
        detect[detect: native analysis DSP - BPM + key + beat-grid]
        clock[master frame clock]
    end
    uiCommon --> engine
    uiAndroid --> engine
    uiDesktop --> engine
    aaAdapter --> engine
    engine -->|audio port| sinkAndroid
    engine -->|audio port| sinkDesktop
    engine -->|detection port| detect
    clock -->|frame position| engine
```

Minimal source tree:

```text
{root}/
  composeApp/          # shared Compose UI — projections of MixerState, command emission
    commonMain/        # shared UI; folded/unfolded view states (AD-19)
    androidMain/       # Fold7 app + SAF ingest (AD-22) + AA Media3 adapter (AD-17)
    desktopMain/       # Windows app — primary test surface, both view states selectable
  sharedCore/          # pure Kotlin, zero-platform — the decision core
    core/              # MixerState, action pipeline, single reducer, audio orchestration, frame targets (AD-20)
    picker/            # MixPlan cycle: pool -> filter no-repeat -> score -> choose -> commit
    analysis/          # orchestration + structure derivation: worker lifecycle, sidecar versioning, results merge, beat-grid/phrase/outro derivation (AD-8, AD-27)
    metadata/          # SQLDelight schema, sidecar cache, jaudiotagger MP3 tag read/write (AD-9)
    persist/           # kotlinx.serialization session save/restore (AD-5, AD-12)
  platformAudio/       # thin real-time sinks + decoders — pull-based render graph
    android/           # Oboe low-latency sink + MediaCodec decode-ahead ring buffers
    desktop/           # WASAPI fixed-buffer sink + JavaSound/JLayer (AD-23)
    detect/            # native analysis-DSP kernels — RAW signals only: BPM (SoundTouch), beat positions, downbeat candidates, energy envelope (AD-10, AD-27)
```

Deployment & environments — the operational envelope:

```mermaid
flowchart LR
    build[composeApp + sharedCore + platformAudio] -->|Android build| apk[Android APK — Fold7 deploy target]
    build -->|Desktop build| win[Windows 11 desktop app — dev/test surface]
    apk --> fgs[media foreground service — keeps mixer alive in background]
    fgs --> aa[Android Auto — Media3 MediaSessionService projection]
    sharedCore[sharedCore] --> db[(SQLite + local files only)]
```

MVP builds to an Android APK (Fold7 deploy, minSdk 23) and a Windows 11 desktop app
(dev/test). There is no server infrastructure; all state lives in SQLite + local files. CI,
signing, and crash reporting are deferred (see Deferred).

## Capability → Architecture Map

| Capability / Area | Lives in | Governed by |
| --- | --- | --- |
| FR-1.1 Browse a local audio library | sharedCore (metadata) + platformAudio (decode/detect) + composeApp (SAF ingest) | AD-11, AD-13, AD-22 |
| FR-1.2 Dynamic filtering by Genre/Artist/Album/Year | sharedCore (metadata) | AD-11 |
| FR-1.3 Include-all (ignore filter) mode | sharedCore (metadata) | AD-11 |
| FR-1.4 Read BPM/key tag; detect if missing; write back | sharedCore (analysis orchestration + metadata) + platformAudio (detect) | AD-8, AD-9, AD-10 |
| FR-2.1 Two decks; folded/unfolded layouts | composeApp | AD-19, AD-1 |
| FR-2.2 Progress line, time, phrase markers | composeApp + sharedCore | AD-3, AD-10 (phrase markers now backed by the Phrase map, AD-26; rendering them is a separate UI story) |
| FR-2.3 Per-deck 3-band EQ + master volume, bidirectional | composeApp + sharedCore + platformAudio | AD-2, AD-3, AD-4 (master volume is user-only; automation never writes it — automation drives per-deck gain/EQ via AD-21) |
| FR-2.4 Crossfader (visible by default; hide/reveal on fold) | composeApp | AD-3, AD-19, AD-21 |
| FR-2.5 Tempo: auto-lock, CDJ slider, speed-bump, jog | sharedCore (reducer) + composeApp + platformAudio (jog rate-bend) | AD-2, AD-3, AD-4, AD-25 |
| FR-3.1 Detect BPM + establish beat grid | sharedCore (analysis orchestration) + platformAudio (detect) | AD-10, AD-16 |
| FR-3.2 Bars and phrases (structure awareness) | sharedCore (analysis) + platformAudio (detect port) | AD-10, AD-26, AD-27 — structure lane now shipping (2026-10-18 increment); detector algorithm pinned at the analysis story |
| FR-3.3 Next-track pick: BPM ±8–10% + Camelot, fallback BPM+no-repeat | sharedCore (picker) | AD-6, AD-7, AD-8 (commit requires analysis) |
| FR-3.4 Audible blend + phrase/bar-aligned steady beat + envelope | sharedCore (core) + platformAudio (render) | AD-2, AD-10, AD-20, AD-21, AD-28 |
| FR-3.5 Total audible window (16/32/64 controls, default 16; safe long-run-up extension) | sharedCore (core) | AD-10, AD-21, AD-28 |
| FR-3.6 Override: skip the pick / force a track | sharedCore (picker + reducer) + composeApp | AD-4, AD-6 |
| FR-4.1 Continuous auto-DJ, no dead air | sharedCore (core) | AD-2, AD-7 |
| FR-4.2 Session survives kill/restart | sharedCore (persist) | AD-5, AD-12 |
| FR-4.3 Android Auto media app (own icon, hands-free start/stop) | composeApp (androidMain) | AD-17, AD-5, AD-24 |
| FR-5.1 YT third-deck panel (Fold7) | — | DEFERRED (post-MVP; port design preserved) |
| FR-5.2 YT track-end handoff to local set | — | DEFERRED |
| FR-5.3 Windows YT companion parity, non-blocking | — | DEFERRED |
| NFR-1 Functional parity Android/Windows at all times | all modules | AD-1, AD-11, AD-19 |
| NFR-2 Folded/unfolded first-class states | composeApp | AD-19 |
| NFR-3 On-load analysis with caching; hundreds-scale library | sharedCore | AD-8, AD-9, AD-11 |
| NFR-4 AA session continues in background/standby | composeApp (androidMain) + sharedCore | AD-17, AD-24, AD-5 |

Rows below are the **Analysis Enhancements increment** (`prd-OCBP Auto Mixer-2026-10-18`); `ENH FR-n` / `ENH NFR-n` disambiguate its local IDs from the MVP PRD's dotted IDs.

| Capability / Area | Lives in | Governed by |
| --- | --- | --- |
| ENH FR-1 / FR-2 Beatgridding — true Beat Grid + Downbeat anchor + Off-Grid Intro handling | sharedCore (analysis: derivation) + platformAudio (detect port: raw signals) | AD-26, AD-27, AD-10 |
| ENH FR-3 Outro Anatomy — ending classification + Mix-Out Point | sharedCore (analysis: derivation) + platformAudio (detect port: raw signals) | AD-26, AD-27 |
| ENH FR-4 Phrase Analysis — labelled arrangement map (Intro/Up/Down/Drop/Outro) | sharedCore (analysis: derivation) + platformAudio (detect port: raw signals) | AD-26, AD-27 |
| ENH FR-5 / FR-6 Audible run-up + phrase-aligned steady beat + safe Blend End | sharedCore (core: transition scheduler) + platformAudio (render envelope) | AD-28, AD-21, AD-20, AD-2 |
| ENH FR-7 / FR-8 Graceful degradation + picker unchanged | sharedCore (core: scheduler + picker) | AD-28, AD-7, AD-8, AD-10 |
| ENH NFR-A–E Lazy + bounded analysis, sidecar-versioned, tag behaviour unchanged, parity | all modules | AD-8, AD-9, AD-11, AD-14, AD-26 |

Rows below are the **Owner Grid/Cue Editor increment** (`prd-OCBP Auto Mixer-2026-11-10`); its PRD-local `FR-n` (bare) disambiguate from the MVP PRD's dotted IDs.

| Capability / Area | Lives in | Governed by |
| --- | --- | --- |
| OGC FR-1/2 Editor surface — Editor Overlay + Waveform Overlay, deck-waveform + library entries, unfolded only | composeApp | AD-3, AD-18, AD-19, AD-29 |
| OGC FR-3/4/5 Grid calibration primitives — Bar-Index Nudge, Beat-Phase Rotate, Interval Micro-Stretch | sharedCore (calibration transform) + composeApp | AD-29, AD-27 (discard-on-active extension) |
| OGC FR-6 Suggest affordance (persisted scan candidates + bar-0 line) | sharedCore (capture lane + candidates doc) + composeApp | AD-29, AD-26 |
| OGC FR-7/8 Owner Cue Point — authoring + Preferred Transition Start in the AD-28 precedence | sharedCore (core: scheduler) + composeApp | AD-30, AD-28, AD-6 |
| OGC FR-9 Audition — deck load & play from the in-editor grid | sharedCore + composeApp + platformAudio (load/transport) | AD-3, AD-13, AD-29 |
| OGC FR-10–13 Ownership, persistence, MixPlan recording, uncalibrated-tracks-unchanged | sharedCore (metadata + persist + core) | AD-29, AD-30, AD-6, AD-11, AD-12 |
| OGC NFR-A–E Parity, additive sidecar-only owner docs, tags unchanged, live-set safety, UX tokens | all modules | AD-29, AD-30, AD-26, AD-14, AD-18 |

## Deferred

| Deferred item | Why it can wait | Revisit condition |
| --- | --- | --- |
| YT Music companion (FR-5.1–5.3) | Accessibility bridge is the most fragile/OS-dependent integration and adds event-feed complexity (track-end detection); high cost, non-blocking to the core value of hands-free local mixing. | Post-MVP, when local mixing is proven; model as a port — abstract `MusicCompanion` (play/pause/skip/next/now-playing/track-ended) with a Fold7 accessibility-bridge impl + Windows browser impl; handoff fires a local set when a YT track ends. |
| Phrase/structure detection (FR-3.2 remainder) | MVP timeline must not be hostage to unproven structure-detection research; beat-grid + 16-bar window + time-in-track heuristic already covers transitions. FR-2.2 phrase markers are unreachable until this lane ships. | **Resolved 2026-10-18** — see `prd-OCBP Auto Mixer-2026-10-18` and AD-26/AD-27/AD-28. The pluggable structure lane now ships (beat-grid + Phrase map + Outro anatomy/Mix-Out Point); the analysis-versioned sidecar interface held, so it landed without core re-architecture. The concrete detector algorithm stays the AD-10 build-spike pin. |
| Device-adaptive latency tuning | MVP uses a simple fixed-buffer strategy (Oboe low-latency Android, fixed buffer Windows); the 48 kHz anchor is unaffected by bitrate. | Post-MVP when low-latency tuning matters; Oboe offers automatic latency tuning to adopt. |
| Fine mix-window tuning beyond 8 bars | 8 bars (~10–12 s at 174 BPM) was the original agreed default; fade-length buttons already live-adjust upcoming transitions; no session data yet. | **Resolved 2026-09-01** — see `sprint-change-proposal-2026-09-01.md`. The first real sessions showed 4/8/16 bars was too short; range widened to 16/32/64 bars (default 16), deliberately capped at 64 (not a higher option) to limit how often a larger window pushes shorter tracks into the AD-7 earliest-viable-boundary fallback. |
| Bundled-ffmpeg full format coverage | Platform decode covers MP3/flac/wav/etc. and avoids the ffmpeg-native maintenance burden in MVP. | If platform decode proves insufficient for the format set; extend via the decode-port interface. |
| Full library re-scan / file-watch | AD-22 tombstone/flagging covers removed + revoked URIs at open; a watcher or full re-scan adds complexity with little MVP value. | When library churn (added/removed files) becomes a real usage pattern. |
| FLAC on Windows desktop | Desktop MVP parity is declared as mp3 + wav (AD-23); DnB library is mp3-dominant. | If desktop needs FLAC; extend via the decode-port (AD-13). |
| CI pipeline, code signing, crash reporting | Personal MVP; local Gradle builds + ADB/desktop runs are the working path; adds setup cost with little MVP value. | When an installable/testable milestone (e.g. Alpha for the Fold7) is reached. |
| Phase-automation resume mechanism (AD-4) | AD-4 says a jog suspends phase automation and it re-engages after 3 s ramping to the plan target, but no phase-automation render mechanism, command, or write-back path exists yet (AD-25 supplies only the audible jog bend, not the resume ramp). | When the automation engine gains a phase-correct control (post-MVP); AD-25 leaves `jogPhaseOffset` as the UI/phase record until then. |
| Whole-track analysis capture budget (Fold7) | Structure derivation (Phrase map / Outro / Mix-Out Point) needs whole-track signal capture; the MVP lane only sampled a short window, so the per-track wall-clock cost is unmeasured (NFR-C). | The increment's **first build spike** — measure whole-track capture off the playback path on the Fold7 before fixing the lane shape; feeds NFR-C. |
| Beat-Grid / Phrase / Outro detector library pin | AD-10 already defers the concrete detector to a build spike; the increment fixes only *where* the logic lives (AD-26/AD-27), not which library. | At the analysis story: pick a KMP-viable detector for both targets, with a license axis (avoid a distribution-incompatible licence; SoundTouch is LGPL). |
| Manual grid editing / downbeat nudge | The increment trusts the automatic grid; a PRD non-goal. | **Resolved 2026-11-10** — the Owner Grid/Cue Editor increment (`prd-OCBP Auto Mixer-2026-11-10`) ships per-track calibration (Bar-Index Nudge / Beat-Phase Rotate / Interval Micro-Stretch) with owner-authored, never-overwritten sidecar docs; see AD-29/AD-30. Residual: the deck start-in cue (the incoming deck starting at the cue) stays post-MVP — it would break the frame-0 origin contract AD-28's origins clause settles. |
| Loop-to-extend Uneven Outros | The increment resolves an Uneven Outro to the nearest viable Phrase Boundary; no DJ-style loop extension. | Candidate next increment. |
| Drop-avoidance / energy-reactive timing | The increment consumes Phrase boundaries + Mix-Out Point only; it does not react to the Up/Down energy curve (PRD non-goal). | Post-increment, if sets want drop-aware timing. |
| Stack minor refresh (Oboe 1.10.0 → 1.11.0; SQLDelight 2.3.2 → 2.4.1) | Tech-currency lens flagged both one minor behind (2026-10); additive/low-risk, and the Stack is a SEED verified at authoring. | When a build next touches these deps; re-verify AD-24's minSdk-23 driver claim if SQLDelight is bumped. |
