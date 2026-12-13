package com.veladrop.app

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Backspace
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mouse
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.ZoomOutMap
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import com.veladrop.app.net.RemoteDesktopClient
import com.veladrop.app.net.RemoteDesktopStats
import com.veladrop.app.net.RemoteDesktopStreamConfig
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.ui.theme.VelaTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

private enum class RemoteControlMode {
    TRACKPAD,
    DIRECT_TOUCH,
}

private enum class AuthGateState {
    PENDING,
    NO_LOCKSCREEN_CONFIRM,
    AUTHENTICATED,
    DENIED,
}

/**
 * Vela Remote Desktop Viewer & Full PC Control Activity (Milestone 11).
 * - Mandatory Biometric / Device PIN gate before opening full PC control.
 * - Hardware MediaCodec H.264 decode directly to SurfaceView (aspect-ratio preserving,
 *   pinch-to-zoom & pan, rotation safe).
 * - Trackpad Mode (default) + Direct Touch Mode + collapsible monochrome dock + keyboard shortcuts.
 * - 0 MB idle: tears down MediaCodec, Surface, and TLS socket cleanly on finish.
 */
class RemoteDesktopActivity : ComponentActivity() {
    private val app: VelaApp get() = application as VelaApp

    private var targetId: String = ""
    private var targetName: String = "PC"
    private var sessionId: String = ""
    private var remoteClient: RemoteDesktopClient? = null
    private var notifiedPcStop = false
    private var activeSurface: android.view.Surface? = null

    private var authGate by mutableStateOf(AuthGateState.PENDING)
    private var statusText by mutableStateOf("Authenticate to connect")
    private var errorText by mutableStateOf<String?>(null)
    private var stats by mutableStateOf<RemoteDesktopStats?>(null)

    private var controlMode by mutableStateOf(RemoteControlMode.TRACKPAD)
    private var dockExpanded by mutableStateOf(true)
    private var keyboardOpen by mutableStateOf(false)
    private var typedText by mutableStateOf("")
    private var stickyMods by mutableStateOf(0)

    private var zoomScale by mutableFloatStateOf(1f)
    private var panX by mutableFloatStateOf(0f)
    private var panY by mutableFloatStateOf(0f)
    private var viewportSize by mutableStateOf(IntSize(1, 1))

    @Suppress("DEPRECATION")
    private val credentialFallbackLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { res ->
        if (res.resultCode == RESULT_OK) {
            onAuthSucceeded()
        } else {
            authGate = AuthGateState.DENIED
            errorText = "Device authentication cancelled"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        targetId = intent.getStringExtra(EXTRA_TARGET_ID).orEmpty()
        targetName = intent.getStringExtra(EXTRA_TARGET_NAME).orEmpty().ifBlank { "PC" }

        setContent {
            VelaTheme {
                BackHandler { disconnectAndFinish() }
                RemoteDesktopRoot()
            }
        }

        triggerBiometricGate()
    }

    override fun onDestroy() {
        stopSessionInternal(notifyPc = true)
        super.onDestroy()
    }

    private fun triggerBiometricGate() {
        authGate = AuthGateState.PENDING
        errorText = null
        statusText = "Waiting for biometric or device PIN..."

        val kg = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (kg == null || !kg.isDeviceSecure) {
            // Safe explicit confirmation fallback if device has no lock screen configured.
            authGate = AuthGateState.NO_LOCKSCREEN_CONFIRM
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val prompt = BiometricPrompt.Builder(this)
                    .setTitle("Vela Remote Desktop")
                    .setSubtitle("Unlock full remote control of $targetName")
                    .setAllowedAuthenticators(
                        BiometricManager.Authenticators.BIOMETRIC_WEAK or
                            BiometricManager.Authenticators.DEVICE_CREDENTIAL,
                    )
                    .build()
                prompt.authenticate(
                    CancellationSignal(),
                    mainExecutor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                            onAuthSucceeded()
                        }

                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                            if (errorCode == BiometricPrompt.BIOMETRIC_ERROR_NO_BIOMETRICS ||
                                errorCode == BiometricPrompt.BIOMETRIC_ERROR_HW_NOT_PRESENT ||
                                errorCode == BiometricPrompt.BIOMETRIC_ERROR_HW_UNAVAILABLE
                            ) {
                                launchKeyguardFallback(kg)
                            } else {
                                authGate = AuthGateState.DENIED
                                errorText = errString?.toString() ?: "Authentication failed"
                            }
                        }
                    },
                )
                return
            } catch (_: Throwable) {
                launchKeyguardFallback(kg)
                return
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                @Suppress("DEPRECATION")
                val prompt = BiometricPrompt.Builder(this)
                    .setTitle("Vela Remote Desktop")
                    .setSubtitle("Unlock full remote control of $targetName")
                    .setDeviceCredentialAllowed(true)
                    .build()
                prompt.authenticate(
                    CancellationSignal(),
                    mainExecutor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                            onAuthSucceeded()
                        }

                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                            launchKeyguardFallback(kg)
                        }
                    },
                )
                return
            } catch (_: Throwable) {
                launchKeyguardFallback(kg)
                return
            }
        }

        launchKeyguardFallback(kg)
    }

    @Suppress("DEPRECATION")
    private fun launchKeyguardFallback(kg: KeyguardManager) {
        val intent = runCatching {
            kg.createConfirmDeviceCredentialIntent(
                "Vela Remote Desktop",
                "Confirm PIN or pattern to control $targetName",
            )
        }.getOrNull()
        if (intent != null) {
            credentialFallbackLauncher.launch(intent)
        } else {
            authGate = AuthGateState.NO_LOCKSCREEN_CONFIRM
        }
    }

    private fun onAuthSucceeded() {
        authGate = AuthGateState.AUTHENTICATED
        errorText = null
        beginRemoteSession()
    }

    private fun resolveTargetDevice(): DeviceRecord? {
        val devices = app.repository.devices.value
        return devices.firstOrNull { it.deviceId == targetId }
            ?: devices.firstOrNull { it.paired && it.kind.equals("pc", ignoreCase = true) && it.online }
            ?: devices.firstOrNull { it.paired && it.kind.equals("pc", ignoreCase = true) }
    }

    private fun beginRemoteSession() {
        statusText = "Negotiating encrypted session..."
        errorText = null
        notifiedPcStop = false

        lifecycleScope.launch {
            val target = resolveTargetDevice()
            if (target == null) {
                errorText = "Target PC not found or not paired"
                statusText = "Unavailable"
                return@launch
            }
            val paired = app.repository.getPairedPeer(target.deviceId)
            val certFp = paired?.certFingerprint?.takeIf { it.isNotBlank() }
                ?: target.certFingerprint.takeIf { it.isNotBlank() }
            if (certFp == null) {
                errorText = "Missing pinned TLS certificate for ${target.name}"
                statusText = "Security error"
                return@launch
            }

            val startRes = withContext(Dispatchers.IO) {
                app.continuityClient.startRemoteDesktop(target = target, quality = "auto")
            }
            val info = startRes.getOrElse { err ->
                errorText = err.message ?: "Failed to start Remote Desktop on PC"
                statusText = "Connection failed"
                return@launch
            }
            sessionId = info.sessionId

            // Order LAN first, automatic fallback to Tailscale (or Tailscale first if negotiated via TS).
            val lanIps = listOfNotNull(
                target.lanIp.takeIf { it.isNotBlank() && !it.startsWith("100.") },
                paired?.lanIp?.takeIf { it.isNotBlank() && !it.startsWith("100.") },
            )
            val tsIps = listOfNotNull(
                target.tailscaleIp.takeIf { it.isNotBlank() },
                paired?.tailscaleIp?.takeIf { it.isNotBlank() },
            )
            val hostCandidates = if (info.route == "tailscale") {
                (tsIps + lanIps).distinct()
            } else {
                (lanIps + tsIps).distinct()
            }

            if (hostCandidates.isEmpty()) {
                errorText = "No reachable LAN or Tailscale IP for ${target.name}"
                statusText = "Unreachable"
                return@launch
            }

            statusText = "Connecting TLS 1.3 video stream..."
            val client = RemoteDesktopClient(
                cfg = RemoteDesktopStreamConfig(
                    hostCandidates = hostCandidates,
                    streamPort = info.streamPort,
                    sessionToken = info.sessionToken,
                    certFingerprint = certFp,
                    initialWidth = info.width,
                    initialHeight = info.height,
                    initialFps = info.fps,
                    initialMonitorIndex = info.monitorIndex,
                    monitorCount = info.monitors.size.coerceAtLeast(1),
                    route = info.route,
                    initialQuality = info.quality,
                ),
                onStats = { st ->
                    runOnUiThread {
                        stats = st
                        if (st.connected) {
                            statusText = "Connected"
                            errorText = null
                        }
                    }
                },
                onStopped = { err ->
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            if (!err.isNullOrBlank()) {
                                errorText = err
                                statusText = "Disconnected"
                            } else {
                                finish()
                            }
                        }
                    }
                },
            )
            remoteClient = client
            activeSurface?.let { client.attachSurface(it) }
            client.start()
        }
    }

    private fun stopSessionInternal(notifyPc: Boolean) {
        val c = remoteClient
        remoteClient = null
        c?.stop(sendCtrlStop = true)

        if (notifyPc && !notifiedPcStop && sessionId.isNotBlank()) {
            notifiedPcStop = true
            val sid = sessionId
            val target = resolveTargetDevice()
            if (target != null) {
                app.appScope.launch(Dispatchers.IO) {
                    runCatching {
                        app.continuityClient.stopRemoteDesktop(target, sid)
                    }
                }
            }
        }
    }

    private fun disconnectAndFinish() {
        stopSessionInternal(notifyPc = true)
        finish()
    }

    private fun mapTouchToNormalized(x: Float, y: Float, size: IntSize): Pair<Int, Int> {
        val w = size.width.coerceAtLeast(1).toFloat()
        val h = size.height.coerceAtLeast(1).toFloat()
        val cx = w * 0.5f
        val cy = h * 0.5f
        val unpannedX = (x - cx - panX) / zoomScale + cx
        val unpannedY = (y - cy - panY) / zoomScale + cy
        val nx = ((unpannedX / w).coerceIn(0f, 1f) * 65535f).roundToInt()
        val ny = ((unpannedY / h).coerceIn(0f, 1f) * 65535f).roundToInt()
        return nx to ny
    }

    private fun clampPan(newPanX: Float, newPanY: Float, scale: Float, size: IntSize): Pair<Float, Float> {
        if (scale <= 1.01f) return 0f to 0f
        val maxX = size.width * (scale - 1f) * 0.5f
        val maxY = size.height * (scale - 1f) * 0.5f
        return newPanX.coerceIn(-maxX, maxX) to newPanY.coerceIn(-maxY, maxY)
    }

    private fun cycleQuality() {
        val cur = stats?.quality ?: "auto"
        val next = when (cur) {
            "auto" -> "high"
            "high" -> "saver"
            else -> "auto"
        }
        remoteClient?.setQuality(next)
    }

    private fun cycleMonitor() {
        val count = (stats?.monitorCount ?: 1).coerceAtLeast(1)
        if (count <= 1) return
        val cur = stats?.monitorIndex ?: 0
        remoteClient?.switchMonitor((cur + 1) % count)
    }

    private fun submitTypedText() {
        val txt = typedText
        if (txt.isEmpty()) return
        remoteClient?.sendText(txt)
        typedText = ""
    }

    private fun sendShortcutKey(key: String, extraMods: Int = 0) {
        val combinedMods = stickyMods or extraMods
        remoteClient?.sendKey(key = key, mods = combinedMods)
        stickyMods = 0
    }

    private fun toggleStickyMod(modBit: Int) {
        stickyMods = stickyMods xor modBit
    }

    @Composable
    private fun RemoteDesktopRoot() {
        val bg = Color(0xFF0B0D11)
        val surfaceCard = Color(0xE612161E)
        val borderStroke = Color(0x2ED6DDE8)
        val textPrimary = Color(0xFFF1F5FB)
        val textSecondary = Color(0xFF94A3B8)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(bg),
        ) {
            if (authGate != AuthGateState.AUTHENTICATED) {
                AuthGateOverlay(
                    cardBg = surfaceCard,
                    border = borderStroke,
                    textPrimary = textPrimary,
                    textSecondary = textSecondary,
                )
                return@Box
            }

            val vidW = (stats?.width ?: 16).coerceAtLeast(16)
            val vidH = (stats?.height ?: 9).coerceAtLeast(9)
            val aspect = vidW.toFloat() / vidH.toFloat()

            // Aspect-ratio-preserving SurfaceView with pinch-to-zoom, pan, Trackpad & Direct Touch gestures.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(bg),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .aspectRatio(aspect, matchHeightConstraintsFirst = false)
                        .onSizeChanged { viewportSize = it }
                        .graphicsLayer(
                            scaleX = zoomScale,
                            scaleY = zoomScale,
                            translationX = panX,
                            translationY = panY,
                        )
                        .pointerInput(controlMode) {
                            var lastTapTimeMs = 0L
                            var isDraggingButton = false
                            var dragStartTimeMs = 0L
                            var totalTravel = 0f
                            var maxPointers = 0
                            var longPressTriggered = false
                            var lastCentroidX = 0f
                            var lastCentroidY = 0f
                            var lastSpan = 0f
                            var remX = 0f
                            var remY = 0f
                            var remScrollX = 0f
                            var remScrollY = 0f

                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val active = event.changes.filter { it.pressed }
                                    val count = active.size

                                    when (event.type) {
                                        PointerEventType.Press -> {
                                            if (count == 1) {
                                                val p = active[0].position
                                                val now = System.currentTimeMillis()
                                                dragStartTimeMs = now
                                                totalTravel = 0f
                                                maxPointers = 1
                                                longPressTriggered = false
                                                lastCentroidX = p.x
                                                lastCentroidY = p.y
                                                remX = 0f
                                                remY = 0f

                                                if (controlMode == RemoteControlMode.TRACKPAD) {
                                                    if (now - lastTapTimeMs < 280L) {
                                                        isDraggingButton = true
                                                        remoteClient?.sendButton(
                                                            RemoteDesktopClient.BTN_LEFT,
                                                            RemoteDesktopClient.BTN_ACT_DOWN,
                                                        )
                                                    }
                                                } else {
                                                    val (nx, ny) = mapTouchToNormalized(p.x, p.y, viewportSize)
                                                    remoteClient?.sendMoveAbs(nx, ny)
                                                }
                                            } else if (count >= 2) {
                                                maxPointers = maxOf(maxPointers, count)
                                                if (isDraggingButton) {
                                                    isDraggingButton = false
                                                    remoteClient?.sendButton(
                                                        RemoteDesktopClient.BTN_LEFT,
                                                        RemoteDesktopClient.BTN_ACT_UP,
                                                    )
                                                }
                                                val p0 = active[0].position
                                                val p1 = active[1].position
                                                lastCentroidX = (p0.x + p1.x) * 0.5f
                                                lastCentroidY = (p0.y + p1.y) * 0.5f
                                                lastSpan = hypot(p1.x - p0.x, p1.y - p0.y).coerceAtLeast(1f)
                                                remScrollX = 0f
                                                remScrollY = 0f
                                            }
                                        }

                                        PointerEventType.Move -> {
                                            if (count == 1 && maxPointers == 1) {
                                                val p = active[0].position
                                                val dx = p.x - lastCentroidX
                                                val dy = p.y - lastCentroidY
                                                lastCentroidX = p.x
                                                lastCentroidY = p.y
                                                totalTravel += hypot(dx, dy)

                                                if (controlMode == RemoteControlMode.TRACKPAD) {
                                                    val speed = hypot(dx, dy)
                                                    val gain = if (speed > 12f) 1.85f else 1.25f
                                                    remX += dx * gain
                                                    remY += dy * gain
                                                    val ix = remX.roundToInt()
                                                    val iy = remY.roundToInt()
                                                    if (ix != 0 || iy != 0) {
                                                        remX -= ix
                                                        remY -= iy
                                                        remoteClient?.sendMoveRel(ix, iy)
                                                    }
                                                } else {
                                                    val elapsed = System.currentTimeMillis() - dragStartTimeMs
                                                    if (!isDraggingButton && !longPressTriggered && totalTravel < 14f && elapsed >= 450L) {
                                                        longPressTriggered = true
                                                        val (nx, ny) = mapTouchToNormalized(p.x, p.y, viewportSize)
                                                        remoteClient?.sendMoveAbs(nx, ny)
                                                        remoteClient?.sendButton(
                                                            RemoteDesktopClient.BTN_RIGHT,
                                                            RemoteDesktopClient.BTN_ACT_TAP,
                                                        )
                                                    } else if (!longPressTriggered) {
                                                        if (!isDraggingButton && totalTravel > 14f) {
                                                            isDraggingButton = true
                                                            remoteClient?.sendButton(
                                                                RemoteDesktopClient.BTN_LEFT,
                                                                RemoteDesktopClient.BTN_ACT_DOWN,
                                                            )
                                                        }
                                                        val (nx, ny) = mapTouchToNormalized(p.x, p.y, viewportSize)
                                                        remoteClient?.sendMoveAbs(nx, ny)
                                                    }
                                                }
                                            } else if (count >= 2) {
                                                val p0 = active[0].position
                                                val p1 = active[1].position
                                                val cx = (p0.x + p1.x) * 0.5f
                                                val cy = (p0.y + p1.y) * 0.5f
                                                val span = hypot(p1.x - p0.x, p1.y - p0.y).coerceAtLeast(1f)
                                                val dx = cx - lastCentroidX
                                                val dy = cy - lastCentroidY
                                                val spanRatio = span / lastSpan.coerceAtLeast(1f)
                                                totalTravel += hypot(dx, dy) + abs(span - lastSpan)

                                                val isPinching = abs(spanRatio - 1f) > 0.03f
                                                if (isPinching || zoomScale > 1.05f) {
                                                    val nextScale = (zoomScale * spanRatio).coerceIn(1f, 4f)
                                                    val (clampedX, clampedY) = clampPan(
                                                        panX + dx,
                                                        panY + dy,
                                                        nextScale,
                                                        viewportSize,
                                                    )
                                                    zoomScale = nextScale
                                                    panX = clampedX
                                                    panY = clampedY
                                                } else if (controlMode == RemoteControlMode.TRACKPAD) {
                                                    remScrollX += dx * 2.2f
                                                    remScrollY += dy * 3.0f
                                                    val sx = remScrollX.roundToInt()
                                                    val sy = remScrollY.roundToInt()
                                                    if (sx != 0 || sy != 0) {
                                                        remScrollX -= sx
                                                        remScrollY -= sy
                                                        remoteClient?.sendScroll(sx, sy)
                                                    }
                                                }

                                                lastCentroidX = cx
                                                lastCentroidY = cy
                                                lastSpan = span
                                            }
                                            event.changes.forEach { it.consume() }
                                        }

                                        PointerEventType.Release -> {
                                            if (count == 0) {
                                                val elapsed = System.currentTimeMillis() - dragStartTimeMs
                                                if (isDraggingButton) {
                                                    isDraggingButton = false
                                                    remoteClient?.sendButton(
                                                        RemoteDesktopClient.BTN_LEFT,
                                                        RemoteDesktopClient.BTN_ACT_UP,
                                                    )
                                                } else if (!longPressTriggered && totalTravel < 18f && elapsed < 360L) {
                                                    if (maxPointers >= 2) {
                                                        remoteClient?.sendButton(
                                                            RemoteDesktopClient.BTN_RIGHT,
                                                            RemoteDesktopClient.BTN_ACT_TAP,
                                                        )
                                                    } else {
                                                        lastTapTimeMs = System.currentTimeMillis()
                                                        remoteClient?.sendButton(
                                                            RemoteDesktopClient.BTN_LEFT,
                                                            RemoteDesktopClient.BTN_ACT_TAP,
                                                        )
                                                    }
                                                }
                                                maxPointers = 0
                                            }
                                        }
                                    }
                                }
                            }
                        },
                ) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            SurfaceView(ctx).apply {
                                holder.addCallback(object : SurfaceHolder.Callback {
                                    override fun surfaceCreated(holder: SurfaceHolder) {
                                        activeSurface = holder.surface
                                        remoteClient?.attachSurface(holder.surface)
                                    }

                                    override fun surfaceChanged(
                                        holder: SurfaceHolder,
                                        format: Int,
                                        width: Int,
                                        height: Int,
                                    ) {
                                        activeSurface = holder.surface
                                        remoteClient?.attachSurface(holder.surface)
                                    }

                                    override fun surfaceDestroyed(holder: SurfaceHolder) {
                                        activeSurface = null
                                        remoteClient?.attachSurface(null)
                                    }
                                })
                            }
                        },
                    )
                }
            }

            // Loading or error banner
            if (stats?.connected != true || errorText != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(surfaceCard)
                        .border(1.dp, borderStroke, RoundedCornerShape(18.dp))
                        .padding(horizontal = 20.dp, vertical = 18.dp),
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (errorText == null) {
                            CircularProgressIndicator(
                                color = textPrimary,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                        Text(
                            text = errorText ?: statusText,
                            color = textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            textAlign = TextAlign.Center,
                        )
                        if (errorText != null) {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                MonochromePillButton(
                                    label = "Retry",
                                    highlighted = true,
                                    onClick = { beginRemoteSession() },
                                )
                                MonochromePillButton(
                                    label = "Close",
                                    highlighted = false,
                                    onClick = { disconnectAndFinish() },
                                )
                            }
                        }
                    }
                }
            }

            // Collapsible Floating Monochrome Control Dock (top-center)
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(surfaceCard)
                        .border(1.dp, borderStroke, RoundedCornerShape(999.dp))
                        .clickable { dockExpanded = !dockExpanded }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(if (stats?.connected == true) Color(0xFFE2E8F0) else Color(0xFF64748B)),
                    )
                    Text(
                        text = targetName,
                        color = textPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    stats?.let { st ->
                        val routeLabel = if (st.route == "tailscale") "TS" else "LAN"
                        Text(
                            text = "$routeLabel · ${st.decodedFps.takeIf { it > 0 } ?: st.fps}fps",
                            color = textSecondary,
                            fontSize = 11.sp,
                        )
                    }
                    Icon(
                        imageVector = if (dockExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = "Toggle Dock",
                        tint = textSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                }

                if (dockExpanded) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(surfaceCard)
                            .border(1.dp, borderStroke, RoundedCornerShape(16.dp))
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DockActionChip(
                            icon = if (controlMode == RemoteControlMode.TRACKPAD) Icons.Rounded.Mouse else Icons.Rounded.TouchApp,
                            label = if (controlMode == RemoteControlMode.TRACKPAD) "Trackpad" else "Touch",
                            active = controlMode == RemoteControlMode.DIRECT_TOUCH,
                            onClick = {
                                controlMode = if (controlMode == RemoteControlMode.TRACKPAD) {
                                    RemoteControlMode.DIRECT_TOUCH
                                } else {
                                    RemoteControlMode.TRACKPAD
                                }
                            },
                        )
                        DockActionChip(
                            icon = Icons.Rounded.Keyboard,
                            label = "Keys",
                            active = keyboardOpen,
                            onClick = { keyboardOpen = !keyboardOpen },
                        )
                        if ((stats?.monitorCount ?: 1) > 1) {
                            DockActionChip(
                                icon = Icons.Rounded.DesktopWindows,
                                label = "M${(stats?.monitorIndex ?: 0) + 1}/${stats?.monitorCount ?: 1}",
                                active = false,
                                onClick = { cycleMonitor() },
                            )
                        }
                        DockActionChip(
                            icon = Icons.Rounded.Tune,
                            label = (stats?.quality ?: "auto").replaceFirstChar { it.uppercase() },
                            active = false,
                            onClick = { cycleQuality() },
                        )
                        DockActionChip(
                            icon = if (stats?.privacyOn == true) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            label = "Privacy",
                            active = stats?.privacyOn == true,
                            onClick = { remoteClient?.setPrivacy(!(stats?.privacyOn ?: false)) },
                        )
                        if (zoomScale > 1.05f) {
                            DockActionChip(
                                icon = Icons.Rounded.ZoomOutMap,
                                label = "1x",
                                active = true,
                                onClick = {
                                    zoomScale = 1f
                                    panX = 0f
                                    panY = 0f
                                },
                            )
                        }
                        DockActionChip(
                            icon = Icons.Rounded.PowerSettingsNew,
                            label = "Disconnect",
                            active = false,
                            emphasized = true,
                            onClick = { disconnectAndFinish() },
                        )
                    }
                }
            }

            // Keyboard & Shortcut Bar (bottom overlay, IME-safe, scrollable)
            if (keyboardOpen) {
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .imePadding()
                        .background(Color(0xF010141B))
                        .border(0.8.dp, borderStroke)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // Scrollable modifier + shortcut strip
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        KeyShortcutChip(
                            label = "Ctrl",
                            active = (stickyMods and RemoteDesktopClient.MOD_CTRL) != 0,
                            onClick = { toggleStickyMod(RemoteDesktopClient.MOD_CTRL) },
                        )
                        KeyShortcutChip(
                            label = "Alt",
                            active = (stickyMods and RemoteDesktopClient.MOD_ALT) != 0,
                            onClick = { toggleStickyMod(RemoteDesktopClient.MOD_ALT) },
                        )
                        KeyShortcutChip(
                            label = "Win",
                            active = (stickyMods and RemoteDesktopClient.MOD_WIN) != 0,
                            onClick = { toggleStickyMod(RemoteDesktopClient.MOD_WIN) },
                        )
                        KeyShortcutChip(label = "Esc", onClick = { sendShortcutKey("esc") })
                        KeyShortcutChip(label = "Tab", onClick = { sendShortcutKey("tab") })
                        KeyShortcutChip(label = "Del", onClick = { sendShortcutKey("del") })
                        KeyShortcutChip(
                            label = "Alt+Tab",
                            onClick = { sendShortcutKey("tab", RemoteDesktopClient.MOD_ALT) },
                        )
                        KeyShortcutChip(
                            label = "Ctrl+C",
                            onClick = { sendShortcutKey("c", RemoteDesktopClient.MOD_CTRL) },
                        )
                        KeyShortcutChip(
                            label = "Ctrl+V",
                            onClick = { sendShortcutKey("v", RemoteDesktopClient.MOD_CTRL) },
                        )
                        KeyShortcutChip(
                            label = "Ctrl+Z",
                            onClick = { sendShortcutKey("z", RemoteDesktopClient.MOD_CTRL) },
                        )
                        KeyShortcutChip(
                            label = "Win+D",
                            onClick = { sendShortcutKey("d", RemoteDesktopClient.MOD_WIN) },
                        )
                    }

                    // Unicode text input row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFF1A202B))
                                .border(0.8.dp, borderStroke, RoundedCornerShape(10.dp))
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                        ) {
                            if (typedText.isEmpty()) {
                                Text(
                                    text = "Type text to send to $targetName...",
                                    color = textSecondary,
                                    fontSize = 13.sp,
                                )
                            }
                            BasicTextField(
                                value = typedText,
                                onValueChange = { typedText = it },
                                singleLine = true,
                                textStyle = TextStyle(color = textPrimary, fontSize = 13.sp),
                                cursorBrush = SolidColor(textPrimary),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                keyboardActions = KeyboardActions(onSend = { submitTypedText() }),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        SmallIconAction(
                            icon = Icons.Rounded.Backspace,
                            desc = "Backspace",
                            onClick = { sendShortcutKey("backspace") },
                        )
                        SmallIconAction(
                            icon = Icons.Rounded.Send,
                            desc = "Send",
                            onClick = {
                                if (typedText.isNotEmpty()) submitTypedText() else sendShortcutKey("enter")
                            },
                        )
                        SmallIconAction(
                            icon = Icons.Rounded.Close,
                            desc = "Hide keyboard",
                            onClick = { keyboardOpen = false },
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun AuthGateOverlay(
        cardBg: Color,
        border: Color,
        textPrimary: Color,
        textSecondary: Color,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(cardBg)
                    .border(1.dp, border, RoundedCornerShape(22.dp))
                    .padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF1A202B))
                        .border(1.dp, border, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (authGate == AuthGateState.NO_LOCKSCREEN_CONFIRM) {
                            Icons.Rounded.Lock
                        } else {
                            Icons.Rounded.Fingerprint
                        },
                        contentDescription = null,
                        tint = textPrimary,
                        modifier = Modifier.size(24.dp),
                    )
                }
                Text(
                    text = "Vela Remote Desktop",
                    color = textPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = when (authGate) {
                        AuthGateState.NO_LOCKSCREEN_CONFIRM ->
                            "No screen lock is configured on this phone. Confirm you want full mouse and keyboard control of $targetName."
                        AuthGateState.DENIED ->
                            errorText ?: "Authentication required before connecting to $targetName."
                        else ->
                            "Biometric or device PIN verification required for $targetName."
                    },
                    color = textSecondary,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(4.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MonochromePillButton(
                        label = "Cancel",
                        highlighted = false,
                        onClick = { finish() },
                    )
                    if (authGate == AuthGateState.NO_LOCKSCREEN_CONFIRM) {
                        MonochromePillButton(
                            label = "Authorize",
                            highlighted = true,
                            onClick = { onAuthSucceeded() },
                        )
                    } else if (authGate == AuthGateState.DENIED) {
                        MonochromePillButton(
                            label = "Unlock",
                            highlighted = true,
                            onClick = { triggerBiometricGate() },
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun DockActionChip(
        icon: ImageVector,
        label: String,
        active: Boolean,
        emphasized: Boolean = false,
        onClick: () -> Unit,
    ) {
        val bg = when {
            emphasized -> Color(0xFFE2E8F0)
            active -> Color(0xFF283142)
            else -> Color(0xFF171C26)
        }
        val fg = if (emphasized) Color(0xFF0B0D11) else Color(0xFFE2E8F0)
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(bg)
                .border(0.8.dp, Color(0x29D6DDE8), RoundedCornerShape(10.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(imageVector = icon, contentDescription = label, tint = fg, modifier = Modifier.size(14.dp))
            Text(text = label, color = fg, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        }
    }

    @Composable
    private fun KeyShortcutChip(
        label: String,
        active: Boolean = false,
        onClick: () -> Unit,
    ) {
        val bg = if (active) Color(0xFFE2E8F0) else Color(0xFF1B212D)
        val fg = if (active) Color(0xFF0B0D11) else Color(0xFFE2E8F0)
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(bg)
                .border(0.8.dp, Color(0x28D6DDE8), RoundedCornerShape(8.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Text(text = label, color = fg, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        }
    }

    @Composable
    private fun SmallIconAction(
        icon: ImageVector,
        desc: String,
        onClick: () -> Unit,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF1B212D))
                .border(0.8.dp, Color(0x28D6DDE8), RoundedCornerShape(10.dp))
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(imageVector = icon, contentDescription = desc, tint = Color(0xFFE2E8F0), modifier = Modifier.size(17.dp))
        }
    }

    @Composable
    private fun MonochromePillButton(
        label: String,
        highlighted: Boolean,
        onClick: () -> Unit,
    ) {
        val bg = if (highlighted) Color(0xFFE2E8F0) else Color(0xFF1B212D)
        val fg = if (highlighted) Color(0xFF0B0D11) else Color(0xFFE2E8F0)
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(bg)
                .border(0.8.dp, Color(0x2ED6DDE8), RoundedCornerShape(999.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 18.dp, vertical = 9.dp),
        ) {
            Text(text = label, color = fg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }

    companion object {
        private const val EXTRA_TARGET_ID = "extra_target_id"
        private const val EXTRA_TARGET_NAME = "extra_target_name"

        fun createIntent(
            context: Context,
            targetId: String,
            targetName: String,
        ): Intent = Intent(context, RemoteDesktopActivity::class.java).apply {
            putExtra(EXTRA_TARGET_ID, targetId)
            putExtra(EXTRA_TARGET_NAME, targetName)
        }
    }
}
