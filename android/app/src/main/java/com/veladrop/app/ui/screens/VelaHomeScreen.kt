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
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.BluetoothSearching
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Nfc
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.veladrop.app.R
import com.veladrop.app.data.ConnectionStatus
import com.veladrop.app.data.OutgoingBeamState
import com.veladrop.app.data.PendingGuestRequest
import com.veladrop.app.data.QuickBeamItem
import com.veladrop.app.data.TransferHistoryItem
import com.veladrop.app.net.BeamTransferEngine
import com.veladrop.app.net.BleProximityStatus
import com.veladrop.app.net.NetworkUtils
import com.veladrop.app.net.NfcPairUriCodec
import com.veladrop.app.net.NfcStatus
import com.veladrop.app.net.OfflineQrEncoder
import com.veladrop.app.net.QrEccLevel
import com.veladrop.app.net.WebDropUiState
import com.veladrop.app.net.WifiDirectState
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.protocol.OutgoingBatchState
import com.veladrop.app.protocol.PendingPairRequest
import com.veladrop.app.protocol.ProtocolConstants
import com.veladrop.app.ui.components.ActiveSuctionAnim
import com.veladrop.app.ui.components.CelestialBottomFilament
import com.veladrop.app.ui.components.CelestialDialog
import com.veladrop.app.ui.components.CelestialGlassCard
import com.veladrop.app.ui.components.CelestialPalette
import com.veladrop.app.ui.components.CelestialSwitch
import com.veladrop.app.ui.components.CelestialTextField
import com.veladrop.app.ui.components.OutgoingBatchProgressCapsule
import com.veladrop.app.ui.components.PearlPrimaryButton
import com.veladrop.app.ui.components.QuickDragBeamHost
import com.veladrop.app.ui.components.QuickDragMediaStrip
import com.veladrop.app.ui.components.QuietGlassButton
import com.veladrop.app.ui.components.celestialGlassSurface
import com.veladrop.app.ui.components.celestialIslandSurface
import com.veladrop.app.ui.haptics.VelaHaptics
import com.veladrop.app.ui.shaders.portalCardWarp
import com.veladrop.app.ui.shaders.rememberShaderTime
import com.veladrop.app.ui.theme.HmosTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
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
    onSimulateIncomingPreview: () -> Unit,
) {
    val palette = HmosTheme.colors
    var selectedTab by remember { mutableIntStateOf(0) }
    var showSettings by remember { mutableStateOf(false) }
    var showPairByIp by remember { mutableStateOf(false) }
    var showWebDrop by remember { mutableStateOf(false) }
    var showManualSetupDialog by remember { mutableStateOf(false) }
    var pickerTargetItem by remember { mutableStateOf<QuickBeamItem?>(null) }
    var unpairTarget by remember { mutableStateOf<DeviceRecord?>(null) }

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
        else -> palette.queueText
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
                .background(palette.background)
                .drawBehind {
                    // Subtle lunar ambient glow behind top Vela emblem header
                    drawRect(
                        brush = Brush.radialGradient(
                            0.0f to Color(0x1DBAE6FD),
                            0.42f to Color(0x0A93C5FD),
                            1.0f to Color.Transparent,
                            center = Offset(size.width * 0.24f, 64.dp.toPx()),
                            radius = size.width * 0.88f,
                        ),
                    )
                    drawRect(
                        brush = Brush.verticalGradient(
                            0.0f to Color(0x10E2F0FF),
                            0.18f to Color.Transparent,
                            startY = 0f,
                            endY = 220.dp.toPx(),
                        ),
                    )
                },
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
                                modifier = Modifier.size(38.dp),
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
                            // Compact Obsidian Glass setup banner whenever permissions remain ungranted
                            val missingPerms = permissions.filter { !it.granted }
                            if (missingPerms.isNotEmpty()) {
                                item {
                                    CompactSetupBanner(
                                        missingCount = missingPerms.size,
                                        nextLabel = missingPerms.first().label,
                                        onOpenSetup = { showManualSetupDialog = true },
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
                                            text = "Nearby on Wi-Fi / LAN",
                                            color = palette.textPrimary,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        QuietGlassButton(
                                            text = "Pair via IP",
                                            icon = Icons.Rounded.Link,
                                            iconTint = palette.accentSoft,
                                            height = 31.dp,
                                            horizontalPadding = 11.dp,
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
                                    cornerRadius = 26.dp,
                                    elevated = true,
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 16.dp, end = 14.dp, top = 15.dp, bottom = 12.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Row(
                                            modifier = Modifier.weight(1f),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(30.dp)
                                                    .clip(CircleShape)
                                                    .background(Color(0x18BAE6FD))
                                                    .border(0.75.dp, Color(0x42BAE6FD), CircleShape),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.KeyboardArrowUp,
                                                    contentDescription = null,
                                                    tint = palette.accentSoft,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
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
                                            height = 31.dp,
                                            horizontalPadding = 12.dp,
                                            onClick = onOpenQuickSheet,
                                        )
                                    }
                                    if (quickItems.isEmpty()) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(start = 14.dp, end = 14.dp, bottom = 15.dp)
                                                .clip(RoundedCornerShape(18.dp))
                                                .background(Color(0xFF070B14))
                                                .border(0.7.dp, palette.hairline, RoundedCornerShape(18.dp))
                                                .padding(16.dp),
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

                            // Section 3: Seamless Sync Switches
                            item {
                                Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                                    SectionHeader("Seamless Sync", null)
                                    Spacer(Modifier.height(8.dp))
                                    CelestialGlassCard(
                                        modifier = Modifier.fillMaxWidth(),
                                        cornerRadius = 24.dp,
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
                                                "Sort into Pictures, Movies & Download categories"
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

    // First-run & manual guided permission setup popup (CelestialDialog)
    val permissionDialogOpen = (showPermissionDialog || showManualSetupDialog) && permissions.any { !it.granted }
    if (permissionDialogOpen) {
        val nextMissing = permissions.firstOrNull { !it.granted }
        val closeSetup = {
            showManualSetupDialog = false
            onDismissPermissionDialog()
        }
        CelestialDialog(
            onDismissRequest = closeSetup,
            title = "Set up Vela",
            subtitle = "Allow these so Celestial Portal, notifications, and nearby discovery work automatically.",
            actions = {
                QuietGlassButton(text = "Later", height = 36.dp, onClick = closeSetup)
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
                            .background(Color(0xFF0A101D))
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

    // Tap-to-pick target dialog (CelestialDialog)
    pickerTargetItem?.let { item ->
        CelestialDialog(
            onDismissRequest = { pickerTargetItem = null },
            title = "Send \"${item.label}\"",
            subtitle = "Choose a paired device or long-press and glide upward.",
            actions = {
                QuietGlassButton(text = "Cancel", height = 36.dp, onClick = { pickerTargetItem = null })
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
                                pickerTargetItem = null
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
                                    .background(if (dev.online) palette.onlineDot else palette.queueText),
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

    // Pair via IP / Tailscale dialog (CelestialDialog)
    if (showPairByIp) {
        var ipInput by remember { mutableStateOf("") }
        var probing by remember { mutableStateOf(false) }
        var errorMsg by remember { mutableStateOf<String?>(null) }

        CelestialDialog(
            onDismissRequest = { if (!probing) showPairByIp = false },
            title = "Pair via IP / Tailscale",
            subtitle = "Enter a Tailscale IP (100.x.y.z) or LAN IP. Port is optional (probes :3102 & :3103).",
            actions = {
                QuietGlassButton(
                    text = "Cancel",
                    enabled = !probing,
                    height = 36.dp,
                    onClick = { showPairByIp = false },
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
                                showPairByIp = false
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

    // Settings dialog (CelestialDialog)
    if (showSettings) {
        var devName by remember { mutableStateOf(currentDeviceName) }
        var tok by remember { mutableStateOf(currentToken) }
        var lan by remember { mutableStateOf(currentLanServer) }
        var ts by remember { mutableStateOf(currentTsServer) }

        CelestialDialog(
            onDismissRequest = { showSettings = false },
            title = "Vela Settings",
            subtitle = "Local identity and optional relay fallback.",
            actions = {
                QuietGlassButton(text = "Close", height = 36.dp, onClick = { showSettings = false })
                PearlPrimaryButton(
                    text = "Save",
                    height = 36.dp,
                    onClick = {
                        showSettings = false
                        onSaveSettings(devName, tok, lan, ts)
                    },
                )
            },
        ) {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CelestialTextField(value = devName, onValueChange = { devName = it }, label = "Device Name")
                CelestialTextField(value = lan, onValueChange = { lan = it }, label = "Optional Relay Server (host:port)")
                CelestialTextField(value = ts, onValueChange = { ts = it }, label = "Optional Fallback Relay")
                CelestialTextField(value = tok, onValueChange = { tok = it }, label = "Optional Relay Token")
                Spacer(Modifier.height(2.dp))
                QuietGlassButton(
                    text = "Preview Celestial Incoming Portal",
                    iconTint = palette.accentSoft,
                    textColor = palette.accentSoft,
                    height = 36.dp,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        showSettings = false
                        onSimulateIncomingPreview()
                    },
                )
            }
        }
    }

    // Web Drop / Offline QR CelestialDialog
    if (showWebDrop) {
        val lanHost = myLanIp.ifBlank { myTailscaleIp.ifBlank { "127.0.0.1" } }
        val dropBaseUrl = "http://$lanHost:$localHttpPort/drop"
        val dropQrUrl = if (webDropState.pin.isNotBlank()) "$dropBaseUrl?pin=${webDropState.pin}" else dropBaseUrl
        val formattedPin = if (webDropState.pin.length == 6) {
            "${webDropState.pin.substring(0, 3)} ${webDropState.pin.substring(3)}"
        } else {
            webDropState.pin
        }
        CelestialDialog(
            onDismissRequest = { showWebDrop = false },
            title = "Web Drop · Offline QR",
            subtitle = if (webDropState.active) {
                "Scan on any phone or PC on the same Wi-Fi — no app required."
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
                            showWebDrop = false
                        },
                    )
                    PearlPrimaryButton(
                        text = "Done",
                        height = 36.dp,
                        onClick = { showWebDrop = false },
                    )
                } else {
                    QuietGlassButton(text = "Close", height = 36.dp, onClick = { showWebDrop = false })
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
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color(0xFFF4FAFF))
                            .padding(10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        OfflineQrCanvas(
                            content = dropQrUrl,
                            modifier = Modifier.size(176.dp),
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xFF0A101D))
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
                                .background(Color(0x18BAE6FD))
                                .border(0.7.dp, Color(0x45BAE6FD), RoundedCornerShape(99.dp))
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
                            .background(Color(0xFF0A101D))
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
                            Text(
                                text = "Staged for Browser (${webDropState.sharedFiles.size})",
                                color = palette.textSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            webDropState.sharedFiles.forEach { file ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(Color(0xFF0A101D))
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

    // Incoming Guest Share Request fallback dialog (when overlay permission is not granted)
    val overlayGrantedForGuest = permissions.firstOrNull { it.id == "overlay" }?.granted == true
    if (pendingGuestRequest != null && !overlayGrantedForGuest) {
        CelestialDialog(
            onDismissRequest = { onRespondGuestRequest(pendingGuestRequest.transferId, false) },
            title = "${pendingGuestRequest.fromName} (Guest)",
            subtitle = "Wants to send a one-time file. Device will not be paired.",
            actions = {
                QuietGlassButton(
                    text = "Decline",
                    height = 36.dp,
                    onClick = { onRespondGuestRequest(pendingGuestRequest.transferId, false) },
                )
                PearlPrimaryButton(
                    text = "Accept",
                    icon = Icons.Rounded.Check,
                    height = 36.dp,
                    onClick = { onRespondGuestRequest(pendingGuestRequest.transferId, true) },
                )
            },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF0A101D))
                    .border(0.75.dp, palette.hairline, RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = pendingGuestRequest.fileName,
                    color = palette.textPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = NetworkUtils.formatBytes(pendingGuestRequest.fileSize),
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                )
            }
        }
    }

    // Unpair confirmation dialog (CelestialDialog)
    unpairTarget?.let { target ->
        CelestialDialog(
            onDismissRequest = { unpairTarget = null },
            title = "Unpair ${target.name}?",
            subtitle = "This device will be removed from your Celestial Portal until paired again.",
            actions = {
                QuietGlassButton(text = "Cancel", height = 36.dp, onClick = { unpairTarget = null })
                PearlPrimaryButton(
                    text = "Unpair",
                    height = 36.dp,
                    onClick = {
                        unpairTarget = null
                        onUnpairDevice(target)
                    },
                )
            },
        ) {}
    }

    // Celestial Smoked Glass Write NFC Sticker Sheet
    nfcWriteTarget?.let { target ->
        val pairUriPreview = remember(target.deviceId, target.lanIp, target.tailscaleIp, target.httpPort) {
            NfcPairUriCodec.buildPairUri(target)
        }
        Dialog(onDismissRequest = onDismissWriteNfcSticker) {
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
                        .background(
                            if (nfcWriteSuccess) Color(0x287DD3FC) else CelestialPalette.QuietButtonBg,
                        )
                        .border(1.dp, CelestialPalette.RimShoulder, CircleShape),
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
                        PearlPrimaryButton(text = "Done", height = 36.dp, onClick = onDismissWriteNfcSticker)
                    } else {
                        QuietGlassButton(text = "Cancel", height = 36.dp, onClick = onDismissWriteNfcSticker)
                    }
                }
            }
        }
    }
}

@Composable
private fun CelestialTransportStatusStrip(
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
            dotColor = if (localServerRunning) palette.onlineDot else palette.textMuted,
        )
        StripDivider()
        StatusPillChip(
            label = if (tailscaleIp.isNotBlank()) "Tailscale" else "Tailscale Off",
            active = tailscaleIp.isNotBlank(),
            dotColor = if (tailscaleIp.isNotBlank()) palette.accentSoft else palette.textMuted,
            modifier = if (tailscaleIp.isNotBlank()) Modifier.clickable(onClick = onCopyTailscaleIp) else Modifier,
        )
        StripDivider()
        StatusPillChip(
            label = if (bleEnabled) "BLE ${bleStatus.label}" else "BLE Off",
            active = bleEnabled,
            dotColor = if (bleEnabled) palette.accent else palette.textMuted,
        )
        if (nfcStatus != NfcStatus.UNAVAILABLE) {
            StripDivider()
            val nfcReady = nfcStatus != NfcStatus.NFC_OFF
            StatusPillChip(
                label = if (nfcReady) "NFC" else "NFC Off",
                active = nfcReady,
                dotColor = if (nfcReady) palette.accentSoft else palette.queueText,
            )
        }
    }
}

@Composable
private fun StatusPillChip(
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
private fun StripDivider() {
    Box(
        modifier = Modifier
            .width(1.dp)
            .height(11.dp)
            .background(HmosTheme.colors.hairline),
    )
}

@Composable
private fun CompactSetupBanner(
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
                    .background(Color(0x1AFBBF24))
                    .border(0.75.dp, Color(0x3DFBBF24), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = palette.queueText,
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
private fun PairRequestBannerCard(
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
private fun NearbyUnpairedRow(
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
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(palette.pillSurface)
                .border(0.7.dp, palette.hairline, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = device.name, tint = palette.textSecondary, modifier = Modifier.size(19.dp))
        }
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
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(99.dp))
                            .background(Color(0x18BAE6FD))
                            .border(0.65.dp, Color(0x45BAE6FD), RoundedCornerShape(99.dp))
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = "Guest",
                            color = palette.accentSoft,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }
            }
            Text(device.lanIp.ifBlank { "Nearby LAN" }, color = palette.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        if (device.guestMode) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                QuietGlassButton(
                    text = "Guest",
                    icon = Icons.AutoMirrored.Rounded.Send,
                    iconTint = palette.accentSoft,
                    height = 34.dp,
                    horizontalPadding = 10.dp,
                    onClick = onGuestSend,
                )
                PearlPrimaryButton(
                    text = "Pair",
                    height = 34.dp,
                    onClick = onPair,
                )
            }
        } else {
            PearlPrimaryButton(
                text = "Pair",
                icon = Icons.Rounded.Link,
                height = 34.dp,
                onClick = onPair,
            )
        }
    }
}

@Composable
private fun SectionHeader(title: String, trailing: String?) {
    val palette = HmosTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            color = palette.textPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
        )
        if (!trailing.isNullOrBlank()) {
            Text(
                text = trailing,
                color = palette.textSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun HmosDeviceRow(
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
    val statusText = when {
        device.online && isTailscaleRoute && device.rttMs != null -> "Tailscale · ${device.rttMs}ms"
        device.online && isTailscaleRoute -> "Tailscale"
        device.online && device.rttMs != null -> "LAN · ${device.rttMs}ms"
        device.online -> "LAN Direct"
        else -> "Offline"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        // Row 1: Icon + full-width device name & calm transport indicators + compact quiet actions
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(if (isActiveTarget) Color(0x1ABAE6FD) else palette.pillSurface)
                    .border(
                        0.8.dp,
                        if (isActiveTarget) Color(0x4DBAE6FD) else palette.hairline,
                        CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = device.name,
                    tint = if (device.online || isActiveTarget) palette.accentSoft else palette.textSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = device.name,
                    color = palette.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(if (device.online) palette.onlineDot else palette.queueText),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = statusText,
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (isActiveTarget) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Portal",
                            color = palette.accentSoft,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            softWrap = false,
                            modifier = Modifier
                                .clip(RoundedCornerShape(99.dp))
                                .background(Color(0x1893C5FD))
                                .border(0.6.dp, Color(0x36BAE6FD), RoundedCornerShape(99.dp))
                                .padding(horizontal = 6.5.dp, vertical = 1.5.dp),
                        )
                    }
                    if (isProximityLocked) {
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = "Nearby",
                            color = CelestialPalette.IceCyanLight,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            softWrap = false,
                            modifier = Modifier
                                .clip(RoundedCornerShape(99.dp))
                                .background(Color(0x18BAE6FD))
                                .border(0.6.dp, Color(0x36BAE6FD), RoundedCornerShape(99.dp))
                                .padding(horizontal = 6.5.dp, vertical = 1.5.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            if (showNfcStickerAction) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(palette.quietGlass)
                        .border(0.7.dp, palette.quietGlassBorder, CircleShape)
                        .clickable(onClick = onWriteNfcSticker),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Nfc,
                        contentDescription = "Write Sticker",
                        tint = palette.accentSoft,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Spacer(Modifier.width(6.dp))
            }
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(palette.quietGlass)
                    .border(0.7.dp, palette.quietGlassBorder, CircleShape)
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

        Spacer(Modifier.height(12.dp))

        // Row 2: Pearl-Glass File CTA + Quiet Obsidian Glass Folder & Clipboard actions
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            PearlPrimaryButton(
                text = "File",
                icon = Icons.Rounded.AttachFile,
                height = 37.dp,
                modifier = Modifier.weight(1f),
                onClick = onSendFile,
            )
            QuietGlassButton(
                text = "Folder",
                icon = Icons.Rounded.Folder,
                height = 37.dp,
                horizontalPadding = 10.dp,
                modifier = Modifier.weight(1f),
                onClick = onSendFolder,
            )
            QuietGlassButton(
                text = "Clipboard",
                icon = Icons.Rounded.ContentPaste,
                height = 37.dp,
                horizontalPadding = 10.dp,
                modifier = Modifier.weight(1.18f),
                onClick = onSendClip,
            )
        }
    }
}

@Composable
private fun HmosToggleRow(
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
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(if (checked) Color(0x16BAE6FD) else palette.pillSurface)
                .border(0.7.dp, if (checked) Color(0x34BAE6FD) else palette.hairline, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (checked) palette.accentSoft else palette.textSecondary,
                modifier = Modifier.size(18.dp),
            )
        }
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
private fun PermissionStripCard(permissions: List<PermissionStatusItem>) {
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
                                .background(Color(0xFF0A101D))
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
private fun TransferHistoryRow(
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
private fun ActiveWebDropBanner(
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
                    .background(Color(0x18BAE6FD))
                    .border(0.75.dp, Color(0x45BAE6FD), CircleShape),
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
private fun OfflineQrCanvas(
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

private fun formatCountdownMmSs(totalSeconds: Int): String {
    val s = totalSeconds.coerceAtLeast(0)
    return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
}

@Composable
private fun HmosCircleIconButton(
    icon: ImageVector,
    desc: String,
    highlighted: Boolean = false,
    onClick: () -> Unit,
) {
    val palette = HmosTheme.colors
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(CircleShape)
            .background(
                if (highlighted) {
                    Brush.verticalGradient(listOf(Color(0x28BAE6FD), Color(0x14161F33)))
                } else {
                    Brush.verticalGradient(listOf(palette.quietGlass, Color(0xFF0E1422)))
                },
            )
            .border(
                0.8.dp,
                if (highlighted) {
                    Brush.verticalGradient(listOf(Color(0x70BAE6FD), Color(0x18BAE6FD)))
                } else {
                    Brush.verticalGradient(listOf(palette.quietGlassBorder, Color(0x0DE2F0FF)))
                },
                CircleShape,
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = desc,
            tint = if (highlighted) palette.accentSoft else palette.textPrimary,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun HmosBottomBar(
    selectedTab: Int,
    transferCount: Int,
    onSelectTab: (Int) -> Unit,
) {
    val palette = HmosTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF080C15)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(0.8.dp)
                .background(
                    Brush.horizontalGradient(
                        listOf(Color(0x0DE2F0FF), Color(0x2EE2F0FF), Color(0x0DE2F0FF)),
                    ),
                ),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .height(62.dp)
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
private fun HmosBottomNavItem(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = HmosTheme.colors
    val tint = if (selected) palette.textPrimary else palette.textSecondary
    val pillShape = RoundedCornerShape(18.dp)
    Row(
        modifier = modifier
            .height(40.dp)
            .clip(pillShape)
            .then(
                if (selected) {
                    Modifier
                        .background(Brush.verticalGradient(listOf(Color(0xFF172236), Color(0xFF101829))))
                        .border(0.8.dp, Color(0x36E2F0FF), pillShape)
                } else {
                    Modifier
                },
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (selected) palette.accentSoft else palette.textSecondary,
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
