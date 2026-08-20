---
title: Sprint Change Proposal — Epic 3 Kickoff Reframe
status: approved
created: 2026-08-17
approved: 2026-08-17
owner: Steve
facilitator: Amelia (Dev) / opencode
---

# Sprint Change Proposal — Epic 3 Kickoff Reframe

## Section 1: Issue Summary

The Epic 2 retrospective (`epic-2-retro-2026-08-16.md`) found, via a significant-discovery review, that
Epic 3's stories (3.1-3.4 in particular) assumed machinery that did not yet exist in the codebase. It
locked in a 7-gap readiness prep phase (Stories 2-10 through 2-16, "Prep A-G") to close those gaps
before Story 3.1 starts, and recorded two explicit gating commitments for Epic 3 kickoff:

1. Action item #5: "Reframe Epic 3 stories 3.1 (BPM source), 3.2 (AD-20 frame targets), 3.3
   (no-repeat/pool + commit-gating), 3.4 (gain node + envelope) to build on prep foundations."
2. Action item #2: "androidTest/Robolectric decision — revisit at Epic 3 kickoff given continuous
   unattended operation on the zero-automated-coverage Oboe/JNI backbone."

By 2026-08-17 all 7 prep stories were `done`, but neither gating item had been executed — `epics.md`
had not been touched since before the retro (2026-08-15), and the androidTest/Robolectric decision was
still open. This session (`bmad-correct-course`) closes both.

Rather than relying solely on the retro's summary, this session re-verified the actual current
codebase (all 7 prep story files in full, plus direct reads of `DesktopAudioEngine.kt`, `OboeEngine.cpp`,
`Deck.kt`, `DeckState.kt`, `AnalysisRepository.kt`, `LibraryRepository.kt`) and found the reframe needs
to be more specific than the retro anticipated: two concrete, previously-unassigned gaps exist that no
Epic 3 story currently owns —

- **SoundTouch (Story 2.15) is confirmed wired nowhere** in the live audio path (zero references in
  `Deck.kt`/`DesktopAudioEngine.kt`/`OboeEngine.cpp`) — moving the tempo slider today has no audible
  effect. FR-3.4 ("BPM exactly matched") requires this integration and nothing in Epic 3 as originally
  scoped assigns it.
- **The per-deck gain node Story 3.4 assumed exists** is confirmed to be a literal no-op passthrough
  (`applyGainPassthrough`, unused parameters) in both engines today.

A third, adjacent finding surfaced (Story 2.7's 3-band EQ state/automation is fully wired but no code
anywhere filters audio) — logged as a deferred-work item, not folded into this change, since no FR/AC
currently owns it and the PRD's hands-free success criteria does not obviously require it.

## Section 2: Impact Analysis

**Epic Impact:** Epic 3 remains fully completable as planned — same 7 stories (3.1-3.7), same FR
coverage (FR-3.1-3.6, FR-4.1), no resequencing, no MVP scope change. Four of the seven stories (3.1,
3.2, 3.3, 3.4) get sharper, more concrete acceptance criteria naming the exact classes/methods the
completed prep stories built. One new story (2-17, extending Epic 2's prep phase, not renumbering
Epic 3) is added ahead of 3.1.

**Story Impact:**
- Story 3.1 (picker) — reframed to name `LibraryRepository.list`, `NoRepeatPoolRepository`,
  `Deck.canLoad`, `AnalysisRepository.loadAnalysis`, `DeckState.bpm`, `MixPlan`/`MixPlanRepository`.
- Story 3.2 (beat grid/scheduling) — reframed to make explicit that it is the first builder of the
  frame-position target scheduling/publish mechanism, consuming `AudioEnginePort.audiblePositionFrames`
  (Story 2.13's primitive), not `Deck.positionFrames`.
- Story 3.3 (MixPlan/commit-gating) — reframed to define "commit" as calling Story 2.12's bounded
  `Deck.load()`, and what happens when that bounded load fails/times out during a real commit.
- Story 3.4 (transitions/envelope) — reframed to assign SoundTouch render-graph integration and real
  per-deck gain-ramp math (replacing the confirmed no-op `applyGainPassthrough`).
- Story 2.17 (NEW, Prep H) — Android instrumented audio regression harness, ahead of 3.1.
- Stories 3.5, 3.6, 3.7 — unaffected, no changes.

**Artifact Conflicts:**
- PRD: none — the reframe closes a gap in *how* FR-3.4 gets satisfied, it doesn't change any FR/NFR.
- Architecture: none — AD-16 (SoundTouch) and AD-21 (per-deck gain node) already assign this
  correctly; the reframe makes the story text match the ADs, it doesn't change any AD.
- UX: none.
- `epics.md`: Stories 3.1-3.4 acceptance criteria updated (additive — no existing AC removed).
- `sprint-status.yaml`: new story entry (2-17) added under Epic 2; action items #2, #4, #5 closed out.
- `deferred-work.md`: one new entry (EQ audio filtering never implemented).

**Technical Impact:** None yet — this session is documentation-only (no code changes). The technical
impact lands when Stories 2.17 and 3.1-3.4 are implemented against this sharper spec.

## Section 3: Recommended Approach

**Selected: Option 1 — Direct Adjustment.** Modify the four existing stories' acceptance criteria and
add one new story, fully within the current epic structure. No rollback needed (nothing built against
the stale story text yet — Epic 3 has zero code). No MVP/PRD review needed (scope is unchanged, only
grounded more precisely).

**Rationale:** The retro already did the strategic-level analysis and named the owners and shape (Prep
A-G, the 7-gap table, the reframe commitment). This session executes that already-approved decision,
sharpened by verified current-code evidence rather than the retro's forward-looking prediction. Effort:
Medium (documentation only). Risk: Low.

## Section 4: Detailed Change Proposals

All five proposals below were presented individually and approved as drafted by Steve on 2026-08-17.

### New Story: 2-17 — Android instrumented audio regression harness (Prep H)

Extends Epic 2's prep phase (keeps `epic-2` `in-progress` until this closes) rather than renumbering
Epic 3.

> As a developer, I want a minimal instrumented-test harness that runs real assertions against the
> Oboe/JNI native audio path on-device, so that Epic 3's continuous, unattended auto-DJ loop is not the
> first thing to run on a completely unverified native backbone.
>
> **AC1** — A new `androidTest` (connectedAndroidTest) source set exists in `platformAudio` with the
> Gradle wiring needed to run against a connected device/emulator (`ocbp_fold`).
> **AC2** — At least these run as real automated on-device tests: `OboeAudioEngine` start/stop doesn't
> crash; pushing decoded frames for both decks and reading back `underrunCount()`/
> `audiblePositionFrames(deckId)` matches Story 2.10/2.13's documented contract (no cross-deck leakage,
> pause freezes position, clear resets to 0).
> **AC3** — Documented explicitly as a starting point, not comprehensive coverage — Robolectric
> coverage of Android-Kotlin-only classes (`AndroidLibraryPicker`, `AndroidTagExtractor`/`Writer`,
> `AndroidDecodePort`, `AndroidLibraryGrantVerifier`) stays out of scope/deferred.
> **AC4** — Full existing 7-target regression stays green; `connectedAndroidTest` is additive.

**Justification:** Robolectric shadows the Android framework on the JVM but never loads the real
`.so`/JNI path — it cannot exercise the actual named risk. Instrumented tests on `ocbp_fold` are the
only mechanism that can. Scoped to the two riskiest primitives Prep A/D just built.

### Story 3.1 — Harmonic + BPM picker

OLD: "Given the candidate pool (library rows meeting the active filters, minus no-repeat exclusions,
minus non-decodable-on-this-target tracks)..." — did not name which classes build this.

NEW (additive clauses):
> **Given** the candidate pool assembled from `LibraryRepository.list(activeFilter)`, **When** the
> picker builds it, **Then** it excludes tracks in `NoRepeatPoolRepository.excludedTrackIds(sessionId)`
> (calling `purgeExpired` first), tracks failing `Deck.canLoad()` (AD-23's pool predicate), and the
> currently playing track.
> **And** each candidate's BPM/Camelot key are read via `AnalysisRepository.loadAnalysis(trackId)` (one
> call per candidate — no bulk query exists at NFR-3's hundreds-of-files scale, none is needed); a
> candidate with no analysis yet is scored last-resort only (AD-8 — commit-time bounded-wait is Story
> 3.3's job).
> **And** the playing track's reference BPM comes from `DeckState.bpm` (Story 2.11) — never re-derived.
> **And** `musicalKey` is read directly from `AnalysisRepository`, never added to `DeckState`/
> `MixerState`.
> **And** the winning pick and all scoring inputs populate a `MixPlan` (Story 2.14's data class)
> persisted via `MixPlanRepository.recordPlan()`.

**Justification:** Names the concrete repositories Prep B/C/E built; closes Story 2.11's explicitly
left-open question on where key comes from.

### Story 3.2 — Beat grid + bar/phase scheduling

NEW (additive clause):
> **And** the engine builds the frame-position target scheduling/publish mechanism (committing a
> target frame, event-driven publish on state-change/schedule-slot-close, never polling) **for the
> first time in this story**, consuming `AudioEnginePort.audiblePositionFrames(deckId)` (Story 2.13's
> true per-deck render-side position) — never `Deck.positionFrames` (the decode-ahead proxy, which
> stays the unrelated progress-line UI's data source).

**Justification:** Story 2.13's own Dev Notes explicitly defer this mechanism to 3.2. The original text
implied it already existed; it doesn't.

### Story 3.3 — MixPlan + commit gating + survival

NEW (additive clause):
> **And** "commit" means calling `Deck.load()` (Story 2.12's bounded, generation-guarded
> implementation) on the freed deck — a load timeout/failure is treated as candidate failure, not a
> hang: the engine falls through to the next-best candidate (AD-7), recording the failed attempt in the
> `MixPlan`.
> **And** every commit is recorded via `MixPlanRepository.recordPlan()`; `PoolStateRepository` carries
> the `exhausted` flag this story sets (both Story 2.14).

**Justification:** Story 2.12 built the bounded-load mechanism but left the caller-side policy for a
real commit-time failure unanswered.

### Story 3.4 — Transition scheduling + volume envelope

NEW (additive clauses):
> **And** the incoming deck's playback is tempo-shifted to the playing deck's BPM via the SoundTouch
> bridge (Story 2.15's validated JNI bridge) wired into the live per-deck render path **for the first
> time** — it is a standalone, unwired proof-of-concept today; "BPM exactly matched" (UJ-4) requires
> this.
> **And** the volume envelope replaces the literal no-op `applyGainPassthrough` (both engines, seeded
> empty by Story 2.1 specifically for this story) with real per-deck gain-ramp math.

**Justification:** Two confirmed gaps, neither previously assigned anywhere in Epic 3. Without the
first, Epic 3 would ship phrase-aligned crossfades between tracks silently drifting out of tempo sync.

### Deferred-work entry: EQ audio filtering never implemented

Logged to `deferred-work.md` rather than assigned to a story — no FR/AC currently owns it and the
PRD's hands-free success criteria doesn't obviously require it.

## Section 5: Implementation Handoff

**Scope classification:** Moderate — backlog reorganization (new story + 4 AC rewrites), executed
directly in this session rather than escalated, since the retro already completed the strategic-level
analysis and named the owners/shape.

**Artifacts modified this session:** `epics.md` (Stories 3.1-3.4 ACs), `sprint-status.yaml` (new 2-17
entry; action items #2/#4/#5 closed), `deferred-work.md` (new EQ entry), this proposal document.

**Handoff:** Developer agent (Amelia/opencode) — proceed to `bmad-create-story` for 2-17, then execute
it before Story 3.1. Epic 3 Story 3.1 may then be created via `bmad-create-story` against the reframed
epics.md text.

**Success criteria:** `epics.md` Stories 3.1-3.4 read against the actual current codebase with no
false assumptions; Story 2.17 exists as a registered backlog item; sprint-status.yaml action items
#2/#4/#5 show closed with evidence.
