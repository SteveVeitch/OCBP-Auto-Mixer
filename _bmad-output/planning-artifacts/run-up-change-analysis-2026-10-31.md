# Audible run-up — change analysis and incremental edits

Date: 2026-10-31. Baseline: `93f2410ba18f5bfbf4258b8e75986bd0b5f6a0d7`.
Mode: **Incremental**, selected by Steve. Scope: **live-mix correction only**; full production restart restoration is excluded. The individual proposal snapshots below are historical; Steve subsequently approved the complete proposal and the agreed canonical planning updates/backlog entries were applied through `bmad-correct-course`. Engine timing is not implemented yet.

## 1. Trigger and context

- [x] **1.1** Related shipped stories: 3.10 introduced silent phase-roll; 7.1 selected latest viable phrase windows; 7.3/6.5 supplied/promoted measured grids with potentially long first-steady-beat anchors. The reported issue was observed during real playback after the UI work; no engine change was made by the UI task.
- [x] **1.2** Issue type: changed stakeholder requirement plus exposed semantic/technical limitations. Desired audible intro blending conflicts with treating all first-grid lead-in as silent pre-roll; full intended windows are not preferred before later four-bar fits.
- [x] **1.3** Evidence: owner reports both targets; read-only Windows MixPlans contain 5.363s/6.370s phrase fades and a 37.962s run-up with a 26.715s envelope. Records show schedules, not proof every plan completed audibly. Source paths and limits are in `../test-artifacts/mix-run-up-investigation-2026-10-31.md`.

## 2. Epic impact

- [x] **2.1** Epic 7's existing 7.1–7.3 stories remain historical `done`; Epic 7 is currently `in-progress`. Add explicit follow-ups rather than rewrite their completed dev specifications.
- [x] **2.2** Proposed follow-up units: 7.4, bounded frame-committed blend delivery/origin contract; 7.5, audible run-up/full-window scheduling with truthful display projection and integration. Final naming/ACs require incremental approval and canonical story creation.
- [x] **2.3** Epic 3 scheduling/pattern behavior and Epic 5 waveform markers are impacted as dependencies, not reopened wholesale. Epic 6 detectors/promotion, Epic 1 library and Epic 4 restore implementation are not changed by this live-only proposal.
- [N/A] **2.4** No new epic, removed epic, stack replacement or abandoned capability is required.
- [x] **2.5** Sequence: approve intent/precedence → reconcile PRD/AD-28/UX/epics through BMad → delivery/origin contract → audible planner/controller/marker integration → targeted parity evidence.

## 3. Artifact and technical impacts

- [!] **3.1 PRD edits**: MVP UJ-4/FR-3.4/FR-3.5 and addendum mix mechanics; enhancement glossary/FR-5 and corresponding success-metric meaning. Separate audible start S from aligned steady-beat point A, include intro in the window, extend when needed, and retain safe exit E.
- [!] **3.2 Architecture edits**: AD-28 timing definitions and precedence; preserve AD-2/3/4/14/20/25. Formalize precommitted release/phase delivery, paired audible origins and additive timing provenance. Do not relax render-thread discipline or change tag/analysis versions.
- [!] **3.3 UX edits**: existing waveform/progress display distinguishes actual audible start, alignment and completion. Progress-line end remains track end; blend-end marker is not automatically EOF. Keep the approved layout, T, control sizing and mode gating unchanged.
- [x] **3.4 Other impacts**: extend planner/pattern/controller/render/serialization/marker tests and actual PCM/listening evidence. No CI, installer, signing, network or dependency upgrade. Existing restart and nominal-BPM/grid-lock shortcomings remain documented, not silently claimed repaired.

`[!]` items are identified edits awaiting the incremental review, not missing evidence preventing impact analysis.

## 4. Path evaluation

- [x] **4.1 Direct adjustment — viable, recommended.** Add focused Epic 7 follow-ups within the existing layered architecture. Effort: **high**; runtime/delivery risk: **high**, reduced by contract-first work and both-target fixtures. No calendar ETA is promised before the architecture contract is finalized.
- [N/A] **4.2 Rollback — not recommended.** Reverting measured grids, phrase/outro analysis or the completed UI would lose valid features and would not supply the desired audible intro semantics.
- [N/A] **4.3 MVP reduction — not recommended.** Silent intros, shrinking the pool, or accepting routine short handoffs would contradict the owner's desired behavior and no-jarring-edit goal.
- [x] **4.4 Chosen path**: direct adjustment, live-only scope, explicit alignment/window meanings, full/extended fits before compression, safe ceiling and bounded render delivery. Preserve momentum without retroactively changing completed history.

## 5. Proposal components and handoff plan

- [x] **5.1** Issue summary/evidence documented above.
- [x] **5.2** Epic/PRD/architecture/UX adjustments identified, with no unrelated cleanup or restore expansion.
- [x] **5.3** Direct adjustment rationale and rejected alternatives documented.
- [x] **5.4** MVP capabilities retained; timing semantics refined. Work requires paired release/origin delivery rather than moving only a graphical line or one gain shift.
- [x] **5.5** Proposed handoff: PM owns PRD/goal wording; Architect owns AD-28 and bounded delivery/coordinate review; PO/Dev registers and implements ordered follow-ups; Test Architect owns frame/PCM/parity evidence. These are proposed responsibilities, not completed agent handoffs.

## 6. Final review checkpoints

- [x] **6.1** Applicable analysis sections addressed; edit-needed items are explicit.
- [x] **6.2** All four edits and the complete proposal were reviewed; Steve selected Continue.
- [x] **6.3** Steve explicitly selected Yes, approve for complete-proposal implementation; live-only conditions retained.
- [x] **6.4** Approved epic planning changes and two backlog keys were applied through BMad, preserving all existing statuses/comments.
- [x] **6.5** Ordered handoff and success gates are provided in `../implementation-artifacts/run-up-implementation-handoff-2026-10-31.md`; detailed architecture review precedes7.4 development.

Planning validation confirms 90 prior development-status entries unchanged, only two new backlog
keys, a passing whitespace check and no application/engine source changes. The existing UI spec
and APK remain unchanged. Canonical requirements are reconciled; concrete architecture review
and runtime implementation are still pending.

## Edit 1 — PRD timing contract (approved for proposal)

Targets:
- `prds/prd-OCBP Auto Mixer-2026-08-13/prd.md`: UJ-4, FR-3.4 and FR-3.5; matching addendum mix mechanics.
- `prds/prd-OCBP Auto Mixer-2026-10-18/prd.md`: Mix Window/Phrase-Aligned Transition glossary, FR-5 consequences and SM-2 interpretation.

### OLD

> Transitions start on a bar at a phrase start aligned to the playing pattern, with the volume envelope: incoming low → near parity → outgoing fade.

> Mix window: 16 bars by default; live-adjustable fade-length buttons (16/32/64 bars) change the pattern for upcoming transitions.

> A committed transition's start frame corresponds to a Phrase Boundary of the outgoing track; the Mix Window governs the envelope duration over that start.

### NEW — proposed wording

> AUTO MIX distinguishes the **Audible Blend Start**, **Alignment Point**, and **Blend End**. The incoming intro/run-up becomes audible gradually from the Audible Blend Start; it is not held entirely silent until its first steady beat. That steady downbeat reaches the Alignment Point on an outgoing Phrase Boundary, or the existing bar-phase fallback when no usable Phrase map exists. The incoming and outgoing gain/EQ curves cover the audible blend, following incoming low → near parity → outgoing fade.

> The selected 16/32/64-bar Mix Window (default16) is the intended **total audible envelope duration**, including run-up. When run-up exceeds it, extend the blend enough that outgoing handoff is not before the incoming steady beat. Seek an earlier safe full/extended window before considering compression. The outgoing trusted Mix-Out Point/decoded end remains the hard feasible ceiling; no looping or intro trimming is introduced. If no such safe window exists, record the genuine shortened/alignment-missed survival outcome rather than implying the selected window or intro guarantee was fulfilled.

> Phrase-alignment metrics measure the **Alignment Point**, not the earlier Audible Blend Start. Both points and Blend End are recorded/displayed distinctly, with no new user control or change to picker/analysis behavior.

### Exact examples and interpretation

At120BPM,16bars is32seconds:

- 8second run-up: **32second total blend**, with steady beat8seconds after audible start. For alignment120s, audible start112s and end144s.
- 40second run-up: **40second total blend**, ending at the aligned first steady beat. For alignment160s, audible start120s and end160s.

This proposal does **not** add another full selected window after the run-up or an unrequested post-beat minimum. The exact long-intro behavior is presented for owner review rather than inferred as already approved.

Rationale: makes the desired audible intro and duration behavior explicit, reconciles the old phrase-start wording, and prevents a later tiny fit from silently replacing an available full window. Full cross-target delivery and safe-ceiling rules are separate architecture/story edit proposals to review next.

Decision: **Approved by Steve for the proposal**, 2026-10-31. Total-duration examples are accepted, including a long-run-up handoff at the first steady beat with no extra full window afterward. No canonical PRD text has been edited; this is not full implementation approval.

## Edit 2 — Architecture timing and delivery contract (approved for proposal)

Target: `architecture/architecture-OCBP Auto Mixer-2026-08-13/ARCHITECTURE-SPINE.md`, AD-28 and its AD-2/4/20/25 delivery/coordinate references.

### OLD

> The scheduler starts a transition on a Phrase Boundary and completes the outgoing deck's envelope at/before its Mix-Out Point.

> The Mix Window is the default envelope duration, not a floor; the start snaps to the latest Phrase Boundary that still allows a viable envelope, then degrades to bar-phase or a shortened exit.

> AD-20 already requires committed frame targets and event-driven publication. Current implementation nevertheless delivers release, later phases and EQ writes through a default250ms controller cadence; this gap is source evidence, not the intended architectural rule.

### NEW — proposed architecture amendment

1. **One owned decision, three distinct times:** S=Audible Blend Start, A=Alignment Point, E=Blend End. A aligns the incoming first steady downbeat with an outgoing Phrase Boundary/bar; S may precede A so the intro is audible. At a fresh file-head origin, R is incoming run-up in audible frames, W is selected bars, S=A−R, D=max(W,R), E=S+D.
2. **Ceiling and precedence:** use the minimum of trusted Mix-Out and truthful decoded end as C. Search all feasible full/extended phrase fits, latest-first within that class; then full/extended bar fits. Only afterward choose a genuinely necessary shortened fit, maximizing usable duration before alignment tie-breaks. Require reachable S, E≤C, and E≥A for complete-intro handoff whenever jointly feasible.
3. **Honest emergency outcome:** when those constraints cannot coexist, record shortening/missed alignment/ceiling miss explicitly. A passed deadline is not made valid by adding a new minimum fade beyond it. Do not loop the outgoing track, trim the intro, shrink the pool, or falsely label the chosen window fulfilled.
4. **Frame delivery, not cadence:** the control thread precommits bounded incoming-release and complete gain/EQ phase targets, including the existing stretch-priming allowance. Both render engines evaluate those targets with fixed storage; observer/cleanup timing does not execute musical deadlines. No callback decision, allocation, blocking, store or platform-API call.
5. **Origins and ownership:** use genuine paired per-deck audible origins and elapsed blend progress. Advanced/late/re-armed incoming tracks are not priced from frame0; consumed tempo/jog history is not reinterpreted. User control overrides and three-second hand-back remain per-control, from current values toward the unchanged musical endpoints. Reached/late/stalled/EOS are distinct outcomes.
6. **Recorded/projected:** retain existing serialized field meanings and add separately named nullable timing/provenance data. Record S/A/E, requested/actual duration, run-up and fallback reason. UI reads a controller-owned transient source-frame projection; raw structure remains control-thread-only, never audio-facing state.

All existing module directions, 48kHz anchor, picker/no-repeat, tag/analysis/version rules and the approved UI are retained. Full production restart-restoration repair stays outside this live correction; no new restoration success claim or v1 field reinterpretation is introduced.

Diagram update: refine the existing core→render edge label to bounded release/gain/EQ targets and the core→UI projection label to committed S/A/E display data. No new subsystem, platform branch or stack replacement.

Rationale: prevents late control ticks, stale origins or a hidden short phrase from making the audible intro/envelope jump at the alignment line, while preserving the original lock-free/frame-owned design.

Decision: **Approved by Steve for the proposal**, 2026-10-31. Distinct timing points, full/extended-fit priority, bounded frame delivery, genuine origins, user ownership and compatibility boundaries are accepted. No canonical architecture text or engine code has been edited; full proposal approval is still required.

## Edit 3 — Epic/story scope and sequence (approved for proposal)

Targets: `epics.md` Epic 7 overview/requirements/coverage and new story entries; `../implementation-artifacts/sprint-status.yaml` after approval; new story files produced through `bmad-create-story`, not authored as ad hoc completed work.

### OLD

> Epic 7 starts transitions on phrase boundaries and completes at the outgoing Mix-Out Point. Stories7.1–7.3 are complete; no run-up-aware delivery/window follow-ups are registered.

### NEW — proposed scope

> Epic 7's live-blend follow-ups distinguish earlier Audible Blend Start S, phrase/bar Alignment Point A and safe Blend End E. They preserve the completed analysis/promotion and historical story records, while superseding the old silent-intro/latest-short-fit policy for new live blends.

### Story 7.4 — Frame-committed blend delivery and genuine origins

As a user, I want releases and complete gain/EQ phases to execute at their committed frames even when the controller is busy, so my mix does not jump at a late control tick.

Proposed acceptance:

- Given a bounded committed release/gain/EQ program, when the controller is deliberately delayed across release or phase boundaries, then both render engines execute the committed targets at their audio frames using fixed storage.
- Given different/advanced incoming and outgoing audible positions, when a program is committed or re-armed, then paired genuine origins and remaining distances are used; consumed history is not repriced or treated as frame0.
- Given late/stalled/EOS observations, when control cleanup runs, then the outcome is classified truthfully rather than treated as a reached frame or a new invented safe deadline.
- Given user gain/EQ/tempo input, when its control is overridden and handed back, then only that control yields/resumes from its current value toward the original endpoint; no phase snap or premature automatic handoff is introduced.
- Given legacy snapshots/records and manual playback, when the new optional delivery fields are absent, then current units/default paths remain valid. This story does not activate the new audible-intro selection policy yet or claim full restart repair.
- Given both target render tests and frame/PCM captures, when validation runs, then release/curve boundaries and callback discipline are verified; missing physical validation is not reported as performed.

### Story 7.5 — Audible run-up windows and truthful committed markers

As a user, I want to hear the incoming intro blend gradually across a safe full or extended window, so the handoff is musical and the displayed window matches it.

Prerequisite: approved canonical amendments and Story7.4 delivery/origin contract.

Proposed acceptance:

- Given usable run-up/selected duration and feasible runway, when scheduling, then S/A/E follow the approved total-duration rule; incoming gain/EQ are active during run-up and handoff is not before the aligned steady beat.
- Given an earlier full/extended phrase or bar fit and a later short fit, when choosing, then full/extended classes win before compression, preserving the outgoing ceiling.
- Given genuinely impossible runway or invalid/weak optional signals, when degrading, then survival/alignment/shortening reasons are recorded without looping, trimming, new analysis waits or pool shrinkage.
- Given the committed decision, when either UI view projects it, then actual source-frame blend start/alignment/end are shown through the existing display path, and stale generation/track markers are cleared.
- Given all current mix patterns and tempo/user re-arm cases, when audio executes, then complete gain/EQ curves remain continuous and use real incoming progress rather than a shifted zero-origin assumption.
- Given identical pools/analysis and both target validation, when compared, then picker/no-repeat/tag behavior is unchanged and planned/rendered/audible timing claims are supported by the appropriate evidence.

### Registration and preservation

After full approval, register both new stories as **backlog** under existing `epic-7: in-progress`; create their dedicated contexts/specs through BMad, then implement7.4 before7.5. Do not mark stories ready/done merely because this proposal exists. Retain7.1–7.3 and3.10 historical completion; add a superseding-policy note in current planning artifacts instead of rewriting their completed developer ACs.

Proposed scope classification: **Moderate backlog/contract adjustment, high technical risk**. PM/Architect reconcile the canonical definitions/delivery contract; PO/Dev manages the ordered story additions and implementation; Test Architect verifies frame/PCM and actual parity. No new epic, global stack change, UI rollback, detector change or restart expansion.

Decision: **Approved by Steve for the proposal**, 2026-10-31. Ordered7.4 delivery/origins and7.5 audible windows/markers are accepted, preserving completed history and excluding full restart repair. No epic/sprint/story registration has been changed; full proposal approval is still required.

## Edit 4 — Truthful markers within the existing UI (approved for proposal)

Targets: `ux-designs/ux-OCBP Auto Mixer-2026-08-13/DESIGN.md` progress/waveform composition rules and `EXPERIENCE.md` progress pattern/FlowD, with implementation through existing App→MixerScreen→DeckColumn display parameters.

### OLD

> Per-deck progress fills left→right, with line end at track end. Current mix-start marker uses a full-track MVP preview and current mix-end marker is EOF; no distinct interior alignment point or committed-transition display flow exists.

### NEW — proposed display rules

1. Keep the existing track-progress fill/time behavior and **line end=track end**. Do not move the header, shrink jog/controls, alter T/+above−, add controls/rows/panels, or change manual/AUTO mode gating.
2. When a committed blend exists for this deck/track/generation, show its **actual S→E audible window** in the existing waveform/progress area, with passive start/end markers and a visually distinguishable **Alignment Point A** marker inside or at its edge. Blend completion is not automatically EOF.
3. Use the controller's transient committed source-frame display projection, not a separate UI planner or raw sidecar reads. Clear stale markers on track changes, interruption, discarded plans or generation mismatch.
4. If an uncommitted preview is retained, explicitly distinguish it as an **estimate** visually and in semantics; do not present it as the committed run-up-aware window. A missing decision may simply omit authoritative blend markers.
5. Existing named theme tokens and passive marker accessibility descriptions convey blend start/alignment/end and estimated/committed state. Android Auto stays now-playing/progress/transport only; no DJ control or new car-screen clutter.
6. FlowD becomes: audible intro enters gradually at S → incoming steady beat aligns at A → gain/EQ blend finishes at safe E → next freed-deck cycle. Selected bars are the intended total audible duration, with approved long-run-up extension and truthful genuine-shortening outcomes.

Rationale: the visible line must no longer imply a full selected window when the engine has committed something different. This changes timing information only, preserving the approved instrument surface and its usable space.

Decision: **Approved by Steve for the proposal**, 2026-10-31. Actual committed S/A/E, clear estimates and stale-marker clearing within the existing strip are accepted; the completed control layout remains unchanged. No canonical UX or production UI marker code has been edited; full proposal approval is still required.
