package com.veladrop.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.BluetoothSearching
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.veladrop.app.R
import com.veladrop.app.data.ConnectionStatus
import com.veladrop.app.data.OutgoingBeamState
import com.veladrop.app.data.PendingGuestRequest
import com.veladrop.app.data.QuickBeamItem
import com.veladrop.app.data.TransferHistoryItem
import com.veladrop.app.data.UpdateUiState
import com.veladrop.app.data.VelaConfig
import com.veladrop.app.net.BeamTransferEngine
import com.veladrop.app.net.BleProximityStatus
import com.veladrop.app.net.NfcStatus
import com.veladrop.app.net.WebDropUiState
import com.veladrop.app.net.WifiDirectState
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.protocol.OutgoingBatchState
import com.veladrop.app.protocol.PendingPairRequest
import com.veladrop.app.ui.components.ActiveSuctionAnim
import com.veladrop.app.ui.components.CelestialBottomFilament
import com.veladrop.app.ui.components.CelestialGlassCard
import com.veladrop.app.ui.components.CelestialPalette
import com.veladrop.app.ui.components.OutgoingBatchProgressCapsule
import com.veladrop.app.ui.components.QuickDragBeamHost
import com.veladrop.app.ui.components.QuickDragMediaStrip
import com.veladrop.app.ui.components.QuietGlassButton
import com.veladrop.app.ui.components.celestialIslandSurface
import com.veladrop.app.ui.haptics.VelaHaptics
import com.veladrop.app.ui.shaders.portalCardWarp
import com.veladrop.app.ui.shaders.rememberShaderTime
import com.veladrop.app.ui.theme.HmosTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

@Composable
fun VelaHomeScreen(
    connection: ConnectionStatus,
    localServerRunning: Boolean,
    autoClipboardSync: Boolean,
    autoOpenGallery: Boolean,
    sortByCategory: Boolean = true,
    bleProximityEnabled: Boolean = true,
    bleStatus: BleProximityStatus = BleProximityStatus.PAUSED,
    nfcStatus: NfcStatus = NfcStatus.UNAVAILABLE,
    proximityLockedDeviceId: String? = null,
    nfcWriteTarget: DeviceRecord? = null,
    nfcWriteStatus: String? = null,
    nfcWriteSuccess: Boolean = false,
    pairedPeers: List<DeviceRecord>,
    nearbyPeers: List<DeviceRecord>,
    activeTargetId: String?,
    pendingPairRequest: PendingPairRequest?,
    quickItems: List<QuickBeamItem>,
    history: List<TransferHistoryItem>,
    outgoing: OutgoingBeamState?,
    outgoingBatch: OutgoingBatchState? = null,
    permissions: List<PermissionStatusItem>,
    showPermissionDialog: Boolean = false,
    onDismissPermissionDialog: () -> Unit = {},
    haptics: VelaHaptics,
    currentDeviceName: String,
    currentToken: String,
    currentLanServer: String,
    currentTsServer: String,
    myTailscaleIp: String = "",
    myLanIp: String = "",
    localHttpPort: Int = 3103,
    webDropState: WebDropUiState = WebDropUiState(),
    guestModeExpiresAtMs: Long = 0L,
    pendingGuestRequest: PendingGuestRequest? = null,
    wifiDirectEnabled: Boolean = false,
    wifiDirectState: WifiDirectState = WifiDirectState.Idle,
    updateState: UpdateUiState = UpdateUiState(),
    soundEnabled: Boolean = VelaConfig.DEFAULT_SOUND_ENABLED,
    soundVolume: Int = VelaConfig.DEFAULT_SOUND_VOLUME,
    clipboardSoundEnabled: Boolean = VelaConfig.DEFAULT_CLIPBOARD_SOUND_ENABLED,
    onToggleSoundEnabled: (Boolean) -> Unit = {},
    onChangeSoundVolume: (Int) -> Unit = {},
    onPreviewSoundVolume: (Int) -> Unit = {},
    onToggleClipboardSound: (Boolean) -> Unit = {},
    onPassiveUpdateCheck: () -> Unit = {},
    onToggleAutoCheckUpdates: (Boolean) -> Unit = {},
    onCheckForUpdates: () -> Unit = {},
    onDownloadOrInstallUpdate: () -> Unit = {},
    onDismissUpdateBanner: (String) -> Unit = {},
    onCopyText: (String) -> Unit = {},
    onPairByIp: (address: String, onResult: (ok: Boolean, msg: String) -> Unit) -> Unit = { _, _ -> },
    onStartWebDrop: () -> Unit = {},
    onStopWebDrop: () -> Unit = {},
    onPickWebDropFiles: () -> Unit = {},
    onRemoveWebDropFile: (String) -> Unit = {},
    onToggleGuestMode: (Boolean) -> Unit = {},
    onGuestSendTo: (DeviceRecord) -> Unit = {},
    onRespondGuestRequest: (transferId: String, accepted: Boolean) -> Unit = { _, _ -> },
    onToggleWifiDirect: (Boolean) -> Unit = {},
    onToggleAutoClipboard: (Boolean) -> Unit,
    mirrorNotificationsEnabled: Boolean = false,
    notificationAccessGranted: Boolean = false,
    onToggleMirrorNotifications: (Boolean) -> Unit = {},
    onToggleAutoGallery: (Boolean) -> Unit,
    onToggleSortByCategory: (Boolean) -> Unit = {},
    onToggleBleProximity: (Boolean) -> Unit = {},
    onStartWriteNfcSticker: (DeviceRecord) -> Unit = {},
    onDismissWriteNfcSticker: () -> Unit = {},
    onSelectActiveTarget: (DeviceRecord) -> Unit,
    onRequestPair: (DeviceRecord) -> Unit,
    onRespondPair: (requestId: String, accepted: Boolean) -> Unit,
    onUnpairDevice: (DeviceRecord) -> Unit,
    onBeamQuickItem: (QuickBeamItem, DeviceRecord) -> Unit,
    onBeamClipboardTo: (DeviceRecord) -> Unit,
    onPickFileFor: (DeviceRecord) -> Unit,
    onPickFolderFor: (DeviceRecord) -> Unit = {},
    onOpenQuickSheet: () -> Unit,
    onRefreshItems: () -> Unit,
    onReconnect: () -> Unit,
    onSaveSettings: (deviceName: String, token: String, lan: String, ts: String) -> Unit,
    onOpenHistoryItem: (TransferHistoryItem) -> Unit,
    onDismissOutgoing: () -> Unit = {},
    onSkipOutgoingBatchItem: () -> Unit = {},
    onCancelOutgoingBatch: () -> Unit = {},
    onDismissOutgoingBatch: () -> Unit = {},
    onOpenTrackpadRemote: (DeviceRecord) -> Unit = {},
    onLaunchContinuityCapture: (DeviceRecord, String) -> Unit = { _, _ -> },
    onLaunchContinuityWebcam: (DeviceRecord) -> Unit = {},
    onLaunchRemoteDesktop: (DeviceRecord) -> Unit = {},
    remoteTabHandoff: com.veladrop.app.net.RemoteTabHandoff? = null,
    onOpenTabHandoff: (com.veladrop.app.net.RemoteTabHandoff) -> Unit = {},
    onDismissTabHandoff: () -> Unit = {},
    onSendTabHandoff: (DeviceRecord, String, String) -> Unit = { _, _, _ -> },
    wirelessAdbOptIn: Boolean = false,
    onToggleWirelessAdbOptIn: (Boolean) -> Unit = {},
    onNotifyWirelessAdbPcScan: () -> Unit = {},
    onSimulateIncomingPreview: () -> Unit,
) {
    val palette = HmosTheme.colors
    val context = LocalContext.current
    val config = remember(context) { VelaConfig(context) }
    var setupCardDismissed by remember { mutableStateOf(config.setupCardDismissed) }
    var selectedTab by remember { mutableIntStateOf(0) }
    var showSettings by remember { mutableStateOf(false) }
    var showPairByIp by remember { mutableStateOf(false) }
    var showWebDrop by remember { mutableStateOf(false) }
    var sendTabTarget by remember { mutableStateOf<DeviceRecord?>(null) }
    var showManualSetupDialog by remember { mutableStateOf(false) }
    var pickerTargetItem by remember { mutableStateOf<QuickBeamItem?>(null) }
    var unpairTarget by remember { mutableStateOf<DeviceRecord?>(null) }

    LaunchedEffect(Unit) {
        delay(1_200L)
        onPassiveUpdateCheck()
    }

    var guestRemainingSec by remember(guestModeExpiresAtMs) {
        mutableIntStateOf(
            if (guestModeExpiresAtMs > 0L) {
                ((guestModeExpiresAtMs - System.currentTimeMillis()) / 1000L).toInt().coerceAtLeast(0)
            } else {
                0
            },
        )
    }
    LaunchedEffect(guestModeExpiresAtMs) {
        if (guestModeExpiresAtMs <= 0L) {
            guestRemainingSec = 0
            return@LaunchedEffect
        }
        while (true) {
            val rem = ((guestModeExpiresAtMs - System.currentTimeMillis()) / 1000L).toInt().coerceAtLeast(0)
            guestRemainingSec = rem
            if (rem <= 0) {
                onToggleGuestMode(false)
                break
            }
            delay(1_000L)
        }
    }

    var webDropRemainingSec by remember(webDropState.active, webDropState.expiresAtMs) {
        mutableIntStateOf(
            if (webDropState.active && webDropState.expiresAtMs > 0L) {
                ((webDropState.expiresAtMs - System.currentTimeMillis()) / 1000L).toInt().coerceAtLeast(0)
            } else {
                0
            },
        )
    }
    LaunchedEffect(webDropState.active, webDropState.expiresAtMs) {
        if (!webDropState.active || webDropState.expiresAtMs <= 0L) {
            webDropRemainingSec = 0
            return@LaunchedEffect
        }
        while (true) {
            val rem = ((webDropState.expiresAtMs - System.currentTimeMillis()) / 1000L).toInt().coerceAtLeast(0)
            webDropRemainingSec = rem
            if (rem <= 0) {
                onStopWebDrop()
                break
            }
            delay(1_000L)
        }
    }
    val guestModeActive = guestModeExpiresAtMs > 0L && guestRemainingSec > 0

    val statusDot = when {
        pairedPeers.any { it.online } -> palette.onlineDot
        localServerRunning -> palette.accentSoft
        else -> Color(0x38FFFFFF)
    }

    QuickDragBeamHost(
        devices = pairedPeers,
        haptics = haptics,
        onBeamItem = onBeamQuickItem,
        modifier = Modifier.background(palette.background),
    ) { portalState ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.background),
        ) {
            Scaffold(
                containerColor = Color.Transparent,
                bottomBar = {
                    HmosBottomBar(
                        selectedTab = selectedTab,
                        transferCount = history.size,
                        onSelectTab = { selectedTab = it },
                    )
                },
            ) { innerPadding ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .padding(bottom = innerPadding.calculateBottomPadding()),
                ) {
                    // Celestial Editorial Header
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 16.dp, top = 14.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.ic_launcher_vela),
                                contentDescription = "Vela",
                                modifier = Modifier.size(34.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Vela",
                                    color = palette.textPrimary,
                                    fontSize = 23.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = (-0.5).sp,
                                )
                                Spacer(Modifier.height(1.dp))
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.clickable(onClick = onReconnect),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(6.5.dp)
                                            .clip(CircleShape)
                                            .background(statusDot),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = buildString {
                                            append(currentDeviceName)
                                            append(" · ")
                                            val onlineCount = pairedPeers.count { it.online }
                                            when {
                                                onlineCount > 0 -> append("$onlineCount online")
                                                nearbyPeers.isNotEmpty() -> append("${nearbyPeers.size} nearby")
                                                localServerRunning -> append("Discovery active")
                                                else -> append("Starting…")
                                            }
                                        },
                                        color = palette.textSecondary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.width(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            HmosCircleIconButton(
                                icon = Icons.Rounded.QrCode2,
                                desc = "Web Drop / QR",
                                highlighted = webDropState.active,
                            ) {
                                if (!webDropState.active) onStartWebDrop()
                                showWebDrop = true
                            }
                            HmosCircleIconButton(Icons.Rounded.Refresh, "Refresh", onClick = onRefreshItems)
                            HmosCircleIconButton(Icons.Rounded.Settings, "Settings") { showSettings = true }
                        }
                    }

                    // Calm LAN / Tailscale / BLE / NFC Status Strip
                    CelestialTransportStatusStrip(
                        localServerRunning = localServerRunning,
                        tailscaleIp = myTailscaleIp,
                        bleEnabled = bleProximityEnabled,
                        bleStatus = bleStatus,
                        nfcStatus = nfcStatus,
                        onCopyTailscaleIp = { if (myTailscaleIp.isNotBlank()) onCopyText(myTailscaleIp) },
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                    )

                    if (selectedTab == 0) {
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(bottom = 26.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            // Slim Cool Slate-Obsidian update banner when newer release is available or active
                            if (updateState.isBannerVisible) {
                                item(key = "vela_update_banner") {
                                    MonochromeUpdateBanner(
                                        updateState = updateState,
                                        onDownloadOrInstall = onDownloadOrInstallUpdate,
                                        onDismiss = onDismissUpdateBanner,
                                    )
                                }
                            }

                            // Calm optional monochrome card for Vela features (never forced at startup)
                            val overlayPerm = permissions.firstOrNull { it.id == "overlay" }
                            val batteryPerm = permissions.firstOrNull { it.id == "battery" }
                            val hasOverlayPermission = overlayPerm?.granted ?: true
                            val hasBatteryExemption = batteryPerm?.granted ?: true
                            if (VelaConfig.shouldShowSetupCard(hasOverlayPermission, hasBatteryExemption, setupCardDismissed)) {
                                item(key = "calm_jit_setup_card") {
                                    OptionalPortalOverlayCard(
                                        overlayPerm = overlayPerm,
                                        batteryPerm = batteryPerm,
                                        onDismissLater = {
                                            config.setupCardDismissed = true
                                            setupCardDismissed = true
                                        },
                                    )
                                }
                            }
                            val missingLegacyStorage = permissions.firstOrNull { it.id == "legacy_storage" && !it.granted }
                            if (missingLegacyStorage != null) {
                                item {
                                    CompactSetupBanner(
                                        missingCount = 1,
                                        nextLabel = missingLegacyStorage.label,
                                        onOpenSetup = missingLegacyStorage.onGrant,
                                    )
                                }
                            }

                            if (webDropState.active) {
                                item {
                                    ActiveWebDropBanner(
                                        pin = webDropState.pin,
                                        remainingSec = webDropRemainingSec,
                                        sharedCount = webDropState.sharedFiles.size,
                                        onOpenQr = { showWebDrop = true },
                                        onStop = onStopWebDrop,
                                    )
                                }
                            }

                            // Show inline banner for outgoing waiting code (or incoming only if overlay permission isn't granted)
                            val overlayGranted = permissions.firstOrNull { it.id == "overlay" }?.granted == true
                            if (pendingPairRequest != null && (pendingPairRequest.direction == "outgoing" || !overlayGranted)) {
                                item {
                                    PairRequestBannerCard(
                                        request = pendingPairRequest,
                                        onAccept = { onRespondPair(pendingPairRequest.requestId, true) },
                                        onDecline = { onRespondPair(pendingPairRequest.requestId, false) },
                                    )
                                }
                            }

                            // 10.5 Real-Time Browser Tab Handoff 1-line "Continue on..." bar (top of Home, above fold)
                            if (remoteTabHandoff != null && com.veladrop.app.net.TabHandoffHelper.isActive(remoteTabHandoff)) {
                                item {
                                    ContinueTabHandoffBar(
                                        handoff = remoteTabHandoff,
                                        onOpen = {
                                            haptics.hoverTick()
                                            onOpenTabHandoff(remoteTabHandoff)
                                        },
                                        onDismiss = onDismissTabHandoff,
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                    )
                                }
                            }

                            // Section 1: Paired Devices (STRICTLY paired devices appear in Celestial Portal)
                            item {
                                Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                                    SectionHeader("Paired Devices", "${pairedPeers.count { it.online }} online")
                                    Spacer(Modifier.height(8.dp))
                                    if (pairedPeers.isEmpty()) {
                                        CelestialGlassCard(
                                            modifier = Modifier.fillMaxWidth(),
                                            cornerRadius = 22.dp,
                                        ) {
                                            Text(
                                                text = "No paired devices yet. Pair a nearby device on Wi-Fi or via Tailscale below to enable the Celestial Portal.",
                                                color = palette.textSecondary,
                                                fontSize = 13.sp,
                                                lineHeight = 18.sp,
                                                modifier = Modifier.padding(18.dp),
                                            )
                                        }
                                    } else {
                                        CelestialGlassCard(
                                            modifier = Modifier.fillMaxWidth(),
                                            cornerRadius = 24.dp,
                                            elevated = true,
                                        ) {
                                            pairedPeers.forEachIndexed { idx, peer ->
                                                HmosDeviceRow(
                                                    device = peer,
                                                    isActiveTarget = activeTargetId == peer.deviceId || (activeTargetId == null && idx == 0),
                                                    isProximityLocked = proximityLockedDeviceId == peer.deviceId,
                                                    showNfcStickerAction = peer.kind == "pc" && nfcStatus != NfcStatus.UNAVAILABLE,
                                                    onSelect = { onSelectActiveTarget(peer) },
                                                    onSendFile = { onPickFileFor(peer) },
                                                    onSendFolder = { onPickFolderFor(peer) },
                                                    onSendClip = {
                                                        haptics.suctionThud()
                                                        onBeamClipboardTo(peer)
                                                    },
                                                    onWriteNfcSticker = { onStartWriteNfcSticker(peer) },
                                                    onUnpair = { unpairTarget = peer },
                                                )
                                                if (idx < pairedPeers.lastIndex) {
                                                    HorizontalDivider(
                                                        modifier = Modifier.padding(horizontal = 16.dp),
                                                        thickness = 0.6.dp,
                                                        color = palette.hairline,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            // Section 1b: Nearby Unpaired Devices on LAN (Auto-Discovered) + Pair via IP / Tailscale
                            item {
                                Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 4.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "NEARBY",
                                            color = Color(0xFF6E788A),
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            letterSpacing = 0.8.sp,
                                        )
                                        QuietGlassButton(
                                            text = "Pair via IP",
                                            icon = Icons.Rounded.Link,
                                            iconTint = palette.textSecondary,
                                            height = 30.dp,
                                            horizontalPadding = 10.dp,
                                            onClick = { showPairByIp = true },
                                        )
                                    }
                                    if (myTailscaleIp.isNotBlank()) {
                                        Spacer(Modifier.height(8.dp))
                                        CelestialGlassCard(
                                            modifier = Modifier.fillMaxWidth(),
                                            cornerRadius = 18.dp,
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        text = "My Tailscale IP",
                                                        color = palette.textSecondary,
                                                        fontSize = 11.sp,
                                                        fontWeight = FontWeight.Medium,
                                                    )
                                                    Text(
                                                        text = myTailscaleIp,
                                                        color = palette.textPrimary,
                                                        fontSize = 13.5.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                                QuietGlassButton(
                                                    text = "Copy",
                                                    icon = Icons.Rounded.ContentCopy,
                                                    height = 30.dp,
                                                    horizontalPadding = 11.dp,
                                                    onClick = { onCopyText(myTailscaleIp) },
                                                )
                                            }
                                        }
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    if (nearbyPeers.isEmpty()) {
                                        CelestialGlassCard(
                                            modifier = Modifier.fillMaxWidth(),
                                            cornerRadius = 22.dp,
                                        ) {
                                            Text(
                                                text = "Open Vela on your PC or another phone on the same Wi-Fi, or tap Pair via IP above.",
                                                color = palette.textSecondary,
                                                fontSize = 12.5.sp,
                                                lineHeight = 17.sp,
                                                modifier = Modifier.padding(16.dp),
                                            )
                                        }
                                    } else {
                                        CelestialGlassCard(
                                            modifier = Modifier.fillMaxWidth(),
                                            cornerRadius = 24.dp,
                                        ) {
                                            nearbyPeers.forEachIndexed { idx, peer ->
                                                NearbyUnpairedRow(
                                                    device = peer,
                                                    onPair = { onRequestPair(peer) },
                                                    onGuestSend = { onGuestSendTo(peer) },
                                                )
                                                if (idx < nearbyPeers.lastIndex) {
                                                    HorizontalDivider(
                                                        modifier = Modifier.padding(horizontal = 16.dp),
                                                        thickness = 0.6.dp,
                                                        color = palette.hairline,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            // Section 2: Roomier Celestial "Drag Up to Send" Rail Capsule
                            item {
                                CelestialGlassCard(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp),
                                    cornerRadius = 18.dp,
                                    elevated = true,
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 16.dp, end = 14.dp, top = 14.dp, bottom = 12.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Row(
                                            modifier = Modifier.weight(1f),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.KeyboardArrowUp,
                                                contentDescription = null,
                                                tint = palette.textPrimary,
                                                modifier = Modifier.size(20.dp),
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "Drag Up to Send",
                                                    color = palette.textPrimary,
                                                    fontSize = 14.5.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Text(
                                                    text = "Hold & glide upward into portal",
                                                    color = palette.textSecondary,
                                                    fontSize = 11.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        QuietGlassButton(
                                            text = "Quick Sheet",
                                            height = 30.dp,
                                            horizontalPadding = 12.dp,
                                            onClick = onOpenQuickSheet,
                                        )
                                    }
                                    if (quickItems.isEmpty()) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(start = 14.dp, end = 14.dp, bottom = 15.dp)
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(palette.backgroundElevated)
                                                .padding(14.dp),
                                        ) {
                                            Text(
                                                text = "Recent photos, screenshots, and clipboard items appear here. Long-press and glide upward to send.",
                                                color = palette.textSecondary,
                                                fontSize = 12.5.sp,
                                                lineHeight = 17.sp,
                                            )
                                        }
                                    } else {
                                        QuickDragMediaStrip(
                                            items = quickItems,
                                            devices = pairedPeers,
                                            portalState = portalState,
                                            haptics = haptics,
                                            contentPadding = PaddingValues(horizontal = 14.dp),
                                            onQuickTapItem = { item ->
                                                if (pairedPeers.size == 1) {
                                                    haptics.suctionThud()
                                                    onBeamQuickItem(item, pairedPeers.first())
                                                } else if (pairedPeers.isNotEmpty()) {
                                                    haptics.hoverTick()
                                                    pickerTargetItem = item
                                                }
                                            },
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
                                        Spacer(Modifier.height(15.dp))
                                    }
                                }
                            }

                            // Continuity Hub v3.0 (3x2 balanced Cool Slate-Obsidian grid, zero horizontal clip)
                            val continuityPc = pairedPeers.firstOrNull {
                                it.kind.equals("pc", ignoreCase = true) && it.online
                            } ?: pairedPeers.firstOrNull {
                                it.kind.equals("pc", ignoreCase = true)
                            }
                            if (continuityPc != null) {
                                item {
                                    Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                                        SectionHeader("Continuity Hub", continuityPc.name)
                                        Spacer(Modifier.height(8.dp))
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
                                                // Milestone 11: Remote PC primary tile (biometric gated, LAN + Tailscale)
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .clip(RoundedCornerShape(13.dp))
                                                        .background(palette.pillSurface)
                                                        .border(0.8.dp, palette.quietGlassBorder, RoundedCornerShape(13.dp))
                                                        .clickable {
                                                            haptics.hoverTick()
                                                            onLaunchRemoteDesktop(continuityPc)
                                                        }
                                                        .padding(horizontal = 12.dp, vertical = 10.dp),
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
                                                                fontSize = 13.sp,
                                                                fontWeight = FontWeight.SemiBold,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis,
                                                            )
                                                            Text(
                                                                text = "Screen mirror & full control · Biometric lock",
                                                                color = palette.textSecondary,
                                                                fontSize = 11.sp,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis,
                                                            )
                                                        }
                                                    }
                                                    Text(
                                                        text = "Connect",
                                                        color = palette.textPrimary,
                                                        fontSize = 11.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        modifier = Modifier
                                                            .clip(RoundedCornerShape(999.dp))
                                                            .background(palette.card)
                                                            .border(0.8.dp, palette.quietGlassBorder, RoundedCornerShape(999.dp))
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
                                                        label = "Webcam",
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
                                                            sendTabTarget = continuityPc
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
                            }

                            // Section 3: Seamless Sync Switches
                            item {
                                Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                                    SectionHeader("Seamless Sync", null)
                                    Spacer(Modifier.height(8.dp))
                                    CelestialGlassCard(
                                        modifier = Modifier.fillMaxWidth(),
                                        cornerRadius = 18.dp,
                                    ) {
                                        HmosToggleRow(
                                            icon = Icons.Rounded.WifiTethering,
                                            title = "Everyone (10m)",
                                            subtitle = if (guestModeActive) {
                                                "Guest requests open · ${formatCountdownMmSs(guestRemainingSec)} left"
                                            } else {
                                                "Accept 1-time guest transfers without pairing"
                                            },
                                            checked = guestModeActive,
                                            onCheckedChange = onToggleGuestMode,
                                        )
                                        HorizontalDivider(
                                            modifier = Modifier.padding(horizontal = 16.dp),
                                            thickness = 0.6.dp,
                                            color = palette.hairline,
                                        )
                                        HmosToggleRow(
                                            icon = Icons.Rounded.Sync,
                                            title = "Auto Clipboard Sync",
                                            subtitle = if (autoClipboardSync) {
                                                "Syncs copied text across paired devices"
                                            } else {
                                                "Paused"
                                            },
                                            checked = autoClipboardSync,
                                            onCheckedChange = onToggleAutoClipboard,
                                        )
                                        HorizontalDivider(
                                            modifier = Modifier.padding(horizontal = 16.dp),
                                            thickness = 0.6.dp,
                                            color = palette.hairline,
                                        )
                                        HmosToggleRow(
                                            icon = Icons.Rounded.Notifications,
                                            title = "Mirror Notifications & OTP",
                                            subtitle = when {
                                                mirrorNotificationsEnabled && notificationAccessGranted ->
                                                    "Mirrors alerts, OTP copy & quick reply to PC"
                                                mirrorNotificationsEnabled ->
                                                    "Tap to grant Notification Access in Android Settings"
                                                else ->
                                                    "Off (opt-in, 0 MB idle)"
                                            },
                                            checked = mirrorNotificationsEnabled && notificationAccessGranted,
                                            onCheckedChange = onToggleMirrorNotifications,
                                        )
                                        HorizontalDivider(
                                            modifier = Modifier.padding(horizontal = 16.dp),
                                            thickness = 0.6.dp,
                                            color = palette.hairline,
                                        )
                                        HmosToggleRow(
                                            icon = Icons.Rounded.PhotoLibrary,
                                            title = "Auto-Open Media in Gallery",
                                            subtitle = "Open received photos & videos in Gallery",
                                            checked = autoOpenGallery,
                                            onCheckedChange = onToggleAutoGallery,
                                        )
                                        HorizontalDivider(
                                            modifier = Modifier.padding(horizontal = 16.dp),
                                            thickness = 0.6.dp,
                                            color = palette.hairline,
                                        )
                                        HmosToggleRow(
                                            icon = Icons.Rounded.Folder,
                                            title = "Auto-Sort by File Category",
                                            subtitle = if (sortByCategory) {
                                                "Sort into Download/Vela/<Category> folders"
                                            } else {
                                                "Save directly to Download/Vela"
                                            },
                                            checked = sortByCategory,
                                            onCheckedChange = onToggleSortByCategory,
                                        )
                                        HorizontalDivider(
                                            modifier = Modifier.padding(horizontal = 16.dp),
                                            thickness = 0.6.dp,
                                            color = palette.hairline,
                                        )
                                        val proximitySub = buildString {
                                            append("BLE ")
                                            append(if (bleProximityEnabled) bleStatus.label else "Paused")
                                            if (nfcStatus != NfcStatus.UNAVAILABLE) {
                                                append(" · NFC ")
                                                append(nfcStatus.label)
                                            }
                                        }
                                        HmosToggleRow(
                                            icon = Icons.AutoMirrored.Rounded.BluetoothSearching,
                                            title = "BLE Proximity & Touch",
                                            subtitle = proximitySub,
                                            checked = bleProximityEnabled,
                                            onCheckedChange = onToggleBleProximity,
                                        )
                                        HorizontalDivider(
                                            modifier = Modifier.padding(horizontal = 16.dp),
                                            thickness = 0.6.dp,
                                            color = palette.hairline,
                                        )
                                        HmosToggleRow(
                                            icon = Icons.Rounded.Devices,
                                            title = "Wi-Fi Direct (Router-Free)",
                                            subtitle = if (wifiDirectEnabled) {
                                                wifiDirectState.label
                                            } else {
                                                "Direct phone-to-phone without a Wi-Fi router"
                                            },
                                            checked = wifiDirectEnabled,
                                            onCheckedChange = onToggleWifiDirect,
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        // Tab 1: Activity & System Access
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            if (permissions.any { !it.granted }) {
                                item {
                                    PermissionStripCard(permissions = permissions)
                                }
                            }

                            item {
                                SectionHeader("Recent Transfers", "${history.size}")
                            }

                            if (history.isEmpty()) {
                                item {
                                    CelestialGlassCard(
                                        modifier = Modifier.fillMaxWidth(),
                                        cornerRadius = 24.dp,
                                    ) {
                                        Text(
                                            text = "No transfers yet. Share a photo or drag any file upward to send.",
                                            color = palette.textSecondary,
                                            fontSize = 13.sp,
                                            modifier = Modifier.padding(20.dp),
                                        )
                                    }
                                }
                            } else {
                                item {
                                    CelestialGlassCard(
                                        modifier = Modifier.fillMaxWidth(),
                                        cornerRadius = 24.dp,
                                    ) {
                                        history.forEachIndexed { idx, item ->
                                            TransferHistoryRow(item = item, onClick = { onOpenHistoryItem(item) })
                                            if (idx < history.lastIndex) {
                                                HorizontalDivider(
                                                    modifier = Modifier.padding(horizontal = 16.dp),
                                                    thickness = 0.6.dp,
                                                    color = palette.hairline,
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            if (permissions.all { it.granted }) {
                                item {
                                    PermissionStripCard(permissions = permissions)
                                }
                            }
                            item { Spacer(Modifier.height(16.dp)) }
                        }
                    }
                }
            }

            // Outgoing Batch Liquid Glass Capsule (in-app synced view; floating system overlay hides while MainActivity is visible)
            AnimatedVisibility(
                visible = outgoingBatch != null,
                enter = fadeIn(tween(260, easing = FastOutSlowInEasing)) + slideInVertically(tween(260, easing = FastOutSlowInEasing)) { it / 2 },
                exit = fadeOut(tween(360, easing = FastOutSlowInEasing)) + slideOutVertically(tween(360, easing = FastOutSlowInEasing)) { -it / 3 },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 82.dp, start = 16.dp, end = 16.dp),
            ) {
                outgoingBatch?.let { batch ->
                    OutgoingBatchProgressCapsule(
                        batch = batch,
                        onSkipItem = onSkipOutgoingBatchItem,
                        onCancel = onCancelOutgoingBatch,
                        onDismiss = onDismissOutgoingBatch,
                    )
                }
            }

            // Outgoing Single-File Liquid Glass Capsule (hidden whenever outgoingBatch is active to avoid overlap)
            AnimatedVisibility(
                visible = outgoing != null && outgoingBatch == null,
                enter = fadeIn(tween(260, easing = FastOutSlowInEasing)) + slideInVertically(tween(260, easing = FastOutSlowInEasing)) { it / 2 },
                exit = fadeOut(tween(400, easing = FastOutSlowInEasing)) + slideOutVertically(tween(400, easing = FastOutSlowInEasing)) { -it / 3 },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 82.dp, start = 16.dp, end = 16.dp),
            ) {
                outgoing?.let { out ->
                    val scope = rememberCoroutineScope()
                    val emerge = remember(out.transferId) { Animatable(0f) }
                    val dismissAnim = remember(out.transferId) { Animatable(0f) }
                    var dragX by remember(out.transferId) { mutableFloatStateOf(0f) }
                    var dragY by remember(out.transferId) { mutableFloatStateOf(0f) }
                    var touching by remember(out.transferId) { mutableStateOf(false) }
                    var dismissing by remember(out.transferId) { mutableStateOf(false) }
                    val shaderTime = rememberShaderTime(active = true)

                    val animX by animateFloatAsState(
                        targetValue = dragX,
                        animationSpec = spring(dampingRatio = 0.80f, stiffness = Spring.StiffnessMedium),
                        label = "outDragX",
                    )
                    val animY by animateFloatAsState(
                        targetValue = dragY,
                        animationSpec = spring(dampingRatio = 0.80f, stiffness = Spring.StiffnessMedium),
                        label = "outDragY",
                    )

                    fun warpDismiss() {
                        if (dismissing) return
                        dismissing = true
                        scope.launch {
                            dismissAnim.animateTo(1f, tween(400, easing = FastOutSlowInEasing))
                            onDismissOutgoing()
                        }
                    }

                    LaunchedEffect(out.transferId) {
                        emerge.snapTo(0f)
                        dismissAnim.snapTo(0f)
                        emerge.animateTo(1f, spring(dampingRatio = 0.82f, stiffness = 240f))
                    }

                    LaunchedEffect(out.transferId, out.completed, touching) {
                        if (out.completed && !touching && !dismissing) {
                            delay(1800L)
                            warpDismiss()
                        }
                    }

                    val e = emerge.value.coerceIn(0f, 1f)
                    val d = dismissAnim.value.coerceIn(0f, 1f)
                    val sideNorm = (animX / 360f).coerceIn(-1f, 1f)
                    val vertWarp = (abs(animY) / 210f).coerceIn(0f, 1f)
                    val warp = ((1f - e) * 0.42f + vertWarp * 0.48f + d * 0.64f).coerceIn(0f, 0.88f)
                    val shape = RoundedCornerShape(26.dp)

                    Box(
                        modifier = Modifier
                            .widthIn(min = 256.dp, max = 286.dp)
                            .height(52.dp)
                            .graphicsLayer {
                                translationX = animX * (1f - d * 0.35f)
                                translationY = animY + (1f - e) * 24f - d * 56f
                                val scX = (0.88f + 0.12f * e) * (1f - d * 0.54f)
                                val scY = (0.88f + 0.12f * e) * (1f - d * 0.48f)
                                scaleX = scX
                                scaleY = scY
                                alpha = (e * (1f - d)).coerceIn(0f, 1f)
                            }
                            .portalCardWarp(
                                warp = warp,
                                anchorX = 0.5f,
                                swipeX = sideNorm,
                                timeProvider = { shaderTime.value },
                            )
                            .pointerInput(out.transferId) {
                                detectDragGestures(
                                    onDragStart = { touching = true },
                                    onDrag = { change, amount ->
                                        if (dismissing) return@detectDragGestures
                                        change.consume()
                                        dragX += amount.x
                                        dragY += amount.y
                                    },
                                    onDragEnd = {
                                        if (dismissing) return@detectDragGestures
                                        if (abs(dragY) > 62f || abs(dragX) > 110f) {
                                            warpDismiss()
                                        } else {
                                            dragX = 0f
                                            dragY = 0f
                                            touching = false
                                        }
                                    },
                                    onDragCancel = {
                                        if (!dismissing) {
                                            dragX = 0f
                                            dragY = 0f
                                            touching = false
                                        }
                                    },
                                )
                            }
                            .shadow(16.dp, shape, ambientColor = Color.Black.copy(alpha = 0.38f))
                            .celestialIslandSurface(cornerRadius = 26.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (!out.ok) CelestialPalette.TextSecondary else CelestialPalette.IceCyanLight,
                                    ),
                            )
                            Spacer(Modifier.width(9.dp))
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Text(
                                    text = if (out.completed) {
                                        if (out.ok) {
                                            "Sent to ${out.targetName}"
                                        } else {
                                            val reason = BeamTransferEngine.formatConciseFailureReason(out.error)
                                            if (reason.isNotEmpty()) "Send failed · $reason" else "Send failed"
                                        }
                                    } else {
                                        "Sending · ${out.pct}%"
                                    },
                                    color = CelestialPalette.TextPrimary,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = out.filename,
                                    color = CelestialPalette.TextSecondary,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Box(
                                modifier = Modifier
                                    .size(26.dp)
                                    .clip(CircleShape)
                                    .background(CelestialPalette.QuietButtonBg)
                                    .clickable { warpDismiss() },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Dismiss",
                                    tint = CelestialPalette.QuietIcon,
                                    modifier = Modifier.size(13.dp),
                                )
                            }
                        }
                        CelestialBottomFilament(
                            progress = (out.pct / 100f).coerceIn(0f, 1f),
                            modifier = Modifier.matchParentSize(),
                        )
                    }
                }
            }
        }
    }

    val permissionDialogOpen = (showPermissionDialog || showManualSetupDialog) && permissions.any { !it.granted }
    if (permissionDialogOpen) {
        GuidedPermissionDialog(
            permissions = permissions,
            onDismiss = {
                showManualSetupDialog = false
                onDismissPermissionDialog()
            },
        )
    }

    pickerTargetItem?.let { item ->
        TapToPickTargetDialog(
            item = item,
            pairedPeers = pairedPeers,
            haptics = haptics,
            onBeamQuickItem = onBeamQuickItem,
            onDismiss = { pickerTargetItem = null },
        )
    }

    if (showPairByIp) {
        PairByIpDialog(
            onPairByIp = onPairByIp,
            onDismiss = { showPairByIp = false },
        )
    }

    sendTabTarget?.let { target ->
        SendTabHandoffDialog(
            targetName = target.name,
            onSend = { url, title -> onSendTabHandoff(target, url, title) },
            onDismiss = { sendTabTarget = null },
        )
    }

    if (showSettings) {
        HomeSettingsDialog(
            currentDeviceName = currentDeviceName,
            currentToken = currentToken,
            currentLanServer = currentLanServer,
            currentTsServer = currentTsServer,
            permissions = permissions,
            updateState = updateState,
            soundEnabled = soundEnabled,
            soundVolume = soundVolume,
            clipboardSoundEnabled = clipboardSoundEnabled,
            onToggleSoundEnabled = onToggleSoundEnabled,
            onChangeSoundVolume = onChangeSoundVolume,
            onPreviewSoundVolume = onPreviewSoundVolume,
            onToggleClipboardSound = onToggleClipboardSound,
            onToggleAutoCheckUpdates = onToggleAutoCheckUpdates,
            onCheckForUpdates = onCheckForUpdates,
            onDownloadOrInstallUpdate = onDownloadOrInstallUpdate,
            onSaveSettings = onSaveSettings,
            wirelessAdbOptIn = wirelessAdbOptIn,
            onToggleWirelessAdbOptIn = onToggleWirelessAdbOptIn,
            onNotifyWirelessAdbPcScan = onNotifyWirelessAdbPcScan,
            onSimulateIncomingPreview = onSimulateIncomingPreview,
            onDismiss = { showSettings = false },
        )
    }

    if (showWebDrop) {
        WebDropQrDialog(
            myLanIp = myLanIp,
            myTailscaleIp = myTailscaleIp,
            localHttpPort = localHttpPort,
            webDropState = webDropState,
            webDropRemainingSec = webDropRemainingSec,
            onStartWebDrop = onStartWebDrop,
            onStopWebDrop = onStopWebDrop,
            onPickWebDropFiles = onPickWebDropFiles,
            onRemoveWebDropFile = onRemoveWebDropFile,
            onCopyText = onCopyText,
            onDismiss = { showWebDrop = false },
        )
    }

    val overlayGrantedForGuest = permissions.firstOrNull { it.id == "overlay" }?.granted == true
    if (pendingGuestRequest != null && !overlayGrantedForGuest) {
        GuestRequestFallbackDialog(
            request = pendingGuestRequest,
            onRespondGuestRequest = onRespondGuestRequest,
        )
    }

    unpairTarget?.let { target ->
        UnpairConfirmDialog(
            target = target,
            onConfirmUnpair = onUnpairDevice,
            onDismiss = { unpairTarget = null },
        )
    }

    nfcWriteTarget?.let { target ->
        WriteNfcStickerDialog(
            target = target,
            nfcStatus = nfcStatus,
            nfcWriteStatus = nfcWriteStatus,
            nfcWriteSuccess = nfcWriteSuccess,
            onDismiss = onDismissWriteNfcSticker,
        )
    }
}

