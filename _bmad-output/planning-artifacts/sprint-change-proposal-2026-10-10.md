---
title: "Sprint Change Proposal — Per-deck START/STOP + CUE controls and auto-mix control-mode gating"
date: 2026-10-10
status: approved
trigger: "Project-owner request (2026-10-10), raised alongside Story 5-10 (AUTO MIX toggle): when auto-mix is disengaged the user needs per-deck manual transport — a START/STOP toggle plus a CUE button on each deck (Deck 1 and Deck 2 individually), placed to the left of each deck's jog. Reciprocally, the existing shared transport cluster and the mix-window (16/32/64) buttons are auto-mix-only controls and must show only when auto-mix is engaged."
---

# Sprint Change Proposal — 2026-10-10 (per-deck START/STOP + CUE; auto-mix control-mode gating)

## 1. Issue Summary

Story 5-10 added the AUTO MIX toggle to the top toolbar: it flips
`MixerState.autoDjEngaged`, the single source of truth for whether the hands-free loop runs.
With that toggle in place the control surface now has two conceptual modes, but the surface
today only reflects one of them:

1. **Manual mode (auto-mix disengaged).** The user needs to drive each deck by hand. The
   existing per-deck controls (EQ, tempo, jog) cover *shaping* a playing track, but there is no
   per-deck **start/stop** and no **cue** control. The only transport is the shared
   Play/Pause/Skip/Stop cluster at the bottom right (Story 2.20) which targets one selected
   deck at a time — awkward for two-deck manual mixing, and it carries Skip, an
   auto-mix-override action (FR-3.6) that is meaningless in manual mode.
2. **Auto-mix mode (auto-mix engaged).** The meaningful controls are the auto-mix ones: the
   shared transport cluster (Skip = advance-now) and the mix-window 16/32/64 BAR buttons
   (FR-3.5, which adjust *upcoming auto-mix transitions*). These are auto-mix controls, yet
   they are currently always visible.

**Trigger request (verbatim intent, 7 points):**

1. When AUTO MIX is inactive the user requires a START/STOP button per deck, with a CUE button beside it.
2. These START/STOP & CUE controls each control DECK 1 and DECK 2 individually.
3. They are placed to the left of the existing jog-wheel controls on each deck.
4. CUE (press-and-hold) instantly pulls the audio back to a cue point and plays from that exact spot while held; the cue point is the start of each track.
5. START/STOP starts or stops the associated deck.
6. START/STOP should look very similar to the bottom-right transport controls, using an alternating icon (▶ / ■).
7. CUE uses a `|<` icon.

**Owner decisions captured during change navigation (this proposal):**

- **D1** — File as a **new Story 5-11** (keep the in-review Story 5-10 focused on the toggle).
- **D2** — **CUE release = return to cue point and pause** (standard CDJ behavior).
- **D3** — **Auto-mix gating:** the shared transport cluster (Play/Pause, Skip, Stop) and the 3 mix-window BAR buttons show **only when auto-mix is engaged**; **hidden when disengaged**.
- **D4** — **Per-deck START/STOP + CUE show only when auto-mix is disengaged**; hidden when engaged. The two control sets are mutually exclusive.

**Core problem statement:** the manual↔auto control modes introduced by Story 5-10 are not
reflected in the deck surface — manual mode lacks per-deck transport/cue, and auto-mix-only
controls are shown in manual mode. The fix is additive and self-contained.

## 2. Impact Analysis

### Epic impact

| Epic | Impact | New stories |
|------|--------|-------------|
| Epic 5 (ad-hoc follow-up epic, `sprint-status.yaml` `epic-5: in-progress`) | 1 new story: per-deck START/STOP + CUE controls **and** the auto-mix control-mode gating that hides/shows the shared transport + BAR buttons | **5-11** |

No new epics, no removals, no resequencing. Story 5-10 (`review`, uncommitted) is **unchanged**;
Story 5-11 depends on 5-10's already-implemented `autoDjEngaged` projection into `MixerScreen`.
No other Epic 5 story is affected.

### Artifact conflicts

- **PRD** — **additive requirement.** No FR currently covers per-deck manual transport or cue.
  Proposes **FR-2.6** (per-deck manual transport + cue under manual mode) and a note on FR-2.4/
  FR-3.5 that the mix-window BAR buttons are auto-mix-gated at the UI. FR-2.1/FR-2.5 unchanged.
- **Architecture spine** — **no new ADs; existing invariants hold.** Cue/transport are
  transport actions dispatched as commands (AD-3), executed control-thread-side against the
  master frame clock (AD-20, AD-14), reusing the existing seek path. The transient
  press-and-hold is user input that must not disturb per-control automation-resume timers
  (AD-4) — asserted, not new. A transport override aborts any in-flight transition envelope on
  that deck, mirroring AD-17's skip-abort precedent. AD-18 holds: changes live in `sharedCore`
  (commands/reducer) + `composeApp` (UI); `platformAudio` is untouched beyond the existing seek
  primitive.
- **UX DESIGN.md / EXPERIENCE.md** — **additive components + one gating rule.** A
  `start-stop-button` reuses the existing `transport-button` spec (DESIGN.md:158) with an
  alternating ▶/■ glyph; a new `cue-button` component uses a `|<` glyph; both flat-tonal,
  tokens-only, no shadows (UX-DR5). A new interaction primitive: **press-and-hold CUE**.
  EXPERIENCE.md's component table and focus order are extended.
- **Session schema (Story 3.7 / AD-5)** — **additive, defaulted fields only.** `DeckState`
  gains `cuePointFrames` (default `0` = track start) and a transient `cueHeld` flag. Additive
  defaulted fields are the established pattern (`rawBpm`, `decodedTotalFrames`,
  `waveformOverview`). `cueHeld` is **not** persisted (reset to `false` on restore). The frozen
  contract is not broken.

### Technical impact

- **sharedCore** — new commands `DeckStartStopToggled(deckId)`, `CuePressed(deckId)`,
  `CueReleased(deckId)` + reducer handling; a `DeckState.cueHeld` transient + `cuePointFrames`
  defaulted field; public `MixerController.onStartStop(deckId)`, `.onCuePressed(deckId)`,
  `.onCueReleased(deckId)`. Cue reuses the existing seek request path and play/pause transport
  commands — no new engine primitive.
- **composeApp** — `DeckColumn` gains a per-deck `deck-transport` group (START/STOP + CUE)
  placed immediately left of the jog cluster; `MixerScreen` gates the shared transport cluster
  + `MixWindowButtons` on `autoDjEngaged`, and shows the per-deck group only when disengaged.
  `App.kt` threads the three new deck callbacks.
- **platformAudio** — none (existing seek + transport primitives only).
- **Parity (NFR-1)** — all logic in shared `sharedCore`/`composeApp` commonMain; no platform
  branch. Folded + unfolded both inherit the per-deck group (shared `DeckColumn`).

## 3. Recommended Approach

**Selected: Option 1 — Direct Adjustment.** One new story (**5-11**) under Epic 5, filed
`ready-for-dev` after this proposal is approved. No rollback; no MVP reduction.

**Rationale.** The trigger is a new stakeholder request refining the manual control surface,
not a failed approach. It is additive: `onPlayPause`/`onStop`/`onSeekRequested` already exist;
the `TransportButton` component and `drawTransportIcon` glyphs already exist (one new `CUE`
glyph); Story 5-10 already projects `autoDjEngaged` into `MixerScreen`, giving the gating
signal for free. Cue adds a genuinely new command/state but no new engine primitive. Effort and
risk are low-to-moderate.

**Alternatives considered.**
- *Extend Story 5-10 (reopen the in-review story).* Rejected (D1): 5-10 is complete and
  focused; folding a distinct transport/cue feature in would blur its scope and re-open review.
- *Remove the shared transport cluster entirely.* Rejected (D3): Skip drives the auto-DJ
  override (FR-3.6) and the folded view's master transport — the cluster stays, just gated.

**Effort estimate:** Medium (sharedCore commands/reducer + CUE transient behavior; UI group +
gating; controller + Compose tests).

**Risk estimate:** Low-Medium. The one non-trivial behavior is the transient press-and-hold CUE
(seek + play while held, snap-back-and-pause on release) against the live playback/decode path;
it reuses existing primitives but needs careful edge-case coverage (see ACs). Secondary risk:
folded-landscape width for the wider jog band (5 controls) — covered by a folded-layout AC and
a ≥48dp floor check.

**Explicitly out of scope:** user-settable cue points (cue is fixed at track start, per point 4
— "the cue point is currently set to the start of each track"); cue-point persistence beyond the
defaulted field; any change to the shared transport cluster's own behavior when shown.

## 4. Detailed Change Proposals

### 4.1 Story 5-11: Per-deck START/STOP + CUE and auto-mix control-mode gating (backlog)

As a user, I want a START/STOP and a CUE button on each deck for hands-on manual control, and I
want the auto-mix-only controls to appear only when auto-mix is on, so that the surface matches
the mode I'm mixing in.

**Scope.** Add a per-deck manual transport group (START/STOP toggle + CUE) to `DeckColumn`, left
of the jog cluster, operating on that deck's own `DeckId`; add the controller commands/state for
deck start/stop and cue (seek + play-while-held + snap-back-and-pause on release); and gate the
shared transport cluster + mix-window BAR buttons on `autoDjEngaged` (shown when engaged, hidden
when disengaged), with the per-deck group shown only when disengaged.

**Acceptance Criteria:**

**AC-1 — Per-deck START/STOP.**
- Each deck column renders a START/STOP button in a `deck-transport` group immediately **left
  of the jog-wheel controls** (points 1–3), operating on that deck's own `DeckId` (point 5).
- The button uses the existing `TransportButton` visual language (≥48dp round, `surface-raised`
  idle / `accent-brand` engaged) and an **alternating glyph**: `▶` (PLAY) when the deck is not
  playing, `■` (STOP) when it is (point 6). Glyphs are drawn via the existing
  `drawTransportIcon` technique; tokens only, no shadows (UX-DR5).
- Tapping on `▶` starts/resumes the deck; tapping on `■` stops it. Stop keeps Story 3.12's
  stop-as-pause semantics (resumable). The value flows through the command pipeline into the
  reducer (AD-3); the UI is a pure projection of `DeckState.transportState`.
- With no track loaded (or a load/analysis still in flight) the button is disabled
  (`ink-disabled`) and is a no-op.

**AC-2 — Per-deck CUE (press-and-hold).**
- Beside START/STOP, a CUE button wearing a `|<` glyph (point 7), same `TransportButton`
  footprint/tokens. It operates on that deck's own `DeckId`.
- **Press-and-hold:** while the user holds CUE, the deck instantly seeks to its cue point
  (`cuePointFrames`, `0` = track start) and plays from that exact spot (point 4). While held the
  button shows the engaged state (`accent-brand`).
- **Release:** the deck returns to the cue point and pauses there (D2, standard CDJ).
- Repeated taps therefore snap the deck back to the top and pause (each tap = brief
  play-from-cue, then return-and-pause).
- The press-and-hold is a manual transport action only: it never mutates the EQ/tempo
  automation-engaged flags and never touches the other deck (AD-4 / point 2). It aborts any
  in-flight transition envelope on that deck (AD-17 skip-abort precedent).
- With no track loaded the CUE button is disabled (`ink-disabled`) and is a no-op.
- `cuePointFrames` is a defaulted `0` field; a user-settable cue point is **out of scope** here.

**AC-3 — Auto-mix control-mode gating (D3/D4).**
- When `autoDjEngaged == true`: the shared transport cluster (Play/Pause, Skip, Stop) and the
  3 mix-window BAR buttons are **shown**; the per-deck START/STOP + CUE group is **hidden**.
- When `autoDjEngaged == false`: the shared transport cluster and the BAR buttons are
  **hidden**; the per-deck START/STOP + CUE group is **shown**.
- Applies to both fold states (the bottom bar and per-deck group are shared components). In the
  folded view, when auto-mix is disengaged the per-deck group is the deck's transport; when
  engaged, the folded shared transport cluster remains the transport. The crossfader and its
  `--||--` label are unaffected by the gating.
- Gating is a pure projection of `MixerScreen.autoDjEngaged` (Story 5-10 param) — no new engine
  or state.

**AC-4 — Placement, folded layout, accessibility.**
- The `deck-transport` group sits left of the jog cluster in `DeckColumn`; default left→right
  order START/STOP then CUE (per the request wording), noted as a reviewable UX detail.
- Folded-landscape layout keeps every control ≥48dp and avoids clipping the widened jog band
  (FR-2.1, UX-DR20) — verified by a folded call-site test / layout assertion.
- TalkBack: role + state, e.g. "Start Deck 1" / "Stop Deck 1", and a CUE description naming the
  hold behavior ("Cue Deck 1, press and hold to play from cue"). Provide a TalkBack-accessible
  equivalent for the hold gesture (e.g. a custom accessibility action or an activate-toggles-
  cue-hold), since double-tap-and-hold is not a reliable TalkBack primitive. Focus order is
  extended so each deck's group reads with that deck (Deck 1 → Deck 2 → master → crossfader →
  transport).

**AC-5 — Session-safe.**
- `DeckState` gains `cuePointFrames` (defaulted `0`) and a transient `cueHeld` flag. Both are
  additive defaulted fields; the frozen Story 3.7 / AD-5 contract is not broken. `cueHeld` is
  **not** persisted (restores as `false`). `cuePointFrames` round-trips if persisted, else
  defaults to `0`.

**AC-6 — Tests.**
- `:sharedCore:jvmTest`: `onStartStop` starts a stopped deck and stops a playing deck, per deck,
  leaving the other deck untouched; cue press seeks to the cue point and plays, release seeks
  back and pauses; no-op with no track; tempo/BPM unchanged by cue; cue does not mutate
  automation-engaged flags.
- `:composeApp:desktopTest`: with `autoDjEngaged = false` the shared transport + BAR buttons are
  absent and the per-deck START/STOP + CUE are present; with `autoDjEngaged = true` the reverse;
  START/STOP and CUE invoke their callbacks.
- `:sharedCore:jvmTest`, `:platformAudio:desktopTest`, `:composeApp:desktopTest` all green.

**Files (anticipated):**
- `sharedCore/.../core/core/MixerController.kt` — `onStartStop`, `onCuePressed`, `onCueReleased`.
- `sharedCore/.../core/**` (commands + reducer + `DeckState`) — three new commands, `cueHeld`,
  `cuePointFrames`.
- `composeApp/.../DeckColumn.kt` — per-deck `deck-transport` group (START/STOP + CUE) + new
  `CUE` glyph; threaded callbacks.
- `composeApp/.../MixerScreen.kt` — gate shared transport + `MixWindowButtons` on
  `autoDjEngaged`; gate the per-deck group; new params.
- `composeApp/.../App.kt` — thread the three new deck callbacks.
- Tests in `sharedCore/src/jvmTest`, `composeApp/src/desktopTest`.

### 4.2 PRD — add FR-2.6 (F2. Decks & control surface)

```
OLD (F2 ends at FR-2.5):
- FR-2.5 Tempo control per deck: auto-lock to the playing BPM; CDJ-style slider;
  speed-bump buttons (small, reflected on the slider); jog buttons (faster/slower, phase
  only — playback BPM unchanged).

NEW (append):
- FR-2.6 Per-deck manual transport: each deck exposes a START/STOP toggle and a CUE control
  (placed left of the jog) when auto-mix is disengaged. START/STOP starts/stops that deck;
  CUE (press-and-hold) plays the deck from its cue point (track start) and returns to cue and
  pauses on release. When auto-mix is engaged the shared transport cluster and the mix-window
  (16/32/64) buttons are shown instead; when disengaged they are hidden.
```

Rationale: the manual↔auto control modes introduced by Story 5-10 require an explicit PRD
requirement for per-deck manual transport/cue and for the auto-mix gating of the auto-mix-only
controls.

### 4.3 UX — additive components + interaction primitive

```
DESIGN.md components (append after transport-button):
- start-stop-button — reuses transport-button spec (≥48dp round; surface-raised idle /
  accent-brand engaged); alternating glyph: play ▶ when stopped, stop ■ when playing.
- cue-button — ≥48dp round; surface-raised idle / accent-brand while held; glyph `|<`.

EXPERIENCE.md component table (append rows):
| start-stop-button | Mixer (manual mode) | Starts/stops its own deck. Shown only when auto-mix is disengaged. |
| cue-button        | Mixer (manual mode) | Press-and-hold: seek to cue (track start) and play; release returns to cue and pauses. Shown only when auto-mix is disengaged. |

EXPERIENCE.md interaction primitives (append):
- press-and-hold CUE (play-from-cue), release returns to cue and pauses.

EXPERIENCE.md gating note:
- The shared transport cluster and the mix-window BAR buttons are auto-mix controls: shown
  when auto-mix is engaged, hidden when disengaged. Per-deck START/STOP + CUE are shown only
  when auto-mix is disengaged.
```

Rationale: keeps the token/component catalogue the single source of truth; the gating rule is a
first-class UX state, not an implementation detail.

## 5. Implementation Handoff

**Scope classification: Moderate** — one new Epic 5 story plus PRD/UX additions and the
auto-mix gating rule. Bookkeeping (sprint status) is a direct edit; story execution is a normal
dev-story cycle.

**Dependency / sequence:**
1. **5-10** (AUTO MIX toggle) — already implemented, in `review`; provides the `autoDjEngaged`
   projection 5-11 builds on. No 5-10 changes.
2. **5-11** (this proposal) — depends on 5-10's `autoDjEngaged` param; implement next.

**Handoff recipients:**
- **5-11:** Developer agent via `bmad-create-story` → `bmad-dev-story`.
- **PRD (FR-2.6) + UX (components/gating):** Product Manager / UX agent, or folded into 5-11's
  create-story context (this proposal is the source of truth).

**Success criteria:**
- Manual mode: per-deck START/STOP + CUE present left of each jog and functional per deck;
  CUE seeks to track start, plays while held, and returns to cue + pauses on release.
- Auto-mix mode: shared transport + BAR buttons shown; per-deck group hidden (and vice-versa in
  manual mode), on both fold states.
- No regression to the shared transport cluster when shown; no change to auto-mix loop or
  persisted session contract beyond additive defaulted fields.
- `:sharedCore:jvmTest`, `:platformAudio:desktopTest`, `:composeApp:desktopTest` all green;
  Android compile-verified.

---

## Appendix: Request-to-story traceability

| # | Request (2026-10-10) | Story | Where |
|---|----------------------|-------|-------|
| 1 | START/STOP + CUE per deck when auto-mix inactive | 5-11 | AC-1, AC-2, AC-3 |
| 2 | Control DECK 1 and DECK 2 individually | 5-11 | AC-1, AC-2 |
| 3 | Placed left of the jog controls | 5-11 | AC-1, AC-4 |
| 4 | CUE press-and-hold: seek to cue (track start) + play while held | 5-11 | AC-2 |
| 5 | START/STOP starts/stops the associated deck | 5-11 | AC-1 |
| 6 | START/STOP looks like bottom-right transport, alternating ▶/■ | 5-11 | AC-1 |
| 7 | CUE uses `|<` icon | 5-11 | AC-2 — superseded by review decision 2026-10-10: centred-dot glyph kept, AC-2 amended + deviation disclosed in 5-11 Change Log |
| D2 | CUE release = return to cue & pause | 5-11 | AC-2 |
| D3/D4 | Shared transport + BARs shown only when auto-mix engaged; per-deck group only when disengaged | 5-11 | AC-3 |
