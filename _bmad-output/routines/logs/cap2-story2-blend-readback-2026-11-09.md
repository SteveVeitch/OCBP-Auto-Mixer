# Run: CAP-2 blend readback (story 2, spec-epic7-live-session-followups) — 2026-11-09

## Summary
Ran `bmad-build` on story 2 of `_bmad-output/specs/spec-epic7-live-session-followups/stories.yaml` ("Restore per-frame blend automation readback (gain + EQ bands) under programs", CAP-2 widened 2026-11-09). Planned (oneshot route), implemented per-frame controller-side readback in `MixerController.observeBlendProgram`, hardening tests RED→GREEN, review-hardened (Blind Hunter, 15 findings), and closed out a live owner session on the Windows client that exposed and fixed a second real defect (undriven-band hand-back). Two commits; full battery green throughout.

## Agents

### 🔧 build (primary, this session)
**Tools used:** read/grep/glob (≈40×), edit (24×), write (6×), shell/Gradle (≈10×), subagent (3×)
**Files changed:**
- `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt` (the change)
- `sharedCore/src/jvmTest/kotlin/com/ocbpautomixer/core/core/MixerControllerTest.kt` (tests)
- `_bmad-output/specs/spec-epic7-live-session-followups/stories/2-restore-per-frame-blend-automation-readback-under-programs.md` (spec, created + finalized)
- `_bmad-output/implementation-artifacts/deferred-work.md` (2 defers)
- `_bmad-output/test-artifacts/cap2-live-session-win-2026-11-09.log` (archived live console)
**Commands run:** `gradlew :sharedCore:jvmTest` (filtered + full batteries), `:platformAudio:desktopTest`, `:composeApp:desktopTest`, three `compileDebugKotlinAndroid` tasks (provisioned JDK 17), `git add/commit`, `run-windows-client.bat` (owner's live test).

#### Actions
- Step-01/02: resolved the stories.yaml argument → story 2; spec file `stories/2-restore-per-frame-blend-automation-readback-under-programs.md`; deep investigation (2 subagents + direct source reads) mapped the freeze mechanism: under programs the arm-time mirror carries only `phases.first()` per deck (incoming animated, outgoing pinned at its hold) and the program lane publishes nothing for EQ. Route: oneshot (no intent gaps, nothing irreversible, small footprint).
- Implement (red-green): 4 RED tests (convergence timeouts), then `publishBlendProgramReadback(deckId)` + two per-tick calls in `observeBlendProgram`. Mask polarity inversion caught by RED staying red (the mask bit is the USER-TAKEN bit). Fixture fixes: 1 s resume delay + low re-park so FakeClock hand-backs cannot race the takeover window or outlive the program.
- Review (Blind Hunter): 15 findings — 11 patched (AD-4 hand-back lands the mirror as it releases; takeover handlers + readback serialize value+flip under `publishLock`; a latched-CANCELLED deck (seek fence) is skipped while the other deck keeps tracking; KDoc cadence/shape/visibility truth-ups; test hardening: (0,1) flat-hold shape pin, state-predicate waits, all-band flag coverage, stop-mid-blend test, cancelled-deck gate test), 2 deferred (band-flag state-lifecycle policy; mid/treble test breadth), 2 rejected (StateFlow equality dedupe disproves the re-emission cost).
- Review catch — pre-existing arm-tail race: the new stop test failed intermittently (two variants: never-null mirror; null mirror + engaged GAIN flag). Root cause: an interrupt between the arm's activation and its observe entry could be superseded by the resuming arm tail re-publishing mirrors/`GainAutomationResumed` AFTER the revoke's clears. Fenced with two cooperative checkpoints bracketing the arm tail.
- Live session 2 (owner, ~40 min, 14 committed revisions, bass-swap + eased-crossfade): readback verified audibly on real hardware. Exposed live + fixed: `resumeEqAutomation`'s no-curve branch never released the ownership mask for a band the program does not drive (all eased-program EQ takeovers stayed taken; flag re-lit for nothing). Narrowed fix: in-blend undriven bands hand the mask back and keep the flag honest; the out-of-blend re-light convention stays pinned (L961/975/997). Session-ending `NoClassDefFoundError` diagnosed as operational (Gradle class-files replaced under the running JVM), owner closed the app; process rule: no Gradle builds during live client sessions.

#### Narrative
The session turned an owner-observed display freeze into a verified, review-hardened readback lane: the controller now evaluates the committed program's gain and driven-band curves at the render-side observed position every observation tick and publishes through the existing mirror channels, ownership-masked per control and per band. The live owner session then validated the seam audibly (40 min, 14 blends) and paid for itself twice: it exposed the undriven-band hand-back defect (fixed + pinned by a new test) and stress-validated the mask/stop/cancelled-deck gates. Operating discipline learned: no Gradle builds while a live client is testing.

### 🔍 explore subagent 1 (control-side seam map)
**Tools used:** repo search/read
Investigated BlendProgram/DeckBlendProgram (GainPolyline/EqBandCurve/ownedControls), the observation loop, arm-time publishes, ownership flips, hand-back paths, and existing tests. Returned the file:line map the implementation worked from.

### 🔍 explore subagent 2 (UI projection map)
**Tools used:** repo search/read
Mapped GainFader/`gainReadback` (engaged ⇒ mirror evaluated at `positionFrames`), EqFader raw `state.eq` reads, the automation-glow border + "automation engaged" TalkBack clauses, and the 2-26 mirror lane's tests. Confirmed no UI changes would be needed.

### 🌐 general subagent 3 (Blind Hunter review)
**Tools used:** dense source review of both changed files
15 findings, floor stated (N=4), all submitted unranked. Every claim was re-verified against source before verdicting (11 patch / 2 defer / 2 false).

## Test Results
- Final battery (this session end, provisioned JDK 17): ✅ 798 sharedCore + 167 platformAudio + 479 composeApp, **0 failures**; three Android compile tasks green (only pre-existing warnings).
- Iterations during development: RED 4/4 → green cuts through mask-polarity fix, takeover-fixture race fixes, two arm-tail checkpoints, review hardening, and the live-session hand-back fix — every run non-failing before continuing.

## Commits
- `ac2b950` fix(core): restore per-frame blend automation readback (gain + EQ bands) under programs
- `e5b9ec9` fix(core): hand undriven EQ band takeovers back inside committed blends

## Notes
- Deferred (deferred-work.md): stop/EOS/load band-flag-clear policy sweep (the TEMPO-residue family; out-of-blend resume flag convention renegotiation); mid/treble-band readback test breadth (needs a committed-program test seam).
- Operational rule recorded in the spec: never run Gradle compiles while a live client session is testing (the 6:19:04 NoClassDefFoundError on the owner's Stop click was class-files-under-a-running-JVM, not a code defect).
- Story status: `done`. Next stories in the spec: story 3 (CAP-3 truthful deck totals), then story 4 alongside remaining follow-ups.
