package com.tenshieditor.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val TenshiBackground = Color(0xFF0A0A0A)
val TenshiSurfaceLowest = Color(0xFF0F0F11)
val TenshiSurface = Color(0xFF141416)
val TenshiSurfaceElevated = Color(0xFF1E1E22)
val TenshiSurfaceHigh = Color(0xFF25252B)
val TenshiSurfaceHighest = Color(0xFF2E2E36)
val TenshiBorder = Color(0xFF2B2B31)
val TenshiPrimary = Color(0xFFE8EAED)
val TenshiAccent = Color(0xFF4F8CFF)
val TenshiAccentSecondary = Color(0xFFFF5A5F)
val TenshiBeatGold = Color(0xFFFFD166)
val TenshiTextPrimary = Color(0xFFF5F5F7)
val TenshiTextSecondary = Color(0xFF9A9AA4)

private val TenshiDarkColors = darkColorScheme(
    primary = TenshiAccent,
    onPrimary = Color(0xFF061126),
    primaryContainer = Color(0xFF1A2D52),
    onPrimaryContainer = Color(0xFFD6E4FF),
    secondary = TenshiAccentSecondary,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFF4A191C),
    onSecondaryContainer = Color(0xFFFFDADC),
    background = TenshiBackground,
    onBackground = TenshiTextPrimary,
    surface = TenshiSurface,
    onSurface = TenshiTextPrimary,
    surfaceVariant = TenshiSurfaceElevated,
    onSurfaceVariant = TenshiTextSecondary,
    surfaceDim = TenshiBackground,
    surfaceBright = TenshiSurfaceHighest,
    surfaceContainerLowest = TenshiSurfaceLowest,
    surfaceContainerLow = TenshiSurface,
    surfaceContainer = TenshiSurfaceElevated,
    surfaceContainerHigh = TenshiSurfaceHigh,
    surfaceContainerHighest = TenshiSurfaceHighest,
    outline = TenshiBorder,
    outlineVariant = Color(0xFF222228),
    error = Color(0xFFFF6B6B),
    onError = Color(0xFF2B0000),
)

private val TenshiTypography = Typography(
    titleLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.2).sp,
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    labelLarge = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
)

@Composable
fun TenshiTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = TenshiDarkColors,
        typography = TenshiTypography,
        content = content,
    )
}
