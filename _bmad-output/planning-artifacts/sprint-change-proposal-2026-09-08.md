---
title: "Sprint Change Proposal — Analysis decode no longer starves the real-time writer: dedicated MIN_PRIORITY worker thread + 50 ms chunk pacing"
date: 2026-09-08
status: approved
trigger: "Windows parity pass surfaced sustained `[DesktopAudioEngine] underrun count is now N (+25-28)` every 250 ms poll, only during post-transition load/analyze phases, and mixes no longer beat-matched (off-beat transition starts). Source-traced to the 60 s analysis window (2026-09-07 fix) running on shared Dispatchers.IO at normal thread priority while the real-time writer / Deck decode-ahead also run at normal priority. Every claim below verified against actual source and the test harness before drafting — none assumed. One handoff prediction was corrected during implementation (see 3.2) and is recorded here for honesty."
---

# Sprint Change Proposal — 2026-09-08

## 1. Issue Summary

`TrackAnalysisResolver.TARGET_SECONDS = 60` (BPM-misdetection fix, `8ff90bf`) raised the per-never-analyzed-track decode to **703 chunks × `CHUNK_PACING_MS = 30` ≈ 21 s wall-clock**. That decode runs in `detectAndPersist`, launched by `MixerController` from `withContext(Dispatchers.IO)` — a shared pool at **normal thread priority**, competing at parity with the real-time Windows writer thread and the per-deck `Deck` decode-ahead threads on the same JVM. The sink drained; `DesktopAudioEngine.kt:825-827`'s AD-13 underrun diagnostic counted sustained +25-28 per poll (`:792-808`) *only while a freed, freshly-loaded deck was being analyzed*, stopping during mixes and resuming on the next load.

The beat-match degradation follows from AD-13's underrun policy itself (emit silence **while the master clock keeps advancing** — no replan, no hold): dropped audio makes deck A's *audible* content silently skip ahead of the clock's frame timeline, so its audible beat grid drifts ahead of the frame-position targets (`BarPhaseMath` + SoundTouch stretch, Story 3.2/3.4) the incoming deck is locked to — the next transition starts off-beat against what deck A actually sounds like. Not a BPM/grid accuracy issue: all 8 flavour-fixture tracks analyze to ≈176.5 BPM (tags stripped, DBs cleared).

Fix (all delivered and green this session):

- **`MixerController.kt`** — `detectAndPersist` no longer runs on `Dispatchers.IO`. A module-level `ANALYSIS_DISPATCHER` (a lazy singleton `ExecutorCoroutineDispatcher` backed by a **single daemon thread `"ocbp-analysis"` at `Thread.MIN_PRIORITY`**) now carries the decode. Structured cancellation is preserved (the `launch` child semantics at the dispatch site still cancel in-flight analysis on track-switch/stop); the daemon needs no teardown, so neither the controller lifecycle nor the 83-test `MixerControllerTest` harness leaks threads (handoff's decision (c)).
- **`TrackAnalysisResolver.kt`** — `CHUNK_PACING_MS` **30 → 50**: a 60 s pass becomes ≈ 35-40 s of *background* wall-clock (once per track, cached forever via sidecar + tag write-back). `TARGET_SECONDS` stays 60. KDoc re-quoted to the new reality, attributed to desktop writer protection, with the Android emulator tuning history retained.

This is not a PRD/architecture conflict: AD-13 requires the callback be fed by a writer that is never starved by background work, and FR-3.4 requires mixes that land on the grid. A wrong scheduling of background analysis was a defect, not a feature. No re-spec'd scope. No new stories (defect fix inside already-`done` stories 2-4/2-23's analysis lane and its dispatch site — see §2).

## 2. Impact Analysis

### Epic impact

- **Epic 2 ("Decks & DJ Control Surface")** — `in-progress`, **no new story**. `TrackAnalysisResolver.kt` (Story 2.4's resolve policy) and the `MixerController` dispatch/validation site (Story 2.4/2.5) are already-`done` files; the change restores what their ACs intended (AD-13 pacing discipline, ND-player load without competing for the audio thread). No ACs altered.
- **Epic 3 ("Hands-Free Auto-Mix Engine")** — `in-progress`, benefits directly: the off-beat mix symptom was a mechanism Story 3.2/3.4 depends on (audible-grid ↔ frame-clock alignment). No story changes.
- **Epic 1 / Epic 4** — unaffected (no ingest, schema, session, or parity-path changes).

### Artifact conflicts

- **PRD**: None. FR-2.5/FR-3.2/FR-3.4 all strengthened by a writer that is not starved by analysis; nothing re-scoped (the previous scheduling was a convenience of the shared IO pool, not a requirement).
- **Architecture (`ARCHITECTURE-SPINE.md`)**: No AD violated. AD-13's *never starve* discipline is the intent being restored; AD-14 (control flows via ring buffer / atomic snapshot) untouched; AD-18 boundaries unchanged. The existing AD-13 underrun watcher is retained as diagnostic evidence (its spam being near-zero again is a success criterion, not a reason to remove it — §3.3 of the handoff, deliberately not folded in).
- **UX Design**: Nothing renders here; the existing loading state and Story 3.3's bounded commit wait already absorb first-analysis latency (now ~35-40 s instead of ~21 s — accepted, same as the 2026-09-07 widening was).
- **Sprint tracking**: No `sprint-status.yaml` change (no new story keys). Closure recorded via this proposal + the commit.

### Technical impact

- **`MixerController.kt`** (sharedCore jvmAndAndroidMain): `withContext(Dispatchers.IO)` → `withContext(ANALYSIS_DISPATCHER)` at the `NeedsDetection` arm; module-level lazy single-thread executor, daemon `"ocbp-analysis"`, `Thread.MIN_PRIORITY`. KDoc records the mechanism, retention reason, and the Android thread-scheduler note.
- **`TrackAnalysisResolver.kt`** (sharedCore jvmAndAndroidMain): `CHUNK_PACING_MS` 30 → 50, constant + KDoc only. `TARGET_SECONDS` unchanged.
- **Mutable observable behavior**: one-time first-analysis latency per never-analyzed track rises ~21 s → ~35-40 s background wall-clock; writer/analysis resource contention drops to ~zero; expected underrun counts during load phases → ~0. Android inherits the pace (same module).
- **Test suite** (the interesting part — see §4.3): two classes touched. The handoff projected only the 40 s audible-anchor bound as at risk; the actual deterministic failure mode was different and is documented in §3.2.

## 3. Recommended Approach

**Selected: Option 1 (Direct Adjustment), scope Small.** A dispatch-site redirect + one pacing constant + tests. No spec change, no new story, no rollback.

### 3.1 Why the dedicated thread, not the IO pool

The handoff's own analysis stands: a *flag-free* priority drop via a wrapping context cannot reliably set priority on shared pool threads; the honest way to get `Thread.MIN_PRIORITY` for background detection is a dedicated thread. On JVM-desktop this drops the OS priority class immediately; on Android ART from API 26 on, so far as ART's scheduler maps it, the lower priority yields the same intent — and the Android path inherits the same dispatch site unchanged.

### 3.2 Correction to the handoff's test projection (implemented and verified)

The handoff anticipated only the 40 s audible-anchor bound as the unit-test risk. Running under the new dispatcher, **four** `MixerControllerTest` cases failed — and **not** because of MIN_PRIORITY starvation: a module-level *single* analysis lane serializes every detection in the 83-test class, and several tests tap the default **untagged 5,000,000-frame fixture** while never waiting for BPM (transport, timer-cancel, polling-proxy, and the three two-deck routing tests). Each such tap abandons a **~35.6 s full-window analysis on the shared lane** (verified by instrumented runs: only 3 detection starts in the whole class, two full 2.88 M-frame passes completing at 35.6 s each), so every later test that *does* wait for the lane times out behind the backlog. Pre-change this was invisible because the shared `Dispatchers.IO` pool had many threads — abandoned analyses simply ran elsewhere.

Remedy (test-only, no production semantics touched):
- **Tagged the abandoners.** Seven decay sites that never consume BPM/grid now use `tagAnalyzedExtractor()` so no detection enqueues (transport round-trip, timer-cancel, polling-loop, DECK_2 routing, two-deck stop/pause tests, and the first story-2.20 state-transition tap).
- **Cancel test completion signal.** `tapping a second different track cancels …` previously waited for the `ANALYZING` message to clear; on the serial lane the *stale* track-1 completion can clear it before track 2's analysis starts, so the test now waits on the unambiguous artifact — track 2's tag **write-back** — keeping the assertions unchanged.
- **Bounds.** audible-anchor `waitUntil` 40 s → **60 s** (measured: full-window pass completes at ~35.6 s, well inside). The three short-fixture waiters keep their 10 s bounds (10 s fixtures ≈ 5.9 s paced decode now).

**83/83 `MixerControllerTest` green.**

### 3.3 `MixCycleEngineTest` — bound correction

`an unanalyzed best candidate surfaces loading, waits bounded, and commits once detection lands` (Story 3.3's bounded commit wait) ran a full-window detection at ~35.6 s under the new pacing against a `withTimeout(30_000)` — a pure pacing consequence, not a mechanism change (`MixCycleEngine` launches detection itself, on IO, off the new dispatcher). Bound raised to 60 s. **13/13 green** (measured test time 35.63 s).

**Effort estimate:** Small. **Risk estimate:** Low. No render-graph/lock-free/audio-thread changes; analysis stays off the real-time thread and off the shared IO pool's priority class; the only production deltas are the single-daemon dispatch site and the pacing constant.

## 4. Detailed Change Proposals

### 4.1 `MixerController.kt` — dedicated MIN_PRIORITY analysis dispatcher (sharedCore jvmAndAndroidMain)

```diff
+import java.util.concurrent.Executors
+import kotlinx.coroutines.asCoroutineDispatcher

- val detected = withContext(Dispatchers.IO) {
+ // sprint-change 2026-09-08: the paced detectAndPersist decode must never
+ // compete at normal priority with the real-time writer / Deck decode-ahead
+ // threads (shared Dispatchers.IO did — starving them, AD-13 underruns, and
+ // off-beat mixes). ANALYSIS_DISPATCHER is a dedicated Thread.MIN_PRIORITY
+ // daemon; structured cancellation is preserved (child launch cancellation).
+ val detected = withContext(ANALYSIS_DISPATCHER) {
      trackAnalysisResolver.detectAndPersist(trackId, source)
  }

  // sharedCore companion object:
+ private val ANALYSIS_DISPATCHER: CoroutineDispatcher by lazy {
+     Executors.newSingleThreadExecutor { r ->
+         Thread(r, "ocbp-analysis").apply {
+             isDaemon = true
+             priority = Thread.MIN_PRIORITY
+         }
+     }.asCoroutineDispatcher()
+ }
```

Retention decision (handoff §3.1 option (c)): **one module-level daemon, never torn down.** There is no controller-owned executor to leak across the 180-test harness and no close() to thread through the controller lifecycle; a single daemon cannot accumulate. Cancellation still works: `ExecutorCoroutineDispatcher` cooperates with structured cancellation, and the decoder loop remains the same cooperative (paced, cancellable-between-`withContext`-resources) path as before.

### 4.2 `TrackAnalysisResolver.kt` — `CHUNK_PACING_MS` 30 → 50 (sharedCore jvmAndAndroidMain)

```diff
- private const val CHUNK_PACING_MS = 30L
+ private const val CHUNK_PACING_MS = 50L
```

KDoc rewritten: pacing (not chunk size) sets the wall-clock; a 60 s pass is now ≈ 35-40 s background wall-clock; value attributed to protecting the desktop real-time writer; Android emulator tuning history retained. `TARGET_SECONDS = 60` and all detection results are byte-identical (pacing is a wall-clock-only change).

### 4.3 `MixerControllerTest.kt` — lane-wedge hygiene for the shared single-thread dispatcher (sharedCore jvmTest)

- 7 decay sites tagged (`tagAnalyzedExtractor()`) so transport/timer/polling/routing tests never enqueue a detection they won't consume (see §3.2).
- Cancel test now waits on track 2's tag write-back (`tagWriter.writes`), the only unambiguous completion signal on the serialized lane; assertions unchanged.
- audible-anchor bound 40 s → 60 s; the three short-fixture waiters unchanged (10 s bounds, ~5.9 s paced decode).
- Pacing references in comments re-quoted (~3.5 s → ~5.9 s for the 10 s fixtures; 30 ms → 50 ms).
- **83/83 tests green.**

### 4.4 `MixCycleEngineTest.kt` — bounded-commit-wait bound (sharedCore jvmTest)

- `withTimeout(30_000)` → `withTimeout(60_000)` on the Story 3.3 unanalyzed-candidate commit-wait test, with a comment recording the ~35-40 s full-window reality. **13/13 green.**

### 4.5 Verification & bookkeeping

- Regression (all green): `:sharedCore:jvmTest` **435 tests, 0 failures**; `:platformAudio:desktopTest` **81, 0**; `:composeApp:desktopTest` **36, 0**.
- `_bmad-output/routines/logs/run-2026-09-07.md` re-anchored to this change.
- No `sprint-status.yaml` change; no new story keys; no `deferred-work.md` edits (the unbounded-thread-accumulation concern the handoff flagged is *closed by construction* — a single module-level daemon — and recorded here).
- **Manual pass (operator, part of the story): pending** — Windows, DBs/tags already reset: launch, let all 8 TURNO flavour files re-analyze (60 s window, ~35-40 s each, first-load latency), confirm (a) no sustained `underrun count is now …` console spam during load phases, and (b) mixes beat-match cleanly. Optional second pass on the `ocbp_fold` AVD (already `pm clear`-ed). This is the remaining gate before the fix is declared closed beyond the automated suite.

## 5. Implementation Handoff

**Scope classification: Small** — direct adjustment, no spec change, no new stories, no rollback.

- **Immediate (this session):** all code + tests above are implemented; `:sharedCore:jvmTest` + `:platformAudio:desktopTest` + `:composeApp:desktopTest` green; this proposal is the closing record; commit and push on `master`.
- **Next (operator):** the Windows warm manual pass above (± Android AVD), then mark the plan's manual-evidence line recorded/closed. No code change anticipated; if any underrun spam or off-beat residual surfaces it would be re-scheduled as its own fix.
- **Success criteria:** automated regression green (435/81/36); no sustained underrun counts during load/analyze phases on Windows; mixes beat-match after the 60 s re-analysis completes; zero new threads per controller (single module-level daemon, verified by the 83-test suite's stability).