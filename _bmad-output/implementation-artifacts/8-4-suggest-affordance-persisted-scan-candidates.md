---
title: 'Suggest affordance — persisted scan candidates (Epic 8, story 8.4)'
type: 'feature'
created: '2026-11-13'
status: 'done'
route: 'dispatch'
review_loop_iteration: 1
baseline_commit: 4f55e42178515455521007f873d50934a868b7ef
context: []
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** `BeatGridDerivation` already computes the groove scan's evidence (`GrooveScanTrace`: per-bar masses and gate outcomes) but throws it away — it is consumed only by an opt-in audit probe. The editor's band-5 Suggest strip is an empty reservation, so the owner must hunt for bar 1 by ear while the app is sitting on the exact candidate positions it just rejected.

**Approach:** Persist the already-computed candidates at structure-capture time as a new additive, fingerprint-stamped sidecar document (`SuggestCandidatesDoc`) — the mass-gated scan bars plus the steady-start bar-0 line, nothing re-derived and no new detector output. Render them as chips in band 5; a chip tap auditions that exact frame through 8.3's existing audition path, and APPLY turns the selected chip into a normal anchor-only calibration that is saved only on SAVE.

## Boundaries & Constraints

**Always:** capture-time only — the editor reads persisted candidates and never triggers analysis (AD-8/OGC FR-6); additive, presence-gated nullable document with **no `CURRENT_VERSION` bump** and no raw signals persisted (AD-26/AD-29); writes stay control-thread-only, atomic and expected-row-guarded (the 7.3 template); appending to the document must never clear or rewrite an owner document (Never-Overwritten Rule); a track with no document keeps byte-identical behavior everywhere else (OGC FR-13); picker scoring, the no-repeat pool and the AD-8 commit gate are untouched (timing-only increment); tokens by name (UX-DR1–5), ≥48dp targets, TalkBack role+state, booth-engineer microcopy (UX-DR23/25); identical on Android and Windows.

**Never:** never run a second groove scan or any analysis on editor open, chip tap, or APPLY; never persist `StructureSignals`/waveform bytes in this document; never auto-apply a candidate (Suggest proposes, the owner disposes) and never auto-SAVE — APPLY only moves the anchor inside the existing dirty/edit flow; never add a new `OwnerCalibrationPrimitive` value (older builds fail-closed on an unknown enum, so APPLY reuses `BAR_INDEX_NUDGE`); never move the audition cursor on a chip tap; never let a missing/stale document disable any other editor feature or shrink the pickable pool.

## I/O & Edge-Case Matrix

| Scenario | Input / State | Expected Output / Behavior | Error Handling |
|---|---|---|---|
| CAPTURE | Structure capture runs and the trace reports mass-qualified bars | Document written in the same guarded publish as grid/phrase/outro: `steadyStartFrame` + one row per `massQualified` bar (`barLineFrame`, `candidateIndex`, relative mass), stamped with the current derivation fingerprint | A refused guarded write writes nothing (existing `Discarded`/`false` semantics) |
| CAPTURE-EMPTY | Capture ran but no bar qualified (or the scan early-exited) | Fingerprint-present document with an empty candidate list — captured; the steady-start chip still renders alone (no scan bar qualified) | Strip shows the steady-start chip; a refused guarded write writes nothing (existing `Discarded`/`false` semantics) |
| CHIPS | Document present with N ≥ 1 candidates | N chips (mass-descending) plus the steady-start chip last; each labeled bar · relative mass in `meta` | N/A |
| NO-DOC | Legacy row (pre-increment, or already-structured so no new capture runs) | Strip disabled with "No suggestions yet. Tap the waveform to place bar 1." — free placement still works | No analysis is triggered to fill it |
| STALE | Document's fingerprint ≠ the current derivation fingerprint, or bytes corrupt/oversized/out of bounds | Decodes to absent → same disabled strip as NO-DOC | Fail closed on read, never a crash |
| TAP | Owner taps a chip | That chip is selected (`accent-brand`) and the track auditions from that exact frame via the existing deck policy | Audition refusals (armed/in-flight, no free deck confirm) behave exactly as 8.3 |
| APPLY | A chip is selected, then APPLY | Anchor becomes that chip's bar line as one `BAR_INDEX_NUDGE` primitive; dirty dot shows; nothing persisted until SAVE | APPLY is disabled with no selection or while the strip is disabled |

**Decisions (settled at plan time, 2026-11-13):**

- **Chip labels** — a candidate at/after the anchor reads `BAR n · m%`; one before it reads `m:ss.t · before bar 1 · m%`, reusing the editor readout's existing vocabulary (`barNumberAt` → `null` there). Labels may change after a calibration. Pre-anchor chips are **kept** (they are the 100/977 position class).
- **Steady-start chip** — no mass figure; it reads `STEADY START`, plus its time when it sits before the anchor. Nothing borrowed, nothing invented.
- **CAPTURE-EMPTY (owner resolution 2026-11-13, review loop 1)** — the steady-start chip is part of the candidate set unconditionally (FR-6): a capture that qualifies zero scan bars still shows the steady-start chip alone; only an absent/stale/corrupt document disables the strip. Superseding the plan-time "nothing to suggest" wording of the CAPTURE-EMPTY row.

</frozen-after-approval>

## Code Map

- NEW `sharedCore/.../core/analysis/SuggestCandidatesDoc.kt` — `@Serializable` doc (`steadyStartFrame`, `candidates[]` = `barLineFrame`/`candidateIndex`/`relativeMass` 0..1, `derivationFingerprint = BeatGridDoc.FINGERPRINT`), `encode`/`decode` fail-closed; mirror `BeatGridDoc` (L28-156) exactly. Bounded to `GROOVE_SCAN_BARS` rows.
- `sharedCore/.../analysis/BeatGridDerivation.kt` — read-only source: `GrooveScanTrace` L839-881 (`steadyStartFrame`, `bars`, `massQualified`, `scanPeakMass`), `derive(signals, bpm, onScanTrace)` L204-253, `GROOVE_SCAN_BARS` L146. Do not change derivation.
- `sharedCore/src/commonMain/sqldelight/.../metadata/Analysis.sq` — add `suggest_candidates_doc` to the table, `insertOrReplace`, `updateOptionalStructureDocuments`, `promoteMeasuredStructure`, `selectByTrackId`.
- NEW `sharedCore/src/commonMain/sqldelight/migrations/8.sqm` — `ALTER TABLE analysis ADD COLUMN suggest_candidates_doc BLOB;` (v8 → v9, the `7.sqm` precedent).
- `composeApp/.../desktopMain/.../DesktopDatabaseDriverFactory.kt` — extend `detectLegacyVersion` (L106-124) and its KDoc list (L84-105) with two probes so a crash between `Schema.migrate` and the `user_version` write never re-applies an ALTER: 8 = the 8.2 owner columns present, 9 = `suggest_candidates_doc` present (returns 7 when the owner columns are still absent).
- `sharedCore/.../analysis/AnalysisResult.kt` — trailing defaulted `suggestCandidatesDoc: List<Byte>? = null` beside the 8.2 owner docs (L84-85).
- `sharedCore/.../metadata/AnalysisRepository.kt` — `loadAnalysis` row mapping (mandatory: `ownerRowUnchanged` compares whole rows), `saveAnalysis` merge-preserve (L196-239), `suggest` param on `updateOptionalStructureIfUnchanged` + `promoteMeasuredStructureIfUnchanged` defaulting to `expected.suggestCandidatesDoc`.
- `sharedCore/src/jvmAndAndroidMain/.../analysis/TrackAnalysisResolver.kt` — `onScanTrace` at `refreshStructureIfNeeded` (`derive` ~L629) and `promoteIfEligible` (`derive` L724); the document publishes only when the scan actually ran (a trace-less early exit keeps the row never-captured — loop 2). Leave the L627 already-structured early return alone.
- `composeApp/.../ui/editor/EditorOverlayModel.kt` — snapshot field (`EditorSnapshot` L130-141) + chip model (`buildEditorSnapshot` L159-194) + anchor-only transform on `EditorEditState` (L464-581); reuse `barNumberAt`/`formatTime`.
- `composeApp/.../ui/editor/EditorOverlay.kt` — replace the band-5 reservation (L253-254) with `EditorSuggestStrip` (UX-DR31).
- `composeApp/src/commonMain/kotlin/com/ocbpautomixer/app/App.kt` — chip tap → `startAudition`/`editorAuditionPlan`; APPLY → edit-state transform (callbacks L1118-1134).

## Tasks & Acceptance

- [x] `SuggestCandidatesDoc` + codec + invariants.
- [x] `Analysis.sq` statements + `8.sqm` additive column (v8 → v9) + `detectLegacyVersion` probes.
- [x] `AnalysisResult` field, `loadAnalysis` mapping, `saveAnalysis` merge-preserve, guarded-publish `suggest` param.
- [x] Resolver: capture the trace at both `derive` sites, keep `massQualified` bars only (`relativeMass = withinMass / scanPeakMass`), publish the document only when the scan actually ran (a scan that never ran leaves the row never-captured — review loop 2, ECH2-1).
- [x] Editor model: decode into the snapshot, mass-descending chip order with the steady-start chip last, `applySuggestedAnchor`.
- [x] `EditorSuggestStrip`: chips, APPLY, disabled microcopy, semantics, ≥48dp.
- [x] App: chip tap auditions that frame; APPLY moves only the anchor.
- [x] Tests for every I/O row (`SuggestCandidatesDocTest`, repository, resolver, model, overlay) plus the `MigrationTest` v8 → v9 case (L248-299 is the template) and the `DesktopDatabaseDriverFactoryTest` legacy-probe case.

**Acceptance Criteria:**
- Given a capture reporting mass-qualified bars, when it publishes, then one fingerprint-stamped document carries those bar lines plus the steady-start frame, and the editor shows them as mass-ordered chips with no analysis run at open.
- Given a legacy/stale/corrupt/empty document, when the editor opens, then the strip is disabled with the approved microcopy and free placement, every other editor feature, and the picker behave exactly as before.
- Given a selected chip, when APPLY is pressed, then only the anchor moves (recorded as `BAR_INDEX_NUDGE`), the dirty dot shows, nothing is written until SAVE — and a chip tap alone auditions without touching the grid.
- Given an owner-calibrated row, when a capture or promotion publishes, then the owner documents survive verbatim and only the candidate document changes.

## Verification

- `.\gradlew.bat :sharedCore:jvmTest` — green (one documented `MixerControllerTest` flake may need an isolated re-run).
- `.\gradlew.bat :composeApp:desktopTest` — green, new strip tests included.
- `.\gradlew.bat :composeApp:compileDebugKotlinAndroid` — BUILD SUCCESSFUL (parity run is 8.7's).
- Manual: scanned track → chips mass-ordered, steady-start last; tap auditions; APPLY dirties, SAVE persists; legacy track → disabled strip.

## Review Triage Log

<!-- Step-04 review 2026-11-13: three layers (blind-hunter, edge-case-hunter, verification-gap). 18 findings; every verdict verified at the cited location. -->

- G5 — **RESOLVED 2026-11-13 (review loop 1)** — intent_gap — **CAPTURE-EMPTY vs FR-6: the steady-start chip's fate when no scan bar qualifies.** Verified: `editorSuggestions` returns empty for an empty-candidate document (EditorOverlayModel.kt), so a capture whose only product is the steady-start line shows the disabled strip. The frozen I/O matrix's CAPTURE-EMPTY row ("nothing to suggest → strip disabled") contradicted the story's own AC/FR-6 ("candidates = the mass-gated bars PLUS the steady-start bar-0 line") — and the suppressed position is exactly the 100/977 class the establishment rule never re-picks. **Owner ruling: A — the steady-start chip renders alone; only absent/stale/corrupt documents disable the strip** (frozen decision recorded).
- G1 (BH1 + ECH3) — patch — **Chip labels render against the snapshot baseline, not the live candidate lattice.** Verified: `EditorSuggestStrip(span = snapshot.grid)` (EditorOverlay.kt L266-268) while the canvas uses `edit.candidateSpan(totalFrames)`; after an in-session APPLY the chips keep pre-edit labels, breaking the frozen "labels may change after a calibration" decision. Fix: pass the live candidate span.
- G2 (BH10 + ECH5 + VG-other-1) — patch — **APPLY reports "Bar 1 set at …" even when the transform no-ops** (chip frame == current anchor; APPLY twice) — status claims a set that didn't happen and no dirty dot shows. Verified in App.kt L551-555; the sibling primitives clear the status first (Review 2026-11-11 (k) discipline). Fix: only set the success line when the edit state actually changed.
- G3 (ECH6) — patch — **A chip audition's confirm copy says "restart at the cursor" though no cursor was placed.** Verified: the chip frame IS preserved through the confirm (`pending.startFrame`, App.kt L526/L1181), but `editorAuditionConfirmCopy` is cursor-worded. Fix: an origin-aware copy variant ("…at the selected suggestion.").
- G4 (BH6) — patch — **Sprint tracker token lags the story file** (`in-progress` while the spec frontmatter moved to review; the convention token is `review`). Fixed directly in sprint-status.yaml.
- G6 (ECH2) — defer — **Desktop case-3 migration crash window** (crash between `Schema.migrate` and `setUserVersion` on a `user_version > 0` DB re-runs the last migration's ALTER → "duplicate column name"). Verified at DesktopDatabaseDriverFactory.kt L55-58 — but pre-existing since 6.sqm (the probe only guards the `user_version == 0` path); 8.4 widens the population by one hop, it did not create the window.
- BH2 — rejected (low) — Off-lattice chips on beat-rotated owner-calibrated rows. Verified real (chips sit on the derivation lattice; an owner row's Effective Grid can differ by a beat), but the frozen matrix already settles the ACTIONS ("auditions/anchors at that exact frame"), and under the settled "labels may change after a calibration" reading the containing-bar label is the calibration-relative convention (`barNumberAt`). Residual is one-bar label precision on a narrow population, and any "fix" needs a semantics decision the captured intent does not ask for.
- BH3 — carried into G5 (intent_gap).
- BH4 — rejected (false) — Chip typography: the approved mockup itself styles chips at 12px/500 (editor-overlay.html L193-198, `.chip`), matching the shipped `EDITOR_PILL_BUTTON_STYLE`; DESIGN.md's `meta` note governs standalone mass text, not the chip pill.
- BH5 — rejected (false) — TalkBack: the `Surface + pointerInput + role/contentDescription` shape is the file's established, previously reviewed idiom (EditorPillButton, primitive buttons — 8.1-8.3 shipped and cross-reviewed); selection-as-text matches the sibling ghost-toggle idiom; on-device TalkBack verification is 8.7's parity gate per the story set.
- BH7 — rejected (out of scope) — No backfill for already-structured pre-8.4 rows: explicitly sanctioned by the frozen NO-DOC row ("already-structured so no new capture runs → strip disabled, no analysis triggered"), disclosed and approved at CHECKPOINT 1.
- BH8 — rejected (low) — Duplicate candidate rows from a hostile DB render duplicate chips; decode fails closed for every other hostile shape and the scan's own construction emits one row per k, so no everyday path reaches it; an invariant guard is added complexity for a hostile-input-only case.
- BH9 — rejected (false) — The `editorSuggestions` KDoc's span-filtering sentence is accurate: all-out-of-span input contributes exactly the in-span remainder ("what the canvas can name"), which for an all-out-of-span document is nothing.
- BH11 — rejected (false) — The at/after-anchor steady-start chip reads bare `STEADY START`: exactly the owner-settled frozen decision (no percentage; time only when pre-anchor).
- BH12 — rejected (false) — The Verification flake caveat documents the repo's known pre-existing timing flake family; the final full suite run was green.
- ECH1 — rejected (false) — The initial-analysis `derive` (~L470) stamps no chips, but the spec's Code Map scoped exactly the two refresh/promotion sites (both done), and every new track gains chips on its following structure-refresh pass — the established two-pass design; no user-visible gap.
- ECH4 — rejected (low) — The capture factory lacks the 1..GROOVE_SCAN_BARS index check decode enforces; the scan's own construction bounds k, and an out-of-window row would fail closed (strip disabled), never crash or mislead.
- VG-other-2 — rejected (low) — `refreshOutroIfNeeded` derives without `onScanTrace`, but it has no production caller (tests only); no row flows through it today.
- BH12-note — the first full-suite run's `MixerControllerTest` failure was NOT the documented timing flake: it was the same pre-existing row-equality class as the other four, fixed by accounting for the new additive column (MixerControllerTest.kt L2479).

### Review loop 2 (2026-11-13) — re-derivation after the G5 ruling + 4 patches; 3 layers again

- G2b — patch — **Stale pre-ruling comments at 5 sites contradicted the CAPTURE-EMPTY ruling** (the strip comment, the snapshot `suggestions` KDoc, the doc type + factory + `editorSuggestions` KDocs). Verified: exactly the claims a maintainer would "fix" back to the pre-ruling behavior. All five rewritten to the ruling. (BH2 loop-2 #1.)
- G2c — patch — **A trace-less early-exit derive stamped a placeholder "steady start" at file position 0** (ECH2 loop-2 #1): `fromScanTrace(null, fallback=grid.startFrame)` wrote an empty doc whose chip presented an unmeasured position as scan evidence. Fix: the document publishes only when the scan actually ran (`trace != null`); a scan that never ran keeps the row never-captured (disabled strip) — the honest reading of the owner's ruling. `fromScanTrace` now takes the trace directly; both publish sites pass `suggest ?: cached.suggestCandidatesDoc` so a no-evidence capture never blanks a stored doc. (medium)
- G2d — patch — **No Promoted-outcome test asserted the suggest document** (VG loop-2 #1, pre-verified): removing `suggest = suggest` from the promotion publish kept every suite green while the warm-up lane's promoted rows shipped chipless. The Story 8_2 measured-promotion test now asserts the decoded, fingerprint-stamped doc. (medium)
- G2e — patch — **The disabled-strip microcopy rendered in `InkDisabled` (~2.3:1)** (BH2 loop-2 #2): actionable guidance moved to the status-line idiom `InkSecondary` (~5.9:1). (low)
- G2f — patch — **A 0.995 sub-peak mass rendered "100%"**, colliding with the peak bar's identity (BH2 loop-2 #3): the percent now floors, so only the true 1.0 peak reads 100%. (low)
- G2g — patch — **The standard `user_version = 8` upgrade path had no factory-level test** (BH2 loop-2 #6): the two new fixtures were both `user_version == 0` probe cases; the case-3 `Schema.migrate(8, 9)` branch is now pinned with a pragma-set fixture. (low)
- G2h — patch — **`TrackAnalysisResolverTest` L824 equality didn't account for the new column** (BH2 loop-2 #12): same latent-fragility class as the six loop-1 sites; updated for consistency. (low)
- G2i — defer — **App-level chip wiring is unverified** (BH2 loop-2 #4 + VG loop-2 #2/#3, verified): `applyEditorSuggestion`'s clear-then-claim discipline, the origin threading to the confirm dialog, and the chip-tap refusal path live in the composition root, which no repo test renders (`App(` has zero desktop-test references). The pure transforms and copy wording ARE pinned at model level. Closing this needs an App-root harness disproportionate to this story.
- G2j — defer — **A partially-applied multi-ALTER migration file crashes the `user_version == 0` repair path** (BH2 loop-2 #5): the probe is per-migration-file, and 7.sqm has two ALTERs — a crash between them re-runs the whole file's first ALTER → "duplicate column name". Pre-existing (the loop-1 probe returned 7 for that shape too); per-column probe granularity or atomic migrate+pragma is the fix class.
- G2k — defer — **`setEditorAnchorFromCursor` claims "Bar 1 set at …" unconditionally** (VG loop-2 other, verified): the same no-op-claims-success class G2 fixed for APPLY, on the 8.3 sibling whose behavior this diff preserved verbatim; pre-existing.
- BH2 loop-2 #3 — rejected (frozen) — "Tap the waveform to place bar 1" understates the select-then-act flow, but the copy is quoted verbatim inside the frozen matrix; changing it is a spec renegotiation, not a code patch.
- BH2 loop-2 #4/#8 — rejected (false / low) — Re-tap re-auditions: that IS the frozen TAP row's semantics (tap = select + audition). The free-text `origin` default duplication: two internal call sites, wording pinned by test; a sealed type can land in a future refactor.
- BH2 loop-2 #9 — rejected (false) — The fingerprint-default + presence pre-parse is the codec family's deliberate pattern the spec told this story to mirror exactly (BeatGridDoc L50/L134).
- BH2 loop-2 #11 — rejected (false) — Spec template uses `in-review`, the sprint tracker uses the workspace convention `review` — two vocabularies by design; `review_loop_iteration: 1` was correct at review start (it increments when a loopback triggers).
- ECH2 loop-2 #2/#3/#4/#5 — carried — G6 (defer, case-3 window), the factory range-check and duplicate-row rejections (loop 1), and the off-lattice-label rejection (loop 1): same locations, same claims, verdicts and routes unchanged.
