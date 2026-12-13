package com.veladrop.app

import android.app.Activity
import android.app.Application
import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.Settings
import android.util.Log
import android.view.DragAndDropPermissions
import android.view.DragEvent
import android.widget.Toast
import androidx.core.content.FileProvider
import com.veladrop.app.data.CacheHygiene
import com.veladrop.app.data.DirectShareShortcutManager
import com.veladrop.app.data.VelaConfig
import com.veladrop.app.data.VelaRepository
import com.veladrop.app.data.IncomingBeamState
import com.veladrop.app.data.ProximityNearbyBanner
import com.veladrop.app.data.QuickBeamItem
import com.veladrop.app.net.BeamTransferEngine
import com.veladrop.app.net.BleProximityManager
import com.veladrop.app.net.ContinuityClient
import com.veladrop.app.net.VelaWsClient
import com.veladrop.app.net.LanDiscoveryManager
import com.veladrop.app.net.LocalHttpReceiver
import com.veladrop.app.net.NetworkUtils
import com.veladrop.app.net.NfcPeerDescriptor
import com.veladrop.app.net.ProximityLockEvent
import com.veladrop.app.net.VelaTlsManager
import com.veladrop.app.net.WebDropManager
import com.veladrop.app.net.WifiDirectManager
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.protocol.PairRequestPayload
import com.veladrop.app.protocol.PairRespondPayload
import com.veladrop.app.protocol.PairUnpairPayload
import com.veladrop.app.protocol.PairedDeviceRecord
import com.veladrop.app.protocol.PendingPairRequest
import com.veladrop.app.protocol.ProtocolConstants
import com.veladrop.app.service.VelaNfcHceService
import com.veladrop.app.service.PassiveClipboardSyncManager
import com.veladrop.app.ui.components.ThumbMemoryCache
import com.veladrop.app.ui.haptics.VelaHaptics
import com.veladrop.app.util.CelestialSfx
import com.veladrop.app.util.CelestialSfxPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.io.File
import java.security.SecureRandom
import java.util.Collections
import java.util.UUID

class VelaApp : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val seenClipboardIds = Collections.synchronizedSet(LinkedHashSet<String>())
    private val rng = SecureRandom()
    private var pairExpiryJob: Job? = null
    private var activeSendJob: Job? = null
    private var proximityBannerJob: Job? = null
    private var proximityLockExpiryJob: Job? = null
    private var guestModeExpiryJob: Job? = null
    private var webDropExpiryJob: Job? = null
    private var pendingNfcBeamPeerId: String? = null
    private var pendingNfcBeamCallback: ((DeviceRecord) -> Unit)? = null
    private var pendingNfcBeamExpiresAt: Long = 0L

    lateinit var config: VelaConfig
        private set
    lateinit var repository: VelaRepository
        private set
    lateinit var tlsManager: VelaTlsManager
        private set
    lateinit var haptics: VelaHaptics
        private set
    private val sfxPlayerLazy = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        CelestialSfxPlayer(this, config)
    }
    val sfxPlayer: CelestialSfxPlayer
        get() = sfxPlayerLazy.value
    lateinit var wsClient: VelaWsClient
        private set
    lateinit var discoveryManager: LanDiscoveryManager
        private set
    lateinit var httpReceiver: LocalHttpReceiver
        private set
    lateinit var transferEngine: BeamTransferEngine
        private set
    lateinit var continuityClient: ContinuityClient
        private set
    lateinit var clipboardSync: PassiveClipboardSyncManager
        private set
    lateinit var bleProximity: BleProximityManager
        private set
    val webDropManager = WebDropManager()
    lateinit var wifiDirectManager: WifiDirectManager
        private set
    lateinit var directShareShortcuts: DirectShareShortcutManager
        private set

    @Volatile
    private var aliveActivityRef: java.lang.ref.WeakReference<Activity>? = null

    fun requestDragPermissions(event: DragEvent): DragAndDropPermissions? {
        val act = aliveActivityRef?.get()?.takeIf { !it.isFinishing && !it.isDestroyed } ?: return null
        return runCatching { act.requestDragAndDropPermissions(event) }.getOrNull()
    }

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                aliveActivityRef = java.lang.ref.WeakReference(activity)
            }
            override fun onActivityStarted(activity: Activity) {
                aliveActivityRef = java.lang.ref.WeakReference(activity)
            }
            override fun onActivityResumed(activity: Activity) {
                aliveActivityRef = java.lang.ref.WeakReference(activity)
            }
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) {
                if (aliveActivityRef?.get() === activity) {
                    aliveActivityRef = null
                }
            }
        })
        config = VelaConfig(this)
        repository = VelaRepository(this, config)
        directShareShortcuts = DirectShareShortcutManager(this)
        tlsManager = VelaTlsManager.create(this, config.deviceId)
        haptics = VelaHaptics(this)

        wsClient = VelaWsClient(
            config = config,
            repo = repository,
            scope = appScope,
            onClipboardReceived = { msg ->
                if (!repository.isPaired(msg.fromId)) return@VelaWsClient
                handleIncomingClipboard(
                    transferId = msg.transferId,
                    fromId = msg.fromId,
                    fromName = msg.fromName,
                    text = msg.text,
                    via = ProtocolConstants.VIA_DIRECT_LAN,
                    passive = msg.passive == true,
                    hash = msg.hash,
                )
            },
        )

        discoveryManager = LanDiscoveryManager(
            context = this,
            config = config,
            scope = appScope,
            certFingerprintProvider = { tlsManager.certFingerprint },
            guestStatusProvider = { repository.isGuestModeActive() to repository.guestExpiresInSec() },
            onPeersChanged = { peers ->
                repository.updateDiscoveredPeers(peers)
            },
        )

        httpReceiver = LocalHttpReceiver(
            context = this,
            config = config,
            repo = repository,
            tlsManager = tlsManager,
            webDropManager = webDropManager,
            scope = appScope,
            onClipboardText = { id, fromId, fromName, text, passive, hash ->
                handleIncomingClipboard(id, fromId, fromName, text, ProtocolConstants.VIA_DIRECT_LAN, passive, hash)
            },
            onClipboardImage = { _, fromName, file, mime, hash ->
                handleIncomingClipboardImage(fromName, file, mime, hash)
            },
            onMediaReadyForGallery = { file, contentUri, mime ->
                openMediaInGallery(file, contentUri, mime)
            },
            onFileReceivedForClipboard = { file, mediaStoreUri, mime, kind ->
                autoCopyReceivedItem(file, mediaStoreUri, mime, kind)
            },
            onPairRequest = { payload, viaTs -> handleIncomingPairRequest(payload, viaTs) },
            onPairRespond = { payload -> handleIncomingPairResponse(payload) },
            onPairUnpair = { peerId ->
                repository.removePairedPeer(peerId)
            },
            onRemoteBatchCancel = { payload ->
                if (::transferEngine.isInitialized) transferEngine.handleRemoteBatchCancel(payload) else false
            },
            onGuestRequestPrompt = {
                haptics.hoverTick()
            },
            onContinuityCaptureRequest = { fromId, fromName, requestId, mode ->
                handleContinuityCaptureRequest(fromId, fromName, requestId, mode)
            },
            onContinuityWebcamRequest = { fromId, fromName, payload ->
                handleContinuityWebcamRequest(fromId, fromName, payload)
            },
            onRemoteTabHandoff = { fromId, fromName, payload ->
                repository.updateRemoteTabHandoff(fromId, fromName, payload)
            },
            onWirelessAdbDiscoverRequest = { fromId, mode, durationMs ->
                handleWirelessAdbDiscoverRequest(fromId, mode, durationMs)
            },
        )

        transferEngine = BeamTransferEngine(
            context = this,
            config = config,
            repo = repository,
            wsClient = wsClient,
        )
        continuityClient = ContinuityClient(transferEngine)

        clipboardSync = PassiveClipboardSyncManager(this, appScope)
        bleProximity = BleProximityManager(
            context = this,
            config = config,
            scope = appScope,
            hasPairedPeersProvider = { repository.pairedDevicesSnapshot().isNotEmpty() },
            onProximityLocked = { event -> handleBleProximityLocked(event) },
            onBeaconSeen = { _, lanIp, httpPort, _ -> handleBleBeaconSeen(lanIp, httpPort) },
        )
        wifiDirectManager = WifiDirectManager(
            context = this,
            scope = appScope,
            onGroupOwnerIpDiscovered = { ownerIp ->
                discoveryManager.probeDirectIp(ownerIp)
            },
        )
        if (config.wifiDirectEnabled) {
            wifiDirectManager.setEnabled(true)
        }
        appScope.launch(Dispatchers.IO) {
            CacheHygiene.pruneStartupCache(cacheDir)
        }
        appScope.launch(Dispatchers.IO) {
            combine(repository.devices, repository.activeTargetId) { devices, activeId ->
                devices to activeId
            }.collect { (devices, activeId) ->
                directShareShortcuts.syncDevices(devices, config.deviceId, activeId)
            }
        }
        appScope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(4_500L)
            if (com.veladrop.app.net.WirelessAdbHelper.hasWriteSecureSettings(this@VelaApp)) {
                val enabled = com.veladrop.app.net.WirelessAdbHelper.tryEnableWirelessDebugging(this@VelaApp)
                if (enabled) {
                    kotlinx.coroutines.delay(1_200L)
                }
                val pcs = repository.devices.value.filter {
                    it.paired && it.kind.equals("pc", ignoreCase = true)
                }
                if (pcs.isNotEmpty()) {
                    val found = com.veladrop.app.net.WirelessAdbHelper
                        .discoverLocalAdbEndpoints(this@VelaApp, timeoutMs = 4_500L)
                        .filter { it.serviceKind == "connect" }
                    for (svc in found) {
                        for (pc in pcs) {
                            continuityClient.sendWirelessAdbHint(
                                target = pc,
                                ip = svc.ip,
                                port = svc.port,
                                fromId = config.deviceId,
                                serviceKind = svc.serviceKind,
                                instanceName = svc.instanceName,
                            )
                        }
                    }
                }
            }
        }
        observeTransferAudioEvents()
    }

    fun releaseSfxIfInitialized() {
        if (sfxPlayerLazy.isInitialized()) {
            sfxPlayerLazy.value.release()
        }
    }

    fun handleContinuityCaptureRequest(
        fromId: String,
        fromName: String,
        requestId: String,
        mode: String,
    ) {
        val launchIntent = ContinuityCaptureActivity.createIntent(
            context = this,
            mode = mode,
            targetId = fromId,
            requestId = requestId,
        )
        val canStartDirectly = repository.mainActivityVisible.value || Settings.canDrawOverlays(this)
        if (canStartDirectly) {
            mainHandler.post {
                runCatching { startActivity(launchIntent) }
            }
            return
        }
        // Fallback high-priority notification for Android 10+ background activity launch restrictions
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
            val channelId = "vela_continuity_capture"
            val ch = android.app.NotificationChannel(
                channelId,
                "Continuity Requests",
                android.app.NotificationManager.IMPORTANCE_HIGH,
            )
            nm.createNotificationChannel(ch)
            val pi = android.app.PendingIntent.getActivity(
                this,
                requestId.hashCode(),
                launchIntent,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
            )
            val label = when (mode) {
                ContinuityCaptureActivity.MODE_DOCUMENT -> "Document Scan"
                ContinuityCaptureActivity.MODE_SKETCH -> "Sketch & Signature"
                else -> "Camera Photo"
            }
            val notif = androidx.core.app.NotificationCompat.Builder(this, channelId)
                .setSmallIcon(R.drawable.ic_qs_vela)
                .setContentTitle("$fromName requested $label")
                .setContentText("Tap to open on this phone")
                .setPriority(androidx.core.app.NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify(9412, notif)
        }
    }

    @Volatile
    private var wirelessAdbWatchJob: kotlinx.coroutines.Job? = null

    fun handleWirelessAdbDiscoverRequest(
        fromId: String,
        mode: String,
        durationMs: Long,
    ) {
        wirelessAdbWatchJob?.cancel()
        wirelessAdbWatchJob = null
        if (mode == "stop" || durationMs <= 0L) {
            return
        }
        val allDevices = repository.devices.value
        val targetPc = allDevices.firstOrNull { it.deviceId == fromId }
            ?: allDevices.firstOrNull { it.paired && it.kind.equals("pc", ignoreCase = true) && it.online }
            ?: allDevices.firstOrNull { it.paired && it.kind.equals("pc", ignoreCase = true) }
            ?: return
        val includePairing = mode == "pairing" || mode == "both"
        val includeConnect = true
        wirelessAdbWatchJob = appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            if (includeConnect &&
                !com.veladrop.app.net.WirelessAdbHelper.isWirelessDebuggingEnabled(this@VelaApp) &&
                com.veladrop.app.net.WirelessAdbHelper.hasWriteSecureSettings(this@VelaApp)
            ) {
                if (com.veladrop.app.net.WirelessAdbHelper.tryEnableWirelessDebugging(this@VelaApp)) {
                    kotlinx.coroutines.delay(1_200L)
                }
            }
            com.veladrop.app.net.WirelessAdbHelper.watchLocalAdbEndpoints(
                context = this@VelaApp,
                durationMs = durationMs.coerceIn(4_000L, 95_000L),
                includePairing = includePairing,
                includeConnect = includeConnect,
                stopEarlyOnConnect = false,
            ) { svc ->
                appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    continuityClient.sendWirelessAdbHint(
                        target = targetPc,
                        ip = svc.ip,
                        port = svc.port,
                        fromId = config.deviceId,
                        serviceKind = svc.serviceKind,
                        instanceName = svc.instanceName,
                    )
                }
            }
        }
    }

    fun handleContinuityWebcamRequest(
        fromId: String,
        fromName: String,
        payload: com.veladrop.app.protocol.WebcamRequestPayload,
    ) {
        val action = payload.action.trim().lowercase()
        if (action == "stop" || action == "switch" || action == "rotate") {
            ContinuityWebcamActivity.active()?.handleRemoteAction(action)
            return
        }
        if (action != "start" || payload.streamPort <= 0 || payload.sessionToken.isBlank()) {
            return
        }
        val launchIntent = ContinuityWebcamActivity.createIntent(
            context = this,
            targetId = fromId,
            targetName = fromName,
            sessionId = payload.sessionId,
            action = "start",
            streamPort = payload.streamPort,
            sessionToken = payload.sessionToken,
            width = payload.width,
            height = payload.height,
            fps = payload.fps,
            bitrateKbps = payload.bitrateKbps,
            facing = payload.facing,
        )
        val canStartDirectly = repository.mainActivityVisible.value || Settings.canDrawOverlays(this)
        if (canStartDirectly) {
            mainHandler.post {
                runCatching { startActivity(launchIntent) }
            }
            return
        }
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
            val channelId = "vela_continuity_capture"
            val ch = android.app.NotificationChannel(
                channelId,
                "Continuity Requests",
                android.app.NotificationManager.IMPORTANCE_HIGH,
            )
            nm.createNotificationChannel(ch)
            val pi = android.app.PendingIntent.getActivity(
                this,
                payload.sessionId.hashCode(),
                launchIntent,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
            )
            val notif = androidx.core.app.NotificationCompat.Builder(this, channelId)
                .setSmallIcon(R.drawable.ic_qs_vela)
                .setContentTitle("$fromName requested Live Webcam")
                .setContentText("Tap to stream 1080p60 camera over Vela LAN")
                .setPriority(androidx.core.app.NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify(9413, notif)
        }
    }

    private fun observeTransferAudioEvents() {
        appScope.launch(Dispatchers.Default) {
            var lastHandledId: String? = null
            repository.activeIncoming.collect { single ->
                if (single != null && single.completed && single.transferId != lastHandledId) {
                    lastHandledId = single.transferId
                    sfxPlayer.play(
                        if (single.ok) CelestialSfx.INCOMING_ARRIVE else CelestialSfx.CANCEL_DISMISS,
                    )
                }
            }
        }
        appScope.launch(Dispatchers.Default) {
            var lastHandledId: String? = null
            repository.activeIncomingBatch.collect { batch ->
                if (batch != null && batch.finished && batch.batchId != lastHandledId) {
                    lastHandledId = batch.batchId
                    val arrivedOk = !batch.cancelled && batch.completedCount > 0
                    sfxPlayer.play(
                        if (arrivedOk) CelestialSfx.INCOMING_ARRIVE else CelestialSfx.CANCEL_DISMISS,
                    )
                }
            }
        }
        appScope.launch(Dispatchers.Default) {
            var lastHandledId: String? = null
            repository.activeOutgoing.collect { out ->
                if (out != null && out.completed && out.transferId != lastHandledId) {
                    lastHandledId = out.transferId
                    if (out.ok) {
                        sfxPlayer.playIfNotRecent(CelestialSfx.PORTAL_SWALLOW, 1_500L)
                    } else {
                        sfxPlayer.play(CelestialSfx.CANCEL_DISMISS)
                    }
                }
            }
        }
        appScope.launch(Dispatchers.Default) {
            var lastHandledId: String? = null
            repository.activeOutgoingBatch.collect { batch ->
                if (batch != null && batch.completed && batch.batchId != lastHandledId) {
                    lastHandledId = batch.batchId
                    if (!batch.cancelled && batch.ok) {
                        sfxPlayer.playIfNotRecent(CelestialSfx.PORTAL_SWALLOW, 1_500L)
                    } else {
                        sfxPlayer.play(CelestialSfx.CANCEL_DISMISS)
                    }
                }
            }
        }
    }

    private fun handleBleBeaconSeen(lanIp: String, httpPort: Int) {
        if (!NetworkUtils.isValidIpv4(lanIp)) return
        discoveryManager.probeDirectIp(lanIp)
        appScope.launch(Dispatchers.IO) {
            val candidatePorts = LinkedHashSet<Int>().apply {
                if (httpPort in 1..65535) add(httpPort)
                add(3102)
                add(3103)
            }
            for (port in candidatePorts) {
                val res = transferEngine.probePeerHealth(
                    host = lanIp,
                    port = port,
                    timeoutMs = 2_000L,
                ).getOrNull() ?: continue
                val (health, rttMs) = res
                if (health.deviceId.isBlank() || health.deviceId == config.deviceId) return@launch
                val kind = if (health.service.contains("desktop", ignoreCase = true) || port == 3102) {
                    "pc"
                } else {
                    "phone"
                }
                discoveryManager.upsertDirectPeer(
                    DeviceRecord(
                        deviceId = health.deviceId,
                        name = health.name.ifBlank { lanIp },
                        kind = kind,
                        online = true,
                        lanIp = lanIp,
                        tailscaleIp = health.tailscaleIp,
                        httpPort = port,
                        httpsPort = health.httpsPort,
                        certFingerprint = health.certFingerprint,
                        guestMode = health.guestMode,
                        guestExpiresInSec = health.guestExpiresInSec,
                        rttMs = rttMs,
                        route = ProtocolConstants.VIA_DIRECT_LAN,
                    ),
                )
                return@launch
            }
        }
    }

    fun setBleProximityEnabled(enabled: Boolean) {
        config.bleProximityEnabled = enabled
        bleProximity.startOrRefresh()
    }

    fun setWifiDirectEnabled(enabled: Boolean) {
        config.wifiDirectEnabled = enabled
        wifiDirectManager.setEnabled(enabled)
    }

    fun setGuestModeEnabled(enabled: Boolean) {
        repository.setGuestModeEnabled(enabled)
        guestModeExpiryJob?.cancel()
        if (enabled) {
            guestModeExpiryJob = appScope.launch {
                delay(ProtocolConstants.GUEST_MODE_DURATION_MS + 250L)
                repository.isGuestModeActive()
                discoveryManager.scanNow()
            }
        }
        discoveryManager.scanNow()
    }

    fun respondGuestRequest(transferId: String, accepted: Boolean) {
        if (accepted) {
            haptics.suctionThud()
        } else {
            haptics.hoverTick()
            sfxPlayer.play(CelestialSfx.CANCEL_DISMISS)
        }
        repository.resolvePendingGuestRequest(transferId, accepted)
    }

    fun startWebDrop() {
        webDropManager.start()
        webDropExpiryJob?.cancel()
        webDropExpiryJob = appScope.launch {
            delay(WebDropManager.SESSION_DURATION_MS + 300L)
            webDropManager.isActive()
        }
    }

    fun stopWebDrop() {
        webDropExpiryJob?.cancel()
        webDropManager.stop()
    }

    fun addWebDropSharedUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        appScope.launch(Dispatchers.IO) {
            for (uri in uris) {
                runCatching {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val (name, mime, size) = NetworkUtils.resolveUriMetadata(contentResolver, uri)
                webDropManager.addSharedFile(
                    name = name,
                    mime = mime,
                    sizeBytes = size,
                    uri = uri,
                )
            }
        }
    }

    fun removeWebDropSharedFile(id: String) {
        webDropManager.removeSharedFile(id)
    }

    private fun surfaceProximityNearby(deviceId: String, peerName: String, kind: String) {
        repository.setProximityLockedDevice(deviceId)
        val banner = ProximityNearbyBanner(
            id = UUID.randomUUID().toString(),
            deviceId = deviceId,
            peerName = peerName,
            kind = kind,
        )
        repository.showProximityNearbyBanner(banner)
        proximityBannerJob?.cancel()
        proximityBannerJob = appScope.launch {
            delay(2_400L)
            if (repository.proximityNearbyBanner.value?.id == banner.id) {
                repository.showProximityNearbyBanner(null)
            }
        }
        proximityLockExpiryJob?.cancel()
        proximityLockExpiryJob = appScope.launch {
            delay(60_000L)
            if (repository.proximityLockedDeviceId.value == deviceId) {
                repository.setProximityLockedDevice(null)
            }
        }
    }

    private fun handleBleProximityLocked(event: ProximityLockEvent) {
        val beacon = event.beacon
        val paired = repository.findPairedByDeviceIdHash(beacon.deviceIdHashHex)
        if (paired != null) {
            if (beacon.hasValidLanIpv4 && beacon.httpPort in 1..65535) {
                repository.updatePairedEndpoint(
                    deviceId = paired.deviceId,
                    lanIp = beacon.lanIp,
                    httpPort = beacon.httpPort,
                )
            }
            haptics.hoverTick()
            surfaceProximityNearby(paired.deviceId, paired.name, paired.kind)
            return
        }

        if (!beacon.hasValidLanIpv4 || beacon.httpPort !in 1..65535) return
        if (repository.pendingPairRequest.value != null) return

        appScope.launch {
            val probe = transferEngine.probePeerHealth(beacon.lanIp, beacon.httpPort, timeoutMs = 2_000L).getOrNull()
                ?: return@launch
            val (health, rttMs) = probe
            if (health.deviceId.isBlank() || health.deviceId == config.deviceId) return@launch

            if (repository.isPaired(health.deviceId)) {
                repository.updatePairedEndpoint(
                    deviceId = health.deviceId,
                    lanIp = beacon.lanIp,
                    httpPort = beacon.httpPort,
                    name = health.name,
                )
                haptics.hoverTick()
                surfaceProximityNearby(health.deviceId, health.name.ifBlank { beacon.lanIp }, beacon.kind)
                return@launch
            }
            if (repository.pendingPairRequest.value != null) return@launch

            val peer = DeviceRecord(
                deviceId = health.deviceId,
                name = health.name.ifBlank { beacon.lanIp },
                kind = beacon.kind,
                online = true,
                lanIp = beacon.lanIp,
                httpPort = beacon.httpPort,
                rttMs = rttMs,
                route = ProtocolConstants.VIA_DIRECT_LAN,
            )
            haptics.hoverTick()
            requestPair(peer, nfcVerified = false)
        }
    }

    fun handleNfcPeerDiscovered(
        peer: NfcPeerDescriptor,
        viaHce: Boolean,
        onReadyToBeam: ((DeviceRecord) -> Unit)? = null,
    ) {
        if (peer.deviceId.isBlank() || peer.deviceId == config.deviceId) return
        haptics.hoverTick()

        appScope.launch {
            val port = peer.httpPort.takeIf { it in 1..65535 } ?: if (peer.kind == "phone") 3103 else 3102
            var resolvedLan = peer.lanIp.takeIf { NetworkUtils.isValidIpv4(it) && !NetworkUtils.isTailscaleIp(it) }.orEmpty()
            var resolvedTs = peer.tailscaleIp.takeIf { NetworkUtils.isValidIpv4(it) }.orEmpty()
            var resolvedName = peer.name.ifBlank { "Vela Device" }
            var rttMs: Long? = null
            var reachableViaTs = false

            if (resolvedLan.isNotBlank()) {
                val lanProbe = transferEngine.probePeerHealth(
                    host = resolvedLan,
                    port = port,
                    timeoutMs = 2_000L,
                    expectedDeviceId = peer.deviceId,
                ).getOrNull()
                if (lanProbe != null && VelaRepository.isMatchingPeerHealth(peer.deviceId, lanProbe.first)) {
                    if (lanProbe.first.name.isNotBlank()) resolvedName = lanProbe.first.name
                    rttMs = lanProbe.second
                }
            }
            if (rttMs == null && resolvedTs.isNotBlank()) {
                val tsProbe = transferEngine.probePeerHealth(
                    host = resolvedTs,
                    port = port,
                    timeoutMs = 2_200L,
                    expectedDeviceId = peer.deviceId,
                ).getOrNull()
                if (tsProbe != null && VelaRepository.isMatchingPeerHealth(peer.deviceId, tsProbe.first)) {
                    if (tsProbe.first.name.isNotBlank()) resolvedName = tsProbe.first.name
                    rttMs = tsProbe.second
                    reachableViaTs = true
                }
            }

            if (repository.isPaired(peer.deviceId)) {
                val updated = repository.updatePairedEndpoint(
                    deviceId = peer.deviceId,
                    lanIp = resolvedLan,
                    tailscaleIp = resolvedTs,
                    httpPort = port,
                    name = resolvedName,
                ) ?: DeviceRecord(
                    deviceId = peer.deviceId,
                    name = resolvedName,
                    kind = peer.kind,
                    online = rttMs != null,
                    paired = true,
                    lanIp = resolvedLan,
                    tailscaleIp = resolvedTs,
                    httpPort = port,
                    rttMs = rttMs,
                    route = if (reachableViaTs) ProtocolConstants.VIA_DIRECT_TAILSCALE else ProtocolConstants.VIA_DIRECT_LAN,
                )
                if (rttMs != null) {
                    repository.updatePolledReachability(
                        deviceId = peer.deviceId,
                        online = true,
                        rttMs = rttMs,
                        viaTailscale = reachableViaTs,
                        updatedName = resolvedName,
                    )
                    surfaceProximityNearby(peer.deviceId, resolvedName, peer.kind)
                    if (onReadyToBeam != null) {
                        mainHandler.post { onReadyToBeam(updated) }
                    } else {
                        showToast("Targeted $resolvedName via NFC")
                    }
                } else {
                    showToast("NFC detected $resolvedName — connect both devices to the same Wi-Fi/Hotspot")
                }
                return@launch
            }

            // Unpaired peer discovered via NFC HCE (<4cm) or passive sticker
            if (rttMs == null) {
                showToast("NFC detected $resolvedName — connect both devices to the same Wi-Fi/Hotspot")
                return@launch
            }
            val candidate = DeviceRecord(
                deviceId = peer.deviceId,
                name = resolvedName,
                kind = peer.kind,
                online = true,
                lanIp = resolvedLan,
                tailscaleIp = resolvedTs,
                httpPort = port,
                rttMs = rttMs,
                route = if (reachableViaTs) ProtocolConstants.VIA_DIRECT_TAILSCALE else ProtocolConstants.VIA_DIRECT_LAN,
            )
            if (viaHce && onReadyToBeam != null) {
                pendingNfcBeamPeerId = peer.deviceId
                pendingNfcBeamCallback = onReadyToBeam
                pendingNfcBeamExpiresAt = System.currentTimeMillis() + 10_000L
            }
            requestPair(candidate, nfcVerified = true)
            showToast("Pairing with $resolvedName via NFC...")
        }
    }

    private fun generateSecretHex(): String {
        val bytes = ByteArray(32)
        rng.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun generateSixDigitCode(): String {
        val n = 100_000 + rng.nextInt(900_000)
        val s = n.toString()
        return "${s.substring(0, 3)}-${s.substring(3)}"
    }

    private fun setPendingPairWithExpiry(req: PendingPairRequest?) {
        pairExpiryJob?.cancel()
        pairExpiryJob = null
        repository.setPendingPairRequest(req)
        if (req != null) {
            pairExpiryJob = appScope.launch {
                delay(60_000L)
                if (repository.pendingPairRequest.value?.requestId == req.requestId) {
                    repository.setPendingPairRequest(null)
                }
            }
        }
    }

    private fun handleIncomingPairRequest(payload: PairRequestPayload, viaTailscale: Boolean = false) {
        if (payload.fromId == config.deviceId) return
        if (payload.nfcVerified && VelaNfcHceService.wasTouchedRecently(15_000L)) {
            val resolvedLan = payload.fromLanIp.takeIf { it.isNotBlank() && !NetworkUtils.isTailscaleIp(it) }.orEmpty()
            val resolvedTs = payload.fromTailscaleIp.takeIf { it.isNotBlank() }.orEmpty()
            repository.addPairedPeer(
                PairedDeviceRecord(
                    deviceId = payload.fromId,
                    name = payload.fromName,
                    kind = payload.fromKind,
                    sharedSecret = payload.secret,
                    lanIp = resolvedLan,
                    tailscaleIp = resolvedTs,
                    httpPort = payload.fromHttpPort,
                    httpsPort = payload.resolvedHttpsPort(),
                    certFingerprint = VelaTlsManager.normalizeFingerprint(payload.resolvedCertFingerprint()),
                    accentColor = payload.accentColor,
                )
            )
            haptics.suctionThud()
            sfxPlayer.play(CelestialSfx.INCOMING_ARRIVE)
            bleProximity.startOrRefresh()
            appScope.launch {
                val resp = PairRespondPayload(
                    requestId = payload.requestId,
                    fromId = config.deviceId,
                    fromName = config.deviceName,
                    fromKind = config.deviceKind,
                    fromLanIp = NetworkUtils.detectLanIp(),
                    fromTailscaleIp = NetworkUtils.detectTailscaleIp(),
                    fromHttpPort = config.httpPort,
                    httpsPort = config.httpsPort,
                    certFingerprint = tlsManager.certFingerprint,
                    accentColor = config.accentColor,
                    accepted = true,
                )
                transferEngine.postJsonToPeer(
                    lanIp = payload.fromLanIp,
                    tailscaleIp = payload.fromTailscaleIp,
                    httpPort = payload.fromHttpPort,
                    path = ProtocolConstants.PATH_PAIR_RESPOND,
                    bodyJson = ProtocolConstants.json.encodeToString(resp),
                    preferTailscale = viaTailscale || payload.fromLanIp.isBlank(),
                )
                showToast("NFC Paired with ${payload.fromName}")
                pollPairedReachabilityOnce()
            }
            return
        }
        setPendingPairWithExpiry(
            PendingPairRequest(
                requestId = payload.requestId,
                direction = "incoming",
                peerId = payload.fromId,
                peerName = payload.fromName,
                peerKind = payload.fromKind,
                peerLanIp = payload.fromLanIp,
                peerTailscaleIp = payload.fromTailscaleIp,
                peerHttpPort = payload.fromHttpPort,
                peerHttpsPort = payload.resolvedHttpsPort(),
                peerCertFingerprint = VelaTlsManager.normalizeFingerprint(payload.resolvedCertFingerprint()),
                accentColor = payload.accentColor,
                code = payload.code,
                secret = payload.secret,
                viaTailscale = viaTailscale,
            )
        )
        haptics.hoverTick()
    }

    private fun handleIncomingPairResponse(payload: PairRespondPayload) {
        val cur = repository.pendingPairRequest.value ?: return
        if (cur.requestId != payload.requestId) return
        setPendingPairWithExpiry(null)
        if (payload.accepted) {
            val resolvedLan = payload.fromLanIp
                .takeIf { it.isNotBlank() && !NetworkUtils.isTailscaleIp(it) }
                ?: cur.peerLanIp.takeIf { it.isNotBlank() && !NetworkUtils.isTailscaleIp(it) }.orEmpty()
            val resolvedTs = payload.fromTailscaleIp
                .takeIf { it.isNotBlank() }
                ?: cur.peerTailscaleIp
            val resolvedHttps = payload.resolvedHttpsPort().takeIf { it > 0 } ?: cur.peerHttpsPort
            val resolvedFp = VelaTlsManager.normalizeFingerprint(
                payload.resolvedCertFingerprint().ifBlank { cur.peerCertFingerprint },
            )
            repository.addPairedPeer(
                PairedDeviceRecord(
                    deviceId = payload.fromId,
                    name = payload.fromName,
                    kind = payload.fromKind,
                    sharedSecret = cur.secret,
                    lanIp = resolvedLan,
                    tailscaleIp = resolvedTs,
                    httpPort = payload.fromHttpPort,
                    httpsPort = resolvedHttps,
                    certFingerprint = resolvedFp,
                    accentColor = payload.accentColor,
                )
            )
            haptics.suctionThud()
            sfxPlayer.play(CelestialSfx.INCOMING_ARRIVE)
            showToast("Paired with ${payload.fromName}")
            bleProximity.startOrRefresh()
            val autoBeamCb = pendingNfcBeamCallback
            if (autoBeamCb != null &&
                pendingNfcBeamPeerId == payload.fromId &&
                System.currentTimeMillis() <= pendingNfcBeamExpiresAt
            ) {
                pendingNfcBeamCallback = null
                pendingNfcBeamPeerId = null
                val pairedDev = repository.findDevice(payload.fromId) ?: DeviceRecord(
                    deviceId = payload.fromId,
                    name = payload.fromName,
                    kind = payload.fromKind,
                    online = true,
                    paired = true,
                    lanIp = resolvedLan,
                    tailscaleIp = resolvedTs,
                    httpPort = payload.fromHttpPort,
                )
                mainHandler.post { autoBeamCb(pairedDev) }
            }
            appScope.launch { pollPairedReachabilityOnce() }
        } else {
            bleProximity.triggerCooldownForDevice(payload.fromId)
            sfxPlayer.play(CelestialSfx.CANCEL_DISMISS)
            showToast("${payload.fromName} declined pairing")
        }
    }

    fun requestPair(peer: DeviceRecord, nfcVerified: Boolean = false) {
        if ((peer.lanIp.isBlank() && peer.tailscaleIp.isBlank()) || peer.httpPort <= 0) {
            showToast("Device has no reachable IP or port")
            return
        }
        bleProximity.clearCooldownForDevice(peer.deviceId)
        val requestId = UUID.randomUUID().toString()
        val code = generateSixDigitCode()
        val secret = generateSecretHex()

        setPendingPairWithExpiry(
            PendingPairRequest(
                requestId = requestId,
                direction = "outgoing",
                peerId = peer.deviceId,
                peerName = peer.name,
                peerKind = peer.kind,
                peerLanIp = peer.lanIp,
                peerTailscaleIp = peer.tailscaleIp,
                peerHttpPort = peer.httpPort,
                peerHttpsPort = peer.httpsPort,
                peerCertFingerprint = VelaTlsManager.normalizeFingerprint(peer.certFingerprint),
                accentColor = peer.accentColor,
                code = code,
                secret = secret,
            )
        )

        appScope.launch {
            val payload = PairRequestPayload(
                requestId = requestId,
                fromId = config.deviceId,
                fromName = config.deviceName,
                fromKind = config.deviceKind,
                fromLanIp = NetworkUtils.detectLanIp(),
                fromTailscaleIp = NetworkUtils.detectTailscaleIp(),
                fromHttpPort = config.httpPort,
                httpsPort = config.httpsPort,
                certFingerprint = tlsManager.certFingerprint,
                accentColor = config.accentColor,
                code = code,
                secret = secret,
                nfcVerified = nfcVerified,
            )
            val res = transferEngine.postJsonToPeer(
                lanIp = peer.lanIp,
                tailscaleIp = peer.tailscaleIp,
                httpPort = peer.httpPort,
                path = ProtocolConstants.PATH_PAIR_REQUEST,
                bodyJson = ProtocolConstants.json.encodeToString(payload),
                preferTailscale = peer.route == ProtocolConstants.VIA_DIRECT_TAILSCALE || peer.lanIp.isBlank(),
            )
            if (res.isFailure) {
                setPendingPairWithExpiry(null)
                showToast("Could not contact ${peer.name}")
            }
        }
    }

    fun pairByIp(
        rawAddress: String,
        onResult: (ok: Boolean, message: String) -> Unit = { _, _ -> },
    ) {
        val parsed = NetworkUtils.parseHostPort(rawAddress)
        if (parsed == null) {
            mainHandler.post { onResult(false, "Enter a valid IP (e.g. 100.x.y.z or 100.x.y.z:3102)") }
            return
        }
        val (host, explicitPort) = parsed
        val candidatePorts = if (explicitPort != null) listOf(explicitPort) else listOf(3102, 3103)
        val isTs = NetworkUtils.isTailscaleIp(host)
        val isPrivateLan = !isTs && (
            host.startsWith("192.168.") ||
                host.startsWith("10.") ||
                Regex("^172\\.(1[6-9]|2[0-9]|3[01])\\.").containsMatchIn(host)
            )
        val probeTimeoutMs = if (isTs || !isPrivateLan) 5_000L else 2_500L

        appScope.launch {
            val matched = transferEngine.probePortsParallel(
                host = host,
                ports = candidatePorts,
                timeoutMs = probeTimeoutMs,
                retryOnTimeout = true,
            )
            if (matched == null) {
                mainHandler.post { onResult(false, "No Vela device found at $host") }
                return@launch
            }
            val (health, rttMs, resolvedPort) = matched
            if (health.deviceId == config.deviceId) {
                mainHandler.post { onResult(false, "Cannot pair with this device") }
                return@launch
            }
            val serviceLower = health.service.lowercase()
            val kind = when {
                serviceLower.contains("desktop") -> "pc"
                serviceLower.contains("android") -> "phone"
                serviceLower.contains("server") -> "server"
                else -> "pc"
            }
            val resolvedName = health.name.ifBlank { host }
            val existing = repository.getPairedPeer(health.deviceId)
            if (existing != null) {
                val updated = existing.copy(
                    name = health.name.ifBlank { existing.name },
                    lanIp = if (!isTs) host else existing.lanIp,
                    tailscaleIp = if (isTs) host else existing.tailscaleIp,
                    httpPort = resolvedPort,
                )
                repository.addPairedPeer(updated)
                if (isTs) {
                    repository.evictStaleDiscoveredPeer(health.deviceId)
                }
                repository.updatePolledReachability(
                    deviceId = health.deviceId,
                    online = true,
                    rttMs = rttMs,
                    viaTailscale = isTs,
                    updatedName = updated.name,
                    updatedLanIp = health.lanIp,
                    updatedTailscaleIp = health.tailscaleIp,
                )
                val stillPairedRemotely = transferEngine.verifyPeerPairing(
                    host = host,
                    port = resolvedPort,
                    sharedSecret = existing.sharedSecret,
                    timeoutMs = probeTimeoutMs,
                )
                if (stillPairedRemotely == false) {
                    val repairPeer = DeviceRecord(
                        deviceId = health.deviceId,
                        name = updated.name,
                        kind = kind,
                        online = true,
                        lanIp = if (isTs) "" else host,
                        tailscaleIp = if (isTs) host else "",
                        httpPort = resolvedPort,
                        httpsPort = health.httpsPort,
                        certFingerprint = VelaTlsManager.normalizeFingerprint(health.certFingerprint),
                        rttMs = rttMs,
                        route = if (isTs) ProtocolConstants.VIA_DIRECT_TAILSCALE else ProtocolConstants.VIA_DIRECT_LAN,
                    )
                    requestPair(repairPeer)
                    mainHandler.post { onResult(true, "Pair request sent to ${updated.name}") }
                } else {
                    val viaLabel = if (isTs) "Tailscale" else "LAN"
                    mainHandler.post { onResult(true, "Connected to ${updated.name} via $viaLabel") }
                }
                return@launch
            }

            val peer = DeviceRecord(
                deviceId = health.deviceId,
                name = resolvedName,
                kind = kind,
                online = true,
                lanIp = if (isTs) "" else host,
                tailscaleIp = if (isTs) host else "",
                httpPort = resolvedPort,
                httpsPort = health.httpsPort,
                certFingerprint = VelaTlsManager.normalizeFingerprint(health.certFingerprint),
                rttMs = rttMs,
                route = if (isTs) ProtocolConstants.VIA_DIRECT_TAILSCALE else ProtocolConstants.VIA_DIRECT_LAN,
            )
            requestPair(peer)
            mainHandler.post { onResult(true, "Pair request sent to ${peer.name}") }
        }
    }

    suspend fun handleNetworkChangeReconnect() {
        val localLan = NetworkUtils.detectLanIp()
        if (localLan.isBlank()) {
            repository.clearDiscoveredPeers()
        } else {
            discoveryManager.scanNow()
        }
        bleProximity.startOrRefresh()
        pollPairedReachabilityOnce()
    }

    suspend fun pollPairedReachabilityOnce() = coroutineScope {
        // Poll ALL paired peers (even if a stale UDP discoveredPeers entry exists whose LAN probe fails!)
        val candidates = repository.pairedDevicesSnapshot().filter { peer ->
            peer.httpPort > 0 && (peer.tailscaleIp.isNotBlank() || peer.lanIp.isNotBlank())
        }
        candidates.map { peer ->
            async(Dispatchers.IO) {
                var reached = false
                if (peer.lanIp.isNotBlank()) {
                    val res = transferEngine.probePeerHealth(
                        host = peer.lanIp,
                        port = peer.httpPort,
                        timeoutMs = BeamTransferEngine.LAN_CONNECT_TIMEOUT_MS,
                        expectedDeviceId = peer.deviceId,
                    )
                    val pair = res.getOrNull()
                    if (pair != null && VelaRepository.isMatchingPeerHealth(peer.deviceId, pair.first)) {
                        val health = pair.first
                        repository.updatePolledReachability(
                            deviceId = peer.deviceId,
                            online = true,
                            rttMs = pair.second,
                            viaTailscale = false,
                            updatedName = health.name,
                            updatedLanIp = health.lanIp,
                            updatedTailscaleIp = health.tailscaleIp,
                            healthDeviceId = health.deviceId,
                        )
                        reached = true
                    } else if (repository.isDiscoveredOnLan(peer.deviceId)) {
                        repository.evictStaleDiscoveredPeer(peer.deviceId)
                    }
                } else if (repository.isDiscoveredOnLan(peer.deviceId)) {
                    repository.evictStaleDiscoveredPeer(peer.deviceId)
                }
                if (!reached && peer.tailscaleIp.isNotBlank()) {
                    val res = transferEngine.probePeerHealth(
                        host = peer.tailscaleIp,
                        port = peer.httpPort,
                        timeoutMs = 4_000L,
                        expectedDeviceId = peer.deviceId,
                    )
                    val pair = res.getOrNull()
                    if (pair != null && VelaRepository.isMatchingPeerHealth(peer.deviceId, pair.first)) {
                        val health = pair.first
                        repository.updatePolledReachability(
                            deviceId = peer.deviceId,
                            online = true,
                            rttMs = pair.second,
                            viaTailscale = true,
                            updatedName = health.name,
                            updatedLanIp = health.lanIp,
                            updatedTailscaleIp = health.tailscaleIp,
                            healthDeviceId = health.deviceId,
                        )
                        reached = true
                    }
                }
                if (!reached) {
                    repository.updatePolledReachability(
                        deviceId = peer.deviceId,
                        online = false,
                        rttMs = null,
                        viaTailscale = peer.tailscaleIp.isNotBlank() && peer.lanIp.isBlank(),
                    )
                }
            }
        }.awaitAll()
    }

    fun respondPair(requestId: String, accepted: Boolean) {
        val cur = repository.pendingPairRequest.value ?: return
        if (cur.requestId != requestId) {
            if (!accepted) setPendingPairWithExpiry(null)
            return
        }
        if (cur.direction == "outgoing") {
            setPendingPairWithExpiry(null)
            return
        }

        if (accepted) {
            repository.addPairedPeer(
                PairedDeviceRecord(
                    deviceId = cur.peerId,
                    name = cur.peerName,
                    kind = cur.peerKind,
                    sharedSecret = cur.secret,
                    lanIp = cur.peerLanIp,
                    tailscaleIp = cur.peerTailscaleIp,
                    httpPort = cur.peerHttpPort,
                    httpsPort = cur.peerHttpsPort,
                    certFingerprint = VelaTlsManager.normalizeFingerprint(cur.peerCertFingerprint),
                    accentColor = cur.accentColor,
                )
            )
            haptics.suctionThud()
            sfxPlayer.play(CelestialSfx.INCOMING_ARRIVE)
            bleProximity.startOrRefresh()
        } else {
            bleProximity.triggerCooldownForDevice(cur.peerId)
            sfxPlayer.play(CelestialSfx.CANCEL_DISMISS)
        }
        setPendingPairWithExpiry(null)

        appScope.launch {
            val payload = PairRespondPayload(
                requestId = requestId,
                fromId = config.deviceId,
                fromName = config.deviceName,
                fromKind = config.deviceKind,
                fromLanIp = NetworkUtils.detectLanIp(),
                fromTailscaleIp = NetworkUtils.detectTailscaleIp(),
                fromHttpPort = config.httpPort,
                httpsPort = config.httpsPort,
                certFingerprint = tlsManager.certFingerprint,
                accentColor = config.accentColor,
                accepted = accepted,
            )
            transferEngine.postJsonToPeer(
                lanIp = cur.peerLanIp,
                tailscaleIp = cur.peerTailscaleIp,
                httpPort = cur.peerHttpPort,
                path = ProtocolConstants.PATH_PAIR_RESPOND,
                bodyJson = ProtocolConstants.json.encodeToString(payload),
                preferTailscale = cur.viaTailscale || cur.peerLanIp.isBlank(),
            )
            if (accepted) {
                showToast("Paired with ${cur.peerName}")
                pollPairedReachabilityOnce()
            }
        }
    }

    fun unpairDevice(deviceId: String) {
        val existing = repository.removePairedPeer(deviceId) ?: return
        appScope.launch {
            transferEngine.postJsonToPeer(
                lanIp = existing.lanIp,
                tailscaleIp = existing.tailscaleIp,
                httpPort = existing.httpPort,
                path = ProtocolConstants.PATH_PAIR_UNPAIR,
                bodyJson = ProtocolConstants.json.encodeToString(PairUnpairPayload(config.deviceId)),
                extraHeaders = mapOf(
                    ProtocolConstants.HEADER_SENDER_ID to config.deviceId,
                    ProtocolConstants.HEADER_TOKEN to existing.sharedSecret,
                    "Authorization" to "Bearer ${existing.sharedSecret}",
                ),
                preferTailscale = existing.lanIp.isBlank(),
            )
        }
        showToast("Unpaired ${existing.name}")
        bleProximity.startOrRefresh()
    }

    fun showClipboardWhisper(label: String, isImage: Boolean = false) {
        val id = UUID.randomUUID().toString()
        repository.showPassiveClipBanner(
            id = id,
            fromName = "",
            text = label,
            isImage = isImage,
            customLabel = label,
        )
        appScope.launch {
            delay(1_600L)
            repository.dismissPassiveClipBanner(id)
        }
    }

    private fun handleIncomingClipboardImage(fromName: String, file: File, mime: String, hash: String) {
        if (!config.autoClipboardSync) return
        val uri = runCatching {
            FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        }.getOrNull() ?: return
        clipboardSync.applyIncomingImageUri(uri, hash = hash, mime = mime)
        if (config.soundEnabled && config.clipboardSoundEnabled) {
            sfxPlayer.play(CelestialSfx.CLIPBOARD_TICK)
        }
        val id = "clip-img-$hash"
        repository.showPassiveClipBanner(
            id = id,
            fromName = fromName,
            text = "Image",
            isImage = true,
        )
        appScope.launch {
            delay(1_600L)
            repository.dismissPassiveClipBanner(id)
        }
    }

    fun handleIncomingClipboard(
        transferId: String,
        fromId: String,
        fromName: String,
        text: String,
        via: String,
        passive: Boolean = false,
        hash: String? = null,
    ) {
        if (!seenClipboardIds.add(transferId)) return
        if (seenClipboardIds.size > 64) {
            seenClipboardIds.iterator().let { if (it.hasNext()) { it.next(); it.remove() } }
        }

        clipboardSync.applyIncomingClipboard(text, hash)

        if (passive) {
            if (!config.autoClipboardSync) return
            if (config.soundEnabled && config.clipboardSoundEnabled) {
                sfxPlayer.play(CelestialSfx.CLIPBOARD_TICK)
            }
            repository.showPassiveClipBanner(transferId, fromName, text)
            appScope.launch {
                delay(1400L)
                repository.dismissPassiveClipBanner(transferId)
            }
            return
        }

        repository.completeIncoming(
            transferId = transferId,
            filename = "Clipboard",
            savedPath = null,
            via = via,
            ok = true,
            fromId = fromId,
            fromName = fromName,
            kind = "clipboard",
            sizeBytes = text.toByteArray().size.toLong(),
            textContent = text,
        )
    }

    fun openMediaInGallery(file: File?, mediaStoreUri: Uri?, mime: String) {
        mainHandler.post {
            runCatching {
                val uri = mediaStoreUri
                    ?: file?.let { FileProvider.getUriForFile(this, "$packageName.fileprovider", it) }
                    ?: return@runCatching
                val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, mime)
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP
                    )
                }
                startActivity(viewIntent)
            }.onFailure { err ->
                Log.w(TAG, "Auto-open Gallery fallback failed: ${err.message}")
            }
        }
    }

    fun copyTextToClipboard(label: String, text: String) {
        clipboardSync.applyIncomingClipboard(text)
    }

    fun readClipboardText(): String? = runCatching {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = cm.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        clip.getItemAt(0).coerceToText(this)?.toString()?.takeIf { it.isNotBlank() }
    }.getOrNull()

    fun beamQuickItem(item: QuickBeamItem, target: DeviceRecord) {
        activeSendJob = appScope.launch {
            val ok = when {
                item.kind == "clipboard" && !item.text.isNullOrBlank() -> transferEngine.sendClipboard(item.text, target).isSuccess
                item.file != null && item.file.exists() -> transferEngine.sendFile(item.file, target).isSuccess
                item.uri != null -> transferEngine.sendUri(item.uri, target).isSuccess
                else -> false
            }
            if (ok) directShareShortcuts.reportUsed(target.deviceId)
            clearOutgoingSoon()
        }
    }

    fun beamUri(uri: Uri, target: DeviceRecord) {
        activeSendJob = appScope.launch {
            if (transferEngine.sendUri(uri, target).isSuccess) {
                directShareShortcuts.reportUsed(target.deviceId)
            }
            clearOutgoingSoon()
        }
    }

    fun beamFile(file: File, target: DeviceRecord) {
        activeSendJob = appScope.launch {
            try {
                if (transferEngine.sendFile(file, target).isSuccess) {
                    directShareShortcuts.reportUsed(target.deviceId)
                }
            } finally {
                withContext(NonCancellable + Dispatchers.IO) {
                    CacheHygiene.cleanupStagedDropFiles(cacheDir, listOf(file))
                }
                clearOutgoingSoon()
            }
        }
    }

    fun beamFiles(files: List<File>, target: DeviceRecord) {
        if (files.isEmpty()) return
        activeSendJob = appScope.launch {
            try {
                if ((transferEngine.sendBatchFiles(files, target).getOrNull() ?: 0) > 0) {
                    directShareShortcuts.reportUsed(target.deviceId)
                }
            } finally {
                withContext(NonCancellable + Dispatchers.IO) {
                    CacheHygiene.cleanupStagedDropFiles(cacheDir, files)
                }
                clearOutgoingSoon()
            }
        }
    }

    fun beamUris(uris: List<Uri>, target: DeviceRecord) {
        if (uris.isEmpty()) return
        activeSendJob = appScope.launch {
            if ((transferEngine.sendBatchUris(uris, target).getOrNull() ?: 0) > 0) {
                directShareShortcuts.reportUsed(target.deviceId)
            }
            clearOutgoingSoon()
        }
    }

    fun beamRetainedUris(sources: List<BeamTransferEngine.RetainedUriSource>, target: DeviceRecord) {
        if (sources.isEmpty()) return
        activeSendJob = appScope.launch {
            if ((transferEngine.sendRetainedUris(sources, target).getOrNull() ?: 0) > 0) {
                directShareShortcuts.reportUsed(target.deviceId)
            }
            clearOutgoingSoon()
        }
    }

    fun beamGuestUri(uri: Uri, target: DeviceRecord) {
        activeSendJob = appScope.launch {
            val res = transferEngine.sendGuestUri(uri, target)
            if (res.isFailure) {
                showToast(res.exceptionOrNull()?.message ?: "Guest send failed")
            }
            clearOutgoingSoon()
        }
    }

    fun beamFolderTree(treeUri: Uri, target: DeviceRecord) {
        activeSendJob = appScope.launch(Dispatchers.IO) {
            val (folderName, items) = BeamTransferEngine.walkSafFolderTree(contentResolver, treeUri)
            if (items.isEmpty()) {
                showToast("Folder \"$folderName\" is empty")
                return@launch
            }
            val label = if (items.size == 1) {
                "Sending $folderName (1 file) to ${target.name}…"
            } else {
                "Sending $folderName (${items.size} files) to ${target.name}…"
            }
            showToast(label)
            if ((transferEngine.sendBatchFolderItems(items, target).getOrNull() ?: 0) > 0) {
                directShareShortcuts.reportUsed(target.deviceId)
            }
            clearOutgoingSoon()
        }
    }

    fun skipActiveOutgoingBatchItem(batchId: String? = null, transferId: String? = null) {
        appScope.launch {
            transferEngine.skipActiveBatchItem(batchId, transferId)
        }
    }

    fun cancelActiveOutgoingBatch(batchId: String? = null) {
        val batchSnapshot = batchId ?: repository.activeOutgoingBatch.value?.batchId
        appScope.launch {
            transferEngine.cancelActiveBatch(batchSnapshot)
            activeSendJob?.cancel()
            activeSendJob = null
            delay(4_200L)
            val cur = repository.activeOutgoingBatch.value
            if (cur != null && cur.completed && (batchSnapshot == null || cur.batchId == batchSnapshot)) {
                repository.setOutgoingBatch(null)
            }
        }
    }

    fun skipActiveIncomingBatchItem(batchId: String, transferId: String) {
        val prev = repository.activeIncomingBatch.value
        val senderId = prev?.fromId
        // Optimistic 0ms card pop & instant socket kill
        repository.skipIncomingBatchItem(batchId, transferId, "receiver_skipped")
        httpReceiver.abortIncomingTransfer(transferId)
        if (!senderId.isNullOrBlank()) {
            appScope.launch {
                transferEngine.sendBatchCancelToPeer(
                    peerId = senderId,
                    batchId = batchId,
                    scope = "item",
                    transferId = transferId,
                    reason = "receiver_skipped",
                )
            }
        }
    }

    fun cancelActiveIncomingBatch(batchId: String) {
        val senderId = repository.activeIncomingBatch.value?.fromId
        repository.cancelIncomingBatch(batchId, "receiver_cancelled")
        httpReceiver.abortIncomingBatch(batchId)
        appScope.launch {
            if (!senderId.isNullOrBlank()) {
                transferEngine.sendBatchCancelToPeer(
                    peerId = senderId,
                    batchId = batchId,
                    scope = "all",
                    transferId = null,
                    reason = "receiver_cancelled",
                )
            }
            delay(3_200L)
            val cur = repository.activeIncomingBatch.value
            if (cur != null && cur.batchId == batchId && cur.cancelled && cur.completedCount == 0) {
                repository.dismissIncomingBatch(batchId)
            }
        }
    }

    fun cancelActiveIncomingSingle(transferId: String) {
        val senderId = repository.activeIncoming.value
            ?.takeIf { it.transferId == transferId }
            ?.fromId
        // Mark aborted + cancelled in-place BEFORE closing socket so IOException cannot revive a zombie card
        // and the Celestial Portal overlay plays the swallow animation cleanly (no 0ms poof).
        repository.cancelIncomingSingle(transferId, "Cancelled")
        httpReceiver.abortIncomingTransfer(transferId)
        appScope.launch {
            if (!senderId.isNullOrBlank()) {
                transferEngine.sendBatchCancelToPeer(
                    peerId = senderId,
                    batchId = "",
                    scope = "all",
                    transferId = transferId,
                    reason = "receiver_cancelled",
                )
            }
            // Safety cleanup if overlay permission is unavailable so state never leaks.
            delay(3_200L)
            val cur = repository.activeIncoming.value
            if (cur != null && cur.transferId == transferId && cur.completed && !cur.ok) {
                repository.dismissIncoming()
            }
        }
    }

    fun beamClipboard(text: String, target: DeviceRecord) {
        appScope.launch {
            if (transferEngine.sendClipboard(text, target).isSuccess) {
                directShareShortcuts.reportUsed(target.deviceId)
            }
            clearOutgoingSoon()
        }
    }

    private fun clearOutgoingSoon() {
        val idSnapshot = repository.activeOutgoing.value?.transferId
        val batchSnapshot = repository.activeOutgoingBatch.value?.batchId
        appScope.launch {
            delay(4_800L)
            val cur = repository.activeOutgoing.value
            if (cur != null && cur.completed && idSnapshot != null && cur.transferId == idSnapshot) {
                repository.setOutgoing(null)
            }
            val curBatch = repository.activeOutgoingBatch.value
            if (curBatch != null && curBatch.completed && batchSnapshot != null && curBatch.batchId == batchSnapshot) {
                repository.setOutgoingBatch(null)
            }
        }
    }

    fun openFolder(saveDir: String?, primarySavedPath: String?) {
        mainHandler.post {
            val extRoot = Environment.getExternalStorageDirectory().absolutePath.trimEnd('/')
            val resolvedDir = saveDir?.takeIf { it.isNotBlank() }
                ?: primarySavedPath?.let { File(it).parent }
                ?: config.dropDirPath
            val relPath = resolvedDir.removePrefix(extRoot).trimStart('/')

            // 1. Open exact folder via ExternalStorage DocumentsProvider (HyperOS / Android Files)
            if (relPath.isNotBlank()) {
                val docUri = DocumentsContract.buildDocumentUri(
                    "com.android.externalstorage.documents",
                    "primary:$relPath",
                )
                val openedDir = runCatching {
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(docUri, "vnd.android.document/directory")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(intent)
                    true
                }.getOrDefault(false)
                if (openedDir) return@post
            }

            // 2. Fallback: primary saved file (e.g. Gallery/viewer) or Downloads view
            val openedDownloads = runCatching {
                val dl = Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(dl)
                true
            }.getOrDefault(false)
            if (!openedDownloads && !primarySavedPath.isNullOrBlank()) {
                openFile(primarySavedPath)
            }
        }
    }

    private fun resolveSharableUri(pathOrUri: String): Pair<Uri, String>? {
        if (pathOrUri.startsWith("content://")) {
            val uri = Uri.parse(pathOrUri)
            val name = runCatching { NetworkUtils.resolveUriMetadata(contentResolver, uri).first }
                .getOrNull()?.takeIf { it.isNotBlank() }
                ?: uri.lastPathSegment
                ?: "file"
            return uri to name
        }
        val file = File(pathOrUri)
        if (!file.exists()) return null
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        return uri to file.name
    }

    fun openFile(path: String, mime: String? = null) {
        val resolved = resolveSharableUri(path)
        if (resolved == null) {
            showToast("File not found")
            return
        }
        val (uri, name) = resolved
        val cleanMime = mime?.takeIf {
            it.isNotBlank() && it != "*/*" && !it.equals("application/octet-stream", ignoreCase = true)
        }
        val resolverMime = runCatching { contentResolver.getType(uri) }.getOrNull()?.takeIf {
            it.isNotBlank() && it != "*/*" && !it.equals("application/octet-stream", ignoreCase = true)
        }
        val resolvedMime = when {
            NetworkUtils.isApkFile(name, cleanMime) || NetworkUtils.isApkFile(name, resolverMime) ->
                NetworkUtils.APK_MIME
            cleanMime != null -> cleanMime
            resolverMime != null -> resolverMime
            else -> NetworkUtils.guessMimeFromName(name)
        }
        if (resolvedMime == NetworkUtils.APK_MIME) {
            openApkInstaller(path, uri, name)
            return
        }
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, resolvedMime)
                clipData = ClipData.newRawUri(name, uri)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        }.onFailure {
            showToast("No app to open $name")
        }
    }

    private fun openApkInstaller(rawPath: String, sourceUri: Uri, displayName: String) {
        if (!packageManager.canRequestPackageInstalls()) {
            showToast("Allow Install unknown apps for Vela, then tap Open again")
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:$packageName"),
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { startActivity(settingsIntent) }
                .onFailure { showToast("Enable Install unknown apps in Settings") }
            return
        }

        val authority = "$packageName.fileprovider"
        val launchWithUri: (Uri) -> Unit = { apkUri ->
            runCatching {
                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(apkUri, NetworkUtils.APK_MIME)
                    clipData = ClipData.newRawUri(displayName, apkUri)
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                startActivity(installIntent)
            }.onFailure { err ->
                Log.w(TAG, "APK installer launch failed for $displayName: ${err.message}")
                showToast("Cannot open installer for $displayName")
            }
        }

        // Local File paths already resolve to FileProvider URIs; launch synchronously.
        if (!rawPath.startsWith("content://") || sourceUri.authority == authority) {
            launchWithUri(sourceUri)
            return
        }

        // MediaStore content:// URIs are rejected by AOSP/MIUI/HyperOS PackageInstaller:
        // stream into cacheDir/apk_install/ and hand PackageInstaller a FileProvider URI.
        appScope.launch(Dispatchers.IO) {
            val stagedFile = runCatching {
                val stageDir = File(cacheDir, CacheHygiene.APK_INSTALL_DIR).apply { mkdirs() }
                stageDir.listFiles()?.forEach { runCatching { it.deleteRecursively() } }
                val baseName = NetworkUtils.sanitizeFilename(displayName).ifBlank { "package.apk" }
                val apkFileName = if (baseName.endsWith(".apk", ignoreCase = true)) baseName else "$baseName.apk"
                val outFile = File(stageDir, apkFileName)
                contentResolver.openInputStream(sourceUri)?.use { input ->
                    outFile.outputStream().use { output ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            output.write(buf, 0, read)
                        }
                        output.flush()
                    }
                } ?: error("Cannot read APK stream")
                if (!outFile.isFile || outFile.length() <= 0L) error("Empty APK file")
                outFile
            }.getOrNull()

            mainHandler.post {
                if (stagedFile == null) {
                    showToast("Cannot prepare installer for $displayName")
                    return@post
                }
                val fileProviderUri = runCatching {
                    FileProvider.getUriForFile(this@VelaApp, authority, stagedFile)
                }.getOrNull()
                if (fileProviderUri == null) {
                    showToast("Cannot prepare installer for $displayName")
                    return@post
                }
                launchWithUri(fileProviderUri)
            }
        }
    }

    fun shareFile(path: String, mime: String? = null) {
        val resolved = resolveSharableUri(path)
        if (resolved == null) {
            showToast("File not found")
            return
        }
        val (uri, name) = resolved
        runCatching {
            val resolvedMime = mime?.takeIf { it.isNotBlank() && it != "*/*" }
                ?: contentResolver.getType(uri)
                ?: NetworkUtils.guessMimeFromName(name)
            val share = Intent(Intent.ACTION_SEND).apply {
                type = resolvedMime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(share, "Share $name").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(chooser)
        }.onFailure {
            showToast("Cannot share $name")
        }
    }

    fun copyIncomingAction(state: IncomingBeamState) {
        if (!state.textContent.isNullOrBlank()) {
            copyTextToClipboard("Vela", state.textContent)
            showToast("Copied")
            return
        }
        val path = state.savedPath
        if (!path.isNullOrBlank()) {
            val contentUri = if (path.startsWith("content://")) Uri.parse(path) else null
            val file = if (contentUri == null) File(path).takeIf { it.exists() } else null
            if ((contentUri != null || file != null) && (state.mime.startsWith("image/") || state.mime.startsWith("text/"))) {
                autoCopyReceivedItem(file, contentUri, state.mime, state.kind)
                showToast("Copied")
                return
            }
        }
        val text = state.filename
        copyTextToClipboard("Vela", text)
        showToast("Copied")
    }

    fun autoCopyReceivedItem(file: File?, mediaStoreUri: Uri?, mime: String, kind: String) {
        runCatching {
            if (mime.startsWith("image/") || kind == "image") {
                val uri = mediaStoreUri
                    ?: file?.takeIf { it.exists() }?.let { FileProvider.getUriForFile(this, "$packageName.fileprovider", it) }
                    ?: return
                clipboardSync.applyIncomingImageUri(uri, mime)
            } else if (mime.startsWith("text/")) {
                val text = when {
                    mediaStoreUri != null -> contentResolver.openInputStream(mediaStoreUri)?.use { input ->
                        val maxLen = 262_145
                        val baos = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        while (baos.size() < maxLen) {
                            val n = input.read(buf, 0, minOf(buf.size, maxLen - baos.size()))
                            if (n <= 0) break
                            baos.write(buf, 0, n)
                        }
                        val bytes = baos.toByteArray()
                        if (bytes.size in 1..262_144) bytes.toString(Charsets.UTF_8) else ""
                    }.orEmpty()
                    file != null && file.exists() && file.length() in 1L..262_144L -> file.readText(Charsets.UTF_8)
                    else -> ""
                }
                if (text.isNotEmpty()) {
                    clipboardSync.applyIncomingClipboard(text)
                }
            }
        }.onFailure { err ->
            Log.w(TAG, "Auto-copy received item failed: ${err.message}")
        }
    }

    fun openExternalLink(rawUrl: String) {
        val validUrl = NetworkUtils.extractSingleHandoffUrl(rawUrl) ?: return
        mainHandler.post {
            runCatching {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(validUrl)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(intent)
            }.onFailure {
                showToast("No browser available")
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            ThumbMemoryCache.clear()
            if (::transferEngine.isInitialized) {
                transferEngine.trimIdleMemory()
            }
            appScope.launch(Dispatchers.IO) {
                CacheHygiene.pruneStartupCache(cacheDir)
            }
        }
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            releaseSfxIfInitialized()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        releaseSfxIfInitialized()
    }

    fun showToast(msg: String) {
        mainHandler.post {
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        private const val TAG = "VelaApp"
    }
}
