package com.veladrop.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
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
    val backgroundElevated: Color,
    val card: Color,
    val cardTop: Color,
    val cardBottom: Color,
    val frostedCard: Color,
    val liquidGlassTop: Color,
    val liquidGlassBottom: Color,
    val liquidRimTop: Color,
    val liquidRimBottom: Color,
    val pillSurface: Color,
    val quietGlass: Color,
    val quietGlassBorder: Color,
    val pearlBg: Color,
    val pearlBgBottom: Color,
    val pearlInk: Color,
    val hairline: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val accent: Color,
    val accentSoft: Color,
    val onlineDot: Color,
    val queueText: Color,
    val error: Color,
    val overlayScrim: Color,
)

private val CelestialObsidianPalette = HmosPalette(
    isDark = true,
    background = Color(0xFF090B0F),
    backgroundElevated = Color(0xFF11141B),
    card = Color(0xFF11141B),
    cardTop = Color(0xFF181C26),
    cardBottom = Color(0xFF11141B),
    frostedCard = Color(0xF511141B),
    liquidGlassTop = Color(0xF5181C26),
    liquidGlassBottom = Color(0xF811141B),
    liquidRimTop = Color(0x2EE2E8F0),
    liquidRimBottom = Color(0x1AE2E8F0),
    pillSurface = Color(0xFF181C26),
    quietGlass = Color(0xFF1E2330),
    quietGlassBorder = Color(0x1AE2E8F0),
    pearlBg = Color(0xFFF1F5F9),
    pearlBgBottom = Color(0xFFE2E8F0),
    pearlInk = Color(0xFF090B0F),
    hairline = Color(0x1AE2E8F0),
    textPrimary = Color(0xFFF1F5F9),
    textSecondary = Color(0xFF94A3B8),
    textMuted = Color(0xFF64748B),
    accent = Color(0xFFCBD5E1),
    accentSoft = Color(0xFFF1F5F9),
    onlineDot = Color(0xFFF1F5F9),
    queueText = Color(0xFF94A3B8),
    error = Color(0xFFE57373),
    overlayScrim = Color(0xCC090B0F),
)

val LocalHmosPalette = staticCompositionLocalOf { CelestialObsidianPalette }

object HmosTheme {
    val colors: HmosPalette
        @Composable get() = LocalHmosPalette.current
}

private val VelaTypography = Typography(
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
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    val palette = CelestialObsidianPalette
    val m3Scheme = darkColorScheme(
        primary = palette.pearlBg,
        onPrimary = palette.pearlInk,
        secondary = palette.accent,
        onSecondary = palette.pearlInk,
        background = palette.background,
        surface = palette.card,
        surfaceVariant = palette.pillSurface,
        onBackground = palette.textPrimary,
        onSurface = palette.textPrimary,
        onSurfaceVariant = palette.textSecondary,
        outline = palette.hairline,
        error = palette.error,
    )

    CompositionLocalProvider(LocalHmosPalette provides palette) {
        MaterialTheme(
            colorScheme = m3Scheme,
            typography = VelaTypography,
            content = content,
        )
    }
}
