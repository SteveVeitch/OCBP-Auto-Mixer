# Next session — Epic 8 implementation (story 8-2)

Planning session 2026-11-10/11 produced the full Owner Grid/Cue Editor increment; story 8-1
(`8-1-editor-overlay-canvas`) is **done** (implemented + 3-layer reviewed + owner-tested on
Fold7/Windows 2026-11-11). This prompt starts the 8-2 implementation session. Paste it into a
fresh session.

---

New implementation session — Epic 8, Owner Grid/Cue Editor, story 8-2 only.

Planning is complete and signed off; do NOT re-derive or reopen these settled decisions:

- **Storage (AD-29):** additive, presence-gated, nullable `owner_grid_calibration_doc` /
  `owner_cue_doc` documents on the versioned `analysis` row (the `waveform_overview` precedent) —
  **NO `CURRENT_VERSION` bump**; the **Owner-Authored Marker** keys the hard **Never-Overwritten
  Rule** (re-derivation, warm-up promotion, and re-analysis never overwrite or clear an
  owner-authored document; promotion updates engine docs only). Calibration carries anchor +
  interval in **source-file frames at the 48 kHz anchor** + provenance (primitives applied, prior
  grid fingerprint, timestamp). One Grid Calibration Doc + one Cue Doc per track; latest wins;
  clearing removes; atomic, **expected-row-guarded writes** (the 7.3 write template) that survive
  kill/restart; control-thread-only writes; no tag writes; the Suggest-candidates doc is 8.4's.
- **Effective Grid resolution:** owner calibration present → the owner grid is what the engine
  schedules against, **trusted, no confidence fallback**; absent → the engine's committed grid.
  Resolved into `DeckState`/`beatGrid` **at load, generation-guarded** — never a live mutation of
  a playing deck. An edit saved on an active track applies at the track's next load and never
  re-plans an armed/in-flight mix cycle (the 7.3 discard-on-active discipline).
- **Geometric phrase re-base:** a saved calibration re-bases the phrase map in the same atomic
  write (boundaries = owner anchor + block · 4 · bar; labels retained; no raw signals, no
  analysis pass); the outro doc's Mix-Out Point survives unchanged. On owner-calibrated rows all
  dependent-doc validation and refresh/promotion paths evaluate against the **Effective Grid**,
  never the committed column; the owner-re-based phrase doc is Never-Overwritten-protected.
- **Micro-stretch bounded to ±2%** of the current bar interval (storage validates the bound).
- **Cue semantics (AD-30, for the cue doc's schema in 8.2):** Preferred Transition Start inside
  AD-28's precedence; exact owner frame + snapped bar/phrase reading + Owner-Authored Marker.
  Note: a pre-anchor cursor position cannot be cued (lattice-locked; 8.5 owns the microcopy).
- **Uncalibrated tracks byte-identical:** no owner documents → scheduling, pick, no-repeat pool,
  AD-8 commit gate, promotion eligibility all unchanged (OGC FR-13).
- **Approved UX assumptions kept:** ghost engine-grid toggle, confirm-before-restart audition,
  fold-mid-edit save-or-discard prompt (8.3 owns the prompt UI; 8.2 owns the save path).

**From the 8-1 session (delivered scaffold 8.2 builds under — read the story file's Dev Agent
Record + Code Map, do not re-investigate):**

- Editor scaffold exists: `composeApp/.../ui/editor/EditorOverlay.kt` /
  `EditorOverlayModel.kt` (pure `EditorSnapshot`/`EditorViewportMath`/`editorPresentation`/
  `editorClosesOn`; `EditorCursor.OnGrid/BeforeGrid` + `cursorAtTap` — owner amendment:
  pre-anchor taps hold raw "before bar 1" positions), entries in DeckColumn/LibraryScreen,
  input blocker, additive read-only presence query
  (`AnalysisRepository.trackIdsWithWaveformAndGrid()`), `EditorBackHandler` expect/actual.
- 8-1 owner-testing findings to carry: (1) OPEN owner decision — the disabled edit-grid entry is
  near-invisible (dark-on-dark); brighten (hairline outline + `control-tick` glyph) or leave;
  (2) the 8.5 SET-CUE implication recorded in 8-1's Change Log (8.2's cue-doc schema unchanged).
- Read first (signed artifacts, do not re-derive): `_bmad-output/planning-artifacts/epics.md`
  (Epic 8, story 8.2's full ACs), `prds/prd-OCBP Auto Mixer-2026-11-10/`,
  `ux-designs/ux-OCBP Auto Mixer-2026-11-10/`,
  `architecture/architecture-OCBP Auto Mixer-2026-08-13/ARCHITECTURE-SPINE.md` (AD-29/AD-30 +
  inherited AD-3/9/14/26/27/28), `_bmad-output/implementation-artifacts/epic-8-context.md`
  (compiled context, current), `_bmad-output/implementation-artifacts/8-1-editor-overlay-canvas.md`.

Run `bmad-build` on story 8-2:

- Story file: `_bmad-output/implementation-artifacts/8-2-owner-grid-persistence.md`; repo story
  conventions (frontmatter `baseline_commit` = real HEAD SHA at story start; red-green-refactor;
  never mark a task done without passing tests; update `sprint-status.yaml`).
- Scope: **sharedCore storage + resolution + command plumbing** per story 8.2's ACs (the
  primitives UI + SAVE button are 8-3; do not build them here). Module split per AD-18/epic-8
  context: calibration transform, storage, and scheduler cue consumption in `sharedCore`; the
  composeApp surface stays read-only until 8-3.
- Verification: desktop-first — `.\gradlew.bat :sharedCore:jvmTest` +
  `:composeApp:desktopTest` with `JAVA_HOME` set to the provisioned JDK 17
  (`%USERPROFILE%\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2`); Android instrumented tests
  only where entry points need device checks.
- Constraints: uv-based tooling (`uv run --no-project python ...`); never hand-edit
  `epics.md`/`SDD-GATE.md`; end the session with `write-run-logs`; commits only on explicit
  request.

**Housekeeping before starting:** the working tree still carries 8-1's story changes +
the planning session's artifacts uncommitted (HEAD `bed0081`). Recommended: explicitly request a
story-scoped commit of 8-1 first (code + tests + story/sprint/deferred/log files, leaving the
planning artifacts dirty) so 8-2's diff and `baseline_commit` are clean; otherwise proceed
knowingly and record the carry-over caution in 8-2's Dev Agent Record (the 2-27/3-11 precedent).

After 8-2 lands: 8-3 (`8-3-...`) → 8-4 → 8-5 → 8-6 → 8-7, one story per session, in order.
