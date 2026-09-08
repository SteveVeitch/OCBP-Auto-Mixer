---
title: "Sprint Change Proposal — Auto-DJ first cycle commits (60 s analysis bound + shared analysis lane) and natural end-of-stream clears the decoded source"
date: 2026-09-09
status: implemented
trigger: "Windows parity pass (post-`7b8056d`, clean DB + stripped tags): the app ingested files 1-4,6-8 (file 5 WOODLOUSE absent, transient), played track 1, then never mixed a second track; after track 1's natural end a permanent underrun storm (`+25-28` per 250 ms poll, growing past 556 and never stopping) began. Source-traced to three defects — MixCycleEngine's 10 s analysis-commit bound vs the ~35-40 s wall-clock pass; engine-kicked detection bypassing the dedicated MIN_PRIORITY analysis lane; and natural end-of-stream never tearing the dead deck down from the render graph. All claims verified against actual source and the test harness before drafting."
---

# Sprint Change Proposal — 2026-09-09

## 1. Issue Summary

Three distinct defects (approved via `handoff-2026-09-08-analysis-engine-fixes.md`, section 3):

**A. The engine's analysis commit never lands in its bound.** `MixCycleEngine.DEFAULT_ANALYSIS_COMMIT_WAIT_FRAMES = 10L * 48_000` — 10 s of master frames. A full 60 s-window analysis pass at `CHUNK_PACING_MS = 50` / `TARGET_SECONDS = 60` takes ~35-40 s wall-clock, so the first mix cycle abandoned every pending candidate (kick `detectAndPersist`, wait 10 s, abandon, next candidate…), hit the `Exhausted` floor, and set `AutoDjEngagedChanged(false)` terminally — the observed "never mixes a 2nd track". The back-to-back ~37 s tag writes in the failed run *were* abandoned cycle kicks finishing in the background; none ever won a commit.

**B. Engine-kicked detection bypassed the dedicated lane.** `MixCycleEngine.awaitAnalysis` launched `detectAndPersist` on `withContext(Dispatchers.IO)` — a shared normal-priority pool — while the `7b8056d` MIN_PRIORITY single-thread lane (`ANALYSIS_DISPATCHER`, then `private` to `MixerController`'s companion) covered only the `onTrackTap` direct path. Engine analyses competed at parity and (under the old 10 s bound) several ran concurrently — exactly the class of behavior the lane was built to end.

**C. Natural end-of-stream never un-engages the deck.** `Deck.decodeAheadLoop` closes the decoder and sets `STOPPED`/`decoder = null` at EOS (`Deck.kt` ~`:272-278`, `isAtEndOfStream` `:244`); nothing calls `audioEnginePort.clearDecodedTrackSource` on that path (only a user stop via `completeStopDeckCore` and the engine's post-commit load paths do). The render graph kept the dead deck `usingDecodedTrackSource = true`, read the empty ring every 10 ms chunk, found it dry, and counted **one underrun per chunk ≈ 100-110/s** — the observed permanent storm, with a dead engaged-silent deck. It never stopped because EOS is only observable by the transport-sync loop, and with the engine exhausted there was no load to clear it.

Nuance the fix had to respect: at EOS the decode-ahead ring can still hold ~2-3 s of audio the writer hasn't consumed (decode-ahead runs ahead of audible), so clearing at the EOS edge truncates the audible tail; and it must never blanket-clear on `STOPPED` (an armed held deck is STOPPED with an intentional decoded source).

## 2. Impact Analysis

### Epic impact

- **Epic 2 ("Decks & DJ Control Surface")** — `in-progress`, **no new story**. `MixerController.kt` transport-sync loop and deck-transport behavior (Story 2.3/2.5/2.9), `TrackAnalysisResolver` / analysis lane (Story 2.4) are already-`done` files; the change restores what their ACs intended (AD-13 underrun discipline, no engaged-silent dead deck). No ACs altered.
- **Epic 3 ("Hands-Free Auto-Mix Engine")** — `in-progress`, benefits directly: Story 3.3's bounded commit wait now actually admits the first cycle's analysis, so Story 3.5's continuous loop can start from a cold library. No story changes.
- **Epic 1 / Epic 4** — unaffected.

### Artifact conflicts

- **PRD**: None. FR-3.3 (commit gating) / FR-4.1 (continuous auto-DJ) are strengthened; nothing re-scoped.
- **Architecture (`ARCHITECTURE-SPINE.md`)**: No AD violated. AD-8 (commit requires analysis + bounded wait) is the intent being fixed; AD-13 (never starve the writer; underrun = silence while clock advances) is served by Fix B and is the discipline Fix C's teardown restores; AD-14/AD-18 untouched.
- **UX Design**: Nothing renders here; the existing loading state already absorbs first-analysis latency (now bounded at a full pass rather than abandoned).
- **Sprint tracking**: No `sprint-status.yaml` change (no new story keys). Closure recorded via this proposal + the commit.

### Technical impact

- **`MixCycleEngine.kt`** (sharedCore jvmAndAndroidMain): `DEFAULT_ANALYSIS_COMMIT_WAIT_FRAMES` `10L * 48_000` → `60L * 48_000` (2,880,000 frames, sized for one full pass + margin); replenishing-wait + stalled-poll liveness guard unchanged. `awaitAnalysis`'s detection arm now runs on the shared `ANALYSIS_DISPATCHER` lane (fast tag arm stays on `Dispatchers.IO`).
- **`MixerController.kt`** (sharedCore jvmAndAndroidMain): `ANALYSIS_DISPATCHER` hoisted from the `private` controller companion to a module-level `internal` declaration (same package `com.ocbpautomixer.core.core`), same daemon `"ocbp-analysis"` thread + `Thread.MIN_PRIORITY` + structured cancellation semantics. The transport-sync loop now performs per-deck **natural-EOS teardown**: when `isAtEndOfStream` reads true **and** `audiblePositionFrames(deckId)` is unchanged across two consecutive sync ticks (tail drained), call `clearDecodedTrackSource(deckId)` — edge-triggered exactly once per natural-end episode, re-armed on re-load, never blanket-cleared on `STOPPED`. Shared jvmAndAndroidMain covers the Oboe engine too.
- **Mutable observable behavior**: first mix cycle from a cold library now commits its top pending candidate once the (already-cached-after-first-time) analysis lands, so track 2 actually mixes in; a deck reaching its audible end is torn down → no engaged-silent deck → no permanent underrun storm. Android inherits all three changes (same module).
- **Test suite** (see §4.3): three pre-existing test flake sites made deterministic on the shared single lane; two new regression tests added for Fix C.

## 3. Recommended Approach

**Selected: the approved three-fix package (handoff §3), scope Small.** Direct adjustments; no spec change, no new story, no rollback.

### 3.1 Why 60 s for the commit bound

The bound is exactly the artifact it must admit: a full 60 s-window pass at 50 ms pacing (~35-40 s wall-clock). 60 s of *master frames* (the clock only advances while audio output runs) is one full pass plus margin; the stalled-poll liveness guard remains the escape when the master clock freezes mid-wait. This is the sole semantic change to MixCycleEngine's bounded wait.

### 3.2 Why one shared lane for both detection callers

The `7b8056d` fix established the single MIN_PRIORITY daemon lane for the direct (tapped-deck) path. Routing the engine's `awaitAnalysis` detection through the same lane restores its original intent end-to-end: **all** analysis decode competes at MIN_PRIORITY against the writer, never at parity. The fast tag/sidecar arms remain on the IO pool (they never decode audio). Structured cancellation is unchanged (the `launch` child at the dispatch site still cancels on track-switch/stop/cycle-abandon); the daemon needs no teardown.

### 3.3 Why teardown in the transport-sync loop, and why edge-triggered

EOS is only observable by the transport-sync loop; it is the sole observer that can own the teardown without a new code path. Clearing must wait for the audible tail to drain — the decode-ahead ring holds ~2-3 s the writer hasn't consumed, and the audible position keeps advancing while it drains — so the loop clears only once `isAtEndOfStream` shows true **and** two consecutive sync ticks read an unchanged audible position (plateau ⇒ tail drained). One-shot per episode: a `cleared` latch re-arms on the next observed not-at-end-of-stream load. STOPPED-with-a-source (an armed held deck) reads `isAtEndOfStream` false (`decoder != null`), so it can never be blanket-cleared. In a healthy transition the outgoing deck is engine-stopped *before* natural EOS; when a deck does reach its audible end before an armed transition completes, `awaitAudibleBoundary`'s stalled-poll escape (~3 s) already handles the frozen position, so the clear does not break an armed transition.

### 3.4 Test determinism on the shared lane (implemented and verified)

Hoisting the single lane plus routing engine detection through it exposed three flakes in the suite, all from genuine fuller-window detection being serialized on the one lane:

- **`MixCycleEngineTest` — "…commits once detection lands"** (Story 3.3's bounded-wait happy path): ran a real 60 s-window pass (~35-40 s) under `withTimeout(60_000)` — knife-edge once engine detection began sharing the lane with the controller's own detectative consumer. The fixture's fake stream is now short (`totalFrames` parameter added, default unchanged at 5,000,000; test passes `48_000 * 4`) so detection lands in well under a second; the test's *semantics* (Loading surfaced → bounded wait → commit once detection lands) are unchanged and deterministic. The watched bounded-wait/exhaustion tests (`:389`/`:422`) stayed green untouched. Production's 60 s bound is sized for the real window and unchanged.
- **`MixerControllerTest` — "the publisher anchors on the true render-side audible position"**: full 60 s-window detection under the 60 s `waitUntil` flaked once. Fixture stream narrowed to 1.2 M frames (~25 s): still >1 M so the decode-ahead-proxy premise check holds, boundaries still anchor at 32,000, and the paced pass now lands in ~12-15 s with comfortable margin. Intent (audible anchor, never the proxy) unchanged.
- **New Fix-C regression tests**: the natural-EOS test's re-arm phase races the 200 ms sync-tick cadence (the re-loaded deck's PLAYING state lasts only milliseconds before the drain fires EOS). Both phases now hold the deck PLAYING past a tick so the latch deterministically re-arms; the armed-STOPPED deck test is unaffected.

## 4. Detailed Change Proposals

### 4.1 `MixerController.kt` — hoist `ANALYSIS_DISPATCHER` to module-level internal (sharedCore jvmAndAndroidMain)

```diff
- // in MixerController's private companion:
- val ANALYSIS_DISPATCHER: CoroutineDispatcher by lazy { ... }
```
```diff
+ // module-level internal in package com.ocbpautomixer.core.core:
+internal val ANALYSIS_DISPATCHER: CoroutineDispatcher by lazy {
+    Executors.newSingleThreadExecutor { r ->
+        Thread(r, "ocbp-analysis").apply {
+            isDaemon = true
+            priority = Thread.MIN_PRIORITY
+        }
+    }.asCoroutineDispatcher()
+}
```

Same KDoc mechanism, retention decision (one module-level daemon, never torn down), priorities, and structured-cancellation semantics as the 2026-09-08 change. The engine class is in the same package, so no cross-package churn.

### 4.2 `MixCycleEngine.kt` — 60 s bound + lane routing (sharedCore jvmAndAndroidMain)

```diff
- DEFAULT_ANALYSIS_COMMIT_WAIT_FRAMES = 10L * 48_000
+ DEFAULT_ANALYSIS_COMMIT_WAIT_FRAMES = 60L * 48_000
```
```diff
   val detectionJob = scope.launch {
-     withContext(Dispatchers.IO) { runCatching { trackAnalysisResolver.detectAndPersist(trackId, source) } }
+     // sprint-change 2026-09-09: route through the shared module-level ANALYSIS_DISPATCHER lane
+     // (dedicated Thread.MIN_PRIORITY daemon), never Dispatchers.IO — engine-kicked analysis must
+     // not compete at parity with the real-time writer the way the onTrackTap path did before
+     // sprint-change 2026-09-08.
+     withContext(ANALYSIS_DISPATCHER) { runCatching { trackAnalysisResolver.detectAndPersist(trackId, source) } }
   }
```

The fast tag/sidecar arm (`:321`) stays on `Dispatchers.IO` (it never decodes audio); the replenishing wait, frame-clock deadline, and stalled-poll liveness guard are unchanged.

### 4.3 `MixerController.kt` — natural-EOS teardown in the transport-sync loop (sharedCore jvmAndAndroidMain)

A module-level per-deck latch tracks the two-tick audible plateau:

```kotlin
internal class NaturalEndOfStreamTracker {
    var audibleAtPreviousTick: Long? = null
    var cleared = false
}
```

- In the sync loop, after each `DeckTransportSynced` dispatch and only when `deck.isAtEndOfStream`: read `audioEnginePort.audiblePositionFrames(deckId)`; if `audibleAtPreviousTick != null && audibleAtPreviousTick == current`, call `audioEnginePort.clearDecodedTrackSource(deckId)` and set `cleared = true` (**edge-triggered, once per episode**); otherwise record `current` as `audibleAtPreviousTick`. When `!isAtEndOfStream` (a fresh load, or a normal stop with a source held), reset the latch (re-arm).
- `cleared` gates the clear so an already-cleared dead deck (empty ring, position frozen at 0) fires at most once — idle-STOPPED-empty states never double-clear.
- Never clear a STOPPED deck with a source: `isAtEndOfStream` is false there by construction (`decoder != null`), so the sweep cannot blanket-clear an armed held deck.

Also added (same file): a `sweepNaturalEndOfStream(deckId, deck)` helper invoked per deck per loop tick, sharing the loop's `Dispatchers.Default` cadence (never the main thread, never the audio callback).

### 4.4 Tests (sharedCore jvmTest)

- `MixerControllerTest.kt`:
  - **New** `natural end-of-stream clears the decoded source only once the audible tail drains - edge-triggered, re-arms on re-load (sprint-change 2026-09-09)` — DrainGate-controlled; verifies no clear while audible advances across the EOS edge, exactly one clear on the two-tick plateau, deck un-engaged from the render graph, and a second natural end clears again after a re-load.
  - **New** `a STOPPED armed deck with a decoded source is never blanket-cleared by the natural-EOS sweep (sprint-change 2026-09-09)` — a held armed deck (STOPPED, decoder present) earns zero extra clears over transport-sync ticks.
  - Publisher audible-anchor test: fixture `totalFrames` 1,200,000 (~25 s window) for deterministic landing on the shared lane (premise checks unchanged).
- `MixCycleEngineTest.kt`:
  - `Fixture` gains a `totalFrames` parameter (default 5,000,000, unchanged); the "…commits once detection lands" test passes a short stream for deterministic landing. Bounded-wait/exhaustion tests untouched.

### 4.5 Verification & bookkeeping

- Regression (all green): `:sharedCore:jvmTest` **437 tests, 0 failures**; `:platformAudio:desktopTest` **81, 0**; `:composeApp:desktopTest` **36, 0**. Watched tests — `MixCycleEngineTest` bounded-wait/exhaustion (`:389`/`:422`) and `MixerControllerTest` transport-sync/stop-path tests — green.
- Distributable rebuilt (`:composeApp:createDistributable`) and launched under the operator's JDK 21 (`C:\Users\steve\AppData\Local\ocbp-tools\jdk-21.0.12+8`) from the cfg classpath (the jpackage `composeApp.exe` image lacks `java.sql`; the jar-under-JDK-21 launch path matches the operator's own and works): window opens clean, no crash, clean shutdown.
- **WOODLOUSE (file 5) ingest resolved**: the live DB now carries all 8/8 TURNO tracks indexed (including `5. TURNO - WOODLOUSE`) with 8 analysis rows cached — the transient absence from the failed run's ingest listing is not reproduced and the current DB indexes it.
- **Manual pass (operator, part of the story): pending** — launch the rebuilt jar, tap track 1, confirm (a) the first mix cycle commits and the 2nd track mixes in (~within a track length), (b) after a deck's natural end there is NO sustained `underrun count is now …` storm, and (c) subsequent transitions alternate. The persisted pool state from the failed run is exhausted (`engaged=false`), so this final demonstration is a hands-on tap-driven pass rather than an autonomous restore — expected and harmless for the fix's verification.
- No `sprint-status.yaml` change; no new story keys; no `deferred-work.md` edits; prior untracked session logs left untouched. This is the closing record.

## 5. Implementation Handoff

**Scope classification: Small** — direct adjustments, no spec change, no new stories, no rollback.

- **Immediate (this session):** all three fixes + the test hygiene above are implemented; `:sharedCore:jvmTest` + `:platformAudio:desktopTest` + `:composeApp:desktopTest` green; this proposal is the closing record; commit and push on `master`.
- **Next (operator):** the Windows quick-path manual pass (tap track 1 on the rebuilt jar; observe the 1→2 mix, no post-EOS storm, alternating transitions), then mark the plan's manual-evidence line recorded/closed. Optional full-scratch pass: delete `C:\Users\steve\.ocbp_auto_mixer\ocbp_auto_mixer.db`, re-strip tags (`C:\Users\steve\AppData\Local\Temp\opencode\strip_tags.py` via `uv run --no-project python`), relaunch. No code change anticipated; any residual (e.g. the WOODLOUSE ingest anomaly reappearing on a true fresh ingest) would be re-scheduled as its own fix.
- **Success criteria:** automated regression green (437/81/36); first mix cycle commits and track 2 mixes in on Windows; zero sustained underrun counts after a deck's natural end; no engaged-silent dead deck left in the render graph; no blanket-clear of an armed held deck.

---

# Addendum — 2026-09-09 (post-implementation): underrun-storm root cause fully cleared

The §4.5 manual pass became the forcing function for a second, deeper wave of fixes. The first ended the EOS-army, but live telemetry under the rebuilt producer showed the storm was not fully gone — it had two distinct remaining sources. Both are now fixed and **live-verified to zero underruns through repeated deck holds** (see §6.4).

## 6. Issue Summary (second wave)

**D. Decode-ahead produced on the real-time writer thread.** The original `DesktopAudioEngine` ran `stretchProducerPass` (SoundTouch JNI `processSamples` + `receiveSamples`) inline from the `ocbp-desktop-audio-writer` thread. Telemetry showed `avgMs=10.00 maxMs=29-35` (the writer is healthy at real-time cadence), yet the storm persisted — every chunk read a **deck-level dry** (`lastChunkRingDry`), never the line heuristic. The `maxMs` spikes (2-3× the 10 ms chunk budget) are the JNI stretch prologue running on the writer, and a single 30 ms writer tick starves the per-deck ring read → deck-level underruns.

**E. The auto-DJ's deferred-start (held) candidate underran for the entire hold.** `MixCycleEngine`'s commit paths (`forceTrackId` block and the normal ranked path) called `useDecodedTrackSource(freedDeckId)` but only set `setDecodedSourcePaused(freedDeckId, false)` inside `if (autoplay)`. With `autoplay = false` (deferred start — the committed candidate is held STOPPED until `startHeldDeck` at the bar boundary), the deck was engine-engaged-but-**not** engine-paused: `using=true, paused=false`, decode ring empty (the deck never plays during the hold, so `decodeAheadLoop` IDLEs and never fills it). The writer read the empty ring as an active source → **one underrun every 10 ms chunk for the whole hold** (~a bar). Live state at storm: `d2grown=0 d2using=true d2pause=false` — the exact phantom.

Both were invisible to §4.3's EOS sweep (Fix C): the held deck's `isAtEndOfStream` is false (`decoder != null`), so the sweep correctly skips it — the engine-pause contract was simply never delivered for the deferred-start case.

## 7. Impact Analysis (second wave)

- **Epic 2 / Epic 3** — no new story; fixes restore AD-13/AD-14 discipline (stretch never on the real-time writer) and AD-21's "per-deck gain owns the transition envelope; the crossfader is never automation-driven" (the held deck must be rendered silent, not dry-read).
- **Architecture** — No AD violated. The producer redesign is the AD-13/AD-14-required separation of decode/stretch from the writer; the hold-fix is a true-state (`decodedSourcePaused`) contract completion.
- **Sprint tracking** — no `sprint-status.yaml` change (no new story keys); closure via this addendum + the commit.

## 8. Detailed Change Proposals (second wave)

### 8.1 `DesktopAudioEngine.kt` — producer redesign (stretch off the writer thread)

- Per-deck SPSC `postStretchRing`; a single `ocbp-desktop-stretch-producer` daemon thread is the **only** `SoundTouchPort` caller. The writer drains the **pre-stretched** post-stretch ring only; `writerReadingDecodeRing` volatile hands the decode cursor; `stretchProducerDecodeStarvation` latches until refill; retire defers while `stretchProducerInFlight`.
- **Pacing fix**: the producer consumes `elapsed × SAMPLE_RATE × tempo + STRETCH_LOOKAHEAD_FRAMES` (real-time rate + 4800-frame lookahead), and `stretchProducerPass()` returns false when nothing was consumed (loop sleeps) — verified to end the writer-thread JNI spikes while keeping the post-stretch ring fed (`d2post` drains/refills 1296..4416).
- Constants: `STRETCH_SCRATCH_FRAMES=1920`, `STRETCH_INPUT_CHUNK_FRAMES=2400`, `STRETCH_LOOKAHEAD_FRAMES=4800`, `POST_STRETCH_RING_CAPACITY_FRAMES=48000`, `STRETCH_PRODUCER_IDLE_SLEEP_MS=2`.
- Test seams: `postStretchRingFramesForTest`, `decodeRingFramesForTest`, `yieldDecodeRingForTest`, `stretchProducerStep(deckId)` (returns Boolean), `stretchProducerPass()` (returns Boolean).

### 8.2 `MixCycleEngine.kt` — held (deferred-start) candidate is engine-paused during the hold

Both commit blocks (force-track `:168` and ranked `:247`): when `autoplay = false`, after `useDecodedTrackSource` call `audioEnginePort.setDecodedSourcePaused(freedDeckId, true)`. `startHeldDeck` already unpauses at the bar boundary (`setDecodedSourcePaused(false)` + `deck.play()`), so the pause/unpause pairing is symmetric across the hold. A paused deck is skipped by the writer's `mixDeckChunk` → zero underruns while held.

### 8.3 Tests

- `DesktopAudioEngineTest.kt`: rewritten around the producer seams; new pacing + cursor-handoff regression tests (85 desktop tests green).
- `MixCycleEngineTest.kt`: the `autoplay=false` engine-call sequence now asserts the added `setDecodedSourcePaused(DECK_2, true)` hold-pause (was `[clear, use]`, now `[clear, use, pause=true]`). All sharedCore jvmTest green.
- **Engine-side regression guard (deck-hold path)**: covered by the updated `autoplay=false` sequence test — a future regression that drops the hold-pause fails the engine-call assertion.

### 8.4 Verification (second wave)

- **Live (operator, completed this session)**: rebuilt distributable launched under JDK 21; diag output shows `deckUr` frozen at **2** (the 2 are startup-transient, not a storm) across **>4 minutes of continuous auto-DJ**, through the exact state that was the storm before the fix — Deck 2 held silent (`d2using=true d2pause=true d2eng=true d2grown=0`) while a stretch-armed transition waits at its bar boundary. `delta=0` over a 60 s window through deck holds. Both decks full (`grown=143999`) during active mixing; `lineUr=0` throughout.
- **Root-cause confirmed by live capture**: pre-fix the identical hold state read `d2pause=false` → storm; post-fix `d2pause=true` → zero new underruns.
- **Tests**: `:sharedCore:jvmTest` (incl. `MixCycleEngineTest` 13) and `:platformAudio:desktopTest` (85) green. `:composeApp:check` still fails only on the pre-existing `lintDebug` `MissingIntentFilterForMediaSearch` (Android manifest lint, untouched by this work — aligns with AGENTS.md's deferred-Android-tooling note).

## 9. Closing

Second-wave scope classification: **Small** — direct adjustments, no spec change, no new story. §4's three fixes + this addendum's two fixes together constitute the complete underrun-storm remedy, verified to zero sustained underruns under live auto-DJ with both decks alternately stretching and holding. Commit and push on `master`.