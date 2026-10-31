---
title: 'Restore usable mixer controls on Fold7 and Windows'
type: 'bugfix'
created: '2026-10-31'
status: 'done'
review_loop_iteration: 0
baseline_commit: '56e64772f812943a9357bfd87994382a0ad8f49e'
context:
  - '{project-root}/AGENTS.md'
  - '{project-root}/_bmad-output/planning-artifacts/ux-designs/ux-OCBP Auto Mixer-2026-08-13/mockups/mixer-control-relayout.html'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** Fold7 controls are clipped or squeezed; stacked tempo/time rows and manual-transport width competition also affect Windows jog usability.

**Approach:** Match the approved mock-up's mixer surface, excluding its preview navigation/notes: tighten toolbar/deck spacing, group tempo and ±0.1 right of HF, move time into the header, and reclaim space for full-size jogs. Put +0.1 above −0.1.

## Boundaries & Constraints

**Always:** Shared UI, equal unfolded decks, existing single folded deck; ≥48dp targets, circular 64dp jogs, 120dp EQ/gain travel, named tokens. Match mock-up fader caps, tempo ticks/readout, compact typography, master readout inside its knob with MASTER below, and centered crossfader cap rather than value-fill. Live values, themes, insets and existing callbacks/units stay authoritative. Preserve header/SYNC independence, control-mode gating, jog/Load and seek/scrub/clamp behavior. Vertical tempo increases upward, remains relative-drag-only with existing bounds/automation/deltas; +0.1 is above −0.1. Header time is tabular.

The visible tempo-rail label is **T**; descriptive accessibility labels still say tempo.

**Ask First:** Removing controls or changing playback, folded deck selection, window defaults or inset ownership.

**Never:** Shrink targets, hide jog/transport, remove insets, or add platform-specific behavior. No engine, analysis, persistence, library, PRD, epic or sprint-status changes.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|----------|--------------|---------------------------|----------------|
| Two decks | Loaded tracks, waveform, either mode | Ordered control group, header timer, complete jogs | Reflow without overlap |
| Short landscape | Folded with waveform | Use horizontal space; full jog | No vertical compression |
| Narrow manual | Transport/jog exceed row width | Full-size START/STOP/CUE and jog | Wrap transport band |
| Larger text | Font scale 1.3, long metadata | Readable header; single-line metadata | Ellipsize metadata |
| Seek | Press/drag/release, known duration | Progress/header preview; one release seek | Retain clamps |
| Empty/pending | Missing track/BPM/duration/waveform | Existing placeholders/disabled states | No invented data or wait |

</frozen-after-approval>

## Code Map

- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` — all deck controls/gestures.
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt` — toolbar, deck containers, folded layout.
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MasterVolumeKnob.kt` and `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/Crossfader.kt` — approved visual shells; keep gestures/readback units.
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` — navigation inset; reference only.
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/WaveformMixMarkersTest.kt` — existing screen fixture and gating tests.

## Tasks & Acceptance

**Execution:**
- [x] `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/MixerLayoutTest.kt` — first add actual constrained-renderer bounds/fixture tests proving baseline compression, not just node existence.
- [x] `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` — match approved fader/header/control styling; combine vertical tempo/bumps with + above −; share scrub preview with header time; reflow without changing state contracts.
- [x] `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt` — reduce redundant vertical padding; retain buttons/footer safe areas.
- [x] `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MasterVolumeKnob.kt` and `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/Crossfader.kt` — match knob/readout/label and traveling cap visuals; retain existing units and gestures.
- [x] `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/FaderTapToSetTest.kt` and `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/MixerLayoutTest.kt` — test vertical drag, deck-scoped bumps, jog tap/hold/Load isolation, header/SYNC actions, scrub readback and matrix edges.
- [x] `_bmad-output/test-artifacts/fold7-mixer-control-layout-verification-2026-10-31.md` — record red/green, builds, measured bounds and hardware limitations.
- [x] `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/MixerLayoutBoundaryTest.kt` plus the scoped UI files — add reviewer boundary regressions, apply UI-P01–UI-P09 patches, rerun JDK17 gates and rebuild the APK; preserve all approved appearance/behavior constraints.

**Acceptance Criteria:**
- Given unfolded layout, when rendered, then toolbar/header separation is smaller than baseline without overlapping controls.
- Given either deck, when rendered, then tempo/±0.1 sit right of HF with a gain-like gap, with +0.1 above −0.1, not in the old full-width rows.
- Given the approved mock-up, when live controls render, then fader/crossfader caps and the master knob's internal readout/MASTER label match it while values/units remain state-driven.
- Given any duration or scrub preview, when displayed, then time sits between DECK n and SYNC without a duplicate row below progress.
- Given unfolded 852×883dp/600×800dp or folded 970×443dp client areas, when either mode renders at font scale 1.0/1.3, then complete 64dp jogs, progress and transport are contained and non-overlapping.
- Given relocated controls, when interacted with, then only intended deck callbacks fire and updated state drives readback.
- Given JDK 17 verification, when tests/build run, then new/existing regressions pass or unrelated failures are explicitly reported.

## Spec Change Log

- 2026-10-31 — Steve approved the displayed mock-up and requested +0.1 above −0.1, then explicitly authorized matching the live UI to it. Updated the human-owned intent before freezing; added visual-shell tasks while keeping playback, state, gestures and safe areas unchanged.
- 2026-10-31 — Owner amendment during implementation: use the visible label T instead of TEMPO. Preserve descriptive accessibility labels and all control behavior.

## Design Notes

Narrow decks may stack bumps within the right-hand tempo group; wide/short decks may place progress/jog beside controls. Wrap manual transport when needed. Minimal non-merging deck-scoped test tags may expose actual hit boxes. Desktop defaults derive from an AVD, not measured Fold7 hardware.

## Verification

**Commands:**
- Set `$env:JAVA_HOME = "$env:USERPROFILE\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"` before every Gradle invocation.
- `.\gradlew.bat :composeApp:desktopTest --tests '*MixerLayoutTest' --tests '*FaderTapToSetTest'` — red then green.
- `.\gradlew.bat :sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest :composeApp:assembleDebug` — regressions and APK pass.

**Hardware checks:** Fold7 insets/font scale and Windows client-area usability. No device connected during planning; bounds tests/APK build are not hardware validation.

### Implementation verification — 2026-10-31

- Owner's visible `T` amendment is implemented; descriptive tempo accessibility labels and ±0.01f callbacks remain unchanged. The human-owned intent and owner change-log amendment were preserved.
- Actual constrained Skiko renderers cover all 12 primary mode/font fixtures plus four narrow density-1.5 comparisons. Narrow layouts reuse the area beneath gain/EQ for progress/jog while bumps stack in the tempo lane; manual transport wraps below the 312dp intrinsic fit threshold. No normal control requires scrolling in these fixtures.
- Baseline red: 84 tests, 66 failed, 18 existing regressions passed. Final focused green: 277 passed, no skips. Fresh full regressions: 1,230 passed, 0 failures/errors, 3 existing opt-in real-library probe skips; Android debug APK built with the provisioned JDK 17.
- Full evidence, coordinates, screenshots, APK/JDK details, non-fatal D8 metadata warnings, and physical-device limitations: `../test-artifacts/fold7-mixer-control-layout-verification-2026-10-31.md`.
- Parent review and scoped patches are complete; status is **done** for this UI/code/build task. No physical Fold7 validation or device install is claimed.

### Review-patch verification and parent closeout — 2026-10-31

- Both independent reviews completed. All 10 scoped items were addressed; the three verified pre-existing seek/CUE/folded-overlay issues remain in the deferred ledger.
- Fresh patched gate: **1,347 passed, 0 failures/errors, 3 existing opt-in skips**; focused gate: **394 passed**. Parent independently parsed the current test XML and verified the APK ZIP, ARM64 libraries and SHA-256.
- Current APK: `../../composeApp/build/outputs/apk/debug/composeApp-debug.apk`, 25,073,410 bytes; SHA-256 `4BD02A11FBF68663FF5599FDF6F79EE0D80160134317FC008CBA33D9E3E7F3F5`.
- Parent inspected the patched responsive/gesture/projection code and actual small-width/folded captures. No sharedCore/platformAudio source, platform roots, window defaults, inset ownership or global theme changes were introduced.
- The separately captured audible-run-up intent is **not implemented** by this task or APK. Physical Fold7/ART/Windows checks and the recorded non-fatal D8 warning follow-up remain outside this scoped closeout.

## Suggested Review Order

**Layout and sizing**

- Follow the shared responsive deck entry point; all controls remain state projections.
  [`DeckColumn.kt:275`](../../composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt#L275)

- Sum native child pixels so fractional density cannot shrink touch targets.
  [`DeckColumn.kt:169`](../../composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt#L169)

- Choose outer spacing from fitting footprints while preserving existing inset ownership.
  [`MixerScreen.kt:460`](../../composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt#L460)

**Input and UI projections**

- Vertical-only tempo gestures prevent sideways drags from taking automation.
  [`DeckColumn.kt:1113`](../../composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt#L1113)

- Share local scrub preview with the header without adding mixer state.
  [`DeckColumn.kt:1359`](../../composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt#L1359)

**State-driven visual shells**

- Keep the traveling crossfader cap physically left-to-right, including RTL.
  [`Crossfader.kt:124`](../../composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/Crossfader.kt#L124)

- Render the internal readout and MASTER label without changing rotary behavior.
  [`MasterVolumeKnob.kt:148`](../../composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MasterVolumeKnob.kt#L148)

**Verification and separate next intent**

- Review the boundary matrix, strict pixel floors and independent action regressions.
  [`MixerLayoutBoundaryTest.kt:45`](../../composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/MixerLayoutBoundaryTest.kt#L45)

- Default captures to build output; durable export requires explicit opt-in.
  [`MixerLayoutTestSupport.kt:153`](../../composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/MixerLayoutTestSupport.kt#L153)

- Check final review outcomes, package evidence and the three baseline deferrals.
  [`fold7-mixer-control-layout-review-2026-10-31.md:50`](../test-artifacts/fold7-mixer-control-layout-review-2026-10-31.md#L50)

- Keep the newly captured audible-run-up engine request separate from this UI implementation.
  [`intent-audible-run-up-mixing-2026-10-31.md:1`](intent-audible-run-up-mixing-2026-10-31.md#L1)
