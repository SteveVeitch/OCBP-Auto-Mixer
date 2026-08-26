package com.ocbpautomixer.core.core

import kotlinx.serialization.Serializable

/**
 * The automatable, per-control set whose "automation-engaged" state [DeckState] tracks (AD-4:
 * "automation owns controls independently, each with its own resume timer"). Deliberately
 * excludes the crossfader (AD-21: "never wears the automation glow" — automation drives the
 * per-deck gain, not the crossfader), master volume (AD-21: user-only, never automated), and the
 * per-deck gain node itself (AD-21: automation always owns it once Epic 3 exists — there is no
 * user/automation tug-of-war on it to flag).
 *
 * This story only seeds the enum + the `false`-defaulted flag map on [DeckState] — the actual
 * per-control 3-second-resume-ramp timer/logic (AD-4) is Story 2.7 (EQ)/2.8 (tempo/jog)'s job.
 */
@Serializable
enum class ControlId {
    EQ_BASS,
    EQ_MID,
    EQ_TREBLE,
    TEMPO,
    PHASE,
}
