package com.veladrop.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

data class HmosPalette(
    val isDark: Boolean,
    val background: Color,
    val card: Color,
    val frostedCard: Color,
    val liquidGlassTop: Color,
    val liquidGlassBottom: Color,
    val liquidRimTop: Color,
    val liquidRimBottom: Color,
    val pillSurface: Color,
    val hairline: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val accent: Color,
    val onlineDot: Color,
    val queueText: Color,
    val error: Color,
    val overlayScrim: Color,
)

private val HmosLightPalette = HmosPalette(
    isDark = false,
    background = Color(0xFFF2F4F8),
    card = Color(0xFFFFFFFF),
    frostedCard = Color(0xE8FFFFFF),
    liquidGlassTop = Color(0xFFFFFFFF),
    liquidGlassBottom = Color(0xFFF3F6FC),
    liquidRimTop = Color(0xFFFFFFFF),
    liquidRimBottom = Color(0x55CBD5E1),
    pillSurface = Color(0xFFEBEFF6),
    hairline = Color(0x14000000),
    textPrimary = Color(0xFF111318),
    textSecondary = Color(0xFF5C6470),
    textMuted = Color(0xFF8A92A0),
    accent = Color(0xFF0A59F7),
    onlineDot = Color(0xFF16A34A),
    queueText = Color(0xFFB45309),
    error = Color(0xFFDC2626),
    overlayScrim = Color(0x9EF2F4F8),
)

private val HmosDarkPalette = HmosPalette(
    isDark = true,
    background = Color(0xFF121316),
    card = Color(0xFF1C1E22),
    frostedCard = Color(0xDC22242A),
    liquidGlassTop = Color(0xFF252935),
    liquidGlassBottom = Color(0xFF1A1D26),
    liquidRimTop = Color(0x78FFFFFF),
    liquidRimBottom = Color(0x1EFFFFFF),
    pillSurface = Color(0xFF282B32),
    hairline = Color(0x18FFFFFF),
    textPrimary = Color(0xFFF5F7FA),
    textSecondary = Color(0xFF9BA3B0),
    textMuted = Color(0xFF6B7280),
    accent = Color(0xFF3B82F6),
    onlineDot = Color(0xFF22C55E),
    queueText = Color(0xFFF59E0B),
    error = Color(0xFFEF4444),
    overlayScrim = Color(0xB0121316),
)

val LocalHmosPalette = staticCompositionLocalOf { HmosLightPalette }

object HmosTheme {
    val colors: HmosPalette
        @Composable get() = LocalHmosPalette.current
}

private val HmosTypography = Typography(
    headlineSmall = TextStyle(
        fontSize = 24.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.4).sp,
    ),
    titleMedium = TextStyle(
        fontSize = 15.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.1).sp,
    ),
    bodyMedium = TextStyle(
        fontSize = 13.sp,
        fontWeight = FontWeight.Normal,
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.1.sp,
    ),
)

@Composable
fun VelaTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val palette = if (darkTheme) HmosDarkPalette else HmosLightPalette
    val m3Scheme = if (darkTheme) {
        darkColorScheme(
            primary = palette.accent,
            background = palette.background,
            surface = palette.card,
            onBackground = palette.textPrimary,
            onSurface = palette.textPrimary,
            onSurfaceVariant = palette.textSecondary,
            error = palette.error,
        )
    } else {
        lightColorScheme(
            primary = palette.accent,
            background = palette.background,
            surface = palette.card,
            onBackground = palette.textPrimary,
            onSurface = palette.textPrimary,
            onSurfaceVariant = palette.textSecondary,
            error = palette.error,
        )
    }

    CompositionLocalProvider(LocalHmosPalette provides palette) {
        MaterialTheme(
            colorScheme = m3Scheme,
            typography = HmosTypography,
            content = content,
        )
    }
}
