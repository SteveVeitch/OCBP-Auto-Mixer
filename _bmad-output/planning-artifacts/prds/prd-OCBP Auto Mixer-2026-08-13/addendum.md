# Addendum — OCBP Auto Mixer

User-contributed depth for downstream documents (architecture, solution design, UX spec, DSP plan).
Not part of the PRD narrative itself.

## DJ mixer control surface (volunteered)

- Controls available: **overall volume**, **bass-only adjustment**, **midrange-only adjustment**, **treble-only adjustment**.
- Benchmark: "standard controls available of a mid to pro level DJ mixer" — i.e. the control
  surface should feel familiar to someone who has used hardware/software DJ mixers (per-deck EQ
  channels, master output, crossfader behavior where applicable).
- **EQ is per-deck**: each deck's channel carries its own bass/mid/treble band. Both the user
  AND the automation can move the EQ; whoever moves it, the control surface must reflect the
  resulting state (bidirectional sync — automation writes are visible on the UI, user writes
  feed back into the automation's state).

## Tempo / sync controls (volunteered)

- BPM matching is **automatic by default** (incoming locked to the playing deck's BPM).
- User overrides:
  - **Tempo slider** in the style of a CDJ.
  - **Speed-bump buttons**: bump tempo up or down by a very small amount; the slider must
    reflect the bumped value.
  - **Jog buttons** (forward/faster and slower): nudge the incoming tune to correct
    misalignment WITHOUT changing the actual playback BPM — the safety net when automatic
    mixing drifts out of sync.

## Mix mechanics (volunteered)

- Incoming tune must be **accurately matched at the BPM level**.
- Incoming tune's **first steady downbeat** reaches an **Alignment Point** on an appropriate
  bar/phrase boundary of the playing pattern. Its **Audible Blend Start** may occur earlier so
  the intro/run-up is heard gradually rather than held entirely silent.
- Volume envelope of a transition:
  1. incoming intro content starts **low and audible as gain rises**
  2. grows to **near parity** with the playing tune
  3. playing tune volume **reduces to fade out**
- Once faded out, the **next tune is selected for the freed deck**.
- **Mix window**: 16 bars (~22s at 174 BPM) as default; **configurable and live-adjustable**
  via 16/32/64-bar buttons for upcoming transitions. This is the intended **total audible blend**,
  including run-up; extend when the intro exceeds it, without adding another full selected window
  afterward. Earlier safe full/extended fits precede necessary shortening, and outgoing safe exit
  remains the ceiling. Impossible outcomes are recorded honestly. *(Owner-approved live correction,
  2026-10-31; `sprint-change-proposal-2026-10-31.md`.)*

## Success criteria (volunteered)

- A **45-minute hands-free session** mixing DnB for roughly an hour with **no trainwreck and no
  jarring edit**.

## Session / automation rules (volunteered)

- App chooses the next tune automatically **unless overridden by the user**.
- Mixes alternate **deck 1 → deck 2 → deck 1**; the freed deck is re-loaded and, at an
  appropriate phrase, a mix returns to it.
- Session **loops through the selected library** and must **not repeat tune selections** unless
  the user overrides.

## Auto-mix engine personality (volunteered)

- Genre: **Electronic/Dance — predominantly Drum & Bass & Jungle** (steady tempo, predictable
  phrase lengths, beat-grid friendly).
- **Key preference for next-track pick**: Camelot Harmonic Wheel (Mixed In Key). Compatible =
  same key, ±1 number in a straight line (same letter), or same number with the letter changed
  (relative major/minor). Preference, not hard rule — fall back to BPM + no-repeat when no
  harmonic candidate fits. Wheel compatibility rules grounded from
  https://mixedinkey.com/harmonic-mixing-guide/ (fetch, 2026-08).
- **BPM stretch tolerance**: DJ standard ≈ ±8–10%.

## Sessions & playback (volunteered)

- Override of auto-DJ pick: **both** — skip-the-pick (engine chooses next-best) and
  force-a-specific-track-now.
- No-repeat rule: no repeats until every track in the filtered pool has played; then the pool
  resets and cycles.
- **Session persistence**: mix session (deck state, queue) survives app kill/restart and
  resumes where it left off — including Android Auto background use.

## YT Music companion (volunteered)

- **Android**: a small YT panel/source inside the Auto Mixer deck area — a "third deck" that
  is YT Music, driven through the accessibility bridge.
- **Windows**: parity + non-blocking only; the PC companion does not fight YT Music in the
  browser; no beat-matching of YT audio anywhere.
- **Handoff**: when a YT track finishes, the auto-DJ starts a proper mixed set from local
  files. Architecture note: YT behaves as a guest-interlude source, not a simultaneous mix
  channel — Android audio focus means only one music source outputs at a time; the local
  engine stands by while YT plays and resumes on handoff.

## Confirmed interpretations (post-journey)

- **Test location confirmed**: Windows 11 = dev/test machine, Fold7 = deployment target,
  identical functionality on both.
- **BPM matching confirmed**: automatic by default, user-overridable (tempo slider + speed-bump
  buttons + jog buttons for phase-only correction).
- **EQ confirmed**: per-deck 3-band, bidirectional user/automation control with UI reflection.

## YouTube Music reality & scope decision

- No public YT Music audio API. Official offline downloads are stored **encrypted** in the YT
  app's private storage — unreadable by third-party apps. Accessibility / browser control gives
  **control + metadata only, never audio**. Audio capture (Android loopback / WASAPI) is
  read-only: can *listen* and detect BPM, but cannot time-stretch, tempo-shift, or fade YT output.
- **MVP scope = Option A**: the full auto-mix engine (beat-match, phrase-align, crossfade,
  tempo/EQ automation) operates on **local files the app decodes** (MP3 + owned audio).
  YouTube Music ships as a **control companion**: accessibility bridge on the Fold7
  (play/pause/skip, read now-playing, queue) and a browser-side companion on Windows.
  Beat-matched mixing of live YT streams is NOT in MVP scope.
- **Android Auto**: Auto Mixer is a proper AA media app (own MediaSession) surfaced as an icon
  in the car's media launcher, like YT Music's own icon — start/stop the auto-mixed set
  hands-free from the car screen. YT Music remains its own separate AA app; the Auto Mixer does
  not bridge it.
