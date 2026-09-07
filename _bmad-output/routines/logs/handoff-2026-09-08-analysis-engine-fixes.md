# Handoff: Auto-DJ engine analysis-gating defects — never commits a 2nd track + post-EOS underrun storm — 2026-09-08

**Status:** APPROVED by project owner on 2026-09-08 (decision: implement). NOT yet implemented. This session ended to avoid compaction. Implement next, in a clean session.

Result: commit 3 focused fixes + a sprint-change note, regression-green, pushed.

---

## 1. Problem (verified empirically by the user, 2026-09-08, Windows)

The user ran the freshly-built Windows client (post-`7b8056d` analysis-starve fix) with a clean DB + stripped tags. Console-log evidence:

- `11:10:06` — library ingest (reads files 1,2,3,4,6,7,8 — **file 5, WOODLOUSE, absent from ingest**; unexplained, re-check during verification).
- `11:10:10` — track 1 tapped; `+3` startup-transient underruns (normal ring-prefill).
- `~11:10:47 → 11:12:25` — serial analysis pass: track 1 then files 2,3,4,6,7,8, each ~37 s read→tagwrite, tags written back via `.ocbp-tagwrite-<n>.mp3` temp files (jaudiotagger). **NO underrun storm during the analysis phase** — the `7b8056d` fix works for the direct path.
- `~11:12:25` (right after the last analysis write / track 1's natural end) — sustained storm begins: `underrun count is now N (+9)` then `+25-28` per 250 ms poll, climbing past `556 (+25)`, never stopping.
- **The set never mixed the 2nd track** — app went idle, single track production ("didn't mix the 2nd track").

## 2. Root cause (traced 2026-09-08, source-verified)

Three distinct defects. Two are the `7b8056d` analysis fix being **incomplete** (it only patched the `onTrackTap` path); one is a pre-existing render-graph teardown gap.

1. **The engine's analysis commit never lands within its 10 s bound** (`MixCycleEngine.kt`). `DEFAULT_ANALYSIS_COMMIT_WAIT_FRAMES = 10L * 48_000` (`:402`, 10 s of master frames), default for `analysisCommitWaitFrames` (`:111`). A full 60 s-window analysis pass at `CHUNK_PACING_MS = 50` / `TARGET_SECONDS = 60` takes **~35-40 s wall-clock** — never lands in a 10 s bound. So the first mix cycle churns candidate-to-candidate: kick `detectAndPersist` for candidate 2, wait 10 s, abandon, kick candidate 3, wait 10 s, abandon… after the pool's un-analyzed contention it hits the `Exhausted` floor → `engaged=false` (terminal) → `AutoDjEngagedChanged(false)`. The log's back-to-back ~37 s tag writes **are** those abandoned cycle kicks finishing in the background; none ever won a commit. (Deck 1's own analysis finishes first — `maybeEngageAutoDj` fires the first cycle only after the tapped deck's analysis lands, per `MixerController.kt:637-639`.)
2. **The engine's detection bypasses the dedicated analysis lane** (`MixCycleEngine.kt:327-329`). `awaitAnalysis` launches `detectAndPersist` on `withContext(Dispatchers.IO)` — a shared, normal-priority pool — not the dedicated `Thread.MIN_PRIORITY` single-thread `ANALYSIS_DISPATCHER` (`MixerController.kt:1463`, `private` to the controller companion). The `7b8056d` lane only covers the `onTrackTap` direct path (`MixerController.kt:679`). So engine-kicked analyses still compete at normal priority, and (with the 10 s bound) several run concurrently — the exact class of behavior the fix was supposed to end.
3. **A deck that reaches natural end-of-stream is never un-engaged from the render graph** → permanent underrun storm + a dead engaged-silent deck. `Deck.decodeAheadLoop` closes the decoder, sets `transportState = STOPPED`, `decoder = null` on EOS (`Deck.kt` ~:272-278; `isAtEndOfStream` `:244`). Nothing calls `audioEnginePort.clearDecodedTrackSource`. The render engine keeps `usingDecodedTrackSource = true` (`DesktopAudioEngine.mixDeckChunk`), reads the empty ring every 10 ms chunk (480 frames @ 48 kHz), finds `lastChunkRingDry` → increments the underrun counter **every chunk** ≈ ~100-110/s ≈ the observed `+25-28`/250 ms poll. **This exactly matches the storm — and it never stops, because nothing ever tears the dead deck down.** User stop DOES clear (`completeStopDeckCore`, `MixerController.kt:771`); the engine's own commit paths clear the *freed* deck after a successful load (`MixCycleEngine.kt:164/:239`) — both were missed here because (a) EOS is only observed by the transport-sync loop, and (b) with the engine exhausted there was no load to clear it.

Additional nuance for the fix: at EOS the decode-ahead ring can still hold ~2-3 s of audio the writer hasn't consumed (decode-ahead runs ahead of audible). The audible position keeps advancing while the ring drains, so **clearing at the EOS edge truncates the audible tail**. Also must NOT blanket-clear on `STOPPED` (an armed held deck is STOPPED with an intentional decoded source). In a healthy transition the outgoing deck is stopped by the engine *before* natural EOS, so this path rarely fires mid-transition; when a deck does reach its audible end before an armed transition completes, `awaitAudibleBoundary`'s stalled-poll escape (~3 s) already handles the frozen audible position, so clearing the dead source does not break an armed transition.

## 3. Approved change (implement this)

### Fix 1 — raise the analysis commit bound to one full analysis pass
- `MixCycleEngine.DEFAULT_ANALYSIS_COMMIT_WAIT_FRAMES` (`:402`) `10L * 48_000` → `60L * 48_000` (= 2,880,000, 60 s of master frames). Update the KDoc: the bound is sized for one full 60 s-window pass at 50 ms pacing (~35-40 s wall) plus margin; keep the replenishing-wait + stalled-poll liveness guard (`:319-335`) unchanged.
- Result: the first cycle's top candidate's analysis actually lands → commit → arm → transition → **the 2nd track mixes**.

### Fix 2 — route the engine's detection through the shared analysis lane
- Hoist `ANALYSIS_DISPATCHER` out of the `MixerController` private companion (`MixerController.kt:1463-1470`) to a module-level `internal` declaration in package `com.ocbpautomixer.core.core` (both classes already share the package, so no cross-package churn). Keep the singleton daemon thread + `Thread.MIN_PRIORITY` + structured-cancellation semantics as-is (see the existing KDoc `:1444-1461`).
- Change `MixCycleEngine.awaitAnalysis`'s heavy arm (`MixCycleEngine.kt:327`) from `withContext(Dispatchers.IO)` to the shared dispatcher. Leave the fast tag-read arm (`:321`) on `Dispatchers.IO` (a tag read is not CPU-heavy decode).

### Fix 3 — clear the decoded source once a naturally-ended deck drains
- In the controller's transport-sync loop (`MixerController.kt:540-563`), add per-deck natural-EOS teardown (this loop is the only observer of `deck.isAtEndOfStream`, comment at `:557-562`; note `disengageAutoDjIfBothStopped()` fires here but that only *disengages the flag* — it never clears the render source, which is why the storm persists).
- Semantics: when `deck.isAtEndOfStream` is true AND the render-side audible position (`audioEnginePort.audiblePositionFrames(deckId)`) is unchanged across two consecutive sync ticks (the decode-ahead tail has fully drained), call `audioEnginePort.clearDecodedTrackSource(deckId)`. Edge-triggered per deck (latch resets when `isAtEndOfStream` returns false on a re-load). Do NOT clear on the EOS edge itself (tail truncation) and do NOT clear blanket on `STOPPED` (armed held deck). Shared `jvmAndAndroidMain` → the same path covers the Oboe/Android engine (its `clearDecodedTrackSource` already exists).

## 4. Tests / regression

- `MixCycleEngineTest` — fixture injects `analysisCommitWaitFrames = 4_800L` (`:164`), so the default change is test-inert; the bounded-wait tests (`:389` "detection that never lands … exhausts the pool", `:422` "a timed-out pending candidate falls through") MUST stay green with Fix 2. Re-verify these specifically.
- `MixerControllerTest` (~180 tests) — watch transport-sync / `isAtEndOfStream` / `clearDecodedTrackSource` / stop-path tests for Fix 3 impact; analysis-lane tests for Fix 2. (The 40 s `waitUntil` audible-anchor test is NOT affected this time — `TrackAnalysisResolver` pacing is unchanged.)
- `TrackAnalysisResolverTest` — untouched (no pacing change).
- Full suites: `:sharedCore:jvmTest`, `:platformAudio:desktopTest`, `:composeApp:desktopTest` all green.
- **Manual Windows pass (part of the story):** DB is currently already populated with the 7 tracks' analysis (sidecar hits → instant BPM/key on next launch) BUT the app rewrote `TBPM`/`TKEY` back onto those 7 MP3s during the failed run. So: (a) **quick retest** — just relaunch the app; the set should now engage and mix 1→2 on its own. Verify: no underrun storm after a deck's natural end, 2nd track mixes in, subsequent transitions alternate. (b) **full-scratch retest** — stop the app, delete `C:\Users\steve\.ocbp_auto_mixer\ocbp_auto_mixer.db`, strip tags again with `C:\Users\steve\AppData\Local\Temp\opencode\strip_tags.py`, relaunch. Also confirm whether file 5 (WOODLOUSE) is indexed on a fresh ingest (was absent in the failed run).

## 5. Sprint-change note + git (repo discipline)

- After green: write `_bmad-output/planning-artifacts/sprint-change-proposal-2026-09-09.md` following the format of `sprint-change-proposal-2026-09-08.md` (Issue Summary / Impact Analysis / Recommended Approach / Detailed Change Proposals / Implementation Handoff + frontmatter `title`, `date`, `status`, `trigger`). Defect fix inside already-`done` stories (Story 3.3 commit gating, Story 3.5 loop, Story 2.3 deck transport), **no new story keys**, no `sprint-status.yaml` change; record the manual evidence (storm gone, 2nd track mixes).
- Commit message style: `fix: auto-DJ first cycle commits (60s analysis wait + shared analysis lane) and natural end-of-stream clears the decoded source (sprint-change-proposal 2026-09-09)`. Push to `origin/master` (remote: `https://github.com/SteveVeitch/OCBP-Auto-Mixer.git`, branch `master`).

## 6. Current state at handoff (so you don't re-derive)

- **Git:** HEAD `7b8056d` (`fix: analysis decode runs at low priority with gentler pacing …`), working tree clean except two untracked session files: `_bmad-output/routines/logs/handoff-2026-09-07-analysis-starve-fix.md` and `run-2026-09-07.md` (leave them; commit only the new proposal + source + tests).
- **Windows DB:** `C:\Users\steve\.ocbp_auto_mixer\ocbp_auto_mixer.db` exists and now holds analysis for the 7 tracks from the failed run. `config.json` intact: `{"libraryRootUri":"C:\Users\steve\Music\Turno - BONUS LEVELS FINALS\MP3"}`.
- **Tags:** 7/8 TURNO MP3s have `TBPM=176`/`TKEY` re-written by the app run; `5. WOODLOUSE` clean; parity fixtures (untagged WAVs, `hostile_poison.mp3`) unaffected.
- **Android (`ocbp_fold` emulator):** running, app data cleared (from the previous workstream); optional second verification target.
- **Key source locations:**
  - `MixCycleEngine.kt`: `analysisCommitWaitFrames` default `:111`, `DEFAULT_ANALYSIS_COMMIT_WAIT_FRAMES` `:402`, detection dispatch `:327` (fast tag arm `:321`), freed-deck clears `:164`/`:239` (post-commit path — NOT hit when the cycle exhausts).
  - `MixerController.kt`: `ANALYSIS_DISPATCHER` `:1463` (`private` companion — hoist), `onTrackTap` lane use `:679`, transport-sync loop `:540-563` (Fix 3 insertion point), `completeStopDeckCore` clear `:771`, load-path clear `:617`.
  - `Deck.kt`: `isAtEndOfStream` `:244`, EOS teardown ~:272-278.
  - `DesktopAudioEngine.kt`: underrun watchers `:792-808` / heuristic `:825-827`; `OboeAudioEngine.kt`: watchers `:140-150`; `UNDERRUN_WATCH_INTERVAL_MS = 250` both.
- **Env:** Windows PowerShell 5.1; Gradle via `.\gradlew.bat` with `JAVA_HOME = C:\Users\steve\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2`. The user launches the packaged desktop app under JDK 21 (`C:\Users\steve\AppData\Local\ocbp-tools\jdk-21.0.12+8`) — the jar they ran was the `7b8056d` build, so the observed behavior matches line numbers in this handoff.

## 7. Restart prompt

Paste the block below into the new session as the opening message (the long form carries all context; the short form is also viable).

### Long form

```
OPENING CONTEXT — implement an approved fix. Read the handoff file first:
_bmad-output/routines/logs/handoff-2026-09-08-analysis-engine-fixes.md

Objective: fix three defects found in the user's post-7b8056d Windows run (clean DB + stripped tags) — the auto-DJ reads all 8 TURNO MP3s, plays track 1, never mixes a 2nd track, then a permanent underrun storm (+25-28 per 250ms poll) begins when track 1 ends. Diagnosis in the handoff:
  1. MixCycleEngine.DEFAULT_ANALYSIS_COMMIT_WAIT_FRAMES = 10s of master frames (MixCycleEngine.kt:402) is far shorter than the ~37s wall-clock analysis pass (TARGET_SECONDS=60 @ CHUNK_PACING_MS=50), so the first cycle abandons every pending candidate and exhausts → no commit, no 2nd track.
  2. MixCycleEngine.awaitAnalysis detectAndPersist runs on Dispatchers.IO (MixCycleEngine.kt:327), bypassing the dedicated Thread.MIN_PRIORITY ANALYSIS_DISPATCHER lane (only the onTrackTap path at MixerController.kt:679 uses it; the dispatcher itself is private at MixerController.kt:1463).
  3. Natural end-of-stream never clears the decoded track source: Deck sets STOPPED/decoder=null (Deck.kt ~:272-278, isAtEndOfStream :244) but nothing calls audioEnginePort.clearDecodedTrackSource (only completeStopDeckCore MixerController.kt:771 and the engine's post-commit path MixCycleEngine.kt:164/:239 do). The render graph keeps the dead deck engaged with an empty ring → one underrun per 10ms chunk ≈ 110/s = the observed +25-28 per poll, forever.

Implement the three approved changes (this is the sole work item):
  A. Raised bound: DEFAULT_ANALYSIS_COMMIT_WAIT_FRAMES 10L*48_000 → 60L*48_000 (one full analysis pass + margin), KDoc updated, replenishing-wait + stalled-poll guard unchanged.
  B. Lane routing: hoist ANALYSIS_DISPATCHER from MixerController's private companion to module-level internal (same package com.ocbpautomixer.core.core), route MixCycleEngine.awaitAnalysis's detectAndPersist (:327) through it; leave the fast tag arm (:321) on Dispatchers.IO.
  C. Natural-EOS teardown: in the transport-sync loop (MixerController.kt:540-563) add per-deck edge-triggered clear — when isAtEndOfStream shows true AND audiblePositionFrames(deckId) is unchanged across two consecutive sync ticks (decode-ahead tail drained — do NOT cut the ~2-3s audible tail by clearing on the EOS edge), call audioEnginePort.clearDecodedTrackSource(deckId); reset the latch on re-load. Never blanket-clear on STOPPED (an armed held deck is STOPPED with an intentional source). Shared jvmAndAndroidMain → covers the Oboe engine too.

Constraints: red-green-refactor; do not add comments beyond what the code's existing style implies; never commit without tests; no new story keys — this is a defect fix inside done stories.

Verification:
  1. :sharedCore:jvmTest (esp. MixCycleEngineTest :389/:422 bounded-wait/exhaust tests and MixerControllerTest transport-sync/stop tests), :platformAudio:desktopTest, :composeApp:desktopTest — all green.
  2. Manual Windows retest (quick path): DB already holds the 7 tracks' sidecar analysis, so relaunch (user launches the composeApp desktop jar under JDK 21 — C:\Users\steve\AppData\Local\ocbp-tools\jdk-21.0.12+8). Expect: auto-DJ engages after track 1, 2nd track mixes in, no underrun storm after a deck's natural end. Full-scratch path if desired: stop app, delete C:\Users\steve\.ocbp_auto_mixer\ocbp_auto_mixer.db, re-strip tags with C:\Users\steve\AppData\Local\Temp\opencode\strip_tags.py (run via: uv run --no-project python <script> — no python3 on this Windows box).
  3. Also check whether a fresh ingest indexes file 5 (WOODLOUSE) — it was absent from the failed run's ingest listing (unexplained observation).

Then (after green + manual evidence): write _bmad-output/planning-artifacts/sprint-change-proposal-2026-09-09.md mirroring sprint-change-proposal-2026-09-08.md's format (Issue Summary / Impact Analysis / Recommended Approach / Detailed Change Proposals / Implementation Handoff; frontmatter title/date/status/trigger). Commit message style: "fix: auto-DJ first cycle commits (60s analysis wait + shared analysis lane) and natural end-of-stream clears the decoded source (sprint-change-proposal 2026-09-09)". Push origin/master. Report the result back.

Environment: HEAD is 7b8056d; two untracked log/handoff files exist under _bmad-output/routines/logs (leave them). Gradle builds: .\gradlew.bat (optionally with $env:JAVA_HOME="C:\Users\steve\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"). Remote: https://github.com/SteveVeitch/OCBP-Auto-Mixer.git, branch master.
```

### Short form

```
Implement the approved auto-DJ engine fix — read _bmad-output/routines/logs/handoff-2026-09-08-analysis-engine-fixes.md and do exactly what section 3 specifies (3 fixes: 60s analysis commit bound, engine detection through the shared ANALYSIS_DISPATCHER lane, natural-EOS clear of the decoded source after the ring drains), verify per section 4 (jvmTest/desktopTest suites + manual Windows retest), write the sprint-change-proposal-2026-09-09.md per section 5, commit and push to origin/master with the message style given in section 5. The handoff carries the full diagnosis, file/line map, current state, and the long restart prompt.
```