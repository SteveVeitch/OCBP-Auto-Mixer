# Next session — Epic 8 implementation (story 8-1)

Planning session 2026-11-10/11 produced the full Owner Grid/Cue Editor increment. This prompt
starts the implementation loop. Paste it into a fresh session.

---

New implementation session — Epic 8, Owner Grid/Cue Editor, story 8-1 only.

Planning is complete and signed off; do NOT re-derive or reopen these settled decisions:

- **CAP-1 routing (b) stands** — no unwind, the establishment rule is kept; the editor is the
  calibration instrument; the parked candidate A/B round stays out-of-app diagnostics, not this
  increment.
- **Cue semantics (AD-30):** Preferred Transition Start inside AD-28's precedence — A anchors at
  the cued phrase/bar (S = A − R by construction; never exact-S); honored iff the full/extended
  envelope D = max(W, R) completes at/before the Mix-Out ceiling; a compression-only cue is NOT
  honored (deferred wholesale); a non-boundary cue anchors A at the cue's OWN bar line (bar-lane);
  micro-stretch bounded to ±2%.
- **Audition:** explicit fresh deck load carrying the in-editor Effective Grid (an unsaved
  transient rides the load command; audition never writes the sidecar; kill/restore restores the
  deck as loaded); confirm before restarting a merely-playing deck; blocked while the track
  anchors an armed/in-flight mix cycle.
- **Storage (AD-29):** additive presence-gated `owner_grid_calibration_doc` / `owner_cue_doc`
  (+ the Suggest candidates doc) on the versioned `analysis` row, NO `CURRENT_VERSION` bump;
  Owner-Authored Marker keys the Never-Overwritten Rule; Effective Grid resolution at load
  (never a live mutation); phrase map re-bases GEOMETRICALLY (no raw signals, no analysis pass);
  owner rows validate against the Effective Grid, never the committed column.
- **Approved UX assumptions (keep them):** the ghost engine-grid comparison toggle; the
  confirm-before-restart audition; fold-mid-edit prompts save-or-discard.

Read first (do not re-derive; these are the signed artifacts):

- `_bmad-output/planning-artifacts/epics.md` — status: final. Work ONLY from the section
  "Epic 8: Owner Grid/Cue Editor": stories 8-1..8-7 with full ACs. This session implements
  **story 8-1 (8-1-editor-overlay-canvas)** — OGC FR-1/FR-2 + UX-DR26/27/34 only. No
  primitives, no Suggest, no cue, no audition (stories 8.2–8.6).
- `_bmad-output/planning-artifacts/prds/prd-OCBP Auto Mixer-2026-11-10/` (prd.md + addendum.md)
- `_bmad-output/planning-artifacts/ux-designs/ux-OCBP Auto Mixer-2026-11-10/` (DESIGN.md +
  EXPERIENCE.md; visual reference `mockups/editor-overlay.html`)
- `_bmad-output/planning-artifacts/architecture/architecture-OCBP Auto Mixer-2026-08-13/
  ARCHITECTURE-SPINE.md` — AD-29/AD-30 (2026-11-11 amendment) plus the inherited binding
  constraints AD-3/AD-9/AD-14/AD-26/AD-27/AD-28.

Run `bmad-build` on story 8-1 (or `bmad-dev-story` for the single-story path):

- Story file: `_bmad-output/implementation-artifacts/8-1-editor-overlay-canvas.md`; follow the
  repo story conventions (frontmatter `baseline_commit` = real HEAD SHA at story start;
  red-green-refactor; never mark a task done without passing tests; update
  `sprint-status.yaml`).
- Verification: desktop-first — `.\gradlew.bat :composeApp:desktopTest` with `JAVA_HOME` set to
  the provisioned JDK 17 (`%USERPROFILE%\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2`);
  Android instrumented tests only where the entry points need device checks.
- Constraints: uv-based tooling (`uv run --no-project python ...`); never hand-edit
  `epics.md`/`SDD-GATE.md` (the skills own them); end the session with `write-run-logs`.

After 8-1 lands: run 8-2 (`8-2-owner-grid-persistence`) next, then 8-3 → 8-4 → 8-5 → 8-6 → 8-7,
one story per session, in that order (each depends only on earlier stories).
