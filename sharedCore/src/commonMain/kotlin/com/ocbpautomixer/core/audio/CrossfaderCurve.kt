package com.ocbpautomixer.core.audio

import com.ocbpautomixer.core.core.DeckId
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Story 2.18 (AD-2's "mixer/crossfader" render-graph stage, AD-21): the equal-power crossfader
 * gain law, computed ONCE per publish on the control thread rather than per-sample on the render
 * side.
 *
 * Unlike [GainRamp] (which genuinely needs frame-accurate interpolation and is therefore mirrored
 * verbatim in both `DesktopAudioEngine.kt` and `OboeEngine.cpp`), the crossfader position is a
 * live user-facing slider, not a scheduled musical event - it is chunk-constant, not
 * frame-varying. Computing the law here and publishing plain per-deck floats through
 * [RenderSnapshot.crossfaderGains] means both render engines only ever do a trivial
 * stored-float multiply, with the trig math kept in exactly one place.
 *
 * **Direction (matches [DeckId.DECK_1] rendered left / [DeckId.DECK_2] rendered right in
 * `MixerScreen.kt`, and `Crossfader.kt`'s fill-from-the-left visual):** `position = 0f` is fully
 * Deck 1 / silent Deck 2; `position = 1f` is fully Deck 2 / silent Deck 1; `position = 0.5f`
 * (`MixerState.crossfader`'s default) is the equal-power center - both decks at
 * `cos(pi/4) == sin(pi/4) ~= 0.7071` gain, NOT linear 0.5/0.5. Equal-power avoids the
 * perceived-loudness "hole in the middle" a linear pan law produces.
 */
object CrossfaderCurve {
    /** Always returns an entry for both [DeckId.DECK_1] and [DeckId.DECK_2]. [position] is
     *  clamped to `[0f, 1f]` before evaluation - an out-of-range control-side value can never
     *  reach a negative or over-unity gain; a non-finite position (NaN/Inf) fails closed to
     *  identity for both decks (the same "undefined value = no effect" reading as an absent
     *  [RenderSnapshot.crossfaderGains] entry). */
    fun gainsFor(position: Float): Map<DeckId, Float> {
        // `coerceIn` is NaN-transparent (NaN compares false against both bounds), so fail closed
        // on non-finite input BEFORE clamping - review patch, Story 2.18. Identity (1f/1f) is the
        // conservative "no crossfader effect" reading, matching the absent-entry convention.
        if (!position.isFinite()) return mapOf(DeckId.DECK_1 to 1f, DeckId.DECK_2 to 1f)
        val clamped = position.coerceIn(0f, 1f)
        // Snap the exact endpoints so AC-3's "fully silent" deck is bit-exact `0f` rather than
        // `cos(PI/2) ~= 6.1e-17` (asymmetric with `sin(0) == 0` at the other endpoint - review
        // patch, Story 2.18).
        if (clamped <= 0f) return mapOf(DeckId.DECK_1 to 1f, DeckId.DECK_2 to 0f)
        if (clamped >= 1f) return mapOf(DeckId.DECK_1 to 0f, DeckId.DECK_2 to 1f)
        val angle = clamped * (PI / 2.0)
        return mapOf(
            DeckId.DECK_1 to cos(angle).toFloat(),
            DeckId.DECK_2 to sin(angle).toFloat(),
        )
    }
}
