---
title: "Sprint Change Proposal — Library scan excludes the managed folder (duplicate tracks), status-message relocation + SYNC BPM font, Android rebuild + audio diagnosis"
date: 2026-09-03
status: approved
trigger: "Project-owner user-testing session on a freshly-reset install of both targets found: duplicate library rows (each track indexed twice because the app's own managed folder lives inside the granted tree), a too-large SYNC BPM numeral (doesn't match the deck label), an unwelcome persistent 'Next track in N bars.' status line, a stale Android APK showing pre-3-9 UI, and no audio output on Android."
---

# Sprint Change Proposal — 2026-09-03

## 1. Issue Summary

A user-testing session ran both targets from a **freshly reset state** (Windows data dirs deleted; Android `pm clear com.ocbpautomixer.app`), then reported a set of issues. Every claim below was verified against the actual current source before drafting — none assumed:

1. **Duplicate tracks in the library (W1, plus W3/W7 as downstreams).** The live Windows DB (`~/.ocbp_auto_mixer/ocbp_auto_mixer.db`, inspected with `sqlite3`) had **16 rows but only 8 unique tracks**, each file appearing twice at two distinct paths:
   - `...\MP3\1. TURNO - UAV ONLINE (BONUS LEVELS).mp3`
   - `...\MP3\OCBP Auto Mixer Files\1. TURNO - UAV ONLINE (BONUS LEVELS).mp3`
   The `uri` column is `UNIQUE` with `INSERT OR IGNORE` ingest, so a genuine duplicate row is impossible — these are two **different, real file paths**. Root cause confirmed by source: `DesktopLibraryScanner.enumerateAudioFiles` (`DesktopLibraryGrantVerifier.kt:18-21`) runs `root.walkTopDown()` with **no exclusion**, so it walks the entire granted `MP3` tree *including the app's own managed `OCBP Auto Mixer Files` subfolder*, which already exists inside the grant (created by prior runs) and holds copies. The same recursive-walk-with-no-exclusion pattern is in `AndroidLibraryScanner.enumerateAudioFiles` (`AndroidLibraryGrantVerifier.kt:46-57`).
   - **W3/W7** (deck 2 auto-loading a "same name and BPM" track) are direct consequences: the picker simply selected the *duplicate row* of the same physical file. **W2/W5 are actually correct behavior** (auto-lock to the playing BPM), not bugs — once the duplicates are removed, W3/W7 resolve on their own.
2. **SYNC BPM numeral too large (W4).** In `DeckColumn.kt`, the deck-id label uses `UiType.ControlLabel` (`DeckColumn.kt:226`) while the `SyncIndicator`'s "SYNC nnn" readout uses `UiType.Display` (`DeckColumn.kt:260`). The user wants the SYNC BPM to match the deck label's size.
3. **Persistent "Next track in N bars." status line (W6).** `Command.nextTrackInMessage` (`Command.kt:290`) produces `"Next track in N bars."`, dispatched as a `DeckMessage` from `MixerController.kt:1172-1174` when a transition is planned, and rendered by `StatusMessageLine` (`DeckColumn.kt:332-341`) as its own line under the Now-Playing meta line (`{artist} · {bpm} bpm`, `DeckColumn.kt:310-320`). Because it is a "here's what's coming" message rather than task-feedback, it persists (~the whole mix window, 22s+ at the 16-bar default) until the next `DeckTrackLoaded` clears it — an unwelcome fixed line. The user's requested behavior: **suppress the "Next track in N bars" message entirely**, and relocate the *other* transient status messages (ANALYZING, ANALYSIS_FAILED, CANNOT_PLAY, POOL_EXHAUSTED, MIX_CYCLE_*, lastError) **up onto the meta line alongside the BPM**, prefixed with `" - "` (e.g. `"UAV ONLINE · 122 bpm - Mix resumed."`), and removed (prefix included) once the task that derived the message completes. The reducer already clears `statusMessage` to `""` on success (`MixerReducer.kt:67-68` on load, `:138-145` on analysis finish), so the prefix auto-disappears on completion — this is a render-layer change plus dropping the one persistent dispatch.
4. **Android UI is older (A1) — stale APK, not a code bug.** The installed APK's `lastUpdateTime` was `2026-09-02 03:25` (versionName 0.1.0). Source-level UI changes the user is missing were **committed after** that install: Story 3-9 (`ec60836`, 2026-09-03 21:28) widening the mix-window bars to `[16,32,64]`, and the 2.20/2.21/2.22 second-pass patches (`ed0e047`/`a880127`/`0167d01`) fixing EQ centering — all confirmed present in current source but absent from the installed APK. Because the deck/EQ/bars code is **shared `commonMain`**, Windows (launched fresh from current source) shows the new UI and Android (stale APK) does not. **Resolution is a rebuild + reinstall, not a code change.**
5. **Android has no audio output (A4).** Needs diagnosis before any fix. The native Oboe C++ engine is proven functional (historic instrumented tests delivered 77,760 real frames), stream config is fine, and default gains are identity (no silent default state). The gap is likely in the app decode→ring→callback path (or emulator/host audio routing), which the instrumented tests do not cover. A debug-only `AudioEngineSoakActivity` exists to isolate the engine from the app path.

None of these are PRD-goal conflicts or architecture violations: #2/#3/#5 are net-new UI refinements, #1 is a genuine bug in the ingest path (a scanner missing the managed-folder exclusion the design already implies — Story 1.6/1.2's managed folder is app-created storage), #4 is a process/parity gap (a stale APK), and #5 is an open investigation. No PRD/architecture relicensing is required.

## 2. Impact Analysis

### Epic impact

- **Epic 1 ("Music Library & Filtering")** — `done` at the story level. Story 1.2 (ingest) and Story 1.5 (unlinked/removed/malformed) own the scanner/metadata path. **One new backlog story added: 1-7** (managed-folder exclusion from scan + heal existing duplicate rows). Epic 1 is reopened to `in-progress` to carry 1-7.
- **Epic 2 ("Decks & DJ Control Surface")** — `in-progress`. **Two new backlog stories added: 2-24** (status-message relocation + drop the "Next track" line) and **2-25** (SYNC BPM numeral font parity). Both are `DeckColumn.kt`-local UI changes; 2-24 also touches `MixerController.kt:1172-1174`.
- **Epic 3 ("Hands-Free Auto-Mix Engine")** — `in-progress`, no new stories. The "Next track in N bars." message originates from an Epic 3 transition-pacing path (`MixerController.kt:1172-1174`), but the fix (suppressing the line) is a render/controller concern correctly owned by Epic 2's 2-24.
- **Epic 4 ("Sessions, Android Auto & Parity")** — `done` at the story level; no new story. Two **cross-cutting action items** are filed instead: (a) rebuild + reinstall the Android debug APK from current source as the standing parity process (closes A1), and (b) Android audio diagnosis via the `AudioEngineSoakActivity` soak harness (A4 investigation — may spawn its own story once root-caused). Story 4.4's parity gate signed off pre-2026-09-03 behavior; these changes touch cross-target surfaces (Now-Playing meta line, SYNC numeral) so the parity spot-check pattern from the 2026-09-01 proposal is referenced.

### Artifact conflicts

- **PRD**: No conflicts. FR-2.2/FR-2.3 (bidirectional true-state control surface) and the UX-DR language don't specify status-line placement; #3 is a presentational relocation, #2 is a font token change within an existing component. FR-1.1 (browse local library) doesn't specify indexing the app's own managed folder — excluding it is consistent with Story 1.2's intent (the managed folder is app-created storage for the user's files, not a separate source of tracks).
- **Architecture (`ARCHITECTURE-SPINE.md`)**: No AD violated. AD-22 describes managed-folder creation and URI mapping but does not require indexing its interior; excluding it from the pool is an AD-22-consistent interpretation. AD-18's shared-`commonMain`-UI contract is respected — all three stories touch shared (or platform-scanner) code, not the audio core.
- **UX Design (`DESIGN.md` / `EXPERIENCE.md` / `epics.md` UX-DR list)**:
  - **2-25 is a pure token change** (`SYNC` numeral from `UiType.Display` to `UiType.ControlLabel`); UX-DR13 names the component and its `display`-numeral readout, so the design doc's stated role is what's being tightened to match the observed deck header — a doc-note (one line) is warranted, not a redesign.
  - **2-24 relocates status microcopy**; `EXPERIENCE.md`'s Voice & Tone lists approved strings ("Mix resumed.", "Automation holding the EQ.", etc.) that are unchanged in content, only in placement, and the one dropped message ("Next track in 8/16 bars.") is not in the approved microcopy set — so this is consistent, and a short additive `EXPERIENCE.md` note on placement/prefix is warranted.
  - **1-7** is below the UX spine's abstraction level; no UX doc conflict.
- **Sprint tracking**: `sprint-status.yaml` needs 3 new backlog entries (1-7 under Epic 1, 2-24/2-25 under Epic 2) + 2 new `action_items` (Android rebuild/reinstall parity; Android audio soak diagnosis).

### Technical impact

- **1-7 (lowest risk, one behavior change to the ingest/scan path plus a one-time DB heal).** The scanner must exclude the directory whose name equals `LibraryConfig.managedFolderName` (default `"OCBP Auto Mixer Files"`, `LibraryConfig.kt:41`, persisted and re-derivable per `LibraryConfig.kt:27`). The `LibraryScanner.scan(identifier)` interface (`LibraryPicker.kt:60-62`) currently receives only the root identifier, so the exclusion requires threading the configured managed-folder name (or the resolved managed-folder URI/absolute path) into the scan, or matching the child directory name against the configured name inside each target's `enumerateAudioFiles`. Existing duplicate rows must then be healed: tombstone/remove the `...\OCBP Auto Mixer Files\*.mp3` URIs one time so an existing library corrects itself without a full reset (matching Story 1.5's tombstone-not-delete discipline). **Both** the desktop (`walkTopDown` filter) and Android (`listFiles` recursion) scanners change together to keep parity (NFR-1). This touches `sharedCore` boundaries (`LibraryScanner` signature / `LibraryConfig`) and both scanners — moderate, but well-bounded.
- **2-25 (smallest, `DeckColumn.kt` only).** One `style = UiType.Display` → `style = UiType.ControlLabel` at `DeckColumn.kt:260`. No state, no reducer, no test-logic change. (Confirm this doesn't break the `DeckHeader`-related accessibility/merged-node behavior — the change is only the numeral's style, not semantics.)
- **2-24 (small-to-moderate, `DeckColumn.kt` render + `MixerController.kt` dispatch).** Two parts:
  1. **Drop the persistent line:** stop dispatching `Command.DeckMessage(deckId, Command.nextTrackInMessage(...))` at `MixerController.kt:1172-1174`. (Alternatively leave the dispatch but filter it in the renderer — the story should pick the cleaner option; dropping the dispatch is simplest and avoids an orphaned unused producer.)
  2. **Relocate the remaining status messages:** in `NowPlaying` (`DeckColumn.kt:290-323`), append `statusMessage` to the `{artist} · {bpm} bpm` meta line as `" - $statusMessage"` when non-empty, and drop the separate `StatusMessageLine` row (`DeckColumn.kt:332-341`). The reducer already clears `statusMessage` to `""` on task completion (`MixerReducer.kt:67-68`, `:138-145`), so the `" - "` prefix disappears with the message — no `MixerReducer` changes needed. The cold-open branch (`DeckColumn.kt:295-300`) keeps its own placeholder + status handling (no meta line to append to there; story decides whether the cold-open status line stays as a standalone `meta` line — recommended: keep it, since there's no BPM line to relocate onto).
  - Risk note: the meta line currently truncates with ellipsis (`maxLines = 1`, `overflow = Ellipsis`) — appending status may push the artist/BPM off-screen on narrow decks. The story must consider whether to keep `maxLines = 1` (status truncated) or allow wrapping; recommended: keep single-line (driver-glanceable) — the status is supplemental and a wrapped line would violate the tight deck-column layout. The controller-side removal of the next-track dispatch is in `MixerController.kt` (sharedCore jvmAndAndroidMain) — the smallest shared-core touch in this batch; it has no test coupling to a specific message value (the dispatch site just disappears; `Command.nextTrackInMessage` and its usages/tests remain if any test pins it — story checks).
- **A4 (Android no audio)** is deliberately **not** a story yet — it needs a diagnostic first, not a spec'd code change. Sequence: rebuild + install current debug APK → run `AudioEngineSoakActivity` (440 Hz test tone, `adb logcat -s OboeEngine OboeAudioEngine ocbp-android-underrun-watcher`) → isolate engine vs. app-path vs. host routing → only then file a story with a root-caused fix. Filed as an open action item; the soak test is the gate.
- **A1 (Android stale UI)** is a **process/rebuild step**, not a code change: `gradlew :composeApp:installDebug`. Filed as an open action item under parity.

## 3. Recommended Approach

**Selected: Option 1 (Direct Adjustment), scope Moderate.** No PRD/architecture rework or MVP reduction — every item is either a genuine bug fix in an existing path (#1), a small presentational/UI refinement (#2, #3), or a process/parity gap (#4) plus an open investigation (#5). Rollback (Option 2) does not apply — nothing recently completed needs reverting; all three stories build additively.

**Effort estimate:** Medium-low — three stories, all individually small-to-moderate and low-to-medium risk. 1-7 is the only one touching the ingest/scan and DB path (the largest risk surface: threading the managed-folder name into `LibraryScanner` and the one-time DB heal). 2-24 and 2-25 are `DeckColumn.kt`-local UI work.
**Risk estimate:** Low-Medium — no render-graph/lock-free-audio-thread changes anywhere in this batch. Highest single risk is 1-7's interface change (`LibraryScanner` signature) rippling to both target scanners; mitigated by changing both together and keeping it additive (optional `managedFolderName` param or a name-match skip, not a behavioral inversion). A4 remains an open investigation with a clear diagnostic gate before any code is committed.

## 4. Detailed Change Proposals

### 4.1 New Story 1-7 — "Library scan excludes the app's managed folder; heal existing duplicate rows" (backlog, to be created via `bmad-create-story`)

**Files:** `LibraryPicker.kt` (`LibraryScanner` interface — additive `managedFolderName` awareness), `DesktopLibraryGrantVerifier.kt` (`enumerateAudioFiles` filter), `AndroidLibraryGrantVerifier.kt` (`enumerateAudioFiles` recursion skip), ingest wiring in `App.kt`/`LibraryPicker.kt`, and a one-time DB heal of existing `OCBP Auto Mixer Files`-nested rows.

```diff
  // DesktopLibraryGrantVerifier.kt — enumerateAudioFiles(root): List<AudioSource>
  private fun enumerateAudioFiles(root: File, managedFolderName: String?): List<AudioSource.FilePath> =
      root.walkTopDown()
+         // skip the app's own managed folder (copies inside it are not separate library tracks)
+         .filter { !(it.isDirectory && it.name == managedFolderName) }
          .filter { it.isFile && it.extension.lowercase() in AUDIO_EXTENSIONS }
          .map { AudioSource.FilePath(uri = it.absolutePath, path = it.absolutePath) }
```

```diff
  // AndroidLibraryGrantVerifier.kt — enumerateAudioFiles(root): List<AudioSource>
  private fun enumerateAudioFiles(root: DocumentFile?, managedFolderName: String?): List<AudioSource.ContentUri> {
      ...
      for (child in root.listFiles()) {
          when {
+             child.isDirectory && child.name == managedFolderName -> { /* skip managed folder */ }
              child.isDirectory -> result += enumerateAudioFiles(child, managedFolderName)
              ...
```

**Acceptance Criteria (high-level; to be finalized in-story):**
- Scanning a grant that contains the configured `managedFolderName` directory excludes that directory's contents from the ingest results on **both** targets (NFR-1/AD-18).
- A custom-renamed managed folder (Story 1.6) is still excluded (exclusion keys off `LibraryConfig.managedFolderName`, not a hardcoded string).
- Existing duplicate rows whose path lies under the managed folder are healed once (tombstoned-with-missing-flag per Story 1.5 discipline, never a mid-session delete), so a currently-affected library self-corrects; re-grant also stays idempotent (no duplicate rows).
- The scanner change is additive and safe when `managedFolderName` is absent (default `null` → no behavioral change for callers that don't pass it).

**Rationale:** resolves W1 and its downstream W3/W7. Without it, any library whose granted tree contains the managed folder (the app's own default layout) shows every track twice.

### 4.2 New Story 2-24 — "Status messages relocate to the Now-Playing meta line; drop 'Next track in N bars'" (backlog, to be created via `bmad-create-story`)

**Files:** `DeckColumn.kt` (NowPlaying `:290-323`, StatusMessageLine `:332-341`), `MixerController.kt` (`:1172-1174`), optional `Command.kt` / `Command.nextTrackInMessage` cleanup if untested.

```diff
  // NowPlaying — loaded branch (DeckColumn.kt:302-322)
  Column(verticalArrangement = Arrangement.spacedBy(UiSpacing.S1)) {
      Text(text = title, ...)
      if (metaParts.isNotEmpty()) {
+         val status = state.statusMessage
          Text(
-             text = metaParts.joinToString(" \u00B7 "),
+             text = if (status.isEmpty()) metaParts.joinToString(" \u00B7 ")
+                    else metaParts.joinToString(" \u00B7 ") + " - $status",
              ...
          )
      }
-     StatusMessageLine(state = state)   // removed: no longer its own line
  }
```

```diff
  // MixerController.kt — transition-plan publish (1171-1174): drop the persistent next-track line
  publishEnvelopeChange(freedDeckId, transitionPlan.incoming)
- store.dispatch(Command.DeckMessage(freedDeckId, Command.nextTrackInMessage(store.state.value.mixWindowBars)))
```

**Acceptance Criteria (high-level):**
- The `"Next track in N bars."` line no longer appears anywhere on either deck.
- All other transient status messages (ANALYZING, ANALYSIS_FAILED, CANNOT_PLAY, POOL_EXHAUSTED, MIX_CYCLE_*/REFUSED/FAILED, `lastError`) render on the same line as `{artist} · {bpm} bpm`, appended with `" - "`.
- When the task that produced the message completes (analysis finishes → reducer clears to `""`; a terminal error → next load/stop clears it), the message **and** the `" - "` prefix disappear, leaving only the BPM line.
- The cold-open branch (no track loaded) keeps its placeholder + status feedback (no BPM line exists to relocate onto).
- `Command.nextTrackInMessage` is removed (in the dispatch) without breaking any test that pins it — story verifies and removes/adjusts only what the dispatch removal makes dead.

**Rationale:** resolves W6 per the project owner's explicit direction — suppress the persistent future-timing line, but preserve the other transient feedback relocated beside the BPM rather than on its own line.

### 4.3 New Story 2-25 — "SYNC BPM numeral matches the deck label size" (backlog, to be created via `bmad-create-story`)

**Files:** `DeckColumn.kt` (`:260`).

```diff
- // SyncIndicator numeral — show "SYNC nnn" at the development-scale numeral (larger than the deck label)
- style = UiType.Display,
+ // match the deck-id label's ControlLabel size (user-requested parity within the deck header)
+ style = UiType.ControlLabel,
```

**Acceptance Criteria (high-level):**
- The `SyncIndicator`'s "SYNC nnn" readout uses the same `UiType.ControlLabel` style as the adjacent `DeckHeader` deck-id label, so the two read at the same size.
- Semantics/accessibility `contentDescription` unchanged (the change is style-only; verify against the `DeckHeader` non-merging-node behavior already established in Story 2.20).
- Any pre-existing test that pins `UiType.Display` for the SYNC numeral is updated to the new token.

**Rationale:** resolves W4 — a font-token parity fix inside an existing component.

### 4.4 `sprint-status.yaml` — new entries

```diff
  epic-1: done
+   # Sprint Change Proposal 2026-09-03 (sprint-change-proposal-2026-09-03.md): library scan
+   # indexed the app's own managed folder (duplicate tracks); exclude it + heal existing rows.
+  1-7-library-scan-excludes-managed-folder: backlog
+ epic-1: in-progress

  epic-2: in-progress
    ...
    2-23-bpm-analysis-range-selector: done
+   # Sprint Change Proposal 2026-09-03: status-message relocation + drop 'Next track in N bars'
+  2-24-status-message-relocation: backlog
+   # Sprint Change Proposal 2026-09-03: SYNC BPM numeral size parity with the deck label
+  2-25-sync-bpm-numeral-size-parity: backlog
```

New `action_items` entries:

> **Epic 4 — Action:** Android APK was stale (`lastUpdateTime 2026-09-02 03:25`) and predates Stories 2.20/2.21/2.22/3-9, so the `ocbp_fold` emulator showed pre-3-9 UI (4/8/16 bars, left-aligned EQ) while Windows showed current source — a process/parity gap, not a code bug. **Owner:** Amelia (Dev). **Status:** open. **Note:** rebuild + `:composeApp:installDebug` from current source and re-verify the deck/EQ/bars surfaces on both targets; fold a "reinstall from current source before manual parity pass" step into the standing parity method notes.

> **Epic 4 — Action:** Android plays no audio (A4). Native Oboe engine is proven functional; default gains are identity; gap is unconfirmed between the app MediaCodec→ring→callback path and emulator/host audio routing. **Owner:** Amelia (Dev) / Murat (Test). **Status:** open. **Note:** diagnostic-first, no code until root-caused: rebuild + install current debug APK, run `AudioEngineSoakActivity` (440 Hz tone; `adb logcat -s OboeEngine OboeAudioEngine ocbp-android-underrun-watcher`), then isolate engine vs. app-path vs. host routing; file a story with the confirmed root cause.

## 5. Implementation Handoff

**Scope classification: Moderate** — three new backlog stories across two epics (one reopened, one in-progress) plus two cross-cutting Android action items; real but well-bounded engineering; no PRD/architecture rework.

- **Immediate (this session):** apply the `sprint-status.yaml` entries above; file the two `action_items`.
- **Next (Developer agent via `bmad-create-story` + `bmad-dev-story`, suggested order):**
  1. Story 2-25 (SYNC BPM font) — smallest, independent, fastest green.
  2. Story 2-24 (status-message relocation + drop next-track line) — independent UI/controller change.
  3. Story 1-7 (managed-folder scan exclusion + heal) — the only ingest/DB-touching story; do after the UI stories are clear, in case its `LibraryScanner` interface change needs focused review.
  4. Android action items in parallel (repaint from current source for A1; soak diagnosis for A4).
  5. Re-verify Story 4.4's parity spot-check pattern on the changed surfaces (Now-Playing meta line, SYNC numeral, library list) once 2-24/2-25/1-7 land.
- **Success criteria:** no duplicate rows and no managed-folder copies in the library on fresh scan (and healed on existing); SYNC BPM read at the same size as the deck label; transient status messages shown on the BPM line with `" - "` and cleared on completion, with no "Next track in N bars" anywhere; Android rebuilt from current source shows 16/32/64 bars + centered EQ; and Android audio either confirmed working (resolved by rebuild) or isolated to a root-caused path via the soak harness.
