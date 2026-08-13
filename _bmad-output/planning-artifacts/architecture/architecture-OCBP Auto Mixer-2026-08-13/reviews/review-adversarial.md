# Adversarial Review — OCBP Auto Mixer Architecture Spine

- **Gate:** Architecture Reviewer Gate
- **Method:** two-unit divergence attack — construct two builds one level down that each obey AD-1..AD-19 to the letter yet assemble into incompatible products
- **Reviewed:** `ARCHITECTURE-SPINE.md` (2026-08-13) against `prd.md` + `addendum.md`
- **Reviewer role:** adversary
- **Date:** 2026-08-13

## Verdict

The spine's single-owner story (AD-3) and lock-free claim (AD-14) read as closed, but four seams are genuinely open: who advances the mix timeline against the audio clock (AD-2 vs AD-14 vs AD-6), which node carries the transition volume envelope (AD-2's graph has no per-deck gain stage), what "that control" means for AD-4's user-wins/3s-resume rule (jog vs BPM-lock vs EQ ramps), and how analysis data crosses the lock-free boundary (AD-8/9/11 vs AD-14). Each is a corner where two faithful implementers build differently and the divergence costs real money to reconcile. Two of them are release-blocking.

---

## CRITICAL-1 — Nobody owns the clock: the "clock-less" core vs the bar-aligned timeline

**Attack.** AD-2 says the control thread is a "pure, deterministic, **clock-less**" state machine that "computes the mix at time t," and the render callback "only reads that state, **never decides**." AD-14 says the audio thread "reads the latest snapshot" the state machine publishes; the state machine never learns audio position (no provision for audio → core time feedback in the ring-buffer/atomic contract). But the product is defined around **future-dated, bar-aligned events**: transitions start "at the start of a bar, at a phrase start" (UJ-4), the mix window is 8 bars and fade-length buttons edit **upcoming** transitions (FR-3.5, FR-3.4), and AD-6/AD-5 commit a *mix timeline* forward in time. Something must advance that timeline at sample accuracy. The spine never says who, because both candidates are forbidden by the letter of the ADs:

- **Unit A** (render-side evaluation): the render callback is handed `t`, reads the committed MixPlan, and *evaluates* the scheduled envelope/transition for `t` — sample-accurate, zero cross-thread latency. Obey's AD-14's "only reads the latest snapshot." But it is *computing the mix at t*, which AD-2's sentence "the control thread computes … the render callback only reads that state, never decides" reserves to the control thread.
- **Unit B** (control-side publishing): the state machine runs a wall-clock timer and publishes instantaneous gain/EQ/BPM targets every tick. Obey's AD-2 ("control thread computes"). But it is **not clock-less** (it needs a clock to know when bar N starts), its publication is quantized to a timer tick, so deck alignment drifts on the sample clock — and the addendum's own answer for drift is the *jog button*, i.e. the spine ships a design where sample-level beat-match is unachievable in steady state.

These are not reconcilable by refactor; they are two different **architectures**. The divergence surfaces the moment Unit A and Unit B try to share the audio-port contract: A's port carries a *plan + time axis*, B's carries *instantaneous values*. Integration cost: full render/graph rework.

**What closes it.** New AD: a single monotonic **frame counter** owned by the render thread, fed back to the control side through the ring buffer (the buffer carries both directions). Pin that the state machine publishes *scheduled plans + committed decisions*, and that the render callback is permitted to *evaluate* a pure, committed function `stateAt(frameIndex)` — evaluation without mutation is not "deciding." Re-word AD-2's "never decides" to "never mutates, never chooses" so the letter matches the needed mechanism. Also state explicitly that the persisted timeline (AD-5) is stored in *samples*, not in beat/bar count, or restore will re-seat the transition at the wrong sample.

---

## CRITICAL-2 — The transition volume envelope has no node: AD-2's graph vs FR-3.4

**Attack.** AD-2 pins the render graph: `decoder → time-stretch/pitch → 3-band EQ → mixer/crossfader → master → sink`. There is **no per-deck channel-gain stage**. FR-3.4 mandates a volume envelope (incoming low → near parity → outgoing fade) on every transition. The only level node left for automation to drive is the **crossfader**. Two implementations diverge:

- **Unit A** drives the crossfader value with the envelope. The render graph is exactly as AD-2 draws it — "obedient" to the letter.
- **Unit B** inserts a per-deck gain/trim node between EQ and crossfader and keeps the crossfader user-owned.

Divergence is not cosmetic: (a) the **audio-port contract** differs (A publishes a crossfader scalar, B publishes per-deck gains); (b) on the unfolded view the crossfader — which FR-2.4 treats as a *user surface* — visibly slides on every automated mix in A, while in B it stays put; (c) on the folded view FR-2.4 hides the crossfader, so A's envelope becomes mechanically invisible and the "control surface shows true state" promise (AD-3) has nothing to show; (d) AD-4's user-wins/3s-resume applies to "the crossfader" in A, which means a user touch during an automated transition fights the *transition envelope* itself — user and automation both "own the ramp," exactly the corner the spine claims AD-4 closes.

**What closes it.** Tighten AD-2: pin a **per-deck gain stage** in the graph as the automation-owned envelope carrier, and pin the crossfader as a **user-owned control** (or, explicitly the opposite — automation *does* drive crossfader — and then reconcile with FR-2.4's hide/reveal + AD-3's true-state surface). Either choice is defensible; the absence of a choice is the hole.

---

## HIGH-3 — AD-4's "for that control" is undefined, and its resume rule is self-contradictory for target-style automation

**Attack.** AD-4: "a user adjustment aborts automation **for that control**; after 3 s … automation resumes from the current setting and continues the plan." Three unowned questions:

1. **The control tree.** Tempo slider, speed-bump buttons, and BPM auto-lock all write tempo (FR-2.5, addendum); the jog writes *phase only*. The PRD's own intent is that jogging is "the safety net when automatic mixing drifts" — i.e. jogging must **not** kill BPM lock. But "that control" granularity is unpinned. Unit A (coarse) treats any tempo-family touch including jog as aborting all deck tempo automation (lock + alignment). Unit B (fine) treats jog as a distinct control that aborts only phase-correction. Product difference: on A, one jog press silently disengages beat-matching and the deck drifts — a trainwreck path the spine claims AD-7 prevents.
2. **Target-style vs trajectory-style automation.** For an EQ *ramp*, "resume from the current setting and continue the plan" is well-defined. For **BPM lock**, the plan's target *is* the anchor deck's BPM — i.e. the pre-user value. Re-asserting the lock after 3 s **is** a snap-back to the pre-user value, which the same AD explicitly forbids. The AD contradicts itself for anchored targets. Unit A resolves it by treating any user tempo touch as *permanently* disengaging lock; Unit B re-engages the lock after 3 s (snap-back). Both cite AD-4 as authority.
3. **Mid-ramp resume semantics.** When a user interrupts a transition envelope and automation resumes, does it (A) re-anchor the ramp to the current *value* stretched onto the original musical schedule (arrives at target late, overruns the 8-bar window), or (B) re-target at the current *plan progress* (instant value jump = jarring edit, violating the no-jarring success criterion)? Unpinned; both readings are faithful.

**What closes it.** New AD: enumerate the per-deck **control tree** — `tempo {slider + speed-bump + lock}` as one control, `phase {jog}` as a distinct control — and state that jog aborts **phase-correction only**, never tempo/lock automation. Second new AD: distinguish **anchored-target** automation (BPM lock: a user touch disables lock; "resume" means the lock stays off until the user or a new mix-cycle re-engages it — resume must never re-assert an anchored target) from **trajectory** automation (ramps/envelopes: resume = re-anchor the value onto the original musical schedule; target *time* is invariant, value adjusts). This also resolves the "who owns the ramp" corner from CRITICAL-2.

---

## HIGH-4 — Analysis data crosses the lock-free boundary with no owner: AD-14 vs AD-8/9/11

**Attack.** AD-14: one audio thread, "never blocks, never allocates, never calls platform APIs"; it "reads the latest MixerState snapshot." The DSP needs each track's BPM, beat grid, bar-phase to run time-stretch and align (AD-2, AD-10, AD-16). AD-8/AD-9/AD-11 place that data in an MP3 tag + a **versioned sidecar** in SQLDelight, written by a **background analysis worker** — and AD-8 explicitly runs analysis *mid-session* on "first mix encounter of an untagged/under-analyzed track," i.e. on a track that may be **currently playing**. Two questions nobody owns:

1. **How does the audio thread get the beat grid?** Unit A has the render node read the analysis store (sidecar/SQL) directly — a concurrent write from the analysis worker is a data race on a real-time thread, and the "never blocks/allocates" rule cannot hold. Unit B has the state machine publish analysis-derived values *inside* the MixerState snapshot — lock-free-safe, but then the snapshot contract includes heavy per-track arrays, and AD-3's "all mutations via the reducer" is broken by an un-owned path: is the analysis worker *allowed* to mutate state directly (bypassing the pipeline), or does it emit a command? AD-9/AD-8 never say. Two implementations of the publish path that both claim AD-14 + AD-3, one of which tears on the audio thread.
2. **Mid-stream re-analysis of the playing track.** The beat grid and BPM of the *currently stretched* deck change when analysis completes. Who rebinds the SoundTouch node and hands the render graph a new grid mid-callback? Not addressed anywhere; A stalls (allocation on the audio thread), B ignores the update until next load (silent wrong-BPM stretch for the whole mix).

**What closes it.** New AD: analysis results enter MixerState **only via a command through the reducer** (worker → command → reducer → publish); the render graph reads analysis **only from the published snapshot**; the sidecar/SQL/tag are *persistence-only* and never touched by the audio callback; snapshot publication of analysis payloads uses a stable/persistent structure so the audio read never copies and never blocks. Explicitly: "the audio thread never opens SQLite, never reads the sidecar, never touches the MP3 tag."

---

## HIGH-5 — Mid-flight MixPlan serialization is under-specified: AD-5/AD-6/AD-12 don't agree on what "persisted with the session" captures

**Attack.** AD-6: the MixPlan is "inspectable, serializable, **replayable**, and persisted with the session." AD-5: the persistence unit is "MixerState (including the active mix timeline)." AD-12: kotlinx.serialization. A plan is only *replayable* if its full decision-input set is captured: candidate pool at pick time, the filter snapshot, the no-repeat/played set at that moment, the AD-7 softener-ladder position, scoring parameters, and any RNG seed. None of that is in AD-5's unit — "MixerState + timeline" reads as the *committed outcome*, not the *decision inputs*. Meanwhile the timeline is **future-dated** (scheduled transitions, sample-accurate per CRITICAL-1), and mid-flight there is additional partial state: envelope progress, phase/jog offset, in-progress user-touch flags and the AD-4 3-second timers. Two implementations:

- **Unit A** serializes a projection DTO of MixerState (values, transient fields excluded) plus the committed timeline; on restore the picker re-derives everything from SQL + current filters — i.e. AD-6's "replayable" is satisfied by *re-running the deterministic picker*.
- **Unit B** serializes the full plan object including pool snapshot, seed, soften ladder, and in-flight control-ownership flags.

They restore differently: A re-softens on a re-pick, can pick a different next track than the one the crashed session was committed to, can double-count a no-repeat (track played then crash before commit), and resumes a transition at the wrong envelope point (audible jump on restart — the exact "jarring edit" the success criteria forbid). Both obey AD-5/AD-6/AD-12 to the letter.

**What closes it.** Tighten AD-5: the persisted session unit = (a) committed timeline with **sample-accurate** progress, (b) the plan's decision inputs (pool snapshot, filter snapshot, soften-ladder state, seed), (c) in-flight AD-4 ownership flags + resume timers. Or explicitly relax AD-6's "replayable" to "recoverable" and pin *that* as the contract — but say which one, because the schema cost differs by an order of magnitude.

---

## MEDIUM-6 — Android Auto "skip" has no command semantics: AD-17 vs FR-3.6

**Attack.** AD-17 gives AA a media-session adapter with play/pause/skip emitting "the same commands through the same pipeline." FR-3.6 distinguishes *skip-the-pick* (engine picks next-best) from *force-a-specific-track-now*; AA has no track list, so its skip button must map to something, and AD-17 never says what. Unit A maps skip → skip-the-pick (next-best for the upcoming mix). Unit B maps skip → advance-deck-now (end the current track immediately, as a car next-track button implies). Product difference: B aborts a mid-transition (jarring, violates the success criterion), mutates the timeline mid-flight (interacts with the HIGH-5 serialization corner), and no AA command is defined to respect AD-4's ownership window. Both obey AD-17.

**What closes it.** New AD: the AA command vocabulary as an explicit mapping table to pipeline actions, plus a rule for what "skip" does while a transition is in flight (defer vs abort — recommend defer).

---

## MEDIUM-7 — No-repeat pool scope is a picker/metadata seam: AD-6 vs AD-11 vs FR-1.2

**Attack.** AD-11 puts "pool/no-repeat state" in SQL; AD-6's picker computes pool = candidates minus no-repeat. FR-1.2 filtering is *dynamic mid-session*, and the pool is defined (UJ-5) as "the filtered library." Is the played-set **filter-scoped or global**? If global, switching filters immediately starves the pool (everything played); if filter-scoped, the same track can repeat across filter changes, which UJ-5's "no track repeats until the pool is exhausted" arguably forbids. Unit A keys played-set globally; Unit B keys by filter. Divergence appears after any mid-session filter change. Also unowned: who performs the "pool exhausted → reset and cycle" — the picker at plan-build (AD-6 side) or the metadata query (AD-11 side)? Both placements are AD-obedient; the boundary behavior (repeat allowed vs picker re-query loops) differs.

**What closes it.** New AD: played-set is **global** (per library, persisted in SQL per AD-11); pool = current-filter minus global played-set; cycle-reset owner = the picker, recorded in the MixPlan (ties to HIGH-5).

---

## LOW — Master volume ownership (FR-2.3/AD-3/AD-4)

AD-3/AD-4 apply to "controls," and FR-2.3 says *both* user and automation can move **EQ** — but says nothing about automation's rights over **master volume**. If one unit adds a ducking/automation path on master and another does not, the audio-port contract differs. Cheap to close: pin that automation never writes master volume in MVP (user-only), or explicitly grant it.

---

## Note — the type-shape question (MixerState / MixPlan / analysis-sidecar shape)

The prompt asks whether the spine's habit of naming types without pinning shape is a hole. Verdict: **mostly safely deferred.** Pinning full field-level shapes at spine altitude would over-constrain the solution design and is not where divergence costs money. The shape *does* leak into AD semantics at exactly four points, and those are the findings above: AD-4's "that control" needs the control tree (HIGH-3); AD-14's "snapshot" needs to know whether analysis payloads ride it (HIGH-4); AD-5/AD-6's "timeline" needs the schedule model + decision inputs (CRITICAL-1, HIGH-5); AD-2's graph needs the gain stage (CRITICAL-2). Pin those seams; leave the rest of the shape to the next altitude.

---

## Closure summary

| # | Tier | Seam | ADs to tighten / add |
| --- | --- | --- | --- |
| 1 | CRITICAL | Clock ownership + sample-accurate timeline advance | New AD (frame counter, two-way ring buffer, `stateAt(frame)` evaluation, re-word "never decides"); AD-2, AD-14, AD-5 |
| 2 | CRITICAL | Volume envelope has no graph node; crossfader two-owner corner | Tighten AD-2 (per-deck gain stage); reconcile AD-3/AD-4 with FR-2.4 |
| 3 | HIGH | AD-4 "that control" granularity; target-vs-trajectory resume contradiction | New ADs (control tree: tempo vs phase; anchored-target vs trajectory profiles) |
| 4 | HIGH | Analysis data across the lock-free boundary | New AD (analysis via reducer only; audio reads snapshot only; sidecar is persistence-only) |
| 5 | HIGH | Mid-flight MixPlan persistence ≠ replayability | Tighten AD-5 (decision inputs + sample progress + AD-4 flags) or relax AD-6 |
| 6 | MEDIUM | AA skip command semantics | New AD (AA→pipeline command map; in-transition skip rule) |
| 7 | MEDIUM | No-repeat pool scope vs dynamic filtering | New AD (global played-set; reset owner) |
| 8 | LOW | Master volume ownership | Tighten FR-2.3 mapping |
