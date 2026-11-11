---
title: 'Editor overlay + waveform canvas + entries (Epic 8, story 8.1)'
type: 'feature'
created: '2026-11-11'
status: 'done'
route: 'dispatch'
review_loop_iteration: 0
baseline_commit: bed0081b342b1b53b15e87c143f637b94f853dec
context: []
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** Epic 8's owner grid/cue editor has no surface to open from and no canvas to draw a track's engine-derived documents on. Story 8.1 delivers the read-only foundation: the Editor Overlay (modal, unfolded views only, both targets), its waveform canvas with the committed layers, the bar·time readout, and the two entries (deck waveform strip + library row).

**Approach:** A track-keyed modal overlay managed at the App composition root (Settings-style root state, in-place Box sheet per the folded-crossfader overlay precedent). Opening takes a one-shot snapshot of `AnalysisRepository.loadAnalysis(trackId)` fetched off the UI thread; the canvas renders layered `drawBehind` content (phrase blocks → waveform → beat ticks → bar lines → ghost lattice → snap highlight → markers → cursor → flag caps); pan/zoom plus tap places an audition cursor — snapped to the nearest grid element right of the anchor, and held raw ("before bar 1") in the pre-anchor intro region (owner amendment 2026-11-11: "I need to be able to select left of the line"). No owner-doc behavior exists yet — story 8.2 adds storage; 8.3–8.5 add primitives/cue/audition inside this scaffold.

## Boundaries & Constraints

**Always:**
- Read-only over committed sidecar docs: the editor never triggers analysis, never writes sidecar/decks/tags, never calls `TrackAnalysisResolver.resolve()` or any repository write.
- Presence-gated rendering — draw only what the decoded docs contain; no placeholders for absent docs.
- Unfolded views only; folded hosts no entries; a view-state change to folded closes the overlay cleanly (unsaved edits cannot exist in 8.1).
- Coordinates are source-file frames at the 48 kHz anchor; reuse the existing fraction/phase helpers rather than re-deriving conversions.
- The 13 color tokens + spacing/shape/type roles by name via `LocalUiColors` (hoisted into vals before any `drawBehind`); flat tonal layering, no drop shadows, never the automation glow; ≥48dp targets; TalkBack labels carry role + state; marker identity never color-only (flag caps with text labels).
- Header badge shows ENGINE in 8.1 (owner docs are impossible before 8.2); the bordered-ring dirty dot is styled per UX-DR34 but can never become visible in 8.1; the ghost toggle renders the dashed committed lattice beneath the Effective Grid (they coincide until 8.2).

**Never:**
- No calibration primitives (SET AS BAR 1, ±bar, rotate, micro-stretch), no Suggest strip, no cue authoring, no audition, no SAVE/REVERT actions — stories 8.2–8.5 own them; do not render the mockup's primitive/cue/Suggest/audition rows.
- No owner-grid/owner-cue storage, no Effective Grid resolution change, no scheduler/picker/no-repeat/commit-gate change, no Analysis Version bump, no MP3 tag reads/writes.
- No changes to `DeckState`/`MixerState` or the lock-free boundary; no new audio-path surface.
- No live-follow of the underlying decks: the overlay is keyed to the track it opened for (snapshot at open); deck transitions neither repaint nor close it.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|----------|--------------|---------------------------|----------------|
| Deck entry, analyzed track loaded | tap ≥48dp edit-grid icon at the waveform strip end | overlay opens with that track's waveform/grid/anchor (+ presence-gated) layers | N/A |
| Deck entry, no track loaded | tap | disabled with microcopy; no overlay | N/A |
| Deck entry, waveform or committed grid missing | analysis incomplete | disabled with microcopy; analysis never triggered | N/A |
| Library row entry | tap trailing edit-grid icon | same overlay for that track; row tap-to-load unchanged | N/A |
| Library rows, presence set | bulk presence query per library view | entries disabled while waveform/grid absent | decode/row failures fail closed (entry disabled) |
| Overlay open | gestures on surface beneath | not gesture-targetable; live set continues unimpeded | N/A |
| Canvas tap, right of the anchor | position in view | audition cursor snaps to nearest grid element (bar line or beat tick), snap target highlighted, readout `BAR n · m:ss.t` in tabular display numerals | tap with no docs → ignored |
| Canvas tap, before the anchor (off-grid intro; owner amendment 2026-11-11) | position in view | cursor holds the exact tapped frame — never snapped (no grid exists there), readout `m:ss.t · before bar 1`, clamped to [0, anchor) | tap with no docs → ignored |
| Pan / zoom | drag / pinch-wheel | viewport pans; zoom clamped to defined px-per-bar bounds | N/A |
| Partial docs | no phrase map / outro / owner docs | layers and markers simply absent (badge stays ENGINE) | N/A |
| Fold or view-state → folded while open | user folds / selects folded | overlay closes cleanly, no prompt (no unsaved edits possible in 8.1) | N/A |

</frozen-after-approval>

## Code Map

- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` — root composition: `AppScreen`/`showSettings` precedent (~485–700), per-deck analysis fetch `LaunchedEffect(nowPlayingTrackId, bpm)` (~154–197: null-first fail-closed, `Dispatchers.Default` + `runCatching`, re-key pattern), view-state resolution (~206–212), `UiTheme` root (~464). Add editor open/close state, snapshot fetch, library presence set here.
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` — `WaveformStrip` (private, ~1562; copy its draw stack + token hoist pattern), internal pure helpers to REUSE: `beatGridTickFractions` (~1270), `mixStartFraction`/`mixEndFraction` (~1326/1337); `ProgressLine` (~1371) hosts the strip. Add the deck entry icon at the strip end + editor-open callback threading.
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/LibraryScreen.kt` — private `LibraryRow` (~168): restructure to add a trailing ≥48dp icon slot; tap-to-load must stay unchanged.
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt` — view-state `when` branches; entries appear only in the UNFOLDED branch (Story 5-11 gating style: boolean/threaded params, `{}`-defaulted for test call sites).
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/ui/UiTokens.kt` — `LocalUiColors`/`UiColors` (`@Composable @ReadOnlyComposable` — hoist before `drawBehind`), `UiSpacing`, `UiShapes`, `UiType`.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/AnalysisRepository.kt` + `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Analysis.sq` — `loadAnalysis(trackId)` single read (256-bin peak-normalized waveform BLOB; committed grid columns; `beat_grid_doc`/`phrase_map_doc`/`outro_anatomy_doc` JSON BLOBs decoding fail-closed). ADD one additive read-only presence query (trackId set with waveform AND committed grid). Never call its write methods.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/` — `AnalysisResult.kt` (`decodedTotalFrames` = canvas extent, verified 48 kHz frames), `BeatGridDoc.kt` (anchor + interval + confidence + source marker), `PhraseMapDoc.kt` (boundaries in 48 kHz frames), `OutroAnatomyDoc.kt` (`mixOutPointFrame`), `BeatGrid.kt`. Presence-gate on decoded types, never raw BLOBs.
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/` — test patterns: pure-JVM helper tests + `createComposeRule()` (`WaveformMixMarkersTest.kt`), fixture support `MixerLayoutTestSupport.kt`.

## Tasks & Acceptance

**Execution:**
- [x] `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/ui/editor/EditorOverlayModel.kt` (new) -- pure viewport model: px-per-bar zoom with clamped bounds, pan clamp, fraction mapping over the frame span, snap-to-nearest-grid-element (bar line or beat tick), `BAR n · m:ss.t` readout formatter -- unit-testable without a Compose harness.
- [x] `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/ui/editor/EditorOverlay.kt` (new) -- modal sheet per the approved mockup: header (track title, ENGINE badge, hidden-by-contract dirty dot, ghost toggle, ≥48dp CLOSE), layered canvas, readout row; a Column layout that leaves room for 8.3–8.5's future rows without rendering them.
- [x] `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` -- deck entry icon at the waveform strip end, disabled + microcopy (no track / waveform-or-grid missing), editor-open callback threaded to App.
- [x] `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/LibraryScreen.kt` -- trailing row entry icon, disabled per presence set; tap-to-load untouched.
- [x] `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/AnalysisRepository.kt` + `Analysis.sq` -- additive read-only presence query.
- [x] `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` -- editor open/close state (trackId-keyed), snapshot fetch effect (off-thread, fail-closed, re-keyed on trackId), bulk presence fetch for the library view, close on folded view-state.
- [x] `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/` (new tests) -- pure model tests (snap/zoom/readout/clamps); overlay composable tests (layers from fixture docs, ENGINE badge, ghost toggle layer, snap+readout, entry disabled states); plus a repository presence test in sharedCore's existing repository test file.

**Acceptance Criteria:**
- Given an unfolded view with an analyzed track loaded, when either entry (deck strip or library row) is activated, then the same overlay opens showing the waveform, committed-grid beat ticks and bar lines, the anchor marker, and each present derived doc's layer (phrase blocks; Mix-Out line), with no placeholders for absent docs.
- Given a folded view, when browsing decks or the library, then no editor entry exists anywhere; activating a view-state change to folded while open closes the overlay.
- Given a deck with no loaded track, or any track whose waveform or committed grid is absent, then the entry is disabled with microcopy and no analysis is triggered by opening or browsing.
- Given the overlay open, when the underlying app is used, then it is not gesture-targetable while a live set continues; pan/zoom and tap-to-snap update the readout to `BAR n · m:ss.t` in tabular numerals; toggling the ghost control renders the dashed committed lattice.
- Given the rendered overlay, then colors/spacing/shape/type come only from tokens by name, no automation glow, ≥48dp targets, TalkBack labels carry role + state, and each marker is identified by a labeled flag cap (never color alone).

## Implementation Notes

## Dev Agent Record

**Scope delivered:** the read-only Editor Overlay foundation — a track-keyed modal sheet rendered at
the App composition root, its layered waveform canvas over the committed sidecar docs, the bar·time
readout, and the two entries (deck waveform strip + library row) on unfolded views of both targets.
No owner-doc behavior, no primitives, no cue/audition/SAVE — 8.2–8.5 own those inside this scaffold.

- **Model** (`EditorOverlayModel.kt`): `EditorGridSpan`/`EditorGridElement`/`EditorPhraseBlock`/
  `EditorSnapshot` + `buildEditorSnapshot()` (presence-gated, fail-closed decode of the committed
  row: requires waveform + committed grid + verified `decodedTotalFrames` extent; phrase map decodes
  against the committed grid so a geometry mismatch renders as absent, never wrong) and
  `EditorViewportMath` (zoom bounds 6..320 px/bar, zoom-about-a-point pan, frame↔px fraction
  mapping in Double for the inverse, snap-to-lattice clamped to [anchor, last audible tick],
  `BAR n · m:ss.t` readout at the 48 kHz anchor). Pure — no Compose imports beyond `@Immutable`.
- **Overlay** (`EditorOverlay.kt`): full-size `EditorInputBlocker` (consumes every pointer event —
  the UX-DR26 "surface beneath is not gesture-targetable" contract) + the sheet (windowed desktop:
  centered, `rounded.lg`, hairline border, capped at the mockup's 1170dp; phone unfolded: full-bleed
  — discriminated by the `MixerViewStateSelectable` platform seam because the desktop window is
  sized to the Fold7 AVD's unfolded proportions, so a width breakpoint cannot separate targets).
  Canvas layers bottom→top per the mockup: phrase blocks (`surface-raised` + hairline left border +
  meta labels) → waveform body (`ink-secondary`) → beat ticks (`control-tick`) → bar lines
  (`ink-disabled`) → ghost dashed lattice (`control-tick`, toggled) → snap highlight → marker lines
  (anchor `accent-brand`; Mix-Out `warning`, two thin strokes — bordered, never filled) → audition
  cursor (`control-cap`) → flag caps with text labels ("BAR 1" / "MIX-OUT" / "AUDITION" — marker
  identity never color-only). Pan (drag) + zoom (pinch / mouse-wheel Scroll) + tap-to-snap all
  route through `EditorViewportMath`; the canvas semantics contentDescription announces phrase
  count, the anchor, the mix-out bar, the cursor readout, and the ghost state.
- **Entries** (`EditorEntryIconButton`, shared): a 48dp grid glyph button with the established
  visible-but-disabled idiom (InkDisabled ink, ControlTrack cap, taps ignored, reason in the
  TalkBack label). Deck entry overlays the waveform strip's trailing end — overlaying (not
  shrinking the strip into a Row) keeps the strip and the progress line in the same fraction space
  so every mix marker stays aligned with the mix-zone band; the strip row now reserves its height
  whenever the entry is shown so the disabled state exists before analysis lands. Library entry is
  a trailing slot; the row's tap-to-load stays a plain `clickable` on the text region (outside the
  icon's tap area and outside any merged-semantics wrapper so the entry keeps its own TalkBack
  stop). MixerScreen threads the deck entries into the UNFOLDED branch only (Story 5-11 gating
  style, `{}`-defaulted).
- **Composition root** (`App.kt`): `EditorTrackRef` open state + one-shot snapshot fetch keyed on
  trackId (null-first fail-closed, `Dispatchers.Default` + runCatching — the per-deck waveform
  pattern); a failed snapshot auto-closes rather than leaving a stuck invisible blocker; bulk
  presence (`trackIdsWithWaveformAndGrid()`) re-fetched per library view, failing closed to an
  empty set; a view-state change to folded closes the overlay cleanly (no prompt — no unsaved
  edits exist in 8.1). The overlay renders above the whole app root (banner/message rows included)
  so the modal ownership has no holes; a transparent blocker holds the fetch-in-flight window.
- **sharedCore**: one additive READ-ONLY presence query (`selectTrackIdsWithWaveformAndGrid`) +
  `AnalysisRepository.trackIdsWithWaveformAndGrid()`. No schema change, no version bump, no write
  path touched; the editor never triggers analysis (AD-8).

**Deliberate decisions the reviewer should eyeball:**
1. Presence gate = waveform AND committed grid AND verified length, aligned with the snapshot
   gate (review patch E-B1): `selectTrackIdsWithWaveformAndGrid` now carries
   `decoded_total_frames IS NOT NULL` (the canvas extent the editor renders against), and
   `buildEditorSnapshot` additionally rejects an EMPTY waveform (the detector's
   degenerate-input marker, not a drawable body) — entry state and open state can no longer
   diverge into an enabled entry whose tap fails closed. Story-local deviation from the Code
   Map's "waveform AND committed grid" wording, recorded here.
2. The ENGINE badge is display-only and keeps the mockup's compact 28px-scale footprint (not a
   48dp touch target — it has no touch action); the dirty dot is drawn only when `dirty = true`,
   which 8.1 never passes.
3. Snap clamps into [anchor, last audible tick] — no fabricated positions before the anchor or
   past the end; the anchor is the nearest element for anything before it.
4. `PhraseMapDoc.decode(bytes, committedGrid)` — a phrase map whose stored grid geometry disagrees
   with the committed grid the engine schedules on renders as an absent layer (fail-closed).

**Matrix-test audit closure (implementer verification stage, 2026-11-11):** the frozen I/O
matrix's audit found two rows without a covering test plus one missing input shape; fixed before
review:
- "Surface beneath not gesture-targetable" — new `the overlay's input blocker keeps the surface
  beneath untappable` Compose test: a tagged beneath-Box click injected in the sheet's side
  margin is consumed by `EditorInputBlocker` (beneath stays at 0 clicks; a CLOSE click proves the
  sheet itself stays interactive).
- "View-state → folded while open closes the overlay" — App.kt has no composable harness, so the
  FOLDED decision was extracted into the pure `editorClosesOn(viewState)` in
  `EditorOverlayModel.kt` (the `windowSizeFor` precedent) and unit-tested; the App-root effect now
  calls it.
- "Waveform OR committed grid missing" — added the explicit waveform-present/grid-missing deck
  shape (`deck editor entry stays disabled when only the committed grid is missing`), tap ignored.
- Re-verified fresh: `:composeApp:desktopTest` BUILD SUCCESSFUL (incl. all new tests),
  `:composeApp:compileDebugKotlinAndroid` green, and the `AnalysisRepositoryTest` class (presence
  query) re-run fresh green with `--rerun-tasks`.

**Review patches (2026-11-11, routes E-A..E-L from the Review Triage Log):**

- **E-A Presence-set refresh (finding 2):** the library presence effect re-keys on
  `(listByFilter, tracksLoaded, screen)` — every library view re-entry refreshes the presence set,
  so a row whose analysis lands in the background picks up its enabled entry without waiting for a
  filter/ingest change (the deck entry already re-keyed on `(trackId, bpm)`). The effect moved
  below `screen`'s declaration so the key compiles.
- **E-D Folded-view entries (finding 17):** `LibraryScreen` gains an additive defaulted
  `editorEntriesVisible: Boolean = true` that removes the row entries entirely when false, and
  App's library `onOpenEditor` is guarded with `!editorClosesOn(viewState)` (one pure rule for
  both the entries and the open) — folding on the library screen leaves no entry anywhere
  (frozen UX-DR19/20 AC) and no open can start from a fold. Covered by a new folded-rows test.
- **E-B1 Gate alignment (finding 3):** `selectTrackIdsWithWaveformAndGrid` gains
  `AND decoded_total_frames IS NOT NULL`; `buildEditorSnapshot` rejects an empty waveform;
  repository presence tests updated (a legacy waveform+grid-but-no-verified-length row is now
  excluded) and the model's fail-closed test covers the empty waveform; deliberate-decision #1
  amended (above).
- **E-B2 Pure presentation decision (finding 22):** `editorPresentation(openTrackId, snapshot)` →
  `Closed` / `Loading` (blocker) / `Open(snapshot)` extracted into `EditorOverlayModel.kt` (the
  `editorClosesOn` precedent); App's render `when` and the fetch effect's fail-closed auto-close
  branch both route through it; unit tests cover all three states including open-with-null-snapshot
  → the blocker/auto-close outcome.
- **E-C Entry occlusion (finding 4):** the enabled entry icon drops its opaque fill (transparent
  background, hairline border + glyph kept) so the waveform and the mix-end marker stay visible
  under the strip's trailing 48dp; disabled keeps the `ControlTrack` cap.
- **E-E Back dismissal (finding 5):** `EditorBackHandler` expect/actual (the
  `MixerViewStateSelectable` seam pattern) — Android dismisses the modal via
  `androidx.activity.compose.BackHandler` while open; desktop is a deliberate no-op (no back
  affordance). CMP 1.11.1 does NOT ship `androidx.compose.ui.backhandler` on either target's
  compile classpath (verified against the resolved `desktopMainCompileClasspath`), so the seam is
  the route per the repo's pattern.
- **E-F Pan/zoom wiring tests (finding 8a):** three new Compose tests — drag-then-tap asserting the
  readout sits on the dragged tick run (a touch-slop window, since the slop detectTransformGestures
  eats is not harness-visible); a symmetric pinch-in test asserting the zoom clamps at exactly
  `MIN_PX_PER_BAR` with pan clamped to 0 (deterministic: the converging zoom-about-point pan goes
  negative → clamps); and a wheel test (via `performMouseInput`, which exists in this source set)
  parking the mouse at x=0 and stepping zoom-in to assert the exact `MAX_PX_PER_BAR` clamp. Pinch
  direction note: spreading = zoom IN (`calculateZoom > 1`), converging = zoom OUT — the first
  pinch attempt was inverted and was corrected against the observed readout.
- **E-G Horizontal scroll (finding 19):** the wheel loop's zoom branch is guarded on
  `scrollDelta.y != 0f` — a horizontal-only scroll no longer steps the zoom and stays unconsumed.
- **E-H Semantics merges (finding 7):** the readout Row and the owner badge apply
  `semantics(mergeDescendants = true)` — one TalkBack utterance each (`BAR n · m:ss.t`; badge).
- **E-I Opening viewport (finding 10):** pure `EditorViewportMath.initialPan(span, pxPerBar,
  viewportWidth)` centers the anchor (clamped; 0 for degenerate inputs); the canvas applies it
  once when the first real viewport size lands, before any user pan — an off-grid-intro track
  opens with bar 1 visible.
- **E-J Mix-out gate (finding 15b):** `buildEditorSnapshot` accepts a Mix-Out only in
  `0 until totalFrames` (was inclusive), so a drawn marker is always one the semantics can name;
  boundary case added to the model test.
- **E-K Comment fix (VG-4):** the fail-closed auto-close comment no longer lists "a corrupt
  derived doc" — corrupt docs decode to absent layers, never a null snapshot.
- **E-L Locale digits (finding 21, new code only):** `formatTime` composes digits manually
  (arithmetic + `toString`/`padStart`) — locale-independent; the pre-existing
  default-locale format at DeckColumn's header timer is deferred to deferred-work.md per the
  triage (not this story's change).

Patch verification: `:composeApp:desktopTest` (EditorOverlayModelTest 29 + EditorOverlayTest 18),
`:sharedCore:jvmTest --tests AnalysisRepositoryTest`, `:composeApp:compileDebugKotlinAndroid` —
all green; nothing wider was run (full verification runs post-return).

## File List

- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/ui/editor/EditorOverlayModel.kt` (new)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/ui/editor/EditorOverlay.kt` (new)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/ui/editor/EditorBackHandler.kt` (new —
  review patch E-E expect declaration)
- `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/ui/editor/EditorBackHandler.android.kt`
  (new — review patch E-E Android actual: activity BackHandler)
- `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/ui/editor/EditorBackHandler.desktop.kt`
  (new — review patch E-E desktop actual: deliberate no-op)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` (modified — editor root state,
  snapshot/presence effects, close-on-folded via `editorClosesOn`, presentation-driven overlay
  render + back dismissal, entry wiring + folded guards)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` (modified — deck entry at
  the waveform strip end + `showEditorEntry`/`onOpenEditor` threading, layout math)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt` (modified — unfolded-only
  `onOpenEditorDeck1/2` params threaded to the deck entries)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/LibraryScreen.kt` (modified — trailing
  row entry slot; tap-to-load unchanged; review patch E-D `editorEntriesVisible`)
- `sharedCore/src/commonMain/sqldelight/com/ocbpautomixer/core/metadata/Analysis.sq` (modified —
  additive read-only presence query; review patch E-B1 verified-length gate)
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/AnalysisRepository.kt`
  (modified — `trackIdsWithWaveformAndGrid()`)
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/EditorOverlayModelTest.kt` (new — 29
  pure model tests)
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/EditorOverlayTest.kt` (new — 18 Compose
  harness tests: overlay header/canvas/readout/ghost/close + the input-blocker contract,
  tap-to-snap + readout, drag-then-tap pan, pinch/wheel zoom clamps, deck entry disabled states +
  callback, unfolded/folded gating, library presence + folded-entries gating + tap-to-load)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/metadata/AnalysisRepositoryTest.kt`
  (modified — 2 presence-query tests)

## Change Log

- 2026-11-11: Story 8.1 implemented (dev). Editor overlay + waveform canvas + entries; additive
  read-only presence query; desktop test suite extended. Status → review. No deviations from the
  frozen spec beyond the four documented deliberate decisions above.
- 2026-11-11: Implementer matrix-test audit closed 3 coverage gaps (input blocker, folded-close
  decision extracted to the pure tested `editorClosesOn`, the waveform-present/grid-missing entry
  shape) — see Dev Agent Record. Suites re-verified fresh. Status stays review.
- 2026-11-11 (post-close owner amendment — frozen-block renegotiated by the project owner during
  the Fold7 manual pass): pre-anchor audition selection. The owner's directive: "I need to be able
  to select left of the line." The cursor's lattice-lock (deliberate decision #3) made the
  pre-anchor intro a silent dead zone on exactly the off-grid tracks the editor exists for. The
  I/O matrix's Canvas-tap row was split (owner amendment recorded in the frozen block) and the
  cursor model gained `EditorCursor.OnGrid/BeforeGrid` + `cursorAtTap` (on-grid snapping
  unchanged; pre-anchor taps hold the exact frame, readout `m:ss.t · before bar 1`). 5 model
  tests + 1 compose test added; suites re-run; release APK rebuilt + reinstalled to the Fold7.
  Known-bad state avoided: a tap silently re-snapping to the anchor with no feedback. Downstream
  note for later stories: a BeforeGrid cursor is a valid AUDITION start (8.3 — the seek path can
  start anywhere), but SET CUE (8.5) must not accept it unguarded — the cue is lattice-locked per
  AD-29/30, so a pre-anchor cursor needs the disabled-with-microcopy treatment there.
- 2026-11-11: Review patches E-A..E-L landed per the Review Triage Log's routes (presence refresh
  key, folded-view entry gating, presence/snapshot gate alignment with an amended deliberate
  decision #1, pure `editorPresentation` + back dismissal via a new `EditorBackHandler`
  expect/actual seam, transparent enabled entry icon, pan/zoom/pinch/wheel wiring tests, wheel
  horizontal-scroll guard, readout/badge semantics merges, anchor-centering `initialPan`, mix-out
  exclusive gate, comment fix, locale-independent `formatTime`). Narrow suites re-run green
  (model 29 / overlay 18 / repository presence); status stays `in-review`.

## Review Triage Log

<!-- Step-04 review (2026-11-11): three layers — Blind Hunter (16), Edge Case Hunter (11),
     Verification Gap (2 pre-verified + 3 other). One row per finding; verdicts rendered after
     verification at the cited locations. -->

| # | Finding (layer) | Verdict | Evidence |
|---|---|---|---|
| 1 | Stale-snapshot race: render never checks snapshot.trackId == open track (BH) | false | LaunchedEffect keys cancel the in-flight fetch on close/reopen; `withContext` throws CancellationException at completion when cancelled, so the post-fetch assignment cannot run after a close; `closeEditor()` nulls the snapshot synchronously; `openEditor` is only reachable from a fully closed state (the blocker makes every entry untappable while open) — the pairing cannot desynchronize. |
| 2 | Presence set never refreshes when analysis lands in the background (BH/ECH/VG) | medium | Verified: the effect keys on `(listByFilter, tracksLoaded)` only; `reloadTick` bumps on grant-sweep/ingest/rename, never on analysis landing — a just-analyzed row shows a disabled library entry until the next library view change, while the deck-side entry (re-keyed on `(trackId, bpm)`) enables promptly. Real, this change, user-visible on the primary ingest journey. |
| 3 | Entry gate vs snapshot gate mismatch (enabled entry tap fails closed) + size-0 waveform accepted (BH/ECH) | low | Real (documented deliberate decision #1): the presence query omits `decoded_total_frames`, so a legacy v3 row shows an enabled entry whose tap auto-closes; `buildEditorSnapshot` accepts an empty waveform list. Rare (the owner's 247 tracks were all re-detected post-verified-length), but the fix is a direct correction. |
| 4 | Deck entry icon occludes strip end (mix-end marker) + steals the seek band (BH/ECH) | medium | Occlusion verified: the 48dp opaque icon covers the strip's trailing 48dp on every deck — the mix-end marker (fraction 1.0) is permanently hidden. Seek part refuted to negligible: DeckColumn:1508–1523's `validRelease = !change.isConsumed` guard means a tap the icon consumes never seeks (no double action) and drags starting in the band scrub normally (detectTapGestures aborts on movement unconsumed); residue is a transient scrub-preview flash. |
| 5 | No system-back dismissal for the modal on Android (BH/ECH) | medium | Verified: no `BackHandler` exists anywhere; back while the overlay is open backgrounds/exits the app (killing the live set) instead of closing the modal — a harsh, reachable Android outcome caused by this change. |
| 6 | Entry button emulates disabled without real disabled semantics (BH) | false | The enabled-gated `detectTapGestures { if (!enabled) … }` idiom is the codebase's established visible-but-disabled pattern (DeckColumn.kt:2042–2045 precedent); the new button matches it exactly. |
| 7 | Readout (and badge) semantics not merged — 4 TalkBack stops (BH) | low | Verified: `EditorReadout` emits four Text nodes; TalkBack reads them as separate stops instead of one `BAR n · m:ss.t` utterance; the badge sets a contentDescription without merging its text. Direct fix: `mergeDescendants`. |
| 8a | Pan/zoom/pinch/wheel gesture wiring has no composable test (BH/VG-2) | medium | Pre-verified (VG): the only canvas gesture test is a single tap at pan 0; a wiring regression (inverted pan delta, deleted wheel branch, broken span keying) ships green — FaderTapToSetTest proves drags are synthesizable in this repo. |
| 8b | Aborted pinch can fire onTap and place the cursor (BH) | low — rejected | Real but edge-y (two-finger tap under the tap timeout); the fix is custom gesture arbitration across separate pointerInput blocks — more than a direct correction, unlikely in everyday use. |
| 9 | Fetch-in-flight window has no loading cue/bound (BH) | low — rejected | The fetch is a bounded local read (1 MiB cap, 256-bin decode); the invisible-blip window is typically imperceptible, and a spinner flash for a 50 ms fetch is worse than nothing. Post gate-alignment (finding 3's fix) the pathological slow path is unreachable via the entries. |
| 10 | Opening viewport doesn't show the anchor on off-grid-intro tracks (BH) | medium | Verified: pan 0 / 24 px-per-bar opens on frame 0; a track whose anchor sits minutes in (the off-grid-intro class this editor exists for) opens on an empty pre-grid head with no grid element visible — contradicting the story's own purpose ("see where the engine believes bar 1 is"). |
| 11 | No scrim behind the windowed desktop sheet (BH) | low — rejected (out of scope) | The approved UX (ux-2026-11-10 DESIGN.md/EXPERIENCE.md) specifies the overlay without a scrim, and the 13-token system defines no scrim color/alpha — adding one contradicts the approved UX intent (flat tonal layering, tokens only). |
| 12 | Run log vs story file test-count drift (BH) | false | The run log is a chronological session record written before the implementer's matrix audit added 3 tests; the story's Change Log documents the delta — the story file is the living record, the log is a point-in-time snapshot. |
| 13 | Story-key naming drift across epics.md / prompt / shipped key (BH) | false | The session prompt (this run's authority) explicitly names `8-1-editor-overlay-canvas` and `8-2-owner-grid-persistence`; epics.md's `8-1-owner-grid-cue-editor` was a "suggested epic slot" superseded by the user's explicit direction. |
| 14 | Status vocabulary drift: frontmatter `in-review` vs sprint-status `review` (BH) | false | Deliberate dual vocabulary: the spec frontmatter uses the bmad-build template's recognized statuses (`in-review` is required for the flow's resumable routing); AGENTS.md tracks story statuses in sprint-status.yaml — which carries the repo's `review`. No bad outcome. |
| 15a | Canvas semantics announce off-screen markers (BH) | false | A canvas contentDescription summarizing the document (anchor, mix-out bar, cursor) legitimately includes off-viewport content — the same pattern as a chart's description; the viewport-panning model makes "on screen now" the wrong frame. |
| 15b | `mixOutPointFrame == totalFrames` drawn but never named by the semantics (BH/ECH) | low | Verified: the `0..totalFrames` gate admits the exact-end degenerate; `barNumberAt` returns null there, so the line draws while the semantics omit its bar. Direct one-operator fix (`0 until`). |
| 16 | Empty `## Implementation Notes` heading (BH) | false | The template mandates the section exists and is never deleted ("Leave empty at planning time; never delete this section"); its content lives in Dev Agent Record by the same template's design. |
| 17 | Fold while on the library screen, then tap a row entry → overlay opens while folded (ECH) | medium | Verified: LibraryScreen renders rows regardless of viewState and App's `onOpenEditor` has no viewState guard; folding on the library screen keeps it open (screen state is viewState-independent), so the frozen AC "folded hosts no editor entry anywhere" is violated through the library path. |
| 18 | Tap-to-load narrowed: trailing-zone taps on disabled rows do nothing (ECH) | low — rejected | Verified real but standard: a disabled control is inert; the row's load area remains everything outside the entry's own 48dp slot; making a disabled entry's zone tap-to-load is a design decision (one spot, two behaviors), not a direct correction. |
| 19 | Horizontal trackpad scroll applies a zoom step (ECH) | low | Verified: the wheel loop keys only on `Scroll` and reads `scrollDelta.y` — a y==0 horizontal scroll takes the zoom-out branch. Direct one-line guard fix. |
| 20 | Keyboard focus traversal beneath the open modal (ECH) | low — rejected | Real on desktop but this app has no keyboard-operability story anywhere (no focus management in any surface); adding focus trapping invents behavior beyond the story — unlikely everyday harm, fix is design work. |
| 21 | Locale-dependent `String.format` localizes readout digits (ECH) | low (new code) / defer (pre-existing) | Verified: `EditorOverlayModel.formatTime` uses default-locale `%d` (breaks the fixed-width contract on non-Latin-digit locales); the identical pre-existing pattern in DeckColumn:1732 is not this story's change. |
| 22 | Untested fail-closed auto-close of a null snapshot (VG, pre-verified) | medium | Pre-verified: the App-root auto-close is the only guard against a permanent invisible input blocker, reachable by the documented gate divergence, and untestable as-is (no App harness); the story's own `editorClosesOn` precedent applies. Supersedes VG-1's presence-row-test ask once finding 3's gate alignment removes that reachable shape. |
| 23 | Android full-bleed branch has no automated coverage (VG) | rejected (out of scope) | The frozen Verification section explicitly scoped Android instrumented tests to "entry points needing device checks", and cross-target acceptance (entries + canvas on the Fold7) is Story 8.7's pre-assigned parity run — expanding coverage now edits the spec's verification scope. |

**Grouped entries → routes (no intent_gap / bad_spec; no loopback):**

| Group | Members | Highest verdict | Route |
|---|---|---|---|
| E-A Presence-set refresh trigger | 2 | medium | patch — add `screen` to the presence effect key (every library view re-entry refreshes); the sit-in-view staleness while a set plays stays inside the frozen row's "per library view" contract + AD-8 lazy analysis (documented, not silently narrowed) |
| E-B1 Gate alignment + empty waveform | 3 | low | patch — `AND decoded_total_frames IS NOT NULL` in the query; `takeIf { isNotEmpty() }` on the waveform; update tests; amend deliberate-decision #1 |
| E-B2 Untested open-state/auto-close decision | 22 | medium | patch — extract the open-state presentation decision pure (the `editorClosesOn` precedent) + unit tests incl. open+null→blocker; VG-1's presence-row test ask superseded by E-B1 |
| E-C Deck entry icon occlusion | 4 | medium | patch — transparent icon background while enabled so the waveform/mix-end remain visible; disabled keeps the ControlTrack cap |
| E-D Folded-view library entries | 17 | medium | patch — gate the library entries on the view state (hide when folded) + an App-root open guard |
| E-E Android back dismissal | 5 | medium | patch — BackHandler closing the editor while open |
| E-F Pan/zoom gesture tests | 8a | medium | patch — compose drag-then-tap + pinch tests in EditorOverlayTest |
| E-G Horizontal scroll zoom | 19 | low | patch — guard the wheel loop on `scrollDelta.y != 0f` |
| E-H Readout/badge semantics merge | 7 | low | patch — mergeDescendants on the readout row and the badge |
| E-I Opening viewport at the anchor | 10 | medium | patch — pure `initialPan` helper centering the anchor + test; canvas uses it on first size |
| E-J Mix-out inclusive gate | 15b | low | patch — `0 until totalFrames` |
| E-K App comment wrong cause | VG-4 | low | patch — correct the fail-closed comment (corrupt docs decode as absent layers, not null snapshots) |
| E-L New readout locale format | 21(new) | low | patch — manual digit composition in `formatTime` |
| E-L-old Pre-existing locale format class | 21(existing) | defer | deferred-work.md — DeckColumn:1732's default-locale time format, pre-existing |

## Design Notes

- Layer order and colors per the approved mockup (bottom→top): phrase blocks (`surface-raised` panels + `border-hairline` left border, labels `ink-secondary` `meta`) → waveform body → beat ticks (`control-tick`) → bar lines (`ink-disabled`) → ghost dashed lattice (`control-tick`) → snap highlight → marker lines (anchor `accent-brand`; Mix-Out `warning`, bordered line never filled) → cursor (`control-cap`) → flag caps (rounded, text label, TalkBack).
- Snapshot-at-open: one `loadAnalysis` call keyed on the opened trackId; mirror App.kt's fail-closed fetch pattern; the overlay does not re-render on deck state changes.

## Verification

**Commands:**
- `.\gradlew.bat :composeApp:desktopTest` -- green including the new editor tests (`JAVA_HOME` = `%USERPROFILE%\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2`).
- `.\gradlew.bat :sharedCore:jvmTest` -- green including the presence-query test.
- `.\gradlew.bat :composeApp:compileDebugKotlinAndroid` -- Android target compiles.

**Manual checks:**
- Desktop client: open the overlay from a deck strip and from a library row; pan/zoom; tap-to-snap updates the readout; ghost toggle; disabled states (no-track deck; unanalyzed row); view-state switch to folded closes it; the mixer keeps playing underneath.
