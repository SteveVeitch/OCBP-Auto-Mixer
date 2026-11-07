# Implementation handoff — Audible run-up-aware live mixing

Date: 2026-10-31. Owner: Steve. Approved source:
`../planning-artifacts/sprint-change-proposal-2026-10-31.md`.

## Outcome and scope

Correct Course planning is approved and reconciled. MVP/enhancement PRD, AD-28/AD-20 clarification,
UX timing meanings and Epic7 follow-ups are updated; sprint status registers7.4 and7.5 as **backlog**.
The existing UI/code/APK gate remains complete. **No engine timing implementation, new APK timing
fix, dedicated story creation or physical audio validation has occurred in this planning handoff.**

## Owner-approved behavior

- Both Windows and Fold7; incoming intro blends audibly rather than remaining at zero gain until its phase marker.
- S=Audible Blend Start, A=aligned first steady beat, E=Blend End; total duration D=max(selected W, run-up R) at a fresh origin.
- Example16bars/120BPM:8second intro fits a32second blend;40second intro extends to40seconds and can end at its first steady beat. No extra full window/post-beat minimum.
- Prefer safe full/extended phrase fits, then full/extended bar fits, before genuine compression.
- Safe outgoing ceiling remains authoritative when feasible; impossible/late outcomes are recorded honestly, without looping, trimming, pool shrinkage or fictitious runway.
- Live correction only. Preserve current serialized meanings/legacy decoding; do not claim repair of full production restart restoration.

## Next gate — Architect

Use the architecture workflow to finalize and review the concrete7.4 delivery/origin boundary before
development. The approved spine is the invariant contract; its generic requirements are not a
finished native/JNI API design.

Required decisions/resources:

1. Define a bounded release/gain/EQ program representation and fixed capacity/fail-closed handling,
   with legacy absent-field/manual paths retained. Rendering evaluates targets, never decides.
2. Define genuine paired per-deck audible origins, actual release/elapsed progress and remaining
   distance conversion. Do not use decode-ahead progress as render origin or reprice consumed
   tempo/jog history.
3. Define late/reached/stalled/EOS events and control observation/cleanup independently of musical
   deadline execution; include existing priming/latency allowance.
4. Specify both engine/JNI mappings and fixed-storage evaluation, with no callback allocation,
   blocking, platform/store API calls or new control-cadence delivery.
5. Preserve per-control override/three-second hand-back onto original musical endpoints and
   truthful UI state, without an early handoff or phase-value snap.
6. Add separately named nullable timing/provenance/defaults; do not repurpose v1 epoch/legacy
   ramp fields. Keep tags, analysis version and sidecar schema unchanged.

Source/dependency map: `audible-run-up-planning-context.md`. The nominal-BPM/measured-grid lock,
manual CUE/seek/overlay and complete session-restore gaps are not cleanup targets unless proven to
block this specific contract and explicitly brought back to the owner.

## Story creation and order — PO / Developer

- `7-4-frame-committed-blend-delivery-and-origins`: **backlog**. After architecture review, create
  the dedicated story through `bmad-create-story`, capture the real HEAD at development start,
  implement red/green delivery/origin/compatibility contracts, and independently review.
- `7-5-audible-run-up-windows-and-truthful-markers`: **backlog**. Depends on7.4's reviewed contract.
  Create its dedicated story, implement approved full/extended planning and actual passive
  marker projection, then independently review and verify both targets.
- Preserve all completed developer story histories; do not rewrite old ACs to make them appear
  to have always specified the new audible-intro policy.
- `spec-audible-run-up-mix-window.md` remains **draft supporting context**, not a ready story.
- Owner delivery clarification: **the final APK must include the UI plus the timing fix**. The existing UI-only APK is interim; rebuild/package/verify after both7.4 and7.5 implementation gates, with a new hash and explicit scope evidence.

## Evidence gates — Test Architect / Steve

Use shared planner/controller/serialization tests and both render suites; prove zero/short/long
run-up, earlier-full versus late-short fits, genuine impossible ceilings, advanced/late/re-armed
origins, phase boundaries, user hand-back, legacy records, stale markers and unchanged picker/tag
calls. Control-thread delay must not move actual release/phase deadlines.

Record target-specific frame/PCM and real audible behavior, not merely persisted plans or manually
triggered downstream UI. Hardware-dependent tasks remain open unless performed or explicitly
accepted as deferrals. All compilation uses provisioned JDK17. Existing desktop regressions,
Android/native builds and preserved UI/control bounds remain part of verification.

## Routing status

- Canonical planning updates: **applied after explicit owner approval through bmad-correct-course**.
- Backlog registration: **applied**, earlier tracker statuses/comments retained.
- Routed next: **Architect delivery/origin review**, then **PO/Dev story7.4→7.5**, with **Test Architect/owner evidence**.
- Runtime implementation and physical verification: **pending**.

Read-only planning validation: 90 prior development-status entries preserved, only the approved
two backlog keys added, whitespace check passed, no application/engine source change, completed
UI spec and existing UI APK hash unchanged. No new Gradle or live-audio test was run for this
documentation-only reconciliation.
