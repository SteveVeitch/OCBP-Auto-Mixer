# Run: Phase-Alignment Investigation + README/Push — 2026-09-09

## Summary
Investigated and confirmed the root cause of user-reported beat misalignment during auto-mixes
(BPM matched but tracks clashing): the beat grid carries no musical phase — every grid is anchored
at file sample 0 — and tempo is quantized to a 10 ms lag. Produced a four-part fix proposal
(F1–F4) scoped into MVP limits. Also verified BPM-detection fixes reach Android (shared code),
built/installed readiness for the Fold7, and created + pushed the GitHub README.

## Agents

### 🔧 Build (opencode primary)
**Tools used:** read (many), grep (4×), glob (4×), bash (10×+), write (2×), edit (0×), question (1×)
**Files changed:** `README.md` (new, committed + pushed)
**Commands run:** `git log --oneline`, `git show --stat`, `.\gradlew.bat :composeApp:createDistributable :composeApp:assembleDebug`, `adb devices`, `Get-Item` (APK), `Get-Content` (sprint-status.yaml), `git add/commit/push` (README)

#### Actions
- Confirmed all three BPM-detection fixes (`8ff90bf` spectral-flux onset + octave + 60 s window,
  `7b8056d` analysis-lane pacing, `09ff2de` shared analysis lane) live in shared code
  (`platformAudio/src/commonMain/detect/BpmDetector.kt`, sharedCore `TrackAnalysisResolver`/
  `MixerController`/`MixCycleEngine`). Read `DesktopDecodePort.kt` + `AndroidDecodePort.kt`: both feed
  an identical 48 kHz stereo float contract through shared `AudioResampler`. Conclusion: the fixes
  ARE in the Android build; an old-looking BPM on the phone is a stale APK, not missing code.
- Rebuilt both targets (`BUILD SUCCESSFUL in 2s`, everything UP-TO-DATE — APK on disk matches
  current shared source). Located adb at `C:\Users\steve\AppData\Local\Android\Sdk\platform-tools\adb.exe`;
  `adb devices` returned empty — Fold7 not connected, install deferred (needs USB/wireless debug).
- Created `README.md` (overview, features, stack, 3-module architecture, build + test commands,
  status: all 4 epics done, list of post-MVP deferred items) and pushed to
  `github.com/SteveVeitch/OCBP-Auto-Mixer` as `296d5ad` (`master`).
- **Phase-alignment investigation** (the session's core research): traced the full alignment chain —
  `BeatGrid` → `BarPhaseMath` → `TransitionPlanner` → `MixCycleEngine` → `MixerController`
  (a979d: `armCommittedTransition`/`startHeldDeck`) → `Analyzer` → `KotlinDetectionPort` →
  `BpmDetector` → `TrackAnalysisResolver`. Found the root causes below and proposed F1–F4.

#### Narrative
The user reports the mix is often "in time but not aligned" — BPM-matched songs still clash
audibly. Investigation showed the real problem is upstream of playback: the app's beat grid is a
pure metronome function of BPM anchored at sample 0 and never aligned to the actual music, so every
"bar-aligned" transition start is musically arbitrary and each track's phase relationship is
whatever the lead-ins happen to produce. The detection lane already computes a spectral-flux onset
curve that makes a phase estimate cheap to add; the scheduler already derives everything from
`BeatGrid.startFrame` (persisted as `beat_grid_start_frame`), so the phase would propagate with no
math changes. Presented C1–C3 + F1–F4; user chose the full scope (F1+F2+F3+F4) and requested a run
log + a hand-off prompt so work continues in a fresh context.

## Test Results
No automated tests run this session (build only: `BUILD SUCCESSFUL`, 100 tasks, 8 executed / 92
up-to-date). Desktop/Android suites were green at last full run in the prior session
(`:sharedCore:jvmTest` 436, `:platformAudio:desktopTest` 78, `:composeApp:desktopTest` 33).

## Commits
- `296d5ad` — docs: add GitHub README (overview, build, testing, status) — pushed to `master`

## Notes
- **Uncommitted working tree from the prior underrun/phase session (do NOT lose):**
  `Deck.kt`, `MixCycleEngine.kt` (pause-before-engage prime reorder), `MixCycleEngineTest.kt`,
  `DeckTest.kt`, `DesktopAudioEngine.kt` (diag gating + per-deck underrun attribution `[d1Ur/d2Ur]`),
  plus new `build-all.bat`.
- **Running app / launch harness:** desktop app last launched as PID 39652 (pre-pause-before-engage
  build). Stop it before any `createDistributable`. `launch_ocbp.ps1` + `ocbp_retest.pid/logs` under
  `C:\Users\steve\AppData\Local\Temp\opencode\`. Diag flood keyed on `OCBP_DESKTOP_DIAG` env var.
- **Phase-alignment findings (carrier for the next session):**

  - **C1 (dominant) — grid has no musical phase.** `BeatGrid.fromBpm` hardwires `startFrame = 0`;
    every producer uses the default (detection lane `KotlinDetectionPort:25-26`, tag fast-path
    `TrackAnalysisResolver:165`, range-correction regens `:104/:213`). All bar boundaries derive from
    that anchor (`BarPhaseMath:48-68`), so "start on a bar" = sample-0 metronome, not musical bars.
    Transition starts the incoming deck at its own frame 0 (`MixerController:1273-1331`,
    `TransitionPlanner:136-141`); each track's phase offset from sample 0 (quiet intros!) clashes.
  - **C2 — tempo quantization drift.** `BpmDetector` locks a whole 10 ms lag (`BpmDetector:74-96`);
    the grid interval follows (interval = lag×480 frames) → up to ±1.4% period error → ~300 ms
    beat-train slip over a 16-bar window at 174 BPM even from a perfect phase-locked start.
  - **C3 — no phase-roll cue.** No render-graph seek (`MixerController:462`); the incoming deck's
    head is always out-of-phase with the outgoing boundary.
  - **F1 — measure grid phase:** comb-align the existing spectral-flux onset curve at the detected
    period → on-beat offset → set `BeatGrid.startFrame` = first on-grid beat frame. Schema already
    persists `beat_grid_start_frame`. BarPhaseMath needs zero math changes.
  - **F2 — preserve anchor under BPM range-correction:** scale `startFrame` by interval ratio
    instead of `fromBpm(corrected, …)` resetting it to 0.
  - **F3 — phase-roll incoming deck:** preRoll = frames from incoming head to its next grid
    bar-start; start the held deck `preRoll` before the boundary so its downbeat hits the boundary.
    Envelope already opens from head as silence; legacy/unmeasured grids collapse to preRoll=0.
  - **F4 — fractional-lag tempo:** parabolic interpolation of the autocorrelation peak so the grid
    interval avoids 10 ms quantization (kills window-long drift) — implement as part of F1.
  - All of F1–F4 stay within MVP AD-10 scope (BPM + key + beat grid + bar-phase); phrase/downbeat
    detection remains deferred. The user CHOSE the full F1+F2+F3+F4 scope → next session should
    produce a `sprint-change-proposal-2026-09-09-*.md` + new story via BMad skills, then implement.
- README created and `git status` afterwards: still dirty with the uncommitted engine work above.