# Handoff: Fix analysis decode starving the real-time writer (underruns + off-beat mixes) — 2026-09-07

**Status:** APPROVED by project owner on 2026-09-07, NOT yet implemented. This session ended to avoid compaction. Implement this next, in a clean session.

Result: commit a focused fix + a sprint-change note, regression-green, pushed.

---

## 1. Problem (verified empirically by the user, 2026-09-07, Windows)

- The desktop console shows, repeatedly during track-load phases:
  `[DesktopAudioEngine] underrun count is now N (+25-28)` — in the +25..+28 range, sustained **only while a freshly-loaded (freed) deck is being analyzed** after a transition completes.
- The messages **stop while a mix (crossfade) is in progress**, restart when the faded-out track completes and the next track starts loading, and continue until the next mix begins.
- The mixes no longer beat-match as well as before.

## 2. Root cause (traced 2026-09-07, source-verified)

1. The widened analysis window: `TrackAnalysisResolver.TARGET_SECONDS = 60` (the BPM-misdetection fix, `8ff90bf`), so `sampleForAnalysis` (`TrackAnalysisResolver.kt:250-282`) decodes ~2.88M frames = **703 chunks** × `CHUNK_PACING_MS = 30` ≈ **21 s wall-clock** per never-analyzed track (was ~3.5 s at 10 s).
2. `detectAndPersist` runs on **`Dispatchers.IO` at normal thread priority** (`MixerController.kt:672`, `withContext(Dispatchers.IO) { trackAnalysisResolver.detectAndPersist(...) }`), directly competing with the real-time audio writer / `Deck` decode-ahead threads (also normal priority) on the same JVM.
3. The desktop underrun heuristic (`DesktopAudioEngine.kt:825-827`: `available() >= bufferCapacityBytes → incrementAndGet()`) fires when the sink drains → real starvation, reported at `:792-808` (250 ms poll, `println` on change; Android mirrors at `OboeAudioEngine.kt:140-150`, `Log.w`). These are **required AD-13 / Story 2.1 AC-4 diagnostics**, not removable — but their spam is a symptom of the starvation.
4. **Beat-match degradation mechanism:** AD-13 underrun policy = emit silence **while the master clock keeps advancing** (no replan, no hold). Dropped audio means the playing deck's *audible* content silently skips spans, so its audible beat grid drifts **ahead** of the clock's frame timeline by the accumulated drop. The incoming deck is aligned to the **clock** (frame-position targets, `BarPhaseMath` + SoundTouch tempo stretch, Story 3.2/3.4), so the next transition starts off-beat relative to what deck A is actually sounding.

Also note all 8 fixture tracks now analyze to ~176.5 BPM (tags stripped, DBs cleared), so this is *not* a BPM/grid-accuracy issue — the drift is audio-phase.

## 3. Approved change (implement this)

Keep `TARGET_SECONDS = 60` (needed for correct BPM on intro-heavy tracks — 10 s/30 s misread fixtures). Make analysis genuinely *background* so it never competes at parity with the writer:

### 3.1 Low-priority analysis worker
- `MixerController.kt:672` — replace `withContext(Dispatchers.IO)` for `detectAndPersist` with a dedicated **low-priority** dispatcher: a single-thread executor whose `ThreadFactory` sets `Thread.MIN_PRIORITY` (JVM `1`; on Android this maps through the ART thread scheduler). e.g. Kotlin:
  `Executors.newSingleThreadExecutor { r -> Thread(r, "ocbp-analysis").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }.asCoroutineDispatcher()`.
  - Preserve structured cancellation (the `launch` child semantics at `MixerController.kt:649` must keep cancelling in-flight analysis on track-switch/stop — an `ExecutorCoroutineDispatcher` supports that).
  - Lifespan: own it in `MixerController`; close/shut it down in the same lifecycle that already exists for other controller resources. **Check the test harness** (`MixerControllerTest` constructs many controllers; ~180 tests) — if tests don't dispose controllers, a per-controller executor leaks daemon threads across the suite. Decide: (a) share one lazy controller-owned executor, (b) add close to the controller and invoke in test tear-down, or (c) a single module-level daemon dispatcher. Daemon threads won't block JVM exit either way; still avoid unbounded thread accumulation (an existing deferred-work theme).
  - Alternative if a dedicated executor feels heavy: keep the IO dispatcher but drop a *flag-free* explicit priority via a wrapping context won't reliably set priority (pool threads are shared) — so the dedicated thread is the honest approach. Prefer the dedicated thread.

### 3.2 Pacing bump
- `TrackAnalysisResolver.CHUNK_PACING_MS` **30 → 50** (`TrackAnalysisResolver.kt:319`). Wall-clock for a 60 s pass becomes ≈ 35-40 s; update the constant's KDoc/comment (it already says "pacing, not the chunk size, sets the wall-clock" and quotes ~20 s — re-quote ~35-40 s). Shared by Android; the once-per-track cost is absorbed by the existing loading state / Story 3.3 bounded commit wait. Attribute the value to desktop writer protection; note the Android emulator tuning history in the KDoc.

### 3.3 (Optional, do NOT fold in unless trivial) console spam gating
- Out of scope unless the regression shows it's wanted; the starvation fix should drive counts to ~0. Leave the watcher as-is (AC-4 evidence).

## 4. Tests / regression

- Existing `MixerControllerTest` analysis-lane tests MUST stay green with the new dispatcher: the 3 bounded-to-short-fixture tests (`stop clears…`, `Story 2_11 - a detected track lands…`, `an unanalyzed track publishes no schedule…`) and the long-fixture one (`the publisher anchors on the true render-side audible position…`, currently `waitUntil(timeoutMs = 40_000)`). **Re-check the 40 s bound against the new ~35-40 s paced decode** — if the pacing bump pushes the detected path's wall-clock near 40 s, raise the bound (e.g. 60 s) or keep chapter B's fixtures short.
- `TrackAnalysisResolverTest` (25 tests) — pacing is a wall-clock-only change, results identical; suite must stay green.
- `:platformAudio:desktopTest` — untouched engines, must stay green (38 tests incl. the Story 3.4 SoundTouch/underrun tests).
- **Manual on-device (Windows), must be part of the story:** with DBs+tags already reset, launch the app, wait for re-analysis of the 8 TURNO files, and confirm: (a) no sustained `underrun count is now …` console spam during load phases, (b) mixes beat-match cleanly. Optional second pass on the `ocbp_fold` AVD (still running, app data cleared).
- JAVA_HOME for Gradle: `C:\Users\steve\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2`.

## 5. Sprint-change note + git (repo discipline)

- After green: write `_bmad-output/planning-artifacts/sprint-change-proposal-2026-09-08.md` following the format of `sprint-change-proposal-2026-09-07.md` (Issue Summary / Impact Analysis / Recommended Approach / Detailed Change Proposals / Implementation Handoff + frontmatter `title`, `date`, `status`, `trigger`). It is a defect fix inside already-`done` stories (2-4/2-23 analysis lane + Story 3.4 consumers), **no new story keys**, no `sprint-status.yaml` change; record the manual evidence (underruns gone, beat-match restored).
- Commit message style: `fix: analysis decode runs at low priority with gentler pacing (underrun starvation + off-beat mixes, sprint-change-proposal 2026-09-08)`. Push to `origin/master` (remote: `https://github.com/SteveVeitch/OCBP-Auto-Mixer.git`, branch `master`).

## 6. Current state at handoff (so you don't re-derive)

- **Git:** working tree clean at `8ff90bf` (BPM fix + proposal 2026-09-07 + deferred-work octave item resolved), pushed.
- **Windows DB:** `~/.ocbp_auto_mixer/ocbp_auto_mixer.db` deleted; `config.json` kept (`libraryRootUri = C:\Users\steve\Music\Turno - BONUS LEVELS FINALS\MP3`). Next launch recreates an empty DB via `Schema.create` and re-indexes.
- **Android (`ocbp_fold` emulator):** running; `pm clear com.ocbpautomixer.app` applied (DB + prefs + cache wiped; package still installed).
- **Tags:** `TBPM`/`TKEY` stripped from 11 fixture MP3s (4 in the MP3 library folder — UAV 122/7B, MONSTA 118/5B, NEXT LEVEL 171/7A, WOODLOUSE 128/10A; 7 in `C:\Users\steve\Music\ocbp-parity-fixtures`). WAVs untagged; `hostile_poison.mp3` is a 63-byte text file (no tags). So next loads re-analyze *everything* from audio with the 60 s window, then write back fresh tags.
- **Underrun watcher locations (for reference):** `DesktopAudioEngine.kt:792-808` (+heuristic :825-827, counter `:253/:391/:595/:826/:848`), `OboeAudioEngine.kt:140-150`; `UNDERRUN_WATCH_INTERVAL_MS = 250` both.
- **Files to touch:** `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` (dispatch site `:672`), `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt` (`CHUNK_PACING_MS` `:319` + KDoc noting ~20 s at `:300-302`), tests in `MixerControllerTest.kt`, new proposal doc, optional `sprint-status.yaml` none.
- **Context gap to be careful of:** the 40 s `waitUntil` on the audible-anchor test was set for ~21 s wall-clock decode; a 50 ms pacing moves the 60 s pass to ~35-40 s — re-verify this bound during the regression run.

## 7. Restart prompt

Paste the block below into the new session as the opening message (or use the short form; the long one carries all context).