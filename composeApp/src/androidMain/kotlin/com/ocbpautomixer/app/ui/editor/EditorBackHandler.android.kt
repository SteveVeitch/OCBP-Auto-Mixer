package com.ocbpautomixer.app.ui.editor

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable

/**
 * Android actual (Story 8.1 review): the system back gesture/button dismisses the open Editor
 * Overlay through `androidx.activity`'s back handling instead of backgrounding the app. The
 * call-site is enabled only while an editor request exists (see the common expect's KDoc).
 */
@Composable
actual fun EditorBackHandler(enabled: Boolean, onBack: () -> Unit) {
    BackHandler(enabled = enabled, onBack = onBack)
}
