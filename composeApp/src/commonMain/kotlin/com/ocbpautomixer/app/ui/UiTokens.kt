package com.ocbpautomixer.app.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Typography
import androidx.compose.material.darkColors
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** UX-DR1: the named color token system. Screens reference these names, never raw hex. Dark-only. */
object UiColors {
    val SurfaceBase = Color(0xFF0E0F12)
    val SurfaceRaised = Color(0xFF17191E)
    val InkPrimary = Color(0xFFF2F0EB)
    val InkSecondary = Color(0xFF8A8F98)
    val InkDisabled = Color(0xFF4A4E55)
    val AccentBrand = Color(0xFFFF2E63)
    val AccentActive = Color(0xFF00E5A0)
    val BorderHairline = Color(0xFF23262D)
    val ControlTrack = Color(0xFF20242B)
    val ControlTick = Color(0xFF3A3F47)
    val ControlCap = Color(0xFFE8E6DF)
    val Warning = Color(0xFFFFB020)
    val Failure = Color(0xFFFF5A5F)
}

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

/**
 * Dark-only theme root (UX-DR1/DR5): maps the token system into MaterialTheme so every screen
 * references token names while Material components stay coherent. No light fallback in MVP.
 */
@Composable
fun UiTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colors = darkColors(
            primary = UiColors.AccentBrand,
            primaryVariant = UiColors.AccentBrand,
            secondary = UiColors.AccentActive,
            background = UiColors.SurfaceBase,
            surface = UiColors.SurfaceRaised,
            onPrimary = UiColors.SurfaceBase,
            onSecondary = UiColors.SurfaceBase,
            onBackground = UiColors.InkPrimary,
            onSurface = UiColors.InkPrimary,
        ),
        typography = Typography(),
        content = content,
    )
}
