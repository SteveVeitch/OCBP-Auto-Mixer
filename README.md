# OCBP Auto Mixer

A local-file, hands-free auto-DJ app for **Android (Fold7)** and **Windows 11**. It combines BPM/Camelot-key track selection, two-deck mixing, tempo control and automated transitions with manual DJ controls.

One Kotlin Multiplatform + Compose Multiplatform codebase runs on both targets with a single shared decision core and shared UI.

> **Position as of 4 December 2026:** active development and testing, not a claim of production-ready or glitch-free playback. The advanced-mixology branch has been merged into the GitHub default branch, **`master`**. Structure-aware analysis and scheduling are implemented; the Owner Grid/Cue Editor (Epic 8) is **complete** - Stories 8-1 through 8-7 are `done`, with 8-7's failure-class regression and cross-target parity gate executed on both Windows 11 and the Fold7; some earlier control/UI stories and their review findings remain open.

## Current status

| Area | Current position |
| --- | --- |
| Original MVP — library, decks, auto-DJ, sessions and Android Auto | Delivered through the original Epic 4 cross-target parity gate. |
| Post-MVP controls and presentation | Waveforms, beat/mix markers, AUTO MIX/manual control modes, audible jog and Android stretch-pacing fixes are implemented and reviewed. |
| Structure analysis — Stories 6.1–6.5 | `done`: raw-signal capture, measured beat grids, outro anatomy, phrase maps and robust interval-fit precision, including the 6.5 review fixes. |
| Structure-aware auto-mix — Stories 7.1–7.5 | `done`: phrase/mix-out scheduling, graceful degradation, guarded measured-grid promotion, background library warm-up, frame-committed blend delivery and the audible run-up window correction. |
| Owner Grid/Cue Editor — Epic 8 | Stories 8-1-8-7 `done`: editor overlay with waveform canvas, owner grid calibration (bar-index nudge / beat-phase rotate / ±2% micro-stretch) with Effective Grid resolution and the Never-Overwritten Rule, persisted Suggest candidates, owner cue authoring, and the cue honored as the Preferred Transition Start in the AD-28 scheduler. the failure-class regression + cross-target parity gate (CAP-1 classes as fixtures, executed on Windows 11 and the Fold7). |
| Release | **v1.0.0 published** (2026-11-09, notes finalized 2026-11-10) from `master` `c53afbd` — signed Android APK + self-contained Windows image. |

All **86 stories across Epics 1-8 are closed** (Epics 1-7 on 2026-11-09, Epic 8 on 2026-12-04; sprint closeout recorded in the [sprint tracker](_bmad-output/implementation-artifacts/sprint-status.yaml)): the last `review`-stuck stories were reconciled against their review evidence and closed by owner decision, with each resolution recorded in its story file. Implemented does not mean every finding is fixed - accepted and deferred findings remain recorded in the [deferred-work ledger](_bmad-output/implementation-artifacts/deferred-work.md). Epic-level closure/retrospective status is also tracked there.

## Available features

- **Local library** — Android SAF folder grant or Windows folder dialog; indexed browsing and Genre/Artist/Album/Year filters, plus include-all. MP3 + WAV is the declared cross-target format baseline.
- **Decks and manual controls** — two decks, 3-band EQ and gain per deck, master-volume knob, crossfader, tempo sliders, speed bumps, phase-only audible jog and sync/BPM indicators. Shared state reflects both user and automation changes.
- **AUTO MIX and transport** — automatic track selection/alternation, per-deck gain envelopes, multiple transition patterns, 16/32/64-bar windows and skip/force-track overrides. With AUTO MIX disabled, per-deck START/STOP and press-and-hold CUE provide manual operation. The AUTO MIX toggle is in the unfolded toolbar.
- **Waveform display** — waveform overview, beat-grid ticks and mix-window markers. Engine phrase maps are available; this is not yet a full labelled arrangement-map UI.
- **Structure-aware timing** — confident phrase maps and outro Mix-Out Points inform transition starts/exits; absent or weak structure data falls back to the existing MVP timing rather than blocking the picker or shrinking its pool.
- **Sessions and Android Auto** — serialized session/decision-timeline restore with frame-epoch re-anchoring; background media service and car transport project the same mixer state and command pipeline.
- **Layouts and appearance** — shared unfolded/two-deck and folded/single-deck landscape states; Windows can select either. Dark, Light, system-following Auto and Carbon Black themes are implemented, with outstanding review/accessibility items noted below.
- **Owner Grid/Cue Editor (Epic 8)** — a per-track visual editor overlay makes the owner's ear the ground truth for the beat grid: re-anchor bar 1, rotate the beat phase, micro-stretch the interval (±2%), pick from persisted Suggest candidates, and author a transition cue. Saved calibrations become the trusted Effective Grid (never overwritten by re-analysis), and the scheduler honors the cue as the preferred transition start whenever a safe full/extended envelope fits under the Mix-Out ceiling — uncalibrated tracks behave exactly as before. Audition plays the in-editor grid through the normal engine path.

## UI mockups

Rendered views of the UI as built today, authored directly from the current `composeApp` implementation (`MixerScreen`/`DeckColumn`/`EditorOverlay`) and its design tokens — the dark token set (`surface-base`, `accent-brand`, `accent-active`), flat tonal layering, display-numeral readouts, and no shadows anywhere.

**Unfolded two-deck mixer** (desktop default / Fold7 unfolded) — toolbar with the MASTER knob, AUTO MIX chip (green fill; warning ring while waiting for a free deck) and Scan Library; per deck: header with SYNC accuracy dot + tempo-adjusted BPM, G/LF/MF/HF gain+EQ faders (automation glow on the driven band), tempo slider with ±0.1 speed bumps, waveform strip with beat ticks and committed mix markers plus the edit-grid entry, progress line with the green mix-zone band, and the jog cluster with the Load affordance; bottom bar: crossfader (`--||--`), bare 16/32/64 mix-window chips and the shared Play/Skip/Stop transport:

![Unfolded two-deck mixer mockup](docs/mockups/mixer-unfolded.jpeg)

**Folded single-deck landscape** (Fold7 folded / selectable on Windows) — one usable deck with ≥48dp controls, no toolbar or library; the crossfader hides when idle and the swipe-up overlay shows it for 5 seconds:

![Folded single-deck mixer mockup](docs/mockups/mixer-folded.jpeg)

**Editor Overlay — Owner Grid/Cue Editor** (Epic 8) — header with the OWNER SET badge (warning dirty dot for unsaved edits) and GHOST engine-grid toggle; the canvas shows phrase blocks, the waveform, the Effective Grid, the BAR 1 anchor, the CUE and MIX-OUT markers, and the AUDITION cursor; below: the position readout, the BAR INDEX / BEAT PHASE / INTERVAL (±2% bound) primitive pills, SET/CLEAR CUE with the persisted SUGGEST candidates and APPLY, and the AUDITION / SAVE / REVERT row:

![Editor overlay mockup](docs/mockups/editor-overlay.jpeg)

The interactive HTML sources live at [`docs/mockups/mixer-unfolded.html`](docs/mockups/mixer-unfolded.html), [`mixer-folded.html`](docs/mockups/mixer-folded.html) and [`editor-overlay.html`](docs/mockups/editor-overlay.html). The older UX-spine planning mockups remain under `_bmad-output/planning-artifacts/ux-designs/` for history.

## Analysis, upgrades and Scan Library

### Two kinds of analysis

1. **MVP playback/picker analysis:** BPM/key resolution and existing analysis-completeness data. Detection runs when required data is missing/outdated; BPM/key results are cached and written back to MP3 tags where supported. An unavailable key retains the picker's BPM-only fallback; new structure documents do not extend the required-analysis gate.
2. **Optional structure enhancement:** a separate, paced whole-track capture supplies raw beat/anchor and energy/novelty signals. Shared core logic derives the measured grid, phrase map and outro anatomy. These documents are stored **only in the local analysis sidecar**, with confidence/provenance and derivation fingerprints—not in MP3 tags.

The latest grid fit removes the 10 ms onset-gap median artefact, checks precision and BPM agreement before adoption, and evaluates confidence on the rounded grid actually stored. Insufficient quantised evidence completes as `LOW_CONFIDENCE`; it does not add an analysis wait. A weak result retains the committed grid, so not every track is guaranteed to become `MEASURED`.

### Updating an existing library

**No manual folder re-ingest or Scan Library press is needed just because the app was updated.** Old grid documents are recognized as stale and eligible tracks are refreshed automatically by background warm-up.

That does **not** mean there is no processing left to do:

- Warm-up works on inactive tracks; loaded, committed/armed and in-flight tracks are protected from grid changes underneath playback.
- Required analysis takes priority. The queue is paced and deduplicated with other structure jobs; completed measured/weak outcomes are not retried endlessly.
- Windows and Android have **separate local caches**. Completing an upgrade on one does not complete the other, even with the same music collection.
- Whole-track capture can take minutes per file and hours for hundreds of tracks. A recorded Fold7 example took about **118 seconds for a 180-second synthetic track** at production pacing. Actual MP3 times vary.
- The millisecond interval-fit benchmark below measures only the calculation **after capture**, not the complete per-track upgrade.

### What the Scan Library button means

**Scan Library is an action, not an “analysis required” indicator.** It walks all indexed tracks and can:

- detect missing/outdated required analysis;
- verify a decoded length that has not been measured;
- promote an eligible inactive grid and refresh its structure documents.

`Scanning 2 / 264` means **two entries have been processed out of 264**, whether or not each needed work. On the first post-upgrade pass, waiting for paced structure captures can make this progress slow. The scan does not force BPM/key detection for every valid cached track.

Keep playback paused while a manual scan runs. There is currently no user-facing cancel-scan control. The completion message counts BPM/key analysis and length verification, **not structure promotions**, so it can say “already analyzed” after significant structure work; that feedback is a known limitation.

Scan Library checks the **indexed library**. It is not a folder/file-watch service or a replacement for the folder-ingest flow when adding music.

## Stack

- Kotlin **2.4.10**, Compose Multiplatform **1.11.1**, JVM/toolchain **17**.
- SQLDelight **2.3.2**, kotlinx.serialization **1.11.0**, kotlinx.coroutines **1.9.0**.
- Android SDK/target **36**, minSdk **23**; NDK **27.2.12479018**, CMake **3.22.1**.
- Oboe **1.10.0** and MediaCodec/MediaExtractor on Android; JavaSound + JLayer on desktop.
- SoundTouch **2.4.1** for per-deck live time-stretch/pitch. BPM/key detection and structure-signal capture use the shared Kotlin kernels in `platformAudio`.
- jaudiotagger **3.0.1** for MP3 tags; AndroidX media-session/service adapters for Android Auto and background playback.

Pinned dependencies are in [the version catalog](gradle/libs.versions.toml) and module/native build files. Android packaging currently emits non-blocking D8 Kotlin-metadata warnings; the latest debug build and selected ART tests passed with the existing pins.

## Architecture

Three modules keep shared decisions separate from platform audio and UI:

| Module | Responsibility |
| --- | --- |
| `sharedCore` | Pure common decision/grid/scheduling logic and ports, plus shared analysis orchestration, sidecar and session persistence. |
| `platformAudio` | Decoders, raw detection kernels/port and Android/native or desktop audio sinks. |
| `composeApp` | Shared Compose UI that reads state/emits commands, with thin Android and Windows roots. |

Key invariants:

- **One authoritative MixerState:** user input and automation use the same commands/reducer; controls project state rather than keeping a second mixer model.
- **Audio-frame timing:** musical targets, gain ramps and jog bends use the master frame clock and committed source/audible coordinate conversions, not wall-clock musical scheduling.
- **Realtime separation:** decoding/capture/persistence stay outside the render callback; the audio side consumes predecoded buffers and committed targets.
- **Additive structure data:** confidence-gated sidecar documents and fingerprints separate missing/stale/weak structure from required MVP analysis. Promotion is guarded against both activation and concurrent row changes.

## Repository layout

```text
composeApp/                  shared UI and Android/desktop roots
sharedCore/                  state, decisions, analysis orchestration and persistence
platformAudio/               decode, detection kernels and audio engines
tools/auto-mix-diagnostics/  cross-target timing/capture diagnostics
_bmad-output/                planning, stories, verification and run logs
run-windows-client.bat       build/run the Windows client from source
build-all.bat                desktop distribution + Android debug APK
make-release.bat             release build: signed APK + Windows image zip + draft GitHub release
tools/                       release helper scripts (stage-release.ps1, release-notes-template.md)
```

## Build and run

Use the **Gradle-provisioned JDK 17**, not JDK 21 or a newer JVM from PATH. Ensure the provisioned toolchain exists and set it explicitly in PowerShell before ad hoc Gradle commands:

```powershell
$env:JAVA_HOME = "$env:USERPROFILE\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"
```

The Android SDK must be configured for APK builds; the native versions above are pinned by the project. A desktop SoundTouch JNI DLL is included in resources. Rebuilding that DLL requires the CMake/MSVC setup described by `buildDesktopSoundTouch` in [platformAudio's build](platformAudio/build.gradle.kts).

### Windows client from source

```powershell
.\run-windows-client.bat
```

The launcher builds/runs `:composeApp:run`; closing the app ends the launcher. Set `JAVA_HOME` as above rather than relying on a newer installed Java.

### Android test APK

```powershell
.\gradlew.bat :composeApp:assembleDebug
```

Output: `composeApp\build\outputs\apk\debug\composeApp-debug.apk`.

The debug build produced by this command is a development artifact — released APKs come from `make-release.bat` (see [Releases on GitHub](#releases-on-github)). The latest verified APK is the signed **release** build `1.0.0` / versionCode `1`, package `com.ocbpautomixer.app`: `apksigner` verification passed (v1 JAR + v2 APK schemes) and all four ABIs are present. Generated APKs are git-ignored build outputs, not GitHub source files; release assets are uploaded explicitly by `make-release.bat`.

With Android platform-tools/USB debugging configured:

```powershell
adb devices
adb -s "<device-serial>" install -r composeApp\build\outputs\apk\debug\composeApp-debug.apk
```

Use an update install to retain app data; uninstalling or clearing app data removes that device's local index/cache and requires normal setup again.

### Both targets / packaged desktop app

```powershell
.\build-all.bat
# Equivalent:
.\gradlew.bat :composeApp:createDistributable :composeApp:assembleDebug
```

The desktop distribution is under `composeApp\build\compose\binaries\main\app\OCBPAutoMixer\` — a self-contained jpackage app image whose `OCBPAutoMixer.exe` bundles its own runtime (recipients need no Java installed). Close a running packaged copy before rebuilding its distribution to avoid locked files.

### Releases on GitHub

Release builds are made by `make-release.bat` (requires `gh` CLI authenticated). For release `X.Y.Z`:

1. In `gradle.properties`, set `app.versionName` to `X.Y.Z` and bump `app.versionCode` (it must increase for every release, even a Windows-only one, or future Fold7 updates will not install over the installed app).
2. Commit or stash your work — the script refuses a dirty tree so the release tag matches the code that was built.
3. Run `.\make-release.bat X.Y.Z` (JDK 17 as above). It runs the desktop test suites, builds the signed Android APK and the Windows self-contained app image, stages both under the gitignored `dist\`, and creates a **draft** GitHub release `vX.Y.Z` pinned to the built commit. Optional `--skip-tests` skips the suites.
4. Edit `dist\release-notes-vX.Y.Z.md` (copies the template from `tools\release-notes-template.md`), refresh the draft with `gh release edit vX.Y.Z --notes-file dist\release-notes-vX.Y.Z.md`, then publish it with `gh release publish vX.Y.Z`.

Artifacts: `dist\OCBP-Auto-Mixer-X.Y.Z-windows-x64.zip` (just unzip and run) and `dist\OCBP-Auto-Mixer-X.Y.Z-android.apk`. The Android release key is a **gitignored self-signed keystore** (`keystore.properties` + `keystore\ocbp-release.jks`; credentials in the gitignored `keystore.properties`). Back both files up together — changing the signing key means APK updates stop installing over the existing app.

## Testing

Desktop JVM suites are the primary automated regression surface. Use the same JDK 17 setup:

```powershell
$env:JAVA_HOME = "$env:USERPROFILE\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"
.\gradlew.bat :sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest
```

Android instrumented suites on a connected device/emulator:

```powershell
$env:JAVA_HOME = "$env:USERPROFILE\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"
$env:ANDROID_SERIAL = "<device-serial>"
.\gradlew.bat :platformAudio:connectedDebugAndroidTest
.\gradlew.bat :composeApp:connectedDebugAndroidTest
```

Real-library probes are opt-in and need local, git-ignored MP3 fixtures:

```powershell
$env:JAVA_HOME = "$env:USERPROFILE\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"
$env:OCBP_GRID_PROBE = "1"
.\gradlew.bat :platformAudio:desktopTest --tests '*RealLibraryBeatGridProbeTest'
$env:OCBP_GRID_PROBE = $null
```

### Latest recorded verification — 10 November 2026 (v1.0.0 release run)

Release build of `v1.0.0` from `master` `c53afbd` via `make-release.bat`:

| Gate | Passed | Failed | Skipped |
| --- | ---: | ---: | ---: |
| sharedCore JVM | 803 | 0 | 0 |
| platformAudio desktop | 167 | 0 | 4 opt-in |
| Compose desktop | 479 | 0 | 0 |

**1,449 desktop passes, 0 failures**; the release leg also built the signed Android release APK (all four ABIs) and the Windows self-contained app image. APK checks: `aapt` badging shows `versionName='1.0.0'` / `versionCode='1'`; `apksigner verify` passes (v1 JAR + v2 APK schemes, one self-signed release signer). Android instrumented suites are **not** part of this release gate (desktop suites are the release surface) — the latest instrumented evidence remains the earlier recorded runs. Live listening validation on Windows + Fold7 is still outstanding by design; see the release notes.

### Previous recorded verification — 30 October 2026

| Gate | Passed | Failed | Skipped |
| --- | ---: | ---: | ---: |
| sharedCore JVM | 720 | 0 | 0 |
| platformAudio desktop | 149 | 0 | 3 opt-in |
| Compose desktop | 97 | 0 | 0 |
| Selected Fold7 structure promotion/degradation suites | 19 | 0 | 1 unrelated cost case |

**966 desktop passes**, plus all three Android Kotlin compiles. The Fold7 run included committed grid-fit cost assertions. Four six-minute synthetic-period warmed fit medians were **4.27–8.24 ms on Fold7** and **2.24–4.32 ms on desktop**; first-use costs and whole-track capture are separate and are not represented by these figures.

A separate focused/real-file run passed **115 cases** (overlapping the suites above); the independent-fixture-cohort control passed with only its absent numbered cohort skipped. The three preserved numbered fixtures promoted to measured grids with phrase maps. This is recorded evidence, **not** a new full car/UI/listening parity gate or a guarantee of underrun-free live playback.

See the [Story 6.5 review and final evidence](_bmad-output/test-artifacts/story-6-5-review-2026-10-30.md) and [APK build record](_bmad-output/routines/logs/fold7-apk-build-2026-10-30.md) for reproduction commands and limits.

## Known limitations and remaining work

- **Measured-grid rate versus BPM lock:** tempo locking still uses reported BPM, which can differ from an adopted measured period. Long blends can drift even with a good grid; this pre-existing integration follow-up was not fixed by Story 6.5.
- **Not all grids can be promoted:** noisy/insufficient evidence, half/double-pulse locks and BPM disagreement can leave a completed weak result. Weak promotion keeps the existing committed grid, including a bad legacy grid; it does not promise to repair every track.
- **Deferred review findings** (owner-triaged 2026-11-09): transport/HELD handling, synchronous/failed seeks, scan concurrency/cancellation/feedback, desktop stretch-producer races and some visual/accessibility behaviour remain recorded. Their presence on `master` does not mean those findings were fixed.
- **Live audio still needs validation:** the recent approximately 12-minute Windows run exited normally but logged 20 underruns. Automated passes do not erase that observation or establish its cause.
- **Still deferred:** YT Music companion/handoff, adaptive device latency, bundled-ffmpeg/full-format coverage, desktop FLAC, full folder re-scan/file watching, CI and crash reporting. Production release signing + GitHub release packaging exist via `make-release.bat` (gitignored self-signed local keystore); the first release, **v1.0.0**, is published. Phrase/outro **engine analysis is implemented**, not part of this deferred list.

The [deferred-work ledger](_bmad-output/implementation-artifacts/deferred-work.md) and per-story review records contain the detailed findings and accepted scope boundaries.

## Development workflow

Development follows BMad spec-driven workflows: PRD → epics/stories → spec/story context → implementation → independent code review. Planning, stories, verification and run logs live under `_bmad-output/`; the [epic breakdown](_bmad-output/planning-artifacts/epics.md), [sprint tracker](_bmad-output/implementation-artifacts/sprint-status.yaml) and [agent instructions](AGENTS.md) are the detailed sources of truth.

The feature branch is retained for history. `master` contains its merged application code; open findings remain explicitly tracked rather than silently presented as completed fixes.
