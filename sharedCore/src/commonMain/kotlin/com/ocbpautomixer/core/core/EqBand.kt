package com.ocbpautomixer.core.core

import kotlinx.serialization.Serializable

/**
 * Identifies one of a deck's three EQ bands (Story 2.7, UX-DR7). Each band maps to exactly one
 * [ControlId] entry — the automation-engaged flag key [DeckState.automationEngaged] tracks per
 * control (AD-4).
 */
@Serializable
enum class EqBand {
    BASS,
    MID,
    TREBLE,
    ;

    val controlId: ControlId
        get() = when (this) {
            BASS -> ControlId.EQ_BASS
            MID -> ControlId.EQ_MID
            TREBLE -> ControlId.EQ_TREBLE
        }
}
