# Deferred Work

## Deferred from: v1.0.0 listening pass (2026-11-10) — CAP-1 remainder, open

- **Established-groove anchor still mis-lands on the audible downbeat for several tracks — signed, per-track error** (`sharedCore` `BeatGridDerivation.grooveEstablishedAnchor`, shipped as CAP-1 `188f169`). The owner's live replay of the 2026-11-08 evidence transitions (v1.0.0 build `c53afbd`, Windows) heard A1 977 ~4 beats late, A5 100 ~12 beats late, A6 65 ~2 beats EARLY, A3 114 ~8 beats suspect (inconclusive, needs re-run); A2/A4 heard no complaint. Scheduler-side ruled clean by read-only DB audit: every flagged plan's `incomingPreRollFrames` matches the track's current re-derived anchor within ≤300 frames (977 −69, 100 −115, 149 −299, 65 +711), and A1's alignment A (10,852,800) is a genuine phrase boundary of outgoing 17's re-based phrase map. The 2026-11-08 mis-anchor diagnosis ("label one bar before true groove") does NOT hold as a single uniform error: the remaining defect is anchor-truth (rule lands ≠ audible groove, direction varies per track) or S/audible-start delivery vs the displayed marker (Pass D mismatch reported on A1/A5, early-vs-line on A6). Evidence: `_bmad-output/test-artifacts/listening-pass-results-v1.0.0.md`, screenshots in `listening-pass-v1.0.0-screenshots/`, audit sweep `_bmad-output/test-artifacts/cap1-downbeat-audit-all-2026-11-09.txt`.
- **Per-track correlation of the audit's anchor moves vs the owner's ear is unresolved** (from `cap1-downbeat-audit-all-2026-11-09.txt`): 977 +1.01 bars / heard ~1 bar late; 100 +1.00 / heard ~3 bars late; 114 +1.05 / heard ~2 bars (suspect); 65 **−1.74 (backward)** / heard ~0.5 bar early; 178 +0.00 (same-bar) / outgoing of the worst-heard transition. The only backward mover (65) is also the only early report — the rule's per-track landing error appears signed and possibly multi-bar, not a uniform ±1-bar bias.
- **Open leads resolved/scoped 2026-11-10** (read-only first — investigation artifact
  `cap1-lead-investigation-2026-11-10.md` + focused probe rerun 2026-11-10, see below): (1)
  **Phrase-map re-basing CONFIRMED CLEAN** — every MEASURED row's phrase doc is derived from and
  validated against the committed grid anchor per track (`PhraseDerivation.kt` + DB docs
  17/65/100/977 all re-based; stale maps cannot survive a grid change via
  `PhraseMapDoc.validSpans`/`isCompatibleWith`); (2) **65's old-vs-new anchor A/B mapped for owner
  listening** — candidates 22.45 s (old) vs 20.05 s (new) vs 20.74 s (+2 beats from new), each
  verdict mapping to a distinct rule defect (rule undershoot / half-bar grid phase / rule
  correct); (3) **178/A5 decomposed — MVP-mode confirmed** (178 BPM_FALLBACK + empty phrase map →
  mode "mvp" bar-lane on a **pre-CAP-1 anchor phase**) AND a **stranding finding** (114/149/178
  committed BPM_FALLBACK conf 0.0 on their PRE-CAP-1 anchors while the 2026-11-09 audit probe's
  same-code fresh capture produced MEASURED fits: 114 → 2,189,280 @ 0.92, 149 → 2,742,240 @ 0.76,
  178 → 151,680 @ 0.77); (4) **marker-vs-audible-start RECLASSIFIED** — marker projection verified
  plan-faithful end-to-end (`publishBlendTimingMarkers` + `DeckColumn` committed override), so the
  A1/A5/A6 mismatch is the anchor-truth class showing through honest markers, not a UI defect.
- **Stranding nuance (2026-11-10 probe rerun):** the rerun showed the export dir is now **post-
  sweep** state (65/100 exports carry the CURRENT committed docs → "not promotion-eligible" =
  post-CAP-1 fingerprints; 114/149/178 exports carry the BPM_FALLBACK relabels). So the LIVE
  promotion/relabelling lane **did visit all six rows** — and the pre-sweep coordinates survive
  ONLY in `cap1-downbeat-audit-all-2026-11-09.txt`. Crucially, `isPromotionEligible`
  (`TrackAnalysisResolver.kt:608`) admits BPM_FALLBACK rows unconditionally, and the
  `BeatGridDoc` KDoc documents the fallback relabel as "retained legacy MVP grid — legacy anchors
  preserved" (Story 7.2 marker repair): the three rows are designed to be re-promoted on the next
  warm-up encounter, but had not re-captured by the time of the listening pass ('0-stuck' was the
  audit PROBE's row count, not a live-queue completion record). Remediation = owner runs Scan
  Library (or a live session long enough to churn the warm-up queue) then re-judge A5; code-level
  follow-up = a warm-up completion invariant so "the sweep completed" is not inferable from a
  probe artifact alone. *The 2026-11-09 checklist's "264-row sweep already completed" phrasing
  therefore overstated the live lane — corrected 2026-11-10.*
- **Anchor-truth instrument built 2026-11-10 (approval recorded):** `BeatGridDerivation.derive`
  gained an opt-in `onScanTrace` ([GrooveScanTrace] — per-candidate-bar masses/gates emitted
  inline, nothing re-derived; unset ⇒ byte-identical behavior; **collect-then-select so the trace
  shows the whole bounded window while the selected anchor stays "earliest qualifying bar with a
  successful snap"**), the resolver gained a diagnostics-only `captureStructureSignals` delegator,
  and the audit probe prints the trace for focused rows behind `OCBP_DOWNBEAT_GROOVE_TRACE=1`
  plus retained-grid notes on fallback rows. Full-window run (all six ids, ~4 min):
  `_bmad-output/test-artifacts/cap1-downbeat-audit-focused-65-100-114-149-178-977-groovetrace-
  2026-11-10.txt`. All rule fixtures re-ran green
  (`BeatGridDerivationTest`, `TrackAnalysisResolverTest`, `StructureDegradationResolverTest`).
- **Owner groove-landing verdicts received 2026-11-10 evening — the CAP-1 rule is 3-for-3
  WRONG on the involved tracks.** Dedicated file listens (not in-mix): 65 → 0:22.45 (OLD anchor
  1,077,600; ≈7 beats after the rule's k=1 pick = k=2's bar line minus 1 beat on today's fit —
  NOT a current-lattice bar line; the old coordinate belongs to a pre-6.5-era grid), 100 →
  ≈0:11.0 (the **steadyStart bar-0 line** 531,840 — a position the scan structurally never
  re-picks; the k=4 undershoot hypothesis recorded above is DEAD), 977 → 0:11.93 (the
  **steadyStart bar-0 line** 572,640 = old anchor; the rule's k=1 639,360 rejected).
  Consequences: (a) the 2026-11-08 "+1 bar wanted" premise behind the CAP-1 pins is overturned
  by dedicated listens; the prime suspect for the original mis-hearing is CAP-2's gain-stuck
  readback polluting the 11-08 A-pass impressions (current understanding: CAP-1 chased a read
  created by the gain defect — full global mirror never landed, the incoming stayed silent
  through the run-up). (b) The library-wide 154-mover re-derivation is suspect until
  spot-checks: the owner should listen to 5–6 of the biggest movers from
  `cap1-downbeat-audit-all-2026-11-09.txt` old-vs-new. (c) 65's verdict cannot be expressed by
  ANY same-lattice anchor-coordinates rule — finding candidates: include bar 0 as a
  mass-gated establishment candidate (100/977 class), and a meter/fit-phase (which-beat-is-1)
  or per-track owner-calibration lane (65 class). No rule change implemented — routing moved
  to a verdict-driven spot-check session (prompt in the run-log addendum).
- **Machine-trace verdicts (2026-11-10, superseded where contradicted by the owner verdicts):**
  (a) **100's k=1→k=4 undershoot matched the in-mix hearing** — but the owner's dedicated file
  listen picked ≈0:11.0 = steadyStart bar 0, so the "prefer a materially-larger later qualifier"
  amendment is DEAD as a fix for 100; (b) **65's mass data cannot produce a beat-level offset
  from bar selection** (k=1 rising +25.9 % snaps 962,400; k=2 +64.4 % has NO snappable fitted
  beat) — consistent with the owner's 65 verdict pointing to the fit/meter-phase class;
  (c) 977's k=2 candidate is unanchorable under any current gate — moot: the owner rejected
  k=1 and k=2 both, anchoring bar 0; (d) **178's fresh MEASURED fit anchors at the same 151,680
  phase as its fallback commit** — re-promotion upgrades provenance + phrase lane but will NOT
  move A5's outgoing phase (unchanged by the verdicts); (e) 114/149 fresh fits (2,189,280 @
  0.92 / 2,742,240 @ 0.76) remain un-adopted (fallback-retained) — re-promotion + re-judge
  still pending the anchor-rule decision.
- **Spot-check re-run verdicts + routing (2026-11-10 evening, corrected protocol):** after a
  protocol correction (round-1 positions were not pinned to the groove's first downbeat —
  retracted; see the listen sheet's superseded section), the owner free-listened the six
  biggest movers and reported the groove's first "1" (kick-verified): **166 → 0:21.50 = the
  committed anchor (the rule's NEW) — rule confirmed correct, protocol and engine semantics
  agree**; 231 → 0:44.00 = committed bar +13 (0.073 s); 176 → 1:07.00 = retained-lattice
  bar +13 (0.047 s); 13 → 0:45.00 = committed bar-27 line − 1 beat (0.038 s); 126 → 0:43.60 =
  committed bar-14 line − 1 beat (0.037 s); 68 → 0:44.00 = NOT on-lattice (bar-phase 3.485
  beats; nearest committed bar line +0.177 s — ambiguous, finer pass requested). **Tally
  0 OLD-true / 1 committed-true / 5 neither → routing (b) MIXED: no unwind, keep the rule,
  file the per-track classes** (route (a) unreachable: 0 of 6 favor the pre-rule anchors).
  Classes filed: **meter/fit-phase now 3 members (65, 13, 126)** — identical "musical
  1 = committed bar line − 1 beat" signature, and 13's phase is stable across two rounds ~20
  bars apart (constant 1-beat fit-phase displacement, not drift); **which-bar members
  (231, 176)** — right lattice, wrong bar, both anchored ~13 bars before the audible groove
  start; **68 ambiguous** pending the finer two-timestamp pass. Signed per-track scatter
  confirmed in both directions (engine anchor before the groove start on 5/6 spot-checks by
  ~8–32 bars; late on the involved tracks). **176 operational note:** neither the retained
  OLD (0:48.92) nor the audit fresh NEW (0:22.43) lands the owner's groove start (1:07.05) —
  re-promotion alone will NOT fix 176 (the fresh fit is 32 bars early); 126/176 remain
  BPM_FALLBACK-retained stranded rows. No planner/UI lane touched; no fix story scoped — the
  establishment bar-selection and fit-phase lanes remain open owner-decision items. Evidence:
  `cap1-spotcheck-listen-sheet-2026-11-10.md` (both rounds + protocol journey).
- **68 two-timestamp follow-up + degeneracy discovery (2026-11-10, post-routing):** the owner's
  finer pass reported 0:44.00 → next "1" ≈1:06.00 — a 22.00 s gap = **16 bars at 1.375 s/bar
  (≈174.5 BPM)**, confirming the committed fit's tempo within ~0.27% and killing the
  fit-interval-error hypothesis. The owner then self-corrected: the reports were **32-bar
  marks counted from 0:00** (44.00 = 32×1.375, 66.00 = 48×1.375, exact), not groove-detected
  downbeats — so the tempting ½-beat fit-phase reading (both reports at committed bar-phase
  ≈3.4-3.5) is **withdrawn as count-derived; 68 stays UNRESOLVED**. The admission exposed a
  **degeneracy caveat for the whole spot-check round**: five of six committed lattices are
  ≈0-start-aligned (anchor within 0.04-0.11 s of a bar-multiple from 0; 166 the exception), so
  count-marks from 0 and committed bar lines nearly coincide — the round-2 bar-line fits for
  **231/176 are provisional** (count-mark-indistinguishable), **13/126 keep best-explained
  meter/fit-phase status** (no count-mark reading fits within 0.25 s; phase-3.0 fits are
  0.037-0.038 s), and **166 stays robust** (report = committed anchor to 0.01 s, fits no
  count-mark). Useful datum regardless: the owner's perceptual count-grid puts **bar-1 at
  ≈0:00 with ≈1.375 s bars** on 68 — owner-count and committed lattice agree on the bar lines;
  the open question is the anchor's bar index (which-bar) and 68's true groove start. Routing
  (b) unaffected (0 OLD-true stands; 166 rule-correct stands). **Instrument change for further
  rounds: candidate A/B picks** (given moments, owner picks the groove's first "1") — the
  protocol that produced every robust verdict (65/100/977/166); free-position reports have
  failed three rounds. Candidate sheet staged on the listen sheet (68/231/176/13/126 + 166
  control). A machine-side complement (groove-scan trace on 68 via the existing
  `OCBP_DOWNBEAT_GROOVE_TRACE` probe, ~4 min, provisioned JDK 17, owner approval needed) can
  show the rule's establishment-window masses around 0:33-0:44.

## Deferred from: owner proposal — per-track grid/cue visual editor (2026-11-10)

- **Owner proposal:** a visual grid/cue editor in the app — tap/click the wave for a track to
  see grid alignment over the waveform and adjust BOTH the grid and the transition cue point,
  persisted to the database. Motivation: the verbal listening protocol (bar-1 / beat-5 /
  phrase-count) failed three rounds in the CAP-1 spot-check session; a visual instrument makes
  the owner's ear the direct ground truth. This IS the "per-track owner-calibration lane"
  already floated for the 65 meter/fit-phase class (see the 2026-11-10 verdicts bullets).
  **Full story work deferred to a NEW SESSION per the owner.**
- **Design seeds (proposed, for the story to refine):** entry = waveform area on a deck
  column / library row detail → editor overlay showing the `waveform_overview` sidecar field
  + committed grid overlay (beat ticks / bar lines / 16-bar phrase blocks / anchor marker /
  outro-mix-out if present). Adjustment primitives map 1:1 to the diagnosed failure classes:
  (a) **bar-index nudge** (set which bar is "1" — which-bar class: 977/100/231/176),
  (b) **beat-phase rotate** (±1 beat / ±½ beat — meter/fit-phase class: 65/13/126),
  (c) **interval micro-stretch** (rare tempo-drift case). A "suggest" affordance can surface
  the groove-scan trace's mass-gated candidates (the instrument exists). A per-track **cue
  point** (preferred transition start phrase/bar) is stored alongside; how it feeds AD-28's
  precedence order (below the Mix-Out ceiling?) is the story's central design decision.
- **Storage shape:** additive, presence-gated sidecar docs on the versioned `analysis` row
  (`owner_grid_calibration_doc` / `owner_cue_doc`) — **no `CURRENT_VERSION` bump** (AD-26 /
  ENH NFR-D precedent); control-thread-only writes (AD-9/AD-14/AD-26); docs carry an explicit
  **owner-authored marker** and a hard rule: **re-derivation / warm-up promotion NEVER
  overwrites an owner-calibrated row** (extends the 7.3 discard-on-active rule — editing a
  loaded/committed track needs the same re-arm discipline).
- **Invariants the story must state:** edits flow as commands through the AD-3 pipeline (UI
  pure projection); the cue/grid affect transition TIMING only — picker/no-repeat/AD-8 commit
  gate unchanged (ENH FR-8 precedent); every cue-influenced decision is recorded in the
  MixPlan (AD-6); parity both targets (NFR-1), UX tokens throughout (UX-DR1-5), folded view
  likely does not host the editor (UX-DR19/20 — desktop-first like library picking); waveform
  drag composes with UX-DR22's banned-gesture list explicitly (editing context, not live
  control); Android Auto projection untouched. Audition path: load on a deck and play from
  the candidate position (MVP) — a silent preview path is post-MVP.
- **Relation to the parked candidate A/B round:** the editor supersedes the A/B round as the
  CALIBRATION instrument (owner sets truth directly, no verbal protocol); the A/B round keeps
  diagnostic value for classifying the rule's failures library-wide (which decides whether a
  rule amendment is ALSO needed beyond per-track calibration) — run it later only if wanted.
- **Suggested next-session entry:** `bmad-product-brief` (raw idea → brief) or straight to
  `bmad-prd` as an addendum to the 2026-10-18 PRD, then the canonical path (epics → spec →
  stories). Suggested epic slot: Epic 8 (`8-1-owner-grid-cue-editor`).

## Deferred from: batch code review of 2-28..2-30, 3-11, 3-12, 5-1, 5-2, 5-9, 5-14 (2026-10-28)

- **3-12** No Android test for HELD-deck `hasResumableSession`/`onPlay`/`onStop` in `MediaPlaybackService.kt:479` (pre-existing Android-only-service test gap).
- **3-12** Mid-HELD session restore disengages auto-DJ instead of re-arming (`SessionEpochMapper.kt:76`) — owner-accepted, already tested.
- **3-11** AC-8 suspected ~4× audio-clock-vs-wall-clock root cause never instrumented; needs a live on-device run.
- **3-11** No dedicated test for two racing loop continuations (covered indirectly by the mid-fade requestMixCycle test).
- **3-11** On-device verification (3× rapid skip; ≥3 unattended cycles) still outstanding.
- **2-29** Last non-zero master volume not persisted; a session restored at 0 double-taps to 10.0 (`MasterVolumeKnob.kt:151`).
- **2-30** Out-of-range sync tempo silently clamped; circle stays red with no explanation (`MixerReducer.kt:113`).
- **2-30** Half/double-time BPM pairs (87 vs 174) show red although they mix (`DeckColumn.kt:402`).
- **5-1** Desktop engine clears the ring from the control thread while the audio thread may read it (`DesktopAudioEngine.kt:648`).
- **5-1** Android native seek path never device-verified (`OboeEngine.cpp`).
- **5-1** No UI test mapping a progress-line tap/drag to a seek frame (`DeckColumn.kt:1151`).
- **5-2** No scan cancel (35–40 s/track) — deliberately out of scope.
- **5-2** `runCatching` around scan detection/verify swallows cancellation (`MixerController.kt:1898`).
- **5-2** Story `baseline_commit: NO_VCS` although the repo is git (bookkeeping).
- **5-9** Carbon Black selected chip `#F4F4F4` on `#EE5396` ≈3.0:1 < 4.5:1 (`UiTokens.kt:107`) — same class as the existing Dark-chip contrast item.
- **5-14** Same producer-counter reset race exists in the pause-release reset (`DesktopAudioEngine.kt:631`); fix together with the 5-14 patch.

## Deferred from: code review of 7-3-measured-grid-promotion-library-warm-up (2026-10-28)

- **Scan promotes inline**: `onScanLibrary` awaits a full capture per eligible track; scans get longer and warm-up's nearest-to-play order is suspended meanwhile.
- **Lock held over DB write**: `publishIfInactive` runs the guarded transaction under `activationLock`; a UI-thread `markTrackActive` can wait one short transaction.
- **Low-risk test/infra items**: per-process warm-up attempt cap; module-global `REQUIRED_ANALYSIS_IN_FLIGHT`; `Thread.sleep` negative checks; opt-in Fold7 cost test asserts no budget.
- **Repository stale-row coverage**: only one combined stale variant tested (no docs-only / stale-version case).

## Deferred from: Story 7.3 dev (2026-10-28)

- **Story 7.1 prompt-bass-swap test race** (`MixerControllerTest.kt:2522`): the test reads
  `lastPublishedSnapshot.envelopes` as soon as the scheduled plan is recorded, but the controller
  records the plan (`recordScheduledPlan`, ~L2655) before publishing envelopes (~L2666/2671). Failed
  once in the 7.3 full gate (`Key DECK_1 is missing`), passed on re-run. Fix: wait for the envelopes.

## Deferred from: code review of 7-2-graceful-degradation-picker-unchanged (2026-10-28)

- **CUE press-and-hold test race** (`MixerControllerTest.kt:1390`): asserts `deck.positionFrames == 0` after waiting for PLAYING; decode-ahead can advance first (observed 12288). Failed both 7.2 full-gate runs; passes in isolation. Pre-existing, documented in Story 6.2. **RESOLVED 2026-12-03 — root cause is structural, not flaky timing:** `MixerController.onCuePressed` deliberately plays BEFORE it seeks (`onPlayPause` → `seekDeckToFrame`), so once `PLAYING` is observable the resumed decode-ahead has already advanced past the cue point. `positionFrames == 0` was never a stable property of the shipped behaviour; the assert raced by construction (observed 12_288 = 3 × `Deck.CHUNK_FRAMES`; failed 2/2 full-suite runs on 2026-12-03 while passing in isolation). The racy post-`PLAYING` exact-frame assert was removed; the deterministic proof of the reposition is the existing `seekResetDeckPosition(DECK_1, 0)` call-log assertion, and the exact cue frame is still asserted on the release half (release pauses the deck, so the position is stable there). No production code changed. Evidence: `:sharedCore:jvmTest --rerun-tasks` fully green (906 tests, 0 failures) on 2026-12-03 after the change. Standing policy consequence: this test failing again is now a regression to investigate, not a flake to re-run. **Both halves RESOLVED (updated 2026-12-04, R5):** the *release* half had the same structural flaw in production ordering — MixerController.onCueReleased seeked to the cue and only then paused, so the seek restarted the decode-ahead while the deck was still PLAYING and the pause could freeze a non-cue frame (observed again: 12_288 = 3 chunks). onCueReleased now pauses FIRST (stop-as-pause, Story 3.12) and then seeks; a PAUSED deck is repositioned by Deck.seekTo without restarting its decode-ahead, so the deck rests exactly at the cue deterministically. The release assertion is kept (not weakened) in Story 5_11 - a repeated CUE tap nets to the cue point paused with no cueHeld leakage, and a new deterministic regression test (Story 5_11 - CUE release pauses before the seek so the deck rests exactly at the cue) holds the post-seek publish open for 250 ms to reproduce the window: red at 335_872 frames before the reorder, green after. No test pinned the old order (checked recorded-call sequences).
- **Corrupt MEASURED grid doc relabelled BPM_FALLBACK** by 7.2 marker repair — spec-mandated, but loses AD-27 provenance on corruption.
- **Partial-structure ranking coverage**: `rankedPoolAndCommit` never pits an unstructured better candidate against phrase-only/outro-only structured ones.
- **Oversized optional doc retry loop**: `encodeDoc` failure inside `updateOptionalStructureIfUnchanged` is swallowed and retried every encounter.

## Deferred from: Story 7.2 optional structure maintenance (2026-10-27)

- **Automatic measured-grid promotion for legacy cached tracks.** Story 7.2 replaces mandatory
  structure-only re-detection with instant cached resolution and optional enrichment. Legacy grid
  provenance is repaired as BPM_FALLBACK while the existing playback grid stays stable; adopting a
  different measured grid remains part of a genuine required-analysis pass. Automatic promotion on
  a future encounter needs an explicit inactive-track/lifecycle boundary and compatibility policy
  for dependent phrase/outro documents. Reload/scan does not currently guarantee that promotion.
  Separate from the existing armed-transition refresh/replan deferral; no implicit pending-grid
  schema was introduced. See `7-2-graceful-degradation-picker-unchanged.md`, Tasks 1–2 and Dev Notes.
  **→ Scheduled 2026-10-28 as Story 7.3** (`sprint-change-proposal-2026-10-28.md`). Implemented in
  Story 7.3 (review); closes when 7.3 is done. **Closed 2026-10-28 — Story 7.3 done.**

## Deferred from: code review of 5-15-android-stretch-feed-pacing-and-callback-budget (2026-10-27)

- **5.15-W1 — Feed cap is per `stretchRead` call, not per callback** (`OboeEngine.cpp:580-586`, `:686`, `:854`; `OboeEngine.h:346-354`). `kStretchFeedBurstFrames` is documented as a per-callback ceiling, but the jog path (`refillJogTape`, the drain tail) calls `stretchRead` ~3× per callback with `maxFrames = 256`, so the real per-callback ceiling is 2–3× and nothing bounds the refill count. Pre-existing jog-path shape; fix with the jog/prime unification.
- **5.15-W2 — Prime mute trims the deck's head on Android only, and advances audible position over unheard frames** (`OboeEngine.cpp:1011-1023`; `OboeEngine.h:354-359`). The mute keeps `tapeAdvance = produced` while emitting zeros — justified in-story as a trim, but `AudioEnginePort` ("real silence is not simulated track progress") reads it as position advancing through discarded audio, and desktop has no counterpart because it stretches off-thread into a post-stretch ring. Folds into the deferred Android producer-thread + post-stretch-ring move, which removes the mute entirely.
- **5.15-W3 — `resetDeckStretcher` writes six plain RT fields from the control thread on a live deck** (`OboeEngine.cpp:494-510`, reached from `:287`, `:330`, `:350`). A seek on a sounding deck now yields a torn ledger (`fed = 0` with `produced = 5 000 000`) whose effect is an instantly silenced or ballooned deck. Needs a render-thread-owned reset-pending flag. Pre-existing TOCTOU class, widened by Story 5.15.
- **5.15-W4 — A jog inside the prime window can emit the un-primed tail** (`OboeEngine.cpp:683-688`, `:851-856`). Both jog paths pass "never hidden here" and `stretchRead` never consults it for the mute decision, so the first-beep click Story 5.15 fixes returns whenever a jog beats the prime. Narrow race; fold into 5.15-W1.
- **5.15-W5 — The "decoder falling behind" early warning was removed** (`OboeEngine.cpp:616-621`). `ringDryOut = ringShort && produced < maxFrames` is the honest audible-gap count (AC-6, intentional), but the raw short-read signal now surfaces nowhere, so a starved decoder is invisible until the lookahead is fully burned. Observability follow-up: expose short-read events separately from audible gaps.
- **5.15-W6 — `stub` naming and the triplicated xRun query** (`OboeEngine.cpp:873-896`). `mStubUnderrunCount` is an engine-side starvation count, not a stub, and the name is now propagated into two public APIs and the harness JSON; the stream xRun query body is repeated three times. Naming/cleanup follow-up.

## Deferred from: code review of 7-1-structure-aware-transition-scheduling-phrase-start-mix-out-point-exit (2026-10-24)

- **W1 — Tempo-history/source-origin mapping** (`BarPhaseMath.kt:32–36`, `MixerController.kt:3427–3428`). Pre-existing counters accumulate produced post-stretch tape across live tempo changes; source/current-tempo is not the historical absolute mapping. At 60 s unity then 0.95, source exit 120 s occurs at audible 123.158 s, not 126.316 s. Requires a coordinated source/audible tempo-epoch contract; new structure ceilings expose the error.
- **W2 — Jog per-sample gain coordinate mismatch** (`DesktopAudioEngine.kt:776–796`, `OboeEngine.cpp:883–899`). Pre-existing render loop evaluates gain at unity-step sample positions despite rate-bent tape consumption. Positive jog can leak beyond a source exit within a chunk; independent deck tape clocks also affect incoming phase/gain alignment during active bend. Fix in the audio-coordinate follow-up on both targets.
- **W3 — Optional structure completion does not notify an already-armed cycle** (`MixerController.kt:1138–1146`). Pre-existing analysis refresh only writes sidecar, so newly found phrase/earlier Mix-Out data is ignored by an armed MVP plan until another arm. Needs event-driven safe pre-boundary re-anchor policy.
- **W4 — Existing UI marker mismatch confirmed** (`DeckColumn.kt:1037–1048`). Same visualization follow-up as Story 6.4 W4; structure-aware playback does not match the MVP start preview/EOF end marker.
- **W5 — Session save omits active plan/history** (`MixerController.kt:712–727`). Pre-existing buildSnapshot populates only mixerState/epochProgress; SQL MixPlan enrichment survives in DB but not as a carried session plan. New nullable field round-trip is not end-to-end session preservation.

## Implementation updates: Story 7.1 (2026-10-24, pending code review)

- **Resolved in implementation:** Story 6.3 W2 / Story 6.4 W3 absolute-end double count; Story 6.3 W3 earliest compressed fallback; Story 6.3 W4 missing prompt exit; Story 6.4 W5 missing MixPlan schedule provenance. Planner, controller, serialization and repository regression checks pass. Historical review entries below retain the original evidence; these resolutions await Story 7.1 code review.
- **Still open:** Story 6.4 W4 visualization markers use the MVP preview/EOF rather than structure-aware committed timing. This requires a separate visualization follow-up and is not included in Story 7.1's engine-facing task list.

## Deferred from: code review of 6-4-phrase-analysis-labelled-arrangement-map (2026-10-24)

- **W1 — Captured-prefix completion cannot be distinguished from whole-track completion** (`TrackAnalysisResolver.kt:664–685`). Pre-existing decoder-exception-as-EOF policy and capture-only path can permanently cache premature Outro/weak phrase outputs. Review whether optional structure capture must preserve completeness/retry provenance without regressing the shipped verified-length truncation behavior.
- **W2 — Missing structure on re-detection can retain an old trusted outro** (`TrackAnalysisResolver.kt:459–461`, `AnalysisRepository.saveAnalysis`). Pre-existing Story 6.3 merge-preserve issue: the explicit weak phrase marker fixes phrase invalidation, but null outro still retains the old exit. Related to the existing general invalidation entry below.
- **W3 — Absolute scheduler end double-count** (`StructureAwareTransitionPlanner.kt:96`). Duplicate confirmation of Story 6.3 W2, assigned to Story 7.1. Compare outgoing end directly against ceiling.
- **W4 — Structure-aware playback and UI marker previews diverge** (`DeckColumn.kt:1037–1048`, `MixerController.kt:2445–2455`). Pre-existing Story 7.1 wiring. Start preview remains MVP-only and end marker remains EOF even when a phrase/Mix-Out ceiling changes the actual envelope. Align predictions/committed markers during scheduling integration.
- **W5 — Structure scheduling decisions are not persisted in MixPlan** (`MixerController.kt:2445–2466`, `MixPlan.kt:71–100`). Pre-existing Story 7.1 missing task under AD-28: add chosen start, exit and signal provenance with serialization compatibility so decisions are inspectable/replayable.

## Deferred from: code review of 6-3-outro-anatomy-classification-mix-out-point (2026-10-24)

- **W1: low-confidence reanalysis retains an old confident phrase map — RESOLVED by Story 6.4 implementation, 2026-10-24 (pending code review).** Completed detections now supply an explicit confidence-zero phrase document instead of null; optional refresh uses a column-only update and similarly persists a weak-analysis marker. A regression seeds a confident map, performs weak reanalysis, and proves the stored result is untrusted and not pending. The separate generic repository merge/TOCTOU issue below remains open.
- **W2: scheduler adds start to an already absolute end** (`StructureAwareTransitionPlanner.kt:96`). Pre-existing Story 7.1 carry-over. Grid interval 1000, tempo 1, now 5000, 8-bar window and ceiling 200000 permit 168000..200000, but the guard compares 368000 to 200000, rejects it, and mixes at 12000..28000. Compare outgoing end directly to ceiling; test outro-only scheduling.
- **W3: compressed bar fallback is earliest/minimum-only** (`StructureAwareTransitionPlanner.kt:104–109`). Pre-existing Story 7.1 carry-over. At interval 1000, now 5000 and ceiling 36000, requested 8 bars returns 12000..28000 instead of a latest viable compressed exit. Search latest viable starts while preserving default-duration precedence.
- **W4: passed/imminent ceiling returns null instead of prompt shortened exit** (`StructureAwareTransitionPlanner.kt:100–112`, `MixerController.kt:2437–2441`). Pre-existing Story 7.1 carry-over. With now 5000 and confident Mix-Out 4000, or runway below the four-bar floor, every candidate fails and the controller degrades to immediate play. Implement AD-28's envelope-preserving prompt exit and test past/sub-floor ceilings.

## Deferred from: code review of 6-1-structure-detector-build-spike-raw-signal-port-extension (2026-10-19)

- **Structure capture is unreachable for already-analyzed / tag-fast-path rows — no backfill escalation** (`TrackAnalysisResolver.resolve()` `:137-217`). `resolve()` returns `Instant` for every `CURRENT_VERSION` + waveform-bearing row and only escalates for the Story 5-3 waveform backfill; the tag fast-path (FR-1.4 writes BPM/key to tags) means most future loads never reach `detectAndPersist`, so `structure_fingerprint` stays `null` forever and Epic 6/7 does nothing for the normal population. Story 6.2 MUST add a `structure_fingerprint == null` escalation gate (the Story 5-3 pattern) when it starts deriving. *Reason: belongs to 6.2.*
- **Merge-preserve read-modify-write is non-transactional and stored docs can never be invalidated** (`AnalysisRepository.saveAnalysis` `:27-52`). A concurrent fast-path save (tap thread) racing a structure save (analysis lane) for the same `trackId` can resurrect a stale merge and erase a fresh multi-minute capture; a re-capture under a new fingerprint forwards docs as `null` (merge-preserved), so stale structure survives under a new fingerprint with no path to clear it. Pre-existing pattern (waveform/`decodedTotalFrames` share the shape); blast radius widened by this story. *Reason: pre-existing; revisit when 6.2 writes docs.*
- **A flat, constant-nonzero novelty envelope yields a spurious last-cell beat/downbeat** (`StructureDetector.kt:128-135`). The `value <= 0f` guard rejects an all-zero stream, but an all-equal positive envelope has `std == 0`, so the threshold equals the mean and the `i == size-1` local-max short-circuit admits exactly one false onset — contradicting the inline guard comment. Near-unreachable for real audio. *Reason: low-impact.*
- **A trailing partial analysis frame is silently discarded at `finish()`** (`StructureDetector.kt:82-95`). Up to one 10 ms frame of the final samples is never analyzed; untested. *Reason: low-impact.*
- **The public port method takes an unguarded `sampleRate`** (`StructureDetector.kt:56-63`). A huge positive value drives `fftSize` toward 2^25 (×4 `DoubleArray`s → OOM) inside a "never throws" method; `0` wastes a 2-point FFT per sample then returns `EMPTY`. Unreachable from the shipped 48 kHz lane. *Reason: low-impact; guard both ends.*
- **The desktop "legacy v6" test fixture is not a faithful v6 DB** (`DesktopDatabaseDriverFactoryTest.kt:231-267`). It omits the v4 `pool_state`/`mix_plans` tables a real v6 DB has, so the test passes only because `detectLegacyVersion` happens not to probe them. *Reason: test-fidelity.*
- **The stated ~144 KB memory bound understates the actual transient** (`StructureDetector.kt:67-68` + `StructureSignals` KDoc). The envelope is materialized as a boxed `List<Float>` (~4–6× the primitive bound) and no test asserts the per-pass allocation; matters only once docs are persisted. *Reason: low-impact.*
- **The drain loop adds a fresh `stereoToMono` allocation per chunk solely to feed the capture** (`TrackAnalysisResolver.kt:524-527`). New GC churn on the MIN_PRIORITY lane; negligible vs the 50 ms pacing but avoidable with a reused scratch buffer. *Reason: low-impact.*

## Deferred from: Story 6-1 (structure detector build spike + raw-signal port extension, 2026-10-19)

- **AC-3's Fold7 whole-track wall-clock budget is unmeasured — device-gated.** Story 6-1's AC-3 requires measuring the whole-track structure-capture pass's per-track wall-clock **on the physical Fold7**, fixing the increment's ENH NFR-C budget (replacing the increment PRD's `[ASSUMPTION: a few seconds/track on the Fold7]`). No Fold7/emulator with an audio path was available this session, so the story records a **pacing model** instead: the structure capture rides the existing `sampleForAnalysis` paced side decode (`TrackAnalysisResolver.kt` — 4 096-frame chunks, `Thread.sleep(chunkPacingMs = 50)` per chunk), which **already drains the whole stream** to count `decodedTotalFrames` — so the MVP analysis pass already pays whole-track wall-clock, pacing-dominated (~105 s for a 3-min track, ~211 s for a 6-min track at 48 kHz). The capture adds only per-chunk DSP (one 512-pt FFT + spectral flux per ~10 ms frame), negligible vs. the sleep, so the increment adds ~nothing over MVP; the PRD's "a few seconds/track" is materially optimistic vs. the model. Needs an on-device Fold7 pass (`connectedDebugAndroidTest` or the manual `adb`/`uiautomator` audio-story technique used by 2-17/4-4) to record the real figure, then back-fill the story's Dev Agent Record + the increment PRD assumption. Not a code blocker — Story 6-1's code/tests are complete and green; the story sits at `review` with this flagged. (`sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt`; 6-1-structure-detector-build-spike-raw-signal-port-extension.md — Completion Notes, AC-3)

## Deferred from: analysis-window design review (2026-10-01) — the 60s head-only analysis window

Owner decision 2026-10-01: **test as-is**. `TARGET_SECONDS = 60` stays; none of the below is
scheduled. Recorded here so the reasoning and the stale deferral rationale are not lost.

**The deferral's cost premise is now stale — re-read before acting on it.** The 2026-09-07 deferral
(`sprint-change-proposal-2026-09-07.md:58`) rejected multi-window fusion because "fair proportional
offsets would drain most of the file… not acceptable while analysis is a paced, background decode."
That constraint no longer holds: the 2026-09-15 diagnosis fix added a full-stream drain at
`TrackAnalysisResolver.kt:477-486` that already decodes the **entire** file on every analysis pass,
purely to count frames for `decodedTotalFrames` (a 3-minute track ≈ 2 extra minutes of background
decode, paid once per never-analyzed track and cached forever). The file is already drained; the
60 s head window is only the part that reaches the DSP. The constraints that remain are DSP cost and
time-to-first-result — **not** decode budget. (TrackAnalysisResolver.kt:473-486, :514)

- **Long ambient intros remain an unmitigated misdetection source.** A track whose intros exceed
  60 s can still yield a wrong BPM with no signal to the user that anything went wrong. Widening
  the window was calibrated against 8 fixtures and one misdetection (the 10 s → 60 s bump,
  `sprint-change-proposal-2026-09-07.md:20`); the failure boundary is real but its incidence on a
  real library is unmeasured. Worth counting before engineering further. (TrackAnalysisResolver.kt:500-514)
- **Root fix — decouple windowing from decoding, then fuse.** `BpmDetector` already computes
  spectral flux in 10 ms frames (`computeSpectralFlux`, BpmDetector.kt:262-304); emit that value for
  every chunk of the single existing pass and retain the envelope (100 Hz × 6 min ≈ 36k floats ≈
  144 KB, or 36 KB int8-quantized) instead of discarding post-60 s audio. BPM detection then becomes
  an array op: a 20 s window is 2,000 points, sub-millisecond to autocorrelate, so **N windows become
  free** and the "multi-window would drain most of the file" objection is moot. This is the
  "fully general fix" the `TARGET_SECONDS` KDoc itself names. (TrackAnalysisResolver.kt:431-491, BpmDetector.kt:262-304)
- **Multi-window fusion.** 3–4 windows at proportional offsets (~0.2/0.4/0.6/0.8), fused on the
  tempo axis: cluster candidate BPMs, fold octave/dotted-quarter equivalents into one cluster, take
  the cluster with the most support, take phase from its strongest member. An intro's spurious
  periodicity can then only win its own window, never the vote. Already measured as reading all 8
  fixtures correctly. (BpmDetector.kt:154-199)
- **Per-window confidence gating — needed *more* than fusion, not less.** Score each window by
  onset-energy variance and comb-phase peak sharpness; drop windows below a floor before voting.
  Proportional offsets otherwise reintroduce a failure mode the head-only window never sees:
  mid-track breakdowns and ambient passages. Cheaper first iteration: score the existing 60 s head
  window's internal sections, escalate only if the head is itself low-confidence. (BpmDetector.kt:233-247)
- **Two-tier provisional → refined results, because fusion delays the first answer.** A whole-file
  pass cannot produce a BPM until the whole file drains (~3.5 min for a 6-min track), which
  collides with AD-8's bounded commit wait. Emit the head window as a provisional row immediately,
  let the full pass upgrade it in place, and add a confidence/tier field so the picker can rank.
  Requires a refresh path, not merely a version bump — see the already-open picker-version item
  below. (MixCycleEngine.kt:363-439, AnalysisResult.kt:61-62)
- **Make confidence first-class data — cheapest item, ship regardless.** Add `bpmConfidence` to
  `AnalysisResult`; a low-confidence row becomes last-resort-only in the picker ladder (the
  mechanism exists: `isAnalysisComplete`, `analysisPendingCount`, stage-4 arm), the UI shows
  driver-safe microcopy, and the user can set tempo or correct the tag — which write-back persists
  forever. Converts a silent bad mix into visible, recoverable state. Directly unblocks and
  generalizes the two long-open items below. (AnalysisResult.kt:9-84, BpmDetector.kt)
- **Whole-track key vote is nearly free once the envelope exists** and closes the 2026-08-15
  `KeyDetector` cap item, which is more likely than BPM to be fooled by an intro (it reads only the
  first ~1.5 s, with no whole-track averaging). Accumulate chroma during the same single pass and
  vote. (KeyDetector.kt:33, :35-55)
- **Smallest-diff interim, if the whole-file pass is too large for one story: adaptive escalation,
  not a bigger constant.** If the head window reads low-confidence, `seekTo()` forward
  (`TrackDecoder` already carries it) and read the next 60 s, capped at ~3 windows. Proportional
  cost — typical tracks pay nothing, intro-heavy ones pay more. **Do not simply raise
  `TARGET_SECONDS`**: that only relocates the cliff to a longer ambient intro at linear wall-clock
  cost. (TrackAnalysisResolver.kt:514, DecodePort.kt:9-67)
- **Persist the envelope in the sidecar** (with an `analysisVersion` bump) so re-derivation is free
  thereafter, and as the natural substrate for the deferred structure/phrase lane — `phrase_points`
  is still a bare placeholder schema with zero writers. (Analysis.sq, PhrasePoints.sq, AD-10)
- **Do not add a fourth static tempo-correction heuristic.** `BpmDetector` now carries octave
  preference, 3:2 dotted-quarter promotion, and interior-peak gating (Story 5-8), and that story
  closed on a *widened flakiness* finding from band-floor artifacts — each rule is calibrated
  against a 239-track library and each new one is another population to regress. Per-window
  confidence + voting attacks the failure mode; another static rule does not. (BpmDetector.kt:154-199, BpmDetector.kt:183-199)
- **Pre-existing items this analysis amplifies** (unchanged, listed for cross-reference): no
  confidence threshold to distinguish a weak estimate from a confident one (2-2 review, above);
  `KeyDetector`'s ~1.5 s head-only cap (2-2 review, above); `HarmonicBpmPicker` never checks
  `analysisVersion`, so a stale row keeps being scored with no path back to re-analysis
  (3-1 review) — this is exactly the hook a two-tier refresh would need; an implausible detected
  value is cached forever and never re-triggers detection (2-23 review). (HarmonicBpmPicker, BpmDetector.kt)

## Deferred from: code review of 5-4-waveform-beat-grid-mix-markers-ui (2026-09-18)

- Folded-deck vertical budget with the new 24dp waveform strip is unverified on device — the strip + 8dp spacing (~32dp) were added inside the 443dp-tall folded column (`DeckColumn` `weight(1f)`); the Compose harness renders at 720dp, so clipping/overflow/compression under the real folded constraint is not proven, and if the fixed-height stack sums past the weight'd box content overdraws the transport row below. Needs an on-device folded-landscape visual check (fold into the standing batch parity spot-check). (MixerScreen.kt:325-341)

## Deferred from: code review of 5-3-waveform-overview-compute-and-persist (2026-09-18)

- Default-null `DetectionPort.computeWaveformOverview` + the resolver's waveform-gate escalation (`waveformOverview == null → NeedsDetection`) mean a future port that omits the override keeps every analyzed row in a permanent re-detection loop — the gate only converges for ports that return non-null. Not instanced today (both targets instantiate `KotlinDetectionPort`, always non-null); the null default is also codified as valid by `AnalyzerTest`. Decide the contract (require non-null, or have the gate distinguish "port has no waveform" from "analysis incomplete") when the next DetectionPort implementation lands. (DetectionPort.kt:55, TrackAnalysisResolver.kt:126-140)
- Dropping the atomic SQL-side waveform-overview merge (the `(SELECT waveform_overview ...)` subselect in `Analysis.sq` insertOrReplace) in favor of a Kotlin read-then-`insertOrReplace` widens a TOCTOU: two concurrent saves of the same trackId can store a stale/NULL overview and drop one just persisted by the other. Matches the already-accepted `decoded_total_frames` two-step precedent (same shape since the 2026-09-15 fix); rare in the single-user lane and self-limiting (the dropped overview re-escalates once and is re-derived). Restore atomicity (COALESCE-in-INSERT or a transaction) if a future story touches both merge columns. (Analysis.sq, AnalysisRepository.kt:23-40)

## Deferred from: code review of 3-10-grid-phase-measurement-and-phase-roll (2026-09-10)

- Skip/stop/force during the silent pre-roll (after `startHeldDeck`): `interruptArmedTransition` revokes envelopes (→ identity) before `completeStopDeckCore` stops the deck, so a brief full-gain pop of the intro is possible. F3 widens an existing interrupt-order pattern (mid-transition skip already had the same revoke-then-stop shape); short + user-triggered. (MixerController.kt:993-1001, 1502-1507) **Confirmed unchanged by Story 3-12** (2026-09-15): the revoke-then-stop ordering is byte-identical after the HELD-release logic Story 3.12 added to `interruptArmedTransition` (the new HELD-teardown branch runs strictly after `revokeAllEnvelopes()`, same as the pre-existing pattern) — no new regression, no fix. `force` still lacks dedicated coverage.
- AC-5 names skip/stop/force during the pre-roll; only skip has a test. Stop/force ride the same interrupt path — optional extra coverage, kept out of the story's Task 6.7 scope. (MixerControllerTest.kt:2052) **Partially closed by Story 3-12** (2026-09-15): `onStop` (now Pause-resumable, AC-3) has its own dedicated interrupt-path regression coverage (`Story 3_12 - onStop on DECK_1...`, plus the pre-existing `a user stop mid-window interrupts the armed transition...` test, both green). `force` still has none.

## Deferred from: code review of 1-1-app-skeleton-boots-on-both-targets (2026-08-14)

- JVM target name asymmetry: `jvm("desktop")` in composeApp/platformAudio vs default `jvm()` in sharedCore — legal today; verify variant resolution when Epic 2 wires `project(":sharedCore")` from `desktopMain`.
- AD-18 module split not yet exercised — no cross-module compile in Story 1.1 (spec-mandated zero project deps); sharedCore `androidTarget` and platformAudio's targets were never compiled; first real enforcement lands with Story 1.2/2.x.
- androidx Compose version not aligned with CMP 1.11.1 baseline — only CMP + activity-compose pinned; androidx Compose resolves transitively; verify alignment once real UI lands.

## Deferred from: code review of 1-2-grant-a-folder-and-ingest-the-library (2026-08-14)

- `takePersistableUriPermission` failure is swallowed but `libraryRootUri` is still saved as granted — restore-time dead-grant flagging is Story 1.5's job, out of scope here. (AndroidLibraryPicker.kt:45-47)
- Recursive `DocumentFile`/`Files.walk` have no depth cap — pathological deeply-nested trees could stack-overflow; acceptable at MVP scale. (AndroidLibraryPicker.kt:83-94, DesktopLibraryPicker.kt:59-63)
- Desktop `walkTopDown` silently skips unreadable directories and materializes the full tree with `toList()` — revisit when NFR-3 scale matters. (DesktopLibraryPicker.kt:59-63)
- The Android `ContentUri` tag path (copy-to-cache) has no automated test — no android unit-test source set exists yet (Story 1.1 deferred item); this is how the `.tmp` dispatch bug shipped undetected. (AndroidTagExtractor.kt)

## Deferred from: code review of 1-4-filter-by-genre-artist-album-year-include-all (2026-08-15)

- No indexes on `tags` filter columns; `filterOptions()` runs four `DISTINCT` scans and the COLLATE comparisons are not index-usable — fine at hundreds of files, revisit when NFR-3 scale matters. (Tags.sq)
- Concurrent DB access across the three async paths can surface transient busy/locked read failures as "Could not load the library." — single-user app; phased ingest limits write-lock hold time. (App.kt)
- A failed `list(filter)` under an active filter is indistinguishable from a genuine empty result — root message slot still shows the error; no retry surface yet. (App.kt)
- Year chips order lexicographically as TEXT (e.g. `1995` vs `95`) — `year` is TEXT by design; numeric ordering is a future improvement. (Tags.sq)

## Deferred from: code review of 1-5-unlinked-folders-removed-files-and-malformed-tags (2026-08-15)

- SAF folder-pick result can be silently lost on process death — `PendingPickRegistry` is a plain in-memory map that does not survive process death (only `pendingPickId` does, via `rememberSaveable`); the OS killing the process while the system SAF picker is open drops the result with no feedback. Pre-existing (Story 1.2), untouched by Story 1.5. (AndroidLibraryPicker.kt:25-36)
- Stale-closure bug on activity recreation without process death — the pick callback closure captures a composition's state objects; a fold/unfold mid-pick (first-class scenario, AD-19/NFR-2) silently no-ops. Pre-existing (Story 1.2). (AndroidLibraryPicker.kt:50-71)
- No cleanup path when the user grants an entirely different, non-overlapping folder — `selectAll`/`selectFiltered` have no root-scoping; abandoning one grant for another leaves the old library's rows forever indistinguishable from the new one. Out of Story 1.5's stated scope (single-grant lifecycle, not root switching); needs a future story/decision. (LibraryRepository.kt, Tracks.sq)
- Fail-closed tag-read logging is effectively invisible on Android — `Level.FINE` is below default threshold and `java.util.logging` has no Logcat bridge. Pre-existing pattern (Story 1.2); Story 1.5's new truncation log line follows the same convention. (TagFileReader.kt:25,43)
- Declared `ON DELETE CASCADE` on `tags.track_id` is inert — SQLite disables FK enforcement per-connection by default and `PRAGMA foreign_keys = ON` is never executed anywhere. Latent (nothing deletes a `tracks` row yet); predates Story 1.5. (Tags.sq:2)
- [x] ~~Two disconnected schema-migration mechanisms (desktop hand-rolled ALTER vs. Android's `PRAGMA user_version`-driven `Schema.migrate`) — a deliberate, disclosed response to desktop's bootstrap never having recorded `user_version`; a future story should migrate the desktop bootstrap onto the standard path.~~ **Resolved by Story 2-16** (2026-08-17): `DesktopDatabaseDriverFactory.createDriver()` now reads `PRAGMA user_version`, detects legacy DBs by probing table/column presence, calls `Schema.migrate()`, and sets the pragma — matching Android's path. The three `ensure*` methods were deleted. (DesktopDatabaseDriverFactory.kt)
- Zero Android-specific automated test coverage for Story 1.5's Android-specific behavior (`AndroidLibraryGrantVerifier`, `AndroidTagExtractor`'s content-uri path) — no `androidTest` source set exists yet (Story 1.1/1.2 deferred item); compensated for with a real `ocbp_fold` emulator E2E pass this story, but not an automated regression guard.
- Database open + schema bootstrap/migration runs synchronously on the UI thread (`remember { AppDatabase(...) }` at first composition) — pre-existing pattern since Story 1.1/1.2; not introduced by Story 1.5. (main.kt, MainActivity.kt)
- Unhandled DB-open failure crashes startup instead of failing closed — the schema-presence probe query has no error handling. Pre-existing; only the `else`-branch `ensureMissingColumn` call was added by Story 1.5. (DesktopDatabaseDriverFactory.kt:25-33)
- Merge-upsert can never actually clear a stale tag once set — the `COALESCE` merge (Story 1.4 "review P4") protects against transient partial reads but also means a deliberate tag removal can never take effect. Predates Story 1.5. (Tags.sq, `insertOrReplaceMerging`)
- `AUDIO_EXTENSIONS` constant duplicated across the two platform source sets (one copy per platform) — matches the codebase's existing per-platform-constant approach; a `sharedCore/commonMain` constant would be cleaner. Not a new duplicate (Story 1.5 consolidated what were previously two copies per platform down to one each). (AndroidLibraryGrantVerifier.kt:9, DesktopLibraryGrantVerifier.kt:6)
- `resolveExtension()`'s `"mp3"` fallback can misclassify a legitimate WAV file as malformed when no extension is resolvable — jaudiotagger then fails to parse RIFF data as MP3, wrongly excluding a legitimate file via AC-4's fail-closed path. Pre-existing (Story 1.2), unchanged by Story 1.5. (AndroidTagExtractor.kt:82)
- Misleading empty-state when a valid grant's contents are all tombstoned — a user who empties every file from an otherwise still-valid, still-granted folder sees the identical cold-open "No music in your library yet" prompt as someone who never granted anything. Accepted as-is for MVP (user decision, code review 2026-08-15) — the cold-open CTA still functions correctly (re-picking the same folder re-ingests fine); revisit if this proves confusing in practice. (App.kt:217)
- Initial-pick `SecurityException` from `takePersistableUriPermission` is still silently swallowed with only a comment, no log/flag — accepted as out of scope (user decision, code review 2026-08-15): AC-1 is explicitly restore/open-scoped by its own wording ("When the app restores or opens the library"), so a failure at the moment of a fresh pick is a different scenario not covered by this story's ACs. Only the restore/open-time path is closed (`AndroidLibraryGrantVerifier.verify()`). (AndroidLibraryPicker.kt:62-65)

## Deferred from: code review of 1-6-configure-the-library-folder (2026-08-15)

- Case-only rename (e.g. "MyFiles" → "myfiles") is unhandled on case-insensitive/case-preserving filesystems — `Files.move`/`DocumentFile.renameTo` can throw/no-op for a pure case change on NTFS or a case-insensitive SAF provider; the standard fix (rename via a temporary intermediate name) would add nontrivial logic to both platforms for a narrow, cosmetic-only use case. (AndroidLibraryPicker.kt, DesktopLibraryPicker.kt)
- Duplicate-named SAF children hazard inherited from Story 1.2's `createManagedFolder` — SAF trees permit multiple children with identical display names; `findFile()` returns the first match. Pre-existing (Story 1.2), not introduced by Story 1.6. (AndroidLibraryPicker.kt)
- Settings state (`renaming`, `settingsError`, the in-flight-rename callback) does not fully survive activity recreation mid-rename — `showSettings` is now `rememberSaveable` (cheap partial fix), but a full fix needs a process-wide registry equivalent to `PendingPickRegistry`/`StagedGrantRegistry`. The underlying rename still completes correctly (app-lifetime scope) even if the UI resets. (App.kt)
- No bounded timeout for a hung rename — Save and Cancel are both disabled while saving with no timeout/escape; AD-8 sets a precedent for bounded waits elsewhere that this screen doesn't yet follow. (SettingsScreen.kt)
- Reserved-name list omits Windows' Unicode superscript device-name variants (`COM¹`, `COM²`, ...) — real but vanishingly unlikely to be hit in practice. (ManagedFolderName.kt)
- Validator checks the folder-name component length only, not the full resulting path length — a format-valid name can still exceed Windows' legacy `MAX_PATH` depending on the root path's length; would require passing the root path into the validator. (ManagedFolderName.kt)
- A blocking FILE (not a directory) at the exact managed-folder name is silently treated as "never created" (label-only) rather than a real collision — narrow, vanishingly unlikely in practice. (DesktopLibraryPicker.kt)
- Pre-existing SAF picker hazards (process-death registry loss, unguarded `launcher.launch`, narrow `SecurityException`-only catch on `takePersistableUriPermission`) — pre-existing (Story 1.2), not touched by Story 1.6. (AndroidLibraryPicker.kt)
- `AndroidLibraryPicker.renameManagedFolder`'s API-level branch has no automated test — not unit-testable without Robolectric (not currently a project dependency).
- `App.kt`'s rename orchestration function has no direct automated test — would require extracting the logic out of the `App` composable into a standalone testable unit; the `LibraryRepository`/`LibraryConfig` pieces it calls are separately well-tested.

## Deferred from: code review of 2-1-master-frame-clock-lock-free-audio-discipline (2026-08-15)

- Desktop underrun heuristic (`available() >= bufferCapacity`) can only register one underrun per ~10ms write cycle regardless of how many actual drains occurred within that window — a known coarseness of the disclosed heuristic (no true OS-level xRun counter exists in `javax.sound.sampled`), not a new oversight. (DesktopAudioEngine.kt)
- No automated regression test exists for the desktop startup-transient-underrun bug found/fixed this story, or for either real engine's core synthesis/threading logic — accepted per the story's own explicit scope ("no test framework can assert never allocates... manual/device verification"); revisit once Story 2.3+ needs stronger regression protection with real playback at stake. (OboeEngine.cpp, DesktopAudioEngine.kt)
- No `onErrorBeforeClose` override / no recovery-and-notify path for a genuine Android stream error (e.g. device disconnect) — real robustness gap, but the recovery strategy is a product decision out of this pure-build-spike story's scope; revisit when real, user-facing audio is at stake (Story 2.3+). (OboeEngine.cpp)
- `writerThread.join(JOIN_TIMEOUT_MS)` theoretically races a subsequent `line.close()` against an in-flight `write()` if the join times out — vanishingly unlikely given the 2000ms timeout margin vs ~10ms chunk writes; revisit only if the timeout is ever tightened. (DesktopAudioEngine.kt)
- Single-instance native engine singleton (`OboeEngineJni.cpp`) has no misuse guard against a second `OboeAudioEngine` Kotlin instance silently sharing the one native engine — moot once Story 2.3+ needs a handle-based multi-instance design anyway. (OboeEngineJni.cpp)
- The true AAudio low-latency (API 27+) path was never observed engaging — the only Android target exercised (`ocbp_fold` x86_64 emulator, API 36) fell back to OpenSL ES due to the emulator's audio HAL lacking AAudio MMAP support, not due to the API-gating AD-24/AC-3 describe; no real device or genuinely low-API (23–26) image was available this session. Revisit on a real Fold7 device when available. (OboeEngine.cpp)
- `composeApp`'s dependency on `platformAudio` (androidMain) plus the diagnostic `AudioEngineSoakActivity`/debug manifest fragment are temporary, disclosed build-spike-verification-only debt — should be removed once Story 2.5's real command-pipeline composition-root wiring supersedes it. (composeApp/build.gradle.kts, AudioEngineSoakActivity.kt, composeApp/src/debug/AndroidManifest.xml)

## Deferred from: code review of 7-4-frame-committed-blend-delivery-and-origins (2026-11-07)

- **clearBlendProgram leaves per-deck state stale for one callback** (`OboeEngine.cpp`): write-buffer withdrawal sets `next.revision = 0` but doesn't reset per-deck `mDeckBlend[].revision`; cleaned up on the next `onAudioReady` callback via `resolveDeckProgram`. Pre-existing pattern, minor window, not introduced by this story.

## Deferred from: code review of 2-2-analysis-build-spike-analyzer-interface (2026-08-15)

- No confidence threshold distinguishes a genuinely weak/ambiguous BPM or key estimate from a confident one beyond the degenerate empty/silent/invalid-input cases — needs real audio calibration data to tune correctly; premature to hardcode a threshold now. (BpmDetector.kt, KeyDetector.kt)
- `KeyDetector` only analyzes the first ~1.5s of supplied audio (FFT size capped at 65,536 samples) with no whole-track averaging — reasonable for this build spike; revisit if intro-heavy dance tracks prove this unreliable in practice. (KeyDetector.kt)
- No octave/tempo-doubling (half/double BPM) safeguard beyond this round's overlap-normalization fix — a fuller fix needs harmonic-aware BPM tracking; revisit once Story 3.1's harmonic picker surfaces real-world mismatches. (BpmDetector.kt) **[RESOLVED 2026-09-07 — spectral-flux onset + threshold-based octave disambiguation (`OCTAVE_PREFER_THRESHOLD`), see `sprint-change-proposal-2026-09-07.md`]**. The real-audio trigger surfaced (first parity fixture analyzed at 128 instead of 174 BPM); the shipped fix checks whether the half-lag (2×-tempo) autocorrelation score reaches ≥ 0.5× the best-lag score and prefers the faster tempo, with a no-double regression test for a genuine 87 BPM track.
- `ON DELETE CASCADE` on `analysis.track_id`/`phrase_points.track_id` would be inert — SQLite FK enforcement is off project-wide, matching the identical, already-disclosed deferred item from Story 1.5's review for `tags.track_id`. (Analysis.sq, PhrasePoints.sq)
- `AnalysisRepository.saveAnalysis` has no trackId-exists guard before writing — consistent with the existing FK-enforcement-off project convention; `LibraryRepository` doesn't guard this either. (AnalysisRepository.kt)
- AD-16's "BPM via SoundTouch estimation" and AD-10's "native kernels" are satisfied in spirit, not literally, by this story's pure-Kotlin DSP (no prebuilt cross-platform SoundTouch artifact exists) — a future story should reconsider a native SoundTouch integration once Story 2.8's real-time pitch-preserving time-stretch need forces the question anyway (a different problem than detection). (BpmDetector.kt, KeyDetector.kt, Fft.kt)

## Deferred from: code review of 2-3-play-a-track-on-deck-1 (2026-08-15)

- `Mp3TrackDecoder` has no automated test coverage — no pure-JVM MP3 *encoder* is available to generate a fixture without adding a new dependency, and the task text's own "if feasible" qualifier acknowledges this; manual/narrative verification only. (DesktopDecodePort.kt)
- `AndroidTrackDecoder`/`MediaCodec` path has no automated test coverage — no `androidTest`/Robolectric infrastructure exists yet (open Epic 1 retrospective action item, still undecided — revisit before Story 2.6). (AndroidDecodePort.kt)
- `ioThread.join(JOIN_TIMEOUT_MS)` timing out while the thread is still alive could race `decoder.close()` against an in-flight `decodeNextChunk()` call — vanishingly unlikely given the timeout margin, matches the identical, already-accepted risk class from Story 2.1's `DesktopAudioEngine.stop()`. (Deck.kt)

## Deferred from: code review of 2-4-bpm-key-on-load-tag-read-detect-write-back (2026-08-15)

- No synchronization between tag write-back and a concurrently *playing* deck reading the same source file — BPM/key resolution runs after playback has already started, so `detectAndPersist`'s write-back can truncate/rewrite the exact file `Deck`'s decoder is actively reading. A genuine fix needs either deck/tag-writer coordination (know when it's safe to write) or a platform-verified atomicity guarantee for Android's `content://` path — both are architectural questions beyond an unambiguous code-review patch; a plausible future home is Story 2.5's real command pipeline (deck-state-aware coordination). Desktop's write-then-atomic-replace and Android's post-write size check (both patched this story) reduce but do not eliminate this risk. (Deck.kt, TagFileWriter.kt, AndroidContentUriTagIo.kt)
- Zero automated test coverage for `AndroidTagWriter`/`AndroidContentUriTagIo` — identical, already-accepted pattern to every other Android-platform-specific class in this project (`AndroidTagExtractor`, `AndroidDecodePort`, `OboeAudioEngine`, etc.); no `androidTest`/Robolectric infra exists yet (open Epic 1 retrospective action item, still undecided). Compensated for with genuine `ocbp_fold` on-device verification this story (a pulled, tag-re-read device file conclusively proved the round-trip works), not merely narrated. (AndroidTagWriter.kt, AndroidContentUriTagIo.kt)
- Duplicate `content://` copy-in round trips per track requiring detection — `resolve()`'s tag read and `detectAndPersist`'s tag write each independently copy the source into the cache. Real but moderate I/O cost at realistic (non-52MB-stress-fixture) track sizes; eliminating it cleanly needs restructuring the `TagExtractor`/`TagWriter` interface split, a bigger design change than an unambiguous patch. (TrackAnalysisResolver.kt, AndroidContentUriTagIo.kt)
- The tag-fast-path's cached `Instant` result stamps `beatGrid = null` at `CURRENT_VERSION` — a gap for Story 3.2 to address if Epic 3 ever needs a beat grid unconditionally for a tag-sourced track; backfilling later would otherwise force a global version bump re-analyzing the whole library. (TrackAnalysisResolver.kt)
- BPM precision mismatch between the tag (rounded integer) and the sidecar (full float) is undocumented in any UX copy — no UI in this story displays BPM at all (Story 2.6/2.8 own the real deck UI and BPM readouts); revisit when that UI actually surfaces the value to users. (TagFileWriter.kt)
- A persistent `AnalysisRepository.saveAnalysis` failure inside `detectAndPersist` is swallowed by `runCatching` with no fallback — if the sidecar DB is already broken, every future load re-triggers detection forever. Matches this project's existing precedent of treating a persistently-broken DB as an already-degraded state outside each individual story's fail-closed scope (e.g. Story 1.5's "unhandled DB-open failure crashes startup" deferred item). (TrackAnalysisResolver.kt)


## Deferred from: code review of 2-5-mixerstate-command-pipeline-reducer (2026-08-15)

- `DeckMessage(deckId, "")` is dispatched synchronously right before `onTrackTap`'s async load starts, but the 200ms transport-sync polling loop runs concurrently on a real thread pool (`Dispatchers.Default`) rather than the old single-threaded Compose Main dispatcher � a stale `DeckTransportSynced` carrying the *previous* track's `lastError` could theoretically re-populate `statusMessage` in the narrow window before the new load's own commands land. Impact is a stale-message flash of at most ~200ms; a real fix needs either sequencing guarantees between the polling loop and command dispatch or dropping stale poll-driven errors once a newer `DeckTrackLoaded`/`DeckMessage` has landed � a bigger design change than an unambiguous patch for this story. (MixerController.kt)
- `onPlayPause`'s toggle path calls `deck.pause()`/`deck.play()` synchronously on the caller's thread (not inside `scope.launch`) � inherited unchanged from the pre-Story-2.5 `App.kt#onPlayPause`, not introduced by this refactor. If `Deck.pause()`/`play()` ever perform blocking I/O this could jank/ANR the UI thread; revisit if a future story adds blocking work to those calls. (MixerController.kt)
- `deck.canLoad(source)`/`deck.load(source)` exceptions have no handler and would propagate uncaught (into the UI click handler for `canLoad`, into the coroutine's default uncaught-exception handler for `load`) � inherited unchanged from the pre-Story-2.5 code, not introduced by this refactor. (MixerController.kt)


## Deferred from: code review of 2-6-deck-layout-unfolded-two-deck-folded-single-deck-view-states (2026-08-15)

- True folded+landscape confirmation on real Fold7 hardware � this AVD's cover/folded display could not be forced into landscape via `settings put system user_rotation`, `wm` rotation commands, or `adb emu rotate` (stayed locked at `ROTATION_0`/portrait across all attempts). The width threshold (443dp folded vs 852dp unfolded) was empirically confirmed and cleanly separated by the pinned 600dp constant, and the code correctly falls back to UNFOLDED when folded-but-portrait (matching AC-2's literal "fold + landscape" combined gate) � but the actual single-deck FOLDED layout rendering in a real folded+landscape physical posture has not been visually confirmed on-device. Revisit with real Fold7 hardware or a differently-configured AVD/device_state_configuration.xml. (MixerViewState.android.kt)
- Epic-1-era test-library MP3 rows ("Blush", "Horizon", "Traffic", "Mumbai Science" � the Alix Perez/Distance/DLR/DMVU tagged tracks) are not genuinely playable audio (schema/ingest-testing placeholders from Epic 1, not real fixture files) � tapping one to load hangs indefinitely with neither a loaded/playing state nor a can't-play message ever dispatching. This is a pre-existing test-data gap unrelated to Story 2.6's own code (long-fixture.wav/Test Tone.wav/untitled_tone.wav are the only genuinely decodable fixtures in this library). Consider either replacing these rows with real short audio fixtures or adding a decode timeout/failure path so a genuinely undecodable file surfaces an error instead of hanging silently. (Deck.kt or the Epic 1 test-library seed data)

- Activity recreation on an Android orientation/screenLayout config change likely destroys the `remember`ed `Deck`/`MixerController`/`audioEngine` on the exact fold/rotate event Story 2.6's view-state detection responds to � `MainActivity.kt` declares no `android:configChanges`, contradicting the pre-existing "audio engine starts once, app-lifetime, survives fold/rotate" claim carried in App.kt's own comments since Story 2.3. Pre-existing gap, newly made load-bearing by Story 2.6's fold-detection feature; recommend investigating a `configChanges` manifest fix + verifying real state survival before Epic 3's continuous-mix-session work depends on it. (MainActivity.kt, AndroidManifest.xml)
- Cold-open in the folded+landscape posture has no in-app path or messaging to reach the Library/grant flow � matches the architecture's explicit "folded view has NO library browser" design intent (AC-3/UX-DR19), but a first-run user landing here with no prior session has no way to know they need to unfold first. Fixing well (e.g. a "Unfold to browse your library" message) is beyond Story 2.6's placeholder-shell scope. (MixerScreen.kt)
- `userSelectedViewState` (Story 2.6's desktop view-state toggle) has no session persistence � resets to UNFOLDED on every desktop relaunch. Matches Story 2.6's explicit scope guard against implementing session persistence (Epic 4's job). (App.kt)

## Deferred from: code review of 2-7-eq-master-volume-automation-true-state (2026-08-16)

- Neither `EqFader` nor `MasterVolumeFader` expose `Role.Slider`/`ProgressBarRangeInfo`/accessibility adjust-actions � TalkBack can read the current value (percentage was added this review) but cannot operate either control via accessibility gestures (swipe up/down to adjust). A real fix needs Compose's slider-semantics API properly wired through a custom drag control. (DeckColumn.kt, MasterVolumeFader.kt)
- Deck 2's EQ faders render fully interactive-looking (identical colors, same drag gesture attached) despite being wired to a no-op (matches Story 2.6's established `isLive=false` no-op pattern, correct by design) � no dimmed/disabled visual cue distinguishes them from Deck 1's real, live faders. UX polish, not a functional bug. (DeckColumn.kt)
- Every `onDrag` callback (fired on every pointer-move during a continuous drag) cancels and relaunches a fresh 3-second EQ automation-resume-timer coroutine on `Dispatchers.Default` � functionally correct (verified by `MixerControllerTest`) but unnecessary churn; a debounce (e.g. only relaunch the timer if none is currently pending, or coalesce rapid onDrag calls) would be cheaper. Low priority, not a correctness issue. (MixerController.kt)

## Deferred from: code review of 2-8-tempo-speed-bump-jog-sync-indicator (2026-08-16)

- `onSpeedBump` performs a non-atomic read-then-write of `tempo` (reads `store.state.value.decks[deckId]?.tempo`, then dispatches via `onTempoChanged`) � safe today (single UI thread, no concurrent writer), but will need revisiting once Epic 3's automation loop can also write `tempo` concurrently. (MixerController.kt)
- `SpeedBumpButton` fires its command on `onPress` (touch-down) rather than waiting for a validated release/tap � a user who presses then drags off the button and releases outside still triggers the bump. Matches `Jog`'s already-directed "immediate nudge on press" pattern, but undocumented as a deliberate choice for this specific control. (DeckColumn.kt)

## Deferred from: code review of 2-9-crossfader-progress-line-transport (2026-08-16)

- AC-5's literal focus-order text ("Deck 1 -> Deck 2 -> master -> crossfader -> transport" as five sequential regions) is not structurally satisfiable without restructuring DeckColumn's shell - each deck's TransportRow is nested as the last child within that deck's own DeckColumn (Story 2.6's established shape), so the real traversal is Deck1[...,Deck1-Transport] -> Deck2[...] -> Master -> Crossfader, never a shared trailing "transport" region after the crossfader. Restructuring DeckColumn to hoist transport controls into a separate shared region is a real, non-trivial UI/accessibility-tree change; a future story/review should decide whether to restructure DeckColumn or reinterpret AC-5's literal ordering. (MixerScreen.kt, DeckColumn.kt)
- Folded-view on-device trigger (isLandscape && screenWidthDp < 600) did not activate on ocbp_fold's cover-display posture+landscape combination during this story's verification pass - the emulator's cover display in landscape apparently still measures >=600dp on this AVD image, so the folded overlay's swipe-up-recall/auto-hide could not be exercised live (only verified by code inspection + unit tests on the data side). Revisit with real Fold7 hardware or a differently-configured AVD, same class of gap as Story 2.6's identical folded+landscape confirmation deferral. (MixerViewState.android.kt)
- The folded swipe-up-recall's bottom-origin-band guard (this story's code-review fix) has not been on-device-verified for the exact right "feel" (SwipeUpOriginBottomFraction = 0.85f, SwipeUpRevealThresholdPx = -120f are placeholder-reasonable, undocumented-in-spec values) - revisit if a future on-device pass in an actually-triggerable folded+landscape posture finds the gesture too strict/loose. (MixerScreen.kt)

## Deferred from: code review of 2-11-bpm-in-mixerstate-and-tag-fast-path (2026-08-16)

- DeckAnalysisFinished remains trackId-unguarded � a stale NeedsDetection child surviving structured cancellation can still clobber a newer track's status message via the ANALYZING_MESSAGE-only guard (MixerController.kt:180-185). Pre-existing (predates Story 2.11's DeckAnalysisResolved guard); the new guard closes the bpm/beatGrid class only.
- Detected-path BPM is never plausibility-gated before entering DeckState/the sync readout and the sidecar (MixerController.kt:175-179 + TrackAnalysisResolver.kt:139): a nonsense positive detection renders as a real BPM and is cached at CURRENT_VERSION forever. Deferred: fix touches Story 2.4's deliberate persistence/sidecar-gate designs, out of 2.11's scope boundary; correct placement needs its own story.

## Deferred from: code review of 2-12-playability-fail-fast-gate (2026-08-16)

- Unbounded orphaned-thread accumulation under a future continuous Epic-3 auto-DJ loop: every timed-out Deck.load() spawns a permanently-running daemon thread with no registry/cap; over hours of continuous operation encountering repeated bad candidates this could accumulate indefinitely. Epic 3's continuous loop does not exist in code yet; revisit at Epic 3 kickoff if it proves material. (Deck.kt)
- Concurrent stop()/load() invocations can double-close the same decoder: stop() is not synchronized, so two concurrent callers can both read the same non-null decoder before either nulls it. Pre-existing hazard predating Story 2.12 (the close-then-null pattern was already unsynchronized; 2.12 only added the generation bump alongside it). (Deck.kt)

## Deferred from: code review of 2-13-ad20-frame-position-targets (2026-08-16)

- TOCTOU race between clearDecodedTrackSource's audiblePositionFrames reset and a concurrently in-flight real-time-thread increment for the same deck, on both platforms (OboeEngine.cpp / DesktopAudioEngine.kt). Mirrors the pre-existing, previously-unaddressed ring-buffer clear race from Story 2.10 (same shape, never flagged); narrow and self-correcting. A proper fix (stop the affected deck's mix before clearing, or a lock) is a bigger design change for a future hardening pass.

## Deferred from: code review of 2-14-norepeat-pool-and-commit-gating (2026-08-16)

- `excludedTrackIds` returns unbounded results — no LIMIT, no pagination. Story 3.1 owns lifecycle and must call `purgeExpired` before `excludedTrackIds` to bound the list. (NoRepeatPool.sq:18-21, NoRepeatPoolRepository.kt:33-36)
- `MixPlan` has no `schemaVersion` field — violates AD-5 versioned contract. Story 3.7 owns the versioned serialization contract. (MixPlan.kt:63-79)
- `mix_plans` grows unboundedly — no purge, no TTL, no lifecycle. Story 3.1/4.1 owns the purge lifecycle. (MixPlans.sq, MixPlanRepository.kt)
- [x] ~~No integration test verifying schema ↔ migration equivalence for Prep E tables. Extend `MigrationTest.kt` later.~~ **Resolved by Story 2-16** (2026-08-17): Added `v3 schema migrates to v4 adding the no_repeat_pool pool_state and mix_plans tables` and `v1 schema migrates all the way to current version preserving existing rows` tests. (MigrationTest.kt)

## Deferred from: code review of 2-15-tempo-audio-consumer-spike (2026-08-16)

- Pre-built `ocbp_soundtouch.dll` on classpath lacks reproducible-build verification — no way to confirm checked-in binary matches vendored source; build spike scope, CI pipeline TBD. (ocbp_soundtouch.dll)
- DLL temp-file extraction leaves debris on Windows — `deleteOnExit()` fails when JVM locks loaded DLLs; orphaned temp files accumulate in `%TEMP%`. Cosmetic, proof-of-concept scope. (DesktopSoundTouchBridge.kt:5-6)
- Hardcoded JAVA_HOME/CMake paths in Gradle task and desktop CMakeLists.txt — developer-specific fallback paths break CI and other developers' builds. Build-spike scope; CI story TBD. (build.gradle.kts:11, CMakeLists.txt:7)
- No Android proof-of-concept test for SoundTouch — desktop-only `SoundTouchPortTest`; no `androidInstrumentedTest` verifies the library loads and processes on ARM. Deferred with the existing androidTest infrastructure gap (Epic 1 retro action item). (SoundTouchPortTest.kt)

## Deferred from: code review patches of 2-15-tempo-audio-consumer-spike (2026-08-17)

- [x] ~~**JVM teardown crash (STATUS_STACK_BUFFER_OVERRUN) when the `*2` sample-count fix is active.** All 3 `SoundTouchPortTest` tests pass (0 failures, 0 errors), but the Gradle test-runner JVM process exits with code -1073740940 (`STATUS_STACK_BUFFER_OVERRUN` 0xC0000409) during DLL teardown. Confirmed: the crash is triggered specifically by the frame-to-sample multiplier (`inputFrames * 2`) and is NOT caused by SSE/SIMD (disabling `SOUNDTOUCH_ALLOW_X86_OPTIMIZATIONS` had no effect). The crash does NOT occur on the Android target (SoundTouch compiles into `ocbp_audio.so` there, and the test runner is different). This is a desktop-only JNI DLL-unload-during-JVM-shutdown artifact — the real desktop app will not hit this teardown path. Deferred to Epic 3 integration when real desktop audio playback is verified. (SoundTouchJni.cpp:73-86)~~ **Resolved 2026-08-17** (post-done investigation, not Epic 3): the "DLL-unload artifact" framing was wrong. `SoundTouch.h`'s `putSamples`/`receiveSamples` docs state `numSamples` already counts stereo-interleaved frames ("a single sample contains data for both channels"); `FIFOSampleBuffer.cpp`'s `memcpy(..., nSamples * channels)` confirms it. The `*2` therefore caused a genuine 2x heap buffer overflow (over-read into `input`, over-write into `output`) on every call — a fresh crash dump caught it faulting *inside* `nativeProcess` on a different run, not just at teardown. Fixed by removing the `*2`/`/2` in `SoundTouchJni.cpp`; verified with 5 consecutive crash-free `desktopTest` runs plus a full green regression (`:platformAudio:desktopTest` 45/45, `:sharedCore:jvmTest` 206/206). No Android exposure existed yet (no JNI `process()` bridge written there), but the corrected (non-doubled) arithmetic must be used when Epic 3 writes it.
- **Use-after-free race between close() and concurrent native calls.** `handle` is an unsynchronized `Long`; a concurrent `close()` + `process()` has a TOCTOU window. AD-14 owns synchronization — the render-graph consumer is the only `process()` caller, and `close()` is teardown-only. Deferred to Epic 3 render-graph integration. (DesktopSoundTouchBridge.kt:42-46)
- **No inter-track flush — residual audio bleeds across uses of the same instance.** SoundTouch buffers ~50-80ms internally; same-instance reuse across tracks bleeds old audio into the start of the next track's processing. Already an open question in the story's Dev Notes ("How to handle SoundTouch buffer flushing at track end?"). Deferred to Epic 3 integration. (SoundTouchJni.cpp:49-96)

## Deferred from: bmad-correct-course, Epic 3 kickoff reframe (2026-08-17)

- **EQ never actually filters audio.** Story 2.7 built `DeckState.eq`'s bidirectional state/automation/true-state pipeline and the UI faders in full, but the render graph's `applyEqPassthrough` (both `DesktopAudioEngine.kt` and `OboeEngine.cpp`) is a confirmed literal no-op with unused parameters — moving the bass/mid/treble faders today has zero audible effect, same as tempo before Story 3.4. Unlike tempo (FR-3.4 explicitly requires "BPM exactly matched," giving Story 3.4 an unambiguous mandate), no current FR/AC requires audible EQ filtering — the PRD's hands-free success criteria (45-minute session, no trainwreck) doesn't depend on it, and FR-2.3's own wording is satisfied by the control surface "reflecting the result," not by the audio changing. No story currently owns implementing real 3-band filter DSP inside `applyEqPassthrough`. Revisit as a product decision (does MVP need audible EQ, or is the control-surface simulation sufficient for a hands-free auto-mixer) rather than assuming it's needed. (`DesktopAudioEngine.kt`, `OboeEngine.cpp` — `applyEqPassthrough`)

## Deferred from: code review of 2-16-schema-migration-unification (2026-08-17)

- No transaction wrapping around migration — partial DDL leaves DB in unrecoverable retry loop. SQLDelight's AndroidSqliteDriver has same limitation; DesktopDatabaseDriverFactory wraps with try-catch (driver.close on failure) but doesn't roll back partial DDL. Deferred, pre-existing architectural issue. (DesktopDatabaseDriverFactory.kt:48-81)
- user_version > CURRENT_VERSION silently does nothing — future DB opened by older app version proceeds without warning. Forward-compatibility issue inherent to SQLite user_version; AndroidSqliteDriver behaves identically. (DesktopDatabaseDriverFactory.kt:53-60)
- Concurrent access during migration — no file-level locking at Java/Kotlin level; SQLite handles most concurrency but DDL takes exclusive lock. Single-instance desktop app assumed. (DesktopDatabaseDriverFactory.kt:25-38)
- Corrupt DB handling — JdbcSqliteDriver constructor throws on corrupt file with no user-friendly error message. Pre-existing concern. (DesktopDatabaseDriverFactory.kt:28-37)
- SQL injection in tableExists/hasColumn — string interpolation of table/column names; all callers pass hardcoded literals. Internal-only functions, not user-facing. (DesktopDatabaseDriverFactory.kt:119,130)
- Duplicated test helpers (tableExists, hasColumn, getUserVersion) across MigrationTest, DesktopDatabaseDriverFactoryTest, and production code. Acceptable test duplication. (MigrationTest.kt, DesktopDatabaseDriverFactoryTest.kt)

## Deferred from: Story 2-17 (Android instrumented audio regression harness, 2026-08-17)

- **Robolectric coverage of Android-Kotlin-only classes remains a separate, larger, un-started investment.** Story 2-17 closed the specific, named risk of zero automated coverage on the Oboe/JNI native audio path via a small `androidInstrumentedTest` harness (5 tests, `connectedAndroidTest`) — it deliberately does not cover the Android-Kotlin-only classes that touch zero native code: `AndroidLibraryPicker`, `AndroidTagExtractor`/`AndroidTagWriter`, `AndroidDecodePort`, `AndroidLibraryGrantVerifier`. These would need Robolectric (to shadow the Android framework on the JVM) rather than `connectedAndroidTest`, since they don't need a real device/native library — a distinct, not-yet-scoped future investment. (`platformAudio/src/androidMain/kotlin/com/ocbpautomixer/audio/`, `composeApp/src/androidMain/kotlin/com/ocbpautomixer/app/Android*.kt`)
- **`assembleDebug`'s CMake root cause was a wrong relative path, now fixed as an incidental part of Story 2-17.** `platformAudio/src/androidMain/cpp/CMakeLists.txt`'s `SOUNDTOUCH_DIR` computed `${CMAKE_CURRENT_SOURCE_DIR}/../nativeInterop/...` (one level up, resolving to a nonexistent path) instead of `../../nativeInterop/...` (two levels up, the real vendored location) — this was the previously-undiagnosed root cause behind Story 2-16's "pre-existing SoundTouch native build issue" note. Fixed as a one-line path correction; `platformAudio:assembleDebug` now builds the native library for both ABIs. No longer an open item — noted here only so a future reader doesn't re-search for this root cause.

## Deferred from: code review of 2-17-android-instrumented-audio-regression-harness (2026-08-17)

- **Story 2-15's Dev Agent Record checkbox was never actually true — undetected for two stories.** Story 2-15 checked off `[x] Verified :platformAudio:assembleDebug compiles with SoundTouch linked into ocbp_audio shared library`, but `git show b504184:platformAudio/src/androidMain/cpp/CMakeLists.txt` (Story 2-15's own commit) shows the exact broken `SOUNDTOUCH_DIR` path (`../nativeInterop`, one level short) already present at that commit — `assembleDebug` could not have compiled with SoundTouch linked at that point. Story 2-16 then re-encountered the same failure and dismissed it as "pre-existing SoundTouch native build issue, unrelated to this story" without root-causing it. Story 2-17 is what finally found and fixed the real one-line path bug. Fresh, concrete evidence for the still-open sprint-status.yaml action item "Adopt checkbox discipline — no task marked [x] without recorded evidence" (Epic 2 retro action item #3) — worth a retro/process note, not a code change. (platformAudio/src/androidMain/cpp/CMakeLists.txt; 2-15-tempo-audio-consumer-spike.md Task 2)
- **No instrumented test exercises the real two-deck summed-and-clamped mix.** `OboeEngine.cpp:313-318` sums two simultaneously-sounding decks and clamps to the valid range — the single most safety-relevant numeric behavior `DesktopAudioEngineTest` verifies on desktop — but Story 2-17's instrumented harness only verifies independent position advancement, not the actual mix/clamp math, on real hardware. Not a violation of AC-2 as literally written and consistent with AC-3's "starting point, not full coverage" framing, but a good candidate for the next extension of this harness. (platformAudio/src/androidMain/cpp/OboeEngine.cpp:313-318)
- **No instrumented test verifies actual audio content/correctness — only counters/bookkeeping.** All 5 tests in `OboeAudioEngineInstrumentedTest.kt` assert only `audiblePositionFrames`/`underrunCount`/`lastOpenResultCode`/absence-of-crash; a build that silently produced corrupted or entirely silent audio while advancing its internal counters correctly would pass all 5. Inherent to `OboeAudioEngine` having no synchronous test seam (a pre-existing constraint from Stories 2.10/2.13, not something Story 2.17 could unilaterally fix) — a future golden-file/waveform-comparison investment would need a different mechanism entirely. (platformAudio/src/androidInstrumentedTest/kotlin/com/ocbpautomixer/audio/OboeAudioEngineInstrumentedTest.kt)
- **`libs.versions.toml`'s "verify these are still current stable" instruction has no recorded evidence of follow-through.** Both the inline comment and Story 2.17's Task 1 explicitly call for verifying `androidx-testRunner`/`androidx-testExtJunit`/`junit` are still current stable at implementation time (the same floating-pin convention already applied to Media3/JLayer), but neither the Debug Log References nor Completion Notes record that check having actually been performed, despite that record otherwise documenting evidence unusually rigorously. (gradle/libs.versions.toml:16-18)

## Deferred from: Story 3-1 (Harmonic + BPM picker, 2026-08-17)

- **Half/double-time BPM confusion is not handled by the picker's tolerance comparator.** A track misdetected at half or double its real tempo (e.g. a 174 BPM DnB track reported as 87) would simply score as out-of-tolerance and be excluded from this cycle, rather than being recognized as a plausible harmonic-tempo match. `HarmonicBpmPicker.bpmToleranceScore` only ever compares `bpm` directly, never `bpm x2`/`bpm/2`. Not required by any current FR/AC; a future story could widen the comparator to also check half/double multiples if this proves material in practice. (`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/HarmonicBpmPicker.kt`)
- **`mix_plans` grows unboundedly — no purge/retention logic exists.** `MixPlanRepository.recordPlan` is a plain `INSERT`; every mix cycle that finds a winner adds a new row, forever. Story 2.14's own review flagged this as "Story 3.1/4.1's concern" — Story 3.1 does not implement any retention policy. Likely belongs with Story 4.1's real session persistence work. (`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/MixPlanRepository.kt`)
- **`canDecode` is real per-candidate I/O on Android, not a free check.** `AndroidDecodePort.canDecode` constructs a real `MediaExtractor` and calls `setDataSource` for every remaining candidate on every mix cycle (desktop's equivalent is a free extension-string check). At NFR-3's "hundreds of files" scale with a broad/include-all filter this is a plausible future hot spot on the control thread once `HarmonicBpmPicker` is wired into a live, continuous loop (Story 3.5). Not a problem today (the picker is not yet wired anywhere), but worth watching once real-library-scale testing happens. (`platformAudio`'s `AndroidDecodePort`; `sharedCore`'s `HarmonicBpmPicker.pickNext`)
- **`PoolStateRepository.kt`'s own KDoc is stale.** It still says "the picker (Story 3.1) writes to this at decision time" — Story 3.1 deliberately does not touch `PoolStateRepository` at all (its own AC never mentions it; the reframed Story 3.3 AC assigns the `exhausted` flag, and by extension the repository's bookkeeping, to itself). Fixing the stale comment is optional cleanup for whoever picks up Story 3.3. (`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/metadata/PoolStateRepository.kt`)
- **No instrumented/production wiring of `sessionId` exists yet.** `HarmonicBpmPicker.pickNext` takes `sessionId` as a plain parameter; nothing in production code (`MixerController`, `MainActivity.kt`, `main.kt`) originates one. Whichever story first constructs a live `HarmonicBpmPicker` (3.3 or 3.5) must decide where this comes from — no `Session`/`SessionId` type or generator exists anywhere in the codebase today. (`sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt`)

## Deferred from: code review of 3-1-harmonic-bpm-picker (2026-08-17)

- **Camelot-format regex now exists as two independently-maintained copies.** `TrackAnalysisResolver`'s `private`, `jvmAndAndroidMain`-scoped `CAMELOT_PATTERN` (`^(1[0-2]|[1-9])[AB]$`) and `CamelotWheel`'s new `commonMain` one (`^(1[0-2]|[1-9])([AB])$`) already differ textually (an extra capture group) though both currently accept the identical string set. DRY/drift risk if the format rule ever changes in only one place. Deferred — cross-module consolidation (e.g. promoting a shared `commonMain` constant) is bigger than any single story's scope. (`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/CamelotWheel.kt`; `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/analysis/TrackAnalysisResolver.kt:225`)
- **The picker never checks `AnalysisResult.analysisVersion`.** Once `AnalysisResult.CURRENT_VERSION` is ever bumped for an algorithm change, a library track analyzed under an older version — but not recently reloaded onto a deck (the only path that re-triggers analysis today) — keeps being scored by `HarmonicBpmPicker` on stale data with no path back to re-analysis from the auto-mix side. Needs a re-analysis-triggering mechanism, a materially larger feature than a picker-side fix. (`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/HarmonicBpmPicker.kt`)
- **A non-finite candidate BPM could crash `MixPlanRepository.recordPlan`'s JSON serialization.** Latent: requires a pre-existing gap elsewhere (the sidecar-write plausibility gate applies to the tag-write path, not unconditionally to every sidecar save) to actually produce a non-finite value in the first place; today's real `BpmDetector` never does. If it ever did, `HarmonicBpmPicker` would record every remaining candidate (not just the winner) into `candidatePool`, so even a non-winning bad value would crash `pickNext`. Fix belongs at the analysis-write boundary, not in the picker. (`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/HarmonicBpmPicker.kt`; `MixPlanRepository.kt:18`)
- **The deterministic tie-break rule couples the mix's next pick to arbitrary MP3-tag artist-name spelling/capitalization.** When two candidates score identically, `LibraryRepository.list()`'s own stable sort order (artist, then title) decides the winner — inherent to any deterministic-but-PRD-unspecified tie-break scheme, not a functional defect, but worth naming explicitly since no PRD/UX document anticipates or intends this coupling. Informational only. (`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/HarmonicBpmPicker.kt`)
- **A disqualified (known-bpm-but-out-of-tolerance) candidate's real BPM distance is discarded, not recorded.** `bpmScore` is hard-coded to `0f` for these candidates in `CandidateRecord`, regardless of how close they actually came — reducing `MixPlan`'s AD-6 "inspectable" quality for this specific case. Fixing this needs a new `CandidateRecord` field, which crosses Story 3.1's "populate, do not redefine" schema constraint on Story 2.14's data class. Candidate for Story 3.7 (versioned MixPlan/MixerState serialization contract), which is exactly the story positioned to revisit this schema. (`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/HarmonicBpmPicker.kt`)
- **`decisionFrame` is trusted with no monotonicity/unit validation.** `HarmonicBpmPicker.pickNext` forwards its caller-supplied `decisionFrame` straight into `NoRepeatPoolRepository.purgeExpired` with no sanity check that it's actually a monotonic 48kHz output-frame count (AD-15/AD-20). Matches this codebase's pre-existing convention (`NoRepeatPoolRepository.markPlayed`/`purgeExpired` already trust their own frame parameters the same way) — not a new risk introduced by this story, but worth a shared note for whichever story first wires a real clock source into this parameter (3.3/3.5). (`sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/HarmonicBpmPicker.kt`)
- **`MixerControllerTest`'s polling-loop test is flaky, confirmed pre-existing and unrelated to Story 3.1.** `` `the polling loop's dispatched DeckTransportSynced carries the live Deck's current positionFrames-totalFrames` `` (real threads, 8s/2s bounded waits) failed repeatedly during Story 3.1's code-review patch verification. Rigorously isolated via `git stash --include-untracked` (reverting to clean HEAD `81e75aa`, touching zero Story 3.1 code): the identical failure reproduced on the unmodified baseline too, alongside at least one clean pass on that same unmodified baseline — the test is flaky on HEAD itself. The test's own code comments already document a prior, analogous "aggregate suite pressure" timing fix (Story 2.12) — this may be a recurrence of the same class of fragility, possibly needing another timeout bump or a sturdier synchronization primitive. Not fixed here — `MixerControllerTest.kt` belongs to an already-`done` story and is outside Story 3.1's scope; logged as a sprint-status action item instead. (`sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt`)

## Deferred from: code review of 3-3-mixplan-commit-gating-survival (2026-08-21)
- DeckPlaying dispatch could override a user pause landing mid-commit race (MixerController requestMixCycle Committed branch) — pre-existing onTrackTap pattern, not introduced by 3-3.
- Rapid double requestMixCycle: superseded cycle cancelled mid-commit can leave the freed deck PLAYING, poisoning the successor into a spurious Refused — 'newer supersedes' design choice; revisit with Story 3.5's continuous loop.

## Deferred from: code review of story 4.1 (2026-08-27)

- `mixTimelinePosition = 0` and empty `planHistory` in persisted snapshots — AC-2's "position maps back onto the fresh timeline" and Task 4's "plan history index" are not populated. Deferred: requires the engine plan-replay/auto-continue machinery whose scope the 4.1 resume-semantics decision resolves. (MixerController.kt:291)
- AC-5's library-pick flow is asserted only via "empty default MixerState", not UI navigation (no UI test harness in MVP; behavior pre-existing in App.kt). Deferred, pre-existing/verification-only. (SessionPersistenceTest.kt)

## Deferred from: code review of 4-2-media-foreground-service-background-continuity (2026-08-27)

- Exported service + open intent-filter lets any installed app force-foreground `MainActivity` — `MediaPlaybackService` is `exported=true` with an `AUDIO_BROWSABLE` intent-filter (pre-existing, Story 4.0, required for Android Auto); this story adds a new externally-reachable trigger (any app can `startService()` a bare intent with no caller-identity check, and if a resumable session exists this forces `MainActivity` to the foreground). Redesigning the export/permission model belongs to Story 4.3 (Android Auto media projection). (AndroidManifest.xml:25-32, MediaPlaybackService.kt:87-88)
- `hasResumableSession()` doesn't verify the track/file is still reachable before relaunching — only checks deck transport state (PLAYING/PAUSED), not whether the referenced track/file still exists. Root cause pre-dates this story: `reconnectRestoredDecks` (Story 4.1) silently `continue`s past a missing `libraryRepository.getById(trackId)` with no error message, leaving a "PLAYING" projection with a dead deck. Story 4.2 only adds a new trigger path (the self-heal relaunch) that surfaces the pre-existing gap more often. (MediaPlaybackService.kt:130-136; root cause MixerController.kt:358-401)
- **AC-2's "artist" requirement — decision D2 (review, 2026-08-27): accepted as an MVP gap, AC-2 amended.** No artist source exists anywhere in `DeckState`/the metadata pipeline yet (MP3 tag reading + `MixerState` both lack it) — needs its own scoped story to thread an artist field through from tag extraction to `MediaSessionProjection`, not a one-line notification fix. `MediaSessionProjection.artist` stays `""` until that story lands. (MediaSessionProjection.kt:48)

## Deferred from: code review of 3-5-continuous-auto-dj-loop (2026-08-28)

- [x] ~~**Transition pacing defeats the PRD's 45-minute-session metric.** Once auto-DJ is engaged, each track plays for only ~10-20 seconds before the next transition begins — `TransitionPlanner.MIN_LEAD_BARS = 1` (Story 3.2, pre-existing) means every committed cycle starts its transition as soon as 1 bar after the pick, and the loop-continuation hook re-triggers immediately on every completion; an 8-track library exhausted its no-repeat pool in well under a minute on both platforms. Not a Story 3.5 defect (that story's own ACs are all satisfied) — deferred: already filed as backlog story `3-8-transition-pacing-and-track-runtime` (user decision 2026-08-28, flagged for Winston/Architect since it touches AD-20's frame-scheduling contract and the already-shipped `TransitionPlanner`) before this review. (MixerController.kt:1046, TransitionPlanner)~~ **Resolved by Story 3-8** (2026-08-29): `TransitionPlanner.planTransition` now prefers the LATEST lead-and-coda-respecting boundary instead of the earliest (candidate generation extended to the coda, capped at `MAX_CANDIDATE_BARS=2000`) — `MIN_LEAD_BARS` is unchanged, only what "the chosen boundary" means among the candidates that satisfy it. A hand-verified 4-minute/128 BPM test case now plays 93.75% of the track before mixing out (was ~1.6% under the old selection). No `MixerController.kt`/AD-20 changes — confined entirely to `TransitionPlanner.kt`'s candidate-selection strategy. (`TransitionPlanner.kt`)

## Deferred from: 3-8-transition-pacing-and-track-runtime (2026-08-29)

- **Heightened (not new) Epic-4 session-restore gap: an "armed, held, waiting" transition can now last minutes instead of seconds.** Story 4.1's own deferred items already note session-restore doesn't replay `mixTimelinePosition`/plan history for a mid-transition snapshot ("Deferred from: code review of story 4.1", `mixTimelinePosition = 0` entry above). Story 3.8 makes the freed deck's "loaded, paused, silent, waiting for its transition boundary" period much longer in the common case (potentially minutes, where it was previously seconds) — making an app-kill during that window more likely to be *encountered* in practice. This is Epic 4's already-filed gap, not a new one Story 3.8 introduces or is scoped to fix. (`MixerController.kt` `armCommittedTransition`/`awaitAudibleBoundary`; root cause in Story 4.1's session snapshot shape)
- **Pre-existing test-quality nuance found and fixed while updating `MixerControllerTest.kt` for the new boundary values.** Several tests (`crossing the committed start boundary...`, others using `newArmedFixture()`) set a deck's fake audible position to "just past" the OLD hardcoded boundary (e.g. `180_001L`) to test genuine boundary-crossing. Under the new (correct) boundary, that same hardcoded value no longer represents "just past" anything — the tests would have kept passing anyway, but only via `awaitAudibleBoundary`'s stalled-poll give-up fallback (~3s), not genuine boundary-crossing, silently testing something other than their own stated name. All updated to the new boundary + 1 so they again genuinely test crossing, not the stalled-poll escape hatch. Worth a general testing-hygiene note: a fake/test-double's static position value that happens to satisfy a bounded-wait's *fallback* path can mask a test no longer exercising what it claims to. (`MixerControllerTest.kt`)

## Deferred from: 2-18-master-volume-and-crossfader-audio-wiring (2026-08-29)

- [x] ~~**EQ's render-graph call site contradicts AD-2's stage order — Story 2.19 must restructure it, not just fill in the DSP.** AD-2's chain is "...3-band EQ → per-deck gain → mixer/crossfader → master → sink" (EQ per-deck, BEFORE the mix), but `applyEqPassthrough` is called on the already-SUMMED stereo buffer, post-mix, on both engines (`DesktopAudioEngine.kt`'s `renderLoop()`, `OboeEngine.cpp`'s `onAudioReady`) — pre-existing since Story 2.1's stage scaffolding, not introduced by Story 2.18. Story 2.18's new master-volume stage correctly sits after this regardless (master is unambiguously last in the chain either way), so it did not need to resolve this. Story 2.19 (real EQ DSP) will need to move `applyEqPassthrough`'s call site to be per-deck and pre-mix (inside `mixDeckChunk`/`onAudioReady`'s per-deck loop, alongside the envelope/crossfader gain, rather than once on the combined output) to actually match the architecture and produce per-deck-correct filtering. (`DesktopAudioEngine.kt` `renderLoop`/`mixDeckChunk`; `OboeEngine.cpp` `onAudioReady`)~~ **Resolved by Story 2-19** (2026-08-29): `applyEqPassthrough` deleted entirely on both engines. Real 3-band EQ (cascaded low-shelf/peaking/high-shelf biquads, RBJ Cookbook formulas) now runs per-deck, immediately after time-stretch and before the transition-envelope/crossfader gain multiply, inside `mixDeckChunk`'s (`applyEqBand`) and `onAudioReady`'s per-deck loops — exactly AD-2's chain order. (`DesktopAudioEngine.kt`, `OboeEngine.h`/`.cpp`, new `Biquad.kt`/`EqCurve.kt`)

## Deferred from: code review of 3-8-transition-pacing-and-track-runtime (2026-08-30)

- **`MAX_CANDIDATE_BARS` truncates "latest-viable" selection for hour-scale tracks.** `MAX_CANDIDATE_BARS = 2000` (Story 3.8) caps candidate generation, so coverage is ~62 min at 128 BPM and ~46 min at 174 BPM (KDoc's "~133 minutes" headroom is a 60 BPM figure, misleading ~3x at the app's core BPM). A single-file DJ mix longer than coverage would transition at roughly the cap boundary rather than the true latest coda-honoring boundary. Graceful (still plays the majority of the track; never reverts to the ~10-20s bug) and explicitly sanctioned by AC-4, but the cap constant / KDoc mismatch is worth revisiting if hour-scale files join the library. (TransitionPlanner.kt:58-65)
- **Mid-hold stalled-poll escape / outgoing-EOS-before-envelope-end collapses a committed transition to an ASAP mid-bar start.** With Story 3.8's latest-viable selection the armed hold is now minutes, and `awaitAudibleBoundary`'s pre-existing ~3s stalled-poll escape (`MixerController.kt:1171-1181`) fires on any genuinely-frozen position then calls `startHeldDeck` unconditionally (`MixerController.kt:1130-1136`) — mid-bar start, no disclosure, no re-plan. Realistic trigger on desktop: `totalFrames()` returns `estimatedTotalFrames` (`DesktopDecodePort.kt:163/241`), often an over-estimate for VBR/MP3, so a fade planned exactly to the estimated end can hit true EOS mid-fade and freeze. Deferred, accepted for MVP — user decision 2026-08-30: same class as the already-disclosed Epic-4 restore gap; filing a dedicated follow-up is preferred over expanding Story 3.8 across AC-1's "MixerController unchanged" boundary. Pre-3.8 the fade sat at the track's start so the mismatch was never reached. (`TransitionPlanner.kt`; `MixerController.kt` `armCommittedTransition`/`awaitAudibleBoundary`; `DesktopDecodePort.kt`)


## Deferred from: code review of 2-18-master-volume-and-crossfader-audio-wiring (2026-08-30)

- [x] ~~**AC-7's required human-ear listening pass (both targets) was not performed and is accepted-for-MVP with a re-require at the Story 4.4 parity gate.** The story's Task 8/AC-7 demands real on-device/desktop listening verification "required, not optional", and the Dev Agent Record honestly discloses no listener was present this session. The code-level evidence is strong (equal-power law unit tests, MixerController publish tests on all three trigger paths, engine-level numeric tests on desktop, real JNI smoke on the `ocbp_fold` AVD 8/8) but nothing audibly confirms the master fader and crossfader sound correct at the speakers. Notably, the new Android instrumented smoke asserts only that `audiblePositionFrames` advances — it would pass even if `nativeSetMasterVolume`/`nativeSetDeckCrossfaderGain` bodies were empty — a gap compensated for only by the controller-to-port publish tests. Deferred, accepted for MVP (project owner, 2026-08-30): consistent with prior audio-story handling. **Re-required before Story 4.4 (cross-target parity gate) closes** — a listening/multi-value-affects-output pass on both Windows desktop and the Fold7. (`OboeAudioEngineInstrumentedTest.kt:286-293`; `DesktopAudioEngine.kt` `renderLoop`; `2-18-master-volume-and-crossfader-audio-wiring.md` AC-7)~~ **Resolved by Story 4-4** (2026-08-31): human listening pass performed on BOTH targets (listener = Steve). Desktop: master fader swept 100%→0%→100%, crossfader dragged center→full-left→full-right on an audible track (Traffic, BPM 130) — volume falls to near-silence and returns cleanly, no jumps/clicks/pops, no both-silent dead spots. Fold7 AVD: identical sweep pattern on an audible track (2:59 TURNO) via host speakers — identical result. Both confirm the Story 2-18 numeric invariants (equal-power crossover, master sum-clamp, NaN fail-closed) audibly, on both targets. (4-4-cross-target-parity-gate.md, Completion Notes T3.3)

## Deferred from: code review of 2-19-real-eq-dsp (2026-08-30)

- **AC-7 human-ear listening pass** - Story 2.19's EQ was verified by automated tests (401 sharedCore + 74 desktop + native CMake builds) and a 9/9 Android instrumented smoke, but no human listener was present. Decision by project owner (2026-08-30): accepted for MVP, mirroring the identical Story 2-18 decision. **Re-required as a prerequisite of the Story 4.4 cross-target parity gate.** Specifically, the listening pass must verify (a) audible boost to +12 dB and cut to -26 dB on all three bands on BOTH the Fold7 and Windows 11, and (b) the BH-3 caveat: Android falls back to the device's real sample rate when 48 kHz is unavailable, which shifts every EQ corner/center by the rate ratio - the gate must confirm the actually-opened stream rate equals 48000 (warning-loggable path added by the review patch) or accept the shifted response.
  - **Resolved by Story 4-4 parity gate (2026-08-31 + 2026-09-01):** (b) BH-3 is CLOSED — confirmed via `ocbp_fold` logcat: `Stream opened: api=AAudio ... sampleRate=48000` (the `getSampleRate() != 48000` LOGW did not fire); desktop's 48 kHz anchor independently confirmed holding. No rate-ratio EQ shift applies on either target. (a) the extremes sweep is **now CLOSED — completed by ear on BOTH targets (2026-09-01)**: on `ocbp_fold`, all three bands (bass/mid/treble) were driven to the +12 dB fader-top and −26 dB fader-bottom extremes on a real TURNO tune (`3. TURNO - NEXT LEVEL`) and each extreme was **confirmed by the human listener Steve** (boost then cut, per band); on Windows 11 the extremes were driven programmatically on all three bands and Steve performed an independent manual check, confirming "all three EQ sweeps work correctly." (4-4-cross-target-parity-gate.md, Completion Notes T3.5) — **2-19 AC-7 fully closed.**

## Deferred from: code review of 4-4-cross-target-parity-gate (2026-08-31)

- **`onForceTrack(deckId, forceTrackId)` (FR-3.6, Story 3.6) has zero UI wiring on either target.** Confirmed by exhaustive search — no `onForceTrack`/`ForceTrack` reference anywhere in `composeApp`, no long-press/combined-click/context-menu affordance on any library row. Pre-existing scope decision (Story 3.6's own Dev Notes: *"composeApp files - no UI changes for skip/force controls (those are future stories)"*) that a follow-up story never picked up — Skip's UI wiring landed later (demonstrably works live on both targets today), force-track's did not. Evidenced only via the automated suite (`MixerControllerTest`'s 3 `onForceTrack*` tests + `MixCycleEngineTest`'s 4 force-track tests, all green). A genuine product-reachability gap (an FR-3.6-listed user capability with no path for any user to invoke it), distinct from a test-harness limitation. Needs an explicit owner decision: ship a UI affordance in a follow-up story, or accept sharedCore-only as sufficient for MVP. (`MixerController.kt:875-884`; 4-4-cross-target-parity-gate.md, Completion Notes T4.3)
- **Stale "Next track in N bars." microcopy persists on an idle/disengaged deck after natural end-of-stream.** When a deck reaches natural EOS with the other deck idle, auto-DJ disengages by design (`disengageAutoDjIfBothStopped`, `MixerController.kt:750-770`, `MixerControllerTest.kt:2018`'s designed contract) — correct, not dead air. But the last-armed-cycle's "Next track in N bars." message is never cleared on disengage, so it visibly persists past the point it's still true. Observed on desktop; not yet confirmed whether the AVD shows the identical staleness (same shared UI code, so expected to match). Cosmetic-only, non-blocking. (`MixerController.kt`; 4-4-cross-target-parity-gate.md, Completion Notes T4.1)
- **AVD folded+landscape posture: reachable via `device_state`/`wm size` overrides, but full on-device visual confirmation remains tooling-blocked.** Prior boundary (Stories 2.6/2.9) said the AVD's cover display "stayed ROTATION_0/portrait; width-threshold classes never triggered folded." This story went further: `adb shell cmd device_state state 0` (CLOSED) reaches the genuine physical cover display (1080×2364 @ 390dpi); `settings put system user_rotation 1` rotates it (`ROTATION_90` confirmed); `wm size 500x1200` (on top of the rotation) produces a configuration deterministically satisfying the code's exact FOLDED trigger (`MixerView State.android.kt:24-26`: `w492dp h205dp`, landscape) — `rememberMixerViewState` is a pure function of exactly these two values, so the code **must** take the FOLDED branch here. However, `uiautomator dump` fails (`null root node returned by UiTestAutomationBridge`) and `screencap` cannot be cleanly targeted at the correct logical display in this forced multi-display configuration, so no direct semantic/visual confirmation of the *rendered* folded content was obtained on the AVD (desktop's folded view WAS directly confirmed — content matches UX-DR20 exactly). Accepted as the gate's boundary per its own pre-authorization. A future session could revisit with a physical Fold7 device (removes the emulator-tooling variable entirely) or by investigating uiautomator's multi-display attach behavior specifically. (`MixerView State.android.kt`; 4-4-cross-target-parity-gate.md, Completion Notes T5.2/5.3)
- **No real Android Auto head unit / Desktop Head Unit / Automotive OS image exists in this environment.** Matches Story 4.3's own recorded boundary. The AA skip-command parity claim (Task 6) is verified at exactly two levels — source-level (`SessionCallback.onSkipToNext()`/`onSkipToPrevious()` and the phone Skip button both call the identical `MixerController.onSkip()`, no branching) and instrumented-contract level (`MediaPlaybackServiceInstrumentedTest`'s 6/6 green, confirming the service the AA session would attach to is live and discoverable) — never on an actual car screen. No car-screen observation is or was claimed. (4-4-cross-target-parity-gate.md, Completion Notes T6.1-6.3)

## Deferred from: code review of 4-4-cross-target-parity-gate (2026-09-01)

Review of the Task 7.1 tempo-reset patch (`DeckTrackLoaded` writes `tempo = 1.0f` + regression test), baseline `0eaf9c6`. Findings NOT blocks to the patch landing — the four `[patch]` findings are being applied by this same session per the review workflow; the below are `[defer]` (pre-existing/cosmetic/out-of-scope).

- **`DeckStopped` and natural EOS still leave a stale tempo on a trackless deck** (defer, pre-existing & cosmetic). bpm/beatGrid reset at stop/EOS (`MixerReducer.kt:70-77,93-101`) but tempo does not; a stopped deck advertises its last ratio on the slider. Render is protected — `publishScheduleIfDue` removes the tempo entry for a trackless deck — so no audible impact, and the next load now resets it (Task 7.1). Lifecycle is asymmetric with the new load-time invariant; a uniform "clear track identity" helper (bpm/beatGrid/tempo/jogPhaseOffset) is a good future cleanup but not required to land Task 7.1.
- **Auto-DJ commit transient: tempo snapshot-flashes 1.0 → locked between `DeckTrackLoaded` and `DeckTempoChanged`** (defer). The commit coroutine (Dispatchers.Default) emits an intermediate identity state (a blocking `loadAnalysis` call at `MixerController.kt:1048` widens the window) before the lock lands (`:1067-1069`); UI collectors on main could render a mid-frame "+0%" on a committed candidate. Cosmetic-only — the deck is held silent until `startHeldDeck` — true-state restored a frame later; a compound atomic reset→lock transition is a larger refactor out of scope for this patch.
- **`lockedTempo == null` branch beats silently on identity — no "BPM not exactly matched" degradation message** (defer). When neither BPM is available the freed deck starts at identity (least-bad, AD-7-aligned — better than inheriting a stale ratio, which is the point of the Task 7.1 fix), but FR-3.4's "BPM exactly matched" is silently not achieved. Surface a `MIX_CYCLE_NO_GRID_MESSAGE`-class degradation message as a follow-up.
- **Magic `1.0f` identity literal with no named constant; convention expressed three ways** (defer). `MixerReducer.kt:63`, `DeckState` default, and the render-side "absent = identity" convention each express identity separately. A named `const val IDENTITY_TEMPO = 1.0f` in the core would make the invariant discoverable and drift-proof against future `TEMPO_MIN/MAX` edits.

## Deferred from: code review of 2-20-deck-layout-mockup-fidelity-sync-bpm-unified-transport (2026-09-02)

- **Schema-v1 field additions (`lastActiveDeckId`, `nowPlayingArtist`) without a SCHEMA_VERSION bump** � defensible and verified: the frozen gate is the envelope's `schemaVersion` (enforced on deserialize, SessionSerializer.kt:32-38), and additive default-valued fields decode mutually (`ignoreUnknownKeys = true` + `encodeDefaults = true`, SessionSerializer.kt:16-19). The one real consequence � a restored pre-2.20 session with both decks loaded and `lastActiveDeckId = null` shows an enabled-looking but dead shared transport � is subsumed into this review's decision finding. (MixerState.kt, SessionSnapshot.kt)
- **JogNudgeButton has no `semantics { onClick }` � TalkBack cannot activate ring nudges** � pre-existing pattern: matches SpeedBumpButton/EqFader/MasterVolumeFader, already deferred under Stories 2-7/2-8 (controls are read/announced but not operable via accessibility gestures). (DeckColumn.kt)
- **MediaSessionProjection comment "No artist tag is exposed via DeckState in MVP" now stale** � `nowPlayingArtist` landed in Story 2-20 but the Epic 4 projection (out of scope) still claims no artist exists and leaves the AA now-playing artist slot empty. Follow-up for an Epic 4 story. (MediaSessionProjection.kt)
- **Folded view announces a dead "Load a track, Deck 1" action (`onLoad = {}`)** � UX-DR20 forbids a library browser in the folded view, so the action is spec-mandated dead weight; TalkBack users in the folded posture get a no-op Load. Polish for a future pass (e.g. suppress the inner-load node in folded state). (MixerScreen.kt)

## Deferred from: code review of 2-23-bpm-analysis-range-selector (2026-09-02)

- **New `configStore.load()` call added to `TrackAnalysisResolver.resolve()`'s tag-hit branch on every call** (defer). Contradicts that method's own KDoc ("safe to call inline... no tag-file I/O at all," left unedited by this diff). `DesktopLibraryConfigStore.load()` does an uncached file read + JSON decode on every call - the same class of hot-path config re-read this project's own Story 1.6 code review already flagged and fixed elsewhere (`App.kt`'s caching comment). Real architectural tension, but negligible practical impact at this call frequency (bounded by user load actions, not a hot loop, at NFR-3's "hundreds of files" scale); a proper fix (a live-invalidating cache) is beyond this story's scope. (TrackAnalysisResolver.kt)
- **`AnalysisRange.RANGE_0_100`'s literal `0` BPM floor is practically unreachable** (defer). The pre-existing `MIN_PLAUSIBLE_BPM = 20f` gate (unchanged by this diff) was never reconciled against the new enum value - a legitimately-detected sub-20-BPM value skips correction/caching-benefit entirely. No real music exists below 20 BPM so this has no practical consequence today; the underlying "an implausible detected value is cached forever, never re-triggering detection" mechanism pre-dates this story - newly-surfaced by (but not introduced by) this story's 0-floor range. (TrackAnalysisResolver.kt)

## Deferred from: code review of 3-9-mix-window-bar-range-widened (2026-09-03)

- **Widening ALLOWED_MIX_WINDOW_BARS to include 64 (and removing 4/8) increases exposure to TransitionPlanner's pre-existing AD-7 earliest-viable-boundary degrade path, with zero new test coverage for the 64-bar case specifically** (defer). TransitionPlanner.kt/TransitionPlannerTest.kt are explicitly forbidden from being touched by this story's own AC-6, and the story's own Dev Notes already extensively document and consciously accept this exact tradeoff (the 64-vs-96 rationale) as a deliberate, bounded risk. A concrete follow-up: add TransitionPlannerTest.kt coverage for a track whose remaining runway sits just above/below the new 64-bar+lead threshold. (Command.kt, TransitionPlanner.kt)
- **Zero automated composeApp test coverage for MixWindowButtons' chip row** (defer). The "the UI already generically picks this up by construction" claim (AC-2) rests entirely on one manual code-reading pass. MixWindowButtons predates this story (Story 2.9/3.4 era); adding broad new UI test coverage for it is beyond this story's own deliberately minimal "smallest possible blast radius" scope (sharedCore-only). (MixerScreen.kt)

## Deferred from: code review (second pass) of 2-20-deck-layout-mockup-fidelity-sync-bpm-unified-transport (2026-09-03)

- **EQ fader inter-band gap (UiSpacing.S1 = 4dp) undershoots the mockup's own spacing** (defer). mixer-unfolded.html's `.eq{gap:20px}` / mixer-folded.html's `gap:28px` vs the shipped 4dp. Fixing this properly requires the broader fold-aware-sizing architectural decision this codebase's Dev Notes explicitly scope out ("one size for both view states"); the primary complaint (individual control width) is addressed by a separate patch, gap spacing is a smaller, lower-priority follow-up. (DeckColumn.kt)
- **SharedTransportRow's centering Arrangement has no visible effect at the unfolded call site** (defer). MixerScreen.kt's unfolded call passes no modifier, so the row is wrap-content-sized there with nothing to center within - only the folded call site passes Modifier.fillMaxWidth(), where the centering actually does something. Dead/ineffective code, no visible defect, cosmetic-only. (MixerScreen.kt)
- **Two documentation-clarity nits**: resolveSharedTransportDeck()'s KDoc contains a garbled sentence about commands "seeing the keys" of MixerState.decks (unclear as written), and SyncIndicator's reworded KDoc example states both the new "173" and old "174" numbers back-to-back with no explanation which is current - low-value prose polish. (MixerState.kt, DeckColumn.kt)

## Deferred from: code review of 2-21-tap-to-move-master-volume-eq-crossfader (2026-09-03)

- **Cross-target (Android) parity for the new tap-or-drag gesture code is unverified - only desktop Compose UI tests exist** (defer). Task 5 Subtask 5.3 (manual on-device verification) is honestly left unchecked in the story's own Tasks section, and sprint-status.yaml already carries an open action item for a future cross-target parity spot-check on this exact surface (filed via sprint-change-proposal-2026-09-01.md). Not silently dropped, appropriately out of this review's scope to force right now. (MasterVolumeFader.kt, Crossfader.kt, DeckColumn.kt)
- **No defense against, or test of, a second concurrent pointer touching the same control mid-gesture** (defer). All three gesture blocks use `changes.firstOrNull { it.id == pointerId } ?: break`, silently ignoring any other pointer - a real gap versus the replaced detectDragGestures' built-in multi-pointer robustness, but low real-world likelihood for a single-hand-operated DJ control, and properly designing/verifying a fix needs real multi-touch hardware, not just a blind code patch. (MasterVolumeFader.kt, Crossfader.kt, DeckColumn.kt)
- **The claimed "project owner's approval" for the new test-only compose.desktop.uiTestJUnit4 Gradle dependency (AC-3 deviation) is not corroborated by any artifact** (defer). sprint-change-proposal-2026-09-01.md (the story's own cited scope source) contains zero mention of this dependency or any pre-authorized AC-3 exception - the "approval" claim rests solely on the dev agent's own self-report. Moot in practice: two subsequent stories (2.20, 2.23) have since built their own Compose UI tests on top of this exact dependency, making retroactive removal impractical regardless of the historical record. (composeApp/build.gradle.kts)

## Deferred from: code review of 2-22-desktop-window-sizing-parity (2026-09-03)

- **Off-screen/multi-monitor risk when a target DpSize exceeds the current display's usable bounds** (defer). AC-7 already discloses this exact class of risk for the Unfolded (883dp-tall) case on a smaller laptop display as a known, accepted, non-blocking caveat - this extends the same underlying risk to the Folded case (970dp-wide) against a narrow or secondary display, which AC-7's own text doesn't explicitly mention. Verifying/fixing this properly needs real multi-monitor or small-display hardware to test against. (main.kt)
- **Parity was verified at exactly one OS display-scaling factor (100%); most real Windows laptops default to 125-200%** (defer). Compose Desktop's dp-to-px handling has known rough edges at non-100% scaling factors. Related: whether GetWindowRect's measurement (used as the "852x883 px exact" proof) represents the whole OS window including title-bar/border chrome, or just the Compose content area, was never independently established - if the former, the actual rendered content area is smaller than the claimed dimensions by the chrome thickness. (main.kt, Dev Agent Record)
- **The Folded target (970x443dp) may not fit its own documented content - a full stacked vertical deck strip inside only 443dp of height** (defer). Task 3.4 (the one check capable of catching a bad fit) was itself explicitly not performed this session (no image input). Connects to Story 2.20's own prior finding of the jog cluster clipping under the old, undersized 600dp-tall window - the Folded case deserves the same kind of genuine visual verification pass once available. (main.kt)

## Deferred from: code review of 1-7 / 2-24 / 2-25 (2026-09-04)

- **Grant-time re-ingest (`startIngest`) does not call `tombstoneSweep`, so an in-session re-grant won't heal pre-existing managed-folder duplicates until the next open-time sweep or rename reconcile.** The auto-heal Story 1.7 relies on (scan excludes the managed folder - its rows drop out of `present` - `tombstoneSweep` marks them missing) is wired only at `App.kt:199` (startup open sweep) and `App.kt:340` (post-rename reconcile); the grant/ingest path at `App.kt:277-292` (`startIngest` - reachable from re-grant at `App.kt:504`) calls only `repository.ingest`, which adds/updates but never tombstones. New grants under Story 1.7 never produce duplicates, and a historical library heals on first open after the upgrade, so the gap is narrow (in-session re-grant with pre-existing duplicates leaves them visible until restart). Fixing it requires threading the scan root into `startIngest` - a small change to a pre-existing Story 1.2 code path, out of this tight pass. (App.kt)
- **Name-based managed-folder exclusion can silently drop a genuine user subfolder that happens to share the configured `managedFolderName` (AC-2's inherent tradeoff).** Both scanners prune any directory matching the configured name with no check that it is actually the app's own managed folder, and the exclusion applies at first-ever grant (`App.kt:198`, grant-time pickers) before the app has created its folder. A user who renames the managed folder to e.g. "Music" and grants a folder already containing their own "Music" subfolder loses those real tracks silently - a behavior regression vs. the pre-1.7 full-tree walk, with no in-app indication the walk was skipped. Accepted-by-design: AC-2 explicitly mandates keying off the configured name. Worth revisiting (e.g. exclude only after the managed folder is known to exist, or surface a "N tracks skipped" note) if it proves confusing. (DesktopLibraryGrantVerifier.kt:31-35, AndroidLibraryGrantVerifier.kt:55)
- **The exclusion match is byte-exact (`child.name == managedFolderName`), so case drift breaks it and the reconcile assumes exact-case on disk.** NTFS/SAF are case-insensitive/case-preserving; the normal path is safe because the app creates the folder from the same config string (identical case), but an OS-level (non-Settings) rename that changes case means (a) the folder stops being excluded - its copies re-index as duplicates (the exact W1 defect), and (b) `applyManagedFolderRename` passing `newName` to `scan` (`App.kt:338`) assumes the on-disk name is byte-identical to `newName`. A case-insensitive compare would harden both, but OS-level renames already break the app's `managedFolderName` labeling regardless, so this sits just below the fix bar for this pass. (DesktopLibraryGrantVerifier.kt:31, AndroidLibraryGrantVerifier.kt:55, App.kt:338)
- **Relocating status onto the single-line, ellipsized `{artist} {bpm} bpm` meta can clip artist/BPM when a persistent (non-clearing) error status is set.** The reducer clears `statusMessage` only on task success, so an error status (`lastError`, a MIX_CYCLE_* failure) lingers and shares the `maxLines = 1` + `Ellipsis` line; with right-side ellipsis the appended status itself is what is most likely truncated, but a very long artist/BPM can be squeezed. Explicitly accepted at story creation: the story's own guidance kept single-line for driver-glanceability. Revisit if error visibility matters. (DeckColumn.kt:315-333)
- **The rewritten explicit-recursion desktop scanner has no visited-set/cycle guard, so a directory symlink/junction cycle (A->B, B->A, or a junction to an ancestor) stack-overflows; the caller's `runCatching` swallows it, leaving an empty scan that the startup sweep then tombstones as all-missing.** The same `isDirectory`-follows-reparse-point exposure existed in the pre-1.7 `walkTopDown`, so this is not a new defect class, but the explicit rewrite keeps and slightly re-exposes it. At MVP scale (a hand-granted music folder) a junction cycle is unlikely; worth a visited-set or depth cap if file-watch/full re-scan lands. (DesktopLibraryGrantVerifier.kt:31-40)
- **No automated test exercises `applyManagedFolderRename`'s reconcile ordering (passing `newName` to `scan` before `managedFolderName` state flips) or a case-mismatched folder name.** `DesktopLibraryScannerTest` covers scan-level exclusion, the null default, and the configured-name variant - all exact-case, Kotlin-created names - but not the rename reconcile, which is the seam Story 1.7's heal claim most depends on. `DesktopLibraryPickerTest` covers only the picker's `renameManagedFolder` primitive, not the reconcile that consumes it. Test-coverage gap, out of this pass's scope. (DesktopLibraryScannerTest.kt, App.kt:331-341)

## Deferred from: code review of 2-26-per-deck-gain-fader (2026-09-10)

- **Restored mid-hold gain is silently dropped on reconnect** (defer). A user-held gain (static render hold envelope) is not part of the persisted session contract — holds are render-side, live objects; on session restore/reconnect the deck re-arms fresh, dropping the held value with no surface indication, and if the reconnect fails the restored state flag can desync from the render. Low real-world likelihood (mid-hold + restore overlap). Properly re-creating the hold requires persisting the hold alongside the mix timeline — beyond this story's scope. (MixerController.kt)


## Deferred from: code review of 5-6-tag-sourced-bpm-under-analysis (2026-09-27)

- **Persisted MixPlan.analysisPending semantics widened (winner-bpm-null --> also 'needs re-detection before use') with no schema version marker.** MixPlan is a Story 3.7 frozen contract (AD-12); the live engine uildPlan path never sets it (default false), so pickNext and the engine disagree on its meaning. (MixPlan.kt:85, HarmonicBpmPicker.kt:171)
- **pickNext (no production caller) now diverges from the ladder selection policy.** A tag-sourced out-of-tolerance BPM becomes a tier-3 winner where pickNext previously returned null, and the class KDoc still claims the picker is 'not wired into MixerController'. Pre-existing dead-code drift, unchanged by Story 5-6. (HarmonicBpmPicker.kt)
- **AnalysisResult.isAnalysisComplete is a row-shape coincidence, not a provenance fact.** Merge-preserve (AnalysisRepository.kt:39) means a stale-version waveform-bearing row re-saved by the tag-hit path keeps its waveform and certifies a tag BPM as detector-grade; narrow (stale-version-only) and a real fix needs the provenance field the story deliberately rejected. (AnalysisResult.kt:49-62)
- **Force-track branch commits nalysis?.bpm verbatim with no completeness gate.** Pre-existing; outside AC-1's letter (picker candidates), but that value then drives the tempo lock at MixerController.kt:1928-1929. (MixCycleEngine.kt:197-209)

## Deferred from: code review of 5-7-crossfader-slim-stretched-centred-label (2026-09-29)

- **The folded crossfader overlay exactly covers the folded transport row, so Play/Skip/Stop are dead for the full 5s auto-hide window after every swipe-up recall.** Both are bottom-centred in the same `Box` (`MixerScreen.kt:302`): the transport row sits at `frameBottom-64dp .. frameBottom-16dp` (16dp `Column` padding + a 48dp row, `MixerScreen.kt:357`) and the crossfader overlay's 48dp interactive band lands on exactly the same band (`.width(160.dp).padding(bottom = S4)` + `height(48)`, `MixerScreen.kt:372`) at 160dp wide, fully covering the transport row's 168dp width. `Box` hit-tests children in reverse declaration order and the crossfader is declared last, so its `awaitFirstDown(requireUnconsumed = true)` wins and the transport buttons' `detectTapGestures` are never in the hit path - a tap where Play should be silently sets the crossfader to ~0.5 instead. PRE-EXISTING: before Story 5.7 the band was 60dp tall (spanning `frameBottom-76dp .. frameBottom-16dp`), which covered the transport row's 48dp just as completely; 5.7 narrowed the visible sliver but changed neither the horizontal extent nor the overlap. The folded view's entire transport cluster is therefore unusable whenever the crossfader is showing. (MixerScreen.kt, Crossfader.kt)
- **The unfolded bottom-bar crossfader collapses to 0dp - inert AND invisible - when the window is narrower than the bottom-bar `Row`'s fixed children demand (~383dp), and the desktop window sets no `minimumSize`.** The `Row`'s `RowMeasurePolicy` computes `spaceToDistribute = (maxWidth - fixedSpace).coerceAtLeast(0)`, so the `weight(1f)` `Column` (`MixerScreen.kt:257`) is measured at `maxWidth = 0` and the crossfader's `fillMaxWidth()` yields 0dp. All three `widthPx > 0` guards swallow every tap and drag, the drawn track renders 0dp wide, yet the semantics node still announces `Role.Button` / "Crossfader, N percent" - a screen-reader focusable that does nothing. `main.kt:70` uses `rememberWindowState(width=..., height=...)` with no `minimumSize`, and the window is freely resizable. ATTRIBUTION VERIFIED EMPIRICALLY during the 5-7 review: a throwaway probe confirmed `Modifier.width(160.dp)` measures 0px under an incoming `maxWidth = 0` (the modifier is coerced into the incoming constraint), so this is PRE-EXISTING and was NOT introduced by Story 5.7's removal of the hardcoded width - both the old and new forms behave identically here. Fixing it properly means a real `WindowState(minimumSize = ...)` plus defence-in-depth so a zero-width laid-out control is observable rather than silent. (MixerScreen.kt, main.kt, Crossfader.kt)
- **The folded crossfader's auto-hide is not interaction-aware, so it can vanish mid-drag and silently abandon the gesture.** `LaunchedEffect(crossfaderRevealed)` (`MixerScreen.kt:295-300`) is keyed on a Boolean, and `onValueChange` never touches that state. Two consequences: (a) re-setting `crossfaderRevealed = true` on a continued upward drag does not restart the 5s deadline, because the key value is unchanged; (b) a user who recalls, waits ~4s, then begins a drag gets the composable removed from composition at the 5s mark while the finger is still down. `Modifier.pointerInput(Unit)`'s coroutine is cancelled mid-`awaitPointerEventScope`, so the drag stops at its last committed delta with no flush and no final `onValueChange`, and the control disappears under the finger. Fixing it means hoisting an interaction signal out of `Crossfader` and keying the hide on a timestamp (or an `isDragging` flag) rather than a Boolean. (MixerScreen.kt)
- **PARTIALLY RESOLVED 2026-09-29 — the 2D `hypot` tap-vs-drag slop gate now has a test; the slop CONSTANT is still unpinned.** `Crossfader.kt:139` uses `kotlin.math.hypot(totalXDelta, totalYDelta) > touchSlopPx`, a fix mandated by Story 2.21's review specifically to stop "a large swipe purely on the orthogonal axis" from misfiring as a tap-to-set at release. Regressing it to `abs(totalXDelta) > touchSlopPx` previously left BOTH crossfader tests passing, because every move in both was purely horizontal. PRE-EXISTING since Story 2.21, whose review applied the fix but added no test for it; re-identified in the 5-7 review, which then closed the test half. **`crossfader_purelyVerticalDragPastSlop_doesNotFireTapToSet` (FaderTapToSetTest.kt) now covers it**: a press at 80dp of a 160dp track swiped straight up must never deliver the tap-to-set value `0.5`, which is exactly what the `abs(totalXDelta)` form would produce. Note the first version of this test asserted `values.isEmpty()` and failed - crossing the 2D slop legitimately delivers `0f` (zero horizontal delta, so the value is unchanged); the assertion is on the absence of the *tap value*, not of a callback. **STILL OPEN:** the 8dp `TAP_TO_SET_TOUCH_SLOP` itself remains unpinned in either direction - the tap test moves zero pixels (so it passes at any positive slop) and the drag test's first move is 50dp (so it only fails if slop >= 50dp). Tripling the constant to 24dp would still leave the suite green. Closing that needs a test that moves a *small* non-zero distance below and above the intended 8dp boundary. (Crossfader.kt, FaderTapToSetTest.kt)

## Deferred from: code review of 5-9-theme-system (2026-10-10)

- **Config save is a load-modify-write that can wipe the whole config on a decode hiccup.** Both stores silently return `LibraryConfig()` when the persisted JSON fails to decode (`DesktopLibraryConfigStore.kt:16-18`, `AndroidLibraryConfigStore.kt:14-16`); `configStore.save(configStore.load().copy(themePreference = pref))` (`App.kt:620`) then overwrites the file's entire contents with defaults + the new theme, dropping `libraryRootUri`, `activeFilter`, `analysisRange`. Desktop `save()` is non-atomic `file.writeText()` (truncate-then-write, `DesktopLibraryConfigStore.kt:23`), so a crash mid-write produces exactly the corrupt file that triggers this path. PRE-EXISTING: the sibling `analysisRange` handler (`App.kt:576`) has the identical pattern; Story 5-9 adds one more claimant. (App.kt, DesktopLibraryConfigStore.kt, AndroidLibraryConfigStore.kt)
- **Selected-chip text `InkPrimary` on `AccentBrand` is ~3.16:1 in the Dark scheme (fails UX-DR23's 4.5:1 floor).** New `ThemeChip` (`SettingsScreen.kt:220`) copies the existing `AnalysisRangeChip`/`MixWindowChip` "InkPrimary text in both states" convention; PRE-EXISTING pattern, Story 5-9 adds a third claimant rather than fixing it. (SettingsScreen.kt)

## Deferred from: live run of the AUTO MIX toggle + startup-restore fix (2026-10-11)

- **Quitting the app with AUTO MIX engaged (both decks stopped) and relaunching comes back DISengaged — the prior-session AUTO MIX mode is not restored.** User-accepted for now (the toggle itself is functionally correct); owner said "put it on the backlog for later." The 2026-10-11 fix stopped the transport-sync sweep from flashing the engaged flag off at startup (`MixerController.kt` `disengageAutoDjIfBothStopped` / `autoDjSetHasStarted` gate, and `maybeReArmRestoredSet` no longer normalizes a no-playing-deck restore off), so the remaining gap is on the persistence/restore side: with BOTH decks stopped, `periodicSaveIfDue` (gated on a deck playing) never writes a session while live, and there was no prior ENGAGED snapshot from the previous run to restore — the last persisted session predates the engagement. Likely hooks to investigate: when main.kt's dispose-save runs relative to stop, whether an engaged-but-idle session is ever persisted, and whether restore of `autoDjEngaged=true` with `epochProgress.currentTrackId=null` survives the whole path end to end. (main.kt, MixerController.kt `periodicSaveIfDue` / `restoreSession`, MixerReducer.kt `SessionRestored`)

## Deferred from: code review of spec: track-tap-loads-stopped (2026-10-15)

- **`interruptArmedTransition`'s HELD-candidate release is asynchronous (a launched `completeStopDeckCore`) while a manual load's `loadTrack` clears the freed deck's decoded source synchronously — the two can interleave with no ordering guarantee** (defer). PRE-EXISTING (Story 3.12), not introduced by this spec. The new load-stopped HELD branch tolerates the *observable* effect (a stale HELD projection is waited out, bounded by `transitionMaxStalledPolls`, before classifying) so a mid-release tap degrades gracefully rather than miscategorizing — but the underlying race (the release's `DeckStopped` landing on a deck a fresh `clearDecodedTrackSource`/`useDecodedTrackSource` cycle just re-armed) is untouched. A proper fix needs a single serialized owner of per-deck load/release transitions, beyond this spec's scope. (MixerController.kt `interruptArmedTransition` / `loadTrack` / `handleManualLoadWhileEngaged`)
- **The force-track branch in `runCycle` still upserts the no-repeat pool for the forced track** (defer). PRE-EXISTING sibling of the manual-override path this spec cleaned up (the review patch removed the equivalent upsert from `manualOverrideOutcome`); `onForceTrack` routes through `onTrackTap` only in the engaged no-playing fallback, so the force path's own pool bookkeeping now diverges from the manual path. Out of scope — the spec's Never list forbids picker/commit changes. (MixCycleEngine.kt force-track block, `manualOverrideOutcome`)

## Deferred from: code review of 6-2-beat-grid-derivation-beatgridding (2026-10-19)

- **Whole-library one-time whole-track structure backfill latency vs AD-8's bounded commit wait.** The new `structure_fingerprint == null` escalation gate makes every pre-increment (waveform-bearing, fingerprint-less) row run a full `detectAndPersist` → whole-track paced side decode (≈2–3 min per track at `CHUNK_PACING_MS = 50`) the first time the picker/loader encounters it. During a live set that one-time backfill can exceed Story 3.3's bounded commit wait, forcing AD-7 stepwise softening; the resolver comment reasons about convergence but not this first-pass latency cliff. This is the increment's ENH NFR-C tension (Story 6-1 AC-3 fixed the budget ~105 s / 3-min track) — whether to stage the backfill (precompute via Scan Library, raise the commit wait, or accept degradation) is an increment-level decision, out of Story 6.2's derivation scope. (TrackAnalysisResolver.kt:190-192, `CHUNK_PACING_MS`)
- **AD-26's derivation-fingerprint (staleness-vs-absence) is not implemented; `FINGERPRINT` is the 6-1 capture fingerprint.** The escalation gate only tests `structure_fingerprint == null`; nothing ever compares a stored fingerprint to the current one, so changing the 6.2 derivation maths can never invalidate a stored doc (and `BeatGridDoc` carries no version). The `BeatGridDoc` KDoc ("a derivation is covered by `StructureSignals.FINGERPRINT` presence") states the unimplemented policy as fact. PRE-EXISTING (Story 6-1 established the constant/gate; no derivation changes have shipped). (BeatGridDoc.kt:12; StructureSignals.kt:44; TrackAnalysisResolver.kt:190)
- **`signals.sampleRate` is trusted raw.** `derive` computes `intervalFrames` in whatever rate the port reports and the resolver copies it into `BeatGrid` with no normalization, so a non-48 kHz capture would commit a grid in the wrong coordinate space (AD-28 fixes 48 kHz). Unreachable today — the shipped port always passes `OUTPUT_SAMPLE_RATE` (48000) and `EMPTY` has `sampleRate = 0` (guarded). Contract robustness only. (BeatGridDerivation.kt:58)
- **Tag fast-path can overwrite a stored MEASURED doc/grid when `loadAnalysis` throws.** `cached = runCatching { analysisRepository.loadAnalysis(trackId) }.getOrNull()` conflates "no row" with "read failed"; the tag arm then persists a non-null `BPM_FALLBACK` doc that merge-preserve does not guard (merge-preserve only keeps the stored value when the incoming one is null). Effectively unreachable — `loadAnalysis` reads SQLite and its codecs fail closed without throwing — but the "a tag hit can never clobber a stored measured doc" comment is not strictly true. (TrackAnalysisResolver.kt:136,319-326)
- **`GridSource` enum forward-compat.** `BeatGridDoc.decode` uses `ignoreUnknownKeys`, which covers extra JSON fields but not an unknown enum literal: a future `GridSource` value makes the whole doc decode to `null`, so `isMeasuredGrid` returns false and a subsequent Settings range switch would silently replace a measured grid with a `BeatGrid.fromBpm` grid (the orphaned doc keeps saying MEASURED). Not reachable until a future enum value ships. (BeatGridDoc.kt:64)

## Deferred from: 6-5-beat-grid-interval-fit-precision (2026-10-30)

- **Resolved by this story:** the 6-2 deferred item "AD-26's derivation-fingerprint
  (staleness-vs-absence) is not implemented; `FINGERPRINT` is the 6-1 capture fingerprint" — Story
  6.5 adds `BeatGridDoc.derivationFingerprint` (`"beat-grid/robust-interval-fit-v2"`), presence-checks
  it in `decode` and requires it in `hasValidInvariants`, so a derivation change now invalidates
  stored docs without touching `AnalysisResult.CURRENT_VERSION` or `StructureSignals.FINGERPRINT`.
- **Half/double pulse lock survives the fit.** The comb search sweeps only
  `coarse × (1 ± 5 %)` (`INTERVAL_SEARCH_RATIO`), so when the coarse median of the quantised onset
  gaps lands on a subdivision (≈2×) or a half-time pulse (≈½×) the true beat is outside the window and
  `agreesWithExpectedBpm` rejects the implied tempo — the row stays `LOW_CONFIDENCE` and retains its
  committed grid. Deliberate scope boundary (widening to sub-multiples would need the octave gate to
  become a lattice search). The library's nonzero stored documents are dominated by 16 320/16 800;
  its 28 zero-interval documents do not reveal whether the coarse gate rejected a subdivision, so
  the number of tracks affected by this separate pulse-lock limitation has not been measured.
  (BeatGridDerivation.kt, `fitGrid`/`INTERVAL_SEARCH_RATIO`)
- **One investigated track still completes `LOW_CONFIDENCE`.** Obsolete VIP fits 16 349 frames
  (fine-scan reference 16 352) but scores 0.40 under the preserved observed-onset/Downbeat anchor
  policy. `MIN_CONFIDENCE = 0.6` was not tuned. Further onset/phase-confidence investigation is
  separate; this is not established to be a detector-only problem. BOMBOCLAT DUB's initial 0.24
  was instead an anchor bug fixed in this story: requiring the observed steady anchor to agree with
  the fitted phase raises confidence to 0.78 (`MEASURED`). See
  `_bmad-output/test-artifacts/story-6-5-verification-2026-10-30.md`.
- **A weak re-derivation retains even a bad legacy committed grid.** Story 6.5 AC-7 and the existing
  promotion contract keep the committed grid on `LOW_CONFIDENCE`, then mark the attempt completed.
  If a pre-fix `MEASURED` row committed 16 320, a weak new fit does not revert that column to the BPM
  grid and is not retried endlessly. The fresh-detection probe's BPM fallback must not be mistaken
  for proof that every stale measured row will be repaired. Changing this retention policy needs a
  separate decision; no such change was made here.
- **Library-wide re-derivation is queued, not done.** Every stored doc predates the fingerprint, so all
  264 analysed rows are promotion-eligible and converge through the Story 7.3 warm-up at ≈118 s per
  180 s track on the Fold7 (hours of low-priority work). Expected and intended; recorded so a future
  "why is the grid still 16 320 on this track?" report has an answer.

## Deferred from: code review of 6-5-beat-grid-interval-fit-precision (2026-10-30)

- **Measured-grid adoption does not drive the tempo lock (W1, HIGH, pre-existing).**
  `MixerController.kt:2555-2559` still locks using reported BPM only. Two adopted measured periods
  16,540 and 16,444 with the same 174.6-BPM label therefore receive tempo ratio 1.0 and diverge
  approximately 1.49 beats over a 64-bar blend. This consumer inconsistency predates 6.5 (measured
  grids were first adopted in 6.2); more reliable promotion makes it easier to encounter, but no
  new audio regression was demonstrated by the derivation/parity gates. A separate story should
  reconcile measured-grid rate with BPM lock/sync while preserving picker scoring, tags and the
  one-source/frame-space invariants. It is not patched within this derivation-only story (AC-9).
  Evidence: `_bmad-output/test-artifacts/story-6-5-review-2026-10-30.md`.

## Deferred from: Fold7 mixer control layout quick-dev review (2026-10-31)

- source_spec: `_bmad-output/implementation-artifacts/spec-fold7-mixer-control-layout.md`
  summary: Progress seek ignores movement carried only by the final release event.
  evidence: Baseline ProgressLine already updates preview only while pressed and commits the stored preview on release; the independent compiled renderer probe pressed at25% and released at75% without a move event, seeking5,556,000 instead of16,668,000 frames in the463-second fixture. Pre-existing, not introduced by the header-timer relayout.
- source_spec: `_bmad-output/implementation-artifacts/spec-fold7-mixer-control-layout.md`
  summary: CUE can stay inert after pending analysis becomes ready because its pointer coroutine retains the original disabled state.
  evidence: Baseline CueButton uses pointerInput(Unit) with captured enabled; a first pending-state tap followed by BPM/grid resolution and an enabled-looking tap emitted zero CUE callbacks in the independent probe. Pre-existing manual-transport state-refresh bug; not changed by the relayout.
- source_spec: `_bmad-output/implementation-artifacts/spec-fold7-mixer-control-layout.md`
  summary: Recalled folded crossfader overlays and intercepts the shared transport buttons.
  evidence: Independent970×443dp/font1.3 probe measured Skip overlapping the crossfader by48×40dp; the baseline overlay and transport are already bottom-centred in the same Box, with an equal or larger collision under the older padding. Pre-existing overlay-placement issue; not fixed in this layout request.


## Deferred from: code review of 7-4-frame-committed-blend-delivery-and-origins (2026-11-07)

- **Fold7 on-device parity evidence — SUPERSEDED 2026-11-07: PERFORMED.** The Fold7 (`RFCY71NTX8Y`,
  SM-F966B, Android 17) was attached and the 8-test suite ran on-device: **8/8 green (5.4 s,
  0 failures)** on the final run. One intermittent first-run failure is recorded honestly:
  `aSeekInvalidatesTheCommittedProgramAndRestoresIdentityGain` asserted post-seek identity once
  at 7/8 state, re-ran identical code and passed — the liveness wait-until race class already
  tracked by the standing "MixerControllerTest polling-loop flake" action item (epic 3), not an
  engine or Story 7.x regression; no source change between runs. Still open: the real listening
  pass (audible judgment on a live transition, both targets; the test evidence proves
  committed-frame PCM only) and the human visual pass of the committed-marker strip on-device.



## Deferred from: Story 7-5 implementation (2026-11-07)

- **Fold7 on-device parity evidence — UPDATE 2026-11-07: PERFORMED.** Same run details and the
  one intermittent first-run wait-until flake recorded in the 7-4 entry above. Still open: the
  real listening pass on BOTH targets of the new audible intro and a human visual pass of the
  new committed-marker strip (S/E/A rendering, estimate label) on both fold states.
- **`missed-alignment` is provably unreachable under the approved clamped compression.** With
  `S' = max(A - R, lead)` and `D' = min(D, C - S')` subject to `A <= ceiling`, `D' >= A - S'`
  holds in every regime, so a compressed handoff can never land before the aligned beat - the
  `selectionOutcome` vocabulary value exists only as a defensive branch (and to satisfy the
  story's outcome table). Recorded so a future reader doesn't hunt for a missing
  trigger case that cannot exist; the branch stays (defense in depth, no test can pin it).



## Deferred from: code review of 7-5-audible-run-up-windows-and-truthful-markers (2026-11-07)

- **Deeper blend-teardown semantics on seek.** A seek on a participating deck generation-fences
  that deck's program entry in the engine (correct per AD-32/AD-30) while the other deck's entry
  may stay adopted; the 7-5 review patched only the DISPLAY contract (the marker projection
  clears on seek). Whether the controller should additionally cancel/re-arm the whole blend on
  seek is 7.4-owned teardown policy and was deliberately not changed here. Related, a
  pause-to-resume continuity loss is invisible to the controller (observing it would require
  exposing the engine's source generation into UI state, which AD-28 forbids); display cannot
  react to what control cannot see.
- **Class-3 compression outcome labels.** A literal reading of the approved clamp formula
  (S' = max(A - R, lead), D' = min(D, C - S')) applied to a phrase candidate whose A lies above
  the ceiling or below `lead` could label the outcome `compressed-phrase`; the implementation
  skips such candidates as genuinely infeasible and lets the bar lane deliver - so the recorded
  class is `compressed-bar`. The recorded class is honest about what delivered the envelope;
  there is no audible difference; only the label differs from a hypothetical formula reading.

## Deferred from: bmad-build review loop 1 - spec-epic7-live-session-followups story 1 (2026-11-09)
- source_spec: `_bmad-output/specs/spec-epic7-live-session-followups/stories/1-harden-downbeat-anchor-selection-library-re-derivation.md`
  summary: Snap-fall-forward — a qualifying groove bar without an observed on-fit beat keeps scanning, so the anchor can land one bar past the establishment (the CAP-1 symptom class) on sparse-onset intros.
  evidence: Verified in the shipped scan (`grooveEstablishedAnchor` continues on snap failure); occurrence on real captures unknown (977/100 pins passed). Settle with a sweep diagnostic counter of snap-fallbacks and/or a sparse-onset fixture; if real, medium-high.
- source_spec: `_bmad-output/specs/spec-epic7-live-session-followups/stories/1-harden-downbeat-anchor-selection-library-re-derivation.md`
  summary: Fold7 cost of the whole-library re-derivation wave unmeasured — the fingerprint bump queues ~217 re-derivations per install; per-track cost is estimated (wall-days) but not measured on-device for this wave.
  evidence: Stories 6.1/7.3 measured the promotion class on the Fold7 previously; this wave's numbers are desktop-only. Settle with a connected-Fold7 instrumented run plus warm-up soak counters.
- source_spec: `_bmad-output/specs/spec-epic7-live-session-followups/stories/1-harden-downbeat-anchor-selection-library-re-derivation.md`
  summary: Probe harness hedge — the 90 s row budget relies on suspension points; a hypothetical non-suspending hang class would bypass both the row budget and the 4 h cap (Future+interrupt hedge).
  evidence: The observed hang was carrier-less suspension and the hardened rerun completed 2h25m with 0 stuck rows, so current evidence says it works; settle with a hang-corpus/stress rerun before adopting the heavier mechanism.
- source_spec: `_bmad-output/specs/spec-epic7-live-session-followups/stories/1-harden-downbeat-anchor-selection-library-re-derivation.md`
  summary: Companion/memlog text defects pre-dating the story — rev-4's A appears as both 12,175,680 and 12,166,400; rev-1's identity row shows identical frames with a nonzero delta; memlog "≤70 ms every A" vs the rev-4 bar-lane fallback; "six transitions" vs seven completed + rev 8; "CAAP" typo; "two copy slips" listing three.
  evidence: Authored by the owner's filing session and now entering git via this change; owner-owned artifacts needing reconciliation, not a code change. Settle with an owner-led reconciliation pass over `.memlog.md` and `live-session-evidence-2026-11-08.md`.
- source_spec: `_bmad-output/specs/spec-epic7-live-session-followups/stories/1-harden-downbeat-anchor-selection-library-re-derivation.md`
  summary: Fold7/ART device run of the shared pad-intro parity case is owed — compile-verified only (`:platformAudio:compileDebugAndroidTestKotlin` green, no device run this session); the desktop suite runs the identical shared case, and ENH NFR-B's physical cross-target evidence stays with Story 7.3's standing device suite.
  evidence: Verified from the run log + both suite registrations; settle by running `:platformAudio:connectedDebugAndroidTest` on a device-attached owner session and recording the parity-case result beside the audit artifacts.

## Deferred from: bmad-build review + live session - spec-epic7-live-session-followups story 2 (2026-11-09)
- source_spec: `_bmad-output/specs/spec-epic7-live-session-followups/stories/2-restore-per-frame-blend-automation-readback-under-programs.md`
  summary: EQ band automation-engaged flags linger after a blend ends/stop (GAIN flag clears, band flags do not) — a stopped deck shows a lit automation-glow with nothing driving it until the next load; the state-lifecycle clear (stop/EOS/load clearing band flags like the 2-26 GAIN precedent) is a policy decision for its own small story.
  evidence: Verified in the reducer: `DeckStopped`/EOS branches clear only `ControlId.GAIN` (`MixerReducer.kt:227` and its EOS twin) and the load branch clears only TEMPO+GAIN (`:193`) — the same shape as the accepted TEMPO post-stop residue defer ("DeckStopped and natural EOS still leave a stale tempo on a trackless deck", deferred 2026-09). The story-2 readback makes the class user-visible on every program blend (glow was dead under programs before), so the next story decides whether stop/EOS/load clear all band flags ("nothing may claim X, automation engaged on a deck automation is not driving", the 2-26 precedent).
- source_spec: `_bmad-output/specs/spec-epic7-live-session-followups/stories/2-restore-per-frame-blend-automation-readback-under-programs.md`
  summary: The per-band readback path (dispatch + per-band ownership mask) is band-generic but only ever exercised with BASS curves - the shipped pattern set (Classic/Eased/BassSwap) carries no MID/TREBLE curves, and a synthetic mid/treble program needs a test seam the controller does not currently expose.
  evidence: Review finding; `BlendProgramCompiler` compiles curves for exactly the bands a pattern drives (`TransitionPatterns`: only `BassSwapPattern.bass`). When a mid/treble-driving pattern lands, add its readback case (and consider a committed-program test seam) rather than widening this story's blast radius.

- source_spec: `_bmad-output/specs/spec-epic7-live-session-followups/stories/3-truthful-deck-total-readout-equals-decoded-length.md`
  summary: CAP-3 follow-up test coverage - the three `invalidateVerifiedTotalCache` hook sites' adoption timing, repository-failure swallow (null-to-header indistinguishability until re-check), and memoization read-count cadence are untested.
  evidence: CAP-3 review findings; the 5s bounded re-check convergence IS covered (`CAP-3 - a verified length backfilled after the load is adopted via the bounded re-check`), but the remaining three need an extraction seam (`AnalysisRepository` is a concrete non-open class - no wrapping fake is possible) and an invalidation-observable harness (hook outcomes are unobservable on a shared fake decode port whose header and decoded counts agree). Decide the seam before further display-side work.



- source_spec: `8-1-editor-overlay-canvas.md`
  summary: Pre-existing default-locale time formatting in the deck readout (`DeckColumn.kt` displayMmSs, `"%d:%02d".format(...)`) localizes digits on non-Latin-digit locales, the same class Story 8-1's review patched in the editor's own `EditorViewportMath.formatTime`.
  evidence: Story 8-1 review (Edge Case Hunter, verified 2026-11-11): the editor readout was patched to locale-independent manual digit composition, but the identical pre-existing pattern at DeckColumn.kt:1732 (deck progress `mm:ss`) predates this story and is not its change; a non-Latin-digit device locale would localize the deck time readout the same way.


- source_spec: `8-2-owner-grid-persistence.md`
  summary: On owner-calibrated rows the optional outro refresh feeds owner-re-based phrase-boundary frames against the capture grid's lattice filter, degrading the UNEVEN fallback to bar-phase — a pre-existing mismatch class the owner docs make systematic.
  evidence: Story 8-2 review (Edge Case Hunter, verified 2026-11-11 at OutroDerivation.kt:92-94): `refreshOutroIfNeeded` decodes the phrase doc without a grid gate and passes its boundary frames to `OutroDerivation.derive`, whose UNEVEN fallback modulo-filters them against the capture grid (BeatGridDerivation.derive(signals, bpm)) — owner-grid-space frames fail the filter and the exit degrades to the bar-phase fallback. The class predates this story (pre-8.2 phrase frames were committed-grid-space vs the capture grid); on owner rows it is systematic but the outcome is the defined ENH FR-7 graceful degradation (never a stall). The gated re-base fix belongs with 8.6's Effective-Grid scheduler rewiring, which redesigns the outro's grid-space consumption.

- source_spec: `8-3-calibration-primitives-ui-audition.md`
  summary: Pre-existing duplicate `import com.ocbpautomixer.app.ui.editor.editorClosesOn` in `App.kt` (lines 57 and 59) predates the story and compiles as a lint-level wart.
  evidence: Story 8-3 review (Blind Hunter + Verification Gap, verified 2026-11-11 at HEAD 7a808e9): both import lines exist in the committed baseline, so the duplication predates this story's changes; Kotlin tolerates duplicate imports. Delete one line in any future App.kt-touching story.

- source_spec: `_bmad-output/implementation-artifacts/8-4-suggest-affordance-persisted-scan-candidates.md`
  summary: Desktop databases at `user_version > 0` behind current have no column probe before `Schema.migrate`, so a crash between the migration and the `user_version` write re-runs the last migration's ALTER and every later open fails with "duplicate column name".
  evidence: Story 8-4 review (Edge Case Hunter ECH2, verified 2026-11-13 at `composeApp/src/desktopMain/kotlin/com/ocbpautomixer/app/DesktopDatabaseDriverFactory.kt` L55-58): `migrateToCurrentSchema` case 3 runs `Schema.migrate` then `setUserVersion` as two separate steps, and `detectLegacyVersion`'s cumulative column probes guard only the `user_version == 0` path. The window predates this story (present since 6.sqm's multi-ALTER migration); 8.4 adds one more migration hop to the exposed population without creating the defect. Fix direction: run the cumulative column probes in case 3 as well, or make migrate+pragma atomic.

- source_spec: `_bmad-output/implementation-artifacts/8-4-suggest-affordance-persisted-scan-candidates.md`
  summary: A partially-applied multi-ALTER migration file (e.g. 7.sqm's two owner-doc ALTERs) crashes the `user_version == 0` legacy-probe repair path — the probe is per-migration-file and re-runs the whole file, failing on the already-applied first ALTER.
  evidence: Story 8-4 review loop 2 (Blind Hunter BH2-5, verified 2026-11-13): `detectLegacyVersion` returns 7 when either owner column is missing, and `Schema.migrate(7, current)` re-applies 7.sqm's first `ADD COLUMN owner_grid_calibration_doc` → "duplicate column name" on every subsequent open. Pre-existing — the pre-8.4 probe returned 7 for the same shape; per-column probe granularity (one probe per ALTER) or an atomic migrate+pragma transaction is the fix class.

- source_spec: `_bmad-output/implementation-artifacts/8-4-suggest-affordance-persisted-scan-candidates.md`
  summary: The App-level editor wiring has no test harness — `applyEditorSuggestion`'s clear-then-claim status discipline, the chip-audition origin threading to the confirm dialog, and the chip-tap refusal path are verified by inspection only.
  evidence: Story 8-4 review loop 2 (Verification Gap + Blind Hunter, verified 2026-11-13): greps across `composeApp/src/desktopTest` for `App(`, `applyEditorSuggestion`, `auditionEditorSuggestion`, `EditorPendingAudition`, `editorStatus` all return zero matches — the repo has no test that renders the App composition root. The pure transforms and copy wording are pinned at model level (EditorOverlayModelTest); closing the App-level gap needs a harness disproportionate to one story and applies to the whole editor family (8.3 shipped the same shape untested at App level).

- source_spec: `_bmad-output/implementation-artifacts/8-4-suggest-affordance-persisted-scan-candidates.md`
  summary: `setEditorAnchorFromCursor` (8.3) sets "Bar 1 set at …" unconditionally — a SET AS BAR 1 press whose cursor grips the anchor's own bar line no-ops the transform but still claims a set.
  evidence: Story 8-4 review loop 2 (Verification Gap, verified 2026-11-13 at App.kt:569-574): the same no-op-claims-success truthfulness class loop-2 G2 fixed for APPLY, on the 8.3 sibling whose behavior this story preserved verbatim (behavior-preserving delegation to `setAnchorAt`); pre-dates 8.4. Smallest fix: the same clear-then-claim discipline G2 applied.

- source_spec: `_bmad-output/implementation-artifacts/8-5-owner-cue-point-authoring.md`
  summary: The App-root two-part SAVE orchestration (the cue-write skip rule, the badge-half mutations, the per-part dead-session guards, and the EDITOR_CUE_CLEARED_LINE consumer) runs with no executing verification — the pure composition layer is pinned but never observes App's inputs.
  evidence: Story 8-5 review (Verification Gap, pre-verified 2026-11-13): the skip rule, badge halves and guards live in App.kt (saveEditorCalibration ~L439-500, seeding ~L316-318, cue callbacks ~L628-650); greps across desktopTest/androidInstrumentedTest for `App(`, `saveEditorCalibration`, `EditorUnsavedEditsPrompt`, `saveOwnerCue`/`clearOwnerCue`, `editorOwnerGridPresent`/`editorOwnerCuePresent` return zero non-App references. Demonstrated: inverting the skip rule or breaking the badge-half mutation keeps `:composeApp:desktopTest` green (the composition tests supply gridRan/cueRan directly). The frozen "no App-root test harness" boundary (the 8-4 G2i family defer) sanctions the gap. Fix direction when the ledger is next opened: extract the skip decision and the badge-half inputs as pure model functions with model tests (the editorSaveAdoption/editorCloseRequest precedent), not an App-root harness.

- source_spec: `_bmad-output/implementation-artifacts/8-5-owner-cue-point-authoring.md`
  summary: The close-prompt cue coverage (App.kt feeding `hasUnsavedEdits` into `requestCloseEditor` and the save-or-discard prompt gate) has no executing verification — reverting both feeds to the grid-only `dirty` silently loses a cue-only edit on close/fold/back with the whole suite green.
  evidence: Story 8-5 review loop 2 (Verification Gap, pre-verified 2026-11-13, App.kt:394/1266): the pure `editorCloseRequest` decision is tested with literal booleans, the overlay harness's `onClose` is a recorded callback, and `requestCloseEditor`/`editorPendingClose`/`closeEditorNow`/`EditorUnsavedEditsPrompt` appear only in App.kt — same G2i App-root family as the 8-5 save-orchestration entry above (adjacent, distinct input). Caveat from the same loop: the overlay harness re-implements App's cue callbacks rather than observing them, so the SET/CLEAR press flows are verified through the mirror only. Fix direction: fold into the same pure-extraction effort (a pure close-input model function), not an App-root harness.

- source_spec: `_bmad-output/implementation-artifacts/8-6-preferred-transition-start-in-the-ad-28-scheduler.md`
  summary: ~~Cue provenance (`cueHonored`/`cueNotHonoredReason`/`cueAnchorSourceFrame`) on arm-time PROMPT-REBUILT plans is unverified~~ — **RESOLVED 2026-12-03 — Story 8.7 M6 (`Story 8_7 - cue provenance survives the arm-time prompt rebuild on the persisted row`) drives a cue behind a 4_600_000 playhead (8_000 frames before the 4_608_000 ceiling) through the prompt-rebuild branch and asserts the persisted row keeps `mode == "prompt"`, `cueHonored == false`, `cueNotHonoredReason == "cue-no-viable-envelope"`, `cueAnchorSourceFrame == 1_920_000` and `ownerGridUsed == false`.** Original deferral: the rebuild's `record.copy(...)` preservation (MixerController ~L3322) could be refactored to a fresh construction, silently dropping the cue fields from every prompt-rebuilt cue plan with no test failing.
  evidence: Story 8-6 review loop 2 (Verification Gap, pre-verified 2026-11-13): the planner-level prompt record IS pinned (the sub-floor fixture asserts cue fields on a "prompt" record) but no controller fixture drives a cued plan through the rebuild branch (all five controller cue fixtures arm cleanly; the only rebuild-reaching test carries no cue). Demonstrated: replacing the rebuild's `record.copy` with a fresh `StructureScheduleDecision(...)` persists a prompt row with `cueHonored = null` — indistinguishable from "no cue was evaluated". Loop 1 (BH-3) adjudicated the combination as documented-by-KDoc with a fixture disproportionate; the property is shared with the pre-existing 7.5 provenance fields whose rebuild behavior is equally unpinned. Fix direction: a controller fixture driving a cued plan through the rebuild branch (e.g. `setAudiblePosition` just past the cued S before `requestMixCycle`, or a very late cue producing a sub-cadence envelope) asserting the three fields survive on the persisted row.

## Deferred from: Story 8-7 failure-class regression + cross-target parity (2026-12-04)

- **Auto-mix is suspended for the whole probe duration (F1 branch).** `MixerController.kt:4290-4310` (audition probe branch) + `auditionProbeReArmDeck` (`:507`): when an audition lands on the non-playing/armed deck while the reference plays, the interrupted cycle is NOT re-armed until the probe ends (`:1898` owner stop, `:1124` natural EOS, or a re-load). Consequence: if the probe outlasts the reference deck's own remaining runway, the set simply ends (the reference's EOS has no armed successor). "No dead air" during an audition is therefore conditional on the probe being shorter than the reference's remaining play time; the owner can end it with Stop.
- **The transient audition grid is invisible to plan provenance.** `MixerController.kt:3342` (`armCommittedTransition` reads `ownerGridOf(row)` / the repository Effective Grid). When a playing-deck audition becomes the new reference (M5 path), a later arm computes S/A/E from the row's grid, not the deck's unsaved AD-29 transient, so the scheduled alignment can be on a grid the deck is not actually playing. Timing-only until the owner SAVEs; pre-existing AD-29 transient scope (the audition transient is one generation, never persisted).
- **M6 seeds `ownerCueDoc` through `analysisRepository.saveAnalysis` instead of `OwnerDocumentWriter`.** `MixerControllerTest.kt` M6 fixture: a test-hygiene deviation from the frozen "no owner document written outside the writer" boundary (the writer is exercised by M2/M7 and the writer/regression suites; this fixture needs a cue at a specific stale position). Pre-existing 8-6 seed pattern; no production path bypasses the writer.
- **METER_65 fixture uses the class-signature anchor 1_078_180, not the evidence value 1_077_600.** `sharedCore/src/jvmTest/.../analysis/OwnerFailureClassRegressionTest.kt` header: the evidence sheet's 65 candidate is 580 frames earlier (22.45 s). The fixture deliberately exercises "bar line − 1 beat" (1_094_720 − 16_540); it is disclosed in the header and is not claimed as a measured anchor.
- **Pause / never-ending probe has no recovery other than stop or reload.** `MixerController.kt:1898` (`onStop` probe hook) and `:2111` (`maybeResumeAfterAuditionProbe`): the pending resume fires only on owner Stop of the probe deck, natural EOS, or a re-load. Pausing the probe (Story 3.12 stop-as-pause via `onPlayPause`) leaves the pending flag set and the loop suspended; there is no timeout. A never-ending probe therefore suppresses auto-mix indefinitely until the owner acts.
- **~~The Fold7 half of the parity gate was never executed (no device).~~ RESOLVED 2026-12-04 - the Fold7 was attached and both suites ran.** `:platformAudio:connectedDebugAndroidTest` **50 tests / 0 failed / 7 skipped** and `:composeApp:connectedDebugAndroidTest` **16 / 0 / 0** on `SM-F966B` (Android 17), the shared `EditorOverlayParitySmoke` executing unchanged on ART. Two defects only a device run could expose were fixed on the way: D8 rejects backticked test names containing spaces below DEX 040 (`minSdk 23`), which had made `:composeApp:dexBuilderDebugAndroidTest` fail outright, and Compose's transitive `espresso-core:3.5.0` calls `InputManager.getInstance()` reflectively, removed in Android 17 (now pinned to 3.7.0). Both test/tooling-only. What remained unperformed in the parity record was **only** the owner-visual/audible set (AC-4's listening pass, bound-button disable, fold-mid-edit prompt, real-track canvas readability) - a person, not a device; the owner ran that pass on 2026-12-04 and accepted it, closing the story.
- **F-D (natural-EOS probe resume) is now covered, not deferred.** `MixerControllerTest` `Story 8_7 F-D - a natural end-of-stream on an audition probe resumes the set` drives the fixture's new `deckPush` accepting-sink seam + `SlowEndingDecoder` to reach `isAtEndOfStream` and asserts the resume. Residual fixture note only: the fake render port has no real ring backpressure, so the test uses a paced decoder; the production resume path is the same `requestMixCycle` seam.
