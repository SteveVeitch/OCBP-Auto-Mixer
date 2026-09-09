# OCBP Auto Mixer

A hands-free auto-DJ app for Android and Windows 11. Grant it a folder of MP3s/WAVs and it beat-matches, key-matches (Camelot), and crossfades between tracks indefinitely — while leaving you full DJ control whenever you want to take over.

One Kotlin Multiplatform + Compose Multiplatform codebase runs on both targets with a single shared decision core and shared UI.

## Features

- **Library** — grant a folder (Android SAF tree picker / Windows folder dialog), ingest, browse, and filter by Genre / Artist / Album / Year, plus an "include all" mode. Reads and writes real MP3 tags (jaudiotagger).
- **Decks & control surface** — two decks with per-deck 3-band EQ, master volume, crossfader, CDJ-style tempo slider with ±0.1 speed-bump buttons, phase-only jog, and a sync/BPM indicator. Every control is bidirectional true-state: whoever moves it — you or the automation — the surface agrees.
- **Auto-mix engine** — on-load BPM/key detection (written back to the MP3 tag so repeat loads are instant), beat-grid and bar-phase scheduling, harmonic next-track picking (±8–10% BPM + Camelot wheel, no-repeat pool), bar-aligned transitions with smooth per-deck gain envelopes, a live-adjustable mix window (16/32/64 bars), skip/force-track overrides, and a continuous two-deck loop with no dead air.
- **Sessions** — the whole session (MixerState + decision timeline) serializes and restores across kill/restart, resuming at the same musical point (epoch re-anchor).
- **Android Auto** — registers as a media app with its own icon and projects the same state (now-playing, progress, play/pause/skip/stop) through the same command pipeline — no second engine.
- **Folded/unfolded** — two-deck view unfolded; single-deck, finger-sized landscape controls when the Fold7 is folded (Windows offers both view states for parity).

## Stack

- Kotlin 2.4.10, Compose Multiplatform 1.11.1
- SQLDelight 2.3.2 — one shared schema (tracks, tags, analysis, session, no-repeat pool) compiled for Android + Desktop
- Oboe 1.10.0 — low-latency audio on Android (OpenSL ES fallback on 23–26)
- JavaSound + JLayer — desktop decoding (mp3 + wav, platform parity)
- SoundTouch 2.4.1 — per-deck time-stretch/pitch and BPM estimation
- MediaCodec/MediaExtractor — Android decoding, resolving `content://` URIs natively
- kotlinx.serialization — all persistence, pinned to the Kotlin 2.4.10 lockstep
- Android minSdk 23, media foreground service (`mediaPlayback`)

## Architecture

Three modules with a hard dependency rule — no module reaches across its level:

| Module | Responsibility |
| --- | --- |
| `sharedCore` | Pure decision core: MixerState + command pipeline/reducer, auto-DJ picker/scheduler, analysis resolver, sidecar + session persistence. Zero platform dependencies. |
| `platformAudio` | Thin platform sinks: decoders (MediaCodec / JavaSound+JLayer), analysis kernels + detection port, per-target audio engines (Oboe native / fixed-buffer desktop). |
| `composeApp` | Shared Compose UI that reads state and emits commands; thin Android / Windows roots. |

The design invariants that keep both targets identical:

- **One authoritative MixerState.** All user input and automation flow as commands through one pipeline; a single reducer applies them; the UI is a pure projection.
- **Lock-free audio discipline.** A single real-time callback pulls committed snapshots and pre-decoded ring buffers — it never blocks, allocates, calls platform APIs, or originates a target. A master frame clock drives all scheduling; the control thread is event-driven, never polling.
- **Analysis is shared and lazy.** BPM/key detection runs in shared `BpmDetector`/`KeyDetector` kernels over an identical 48 kHz stereo float contract on both targets (spectral-flux onset, octave disambiguation, 60 s window); results write back to the MP3 tag with derived data in a versioned sidecar cache.

## Repository layout

```
composeApp/      shared UI + desktop/Android roots
sharedCore/      pure decision core (shared)
platformAudio/   decoders, analysis, per-target audio engines
_bmad-output/    BMad spec-driven artifacts (PRDs, epics, stories, tests, run logs)
build-all.bat    one-shot build for both targets
```

## Building

Requirements: **JDK 17** and the **Android SDK** (Android target only).

`build-all.bat` builds both targets (Windows desktop app + Android debug APK):

```bat
build-all.bat
```

Equivalent Gradle invocation (PowerShell):

```powershell
$env:JAVA_HOME = "C:\path\to\jdk-17"
.\gradlew.bat :composeApp:createDistributable :composeApp:assembleDebug
```

Artifacts:

- **Windows app:** `composeApp\build\compose\binaries\main\app\composeApp\app`
- **Android APK:** `composeApp\build\outputs\apk\debug\composeApp-debug.apk`

Install the APK on a device (USB debugging or wireless debugging):

```
adb install -r composeApp\build\outputs\apk\debug\composeApp-debug.apk
```

## Testing

Desktop is the primary automated test surface — all shared behavior is covered there and runs in CI-like fashion locally:

```powershell
.\gradlew.bat :sharedCore:jvmTest          # core: deck, reducer, engine, picker, analysis
.\gradlew.bat :platformAudio:desktopTest   # desktop render graph, decode, detection
.\gradlew.bat :composeApp:desktopTest      # shared UI
```

Android instrumented tests on a connected device/emulator:

```powershell
.\gradlew.bat :platformAudio:connectedDebugAndroidTest
.\gradlew.bat :composeApp:connectedDebugAndroidTest
```

## Status

All four epics are complete and code-reviewed; both targets pass the cross-target parity gate:

- **Epic 1 — Music Library & Filtering** — folder grant, ingest, browse, tag filtering, folder config ✅
- **Epic 2 — Decks & DJ Control Surface** — frame clock, analysis lane, decks, EQ/master/crossfader/tempo/jog, layout parity ✅
- **Epic 3 — Hands-Free Auto-Mix Engine** — picker, beat-grid scheduling, commit gating, transitions, continuous loop, overrides, serialization contract ✅
- **Epic 4 — Sessions, Android Auto & Parity** — session restore, foreground service, Android Auto projection, cross-target parity gate ✅

Deferred to post-MVP: YT Music third-deck companion (accessibility bridge + handoff), musical phrase/structure detection and phrase markers, device-adaptive latency tuning, bundled-ffmpeg format coverage, library re-scan/file-watch, FLAC on desktop, CI pipeline / code signing / crash reporting.

## Development workflow

This project is developed under BMad spec-driven development: PRDs, architecture, epics, per-story specs, test designs, and session run logs all live under `_bmad-output/` and are the source of truth for how each feature was planned, built, and verified.