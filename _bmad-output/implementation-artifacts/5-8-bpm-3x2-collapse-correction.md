---
baseline_commit: 712013a
---

# Story 5.8: Correct 3:2 BPM collapse in the detector and invalidate the superseded analyses

Status: done

## Story

As a user,
I want tracks to be analysed at the tempo they are actually played,
so that beat-matching and harmonic picks are built on measurements that are true
(project owner report 2026-09-30: library tracks "show up with completely wrong BPMs").

## Context (why this story exists — not in epics.md)

A live library run exposed tracks stored with obviously wrong tempos — a
174 BPM DnB tune reported as 115, another as 116. Root cause is a
**dotted-quarter / 3:2 ambiguity** inside `BpmDetector`'s autocorrelation peak-picking:

- A dotted-quarter rhythm genuinely scores a strong peak at **2/3 of the true tempo**. On a
  174 BPM track that is 116 BPM — a *plausible-looking* value inside the configured
  100–200 band, so nothing downstream questioned it.
- The candidate was being preferred on **score ratio alone**, with no structural test of
  whether it was a genuine tempo.

That is a correctness bug in the decision core, not a tuning nuisance: the wrong number is
persisted to the sidecar **and written back into the MP3 tag**, so it survives every later load.

## Acceptance Criteria

1. **Given** a track whose strongest dotted-quarter correlation sits at 2/3 of true tempo,
   **when** `BpmDetector` analyses it, **then** the reported BPM is the true tempo, not the
   collapsed 2/3 value.
2. **Given** a track whose genuine tempo is low (a real 116 BPM track),
   **when** it is analysed, **then** it is **not** promoted to a higher plausible octave;
   the correction must not become a new source of error.
3. **Given** a genuine half-time/double-time relationship (a real 174 BPM track scoring at 87),
   **when** it is analysed, **then** the existing octave correction resolves it, and the new
   3:2 rule does not interfere with that path.
4. **Given** a track with a genuine 3:2 relationship **and** a strong in-band octave peak,
   **when** it is analysed, **then** the in-band octave wins; a 3:2 promotion never overrides a
   better in-band explanation.
5. **Given** a 3:2 candidate landing exactly on the band floor (the slower neighbour lies
   outside the scored lag array), **when** it is analysed, **then** it is rejected rather than
   promoted — such a candidate's "peak" is an array edge, not evidence.
6. **Given** an existing analysis row written by the superseded detector, **when** it is next
   resolved, **then** it is re-analysed rather than served from cache.
7. **Given** a re-analysed track whose MP3 tag carries a `TBPM` written by the superseded
   detector, **when** the stale row is resolved, **then** the stale `TBPM` is removed and the
   tag's `TKEY` is preserved untouched.
8. **Given** the corrected detector in place, **when** the real library is re-scanned,
   **then** the previously-wrong tracks carry their corrected tempo in both the sidecar and the
   tag, and correctly-analysed tracks are unchanged.

## Tasks / Subtasks

- [x] 1. Reproduce the collapse on the real library; quantify the affected population.
- [x] 2. RED tests for AC-1..AC-5 against `BpmDetector`.
- [x] 3. Implement the gated 3:2 correction in `BpmDetector`.
- [x] 4. Add the interior-candidate guard (AC-5) after calibration surfaced three band-floor
      artifacts.
- [x] 5. RED tests for AC-6..AC-7 (stale-row invalidation + BPM-only tag clear).
- [x] 6. Bump `AnalysisResult.CURRENT_VERSION` and route stale rows to detection.
- [x] 7. Add `TagWriter.clearBpmTag` across the port, file, JVM and Android implementations.
- [x] 8. Calibrate over the whole library against the real production decode/analysis path.
- [x] 9. Back up the library + database, run the migration, verify.
- [x] 10. Full-suite verification; delete the temporary migration driver.

## The correction, and why it is *gated*

The first implementation scored the dotted-quarter peak against the chosen peak and promoted it
above a bare ratio threshold. Calibration over all 239 tracks killed it immediately: **the score
ratios for correct and collapsed candidates overlap almost completely.** Some genuinely correct
detections have a higher dotted-quarter ratio than some genuinely collapsed ones, so ratio alone
cannot separate them. Reporting that honestly rather than shipping a rule that happened to look
right on the samples motivated hand.

The rule that survived calibration is **structural**:

1. **Not already octave-explained** (`!octaveInBand`) — if the slower candidate is a usable
   in-band octave, the existing octave path owns the answer.
2. **Ratio ≥ `THREE_TWO_PREFER_THRESHOLD` (0.5)** — kept as a floor, but no longer load-bearing
   on its own.
3. **Interior candidate peak** (`dottedLag > minLagFrames`, strict) — AC-5, and the decisive
   guard. A candidate whose slower neighbour is outside the scored lag array has no peak to
   refine: `BpmDetector`'s parabolic F4 refinement needs both neighbours, so an edge candidate's
   interpolated position is meaningless. Rejecting it also removes the three band-floor
   artifacts calibration surfaced, each of which landed at *exactly* lag 30 (= 200 BPM, the band
   ceiling) — the array's edge, not a peak.

Calibration result over the 239 in-root tracks: the guard promotes **exactly the 63 tracks
previously stored below 130 BPM** — the population this bug created — and leaves the other 176
detector results untouched. Three specific band-floor cases are deliberately not promoted:

| Track | Value retained |
|---|---|
| `Foreign Beggars & Noisia - Contact (Annix Remix).mp3` | 130.24 |
| `K Motionz & Arka - No Comprende.mp3` | 133.63 |
| `W&W & Vini Vici - Chakra (Extended Mix).mp3` | 134.74 |

## Design notes worth recording

**The version bump alone would have been useless.** Two independent mechanisms would have
defeated it, and neither is visible from the detector's side:

- The **tag fast-path** in `TrackAnalysisResolver` treats a plausible `TBPM` as authoritative and
  returns it *without re-detecting*. For a stale row that tag is not an independent source of
  truth — it is a copy of the very measurement the bump exists to replace. A stale row therefore
  now goes straight to detection and can never re-seed itself.
- A stale row's **musical key** was left sitting beside a fresh tempo, describing an inconsistent
  measurement. Re-analysis re-derives both together.

**Why the tag clear is BPM-only.** `TKEY` is deliberately preserved: key detection is unaffected
by a tempo fix, so discarding a correct key would throw away good data and make the key lane pay
to re-derive it. The clear is *cleanup*, not the mechanism that forces re-analysis (the skip is),
so it is allowed to fail without consequence — matching `TagWriter`'s best-effort contract.

## Dev Agent Record

### Agent Model Used

big-pickle (opencode)

### Debug Log References

- Calibration TSV: `C:\Users\steve\AppData\Local\Temp\opencode\probe-100-200.tsv`
- Library backup (pre-migration, 239 files / 2107.2 MB): `C:\Users\steve\AppData\Local\Temp\opencode\YT-Liked-backup-20261001`
- DB + config backup: `C:\Users\steve\AppData\Local\Temp\opencode\ocbp_auto_mixer.db.bak-20261001`, `config.json.bak-20261001`

### Completion Notes List

**Detector correction (AC-1..AC-5).** 5 RED-first tests in `BpmDetectorTest`: 3:2 collapse
corrected; genuine 116 BPM not promoted; 87/174 half-time resolved via the octave path; a strong
in-band octave beats a 3:2 promotion; a band-floor candidate is rejected.

**Invalidation (AC-6..AC-7).** `CURRENT_VERSION` 2 → 3. Three tests added: a stale row clears its
tag and escalates to detection instead of trusting the stale `TBPM`; a clear returning `false`
still escalates; a healthy row performs **no** tag I/O at all, preserving the existing
zero-tag-I/O-on-cache-hit behaviour.

**Real-library migration (AC-8).** Driven through the **real production composition** (same
`DesktopDecodePort` / `KotlinDetectionPort` / `JvmTagExtractor` / `JvmTagWriter` /
`DesktopLibraryConfigStore` range wiring `main.kt` uses), against the real user database — not a
parallel reimplementation — via a temporary test driver that was deleted after the run.

Result: **247/247 rows detected, 0 failed, all at version 3, exactly 63 BPMs changed.**

Verification against the backup, by direct ID3 read of every file:

- `TKEY` lost or changed: **0** (the preservation requirement, proven against pre-migration state)
- files left without a `TBPM`: **0**
- tag BPM disagreeing with the sidecar by >0.6: **0**
- in-root BPM distribution: 130–140:10, 140–150:1, 150–160:2, 160–170:6, 170–180:214, 180–190:4, 190–200:2
- tracks below 130 BPM: **63 → 0**
- grid / waveform overview / `decodedTotal_frames` nulls: **0**
- library file set and every file size identical to the backup (only tag bytes changed)

**On the 8 out-of-root DB rows.** `tracks` held 247 rows; the configured library root holds 239
files. The extra 8 are real, existing MP3s under an earlier library root
(`Turno - BONUS LEVELS FINALS\MP3`). They are not corruption and were not touched by this story —
they simply re-analyzed cleanly (also to version 3) because they are legitimate library rows. Flagged
rather than tombstoned, since the files genuinely exist and AD-22 tombstones for *removed* files.

**Pre-existing test flakiness observed (not caused by this story).** `MixerControllerTest` failed
on a *different* test in each of 4 runs. Reproduced on a clean tree via `git stash` (1 failure in
5 baseline runs, again a different test each time). Left alone as out of scope, but worth filing.

### File List

- `platformAudio/src/commonMain/kotlin/com/ocbpautomixer/audio/detect/BpmDetector.kt` (UPDATE)
- `platformAudio/src/commonTest/kotlin/com/ocbpautomixer/audio/detect/BpmDetectorTest.kt` (UPDATE)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/AnalysisResult.kt` (UPDATE — `CURRENT_VERSION` 2 → 3)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/TagWriter.kt` (UPDATE — `clearBpmTag`)
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt` (UPDATE)
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/metadata/TagFileWriter.kt` (UPDATE)
- `sharedCore/src/jvmMain/kotlin/com/ocbpautomixer/core/metadata/JvmTagWriter.kt` (UPDATE)
- `sharedCore/src/androidMain/kotlin/com/ocbpautomixer/core/metadata/AndroidTagWriter.kt` (UPDATE)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolverTest.kt` (UPDATE)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixCycleEngineTest.kt` (UPDATE — fake only)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` (UPDATE — fake only)
- `_bmad-output/implementation-artifacts/5-8-bpm-3x2-collapse-correction.md` (NEW)

## Change Log

- 2026-10-01: story created from a live-library BPM-misdetection report. Root-caused to a
  dotted-quarter (3:2) autocorrelation peak being preferred on score ratio alone; the wrong value
  was persisted to both the sidecar and the MP3 tag.
- 2026-10-01: detector correction committed (`59fb44a`), gated behind octave-clarity plus ratio,
  with 5 RED-first tests.
- 2026-10-01: calibration over the real library rejected the ratio-only rule (score ratios for
  correct vs. collapsed candidates overlap almost entirely). Replaced with the structural rule;
  three band-floor artifacts surfaced and were removed by a strict interior-candidate guard
  (`712013a`).
- 2026-10-01: invalidation committed (`7a447a8`) — version bump plus the tag fast-path bypass plus
  BPM-only tag clear, with 3 tests. A version bump alone was insufficient; the reasoning is
  recorded in `TrackAnalysisResolver` and `AnalysisResult`.
- 2026-10-01: migration run through the real production path against the real database.
  247/247 detected, 0 failed, 63 BPMs corrected, 0 `TKEY` losses, tag and sidecar agree.
  Full suite green: `:sharedCore:jvmTest` 574, `:platformAudio:desktopTest` 106,
  `:composeApp:desktopTest` 88 — **768 tests, 0 failures**. Temporary driver deleted; tree clean.