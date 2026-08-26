package com.ocbpautomixer.core.persist

import com.ocbpautomixer.core.core.MixerState
import com.ocbpautomixer.core.mixplan.MixPlan
import kotlinx.serialization.Serializable

/**
 * Story 3.7 (AD-5, AD-12): the versioned session persistence envelope — the single artifact
 * Epic 4's save/restore compiles against. Carries the full engine state plus the epoch
 * re-anchor progress needed to resume at the same musical point after a process kill.
 *
 * **Epoch re-anchor contract (AD-5):** the master frame clock resets on every process start
 * (AD-20), so absolute frame counts are meaningless across kills. Instead, progress is stored
 * as [EpochProgress.timeInCurrentTrackMs] + [EpochProgress.mixTimelinePosition] — a
 * time-in-track offset and an index into [planHistory] — so the restore logic can re-anchor
 * the clock at frame 0 and map the persisted position back onto the fresh timeline.
 *
 * **Frozen schema:** [schemaVersion] is validated on deserialization. An unknown version
 * throws [IllegalArgumentException], preventing silent data corruption across app updates.
 * Epic 4 must compile against this exact schema; any field addition goes through a new version.
 */
@Serializable
data class SessionSnapshot(
    /** Monotonically increasing schema identifier. Frozen at 1 for the initial contract. */
    val schemaVersion: Int = SCHEMA_VERSION,
    /** The live mixer state at snapshot time — deck states, EQ, tempo, crossfader, etc. */
    val mixerState: MixerState = MixerState(),
    /** The most recently committed MixPlan, or null when no mix cycle has run yet. */
    val activePlan: MixPlan? = null,
    /** Historical MixPlan records for the session timeline (AD-6). */
    val planHistory: List<MixPlan> = emptyList(),
    /** Epoch re-anchor progress — the musical position to resume from (AD-5). */
    val epochProgress: EpochProgress = EpochProgress(),
) {
    companion object {
        /** Current schema version — bump and gate on breakage only. */
        const val SCHEMA_VERSION = 1
    }
}

/**
 * Story 3.7 (AD-5): epoch re-anchor progress — the two values that let the restore logic
 * re-map a persisted position onto a fresh timeline without absolute frame counts.
 *
 * @property currentTrackId The track currently playing at snapshot time, or null when paused/stopped.
 * @property timeInCurrentTrackMs Wall-clock milliseconds elapsed in the current track — the restore
 *   logic converts this to a frame offset at 48 kHz (AD-15) to place the clock at the right
 *   musical point.
 * @property mixTimelinePosition Index into [SessionSnapshot.planHistory] — the mix-plan entry
 *   the session was executing when the snapshot was taken.
 */
@Serializable
data class EpochProgress(
    val currentTrackId: Long? = null,
    val timeInCurrentTrackMs: Long = 0L,
    val mixTimelinePosition: Int = 0,
)
