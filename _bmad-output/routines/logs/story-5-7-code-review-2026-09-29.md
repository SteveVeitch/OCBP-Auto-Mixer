# Run: Story 5.7 code-review remediation — 2026-09-29

## Summary
Closed Story 5.7's `bmad-code-review` cycle: triaged 4 review layers into 1 decision / 10 patches /
4 deferrals, took the owner's ruling on the one decision (fixed 160dp drag range), and applied all
11 resulting patches. The substantive find was a silent interaction regression the change itself had
disclaimed — making the crossfader's width call-site-owned made unfolded drag ~3x less sensitive than
folded — plus a record layer that had overstated its own coverage in three separate places. Added
5 regression tests (mutation-checked where they pin a constant) and finished with the full suite
green at 760/760, story and sprint tracker moved `review` -> `done`, pushed as `b8c9024`.

## Agents

### 🔧 primary agent (build)
**Tools used:** Edit (18×), Bash (~30×), Read (7×), Write (2×), Skill (1×)
**Files changed:** `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/Crossfader.kt`, `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MasterVolumeKnob.kt`, `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/FaderTapToSetTest.kt`, `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/WaveformMixMarkersTest.kt`, `_bmad-output/implementation-artifacts/5-7-crossfader-slim-stretched-centred-label.md`, `_bmad-output/implementation-artifacts/deferred-work.md`, `_bmad-output/implementation-artifacts/sprint-status.yaml`
**Commands run:** `git diff`/`status`/`log`/`add`/`commit`/`push`, `.\gradlew.bat :composeApp:desktopTest --rerun-tasks`, `.\gradlew.bat :sharedCore:jvmTest --rerun-tasks`, `.\gradlew.bat :platformAudio:desktopTest --rerun-tasks`, targeted `--tests` runs, `git diff --check`, U+FFFD scans

#### Actions
- Applied patch 1 (behaviour): added `CROSSFADER_DRAG_RANGE = 160.dp`; the two drag conversions now divide by it, mirroring `MasterVolumeKnob.KNOB_DRAG_RANGE`, so the unfolded and folded instances feel identical. Tap-to-set deliberately still divides by the real `widthPx`.
- Applied patches 2, 7, 8, 9, 10 (documentation only): corrected two KDoc paragraphs that asserted superseded 12dp/60dp numbers in the present tense; fixed `MasterVolumeKnob`'s `[Crossfader]`-width precedent, which the width change invalidated; corrected two sibling-control citations that were on the wrong axis (`EqFader`'s 48dp is a width, not a height); documented that the fill clamp is cosmetic here rather than a crash guard, and why.
- Applied patches 3, 4, 6, 11 (record corrections): struck the false "no test harness covers `MixerScreen`'s bottom bar" claim (`WaveformMixMarkersTest.RenderMixer` existed and renders the full screen in both fold states); struck the false claim that the human visual pass "closed" the coverage gap; reconciled the Debug Log's working-tree description with the Completion Note; fixed the `sprint-status.yaml` repair statistics, which were off by one in both directions.
- Wrote 5 new tests: AC-2 48dp touch floor, AC-1 structural split, AC-4 unfolded stretch, AC-5 label centring, and a 2D `hypot` slop-gate test closing a gap open since Story 2.21.
- Appended 4 pre-existing defects to `deferred-work.md` and settled one attribution empirically with a throwaway probe (deleted afterwards).
- Fixed a mis-indented block in `Crossfader.kt` introduced by my own comment insertion, then re-ran the suite to confirm.

#### Narrative
The review's real value here was not the code — the composable was correct on every literal AC — but the gap between what the change *claimed* and what it *did*. The stretch change quietly tripled drag gain's denominator, and the story file went further, explicitly denying that could happen. The fix the owner chose (decouple drag from width, as `MasterVolumeKnob` already does) is the smaller and more honest of the two options, since the alternative — keeping width-keyed drag — would have meant either a sensitivity regression or a second story.

The second theme was record honesty. The story claimed no layout harness existed while one was sitting in the same test source set, and claimed a human visual pass had closed a measurement gap that no eye can close. Both were corrected in favour of actually writing the assertions, which took about fifteen minutes and produced two of the five new tests. The remaining `hypot` slop constant is still unpinned and is recorded as open rather than quietly closed.

A recurring lesson worth keeping: the first version of the vertical-drag test asserted `values.isEmpty()` and failed, because crossing the 2D slop legitimately delivers `0f` when the horizontal delta is zero. The failure was the assertion being wrong, not the gate — the test now pins the absence of the *tap-to-set value* (`0.5`), which is the actual contract and is what distinguishes the `hypot` form from the regressed `abs(totalXDelta)` form.

## Test Results
✅ 760 passed, 0 failed (88 composeApp + 571 sharedCore + 101 platformAudio), all three modules
re-run with `--rerun-tasks` and verified non-UP-TO-DATE by result-XML timestamps.

One interim scare is worth recording: `MixerControllerTest` in `sharedCore` failed repeatedly with
`AssertionError: condition not met within 2000ms`, a *different* case each run. Ruled out as a
regression on three grounds — the diff touches zero `sharedCore` files, `sharedCore` has no
reference to `composeApp`, and a varying culprit is the signature of a timing flake. Confirmed by
re-running on a fresh JVM after the daemon was stopped: 571/571 green twice. Suspected cause was the
Gradle daemon's ~1h uptime across ~10 consecutive builds. Logged in the story as a watch item, not a
clean bill of health.

## Commits
- `b8c9024` Story 5.7 code-review closure (2026-09-29): drag gain decoupled from track width + 5 new guard tests

## Notes
- The user's OpenJDK processes were killed and opencode restarted mid-session because a Gradle call
  hung; all uncommitted work survived and verification was re-run from scratch afterwards.
- `deferred-work.md` carries 24 pre-existing U+FFFD characters (lines ~104-111) from an earlier
  session. Confirmed this session added zero (checked across all 500 added diff lines) but did not
  fix them — unrelated to this story, still worth a cleanup pass.
- Highest-value follow-up in the ledger: the folded crossfader overlay exactly covers the folded
  transport row, so Play/Skip/Stop are dead for the entire 5s auto-hide window after every swipe-up
  recall. Pre-existing since 5.6, but it makes a core control unusable on the Fold7's primary view.
