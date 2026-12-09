package com.veladrop.app.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.veladrop.app.ClipboardTrampolineActivity
import com.veladrop.app.VelaApp

/**
 * 1-Tap Quick Settings Tile for Universal Non-Root Text + Image Clipboard Sync (Android 10+).
 * Launches transparent ClipboardTrampolineActivity (~40ms) to gain focus, read clipboard, and broadcast to paired PCs.
 */
class VelaClipboardTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        val app = application as? VelaApp
        val hasOnline = app?.repository?.targetDevices()?.any { it.online && it.paired } == true
        tile.state = if (hasOnline) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (hasOnline) "Tap to Sync" else "Paired PC Offline"
        }
        tile.updateTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        super.onClick()
        VelaService.start(this)
        val intent = Intent(this, ClipboardTrampolineActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(
                this,
                102,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}
