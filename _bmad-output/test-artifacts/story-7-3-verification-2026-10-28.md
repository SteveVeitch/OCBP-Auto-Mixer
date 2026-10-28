# Story 7.3 verification — 2026-10-28

Measured-grid promotion + library warm-up. Baseline `6183098`.

## Desktop (JDK 17, Temurin 17.0.20)

| Suite | Result |
|---|---|
| `:sharedCore:jvmTest` (full) | run 1: 700 / 1 failed (pre-existing 7.1 prompt-bass-swap race, see below); run 2: 700 / 0 |
| `:platformAudio:desktopTest` (full) | 145 / 0 (incl. `StructurePromotionParityTest` 6/6, `StructureDegradationParityTest` 9/9) |
| `:composeApp:desktopTest` | 97 / 0 |
| Android compiles (sharedCore, platformAudio, composeApp) | green |

Pre-existing race: `MixerControllerTest` "Story 7_1 review - prompt bass swap…" (L2522) reads the
published snapshot as soon as the scheduled plan is recorded; the controller records the plan
(L2655) before publishing envelopes (L2666/2671). Not modified here; deferred.

## Negative controls

- Save-time activation guard bypassed → `activationDuringCaptureDiscards` FAILED (activated track
  promoted to `BeatGrid(48000, 24000)`); restored → PASS.
- Required-analysis counter check removed → `LibraryWarmUpControllerTest` FAILED (1 capture while
  required analysis in flight); restored → PASS. The end-to-end yield case alone could not detect
  this (the single FIFO worker already serialises), hence the direct test.

## Fold7 (`RFCY71NTX8Y`, SM-F966B, Android 17)

| Run | Result |
|---|---|
| `StructurePromotionParityInstrumentedTest` (+ `ocbpPromotionCost=1`) | 7 / 0 failed |
| `StructurePromotionParityInstrumentedTest` (final, cost opt-in off) | 6 pass, 1 skipped, 0 failed — 2026-10-28T23:21:51 |
| `StructureDegradationParityInstrumentedTest` (7.2 regression) | 9 / 0 — 2026-10-28T23:22:08 |

## Promotion cost on device (ENH NFR-C, AC-9)

Real `AndroidDecodePort` (MediaCodec) + `KotlinDetectionPort`, default `CHUNK_PACING_MS` = 50 ms,
synthetic 180 s 120 BPM 16-bit stereo 48 kHz WAV with a 2 s noise intro:

- elapsed **117.8 s** for 180 s of audio (pacing model ≈105 s → ≈12% decode/DSP overhead)
- outcome `Promoted`; committed grid `BeatGrid(96000, 24000)`, doc `MEASURED` — bar 1 at the true
  Downbeat after the intro, not file zero.

Limits: synthetic fixture, not a real MP3; policy suites use fake ports and make no claim about
physical audio/DAC timing.
