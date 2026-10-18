# Rubric-Walker Review — Architecture Spine (Analysis Enhancements increment, 2026-10-18)

**Reviewer:** rubric-walker (Reviewer Gate) · **Date:** 2026-10-18
**Subject:** `ARCHITECTURE-SPINE.md` working-copy update folding in `prd-OCBP Auto Mixer-2026-10-18` (AD-26/AD-27/AD-28 + capability-map / Deferred / paradigm / conventions / frontmatter changes). AD-1..AD-25 treated as inherited and binding on themselves.

## Verdict: **PASS-WITH-FINDINGS**

The increment is sound where it matters most: it lands the structure lane exactly where AD-10 anticipated it (behind the versioned sidecar interface), keeps derivation pure-core (parity by construction, AD-18/AD-27), keeps the picker and the lock-free boundary untouched (AD-28), and resolves the Deferred row honestly. No new AD weakens an inherited one. The findings below are wording/semantic gaps that could let two downstream units build different things — cheap to fix, none blocks downstream work.

---

## Findings

### 1. (medium) AD-26 — detection-port schema and sidecar contract are conflated, contradicting AD-27's split

**What's wrong.** AD-26 says: *"The detection port's output schema — the versioned sidecar contract (AD-10) — is extended to carry these fields,"* where "these fields" are the Beat Grid, Phrase map, and Outro classification + Mix-Out Point. But AD-27 (added in the same update) splits that identity: the port yields **raw signals only** (beat positions, downbeat/anchor candidates, energy/novelty envelope), and sharedCore **derives** the musical outputs, which are what lands in the sidecar. Under AD-27 the port's output schema and the sidecar schema are no longer the same contract, yet AD-26 still asserts they are and assigns the *derived* fields to the port schema. Two units could each pick a reading: the detection-port owner ships derived phrase maps from native DSP (exactly what AD-27 Prevents), or the sidecar owner waits for port fields that never come.

**Suggested fix.** Rewrite the middle of AD-26's rule as two explicit schema extensions: (a) the **sidecar** schema (AD-9/AD-11, filled by core derivation per AD-27) gains the Beat Grid / Phrase map / Outro + Mix-Out Point fields; (b) the **detection-port** raw-signal schema (AD-10) gains the downbeat candidates / beat positions / coarse envelope the derivation needs. Drop "the versioned sidecar contract" as an appositive for the port schema, or scope it as "AD-10's original identification, now split by AD-27."

### 2. (medium) AD-28 — the Mix Window vs Mix-Out Point conflict has no owner or resolution order

**What's wrong.** AD-28 requires the envelope to complete at/before the outgoing track's Mix-Out Point (FR-6) *and* to run "within the existing live-adjustable Mix Window (16/32/64 bars)." These can conflict: a phrase boundary late in the outgoing track with a 64-bar window selected may not fit before the Mix-Out Point. AD-28 doesn't say whether the start moves earlier (the "earliest-viable-boundary" precedent the 2026-09-01 mix-window note already attributes to AD-7), the envelope truncates/compresses, or the Mix-Out Point yields. PRD FR-6's consequence ("silence at or before the Mix-Out Point") makes the exit a hard ceiling, but the spine never states that, so the scheduler story could implement either side differently from what a later reviewer expects — a genuine two-unit divergence on "when to start / when to exit," the exact thing AD-28 claims to own.

**Suggested fix.** One sentence in AD-28: the Mix-Out Point is a hard ceiling; when the phrase-aligned start + selected Mix Window would overrun it, the start snaps to the latest viable earlier Phrase Boundary (AD-7 earliest-viable-boundary behaviour), and if no earlier boundary fits, the envelope compresses toward the Mix-Out Point. Whatever the chosen order, state it — the divergence prevented is more important than which option wins.

### 3. (medium-low) AD-28 — the absolute MixerState ban collides with the FR-2.2 phrase-marker UI the capability map promises

**What's wrong.** AD-28 bans the enhancement signals from `DeckState`/`MixerState` as UI-facing values, full stop. But the updated Capability→Map FR-2.2 row says phrase markers are "now backed by the Phrase map, AD-26; rendering them is a separate UI story." Under AD-3 (UI is a pure projection of MixerState) and AD-18, that future UI story cannot render phrase markers unless they cross into state somehow. The addendum correctly scopes FR-2.2 rendering out of this increment, so nothing is broken today — but AD-28's wording is categorical and would, read literally, block the very story the capability map points to.

**Suggested fix.** Scope AD-28's ban to the auto-mix consumption path: "not added for the scheduler's benefit / not consumed live by the audio thread; a future UI projection of phrase markers (FR-2.2) is a separate decision that may add a read-only projection." Keeps the lock-free and control-thread guarantees intact.

### 4. (low) NFR-C's architecture-owned budget is neither decided nor deferred by the architecture

**What's wrong.** PRD NFR-C carries `[ASSUMPTION: target is a few seconds per track on the Fold7; exact budget set at architecture.]` and §10 indexes it as the assumption architecture must resolve. The spine update neither sets a per-track analysis budget nor lists it as an open/deferred item. Checklist item 8: a dimension the altitude owns, silently dropped. Lean answer exists — "bounded by whatever keeps AD-8's bounded commit wait viable on the Fold7; exact figure set at the analysis story" — but it should be written down.

**Suggested fix.** Add one clause to AD-26 or a one-line Deferred/open row: per-track analysis wall-clock stays bounded enough that AD-8's commit wait remains viable on the Fold7 (PRD NFR-C / SM-C1); the numeric budget is pinned at the analysis story alongside the AD-10 spike.

### 5. (low) AD-28 — the new scheduling inputs aren't explicitly folded into the MixPlan record

**What's wrong.** AD-28 binds MixPlan (AD-6) but doesn't state that the phrase-aligned start frame and the Mix-Out Point used are recorded in the plan. SM-2 measures phrase-boundary alignment "from Mix Plan records," and AD-6's replayability promise means a replay must reproduce the same schedule. Without an explicit note, a story could commit the timing without recording its inputs — replay diverges silently.

**Suggested fix.** One clause in AD-28: the committed phrase-aligned start and the Mix-Out Point (or its absence/low-confidence fallback) are recorded in the MixPlan per AD-6, so the schedule stays inspectable and replayable.

### 6. (low) PRD open questions 1 and 2 — spine answers one silently and leaves one unmarked

**What's wrong.** PRD §9 Q2 (which Phrase Labels are needed) is effectively answered by AD-26 fixing all five labels in the sidecar contract — good, but unacknowledged. Q1 (how confidence is measured, what threshold falls back) is answered in *shape* by AD-27's confidence model but not in threshold; the threshold rides with the AD-10 spike, which is fine at this altitude, yet nothing says so. A downstream reader hunting "where did the threshold go?" finds only the PRD.

**Suggested fix.** Optional, given hobby scope: a half-sentence in AD-27 — "the confidence metric and threshold are pinned with the AD-10 detector spike" — closes the loop. Skip if you prefer the map/Deferred notes to carry it.

---

## Checklist results (for the record)

| # | Item | Result |
|---|---|---|
| 1 | Fixes the real divergence points below | **Yes** — sidecar shape, native-vs-core heuristics, pending-vs-low-confidence stall, picker scope creep, signal path across the lock-free boundary. Finding 2 is the one missed divergence. |
| 2 | Every Rule enforceable | **Yes**, with the AD-26 schema ambiguity (Finding 1). AD-27's "grid or explicit low-confidence marker, no silent un-gridded track" is directly testable; AD-28's picker-unchanged maps to SM-C2/FR-8. |
| 3 | Deferred lets nothing diverge | **Yes.** Structure row properly marked Resolved with a revisit trail; algorithm pin stays with AD-10's spike. (The removed "Producer pacing re-base" row is legitimate — closed by Story 5-14 per the memlog; not part of this increment's remit but correctly synced.) |
| 4 | Named tech verified-current | **Yes** — no new library bound. The detector pin staying deferred does not leave an unowned divergence: AD-27 fixes the port contract (raw signals) and the derivation home, so the spike chooses an implementation, not a schema. |
| 5 | Ratifies the brownfield codebase | **Yes** — AD-27/AD-28 cite live precedents (`musicalKey`, AD-25 bend math, `BarPhaseMath`/`audiblePositionFrames` space, `Analysis.schedule` sidecar shape as extended by 5-8) and match Epic-5 reality. |
| 6 | Covers the driving PRD | **Yes** — ENH FR-1..8 and NFR-A..E all map to ADs; degradation and picker-unchanged (FR-7/8) are carried into AD-28's rule text, not just the map. Findings 4 and 6 are the residual PRD touchpoints. |
| 7 | No new AD weakens an inherited one | **Yes.** AD-26 reaffirms AD-9/AD-14; AD-27 splits AD-10's port=sidecar identity (an evolution AD-10's "pluggable lane" clause anticipated — but see Finding 1 for the leftover conflation); AD-28 preserves AD-8's commit gating (absence of *new* analysis ≠ unanalyzed), AD-6/AD-7 picker invariants, AD-20 frame-target scheduling, AD-21 envelope ownership. Version-bump staleness re-entering AD-8's bounded wait is intended and coherent. |
| 8 | All owned dimensions decided/deferred/open | **Mostly** — operational envelope unchanged and still owned by AD-24; Finding 4 is the one dropped dimension (analysis budget). |

**Bottom line.** Fix Findings 1 and 2 before the story layer picks this up (both are one-paragraph edits to AD-26/AD-28); Findings 3–6 can ride with the same pass or be left to story-level resolution notes. No hold.
