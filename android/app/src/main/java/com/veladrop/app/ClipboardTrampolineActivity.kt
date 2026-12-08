package com.veladrop.app

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Ultra-brief (~40ms) transparent focus trampoline for universal non-root Android 10+ clipboard read.
 * Launched by the Vela notification "Sync Clipboard" action or VelaClipboardTileService.
 * Reads text or image from ClipboardManager on focus, broadcasts passively to paired PCs, and finishes immediately.
 */
class ClipboardTrampolineActivity : Activity() {
    private val handled = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val fallbackFinish = Runnable { finishQuietly() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        suppressTransitions()
    }

    override fun onResume() {
        super.onResume()
        mainHandler.postDelayed(fallbackFinish, 400L)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || !handled.compareAndSet(false, true)) return
        mainHandler.removeCallbacks(fallbackFinish)

        val app = application as? VelaApp
        if (app == null) {
            finishQuietly()
            return
        }
        app.clipboardSync.syncFromFocusedClipboard(forceManual = true) { kind, peerNames ->
            val msg = when {
                kind == null -> "Clipboard is empty"
                peerNames.isEmpty() -> "No online paired device"
                kind == "image" -> "Image synced to ${peerNames.first()}"
                else -> "Clipboard synced to ${peerNames.first()}"
            }
            if (kind != null && peerNames.isNotEmpty()) {
                app.haptics.hoverTick()
                app.showClipboardWhisper(
                    label = msg,
                    isImage = kind == "image",
                )
            } else {
                app.showToast(msg)
            }
        }
        mainHandler.postDelayed({ finishQuietly() }, 40L)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(fallbackFinish)
        super.onDestroy()
    }

    private fun finishQuietly() {
        if (!isFinishing) {
            finish()
            suppressTransitions()
        }
    }

    private fun suppressTransitions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }
}
