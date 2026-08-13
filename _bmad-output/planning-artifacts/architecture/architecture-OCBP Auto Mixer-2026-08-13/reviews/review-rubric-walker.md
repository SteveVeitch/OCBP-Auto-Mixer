---
reviewer: rubric-walker (architecture Reviewer Gate)
subject: ARCHITECTURE-SPINE.md
subject_path: _bmad-output/planning-artifacts/architecture/architecture-OCBP Auto Mixer-2026-08-13/ARCHITECTURE-SPINE.md
reviewed_sources:
  - _bmad-output/planning-artifacts/prds/prd-OCBP Auto Mixer-2026-08-13/prd.md
  - _bmad-output/planning-artifacts/prds/prd-OCBP Auto Mixer-2026-08-13/addendum.md
date: 2026-08-13
verdict: PASS WITH FINDINGS — the spine fixes nearly all real divergence points at initiative
  altitude with enforceable, testable rules and correctly-pinned current versions, but has no
  critical blockers; it needs action on analysis-tech ownership, the operational envelope, the
  library-ingest path, and an under-declared PRD softening before epics/stories lock.
---

# Rubric-Walker Review — Architecture Spine (OCBP Auto Mixer)

## Checklist results

| # | Criterion | Result |
| --- | --- | --- |
| 1 | Fixes real divergence points for level below, misses none | ⚠️ PASS WITH GAPS — see H1, H3 |
| 2 | Every AD Rule enforceable and prevents its stated divergence | ✅ PASS (minor nits — L1) |
| 3 | Nothing under Deferred can let two units diverge | ✅ PASS — each deferred item pins a stable interface (AD-9/AD-10 sidecar, decode port, 48 kHz fixed-buffer) or is fully out of scope (YT, gated by a port abstraction) |
| 4 | Named technology verified-current, versions pinned | ✅ PASS on currency — all six verified real/current (see below); ⚠️ cross-version compatibility matrix unverified (H4/M) |
| 5 | Covers driving spec capabilities (PRD) | ✅ PASS — FR-1.1…FR-5.3, NFR-1…NFR-4 all mapped with owning ADs; nothing unmapped |
| 6 | No AD contradicts an inherited constraint | ⚠️ PARTIAL — AD-10/AD-7 soften final-PRD requirements; one softening (FR-2.2) is undeclared (M1) |
| 7 | Every initiative dimension decided/deferred/open — ops envelope | ⚠️ PARTIAL — deployment & infra decided; operations/keep-alive/CI/signing silent (H2) |
| 8 | Mermaid diagrams valid & convey structure | ✅ PASS — all three diagrams syntactically well-formed |
| 9 | No template placeholders; AD IDs stable/unique | ✅ PASS — AD-1…AD-19 sequential, unique; no TODOs/placeholders |

## Version verification (web-confirmed 2026-08-13)

| Component | Pinned | Verified |
| --- | --- | --- |
| Kotlin | 2.4.10 | ✅ released 2026-07-14 (JetBrains/kotlin v2.4.10) |
| Compose Multiplatform | 1.11.1 | ✅ released 2026-06-02 (JetBrains/compose-multiplatform v1.11.1) |
| SQLDelight | 2.3.2 | ✅ released 2026-03-16 (sqldelight 2.3.2) |
| kotlinx.serialization | 1.11.0 | ✅ released 2026-04-09 (Kotlin/kotlinx.serialization v1.11.0) |
| Oboe | 1.10.0 | ✅ released 2025-09-15 (google/oboe 1.10.0) |
| SoundTouch | 2.4.x (2.4.1) | ✅ 2.4.1 bumped 2026-03-29 (codeberg soundtouch) |

No stale versions found. All six are real, current, and appropriately pinned for a greenfield spine.

---

## Findings

### Critical

None. No rule is unenforceable, no divergence point is left completely unguarded in a way that
breaks the spine's coherence, and no AD directly invalidates another.

### High

**H1 — Analysis lane has an unowned capability: beat grid / bar-phase / key detection tech is unpinned.**
AD-10 (`ARCHITECTURE-SPINE.md:126-134`) makes **BPM + key + beat grid + bar-phase** the MVP analysis
scope, and FR-3.1/FR-3.3 depend on the beat grid and Camelot key. But the only named analysis
technology is AD-16 (`:177-183`): *"the analysis lane uses [SoundTouch's] BPM estimation."* SoundTouch
provides tempo/pitch processing and a coarse whole-file BPM estimate — it does **not** produce a beat
grid, bar-phase offsets, or a key/Camelot estimate. Nothing pins the beat-grid/bar-phase detector or
the key detector.
*Why it's a divergence:* two teams (or two stories) implementing `sharedCore/analysis` will pick
different beat-detection and key-detection libraries; the pluggable-lane interface in AD-10 does not
fix the choice.
*Action:* add an AD (or extend AD-16) naming a verified-current beat-grid/key detection library for
both targets (e.g. an aubio/essentia-class beat tracker + a key estimator) or explicitly defer
bar-phase/key with a defined degradation path, so FR-3.1/FR-3.3's data source is single-sourced.

**H2 — Operational/environmental envelope is only partly decided; the AA/background keep-alive mechanism is unpinned.**
Deployment & infra ARE decided (APK + Windows dev/test app, no server, SQLite + local files,
`ARCHITECTURE-SPINE.md:285-296`). But NFR-4 and FR-4.3 ("session continues in background/standby",
AA media app) rest on AD-5/AD-17 claiming the mixer is *"kept alive in background per AD-5"* — and AD-5
is about persistence (serialize on kill), **not** a keep-alive mechanism. The actual Android mechanism
(foreground service + media notification vs. player-service patterns) is unpinned, and AA media apps
effectively require a MediaSession-driven foreground service. Separately silent: CI/build pipeline,
APK + desktop signing, Windows packaging/installer, min-SDK/API level, crash reporting/logging.
*Why it's a divergence:* background/AA behavior is exactly where two devs diverge, and NFR-4 is a
hard requirement.
*Action:* add an AD pinning "Android keeps the mixer alive via a MediaSession foreground service
(media notification) while a set is active; Windows has no background constraint"; add a short
"Build & operations" section deciding min SDK, CI, signing, Windows packaging, and crash-reporting,
or explicitly defer each with a revisit condition.

**H3 — Library ingest path is unpinned (UJ-1 / FR-1.1 divergence).**
FR-1.1/UJ-1 require "choose a library, browse local audio." AD-11 pins the SQL schema and AD-13 pins
decode, but nothing decides **how files enter the index**: Storage Access Framework vs. MediaStore vs.
a raw folder path on Android, and the folder-picker/path model on Windows; no permission model (SAF
requires no permission; MediaStore/raw paths do), no re-scan/refresh rule, no handling of moved/deleted
files.
*Why it's a divergence:* the ingest+permission path is a large, platform-specific subsystem; two devs
will build incompatible collection APIs.
*Action:* add an AD deciding the ingest mechanism per target (e.g. SAF document-tree picker on Android
+ directory picker on Windows, with a re-scan entry point and tombstone handling for removed files), or
defer it explicitly — it must not be left between the lines.

### Medium

**M1 — Undeclared softening of FR-3.2/FR-2.2 vs. a final PRD (checklist #6).**
AD-10 softens FR-3.2 (phrase detection post-MVP) and the map admits it (`:312`, *"softened in MVP"*),
but the same decision silently makes FR-2.2's *"phrase markers as they are discovered"* unreachable in
MVP — that capability is mapped as AD-3/AD-10 governed with no softening flag, so the inconsistency is
under-declared. Similarly, AD-7's stepwise BPM/key widening (`:106-108`) extends past FR-3.3's stated
±8–10% tolerance in the emergency path without flagging that it tunes the inherited constraint.
*Action:* declare both softenings in one place (map + AD text): mark FR-2.2 phrase markers as
"none before post-MVP phrase detection" and mark AD-7's widening as an explicit emergency-path
exception to FR-3.3 tolerance; keep the no-trainwreck line as the override authority.

**M2 — Stack is individually current but the cross-version compatibility matrix is unverified.**
kotlinx.serialization 1.11.0 is explicitly *"based on Kotlin 2.3.20"* while the spine pins Kotlin
2.4.10, and SQLDelight 2.3.2 is a compiler plugin published 2026-03-16 — predating Kotlin 2.4.10
(2026-07-14). Compose Multiplatform 1.11.1 ships Material3 at `1.11.0-alpha07` and pulls alpha
Lifecycle/Navigation. The SEED stamp asserts currency but not compatibility.
*Action:* state that the exact Kotlin 2.4.10 / CMP 1.11.1 / SQLDelight 2.3.2 / serialization 1.11.0
combination is build-verified in a spike, or pin the Kotlin patch version known compatible (e.g.
serialization built for Kotlin 2.3.20's language version) and note the alpha M3 components.

### Low

**L1 — AD-4 doesn't define whether jog counts as a "user adjustment" for the 3 s resume.**
The rule (`:77-84`) aborts automation for a control on user adjustment; jog nudges phase *without
changing playback BPM* (FR-2.5/addendum). Whether a jog resets the 3 s window / suspends phase
automation is ambiguous, and phase-resume semantics ("continues the plan") are not defined.
*Action:* one sentence: "jog is a phase-only nudge; it suspends automation of that deck's phase and
resumes per the same 3 s rule."

**L2 — AD-16 pins SoundTouch (LGPLv2.1) without a compliance posture.**
Fine to pin, but an LGPL native dependency on a closed-source Android + Windows product needs a
stated position (dynamic linking / relinkable object files, or a wrapper that isolates it).
*Action:* one line under AD-16 recording the intended LGPL compliance approach so it doesn't resurface
as a build-time blocker.

**L3 — AD-13 leaves the desktop decoder unnamed.**
*"Windows via the chosen desktop decoder"* (`:155-157`) is a soft spot next to every other pin; at
initiative altitude a name or an explicit "chosen by the platformAudio desktop story under the
decode-port interface" decision is enough.

## Confirmed strengths (no action)

- **Divergence coverage (checklist #1):** parity (AD-1/AD-11/AD-19), UI↔engine state (AD-3), RT
  thread discipline (AD-2/AD-14), session restore (AD-5/AD-12), pick explainability (AD-6), dead-air
  survival (AD-7), analysis not blocking load (AD-8), schema drift (AD-11), decode maintenance
  (AD-13), latency strategy (AD-15), time-stretch (AD-16), AA drift (AD-17), module boundaries
  (AD-18), fold-state testability (AD-19). Comprehensive and well-targeted.
- **Enforceability (checklist #2):** every Rule names a structural boundary (render callback only
  reads; UI emits commands; one reducer; one audio thread never allocates/never blocks) that code
  review can mechanically verify.
- **Deferred (checklist #3):** each deferred item carries a stable interface or pinned default
  (versioned sidecar, decode-port, fixed-buffer, 8-bar) — no two units can drift on a deferred item.
- **Capability map (checklist #5):** complete FR/NFR coverage including YT deferred entries.
- **Mermaid (checklist #8):** all three diagrams (control-flow, container/structural, deployment)
  are syntactically valid and convey the layered + deployment shape.
- **Hygiene (checklist #9):** AD-1…AD-19 unique/stable, no template comments, SEED stamp is a
  legit currency claim (confirmed), `companions: []` is intentional.

## Gate recommendation

Conditional pass for the **initiative** altitude. Resolve H1–H3 before stories that touch the analysis
worker, the ingest path, or Android background/AA are written; fold M1's softening declaration and
M2's compatibility verification into the next spine update.
