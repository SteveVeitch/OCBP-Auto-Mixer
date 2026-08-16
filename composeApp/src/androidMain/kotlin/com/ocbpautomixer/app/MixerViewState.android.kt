package com.ocbpautomixer.app

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration

actual val MixerViewStateSelectable: Boolean = false

/**
 * review, Task 1 build spike (2026-08-15): 600dp is Android's own published compact/medium
 * width-class breakpoint — used here as a screen-size heuristic answering "is this the Fold7's
 * small cover screen or its large inner screen", NOT `androidx.window`'s `FoldingFeature` hinge-
 * angle API, which answers a different question (continuous hinge posture, not screen size) and
 * would require a new Gradle dependency this project's minimal-dependency discipline avoids
 * unless strictly needed (see Dev Notes). **This number was empirically confirmed against
 * `ocbp_fold`'s actual measured `screenWidthDp` in both physical postures during Task 7's
 * on-device pass** — see Dev Agent Record for the measured values.
 */
private const val FOLDED_MAX_WIDTH_DP = 600

@Composable
actual fun rememberMixerViewState(userSelection: MixerViewState): MixerViewState {
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val isCompactWidth = configuration.screenWidthDp < FOLDED_MAX_WIDTH_DP
    return if (isLandscape && isCompactWidth) MixerViewState.FOLDED else MixerViewState.UNFOLDED
}
