package com.tenshieditor.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tenshieditor.app.data.AnimationPreference

// Official OLED WIS Base palette (Galaxy A34 5G reference)
val TenshiBackground = Color(0xFF0A0A0A)
val TenshiTimelineBg = Color(0xFF0B0B0E)
val TenshiRulerBg = Color(0xFF0F0F13)
val TenshiSurfaceLowest = Color(0xFF0D0D10)
val TenshiSurface = Color(0xFF121215)
val TenshiSurfaceElevated = Color(0xFF18181C)
val TenshiSurfaceHigh = Color(0xFF202026)
val TenshiSurfaceHighest = Color(0xFF2A2A32)
val TenshiBorder = Color(0xFF26262B)
val TenshiBorderStrong = Color(0xFF36363E)

// Semantic action & clip identity colors
val TenshiAccent = Color(0xFF00E5B8)         // Actions, beats, timeline needles & active states
val TenshiOnAccent = Color(0xFF061612)       // High-contrast ink on #00E5B8 (WCAG AAA)
val TenshiClipA = Color(0xFF3B82F6)          // Clip A — always Top 50%
val TenshiClipB = Color(0xFFF43F5E)          // Clip B — always Bottom 50%
val TenshiAccentSecondary = TenshiClipB      // Alias preserved for compatibility
val TenshiBeatGold = TenshiAccent            // Beat markers unified to #00E5B8

val TenshiPrimary = Color(0xFFF4F4F7)
val TenshiTextPrimary = Color(0xFFF4F4F7)
val TenshiTextSecondary = Color(0xFF8A8A9A)
val TenshiTextTertiary = Color(0xFF757586)

/**
 * Dynamic motion timings bound to the user's [AnimationPreference] in Settings.
 */
@Immutable
data class TenshiMotionSpec(
    val durationMs: Int = 210,
    val fastDurationMs: Int = 120,
    val pulseDurationMs: Int = 240,
    val animationsEnabled: Boolean = true,
    val reducedMotion: Boolean = false,
) {
    companion object {
        fun fromPreference(pref: AnimationPreference): TenshiMotionSpec = when (pref) {
            AnimationPreference.FULL -> TenshiMotionSpec(
                durationMs = 210,
                fastDurationMs = 120,
                pulseDurationMs = 240,
                animationsEnabled = true,
                reducedMotion = false,
            )
            AnimationPreference.REDUCED -> TenshiMotionSpec(
                durationMs = 80,
                fastDurationMs = 60,
                pulseDurationMs = 100,
                animationsEnabled = true,
                reducedMotion = true,
            )
            AnimationPreference.OFF -> TenshiMotionSpec(
                durationMs = 0,
                fastDurationMs = 0,
                pulseDurationMs = 0,
                animationsEnabled = false,
                reducedMotion = true,
            )
        }
    }
}

val LocalTenshiMotion = staticCompositionLocalOf { TenshiMotionSpec() }

/**
 * Clean modern tabular sans-serif (`tnum`) for zero-jitter numeric readouts:
 * timecodes, BPM, clip speeds (`1.25x`), zoom (`1.0x`), durations.
 * Replaces generic terminal monospace with sleek native editor typography.
 */
val TenshiNumericStyle = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = FontWeight.SemiBold,
    fontSize = 11.5.sp,
    lineHeight = 15.sp,
    letterSpacing = 0.1.sp,
    fontFeatureSettings = "tnum",
)

val TenshiMonoStyle = TenshiNumericStyle

private val TenshiDarkColors = darkColorScheme(
    primary = TenshiAccent,
    onPrimary = TenshiOnAccent,
    primaryContainer = Color(0xFF0A2E27),
    onPrimaryContainer = Color(0xFFB5FFF0),
    secondary = TenshiClipA,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFF14284B),
    onSecondaryContainer = Color(0xFFD6E6FF),
    tertiary = TenshiClipB,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFF47121E),
    onTertiaryContainer = Color(0xFFFFD9DF),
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
    outline = TenshiBorderStrong,
    outlineVariant = TenshiBorder,
    error = Color(0xFFF43F5E),
    onError = Color.White,
)

private val TenshiShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

private val TenshiTypography = Typography(
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 18.sp,
        lineHeight = 24.sp,
        letterSpacing = (-0.3).sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        letterSpacing = (-0.15).sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.5.sp,
        lineHeight = 19.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.5.sp,
        lineHeight = 15.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.2.sp,
    ),
)

@Composable
fun TenshiTheme(
    animationPreference: AnimationPreference = AnimationPreference.FULL,
    content: @Composable () -> Unit,
) {
    val motion = TenshiMotionSpec.fromPreference(animationPreference)
    CompositionLocalProvider(LocalTenshiMotion provides motion) {
        MaterialTheme(
            colorScheme = TenshiDarkColors,
            typography = TenshiTypography,
            shapes = TenshiShapes,
            content = content,
        )
    }
}
