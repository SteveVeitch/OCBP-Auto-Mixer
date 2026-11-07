---
name: OCBP Auto Mixer
status: final
sources:
  - planning-artifacts/prds/prd-OCBP Auto Mixer-2026-08-13/prd.md
  - planning-artifacts/prds/prd-OCBP Auto Mixer-2026-08-13/addendum.md
  - planning-artifacts/architecture/architecture-OCBP Auto Mixer-2026-08-13/ARCHITECTURE-SPINE.md
updated: 2026-10-31
---

# OCBP Auto Mixer — Experience Spine

## Foundation

Multi-surface, one product: Samsung Galaxy Z Fold7 (deployment) + Windows 11 (dev/test) with functional parity (NFR-1), plus an Android Auto projection. Shared Compose Multiplatform UI (AD-1); folded/unfolded are shared first-class view states on both targets (AD-19). `DESIGN.md` is the visual identity reference; this spine is the experience. Dark-only by default — no light fallback in MVP, theming deferred, but tokens stay named for a future hook. Stakes are personal/hobby; the MVP posture is ease-of-use and control, laid out to DJ-app norms (Serato/Virtual DJ ≈ Pioneer) but our own. Primary context is driving: after startup there should be little need to touch it — the driver must be able to stop the mix, choose another start tune, and let automation take over again.

## Information Architecture

| Surface | Reached from | Purpose |
|---|---|---|
| Mixer — unfolded (two-deck) | App open unfolded / Windows default | Two decks side by side: per-deck vertical EQ, tempo slider + speed-bump + jog, per-deck progress line, master volume + crossfader, mix-window buttons, transport |
| Mixer — folded (single-deck) | Fold7 physical fold + landscape; Windows view-state selector (AD-19) | Glance-and-control: progress, now-playing, BPM lock, vertical EQ, tempo + speed-bump + jog, crossfader on swipe-up recall, play/pause/skip/stop |
| Library browser | Mixer → load Deck 1/2 | Filter by Genre/Artist/Album/Year + include-all, pick a track |
| Android Auto projection | Car media launcher (own icon, like YT Music) | Now-playing (track/artist/time) + progress + play/pause, skip, stop (=pause); "New set" secondary |
| Session restore | Boot with a prior session | Auto-continue the mix where it left off, incl. Android Auto (AD-5) |
| Ingest | First-run/start + Library → folder grant | SAF folder grant (Android) / folder dialog (Windows); index the library |
| First-run/start | Fresh install | Pick the library folder and the first tune |

Navigation rules:

- The library browser exists on unfolded and Windows only. The folded view has NO library browser — picking happens unfolded/desktop.
- Android Auto is a pure projection of the same MixerState, sending the same commands through the same pipeline (AD-17) — no second engine, no drift.
- After startup there is little need to navigate: a prior session auto-continues.

## Voice and Tone

Microcopy. Short, driver-safe, DJ/set language. The product speaks like a booth engineer, not a cheerleader.

| Do | Don't |
|---|---|
| "Deck 1 loaded." | "Let's goooo!" |
| "Mix resumed." | "Session restored successfully!" |
| "Automation holding the EQ." | "The AI is mixing for you!" |
| "You've taken the tempo." | "Manual override activated!" |
| "Pick a track to start the set." | "Choose your adventure!" |
| "This folder was unlinked — tap to re-grant access." | "Permission revoked. Error 403." |
| "Next track in 8 bars." | Emojis, exclamation marks, full sentences in the car |

## Component Patterns

Behavioral. Visual specs live in `DESIGN.md.components`.

| Component | Surface | Behavioral rules |
|---|---|---|
| deck-column | Mixer (both states) | Full-height vertical strip per deck; two on unfolded, one on folded. |
| eq-fader (vertical 3-band) | Mixer | Bidirectional — user or automation moves it; the control always shows true state (AD-3/FR-2.3). Glow = automation driving this band ({components.automation-glow}). A user touch aborts that band's automation; after 3s of no touch, automation re-engages and ramps from the current value (AD-4) — never an instant jump. Drag or tap-to-set (2026-09-01): a tap jumps to the tapped position; a drag continues to move relative to the current value. |
| tempo-slider + speed-bump | Mixer | Auto-locked to the playing deck's BPM. The slider reflects bumped values ({components.tempo-slider}). Tempo slider or speed-bump aborts tempo automation (3s resume); jog never does. Speed-bump: small ± buttons beside the slider ({components.speed-bump}); the slider always reflects the bumped value. |
| jog | Mixer | Phase-only nudge (faster/slower); playback BPM unchanged (AD-4). Suspends that deck's phase automation for 3s, then ramps back. The safety net when auto-mixing drifts. |
| crossfader | Mixer | Visible by default unfolded (FR-2.4). Folded: hidden when idle, swipe-up from bottom recalls it, generous auto-hide after. Never wears an automation glow — automation drives per-deck gain, not the crossfader (AD-21). Drag or tap-to-set (2026-09-01) — same dual-gesture support as eq-fader. |
| progress-line | Mixer + AA | Per-deck, ABOVE the jog ({components.progress-line}); fills left→right, line end = track end (FR-2.2). Mixer-only passive timing projection shows committed audible start/alignment/end in the existing strip; Blend End is not automatically EOF. Estimates are distinguished and stale track/generation markers clear. No extra controls/rows; AA remains standard progress/transport. |
| sync-indicator | Mixer | Serato-style per-deck lock showing current BPM ({components.sync-indicator}); locked = {colors.accent-active}. |
| transport-button | Mixer + AA | Play/pause/skip/stop. Skip = advance-now — engine picks next-best (FR-3.6). On AA, stop = pause (resumable); "New set" is deliberately secondary. **Auto-mix control:** shown only when auto-mix is engaged (2026-10-10). |
| start-stop-button | Mixer (manual mode) | Per-deck start/stop; alternating play ▶ / stop ■ glyph; starts/stops its own deck's transport (FR-2.6). Shown only when auto-mix is **disengaged** (2026-10-10). |
| cue-button | Mixer (manual mode) | Press-and-hold plays from the cue point (track start); release returns to cue and pauses. `\|<` glyph (FR-2.6). Shown only when auto-mix is **disengaged** (2026-10-10). |
| master-volume | Mixer | **User-only: automation never writes master volume (AD-21).** Never wears the automation glow. Bidirectional true-state between surface and user input only. Drag or tap-to-set (2026-09-01) — same dual-gesture support as eq-fader/crossfader. |
| mix-window-button | Mixer | 16-bar default ({components.mix-window-button}); buttons live-adjust upcoming transitions (FR-3.5). **Auto-mix control:** 16/32/64 BAR buttons shown only when auto-mix is engaged (2026-10-10). |
| library-row + filter-chip | Library browser | Filter by Genre/Artist/Album/Year; the include-all chip clears filters. Rows ≥48dp, tap to load to the selected deck. |
| automation-glow | Mixer | Subtle {colors.accent-active} halo on exactly the controls automation currently drives — bidirectional true-state per AD-3. Never decoration. |

## State Patterns

| State | Surface | Treatment |
|---|---|---|
| Cold open, no session | First-run/start | MUST pick the library folder and a first tune — no one-tap "mix everything" (Journey A cold path). |
| Cold open, prior session | Mixer / AA | Auto-continue the mix from the saved MixerState + MixPlan (AD-5), including AA background. |
| Empty library | Library | Ingest prompt: grant a folder to get started. |
| Empty pool / loading | Mixer | Analysis in flight (AD-8): show loading, never commit an unanalyzed track; engine waits for the nearest completing analysis. |
| Analysis pending | Library rows | Per-track pending marker; analysis lands in the background and rows update (AD-8). |
| Dead/revoked URI | Library + Mixer load | Flagged for re-grant, never silently dropped (AD-22). |
| Folder grant dismissed/denied | First-run/start + Ingest | Ingest prompt persists; the set cannot start until a library is granted — no one-tap workaround (Flow A cold). |
| Filter yields nothing | Library browser | Empty results with the active filter shown; include-all is the escape. Analysis pending on under-analyzed rows (AD-8). |
| Pool exhausted / no good match | Mixer | Engine widens tolerance stepwise and picks the least-bad candidate; the current track is never the fallback (AD-7). |
| Underrun silence | Mixer | Silence emitted while the clock keeps advancing; no replan, no hold (AD-13). |
| Paused = stop | Mixer + AA | Stop is pause — always resumable. |
| Held until release | Mixer + AA | Deck warmed/paused until committed audible release S; steady-beat alignment A may be later within the blend. Renderer executes the release target, with the existing Play/resume policy retained (AD-20/28). |
| Mid-transition skip | Mixer + AA | Aborts the current envelope; picker re-picks at the next bar boundary (AD-17). |
| Auto-mix control-mode gating | Mixer | Auto-mix engaged: shared transport cluster + mix-window BAR buttons shown, per-deck START/STOP + CUE hidden. Disengaged: the reverse (2026-10-10, FR-2.6). |
| New set | AA (secondary) | Clears to a fresh set; primary path remains resume. |

## Interaction Primitives

- Tap to act.
- Swipe-up from the bottom of the folded mixer recalls the crossfader.
- Jog: tap (small nudge) or tap-and-hold (repeated correction) — phase-only, never BPM.
- Press-and-hold CUE (2026-10-10): plays from the cue point (track start); release returns to cue and pauses — manual mode only (FR-2.6).
- 3s automation resume: after the last user adjustment to a control, automation re-engages and ramps from the user's current setting (AD-4). Never an instant jump.
- Tap-to-set (2026-09-01): Master Volume, EQ, and the crossfader also support tapping directly to a position, in addition to dragging — tempo is unchanged (still drag/bump-only; still banned below).
- Banned: nothing that fights automation (no gesture steals a control without the 3s hand-back); no drag-to-jump tempo gesture — tempo changes via slider and speed-bump only, always reflected.

## Accessibility Floor

Behavioral. Visual contrast lives in `DESIGN.md.colors`.

- TalkBack: every control labeled with role + state, including automation-engaged (e.g. "Bass EQ, automation engaged").
- Folded view: touch targets ≥48dp — smaller than unfolded but always finger-pressable (FR-2.1).
- Android Auto: glanceable — high-contrast now-playing, large transport targets, minimal controls (safety, hands-free). No library, EQ, or crossfader on the car screen.
- Contrast: ink-primary on surface-base and accent-active on surface-base both meet AA. Text-on-token combos used by components — ink-secondary on surface-raised (track meta), ink-primary on surface-raised (filter chips, transport idle) — must meet the same AA minimum (≥4.5:1); readouts never drop below.
- Focus order follows reading order: Deck 1 → Deck 2 → master → crossfader → transport.

## Inspiration & Anti-patterns

- **Borrowed from Serato / Virtual DJ / Pioneer hardware** (the benchmark, .memlog entry): per-deck vertical EQ channels, CDJ-style tempo slider + speed-bump, bottom crossfader, master output on the right, per-deck progress above the jog. Verified against `mockups/mixer-unfolded.html` — the two-deck layout matches the hardware norm the user benchmarked.
- **Rejected — high-res skinning / glossy chrome:** the MVP control plane is flat tonal layering; no skins, no gradients (DESIGN.md Elevation & Depth).
- **Rejected — light-mode fallback in MVP:** dark-only; theming deferred (DESIGN.md Brand & Style).
- **Rejected — anything that fights automation:** no gesture steals a control without the 3s hand-back; jog is phase-only and never changes BPM (Interaction Primitives).
- **Rejected — a "mix everything" one-tap cold start:** the driver must pick the library and first track (Flow A cold path) — deliberate, not an oversight.

## Composition reference

- `mockups/mixer-unfolded.html` — two-deck unfolded mixer (Fold7 unfolded landscape / Windows default).
- `mockups/mixer-folded.html` — folded single-deck view.
- **Spines win on conflict:** if a mock and a spine disagree, DESIGN.md / EXPERIENCE.md rule.

## Key Flows

> Sources: Flow A → UJ-1, UJ-3, UJ-5 · Flow B → UJ-1, UJ-2, UJ-3 · Flow C → FR-2.1/2.4, UJ-3 · Flow D → UJ-4, FR-3.4/3.5.

### Flow A — Marcus, driving (cold + warm variants)

Cold:

1. Marcus opens the app on the Fold7 (or car screen).
2. No prior session → First-run/start: he must pick the library folder, then a first tune for Deck 1.
3. Automation takes over: beat-match, phrase-align, crossfade, hands-free.
4. Cold climax: the set is running with no further touch.

Warm:

1. Marcus gets in the car; the app has a prior session.
2. The mix auto-continues from the saved state (Session restore), including Android Auto.
3. If he wants another start tune: stop (pause), pick one, play — automation takes over again.

Climax (both): 45 minutes hands-free — no touch, no trainwreck, no jarring edit.

Failures: cold open with analysis still running → loading shown; the first track enters the pool when analysis lands (AD-8). Revoked folder → re-grant flag on Ingest, never silently dropped (AD-22). Mid-transition skip → envelope aborts, re-pick at the next bar (AD-17).

### Flow B — Priya, desktop prep (Windows 11)

1. Priya opens the Windows app — both decks visible (unfolded default).
2. She opens Library, filters by Genre/Artist/Album/Year (+ include-all).
3. Loads Deck 1, sets the tempo (CDJ slider / speed-bump).
4. Automation takes over; she tweaks EQ and watches the glow hand back after 3s.
5. She preps Deck 2: the library + filter carry over (UJ-2); she loads a track — tempo
   auto-locks to Deck 1's BPM; she overrides via slider/speed-bump (slider reflects the
   bump), then nudges the jog to correct a small drift — jog is phase-only, BPM unchanged.
6. She tests both view states (folded/unfolded) without touching the Fold7 (AD-19).
7. Climax: the set saves and resumes in the car.

Failures: filter yields nothing → empty-pool loading / analysis pending. Pool exhausted → engine widens tolerance stepwise and keeps the mix alive (AD-7); the current track is never the fallback. Jog over-correction → phase automation re-engages after 3s and ramps back (AD-4).

### Flow C — Marcus, at a light (folded, one-handed)

1. The Fold7 is folded, landscape single-deck (AD-19).
2. Glance: progress, now-playing, time, BPM lock.
3. Swipe-up from the bottom recalls the crossfader; generous auto-hide returns it.
4. He force-picks or skips a track quickly, one-handed (skip = advance-now).
5. Climax: he looks up before the light turns — back to hands-free.

Failure: crossfader recall feels slow → the auto-hide delay is generous and the recall gesture is identical every time. Skip when the pool is mid-analysis → loading surfaces; the engine waits rather than commit an unanalyzed track (AD-8).

### Flow D — The transition, end to end (Priya observing, Windows / Marcus driving)

1. The incoming intro enters the audible blend gradually at S. Its first steady downbeat
   aligns at A on the playing pattern's phrase/bar boundary, BPM matched (FR-3.4/AD-28).
2. Gain and pattern EQ cover the whole audible S→E window: incoming low → near parity →
   outgoing fades out by the safe Mix-Out/decoded end, with handoff no earlier than the incoming
   steady beat whenever jointly feasible (AD-21/AD-28).
3. When the outgoing deck is silent, a new track is selected for the freed deck and the
   cycle continues (Deck 1 → Deck 2 → Deck 1).
4. Mix window is 16 bars (~22s at 174 BPM) by default; 16/32/64 buttons affect upcoming transitions.
   It is the intended total audible duration including run-up, extending only when the intro
   exceeds it; no extra selected window follows. Earlier full/extended fits precede necessary
   shortening. Existing passive markers show actual committed S/A/E or clearly identified estimates.
5. Climax: the handover completes cleanly — no dead air, no trainwreck, no jarring edit.

Failures: mid-transition skip → envelope aborts, picker re-picks at the next bar boundary
(AD-17). Pool exhausted mid-cycle → AD-7 softens tolerance stepwise; the current track is
never the fallback. Underrun → silence emitted while the clock keeps advancing, no replan
(AD-13).
