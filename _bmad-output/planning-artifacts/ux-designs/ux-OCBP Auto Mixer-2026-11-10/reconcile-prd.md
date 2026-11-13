# Reconciliation — Owner Grid/Cue Editor PRD vs Editor UX Spines

- **Date:** 2026-11-10
- **Input (authoritative):** `planning-artifacts/prds/prd-OCBP Auto Mixer-2026-11-10/prd.md` + `addendum.md` (esp. §C UX-DR22 composition note)
- **Artifacts checked:** `DESIGN.md` (UX-DR26–35) and `EXPERIENCE.md` in this folder — both `status: draft`
- **Baseline for token semantics:** `../ux-OCBP Auto Mixer-2026-08-13/DESIGN.md` + `EXPERIENCE.md` (`status: final`, updated 2026-10-31)

**Verdict: no material gaps.** All thirteen FRs have a spine home or are deliberately engine-side
only; the UX-DR22 composition matches addendum §C in all four required elements; every color
reference is by token name with zero new hex; marker assignments are defensible with one flagged
tension. **3 minor spec gaps + 2 token/wording tensions** should be resolved before the spines go
`final` (§6). Nothing upstream was silently dropped or contradicted.

---

## 1. FR coverage — every PRD FR has a spine home or is deliberately engine-side (check a)

| FR | Requirement (one line) | Spine home | Verdict |
|---|---|---|---|
| FR-1 | Editor Overlay + Waveform Overlay; presence-gated elements; tokens by name (UX-DR1–5); no glow; drag/scrub = editor-only | DESIGN UX-DR26 `editor-overlay` + UX-DR27 `waveform-canvas`; EXPERIENCE Foundation + waveform-canvas pattern | ✓ Home (visual + behavioral) |
| FR-2 | Entries: deck waveform area + library row, unfolded-only; deck-entry disabled microcopy; fold-mid-edit never silent | DESIGN UX-DR26 (entries, UX-DR19/20); EXPERIENCE IA + entry rules + "Fold mid-edit" state | ✓ Home (entry *affordance* detail — G1) |
| FR-3 | Bar-Index Nudge: select bar line → SET AS BAR 1; trusted grid; provenance; atomic consistency | DESIGN UX-DR28; EXPERIENCE bar-index-nudge + "Calibration applied (preview)" state | ✓ Home (persistence/provenance itself is engine-side; the visible projection — instant re-render, OWNER SET badge — is present) |
| FR-4 | Beat-Phase Rotate ±1 beat / ±½ beat; combination calibrations | DESIGN UX-DR29 (four round buttons); EXPERIENCE beat-phase-rotate (65 = nudge + 1-beat rotate noted) | ✓ Home |
| FR-5 | Interval Micro-Stretch, drift-scale bound, delta readout | DESIGN UX-DR30 (`display` numerals readout); EXPERIENCE interval-micro-stretch | ✓ Home (bound left to architecture, as PRD assumes) |
| FR-6 | Suggest: scan candidates + steady-start bar-0 line; tap = audition, APPLY = calibration; disabled-with-microcopy; never triggers analysis; propose/dispose; free placement always available | DESIGN UX-DR31 `suggest-strip`; EXPERIENCE suggest-strip + "No Suggest candidates persisted" state + entry rule "editing never triggers analysis (AD-8; SM-C2)" | ✓ Home |
| FR-7 | Cue authoring/storage: snap to containing bar line, show snapped reading, CLEAR removes, one per track, re-snap when grid changes, exact frame retained | DESIGN UX-DR32 `cue-author`; EXPERIENCE cue-author ("Cue set at bar 24.") + waveform-canvas ("a calibration re-renders instantly, phrase blocks and cue re-snap") | ✓ Home (storage semantics engine-side; authoring UX complete) |
| FR-8 | Preferred Transition Start inside AD-28 precedence | Engine-side scheduling. User-facing projection = cue marker (UX-DR32) + Flow E3 ("anchors at the cued boundary, Mix-Out ceiling respected") | ✓ Deliberately engine-side (see G3 for the honored/not-honored surface) |
| FR-9 | Audition: fresh deck load carrying the in-editor grid (saved or unsaved), from a chosen position; confirm on a merely-playing deck; unavailable while armed/in-flight | DESIGN UX-DR33 `audition-control`; EXPERIENCE audition-control (deck policy: free deck else the holding deck; confirm microcopy) + "Track armed / in-flight" state | ✓ Home (cue/anchor entry points implicit — G2) |
| FR-10 | Never-Overwritten Rule + active-track discipline; edits via AD-3 command pipeline; save on active track applies next load | Engine-side invariants. Spine home = UX-DR35 save-revert ("through the AD-3 command pipeline") + EXPERIENCE Foundation ("pure projection, never a direct mutator") + save-next-load microcopy + audition disabled when armed | ✓ Home for the user-facing half; rest deliberately engine-side |
| FR-11 | Persistence & integrity (one doc each, atomic, expected-row-guarded, kill/restart) | None — no user-facing requirement | ✓ Deliberately engine-side |
| FR-12 | MixPlan recording of owner-signal influence | None in the spines | ✓ Deliberately engine-side (replay/inspection tooling, not editor UI — but see G3) |
| FR-13 | Uncalibrated tracks unchanged | Engine-side invariant. UX projection = owner-badge ENGINE state (UX-DR34) | ✓ Home (badge is the visible "no owner docs" state) |

Increment NFRs: NFR-A (both targets, unfolded, one shared surface) ✓ DESIGN Layout + EXPERIENCE
Foundation; NFR-B/C (sidecar-only, tags untouched) engine-side ✓ correctly absent from UI; NFR-D
(live set continues; live grid never mutates) ✓ state patterns "Track loaded and playing" /
"Track armed / in-flight"; NFR-E (UX-DR1–5 tokens, UX-DR23 floor, UX-DR25 voice) ✓ implemented
(§2 and nits below).

## 2. Token consistency — UX-DR1–25 used by name, consistent with MVP meaning (check b)

- **Colors:** every reference is `{colors.*}` by name; frontmatter declares "zero new colors";
  no hex anywhere in either spine. ✓ (UX-DR1)
- **Spacing:** margins `spacing.4` (16), intra-sub-cluster `spacing.1` (4), between controls
  `spacing.2` (8), major surfaces `spacing.5` (24) — all on the MVP scale. ✓ (UX-DR2)
- **Typography:** `display` tabular for bar·time and interval-delta readouts, `control-label` on
  buttons/chips, `meta` on phrase labels / candidate masses / provenance notes — matches MVP
  roles exactly, including the "never shift width" rule. ✓ (UX-DR3)
- **Shapes:** overlay `lg`/full-bleed, chips + owner badge `sm`, primitive/audition buttons
  `full` (gripped), marker flag caps `full` — on-scale and applied per component. ✓ (UX-DR4)
- **Elevation:** flat tonal layering; "the only energy in the editor is the marker colors
  themselves — never a glow, never decoration." ✓ (UX-DR5)
- **By-ID references:** UX-DR17 (explicitly disclaimed for the editor — a live-control semantic),
  UX-DR19/20 (unfolded-only enforced in both spines), UX-DR22 (composition bullet) — all used
  consistently with MVP meaning. ✓
- **Traceability nit:** UX-DR23 and UX-DR25 are fully implemented (EXPERIENCE "Accessibility
  Floor"; "Voice and Tone") but never cited by ID, while the PRD's NFR-E names both. Add the two
  IDs when the spines go final.

## 3. Marker color assignments vs MVP token semantics (check d)

| Assignment | MVP meaning | Verdict |
|---|---|---|
| `accent-brand` anchor (bar-1) marker + selected/pressed controls | "primary transport/active state… primary actions" | ✓ Consistent — the Downbeat is the primary object of the edit |
| `accent-active` owner cue marker | "automation-engaged glow and locked sync — the one 'energy' color. Drawn only as a halo on a control automation currently drives; never decoration" | ⚠ **Tension — the one bend in the increment.** The cue marker is a static line/flag, not a halo, on an owner preference rather than a driven control. The spine argues it explicitly ("Reads as the engine-lock preference the scheduler honors when feasible; in the editor this is state display, never the glow"), which keeps the *glow* rule intact and maps the *engine-honored* semantics — defensible, but confirm before `final`, or move the cue to a `surface-raised` + `accent-brand` flag pairing and leave `accent-active` exclusively live-control |
| `warning` Mix-Out ceiling line | "analysis-pending / loading attention… Bordered, never a fill" | ✓ Bordered vertical line, "same bordered-attention semantics as analysis-pending"; Do/Don't row explicitly bans filled danger areas |
| `warning` unsaved-edits dirty dot (owner-badge) | same token | ⚠ Nit: `warning` now carries three meanings in one surface (ceiling line, dirty dot, analysis-pending entry marker), and a dirty dot is a *filled* mark, straining "bordered, never a fill." Either outline the dot or note the exception |
| `control-cap` audition cursor + grab handle | "fader caps and slider thumbs: the gripped, raised element" | ✓ Consistent — the cursor is the gripped, scrubbed element |
| `control-tick` beat ticks + ghost engine-grid | "scale ticks and readout markers on tracks" | ✓ Consistent (beat ticks *are* ticks; dashed ghost layer is a comparison layer, marked as an assumption) |
| `ink-disabled` bar lines + disabled chips | "inactive scale ticks, placeholder readouts" | ✓ Consistent |
| `ink-secondary` waveform body / phrase labels | metadata color | ✓ Consistent — legible, never competing with the grid |
| `surface-raised` + `border-hairline` phrase blocks | "panels that lift off the canvas" | ✓ Consistent |
| `failure` | unlinked-folder/re-grant flag | Unused — no re-grant context in the editor; ✓ deliberate |

**No glow in the editor:** explicit in both spines (DESIGN Brand & Style "The editor never wears
the automation glow (UX-DR17 is a live-control semantic)"; EXPERIENCE Interaction Primitives).
✓ Check passes.

## 4. UX-DR22 composition vs addendum §C (check c)

| §C required element | DESIGN.md | EXPERIENCE.md |
|---|---|---|
| Waveform drag/scrub positions the editor's own view and Audition point | Do/Don't: "Waveform drag scrubs the EDITOR (view + cursor)" | Interaction Primitives bullet: "positions the editor's own view and audition point" |
| …never writes to a live deck control | Do/Don't: "Waveform drag writing to a live deck control" (Don't column) | same bullet: "never writes a live deck control" |
| The editor carries no automation-glow semantics | Brand & Style + UX-DR27 context | "The editor never wears the automation glow" |
| While the overlay is open it owns input; the surface beneath is not gesture-targetable | UX-DR26: "The surface beneath is not gesture-targetable while open" | Foundation: "while it is open it owns input, and the surface beneath is not gesture-targetable" |
| "State this explicitly… so the banned-gesture list never reads as violated" | ✓ (Do/Don't row) | ✓ (dedicated **"UX-DR22 composition"** bullet + "the 3s automation-resume rule does not apply inside the editor") |

All four §C elements present and explicit in both additions. ✓ **Composition matches.**

## 5. Qualitative input coverage — what the spines keep and what they drop (check e)

**Kept:** the "workshop behind the stage" tone (DESIGN Brand & Style); "the owner's ear as direct
ground truth / retires the verbal protocol" (EXPERIENCE Foundation); failure-class→primitive
mapping surfaced per component (which-bar 231/176/977/100; meter/fit-phase 65/13/126; the
65 = nudge + rotate combination); the stranded-row batch workflow (Flow E2, incl. the
"re-promotion alone will not fix these" rationale via the library entry point); 68's
Suggest-A/B + Audition resolution path; ghost engine-grid comparison ("sees where the engine
believes bar 1 is"); audition through the deck path as the CAP-2-corrected ground truth
(FR-9/E1, implicit); addendum §B decisions all respected — A-anchoring (E3), no deck start-in
(absent), no folded hosting (unfolded-only), both entry points kept, no separate preview
pipeline (fresh deck load, no new audio path).

**Dropped (minor, qualitative only):**
- **Addendum §D comparables** (Rekordbox grid edit mode, Serato grid editing, Traktor auto grid
  + manual adjust) — the MVP spine carries an "Inspiration & Anti-patterns" section; the
  increment spines have no equivalent. One borrowed-prior-art line would anchor the editor's
  visual language claims.
- **"Decide in seconds which failure class it is"** (JTBD) — supported implicitly (ghost toggle +
  audition + class labels in the component rules) but no affordance names the class for the
  *current* track. Acceptable; note only.

## 6. Gaps

- **G1 [minor spec gap] — Entry affordances unspecified.** FR-2's two entries exist in the IA
  ("Deck waveform area click"; "Library row → edit grid/cue"), but neither spine defines the
  row-level affordance: the MVP `library-row` is a 48dp tap-to-load row, and adding an
  "edit grid/cue" action needs a specified secondary target (trailing button, long-press,
  etc.) that does not collide with tap-to-load or the ≥48dp floor (UX-DR18). The deck-waveform
  entry likewise has no discoverability spec on an area the MVP (2026-10-31) declared a passive
  projection. Needs a small entry-affordance component or an explicit note.
- **G2 [minor spec gap] — Audition-from-cue / audition-from-anchor are only implicit.** FR-9
  lists four audition position sources (cursor, Suggest Candidate, cue, anchor). Suggest chips
  got an explicit tap-to-audition affordance; the cue and anchor did not — they are reachable
  only by first tapping to move the cursor (which snaps to the nearest grid element). Add
  explicit affordances (e.g., tapping a marker flag = "audition from here") or state
  cursor-snap as the canonical path in the audition-control rules.
- **G3 [minor ambiguity] — Cue honored/not-honored has no owner-visible surface, and the spines
  never say that is deliberate.** FR-8/FR-12 record the outcome + reason in the MixPlan; Flow E3
  calls the failure "engine-side, not editor," but no state pattern or microcopy line states
  that the editor deliberately does not display it. One State Patterns line ("Cue outcome is
  recorded in the MixPlan; the editor does not surface it") closes the ambiguity against SM-2's
  "every deviation is recorded."
- **G4 [minor token semantics] — The accent-active cue-marker tension plus warning overload and
  the filled dirty dot** (detail in §3). Resolve before `status: final`: either keep with the
  stated rationale recorded, or re-pair the cue marker; outline the dirty dot or note the
  exception to "bordered, never a fill."
- **G5 [minor internal consistency] — Flow E2 step 3 wording contradicts the interaction model.**
  "He taps the waveform to place bar 1 freely" reads as tap-to-set-bar-1, but the rules say tap
  sets the audition cursor (with snap) and bar-1 placement is select-then-act on a bar line
  (UX-DR28). Reword to "selects a bar line, presses SET AS BAR 1."

**Non-blocking nits:** UX-DR23/UX-DR25 not cited by ID (traceability vs PRD NFR-E); §D
comparables dropped; "runs through the normal engine path / no separate preview pipeline" is
implied by "fresh deck load" but not restated verbatim in EXPERIENCE.

## 7. Deliberately engine-side — no spine home required

FR-8 scheduling precedence mechanics, FR-10 Never-Overwritten/promotion internals, FR-11 atomic
persistence, FR-12 MixPlan fields, FR-13 engine invariant, NFR-B (sidecar-only docs) and NFR-C
(tags untouched). Each has its user-visible projection present where one exists: owner-badge
OWNER SET/ENGINE states, save-next-load microcopy, disabled-with-microcopy states
(armed/in-flight, no waveform, no candidates), presence-gated canvas rendering.
