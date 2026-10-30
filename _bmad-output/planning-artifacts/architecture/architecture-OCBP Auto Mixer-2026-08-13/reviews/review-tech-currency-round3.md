# Tech-Currency / Reality-Check Review — Round 3 (2026-10-18 Analysis Enhancements update: AD-26/AD-27/AD-28)

- **Reviewer role:** Technology-currency & reality-check reviewer (Architecture Reviewer Gate)
- **Date:** 2026-10-18
- **Artifact reviewed:** `ARCHITECTURE-SPINE.md` (`status: final`, `updated: 2026-10-18`) — specifically the new **AD-26, AD-27, AD-28**, the updated Capability map rows (ENH FR-1..8), the Deferred-table resolution note, and the Stack table as it stands after the update.
- **Increment PRD:** `planning-artifacts/prds/prd-OCBP Auto Mixer-2026-10-18/prd.md`.
- **Scope:** (a) did the update introduce any stale/unsupported version or technology claim; (b) does AD-27's module split hold up against the real landscape of KMP/JVM beat-tracking and phrase-detection options; (c) is the intentionally-unpinned detector a currency risk; (d) any vague/non-viable technology named in AD-26/27/28. Prior rounds: `review-tech-currency.md` (2026-08-13, full web verification) and `review-tech-currency-round2.md` (2026-10-17, AD-25 + live Stack cross-check).
- **Method:** Live web checks on the pinned Stack rows adjacent to this update (Oboe, SQLDelight, kotlinx.serialization, Media3), a landscape search for KMP/JVM beat-tracking / downbeat / structure-detection libraries (2026), and claim-by-claim reading of AD-26/27/28 against the increment PRD. Round-2's verified pins (Kotlin, CMP, SoundTouch, catalog cross-check) were not re-derived unless the update touched them.

## Bearing of the update

The update's central tech-currency claim is a **negative** one: *no new third-party library is bound*. That claim is **true** — AD-26/27/28 name no new dependency. AD-26 reuses the sidecar + SQLDelight + jaudiotagger tag boundary; AD-27 places raw DSP in the already-existing detection port (AD-10) and derivation in sharedCore; AD-28 consumes signals on the control thread. The detector algorithm/library stays on AD-10's build-spike pin, and the increment PRD's Open Question 3 says so explicitly. So the review reduces to: is the Stack table still honest, does the AD-27 boundary reflect a real landscape, and is deferring the pin still safe given the increment now *requires* beat/downbeat/phrase signals (not just BPM/key).

## Stack table — checked, two pins one minor behind, no update-introduced staleness

| Stack row | Pin | Checked (2026-10-18) | Verdict |
| --- | --- | --- | --- |
| Kotlin | 2.4.10 | Current 2.4.21 (round 2, 2026-10-08); same 2.4 line | ✅ acceptable (seed pin, code owns it) |
| Compose Multiplatform | 1.11.1 | Current 1.12.2 (round 2, 2026-10-15) | ⚠️ one minor behind — pre-existing (L2, round 2), unchanged by this update |
| SQLDelight | 2.3.2 (minSdk 23 note) | **2.4.0 (2026-09-17) / 2.4.1 (2026-10-06) now current**; 2.3.2 was Mar 2026 | ⚠️ one minor behind — see L1 |
| kotlinx.serialization | 1.11.0 | **1.11.0 (2026-04-09) is still the latest release**; release notes confirm "based on Kotlin 2.3.20" — the spine's lockstep note is accurate | ✅ current |
| Oboe | 1.10.0 | **1.11.0 released 2026-09-15** (github.com/google/oboe releases; SourceForge mirror confirms) | ⚠️ one minor behind — see L2 |
| SoundTouch | 2.4.x (2.4.1) | 2.4.1 still latest stable (round 2, 2026-10-17); AD-16/AD-10 BPM estimation reuses it | ✅ current |
| jaudiotagger / JLayer / Media3 | floating pins | Media3 `media3-session` latest stable = **1.11.1** (2026-09-11, maven.google.com); floating pin behaves as declared | ✅ as declared |
| Key + beat-grid detection | unpinned (AD-10 spike) | Intentionally so — see Finding 3 | ✅ deliberate |

No Stack row was edited by this update, and no new row was needed. The two aging pins (SQLDelight, Oboe) are covered by the Stack preamble's own SEED caveat ("verified current at authoring; the code owns this once it exists") — they are re-verify-at-build items, not defects.

## Q2 — Does AD-27's module split hold for beat-grid / phrase / outro analysis?

**Yes — the landscape search reinforces it rather than undermining it.** What exists in 2026:

- **No mature pure-KMP beat-tracking library.** The pure-Kotlin options that surface (Kymatik, KaudioAnalyser, various Android BPM toys) are BPM/onset-only, beta, single-digit-to-low-double-digit stars, and none do downbeat anchoring or phrase/structure labels. Nothing that should be named in the spine as a "you're missing this" dependency.
- **Viable detector candidates are all native-C/C++ or pure-Java**, i.e. exactly what AD-10's "native DSP kernels in the platformAudio detection port" already accommodates:
  - **Essentia** (C++, AGPL-3) — `BeatTrackerMultiFeature`, BeatGram-style downbeat estimation, structural segmentation; Android builds exist in the wild (prebuilt Android artifacts + JNI wiring are demonstrated by the `forever-jukebox-android` project, 2026), desktop trivial.
  - **aubio** (C, GPL-3) — beat/onset tracking, JNI on both targets; weak on downbeats/phrase.
  - **TarsosDSP** (pure Java, GPL-2) — beat induction (BeatRoot lineage), runs unchanged on Android ART *and* the desktop JVM — a no-JNI option that could serve the port from a single shared JVM source set.
  - **Superpowered Analyzer** (commercial) — ships exactly this increment's outputs off the shelf (beatgrid with "beats and bars start", Camelot key, and compact music-structure data); not named, but a legitimate spike candidate.
  - **madmom** (Python) — not JVM-viable as-is; an FFI port exists but is hobby-grade.
- **Phrase labels (Intro/Up/Down/Drop/Outro) have no off-the-shelf provider in any language** — structural segmentation gives boundaries, DJ-style labels are domain heuristics. That is precisely the part AD-27 puts in pure sharedCore Kotlin over a coarse novelty/energy envelope, which is the right call and matches how the only label-producing tooling (Sonic Visualiser/VAMP pipelines, librosa notebooks) works — compute novelty in DSP, decide semantics above it.

So the boundary (DSP signals below the port, deterministic derivation above it) is confirmed. Two precision notes: **I5** (the seed tree wasn't updated to show it) and **I6** ("raw signals" needs a floor definition — see below).

## Q3 — Is the unpinned detector a currency risk?

**Acceptable, not a risk worth holding.** Reasons: (1) AD-10 already fixes the pin point (build spike at the analysis story) and the versioned sidecar contract makes a later swap contained — the spine says so and the increment PRD's Open Question 3 defers it knowingly; (2) AD-26's analysis-version bump means a detector chosen late does not strand previously-written data (stale entries recompute); (3) this update binds *no* library, so unlike a version pin there is nothing to go stale — the risk is deferred *decision*, not decaying *claim*. The only thing missing is making the spike checklist complete (**L3**: add license as a criterion, since the candidate field skews copyleft/commercial).

## Findings

### CRITICAL
(none)

### HIGH
(none)

### MEDIUM
(none)

### LOW

- **L1 — SQLDelight pin (2.3.2) is now one minor behind current (2.4.1, released 2026-10-06).** Checked: cashapp/sqldelight CHANGELOG + Maven Central. AD-26 extends the SQLDelight schema (phrase points, analysis version), so the update walked past a newer release without noting it. Not a defect under the SEED caveat, but two things ride on this pin: AD-24's "minSdk 23 (SQLDelight 2.3.2 driver requirement)" claim is version-specific and must be re-verified if the catalog bumps to 2.4.x, and 2.4.x adds features/migrations the increment could use. *Suggested correction:* no spine edit required; add "re-verify minSdk claim against 2.4.x at next catalog bump" to the build-spike/story checklist.
- **L2 — Oboe pin (1.10.0) is now one minor behind current (1.11.0, released 2026-09-15).** Checked: google/oboe GitHub releases. The 2026-10-18 update refreshed the spine but not this row. 1.11.0's changes (routing-changed callback, AAudio lifetime tracking, NDK 30 compile fixes) are additive and non-breaking for AD-15/AD-24's claims (low-latency API gating is unchanged). *Suggested correction:* optional bump in the catalog; spine's SEED preamble already covers it.
- **L3 — AD-10's build-spike criteria have no license axis, and the viable detector field skews copyleft or commercial.** Checked: Essentia is AGPL-3, aubio GPL-3, TarsosDSP GPL-2; Superpowered is a paid license. The spine *does* track licenses elsewhere (SoundTouch's LGPL is named in AD-16), so this is an omission, not an inconsistency. For a hobby app that is never distributed it is moot — but if an Alpha APK is ever shared (the Deferred table's own revisit condition), a GPL/AGPL detector differs materially from SoundTouch's LGPL. *Suggested correction:* one clause in AD-10: "the spike records license (copyleft vs permissive vs commercial) alongside KMP viability."

### INFO

- **INFO-6 — The Structural Seed was not updated alongside AD-27.** The seed's `sharedCore` tree still describes `analysis/` as "**orchestration only**: worker lifecycle, sidecar versioning, results merge (AD-8)" (line 499) and `platformAudio/detect/` as "BPM via SoundTouch, key + beat-grid (AD-10)" (line 505); the capability-map FR-3.2 row *was* updated. AD-27 now puts structure derivation (Beat Grid anchor, Phrase map, Outro classification, Mix-Out Point) in sharedCore and raw phrase/outro signals through the detect port — the seed comments contradict/omit that. This is a consistency nit, but it sits exactly on the module-boundary claim under review, and a downstream implementer reading the seed alone would place derivation wrong. *Suggested correction:* update the two seed comment lines to match AD-27 (derive-side in `analysis/`, raw-signal outputs in `detect/`).
- **INFO-7 — AD-27's "raw signals" contract implicitly presumes the detector emits *beat-level* output, and the spike should define that floor.** AD-27 lists "beat positions, Downbeat/anchor candidates, and any coarse energy/novelty envelope" as port outputs. Real candidates land in three different places: detectors that emit finished beat ticks (Essentia, aubio, TarsosDSP — derivation in sharedCore is then grid-building/off-grid-intro resolution, exactly as designed), detectors that emit only onsets/energy (then beat tracking itself becomes sharedCore derivation — a much heavier pure-Kotlin lift), or detectors that emit a complete bar-aware grid (Superpowered — derivation becomes thin adapter logic). All three still respect the module boundary; none breaks AD-27. But the spike should state the minimum signal level the port must yield so "raw" has one meaning. *Suggested correction:* optional clause in AD-10/AD-27: "'raw signals' = at least beat-level output (positions or onset+tempo candidates); envelope-only detectors require beat tracking to be derived in-core and must be costed as such."
- **INFO-8 — "Native DSP kernels" wording is narrower than it needs to be.** A pure-JVM detector (TarsosDSP-style) runs on both Android ART and the desktop JVM with no JNI, and could serve the port from one shared source set — still inside platformAudio, so AD-18/AD-10 hold either way. The word "native" in AD-10/seed is not wrong (it means platformAudio-side, not sharedCore-side), but the spike should not filter out JVM-only libraries on a misreading of it. *Suggested correction:* none required; worth a sentence in the spike brief.
- **INFO-9 — Q1/Q4 answers for the record.** No technology named in AD-26/27/28 is vague or non-viable: the sidecar, SQLDelight schema extension, jaudiotagger boundary (unchanged tag behavior, NFR-E), and control-thread-only reads are all real and already proven in this codebase. AD-28's "FR-5/FR-6" references resolve to the increment PRD's FR IDs, not dangling ones. The claim that the update "binds NO new third-party library" verified **true**.

## Verdict

**PASS-WITH-FINDINGS.** The update's core currency claim holds — AD-26/27/28 bind no new dependency, the detector deferral to AD-10's build spike remains the right call (deferring a *decision* is not a stale *claim*, and AD-26's version bump makes a late pin safe), and the AD-27 module split is corroborated by the 2026 library landscape: no mature pure-KMP beat/phrase library exists, viable detectors are native-C/C++ or pure-Java (both fitting the platformAudio port), and DJ-style phrase labels have no off-the-shelf provider anywhere — which is exactly why they belong in pure sharedCore derivation. Findings are all LOW/INFO: two Stack pins aged one minor past the update (SQLDelight 2.3.2→2.4.1, Oboe 1.10.0→1.11.0), the spike checklist lacks a license axis (Essentia AGPL / aubio GPL / TarsosDSP GPL / Superpowered commercial), and the Structural Seed's tree comments were not updated to reflect AD-27's derivation placement (INFO-6 — fix before story creation so the boundary isn't misread downstream).
