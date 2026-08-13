# Spine Pair Review — OCBP Auto Mixer

## Overall verdict

Mechanically clean: every color token carries a hex, every `{path.to.token}` reference in EXPERIENCE.md resolves to a DESIGN.md token by name, both spines carry the canonical sections, and decisions track the memlog and architecture ADs faithfully. Judgment gaps cluster in two places: UJ-2/UJ-4 (Prep Deck 2, The Transition) have no key flow a story-dev consumer can source-extract, and three real controls (speed-bump, mix-window buttons, master volume) lack DESIGN.md visual tokens — master volume additionally loses its load-bearing "automation never writes it" rule (AD-21). No critical findings; the pair is a workable contract with six medium repairs.

## 1. Flow coverage — adequate

Extracted all five UJs and MVP-relevant FRs/NFRs from sources; checked each for a Key Flow with named protagonist, numbered steps, climax beat, and failure path. UJ-1 (Flow A cold), UJ-3 (Flow A/Flow B), UJ-5 (Flow A warm + Flow B climax) are covered; the 45-min/no-trainwreck success criterion is carried in the Flow A climax (EXPERIENCE.md:117). Flow A/B/C all have named protagonists, numbered steps, climax beats, and failure paths.

### Findings
- **medium** UJ-4 — The transition (prd.md:33-36) has no key flow. The envelope (incoming low → parity → outgoing fade), bar/phrase alignment, and 8-bar window are carried only as scattered Component/State rows (EXPERIENCE.md:60,63,79; AD-21 refs), never walked as a sequence. A consumer building transition stories must reconstruct the journey from fragments. *Fix:* add a Flow D exercising a transition end-to-end (incoming commits at a bar/phrase start, envelope through parity, freed deck re-picked) with a mid-transition-skip failure path.
- **medium** UJ-2 — Prep Deck 2 (prd.md:24-27) has no dedicated flow. Tempo auto-lock to the playing deck's BPM, deck-2 load with filter carry-over, and jog nudge appear only as rules (EXPERIENCE.md:57-58); the jog is never exercised in any flow, and Flow B (EXPERIENCE.md:121-130) stops at loading Deck 1. *Fix:* extend Flow B (or Flow D) with deck-2 prep: filter carries over, load Deck 2, tempo auto-locks, override via slider/speed-bump, jog corrects drift without touching BPM.
- **low** FR-2.4 crossfader and FR-3.6 override behaviors are described without FR citations in EXPERIENCE.md, unlike FR-2.1/2.2/2.3/3.5 which are cited (EXPERIENCE.md:57,60,63,95). *Fix:* add the citations for traceability symmetry.

## 2. Token completeness — strong

Extracted every frontmatter token and every prose/component reference. All 13 colors carry hex values (DESIGN.md:5-17) — no missing-hex critical. Typography roles use `note:` only per the spec's platform-convention pattern (DESIGN.md:19-24). `rounded`, `spacing`, and all 11 `components` tokens are defined with values or `{path.to.token}` refs (DESIGN.md:25-36, 37-82). All EXPERIENCE.md refs resolve: `{components.automation-glow}`, `{components.tempo-slider}`, `{components.progress-line}`, `{components.sync-indicator}`, `{colors.accent-active}` (EXPERIENCE.md:56-61,65).

### Findings
- **low** The Accessibility contrast target covers only two combos — ink-primary/surface-base and accent-active/surface-base (EXPERIENCE.md:97). Load-bearing text combos used by the components (ink-secondary on surface-raised for track meta, ink-primary on surface-raised for filter chips/transport idle) are asserted "never drop below" but not checked against a stated target. *Fix:* either name a minimum AA ratio for all text-on-token combos or add the two secondary combos to the statement.

## 3. Component coverage — adequate

Cross-extracted every component name in both spines. All 11 DESIGN.md component tokens (DESIGN.md:37-82) have behavioral rows in EXPERIENCE.md Component Patterns with real rules, not one-word descriptions (EXPERIENCE.md:53-65), and vice-versa. Three control-surface elements are only partially covered.

### Findings
- **medium** Master volume (a FR-2.3 control; DESIGN.md:118, EXPERIENCE.md:21) has no component row in either spine. Its load-bearing behavioral rule — "master volume is user-only; automation never writes it" (ARCHITECTURE-SPINE.md:444, AD-21) — is absent from the UX contract entirely. A consumer extracting mixer behavior from the spines would not know automation must not write master volume. *Fix:* add a Master volume row to DESIGN.md.Components and EXPERIENCE.md.Component Patterns stating the user-only rule (AD-21).
- **medium** Mix-window buttons (fade-length buttons, FR-3.5) have a behavioral row (EXPERIENCE.md:63) but no DESIGN.md component token — no visual spec a story-dev can extract. *Fix:* add `mix-window-button` to DESIGN.md components (footprint, idle/selected state, 8-bar default label).
- **medium** Speed-bump is used in DESIGN.md Layout/Components prose (DESIGN.md:118,130) and EXPERIENCE.md (EXPERIENCE.md:22,57) but has no component token of its own — it is folded into the tempo-slider row. Visual spec (button size, placement relative to slider) is unextractable. *Fix:* either add a `speed-bump` token or explicitly scope it inside the `tempo-slider` component object.

## 4. State coverage — adequate

Walked all seven IA surfaces (EXPERIENCE.md:19-27). Empty, cold-load (both variants), loading/analysis, underrun, paused=stop, mid-transition skip, dead/revoked URI, and new-set states are all in State Patterns (EXPERIENCE.md:69-80). Offline is correctly N/A for a local-file product.

### Findings
- **low** Three states appear only as flow-failure text, not State Patterns rows: filter yields nothing (EXPERIENCE.md:130), pool exhausted / no good match (AD-7 behavior, EXPERIENCE.md:130), and folder-grant dismissed/denied at first-run (only the "MUST pick" rule, EXPERIENCE.md:71,75). *Fix:* promote these to State Patterns rows so story-dev doesn't have to read flows to find them.

## 5. Visual reference coverage — thin

Listed every file in the ux folder: `mockups/` and `wireframes/` do not exist; `imports/` and `.working` are empty directories; only DESIGN.md, EXPERIENCE.md, .memlog.md exist. Status note: no mocks exist yet — a key-screen mock is being rendered in parallel; this review treats the spine pair as referencing a not-yet-rendered asset set.

### Findings
- **medium** Neither spine states the composition-reference convention nor the "spines win on conflict" rule (the shape example does: experience-example-mobile.md:28). There are no inline links to `mockups/…`/`wireframes/…` anywhere — expected while none exist, but there is no placeholder pointer for the in-flight mock. *Fix:* once the parallel mock lands, add a composition-reference line in EXPERIENCE.md (IA or after Component Patterns) with a `mockups/<screen>.html` link plus "Spines win on conflict," and state it once.
- **low** DESIGN.md's "Serato/Virtual DJ ≈ Pioneer" alignment (DESIGN.md:94) is an inspiration reference with no committed mock/wireframe to compare against, so the alignment claim is currently unverifiable. *Fix:* verify against the first rendered mock and note the check.

## 6. Bloat & overspecification — strong

DESIGN.md carries appropriate editorial voice (permitted); every Brand & Style sentence ties to a committed decision (dark-only, no-theming, hardware-norm alignment, driving context). EXPERIENCE.md prose is disciplined — no decorative narrative; tables are used where tables work. Component Patterns are rules, not restatements.

### Findings
- **low** Layout & Spacing states literal pixels (16/4/8/16/24, DESIGN.md:118) that duplicate the `spacing` token scale ('1'–'6', DESIGN.md:30-36). A token resolver would want `{spacing.4}`-style refs. *Fix:* reference token names in the margin/gap prose, or mark the numbers as normative-for-consumers with a note they map to the scale.

## 7. Inheritance discipline — strong

`sources` in both spines are identical and resolve against `_bmad-output/` (same convention as ARCHITECTURE-SPINE.md:12-15). AD references are verbatim and correct (AD-1, AD-3, AD-4, AD-5, AD-8, AD-13, AD-17, AD-19, AD-21, AD-22 — EXPERIENCE.md:15,56-59,65,74-79,119). FR citations match source text. Glossary terms (jog, speed-bump, crossfader, progress line, tempo slider) are consistent across sources and both spines. All EXPERIENCE.md `{token}` refs resolve by name to DESIGN.md.

### Findings
- **low** UJ numbers (UJ-1..5) are never cited in the Key Flows, so UJ→flow traceability is manual. *Fix:* add a `Sources` note per flow (e.g. "UJ-1 cold path, UJ-3") mirroring the AD/FR citation habit.
- **low** Component name mismatch between spines: `transport-button` (DESIGN.md:65) vs `Transport` (EXPERIENCE.md:62), and DESIGN's backtick `deck-column` vs EXPERIENCE's `Deck column`. *Fix:* standardize on the token name (kebab) at the start of each EXPERIENCE row.

## 8. Shape fit — adequate

DESIGN.md body sections are in the canonical locked order exactly: Brand & Style, Colors, Typography, Layout & Spacing, Elevation & Depth, Shapes, Components, Do's and Don'ts (DESIGN.md:92-153). EXPERIENCE.md has all required defaults: Foundation, IA, Voice and Tone, Component Patterns, State Patterns, Interaction Primitives, Accessibility Floor, Key Flows. Frontmatter complete on both (name/status/sources/updated; DESIGN additionally description/created).

### Findings
- **medium** Inspiration & Anti-patterns is missing despite sources/memlog naming reference products (Serato, Virtual DJ, Pioneer — .memlog.md:9, DESIGN.md:94). This is a required-when-applicable section and the material exists (borrow/divergence decisions). *Fix:* add the section recording what the layout borrows from Serato/Virtual DJ/Pioneer and what it deliberately rejects (e.g. skinning, light-mode fallback).
- **low** Responsive & Platform content (multi-surface Fold7/Windows/AA, folded/unfolded) is well-covered but distributed across Foundation, IA, and Component Patterns rather than a named section. Given the example omits the section only for single-surface products, a consumer may not notice the platform matrix. *Fix:* optional — a short platform-constraints table (surface × available controls × restrictions), reusing existing content.

## Mechanical notes

- No broken `{token}` references; no missing-hex color tokens; both `sources` blocks identical and resolvable.
- Frontmatter complete on both spines; `status: draft` consistent across DESIGN.md:85 and EXPERIENCE.md:3.
- Name inconsistencies: `transport-button`/`Transport`; `deck-column`/`Deck column`; `mix-window buttons` lacks a DESIGN token; `speed-bump` lacks a token; `master volume` lacks both.
- `mockups/` and `wireframes/` absent; `imports/` and `.working` empty — consistent with the in-flight parallel mock; no spine link or conflict-resolution statement yet.
- EXPERIENCE.md accessibility vs DESIGN.md token agreement: all `{colors.*}` and `{components.*}` names match DESIGN.md YAML exactly.
## Closure record (2026-08-13)

All 12 findings (6 medium, 6 low) resolved in DESIGN.md / EXPERIENCE.md:

- **Med-1 (UJ-4 transition):** Flow D added — envelope, bar/phrase alignment, 8-bar window, mid-transition-skip failure.
- **Med-2 (UJ-2 deck-2 prep):** Flow B extended with filter carry-over, tempo auto-lock, slider/speed-bump override, jog nudge.
- **Med-3 (master volume):** `master-volume` token added (DESIGN.md) + behavioral row stating user-only rule (AD-21).
- **Med-4 (mix-window):** `mix-window-button` token added (DESIGN.md) + row cites FR-3.5.
- **Med-5 (speed-bump):** `speed-bump` token added (DESIGN.md) + behavioral row.
- **Med-6 (Inspiration & Anti-patterns):** section added — borrows (Serato/Virtual DJ/Pioneer) + rejects (skinning, light-mode, automation-fighting gestures, mix-everything cold start).
- **Med-7 (composition refs):** "Composition reference" section with mock links + spines-win-on-conflict statement.
- **Low-1 (FR citations):** FR-2.4 (crossfader), FR-3.6 (skip) added.
- **Low-2 (contrast):** AA ≥4.5:1 target stated for all load-bearing text-on-token combos.
- **Low-3 (3 states):** folder-grant-denied, filter-yields-nothing, pool-exhausted promoted to State Patterns rows.
- **Low-5 (Serato verification):** noted as verified against `mockups/mixer-unfolded.html`.
- **Low-6 (spacing tokens):** Layout & Spacing prose now references `spacing.N` tokens.
- **Low-7 (name consistency):** EXPERIENCE.md rows standardized on kebab token names (deck-column, transport-button, etc.).
- **Low-8 (UJ traceability):** Key Flows sources note added (UJ→flow mapping).
