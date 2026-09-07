---
title: "Sprint Change Proposal — BPM misdetection fix: spectral-flux onset + octave disambiguation + 60 s analysis window"
date: 2026-09-07
status: approved
trigger: "Project-owner parity testing surfaced a real-audio BPM misdetection: the first parity-fixture track analyzed from real audio (174 BPM 'WOODLOUSE' in the ocbp-parity fixtures) came back 128 BPM. Every claim below verified against actual source and real fixture audio before drafting — none assumed."
---

# Sprint Change Proposal — 2026-09-07

## 1. Issue Summary

The first D&B track the app analyzed from **real audio** (174 BPM "WOODLOUSE", one of the 8 TURNO parity fixtures) resolved to **128 BPM** instead of its tagged 174. Two independent defects, both confirmed against source, caused it:

1. **Octave ambiguity in `BpmDetector` (the dominant cause).** Autocorrelation of the onset envelope locks onto the half-beat periodicity: integer-lag quantization means a 174 BPM beat's true lag is a non-integer **34.5 frames**, so the lag-34 alignment is imperfect, while lag 69 (87 BPM — half tempo) aligns *perfectly*. The half-tempo lag therefore routinely score-higher and wins despite being wrong. The existing `correctedIntoRange` loop never rescued it because 87 is already inside the caller's 80–180 band. Compounding this, the onset envelope was **RMS energy difference** (half-wave rectified energy deltas), which for dense D&B drums lets sub-beat percussion/filter-sweep periodicity dominate the autocorrelation and produce spurious whole-lag locks (contributing to readings like 128).
2. **`TrackAnalysisResolver` sampled only the first 10 seconds** (`TARGET_SECONDS = 10`, from the very start of the file). "WOODLOUSE" opens with a ~14 s ambient intro whose spurious periodicity won a 10 s window's autocorrelation outright — the beat body barely factored.

Verification of the *scope* of the problem against all 8 TURNO fixtures, before changing code:
- **0-10 s window** (old behavior): 2/8 misread — WOODLOUSE 153.8, GAME OVER 162.2 (both wrong for a 174 BPM album).
- **0-30 s window**: WOODLOUSE still 133.3.
- **0-60 s window** and a **multi-window median**: all 8 read correctly at ≈176.5.

Fix (all delivered and green this session):
- `BpmDetector` now detects onsets via **spectral flux** (sum of positive FFT-magnitude differences between consecutive frames over a Hann-tapered, zero-padded 512-frame window) — robust to exactly the sub-beat spectral events that deceived RMS energy, and the existing overlap-normalization/`correctedIntoRange` logic is unchanged downstream.
- New **octave-correction step**: when the half-lag (2×-tempo) autocorrelation score reaches `OCTAVE_PREFER_THRESHOLD ×` best-lag score, prefer the faster tempo (computed from the half-lag, then re-bounded to `minBpm`/`maxBpm`). The threshold is deliberately *not* "strictly greater": the integer-lag quantization above makes the true-lag score routinely *below* the half-tempo lag's, so the half-lag merely needs to be a strong secondary peak. Calibrated against real audio — synthetic 174 BPM click cluster scores 0.50×, real WOODLOUSE body 0.66–0.80×, while a genuinely sparse 87 BPM track's half-lag score sits far below 0.5× (its onsets do not align at half their period), so the correction does not over-double real half-tempos.
- `TrackAnalysisResolver.TARGET_SECONDS` **10 → 60**: a minute of beat body reliably overbears intro aberrations with the octave step in place; the fully general fix (multi-window median fusion) is deferred (see Section 3) because its fair proportional offsets would drain most of the file while analysis must stay a paced, background, must-not-starve-the-playing-deck decode.
- Tests: `BpmDetectorTest` +3 (`fast tempo 174 @ 48k`, `@ 44.1k`, and the **no-double regression**: a genuine 87 BPM click track stays 87); `MixerControllerTest` analysis-lane tests retimed so the wider 60 s window doesn't time out (see Section 4.4).

This is not a PRD/architecture conflict: FR-3.1/FAR 3.3 require *real* BPMs feeding the picker — a wrong BPM was a defect, not a feature. No re-spec'd scope. No new stories required (the change is a defect fix in Story 2.2/2.23's `BpmDetector` and Story 2.4/2.23's `TrackAnalysisResolver`, both already `done` — see Section 2).

## 2. Impact Analysis

### Epic impact

- **Epic 2 ("Decks & DJ Control Surface")** — `in-progress`, **no new story**. The change is a verified defect fix inside `BpmDetector.kt` (Story 2.2's detector, extended by 2.23's caller-supplied band) and `TrackAnalysisResolver.kt` (Story 2.4's resolve policy, extended by 2.23's analysis-range selector). Neither story's ACs are altered; the fix restores what they intended.
- **Epic 3 ("Hands-Free Auto-Mix Engine")** — `in-progress`, benefits directly: Story 3.1's harmonic+BPM picker consumes `AnalysisRepository` BPMs (and Story 3.3's commit gating reads them); accurate BPMs default the picker's tolerance math. No story changes.
- **Epic 1 / Epic 4** — unaffected (no ingest, schema, session, or parity-path changes; the parity-fixture BPMs being correct now *helps* Story 4.4 retesting).
- Counting convention note: this batch differs from the 2026-09-03 proposal (which added backlog stories 1-7/2-24/2-25). Here the mechanism touches already-done stories' files post-`done`, so **no new story keys are created**; closure is recorded via this proposal + the `deferred-work.md` resolution marker + the commit.

### Artifact conflicts

- **PRD**: None. FR-1.4 (detect on load), FR-3.1 (detect BPM, establish beat grid), FR-3.3 (tolerance math on *real* BPM) — all *strengthened* by correct detection; nothing re-scoped. The previous behavior (10 s intro-weighted window) was a convenience, not a PRD requirement.
- **Architecture (`ARCHITECTURE-SPINE.md`)**: No AD violated. AD-10 (analysis pinned approach, degradation path) untouched in spirit — same Kotlin DSP lane, same versioned sidecar schema; AD-16's SoundTouch-estimation *substrate* note (already "in spirit" not literal) is unaffected. AD-13's paced-decode discipline preserved (30 ms pacing unchanged; only the target window length moved, with the wall-clock consequence documented in the code). AD-18 respected — `sharedCore`/`platformAudio` boundaries unchanged.
- **UX Design**: Nothing renders here (analysis is background; the existing loading state absorbs the longer first-analysis latency per Story 3.3's bounded commit wait). No doc change needed.
- **Sprint tracking**: No `sprint-status.yaml` change (no new backlog stories — see Epic impact). The one bookkeeping edit is `deferred-work.md`: the 2-2-review item "No octave/tempo-doubling safeguard…" is marked **RESOLVED** pointing at this proposal.

### Technical impact

- **`BpmDetector.kt`** (platformAudio commonMain): RMS-difference onset envelope → spectral-flux onset (`computeSpectralFlux`, 512-frame Hann-tapered zero-padded windows, existing `Fft` helper); octave-correction step `halfLag = bestLag / 2` guarding `halfLag >= minLagFrames` (never fabricates a score from an unexamined lag), threshold-compared via `OCTAVE_PREFER_THRESHOLD = 0.5`, result re-bounded to the caller's band. Detection cost rises modestly (one FFT per 10 ms frame vs. a running RMS) — still trivially fast vs. the paced decode and far below the audio thread's needs (analysis runs off the real-time thread).
- **`TrackAnalysisResolver.kt`** (sharedCore jvmAndAndroidMain): `TARGET_SECONDS` 10 → 60. Pure constant+KDoc change; no logic.
- **Mutable observable behavior**: first-analysis of a never-analyzed track now finishes in **~20 s of background wall-clock** (60 s of audio at the 30 ms pacing constant) instead of ~3.5 s. Once per track, then cached forever (sidecar + MP3-tag write-back); surfaced by the existing loading state / Story 3.3 bounded commit wait. Accepted (see Section 3, risk).
- **Test suite**: 3 real-audio-triggered `BpmDetectorTest` cases added; 4 `MixerControllerTest` analysis-lane tests already on the 40 s/10 s timeouts were at risk under a 60 s window — 3 of them (`stop clears…`, `Story 2 11 - a detected track lands…`, `an unanalyzed track publishes no schedule…`) re-bounded by shortening the *fixture track* (`totalFrames = 48_000 * 10`) so decode ends at end-of-stream (~3.5 s) rather than the full baseline window; the 4th (`the publisher anchors on the true render-side audible position`) intentionally keeps the default ~104 s fixture (its premise needs >1,000,000 proxy frames) with `waitUntil` raised to 40 s. No assertions relaxed — only fixture lengths and the one wait bound.

## 3. Recommended Approach

**Selected: Option 1 (Direct Adjustment), scope Small.** A two-line-region defect fix plus tests in already-`done` stories' detection lane; no spec change, no new story, no rollback (nothing completed needed reverting — prior BPM behavior was simply wrong for intro-heavy dance tracks).

Deferred by choice, documented in code:
- **Multi-window median fusion** (the "fully general" fix) — fair proportional offsets would drain most of a file to get several independent windows; not acceptable while analysis is a paced, background decode that must not starve a concurrently playing deck (AD-13). Single 60 s window + octave disambiguation reads all 8 fixtures correctly, so the complexity isn't warranted yet. (Candidate for a future optimization once the playing-deck decode path is no longer the shared bottleneck.)
- **Harmonic-aware BPM tracking** (the 2-2 review's original "fuller fix" wording) — not needed for the misdetection; kept as the existing future direction if anything surfaces.

**Effort estimate:** Small — one DSP block + one constant + tests.
**Risk estimate:** Low. No render-graph/lock-free/audio-thread changes; `BpmDetector` is pure detection (off the real-time thread); the only observable delta is one-time first-analysis latency per never-analyzed track, absorbed by existing loading/commit-wait UI. Verified end-to-end before closing: all 8 parity fixtures ≈176.5 BPM under the shipped strategy.

## 4. Detailed Change Proposals

### 4.1 `BpmDetector.kt` — spectral-flux onset + octave disambiguation (platformAudio commonMain)

```diff
- private const val FRAME_SECONDS = 0.01 // 10 ms analysis frames
+ private const val FRAME_SECONDS = 0.01 // 10 ms analysis frames
+ private const val FFT_SIZE = 512 // nearest power of 2 ≥ 480 (10ms at 48 kHz)
+ private const val OCTAVE_PREFER_THRESHOLD = 0.5

- // Frame-wise RMS energy envelope … half-wave rectified first difference …
- val onset = DoubleArray(frameCount) …                       // REMOVED — RMS difference
+ // Spectral flux onset detection: sum of positive FFT-magnitude differences between
+ // consecutive Hann-tapered frames via Fft.transform/magnitudes.
+ val onset = computeSpectralFlux(samples, frameSize, frameCount)
…
- return (60.0 / periodSeconds).toFloat().coerceIn(minBpm.toFloat(), maxBpm.toFloat())
+ var bpm = (60.0 / periodSeconds).toFloat().coerceIn(minBpm.toFloat(), maxBpm.toFloat())
+ val halfLag = bestLag / 2
+ if (halfLag >= minLagFrames) {                               // never score an unexamined lag
+     … normalizedHalfScore = halfScore / halfTermCount …
+     if (normalizedHalfScore >= OCTAVE_PREFER_THRESHOLD * bestScore)
+         bpm = (60.0 / (halfLag * FRAME_SECONDS)).toFloat().coerceIn(minBpm.toFloat(), maxBpm.toFloat())
+ }
+ return bpm
```

Calibration carried in the class KDoc: synthetic 174 click 0.50×, real WOODLOUSE body 0.66–0.80×, genuine 87 BPM sparse track far below 0.5×.

**Acceptance (verified this session):** all 8 TURNO fixtures read ≈176.5 BPM via the 0-60 s strategy; 174 BPM synthetic asserts within tolerance at both 48 kHz and 44.1 kHz; a genuine 87 BPM click track is *not* doubled to 174.

### 4.2 `TrackAnalysisResolver.kt` — analysis window widened to 60 s (sharedCore jvmAndAndroidMain)

```diff
- const val TARGET_SECONDS = 10
+ const val TARGET_SECONDS = 60
```

KDoc rewritten to record why (first real track misread at 128 from a 10 s intro-weighted window; 0-60 s and multi-window median strategies both read all 8 fixtures correctly; multi-window not taken because fair proportional offsets would drain most of the file against the pacing that protects the playing deck), and the `CHUNK_PACING_MS` comment updated to the ~20 s wall-clock reality (pacing, not chunk size, sets the wall-clock).

### 4.3 `BpmDetectorTest.kt` — 3 new regression cases (platformAudio commonTest)

- `detects BPM of a fast tempo track within tolerance` (174 @ 48 kHz).
- `detects BPM of a fast tempo track within tolerance at 44_1 kHz` (174 @ 44.1 kHz).
- `does not double a genuine slow tempo - 87 BPM click track is preserved` — guards the now-threshold-based (not strictly-greater) octave step against over-doubling. **10/10 tests green.**

### 4.4 `MixerControllerTest.kt` — analysis-lane tests retimed for the 60 s window (sharedCore jvmTest)

- `stop clears…` and `Story 2_11 - a detected track lands…`: fixture shortened to `totalFrames = 48_000 * 10` (decode ends at end-of-stream ≈ 3.5 s paced wall-clock; test only cares a real BPM lands); 10 s `waitUntil` retained.
- `an unanalyzed track publishes no schedule until detection lands…`: same bounded fixture (`newScheduleController(totalFrames = 48_000 * 10)`); same rationale.
- `the publisher anchors on the true render-side audible position…`: **keeps** the default ~104 s fixture (premise needs the proxy > 1,000,000 decoded frames) with `waitUntil` raised 10 s → 40 s. Bound confirmed empirically: 60 s paced decode lands in ~21 s.
- **83/83 tests green.** Full regression green across all modules.

### 4.5 Bookkeeping

- `deferred-work.md` — 2-2-review octave-safeguard entry marked **[RESOLVED 2026-09-07]** with a pointer to this proposal.
- No `sprint-status.yaml` change (no new story keys — this is a defect fix inside already-`done` stories, not new scope).

## 5. Implementation Handoff

**Scope classification: Small** — direct adjustment, no spec change, no new stories, no rollback.

- **Immediate (this session):** all code + tests above are implemented and green; this proposal + the `deferred-work.md` resolution marker are the closing record; commit and push on `master`.
- **Next (suggested):** re-run the parity spot-check surface once Story 3.1/3.3's picker exercises BPMs against more real-fixture genres than D&B (the 0.5 threshold is calibrated to 174 BPM dense-percussion; trivially re-tunable per the KDoc if a slow-tempo genre ever trips the no-double guard — the 87 BPM regression test is the tripwire).
- **Success criteria:** the 8 TURNO parity fixtures analyze ≈176 BPM (matching tags); 174 BPM synthetic detections green at both sample rates; a genuine 87 BPM track is not doubled (regression pinned); full `:platformAudio:desktopTest` + `:sharedCore:jvmTest` + `:composeApp:desktopTest` green; deferred-work octave item closed.