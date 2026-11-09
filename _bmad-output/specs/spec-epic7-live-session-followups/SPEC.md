---
id: SPEC-epic7-live-session-followups
companions:
  - live-session-evidence-2026-11-08.md
sources:
  - ../implementation-artifacts/7-4-frame-committed-blend-delivery-and-origins.md
  - ../implementation-artifacts/7-5-audible-run-up-windows-and-truthful-markers.md
---

> **Canonical contract.** This SPEC and the files in `companions:` are the complete, preservation-validated contract for what to build, test, and validate. Source documents listed in frontmatter are for traceability — consult them only if you need narrative rationale or prose color this contract intentionally omits.

# Epic 7 Live-Session Follow-ups (downbeat anchor, blend readback, truthful totals)

## Why

A **pain to solve**, found by the owner's physical listening pass on the delivered 7.4/7.5 increment (live Windows session 2026-11-08; numbers in the evidence companion). Hands-free sets currently tell two lies: the incoming track's first audible groove crosses the outgoing deck's phrase boundary one bar late (the analysis labels a steady-but-quiet pad bar as `bar 1`), and the control surface freezes mid-automation (the outgoing gain falls audibly while the G fader sits at 1.00 until the next load) with totals that disagree with the strip they sit above. The scheduling/delivery/markers audited clean — every committed frame arrived exactly — so the trust debt lives in anchor **labels** and display **paths**, precisely where these three fixes land. Owner direction (2026-11-08): file now; implement each story in a fresh session.

## Capabilities

- **CAP-1 — Established-downbeat anchor**
  - **intent:** Bar 1 (the downbeat anchor) is the bar the groove actually establishes — novelty/energy rising across it — rather than the first merely-steady (quiet pad) bar.
  - **success:** On synthetic pad-intro fixtures and on the involved tracks (When We Murder Sound id 977, WTFAMB id 100), the re-derived anchor matches the audible first strong beat within one beat; a whole-library re-derivation reaches **every** MEASURED grid (owner-confirmed scope, 2026-11-08) via a new derivation fingerprint through the existing warm-up queue, and an audit pass reports anchors that moved ≥ 1 bar.

- **CAP-2 — Blend automation readback (gain + EQ)**
  - **intent:** The G fader **and all three EQ bands** reflect the automation-driven per-deck values while a blend program evaluates (2026-11-09 owner observation: bass EQ frozen during the mix, same seam as the gain fader).
  - **success:** During a program blend the gain readback and each EQ band's readback track the committed curves' evaluated values on both targets; the automation-glow marks exactly the controls the program drives (UX-DR17); an ownership-masked (user) value still wins per control/per band and hands back per AD-3/AD-4.

- **CAP-3 — Truthful deck total**
  - **intent:** The displayed total time equals the truthful decoded length the strip's fraction math already uses.
  - **success:** The mm:ss total readout and the [S,E] / [0,D] band positions share one total (the decoded length) on both targets, with no drift beyond frame rounding.

## Constraints

- CAP-1 is an analysis-derivation change only: pure core logic (AD-27), no detector / raw-signal / MP3-tag change, no `CURRENT_VERSION` bump; reaching the whole library rides the existing warm-up queue via a **new derivation fingerprint** (the 6-5 interval-fit mechanism's path).
- CAP-2 and CAP-3 live entirely in the display sideband: existing readback/publish paths, no `MixerState` structure change, no new panels, buttons or rows (the 2026-10-31 preservation list stands).
- The picker, no-repeat pool and the commit gate are outside all three fixes' blast radius (ENH FR-8 class — the pick never changes).
- Repo discipline: provisioned JDK 17, red-green, standing suites stay green (774 shared-core tests baseline plus `:platformAudio:desktopTest`, `:composeApp:desktopTest`).

## Non-goals

- No change to the approved S/A/E/D precedence math and no earlier-fit policy decision — CAP-1 raises input quality only. A policy change (e.g. quantized onsets, earlier-boundary preference) is a separate owner decision.
- No full production-restart repair; no manual-control behavior changes; no Android Auto/YT surface changes.
- No MP3 tag writes from any of the three fixes (BPM/key tag policy unchanged).

## Success signal

- The **next live session on both targets** replays the previously-involved transitions with no "kick lands late" report, the fader visibly follows automation symmetric in both directions, and one screenshot shows the readout equal to the strip's total.

## Assumptions

- The source of the deck's displayed `totalFrames` (container-duration estimate vs decode-ahead measured) has not been verified; CAP-3 root-causes it before replacing it with the decoded truth.

## Open Questions

- (none — CAP-1 audit scope resolved 2026-11-08: all MEASURED grids re-derive under the new fingerprint; the audit pass only reports.)
