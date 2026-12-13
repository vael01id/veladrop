package com.veladrop.app.ui.screens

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.veladrop.app.data.UpdatePhase
import com.veladrop.app.data.UpdateUiState
import com.veladrop.app.protocol.PendingPairRequest
import com.veladrop.app.ui.components.CelestialGlassCard
import com.veladrop.app.ui.components.PearlPrimaryButton
import com.veladrop.app.ui.components.QuietGlassButton
import com.veladrop.app.ui.theme.HmosTheme
import java.util.Locale

@Composable
internal fun OptionalPortalOverlayCard(
    overlayPerm: PermissionStatusItem?,
    batteryPerm: PermissionStatusItem?,
    onDismissLater: () -> Unit,
) {
    val palette = HmosTheme.colors
    CelestialGlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        cornerRadius = 18.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Finish quick setup",
                        color = palette.textPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "Optional permissions for smoother sharing",
                        color = palette.textSecondary,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                QuietGlassButton(
                    text = "Later",
                    height = 30.dp,
                    horizontalPadding = 11.dp,
                    onClick = onDismissLater,
                )
            }

            if (overlayPerm != null) {
                JitSetupFeatureRow(
                    title = "Floating Portal",
                    subtitle = "Quick drop handle over apps",
                    granted = overlayPerm.granted,
                    onClick = overlayPerm.onGrant,
                )
            }

            if (batteryPerm != null) {
                JitSetupFeatureRow(
                    title = "Background Sync",
                    subtitle = "Receive smoothly while screen off",
                    granted = batteryPerm.granted,
                    onClick = batteryPerm.onGrant,
                )
            }
        }
    }
}

@Composable
private fun JitSetupFeatureRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    onClick: () -> Unit,
) {
    val palette = HmosTheme.colors
    val rowShape = RoundedCornerShape(12.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .background(palette.pillSurface)
            .border(
                0.75.dp,
                if (granted) palette.liquidRimTop else palette.hairline,
                rowShape,
            )
            .clickable(enabled = !granted, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (granted) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = "Active",
                tint = palette.textPrimary,
                modifier = Modifier.size(16.dp),
            )
        } else {
            Box(
                modifier = Modifier
                    .size(14.dp)
                    .padding(3.dp)
                    .clip(CircleShape)
                    .background(palette.textMuted),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = palette.textPrimary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                color = palette.textSecondary,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = if (granted) "On" else "Enable",
            color = if (granted) palette.textSecondary else palette.textPrimary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
internal fun MonochromeUpdateBanner(
    updateState: UpdateUiState,
    onDownloadOrInstall: () -> Unit,
    onDismiss: (String) -> Unit,
) {
    val release = updateState.availableRelease ?: return
    val palette = HmosTheme.colors
    val phase = updateState.phase
    val isBusy = phase == UpdatePhase.DOWNLOADING || phase == UpdatePhase.VERIFYING
    val subtitleText = when (phase) {
        UpdatePhase.AVAILABLE -> {
            val size = release.apkAsset?.size ?: 0L
            if (size > 0L) "${formatUpdateBytes(size)} · Verified update" else "Verified update ready"
        }
        UpdatePhase.DOWNLOADING -> {
            if (updateState.totalBytes > 0L) {
                "${updateState.downloadPct}% · ${formatUpdateBytes(updateState.downloadedBytes)} / ${formatUpdateBytes(updateState.totalBytes)}"
            } else {
                "Downloading..."
            }
        }
        UpdatePhase.VERIFYING -> "Verifying package..."
        UpdatePhase.READY_TO_INSTALL -> {
            if (updateState.needsInstallPermissionHint) {
                "Allow installs, then tap Install"
            } else {
                "Ready to install"
            }
        }
        UpdatePhase.ERROR -> updateState.statusMessage?.takeIf { it.isNotBlank() } ?: "Update failed"
        else -> updateState.statusMessage.orEmpty()
    }

    CelestialGlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        cornerRadius = 18.dp,
        accentRim = true,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(palette.pillSurface)
                        .border(0.8.dp, palette.hairline, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (phase == UpdatePhase.READY_TO_INSTALL) {
                            Icons.Rounded.CheckCircle
                        } else {
                            Icons.Rounded.SystemUpdate
                        },
                        contentDescription = null,
                        tint = palette.textPrimary,
                        modifier = Modifier.size(16.dp),
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Vela v${release.version}",
                        color = palette.textPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = subtitleText,
                        color = if (phase == UpdatePhase.ERROR) palette.error else palette.textSecondary,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                when (phase) {
                    UpdatePhase.AVAILABLE -> PearlPrimaryButton(text = "Update", height = 30.dp, onClick = onDownloadOrInstall)
                    UpdatePhase.READY_TO_INSTALL -> PearlPrimaryButton(text = "Install", height = 30.dp, onClick = onDownloadOrInstall)
                    UpdatePhase.ERROR -> PearlPrimaryButton(text = "Retry", height = 30.dp, onClick = onDownloadOrInstall)
                    UpdatePhase.DOWNLOADING -> Text("${updateState.downloadPct}%", color = palette.textSecondary, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                    UpdatePhase.VERIFYING -> Text("Verify", color = palette.textSecondary, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                    else -> Unit
                }

                if (!isBusy) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .clickable { onDismiss(release.version) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Dismiss update",
                            tint = palette.textSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            if (isBusy) {
                if (phase == UpdatePhase.DOWNLOADING && updateState.totalBytes > 0L) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(CircleShape)
                            .background(palette.hairline),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth((updateState.downloadPct / 100f).coerceIn(0.02f, 1f))
                                .height(3.dp)
                                .clip(CircleShape)
                                .background(palette.pearlBg),
                        )
                    }
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(CircleShape),
                        color = palette.pearlBg,
                        trackColor = palette.hairline,
                        strokeCap = StrokeCap.Round,
                    )
                }
            }
        }
    }
}

private fun formatUpdateBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.0f KB", kb)
    val mb = kb / 1024.0
    return String.format(Locale.US, "%.1f MB", mb)
}

@Composable
internal fun CompactSetupBanner(
    missingCount: Int,
    nextLabel: String,
    onOpenSetup: () -> Unit,
) {
    val palette = HmosTheme.colors
    CelestialGlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        cornerRadius = 18.dp,
        accentRim = true,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpenSetup)
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(palette.pillSurface)
                    .border(0.8.dp, palette.hairline, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = palette.textPrimary,
                    modifier = Modifier.size(16.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Storage access needed",
                    color = palette.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                Text(
                    text = if (missingCount == 1) "Allow $nextLabel" else "$missingCount permissions left",
                    color = palette.textSecondary,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            PearlPrimaryButton(
                text = "Allow",
                height = 30.dp,
                onClick = onOpenSetup,
            )
        }
    }
}

@Composable
internal fun PairRequestBannerCard(
    request: PendingPairRequest,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
) {
    val palette = HmosTheme.colors
    val routeTag = if (request.peerLanIp.isNotBlank()) "Wi-Fi" else "Remote"
    CelestialGlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        cornerRadius = 18.dp,
        elevated = true,
        accentRim = true,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(palette.card)
                        .border(0.8.dp, palette.hairline, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Link,
                        contentDescription = null,
                        tint = palette.textPrimary,
                        modifier = Modifier.size(17.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (request.direction == "incoming") "${request.peerName} wants to pair" else "Waiting for ${request.peerName}...",
                        color = palette.textPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "$routeTag · Code ${request.code.replace("-", " ")}",
                        color = palette.textSecondary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
            if (request.direction == "incoming") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PearlPrimaryButton(
                        text = "Accept",
                        icon = Icons.Rounded.Check,
                        height = 36.dp,
                        modifier = Modifier.weight(1f),
                        onClick = onAccept,
                    )
                    QuietGlassButton(
                        text = "Decline",
                        icon = Icons.Rounded.Close,
                        height = 36.dp,
                        modifier = Modifier.weight(1f),
                        onClick = onDecline,
                    )
                }
            } else {
                QuietGlassButton(
                    text = "Cancel",
                    icon = Icons.Rounded.Close,
                    height = 34.dp,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onDecline,
                )
            }
        }
    }
}

@Composable
internal fun ActiveWebDropBanner(
    pin: String,
    remainingSec: Int,
    sharedCount: Int,
    onOpenQr: () -> Unit,
    onStop: () -> Unit,
) {
    val palette = HmosTheme.colors
    val formattedPin = if (pin.length == 6) "${pin.substring(0, 3)} ${pin.substring(3)}" else pin
    CelestialGlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clickable(onClick = onOpenQr),
        cornerRadius = 18.dp,
        elevated = true,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(palette.card)
                    .border(0.8.dp, palette.hairline, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.QrCode2,
                    contentDescription = "Web Drop",
                    tint = palette.textPrimary,
                    modifier = Modifier.size(17.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Web Drop · PIN $formattedPin",
                    color = palette.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = buildString {
                        append(formatCountdownMmSs(remainingSec))
                        append(" left")
                        if (sharedCount > 0) append(" · $sharedCount files")
                    },
                    color = palette.textSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            QuietGlassButton(
                text = "Stop",
                height = 30.dp,
                horizontalPadding = 10.dp,
                onClick = onStop,
            )
        }
    }
}

@Composable
internal fun ActiveGuestModeBanner(
    remainingSec: Int,
    onDisable: () -> Unit,
) {
    val palette = HmosTheme.colors
    CelestialGlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        cornerRadius = 16.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.WifiTethering,
                contentDescription = null,
                tint = palette.textPrimary,
                modifier = Modifier.size(17.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Guest access open",
                    color = palette.textPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                Text(
                    text = "${formatCountdownMmSs(remainingSec)} remaining",
                    color = palette.textSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                )
            }
            QuietGlassButton(
                text = "Turn Off",
                height = 28.dp,
                horizontalPadding = 10.dp,
                onClick = onDisable,
            )
        }
    }
}
