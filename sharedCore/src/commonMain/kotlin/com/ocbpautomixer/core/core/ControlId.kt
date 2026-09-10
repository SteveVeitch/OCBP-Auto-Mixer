package com.ocbpautomixer.core.core

import kotlinx.serialization.Serializable

/**
 * The automatable, per-control set whose "automation-engaged" state [DeckState] tracks (AD-4:
 * "automation owns controls independently, each with its own resume timer"). Deliberately
 * excludes the crossfader (AD-21: "never wears the automation glow" — automation drives the
 * per-deck gain, not the crossfader) and master volume (AD-21: user-only, never automated).
 *
 * [GAIN] (sprint-change-proposal-2026-09-10-gain-fader.md) is the deliberate exception to
 * AD-21's original "no user-facing gain knob": the project owner surfaced the per-deck gain
 * node as a real control that SHOWS the mix-envelope automation and can be taken over with the
 * standard AD-4 user-wins/3s-hand-back tug-of-war. The crossfader stays out for the same
 * AD-21 reason (automation never drives it).
 *
 * Story 2.5 only seeded the enum + the `false`-defaulted flag map on [DeckState] — the actual
 * per-control 3-second-resume-ramp timer/logic (AD-4) is Story 2.7 (EQ)/2.8 (tempo/jog)/2.26
 * (gain)'s job.
 */
@Serializable
enum class ControlId {
    EQ_BASS,
    EQ_MID,
    EQ_TREBLE,
    TEMPO,
    PHASE,
    GAIN,
}
