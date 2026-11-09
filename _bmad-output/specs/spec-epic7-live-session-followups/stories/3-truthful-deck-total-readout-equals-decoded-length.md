---
title: 'Truthful deck total — readout equals decoded length'
type: 'bugfix'
created: '2026-11-09'
status: 'done'
route: 'oneshot'
review_loop_iteration: 0
context:
  - '{project-root}/_bmad-output/specs/spec-epic7-live-session-followups/SPEC.md'
  - '{project-root}/_bmad-output/specs/spec-epic7-live-session-followups/live-session-evidence-2026-11-08.md'
  - '{project-root}/_bmad-output/specs/spec-epic7-live-session-followups/stories.yaml'
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** The deck's mm:ss total readout is fed `DeckState.totalFrames` from the decoder's metadata at `Deck.load` — desktop MP3 uses a CBR-style estimate (`file.length() × 8 / first-frame-header bitrate`, billing ID3 tag bytes as audio and overestimating VBR) and Android uses `MediaFormat.KEY_DURATION` container duration — so it runs signed-positive with per-track variance against the truthful decoded length (e.g. id 977: 202.2 s decoded shown as 3:32), while the same track's transition band positions are planned against the verified decoded end (7-5's "truthful decoded end" discipline).

**Approach:** Publish the deck's total into `DeckState.totalFrames` from the verified decoded length (`AnalysisResult.decodedTotalFrames` / sidecar `decoded_total_frames`, the same truth `TransitionPlanner.remainingAudibleFrames` already consumes) whenever analysis has it, falling back to the decoder's header estimate only when that column is absent/negative — making the readout, the progress line's line-end semantics, the committed [S,A,E]/[0,D] band-fraction denominators, and the Android Auto duration projection share one truthful total on both targets. No MP3 tag writes, no schema change, no picker/commit-gate change.

</frozen-after-approval>

## Implementation Notes

- **Root cause (contract STEP 1), confirmed from source:** the readout's `DeckState.totalFrames` is adopted once at `Deck.load` from `TrackDecoder.totalFrames()`. Desktop MP3 = CBR-style estimate (`file.length()·8 / first-frame-header bitrate` — bills ID3v2/v1/LAME-Xing bytes as audio and mis-estimates VBR, per `DesktopDecodePort.kt`'s own "never frame-accurate for VBR" comment); desktop WAV = header-accurate `frameLength`; Android = `MediaFormat.KEY_DURATION` container duration. These match the evidence table's signed-positive per-track drift (e.g. id 977 decoding to 202.2 s while the readout says 3:32).
- **Adoption point (contract STEP 2):** the controller's 200 ms transport-sync publish — the single existing readback seam on both targets. A deck with a track loads its analysis row's verified `decodedTotalFrames` when present and > 0; otherwise the header estimate passes through (ENH FR-7-class fallback). Deck-side `Deck.totalFrames` and `TransitionPlanner`'s metadata fallback are untouched. Post-EOS (identity cleared) ticks pass the state's current total through so the readout cannot visibly jump to the header value the instant a track ends.
- **Poll-lane discipline:** repo reads are memoized per deck (`verifiedTotalCache`). Coverage: the load child's `detectAndPersist`, the scan's own detect, and the scan's verify escalation all invalidate eagerly; the engine's commit-gated `MixCycleEngine.awaitAnalysis` detect lane does not — it lands via its post-load lookup, with the bounded 5 s re-check as the named catch-all. A memoized positive value is never re-read (merge-preserving row writes + deterministic re-counts are the invariant). Common-case cost: one sidecar read per (deck, trackId) encounter.
- **Consequence (desired, recorded):** `MediaSessionProjection.durationMs` now reports the truthful length — the car projection shares the same single total (pure projection of the same state; no AD-17 change).
- **No structure change:** DeckState.kt/Command.kt edits are KDoc-only; no schema change, no tag writes, no MixPlan change; `SessionSnapshot` simply stores the now-truthful value and converges after reconnection via the same poll lane.
- **Verification:** red→green (4 new tests: verified-preference RED→GREEN, header-fallback lock, EOS no-regression, no-stale-cache). Standing suites green (`:sharedCore:jvmTest` 802 tests / 0 failures, `:platformAudio:desktopTest`, `:composeApp:desktopTest`) plus `:sharedCore:compileDebugKotlinAndroid`, `:platformAudio:compileDebugKotlinAndroid`, `:composeApp:compileDebugKotlinAndroid`, `:platformAudio:compileDebugAndroidTestKotlin` (ART parity check) — all under the provisioned JDK 17.
- **Full-suite flake evidence (run 1):** story 3.5's `the loop survives at least 3 consecutive natural cycles…` failed on a 5 s wall-clock `waitUntil` inside the 802-test JVM; the test passes 3/3 in isolation on the changed build and the second full-suite run is green (802 / 0). Unrelated to totals semantics — the fixture's rows are all `decodedTotalFrames = null`, so the synced values are byte-identical to pre-change in that test.
- **Post-review-patch verification:** all standing suites + the four Android compile tasks re-ran green after the review patches (final count 803 shared-core tests / 0 failures, including the new bounded-re-check test).

## Review Triage Log

- BlindHunter-1 `removeIf` API-24 vs minSdk-23 (no desugaring declared) — **medium, patched:** replaced with a thread-safe iterator sweep (`ConcurrentHashMap` entry iterators support removal). Could not confirm D8's automatic default-method desugaring without a device/lint run, so the zero-cost safe side was taken.
- BlindHunter-2 cache comment overclaims writer coverage (contradicts `MixCycleEngine.awaitAnalysis`'s detect) — **low, patched:** comment + spec wording rewritten; eager lanes (load child / scan detect / scan verify escalation) named, engine lane named as the re-check catch-all. No code path change (the re-check already converges it).
- BlindHunter-3 invalidation asymmetry: load child invalidates on ALL detect outcomes, scan arm only on `Detected` (null/throw swallowed) — **low, patched:** scan arm now invalidates for all outcomes, mirroring the load child.
- BlindHunter-4 positive cache entries never re-validated; invariant implicit — **low, patched (comment):** the invariant the design rests on (merge preserves the column; same-track re-counts are deterministic) is now stated; a positive-entry re-check would spend DB reads for no observable gain.
- BlindHunter-5 invalidate-vs-put race can defeat an invalidation — **low, patched (comment):** concurrency honesty recorded; the bounded re-check converges the racing entry; no sequencing guard warranted.
- BlindHunter-6 test-coverage gaps vs the spec's claims — **split verdict:** (a) 5 s re-check convergence → **patched**: new test `CAP-3 - a verified length backfilled after the load is adopted via the bounded re-check` (adoption only reachable through the re-check). (b)(c)(d) invalidation-hook adoption timing / repository-failure swallow / memoization read-count → **defer** with evidence: `AnalysisRepository` is a concrete non-open class (no wrapping fake without an interface seam) and hook outcomes are unobservable on a shared fake port whose header and decoded counts agree → `deferred-work.md`.
- BlindHunter-7 EOS test's `Thread.sleep(700)` fragile + no deck-side assertion — **low, patched:** raised to ≥ 6 poll ticks and now asserts `deck.totalFrames == 200_000L` at the end, proving the surviving value is the state pass-through, not a deck-side source.
- BlindHunter-8 KDocs omit the null-identity pass-through arm and `≤ 0` fallback — **low, patched:** `Command.DeckTransportSynced` carries the three-arm published-total contract; `DeckState.totalFrames`' fallback list includes `≤ 0` + cleared-identity retention.
- BlindHunter-9 DeckState KDoc implies the planner consumes the state total — **low, patched:** reworded — the planner reads the same source row (`TransitionPlanner.remainingAudibleFrames`); state and planner agree because of the shared row, not shared state flow.
- BlindHunter-10 adoption latency / failure-recheck asymmetry unrecorded — **low, patched:** latency + transient-failure staleness paragraph added to Implementation Notes.
- **Adoption latency (CAP-3 review):** a verified total becomes visible at the first transport-sync tick (≤ 200 ms) after load or after an invalidating row write; the post-load window briefly shows the reconnecting deck's value the same way the pre-change poll gate did. A transient repository failure caches a null value indistinguishable from "no verified length" until the 5 s re-check (bounded staleness, no error surfaced) — visible in the mm:ss readout and Android Auto duration in that window only.
- **Review patches applied (2026-11-09, Blind Hunter pass):** `removeIf` replaced with a thread-safe iterator sweep (API-23 default-method desugaring risk); scan-arm invalidation aligned with the load child (all outcomes, not just `Detected`); cache-block comment rewritten to honestly name writer coverage (the engine lane's detect converges via the bounded re-check, positive values rest on the merge/deterministic-count invariant, invalidate-vs-lookup race converges); Command/DeckState KDocs now carry the null-identity pass-through arm, the `≤ 0` fallback, and the planner-reads-the-row-not-the-state clarification; the EOS test sleeps ≥ 6 ticks and asserts the deck-side header stays intact; a new test pins the bounded re-check convergence. Deferred: invalidation-hook/read-count/failure-swallow test coverage (needs an `AnalysisRepository` extraction seam) → `deferred-work.md`.
