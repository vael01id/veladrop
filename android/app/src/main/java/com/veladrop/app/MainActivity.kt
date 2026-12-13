package com.veladrop.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.veladrop.app.data.VelaConfig
import com.veladrop.app.data.VelaRepository
import com.veladrop.app.data.QuickBeamItem
import com.veladrop.app.net.NetworkUtils
import com.veladrop.app.net.NfcPairUriCodec
import com.veladrop.app.net.NfcProximityManager
import com.veladrop.app.net.NfcStatus
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.service.VelaNfcHceService
import com.veladrop.app.service.VelaNotificationListenerService
import com.veladrop.app.service.VelaService
import com.veladrop.app.ui.components.ThumbMemoryCache
import com.veladrop.app.ui.screens.TrackpadRemoteScreen
import com.veladrop.app.ui.screens.VelaHomeScreen
import com.veladrop.app.ui.screens.PermissionStatusItem
import com.veladrop.app.ui.theme.VelaTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.random.Random

class MainActivity : ComponentActivity() {
    private val app: VelaApp get() = application as VelaApp
    private var pendingPickTarget: DeviceRecord? = null
    private var pendingFolderTarget: DeviceRecord? = null
    private var pendingGuestTarget: DeviceRecord? = null
    private var resumeTick by mutableIntStateOf(0)
    private var activityStopped by mutableStateOf(false)
    private var activityResumed = false
    private var nfcDutyCycleJob: Job? = null
    @Volatile
    private var lastNfcPeerDiscoveredAtMs: Long = 0L
    private var nfcWriteTarget by mutableStateOf<DeviceRecord?>(null)
    private var nfcWriteStatus by mutableStateOf<String?>(null)
    private var nfcWriteSuccess by mutableStateOf(false)
    private var showPermissionDialog by mutableStateOf(false)
    private var trackpadTarget by mutableStateOf<DeviceRecord?>(null)
    private var runtimePromptAttempts = 0

    private val runtimePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ ->
        runtimePromptAttempts++
        if (app.config.bleProximityEnabled) {
            app.setBleProximityEnabled(true)
        }
        if (app.config.wifiDirectEnabled) {
            app.setWifiDirectEnabled(true)
        }
        VelaService.start(this)
        resumeTick++
    }

    private val filePickerLauncher = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        val target = pendingPickTarget ?: app.repository.resolveActiveTarget()
        pendingPickTarget = null
        if (uris.isNotEmpty() && target != null) {
            app.haptics.suctionThud()
            app.beamUris(uris, target)
            val label = if (uris.size == 1) "Sending to ${target.name}…" else "Sending ${uris.size} files to ${target.name}…"
            app.showToast(label)
        }
    }

    private val folderPickerLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri: Uri? ->
        val target = pendingFolderTarget ?: app.repository.resolveActiveTarget()
        pendingFolderTarget = null
        if (treeUri != null && target != null) {
            app.haptics.suctionThud()
            app.beamFolderTree(treeUri, target)
        }
    }

    private val guestFilePickerLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        val target = pendingGuestTarget
        pendingGuestTarget = null
        if (uri != null && target != null) {
            app.haptics.suctionThud()
            app.beamGuestUri(uri, target)
            app.showToast("Requesting guest send to ${target.name}…")
        }
    }

    private val webDropFilePickerLauncher = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            app.addWebDropSharedUris(uris)
            val label = if (uris.size == 1) "Added 1 file to Web Drop" else "Added ${uris.size} files to Web Drop"
            app.showToast(label)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        VelaService.start(this)
        handleDeepLinkIntent(intent)

        setContent {
            VelaTheme {
                val connection by app.repository.connection.collectAsState()
                val localRunning by app.repository.localServerRunning.collectAsState()
                val allDevices by app.repository.devices.collectAsState()
                val activeTargetId by app.repository.activeTargetId.collectAsState()
                val proximityLockedDeviceId by app.repository.proximityLockedDeviceId.collectAsState()
                val bleStatus by app.bleProximity.status.collectAsState()
                val pendingPair by app.repository.pendingPairRequest.collectAsState()
                val webDropState by app.webDropManager.state.collectAsState()
                val guestModeExpiresAtMs by app.repository.guestModeExpiresAtMs.collectAsState()
                val pendingGuestRequest by app.repository.pendingGuestRequest.collectAsState()
                val wifiDirectState by app.wifiDirectManager.state.collectAsState()
                val history by app.repository.history.collectAsState()
                val outgoing by app.repository.activeOutgoing.collectAsState()
                val outgoingBatch by app.repository.activeOutgoingBatch.collectAsState()
                val remoteTabHandoff by app.repository.remoteTabHandoff.collectAsState()
                val updateState by app.repository.updateState.collectAsState()
                var quickItems by remember { mutableStateOf<List<QuickBeamItem>>(emptyList()) }
                var refreshCounter by remember { mutableIntStateOf(0) }
                var autoClip by remember { mutableStateOf(app.config.autoClipboardSync) }
                var mirrorNotifications by remember { mutableStateOf(app.config.mirrorNotificationsEnabled) }
                val notificationAccessGranted = remember(resumeTick) {
                    VelaNotificationListenerService.isAccessGranted(this)
                }
                var autoGallery by remember { mutableStateOf(app.config.autoOpenGallery) }
                var sortByCategory by remember { mutableStateOf(app.config.sortByCategory) }
                var bleProximityEnabled by remember { mutableStateOf(app.config.bleProximityEnabled) }
                var wifiDirectEnabled by remember { mutableStateOf(app.config.wifiDirectEnabled) }
                var soundEnabled by remember { mutableStateOf(app.config.soundEnabled) }
                var soundVolume by remember { mutableIntStateOf(app.config.soundVolume) }
                var clipboardSoundEnabled by remember { mutableStateOf(app.config.clipboardSoundEnabled) }
                var wirelessAdbOptIn by remember { mutableStateOf(app.config.wirelessAdbOptIn) }

                val pairedPeers = remember(allDevices, activeTargetId) {
                    val sorted = VelaRepository.sortPairedTargetDevices(allDevices, app.config.deviceId)
                    if (activeTargetId == null) sorted
                    else sorted.sortedByDescending { it.deviceId == activeTargetId }
                }
                val nearbyPeers = remember(allDevices) {
                    VelaRepository.sortNearbyUnpairedDevices(allDevices, app.config.deviceId)
                }

                LaunchedEffect(activityStopped, refreshCounter, resumeTick) {
                    if (activityStopped) {
                        quickItems = emptyList()
                    } else {
                        val clip = app.readClipboardText()
                        quickItems = app.repository.loadQuickBeamItems(clip, app.config.dropDirPath)
                    }
                }

                val perms = remember(resumeTick) { buildPermissionStatuses() }
                val nfcStatus = remember(resumeTick) { NfcProximityManager.getStatus(this@MainActivity) }
                val myTailscaleIp = remember(refreshCounter, resumeTick) { NetworkUtils.detectTailscaleIp() }
                val myLanIp = remember(refreshCounter, resumeTick) { NetworkUtils.detectLanIp() }

                LaunchedEffect(Unit) {
                    if (!app.config.permissionOnboardingPrompted) {
                        delay(220)
                        app.config.permissionOnboardingPrompted = true
                        // Progressive startup: prompt ONLY POST_NOTIFICATIONS on API 33+ (0 popups on API 26..32).
                        // Media, BLE, Overlay, and Battery Optimization are requested strictly just-in-time.
                        val startupMissing = missingRuntimePermissions()
                        if (startupMissing.isNotEmpty()) {
                            runtimePermissionLauncher.launch(startupMissing.toTypedArray())
                        }
                    }
                }

                LaunchedEffect(perms) {
                    if (showPermissionDialog && perms.all { it.granted }) {
                        showPermissionDialog = false
                    }
                }

                VelaHomeScreen(
                    connection = connection,
                    localServerRunning = localRunning,
                    autoClipboardSync = autoClip,
                    autoOpenGallery = autoGallery,
                    sortByCategory = sortByCategory,
                    bleProximityEnabled = bleProximityEnabled,
                    bleStatus = bleStatus,
                    nfcStatus = nfcStatus,
                    proximityLockedDeviceId = proximityLockedDeviceId,
                    nfcWriteTarget = nfcWriteTarget,
                    nfcWriteStatus = nfcWriteStatus,
                    nfcWriteSuccess = nfcWriteSuccess,
                    pairedPeers = pairedPeers,
                    nearbyPeers = nearbyPeers,
                    activeTargetId = activeTargetId,
                    pendingPairRequest = pendingPair,
                    quickItems = quickItems,
                    history = history,
                    outgoing = outgoing,
                    outgoingBatch = outgoingBatch,
                    permissions = perms,
                    showPermissionDialog = showPermissionDialog,
                    onDismissPermissionDialog = { showPermissionDialog = false },
                    haptics = app.haptics,
                    currentDeviceName = app.config.deviceName,
                    currentToken = app.config.token,
                    currentLanServer = app.config.lanServer,
                    currentTsServer = app.config.tailscaleServer,
                    myTailscaleIp = myTailscaleIp,
                    myLanIp = myLanIp,
                    localHttpPort = app.config.httpPort,
                    webDropState = webDropState,
                    guestModeExpiresAtMs = guestModeExpiresAtMs,
                    pendingGuestRequest = pendingGuestRequest,
                    wifiDirectEnabled = wifiDirectEnabled,
                    wifiDirectState = wifiDirectState,
                    updateState = updateState,
                    soundEnabled = soundEnabled,
                    soundVolume = soundVolume,
                    clipboardSoundEnabled = clipboardSoundEnabled,
                    onToggleSoundEnabled = { enabled ->
                        soundEnabled = enabled
                        app.config.soundEnabled = enabled
                        if (!enabled) {
                            app.releaseSfxIfInitialized()
                        }
                    },
                    onChangeSoundVolume = { vol ->
                        val clamped = VelaConfig.clampSoundVolume(vol)
                        soundVolume = clamped
                        app.config.soundVolume = clamped
                        app.sfxPlayer.playVolumePreview(clamped, isFinal = false)
                    },
                    onPreviewSoundVolume = { vol ->
                        val clamped = VelaConfig.clampSoundVolume(vol)
                        app.sfxPlayer.playVolumePreview(clamped, isFinal = true)
                    },
                    onToggleClipboardSound = { enabled ->
                        clipboardSoundEnabled = enabled
                        app.config.clipboardSoundEnabled = enabled
                    },
                    onPassiveUpdateCheck = { app.repository.checkForUpdates(force = false) },
                    onToggleAutoCheckUpdates = { enabled -> app.repository.setAutoCheckUpdates(enabled) },
                    onCheckForUpdates = { app.repository.checkForUpdates(force = true) },
                    onDownloadOrInstallUpdate = { app.repository.downloadAndInstallUpdate(this@MainActivity) },
                    onDismissUpdateBanner = { version -> app.repository.dismissUpdateBanner(version) },
                    onCopyText = { text ->
                        app.copyTextToClipboard("Vela", text)
                        app.showToast("Copied $text")
                    },
                    onPairByIp = { address, onResult ->
                        app.pairByIp(address, onResult)
                    },
                    onStartWebDrop = { app.startWebDrop() },
                    onStopWebDrop = { app.stopWebDrop() },
                    onPickWebDropFiles = { webDropFilePickerLauncher.launch(arrayOf("*/*")) },
                    onRemoveWebDropFile = { id -> app.removeWebDropSharedFile(id) },
                    onToggleGuestMode = { enabled ->
                        app.setGuestModeEnabled(enabled)
                    },
                    onGuestSendTo = { target ->
                        pendingGuestTarget = target
                        guestFilePickerLauncher.launch(arrayOf("*/*"))
                    },
                    onRespondGuestRequest = { transferId, accepted ->
                        app.respondGuestRequest(transferId, accepted)
                    },
                    onToggleWifiDirect = { enabled ->
                        wifiDirectEnabled = enabled
                        app.setWifiDirectEnabled(enabled)
                        if (enabled && !app.wifiDirectManager.hasRequiredPermission()) {
                            val reqPerms = app.wifiDirectManager.requiredRuntimePermissions()
                            if (reqPerms.isNotEmpty()) {
                                runtimePermissionLauncher.launch(reqPerms)
                            }
                        }
                    },
                    onToggleAutoClipboard = { enabled ->
                        autoClip = enabled
                        app.config.autoClipboardSync = enabled
                    },
                    mirrorNotificationsEnabled = mirrorNotifications,
                    notificationAccessGranted = notificationAccessGranted,
                    onToggleMirrorNotifications = { enabled ->
                        if (enabled && !VelaNotificationListenerService.isAccessGranted(this)) {
                            mirrorNotifications = true
                            app.config.mirrorNotificationsEnabled = true
                            runCatching {
                                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                            }
                            app.showToast("Enable Vela under Notification Access")
                        } else {
                            mirrorNotifications = enabled
                            app.config.mirrorNotificationsEnabled = enabled
                            if (!enabled) {
                                VelaNotificationListenerService.clearCache()
                            }
                        }
                    },
                    onToggleAutoGallery = { enabled ->
                        autoGallery = enabled
                        app.config.autoOpenGallery = enabled
                    },
                    onToggleSortByCategory = { enabled ->
                        sortByCategory = enabled
                        app.config.sortByCategory = enabled
                    },
                    onToggleBleProximity = { enabled ->
                        bleProximityEnabled = enabled
                        app.setBleProximityEnabled(enabled)
                        if (enabled && !app.bleProximity.hasRequiredPermissions()) {
                            val reqPerms = app.bleProximity.requiredRuntimePermissions()
                            if (reqPerms.isNotEmpty()) {
                                runtimePermissionLauncher.launch(reqPerms)
                            }
                        }
                    },
                    onStartWriteNfcSticker = { device ->
                        nfcWriteTarget = device
                        nfcWriteSuccess = false
                        nfcWriteStatus = null
                        refreshNfcReaderMode()
                    },
                    onDismissWriteNfcSticker = {
                        nfcWriteTarget = null
                        nfcWriteSuccess = false
                        nfcWriteStatus = null
                        refreshNfcReaderMode()
                    },
                    onSelectActiveTarget = { dev ->
                        app.repository.setActiveTarget(dev.deviceId)
                    },
                    onRequestPair = { dev ->
                        app.requestPair(dev)
                    },
                    onRespondPair = { requestId, accepted ->
                        app.respondPair(requestId, accepted)
                    },
                    onUnpairDevice = { dev ->
                        app.unpairDevice(dev.deviceId)
                    },
                    onBeamQuickItem = { item, target ->
                        app.beamQuickItem(item, target)
                    },
                    onBeamClipboardTo = { target ->
                        val text = app.readClipboardText()
                        if (text.isNullOrBlank()) {
                            app.showToast("Clipboard is empty")
                        } else {
                            app.beamClipboard(text, target)
                            app.showToast("Sending clipboard to ${target.name}")
                        }
                    },
                    onPickFileFor = { target ->
                        pendingPickTarget = target
                        filePickerLauncher.launch(arrayOf("*/*"))
                    },
                    onPickFolderFor = { target ->
                        pendingFolderTarget = target
                        folderPickerLauncher.launch(null)
                    },
                    onOpenQuickSheet = {
                        startActivity(Intent(this, QuickBeamSheetActivity::class.java))
                    },
                    onRefreshItems = {
                        VelaService.start(this, VelaService.ACTION_RECONNECT)
                        refreshCounter++
                        resumeTick++
                    },
                    onReconnect = {
                        VelaService.start(this, VelaService.ACTION_RECONNECT)
                    },
                    onSaveSettings = { devName, token, lan, ts ->
                        if (devName.isNotBlank()) app.config.deviceName = devName
                        app.config.token = token
                        app.config.lanServer = lan
                        app.config.tailscaleServer = ts
                        VelaService.start(this, VelaService.ACTION_RECONNECT)
                        app.showToast("Saved & scanning LAN")
                    },
                    onOpenHistoryItem = { item ->
                        if (!item.savedPath.isNullOrBlank()) {
                            app.openFile(item.savedPath)
                        } else if (!item.textPreview.isNullOrBlank()) {
                            app.copyTextToClipboard("Vela", item.textPreview)
                            app.showToast("Copied")
                        }
                    },
                    onDismissOutgoing = {
                        app.repository.setOutgoing(null)
                    },
                    onSkipOutgoingBatchItem = {
                        app.skipActiveOutgoingBatchItem()
                    },
                    onCancelOutgoingBatch = {
                        app.cancelActiveOutgoingBatch()
                    },
                    onDismissOutgoingBatch = {
                        app.repository.setOutgoingBatch(null)
                    },
                    onOpenTrackpadRemote = { target ->
                        trackpadTarget = target
                    },
                    onLaunchContinuityCapture = { target, mode ->
                        startActivity(
                            ContinuityCaptureActivity.createIntent(
                                context = this,
                                mode = mode,
                                targetId = target.deviceId,
                            ),
                        )
                    },
                    onLaunchContinuityWebcam = { target ->
                        startActivity(
                            ContinuityWebcamActivity.createIntent(
                                context = this,
                                targetId = target.deviceId,
                                targetName = target.name,
                            ),
                        )
                    },
                    onLaunchRemoteDesktop = { target ->
                        startActivity(
                            RemoteDesktopActivity.createIntent(
                                context = this,
                                targetId = target.deviceId,
                                targetName = target.name,
                            ),
                        )
                    },
                    remoteTabHandoff = remoteTabHandoff,
                    onOpenTabHandoff = { handoff ->
                        runCatching {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(handoff.url)))
                        }.onFailure {
                            app.showToast("Could not open link")
                        }
                    },
                    onDismissTabHandoff = {
                        app.repository.dismissRemoteTabHandoff()
                    },
                    onSendTabHandoff = { target, url, title ->
                        app.appScope.launch {
                            app.continuityClient.sendTabHandoff(target, url, title)
                                .onSuccess {
                                    app.showToast("Tab handed off to ${target.name}")
                                }
                                .onFailure { err ->
                                    app.showToast(err.message ?: "Tab handoff failed")
                                }
                        }
                    },
                    wirelessAdbOptIn = wirelessAdbOptIn,
                    onToggleWirelessAdbOptIn = { enabled ->
                        wirelessAdbOptIn = enabled
                        app.config.wirelessAdbOptIn = enabled
                    },
                    onNotifyWirelessAdbPcScan = {
                        val targetPc = pairedPeers.firstOrNull {
                            it.kind.equals("pc", ignoreCase = true) && it.online
                        } ?: pairedPeers.firstOrNull { it.kind.equals("pc", ignoreCase = true) }
                        if (targetPc == null) {
                            app.showToast("No paired PC online")
                        } else {
                            app.appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                val services = com.veladrop.app.net.WirelessAdbHelper
                                    .discoverLocalAdbEndpoints(this@MainActivity)
                                if (services.isNotEmpty()) {
                                    var sent = 0
                                    for (svc in services) {
                                        if (app.continuityClient.sendWirelessAdbHint(
                                                target = targetPc,
                                                ip = svc.ip,
                                                port = svc.port,
                                                fromId = app.config.deviceId,
                                                serviceKind = svc.serviceKind,
                                                instanceName = svc.instanceName,
                                            ).isSuccess
                                        ) {
                                            sent++
                                        }
                                    }
                                    if (sent > 0) {
                                        app.showToast("Sent Wireless ADB port to ${targetPc.name}")
                                    } else {
                                        app.showToast("Could not reach ${targetPc.name}")
                                    }
                                } else {
                                    val lanIp = com.veladrop.app.net.NetworkUtils.detectLanIp()
                                    app.continuityClient.sendWirelessAdbHint(
                                        target = targetPc,
                                        ip = lanIp,
                                        fromId = app.config.deviceId,
                                    ).onSuccess {
                                        app.showToast("Notified ${targetPc.name} (turn on Wireless debugging first)")
                                    }.onFailure { err ->
                                        app.showToast(err.message ?: "Could not reach ${targetPc.name}")
                                    }
                                }
                            }
                        }
                    },
                    onSimulateIncomingPreview = {
                        VelaService.start(this, VelaService.ACTION_SIMULATE_INCOMING)
                    },
                )
                trackpadTarget?.let { target ->
                    TrackpadRemoteScreen(
                        target = target,
                        continuityClient = app.continuityClient,
                        haptics = app.haptics,
                        onClose = { trackpadTarget = null },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDeepLinkIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        activityStopped = false
    }

    override fun onResume() {
        super.onResume()
        activityStopped = false
        activityResumed = true
        app.repository.setMainActivityVisible(true)
        resumeTick++
        VelaService.start(this)
        app.discoveryManager.scanNow()
        app.bleProximity.startOrRefresh()
        refreshNfcReaderMode()
    }

    override fun onPause() {
        activityResumed = false
        nfcDutyCycleJob?.cancel()
        nfcDutyCycleJob = null
        NfcProximityManager.disableReaderMode(this)
        app.repository.setMainActivityVisible(false)
        super.onPause()
    }

    override fun onStop() {
        activityStopped = true
        ThumbMemoryCache.clear()
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            app.clipboardSync.syncFromFocusedClipboard(forceManual = false)
        }
    }

    private fun handleDeepLinkIntent(intent: Intent?) {
        val peer = NfcProximityManager.extractPairDescriptorFromIntent(intent) ?: return
        app.handleNfcPeerDiscovered(peer, viaHce = false)
    }

    private fun refreshNfcReaderMode() {
        nfcDutyCycleJob?.cancel()
        nfcDutyCycleJob = null
        if (!activityResumed) {
            NfcProximityManager.disableReaderMode(this)
            return
        }
        val writeTarget = nfcWriteTarget
        if (writeTarget != null) {
            val pairUri = NfcPairUriCodec.buildPairUri(writeTarget)
            NfcProximityManager.enableReaderMode(
                activity = this,
                onPeerDiscovered = { _, _ -> },
                onTagForWrite = { tag ->
                    app.appScope.launch(Dispatchers.IO) {
                        val res = NfcProximityManager.writePairUriToTag(tag, pairUri)
                        runOnUiThread {
                            if (res.isSuccess) {
                                app.haptics.completeChime()
                                nfcWriteSuccess = true
                                nfcWriteStatus = "Sticker written for ${writeTarget.name}!"
                            } else {
                                nfcWriteSuccess = false
                                nfcWriteStatus = res.exceptionOrNull()?.message ?: "Could not write sticker — hold steady and retry"
                            }
                        }
                    }
                },
            )
            return
        }
        if (NfcProximityManager.getStatus(this) != NfcStatus.READY) {
            NfcProximityManager.disableReaderMode(this)
            return
        }
        // Asymmetric Reader/HCE duty-cycle so two open phones never deadlock each other:
        // 650ms Reader ON <-> randomized 900..1500ms Reader OFF (HCE active), pausing 2500ms on live APDU/read.
        nfcDutyCycleJob = lifecycleScope.launch(Dispatchers.Main) {
            while (isActive && activityResumed && nfcWriteTarget == null) {
                val now = System.currentTimeMillis()
                if (VelaNfcHceService.wasTouchedRecently(2_500L, now) ||
                    (now - lastNfcPeerDiscoveredAtMs) in 0L..2_500L
                ) {
                    delay(2_500L)
                    continue
                }
                NfcProximityManager.enableReaderMode(
                    activity = this@MainActivity,
                    onPeerDiscovered = { peer, viaHce ->
                        lastNfcPeerDiscoveredAtMs = System.currentTimeMillis()
                        app.handleNfcPeerDiscovered(peer, viaHce)
                    },
                )
                delay(650L)
                val afterRead = System.currentTimeMillis()
                if (VelaNfcHceService.wasTouchedRecently(2_500L, afterRead) ||
                    (afterRead - lastNfcPeerDiscoveredAtMs) in 0L..2_500L
                ) {
                    delay(2_500L)
                    continue
                }
                NfcProximityManager.disableReaderMode(this@MainActivity)
                delay(Random.nextLong(900L, 1_501L))
            }
        }
    }

    private fun missingRuntimePermissions(): List<String> =
        missingRuntimePermissions(Build.VERSION.SDK_INT) { perm ->
            ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED
        }

    private fun requestPermissionsOrOpenSettings(perms: List<String>) {
        val missing = perms.filterNot { perm ->
            ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            resumeTick++
            return
        }
        val canPromptAgain = runtimePromptAttempts == 0 || missing.any { shouldShowRequestPermissionRationale(it) }
        if (canPromptAgain) {
            runtimePermissionLauncher.launch(missing.toTypedArray())
        } else {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }

    private fun buildPermissionStatuses(): List<PermissionStatusItem> {
        val overlayOk = Settings.canDrawOverlays(this)
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        val batteryOk = pm.isIgnoringBatteryOptimizations(packageName)
        val startupPerms = startupRuntimePermissions(Build.VERSION.SDK_INT)
        val legacyWritePerms = legacyStorageWritePermissions(Build.VERSION.SDK_INT)

        return buildList {
            add(
                PermissionStatusItem(
                    id = "overlay",
                    label = "Portal Overlay",
                    granted = overlayOk,
                    description = "Show Celestial Portal & edge pill over other apps",
                ) {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                },
            )
            add(
                PermissionStatusItem(
                    id = "battery",
                    label = "Background",
                    granted = batteryOk,
                    description = "Keep receiving smoothly when screen is off",
                ) {
                    runCatching {
                        startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
                    }.onFailure {
                        startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    }
                },
            )
            if (startupPerms.isNotEmpty()) {
                val notifOk = startupPerms.all {
                    ContextCompat.checkSelfPermission(this@MainActivity, it) == PackageManager.PERMISSION_GRANTED
                }
                add(
                    PermissionStatusItem(
                        id = "notifications",
                        label = "Notifications",
                        granted = notifOk,
                        description = "Show incoming transfer & background service alerts",
                    ) {
                        requestPermissionsOrOpenSettings(startupPerms)
                    },
                )
            }
            if (legacyWritePerms.isNotEmpty()) {
                val writeOk = legacyWritePerms.all {
                    ContextCompat.checkSelfPermission(this@MainActivity, it) == PackageManager.PERMISSION_GRANTED
                }
                add(
                    PermissionStatusItem(
                        id = "legacy_storage",
                        label = "Downloads Storage",
                        granted = writeOk,
                        description = "Save received files into public Downloads/Vela on Android 8–9",
                    ) {
                        requestPermissionsOrOpenSettings(legacyWritePerms)
                    },
                )
            }
        }
    }

    companion object {
        /**
         * First-launch runtime permissions: strictly POST_NOTIFICATIONS on Android 13+ (API 33+),
         * and empty on Android 8..12 (API 26..32) — zero startup permission blast.
         */
        internal fun startupRuntimePermissions(sdkInt: Int): List<String> = buildList {
            if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        /**
         * Just-in-Time media gallery permissions requested ONLY when opening Quick Beam Mini-Gallery.
         */
        internal fun mediaGalleryRuntimePermissions(sdkInt: Int): List<String> =
            if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
                listOf(
                    Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.READ_MEDIA_VIDEO,
                )
            } else {
                listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
            }

        /**
         * Legacy public Downloads write permission needed ONLY on Android 8..9 (API 26..28);
         * Android 10+ (API 29+) uses Scoped Storage MediaStore.Downloads with zero storage permission.
         */
        internal fun legacyStorageWritePermissions(sdkInt: Int): List<String> =
            if (sdkInt < Build.VERSION_CODES.Q) {
                listOf(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            } else {
                emptyList()
            }

        /**
         * Just-in-Time BLE proximity permissions requested ONLY when user toggles BLE Proximity ON.
         */
        internal fun bleRuntimePermissions(sdkInt: Int): List<String> =
            if (sdkInt >= Build.VERSION_CODES.S) {
                listOf(
                    Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_ADVERTISE,
                    Manifest.permission.BLUETOOTH_CONNECT,
                )
            } else {
                listOf(Manifest.permission.ACCESS_FINE_LOCATION)
            }

        internal fun requiredRuntimePermissions(sdkInt: Int): List<String> =
            startupRuntimePermissions(sdkInt)

        internal fun missingRuntimePermissions(
            sdkInt: Int,
            isGranted: (String) -> Boolean,
        ): List<String> = startupRuntimePermissions(sdkInt).filterNot(isGranted)
    }
}
