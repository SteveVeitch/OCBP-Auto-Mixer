# Run: CAP-1 spot-check verdicts + routing — 2026-11-10

## Summary

Closed out the 2026-11-10 CAP-1 verdict session's bounded scope: committed the pending
working tree from the leads session, sized and delivered the six-biggest-movers listen sheet
from `cap1-downbeat-audit-all-2026-11-09.txt` (read-only tracks-table lookup), then routed on
the owner's listens. Round 1 was retracted by the owner mid-session (positions not pinned to
the groove's first downbeat); a protocol correction (groove's first complete bar's beat-1,
kick-verified, never an ordinal count from 0:00, never a phrase-boundary wait) produced clean
re-run verdicts. Routing landed on **(b) MIXED: no unwind, keep the rule, file the per-track
classes** — filed to `deferred-work.md` and the listen sheet.

## Agents

### 🔧 build / primary agent (commit + spot-check sizing + verdict routing)
**Tools used:** read (6×), shell (4×), write (4×), edit (5×), grep (1×), skill (write-run-logs).
**Files changed:**
- `_bmad-output/test-artifacts/cap1-spotcheck-listen-sheet-2026-11-10.md` (NEW: the six
  biggest movers with exact 48 kHz conversions; round-1 verdicts section — superseded with
  the full protocol journey — and the re-run verdicts + classification table)
- `_bmad-output/implementation-artifacts/deferred-work.md` (2026-11-10 section: re-run
  verdicts + routing bullet)
- `C:\Users\steve\AppData\Local\Temp\opencode\cap1-spotcheck\db_probe.py`,
  `db_classify.py`, `db_classify2.py` (session-temp scripts, outside the repo)
**Commands run:** `git add -A; git commit` ×2; three read-only `uv run --no-project python`
probes (tracks-table lookup ×1, lattice classification ×2 — all `file:...?mode=ro`, live DB
untouched, no tags opened, no code changed).

#### Actions
- **Step 1 (commit pending tree):** committed `989ee09` — 10 files (5 modified + 5 new),
  exactly the leads session's run-log file list.
- **Step 2 (spot-check sizing):** ranked all 217 MEASURED audit rows by |Δ bars|; top six all
  had resolvable files (10/10 top movers resolved via read-only `tracks` lookup — 989/66/50/157
  held as substitutes); delivered the listen sheet with exact frames→seconds conversions and
  a neutral verdict-mapping section.
- **Protocol corrections (owner-driven, recorded on the sheet):** round-1 retracted ("I was
  checking for the wrong thing"); corrected protocol defined iteratively with the owner —
  target = the steady groove's first complete bar's beat-1 (the bar-start kick; sub/bass
  corroborates, never the reference), NOT an ordinal "5th beat from 0:00", never a phrase-
  boundary wait (phrase-start observations are optional metadata only); file-start check =
  "1" vs pickup only.
- **Round 1 (superseded):** 2 NEW-true / 0 OLD-true / 4 neither — classified against the
  committed lattices (which found 126/231 on exact bar lines, 13 at bar-line−1-beat, 68
  off-phase), but retracted before filing; **nothing was filed to the ledger from round 1**.
- **Read-only DB findings that shaped the classification:** 126/176 live rows are
  BPM_FALLBACK retained-legacy rows (stranded, same class as 114/149/178) — the engine is
  currently playing 176 on the owner-rejected OLD anchor; committed intervals captured for
  all six (13: 16,460; 68: 16,541; 126: 16,445; 166: 16,352; 176: 16,733; 231: 16,446).
- **Re-run classification:** every corrected report lands on its committed lattice within
  0.01–0.07 s except 68 (off-phase 3.485 beats): 166 = the committed anchor (rule confirmed
  correct); 231 = bar +13; 176 = retained-lattice bar +13; 13/126 = bar line − 1 beat
  (meter/fit-phase); 68 = ambiguous, finer pass requested.
- **Routing (step 3):** 0 OLD-true / 1 committed-true / 5 neither → (b) mixed — no unwind,
  keep the rule, file the per-track classes; route (a) unreachable; planner/UI lanes untouched
  (3(c)); no fix story scoped.
- **Step 4:** run log written (this file), left uncommitted per the established flow.

#### Narrative
The session's spine was discipline under an evolving protocol: the owner self-caught a
listening-convention error after round 1, and rather than defend the premature classification,
the classification machinery was kept (it is convention-robust — ±1-bar shifts preserve
bar-phase) while the verdicts and routing were retracted and re-derived. The corrected
protocol converged with the engine's own semantics on 166 (0.01 s agreement), which validates
both the protocol and the rule for at least one track. The decisive routing fact: zero
OLD-true votes across both rounds, making the unwind story unreachable and confirming route
(b) twice — first on retracted data (deferred), now on defensible verdicts (filed). The
biggest analytic win: the meter/fit-phase class (musical "1" = committed bar line − 1 beat)
now has three members (65, 13, 126) with 13's phase stable across two rounds ~20 bars apart —
a constant 1-beat fit-phase displacement, not drift — upgrading it from a one-off to a
recurring detector behavior for the future fix-lane decision.

## Test Results

No tests run this session (docs/analysis only; no production code touched — Gradle battery not
required and not run, consistent with the read-only session constraint).

## Commits

- `989ee09` — docs: CAP-1 lead closeout - owner groove-landing verdicts overturn the 11-08
  '+1 bar' premise; opt-in per-bar groove-scan trace instrument (fixtures green, anchors
  byte-identical) [the leads session's pending tree]
- `c443115` — docs: CAP-1 spot-check re-run verdicts (corrected groove-first-downbeat
  protocol) - routing (b): no unwind, keep the rule; meter/fit-phase class now 3 members,
  which-bar 2, 68 ambiguous

## Notes

- **Open follow-up — 68 Outlaw finer pass: RAN, came back count-derived.** The owner's two
  timestamps (0:44.00 → 1:06.00, 22.00 s = 16 bars at 1.375 s/bar) confirmed the committed
  fit's tempo within ~0.27%, but the owner then self-corrected that the reports were 32-bar
  marks counted from 0:00, not groove-detected downbeats — the ½-beat fit-phase reading was
  withdrawn, 68 stays unresolved. This exposed the degeneracy caveat (5/6 committed lattices
  ≈0-start-aligned → 231/176's round-2 bar-line fits provisional), now filed in the ledger
  along with the staged candidate A/B round (the hardened instrument). Routing (b) unaffected.
- **Owner proposal captured — per-track grid/cue visual editor** (session extension): tap the
  wave → see grid alignment + adjust grid & transition cue point, persisted in the DB. Design
  seeds and storage shape filed as a new deferred-work section ("Deferred from: owner
  proposal — per-track grid/cue visual editor"); full story work deferred to a NEW session per
  the owner (suggested entry: `bmad-product-brief` or `bmad-prd` addendum → Epic 8). The
  candidate A/B round stays parked: the editor supersedes it as the calibration instrument,
  and it retains diagnostic value only for the rule-amendment question.
- **Fix-lane decision items (owner decisions, no stories scoped):** the establishment
  bar-selection question (which-bar: 231, 176 — engine anchored ~13 bars before the audible
  groove start, both directions of the known signed scatter now confirmed) and the
  meter/fit-phase lane (65/13/126 — not expressible as a same-lattice bar-selection change).
- **176 operational:** neither the retained OLD (0:48.92) nor the audit fresh NEW (0:22.43)
  lands the owner's groove start (1:07.05) — re-promotion alone will NOT fix 176; the fresh
  fit is 32 bars early. 126/176 remain BPM_FALLBACK-retained stranded rows (re-promotion +
  re-judge still pending the anchor-rule decision).
- **Protocol record:** the corrected listening protocol (groove's first complete bar's
  beat-1, kick-verified, snare-backbeat sanity checks at ≈+0.34/+1.03 s, bar length ≈+1.38 s,
  no phrase-boundary waits, no ordinal counts) is recorded on the listen sheet and should be
  reused verbatim for any future owner listening passes (68's finer pass included).
- The earlier 65/100/977 dedicated-listen verdicts were picks among exact grid-line candidates
  and do not rest on an ordinal count — they stand unless the owner's ear changes.
- Fold7 legs (Pass A/C/B) remain unrun and untouched this session.
