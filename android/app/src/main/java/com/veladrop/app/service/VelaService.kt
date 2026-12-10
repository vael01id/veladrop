package com.veladrop.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Build
import android.os.IBinder
import android.util.Base64
import android.util.Log
import androidx.core.app.NotificationCompat
import com.veladrop.app.ClipboardTrampolineActivity
import com.veladrop.app.VelaApp
import com.veladrop.app.MainActivity
import com.veladrop.app.R
import com.veladrop.app.data.VelaConfig
import com.veladrop.app.data.IncomingBeamState
import com.veladrop.app.protocol.BatchAnnounceItem
import com.veladrop.app.protocol.BatchAnnouncePayload
import com.veladrop.app.protocol.OutgoingBatchState
import com.veladrop.app.protocol.ProtocolConstants
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

class VelaService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var overlayController: TopEdgeOverlayController
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var networkReconnectJob: Job? = null
    private val app: VelaApp get() = application as VelaApp

    private fun scheduleNetworkReconnect(reason: String) {
        networkReconnectJob?.cancel()
        networkReconnectJob = serviceScope.launch(Dispatchers.IO) {
            delay(350L)
            Log.i(TAG, "Instant network-change reconnect ($reason)")
            runCatching { app.handleNetworkChangeReconnect() }
        }
    }

    private fun registerNetworkChangeCallback() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                scheduleNetworkReconnect("onAvailable")
            }

            override fun onLost(network: Network) {
                scheduleNetworkReconnect("onLost")
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                scheduleNetworkReconnect("onLinkPropertiesChanged")
            }
        }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        runCatching {
            cm.registerNetworkCallback(request, cb)
            connectivityManager = cm
            networkCallback = cb
        }.onFailure { err ->
            Log.w(TAG, "Failed registering ConnectivityManager.NetworkCallback: ${err.message}")
        }
    }

    override fun onCreate() {
        super.onCreate()
        createMinimalSilentChannel()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                buildMinimalNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, buildMinimalNotification())
        }

        overlayController = TopEdgeOverlayController(app, serviceScope)
        overlayController.start()
        app.httpReceiver.start()
        app.discoveryManager.start()
        app.wsClient.start()
        app.clipboardSync.start()
        app.bleProximity.startOrRefresh()
        if (app.config.wifiDirectEnabled) {
            app.wifiDirectManager.setEnabled(true)
        }
        registerNetworkChangeCallback()
        serviceScope.launch(Dispatchers.IO) {
            delay(500L)
            while (isActive) {
                runCatching { app.pollPairedReachabilityOnce() }
                delay(8_000L)
            }
        }
        Log.i(TAG, "VelaService started (UDP :${ProtocolConstants.DISCOVERY_UDP_PORT} + HTTP :${app.config.httpPort})")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        overlayController.refreshOverlayPermission()
        when (intent?.action) {
            ACTION_RECONNECT -> {
                app.discoveryManager.scanNow()
                app.wsClient.reconnectNow()
                app.bleProximity.startOrRefresh()
                serviceScope.launch(Dispatchers.IO) {
                    runCatching { app.pollPairedReachabilityOnce() }
                }
            }
            ACTION_SIMULATE_INCOMING -> runSimulateIncomingDemo()
            ACTION_SIMULATE_INCOMING_BATCH -> runSimulateIncomingBatchDemo(
                stage = intent.getStringExtra(EXTRA_DEMO_STAGE)?.trim()?.lowercase(java.util.Locale.US)?.ifBlank { null },
            )
            ACTION_SIMULATE_OUTGOING_BATCH -> runSimulateOutgoingBatchDemo(
                stage = intent.getStringExtra(EXTRA_DEMO_STAGE)?.trim()?.lowercase(java.util.Locale.US)?.ifBlank { null },
            )
            ACTION_BEAM_FILE -> {
                val path = intent.getStringExtra(EXTRA_FILE_PATH)
                val targetId = intent.getStringExtra(EXTRA_TARGET_ID)
                if (!path.isNullOrBlank()) {
                    val file = File(path)
                    val target = (targetId?.let { app.repository.findDevice(it) }?.takeIf { it.paired })
                        ?: app.repository.resolveActiveTarget()
                    if (file.exists() && target != null) {
                        Log.i(TAG, "Intent ACTION_BEAM_FILE: ${file.name} -> ${target.deviceId}")
                        app.beamFile(file, target)
                    } else {
                        Log.w(TAG, "ACTION_BEAM_FILE missing file ($path) or paired target ($targetId)")
                    }
                }
            }
            ACTION_BEAM_CLIPBOARD -> {
                val text = intent.getStringExtra(EXTRA_TEXT)
                val targetId = intent.getStringExtra(EXTRA_TARGET_ID)
                val target = (targetId?.let { app.repository.findDevice(it) }?.takeIf { it.paired })
                    ?: app.repository.resolveActiveTarget()
                if (!text.isNullOrBlank() && target != null) {
                    app.beamClipboard(text, target)
                }
            }
        }
        return START_STICKY
    }

    private fun runSimulateIncomingDemo() {
        serviceScope.launch {
            val id = "preview-${UUID.randomUUID()}"
            val peerName = app.repository.resolveActiveTarget()?.name ?: "Paired Device"
            app.repository.showIncomingPrepare(
                IncomingBeamState(
                    transferId = id,
                    fromId = "preview-peer",
                    fromName = peerName,
                    kind = "image",
                    filename = "IMG_2026_Celestial.png",
                    mime = "image/png",
                    sizeBytes = 3_420_000L,
                    sentBytes = 940_000L,
                    pct = 27,
                    savedFolder = "Download/Vela/Images",
                    via = ProtocolConstants.VIA_DIRECT_LAN,
                )
            )
            for (p in listOf(58, 86, 100)) {
                delay(280L)
                app.repository.updateIncomingProgress(id, (3_420_000L * p) / 100, 3_420_000L, p)
            }
            app.repository.completeIncoming(
                transferId = id,
                filename = "IMG_2026_Celestial.png",
                savedPath = "${VelaConfig.DEFAULT_DROP_DIR}/Images/IMG_2026_Celestial.png",
                savedFolder = "Download/Vela/Images",
                autoOpened = false,
                via = ProtocolConstants.VIA_DIRECT_LAN,
                ok = true,
                fromId = "preview-peer",
                fromName = peerName,
                kind = "image",
                sizeBytes = 3_420_000L,
            )
        }
    }

    private fun makeDemoThumbBase64(topColor: Int, botColor: Int): String {
        val bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, 96f, 96f, topColor, botColor, Shader.TileMode.CLAMP)
        }
        c.drawRect(0f, 0f, 96f, 96f, p)
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 70, baos)
        bmp.recycle()
        return Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    }

    private fun runSimulateIncomingBatchDemo(stage: String? = null) {
        serviceScope.launch {
            val batchId = "preview-batch-${UUID.randomUUID()}"
            val peerName = app.repository.resolveActiveTarget()?.name ?: "Workstation PC"
            val demoSpecs = listOf(
                Triple("IMG_2026_Aurora.jpg", "image/jpeg", 4_800_000L),
                Triple("IMG_2026_Sunset.png", "image/png", 5_400_000L),
                Triple("Q4_Product_Deck.pdf", "application/pdf", 3_200_000L),
                Triple("Clip_4K_Sample.mp4", "video/mp4", 9_600_000L),
                Triple("Design_Assets.zip", "application/zip", 6_100_000L),
                Triple("Release_Notes.md", "text/markdown", 1_200_000L),
            )
            val thumbColors = listOf(
                0xFF38BDF8.toInt() to 0xFF6366F1.toInt(),
                0xFFF472B6.toInt() to 0xFF818CF8.toInt(),
                null,
                0xFF34D399.toInt() to 0xFF0284C7.toInt(),
                null,
                null,
            )
            val items = demoSpecs.mapIndexed { idx, (name, mime, sz) ->
                val colors = thumbColors[idx]
                BatchAnnounceItem(
                    index = idx,
                    transferId = "$batchId-$idx",
                    filename = name,
                    mime = mime,
                    kind = if (mime.startsWith("image/") || mime.startsWith("video/")) "image" else "file",
                    sizeBytes = sz,
                    thumbBase64 = colors?.let { makeDemoThumbBase64(it.first, it.second) },
                )
            }
            val totalBytes = items.sumOf { it.sizeBytes }
            app.repository.startIncomingBatch(
                BatchAnnouncePayload(
                    batchId = batchId,
                    fromId = "preview-peer",
                    fromName = peerName,
                    totalFiles = items.size,
                    totalBytes = totalBytes,
                    items = items,
                ),
                via = ProtocolConstants.VIA_DIRECT_LAN,
            )
            if (stage == "minimized") {
                delay(180L)
                app.repository.markIncomingBatchItemPeeling(
                    batchId = batchId,
                    index = 0,
                    transferId = items[0].transferId,
                    savedPath = "${VelaConfig.DEFAULT_DROP_DIR}/Images/${items[0].filename}",
                    saveDir = "${VelaConfig.DEFAULT_DROP_DIR}/Images",
                    savedFolder = "Download/Vela/Images",
                    writtenBytes = items[0].sizeBytes,
                    ok = true,
                )
                app.repository.finalizeIncomingBatchItemPeel(batchId, 0, items[0].transferId)
                app.repository.updateIncomingBatchItemProgress(
                    batchId = batchId,
                    index = 1,
                    transferId = items[1].transferId,
                    receivedBytes = (items[1].sizeBytes * 68) / 100L,
                    itemTotalBytes = items[1].sizeBytes,
                )
                overlayController.requestMinimizeIncomingNow()
                delay(4_200L)
                if (app.repository.activeIncomingBatch.value?.batchId == batchId) {
                    app.repository.dismissIncomingBatch(batchId)
                }
                return@launch
            }
            delay(500L)
            for (item in items) {
                if (app.repository.activeIncomingBatch.value?.batchId != batchId) return@launch
                for (step in listOf(28, 64, 92)) {
                    delay(320L)
                    if (app.repository.activeIncomingBatch.value?.batchId != batchId) return@launch
                    app.repository.updateIncomingBatchItemProgress(
                        batchId = batchId,
                        index = item.index,
                        transferId = item.transferId,
                        receivedBytes = (item.sizeBytes * step) / 100L,
                        itemTotalBytes = item.sizeBytes,
                    )
                }
                delay(200L)
                val folder = if (item.mime.startsWith("image/")) "${VelaConfig.DEFAULT_DROP_DIR}/Images" else app.config.dropDirPath
                app.repository.markIncomingBatchItemPeeling(
                    batchId = batchId,
                    index = item.index,
                    transferId = item.transferId,
                    savedPath = "$folder/${item.filename}",
                    saveDir = folder,
                    savedFolder = "Download/Vela",
                    writtenBytes = item.sizeBytes,
                    ok = true,
                )
                delay(180L)
                app.repository.finalizeIncomingBatchItemPeel(batchId, item.index, item.transferId)
            }
        }
    }

    private fun runSimulateOutgoingBatchDemo(stage: String? = null) {
        serviceScope.launch {
            val batchId = "preview-out-${UUID.randomUUID()}"
            val targetName = app.repository.resolveActiveTarget()?.name ?: "Workstation PC"
            val totalFiles = 8
            val totalBytes = 60L * 1024L * 1024L
            val started = System.currentTimeMillis()
            val names = listOf(
                "IMG_4021.jpg",
                "IMG_4022.jpg",
                "Project_Deck.pdf",
                "Footage_01.mp4",
                "Render_Final.png",
                "Audio_Mix.wav",
                "Bundle.zip",
                "Summary.txt",
            )
            overlayController.setOutgoingDemoStage(if (stage == "minimized") null else stage)
            if (stage == "minimized") {
                app.repository.setOutgoingBatch(
                    OutgoingBatchState(
                        batchId = batchId,
                        targetDeviceId = "preview-peer",
                        targetName = targetName,
                        totalFiles = totalFiles,
                        currentIndex = 3,
                        completedFiles = 3,
                        currentFilename = names[3],
                        sentBytes = (totalBytes * 48L) / 100L,
                        totalBytes = totalBytes,
                        pct = 48,
                        throughputMbps = 26.2,
                        completed = false,
                        ok = true,
                        startedAt = started,
                        updatedAt = System.currentTimeMillis(),
                    )
                )
                overlayController.requestMinimizeOutgoingNow()
                delay(4_200L)
                if (app.repository.activeOutgoingBatch.value?.batchId == batchId) {
                    app.repository.setOutgoingBatch(null)
                }
                return@launch
            }
            if (stage == "sent" || stage == "beat1" || stage == "beat2" || stage == "swallow" || stage == "beat3") {
                app.repository.setOutgoingBatch(
                    OutgoingBatchState(
                        batchId = batchId,
                        targetDeviceId = "preview-peer",
                        targetName = targetName,
                        totalFiles = totalFiles,
                        currentIndex = totalFiles - 1,
                        completedFiles = totalFiles,
                        currentFilename = names.last(),
                        sentBytes = totalBytes,
                        totalBytes = totalBytes,
                        pct = 100,
                        throughputMbps = 28.4,
                        completed = true,
                        ok = true,
                        startedAt = started,
                        updatedAt = System.currentTimeMillis(),
                    )
                )
                // Overlay drives its own deterministic Beat 1 -> Beat 2 -> Beat 3 -> onFinishExit()
                return@launch
            }
            for (step in 1..12) {
                val cur = app.repository.activeOutgoingBatch.value
                if (step > 1 && (cur == null || cur.batchId != batchId || cur.cancelled)) return@launch
                val pct = (step * 100) / 12
                val sent = (totalBytes * pct) / 100L
                val idx = ((step * totalFiles) / 12).coerceIn(0, totalFiles - 1)
                app.repository.setOutgoingBatch(
                    OutgoingBatchState(
                        batchId = batchId,
                        targetDeviceId = "preview-peer",
                        targetName = targetName,
                        totalFiles = totalFiles,
                        currentIndex = idx,
                        completedFiles = idx,
                        currentFilename = names[idx],
                        sentBytes = sent,
                        totalBytes = totalBytes,
                        pct = pct.coerceAtMost(99),
                        throughputMbps = 24.5,
                        startedAt = started,
                        updatedAt = System.currentTimeMillis(),
                    )
                )
                delay(240L)
            }
            val cur = app.repository.activeOutgoingBatch.value
            if (cur != null && cur.batchId == batchId && !cur.cancelled) {
                app.repository.setOutgoingBatch(
                    cur.copy(
                        currentIndex = totalFiles - 1,
                        completedFiles = totalFiles,
                        sentBytes = totalBytes,
                        pct = 100,
                        completed = true,
                        ok = true,
                        updatedAt = System.currentTimeMillis(),
                    )
                )
                // Safety fallback only (OutgoingBatchPortalOverlay finishes 1.0s Sent hold + 880ms 3-beat swallow at ~1.9s)
                delay(4_200L)
                if (app.repository.activeOutgoingBatch.value?.batchId == batchId) {
                    app.repository.setOutgoingBatch(null)
                }
            }
        }
    }

    override fun onDestroy() {
        networkReconnectJob?.cancel()
        networkReconnectJob = null
        networkCallback?.let { cb ->
            runCatching { connectivityManager?.unregisterNetworkCallback(cb) }
        }
        networkCallback = null
        connectivityManager = null
        app.bleProximity.stop()
        app.wifiDirectManager.stop()
        app.clipboardSync.stop()
        overlayController.stop()
        app.discoveryManager.stop()
        app.httpReceiver.stop()
        app.wsClient.stop()
        app.releaseSfxIfInitialized()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createMinimalSilentChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(
            CHANNEL_ID,
            "Vela Background Service",
            NotificationManager.IMPORTANCE_MIN,
        ).apply {
            description = "Silent background service"
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
            lockscreenVisibility = Notification.VISIBILITY_SECRET
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildMinimalNotification(): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val syncClipIntent = PendingIntent.getActivity(
            this,
            2,
            Intent(this, ClipboardTrampolineActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION,
            ),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_qs_vela)
            .setContentTitle("Vela")
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setContentIntent(openAppIntent)
            .addAction(R.drawable.ic_qs_vela, "Sync Clipboard", syncClipIntent)
            .build()
    }

    companion object {
        private const val TAG = "VelaService"
        private const val CHANNEL_ID = "vela_silent_v2"
        private const val NOTIFICATION_ID = 3103

        const val ACTION_START = "com.veladrop.app.ACTION_START"
        const val ACTION_RECONNECT = "com.veladrop.app.ACTION_RECONNECT"
        const val ACTION_SIMULATE_INCOMING = "com.veladrop.app.ACTION_SIMULATE_INCOMING"
        const val ACTION_SIMULATE_INCOMING_BATCH = "com.veladrop.app.ACTION_SIMULATE_INCOMING_BATCH"
        const val ACTION_SIMULATE_OUTGOING_BATCH = "com.veladrop.app.ACTION_SIMULATE_OUTGOING_BATCH"
        const val EXTRA_DEMO_STAGE = "stage"
        const val ACTION_BEAM_FILE = "com.veladrop.app.ACTION_BEAM_FILE"
        const val ACTION_BEAM_CLIPBOARD = "com.veladrop.app.ACTION_BEAM_CLIPBOARD"
        const val EXTRA_FILE_PATH = "path"
        const val EXTRA_TARGET_ID = "targetId"
        const val EXTRA_TEXT = "text"

        fun start(context: Context, action: String = ACTION_START) {
            val intent = Intent(context, VelaService::class.java).setAction(action)
            runCatching { context.startForegroundService(intent) }
        }
    }
}
