package com.veladrop.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.OrientationEventListener
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.Flip
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.veladrop.app.net.ContinuityWebcamStreamer
import com.veladrop.app.net.WebcamStreamConfig
import com.veladrop.app.net.WebcamStreamStats
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.ui.theme.VelaTheme
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicInteger

/**
 * Continuity Live Virtual Webcam 1080p60 Activity (Milestone 10.2b).
 * Strictly Cool Slate-Obsidian monochrome viewfinder with minimal controls.
 * Tears down Camera2, MediaCodec, and TLS socket cleanly on stop -> 0 MB idle.
 */
class ContinuityWebcamActivity : ComponentActivity() {
    private val app: VelaApp get() = application as VelaApp

    private var targetId: String = ""
    private var targetName: String = "PC"
    private var sessionId: String = ""
    private var streamPort: Int = 0
    private var sessionToken: String = ""
    private var reqWidth: Int = 1280
    private var reqHeight: Int = 720
    private var reqFps: Int = 30
    private var reqBitrateKbps: Int = 4000
    private var reqFacing: String = "back"

    private var streamer: ContinuityWebcamStreamer? = null
    @Volatile private var activeTexture: SurfaceTexture? = null
    @Volatile private var previewTextureView: TextureView? = null
    private val previewViewWidth = AtomicInteger(0)
    private val previewViewHeight = AtomicInteger(0)
    private val cachedDisplayRotation = AtomicInteger(Surface.ROTATION_0)
    private val cachedPhysicalRotation = AtomicInteger(Surface.ROTATION_0)
    private var displayManager: DisplayManager? = null
    private var displayListener: DisplayManager.DisplayListener? = null
    private var orientationListener: OrientationEventListener? = null

    private var statusText by mutableStateOf("Connecting...")
    private var errorText by mutableStateOf<String?>(null)
    private var liveStats by mutableStateOf<WebcamStreamStats?>(null)
    private var notifiedPcStop = false

    private val cameraPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            beginSession()
        } else {
            errorText = "Camera permission is required for Live Webcam"
            statusText = "Permission denied"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        refreshCachedDisplayRotation()
        cachedPhysicalRotation.set(cachedDisplayRotation.get())
        registerOrientationTrackers()
        activeInstance = WeakReference(this)
        parseIntentExtras(intent)

        setContent {
            VelaTheme {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xFF0B0D11)),
                ) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            TextureView(ctx).apply {
                                previewTextureView = this
                                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                                        activeTexture = st
                                        previewViewWidth.set(w)
                                        previewViewHeight.set(h)
                                        applyPreviewTransform()
                                        streamer?.attachPreviewTexture(st)
                                    }

                                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                                        previewViewWidth.set(w)
                                        previewViewHeight.set(h)
                                        applyPreviewTransform()
                                    }

                                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                        activeTexture = null
                                        streamer?.attachPreviewTexture(null)
                                        return true
                                    }

                                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                                }
                            }
                        },
                    )

                    // Top monochrome status bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xCC0F1218))
                            .border(1.dp, Color(0x29E2E8F0), RoundedCornerShape(14.dp))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (liveStats?.streaming == true) Color(0xFFF1F5F9)
                                        else Color(0xFF64748B),
                                    ),
                            )
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = "Vela Webcam · $targetName",
                                    color = Color(0xFFF1F5F9),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                val sub = liveStats?.let { s ->
                                    val hint = s.statusHint?.takeIf { it.isNotBlank() }
                                    if (hint != null) {
                                        "$hint · ${s.width}x${s.height}"
                                    } else {
                                        "${s.width}x${s.height} · ${s.fps} fps · ${if (s.facing == "front") "Front" else "Back"}"
                                    }
                                } ?: statusText
                                Text(
                                    text = sub,
                                    color = Color(0xFF94A3B8),
                                    fontSize = 11.sp,
                                )
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val mirrorOn = liveStats?.mirrorH == true
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (mirrorOn) Color(0xFFF1F5F9) else Color(0x1AE2E8F0))
                                    .clickable { streamer?.toggleMirror() }
                                    .padding(horizontal = 7.dp, vertical = 5.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Flip,
                                    contentDescription = "Flip horizontal",
                                    tint = if (mirrorOn) Color(0xFF0B0D11) else Color(0xFFE2E8F0),
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            val is1080 = (liveStats?.height ?: reqHeight) >= 1080
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0x1AE2E8F0))
                                    .clickable {
                                        if (is1080) {
                                            reqWidth = 1280
                                            reqHeight = 720
                                            reqFps = 30
                                            streamer?.setQuality(1280, 720, 30)
                                        } else {
                                            reqWidth = 1920
                                            reqHeight = 1080
                                            reqFps = 30
                                            streamer?.setQuality(1920, 1080, 30)
                                        }
                                    }
                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = if (is1080) "1080p" else "720p",
                                    color = Color(0xFFE2E8F0),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(Color(0x22FFFFFF))
                                    .clickable { stopAndFinish() },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Close",
                                    tint = Color(0xFFF1F5F9),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }

                    // Center status/error overlay while connecting or on failure
                    if (liveStats?.streaming != true) {
                        Column(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(horizontal = 24.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color(0xD90F1218))
                                .border(1.dp, Color(0x29E2E8F0), RoundedCornerShape(16.dp))
                                .padding(horizontal = 24.dp, vertical = 18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            if (errorText == null) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(26.dp),
                                    strokeWidth = 2.dp,
                                    color = Color(0xFFF1F5F9),
                                )
                                Spacer(Modifier.height(10.dp))
                            }
                            Text(
                                text = errorText ?: statusText,
                                color = Color(0xFFF1F5F9),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            if (errorText != null) {
                                Spacer(Modifier.height(12.dp))
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color(0x26E2E8F0))
                                        .clickable {
                                            errorText = null
                                            statusText = "Reconnecting..."
                                            ensurePermissionAndStart()
                                        }
                                        .padding(horizontal = 16.dp, vertical = 8.dp),
                                ) {
                                    Text(
                                        text = "Retry",
                                        color = Color(0xFFF1F5F9),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                    }

                    // Bottom monochrome control dock
                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 14.dp, vertical = 20.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color(0xD90F1218))
                            .border(1.dp, Color(0x29E2E8F0), RoundedCornerShape(20.dp))
                            .padding(horizontal = 10.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0x1AE2E8F0))
                                .clickable { streamer?.switchCamera() }
                                .padding(horizontal = 11.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Cameraswitch,
                                contentDescription = "Switch camera",
                                tint = Color(0xFFF1F5F9),
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(5.dp))
                            Text("Flip", color = Color(0xFFF1F5F9), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        }

                        val canTorch = liveStats?.torchAvailable == true
                        val torchOn = liveStats?.torchOn == true
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    when {
                                        torchOn -> Color(0xFFF1F5F9)
                                        canTorch -> Color(0x1AE2E8F0)
                                        else -> Color(0x0DE2E8F0)
                                    },
                                )
                                .clickable(enabled = canTorch) { streamer?.toggleTorch() }
                                .padding(horizontal = 11.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = if (torchOn) Icons.Rounded.FlashOn else Icons.Rounded.FlashOff,
                                contentDescription = "Toggle torch",
                                tint = when {
                                    torchOn -> Color(0xFF0B0D11)
                                    canTorch -> Color(0xFFF1F5F9)
                                    else -> Color(0xFF64748B)
                                },
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = "Torch",
                                color = when {
                                    torchOn -> Color(0xFF0B0D11)
                                    canTorch -> Color(0xFFF1F5F9)
                                    else -> Color(0xFF64748B)
                                },
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }

                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0x1AE2E8F0))
                                .clickable { streamer?.rotate90() }
                                .padding(horizontal = 11.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.RotateRight,
                                contentDescription = "Rotate",
                                tint = Color(0xFFF1F5F9),
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(5.dp))
                            Text("Rotate", color = Color(0xFFF1F5F9), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        }

                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFFF1F5F9))
                                .clickable { stopAndFinish() }
                                .padding(horizontal = 13.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Stop,
                                contentDescription = "Stop webcam",
                                tint = Color(0xFF0B0D11),
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(5.dp))
                            Text("Stop", color = Color(0xFF0B0D11), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }

        window.decorView.post {
            if (!isFinishing && !isDestroyed) {
                ensurePermissionAndStart()
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        refreshCachedDisplayRotation()
        cachedPhysicalRotation.set(cachedDisplayRotation.get())
        previewTextureView?.post { applyPreviewTransform() }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshCachedDisplayRotation()
        cachedPhysicalRotation.set(cachedDisplayRotation.get())
        previewTextureView?.post { applyPreviewTransform() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val action = intent.getStringExtra(EXTRA_ACTION).orEmpty()
        when (action) {
            "stop" -> stopAndFinish(notifyPc = false)
            "switch" -> streamer?.switchCamera()
            "rotate" -> streamer?.rotate90()
        }
    }

    private fun parseIntentExtras(src: Intent) {
        targetId = src.getStringExtra(EXTRA_TARGET_ID).orEmpty()
        targetName = src.getStringExtra(EXTRA_TARGET_NAME).orEmpty().ifBlank { "PC" }
        sessionId = src.getStringExtra(EXTRA_SESSION_ID).orEmpty()
        streamPort = src.getIntExtra(EXTRA_STREAM_PORT, 0)
        sessionToken = src.getStringExtra(EXTRA_SESSION_TOKEN).orEmpty()
        reqWidth = src.getIntExtra(EXTRA_WIDTH, 1280).coerceIn(640, 1920)
        reqHeight = src.getIntExtra(EXTRA_HEIGHT, 720).coerceIn(360, 1080)
        reqFps = src.getIntExtra(EXTRA_FPS, 30).coerceIn(15, 30)
        reqBitrateKbps = src.getIntExtra(EXTRA_BITRATE_KBPS, 4000).coerceIn(1500, 14_000)
        reqFacing = src.getStringExtra(EXTRA_FACING).orEmpty().ifBlank { "back" }
    }

    private fun applyPreviewTransform() {
        val tv = previewTextureView ?: return
        val vw = previewViewWidth.get().takeIf { it > 0 } ?: tv.width
        val vh = previewViewHeight.get().takeIf { it > 0 } ?: tv.height
        if (vw <= 0 || vh <= 0) return

        refreshCachedDisplayRotation()
        val stats = liveStats
        val pw = stats?.previewWidth?.takeIf { it > 0 } ?: reqWidth.coerceAtMost(1280)
        val ph = stats?.previewHeight?.takeIf { it > 0 } ?: reqHeight.coerceAtMost(720)
        val facing = stats?.facing ?: reqFacing
        val isFront = facing == "front"
        val sensorOri = stats?.sensorOrientation ?: if (isFront) 270 else 90
        val displayRot = cachedDisplayRotation.get()

        val params = computePreviewTransformParams(
            viewWidth = vw,
            viewHeight = vh,
            previewWidth = pw,
            previewHeight = ph,
            sensorOrientation = sensorOri,
            displayRotation = displayRot,
            isFront = isFront,
        ) ?: return

        val viewRect = RectF(0f, 0f, vw.toFloat(), vh.toFloat())
        val cx = viewRect.centerX()
        val cy = viewRect.centerY()
        val bufferRect = RectF(0f, 0f, params.naturalWidth, params.naturalHeight)
        bufferRect.offset(cx - bufferRect.centerX(), cy - bufferRect.centerY())

        val matrix = Matrix()
        matrix.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL)
        if (params.rotationDegrees != 0f) {
            matrix.postRotate(params.rotationDegrees, cx, cy)
        }
        matrix.postScale(params.uniformScale, params.uniformScale, cx, cy)
        if (params.mirrorHorizontal) {
            matrix.postScale(-1f, 1f, cx, cy)
        }
        tv.setTransform(matrix)
    }

    @Suppress("DEPRECATION")
    private fun refreshCachedDisplayRotation() {
        val rot = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display?.rotation ?: windowManager.defaultDisplay?.rotation ?: Surface.ROTATION_0
            } else {
                windowManager.defaultDisplay?.rotation ?: Surface.ROTATION_0
            }
        }.getOrDefault(Surface.ROTATION_0)
        cachedDisplayRotation.set(rot)
    }

    private fun registerOrientationTrackers() {
        val dm = runCatching { getSystemService(Context.DISPLAY_SERVICE) as DisplayManager }.getOrNull()
        if (dm != null) {
            val dl = object : DisplayManager.DisplayListener {
                override fun onDisplayAdded(displayId: Int) = Unit
                override fun onDisplayRemoved(displayId: Int) = Unit
                override fun onDisplayChanged(displayId: Int) {
                    refreshCachedDisplayRotation()
                    cachedPhysicalRotation.set(cachedDisplayRotation.get())
                    previewTextureView?.post { applyPreviewTransform() }
                }
            }
            runCatching { dm.registerDisplayListener(dl, Handler(Looper.getMainLooper())) }
            displayManager = dm
            displayListener = dl
        }

        val ol = object : OrientationEventListener(this) {
            override fun onOrientationChanged(orientation: Int) {
                val mapped = mapSensorDegreesToSurfaceRotation(orientation) ?: return
                cachedPhysicalRotation.set(mapped)
            }
        }
        if (ol.canDetectOrientation()) {
            ol.enable()
            orientationListener = ol
        }
    }

    private fun unregisterOrientationTrackers() {
        displayListener?.let { dl ->
            runCatching { displayManager?.unregisterDisplayListener(dl) }
        }
        displayListener = null
        displayManager = null
        orientationListener?.let { ol ->
            runCatching { ol.disable() }
        }
        orientationListener = null
    }

    private fun ensurePermissionAndStart() {
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            beginSession()
        } else {
            statusText = "Requesting camera permission..."
            runCatching {
                cameraPermLauncher.launch(Manifest.permission.CAMERA)
            }.onFailure { err ->
                errorText = "Unable to request camera permission: ${err.message}"
            }
        }
    }

    private fun resolveTargetDevice(): DeviceRecord? {
        val devices = app.repository.devices.value
        return devices.firstOrNull { it.deviceId == targetId }
            ?: devices.firstOrNull { it.paired && it.kind.equals("pc", ignoreCase = true) && it.online }
            ?: devices.firstOrNull { it.paired && it.kind.equals("pc", ignoreCase = true) }
    }

    private fun beginSession() {
        val errHandler = CoroutineExceptionHandler { _, throwable ->
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    errorText = throwable.message ?: throwable.javaClass.simpleName
                }
            }
        }
        lifecycleScope.launch(errHandler) {
            try {
                val target = resolveTargetDevice()
                if (target == null) {
                    errorText = "No paired PC found"
                    return@launch
                }
                targetId = target.deviceId
                targetName = target.name

                // If launched from Android Home without a pre-allocated PC streamPort, negotiate with PC first
                if (streamPort <= 0 || sessionToken.isBlank()) {
                    statusText = "Starting Vela Camera on ${target.name}..."
                    val res = withContext(Dispatchers.IO) {
                        app.continuityClient.startWebcamSession(
                            target = target,
                            facing = reqFacing,
                            width = reqWidth,
                            height = reqHeight,
                            fps = reqFps,
                        )
                    }
                    val resp = res.getOrElse { err ->
                        errorText = err.message ?: "PC virtual camera unavailable"
                        return@launch
                    }
                    sessionId = resp.sessionId
                    streamPort = resp.streamPort
                    sessionToken = resp.sessionToken
                    reqWidth = resp.width
                    reqHeight = resp.height
                    reqFps = resp.fps
                    reqBitrateKbps = resp.bitrateKbps
                    reqFacing = resp.facing
                }

                val paired = app.repository.getPairedPeer(target.deviceId)
                val certFp = paired?.certFingerprint.orEmpty()
                if (certFp.isBlank()) {
                    errorText = "TLS certificate fingerprint missing for ${target.name}"
                    return@launch
                }

                val hostCandidates = buildList {
                    target.lanIp?.takeIf { it.isNotBlank() }?.let { add(it) }
                    paired?.lanIp?.takeIf { it.isNotBlank() }?.let { add(it) }
                    target.tailscaleIp?.takeIf { it.isNotBlank() }?.let { add(it) }
                    paired?.tailscaleIp?.takeIf { it.isNotBlank() }?.let { add(it) }
                }.distinct()
                if (hostCandidates.isEmpty()) {
                    errorText = "PC IP address unavailable"
                    return@launch
                }

                statusText = "Connecting TLS camera stream..."
                val s = ContinuityWebcamStreamer(
                    context = applicationContext,
                    cfg = WebcamStreamConfig(
                        hostCandidates = hostCandidates,
                        streamPort = streamPort,
                        sessionToken = sessionToken,
                        certFingerprint = certFp,
                        width = reqWidth,
                        height = reqHeight,
                        fps = reqFps,
                        bitrateKbps = reqBitrateKbps,
                        initialFacing = reqFacing,
                    ),
                    displayRotationProvider = { cachedPhysicalRotation.get() },
                    onStats = { stats ->
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                val prev = liveStats
                                liveStats = stats
                                if (prev == null ||
                                    prev.facing != stats.facing ||
                                    prev.previewWidth != stats.previewWidth ||
                                    prev.previewHeight != stats.previewHeight ||
                                    prev.sensorOrientation != stats.sensorOrientation
                                ) {
                                    applyPreviewTransform()
                                }
                            }
                        }
                    },
                    onStopped = { err ->
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            if (err != null) {
                                errorText = err
                                liveStats = null
                            } else {
                                finish()
                            }
                        }
                    },
                )
                activeTexture?.let { s.attachPreviewTexture(it) }
                streamer = s
                s.start()
            } catch (e: Throwable) {
                errorText = e.message ?: e.javaClass.simpleName
            }
        }
    }

    fun handleRemoteAction(action: String) {
        runOnUiThread {
            when (action) {
                "stop" -> stopAndFinish(notifyPc = false)
                "switch" -> streamer?.switchCamera()
                "rotate" -> streamer?.rotate90()
            }
        }
    }

    private fun stopAndFinish(notifyPc: Boolean = true) {
        val target = if (notifyPc && !notifiedPcStop) resolveTargetDevice() else null
        if (notifyPc) notifiedPcStop = true
        val activeStreamer = streamer
        streamer = null
        if (activeStreamer != null) {
            app.appScope.launch(Dispatchers.IO) {
                runCatching { activeStreamer.stop(null) }
            }
        }
        if (target != null) {
            val sid = sessionId
            app.appScope.launch(Dispatchers.IO) {
                runCatching { app.continuityClient.stopWebcamSession(target, sid) }
            }
        }
        finish()
    }

    override fun onDestroy() {
        unregisterOrientationTrackers()
        val target = if (!notifiedPcStop) resolveTargetDevice() else null
        notifiedPcStop = true
        val activeStreamer = streamer
        streamer = null
        activeTexture = null
        if (activeStreamer != null) {
            app.appScope.launch(Dispatchers.IO) {
                runCatching { activeStreamer.stop(null) }
            }
        }
        if (target != null && sessionId.isNotBlank()) {
            val sid = sessionId
            app.appScope.launch(Dispatchers.IO) {
                runCatching { app.continuityClient.stopWebcamSession(target, sid) }
            }
        }
        if (activeInstance.get() === this) {
            activeInstance = WeakReference(null)
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_TARGET_ID = "extra_target_id"
        const val EXTRA_TARGET_NAME = "extra_target_name"
        const val EXTRA_SESSION_ID = "extra_session_id"
        const val EXTRA_ACTION = "extra_action"
        const val EXTRA_STREAM_PORT = "extra_stream_port"
        const val EXTRA_SESSION_TOKEN = "extra_session_token"
        const val EXTRA_WIDTH = "extra_width"
        const val EXTRA_HEIGHT = "extra_height"
        const val EXTRA_FPS = "extra_fps"
        const val EXTRA_BITRATE_KBPS = "extra_bitrate_kbps"
        const val EXTRA_FACING = "extra_facing"

        @Volatile
        private var activeInstance: WeakReference<ContinuityWebcamActivity> = WeakReference(null)

        fun active(): ContinuityWebcamActivity? = activeInstance.get()

        data class PreviewTransformParams(
            val naturalWidth: Float,
            val naturalHeight: Float,
            val rotationDegrees: Float,
            val uniformScale: Float,
            val mirrorHorizontal: Boolean,
        )

        fun computePreviewTransformParams(
            viewWidth: Int,
            viewHeight: Int,
            previewWidth: Int,
            previewHeight: Int,
            sensorOrientation: Int,
            displayRotation: Int,
            isFront: Boolean,
        ): PreviewTransformParams? {
            if (viewWidth <= 0 || viewHeight <= 0 || previewWidth <= 0 || previewHeight <= 0) {
                return null
            }
            val sensorSwapsAxes = ((sensorOrientation % 180) + 180) % 180 == 90
            val naturalW = if (sensorSwapsAxes) previewHeight.toFloat() else previewWidth.toFloat()
            val naturalH = if (sensorSwapsAxes) previewWidth.toFloat() else previewHeight.toFloat()

            val rotationDeg = when (displayRotation) {
                Surface.ROTATION_90 -> -90f
                Surface.ROTATION_180 -> 180f
                Surface.ROTATION_270 -> 90f
                else -> 0f
            }
            val isLandscape = displayRotation == Surface.ROTATION_90 || displayRotation == Surface.ROTATION_270
            val rotatedW = if (isLandscape) naturalH else naturalW
            val rotatedH = if (isLandscape) naturalW else naturalH
            val uniformScale = maxOf(viewWidth.toFloat() / rotatedW, viewHeight.toFloat() / rotatedH)

            return PreviewTransformParams(
                naturalWidth = naturalW,
                naturalHeight = naturalH,
                rotationDegrees = rotationDeg,
                uniformScale = uniformScale,
                // Camera2 SurfaceTexture already mirrors front camera natively via HAL transform.
                mirrorHorizontal = false,
            )
        }

        fun mapSensorDegreesToSurfaceRotation(orientationDeg: Int): Int? {
            if (orientationDeg == OrientationEventListener.ORIENTATION_UNKNOWN || orientationDeg < 0) {
                return null
            }
            val norm = ((orientationDeg % 360) + 360) % 360
            return when {
                norm <= 30 || norm >= 330 -> Surface.ROTATION_0
                norm in 60..120 -> Surface.ROTATION_270
                norm in 150..210 -> Surface.ROTATION_180
                norm in 240..300 -> Surface.ROTATION_90
                else -> null
            }
        }

        fun createIntent(
            context: Context,
            targetId: String,
            targetName: String = "PC",
            sessionId: String = "",
            action: String = "start",
            streamPort: Int = 0,
            sessionToken: String = "",
            width: Int = 1280,
            height: Int = 720,
            fps: Int = 30,
            bitrateKbps: Int = 4000,
            facing: String = "back",
        ): Intent = Intent(context, ContinuityWebcamActivity::class.java).apply {
            val flags = if (context is android.app.Activity) {
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            } else {
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            addFlags(flags)
            putExtra(EXTRA_TARGET_ID, targetId)
            putExtra(EXTRA_TARGET_NAME, targetName)
            putExtra(EXTRA_SESSION_ID, sessionId)
            putExtra(EXTRA_ACTION, action)
            putExtra(EXTRA_STREAM_PORT, streamPort)
            putExtra(EXTRA_SESSION_TOKEN, sessionToken)
            putExtra(EXTRA_WIDTH, width)
            putExtra(EXTRA_HEIGHT, height)
            putExtra(EXTRA_FPS, fps)
            putExtra(EXTRA_BITRATE_KBPS, bitrateKbps)
            putExtra(EXTRA_FACING, facing)
        }
    }
}
