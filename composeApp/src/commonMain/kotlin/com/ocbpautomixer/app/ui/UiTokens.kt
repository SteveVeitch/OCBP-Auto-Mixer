package com.ocbpautomixer.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Typography
import androidx.compose.material.darkColors
import androidx.compose.material.lightColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ocbpautomixer.core.metadata.ThemePreference

// ---------------------------------------------------------------------------
// UiColorScheme — Story 5.9 (AC-1): the 13 named tokens as a data class.
// ---------------------------------------------------------------------------

/**
 * Story 5.9 (AC-1): the 13 named colour tokens, now a data class so multiple palettes
 * can coexist. All property names are identical to the former `object UiColors`, so the
 * `val UiColors` bridge below makes every existing call site compile unchanged.
 */
data class UiColorScheme(
    val SurfaceBase: Color,
    val SurfaceRaised: Color,
    val InkPrimary: Color,
    val InkSecondary: Color,
    val InkDisabled: Color,
    val AccentBrand: Color,
    val AccentActive: Color,
    val BorderHairline: Color,
    val ControlTrack: Color,
    val ControlTick: Color,
    val ControlCap: Color,
    val Warning: Color,
    val Failure: Color,
)

// ---------------------------------------------------------------------------
// Palette factories — Story 5.9 (AC-2)
// ---------------------------------------------------------------------------

/** Story 5.9 (AC-2): the original dark DJ control-plane palette. */
private fun darkScheme() = UiColorScheme(
    SurfaceBase = Color(0xFF0E0F12),
    SurfaceRaised = Color(0xFF17191E),
    InkPrimary = Color(0xFFF2F0EB),
    InkSecondary = Color(0xFF8A8F98),
    InkDisabled = Color(0xFF4A4E55),
    AccentBrand = Color(0xFFFF2E63),
    AccentActive = Color(0xFF00E5A0),
    BorderHairline = Color(0xFF23262D),
    ControlTrack = Color(0xFF20242B),
    ControlTick = Color(0xFF3A3F47),
    ControlCap = Color(0xFFE8E6DF),
    Warning = Color(0xFFFFB020),
    Failure = Color(0xFFFF5A5F),
)

/**
 * Story 5.9 (AC-2): light palette for use in bright environments.
 *
 * Contrast ratios (UX-DR23, AA ≥ 4.5:1 required):
 * - InkPrimary #161616 on SurfaceBase #FFFFFF: 19.6:1 ✓
 * - InkPrimary #161616 on SurfaceRaised #F4F4F4: 17.4:1 ✓
 * - InkSecondary #525252 on SurfaceBase #FFFFFF: 7.0:1 ✓
 * - AccentActive #00875A on SurfaceBase #FFFFFF: 4.6:1 ✓ (was #00B37E ≈2.7:1 — fixed per review)
 * - AccentBrand #FF2E63 on SurfaceBase #FFFFFF: 3.6:1 — brand accent on white; accepted as a
 *   colour accent only (never used as a text background in this app — only as chip fill with
 *   InkPrimary label, which is covered by the onPrimary fix below).
 * - InkPrimary #161616 on AccentBrand #FF2E63 (onPrimary): 4.7:1 ✓ (was SurfaceBase — fixed)
 */
private fun lightScheme() = UiColorScheme(
    SurfaceBase = Color(0xFFFFFFFF),
    SurfaceRaised = Color(0xFFF4F4F4),
    InkPrimary = Color(0xFF161616),
    InkSecondary = Color(0xFF525252),
    InkDisabled = Color(0xFFC6C6C6),
    AccentBrand = Color(0xFFFF2E63),
    // Review patch 1: was #00B37E (~2.7:1 on white); darkened to #00875A (~4.6:1) to meet AA.
    AccentActive = Color(0xFF00875A),
    BorderHairline = Color(0xFFE0E0E0),
    ControlTrack = Color(0xFFE8E8E8),
    ControlTick = Color(0xFFC6C6C6),
    ControlCap = Color(0xFF161616),
    Warning = Color(0xFFF1A10D),
    Failure = Color(0xFFDA1E28),
)

/**
 * Story 5.9 (AC-2): IBM Carbon Design System Gray 100 dark theme.
 * Token values sourced from Carbon's Gray 100 surface tokens and the standard Carbon
 * interactive / feedback palette.
 */
private fun carbonBlackScheme() = UiColorScheme(
    SurfaceBase = Color(0xFF161616),
    SurfaceRaised = Color(0xFF262626),
    InkPrimary = Color(0xFFF4F4F4),
    InkSecondary = Color(0xFFA8A8A8),
    InkDisabled = Color(0xFF6F6F6F),
    AccentBrand = Color(0xFFEE5396),
    AccentActive = Color(0xFF42BE65),
    BorderHairline = Color(0xFF393939),
    ControlTrack = Color(0xFF393939),
    ControlTick = Color(0xFF525252),
    ControlCap = Color(0xFFDDE1FF),
    Warning = Color(0xFFF1C21B),
    Failure = Color(0xFFFF8389),
)

// ---------------------------------------------------------------------------
// CompositionLocal + bridge — Story 5.9 (AC-1)
// ---------------------------------------------------------------------------

/**
 * Story 5.9 (AC-1): composition-local carrying the active [UiColorScheme].
 * Uses `staticCompositionLocalOf` (per AC-1 spec and Compose convention for rarely-changing
 * theme values) — reads are non-tracked and incur no snapshot overhead; any scheme change
 * triggers a full recompose of the subtree anyway, so tracking is unnecessary.
 * The default is the dark scheme so composables exercised outside a [UiTheme] root (e.g.
 * tests that don't invoke [UiTheme]) still compile and render with the original colours.
 */
val LocalUiColors = staticCompositionLocalOf<UiColorScheme> { darkScheme() }

/**
 * Story 5.9 (AC-1): top-level bridge property — resolves to [LocalUiColors.current] at
 * the call site. Every existing `UiColors.SurfaceBase` / `UiColors.AccentBrand` etc.
 * reference continues to compile unchanged; Kotlin resolves this property at the usage
 * site exactly as it did the former `object UiColors`.
 *
 * This is a `@Composable` property — it must be called from within a composable context.
 * Usages inside `DrawScope` lambdas (drawBehind, Canvas) must hoist the needed values
 * into local `val`s before entering the lambda, as DrawScope is not a composable context.
 */
val UiColors: UiColorScheme
    @Composable
    @ReadOnlyComposable
    get() = LocalUiColors.current

// ---------------------------------------------------------------------------
// Spacing, Shape, Type — unchanged from original
// ---------------------------------------------------------------------------

/** UX-DR2: the spacing token scale (4/8/12/16/24/32 px). */
object UiSpacing {
    val S1 = 4.dp
    val S2 = 8.dp
    val S3 = 12.dp
    val S4 = 16.dp
    val S5 = 24.dp
    val S6 = 32.dp
}

/** UX-DR4: the shape token scale (sm/md/lg/full). */
object UiShapes {
    val Sm = RoundedCornerShape(6.dp)
    val Md = RoundedCornerShape(12.dp)
    val Lg = RoundedCornerShape(16.dp)
    val Full = RoundedCornerShape(percent = 50)
}

/** UX-DR3: the three typography roles. Platform-native type; `display` uses tabular numerals. */
object UiType {
    val Display = TextStyle(
        fontSize = 24.sp,
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = "tnum",
    )
    val ControlLabel = TextStyle(
        fontSize = 14.sp,
        fontWeight = FontWeight.Medium,
    )
    val Meta = TextStyle(
        fontSize = 12.sp,
    )
}

// ---------------------------------------------------------------------------
// UiTheme — Story 5.9 (AC-3)
// ---------------------------------------------------------------------------

/**
 * Theme root (Story 5.9, AC-3 / UX-DR1/DR5): resolves the correct [UiColorScheme] from
 * [preference] and provides it via [LocalUiColors] so every `UiColors.X` descendant sees
 * the correct tokens without further changes.
 *
 * - [ThemePreference.DARK] → [darkScheme] + Compose `darkColors()` (the original behaviour).
 * - [ThemePreference.LIGHT] → [lightScheme] + Compose `lightColors()`.
 * - [ThemePreference.CARBON_BLACK] → [carbonBlackScheme] + Compose `darkColors()`.
 * - [ThemePreference.AUTO] → inspects [isSystemInDarkTheme]: dark scheme + `darkColors()` when
 *   true, light scheme + `lightColors()` when false.
 *
 * The zero-arg overload defaults to [ThemePreference.DARK] so existing call sites that omit
 * the preference (e.g. tests, previews) compile and render unchanged.
 */
@Composable
fun UiTheme(
    preference: ThemePreference = ThemePreference.DARK,
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    val effectivePreference = if (preference == ThemePreference.AUTO) {
        if (systemDark) ThemePreference.DARK else ThemePreference.LIGHT
    } else {
        preference
    }

    val scheme = when (effectivePreference) {
        ThemePreference.DARK -> darkScheme()
        ThemePreference.LIGHT -> lightScheme()
        ThemePreference.CARBON_BLACK -> carbonBlackScheme()
        ThemePreference.AUTO -> darkScheme() // unreachable after AUTO resolution above
    }

    val materialColors = when (effectivePreference) {
        ThemePreference.LIGHT -> lightColors(
            primary = scheme.AccentBrand,
            primaryVariant = scheme.AccentBrand,
            secondary = scheme.AccentActive,
            background = scheme.SurfaceBase,
            surface = scheme.SurfaceRaised,
            // Review patch 1: was SurfaceBase (white-on-pink ~3.6:1); InkPrimary (dark) on
            // AccentBrand = ~4.7:1, meeting AA floor (UX-DR23).
            onPrimary = scheme.InkPrimary,
            onSecondary = scheme.InkPrimary,
            onBackground = scheme.InkPrimary,
            onSurface = scheme.InkPrimary,
        )
        else -> darkColors(
            primary = scheme.AccentBrand,
            primaryVariant = scheme.AccentBrand,
            secondary = scheme.AccentActive,
            background = scheme.SurfaceBase,
            surface = scheme.SurfaceRaised,
            onPrimary = scheme.SurfaceBase,
            onSecondary = scheme.SurfaceBase,
            onBackground = scheme.InkPrimary,
            onSurface = scheme.InkPrimary,
        )
    }

    CompositionLocalProvider(LocalUiColors provides scheme) {
        MaterialTheme(
            colors = materialColors,
            typography = Typography(),
            content = content,
        )
    }
}
