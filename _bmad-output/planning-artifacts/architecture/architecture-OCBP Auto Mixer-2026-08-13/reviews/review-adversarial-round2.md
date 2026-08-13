# Adversarial Review Round 2 — OCBP Auto Mixer Architecture Spine

- **Gate:** Architecture Reviewer Gate
- **Method:** second-pass adversarial — verify the 8 prior fixes, then two-unit divergence attack on the seams those fixes introduced or left open
- **Reviewed:** `ARCHITECTURE-SPINE.md` (2026-08-13, post-fix revision, AD-1..AD-24) against `prd.md` + `addendum.md`
- **Reviewer role:** adversary (round 2)
- **Date:** 2026-08-13
- **Mermaid check:** all three diagrams parsed with `mermaid@11` (`mermaid.parse`) — **syntactically valid**; see LOW-5 for the one version-fragile construct.

## Verdict

The 8 round-1 holes are fixed (7 fully, 1 partially); the spine is coherent enough to build against. Three new HIGH seams remain where two faithful implementers still diverge — analysis-lane native-tech placement under AD-1/AD-18, the decode-ahead vs lazy-analysis pacing gate, and master-clock epoch on restore under AD-5/AD-20 — plus four MEDIUM and five LOW. Close the three HIGHs before stories that touch `sharedCore/analysis`, deck-prep, or `persist/`.

## Prior-fix verification

| # | Round-1 finding | Status | Residual |
| --- | --- | --- | --- |
| 1 | No one owns the clock | **HOLDS (partial)** | AD-20 pins clock ownership + "core schedules frame targets; never wall-clock." Residual: the publish-vs-evaluate mechanism is still unpinned (MEDIUM-4), and the master-clock epoch has no restore story (HIGH-3). |
| 2 | Transition envelope has no node | **HOLDS** | AD-21 per-deck gain between EQ and mixer; AD-2 + paradigm graph updated; crossfader pinned user-only. Residual: whether per-deck gain is also a *user* control is unowned (MEDIUM-1). |
| 3 | AD-4 "for that control" undefined | **HOLDS** | Control tree enumerated (jog phase-only, never aborts BPM/tempo; tempo slider/speed-bump do), per-control resume timers, gradual re-engagement. Residual: resume *arrival time* for interrupted trajectories (MEDIUM-5). Note: the recommended anchored-vs-trajectory split was *not* adopted — AD-4 now uniformly re-asserts the plan target after 3 s, so BPM lock gradually pulls back to the anchor. Internally consistent (gradual, not instant), but the opposite of the round-1 prescription ("resume must never re-assert an anchored target"). Not a hole; a deliberate deviation worth recording. |
| 4 | Analysis crosses lock-free boundary unowned | **HOLDS** | AD-8/AD-14: worker → command → reducer → fresh snapshot; audio thread never touches stores. Residual: the native *technology* the analysis lane uses has no home (HIGH-1). |
| 5 | Mid-flight MixPlan not replayable | **HOLDS** | AD-5 now includes decision inputs, frame-accurate progress, AD-4 flags; AD-6 records decision inputs. Residual: restore/epoch + post-commit analysis replanning (HIGH-2, HIGH-3). |
| 6 | AD-13 vs AD-14 decode contradiction | **HOLDS** | AD-13 rewrite: decode on control/IO side into per-deck ring buffers; callback pulls decoded frames. Residual: underrun policy + decoder-thread identity (LOW-4). |
| 7 | AA Media3 / FGS obligations | **HOLDS** | AD-17 Media3 `MediaSessionService`; AD-24 media foreground service. Residual: FGS type/permission detail (LOW-3). |
| 8 | Ops envelope | **HOLDS** | AD-24 minSdk 23 + FGS + no infra; CI/signing/crash in Deferred. minSdk probe clean: 23 ≥ CMP floor (API 21), Oboe (16), Media3 (21); SQLDelight 2.3.2 (23) is binding and honored. |

## Findings

### HIGH-1 — The analysis lane needs native DSP but AD-1/AD-18 give native code no home

**Attack.** AD-16 binds "the analysis lane" to SoundTouch's BPM estimation (`ARCHITECTURE-SPINE.md:198-205`). AD-18 places `analysis` inside sharedCore — "pure Kotlin **zero-platform** brain" (`:218-225`). AD-1 confines native interop to "the audio-sink/decoder boundary" (`:55-60`). SoundTouch is native C++ (JNI on Android, JNI/JNA on desktop). FR-3.1 additionally requires a beat grid and key — no technology is named for either (round-1 rubric review H1, still open).

- **Unit A** puts a SoundTouch JNI wrapper in `sharedCore/analysis` so the analysis lane can call it. Obey's AD-16 + AD-18's "analysis lives in sharedCore." Violates AD-1's interop boundary and "zero-platform."
- **Unit B** declares a `BpmDetector`/`KeyDetector` port in sharedCore, implemented in platformAudio and injected at composition. Obey's AD-18 dependency direction and AD-1. Now "the analysis lane" spans two modules and the analysis capability is smuggled into the render layer — its lifecycle, error handling, and thread placement are up for grabs.

Both are faithful to the spine as written; they disagree on the module that owns native DSP and on whether `sharedCore` stays literally pure. Expensive to reconcile after stories split along module lines.

**What closes it.** One AD: analysis DSP is a sharedCore-declared port, platformAudio supplies the native implementation (SoundTouch JNI), and AD-1's boundary sentence is widened to "audio-sink/decoder/DSP boundary" — or the interop is explicitly permitted in sharedCore. Also name/pin the beat-grid and key detectors (or a defined degradation path) so FR-3.1 data has a single source.

### HIGH-2 — Decode-ahead vs lazy analysis: nobody owns "who waits" when an unanalyzed track is committed to a deck

**Attack.** AD-8 explicitly contemplates mixing a track that is "not analyzed yet" mid-session (`:120-128`). AD-13 feeds per-deck decode ring buffers *ahead* of the callback (`:165-175`). AD-6 commits a future-dated MixPlan timeline (`:102-110`). The incoming deck cannot render or align until it has BPM + beat grid (stretch ratio, bar boundaries) — and cannot decode meaningfully without the stretch ratio.

- **Unit A ("decode gates")** starts decode-ahead the moment the picker commits the track. If analysis is still running when the decode lead time elapses, the deck isn't ready at the scheduled transition frame. The only deferral is to keep the outgoing deck playing — but AD-7 forbids "the current track is the fallback" (`:116`). Unit A is therefore trapped: AD-7 forbids its only escape.
- **Unit B ("analysis gates")** treats "first mix encounter" as load-to-deck: the picker won't commit a track until analysis completes, so decode-ahead always has a ratio. But that blocks the commit path on analysis — the exact stall AD-8's "library load never blocks on analysis" and "never blocks the first-mix path" exist to prevent.

Neither reads as wrong; the spine never says (a) whether an unanalyzed track may be committed to the MixPlan timeline, (b) who paces deck readiness, or (c) whether the committed MixPlan's frame targets may be revised when analysis lands mid-transition (which would also dirty the AD-5 persisted plan).

**What closes it.** New AD: "a track with no analysis may enter the MixPlan, but its transition frame is provisional; when analysis lands, the core re-commits the timeline via the reducer before the transition window opens; if analysis has not landed by the window, AD-7's softener re-picks the incoming track (never the current track as fallback)." Pin who waits: the *timeline*, not the decode buffer.

### HIGH-3 — Restore: the master clock restarts every process and nobody owns the epoch

**Attack.** AD-5 persists a "frame-accurate progress position" (`:93-100`). AD-20 defines the master frame clock as "a monotonic frame counter advancing on the audio callback" and "audio/tests drive the clock; **nothing else does**" (`:238-247`). On kill/restart the audio stream starts fresh — the counter is at 0 in a new process, so a persisted master-clock frame is meaningless unless something re-anchors it. AD-20's "nothing else drives the clock" forbids seeding; AD-5's promise ("resume where it left off", FR-4.2, UJ-5) requires it.

- **Unit A** reads "progress position" as *source-sample offset in the current track*; on restore it seeks the file and re-derives the next transition at the next bar boundary from the restored deck state. The mid-flight envelope is abandoned (audible seam on restart — the "jarring edit" the success criteria forbid). It also re-derives timing, so the AD-6 "replayable" promise degrades to "re-runnable."
- **Unit B** reads "progress position" as *session-epoch master-clock frames*; on restore it seeds the new clock's offset from the restored snapshot and continues the envelope mid-ramp. Requires the audio port to accept a clock offset — which AD-20's "nothing else drives the clock" doesn't grant, and which makes the reducer's timing non-deterministic unless the restored epoch is itself recorded as a decision input (AD-5 never enumerates it).

The spine never says whose frames "frame-accurate progress position" is, who re-anchors the clock, or whether the clock reading is a recorded decision input for replay determinism.

**What closes it.** Extend AD-5/AD-20: the persisted progress is in *source-sample* frames on the current deck *and* a session-epoch frame offset; the restored process re-anchors the master clock from the epoch (via the audio port — an explicit exception to "nothing else drives the clock"), and the epoch offset is part of the recorded decision inputs. State that a mid-flight transition resumes mid-ramp, not at the next bar.

### MEDIUM-1 — AD-21's "AD-4 governs which side drives a given gain control" implies a user gain control the PRD never provides

**Attack.** AD-21 says AD-4 "governs which side drives a given gain control at any moment" (`:249-257`). The addendum control surface lists only overall volume, per-deck EQ, and crossfader (`addendum.md:6-15`) — no per-deck gain/trim knob.

- **Unit A** adds a per-deck channel-gain knob (standard mixer); a user touch mid-envelope aborts that deck's envelope per AD-4 and resumes after 3 s.
- **Unit B** keeps per-deck gain automation-only (no knob); the transition envelope can never be user-interrupted.

Different control set, different envelope-interrupt surface, different AD-4 applicability. **What closes it:** one sentence pinning whether per-deck gain is a user control or automation-only.

### MEDIUM-2 — AD-22 "treats them as local files" is false for SAF, and URI→track-row identity has no owner

**Attack.** AD-22: "The ingest port yields a list of audio file URIs; the rest of the system treats them as local files" (`:259-265`). On Android those are `content://` URIs — no local path; access needs a stream and outlives the process only via `takePersistableUriPermission`, which the spine never mentions. AD-11's schema lists "tracks" but no identity key (`:150-156`).

- **Unit A** copies/normalizes granted files into app-private storage; rows keyed by content hash; re-ingest dedups by hash; SAF grant need not persist.
- **Unit B** stores `content://` URIs as identity (SAF doc ID + persisted grant); dedups by doc ID. A lost grant leaves the AD-11 library pointing at dead URIs, and a restored session (AD-5) referencing that track cannot resume — FR-4.2 breaks.

**What closes it:** pin the URI→track-row owner (identity key, copy-vs-stream, `takePersistableUriPermission` obligation) so AD-22 + AD-11 + AD-5 compose.

### MEDIUM-3 — AD-23's "parity = mp3 + wav" sits uneasily against NFR-1/FR-1.1, and undecodable-track pool membership is unowned

**Attack.** AD-13 says "format support = what the port decodes" — Android's port decodes flac/etc., desktop's is declared mp3+wav (AD-23, `:267-273`; Deferred row `:412`). FR-1.1 is "MP3 **and other files the app decodes**" and NFR-1 demands identical behavior per target. The boundary is *stated*, but two units disagree on what the same library means per target:

- **Unit A** restricts the Android library/pool to mp3+wav in MVP so both targets are truly identical (FLAC excluded from ingest or flagged).
- **Unit B** lets each target index what it decodes; the pool on Android contains FLAC that Windows can't touch. Whoever picks a track a target can't decode — the picker's pool filter (AD-6/AD-11) vs a runtime skip — is unowned, and an undecodable committed track is not an AD-7 "soften" case.

**What closes it:** one sentence on whether "decodable on this target" is a pool predicate and whether ingest normalizes format sets per target.

### MEDIUM-4 — Residual of fix 1: "control thread consumes the latest frame position to decide what target to publish next" vs AD-2's "never decides" (AD-20, AD-14)

**Attack.** For a 10 s ramp, someone must turn the two endpoint frame targets into per-sample values.

- **Unit A** reads AD-20 as committing *schedule segments* ({startFrame, startValue, endFrame, endValue}); the render callback evaluates the segment at its frame. Sample-accurate; AD-14's "reads the latest snapshot" covers this.
- **Unit B** reads AD-20's "decide what target to publish next" literally: the control thread polls the frame position at its own cadence and publishes instantaneous values. Transitions then start up to one control tick late, ramps are staircase-quantized — the beat alignment AD-20 exists to protect.

The spine never grants the render callback the right to *evaluate* a committed schedule, and AD-2's "the render callback … never decides" (`:69-71`) actively pushes toward Unit B. **What closes it:** "the render callback may evaluate pure, committed frame-target schedules (interpolate a segment at its frame); evaluation is not deciding" + a pinned control publish cadence (event-driven, not periodic).

### MEDIUM-5 — Residual of fix 3: interrupted-trajectory resume pins the value path but not the arrival time

**Attack.** AD-4: automation "ramps from the user's current setting toward the plan target." For an interrupted envelope the *end time* is unspecified: re-anchored onto the original musical schedule (arrives late, overruns the 8-bar window, the other deck's parity window slides) vs re-targeted at current plan progress (steeper ramp, possible audible re-steer). Round-1 flagged this; the fix answered *what value* but not *when it arrives*. **What closes it:** "resume re-anchors the value onto the original musical schedule; target time is invariant."

### LOW-1 — Round-1 MEDIUM-6 (AA "skip" semantics) not in the fix set, still open
AD-17 names play/pause/skip but not what AA "skip" maps to (skip-the-pick vs advance-now) or the mid-transition rule.

### LOW-2 — Round-1 LOW (master volume automation ownership) still open
FR-2.3 names user *and* automation for EQ only; whether automation may ever write master volume is unpinned (matters for the AD-21 gain/envelope story).

### LOW-3 — AD-24 FGS type/permission detail unmentioned
`mediaPlayback` FGS type + `FOREGROUND_SERVICE_MEDIA_PLAYBACK` (API 34+) and `POST_NOTIFICATIONS` (13+) are unstated; Oboe's AAudio low-latency path needs API 27+ (23–26 falls back to OpenSL ES) — minSdk 23 is fine but the "low-latency" claim is API-gated.

### LOW-4 — Decode ring-buffer underrun policy + decoder-thread identity unowned
AD-13 says decode runs on "the control/IO side" but not whether that's the control thread itself or a third thread; and when the callback finds an empty ring buffer (underrun), silence-with-clock-advance vs hold-vs-replan is unpinned (interacts with HIGH-2).

### LOW-5 — Mermaid: verified clean, one version-fragile construct
All three diagrams parse under `mermaid@11`. The only construct likely to fail older parsers is the **semicolon inside the edge label** in diagram 1 (`composeApp -.->|no direct dependency; only via sharedCore audio port| platformAudio`, `:52`). Em-dashes and the compact `subgraph id[title]` form are fine. Prefer quoting that label (`|"..."|`) for safety.

## Closure summary

| # | Tier | Seam | Where | ADs to tighten/add |
| --- | --- | --- | --- | --- |
| 1 | HIGH | Analysis-lane native DSP has no home (zero-platform sharedCore vs native SoundTouch) | AD-16/AD-18/AD-1 | analysis DSP = sharedCore port, platformAudio impl; widen AD-1 boundary; pin beat-grid/key source |
| 2 | HIGH | Unanalyzed track committed to deck: who waits; committed-timeline revision on analysis landing | AD-8/AD-13/AD-6/AD-7 | provisional transition frame; re-commit on analysis; never current-track fallback |
| 3 | HIGH | Master-clock epoch on restore; "frame-accurate progress" is whose frames; replay determinism | AD-5/AD-20 | source-sample + session-epoch persistence; clock re-anchor exception; epoch as decision input |
| 4 | MED | Render-side evaluation never granted; control cadence quantization | AD-20/AD-2/AD-14 | grant evaluation of committed schedules; event-driven control publishing |
| 5 | MED | Per-deck gain as user control unpinned | AD-21/AD-4 | pin user knob vs automation-only |
| 6 | MED | SAF URI→row identity; grant persistence; "local files" fiction | AD-22/AD-11/AD-5 | identity key + copy-vs-stream + takePersistableUriPermission |
| 7 | MED | mp3+wav parity vs NFR-1; undecodable-track pool predicate | AD-23/AD-13/AD-6 | pool predicate + per-target format normalization |
| 8 | MED | Interrupted-trajectory resume arrival time | AD-4 | target-time invariant |
| 9 | LOW | AA skip semantics (round-1 open) | AD-17 | command map + in-transition rule |
| 10 | LOW | Master volume automation ownership (round-1 open) | FR-2.3 map | pin user-only or granted |
| 11 | LOW | FGS type/permission; Oboe API 27+ nuance | AD-24 | FGS `mediaPlayback` + perms |
| 12 | LOW | Decode underrun policy; decoder-thread identity | AD-13/AD-14 | underrun policy + thread map |
| 13 | LOW | Mermaid semicolon-in-label (version-fragile) | diagram 1 `:52` | quote the label |
## Closure record (round 3 — post-fix re-verification, 2026-08-13)

All 13 seams from the round-2 closure table and all rubric round-2 findings were addressed in
ARCHITECTURE-SPINE.md and logged in .memlog.md (entries 39-55). Lint clean (0 findings).

| # | Tier | Finding | Resolution |
| --- | --- | --- | --- |
| 1 | HIGH | Analysis-lane native DSP has no home | AD-1 boundary widened to "audio-sink, decoder, and analysis-DSP"; AD-18/sharedCore split to orchestration; platformAudio gains `detect/` port (diagram + tree updated); AD-10 pins BPM via SoundTouch + key/beat-grid via detection port with defined degradation path; detection data single-sourced in versioned sidecar |
| 2 | HIGH | Unanalyzed track committed to deck: who waits | AD-8 "commit requires analysis" — picker commits only analyzed candidates; unanalyzed prewarmed in background; bounded wait for nearest completing analysis; current track never fallback (AD-7). AD-13 decode-ahead feeds the analysis lane |
| 3 | HIGH | Master-clock epoch on restore | AD-5 epoch re-anchor — progress persisted as time-in-track + timeline position (not absolute frame); restore re-anchors clock at frame 0 and maps position onto fresh timeline; mid-transition resumes mid-ramp |
| 4 | MED | Render-side evaluation never granted | AD-2 "evaluating a committed schedule is not deciding"; AD-20 control publishes event-driven, never fixed cadence |
| 5 | MED | Per-deck gain as user control unpinned | AD-21 gain is internal render-graph stage, not a user knob; user controls stay EQ/master/crossfader/tempo/jog (FR-2.3/2.4/2.5) |
| 6 | MED | SAF URI->row identity | AD-22 takePersistableUriPermission; metadata layer owns URI->row mapping; content:// resolved via ContentResolver, not treated as local files; dead/revoked URIs flagged for re-grant; removed files tombstoned (full re-scan DEFERRED) |
| 7 | MED | mp3+wav parity vs NFR-1 | AD-23 "decodable on this target" is a pool predicate; pool excludes tracks the target cannot decode; NFR-1 holds per target |
| 8 | MED | Interrupted-trajectory resume arrival time | AD-4 resume arrival time invariant — value re-anchored onto original musical schedule; target time never slides |
| 9 | LOW | AA skip semantics | AD-17 AA "skip" = advance-now (same FR-3.6 command); mid-transition skip aborts envelope, re-picks at next bar (AD-7 applies) |
| 10 | LOW | Master volume automation ownership | FR-2.3 map: master volume is user-only; automation never writes it (drives per-deck gain/EQ per AD-21) |
| 11 | LOW | FGS type/permission; Oboe API 27+ nuance | AD-24 FGS type mediaPlayback (API 34+ perm, POST_NOTIFICATIONS API 13+); AAudio low-latency API 27+, OpenSL ES fallback 23-26 |
| 12 | LOW | Decode underrun policy; decoder-thread identity | AD-13 dedicated per-deck IO threads; underrun = silence + clock advances (no replan/hold) + log |
| 13 | LOW | Mermaid semicolon-in-label | Edge label reworded (no semicolon) |
| R-H1 | HIGH | Key/beat-grid detection unpinned | AD-10 pins tech (SoundTouch BPM + detection-port kernels) + spike-at-analysis-story + degradation path; single source = sidecar |
| R-M1 | MED | Serialization lockstep assertion false | Stack table corrected: 1.11.0 runtime based on Kotlin 2.3.20; plugin in tandem with compiler; spike before story breakdown |
| R-M2 | MED | MP3 tag library unnamed | AD-9 + Stack: jaudiotagger (JVM, both targets) |
| R-L1 | LOW | Floating pins inconsistent with stamp | Stack note: Media3/JLayer intentional floating pins; rest pinned |
| R-L2 | LOW | No re-scan/removed-file rule | AD-22 tombstone on open; full re-scan DEFERRED with revisit condition |
| R-L3 | LOW | Jog/3 s-resume ambiguity | AD-4 jog suspends that deck's phase automation under the same 3 s rule |

**Gate recommendation:** PASS. All criticals/highs/mediums from both round-2 reviewers closed; lint clean.
