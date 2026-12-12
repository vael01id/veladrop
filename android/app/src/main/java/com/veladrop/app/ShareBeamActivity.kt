package com.veladrop.app

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Size
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.pm.ShortcutManagerCompat
import com.veladrop.app.data.DirectShareShortcutManager
import com.veladrop.app.data.VelaRepository
import com.veladrop.app.net.NetworkUtils
import com.veladrop.app.net.NfcProximityManager
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.service.VelaService
import com.veladrop.app.ui.screens.SharePortalOverlayScreen
import com.veladrop.app.ui.theme.VelaTheme
import com.veladrop.app.util.CelestialSfx
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * System Share Sheet Target (ACTION_SEND / ACTION_SEND_MULTIPLE):
 * Opens transparent Top-Edge Multi-Device Super Portal immediately over the calling app.
 */
class ShareBeamActivity : ComponentActivity() {
    private val app: VelaApp get() = application as VelaApp
    private var nfcTriggeredTarget by mutableStateOf<DeviceRecord?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                window.setBackgroundBlurRadius(24)
                window.attributes = window.attributes.apply { blurBehindRadius = 24 }
            }
        }
        VelaService.start(this)

        val sharedUris = extractUris(intent)
        val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }
        val directShortcutId = intent.getStringExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID)
        val explicitDirectTargetId = intent.getStringExtra(DirectShareShortcutManager.EXTRA_DIRECT_TARGET_ID)

        if (sharedUris.isEmpty() && sharedText == null) {
            finish()
            return
        }
        app.sfxPlayer.play(CelestialSfx.PORTAL_OPEN)

        val (title, subtitle, isClip) = when {
            sharedUris.size == 1 -> {
                val (name, mime, size) = NetworkUtils.resolveUriMetadata(contentResolver, sharedUris.first())
                Triple(name, "${NetworkUtils.formatBytes(size)} · $mime", false)
            }
            sharedUris.size > 1 -> {
                Triple("${sharedUris.size} files selected", "Ready for multi-file beam", false)
            }
            else -> {
                Triple("Shared Text / Link", sharedText!!.trim().replace('\n', ' ').take(96), true)
            }
        }

        setContent {
            VelaTheme {
                val allDevices by app.repository.devices.collectAsState()
                val activeTargetId by app.repository.activeTargetId.collectAsState()
                val peers = remember(allDevices, activeTargetId) {
                    val paired = VelaRepository.sortPairedTargetDevices(allDevices, app.config.deviceId)
                    VelaRepository.sortQuickTargetDevices(paired, activeTargetId)
                }
                val directTarget = remember(peers, directShortcutId, explicitDirectTargetId) {
                    DirectShareShortcutManager.resolveDirectTarget(
                        shortcutId = directShortcutId,
                        explicitTargetId = explicitDirectTargetId,
                        peers = peers,
                    )
                }
                var directAutoTarget by remember { mutableStateOf<DeviceRecord?>(null) }
                LaunchedEffect(directTarget?.deviceId, directTarget?.online) {
                    if (directAutoTarget == null && directTarget != null && directTarget.online) {
                        directAutoTarget = directTarget
                        val msg = when {
                            sharedUris.size > 1 -> "Sending ${sharedUris.size} files to ${directTarget.name}…"
                            sharedUris.size == 1 -> "Sending to ${directTarget.name}…"
                            else -> "Sending text to ${directTarget.name}…"
                        }
                        app.showToast(msg)
                    }
                }

                var previewThumb by remember { mutableStateOf<Bitmap?>(null) }
                LaunchedEffect(sharedUris) {
                    val firstUri = sharedUris.firstOrNull()
                    if (firstUri != null) {
                        previewThumb = withContext(Dispatchers.IO) {
                            NetworkUtils.loadCompatThumbnail(this@ShareBeamActivity, firstUri, maxDim = 240)
                        }
                    }
                }

                val activityScope = rememberCoroutineScope()
                var retentionJob by remember { mutableStateOf<Job?>(null) }

                Box(modifier = Modifier.fillMaxSize()) {
                    SharePortalOverlayScreen(
                        title = title,
                        subtitle = subtitle,
                        isClipboard = isClip,
                        previewThumb = previewThumb,
                        devices = peers,
                        haptics = app.haptics,
                        onSelectTarget = { target ->
                            app.sfxPlayer.play(CelestialSfx.PORTAL_SWALLOW)
                            when {
                                sharedUris.isNotEmpty() -> {
                                    // Retain process-owned ParcelFileDescriptors BEFORE finish() revokes Activity URI grants
                                    retentionJob = activityScope.launch {
                                        val retained = withContext(Dispatchers.IO) {
                                            app.transferEngine.retainUris(sharedUris)
                                        }
                                        app.beamRetainedUris(retained, target)
                                    }
                                }
                                sharedText != null -> app.beamClipboard(sharedText, target)
                            }
                        },
                        onDismiss = {
                            val pending = retentionJob
                            if (pending != null && pending.isActive) {
                                activityScope.launch {
                                    pending.join()
                                    finish()
                                }
                            } else {
                                finish()
                            }
                        },
                        initialSelectedTargetId = directTarget?.deviceId,
                        nfcTriggeredTarget = nfcTriggeredTarget ?: directAutoTarget,
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        NfcProximityManager.enableReaderMode(
            activity = this,
            onPeerDiscovered = { peer, viaHce ->
                app.handleNfcPeerDiscovered(peer, viaHce) { readyTarget ->
                    nfcTriggeredTarget = readyTarget
                }
            },
        )
    }

    override fun onPause() {
        NfcProximityManager.disableReaderMode(this)
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            app.clipboardSync.syncFromFocusedClipboard(forceManual = false)
        }
    }

    private fun extractUris(intent: Intent?): List<Uri> {
        if (intent == null) return emptyList()
        return when (intent.action) {
            Intent.ACTION_SEND -> {
                val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                listOfNotNull(uri)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                list?.filterNotNull().orEmpty()
            }
            else -> emptyList()
        }
    }
}
