package com.veladrop.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.veladrop.app.data.QuickBeamItem
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.protocol.ProtocolConstants
import com.veladrop.app.ui.components.ActiveSuctionAnim
import com.veladrop.app.ui.components.CelestialGlassCard
import com.veladrop.app.ui.components.DragPortalState
import com.veladrop.app.ui.components.PearlPrimaryButton
import com.veladrop.app.ui.components.QuickDragMediaStrip
import com.veladrop.app.ui.components.QuietGlassButton
import com.veladrop.app.ui.haptics.VelaHaptics
import com.veladrop.app.ui.theme.HmosTheme

internal fun deviceKindIcon(kind: String): ImageVector = when (kind) {
    "pc" -> Icons.Rounded.Computer
    "server" -> Icons.Rounded.CloudDone
    "phone" -> Icons.Rounded.Smartphone
    else -> Icons.Rounded.Devices
}

internal fun plainDeviceStatus(device: DeviceRecord, isProximityLocked: Boolean): String {
    if (!device.online) return "Offline"
    if (isProximityLocked) return "Ready nearby"
    val isRemote = device.route == ProtocolConstants.VIA_DIRECT_TAILSCALE ||
        (device.lanIp.isBlank() && device.tailscaleIp.isNotBlank())
    return if (isRemote) "Ready remotely" else "Ready on Wi-Fi"
}

@Composable
internal fun ActiveDeviceHeroCard(
    pairedPeers: List<DeviceRecord>,
    activeTargetId: String?,
    proximityLockedDeviceId: String?,
    haptics: VelaHaptics,
    onSelectActiveTarget: (DeviceRecord) -> Unit,
    onInspectDevice: (DeviceRecord) -> Unit,
    onSendFile: (DeviceRecord) -> Unit,
    onSendFolder: (DeviceRecord) -> Unit,
    onSendClip: (DeviceRecord) -> Unit,
    onOpenPairByIp: () -> Unit,
) {
    val palette = HmosTheme.colors
    val onlinePeers = remember(pairedPeers) { pairedPeers.filter { it.online } }
    val offlinePeers = remember(pairedPeers) { pairedPeers.filter { !it.online } }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (pairedPeers.isEmpty()) {
            CelestialGlassCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 20.dp,
                elevated = true,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(palette.card)
                                .border(0.8.dp, palette.hairline, RoundedCornerShape(12.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Devices,
                                contentDescription = null,
                                tint = palette.textSecondary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "No paired devices",
                                color = palette.textPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "Open Vela on your PC or pair by address",
                                color = palette.textSecondary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    PearlPrimaryButton(
                        text = "Add Device",
                        icon = Icons.Rounded.Link,
                        height = 38.dp,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = onOpenPairByIp,
                    )
                }
            }
            return
        }

        val activeDevice = remember(pairedPeers, onlinePeers, activeTargetId) {
            onlinePeers.firstOrNull { it.deviceId == activeTargetId }
                ?: onlinePeers.firstOrNull()
                ?: pairedPeers.firstOrNull { it.deviceId == activeTargetId }
                ?: pairedPeers.first()
        }
        val switchPool = if (onlinePeers.size > 1) onlinePeers else emptyList()
        val activeIndex = switchPool.indexOfFirst { it.deviceId == activeDevice.deviceId }.coerceAtLeast(0)
        var swipeAccum by remember(activeDevice.deviceId) { mutableFloatStateOf(0f) }

        fun cycleDevice(delta: Int) {
            if (switchPool.size <= 1) return
            val nextIdx = (activeIndex + delta + switchPool.size) % switchPool.size
            haptics.hoverTick()
            onSelectActiveTarget(switchPool[nextIdx])
        }

        CelestialGlassCard(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(switchPool) {
                    if (switchPool.size <= 1) return@pointerInput
                    detectHorizontalDragGestures(
                        onDragStart = { swipeAccum = 0f },
                        onHorizontalDrag = { _, dragAmount -> swipeAccum += dragAmount },
                        onDragEnd = {
                            if (swipeAccum <= -56f) {
                                cycleDevice(1)
                            } else if (swipeAccum >= 56f) {
                                cycleDevice(-1)
                            }
                            swipeAccum = 0f
                        },
                        onDragCancel = { swipeAccum = 0f },
                    )
                },
            cornerRadius = 20.dp,
            elevated = true,
            accentRim = activeDevice.online,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(RoundedCornerShape(13.dp))
                            .background(palette.card)
                            .border(0.8.dp, palette.hairline, RoundedCornerShape(13.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = deviceKindIcon(activeDevice.kind),
                            contentDescription = activeDevice.name,
                            tint = if (activeDevice.online) palette.textPrimary else palette.textMuted,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clickable {
                                if (switchPool.size > 1) cycleDevice(1) else onInspectDevice(activeDevice)
                            },
                    ) {
                        Text(
                            text = activeDevice.name,
                            color = palette.textPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(if (activeDevice.online) palette.onlineDot else palette.textMuted),
                            )
                            Text(
                                text = plainDeviceStatus(
                                    activeDevice,
                                    proximityLockedDeviceId == activeDevice.deviceId,
                                ),
                                color = palette.textSecondary,
                                fontSize = 12.sp,
                                maxLines = 1,
                            )
                        }
                    }

                    if (switchPool.size > 1) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(palette.card)
                                .border(0.8.dp, palette.hairline, RoundedCornerShape(999.dp))
                                .clickable { cycleDevice(1) }
                                .padding(horizontal = 9.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SwapHoriz,
                                contentDescription = "Switch device",
                                tint = palette.textSecondary,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = "${activeIndex + 1}/${switchPool.size}",
                                color = palette.textSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.card)
                            .border(0.8.dp, palette.hairline, RoundedCornerShape(10.dp))
                            .clickable { onInspectDevice(activeDevice) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Info,
                            contentDescription = "Device details",
                            tint = palette.textSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }

                if (activeDevice.online) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PearlPrimaryButton(
                            text = "Send Files",
                            icon = Icons.Rounded.AttachFile,
                            height = 38.dp,
                            modifier = Modifier.weight(1.18f),
                            onClick = { onSendFile(activeDevice) },
                        )
                        QuietGlassButton(
                            text = "Clipboard",
                            icon = Icons.Rounded.ContentPaste,
                            height = 38.dp,
                            horizontalPadding = 10.dp,
                            modifier = Modifier.weight(1.06f),
                            onClick = {
                                haptics.suctionThud()
                                onSendClip(activeDevice)
                            },
                        )
                        QuietGlassButton(
                            text = "Folder",
                            icon = Icons.Rounded.Folder,
                            height = 38.dp,
                            horizontalPadding = 10.dp,
                            modifier = Modifier.weight(0.92f),
                            onClick = { onSendFolder(activeDevice) },
                        )
                    }
                } else {
                    Text(
                        text = "Open Vela on ${activeDevice.name} to send files",
                        color = palette.textMuted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // Folded offline devices row (excludes the device already shown in Hero when all are offline)
        val foldedOffline = remember(offlinePeers, activeDevice) {
            offlinePeers.filter { it.deviceId != activeDevice.deviceId }
        }
        if (foldedOffline.isNotEmpty()) {
            OfflineDevicesAccordion(
                offlinePeers = foldedOffline,
                onInspectDevice = onInspectDevice,
            )
        }
    }
}

@Composable
private fun OfflineDevicesAccordion(
    offlinePeers: List<DeviceRecord>,
    onInspectDevice: (DeviceRecord) -> Unit,
) {
    val palette = HmosTheme.colors
    var expanded by remember { mutableStateOf(false) }

    CelestialGlassCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 15.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Offline (${offlinePeers.size})",
                color = palette.textSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
            Icon(
                imageVector = if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                contentDescription = if (expanded) "Collapse offline" else "Expand offline",
                tint = palette.textMuted,
                modifier = Modifier.size(18.dp),
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(modifier = Modifier.fillMaxWidth()) {
                offlinePeers.forEach { dev ->
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 14.dp),
                        thickness = 0.6.dp,
                        color = palette.hairline,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onInspectDevice(dev) }
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = deviceKindIcon(dev.kind),
                            contentDescription = dev.name,
                            tint = palette.textMuted,
                            modifier = Modifier.size(17.dp),
                        )
                        Text(
                            text = dev.name,
                            color = palette.textSecondary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = "Details",
                            tint = palette.textMuted,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ContinuityHubSection(
    continuityPc: DeviceRecord,
    haptics: VelaHaptics,
    onLaunchRemoteDesktop: (DeviceRecord) -> Unit,
    onOpenTrackpadRemote: (DeviceRecord) -> Unit,
    onLaunchContinuityWebcam: (DeviceRecord) -> Unit,
    onLaunchContinuityCapture: (DeviceRecord, String) -> Unit,
    onOpenSendTab: (DeviceRecord) -> Unit,
) {
    val palette = HmosTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SectionHeader("Continuity", continuityPc.name)
        CelestialGlassCard(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 18.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(13.dp))
                        .background(palette.pillSurface)
                        .border(0.8.dp, palette.hairline, RoundedCornerShape(13.dp))
                        .clickable {
                            haptics.hoverTick()
                            onLaunchRemoteDesktop(continuityPc)
                        }
                        .padding(horizontal = 13.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DesktopWindows,
                            contentDescription = null,
                            tint = palette.textPrimary,
                            modifier = Modifier.size(19.dp),
                        )
                        Column {
                            Text(
                                text = "Remote PC",
                                color = palette.textPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                            Text(
                                text = "Full screen control",
                                color = palette.textSecondary,
                                fontSize = 11.sp,
                                maxLines = 1,
                            )
                        }
                    }
                    Text(
                        text = "Open",
                        color = palette.textPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(palette.card)
                            .border(0.8.dp, palette.hairline, RoundedCornerShape(999.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ContinuityHubTile(
                        modifier = Modifier.weight(1f),
                        label = "Trackpad",
                        icon = Icons.Rounded.TouchApp,
                        onClick = {
                            haptics.hoverTick()
                            onOpenTrackpadRemote(continuityPc)
                        },
                    )
                    ContinuityHubTile(
                        modifier = Modifier.weight(1f),
                        label = "Live Webcam",
                        icon = Icons.Rounded.Videocam,
                        onClick = {
                            haptics.hoverTick()
                            onLaunchContinuityWebcam(continuityPc)
                        },
                    )
                    ContinuityHubTile(
                        modifier = Modifier.weight(1f),
                        label = "Send Tab",
                        icon = Icons.Rounded.Link,
                        onClick = {
                            haptics.hoverTick()
                            onOpenSendTab(continuityPc)
                        },
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ContinuityHubTile(
                        modifier = Modifier.weight(1f),
                        label = "Snap Photo",
                        icon = Icons.Rounded.CameraAlt,
                        onClick = {
                            haptics.hoverTick()
                            onLaunchContinuityCapture(continuityPc, "photo")
                        },
                    )
                    ContinuityHubTile(
                        modifier = Modifier.weight(1f),
                        label = "Scan Doc",
                        icon = Icons.Rounded.DocumentScanner,
                        onClick = {
                            haptics.hoverTick()
                            onLaunchContinuityCapture(continuityPc, "document")
                        },
                    )
                    ContinuityHubTile(
                        modifier = Modifier.weight(1f),
                        label = "Sketch",
                        icon = Icons.Rounded.Draw,
                        onClick = {
                            haptics.hoverTick()
                            onLaunchContinuityCapture(continuityPc, "sketch")
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun DragUpStripCard(
    quickItems: List<QuickBeamItem>,
    pairedPeers: List<DeviceRecord>,
    portalState: DragPortalState,
    haptics: VelaHaptics,
    onOpenQuickSheet: () -> Unit,
    onQuickTapItem: (QuickBeamItem) -> Unit,
    onBeamQuickItem: (QuickBeamItem, DeviceRecord) -> Unit,
) {
    val palette = HmosTheme.colors
    CelestialGlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        cornerRadius = 18.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 12.dp, top = 12.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowUp,
                    contentDescription = null,
                    tint = palette.textPrimary,
                    modifier = Modifier.size(18.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Drag Up to Send",
                        color = palette.textPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "Hold & glide up",
                        color = palette.textSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                    )
                }
            }
            QuietGlassButton(
                text = "Quick Sheet",
                height = 29.dp,
                horizontalPadding = 10.dp,
                onClick = onOpenQuickSheet,
            )
        }

        if (quickItems.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.pillSurface)
                    .padding(horizontal = 12.dp, vertical = 11.dp),
            ) {
                Text(
                    text = "Recent photos and clipboard items appear here.",
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                    maxLines = 2,
                )
            }
        } else {
            QuickDragMediaStrip(
                items = quickItems,
                devices = pairedPeers,
                portalState = portalState,
                haptics = haptics,
                contentPadding = PaddingValues(horizontal = 12.dp),
                onQuickTapItem = onQuickTapItem,
                onDropToTarget = { item, target, releasePos, thumb ->
                    val targetCenter = portalState.bubbleCenters[target.deviceId]
                        ?: Offset(portalState.rootSize.width * 0.5f, 220f)
                    haptics.suctionThud()
                    portalState.suctionAnim = ActiveSuctionAnim(
                        item = item,
                        target = target,
                        originPx = releasePos,
                        targetPx = targetCenter,
                        thumb = thumb,
                    )
                    onBeamQuickItem(item, target)
                },
            )
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
internal fun NearbyDevicesSection(
    nearbyPeers: List<DeviceRecord>,
    onPair: (DeviceRecord) -> Unit,
    onGuestSend: (DeviceRecord) -> Unit,
    onOpenPairByIp: () -> Unit,
) {
    val palette = HmosTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "NEARBY",
                color = palette.textMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.8.sp,
            )
            QuietGlassButton(
                text = "Pair by Address",
                icon = Icons.Rounded.Link,
                iconTint = palette.textSecondary,
                height = 29.dp,
                horizontalPadding = 10.dp,
                onClick = onOpenPairByIp,
            )
        }

        if (nearbyPeers.isEmpty()) {
            CelestialGlassCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 15.dp,
            ) {
                Text(
                    text = "Looking for nearby Vela devices...",
                    color = palette.textMuted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                )
            }
        } else {
            CelestialGlassCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 18.dp,
            ) {
                nearbyPeers.forEachIndexed { idx, peer ->
                    NearbyPeerRow(
                        device = peer,
                        onPair = { onPair(peer) },
                        onGuestSend = { onGuestSend(peer) },
                    )
                    if (idx < nearbyPeers.lastIndex) {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 14.dp),
                            thickness = 0.6.dp,
                            color = palette.hairline,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NearbyPeerRow(
    device: DeviceRecord,
    onPair: () -> Unit,
    onGuestSend: () -> Unit,
) {
    val palette = HmosTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onPair)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = deviceKindIcon(device.kind),
            contentDescription = device.name,
            tint = palette.textSecondary,
            modifier = Modifier.size(19.dp),
        )
        Spacer(Modifier.width(11.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = device.name,
                color = palette.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (device.guestMode) "Guest ready" else "Tap to pair",
                color = palette.textSecondary,
                fontSize = 11.5.sp,
                maxLines = 1,
            )
        }
        Spacer(Modifier.width(8.dp))
        if (device.guestMode) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                QuietGlassButton(
                    text = "Send",
                    icon = Icons.AutoMirrored.Rounded.Send,
                    height = 31.dp,
                    horizontalPadding = 10.dp,
                    onClick = onGuestSend,
                )
                PearlPrimaryButton(
                    text = "Pair",
                    height = 31.dp,
                    onClick = onPair,
                )
            }
        } else {
            QuietGlassButton(
                text = "Pair",
                height = 31.dp,
                horizontalPadding = 13.dp,
                onClick = onPair,
            )
        }
    }
}
