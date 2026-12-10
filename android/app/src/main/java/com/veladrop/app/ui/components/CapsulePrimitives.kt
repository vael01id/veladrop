package com.veladrop.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.veladrop.app.data.IncomingBeamState
import com.veladrop.app.net.NetworkUtils

@Composable
internal fun CelestialSquircleThumb(
    thumb: ImageBitmap?,
    icon: ImageVector,
    progress: Float?,
    checkFlash: Boolean = false,
    checkBadge: Boolean = false,
) {
    if (progress != null) {
        // 44dp luminous circular progress ring (2.2dp) wrapping 36dp squircle thumbnail cleanly
        Box(
            modifier = Modifier.size(44.dp),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val strokePx = 2.2.dp.toPx()
                val inset = strokePx * 0.5f
                drawArc(
                    color = Color(0x1CFFFFFF),
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = Size(size.width - strokePx, size.height - strokePx),
                    style = Stroke(width = strokePx),
                )
                val p = progress.coerceIn(0.03f, 1f)
                rotate(-90f) {
                    drawArc(
                        brush = Brush.sweepGradient(
                            listOf(
                                CelestialPalette.IceCyan,
                                CelestialPalette.IceCyanLight,
                                CelestialPalette.Starlight,
                                CelestialPalette.IceCyan,
                            ),
                        ),
                        startAngle = 0f,
                        sweepAngle = 360f * p,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = Size(size.width - strokePx, size.height - strokePx),
                        style = Stroke(width = strokePx, cap = StrokeCap.Round),
                    )
                }
            }
            val innerShape = RoundedCornerShape(14.dp)
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(innerShape)
                    .background(Color(0x14FFFFFF)),
                contentAlignment = Alignment.Center,
            ) {
                if (thumb != null) {
                    Image(
                        bitmap = thumb,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = CelestialPalette.QuietIcon,
                        modifier = Modifier.size(18.dp),
                    )
                }
                if (checkFlash) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xCC0D1B2E)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = "Saved",
                            tint = CelestialPalette.Starlight,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    } else {
        // Settled 40x40 squircle thumbnail or minimal monochrome frosted pearl square
        val squircle = RoundedCornerShape(12.dp)
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(squircle)
                .background(Color(0x16D7ECFF))
                .border(0.7.dp, Color(0x30DCE7F7), squircle),
            contentAlignment = Alignment.Center,
        ) {
            if (thumb != null) {
                Image(
                    bitmap = thumb,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = CelestialPalette.Starlight,
                    modifier = Modifier.size(20.dp),
                )
            }
            if (checkBadge) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(2.dp)
                        .size(15.dp)
                        .clip(CircleShape)
                        .background(Color(0xE60B1120))
                        .border(0.7.dp, CelestialPalette.RimTopPeak, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = CelestialPalette.Starlight,
                        modifier = Modifier.size(10.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun CelestialPearlPillButton(
    label: String,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(99.dp)
    Box(
        modifier = Modifier
            .height(30.dp)
            .clip(shape)
            .background(CelestialPalette.PearlPillBg)
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = CelestialPalette.PearlPillInk,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
internal fun CelestialQuietIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    size: Dp = 28.dp,
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(CelestialPalette.QuietButtonBg)
            .border(0.7.dp, CelestialPalette.QuietButtonBorder, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = CelestialPalette.QuietIcon,
            modifier = Modifier.size(13.5.dp),
        )
    }
}

@Composable
internal fun CelestialQuietStopPill(
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val shape = RoundedCornerShape(99.dp)
    Box(
        modifier = Modifier
            .height(26.dp)
            .clip(shape)
            .background(if (pressed) Color(0x2EF47282) else CelestialPalette.QuietButtonBg)
            .border(0.7.dp, CelestialPalette.QuietButtonBorder, shape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "Stop",
            color = if (pressed) Color(0xFFFFD6DC) else CelestialPalette.QuietIcon,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
        )
    }
}

internal fun singleFileIcon(state: IncomingBeamState): ImageVector = when {
    state.completed && !state.ok -> Icons.Rounded.ErrorOutline
    state.kind == "clipboard" -> Icons.Rounded.ContentCopy
    state.kind == "image" -> Icons.Rounded.Image
    else -> batchFileIcon(state.mime, state.filename)
}

internal fun batchFileIcon(mime: String, filename: String): ImageVector {
    val cat = NetworkUtils.classifyFileCategory(filename, mime)
    return when (cat) {
        "Images" -> Icons.Rounded.Image
        "Videos" -> Icons.Rounded.VideoFile
        "Audio" -> Icons.Rounded.AudioFile
        "Archives" -> Icons.Rounded.FolderZip
        else -> Icons.Rounded.Description
    }
}
