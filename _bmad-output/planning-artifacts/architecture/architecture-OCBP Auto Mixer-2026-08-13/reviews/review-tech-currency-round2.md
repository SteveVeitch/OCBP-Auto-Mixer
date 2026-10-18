# Tech-Currency / Reality-Check Review — Round 2 (AD-25 amendment)

- **Reviewer role:** Technology-currency & reality-check reviewer (Architecture Reviewer Gate)
- **Date:** 2026-10-17
- **Artifact reviewed:** `ARCHITECTURE-SPINE.md` (`status: final`, `updated: 2026-10-17`) — specifically the newly-added **AD-25 — Jog is an audible per-deck render-side rate-bend**, plus the `.memlog.md` note (line 66) recording the latent desktop producer-pacing bug.
- **Scope of this round:** AD-25 introduces **no new named technology** (it reuses SoundTouch 2.4.1, already pinned in the Stack table, and the two existing engines). So the review is narrowed to: (a) confirm the Stack table is unchanged/consistent and that **nothing new needs pinning**; (b) **reality-check AD-25's factual claims against the actual brownfield code**; (c) flag any version/fit concern.
- **Method:** Direct source inspection of the referenced brownfield files (`DesktopAudioEngine.kt`, `OboeEngine.cpp`, `AudioEnginePort.kt`, `DeckState.kt`, `MixerReducer.kt`), cross-check of the Stack table against `gradle/libs.versions.toml`, and a lightweight live web spot-check of the reused/adjacent technologies (the prior full web verification is `review-tech-currency.md`, 2026-08-13).

## Bearing of the amendment

AD-25 is a **design decision about code that does not exist yet** (a fractional consumer-side resampler at each deck's output stage). It therefore makes few *falsifiable claims about current code*; the claims it does make about the existing engines are the ones checked below. The two substantive existing-code claims are (1) that folding a bend into the committed tempo would "re-price the desktop producer's pacing clock" mid-stream, and (2) that a jog bends pitch whereas SoundTouch preserves it. Both are load-bearing for the "chosen over reusing SoundTouch tempo" rationale.

## Stack table — unchanged and consistent; nothing new to pin

AD-25 adds no library, framework, or version. It reuses **SoundTouch 2.4.1** (Stack row: `SoundTouch (time-stretch/pitch + BPM estimation) | 2.4.x (2.4.1)`) and the existing desktop/Oboe engines. **No new pin is required.**

The Stack table was cross-checked against the real build catalog `gradle/libs.versions.toml` and is consistent:

| Stack row | Spine pin | `libs.versions.toml` | Match |
| --- | --- | --- | --- |
| Kotlin | 2.4.10 | `kotlin = "2.4.10"` | ✅ |
| Compose Multiplatform | 1.11.1 | `composeMultiplatform = "1.11.1"` | ✅ |
| SQLDelight | 2.3.2 (minSdk 23) | `sqldelight = "2.3.2"`, `android-minSdk = "23"` | ✅ |
| kotlinx.serialization | 1.11.0 (+ lockstep note) | `kotlinxSerializationJson = "1.11.0"` | ✅ |
| Oboe | 1.10.0 | `oboe = "1.10.0"` | ✅ |
| SoundTouch | 2.4.x (2.4.1) | vendored native, 2.4.1 | ✅ |
| jaudiotagger | latest stable at build time | `jaudiotagger … 3.0.1` | ✅ (resolved) |
| JLayer | latest stable at build time | `jlayer … 1.0.1.4` | ✅ (resolved) |
| Android Media3 (AA) | latest stable at build time | `media = "1.7.0"` (`androidx.media:media`) | ⚠️ see INFO-5 |

Live web spot-check (2026-10-17):
- **SoundTouch** — latest stable is **still 2.4.1** (Codeberg `soundtouch/soundtouch`, version bump 2026-03-29; surina.net tarball list; distro packages 2.4.1). The Stack pin remains current, and it is the component AD-25 relies on. ✅
- **Kotlin** — current release is **2.4.21** (2026-10-08); the 2.4 line is still active (EoS Dec 2027). The pinned **2.4.10** (2026-07-14) has aged within the same minor line. Not AD-25 relevant.
- **Compose Multiplatform** — current stable is **1.12.2** (2026-10-15); 1.12.0 shipped 2026-08-25, i.e. *after* the spine was authored. Pinned **1.11.1** is now one minor behind. Not AD-25 relevant.

Neither aging observation is a defect: the Stack table's own preamble states it is a SEED "verified current at authoring; the code owns this once it exists," and this is a brownfield workspace where the catalog owns the pins. AD-25 perturbs none of them.

## AD-25 claim-by-claim reality check

| AD-25 claim | Code evidence | Verdict |
| --- | --- | --- |
| A mid-stream tempo change *re-prices the desktop producer's pacing clock* | `DesktopAudioEngine.stretchProducerStep` computes `inputOwedFrames = elapsedSec * SAMPLE_RATE * target + STRETCH_LOOKAHEAD_FRAMES`, then `allowed = (inputOwedFrames - stretchProducerConsumedInput)…` (`DesktopAudioEngine.kt:764-767`). `target` is the *current* `stretchTargetTempo`, re-set on **every** `publish()` (`:428`), while the anchor (`stretchProducerEngagedNanos`/`stretchProducerConsumedInput`) is reset **only on the rising edge** of engagement (`:430-435`). A non-identity→non-identity tempo change does not fire that edge, so the whole elapsed budget is re-priced at the new `target` → burst (rate up) or stall (rate down). | ✅ **Supported.** |
| `postStretchRing` exists | `val postStretchRing = DecodeRingBuffer(capacityFrames = POST_STRETCH_RING_CAPACITY_FRAMES)` (`DesktopAudioEngine.kt:201`). | ✅ **Exists.** |
| `routeThroughStretcher` exists and owns the ring read | `private fun routeThroughStretcher(source, tempo, target, maxFrames): Int` (`DesktopAudioEngine.kt:891`); drains `postStretchRing` in stretch mode, direct decode-ring read in identity mode, hands the read cursor via `writerReadingDecodeRing`. | ✅ **Exists.** |
| Oboe `stretchDeck` folds tempo via SoundTouch `setTempo` | `OboeEngine::stretchDeck` (`OboeEngine.cpp:435`) does `st.setTempo(tempo)` when `mAppliedTempo != tempo` (`:439-442`) before `putSamples`/`receiveSamples`. | ✅ **Supported.** |
| There is no producer pacing on Android | No `nanoTime`, no `…Engaged…`/owed-budget construct, no post-stretch ring, no separate producer thread anywhere under `platformAudio/src/androidMain`. SoundTouch runs synchronously inside `onAudioReady` via `stretchDeck` (`OboeEngine.cpp:548-550`). | ✅ **Supported.** |
| `RenderSnapshot` has `tempos` | `val tempos: Map<DeckId, Float> = emptyMap()` (`AudioEnginePort.kt:28`). | ✅ **Present.** |
| `RenderSnapshot` has **no existing per-deck bend field** (AD-25 adds one) | Fields are `testToneAmplitude`, `testToneFrequencyHz`, `schedule`, `tempos`, `envelopes`, `masterVolume`, `crossfaderGains`, `eqCoefficients` (`AudioEnginePort.kt:17-57`). No rate/bend multiplier field. | ✅ **Confirmed — AD-25 is additive.** |
| `jogPhaseOffset` remains the UI/phase-automation record | `val jogPhaseOffset: Float = 0f` (`DeckState.kt:45`); the only writer is `Command.DeckJogNudged` (`MixerReducer.kt:322`, `((jogPhaseOffset + delta) % 1f + 1f) % 1f`). | ✅ **Supported.** |
| A jog bends pitch while SoundTouch preserves it | SoundTouch is a pitch-preserving time-stretch (AD-16; upstream). Consistent. | ✅ **Supported.** |
| "absent = 1.0" render-only bend multiplier convention | Matches the existing "absent entry = identity" convention documented on every per-deck map in `RenderSnapshot` (`AudioEnginePort.kt:22-56`). | ✅ **Consistent.** |

**Memlog note (`.memlog.md:66`)** — the latent-bug characterization is also supported:
- "re-prices owed = elapsed × SAMPLE_RATE × target − consumed against the whole elapsed budget and either bursts or stalls the producer" — ✅ matches `DesktopAudioEngine.kt:764-767`.
- "Same bug class as the 2026-09-27 pause re-base hardening" — ✅ that fix is `setDecodedSourcePaused` re-anchoring `stretchProducerEngagedNanos`/`stretchProducerConsumedInput` on unpause (`DesktopAudioEngine.kt:522-523`); same class.

## Findings

### CRITICAL
(none)

### HIGH
(none)

### MEDIUM
(none)

### LOW

- **L1 — "Publish() re-bases … ONLY on the rising edge" is correct about `publish()`, but the pacing anchor has *two* re-base sites, and the follow-up fix story must cover both.** The anchor (`stretchProducerEngagedNanos` + `stretchProducerConsumedInput`) is re-based at `DesktopAudioEngine.kt:433` (publish rising edge) **and** at `DesktopAudioEngine.kt:522` (`setDecodedSourcePaused`, the 2026-09-27 freeze-hardening). The memlog note scopes its claim to `publish()` and separately names the pause re-base, so it is not wrong — but a future "fix the re-pricing" story must not assume `publish()` is the only re-base path (a pause/resume mid-transition re-anchors too). No spine edit needed; a note for the downstream fix story.
- **L2 — Version aging adjacent to (not caused by) AD-25.** Kotlin pinned 2.4.10 vs current 2.4.21 (same 2.4 line); Compose Multiplatform pinned 1.11.1 vs current stable 1.12.2. SoundTouch 2.4.1 **is still current** (the one component AD-25 reuses). The Stack preamble already delegates "current" to the code once the module exists, and `gradle/libs.versions.toml` owns the pins — so this is a re-verify-at-build reminder, not a finding against AD-25.

### INFO

- **INFO-3 — "≈1/8 beat per tap" is an unverified design magnitude.** It is an assertion about code not yet written; it is not a currency issue, but it needs a unit test (frames-integrated shift vs. beat period at the committed BPM) in the implementation story rather than standing as an untested number in the spine.
- **INFO-4 — "One DSP algorithm in sharedCore (desktop) ported to the Oboe callback" is loosely worded.** `sharedCore` is zero-platform (AD-18); the *desktop engine* lives in `platformAudio/src/desktopMain`. The phrase matches the real AD-18/EQ precedent (the shared `BiquadState` math lives in sharedCore, and the native apply loop is duplicated in `OboeEngine.cpp:402-411` mirroring it), so the intent is clear — but "(desktop)" mislocates the engine and could read as "sharedCore contains a desktop-only algorithm." Cosmetic.
- **INFO-5 — Pre-existing, out of AD-25 scope:** the Stack row "Android Media3 (AA media session) | latest stable at build time" is realized in the catalog as `androidx.media:media = "1.7.0"` (MediaSessionCompat), not Media3 (`androidx.media3`). This is unrelated to AD-25 and predates it; noting it only because it surfaced during the Stack consistency cross-check.

## Verdict

**PASS (with precision notes).** AD-25 introduces no new named technology, the Stack table is unchanged and consistent with the live `gradle/libs.versions.toml`, and every falsifiable claim AD-25 (and the memlog note) makes about the existing code is confirmed against source — the desktop producer does re-price its pacing budget on a mid-stream committed-tempo change, `postStretchRing`/`routeThroughStretcher` exist, Oboe folds tempo via SoundTouch `setTempo` with no Android producer pacing, and `RenderSnapshot` has `tempos` but no per-deck bend field (AD-25 is additive). The only carry-forward is precision: the pacing anchor has **two** re-base sites, not one — relevant to the deferred fix story, not to the spine. SoundTouch 2.4.1 remains the current stable; Kotlin/CMP pins have aged within/across minor lines but AD-25 depends on neither.
