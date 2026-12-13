package com.veladrop.app.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.veladrop.app.data.TransferHistoryItem
import com.veladrop.app.net.NetworkUtils
import com.veladrop.app.net.OfflineQrEncoder
import com.veladrop.app.net.QrEccLevel
import com.veladrop.app.protocol.ProtocolConstants
import com.veladrop.app.ui.components.CelestialGlassCard
import com.veladrop.app.ui.theme.HmosTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class PermissionStatusItem(
    val id: String,
    val label: String,
    val description: String = "",
    val granted: Boolean,
    val onGrant: () -> Unit,
)

@Composable
internal fun SectionHeader(title: String, trailing: String?) {
    val palette = HmosTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title.uppercase(Locale.US),
            color = palette.textMuted,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.8.sp,
        )
        if (!trailing.isNullOrBlank()) {
            Text(
                text = trailing,
                color = palette.textMuted,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
internal fun PermissionStripCard(permissions: List<PermissionStatusItem>) {
    val palette = HmosTheme.colors
    CelestialGlassCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 18.dp,
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "System Access",
                color = palette.textPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
            permissions.chunked(2).forEach { rowPerms ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    rowPerms.forEach { perm ->
                        val tint = if (perm.granted) palette.textPrimary else palette.textSecondary
                        val tileShape = RoundedCornerShape(12.dp)
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .clip(tileShape)
                                .background(palette.pillSurface)
                                .border(
                                    0.75.dp,
                                    if (perm.granted) palette.liquidRimTop else palette.hairline,
                                    tileShape,
                                )
                                .clickable { if (!perm.granted) perm.onGrant() }
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Icon(
                                imageVector = if (perm.granted) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
                                contentDescription = perm.label,
                                tint = tint,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = perm.label,
                                color = palette.textPrimary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (rowPerms.size == 1) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
internal fun TransferHistoryRow(
    item: TransferHistoryItem,
    onClick: () -> Unit,
) {
    val palette = HmosTheme.colors
    val timeStr = remember(item.timestamp) {
        SimpleDateFormat("HH:mm", Locale.US).format(Date(item.timestamp))
    }
    val viaLabel = when (item.via) {
        ProtocolConstants.VIA_DIRECT_LAN -> "Wi-Fi"
        ProtocolConstants.VIA_DIRECT_TAILSCALE -> "Remote"
        ProtocolConstants.VIA_HOMESERVER_VAULT -> "Vault"
        else -> item.via
    }
    val folderHint = item.savedFolder?.let { " · $it" }.orEmpty()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(palette.pillSurface)
                .border(0.75.dp, palette.hairline, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (item.direction == "out") Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward,
                contentDescription = item.direction,
                tint = if (!item.ok) palette.error else palette.textPrimary,
                modifier = Modifier.size(17.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.filename,
                color = palette.textPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${if (item.direction == "out") "To" else "From"} ${item.peerName} · ${NetworkUtils.formatBytes(item.sizeBytes)}$folderHint",
                color = palette.textSecondary,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = if (item.ok) viaLabel else "Failed",
                color = if (item.ok) palette.textSecondary else palette.error,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = timeStr,
                color = palette.textMuted,
                fontSize = 10.sp,
            )
        }
    }
}

@Composable
internal fun OfflineQrCanvas(
    content: String,
    modifier: Modifier = Modifier,
) {
    val matrix = remember(content) {
        runCatching { OfflineQrEncoder.encode(content, QrEccLevel.Q) }.getOrNull()
    }
    Canvas(modifier = modifier) {
        if (matrix == null) return@Canvas
        val quiet = 3
        val totalModules = matrix.size + quiet * 2
        val cell = size.minDimension / totalModules.toFloat()
        val qrOriginX = (size.width - cell * totalModules) * 0.5f
        val qrOriginY = (size.height - cell * totalModules) * 0.5f
        val matrixOriginX = qrOriginX + quiet * cell
        val matrixOriginY = qrOriginY + quiet * cell
        val matrixSpan = matrix.size * cell

        val qrBg = Color(0xFFF1F5F9)
        val ink = Color(0xFF090B0F)
        val badgeBorder = Color(0xFF232836)
        val wingBack = Color(0xFF94A3B8)
        val wingFront = Color(0xFFF1F5F9)

        drawRect(color = qrBg)

        val badgeSize = matrixSpan * 0.175f
        val haloSize = badgeSize + cell * 0.9f
        val centerX = matrixOriginX + matrixSpan * 0.5f
        val centerY = matrixOriginY + matrixSpan * 0.5f
        val haloHalf = haloSize * 0.5f

        fun isFinderCell(x: Int, y: Int, n: Int): Boolean =
            (x < 7 && y < 7) || (x >= n - 7 && y < 7) || (x < 7 && y >= n - 7)

        val modSize = cell * 0.90f
        val modInset = (cell - modSize) * 0.5f
        val modCorner = CornerRadius(cell * 0.28f, cell * 0.28f)

        for (y in 0 until matrix.size) {
            for (x in 0 until matrix.size) {
                if (!matrix.isDark(x, y)) continue
                if (isFinderCell(x, y, matrix.size)) continue
                val cx = matrixOriginX + (x + 0.5f) * cell
                val cy = matrixOriginY + (y + 0.5f) * cell
                if (kotlin.math.abs(cx - centerX) <= haloHalf &&
                    kotlin.math.abs(cy - centerY) <= haloHalf
                ) {
                    continue
                }
                drawRoundRect(
                    color = ink,
                    topLeft = Offset(matrixOriginX + x * cell + modInset, matrixOriginY + y * cell + modInset),
                    size = Size(modSize, modSize),
                    cornerRadius = modCorner,
                )
            }
        }

        fun drawRoundedFinder(fx: Int, fy: Int) {
            val left = matrixOriginX + fx * cell
            val top = matrixOriginY + fy * cell
            drawRoundRect(
                color = ink,
                topLeft = Offset(left, top),
                size = Size(cell * 7f, cell * 7f),
                cornerRadius = CornerRadius(cell * 1.6f, cell * 1.6f),
            )
            drawRoundRect(
                color = qrBg,
                topLeft = Offset(left + cell, top + cell),
                size = Size(cell * 5f, cell * 5f),
                cornerRadius = CornerRadius(cell * 1.0f, cell * 1.0f),
            )
            drawRoundRect(
                color = ink,
                topLeft = Offset(left + cell * 2f, top + cell * 2f),
                size = Size(cell * 3f, cell * 3f),
                cornerRadius = CornerRadius(cell * 0.8f, cell * 0.8f),
            )
        }
        drawRoundedFinder(0, 0)
        drawRoundedFinder(matrix.size - 7, 0)
        drawRoundedFinder(0, matrix.size - 7)

        drawRoundRect(
            color = qrBg,
            topLeft = Offset(centerX - haloHalf, centerY - haloHalf),
            size = Size(haloSize, haloSize),
            cornerRadius = CornerRadius(haloSize * 0.28f, haloSize * 0.28f),
        )
        val badgeLeft = centerX - badgeSize * 0.5f
        val badgeTop = centerY - badgeSize * 0.5f
        val badgeCorner = CornerRadius(badgeSize * 0.26f, badgeSize * 0.26f)
        drawRoundRect(
            color = ink,
            topLeft = Offset(badgeLeft, badgeTop),
            size = Size(badgeSize, badgeSize),
            cornerRadius = badgeCorner,
        )
        drawRoundRect(
            color = badgeBorder,
            topLeft = Offset(badgeLeft, badgeTop),
            size = Size(badgeSize, badgeSize),
            cornerRadius = badgeCorner,
            style = Stroke(width = 1.dp.toPx()),
        )

        val pad = badgeSize * 0.08f
        val iconSpan = badgeSize - pad * 2f
        val ix = badgeLeft + pad
        val iy = badgeTop + pad
        fun px(v: Float): Float = ix + (v / 100f) * iconSpan
        fun py(v: Float): Float = iy + (v / 100f) * iconSpan

        val rightWing = Path().apply {
            moveTo(px(86.4f), py(31.0f))
            cubicTo(px(81.4f), py(40.4f), px(75.6f), py(50.0f), px(69.2f), py(56.6f))
            cubicTo(px(63.6f), py(61.6f), px(56.8f), py(61.2f), px(51.4f), py(54.4f))
            cubicTo(px(56.8f), py(43.4f), px(65.4f), py(31.4f), px(79.0f), py(31.0f))
            close()
        }
        drawPath(path = rightWing, color = wingBack)

        val leftWing = Path().apply {
            moveTo(px(13.6f), py(31.0f))
            cubicTo(px(27.6f), py(30.8f), px(36.2f), py(35.0f), px(44.2f), py(48.2f))
            cubicTo(px(49.6f), py(57.0f), px(55.2f), py(65.0f), px(65.8f), py(63.4f))
            cubicTo(px(67.6f), py(63.1f), px(69.2f), py(62.4f), px(70.6f), py(61.4f))
            cubicTo(px(65.0f), py(70.6f), px(58.6f), py(78.6f), px(49.8f), py(78.8f))
            cubicTo(px(41.6f), py(79.0f), px(36.8f), py(73.4f), px(31.2f), py(63.4f))
            cubicTo(px(25.0f), py(52.2f), px(19.2f), py(41.2f), px(13.6f), py(31.0f))
            close()
        }
        drawPath(path = leftWing, color = wingFront)
    }
}

internal fun formatCountdownMmSs(totalSeconds: Int): String {
    val s = totalSeconds.coerceAtLeast(0)
    return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
}

@Composable
internal fun HmosCircleIconButton(
    icon: ImageVector,
    desc: String,
    highlighted: Boolean = false,
    onClick: () -> Unit,
) {
    val palette = HmosTheme.colors
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(shape)
            .background(if (highlighted) palette.pillSurface else Color.Transparent)
            .border(
                width = if (highlighted) 0.8.dp else 0.dp,
                color = if (highlighted) palette.liquidRimTop else Color.Transparent,
                shape = shape,
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = desc,
            tint = if (highlighted) palette.textPrimary else palette.textSecondary,
            modifier = Modifier.size(19.dp),
        )
    }
}

@Composable
internal fun HmosBottomBar(
    selectedTab: Int,
    transferCount: Int,
    onSelectTab: (Int) -> Unit,
) {
    val palette = HmosTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.card),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(0.8.dp)
                .background(palette.hairline),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .height(56.dp)
                .padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            HmosBottomNavItem(
                icon = Icons.Rounded.Devices,
                label = "Home",
                selected = selectedTab == 0,
                onClick = { onSelectTab(0) },
                modifier = Modifier.weight(1f),
            )
            HmosBottomNavItem(
                icon = Icons.Rounded.History,
                label = if (transferCount > 0) "Activity ($transferCount)" else "Activity",
                selected = selectedTab == 1,
                onClick = { onSelectTab(1) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
internal fun HmosBottomNavItem(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = HmosTheme.colors
    val tint = if (selected) palette.textPrimary else palette.textSecondary
    val pillShape = RoundedCornerShape(10.dp)
    Row(
        modifier = modifier
            .height(38.dp)
            .clip(pillShape)
            .background(if (selected) palette.pillSurface else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(17.dp),
        )
        Spacer(Modifier.width(7.dp))
        Text(
            text = label,
            color = tint,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun ContinuityHubTile(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = HmosTheme.colors
    val shape = RoundedCornerShape(13.dp)
    Column(
        modifier = modifier
            .height(60.dp)
            .clip(shape)
            .background(palette.pillSurface)
            .border(0.75.dp, palette.hairline, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = palette.textPrimary,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.height(5.dp))
        Text(
            text = label,
            color = palette.textPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
