package com.ocbpautomixer.core.core

/**
 * Story 7.5 (AD-35): the ONE committed-blend timing projection — source-frame Audible Blend
 * Start S / Alignment Point A / Blend End E for a deck's track, produced by the controller from
 * the same committed decision the blend program encodes, converted ONCE at schedule time.
 *
 * This is control-thread DISPLAY data, never mixer state: it travels a side-band StateFlow
 * (`MixerController.blendTimingMarkers`) through App -> MixerScreen -> DeckColumn, never through
 * `MixerState`/`DeckState` (the AD-28 boundary: structure signals never cross the audio-facing
 * snapshot) and never by re-deriving positions in the UI.
 *
 * Markers are keyed by deck + track + program revision + source generation; a consumer must
 * treat a marker whose trackId/track is no longer the deck's now-playing track, or whose
 * revision/generation are stale, as ABSENT (the story's stale-clearing rule).
 *
 * `alignmentSourceFrame` is the **Alignment Point A of the INCOMING track** (its first steady
 * downbeat on an outgoing phrase/bar boundary) — set only on the incoming deck's entry; the
 * outgoing deck's entry carries `null` there (A belongs to the incoming grid).
 *
 * `endSourceFrame` is E, the Blend End — distinct from track end by construction; at identity
 * tempo they can coincide, which is coincidence, not an assumption.
 */
data class BlendTimingMarkers(
    val deckId: DeckId,
    val trackId: Long,
    val programRevision: Long,
    val sourceGeneration: Long,
    /** Audible Blend Start S in the deck's own SOURCE frames. */
    val startSourceFrame: Long,
    /** Alignment Point A in the deck's own SOURCE frames; null when it belongs to the other deck. */
    val alignmentSourceFrame: Long?,
    /** Blend End E in the deck's own SOURCE frames — never auto-assumed equal to track end. */
    val endSourceFrame: Long,
)
