package com.veladrop.app

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import com.veladrop.app.data.VelaRepository
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.service.VelaService

/**
 * Ultra-fast (<40ms) transparent Activity for Android's text-selection popup menu ("Vela").
 * Reads Intent.EXTRA_PROCESS_TEXT, beams immediately to the top online paired device,
 * plays a subtle haptic tick + toast, and finishes cleanly without leaving the user's app.
 */
class ProcessTextBeamActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        suppressTransitions()

        val text = extractProcessText(intent?.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT))
        val app = application as? VelaApp
        if (text == null || app == null) {
            finishQuietly()
            return
        }

        VelaService.start(this)
        val target = resolveProcessTextTarget(
            allDevices = app.repository.devices.value,
            selfDeviceId = app.config.deviceId,
            activeTargetId = app.repository.activeTargetId.value,
        )
        if (target != null) {
            app.haptics.hoverTick()
            app.beamClipboard(text, target)
            app.showToast("Sent to ${target.name}")
        } else {
            app.showToast("No online Vela device")
        }
        finishQuietly()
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

    companion object {
        fun extractProcessText(raw: CharSequence?): String? =
            raw?.toString()?.trim()?.takeIf { it.isNotEmpty() }

        fun resolveProcessTextTarget(
            allDevices: List<DeviceRecord>,
            selfDeviceId: String,
            activeTargetId: String? = null,
        ): DeviceRecord? {
            val paired = VelaRepository.sortPairedTargetDevices(allDevices, selfDeviceId)
            val ordered = VelaRepository.sortQuickTargetDevices(paired, activeTargetId)
            return ordered.firstOrNull { it.online && !it.isAlwaysOn }
                ?: ordered.firstOrNull { it.online }
        }
    }
}
