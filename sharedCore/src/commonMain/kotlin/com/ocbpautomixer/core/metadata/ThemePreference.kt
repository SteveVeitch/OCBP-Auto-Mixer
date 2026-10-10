package com.ocbpautomixer.core.metadata

import kotlinx.serialization.Serializable

/**
 * Story 5.9 (AC-2/AC-4): the user's chosen app theme, persisted via [LibraryConfig.themePreference].
 * Defaults to [DARK] (the app's original dark-only appearance) so cold-start and missing-field
 * deserialization both preserve the existing look with zero migration.
 */
@Serializable
enum class ThemePreference {
    /** The original dark DJ control-plane palette. Default. */
    DARK,

    /** A light-background palette for use in bright environments. */
    LIGHT,

    /** Follows the device's dark/light system setting — resolves to [DARK] or [LIGHT] at runtime. */
    AUTO,

    /** IBM Carbon Design System Gray 100 dark theme. */
    CARBON_BLACK,
}
