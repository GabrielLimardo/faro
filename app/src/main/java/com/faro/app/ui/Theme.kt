package com.faro.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object FaroColors {
    val Bg = Color(0xFF0B0B14)
    val Surface = Color(0xFF15152A)
    val SurfaceHi = Color(0xFF1F1F3D)
    val Neon = Color(0xFF00E5FF)
    val Magenta = Color(0xFFFF2EA6)
    val Lime = Color(0xFFB6FF3B)
    val Amber = Color(0xFFFFB020)
    val Danger = Color(0xFFFF4D5E)
    val Text = Color(0xFFEDEDFF)
    val Muted = Color(0xFF8C8CB3)

    /** Color estable por miembro, para distinguir amigos en el radar. */
    fun member(id: Int): Color = listOf(Magenta, Lime, Amber, Color(0xFF9B7BFF), Color(0xFF3DFFB0), Color(0xFFFF7A3D))[id % 6]
}

private val scheme = darkColorScheme(
    primary = FaroColors.Neon,
    onPrimary = FaroColors.Bg,
    secondary = FaroColors.Magenta,
    tertiary = FaroColors.Lime,
    background = FaroColors.Bg,
    onBackground = FaroColors.Text,
    surface = FaroColors.Surface,
    onSurface = FaroColors.Text,
    surfaceVariant = FaroColors.SurfaceHi,
    onSurfaceVariant = FaroColors.Muted,
    error = FaroColors.Danger,
)

private val typography = Typography(
    displayLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Black, fontSize = 64.sp, letterSpacing = (-1).sp),
    headlineMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 26.sp),
    titleMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 17.sp),
    bodyMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 15.sp),
    labelLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 15.sp, letterSpacing = 1.sp),
)

@Composable
fun FaroTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = scheme, typography = typography) {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides FaroColors.Text,
            content = content,
        )
    }
