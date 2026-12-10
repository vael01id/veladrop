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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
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
 * Cool Slate-Obsidian Monochrome surface (#14171E / #1A1E28) with crisp subtle outer hairline —
 * zero border soup, zero neon wash.
 */
fun Modifier.celestialGlassSurface(
    cornerRadius: Dp = 18.dp,
    elevated: Boolean = false,
    accentRim: Boolean = false,
): Modifier = this
    .clip(RoundedCornerShape(cornerRadius))
    .drawWithContent {
        val cr = cornerRadius.toPx()
        val rRect = CornerRadius(cr, cr)
        val fill = when {
            accentRim -> Color(0xFF1E2330)
            elevated -> Color(0xFF1A1E28)
            else -> Color(0xFF14171E)
        }
        drawRoundRect(
            color = fill,
            cornerRadius = rRect,
        )
        drawContent()
        val strokePx = 0.85.dp.toPx()
        val half = strokePx * 0.5f
        val borderColor = if (accentRim) Color(0x29FFFFFF) else Color(0x14FFFFFF)
        drawRoundRect(
            color = borderColor,
            topLeft = Offset(half, half),
            size = Size((size.width - strokePx).coerceAtLeast(0f), (size.height - strokePx).coerceAtLeast(0f)),
            cornerRadius = CornerRadius((cr - half).coerceAtLeast(0f), (cr - half).coerceAtLeast(0f)),
            style = Stroke(width = strokePx),
        )
    }

@Composable
fun CelestialGlassCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 18.dp,
    elevated: Boolean = false,
    accentRim: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(cornerRadius)
    val fill = if (elevated) Color(0xFF1A1E28) else Color(0xFF1A1E28)
    val borderColor = if (accentRim) Color(0x26FFFFFF) else Color(0xFF232836)
    Column(
        modifier = modifier
            .clip(shape)
            .background(fill)
            .border(0.85.dp, borderColor, shape),
        content = content,
    )
}

/**
 * Crisp monochrome Raycast/Linear pill switch:
 *   ON  = pure white #F5F7FA track with dark #14171E knob
 *   OFF = cool slate #2B3140 track with #8B95A5 knob
 * Replaces stock Material 3 Switch everywhere.
 */
@Composable
fun CelestialSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 18.dp else 0.dp,
        animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow),
        label = "celestialSwitchThumb",
    )
    val trackColor by animateColorAsState(
        targetValue = if (checked) Color(0xFFF5F7FA) else Color(0xFF2B3140),
        animationSpec = tween(160),
        label = "celestialTrackColor",
    )
    val thumbColor by animateColorAsState(
        targetValue = if (checked) Color(0xFF14171E) else Color(0xFF8B95A5),
        animationSpec = tween(160),
        label = "celestialThumbColor",
    )

    Box(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.45f)
            .size(width = 42.dp, height = 24.dp)
            .clip(CircleShape)
            .background(trackColor)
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
                .size(18.dp)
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
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.42f)
            .height(height)
            .clip(shape)
            .background(palette.pearlBg)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp),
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
    val shape = RoundedCornerShape(10.dp)
    val resolvedText = textColor ?: palette.textPrimary
    val resolvedIcon = iconTint ?: resolvedText
    Row(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.42f)
            .height(height)
            .clip(shape)
            .background(palette.quietGlass)
            .border(0.8.dp, palette.quietGlassBorder, shape)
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
    val maxDialogHeight = (LocalConfiguration.current.screenHeightDp * 0.84f).coerceAtLeast(320f).dp
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val modalShape = RoundedCornerShape(18.dp)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .systemBarsPadding()
                .imePadding()
                .padding(horizontal = 20.dp, vertical = 16.dp)
                .widthIn(max = 400.dp)
                .heightIn(max = maxDialogHeight)
                .shadow(24.dp, modalShape, ambientColor = Color.Black.copy(alpha = 0.65f))
                .clip(modalShape)
                .background(palette.card)
                .border(0.9.dp, Color(0x17FFFFFF), modalShape)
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
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
            ) {
                content()
            }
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
            focusedContainerColor = Color(0xFF101319),
            unfocusedContainerColor = Color(0xFF101319),
            disabledContainerColor = Color(0xFF101319),
            focusedBorderColor = palette.textPrimary.copy(alpha = 0.65f),
            unfocusedBorderColor = palette.hairline,
            disabledBorderColor = palette.hairline.copy(alpha = 0.5f),
            focusedTextColor = palette.textPrimary,
            unfocusedTextColor = palette.textPrimary,
            disabledTextColor = palette.textSecondary,
            focusedLabelColor = palette.textPrimary,
            unfocusedLabelColor = palette.textSecondary,
            cursorColor = palette.textPrimary,
        ),
    )
}
