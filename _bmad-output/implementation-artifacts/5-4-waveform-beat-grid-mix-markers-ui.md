---
key: 5-4
title: "Waveform + beat grid + mix start/end markers"
epic: 5
status: done
baseline_commit: NO_VCS
---

# Story 5.4: Waveform + beat grid + mix start/end markers

As a user,
I want to see the loaded track's waveform and beat grid, with vertical lines showing where the auto-mix starts and where it ends on that track,
So that I can see how the engine picks the mix location (FR-3.4 observability; filed via `sprint-change-proposal-2026-09-18.md`, approved).

## Acceptance Criteria

**Given** a deck with a track loaded and a waveform overview persisted (Story 5-3),
**When** either view state renders,
**Then** the track's waveform renders as a vertical strip above/behind the existing `ProgressLine`, filled left→right to the track end (FR-2.2 semantics preserved) — on the unfolded deck column AND the folded single deck (UX-DR6/UX-DR20; folded stays glanceable, no extra interaction) (AC: waveform strip).

**Given** the strip is rendering,
**When** `state.beatGrid` is non-null,
**Then** vertical tick lines render at every beat position derived from `state.beatGrid.startFrame` + `intervalFrames`, mapped to fractions of `totalFrames`, across the waveform strip; when `state.beatGrid == null` (analysis pending/failed) NO ticks render — never a wrong grid or a guess (AC: beat-grid ticks).

**Given** a track whose beat grid has resolved and a live mix-window selection (16/32/64 bars),
**When** the strip renders,
**Then** a vertical mix-start line renders at the engine's predicted transition start, computed by the existing pure `TransitionPlanner.previewMixStartFrame(grid, tempo, totalFrames, mixWindowBars)` — the IDENTICAL deterministic search `MixerController.armCommittedTransition` performs — and a vertical mix-end line renders at the track end (`totalFrames`, where the outgoing envelope completes); the existing green mix-zone band additionally gains these boundary lines so the zone is explicitly delimited (AC: mix start + mix end lines).

**Given** analysis has not landed yet for the loaded track,
**When** the deck renders,
**Then** no waveform/markers render — the AD-8 loading state (Story 2.4) is unchanged and shared; the strip is never a zero-guess (AC: fail-closed).

**Given** the waveform strip is in the composition,
**When** TalkBack reads it,
**Then** the content description includes beat-grid presence and mix-marker state, consistent with the existing progress-line contentDescription pattern (UX-DR23); no new hardcoded strings in the car projection path (AC: semantics/accessibility).

**Given** the session save/restore contract (Story 3.7 / AD-5),
**When** the app is killed and reopened,
**Then** waveform pixels are fetched per `nowPlayingTrackId` from the sidecar and memoized at the composition boundary — MixerState, the persisted session schema, and AD-5 are untouched (AC: session-safe).

## Tasks

- [x] Pure fraction-map helpers (no Compose harness): grid-tick positions (`startFrame`/`intervalFrames` → fractions of `totalFrames`) and mix start/end fractions; degenerate cases (null grid, unknown duration, non-identity tempo) → empty/`null`, never a guess (AC: beat-grid ticks; mix lines; fail-closed)
- [x] `ProgressLine`/waveform strip rendering in `DeckColumn.kt`: waveform bins drawn as vertical bars on a `control-track` scrim with `accent-brand` fill; tick lines in `ink-secondary`/`ink-disabled`; mix-start + mix-end vertical lines delimiting the existing `accent-active` green mix-zone band (AC: waveform strip; beat-grid ticks; mix lines)
  - [x] Mix-start computed `remember`-keyed on `(grid, tempo, totalFrames, mixWindowBars, seekable)` — explicitly NOT on `state.positionFrames` (Story 5-1's established key set; the search starts from "now = 0")
  - [x] Reuse the existing `TransitionPlanner.previewMixStartFrame` as-is — do NOT reimplement the boundary search (AC: mix start line; DRY)
- [x] Thread waveform data + `mixWindowBars` to all `DeckColumn` call sites (both fold states) in `MixerScreen.kt` / `App.kt` (AC: waveform strip on both states)
  - [x] `DeckColumn` gains a waveform-overview parameter with a default (null) so pre-existing test call sites (e.g. `FaderTapToSetTest`) compile unchanged — Story 5-1's parameter-threading precedent
- [x] Fetch waveform per `nowPlayingTrackId` from the sidecar (`AnalysisRepository.loadAnalysis`), memoized at composition boundary; keep out of `MixerState` (AC: session-safe; AD-5)
- [x] Semantics: content description on the strip includes beat-grid presence + mix-marker state (AC: semantics/accessibility)
- [x] Tests:
  - [x] Fraction-map helper tests (degenerate cases above) — `composeApp/src/desktopTest`
  - [x] `DeckColumn`/`ProgressLine` call-site parity on both fold states; update `FaderTapToSetTest` call sites for any new required parameter (Story 5-1 precedent)
  - [x] Full `:composeApp:desktopTest` + `:sharedCore:jvmTest` green; Android compile-verified

## Dev Notes

- **Purpose / context:** filed via `sprint-change-proposal-2026-09-18.md` (status approved) §4.2. The whole point is to make the engine's actual mix-point selection VISIBLE before any behavior change is decided — this story is read-side only and does NOT modify mix-point selection (that decision is explicitly deferred, see proposal §3/Appendix).
- **No new data in `MixerState`:** waveform pixels come from the sidecar per `nowPlayingTrackId`, memoized at the composition boundary. MixerState and the frozen session schema (Story 3.7) stay untouched (AD-5). This is a deliberate contract boundary — the AD-2/AD-3 matter story: the UI is a projection of MixerState; waveform is sidecar display data, not mixer state.
- **Mix markers agree with the engine by construction:** reuse the existing pure `TransitionPlanner.previewMixStartFrame` — the same function `MixerController.armCommittedTransition` uses. Never reimplement the bar-boundary search in the UI (drifting render side is exactly the bug class this avoids).
- **NOTE on mix-end semantics:** the current mix zone is mix-start → track end (the outgoing envelope completes at the track's end — the window spans mix-start through end). The mix-end line is therefore the track-end fraction (`totalFrames`). If sentence-level behavior later becomes phrase-aware, the marker follows the same function the engine uses then.
- **Rendering reference:** the existing green mix-zone band in `ProgressLine` (Story 5-1 feature addition) already draws mix-start→end in `UiColors.AccentActive` using `previewMixStartFrame`; this story adds the waveform under/above it and explicit boundary lines. Token-only palette (UX-DR1/UX-DR5): `control-track` scrim, `accent-brand` fill, `ink-secondary`/`ink-disabled` ticks, `accent-active` markers; no shadows.
- **Tempo handling:** fractions are computed from `DeckState.beatGrid`/`totalFrames`/`tempo` exactly as `ProgressLine`'s mix-zone computation already does (Story 5-1's `previewMixStartFrame` owns the SOURCE↔AUDIBLE conversion for the inline preview; the grid ticks map `startFrame`/`intervalFrames` scaled by the same tempo-scaling the grid itself already carries — see `BeatGridTest` fixtures for the scaling behavior).
- **Session-safety test:** a Compose-side unit test proving no waveform flows through a serialized/restored session path is NOT required (nothing is added to the schema) — but keep the data fetch out of any `rememberSaveable`-hosted state that would touch `MixerState`.

### References

- Filed under: `_bmad-output/planning-artifacts/sprint-change-proposal-2026-09-18.md` (approved) §4.2 — complete ACs, files, test strategy.
- Existing mix-zone rendering: `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` — `ProgressLine` (mix-zone band, `previewMixStartFrame`-derived), `DeckColumn` signature (fun at line ~152), call sites in `MixerScreen.kt` (lines ~190, ~208, ~318 — both fold states) and wiring in `App.kt`.
- Pure schedule function (reuse as-is): `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/TransitionPlanner.kt` — `previewMixStartFrame`.
- Sidecar read: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/AnalysisRepository.kt` (`loadAnalysis`).
- Beat grid data: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/BeatGrid.kt` — `startFrame`, `intervalFrames`; `BeatGridTest` for non-identity-tempo fixture conventions.
- Precedent for new parameter on `DeckColumn`/Threading: Story 5-1 (`mixWindowBars` param), `_bmad-output/implementation-artifacts/5-1-progress-bar-seek.md` Feature-Addition section; `FaderTapToSetTest.kt` call-site update pattern.

## Dev Agent Record

### Agent Model Used

opencode (big-pickle), opencode/big-pickle

### Debug Log References

- Session run log (primary): `_bmad-output/routines/logs/<session-run-log>.md` (written at session end via `write-run-logs`).
- Intermediate build logs from this implementation (deleted after verification): root `build-5-4.log` / `build-5-4-android.log` (captured EXIT codes: `0`/`0`).

### Completion Notes List

- **All ACs + tasks implemented and green** on the primary test surface: `:composeApp:desktopTest` + `:sharedCore:jvmTest` BUILD SUCCESSFUL, and `:composeApp:compileDebugKotlinAndroid` passes (EXIT=0) — no test required new mandatory parameters on `DeckColumn`/`MixerScreen`/`App`; `FaderTapToSetTest`'s 9 call sites compile unchanged via the defaulted `waveform` parameter (Task 3.1's Story 5-1 precedent held).
- **New test class:** `WaveformMixMarkersTest.kt` — 18 tests, 0 failures (pure fraction-map helpers + Compose harness through `DeckColumn` + `MixerScreen` UNFOLDED/FOLDED subset-call-site parity, 2 strips / 1 strip).
- **Pure helpers** (`internal`, `DeckColumn.kt`, unit-tested from `composeApp`'s desktop test source set): `beatGridTickFractions`, `mixStartFraction`, `mixEndFraction`.
- **Key decision — single-lane tempo discipline (Dev Notes' "tempo handling"):** grid ticks flow through the engine's ONE audible lane — `BarPhaseMath.effectiveBeatIntervalFrames` + `BarPhaseMath.audibleAnchorFrames`, then the identical SOURCE↔AUDIBLE round-trip `round(audible * tempo)` that `TransitionPlanner.previewMixStartFrame` performs. At identity tempo the raw grid (`startFrame`/`intervalFrames`, `BeatGridTest` fixtures) is recovered literally; non-identity temps land exactly where the engine's musical positions fall at live tempo. Degenerate tempo/anchor/duration/grid → `emptyList()`/`null`, never a guess (AC: fail-closed). `MAX_GRID_TICKS = 4096` caps pathological grids defensively.
- **Mix markers DRY with the engine:** `mixStartFraction` delegates to `TransitionPlanner.previewMixStartFrame` (the identical search `MixerController.armCommittedTransition` runs); `mixEndFraction` is the track-end fraction per the Dev Notes' mix-end semantics (outgoing envelope completes at track end).
- **`WaveformStrip` composable** hosted in `DeckColumn.kt` directly above the real `ProgressLine` (same fraction space: markers delimit the existing green mix-zone band): `control-track` scrim, peak-centered `accent-brand` bins (skip `!isFinite() || <= 0f`), 1px `ink-secondary` ticks, 2dp `accent-active` boundary lines in `WAVEFORM_STRIP_HEIGHT` (24dp). One unmerged semantics node; description carries beat-grid presence + mix-marker state (task string: "Waveform, beat grid visible/no beat grid, mix markers shown/no mix markers"). Renders nothing while waveform is null (AD-8 loading state unchanged).
- **One compile fix during the run:** the strip's local `val contentDescription` shadowed the semantics receiver's settable property (``'val' cannot be reassigned``) — renamed the local to `waveformDescription`.
- **Session-safety (AC):** fetch is `LaunchedEffect(deckState.nowPlayingTrackId)` → `withContext(Dispatchers.Default) { runCatching { analysisRepository.loadAnalysis(trackId) }.getOrNull()?.waveformOverview }` into `remember`-hosted `var deck1Waveform/deck2Waveform` at `App`'s composition boundary; `MixerState`/Story 3.7 schema/AD-5 untouched; dead row / corrupt blob degrades to null (no strip).
- **Composition roots:** `main.kt` (desktop) and `MainActivity.kt` (Android) now pass the already-constructed `analysisRepository` into `App`.

### File List

**Production:**
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` — `beatGridTickFractions`, `mixStartFraction`, `mixEndFraction` helpers; `WaveformStrip` (waveform bins + ticks + mix-start/end lines, semantics); `ProgressLine` gains `waveform` param + hosts the strip; `DeckColumn` gains `waveform: List<Float>? = null` param threaded to `ProgressLine`; constants `WAVEFORM_STRIP_HEIGHT`, `WAVEFORM_STRIP_MARKER_WIDTH`, `MAX_GRID_TICKS`
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt` — `deck1Waveform`/`deck2Waveform` params (defaulted null) threaded to all 3 `DeckColumn` call sites (unfolded deck 1 + 2, folded deck 1)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` — `analysisRepository` param; per-deck `LaunchedEffect` waveform fetch (per `nowPlayingTrackId`, `Dispatchers.Default`), memoized `deck1Waveform`/`deck2Waveform`, threaded into `MixerScreen`
- `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/main.kt` — passes `analysisRepository` into `App`
- `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/MainActivity.kt` — passes `analysisRepository` into `App`

**Reused unchanged:** `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/TransitionPlanner.kt` (`previewMixStartFrame`), `sharedCore/.../schedule/BarPhaseMath.kt` (`effectiveBeatIntervalFrames`, `audibleAnchorFrames`), `sharedCore/.../metadata/AnalysisRepository.kt` (`loadAnalysis`), `sharedCore/.../analysis/AnalysisResult.kt` (`waveformOverview`)

**Tests:**
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/WaveformMixMarkersTest.kt` — 18 tests: pure helper assertions (identity + non-identity tempo, anchored + sample-head grids, degenerate fail-closed) and Compose harness (`DeckColumn` renders/omits the strip; `MixerScreen` UNFOLDED 2 strips / FOLDED 1 strip). `FaderTapToSetTest.kt` required NO changes (defaulted param).

## Review Findings

- [x] [Review][Patch] Stale-waveform ghosting across deck track swaps [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt:145-164] — both `LaunchedEffect(nowPlayingTrackId)` blocks assign `deckXWaveform` only AFTER the async `withContext(Dispatchers.Default) { loadAnalysis(...) }` returns. Between `nowPlayingTrackId` changing A→B and the fresh DB read landing, the deck renders track A's bins under track B's progress line — a wrong-track guess, routine on every auto-mix transition (the incoming deck loads a new track mid-crossfade) and any manual load. The null-branch (stop/reset) assigns synchronously, so only non-null→non-null transitions ghost. Unambiguous fix: assign `deck1Waveform = null` / `deck2Waveform = null` as the FIRST statement of each effect body (the trackId capture stays before it), so the strip fails closed the instant the track id changes instead of showing stale pixels until the fetch lands. **APPLIED 2026-09-19** alongside the session-2 re-key (the effects now track `(nowPlayingTrackId, bpm)`); forced-recompile `:composeApp:desktopTest` green (19/19 tasks executed).
- [x] [Review][Defer] Folded-deck vertical budget with the new 24dp strip is unverified on device [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt:325-341] — the strip + 8dp spacing (~32dp) were added inside the folded column (`DeckColumn` `weight(1f)` within the 443dp-tall folded landscape). The Compose harness (`WaveformMixMarkersTest`) renders `DeckColumn` at 720dp height, so clipping/overflow/compression under the real folded constraint is not proven; if the fixed-height stack (tempo, speed-bump, EQ, jog, strip, progress) totals more than the weight'd box, content overdraws the transport row below. Needs an on-device folded-landscape visual check (can be folded into the standing batch parity spot-check). — deferred, needs on-device verification (physical Fold7 folded landscape; Compose harness cannot assert real constraint fit)

## Change Log

| Date | Change |
|------|--------|
| 2026-09-18 | Story created from approved `sprint-change-proposal-2026-09-18.md` §4.2 |
| 2026-09-18 | Implemented per `bmad-dev-story`: `WaveformStrip` + pure fraction helpers + composition-boundary fetch threaded through `DeckColumn`/`MixerScreen`/`App` + both composition roots; `WaveformMixMarkersTest` (18 tests, all green); `:composeApp:desktopTest` + `:sharedCore:jvmTest` BUILD SUCCESSFUL and `:composeApp:compileDebugKotlinAndroid` EXIT=0. All Tasks checked. Status moved to `in-progress` (review pending). |
| 2026-09-18 | Code review (single-pass, Steve): 1 patch + 1 defer + 4 dismissed. All 6 ACs verified against the working tree — helpers confirmed to reuse the engine's own `previewMixStartFrame`/`BarPhaseMath` single-lane math; `sharedCore` "reused unchanged" files confirmed clean (`BeatGrid.kt`/`TransitionPlanner.kt`/`BarPhaseMath.kt` zero diff; `AnalysisResult.kt`/`AnalysisRepository.kt` hunks are Story 5-3's carry-over, not this story's delta); `FaderTapToSetTest` unchanged via the defaulted `waveform` param; imports verified in both roots. Story stays `in-progress` (patch pending). |
| 2026-09-19 | Patch applied (stale-waveform ghosting): each waveform fetch effect now nulls its `deckXWaveform` as its first statement — the strip fails closed the instant the key changes, so a non-null→non-null track swap (every auto-mix transition / any manual load) can never render the previous track's bins under the new track's progress line while the per-track sidecar read is in flight. Applied on top of the session-2 re-key that already re-fetches when analysis lands mid-session (`(nowPlayingTrackId, bpm)`). Verify: `:composeApp:desktopTest --rerun-tasks` BUILD SUCCESSFUL (fresh compile of the patch + full desktop suite green). One defer remains open (folded-deck on-device vertical-budget check — folds into the standing batch parity spot-check). Status: `in-progress` → `done`. |