package com.ocbpautomixer.app.ui.editor

import androidx.compose.runtime.Composable

/**
 * Story 8.1 (review): dismiss the Editor Overlay on the system back affordance while the overlay
 * is open — Android only (the system back gesture/button exists there; without this, back
 * backgrounds/exits the app instead of closing the modal). Desktop has no back affordance, so
 * its actual is a deliberate no-op and the overlay closes only via its own CLOSE control.
 *
 * expect/actual — the same seam pattern as [com.ocbpautomixer.app.MixerViewStateSelectable] —
 * because CMP 1.11.1 does not ship `androidx.compose.ui.backhandler.BackHandler` on either
 * target's compile classpath (verified against the resolved `desktopMainCompileClasspath`).
 */
@Composable
expect fun EditorBackHandler(enabled: Boolean, onBack: () -> Unit)
