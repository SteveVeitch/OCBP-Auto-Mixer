package com.ocbpautomixer.app

import androidx.compose.runtime.Composable

/**
 * Shared, first-class deck-layout view states (Story 2.6, AD-19): [UNFOLDED] shows both decks
 * side-by-side; [FOLDED] shows a single deck with larger, finger-pressable controls.
 */
enum class MixerViewState {
    UNFOLDED,
    FOLDED,
}

/**
 * Whether this platform offers a manual, user-selectable view-state toggle (AD-19: "Windows both
 * selectable, folded auto-selects landscape"). `false` on Android — the Fold7's trigger is
 * physical (fold + landscape), never a user choice.
 *
 * This is the first `expect`/`actual` seam in this codebase (see [rememberMixerViewState]'s KDoc
 * for why a live Composable signal needs this mechanism rather than the existing port-interface
 * pattern every other platform seam in this project uses).
 */
expect val MixerViewStateSelectable: Boolean

/**
 * Resolves the actual [MixerViewState] to render this recomposition. On Android, derives it from
 * the device's live physical posture (fold + landscape via `LocalConfiguration`), ignoring
 * [userSelection] entirely. On desktop, there is no physical fold — [userSelection] is the sole
 * source of truth, simply passed through.
 *
 * `expect`/`actual` (not a callback-based port interface) because fold/orientation is a live,
 * recomposing signal that must be read fresh on every relevant recomposition (a Configuration
 * change) — every prior platform seam in this project (`LibraryPicker`, `LibraryConfigStore`,
 * `LibraryGrantVerifier`, `LibraryScanner`) is one-shot/callback-driven and constructed once at
 * the composition root, which is a poor fit for a continuously-live signal.
 */
@Composable
expect fun rememberMixerViewState(userSelection: MixerViewState): MixerViewState
