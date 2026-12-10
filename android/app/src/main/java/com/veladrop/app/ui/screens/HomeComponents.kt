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
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Nfc
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.veladrop.app.data.TransferHistoryItem
import com.veladrop.app.data.UpdatePhase
import com.veladrop.app.data.UpdateUiState
import com.veladrop.app.net.BleProximityStatus
import com.veladrop.app.net.NetworkUtils
import com.veladrop.app.net.NfcStatus
import com.veladrop.app.net.OfflineQrEncoder
import com.veladrop.app.net.QrEccLevel
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.protocol.PendingPairRequest
import com.veladrop.app.protocol.ProtocolConstants
import com.veladrop.app.ui.components.CelestialGlassCard
import com.veladrop.app.ui.components.CelestialPalette
import com.veladrop.app.ui.components.CelestialSwitch
import com.veladrop.app.ui.components.PearlPrimaryButton
import com.veladrop.app.ui.components.QuietGlassButton
import com.veladrop.app.ui.components.celestialGlassSurface
import com.veladrop.app.ui.components.celestialIslandSurface
import com.veladrop.app.ui.theme.HmosTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class PermissionStatusItem(
    val id: String,
    val label: String,
    val granted: Boolean,
    val description: String = "",
    val onGrant: () -> Unit,
)

@Composable
internal fun CelestialTransportStatusStrip(
    localServerRunning: Boolean,
    tailscaleIp: String,
    bleEnabled: Boolean,
    bleStatus: BleProximityStatus,
    nfcStatus: NfcStatus,
    onCopyTailscaleIp: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = HmosTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .celestialGlassSurface(cornerRadius = 15.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        StatusPillChip(
            label = "LAN",
            active = localServerRunning,
            dotColor = if (localServerRunning) palette.onlineDot else Color(0x38FFFFFF),
        )
        StripDivider()
        StatusPillChip(
            label = if (tailscaleIp.isNotBlank()) "Tailscale" else "Tailscale Off",
            active = tailscaleIp.isNotBlank(),
            dotColor = if (tailscaleIp.isNotBlank()) palette.onlineDot else Color(0x38FFFFFF),
            modifier = if (tailscaleIp.isNotBlank()) Modifier.clickable(onClick = onCopyTailscaleIp) else Modifier,
        )
        StripDivider()
        StatusPillChip(
            label = if (bleEnabled) "BLE ${bleStatus.label}" else "BLE Off",
            active = bleEnabled,
            dotColor = if (bleEnabled) palette.onlineDot else Color(0x38FFFFFF),
        )
        if (nfcStatus != NfcStatus.UNAVAILABLE) {
            StripDivider()
            val nfcReady = nfcStatus != NfcStatus.NFC_OFF
            StatusPillChip(
                label = if (nfcReady) "NFC" else "NFC Off",
                active = nfcReady,
                dotColor = if (nfcReady) palette.onlineDot else Color(0x38FFFFFF),
            )
        }
    }
}

@Composable
internal fun StatusPillChip(
    label: String,
    active: Boolean,
    dotColor: Color,
    modifier: Modifier = Modifier,
) {
    val palette = HmosTheme.colors
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .size(5.5.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
        Text(
            text = label,
            color = if (active) palette.textPrimary else palette.textSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun StripDivider() {
    Box(
        modifier = Modifier
            .width(1.dp)
            .height(11.dp)
            .background(HmosTheme.colors.hairline),
    )
}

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
        cornerRadius = 20.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 13.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Enable Vela Features",
                        color = palette.textPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "Optional permissions for floating drop portal and reliable background transfers.",
                        color = palette.textSecondary,
                        fontSize = 11.5.sp,
                        lineHeight = 15.sp,
                        maxLines = 2,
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
                    title = "Portal Overlay & Edge Quick Beam",
                    subtitle = overlayPerm.description.ifBlank {
                        "Show Celestial Portal and edge handle over other apps"
                    },
                    granted = overlayPerm.granted,
                    onClick = overlayPerm.onGrant,
                )
            }

            if (batteryPerm != null) {
                JitSetupFeatureRow(
                    title = "Unrestricted Background",
                    subtitle = batteryPerm.description.ifBlank {
                        "Keep receiving smoothly when screen is off"
                    },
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
    val rowShape = RoundedCornerShape(13.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .background(palette.backgroundElevated)
            .border(
                0.75.dp,
                if (granted) palette.onlineDot.copy(alpha = 0.20f) else palette.hairline,
                rowShape,
            )
            .clickable(enabled = !granted, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (granted) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = "Active",
                tint = palette.onlineDot,
                modifier = Modifier.size(16.dp),
            )
        } else {
            Box(
                modifier = Modifier
                    .size(16.dp)
                    .padding(3.dp)
                    .clip(CircleShape)
                    .background(Color(0x38FFFFFF)),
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
                lineHeight = 14.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = if (granted) "Active" else "Enable",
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
            if (size > 0L) "${formatUpdateBytes(size)} · SHA-256 verified" else "SHA-256 verified APK update"
        }
        UpdatePhase.DOWNLOADING -> {
            if (updateState.totalBytes > 0L) {
                "Downloading ${updateState.downloadPct}% · ${formatUpdateBytes(updateState.downloadedBytes)} / ${formatUpdateBytes(updateState.totalBytes)}"
            } else {
                "Downloading update..."
            }
        }
        UpdatePhase.VERIFYING -> "Verifying SHA-256 checksum..."
        UpdatePhase.READY_TO_INSTALL -> {
            if (updateState.needsInstallPermissionHint) {
                "Allow installs from Vela, then tap Install"
            } else {
                "SHA-256 verified. Ready to install"
            }
        }
        UpdatePhase.ERROR -> updateState.statusMessage?.takeIf { it.isNotBlank() } ?: "Update failed"
        else -> updateState.statusMessage.orEmpty()
    }

    CelestialGlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        cornerRadius = 20.dp,
        accentRim = true,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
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
                        .background(Color(0xFF232936))
                        .border(0.8.dp, Color(0x24FFFFFF), CircleShape),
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
                        text = "Vela v${release.version} available",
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
                        lineHeight = 14.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                when (phase) {
                    UpdatePhase.AVAILABLE -> {
                        PearlPrimaryButton(
                            text = "Update",
                            height = 30.dp,
                            onClick = onDownloadOrInstall,
                        )
                    }
                    UpdatePhase.READY_TO_INSTALL -> {
                        PearlPrimaryButton(
                            text = "Install",
                            height = 30.dp,
                            onClick = onDownloadOrInstall,
                        )
                    }
                    UpdatePhase.ERROR -> {
                        PearlPrimaryButton(
                            text = "Retry",
                            height = 30.dp,
                            onClick = onDownloadOrInstall,
                        )
                    }
                    UpdatePhase.DOWNLOADING -> {
                        Text(
                            text = "${updateState.downloadPct}%",
                            color = palette.textSecondary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    UpdatePhase.VERIFYING -> {
                        Text(
                            text = "Verify",
                            color = palette.textSecondary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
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
        cornerRadius = 20.dp,
        accentRim = true,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpenSetup)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF232936))
                    .border(0.8.dp, Color(0x24FFFFFF), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = palette.textPrimary,
                    modifier = Modifier.size(17.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Finish Vela setup",
                    color = palette.textPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                Text(
                    text = if (missingCount == 1) "Allow $nextLabel" else "$missingCount permissions remaining",
                    color = palette.textSecondary,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            PearlPrimaryButton(
                text = "Set up",
                height = 32.dp,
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
    val routeTag = if (request.peerLanIp.isNotBlank()) "LAN" else "Tailscale"
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .shadow(14.dp, RoundedCornerShape(22.dp), ambientColor = Color.Black.copy(alpha = 0.42f))
            .celestialIslandSurface(cornerRadius = 22.dp)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(CelestialPalette.QuietButtonBg),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Link, contentDescription = null, tint = CelestialPalette.IceCyanLight, modifier = Modifier.size(18.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (request.direction == "incoming") "${request.peerName} wants to pair" else "Waiting for ${request.peerName}…",
                    color = CelestialPalette.TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "$routeTag · ${request.code.replace("-", " ")}",
                    color = CelestialPalette.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
        if (request.direction == "incoming") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(99.dp))
                        .background(CelestialPalette.PearlPillBg)
                        .clickable(onClick = onAccept)
                        .padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Check, null, tint = CelestialPalette.PearlPillInk, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Accept", color = CelestialPalette.PearlPillInk, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(99.dp))
                        .background(CelestialPalette.QuietButtonBg)
                        .border(0.8.dp, CelestialPalette.QuietButtonBorder, RoundedCornerShape(99.dp))
                        .clickable(onClick = onDecline)
                        .padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Close, null, tint = CelestialPalette.QuietIcon, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Decline", color = CelestialPalette.TextPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(99.dp))
                    .background(CelestialPalette.QuietButtonBg)
                    .border(0.8.dp, CelestialPalette.QuietButtonBorder, RoundedCornerShape(99.dp))
                    .clickable(onClick = onDecline)
                    .padding(vertical = 7.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Close, null, tint = CelestialPalette.QuietIcon, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(5.dp))
                Text("Cancel", color = CelestialPalette.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
internal fun NearbyUnpairedRow(
    device: DeviceRecord,
    onPair: () -> Unit,
    onGuestSend: () -> Unit = {},
) {
    val palette = HmosTheme.colors
    val icon = when (device.kind) {
        "pc" -> Icons.Rounded.Computer
        "server" -> Icons.Rounded.CloudDone
        "phone" -> Icons.Rounded.Smartphone
        else -> Icons.Rounded.Devices
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onPair)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = device.name, tint = palette.textSecondary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = device.name,
                    color = palette.textPrimary,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (device.guestMode) {
                    Text(
                        text = "Guest",
                        color = palette.textSecondary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(palette.quietGlass)
                            .border(0.7.dp, palette.quietGlassBorder, RoundedCornerShape(6.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            Text(
                text = if (device.guestMode) "Nearby · Guest" else "Nearby",
                color = palette.textSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        if (device.guestMode) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                QuietGlassButton(
                    text = "Guest",
                    icon = Icons.AutoMirrored.Rounded.Send,
                    iconTint = palette.textPrimary,
                    height = 32.dp,
                    horizontalPadding = 10.dp,
                    onClick = onGuestSend,
                )
                QuietGlassButton(
                    text = "Pair",
                    height = 32.dp,
                    horizontalPadding = 12.dp,
                    onClick = onPair,
                )
            }
        } else {
            QuietGlassButton(
                text = "Pair",
                height = 32.dp,
                horizontalPadding = 14.dp,
                onClick = onPair,
            )
        }
    }
}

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
            color = Color(0xFF6E788A),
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
internal fun HmosDeviceRow(
    device: DeviceRecord,
    isActiveTarget: Boolean,
    isProximityLocked: Boolean = false,
    showNfcStickerAction: Boolean = false,
    onSelect: () -> Unit,
    onSendFile: () -> Unit,
    onSendFolder: () -> Unit = {},
    onSendClip: () -> Unit,
    onWriteNfcSticker: () -> Unit = {},
    onUnpair: () -> Unit,
) {
    val palette = HmosTheme.colors
    val icon = when (device.kind) {
        "pc" -> Icons.Rounded.Computer
        "server" -> Icons.Rounded.CloudDone
        "phone" -> Icons.Rounded.Smartphone
        else -> Icons.Rounded.Devices
    }
    val isTailscaleRoute = device.route == ProtocolConstants.VIA_DIRECT_TAILSCALE ||
        (device.lanIp.isBlank() && device.tailscaleIp.isNotBlank())
    val routeLabel = if (isTailscaleRoute) "Tailscale" else "LAN"

    if (!device.online) {
        // Offline paired device: dimmed ~46% opacity, clean "Offline" right label, ZERO disabled buttons
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onUnpair)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = device.name,
                tint = palette.textMuted,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = device.name,
                color = palette.textPrimary.copy(alpha = 0.46f),
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = "Offline",
                color = palette.textMuted,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
        }
        return
    }

    // Online paired device: crisp #1E2330 highlight on active portal target, emerald dot LAN/Tailscale, tidy actions
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (isActiveTarget) palette.pillSurface else Color.Transparent)
            .clickable(onClick = onSelect)
            .padding(horizontal = 12.dp, vertical = 11.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = device.name,
                tint = palette.textPrimary,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = device.name,
                    color = palette.textPrimary,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(palette.onlineDot),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = routeLabel,
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            if (isActiveTarget) {
                Text(
                    text = "Portal",
                    color = palette.accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    softWrap = false,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(palette.quietGlass)
                        .border(0.8.dp, palette.quietGlassBorder, RoundedCornerShape(8.dp))
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                )
                Spacer(Modifier.width(6.dp))
            }
            if (showNfcStickerAction) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onWriteNfcSticker),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Nfc,
                        contentDescription = "Write Sticker",
                        tint = palette.textSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onUnpair),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.LinkOff,
                    contentDescription = "Unpair",
                    tint = palette.textSecondary,
                    modifier = Modifier.size(15.dp),
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            PearlPrimaryButton(
                text = "File",
                icon = Icons.Rounded.AttachFile,
                height = 35.dp,
                modifier = Modifier.weight(1f),
                onClick = onSendFile,
            )
            QuietGlassButton(
                text = "Folder",
                icon = Icons.Rounded.Folder,
                height = 35.dp,
                horizontalPadding = 10.dp,
                modifier = Modifier.weight(1f),
                onClick = onSendFolder,
            )
            QuietGlassButton(
                text = "Clipboard",
                icon = Icons.Rounded.ContentPaste,
                height = 35.dp,
                horizontalPadding = 10.dp,
                modifier = Modifier.weight(1.18f),
                onClick = onSendClip,
            )
        }
    }
}

@Composable
internal fun HmosToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = HmosTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (checked) palette.textPrimary else palette.textSecondary,
            modifier = Modifier.size(19.dp),
        )
        Spacer(Modifier.width(13.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = palette.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = palette.textSecondary, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(10.dp))
        CelestialSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}

@Composable
internal fun PermissionStripCard(permissions: List<PermissionStatusItem>) {
    val palette = HmosTheme.colors
    CelestialGlassCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 22.dp,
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
                        val tint = if (perm.granted) palette.onlineDot else palette.queueText
                        val tileShape = RoundedCornerShape(14.dp)
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .clip(tileShape)
                                .background(palette.backgroundElevated)
                                .border(
                                    0.7.dp,
                                    if (perm.granted) palette.onlineDot.copy(alpha = 0.22f) else palette.hairline,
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
        ProtocolConstants.VIA_DIRECT_LAN -> "LAN"
        ProtocolConstants.VIA_DIRECT_TAILSCALE -> "Tailscale"
        ProtocolConstants.VIA_HOMESERVER_VAULT -> "Vault"
        else -> item.via
    }
    val folderHint = item.savedFolder?.let { " · $it" }.orEmpty()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(palette.pillSurface)
                .border(0.7.dp, palette.hairline, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (item.direction == "out") Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward,
                contentDescription = item.direction,
                tint = when {
                    !item.ok -> palette.error
                    item.direction == "out" -> palette.accentSoft
                    else -> palette.onlineDot
                },
                modifier = Modifier.size(18.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.filename,
                color = palette.textPrimary,
                fontSize = 14.sp,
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
                color = if (item.ok) palette.accentSoft else palette.error,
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
        cornerRadius = 20.dp,
        elevated = true,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF232936))
                    .border(0.8.dp, Color(0x24FFFFFF), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.QrCode2,
                    contentDescription = "Web Drop",
                    tint = palette.accentSoft,
                    modifier = Modifier.size(18.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Web Drop active · PIN $formattedPin",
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
                        if (sharedCount > 0) append(" · $sharedCount staged")
                        append(" · Tap for QR")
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
internal fun OfflineQrCanvas(
    content: String,
    modifier: Modifier = Modifier,
) {
    val matrix = remember(content) {
        runCatching { OfflineQrEncoder.encode(content, QrEccLevel.L) }.getOrNull()
    }
    Canvas(modifier = modifier) {
        if (matrix == null) return@Canvas
        val quiet = 2
        val totalModules = matrix.size + quiet * 2
        val cell = size.minDimension / totalModules.toFloat()
        val offsetX = (size.width - cell * totalModules) * 0.5f
        val offsetY = (size.height - cell * totalModules) * 0.5f
        val ink = Color(0xFF05070D)
        for (y in 0 until matrix.size) {
            for (x in 0 until matrix.size) {
                if (matrix.isDark(x, y)) {
                    drawRect(
                        color = ink,
                        topLeft = Offset(offsetX + (x + quiet) * cell, offsetY + (y + quiet) * cell),
                        size = Size(cell + 0.5f, cell + 0.5f),
                    )
                }
            }
        }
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
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (highlighted) palette.pillSurface else Color.Transparent)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = desc,
            tint = if (highlighted) palette.onlineDot else palette.textSecondary,
            modifier = Modifier.size(20.dp),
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
            .background(palette.backgroundElevated),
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
                .height(58.dp)
                .padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            HmosBottomNavItem(
                icon = Icons.Rounded.Devices,
                label = "Devices",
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
            modifier = Modifier.size(18.dp),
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
