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
import androidx.compose.material.icons.rounded.Nfc
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.veladrop.app.BuildConfig
import com.veladrop.app.data.PendingGuestRequest
import com.veladrop.app.data.QuickBeamItem
import com.veladrop.app.data.UpdatePhase
import com.veladrop.app.data.UpdateUiState
import com.veladrop.app.data.VelaConfig
import com.veladrop.app.net.NetworkUtils
import com.veladrop.app.net.NfcPairUriCodec
import com.veladrop.app.net.NfcStatus
import com.veladrop.app.net.WebDropUiState
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.ui.components.CelestialDialog
import com.veladrop.app.ui.components.CelestialPalette
import com.veladrop.app.ui.components.CelestialSwitch
import com.veladrop.app.ui.components.CelestialTextField
import com.veladrop.app.ui.components.PearlPrimaryButton
import com.veladrop.app.ui.components.QuietGlassButton
import com.veladrop.app.ui.components.celestialIslandSurface
import com.veladrop.app.ui.haptics.VelaHaptics
import com.veladrop.app.ui.theme.HmosTheme
import kotlin.math.roundToInt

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
        subtitle = "Allow these so Celestial Portal, notifications, and nearby discovery work automatically.",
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
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            permissions.forEach { perm ->
                val rowShape = RoundedCornerShape(14.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(rowShape)
                        .background(palette.backgroundElevated)
                        .border(
                            0.75.dp,
                            if (perm.granted) palette.onlineDot.copy(alpha = 0.24f) else palette.hairline,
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
                        tint = if (perm.granted) palette.onlineDot else palette.queueText,
                        modifier = Modifier.size(18.dp),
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
                        text = if (perm.granted) "Done" else "Allow",
                        color = if (perm.granted) palette.onlineDot else palette.accentSoft,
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
        subtitle = "Choose a paired device or long-press and glide upward.",
        actions = {
            QuietGlassButton(text = "Cancel", height = 36.dp, onClick = onDismiss)
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            pairedPeers.forEach { dev ->
                val shape = RoundedCornerShape(15.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(Color(0xFF0B111E))
                        .border(0.75.dp, palette.hairline, shape)
                        .clickable {
                            onDismiss()
                            haptics.suctionThud()
                            onBeamQuickItem(item, dev)
                        }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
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
                                .background(if (dev.online) palette.onlineDot else Color(0x38FFFFFF)),
                        )
                        Text(
                            text = dev.name,
                            color = palette.textPrimary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = if (dev.online) "Online" else "Offline",
                        color = if (dev.online) palette.accentSoft else palette.queueText,
                        fontSize = 12.sp,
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
        title = "Pair via IP / Tailscale",
        subtitle = "Enter a Tailscale IP (100.x.y.z) or LAN IP. Port is optional (probes :3102 & :3103).",
        actions = {
            QuietGlassButton(
                text = "Cancel",
                enabled = !probing,
                height = 36.dp,
                onClick = onDismiss,
            )
            PearlPrimaryButton(
                text = if (probing) "Probing…" else "Pair",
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
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                        color = palette.accentSoft,
                    )
                    Text(
                        text = "Probing Vela peer…",
                        color = palette.accentSoft,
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
internal fun HomeSettingsDialog(
    currentDeviceName: String,
    currentToken: String,
    currentLanServer: String,
    currentTsServer: String,
    permissions: List<PermissionStatusItem>,
    updateState: UpdateUiState = UpdateUiState(),
    soundEnabled: Boolean = VelaConfig.DEFAULT_SOUND_ENABLED,
    soundVolume: Int = VelaConfig.DEFAULT_SOUND_VOLUME,
    clipboardSoundEnabled: Boolean = VelaConfig.DEFAULT_CLIPBOARD_SOUND_ENABLED,
    onToggleSoundEnabled: (Boolean) -> Unit = {},
    onChangeSoundVolume: (Int) -> Unit = {},
    onPreviewSoundVolume: (Int) -> Unit = {},
    onToggleClipboardSound: (Boolean) -> Unit = {},
    onToggleAutoCheckUpdates: (Boolean) -> Unit = {},
    onCheckForUpdates: () -> Unit = {},
    onDownloadOrInstallUpdate: () -> Unit = {},
    onSaveSettings: (deviceName: String, token: String, lan: String, ts: String) -> Unit,
    wirelessAdbOptIn: Boolean = false,
    onToggleWirelessAdbOptIn: (Boolean) -> Unit = {},
    onNotifyWirelessAdbPcScan: () -> Unit = {},
    onSimulateIncomingPreview: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = HmosTheme.colors
    var devName by remember { mutableStateOf(currentDeviceName) }
    var tok by remember { mutableStateOf(currentToken) }
    var lan by remember { mutableStateOf(currentLanServer) }
    var ts by remember { mutableStateOf(currentTsServer) }

    CelestialDialog(
        onDismissRequest = onDismiss,
        title = "Vela Settings",
        subtitle = "Local identity and optional relay fallback.",
        actions = {
            QuietGlassButton(text = "Close", height = 36.dp, onClick = onDismiss)
            PearlPrimaryButton(
                text = "Save",
                height = 36.dp,
                onClick = {
                    onDismiss()
                    onSaveSettings(devName, tok, lan, ts)
                },
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CelestialTextField(value = devName, onValueChange = { devName = it }, label = "Device Name")
            CelestialTextField(value = lan, onValueChange = { lan = it }, label = "Optional Relay Server (host:port)")
            CelestialTextField(value = ts, onValueChange = { ts = it }, label = "Optional Fallback Relay")
            CelestialTextField(value = tok, onValueChange = { tok = it }, label = "Optional Relay Token")
            val optionalSettingsPerms = permissions.filter { it.id == "overlay" || it.id == "battery" || it.id == "legacy_storage" }
            if (optionalSettingsPerms.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                optionalSettingsPerms.forEach { perm ->
                    val rowShape = RoundedCornerShape(12.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(rowShape)
                            .background(palette.backgroundElevated)
                            .border(0.75.dp, palette.hairline, rowShape)
                            .clickable(enabled = !perm.granted) { perm.onGrant() }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (perm.id == "overlay") "Celestial Portal & Edge Pill" else perm.label,
                                color = palette.textPrimary,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                            )
                            Text(
                                text = perm.description,
                                color = palette.textSecondary,
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
                                maxLines = 2,
                            )
                        }
                        Text(
                            text = if (perm.granted) "On" else "Enable",
                            color = if (perm.granted) palette.textSecondary else palette.textPrimary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text = "Audio",
                color = palette.textSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.4.sp,
                modifier = Modifier.padding(start = 2.dp),
            )
            val audioCardShape = RoundedCornerShape(12.dp)
            val clampedVolume = VelaConfig.clampSoundVolume(soundVolume)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(audioCardShape)
                    .background(palette.backgroundElevated)
                    .border(0.75.dp, palette.hairline, audioCardShape),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onToggleSoundEnabled(!soundEnabled) }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Portal Sounds",
                            color = palette.textPrimary,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                        Text(
                            text = "Tactile chimes for portals and transfers",
                            color = palette.textSecondary,
                            fontSize = 11.sp,
                            lineHeight = 14.sp,
                            maxLines = 2,
                        )
                    }
                    CelestialSwitch(
                        checked = soundEnabled,
                        onCheckedChange = onToggleSoundEnabled,
                    )
                }

                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 12.dp),
                    thickness = 0.6.dp,
                    color = palette.hairline,
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .alpha(if (soundEnabled) 1f else 0.42f)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Volume",
                            color = palette.textPrimary,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = "$clampedVolume%",
                            color = palette.textSecondary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Slider(
                        value = clampedVolume.toFloat(),
                        onValueChange = { raw ->
                            val next = VelaConfig.clampSoundVolume(raw.roundToInt())
                            if (next != clampedVolume) {
                                onChangeSoundVolume(next)
                            }
                        },
                        onValueChangeFinished = {
                            if (soundEnabled) {
                                onPreviewSoundVolume(clampedVolume)
                            }
                        },
                        valueRange = 0f..100f,
                        enabled = soundEnabled,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(34.dp),
                        colors = SliderDefaults.colors(
                            thumbColor = palette.pearlBg,
                            activeTrackColor = palette.pearlBg,
                            inactiveTrackColor = Color(0xFF2B3140),
                            activeTickColor = Color.Transparent,
                            inactiveTickColor = Color.Transparent,
                            disabledThumbColor = palette.textMuted,
                            disabledActiveTrackColor = palette.textMuted,
                            disabledInactiveTrackColor = Color(0xFF1E2330),
                            disabledActiveTickColor = Color.Transparent,
                            disabledInactiveTickColor = Color.Transparent,
                        ),
                    )
                }

                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 12.dp),
                    thickness = 0.6.dp,
                    color = palette.hairline,
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .alpha(if (soundEnabled) 1f else 0.42f)
                        .clickable(enabled = soundEnabled) {
                            onToggleClipboardSound(!clipboardSoundEnabled)
                        }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Clipboard Sync Sound",
                            color = palette.textPrimary,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                        Text(
                            text = "Soft tick on clipboard sync",
                            color = palette.textSecondary,
                            fontSize = 11.sp,
                            lineHeight = 14.sp,
                            maxLines = 2,
                        )
                    }
                    CelestialSwitch(
                        checked = clipboardSoundEnabled,
                        onCheckedChange = onToggleClipboardSound,
                        enabled = soundEnabled,
                    )
                }
            }

            Spacer(Modifier.height(2.dp))
            val updateRowShape = RoundedCornerShape(12.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(updateRowShape)
                    .background(palette.backgroundElevated)
                    .border(0.75.dp, palette.hairline, updateRowShape)
                    .clickable { onToggleAutoCheckUpdates(!updateState.autoCheckEnabled) }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Automatic Update Checks",
                        color = palette.textPrimary,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                    Text(
                        text = "Check once every 24h (off for 100% offline)",
                        color = palette.textSecondary,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        maxLines = 2,
                    )
                }
                CelestialSwitch(
                    checked = updateState.autoCheckEnabled,
                    onCheckedChange = onToggleAutoCheckUpdates,
                )
            }

            val updateBusy = updateState.phase == UpdatePhase.CHECKING ||
                updateState.phase == UpdatePhase.DOWNLOADING ||
                updateState.phase == UpdatePhase.VERIFYING
            val updateStatusText = when (updateState.phase) {
                UpdatePhase.CHECKING -> "Checking..."
                UpdatePhase.UP_TO_DATE -> "Up to date"
                UpdatePhase.AVAILABLE -> "v${updateState.availableRelease?.version.orEmpty()} available"
                UpdatePhase.DOWNLOADING -> "Downloading ${updateState.downloadPct}%"
                UpdatePhase.VERIFYING -> "Verifying SHA-256..."
                UpdatePhase.READY_TO_INSTALL -> "v${updateState.availableRelease?.version.orEmpty()} ready to install"
                UpdatePhase.ERROR -> updateState.statusMessage?.takeIf { it.isNotBlank() } ?: "Check failed"
                UpdatePhase.IDLE -> "Tap to check"
            }
            val updateActionText = when (updateState.phase) {
                UpdatePhase.AVAILABLE -> "Update"
                UpdatePhase.READY_TO_INSTALL -> "Install"
                UpdatePhase.CHECKING -> "Checking"
                UpdatePhase.DOWNLOADING -> "${updateState.downloadPct}%"
                UpdatePhase.VERIFYING -> "Verifying"
                else -> "Check"
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(updateRowShape)
                    .background(palette.backgroundElevated)
                    .border(0.75.dp, palette.hairline, updateRowShape)
                    .clickable(enabled = !updateBusy) {
                        if (updateState.phase == UpdatePhase.AVAILABLE ||
                            updateState.phase == UpdatePhase.READY_TO_INSTALL
                        ) {
                            onDownloadOrInstallUpdate()
                        } else {
                            onCheckForUpdates()
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Check for Updates",
                        color = palette.textPrimary,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                    Text(
                        text = "v${BuildConfig.VERSION_NAME} · $updateStatusText",
                        color = if (updateState.phase == UpdatePhase.ERROR) palette.error else palette.textSecondary,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = updateActionText,
                    color = if (updateBusy) palette.textSecondary else palette.textPrimary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            Spacer(Modifier.height(2.dp))
            WirelessAdbSettingsSection(
                enabled = wirelessAdbOptIn,
                onToggleEnabled = onToggleWirelessAdbOptIn,
                onNotifyPcScan = onNotifyWirelessAdbPcScan,
            )
            QuietGlassButton(
                text = "Preview Celestial Incoming Portal",
                iconTint = palette.accentSoft,
                textColor = palette.accentSoft,
                height = 36.dp,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    onDismiss()
                    onSimulateIncomingPreview()
                },
            )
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
        title = "Web Drop · Offline QR",
        subtitle = if (webDropState.active) {
            if (effectiveTailscale) {
                "Scan on any Tailscale device to open Web Drop in a browser."
            } else {
                "Scan on any phone or PC on the same Wi-Fi, no app required."
            }
        } else {
            "Start a temporary 15-minute browser drop page over local Wi-Fi."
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
                        .background(Color(0xFFF5F7FA))
                        .padding(10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    OfflineQrCanvas(
                        content = dropQrUrl,
                        modifier = Modifier.size(184.dp),
                    )
                }

                if (hasTailscale) {
                    val segShape = RoundedCornerShape(12.dp)
                    val pillShape = RoundedCornerShape(9.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(segShape)
                            .background(palette.backgroundElevated)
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
                                color = if (lanSelected) {
                                    palette.pearlInk
                                } else if (lanEnabled) {
                                    palette.textSecondary
                                } else {
                                    palette.textMuted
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
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.backgroundElevated)
                        .border(0.75.dp, palette.hairline, RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("6-Digit PIN", color = palette.textSecondary, fontSize = 10.5.sp)
                        Text(
                            text = formattedPin,
                            color = palette.textPrimary,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 2.sp,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(99.dp))
                            .background(Color(0xFF232936))
                            .border(0.8.dp, Color(0x24FFFFFF), RoundedCornerShape(99.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = "${formatCountdownMmSs(webDropRemainingSec)} left",
                            color = palette.accentSoft,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.backgroundElevated)
                        .border(0.75.dp, palette.hairline, RoundedCornerShape(14.dp))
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
                    iconTint = palette.accentSoft,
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
                                text = "Ready in Browser (${webDropState.sharedFiles.size}) · Auto-synced",
                                color = palette.textSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "Clear all",
                                color = palette.textSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable {
                                        webDropState.sharedFiles.forEach { onRemoveWebDropFile(it.id) }
                                    }
                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                            )
                        }
                        webDropState.sharedFiles.forEach { file ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(palette.backgroundElevated)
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
        subtitle = "Wants to send a one-time file. Device will not be paired.",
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
                .clip(RoundedCornerShape(14.dp))
                .background(palette.backgroundElevated)
                .border(0.75.dp, palette.hairline, RoundedCornerShape(14.dp))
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
        subtitle = "This device will be removed from your Celestial Portal until paired again.",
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
    val pairUriPreview = remember(target.deviceId, target.lanIp, target.tailscaleIp, target.httpPort) {
        NfcPairUriCodec.buildPairUri(target)
    }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .shadow(22.dp, RoundedCornerShape(26.dp), ambientColor = Color.Black.copy(alpha = 0.55f))
                .celestialIslandSurface(cornerRadius = 26.dp, rimBoost = 1.15f)
                .padding(horizontal = 20.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(CelestialPalette.QuietButtonBg)
                    .border(
                        1.dp,
                        if (nfcWriteSuccess) Color(0x38FFFFFF) else CelestialPalette.RimShoulder,
                        CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (nfcWriteSuccess) Icons.Rounded.Check else Icons.Rounded.Nfc,
                    contentDescription = "Write NFC Sticker",
                    tint = if (nfcWriteSuccess) CelestialPalette.Starlight else CelestialPalette.IceCyanLight,
                    modifier = Modifier.size(26.dp),
                )
            }
            Text(
                text = "Write NFC Sticker · ${target.name}",
                color = CelestialPalette.TextPrimary,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = when {
                    nfcWriteStatus != null -> nfcWriteStatus
                    nfcStatus == NfcStatus.NFC_OFF -> "Turn on NFC in system settings, then hold a blank NTAG213/215 sticker near phone."
                    else -> "Hold a blank NTAG213/215 sticker near phone..."
                },
                color = if (nfcWriteSuccess) CelestialPalette.IceCyanLight else CelestialPalette.TextSecondary,
                fontSize = 12.5.sp,
            )
            Text(
                text = pairUriPreview,
                color = CelestialPalette.TextSecondary.copy(alpha = 0.72f),
                fontSize = 10.5.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(CelestialPalette.QuietButtonBg)
                    .padding(horizontal = 10.dp, vertical = 7.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                if (nfcWriteSuccess) {
                    PearlPrimaryButton(text = "Done", height = 36.dp, onClick = onDismiss)
                } else {
                    QuietGlassButton(text = "Cancel", height = 36.dp, onClick = onDismiss)
                }
            }
        }
    }
}
