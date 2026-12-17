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
val TenshiSurface = Color(0xFF141416)
val TenshiSurfaceElevated = Color(0xFF1E1E22)
val TenshiBorder = Color(0xFF2B2B31)
val TenshiPrimary = Color(0xFFE8EAED)
val TenshiAccent = Color(0xFF4F8CFF)
val TenshiAccentSecondary = Color(0xFFFF5A5F)
val TenshiTextPrimary = Color(0xFFF5F5F7)
val TenshiTextSecondary = Color(0xFF9A9AA4)

private val TenshiDarkColors = darkColorScheme(
    primary = TenshiAccent,
    onPrimary = Color(0xFF061126),
    secondary = TenshiAccentSecondary,
    onSecondary = Color.White,
    background = TenshiBackground,
    onBackground = TenshiTextPrimary,
    surface = TenshiSurface,
    onSurface = TenshiTextPrimary,
    surfaceVariant = TenshiSurfaceElevated,
    onSurfaceVariant = TenshiTextSecondary,
    outline = TenshiBorder,
    error = Color(0xFFFF6B6B),
    onError = Color(0xFF2B0000),
)

private val TenshiTypography = Typography(
    titleLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        letterSpacing = (-0.2).sp,
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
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
