package com.veladrop.app

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.SurfaceTexture
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mouse
import androidx.compose.material.icons.rounded.NearMe
import androidx.compose.material.icons.rounded.NearMeDisabled
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.ZoomOutMap
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.veladrop.app.net.RemoteDesktopClient
import com.veladrop.app.net.RemoteDesktopStats
import com.veladrop.app.net.RemoteDesktopStreamConfig
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.ui.theme.VelaTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

private enum class RemoteControlMode {
    TRACKPAD,
    DIRECT_TOUCH,
}

private enum class RemoteDisplayMode {
    FIT,
    STRETCH,
    FILL,
}

private enum class TwoFingerGesture {
    UNDECIDED,
    PINCH_PAN,
    SCROLL,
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
 * - Hardware MediaCodec H.264 decode directly to TextureView for jitter-free pinch-to-zoom,
 *   pan, Fit/Full/Fill immersive fullscreen, and rock-solid Compose overlay compositing.
 * - Trackpad Mode (default) + Direct Touch Mode + collapsible monochrome dock + live keyboard.
 * - 0 MB idle: tears down MediaCodec, Surface, and TLS socket cleanly on finish.
 */
class RemoteDesktopActivity : ComponentActivity() {
    private val app: VelaApp get() = application as VelaApp

    private var targetId: String = ""
    private var targetName: String = "PC"
    private var sessionId: String = ""
    private var remoteClient: RemoteDesktopClient? = null
    private var notifiedPcStop = false
    private var activeSurface: Surface? = null

    private var authGate by mutableStateOf(AuthGateState.PENDING)
    private var statusText by mutableStateOf("Authenticate to connect")
    private var errorText by mutableStateOf<String?>(null)
    private var stats by mutableStateOf<RemoteDesktopStats?>(null)

    private var controlMode by mutableStateOf(RemoteControlMode.TRACKPAD)
    private var displayMode by mutableStateOf(RemoteDisplayMode.FIT)
    private var dockExpanded by mutableStateOf(false)
    private var pillOffsetX by mutableFloatStateOf(0f)
    private var pillOffsetY by mutableFloatStateOf(0f)
    private var keyboardOpen by mutableStateOf(false)
    private var liveInputValue by mutableStateOf(TextFieldValue(LIVE_SENTINEL, TextRange(1)))
    private var stickyMods by mutableStateOf(0)

    private var cursorNormX by mutableFloatStateOf(0.5f)
    private var cursorNormY by mutableFloatStateOf(0.5f)
    private var cursorVisible by mutableStateOf(false)
    // Trackpad defaults cursor overlay ON (visible pointer); Touch defaults OFF (tap-ring feedback).
    private var showCursorOverlay by mutableStateOf(true)
    private var tapRippleNormX by mutableFloatStateOf(-1f)
    private var tapRippleNormY by mutableFloatStateOf(-1f)
    private var tapRippleRightClick by mutableStateOf(false)
    private var tapRippleSeq by mutableIntStateOf(0)

    private var zoomScale by mutableFloatStateOf(1f)
    private var panX by mutableFloatStateOf(0f)
    private var panY by mutableFloatStateOf(0f)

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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        applyImmersiveFullscreen()

        targetId = intent.getStringExtra(EXTRA_TARGET_ID).orEmpty()
        targetName = intent.getStringExtra(EXTRA_TARGET_NAME).orEmpty().ifBlank { "PC" }

        setContent {
            VelaTheme {
                BackHandler {
                    if (keyboardOpen) {
                        keyboardOpen = false
                    } else {
                        disconnectAndFinish()
                    }
                }
                RemoteDesktopRoot()
            }
        }

        triggerBiometricGate()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !keyboardOpen) {
            applyImmersiveFullscreen()
        }
    }

    override fun onDestroy() {
        stopSessionInternal(notifyPc = true)
        releaseActiveSurface()
        super.onDestroy()
    }

    private fun applyImmersiveFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun releaseActiveSurface() {
        val prev = activeSurface
        activeSurface = null
        remoteClient?.attachSurface(null)
        runCatching { prev?.release() }
    }

    private fun triggerBiometricGate() {
        authGate = AuthGateState.PENDING
        errorText = null
        statusText = "Waiting for biometric or device PIN..."

        val kg = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (kg == null || !kg.isDeviceSecure) {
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
        applyImmersiveFullscreen()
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
                onCursor = { nx, ny, vis ->
                    runOnUiThread {
                        cursorNormX = nx
                        cursorNormY = ny
                        cursorVisible = vis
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

    private fun clampPan(
        newPanX: Float,
        newPanY: Float,
        scale: Float,
        containerW: Float,
        containerH: Float,
        vidBoxW: Float,
        vidBoxH: Float,
    ): Pair<Float, Float> {
        val allowFreePan = scale > 1.05f || displayMode == RemoteDisplayMode.FILL || keyboardOpen
        if (!allowFreePan) return 0f to 0f
        // Allow pulling any corner (including bottom taskbar) cleanly to the center/upper viewport.
        val maxX = max((vidBoxW * scale - containerW) * 0.5f, 0f) + containerW * 0.42f
        val maxY = max((vidBoxH * scale - containerH) * 0.5f, 0f) + containerH * 0.45f
        return newPanX.coerceIn(-maxX, maxX) to newPanY.coerceIn(-maxY, maxY)
    }

    private fun mapOuterTouchToNormalized(
        touchX: Float,
        touchY: Float,
        containerW: Float,
        containerH: Float,
        vidBoxW: Float,
        vidBoxH: Float,
    ): Pair<Int, Int> {
        val relX = (touchX - containerW * 0.5f - panX) / zoomScale + vidBoxW * 0.5f
        val relY = (touchY - containerH * 0.5f - panY) / zoomScale + vidBoxH * 0.5f
        val nx = ((relX / vidBoxW.coerceAtLeast(1f)).coerceIn(0f, 1f) * 65535f).roundToInt()
        val ny = ((relY / vidBoxH.coerceAtLeast(1f)).coerceIn(0f, 1f) * 65535f).roundToInt()
        return nx to ny
    }

    private fun cycleDisplayMode() {
        displayMode = when (displayMode) {
            RemoteDisplayMode.FIT -> RemoteDisplayMode.STRETCH
            RemoteDisplayMode.STRETCH -> RemoteDisplayMode.FILL
            RemoteDisplayMode.FILL -> RemoteDisplayMode.FIT
        }
        zoomScale = 1f
        panX = 0f
        panY = 0f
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

    private fun handleLiveKeyboardChange(newValue: TextFieldValue) {
        val text = newValue.text
        if (text.isEmpty()) {
            // Sentinel character was deleted -> Backspace on PC
            remoteClient?.sendKey("backspace", mods = stickyMods)
            stickyMods = 0
            liveInputValue = TextFieldValue(LIVE_SENTINEL, TextRange(1))
            return
        }
        if (text.startsWith(LIVE_SENTINEL)) {
            val added = text.substring(LIVE_SENTINEL.length)
            if (added.isNotEmpty()) {
                if (stickyMods != 0 && added.length == 1) {
                    val ch = added[0].lowercaseChar()
                    if (ch.isLetterOrDigit()) {
                        remoteClient?.sendKey(ch.toString(), mods = stickyMods)
                        stickyMods = 0
                    } else {
                        remoteClient?.sendText(added)
                    }
                } else {
                    remoteClient?.sendText(added)
                }
            }
            liveInputValue = TextFieldValue(LIVE_SENTINEL, TextRange(1))
        } else {
            // User pasted or replaced full text
            remoteClient?.sendText(text)
            liveInputValue = TextFieldValue(LIVE_SENTINEL, TextRange(1))
        }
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
        val bg = Color(0xFF090B0F)
        val surfaceCard = Color(0xEC11141B)
        val borderStroke = Color(0x2EE2E8F0)
        val textPrimary = Color(0xFFF1F5F9)
        val textSecondary = Color(0xFF94A3B8)
        val density = LocalDensity.current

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

            val vidW = (stats?.width ?: 1920).coerceAtLeast(320).toFloat()
            val vidH = (stats?.height ?: 1080).coerceAtLeast(240).toFloat()

            // Stationary outer viewport handles ALL pointer gestures in unscaled screen coordinates
            // so pinch-to-zoom & pan have ZERO coordinate feedback jitter!
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .background(bg)
                    .clipToBounds(),
                contentAlignment = Alignment.Center,
            ) {
                val containerW = constraints.maxWidth.coerceAtLeast(1).toFloat()
                val containerH = constraints.maxHeight.coerceAtLeast(1).toFloat()

                val (vidBoxW, vidBoxH) = when (displayMode) {
                    RemoteDisplayMode.FIT -> {
                        val s = min(containerW / vidW, containerH / vidH)
                        (vidW * s) to (vidH * s)
                    }
                    RemoteDisplayMode.FILL -> {
                        val s = max(containerW / vidW, containerH / vidH)
                        (vidW * s) to (vidH * s)
                    }
                    RemoteDisplayMode.STRETCH -> containerW to containerH
                }

                // Clamp pan automatically if screen rotates or displayMode changes.
                LaunchedEffect(containerW, containerH, vidBoxW, vidBoxH, displayMode) {
                    val (cx, cy) = clampPan(panX, panY, zoomScale, containerW, containerH, vidBoxW, vidBoxH)
                    panX = cx
                    panY = cy
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(controlMode, displayMode, containerW, containerH, vidBoxW, vidBoxH) {
                            val dpScale = this.density.coerceAtLeast(1f)
                            val tapSlopPx = 20f * dpScale
                            val twoFingerTapSlopPx = 26f * dpScale
                            val trackpadMoveDeadzonePx = 4f * dpScale
                            val dragThresholdPx = 10f * dpScale
                            val pinchSpanSlopPx = 22f * dpScale
                            val scrollMoveSlopPx = 10f * dpScale
                            val longPressMs = 420L
                            val tapMaxMs = 500L
                            val wheelStep = 120
                            // When cursor overlay is ON in Touch mode, hover cursor tip 36dp above
                            // the fingertip so the thumb never covers the pointer target.
                            fun aimY(rawY: Float): Float =
                                if (showCursorOverlay) (rawY - 36f * dpScale).coerceAtLeast(0f) else rawY

                            fun showTapRipple(nx: Int, ny: Int, isRight: Boolean) {
                                tapRippleNormX = nx / 65535f
                                tapRippleNormY = ny / 65535f
                                tapRippleRightClick = isRight
                                tapRippleSeq += 1
                            }

                            var lastTapTimeMs = 0L
                            var pendingDoubleTapDrag = false
                            var isDraggingButton = false
                            var isPanningOneFinger = false
                            var hasStartedTrackpadMove = false
                            var dragStartTimeMs = 0L
                            var pressStartX = 0f
                            var pressStartY = 0f
                            var maxDistFromStart = 0f
                            var twoFingerMaxDist = 0f
                            var maxPointers = 0
                            var longPressTriggered = false
                            var lastCentroidX = 0f
                            var lastCentroidY = 0f
                            var initialTwoCx = 0f
                            var initialTwoCy = 0f
                            var initialSpan = 1f
                            var lastSpan = 1f
                            var twoFingerMode = TwoFingerGesture.UNDECIDED
                            var remX = 0f
                            var remY = 0f
                            var remScrollX = 0f
                            var remScrollY = 0f

                            awaitPointerEventScope {
                                while (true) {
                                    // While 1 finger is held still in Touch mode, wake at longPressMs
                                    // so right-click fires cleanly without needing to wiggle the finger.
                                    val awaitLongPress = controlMode == RemoteControlMode.DIRECT_TOUCH &&
                                        maxPointers == 1 &&
                                        !isDraggingButton &&
                                        !isPanningOneFinger &&
                                        !pendingDoubleTapDrag &&
                                        !longPressTriggered &&
                                        maxDistFromStart < tapSlopPx &&
                                        dragStartTimeMs > 0L

                                    val event = if (awaitLongPress) {
                                        val remaining = (longPressMs - (System.currentTimeMillis() - dragStartTimeMs))
                                            .coerceAtLeast(1L)
                                        withTimeoutOrNull(remaining) { awaitPointerEvent() }
                                    } else {
                                        awaitPointerEvent()
                                    }

                                    if (event == null) {
                                        // Long-press timeout elapsed with finger still -> Right-click (Chrome RD Touch UX)
                                        if (awaitLongPress && !longPressTriggered) {
                                            longPressTriggered = true
                                            val (nx, ny) = mapOuterTouchToNormalized(
                                                pressStartX, aimY(pressStartY), containerW, containerH, vidBoxW, vidBoxH,
                                            )
                                            cursorNormX = nx / 65535f
                                            cursorNormY = ny / 65535f
                                            cursorVisible = true
                                            showTapRipple(nx, ny, isRight = true)
                                            remoteClient?.sendMoveAbs(nx, ny)
                                            remoteClient?.sendButton(
                                                RemoteDesktopClient.BTN_RIGHT,
                                                RemoteDesktopClient.BTN_ACT_TAP,
                                            )
                                        }
                                        continue
                                    }

                                    val active = event.changes.filter { it.pressed }
                                    val count = active.size

                                    when (event.type) {
                                        PointerEventType.Press -> {
                                            if (count == 1) {
                                                val p = active[0].position
                                                val now = System.currentTimeMillis()
                                                dragStartTimeMs = now
                                                pressStartX = p.x
                                                pressStartY = p.y
                                                maxDistFromStart = 0f
                                                twoFingerMaxDist = 0f
                                                maxPointers = 1
                                                longPressTriggered = false
                                                isPanningOneFinger = false
                                                hasStartedTrackpadMove = false
                                                pendingDoubleTapDrag = (now - lastTapTimeMs) < 300L
                                                twoFingerMode = TwoFingerGesture.UNDECIDED
                                                lastCentroidX = p.x
                                                lastCentroidY = p.y
                                                remX = 0f
                                                remY = 0f
                                            } else if (count >= 2) {
                                                maxPointers = maxOf(maxPointers, count)
                                                pendingDoubleTapDrag = false
                                                isPanningOneFinger = false
                                                if (isDraggingButton) {
                                                    isDraggingButton = false
                                                    remoteClient?.sendButton(
                                                        RemoteDesktopClient.BTN_LEFT,
                                                        RemoteDesktopClient.BTN_ACT_UP,
                                                    )
                                                }
                                                val p0 = active[0].position
                                                val p1 = active[1].position
                                                val cx = (p0.x + p1.x) * 0.5f
                                                val cy = (p0.y + p1.y) * 0.5f
                                                val span = hypot(p1.x - p0.x, p1.y - p0.y).coerceAtLeast(1f)
                                                lastCentroidX = cx
                                                lastCentroidY = cy
                                                initialTwoCx = cx
                                                initialTwoCy = cy
                                                initialSpan = span
                                                lastSpan = span
                                                twoFingerMaxDist = 0f
                                                twoFingerMode = TwoFingerGesture.UNDECIDED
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
                                                val distFromStart = hypot(p.x - pressStartX, p.y - pressStartY)
                                                if (distFromStart > maxDistFromStart) {
                                                    maxDistFromStart = distFromStart
                                                }

                                                if (controlMode == RemoteControlMode.TRACKPAD) {
                                                    if (pendingDoubleTapDrag && !isDraggingButton && maxDistFromStart > dragThresholdPx) {
                                                        isDraggingButton = true
                                                        pendingDoubleTapDrag = false
                                                        hasStartedTrackpadMove = true
                                                        remoteClient?.sendButton(
                                                            RemoteDesktopClient.BTN_LEFT,
                                                            RemoteDesktopClient.BTN_ACT_DOWN,
                                                        )
                                                    }
                                                    // Small 4dp deadzone prevents thumb tap jitter from shifting cursor off target
                                                    if (!hasStartedTrackpadMove && maxDistFromStart >= trackpadMoveDeadzonePx) {
                                                        hasStartedTrackpadMove = true
                                                    }
                                                    if (hasStartedTrackpadMove) {
                                                        val dxDp = dx / dpScale
                                                        val dyDp = dy / dpScale
                                                        val speedDp = hypot(dxDp, dyDp)
                                                        val zoomDamp = 1f / sqrt(zoomScale.coerceAtLeast(1f))
                                                        val gain = (1.2f + (speedDp / 13f).coerceIn(0f, 1.4f)) * zoomDamp
                                                        remX += dxDp * gain
                                                        remY += dyDp * gain
                                                        val ix = remX.roundToInt()
                                                        val iy = remY.roundToInt()
                                                        if (ix != 0 || iy != 0) {
                                                            remX -= ix
                                                            remY -= iy
                                                            remoteClient?.sendMoveRel(ix, iy)
                                                        }
                                                    }
                                                } else if (!longPressTriggered) {
                                                    // Chrome Remote Desktop Direct Touch mode:
                                                    // - Zoomed/Fill/Keyboard: 1-finger drag pans viewport (double-tap-hold drags left button)
                                                    // - Unzoomed Fit/Full: 1-finger drag clicks & drags with Left button held
                                                    val canOneFingerPan =
                                                        zoomScale > 1.05f || displayMode == RemoteDisplayMode.FILL || keyboardOpen
                                                    val startDragThreshold = if (pendingDoubleTapDrag) dragThresholdPx else tapSlopPx * 0.75f
                                                    if (!isDraggingButton && !isPanningOneFinger && maxDistFromStart > startDragThreshold) {
                                                        if (pendingDoubleTapDrag || !canOneFingerPan) {
                                                            isDraggingButton = true
                                                            pendingDoubleTapDrag = false
                                                            val (snx, sny) = mapOuterTouchToNormalized(
                                                                pressStartX, aimY(pressStartY), containerW, containerH, vidBoxW, vidBoxH,
                                                            )
                                                            cursorNormX = snx / 65535f
                                                            cursorNormY = sny / 65535f
                                                            cursorVisible = true
                                                            remoteClient?.sendMoveAbs(snx, sny)
                                                            remoteClient?.sendButton(
                                                                RemoteDesktopClient.BTN_LEFT,
                                                                RemoteDesktopClient.BTN_ACT_DOWN,
                                                            )
                                                        } else {
                                                            isPanningOneFinger = true
                                                        }
                                                    }
                                                    if (isDraggingButton) {
                                                        val (nx, ny) = mapOuterTouchToNormalized(
                                                            p.x, aimY(p.y), containerW, containerH, vidBoxW, vidBoxH,
                                                        )
                                                        cursorNormX = nx / 65535f
                                                        cursorNormY = ny / 65535f
                                                        cursorVisible = true
                                                        remoteClient?.sendMoveAbs(nx, ny)
                                                    } else if (isPanningOneFinger) {
                                                        val (clampedX, clampedY) = clampPan(
                                                            panX + dx, panY + dy, zoomScale,
                                                            containerW, containerH, vidBoxW, vidBoxH,
                                                        )
                                                        panX = clampedX
                                                        panY = clampedY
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
                                                val spanDelta = abs(span - initialSpan)
                                                val moveDelta = hypot(cx - initialTwoCx, cy - initialTwoCy)
                                                val twoDist = max(moveDelta, spanDelta)
                                                if (twoDist > twoFingerMaxDist) {
                                                    twoFingerMaxDist = twoDist
                                                }

                                                if (twoFingerMode == TwoFingerGesture.UNDECIDED) {
                                                    if (spanDelta > pinchSpanSlopPx && spanDelta > moveDelta * 0.85f) {
                                                        twoFingerMode = TwoFingerGesture.PINCH_PAN
                                                    } else if (moveDelta > scrollMoveSlopPx) {
                                                        twoFingerMode = TwoFingerGesture.SCROLL
                                                    }
                                                }

                                                when (twoFingerMode) {
                                                    TwoFingerGesture.PINCH_PAN -> {
                                                        val oldScale = zoomScale
                                                        val ratio = (span / lastSpan.coerceAtLeast(1f)).coerceIn(0.85f, 1.18f)
                                                        val nextScale = (oldScale * ratio).coerceIn(1f, 8f)
                                                        val actualRatio = nextScale / oldScale
                                                        val focusX = cx - containerW * 0.5f
                                                        val focusY = cy - containerH * 0.5f
                                                        val rawPanX = focusX - (focusX - panX) * actualRatio + dx
                                                        val rawPanY = focusY - (focusY - panY) * actualRatio + dy
                                                        val (clampedX, clampedY) = clampPan(
                                                            rawPanX, rawPanY, nextScale,
                                                            containerW, containerH, vidBoxW, vidBoxH,
                                                        )
                                                        zoomScale = nextScale
                                                        panX = clampedX
                                                        panY = clampedY
                                                    }
                                                    TwoFingerGesture.SCROLL -> {
                                                        // Emit real Windows WHEEL_DELTA (±120) notches so EVERY app
                                                        // (Explorer, Chrome, Discord, Settings, games) scrolls crisply.
                                                        remScrollX -= (dx / dpScale) * 9.0f
                                                        remScrollY += (dy / dpScale) * 9.5f
                                                        val stepsX = (remScrollX / wheelStep).toInt()
                                                        val stepsY = (remScrollY / wheelStep).toInt()
                                                        if (stepsX != 0 || stepsY != 0) {
                                                            val sx = stepsX * wheelStep
                                                            val sy = stepsY * wheelStep
                                                            remScrollX -= sx
                                                            remScrollY -= sy
                                                            remoteClient?.sendScroll(sx, sy)
                                                        }
                                                    }
                                                    TwoFingerGesture.UNDECIDED -> Unit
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
                                                dragStartTimeMs = 0L
                                                pendingDoubleTapDrag = false
                                                isPanningOneFinger = false
                                                hasStartedTrackpadMove = false
                                                if (isDraggingButton) {
                                                    isDraggingButton = false
                                                    remoteClient?.sendButton(
                                                        RemoteDesktopClient.BTN_LEFT,
                                                        RemoteDesktopClient.BTN_ACT_UP,
                                                    )
                                                } else if (!longPressTriggered && elapsed < tapMaxMs) {
                                                    if (maxPointers >= 3 && twoFingerMaxDist < twoFingerTapSlopPx) {
                                                        keyboardOpen = !keyboardOpen
                                                    } else if (maxPointers == 2 && twoFingerMode == TwoFingerGesture.UNDECIDED && twoFingerMaxDist < twoFingerTapSlopPx) {
                                                        if (controlMode == RemoteControlMode.DIRECT_TOUCH) {
                                                            val (nx, ny) = mapOuterTouchToNormalized(
                                                                initialTwoCx, aimY(initialTwoCy), containerW, containerH, vidBoxW, vidBoxH,
                                                            )
                                                            cursorNormX = nx / 65535f
                                                            cursorNormY = ny / 65535f
                                                            showTapRipple(nx, ny, isRight = true)
                                                            remoteClient?.sendMoveAbs(nx, ny)
                                                        }
                                                        remoteClient?.sendButton(
                                                            RemoteDesktopClient.BTN_RIGHT,
                                                            RemoteDesktopClient.BTN_ACT_TAP,
                                                        )
                                                    } else if (maxPointers == 1 && maxDistFromStart < tapSlopPx) {
                                                        if (controlMode == RemoteControlMode.DIRECT_TOUCH) {
                                                            val (nx, ny) = mapOuterTouchToNormalized(
                                                                pressStartX, aimY(pressStartY), containerW, containerH, vidBoxW, vidBoxH,
                                                            )
                                                            cursorNormX = nx / 65535f
                                                            cursorNormY = ny / 65535f
                                                            cursorVisible = true
                                                            showTapRipple(nx, ny, isRight = false)
                                                            remoteClient?.sendMoveAbs(nx, ny)
                                                        }
                                                        lastTapTimeMs = System.currentTimeMillis()
                                                        remoteClient?.sendButton(
                                                            RemoteDesktopClient.BTN_LEFT,
                                                            RemoteDesktopClient.BTN_ACT_TAP,
                                                        )
                                                    }
                                                }
                                                maxPointers = 0
                                                twoFingerMode = TwoFingerGesture.UNDECIDED
                                            }
                                        }
                                    }
                                }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    val vidWidthDp = with(density) { vidBoxW.toDp() }
                    val vidHeightDp = with(density) { vidBoxH.toDp() }

                    // Inner TextureView receives the smooth zoom/pan transform without touching pointerInput!
                    Box(
                        modifier = Modifier
                            .width(vidWidthDp)
                            .height(vidHeightDp)
                            .graphicsLayer(
                                scaleX = zoomScale,
                                scaleY = zoomScale,
                                translationX = panX,
                                translationY = panY,
                            ),
                    ) {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { ctx ->
                                TextureView(ctx).apply {
                                    isOpaque = true
                                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                        override fun onSurfaceTextureAvailable(
                                            st: SurfaceTexture,
                                            width: Int,
                                            height: Int,
                                        ) {
                                            releaseActiveSurface()
                                            val s = Surface(st)
                                            activeSurface = s
                                            remoteClient?.attachSurface(s)
                                        }

                                        override fun onSurfaceTextureSizeChanged(
                                            st: SurfaceTexture,
                                            width: Int,
                                            height: Int,
                                        ) = Unit

                                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                            releaseActiveSurface()
                                            return true
                                        }

                                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                                    }
                                }
                            },
                        )

                        // Brief monochrome tap feedback ring in Direct Touch mode (Chrome RD style).
                        if (tapRippleSeq > 0 && tapRippleNormX >= 0f && stats?.connected == true) {
                            val rippleProgress = remember { androidx.compose.animation.core.Animatable(0f) }
                            LaunchedEffect(tapRippleSeq) {
                                rippleProgress.snapTo(0f)
                                rippleProgress.animateTo(
                                    targetValue = 1f,
                                    animationSpec = androidx.compose.animation.core.tween(durationMillis = 260),
                                )
                            }
                            val p = rippleProgress.value
                            if (p < 0.99f) {
                                Canvas(modifier = Modifier.fillMaxSize()) {
                                    val rx = tapRippleNormX.coerceIn(0f, 1f) * size.width
                                    val ry = tapRippleNormY.coerceIn(0f, 1f) * size.height
                                    val invZ = 1f / sqrt(zoomScale.coerceAtLeast(1f))
                                    val d = this.density
                                    val maxR = (if (tapRippleRightClick) 26f else 18f) * d * invZ
                                    val curR = (5f * d * invZ) + (maxR * p)
                                    val alpha = (1f - p).coerceIn(0f, 1f) * 0.85f
                                    drawCircle(
                                        color = Color.White.copy(alpha = alpha),
                                        radius = curR,
                                        center = androidx.compose.ui.geometry.Offset(rx, ry),
                                        style = Stroke(width = (2f * d * invZ).coerceAtLeast(1.2f)),
                                    )
                                }
                            }
                        }

                        // Live monochrome Windows-style pointer cursor overlay (auto-ON in Trackpad, auto-OFF in Touch).
                        if (showCursorOverlay && cursorVisible && stats?.connected == true) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val cx = cursorNormX.coerceIn(0f, 1f) * size.width
                                val cy = cursorNormY.coerceIn(0f, 1f) * size.height
                                // Keep cursor sharp and comfortable at 1x..8x zoom.
                                val s = (16f / sqrt(zoomScale.coerceAtLeast(1f))).coerceIn(5.5f, 18f)
                                val arrow = Path().apply {
                                    moveTo(cx, cy)
                                    lineTo(cx, cy + s * 1.35f)
                                    lineTo(cx + s * 0.34f, cy + s * 1.02f)
                                    lineTo(cx + s * 0.62f, cy + s * 1.54f)
                                    lineTo(cx + s * 0.84f, cy + s * 1.43f)
                                    lineTo(cx + s * 0.56f, cy + s * 0.92f)
                                    lineTo(cx + s * 1.00f, cy + s * 0.92f)
                                    close()
                                }
                                drawPath(
                                    path = arrow,
                                    color = Color(0xFF0B0D11),
                                    style = Stroke(
                                        width = (s * 0.19f).coerceAtLeast(1.2f),
                                        cap = StrokeCap.Round,
                                        join = StrokeJoin.Round,
                                    ),
                                )
                                drawPath(path = arrow, color = Color(0xFFFFFFFF))
                            }
                        }
                    }
                }
            }

            // Loading / Error card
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

            // Draggable Floating Monochrome Edge Pill & Expandable Dock
            if (!keyboardOpen) {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .safeDrawingPadding()
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                ) {
                    val maxDragX = (constraints.maxWidth * 0.38f).coerceAtLeast(48f)
                    val maxDragUp = (constraints.maxHeight * 0.72f).coerceAtLeast(120f)
                    val activeOffsetX = if (dockExpanded) 0f else pillOffsetX.coerceIn(-maxDragX, maxDragX)
                    val activeOffsetY = if (dockExpanded) 0f else pillOffsetY.coerceIn(-maxDragUp, 0f)

                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .offset { IntOffset(activeOffsetX.roundToInt(), activeOffsetY.roundToInt()) },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (dockExpanded) {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(surfaceCard)
                                    .border(0.9.dp, borderStroke, RoundedCornerShape(16.dp))
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 8.dp, vertical = 7.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                DockActionChip(
                                    icon = if (controlMode == RemoteControlMode.TRACKPAD) Icons.Rounded.Mouse else Icons.Rounded.TouchApp,
                                    label = if (controlMode == RemoteControlMode.TRACKPAD) "Trackpad" else "Touch",
                                    active = controlMode == RemoteControlMode.DIRECT_TOUCH,
                                    onClick = {
                                        if (controlMode == RemoteControlMode.TRACKPAD) {
                                            controlMode = RemoteControlMode.DIRECT_TOUCH
                                            showCursorOverlay = false
                                        } else {
                                            controlMode = RemoteControlMode.TRACKPAD
                                            showCursorOverlay = true
                                        }
                                    },
                                )
                                DockActionChip(
                                    icon = if (showCursorOverlay) Icons.Rounded.NearMe else Icons.Rounded.NearMeDisabled,
                                    label = "Cursor",
                                    active = showCursorOverlay,
                                    onClick = { showCursorOverlay = !showCursorOverlay },
                                )
                                DockActionChip(
                                    icon = Icons.Rounded.Keyboard,
                                    label = "Keyboard",
                                    active = false,
                                    onClick = { keyboardOpen = true },
                                )
                                DockActionChip(
                                    icon = if (displayMode == RemoteDisplayMode.FIT) Icons.Rounded.AspectRatio else Icons.Rounded.Fullscreen,
                                    label = when (displayMode) {
                                        RemoteDisplayMode.FIT -> "Fit"
                                        RemoteDisplayMode.STRETCH -> "Full"
                                        RemoteDisplayMode.FILL -> "Fill"
                                    },
                                    active = displayMode != RemoteDisplayMode.FIT,
                                    onClick = { cycleDisplayMode() },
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
                                        label = "${"%.1f".format(zoomScale)}x",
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

                        // Single draggable floating edge pill (drag to reposition, tap to expand/collapse)
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(surfaceCard)
                                .border(0.9.dp, borderStroke, RoundedCornerShape(999.dp))
                                .pointerInput(dockExpanded, maxDragX, maxDragUp) {
                                    if (dockExpanded) return@pointerInput
                                    detectDragGestures { change, dragAmount ->
                                        change.consume()
                                        pillOffsetX = (pillOffsetX + dragAmount.x).coerceIn(-maxDragX, maxDragX)
                                        pillOffsetY = (pillOffsetY + dragAmount.y).coerceIn(-maxDragUp, 0f)
                                    }
                                }
                                .clickable { dockExpanded = !dockExpanded }
                                .padding(horizontal = 11.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (!dockExpanded) {
                                Icon(
                                    imageVector = Icons.Rounded.DragIndicator,
                                    contentDescription = "Drag handle",
                                    tint = Color(0xFF64748B),
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(6.5.dp)
                                    .clip(CircleShape)
                                    .background(if (stats?.connected == true) Color(0xFFF1F5F9) else Color(0xFF64748B)),
                            )
                            Text(
                                text = targetName,
                                color = textPrimary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            stats?.let { st ->
                                val fpsVal = st.decodedFps.takeIf { it > 0 } ?: st.fps
                                Text(
                                    text = "${fpsVal}fps",
                                    color = textSecondary,
                                    fontSize = 10.sp,
                                )
                            }
                            Icon(
                                imageVector = if (dockExpanded) Icons.Rounded.KeyboardArrowDown else Icons.Rounded.KeyboardArrowUp,
                                contentDescription = "Toggle Controls",
                                tint = textSecondary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }

            // Live Keyboard + Full Shortcut Bar (auto-focuses & opens Android IME immediately!)
            if (keyboardOpen) {
                val focusRequester = remember { FocusRequester() }
                val kbController = LocalSoftwareKeyboardController.current

                LaunchedEffect(Unit) {
                    delay(80L)
                    runCatching { focusRequester.requestFocus() }
                    kbController?.show()
                }

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .safeDrawingPadding()
                        .imePadding()
                        .background(Color(0xF511141B))
                        .border(0.8.dp, borderStroke)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // Scrollable modifier + PC shortcut + arrow strip
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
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
                        SmallIconAction(
                            icon = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                            desc = "Left",
                            onClick = { sendShortcutKey("left") },
                        )
                        SmallIconAction(
                            icon = Icons.Rounded.KeyboardArrowUp,
                            desc = "Up",
                            onClick = { sendShortcutKey("up") },
                        )
                        SmallIconAction(
                            icon = Icons.Rounded.KeyboardArrowDown,
                            desc = "Down",
                            onClick = { sendShortcutKey("down") },
                        )
                        SmallIconAction(
                            icon = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            desc = "Right",
                            onClick = { sendShortcutKey("right") },
                        )
                    }

                    // Live typing bar (auto-focused -> Android soft keyboard pops up immediately)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFF181C26))
                                .border(0.8.dp, Color(0x1AE2E8F0), RoundedCornerShape(10.dp))
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                        ) {
                            Text(
                                text = "Live keyboard active for $targetName (tap to type)",
                                color = textSecondary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            BasicTextField(
                                value = liveInputValue,
                                onValueChange = { handleLiveKeyboardChange(it) },
                                singleLine = true,
                                textStyle = TextStyle(color = Color.Transparent, fontSize = 13.sp),
                                cursorBrush = SolidColor(Color.Transparent),
                                keyboardOptions = KeyboardOptions(
                                    imeAction = ImeAction.Send,
                                    autoCorrectEnabled = false,
                                ),
                                keyboardActions = KeyboardActions(
                                    onSend = { sendShortcutKey("enter") },
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(focusRequester),
                            )
                        }
                        SmallIconAction(
                            icon = Icons.AutoMirrored.Rounded.Backspace,
                            desc = "Backspace",
                            onClick = { sendShortcutKey("backspace") },
                        )
                        SmallIconAction(
                            icon = Icons.AutoMirrored.Rounded.Send,
                            desc = "Enter",
                            onClick = { sendShortcutKey("enter") },
                        )
                        SmallIconAction(
                            icon = Icons.Rounded.Close,
                            desc = "Close keyboard",
                            onClick = {
                                kbController?.hide()
                                keyboardOpen = false
                                applyImmersiveFullscreen()
                            },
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
                .safeDrawingPadding()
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
            emphasized -> Color(0xFFF1F5F9)
            active -> Color(0xFF232A38)
            else -> Color(0xFF181C26)
        }
        val fg = if (emphasized) Color(0xFF090B0F) else Color(0xFFF1F5F9)
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(bg)
                .border(0.8.dp, Color(0x1AE2E8F0), RoundedCornerShape(10.dp))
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
        val bg = if (active) Color(0xFFF1F5F9) else Color(0xFF181C26)
        val fg = if (active) Color(0xFF090B0F) else Color(0xFFF1F5F9)
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(bg)
                .border(0.8.dp, Color(0x1AE2E8F0), RoundedCornerShape(8.dp))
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
                .size(34.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(Color(0xFF181C26))
                .border(0.8.dp, Color(0x1AE2E8F0), RoundedCornerShape(9.dp))
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(imageVector = icon, contentDescription = desc, tint = Color(0xFFF1F5F9), modifier = Modifier.size(17.dp))
        }
    }

    @Composable
    private fun MonochromePillButton(
        label: String,
        highlighted: Boolean,
        onClick: () -> Unit,
    ) {
        val bg = if (highlighted) Color(0xFFF1F5F9) else Color(0xFF181C26)
        val fg = if (highlighted) Color(0xFF090B0F) else Color(0xFFF1F5F9)
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(bg)
                .border(0.8.dp, Color(0x2EE2E8F0), RoundedCornerShape(999.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 18.dp, vertical = 9.dp),
        ) {
            Text(text = label, color = fg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }

    companion object {
        private const val EXTRA_TARGET_ID = "extra_target_id"
        private const val EXTRA_TARGET_NAME = "extra_target_name"
        private const val LIVE_SENTINEL = " "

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
