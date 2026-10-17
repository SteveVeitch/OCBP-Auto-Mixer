---
title: 'Track tap loads stopped — auto-mix or user owns playback start'
type: 'feature'
created: '2026-10-15'
status: 'done'
review_loop_iteration: 0
baseline_commit: '5c683fc980661af0282645e94bb87a15ebab3807'
context: []
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** Selecting a new track on either deck starts playback immediately, regardless of AUTO MIX being engaged or not (MixerController.onTrackTap dispatches DeckPlaying and calls deck.play() after every successful load).

**Approach:** A new-track tap only LOADS (track loaded, transport STOPPED, no sound). When AUTO MIX is engaged the engine owns the start: it arms the manual selection as the next track and blends it in at the next bar boundary when a reference deck is playing, or starts it directly (then seeds the loop) when nothing is playing. When AUTO MIX is disengaged nothing auto-starts — the user starts the track (per-deck START or re-tap toggle). The idle-mixer "tap auto-engages AUTO MIX" bootstrap is removed; engagement happens only via the AUTO MIX toggle (Story 5.10).

## Boundaries & Constraints

**Always:**
- A new-track tap never calls `deck.play()` / never dispatches `DeckPlaying`; the deck projects STOPPED with now-playing identity intact (title/BPM shown, Play icon).
- Render safety: after load the decoded source is engaged with `setDecodedSourcePaused(true)` before `useDecodedTrackSource`; every start pairs unpause with `deck.play()` (onPlayPause, arm release).
- AUTO MIX engaged + other deck PLAYING → the tapped deck is primed (HELD), an override `MixPlan` is recorded (MatchType.OVERRIDE, same construction as the force-track path), and `armCommittedTransition` blends it at the next bar boundary with the normal envelope + tempo lock. Never an immediate cut.
- AUTO MIX engaged + no deck playing (toggle-on-then-load first track; tapping the currently-playing deck mid-set) → the engine starts the tapped track immediately (unpause+play+DeckPlaying, `autoDjSetHasStarted = true`) and the first auto pick runs after the existing pick grace with live re-checks.
- AUTO MIX engaged + other deck PAUSED (user tending) → load stopped only; no arm, no start, no loop seeding.
- AUTO MIX disengaged → a tap never engages auto-mix; user starts via per-deck START (`onStartStop`) or re-tapping the same track (same-track play/pause toggle kept).
- `autoDjSetHasStarted` is no longer set on load; the both-stopped sweep re-marks it when a deck is live. Engaged + a loaded-stopped deck + nothing playing must STAY engaged (no 200 ms disengage flash).
- `onForceTrack`'s no-playing fallback (which routes through `onTrackTap`) inherits the engaged auto-start, preserving "force plays now".

**Ask First:**
- Removing the `autoDjBootstrapEnabled` constructor seam and its production wiring (MainActivity.kt, main.kt).
- Any test whose intent cannot be preserved under the new semantics (most are fixable with a tap-then-play helper).
- Any temptation to also relax Story 2.20's `deckTransportControlsEnabled` gate (requires bpm/beatGrid) — NOT in scope; an analysis-failed track is startable only by re-tap.

**Never:**
- No new user-facing setting/knob for this behavior.
- No changes to picker/commit logic, envelopes, scheduling, crossfader, skip, or session-restore contracts (HELD/SessionEpochMapper untouched).
- No UI layout changes.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|----------|--------------|---------------------------|----------------|
| Tap, AUTO MIX off, idle mixer | New track tapped on either deck | Deck loads, identity set, transport STOPPED, silence; auto-DJ stays disengaged | Load/canLoad failures unchanged (message, no state change) |
| Re-tap same loaded track | Tap already-loaded track | Play/pause toggle via onPlayPause (unchanged) | N/A |
| Tap, AUTO MIX on, other deck PLAYING | Mid-set tap on the free deck | Tapped deck primed HELD, override plan recorded; blend at next bar boundary | Missing playing-deck grid → existing degrade path (immediate start) |
| Tap, AUTO MIX on, nothing playing | Toggle-on then load; or tap on the playing deck | Engine starts the tapped track; first auto pick after pick grace | Refused/failed cycle → existing retry/degrade paths |
| Tap, AUTO MIX on, other PAUSED | User paused the set, taps other deck | Loaded stopped; nothing else happens | N/A |
| Loaded-stopped, no action | AUTO MIX engaged, all decks not playing | Auto-DJ remains engaged across sweeps | N/A |
| Tap mid armed-transition | Tap while a candidate is armed | Existing interrupt + HELD release, then rows above apply | N/A |

</frozen-after-approval>

## Code Map

- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` -- onTrackTap (821-975) loses auto-play + wasIdleMixer; maybeEngageAutoDj (2626-2683) becomes the engaged-only handler; reuses startHeldDeck (2499), armCommittedTransition (2106), interruptArmedTransition (2865), grace-pick (2653-2681).
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerReducer.kt` -- DeckTrackLoaded (161-194) also sets transportState = STOPPED (identity retained).
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixCycleEngine.kt` -- force-track block (174-231) supplies the plan-construction/record to reuse for manual-override recording.
- `composeApp/src/androidMain/.../MainActivity.kt`, `composeApp/src/desktopMain/.../main.kt` -- remove autoDjBootstrapEnabled wiring.
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` -- ~50 tests seed a playing deck via onTrackTap (need tap-then-play); 12 bootstrap tests rewritten; new tests for the matrix.
- `platformAudio/src/desktopTest/.../DesktopAudioEngineTest.kt` -- loaded-stopped deck underrun check.

## Tasks & Acceptance

**Execution:**
- [ ] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerReducer.kt` -- on DeckTrackLoaded also set transportState = STOPPED -- so store truth is immediate (no up-to-200 ms lying PLAYING on a replaced deck); arm path unaffected (its freed deck is already STOPPED in store).
- [ ] `sharedCore/src/jvmAndAndroidMain/.../MixerController.kt` -- rework onTrackTap's post-load block: keep DeckTrackLoaded + publishScheduleIfDue + analysis child; order setDecodedSourcePaused(true) then useDecodedTrackSource; delete DeckPlaying/deck.play()/autoDjSetHasStarted/wasIdleMixer -- this is the load-stopped behavior itself.
- [ ] `sharedCore/src/jvmAndAndroidMain/.../MixerController.kt` -- replace maybeEngageAutoDj with handleManualLoadWhileEngaged (engaged-only: arm-as-next / engine-start+grace-seed / nothing-if-other-PAUSED); remove autoDjBootstrapEnabled seam, keep autoDjPickGraceMs -- implements the ownership rules; keeps both-stopped engaged (no flash).
- [ ] `sharedCore/src/jvmAndAndroidMain/.../MixerController.kt` -- add armManualSelection: prime the already-loaded deck (HELD), build+record override MixPlan (reuse force-track construction), call armCommittedTransition -- manual picks become first-class recorded decisions (AD-6) with beat-matched blends (FR-3.4).
- [ ] `composeApp/src/androidMain/.../MainActivity.kt` + `composeApp/src/desktopMain/.../main.kt` -- drop autoDjBootstrapEnabled arguments -- seam removed.
- [ ] `sharedCore/src/jvmTest/.../MixerControllerTest.kt` -- add a tap-and-play test helper; update the tap-seeded suite; rewrite the 12 auto-DJ-bootstrap tests to toggle-first semantics; add tests: tap loads stopped (off), tap never engages (off), engaged+reference arms/blends, engaged+no-reference engine-starts, engaged+other-PAUSED does nothing, loaded-stopped stays engaged -- regression net for the new contract.
- [ ] `platformAudio/src/desktopTest/.../DesktopAudioEngineTest.kt` -- a loaded, source-engaged, paused deck accumulates no underruns and never advances audiblePositionFrames -- guards the render-safety rule.

**Acceptance Criteria:**
- Given AUTO MIX disengaged, when a library track is tapped on either deck, then the deck shows the track with transport STOPPED and no audio plays, and auto-DJ never becomes engaged from the tap.
- Given AUTO MIX engaged with the other deck PLAYING, when a new track is tapped, then the tapped deck does not play immediately; it is primed as the next track and blends in at the next bar boundary with the normal volume envelope and tempo lock.
- Given AUTO MIX engaged and no deck playing, when a new track is tapped, then the engine starts that track and the loop's first auto pick occurs after the pick grace.
- Given AUTO MIX engaged and a loaded-stopped deck, when the 200 ms sweeps run, then auto-DJ stays engaged until the user starts or stops a deck.
- Given the updated test suites, then `:sharedCore:jvmTest`, `:platformAudio:desktopTest`, and `:composeApp:desktopTest` all pass.

## Spec Change Log

## Design Notes

- `setDecodedSourcePaused(true)` at load is mandatory: the render writer gates only on (usingDecodedTrackSource, decodedSourcePaused) and has no transport knowledge — an engaged source with an empty ring and paused=false counts an underrun every chunk (the documented held-candidate bug, sprint-change-proposal-2026-09-09.md).
- Arming reuses `armCommittedTransition` directly on the already-loaded deck (the tempo re-anchor at 3002 is the existing precedent) instead of re-running `runCycle(forceTrackId)`, which would pointlessly clear+reload the same track.
- Re-tap toggle doubles as the escape hatch for any deck the user wants to start manually without the START button (e.g. analysis-failed track with the Story 2.20 button gate still disabled).

## Verification

**Commands:**
- `.\gradlew.bat :sharedCore:jvmTest` -- expected: all pass (updated suite).
- `.\gradlew.bat :platformAudio:desktopTest :composeApp:desktopTest` -- expected: all pass.
- `.\gradlew.bat :sharedCore:compileDebugKotlinAndroid :composeApp:assembleDebug` -- expected: compiles (Android wiring) with JAVA_HOME pinned to the Gradle-provisioned JDK 17.

**Manual checks (if no CLI):**
- Desktop app, AUTO MIX off: tap a library track on Deck 1 → track name/time shown, Play icon, silence; press START → plays.
- AUTO MIX toggle on (both stopped), tap a track → it starts by itself and the set continues hands-free.
- Mid-set with AUTO MIX on, tap a track on the free deck → nothing audible until the next transition, which blends the tapped track in.

## Suggested Review Order

**Load-stopped: the behavior itself**

- A tap now delegates to a shared load helper with `startWhenLoaded = false` — the entry point of the whole change.
  [`MixerController.kt:843`](../../sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt#L843)

- `loadTrack` engages the decoded source PAUSED before use, projects identity STOPPED, and only plays when `startWhenLoaded`.
  [`MixerController.kt:867`](../../sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt#L867)

- `DeckTrackLoaded` now also sets `transportState = STOPPED` so store truth is immediate on a replaced deck.
  [`MixerReducer.kt:166`](../../sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerReducer.kt#L166)

**AUTO MIX ownership of the start**

- One engaged-only decision: arm-as-next (other PLAYING) / engine-start (nothing playing) / nothing (other PAUSED).
  [`MixerController.kt:2703`](../../sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt#L2703)

- Engine-start path: unpause + play + `DeckPlaying`, then seed the loop after the pick grace.
  [`MixerController.kt:2791`](../../sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt#L2791)

- `armManualSelection` primes the already-loaded deck HELD and records an override MixPlan (reuses the force-track construction).
  [`MixerController.kt:2839`](../../sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt#L2839)

- Never-disengage guard: a pending load/analysis job suppresses the both-stopped sweep for the whole load window.
  [`MixerController.kt:1242`](../../sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt#L1242)

**Force-track "plays now" preserved (FR-3.6)**

- `onForceTrack`'s no-playing fallback routes by engagement: tap-path when engaged, load-and-play when not.
  [`MixerController.kt:1518`](../../sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt#L1518)

- `manualOverrideOutcome` is the shared plan-construction/record reused by both the manual and force paths.
  [`MixCycleEngine.kt:354`](../../sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixCycleEngine.kt#L354)

**Bootstrap seam removal**

- `autoDjBootstrapEnabled` wiring dropped from the Android root.
  [`MainActivity.kt:136`](../../composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt#L136)

- and from the desktop root.
  [`main.kt:161`](../../composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt#L161)

**Tests**

- New matrix regression: tapping the only live deck stays engaged and engine-starts the tap.
  [`MixerControllerTest.kt:3489`](../../sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt#L3489)

- `tapEngineStart` / `waitUntil` harness the rewritten tap suite rides on.
  [`MixerControllerTest.kt:2246`](../../sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt#L2246)

- `FakeDetectionPort.delayMs` makes the load+analysis window deterministic (keep fixtures short — the lane is shared).
  [`MixerControllerTest.kt:197`](../../sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt#L197)

- Reducer + engine + desktop-engine unit coverage for the new semantics.
  [`MixerReducerTest.kt:35`](../../sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerReducerTest.kt#L35)
  [`MixCycleEngineTest.kt:870`](../../sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixCycleEngineTest.kt#L870)
  [`DesktopAudioEngineTest.kt:157`](../../platformAudio/src/desktopTest/kotlin/com/ocbpautomixer/audio/DesktopAudioEngineTest.kt#L157)
