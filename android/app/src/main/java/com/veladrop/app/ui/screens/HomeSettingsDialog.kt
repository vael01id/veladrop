package com.veladrop.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.veladrop.app.BuildConfig
import com.veladrop.app.data.UpdatePhase
import com.veladrop.app.data.UpdateUiState
import com.veladrop.app.data.VelaConfig
import com.veladrop.app.net.BleProximityStatus
import com.veladrop.app.net.NfcStatus
import com.veladrop.app.net.WifiDirectState
import com.veladrop.app.ui.components.CelestialDialog
import com.veladrop.app.ui.components.CelestialSwitch
import com.veladrop.app.ui.components.CelestialTextField
import com.veladrop.app.ui.components.PearlPrimaryButton
import com.veladrop.app.ui.components.QuietGlassButton
import com.veladrop.app.ui.theme.HmosTheme
import kotlin.math.roundToInt

private enum class SettingsCategory(val label: String) {
    GENERAL("General"),
    TRANSFER("Transfer"),
    CONTINUITY("Continuity"),
    SOUND("Sound"),
    ADVANCED("Advanced"),
}

@Composable
internal fun HomeSettingsDialog(
    currentDeviceName: String,
    currentToken: String,
    currentLanServer: String,
    currentTsServer: String,
    myLanIp: String,
    myTailscaleIp: String,
    localHttpPort: Int,
    localServerRunning: Boolean,
    permissions: List<PermissionStatusItem>,
    autoClipboardSync: Boolean,
    autoOpenGallery: Boolean,
    sortByCategory: Boolean,
    guestModeActive: Boolean,
    guestRemainingSec: Int,
    mirrorNotificationsEnabled: Boolean,
    notificationAccessGranted: Boolean,
    bleProximityEnabled: Boolean,
    bleStatus: BleProximityStatus,
    nfcStatus: NfcStatus,
    wifiDirectEnabled: Boolean,
    wifiDirectState: WifiDirectState,
    updateState: UpdateUiState,
    soundEnabled: Boolean,
    soundVolume: Int,
    clipboardSoundEnabled: Boolean,
    wirelessAdbOptIn: Boolean,
    onToggleGuestMode: (Boolean) -> Unit,
    onToggleAutoClipboard: (Boolean) -> Unit,
    onToggleAutoGallery: (Boolean) -> Unit,
    onToggleSortByCategory: (Boolean) -> Unit,
    onToggleMirrorNotifications: (Boolean) -> Unit,
    onToggleBleProximity: (Boolean) -> Unit,
    onToggleWifiDirect: (Boolean) -> Unit,
    onToggleSoundEnabled: (Boolean) -> Unit,
    onChangeSoundVolume: (Int) -> Unit,
    onPreviewSoundVolume: (Int) -> Unit,
    onToggleClipboardSound: (Boolean) -> Unit,
    onToggleAutoCheckUpdates: (Boolean) -> Unit,
    onCheckForUpdates: () -> Unit,
    onDownloadOrInstallUpdate: () -> Unit,
    onCopyText: (String) -> Unit,
    onReconnect: () -> Unit,
    onSaveSettings: (deviceName: String, token: String, lan: String, ts: String) -> Unit,
    onToggleWirelessAdbOptIn: (Boolean) -> Unit,
    onNotifyWirelessAdbPcScan: () -> Unit,
    onSimulateIncomingPreview: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = HmosTheme.colors
    var selectedCategory by remember { mutableStateOf(SettingsCategory.GENERAL) }
    var devName by remember { mutableStateOf(currentDeviceName) }
    var tok by remember { mutableStateOf(currentToken) }
    var lan by remember { mutableStateOf(currentLanServer) }
    var ts by remember { mutableStateOf(currentTsServer) }

    val hasFormChanges = devName != currentDeviceName ||
        tok != currentToken ||
        lan != currentLanServer ||
        ts != currentTsServer

    CelestialDialog(
        onDismissRequest = onDismiss,
        title = "Settings",
        subtitle = "Vela v${BuildConfig.VERSION_NAME}",
        actions = {
            QuietGlassButton(text = "Close", height = 36.dp, onClick = onDismiss)
            if (hasFormChanges) {
                PearlPrimaryButton(
                    text = "Save",
                    height = 36.dp,
                    onClick = {
                        onDismiss()
                        onSaveSettings(devName, tok, lan, ts)
                    },
                )
            }
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Segmented category strip matching Desktop v3.0
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SettingsCategory.entries.forEach { cat ->
                    val active = cat == selectedCategory
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (active) palette.pearlBg else palette.pillSurface)
                            .border(
                                0.8.dp,
                                if (active) palette.pearlBg else palette.hairline,
                                RoundedCornerShape(999.dp),
                            )
                            .clickable { selectedCategory = cat }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text(
                            text = cat.label,
                            color = if (active) palette.pearlInk else palette.textSecondary,
                            fontSize = 11.5.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                }
            }

            // Scrollable category content (always scrolls to bottom on small screens)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when (selectedCategory) {
                    SettingsCategory.GENERAL -> {
                        CelestialTextField(
                            value = devName,
                            onValueChange = { devName = it },
                            label = "Device Name",
                        )

                        val optionalPerms = permissions.filter {
                            it.id == "overlay" || it.id == "battery" || it.id == "legacy_storage"
                        }
                        if (optionalPerms.isNotEmpty()) {
                            SettingsGroupCard {
                                optionalPerms.forEachIndexed { idx, perm ->
                                    SettingsActionRow(
                                        title = if (perm.id == "overlay") "Floating Portal" else perm.label,
                                        subtitle = perm.description.ifBlank { "Optional system permission" },
                                        actionLabel = if (perm.granted) "On" else "Enable",
                                        actionMuted = perm.granted,
                                        enabled = !perm.granted,
                                        onClick = perm.onGrant,
                                    )
                                    if (idx < optionalPerms.lastIndex) {
                                        SettingsRowDivider()
                                    }
                                }
                            }
                        }

                        SettingsGroupCard {
                            SettingsToggleItem(
                                title = "Automatic Updates",
                                subtitle = "Check once daily (off for 100% offline)",
                                checked = updateState.autoCheckEnabled,
                                onCheckedChange = onToggleAutoCheckUpdates,
                            )
                            SettingsRowDivider()
                            val updateBusy = updateState.phase == UpdatePhase.CHECKING ||
                                updateState.phase == UpdatePhase.DOWNLOADING ||
                                updateState.phase == UpdatePhase.VERIFYING
                            val updateStatusText = when (updateState.phase) {
                                UpdatePhase.CHECKING -> "Checking..."
                                UpdatePhase.UP_TO_DATE -> "Up to date"
                                UpdatePhase.AVAILABLE -> "v${updateState.availableRelease?.version.orEmpty()} available"
                                UpdatePhase.DOWNLOADING -> "Downloading ${updateState.downloadPct}%"
                                UpdatePhase.VERIFYING -> "Verifying package..."
                                UpdatePhase.READY_TO_INSTALL -> "v${updateState.availableRelease?.version.orEmpty()} ready"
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
                            SettingsActionRow(
                                title = "Software Update",
                                subtitle = updateStatusText,
                                subtitleError = updateState.phase == UpdatePhase.ERROR,
                                actionLabel = updateActionText,
                                actionMuted = updateBusy,
                                enabled = !updateBusy,
                                onClick = {
                                    if (updateState.phase == UpdatePhase.AVAILABLE ||
                                        updateState.phase == UpdatePhase.READY_TO_INSTALL
                                    ) {
                                        onDownloadOrInstallUpdate()
                                    } else {
                                        onCheckForUpdates()
                                    }
                                },
                            )
                        }
                    }

                    SettingsCategory.TRANSFER -> {
                        SettingsGroupCard {
                            SettingsToggleItem(
                                title = "Everyone (10m)",
                                subtitle = if (guestModeActive) {
                                    "Guest access open · ${formatCountdownMmSs(guestRemainingSec)} left"
                                } else {
                                    "Accept one-time files without pairing"
                                },
                                checked = guestModeActive,
                                onCheckedChange = onToggleGuestMode,
                            )
                            SettingsRowDivider()
                            SettingsToggleItem(
                                title = "Auto Clipboard Sync",
                                subtitle = "Sync copied text with paired devices",
                                checked = autoClipboardSync,
                                onCheckedChange = onToggleAutoClipboard,
                            )
                            SettingsRowDivider()
                            SettingsToggleItem(
                                title = "Auto-Open Media",
                                subtitle = "Open received photos and videos",
                                checked = autoOpenGallery,
                                onCheckedChange = onToggleAutoGallery,
                            )
                            SettingsRowDivider()
                            SettingsToggleItem(
                                title = "Sort by Category",
                                subtitle = if (sortByCategory) {
                                    "Organize into Download/Vela folders"
                                } else {
                                    "Save directly to Download/Vela"
                                },
                                checked = sortByCategory,
                                onCheckedChange = onToggleSortByCategory,
                            )
                        }
                    }

                    SettingsCategory.CONTINUITY -> {
                        SettingsGroupCard {
                            SettingsToggleItem(
                                title = "Mirror Notifications & OTP",
                                subtitle = when {
                                    mirrorNotificationsEnabled && notificationAccessGranted ->
                                        "Send alerts and OTP codes to PC"
                                    mirrorNotificationsEnabled ->
                                        "Grant Notification Access in Android Settings"
                                    else ->
                                        "Off by default (opt-in)"
                                },
                                checked = mirrorNotificationsEnabled && notificationAccessGranted,
                                onCheckedChange = onToggleMirrorNotifications,
                            )
                            SettingsRowDivider()
                            SettingsToggleItem(
                                title = "Nearby Touch & Proximity",
                                subtitle = "Prioritize closest paired device",
                                checked = bleProximityEnabled,
                                onCheckedChange = onToggleBleProximity,
                            )
                            SettingsRowDivider()
                            SettingsToggleItem(
                                title = "Direct Phone Link",
                                subtitle = "Router-free Wi-Fi Direct transfers",
                                checked = wifiDirectEnabled,
                                onCheckedChange = onToggleWifiDirect,
                            )
                        }
                    }

                    SettingsCategory.SOUND -> {
                        val clampedVolume = VelaConfig.clampSoundVolume(soundVolume)
                        SettingsGroupCard {
                            SettingsToggleItem(
                                title = "Portal Sounds",
                                subtitle = "Subtle chimes for transfers",
                                checked = soundEnabled,
                                onCheckedChange = onToggleSoundEnabled,
                            )
                            SettingsRowDivider()
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .alpha(if (soundEnabled) 1f else 0.42f)
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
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
                                        if (next != clampedVolume) onChangeSoundVolume(next)
                                    },
                                    onValueChangeFinished = {
                                        if (soundEnabled) onPreviewSoundVolume(clampedVolume)
                                    },
                                    valueRange = 0f..100f,
                                    enabled = soundEnabled,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(34.dp),
                                    colors = SliderDefaults.colors(
                                        thumbColor = palette.pearlBg,
                                        activeTrackColor = palette.pearlBg,
                                        inactiveTrackColor = Color(0xFF232A38),
                                        activeTickColor = Color.Transparent,
                                        inactiveTickColor = Color.Transparent,
                                        disabledThumbColor = palette.textMuted,
                                        disabledActiveTrackColor = palette.textMuted,
                                        disabledInactiveTrackColor = Color(0xFF181C26),
                                    ),
                                )
                            }
                            SettingsRowDivider()
                            SettingsToggleItem(
                                title = "Clipboard Sync Sound",
                                subtitle = "Soft tick on clipboard sync",
                                checked = clipboardSoundEnabled,
                                enabled = soundEnabled,
                                onCheckedChange = onToggleClipboardSound,
                            )
                        }
                    }

                    SettingsCategory.ADVANCED -> {
                        // Network & Transport Diagnostics (hidden from Home)
                        SettingsGroupCard {
                            DiagnosticRow(
                                label = "Local Server",
                                value = if (localServerRunning) "Listening :$localHttpPort" else "Stopped",
                            )
                            if (myLanIp.isNotBlank()) {
                                SettingsRowDivider()
                                DiagnosticCopyRow(
                                    label = "LAN IP",
                                    value = "$myLanIp:$localHttpPort",
                                    onCopy = { onCopyText(myLanIp) },
                                )
                            }
                            if (myTailscaleIp.isNotBlank()) {
                                SettingsRowDivider()
                                DiagnosticCopyRow(
                                    label = "Tailscale IP",
                                    value = myTailscaleIp,
                                    onCopy = { onCopyText(myTailscaleIp) },
                                )
                            }
                            SettingsRowDivider()
                            DiagnosticRow(
                                label = "Proximity & Direct",
                                value = buildString {
                                    append("BLE ")
                                    append(if (bleProximityEnabled) bleStatus.label else "Off")
                                    if (nfcStatus != NfcStatus.UNAVAILABLE) {
                                        append(" · NFC ")
                                        append(nfcStatus.label)
                                    }
                                    if (wifiDirectEnabled) {
                                        append(" · P2P ")
                                        append(wifiDirectState.label)
                                    }
                                },
                            )
                        }

                        WirelessAdbSettingsSection(
                            enabled = wirelessAdbOptIn,
                            onToggleEnabled = onToggleWirelessAdbOptIn,
                            onNotifyPcScan = onNotifyWirelessAdbPcScan,
                        )

                        CelestialTextField(
                            value = lan,
                            onValueChange = { lan = it },
                            label = "Optional Relay Server (host:port)",
                        )
                        CelestialTextField(
                            value = ts,
                            onValueChange = { ts = it },
                            label = "Optional Fallback Relay",
                        )
                        CelestialTextField(
                            value = tok,
                            onValueChange = { tok = it },
                            label = "Optional Relay Token",
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            QuietGlassButton(
                                text = "Reconnect",
                                icon = Icons.Rounded.Refresh,
                                height = 36.dp,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    onReconnect()
                                    onDismiss()
                                },
                            )
                            QuietGlassButton(
                                text = "Preview Portal",
                                height = 36.dp,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    onDismiss()
                                    onSimulateIncomingPreview()
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsGroupCard(
    content: @Composable () -> Unit,
) {
    val palette = HmosTheme.colors
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(palette.pillSurface)
            .border(0.75.dp, palette.hairline, shape),
    ) {
        content()
    }
}

@Composable
private fun SettingsRowDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 12.dp),
        thickness = 0.6.dp,
        color = HmosTheme.colors.hairline,
    )
}

@Composable
private fun SettingsToggleItem(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = HmosTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.42f)
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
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
        CelestialSwitch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
        )
    }
}

@Composable
private fun SettingsActionRow(
    title: String,
    subtitle: String,
    actionLabel: String,
    actionMuted: Boolean,
    enabled: Boolean,
    subtitleError: Boolean = false,
    onClick: () -> Unit,
) {
    val palette = HmosTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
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
                color = if (subtitleError) palette.error else palette.textSecondary,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = actionLabel,
            color = if (actionMuted) palette.textSecondary else palette.textPrimary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun DiagnosticRow(
    label: String,
    value: String,
) {
    val palette = HmosTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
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
        Spacer(Modifier.height(1.dp))
        Text(
            text = value,
            color = palette.textPrimary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun DiagnosticCopyRow(
    label: String,
    value: String,
    onCopy: () -> Unit,
) {
    val palette = HmosTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                color = palette.textSecondary,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = value,
                color = palette.textPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        QuietGlassButton(
            text = "Copy",
            icon = Icons.Rounded.ContentCopy,
            height = 28.dp,
            horizontalPadding = 9.dp,
            onClick = onCopy,
        )
    }
}
