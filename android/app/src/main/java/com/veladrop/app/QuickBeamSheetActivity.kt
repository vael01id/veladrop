package com.veladrop.app

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.veladrop.app.data.VelaRepository
import com.veladrop.app.data.QuickBeamItem
import com.veladrop.app.net.NfcProximityManager
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.service.VelaService
import com.veladrop.app.ui.screens.QuickBeamSheetOverlayScreen
import com.veladrop.app.ui.theme.VelaTheme

/**
 * Transparent Floating Quick-Drag Sheet launched by Quick Settings Tile (VelaTileService)
 * or Home screen Quick Sheet shortcut.
 */
class QuickBeamSheetActivity : ComponentActivity() {
    private val app: VelaApp get() = application as VelaApp
    private var nfcTriggeredTarget by mutableStateOf<DeviceRecord?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        runCatching {
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            window.setBackgroundBlurRadius(24)
            window.attributes = window.attributes.apply { blurBehindRadius = 24 }
        }
        VelaService.start(this)

        setContent {
            VelaTheme {
                val allDevices by app.repository.devices.collectAsState()
                val activeTargetId by app.repository.activeTargetId.collectAsState()
                val peers = remember(allDevices, activeTargetId) {
                    val sorted = VelaRepository.sortPairedTargetDevices(allDevices, app.config.deviceId)
                    if (activeTargetId == null) sorted
                    else sorted.sortedByDescending { it.deviceId == activeTargetId }
                }
                var items by remember { mutableStateOf<List<QuickBeamItem>>(emptyList()) }

                LaunchedEffect(Unit) {
                    val clip = app.readClipboardText()
                    items = app.repository.loadQuickBeamItems(clip, app.config.dropDirPath)
                }

                QuickBeamSheetOverlayScreen(
                    devices = peers,
                    items = items,
                    haptics = app.haptics,
                    onBeamItem = { item, target ->
                        app.beamQuickItem(item, target)
                    },
                    onDismiss = { finish() },
                    nfcTriggeredTarget = nfcTriggeredTarget,
                )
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
}
