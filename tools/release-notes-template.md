# OCBP Auto Mixer <version>

<!-- Replace <version> and fill the sections below before publishing.
     The status language mirrors the README so the release does not overclaim. -->

## Status

Working build of an active hobby project; not a claim of production-ready or glitch-free playback. Open review findings are listed in the README.

## What changed

- (summarize commits since the previous release)

## Install

- Windows: unzip and run `OCBPAutoMixer.exe`. The app bundles its own runtime; no Java install needed.
- Fold7: sideload the APK (package `com.ocbpautomixer.app`, arm64-v8a + x86_64). Install over a previous release to keep your app data; uninstalling clears that device's local index/cache and the setup starts over.
- First Fold7 install: allow your browser or file manager to install unknown apps, then install the APK.

## Known limitations (carry-over from the README)

- Live underruns observed on a recorded Windows run still need investigation.
- Measured-grid rate vs reported-BPM tempo lock can drift over long blends; weak grids may not promote.

## Third-party

- JLayer and SoundTouch (LGPL) are used; SoundTouch sources are vendored at `platformAudio/src/nativeInterop/cpp/soundtouch`.
- jaudiotagger is used for MP3 tag read/write.

## Verification

- Desktop suites run by make-release.bat: `:sharedCore:jvmTest`, `:platformAudio:desktopTest`, `:composeApp:desktopTest` (record the pass counts here).
- APK checks: versionName/versionCode from the manifest and an apksigner signature verification.