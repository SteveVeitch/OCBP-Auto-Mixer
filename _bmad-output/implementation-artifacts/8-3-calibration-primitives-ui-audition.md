---
title: 'Calibration primitives UI + audition (Epic 8, story 8.3)'
type: 'feature'
created: '2026-11-11'
status: 'done'
route: 'dispatch'
review_loop_iteration: 0
baseline_commit: 7a808e9e10ec64f5130e8bfc37f14c1edd22972c
context: []
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** Story 8-2 delivered the owner-calibration storage, validation, and Effective-Grid resolution, and 8-1 delivered the read-only editor scaffold — but the owner still cannot adjust a grid: no primitives, no SAVE, no audition exist in the overlay (the ENGINE badge is hardcoded, the dirty dot can never show).

**Approach:** Build the calibration primitives (UX-DR28/29/30), the audition (UX-DR33), the OWNER SET badge + dirty dot (UX-DR34), and SAVE/REVERT (UX-DR35) inside 8-1's reserved Column bands, wired through 8-2's controller entry points per the AD-3 pipeline; the audition loads the track fresh onto a deck carrying the in-editor grid as an AD-29 transient. SharedCore gains only the audition load plumbing + one armed/in-flight query — the storage/validation layer is untouched.

## Boundaries & Constraints

**Always:**
- UX authority: DESIGN.md L107-119's six vertical bands (header / canvas / readout / primitive cluster / cue+Suggest strip / audition+save-revert — 8-3 fills bands 4 and 6; bands 5's rows are 8-4/8-5's, the Column already reserves the room), UX-DR26–35, the Voice & Tone microcopy table, the accessibility floor (≥48dp everywhere, TalkBack role+state, focus order header → canvas → readout → primitives → cue → Suggest → audition → save/revert), tokens by name, flat layering, never the automation glow. Spines rule over the mockup on conflict.
- Select-then-act only: a bar-line cursor + SET AS BAR 1 moves the anchor; ±1 BAR nudges whole bars; −1/+1/−½/+½ BEAT rotate within the bar; the interval ± buttons micro-stretch with the BPM-delta readout (`display` numerals); primitives combine in one edit; every primitive re-renders the canvas, re-snaps the phrase blocks, and sets the dirty dot immediately — never free-drag on the grid.
- The in-editor candidate interval is clamped inside the AD-29 ±2% window of the baseline interval (the saved Effective Grid's interval); the anchor can never go negative; the stored calibration validates identically at storage (8-2's writer) — the UI preview never diverges from what storage would accept.
- SAVE sends `OwnerGridCalibrationRequest(anchor, interval, primitivesApplied)` through `MixerController.saveOwnerGridCalibration` (the AD-3 command record + control-thread write, 8-2's entry points); SAVE is enabled only with unsaved edits; REVERT restores the last saved state; a save on a track that is merely loaded/playing lands at its next load and the microcopy says so ("Grid calibrated — applies on the track's next load."). Save outcomes surface as booth-voice status lines; a `Discarded` outcome invites a retry, a `Rejected(INTERVAL_BOUND)` names the bound.
- The OWNER SET / ENGINE badge reflects owner-doc presence from the row at snapshot time; the ghost toggle draws the COMMITTED engine grid dashed beneath the Effective (candidate) grid — they coincide on uncalibrated rows.
- Owner decision 2026-11-11 (the 8-1 open item): the disabled edit-grid entry brightens in 8-3 — the disabled cap keeps a hairline outline with the glyph in `control-tick` so the entry reads on the dark strip while staying visibly disabled; enabled-state and placement behavior unchanged.
- The audition reuses the normal engine path — load (stopped) → seek → play — no separate preview pipeline; the unsaved in-editor grid rides the load as an AD-29 transient for that deck generation only (never written to the sidecar; a merely-loaded deck's restored state keeps it because the epoch restore leaves stopped decks untouched); deck policy: a free deck (DECK_1 then DECK_2) if one exists, else the deck already holding the track, else DECK_1; restarting a merely-PLAYING deck confirms first with accurate copy ("Deck N will restart at the cursor." when it holds this track; "Auditioning replaces Deck N's current track." otherwise); AUDITION is disabled — no cursor yet, or the track anchors an armed/in-flight mix cycle ("Track is mid-transition — audition unavailable.") — evaluated at snapshot-open per 8-1's no-live-follow contract and enforced again at press time in the controller.
- The audition entry point refuses (returns a reason) when the track anchors an armed/in-flight cycle or the source is undecodable — the armed-transition interrupt inside a normal manual load stays the manual-load discipline (the disabled state exists precisely so the audition never fires on the anchored track).
- Edits on a merely-loaded/playing track never mutate a live deck's grid (the deck keeps its loaded grid until the next load — 8-2's resolution, untouched).

**Never:**
- No cue authoring, no Suggest strip, no cue-marker/anchor-marker tap-to-cursor (8-5/8-4's rows; bands stay reserved); no MixPlan/scheduler/picker/no-repeat/commit-gate changes; no storage-schema or owner-doc changes; no Analysis Version bump; no tag reads/writes.
- No live-follow of the decks while the overlay is open (8-1's I/O matrix contract — deck transitions neither repaint nor close it); no analysis triggered by the editor (AD-8).
- No folded-view editor (folding mid-edit prompts save-or-discard at App root — never silent loss); no changes to the entries' placement/behavior beyond the owner-approved visibility item; no new token values, no drop shadows, no automation glow.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|----------|--------------|---------------------------|----------------|
| Bar-line cursor + SET AS BAR 1 | bar-line element selected | anchor = that bar line; canvas + phrase blocks re-render immediately; dirty dot; status "Bar 1 set at m:ss.t." | beat-tick or pre-anchor cursor → the button is disabled with microcopy |
| ±1 BAR / rotate / stretch | buttons, candidate grid | anchor/interval preview per primitive; stretch readout `±N.N BPM` in `display` numerals; clamped at the ±2% window; anchor never negative (the offending button no-ops/disables) | N/A |
| Primitives combined | nudge + rotate (the 65 signature) | one candidate grid accumulates `primitivesApplied`; SAVE sends the combined request | N/A |
| SAVE | unsaved edits | outcome surfaces: Saved → "Grid calibrated — applies on the track's next load." + baseline adopts the candidate (dirty clears, badge OWNER SET); Rejected(bound)/Discarded → status line, edits retained | write failure → status line, never a crash |
| REVERT | unsaved edits | candidate returns to the last saved state; dirty clears | no-op when clean |
| AUDITION | cursor present, track not armed/in-flight | free deck (else holding deck, else DECK_1): load stopped + transient grid + seek to cursor + play; editor cursor stays put; deck strip shows the transient grid | target deck PLAYING → confirm first; press-time refusal (armed/undecodable) → microcopy |
| AUDITION disabled | no cursor, or armed/in-flight at open | disabled with microcopy; press-time controller refusal doubles the guard | N/A |
| Fold / close / back mid-edit | unsaved edits | "Unsaved grid edits — save or discard?" prompt (save = the SAVE path; discard = revert + close); clean → closes silently | N/A |
| Owner-calibrated row opens | owner doc present | badge OWNER SET; grid = owner grid; ghost toggle shows the committed grid; primitives re-edit the owner grid (the ±2% baseline is the owner interval) | N/A |
| Uncalibrated row | no owner docs | badge ENGINE; everything byte-identical to 8-1's scaffold behavior | N/A |

</frozen-after-approval>

## Code Map

- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/ui/editor/EditorOverlayModel.kt` — `buildEditorSnapshot` L116-140 (extend: decode `analysis.ownerGridCalibrationDoc` → `grid` = the Effective span (owner when present), new `committedGrid: EditorGridSpan?` + `ownerSet: Boolean`; phrase blocks decode against the effective grid — the stored re-based doc already is compatible); `EditorPhraseBlock` gains `barCount` (additive; the block chain the preview re-base needs); `EditorViewportMath`/`EditorCursor`/`editorPresentation` stay. NEW pure `EditorEditState` + primitive transforms (nudge/rotate/micro-stretch with the ±2% clamp and the BPM-delta readout formatter, set-anchor-to-bar-line, rebase-preview for phrase blocks, dirty/revert) — all pure, unit-testable, the `editorClosesOn`/`editorPresentation` precedent.
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/ui/editor/EditorOverlay.kt` — sheet Column L163-169 (bands: canvas ends L182, readout at L183 — insert the primitive cluster between them and the audition+save row after the readout per DESIGN.md's band order); `OwnerBadge` L230 (gain OWNER SET text + `dirty` from edit state — the param exists, L259-265's ring draws when true); `EditorCanvas` L332-512 (draw from the candidate span + previewed phrase blocks; the ghost layer draws `committedGrid` — layer contract and token hoisting unchanged); NEW primitive cluster + audition/save-revert composables (mockup labels: SET AS BAR 1, −1 BAR/+1 BAR, −1 BEAT/+1 BEAT/−½ BEAT/+½ BEAT, Interval − `+0.0 BPM` +, AUDITION, SAVE, REVERT; `pbtn-save` is `accent-brand` while edits pending).
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` — `EditorTrackRef` L104, snapshot fetch L224-244 (one-shot, fail-closed), presentation render L836-847, fold-close effect L278-283 (now prompts when dirty), `EditorBackHandler` L836 (now routes through the same prompt), `openEditor`/`closeEditor` L295-302. NEW: hoisted `EditorEditState` (remember keyed on the snapshot), the save closure (builds the request → `mixerController.saveOwnerGridCalibration` → outcome → microcopy + baseline adoption), the audition closure (deck policy from `mixerController.state` → confirm dialog → `mixerController.onAuditionTrack` → status), the save-or-discard prompt (App-root, above the editor; the blocker keeps input), and the `saveStatus`/`auditionStatus` threading into the overlay.
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` — `loadTrack` L1197 (gains defaulted `transientGrid: BeatGrid? = null`; both `DeckAnalysisResolved` dispatches L1308/L1337 use `transientGrid ?: resolution.effectiveGrid` — resolver row reads untouched); NEW `suspend fun onAuditionTrack(deckId, trackId, title, source, transientGrid, startFrame): Outcome` — `canLoad` gate + the armed/in-flight refusal + load-stopped with a seek(`seekDeckToFrame` L2389, works STOPPED) + `startHeldDeck` L3799 continuation after the identity lands; NEW `fun isTrackAnchoringMixCycle(trackId)` (reads `lastArmedCommit` L369 + `mixCycleEngine.inFlightCandidateTrackId` — the `blendTimingMarkers` L480 exposure precedent); note `onTrackTap` L1173-1178 toggles play/pause when the deck already holds the track — the audition must NOT route through it.
- `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/analysis/OwnerGridCalibrationDoc.kt` — `OwnerGridCalibrationRequest` L115-119 (the SAVE payload), `effectiveGridOf`/`ownerGridOf` (the snapshot decode helpers), `OwnerDocumentOutcome` (`metadata/OwnerDocumentWriter.kt` L8-29: `Saved`/`Rejected(NO_EFFECTIVE_GRID|INTERVAL_BOUND|PRE_ANCHOR|MALFORMED_REQUEST)`/`Discarded`).
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/` — `EditorOverlayModelTest.kt` (pure fixtures: 128 BPM → interval 22_500/bar 90_000/total 7_200_000, `sampleHeadSpan`/`anchoredSpan`; extend with owner-doc rows), `EditorOverlayTest.kt` (`createComposeRule` + `snapshot()` helper L67-107 + `renderEditor` L109-117; testTags `"editor canvas"`/`"editor readout"`/`"editor overlay"`; contentDescription asserts; `performTouchInput { click(percentOffset(...)) }`). SharedCore: `MixerControllerTest.kt` (the `newScheduleController`/`newMixCycleController` fixtures + `waitUntil`).
- `_bmad-output/planning-artifacts/ux-designs/ux-OCBP Auto Mixer-2026-11-10/mockups/editor-overlay.html` — composition reference (spines rule on conflict).

## Tasks & Acceptance

**Execution:**
- [x] `EditorOverlayModel.kt` -- snapshot extension (owner-doc decode → effective grid + `committedGrid` + `ownerSet`; `EditorPhraseBlock.barCount`) + the pure `EditorEditState`/primitive transforms (set-anchor, ±1 BAR, ±1/±½ BEAT, micro-stretch ±2% clamp + `±N.N BPM` readout, phrase-block preview re-base, cursor re-snap on grid change, dirty/revert) -- model tests first (red-green): owner/uncalibrated snapshots, every primitive + bound + negative-anchor, combined primitives, preview re-base, readouts.
- [x] `EditorOverlay.kt` -- OWNER SET/ENGINE badge + live dirty dot; canvas draws the candidate span + previewed blocks + committed ghost; the primitive cluster (three labeled sub-clusters, mockup labels, ≥48dp, TalkBack role+state incl. disabled reasons) and the audition+save/revert row with status line -- overlay compose tests: badge/dirty, SET AS BAR 1 via a bar-line tap, beat-tick disabled, stretch clamp + readout, SAVE/REVERT states + microcopy, audition disabled states.
- [x] `App.kt` -- hoisted edit state, save closure → 8-2's entry point with outcome microcopy + next-load line, audition closure (deck policy + confirm dialog + press-time refusal microcopy), the save-or-discard prompt wired to fold/close/back, status threading -- App-side logic extracted pure where testable (the `editorClosesOn` precedent); prompt tests via the extracted decision + overlay tests.
- [x] `MixerController.kt` (sharedCore) -- `transientGrid` plumb through `loadTrack` + both dispatch sites; `onAuditionTrack` (canLoad + armed/in-flight refusal + load-stopped → seek → play); `isTrackAnchoringMixCycle` -- controller tests: audition sequence dispatches the transient grid and lands playing at the cursor; refusal on an armed/in-flight track; the transient never reaches the row (sidecar unchanged); uncalibrated loads stay byte-identical.
- [x] `EditorOverlay.kt` `EditorEntryIconButton` (the shared entry composable) -- brighten the disabled state per the owner decision (hairline outline + `control-tick` glyph on the dark strip; the enabled state's transparent/hairline look unchanged) -- covered by the overlay entry tests (disabled-state token asserts).

**Acceptance Criteria:**
- Given the overlay open on an analyzed track, when a bar line is selected and SET AS BAR 1 (or ±1 BAR, ±1/±½ BEAT, interval ±) is pressed, then the candidate grid, phrase blocks, and readouts re-render immediately as a preview and the dirty dot appears — select-then-act only, the interval clamped inside ±2%, the anchor never negative.
- Given unsaved edits, when SAVE is pressed, then the calibration persists through 8-2's guarded write (the AD-3 record dispatched), the microcopy states the next-load application for a merely-loaded/playing track, the badge reads OWNER SET, and REVERT restores the last saved state; when the row drifts under the save, a retry-inviting status line shows and the edits are retained.
- Given a chosen cursor position, when AUDITION is pressed, then the track loads fresh onto a free deck (else the holding deck, else DECK_1 — a merely-playing deck confirms first) carrying the in-editor grid as a transient and plays from that position through the normal engine path, the transient never reaches the sidecar, and the editor cursor stays at the audition start.
- Given a track anchoring an armed/in-flight mix cycle (or no cursor), AUDITION is disabled with its microcopy and the controller refuses at press time; folding, closing, or pressing back mid-edit prompts "Unsaved grid edits — save or discard?" and never loses the edit silently.
- Given an owner-calibrated row, the overlay opens on the owner grid with OWNER SET and the committed ghost available; an uncalibrated row opens byte-identically to 8-1's scaffold (ENGINE badge, no owner state).

## Implementation Notes

## Spec Change Log

## Review Triage Log

<!-- Step-04 review (2026-11-11): Blind Hunter (14+3 nits), Edge Case Hunter (12), Verification
     Gap (3 pre-verified + 1 other). One row per finding; verdicts rendered after verification at
     the cited locations. -->

| # | Finding (layer) | Verdict | Evidence |
|---|---|---|---|
| 1 | The interval readout is not `display` numerals (no `tnum`) — frozen UX-DR3/DR30 deviation (BH/ECH) | medium | Verified: `EDITOR_INTERVAL_READOUT_STYLE` derives from `UiType.ControlLabel` while `UiType.Display` carries `fontFeatureSettings = "tnum"` (UiTokens.kt:173) — the digits shift width on every press, contradicting the frozen code comment and UX-DR30. One-line style fix. |
| 2 | `onIdentityLanded` ordering breaks the audition outcome both ways: a throw before `complete` burns the 8 s wait into a false `LOAD_FAILED`; a post-timeout landing fires a ghost audition after the owner was told it failed (BH) | medium | Verified: the callback runs `seekDeckToFrame → startHeldDeck → complete` with no try/finally and no cancellation flag — `Deck.seekTo` returns normally after a decoder failure (Deck.kt:368-374), so a failed seek starts playback from frame 0 and the deferred never completes. |
| 3 | Failure detection keyed on any non-empty deck `statusMessage` — an unrelated mix-cycle `DeckMessage` during the 8 s window yields a spurious `LOAD_FAILED` (BH/ECH) | medium | Verified reachable in a live set: the mix-cycle engine dispatches status messages onto decks continuously (the owner's own session log shows them); the audition target can receive one mid-wait. |
| 4 | `isTrackAnchoringMixCycle` misses the manual-load arm (HELD candidates) (BH) | false | Verified: `handleManualLoadWhileEngaged` arms through `armManualSelection` → the mix-cycle commit → `armCommittedTransition`, which sets `lastArmedCommit` at its start — the guard's track check covers manually-armed (HELD) candidates exactly like auto-DJ ones. |
| 5 | The deck policy is not re-derived at confirm, and two concurrent AUDITION presses race (BH) | low | Verified: the plan is evaluated once; at confirm time the target's transport may have changed (narrow), and a second press cancels the first load job (the first audition's deferred then times out — harmless but noisy). Re-deriving the plan at confirm is a direct fix. |
| 6 | Save-in-flight races: a primitive pressed during the async save is silently lost (captured-edit adoption); discarding/closing while a save is pending lands the outcome on a dead session (BH/ECH) | medium | Verified: `saveEditorCalibration` captures `edit` before `scope.launch` and adopts it unconditionally on `Saved`; the overlay is not blocked during the save, and a close/discard leaves the outcome writing state for a session that no longer exists. |
| 7 | The preview re-base assumes the phrase chain starts at the anchor — `PhraseMapDoc.validSpans` permits a lead-in gap (`anchor + k·bar`), so a valid gap-doc's preview diverges from its stored geometry at `candidate == baseline` (BH) | low | Verified at PhraseMapDoc.kt:57-61: the modulo filter permits `k ≥ 1` for the first boundary while enforcing contiguity only between blocks. The KDoc's exact-reproduction claim holds only for chain-aligned docs. |
| 8 | The ±2% bound is duplicated line-for-line with no binding test, and the UI's baseline can drift from storage's (row drift between open and save) (BH) | low | Verified: `editorWithinMicroStretchBound` duplicates `OwnerDocumentWriter`'s private validator; module boundaries make sharing possible only by making the sharedCore validator public. The drift residual is the guarded write's own discard/reject semantics — document, don't chase. |
| 9 | The save-outcome machine, the prompt outcomes, and the transient-only-when-dirty rule have no executable verification (BH/VG-2, pre-verified) | medium | Pre-verified: zero test references to the prompts/closures; the harness wires `onSave = {}`. The demonstrations (mis-adopted baseline, prompt that never closes, inverted transient rule) all ship green. Extract the mapping pure + unit-test (the story's own `editorCloseRequest` precedent). |
| 10 | `tappedFrame` helper is dead code (BH) | low | Verified: no test references it. Direct deletion. |
| 11 | The post-SET-AS-BAR-1 `onNodeWithText("BAR")/("1")` asserts bind to the position readout's nodes, not the selected indicator — they verify nothing (BH) | low | Verified: the selected indicator renders one merged "BAR n" Text; the two chunk asserts match the readout's separate Texts. Assert the indicator's own semantics instead. |
| 12 | The modal prompts lack dialog semantics; system back re-asserts the prompt instead of cancelling; folding while the audition confirm is up stacks two centered cards whose blocker makes the lower one untappable (BH/ECH) | medium | Verified: `EditorPromptCard` consumes pointers but sets no dialog/paneTitle semantics; `requestCloseEditor` re-raises on back; the fold effect and a pending confirm render two full-size blockers. One-modal-at-a-time + back-cancels + dialog semantics are direct fixes. |
| 13 | The status micro line never clears — a stale action line permanently masks the audition-disabled fallback that shares the slot (BH/ECH) | low | Verified: every action sets it; nothing resets it. Clear on new edits/revert/audition presses. |
| 14 | The audition drops the artist (`artist = null`) — display parity gap with the manual load path (BH) | low | Verified: `onTrackTap` forwards the row's artist; the audition passes null so the deck strip loses it. Pass the row's artist. |
| 15 | A decodable-but-unrenderable owner grid (e.g. an anchor past a re-measured shorter `decodedTotalFrames`) fails the whole snapshot closed — the editor bricks for that track with no in-app recovery, contradicting the 8-2 reader contract's spirit (BH) | medium | Verified: `buildEditorSnapshot` gates on the Effective grid's renderability, and no UI anywhere calls `clearGridCalibration` — a bad calibration is a dead end. Fix: render the committed grid when the owner grid fails the renderability gate (the editor opens; a fresh SAVE replaces the bad doc), keep `ownerSet` truthful, and single-source through `effectiveGridOf`. |
| 16 | Hygiene nits: duplicate `editorClosesOn` import (pre-existing at HEAD); frontmatter `in-review` vs sprint `review`; "a step that would is refused" typo (BH) | defer (import) / false (vocabulary) / low (typo) | The duplicate import predates the story (verified at HEAD `7a808e9`) → deferred-work.md; the dual status vocabulary is the deliberate 8-1 precedent (triage #14 there); the typo is a one-word comment fix. |
| 17 | With AUTO MIX engaged, the audition's analysis child runs `handleManualLoadWhileEngaged` — the preview silently becomes the next armed blend (MixPlan override, no-repeat write, tempo lock) (ECH) | medium | Verified: the analysis child always calls it; the implementer disclosed it as deliberate, but UX-DR33's contract is "playing from the chosen position" — an audition that arms itself into the set is beyond a preview. Suppress the ownership decision for audition loads (not a separate preview pipeline — the audio path is unchanged). |
| 18 | A mix-cycle commit walk in flight + an audition targeting the freed deck → two concurrent loads on one deck (ECH) | medium | Verified: the guard only covers the candidate TRACK; the commit walk loads the freed deck while the audition would load it again. Refuse when ANY commit walk is in flight. |
| 19 | A seek failure still runs `startHeldDeck` — the deck plays from frame 0 while the UI named the cursor (ECH) | medium | Verified at Deck.kt:368-374: the decoder failure sets `lastError` and returns normally. Check `lastError` after the seek; skip the start and surface the error. |
| 20 | Composition-scope cancellation during the audition is converted to `LOAD_FAILED` by `runCatching` (ECH) | low | Verified: the closure's `.getOrElse` swallows `CancellationException`. Rethrow it (the idiom already exists in the save closure's file). |
| 21 | A tombstoned (removed-file) track still has a library row — the audition fails with the misleading "Try again" (ECH) | low | Verified: `getById` returns tombstoned rows; check the missing flag for accurate copy. |
| 22 | A candidate anchor nudged past the mix-out frame drops the marker from the canvas description (identity regression) (ECH) | low | Verified: `barNumberAt` returns null past the anchor's span edge... for an anchor moved beyond the mix-out frame the marker is still drawn but unnamed. Else-append the honest state. |
| 23 | The in-flight half of the armed/in-flight guard is untested — deleting the engine-signal disjunct keeps every suite green (VG-1, pre-verified) | medium | Pre-verified: the armed-cycle test asserts after the walk returns; no test observes the guard during the commit walk. Add the held-open commit-walk test (pinning finding 18's strengthened guard). |
| 24 | The ghost layer's data source (committed vs candidate lattice) is unobservable — passing `candidateSpan` keeps every suite green (VG-3, pre-verified) | medium | Pre-verified: the only ghost test runs an uncalibrated fixture where the lattices coincide. Name the committed lattice's identity in the canvas description when `ghostOn` and assert it on an owner fixture. |
| 25 | Duplicate `editorClosesOn` import (VG-other) | defer | Pre-existing at HEAD — deferred-work.md. |

**Grouped entries → routes (no intent_gap / bad_spec; no loopback):**

| Group | Members | Highest verdict | Route |
|---|---|---|---|
| P1 Readout tabular numerals | 1 | medium | patch — derive from `UiType.Display` |
| P2 Audition continuation + failure detection | 2, 3, 19, 20 | medium | patch — try/finally + a cancellation flag for the post-timeout ghost, drop the statusMessage early-exit (deferred + deadline decide), check `deck.lastError` after the seek, rethrow cancellation |
| P3 Audition guard strength + arm suppression | 17, 18, 23 | medium | patch — refuse when ANY commit walk is in flight; suppress the ownership decision for audition loads; add the held-open commit-walk test |
| P4 Save-in-flight races + pure extraction | 6, 9, 5 | medium | patch — capture-and-compare guards on the save outcome, plan re-derived at confirm, the outcome mapping + transient-only-when-dirty extracted pure + unit tests |
| P5 Preview chain offset | 7 | low | patch — preserve the chain's start offset bars |
| P6 Single-sourced bound | 8 | low | patch — make the sharedCore validator public and call it from the model |
| P7 Modal stack discipline | 12 | medium | patch — one editor modal at a time, back cancels the prompt, dialog semantics on the prompt cards |
| P8 Status line lifecycle | 13 | low | patch — clear on new edits/revert/audition |
| P9 Artist parity + tombstone copy + mix-out naming | 14, 21, 22 | low | patch |
| P10 Unrenderable owner-grid fallback | 15 | medium | patch — committed-grid render fallback + `effectiveGridOf` single source |
| P11 Test hygiene | 10, 11 | low | patch — delete the dead helper, target the indicator's semantics |
| P12 Typo | 16(c) | low | patch — one-word comment fix |
| D2 Duplicate import | 16(a), 25 | low | defer — pre-existing |
## Dev Agent Record

**Completed 2026-11-11** (subagent implementation against baseline `7a808e9` — HEAD at start, all
changes uncommitted in the working tree for the parent session's version control).

- **Model** (`EditorOverlayModel.kt`): `buildEditorSnapshot` decodes the row's owner calibration
  through `ownerGridOf` — `grid` becomes the **Effective span** (owner when present, trusted), new
  trailing `committedGrid: EditorGridSpan?` (same renderability gate as the effective grid — the
  ghost only draws a lattice the canvas could name) + `ownerSet`; phrase blocks decode against the
  effective grid (a stored owner-re-based doc decodes cleanly; a stale committed-geometry doc
  renders absent, fail-closed). `EditorPhraseBlock.barCount` added (the block chain). NEW pure
  `EditorEditState` (baseline anchor/interval = the ±2% stretch base + REVERT target, candidate,
  accumulated `primitivesApplied`) with the five transforms — `setAnchorToBarLine`, `nudgeBars`
  (refused outside `[0, totalFrames)` — the anchor never goes negative, the offending step is a
  no-op the button's disable mirrors), `rotateHalfBeats` (±2 = one beat exact, ±1 = half-beat
  floored for odd intervals), `stretchInterval` (±0.1 BPM per press from the BASELINE,
  interval = `round(2_880_000/bpm)` ≥ 1 frame, refused at the AD-29 bound — the exact-Long math
  duplicated line-for-line from `OwnerDocumentWriter` with a cross-reference so preview and
  storage can never diverge), `reverted`; plus `editorPreviewBlocks` (the chain re-base the SAVE
  will write: boundaries = candidate anchor + Σ earlier barCounts · 4 · candidate bar, labels +
  barCounts preserved, the stored decode's own visibility rule), `editorRecursor` (the cursor's
  raw frame re-classified against the candidate), `editorAnchorSelection`, and the pure App-root
  decisions `editorCloseRequest` / `editorAuditionPlan` / `editorAuditionConfirmCopy`.
- **Overlay** (`EditorOverlay.kt`): `OwnerBadge(dirty, ownerSet)` renders OWNER SET / ENGINE with
  the merged description carrying ", unsaved edits" while dirty (the `warning` bordered ring now
  reachable); the canvas renders the CANDIDATE span + previewed blocks + the COMMITTED ghost
  (dashed committed bar lines under the candidate lattice — they coincide uncalibrated); DESIGN.md
  bands 4 and 6 filled inside the reserved Column (band 5 stays reserved, unrendered): three
  labeled sub-clusters (mockup labels: selected-bar indicator `BAR n` · SET AS BAR 1 · ±1 BAR ·
  ±1/±½ BEAT · interval − `±N.N BPM` +; every press routes through the callbacks, App applies the
  pure transforms), the audition+save/revert row (AUDITION with its disabled states + the single
  status micro line + SAVE in `accent-brand` while edits pending + REVERT), and a shared
  `EditorPillButton` reused by App's two prompts. `EditorEntryIconButton`'s disabled state
  brightens per the owner decision (hairline outline kept, glyph `ink-disabled` → `control-tick`),
  extracted into the pure tested `editorEntryColors`. The cluster scrolls horizontally on narrow
  unfolded-phone widths rather than shrinking any control below 48dp.
- **Composition root** (`App.kt`): hoisted `editorEdit` (reset with every snapshot landing), the
  badge OR (`snapshot.ownerSet || editorSavedOwner` — flipped on a Saved outcome, no row refetch),
  the single `editorStatus` slot, the snapshot-open `editorAuditionBlocked` evaluation (the
  controller's `isTrackAnchoringMixCycle`, enforced again at press), the save closure (builds
  `OwnerGridCalibrationRequest(candidate, interval, primitivesApplied)` → 8.2's suspend entry
  point; Saved adopts the baseline + "Grid calibrated — applies on the track's next load." +
  prompt's save-and-close; every Rejected/Discarded/throw surfaces its booth-voice line, keeps
  the edits retained and clears a pending prompt-close so the owner can retry), the audition
  closure (`editorAuditionPlan` from live state at press → confirm dialog for a merely-PLAYING
  target → `onAuditionTrack`; refusals surface as the status line; the source resolves through
  `LibraryRepository.getById`), the primitive callbacks (SET AS BAR 1 sets the "Bar 1 set at
  m:ss.t." status), and the save-or-discard prompt wired to fold/CLOSE/system back through
  `requestCloseEditor` + the pure `editorCloseRequest`.
- **Controller** (`MixerController.kt`, sharedCore — the only sharedCore file touched):
  `loadTrack` gains trailing defaulted `transientGrid` (both `DeckAnalysisResolved` dispatches use
  `transientGrid ?: resolution.effectiveGrid` — resolver row reads untouched; `null` keeps every
  pre-existing caller byte-identical) and `onIdentityLanded`; `isTrackAnchoringMixCycle` (reads
  `lastArmedCommit` + `mixCycleEngine.inFlightCandidateTrackId`); `suspend fun onAuditionTrack` —
  armed/in-flight refusal, `Deck.canLoad` refusal, then load-stopped with the transient whose
  seek(`seekDeckToFrame` — works STOPPED)+`startHeldDeck` continuation runs INSIDE the load path
  after the fresh identity lands; the outcome is bounded-waited (8s / 25ms poll, failure detected
  via the deck's freshly-cleared status message) and returned as `AuditionOutcome`
  (Started / Refused(ARMED_IN_FLIGHT|UNDECODABLE|LOAD_FAILED)).

**Deliberate decisions the reviewer should eyeball:**

1. **The audition's seek+play continuation is an in-load callback (`loadTrack.onIdentityLanded`),
   not an external identity poll** (the Code Map's "continuation after the identity lands" is
   satisfied by a different mechanism): a poll of `nowPlayingTrackId == trackId` cannot
   distinguish the fresh load from the deck ALREADY holding that track — and "Deck N will restart
   at the cursor." is exactly the re-audition case, so a poll would pass before the fresh load
   landed and seek a stopped/absent decoder. The callback runs synchronously after the identity
   dispatch, before the analysis child (the decoder is provably open there — `deck.load` bounded
   its open above).
2. **One status slot (`statusLine`), not separately-named saveStatus/auditionStatus:** the mockup
   has ONE micro line, and the SET AS BAR 1 status ("Bar 1 set at m:ss.t.") is neither save nor
   audition — most-recent-action-wins; when no action line is pending the slot shows the
   audition-disabled reason (the mockup's two sheets show exactly these two contents).
3. **The save-or-discard prompt has a third KEEP EDITING (cancel) action** beyond the frozen
   matrix's save/discard: a two-option modal where one choice destroys the work leaves the owner
   no way out. Folding mid-edit with KEEP EDITING keeps the editor open over the folded view
   until resolved (never silent loss; the fold effect re-prompts on the next fold).
4. **The prompt shell reuses the `EditorInputBlocker` idiom, no scrim** — the token system
   defines no scrim color/alpha and the 8-1 review rejected adding one.
5. **The ±2% bound is refuse-at-boundary** (the offending button disables with the bound reason),
   matching the anchor-bounds treatment; the matrix's "clamped at the ±2% window" is the same UX
   — the candidate can never leave the window, and every candidate the UI can produce is one
   storage validates identically.
6. **The micro-stretch readout derives from the STORED intervals** (a press that cannot move the
   stored interval is an honest no-op — the readout never shows a delta that would not be saved).
7. **Audition failure surfacing:** `loadTrack` clears the deck's status message synchronously
   before its load coroutine, so a non-empty message observed during the bounded wait is THIS
   load's fresh failure — a decoder-open failure lands LOAD_FAILED in milliseconds instead of
   the full 8s budget; a genuine timeout (a wedged load, a cancelled job) surfaces the same
   refusal.
8. **A seek failure inside the audition** (decoder reposition throws — the defensive path in
   `Deck.seekTo`) leaves the deck stopped with its own error message and returns Started; the
   rare failure is honest on the deck strip, and inventing a new outcome shape for it was
   rejected as speculative.
9. **`EditorSnapshot.committedGrid` shares the effective grid's renderability gate** — on an
   owner row whose committed columns degenerate, the ghost layer renders nothing rather than a
   lattice the canvas could not name.

**Known pre-existing flake (not this story's change):** three full `:sharedCore:jvmTest` runs each
showed exactly one failing timing-sensitive sweep/restore test — a DIFFERENT test each run
(Story 5_11 CUE press-and-hold; "stopping both decks disengages auto-DJ"; Story 3_12 HELD-candidate
restore), each passing in isolation and in the class-level suite; the final full run was clean.
The 8-2 record documents the same class ("one pre-existing timing-sensitive Story 5_11 CUE test
flaked once"); these runs executed alongside the owner's live desktop client.

**Verification (JAVA_HOME = provisioned JDK 17):**
- `.\gradlew.bat :composeApp:desktopTest` — green, full fresh `--rerun-tasks` run (64 EditorOverlayModelTest +
  32 EditorOverlayTest + the full composeApp suite; all new 8-3 tests included).
- `.\gradlew.bat :sharedCore:jvmTest` — green, full suite (863 tests incl. the six new Story 8_3
  controller tests) on the final run; see the flake note above for the two earlier runs.
- `.\gradlew.bat :composeApp:compileDebugKotlinAndroid` — green (Android target compiles).

## File List

- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/ui/editor/EditorOverlayModel.kt` (modified —
  snapshot extension, `EditorEditState` + primitive transforms + preview re-base + pure App-root decisions)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/ui/editor/EditorOverlay.kt` (modified —
  OWNER SET badge + dirty dot, candidate/ghost canvas layers, primitive cluster, audition+save/revert
  row, shared pill button, brightened disabled entry)
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` (modified — hoisted edit state,
  save/audition closures, save-or-discard prompt + audition confirm, fold/close/back routing, status threading)
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` (modified —
  `AuditionOutcome`, `loadTrack` transientGrid + onIdentityLanded, `isTrackAnchoringMixCycle`, `onAuditionTrack`)
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/EditorOverlayModelTest.kt` (modified —
  21 new model tests: owner/uncalibrated snapshots, every primitive + bounds, combined primitives,
  preview re-base, cursor re-snap, close/audition decisions)
- `composeApp/src/desktopTest/kotlin/com/ocbpautomixer/app/EditorOverlayTest.kt` (modified —
  14 new compose tests + the editable harness: badge/dirty, bar-line select + SET AS BAR 1,
  beat-tick disabled, stretch clamp + readout, SAVE/REVERT, audition states + callback, status line,
  entry-color token pin; one 8-1 assertion narrowed to "audition cursor at" (the pill's own
  description now legitimately contains "audition cursor"))
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` (modified —
  6 new Story 8_3 controller tests)

## Change Log

- 2026-11-11: Story 8.3 implemented (dev). Calibration primitives (set-anchor/±bar/rotate/stretch
  with the AD-29 bound), OWNER SET badge + dirty dot, candidate-grid canvas with the committed
  ghost, audition (deck policy + confirm + press-time refusals + the AD-29 transient riding the
  normal load path), SAVE/REVERT through 8-2's guarded write, and the save-or-discard prompt wired
  to fold/close/back. Status → review. Nine documented deliberate decisions above; no deviations
  from the frozen Boundaries beyond those.

## Design Notes

- **Micro-stretch step (deliberate):** each ± press moves the effective tempo by ±0.1 BPM (interval = `round(2_880_000 / bpm)`, ≥1 frame), the readout shows the signed BPM delta — the owner-meaningful unit the mockup's `+0.0 BPM` readout implies; ~26 presses span the full ±2% window at 128 BPM.
- **Rotation/nudge bounds (deliberate):** a step that would push the anchor negative is unavailable (the button disables with the reason in its TalkBack label) rather than clamping — the anchor stays a real lattice position.
- **Audition-disabled evaluation (deliberate):** the disabled state is evaluated once at snapshot-open (8-1's no-live-follow contract) and enforced again at press time in the controller; a track that becomes armed while the overlay is open gets the press-time refusal + microcopy.
- **Transient persistence (deliberate):** `DeckState.beatGrid` is already a serialized field, and the epoch restore's `reconnectRestoredDecks` skips STOPPED decks — a merely-loaded audition deck therefore restores "as loaded" (transient intact) through existing machinery; a PLAYING audition deck follows the existing reconnect re-projection (the pre-existing 4-1 class, not this story's change).
- **Badge data:** one snapshot decode covers badge + ghost + effective grid (the owner doc rides the same `loadAnalysis` row the 8-1 fetch already reads) — no second fetch.

## Verification

**Commands:**
- `.\gradlew.bat :composeApp:desktopTest` -- green incl. all new model/overlay tests, with `JAVA_HOME` = `%USERPROFILE%\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2`.
- `.\gradlew.bat :sharedCore:jvmTest` -- green incl. the audition/controller tests.
- `.\gradlew.bat :composeApp:compileDebugKotlinAndroid` -- Android target compiles.

**Manual checks (post-build, owner device):**
- Fold7/Windows: open the editor from a deck strip and a library row; SET AS BAR 1 + rotate + stretch re-render live; AUDITION on a free deck (and the confirm path on a playing deck); SAVE on a loaded track shows the next-load line and the next load lands on the owner grid; fold mid-edit prompts.
