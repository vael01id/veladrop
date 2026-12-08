package com.veladrop.app.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.veladrop.app.ui.theme.HmosTheme

/**
 * Smoked Obsidian Glass surface with vertical specular top-rim ice-pearl hairline border
 * and soft top-center lunar wash — visual parity with Celestial Liquid Island.
 */
fun Modifier.celestialGlassSurface(
    cornerRadius: Dp = 22.dp,
    elevated: Boolean = false,
    accentRim: Boolean = false,
): Modifier = this
    .clip(RoundedCornerShape(cornerRadius))
    .drawWithContent {
        val cr = cornerRadius.toPx()
        val rRect = CornerRadius(cr, cr)
        val topFill = if (elevated) Color(0xFF121B2D) else Color(0xFF101726)
        val bottomFill = if (elevated) Color(0xFF0A0F1A) else Color(0xFF090D16)
        drawRoundRect(
            brush = Brush.verticalGradient(listOf(topFill, bottomFill)),
            cornerRadius = rRect,
        )
        drawRoundRect(
            brush = Brush.radialGradient(
                0.0f to Color(if (accentRim) 0x1FBAE6FD else if (elevated) 0x16E2F0FF else 0x0FE2F0FF),
                0.55f to Color(0x04E2F0FF),
                1.0f to Color.Transparent,
                center = Offset(size.width * 0.5f, 0f),
                radius = maxOf(size.width * 0.62f, size.height * 0.85f).coerceAtLeast(1f),
            ),
            cornerRadius = rRect,
        )
        drawContent()
        val strokePx = 0.9.dp.toPx()
        val half = strokePx * 0.5f
        val rimTop = when {
            accentRim -> Color(0x6EB7E3FD)
            elevated -> Color(0x42E2F0FF)
            else -> Color(0x36E2F0FF)
        }
        val rimMid = when {
            accentRim -> Color(0x2E93C5FD)
            elevated -> Color(0x1AE2F0FF)
            else -> Color(0x14E2F0FF)
        }
        drawRoundRect(
            brush = Brush.verticalGradient(
                0.0f to rimTop,
                0.45f to rimMid,
                1.0f to Color(0x0DE2F0FF),
            ),
            topLeft = Offset(half, half),
            size = Size((size.width - strokePx).coerceAtLeast(0f), (size.height - strokePx).coerceAtLeast(0f)),
            cornerRadius = CornerRadius((cr - half).coerceAtLeast(0f), (cr - half).coerceAtLeast(0f)),
            style = Stroke(width = strokePx),
        )
    }

@Composable
fun CelestialGlassCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 24.dp,
    elevated: Boolean = false,
    accentRim: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .shadow(
                elevation = if (elevated) 14.dp else 6.dp,
                shape = RoundedCornerShape(cornerRadius),
                ambientColor = Color.Black.copy(alpha = 0.48f),
                spotColor = Color.Black.copy(alpha = 0.56f),
            )
            .celestialGlassSurface(
                cornerRadius = cornerRadius,
                elevated = elevated,
                accentRim = accentRim,
            ),
        content = content,
    )
}

/**
 * Custom minimal Celestial pill switch — dark obsidian track, soft ice-cyan/pearl active tint,
 * lunar pearl thumb. Replaces stock Material 3 Switch everywhere.
 */
@Composable
fun CelestialSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 20.dp else 0.dp,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow),
        label = "celestialSwitchThumb",
    )
    val trackTop by animateColorAsState(
        targetValue = if (checked) Color(0xFF1F3654) else Color(0xFF0A0F1B),
        animationSpec = tween(180),
        label = "celestialTrackTop",
    )
    val trackBottom by animateColorAsState(
        targetValue = if (checked) Color(0xFF14243B) else Color(0xFF080C15),
        animationSpec = tween(180),
        label = "celestialTrackBottom",
    )
    val borderColor by animateColorAsState(
        targetValue = if (checked) Color(0x70BAE6FD) else Color(0x26E2F0FF),
        animationSpec = tween(180),
        label = "celestialTrackBorder",
    )
    val thumbColor by animateColorAsState(
        targetValue = if (checked) Color(0xFFF4FAFF) else Color(0xFF7B90AB),
        animationSpec = tween(180),
        label = "celestialThumbColor",
    )

    Box(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.45f)
            .size(width = 46.dp, height = 26.dp)
            .clip(CircleShape)
            .background(Brush.verticalGradient(listOf(trackTop, trackBottom)))
            .border(0.85.dp, borderColor, CircleShape)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onValueChange = onCheckedChange,
            )
            .padding(3.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .size(20.dp)
                .shadow(
                    elevation = if (checked) 5.dp else 1.dp,
                    shape = CircleShape,
                    ambientColor = if (checked) Color(0xFFBAE6FD) else Color.Black,
                    spotColor = if (checked) Color(0xFF93C5FD) else Color.Black,
                )
                .clip(CircleShape)
                .background(thumbColor),
        )
    }
}

/**
 * Primary Pearl-Glass CTA button: frosted lunar white fill + deep obsidian text.
 */
@Composable
fun PearlPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    height: Dp = 38.dp,
) {
    val palette = HmosTheme.colors
    val shape = RoundedCornerShape(99.dp)
    Row(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.42f)
            .height(height)
            .clip(shape)
            .background(Brush.verticalGradient(listOf(palette.pearlBg, palette.pearlBgBottom)))
            .border(
                width = 0.8.dp,
                brush = Brush.verticalGradient(listOf(Color.White, Color(0x40FFFFFF))),
                shape = shape,
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = palette.pearlInk,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text = text,
            color = palette.pearlInk,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Secondary Quiet Obsidian Glass button: dark smoked glass + subtle specular hairline + starlight ink.
 */
@Composable
fun QuietGlassButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    iconTint: Color? = null,
    textColor: Color? = null,
    enabled: Boolean = true,
    height: Dp = 38.dp,
    horizontalPadding: Dp = 14.dp,
) {
    val palette = HmosTheme.colors
    val shape = RoundedCornerShape(99.dp)
    val resolvedText = textColor ?: palette.textPrimary
    val resolvedIcon = iconTint ?: resolvedText
    Row(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.42f)
            .height(height)
            .clip(shape)
            .background(Brush.verticalGradient(listOf(palette.quietGlass, Color(0xFF101726))))
            .border(
                width = 0.8.dp,
                brush = Brush.verticalGradient(listOf(palette.quietGlassBorder, Color(0x0DE2F0FF))),
                shape = shape,
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = horizontalPadding),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = resolvedIcon,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text = text,
            color = resolvedText,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Smoked Obsidian modal container with specular top-rim hairline & Pearl/Quiet action buttons.
 * Replaces every stock Material AlertDialog.
 */
@Composable
fun CelestialDialog(
    onDismissRequest: () -> Unit,
    title: String,
    subtitle: String? = null,
    actions: @Composable RowScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = HmosTheme.colors
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .widthIn(max = 400.dp)
                .shadow(24.dp, RoundedCornerShape(26.dp), ambientColor = Color.Black.copy(alpha = 0.62f))
                .celestialIslandSurface(cornerRadius = 26.dp, rimBoost = 1.05f)
                .padding(horizontal = 20.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = title,
                    color = palette.textPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.2).sp,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        color = palette.textSecondary,
                        fontSize = 12.5.sp,
                        lineHeight = 17.sp,
                    )
                }
            }
            content()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
                content = actions,
            )
        }
    }
}

@Composable
fun CelestialTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    enabled: Boolean = true,
) {
    val palette = HmosTheme.colors
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
        label = { Text(label, fontSize = 12.sp) },
        placeholder = placeholder?.let { { Text(it, color = palette.textMuted, fontSize = 13.sp) } },
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = Color(0xFF070B14),
            unfocusedContainerColor = Color(0xFF070B14),
            disabledContainerColor = Color(0xFF070B14),
            focusedBorderColor = palette.accentSoft.copy(alpha = 0.72f),
            unfocusedBorderColor = palette.hairline,
            disabledBorderColor = palette.hairline.copy(alpha = 0.5f),
            focusedTextColor = palette.textPrimary,
            unfocusedTextColor = palette.textPrimary,
            disabledTextColor = palette.textSecondary,
            focusedLabelColor = palette.accentSoft,
            unfocusedLabelColor = palette.textSecondary,
            cursorColor = palette.accentSoft,
        ),
    )
}
