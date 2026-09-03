---
title: "Sprint Change Proposal — Mockup-fidelity UI pass, SYNC BPM, unified transport, tap-to-move, mix-window range, window sizing, BPM analysis range"
date: 2026-09-01
status: approved
trigger: "Project owner review of the shipped UI against the originally agreed mockups (mockups/mixer-unfolded.html, mixer-folded.html) found six distinct gaps: layout/control drift from the mockups, a missing SYNC (tempo-adjusted) BPM readout, duplicated per-deck transport instead of one shared control, a too-narrow mix-window bar range, an unnecessary Load button, a desktop/Android window-size mismatch, and a known half-tempo BPM detection bug with no user-facing correction."
---

# Sprint Change Proposal — 2026-09-01

## 1. Issue Summary

A post-completion review (all of Epics 1–4 show `done` at the story level in `sprint-status.yaml`) of the running app against `_bmad-output/planning-artifacts/ux-designs/ux-OCBP Auto Mixer-2026-08-13/mockups/mixer-unfolded.html` and `mixer-folded.html` — the UX spine's own stated "originally agreed UI/UX plan" — found the following, each verified against the actual current source (not assumed):

1. **Layout drift from the mockup.** The mockup has no per-deck transport at all — Play/Pause/Skip/Stop live once, in the shared bottom bar. The shipped `DeckColumn.kt` instead renders a full independent transport row *inside each deck* (two duplicated sets). The mockup also has a dedicated "now playing" block (title + artist + raw BPM) between the deck header and the EQ; the shipped code has no such block — the title is only folded into the transport row's status text.
2. **No SYNC BPM.** The mockup's deck header shows `SYNC 174` (the tempo-adjusted, effective BPM). The shipped `SyncIndicator` shows only the raw, un-adjusted `DeckState.bpm`.
3. **Duplicated transport instead of one shared control.** Same root cause as #1 — confirmed as one fix, not two.
4. **Mix-window bar range too narrow.** Current options are `4, 8, 16` (`Command.ALLOWED_MIX_WINDOW_BARS`) — not `4, 16, 32` as initially reported, but narrow either way for the desired mix style.
5. **Unnecessary "Load" affordance.** A rectangular `TextButton` labeled "Load" sits below the jog in each deck and only *navigates* to the Library screen — it does not itself load anything. Clarified during this session: the mockup already shows a concentric dashed-outer/solid-inner circle in exactly this position that does not exist in the shipped UI at all (only a single non-concentric jog circle is rendered today) — the real fix is building the mockup's actual circle structure, not just deleting a text label.
6. **Windows/Android window-size mismatch.** The desktop `Window` is a single hardcoded `900.dp × 600.dp` for both folded and unfolded states — there is no fold-aware resizing at all. Found via the actual `ocbp_fold` AVD hardware profile (`~/.android/avd/ocbp_fold.avd/config.ini`): unfolded inner screen 2076×2152px @390dpi (≈852×883dp), folded cover screen 1080×2364px (≈443×970dp, ≈970×443dp landscape-rotated).
7. **Half-tempo BPM detection with no correction.** Confirmed twice-logged as deferred (`deferred-work.md:67`, `2-2-analysis-build-spike-analyzer-interface.md:66`): "No octave/tempo-doubling (half/double BPM) safeguard... a fuller fix needs harmonic-aware BPM tracking." No user-facing analysis-range control exists anywhere in the app today.
8. **Requested: tap-to-move on Master Volume, EQ, progress bar, and the crossfader.** Confirmed this reverses a deliberate, tested, documented bug fix: Story 2.7's code review found and fixed exactly this ("tap-to-jump") on the EQ/Master Volume faders, and the same corrected pattern was subsequently copied verbatim into `TempoSlider` and `Crossfader`. Reversing it for 3 of the 4 requested controls is a conscious product-direction change (tempo is correctly excluded from the request, matching `UX-DR22`'s explicit, narrower "no drag-to-jump **tempo**" ban). The 4th (progress bar) was found during investigation to require genuine seek infrastructure that does not exist in either audio engine today (`MixerController.kt:412`: *"decode-seek infrastructure does not exist"*) — explicitly descoped to a later story by the project owner this session.

None of these are PRD-goal conflicts or architecture violations — all are either (a) the shipped code drifting from an already-agreed spec, or (b) net-new refinements layered onto already-working functionality. Full file:line evidence for every claim above was gathered via direct source inspection before any proposal was drafted, and all decision points with genuine ambiguity (Jog/circle redesign, active-deck resolution for the shared transport, BPM correction mechanism, mix-window numbers, nudge-button hold behavior) were walked through interactively and confirmed with the project owner before this document was finalized.

## 2. Impact Analysis

### Epic impact

- **Epic 2 ("Decks & DJ Control Surface")** — already `in-progress` in `sprint-status.yaml` (never formally closed to `done` at the epic level despite Stories 2.1–2.19 all being `done`), so no reopening is needed. **Four new backlog stories added:** 2-20 (layout/SYNC BPM/unified transport/Jog redesign), 2-21 (tap-to-move: Master Volume/EQ/Crossfader), 2-22 (desktop window sizing), 2-23 (BPM analysis-range selector).
- **Epic 3 ("Hands-Free Auto-Mix Engine")** — already `in-progress`. **One new backlog story added:** 3-9 (mix-window bar range 16/32/64, default 16) — filed under Epic 3 because FR-3.5 and the `mixWindowBars` default are Epic 3's FR, even though the touched constants live in a Story-2.5-owned file (`Command.kt`).
- **Epic 4 ("Sessions, Android Auto & Parity")** — no new stories, but a real sequencing note: Story 4.4 (cross-target parity gate) is `done` and already signed off on cross-target parity for the **pre-change** transport/window/mix-window/gesture behavior. Every one of 2-20/2-21/2-22/3-9 changes user-visible, cross-target-relevant surfaces Story 4.4 already tested. **New action item filed** (Section 4.6) to partially re-verify parity on these specific surfaces after they ship — 4.4 itself is not reopened, this is a follow-up check, not a redo.

### Artifact conflicts

- **PRD**: FR-3.5's literal "8 bars (~10–12s at 174 BPM) by default" wording needs updating to the new 16-bar default (Story 3-9). This is not really a conflict so much as resolving the PRD's own flagged-open item — its "Open items" section already states *"Deferred: mix-window fine-tuning beyond 8 bars until the first real session reveals what sounds right"* — this proposal is that resolution. No other PRD conflicts: FR-2.5's existing "speed-bump buttons (small, reflected on the slider)" language already establishes the exact "small increment button beside a control" pattern the new jog nudge buttons (Story 2-20) follow — an extension, not a deviation.
- **Architecture (`ARCHITECTURE-SPINE.md`)**: two mentions of the 8-bar window (lines 165, 471) need the same numeric update as the PRD, same "resolving an explicitly deferred item" framing — the Deferred table's own entry says *"After the first real session reveals what sounds right."* No AD is violated or needs re-litigating; AD-19 (folded/unfolded shared view states) already anticipated the kind of per-view-state handling Story 2-22 implements more faithfully.
- **UX Design (`DESIGN.md` / `EXPERIENCE.md` / `epics.md`'s UX-DR list)**:
  - **Validates, does not conflict, for Story 2-20**: the mockup and both spine documents already correctly describe the unified transport, the now-playing block, the SYNC readout, and (per this session's clarification) the concentric jog/load circle with flanking nudge buttons. The drift was 100% on the code side — Story 2-20 requires **zero** UX-doc edits, only code changes.
  - **Needs additive edits for Story 2-21** (tap-to-move): `DESIGN.md`'s eq-fader/master-volume/crossfader component descriptions and `EXPERIENCE.md`'s Interaction Primitives section currently only describe drag; both need a short addition stating tap-to-set is now also supported on these three specific components (tempo remains drag/bump-only, unchanged).
  - **Needs numeric updates for Story 3-9**: `DESIGN.md`'s `mix-window-button.default-label` token + 2 prose mentions, `EXPERIENCE.md`'s 1 mention, `epics.md`'s UX-DR15 + FR coverage map + Story 3.4 AC (3 spots), and the mockup HTML's own chip labels, all currently say "8 BARS" / "4, 8, 16" and need to say "16 BARS" / "16, 32, 64".
  - **No conflict for Stories 2-22/2-23**: window pixel dimensions and a BPM analysis-range setting are implementation detail below the UX spine's level of abstraction; no existing text contradicts either.
- **Sprint tracking**: `sprint-status.yaml` needs the 5 new backlog entries plus one new action item (Section 4.6).

### Technical impact

- **Lower audio-pipeline risk than the previous (2026-08-28) correct-course round.** Only Story 2-23 touches the audio/analysis path (`BpmDetector.kt`, `TrackAnalysisResolver.kt` — parameterizing search bounds and adding a correction loop; no render-graph/lock-free-audio-thread changes at all). Stories 2-20, 2-21, 2-22 are `composeApp`-only (2-22 additionally touches the desktop `main.kt` composition root for window sizing); Story 3-9 is a two-constant change in `Command.kt` plus test/doc updates — the reducer and UI already generically snap-to-nearest/iterate the allowed-values list, so no `MixerReducer`/`MixerScreen` code changes are needed for it.
- Story 2-20's Jog redesign needs one new-to-this-codebase (but standard, native Compose Graphics) technique: a dashed circular stroke via `drawBehind` + `PathEffect.dashPathEffect` (`Modifier.border` alone doesn't support dashed strokes).
- Story 2-21's tap-or-drag gesture needs a combined detector (`awaitPointerEventScope`/`awaitFirstDown` + touch-slop check) rather than nesting `detectTapGestures`/`detectDragGestures` in one `pointerInput` block (they conflict) — the standard technique Material's own sliders use internally.
- Story 2-23's correction is a **loop** (repeatedly double below the floor / halve above the ceiling), not a single flip, and is applied once centrally in `TrackAnalysisResolver` so both the tag-read fast path and the fresh-detection path get it uniformly — including self-correcting an already-tagged track the next time it loads, with no bulk library re-scan (explicitly out of scope per the existing Architecture Deferred table).
- Story 3-9's 64-bar (~88s at 174 BPM) top end was chosen specifically (down from an initially-proposed 96 bars/~132s) to limit how often it pushes shorter tracks into the AD-7 earliest-viable-boundary fallback Story 3.8 just finished tuning against — flagged and consciously accepted by the project owner, not discovered later.
- Story 2-22's window-sizing fix needs `App.kt` to expose the view-state toggle to `main.kt` (currently owned entirely inside `App.kt`, below the `Window` composable) via a new optional callback parameter — a small, additive, back-compatible signature change (Android's `MainActivity.kt` call site is unaffected).

## 3. Recommended Approach

**Selected: Option 1 (Direct Adjustment), scope Moderate.** No PRD/architecture rework or MVP-scope reduction — every item here is either bringing shipped code into line with an already-agreed spec, or a well-scoped, self-contained addition. Rollback (Option 2) doesn't apply — nothing recently completed needs reverting to simplify this; all five stories build additively on working functionality.

**Effort estimate:** Medium — five stories, four of which (2-20, 2-21, 2-22, 3-9) are individually small-to-moderate and low-risk; 2-20 (layout/SYNC BPM/transport/Jog) is the largest single chunk (new composables, new shared-transport active-deck resolution logic, new dashed-circle rendering technique) but still entirely within `composeApp` plus a small `sharedCore` state addition (`lastActiveDeckId`).
**Risk estimate:** Low-Medium — no render-graph/lock-free-audio-thread changes anywhere in this batch (unlike the 2026-08-28 round); the highest-risk single item is Story 3-9's interaction with Story 3.8's just-shipped pacing fix, and that risk was explicitly surfaced and consciously bounded (64 bars, not 96) rather than discovered after the fact.

## 4. Detailed Change Proposals

### 4.1 New Story 2-20 — "Deck layout mockup-fidelity, SYNC BPM, unified transport, Jog/load redesign" (backlog, to be created via `bmad-create-story`)

**Files:** `composeApp/.../DeckColumn.kt`, `MixerScreen.kt`, `App.kt`; `sharedCore` (`MixerState` gains `lastActiveDeckId: DeckId?`, or equivalent, for shared-transport resolution).

**`DeckColumn` composable order:**

```diff
- SyncIndicator(raw bpm) → EqFaderRow → TempoSlider+SpeedBumpRow → ProgressLine → Jog(single circle, nudge-only) → TransportRow(Load, Play/Pause, Stop, Skip)  [duplicated per deck]
+ Header(deck-id + SyncIndicator "SYNC {round(bpm × tempo)}") → NEW NowPlaying block (title + "{artist} · {raw bpm} bpm") → EqFaderRow → TempoSlider+SpeedBumpRow → ProgressLine+time → Jog cluster (redesigned, see below)  [no per-deck transport, no per-deck Load button]
```

**Jog cluster redesign** (matches the mockup's concentric-circle + flanking-button structure, which does not exist in the shipped UI at all today):
- **Inner solid circle** (30dp hollow ring) — **always** the load target regardless of load state (same navigation the old "Load" button performed; also usable to replace an already-loaded track).
- **Outer dashed ring** (64dp, annulus between 30dp and 64dp; new `drawBehind`+`PathEffect.dashPathEffect` technique) — the **existing, unchanged** jog behavior (tap = small nudge by which half is pressed, tap-and-hold = repeated correction), re-scoped to exclude the inner circle's hit area so the two never compete for the same tap.
- **New "−"/"+" buttons** flanking the jog, reusing the existing `SpeedBumpButton` 48dp-touch/40dp-visual pattern verbatim — one discrete phase nudge per tap, **and** tap-and-hold repeat using the same `JOG_HOLD_INITIAL_DELAY_MS`/`JOG_HOLD_REPEAT_INTERVAL_MS` constants the ring already uses.
- Separate TalkBack targets for inner vs. outer (not merged) — "Load a track, Deck X" vs. the existing jog description.

**Shared global transport** (one Play/Pause/Stop/Skip cluster, `MixerScreen`'s bottom bar unfolded / the single-deck folded frame):
- **Active-deck resolution** (unfolded; folded always targets Deck 1, no ambiguity there): exactly one deck playing → target it. Neither playing but one has a loaded track → target the loaded one. Both/neither loaded → target whichever deck was most recently active (new `lastActiveDeckId` state, updated on load/play). Skip keeps using the existing, unaffected `determinePlayingDeck()` (already deck-agnostic and tested; returns `null` today when both are stopped, which is why Play/Pause/Stop need the new, more permissive resolution logic Skip doesn't need).

### 4.2 New Story 2-21 — "Tap-to-move: Master Volume, EQ, Crossfader" (backlog, to be created via `bmad-create-story`)

**Files:** `MasterVolumeFader.kt`, `DeckColumn.kt` (`EqFader`), `Crossfader.kt`; additive edits to `DESIGN.md`/`EXPERIENCE.md`.

```diff
- pointerInput(Unit) { detectDragGestures(onDragStart = { dragBaseValue = currentValue.value }) { ... } }  [relative-delta drag only; a tap is absorbed as a zero-length drag]
+ combined tap-or-drag detector (awaitPointerEventScope/awaitFirstDown + touch-slop): a press under touch-slop that releases → jump directly to the tapped absolute position; a press that exceeds touch-slop → falls through to the existing, unchanged relative-delta drag for the rest of that gesture
```

Each component's KDoc updated to state both gestures are now the deliberate contract — explicitly noting this supersedes Story 2.7's "drag-only" decision as an intentional product-direction change, not a regression. Duplicated consistently across all three components, matching this codebase's existing convention (the drag pattern is already duplicated verbatim 3× with cross-references, rather than shared via one abstraction) — no new shared utility introduced opportunistically during this pass. Tempo is explicitly excluded (unchanged, drag/bump-only) — matches `UX-DR22`'s narrower ban. Progress-bar tap-to-move is explicitly out of scope (Section 4.6).

### 4.3 New Story 2-22 — "Desktop window sizing matches the `ocbp_fold` AVD per view-state" (backlog, to be created via `bmad-create-story`)

**Files:** `main.kt` (desktop), `App.kt` (new optional callback param).

```diff
  Window(
      onCloseRequest = ::exitApplication,
      title = "OCBP Auto Mixer",
-     state = rememberWindowState(width = 900.dp, height = 600.dp),
+     state = rememberWindowState(width = 852.dp, height = 883.dp),  // unfolded default, matches App's own UNFOLDED default
  ) { ... }
```

- Folded target (landscape): **970dp × 443dp**. Derived from `~/.android/avd/ocbp_fold.avd/config.ini`: unfolded inner screen 2076×2152px @390dpi (≈852×883dp); folded cover screen 1080×2364px (≈443×970dp portrait, ≈970×443dp landscape-rotated — folded is used in landscape per FR-2.1).
- `App.kt` gains `onViewStateChanged: ((MixerViewState) -> Unit)? = null`, invoked via `LaunchedEffect(viewState)`; back-compat default leaves Android's `MainActivity.kt` call site untouched.
- `main.kt` uses the callback to imperatively set `windowState.size` on toggle — instant resize, no animation, matching the toggle's own instant layout swap.
- Non-blocking caveat carried into the story: 883dp tall may exceed some smaller laptop displays at 100% scaling; acceptable since the source AVD profile itself needs the same space.

### 4.4 New Story 3-9 — "Mix window bar range widened: 16/32/64, default 16" (backlog, to be created via `bmad-create-story`)

**Files:** `Command.kt` (2 constants only — no `composeApp`/`MixerReducer` changes needed, both already generically iterate/snap the list); `MixerReducerTest.kt:380-391`, `MixerControllerTest.kt:804-809,1769` (existing hardcoded 4/8/16-based assertions); `PRD`, `ARCHITECTURE-SPINE.md`, `DESIGN.md`, `EXPERIENCE.md`, `epics.md`, mockup HTML chip labels (all currently say "8 bars"/"8 BARS"/"4, 8, 16").

```diff
- const val DEFAULT_MIX_WINDOW_BARS = 8
- val ALLOWED_MIX_WINDOW_BARS = listOf(4, 8, 16)
+ const val DEFAULT_MIX_WINDOW_BARS = 16
+ val ALLOWED_MIX_WINDOW_BARS = listOf(16, 32, 64)
```

Timing at 174 BPM: 16 bars ≈ 22s, 32 bars ≈ 44s, 64 bars ≈ 88s (vs. today's 4/8/16 ≈ 5.5s/11s/22s). Top end deliberately set at 64, not the originally-discussed 96 (~132s), specifically to limit how often the new, larger window pushes shorter tracks into Story 3.8's AD-7 earliest-viable-boundary fallback — a conscious, bounded trade-off, confirmed with the project owner (Section 2, Technical impact).

### 4.5 New Story 2-23 — "BPM analysis-range selector + half/double correction" (backlog, to be created via `bmad-create-story`)

**Files:** `LibraryConfig.kt` (new persisted field), `SettingsScreen.kt` (new chip control), `BpmDetector.kt` (parameterized search bounds), `TrackAnalysisResolver.kt` (correction logic).

- 3 selectable ranges: **0–100, 80–180, 100–200**. Default **80–180** (this app's primary genre, DnB/Jungle, at both full tempo and common half-time perception) — pending final confirmation in-story.
- `BpmDetector.MIN_BPM`/`MAX_BPM` (currently a fixed 60–200) become parameters driven by the selected range, genuinely biasing the autocorrelation search, not just correcting after the fact.
- Correction is a **loop** — repeatedly double below the floor / halve above the ceiling until inside `[min, max]` (a single flip isn't always sufficient, e.g. 39 BPM into 80–180 needs ×2 twice: 39→78→156).
- Applied centrally in `TrackAnalysisResolver`, uniformly to both the tag-read fast path and the fresh-detection path — an already-tagged track with a stale half-tempo value self-corrects (and is written back to the tag, persisting the fix) the next time it loads. No bulk library re-scan (stays out of scope, matching the existing Architecture Deferred table).
- `BeatGrid.fromBpm()` needs **no changes** — it's a pure function of whatever BPM number it receives, so correcting the number regenerates a correct grid for free.
- Effective immediately for any track loaded/analyzed after the setting changes — no restart required.

### 4.6 `sprint-status.yaml` — new entries

```diff
  epic-2: in-progress
    ...
    2-19-real-eq-dsp: done
+   2-20-deck-layout-mockup-fidelity-sync-bpm-unified-transport: backlog
+   2-21-tap-to-move-master-volume-eq-crossfader: backlog
+   2-22-desktop-window-sizing-parity: backlog
+   2-23-bpm-analysis-range-selector: backlog

  epic-3: in-progress
    ...
    3-8-transition-pacing-and-track-runtime: done
+   3-9-mix-window-bar-range-widened: backlog
    epic-3-retrospective: optional
```

New `action_items` entries:

> **Epic 2 — Action:** Progress-bar tap-to-move (seek) was requested alongside Master Volume/EQ/Crossfader but explicitly descoped by the project owner (2026-09-01) after investigation found no seek infrastructure exists in either audio engine today (`MixerController.kt:412`: *"decode-seek infrastructure does not exist"*) — a materially larger lift than the other three (real Android `MediaExtractor`/desktop decode-ring repositioning, not just a UI gesture). **Owner:** Winston (Arch) / Amelia (Dev). **Status:** open. **Note:** file as its own future story when prioritized; the progress line stays read-only in Stories 2-20/2-21.

> **Epic 4 — Action:** Story 4.4 (cross-target parity gate) is `done` and signed off against the pre-2026-09-01 transport/window-size/mix-window/gesture behavior. Stories 2-20/2-21/2-22/3-9 all change user-visible, cross-target-relevant surfaces 4.4 already tested (unified transport active-deck resolution, tap-to-move, window dimensions, mix-window bar options). **Owner:** Murat (Test) / Amelia (Dev). **Status:** open. **Note:** partially re-verify parity on these specific surfaces on both targets once 2-20/2-21/2-22/3-9 ship — a follow-up spot-check, not a full re-run of 4.4 itself.

## 5. Implementation Handoff

**Scope classification: Moderate** — backlog reorganization (5 new stories across 2 already-in-progress epics, one new action item on already-`done` Story 4.4's follow-up coverage) plus real but well-bounded engineering work; no PRD/architecture rework.

- **Immediate (this session, mechanical):** apply the `sprint-status.yaml` entries above; apply the PRD/`ARCHITECTURE-SPINE.md`/`DESIGN.md`/`EXPERIENCE.md`/`epics.md`/mockup-HTML doc edits for Story 3-9's new numbers (Section 2, Artifact conflicts) and the additive `DESIGN.md`/`EXPERIENCE.md` tap-to-move language for Story 2-21.
- **Next (Developer agent via `bmad-create-story` + `bmad-dev-story`, suggested order):**
  1. Story 2-20 (layout/SYNC BPM/transport/Jog) — largest single chunk, and the one every other UI-facing story in this batch visually sits on top of.
  2. Story 2-21 (tap-to-move) — independent of 2-20, can proceed in parallel.
  3. Story 3-9 (mix-window range) — independent, smallest chunk.
  4. Story 2-22 (window sizing) — independent, desktop-only.
  5. Story 2-23 (BPM analysis range) — independent, only one touching the analysis/audio path.
  6. Re-verify Story 4.4's parity-gate coverage (the new action item) once the above land.
- **Success criteria:** each story's own on-device/desktop verification (per this project's standing discipline) confirms the specific behavior — mockup-matching layout with a working Jog/load/nudge cluster and single shared transport; tap-to-move working on all 3 targeted controls with drag still intact; 16/32/64 bar options genuinely changing transition pacing; the desktop window visibly matching the `ocbp_fold` AVD in both view states; and a deliberately-mis-detected half/double-tempo track landing at the correct BPM after selecting the matching analysis range.
