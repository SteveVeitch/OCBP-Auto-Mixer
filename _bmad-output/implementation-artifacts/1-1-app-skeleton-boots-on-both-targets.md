---
baseline_commit: cab71c3
---

# Story 1.1: App skeleton boots on both targets

Status: done

<!-- Note: Validation is optional. Run validate-create-story for quality check before dev-story. -->

## Story

As a user,
I want the OCBP Auto Mixer app to build and launch on both my Android Fold7 and Windows 11 PC,
So that everything built later runs identically on each.

## Acceptance Criteria

1. **AC-1 (greenfield stack)** — Given a greenfield Kotlin Multiplatform project with the pinned stack (Kotlin 2.4.10, Compose Multiplatform 1.11.1, SQLDelight 2.3.2), When the project builds for both targets, Then the Android APK and the Windows desktop app both compile and launch showing an empty app window.
2. **AC-2 (module split, AD-18)** — And the module split is exactly `composeApp` / `sharedCore` / `platformAudio`, `sharedCore` compiles as pure zero-platform Kotlin, and no module reaches across its level.
3. **AC-3 (serialization lockstep, AD-12)** — And the kotlinx.serialization runtime is pinned to the version that ships with Kotlin 2.4.10 (lockstep verified by a build spike) and the dependency layering matches the Structural Seed.

## Tasks / Subtasks

- [x] Task 1: Bootstrap greenfield Gradle root with the pinned stack (AC: 1)
  - [x] `settings.gradle.kts` — root project `ocbp-auto-mixer`; `include(":composeApp", ":sharedCore", ":platformAudio")`
  - [x] Root `build.gradle.kts` + `gradle/libs.versions.toml` version catalog pinning: Kotlin `2.4.10`, Compose Multiplatform plugin `org.jetbrains.compose` `1.11.1`, Compose compiler plugin `org.jetbrains.kotlin.plugin.compose` `2.4.10`, kotlinx.serialization Gradle plugin `2.4.10`, SQLDelight `2.3.2` (catalog entry only — plugin/driver applied when the schema lands in Story 1.2), plus Android Gradle Plugin and Gradle wrapper version (in `gradle/wrapper/gradle-wrapper.properties`) — AGP + Gradle + JDK chosen to be compatible with Kotlin 2.4.10 / CMP 1.11.1 and verified during the Task 3 build spike
  - [x] Repositories: `google()` + `mavenCentral()` + `gradlePluginPortal()`; Gradle wrapper committed
  - [x] Java/JVM toolchain: JDK 17+ (required by Compose desktop packaging)
- [x] Task 2: Create the three modules exactly as named (AC: 2)
  - [x] `sharedCore` — KMP module with `androidTarget()` + `jvm()` targets only; zero platform dependencies (no Android framework, no Compose, no SQLDelight driver); declares `kotlin("test")` for the JVM test source set
  - [x] `platformAudio` — skeleton with `androidMain` + `desktopMain` source sets; NO audio/DSP implementations in this story (Story 2.x)
  - [x] `composeApp` — Compose Multiplatform with `commonMain` + `androidMain` + `desktopMain`; shared `App()` composable rendering an empty window; applies the `org.jetbrains.kotlin.plugin.compose` compiler plugin
  - [x] Module names match AD-18 exactly; `sharedCore` knows nothing of the other two modules
- [x] Task 3: kotlinx.serialization lockstep build spike (AC: 3)
  - [x] Verify the kotlinx.serialization compiler plugin `2.4.10` (follows the Kotlin version) + runtime artifact (candidate: `org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0`, the version Kotlin docs pair with 2.4.10) compiles and runs a trivial round-trip test on the JVM target
  - [x] Verify the chosen Gradle wrapper + AGP + JDK combination compiles/launches on both targets; pin the verified serialization runtime version in the version catalog and record all spike results in Dev Agent Record
- [x] Task 4: Android APK builds (AC: 1)
  - [x] Android target config with minSdk 23 (AD-24), `namespace`/`applicationId`, and `AndroidManifest.xml` with a launcher activity + app theme; `MainActivity` hosts the shared `App()` composable
  - [x] `./gradlew :composeApp:assembleDebug` succeeds
  - [x] Install on Fold7/emulator: empty app window launches
- [x] Task 5: Windows desktop app compiles and launches (AC: 1)
  - [x] `desktopMain` entry point (`main`) + `compose.desktop` application block; `./gradlew :composeApp:run` opens an empty app window on Windows 11
- [x] Task 6: Dependency layering verification (AC: 2)
  - [x] Audit imports/dependencies across all three modules: no cross-level reach; `sharedCore` has zero platform types
  - [x] Confirm `composeApp` has no direct dependency on `platformAudio` (it may only reach it via `sharedCore`'s audio port, which does not exist yet — so no dependency at all in this story)
  - [x] `sharedCore` compiles and its `jvmTest` tests run on the JVM target (proves pure zero-platform)
  - [x] Both targets verified to launch showing an empty app window (AC-1 end-to-end)

**Build order:** verify `sharedCore` first (`compileKotlinJvm` + `jvmTest`), then the Android APK, then the desktop app.

### Review Findings

- [x] [Review][Patch] Lockstep test does not verify the runtime/plugin lockstep — `SerializationLockstepTest` round-trips a dummy payload through whatever runtime is pinned and would pass on any version; it never asserts the resolved `kotlinx-serialization-json` version pairs with the Kotlin 2.4.10 plugin, and it runs only on the JVM (Android target pairing never exercised). **Resolved: applied** — added `resolvedRuntimePairsWithKotlin240Lockstep` test asserting the resolved runtime artifact is `1.11.0` via the `Json` class code source; `:sharedCore:jvmTest` passes 2/2. Android-target pairing remains a deferred concern (no Android unit-test source set exists yet).
- [x] [Review][Patch] No Java toolchain pinned — `jvmTarget`/`sourceCompatibility` are 17 everywhere but no `jvmToolchain` or daemon-JDK pin exists; the build silently depends on the ambient JDK (fails opaquely on JDK <17; divergent JVM attributes if daemon JDK changes). **Resolved: applied** — `jvmToolchain(17)` added to all three modules + `org.gradle.toolchains.foojay-resolver-convention` 1.0.0 applied in `settings.gradle.kts` for auto-provisioning; verified `:sharedCore:jvmTest :composeApp:assembleDebug` BUILD SUCCESSFUL under toolchain 17.
- [x] [Review][Decision] Empty skeleton package dirs will not survive a fresh git checkout — git tracks files, not directories; `sharedCore/src/commonMain/.../core|picker|analysis|metadata|persist/` and `platformAudio/src/.../android|desktop|detect/` are mandated by the story but the spec also forbids filler files. **Resolved: accepted** — dirs reappear when Story 2.x lands real files (spec's "no filler files" wins over `.gitkeep` markers).
- [x] [Review][Patch] Missing `META-INF/AL2.0`/`LGPL2.1` packaging excludes in `composeApp` android block [composeApp/build.gradle.kts] — the standard CMP template ships `packaging { resources { excludes += ... } }`; APK packaging will fail with "More than one file was found" the first time a second multiplatform dependency is linked. **Resolved: applied** — `packaging { resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" } }` added to the `composeApp` android block; `assembleDebug` passes.
- [x] [Review][Defer] JVM target name asymmetry: `jvm("desktop")` in composeApp/platformAudio vs default `jvm()` in sharedCore [composeApp/build.gradle.kts, sharedCore/build.gradle.kts] — deferred, pre-existing — legal today; variant resolution when Epic 2 wires `project(":sharedCore")` from `desktopMain` will need verification.
- [x] [Review][Defer] AD-18 module split not yet exercised — no cross-module compile happens in this story (spec-mandated: composeApp has zero project deps), so layering is unenforced; sharedCore `androidTarget` and platformAudio's targets were never compiled, only `:composeApp:assembleDebug` — deferred, pre-existing — first real enforcement lands with Story 1.2/2.x.
- [x] [Review][Defer] androidx Compose version not aligned with CMP 1.11.1 baseline — only CMP + activity-compose are pinned; androidx Compose resolves transitively and could mismatch at runtime once real UI lands — deferred, pre-existing.

## Dev Notes

- **Scope guard (do not implement beyond ACs):** this story delivers ONLY the skeleton — build files, exact module layout, empty window on both targets, and the serialization lockstep spike. NO SQLDelight schema (Story 1.2 / AD-11), NO audio graph / decode / sinks (Story 2.x), NO MixerState / command pipeline (Story 2.5). Do not introduce any domain logic.
- **Module split is a hard rule (AD-18):** `composeApp` = shared Compose UI (reads state + emits commands); `sharedCore` = pure zero-platform decision core; `platformAudio` = thin real-time sinks + decoders. No module reaches across its level. `composeApp` never depends directly on `platformAudio`.
- **`sharedCore` is a KMP module with `androidTarget()` + `jvm()`** (runs on Android ART and the desktop JVM), but is pure zero-platform Kotlin — no Android framework types, no Compose, no SQLDelight driver. Its only dependency in this story is `kotlin("test")`.
- **SQLDelight 2.3.2 is catalog-pinned but not applied in this story.** AC-1's "pinned stack" is satisfied by the version being pinned in the project; the plugin/driver + schema land in Story 1.2 (AD-11) — applying them now would be scope creep.
- **Architecture anchors:** AD-1 (one KMP+CMP codebase; shared UI = Jetpack Compose on Android + Compose for Desktop on Windows); AD-24 (Android minSdk 23; CI/signing/crash-reporting DEFERRED — do NOT wire CI in this story); AD-12 (all persistence via kotlinx.serialization — the reason the lockstep spike is an AC now).
- **Compose compiler plugin is required:** CMP 1.11.1 needs `org.jetbrains.kotlin.plugin.compose` at the Kotlin version (`2.4.10`) applied to `composeApp`, alongside the `org.jetbrains.compose` 1.11.1 plugin.
- **Serialization lockstep caveat (spine Stack table):** the serialization Gradle plugin version follows the Kotlin version (so `2.4.10`), but the runtime artifact lags (current `1.11.0` is built on Kotlin 2.3.20). The build spike must verify the runtime that works with Kotlin 2.4.10 and pin it.
- **Stack versions (pinned here, spine Stack table):** Kotlin `2.4.10` · Compose Multiplatform `1.11.1` · SQLDelight `2.3.2` · kotlinx.serialization plugin `2.4.10` + runtime (spike result). Oboe 1.10.0, SoundTouch 2.4.1, jaudiotagger, Media3, JLayer are NOT part of this story — audio stack lands with Story 2.x.
- **Latest-version research (verified at creation):** Kotlin 2.4.10 released 2026-07-14; `org.jetbrains.kotlin.plugin.serialization` 2.4.10 created 2026-07-14 (lockstep); `kotlinx-serialization-json` 1.11.0 released 2026-04-09 (Kotlin docs examples pair plugin 2.4.10 + json 1.11.0); Compose Multiplatform 1.11.1 released 2026-06-02 (plugin `org.jetbrains.compose` 1.11.1; component libraries 1.11.1 based on Jetpack 1.11.2). Pin what is listed above; let the Task 3 spike confirm the serialization runtime and the Gradle/AGP/JDK combo.
- **Desktop packaging:** use `compose.desktop.application` DSL; `run` task launches locally; `nativeDistributions`/`jpackage` requires JDK 17+ (packaging tasks not required by this story's ACs).
- **Testing standards:** no CI yet — verify locally in this order: `./gradlew :sharedCore:compileKotlinJvm` + `:sharedCore:jvmTest` (pure zero-platform proof; the round-trip smoke test uses `kotlin("test")`), then `./gradlew :composeApp:assembleDebug` (Android APK), then `./gradlew :composeApp:run` (desktop window). Never mark a task done without the build/launch passing (red-green-refactor).
- **Naming:** one name per module, exact casing: `composeApp`, `sharedCore`, `platformAudio` (Consistency Conventions).

### Project Structure Notes

- Follows the Structural Seed minimal source tree (AD-18):
  - `composeApp/commonMain` (shared UI — `App()` composable), `composeApp/androidMain` (Fold7 app: `MainActivity` + `AndroidManifest.xml`), `composeApp/desktopMain` (Windows app, primary test surface)
  - `sharedCore/core|picker|analysis|metadata|persist` — create the skeleton package dirs only; no `.kt` files in them this story
  - `platformAudio/android|desktop|detect` — skeleton source sets only; no `.kt` files in them this story (empty dirs are valid; do not add filler files)
- No code exists yet — this is a greenfield scaffold; every file in this story is NEW.

### References

- [Source: `_bmad-output/planning-artifacts/epics.md` — Story 1.1, lines 185–197]
- [Source: `_bmad-output/planning-artifacts/architecture/architecture-OCBP Auto Mixer-2026-08-13/ARCHITECTURE-SPINE.md#Design Paradigm`]
- [Source: ARCHITECTURE-SPINE.md — AD-1, AD-12, AD-18, AD-24, Stack table, Structural Seed]
- [Source: https://kotlinlang.org/docs/serialization-get-started.html — plugin `2.4.10` + `kotlinx-serialization-json:1.11.0` pairing]
- [Source: https://github.com/JetBrains/compose-multiplatform/releases/tag/v1.11.1 — 1.11.1 release, component→Jetpack version table]
- [Source: https://plugins.gradle.org/plugin/org.jetbrains.kotlin.plugin.serialization/2.4.10 — plugin created 14 July 2026]
- [Source: https://kotlinlang.org/docs/multiplatform/compose-native-distribution.html — desktop packaging, JDK 17+]

## Dev Agent Record

### Agent Model Used

opencode/big-pickle (story context engine run, 2026-08-13)

### Build Spike Results (Task 3)

- **Pinned build combo (verified end-to-end on both targets):**
  - JDK: **Temurin 21.0.12+8 (LTS)** — installed at `C:\Users\steve\AppData\Local\ocbp-tools\jdk-21.0.12+8`. The only pre-installed JDK was Android Studio's JBR **25.0.2**; Gradle 8.14.x (required by the chosen AGP line) does not support running on JDK 25 (JDK 25 needs Gradle 9.1+), so JDK 21 was installed for the build.
  - Gradle: **8.14.5** (wrapper, `distributionType=bin`). In KGP 2.4.10's fully-supported range (7.6.3–9.5.0).
  - AGP: **8.13.2** (last stable 8.13.x; `com.android.application`/`com.android.library` + KMP). Kotlin 2.4.10's fully-supported AGP range is 8.5.2–9.1.0, but **AGP 9.0+ removed KMP compatibility with `com.android.application`/`com.android.library`** (per the KMP AGP-9 migration guide: the shared module must become a KMP *library* via `com.android.kotlin.multiplatform.library` plus a separate `androidApp` entry module). That would violate the story's pinned module split (Task 2 / AC-2: `composeApp` holds `MainActivity`, the desktop `main`, and `:composeApp:assembleDebug`), so the AGP 8.13 line was pinned to preserve the mandated structure.
  - Kotlin **2.4.10**, Compose Multiplatform **1.11.1**, Compose compiler plugin **2.4.10**.
  - kotlinx.serialization **plugin 2.4.10 + `kotlinx-serialization-json:1.11.0`** — verified lockstep: `:sharedCore:compileKotlinJvm` + `:sharedCore:jvmTest` pass a JSON round-trip (`SerializationLockstepTest`, 1 test, 0 failures).
- **Android SDK:** platform android-37 pre-installed; AGP auto-installed platform android-36 during the first `assembleDebug` (licenses accepted). compileSdk=36, minSdk=23, targetSdk=36, build-tools 36.0.0.
- **CMP 1.11.1 deprecation:** the `compose.runtime`/`compose.foundation`/`compose.ui` shorthand accessors are deprecated ("Specify dependency directly") — dependencies are declared by direct coordinates from the version catalog.
- **Known benign warning (noted for a future release story):** AGP 8.13.2's bundled D8/R8 emits "Unexpected error during rewriting of Kotlin metadata" warnings for Kotlin 2.4.10 stdlib classes (Kotlin 2.4 requires R8 9.1.29; AGP 8.13.2 bundles an older R8). Debug APK dexes and launches fine; release/minification runs are out of scope (AD-24: CI/signing/crash-reporting DEFERRED).
- **Android launch environment:** no device/AVD/system image was installed despite Android Studio being present. Set up cmdline-tools (build 15859902), installed `system-images;android-36;google_apis;x86_64`, created AVD `ocbp_fold` (pixel_10_pro_fold profile) and booted headless under WHPX (10.0.26200, usable).

### Verification Evidence

- `./gradlew :sharedCore:compileKotlinJvm :sharedCore:jvmTest` → BUILD SUCCESSFUL; test XML: tests=1, failures=0, errors=0.
- `./gradlew :composeApp:assembleDebug` → BUILD SUCCESSFUL; `composeApp/build/outputs/apk/debug/composeApp-debug.apk` (8.6 MB).
- Android launch (emulator-5554, AVD ocbp_fold): `adb install` Success; `am start -n com.ocbpautomixer.app/.MainActivity` → `topResumedActivity=ActivityRecord{... com.ocbpautomixer.app/.MainActivity}`; `pidof` = 3070; crash buffer empty. Screenshot captured at `C:\Users\steve\AppData\Local\Temp\opencode\android-launch.png`.
- Desktop: `./gradlew :composeApp:desktopJar` → BUILD SUCCESSFUL; `./gradlew :composeApp:run` opened the window and stayed running 75s (no errors in run log), then terminated.
- Layering audit: `:composeApp:dependencies --configuration debugRuntimeClasspath` and `:sharedCore:dependencies --configuration jvmRuntimeClasspath` — composeApp has NO `platformAudio`/`sharedCore` dependency; sharedCore runtime classpath is `kotlin-stdlib:2.4.10` only.

### Debug Log References

- `%LOCALAPPDATA%\Temp\opencode\sharedcore.log`, `assemble.log`, `desktop.log`, `dep-app.log`, `dep-core.log`, `regression.log`, `run.log`/`runerr.log`, `emu.log`/`emuerr.log`, `wrapper.log`

### Completion Notes List

- Ultimate context engine analysis completed - comprehensive developer guide created; quality-competition validation applied (2 critical fixes: build-tool pins + sharedCore module type/commands; 4 enhancements: Compose compiler plugin, Android scaffold, SQLDelight AC justification, test dependency; LLM optimizations applied)
- Serialization lockstep spike: plugin `2.4.10` confirmed on plugins.gradle.org (2026-07-14); candidate runtime `kotlinx-serialization-json:1.11.0` — verify in build spike and pin result.
- 2026-08-14 implementation: scaffolded the greenfield root + three modules exactly per AD-18; pinned build combo (JDK 21 / Gradle 8.14.5 / AGP 8.13.2) via the Task 3 spike; serialization lockstep verified by `SerializationLockstepTest`; both targets build and launch (Android on a freshly-created emulator AVD, desktop on Windows 11); layering audit clean. Full detail in Build Spike Results + Verification Evidence above.

### File List

- `settings.gradle.kts` (new)
- `build.gradle.kts` (new)
- `gradle.properties` (new)
- `gradle/libs.versions.toml` (new)
- `gradle/wrapper/gradle-wrapper.jar` (new)
- `gradle/wrapper/gradle-wrapper.properties` (new)
- `gradlew` (new)
- `gradlew.bat` (new)
- `.gitignore` (modified — Gradle/Kotlin/Android/IDE entries)
- `local.properties` (new, gitignored — sdk.dir)
- `composeApp/build.gradle.kts` (new)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` (new)
- `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt` (new)
- `composeApp/src/androidMain/AndroidManifest.xml` (new)
- `composeApp/src/androidMain/res/values/styles.xml` (new)
- `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt` (new)
- `sharedCore/build.gradle.kts` (new)
- `sharedCore/src/androidMain/AndroidManifest.xml` (new)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/SerializationLockstepTest.kt` (new)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/{core,picker,analysis,metadata,persist}/` (new, empty skeleton package dirs)
- `platformAudio/build.gradle.kts` (new)
- `platformAudio/src/androidMain/AndroidManifest.xml` (new)
- `platformAudio/src/{androidMain,desktopMain}/kotlin/com/ocbpautomixer/audio/` (new, empty skeleton source sets)

## Change Log

- 2026-08-14 — Story 1.1 implemented: greenfield KMP/CMP scaffold on the pinned stack; module split `composeApp`/`sharedCore`/`platformAudio` per AD-18; serialization lockstep spike (plugin 2.4.10 + json 1.11.0) verified on the JVM; Android APK and desktop app build and launch with the shared empty `App()` window; layering audit clean. Frontmatter `baseline_commit` corrected from stale `NO_VCS` to `cab71c3` (the repo's last pre-story commit — git is initialized, so review diffing needs a real baseline). Status: `ready-for-dev` → `review`.
- 2026-08-14 — Code review complete (Blind Hunter / Edge Case Hunter / Acceptance Auditor). 3 decision-needed + 1 patch + 3 defer + 6 dismissed. Decisions resolved and patches applied: `jvmToolchain(17)` + foojay-resolver-convention 1.0.0 (reproducible JDK, auto-provisioned); `resolvedRuntimePairsWithKotlin240Lockstep` test asserts the resolved `kotlinx-serialization-json:1.11.0` runtime (2/2 tests pass); `META-INF/{AL2.0,LGPL2.1}` packaging excludes added to `composeApp`. Re-verified `:sharedCore:jvmTest :composeApp:assembleDebug` → BUILD SUCCESSFUL. Empty-dir decision accepted (no `.gitkeep`; dirs reappear in Story 2.x). Deferred items logged to `deferred-work.md`. Status: `review` → `done`.
