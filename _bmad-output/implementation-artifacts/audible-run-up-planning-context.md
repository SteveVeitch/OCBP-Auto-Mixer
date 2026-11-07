# Audible run-up planning context — 2026-10-31

Baseline: `93f2410ba18f5bfbf4258b8e75986bd0b5f6a0d7`, clean when exploration began. This is read-only planning context, not a declaration that the timing changes are implemented or ready.

## Confirmed owner decisions

- Both Windows and Fold7.
- Incoming intro/run-up is audible during the blend, not a silent pre-roll until the marker.
- Extend when needed for long run-ups, starting earlier where possible while retaining the outgoing safe Mix-Out Point.
- Preserve the approved UI and picker/analysis/tag behavior.

The Windows records in `../test-artifacts/mix-run-up-investigation-2026-10-31.md` are scheduled decisions, not proof every plan completed audibly.

## Original canonical conflict — planning reconciliation applied 2026-10-31

- `_bmad-output/planning-artifacts/architecture/architecture-OCBP Auto Mixer-2026-08-13/ARCHITECTURE-SPINE.md`, AD-28: transition start is phrase-aligned, latest viable compressed phrase can win, Mix-Out is a ceiling.
- `_bmad-output/planning-artifacts/prds/prd-OCBP Auto Mixer-2026-10-18/prd.md`, FR-5/glossary/SM-2: phrase alignment measures transition start, not an interior steady-beat point.
- Arbitrary off-grid run-up generally cannot make both an earlier audible start and the first steady downbeat fall on outgoing phrase boundaries. The owner's requested earlier audible blend therefore needs an explicit meaning/precedence amendment, not a silent field reinterpretation.
- Use `bmad-correct-course` proposals and the canonical PRD/architecture/epic workflows for reconciliation. Do not hand-edit epics or synthesize the missing SDD-GATE.

**Current position:** Steve approved all four edits and the complete live-only proposal; agreed
PRD/AD-28/UX/epic planning and backlog registration are now applied through BMad. The original
conflict descriptions above record the pre-amendment baseline, not an active contradictory rule.
Concrete7.4 delivery/origin/data design and architecture review remain prerequisites before code.

## Proposed timing definitions

For a fresh incoming file at a known committed tempo:

```text
R = incoming remaining run-up converted once to audible frames
W = selected 16/32/64 bars in outgoing audible frames
A = incoming steady downbeat aligned to outgoing phrase/bar
S = A − R                  audible intro/blend start
D = max(W, R)              full/extended audible duration
E = S + D ≤ C              outgoing handoff by safe ceiling
```

Search full/extended phrase fits first, latest-first within that class; then full/extended bar fits. Only then consider compression. A long run-up can end at the first steady beat, but never before it when a safe fit exists. No new post-beat minimum is inferred from the owner's words.

Impossible constraints must be explicit: a passed ceiling cannot be satisfied retroactively, and `max(end, now+240)` must not pretend to create safe runway. Preserve survival with a recorded shortening/alignment/ceiling-miss reason rather than claiming all guarantees were met.

## Scheduling and pattern files

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/StructureAwareTransitionPlanner.kt` — latest four-bar phrase acceptance currently precedes earlier full fits; prompt floor can overrun an imminent ceiling.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/TransitionPlanner.kt` — `TransitionPlan`/`TransitionPhase` field meanings, outgoing audible versus incoming-local coordinates; degraded MVP plan can overrun decoded end.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/TransitionPatterns.kt` — classic linear single phase; eased and bass-swap use two half-window phases. Bass-swap also moves bass EQ (incoming0.4, exchanged toward/from0.5). Scale complete gain **and** EQ curves over the audible duration; do not merely remove one gain shift or add a tiny parity-jump prelude.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/BarPhaseMath.kt` — source48kHz to audible conversion, anchors and bar selection; no new coordinate convention.

## Controller/origin/delivery findings

`sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`, especially2547–2811,2963–3048,3539–3677:

- Current shifted incoming ramps assume file-head playback, local render position0, and release exactly at boundary−preRoll.
- `prime()`/`play()` do not reset render position; clearing the source does. Late/advanced/re-armed positions can evaluate new ramps halfway through or past their ends.
- `awaitAudibleBoundary` returns normally on stall/EOS without reaching the target; callers need distinct reached/late/stalled/EOS handling.
- Held re-arm dispatches `DeckTrackLoaded`, resetting tempo even when relock=false. After incoming starts, tempo changes currently revoke envelopes and stop the old outgoing deck; audible run-up makes this an especially premature handoff.
- Capture genuine paired origins and elapsed blend progress; incoming phase coordinates are incomingOrigin+elapsed, not R+elapsed. Re-anchor remaining distances only; never reprice consumed tempo history or double-apply jog shift.
- Existing phase start, phase publication and EQ writes depend on a default250ms control cadence. The current snapshot stores one gain ramp/deck and static EQ coefficients, not a complete autonomous phase program. A strict frame-delivery claim therefore needs bounded precommitted targets rather than new or inherited deadline polling.
- Per-control resume must preserve held values and original endpoints. The exploration found broader existing gain/EQ hand-back weaknesses; only work strictly needed for the new audible blend should enter the approved proposal, not a general cleanup sweep.

## Render boundary map

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/AudioEnginePort.kt`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/GainRamp.kt`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/audio/EqRamp.kt`
- `platformAudio/src/desktopMain/kotlin/com/ocbpautomixer/audio/DesktopAudioEngine.kt`
- `platformAudio/src/androidMain/kotlin/com/ocbpautomixer/audio/OboeAudioEngine.kt`
- `platformAudio/src/androidMain/cpp/OboeEngine.cpp`
- `platformAudio/src/androidMain/cpp/OboeEngine.h`
- `platformAudio/src/androidMain/cpp/OboeEngineJni.cpp`

Ramp math is usable; delivery must be coherent on both engines. Release and gain/EQ segments must be precommitted, bounded and evaluated with fixed storage. Callback evaluation is not decision-making; no allocation, platform/store calls or new cadence publishing. Include existing stretch priming/latency in release validation.

## Persistence and display map

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/MixPlan.kt`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/persist/SessionSnapshot.kt`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/persist/SessionSerializer.kt`
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/persist/SessionEpochMapper.kt`
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt`
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt`
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt`

Use separately named nullable metadata/defaults; no analysis-version, MP3-tag or sidecar-schema change. Do not turn v1 epoch/decode-ahead fields into render progress.

Production restore is independently incomplete: saves omit active plan/history, reconnect starts tracks at their heads, and reducer clears envelopes. Round-trip serialization is not musical restoration. The proposed live correction must explicitly preserve/disclose that legacy scope unless the owner chooses a separate restoration expansion.

No committed-transition display flow exists today. Add a controller-owned transient projection keyed by deck/track/generation, carrying source-frame S/A/E through nullable existing UI parameters. Replace MVP start and EOF-end markers when a committed decision exists; clear stale projections on interruption. No raw structure docs in audio-facing MixerState and no control/layout redesign.

## Verification map and limits

Extend existing planner/pattern/bar-math/controller, serialization and both render suites, plus `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/WaveformMixMarkersTest.kt`. Test zero/short/long run-up, earlier-full versus late-compressed fits, impossible ceilings, tempo scaling, advanced/late origins, phase crossings, overrides/resume, interruption, legacy records and truthful marker projection. Keep measured-grid/nominal-BPM lock, manual CUE/seek/overlay defects and detector upgrades separate unless shown to block this behavior.

Require Windows/Fold7 PCM or actual audible evidence for audible/parity claims. The exploration performed no builds, edits, audio run or device validation. Its81 calls comprised58 reads (one missing SDD-GATE),12 greps,10 globs and one read-only Git check, through9 parallel wrappers.
