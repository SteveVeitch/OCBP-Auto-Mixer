# Auto-mix run-up investigation — 2026-10-31

## Outcome

Owner confirmed the behavior on **both targets**, requested **audible fading during the incoming intro/run-up**, and selected **extend when needed** for long run-ups while retaining the outgoing safe Mix-Out Point. This investigation found concrete scheduling behavior consistent with unexpectedly short blends, but it did not capture or reproduce the reported audible transition on a device.

No engine, UI, audio port, database or music file was modified. The separate UI review-patch build was still running in the background during this investigation; its APK does not claim to contain this timing change.

## Source trace

Paths are project-relative and refer to the unchanged engine source at baseline `56e64772f812943a9357bfd87994382a0ad8f49e`.

1. **Silent incoming run-up.** `sharedCore/src/jvmAndAndroidMain/kotlin/com/ocbpautomixer/core/core/MixerController.kt:2600–2612` computes incoming `preRollFrames` from its first bar boundary in audible space. At `:2727–2746` incoming gain/EQ phases are shifted by that amount; at `:2751–2765` playback starts at outgoing `startBoundaryFrame − preRollFrames`. Existing ramp semantics hold the zero start gain until its shifted start. The incoming file can therefore advance through the intro while its audible gain remains zero.
2. **Run-up considered after window selection.** `MixerController.kt:2666–2677` calls `StructureAwareTransitionPlanner.decide` with outgoing grid/tempo/runway/structure and selected bars, but no incoming run-up input. `:2692–2705` subsequently checks unavailable pre-roll and replaces the plan with classic crossfade/preRoll0; it does not search an earlier suitable boundary with run-up included.
3. **Latest short phrase can win.** `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/StructureAwareTransitionPlanner.kt:11,52–65` defines a four-bar minimum, iterates phrase boundaries latest-first, and accepts `min(defaultWindow, available)`. The actual envelope can be much shorter than the selected default. `:77–81` also has an explicit emergency 240-frame/5ms floor when the ceiling is already passed or too close; whether that path caused the owner's occurrence is unproven.
4. **Displayed prediction is not the committed structure-aware window.** `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/core/schedule/TransitionPlanner.kt:217–252` calculates a track-start, full-duration MVP preview. It has no incoming run-up or committed Phrase/Mix-Out decision. Its older “not an approximation” documentation predates the controller's structure-aware scheduling path. The existing marker mismatch is also a previously recorded visualization follow-up; it is not introduced by the control relayout.
5. **Timing records exist.** `sharedCore/src/commonMain/kotlin/com/ocbpautomixer/core/mixplan/MixPlan.kt:104–118` records committed start/end, structure mode and incoming run-up. `MixerController.kt:2908–2918` logs selected bars, run-up and per-phase gain/EQ bounds when a live diagnostic log is available.

## Read-only Windows evidence

The configured desktop database is `C:/Users/steve/.ocbp_auto_mixer/ocbp_auto_mixer.db`, resolved from `DesktopDatabaseDriverFactory.kt:22–29` and `DEFAULT_DATABASE_NAME` in `LibraryConfig.kt:9`.

- Opened with SQLite URI **`mode=ro`** and **`PRAGMA query_only=ON`**; no application driver/migration was invoked.
- Database last-modified UTC at observation: **2026-10-31T05:35:40.317303+00:00**.
- 564 MixPlans existed; inspected only the latest 15 rows, selecting `rowid`, `decision_frame` and `serialized_plan`, and emitted a small scheduling summary rather than the full candidate pool, file URIs or library contents.

| Plan row | Playing → incoming track IDs | Mode | Outgoing start/end, seconds | Fade, seconds | Incoming run-up, seconds | Pattern |
| --- | --- | --- | --- | --- | --- | --- |
| 564 | 33 → 102 | mvp | 208.124 → 250.812 | 42.688 | 21.452 | bass-swap |
| 563 | 26 → 33 | phrase | 200.703 → 206.066 | 5.363 | 0.020 | bass-swap |
| 562 | 233 → 26 | phrase | 253.021 → 259.391 | 6.370 | 2.395 | eased-crossfade |
| 553 | 166 → 82 | phrase | 106.574 → 133.289 | 26.715 | 37.962 | bass-swap |

Rows 563/562 used both Phrase and Outro data; row564 did not. These are **recorded scheduled decisions**, not proof that every plan completed audibly: plans can be superseded/interrupted. The record does not include an explicit selected bar count, so no exact selected-bar claim is inferred from these durations. Omitted default serialization fields are not treated as missing/corrupt pattern metadata.

The evidence confirms that the engine records short structure-aware envelopes and long incoming pre-rolls. It does not alone prove which marker or fallback the owner observed, or that Android's latest cache has identical records.

## Availability and limits

No diagnostic log existed at either checked repository path, `build/logs/ocbp-diag.log` or `composeApp/build/logs/ocbp-diag.log`. `DiagLogSink.kt:56–70` confirms the repository-root path for source launches and a working-directory fallback for packaged launches. No APK install, on-device log capture, live audio run or new Gradle test was performed. Android timing/cache validation remains separate from shared source inspection and this Windows database snapshot.

## Captured next intent

`../implementation-artifacts/intent-audible-run-up-mixing-2026-10-31.md` records the owner's decisions for separate BMad engine planning. The approved UI spec was not extended with engine tasks or silently changed.
