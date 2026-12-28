// SPDX-FileCopyrightText: Copyright 2026 CapyPS5 Project
// SPDX-License-Identifier: GPL-2.0-only

package com.hcode91.duskfern.ui.theme

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.hcode91.duskfern.R

/** The launcher's colours: the plum sky after sunset, fern green, and the light the ferns hold. */
object Dusk {
    val Background = Color(0xFF171027)
    val Surface = Color(0xFF211834)
    val SurfaceHigh = Color(0xFF31254A)
    val Outline = Color(0x2EF4EFFA)
    val Accent = Color(0xFF4FA886)
    val AccentSoft = Color(0x334FA886)
    /** Marks what is selected; use [OnLight] for text on it. */
    val Light = Color(0xFFF3B566)
    val OnLight = Color(0xFF2A1520)
    val TextPrimary = Color(0xFFF4EFFA)
    val TextSecondary = Color(0xFFBDB1CF)
    val TextMuted = Color(0xFF8D80A3)
    val Good = Color(0xFF4ADE80)
    val Warn = Color(0xFFFACC15)
    val Bad = Color(0xFFF98B8B)
    val Scrim = Color(0xCC120C20)
    val Sky = Brush.verticalGradient(
        0f to Color(0xFF130E22), 0.55f to Color(0xFF321E4A), 0.82f to Color(0xFF713553), 1f to Color(0xFFC4654D),
    )
}

private val DarkColorScheme = darkColorScheme(
    primary = Dusk.Accent,
    onPrimary = Color.White,
    secondary = Dusk.Accent,
    background = Dusk.Background,
    onBackground = Dusk.TextPrimary,
    surface = Dusk.Surface,
    onSurface = Dusk.TextPrimary,
    surfaceVariant = Dusk.SurfaceHigh,
    onSurfaceVariant = Dusk.TextSecondary,
    surfaceContainerHigh = Dusk.SurfaceHigh,
    outline = Dusk.Outline,
    error = Dusk.Bad,
)

private val AlegreyaSans = FontFamily(
    Font(R.font.alegreya_sans_light, FontWeight.Light),
    Font(R.font.alegreya_sans_regular, FontWeight.Normal),
    Font(R.font.alegreya_sans_medium, FontWeight.Medium),
    Font(R.font.alegreya_sans_bold, FontWeight.Bold),
)

/** Alegreya Sans reads small and has old-style figures; menus want full-height numbers. */
private fun style(size: Int, weight: FontWeight) =
    TextStyle(fontFamily = AlegreyaSans, fontSize = size.sp, fontWeight = weight, fontFeatureSettings = "lnum")

private val DuskfernTypography = Typography(
    displaySmall = style(34, FontWeight.Light),
    headlineSmall = style(28, FontWeight.Light),
    titleLarge = style(22, FontWeight.Medium),
    titleMedium = style(17, FontWeight.Medium),
    titleSmall = style(16, FontWeight.Medium),
    bodyLarge = style(17, FontWeight.Normal),
    bodyMedium = style(15, FontWeight.Normal),
    bodySmall = style(13, FontWeight.Normal),
    labelLarge = style(15, FontWeight.Medium),
    labelMedium = style(13, FontWeight.Medium),
    labelSmall = style(12, FontWeight.Medium),
)

@Composable
fun DuskfernTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = DarkColorScheme, typography = DuskfernTypography) {
        // Screens draw their own backgrounds instead of using Surface, so set the text color here.
        CompositionLocalProvider(LocalContentColor provides Dusk.TextPrimary, content = content)
    }
}
