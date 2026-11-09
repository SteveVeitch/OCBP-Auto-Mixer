---
key: 5-1
title: "Progress-bar seek (tap + drag)"
epic: 5
status: done
baseline_commit: NO_VCS
---

# Story 5.1: Progress-bar seek (tap + drag)

As a user,
I want to tap or drag the progress bar to jump to any position in the current track,
So that I can quickly navigate to a specific section without waiting for playback to reach it.

## Acceptance Criteria

**Given** a track is loaded on a deck and the progress bar is visible,
**When** I tap anywhere on the progress line,
**Then** playback jumps to the tapped position within the track.

**When** I press and drag on the progress line,
**Then** a preview scrubber shows the target position and playback jumps on release.

**Given** the track is playing when a seek is requested,
**When** the seek completes,
**Then** playback continues from the new position with no audible glitch or dropout.

**Given** the track is paused when a seek is requested,
**When** the seek completes,
**Then** the deck remains paused at the new position.

**Given** the seek target is within the decode-ahead ring buffer's existing content,
**When** the seek is processed,
**Then** the ring buffer is flushed and the decoder is repositioned — no stale frames from the old position are played.

**Given** a track's beat grid has resolved and a mix window (16/32/64 bars) is selected,
**When** the progress bar is shown,
**Then** the section of the track from the predicted mix-start point through the track's end is highlighted in the same green used for the automation glow, so the user can see where the auto-mix engine will begin transitioning out before it happens.

## Tasks

- [x] Add `seekTo(outputFrame: Long)` to `TrackDecoder` interface
- [x] Implement `seekTo` in `WavTrackDecoder` (stream skip)
- [x] Implement `seekTo` in `Mp3TrackDecoder` (re-open + decode-and-discard skip)
- [x] Implement `seekTo` in `AndroidTrackDecoder` (MediaExtractor.seekTo + MediaCodec.flush)
- [x] Add `seekTo(targetFrame: Long)` to `Deck`
- [x] Add `DeckSeekRequested(deckId, targetFrame)` command variant
- [x] Handle `DeckSeekRequested` in `MixerReducer` (no state change; pass-through for exhaustiveness)
- [x] Add `onSeekRequested(deckId, frame)` to `MixerController`
- [x] Add `seekResetDeckPosition(deckId)` to `AudioEnginePort` interface
- [x] Implement `seekResetDeckPosition` in `DesktopAudioEngine` (ring clear + position reset + stretcher retire)
- [x] Implement `seekResetDeckPosition` in `OboeAudioEngine`/`OboeEngine` (native C++/JNI counterpart — Android has no seek path otherwise)
- [x] Make `ProgressLine` interactive: tap-to-seek + drag-to-scrub gesture
- [x] Add `onSeekRequested` callback parameter to `DeckColumn`, `MixerScreen`, wire through `App.kt`
- [x] Update `MixerReducerTest`/`DeckTest`/`MixerControllerTest` with dedicated seek coverage
- [x] Fix all test fakes (`FakeTrackDecoder`, `FakeAudioEnginePort` in `DeckTest`/`MixerControllerTest`/`MixCycleEngineTest`/`TrackAnalysisResolverTest`) for the new interface methods
- [x] Fix `FaderTapToSetTest`'s 6 `DeckColumn(...)` call sites for the new required parameter
- [x] **Post-ship bug fix 1:** `WavTrackDecoder.seekTo`/`Mp3TrackDecoder.seekTo` treated the target as RELATIVE-to-current-position instead of ABSOLUTE-from-track-start (on-device report: seeking ~10% forward caused genuine end-of-stream over a minute before the displayed total). Fixed via a cumulative `framesConsumedSoFar` counter + forward decode-and-discard delta / backward stream-reopen.
- [x] **Post-ship bug fix 2 (SUPERSEDED by fix 4, see below):** `onSeekRequested` interrupted the armed transition but never re-requested a mix cycle, permanently stalling the auto-DJ loop on any seek (on-device report: "the next tune did not mix in at all"). First attempt re-armed via `requestMixCycle` (mirroring `onSkip`) — this itself caused a NEW regression (fix 4).
- [x] **Post-ship bug fix 3:** `seekResetDeckPosition` reset the render-side audible-position counter to a bare `0` regardless of where the seek landed, desyncing it from the track's own beat-grid anchor (`BarPhaseMath` reads that counter as "frames since track start"). Fixed by threading the tempo-converted target frame through `AudioEnginePort.seekResetDeckPosition(deckId, audibleTargetFrame)` end-to-end (Desktop + Android native).
- [x] Added `DesktopDecodePortTest` regression coverage proving absolute (not relative) forward AND backward seeking on a real decoded WAV fixture.
- [x] **Post-ship bug fix 4 (supersedes fix 2):** fix 2's discard-and-re-pick recovery unconditionally threw away an already-loaded/primed candidate on the OTHER deck on every seek (on-device report: "seek stops the next track from loading ready for mix"). Fixed by removing `interruptArmedTransition()`/the re-pick entirely — once fix 3 correctly re-anchors the audible position, an in-flight armed transition's `awaitAudibleBoundary` self-corrects on its own next poll tick, so nothing needs cancelling. Added a PLAYING/PAUSED precondition (guards the held/primed-deck pre-decode edge case too) and a regression test proving the other deck's candidate survives a seek.
- [x] **Feature addition — mix-start preview:** added `TransitionPlanner.previewMixStartFrame` (pure function, computes the same latest-viable-boundary search `armCommittedTransition` performs, from track-start against the full duration) and used it in `ProgressLine` to highlight the track's predicted mix-start-to-end section in `AccentActive` green (the same color the automation glow uses), keyed on the live `mixWindowBars` selection.

## Dev Agent Record

**Implementation summary:** Wired seek end-to-end through every architectural layer:
`TrackDecoder.seekTo` (platform decoders) → `Deck.seekTo` (stops decode-ahead, reposition,
resumes if was playing) → `Command.DeckSeekRequested` (pure pass-through, AD-3 discipline) →
`MixerController.onSeekRequested` (orchestrates the deck + `AudioEnginePort.seekResetDeckPosition`
render-side flush, interrupts any armed transition) → `ProgressLine`'s new tap/drag gesture
(48dp touch target, same technique as `TempoSlider`/`EqFader`) → `DeckColumn`/`MixerScreen`/`App.kt`
callback threading.

**Desktop decode implementation:** WAV seeks via `AudioInputStream.skip()` (byte-accurate).
MP3 has no random-access API in JLayer, so it decode-and-discards frames until the accumulated
output reaches the target — correct but O(target position), acceptable since it runs on the
IO thread, never the real-time callback.

**Android decode implementation:** Native `MediaExtractor.seekTo(timeUs, SEEK_TO_CLOSEST_SYNC)`
+ `MediaCodec.flush()` — the friendlier platform path, O(1) relative to target position.

**Android native engine:** Added `OboeEngine::seekResetDeckPosition` (C++) mirroring
`clearDecodedTrackSource` exactly (ring clear, audible-position reset, EQ/stretcher reset) but
deliberately NOT touching `mUsingDecodedTrackSource` — the deck stays engaged in the render
graph through the reposition. Wired through `OboeEngineJni.cpp` and `OboeAudioEngine.kt`.

**Notable review-cycle fix (not part of the original plan):** the first draft of the new
`MixerControllerTest` seek tests called `onTrackTap` with the default (no-tag) `FakeTagExtractor`,
which triggers a real background BPM-detection job on the shared, single-threaded, module-level
`ANALYSIS_DISPATCHER` (one dedicated thread for the entire JVM test process). Since those tests
never waited for or cancelled that job, it kept running after the test returned, starving four
*unrelated, pre-existing* tests that also depend on that same shared dispatcher completing within
their own bounded `waitUntil` timeouts — a real, reproducible regression (confirmed via `git
stash` bisection), not pre-existing flakiness. Fixed by using the existing `tagAnalyzedExtractor()`
helper (a tag hit takes the Instant path, never touching the analysis lane) and by explicitly
`deck.stop()`-ing the ring-full-parked decks at the end of each new test so they don't leave a
permanently-spinning daemon thread behind for the rest of the suite. Verified via two consecutive
full clean `:sharedCore:jvmTest` runs (473 tests, 0 failures each) after the fix.

**Verification performed:**
- `:sharedCore:jvmTest` — full suite, 473 tests, 0 failures (run twice for stability)
- `:composeApp:desktopTest` — full suite, 0 failures
- `:platformAudio:desktopTest` — full suite (incl. new seek-regression tests), 0 failures
- `:composeApp:compileTestKotlinDesktop`, `:platformAudio:compileKotlinDesktop` — clean compile
- Android/Oboe native path (`OboeEngine.cpp`/`.h`, JNI) implemented by mirroring the existing
  `clearDecodedTrackSource` pattern exactly; not build-verified in this session (no Android NDK
  toolchain invoked) — flagged for verification on a real device/emulator build.

## Post-Ship Bug Fixes (on-device report, same session)

On-device testing surfaced two real bugs the architecture-level tests (which use a correctly-
behaving `FakeTrackDecoder`) could never have caught, since the bugs lived in the REAL desktop
decoder implementations and in `MixerController`'s auto-DJ control flow:

**Bug 1 — decoder seek was relative, not absolute (`DesktopDecodePort.kt`).**
`WavTrackDecoder.seekTo`/`Mp3TrackDecoder.seekTo` had no notion of "how far the stream cursor
already is" — a `seekTo(T)` called after the deck had already decoded `M` frames landed the
underlying stream at `M + T`, not `T`. Reported symptom: seeking ~10% forward mid-track caused
genuine end-of-stream more than a minute before the progress line's displayed total (algebraically,
the final EOS position converges on `totalFrames − M`, independent of the seek target — matching
what was observed). Fixed by tracking a cumulative `framesConsumedSoFar` counter (incremented
inside `decodeNextChunk`, the single frame-producing method both normal playback and seek discard
share) and computing the correct relative delta; a target BEHIND the current position re-opens the
underlying stream from byte 0 (`AudioInputStream`/JLayer's `Bitstream` cannot rewind). Proven by two
new `DesktopDecodePortTest` cases that decode a known amount first, then seek forward/backward to an
absolute target and assert the remaining decodable content matches `totalFrames − target` (not the
overshot `totalFrames − (alreadyConsumed + target)`).

**Bug 2 — a seek permanently stalled the auto-DJ loop (`MixerController.onSeekRequested`).**
`armCommittedTransition`'s own KDoc documents that it "runs inside `mixCycleJob`" — the SAME
coroutine that, on natural completion, calls `maybeContinueAutoDjLoop` to keep the auto-DJ loop
running. `onSeekRequested` called `interruptArmedTransition()` (which cancels `mixCycleJob`) but,
unlike `onSkip`/`onForceTrack`, never called `requestMixCycle` again. Since a mix cycle is armed-
and-awaiting-boundary for most of a track's mix window, a seek landing in that window silently and
permanently killed the loop — reported symptom: "the next tune did not mix in at all." Fixed by
re-requesting a mix cycle (mirroring `onSkip`'s exact "discard the freed deck's stale candidate,
then re-pick" recovery) when auto-DJ is engaged and the seek targets the currently-PLAYING deck.

**Bug 3 — seek reset the audible position to `0` instead of the seek target, desyncing the beat
grid (`AudioEnginePort.seekResetDeckPosition`).** Found while fixing Bug 2: `BarPhaseMath`'s bar-
boundary math is keyed off `audiblePositionFrames`, interpreted as "frames since track start" (the
same space `BeatGrid.startFrame` lives in). The original `seekResetDeckPosition(deckId)` always
reset that counter to `0`, identical to a fresh track load — correct for a genuinely new track, but
wrong for a mid-track seek, where the grid's anchor is unchanged and the counter must reflect where
in the track playback actually resumed. Any transition re-armed after Bug 2's fix would have been
mistimed relative to the track's real remaining runway. Fixed by threading the seek target through
`AudioEnginePort.seekResetDeckPosition(deckId, audibleTargetFrame)`, tempo-converted at the call
site in `onSeekRequested` (`Deck.positionFrames` lives in pre-stretch SOURCE-frame space;
`audiblePositionFrames` is POST-stretch — the exact same `frame / tempo` conversion
`armCommittedTransition` already uses for `totalFrames`), implemented end-to-end in both
`DesktopAudioEngine` and the Android native `OboeEngine`/JNI path.

**Verification performed for the post-ship fixes:**
- `:sharedCore:jvmTest` — full suite, 0 failures (re-verified after fixes)
- `:composeApp:desktopTest` / `:platformAudio:desktopTest` — 0 failures
- New `DesktopDecodePortTest` cases (forward + backward absolute seek) — pass with the fix,
  confirmed to fail against the pre-fix code (observed value ~87,803 vs. expected-absolute ~91,000
  vs. the relative-bug value ~70,520 — clearly discriminating)
- Bug 2/3 fixes are control-flow/coordinate-space corrections verified by code inspection and the
  existing `onSeekRequested`/`armCommittedTransition` test coverage; no new dedicated auto-DJ-loop-
  survives-a-mid-transition-seek integration test was added in this pass — flagged as a good
  candidate for a follow-up `MixerControllerTest` case exercising a full arm → seek → re-arm cycle.

## Post-Ship Bug Fix Round 2 (on-device report: "seek stops the next track from loading ready for mix")

Bug 2's own fix (above) introduced a NEW regression, caught on a second on-device pass: it
unconditionally called `completeStopDeckCore(freedDeckId)` — discarding whatever was ALREADY
loaded/primed on the other deck (even a fully-armed candidate seconds from mixing in) — and then
forced a brand-new pick from scratch via `requestMixCycle` on literally every seek. Repeated
seeking (natural while testing/using the feature) meant the freed deck's candidate could be thrown
away and re-picked over and over, never settling into "ready."

**Root-cause reconsideration:** `armCommittedTransition`'s `awaitAudibleBoundary` polls
`AudioEnginePort.audiblePositionFrames` on a live loop with **no monotonic-forward assumption** —
it simply re-reads the current value every poll tick and compares it to a static target frame.
Once Bug 3's fix makes `seekResetDeckPosition` re-anchor that counter to the CORRECT (tempo-
converted) seek target instead of a bogus `0`, any in-flight pick/arm/await for a transition
naturally self-corrects on its very next poll: a forward seek past a boundary makes the await
return immediately (the mix happens right away — arguably the correct outcome for jumping past
the mix point); a backward seek simply extends the real-time wait. **Nothing needed cancelling or
re-picking in the first place** — Bug 2's `interruptArmedTransition()` call, and everything
downstream of it, was solving a problem that Bug 1 + Bug 3's fixes had already made moot.

**Fix:** removed `interruptArmedTransition()` and the discard-and-re-pick recovery entirely from
`onSeekRequested`. Added a narrower, more correct precondition instead: only a deck reporting
PLAYING or PAUSED is seeked (a STOPPED-but-loaded deck is either idle or — Story 2.9 — a
primed/held auto-DJ candidate silently pre-decoding for the next transition, whose progress line
shows 0:00 the entire hold; `Deck.seekTo` unconditionally stops the decode-ahead thread and only
restarts it when the deck WAS playing, so seeking a held deck would have silently killed its
pre-decode fill — a latent edge case this guard closes as a side effect).

**New regression test:** `onSeekRequested never touches the OTHER deck's loaded candidate` —
loads both decks, engages auto-DJ, seeks DECK_1, and asserts DECK_2's `nowPlayingTrackId`/
`transportState` are untouched and `clearDecodedTrackSource(DECK_2)` was never called. This
directly encodes the reported symptom and would have failed against Bug 2's original "fix."

**Verification performed for round 2:**
- `:sharedCore:jvmTest` (targeted `MixerControllerTest`, then full suite) — 0 failures
- `:composeApp:desktopTest` / `:platformAudio:desktopTest` — 0 failures (full suite, `--rerun-tasks`)

## Feature Addition: Mix-Start Position Preview

Follow-up request in the same session: show WHERE on the progress bar the auto-mix engine will
begin transitioning out of the currently-loaded track, given the live mix-window (16/32/64 bars)
selection, highlighting that section (mix-start → track-end) in the same green
(`UiColors.AccentActive`) the automation glow already uses elsewhere in the app.

**Design:** rather than duplicating `TransitionPlanner`'s bar-boundary search logic in the UI
layer (which would risk drifting out of sync with the real engine's own choice), a new pure
function — `TransitionPlanner.previewMixStartFrame(grid, tempo, totalSourceFrames, mixWindowBars)`
— reuses `planTransition` directly, called with `playingAudibleNow = 0` against the track's FULL
audible-space duration. This is not an approximation: `MixerController.armCommittedTransition`
itself only ever calls `planTransition` once per track, at the moment the previous transition just
completed and the new track has only just started playing (its own audible position is near-zero
then) — so the preview and the real engine's eventual choice are computed identically, just at
different times. The function owns both SOURCE↔AUDIBLE frame-space conversions (`Deck.positionFrames`/
`totalFrames` are pre-stretch SOURCE frames; `planTransition`/`BarPhaseMath` work in POST-STRETCH
"audible" frames — the same split `MixerController.onSeekRequested`'s own KDoc documents) so UI
callers never have to reason about tempo scaling themselves.

**Rendering:** `ProgressLine` draws the green mix-zone band as a sibling `Box` UNDER the existing
position fill, aligned to the track's own END (`Alignment.CenterEnd`, spanning
`1f - mixStartFraction` of the width) so it always reaches through to the track's end regardless of
window length. The ordinary orange/pink position fill is drawn on top, aligned to the START — so
the UNPLAYED portion of the mix zone shows green, and once playback reaches it the fill naturally
overlays it (consistent with how the fill already behaves everywhere else on the bar). The
computation is `remember`-keyed on `(grid, tempo, totalFrames, mixWindowBars, seekable)` —
deliberately NOT on `state.positionFrames`, which ticks ~5×/second via the transport-sync loop and
has no bearing on the result (the search always starts from "now = 0"); recomputing a bar-boundary
search that often for no reason would be wasted CPU on every recomposition.

No highlight is shown while the track's beat grid hasn't resolved yet (analysis pending/failed —
`state.beatGrid == null`) or the duration/tempo/window are degenerate — `previewMixStartFrame`
returns `null` in all of these, and `ProgressLine` treats `null` as "nothing to draw," never a
zero-position guess.

**New/changed files:** `TransitionPlanner.kt` (new function), `TransitionPlannerTest.kt` (4 new
tests, hand-computed against the same fixture conventions the file already uses — including one
that verifies the SOURCE↔AUDIBLE conversion at a non-identity tempo, where the grid's own effective
beat spacing scales too, not just the total duration), `DeckColumn.kt` (`ProgressLine` gains a
`mixWindowBars: Int` parameter and the green-band rendering), `MixerScreen.kt` (threads
`mixWindowBars` to all 3 `DeckColumn` call sites — it already had the value for `MixWindowButtons`),
`FaderTapToSetTest.kt` (6 call sites updated for the new required parameter).

**Verification performed:**
- `:sharedCore:jvmTest` — full suite, 0 failures (new `TransitionPlannerTest` cases included)
- `:composeApp:desktopTest` / `:platformAudio:desktopTest` — 0 failures
- Compile-verified for `composeApp`/`platformAudio` desktop targets; Android compile not
  re-verified in this pass (no NDK/Android toolchain invoked this session) — this feature is
  Kotlin/Compose-only (no native/JNI surface), so the existing Android compile risk is unchanged
  from earlier in this story.

## File List

**Production:**
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/DecodePort.kt`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/AudioEnginePort.kt`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerReducer.kt`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/TransitionPlanner.kt`
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/audio/Deck.kt`
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`
- `platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopDecodePort.kt`
- `platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt`
- `platformAudio/src/androidMain/kotlin/com/ocbpautomixer/audio/AndroidDecodePort.kt`
- `platformAudio/src/androidMain/kotlin/com/ocbpautomixer/audio/OboeAudioEngine.kt`
- `platformAudio/src/androidMain/cpp/OboeEngine.h`
- `platformAudio/src/androidMain/cpp/OboeEngine.cpp`
- `platformAudio/src/androidMain/cpp/OboeEngineJni.cpp`
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt`
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt`
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt`

**Tests:**
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/audio/DeckTest.kt`
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerReducerTest.kt`
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt`
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixCycleEngineTest.kt`
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolverTest.kt`
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/FaderTapToSetTest.kt`
- `platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/DesktopDecodePortTest.kt`

## Change Log

| Date | Change |
|------|--------|
| 2026-09-10 | Story created |
| 2026-09-11 | Implemented end-to-end (decoder seek, Deck, command pipeline, controller, audio engine ports incl. Android native, interactive UI gesture); full test suite green |
| 2026-09-11 | Post-ship bug fixes from on-device report: absolute (not relative) desktop decoder seeking; auto-DJ loop re-arms after a seek; render-side audible position reset to the tempo-converted target instead of 0 |
| 2026-09-11 | Post-ship bug fix round 2 (on-device report: seek stopped the next track from loading ready for mix): removed the round-1 discard-and-re-pick recovery entirely (it was itself the cause) — an in-flight armed transition now self-corrects once the audible position is reset correctly; added a PLAYING/PAUSED-only precondition and a regression test |
| 2026-09-11 | Feature addition: mix-start position preview — progress bar highlights the predicted mix-start-to-end section in the automation-glow green, driven by a new pure `TransitionPlanner.previewMixStartFrame` reusing the real engine's own boundary search |
| 2026-11-09 | Closed review → done by owner decision: the seek silence gap is ACCEPTED as-is; UI-thread seek and failed-seek inconsistency findings dismissed as no longer an issue; the batch-review defers (desktop ring race, Android seek device verification, UI gesture test) stand |

### Review Findings (2026-10-28)

- [x] [Review][Patch] Seek runs synchronously on the UI thread — the progress-line callback calls `onSeekRequested` directly; `Deck.seekTo` joins the decode thread (bounded wait) and desktop MP3 seek re-decodes-and-discards from file start, freezing the UI for long tracks/late seeks [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt:523] RESOLVED 2026-11-09 (owner): closed/ignored as no longer an issue.
- [x] [Review][Decision] Seek on a PLAYING deck produces a silence gap — the ring is flushed and decode stopped before the decoder repositions, so the render side underruns until refill; violates AC "no audible glitch or dropout". Accept brief gap, or pre-fill before swapping / short fade-out-in? — [sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/audio/Deck.kt:360] RESOLVED 2026-11-09 (owner): accept the brief silence gap as-is.
- [x] [Review][Patch] Seek failure leaves an inconsistent deck — `Deck.seekTo` sets STOPPED with ring already flushed but keeps the decoder and never dispatches/clears state, so the UI can show PLAYING/old position until the next sync with no audio [sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/audio/Deck.kt:370] RESOLVED 2026-11-09 (owner): closed/ignored as no longer an issue.
- [x] [Review][Defer] Ring `clear()` from the control thread while the render thread consumes [platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt:648] — deferred, SPSC ownership race; no observed failure, needs an engine-side flush flag design
- [x] [Review][Defer] Android native seek path never build/device-verified per Dev Agent Record [platformAudio/src/androidMain/cpp/OboeEngine.cpp:1] — deferred, needs Fold7 instrumented run
- [x] [Review][Defer] No UI test for tap/drag gesture → seek frame mapping [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt:1151] — deferred, controller/Deck seek covered; gesture math untested
