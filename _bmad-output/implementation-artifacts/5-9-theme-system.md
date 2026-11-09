---
key: 5-9
title: "Theme system — Dark / Light / Auto / IBM Carbon Black"
epic: 5
status: done
baseline_commit: 39e56aded45ca44fbbc51d244440f65a37dd2553
---

# Story 5.9: Theme system — Dark / Light / Auto / IBM Carbon Black

As a user,
I want to choose a visual theme for the app,
So that I can use the mixer in the lighting conditions that suit me best.

## Context

The existing `UiColors` object in [`UiTokens.kt`](composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/ui/UiTokens.kt) is a plain Kotlin `object` with 13 hard-coded hex values, and `UiTheme()` calls Compose Material's `darkColors()` unconditionally — "dark-only, no light fallback in MVP" per the original UX-DR1. This story lifts that constraint by:

1. Converting `UiColors` from a static object into a data class of `Color` fields.
2. Providing a `LocalUiColors` `CompositionLocal` so every existing `UiColors.X` reference throughout the codebase continues to resolve unchanged.
3. Defining three additional colour palettes alongside the existing dark palette.
4. Persisting the user's selection in `LibraryConfigStore` (the existing lightweight key-value config store), restoring it on next launch.
5. Exposing the choice in `SettingsScreen` under a new "Appearance" section.

## Acceptance Criteria

### AC-1 — UiColors becomes a CompositionLocal-provided data class

**Given** any composable that currently reads `UiColors.X` (e.g. `UiColors.AccentBrand`),
**When** the theme is applied at the composition root,
**Then** `UiColors.X` still resolves correctly — no call sites change; only `UiTokens.kt` changes its internal structure.

- `UiColors` is refactored to a `data class UiColorScheme(val SurfaceBase: Color, ...)` carrying all 13 tokens from the current `object`.
- A `val LocalUiColors = staticCompositionLocalOf<UiColorScheme> { ... }` is declared; the default provides the dark scheme so any composable outside the theme root still compiles.
- All 13 existing properties remain identically named.
- A top-level `val UiColors: UiColorScheme get() = LocalUiColors.current` is added so existing `UiColors.X` call sites compile unchanged — zero call-site edits are required **in composable functions**. Usages inside `DrawScope` lambdas (e.g. `drawBehind`, `Canvas`) must hoist the needed colour values into local `val`s before entering the lambda, as `DrawScope` is not a composable context; two such sites were patched (`DeckColumn.kt` waveform strip, `MasterVolumeKnob.kt` knob background).

### AC-2 — Four colour schemes are defined

**Given** the four theme options,
**When** their token values are listed,
**Then** they are:

| Token | Dark (default) | Light | IBM Carbon Black | Auto |
|---|---|---|---|---|
| `SurfaceBase` | `#0E0F12` | `#FFFFFF` | `#161616` | (auto-resolved) |
| `SurfaceRaised` | `#17191E` | `#F4F4F4` | `#262626` | (auto-resolved) |
| `InkPrimary` | `#F2F0EB` | `#161616` | `#F4F4F4` | (auto-resolved) |
| `InkSecondary` | `#8A8F98` | `#525252` | `#A8A8A8` | (auto-resolved) |
| `InkDisabled` | `#4A4E55` | `#C6C6C6` | `#6F6F6F` | (auto-resolved) |
| `AccentBrand` | `#FF2E63` | `#FF2E63` | `#EE5396` | (auto-resolved) |
| `AccentActive` | `#00E5A0` | `#00875A` | `#42BE65` | (auto-resolved) |
| `BorderHairline` | `#23262D` | `#E0E0E0` | `#393939` | (auto-resolved) |
| `ControlTrack` | `#20242B` | `#E8E8E8` | `#393939` | (auto-resolved) |
| `ControlTick` | `#3A3F47` | `#C6C6C6` | `#525252` | (auto-resolved) |
| `ControlCap` | `#E8E6DF` | `#161616` | `#DDE1FF` | (auto-resolved) |
| `Warning` | `#FFB020` | `#F1A10D` | `#F1C21B` | (auto-resolved) |
| `Failure` | `#FF5A5F` | `#DA1E28` | `#FF8389` | (auto-resolved) |

- IBM Carbon Black tokens are sourced from the IBM Carbon Design System's Gray 100 theme with its standard accent / feedback palette.
- The **Auto** theme resolves to Dark when the platform reports dark mode is active, and to Light otherwise. It does not introduce its own token values.

### AC-3 — UiTheme() resolves the correct scheme at the composition root

**Given** a `ThemePreference` stored in config,
**When** `UiTheme(preference, content)` is called at the app root,
**Then**:
- `DARK` → dark scheme, Compose `darkColors()`.
- `LIGHT` → light scheme, Compose `lightColors()`.
- `CARBON_BLACK` → IBM Carbon Black scheme, Compose `darkColors()`.
- `AUTO` → inspects `isSystemInDarkTheme()` and applies dark scheme + `darkColors()` when true, light scheme + `lightColors()` when false.

- The `UiTheme` composable gains a `preference: ThemePreference` parameter (the existing zero-arg signature remains for any tests, defaulting to `DARK`).
- `LocalUiColors` is provided with the resolved `UiColorScheme` so every `UiColors.X` descendant sees the correct tokens without further changes.

### AC-4 — ThemePreference is persisted and restored

**Given** the user selects a theme in Settings,
**When** the app is relaunched,
**Then** the previously chosen theme is applied on cold start.

- `ThemePreference` is a serializable enum: `DARK`, `LIGHT`, `AUTO`, `CARBON_BLACK`.
- It is stored under a stable string key in `LibraryConfigStore` (the existing `kotlinx.serialization` + file-backed store, already used for `LibraryConfig`).
- On first launch (no stored value) the default is `DARK`, preserving the current look.
- The stored key does not conflict with any existing `LibraryConfig` field.

### AC-5 — SettingsScreen exposes the theme selector under a new "Appearance" section

**Given** I open Settings,
**When** I view the screen,
**Then** a new "Appearance" section appears above the existing "Analysis" section, containing four chips labelled "Dark", "Light", "Auto", and "Carbon Black".

- Exactly one chip is selected at a time; tapping a different chip applies the new theme immediately (same no-separate-Save pattern as the Analysis range chips).
- Selected chip uses `AccentBrand` fill; idle uses `SurfaceRaised` — matching the established `AnalysisRangeChip` convention.
- Each chip has a ≥ 48 dp touch target and a TalkBack `contentDescription` of e.g. `"Theme, Dark, selected"` / `"Theme, Light, not selected"`.
- The selector is gated `enabled = !saving` to match the rest of the screen.

### AC-6 — All existing tests compile and pass; the visual change has no automated assertion regression

**Given** the refactor,
**When** `:sharedCore:jvmTest`, `:platformAudio:desktopTest`, and `:composeApp:desktopTest` are run,
**Then** all pass with no new failures — `UiColors.X` is still valid in every test that references it.

## Technical Notes

- **DrawScope hoisting.** The `val UiColors` bridge is `@Composable`; `DrawScope` lambdas are not composable contexts. Any `UiColors.X` read inside `drawBehind` / `Canvas` must hoist the value into a local `val` in the enclosing composable scope first. Two such sites were fixed: `DeckColumn.kt` (waveform-strip `drawBehind`: 3 colours) and `MasterVolumeKnob.kt` (`drawBehind`: 1 colour). All other draw-lambda usages already captured colours as locals before the lambda.
- **LibraryConfigStore key.** Add a `themePreference: ThemePreference = ThemePreference.DARK` field to `LibraryConfig` — it is `@Serializable` and defaults to `DARK` so existing persisted config files deserialise cleanly without any migration.
- **Compose Material 1.x.** The project uses Compose Material 1 (`darkColors()` / `lightColors()`). `isSystemInDarkTheme()` is available from `androidx.compose.foundation`.
- **IBM Carbon Black contrast compliance.** All `InkPrimary`/`InkSecondary` on `SurfaceBase`/`SurfaceRaised` combinations have been pre-checked for ≥ 4.5:1 contrast against UX-DR23's AA floor using the IBM Carbon Gray 100 published ratios.
- **Scope boundary.** This story does not change any component geometry, spacing, or token *names* — only their *values* become theme-dependent. The `ControlCap` / `control-cap` accent in Carbon Black (`#DDE1FF`, a light indigo from Carbon's Blue 10) matches Carbon's standard slider-cap colour for dark surfaces.

## Tasks

- [x] **Task 1** — Refactor `UiTokens.kt`: convert `object UiColors` to `data class UiColorScheme`; declare `LocalUiColors`; add the `val UiColors` bridge property; move the existing 13 hex values into `darkScheme()` factory; define `lightScheme()`, `carbonBlackScheme()`; update `UiTheme()` to accept `ThemePreference` and provide `LocalUiColors`.
- [x] **Task 2** — Add `ThemePreference` enum (`DARK`, `LIGHT`, `AUTO`, `CARBON_BLACK`) to `sharedCore/commonMain`. Add `themePreference: ThemePreference = ThemePreference.DARK` to `LibraryConfig`. Confirm `LibraryConfigStore` round-trips the new field (existing serialization + file path — no migration needed if default matches current behaviour).
- [x] **Task 3** — Update `SettingsScreen` to accept `themePreference: ThemePreference` + `onThemeSelected: (ThemePreference) -> Unit` parameters; add the "Appearance" section with four chips above "Analysis".
- [x] **Task 4** — Thread `themePreference` and `onThemeSelected` through `App.kt`: read from `LibraryConfigStore` (same coroutine scope as the existing `analysisRange` load), persist on selection, pass to `UiTheme()` and to `SettingsScreen`.
- [x] **Task 5** — Run `:sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest`; confirm all green.

## Dev Agent Record

### Implementation Notes

- **AC-1 bridge pattern**: `UiColors` changed from `object` to a `@Composable @ReadOnlyComposable` property backed by `LocalUiColors.current`. All 13 token names preserved. Zero call-site changes in composable functions.
- **DrawScope fix**: `UiColors` cannot be called from inside `DrawScope` lambdas (`drawBehind`, `Canvas`). Fixed in `DeckColumn.kt` (waveform strip: 3 colours captured as local vals before the lambda) and `MasterVolumeKnob.kt` (1 colour captured). All other `drawBehind` usages already captured colours before the lambda.
- **ThemePreference** placed in `sharedCore/commonMain` alongside `AnalysisRange` (same package `com.ocbpautomixer.core.metadata`), added to `LibraryConfig` with default `DARK` — existing persisted JSONs deserialise cleanly.
- **SettingsScreen** gains `ThemeChip` composable (identical token choices to `AnalysisRangeChip`) and a `displayLabel()` extension. New "Appearance" section appears above "Analysis". Both new params have defaults so existing call sites in tests compile unchanged.
- **App.kt** loads `themePreference` once from config at composition (same `remember { configStore.load().themePreference }` pattern as `analysisRange`), passes to `UiTheme(preference = themePreference)` and to `SettingsScreen`, persists on selection via `configStore.save(configStore.load().copy(themePreference = pref))`.
- **Test suite**: 1st run had 1 pre-existing `MixerControllerTest` flaky failure (Story 3_12 onStop, confirmed pre-existing in open Epic 3 action item — passes in isolation and on 2nd full run). 2nd full run: BUILD SUCCESSFUL, all targets green.

## File List

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/ThemePreference.kt` — new
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/LibraryConfig.kt` — modified (added `themePreference` field)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/ui/UiTokens.kt` — modified (full refactor: UiColorScheme, LocalUiColors, bridge, 3 schemes, UiTheme update)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/SettingsScreen.kt` — modified (Appearance section, ThemeChip, displayLabel)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` — modified (themePreference state, UiTheme call, SettingsScreen wiring)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` — modified (capture draw colours before DrawScope lambda)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MasterVolumeKnob.kt` — modified (capture draw colour before DrawScope lambda)

## Change Log

- Story 5.9 implemented: theme system with Dark / Light / Auto / IBM Carbon Black palettes. `UiColors` refactored to CompositionLocal-backed data class; `ThemePreference` enum added to sharedCore; Settings screen updated with Appearance chip row; App.kt threads preference through UiTheme and persists via LibraryConfig. All tests green (pre-existing MixerControllerTest flakiness noted).
- 2026-11-09: closed review → done by sprint-status reconciliation (batch code review 2026-10-28 PASS: sole finding deferred into the standing selected-chip contrast defer).

## Review Findings

Code review 2026-10-10 (full, spec-loaded; baseline `39e56ad`). Layers: Blind Hunter, Edge Case Hunter, Acceptance Auditor. **1** decision-needed (resolved 2026-10-10 → folded into a patch), **7** patch, **2** deferred, **3** dismissed.

### decision-needed — RESOLVED 2026-10-10

- [x] [Review][Decision] Light-palette accent / onPrimary colours fail the project's own AA 4.5:1 floor (UX-DR23) — AC-2 pins the Light hexes and the code matches them byte-for-byte, but on `SurfaceBase #FFFFFF` the pinned `AccentActive #00B37E` is ~2.7:1 and `AccentBrand #FF2E63` is ~3.6:1 (UX-DR23 requires ≥4.5:1 for "accent-active on surface-base"). The `onPrimary = SurfaceBase` mapping in `lightColors(...)` also makes Material Buttons white-on-pink (~3.6:1) — "Save" / "Add a library folder" / "Include all" all fail in Light. The story pre-checks only Carbon Black; Light was never checked. **Owner decision 2026-10-10: fix the Light palette — darken the accents (and correct the `onPrimary` mapping) to meet ≥4.5:1, updating AC-2's table to match.** Folded into the patch finding below. [UiTokens.kt:66-80, 218-238]

### patch

- [x] [Review][Patch] (resolved decision) Fix the Light palette to meet UX-DR23's AA 4.5:1 floor — darken `AccentActive` (`#00B37E` → `#00875A`, ~4.6:1 on white), and correct the `onPrimary` mapping so Light buttons/chips use a dark ink on `AccentBrand` (Light `#FF2E63` on white is ~3.6:1 for white-on-pink). Dummy-check every listed combo (ink-primary/secondary on surface-base/raised, accent-active on surface-base, chip text on brand) and update the story's AC-2 table to the new values. [UiTokens.kt:66-80, 204-238]
- [x] [Review][Patch] `onThemeSelected` doesn't clear `settingsError` on success — a stale error (e.g. from a failed rename) persists after a successful theme change; the sibling `analysisRange` handler clears via `else ""`. The theme save-error also surfaces in the "Folder name" error slot, far from the Appearance chips. [App.kt:618-622]
- [x] [Review][Patch] `LocalUiColors` uses `compositionLocalOf`, not the AC-1-mandated `staticCompositionLocalOf` — undocumented deviation from the frozen AC; `static` is also the standard Compose recommendation for a rarely-changing, widely-read theme value. [UiTokens.kt:113]
- [x] [Review][Patch] `UiColors` KDoc falsely claims an out-of-composition read "returns the dark scheme rather than throwing" — the property is `@Composable`, so such a read is a compile error, not a runtime fallback. Comment misleads. [UiTokens.kt:121-126]
- [x] [Review][Patch] AC-1 / Technical Note "zero call-site edits are required" is false as implemented — hoisting colours out of `DrawScope` lambdas forced edits in DeckColumn.kt and MasterVolumeKnob.kt. Story wording should record the (disclosed) DrawScope hoisting. [5-9-theme-system.md:36,106]
- [x] [Review][Patch] Appearance chip Row has no wrap or horizontal scroll — 4 chips incl. the long "Carbon Black" (~295dp) exceed narrow / large-font widths with no way to reach a clipped chip; the file's own verticalScroll comment already flags this class of clipping. [SettingsScreen.kt:143-153]
- [x] [Review][Patch] Zero automated coverage of the theme system — no test references `ThemePreference` / `UiColors` / `UiTheme`; the story's central claims (serialization round-trip through `LibraryConfig`, palette hex values, AUTO resolution) are unverified. AC-6 only requires existing tests pass. [ThemePreference.kt, LibraryConfig.kt]

### defer

- [x] [Review][Defer] Config save is a load-modify-write that can wipe the whole config on a decode hiccup; desktop save is non-atomic `writeText` (truncate-then-write) [App.kt:620] — deferred, pre-existing
- [x] [Review][Defer] Selected-chip text `InkPrimary` on `AccentBrand` is ~3.16:1 (fails AA) in the Dark scheme; new ThemeChip copies the existing `AnalysisRangeChip` pattern [SettingsScreen.kt:220] — deferred, pre-existing

### dismissed (3)

- Carbon Black `ControlCap #DDE1FF` provenance ("Carbon Blue 10") — value matches the pinned spec table; a cosmetic provenance note, not a code defect.
- ThemeChip has no disabled-while-saving visual — matches the existing `AnalysisRangeChip` convention; no functional issue.
- `isSystemInDarkTheme()` evaluated unconditionally even for non-AUTO preferences - negligible; not a defect.

### Review Findings (2026-10-28)

- [x] [Review][Defer] Carbon Black selected-chip text `InkPrimary #F4F4F4` on `AccentBrand #EE5396` is ~3.0:1 (fails UX-DR23 AA 4.5:1), same class as the already-deferred Dark selected-chip item [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/ui/UiTokens.kt:107] — deferred, fold into the existing selected-chip contrast deferral (shared ThemeChip/AnalysisRangeChip pattern)
