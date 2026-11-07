# Sprint Change Proposal — Audible run-up-aware live mixing

Date: **2026-10-31**  
Project/owner: **OCBP Auto Mixer / Steve**  
Mode: **Incremental**  
Status: **Approved for implementation — canonical planning updates applied**  
Recommended scope: **Moderate contract/backlog adjustment; high technical risk**  
Baseline: `93f2410ba18f5bfbf4258b8e75986bd0b5f6a0d7`

All four edit groups were approved individually, followed by complete-proposal review and Steve's
explicit **Yes, approve** for implementation on 2026-10-31. The agreed PRD/architecture/epic/UX
planning updates and preserved backlog registration have now been applied through this
`bmad-correct-course` workflow. Detailed 7.4 delivery/origin review and engine implementation remain
pending; no timing fix is implied in the completed UI APK.

## 1. Issue Summary

Steve reported that the incoming track starts with the discovered phase, but the mix window does not seem to include its run-up; handoffs often become quick or abrupt at the displayed line. He confirmed this on **both Windows and Fold7** and selected:

1. **Fade during the run-up**: available intro content should be mixed audibly, not held at zero gain until the first steady beat.
2. **Extend when needed**: keep the full intro in the blend and avoid handoff before its first steady beat when a safe plan can do so; start earlier where possible and retain the outgoing safe Mix-Out Point.
3. **Live-mix-only scope**: no full production restart-restoration repair.
4. **Incremental review**: PRD timing, architecture/delivery, story scope and marker rules were reviewed separately and approved for the proposal.

### Evidence

The unchanged controller computes incoming first-bar pre-roll, chooses the outgoing window without that input, then shifts incoming gain/EQ ramps to keep the pre-roll silent. A subsequent guard can discard unavailable alignment rather than search earlier. The structure planner accepts a latest phrase with as few as four bars before seeking an earlier full window. The UI's MVP prediction/EOF markers are not the actual committed structure-aware window.

Read-only Windows MixPlan summaries:

| Row | Playing → incoming IDs | Mode | Scheduled fade | Run-up |
| --- | --- | --- | ---: | ---: |
| 564 | 33 → 102 | mvp | 42.688s | 21.452s |
| 563 | 26 → 33 | phrase | 5.363s | 0.020s |
| 562 | 233 → 26 | phrase | 6.370s | 2.395s |
| 553 | 166 → 82 | phrase | 26.715s | 37.962s |

These are **recorded schedules**, not proof every plan completed audibly. No selected bar count is inferred from their durations. The database was opened with `mode=ro` and `query_only`; no driver migration, tag, database or music-file changes occurred.

The approved UI update is complete at local commit `a7d3c4a` with closeout `93f2410`; its debug APK passed the scoped UI/build gate. **That APK does not implement this timing proposal.**

## 2. Impact Analysis

### Epic and story impact

- **Epic 7** remains `in-progress`; existing 7.1–7.3 stay historical `done`. Add two focused follow-ups, not a new epic.
- **3.10** silent phase-roll and **7.1** latest-viable compression are superseded by an explicit new live-blend policy, not retroactively rewritten as failed completed work.
- **Epic 3** frame/pattern/control handling and **Epic 5** timing markers are dependencies. Do not reopen either epic wholesale or rewrite completed developer ACs.
- **Epics 1/6** library, picker inputs, detectors and measured-grid promotion remain unchanged. **Epic 4** restart restoration is outside the approved live-only scope; its known implementation gap is not silently declared repaired.

### Artifact conflicts

- MVP PRD UJ-4/FR-3.2/FR-3.4 currently tie start to a phrase; FR-3.5 and the addendum must clarify that selected duration includes run-up.
- Enhancement PRD vision/UJ-3/glossary/FR-5/SM-2 currently treat transition start as the phrase-aligned point. They need explicit **Audible Blend Start**, **Alignment Point** and **Blend End** meanings, without changing FR-6's safe-exit intent or FR-8's unchanged picker.
- **AD-28** must change its start meaning and precedence. **AD-2/4/14/20/25** remain governing rules; implementation must meet their committed-frame, ownership and coordinate boundaries.
- UX progress/FlowD must show actual committed timing rather than imply that the old prediction and EOF define every envelope. The approved layout and control sizes remain intact.

### Technical impact

The change spans shared scheduling/pattern/controller logic, the release/gain/EQ render contract on both targets, additive timing provenance and a transient display projection. Current phase delivery and release depend on a default250ms control cadence; new timing must not be implemented as another control-time adjustment. Actual paired origins and late/stalled/EOS distinctions are required to avoid skipping or jumping curves.

No module direction, technology pin, decoder format, library grant, detector version, analysis sidecar schema, MP3 tag policy, no-repeat pool or scoring change is proposed. Old serialized field meanings/defaults remain valid; new data must be separately named and nullable/version-compatible.

## 3. Recommended Approach

**Direct adjustment** within the existing architecture, delivered in two ordered stories. Do not roll back the working UI, measured grids or structure analysis; do not reduce the requirement to silent intros, shorter routine handoffs, intro trimming or a smaller pool.

### Exact approved timing rule

For a fresh incoming file:

```text
R = incoming run-up in audible frames, converted once at committed tempo
W = selected 16/32/64 bars (default16), in outgoing audible frames
A = incoming first steady downbeat aligned to outgoing phrase/bar
S = A − R                         audible blend start
D = max(W, R)                     total audible duration
E = S + D ≤ C                     safe handoff
C = minimum of trusted Mix-Out Point and truthful decoded end
```

Require reachable S and E≥A when jointly feasible. Search all full/extended phrase fits latest-first, then full/extended bar fits. Only then consider genuine compression, preferring usable duration over a later tiny fit. Advanced/re-armed tracks use real remaining distances and paired origins, not the file-head shortcut.

At120BPM/16bars, W=32s: R8s/A120s gives an audible112–144s blend; R40s/A160s extends to120–160s. **The long blend can end at the first steady beat; no extra selected window or unrequested post-beat minimum is added.** Gain and pattern-dependent EQ span the audible window, without muting the whole intro or adding a tiny parity-jump prelude.

### Safety exception

If run-up, duration, alignment and remaining ceiling cannot coexist, record a genuine shortened/missed-alignment/survival outcome. A passed ceiling cannot be satisfied retroactively; adding a minimum fade past it does not create safe runway. Do not loop, trim, shrink the pool, stall the set or falsely label an impossible full-window guarantee as met.

### Effort, risk and timeline

- Effort: **high**, because coordinated origins, release and complete phase delivery must be corrected on both render targets.
- Risk: **high** at the lock-free boundary and control hand-back; reduced with contract-first work, strict frame/PCM tests and separate story reviews.
- Timeline impact: canonical reconciliation, two focused development/review units and targeted cross-target evidence are added. No calendar promise is made before the delivery contract is finalized.
- Scope classification: **Moderate backlog/contract adjustment**, not a stack/paradigm replacement or product replan. Architect review is still required before native delivery implementation.

## 4. Detailed Change Proposals

### 4.1 PRD timing contract — individually approved

Targets: MVP `prds/prd-OCBP Auto Mixer-2026-08-13/prd.md` UJ-4/FR-3.2/3.4/3.5 and matching addendum; enhancement `prds/prd-OCBP Auto Mixer-2026-10-18/prd.md` matching narrative, glossary, FR-5 and SM-2.

**OLD:**

> Transitions start on a bar at a phrase start aligned to the playing pattern, with incoming low → near parity → outgoing fade. The selected window governs the envelope over that phrase-aligned start.

**NEW:**

> AUTO MIX distinguishes Audible Blend Start S, Alignment Point A and Blend End E. Available incoming intro content becomes audible gradually from S; its first steady downbeat aligns at A on an outgoing Phrase Boundary or the existing bar fallback. Gain/EQ curves cover the total audible blend. Selected16/32/64 bars remain the intended duration including run-up, extending when run-up exceeds that duration. Earlier safe full/extended fits precede genuine shortening; the outgoing trusted safe exit remains the feasible ceiling. Phrase-alignment metrics measure A, not earlier S. Impossible outcomes are recorded honestly, with no looping, trimming, new analysis wait or picker/pool change.

Rationale: reconciles the user's audible intro with the old same-start terminology and stops routine latest-short-fit selection from masquerading as the intended window. Related narrative references must be aligned consistently, not leave a contradictory old glossary/metric.

### 4.2 Architecture/delivery amendment — individually approved

Target: `architecture/architecture-OCBP Auto Mixer-2026-08-13/ARCHITECTURE-SPINE.md`, AD-28 with AD-2/4/14/20/25 references.

**OLD:**

> Transition start is a Phrase Boundary; the default window may compress and the latest viable boundary wins. AD-20 already requires committed frame targets/event-driven publication, but current release/phase/EQ delivery still depends on controller cadence.

**NEW:**

> One scheduler owns S/A/E, run-up, duration, safe ceiling and explicit outcome. A—not earlier S—is phrase/bar aligned. Full/extended phrase fits precede full/extended bar fits and genuine shortened outcomes. The control thread precommits bounded release and complete gain/EQ phase targets with existing stretch-priming allowance; both render engines evaluate them with fixed storage. Observation/cleanup does not execute deadlines. Genuine paired per-deck origins, consumed-history preservation, distinct reached/late/stalled/EOS outcomes and per-control user hand-back prevent stale-coordinate jumps. Separately named nullable provenance/display data preserve existing field meanings; raw structure remains control-thread-only. No new module, stack or full restart-restoration scope is introduced.

Diagram changes refine the existing core→render edge to bounded release/gain/EQ targets and core→UI edge to transient committed S/A/E source-frame display data. No callback allocation, blocking, platform/store calls or target origination is allowed.

Rationale: fixes the observed timing mechanism without weakening frame ownership or disguising a control tick as a musical boundary.

### 4.3 Epic/story additions and sequence — individually approved

Targets: `epics.md` current requirements/coverage/Epic7 overview and new follow-ups; preserved `sprint-status.yaml` after approval; new dedicated stories through `bmad-create-story`.

**OLD:** Epic7 has7.1–7.3; no run-up-aware delivery/window follow-ups are registered.

**NEW:** Add the following as backlog under existing `epic-7: in-progress`, keeping all unrelated keys/comments/statuses:

```yaml
7-4-frame-committed-blend-delivery-and-origins: backlog
7-5-audible-run-up-windows-and-truthful-markers: backlog
```

#### Story 7.4 — Frame-committed blend delivery and genuine origins

As a user, I want releases and complete gain/EQ phases to execute at committed frames even when the controller is busy, so a late control tick cannot make my mix jump.

Proposed ACs:

- Given a bounded committed program, when the controller is delayed across release/phase boundaries, then both render engines execute targets at audio frames with fixed storage.
- Given advanced/different origins or re-arm, when scheduling, then genuine paired positions/remaining distances are used without frame0 reset or consumed-history repricing.
- Given reached/late/stalled/EOS observations, when cleanup runs, then outcomes are distinct and no invented deadline is presented as reached.
- Given per-control override/hand-back, when it resumes, then current values ramp to original endpoints without a phase snap or premature handoff.
- Given legacy/manual snapshots and absent new fields, when consumed, then units/default behavior remain compatible. The new audible intro policy is not activated until7.5; full restart repair is not claimed.
- Given render/frame/PCM evidence on both targets, when validated, then boundaries and callback discipline are verified; missing physical evidence remains explicit.

#### Story 7.5 — Audible run-up windows and truthful committed markers

As a user, I want the incoming intro to blend gradually across a safe full/extended window, so the audible handoff and displayed window agree.

Prerequisite: approved canonical amendments and7.4 delivery/origin contract.

Proposed ACs:

- Given usable run-up/window and feasible runway, when planning/executing, then approved S/A/E and D=max(W,R) apply; intro gain/EQ are active and handoff is not before the aligned steady beat.
- Given an earlier full/extended phrase/bar fit and later short fit, when choosing, then full/extended classes win before compression while retaining the safe ceiling.
- Given impossible runway or invalid/weak optional signals, when degrading, then survival reasons are explicit without looping/trimming/pool shrinkage/new analysis waits.
- Given committed deck/track/generation, when either UI view projects timing, then actual source-frame S/A/E are shown and stale markers clear.
- Given current patterns, tempo/re-arm and user controls, when rendering, then complete curves remain continuous and use actual incoming progress.
- Given the same pool/analysis and both-target evidence, when compared, then picker/no-repeat/tag behavior is unchanged and timing/parity claims match the evidence actually collected.

Rationale: isolates the delivery prerequisite before behavior integration. Preserve completed7.1–7.3/3.10 history; add superseding-policy notes/current requirements rather than rewrite their completed developer ACs. Do not regenerate the tracker in a way that loses ad-hoc existing stories.

### 4.4 Passive timing display in the approved UI — individually approved

Targets: UX `DESIGN.md` progress/waveform composition and `EXPERIENCE.md` progress/FlowD; implementation through existing App→MixerScreen→DeckColumn display parameters.

**OLD:** MVP preview supplies mix-start, EOF supplies mix-end, with no distinct committed alignment point.

**NEW:**

> The existing track-progress line and time still end at track end. A valid committed projection shows actual audible S→E in the existing waveform/progress area, with distinct passive A alignment marking. E is not automatically EOF. Uncommitted previews are visibly/semantically estimates; stale track/generation/interruption projections clear. Use controller-owned source-frame display data, not raw sidecar reads or an independent UI planner. Keep the completed T/+above− layout, control sizes, themes and mode gating; add no rows, buttons, panels or Android Auto clutter.

FlowD becomes: audible intro at S → steady beat alignment at A → safe gain/EQ handoff at E → freed-deck continuation. Marker descriptions communicate committed/estimated timing without changing the control surface.

Rationale: fixes the user's misleading line/window observation while preserving the freshly approved usable UI.

## 5. Implementation Handoff

### Responsibilities and gates

1. **PM / Architect:** agreed PRD/AD-28 planning reconciliation is applied. Next finalize/review the concrete bounded delivery/origin/data contract and preserve the live-only restore boundary through the architecture workflow. Do not create the absent SDD-GATE as a workaround.
2. **PO / Dev:** current epic requirements/follow-ups and preserving backlog registration are applied through BMad. Next create dedicated7.4/7.5 stories/context, keeping all unrelated tracker entries/comments, and refine the draft against the reviewed delivery contract; it is not ready merely because this proposal exists.
3. **Developer:** implement7.4 before7.5 with red/green tests, per-story baseline, existing module/clock/ownership constraints and independent code review. No tag/cache/detector or unrelated CUE/seek/overlay cleanup.
4. **Test Architect / owner:** verify planner/controller/native/desktop delivery, serialization compatibility, marker projection, actual PCM and listening outcomes. Saved MixPlans alone are insufficient. Hardware-dependent gates remain open unless performed or explicitly accepted as deferrals; do not mark required work done without evidence.

Recommended tools/skills: `bmad-prd`, `bmad-architecture`, `bmad-create-epics-and-stories`, `bmad-create-story`, `bmad-dev-story`/approved quick-dev, `bmad-code-review`, and test-design/traceability workflows as needed.

### Success criteria

- Zero/short/long run-up cases show gradual incoming gain during available intro content; approved total/full/extended window behavior and A/E alignment are proved.
- Full fits are selected before routine latest-four-bar compression; genuine impossible cases remain truthful and do not manufacture safe runway.
- Late/control-delay/advanced-origin/re-arm/user-hand-back cases do not skip or jump phases or end the blend prematurely.
- Both render targets consume the same committed decision at frames; lock-free constraints and priming allowance are verified.
- UI markers reflect the committed audible window; track fill/time and approved controls remain unchanged.
- Picker/no-repeat/analysis/tag behavior and legacy units/defaults remain compatible. No claim of full production restart repair is added.
- All compilation uses the Gradle-provisioned JDK17. Existing desktop regressions and APK/native builds pass; real target/PCM/listening evidence is separately recorded.
- **Final delivery:** the owner explicitly confirmed that the final APK must contain both the completed UI and the implemented timing correction. The current UI-only APK is interim. Rebuild and verify the final package after7.4/7.5 timing work passes; do not present a planning-only or delivery-foundation-only build as the completed timing fix.

### Approval state

- Edit1 PRD timing: **approved for proposal**.
- Edit2 architecture/delivery: **approved for proposal**.
- Edit3 stories/order/scope: **approved for proposal**.
- Edit4 passive markers/UI preservation: **approved for proposal**.
- Complete proposal review: **Continue selected by Steve**,2026-10-31.
- Full implementation approval: **Yes, approve selected by Steve**,2026-10-31; live-only scope and ordered7.4→7.5 gates retained.
- Canonical PRD/architecture/epic/UX planning updates: **applied through this BMad workflow**.
- Backlog registration: **7.4 and7.5 added**, all earlier statuses/comments retained.
- Detailed delivery/origin architecture review, dedicated story creation and engine coding: **not performed yet**.

### Applied planning artifacts and current next gate

- MVP PRD/addendum and enhancement PRD now distinguish S/A/E, total audible duration, long-run-up extension and full-fit priority.
- AD-28 and AD-20 delivery clarification preserve clock/lock-free/origin/legacy boundaries; the concrete7.4 protocol still requires architecture review before development.
- Epic7 has approved new7.4/7.5 entries, with completed3.10/7.1–7.3 developer histories preserved. Sprint status adds only the two new backlog keys plus the update date.
- UX progress/FlowD/held-release wording reflects committed timing without changing the approved controls.
- Handoff: `../implementation-artifacts/run-up-implementation-handoff-2026-10-31.md`.

### Planning validation

Read-only validation confirmed all **90 existing development-status entries** were retained
unchanged, with exactly the two approved new backlog keys added. `git diff --check` passed and
tracked changes are planning artifacts only; no application/engine code changed. The completed UI
spec remains `done`, and the existing UI APK SHA-256 remains
`4BD02A11FBF68663FF5599FDF6F79EE0D80160134317FC008CBA33D9E3E7F3F5`.

## Sources and working artifacts

- `run-up-change-analysis-2026-10-31.md` — systematic checklist, before/after edits and incremental decision record.
- `../implementation-artifacts/intent-audible-run-up-mixing-2026-10-31.md` — owner report/decisions.
- `../implementation-artifacts/spec-audible-run-up-mix-window.md` — draft, blocked until canonical reconciliation.
- `../implementation-artifacts/audible-run-up-planning-context.md` — exact source/dependency map.
- `../test-artifacts/mix-run-up-investigation-2026-10-31.md` — source/Windows read-only evidence and limits.
- `../test-artifacts/fold7-mixer-control-layout-verification-2026-10-31.md` — separate completed UI/APK gate; no timing fix is implied.
