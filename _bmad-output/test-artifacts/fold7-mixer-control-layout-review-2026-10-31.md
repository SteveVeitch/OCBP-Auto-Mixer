# Fold7 mixer control layout — independent review, 2026-10-31

## Gate position

Both fresh-context review passes are complete. Parent triage deduplicated 16 raw findings into **13 distinct items: 10 scoped patches and 3 pre-existing deferrals**. All scoped patches are applied and independently verified; the UI/code/build gate is **closed**. The patched APK supersedes the pre-review package. Physical-device validation and the three pre-existing deferrals remain outstanding.

No intent-gap or bad-spec loopback is required. The sizing findings are incorrect footprint/padding calculations and missing constraint guards, not missing owner intent: the approved contract already requires full hit targets, responsive arrangement, unchanged gestures and full-size jogs. The repairs stay within shared UI layout/projection and test evidence handling; they do not impose a new window default/minimum, change playback, or renegotiate the approved appearance.

## Scoped patches

Severity is assigned by the parent for the mixer user, not inherited from the reviewers. Locations refer to the reviewed pre-patch source.

| ID | Severity | Finding and evidence | Resolution required |
| --- | --- | --- | --- |
| UI-P01 | high | `DeckColumn.kt:314–326`: 592×800 unfolded manual/font1.3 leaves a 44×48dp bump because the fixed gain/EQ + tempo row exceeds available width. | Preserve 48dp controls through compact spacing/fitting reflow, without changing window defaults or hiding controls; add the actual failing width. |
| UI-P02 | high | `MixerScreen.kt:459–462`, `DeckColumn.kt:259–326`: 740×608 fits, but 741×608 manual/font1.3/null-waveform produces a 64×37dp jog when padding changes and the band re-enters narrow mode. | Derive padding and branch thresholds from the resulting content footprint; test both sides of the breakpoint. |
| UI-P03 | high | `DeckColumn.kt:262,303–332`: the 740dp horizontal-branch threshold rejects folded widths that fit the actual controls. A 700×443 AUTO/font1.3/no-selector/null-waveform case produced a 64×14dp jog; 760×443 Windows folded also takes the wrong branch. | Use mode-dependent real fader/gap/progress-jog geometry rather than an unrelated literal threshold. |
| UI-P04 | medium | `DeckColumn.kt:321–322`: density2.7 rounds the 216dp container to 583px while individual gain/EQ hits and gaps require 585px; HF becomes 128px instead of its rounded 130px floor. | Sum the same rounded pixel dimensions used by children, including other fixed control/jog/manual bands, and test strict pixel floors at fractional density. |
| UI-P05 | medium | `Crossfader.kt:228–235`: relative start/offset mirror a cap that is calculated from physical-left pointer coordinates in RTL. | Keep the physical 0-left/1-right cap axis using absolute alignment/offset; test RTL taps, readback and endpoints. |
| UI-P06 | high | `DeckColumn.kt:1002–1013`: a pure horizontal 30dp drag emits unchanged tempo commands from the new vertical rail, relinquishing tempo automation through the existing controller path. | Recognize vertical drag only; test that orthogonal movement emits no tempo commands, while real vertical relative drag still works. |
| UI-P07 | low | `DeckColumn.kt:1464–1466`: projecting fraction1 with duration9,007,199,254,740,993 rounds downward through Double and returns total−1. | Return exact endpoints before intermediate floating-point multiplication; retain interior clamp behavior. |
| UI-P08 | medium | `MixerLayoutTest.kt:170–223,848–853`: ordinary test runs overwrite durable screenshots under `_bmad-output`. | Default captures to ignored build output; make durable evidence export explicit and verify ordinary reruns do not mutate it. |
| UI-P09 | low | `MixerLayoutTest.kt:307–315` exercises header selection only by pointer, while the report claims direct header semantics activation as well. | Add actual header OnClick assertions and sibling-action isolation, not just SYNC semantics tests. |
| UI-P10 | low | Authoritative spec status advanced to `in-review`, but implementation notes/report still said `in-progress`. | Align non-frozen status notes with the current stage; preserve historical red/green facts. Parent has corrected the immediate mismatch. |

The reviewed paths above are under `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/` or `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/` as applicable.

## Pre-existing deferrals

These were not introduced by the relayout; the baseline already has the corresponding behavior. They are recorded for separate focused work rather than silently expanding this UI-layout request.

| ID | Severity | Confirmed issue and attribution |
| --- | --- | --- |
| UI-D01 | medium | Progress seek commits the last pressed-event preview rather than movement carried only by release. Press25%/release75% with no intervening move seeks25%. The baseline ProgressLine already updated the preview only while pressed and committed it on release. |
| UI-D02 | high | CUE's `pointerInput(Unit)` captures disabled `enabled=false` if first tapped during analysis; pending→ready UI can remain unable to dispatch CUE. The baseline CueButton has the same captured enabled state and key. |
| UI-D03 | high | The recalled folded crossfader overlaps Pause/Skip/Stop. In the current 970×443/font1.3 case Skip overlaps48×40dp; baseline bottom-centred overlay and transport collide as well, and the old folded padding made the overlap at least as large. |

Three new entries were appended to `../implementation-artifacts/deferred-work.md`, preserving all existing entries. No fixes to these three behaviors are claimed.

## Review provenance

- Blind Hunter: `bmad-review-adversarial-general`; full3,344-line diff and37-entry manifest;14 targeted compiled-renderer/interaction probes;48 leaf calls plus9 parallel wrappers; no edits, commits, remote Git operations or extra agents.
- Edge Case Hunter: `bmad-review-edge-case-hunter`;37 manifest sizes/hashes checked;44 calls including7 parallel wrappers; no test/build run, edits, commits, Git operations or extra agents.
- Both received the same read-only baseline diff and generated-artifact manifest without prior conversation context. The parent confirmed the scoped source paths and baseline attribution before routing findings.

## Follow-up verification

Add red tests for the confirmed scoped cases, apply the shared UI patches, rerun all specified fixtures and desktop suites with the provisioned JDK17, and rebuild the APK. Export post-review captures explicitly to a separate evidence directory so the pre-review capture set remains a historical snapshot. Record final results here and in the implementation verification report before changing the gate position.

## Scoped auto-fix outcomes — 2026-10-31

The parent categories, severities, review provenance and baseline attribution above are preserved. The10-item scoped list has been addressed: UI-P01–UI-P09 are patched/tested, and the parent's prior UI-P10 status correction remains intact. Gate status stays **in-review** for parent sign-off; no workflow loopback or additional review agents were invoked.

| ID | Patch outcome | Verification |
| --- | --- | --- |
| UI-P01 | Native controls preserved through footprint-derived outer spacing, compact separators and intact-group fallback reflow. No minimum/window-default change. | 552..600dp boundary series;592×800 manual/font1.3 has48×48 targets and64×64 jog, both waveform variants. |
| UI-P02 | Padding and width decisions use resulting inner footprints; short clients fit measured text/control heights using smaller spacing only. | 736/740/741/742/751/752/756×608dp, both modes and waveform states;741 manual jog64×64. |
| UI-P03 | Horizontal branch uses real fader/gap/right-side footprint and remaining height, with mode-dependent transport wrapping. | 700×443 no-selector AUTO,760×443 Windows-selector and970×443 original fixtures all retain complete64dp jogs. |
| UI-P04 | Sum individually rounded child pixels; remove forced aggregate jog width and propagate native footprints through branch/wrap decisions. | Density2.7:48dp hit130px;64dp jog173px;gain/EQ585px;jog519px;manual282px;manual+jog844px;wideBand910px. Right842px wraps,844px fits; fractional-density nudge callbacks are isolated. |
| UI-P05 | Absolute physical-left cap axis; native rounded cap width. | RTL0/mid/1 readback, physical-quarter tap and fixed160dp relative drag at densities1.0/2.7. |
| UI-P06 | Vertical-only tempo recognition. | Horizontal30dp emits no commands/automation hold; real vertical-at-bound input still dispatches; existing relative/tap regressions pass. |
| UI-P07 | Exact endpoints before Double multiplication. | Odd duration9,007,199,254,740,993L at1f returns exact total; interior/clamp/non-finite guards pass. |
| UI-P08 | Ignored build output by default; explicit env/worker-property durable export. | Forced ordinary rerun leaves all35 protected hashes unchanged; explicit new-directory export produces124 PNGs, not overwrites of the old set. |
| UI-P09 | Both unfolded headers directly activate OnClick with exact callback/sibling isolation; folded header remains inert. | New behavior assertions and expanded existing fixture matrix. The earlier header-semantics wording is corrected by this actual measured coverage. |
| UI-P10 | Parent correction preserved. | Spec and current verification wording remain in-review pending sign-off. |

### Post-review evidence and current gates

- Before application patches: **108 tests,81 expected red failures,27 passed,0 skipped** (76 geometry +5 behavior failures). Red XML/logs are retained.
- Initial boundary green:108 passed. Expanded boundary/behavior set: **117 passed** (108 geometry +9 behavior).
- Focused boundary + existing layout/fader gate: **394 passed**,0 failures/errors/skips.
- Forced ordinary capture rerun:16 passed;124 captures in ignored build output, zero durable post-review captures before opt-in; **35 protected files unchanged**.
- Fresh full gate: **1,347 passed,0 failures/errors,3 existing opt-in skips,1,350 total** — sharedCore725;platformAudio149 passed +3 skips;composeApp473.
- Rebuilt APK: `composeApp/build/outputs/apk/debug/composeApp-debug.apk`, **25,073,410 bytes**, SHA-256 **`4BD02A11FBF68663FF5599FDF6F79EE0D80160134317FC008CBA33D9E3E7F3F5`**. The earlier pre-review APK/hash and1,230-pass facts remain historical, not the patched gate.
- JDK17.0.20+8/Gradle8.14.5; full build succeeded in4m10s. **162 non-fatal D8 Kotlin metadata rewrite warnings** recorded, with no toolchain workaround/device validation claim.
- New evidence folder: `fold7-mixer-post-review-2026-10-31/` — red/focused/full logs and XML, suite/build JSON,124 PNG exports/hash manifest and176 native coordinate rows in `viewport-native-bounds.csv`.

Every Gradle call explicitly set the provisioned `JAVA_HOME`17. Exact principal commands:

```powershell
.\gradlew.bat :composeApp:desktopTest --tests '*MixerLayoutBoundaryTest*' --console=plain
.\gradlew.bat :composeApp:desktopTest --tests '*MixerLayoutBoundaryTest*' --tests '*MixerLayoutTest' --tests '*FaderTapToSetTest' --console=plain
.\gradlew.bat :composeApp:desktopTest --rerun --tests '*MixerLayoutTest.rendererRootAndCompleteNormalControlsAreContained*' --console=plain
$env:OCBP_MIXER_CAPTURE_DIR = Join-Path (Get-Location).Path '_bmad-output/test-artifacts/fold7-mixer-post-review-2026-10-31'
$env:JAVA_HOME = "$env:USERPROFILE\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"
.\gradlew.bat :sharedCore:jvmTest --rerun :platformAudio:desktopTest --rerun :composeApp:desktopTest --rerun :composeApp:assembleDebug --console=plain
```

Full patch/fixture/command detail is appended to `fold7-mixer-control-layout-verification-2026-10-31.md`. No still-unresolved scoped patch case is known after these gates. **UI-D01–UI-D03 remain deferred and unmodified**; their ledger/reference hashes were checked. During the delegated patch phase, no agents, staging, commits, remote Git operations, device install or physical Fold7/Windows validation were performed. Parent sign-off follows below.

## Parent sign-off — 2026-10-31

The scoped UI gate is **complete**. Parent inspection confirmed the footprint-derived layout, vertical-only tempo gesture, exact endpoint guard, physical-axis crossfader cap and updated real renderer captures. Independent current XML aggregation confirmed 725 sharedCore passes, 149 platform passes plus 3 existing opt-in skips, and 473 Compose passes: **1,347 passed, 0 failures/errors**.

The current debug APK's ZIP integrity, ARM64 libraries, 25,073,410-byte size and SHA-256 `4BD02A11FBF68663FF5599FDF6F79EE0D80160134317FC008CBA33D9E3E7F3F5` were independently checked. `git diff --check` passed; scoped-change inventory found no unrecognized work or sharedCore/platformAudio source changes. The spec is **done** and contains a spec-relative Suggested Review Order.

This is a scoped code/test/build sign-off, not a physical Fold7/ART/Android Auto or Windows usability certification. The recorded D8 metadata warnings and UI-D01–UI-D03 are not claimed fixed. The owner's separate audible-run-up engine intent is captured but **not implemented in this APK**.
