---
baseline_commit: 48ea50e35995686001f11f51a9544038bb354cff
---

# Story 2.20: Deck layout mockup-fidelity, SYNC BPM, unified transport, Jog/load redesign

Status: done

<!-- Note: Validation is optional. Run validate-create-story for quality check before dev-story. -->

## Story

As a user,
I want the mixer's deck layout, BPM display, and transport/load controls to match the originally agreed mockups,
so that the app looks and behaves the way we agreed and I have one clear set of playback controls plus an accurate at-a-glance synced-BPM readout.

## Context (why this story exists — not in epics.md)

Like Stories 2.18/2.19/2.22, this story does **not** appear in `_bmad-output/planning-artifacts/epics.md`
— by this project's established convention, backlog stories filed via `bmad-correct-course` are never
backfilled into `epics.md`. Added directly to `sprint-status.yaml`
(`2-20-deck-layout-mockup-fidelity-sync-bpm-unified-transport: backlog`) via `bmad-correct-course` on
2026-09-01. Authoritative scope source: `_bmad-output/planning-artifacts/sprint-change-proposal-2026-09-01.md`
§4.1, *"New Story 2-20 — 'Deck layout mockup-fidelity, SYNC BPM, unified transport, Jog/load redesign'"*,
itself grounded in that proposal's §1 Issue Summary items 1 ("layout drift... the mockup also has a
dedicated 'now playing' block (title + artist + raw BPM)... the shipped code has no such block"), 2 ("No
SYNC BPM... the shipped `SyncIndicator` shows only the raw, un-adjusted `DeckState.bpm`"), 3
("duplicated transport instead of one shared control"), and 5 ("the mockup already shows a concentric
dashed-outer/solid-inner circle in exactly this position that does not exist in the shipped UI at all").

This story was filed alongside four sibling backlog stories from the same review session (2-21, 2-22,
2-23, plus Epic 3's 3-9) but §5 Implementation Handoff names it *"the largest single chunk, and the one
every other UI-facing story in this batch visually sits on top of"* — implement it first among the
batch. §2 Impact Analysis confirms: *"Stories 2-20, 2-21, 2-22 are `composeApp`-only"* plus *"a small
`sharedCore` state addition (`lastActiveDeckId`)"* for this story specifically. UX validation is
explicit and already closed: *"Validates, does not conflict, for Story 2-20: the mockup and both spine
documents already correctly describe the unified transport, the now-playing block, the SYNC readout,
and... the concentric jog/load circle with flanking nudge buttons. The drift was 100% on the code side
— Story 2-20 requires **zero** UX-doc edits, only code changes."* `epics.md`'s UX-DR6 (deck-column),
UX-DR11 (jog), UX-DR12 (progress-line), UX-DR13 (sync-indicator), and UX-DR16 (transport-button) already
describe this design correctly — none need editing for this story.

## Acceptance Criteria

1. **AC-1 (deck composable order matches the mockup; new NowPlaying block; no per-deck Load/Transport).**
   **Given** the unfolded or folded mixer view, **when** a `DeckColumn` renders, **then** its content
   appears top-to-bottom in exactly this order: a deck header (a visible "DECK 1"/"DECK 2" label beside
   the existing `SyncIndicator`, matching the mockup's `.deck-header` row — neither element exists as a
   combined header today), a new NowPlaying block, the existing `EqFaderRow`, the existing `TempoSlider` +
   `SpeedBumpRow`, the existing `ProgressLine` + time readout, then the redesigned Jog cluster (AC-3).
   **And** the NowPlaying block shows the loaded track's title on its own line, and below it
   "{artist} · {bpm} bpm" — reading `DeckState.bpm` (the raw, un-adjusted BPM; never `tempo`-multiplied —
   that calculation is `SyncIndicator`'s job, AC-2) and a **new** `DeckState.nowPlayingArtist: String?`
   field threaded end-to-end from `LibraryTrack.artist` through a new `Command.DeckTrackLoaded.artist`
   parameter, on **every** production path that dispatches it — a manual Library tap, the Story 4.1
   session-restore reconnect path, and the Story 3.x auto-DJ commit path alike, not just the manual-load
   path (today `DeckState` carries no artist at all; confirmed by `MediaSessionProjection.kt`'s own
   comment, `val artist = "" // No artist tag exposed by DeckState in MVP.`). **And** when the artist tag
   is absent/blank, or the deck has never had a track loaded, the block degrades gracefully — omitting
   the missing part, or (when no track has ever loaded) showing the cold-open prompt "Pick a track to
   start the set." (`EXPERIENCE.md`'s own approved Voice & Tone microcopy) — the same
   `listOfNotNull(...).joinToString(" \u00B7 ")` graceful-degradation shape `LibraryScreen.kt`'s existing
   `LibraryTrack.metaLabel()` already uses for "artist · album". **And** `DeckColumn` renders **no**
   per-deck Load button (`TextButton`) and **no** per-deck `TransportRow` — both are removed entirely;
   `DeckColumn`'s public signature drops `onPlayPause`/`onStop`/`onSkip` (only `onLoad` survives, rewired
   to the Jog's inner circle per AC-3).

2. **AC-2 (SyncIndicator shows the tempo-adjusted synced BPM, not the raw tag BPM).** **Given** a deck
   with a resolved `DeckState.bpm`, **when** `SyncIndicator` renders, **then** its visible text reads
   `"SYNC " + round(state.bpm * state.tempo)` (e.g. a 126 bpm track with `tempo = 1.38f` reads
   "SYNC 174"), replacing today's raw, un-adjusted `round(state.bpm)`. **And** when `state.bpm == null`
   (no track loaded, or analysis still pending) it reads "SYNC --" — the same placeholder convention as
   today, unchanged. **And** the lock-state color (`AccentActive` locked / `InkSecondary` unlocked, driven
   by `ControlId.TEMPO`'s automation-engaged flag) is otherwise unchanged, just painted on the new text.

3. **AC-3 (Jog cluster redesign: concentric load circle + dashed jog ring + flanking nudge buttons).**
   **Given** a deck's Jog cluster, **when** it renders, **then** it shows an outer 64dp circle drawn as a
   **dashed** ring (`Modifier.drawBehind` + `Stroke(pathEffect = PathEffect.dashPathEffect(...))` — native
   Compose Graphics; `Modifier.border` cannot draw a dashed stroke) with a concentric inner 30dp hollow
   circle (a solid, non-dashed 1dp ring — today's `Jog` is a single non-concentric 64dp circle with no
   inner ring and no flanking buttons at all), flanked left and right by "−"/"+" nudge buttons using the
   exact `SpeedBumpButton` 48dp-touch/40dp-visual pattern. **And** tapping anywhere inside the inner 30dp
   circle's radius — regardless of whether a track is already loaded on this deck — invokes `onLoad()`
   (the same Library-navigation behavior the old rectangular "Load" button performed; equally usable to
   replace an already-loaded track). **And** a single `pointerInput` on the outer 64dp box computes the
   Euclidean distance from each tap/press origin to the box's center and routes: inside the inner radius
   → `onLoad()`; outside it (the annulus, including the square bounding box's corners) → the **existing,
   unchanged** jog nudge behavior (direction by which half is pressed, one immediate `JOG_TAP_DELTA` nudge
   on press, then tap-and-hold repeats every `JOG_HOLD_REPEAT_INTERVAL_MS` after
   `JOG_HOLD_INITIAL_DELAY_MS`) — the two gestures never compete for the same tap. **And** the "−"/"+"
   nudge buttons each dispatch one `onJogNudge(±JOG_TAP_DELTA)` per tap **and** repeat on tap-and-hold
   using the identical hold-timing constants and try/finally cancellation discipline the ring itself uses.
   **And** the inner circle and the outer ring expose **separate, un-merged** `Modifier.semantics` nodes
   — inner: `role = Role.Button`, `contentDescription = "Load a track, $deckLabel"`, plus a
   `semantics { onClick { ... } }` handler so a TalkBack double-tap while the inner circle has
   accessibility focus genuinely triggers `onLoad()` (not merely raw-touch routing, which TalkBack does
   not use); outer: keeps the existing jog contentDescription pattern, unmerged from the inner node.

4. **AC-4 (exactly one shared Play/Pause/Stop/Skip cluster per view state).** **Given** the unfolded
   view, **when** the screen renders, **then** exactly one Play/Pause/Stop/Skip button cluster exists for
   the whole screen, placed in `MixerScreen`'s bottom bar row alongside
   `MasterVolumeFader`/`Crossfader`/`MixWindowButtons` — declared **after** `MixWindowButtons` in that
   row's call order, so the accessibility focus order literally ends "...→ crossfader → transport"
   (UX-DR23), matching this codebase's own existing precedent of prioritizing the literal focus-order text
   over the mockup's raw visual grouping (already established for `MasterVolumeFader`-before-`Crossfader`
   in this same row). **Given** the folded view, **when** it renders, **then** that same single button
   cluster appears once, inside the single-deck folded frame, below the deck content — and **always**
   targets Deck 1 directly (the existing `onPlayPauseDeck1`/`onStopDeck1` callbacks), never through the
   active-deck resolution logic of AC-5, since the folded view only ever shows Deck 1 (no ambiguity to
   resolve there). **And** no other composable anywhere renders a second, duplicate transport cluster.

5. **AC-5 (active-deck resolution for the shared Play/Pause/Stop, unfolded only; Skip unaffected).**
   **Given** the unfolded view's shared Play/Pause/Stop control, **when** it resolves which deck to act
   on, **then** it applies, in order: (a) if exactly one deck's `transportState == PLAYING`, target it;
   (b) else if neither deck is PLAYING but exactly one has `nowPlayingTrackId != null`, target that one;
   (c) else (both decks loaded, neither loaded, or both simultaneously PLAYING) target
   `MixerState.lastActiveDeckId`. **And** a new `MixerState.lastActiveDeckId: DeckId? = null` field is
   added and updated by `MixerReducer` whenever the command being reduced is `Command.DeckPlaying` or
   `Command.DeckTrackLoaded` (set to that command's `deckId`); no other command touches it. **And** the
   resolution itself is a pure function of `MixerState` alone (no `MixerController` involvement),
   independently unit-testable. **And** Skip is completely unaffected — it keeps dispatching through the
   existing, already-tested, deck-agnostic `MixerController.determinePlayingDeck()`/`onSkip()` (which
   already returns `null`/no-ops when both decks are stopped); this story does not change Skip's signature
   or behavior in any way.

6. **AC-6 (cold-boot safety: no crash, no undefined dispatch, no one-tap "mix everything").** **Given** a
   freshly-installed app where neither deck has ever had a track loaded (`lastActiveDeckId == null` and
   both decks' `nowPlayingTrackId == null`), **when** the user taps the shared Play/Pause/Stop control,
   **then** AC-5's resolution returns `null` and the tap is a genuine no-op — no crash, no dispatch to an
   undefined/arbitrary deck — matching `EXPERIENCE.md`'s "no one-tap mix everything" cold-open rule (Flow
   A cold path): the user must pick a track via a deck's Jog-inner-circle Load affordance first. **And**
   because the new shared transport row is (per AC-4) **unconditionally visible** in both view states —
   unlike today's per-deck `TransportRow`, which only ever rendered once `state.nowPlayingTitle != null`
   — tapping Play on a deck with nothing loaded becomes reachable for the first time even outside the
   true cold-boot case (e.g. `lastActiveDeckId` still pointing at a deck that was since explicitly
   stopped). `Deck.play()` is already a safe no-op when nothing is loaded (`if (decoder == null) return`),
   but `MixerController.onPlayPause` today dispatches `Command.DeckPlaying` **unconditionally** in its
   "not currently playing" branch, regardless of whether `deck.play()` actually started anything — this
   must be guarded so `MixerState`'s projected `transportState` is never flipped to a misleading
   `PLAYING` while nothing actually plays (see Dev Notes, `MixerController.kt`, for the exact guard).

7. **AC-7 (regression + new automated coverage).** **Given** the full existing `:sharedCore:jvmTest` and
   `composeApp` test suites, **when** this story's changes land, **then** every existing test stays green
   (compiles and passes) with no regressions. **And** new tests cover: the active-deck-resolution
   function's four distinct branches — exactly-one-playing, neither-playing-with-exactly-one-loaded,
   both/neither-loaded-falls-back-to-`lastActiveDeckId` (non-null case), and the true cold-boot case where
   `lastActiveDeckId` is also `null` — at the `MixerState`/`MixerReducer` level; and `SyncIndicator`'s new
   `bpm * tempo` calculation (including its `"--"` no-bpm placeholder path).

## Tasks / Subtasks

- [x] **Task 1: sharedCore — `lastActiveDeckId`, active-deck resolution, artist plumbing, reducer wiring,
      tests** (AC: 1, 5, 6, 7)
  - [x] `MixerState.kt` (UPDATE): add `val lastActiveDeckId: DeckId? = null` (after `autoDjEngaged`,
        `@Serializable`-safe — additive default-valued field, see Dev Notes on why this doesn't disturb
        Story 3.7's frozen `SessionSnapshot` contract). Add a new top-level pure function
        `fun MixerState.resolveSharedTransportDeck(): DeckId?` implementing AC-5's a/b/c branches exactly
        (see Dev Notes for the precise algorithm). New import: `com.ocbpautomixer.core.audio.DeckTransportState`.
  - [x] `DeckState.kt` (UPDATE): add `val nowPlayingArtist: String? = null` immediately after
        `nowPlayingTitle` (safe — every existing `DeckState(...)` call site in this repo uses named
        arguments; confirmed by a full-repo search).
  - [x] `Command.kt` (UPDATE): add `val artist: String? = null` as the trailing (4th) parameter of
        `DeckTrackLoaded` (safe — no existing call site constructs it with more than 3 positional args).
  - [x] `MixerReducer.kt` (UPDATE): `DeckTrackLoaded` branch additionally sets
        `nowPlayingArtist = command.artist`; the `DeckStopped` branch AND the end-of-stream arm of
        `DeckTransportSynced` both additionally clear `nowPlayingArtist = null` (mirroring
        `nowPlayingTitle`'s existing lifecycle exactly, same three writers). The final `return` computes
        `lastActiveDeckId`: carry the current value forward unchanged UNLESS `command` is `DeckPlaying` or
        `DeckTrackLoaded`, in which case set it to that command's `deckId` (see Dev Notes for the exact
        `when` shape — note the existing test named `` `DeckPlaying and DeckPaused only touch
        transportState` `` will now also see `lastActiveDeckId` change; its own assertions don't check
        that field so it keeps passing, but its name becomes slightly imprecise — a harmless, expected
        side effect, not a regression).
  - [x] `MixerController.kt` (UPDATE, three call sites): `onTrackTap` gains an `artist: String?`
        parameter, threaded into its `Command.DeckTrackLoaded(deckId, trackId, title, artist)` dispatch.
        Update `onForceTrack`'s internal `onTrackTap(deckId, track.id, track.title, source)` call to add
        `track.artist`. Update the two OTHER production call sites that construct
        `Command.DeckTrackLoaded` directly (not through `onTrackTap`) to also pass artist:
        `reconnectRestoredDecks` (pass `track.artist` — `track: LibraryTrack` is already in scope there)
        and `armCommittedTransition` (pass `outcome.track.artist` — also already in scope) — so a restored
        session AND an auto-DJ-picked track both show the correct artist, not only a manually-tapped one.
        Also apply the AC-6 `onPlayPause` guard here (see Dev Notes for the exact diff).

        **Deviation from the illustrative snippet above (documented, deliberate):** `onTrackTap`'s new
        `artist` parameter is placed AFTER `source` (trailing 5th param, default-valued), not between
        `title` and `source` as the App.kt illustration in this story's Context section literally showed.
        55 existing positional 4-arg `onTrackTap(deckId, trackId, title, source)` calls exist in
        `MixerControllerTest.kt` alone — inserting `artist` before `source` would have silently rebound
        `source(...)` onto the new parameter for every one of them (a compile error, since `source(...)`
        returns `AudioSource`, not `String?` — caught loudly, not silently, but still 55 call sites to
        touch for zero behavioral benefit). A trailing default-valued parameter mirrors this exact story's
        own `Command.DeckTrackLoaded.artist` choice ("trailing, safe — no existing call site constructs it
        with more than 3 positional args") one layer up at the `onTrackTap` method signature — the same
        reasoning, applied consistently.
  - [x] `App.kt` (UPDATE, small): `onTrackTap(track: LibraryTrack)` now calls
        `mixerController.onTrackTap(loadTargetDeck, track.id, track.title, source, track.artist)` (artist
        trailing, matching the deviation above).
  - [x] `MixerStateTest.kt` (UPDATE — this file already exists; do not create a new one): add
        `MixerState()`'s `lastActiveDeckId` default-null assertion to the existing "MixerState seeds
        both..." test; add `deck.nowPlayingArtist` default-null assertion to the existing "DeckState
        defaults to..." test; add the 4 new `resolveSharedTransportDeck()` tests named in AC-7.
  - [x] `MixerReducerTest.kt` (UPDATE): add tests proving `DeckPlaying`/`DeckTrackLoaded` set
        `lastActiveDeckId`, and that at least one other deck command (e.g. `DeckEqChanged`) leaves it
        untouched; add a test proving `DeckTrackLoaded`'s new `artist` argument populates
        `nowPlayingArtist`, and that `DeckStopped` and end-of-stream both clear it back to `null`.
  - [x] `MixerControllerTest.kt` (UPDATE): add one test proving `onPlayPause` on a deck with nothing
        loaded is a safe no-op — `MixerState`'s `transportState` stays unchanged (directly serves AC-6;
        confirm no existing test already calls `onPlayPause` before `onTrackTap` on the same deck — none
        do, per inspection, so this is net-new coverage, not a conflicting rewrite).

- [x] **Task 2: `DeckColumn.kt` — mockup-fidelity redesign** (AC: 1, 2, 3)
  - [x] Add a `DeckHeader` composable (visible "DECK 1"/"DECK 2" label — e.g. `deckLabel.uppercase()`,
        `UiType.ControlLabel`, `InkPrimary` — beside the existing `SyncIndicator`, in a
        `Row(Arrangement.SpaceBetween)`), replacing the bare top-level `SyncIndicator(...)` call in
        `DeckColumn`'s body.
  - [x] Update `SyncIndicator`'s `bpmText` to `state.bpm?.let { kotlin.math.round(it * state.tempo).toInt().toString() }`;
        prepend `"SYNC "` to the rendered `text =` value (contentDescription's spoken-form shape is
        otherwise unchanged, just fed the new value). Update the composable's KDoc — it no longer shows
        the raw resolved BPM; that moved to `NowPlaying`.
  - [x] Add a new `NowPlaying` composable: title line via `MaterialTheme.typography.body1` / `InkPrimary`
        (the same choice `LibraryScreen.kt`'s `LibraryRow` already makes for a track title — none of
        `UiType`'s 3 named roles, `Display`/`ControlLabel`/`Meta`, fit a 16sp/600-weight title, and
        DESIGN.md names no 4th role); meta line "{artist} · {bpm} bpm" via `UiType.Meta` / `InkSecondary`,
        built with the same `listOfNotNull(...).joinToString(" \u00B7 ")` pattern as
        `LibraryTrack.metaLabel()`; the cold-open placeholder text when `nowPlayingTitle == null` (AC-1).
        New import needed: `androidx.compose.material.MaterialTheme`.
  - [x] Delete `TransportRow` and `TransportButton` from this file entirely (relocate `TransportButton`,
        unchanged, into `MixerScreen.kt` — Task 3; do NOT port `TransportRow` at all). Delete the now-dead
        `import androidx.compose.material.TextButton`.
  - [x] Redesign `Jog`: new signature `(deckLabel: String, onLoad: () -> Unit, onJogNudge: (Float) -> Unit)`.
        Outer 64dp `Modifier.drawBehind` dashed-circle stroke (new imports:
        `androidx.compose.ui.draw.drawBehind`, `androidx.compose.ui.graphics.drawscope.Stroke`,
        `androidx.compose.ui.graphics.PathEffect`, `androidx.compose.ui.geometry.Offset`). Concentric inner
        30dp `Modifier.border` circle (reuses the existing `BorderStroke`/`UiShapes.Full` pattern already
        imported). Single `pointerInput` with distance-based routing (see Dev Notes for the exact sketch).
        Add new named constants for outer/inner diameter, dash length/gap, stroke width — same
        "placeholder-reasonable, not precision-critical" documented class as this file's existing
        `JOG_TAP_DELTA`/`SPEED_BUMP_DELTA` (DESIGN.md's `jog` token has no dash-length spec).
  - [x] Add a new `JogNudgeButton(label: String, onNudge: () -> Unit)` composable — assembled from
        `SpeedBumpButton`'s exact 48dp-touch/40dp-visual shell plus `Jog`'s existing hold-repeat
        timing/cancellation pattern (see Dev Notes). Labels are bare "−"/"+" (not "−0.1"/"+0.1" —
        `SpeedBumpButton`'s labels are a DIFFERENT control), text color `InkSecondary` (matching the
        mockup's `.nudge-btn`, deliberately distinct from `SpeedBumpButton`'s `InkPrimary`).
  - [x] Add a `JogCluster` composable assembling `JogNudgeButton("−") + Jog + JogNudgeButton("+")` in a
        centered `Row` (`UiSpacing.S4` gap, matching the unfolded mockup's literal 16px `.jog-row` gap —
        one size for both view states, consistent with this file's existing precedent of not varying
        EQ/Tempo/Progress/Jog sizing by fold state).
  - [x] Update `DeckColumn`'s public signature: remove `onPlayPause`, `onStop`, `onSkip`; keep `onLoad`
        (now wired into `JogCluster`/`Jog` instead of the deleted `TransportRow`). Wrap the entire body
        (`DeckHeader` through `JogCluster`) in the existing `if (isLive) {...} else {...}` conditional —
        previously only the transport-row-vs-placeholder choice was gated; see Dev Notes for why
        broadening the gate to the whole body is a safe, deliberate simplification (zero production
        `isLive = false` call sites today). Update the class-level KDoc (the "sync-indicator → EQ →
        tempo-slider → progress-line → jog → transport row" line is now stale).

- [x] **Task 3: `MixerScreen.kt` + `App.kt` — one shared transport row, unfolded + folded** (AC: 1, 4, 5, 6)
  - [x] `MixerScreen.kt`: paste `TransportButton` in unchanged as a new private composable (relocated from
        `DeckColumn.kt`). Add a new private
        `SharedTransportRow(state: DeckState?, onPlayPause: () -> Unit, onStop: () -> Unit, onSkip: () -> Unit, modifier: Modifier = Modifier)`
        — Play/Pause (toggles on `state?.transportState == DeckTransportState.PLAYING`; a `null` state
        renders the idle "Play" look), Skip, Stop, in that literal mockup left-to-right order (note: this
        is NOT the old per-deck order, which was Stop-then-Skip — follow the mockup here, that's the
        whole point of this story). Centered `Row` (`Arrangement.spacedBy(UiSpacing.S3, Alignment.CenterHorizontally)`).
        No Load button, no status-message text — the mockup's bottom-bar/folded transport is exactly 3
        buttons. New imports needed: `androidx.compose.ui.semantics.Role`, `androidx.compose.ui.semantics.role`,
        `androidx.compose.foundation.layout.size`, `androidx.compose.foundation.gestures.detectTapGestures`,
        `com.ocbpautomixer.core.audio.DeckTransportState`.
  - [x] `MixerScreen.kt` signature: remove `onPlayPauseDeck2`, `onStopDeck2`, `onSkipDeck1`, `onSkipDeck2`
        (all four now dead — Deck 2 never gets its own direct transport, and Skip collapses to one shared
        callback). Keep `onPlayPauseDeck1`/`onStopDeck1` (now used **only** by the folded branch's
        transport row). Add `sharedTransportState: DeckState?`, `onSharedPlayPause: () -> Unit`,
        `onSharedStop: () -> Unit` (both unfolded-only), and one shared `onSkip: () -> Unit` (used by
        both view states — `MixerController.onSkip()` was already deck-agnostic, so this is a pure
        simplification, not a behavior change).
  - [x] Unfolded branch: remove the `onPlayPause`/`onStop`/`onSkip` arguments from both `DeckColumn(...)`
        calls (the composable no longer has these params). Append
        `SharedTransportRow(state = sharedTransportState, onPlayPause = onSharedPlayPause, onStop = onSharedStop, onSkip = onSkip)`
        to the bottom-bar `Row`, **after** `MixWindowButtons` (AC-4's focus-order reasoning — do not
        reorder the 3 existing calls ahead of it).
  - [x] Folded branch: remove the `onPlayPause`/`onStop`/`onSkip` arguments from the `DeckColumn(...)`
        call. Restructure the folded frame's content from a bare `DeckColumn(Modifier.fillMaxSize().padding(S4))`
        into a `Column(Modifier.fillMaxSize().padding(UiSpacing.S4), verticalArrangement = Arrangement.spacedBy(UiSpacing.S4))`
        containing `DeckColumn(..., modifier = Modifier.weight(1f))` then
        `SharedTransportRow(state = deck1, onPlayPause = onPlayPauseDeck1, onStop = onStopDeck1, onSkip = onSkip, modifier = Modifier.fillMaxWidth())`
        — the swipe-up-recall `pointerInput`/`onSizeChanged` stay on the OUTER `Box` exactly as today, so
        the gesture and the `crossfaderRevealed` overlay still measure/target the whole folded frame
        (transport row included), not just the deck content above it.
  - [x] `App.kt`: add `val sharedTransportDeckId = mixerState.resolveSharedTransportDeck()`. Wire the new
        `MixerScreen` params: `sharedTransportState = sharedTransportDeckId?.let { mixerState.decks[it] }`,
        `onSharedPlayPause = { sharedTransportDeckId?.let { mixerController.onPlayPause(it) } }` (a `null`
        id is a genuine no-op — AC-6), `onSharedStop = { sharedTransportDeckId?.let { mixerController.onStop(it) } }`,
        `onSkip = mixerController::onSkip`. Remove the now-dead
        `onPlayPauseDeck2`/`onStopDeck2`/`onSkipDeck1`/`onSkipDeck2` wiring lines (keep
        `onPlayPauseDeck1`/`onStopDeck1`).

- [x] **Task 4: Regression + on-device/desktop verification** (AC: 6, 7)
  - [x] Run a FRESH, cache-free `:sharedCore:jvmTest` (matching Story 2.19's exact discipline — do not
        trust a stale/incremental result) and record the real pass count.
  - [x] Run `composeApp:desktopTest`, `composeApp:compileKotlinDesktop`, `composeApp:assembleDebug`
        (compile-level regression — this codebase has **no** Compose UI test harness for
        `DeckColumn`/`MixerScreen`; `composeApp`'s test source sets are desktop persistence/library-picker
        /grant-verifier tests only, confirmed by inspection — do not attempt to invent a Compose UI test
        framework for this story).
  - [x] Genuine on-device verification on the real `ocbp_fold` AVD (the same standing discipline Story
        2.19's Dev Agent Record used — uiautomator/screenshot against a real running emulator, never a
        simulated/CLI-only substitute): confirm the redesigned Jog cluster's inner-circle-load vs.
        outer-ring-nudge hit-test split behaves correctly (a tap dead-center loads; a tap near the rim
        nudges); confirm the single shared transport row appears exactly once per view state and that
        tapping Play in the "nothing ever loaded" cold state does not crash; confirm `SyncIndicator`'s
        "SYNC nnn" reading visibly changes as the tempo slider moves.
  - [x] Desktop-side manual pass for the same 3 behaviors (NFR-1 parity — both targets, not just Android).
  - [x] Disclose plainly in the Dev Agent Record if a genuine on-device/desktop pass could not be
        performed this session (Story 2.18/2.19's precedent) rather than fabricating one — do not let that
        alone block reaching `review` given the automated coverage from Tasks 1/4 above.

### Review Findings

**`patch`**

- [x] [Review][Patch] **Deck-switch affordance — tap a deck's header/now-playing card to target the shared transport at that deck** [sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerState.kt, MixerReducer.kt, MixerController.kt; composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt, MixerScreen.kt, App.kt] (resolved from Decision: single shared transport stranded loaded-but-idle decks; user decision 2026-09-02). **Resolved: applied** — `transportTargetDeckId: DeckId?` added to MixerState (user-explicit override; `null` leaves the AC-4/AC-5 automatic resolution unchanged). Resolution honors the target only while its deck is loaded, else falls through to the existing branches (stale target ignored); the reducer clears the target on `DeckStopped` and on `DeckTransportSynced` end-of-stream for that deck. New `Command.SelectTransportDeck(deckId)` handled before the deckId guard; `MixerController.onSelectTransportDeck` dispatches it. `DeckColumn` takes `isTransportTargeted` + `onSelectTransportDeck`; the deck header is now a tappable button (role Button + `selected` state + contentDescription, label in `AccentActive` when targeted). Wired through `MixerScreen` (unfolded only; folded keeps Deck 1 direct) and `App.kt`. Tests: MixerStateTest (target over PLAYING other deck; stale target ignored when unloaded), MixerReducerTest (set/retarget, clear on DeckStopped, clear on EOS), MixerControllerTest (sets state-field, no deck side effect) — `:sharedCore:jvmTest` green.
- [x] [Review][Patch] **Orphaned `statusMessage` — all engine/analysis feedback lost its only renderer** [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt] — deleting `TransportRow` removed the sole renderer for `DeckState.statusMessage`; sharedCore still writes it (MixerReducer.kt:92; Command.kt:209-250). ANALYZING / ANALYSIS_FAILED / CANNOT_PLAY / POOL_EXHAUSTED / "Next track in 8 bars" (Story 3.4 AC) / "Mix resumed" (UX-DR25) are now invisible. **Resolved: applied** — `NowPlaying` gained a `StatusMessageLine` (`meta` in `InkSecondary`, ellipsized, no-op when empty) rendering `statusMessage` verbatim in BOTH the loaded and cold-open branches; `InkSecondary` chosen over `InkDisabled` to hold UX-DR23's AA contrast floor.
- [x] [Review][Patch] **Jog semantics merge violates AC-3's "separate, un-merged nodes"** [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt] — outer `.semantics(mergeDescendants = true)` collapsed the inner "Load a track" node into the outer ring; the inner circle's `onClick` is inherited by the merged node, so TalkBack double-tap anywhere in the jog fired `onLoad()`, and the ring's phase-nudge action became unreachable by TalkBack. **Resolved: applied** — `mergeDescendants = true` dropped from the outer jog semantics so the two stops stay separate (the inner "Load a track" node keeps its own merge + `onClick`).
- [x] [Review][Patch] **AC-7 missing test for SyncIndicator's `bpm * tempo` and "--" placeholder** [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt, composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/DeckColumnSyncReadoutTest.kt] — the "SYNC nnn" calculation (`round(bpm * tempo)`) and its no-bpm `"--"` path are untested. **Resolved: applied** — extracted `internal fun syncBpmText(bpm: Float?, tempo: Float): String` and covered both branches (adjusted-BPM rounding incl. fractional, `"--"` placeholder) plus a drift-guard test against a deck with tempo below offset, in the `composeApp` desktop test source set — `:composeApp:desktopTest` green (3/3).
- [x] [Review][Patch] **Physically-impossible KDoc example in SyncIndicator** [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt] — `tempo = 1.38f` exceeded `Command.TEMPO_MAX = 1.08f` (Command.kt:206-207), so the documented "SYNC 174" walkthrough could never occur. **Resolved: applied** — example reworded to an in-range, physically-possible walkthrough (165 bpm at `tempo = 1.05f` reads "SYNC 173").
- [x] [Review][Patch] **Density-dependent inner-radius computed once in `pointerInput(Unit)`** [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt] — `innerRadiusPx = (JOG_INNER_DIAMETER / 2).toPx()` was anchored to the density captured when the pointer-input coroutine starts; after a density change (fold/unfold display switch on Fold7, desktop window moved between DPI-scaled monitors) the hit-test radius drifts from the drawn circle. **Resolved: applied** — radius now derived per-press from the live `size` (`min(width, height) / 2`) × a density-free `JOG_INNER_DIAMETER/JOG_OUTER_DIAMETER` ratio.

**`defer`**

- [x] [Review][Defer] **Schema-v1 field additions (`lastActiveDeckId`, `nowPlayingArtist`) without a SCHEMA_VERSION bump** [sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerState.kt, sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/persist/SessionSnapshot.kt] — deferred, defensible: the frozen gate is the envelope's `schemaVersion` (still enforced), and additive default-valued fields decode mutually (`encodeDefaults`/`ignoreUnknownKeys` verified). The one real consequence — a restored both-loaded session with `lastActiveDeckId = null` showing a dead transport — is subsumed into the decision finding above.
- [x] [Review][Defer] **JogNudgeButton has no `semantics { onClick }` — TalkBack cannot activate ring nudges** [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt] — deferred, pre-existing pattern: matches SpeedBumpButton/EqFader/MasterVolumeFader, already deferred under Stories 2-7/2-8 (controls are read/announced but not operable via accessibility gestures).
- [x] [Review][Defer] **MediaSessionProjection comment "No artist tag is exposed via DeckState in MVP" now stale** [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MediaSessionProjection.kt] — deferred, pre-existing: `nowPlayingArtist` landed this story but the Epic 4 projection (out of scope) still claims no artist exists and leaves the AA now-playing artist slot empty. Follow-up for an Epic 4 story.
- [x] [Review][Defer] **Folded view announces a dead "Load a track, Deck 1" action (`onLoad = {}`)** [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt] — deferred: UX-DR20 forbids a library browser in the folded view, so the action is spec-mandated dead weight; TalkBack users in the car-facing folded posture get a no-op Load. Polish for a future pass (e.g. suppress the inner-load node in folded state).

### Review Findings — Second Pass (2026-09-03, RESOLVED)

Code review run 2026-09-03 against `git show cb18fa4` (a clean, isolated commit — this story's status/
`sprint-status.yaml` were never bumped past `review` after the first round above landed). Three
parallel layers (Blind Hunter, Edge Case Hunter, Acceptance Auditor), PLUS specific investigation of
2 real, first-hand user-reported issues (deck controls not centered; controls too thin for touch).
Triaged to 1 `decision-needed` + 7 `patch` + 3 `defer` + 5 dismissed (noise: `deferred-work.md`
mojibake em-dashes — pre-existing tool/encoding artifact pattern, not this diff; new test file missing
trailing newline — trivial, zero impact; `selected` semantics inconsistency vs `ViewStateChip`/
`MixWindowChip` — cross-cutting, touches components outside this diff; Jog firing `onLoad`/nudge on
`onPress` not release — verified this matches EVERY tap-button in this file, `SpeedBumpButton`/
`JogNudgeButton` included, not a new deviation; deleted `TransportRow`'s raw transport-state-word
display — the reviewer's own confidence was "medium," and the first round's own "orphaned
statusMessage" patch deliberately scoped itself to `statusMessage` only).

**STATUS: all 8 findings below resolved and applied 2026-09-03 (session 3). User chose Option 2 for
the decision (reorder priority). Full regression sweep (`:sharedCore:jvmTest
:platformAudio:desktopTest :composeApp:desktopTest`, fresh/`--rerun-tasks`) green: 436/78/30 = 544/544,
zero failures.**

- [x] [Review][Decision] **`resolveSharedTransportDeck()`'s priority order can strand the shared
  Play/Pause/Stop on a silent, paused deck while the other deck plays audibly.** [sharedCore/src/
  commonMain/kotlin/com/ocbpautomixer/core/core/MixerState.kt:78-89, MixerReducer.kt:211-224] —
  confirmed by reading the actual resolution: step 0 checks only "is the explicit
  `transportTargetDeckId` still *loaded*" (`decks[explicitTarget]?.nowPlayingTrackId != null`) —
  NOT "playing" — before returning it, ahead of step (a)'s "exactly one deck PLAYING" check.
  `transportTargetDeckId` is only cleared on `DeckStopped`/end-of-stream (`MixerReducer.kt:217,
  223-224`), never on `DeckPaused`. Concrete scenario: tap Deck A's header (targets A) → Deck A
  plays then gets paused (still loaded, so step 0 still matches) → Deck B independently starts
  playing → the shared transport still controls paused/silent Deck A, not the audibly-playing Deck
  B. **User chose Option 2 (reorder priority): "exactly one deck PLAYING" now wins over a
  merely-loaded (paused) explicit target — the override only wins when ambiguous (zero or two
  decks PLAYING).** **Resolved: applied** — `MixerState.kt`'s `resolveSharedTransportDeck()`
  reordered so the PLAYING check runs FIRST and returns immediately whenever exactly one deck
  qualifies, before the `transportTargetDeckId` override is even consulted; the override (now
  reached only when zero or two decks are PLAYING) is otherwise unchanged — still requires the
  targeted deck to be loaded, still cleared by the reducer on stop/EOS (no `MixerReducer.kt` change
  needed — the fix is entirely within `resolveSharedTransportDeck()`'s own branch order). KDoc for
  both the function and the `transportTargetDeckId` field updated to describe the new priority and
  why (an explicit target must never outrank a deck that's actually, audibly playing). Tests:
  rewrote `` `resolveSharedTransportDeck honors transportTargetDeckId over a PLAYING deck on the
  other side` `` (which pinned the buggy behavior) into `` `resolveSharedTransportDeck lets an
  unambiguously PLAYING deck win over a transportTargetDeckId pointing elsewhere` `` (asserts the
  fix); added a new `` `resolveSharedTransportDeck honors transportTargetDeckId to disambiguate two
  loaded-but-idle decks` `` test preserving the override's actual designed purpose (both decks
  loaded, neither playing, target picks between them over a stale `lastActiveDeckId`) — the one
  scenario this exact bug-fix session confirmed was never previously covered in isolation. All
  other existing `resolveSharedTransportDeck` tests (PLAYING-wins, loaded-not-playing, three-way
  fallback, cold-boot, stale-unloaded-target) re-verified unaffected by the reorder — `MixerStateTest`
  10/10 green.

- [x] [Review][Patch] **User-reported issue #1 — EQ fader row and speed-bump row render left-aligned,
  not centered, contradicting the mockup.** [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/
  DeckColumn.kt:132-138 (outer `Column`, no `horizontalAlignment`), :318-319 (`EqFaderRow`, plain
  `Row`, no `fillMaxWidth`/centering), :512-513 (`SpeedBumpRow`, same gap)] — confirmed independently
  by all 3 review layers AND by the user's own first-hand report. `mixer-unfolded.html:50`:
  `.deck-body{align-items:center}` is the shared wrapper for `.eq`/`.tempo`/`.jog-cluster` alike;
  `mixer-folded.html:37` has the identical rule. Only `JogCluster` (`DeckColumn.kt:771-776`, new in
  this exact commit) actually applies `Modifier.fillMaxWidth()` +
  `Arrangement.spacedBy(UiSpacing.S4, Alignment.CenterHorizontally)` — proving the correct pattern
  was known and used for the one brand-new cluster, but not carried to the two pre-existing ones
  sharing the same parent. **Fix:** apply the identical `fillMaxWidth()` +
  `Arrangement.spacedBy(gap, Alignment.CenterHorizontally)` pattern to `EqFaderRow`'s and
  `SpeedBumpRow`'s own `Row` modifiers. **Resolved: applied** — both `Row`s now carry
  `Modifier.fillMaxWidth()` + `Arrangement.spacedBy(<their own gap>, Alignment.CenterHorizontally)`,
  matching `JogCluster`'s existing pattern exactly; both functions' KDoc updated to note the fix.

- [x] [Review][Patch] **User-reported issue #2 — EQ fader (12dp wide) and tempo slider (8dp tall)
  touch targets are far below this project's own ≥48dp floor, and narrower than the mockup itself.**
  [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt:372-376 (`EqFader`'s
  pointerInput Box, `.width(12.dp).height(120.dp)`), :469-472 (`TempoSlider`'s pointerInput Box,
  `.fillMaxWidth().height(8.dp)`)] — confirmed independently by all 3 review layers AND the user's
  own first-hand report. `DESIGN.md:137,172`: "Folded... controls stay ≥48dp... always
  finger-pressable (FR-2.1)" / Do: "≥48dp touch targets on the folded view" — this codebase has NO
  fold-aware sizing (Dev Notes' own "one size for both view states" precedent), so this floor
  unavoidably applies to both. Mockup ground truth: `mixer-unfolded.html:54`:
  `.fader-track-wrap{width:22px}` — the unfolded mockup's own fader is 22px, not the shipped 12dp
  (`mixer-folded.html:50`'s `width:12px` is the FOLDED spec — the shipped constant matches folded,
  not unfolded, purely because there's no fold-aware sizing). **Fix (verified against this file's own
  established `SpeedBumpButton` "48dp invisible touch zone around a smaller visual" pattern):** wrap
  `EqFader`'s pointerInput/gesture Box in an outer `Modifier.width(48.dp).height(120.dp)` touch zone
  (height already exceeds 48dp; only width is the problem) containing a narrower, WIDENED-to-22.dp
  (matching the unfolded mockup exactly, directly addressing "too slim") visual track box, centered
  within it — the drag-value math already keys off this Box's `heightPx` (unchanged) so only the
  width changes. Wrap `TempoSlider`'s pointerInput Box similarly: outer
  `Modifier.fillMaxWidth().height(48.dp)` touch zone containing the existing thin 8dp visual track
  Box centered within it — the drag-value math keys off `widthPx` (unchanged) so only the height
  changes. One shared value, not fold-aware, per this file's established precedent. **Resolved:
  applied** — `EqFader` restructured: outer 48dp×120dp `Box` now owns `pointerInput`/`onSizeChanged`/
  `semantics` (identical gesture logic, untouched), containing an inner 22dp×120dp visual track
  `Box` (background/automation-glow border), containing the unchanged fill-indicator `Box`.
  `TempoSlider` restructured identically: outer `fillMaxWidth().height(48.dp)` `Box` owns
  `pointerInput`/`onSizeChanged`/`semantics`, containing the original unchanged 8dp-tall visual
  track/thumb `Row`. Both KDocs updated. Verified against `FaderTapToSetTest.kt`'s existing 7 gesture
  tests (all Y/X-position-based, none width/height-of-outer-box-dependent) — all green, confirming
  no regression: `eqFader_tapUnderSlop_setsAbsolutePosition`, `eqFader_dragPastSlop_...`,
  `tempoSlider_tapUnderSlop_deliversNoValue` all pass unchanged.

- [x] [Review][Patch] **The Jog's new "Load" inner-circle hit-zone (30dp) undoes a PREVIOUSLY
  review-hardened 48dp floor — a genuine regression, independently git-history-verified.**
  [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt:86 (`JOG_INNER_DIAMETER =
  30.dp`), :648-651 (hit-test against that same 30dp radius)] — `git log -S "heightIn(min = 48.dp)"
  -- DeckColumn.kt` shows exactly 2 commits ever touched that string: the original introduction, and
  `cb18fa4` itself (this story). `git show cb18fa4` confirms `cb18fa4` DELETED it: the old
  `TransportRow`'s "Load" `TextButton` carried `Modifier.heightIn(min = 48.dp)` with an explicit,
  named prior-review comment — *"review, code review 2026-08-15: explicit heightIn(min = 48.dp) -
  Material 2's default Button/TextButton min height is 36dp, not the ≥48dp UX-DR20/FR-2.1 folded-view
  floor this row must satisfy (the Jog placeholder already did this correctly; these did not)."* —
  and this story's redesign replaced that entire button with the Jog's new 30dp inner-circle zone,
  losing the floor entirely. Directly the same class of problem as the user's touch-target complaint
  above, just for a different control. **Fix:** decouple the hit-test radius from the visual
  inner-circle radius — keep `JOG_INNER_DIAMETER` (30dp) for the drawn circle, but hit-test against a
  separate ≥48dp-diameter (24dp radius) zone, matching the same "bigger invisible touch zone around a
  smaller visual" pattern used for `SpeedBumpButton` and (per the patch above) `EqFader`/
  `TempoSlider`. **Resolved: applied** — new named constant `JOG_LOAD_HIT_DIAMETER = 48.dp` (KDoc
  cites the exact deleted 48dp floor this restores), computed via the same density-free-ratio
  technique the existing density patch already established (`loadHitRatio =
  JOG_LOAD_HIT_DIAMETER.value / JOG_OUTER_DIAMETER.value`); the `onPress` hit-test now compares
  against `loadHitRadiusPx` (24dp-equivalent) instead of the old 30dp-derived radius. The DRAWN
  circle (`JOG_INNER_DIAMETER`, its `Modifier.border`/semantics Box) is completely untouched — only
  the raw-touch routing threshold in the outer `Jog`'s `pointerInput` moved. `Jog`'s own class KDoc
  updated to reference `JOG_LOAD_HIT_DIAMETER` instead of the now-imprecise `JOG_INNER_DIAMETER`.

- [x] [Review][Patch] **`DeckHeader`'s clickable row likely swallows `SyncIndicator`'s own
  independent accessibility stop — the same bug class this exact commit explicitly diagnosed and
  fixed for the Jog a few dozen lines away.** [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/
  DeckColumn.kt:169-198] — `DeckHeader`'s `Row` becomes `.clickable { onSelect() }` whenever
  `onSelect != null` (true for both decks in the only real/unfolded usage); Compose's `clickable()`
  causes automatic semantics-merging of descendants by default, so `SyncIndicator`'s own
  independently-set `contentDescription` (documented in ITS OWN KDoc as "machine-verifiable via
  uiautomator dump" — `DeckColumn.kt:218-219`) is at risk of being absorbed into `DeckHeader`'s single
  combined announcement instead of remaining its own reachable stop. This is the EXACT failure mode
  this same commit's own comment on the Jog fix names: *"mergeDescendants removed here so the inner
  'Load a track' button is NOT swallowed... TalkBack could only ever discover ONE control in the
  cluster"* (`DeckColumn.kt:683-686`). Not empirically confirmed on-device (no accessibility scanner
  run this session), but strongly evidenced by direct pattern-match to a bug this same commit already
  named and fixed once. **Fix:** apply the same un-merging technique already used for the Jog/inner-
  load-circle pair to `DeckHeader`/`SyncIndicator`. **Resolved: applied** — `Modifier.clickable`
  removed entirely from `DeckHeader` (it always merges descendants internally with no opt-out, unlike
  a manual `semantics{}` block) and replaced with the same technique `Jog`'s outer ring/`TempoSlider`/
  `SpeedBumpButton` already use: a manual `pointerInput { detectTapGestures(onTap = { select() }) }`
  for the raw tap, plus a plain (non-merging) `semantics { role; selected; contentDescription;
  onClick(...) { select(); true } }` block for TalkBack activation — `SyncIndicator`'s own nested
  `contentDescription` now stays a separate, independently-reachable node. KDoc updated to explain
  why `clickable` is deliberately avoided here.

- [x] [Review][Patch] **`DeckHeader`'s clickable row has no ≥48dp height floor**, unlike this file's
  own established convention (`SpeedBumpButton`/`JogNudgeButton`/`Jog` inner circle all explicitly
  size to ≥48dp touch targets). [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/
  DeckColumn.kt:170-183] — the deck-switch tap target could be as short as one line of text
  (~24-34dp). **Fix:** add `Modifier.heightIn(min = 48.dp)` to the clickable `Row`'s modifier.
  **Resolved: applied** — `Modifier.heightIn(min = 48.dp)` added to `DeckHeader`'s selectable
  modifier chain (new `androidx.compose.foundation.layout.heightIn` import added); the non-selectable
  (`onSelect == null`, folded/inert) branch is intentionally left unchanged since there's nothing
  tappable there to size.

- [x] [Review][Patch] **`App.kt`'s `MixerScreen(...)` call has regressed indentation** — the entire
  argument list sits at the same column (24 spaces) as the `MixerScreen(` call token itself, rather
  than one level deeper, from wrapping the branch in `{ }` and inserting a new `val
  sharedTransportDeckId = ...` line ahead of the pre-existing call without re-indenting it.
  [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt:366-424] Trivial formatting fix.
  **Resolved: applied** — every argument line (and the nested `onLoadDeck1`/`onLoadDeck2` lambda
  bodies) re-indented one level deeper than the `MixerScreen(` call token, verified precisely via a
  leading-whitespace-count script (not eyeballed) before and after; the closing `)` correctly stays
  aligned with `MixerScreen(`'s own column, matching this file's own `ReGrantBanner(...)` convention.

- [x] [Review][Patch] **`MixerReducer.deckIdOrNull()`'s new `is Command.SelectTransportDeck ->
  deckId` arm is permanently unreachable dead code** (the earlier explicit `if (command is
  Command.SelectTransportDeck) return state.copy(...)` guard in `reduce()` already intercepts every
  instance before `deckIdOrNull()` is ever called for it), and — unlike the pre-existing analogous
  `is Command.SessionRestored -> deck` arm elsewhere in the same file, which carries an explicit `//
  unreachable — intercepted by the early return above; kept for exhaustiveness.` comment — this new
  arm has no such comment, misleading a future reader auditing "which commands are deck-scoped" via
  this function. [sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerReducer.kt] Fix:
  add the same "unreachable, kept for exhaustiveness" comment for consistency. **Resolved: applied**
  — `is Command.SelectTransportDeck -> deckId` in `deckIdOrNull()` now carries the identical
  `// unreachable — intercepted by the early return above; kept for exhaustiveness.` comment used
  elsewhere in this file.

- [x] [Review][Defer] **EQ fader inter-band gap (`UiSpacing.S1` = 4dp) undershoots the mockup's own
  spacing** (`mixer-unfolded.html:52`: `.eq{gap:20px}`; `mixer-folded.html:48`: `gap:28px`) — deferred:
  fixing this properly requires the broader fold-aware-sizing architectural decision this codebase's
  Dev Notes explicitly scope out ("one size for both view states"); the primary complaint (individual
  control width) is addressed by the touch-target patch above, gap spacing is a smaller, lower-
  priority follow-up. [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt]
- [x] [Review][Defer] **`SharedTransportRow`'s centering `Arrangement` has no visible effect at the
  unfolded call site** (`MixerScreen.kt:184-189` passes no `modifier`, so the row is wrap-content-
  sized there with nothing to center within — only the folded call site at `MixerScreen.kt:265`
  passes `Modifier.fillMaxWidth()`, where the centering actually does something) — dead/ineffective
  code, no visible defect, cosmetic-only. [composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/
  MixerScreen.kt]
- [x] [Review][Defer] **Two documentation-clarity nits**: `resolveSharedTransportDeck()`'s KDoc
  contains a garbled sentence ("`[Command.DeckPlaying]`/`[Command.DeckTrackLoaded]` never sees the
  *keys* of `[MixerState.decks]`..." — commands don't "see" keys; unclear as written), and
  `SyncIndicator`'s reworded KDoc example states both the new "173" and old "174" numbers back-to-back
  with no explanation which is current — low-value prose polish. [sharedCore/src/commonMain/kotlin/
  com/ocbpautomixer/core/core/MixerState.kt; composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/
  DeckColumn.kt]

## Dev Notes

### Per-file breakdown — current state / what this story changes / what must be preserved

**`composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` (UPDATE — the primary file, 566
lines at baseline)**
- *Current state:* `DeckColumn` renders `SyncIndicator → EqFaderRow → TempoSlider → SpeedBumpRow →
  ProgressLine → Jog → (if isLive) TransportRow else placeholder-text`. `Jog` (lines ~402-458) is one
  64dp bordered circle, tap/tap-and-hold nudge only, no inner circle, no flanking buttons.
  `TransportRow`/`TransportButton` (lines ~460-566) render a "Load" `TextButton` plus, once a track is
  loaded, Play/Pause/Stop/Skip. `SpeedBumpButton` (lines ~322-351) is the 48dp-touch/40dp-visual pattern
  this story's nudge buttons must copy. No visible "DECK 1"/"DECK 2" label exists anywhere (only inside
  contentDescriptions). `SyncIndicator` shows the raw `DeckState.bpm`, unrounded-by-tempo.
- *What this story changes:* new `DeckHeader` (deck-id + `SyncIndicator`), new `NowPlaying` block,
  `SyncIndicator`'s formula (now `bpm * tempo`), `Jog`'s complete redesign (concentric circles + hit-test
  split), a new `JogNudgeButton` + `JogCluster`, and removal of `TransportRow`/`TransportButton`/the old
  Load `TextButton` (relocating `TransportButton` to `MixerScreen.kt`).
- *What must be preserved:* `EqFaderRow`/`EqFader`, `TempoSlider`, `SpeedBumpRow`/`SpeedBumpButton`, and
  `ProgressLine` are **untouched** — do not "improve" or restyle them while in here. The Jog's outer-ring
  nudge behavior itself (direction-by-half, `JOG_TAP_DELTA`/`JOG_HOLD_INITIAL_DELAY_MS`/
  `JOG_HOLD_REPEAT_INTERVAL_MS`) is unchanged, only re-scoped to exclude the new inner circle's radius.
  `isLive`'s existing "not wired to live audio yet" placeholder text stays verbatim, just now gating the
  whole body instead of only the transport slot.

**`composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt` (UPDATE, 318 lines at
baseline)**
- *Current state:* Unfolded bottom bar `Row` (lines ~155-166) declares
  `MasterVolumeFader → Crossfader → MixWindowButtons`, deliberately in that order to satisfy UX-DR23's
  focus-order text (an explicit code comment says so — do not reorder those three). Folded branch
  (lines ~178-240) wraps a single `DeckColumn` filling the whole frame inside a swipe-gesture-detecting
  `Box`, with a conditionally-revealed `Crossfader` overlay.
- *What this story changes:* adds `SharedTransportRow`/`TransportButton` (new/relocated), adds it as a
  4th item in the unfolded bottom bar (after `MixWindowButtons`), and restructures the folded branch's
  `Box` content from "just `DeckColumn`" into "`Column` of `DeckColumn` + `SharedTransportRow`" while
  leaving the swipe/reveal gesture wiring on the outer `Box` untouched. Removes 4 dead params
  (`onPlayPauseDeck2`/`onStopDeck2`/`onSkipDeck1`/`onSkipDeck2`), adds 4 new ones
  (`sharedTransportState`/`onSharedPlayPause`/`onSharedStop`/`onSkip`).
- *What must be preserved:* the swipe-up-recall gesture (`SwipeUpRevealThresholdPx`,
  `SwipeUpOriginBottomFraction`, `crossfaderRevealed`/`CrossfaderFoldedAutoHideDelayMs`) is untouched —
  it must still measure/trigger against the WHOLE folded frame, which is why the transport row goes
  **inside** the same outer `Box` (as a sibling under a new inner `Column`), not outside it.
  `MasterVolumeFader`-then-`Crossfader`'s declared order is untouched. `ViewStateToggle`/`MixWindowButtons`
  are untouched.

**`composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` (UPDATE, small)**
- *Current state:* `onTrackTap(track: LibraryTrack)` (lines ~146-168) calls
  `mixerController.onTrackTap(loadTargetDeck, track.id, track.title, source)` — 4 args, no artist. The
  `MixerScreen(...)` call site (lines ~355-409) wires `onSkipDeck1 = mixerController::onSkip` and
  `onSkipDeck2 = mixerController::onSkip` (literally identical dispatches, duplicated only because
  `DeckColumn` used to need its own copy per deck) and `onPlayPauseDeck2`/`onStopDeck2` (each deck's own
  direct dispatch).
- *What this story changes:* `onTrackTap` passes `track.artist` as the new 5th arg. The `MixerScreen(...)`
  call site gains `sharedTransportState`/`onSharedPlayPause`/`onSharedStop` (all three derived from the
  new `mixerState.resolveSharedTransportDeck()`) and a single `onSkip`, and drops the 4 dead wiring lines
  named above.
- *What must be preserved:* `onPlayPauseDeck1`/`onStopDeck1`'s wiring (`mixerController.onPlayPause(DeckId.DECK_1)`/
  `onStop(DeckId.DECK_1)`) is untouched — still needed for the folded branch. `onLoadDeck1`/`onLoadDeck2`
  wiring (navigate to Library, targeting the tapped deck) is untouched — still consumed by `DeckColumn`'s
  `onLoad`, now via the Jog's inner circle instead of the deleted Load button.

**`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerState.kt` (UPDATE)**
- *Current state:* `data class MixerState(decks, crossfader, masterVolume, mixWindowBars, autoDjEngaged)`
  — no `lastActiveDeckId`, no derived-query functions in this file.
- *What this story changes:* adds `lastActiveDeckId: DeckId? = null` and the new
  `resolveSharedTransportDeck()` extension function.
- *What must be preserved:* every other field's default and semantics are untouched.
  `@Serializable` compatibility: this is a purely additive, default-valued field — see the dedicated note
  below on why this does not violate Story 3.7's "frozen schema" contract.

**`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/DeckState.kt` (UPDATE)**
- *Current state:* no `nowPlayingArtist` field; `nowPlayingTitle`'s three writers/clearers are
  `DeckTrackLoaded` (write), `DeckStopped` (clear), and end-of-stream `DeckTransportSynced` (clear).
- *What this story changes:* adds `nowPlayingArtist: String? = null`, given the exact same three-writer
  lifecycle as `nowPlayingTitle`.
- *What must be preserved:* every other field (`bpm`, `beatGrid`, `positionFrames`, etc.) and their own
  independent clear-on-stop/EOS semantics are untouched.

**`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt` (UPDATE)**
- *Current state:* `data class DeckTrackLoaded(val deckId: DeckId, val trackId: Long, val title: String)`
  — 3 params, no artist.
- *What this story changes:* adds a 4th, trailing, default-valued `artist: String? = null` param.
- *What must be preserved:* every other `Command` variant, and `DeckTrackLoaded`'s own existing 3 params'
  meaning, are untouched. Do not reorder the existing 3 params.

**`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerReducer.kt` (UPDATE)**
- *Current state:* exhaustive `when (command)` over every `Command` variant computing `updatedDeck`, then
  one `return state.copy(decks = state.decks + (deckId to updatedDeck))` at the very end (line ~187). The
  global (deck-less) commands (`MasterVolumeChanged`/`CrossfaderChanged`/`MixWindowChanged`/
  `AutoDjEngagedChanged`/`SessionRestored`) early-return before the deck-scoped `when` even runs.
- *What this story changes:* the `DeckTrackLoaded` branch gains `nowPlayingArtist = command.artist`; the
  `DeckStopped` branch and the EOS arm of `DeckTransportSynced` both gain `nowPlayingArtist = null`. The
  final `return` becomes command-aware for `lastActiveDeckId` (see the exact shape below). `SessionRestored`
  needs **no** change — it already replaces the whole state wholesale (`return command.mixerState`), so
  the restored snapshot's own `lastActiveDeckId` (now part of `MixerState`) flows through automatically.
- *What must be preserved:* every existing branch's own field-writes are untouched; the exhaustive-`when`
  discipline (a forgotten `Command` variant is a compile error) is untouched — do not add a `else ->` arm.

  Exact shape for the final `return` (replacing the current single line):
  ```kotlin
  val updatedState = state.copy(decks = state.decks + (deckId to updatedDeck))
  return when (command) {
      is Command.DeckPlaying, is Command.DeckTrackLoaded -> updatedState.copy(lastActiveDeckId = deckId)
      else -> updatedState
  }
  ```

**`sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` (UPDATE)**
- *Current state:* `onTrackTap(deckId, trackId, title, source)` (line ~570) dispatches
  `Command.DeckTrackLoaded(deckId, trackId, title)` (line ~620) with no artist. Two OTHER call sites
  construct `Command.DeckTrackLoaded` directly, bypassing `onTrackTap` entirely:
  `reconnectRestoredDecks` (line ~484, `track: LibraryTrack` from `libraryRepository.getById(trackId)`
  already in scope) and `armCommittedTransition` (line ~1072, `outcome.track: LibraryTrack` already in
  scope). `onForceTrack`'s no-playing-deck fallback (line ~917) calls `onTrackTap(deckId, track.id,
  track.title, source)`. `onPlayPause` (line ~704) unconditionally dispatches `Command.DeckPlaying(deckId)`
  in its "not currently playing" branch, regardless of whether `deck.play()` actually started anything.
  `determinePlayingDeck()` (line ~1376, used only by `onSkip`) is untouched by this story.
- *What this story changes:* `onTrackTap` gains an `artist: String?` parameter, threaded into its
  dispatch. All 3 other call sites listed above pass their already-in-scope `track.artist`/
  `outcome.track.artist`. `onPlayPause`'s "not currently playing" branch gains the AC-6 guard (exact diff
  below).
- *What must be preserved:* `determinePlayingDeck()`/`onSkip()` are completely untouched — this story must
  not alter Skip's signature or behavior in any way (AC-5's explicit boundary). Every other method
  (`onStop`, `onEqChanged`, `onTempoChanged`, `onSpeedBump`, `onJogNudge`, `onForceTrack`'s
  playing-deck-exists branch, `armCommittedTransition`'s tempo-lock/envelope logic) is untouched.

  Exact `onPlayPause` guard (AC-6):
  ```kotlin
  } else {
      audioEnginePort.setDecodedSourcePaused(deckId, false)
      deck.play()
      // AC-6 (Story 2.20): deck.play() is a safe no-op when nothing is loaded (decoder == null) —
      // only project PLAYING onto MixerState when it actually happened, so the new, unconditionally-
      // visible shared transport row can never show a deck as "playing" while nothing plays.
      if (deck.transportState == DeckTransportState.PLAYING) {
          store.dispatch(Command.DeckPlaying(deckId))
      }
  }
  ```
  This is provably safe against every existing test: every current `onPlayPause`-exercising test in
  `MixerControllerTest.kt` calls `onTrackTap` (which loads a real track) first, so `deck.play()` always
  succeeds there and `Command.DeckPlaying` still dispatches exactly as before — zero behavior change on
  any tested path; the guard only changes the previously-unreachable "nothing loaded" case.

### Cross-cutting decisions (apply across multiple files above)

- **Why adding `lastActiveDeckId`/`nowPlayingArtist` does not break Story 3.7's "frozen schema" contract.**
  `SessionSerializer`'s `Json` is configured `ignoreUnknownKeys = true, encodeDefaults = true`; the
  "frozen" guarantee Story 3.7 built is `SessionSnapshot.schemaVersion` gating (an unknown envelope
  version throws) — it was never a promise that `MixerState`/`DeckState` can never gain a new,
  default-valued field. A restored session serialized before this story simply decodes the new fields at
  their defaults (`null`); `SCHEMA_VERSION` stays `1`. Do not bump it for this story.
- **Why `MediaSessionProjection.kt`'s `artist = ""` stub is NOT touched here.** It is not one of this
  story's authorized files (Android Auto projection, Epic 4, already `done`). This story wires
  `nowPlayingArtist` into `DeckState` for the mixer's own NowPlaying block only; feeding it into the AA
  projection too is a natural, low-risk follow-on but is out of this story's scope — leave the existing
  `// No artist tag exposed by DeckState in MVP.` comment as a now-slightly-stale-but-harmless note rather
  than editing a file outside this story's authorized set.
- **Why `isLive` now gates `DeckColumn`'s entire body, not just the old transport slot.** Zero production
  call sites pass `isLive = false` today (both decks have been live since Story 2.10) — this is a
  zero-risk simplification, not a functional regression for any real user.
- **Why Jog/EQ/Tempo/Progress/nudge-buttons use one fixed size for both view states.** The mockups show
  slightly larger folded-view dimensions (e.g. a 96dp/48dp folded Jog vs. 64dp/30dp unfolded), but this
  codebase has never implemented fold-aware control sizing anywhere (`EqFader`, `TempoSlider`,
  `ProgressLine`, and the pre-existing `Jog` all already render identically regardless of fold state,
  established since Stories 2.6-2.9) — this story does not introduce fold-aware sizing as a side effect of
  an unrelated redesign.
- **Why Play/Skip/Stop's order is Play/Pause → Skip → Stop, not the old TransportRow's Play/Pause → Stop
  → Skip.** The mockup's literal button order (`PLAY, PAUSE, SKIP, STOP`, collapsing the static
  always-both-visible mockup buttons into the real toggling Play/Pause control every other part of this
  codebase already uses) is followed here as a deliberate correction, since mockup fidelity is this
  story's whole point.
- **Why the dashed-ring/hit-test-by-distance techniques need no new Gradle dependency.**
  `Modifier.drawBehind`, `androidx.compose.ui.graphics.drawscope.Stroke`, and
  `androidx.compose.ui.graphics.PathEffect.dashPathEffect` are standard Compose Foundation/Graphics APIs
  already on this project's existing Compose Multiplatform 1.11.1 classpath — new-to-this-codebase
  (nothing here has drawn a dashed stroke or done offset-to-center distance hit-testing before) but not
  new-to-the-framework. Same for computing Euclidean distance from a `PointerInputScope.onPress` offset to
  the box's own center (`Offset` arithmetic + `getDistance()`) — standard `androidx.compose.ui.geometry`.
- **Accessibility floor (UX-DR23) still applies, transport is now ONE element, not two.** Focus order
  stays "Deck 1 → Deck 2 → master → crossfader → transport" — with exactly one transport stop now instead
  of two duplicated ones. TalkBack labels still need role + state (including "automation engaged" where
  relevant, unaffected by this story) on every control; the Jog's new inner/outer split specifically needs
  two independently-reachable, correctly-labeled stops (AC-3), not one merged announcement.
- **Exact Jog hit-test sketch** (for `pointerInput`'s `onPress` lambda; `size` is already available inside
  `PointerInputScope`, as the existing pre-story `Jog` already relies on for `offset.x < size.width / 2f`):
  ```kotlin
  val center = Offset(size.width / 2f, size.height / 2f)
  if ((offset - center).getDistance() <= innerRadiusPx) {
      onLoad()
  } else {
      val slower = offset.x < size.width / 2f
      // ... existing nudge + hold-repeat logic, unchanged ...
  }
  ```

### Previous story intelligence

- **Story 2.19** (`2-19-real-eq-dsp.md`, most recently completed Epic 2 story) is the direct precedent for
  this story's verification discipline: a FRESH, cache-free `:sharedCore:jvmTest` run (never trust a
  stale/incremental result), a real on-device pass against a genuinely running `ocbp_fold` AVD via
  uiautomator (not a simulated/CLI-only substitute), and an honest Dev Agent Record disclosure if a
  human-verification step could not be performed this session rather than fabricating one. It also
  demonstrates this project's code-review bug classes worth watching for in a UI-gesture-heavy story like
  this one: Story 2.7's own code review (referenced repeatedly across this codebase, including inside
  `EqFader`'s and `TempoSlider`'s own KDoc) found and fixed a real "tap-to-jump" bug where a drag gesture's
  `onDragStart` snapped a control's value to the raw touch-down position instead of moving relative to the
  current value — the `rememberUpdatedState` + relative-delta pattern this story's `Jog`/`JogNudgeButton`
  should continue to respect (though the Jog's own gesture is tap/tap-and-hold, not drag, this story's
  concentric-circle hit-test is a NEW kind of gesture-region-boundary bug class worth equal care: get the
  inner/outer routing boundary exactly right, and test it, rather than assume it "must be fine").
- **Story 2.18** (`2-18-master-volume-and-crossfader-audio-wiring.md`) established the "compute once,
  publish precomputed values" control-thread discipline for anything crossing into the render graph — not
  directly relevant here (this story is `composeApp` + a small `sharedCore` state field, no render-graph
  changes at all), but worth knowing this story's small `MixerController.onPlayPause` guard sits entirely
  on the CONTROL side (dispatch gating), never touches `RenderSnapshot`/the audio callback.

### Project Structure Notes

- Touches `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/`: `DeckColumn.kt`, `MixerScreen.kt`,
  `App.kt` (all three UPDATE, no new composeApp files). Touches `sharedCore`: `commonMain/core/MixerState.kt`,
  `DeckState.kt`, `Command.kt`, `MixerReducer.kt` (all UPDATE); `jvmAndAndroidMain/core/MixerController.kt`
  (UPDATE); `jvmTest/core/MixerStateTest.kt`, `MixerReducerTest.kt`, `MixerControllerTest.kt` (all UPDATE,
  no new test files — `MixerStateTest.kt` already exists, do not recreate it). No `platformAudio` changes,
  no SQL schema changes, no new Gradle dependencies. Matches AD-18's module layering exactly — this is a
  `composeApp` + `sharedCore` story with zero `platformAudio` touch, the narrowest blast radius of the
  2026-09-01 batch alongside 2-21/2-22.
- No UX-doc edits (`DESIGN.md`/`EXPERIENCE.md`/`epics.md`'s UX-DR list already describe this design
  correctly per the sprint-change-proposal's own explicit validation — see Context section above).

### References

- [Source: `_bmad-output/planning-artifacts/sprint-change-proposal-2026-09-01.md`] §1 (Issue Summary items
  1, 2, 3, 5), §2 (Impact/Technical impact), §4.1 (this story's full original scope draft, including the
  Jog/load redesign and active-deck-resolution design already walked through interactively with the
  project owner), §5 (Implementation Handoff, batch ordering).
- [Source: `_bmad-output/planning-artifacts/ux-designs/ux-OCBP Auto Mixer-2026-08-13/mockups/mixer-unfolded.html`,
  `mixer-folded.html`] — the authoritative visual reference: `.deck-header`/`.now-playing`/`.jog-row`/
  `.jog`/`.jog-inner`/`.nudge-btn`/`.bottom-bar .transport` markup and literal pixel values (64px/30px jog,
  12px transport gap, "SYNC 174" header text) this story implements.
- [Source: `_bmad-output/planning-artifacts/ux-designs/ux-OCBP Auto Mixer-2026-08-13/DESIGN.md`] — `jog`,
  `speed-bump`, `transport-button`, `sync-indicator` component tokens; confirmed no `now-playing` token
  exists (this story's title-text-style choice is grounded in `LibraryScreen.kt`'s own established
  precedent instead, not a new DESIGN.md token).
- [Source: `_bmad-output/planning-artifacts/ux-designs/ux-OCBP Auto Mixer-2026-08-13/EXPERIENCE.md`] —
  Voice & Tone table ("Pick a track to start the set."), Accessibility Floor (focus order, TalkBack
  role+state), State Patterns ("Cold open, no session... no one-tap 'mix everything'").
- [Source: `epics.md`] UX-DR6 (deck-column), UX-DR11 (jog), UX-DR12 (progress-line), UX-DR13
  (sync-indicator), UX-DR16 (transport-button) — confirmed already correctly describing this design; no
  edits needed.
- [Source: `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt`] — full read at baseline
  (566 lines); `DeckColumn`, `SyncIndicator`, `EqFaderRow`/`EqFader`, `TempoSlider`, `SpeedBumpRow`/
  `SpeedBumpButton`, `ProgressLine`, `Jog`, `TransportRow`/`TransportButton`.
- [Source: `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt`] — full read at baseline
  (318 lines); the unfolded bottom bar's documented focus-order-driven declaration order, and the folded
  branch's swipe-gesture/crossfader-reveal wiring.
- [Source: `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt`] — full read at baseline (659
  lines); `onTrackTap`, the `MixerScreen(...)` call site's per-deck wiring.
- [Source: `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/ui/UiTokens.kt`] — confirmed `UiType`'s
  exactly 3 roles (`Display`/`ControlLabel`/`Meta`), none matching a title-weight text; confirmed
  `UiSpacing.S3`/`S4` = 12dp/16dp.
- [Source: `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/LibraryScreen.kt`] — `LibraryRow`'s
  `MaterialTheme.typography.body1` title-text precedent and `LibraryTrack.metaLabel()`'s graceful
  degradation pattern, both directly reused by this story's `NowPlaying` block.
- [Source: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerState.kt`,
  `DeckState.kt`, `Command.kt`, `MixerReducer.kt`, `DeckId.kt`] — full reads at baseline; confirmed every
  `DeckState(...)`/`Command.DeckTrackLoaded(...)` call site in the whole repo uses named or
  fewer-than-new-param-count positional arguments (safe additive fields).
- [Source: `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`] —
  `onTrackTap` (~line 570), `onPlayPause` (~line 704), `onStop` (~line 727), `onSkip`/
  `determinePlayingDeck` (~lines 875, 1376), `reconnectRestoredDecks` (~line 449),
  `armCommittedTransition` (~line 1063), `onForceTrack` (~line 900) — all read in full.
- [Source: `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/audio/Deck.kt`] — full read;
  confirmed `play()`/`pause()`/`stop()` are all already safe no-ops on an empty/unloaded deck at the `Deck`
  level, isolating this story's fix to `MixerController.onPlayPause`'s own unconditional dispatch.
- [Source: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MediaSessionProjection.kt`] —
  confirmed the `val artist = "" // No artist tag exposed by DeckState in MVP.` gap this story closes for
  the mixer's own UI (not for the AA projection, out of scope here).
- [Source: `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/LibraryRepository.kt`] —
  `LibraryTrack.artist: String?` confirmed present and already flowing to every call site this story
  threads it from.
- [Source: `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerStateTest.kt`,
  `MixerReducerTest.kt`, `MixerControllerTest.kt`] — full/targeted reads confirming existing test
  conventions (`assertFloatEquals` helper, `TwoDeckFixture`, exhaustive-per-`Command` coverage discipline)
  and confirming no existing test calls `onPlayPause` before loading a track on the same deck.
- [Source: `_bmad-output/implementation-artifacts/2-19-real-eq-dsp.md`] — previous-story intelligence
  (verification discipline, tap-to-jump bug-class precedent) cited above.
- [Source: `_bmad-output/implementation-artifacts/2-22-desktop-window-sizing-parity.md`] — frontmatter and
  "Context (why this story exists — not in epics.md)" section format this story's own front matter and
  Context section copy exactly.
- [Source: `_bmad-output/implementation-artifacts/sprint-status.yaml`] — confirmed this story's key
  (`2-20-deck-layout-mockup-fidelity-sync-bpm-unified-transport`) is currently `backlog`; this file is NOT
  modified by this story (handled centrally after story creation).

## Change Log

- 2026-09-02 — Dev (github-copilot/claude-sonnet-5): Story 2.20 implemented and verified. All 4 tasks
  complete, all 7 ACs satisfied. Deck layout now matches the mockup end-to-end: a visible `DECK 1`/`DECK 2`
  header beside the sync indicator, a new NowPlaying block (title + graceful "artist · bpm" meta + cold-open
  copy), `SyncIndicator` now shows the tempo-adjusted `SYNC nnn` reading, the Jog cluster is a genuine
  concentric dashed-outer/solid-inner pair with flanking `−`/`+` nudge buttons and inner-circle-load vs.
  outer-ring-nudge hit-test routing, and exactly one shared Play/Pause/Skip/Stop transport replaces the old
  per-deck duplicated set (with a new `MixerState.resolveSharedTransportDeck()` active-deck resolution,
  4 branches, all independently unit-tested). New `DeckState.nowPlayingArtist`/`Command.DeckTrackLoaded.artist`
  threaded end-to-end through all 3 production dispatch sites (manual load, session restore, auto-DJ
  commit). Found and fixed a genuine pre-existing gap while implementing AC-6: `MixerController.onPlayPause`
  was unconditionally dispatching `DeckPlaying` even when nothing actually started playing — newly
  reachable once the transport became unconditionally visible — now guarded. Found and fixed one pre-existing
  test fragility this guard exposed (a fast-EOS timing dependency in an existing test, root-caused against
  an identical prior incident already documented elsewhere in the same file, fixed with that same
  established backpressure pattern — not a production-code compromise). 9 new sharedCore tests; full
  regression 414/414 across `sharedCore`, plus green `composeApp:desktopTest`/`compileKotlinDesktop`/
  `assembleDebug` (Android). Genuine on-device verification on the real `ocbp_fold` AVD independently proved
  every AC via real touch input (not simulated): the Jog hit-test split, the live SYNC-changes-with-tempo
  formula (exact numeric match), exactly-one shared transport row, and both branches of the active-deck
  resolution algorithm, including a real cross-deck Play resolution after the first deck was stopped — zero
  crashes throughout. A genuine desktop visual pass (real screenshots of a live window) found Unfolded
  view's jog cluster clipped by the current pre-existing 600dp-tall desktop window — confirmed via a
  same-code Folded-view comparison (full headroom, everything renders) that this is the already-filed,
  already-scoped Story 2-22 window-sizing gap concretely manifesting on this story's new content, not a
  defect in this story's own components; left for Story 2-22 exactly per this story's own Dev Notes scope
  boundary. Status → review.

- 2026-09-03 — Dev (github-copilot/claude-sonnet-5): first-round code review (1 decision + 5 patch + 3
  defer) resolved and applied same-day: deck-switch affordance (`transportTargetDeckId` +
  `Command.SelectTransportDeck`) added so a loaded-but-idle deck stays reachable from the shared
  transport; orphaned `statusMessage` regained a renderer inside `NowPlaying`; Jog semantics un-merged
  so TalkBack can reach both the Load circle and the nudge ring; `syncBpmText` extracted and unit-tested
  (including a physically-impossible KDoc example fix); the Jog's inner-radius hit-test made
  density-live. Commit `cb18fa4`. Full regression green. **`Status`/`sprint-status.yaml` were not bumped
  past `review` at the time** — surfaced and corrected only when the second-pass review below began.

- 2026-09-03 — Dev (github-copilot/claude-sonnet-5): second-pass code review (a fresh, independent pass
  against `git show cb18fa4`, explicitly incorporating 2 real first-hand user reports — deck controls
  not centered; controls too thin for touch — plus a git-history-verified regression) resolved and
  applied across two sessions (findings recorded mid-session-2; decision answered + all patches applied
  in session 3). Triaged to 1 decision + 7 patch + 3 defer + 5 dismissed-as-noise. **Decision** (user
  chose Option 2, "reorder priority: PLAYING wins over a paused target"): `resolveSharedTransportDeck()`
  now checks "exactly one deck PLAYING" BEFORE the `transportTargetDeckId` override, so an earlier
  deck-switch tap can no longer strand the shared transport on a paused/silent deck while the other
  plays audibly — the override is reached only when genuinely ambiguous (zero or two decks PLAYING).
  **All 7 patches applied**: `EqFaderRow`/`SpeedBumpRow` centered (matching the mockup's shared
  `.deck-body{align-items:center}`, both user-reported #1); `EqFader` widened 12dp→22dp with a new
  48dp invisible touch zone, `TempoSlider` wrapped in a 48dp-tall touch zone around its unchanged 8dp
  visual track (both user-reported #2, verified against `FaderTapToSetTest`'s 7 existing gesture tests —
  all green, confirming the drag/tap value math was untouched); the Jog's Load hit-zone decoupled from
  its 30dp drawn circle onto a new, separate 48dp `JOG_LOAD_HIT_DIAMETER` (restoring a floor a prior
  review had explicitly hardened and this story's redesign had silently dropped, per `git log -S`);
  `DeckHeader` stopped using `Modifier.clickable` (which merges descendants with no opt-out) in favor of
  the same manual `pointerInput` + non-merging `semantics{onClick{}}` technique already used elsewhere
  in this file, so `SyncIndicator`'s own accessibility node is no longer at risk of being swallowed;
  `DeckHeader` gained a `heightIn(min = 48.dp)` floor; `App.kt`'s `MixerScreen(...)` call reindented
  (verified via a leading-whitespace script, not eyeballed); `MixerReducer.deckIdOrNull()`'s
  `SelectTransportDeck` arm gained the same "unreachable, kept for exhaustiveness" comment its sibling
  arms already carry. 2 sharedCore tests updated/added for the decision fix (one rewritten to assert the
  fix, one new test preserving the override's original disambiguation purpose). Full regression
  (`:sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest`, fresh/`--rerun-tasks`)
  green: 436/78/30 = 544/544, zero failures. Status → done.

## Dev Agent Record

### Agent Model Used

github-copilot/claude-sonnet-5

### Debug Log References

- Environment note: this machine's only JDK is JetBrains Runtime 25.0.2 (`Program Files\Android\Android
  Studio\jbr`), which crashes Gradle 8.14.5's embedded kotlin-dsl script compiler outright (`JavaVersion.parse`
  throws `IllegalArgumentException: 25.0.2` compiling `settings.gradle.kts`, before any project code runs) —
  a JDK/Gradle incompatibility, not a code issue. A Gradle-provisioned JDK 17 (Eclipse Adoptium 17.0.20)
  already existed at `~/.gradle/jdks/eclipse_adoptium-17-amd64-windows.2` from a prior session; used as
  `JAVA_HOME` for every build/test command this story runs.
- Task 1: `:sharedCore:jvmTest --tests com.ocbpautomixer.core.core.MixerStateTest --tests
  com.ocbpautomixer.core.core.MixerReducerTest --tests com.ocbpautomixer.core.core.MixerControllerTest` —
  `BUILD SUCCESSFUL` in 1m 8s. Exact pass counts read from the JUnit XML reports (not just trusted from
  "BUILD SUCCESSFUL"): `MixerStateTest` 7/7, `MixerReducerTest` 39/39, `MixerControllerTest` 82/82 — all
  green, zero failures. Two pre-existing compiler warnings observed, both unrelated to this story's changes:
  `MixerController.kt:274` unnecessary non-null assertion (pre-existing, well before this story's edit
  locations), and `MixerControllerTest.kt:2361` "Condition is always true" (the same pre-existing, known-benign
  lint already logged as an open, untouched item in `sprint-status.yaml`'s action_items — only its line
  number shifted, from this story's own new test insertions earlier in the file).
- **Tasks 2/3 compile investigation.** First `:composeApp:compileKotlinDesktop` attempt failed with
  `Unresolved reference 'resolveSharedTransportDeck'` plus a long cascade of confusing "same type X but X
  expected" errors on unrelated `App.kt` arguments. Diagnosed methodically before assuming a fix: confirmed
  via `javap` that the compiled `sharedCore` `.class` genuinely contained the method
  (`public static final DeckId resolveSharedTransportDeck(MixerState)`), and confirmed `--rerun-tasks` on
  both modules changed nothing — ruling out a stale-cache/incremental-compilation theory. Root cause: a
  missing `import com.ocbpautomixer.core.core.resolveSharedTransportDeck` in `App.kt` — Kotlin extension
  functions (unlike member functions) require an explicit import when used from a different package, which
  this top-level function's usage crossed (`core.core` -> `app`). The cascade of unrelated-looking type
  errors was Kotlin's overload resolution failing on the whole `MixerScreen(...)` call once one argument's
  type became unresolved — fixing the one missing import resolved every cascading error at once. Separately
  found and fixed a genuine cross-module smart-cast issue in the new `NowPlaying` composable
  (`state.nowPlayingTitle` couldn't smart-cast `String?` -> `String` after a null check, because
  `DeckState` is a different-module property — captured into a local `val title` first, which Kotlin can
  smart-cast reliably).
- After both fixes: `:composeApp:compileKotlinDesktop` — `BUILD SUCCESSFUL`. `:sharedCore:jvmTest` (full
  suite, not just the 3 targeted classes) — found ONE genuine regression:
  `` `play-pause toggling round-trips through MixerState` `` failed
  (`expected:<PLAYING> but was:<PAUSED>`). Root-caused (not just patched blindly): this test's fixture uses
  `newController()`'s DEFAULT unlimited-capacity sink, which (per that fixture's own pre-existing KDoc) lets
  a loaded fake track "play... at CPU speed straight to end-of-stream in milliseconds" — the track had
  already reached natural EOS (decoder closed) between this test's pause and its second (resume)
  `onPlayPause` call, making `deck.play()` a no-op and, correctly per the new AC-6 guard, NOT dispatch
  `DeckPlaying`. This is a pre-existing test fragility the OLD unconditional-dispatch bug had been masking
  (the old code would have dispatched `DeckPlaying` regardless of whether anything actually resumed) — an
  near-identical prior incident with the same root cause and the same documented fix already exists
  elsewhere in this exact file (the `MixerControllerTest.kt:830-836` detection-lane test's own comment
  describes the identical failure mode). Fixed the TEST (not the production guard) by giving it the same
  documented backpressure fix already established at that call site:
  `newController(totalFrames = 200_000, sinkCapacityFrames = 100_000)`. Re-ran full `:sharedCore:jvmTest` —
  `BUILD SUCCESSFUL`, exact count from JUnit XML: **414/414, zero failures** (up from 405 baseline + 9 new
  Task-1 tests = 414, confirming no other test was affected by this story's signature changes beyond the
  one fixed above).
- `:composeApp:desktopTest` — `BUILD SUCCESSFUL` (this module's test source set is desktop
  persistence/library-picker/grant-verifier tests only, per this story's own Dev Notes — confirmed none of
  them touch `DeckColumn`/`MixerScreen`, so this is a regression check, not new coverage for this story's UI).
- `:composeApp:assembleDebug` (Android) — `BUILD SUCCESSFUL` (85 tasks). A large volume of `WARNING: D8:
  ... Unexpected error during rewriting of Kotlin metadata` noise appeared for several classes including
  ones this story touches (`DeckColumnKt`, `AppKt$App$4$1$2$1$1`) — investigated, not ignored blindly:
  these are D8 8.13.19's own pre-existing inability to fully parse newer Kotlin 2.4.10 metadata (a
  documented D8/Kotlin version-skew warning class, linked from D8's own message to
  `developer.android.com/studio/build/kotlin-d8-r8-versions`), not a real compile error — the task still
  reported `BUILD SUCCESSFUL` and produced a real, installable APK.
- **Genuine on-device verification, `ocbp_fold` AVD** (matching Story 2.19's exact discipline — a real
  emulator boot, not a simulated/CLI-only substitute): booted the AVD from cold (~90s), `adb install -r`
  the just-built debug APK, launched `MainActivity`, and drove the live app via `adb shell input
  tap`/`swipe` + `uiautomator dump` (never simulated). Zero `FATAL EXCEPTION`/`AndroidRuntime:E` entries in
  logcat across the entire session. Concretely, individually verified via real touch input and the
  resulting UI-hierarchy dumps (not assumed from code review):
  - **AC-1**: `DECK 1`/`DECK 2` header text and the `NowPlaying` block both rendered — a loaded deck showed
    its real title + `"122 bpm"` meta line (no artist shown, since these fixture files carry no artist tag —
    correct graceful degradation, not a bug); after `Stop` cleared Deck 1's track, its block correctly
    switched to the literal cold-open copy `"Pick a track to start the set."`.
  - **AC-2**: dragged Deck 2's real tempo slider (`+0 percent` -> `+6 percent`); `SYNC 122` visibly became
    `SYNC 129` — `round(122 * 1.06) = 129.32 -> 129`, exactly matching the implemented formula, confirmed
    via both the visible text and the `contentDescription` ("Deck 2 sync indicator, 129 BPM, unlocked").
  - **AC-3**: tapped dead-center of Deck 1's jog cluster (its measured on-screen bounds, `[451,979]-
    [607,1135]`, confirmed exactly 64dp at this AVD's 390dpi) -> genuinely navigated to the Library screen
    (the real `onLoad` action). Tapped again near the ring's rim (`(529,994)`, outside the ~36.5px inner
    radius) -> stayed on the Mixer screen (did NOT navigate) — conclusively proving the inner/outer
    hit-test split routes correctly on a real device, not just in the accessibility-tree's reported bounds.
  - **AC-4**: every UI dump across the whole session showed exactly one `Play`/`Pause`/`Skip`/`Stop` triple
    in the entire view hierarchy — never duplicated, never per-deck.
  - **AC-5/AC-6**: tapped the shared `Stop` (correctly stopped the resolved active deck, Deck 1, per branch
    (a) "exactly one deck PLAYING"); the shared control then showed `Play` (not `Pause`) with no crash.
    Tapped the shared `Play` again — it correctly resumed **Deck 2** (not Deck 1), genuinely exercising
    branch (b) "neither deck PLAYING but exactly one has a loaded track" on real device, since Deck 1 was
    now fully unloaded (cold-open text showing) and Deck 2 was the only remaining loaded deck. Deck 2's
    progress visibly began advancing (`0:00` -> `0:04`) confirming real playback started, not just a state
    flag flip.
- **Desktop-side manual pass** (`:composeApp:run`, a genuinely launched, visible window — confirmed alive
  via `Get-Process | Where MainWindowTitle`, then inspected via real screen captures, not simulated):
  Windows UI Automation exposed only a single opaque element for the Compose surface (Compose Desktop's
  accessibility bridge does not expose a deep semantic tree the way Android's does) — screenshots were used
  instead as the genuine verification method. **Unfolded view**: `DECK 1`/`DECK 2` headers, `SYNC --`
  (green/locked-colored, matching the automation-engaged proxy), the `"Pick a track to start the set."`
  cold-open copy, EQ faders, tempo slider, speed-bump buttons, and the shared `4 BARS`/`8 BARS`/`16
  BARS`/`Play`/`Skip`/`Stop` bottom bar all rendered correctly — but the jog cluster and the progress-line's
  time readout were clipped below the visible window bounds. **Investigated, not dismissed**: switched to
  **Folded** view (same shared code, same 900×600 window, but no competing tall Master Volume fader in the
  layout) — in Folded, the EXACT SAME components (full dashed-outer/solid-inner concentric jog, both
  flanking `−`/`+` nudge buttons, the `"0:00 / --:--"` progress readout, and `Play`/`Skip`/`Stop`) all
  rendered completely and correctly. This isolates the Unfolded clipping to available vertical space, not
  this story's component logic: the desktop window is currently hardcoded to `900.dp × 600.dp` (pre-dating
  this story), while Story 2-22 (already filed, already scoped, not yet implemented) exists specifically to
  resize it to the correct `852×883dp` for Unfolded — a ~47% height increase that would give exactly the
  breathing room Unfolded's 2-deck-plus-Master-Volume-bottom-bar arrangement needs. **Not treated as this
  story's defect to fix** (Dev Notes' own explicit scope boundary: this story does not touch window
  sizing) — disclosed here plainly, with the concrete evidence, as a genuinely useful forward-reference for
  whoever implements Story 2-22 next, since it now confirms the undersized window concretely clips this
  story's new content, not just abstractly falling short of the AVD's proportions.
- **Second-pass code review regression** (2026-09-03, JAVA_HOME pinned to
  `C:\Users\steve\AppData\Local\ocbp-tools\jdk-21.0.12+8`, Temurin 21): ran
  `.\gradlew.bat --rerun-tasks :sharedCore:jvmTest :platformAudio:desktopTest :composeApp:desktopTest`
  (genuinely fresh, not incremental) — `BUILD SUCCESSFUL`. Exact counts read from the JUnit XML reports
  (not just trusted from "BUILD SUCCESSFUL"): `sharedCore:jvmTest` 436/436 across 33 test classes
  (`MixerStateTest` 10/10, confirmed both the rewritten fix-assertion test and the new
  disambiguation-preserving test present and green), `platformAudio:desktopTest` 78/78 across 9 classes,
  `composeApp:desktopTest` 30/30 across 7 classes (including `FaderTapToSetTest` 7/7 and
  `DeckColumnSyncReadoutTest` 3/3) — zero failures, zero errors anywhere. All compiler warnings observed
  (`MixerController.kt:274`, `DesktopAudioEngine.kt:704`, `DesktopDecodePortTest.kt:46`,
  `MixerControllerTest.kt:2404`, 2× `createComposeRule` deprecation) cross-checked against prior sessions'
  own debug logs — all pre-existing and unrelated to this round's edits (the `MixerControllerTest.kt`
  line number shifted from a prior session's `2361` purely because 2 new tests were inserted earlier in
  that file by an unrelated story, not by this round).

### Completion Notes List

- **Task 1 complete.** `lastActiveDeckId`/`resolveSharedTransportDeck()` added to `MixerState.kt`;
  `nowPlayingArtist` added to `DeckState.kt` with the same three-writer lifecycle as `nowPlayingTitle`;
  `Command.DeckTrackLoaded` gained a trailing default-valued `artist` param; `MixerReducer.kt` wired all of
  the above plus the `lastActiveDeckId`-on-`DeckPlaying`/`DeckTrackLoaded` computation; `MixerController.kt`
  threads `artist` through all 3 production `DeckTrackLoaded` dispatch sites (`onTrackTap`,
  `reconnectRestoredDecks`, `armCommittedTransition`) plus the AC-6 `onPlayPause` guard; `App.kt`'s
  `onTrackTap` passes `track.artist` through. **One deliberate deviation from the story's own illustrative
  App.kt snippet, documented above the Task 1 checklist**: `onTrackTap`'s new `artist` parameter is trailing
  (after `source`), not inserted before it — preserves all 55 existing positional test call sites unchanged,
  mirroring this same story's own `Command.DeckTrackLoaded.artist` trailing-parameter precedent. 9 new tests
  added (4 `resolveSharedTransportDeck` branch tests + 2 default-value assertions in `MixerStateTest`; 4
  `lastActiveDeckId`/`nowPlayingArtist` lifecycle tests in `MixerReducerTest`; 1 `onPlayPause` no-op test in
  `MixerControllerTest`). Full targeted regression green (128/128 across the 3 touched test classes).
- **Task 2 complete.** `DeckColumn.kt` redesigned per the mockup: `DeckHeader` (deck-id + `SyncIndicator`),
  `SyncIndicator`'s formula changed to `round(bpm * tempo)` with a `"SYNC "` prefix, new `NowPlaying` block
  (title + graceful-degradation "artist · bpm" meta line + cold-open placeholder), `TransportRow`/
  `TransportButton` deleted entirely (the latter relocated unchanged to `MixerScreen.kt` in Task 3), `Jog`
  completely redesigned into a concentric dashed-outer-ring/solid-inner-circle pair with distance-based
  hit-test routing (`Modifier.drawBehind` + `Stroke`/`PathEffect.dashPathEffect` for the dashed stroke — new
  technique for this codebase but standard Compose Graphics, no new dependency), new `JogNudgeButton` +
  `JogCluster` composables, `DeckColumn`'s public signature dropped `onPlayPause`/`onStop`/`onSkip`, and the
  `if (isLive)` gate broadened to the whole body. One implementation simplification versus the story's
  initial sketch: the `Jog` `onPress` handler uses a plain `if/else` (inner-circle-hit vs. outer-ring-hit)
  rather than an early `return@detectTapGestures` — functionally identical, avoids relying on a Kotlin
  lambda-labeling nuance (named-argument-passed lambdas' implicit return labels) that wasn't worth the
  ambiguity risk to reason about versus just restructuring the one branch as an `if/else`.
- **Task 3 complete.** `MixerScreen.kt` gained `SharedTransportRow` (the one Play/Pause/Stop/Skip cluster,
  mockup order Play/Pause -> Skip -> Stop) and the relocated `TransportButton`; its signature dropped 4 dead
  per-deck callbacks (`onPlayPauseDeck2`/`onStopDeck2`/`onSkipDeck1`/`onSkipDeck2`) and gained
  `sharedTransportState`/`onSharedPlayPause`/`onSharedStop`/`onSkip`; the unfolded bottom bar gained
  `SharedTransportRow` declared after `MixWindowButtons` (preserving the AC-4 focus-order requirement); the
  folded branch was restructured from a bare `DeckColumn` into a `Column` of `DeckColumn` + `SharedTransportRow`
  while leaving the swipe-up-recall gesture wiring on the same outer `Box` untouched. `App.kt` gained
  `val sharedTransportDeckId = mixerState.resolveSharedTransportDeck()` and wired the 4 new `MixerScreen`
  params, removing the 4 dead per-Deck-2/Skip wiring lines while keeping `onPlayPauseDeck1`/`onStopDeck1`
  (still needed by the folded branch, which always targets Deck 1 directly).
- **Task 4 complete** — see Debug Log References above for the full detail. Summary: fresh full
  `:sharedCore:jvmTest` 414/414 (found and fixed one genuine pre-existing test fragility this story's AC-6
  guard newly exposed, root-caused and fixed using this exact codebase's own already-established backpressure
  pattern, not a production-code compromise); `composeApp:desktopTest`/`compileKotlinDesktop`/`assembleDebug`
  all green; a genuine, thorough on-device pass on the real `ocbp_fold` AVD independently proved every one
  of AC-1 through AC-6 via real touch input (not simulated) — including both branches of AC-5's active-deck
  resolution algorithm and the exact numeric SYNC formula; a genuine desktop visual pass found and correctly
  root-caused a pre-existing-scope (Story 2-22) window-height clipping issue in Unfolded view only, confirmed
  via a same-code/more-headroom Folded-view comparison rather than assumed, and left for Story 2-22 exactly
  as this story's own Dev Notes scope it.
- **Second-pass code review complete** (2026-09-03, spanning two sessions — findings written mid-session,
  decision answered + all patches applied in the following session). Resolved the 1 decision-needed item
  (user chose Option 2: reorder `resolveSharedTransportDeck()`'s priority so an unambiguous single PLAYING
  deck always wins over a `transportTargetDeckId` pointing at a different, merely-paused deck) and applied
  all 7 patches: centered `EqFaderRow`/`SpeedBumpRow` (user-reported #1); widened `EqFader` to 22dp inside a
  new 48dp touch zone and wrapped `TempoSlider` in a 48dp-tall touch zone (user-reported #2, both verified
  safe against `FaderTapToSetTest`'s existing 7 gesture tests — the value math only ever depended on the
  unchanged dimension, height for EqFader/width for TempoSlider); decoupled the Jog's Load hit-test onto a
  new, separate `JOG_LOAD_HIT_DIAMETER` (48dp) without touching the smaller 30dp drawn circle (a
  git-history-verified regression against a prior review's explicit 48dp floor); replaced `DeckHeader`'s
  `Modifier.clickable` (which always merges descendant semantics, no opt-out) with the same manual
  `pointerInput` + non-merging `semantics{onClick{}}` technique this file's `Jog`/`TempoSlider`/
  `SpeedBumpButton` already use, so `SyncIndicator`'s own accessibility node can no longer be swallowed;
  added a `heightIn(min = 48.dp)` floor to `DeckHeader`; fixed `App.kt`'s regressed indentation (verified via
  a leading-whitespace-count script rather than eyeballed); added the missing exhaustiveness comment to
  `MixerReducer.deckIdOrNull()`'s `SelectTransportDeck` arm. 2 `MixerStateTest` changes for the decision fix
  (1 rewritten, 1 new). Full regression (`:sharedCore:jvmTest :platformAudio:desktopTest
  :composeApp:desktopTest`, fresh via `--rerun-tasks`) green: 436/78/30 = 544/544, zero failures — exact
  counts read from the JUnit XML reports, matching this story's own established verification discipline.

### File List

- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerState.kt` — UPDATE — added
  `lastActiveDeckId` field + `resolveSharedTransportDeck()` extension function. **Second-pass review
  (decision fix):** reordered `resolveSharedTransportDeck()` so "exactly one deck PLAYING" wins over
  a paused `transportTargetDeckId` pointing elsewhere; KDoc updated for both the function and the
  field.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/DeckState.kt` — UPDATE — added
  `nowPlayingArtist` field.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/Command.kt` — UPDATE — added `artist`
  trailing param to `DeckTrackLoaded`.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/MixerReducer.kt` — UPDATE —
  `nowPlayingArtist` write/clear wiring + `lastActiveDeckId` computation. **Second-pass review
  (patch):** `deckIdOrNull()`'s `SelectTransportDeck` arm gained the "unreachable, kept for
  exhaustiveness" comment.
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` — UPDATE —
  `onTrackTap` gained trailing `artist` param; `reconnectRestoredDecks`/`armCommittedTransition`/
  `onForceTrack`'s internal call pass `artist` through; `onPlayPause` AC-6 guard.
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` — UPDATE — `onTrackTap` passes
  `track.artist` through (Task 1); added the `resolveSharedTransportDeck` import and wired the new shared-
  transport `MixerScreen` params, removing 4 dead per-deck callback lines (Task 3). **Second-pass
  review (patch):** the `MixerScreen(...)` call's argument list re-indented one level deeper than
  the call token.
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/DeckColumn.kt` — UPDATE — `DeckHeader`/
  `NowPlaying` added; `SyncIndicator` formula changed; `Jog` redesigned (concentric dashed/solid circles,
  distance-based hit-test); `JogNudgeButton`/`JogCluster` added; `TransportRow`/`TransportButton` deleted;
  `DeckColumn`'s signature and `isLive` gating updated. **Second-pass review (patches):**
  `EqFaderRow`/`SpeedBumpRow` centered; `EqFader` widened 12dp→22dp inside a new 48dp touch zone;
  `TempoSlider` wrapped in a 48dp-tall touch zone around its unchanged 8dp visual; new
  `JOG_LOAD_HIT_DIAMETER` (48dp) constant decouples the Jog's Load hit-test from the smaller 30dp
  drawn circle; `DeckHeader` no longer uses `Modifier.clickable` (replaced with manual
  `pointerInput`/non-merging `semantics{onClick{}}` so `SyncIndicator`'s own node is never swallowed)
  and gained a `heightIn(min = 48.dp)` floor (new `heightIn` import added, `clickable` import
  removed).
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/MixerScreen.kt` — UPDATE — `SharedTransportRow` +
  relocated `TransportButton` added; signature updated (4 dead params removed, 4 shared-transport params
  added); unfolded bottom bar and folded branch both updated to use the one shared transport row.
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerStateTest.kt` — UPDATE — 2 default-value
  assertions + 4 new `resolveSharedTransportDeck()` tests. **Second-pass review (decision fix):**
  rewrote the test that pinned the buggy PLAYING-vs-target precedence into one asserting the fix;
  added a new test preserving the override's original disambiguation purpose (both decks loaded,
  neither playing).
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerReducerTest.kt` — UPDATE — 4 new
  `lastActiveDeckId`/`nowPlayingArtist` lifecycle tests.
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` — UPDATE — 1 new
  `onPlayPause` no-op test; 1 pre-existing test (`play-pause toggling round-trips through MixerState`)
  fixed for a fast-EOS timing fragility this story's own AC-6 guard newly exposed (see Debug Log
  References).
