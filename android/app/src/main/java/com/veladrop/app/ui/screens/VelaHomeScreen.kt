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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.BluetoothSearching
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
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Nfc
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.veladrop.app.data.QuickBeamItem
import com.veladrop.app.data.TransferHistoryItem
import com.veladrop.app.net.BleProximityStatus
import com.veladrop.app.net.NetworkUtils
import com.veladrop.app.net.NfcPairUriCodec
import com.veladrop.app.net.NfcStatus
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.protocol.OutgoingBatchState
import com.veladrop.app.protocol.PendingPairRequest
import com.veladrop.app.protocol.ProtocolConstants
import com.veladrop.app.ui.components.ActiveSuctionAnim
import com.veladrop.app.ui.components.CelestialBottomFilament
import com.veladrop.app.ui.components.CelestialPalette
import com.veladrop.app.ui.components.OutgoingBatchProgressCapsule
import com.veladrop.app.ui.components.QuickDragBeamHost
import com.veladrop.app.ui.components.QuickDragMediaStrip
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
    onCopyText: (String) -> Unit = {},
    onPairByIp: (address: String, onResult: (ok: Boolean, msg: String) -> Unit) -> Unit = { _, _ -> },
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
    var pickerTargetItem by remember { mutableStateOf<QuickBeamItem?>(null) }

    val statusDot = when {
        pairedPeers.any { it.online } -> palette.onlineDot
        localServerRunning -> palette.accent
        else -> palette.queueText
    }

    QuickDragBeamHost(
        devices = pairedPeers,
        haptics = haptics,
        onBeamItem = onBeamQuickItem,
        modifier = Modifier.background(palette.background),
    ) { portalState ->
        Box(modifier = Modifier.fillMaxSize()) {
            Scaffold(
                containerColor = palette.background,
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
                    // Clean HarmonyOS Editorial Header
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.ic_launcher_vela),
                                contentDescription = "Vela",
                                modifier = Modifier.size(38.dp),
                            )
                            Column {
                                Text(
                                    text = "Vela",
                                    color = palette.textPrimary,
                                    fontSize = 24.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = (-0.5).sp,
                                )
                                Spacer(Modifier.height(2.dp))
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.clickable(onClick = onReconnect),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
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
                                                onlineCount > 0 -> append("$onlineCount paired online")
                                                nearbyPeers.isNotEmpty() -> append("${nearbyPeers.size} nearby to pair")
                                                localServerRunning -> append("LAN Discovery Active")
                                                else -> append("Starting…")
                                            }
                                        },
                                        color = palette.textSecondary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            HmosCircleIconButton(Icons.Rounded.Refresh, "Refresh", onRefreshItems)
                            HmosCircleIconButton(Icons.Rounded.Settings, "Settings") { showSettings = true }
                        }
                    }

                    if (selectedTab == 0) {
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(bottom = 24.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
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
                                    val cardShape = RoundedCornerShape(24.dp)
                                    if (pairedPeers.isEmpty()) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(cardShape)
                                                .background(palette.card)
                                                .border(0.7.dp, palette.hairline, cardShape)
                                                .padding(18.dp),
                                        ) {
                                            Text(
                                                text = "No paired devices yet. Pair a nearby device on the same Wi-Fi below to enable the Celestial Portal.",
                                                color = palette.textSecondary,
                                                fontSize = 13.sp,
                                            )
                                        }
                                    } else {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .shadow(3.dp, cardShape, ambientColor = Color.Black.copy(alpha = 0.06f))
                                                .clip(cardShape)
                                                .background(palette.card)
                                                .border(0.7.dp, palette.hairline, cardShape),
                                        ) {
                                            pairedPeers.forEachIndexed { idx, peer ->
                                                HmosDeviceRow(
                                                    device = peer,
                                                    isActiveTarget = activeTargetId == peer.deviceId || (activeTargetId == null && idx == 0),
                                                    isProximityLocked = proximityLockedDeviceId == peer.deviceId,
                                                    showNfcStickerAction = peer.kind == "pc" && nfcStatus != NfcStatus.UNAVAILABLE,
                                                    onSelect = { onSelectActiveTarget(peer) },
                                                    onSendFile = { onPickFileFor(peer) },
                                                    onSendClip = {
                                                        haptics.suctionThud()
                                                        onBeamClipboardTo(peer)
                                                    },
                                                    onWriteNfcSticker = { onStartWriteNfcSticker(peer) },
                                                    onUnpair = { onUnpairDevice(peer) },
                                                )
                                                if (idx < pairedPeers.lastIndex) {
                                                    HorizontalDivider(
                                                        modifier = Modifier.padding(horizontal = 18.dp),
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
                                        Row(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(99.dp))
                                                .background(palette.accent.copy(alpha = 0.11f))
                                                .clickable { showPairByIp = true }
                                                .padding(horizontal = 10.dp, vertical = 5.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Link,
                                                contentDescription = "Pair via IP / Tailscale",
                                                tint = palette.accent,
                                                modifier = Modifier.size(13.dp),
                                            )
                                            Text(
                                                text = "Pair via IP / Tailscale",
                                                color = palette.accent,
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                softWrap = false,
                                            )
                                        }
                                    }
                                    if (myTailscaleIp.isNotBlank()) {
                                        Spacer(Modifier.height(8.dp))
                                        val tsPillShape = RoundedCornerShape(16.dp)
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(tsPillShape)
                                                .background(palette.card)
                                                .border(0.7.dp, palette.hairline, tsPillShape)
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
                                            Row(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(99.dp))
                                                    .background(palette.pillSurface)
                                                    .clickable { onCopyText(myTailscaleIp) }
                                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.ContentCopy,
                                                    contentDescription = "Copy Tailscale IP",
                                                    tint = palette.textPrimary,
                                                    modifier = Modifier.size(13.dp),
                                                )
                                                Text(
                                                    text = "Copy",
                                                    color = palette.textPrimary,
                                                    fontSize = 11.5.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                )
                                            }
                                        }
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    val cardShape = RoundedCornerShape(24.dp)
                                    if (nearbyPeers.isEmpty()) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(cardShape)
                                                .background(palette.card)
                                                .border(0.7.dp, palette.hairline, cardShape)
                                                .padding(16.dp),
                                        ) {
                                            Text(
                                                text = "Open Vela on your PC or another phone on the same Wi-Fi, or tap Pair via IP / Tailscale above.",
                                                color = palette.textSecondary,
                                                fontSize = 12.5.sp,
                                            )
                                        }
                                    } else {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .shadow(3.dp, cardShape, ambientColor = Color.Black.copy(alpha = 0.06f))
                                                .clip(cardShape)
                                                .background(palette.card)
                                                .border(0.7.dp, palette.hairline, cardShape),
                                        ) {
                                            nearbyPeers.forEachIndexed { idx, peer ->
                                                NearbyUnpairedRow(
                                                    device = peer,
                                                    onPair = { onRequestPair(peer) },
                                                )
                                                if (idx < nearbyPeers.lastIndex) {
                                                    HorizontalDivider(
                                                        modifier = Modifier.padding(horizontal = 18.dp),
                                                        thickness = 0.6.dp,
                                                        color = palette.hairline,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            // Section 2: Quick Drag Up to Send
                            item {
                                Column {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 20.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "Drag Up to Send",
                                            color = palette.textPrimary,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Text(
                                            text = "Quick Sheet",
                                            color = palette.accent,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier.clickable(onClick = onOpenQuickSheet),
                                        )
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    if (quickItems.isEmpty()) {
                                        val shape = RoundedCornerShape(22.dp)
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 16.dp)
                                                .clip(shape)
                                                .background(palette.card)
                                                .border(0.7.dp, palette.hairline, shape)
                                                .padding(18.dp),
                                        ) {
                                            Text(
                                                text = "Recent photos, screenshots, and files will appear here. Long-press and drag any item upward to send.",
                                                color = palette.textSecondary,
                                                fontSize = 13.sp,
                                            )
                                        }
                                    } else {
                                        QuickDragMediaStrip(
                                            items = quickItems,
                                            devices = pairedPeers,
                                            portalState = portalState,
                                            haptics = haptics,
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
                                    }
                                }
                            }

                            // Section 3: Seamless Sync Switches (HarmonyOS native settings group)
                            item {
                                Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                                    SectionHeader("Seamless Sync", null)
                                    Spacer(Modifier.height(8.dp))
                                    val shape = RoundedCornerShape(24.dp)
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .shadow(3.dp, shape, ambientColor = Color.Black.copy(alpha = 0.06f))
                                            .clip(shape)
                                            .background(palette.card)
                                            .border(0.7.dp, palette.hairline, shape),
                                    ) {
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
                                            modifier = Modifier.padding(horizontal = 18.dp),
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
                                            modifier = Modifier.padding(horizontal = 18.dp),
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
                                            modifier = Modifier.padding(horizontal = 18.dp),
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
                                    val shape = RoundedCornerShape(24.dp)
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(shape)
                                            .background(palette.card)
                                            .border(0.7.dp, palette.hairline, shape)
                                            .padding(20.dp),
                                    ) {
                                        Text(
                                            text = "No transfers yet. Share a photo or drag any file upward to send.",
                                            color = palette.textSecondary,
                                            fontSize = 13.sp,
                                        )
                                    }
                                }
                            } else {
                                item {
                                    val shape = RoundedCornerShape(24.dp)
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .shadow(3.dp, shape, ambientColor = Color.Black.copy(alpha = 0.06f))
                                            .clip(shape)
                                            .background(palette.card)
                                            .border(0.7.dp, palette.hairline, shape),
                                    ) {
                                        history.forEachIndexed { idx, item ->
                                            TransferHistoryRow(item = item, onClick = { onOpenHistoryItem(item) })
                                            if (idx < history.lastIndex) {
                                                HorizontalDivider(
                                                    modifier = Modifier.padding(horizontal = 18.dp),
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
                                        if (out.ok) "Sent to ${out.targetName}" else "Failed: ${out.error ?: "error"}"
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

    // First-run guided permission setup popup
    if (showPermissionDialog && permissions.any { !it.granted }) {
        val nextMissing = permissions.firstOrNull { !it.granted }
        AlertDialog(
            onDismissRequest = onDismissPermissionDialog,
            containerColor = palette.card,
            title = {
                Text(
                    text = "Set up Vela",
                    color = palette.textPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Allow these so Celestial Portal, notifications, and nearby discovery work automatically:",
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                    )
                    permissions.forEach { perm ->
                        val rowShape = RoundedCornerShape(14.dp)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(rowShape)
                                .background(palette.pillSurface)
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
                                color = if (perm.granted) palette.onlineDot else palette.accent,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                if (nextMissing != null) {
                    TextButton(onClick = { nextMissing.onGrant() }) {
                        Text(
                            text = "Allow ${nextMissing.label}",
                            color = palette.accent,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissPermissionDialog) {
                    Text("Later", color = palette.textSecondary)
                }
            },
        )
    }

    // Tap-to-pick target dialog
    pickerTargetItem?.let { item ->
        AlertDialog(
            onDismissRequest = { pickerTargetItem = null },
            containerColor = palette.card,
            title = { Text("Send \"${item.label}\"", color = palette.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Choose a device or long-press and drag upward:", color = palette.textSecondary, fontSize = 12.sp)
                    pairedPeers.forEach { dev ->
                        val shape = RoundedCornerShape(16.dp)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(shape)
                                .background(palette.pillSurface)
                                .clickable {
                                    pickerTargetItem = null
                                    haptics.suctionThud()
                                    onBeamQuickItem(item, dev)
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(dev.name, color = palette.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text(
                                text = if (dev.online) "Online" else "Offline",
                                color = if (dev.online) palette.accent else palette.queueText,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { pickerTargetItem = null }) { Text("Cancel") }
            },
        )
    }

    // Pair via IP / Tailscale dialog
    if (showPairByIp) {
        var ipInput by remember { mutableStateOf("") }
        var probing by remember { mutableStateOf(false) }
        var errorMsg by remember { mutableStateOf<String?>(null) }

        AlertDialog(
            onDismissRequest = { if (!probing) showPairByIp = false },
            containerColor = palette.card,
            title = {
                Text(
                    text = "Pair via IP / Tailscale",
                    color = palette.textPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Enter a Tailscale IP (100.x.y.z) or LAN IP. Port is optional (probes :3102 & :3103).",
                        color = palette.textSecondary,
                        fontSize = 12.5.sp,
                    )
                    OutlinedTextField(
                        value = ipInput,
                        onValueChange = {
                            ipInput = it
                            errorMsg = null
                        },
                        label = { Text("IP or IP:port") },
                        placeholder = { Text("100.x.y.z") },
                        singleLine = true,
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
                                color = palette.accent,
                            )
                            Text(
                                text = "Probing Vela peer…",
                                color = palette.accent,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    } else if (!errorMsg.isNullOrBlank()) {
                        Text(
                            text = errorMsg.orEmpty(),
                            color = Color(0xFFDC2626),
                            fontSize = 12.sp,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !probing && ipInput.trim().isNotEmpty(),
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
                ) {
                    Text("Pair", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !probing,
                    onClick = { showPairByIp = false },
                ) {
                    Text("Cancel")
                }
            },
        )
    }

    // Settings dialog
    if (showSettings) {
        var devName by remember { mutableStateOf(currentDeviceName) }
        var tok by remember { mutableStateOf(currentToken) }
        var lan by remember { mutableStateOf(currentLanServer) }
        var ts by remember { mutableStateOf(currentTsServer) }

        AlertDialog(
            onDismissRequest = { showSettings = false },
            containerColor = palette.card,
            title = { Text("Vela Settings", color = palette.textPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(value = devName, onValueChange = { devName = it }, label = { Text("Device Name") }, singleLine = true)
                    OutlinedTextField(value = lan, onValueChange = { lan = it }, label = { Text("Optional Relay Server (host:port)") }, singleLine = true)
                    OutlinedTextField(value = ts, onValueChange = { ts = it }, label = { Text("Optional Fallback Relay") }, singleLine = true)
                    OutlinedTextField(value = tok, onValueChange = { tok = it }, label = { Text("Optional Relay Token") }, singleLine = true)
                    TextButton(onClick = {
                        showSettings = false
                        onSimulateIncomingPreview()
                    }) {
                        Text("Preview Celestial Incoming Portal", color = palette.accent)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showSettings = false
                    onSaveSettings(devName, tok, lan, ts)
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showSettings = false }) { Text("Close") }
            },
        )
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
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(99.dp))
                            .background(if (nfcWriteSuccess) CelestialPalette.PearlPillBg else CelestialPalette.QuietButtonBg)
                            .border(0.8.dp, CelestialPalette.QuietButtonBorder, RoundedCornerShape(99.dp))
                            .clickable(onClick = onDismissWriteNfcSticker)
                            .padding(horizontal = 18.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (nfcWriteSuccess) "Done" else "Cancel",
                            color = if (nfcWriteSuccess) CelestialPalette.PearlPillInk else CelestialPalette.TextPrimary,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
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
                .background(palette.pillSurface),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = device.name, tint = palette.textSecondary, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(device.name, color = palette.textPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(device.lanIp.ifBlank { "Nearby LAN" }, color = palette.textSecondary, fontSize = 12.sp)
        }
        Row(
            modifier = Modifier
                .height(34.dp)
                .clip(RoundedCornerShape(99.dp))
                .background(palette.accent)
                .clickable(onClick = onPair)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Link, contentDescription = "Pair", tint = Color.White, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(5.dp))
            Text("Pair", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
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
        // Row 1: Icon + full-width device name & route status/Portal badge + compact Unpair button
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(if (isActiveTarget) palette.accent.copy(alpha = 0.14f) else palette.pillSurface),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = device.name,
                    tint = if (device.online || isActiveTarget) palette.accent else palette.textSecondary,
                    modifier = Modifier.size(22.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = device.name,
                    color = palette.textPrimary,
                    fontSize = 15.5.sp,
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
                            color = palette.accent,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            softWrap = false,
                            modifier = Modifier
                                .clip(RoundedCornerShape(99.dp))
                                .background(palette.accent.copy(alpha = 0.12f))
                                .padding(horizontal = 6.dp, vertical = 1.5.dp),
                        )
                    }
                    if (isProximityLocked) {
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = "Nearby",
                            color = CelestialPalette.IceCyan,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            softWrap = false,
                            modifier = Modifier
                                .clip(RoundedCornerShape(99.dp))
                                .background(CelestialPalette.IceCyan.copy(alpha = 0.15f))
                                .padding(horizontal = 6.dp, vertical = 1.5.dp),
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
                        .background(palette.pillSurface)
                        .clickable(onClick = onWriteNfcSticker),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Nfc,
                        contentDescription = "Write Sticker",
                        tint = palette.accent,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Spacer(Modifier.width(6.dp))
            }
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(palette.pillSurface)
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

        // Row 2: Sleek action pills so Row 1 never crowds device names or status labels
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(36.dp)
                    .clip(RoundedCornerShape(99.dp))
                    .background(palette.accent)
                    .clickable(onClick = onSendFile),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.AttachFile,
                    contentDescription = "Send File",
                    tint = Color.White,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = "Send File",
                    color = Color.White,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    softWrap = false,
                )
            }
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(36.dp)
                    .clip(RoundedCornerShape(99.dp))
                    .background(palette.pillSurface)
                    .clickable(onClick = onSendClip),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.ContentPaste,
                    contentDescription = "Clipboard",
                    tint = palette.textPrimary,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = "Clipboard",
                    color = palette.textPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    softWrap = false,
                )
            }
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
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(palette.pillSurface),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = palette.accent, modifier = Modifier.size(19.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = palette.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = palette.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = palette.accent,
            ),
        )
    }
}

@Composable
private fun PermissionStripCard(permissions: List<PermissionStatusItem>) {
    val palette = HmosTheme.colors
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(palette.card)
            .border(0.7.dp, palette.hairline, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "System Access",
            color = palette.textPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
        )
        permissions.chunked(2).forEach { rowPerms ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rowPerms.forEach { perm ->
                    val tint = if (perm.granted) palette.onlineDot else palette.queueText
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(palette.pillSurface)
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
                .background(palette.pillSurface),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (item.direction == "out") Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward,
                contentDescription = item.direction,
                tint = if (!item.ok) palette.error else palette.accent,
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
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = if (item.ok) viaLabel else "Failed",
                color = if (item.ok) palette.accent else palette.error,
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
private fun HmosCircleIconButton(
    icon: ImageVector,
    desc: String,
    onClick: () -> Unit,
) {
    val palette = HmosTheme.colors
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(CircleShape)
            .background(palette.card)
            .border(0.7.dp, palette.hairline, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = desc, tint = palette.textPrimary, modifier = Modifier.size(19.dp))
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
            .background(palette.card),
    ) {
        HorizontalDivider(thickness = 0.6.dp, color = palette.hairline)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .height(60.dp),
            verticalAlignment = Alignment.CenterVertically,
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
    val color = if (selected) palette.accent else palette.textSecondary
    Column(
        modifier = modifier
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = label, tint = color, modifier = Modifier.size(21.dp))
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            color = color,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
        )
    }
}
