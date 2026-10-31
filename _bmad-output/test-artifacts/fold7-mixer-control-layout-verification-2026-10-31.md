# Fold7 mixer control layout — verification, 2026-10-31

## Outcome and scope

Implemented the approved shared mixer surface and the owner's subsequent **visible `T` label** amendment. Descriptive accessibility labels still say **tempo**. `+0.1` is above `−0.1`, and the applied callback deltas remain **+0.01f / −0.01f**.

- Canonical spec: `../implementation-artifacts/spec-fold7-mixer-control-layout.md`; **done** after parent scoped UI/code/build sign-off. Historical stage notes below are retained as snapshots of their respective phases.
- Baseline/HEAD: `56e64772f812943a9357bfd87994382a0ad8f49e`.
- Read the complete initial spec, `AGENTS.md`, HTML reference, approved PNG, and code-map context before implementation. Confirmed the owner's later spec/HTML `T` amendment without editing those human-owned amendments. The original approved PNG still contains `TEMPO`; the owner's newer instruction and HTML take precedence.
- Production changes are confined to `DeckColumn.kt`, `MixerScreen.kt`, `MasterVolumeKnob.kt`, and `Crossfader.kt` in `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/`.
- Tests: added `MixerLayoutTest.kt`; expanded `FaderTapToSetTest.kt` in `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/`.
- No engine, analysis, persistence, library, platform root, window-default, global theme, PRD, epic, sprint-status, or `.bmad-loop` edits. `App.kt` and its `navigationBarsPadding()` are unchanged; `MixerScreen` retains top status-bar inset ownership. No commits, pushes, remote Git operations, or additional agents.

## Red / green evidence

| Stage | Result | Evidence |
| --- | --- | --- |
| Baseline, before changing application code | **84 tests: 18 passed, 66 failed, 0 skipped.** All 64 new layout checks and both new vertical-tempo checks failed; all 18 existing fader regressions passed. | `fold7-mixer-layout-red-2026-10-31.log`, `fold7-mixer-layout-red-results-2026-10-31.xml`, `fold7-fader-red-results-2026-10-31.xml` |
| Large-text follow-up, before compacting the old label | **16 checks: 8 passed, 8 failed.** At font scale 1.3, the old `TEMPO` label had a 53px natural width in a 48dp lane at density 1. | `fold7-tempo-label-red-2026-10-31.log`, `fold7-tempo-label-red-results-2026-10-31.xml` |
| Owner `T` amendment, before changing the label | **16 checks: 0 passed, 16 failed**, because the old visible label was still present. | `fold7-tempo-t-label-red-2026-10-31.log`, `fold7-tempo-t-label-red-results-2026-10-31.xml` |
| Final focused suite, including `T` | **277 passed, 0 failed/errors, 0 skipped:** 256 layout/interaction cases and 21 fader/projection tests. | `fold7-mixer-layout-green-2026-10-31.log`, `fold7-mixer-layout-green-results-2026-10-31.xml`, `fold7-fader-green-results-2026-10-31.xml` |
| Full regressions and Android debug build | **1,230 passed, 0 failed/errors, 3 explicitly skipped; APK built.** | `fold7-mixer-full-verification-2026-10-31.log`, `fold7-mixer-suite-summary-2026-10-31.json` |

Concrete baseline failures from the saved XML:

- Narrow 600×800dp manual jog measured **60×64dp**, not 64×64dp.
- Folded 970×443dp jog measured **64×0dp** in both modes at font scale 1.0.
- Wide tempo was **370×48dp**, i.e. the old full-width horizontal row, rather than 48×120dp beside HF.
- Gain drew a **22dp-wide value-fill bar**, not an 18×26dp capsule.
- The timer was below progress, not between the deck ID and SYNC.

Initial harness-only compilation corrections (capture overload, internal scene accessor, and a member-function import) were made **before the valid baseline red run**, without application edits. They are not counted as behavioral red evidence. The synthetic Skiko root reports density 1 even for denser content, so containment uses raw, unclipped pixel position/size divided by the explicitly verified fixture density.

## Real constrained-renderer fixtures

Each case uses the installed Compose 1.11.1 API:

```kotlin
runSkikoComposeUiTest(
    size = Size(pixelWidth, pixelHeight),
    density = Density(dpDensity, fontScale),
) { /* real MixerScreen composition */ }
```

The tests independently assert captured renderer pixel dimensions, actual root and `fillMaxSize()` bounds, and content density/font scale. They do **not** place oversized boxes inside the default 1024×768 renderer. Controls are checked with **unclipped position and actual size**, including containment within their own deck, not merely existence or partial visibility.

Fixture choices:

- **852×883dp unfolded:** Windows default-size comparison, with the actual app view selector.
- **600×800dp unfolded:** narrow Android-style comparison, without the Windows selector.
- **970×443dp folded:** Windows default-size folded comparison, with the actual app view selector.
- Each runs AUTO MIX and manual at font scales **1.0 and 1.3**: 12 primary fixtures.
- The 600×800dp comparisons additionally run density **1.5**, yielding a real **900×1200px** renderer: four additional fixtures.
- These are **client areas after platform-owned insets**, not measured Fold7 hardware dimensions.

Measured loaded-fixture coordinates below are **Deck 1 dp**. Every listed jog measured **64×64dp**; every HF→tempo gap measured **16dp**, equal to the independently checked gain→LF gap. Complete controls, waveform/progress, manual/shared transport, and both unfolded decks were contained and non-overlapping.

| Client / selector | Mode | Font | Density | Renderer px | Header top | Progress top | Jog top |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 852×883 / Windows | AUTO | 1.0 | 1.0 | 852×883 | 130 | 430 | 486 |
| 600×800 / no selector | AUTO | 1.0 | 1.0 | 600×800 | 74 | 355 | 411 |
| 970×443 / Windows folded | AUTO | 1.0 | 1.0 | 970×443 | 64 | 203 | 259 |
| 600×800 / no selector | AUTO | 1.0 | 1.5 | 900×1200 | 74 | 355.3 | 411.3 |
| 852×883 / Windows | AUTO | 1.3 | 1.0 | 852×883 | 134 | 455 | 511 |
| 600×800 / no selector | AUTO | 1.3 | 1.0 | 600×800 | 78 | 376 | 432 |
| 970×443 / Windows folded | AUTO | 1.3 | 1.0 | 970×443 | 64 | 219 | 275 |
| 600×800 / no selector | AUTO | 1.3 | 1.5 | 900×1200 | 77.3 | 374 | 430 |
| 852×883 / Windows | manual | 1.0 | 1.0 | 852×883 | 130 | 430 | 486 |
| 600×800 / no selector | manual | 1.0 | 1.0 | 600×800 | 74 | 355 | 467 |
| 970×443 / Windows folded | manual | 1.0 | 1.0 | 970×443 | 64 | 203 | 259 |
| 600×800 / no selector | manual | 1.0 | 1.5 | 900×1200 | 74 | 355.3 | 467.3 |
| 852×883 / Windows | manual | 1.3 | 1.0 | 852×883 | 134 | 455 | 511 |
| 600×800 / no selector | manual | 1.3 | 1.0 | 600×800 | 78 | 376 | 488 |
| 970×443 / Windows folded | manual | 1.3 | 1.0 | 970×443 | 64 | 219 | 275 |
| 600×800 / no selector | manual | 1.3 | 1.5 | 900×1200 | 77.3 | 374 | 486 |

Machine-readable bounds and screenshot filenames: `fold7-mixer-viewport-bounds-2026-10-31.csv`. The saved green XML contains fuller `VIEWPORT` coordinates and the test JVM path/version.

### Responsive choices

- Wide/short layouts place progress+jog to the right of the intrinsic 336dp fader band.
- Narrow decks stack the bumps in their right-hand 48dp tempo lane and use the otherwise empty area beneath gain/EQ for progress+jog. This reuses space instead of creating a tall, scroll-dependent control column.
- Manual transport takes its intrinsic **104dp** width. Its group and the intrinsic **192dp** jog cluster use one row only when the available width reaches **312dp**; otherwise transport wraps above the jog. Hit boxes and circles never shrink.
- Toolbar→header separation is **4dp**, replacing the baseline's stacked 32dp deck padding. Named spacing/color/shape tokens are retained; typography changes are mixer-local.

## Acceptance and interaction coverage

| Requirement | Green evidence |
| --- | --- |
| Compact toolbar/header; equal decks; full viewport fit | Real renderer/root assertions, own-deck containment, complete waveform/progress/jog/transport bounds, 16 fixture combinations, actual 4dp toolbar/header gap. |
| Gain / LF / MF / HF / vertical tempo ordering | 48×120dp hit/travel geometry; 22dp gain/EQ and 8dp tempo tracks; equal 16dp separating gaps; plus above minus, both 48×48dp. Visible label exactly `T`, with no visible `TEMPO` label. |
| Approved caps and knob | Exact 18×26dp fader caps, 24×30dp crossfader cap, 30dp dark crossfader track, 48dp touch band; five state-driven positions including fully visible endpoints. Rendered cap pixels independently reject fill bars, with a 2dp anti-alias allowance at rounded tips. Outlined 48dp master knob, short rim indicator, internal one-decimal 0..10 readout, MASTER below. |
| Header time and scrub | Tabular `tnum` time between ID/SYNC; no duplicate timer row. Shared preview remains synchronized even when authoritative position changes during a hold. One seek on release/tap; negative and overshoot clamps; exact duration endpoints, including large Long values. Unknown/non-positive duration disables seek. Track/duration generation guard prevents a stale release seek on duration loss. |
| Tempo behavior and readback | Upward/downward relative drag from current state, no tap jump, unchanged `Command` bounds, automation flag readback. Deck-scoped ±0.01f bump callbacks and corresponding signed-percent cap/readout updates; reading state never emits another command. |
| Other gestures and mode policy | EQ/gain double-tap and full accumulated relative drag retained. Jog tap, hold delay/repeat, and release cancellation; no tempo callbacks from phase jog. 64dp jog and independent 48dp Load semantics/hit radius; folded Load remains no-op. Header and SYNC tested independently with pointer and explicit semantics actions. Manual/AUTO gating and shared/direct folded transport routing retained; CUE release fires once when mode change removes the group. |
| Master/crossfader regressions | Fixed 160dp horizontal relative gain, state-driven readback, actual-width crossfader tap math; master ignores vertical drag and retains double-tap cut/last-non-zero restore, angle and brightness helpers. |
| Empty/pending/large text | Separate cold, analysis-pending/no-BPM, resolved/null-waveform cases at every fixture; existing placeholders and disabled manual controls remain honest. Long title/artist metadata is single-line/ellipsized. |

No mock-up demo values were added to production. The synthetic loaded fixtures deliberately use long metadata, distinct deck values, and waveform data. Existing waveform/grid rendering and its derived-data math were not redesigned.

## Commands and final suite counts

Every Gradle invocation explicitly set:

```powershell
$env:JAVA_HOME = "$env:USERPROFILE\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"
```

Exact substantive verification commands (run sequentially):

```powershell
.\gradlew.bat :composeApp:desktopTest --tests '*MixerLayoutTest' --tests '*FaderTapToSetTest' --console=plain
.\gradlew.bat :composeApp:desktopTest --tests '*MixerLayoutTest.rendererRootAndCompleteNormalControlsAreContained*' --console=plain
.\gradlew.bat --version
.\gradlew.bat :sharedCore:jvmTest --rerun :platformAudio:desktopTest --rerun :composeApp:desktopTest --rerun :composeApp:assembleDebug --console=plain
```

The first two commands were repeated during red/green iterations. `--rerun` is task-specific and forced each full test task to execute freshly without unnecessarily rebuilding all dependencies.

| Final task | XML suites | Tests | Passed | Failures | Errors | Skipped |
| --- | --- | --- | --- | --- | --- | --- |
| `:sharedCore:jvmTest` | 46 | 725 | 725 | 0 | 0 | 0 |
| `:platformAudio:desktopTest` | 17 | 152 | 149 | 0 | 0 | 3 |
| `:composeApp:desktopTest` | 16 | 356 | 356 | 0 | 0 | 0 |
| **Total** | **79** | **1,233** | **1,230** | **0** | **0** | **3** |

The three platform skips are the existing `RealLibraryBeatGridProbeTest` opt-in cases, all reporting `OCBP_GRID_PROBE=1` is required:

1. `Story 6_5 review P7 P8 - investigated files run independently and meet their measured reference`.
2. `Story 6_5 AC-2 - six minute interval fit cost`.
3. `Story 6_5 AC-8 - real fixtures derive a MEASURED grid that matches the BPM grid`.

The real-library probe was not enabled for this UI-only task. No new UI tests are skipped.

### Build / JDK evidence

- **Gradle 8.14.5**, launcher **Eclipse Adoptium 17.0.20+8**; daemon uses the exact provisioned JDK 17 directory above. See `fold7-mixer-jdk17-gradle-2026-10-31.log`.
- Green layout XML prints `java.home` at the provisioned JDK directory and `java.version=17.0.20`.
- Full command: **BUILD SUCCESSFUL in 2m 19s**; 104 actionable tasks, 16 executed, 1 from cache, 87 up-to-date. All three test tasks executed; Android UI Kotlin compilation and `assembleDebug` executed.
- APK: `composeApp/build/outputs/apk/debug/composeApp-debug.apk`, **24,772,611 bytes**.
- APK SHA-256: `8D94BAE832029D2ABFEA8DE7C2D94FDDB0F767AC01905A6CA71DD0E78DA1038B`.
- **Build caution:** Android D8 emitted 58 non-fatal Kotlin metadata rewrite warnings (`R8_8.13.19`, `Should never be called`) on generated UI/coroutine classes. The APK build still returned exit 0. No toolchain/dependency workaround was attempted in this UI-only change; this is an observed warning, not a claim that ART runtime behavior has been verified.

## Screenshots and limitations

Sixteen **real Compose/Skiko screenshots** were saved alongside this report, one for every loaded viewport fixture. They are generated solely by `MixerScreen` with synthetic `DeckState`/waveform data: no `App`, controller, decoder, real playback app, or music-library access is started for screenshot capture.

Useful comparisons:

- `fold7-mixer-852x883-unfolded-auto-font1.0-density1.0.png`
- `fold7-mixer-600x800-unfolded-manual-font1.3-density1.0.png`
- `fold7-mixer-970x443-folded-auto-font1.3-density1.0.png`

All final images show `T`. Windows fixtures include the **actual app selector**, not the HTML preview navigation/title/annotations. Live-value differences, existing grid/waveform rendering, and mode-dependent controls are intentional.

**Physical limitation:** no Android device was attached; no APK was installed and no Android instrumented/Fold7/Android Auto run was performed. Simulated client-area/font/density bounds and APK compilation do not validate real Fold7 system insets, touch/TalkBack behavior, or physical Windows window usability. Those manual checks and the parent's independent review remain outstanding. No implementation blocker remains in the scoped UI tests/build; the non-fatal D8 warnings are recorded above for owner follow-up.

## Post-review scoped patches — 2026-10-31

**Stage:** `in-review`, pending parent sign-off. Both parent independent reviews were already complete before this patch phase. This is the delegated quick-dev step-04 auto-fix, not an intent-gap/bad-spec loopback. All material above this section is the **historical pre-review implementation snapshot**, including its 1,230-pass count, old screenshots and old APK hash. The current patched results/package are below.

### Patch outcomes

| ID | Applied scoped change | Green proof |
| --- | --- | --- |
| UI-P01 | Outer spacing is selected against the actual two-deck footprint; narrower clients compact named spacing or wrap intact rail groups rather than compressing hits. Normal approved layouts retain T to the right of HF and their 16dp separating gaps. No new window minimum/default. | Widths 552/568/580/588/592/596/600 at 800dp height, both modes, loaded waveform/null-waveform. The 592dp failing case now has full 48×48 hits and a 64×64 jog. |
| UI-P02 | Deck padding uses resulting inner width; mixer margins do not switch until the inner two-deck footprint still fits. Short clients choose fitting 8/4/2dp token-based vertical gaps/padding using measured explicit-style text heights, never shorter controls. | 736/740/741/742/751/752/756×608dp, both modes, waveform and null-waveform, font1.3; 741dp manual jog now 64×64, including the loaded waveform case. |
| UI-P03 | Horizontal arrangement requires the real fader-band + 24dp gap + right-side jog footprint and remaining height. Manual right-side transport wraps only when its native sum does not fit. Removed unrelated 740dp/600dp branch thresholds. | Folded 640/700/701×443dp without selector, 759/760/761/970×443dp with Windows selector, both modes and waveform states. The 700dp AUTO/null-waveform jog is now 64×64. Existing 970dp fixtures remain green. |
| UI-P04 | Footprints sum individually rounded child pixels; gain/EQ width and branch thresholds use those sums. Jog rows measure intrinsically instead of forcing round(192dp). | Strict integer-pixel geometry at density2.7: 48dp hits **130px**, 64dp jogs **173px**. Gain/EQ sum **585px**, jog cluster **519px**, manual group **282px**, manual+jog **844px**, wide fader band **910px**. At folded721/722dp, right-side842px wraps and844px fits. Fractional-density nudge/bump callbacks are deck-isolated. |
| UI-P05 | Crossfader cap uses absolute physical-left alignment/offset and rounded native cap width. Physical0-left/1-right readback, taps and fixed160dp drag gain stay unchanged under RTL. | RTL0/0.5/1 cap readback, physical25% tap, and relative drag at densities1.0/2.7. |
| UI-P06 | Vertical tempo uses vertical-only drag recognition. Horizontal movement cannot dispatch unchanged commands or relinquish automation; real vertical input at a bound still dispatches. | Horizontal30dp produces zero commands/hold; genuine vertical-at-limit input dispatches. Existing relative up/down, state re-anchor and tap-rejection regressions remain green. |
| UI-P07 | Returns exact0/total endpoints before Double multiplication, after non-finite/non-positive guards. Intermediate clamp behavior remains unchanged. | Duration9,007,199,254,740,993L now returns the exact total at1f;0/quarter/half/three-quarter/clamped/non-finite cases pass. |
| UI-P08 | Shared test fixture/capture helpers default to ignored `composeApp/build/mixer-layout-evidence/`. Durable directory opt-in uses `OCBP_MIXER_CAPTURE_DIR` or the worker property `ocbp.mixer.captureDir`. | Forced ordinary rerun:16 passed;124 ignored build captures, zero durable post-review captures before opt-in, all35 protected hashes unchanged. Explicit full-gate export wrote124 PNGs only in the new evidence folder. |
| UI-P09 | Added direct `SemanticsActions.OnClick` activation for **both** unfolded headers, exact selected-deck callbacks and sibling-action isolation; folded header has no OnClick action and remains pointer-inert. Expanded existing fixture tests as well. | New boundary behavior tests plus all existing mode/font fixtures. The earlier pre-review header-semantics coverage wording was overbroad; direct header activation is now actually measured. |
| UI-P10 | Parent's immediate status correction preserved; no workflow/status reset. | Spec remains `in-review`; only the new review checklist task is checked after green gates. |

Production patch files: `DeckColumn.kt`, `MixerScreen.kt`, `Crossfader.kt` under `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/`. Tests: new `MixerLayoutBoundaryTest.kt` and shared `MixerLayoutTestSupport.kt`, updated `MixerLayoutTest.kt`; `FaderTapToSetTest.kt` was rerun unchanged in this phase. No engine/platform-root/inset/window-default/library/persistence changes, agents, staging, commits or remote Git operations.

### Review red / green and current counts

Evidence directory: **`fold7-mixer-post-review-2026-10-31/`** (relative to this report).

| Run | Result | Evidence in the new directory |
| --- | --- | --- |
| Before application patches | **108 tests:27 passed,81 failed,0 skipped** —76 geometry and5 behavior failures. P09 coverage-only assertions already passed; no deferral failures were added. | `boundary-red.log`, `red-TEST-*.xml` |
| Initial scoped boundary green | **108 passed**, no failures/skips. | `boundary-green.log` |
| Expanded focused gate | **394 passed**, no failures/errors/skips:108 geometry +9 behavior +256 existing layout +21 fader tests. | `focused-default-capture.log`, `focused-TEST-*.xml` |
| Forced ordinary capture rerun | **16 passed**, no failures/skips; historical hashes unchanged. | `ordinary-rerun.log`, `ordinary-rerun-results.xml`, `default-capture-protection-check.json` |
| Fresh full desktop suites + patched APK | **1,347 passed,0 failures/errors,3 existing skips,1,350 total**. | `full-verification.log`, `suite-summary.json`, `full-test-results/`, `build-evidence.json` |

| Current task | Suites | Tests | Passed | Failures | Errors | Skipped |
| --- | --- | --- | --- | --- | --- | --- |
| `:sharedCore:jvmTest` | 46 | 725 | 725 | 0 | 0 | 0 |
| `:platformAudio:desktopTest` | 17 | 152 | 149 | 0 | 0 | 3 |
| `:composeApp:desktopTest` | 18 | 473 | 473 | 0 | 0 | 0 |
| **Current total** | **81** | **1,350** | **1,347** | **0** | **0** | **3** |

The three skips remain the same pre-existing `RealLibraryBeatGridProbeTest` opt-ins requiring `OCBP_GRID_PROBE=1`. No new UI tests are disabled/skipped.

All108 boundary fixtures use real constrained Skiko renderers, font1.3, both AUTO/manual modes, and loaded waveform/null-waveform variants. The16 original fixtures still cover font1.0/1.3 and density1.0/1.5. Additional density2.7 cases include unfolded600×800,740×608,852×883 and folded721/722/970×443. Native hit sizes are exact rounded integer-pixel assertions, not the old ±1dp tolerance; only odd-diameter centre **positions** allow half-pixel centring.

### Exact patch-phase commands

Before **every** Gradle invocation:

```powershell
$env:JAVA_HOME = "$env:USERPROFILE\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"
```

Commands run sequentially (boundary red/green repeated during fitting fixes):

```powershell
.\gradlew.bat :composeApp:desktopTest --tests '*MixerLayoutBoundaryTest*' --console=plain
.\gradlew.bat :composeApp:desktopTest --tests '*MixerLayoutBoundaryTest*' --tests '*MixerLayoutTest' --tests '*FaderTapToSetTest' --console=plain
.\gradlew.bat :composeApp:desktopTest --rerun --tests '*MixerLayoutTest.rendererRootAndCompleteNormalControlsAreContained*' --console=plain
.\gradlew.bat --version
```

The ordinary run explicitly left `OCBP_MIXER_CAPTURE_DIR` unset. The durable full gate explicitly set:

```powershell
$env:OCBP_MIXER_CAPTURE_DIR = Join-Path (Get-Location).Path '_bmad-output/test-artifacts/fold7-mixer-post-review-2026-10-31'
$env:JAVA_HOME = "$env:USERPROFILE\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"
.\gradlew.bat :sharedCore:jvmTest --rerun :platformAudio:desktopTest --rerun :composeApp:desktopTest --rerun :composeApp:assembleDebug --console=plain
```

### Current rebuilt package / captures / preservation

- Gradle8.14.5, launcher/daemon **Eclipse Adoptium17.0.20+8** at the exact provisioned JDK17 directory; `jdk17-gradle.log` and test XML JVM metadata preserve evidence.
- Fresh full command: **BUILD SUCCESSFUL in4m10s**,104 actionable tasks,16 executed,88 up-to-date. All three test tasks and Android UI Kotlin/dex/package tasks executed.
- **Current patched APK:** `composeApp/build/outputs/apk/debug/composeApp-debug.apk`, **25,073,410 bytes**; built2026-10-31T06:12:05.
- **Current SHA-256:** `4BD02A11FBF68663FF5599FDF6F79EE0D80160134317FC008CBA33D9E3E7F3F5`.
- D8 emitted **162 non-fatal Kotlin metadata rewrite warnings** in this rebuild. Build returned exit0; toolchain/dependencies were not changed, and ART/device runtime validation is not claimed.
- **124 explicit durable PNG exports:**16 original viewport captures +108 boundary captures, solely fake-state Compose rendering, never the playback app. `post-review-captures.json` contains names/sizes/hashes.
- **176 native boundary coordinate rows:** `viewport-native-bounds.csv`; complete native rectangles also appear in the geometry XML stdout.
- **35 protected files unchanged** after ordinary rerun and full export: old captures/red-green logs/XML/summary/bounds, the approved owner HTML/PNG, earlier implementation/planning logs and the parent's deferred-work ledger. `protected-pre-review-files.json` records the before hashes. No old pre-review image set was overwritten.

Useful post-review images in the new directory:

- `boundary-P01-592x800-unfolded-manual-font1.3-density1.0-no-selector-wave.png`
- `boundary-P02-741x608-unfolded-manual-font1.3-density1.0-no-selector-wave.png`
- `boundary-P03-700x443-folded-auto-font1.3-density1.0-no-selector-null.png`
- `boundary-P03-760x443-folded-auto-font1.3-density1.0-win-null.png`
- `boundary-P04-721x443-folded-manual-font1.3-density2.7-no-selector-null.png`
- `boundary-P04-722x443-folded-manual-font1.3-density2.7-no-selector-null.png`

**Deferral boundary:** UI-D01 (release-only seek preview), UI-D02 (pending→ready CUE enabled capture), and UI-D03 (recalled folded crossfader overlay collision) were not fixed. Their parent categories/attribution/ledger entries remain unchanged; no permanent failing tests were introduced for them.

**Limitations/sign-off at patch handoff:** no attached Android device, install, instrumented/physical Fold7/Android Auto run, or physical Windows usability claim. All scoped patch cases were green; parent sign-off followed the handoff, as recorded below. Owner hardware checks and D8-warning follow-up remain outstanding.

## Parent final verification — 2026-10-31

- Independently parsed the current Gradle XML: **1,347 passed, 0 failures/errors, 3 existing opt-in skips** across 81 suites; 473 Compose tests passed.
- Independently verified current APK ZIP integrity, ARM64 native libraries, size and SHA-256 against the patched evidence above.
- Inspected the scoped native-footprint, vertical-tempo, endpoint and RTL-cap code and real 741×608/manual and 700×443/folded captures.
- `git diff --check` passed; no unrecognized changed files or sharedCore/platformAudio source changes were found. All seven execution tasks are complete; the spec is **done** with a Suggested Review Order.
- This APK includes the approved **T**, **+0.1 above −0.1**, header time, fader/crossfader capsules and responsive jog layout. It **does not include the newly requested audible-run-up scheduling change**.
- No physical/device install or runtime claim is added; 162 non-fatal D8 metadata warnings and the three baseline deferrals remain recorded.
