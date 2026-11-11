package com.ocbpautomixer.app.ui.editor

import androidx.compose.runtime.Composable

/**
 * Desktop actual (Story 8.1 review): a deliberate no-op — Windows has no system back
 * affordance, so the overlay closes only via its own CLOSE control (the common expect's KDoc).
 */
@Composable
actual fun EditorBackHandler(enabled: Boolean, onBack: () -> Unit) {
    // No desktop back affordance to intercept.
}
