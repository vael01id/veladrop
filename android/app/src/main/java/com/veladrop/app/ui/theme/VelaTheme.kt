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
    background = Color(0xFF05070D),
    backgroundElevated = Color(0xFF080B12),
    card = Color(0xFF0C121F),
    cardTop = Color(0xFF11192B),
    cardBottom = Color(0xFF090D16),
    frostedCard = Color(0xEB0A0F1A),
    liquidGlassTop = Color(0xEE121A2B),
    liquidGlassBottom = Color(0xF5090D16),
    liquidRimTop = Color(0x3BE2F0FF),
    liquidRimBottom = Color(0x0DE2F0FF),
    pillSurface = Color(0xFF131B2C),
    quietGlass = Color(0xFF161F33),
    quietGlassBorder = Color(0x2BE2F0FF),
    pearlBg = Color(0xFFF4FAFF),
    pearlBgBottom = Color(0xFFE3EFFB),
    pearlInk = Color(0xFF090D16),
    hairline = Color(0x1AE2F0FF),
    textPrimary = Color(0xFFF4FAFF),
    textSecondary = Color(0xFF8EA4C0),
    textMuted = Color(0xFF5D728F),
    accent = Color(0xFF93C5FD),
    accentSoft = Color(0xFFBAE6FD),
    onlineDot = Color(0xFF6EE7B7),
    queueText = Color(0xFFFBBF24),
    error = Color(0xFFF87171),
    overlayScrim = Color(0xB305070D),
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
