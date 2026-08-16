package com.ocbpautomixer.app

import androidx.compose.runtime.Composable

actual val MixerViewStateSelectable: Boolean = true

/**
 * Windows has no physical fold — the "folded" state is 100% a manual choice, so [userSelection]
 * is simply passed through unchanged. "Folded auto-selects landscape" (AD-19) means the folded
 * LAYOUT is always rendered in its single-deck landscape arrangement when selected, not that the
 * OS window itself rotates — there is no window-orientation concept to force on a resizable
 * desktop window.
 */
@Composable
actual fun rememberMixerViewState(userSelection: MixerViewState): MixerViewState = userSelection
