---
reviewer: rubric-walker (architecture Reviewer Gate — second pass)
subject: ARCHITECTURE-SPINE.md
subject_path: _bmad-output/planning-artifacts/architecture/architecture-OCBP Auto Mixer-2026-08-13/ARCHITECTURE-SPINE.md
reviewed_sources:
  - _bmad-output/planning-artifacts/prds/prd-OCBP Auto Mixer-2026-08-13/prd.md
  - _bmad-output/planning-artifacts/prds/prd-OCBP Auto Mixer-2026-08-13/addendum.md
  - reviews/review-rubric-walker.md (round 1)
  - reviews/review-tech-currency.md
prior_review: reviews/review-rubric-walker.md
date: 2026-08-13
verdict: PASS WITH FINDINGS — the spine now decides or defers every initiative-level dimension including the operational
  envelope, library ingest, and the FR-2.2/FR-3.3 softens, and 4 of the 6 prior findings are fully closed; one High
  divergence (analysis detection technology for in-scope MVP capabilities) remains unpinned, and the stack's
  serialization lockstep claim is asserted against the upstream facts rather than verified.
---

# Rubric-Walker Review (Round 2) — Architecture Spine (OCBP Auto Mixer)

Second pass on the spine after round-1 findings. Each of the six prior findings was verified against the current
`ARCHITECTURE-SPINE.md` (AD-10, AD-16, AD-22, AD-23, AD-24 added; Stack table amended; Deferred table expanded;
capability map annotated). One stack claim was re-checked against upstream sources on 2026-08-13.

## Verification of the six prior fixes

| # | Prior finding | Status | Evidence |
| --- | --- | --- | --- |
| 1 | Beat-grid / key detection tech unpinned (only BPM had SoundTouch) | ❌ **NOT FIXED** | AD-10 now names MVP analysis scope = *"BPM + key + beat grid + bar-phase"* but AD-16 still names only SoundTouch (time-stretch/pitch + BPM estimation). No technology is named for key, beat grid, or bar-phase — and the versioned sidecar defers **only phrase/structure**, not these three in-scope capabilities. The divergence the finding described (two units pick different detection libs) is still live. |
| 2 | Ops envelope silent (keep-alive, minSdk, CI, signing, packaging, crash reporting) | ✅ **FIXED** | AD-24 decides: media foreground service while mixing (pairs with AD-17 Media3), minSdk 23 (SQLDelight driver), no server infra (SQLite + local files). CI, signing, crash reporting DEFERRED with revisit condition in the Deferred table; deployment section (`:358-371`) restates the envelope. |
| 3 | Library ingest path unpinned | ✅ **FIXED** | AD-22: SAF folder grant on Android (one directory grant, no broad storage permissions), folder/file dialog on desktop, ingest port yields URI list; the rest of the system treats them as local files. |
| 4 | FR-2.2 phrase markers silently unreachable in MVP | ✅ **FIXED** | AD-10 Rule now states *"FR-2.2 'phrase markers as discovered' is not reachable until that lane ships"*; capability map FR-2.2 row discloses it in-line; Deferred row repeats it. |
| 5 | AD-7 widening FR-3.3 tolerance not disclosed | ✅ **FIXED** | Capability map FR-3.3 row: *"AD-7 (AD-7 may widen beyond base tolerance under exhaustion)"*; AD-7 text names *"beyond the FR-3.3 base"*. |
| 6 | Stack cross-compat unaddressed (serialization 1.11.0 on Kotlin 2.3.20 vs pinned 2.4.10; SQLDelight predates Kotlin 2.4) | ⚠️ **PARTIALLY FIXED** | The Stack note now asserts *"kotlinx.serialization 1.11.0 (plugin in lockstep with Kotlin 2.4.10)"* — but upstream states 1.11.0 is *"based on Kotlin 2.3.20"* and the plugin is released *in tandem with each Kotlin compiler version*. The claim is contradicted by the pinned artifact's own basis; SQLDelight 2.3.2 (2026-03-16) predating Kotlin 2.4.10 (2026-07-14) remains silent. This is a build-time concern, not a spine divergence gap — but asserting lockstep as fact is weaker than round-1's honest "unverified matrix" (M1 below). |

## Checklist results

| # | Criterion | Result |
| --- | --- | --- |
| 1 | Fixes real divergence points for the level below, misses none | ⚠️ PASS WITH GAPS — H1 (analysis detection tech) and M2 (tag I/O lib) are unpinned in-scope technologies |
| 2 | Every AD Rule enforceable and prevents its stated divergence | ✅ PASS — AD-10/AD-22/AD-24 Rules name structural boundaries and are review-checkable; AD-13/AD-14 decode contradiction from tech-currency H1 is resolved (decode-ahead on control/IO side, callback pulls float frames) |
| 3 | Nothing under Deferred can let two units diverge | ✅ PASS — every deferred item pins a stable interface or default (versioned sidecar, decode-port, `MusicCompanion` port, fixed-buffer, 8-bar, local-builds path) |
| 4 | Named tech verified-current, versions pinned | ⚠️ PARTIAL — six core pins verified by tech-currency review; two Stack rows are unpinned ("latest stable at build time": Media3, JLayer) under a "verified current / versions pinned" stamp (L3); the serialization lockstep note is contradicted by upstream (M1) |
| 5 | Covers driving PRD capabilities | ✅ PASS — FR-1.1…FR-5.3 and NFR-1…NFR-4 all mapped with owning ADs; both prior softenings now declared in-map |
| 6 | Every initiative dimension decided/deferred/open — ops envelope | ✅ PASS — deployment, keep-alive (FGS + Media3), minSdk, no-infra, CI/signing/crash-reporting all decided or deferred with revisit conditions |
| 7 | Mermaid diagrams valid; no template placeholders; AD IDs stable/unique | ✅ PASS — all three diagrams well-formed; AD-1…AD-24 sequential and unique; no TODOs/placeholders |

## Findings

### Critical

None. No rule is unenforceable and no divergence point is left entirely unguarded.

### High

**H1 — Key / beat-grid / bar-phase detection technology is still unpinned, and now explicitly in MVP scope.**
AD-10 (`ARCHITECTURE-SPINE.md:139-148`) makes *BPM + key + beat grid + bar-phase* the MVP analysis scope, and
FR-3.1 (beat grid) and FR-3.3 (Camelot key) are hard MVP capabilities that depend on it. But AD-16 (`:198-205`)
names only SoundTouch, which covers time-stretch/pitch and *BPM estimation* — it does not produce a beat grid,
bar-phase offsets, or a key/Camelot estimate. The versioned sidecar interface defers **phrase/structure only**,
so the three in-scope capabilities have neither a named technology nor a deferral. Two devs implementing
`sharedCore/analysis` will still pick different key and beat-grid libraries. The round-1 action was either *name*
a verified-current detector for both targets or *defer with a degradation path*; AD-10 did neither for these
three. Fix #1 is not closed.
*Action:* extend AD-16 or add an AD naming one key/beat-grid detector (both targets, KMP-compatible) or explicitly
defer key/beat-grid/bar-phase with a defined degradation (e.g. key from tag when present / Camelot-unchecked fallback;
beat grid via BPM-downsampled grid only), so FR-3.1/FR-3.3's data source is single-sourced.

### Medium

**M1 — Stack cross-compat is now asserted, not verified, and the assertion is contradicted by upstream.**
The Stack note *"kotlinx.serialization 1.11.0 (plugin in lockstep with Kotlin 2.4.10)"* is factually wrong per the
pinned artifact's own release notes: 1.11.0 is *"based on Kotlin 2.3.20"* and the project states plugin versions
ship *in tandem with each Kotlin compiler version*. The spine's own pin therefore implies a Kotlin-2.3.20-basis
plugin under a Kotlin 2.4.10 compiler; SQLDelight 2.3.2 (2026-03-16) also predates Kotlin 2.4.x with no stated
compatibility. All are compiler/Gradle plugins, so this is a build-time concern rather than a spine divergence gap —
but asserting "lockstep" as fact is weaker than round-1's honest "unverified matrix."
*Action:* reword to *"serialization 1.11.0 is based on Kotlin 2.3.20; confirm the 2.4.10-tandem plugin build (or
KGP-compatible patch) and SQLDelight 2.3.2 under Kotlin 2.4.10 in a build spike before story breakdown"* — state
the spike, don't assert compatibility.

**M2 — MP3 tag read/write library is unnamed (AD-9 / FR-1.4).**
AD-9 (`:130-137`) commits the engine to *"analysis writes BPM/key to the MP3 tag (interop surface)"* and FR-1.4
requires reading/writing the tag, but no ID3 library is pinned for either target (tech-currency M4 carried over
unchanged). Two devs building the metadata layer will pick different tag libraries, and Android vs JVM tag I/O is
exactly where they diverge.
*Action:* name a KMP-viable ID3v2 library in AD-9 or in the Stack table (with the AD-9 rule's "interop surface"
unchanged).

### Low

**L1 — Stack table has two unpinned rows under a "verified current / versions pinned" stamp.**
Media3 and JLayer read *"latest stable at build time"* (`:305-306`). Defensible for fast-moving components, but
inconsistent with the SEED claim; note them as intentional floating pins or pin the exact versions.
*Action:* one line in the Stack section: floating pins are intentional for Media3/JLayer.

**L2 — AD-22 decides the ingest mechanism but not re-scan/refresh or removed-file handling.**
The core divergence (permission model / collection API) is fixed, but moved/deleted files leave stale index rows
with no tombstone/re-scan rule. Round-1 suggested exactly this as part of the fix.
*Action:* one sentence in AD-22: re-scan is a manual ingest-port call that reconciles the index (removed files
tombstoned from the no-repeat pool, tags re-read).

**L3 — AD-4 jog/3 s-resume ambiguity carried over (round-1 L1, only partially closed).**
AD-4 now says jog is phase-only and *"never aborts BPM-lock or tempo automation"* — but still does not say whether
a jog suspends that deck's phase automation or resets the 3 s window, or how phase automation resumes.
*Action:* one sentence: jog suspends that deck's phase automation under the same 3 s rule.

## Confirmed strengths (no action)

- **Divergence coverage:** AD-24 (ops envelope), AD-22 (ingest), AD-23 (desktop decode named: JavaSound + JLayer),
  AD-17 (Media3), AD-10 (analysis scope + FR-2.2 disclosure) close the round-1 gaps; AD-13/AD-14 decode-on-audio-thread
  contradiction (tech-currency H1) is cleanly resolved with decode-ahead ring buffers; AD-16 now folds SoundTouch's
  ~100 ms latency into the master-clock model (tech-currency M1 closed).
- **Enforceability:** every Rule names a mechanically checkable structural boundary (callback only reads; UI emits
  commands; one reducer; one audio thread never blocks/allocates; minSdk 23; SAF single grant).
- **Deferred discipline:** each deferred row carries a stable interface or pinned default; CI/signing/crash-reporting
  deferral now has a working path (local Gradle + ADB/desktop) and a revisit milestone (Alpha).
- **Capability map:** full FR/NFR coverage with both prior softenings (FR-2.2, FR-3.3/AD-7) declared in-map.
- **Mermaid/hygiene:** three valid diagrams; AD-1…AD-24 unique/sequential; no placeholders.

## Gate recommendation

Conditional pass at **initiative** altitude. 4 of 6 prior findings are closed and the remaining two are small;
close H1 (name or defer key/beat-grid/bar-phase detection tech) before any story touching
`sharedCore/analysis` or FR-3.1/FR-3.3 is written, and fold M1's spike commitment and M2's tag-library pin into
the next spine update.
## Closure record (round 3 — post-fix re-verification, 2026-08-13)

All findings from this review (H1, M1, M2, L1, L2, L3) were addressed in ARCHITECTURE-SPINE.md
and logged in .memlog.md. Lint clean (0 findings).

- **H1 (key/beat-grid/bar-phase tech):** CLOSED — AD-10 now names the technology placement
  (BPM via SoundTouch estimation; key + beat-grid via native DSP kernels in a platformAudio
  detection port, Oboe-fed Android / JavaSound-fed desktop) with a defined degradation path
  (key from tag when present, Camelot-unchecked BPM-only match as fallback, beat grid from
  the BPM-downsampled grid). Concrete library choice pinned at the analysis story via a build
  spike; detection data single-sourced through the versioned sidecar. AD-1 interop boundary
  widened to include the analysis-DSP lane; sharedCore/analysis is now orchestration-only;
  source tree + container diagram updated.
- **M1 (serialization lockstep assertion):** CLOSED — Stack table corrected: kotlinx.serialization
  1.11.0 runtime is based on Kotlin 2.3.20; the Gradle plugin ships in tandem with the Kotlin
  compiler; a build spike verifies the 2.4.10-tandem runtime + SQLDelight 2.3.2 under Kotlin
  2.4.10 before story breakdown. No false "lockstep" claim remains.
- **M2 (MP3 tag library):** CLOSED — AD-9 + Stack pin **jaudiotagger** (JVM; works on Android
  ART and desktop JVM; no mature KMP pure-Kotlin tag library as of authoring).
- **L1 (floating pins):** CLOSED — Stack section states Media3 and JLayer are intentional
  floating pins ("latest stable at build time"); all other rows pinned.
- **L2 (re-scan/removed files):** CLOSED — AD-22 tombstones removed files at open (row kept,
  flagged missing); full re-scan/watcher DEFERRED with revisit condition.
- **L3 (jog/3 s-resume):** CLOSED — AD-4: a jog suspends that deck's phase automation under
  the same 3 s rule; phase re-engages after 3 s of no jog, ramping from the current phase
  toward the plan target.

**Gate recommendation:** PASS at initiative altitude. 6/6 findings closed.
