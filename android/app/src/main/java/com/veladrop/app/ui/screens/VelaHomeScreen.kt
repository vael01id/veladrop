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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Settings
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
import com.veladrop.app.net.RemoteTabHandoff
import com.veladrop.app.net.TabHandoffHelper
import com.veladrop.app.net.WebDropUiState
import com.veladrop.app.net.WifiDirectState
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.protocol.OutgoingBatchState
import com.veladrop.app.protocol.PendingPairRequest
import com.veladrop.app.ui.components.CelestialBottomFilament
import com.veladrop.app.ui.components.CelestialGlassCard
import com.veladrop.app.ui.components.OutgoingBatchProgressCapsule
import com.veladrop.app.ui.components.QuickDragBeamHost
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
    remoteTabHandoff: RemoteTabHandoff? = null,
    onOpenTabHandoff: (RemoteTabHandoff) -> Unit = {},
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
    var deviceDetailsTarget by remember { mutableStateOf<DeviceRecord?>(null) }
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
    val onlineCount = pairedPeers.count { it.online }
    val statusDot = when {
        onlineCount > 0 -> palette.onlineDot
        localServerRunning -> palette.accent
        else -> palette.textMuted
    }
    val statusPillLabel = when {
        onlineCount > 0 -> "$onlineCount ready"
        nearbyPeers.isNotEmpty() -> "${nearbyPeers.size} nearby"
        localServerRunning -> "Ready"
        else -> "Starting"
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
                    // Minimal v3.0 Top Bar (Logo + Status Pill + QR & Settings)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 18.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.ic_launcher_vela),
                                contentDescription = "Vela",
                                modifier = Modifier.size(30.dp),
                            )
                            Text(
                                text = "Vela",
                                color = palette.textPrimary,
                                fontSize = 21.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = (-0.5).sp,
                            )
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(palette.card)
                                    .border(0.8.dp, palette.hairline, RoundedCornerShape(999.dp))
                                    .clickable(onClick = onRefreshItems)
                                    .padding(horizontal = 9.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(statusDot),
                                )
                                Text(
                                    text = statusPillLabel,
                                    color = palette.textSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                )
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            HmosCircleIconButton(
                                icon = Icons.Rounded.QrCode2,
                                desc = "Web Drop",
                                highlighted = webDropState.active,
                            ) {
                                if (!webDropState.active) onStartWebDrop()
                                showWebDrop = true
                            }
                            HmosCircleIconButton(
                                icon = Icons.Rounded.Settings,
                                desc = "Settings",
                            ) {
                                showSettings = true
                            }
                        }
                    }

                    if (selectedTab == 0) {
                        val overlayPerm = permissions.firstOrNull { it.id == "overlay" }
                        val batteryPerm = permissions.firstOrNull { it.id == "battery" }
                        val hasOverlayPermission = overlayPerm?.granted ?: true
                        val hasBatteryExemption = batteryPerm?.granted ?: true
                        val missingLegacyStorage = permissions.firstOrNull { it.id == "legacy_storage" && !it.granted }
                        val overlayGranted = overlayPerm?.granted == true

                        val continuityPc = remember(pairedPeers, activeTargetId) {
                            pairedPeers.firstOrNull {
                                it.deviceId == activeTargetId && it.kind.equals("pc", ignoreCase = true) && it.online
                            } ?: pairedPeers.firstOrNull {
                                it.kind.equals("pc", ignoreCase = true) && it.online
                            } ?: pairedPeers.firstOrNull {
                                it.kind.equals("pc", ignoreCase = true)
                            }
                        }

                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(top = 2.dp, bottom = 26.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            if (updateState.isBannerVisible) {
                                item(key = "vela_update_banner") {
                                    MonochromeUpdateBanner(
                                        updateState = updateState,
                                        onDownloadOrInstall = onDownloadOrInstallUpdate,
                                        onDismiss = onDismissUpdateBanner,
                                    )
                                }
                            }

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

                            if (missingLegacyStorage != null) {
                                item(key = "legacy_storage_banner") {
                                    CompactSetupBanner(
                                        missingCount = 1,
                                        nextLabel = missingLegacyStorage.label,
                                        onOpenSetup = missingLegacyStorage.onGrant,
                                    )
                                }
                            }

                            if (webDropState.active) {
                                item(key = "active_web_drop_banner") {
                                    ActiveWebDropBanner(
                                        pin = webDropState.pin,
                                        remainingSec = webDropRemainingSec,
                                        sharedCount = webDropState.sharedFiles.size,
                                        onOpenQr = { showWebDrop = true },
                                        onStop = onStopWebDrop,
                                    )
                                }
                            }

                            if (guestModeActive) {
                                item(key = "active_guest_mode_banner") {
                                    ActiveGuestModeBanner(
                                        remainingSec = guestRemainingSec,
                                        onDisable = { onToggleGuestMode(false) },
                                    )
                                }
                            }

                            if (pendingPairRequest != null && (pendingPairRequest.direction == "outgoing" || !overlayGranted)) {
                                item(key = "pending_pair_request") {
                                    PairRequestBannerCard(
                                        request = pendingPairRequest,
                                        onAccept = { onRespondPair(pendingPairRequest.requestId, true) },
                                        onDecline = { onRespondPair(pendingPairRequest.requestId, false) },
                                    )
                                }
                            }

                            // 2. Thin dismissible Tab Handoff Pill (only when active)
                            if (remoteTabHandoff != null && TabHandoffHelper.isActive(remoteTabHandoff)) {
                                item(key = "tab_handoff_pill") {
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

                            // 3. Active Paired Device Hero Card + Offline (N) + Quick Actions
                            item(key = "active_device_hero") {
                                ActiveDeviceHeroCard(
                                    pairedPeers = pairedPeers,
                                    activeTargetId = activeTargetId,
                                    proximityLockedDeviceId = proximityLockedDeviceId,
                                    haptics = haptics,
                                    onSelectActiveTarget = onSelectActiveTarget,
                                    onInspectDevice = { deviceDetailsTarget = it },
                                    onSendFile = onPickFileFor,
                                    onSendFolder = onPickFolderFor,
                                    onSendClip = onBeamClipboardTo,
                                    onOpenPairByIp = { showPairByIp = true },
                                )
                            }

                            // 4. Continuity Hub Grid
                            if (continuityPc != null) {
                                item(key = "continuity_hub") {
                                    ContinuityHubSection(
                                        continuityPc = continuityPc,
                                        haptics = haptics,
                                        onLaunchRemoteDesktop = onLaunchRemoteDesktop,
                                        onOpenTrackpadRemote = onOpenTrackpadRemote,
                                        onLaunchContinuityWebcam = onLaunchContinuityWebcam,
                                        onLaunchContinuityCapture = onLaunchContinuityCapture,
                                        onOpenSendTab = { sendTabTarget = it },
                                    )
                                }
                            }

                            // 5. Drag Up to Send Strip
                            item(key = "drag_up_strip") {
                                DragUpStripCard(
                                    quickItems = quickItems,
                                    pairedPeers = pairedPeers,
                                    portalState = portalState,
                                    haptics = haptics,
                                    onOpenQuickSheet = onOpenQuickSheet,
                                    onQuickTapItem = { item ->
                                        if (pairedPeers.size == 1) {
                                            haptics.suctionThud()
                                            onBeamQuickItem(item, pairedPeers.first())
                                        } else if (pairedPeers.isNotEmpty()) {
                                            haptics.hoverTick()
                                            pickerTargetItem = item
                                        }
                                    },
                                    onBeamQuickItem = onBeamQuickItem,
                                )
                            }

                            // Compact Nearby & Pair by Address
                            item(key = "nearby_devices") {
                                NearbyDevicesSection(
                                    nearbyPeers = nearbyPeers,
                                    onPair = onRequestPair,
                                    onGuestSend = onGuestSendTo,
                                    onOpenPairByIp = { showPairByIp = true },
                                )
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
                                        cornerRadius = 18.dp,
                                    ) {
                                        Text(
                                            text = "No transfers yet. Send a file or drag media upward to share.",
                                            color = palette.textSecondary,
                                            fontSize = 13.sp,
                                            modifier = Modifier.padding(18.dp),
                                        )
                                    }
                                }
                            } else {
                                item {
                                    CelestialGlassCard(
                                        modifier = Modifier.fillMaxWidth(),
                                        cornerRadius = 18.dp,
                                    ) {
                                        history.forEachIndexed { idx, item ->
                                            TransferHistoryRow(item = item, onClick = { onOpenHistoryItem(item) })
                                            if (idx < history.lastIndex) {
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

            // Outgoing Batch Capsule
            AnimatedVisibility(
                visible = outgoingBatch != null,
                enter = fadeIn(tween(260, easing = FastOutSlowInEasing)) + slideInVertically(tween(260, easing = FastOutSlowInEasing)) { it / 2 },
                exit = fadeOut(tween(360, easing = FastOutSlowInEasing)) + slideOutVertically(tween(360, easing = FastOutSlowInEasing)) { -it / 3 },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 78.dp, start = 16.dp, end = 16.dp),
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

            // Outgoing Single-File Capsule
            AnimatedVisibility(
                visible = outgoing != null && outgoingBatch == null,
                enter = fadeIn(tween(260, easing = FastOutSlowInEasing)) + slideInVertically(tween(260, easing = FastOutSlowInEasing)) { it / 2 },
                exit = fadeOut(tween(400, easing = FastOutSlowInEasing)) + slideOutVertically(tween(400, easing = FastOutSlowInEasing)) { -it / 3 },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 78.dp, start = 16.dp, end = 16.dp),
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
                                    .background(if (!out.ok) palette.error else palette.textPrimary),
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
                                    color = palette.textPrimary,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = out.filename,
                                    color = palette.textSecondary,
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
                                    .background(palette.pillSurface)
                                    .clickable { warpDismiss() },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Dismiss",
                                    tint = palette.textSecondary,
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

    if (showPermissionDialog && permissions.any { !it.granted }) {
        GuidedPermissionDialog(
            permissions = permissions,
            onDismiss = onDismissPermissionDialog,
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

    deviceDetailsTarget?.let { target ->
        DeviceDetailsDialog(
            device = target,
            showNfcStickerAction = target.kind.equals("pc", ignoreCase = true) && nfcStatus != NfcStatus.UNAVAILABLE,
            onSendTab = { sendTabTarget = target },
            onWriteNfcSticker = { onStartWriteNfcSticker(target) },
            onRequestUnpair = { unpairTarget = target },
            onCopyText = onCopyText,
            onDismiss = { deviceDetailsTarget = null },
        )
    }

    if (showSettings) {
        HomeSettingsDialog(
            currentDeviceName = currentDeviceName,
            currentToken = currentToken,
            currentLanServer = currentLanServer,
            currentTsServer = currentTsServer,
            myLanIp = myLanIp,
            myTailscaleIp = myTailscaleIp,
            localHttpPort = localHttpPort,
            localServerRunning = localServerRunning,
            permissions = permissions,
            autoClipboardSync = autoClipboardSync,
            autoOpenGallery = autoOpenGallery,
            sortByCategory = sortByCategory,
            guestModeActive = guestModeActive,
            guestRemainingSec = guestRemainingSec,
            mirrorNotificationsEnabled = mirrorNotificationsEnabled,
            notificationAccessGranted = notificationAccessGranted,
            bleProximityEnabled = bleProximityEnabled,
            bleStatus = bleStatus,
            nfcStatus = nfcStatus,
            wifiDirectEnabled = wifiDirectEnabled,
            wifiDirectState = wifiDirectState,
            updateState = updateState,
            soundEnabled = soundEnabled,
            soundVolume = soundVolume,
            clipboardSoundEnabled = clipboardSoundEnabled,
            wirelessAdbOptIn = wirelessAdbOptIn,
            onToggleGuestMode = onToggleGuestMode,
            onToggleAutoClipboard = onToggleAutoClipboard,
            onToggleAutoGallery = onToggleAutoGallery,
            onToggleSortByCategory = onToggleSortByCategory,
            onToggleMirrorNotifications = onToggleMirrorNotifications,
            onToggleBleProximity = onToggleBleProximity,
            onToggleWifiDirect = onToggleWifiDirect,
            onToggleSoundEnabled = onToggleSoundEnabled,
            onChangeSoundVolume = onChangeSoundVolume,
            onPreviewSoundVolume = onPreviewSoundVolume,
            onToggleClipboardSound = onToggleClipboardSound,
            onToggleAutoCheckUpdates = onToggleAutoCheckUpdates,
            onCheckForUpdates = onCheckForUpdates,
            onDownloadOrInstallUpdate = onDownloadOrInstallUpdate,
            onCopyText = onCopyText,
            onReconnect = onReconnect,
            onSaveSettings = onSaveSettings,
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
