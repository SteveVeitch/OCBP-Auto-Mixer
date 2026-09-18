package com.ocbpautomixer.app

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Story 2.30 (AC-1, Task 2): unit coverage for the pure [syncAccuracy] classification behind
 * [DeckColumn]'s sync-indicator accent circle — GREEN/RED/GRAY — extracted specifically so this
 * logic is testable from `composeApp`'s desktop test source set without a Compose harness (the
 * visual rendering itself stays verifiable on-device via the shareable contentDescription).
 */
class SyncAccuracyTest {

    @Test
    fun `both decks resolved and within tolerance reads GREEN`() {
        // Exact match.
        assertEquals(
            SyncAccuracy.GREEN,
            syncAccuracy(ownBpm = 174f, ownTempo = 1.0f, ownAutomationLocked = false, otherBpm = 174f, otherTempo = 1.0f),
        )
        // Exactly at the tolerance boundary (0.5 BPM) still counts as GREEN (<=, not <).
        assertEquals(
            SyncAccuracy.GREEN,
            syncAccuracy(ownBpm = 174f, ownTempo = 1.0f, ownAutomationLocked = false, otherBpm = 174.5f, otherTempo = 1.0f),
        )
    }

    @Test
    fun `both decks resolved but drifting beyond tolerance reads RED`() {
        // Dev Notes' own worked example: deck1 bpm=174/tempo=1.0 -> 174.0; deck2 bpm=174/tempo=1.02
        // -> 177.48 -> a ~3.48 BPM drift, invisible to a raw-bpm-only comparison (both read 174).
        assertEquals(
            SyncAccuracy.RED,
            syncAccuracy(ownBpm = 174f, ownTempo = 1.0f, ownAutomationLocked = false, otherBpm = 174f, otherTempo = 1.02f),
        )
        // Just past the tolerance boundary.
        assertEquals(
            SyncAccuracy.RED,
            syncAccuracy(ownBpm = 174f, ownTempo = 1.0f, ownAutomationLocked = false, otherBpm = 174.51f, otherTempo = 1.0f),
        )
    }

    @Test
    fun `own bpm unresolved reads GRAY regardless of automation lock or the other deck`() {
        assertEquals(
            SyncAccuracy.GRAY,
            syncAccuracy(ownBpm = null, ownTempo = 1.0f, ownAutomationLocked = true, otherBpm = 174f, otherTempo = 1.0f),
        )
        assertEquals(
            SyncAccuracy.GRAY,
            syncAccuracy(ownBpm = null, ownTempo = 1.0f, ownAutomationLocked = false, otherBpm = null, otherTempo = 1.0f),
        )
    }

    @Test
    fun `single-deck fallback - own bpm resolved but the other deck has none`() {
        // GREEN iff this deck's own TEMPO automation-engaged flag is true (the exact pre-2.30
        // color proxy, preserved verbatim as a graceful single-deck degradation).
        assertEquals(
            SyncAccuracy.GREEN,
            syncAccuracy(ownBpm = 174f, ownTempo = 1.0f, ownAutomationLocked = true, otherBpm = null, otherTempo = 1.0f),
        )
        // Not locked and no comparison possible - GRAY, never RED (there is nothing to compare
        // against, so no "inaccurate" claim would be honest).
        assertEquals(
            SyncAccuracy.GRAY,
            syncAccuracy(ownBpm = 174f, ownTempo = 1.0f, ownAutomationLocked = false, otherBpm = null, otherTempo = 1.0f),
        )
    }
}
