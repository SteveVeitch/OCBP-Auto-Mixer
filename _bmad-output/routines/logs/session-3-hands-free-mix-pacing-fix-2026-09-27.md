# Run: Session-3 Hands-Free Mix Pacing Fix — 2026-09-27

## Summary
Diagnosed and fixed the Windows desktop hands-free auto-DJ "track finishes before its transition" defect. Root cause: the desktop stretch-producer's pacing clock (`stretchProducerEngagedNanos`) was anchored at `publish()`-engagement — which for an armed/held deck happens the whole window before it sounds — so the owed-budget accrued wall-clock debt during the hold and the producer later repaid it by draining the decode ring at ~1.14–1.2× while the writer's audible output capped at 1.0×, exhausting each track ~22s early (worse per cycle as each deck is armed ~a full track ahead). Also hardened the loop keep-alive (HELD decks no longer trip the auto-DJ disengage) and made decode no-progress resync yield a clean EOS. Verified in a live multi-track run: transitions initiate, no early-stops after ~15 tracks; folded the 5-4/session-2 carryover (stale-waveform patch, JLayer fork bump, session-2 run log) into the same wrap.

## Agents

### 🔧 Primary agent (build)
**Tools used:** Read (9×), Grep (6×), Edit (3×), Bash (13×), Skill (2×), Glob (2×), Write (1×)
**Files changed:** `platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt`, `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/audio/Deck.kt`, `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`, `_bmad-output/routines/logs/session-3-hands-free-mix-pacing-fix-2026-09-27.md`
**Commands run:** `gradlew.bat :platformAudio:desktopTest`, `gradlew.bat :sharedCore:jvmTest`, `gradlew.bat :platformAudio:desktopTest :sharedCore:jvmTest` (Gradle-provisioned Temurin 17 `JAVA_HOME`), `Get-Content`/`Select-String` log tail/diag sweeps on `ocbp-windows-client2.out.log`, process kill/relaunch via `ocbp-launch2.cmd`, `git status`/`git log`/`git diff`

#### Actions
- Traced the "second track finished before the transition began" report to the `DesktopAudioEngine` writer diag: DECK_2 decode ring `grow` drained at ~57,600 frames/s (1.2×) while `aud` held 1.0×; ring hit 0 mid-fade → 14 underruns.
- Ground-truthed the arm lines in the run log (cycles 1–3: armed/transition-start/window spans) and confirmed `Deck.decodeAheadLoop` burn (9× reopen+seekTo) and the loop keep-alive dead-stop mechanism.
- Applied Fix A (`Deck.kt`): no-progress resync across recovery attempts with `lastRecoveryResync` is now a CLEAN END OF STREAM (close decoder, STOPPED, graceful break) instead of budget-spent failure — eliminates the tail burn; guarded by `decodedFramesProduced > 0L` so genuinely broken 0-frame files still hard-fail.
- Applied Fix B (`MixerController.kt`): `disengageAutoDjIfBothStopped()` treats HELD as active — the loop no longer disengages when a natural EOS makes a deck STOPPED while its armed replacement is merely HELD.
- Applied Fix C (`DesktopAudioEngine.kt`): `setDecodedSourcePaused` now re-anchors `stretchProducerEngagedNanos` + `stretchProducerConsumedInput` when a deck transitions from paused to unpaused (hold→release, pause→resume), so the pacing budget measures only genuinely sounding time.
- Verified Android parity by reading `OboeEngine.cpp`: the Oboe path is a straight per-callback pull (`stretchDeck`) with no elapsed-pacing budget — no debt equivalent exists, so the fix is desktop-scoped by design.
- Added `[OCBP-MIX] stretch setTempo(<target>) applied for <deck> (pacing consume=...)` instrumentation; kept `OCBP_DESKTOP_DIAG` writer diag.
- Rebuilt, ran `:platformAudio:desktopTest` + `:sharedCore:jvmTest` (BUILD SUCCESSFUL), killed the stale app, relaunched via `ocbp-launch2.cmd`, and left the app running with diagnostics live.
- Verified via successive user-driven runs: Fix A (no recovery burn), Fix B (loop keeps arming — track 4 loaded/held ready), Fix C (7+8 tracks with transitions initiating and mixing at roughly the expected point; no blocks or stops).

#### Narrative
The session chased a single user-report pattern across two live runs — "track N finished before the transition to track N+1, then N+1 started cold (no mix)." The first hypothesis (tempo-divergence in the engine-applied rate) was disproven after re-deriving the pipeline math; the actual cause was the pacing-clock anchor: engagement happens at arm while the deck is engine-paused, so the owed-budget debt grows for the entire hold and forces a ~1.14–1.2× post-release drain that empties the decode ring exactly when the fade should begin. The re-anchor at the pause→release transition fixes it at the seam where the other two loop-hardening fixes (clean EOS, HELD-aware keep-alive) also landed. Outcome verified over ~15 tracks: no dead air, transitions initiate, next track loads and mixes at roughly the expected point; remaining mix-initiation polish is deferred to upcoming stories.

## Test Results
- `:platformAudio:desktopTest` — BUILD SUCCESSFUL
- `:sharedCore:jvmTest` — BUILD SUCCESSFUL (2m 6s)
- Live verification (manual): Fix A/B/C confirmed over ~15 tracks on the Windows desktop client; no early-stop or loop-kill regressions.

## Commits
- `c75af60` — Hands-free mix pacing fix 2026-09-27 (session-3): stretch-producer pacing clock re-anchors at hold-release / pause-resume so armed decks never accrue owed-budget debt (tracks no longer run dry ~22s early, worsening per cycle); auto-DJ keep-alive treats HELD as live (Fix B); decode no-progress resync yields clean EOS (Fix A). desktopTest + jvmTest green; Oboe pull-model verified free of the desktop pacing bug; run log
- `d7baff3` — Story 5-4 closure + session-2 run log (2026-09-19 carryover): stale-waveform ghosting fail-closed on deck swap (each waveform fetch effect nulls the strip before the async sidecar read), sprint-status + 5-4 marked done, JLayer swapped to the com.googlecode.soundlibs fork (1.0.1.4); adds the session-2 diagnosis run log

## Notes
- Diagnostics intentionally kept running (`[OCBP-MIX]` setTempo log + `OCBP_DESKTOP_DIAG` writer diag) for the follow-up mix-initiation polish in upcoming stories.
- Follow-ups: transition envelope/precision polish (Epic 3/Story 3.4-style); folded-deck on-device vertical-budget check (Story 5-4 defer); workflow follows BMad SDD — later polish goes through story files, not this diagnosis path.