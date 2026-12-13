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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Nfc
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.veladrop.app.data.PendingGuestRequest
import com.veladrop.app.data.QuickBeamItem
import com.veladrop.app.net.NetworkUtils
import com.veladrop.app.net.NfcPairUriCodec
import com.veladrop.app.net.NfcStatus
import com.veladrop.app.net.WebDropUiState
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.protocol.ProtocolConstants
import com.veladrop.app.ui.components.CelestialDialog
import com.veladrop.app.ui.components.CelestialTextField
import com.veladrop.app.ui.components.PearlPrimaryButton
import com.veladrop.app.ui.components.QuietGlassButton
import com.veladrop.app.ui.haptics.VelaHaptics
import com.veladrop.app.ui.theme.HmosTheme

@Composable
internal fun GuidedPermissionDialog(
    permissions: List<PermissionStatusItem>,
    onDismiss: () -> Unit,
) {
    val palette = HmosTheme.colors
    val nextMissing = permissions.firstOrNull { !it.granted }
    CelestialDialog(
        onDismissRequest = onDismiss,
        title = "Set up Vela",
        subtitle = "Optional permissions for floating drop portal and smooth delivery.",
        actions = {
            QuietGlassButton(text = "Later", height = 36.dp, onClick = onDismiss)
            if (nextMissing != null) {
                PearlPrimaryButton(
                    text = "Allow ${nextMissing.label}",
                    height = 36.dp,
                    onClick = { nextMissing.onGrant() },
                )
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            permissions.forEach { perm ->
                val rowShape = RoundedCornerShape(13.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(rowShape)
                        .background(palette.pillSurface)
                        .border(
                            0.75.dp,
                            if (perm.granted) palette.liquidRimTop else palette.hairline,
                            rowShape,
                        )
                        .clickable(enabled = !perm.granted) { perm.onGrant() }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = if (perm.granted) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
                        contentDescription = perm.label,
                        tint = if (perm.granted) palette.textPrimary else palette.textSecondary,
                        modifier = Modifier.size(17.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = perm.label,
                            color = palette.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (perm.description.isNotBlank()) {
                            Text(
                                text = perm.description,
                                color = palette.textSecondary,
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
                            )
                        }
                    }
                    Text(
                        text = if (perm.granted) "On" else "Allow",
                        color = if (perm.granted) palette.textSecondary else palette.textPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
internal fun TapToPickTargetDialog(
    item: QuickBeamItem,
    pairedPeers: List<DeviceRecord>,
    haptics: VelaHaptics,
    onBeamQuickItem: (QuickBeamItem, DeviceRecord) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = HmosTheme.colors
    CelestialDialog(
        onDismissRequest = onDismiss,
        title = "Send \"${item.label}\"",
        subtitle = "Choose a paired device.",
        actions = {
            QuietGlassButton(text = "Cancel", height = 36.dp, onClick = onDismiss)
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            pairedPeers.forEach { dev ->
                val shape = RoundedCornerShape(13.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(palette.pillSurface)
                        .border(0.75.dp, palette.hairline, shape)
                        .clickable {
                            onDismiss()
                            haptics.suctionThud()
                            onBeamQuickItem(item, dev)
                        }
                        .padding(horizontal = 13.dp, vertical = 11.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(if (dev.online) palette.onlineDot else palette.textMuted),
                        )
                        Text(
                            text = dev.name,
                            color = palette.textPrimary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = if (dev.online) "Online" else "Offline",
                        color = if (dev.online) palette.textPrimary else palette.textMuted,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }
}

@Composable
internal fun PairByIpDialog(
    onPairByIp: (address: String, onResult: (ok: Boolean, msg: String) -> Unit) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = HmosTheme.colors
    var ipInput by remember { mutableStateOf("") }
    var probing by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    CelestialDialog(
        onDismissRequest = { if (!probing) onDismiss() },
        title = "Pair by Address",
        subtitle = "Enter a local Wi-Fi or Tailscale IP address.",
        actions = {
            QuietGlassButton(
                text = "Cancel",
                enabled = !probing,
                height = 36.dp,
                onClick = onDismiss,
            )
            PearlPrimaryButton(
                text = if (probing) "Connecting..." else "Pair",
                enabled = !probing && ipInput.trim().isNotEmpty(),
                height = 36.dp,
                onClick = {
                    probing = true
                    errorMsg = null
                    onPairByIp(ipInput) { ok, msg ->
                        probing = false
                        if (ok) {
                            onDismiss()
                        } else {
                            errorMsg = msg
                        }
                    }
                },
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CelestialTextField(
                value = ipInput,
                onValueChange = {
                    ipInput = it
                    errorMsg = null
                },
                label = "IP or IP:port",
                placeholder = "100.x.y.z",
                enabled = !probing,
            )
            if (probing) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = palette.textPrimary,
                    )
                    Text(
                        text = "Looking for Vela device...",
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            } else if (!errorMsg.isNullOrBlank()) {
                Text(
                    text = errorMsg.orEmpty(),
                    color = palette.error,
                    fontSize = 12.sp,
                )
            }
        }
    }
}

@Composable
internal fun DeviceDetailsDialog(
    device: DeviceRecord,
    showNfcStickerAction: Boolean,
    onSendTab: () -> Unit,
    onWriteNfcSticker: () -> Unit,
    onRequestUnpair: () -> Unit,
    onCopyText: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = HmosTheme.colors
    val routeName = when {
        !device.online -> "Offline"
        device.route == ProtocolConstants.VIA_DIRECT_TAILSCALE ||
            (device.lanIp.isBlank() && device.tailscaleIp.isNotBlank()) -> "Tailscale"
        else -> "Local Wi-Fi (LAN)"
    }
    val shape = RoundedCornerShape(13.dp)

    CelestialDialog(
        onDismissRequest = onDismiss,
        title = device.name,
        subtitle = if (device.online) "Paired device online" else "Paired device offline",
        actions = {
            QuietGlassButton(text = "Close", height = 36.dp, onClick = onDismiss)
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 4.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(palette.pillSurface)
                    .border(0.75.dp, palette.hairline, shape),
            ) {
                DetailInfoRow("Route", routeName)
                if (device.lanIp.isNotBlank()) {
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 12.dp), thickness = 0.6.dp, color = palette.hairline)
                    DetailInfoRow("LAN Address", "${device.lanIp}:${device.httpPort}", onCopy = { onCopyText(device.lanIp) })
                }
                if (device.tailscaleIp.isNotBlank()) {
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 12.dp), thickness = 0.6.dp, color = palette.hairline)
                    DetailInfoRow("Tailscale IP", device.tailscaleIp, onCopy = { onCopyText(device.tailscaleIp) })
                }
            }

            if (device.kind.equals("pc", ignoreCase = true) && device.online) {
                QuietGlassButton(
                    text = "Send Browser Tab",
                    icon = Icons.Rounded.Link,
                    height = 36.dp,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        onDismiss()
                        onSendTab()
                    },
                )
            }

            if (showNfcStickerAction) {
                QuietGlassButton(
                    text = "Write NFC Sticker",
                    icon = Icons.Rounded.Nfc,
                    height = 36.dp,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        onDismiss()
                        onWriteNfcSticker()
                    },
                )
            }

            QuietGlassButton(
                text = "Unpair Device",
                icon = Icons.Rounded.LinkOff,
                iconTint = palette.error,
                textColor = palette.error,
                height = 36.dp,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    onDismiss()
                    onRequestUnpair()
                },
            )
        }
    }
}

@Composable
private fun DetailInfoRow(
    label: String,
    value: String,
    onCopy: (() -> Unit)? = null,
) {
    val palette = HmosTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = onCopy != null) { onCopy?.invoke() }
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            color = palette.textSecondary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = value,
                color = palette.textPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (onCopy != null) {
                Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = "Copy",
                    tint = palette.textMuted,
                    modifier = Modifier.size(13.dp),
                )
            }
        }
    }
}

@Composable
internal fun WebDropQrDialog(
    myLanIp: String,
    myTailscaleIp: String,
    localHttpPort: Int,
    webDropState: WebDropUiState,
    webDropRemainingSec: Int,
    onStartWebDrop: () -> Unit,
    onStopWebDrop: () -> Unit,
    onPickWebDropFiles: () -> Unit,
    onRemoveWebDropFile: (String) -> Unit,
    onCopyText: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = HmosTheme.colors
    val hasTailscale = myTailscaleIp.isNotBlank()
    var useTailscale by remember(myLanIp, myTailscaleIp) {
        mutableStateOf(myLanIp.isBlank() && myTailscaleIp.isNotBlank())
    }
    val effectiveTailscale = hasTailscale && (useTailscale || myLanIp.isBlank())
    val activeHost = if (effectiveTailscale) {
        myTailscaleIp
    } else {
        myLanIp.ifBlank { myTailscaleIp.ifBlank { "127.0.0.1" } }
    }
    val dropBaseUrl = "http://$activeHost:$localHttpPort/drop"
    val dropQrUrl = if (webDropState.pin.isNotBlank()) "$dropBaseUrl?pin=${webDropState.pin}" else dropBaseUrl
    val formattedPin = if (webDropState.pin.length == 6) {
        "${webDropState.pin.substring(0, 3)} ${webDropState.pin.substring(3)}"
    } else {
        webDropState.pin
    }

    CelestialDialog(
        onDismissRequest = onDismiss,
        title = "Web Drop",
        subtitle = if (webDropState.active) {
            if (effectiveTailscale) "Scan from any Tailscale browser." else "Scan on the same Wi-Fi, no app needed."
        } else {
            "Temporary 15-minute browser drop page."
        },
        actions = {
            if (webDropState.active) {
                QuietGlassButton(
                    text = "Stop",
                    height = 36.dp,
                    onClick = {
                        onStopWebDrop()
                        onDismiss()
                    },
                )
                PearlPrimaryButton(
                    text = "Done",
                    height = 36.dp,
                    onClick = onDismiss,
                )
            } else {
                QuietGlassButton(text = "Close", height = 36.dp, onClick = onDismiss)
                PearlPrimaryButton(
                    text = "Start Web Drop",
                    height = 36.dp,
                    onClick = onStartWebDrop,
                )
            }
        },
    ) {
        if (webDropState.active) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(palette.pearlBg)
                        .padding(10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    OfflineQrCanvas(
                        content = dropQrUrl,
                        modifier = Modifier.size(180.dp),
                    )
                }

                if (hasTailscale) {
                    val segShape = RoundedCornerShape(12.dp)
                    val pillShape = RoundedCornerShape(9.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(segShape)
                            .background(palette.pillSurface)
                            .border(0.75.dp, palette.hairline, segShape)
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        val lanSelected = !effectiveTailscale
                        val lanEnabled = myLanIp.isNotBlank()
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(pillShape)
                                .background(if (lanSelected) palette.pearlBg else Color.Transparent)
                                .clickable(enabled = lanEnabled) { useTailscale = false }
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "LAN",
                                color = when {
                                    lanSelected -> palette.pearlInk
                                    lanEnabled -> palette.textSecondary
                                    else -> palette.textMuted
                                },
                                fontSize = 12.sp,
                                fontWeight = if (lanSelected) FontWeight.SemiBold else FontWeight.Medium,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(pillShape)
                                .background(if (effectiveTailscale) palette.pearlBg else Color.Transparent)
                                .clickable { useTailscale = true }
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "Tailscale",
                                color = if (effectiveTailscale) palette.pearlInk else palette.textSecondary,
                                fontSize = 12.sp,
                                fontWeight = if (effectiveTailscale) FontWeight.SemiBold else FontWeight.Medium,
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(13.dp))
                        .background(palette.pillSurface)
                        .border(0.75.dp, palette.hairline, RoundedCornerShape(13.dp))
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("PIN", color = palette.textSecondary, fontSize = 10.5.sp)
                        Text(
                            text = formattedPin,
                            color = palette.textPrimary,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 2.sp,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(palette.card)
                            .border(0.75.dp, palette.hairline, RoundedCornerShape(999.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = "${formatCountdownMmSs(webDropRemainingSec)} left",
                            color = palette.textPrimary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(13.dp))
                        .background(palette.pillSurface)
                        .border(0.75.dp, palette.hairline, RoundedCornerShape(13.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = dropBaseUrl,
                        color = palette.textPrimary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    QuietGlassButton(
                        text = "Copy",
                        icon = Icons.Rounded.ContentCopy,
                        height = 30.dp,
                        horizontalPadding = 10.dp,
                        onClick = { onCopyText(dropQrUrl) },
                    )
                }

                QuietGlassButton(
                    text = "Share File to Browser",
                    icon = Icons.Rounded.UploadFile,
                    height = 38.dp,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onPickWebDropFiles,
                )

                if (webDropState.sharedFiles.isNotEmpty()) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Shared (${webDropState.sharedFiles.size})",
                                color = palette.textSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "Clear all",
                                color = palette.textSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable {
                                        webDropState.sharedFiles.forEach { onRemoveWebDropFile(it.id) }
                                    }
                                    .padding(horizontal = 5.dp, vertical = 2.dp),
                            )
                        }
                        webDropState.sharedFiles.forEach { file ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(palette.pillSurface)
                                    .border(0.6.dp, palette.hairline, RoundedCornerShape(12.dp))
                                    .padding(start = 10.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = file.name,
                                        color = palette.textPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = NetworkUtils.formatBytes(file.sizeBytes),
                                        color = palette.textSecondary,
                                        fontSize = 10.5.sp,
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(CircleShape)
                                        .clickable { onRemoveWebDropFile(file.id) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Remove",
                                        tint = palette.textSecondary,
                                        modifier = Modifier.size(15.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun GuestRequestFallbackDialog(
    request: PendingGuestRequest,
    onRespondGuestRequest: (transferId: String, accepted: Boolean) -> Unit,
) {
    val palette = HmosTheme.colors
    CelestialDialog(
        onDismissRequest = { onRespondGuestRequest(request.transferId, false) },
        title = "${request.fromName} (Guest)",
        subtitle = "One-time file request. Device will not be paired.",
        actions = {
            QuietGlassButton(
                text = "Decline",
                height = 36.dp,
                onClick = { onRespondGuestRequest(request.transferId, false) },
            )
            PearlPrimaryButton(
                text = "Accept",
                icon = Icons.Rounded.Check,
                height = 36.dp,
                onClick = { onRespondGuestRequest(request.transferId, true) },
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(13.dp))
                .background(palette.pillSurface)
                .border(0.75.dp, palette.hairline, RoundedCornerShape(13.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = request.fileName,
                color = palette.textPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = NetworkUtils.formatBytes(request.fileSize),
                color = palette.textSecondary,
                fontSize = 12.sp,
            )
        }
    }
}

@Composable
internal fun UnpairConfirmDialog(
    target: DeviceRecord,
    onConfirmUnpair: (DeviceRecord) -> Unit,
    onDismiss: () -> Unit,
) {
    CelestialDialog(
        onDismissRequest = onDismiss,
        title = "Unpair ${target.name}?",
        subtitle = "You can pair this device again anytime.",
        actions = {
            QuietGlassButton(text = "Cancel", height = 36.dp, onClick = onDismiss)
            PearlPrimaryButton(
                text = "Unpair",
                height = 36.dp,
                onClick = {
                    onDismiss()
                    onConfirmUnpair(target)
                },
            )
        },
    ) {}
}

@Composable
internal fun WriteNfcStickerDialog(
    target: DeviceRecord,
    nfcStatus: NfcStatus,
    nfcWriteStatus: String?,
    nfcWriteSuccess: Boolean,
    onDismiss: () -> Unit,
) {
    val palette = HmosTheme.colors
    val pairUriPreview = remember(target.deviceId, target.lanIp, target.tailscaleIp, target.httpPort) {
        NfcPairUriCodec.buildPairUri(target)
    }
    CelestialDialog(
        onDismissRequest = onDismiss,
        title = "Write NFC Sticker",
        subtitle = target.name,
        actions = {
            if (nfcWriteSuccess) {
                PearlPrimaryButton(text = "Done", height = 36.dp, onClick = onDismiss)
            } else {
                QuietGlassButton(text = "Cancel", height = 36.dp, onClick = onDismiss)
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(50.dp)
                    .clip(CircleShape)
                    .background(palette.pillSurface)
                    .border(
                        1.dp,
                        if (nfcWriteSuccess) palette.pearlBg else palette.hairline,
                        CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (nfcWriteSuccess) Icons.Rounded.Check else Icons.Rounded.Nfc,
                    contentDescription = "Write NFC Sticker",
                    tint = palette.textPrimary,
                    modifier = Modifier.size(24.dp),
                )
            }
            Text(
                text = when {
                    nfcWriteStatus != null -> nfcWriteStatus
                    nfcStatus == NfcStatus.NFC_OFF -> "Turn on NFC, then hold a blank NTAG213/215 sticker near your phone."
                    else -> "Hold a blank NTAG213/215 sticker near your phone..."
                },
                color = if (nfcWriteSuccess) palette.textPrimary else palette.textSecondary,
                fontSize = 12.5.sp,
            )
            Text(
                text = pairUriPreview,
                color = palette.textMuted,
                fontSize = 10.5.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(11.dp))
                    .background(palette.pillSurface)
                    .border(0.7.dp, palette.hairline, RoundedCornerShape(11.dp))
                    .padding(horizontal = 10.dp, vertical = 7.dp),
            )
            Spacer(Modifier.height(2.dp))
        }
    }
}
