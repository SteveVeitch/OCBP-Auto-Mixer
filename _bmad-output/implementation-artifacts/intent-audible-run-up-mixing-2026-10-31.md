# Intent: Audible run-up within the auto-mix blend

Recorded: 2026-10-31. This is a separate engine/scheduling intent, **not an implementation-ready spec** and not part of the approved mixer-control-layout task.

## Owner report

“The track starts with the discovered phase, but the mix window doesn't appear to take account of the run up. Instead the mix appears to quickly transition at the line, often abruptly.”

## Owner-confirmed behavior

- Observed on **both Windows and Fold7**.
- **Fade during the incoming run-up:** its intro should be audible as part of the blend, not held at zero gain until the grid/phase marker.
- **Extend when needed:** if the incoming run-up is longer than the selected fade length, keep the whole intro audible and avoid completing the handoff before its first steady beat. Start earlier where possible while respecting the outgoing track's safe Mix-Out Point.
- These decisions do not request a new control layout, different tempo-bump units, changed picker scoring or a smaller usable library.

### Confirmed timing interpretation — incremental Edit 1, 2026-10-31

Steve approved the selected window as **total audible blend duration including run-up**, extending only when needed. At120BPM/16bars (32seconds), an8second run-up uses a32second blend; a40second run-up extends to40seconds and can complete at its aligned first steady beat. No extra full selected window or post-beat minimum is added. He selected a **live-mix-only BMad change proposal**, excluding full restart restoration, and **incremental** artifact review. These are proposal decisions, not completed engine implementation.

## Confirmed implementation facts

See `../test-artifacts/mix-run-up-investigation-2026-10-31.md` for source locations and read-only Windows MixPlan evidence.

- Current phase-roll is silent: incoming gain phases are shifted by the incoming first-bar anchor, leaving gain zero before that point.
- Structure-aware scheduling chooses its outgoing window without receiving incoming run-up requirements; a later guard can discard run-up alignment instead of rescheduling earlier.
- Phrase selection can compress a normal selected window to a minimum of four bars even when an earlier boundary could offer more time.
- The displayed mix-start prediction still uses the older MVP planner rather than the actual committed structure-aware decision and incoming run-up.
- Saved Windows plans include fades of 5.363s and 6.370s, and an example with 37.962s run-up against a 26.715s fade.

## Planning boundaries

- Use one shared scheduling/envelope decision on both targets; retain source/audible frame conversion and true downbeat alignment.
- Respect the outgoing Mix-Out Point/decoded end as a hard safety ceiling. Extending a blend must not extend playback into a beatless/broken ending or silently invent extra runway.
- Cover gain **and** pattern-dependent EQ timing during run-up; moving only the graphical marker or changing one fade constant is insufficient.
- Define the audible blend start, incoming first-steady-beat alignment point and blend end explicitly. Reconcile those meanings with AD-28's phrase-start invariant through canonical BMad planning; do not silently reinterpret existing fields or hand-edit the architecture/epics.
- Markers should show the actual committed audible blend and distinguish alignment points if necessary; preserve the approved control surface and existing accessibility/state projection.
- Preserve picker/no-repeat/analysis commit gating, tags, sidecar ownership, render-thread discipline and frame-epoch/session compatibility.
- Keep emergency shortening only for genuine impossible-runway cases, with a recorded reason; do not claim full or extended duration when the ceiling prevents it.

## Next step

Complete the separate UI review-patch/APK checkpoint first, then run the normal BMad planning/approval flow for this engine intent against the resulting baseline. Capture reproducible planned and audible behavior for long/short run-ups, full/limited runway, mix patterns, tempo scaling and restore. No engine code or audio timing has been changed for this intent yet.
