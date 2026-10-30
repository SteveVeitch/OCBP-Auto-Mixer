# Adversarial Review Round 3 — OCBP Auto Mixer Architecture Spine (AD-25 jog rate-bend)

- **Gate:** Architecture Reviewer Gate
- **Method:** two-unit divergence attack focused on the AD-25 amendment — construct two builds one level down that each obey AD-1..AD-25 to the letter yet assemble into incompatible jog implementations
- **Reviewed:** `ARCHITECTURE-SPINE.md` (2026-10-17 revision, AD-1..AD-25, status final) + `.memlog.md` entries 64–66 against the live code seams (`DesktopAudioEngine.kt`, `OboeEngine.cpp`, `AudioEnginePort.kt`, `MixerController.kt`)
- **Reviewer role:** adversary (round 3)
- **Date:** 2026-10-17
- **Scope note:** AD-1..AD-24 were re-verified only where they intersect the jog path; this round attacks the amendment, not the closed round-1/2 findings.

## Verdict

AD-25 is directionally sound (consumer-side rate-bend is the right call; the memlog's producer-mispricing rationale is grounded in `DesktopAudioEngine.kt`'s actual pacing math) but it is written as a *decision*, not a *contract*: it names a bare `bend multiplier (absent = 1.0)` with no magnitude, endpoint, coordinate-space, or module-shape binding. Six seams remain where two faithful implementers diverge — and two of them produce products that disagree by an audible beat-and-a-half on every jog. Close CRITICAL-1 and CRITICAL-2 before any jog story is created; the rest gate the story that touches `routeThroughStretcher`/`OboeEngine::onAudioReady`.

## What AD-25 gets right (attack preconditions)

Worth stating so the findings don't read as rejection: (a) not writing `DeckState.tempo` genuinely closes the AD-4 "jog aborts tempo automation" corner by construction; (b) frame-indexed integration against audible output frames (not wall-clock) is the correct axis and matches the codebase's one-clock discipline; (c) the producer-mispricing rationale is real — the desktop stretch producer paces with `elapsedSec * SAMPLE_RATE * target` (`DesktopAudioEngine.kt:764-767`), so a mid-stream tempo re-price would burst/stall exactly as the memlog's `(gap)` entry says. The findings below are all seams the AD leaves *open*, not flaws in the choice itself.

---

## CRITICAL-1 — The bend protocol is a bare scalar; "≈1/8 beat per tap" has no owning unit and no enforceable shape

**Attack.** AD-25 (`:339-354`) commits a "render-only snapshot bend multiplier (absent = 1.0)" and claims the shift "nets ≈1/8 beat per tap." A multiplier alone cannot net a *bounded* shift. Someone must (1) convert "1/8 beat" into frames — a conversion that needs the beat grid and committed tempo, which live in sharedCore (`BarPhaseMath.effectiveBeatIntervalFrames(grid, tempo)`, exercised by `MixerController.kt:441-446`); the render snapshot has neither — `RenderSnapshot` carries `tempos` (stretch factors) but no BPM, no grid (`AudioEnginePort.kt:17-57`) — and (2) own the return to unity: the snapshot is built under a sticky merge discipline (`lastPublishedSnapshot` copy-merge, `MixerController.kt:398-472`, `:493-498`), so "absent = 1.0" only holds if someone *removes* the entry; under the merge precedent a published bend stays committed forever unless a revocation path exists. AD-25 pins none of magnitude-owner, endpoint, or revocation. Three obedient constructions:

- **Unit A (controller-sized segment):** `onJogNudge` computes `Δframes = beatIntervalFrames/8` and publishes `{targetShiftFrames, taperFrames}`; the render side integrates the multiplier until the accumulated shift equals the target, then revokes (mirrors `publishEnvelopeChange`'s revoke discipline). Controller owns magnitude; engine owns integration.
- **Unit B (engine-sized decay):** controller publishes only the multiplier (e.g. 1.05); the engine decays to 1.0 after a fixed, engine-chosen number of output frames. Engine owns magnitude — and, having no BPM, can never verify the 1/8-beat claim. Nudge size is a hidden engine constant.
- **Unit C (timer-held):** multiplier held until AD-4's 3 s wall-clock resume timer fires, then controller publishes 1.0. Net shift = f(multiplier, 3 s, tempo): at 174 BPM, 1/8 beat ≈ 43 ms; a 3 s hold of m = 1.05 nets ≈ 1.3 beats. The claimed nudge and the delivered nudge differ by ~30×.

Each obeys AD-25/AD-14/AD-20 to the letter. The shared-data *shapes* diverge ({mult} vs {mult, endFrame} vs {shiftFrames, taper}), so the port contract, the desktop snapshot field, and the Oboe JNI setter set (`OboeEngineJni.cpp:74-104` precedent: one JNI setter per per-deck scalar) are three different interfaces. Reconciliation cost lands exactly on the story that implements the jog.

**What closes it.** Tighten AD-25: the field is a bounded per-deck **jog segment** `{targetShiftFrames, taperFrames}` (or endAudibleFrame); `targetShiftFrames` is computed in sharedCore from the grid + committed tempo (the only unit that has both); the render side integrates and *revokes at segment end* (explicit removal from the map, same revoke-not-empty rule as schedules/tempos, `MixerController.kt:458-466`); the multiplier is never published bare and never held without an endpoint.

---

## CRITICAL-2 — The bend fractures the audible-frame coordinate space; envelope indexing, schedule closure, BarPhaseMath and the seek conversion all assume unbent audible = source/tempo

**Attack.** The codebase has exactly one musical coordinate: post-stretch **audible frames**, advanced "by OUT frames genuinely produced" (`DesktopAudioEngine.kt:674-678`; `OboeEngine.cpp:637-642`), and every timing consumer is keyed to it:

- transition envelopes walk it per output frame (`position++` from `chunkStartAudible`, `DesktopAudioEngine.kt:660-672`; `OboeEngine.cpp:628-634`) — AD-21's node;
- committed bar targets close against it (`completedScheduleTargets`, `DesktopAudioEngine.kt:686-694`; `OboeEngine.cpp:650-663`);
- `BarPhaseMath` plans *in* it, anchored on it (`MixerController.kt:441-446`);
- seek re-anchors it with a `frame / tempo` conversion that assumes the unbent mapping (`AudioEnginePort.kt:177-185`; `MixerController.kt:1692-1701`);
- the controller's transition waits poll it (`awaitAudibleBoundary`, `MixerController.kt:2555-2566`).

Under a consumer resampler at rate m, source frames consumed per output frame ≠ tempo⁻¹. Two conventions, both AD-obedient:

- **Unit A (output-frame-true):** the counter keeps advancing by emitted frames — honest to the port KDoc's "genuinely produced" contract, but now it *under-reports musical progress by the accumulated bend*. Scheduled bar targets fire late by up to the jog amount (a transition that was planned to start on a bar starts ~beat/8 after it); the outgoing envelope completes off-bar; the `frame / tempo` seek conversion desyncs by the same term for the rest of the track.
- **Unit B (music-frame-true):** the counter advances by bend-integrated source frames — musically honest, but then the envelope loop's `position++` per *output* frame walks positions that were never output frames (gain sampled at the wrong ramp points around every bend), the underrun-honesty rule "silence is not simulated track progress" (`AudioEnginePort.kt:101-107`) acquires a third case nobody defined, and the Story 2.13 semantics every prior test pins silently change meaning.

There is also a pause/AD-4 interaction neither unit handles: a paused deck's audible position is deliberately frozen and "pause/resume deliberately does NOTHING" to the schedule (`MixerController.kt:416-419`) — a frame-indexed bend can never finish integrating on a paused deck, while AD-4's 3 s resume timer is wall-clock (`delay(automationResumeDelayMs)`, `MixerController.kt:1644-1648`). On resume, phase automation re-engages against a half-realized shift.

**What closes it.** Tighten AD-20/AD-25: declare which space `audiblePositionFrames` reports once bends exist. Recommended shape: the counter stays output-frame-true, and the accumulated bend shift per deck is a *declared second term* that planning (BarPhaseMath anchors, envelope/schedule target derivation, seek re-anchor) subtracts — or the inverse convention, but one of them, named. Also pin the pause rule: a jog segment either freezes with the deck (integration paused, AD-4 timer suspended for that deck) or is revoked on pause — and the transition stall detectors must not treat a bend-active deck's zero-delta chunk as a frozen clock.

---

## HIGH-3 — Two owners of phase: `jogPhaseOffset` (state, wrapped, persisted) vs the render-side bend integral (engine-private, unwrapped); the AD-4 phase-resume ramp has no mechanism and no owner

**Attack.** AD-25 keeps `jogPhaseOffset` as "the UI/phase-automation record" and makes the bend render-only. That creates two phase accumulators in different units with no reconciliation path:

- the **state** record: `jogPhaseOffset` written only by the reducer, wrapped mod 1 beat (`MixerReducer.kt:317-323`), persisted with the session (`SessionSerializerTest.kt:80`), consumed by the UI;
- the **render** accumulator: engine-held fraction carry + integrated shift in raw frames, invisible to `MixerState`.

The codebase's own render-only precedent deliberately avoids this: envelopes keep the render value and the true-state record *as the same type* and commit both together (`publishEnvelopeChangeAndRecord`, `MixerController.kt:501-504` — "the record can never drift from what the render runs"). For the jog the record (wrapped beat fraction) and the render artifact (multiplier + frame integral) are different types with different wrap semantics, so drift is structural. Concretely: a kill after a realized jog restores `jogPhaseOffset = 0.3` (persisted) against audio that starts at grid position with no shift (the bend was render-only and is gone) — restored UI and restored audio disagree on phase by the whole jog, under an AD-5 epoch re-anchor that has no term for it.

Worse, AD-4's phase-resume rule ("phase re-engages after 3 s … ramping from the current phase toward the plan target") has **never had a mechanism** — `PhaseAutomationResumed` deliberately flips a flag "without touching jogPhaseOffset" (`Command.kt:158-159`, `MixerReducer.kt:326`), and `DeckJogNudged` is declared "the ONLY command that ever writes it," with the telling note that automation "would drive phase directly if it existed" (`Command.kt:145-154`). Under AD-25 that ramp becomes a time-shaped *bend trajectory*, so:

- **Unit A (controller-driven ramp):** the controller publishes bend values over time — its only wake-up precedent is polling `audiblePositionFrames` (`awaitAudibleBoundary`), colliding with AD-20's "event-driven … never on a fixed polling cadence" (`:285-287`); a "fixed publishing cadence" for the ramp is the same forbidden shape.
- **Unit B (committed render-side segment):** obedient to AD-2's "evaluating a committed schedule is not deciding" — but the segment's end value must be written *back* into `jogPhaseOffset` for the record/UI, which is a second mutation path or a completion event that does not exist; and mid-ramp kill persists a record audio never realized while losing the realization audio did.

Both obey AD-3/AD-4/AD-20/AD-25 to the letter; they disagree on who owns phase during the ramp and what "record" means after it.

**What closes it.** One AD (or a tightened AD-25 clause): `jogPhaseOffset` is the authoritative phase record; the bend is a bounded realization segment *derived deterministically from it* (same pattern as the envelope record/render pair, same type family); the AD-4 phase-resume ramp is a committed segment with a declared completion signal that updates the record through the pipeline; and session restore either re-derives the realization from the record or explicitly discards unrealized shift — stated, not implied.

---

## HIGH-4 — Stretch + bend simultaneously: producer paced by wall-clock × tempo, consumer draining at tempo × m; sustained bends starve the post-stretch ring, and the only workaround is a second owner of tempo

**Attack.** AD-16/AD-25 leave two rate stages active at once with two different clocks. The desktop producer fills `postStretchRing` (capacity 48 000 frames, `DesktopAudioEngine.kt:49`) paced purely by `elapsedSec * SAMPLE_RATE * target` (`:764-767`); the writer drains it via `routeThroughStretcher` (`:891-927`). A consumer resampler at m > 1 drains source frames faster than 1.0 per output frame; the producer's budget is tempo-only and does not know. A *bounded* 1/8-beat shift is a one-off occupancy dip the 1 s ring absorbs — but UX-DR11's tap-and-hold is "repeated correction," and a sustained or repeated bend nets unbounded extra drain: the ring empties, `stretchProducerDecodeStarvation` fires, and the deck underruns *because of the jog itself*. AD-25's own escape clause ("a short read emits silence while the clock advances (AD-13)") means every such jog is an audible glitch by design. The alternative — bump the producer's feed rate during a bend — is literally "a second owner of committed tempo," the thing AD-25's *Prevents* line forbids, unless a separate feed-rate field is invented (a new snapshot field with its own owner, interacting with the 2026-09-27 pause re-base hardening class in the memlog's own `(gap)` entry). Unit A accepts the underruns; Unit B adds the feed-rate field. Both obey AD-13/AD-16/AD-25's letters.

Two sub-seams compound this:

1. **Chain position is unpinned.** AD-25 says "each deck's output stage." The actual chain is read → stretch → EQ → envelope × crossfader → sum (`DesktopAudioEngine.kt:622-672`, `OboeEngine.cpp:542-635`). Pre-EQ, post-EQ-pre-gain, or after the gain multiply are all "an output stage," and each changes what the envelope's per-frame `position++` walk indexes and which short-read counts as the underrun.
2. **Effective-rate semantics are unpinned.** With tempo and bend both active the deck's true rate is tempo × m, but `BarPhaseMath.effectiveBeatIntervalFrames` divides by tempo alone and the seek conversion divides by tempo alone — correct only at unity bend. Unit A ignores bend there (error = accumulated shift); Unit B threads m into every conversion (a new parameter on the single-lane math object). Both are AD-silent.

**What closes it.** Tighten AD-25: pin the chain position (recommend: immediately after the read/stretch stage and before EQ — all rate stages adjacent, mirroring AD-2's node order); pin a **bounded accumulated-shift cap** per deck (e.g. never more than one beat of net shift before forced return to unity), which by construction keeps the producer's tempo-only pacing contract intact and makes ring starvation impossible rather than merely unlikely; and state that beat-grid/seek conversions stay tempo-only because the bend is a bounded transient, never a rate commitment.

---

## MEDIUM-5 — Module home of "one DSP algorithm": AD-25 says sharedCore and cites a precedent that lives in platformAudio; AD-18's charter says sharedCore is the decision core

**Attack.** AD-25: "One DSP algorithm in sharedCore (desktop) ported to the Oboe callback (AD-18 EQ/gain precedent)" (`:353-354`). The cited precedent does the opposite: the EQ and gain DSP live twice in platformAudio — `DesktopAudioEngine.kt` (`applyEqBand`, `:851-868`) and `OboeEngine.cpp` (`applyBiquad`, the gain loops) — and sharedCore's charter is "pure Kotlin zero-platform brain (picker/state/audio-orchestration/analysis/metadata/persist)" (`:258-263`); a fractional resampler is render DSP, not orchestration. Two obedient units:

- **Unit A** takes AD-25 literally: Kotlin resampler in sharedCore/commonMain. sharedCore now hosts render-graph DSP; the next DSP node lands there by precedent, eroding AD-18's split in the direction the module rules exist to prevent.
- **Unit B** takes AD-18 literally: resampler in `platformAudio/desktopMain` beside `DesktopAudioEngine`. "One algorithm" becomes a source-convention fiction, the Oboe callback gets a hand-ported C++ copy, and NFR-1 jog parity now rests on two independently written fractional interpolators — the exact divergence AD-16's single-library rule exists to prevent.

The parity test surface differs too (sharedCore unit tests vs desktop-only tests), and Windows is declared the primary test surface (AD-19).

**What closes it.** One sentence, either direction: widen AD-18 ("sharedCore may host pure-math DSP kernels consumed by the platformAudio render graph; native ports must match their behavior") — or reword AD-25 so the *magnitude math* (beat → shift-frames) lives in sharedCore beside `BarPhaseMath`, and the resampler itself lives in platformAudio with a required conformance test binding the C++ port to the Kotlin/desktop behavior.

---

## MEDIUM-6 — Underrun classification for resampler short-reads: AD-25 cites AD-13; the codebase's own precedent says processing latency is not an underrun

**Attack.** The engine deliberately *excludes* processing latency from underrun accounting: a short drain is starvation "ONLY when the producer observed a dry decode-ahead"; a still-priming FIFO "is AD-16 latency … and must NOT count" (`routeThroughStretcher`, `DesktopAudioEngine.kt:917-925`, `:695-703`; mirrored in `OboeEngine.cpp:665-675`). AD-25's parenthetical — "a short read emits silence while the clock advances (AD-13)" — pulls the other way for the resampler. A fractional interpolator legitimately comes up short within a chunk (interpolation lookahead needs the tail sample; m > 1 consumes more than a block supplies), so:

- **Unit A** counts every jog-time shortfall as an AD-13 underrun: the counter spikes on every tap, the Story 2.1 20-minute zero-underrun soak becomes unachievable whenever the jog is used, and `awaitAudibleBoundary`'s stall budget (`MixerController.kt:2543-2564`) can trip mid-jog and complete a transition early.
- **Unit B** classifies resampler shortfall as AD-16-style latency, never counted — which then also masks genuine decode starvation *during* a sustained bend, the exact failure HIGH-4 predicts.

Both cite an AD; the spine resolves neither, and the two builds' underrun counters (a verification surface, `AudioEnginePort.underrunCount`) are not comparable.

**What closes it.** One sentence in AD-25: resampler-lookahead shortfalls are processing latency (never counted, like AD-16 FIFO priming); only ring-empty reads are underruns; and the stall/freeze detectors treat a deck with an active jog segment as advancing even when a chunk's counter delta is zero.

---

## LOW-7 — Two clocks for one gesture: the bend's lifetime is frame-indexed, AD-4's suspension window is wall-clock

AD-4's jog suspension is a 3 s wall-clock timer (`MixerController.kt:1671-1676`); AD-25's integration is frame-indexed. A shift that completes in ~43 ms of audio leaves ~2.96 s where state says "phase automation suspended" while audio is already at unity; conversely a paused deck (audible frozen) expires the wall-clock timer and re-engages automation against a half-realized bend. Fold into CRITICAL-2's pause rule, or add one clause: the resume timer for a deck with an active jog segment is suspended while the deck is paused / the segment is the unit that gates re-engagement, not the wall-clock timer alone.

---

## Closure summary

| # | Tier | Seam | ADs to tighten / add |
| --- | --- | --- | --- |
| 1 | CRITICAL | Bare bend multiplier: no magnitude owner, no endpoint, no revocation; "1/8 beat" conversion unowned | Tighten AD-25 — bounded jog segment {targetShiftFrames, taperFrames}; magnitude computed in sharedCore (only grid holder); render integrates + revokes at end |
| 2 | CRITICAL | Audible-frame coordinate fracture: envelope indexing (AD-21), schedule closure, BarPhaseMath, seek conversion all assume unbent mapping | Tighten AD-20/AD-25 — declare counter convention + accumulated-bend term; pin pause/bend freeze rule for stall detectors |
| 3 | HIGH | Two owners of phase (state fraction vs render integral, different units/wrap); AD-4 phase-resume ramp has no mechanism, command, or writeback | New/tightened AD — record/render same-derivation pattern (envelope precedent); committed ramp segment + completion signal; restore discards-or-derives, stated |
| 4 | HIGH | Stretch + bend both active: producer paced wall-clock × tempo, consumer drains at tempo × m; sustained bends starve the post-stretch ring; chain position + effective-rate semantics unpinned | Tighten AD-25 — chain position; bounded accumulated-shift cap (tempo-only pacing preserved by construction); conversions stay tempo-only |
| 5 | MED | Module home of the algorithm: AD-25 says sharedCore, cites EQ/gain precedent that lives in platformAudio, AD-18 charter says decision core | One sentence widening AD-18 or rewording AD-25 (+ conformance test binding the C++ port) |
| 6 | MED | Underrun classification of resampler short-reads: AD-13 vs the code's AD-16-latency precedent | One sentence in AD-25 — lookahead shortfall = latency, ring-empty = underrun; stall detectors bend-aware |
| 7 | LOW | Frame-indexed bend lifetime vs wall-clock 3 s suspension window; paused deck re-engages against half-realized shift | Fold into #2's pause rule or one AD-25 clause |

**Gate recommendation:** HOLD for CRITICAL-1 and CRITICAL-2 (both are story-blocking shape decisions — every jog implementation story forks on them); the HIGHs can be closed in the same amendment pass. AD-25 as written is a good decision memo (memlog entry 65) that has not yet been hardened into spine-grade contract language.
