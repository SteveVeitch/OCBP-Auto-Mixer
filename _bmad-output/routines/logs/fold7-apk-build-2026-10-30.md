# Run: Fold7 test APK build — 2026-10-30

## Summary
Built an installable debug APK from the current working tree for the owner's Fold7 testing.
Verified the APK signature and required ARM64 native audio library. The Windows client was left
running, and no APK was installed on the phone.

## Agents

### 🔧 GPT-6.1 Sol (build)
**Tools used:** read (2×), glob (2×), shell (2×), skill (1×), patch (1×), parallel wrapper (2×).
Counts cover this packaging-only task, not the preceding story/review sessions.
**Files changed:** generated `composeApp/build/outputs/apk/debug/composeApp-debug.apk` and its
`output-metadata.json`; added this run log. No application source/build configuration was edited.
**Commands run:** `gradlew.bat :composeApp:assembleDebug --console=plain`, `Get-FileHash`,
SDK `apksigner.bat verify --verbose`, and a native-window process check.

#### Actions
- Read the application build configuration and confirmed the debug application/package settings.
- Set `JAVA_HOME` to `%USERPROFILE%\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2` before
  Gradle and signature verification; no newer JVM was used.
- Assembled the debug APK successfully in 17 seconds (85 tasks: 12 executed, 1 cached, 72 current).
- Verified ARM64 libraries, including `lib/arm64-v8a/libocbp_audio.so`, `liboboe.so`,
  `libc++_shared.so` and `libandroidx.graphics.path.so`.
- Verified APK signatures: v1 and v2 both true, verifier exit code 0, one signer.
- Confirmed the Windows client window remained open (PID 23032); did not stop/restart it.

#### Narrative
The owner requested a test APK rather than an installation or a code change. The standard
application assemble task packages the reviewed source with its Android native audio dependencies.
Signature/ABI checks establish that this is a signed application APK containing Fold7-compatible
ARM64 audio code; no new on-device playback result is claimed.

## Test Results
No test suites run in this packaging-only task. Build, APK signature verification and ARM64
payload checks passed. D8 metadata warnings and apksigner META-INF advisories were printed;
both commands completed successfully, and no packaging/toolchain changes were made to suppress them.

## Commits
No commits this task. No push.

## Notes
- APK: `C:/Users/steve/Documents/OCBP Auto Mixer/composeApp/build/outputs/apk/debug/composeApp-debug.apk`
- Size: **26,420,953 bytes (25.20 MiB)**; built **2026-10-30 20:56:58**.
- SHA-256: `4AD7CDA347B3E720AEAEE833AE02EBAB2409A9AD8919A9DBC31CA0EDB0E76747`.
- Application ID: `com.ocbpautomixer.app`; debug version `0.1.0`, versionCode `1`, minSdk `23`.
- Build log: `C:/Users/steve/AppData/Local/Temp/opencode/fold7-apk-build-2026-10-30.log`.
- No device installation, app-data reset, library rescan or manual tag rewrite was performed.
